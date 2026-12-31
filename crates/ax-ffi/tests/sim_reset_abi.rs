//! T-1758 — la simulation d'un serveur finit avec lui (R-2286, ADR-251), par la vraie frontière et sans jeu.
//!
//! Sur un client, le contexte natif vit autant que le jeu : le monde solo suivant y retrouvait les engins et le terrain du
//! précédent, et un engin rouvert naissait sur son propre fantôme, qui l'expulsait et le cabossait.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/choc.rs"]
mod choc;
mod common;

use ax_model::buffer::{BufferKind, HEADER_BYTES};
use ax_model::dm::commands::opcode;
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::BodyState;
use axion_native::abi::{
    axion_deform_digest, axion_init, axion_metrics_export, axion_sim_reset, axion_sim_submit,
    AXION_E_INVALID_HANDLE, AXION_OK, AXION_SIDE_CLIENT,
};
use choc::{
    defn_buggy, inscrire, jouer, joueurs, materiaux, modele, mur, vitesse, ASSET, DEFINITION,
    MUR_Z, NEZ, TOLE,
};
use common::{acquerir, creation, relacher};

/// La place de chaque corps du dernier tick, par rang de handle.
fn places(ctx: u64, count: usize) -> Vec<(u32, [f64; 3])> {
    let output = acquerir(ctx, BufferKind::SimOut, 0);
    // SAFETY: le tampon est acquis, et la lecture finit avant qu'il ne soit rendu.
    let bytes = unsafe {
        std::slice::from_raw_parts(output.ptr, usize::try_from(output.capacity).unwrap())
    };
    let places = (0..count)
        .map(|rang| {
            let at = HEADER_BYTES + rang * BodyState::BYTES;
            let index = u32::from_le_bytes(bytes[at..at + 4].try_into().expect("rang"));
            let axe = |i: usize| {
                let at = at + 8 + i * 8;
                f64::from_le_bytes(bytes[at..at + 8].try_into().expect("position"))
            };
            (index, [axe(0), axe(1), axe(2)])
        })
        .collect();
    relacher(ctx, output);
    places
}

/// L'empreinte du champ d'une assembly, ou le refus.
fn empreinte(ctx: u64, handle: Handle) -> Result<usize, i32> {
    let raw = u64::from(handle.index) | u64::from(handle.generation) << 32;
    let (mut out, mut length) = ([0u8; 4096], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code =
        unsafe { axion_deform_digest(ctx, raw, out.as_mut_ptr(), out.len(), &raw mut length) };
    if code == AXION_OK {
        Ok(length)
    } else {
        Err(code)
    }
}

/// Les cycles que le natif a dû clore lui-même, faute d'avoir été lus (R-282).
fn cycles_laisses_ouverts(ctx: u64) -> String {
    let (mut out, mut length) = (vec![0u8; 1 << 20], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code = unsafe { axion_metrics_export(ctx, out.as_mut_ptr(), out.len(), &raw mut length) };
    assert_eq!(code, AXION_OK, "export");
    let export = String::from_utf8(out[..length].to_vec()).expect("export UTF-8");
    let ligne = export
        .lines()
        .find(|ligne| ligne.contains("\"axion.sim.unbalanced\""))
        .expect("la métrique des cycles");
    ligne
        .split("\"value\": ")
        .nth(1)
        .expect("champ value")
        .chars()
        .take_while(char::is_ascii_digit)
        .collect()
}

#[test]
fn t1758_un_serveur_neuf_ne_retrouve_rien_du_precedent() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_CLIENT, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(
        ctx,
        ASSET,
        &modele("buggy", ASSET),
        &[(DEFINITION, defn_buggy([TOLE; 3]))],
    );
    let naissance = |handle: Handle, position: [f64; 3]| {
        let spawn = WorldTransform {
            position,
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        (
            opcode::CREATE_ASSEMBLY,
            creation(handle, 0, spawn, DEFINITION, 0, None),
        )
    };
    let pas = |mut commands: Vec<(u32, Vec<u8>)>| {
        commands.push(joueurs(2));
        let count = jouer(ctx, &commands);
        places(ctx, count)
    };

    // Le premier monde : un buggy lancé contre un mur, un autre garé dans la voie d'à côté.
    let (lance, gare) = (Handle::new(1, 1), Handle::new(2, 1));
    let depart = [8.0, 100.0, MUR_Z + NEZ + 1.0];
    let place = [24.0, 100.0, 8.0];
    pas(vec![
        materiaux(),
        mur(0),
        naissance(lance, depart),
        naissance(gare, place),
    ]);
    pas(vec![vitesse(lance, -12.0)]);
    for _ in 0..30 {
        pas(Vec::new());
    }
    assert_eq!(pas(Vec::new()).len(), 2);
    assert!(
        empreinte(ctx, lance).expect("connu") > 0,
        "le mur a marqué la tôle"
    );

    // Le serveur s'arrête, au milieu d'un cycle ; un autre démarre dans le même contexte.
    // SAFETY: aucun pointeur.
    unsafe {
        assert_eq!(axion_sim_submit(ctx, 1, 0, 0), AXION_OK);
        assert_eq!(axion_sim_reset(ctx), AXION_OK);
        assert_eq!(axion_sim_reset(ctx), AXION_OK, "déjà vide : sans effet");
    }
    assert_eq!(
        empreinte(ctx, lance),
        Err(AXION_E_INVALID_HANDLE),
        "son champ"
    );
    assert_eq!(pas(Vec::new()), Vec::new(), "ses corps");
    assert_eq!(
        cycles_laisses_ouverts(ctx),
        "0",
        "le cycle interrompu est clos : le premier du serveur neuf n'a rien à rattraper"
    );

    // Le monde rouvert rend l'engin garé à sa place, sous un autre rang : il n'y a plus personne.
    let (rendu, neuf) = (Handle::new(7, 1), Handle::new(1, 1));
    pas(vec![
        materiaux(),
        naissance(rendu, place),
        naissance(neuf, depart),
    ]);
    let mut dernier = Vec::new();
    for _ in 0..20 {
        dernier = pas(Vec::new());
    }
    let ou = |places: &[(u32, [f64; 3])], handle: Handle| {
        places
            .iter()
            .find(|(index, _)| *index == handle.index)
            .expect("un corps")
            .1
    };
    let ecart =
        |a: [f64; 3], b: [f64; 3]| (0..3).map(|i| (a[i] - b[i]).powi(2)).sum::<f64>().sqrt();
    let derive = ecart(ou(&dernier, rendu), place);
    assert!(
        derive < 1.0e-3,
        "expulsé de {derive} m par le fantôme de l'ancien monde"
    );
    assert_eq!(empreinte(ctx, rendu), Ok(0), "ni cabossé");
    assert_eq!(
        empreinte(ctx, neuf),
        Ok(0),
        "ni l'ancien champ sous le même rang"
    );

    // Le mur non plus n'est plus là : ce monde ne l'a pas posé.
    pas(vec![vitesse(neuf, -12.0)]);
    for _ in 0..30 {
        dernier = pas(Vec::new());
    }
    let z = ou(&dernier, neuf)[2];
    assert!(z < 0.0, "arrêté à z = {z} par un mur que ce monde n'a pas");
    assert_eq!(empreinte(ctx, neuf), Ok(0));
}
