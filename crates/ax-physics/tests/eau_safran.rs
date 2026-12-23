//! Le safran et les barres de plongée (ADR-213 D5, CAP-17, amendement A246) : la loi à incidence d'ADR-214 D4, au point
//! de la surface, **dans le fluide où elle est** — l'eau, immobile, à sa densité. Un safran à braquage nul ne pousse
//! rien ; braqué, il porte de côté et fait tourner la coque dans le sens que le signe du braquage dit ; il porte
//! autant de fois plus dans l'eau que sa densité est plus grande que celle de l'air ; il décroche au-delà de son
//! incidence limite ; sorti de l'eau il ne porte presque plus.

use ax_math::{Quat, Vec3};
use ax_model::dm::vehicle::{
    foil_control, surface_report_flags, transmission_kind, AeroDesc, AeroSurfaceDesc, AssistDesc,
    BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc, FoilDesc, SteeringDesc, SurfaceReport,
    TransmissionDesc, VehicleDesc, VehicleInput,
};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, CollisionGroups, ContactMaterial, FluidVolume, Handle,
    PhysicsConfig, PhysicsWorld, Shape, SurfaceMount,
};

const TICK: f32 = 1.0 / 60.0;
const BATEAU: Handle = Handle {
    index: 1,
    generation: 1,
};

fn monde(eau: bool) -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    if eau {
        world.set_fluid_volumes(
            [0, 0, 0],
            vec![FluidVolume {
                min: Vec3::new(-40.0, -8.0, -40.0),
                max: Vec3::new(40.0, 0.0, 40.0),
                density: 1000.0,
            }],
        );
    }
    world
}

/// Un profil symétrique de pente 2π jusqu'à ±15°, qui décroche au-delà ; braqué par le lacet de l'entrée.
fn profil() -> FoilDesc {
    let pi = std::f32::consts::PI;
    let stall = 15.0_f32.to_radians();
    FoilDesc {
        control: foil_control::YAW,
        gain: 1.0,
        rate: 2.0,
        max_deflection: 0.3,
        effectiveness: 1.0,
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

/// Un bateau sans roue ni moteur, de son seul safran.
fn bateau() -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        surfaces: vec![AeroSurfaceDesc {
            node: 0,
            area: 0.4,
            cl: 0.0,
            cd: 0.0,
        }],
        foils: vec![profil()],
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

/// La coque de 1 × 0,5 × 3 m (300 kg/m³, elle flotte à 0,15 m de tirant), le safran sous son arrière : une lame verticale
/// (normale +X, corde −Z) à 0,4 m sous l'origine, à 1,4 m de l'arrière. Lancée vers l'avant (−Z) à `vitesse`.
fn poser(world: &mut PhysicsWorld, hauteur: f32, vitesse: f32) -> BodyId {
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.25, 1.5],
                },
                density: 300.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("coque");
    let safran = SurfaceMount {
        body: 0,
        point: Vec3::new(0.0, -0.4, 1.4),
        normal: Vec3::X,
        chord: Vec3::NEG_Z,
    };
    world.attach_vehicle(
        BATEAU,
        &[corps],
        bateau(),
        &[],
        &[safran],
        &[],
        CollisionGroups::ALL,
    );
    let masse = world.body_mass(corps).expect("corps");
    world.apply_impulse(
        corps,
        Vec3::new(0.0, 0.0, -vitesse * masse),
        Vec3::ZERO,
        false,
    );
    corps
}

fn barre(world: &mut PhysicsWorld, lacet: f32) {
    let entree = VehicleInput {
        yaw: lacet,
        ..VehicleInput::NONE
    };
    assert_eq!(world.set_vehicle_input(BATEAU, &entree, true), Some(false));
}

/// Après `pas` pas : la vitesse angulaire autour de Y, la vitesse de côté, la vitesse, et ce que le safran a lu. Hors de
/// l'eau, la coque flotte en l'air sans poids.
fn essai(eau: bool, vitesse: f32, lacet: f32, pas: usize) -> (f32, f32, f32, SurfaceReport) {
    let mut world = monde(eau);
    let corps = poser(&mut world, if eau { 0.1 } else { 50.0 }, vitesse);
    if !eau {
        world.set_gravity_scale(corps, 0.0);
    }
    barre(&mut world, lacet);
    for _ in 0..pas {
        world.advance(TICK);
    }
    // La vitesse du point du safran, dans son plan (sans la composante verticale que la lame ignore).
    let pose = world.pose(corps).expect("corps");
    let levier = pose.rotation * Vec3::new(0.0, -0.4, 1.4);
    let au_point = world.velocity(corps).expect("corps")
        + world.angular_velocity(corps).expect("corps").cross(levier);
    (
        world.angular_velocity(corps).expect("corps").y,
        world.velocity(corps).expect("corps").x,
        Vec3::new(au_point.x, 0.0, au_point.z).length(),
        world.surface_reports()[0],
    )
}

/// La portance de la loi, `½·ρ·v²·A·CL(α)` dans sa partie linéaire (pente 2π), en newtons.
fn portance_attendue(densite: f32, vitesse: f32, alpha: f32) -> f32 {
    0.5 * densite * vitesse * vitesse * 0.4 * std::f32::consts::TAU * alpha
}

