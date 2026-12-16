//! ADR-207 D5, tranche 4 : l'échelle des distances (CAP-113, R-102).
//!
//! Preuves au natif : (a) à l'échelle 10, un corps en vol libre loin de tout parcourt en blocs le dixième de ce que sa
//! vitesse réelle lui ferait parcourir, à l'horizontale, avec sa vitesse inchangée ; (b) l'échelle 1 ne change rien au
//! bit près ; (c) près d'un collider, 1 bloc vaut 1 mètre, et le fondu entre `near` et `far` est monotone ; (d) un
//! ensemble attaché se juge et se recule comme un tout ; (e) les bornes sont refusées et nommées ; (f) l'échelle
//! s'applique aussi aux axes `all`, et au monde prédit, pas au client qui n'intègre rien.
//!
//! Chaque tick suit l'ordre de la frontière : observateurs, gestion d'activité, pas, récolte.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::attachments::{attachment_kind, Attach};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyKind, ContactMaterial, DistanceScale, DistanceScaleError, Handle, ScaleAxes,
    Shape, SimDriver, SimMode,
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

fn dix() -> DistanceScale {
    DistanceScale::new(10.0, ScaleAxes::Horizontal, 16.0, 64.0).expect("une échelle valide")
}

/// Un pilote sans gravité, l'échelle posée sur la dimension 0 si elle est donnée.
fn pilote(echelle: Option<DistanceScale>, mode: SimMode) -> SimDriver {
    let mut driver = SimDriver::new();
    driver.set_mode(mode);
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    if let Some(echelle) = echelle {
        driver.set_distance_scale(0, echelle);
    }
    driver
}

/// Une balle lancée à `vitesse`, en `position`.
fn lancer(driver: &mut SimDriver, handle: Handle, position: DVec3, vitesse: Vec3) {
    let corps = driver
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
    let world = driver.world_mut(0).expect("le monde");
    let masse = world.body_mass(corps).expect("masse");
    world.apply_impulse(corps, vitesse * masse, Vec3::ZERO, false);
}

/// Un tick, dans l'ordre de la frontière, l'observateur sur le corps `handle`.
fn tick(driver: &mut SimDriver, handle: Handle) {
    let (position, _, _) = etat(driver, handle);
    driver.begin_tick();
    driver.set_observers(0, &[position]);
    driver.sync_entity_proxies();
    let _ = driver.manage_activity();
    driver.advance_all(TICK);
    let _ = driver.collect_reports();
    let _ = driver.drain_events();
    let _ = driver.manage_clusters();
    let _ = driver.rebase_where_needed();
}

/// Position du monde, vitesse et échelle effective du premier corps de l'assembly `handle`.
fn etat(driver: &SimDriver, handle: Handle) -> (DVec3, Vec3, f32) {
    let reports = driver.collect_reports();
    let rang = reports
        .states
        .iter()
        .position(|s| s.handle == handle)
        .expect("l'assembly est au rapport");
    let etat = &reports.states[rang];
    (
        DVec3::from_array(etat.position),
        Vec3::from_array(etat.lin_vel),
        reports.environments[rang].distance_scale,
    )
}

/// Un sol d'une section, dont le dessus est à y = 1.
fn poser_sol(driver: &mut SimDriver) {
    assert!(driver.set_world_tile(
        0,
        [0, 0, 0],
        &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
        ContactMaterial::default()
    ));
}

#[test]
fn a_l_echelle_10_un_corps_libre_parcourt_un_dixieme_des_blocs_et_garde_sa_vitesse() {
    let mut driver = pilote(Some(dix()), SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 200.0, 0.5),
        Vec3::new(30.0, 5.0, -12.0),
    );
    // 10 s : 300 m en x, 50 m en y, 120 m en z, de vitesse réelle.
    for _ in 0..200 {
        tick(&mut driver, A);
    }
    let (position, vitesse, echelle) = etat(&driver, A);
    assert!(
        (position.x - (0.5 + 30.0)).abs() < 0.05,
        "x : le dixième de 300 blocs, {}",
        position.x
    );
    assert!(
        (position.z - (0.5 - 12.0)).abs() < 0.05,
        "z : le dixième de 120 blocs, {}",
        position.z
    );
    assert!(
        (position.y - (200.0 + 50.0)).abs() < 0.05,
        "y : la verticale n'est pas mise à l'échelle (axes horizontaux), {}",
        position.y
    );
    assert!(
        (vitesse - Vec3::new(30.0, 5.0, -12.0)).length() < 1e-3,
        "la vitesse reste réelle : {vitesse}"
    );
    assert!((echelle - 10.0).abs() < 1e-4, "s_eff vaut 10 : {echelle}");
}

