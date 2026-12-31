//! T-1745 — deux tuiles d'une même pièce se lisent sans écart à leur couture, quoi que chacune ait corrigé pour elle (CAP-128, R-2282).

mod support;

use ax_deform::{
    Clock, DeformDefinition, DeformLevel, DeformStore, RegionDef, RegionError, Serial,
};
use ax_det::{dequantize_i8, DetRng, QuantizedImpact, Step3};
use ax_model::dm::deform::{DeformLayer, DeformPage};
use ax_model::dm::integrity::{region_flags, SeamNodeDesc};
use std::sync::Arc;
use support::*;

const TICK: f32 = 0.05;
const RES: [u8; 3] = [9, 5, 9];

/// Une tuile de 2 m, à `x` mètres.
fn tile(x: f32, max_disp: f32) -> RegionDef {
    let mut desc = desc(RES, [x, 0.0, 0.0], [1.0, 0.5, 1.0]);
    desc.flags = region_flags::TILED;
    // Un nom par tuile : la sauvegarde les retrouve par lui.
    desc.name_hash = 1 + x.to_bits() as u64;
    desc.max_disp = max_disp;
    let nodes = usize::from(RES[0]) * usize::from(RES[1]) * usize::from(RES[2]);
    RegionDef::new(&desc, &STEEL, &vec![0; nodes.div_ceil(8)]).expect("tuile")
}

/// Les nœuds de la face commune : le rang chez la première tuile, puis chez la seconde.
fn shared() -> impl Iterator<Item = (usize, usize)> {
    let [x, y, z] = RES.map(usize::from);
    (0..y * z).map(move |row| (row * x + x - 1, row * x))
}

fn seams() -> Vec<SeamNodeDesc> {
    shared()
        .map(|(owner, node)| SeamNodeDesc {
            region: 1,
            node: node as u16,
            owner_region: 0,
            owner_node: owner as u16,
        })
        .collect()
}

/// Deux tuiles voisines, dont les déplacements maximaux peuvent différer.
fn pair(second_max: f32) -> Arc<DeformDefinition> {
    let definition = DeformDefinition::new(vec![tile(0.0, 0.4), tile(2.0, second_max)])
        .and_then(|definition| definition.with_seams(&seams()))
        .expect("definition");
    Arc::new(definition)
}

fn store_of_pair(second_max: f32, shown: bool) -> DeformStore {
    let mut store = DeformStore::new(settings(shown));
    store.set_level(DeformLevel::Ultra);
    store.declare(handle(0), pair(second_max), Clock::Simulation);
    store
}

/// Des chocs violents autour de la couture, assez pour retourner des cellules d'un côté et pas de l'autre.
fn beat(seed: u64, count: u32) -> Vec<QuantizedImpact> {
    let mut rng = DetRng::from_state(seed);
    (1..=count)
        .map(|seq| {
            let mut around = |half: f32| (rng.next_f32() * 2.0 - 1.0) * half;
            let point = [1.0 + around(0.5), around(0.5), around(0.9)];
            Hit {
                seq,
                region: u16::from(point[0] > 1.0),
                point,
                normal: [0, 0].map(|_: i32| (rng.next_bounded(65_535) as i32 - 32_767) as i16),
                energy: 5.0e6 + rng.next_f32() * 2.0e7,
                stress: 1.0e10,
                area: 0.05 + rng.next_f32() * 0.2,
            }
            .round()
        })
        .collect()
}

fn raw(store: &DeformStore) -> [Vec<Step3>; 2] {
    [0, 1].map(|region| store.plastic(handle(0), region).expect("région"))
}

/// Ce que lisent les colliders et ce qui est monté sur la tôle ; une région plate se lit vide.
fn read(store: &DeformStore) -> [Vec<Step3>; 2] {
    let mut out = Vec::new();
    store.read_plastic(handle(0), &mut out).expect("assembly");
    let nodes = RES.iter().map(|r| usize::from(*r)).product();
    [0, 1].map(|region: usize| {
        if out[region].is_empty() {
            vec![[0; 3]; nodes]
        } else {
            out[region].clone()
        }
    })
}

/// Un écran : ce que les pages écrites y laissent.
struct Screen([Vec<Step3>; 2]);

impl Screen {
    fn new() -> Self {
        let nodes = RES.iter().map(|r| usize::from(*r)).product();
        Self([0, 1].map(|_| vec![[0; 3]; nodes]))
    }

    fn receive(&mut self, store: &mut DeformStore) {
        let mut bytes = Vec::new();
        store.write_pages(usize::MAX, &mut bytes);
        let mut rest = &bytes[..];
        while !rest.is_empty() {
            let (page, used) = DeformPage::read_le(rest).expect("page");
            rest = &rest[used..];
            if page.layer == DeformLayer::Plastic {
                assert_eq!(page.res, RES);
                for n in 0..usize::from(page.count) {
                    self.0[usize::from(page.region)][usize::from(page.page) * 256 + n] =
                        core::array::from_fn(|c| page.data[n * 4 + c] as i8);
                }
            }
        }
    }
}

/// Le plus grand écart de la couture, en mètres.
fn gap(store: &DeformStore, [a, b]: &[Vec<Step3>; 2]) -> f32 {
    let definition = store.definition(handle(0)).expect("assembly");
    let steps = [0, 1].map(|region: usize| definition.regions()[region].law().step());
    shared()
        .flat_map(|(owner, node)| (0..3).map(move |c| (a[owner][c], b[node][c])))
        .map(|(a, b)| (dequantize_i8(a, steps[0]) - dequantize_i8(b, steps[1])).abs())
        .fold(0.0, f32::max)
}

