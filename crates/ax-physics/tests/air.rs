//! Tests des surfaces portantes à incidence d'un véhicule (ADR-214 D4, CAP-17, CAP-96) : gouvernes, braquage,
//! facteurs d'instance, `SET_SURFACES`, bloc d'état, rapport, traînée au point.

use ax_math::{Quat, Vec3};
use ax_model::dm::commands::{opcode, SetSurfaces};
use ax_model::dm::vehicle::{
    foil_control, surface_report_flags, transmission_kind, AeroDesc, AeroSurfaceDesc, AssistDesc,
    BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc, FoilDesc, SteeringDesc, TransmissionDesc,
    VehicleDesc, VehicleInput,
};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, CollisionGroups, ContactMaterial, FollowShift, Handle,
    PhysicsConfig, PhysicsWorld, Shape, SurfaceMount,
};

const TICK: f32 = 1.0 / 60.0;
const PLANEUR: Handle = Handle {
    index: 1,
    generation: 1,
};

fn monde() -> PhysicsWorld {
    PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"))
}

/// Un profil symétrique de pente 2π jusqu'à ±15°, qui décroche au-delà ; braqué par `control`.
fn profil(control: u8, gain: f32) -> FoilDesc {
    let pi = std::f32::consts::PI;
    let stall = 15.0_f32.to_radians();
    FoilDesc {
        control,
        gain,
        rate: 1.0,
        max_deflection: 0.4,
        effectiveness: 0.5,
        stall_low: -stall,
        stall_high: stall,
        table: vec![
            [-pi, 0.0, 1.2],
            [-stall - 0.1, -0.7, 0.4],
            [-stall, -stall * std::f32::consts::TAU, 0.05],
            [0.0, 0.0, 0.02],
            [stall, stall * std::f32::consts::TAU, 0.05],
            [stall + 0.1, 0.7, 0.4],
            [pi, 0.0, 1.2],
        ],
    }
}

/// Un planeur sans roue ni moteur : ses seules surfaces, une par profil.
fn planeur(foils: Vec<FoilDesc>) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        surfaces: foils
            .iter()
            .map(|_| AeroSurfaceDesc {
                node: 0,
                area: 4.0,
                cl: 0.0,
                cd: 0.0,
            })
            .collect(),
        foils,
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

/// Le planeur posé haut, sans gravité, chaque surface à son point, à plat (normale +Y, corde −Z).
fn poser(world: &mut PhysicsWorld, desc: VehicleDesc, points: &[Vec3]) -> BodyId {
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 80.0, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [2.0, 0.2, 1.0],
                },
                density: 100.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("planeur");
    world.set_gravity_scale(corps, 0.0);
    let montures: Vec<SurfaceMount> = points
        .iter()
        .map(|&point| SurfaceMount {
            body: 0,
            point,
            normal: Vec3::Y,
            chord: Vec3::NEG_Z,
        })
        .collect();
    world.attach_vehicle(
        PLANEUR,
        &[corps],
        desc,
        &[],
        &montures,
        &[],
        CollisionGroups::ALL,
    );
    corps
}

/// Donne au planeur la vitesse `v`, d'une impulsion à son centre de masse.
fn lancer(world: &mut PhysicsWorld, corps: BodyId, v: Vec3) {
    let masse = world.body_mass(corps).expect("corps");
    world.apply_impulse(corps, v * masse, Vec3::ZERO, false);
}

fn piloter(world: &mut PhysicsWorld, pitch: f32, roll: f32) {
    let entree = VehicleInput {
        pitch,
        roll,
        ..VehicleInput::NONE
    };
    assert_eq!(world.set_vehicle_input(PLANEUR, &entree, true), Some(false));
}

#[test]
fn adr214_une_gouverne_suit_sa_commande_a_sa_vitesse_et_se_borne() {
    let mut world = monde();
    poser(
        &mut world,
        planeur(vec![
            profil(foil_control::PITCH, 1.0),
            profil(foil_control::ROLL, -1.0),
        ]),
        &[Vec3::new(0.0, 0.0, 2.0), Vec3::new(-2.0, 0.0, 0.0)],
    );
    piloter(&mut world, 1.0, 1.0);
    for _ in 0..6 {
        world.advance(TICK);
    }
    let lu = world.surface_reports();
    assert_eq!(lu.len(), 2);
    // Six pas de 1/60 s à 1 rad/s.
    assert!(
        (lu[0].deflection - 0.1).abs() < 1.0e-5,
        "{}",
        lu[0].deflection
    );
    assert!(
        (lu[1].deflection + 0.1).abs() < 1.0e-5,
        "gain opposé : {}",
        lu[1].deflection
    );
    for _ in 0..60 {
        world.advance(TICK);
    }
    let lu = world.surface_reports();
    assert_eq!(lu[0].deflection, 0.4, "borné au braquage maximal");
    assert_eq!(lu[1].deflection, -0.4);
    // Commande rendue : il revient vers zéro, au même pas.
    piloter(&mut world, 0.0, 0.0);
    world.advance(TICK);
    assert!((world.surface_reports()[0].deflection - (0.4 - TICK)).abs() < 1.0e-6);
}