#[test]
fn l_echelle_1_ne_change_rien_au_bit_pres() {
    let mut sans = pilote(None, SimMode::Server);
    let mut un = pilote(Some(DistanceScale::NONE), SimMode::Server);
    for driver in [&mut sans, &mut un] {
        lancer(
            driver,
            A,
            DVec3::new(0.5, 200.0, 0.5),
            Vec3::new(30.0, 5.0, -12.0),
        );
    }
    for pas in 0..100 {
        tick(&mut sans, A);
        tick(&mut un, A);
        let (a, va, ea) = etat(&sans, A);
        let (b, vb, eb) = etat(&un, A);
        assert_eq!(
            (
                a.to_array().map(f64::to_bits),
                va.to_array().map(f32::to_bits),
                ea.to_bits()
            ),
            (
                b.to_array().map(f64::to_bits),
                vb.to_array().map(f32::to_bits),
                eb.to_bits()
            ),
            "au pas {pas}"
        );
        assert_eq!(ea, 1.0, "sans échelle, s_eff vaut 1");
    }
}

#[test]
fn au_sol_un_bloc_vaut_un_metre_et_le_fondu_est_monotone() {
    // Une balle lancée à 10 m/s à des hauteurs croissantes au-dessus du sol : la distance au sol est celle de la
    // surface de la balle (centre moins 1, moins le rayon).
    let distances = [
        0.5, 8.0, 16.0, 20.0, 30.0, 40.0, 50.0, 63.0, 64.0, 80.0, 200.0,
    ];
    let mut precedente = 0.0_f32;
    for distance in distances {
        let mut driver = pilote(Some(dix()), SimMode::Server);
        poser_sol(&mut driver);
        let y = 1.0 + 0.5 + distance;
        lancer(
            &mut driver,
            A,
            DVec3::new(2.0, y, 8.0),
            Vec3::new(10.0, 0.0, 0.0),
        );
        tick(&mut driver, A);
        let (position, _, echelle) = etat(&driver, A);
        assert!(
            echelle >= precedente - 1e-6,
            "monotone : s_eff({distance}) = {echelle} après {precedente}"
        );
        precedente = echelle;
        if distance <= 16.0 {
            assert_eq!(echelle, 1.0, "à {distance} blocs, 1 bloc = 1 mètre");
            // Un tick à 10 m/s : un demi-bloc, pas un vingtième.
            assert!(
                (position.x - (2.0 + 0.5)).abs() < 1e-3,
                "à {distance} blocs, le déplacement est réel : {}",
                position.x
            );
        } else if distance >= 64.0 {
            assert!((echelle - 10.0).abs() < 1e-3, "au-delà de far : {echelle}");
        } else {
            assert!(
                echelle > 1.0 && echelle < 10.0,
                "dans la bande, à {distance} : {echelle}"
            );
        }
    }
}

