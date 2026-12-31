//! La déchirure et les régions compilées : T-1540 à T-1544, T-1547 (ADR-245).

mod support;

use ax_deform::tear::{
    cell_count, cell_index, cell_of, is_torn, mask_bytes, separation, torn_count,
};
use ax_deform::{
    Clock, DeformDefinition, DeformLevel, DeformMaterial, DeformSettings, DeformStore, RegionDef,
    RegionError, Rupture, RuptureCause, Sample, Serial, SnapshotError,
};
use ax_det::Step3;
use ax_model::dm::deform::{field_flags, DeformLayer, DeformPage};
use ax_model::dm::integrity::region_flags;
use std::sync::Arc;
use support::*;

const TICK: f32 = 0.05;

/// Une rupture que le format des impacts sait écrire exactement.
const LIMIT: f32 = 536_870_912.0;

/// Le premier code de contrainte au-dessus d'elle.
const JUST_ABOVE: f32 = 536_887_296.0;

/// Un bloc de 9³ nœuds, mailles de 25 cm, qui se déchire si `tears`.
fn region(tears: bool, anchors: &[usize], samples: Vec<Sample>) -> RegionDef {
    let mut desc = desc([9; 3], [0.0; 3], [1.0; 3]);
    desc.part = 3;
    desc.flags = if tears { region_flags::ALLOW_TEAR } else { 0 };
    let mut mask = vec![0u8; 729usize.div_ceil(8)];
    for node in anchors {
        mask[node / 8] |= 1 << (node % 8);
    }
    let material = DeformMaterial {
        fracture_strength: LIMIT,
        ..STEEL
    };
    RegionDef::new(&desc, &material, &mask)
        .expect("région saine")
        .with_samples(samples)
        .expect("sommets sains")
}

fn store_with(settings: DeformSettings, region: RegionDef) -> DeformStore {
    let mut store = DeformStore::new(settings);
    let definition = DeformDefinition::new(vec![region]).expect("definition");
    store.declare(handle(0), Arc::new(definition), Clock::Simulation);
    store
}