#[test]
fn t1745_une_couture_se_lit_sous_son_proprietaire() {
    for second_max in [0.4, 0.3] {
        let mut store = store_of_pair(second_max, true);
        let mut screen = Screen::new();
        let half_step = 0.4 / 127.0 * 0.5;
        let mut widest = 0.0f32;
        for (rank, impact) in beat(7, 60).into_iter().enumerate() {
            assert!(store.queue_tiled(handle(0), impact) > 0);
            store.step(Clock::Simulation, TICK, None, &Serial);
            screen.receive(&mut store);
            widest = widest.max(gap(&store, &raw(&store)));
            let seen = read(&store);
            let allowed = if second_max == 0.4 { 0.0 } else { half_step };
            // Au-delà du déplacement que la seconde tuile sait écrire, la valeur s'arrête à sa borne.
            let reach = seen[0].iter().flatten().map(|c| i32::from(*c).abs()).max();
            if second_max == 0.4 || reach.unwrap_or(0) as f32 * 0.4 / 127.0 <= second_max {
                assert!(gap(&store, &seen) <= allowed, "choc {rank}");
            }
            assert_eq!(screen.0, seen, "choc {rank} : l'écran et les lecteurs");
        }
        assert!(store.stats().inverted_cells > 0);
        assert!(
            widest > 0.05,
            "l'essai ne juge rien : {widest} m d'écart au champ"
        );

        // Réparée, la couture revient à plat des deux côtés, à l'écran aussi.
        store.repair(handle(0), None, 1.0).expect("réparée");
        screen.receive(&mut store);
        assert_eq!(gap(&store, &read(&store)), 0.0);
        assert!(screen.0.iter().flatten().all(|q| *q == [0; 3]));
    }
}

/// Une tuile sans bosse montre quand même la couture de sa voisine, la garde, et la rend quand la voisine est réparée.
#[test]
fn t1745_une_tuile_plate_montre_la_couture_de_sa_voisine() {
    let mut store = store_of_pair(0.4, true);
    let mut screen = Screen::new();
    let mut blow = hit(1, 1.0e5, 1.0e9);
    blow.point = [0.95, 0.0, 0.0];
    // Mis en attente sur la première tuile seulement, comme si la mémoire de la seconde avait manqué.
    assert!(store.queue(handle(0), blow.round()));
    for _ in 0..200 {
        store.step(Clock::Simulation, TICK, None, &Serial);
        screen.receive(&mut store);
    }
    assert!(raw(&store)[1].iter().all(|q| *q == [0; 3]));
    let seen = read(&store);
    assert!(shared().any(|(_, node)| seen[1][node] != [0; 3]));
    assert_eq!(gap(&store, &seen), 0.0);
    assert_eq!(screen.0, seen);

    store.repair(handle(0), None, 1.0).expect("réparée");
    for _ in 0..200 {
        store.step(Clock::Simulation, TICK, None, &Serial);
        screen.receive(&mut store);
    }
    assert!(screen.0.iter().flatten().all(|q| *q == [0; 3]));
    assert!(!store.is_deformed(handle(0)), "le champ se rend");
    assert_eq!(store.memory().used_bytes(), 0);
}

/// Le champ autoritatif ne sait rien des coutures : son empreinte et sa sauvegarde sont les mêmes avec et sans.
#[test]
fn t1745_l_empreinte_et_la_sauvegarde_ne_changent_pas() {
    let bare = DeformDefinition::new(vec![tile(0.0, 0.4), tile(2.0, 0.4)]).expect("definition");
    let mut stores = [pair(0.4), Arc::new(bare)].map(|definition| {
        let mut store = DeformStore::new(settings(false));
        store.declare(handle(0), definition, Clock::Simulation);
        store
    });
    let mut written = [Vec::new(), Vec::new()];
    for (store, out) in stores.iter_mut().zip(&mut written) {
        for impact in beat(7, 60) {
            store.queue_tiled(handle(0), impact);
        }
        store.step(Clock::Simulation, TICK, None, &Serial);
        assert!(store.write_snapshot(handle(0), None, out));
    }
    assert_eq!(written[0], written[1]);
    assert_eq!(stores[0].digest(handle(0)), stores[1].digest(handle(0)));
    assert_eq!(raw(&stores[0]), raw(&stores[1]));
    // Relue de loin, la même sauvegarde montre la même couture.
    let mut far = store_of_pair(0.4, true);
    // La portée « relu par nom », que Java pose en la gardant.
    written[0][1] = 2;
    far.restore_snapshot(handle(0), &written[0]).expect("relue");
    let mut screen = Screen::new();
    screen.receive(&mut far);
    assert_eq!(read(&far), read(&stores[0]));
    assert_eq!(screen.0, read(&stores[0]));
}

#[test]
fn t1745_une_table_de_coutures_incoherente_se_refuse() {
    let refused = |change: &dyn Fn(&mut SeamNodeDesc)| {
        let mut table = seams();
        change(&mut table[3]);
        DeformDefinition::new(vec![tile(0.0, 0.4), tile(2.0, 0.4)])
            .and_then(|definition| definition.with_seams(&table))
            .err()
    };
    assert_eq!(refused(&|_| {}), None);
    let nodes = 9 * 5 * 9;
    for change in [
        &(|seam: &mut SeamNodeDesc| seam.region = 2) as &dyn Fn(&mut SeamNodeDesc),
        &|seam| seam.node = nodes,
        &|seam| seam.owner_node = nodes,
        &|seam| seam.owner_region = 1,
    ] {
        assert_eq!(refused(change), Some(RegionError::Seams));
    }
}