#[test]
fn un_ensemble_attache_se_juge_et_se_recule_comme_un_tout() {
    // A est à 99 blocs du sol, B à 9 : attachés, ils ne forment qu'un ensemble, que le sol proche de B garde à 1.
    let mut driver = pilote(Some(dix()), SimMode::Server);
    poser_sol(&mut driver);
    lancer(
        &mut driver,
        A,
        DVec3::new(2.0, 101.5, 8.0),
        Vec3::new(5.0, 0.0, 0.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(2.0, 11.5, 8.0),
        Vec3::new(5.0, 0.0, 0.0),
    );
    let repere = |y: f32| [0.0, y, 0.0, 0.0, 0.0, 0.0, 1.0];
    assert!(driver.apply_attach(&Attach {
        id: 7,
        kind: attachment_kind::RIGID,
        _pad0: [0; 3],
        a: A,
        a_node: 0,
        b_node: 0,
        b: B,
        a_frame: repere(-45.0),
        _pad1: 0,
        b_frame: repere(45.0),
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
    for _ in 0..20 {
        tick(&mut driver, B);
    }
    let (a, _, ea) = etat(&driver, A);
    let (b, _, eb) = etat(&driver, B);
    assert_eq!(
        (ea, eb),
        (1.0, 1.0),
        "le sol proche de B garde tout l'ensemble à 1"
    );
    assert!(
        (a.x - 7.0).abs() < 0.05 && (b.x - 7.0).abs() < 0.05,
        "une seconde à 5 m/s : cinq blocs pour les deux, {a} {b}"
    );
    assert!(
        ((a - b).length() - 90.0).abs() < 0.05,
        "l'attache tient : {}",
        (a - b).length()
    );
}

#[test]
fn un_ensemble_attache_loin_de_tout_recule_tous_ses_membres_du_meme_vecteur() {
    // Deux assemblies attachées à 3 blocs, loin de tout, lancées à 30 m/s : toutes deux parcourent trois blocs en une
    // seconde, et l'attache n'est pas tendue par un recul qui ne toucherait que l'une.
    let mut driver = pilote(Some(dix()), SimMode::Server);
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
    for _ in 0..20 {
        tick(&mut driver, A);
    }
    let (a, _, ea) = etat(&driver, A);
    let (b, _, eb) = etat(&driver, B);
    assert!(
        (ea - 10.0).abs() < 1e-3 && (eb - 10.0).abs() < 1e-3,
        "{ea} {eb}"
    );
    assert!((a.x - 3.5).abs() < 0.05, "A : trois blocs, {}", a.x);
    assert!((b.x - 6.5).abs() < 0.05, "B : trois blocs, {}", b.x);
    assert!(((b - a).length() - 3.0).abs() < 0.02, "l'attache tient");
}

#[test]
fn les_bornes_sont_refusees_et_nommees() {
    let refus = |scale: f32, near: f32, far: f32| {
        DistanceScale::new(scale, ScaleAxes::Horizontal, near, far).expect_err("une borne refusée")
    };
    assert!(matches!(
        refus(0.5, 16.0, 64.0),
        DistanceScaleError::Scale(_)
    ));
    assert!(matches!(
        refus(10_001.0, 16.0, 64.0),
        DistanceScaleError::Scale(_)
    ));
    assert!(matches!(
        refus(f32::NAN, 16.0, 64.0),
        DistanceScaleError::Scale(_)
    ));
    assert!(matches!(
        refus(10.0, 64.0, 64.0),
        DistanceScaleError::Band { .. }
    ));
    assert!(matches!(
        refus(10.0, 80.0, 64.0),
        DistanceScaleError::Band { .. }
    ));
    assert!(matches!(
        refus(10.0, -1.0, 64.0),
        DistanceScaleError::Band { .. }
    ));
    assert!(refus(0.5, 16.0, 64.0).to_string().contains("scale"));
    assert!(refus(10.0, 80.0, 64.0).to_string().contains("near"));
    // Les bornes elles-mêmes sont permises.
    assert!(DistanceScale::new(1.0, ScaleAxes::All, 0.0, 1.0).is_ok());
    assert!(DistanceScale::new(10_000.0, ScaleAxes::All, 16.0, 64.0).is_ok());
}

#[test]
fn l_axe_all_met_aussi_la_verticale_a_l_echelle() {
    let tout = DistanceScale::new(10.0, ScaleAxes::All, 16.0, 64.0).expect("valide");
    let mut driver = pilote(Some(tout), SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 1000.0, 0.5),
        Vec3::new(0.0, 20.0, 0.0),
    );
    for _ in 0..100 {
        tick(&mut driver, A);
    }
    let (position, vitesse, _) = etat(&driver, A);
    assert!(
        (position.y - (1000.0 + 10.0)).abs() < 0.05,
        "5 s à 20 m/s : 100 m réels, 10 blocs : {}",
        position.y
    );
    assert!((vitesse.y - 20.0).abs() < 1e-3);
}

#[test]
fn le_monde_predit_applique_l_echelle_et_le_client_nu_non() {
    for (mode, attendu) in [
        (SimMode::Server, 3.5),
        (SimMode::ClientPredicted, 3.5),
        (SimMode::Client, 0.5),
    ] {
        let mut driver = pilote(Some(dix()), mode);
        lancer(
            &mut driver,
            A,
            DVec3::new(0.5, 200.0, 0.5),
            Vec3::new(30.0, 0.0, 0.0),
        );
        for _ in 0..20 {
            tick(&mut driver, A);
        }
        let (position, _, _) = etat(&driver, A);
        assert!(
            (position.x - attendu).abs() < 0.05,
            "{mode:?} : une seconde à 30 m/s, {}",
            position.x
        );
    }
}

#[test]
fn l_echelle_ne_fait_pas_traverser_le_sol() {
    // Une balle descend à 40 m/s sur le sol, à l'échelle 10 sur les trois axes : le fondu la ramène à 1 avant le contact
    // (rayon 0,5 : son centre ne descend pas sous 1,5).
    let tout = DistanceScale::new(10.0, ScaleAxes::All, 16.0, 64.0).expect("valide");
    let mut driver = pilote(Some(tout), SimMode::Server);
    poser_sol(&mut driver);
    lancer(
        &mut driver,
        A,
        DVec3::new(8.0, 150.0, 8.0),
        Vec3::new(0.0, -40.0, 0.0),
    );
    for pas in 0..800 {
        tick(&mut driver, A);
        let (position, _, _) = etat(&driver, A);
        assert!(
            position.y > 1.4,
            "au pas {pas}, la balle est dans le sol : {}",
            position.y
        );
    }
    let (position, _, echelle) = etat(&driver, A);
    assert!(position.y < 3.0, "elle a fini au sol : {}", position.y);
    assert_eq!(echelle, 1.0, "au sol, 1 bloc = 1 mètre");
}
