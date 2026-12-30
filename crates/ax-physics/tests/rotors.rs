//! Tests de l'hélice d'air et du rotor d'un véhicule (ADR-214 D5, CAP-17, CAP-91) : la poussée selon la densité de l'air,
//! la courbe d'entrée, l'effet de sol, le cyclique, l'autorotation, `SET_ROTORS`, deux vols aux mêmes bits.

use ax_math::{Quat, Vec3};
use ax_model::dm::commands::{opcode, RotorEntry, SetRotors};
use ax_model::dm::vehicle::{
    thruster_drive, transmission_kind, AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc,
    EnergyDesc, EngineDesc, SteeringDesc, ThrusterDesc, ThrusterReport, TransmissionDesc,
    VehicleDesc, VehicleInput, NO_STORE,
};
use ax_physics::{
    AirEnvironment, BodyCollider, BodyId, BodyKind, CollisionGroups, ContactMaterial, Handle,
    PhysicsConfig, PhysicsWorld, Shape, ThrusterMount,
};
use ax_vehicle::thruster::{
    propeller_medium, rotor_flags, Curve, Propeller, Rotor, REFERENCE_AIR_DENSITY,
};

const TICK: f32 = 1.0 / 60.0;
const HELICO: Handle = Handle {
    index: 1,
    generation: 1,
};
/// L'altitude où se pose le véhicule, et le niveau de référence de l'air des essais.
const HAUT: f32 = 60.0;

fn monde() -> PhysicsWorld {
    PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"))
}

/// Une tuyère vers le haut, sans retard : 20 kN.
fn rotor_direct() -> ThrusterDesc {
    ThrusterDesc {
        node: 0,
        drive: thruster_drive::DIRECT,
        store: NO_STORE,
        flags: 0,
        axis: [0.0, 1.0, 0.0],
        max_thrust: 20000.0,
        reverse: 0.0,
        response: 0.0,
        max_torque: 0.0,
        shaft_rpm: 0.0,
        consumption: Vec::new(),
    }
}

/// Un rotor mené par l'arbre, vers le haut : 8 kN et 120 N·m à 3 000 tr/min.
fn rotor_d_arbre() -> ThrusterDesc {
    ThrusterDesc {
        drive: thruster_drive::SHAFT,
        max_thrust: 8000.0,
        max_torque: 120.0,
        shaft_rpm: 3000.0,
        ..rotor_direct()
    }
}

fn vehicule(propulseurs: Vec<ThrusterDesc>) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: propulseurs,
        balance: None,
        rail: None,
        legs: None,
        surfaces: Vec::new(),
        foils: Vec::new(),
        envelopes: Vec::new(),
        thermals: Vec::new(),
        wake: None,
        engine: EngineDesc {
            idle_rpm: 800.0,
            max_rpm: 6000.0,
            inertia: 0.3,
            braking_torque: 25.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: transmission_kind::DIRECT,
            final_drive: 1.0,
            shift_time: 0.0,
            auto_shift_up_rpm: 6000.0,
            auto_shift_down_rpm: 2000.0,
            efficiency: 1.0,
        },
        differential: DifferentialDesc {
            kind: 0,
            front_rear_split: 0.0,
            lock: 0.0,
        },
        steering: SteeringDesc {
            max_angle: 0.0,
            speed: 3.0,
            return_speed: 4.0,
            speed_sensitivity: 0.0,
            ackermann: 0.0,
        },
        brakes: BrakesDesc {
            max_torque_front: 0.0,
            max_torque_rear: 0.0,
            handbrake_torque: 0.0,
            abs_slip_threshold: 0.15,
        },
        aero: AeroDesc {
            drag_coefficient: 0.0,
            frontal_area: 0.0,
            downforce_front: 0.0,
            downforce_rear: 0.0,
        },
        assists: AssistDesc {
            traction_slip_threshold: 0.2,
            stability_yaw_tolerance: 0.15,
        },
        wheels: Vec::new(),
        torque_curve: Vec::new(),
        gears: Vec::new(),
    }
}

