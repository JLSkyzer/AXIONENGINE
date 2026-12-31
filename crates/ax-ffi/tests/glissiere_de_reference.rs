//! T-1631 — la glissière d'exemple plie sous le buggy (14.14, CAP-127, V7), par la vraie frontière et sans jeu.
//!
//! Au premier film où les bosses se voyaient, le buggy s'arrêtait contre la glissière et la laissait droite : sa lisse était déclarée
//! en acier plein, comme la carrosserie du buggy l'avait été (recette de M6, A416).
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
use ax_model::dm::physics::{body_state_flags, BodyDesc};
use axion_native::abi::{axion_init, AXION_OK, AXION_SIDE_SERVER};
use choc::{
    champs, creux, defn, defn_buggy, dessins, inscrire, joueurs, materiaux, modele, noms,
    profondeur, tick, vitesse, Champ, ACIER, ASSET, DEFINITION, NEZ, TOLE,
};
use common::creation;

const VITESSES: [f32; 3] = [6.0, 12.0, 20.0];
/// Le creux qui se voit sans le chercher, comme au choc de référence.
const VISIBLE: f32 = 0.05;
/// L'avant de la lisse, devant l'origine de la glissière.
const LISSE: f64 = 0.14;

#[test]
fn t1631_une_glissiere_fixe_plie_sous_le_choc_et_ne_bouge_pas() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(
        ctx,
        ASSET,
        &modele("buggy", ASSET),
        &[(DEFINITION, defn_buggy([TOLE; 3]))],
    );
    // 0 : un corps fixe. Le témoin d'acier plein, puis la lisse de tôle du contenu d'exemple.
    let barriere = modele("barrier", ASSET + 1);
    let materiaux_de_lisse = [ACIER, TOLE];
    let definitions: Vec<_> = (DEFINITION + 1..)
        .zip(materiaux_de_lisse.map(|lisse| {
            defn(
                BodyDesc::undeclared(0),
                &[
                    ("glissiere", lisse, 400.0),
                    ("poteau_gauche", ACIER, 250.0),
                    ("poteau_droit", ACIER, 250.0),
                ],
            )
        }))
        .collect();
    inscrire(ctx, ASSET + 1, &barriere, &definitions);

    let mut commands = vec![materiaux()];
    let mut lances = Vec::new();
    for rang in 0..materiaux_de_lisse.len() {
        for (voie, v) in VITESSES.iter().enumerate() {
            let x = (rang * VITESSES.len() + voie) as u32;
            let (engin, obstacle) = (Handle::new(2 * x + 1, 1), Handle::new(2 * x + 2, 1));
            let place = |z: f64| WorldTransform {
                position: [f64::from(x) * 16.0 + 8.0, 100.0, z],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            for (handle, z, definition) in [
                (obstacle, 2.0, DEFINITION + 1 + rang as u64),
                (engin, 2.0 + LISSE + NEZ + 1.0, DEFINITION),
            ] {
                commands.push((
                    opcode::CREATE_ASSEMBLY,
                    creation(handle, 0, place(z), definition, 0, None),
                ));
            }
            lances.push((rang, *v, engin, obstacle));
        }
    }
    let voies = lances.len();
    let pas = |mut commands: Vec<(u32, Vec<u8>)>| {
        commands.push(joueurs(voies));
        tick(ctx, &commands)
    };
    pas(commands);
    pas(Vec::new());
    pas(lances.iter().map(|(_, v, h, _)| vitesse(*h, -v)).collect());
    let mut plus_pres = vec![f64::MAX; 2 * voies + 1];
    let mut drapeaux = vec![0u32; 2 * voies + 1];
    for _ in 0..30 {
        for (index, z, flags) in pas(Vec::new()) {
            let place = &mut plus_pres[index as usize];
            *place = place.min(z);
            drapeaux[index as usize] = flags;
        }
    }

    let noms = noms(&barriere);
    let gardes: Vec<Vec<Champ>> = lances.iter().map(|(_, _, _, h)| champs(ctx, *h)).collect();
    let lisse = |rang: usize, voie: usize| {
        profondeur(
            &noms,
            &creux(&gardes[rang * VITESSES.len() + voie]),
            "glissiere",
        )
    };
    for ((rang, v, engin, obstacle), garde) in lances.iter().zip(&gardes) {
        let z = plus_pres[engin.index as usize];
        println!(
            "lisse {rang} | {v:4} m/s | buggy jusqu'à z = {z:.2} | {:?} | dessin {:?}",
            creux(garde)
                .iter()
                .map(|(hash, d, n)| format!("{} {:.1} cm ({n})", noms[hash].0, d * 100.0))
                .collect::<Vec<_>>(),
            dessins(&barriere, garde)
        );
        // Le choc a eu lieu, et l'obstacle a tenu : le buggy n'est pas passé au travers.
        assert!(
            z < 2.0 + LISSE + NEZ + 0.2,
            "à {v} m/s, le buggy n'a pas touché : z = {z}"
        );
        assert!(z > 1.5, "à {v} m/s, le buggy a traversé : z = {z}");
        assert_eq!(
            drapeaux[obstacle.index as usize] & body_state_flags::DEFORMED != 0,
            !garde.is_empty(),
            "à {v} m/s"
        );
    }
    for voie in 1..VITESSES.len() {
        assert!(
            lisse(1, voie) > lisse(1, voie - 1),
            "{} m/s ne plie pas plus que {} m/s",
            VITESSES[voie],
            VITESSES[voie - 1]
        );
    }
    assert!(
        lisse(1, 1) >= VISIBLE,
        "à 12 m/s, la lisse garde {} m",
        lisse(1, 1)
    );
    assert!(
        lisse(0, 1) < lisse(1, 1),
        "la tôle se marque plus que l'acier plein"
    );
    let [_, dessin] = dessins(&barriere, &gardes[VITESSES.len() + 1]);
    assert!(dessin.plus >= VISIBLE, "à 12 m/s, le dessin : {dessin:?}");
}
