//! ADR-207, précision du 2026-12-17 (A181, CAP-117) : l'échelle des distances **par assembly**, en plus de celle de la
//! dimension.
//!
//! Une assembly peut porter son propre réglage (`SET_ASSEMBLY_DISTANCE_SCALE`, opcode 72) : mêmes bornes, mêmes axes et
//! même bande que celui d'une dimension. Il **remplace** celui de la dimension pour elle (une échelle de 1 l'en exempte,
//! une échelle plus forte s'applique même dans une dimension sans échelle) ; retiré, elle retrouve celui de sa
//! dimension. Un ensemble attaché se juge comme un tout : chaque membre donne l'échelle de son réglage à la distance du
//! plus proche voisin de l'ensemble, et l'ensemble prend **la plus petite** (un membre sans échelle le tient à 1). Le
//! réglage suit l'assembly d'une grappe à l'autre et part avec elle.
//!
//! Chaque tick suit l'ordre de la frontière : observateurs, gestion d'activité, pas, récolte, grappes, rebasage.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::attachments::{attachment_kind, Attach};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyKind, ContactMaterial, DistanceScale, Handle, ScaleAxes, Shape, SimDriver,
    SimMode,
};

const TICK: f32 = 1.0 / 20.0;
const A: Handle = Handle::new(1, 1);
const B: Handle = Handle::new(2, 1);

