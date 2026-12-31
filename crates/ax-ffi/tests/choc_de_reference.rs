//! T-1616 — le choc de référence de 14.14, par la vraie frontière et sans jeu : le buggy d'exemple compilé par la chaîne d'assets,
//! lancé de face contre un mur de pierre, et le creux que son champ garde une fois arrêté.
//!
//! Tous les essais du champ frappaient par l'API, à énergie et contrainte choisies ; aucun ne jugeait un choc physique. Le buggy
//! ne gardait aucune bosse à 20 m/s, et rien ne le disait (recette de M6, A415).
//!
//! T-1630 — et ce creux se dessine : un champ déplace des sommets, et le capot du buggy n'en a que vingt-quatre (A416).
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/choc.rs"]
mod choc;
mod common;

use ax_model::dm::commands::opcode;
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::body_state_flags;
use axion_native::abi::{axion_init, AXION_OK, AXION_SIDE_SERVER};
use choc::{
    champs, creux, defn_buggy, dessins, inscrire, joueurs, materiaux, modele, mur, noms,
    profondeur, tick, vitesse, Champ, Creux, ACIER, ASSET, DEFINITION, MUR_Z, NEZ, TOLE,
};
use common::creation;

/// Les vitesses de 14.14, en m/s : la troisième est celle du scénario de référence.
const VITESSES: [f32; 5] = [4.0, 8.0, 12.0, 16.0, 20.0];
/// Le creux que le choc de référence (12 m/s) laisse au moins : il doit se voir sans le chercher (14.14).
const VISIBLE: f32 = 0.05;

