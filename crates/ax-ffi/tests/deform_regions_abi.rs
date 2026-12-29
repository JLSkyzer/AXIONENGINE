//! T-1548 — une assembly naît avec les régions que le compilateur a écrites (ADR-245 D6) : la source compilée, l'asset chargé avec
//! `NODE | PHYS` comme au serveur, la definition compilée, puis `CREATE_ASSEMBLY` et des impacts, à travers la vraie frontière.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/caisse.rs"]
mod caisse;
mod common;

use ax_model::dm::commands::{create_assembly_flags, opcode, RefitColliders};
use axion_native::abi::{
    axion_deform_apply, axion_deform_replay, axion_init, AXION_E_INVALID_HANDLE, AXION_OK,
    AXION_SIDE_SERVER,
};
use caisse::{create, digest, inscrire, last_error, materials, strike, tick};

#[test]
fn t1548_une_assembly_nait_avec_les_regions_de_son_asset() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);

    // Sans table de matériaux, l'assembly existe mais n'a pas de champ, et c'est dit.
    let (bare, command) = create(1, 0);
    tick(ctx, &[command]);
    assert!(last_error(ctx).contains("E-8010"), "{}", last_error(ctx));
    assert_eq!(digest(ctx, bare), Err(AXION_E_INVALID_HANDLE));

    // La table du même flux se lit avant la création, où qu'elle soit.
    let (first, a) = create(2, 0);
    let (second, b) = create(3, 0);
    tick(ctx, &[a, b, materials(2.5e8)]);
    assert_eq!(digest(ctx, first), Ok(Vec::new()), "un champ, intact");
    strike(ctx, axion_deform_apply, first);
    let marked = digest(ctx, first).expect("champ");
    assert!(!marked.is_empty());
    assert_eq!(digest(ctx, second), Ok(Vec::new()));
    strike(ctx, axion_deform_apply, second);
    assert_eq!(digest(ctx, second).expect("champ"), marked);

    // Un proxy n'avance qu'au rejeu : l'horloge de la simulation ne le touche pas.
    let (proxy, command) = create(4, create_assembly_flags::KINEMATIC);
    tick(ctx, &[command]);
    strike(ctx, axion_deform_apply, proxy);
    assert_eq!(digest(ctx, proxy), Ok(Vec::new()));
    strike(ctx, axion_deform_replay, proxy);
    assert_eq!(digest(ctx, proxy).expect("champ"), marked);

    // Une autre table : les assemblies d'avant gardent leur acier, les suivantes prennent le neuf, plus dur.
    let (hard, command) = create(5, 0);
    tick(ctx, &[materials(3.9e9), command]);
    strike(ctx, axion_deform_apply, hard);
    assert_ne!(digest(ctx, hard).expect("champ"), marked);
    assert_eq!(digest(ctx, first).expect("champ"), marked);

    // T-1416 — la collision suit les régions de l'asset, sans que la definition n'en dise rien (ADR-238 D8).
    let mut refit = [first.index.to_le_bytes(), first.generation.to_le_bytes()].concat();
    refit.extend_from_slice(&u32::from(RefitColliders::ALL).to_le_bytes());
    assert_eq!(tick(ctx, &[(opcode::REFIT_COLLIDERS, refit)]), 1);
}
