//! Les traits des overlays de déformation `deform_lattice`, `deform_heat` et `strain` (C-67, ADR-249) : T-1722 à T-1725.

mod support;

use ax_deform::debug::{region_lines, RegionLines, STRAIN_FULL};
use ax_deform::{Clock, DeformDefinition, DeformStore, RegionDef, Serial};
use ax_model::dm::debug::{deform_flags, overlay, DebugSegment};
use ax_model::dm::integrity::region_flags;
use std::sync::Arc;
use support::*;

const TICK: f32 = 0.05;

/// Un bloc de 5 × 4 × 3 nœuds, mailles de 0,25, 0,5 et 0,5 m, dont la face x = 0 est ancrée.
const RES: [u8; 3] = [5, 4, 3];
const HALF: [f32; 3] = [0.5, 0.75, 0.5];

/// Arêtes d'une grille `RES` : le long de x, de y, puis de z.
const EDGES: usize = 4 * 4 * 3 + 5 * 3 * 3 + 5 * 4 * 2;

/// Nœuds de la face x = 0.
const ANCHORED: usize = 4 * 3;

fn store() -> DeformStore {
    let desc = desc(RES, [0.0; 3], HALF);
    let region = RegionDef::new(&desc, &STEEL, &welded(RES)).expect("région saine");
    let mut store = DeformStore::new(settings(false));
    let definition = DeformDefinition::new(vec![region]).expect("definition");
    store.declare(handle(0), Arc::new(definition), Clock::Simulation);
    store
}

fn strike(store: &mut DeformStore, energy: f32) {
    strike_at(store, 1, energy);
}

fn strike_at(store: &mut DeformStore, seq: u32, energy: f32) {
    let impact = hit(seq, energy, 1.0e9).round();
    assert!(store.queue(handle(0), impact));
    store.step(Clock::Simulation, TICK, None, &Serial);
}

/// Les segments des plages d'un overlay dont les drapeaux (hors région) sont `flags`.
fn segments(lines: &[RegionLines], flags: u32) -> Vec<DebugSegment> {
    lines
        .iter()
        .filter(|l| l.flags & !deform_flags::REGION_MASK == flags)
        .flat_map(|l| l.segments.iter().copied())
        .collect()
}

fn length(s: &DebugSegment) -> f32 {
    (0..3)
        .map(|c| (s.b[c] - s.a[c]).powi(2))
        .sum::<f32>()
        .sqrt()
}

fn levels(lines: &[RegionLines]) -> Vec<u32> {
    let mut out: Vec<u32> = lines
        .iter()
        .map(|l| l.flags & deform_flags::LEVEL_MASK)
        .collect();
    out.sort_unstable();
    out.dedup();
    out
}

/// T-1722 — à plat, `deform_lattice` trace la grille au repos et une croix à chaque nœud ancré, sans trait de déplacement.
#[test]
fn t1722_le_lattice_a_plat_est_la_grille_au_repos() {
    let store = store();
    let lines = region_lines(&store, handle(0), overlay::DEFORM_LATTICE);
    assert!(lines
        .iter()
        .all(|l| l.overlay == overlay::rank(overlay::DEFORM_LATTICE) && l.region == 0));

    let edges = segments(&lines, 0);
    assert_eq!(edges.len(), EDGES, "toutes les arêtes, une fois chacune");
    // Chaque arête est le long d'un axe, à la longueur d'une maille, et dans la boîte.
    let cells = [0.25, 0.5, 0.5];
    for edge in &edges {
        let axis = (0..3).find(|c| edge.a[*c] != edge.b[*c]).expect("un axe");
        assert!((length(edge) - cells[axis]).abs() < 1e-6, "{edge:?}");
        for end in [edge.a, edge.b] {
            assert!((0..3).all(|c| end[c].abs() <= HALF[c] + 1e-6), "{edge:?}");
        }
    }
    let crosses = segments(&lines, deform_flags::ANCHORED);
    assert_eq!(
        crosses.len(),
        3 * ANCHORED,
        "une croix de trois traits par nœud ancré"
    );
    for cross in crosses {
        assert!(
            ((cross.a[0] + cross.b[0]) * 0.5 + HALF[0]).abs() < 1e-6,
            "face x = 0 : {cross:?}"
        );
    }
    assert!(segments(&lines, deform_flags::MOVED).is_empty());
    // Sans masque, ou pour une assembly inconnue, rien.
    assert!(region_lines(&store, handle(0), 0).is_empty());
    assert!(region_lines(&store, handle(7), overlay::DEFORM_LATTICE).is_empty());
}