#[test]
fn t1616_le_choc_de_reference_laisse_un_creux_qui_croit_avec_la_vitesse() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    // Le témoin d'acier plein, puis le buggy d'exemple tel que le contenu le livre.
    let variantes = [("acier plein", [ACIER; 3]), ("tôle", [TOLE; 3])];
    let buggy = modele("buggy", ASSET);
    let definitions: Vec<_> = (DEFINITION..)
        .zip(variantes.map(|(_, parts)| defn_buggy(parts)))
        .collect();
    inscrire(ctx, ASSET, &buggy, &definitions);
    let mut commands = vec![materiaux()];
    let mut lances = Vec::new();
    for (rang, _) in variantes.iter().enumerate() {
        for (voie, v) in VITESSES.iter().enumerate() {
            let x = (rang * VITESSES.len() + voie) as i32;
            commands.push(mur(x));
            let handle = Handle::new(x as u32 + 1, 1);
            let spawn = WorldTransform {
                position: [f64::from(x) * 16.0 + 8.0, 100.0, MUR_Z + NEZ + 1.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            commands.push((
                opcode::CREATE_ASSEMBLY,
                creation(handle, 0, spawn, DEFINITION + rang as u64, 0, None),
            ));
            lances.push((rang, *v, handle));
        }
    }
    let voies = lances.len();
    let noms = noms(&buggy);
    let pas = |mut commands: Vec<(u32, Vec<u8>)>| {
        commands.push(joueurs(voies));
        tick(ctx, &commands)
    };
    pas(commands);
    for (index, _, flags) in pas(Vec::new()) {
        assert_eq!(
            flags & (body_state_flags::DEFORMED | body_state_flags::DAMAGED),
            0,
            "voie {index} : intact au départ"
        );
    }
    let mut avant: Vec<Vec<Creux>> = vec![Vec::new(); voies];
    for passe in 1..=3 {
        pas(lances.iter().map(|(_, v, h)| vitesse(*h, -v)).collect());
        let mut plus_pres = vec![f64::MAX; voies + 1];
        let mut drapeaux = vec![0u32; voies + 1];
        for _ in 0..30 {
            for (index, z, flags) in pas(Vec::new()) {
                let place = &mut plus_pres[index as usize];
                *place = place.min(z);
                drapeaux[index as usize] = flags;
            }
        }
        // Le choc a bien eu lieu : le nez de chaque buggy a atteint le mur, ou un coin s'il a tourné au choc d'avant.
        for (_, v, handle) in &lances {
            let z = plus_pres[handle.index as usize];
            assert!(
                z < MUR_Z + NEZ + 0.2,
                "à {v} m/s, voie {}, le buggy n'a pas atteint le mur : z = {z}",
                handle.index
            );
        }
        let gardes: Vec<Vec<Champ>> = lances.iter().map(|(_, _, h)| champs(ctx, *h)).collect();
        let apres: Vec<Vec<Creux>> = gardes.iter().map(|g| creux(g)).collect();
        // T-1618 : l'état de chaque corps dit s'il est déformé, et s'il est endommagé.
        for ((_, v, handle), regions) in lances.iter().zip(&apres) {
            let flags = drapeaux[handle.index as usize];
            assert_eq!(
                flags & body_state_flags::DEFORMED != 0,
                !regions.is_empty(),
                "à {v} m/s, voie {} : drapeaux {flags:#x}, {} région(s)",
                handle.index,
                regions.len()
            );
            assert_ne!(flags & body_state_flags::DAMAGED, 0, "à {v} m/s, endommagé");
        }
        for ((rang, v, _), regions) in lances.iter().zip(&apres) {
            let dit: Vec<_> = regions
                .iter()
                .map(|(hash, d, n)| format!("{} {:.1} cm ({n})", noms[hash].0, d * 100.0))
                .collect();
            println!(
                "choc {passe} | {:12} | {v:4} m/s | {}",
                variantes[*rang].0,
                dit.join(", ")
            );
            for (hash, depth, _) in regions {
                let (name, limit) = &noms[hash];
                assert!(
                    *depth <= limit * 1.01,
                    "{name} : {depth} m au-delà de {limit} m"
                );
            }
        }
        // Permanent, et accumulé : aucun choc n'efface ce que le précédent a laissé.
        for (old, new) in avant.iter().zip(&apres) {
            for (hash, depth, _) in old {
                let now = new.iter().find(|(h, _, _)| h == hash).map_or(0.0, |r| r.1);
                assert!(now >= *depth, "{} : {depth} m puis {now} m", noms[hash].0);
            }
        }
        if passe == 1 {
            let depth = |rang: usize, voie: usize, piece: &str| {
                profondeur(&noms, &apres[rang * VITESSES.len() + voie], piece)
            };
            for voie in 1..VITESSES.len() {
                let (slow, fast) = (depth(1, voie - 1, ""), depth(1, voie, ""));
                assert!(
                    fast > slow,
                    "{} m/s creuse {fast} m, {} m/s {slow} m",
                    VITESSES[voie],
                    VITESSES[voie - 1]
                );
            }
            for piece in ["chassis", "carrosserie"] {
                let deep = depth(1, 2, piece);
                assert!(
                    deep >= VISIBLE,
                    "à 12 m/s, {piece} : {deep} m, il en faut {VISIBLE}"
                );
            }
            assert!(
                depth(0, 2, "") < depth(1, 2, ""),
                "la tôle se marque plus que l'acier plein"
            );
            // T-1630 : ce que le champ garde, les sommets dessinés le montrent.
            let mut precedent = 0.0;
            for (voie, v) in VITESSES.iter().enumerate() {
                let [auteur, decoupe] = dessins(&buggy, &gardes[VITESSES.len() + voie]);
                println!("dessin | {v:4} m/s | auteur {auteur:?} | découpé {decoupe:?}");
                assert!(
                    decoupe.plus > precedent,
                    "à {v} m/s, le sommet le plus déplacé l'est de {} m, {precedent} m au choc d'avant",
                    decoupe.plus
                );
                precedent = decoupe.plus;
                if *v >= 12.0 {
                    assert!(
                        decoupe.plus >= VISIBLE && decoupe.remarques >= 4 * auteur.remarques.max(1),
                        "à {v} m/s : {auteur:?} puis {decoupe:?}"
                    );
                }
            }
        }
        avant = apres;
        // On recule d'un mètre pour le choc suivant.
        pas(lances.iter().map(|(_, _, h)| vitesse(*h, 2.0)).collect());
        for _ in 0..12 {
            pas(Vec::new());
        }
        pas(lances.iter().map(|(_, _, h)| vitesse(*h, 0.0)).collect());
    }
}
