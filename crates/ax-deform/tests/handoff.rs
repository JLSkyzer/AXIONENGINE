//! Le champ reçoit les impacts que C-35 lui rend (ADR-236 D5, ADR-245 D7) : un choc sur une pièce pavée est mis en attente sur la
//! tuile qu'il frappe et sur ses voisines que sa portée atteint. Essai de T-1372 (la répartition rend ses impacts à C-42).

mod support;

use ax_asset::deform::Affine;
use ax_deform::{
    Clock, DeformDefinition, DeformMaterial, DeformStore, RegionDef, RegionPlace, Serial,
    MAX_NEIGHBOURS,
};
use ax_det::DentMaterial;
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

/// Un repère rigide de l'asset : un demi-tour autour de `y`, puis une translation.
fn half_turn(translation: [f64; 3]) -> Affine {
    Affine {
        linear: [[-1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, -1.0]],
        translation,
    }
}

fn place(to_asset: Affine, body: u32) -> Option<RegionPlace> {
    Some(RegionPlace {
        to_asset,
        to_region: to_asset.inverse().expect("rigide"),
        body,
    })
}

fn piece(name: u64, part: u16) -> RegionDef {
    let mut desc = desc([9; 3], [0.0; 3], [1.0; 3]);
    desc.name_hash = name;
    desc.part = part;
    RegionDef::new(&desc, &STEEL, &[0; 92]).expect("région")
}

fn moves(store: &DeformStore, region: u16) -> Vec<ax_det::Step3> {
    store.plastic(handle(0), region).expect("région")
}

/// T-1615 (A415) — un choc creuse aussi les autres pièces du même corps qui sont là : le châssis percuté, la carrosserie posée
/// dessus dans un autre repère. Ni ce qu'un joint détache, ni ce qui est loin.
#[test]
fn t1615_un_choc_creuse_les_pieces_du_meme_corps_a_sa_portee() {
    let mut store = DeformStore::new(settings(false));
    let definition =
        DeformDefinition::new(vec![piece(1, 0), piece(2, 1), piece(3, 2), piece(4, 3)])
            .expect("definition")
            .with_places(vec![
                place(Affine::IDENTITY, 0),
                // Au même endroit, dans un repère tourné d'un demi-tour.
                place(half_turn([0.0; 3]), 0),
                // Au même endroit, sur un autre corps.
                place(Affine::IDENTITY, 1),
                // Du même corps, à dix mètres.
                place(half_turn([10.0, 0.0, 0.0]), 0),
            ])
            .expect("places");
    store.declare(handle(0), Arc::new(definition), Clock::Simulation);
    assert_eq!(store.queue_tiled(handle(0), blow(1, 0.75, 0)), 2);
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!((store.stats().applied, store.stats().refused), (2, 0));

    let (hit, beside) = (moves(&store, 0), moves(&store, 1));
    assert!(hit.iter().any(|step| *step != ax_det::Step3::default()));
    // Le même creux au même endroit de l'asset : le nœud (x, y, z) de l'un est (8 - x, y, 8 - z) de l'autre.
    for z in 0..9 {
        for y in 0..9 {
            for x in 0..9 {
                let a = hit[x + 9 * (y + 9 * z)];
                let b = beside[(8 - x) + 9 * (y + 9 * (8 - z))];
                for (got, wanted) in b.iter().zip([-a[0], a[1], -a[2]]) {
                    assert!(
                        (got - wanted).abs() <= 1,
                        "nœud {x} {y} {z} : {a:?} contre {b:?}"
                    );
                }
            }
        }
    }
    for region in [2, 3] {
        assert!(moves(&store, region)
            .iter()
            .all(|step| *step == ax_det::Step3::default()));
    }
}

/// T-1615 — chaque pièce cède selon son matériau : sous un choc qui marque l'acier, une pièce dure à côté garde sa forme.
#[test]
fn t1615_chaque_piece_cede_selon_son_materiau() {
    let hard = DeformMaterial {
        dent: DentMaterial {
            yield_strength: 1.0e12,
            ..STEEL.dent
        },
        ..STEEL
    };
    let mut other = desc([9; 3], [0.0; 3], [1.0; 3]);
    other.name_hash = 2;
    let definition = DeformDefinition::new(vec![
        piece(1, 0),
        RegionDef::new(&other, &hard, &[0; 92]).expect("région"),
    ])
    .expect("definition")
    .with_places(vec![place(Affine::IDENTITY, 0); 2])
    .expect("places");
    let mut store = DeformStore::new(settings(false));
    store.declare(handle(0), Arc::new(definition), Clock::Simulation);
    assert_eq!(store.queue_tiled(handle(0), blow(1, 0.0, 0)), 2);
    store.step(Clock::Simulation, TICK, None, &Serial);
    let marked = |region| {
        moves(&store, region)
            .iter()
            .any(|step| *step != ax_det::Step3::default())
    };
    assert!(marked(0) && !marked(1));
}