/// T-1723 — après un choc, les arêtes sont à la position déformée et chaque nœud qui a bougé d'un pas a son trait, du repos à
/// sa place ; un nœud ancré n'en a pas ; la lecture ne change rien.
#[test]
fn t1723_un_noeud_qui_a_bouge_a_son_trait_du_repos_a_sa_place() {
    let mut store = store();
    strike(&mut store, 2.0e4);
    let before = store.plastic(handle(0), 0).expect("champ");
    let moved_nodes = before.iter().filter(|q| **q != [0; 3]).count();
    assert!(moved_nodes > 0, "le choc a creusé");

    let lines = region_lines(&store, handle(0), overlay::DEFORM_LATTICE);
    let traits = segments(&lines, deform_flags::MOVED);
    assert_eq!(traits.len(), moved_nodes);
    let definition = Arc::clone(store.definition(handle(0)).expect("definition"));
    let region = &definition.regions()[0];
    let step = region.law().step();
    for (node, q) in before.iter().enumerate().filter(|(_, q)| **q != [0; 3]) {
        let (x, y, z) = (node % 5, node / 5 % 4, node / 20);
        let rest = region.lattice().node(x, y, z);
        let at: [f32; 3] = core::array::from_fn(|c| rest[c] + f32::from(q[c]) * step);
        assert!(
            traits.iter().any(|t| (0..3)
                .all(|c| (t.a[c] - rest[c]).abs() < 1e-6 && (t.b[c] - at[c]).abs() < 1e-6)),
            "nœud {node} : {rest:?} vers {at:?}"
        );
        // Une arête de ce nœud part de sa position déformée.
        assert!(segments(&lines, 0)
            .iter()
            .any(|e| [e.a, e.b]
                .iter()
                .any(|p| (0..3).all(|c| (p[c] - at[c]).abs() < 1e-6))));
    }
    assert_eq!(
        store.plastic(handle(0), 0).expect("champ"),
        before,
        "lecture seule"
    );
}

/// T-1724 — `deform_heat` range les arêtes en huit niveaux au plus : 0 à plat, 7 au plafond de la région, les plus forts
/// d'abord.
#[test]
fn t1724_la_chaleur_va_de_zero_a_plat_a_sept_au_plafond() {
    let mut store = store();
    let flat = region_lines(&store, handle(0), overlay::DEFORM_HEAT);
    assert_eq!(levels(&flat), [0]);
    assert_eq!(segments(&flat, 0).len(), EDGES);

    // Des chocs démesurés et répétés portent des nœuds au plafond.
    for seq in 1..=200 {
        strike_at(&mut store, seq, 1.0e8);
    }
    let lines = region_lines(&store, handle(0), overlay::DEFORM_HEAT);
    assert!(lines.len() <= 8, "huit plages au plus");
    assert_eq!(levels(&lines).last(), Some(&7), "{:?}", levels(&lines));
    let order: Vec<u32> = lines
        .iter()
        .map(|l| l.flags & deform_flags::LEVEL_MASK)
        .collect();
    assert!(
        order.windows(2).all(|w| w[0] > w[1]),
        "les plus forts d'abord : {order:?}"
    );
    assert_eq!(lines.iter().map(|l| l.segments.len()).sum::<usize>(), EDGES);
    // La face ancrée ne bouge pas : ses arêtes restent au niveau 0.
    let intact = segments(&lines, 0);
    assert!(intact
        .iter()
        .any(|e| (e.a[0] + HALF[0]).abs() < 1e-6 && (e.b[0] + HALF[0]).abs() < 1e-6));
}

/// T-1725 — `strain` range les arêtes par allongement relatif, et les arêtes d'une cellule déchirée se distinguent.
#[test]
fn t1725_l_allongement_se_range_en_niveaux_et_la_dechirure_se_distingue() {
    let mut store = store();
    let flat = region_lines(&store, handle(0), overlay::STRAIN);
    assert_eq!(levels(&flat), [0]);
    assert_eq!(segments(&flat, 0).len(), EDGES);

    strike(&mut store, 2.0e4);
    let lines = region_lines(&store, handle(0), overlay::STRAIN);
    for line in &lines {
        let level = line.flags & deform_flags::LEVEL_MASK;
        for edge in &line.segments {
            // La borne documentée : le niveau 7 commence à 6/7 de STRAIN_FULL.
            assert!(level <= 7);
            if level == 0 {
                let l = length(edge);
                assert!(
                    [0.25, 0.5]
                        .iter()
                        .any(|rest| (l - rest).abs() / rest < STRAIN_FULL / 7.0),
                    "{l}"
                );
            }
        }
    }
    assert!(
        levels(&lines).last() > Some(&0),
        "le choc allonge des arêtes"
    );
    assert!(segments(&lines, deform_flags::TORN).is_empty());

    // Une région qui se déchire : les arêtes de ses cellules déchirées vont dans une plage à part.
    let mut desc = desc([9; 3], [0.0; 3], [1.0; 3]);
    desc.flags = region_flags::ALLOW_TEAR;
    let region = RegionDef::new(&desc, &STEEL, &[0; 92]).expect("région saine");
    let mut torn = DeformStore::new(settings(false));
    torn.declare(
        handle(1),
        Arc::new(DeformDefinition::new(vec![region]).expect("definition")),
        Clock::Simulation,
    );
    let impact = Hit {
        area: 1.0,
        ..hit(1, 5.0e5, 1.0e9)
    }
    .round();
    assert!(torn.queue(handle(1), impact));
    torn.step(Clock::Simulation, TICK, None, &Serial);
    assert!(!torn.torn(handle(1), 0).is_empty(), "le choc déchire");
    let lines = region_lines(&torn, handle(1), overlay::STRAIN);
    let broken: Vec<&RegionLines> = lines
        .iter()
        .filter(|l| l.flags & deform_flags::TORN != 0)
        .collect();
    assert_eq!(broken.len(), 1);
    assert!(!broken[0].segments.is_empty());
    assert_eq!(
        lines[0].flags & deform_flags::TORN,
        deform_flags::TORN,
        "la déchirure d'abord"
    );
    assert_eq!(
        lines.iter().map(|l| l.segments.len()).sum::<usize>(),
        8 * 9 * 9 * 3,
        "chaque arête dans une plage et une seule"
    );
}
