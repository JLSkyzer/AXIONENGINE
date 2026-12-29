//! La sauvegarde du champ : T-1460 à T-1468 (ADR-241 : instantané version 2, relecture par nom, plafond des champs éveillés).

mod support;

use ax_deform::tear::{is_torn, torn_count};
use ax_deform::{
    Clock, DeformDefinition, DeformMaterial, DeformStore, RegionDef, Serial, SnapshotError,
};
use ax_det::Step3;
use ax_model::dm::deform::field_flags;
use ax_model::dm::integrity::region_flags;
use std::sync::Arc;
use support::*;

const TICK: f32 = 0.05;

/// Ce que Java fait d'un instantané qu'il garde dans la sauvegarde : la portée devient « relu par nom ».
fn saved(store: &DeformStore, car: u32) -> Vec<u8> {
    let mut bytes = Vec::new();
    assert!(store.write_snapshot(handle(car), None, &mut bytes));
    bytes[1] = 2;
    bytes
}

fn fields(store: &DeformStore, car: u32) -> Vec<Vec<Step3>> {
    (0..3)
        .map(|r| store.plastic(handle(car), r).expect("région"))
        .collect()
}

fn crashed(seed: u64, count: u32) -> DeformStore {
    let mut store = store_of(settings(false), 1);
    queue_all(&mut store, 0, &crash(seed, count));
    while store.step(Clock::Simulation, TICK, None, &Serial).impacts > 0 {}
    store
}

fn store_with(definition: Arc<DeformDefinition>) -> DeformStore {
    let mut store = DeformStore::new(settings(false));
    store.declare(handle(0), definition, Clock::Simulation);
    store
}

/// T-1460 (T-828) — une sauvegarde relue par nom rend le champ au bit près, avec sa dernière séquence, et le dit exact.
#[test]
fn t1460_le_champ_sauvegarde_revient_au_bit_pres_et_la_relecture_se_dit_exacte() {
    let store = crashed(21, 80);
    let before = fields(&store, 0);
    assert!(
        before.iter().flatten().any(|q| *q != [0; 3]),
        "les chocs marquent"
    );
    let mut fresh = store_of(settings(false), 1);
    let report = fresh
        .restore_snapshot(handle(0), &saved(&store, 0))
        .expect("sauvegarde saine");
    assert!(report.exact(), "{report:?}");
    assert_eq!(report.restored, 3);
    assert_eq!(fields(&fresh, 0), before);
    assert_eq!(fresh.digest(handle(0)), store.digest(handle(0)));
    // Une relecture est idempotente : rejouer la sauvegarde ne change rien.
    fresh
        .restore_snapshot(handle(0), &saved(&store, 0))
        .expect("encore");
    assert_eq!(fields(&fresh, 0), before);
}

/// T-1461 — une région que la definition n'a plus se laisse de côté et se nomme ; une région renommée aussi ; les autres
/// se relisent. Rien ne se perd en silence (R-1701).
#[test]
fn t1461_une_region_retiree_ou_renommee_se_laisse_de_cote_et_se_dit() {
    let store = crashed(22, 80);
    let before = fields(&store, 0);
    let source = car();
    let [hood, wing, body] = names();
    // La definition suivante : le capot tel quel, l'aile retirée, la caisse renommée.
    let mut renamed = desc([16, 16, 16], [0.0, 0.7, -0.6], [0.9, 0.7, 1.4]);
    renamed.part = 2;
    renamed.name_hash = 0xfeed;
    let kept = source.regions()[0].clone();
    let caisse = RegionDef::new(&renamed, &STEEL, &welded([16, 16, 16])).expect("région saine");
    let next = Arc::new(DeformDefinition::new(vec![kept, caisse]).expect("definition"));
    let mut later = store_with(next);
    let report = later
        .restore_snapshot(handle(0), &saved(&store, 0))
        .expect("sauvegarde saine");
    assert_eq!(report.restored, 1);
    assert_eq!(report.resampled, 0);
    let mut unknown = report.unknown.clone();
    unknown.sort_unstable();
    let mut expected = vec![wing, body];
    expected.sort_unstable();
    assert_eq!(unknown, expected);
    assert!(report.rejected.is_empty());
    assert!(!report.exact());
    // Le capot est au bit près ; la caisse renommée repart de zéro, elle n'hérite pas du champ de l'ancienne.
    assert_eq!(later.plastic(handle(0), 0).expect("capot"), before[0]);
    assert!(later
        .plastic(handle(0), 1)
        .expect("caisse")
        .iter()
        .all(|q| *q == [0; 3]));
    let _ = hood;
}