#[test]
fn adr214_une_gouverne_braquee_porte_et_fait_tourner_le_planeur() {
    // Il avance de 30 m/s le long de sa corde : à incidence nulle, rien ne porte.
    let lance = |pitch: f32, pas: usize| {
        let mut world = monde();
        let corps = poser(
            &mut world,
            planeur(vec![profil(foil_control::PITCH, 1.0)]),
            &[Vec3::new(0.0, 0.0, 2.0)],
        );
        lancer(&mut world, corps, Vec3::new(0.0, 0.0, -30.0));
        piloter(&mut world, pitch, 0.0);
        for _ in 0..pas {
            world.advance(TICK);
        }
        (
            world.velocity(corps).expect("corps"),
            world.angular_velocity(corps).expect("corps"),
            world.surface_reports()[0],
        )
    };
    let (droit, rotation_droite, lu_droit) = lance(0.0, 30);
    assert_eq!(lu_droit.lift, 0.0, "symétrique, non braquée");
    assert_eq!(droit.y, 0.0);
    assert_eq!(
        rotation_droite,
        Vec3::ZERO,
        "la traînée au point, dans l'axe : aucun moment"
    );
    // Trois pas : la gouverne a pris 0,05 rad ; plus tard, le planeur a piqué et l'incidence de la queue a changé.
    let (braque, rotation, lu) = lance(1.0, 3);
    assert!(
        lu.lift > 0.0 && braque.y > 0.0,
        "braquée, elle porte : {braque:?}"
    );
    // La surface est à l'arrière (+Z) : porter vers le haut y fait piquer le nez (rotation négative autour de +X).
    assert!(
        rotation.x < 0.0,
        "le moment de la portance au point : {rotation:?}"
    );
    assert_eq!(lu.flags & surface_report_flags::STALLED, 0);
}

#[test]
fn adr214_la_trainee_d_une_surface_decentree_fait_un_moment() {
    let mut world = monde();
    let corps = poser(
        &mut world,
        planeur(vec![profil(foil_control::NONE, 0.0)]),
        &[Vec3::new(3.0, 0.0, 0.0)],
    );
    lancer(&mut world, corps, Vec3::new(0.0, 0.0, -30.0));
    world.advance(TICK);
    // La traînée tire vers l'arrière, à droite (+X) : le planeur tourne vers la droite, autour de −Y.
    let w = world.angular_velocity(corps).expect("corps");
    assert!(w.y < 0.0, "{w:?}");
}

/// T-1491 (CAP-124) — une surface que la tôle a décalée applique sa traînée d'où elle est : sur l'axe, aucun moment ; décalée de
/// 3 m à droite, le planeur tourne comme pour une surface montée là.
#[test]
fn t1491_une_surface_decalee_par_la_tole_pousse_d_ou_elle_est() {
    let moment = |decalage: Option<Vec3>| {
        let mut world = monde();
        let corps = poser(
            &mut world,
            planeur(vec![profil(foil_control::NONE, 0.0)]),
            &[Vec3::ZERO],
        );
        if let Some(point) = decalage {
            let shift = FollowShift {
                surfaces: vec![point],
                ..FollowShift::default()
            };
            assert_eq!(world.set_vehicle_follow(PLANEUR, &shift), Some(true));
        }
        lancer(&mut world, corps, Vec3::new(0.0, 0.0, -30.0));
        world.advance(TICK);
        world.angular_velocity(corps).expect("corps")
    };
    assert_eq!(moment(None), Vec3::ZERO, "sur l'axe, aucun moment");
    let w = moment(Some(Vec3::new(3.0, 0.0, 0.0)));
    assert!(
        w.y < 0.0,
        "décalée à droite, elle fait tourner vers la droite : {w:?}"
    );
    let gauche = moment(Some(Vec3::new(-3.0, 0.0, 0.0)));
    assert!(gauche.y > 0.0, "à gauche, de l'autre côté : {gauche:?}");
}