#[test]
fn adr213_d5_un_safran_a_braquage_nul_ne_pousse_rien() {
    let (lacet, cote, _, lu) = essai(true, 4.0, 0.0, 90);
    assert_eq!(lu.deflection, 0.0);
    assert_eq!(lu.lift, 0.0, "symétrique, non braqué : aucune portance");
    assert!(
        lacet.abs() < 1.0e-4 && cote.abs() < 1.0e-4,
        "la coque dérive : lacet {lacet}, côté {cote}"
    );
}

#[test]
fn adr213_d5_un_safran_braque_fait_tourner_la_coque_dans_le_sens_du_braquage() {
    // Normale +X, corde −Z, sur l'arrière (+Z) : un braquage positif donne une portance vers +X à l'arrière, donc un
    // lacet négatif (autour de +Y : l'avant vire à gauche, vers −X) ; l'inverse pour un braquage négatif.
    let (gauche, cote_g, _, lu_g) = essai(true, 4.0, 1.0, 30);
    let (droite, cote_d, _, lu_d) = essai(true, 4.0, -1.0, 30);
    assert!(
        lu_g.deflection > 0.2 && lu_d.deflection < -0.2,
        "{lu_g:?} {lu_d:?}"
    );
    assert!(
        gauche.abs() > 0.005 && droite.abs() > 0.005 && gauche.signum() != droite.signum(),
        "les deux braquages tournent en sens contraires : {gauche} et {droite}"
    );
    assert!(
        cote_g.signum() != cote_d.signum() && cote_g.abs() > 0.001,
        "côté {cote_g} et {cote_d}"
    );
    assert!(
        (gauche + droite).abs() < 0.2 * gauche.abs(),
        "symétrique : {gauche} et {droite}"
    );
    assert_eq!(lu_g.flags & surface_report_flags::STALLED, 0);
}

/// La coque lancée à 4 m/s vers l'avant et à `derive` m/s de côté, le safran droit : le rapport de son premier pas, et la
/// vitesse qu'il avait avant ce pas. L'eau le ralentit et le fait tourner en quelques pas : on lit le premier.
fn derive(eau: bool, derive: f32) -> (f32, SurfaceReport) {
    let mut world = monde(eau);
    let corps = poser(&mut world, if eau { 0.1 } else { 50.0 }, 4.0);
    if !eau {
        world.set_gravity_scale(corps, 0.0);
    }
    let masse = world.body_mass(corps).expect("corps");
    world.apply_impulse(
        corps,
        Vec3::new(derive * masse, 0.0, 0.0),
        Vec3::ZERO,
        false,
    );
    barre(&mut world, 0.0);
    let v = world.velocity(corps).expect("corps");
    world.advance(TICK);
    (
        Vec3::new(v.x, 0.0, v.z).length(),
        world.surface_reports()[0],
    )
}

#[test]
fn adr213_d5_un_safran_porte_a_la_densite_du_fluide_ou_il_est() {
    // La même loi, au point du safran, dans le fluide qui le couvre : l'eau à 1 000 kg/m³, l'air à 1,225 (ADR-213 D5). Une
    // dérive de 0,4 m/s sur 4 m/s : 0,1 rad d'incidence, sans braquage.
    let (v_eau, eau) = derive(true, 0.4);
    let (v_air, air) = derive(false, 0.4);
    assert!(
        eau.alpha.abs() > 0.05 && air.alpha.abs() > 0.05,
        "{eau:?} {air:?}"
    );
    let attendue_eau = portance_attendue(1000.0, v_eau, eau.alpha);
    let attendue_air = portance_attendue(1.225, v_air, air.alpha);
    assert!(
        (eau.lift / attendue_eau - 1.0).abs() < 0.05,
        "dans l'eau : {} N lus, {attendue_eau} N attendus",
        eau.lift
    );
    assert!(
        (air.lift / attendue_air - 1.0).abs() < 0.05,
        "dans l'air : {} N lus, {attendue_air} N attendus",
        air.lift
    );
    let rapport = eau.lift / air.lift;
    assert!(
        (rapport / (1000.0 / 1.225) - 1.0).abs() < 0.1,
        "portance dans l'eau sur celle dans l'air : {rapport}, au rapport des densités {}",
        1000.0 / 1.225
    );
}

#[test]
fn adr213_d5_un_safran_decroche_a_forte_incidence() {
    // Une dérive de 1,2 m/s sur 4 m/s : 0,29 rad, au-delà des 15° (0,26 rad) du profil, qui décroche ; à 0,3 m/s, non. Et le
    // décrochage retire de la portance : sa pente tombe sous la droite.
    let (v_fort, decroche) = derive(true, 1.2);
    let (v_faible, sain) = derive(true, 0.3);
    assert!(
        decroche.flags & surface_report_flags::STALLED != 0,
        "à {} rad d'incidence le profil décroche : {decroche:?}",
        decroche.alpha
    );
    assert_eq!(sain.flags & surface_report_flags::STALLED, 0, "{sain:?}");
    assert!(
        decroche.lift.abs() < 0.8 * portance_attendue(1000.0, v_fort, decroche.alpha).abs(),
        "décroché : {} N, la droite en donnerait {}",
        decroche.lift,
        portance_attendue(1000.0, v_fort, decroche.alpha)
    );
    assert!(
        (sain.lift / portance_attendue(1000.0, v_faible, sain.alpha) - 1.0).abs() < 0.05,
        "{sain:?}"
    );
}