/// Un véhicule de 1 000 kg à l'altitude `y`, sans gravité, son propulseur au centre, un air standard ramené à son niveau.
fn poser(desc: VehicleDesc, y: f32, pesanteur: bool) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    world.set_air(Some(AirEnvironment {
        density: REFERENCE_AIR_DENSITY,
        reference_y: y,
        scale_height: 8500.0,
        temperature: 288.15,
    }));
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, y, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [1.0, 0.5, 1.0],
                },
                density: 250.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("véhicule");
    if !pesanteur {
        world.set_gravity_scale(corps, 0.0);
    }
    let montures: Vec<ThrusterMount> = desc
        .thrusters
        .iter()
        .map(|t| ThrusterMount {
            body: 0,
            point: Vec3::ZERO,
            axis: Vec3::from_array(t.axis).normalize(),
        })
        .collect();
    world.attach_vehicle(
        HELICO,
        &[corps],
        desc,
        &[],
        &[],
        &montures,
        CollisionGroups::ALL,
    );
    (world, corps)
}

fn piloter(world: &mut PhysicsWorld, throttle: f32, pitch: f32, roll: f32) {
    let entree = VehicleInput {
        throttle,
        pitch,
        roll,
        ..VehicleInput::NONE
    };
    assert_eq!(world.set_vehicle_input(HELICO, &entree, true), Some(false));
}

fn avancer(world: &mut PhysicsWorld, secondes: f32) {
    for _ in 0..(secondes / TICK).round() as u32 {
        world.advance(TICK);
    }
}

fn poussee(world: &PhysicsWorld) -> f32 {
    world.thruster_reports()[0].thrust
}

fn courbe(points: &[[f32; 2]]) -> Curve {
    let mut courbe = Curve {
        count: points.len() as u8,
        ..Curve::default()
    };
    courbe.points[..points.len()].copy_from_slice(points);
    courbe
}

fn helice_d_air() -> Propeller {
    Propeller {
        medium: propeller_medium::AIR,
        diameter: 0.4,
        ..Propeller::default()
    }
}

#[test]
fn adr214_d5_la_poussee_d_un_propulseur_d_air_suit_la_densite_de_l_air_au_disque() {
    let mesurer = |densite: f32, hauteur: f32, y: f32| {
        let (mut world, _) = poser(vehicule(vec![rotor_direct()]), y, false);
        world.set_air(Some(AirEnvironment {
            density: densite,
            reference_y: HAUT,
            scale_height: hauteur,
            temperature: 288.15,
        }));
        assert_eq!(
            world.set_propellers(HELICO, &[(0, helice_d_air())]),
            Some(0)
        );
        piloter(&mut world, 1.0, 0.0, 0.0);
        // Un seul pas : la poussée accélère le corps, et la densité change avec la hauteur gagnée.
        world.advance(TICK);
        poussee(&world)
    };
    let standard = mesurer(1.225, 8500.0, HAUT);
    assert_eq!(standard, 20000.0, "à la densité de référence : max_thrust");
    let mince = mesurer(0.6125, 8500.0, HAUT);
    assert_eq!(mince, 10000.0, "deux fois moins dense, deux fois moins");
    // À une hauteur d'échelle plus haut que le niveau de référence, e⁻¹.
    let haut = mesurer(1.225, 100.0, HAUT + 100.0);
    assert!(
        (haut - 20000.0 * (-1.0f32).exp()).abs() < 20.0,
        "altitude : {haut}"
    );
    // Sans milieu déclaré, la densité de l'air ne change rien (ADR-204 à l'identique).
    let (mut world, _) = poser(vehicule(vec![rotor_direct()]), HAUT, false);
    world.set_air(Some(AirEnvironment {
        density: 0.6125,
        reference_y: HAUT,
        scale_height: 8500.0,
        temperature: 288.15,
    }));
    piloter(&mut world, 1.0, 0.0, 0.0);
    avancer(&mut world, 0.1);
    assert_eq!(poussee(&world), 20000.0);
}

#[test]
fn adr214_d5_la_courbe_d_entree_est_nulle_a_l_arret_et_pleine_a_vitesse() {
    let rotor = Rotor {
        inlet: courbe(&[[0.0, 0.0], [40.0, 1.0]]),
        ..Rotor::default()
    };
    let mesurer = |vitesse: f32| {
        let (mut world, corps) = poser(vehicule(vec![rotor_direct()]), HAUT, false);
        assert_eq!(world.set_rotors(HELICO, &[(0, rotor)]), Some(0));
        let masse = world.body_mass(corps).expect("corps");
        world.apply_impulse(corps, Vec3::Y * (vitesse * masse), Vec3::ZERO, false);
        piloter(&mut world, 1.0, 0.0, 0.0);
        world.advance(TICK);
        poussee(&world)
    };
    assert_eq!(
        mesurer(0.0),
        0.0,
        "un statoréacteur ne pousse pas à l'arrêt"
    );
    let moitie = mesurer(20.0);
    assert!((moitie - 10000.0).abs() < 100.0, "à 20 m/s : {moitie}");
    let pleine = mesurer(60.0);
    assert_eq!(
        pleine, 20000.0,
        "au-delà de la courbe, la valeur de son extrémité"
    );
}