/// T-1636 — une pièce rigide (`no_deform`, R-595) ne se creuse pas, et ce qui la touche se creuse quand même : un choc qu'elle prend
/// n'est pas un refus, son champ reste nul, et le rang des autres régions ne bouge pas.
#[test]
fn t1636_une_piece_rigide_ne_se_creuse_pas() {
    let mut store = DeformStore::new(settings(false));
    // Deux tuiles d'une pièce, et une pièce rigide au même endroit que la première.
    let declared = |rigid: bool| {
        let regions = vec![tile(0.0, 1, 0), tile(2.0, 1, 0), tile(0.0, 2, 1)];
        DeformDefinition::new(regions)
            .expect("definition")
            .with_places(vec![place(Affine::IDENTITY, 0); 3])
            .expect("places")
            .with_rigid(|rank| rigid && rank == 2)
    };
    let definition = declared(true);
    assert_eq!(
        definition
            .regions()
            .iter()
            .map(RegionDef::held)
            .collect::<Vec<_>>(),
        [false, false, true]
    );
    assert!((0..9 * 9 * 9).all(|node| definition.regions()[2].anchored(node)));
    store.declare(handle(0), Arc::new(definition), Clock::Simulation);
    store.declare(handle(1), Arc::new(declared(false)), Clock::Simulation);
    let marked = |store: &DeformStore, assembly, region| {
        let steps = store.plastic(handle(assembly), region).expect("région");
        steps.iter().any(|step| *step != ax_det::Step3::default())
    };

    // Frappée, la pièce rigide laisse sa part à celle qui la touche ; l'autre, qui n'est pas rigide, se creuse aussi.
    assert_eq!(store.queue_tiled(handle(0), blow(1, 0.0, 2)), 1);
    assert_eq!(store.queue_tiled(handle(1), blow(1, 0.0, 2)), 2);
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert!(marked(&store, 0, 0) && !marked(&store, 0, 1) && !marked(&store, 0, 2));
    assert!(marked(&store, 1, 0) && marked(&store, 1, 2));

    // Un impact qu'on lui adresse seule, comme un rejeu : rien, et rien n'est compté comme refusé.
    let refused = *store.stats();
    assert!(!store.queue(handle(0), blow(2, 0.0, 2)));
    assert_eq!(*store.stats(), refused);
    // Une assembly entièrement rigide ne met rien en attente.
    let whole = declared(false).with_rigid(|_| true);
    store.declare(handle(2), Arc::new(whole), Clock::Simulation);
    assert_eq!(store.queue_tiled(handle(2), blow(1, 0.0, 0)), 0);
    assert_eq!(*store.stats(), refused);
}

/// T-1615 — un choc n'envoie pas une copie à chacune des mille petites pièces d'un endroit : les plus touchées d'abord, 32 au plus.
#[test]
fn t1615_les_copies_d_un_choc_sont_bornees() {
    let count = 50usize;
    let regions = (0..count).map(|rank| piece(rank as u64 + 1, 0)).collect();
    // Les pièces s'éloignent du choc : les dernières sont les moins touchées.
    let places = (0..count)
        .map(|rank| {
            place(
                Affine {
                    translation: [rank as f64 * 0.0005, 0.0, 0.0],
                    ..Affine::IDENTITY
                },
                0,
            )
        })
        .collect();
    let definition = DeformDefinition::new(regions)
        .expect("definition")
        .with_places(places)
        .expect("places");
    let copies = definition.copies(&blow(1, -1.0, 0));
    assert_eq!(copies.len(), 1 + MAX_NEIGHBOURS);
    let mut ranks: Vec<_> = copies.iter().map(|copy| copy.codes().region).collect();
    assert_eq!(ranks[0], 0, "la pièce frappée d'abord");
    ranks.sort_unstable();
    ranks.dedup();
    assert_eq!(ranks.len(), copies.len(), "une copie par région");
    assert!(copies.iter().all(|copy| copy.codes().seq == 1));
}

/// Une place par région, ou aucune.
#[test]
fn t1615_des_places_qui_ne_vont_pas_aux_regions_se_refusent() {
    let definition = DeformDefinition::new(vec![piece(1, 0)]).expect("definition");
    assert!(definition.with_places(vec![None; 2]).is_err());
}