#[test]
fn adr214_set_surfaces_commande_et_regle_la_portance_a_chaud() {
    let vole = |entrees: Option<Vec<[f32; 3]>>| {
        let mut world = monde();
        let corps = poser(
            &mut world,
            planeur(vec![profil(foil_control::COMMANDED, 1.0)]),
            &[Vec3::ZERO],
        );
        if let Some(entrees) = &entrees {
            assert_eq!(world.set_surfaces(PLANEUR, entrees), Some(()));
        }
        // Il descend en avançant : 0,1 rad d'incidence.
        lancer(&mut world, corps, Vec3::new(0.0, -3.0, -30.0));
        world.advance(TICK);
        (
            world.velocity(corps).expect("corps"),
            world.surface_reports()[0],
        )
    };
    let (_, seul) = vole(None);
    assert!(seul.lift > 0.0 && seul.deflection == 0.0);
    let (_, commande) = vole(Some(vec![[1.0, 1.0, 1.0]]));
    assert!(
        (commande.deflection - TICK).abs() < 1.0e-6,
        "la source braque la surface"
    );
    let (_, sans) = vole(Some(vec![[0.0, 0.0, 1.0]]));
    assert_eq!(
        sans.lift, 0.0,
        "`surface.<n>.lift` à zéro : plus de portance"
    );
    let (_, double) = vole(Some(vec![[0.0, 2.0, 1.0]]));
    assert!(
        (double.lift / seul.lift - 2.0).abs() < 1.0e-4,
        "{} contre {}",
        double.lift,
        seul.lift
    );
    // Une liste qui n'a pas une entrée par surface n'est pas posée.
    let mut world = monde();
    poser(
        &mut world,
        planeur(vec![profil(foil_control::COMMANDED, 1.0)]),
        &[Vec3::ZERO],
    );
    assert_eq!(world.set_surfaces(PLANEUR, &[]), None);
    assert_eq!(opcode::SET_SURFACES, 59);
    assert_eq!(SetSurfaces::BYTES + SetSurfaces::ENTRY_BYTES, 24);
}

#[test]
fn adr214_le_bloc_d_etat_porte_le_braquage_des_surfaces() {
    use ax_physics::state::{AssemblyState, StateError, STATE_VERSION};
    let mut world = monde();
    poser(
        &mut world,
        planeur(vec![
            profil(foil_control::PITCH, 1.0),
            profil(foil_control::NONE, 0.0),
        ]),
        &[Vec3::new(0.0, 0.0, 2.0), Vec3::ZERO],
    );
    piloter(&mut world, 1.0, 0.0);
    for _ in 0..12 {
        world.advance(TICK);
    }
    let snapshot = world.vehicle_snapshot(PLANEUR).expect("véhicule");
    assert_eq!(snapshot.surfaces.len(), 2);
    assert!((snapshot.surfaces[0] - 0.2).abs() < 1.0e-5);
    let etat = AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(snapshot.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let octets = etat.encode();
    assert_eq!(STATE_VERSION, 16);
    assert_eq!(
        u16::from_le_bytes([octets[20], octets[21]]),
        2,
        "surfaces à l'en-tête"
    );
    assert_eq!(AssemblyState::decode(&octets), Ok(etat.clone()));
    let mut faux = octets.clone();
    let fin = faux.len();
    // La dernière surface : son braquage, puis 4 octets à zéro.
    faux[fin - 8..fin - 4].copy_from_slice(&f32::NAN.to_le_bytes());
    assert_eq!(AssemblyState::decode(&faux), Err(StateError::NotFinite));
    // Rendu au véhicule, le braquage repart de là.
    piloter(&mut world, 0.0, 0.0);
    for _ in 0..30 {
        world.advance(TICK);
    }
    assert!(world.restore_vehicle(PLANEUR, &snapshot));
    assert_eq!(
        world.vehicle_snapshot(PLANEUR).expect("véhicule").surfaces,
        snapshot.surfaces
    );
    let mut autre = snapshot;
    autre.surfaces.pop();
    assert!(
        !world.restore_vehicle(PLANEUR, &autre),
        "un autre nombre de surfaces"
    );
}

#[test]
fn adr214_deux_vols_memes_bits() {
    let vol = || {
        let mut world = monde();
        let corps = poser(
            &mut world,
            planeur(vec![
                profil(foil_control::PITCH, -1.0),
                profil(foil_control::ROLL, 1.0),
            ]),
            &[Vec3::new(0.0, 0.0, 2.0), Vec3::new(2.0, 0.0, 0.0)],
        );
        world.set_gravity_scale(corps, 1.0);
        lancer(&mut world, corps, Vec3::new(0.5, -2.0, -25.0));
        piloter(&mut world, 0.6, -0.3);
        for _ in 0..120 {
            world.advance(TICK);
        }
        let p = world.pose(corps).expect("pose");
        (
            p.translation.to_array().map(f32::to_bits),
            p.rotation.to_array().map(f32::to_bits),
        )
    };
    assert_eq!(vol(), vol());
}

#[test]
fn adr214_le_bloc_d_etat_reste_un_multiple_de_8_octets() {
    // Java refuse un bloc qui n'est pas un multiple de 8 (`SimCommandStream.setAssemblyState`) : une seule surface ne
    // doit pas l'en écarter.
    use ax_physics::state::AssemblyState;
    let mut world = monde();
    poser(
        &mut world,
        planeur(vec![profil(foil_control::PITCH, 1.0)]),
        &[Vec3::ZERO],
    );
    let etat = AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: world.vehicle_snapshot(PLANEUR),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let octets = etat.encode();
    assert_eq!(octets.len() % 8, 0, "{} octets", octets.len());
    assert_eq!(AssemblyState::decode(&octets), Ok(etat));
}
