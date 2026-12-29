//! Le champ reçoit les impacts que C-35 lui rend (ADR-236 D5, ADR-245 D7) : un choc sur une pièce pavée est mis en attente sur la
//! tuile qu'il frappe et sur ses voisines que sa portée atteint. Essai de T-1372 (la répartition rend ses impacts à C-42).

mod support;

use ax_deform::{Clock, DeformDefinition, DeformStore, RegionDef, Serial};
use ax_model::dm::integrity::region_flags;
use std::sync::Arc;
use support::*;

const TICK: f32 = 0.05;

/// Une tuile d'une pièce (`name`), à `x` mètres, dans la part `part`.
fn tile(x: f32, name: u64, part: u16) -> RegionDef {
    let mut desc = desc([9; 3], [x, 0.0, 0.0], [1.0; 3]);
    desc.name_hash = name;
    desc.part = part;
    desc.flags = region_flags::TILED;
    RegionDef::new(&desc, &STEEL, &[0; 92]).expect("tuile")
}

fn store() -> DeformStore {
    let mut store = DeformStore::new(settings(false));
    // Trois tuiles d'une pièce, et une région d'une autre part au même endroit que la deuxième.
    let definition = DeformDefinition::new(vec![
        tile(0.0, 1, 0),
        tile(2.0, 1, 0),
        tile(4.0, 1, 0),
        tile(2.0, 2, 1),
    ])
    .expect("definition");
    store.declare(handle(0), Arc::new(definition), Clock::Simulation);
    store
}

fn blow(seq: u32, x: f32, region: u16) -> ax_det::QuantizedImpact {
    let mut hit = hit(seq, 1.0e5, 1.0e9);
    hit.point = [x, 0.0, 0.0];
    hit.region = region;
    hit.round()
}

#[test]
fn le_choc_au_bord_d_une_tuile_creuse_aussi_sa_voisine() {
    let mut store = store();
    // Au milieu de la première tuile : elle seule.
    assert_eq!(store.queue_tiled(handle(0), blow(1, 0.0, 0)), 1);
    // Au bord de la première et de la deuxième : les deux, chacune dans son champ.
    assert_eq!(store.queue_tiled(handle(0), blow(2, 0.98, 0)), 2);
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(
        store.stats().applied,
        3,
        "trois copies, trois impacts appliqués"
    );
    assert_eq!(store.stats().refused, 0);
    let moved = |region: u16| {
        store
            .plastic(handle(0), region)
            .expect("région")
            .iter()
            .any(|step| *step != ax_det::Step3::default())
    };
    assert!(
        moved(0) && moved(1),
        "la tuile frappée et sa voisine se creusent"
    );
    assert!(
        !moved(2) && !moved(3),
        "ni la troisième tuile ni l'autre pièce"
    );
}

#[test]
fn une_region_seule_reste_seule_et_l_inconnue_ne_prend_rien() {
    let mut store = store();
    // Une région d'une autre pièce, même point : elle seule.
    assert_eq!(store.queue_tiled(handle(0), blow(1, 0.98, 3)), 1);
    // Une assembly que le champ ne connaît pas.
    assert_eq!(store.queue_tiled(handle(9), blow(1, 0.0, 0)), 0);
    // Une région hors de la table : refusée et comptée, rien ne s'ajoute.
    assert_eq!(store.queue_tiled(handle(0), blow(2, 0.0, 40)), 0);
    assert_eq!(store.stats().refused, 1);
}