fn block_named(res: [u8; 3], max_disp: f32) -> Arc<DeformDefinition> {
    let mut desc = desc(res, [0.0; 3], [0.5; 3]);
    desc.max_disp = max_disp;
    desc.name_hash = 0xb10c;
    let anchors = vec![0; (desc.node_count as usize).div_ceil(8)];
    let region = RegionDef::new(&desc, &STEEL, &anchors).expect("région saine");
    Arc::new(DeformDefinition::new(vec![region]).expect("definition"))
}

fn dented(definition: Arc<DeformDefinition>) -> DeformStore {
    let mut store = store_with(definition);
    for seq in 1..=3 {
        assert!(store.queue(handle(0), hit(seq, 3.0e5, 1.0e9).round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    store
}

fn meters(store: &DeformStore, definition: &DeformDefinition) -> Vec<[f32; 3]> {
    let step = definition.regions()[0].law().step();
    store
        .plastic(handle(0), 0)
        .expect("région")
        .iter()
        .map(|q| q.map(|c| f32::from(c) * step))
        .collect()
}

/// T-1462 — une résolution qui change se ré-échantillonne une fois, se dit, et le champ rendu est possible : à chaque nœud
/// que les deux grilles partagent, il est celui de la sauvegarde à un pas près.
#[test]
fn t1462_une_resolution_changee_se_reechantillonne_une_fois_et_se_dit() {
    let (low, high) = (block_named([5; 3], 0.2), block_named([9; 3], 0.2));
    let source = dented(Arc::clone(&low));
    let old = meters(&source, &low);
    assert!(
        old.iter().any(|v| v.iter().any(|c| c.abs() > 1.0e-4)),
        "le choc marque"
    );
    let mut later = store_with(Arc::clone(&high));
    let report = later
        .restore_snapshot(handle(0), &saved(&source, 0))
        .expect("sauvegarde saine");
    assert_eq!((report.restored, report.resampled), (0, 1));
    assert!(report.unknown.is_empty() && report.rejected.is_empty());
    let new = meters(&later, &high);
    let tolerance = low.regions()[0]
        .law()
        .step()
        .max(high.regions()[0].law().step());
    for z in 0..5 {
        for y in 0..5 {
            for x in 0..5 {
                let (a, b) = (
                    old[x + 5 * (y + 5 * z)],
                    new[2 * x + 9 * (2 * y + 9 * 2 * z)],
                );
                for c in 0..3 {
                    assert!(
                        (a[c] - b[c]).abs() <= tolerance,
                        "{x} {y} {z} {c} : {a:?} {b:?}"
                    );
                }
            }
        }
    }
    // Le résultat ne dépend de rien d'autre que de la sauvegarde : une seconde relecture rend le même champ.
    let mut twice = store_with(high);
    twice
        .restore_snapshot(handle(0), &saved(&source, 0))
        .expect("encore");
    assert_eq!(
        twice.plastic(handle(0), 0).expect("région"),
        later.plastic(handle(0), 0).expect("région")
    );
}

/// T-1463 — un pas de quantification qui change (matériau, déplacement maximal) se ré-échantillonne aussi : le champ en
/// mètres est conservé à un pas près.
#[test]
fn t1463_un_pas_change_se_reechantillonne_en_conservant_les_metres() {
    let (coarse, fine) = (block_named([9; 3], 0.2), block_named([9; 3], 0.1));
    let source = dented(Arc::clone(&coarse));
    let old = meters(&source, &coarse);
    let mut later = store_with(Arc::clone(&fine));
    let report = later
        .restore_snapshot(handle(0), &saved(&source, 0))
        .expect("sauvegarde saine");
    assert_eq!(report.resampled, 1, "{report:?}");
    let new = meters(&later, &fine);
    let tolerance = coarse.regions()[0].law().step();
    for (a, b) in old.iter().zip(&new) {
        for c in 0..3 {
            assert!((a[c] - b[c]).abs() <= tolerance, "{a:?} {b:?}");
        }
    }
}

/// Une région d'une sauvegarde faite à la main : son nom, sa résolution, son pas, ses drapeaux, ses nœuds, son masque.
struct Written {
    name: u64,
    res: [u8; 3],
    step: f32,
    flags: u8,
    nodes: Vec<i8>,
    mask: Vec<u8>,
}

/// Une sauvegarde de portée 2 faite à la main, sans masque ni drapeau.
fn by_hand(regions: &[(u64, [u8; 3], f32, Vec<i8>)]) -> Vec<u8> {
    let written: Vec<Written> = regions
        .iter()
        .map(|(name, res, step, nodes)| Written {
            name: *name,
            res: *res,
            step: *step,
            flags: 0,
            nodes: nodes.clone(),
            mask: Vec::new(),
        })
        .collect();
    by_hand_full(&written)
}

/// Une sauvegarde de portée 2 faite à la main : les régions données, chacune avec son nom, ses drapeaux, et sa trame, qui
/// porte le masque derrière les nœuds.
fn by_hand_full(regions: &[Written]) -> Vec<u8> {
    let mut bytes = vec![2, 2];
    bytes.extend((regions.len() as u16).to_le_bytes());
    for (rank, written) in regions.iter().enumerate() {
        let Written {
            name,
            res,
            step,
            flags,
            nodes,
            mask,
        } = written;
        let mut raw: Vec<u8> = nodes.iter().map(|c| *c as u8).collect();
        raw.extend_from_slice(mask);
        let frame = ax_asset::compression::compress(&raw, 3).expect("zstd");
        bytes.extend((rank as u16).to_le_bytes());
        bytes.extend(res);
        bytes.extend(step.to_le_bytes());
        bytes.push(*flags);
        bytes.extend(0u32.to_le_bytes());
        bytes.extend((frame.len() as u32).to_le_bytes());
        bytes.extend(name.to_le_bytes());
        bytes.extend(frame);
    }
    bytes
}

/// Un bloc qui peut se déchirer, de la résolution donnée.
fn block_tearing(res: [u8; 3]) -> Arc<DeformDefinition> {
    let mut desc = desc(res, [0.0; 3], [0.5; 3]);
    desc.name_hash = 0xb10c;
    desc.flags = region_flags::ALLOW_TEAR;
    let anchors = vec![0; (desc.node_count as usize).div_ceil(8)];
    let region = RegionDef::new(&desc, &STEEL, &anchors).expect("région saine");
    Arc::new(DeformDefinition::new(vec![region]).expect("definition"))
}

/// T-1464 — un masque, un pas ou un drapeau que le noyau n'écrit jamais fait rejeter la région et la nomme ; le même champ
/// avec un masque possible se relit tel quel.
#[test]
fn t1464_un_masque_un_pas_ou_un_drapeau_impossibles_sont_rejetes() {
    let definition = block_tearing([4; 3]);
    let step = definition.regions()[0].law().step();
    let torn = field_flags::TORN as u8;
    // 3 x 3 x 3 cellules : 27 bits dans 4 octets, cinq de trop.
    let mask_len = ax_deform::tear::mask_bytes([4; 3]);
    let written = |step: f32, flags: u8, mask: Vec<u8>| Written {
        name: 0xb10c,
        res: [4; 3],
        step,
        flags,
        nodes: vec![0; 64 * 3],
        mask,
    };
    let cases = [
        (
            "masque vide sous TORN",
            written(step, torn, vec![0; mask_len]),
        ),
        (
            "bits hors de la grille",
            written(step, torn, vec![0xff; mask_len]),
        ),
        ("drapeau inconnu", written(step, 0x80, Vec::new())),
        ("pas infini", written(f32::INFINITY, 0, Vec::new())),
        ("pas nul", written(0.0, 0, Vec::new())),
    ];
    for (label, case) in cases {
        let mut store = store_with(Arc::clone(&definition));
        let report = store
            .restore_snapshot(handle(0), &by_hand_full(&[case]))
            .expect("enveloppe saine");
        assert_eq!(report.rejected, vec![0xb10c], "{label}");
        assert_eq!(report.restored + report.resampled, 0, "{label}");
    }
    let mut mask = vec![0; mask_len];
    mask[0] = 0b101;
    let mut store = store_with(Arc::clone(&definition));
    let report = store
        .restore_snapshot(
            handle(0),
            &by_hand_full(&[written(step, torn, mask.clone())]),
        )
        .expect("sauvegarde saine");
    assert!(report.exact(), "{report:?}");
    assert_eq!(store.torn(handle(0), 0), mask);
}

/// T-1464 — un champ que le noyau n'écrit jamais est rejeté et nommé ; les autres régions se relisent ; une enveloppe
/// illisible fait refuser la sauvegarde sans rien changer.
#[test]
fn t1464_un_champ_impossible_est_rejete_et_compte_sans_gener_les_autres() {
    let definition = block_named([9; 3], 0.2);
    let region = &definition.regions()[0];
    let step = region.law().step();
    let count = 9 * 9 * 9;
    let mut far = vec![0i8; count * 3];
    far[3] = -128;
    let mut good = vec![0i8; count * 3];
    good[3 * 400] = 5;
    let mut later = store_with(Arc::clone(&definition));
    // Une région rejetée, une région inconnue : ni l'une ni l'autre ne fait refuser le reste.
    let blob = by_hand(&[
        (0xb10c, [9; 3], step, far.clone()),
        (0xdead, [9; 3], step, good.clone()),
    ]);
    let report = later
        .restore_snapshot(handle(0), &blob)
        .expect("enveloppe saine");
    assert_eq!(report.rejected, vec![0xb10c]);
    assert_eq!(report.unknown, vec![0xdead]);
    assert_eq!(report.restored, 0);
    assert!(later
        .plastic(handle(0), 0)
        .expect("région")
        .iter()
        .all(|q| *q == [0; 3]));
    // La même région saine se relit.
    let blob = by_hand(&[(0xb10c, [9; 3], step, good)]);
    let report = later.restore_snapshot(handle(0), &blob).expect("saine");
    assert!(report.exact());
    assert_eq!(later.plastic(handle(0), 0).expect("région")[400], [5, 0, 0]);
    // Une enveloppe tronquée ou prolongée : refusée, le champ n'a pas changé.
    let held = later.plastic(handle(0), 0).expect("région");
    for end in 0..blob.len() {
        assert!(
            later.restore_snapshot(handle(0), &blob[..end]).is_err(),
            "coupé à {end}"
        );
    }
    let long = [&blob[..], &[0]].concat();
    assert_eq!(
        later.restore_snapshot(handle(0), &long),
        Err(SnapshotError::Length)
    );
    assert_eq!(later.plastic(handle(0), 0).expect("région"), held);
    // Un instantané du réseau ne se relit pas par nom, et l'inverse.
    let mut network = blob.clone();
    network[1] = 0;
    assert_eq!(
        later.restore_snapshot(handle(0), &network),
        Err(SnapshotError::Version)
    );
    assert_eq!(
        later.apply_snapshot(handle(0), &blob),
        Err(SnapshotError::Version)
    );
}

/// T-1465 — le réseau reste strict : un nom qui n'est pas celui de la région fait refuser l'instantané en entier (R-1691).
#[test]
fn t1465_le_reseau_refuse_un_nom_qui_n_est_pas_celui_de_la_region() {
    let store = crashed(23, 40);
    let mut blob = Vec::new();
    assert!(store.write_snapshot(handle(0), None, &mut blob));
    let mut other = store_of(settings(false), 1);
    other
        .apply_snapshot(handle(0), &blob)
        .expect("même definition");
    assert_eq!(fields(&other, 0), fields(&store, 0));
    // L'empreinte de nom de la première région, après son en-tête de 18 octets.
    blob[22] ^= 1;
    assert_eq!(
        other.apply_snapshot(handle(0), &blob),
        Err(SnapshotError::Shape)
    );
}

/// Un bloc de 9³ nœuds qui se déchire, comme l'essai de la déchirure.
fn tearing(name: u64) -> Arc<DeformDefinition> {
    let mut desc = desc([9; 3], [0.0; 3], [1.0; 3]);
    desc.name_hash = name;
    desc.flags = region_flags::ALLOW_TEAR;
    let material = DeformMaterial {
        fracture_strength: 536_870_912.0,
        ..STEEL
    };
    let region = RegionDef::new(&desc, &material, &vec![0; 729usize.div_ceil(8)]).expect("région");
    Arc::new(DeformDefinition::new(vec![region]).expect("definition"))
}

/// T-1466 — le masque des cellules déchirées traverse la sauvegarde, éveillé ou endormi, et le réseau le porte aussi.
#[test]
fn t1466_les_cellules_dechirees_traversent_la_sauvegarde() {
    let definition = tearing(0x7ea2);
    let mut store = store_with(Arc::clone(&definition));
    let wide = Hit {
        area: 1.0,
        ..hit(1, 3.0e5, 1.0e10)
    };
    assert!(store.queue(handle(0), wide.round()));
    store.step(Clock::Simulation, TICK, None, &Serial);
    let mask = store.torn(handle(0), 0);
    assert!(torn_count(&mask) > 8, "le choc déchire");
    let awake = saved(&store, 0);
    let torn_awake = store.info(handle(0), 0).expect("champ").torn;
    assert!(store.rest(handle(0)), "le champ dort");
    assert_eq!(store.awake(), 0);
    // Endormie, elle écrit le même instantané, masque compris.
    assert_eq!(saved(&store, 0), awake);
    let mut later = store_with(Arc::clone(&definition));
    let report = later.restore_snapshot(handle(0), &awake).expect("saine");
    assert!(report.exact());
    assert_eq!(later.torn(handle(0), 0), mask);
    assert!((0..512).any(|c| is_torn(&later.torn(handle(0), 0), c)));
    assert_eq!(later.info(handle(0), 0).expect("champ").torn, torn_awake);
    // Le réseau : le même instantané en portée 0 donne le même masque.
    let mut blob = Vec::new();
    assert!(store.write_snapshot(handle(0), None, &mut blob));
    let mut client = store_with(definition);
    client.apply_snapshot(handle(0), &blob).expect("réseau");
    assert_eq!(client.torn(handle(0), 0), mask);
}

/// T-1467 — seuls les champs éveillés comptent pour `max_deformed` : une épave qui dort laisse sa place, se réveille
/// au premier choc, et le compte total ne change pas.
#[test]
fn t1467_seules_les_assemblies_eveillees_comptent_pour_le_plafond() {
    let mut limit = settings(false);
    limit.max_deformed = 4;
    let mut store = store_of(limit, 8);
    let strike = |store: &mut DeformStore, car: u32, _seq: u32| {
        queue_all(store, car, &crash(31, 12));
        while store.step(Clock::Simulation, TICK, None, &Serial).impacts > 0 {}
    };
    for car in 0..4 {
        strike(&mut store, car, 1);
    }
    assert_eq!((store.deformed(), store.awake()), (4, 4));
    // Un cinquième champ est refusé tant que les quatre veillent.
    strike(&mut store, 4, 2);
    let refused = store.stats().refused_count;
    assert!(refused > 0, "le cinquième champ est refusé");
    assert_eq!(store.deformed(), 4);
    // Deux épaves dorment : elles ne comptent plus, deux assemblies intactes prennent leur place.
    assert!(store.rest(handle(0)) && store.rest(handle(1)));
    assert_eq!((store.deformed(), store.awake()), (4, 2));
    strike(&mut store, 4, 3);
    strike(&mut store, 5, 4);
    assert_eq!((store.deformed(), store.awake()), (6, 4));
    assert_eq!(store.stats().refused_count, refused);
    // Une épave touchée se réveille : elle était déjà déformée, elle n'est pas refusée, et son champ est celui d'avant.
    let held = fields(&store, 0);
    queue_all(&mut store, 0, &crash(99, 40)[12..]);
    while store.step(Clock::Simulation, TICK, None, &Serial).impacts > 0 {}
    assert_eq!(store.stats().refused_count, refused);
    assert_ne!(fields(&store, 0), held);
    assert_eq!(store.awake(), 5);
    // Oubliée endormie, elle ne fausse pas le compte.
    assert!(store.forget(handle(1)));
    assert_eq!((store.deformed(), store.awake()), (5, 5));
}

/// T-1467 — un parc d'épaves immobiles ne ferme pas la porte : une assembly au repos physique (`set_quiet`) ne compte pas
/// pour `max_deformed`, et son champ reste en place, tel quel, sans compression ni réveil.
#[test]
fn t1467_les_assemblies_au_repos_ne_comptent_pas_pour_le_plafond() {
    let mut limit = settings(false);
    limit.max_deformed = 3;
    let mut store = store_of(limit, 6);
    let strike = |store: &mut DeformStore, car: u32| {
        queue_all(store, car, &crash(31, 12));
        while store.step(Clock::Simulation, TICK, None, &Serial).impacts > 0 {}
    };
    for car in 0..3 {
        strike(&mut store, car);
    }
    assert_eq!(store.field_handles(), vec![handle(0), handle(1), handle(2)]);
    strike(&mut store, 3);
    let refused = store.stats().refused_count;
    assert!(refused > 0, "le plafond tient tant que tout roule");
    // Deux assemblies s'immobilisent : elles laissent leur place, leur champ n'a pas bougé.
    let held = (fields(&store, 0), fields(&store, 1));
    store.set_quiet(&[handle(0), handle(1)]);
    assert_eq!((store.deformed(), store.awake()), (3, 1));
    assert_eq!((fields(&store, 0), fields(&store, 1)), held);
    assert!(store.memory().used_bytes() > 0);
    strike(&mut store, 3);
    strike(&mut store, 4);
    assert_eq!((store.deformed(), store.awake()), (5, 3));
    assert_eq!(store.stats().refused_count, refused);
    // Elles repartent : le compte les reprend, la liste d'avant est remplacée, pas complétée.
    store.set_quiet(&[]);
    assert_eq!(store.awake(), 5);
    // Une assembly inconnue ou intacte dans la liste ne fausse rien.
    store.set_quiet(&[handle(5), handle(9)]);
    assert_eq!(store.awake(), 5);
}

/// T-1467 — endormir un champ ne vaut que pour un champ éveillé : rien à endormir sur une assembly intacte, inconnue ou déjà
/// endormie, et un champ endormi ne compte plus pour `max_deformed`.
#[test]
fn t1467_endormir_un_champ_ne_vaut_que_pour_un_champ_eveille() {
    let mut intact = store_with(block_named([5; 3], 0.2));
    assert!(!intact.rest(handle(0)), "intacte : rien à endormir");
    assert!(!intact.rest(handle(7)), "inconnue");
    let mut store = dented(block_named([5; 3], 0.2));
    assert_eq!(store.awake(), 1);
    let held = store.plastic(handle(0), 0).expect("région");
    assert!(store.rest(handle(0)));
    assert_eq!(store.awake(), 0, "un champ endormi ne compte plus");
    assert!(!store.rest(handle(0)), "déjà endormie");
    assert_eq!(store.awake(), 0);
    // Le réveil le rend au bit près.
    assert_eq!(store.plastic(handle(0), 0).expect("région"), held);
}

/// T-1468 (mesure) — ce que pèse l'écriture d'une région à 16 nœuds par axe, la plus grosse que le champ admette : un choc
/// unique, puis quatre cents chocs qui la remplissent. Le pire cas d'une assembly, trente-deux régions de cette taille sans
/// aucune compression, tient sous le plafond par défaut de `persistence.max_bytes_per_assembly`.
#[test]
fn t1468_la_taille_ecrite_d_une_region_pleine_tient_sous_le_plafond() {
    const CAP: usize = 524_288;
    const REGIONS: usize = 32;
    const RAW: usize = 16 * 16 * 16 * 3;
    const HEADER: usize = 4 + 26;
    let definition = block_named([16; 3], 0.2);
    let mut store = store_with(Arc::clone(&definition));
    let size_of = |store: &DeformStore| saved(store, 0).len();
    assert_eq!(
        size_of(&store),
        4,
        "intacte : l'en-tête seul, aucune région"
    );
    let one = {
        assert!(store.queue(handle(0), hit(1, 3.0e5, 1.0e9).round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
        size_of(&store)
    };
    let mut seed = 0x9E37_79B9_7F4A_7C15_u64;
    let mut next = || {
        seed = seed
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        (seed >> 33) as u32
    };
    for seq in 2..=401 {
        let mut shot = hit(seq, 2.0e5 + (next() % 1_000_000) as f32, 1.0e9);
        shot.point = [0, 1, 2].map(|_| (next() % 1000) as f32 / 1000.0 - 0.5);
        shot.normal = [(); 2].map(|()| ((next() % 65_535) as i32 - 32_767) as i16);
        assert!(store.queue(handle(0), shot.round()));
        store.step(Clock::Simulation, TICK, None, &Serial);
    }
    let full = size_of(&store);
    eprintln!("B-24 : région 16³ intacte 4 o, après 1 choc {one} o, après 401 chocs {full} o ({RAW} o bruts)");
    assert!(
        full <= HEADER + RAW + RAW / 64 + 64,
        "une trame zstd ne dépasse pas le brut de plus de ses en-têtes : {full}"
    );
    assert!(
        REGIONS * full <= CAP,
        "{REGIONS} régions pleines : {} o pour {CAP}",
        REGIONS * full
    );
}

/// T-1468 — vider la file avant d'écrire : un choc en attente est dans le champ sauvé, au bit près de celui qu'un pas aurait
/// rendu.
#[test]
fn t1468_la_file_se_vide_avant_d_ecrire() {
    let impacts = crash(24, 30);
    let mut reference = store_of(settings(false), 1);
    queue_all(&mut reference, 0, &impacts);
    while reference
        .step(Clock::Simulation, TICK, None, &Serial)
        .impacts
        > 0
    {}
    let mut waiting = store_of(settings(false), 1);
    queue_all(&mut waiting, 0, &impacts);
    // Avant le vidage, le champ écrit ne porte rien : tout attend dans la file.
    assert!(fields(&waiting, 0).iter().flatten().all(|q| *q == [0; 3]));
    assert!(waiting.flush(handle(0)));
    assert_eq!(fields(&waiting, 0), fields(&reference, 0));
    assert_eq!(saved(&waiting, 0), saved(&reference, 0));
    assert!(!waiting.flush(handle(9)));
}