fn balle() -> BodyCollider {
    BodyCollider {
        shape: Shape::Ball { radius: 0.5 },
        density: 500.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// L'échelle `scale` sur les axes horizontaux, bande par défaut.
fn echelle(scale: f32) -> DistanceScale {
    DistanceScale::new(scale, ScaleAxes::Horizontal, 16.0, 64.0).expect("une échelle valide")
}

/// Un pilote sans gravité, l'échelle posée sur la dimension 0 si elle est donnée.
fn pilote(dimension: Option<DistanceScale>, mode: SimMode) -> SimDriver {
    let mut driver = SimDriver::new();
    driver.set_mode(mode);
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    if let Some(dimension) = dimension {
        driver.set_distance_scale(0, dimension);
    }
    driver
}

/// Une balle lancée à `vitesse`, en `position`.
fn lancer(driver: &mut SimDriver, handle: Handle, position: DVec3, vitesse: Vec3) {
    driver
        .create_assembly(
            0,
            handle,
            WorldTransform {
                position: position.to_array(),
                rotation: Quat::IDENTITY.to_array(),
            },
            BodyKind::Dynamic,
            &[balle()],
        )
        .expect("un corps valide");
    let world = driver.assembly_world_ref(handle).expect("le monde");
    let (_, corps) = driver.assembly_body(handle).expect("le corps");
    let masse = world.body_mass(corps).expect("masse");
    driver.apply_impulse(
        handle,
        ax_model::dm::commands::ROOT_BODY,
        vitesse * masse,
        Vec3::ZERO,
        false,
    );
}

/// Un tick, dans l'ordre de la frontière, un observateur sur chaque assembly donnée.
fn tick(driver: &mut SimDriver, assemblies: &[Handle]) {
    let observateurs: Vec<DVec3> = assemblies.iter().map(|h| etat(driver, *h).0).collect();
    driver.begin_tick();
    driver.set_observers(0, &observateurs);
    driver.sync_entity_proxies();
    let _ = driver.manage_activity();
    driver.advance_all(TICK);
    let _ = driver.collect_reports();
    let _ = driver.drain_events();
    driver.release_idle_dimensions();
    let _ = driver.manage_clusters();
    let _ = driver.rebase_where_needed();
}

/// Position du monde et échelle effective de l'assembly `handle`.
fn etat(driver: &SimDriver, handle: Handle) -> (DVec3, f32) {
    let reports = driver.collect_reports();
    let rang = reports
        .states
        .iter()
        .position(|s| s.handle == handle)
        .expect("l'assembly est au rapport");
    (
        DVec3::from_array(reports.states[rang].position),
        reports.environments[rang].distance_scale,
    )
}

/// Deux balles loin de tout, à 200 blocs l'une de l'autre en z (au-delà de `far`), qui filent à 30 m/s en x pendant
/// une seconde ; rend leurs positions et échelles.
fn deux_balles(
    dimension: Option<DistanceScale>,
    regler: impl FnOnce(&mut SimDriver),
) -> ((DVec3, f32), (DVec3, f32)) {
    let mut driver = pilote(dimension, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 500.0, 0.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(0.5, 500.0, 200.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    regler(&mut driver);
    for _ in 0..20 {
        tick(&mut driver, &[A, B]);
    }
    (etat(&driver, A), etat(&driver, B))
}

fn attacher(driver: &mut SimDriver) {
    let repere = |x: f32| [x, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0];
    assert!(driver.apply_attach(&Attach {
        id: 8,
        kind: attachment_kind::RIGID,
        _pad0: [0; 3],
        a: A,
        a_node: 0,
        b_node: 0,
        b: B,
        a_frame: repere(1.5),
        _pad1: 0,
        b_frame: repere(-1.5),
        _pad2: 0,
        world: [0.0; 3],
        max_force: f32::INFINITY,
        max_torque: f32::INFINITY,
        cone: 0.0,
        length: 0.0,
        min_length: 0.0,
        max_length: 0.0,
        speed: 0.0,
        _pad3: 0,
    }));
}

#[test]
fn une_assembly_a_l_echelle_dans_une_dimension_qui_n_en_a_pas() {
    // Sans échelle de dimension, A réglée à 10 parcourt trois blocs en une seconde à 30 m/s ; B, sans réglage, trente.
    let ((a, ea), (b, eb)) = deux_balles(None, |driver| {
        assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
    });
    assert!((ea - 10.0).abs() < 1e-3, "s_eff de A : {ea}");
    assert!((a.x - 3.5).abs() < 0.05, "A : trois blocs, {}", a.x);
    assert_eq!(eb, 1.0, "B n'a pas d'échelle");
    assert!((b.x - 30.5).abs() < 0.05, "B : trente blocs, {}", b.x);
}

#[test]
fn le_reglage_d_assembly_remplace_celui_de_la_dimension() {
    // Dimension à 10 : A exemptée (échelle 1) parcourt trente blocs ; à 100, trois dixièmes ; B suit la dimension.
    let ((a, ea), (b, eb)) = deux_balles(Some(echelle(10.0)), |driver| {
        assert!(driver.set_assembly_distance_scale(A, Some(DistanceScale::NONE)));
    });
    assert_eq!(ea, 1.0, "A exemptée");
    assert!((a.x - 30.5).abs() < 0.05, "A : trente blocs, {}", a.x);
    assert!((eb - 10.0).abs() < 1e-3, "B suit la dimension : {eb}");
    assert!((b.x - 3.5).abs() < 0.05, "B : trois blocs, {}", b.x);

    let ((a, ea), _) = deux_balles(Some(echelle(10.0)), |driver| {
        assert!(driver.set_assembly_distance_scale(A, Some(echelle(100.0))));
    });
    assert!((ea - 100.0).abs() < 1e-2, "A à 100 : {ea}");
    assert!(
        (a.x - 0.8).abs() < 0.05,
        "A : trois dixièmes de bloc, {}",
        a.x
    );
}

#[test]
fn le_retrait_rend_l_echelle_de_la_dimension() {
    let ((a, ea), _) = deux_balles(Some(echelle(10.0)), |driver| {
        assert!(driver.set_assembly_distance_scale(A, Some(echelle(100.0))));
        assert_eq!(driver.assembly_own_distance_scale(A), Some(echelle(100.0)));
        assert!(driver.set_assembly_distance_scale(A, None));
        assert_eq!(driver.assembly_own_distance_scale(A), None);
    });
    assert!(
        (ea - 10.0).abs() < 1e-3,
        "A suit de nouveau la dimension : {ea}"
    );
    assert!((a.x - 3.5).abs() < 0.05, "{}", a.x);
}

#[test]
fn les_axes_et_la_bande_de_l_assembly_sont_les_siens() {
    // A : axes `all` et bande (100, 150) ; B, à 120 blocs, est dans sa bande — le fondu est celui de la bande de A, pas
    // celui de la dimension (16, 64) qui le donnerait entier.
    let mut driver = pilote(Some(echelle(10.0)), SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 500.0, 0.5),
        Vec3::new(0.0, 20.0, 0.0),
    );
    lancer(&mut driver, B, DVec3::new(0.5, 500.0, 120.5), Vec3::ZERO);
    let propre = DistanceScale::new(10.0, ScaleAxes::All, 100.0, 150.0).expect("valide");
    assert!(driver.set_assembly_distance_scale(A, Some(propre)));
    tick(&mut driver, &[A, B]);
    let (_, ea) = etat(&driver, A);
    let attendu = propre.effective(119.0);
    assert!(
        ea > 1.0 && ea < 10.0 && (ea - attendu).abs() / attendu < 0.05,
        "fondu de la bande de A : {ea}, attendu près de {attendu}"
    );
    // Loin de tout, sur les trois axes : la verticale aussi se divise.
    let mut driver = pilote(None, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 500.0, 0.5),
        Vec3::new(0.0, 20.0, 0.0),
    );
    assert!(driver.set_assembly_distance_scale(A, Some(propre)));
    for _ in 0..20 {
        tick(&mut driver, &[A]);
    }
    let (a, _) = etat(&driver, A);
    assert!((a.y - 502.0).abs() < 0.05, "deux blocs sur vingt : {}", a.y);
}

#[test]
fn un_ensemble_aux_membres_differents_prend_la_plus_petite_echelle() {
    // A à 10, B à 20 : l'ensemble prend 10 ; A à 10, B sans réglage dans une dimension sans échelle : 1.
    for (b_regle, attendu) in [(Some(echelle(20.0)), 10.0_f32), (None, 1.0)] {
        let mut driver = pilote(None, SimMode::Server);
        lancer(
            &mut driver,
            A,
            DVec3::new(0.5, 500.0, 0.5),
            Vec3::new(30.0, 0.0, 0.0),
        );
        lancer(
            &mut driver,
            B,
            DVec3::new(3.5, 500.0, 0.5),
            Vec3::new(30.0, 0.0, 0.0),
        );
        attacher(&mut driver);
        assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
        if let Some(regle) = b_regle {
            assert!(driver.set_assembly_distance_scale(B, Some(regle)));
        }
        for _ in 0..20 {
            tick(&mut driver, &[A]);
        }
        let (a, ea) = etat(&driver, A);
        let (b, eb) = etat(&driver, B);
        assert!(
            (ea - attendu).abs() < 1e-3 && (eb - attendu).abs() < 1e-3,
            "B {b_regle:?} : {ea} {eb}, attendu {attendu}"
        );
        let blocs = 30.0 / f64::from(attendu);
        assert!((a.x - (0.5 + blocs)).abs() < 0.05, "A : {}", a.x);
        assert!(((b - a).length() - 3.0).abs() < 0.02, "l'attache tient");
    }
}

#[test]
fn le_reglage_suit_l_assembly_dans_une_autre_grappe() {
    // A, réglée à 10 dans une dimension sans échelle, est envoyée à 100 000 blocs : une autre grappe, même réglage.
    let mut driver = pilote(None, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 500.0, 0.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(0.5, 500.0, 0.5 + 40.0),
        Vec3::ZERO,
    );
    assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
    let avant = driver.assembly_cluster(A).expect("une grappe");
    driver.move_assembly(A, DVec3::new(100_000.5, 500.0, 0.5), Quat::IDENTITY, false);
    tick(&mut driver, &[A, B]);
    assert_ne!(
        driver.assembly_cluster(A),
        Some(avant),
        "A a changé de grappe"
    );
    assert_eq!(driver.assembly_own_distance_scale(A), Some(echelle(10.0)));
    let (depart, _) = etat(&driver, A);
    for _ in 0..20 {
        tick(&mut driver, &[A, B]);
    }
    let (a, ea) = etat(&driver, A);
    assert!((ea - 10.0).abs() < 1e-3, "{ea}");
    assert!(
        (a.x - depart.x - 3.0).abs() < 0.1,
        "trois blocs : {}",
        a.x - depart.x
    );
}

#[test]
fn le_reglage_part_avec_l_assembly() {
    let mut driver = pilote(None, SimMode::Server);
    lancer(&mut driver, A, DVec3::new(0.5, 500.0, 0.5), Vec3::ZERO);
    assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
    assert!(driver.apply_remove_assembly(A));
    assert!(
        !driver.set_assembly_distance_scale(A, Some(echelle(10.0))),
        "une assembly inconnue est refusée"
    );
    lancer(&mut driver, A, DVec3::new(0.5, 500.0, 0.5), Vec3::ZERO);
    assert_eq!(
        driver.assembly_own_distance_scale(A),
        None,
        "recréée sans réglage"
    );
}

#[test]
fn le_monde_predit_applique_le_reglage_et_le_client_nu_non() {
    for (mode, attendu) in [
        (SimMode::Server, 3.5),
        (SimMode::ClientPredicted, 3.5),
        (SimMode::Client, 0.5),
    ] {
        let mut driver = pilote(None, mode);
        lancer(
            &mut driver,
            A,
            DVec3::new(0.5, 200.0, 0.5),
            Vec3::new(30.0, 0.0, 0.0),
        );
        assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
        for _ in 0..20 {
            tick(&mut driver, &[A]);
        }
        let (position, _) = etat(&driver, A);
        assert!(
            (position.x - attendu).abs() < 0.05,
            "{mode:?} : une seconde à 30 m/s, {}",
            position.x
        );
    }
}

#[test]
fn la_bande_de_l_assembly_voit_les_autres_grappes() {
    // Dimension sans échelle ; A réglée à 20, bande (2 000, 4 000) ; B à 500 blocs, dans une autre grappe : A garde 1.
    let mut driver = pilote(None, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 200.0, 0.5),
        Vec3::new(0.0, 0.0, 10.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(500.5, 200.0, 0.5),
        Vec3::new(0.0, 0.0, 10.0),
    );
    let large = DistanceScale::new(20.0, ScaleAxes::Horizontal, 2_000.0, 4_000.0).expect("valide");
    assert!(driver.set_assembly_distance_scale(A, Some(large)));
    for _ in 0..10 {
        tick(&mut driver, &[A, B]);
    }
    assert_eq!(driver.cluster_keys(0).len(), 2, "deux grappes");
    assert_eq!(
        etat(&driver, A).1,
        1.0,
        "B, à moins de near, est vu d'une autre grappe"
    );
}

/// Un ensemble de `ticks` ticks, rend l'échelle effective rapportée de `handle` et sa position.
fn jouer(
    driver: &mut SimDriver,
    assemblies: &[Handle],
    handle: Handle,
    ticks: usize,
) -> (DVec3, f32) {
    for _ in 0..ticks {
        tick(driver, assemblies);
    }
    etat(driver, handle)
}

#[test]
fn le_retrait_de_la_derniere_echelle_propre_rend_1_dans_une_dimension_sans_echelle() {
    // T-1292 (A392) : dans une dimension sans échelle, la dernière assembly qui portait la sienne la retire. Le
    // monde ne juge plus rien (`scale_start` rend `None`) : le dernier jugement ne doit pas rester au rapport.
    let mut driver = pilote(None, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 500.0, 0.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
    let (avant, ea) = jouer(&mut driver, &[A], A, 20);
    assert!((ea - 10.0).abs() < 1e-3, "A est à 10 : {ea}");
    assert!(driver.set_assembly_distance_scale(A, None));
    assert_eq!(driver.assembly_own_distance_scale(A), None);
    let (apres, ea) = jouer(&mut driver, &[A], A, 20);
    assert_eq!(ea, 1.0, "le réglage est retiré : l'échelle rapportée est 1");
    assert!(
        (apres.x - avant.x - 30.0).abs() < 0.1,
        "un bloc par mètre : {}",
        apres.x - avant.x
    );
}

#[test]
fn le_retrait_d_une_echelle_propre_laisse_celle_des_autres_assemblies() {
    // T-1293 (A392) : A et B, à 200 blocs l'une de l'autre, portent chacune la leur ; A la retire. B garde son échelle et son jugement.
    let mut driver = pilote(None, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 500.0, 0.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(0.5, 500.0, 200.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
    assert!(driver.set_assembly_distance_scale(B, Some(echelle(10.0))));
    jouer(&mut driver, &[A, B], A, 20);
    assert!(driver.set_assembly_distance_scale(A, None));
    let (_, ea) = jouer(&mut driver, &[A, B], A, 1);
    let (_, eb) = etat(&driver, B);
    assert_eq!(ea, 1.0, "A n'a plus de réglage");
    assert!((eb - 10.0).abs() < 1e-3, "B garde le sien : {eb}");
}

#[test]
fn l_exemption_d_une_assembly_endormie_rend_1_dans_une_dimension_sans_echelle() {
    // T-1294 (A392) : une assembly au repos s'endort et garde son dernier jugement : l'exemption (échelle 1) et le retrait du réglage le
    // rendent faux, et rien ne la réveille. Ni la balle exemptée ni celle dont le réglage est retiré ne garde 10.
    for exemption in [true, false] {
        let mut driver = pilote(None, SimMode::Server);
        lancer(&mut driver, A, DVec3::new(0.5, 500.0, 0.5), Vec3::ZERO);
        lancer(&mut driver, B, DVec3::new(0.5, 500.0, 200.5), Vec3::ZERO);
        assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
        assert!(driver.set_assembly_distance_scale(B, Some(echelle(10.0))));
        let (_, ea) = jouer(&mut driver, &[A, B], A, 120);
        assert!((ea - 10.0).abs() < 1e-3, "A est à 10 : {ea}");
        let reglage = exemption.then_some(DistanceScale::NONE);
        assert!(driver.set_assembly_distance_scale(A, reglage));
        let (_, ea) = jouer(&mut driver, &[A, B], A, 5);
        assert_eq!(ea, 1.0, "exemption {exemption} : A est à 1");
        assert!((etat(&driver, B).1 - 10.0).abs() < 1e-3, "B garde le sien");
    }
}

#[test]
fn le_retrait_d_un_membre_d_un_ensemble_attache_rend_1_aux_deux() {
    // T-1295 (A392) : A et B attachées, chacune avec son réglage, dans une dimension sans échelle ; A retire le sien : l'ensemble entier
    // tombe à 1 (un membre sans échelle le tient), B comprise, même quand plus aucun réglage ne reste dans le monde.
    let mut driver = pilote(None, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 500.0, 0.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(3.5, 500.0, 0.5),
        Vec3::new(30.0, 0.0, 0.0),
    );
    attacher(&mut driver);
    assert!(driver.set_assembly_distance_scale(A, Some(echelle(10.0))));
    assert!(driver.set_assembly_distance_scale(B, Some(echelle(10.0))));
    let (_, ea) = jouer(&mut driver, &[A], A, 20);
    assert!((ea - 10.0).abs() < 1e-3, "A : {ea}");
    assert!(driver.set_assembly_distance_scale(A, None));
    assert!(driver.set_assembly_distance_scale(B, None));
    jouer(&mut driver, &[A], A, 2);
    assert_eq!(etat(&driver, A).1, 1.0, "A");
    assert_eq!(etat(&driver, B).1, 1.0, "B");
}