#[test]
fn adr214_d5_l_effet_de_sol_se_mesure_pres_d_un_solide_et_s_efface_au_loin() {
    let rotor = Rotor {
        ground: courbe(&[[1.0, 1.5], [4.0, 1.0]]),
        ..Rotor::default()
    };
    let mesurer = |avec_sol: bool, y: f32| {
        let (mut world, _) = poser(vehicule(vec![rotor_direct()]), y, false);
        if avec_sol {
            world
                .add_assembly(
                    BodyKind::Static,
                    Vec3::new(0.0, -0.5, 0.0),
                    Quat::IDENTITY,
                    &[BodyCollider {
                        shape: Shape::Cuboid {
                            half_extents: [50.0, 0.5, 50.0],
                        },
                        density: 1.0,
                        material: ContactMaterial::default(),
                        translation: Vec3::ZERO,
                        rotation: Quat::IDENTITY,
                    }],
                )
                .expect("sol");
        }
        assert_eq!(world.set_rotors(HELICO, &[(0, rotor)]), Some(0));
        // Un pas à vide : le sol posé n'entre dans les requêtes qu'après un pas du monde.
        world.advance(TICK);
        piloter(&mut world, 1.0, 0.0, 0.0);
        world.advance(TICK);
        poussee(&world)
    };
    // Le node à 2,5 blocs du sol : à mi-chemin des deux points, 1,25.
    let pres = mesurer(true, 2.5);
    assert!((pres - 20000.0 * 1.25).abs() < 50.0, "près du sol : {pres}");
    // À 20 blocs, hors de portée du rayon : la valeur de l'extrémité, 1.
    assert_eq!(mesurer(true, 20.0), 20000.0, "loin du sol");
    // Sans solide dessous, rien.
    assert_eq!(mesurer(false, 2.5), 20000.0, "sans sol");
}

#[test]
fn adr214_d5_le_cyclique_incline_la_poussee_vers_l_arriere_et_vers_la_droite() {
    let rotor = Rotor {
        tilt_slope: 0.2,
        pitch_gain: 1.0,
        roll_gain: 1.0,
        ..Rotor::default()
    };
    let derive = |rotor: Rotor, pitch: f32, roll: f32| {
        let (mut world, corps) = poser(vehicule(vec![rotor_direct()]), HAUT, false);
        assert_eq!(world.set_rotors(HELICO, &[(0, rotor)]), Some(0));
        piloter(&mut world, 1.0, pitch, roll);
        avancer(&mut world, 0.5);
        world.velocity(corps).expect("vitesse")
    };
    let droit = derive(rotor, 0.0, 0.0);
    assert!(
        droit.x.abs() < 1.0e-4 && droit.z.abs() < 1.0e-4,
        "{droit:?}"
    );
    let arriere = derive(rotor, 1.0, 0.0);
    // 20 kN, pente 0,2, 1 000 kg : 4 m/s² vers +Z (l'arrière), pendant 0,5 s.
    assert!(arriere.z > 1.5 && arriere.x.abs() < 1.0e-3, "{arriere:?}");
    let droite = derive(rotor, 0.0, 1.0);
    assert!(droite.x > 1.5 && droite.z.abs() < 1.0e-3, "{droite:?}");
    // Un gain négatif renverse le sens ; sans `max_tilt`, rien ne bouge.
    let inverse = derive(
        Rotor {
            pitch_gain: -1.0,
            ..rotor
        },
        1.0,
        0.0,
    );
    assert!((inverse.z + arriere.z).abs() < 0.05, "{inverse:?}");
    let plat = derive(
        Rotor {
            tilt_slope: 0.0,
            ..rotor
        },
        1.0,
        1.0,
    );
    assert!(plat.x.abs() < 1.0e-4 && plat.z.abs() < 1.0e-4);
    // Le cyclique lu à une source ne suit plus l'entrée du conducteur.
    let source = Rotor {
        flags: rotor_flags::PITCH_SOURCE | rotor_flags::ROLL_SOURCE,
        pitch_command: -1.0,
        roll_command: 0.5,
        ..rotor
    };
    let lue = derive(source, 1.0, 1.0);
    assert!(lue.z < -1.5, "tangage de la source : {lue:?}");
    assert!(lue.x > 0.5 && lue.x < 1.5, "roulis de la source : {lue:?}");
}

