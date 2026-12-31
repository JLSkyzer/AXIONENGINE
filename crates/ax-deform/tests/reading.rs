//! T-1746 — ce qu'un mod lit de la tôle (23.2, ADR-243 D16) : déplacement moyen et maximal, déformation relative, déchirures, au
//! repos comme endormi, et ce qu'une réparation en laisse.

mod support;

use ax_deform::{AssemblyReading, Clock, DeformLevel, DeformStore, Serial};
use support::*;

const TICK: f32 = 0.05;

fn norm(v: [f32; 3]) -> f32 {
    (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt()
}

/// Une voiture dont le capot a pris trois coups ; l'aile et la caisse sont intactes.
fn struck() -> DeformStore {
    let mut store = store_of(settings(false), 1);
    for seq in 1..=3 {
        let hit = Hit {
            seq,
            region: 0,
            point: [0.3, 0.95, 1.6 + seq as f32 * 0.05],
            normal: [0, 0],
            energy: 4.0e4,
            stress: 1.0e9,
            area: 0.03,
        };
        assert!(store.queue(handle(0), hit.round()));
    }
    store.step(Clock::Simulation, TICK, None, &Serial);
    store
}

fn read(store: &DeformStore) -> AssemblyReading {
    store.reading(handle(0)).expect("assembly déclarée")
}

#[test]
fn t1746_une_tole_intacte_se_lit_a_zero() {
    let store = store_of(settings(false), 1);
    let reading = read(&store);
    assert_eq!(reading.level, DeformLevel::default());
    assert_eq!(reading.regions.len(), 3);
    for (rank, region) in reading.regions.iter().enumerate() {
        assert_eq!(usize::from(region.part), rank);
        assert_eq!((region.mean, region.max, region.strain), (0.0, 0.0, 0.0));
        assert_eq!((region.torn, region.ruptured), (0, false));
        let moved = store.displacement(handle(0), rank as u16).expect("région");
        assert_eq!(
            moved.len(),
            region
                .res
                .iter()
                .map(|r| usize::from(*r))
                .product::<usize>()
        );
        assert!(moved.iter().all(|d| *d == [0.0; 3]));
    }
    assert!(store.reading(handle(9)).is_none());
    assert!(store.displacement(handle(9), 0).is_none());
    assert!(store.displacement(handle(0), 3).is_none());
}

#[test]
fn t1746_une_bosse_se_lit_en_metres_et_survit_au_sommeil() {
    let mut store = struck();
    let reading = read(&store);
    let hood = reading.regions[0];
    let moved = store.displacement(handle(0), 0).expect("capot");
    let largest = moved.iter().copied().map(norm).fold(0.0, f32::max);
    assert!(largest > 0.01, "le capot n'a pas bougé : {largest} m");
    assert_eq!(hood.max, largest);
    let mean = moved.iter().copied().map(norm).sum::<f32>() / moved.len() as f32;
    assert!((hood.mean - mean).abs() < 1.0e-5 && hood.mean < hood.max);

    // L'arête la plus étirée, cherchée sans passer par la grille du code : deux nœuds voisins sur un axe.
    let [x, y, _] = hood.res.map(usize::from);
    let cell = store.definition(handle(0)).expect("assembly").regions()[0]
        .lattice()
        .cell();
    let mut strain = 0.0f32;
    for (a, first) in moved.iter().enumerate() {
        for (b, second) in moved.iter().enumerate() {
            let place = |n: usize| [n % x, n / x % y, n / (x * y)];
            let (p, q) = (place(a), place(b));
            let apart: [usize; 3] = std::array::from_fn(|c| p[c].abs_diff(q[c]));
            if apart.iter().sum::<usize>() == 1 {
                let axis = apart.iter().position(|d| *d == 1).expect("un axe");
                let stretch = norm(std::array::from_fn(|c| second[c] - first[c])) / cell[axis];
                strain = strain.max(stretch);
            }
        }
    }
    assert!((hood.strain - strain).abs() < 1.0e-5 && strain > 0.0);
    for intact in &reading.regions[1..] {
        assert_eq!((intact.max, intact.torn), (0.0, 0));
    }

    // Endormie, elle se lit pareil, sans se réveiller.
    assert!(store.rest(handle(0)));
    assert_eq!(store.awake(), 0);
    assert_eq!(read(&store), reading);
    assert_eq!(store.displacement(handle(0), 0).expect("capot"), moved);
    assert_eq!(store.awake(), 0);
}

#[test]
fn t1746_redresser_se_lit_aussitot() {
    let mut store = struck();
    let before = read(&store).regions[0].max;
    store.repair(handle(0), Some(0), 0.5).expect("réparation");
    let half = read(&store).regions[0].max;
    assert!(half > 0.0 && half < before * 0.6, "{before} puis {half} m");
    store.repair(handle(0), Some(0), 1.0).expect("réparation");
    let flat = read(&store).regions[0];
    assert_eq!((flat.mean, flat.max, flat.strain), (0.0, 0.0, 0.0));
}

/// Un choc sous la limite du matériau ne laisse rien, mais tant qu'elle n'est pas revenue la tôle se lit enfoncée.
#[test]
fn t1746_l_elastique_se_lit_tant_qu_il_dure() {
    let mut store = DeformStore::new(settings(true));
    let definition = block([9, 9, 9], [1.0; 3], 0.2);
    store.declare(handle(0), definition, Clock::Simulation);
    let hit = Hit {
        seq: 1,
        region: 0,
        point: [0.0, 1.0, 0.0],
        normal: [0, 0],
        energy: 2.0e5,
        stress: 2.0e8,
        area: 0.03,
    };
    assert!(store.queue(handle(0), hit.round()));
    store.step(Clock::Simulation, 0.0, None, &Serial);
    assert!(store
        .plastic(handle(0), 0)
        .expect("région")
        .iter()
        .all(|n| *n == [0; 3]));
    let peak = store
        .elastic(handle(0), 0)
        .into_iter()
        .map(norm)
        .fold(0.0, f32::max);
    let sprung = read(&store).regions[0];
    assert!(peak > 0.01 && sprung.max == peak, "{peak} {}", sprung.max);
    let field = store.displacement(handle(0), 0).expect("région");
    assert_eq!(field, store.elastic(handle(0), 0));
    for _ in 0..200 {
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    assert_eq!(read(&store).regions[0].max, 0.0);
}

#[test]
fn t1746_le_niveau_lu_est_celui_de_l_assembly() {
    let mut store = store_of(settings(true), 1);
    store.set_level(DeformLevel::High);
    assert_eq!(read(&store).level, DeformLevel::High);
    assert!(store.set_assembly_level(handle(0), Some(DeformLevel::Low)));
    assert_eq!(read(&store).level, DeformLevel::Low);
}
