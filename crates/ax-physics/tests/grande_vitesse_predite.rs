//! CAP-107, ADR-211 D6, D7 (T-1224) : au-delà des 300 m/s de R-180, un second monde — celui que prédit le client — suit le
//! premier, l'engin et ce qu'il tire, depuis l'état complet que le serveur exporte (ADR-168 D1). Sans la borne relevée de la
//! remorque, il s'en écarte : c'est ce que `SpeedLimitSync` évite.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::attachments::{attachment_kind, Attach};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{BodyCollider, BodyKind, ContactMaterial, Handle, Shape, SimDriver, SimMode};

const TICK: f32 = 1.0 / 20.0;
const ENGIN: Handle = Handle {
    index: 1,
    generation: 1,
};
const REMORQUE: Handle = Handle {
    index: 2,
    generation: 1,
};
const REPERE: [f32; 7] = [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0];

/// Un engin et sa remorque trois blocs derrière, attachés rigidement ; `bornes` relève leur vitesse maximale.
fn monde(bornes: &[(Handle, f32)]) -> SimDriver {
    let mut driver = SimDriver::new();
    driver.set_mode(SimMode::Server);
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    for (handle, x) in [(ENGIN, 3.0), (REMORQUE, 0.0)] {
        driver
            .create_assembly(
                0,
                handle,
                WorldTransform {
                    position: [x, 100.0, 0.0],
                    rotation: Quat::IDENTITY.to_array(),
                },
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Cuboid {
                        half_extents: [1.0, 0.5, 0.5],
                    },
                    density: 500.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("un corps valide");
    }
    for &(handle, borne) in bornes {
        assert!(driver.set_speed_limit(handle, borne));
    }
    let mut b_frame = REPERE;
    b_frame[0] = 3.0;
    assert!(driver.apply_attach(&Attach {
        id: 1,
        kind: attachment_kind::RIGID,
        _pad0: [0; 3],
        a: ENGIN,
        a_node: 0,
        b_node: 0,
        b: REMORQUE,
        a_frame: REPERE,
        _pad1: 0,
        b_frame,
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
    driver
}

fn avancer(driver: &mut SimDriver, ticks: u32) {
    for _ in 0..ticks {
        // Le conducteur est à bord : l'observateur suit l'engin.
        let ici = DVec3::from_array(etat(driver, ENGIN).0);
        driver.begin_tick();
        driver.set_observers(0, &[ici]);
        let _ = driver.manage_activity();
        driver.advance_all(TICK);
        let _ = driver.collect_reports();
        let _ = driver.drain_events();
        let _ = driver.manage_clusters();
        let _ = driver.rebase_where_needed();
    }
}

fn etat(driver: &SimDriver, handle: Handle) -> ([f64; 3], f32) {
    let state = driver
        .collect_states()
        .into_iter()
        .find(|state| state.handle == handle)
        .expect("le corps est rapporté");
    (state.position, Vec3::from_array(state.lin_vel).length())
}

/// Lance le serveur à 1 000 m/s, rend son état au monde prédit, fait dix ticks des deux côtés, et rend le plus grand écart
/// de position entre les deux mondes, et la vitesse de la remorque au serveur.
fn ecart(bornes_du_client: &[(Handle, f32)]) -> (f64, f32) {
    let mut serveur = monde(&[(ENGIN, 1200.0), (REMORQUE, 1200.0)]);
    let mut client = monde(bornes_du_client);
    for handle in [ENGIN, REMORQUE] {
        assert!(serveur.set_assembly_velocity(handle, Some(Vec3::X * 1000.0), None));
    }
    avancer(&mut serveur, 10);
    for handle in [ENGIN, REMORQUE] {
        let bytes = serveur.export_assembly_state(handle).expect("un état");
        client
            .import_assembly_state(handle, &bytes)
            .expect("le monde prédit reprend l'état");
    }
    avancer(&mut serveur, 10);
    avancer(&mut client, 10);
    let pire = [ENGIN, REMORQUE]
        .into_iter()
        .map(|handle| {
            DVec3::from_array(etat(&serveur, handle).0)
                .distance(DVec3::from_array(etat(&client, handle).0))
        })
        .fold(0.0, f64::max);
    (pire, etat(&serveur, REMORQUE).1)
}

#[test]
fn cap107_le_monde_predit_suit_a_mille_metres_par_seconde_remorque_comprise() {
    let (pire, vitesse) = ecart(&[(ENGIN, 1200.0), (REMORQUE, 1200.0)]);
    assert!(vitesse > 990.0, "la remorque suit : {vitesse} m/s");
    // Les deux mondes n'ont pas la même origine flottante : l'écart admis est `net.prediction_tolerance_position_m`.
    assert!(pire < 0.01, "écart de {pire} bloc sur 500 parcourus");
}

#[test]
fn cap107_sans_la_borne_de_la_remorque_la_prediction_decroche() {
    let (pire, _) = ecart(&[(ENGIN, 1200.0)]);
    assert!(pire > 1.0, "écart de {pire} bloc seulement");
}