#[test]
fn adr214_d5_un_rotor_en_descente_prend_du_regime_a_l_autorotation() {
    let regime = |autorotation: f32| {
        let (mut world, _) = poser(vehicule(vec![rotor_d_arbre()]), HAUT, true);
        let rotor = Rotor {
            autorotation,
            ..Rotor::default()
        };
        assert_eq!(world.set_rotors(HELICO, &[(0, rotor)]), Some(0));
        piloter(&mut world, 0.0, 0.0, 0.0);
        avancer(&mut world, 3.0);
        world
            .vehicle_snapshot(HELICO)
            .expect("véhicule")
            .shaft_speed
    };
    assert_eq!(regime(0.0), 0.0, "sans autorotation, l'arbre reste arrêté");
    let tourne = regime(30.0);
    assert!(tourne > 20.0, "l'air l'entraîne : {tourne} rad/s");
}

#[test]
fn t1594_un_rotor_en_autorotation_rapporte_le_regime_de_son_arbre_moteur_coupe() {
    let (mut world, _) = poser(vehicule(vec![rotor_d_arbre(), rotor_direct()]), HAUT, true);
    let rotor = Rotor {
        autorotation: 30.0,
        ..Rotor::default()
    };
    assert_eq!(world.set_rotors(HELICO, &[(0, rotor)]), Some(0));
    piloter(&mut world, 0.0, 0.0, 0.0);
    world.advance(TICK);
    avancer(&mut world, 3.0);
    let arbre = world
        .vehicle_snapshot(HELICO)
        .expect("véhicule")
        .shaft_speed
        * 60.0
        / std::f32::consts::TAU;
    let rapports = world.thruster_reports();
    let lu = f32::from(rapports[0].rpm) * ThrusterReport::RPM_STEP;
    assert!(lu > 190.0, "l'air l'entraîne : {lu} tr/min");
    assert!((lu - arbre).abs() <= 1.0, "{lu} lu, {arbre} tenu");
    assert_eq!(rapports[1].rpm, 0, "un propulseur direct n'a pas d'arbre");
}

#[test]
fn adr214_d5_set_rotors_refuse_ce_qui_est_hors_bornes_et_hors_rang() {
    let (mut world, _) = poser(vehicule(vec![rotor_direct()]), HAUT, false);
    let folle = Rotor {
        tilt_slope: 3.0,
        ..Rotor::default()
    };
    assert_eq!(
        world.set_rotors(HELICO, &[(0, folle), (5, Rotor::default())]),
        Some(2)
    );
    assert_eq!(
        world.set_rotors(
            Handle {
                index: 9,
                generation: 1
            },
            &[]
        ),
        None
    );
    assert_eq!(opcode::SET_ROTORS, 73);
    assert_eq!(SetRotors::BYTES + RotorEntry::BYTES, 140);
}

#[test]
fn adr214_d5_deux_vols_de_rotor_memes_bits() {
    let vol = || {
        let (mut world, corps) = poser(vehicule(vec![rotor_direct()]), 3.0, true);
        let rotor = Rotor {
            tilt_slope: 0.3,
            pitch_gain: 1.0,
            roll_gain: -1.0,
            ground: courbe(&[[1.0, 1.4], [4.0, 1.0]]),
            inlet: courbe(&[[0.0, 0.5], [30.0, 1.0]]),
            ..Rotor::default()
        };
        assert_eq!(world.set_rotors(HELICO, &[(0, rotor)]), Some(0));
        world.set_air(Some(AirEnvironment {
            density: 1.1,
            reference_y: 0.0,
            scale_height: 200.0,
            temperature: 288.15,
        }));
        for tick in 0..240u32 {
            piloter(&mut world, 0.8, ((tick / 30) % 3) as f32 - 1.0, 0.5);
            world.advance(TICK);
        }
        let pose = world.pose(corps).expect("pose");
        (
            pose.translation.to_array().map(f32::to_bits),
            pose.rotation.to_array().map(f32::to_bits),
        )
    };
    assert_eq!(vol(), vol());
}