fn strike(store: &mut DeformStore, seq: u32, energy: f32, stress: f32) {
    assert!(store.queue(handle(0), hit(seq, energy, stress).round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
}

/// Un choc large : il déchire bien au-delà du nœud frappé.
fn wide(seq: u32, energy: f32, stress: f32) -> Hit {
    Hit {
        area: 1.0,
        ..hit(seq, energy, stress)
    }
}

fn strike_wide(store: &mut DeformStore, seq: u32, energy: f32, stress: f32) {
    assert!(store.queue(handle(0), wide(seq, energy, stress).round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
}

fn ruptures(store: &mut DeformStore) -> Vec<Rupture> {
    let mut out = Vec::new();
    store.take_ruptures(&mut out);
    out
}

fn flags(store: &DeformStore) -> u32 {
    store.info(handle(0), 0).expect("champ").header.flags
}

/// La voiture des essais du champ, dont le capot et la caisse se déchirent ; l'aile, non.
fn tearing_car() -> Arc<DeformDefinition> {
    let regions = [
        ([12, 9, 4], [0.0, 0.8, 1.6], [0.8, 0.15, 0.7], true),
        ([8, 6, 8], [0.9, 0.5, 1.4], [0.2, 0.4, 0.6], false),
        ([16, 16, 16], [0.0, 0.7, -0.6], [0.9, 0.7, 1.4], true),
    ]
    .map(|(res, center, half, tears)| {
        let mut desc = desc(res, center, half);
        desc.flags = if tears { region_flags::ALLOW_TEAR } else { 0 };
        RegionDef::new(&desc, &STEEL, &welded(res)).expect("région saine")
    });
    Arc::new(DeformDefinition::new(regions.into()).expect("definition"))
}

/// T-1540 (T-859) — les mêmes cellules cèdent à tout niveau, en parallèle ou non ; et le plastique est au bit près celui d'une
/// tôle qui ne se déchire pas.
#[test]
fn t1540_le_masque_est_le_meme_partout_et_ne_touche_pas_le_plastique() {
    let impacts = crash(90, 120);
    let play = |shown: bool, tear: bool, level: DeformLevel, threads: bool, batch: usize| {
        let mut settings = settings(shown);
        settings.tear = tear;
        let mut store = DeformStore::new(settings);
        store.set_level(level);
        store.declare(handle(0), tearing_car(), Clock::Simulation);
        for part in impacts.chunks(batch) {
            queue_all(&mut store, 0, part);
            if threads {
                store.step(Clock::Simulation, TICK, None, &Threads(4));
            } else {
                store.step(Clock::Simulation, TICK, None, &Serial);
            }
        }
        assert_eq!(store.stats().applied, 120);
        let plastic: Vec<Vec<Step3>> = (0..3)
            .map(|r| store.plastic(handle(0), r).expect("région"))
            .collect();
        let torn: Vec<Vec<u8>> = (0..3).map(|r| store.torn(handle(0), r)).collect();
        (plastic, store.digest(handle(0)), torn)
    };
    let server = play(false, true, DeformLevel::Medium, false, 1);
    assert!(torn_count(&server.2[0]) > 0 && torn_count(&server.2[2]) > 0);
    assert!(server.2[1].is_empty(), "l'aile ne se déchire pas");
    for level in DeformLevel::ALL {
        assert_eq!(play(true, true, level, false, 120), server, "{level:?}");
        assert_eq!(play(true, true, level, true, 7), server, "{level:?}");
    }
    let whole = play(false, false, DeformLevel::Medium, false, 1);
    assert_eq!((&whole.0, &whole.1), (&server.0, &server.1));
    assert!(whole.2.iter().all(Vec::is_empty));
}

/// T-1540 — le seuil est strict ; au code suivant, les huit cellules du nœud frappé cèdent, et elles seules.
#[test]
fn t1540_le_seuil_est_strict_et_la_cellule_exacte() {
    let mut store = store_with(settings(true), region(true, &[], Vec::new()));
    strike(&mut store, 1, 1.0e5, LIMIT);
    assert!(store.torn(handle(0), 0).is_empty());
    assert_eq!(flags(&store) & field_flags::TORN, 0);
    strike(&mut store, 2, 1.0e5, JUST_ABOVE);
    let torn = store.torn(handle(0), 0);
    // Le nœud (4, 4, 6) est au point frappé.
    let mut wanted = Vec::new();
    for z in [5, 6] {
        for y in [3, 4] {
            for x in [3, 4] {
                wanted.push(cell_index([9; 3], [x, y, z]));
            }
        }
    }
    let found: Vec<usize> = (0..cell_count([9; 3]))
        .filter(|c| is_torn(&torn, *c))
        .collect();
    assert_eq!(found, wanted);
    assert_ne!(flags(&store) & field_flags::TORN, 0);
    assert_eq!(store.stats().torn_cells, 8);
    let info = store.info(handle(0), 0).expect("champ");
    assert_eq!((info.torn, info.ruptured), (8, false));
    // Le même choc ne déchire pas deux fois.
    strike(&mut store, 3, 1.0e5, JUST_ABOVE);
    assert_eq!(store.stats().torn_cells, 8);
    // Le point du choc est dans une d'elles ; un point hors de la boîte prend la cellule du bord.
    let region = region(true, &[], Vec::new());
    assert!(wanted.contains(&cell_of(&region, [0.01, 0.01, 0.51])));
    assert_eq!(
        cell_of(&region, [9.0, -9.0, 0.01]),
        cell_index([9; 3], [7, 0, 4])
    );
}

/// T-1540 — les cellules déchirées sont celles que dit la règle, recalculée ici sans borne de recherche : la contrainte au point
/// le plus proche de chaque cellule, `σ (1 − (d/r)²)²`.
#[test]
fn t1540_aucune_cellule_n_est_oubliee() {
    for point in [[0.0, 0.0, 0.5], [0.07, -0.19, 0.61], [-0.98, 0.9, -1.1]] {
        let mut blow = wide(1, 1.0e5, 1.0e11);
        blow.point = point;
        let blow = blow.round();
        let mut store = store_with(settings(false), region(true, &[], Vec::new()));
        assert!(store.queue(handle(0), blow));
        store.step(Clock::Simulation, TICK, None, &Serial);
        let torn = store.torn(handle(0), 0);
        let kernel = blow.kernel();
        let radius = (kernel.contact_area / core::f32::consts::PI).sqrt() + 0.002;
        let mut found = 0;
        for z in 0..8 {
            for y in 0..8 {
                for x in 0..8 {
                    let mut squared = 0.0;
                    for (axis, at) in [x, y, z].into_iter().enumerate() {
                        let low = at as f32 * 0.25 - 1.0;
                        let near = kernel.point[axis].clamp(low, low + 0.25);
                        squared += (near - kernel.point[axis]).powi(2);
                    }
                    let left = (1.0 - squared / (radius * radius)).max(0.0);
                    let wanted = kernel.stress * left * left > LIMIT;
                    let cell = cell_index([9; 3], [x, y, z]);
                    assert_eq!(is_torn(&torn, cell), wanted, "{point:?} {x} {y} {z}");
                    found += u32::from(wanted);
                }
            }
        }
        // Au coin de la boîte, un huitième de la sphère seulement ; toujours plus que les huit cellules d'un nœud.
        assert!(found > 8, "{found}");
    }
    assert_eq!((mask_bytes([4; 3]), mask_bytes([9; 3])), (4, 64));
}

/// T-1540 — une cellule tenue par ses huit nœuds ne se déchire pas ; une rupture qui n'est pas un nombre positif se refuse.
#[test]
fn t1540_une_cellule_soudee_tient_et_une_rupture_insensee_se_refuse() {
    // Les deux plans x = 4 et x = 5 : les cellules x = 4 n'ont aucun nœud libre.
    let welds: Vec<usize> = (0..729).filter(|n| matches!(n % 9, 4 | 5)).collect();
    let mut store = store_with(settings(true), region(true, &welds, Vec::new()));
    strike_wide(&mut store, 1, 1.0e5, 4.0e9);
    let torn = store.torn(handle(0), 0);
    assert!(torn_count(&torn) > 8);
    for cell in (0..512).filter(|c| is_torn(&torn, *c)) {
        assert_ne!(cell % 8, 4);
    }
    // À côté, quatre nœuds sur huit sont tenus : cela ne suffit pas.
    assert!((0..512).any(|c| c % 8 == 3 && is_torn(&torn, c)));
    let desc = desc([9; 3], [0.0; 3], [1.0; 3]);
    for bad in [0.0, -1.0, f32::NAN, f32::INFINITY] {
        let material = DeformMaterial {
            fracture_strength: bad,
            ..STEEL
        };
        assert_eq!(
            RegionDef::new(&desc, &material, &[0; 92]).err(),
            Some(RegionError::Law),
            "{bad}"
        );
    }
}

/// Des sommets de part et d'autre du point frappé, et un au loin.
fn around() -> Vec<Sample> {
    [
        [0.0, 0.0, 0.60],
        [0.0, 0.0, 0.45],
        [0.1, 0.1, 0.70],
        [-0.9, -0.9, -0.9],
    ]
    .into_iter()
    .enumerate()
    .map(|(v, position)| Sample {
        vertex: v as u32,
        position,
    })
    .collect()
}

/// T-1541 — l'écart : nul hors d'une cellule déchirée, des deux côtés de la fente en sens contraires, borné, et nul au contact
/// d'une cellule intacte.
#[test]
fn t1541_l_ecart_s_ouvre_de_part_et_d_autre_et_se_ferme_au_bord() {
    let def = region(true, &[], Vec::new());
    let step = def.law().step();
    let mut nodes = vec![[0i8; 3]; 729];
    // La cellule (4, 4, 4) étirée le long de z : ses nœuds du dessus montent.
    for z in 5..9 {
        for i in 0..81 {
            nodes[z * 81 + i][2] = 40;
        }
    }
    let mut torn = vec![0u8; 64];
    let cell = cell_index([9; 3], [4, 4, 4]);
    torn[cell / 8] |= 1 << (cell % 8);
    let gap = |torn: &[u8], at| separation(&def, &nodes, torn, at);
    // Centre en 0,125 ; à un quart de maille au-dessus et au-dessous.
    let up = gap(&torn, [0.125, 0.125, 0.1875]).expect("déchirée");
    let down = gap(&torn, [0.125, 0.125, 0.0625]).expect("déchirée");
    assert!(up[2] > 0.0 && down[2] < 0.0, "{up:?} {down:?}");
    assert!((up[2] + down[2]).abs() < 1.0e-6);
    // Allongée de 40 pas : la moitié revient à la demi-cellule, dont un quart de maille du bord garde la moitié.
    let stretch = 40.0 * step * 0.5;
    assert!(
        (up[2] - stretch * 0.5).abs() < step * 0.1,
        "{up:?} {stretch}"
    );
    // Au contact d'une voisine intacte, plus rien ; si elle est déchirée aussi, la fente la traverse.
    let edge = [0.125, 0.125, 0.2499];
    assert!(gap(&torn, edge).expect("déchirée")[2] < step * 0.1);
    let beside = cell_index([9; 3], [4, 4, 5]);
    torn[beside / 8] |= 1 << (beside % 8);
    assert!((gap(&torn, edge).expect("déchirée")[2] - stretch).abs() < step * 0.1);
    assert_eq!(gap(&torn, [-0.125, 0.125, 0.125]), None);
    assert_eq!(gap(&[], [0.125, 0.125, 0.125]), None);
    // Une cellule au plastique nul s'ouvre d'un pas ; une cellule très étirée, d'un quart de `max_disp`.
    let whole = vec![0xFFu8; 64];
    let length = |v: [f32; 3]| v.iter().map(|c| c * c).sum::<f32>().sqrt();
    let still = separation(&def, &vec![[0; 3]; 729], &whole, [0.1; 3]).expect("déchirée");
    assert!((length(still) - step).abs() < 1.0e-6);
    let mut far = nodes.clone();
    for n in &mut far {
        n[2] = if n[2] > 0 { 127 } else { -127 };
    }
    let wide = separation(&def, &far, &whole, [0.1; 3]).expect("déchirée");
    assert!((length(wide) - 0.2 * 0.25).abs() < 1.0e-6, "{wide:?}");
}

/// Les pages écrites : leur couche, et leurs éléments sans le remplissage.
fn pages(store: &mut DeformStore) -> Vec<(DeformLayer, Vec<u8>)> {
    let mut bytes = Vec::new();
    store.write_pages(usize::MAX, &mut bytes);
    let mut rest = &bytes[..];
    let mut out = Vec::new();
    while !rest.is_empty() {
        let (page, used) = DeformPage::read_le(rest).expect("page");
        let bytes = usize::from(page.count) * page.layer.element_bytes();
        out.push((page.layer, page.data[..bytes].to_vec()));
        rest = &rest[used..];
    }
    out
}

/// T-1544 — la fente se montre à `Q-3` et au-dessus par la couche des résidus ; dessous, rien de plus n'est écrit ; baisser
/// puis remonter le niveau la rend.
#[test]
fn t1544_la_fente_se_montre_a_q3_et_au_dessus_seulement() {
    let shown = |level: DeformLevel, tear: bool| {
        let mut settings = settings(true);
        settings.tear = tear;
        let mut store = store_with(settings, region(true, &[], around()));
        store.set_level(level);
        strike(&mut store, 1, 4.0e5, 1.0e9);
        let pages = pages(&mut store);
        (store, pages)
    };
    for level in DeformLevel::ALL {
        let (_, torn) = shown(level, true);
        let (_, whole) = shown(level, false);
        if level.residual() {
            assert_ne!(torn, whole, "{level:?}");
        } else {
            assert_eq!(torn, whole, "{level:?}");
        }
        let plastic = |pages: &[(DeformLayer, Vec<u8>)]| {
            pages
                .iter()
                .filter(|p| p.0 != DeformLayer::Residual)
                .cloned()
                .collect::<Vec<_>>()
        };
        assert_eq!(plastic(&torn), plastic(&whole), "{level:?}");
    }
    let residual = |pages: &[(DeformLayer, Vec<u8>)]| {
        pages
            .iter()
            .find(|p| p.0 == DeformLayer::Residual)
            .map(|p| p.1.clone())
    };
    let (mut store, first) = shown(DeformLevel::High, true);
    let first = residual(&first).expect("la fente");
    let count = |bytes: &[u8]| bytes.len() / DeformLayer::Residual.element_bytes();
    assert_eq!(count(&first), 3, "le sommet au loin n'en a pas");
    store.set_level(DeformLevel::Low);
    pages(&mut store);
    store.set_level(DeformLevel::High);
    let again = residual(&pages(&mut store)).expect("la fente revient");
    assert_eq!(count(&again), 3);
    // Sans place pour le transitoire, la fente se montre quand même : elle ne coûte que son masque.
    let mut poor = settings(true);
    poor.max_assembly_bytes = 4 << 10;
    let mut store = store_with(poor, region(true, &[], around()));
    store.set_level(DeformLevel::High);
    strike(&mut store, 1, 4.0e5, 1.0e9);
    assert_eq!(store.stats().compacted, 1);
    assert!(store.residuals(handle(0), 0).is_empty());
    assert_eq!(count(&residual(&pages(&mut store)).expect("la fente")), 3);
    // Et son masque se compte avant de frapper : à une page près, le choc est refusé.
    let mut full = settings(false);
    full.max_bytes = 3 << 10;
    let mut store = store_with(full, region(true, &[], Vec::new()));
    strike(&mut store, 1, 4.0e5, 1.0e9);
    assert_eq!(store.stats().refused_memory, 1);
    // Le plafond des résidus vaut pour les écarts aussi.
    let mut tight = settings(true);
    tight.max_residuals = 2;
    let mut store = store_with(tight, region(true, &[], around()));
    store.set_level(DeformLevel::High);
    strike(&mut store, 1, 4.0e5, 1.0e9);
    assert_eq!(count(&residual(&pages(&mut store)).expect("la fente")), 2);
}

/// Les résidus d'une page écrite : rang, déplacement, drapeaux, tels que le rendu les lit.
fn entries(bytes: &[u8]) -> Vec<(u32, [i8; 3], u8)> {
    bytes
        .chunks_exact(8)
        .map(|b| {
            (
                u32::from_le_bytes([b[0], b[1], b[2], b[3]]),
                [b[4] as i8, b[5] as i8, b[6] as i8],
                b[7],
            )
        })
        .collect()
}

/// T-1550 (ADR-246) — le drapeau `TORN` est levé sur chaque sommet d'une cellule déchirée, et sur eux seuls : l'ensemble est
/// celui que dit `separation`, recalculé ici, et chaque entrée drapeau levé porte l'écart de la fente.
#[test]
fn t1550_le_drapeau_est_sur_les_sommets_des_cellules_dechirees() {
    let mut store = store_with(settings(true), region(true, &[], around()));
    store.set_level(DeformLevel::High);
    strike(&mut store, 1, 4.0e5, 1.0e9);
    let plastic = store.plastic(handle(0), 0).expect("région");
    let torn = store.torn(handle(0), 0);
    let def = region(true, &[], Vec::new());
    let written = pages(&mut store);
    let residual = &written
        .iter()
        .find(|p| p.0 == DeformLayer::Residual)
        .expect("la fente")
        .1;
    let found = entries(residual);
    let mut wanted = Vec::new();
    for sample in around() {
        if separation(&def, &plastic, &torn, sample.position).is_some() {
            wanted.push(sample.vertex);
        }
    }
    assert_eq!(wanted, [0, 1, 2], "le sommet au loin n'est pas déchiré");
    let flagged: Vec<u32> = found.iter().filter(|e| e.2 & 1 != 0).map(|e| e.0).collect();
    assert_eq!(flagged, wanted);
    assert!(found.iter().all(|e| e.2 & !1 == 0), "aucun autre drapeau");
    assert!(found.iter().all(|e| e.1 != [0; 3]), "l'écart est écrit");
}

/// T-1550 — le drapeau est une affaire de niveau : il n'existe pas sous `Q-3`, ni sans déchirure, et il revient avec le niveau.
#[test]
fn t1550_le_drapeau_n_existe_qu_a_q3_et_au_dessus() {
    let flagged = |level: DeformLevel, tear: bool| {
        let mut settings = settings(true);
        settings.tear = tear;
        let mut store = store_with(settings, region(true, &[], around()));
        store.set_level(level);
        strike(&mut store, 1, 4.0e5, 1.0e9);
        let written = pages(&mut store);
        written
            .iter()
            .filter(|p| p.0 == DeformLayer::Residual)
            .flat_map(|p| entries(&p.1))
            .filter(|e| e.2 != 0)
            .count()
    };
    for level in DeformLevel::ALL {
        assert_eq!(flagged(level, false), 0, "{level:?} sans déchirure");
        assert_eq!(
            flagged(level, true),
            if level.residual() { 3 } else { 0 },
            "{level:?}"
        );
    }
}

/// T-1542 — trop de cellules déchirées : la région est rompue, et le dit une fois par choc qui dépasse encore, avec tout ce
/// que les chocs d'avant avaient en trop.
#[test]
fn t1542_une_region_trop_dechiree_est_rompue() {
    let beyond = |energy: f32, stress: f32| energy * (1.0 - LIMIT / stress);
    let mut store = store_with(settings(true), region(true, &[], Vec::new()));
    let first = hit(1, 1.0e5, 1.0e9).round().kernel().stress;
    strike(&mut store, 1, 1.0e5, 1.0e9);
    strike(&mut store, 2, 1.0e5, 1.0e9);
    assert_eq!(ruptures(&mut store), [], "8 cellules sur 512");
    let blow = wide(3, 3.0e5, 1.0e10).round().kernel().stress;
    strike_wide(&mut store, 3, 3.0e5, 1.0e10);
    let info = store.info(handle(0), 0).expect("champ");
    assert!(info.torn > 40 && info.ruptured, "{}", info.torn);
    // T-1746 : un mod le lit aussi.
    let seen = store.reading(handle(0)).expect("assembly").regions[0];
    assert_eq!((seen.torn, seen.ruptured), (info.torn, true));
    let found = ruptures(&mut store);
    assert_eq!(found.len(), 1);
    let rupture = found[0];
    assert_eq!(
        (
            rupture.assembly,
            rupture.region,
            rupture.part,
            rupture.cause
        ),
        (handle(0), 0, 3, RuptureCause::Torn)
    );
    assert_eq!((rupture.torn, rupture.cells), (info.torn, 512));
    let wanted = 2.0 * beyond(1.0e5, first) + beyond(3.0e5, blow);
    assert!(
        (rupture.energy - wanted).abs() < 20.0,
        "{rupture:?} {wanted}"
    );
    assert_eq!(rupture.stress, blow);
    assert_eq!(ruptures(&mut store), [], "lue une fois");
    // Rompue, elle reste muette tant que rien ne dépasse, puis reparle ; deux chocs non lus n'en font qu'un.
    strike(&mut store, 4, 1.0e5, LIMIT);
    assert_eq!(ruptures(&mut store), []);
    strike(&mut store, 5, 1.0e5, 1.0e9);
    strike(&mut store, 6, 1.0e5, 1.0e9);
    let again = ruptures(&mut store);
    assert_eq!(again.len(), 1);
    assert!((again[0].energy - 2.0 * beyond(1.0e5, first)).abs() < 20.0);
    assert_eq!(store.stats().ruptures, 3);
    // Une assembly oubliée emporte ses signaux.
    strike(&mut store, 7, 1.0e5, 1.0e9);
    assert!(store.forget(handle(0)));
    assert_eq!(ruptures(&mut store), []);
}

/// T-1542 — réparer à moitié rend la moitié de ce qui restait à signaler.
#[test]
fn t1542_reparer_rend_l_exces() {
    let energy = |amount: Option<f32>| {
        let mut store = store_with(settings(false), region(true, &[], Vec::new()));
        strike(&mut store, 1, 1.0e5, 1.0e9);
        if let Some(amount) = amount {
            store.repair(handle(0), None, amount).expect("réparation");
        }
        strike_wide(&mut store, 2, 1.0e5, 1.0e10);
        ruptures(&mut store)[0].energy
    };
    let (whole, half, none) = (energy(None), energy(Some(0.5)), energy(Some(1.0)));
    assert!(whole - none > 4.0e4, "{whole} {none}");
    assert!((half - (whole + none) * 0.5).abs() < 1.0, "{half}");
}

/// T-1542 — la part est stricte : à elle, la région tient ; un cheveu dessous, elle rompt.
#[test]
fn t1542_la_part_admise_est_stricte() {
    for (share, broken) in [(8.0 / 512.0, false), (7.9 / 512.0, true)] {
        let mut settings = settings(true);
        settings.tear_max_share = share;
        let mut store = store_with(settings, region(true, &[], Vec::new()));
        strike(&mut store, 1, 1.0e5, JUST_ABOVE);
        assert_eq!(ruptures(&mut store).len(), usize::from(broken), "{share}");
        assert_eq!(store.info(handle(0), 0).expect("champ").ruptured, broken);
    }
}

/// T-1542 (R-1283) — sans déchirure, réglage éteint ou région qui ne l'admet pas, le dépassement se signale aussitôt.
#[test]
fn t1542_sans_dechirure_le_depassement_alimente_le_dommage() {
    for (tear, tears) in [(false, true), (true, false)] {
        let mut settings = settings(true);
        settings.tear = tear;
        let mut store = store_with(settings, region(tears, &[], Vec::new()));
        strike(&mut store, 1, 1.0e5, LIMIT);
        assert_eq!(ruptures(&mut store), []);
        strike(&mut store, 2, 1.0e5, 1.0e9);
        let found = ruptures(&mut store);
        assert_eq!(found.len(), 1);
        assert_eq!((found[0].cause, found[0].torn), (RuptureCause::Overload, 0));
        assert!(found[0].energy > 4.0e4 && found[0].energy < 5.0e4);
        assert!(store.torn(handle(0), 0).is_empty());
        assert_eq!(flags(&store) & field_flags::TORN, 0);
    }
}

/// T-1542 — plusieurs régions et plusieurs assemblies : une ligne chacune, rangées.
#[test]
fn t1542_les_ruptures_sortent_rangees() {
    let mut store = store_of(settings(false), 3);
    for car in [2, 0, 1] {
        queue_all(&mut store, car, &crash(90, 120));
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    let found = ruptures(&mut store);
    let keys: Vec<_> = found.iter().map(|r| (r.assembly.index, r.region)).collect();
    let wanted: Vec<_> = (0..3).flat_map(|c| (0..3).map(move |r| (c, r))).collect();
    assert_eq!(keys, wanted);
}

/// T-1543 — le masque et l'excès survivent au sommeil et au réveil, pages comprises.
#[test]
fn t1543_le_sommeil_garde_la_fente() {
    let mut store = store_with(settings(false), region(true, &[], Vec::new()));
    strike(&mut store, 1, 1.0e5, JUST_ABOVE);
    let mask = store.torn(handle(0), 0);
    let held = store.info(handle(0), 0).expect("champ").pages;
    // La place d'un champ entier et de son masque, pas davantage : la seconde assembly endort la première.
    let mut tight = settings(false);
    tight.max_bytes = 4 << 10;
    let mut small = store_with(tight, region(true, &[], Vec::new()));
    let definition =
        DeformDefinition::new(vec![region(true, &[], Vec::new())]).expect("definition");
    small.declare(handle(1), Arc::new(definition), Clock::Simulation);
    strike(&mut small, 1, 1.0e5, JUST_ABOVE);
    assert!(small.queue(handle(1), hit(1, 1.0e5, LIMIT).round()));
    small.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(small.info(handle(0), 0), None, "elle dort");
    assert_eq!(small.torn(handle(0), 0), mask);
    strike(&mut small, 2, 1.0e5, LIMIT);
    assert_eq!(small.stats().woken, 1);
    assert_eq!(small.torn(handle(0), 0), mask);
    assert_ne!(flags(&small) & field_flags::TORN, 0);
    assert_eq!(small.info(handle(0), 0).expect("champ").pages, held);
    assert_eq!(small.stats().refused_memory, 0);
    // L'énergie qui restait à signaler l'est au choc qui rompt.
    let mut awake = store_with(settings(false), region(true, &[], Vec::new()));
    strike(&mut awake, 1, 1.0e5, JUST_ABOVE);
    strike(&mut awake, 2, 1.0e5, LIMIT);
    for store in [&mut small, &mut awake] {
        strike_wide(store, 3, 3.0e5, 1.0e10);
    }
    let (slept, stayed) = (ruptures(&mut small), ruptures(&mut awake));
    assert_eq!(slept.len(), 1);
    assert_eq!(slept, stayed);
    for store in [&mut small, &mut awake] {
        store.clear();
        assert!(store.memory().is_balanced());
    }
}

/// T-1543 — une réparation entière referme tout ; une partielle, ce qui est revenu à plat ; un masque seul compte comme changé.
#[test]
fn t1543_reparer_referme_ce_qui_est_revenu() {
    let torn_store = |energy: f32, stress: f32| {
        let mut store = store_with(settings(true), region(true, &[], around()));
        store.set_level(DeformLevel::High);
        strike(&mut store, 1, energy, stress);
        assert!(!store.torn(handle(0), 0).is_empty());
        store
    };
    let mut store = torn_store(4.0e5, 1.0e10);
    let before = torn_count(&store.torn(handle(0), 0));
    assert_eq!(store.repair(handle(0), None, 0.5), Ok(1));
    let half = torn_count(&store.torn(handle(0), 0));
    assert!(half > 0 && half <= before);
    assert_ne!(flags(&store) & field_flags::TORN, 0);
    assert_eq!(store.repair(handle(0), None, 1.0), Ok(1));
    assert!(store.torn(handle(0), 0).is_empty());
    // Sans énergie, la tôle cède sans bosse : il n'y a que le masque à refermer.
    let mut store = torn_store(0.0, 1.0e10);
    assert!(store
        .plastic(handle(0), 0)
        .expect("région")
        .iter()
        .all(|q| *q == [0; 3]));
    // Elle ne se rend pas tant que la fente est là.
    for _ in 0..101 {
        store.step(Clock::Simulation, TICK, None, &Serial);
        pages(&mut store);
    }
    assert!(!store.torn(handle(0), 0).is_empty());
    assert_eq!(store.repair(handle(0), None, 1.0), Ok(1));
    assert!(store.torn(handle(0), 0).is_empty());
    for _ in 0..101 {
        store.step(Clock::Simulation, TICK, None, &Serial);
        pages(&mut store);
    }
    assert_eq!(store.memory().used_bytes(), 0);
    assert_eq!(store.deformed(), 0, "intacte, elle ne coûte plus rien");
    store.clear();
    assert!(store.memory().is_balanced());
}

/// T-1440 — un instantané rend chaque fente à sa place, seule ou avec sa bosse, et un instantané intact l'efface.
#[test]
fn t1440_un_instantane_rend_la_fente() {
    let fresh = || store_with(settings(true), region(true, &[], Vec::new()));
    let snapshot = |store: &DeformStore, only: Option<&[u16]>| {
        let mut out = Vec::new();
        assert!(store.write_snapshot(handle(0), only, &mut out));
        out
    };
    let mut server = fresh();
    let blank = snapshot(&server, None);
    strike(&mut server, 1, 1.0e5, 1.0e9);
    let mask = server.torn(handle(0), 0);
    assert!(!mask.is_empty());
    for only in [None, Some(&[0u16][..])] {
        let blob = snapshot(&server, only);
        assert_eq!(blob[0], 2);
        let mut late = fresh();
        late.apply_snapshot(handle(0), &blob).expect("instantané");
        assert_eq!(late.digest(handle(0)), server.digest(handle(0)));
        assert_eq!(late.torn(handle(0), 0), mask);
        assert_ne!(flags(&late) & field_flags::TORN, 0);
        assert_eq!(snapshot(&late, only), blob);
        // La suite est la même des deux côtés.
        let mut other = fresh();
        strike(&mut other, 1, 1.0e5, 1.0e9);
        for store in [&mut late, &mut other] {
            strike_wide(store, 2, 2.0e5, 1.0e10);
        }
        assert_eq!(late.torn(handle(0), 0), other.torn(handle(0), 0));
        assert!(torn_count(&late.torn(handle(0), 0)) > torn_count(&mask));
        late.apply_snapshot(handle(0), &blank).expect("instantané");
        assert!(late.torn(handle(0), 0).is_empty());
        assert_eq!(flags(&late) & field_flags::TORN, 0);
        late.clear();
        assert!(late.memory().is_balanced());
    }
    // Une fente sans bosse voyage aussi, et l'empreinte n'en dit rien.
    let mut flat = fresh();
    strike(&mut flat, 1, 0.0, 1.0e10);
    assert_eq!(flat.digest(handle(0)), Some(Vec::new()));
    let mut late = fresh();
    late.apply_snapshot(handle(0), &snapshot(&flat, None))
        .expect("instantané");
    assert_eq!(late.torn(handle(0), 0), flat.torn(handle(0), 0));
    assert!(!late.torn(handle(0), 0).is_empty());
}

/// T-1442 (ADR-240 D1) — un engin tenu se déchire comme le serveur le dit, quel que soit le réglage de la session.
#[test]
fn t1442_la_dechirure_se_decide_par_engin() {
    for (session, told) in [(true, false), (false, true)] {
        let mut store = store_with(settings(session), region(true, &[], Vec::new()));
        assert!(store.set_tears(handle(0), told));
        strike(&mut store, 1, 1.0e5, 1.0e9);
        assert_eq!(flags(&store) & field_flags::TORN != 0, told);
    }
}

/// T-1440 — l'ordre des octets est fixé, et un masque que la déchirure n'écrit jamais se refuse sans rien changer.
#[test]
fn t1440_un_masque_impossible_est_refuse() {
    let mut store = store_with(settings(true), region(true, &[], Vec::new()));
    strike(&mut store, 1, 1.0e5, 1.0e9);
    let mask = store.torn(handle(0), 0);
    let mut blob = Vec::new();
    store.write_snapshot(handle(0), None, &mut blob);
    assert_eq!(blob[13], field_flags::TORN as u8);
    let raw = ax_asset::compression::decompress_bounded(&blob[30..], 1 << 16).expect("trame");
    assert_eq!(raw.len(), 729 * 3 + 64);
    assert_eq!(&raw[729 * 3..], &mask[..]);
    let with = |torn: &[u8]| {
        let raw = [&raw[..729 * 3], torn].concat();
        let frame = ax_asset::compression::compress(&raw, 3).expect("zstd");
        let mut bytes = blob[..18].to_vec();
        bytes.extend((frame.len() as u32).to_le_bytes());
        // L'empreinte du nom de la région : la forme de la version 2.
        bytes.extend_from_slice(&blob[22..30]);
        bytes.extend(frame);
        bytes
    };
    for (torn, error) in [
        (vec![0; 64], SnapshotError::Torn),
        (vec![1; 63], SnapshotError::Frame),
        (vec![1; 65], SnapshotError::Frame),
        (Vec::new(), SnapshotError::Frame),
    ] {
        assert_eq!(store.apply_snapshot(handle(0), &with(&torn)), Err(error));
        assert_eq!(store.torn(handle(0), 0), mask);
    }
    // Une région qui ne se déchire pas n'a pas de fente.
    let mut whole = store_with(settings(true), region(false, &[], Vec::new()));
    assert_eq!(
        whole.apply_snapshot(handle(0), &blob),
        Err(SnapshotError::Torn)
    );
    // La version d'avant ne disait pas où.
    let mut old = blob.clone();
    old[0] = 1;
    assert_eq!(
        store.apply_snapshot(handle(0), &old),
        Err(SnapshotError::Version)
    );
    // Une grille de 3 x 3 x 4 a 12 cellules : quatre bits du second octet n'en désignent aucune.
    let mut desc = desc([3, 3, 4], [0.0; 3], [1.0; 3]);
    desc.flags = region_flags::ALLOW_TEAR;
    let small = || {
        let region = RegionDef::new(&desc, &STEEL, &[0; 5]).expect("région saine");
        store_with(settings(true), region)
    };
    let mut source = small();
    let mut bytes = Vec::new();
    source.write_snapshot(handle(0), Some(&[0]), &mut bytes);
    let craft = |torn: [u8; 2]| {
        let raw = [&[0u8; 36 * 3][..], &torn].concat();
        let frame = ax_asset::compression::compress(&raw, 3).expect("zstd");
        let mut out = bytes[..18].to_vec();
        out[13] = field_flags::TORN as u8;
        out.extend((frame.len() as u32).to_le_bytes());
        out.extend_from_slice(&bytes[22..30]);
        out.extend(frame);
        out
    };
    assert_eq!(source.apply_snapshot(handle(0), &craft([0, 8])), Ok(()));
    assert_eq!(
        source.apply_snapshot(handle(0), &craft([1, 16])),
        Err(SnapshotError::Torn)
    );
    assert_eq!(source.torn(handle(0), 0), [0, 8]);
}

/// T-1440 — des instantanés altérés au hasard, comme un client en recevrait d'un serveur hostile : lus ou refusés, jamais une panique,
/// et un refus ne change ni le champ ni la fente.
#[test]
fn t1440_un_instantane_altere_ne_fait_rien_tomber() {
    let mut store = store_with(settings(true), region(true, &[], Vec::new()));
    strike(&mut store, 1, 1.0e5, 1.0e9);
    let mut blob = Vec::new();
    store.write_snapshot(handle(0), None, &mut blob);
    let mut state = 0x9E37_79B9_7F4A_7C15_u64;
    let mut draw = |bound: usize| {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        (state % bound as u64) as usize
    };
    let mut refused = 0;
    for _ in 0..5000 {
        let mut bytes = blob.clone();
        for _ in 0..=draw(3) {
            let at = draw(bytes.len());
            bytes[at] = draw(256) as u8;
        }
        bytes.truncate(bytes.len() - draw(4) * draw(8));
        let before = (store.digest(handle(0)), store.torn(handle(0), 0));
        if store.apply_snapshot(handle(0), &bytes).is_err() {
            refused += 1;
            assert_eq!(before, (store.digest(handle(0)), store.torn(handle(0), 0)));
        }
    }
    assert!(refused > 2500, "{refused} refus");
    store.clear();
    assert!(store.memory().is_balanced());
}

/// Un bloc de `res` nœuds par axe, mailles de la taille que `res` donne, qui se déchire si `tears`.
fn region_at(res: u8, tears: bool) -> RegionDef {
    let mut desc = desc([res; 3], [0.0; 3], [1.0; 3]);
    desc.part = 3;
    desc.flags = if tears { region_flags::ALLOW_TEAR } else { 0 };
    let mask = vec![0u8; usize::from(res).pow(3).div_ceil(8)];
    let material = DeformMaterial {
        fracture_strength: LIMIT,
        ..STEEL
    };
    RegionDef::new(&desc, &material, &mask)
        .expect("région saine")
        .with_samples(Vec::new())
        .expect("sommets sains")
}

/// Ce que Java garde dans une sauvegarde : l'instantané, relu par nom.
fn by_name(store: &DeformStore) -> Vec<u8> {
    let mut bytes = Vec::new();
    assert!(store.write_snapshot(handle(0), None, &mut bytes));
    bytes[1] = 2;
    bytes
}

/// T-1466 — une région qui ne peut plus se déchirer perd sa fente en relisant une sauvegarde, et le dit ; une région qui le
/// peut la garde telle quelle.
#[test]
fn t1466_une_region_qui_ne_se_dechire_plus_perd_sa_fente_et_le_dit() {
    let mut torn = store_with(settings(true), region(true, &[], Vec::new()));
    strike_wide(&mut torn, 1, 1.0e5, 1.0e9);
    assert_ne!(flags(&torn) & field_flags::TORN, 0);
    let mask = torn.torn(handle(0), 0);
    assert!(!mask.is_empty());
    let blob = by_name(&torn);
    let mut same = store_with(settings(true), region(true, &[], Vec::new()));
    let report = same.restore_snapshot(handle(0), &blob).expect("sauvegarde");
    assert!(report.exact(), "{report:?}");
    assert_eq!(same.torn(handle(0), 0), mask);
    assert_ne!(flags(&same) & field_flags::TORN, 0);
    let mut plain = store_with(settings(true), region(false, &[], Vec::new()));
    let report = plain
        .restore_snapshot(handle(0), &blob)
        .expect("sauvegarde");
    assert_eq!((report.restored, report.resampled), (0, 1), "{report:?}");
    assert!(plain.torn(handle(0), 0).is_empty());
    assert_eq!(flags(&plain) & field_flags::TORN, 0);
}

/// T-1466 — d'une résolution à l'autre, une cellule est déchirée si la cellule de la sauvegarde qui contient son centre
/// l'est.
#[test]
fn t1466_la_fente_suit_la_cellule_qui_contient_le_centre_quand_la_grille_change() {
    let mut source = store_with(settings(true), region(true, &[], Vec::new()));
    strike_wide(&mut source, 1, 1.0e5, 1.0e9);
    let from = source.torn(handle(0), 0);
    assert!(!from.is_empty());
    let mut late = store_with(settings(true), region_at(5, true));
    let report = late
        .restore_snapshot(handle(0), &by_name(&source))
        .expect("sauvegarde");
    assert_eq!((report.restored, report.resampled), (0, 1), "{report:?}");
    let to = late.torn(handle(0), 0);
    assert!(!to.is_empty(), "une fente de la source survit");
    assert_ne!(flags(&late) & field_flags::TORN, 0);
    // 8 cellules par axe à la source, 4 au but : le centre de la cellule `at` tombe à `(at + 1/2) * 2` cellules.
    let centre = |at: usize| 2 * at + 1;
    let mut torn_cells = 0;
    for z in 0..4 {
        for y in 0..4 {
            for x in 0..4 {
                let expected =
                    is_torn(&from, cell_index([9; 3], [centre(x), centre(y), centre(z)]));
                assert_eq!(
                    is_torn(&to, cell_index([5; 3], [x, y, z])),
                    expected,
                    "cellule {x} {y} {z}"
                );
                torn_cells += usize::from(expected);
            }
        }
    }
    assert!(torn_cells > 0);
}

/// T-1466 — l'assembly dont le champ dort écrit la même sauvegarde que celle qui veille : la fente est dans l'instantané.
#[test]
fn t1466_un_champ_endormi_se_sauvegarde_avec_sa_fente() {
    let mut store = store_with(settings(true), region(true, &[], Vec::new()));
    strike_wide(&mut store, 1, 1.0e5, 1.0e9);
    let mask = store.torn(handle(0), 0);
    assert!(!mask.is_empty());
    let awake = by_name(&store);
    assert!(store.rest(handle(0)));
    let asleep = by_name(&store);
    assert_eq!(asleep, awake);
    let mut fresh = store_with(settings(true), region(true, &[], Vec::new()));
    fresh
        .restore_snapshot(handle(0), &asleep)
        .expect("sauvegarde");
    assert_eq!(fresh.torn(handle(0), 0), mask);
}

/// T-1466 — un instantané qui dit où la tôle est déchirée remplace la fente d'avant, il ne s'y ajoute pas.
#[test]
fn t1466_un_instantane_remplace_la_fente_d_avant() {
    let at = |z: f32| Hit {
        point: [0.0, 0.0, z],
        ..wide(1, 1.0e5, 1.0e9)
    };
    let tear = |z: f32| {
        let mut store = store_with(settings(true), region(true, &[], Vec::new()));
        assert!(store.queue(handle(0), at(z).round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
        store
    };
    let (high, mut low) = (tear(0.8), tear(-0.8));
    let (a, b) = (high.torn(handle(0), 0), low.torn(handle(0), 0));
    assert!(
        !a.is_empty() && !b.is_empty() && a != b,
        "deux fentes distinctes"
    );
    let mut blob = Vec::new();
    assert!(high.write_snapshot(handle(0), None, &mut blob));
    low.apply_snapshot(handle(0), &blob).expect("instantané");
    assert_eq!(low.torn(handle(0), 0), a);
}

/// T-1466 — relire une sauvegarde déchirée compte la page du masque : avec une page de moins que ce qu'il faut, la lecture
/// est refusée (`E-8001`), elle ne s'arrête pas en route.
#[test]
fn t1466_la_page_du_masque_se_compte_avant_de_relire() {
    let mut torn = store_with(settings(true), region(true, &[], Vec::new()));
    strike_wide(&mut torn, 1, 1.0e5, 1.0e9);
    assert!(!torn.torn(handle(0), 0).is_empty());
    let torn_blob = by_name(&torn);
    let mut plain = store_with(settings(true), region(false, &[], Vec::new()));
    strike_wide(&mut plain, 1, 1.0e5, 1.0e9);
    assert!(plain.torn(handle(0), 0).is_empty());
    let plain_blob = by_name(&plain);
    let fits = |pages: usize, tears: bool, blob: &[u8]| {
        let mut limited = settings(true);
        limited.max_bytes = pages * ax_mem::DEFORM_PAGE_BYTES;
        let mut store = store_with(limited, region(tears, &[], Vec::new()));
        match store.restore_snapshot(handle(0), blob) {
            Ok(_) => true,
            Err(error) => {
                assert_eq!(error, SnapshotError::Memory);
                false
            }
        }
    };
    let least = |tears: bool, blob: &[u8]| {
        (1..64)
            .find(|pages| fits(*pages, tears, blob))
            .expect("tient en 64 pages")
    };
    let (plain_pages, torn_pages) = (least(false, &plain_blob), least(true, &torn_blob));
    assert_eq!(
        torn_pages,
        plain_pages + 1,
        "une page de plus pour le masque"
    );
}

/// T-1547 — un choc au bord d'une tuile touche ses voisines que sa portée atteint, la sienne comprise, et elles seules.
#[test]
fn t1547_un_choc_au_bord_touche_les_tuiles_voisines() {
    let tile = |x: f32, name: u64, part: u16| {
        let mut desc = desc([9; 3], [x, 0.0, 0.0], [1.0; 3]);
        desc.name_hash = name;
        desc.part = part;
        desc.flags = region_flags::TILED;
        RegionDef::new(&desc, &STEEL, &[0; 92]).expect("tuile")
    };
    // Trois tuiles d'un pavage, et une région d'une autre part au même endroit.
    let definition = DeformDefinition::new(vec![
        tile(0.0, 1, 0),
        tile(2.0, 1, 0),
        tile(4.0, 1, 0),
        tile(2.0, 2, 1),
    ])
    .expect("definition");
    let touched = |x: f32, region: u16| {
        let mut blow = hit(1, 1.0e5, 1.0e9);
        blow.point = [x, 0.0, 0.0];
        blow.region = region;
        let mut out = Vec::new();
        definition.touched(region, &blow.round().kernel(), &mut out);
        out
    };
    assert_eq!(touched(0.0, 0), [0]);
    assert_eq!(touched(0.98, 0), [0, 1]);
    assert_eq!(touched(2.98, 1), [1, 2]);
    assert_eq!(touched(0.98, 3), [3]);
}
