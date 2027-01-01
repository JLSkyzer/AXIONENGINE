//! Le champ, de l'impact au tampon : T-1380 à T-1393, T-1396, T-1398, T-1399 (ADR-237).

mod support;

use ax_deform::level::effective_res;
use ax_deform::{
    surface, Clock, DeformLevel, DeformStore, Pool, RepairError, Runner, Serial, SnapshotError,
};
use ax_det::Step3;
use ax_jobs::{CpuShare, JobBudgets, JobSystem, Side, WorkerPolicy};
use ax_model::dm::deform::{field_flags, DeformLayer, DeformPage};
use std::collections::BTreeMap;
use std::time::Duration;
use support::*;

const TICK: f32 = 0.05;

fn fields(store: &DeformStore, car: u32) -> Vec<Vec<Step3>> {
    (0..3)
        .map(|r| store.plastic(handle(car), r).expect("région"))
        .collect()
}

fn largest(nodes: &[Step3]) -> i32 {
    nodes
        .iter()
        .map(|q| q.iter().map(|c| i32::from(*c).pow(2)).sum())
        .max()
        .unwrap_or(0)
}

#[test]
fn t1380_le_meme_champ_a_tout_niveau_tout_nombre_de_workers_et_tout_budget() {
    const CARS: u32 = 5;
    let crashes: Vec<_> = (0..CARS).map(|c| crash(90 + u64::from(c), 120)).collect();
    let play = |shown: bool, level: DeformLevel, runner: &dyn Runner, budget, batch: usize| {
        let mut store = store_of(settings(shown), CARS);
        store.set_level(level);
        for from in (0..120).step_by(batch) {
            for (car, impacts) in crashes.iter().enumerate() {
                let to = (from + batch).min(120);
                queue_all(&mut store, car as u32, &impacts[from..to]);
            }
            store.step(Clock::Simulation, TICK, budget, runner);
        }
        while store.step(Clock::Simulation, 0.0, None, runner).impacts > 0 {}
        assert_eq!(store.stats().applied, 120 * u64::from(CARS));
        (0..CARS).map(|c| fields(&store, c)).collect::<Vec<_>>()
    };
    let server = play(false, DeformLevel::Medium, &Serial, None, 1);
    assert!(
        server.iter().flatten().all(|f| largest(f) > 10 * 10),
        "les chocs marquent"
    );
    for level in DeformLevel::ALL {
        assert_eq!(play(true, level, &Serial, None, 1), server, "{level:?}");
        // Quatre threads, un budget nul qui reporte tout, des lots d'une autre taille.
        let hurried = play(true, level, &Threads(4), Some(Duration::ZERO), 7);
        assert_eq!(hurried, server, "{level:?} en parallèle");
    }
    // Et sur le pool de jobs du moteur, trois workers et le thread appelant.
    let policy = WorkerPolicy {
        cores: 8,
        side: Side::Server,
        max_workers: 3,
        cpu_share: CpuShare::Fixed(3),
        third_party_present: false,
    };
    let jobs = JobSystem::new(&policy, JobBudgets::default()).expect("pool");
    assert_eq!(Pool(&jobs).width(), 4);
    assert_eq!(
        play(true, DeformLevel::Ultra, &Pool(&jobs), None, 3),
        server
    );
    // Et le niveau peut changer en route.
    let mut store = store_of(settings(true), 1);
    for (n, impact) in crashes[0].iter().enumerate() {
        store.set_level(DeformLevel::ALL[n % 5]);
        queue_all(&mut store, 0, &[*impact]);
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    assert_eq!(fields(&store, 0), server[0]);
}

#[test]
fn t1381_le_client_qui_rejoue_les_impacts_du_serveur_a_ses_empreintes() {
    let mut server = store_of(settings(false), 1);
    let mut client = store_of(settings(true), 1);
    let mut sent = Vec::new();
    let mut last = 0;
    for impact in crash(7, 1000) {
        queue_all(&mut server, 0, &[impact]);
        server.step(Clock::Simulation, TICK, None, &Serial);
        sent.clear();
        server.take_applied(&mut sent);
        for (to, impact) in &sent {
            // Ce qui voyage est le bloc du réseau, pas la structure.
            let mut bytes = Vec::new();
            ax_net::impact::write_block(&[*impact], &mut bytes).expect("bloc");
            for impact in ax_net::impact::read_block(&bytes, 64, 3).expect("bloc") {
                assert!(client.queue(*to, impact));
            }
        }
        client.step(Clock::Simulation, TICK, None, &Serial);
        last += 1;
    }
    assert_eq!(last, 1000);
    let digests = server.digest(handle(0)).expect("déclarée");
    assert_eq!(digests.len(), 3);
    assert_eq!(client.digest(handle(0)), Some(digests));
    assert_eq!(client.stats().refused, 0);
}

#[test]
fn t1381_un_impact_deja_compte_ne_se_rejoue_pas_et_un_impact_refuse_ne_part_pas() {
    let impacts = crash(8, 40);
    let mut server = store_of(settings(false), 1);
    queue_all(&mut server, 0, &impacts);
    server.step(Clock::Simulation, TICK, None, &Serial);
    let before = fields(&server, 0);
    let mut sent = Vec::new();
    server.take_applied(&mut sent);
    assert_eq!(sent.iter().map(|(_, i)| *i).collect::<Vec<_>>(), impacts);
    queue_all(&mut server, 0, &impacts);
    server.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(fields(&server, 0), before);
    assert_eq!(server.stats().stale, 40);
    sent.clear();
    server.take_applied(&mut sent);
    assert!(sent.is_empty());
    // Une région que la definition n'a pas, une assembly inconnue.
    let mut lost = hit(99, 1.0e4, 5.0e8);
    lost.region = 3;
    assert!(!server.queue(handle(0), lost.round()));
    assert!(!server.queue(handle(5), hit(99, 1.0e4, 5.0e8).round()));
    assert_eq!(server.stats().refused, 2);
}

/// Un cube de deux mètres, neuf nœuds par axe, frappé en haut de sa face `+z`.
fn cube(shown: bool) -> DeformStore {
    let mut store = DeformStore::new(settings(shown));
    store.declare(
        handle(0),
        block([9, 9, 9], [1.0; 3], 0.2),
        Clock::Simulation,
    );
    store
}

fn depth(store: &DeformStore) -> f32 {
    store.info(handle(0), 0).map_or(0.0, |i| i.max_plastic)
}

// T-810, T-811, T-812 : un choc faible laisse une petite bosse, locale et à sa mesure ; un choc fort sature à `max_disp` ; des
// chocs répétés s'accumulent sans recul, puis saturent.
#[test]
fn t1382_un_choc_marque_a_sa_mesure_puis_s_accumule_et_sature() {
    let mut depths = Vec::new();
    for energy in [2.0e2, 2.0e3, 2.0e4, 2.0e5, 2.0e7] {
        let mut store = cube(false);
        assert!(store.queue(handle(0), hit(1, energy, 1.0e9).round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
        let nodes = store.plastic(handle(0), 0).expect("région");
        // Local : l'autre bout du cube n'a rien senti.
        assert!(nodes[..81].iter().all(|q| *q == [0; 3]));
        depths.push(depth(&store));
    }
    // 200 J : √(E/H/(πR)) = 1,3 mm, × 0,75 × 0,8 = 0,8 mm, sous un demi-pas ou juste au-dessus.
    assert!(depths[0] <= 0.2 / 127.0, "{depths:?}");
    // 20 kJ : 13 mm, dont les trois quarts d'excès × 0,8 : 7,8 mm, à un demi-pas près.
    assert!((depths[2] - 0.0078).abs() < 0.0009, "{depths:?}");
    assert!(depths.windows(2).all(|d| d[0] <= d[1]), "{depths:?}");
    assert!(depths[4] <= 0.2, "{depths:?}");

    let mut store = cube(false);
    let mut before = 0.0;
    for seq in 1..=60 {
        assert!(store.queue(handle(0), hit(seq, 2.0e5, 1.0e9).round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
        let now = depth(&store);
        assert!(now >= before, "monotone : {before} puis {now}");
        before = now;
    }
    // À saturation, la borne exacte.
    assert!(before <= 0.2 && before > 0.19, "{before}");
    let info = store.info(handle(0), 0).expect("champ");
    assert_ne!(info.header.flags & field_flags::SATURATED, 0);
    assert_eq!(info.header.last_seq, 60);
    assert!((info.header.energy - 60.0 * 2.0e5).abs() < 1.0e3);
    assert!(info.header.max_strain > 0.1);
    assert!(info.header.version > 1);
}

#[test]
fn t1382_un_demi_pas_ne_laisse_pas_de_bosse_meme_repete() {
    let mut store = cube(false);
    for seq in 1..=200 {
        assert!(store.queue(handle(0), hit(seq, 20.0, 1.0e9).round()));
    }
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(depth(&store), 0.0);
    assert_eq!(store.digest(handle(0)), Some(Vec::new()));
    assert_eq!(store.memory().used_bytes(), 0);
}

// T-813, T-814 : sous la limite tout revient ; au-dessus, la bosse reste après le retour élastique.
#[test]
fn t1383_sous_la_limite_tout_revient_au_dessus_la_bosse_reste() {
    let mut store = cube(true);
    assert!(store.queue(handle(0), hit(1, 2.0e5, 2.0e8).round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(depth(&store), 0.0);
    let peak = |store: &DeformStore| {
        store
            .elastic(handle(0), 0)
            .iter()
            .map(|e| e[2].abs())
            .fold(0.0, f32::max)
    };
    let first = peak(&store);
    assert!((first - 0.041).abs() < 0.003, "{first}");
    let mut last = first;
    let mut ticks = 0;
    while store.busy() {
        store.step(Clock::Simulation, TICK, None, &Serial);
        let now = peak(&store);
        assert!(
            now <= last && last - now < first * 0.05,
            "sans saut : {last} puis {now}"
        );
        last = now;
        ticks += 1;
        store.write_pages(usize::MAX, &mut Vec::new());
        assert!(ticks < 200, "le retour finit");
    }
    assert_eq!(last, 0.0);
    // R-1295 : au plus cinq secondes, puis plus une page.
    assert!((60..=202).contains(&ticks), "{ticks}");
    assert_eq!(store.memory().used_bytes(), 0);
    assert_eq!(store.deformed(), 0);

    assert!(store.queue(handle(0), hit(2, 2.0e5, 1.0e9).round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    let marked = depth(&store);
    assert!(marked > 0.02 && peak(&store) > 0.0);
    for _ in 0..150 {
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    assert_eq!(depth(&store), marked);
    assert!(store.elastic(handle(0), 0).is_empty());
    assert!(!store.busy());
}

#[test]
fn t1385_un_bord_soude_ne_bouge_ni_en_plastique_ni_en_elastique_ni_a_l_ecran() {
    for level in [DeformLevel::Low, DeformLevel::Medium, DeformLevel::Ultra] {
        let mut store = store_of(settings(true), 1);
        store.set_level(level);
        queue_all(&mut store, 0, &crash(21, 200));
        for _ in 0..5 {
            store.step(Clock::Simulation, TICK, None, &Serial);
        }
        let definition = car();
        let mut moved = 0;
        for (rank, region) in definition.regions().iter().enumerate() {
            let plastic = store.plastic(handle(0), rank as u16).expect("région");
            let elastic = store.elastic(handle(0), rank as u16);
            for (n, q) in plastic.iter().enumerate() {
                if region.anchored(n) {
                    assert_eq!(*q, [0; 3]);
                    assert!(elastic.get(n).is_none_or(|e| *e == [0.0; 3]));
                } else {
                    moved += usize::from(*q != [0; 3]);
                }
            }
        }
        assert!(moved > 500, "{moved}");
        // Dans la vue réduite, la première colonne est le bord soudé.
        let mut bytes = Vec::new();
        store.write_pages(usize::MAX, &mut bytes);
        let mut rest = &bytes[..];
        while !rest.is_empty() {
            let (page, used) = DeformPage::read_le(rest).expect("page");
            let size = page.layer.element_bytes();
            if page.layer != DeformLayer::Residual {
                for n in 0..usize::from(page.count) {
                    let global = usize::from(page.page) * 256 + n;
                    if global.is_multiple_of(usize::from(page.res[0])) {
                        assert!(page.data[n * size..][..size].iter().all(|b| *b & 0x7F == 0));
                    }
                }
            }
            rest = &rest[used..];
        }
    }
}

// T-808 : une assembly intacte ne prend ni octet d'arène, ni pas de simulation, ni page.
#[test]
fn t1388_une_assembly_intacte_ne_coute_rien_et_une_reparee_y_revient() {
    let mut store = store_of(settings(true), 200);
    for _ in 0..10 {
        let report = store.step(Clock::Simulation, TICK, None, &Serial);
        assert_eq!((report.assemblies, report.nodes), (0, 0));
    }
    assert_eq!(store.memory().allocations(), 0);
    assert_eq!(store.write_pages(usize::MAX, &mut Vec::new()), 0);

    queue_all(&mut store, 3, &crash(5, 60));
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert!(store.memory().used_bytes() > 0);
    assert_eq!(store.deformed(), 1);
    // Par quarts, la réparation avance à chaque fois et finit à zéro.
    let mut before: i64 = i64::MAX;
    let sum = |s: &DeformStore| -> i64 {
        fields(s, 3)
            .iter()
            .flatten()
            .flatten()
            .map(|c| i64::from(*c).abs())
            .sum()
    };
    for _ in 0..8 {
        store.repair(handle(3), None, 0.25).expect("réparation");
        let now = sum(&store);
        assert!(now < before, "{before} puis {now}");
        before = now;
    }
    store.repair(handle(3), None, 1.0).expect("réparation");
    assert_eq!(sum(&store), 0);
    // Les pages nulles se montrent une dernière fois, même tard, puis tout part.
    for _ in 0..110 {
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    assert!(store.info(handle(3), 0).is_some());
    assert!(store.write_pages(usize::MAX, &mut Vec::new()) > 0);
    for _ in 0..101 {
        store.step(Clock::Simulation, TICK, None, &Serial);
        store.write_pages(usize::MAX, &mut Vec::new());
    }
    assert_eq!(store.memory().used_bytes(), 0);
    assert_eq!(store.deformed(), 0);
    assert!(!store.busy());
    assert_eq!(store.info(handle(3), 0), None);
    let report = store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!((report.assemblies, report.nodes), (0, 0));
}

#[test]
fn t1388_reparer_une_part_laisse_les_autres_et_refuse_une_part_hors_bornes() {
    let mut store = store_of(settings(false), 1);
    queue_all(&mut store, 0, &crash(6, 60));
    // Sans pas : la réparation applique d'abord ce qui attend.
    let mut reference = store_of(settings(false), 1);
    queue_all(&mut reference, 0, &crash(6, 60));
    reference.step(Clock::Simulation, TICK, None, &Serial);
    let whole = fields(&reference, 0);
    assert_eq!(store.repair(handle(0), Some(1), 1.0), Ok(1));
    let after = fields(&store, 0);
    assert_eq!((&after[0], &after[2]), (&whole[0], &whole[2]));
    assert!(largest(&whole[1]) > 0 && largest(&after[1]) == 0);
    for bad in [0.0, -1.0, 1.1, f32::NAN] {
        assert_eq!(store.repair(handle(0), None, bad), Err(RepairError::Amount));
    }
    assert_eq!(
        store.repair(handle(9), None, 1.0),
        Err(RepairError::Unknown)
    );
    assert_eq!(store.repair(handle(0), Some(77), 1.0), Ok(0));
}

#[test]
fn t1389_la_normale_analytique_est_celle_de_la_surface_deplacee() {
    let mut store = store_of(settings(false), 1);
    queue_all(&mut store, 0, &crash(33, 80));
    store.step(Clock::Simulation, TICK, None, &Serial);
    let definition = car();
    let mut checked = 0;
    for (rank, region) in definition.regions().iter().enumerate() {
        let nodes = store.plastic(handle(0), rank as u16).expect("région");
        let moved = |p: [f32; 3], n: [f32; 3]| {
            surface::move_vertex(
                region.lattice(),
                |i| surface::plastic_displacement(region, &nodes, i),
                p,
                n,
                0.8,
            )
        };
        let grid = region.lattice();
        for s in 0..400u32 {
            // Au milieu d'une cellule : la dérivée y est continue de part et d'autre.
            let at: [f32; 3] = std::array::from_fn(|axis| {
                let cells = f32::from(grid.res()[axis] - 1);
                let u = (s as f32 * [0.618, 0.414, 0.259][axis]).fract() * cells;
                u.floor() + 0.3 + 0.4 * u.fract()
            });
            let p = std::array::from_fn(|c| {
                grid.origin()[c] + (0..3).map(|a| grid.axes()[a][c] * at[a]).sum::<f32>()
            });
            let h = 0.004;
            let shift = |axis: usize, by: f32| {
                let mut q: [f32; 3] = p;
                q[axis] += by;
                moved(q, [0.0; 3]).position
            };
            // Un plan de normale z : ses deux tangentes par différences centrées, et leur produit.
            let t: [[f32; 3]; 2] = std::array::from_fn(|a| {
                let (hi, lo) = (shift(a, h), shift(a, -h));
                std::array::from_fn(|c| (hi[c] - lo[c]) / (2.0 * h))
            });
            let n = [
                t[0][1] * t[1][2] - t[0][2] * t[1][1],
                t[0][2] * t[1][0] - t[0][0] * t[1][2],
                t[0][0] * t[1][1] - t[0][1] * t[1][0],
            ];
            let length = n.iter().map(|c| c * c).sum::<f32>().sqrt();
            let v = moved(p, [0.0, 0.0, 1.0]);
            if v.inverted || length < 0.05 {
                continue;
            }
            let gap = (0..3)
                .map(|c| (v.normal[c] - n[c] / length).powi(2))
                .sum::<f32>()
                .sqrt();
            assert!(gap < 0.02, "région {rank}, point {s} : {gap}");
            checked += i32::from(v.normal[2] < 0.999);
        }
    }
    assert!(checked > 100, "des normales tournent : {checked}");
}

#[test]
fn t1392_baisser_puis_remonter_le_niveau_garde_le_champ() {
    let mut store = store_of(settings(true), 1);
    store.set_level(DeformLevel::Ultra);
    queue_all(&mut store, 0, &crash(3, 80));
    store.step(Clock::Simulation, TICK, None, &Serial);
    let before = fields(&store, 0);
    let mut pages = Vec::new();
    store.write_pages(usize::MAX, &mut pages);
    let high = plastic_pages(&pages);
    for level in [DeformLevel::Low, DeformLevel::Off, DeformLevel::Medium] {
        store.set_level(level);
        store.step(Clock::Simulation, TICK, None, &Serial);
        assert_eq!(fields(&store, 0), before, "{level:?}");
        pages.clear();
        let written = store.write_pages(usize::MAX, &mut pages);
        match level.max_res() {
            None => assert_eq!(written, 0),
            Some(max) => {
                let mut rest = &pages[..];
                while !rest.is_empty() {
                    let (page, used) = DeformPage::read_le(rest).expect("page");
                    let full = car().regions()[usize::from(page.region)].lattice().res();
                    assert_eq!(Some(page.res), effective_res(full, level));
                    assert!(page.res.iter().all(|r| *r <= max));
                    // Une couche que ce niveau n'a pas ne se montre plus que vide, pour effacer ce qui se voyait.
                    let shown = match page.layer {
                        DeformLayer::Plastic => true,
                        DeformLayer::Elastic => level.elastic(),
                        DeformLayer::Residual => level.residual(),
                    };
                    assert!(shown || page.data.iter().all(|b| *b == 0));
                    rest = &rest[used..];
                }
            }
        }
    }
    store.set_level(DeformLevel::Ultra);
    pages.clear();
    store.write_pages(usize::MAX, &mut pages);
    assert_eq!(plastic_pages(&pages), high, "la vue revient au bit près");
}

fn plastic_pages(bytes: &[u8]) -> Vec<(u16, u16, Vec<u8>)> {
    let mut out = Vec::new();
    let mut rest = bytes;
    while !rest.is_empty() {
        let (page, used) = DeformPage::read_le(rest).expect("page");
        if page.layer == DeformLayer::Plastic && page.data.iter().any(|b| *b != 0) {
            out.push((page.region, page.page, page.data.to_vec()));
        }
        rest = &rest[used..];
    }
    out
}

#[test]
fn t1392_la_vue_reduite_est_la_moyenne_des_noeuds() {
    let mut store = cube(true);
    store.set_level(DeformLevel::Low);
    for (seq, normal) in [[0, 0], [9_000, -7_000], [-12_000, 4_000]]
        .into_iter()
        .enumerate()
    {
        let mut blow = hit(seq as u32 + 1, 2.0e6, 1.0e10);
        blow.normal = normal;
        blow.point = [0.3 * seq as f32, -0.2 * seq as f32, 0.5];
        blow.area = 1.0;
        assert!(store.queue(handle(0), blow.round()));
    }
    store.step(Clock::Simulation, TICK, None, &Serial);
    let nodes = store.plastic(handle(0), 0).expect("région");
    let mut bytes = Vec::new();
    store.write_pages(usize::MAX, &mut bytes);
    let (page, _) = DeformPage::read_le(&bytes).expect("page");
    assert_eq!(page.res, [6; 3]);
    // Neuf nœuds sur six : 0 | 1 2 | 3 | 4 5 | 6 | 7 8 selon le plus proche, les bouts sur eux-mêmes.
    let near = |i: usize| (i as f32 * 5.0 / 8.0 + 0.5) as usize;
    for (view, raw) in page.data.chunks_exact(4).enumerate().take(216) {
        let at = [view % 6, view / 6 % 6, view / 36];
        let mut sum = [0i32; 3];
        let mut count = 0;
        for (n, q) in nodes.iter().enumerate() {
            if [n % 9, n / 9 % 9, n / 81].map(near) == at {
                count += 1;
                for c in 0..3 {
                    sum[c] += i32::from(q[c]);
                }
            }
        }
        for c in 0..3 {
            let mean = (f64::from(sum[c]) / f64::from(count)).round();
            assert_eq!(f64::from(raw[c] as i8), mean, "nœud {at:?}");
        }
    }
}

// T-809, T-854 : mille objets tiennent le plafond de champs et de mémoire, et les refus se comptent.
#[test]
fn t1393_mille_objets_tiennent_le_plafond_et_le_disent() {
    let mut store = store_of(settings(true), 1000);
    for tick in 0..6u32 {
        for car in 0..1000 {
            let from = (tick * 5) as usize;
            queue_all(&mut store, car, &crash(u64::from(car), 30)[from..from + 5]);
        }
        store.step(
            Clock::Simulation,
            TICK,
            Some(Duration::from_micros(1500)),
            &Threads(4),
        );
        store.write_pages(256, &mut Vec::new());
    }
    while store
        .step(Clock::Simulation, 0.0, None, &Threads(4))
        .impacts
        > 0
    {}
    // 256 assemblies gardent leur champ, les autres n'en prennent pas ; rien ne se perd en silence.
    assert_eq!(store.deformed(), 256);
    let stats = *store.stats();
    assert_eq!(stats.refused_count, 744 * 30);
    assert_eq!(stats.applied, 256 * 30);
    assert!(stats.deferred > 0, "le budget de temps a joué");
    assert!(store.memory().peak_bytes() <= settings(true).max_bytes);
    assert_eq!(stats.refused_memory, 0);
}

#[test]
fn t1393_un_impact_n_attend_pas_plus_que_la_borne() {
    let mut store = store_of(settings(false), 40);
    for car in 0..40 {
        queue_all(&mut store, car, &crash(1, 4));
    }
    let mut ticks = 0;
    let mut applied = 0;
    while applied < 160 {
        // Budget nul : une assembly par tick, jusqu'à ce que l'attente l'emporte.
        applied += store
            .step(Clock::Simulation, TICK, Some(Duration::ZERO), &Serial)
            .impacts;
        ticks += 1;
    }
    assert_eq!(ticks, ax_deform::store::MAX_WAIT + 1);
}

#[test]
fn t1396_un_instantane_rend_le_champ_au_bit_pres_sans_rejeu() {
    let impacts = crash(12, 90);
    let mut server = store_of(settings(false), 1);
    queue_all(&mut server, 0, &impacts);
    server.step(Clock::Simulation, TICK, None, &Serial);
    let mut blob = Vec::new();
    assert!(server.write_snapshot(handle(0), None, &mut blob));
    let mut late = store_of(settings(true), 1);
    // Un vieux choc que l'instantané compte déjà attend encore.
    queue_all(&mut late, 0, &impacts[80..]);
    late.apply_snapshot(handle(0), &blob)
        .expect("instantané sain");
    late.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(fields(&late, 0), fields(&server, 0));
    assert_eq!(late.digest(handle(0)), server.digest(handle(0)));
    let (a, b) = (late.info(handle(0), 2), server.info(handle(0), 2));
    let (a, b) = (a.expect("champ").header, b.expect("champ").header);
    assert!(a.max_strain > 0.0 && a.max_strain <= b.max_strain + 1.0e-6);
    assert_eq!(
        a.flags & field_flags::SATURATED,
        b.flags & field_flags::SATURATED
    );
    // La suite est la même des deux côtés.
    let next = crash(12, 120);
    queue_all(&mut server, 0, &next[90..]);
    queue_all(&mut late, 0, &next[90..]);
    server.step(Clock::Simulation, TICK, None, &Serial);
    late.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(late.digest(handle(0)), server.digest(handle(0)));

    // Partiel : une région corrigée, les autres intactes, et une région nulle s'écrit.
    let whole = fields(&server, 0);
    late.repair(handle(0), None, 1.0).expect("réparation");
    blob.clear();
    server.write_snapshot(handle(0), Some(&[1]), &mut blob);
    late.apply_snapshot(handle(0), &blob)
        .expect("instantané sain");
    let now = fields(&late, 0);
    assert_eq!(now[1], whole[1]);
    assert_eq!((largest(&now[0]), largest(&now[2])), (0, 0));
    server.repair(handle(0), Some(1), 1.0).expect("réparation");
    blob.clear();
    server.write_snapshot(handle(0), Some(&[1]), &mut blob);
    late.apply_snapshot(handle(0), &blob)
        .expect("instantané sain");
    assert_eq!(largest(&fields(&late, 0)[1]), 0);
    // Entier : une région absente est nulle.
    queue_all(&mut late, 0, &crash(12, 160)[120..]);
    late.step(Clock::Simulation, TICK, None, &Serial);
    assert!(largest(&fields(&late, 0)[2]) > 0);
    server.repair(handle(0), None, 1.0).expect("réparation");
    blob.clear();
    server.write_snapshot(handle(0), None, &mut blob);
    assert_eq!(blob.len(), 4);
    late.apply_snapshot(handle(0), &blob)
        .expect("instantané sain");
    assert_eq!(late.digest(handle(0)), Some(Vec::new()));
}

#[test]
fn t1396_un_instantane_abime_est_refuse_et_nomme_sans_rien_changer() {
    let mut store = store_of(settings(false), 1);
    queue_all(&mut store, 0, &crash(14, 50));
    store.step(Clock::Simulation, TICK, None, &Serial);
    let mut blob = Vec::new();
    store.write_snapshot(handle(0), None, &mut blob);
    let before = fields(&store, 0);
    let version = store.info(handle(0), 0).expect("champ").header.version;
    let mut refuse = |bytes: &[u8]| {
        let error = store.apply_snapshot(handle(0), bytes).err();
        assert_eq!(fields(&store, 0), before);
        assert_eq!(
            store.info(handle(0), 0).expect("champ").header.version,
            version
        );
        error
    };
    let altered = |at: usize, value: u8| {
        let mut bytes = blob.clone();
        bytes[at] = value;
        bytes
    };
    for end in 0..blob.len() {
        assert!(refuse(&blob[..end]).is_some(), "coupé à {end}");
    }
    assert_eq!(refuse(&altered(0, 3)), Some(SnapshotError::Version));
    assert_eq!(refuse(&altered(1, 2)), Some(SnapshotError::Version));
    assert_eq!(refuse(&altered(1, 3)), Some(SnapshotError::Version));
    assert_eq!(refuse(&altered(2, 4)), Some(SnapshotError::Region));
    assert_eq!(refuse(&altered(4, 9)), Some(SnapshotError::Region));
    assert_eq!(refuse(&altered(6, 11)), Some(SnapshotError::Shape));
    assert_eq!(refuse(&altered(9, blob[9] ^ 1)), Some(SnapshotError::Shape));
    assert_eq!(refuse(&altered(13, 0x80)), Some(SnapshotError::Shape));
    let long = [&blob[..], &[0]].concat();
    assert_eq!(refuse(&long), Some(SnapshotError::Length));
    // Des trames bien formées qui portent ce que le noyau n'écrit jamais : trop loin, ancré, retourné, trop court.
    let region = car();
    let count = region.regions()[0].lattice().node_count();
    let frame = |edit: &dyn Fn(&mut Vec<i8>)| {
        let mut nodes = vec![0i8; count * 3];
        edit(&mut nodes);
        let raw: Vec<u8> = nodes.iter().map(|c| *c as u8).collect();
        let frame = ax_asset::compression::compress(&raw, 3).expect("zstd");
        let mut bytes = blob[..18].to_vec();
        bytes[2..4].copy_from_slice(&1u16.to_le_bytes());
        bytes.extend((frame.len() as u32).to_le_bytes());
        // L'empreinte du nom de la région : la forme de la version 2.
        bytes.extend_from_slice(&blob[22..30]);
        bytes.extend(frame);
        bytes
    };
    assert_eq!(refuse(&frame(&|n| n[3] = -128)), Some(SnapshotError::Nodes));
    assert_eq!(
        refuse(&frame(&|n| n[3..5].fill(100))),
        Some(SnapshotError::Nodes)
    );
    assert_eq!(refuse(&frame(&|n| n[0] = 1)), Some(SnapshotError::Nodes));
    // Tout le capot glissé de 135 pas : aucune cellule ne se retourne, mais aucun nœud ne va si loin.
    let slid = frame(&|n| {
        for (node, q) in n.chunks_exact_mut(3).enumerate() {
            if node % 12 != 0 {
                q.copy_from_slice(&[0, 90, 100]);
            }
        }
    });
    assert_eq!(refuse(&slid), Some(SnapshotError::Nodes));
    // La même région deux fois.
    let one = frame(&|_| {});
    let mut twice = [&one[..], &one[4..]].concat();
    twice[2] = 2;
    assert_eq!(refuse(&twice), Some(SnapshotError::Region));
    // Capot : 5,4 cm par cellule le long de y, 0,3 m d'épaisseur sur 8 cellules : 3,75 cm ; 100 pas de 1,6 mm la passent.
    assert_eq!(refuse(&frame(&|n| n[4] = 100)), Some(SnapshotError::Nodes));
    assert_eq!(
        refuse(&frame(&|n| n.truncate(9))),
        Some(SnapshotError::Frame)
    );
    assert_eq!(
        store.apply_snapshot(handle(4), &blob),
        Err(SnapshotError::Unknown)
    );
    assert!(!store.write_snapshot(handle(4), None, &mut Vec::new()));
}

#[test]
fn t1398_a_q4_la_tole_oscille_et_revient_a_zero_sans_partir() {
    let mut store = cube(true);
    store.set_level(DeformLevel::Ultra);
    assert!(store.queue(handle(0), hit(1, 2.0e5, 2.0e8).round()));
    let centre = 4 + 9 * (4 + 9 * 6);
    let mut signs = 0;
    let mut previous = 0.0f32;
    let mut peak = 0.0f32;
    for _ in 0..110 {
        store.step(Clock::Simulation, 0.02, None, &Serial);
        let e = store.elastic(handle(0), 0);
        let now = e.get(centre).map_or(0.0, |e| e[2]);
        signs += i32::from(now * previous < 0.0);
        previous = if now == 0.0 { previous } else { now };
        peak = peak.max(e.iter().map(|e| e[2].abs()).fold(0.0, f32::max));
    }
    assert!(signs >= 2, "elle repasse par zéro : {signs}");
    assert!(peak < 0.1, "elle ne part pas : {peak}");
    for _ in 0..150 {
        store.step(Clock::Simulation, 0.02, None, &Serial);
        store.write_pages(usize::MAX, &mut Vec::new());
    }
    assert!(store.elastic(handle(0), 0).is_empty());
    assert_eq!(depth(&store), 0.0);
}

#[test]
fn t1398_les_residus_n_existent_qu_a_q3_et_q4_bornes_et_plafonnes() {
    let run = |level, max_residuals| {
        let mut settings = settings(true);
        settings.max_residuals = max_residuals;
        let mut store = store_of(settings, 1);
        store.set_level(level);
        queue_all(&mut store, 0, &crash(17, 60));
        store.step(Clock::Simulation, TICK, None, &Serial);
        store
    };
    assert!(run(DeformLevel::Medium, 4096)
        .residuals(handle(0), 2)
        .is_empty());
    let free = run(DeformLevel::High, 4096);
    let all: Vec<_> = (0..3).map(|r| free.residuals(handle(0), r)).collect();
    assert!(all.iter().map(Vec::len).sum::<usize>() > 100);
    for entry in all.iter().flatten() {
        // Un quart de 127 pas, à l'arrondi près.
        let squared: i32 = entry.disp.iter().map(|c| i32::from(*c).pow(2)).sum();
        assert!(squared > 0 && squared <= 33 * 33, "{entry:?}");
        assert_eq!(entry.vertex_index % 2, 0);
    }
    // Un sommet d'une cellule soudée n'en a pas : il décollerait du bord.
    for (region, res) in all.iter().zip([12.0f32, 8.0, 16.0]) {
        for entry in region {
            let along = ((entry.vertex_index / 2) as f32 * 0.618).fract() * (res - 1.0);
            assert!(along > 0.99, "{entry:?} à {along}");
        }
    }
    assert!(all
        .iter()
        .all(|r| r.windows(2).all(|p| p[0].vertex_index < p[1].vertex_index)));
    let info = free.info(handle(0), 2).expect("champ").header;
    assert_eq!(info.residual_count as usize, all[2].len());
    assert_ne!(info.flags & field_flags::HAS_RESIDUAL, 0);
    // Plafond de 30 pour l'assembly : dix par région, rangs toujours croissants.
    let tight = run(DeformLevel::Ultra, 30);
    for r in 0..3 {
        let kept = tight.residuals(handle(0), r);
        assert!(kept.len() <= 10);
        assert!(kept
            .windows(2)
            .all(|p| p[0].vertex_index < p[1].vertex_index));
    }
}

#[test]
fn t1398_un_residu_rapproche_le_sommet_du_creux_voulu() {
    // Un choc au milieu d'une cellule, au plus loin de ses nœuds : la grille seule le manque presque.
    let mut desc = desc([4, 4, 4], [0.0; 3], [1.5; 3]);
    desc.max_disp = 0.4;
    let point = [0.0, 0.0, 1.0];
    let region = ax_deform::RegionDef::new(&desc, &STEEL, &[0; 8])
        .expect("région")
        .with_samples(vec![ax_deform::Sample {
            vertex: 9,
            position: point,
        }])
        .expect("sommet");
    let definition = ax_deform::DeformDefinition::new(vec![region]).expect("definition");
    let mut store = DeformStore::new(settings(true));
    store.set_level(DeformLevel::High);
    store.declare(handle(0), definition.into(), Clock::Simulation);
    let mut blow = hit(1, 4.0e5, 1.0e10);
    blow.point = point;
    assert!(store.queue(handle(0), blow.round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    // 5,8 cm de profondeur, × 0,975 × 0,8 : 4,5 cm voulus au point d'impact.
    let step = 0.4 / 127.0;
    let nodes = store.plastic(handle(0), 0).expect("région");
    let definition = store.info(handle(0), 0).expect("champ");
    assert_eq!(definition.header.quant_step, step);
    let grid =
        ax_det::Lattice::new([4; 3], [0.0; 3], [1.5; 3], [0.0, 0.0, 0.0, 1.0]).expect("grille");
    let alone = surface::move_vertex(
        &grid,
        |n| nodes[n].map(|c| f32::from(c) * step),
        point,
        [0.0, 0.0, 1.0],
        1.0,
    );
    let shown = store.residuals(handle(0), 0);
    let with = alone.position[2] + f32::from(shown[0].disp[2]) * step;
    let wanted = point[2] - 0.0455;
    assert!((alone.position[2] - wanted).abs() > 0.01, "{alone:?}");
    assert!((with - wanted).abs() < 0.005, "{with} contre {wanted}");
}

#[test]
fn t1399_faute_de_place_le_rebond_cede_puis_les_champs_dorment_sans_rien_perdre() {
    const CARS: u32 = 12;
    let reference = {
        let mut store = store_of(settings(false), CARS);
        for car in 0..CARS {
            queue_all(&mut store, car, &crash(u64::from(car), 80));
        }
        store.step(Clock::Simulation, TICK, None, &Serial);
        (0..CARS).map(|c| fields(&store, c)).collect::<Vec<_>>()
    };
    let mut tight = settings(true);
    tight.max_bytes = 130 << 10;
    let mut store = store_of(tight, CARS);
    for car in 0..CARS {
        queue_all(&mut store, car, &crash(u64::from(car), 80));
        store.step(Clock::Simulation, TICK, None, &Serial);
        // La plus lointaine cède d'abord, à ancienneté égale.
        store.observe(handle(car), 100.0 - car as f32);
    }
    let stats = *store.stats();
    assert!(stats.compacted > 0 && stats.evicted > 0, "{stats:?}");
    assert_eq!(
        (stats.refused_memory, stats.applied),
        (0, 80 * u64::from(CARS))
    );
    assert!(store.memory().peak_bytes() <= tight.max_bytes);
    assert!(store.dormant_bytes() > 0);
    assert_eq!(store.deformed(), CARS as usize);
    for car in 0..CARS {
        assert_eq!(
            fields(&store, car),
            reference[car as usize],
            "voiture {car}"
        );
    }
    // Un choc réveille, et le champ reprend où il en était, rangs compris : les vieux chocs ne se rejouent pas.
    assert_eq!(store.info(handle(0), 2), None, "la première dort");
    queue_all(&mut store, 0, &crash(0, 80));
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(store.stats().stale, 80);
    assert_eq!(fields(&store, 0), reference[0]);
    let more = crash(0, 90);
    queue_all(&mut store, 0, &more[80..]);
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert!(store.stats().woken > 0);
    let mut plain = store_of(settings(false), 1);
    queue_all(&mut plain, 0, &more);
    plain.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(fields(&store, 0), fields(&plain, 0));
    // Tout se rend, endormis compris.
    store.clear();
    assert!(store.memory().is_balanced());
    assert_eq!((store.dormant_bytes(), store.deformed()), (0, 0));
}

#[test]
fn t1399_sans_aucune_place_l_impact_est_refuse_et_compte() {
    let mut none = settings(true);
    none.max_bytes = 15 << 10;
    none.record = true;
    let mut store = store_of(none, 1);
    let mut blow = hit(1, 1.0e5, 1.0e9);
    blow.region = 2;
    // La caisse demande seize pages, il y en a quinze ; le capot en demande deux.
    assert!(store.queue(handle(0), blow.round()));
    blow = hit(2, 1.0e5, 1.0e9);
    blow.point = [0.0, 0.8, 1.6];
    assert!(store.queue(handle(0), blow.round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(store.stats().refused_memory, 1);
    assert_eq!(store.stats().applied, 1);
    let field = fields(&store, 0);
    assert_eq!(largest(&field[2]), 0);
    assert!(largest(&field[0]) > 0);
    // Ce qui est refusé ne s'envoie pas.
    let mut sent = Vec::new();
    store.take_applied(&mut sent);
    assert_eq!(sent.len(), 1);
    assert_eq!(sent[0].1.codes().seq, 2);
}

#[test]
fn t1399_le_plafond_d_une_assembly_rend_le_transitoire_jamais_le_plastique() {
    let mut small = settings(true);
    small.max_assembly_bytes = 40 << 10;
    let mut store = store_of(small, 1);
    store.set_level(DeformLevel::Ultra);
    queue_all(&mut store, 0, &crash(2, 60));
    store.step(Clock::Simulation, TICK, None, &Serial);
    let pages: usize = (0..3)
        .filter_map(|r| store.info(handle(0), r))
        .map(|i| i.pages)
        .sum();
    assert!(pages <= 40, "{pages}");
    assert!(store.stats().compacted > 0);
    let mut plain = store_of(settings(false), 1);
    queue_all(&mut plain, 0, &crash(2, 60));
    plain.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(fields(&store, 0), fields(&plain, 0));
}

#[test]
fn t1393_les_pages_reprennent_ou_elles_s_etaient_arretees() {
    let mut store = store_of(settings(true), 6);
    for car in 0..6 {
        queue_all(&mut store, car, &crash(u64::from(car), 40));
    }
    store.step(Clock::Simulation, TICK, None, &Serial);
    let mut all = Vec::new();
    let mut rounds = 0;
    loop {
        let mut bytes = Vec::new();
        let written = store.write_pages(4, &mut bytes);
        assert!(written <= 4);
        if written == 0 {
            break;
        }
        let mut rest = &bytes[..];
        while !rest.is_empty() {
            let (page, used) = DeformPage::read_le(rest).expect("page");
            all.push((
                page.assembly.index,
                page.region,
                page.layer as u8,
                page.page,
            ));
            rest = &rest[used..];
        }
        rounds += 1;
    }
    assert!(rounds > 6);
    let total = all.len();
    all.sort_unstable();
    all.dedup();
    assert_eq!(all.len(), total, "aucune page écrite deux fois");
    assert_eq!(all.iter().filter(|p| p.1 == 0 && p.2 == 0).count(), 6 * 2);
}

#[test]
fn t1383_chaque_horloge_n_avance_que_les_siennes() {
    let mut store = cube(true);
    store.declare(handle(1), block([9, 9, 9], [1.0; 3], 0.2), Clock::Replay);
    for car in 0..2 {
        assert!(store.queue(handle(car), hit(1, 2.0e5, 1.0e9).round()));
    }
    let peak = |store: &DeformStore, car| {
        store
            .elastic(handle(car), 0)
            .iter()
            .map(|e| e[2].abs())
            .fold(0.0, f32::max)
    };
    assert_eq!(
        store
            .step(Clock::Simulation, TICK, None, &Serial)
            .assemblies,
        1
    );
    let simulated = peak(&store, 0);
    assert!(simulated > 0.0 && store.info(handle(1), 0).is_none());
    assert_eq!(store.step(Clock::Replay, TICK, None, &Serial).assemblies, 1);
    assert_eq!(peak(&store, 0), simulated);
    assert_eq!(peak(&store, 1), simulated, "le même choc, le même pas");
}

/// Une région seule de `res` nœuds sur une boîte de demi-côté `half`, dans l'acier de `damping`.
fn alone(res: u8, half: f32, max_disp: f32, damping: f32, sample: Option<[f32; 3]>) -> DeformStore {
    let mut desc = desc([res; 3], [0.0; 3], [half; 3]);
    desc.max_disp = max_disp;
    let anchors = vec![0; (desc.node_count as usize).div_ceil(8)];
    let material = ax_deform::DeformMaterial { damping, ..STEEL };
    let samples = sample.map(|position| ax_deform::Sample {
        vertex: 9,
        position,
    });
    let region = ax_deform::RegionDef::new(&desc, &material, &anchors)
        .expect("région")
        .with_samples(samples.into_iter().collect())
        .expect("sommet");
    let definition = ax_deform::DeformDefinition::new(vec![region]).expect("definition");
    let mut store = DeformStore::new(settings(true));
    store.set_level(DeformLevel::High);
    store.declare(handle(0), definition.into(), Clock::Simulation);
    store
}

fn elastic_peak(store: &DeformStore, car: u32) -> f32 {
    let field = store.elastic(handle(car), 0);
    field
        .iter()
        .map(|e| e.iter().map(|c| c * c).sum::<f32>().sqrt())
        .fold(0.0, f32::max)
}

#[test]
fn t1398_un_residu_ne_ranime_pas_un_choc_corrige_et_ne_depasse_pas_sa_borne() {
    let point = [0.1, 0.1, 0.1];
    // Un nœud de cellules de 20 cm poussé trois fois au même endroit : la correction joue, et le résidu ne la défait pas.
    let mut store = alone(4, 0.3, 0.3, 0.1, Some(point));
    let mut blow = hit(1, 2.0e6, 1.0e10);
    for seq in 1..=3 {
        (blow.seq, blow.point) = (seq, point);
        assert!(store.queue(handle(0), blow.round()));
    }
    store.step(Clock::Simulation, 0.0, None, &Serial);
    assert!(store.stats().inverted_cells > 0 && depth(&store) > 0.0);
    assert!(store.residuals(handle(0), 0).is_empty());
    // Au milieu d'une cellule d'un mètre, 31 cm voulus et presque rien rendu : le quart de 40 cm, pas plus.
    let mut store = alone(4, 1.5, 0.4, 0.1, Some([0.0, 0.0, 1.0]));
    blow = hit(1, 1.0e8, 1.0e10);
    blow.point = [0.0, 0.0, 1.0];
    assert!(store.queue(handle(0), blow.round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    let shown = store.residuals(handle(0), 0);
    let length = shown[0]
        .disp
        .iter()
        .map(|c| f32::from(*c).powi(2))
        .sum::<f32>()
        .sqrt();
    assert!((30.0..=33.0).contains(&length), "{length}");
}

#[test]
fn t1398_au_dela_du_plafond_les_residus_les_plus_forts_restent() {
    let run = |cap| {
        let mut settings = settings(true);
        settings.max_residuals = cap;
        let mut store = store_of(settings, 1);
        store.set_level(DeformLevel::High);
        let mut blow = hit(1, 4.0e5, 1.0e10);
        (blow.region, blow.point, blow.area) = (2, [0.1, 0.7, -0.6], 1.0);
        assert!(store.queue(handle(0), blow.round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
        store.residuals(handle(0), 2)
    };
    let mut free = run(4096);
    assert!(free.len() > 10, "{}", free.len());
    let strength = |e: &ax_model::dm::deform::ResidualEntry| -> i32 {
        e.disp.iter().map(|c| i32::from(*c).pow(2)).sum()
    };
    free.sort_by_key(|e| (-strength(e), e.vertex_index));
    assert!(strength(&free[0]) > strength(free.last().expect("résidus")));
    free.truncate(10);
    free.sort_by_key(|e| e.vertex_index);
    assert_eq!(run(30), free);
}

#[test]
fn t1383_l_elastique_se_borne_s_amortit_et_ne_perd_pas_de_temps() {
    // Dix chocs de 4 cm sous la limite : 40 cm demandés, 20 permis.
    let mut store = cube(true);
    for seq in 1..=10 {
        assert!(store.queue(handle(0), hit(seq, 2.0e5, 2.0e8).round()));
    }
    store.step(Clock::Simulation, 0.0, None, &Serial);
    let peak = elastic_peak(&store, 0);
    assert!(peak > 0.19 && peak < 0.2005, "{peak}");
    // Une cellule que l'élastique retournerait le voit réduit.
    let mut store = alone(4, 0.3, 0.3, 0.1, None);
    for seq in 1..=3 {
        let mut blow = hit(seq, 2.0e6, 2.0e8);
        blow.point = [0.1, 0.1, 0.1];
        assert!(store.queue(handle(0), blow.round()));
    }
    store.step(Clock::Simulation, 0.0, None, &Serial);
    assert!(store.stats().inverted_cells > 0);
    assert!(elastic_peak(&store, 0) < 0.2);
    // L'amortissement du matériau : 10 par seconde sur un vingtième de seconde, la moitié.
    let after = |damping| {
        let mut store = alone(9, 1.0, 0.2, damping, None);
        assert!(store.queue(handle(0), hit(1, 2.0e5, 2.0e8).round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
        elastic_peak(&store, 0)
    };
    assert!((after(10.0) / after(0.0) - 0.5).abs() < 0.01);
    // Un budget nul n'avance qu'une assembly par tick : ce que l'autre a manqué lui est rendu.
    let run = |budget| {
        let mut store = cube(true);
        store.declare(
            handle(1),
            block([9, 9, 9], [1.0; 3], 0.2),
            Clock::Simulation,
        );
        for car in 0..2 {
            assert!(store.queue(handle(car), hit(1, 2.0e5, 2.0e8).round()));
        }
        store.step(Clock::Simulation, TICK, None, &Serial);
        for _ in 0..40 {
            store.step(Clock::Simulation, TICK, budget, &Serial);
        }
        store.step(Clock::Simulation, TICK, None, &Serial);
        [elastic_peak(&store, 0), elastic_peak(&store, 1)]
    };
    let (free, hurried) = (run(None), run(Some(Duration::ZERO)));
    for (a, b) in free.iter().zip(hurried) {
        assert!(*a > 0.0 && (b / a - 1.0).abs() < 0.02, "{a} puis {b}");
    }
}

#[test]
fn t1388_un_champ_sans_bosse_se_rend_au_bout_du_delai() {
    let mut store = cube(true);
    store.set_level(DeformLevel::Low);
    assert!(store.queue(handle(0), hit(1, 2.0e5, 2.0e8).round()));
    for _ in 0..90 {
        store.step(Clock::Simulation, TICK, None, &Serial);
        store.write_pages(usize::MAX, &mut Vec::new());
        assert!(store.info(handle(0), 0).is_some());
    }
    for _ in 0..12 {
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    assert!(store.info(handle(0), 0).is_none() && !store.busy());
}

#[test]
fn t1388_une_reparation_coupe_le_rebond() {
    let mut store = cube(true);
    assert!(store.queue(handle(0), hit(1, 2.0e5, 1.0e9).round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert!(elastic_peak(&store, 0) > 0.0);
    let marked = depth(&store);
    assert_eq!(store.repair(handle(0), None, 0.5), Ok(1));
    assert!(store.elastic(handle(0), 0).is_empty());
    assert!((depth(&store) / marked - 0.5).abs() < 0.1);
}

#[test]
fn t1393_une_file_pleine_refuse_et_le_compte() {
    let mut store = cube(false);
    let full = ax_deform::store::MAX_QUEUE as u32;
    for seq in 1..=full {
        assert!(store.queue(handle(0), hit(seq, 1.0, 1.0).round()));
    }
    assert!(!store.queue(handle(0), hit(full + 1, 1.0, 1.0).round()));
    assert_eq!(store.stats().refused, 1);
}

#[test]
fn t1393_un_engin_qui_encaisse_ne_prive_pas_les_autres_de_pages() {
    let mut store = cube(true);
    for car in 1..3 {
        store.declare(
            handle(car),
            block([9, 9, 9], [1.0; 3], 0.2),
            Clock::Simulation,
        );
        assert!(store.queue(handle(car), hit(1, 2.0e5, 1.0e9).round()));
    }
    let mut served = [false; 3];
    for seq in 1..=20 {
        assert!(store.queue(handle(0), hit(seq, 2.0e5, 1.0e9).round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
        let mut bytes = Vec::new();
        store.write_pages(2, &mut bytes);
        let mut rest = &bytes[..];
        while !rest.is_empty() {
            let (page, used) = DeformPage::read_le(rest).expect("page");
            served[page.assembly.index as usize] = true;
            rest = &rest[used..];
        }
    }
    assert_eq!(served, [true; 3]);
}

/// Ce que le rendu tient : la dernière page reçue de chaque place, tant que la résolution de la région ne change pas.
#[derive(Default)]
struct Screen {
    regions: BTreeMap<u16, ([u8; 3], Pages)>,
}

/// Les octets d'une page, par couche et par rang.
type Pages = BTreeMap<(u8, u16), Vec<u8>>;

impl Screen {
    fn read(&mut self, store: &mut DeformStore) {
        let mut bytes = Vec::new();
        store.write_pages(usize::MAX, &mut bytes);
        let mut rest = &bytes[..];
        while !rest.is_empty() {
            let (page, used) = DeformPage::read_le(rest).expect("page");
            let (res, pages) = self.regions.entry(page.region).or_default();
            if *res != page.res {
                *res = page.res;
                pages.clear();
            }
            pages.insert((page.layer as u8, page.page), page.data.to_vec());
            rest = &rest[used..];
        }
    }

    /// Les pages de cette couche qui portent autre chose que des zéros.
    fn filled(&self, layer: DeformLayer) -> usize {
        self.regions
            .values()
            .flat_map(|(_, pages)| pages)
            .filter(|((of, _), data)| *of == layer as u8 && data.iter().any(|b| *b != 0))
            .count()
    }

    fn blank(&self) -> bool {
        DeformLayer::ALL
            .iter()
            .all(|layer| self.filled(*layer) == 0)
    }
}

#[test]
fn t1742_un_niveau_sans_elastique_efface_le_rebond_qui_se_voyait() {
    // Cinq nœuds par axe : la vue garde sa résolution à tout niveau, rien ne la refait à neuf.
    let mut store = DeformStore::new(settings(true));
    store.declare(
        handle(0),
        block([5, 5, 5], [1.0; 3], 0.2),
        Clock::Simulation,
    );
    store.set_level(DeformLevel::High);
    let mut screen = Screen::default();
    assert!(store.queue(handle(0), hit(1, 2.0e5, 1.0e9).round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    screen.read(&mut store);
    assert!(screen.filled(DeformLayer::Elastic) > 0);
    store.set_level(DeformLevel::Low);
    screen.read(&mut store);
    assert_eq!(screen.filled(DeformLayer::Elastic), 0);
    assert!(
        screen.filled(DeformLayer::Plastic) > 0,
        "la bosse reste (R-1231)"
    );
}

#[test]
fn t1742_une_tole_reparee_quand_rien_ne_se_montre_s_efface_aussi() {
    let mut store = store_of(settings(true), 1);
    store.set_level(DeformLevel::Ultra);
    let mut screen = Screen::default();
    queue_all(&mut store, 0, &crash(21, 60));
    store.step(Clock::Simulation, TICK, None, &Serial);
    screen.read(&mut store);
    assert!(DeformLayer::ALL.iter().all(|l| screen.filled(*l) > 0));
    // Trop loin pour se voir : `Q-0` n'écrit rien, le rendu garde ce qu'il avait.
    store.set_level(DeformLevel::Off);
    let held = screen.filled(DeformLayer::Plastic);
    screen.read(&mut store);
    assert_eq!(screen.filled(DeformLayer::Plastic), held);
    store.repair(handle(0), None, 1.0).expect("réparation");
    for _ in 0..110 {
        store.step(Clock::Simulation, TICK, None, &Serial);
        screen.read(&mut store);
    }
    assert_eq!(store.info(handle(0), 0), None, "le champ est rendu");
    assert!(
        screen.blank(),
        "de retour, elle se montrerait encore cabossée"
    );
}

#[test]
fn t1742_un_champ_reveille_sait_ce_que_le_rendu_montre_encore() {
    let mut store = store_of(settings(true), 1);
    store.set_level(DeformLevel::High);
    let mut screen = Screen::default();
    queue_all(&mut store, 0, &crash(22, 60));
    store.step(Clock::Simulation, TICK, None, &Serial);
    screen.read(&mut store);
    assert!(DeformLayer::ALL.iter().all(|l| screen.filled(*l) > 0));
    // Endormi en plein rebond, puis réparé : ni le rebond ni les résidus ne restent à l'écran.
    assert!(store.rest(handle(0)));
    store.repair(handle(0), None, 1.0).expect("réparation");
    screen.read(&mut store);
    assert!(screen.blank());

    // Endormi en plein rebond et laissé là : le rebond s'efface, la bosse et ses résidus restent.
    queue_all(&mut store, 0, &crash(23, 120)[60..]);
    store.step(Clock::Simulation, TICK, None, &Serial);
    screen.read(&mut store);
    assert!(screen.filled(DeformLayer::Elastic) > 0);
    assert!(store.rest(handle(0)));
    screen.read(&mut store);
    assert_eq!(screen.filled(DeformLayer::Elastic), 0);
    assert!(screen.filled(DeformLayer::Plastic) > 0);
    assert!(screen.filled(DeformLayer::Residual) > 0);
    // Les résidus restés à l'écran s'effacent encore, une fois la tôle réparée.
    store.repair(handle(0), None, 1.0).expect("réparation");
    screen.read(&mut store);
    assert!(screen.blank());
}

#[test]
fn t1399_a_anciennete_egale_la_plus_lointaine_s_endort_et_garde_ses_pages_a_montrer() {
    // `Q-1` : aucune couche transitoire, seul le plastique occupe l'arène.
    let three = |max_bytes| {
        let mut settings = settings(true);
        settings.max_bytes = max_bytes;
        let mut store = store_of(settings, 4);
        store.set_level(DeformLevel::Low);
        for car in 0..3 {
            queue_all(&mut store, car, &crash(u64::from(car), 80));
        }
        store.step(Clock::Simulation, TICK, None, &Serial);
        store
    };
    // Dix pages de plus que ces trois-là : la quatrième en réserve vingt, il faut qu'une seule cède.
    let mut store = three(three(64 << 20).memory().used_bytes() + (10 << 10));
    assert_eq!(store.stats().evicted, 0);
    for (car, distance) in [(0, 10.0), (1, 50.0), (2, 30.0)] {
        assert!(store.observe(handle(car), distance));
    }
    queue_all(&mut store, 3, &crash(3, 80));
    store.step(Clock::Simulation, TICK, None, &Serial);
    assert_eq!(store.stats().evicted, 1);
    let awake: Vec<_> = (0..4)
        .map(|car| store.info(handle(car), 2).is_some())
        .collect();
    assert_eq!(awake, [true, false, true, true]);
    // La place revenue, elle se montre : rien ne l'avait encore écrite.
    for car in [0, 2, 3] {
        assert!(store.forget(handle(car)));
    }
    let mut bytes = Vec::new();
    assert!(store.write_pages(usize::MAX, &mut bytes) > 0);
    assert!(!plastic_pages(&bytes).is_empty());
}
