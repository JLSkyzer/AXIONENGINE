//! Tests de C-33 : les roues par rayon, la suspension et les pneus dans le pas (ADR-159, tranche 2),
//! puis le moteur, la direction, les freins, l'aérodynamique et le conducteur (tranche 3).

use std::collections::BTreeSet;

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::commands::{opcode, CommandStreamHeader, SetParameters};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::physics::{body_state_flags, event_data, event_kind, BodyState};
use ax_model::dm::scene::NONE_U16;
use ax_model::dm::vehicle::{
    differential_kind, motor_coupling, native_input_flags, thermal_target, thruster_drive,
    thruster_flags, transmission_kind, vehicle_flags, vehicle_report_flags, wheel_flags,
    wheel_report_flags, AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc,
    GeneratorDesc, MotorDesc, SteeringDesc, SuspensionDesc, ThermalDesc, ThermalTable,
    ThrusterDesc, ThrusterReport, TireCurve, TransmissionDesc, VehicleDesc, VehicleInput,
    VehicleReport, WheelDesc, NO_STORE,
};
use ax_physics::{
    apply_command_stream, BodyCollider, BodyId, BodyKind, BodyLoad, CellMaterials, CollisionGroups,
    CombineRule, ContactMaterial, DegradationLevel, DegradationTransition, FollowShift, Handle,
    PhysicsConfig, PhysicsWorld, Retraction, Shape, SimDriver, SimSettings, ThrusterMount,
    WheelMount, NO_MATERIAL, WINDOW_TICKS,
};
use ax_vehicle::retract::Retract;

const TICK: f32 = 1.0 / 60.0;
const GRAVITE: f32 = 9.81;
const ASSEMBLY: Handle = Handle {
    index: 1,
    generation: 1,
};

/// Masse visée du châssis, en kg.
const MASSE: f32 = 1200.0;
/// Demi-dimensions du châssis.
const DEMI: [f32; 3] = [0.9, 0.2, 2.0];

const RAYON: f32 = 0.45;
const REPOS: f32 = 0.5;
const DEBATTEMENT: f32 = 0.3;

fn monde() -> PhysicsWorld {
    PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"))
}

fn contact(friction: f32) -> ContactMaterial {
    ContactMaterial {
        friction,
        ..ContactMaterial::default()
    }
}

fn collider(half_extents: [f32; 3], density: f32, friction: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid { half_extents },
        density,
        material: contact(friction),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Une dalle fixe de dessus à `y`, centrée en `(x, z)`.
fn dalle(
    world: &mut PhysicsWorld,
    x: f32,
    z: f32,
    y: f32,
    demi: [f32; 2],
    friction: f32,
) -> BodyId {
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(x, y - 0.5, z),
            Quat::IDENTITY,
            &[collider([demi[0], 0.5, demi[1]], 1000.0, friction)],
        )
        .expect("dalle")
}

fn courbe() -> TireCurve {
    TireCurve {
        peak_slip: 0.12,
        peak_value: 1.0,
        tail_slip: 0.5,
        tail_value: 0.75,
    }
}

fn roue() -> WheelDesc {
    WheelDesc {
        node: 0,
        flags: 0,
        axle: NONE_U16,
        radius: RAYON,
        width: 0.24,
        mass: 20.0,
        suspension: SuspensionDesc {
            rest_length: REPOS,
            max_travel: DEBATTEMENT,
            stiffness: 30.0,
            damping_compression: 2.3,
            damping_rebound: 2.8,
            max_force: 60_000.0,
            anti_roll: 0.0,
        },
        mu_long: 1.0,
        mu_lat: 1.0,
        long: courbe(),
        lat: courbe(),
        wear_rate: 0.0,
        wear_grip_loss: 0.4,
        wet_grip: 1.0,
    }
}

fn description(roues: usize) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        foils: Vec::new(),
        envelopes: Vec::new(),
        thermals: Vec::new(),
        wake: None,
        engine: EngineDesc {
            idle_rpm: 800.0,
            max_rpm: 7000.0,
            inertia: 0.3,
            braking_torque: 25.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: transmission_kind::DIRECT,
            final_drive: 1.0,
            shift_time: 0.0,
            auto_shift_up_rpm: 6200.0,
            auto_shift_down_rpm: 2200.0,
            efficiency: 1.0,
        },
        differential: DifferentialDesc {
            kind: 0,
            front_rear_split: 0.0,
            lock: 0.0,
        },
        steering: SteeringDesc {
            max_angle: 0.61,
            speed: 3.0,
            return_speed: 4.0,
            speed_sensitivity: 0.6,
            ackermann: 1.0,
        },
        brakes: BrakesDesc {
            max_torque_front: 3000.0,
            max_torque_rear: 1800.0,
            handbrake_torque: 4000.0,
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
        wheels: vec![roue(); roues],
        torque_curve: Vec::new(),
        gears: Vec::new(),
        surfaces: Vec::new(),
    }
}

/// Les roues d'un véhicule de quatre roues, `(x, z)` : avant gauche, avant droite, arrière gauche,
/// arrière droite (-Z avant, +X droite).
const QUATRE: [(f32, f32); 4] = [(-0.8, -1.4), (0.8, -1.4), (-0.8, 1.4), (0.8, 1.4)];

/// Un véhicule de châssis `DEMI` et de masse `MASSE`, ses roues en `roues`, l'avant vers -Z.
fn poser(
    world: &mut PhysicsWorld,
    position: Vec3,
    rotation: Quat,
    desc: VehicleDesc,
    roues: &[(f32, f32)],
) -> BodyId {
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            position,
            rotation,
            &[collider(DEMI, MASSE / volume, 0.5)],
        )
        .expect("châssis");
    let montures: Vec<WheelMount> = roues
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, z),
        })
        .collect();
    world.attach_vehicle(
        ASSEMBLY,
        &[chassis],
        desc,
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    chassis
}

/// Comme [`poser`], sous le handle donné.
fn poser_sous(
    world: &mut PhysicsWorld,
    handle: Handle,
    position: Vec3,
    rotation: Quat,
    desc: VehicleDesc,
    roues: &[(f32, f32)],
) -> BodyId {
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            position,
            rotation,
            &[collider(DEMI, MASSE / volume, 0.5)],
        )
        .expect("châssis");
    let montures: Vec<WheelMount> = roues
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, z),
        })
        .collect();
    world.attach_vehicle(
        handle,
        &[chassis],
        desc,
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    chassis
}

/// Un véhicule de quatre roues sans moteur ni frein, dont le centre est à la hauteur `y`, l'avant
/// vers -Z.
fn vehicule(world: &mut PhysicsWorld, position: Vec3, rotation: Quat) -> BodyId {
    poser(world, position, rotation, description(4), &QUATRE)
}

fn avancer(world: &mut PhysicsWorld, secondes: f32) {
    for _ in 0..(secondes / TICK).round() as u32 {
        world.advance(TICK);
    }
}

/// La hauteur du centre au repos au-dessus d'un sol à 0 : celle du modèle, où la roue touche le sol (§6.5).
fn hauteur_equilibre() -> f32 {
    REPOS + RAYON
}

#[test]
fn t320_le_vehicule_repose_a_sa_compression_d_equilibre_sans_s_enfoncer_ni_deriver() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let v = vehicule(&mut world, Vec3::new(0.0, 1.2, 0.0), Quat::IDENTITY);
    avancer(&mut world, 3.0);
    let a = world.pose(v).expect("pose").translation;
    assert!(
        (a.y - hauteur_equilibre()).abs() < 0.02,
        "hauteur {} au lieu de {}",
        a.y,
        hauteur_equilibre()
    );
    assert!(a.x.abs() < 1e-3 && a.z.abs() < 1e-3, "dérive {a:?}");
    let etat = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0];
    assert!(etat.on_ground);
    assert!((etat.compression - GRAVITE / 30.0).abs() < 0.05, "{etat:?}");
    avancer(&mut world, 5.0);
    let b = world.pose(v).expect("pose").translation;
    assert!((a.y - b.y).abs() < 0.005, "enfoncement {} -> {}", a.y, b.y);
}

#[test]
fn t320_au_repos_il_s_endort() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 6.0);
    assert_eq!(world.is_sleeping(v), Some(true));
}

#[test]
fn t326_une_chute_de_dix_blocs_n_explose_pas() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let v = vehicule(&mut world, Vec3::new(0.0, 11.0, 0.0), Quat::IDENTITY);
    let mut plus_haut_apres_contact: f32 = 0.0;
    let mut touche = false;
    for _ in 0..(6.0 / TICK) as u32 {
        world.advance(TICK);
        let y = world.pose(v).expect("pose").translation.y;
        assert!(y.is_finite());
        touche |= world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0].on_ground;
        if touche {
            plus_haut_apres_contact = plus_haut_apres_contact.max(y);
        }
    }
    assert!(touche);
    assert!(
        plus_haut_apres_contact < 11.0,
        "rebond à {plus_haut_apres_contact}"
    );
    let fin = world.pose(v).expect("pose").translation;
    assert!((fin.y - hauteur_equilibre()).abs() < 0.05, "fin {fin:?}");
    assert!(fin.x.abs() < 0.05 && fin.z.abs() < 0.05, "fin {fin:?}");
}

#[test]
fn t325_il_franchit_des_marches_d_un_demi_bloc_sans_blocage_ni_ejection() {
    let mut world = monde();
    dalle(&mut world, 0.0, 10.0, 0.0, [20.0, 20.0], 0.8);
    // Dix marches de 0,5 bloc de haut et 3 blocs de long, vers -Z, puis un palier.
    for marche in 0..10 {
        let z = -6.0 - 3.0 * marche as f32;
        dalle(
            &mut world,
            0.0,
            z,
            0.5 * (marche + 1) as f32,
            [20.0, 1.5],
            0.8,
        );
    }
    let palier_z = -6.0 - 3.0 * 10.0 - 8.5;
    dalle(&mut world, 0.0, palier_z, 5.0, [20.0, 10.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 5.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 1.0);

    let poussee = 9000.0;
    let mut vitesse_verticale_max: f32 = 0.0;
    for _ in 0..(25.0 / TICK) as u32 {
        let z = world.pose(v).expect("pose").translation.z;
        if z < -42.0 {
            break;
        }
        world.apply_impulse(v, Vec3::NEG_Z * poussee * TICK, Vec3::ZERO, false);
        let avant = world.velocity(v).expect("vitesse");
        world.advance(TICK);
        vitesse_verticale_max = vitesse_verticale_max.max(avant.y.abs());
        let p = world.pose(v).expect("pose").translation;
        assert!(
            p.y < 5.0 + hauteur_equilibre() + 2.5,
            "éjecté : {p:?} à {}",
            avant.y
        );
    }
    let fin = world.pose(v).expect("pose").translation;
    assert!(fin.z < -42.0, "bloqué en {fin:?}");
    assert!(fin.x.abs() < 3.0, "dévié : {fin:?}");
    assert!(
        vitesse_verticale_max < 12.0,
        "vitesse verticale {vitesse_verticale_max}"
    );
}

#[test]
fn adr159_d4_la_roue_roule_a_la_vitesse_du_sol() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [40.0, 200.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 100.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 1.0);
    world.apply_impulse(v, Vec3::NEG_Z * MASSE * 10.0, Vec3::ZERO, false);
    avancer(&mut world, 3.0);
    let vitesse = world.velocity(v).expect("vitesse");
    assert!(vitesse.z < -5.0, "il roule : {vitesse:?}");
    assert!(vitesse.x.abs() < 0.1, "tout droit : {vitesse:?}");
    let etat = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0];
    let ecart = etat.spin_speed * RAYON + vitesse.z;
    assert!(
        ecart.abs() < 0.2,
        "roue {} / sol {}",
        etat.spin_speed * RAYON,
        -vitesse.z
    );
}

#[test]
fn r1070_la_glace_laisse_filer_ce_que_la_route_arrete_de_cote() {
    let derive = |friction: f32| {
        let mut world = monde();
        dalle(&mut world, 0.0, 0.0, 0.0, [200.0, 200.0], friction);
        let v = vehicule(
            &mut world,
            Vec3::new(0.0, hauteur_equilibre(), 0.0),
            Quat::IDENTITY,
        );
        avancer(&mut world, 1.0);
        world.apply_impulse(v, Vec3::X * MASSE * 5.0, Vec3::new(0.0, -0.3, 0.0), true);
        avancer(&mut world, 2.0);
        world.pose(v).expect("pose").translation.x
    };
    let route = derive(1.0);
    let glace = derive(0.05);
    assert!(route < 3.0, "route : {route}");
    assert!(glace > 2.0 * route, "glace {glace}, route {route}");
}

#[test]
fn en_pente_il_descend_droit() {
    let mut world = monde();
    // Une pente de 10 degrés : l'avant du véhicule (-Z) regarde vers le haut, il descend en marche arrière.
    let pente = Quat::from_rotation_x(10.0_f32.to_radians());
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            pente,
            &[collider([30.0, 0.5, 200.0], 1000.0, 0.8)],
        )
        .expect("pente");
    let v = vehicule(&mut world, Vec3::new(0.0, 1.0, 0.0), pente);
    avancer(&mut world, 3.0);
    let p = world.pose(v).expect("pose").translation;
    let w = world.velocity(v).expect("vitesse");
    assert!(w.z > 2.0, "il descend : {p:?} {w:?}");
    // Un véhicule à direction droite est neutre : une dérive reste, très faible devant la distance.
    assert!(p.x.abs() < 0.03 * p.z.abs(), "sans dériver : {p:?}");
}

#[test]
fn r1051_le_rayon_ignore_sa_propre_assembly() {
    // Les ancrages sont dans le châssis : un rayon qui le verrait mesurerait zéro, et il sauterait.
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 3.0);
    let etat = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0];
    assert!(etat.on_ground, "{etat:?}");
    assert!((etat.compression - GRAVITE / 30.0).abs() < 0.05, "{etat:?}");
}

#[test]
fn adr159_d3_un_corps_dynamique_sous_la_roue_recoit_la_reaction() {
    // Un plateau sans appui, le véhicule posé dessus : en chute libre seul, il tombe plus vite chargé.
    let chute = |charge: bool| {
        let mut world = monde();
        let plateau = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, 100.0, 0.0),
                Quat::IDENTITY,
                &[collider([3.0, 0.1, 3.0], 100.0, 0.8)],
            )
            .expect("plateau");
        if charge {
            let hauteur = 100.1 + hauteur_equilibre();
            vehicule(&mut world, Vec3::new(0.0, hauteur, 0.0), Quat::IDENTITY);
        }
        avancer(&mut world, 0.5);
        world.pose(plateau).expect("pose").translation.y
    };
    let seul = chute(false);
    let charge = chute(true);
    assert!(charge < seul - 0.05, "chargé {charge}, seul {seul}");
}

/// R-1054 (T-1784) : dans le vide, le véhicule et la plaque qu'il presse ne gagnent ensemble que leur poids. Ce que la plaque ne prend
/// pas de la poussée, parce qu'elle fuit, le véhicule ne le prend pas non plus : il s'élèverait, ou s'en irait, tout seul.
#[test]
fn t1784_une_roue_ne_prend_aucun_elan_sur_ce_qui_lui_cede() {
    let mince = [1.5, 0.02, 2.5];
    for masse in [13.0, 340.0, 4000.0] {
        let mut world = monde();
        // Penchée : la charge et le frottement ont chacun leur part de travers.
        let penchee = Quat::from_rotation_z(0.1);
        let plaque = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::ZERO,
                penchee,
                &[collider(
                    mince,
                    masse / (8.0 * mince[0] * mince[1] * mince[2]),
                    0.8,
                )],
            )
            .expect("plaque");
        let engin = vehicule(
            &mut world,
            Vec3::new(0.0, hauteur_equilibre(), 0.0),
            Quat::IDENTITY,
        );
        let pas = 12;
        let mut pressee = false;
        for _ in 0..pas {
            world.advance(TICK);
            pressee |= world
                .vehicle_wheels(ASSEMBLY)
                .expect("roues")
                .iter()
                .any(|w| w.load > 0.0);
        }
        assert!(pressee, "{masse} kg : rien n'a pressé la plaque");
        let vitesse = |corps| world.velocity(corps).expect("vitesse");
        let elan = vitesse(engin) * MASSE + vitesse(plaque) * masse;
        let poids = Vec3::NEG_Y * (9.81 * (MASSE + masse) * TICK * pas as f32);
        let ecart = elan - poids;
        println!(
            "{masse} kg : {ecart:?} N·s de trop, pour {} de poids",
            poids.length()
        );
        assert!(
            ecart.length() < 0.005 * poids.length(),
            "{masse} kg : la paire gagne {ecart:?} N·s toute seule"
        );
    }
}

/// Un plateau dynamique posé sur une dalle : il glisse et porte, et s'endort seul.
fn plateau_pose(world: &mut PhysicsWorld) -> BodyId {
    dalle(world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let plateau = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.1, 0.0),
            Quat::IDENTITY,
            &[collider([3.0, 0.1, 3.0], 100.0, 0.8)],
        )
        .expect("plateau");
    avancer(world, 3.0);
    assert_eq!(world.is_sleeping(plateau), Some(true), "posé, il dort");
    plateau
}

#[test]
fn t1712_un_vehicule_qui_arrive_reveille_le_corps_endormi_sous_ses_roues() {
    // Ses roues ne touchent rien pour Rapier : ce sont des rayons. Un contact, lui, aurait réveillé le plateau.
    let mut world = monde();
    let plateau = plateau_pose(&mut world);
    let hauteur = 0.2 + hauteur_equilibre();
    vehicule(
        &mut world,
        Vec3::new(0.0, hauteur + 0.05, 0.0),
        Quat::IDENTITY,
    );
    let mut reveille = false;
    for _ in 0..60 {
        avancer(&mut world, 1.0 / 60.0);
        reveille |= world.is_sleeping(plateau) == Some(false);
    }
    assert!(reveille, "le véhicule lui est tombé dessus");
}

#[test]
fn t1712_une_roue_ne_donne_aucune_vitesse_a_un_corps_qui_dort() {
    // Posée sur un corps endormi, une poussée s'y accumulait en vitesse : il la rendait d'un coup à son réveil, et chaque
    // contact la relisait comme un choc.
    let mut world = monde();
    let plateau = plateau_pose(&mut world);
    let hauteur = 0.2 + hauteur_equilibre();
    let v = vehicule(&mut world, Vec3::new(0.0, hauteur, 0.0), Quat::IDENTITY);
    let mut endormi = 0;
    for _ in 0..480 {
        avancer(&mut world, 1.0 / 60.0);
        if world.is_sleeping(plateau) == Some(true) {
            endormi += 1;
            assert_eq!(world.velocity(plateau), Some(Vec3::ZERO), "il dort");
        }
    }
    assert!(endormi > 0, "le plateau dort sous le véhicule posé");
    assert_eq!(world.is_sleeping(v), Some(true), "le véhicule aussi");
}

#[test]
fn adr159_un_corps_retire_emporte_son_vehicule() {
    let mut world = monde();
    let v = vehicule(&mut world, Vec3::new(0.0, 5.0, 0.0), Quat::IDENTITY);
    assert!(world.vehicle_wheels(ASSEMBLY).is_some());
    world.remove_body(v);
    assert!(world.vehicle_wheels(ASSEMBLY).is_none());
    avancer(&mut world, 0.1);
}

#[test]
fn adr159_d3_une_tuile_qui_change_sous_un_vehicule_endormi_le_reveille() {
    let mut world = monde();
    let sol = dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 6.0);
    assert_eq!(world.is_sleeping(v), Some(true));

    // Loin : il dort toujours.
    world.wake_vehicles_near(Vec3::new(100.0, -1.0, 100.0), Vec3::new(116.0, 15.0, 116.0));
    assert_eq!(world.is_sleeping(v), Some(true));

    world.remove_body(sol);
    world.wake_vehicles_near(Vec3::new(-8.0, -8.0, -8.0), Vec3::new(8.0, 8.0, 8.0));
    avancer(&mut world, 1.0);
    let y = world.pose(v).expect("pose").translation.y;
    assert!(y < hauteur_equilibre() - 2.0, "il tombe : {y}");
    let etat = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0];
    assert!(!etat.on_ground);
}

#[test]
fn adr159_les_overlays_tracent_rayons_roues_et_suspensions() {
    use ax_math::{DVec3, FloatingOrigin};
    use ax_model::dm::debug::{debug_frame, overlay};

    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 0.5);
    let origine = FloatingOrigin::new(DVec3::ZERO);
    let plages = world.debug_drafts(
        &origine,
        DVec3::ZERO,
        overlay::RAYCASTS | overlay::WHEELS | overlay::SUSPENSION,
    );
    let segments = |bit: u64| {
        let plage = plages
            .iter()
            .find(|plage| plage.overlay == overlay::rank(bit))
            .expect("une plage");
        assert_eq!(plage.frame, debug_frame::ORIGIN);
        assert_eq!(plage.handle, ASSEMBLY);
        plage.segments.clone()
    };
    assert_eq!(segments(overlay::RAYCASTS).len(), 4, "un rayon par roue");
    assert_eq!(segments(overlay::SUSPENSION).len(), 4);
    assert_eq!(
        segments(overlay::WHEELS).len(),
        4 * 16,
        "seize traits par cercle"
    );
    let rayon = segments(overlay::RAYCASTS)[0];
    assert!(rayon.b[1].abs() < 0.01, "le rayon finit au sol : {rayon:?}");
    assert!(world
        .debug_drafts(&origine, DVec3::ZERO, overlay::COLLIDERS)
        .iter()
        .all(|p| p.overlay != overlay::rank(overlay::RAYCASTS)));
}

#[test]
fn adr207_un_rebasage_garde_les_rayons_des_roues_ou_ils_sont_dans_le_monde() {
    // ADR-207 tranche 1, preuve (c), la roue : l'ancrage et le bout du rayon de chaque roue sont en local et se lisent
    // entre deux ticks (`vehicle_wheels`, overlay `raycasts`). Un rebasage les translate avec le reste : relus au
    // monde juste après, ils n'ont pas bougé, et le véhicule reste posé où il était.
    use ax_math::DVec3;
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let chassis = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 0.5);
    let au_monde = |world: &PhysicsWorld| -> Vec<(DVec3, DVec3)> {
        let origine = world.origin();
        world
            .vehicle_wheels(ASSEMBLY)
            .expect("des roues")
            .iter()
            .map(|roue| (origine.to_world(roue.anchor), origine.to_world(roue.reach)))
            .collect()
    };
    let avant = au_monde(&world);
    let hauteur = |world: &PhysicsWorld| {
        world
            .origin()
            .to_world(world.pose(chassis).expect("châssis").translation)
            .y
    };
    let hauteur_avant = hauteur(&world);

    // Une origine près du véhicule, comme la règle la choisit : loin de lui, le pas du `f32` grossit et la suspension
    // ne se repose plus au millimètre (relevé le 2026-12-13 avec une origine à 4 600 blocs).
    world
        .rebase(DVec3::new(-16.0, 16.0, 32.0))
        .expect("rebasage");

    for (rang, ((ancrage, bout), (ancrage_avant, bout_avant))) in
        au_monde(&world).into_iter().zip(avant).enumerate()
    {
        assert!(
            (ancrage - ancrage_avant).length() < 1.2e-4 && (bout - bout_avant).length() < 1.2e-4,
            "roue {rang} : ancrage {ancrage_avant} → {ancrage}, bout {bout_avant} → {bout}"
        );
    }
    avancer(&mut world, 0.5);
    // Le jumeau sans rebasage : le véhicule finit de se poser pendant ce temps, des deux côtés.
    let mut jumeau = monde();
    dalle(&mut jumeau, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let chassis_jumeau = vehicule(
        &mut jumeau,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut jumeau, 1.0);
    let hauteur_jumeau = f64::from(jumeau.pose(chassis_jumeau).expect("châssis").translation.y);
    let hauteur_apres = hauteur(&world);
    assert!(
        (hauteur_apres - hauteur_jumeau).abs() < 1.0e-3,
        "posé comme son jumeau : {hauteur_jumeau} → {hauteur_apres} (avant le rebasage : {hauteur_avant})"
    );
}

#[test]
fn adr159_d9_au_repos_la_compression_publiee_est_nulle() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    vehicule(&mut world, Vec3::new(0.0, 1.2, 0.0), Quat::IDENTITY);
    let mut dernier = Vec::new();
    for _ in 0..40 {
        avancer(&mut world, 0.05);
        let lu = world.wheel_reports();
        if !lu.is_empty() {
            dernier = lu;
        }
    }
    assert_eq!(dernier.len(), 4);
    for roue in &dernier {
        assert_ne!(roue.flags & wheel_report_flags::ON_GROUND, 0, "{roue:?}");
        assert!(roue.compression.abs() < 0.05, "{roue:?}");
        assert_eq!(roue.steer_angle, 0.0, "{roue:?}");
    }
    // La valeur publiée retranche bien l'équilibre : la compression brute, elle, n'est pas nulle.
    let brute = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0].compression;
    assert!(brute > 0.1, "compression brute {brute}");
}

#[test]
fn adr159_d9_un_vehicule_endormi_ne_rapporte_plus_ses_roues() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    vehicule(&mut world, Vec3::new(0.0, 1.2, 0.0), Quat::IDENTITY);
    assert_eq!(world.wheel_reports().len(), 4, "éveillé au départ");
    avancer(&mut world, 12.0);
    assert!(world.wheel_reports().is_empty(), "endormi, il se tait");
}

// --- Tranche 3 : moteur, direction, freins, aérodynamique, conducteur. ---

/// Une berline : l'avant braque, l'arrière entraîne et porte le frein à main ; boîte automatique à
/// six rapports et marche arrière, les valeurs des exemples de 12.5 et 12.6.
fn berline() -> VehicleDesc {
    let mut d = description(4);
    d.flags = vehicle_flags::POWERTRAIN;
    d.transmission = TransmissionDesc {
        kind: transmission_kind::AUTOMATIC,
        final_drive: 3.7,
        shift_time: 0.25,
        auto_shift_up_rpm: 6200.0,
        auto_shift_down_rpm: 2200.0,
        efficiency: 0.92,
    };
    d.torque_curve = vec![
        [0.0, 0.0],
        [1000.0, 180.0],
        [3000.0, 260.0],
        [5500.0, 240.0],
        [7000.0, 180.0],
    ];
    d.gears = vec![-3.2, 0.0, 3.5, 2.1, 1.4, 1.0, 0.8];
    for (rang, roue) in d.wheels.iter_mut().enumerate() {
        roue.flags = if rang < 2 {
            wheel_flags::STEERED
        } else {
            wheel_flags::DRIVEN | wheel_flags::HANDBRAKE
        };
    }
    d
}

fn entree(throttle: f32, brake: f32, steer: f32) -> VehicleInput {
    VehicleInput {
        throttle,
        brake,
        steer,
        ..VehicleInput::NONE
    }
}

/// Le conducteur, assis, commande `e`.
fn conduire(world: &mut PhysicsWorld, e: VehicleInput) {
    assert_eq!(
        world.set_vehicle_input(ASSEMBLY, &e, true),
        Some(false),
        "un véhicule, une entrée finie"
    );
}

/// Une berline posée sur un sol plat de `demi` blocs de demi-côté et d'adhérence `friction`, au repos.
fn sur_le_plat(desc: VehicleDesc, demi: [f32; 2], friction: f32) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, demi, friction);
    let v = poser(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
        desc,
        &QUATRE,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    (world, v)
}

/// La vitesse vers l'avant d'un véhicule posé sans rotation : vers -Z.
fn vers_l_avant(world: &PhysicsWorld, v: BodyId) -> f32 {
    -world.velocity(v).expect("vitesse").z
}

/// Le cap, en radians : l'angle de l'avant (-Z) autour de +Y, positif à gauche.
fn cap(world: &PhysicsWorld, v: BodyId) -> f32 {
    let avant = world.pose(v).expect("pose").rotation * Vec3::NEG_Z;
    (-avant.x).atan2(-avant.z)
}

/// Une boîte directe et un moteur dont le couple ne s'annule pas à l'arrêt, comme un moteur électrique,
/// et une traînée qui plafonne la vitesse sous le régime maximal.
fn electrique() -> VehicleDesc {
    let mut d = berline();
    d.transmission.kind = transmission_kind::DIRECT;
    d.transmission.final_drive = 8.0;
    d.transmission.efficiency = 0.95;
    d.engine.max_rpm = 9000.0;
    d.torque_curve = vec![[0.0, 300.0], [3000.0, 300.0], [9000.0, 100.0]];
    d.aero.drag_coefficient = 1.0;
    d.aero.frontal_area = 2.0;
    d
}

// T-1769 (R-2293, ADR-159 D6) : la même chose sur des roues. Sur la glace, la berline à pleins gaz garde sa première, le moteur
// pousse à chaque sous-pas ; sur la route, elle monte ses rapports comme avant.
#[test]
fn t1769_des_roues_qui_patinent_ne_font_pas_hesiter_la_boite() {
    let (mut world, v) = sur_le_plat(berline(), [40.0, 2500.0], 0.05);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    let mut pousse = 0;
    for _ in 0..240 {
        world.advance(TICK);
        let rapport = world.vehicle_reports()[0];
        assert_eq!(
            rapport.gear,
            1,
            "la première, à {} m/s",
            vers_l_avant(&world, v)
        );
        pousse += u32::from(rapport.load > 0.0);
    }
    assert_eq!(pousse, 240, "sous-pas où le moteur pousse, sur 240");
    let (mut world, _) = sur_le_plat(berline(), [40.0, 2500.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 12.0);
    assert!(world.vehicle_reports()[0].gear >= 3);
}

// T-1769 encore : là où aucun sol ne se lit, rien ne patine. Des roues en l'air et l'arbre d'un propulseur sans roue motrice
// montent leurs rapports à leur propre régime.
#[test]
fn t1769_sans_sol_la_boite_monte_au_regime_de_ses_roues_ou_de_son_arbre() {
    let mut world = monde();
    poser(
        &mut world,
        Vec3::new(0.0, 300.0, 0.0),
        Quat::IDENTITY,
        berline(),
        &QUATRE,
    );
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 3.0);
    assert!(world.vehicle_reports()[0].gear >= 2, "les roues en l'air");

    let mut d = moteur_a_ventilateur();
    d.transmission.kind = transmission_kind::AUTOMATIC;
    d.transmission.auto_shift_up_rpm = 3000.0;
    d.transmission.auto_shift_down_rpm = 1000.0;
    d.gears = vec![-1.0, 0.0, 1.5, 1.0];
    let mut world = monde();
    poser_sans_roue(&mut world, d, 0.5);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 5.0);
    assert_eq!(world.vehicle_reports()[0].gear, 2, "l'arbre seul");
}

/// La vitesse où la poussée du moteur de [`electrique`] égale sa traînée, roues sans glissement.
fn vitesse_plafond(d: &VehicleDesc) -> f32 {
    let couple = |rpm: f32| {
        let c = &d.torque_curve;
        if rpm <= c[1][0] {
            c[0][1]
        } else {
            c[1][1] + (c[2][1] - c[1][1]) * (rpm - c[1][0]) / (c[2][0] - c[1][0])
        }
    };
    let ecart = |v: f32| {
        let rpm = v / RAYON * d.transmission.final_drive * 60.0 / std::f32::consts::TAU;
        let poussee = couple(rpm) * d.transmission.final_drive * d.transmission.efficiency / RAYON;
        poussee - 0.5 * 1.225 * d.aero.drag_coefficient * d.aero.frontal_area * v * v
    };
    let (mut bas, mut haut) = (0.0f32, 200.0f32);
    for _ in 0..60 {
        let milieu = 0.5 * (bas + haut);
        if ecart(milieu) > 0.0 {
            bas = milieu;
        } else {
            haut = milieu;
        }
    }
    bas
}

#[test]
fn t321_l_acceleration_est_croissante_monotone_et_plafonnee() {
    let d = electrique();
    let plafond = vitesse_plafond(&d);
    let regime_max =
        d.engine.max_rpm * std::f32::consts::TAU / 60.0 / d.transmission.final_drive * RAYON;
    assert!(
        plafond < 0.95 * regime_max,
        "la traînée plafonne avant le régime maximal"
    );
    let (mut world, v) = sur_le_plat(d, [40.0, 2500.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    let mut precedente = vers_l_avant(&world, v);
    let mut a_10_s = 0.0;
    let mut a_40_s = 0.0;
    for tick in 1..=(50.0 / TICK) as u32 {
        world.advance(TICK);
        let vitesse = vers_l_avant(&world, v);
        assert!(
            vitesse >= precedente - 1e-3,
            "vitesse décroissante à {} s : {precedente} puis {vitesse}",
            tick as f32 * TICK
        );
        precedente = vitesse;
        if tick == (10.0 / TICK) as u32 {
            a_10_s = vitesse;
        }
        if tick == (40.0 / TICK) as u32 {
            a_40_s = vitesse;
        }
    }
    assert!(a_10_s > 0.5 * plafond, "croissante : {a_10_s} à 10 s");
    assert!(
        (precedente - a_40_s).abs() < 0.01 * plafond,
        "plafonnée : {a_40_s} à 40 s, {precedente} à 50 s"
    );
    assert!(
        (precedente - plafond).abs() < 0.03 * plafond,
        "au plafond de la traînée : {precedente} au lieu de {plafond}"
    );
    let p = world.pose(v).expect("pose").translation;
    assert!(p.x.abs() < 0.01 * p.z.abs(), "tout droit : {p:?}");
}

#[test]
fn adr167_un_couple_regle_accelere_plus_et_la_base_le_rend() {
    // D6 : le couple effectif met la courbe à l'échelle, véhicule en marche ; le réglage de base rend le véhicule
    // d'origine, au bit près de ce qu'il fait sans réglage.
    let vitesse_apres = |reglage: Option<ax_vehicle::tuning::Tuning>| {
        let (mut world, v) = sur_le_plat(electrique(), [40.0, 2500.0], 1.0);
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        avancer(&mut world, 1.0);
        if let Some(reglage) = reglage {
            assert_eq!(world.set_vehicle_tuning(ASSEMBLY, &reglage), Some(()));
        }
        avancer(&mut world, 2.0);
        vers_l_avant(&world, v)
    };
    let base = vitesse_apres(None);
    let regle = vitesse_apres(Some(ax_vehicle::tuning::Tuning {
        torque: 450.0,
        ..ax_vehicle::tuning::Tuning::base()
    }));
    assert!(
        regle > base * 1.15,
        "le couple ×1,5 accélère plus : {regle} m/s contre {base} m/s"
    );
    let rendu = vitesse_apres(Some(ax_vehicle::tuning::Tuning::base()));
    assert_eq!(
        rendu.to_bits(),
        base.to_bits(),
        "la base rend le véhicule d'origine"
    );
    assert_eq!(
        monde().set_vehicle_tuning(ASSEMBLY, &ax_vehicle::tuning::Tuning::base()),
        None,
        "sans véhicule, rien"
    );
}

#[test]
fn r1082_sans_moteur_le_couple_des_roues_fait_avancer_le_vehicule() {
    // ADR-167 D9 : sans powertrain, le couple qu'un contrôleur pose sur chaque roue est tout son couple. Il vaut
    // jusqu'au suivant ; une liste vide le retire ; une liste d'une autre longueur que les roues est refusée.
    let (mut world, v) = sur_le_plat(description(4), [40.0, 2500.0], 1.0);
    assert_eq!(
        world.set_wheel_torques(ASSEMBLY, &[0.0, 0.0, 300.0, 300.0]),
        Some(())
    );
    avancer(&mut world, 2.0);
    let lance = vers_l_avant(&world, v);
    assert!(
        lance > 1.0,
        "les roues arrière poussent le véhicule : {lance} m/s"
    );
    assert_eq!(
        world.set_wheel_torques(ASSEMBLY, &[300.0, 300.0]),
        None,
        "deux couples pour quatre roues"
    );
    assert_eq!(world.set_wheel_torques(ASSEMBLY, &[]), Some(()));
    // Les roues qui patinaient rendent d'abord leur inertie en rattrapant le sol ; ensuite, plus rien ne pousse.
    avancer(&mut world, 0.5);
    let rattrape = vers_l_avant(&world, v);
    avancer(&mut world, 1.0);
    let libre = vers_l_avant(&world, v);
    assert!(
        libre <= rattrape + 1e-3,
        "sans couple, il n'accélère plus : {libre} m/s après {rattrape} m/s"
    );
    assert_eq!(
        monde().set_wheel_torques(ASSEMBLY, &[]),
        None,
        "sans véhicule, rien"
    );
}

#[test]
fn r1082_le_couple_des_roues_s_ajoute_au_moteur() {
    // ADR-167 D9 : avec un motopropulseur, le couple d'une roue s'ajoute à sa part de l'arbre ; un couple nul rend le
    // véhicule d'origine, au bit près.
    let vitesse = |couple: Option<f32>| {
        let (mut world, v) = sur_le_plat(electrique(), [40.0, 2500.0], 1.0);
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        if let Some(couple) = couple {
            assert_eq!(
                world.set_wheel_torques(ASSEMBLY, &[0.0, 0.0, couple, couple]),
                Some(())
            );
        }
        avancer(&mut world, 2.0);
        vers_l_avant(&world, v)
    };
    let base = vitesse(None);
    let pousse = vitesse(Some(600.0));
    assert!(
        pousse > base * 1.1,
        "le couple des roues s'ajoute : {pousse} m/s contre {base} m/s"
    );
    assert_eq!(
        vitesse(Some(0.0)).to_bits(),
        base.to_bits(),
        "un couple nul ne change rien"
    );
}

#[test]
fn adr167_la_masse_se_met_a_l_echelle_de_son_origine_centre_garde() {
    // D6, CAP-34 : masse et inertie multipliées, centre de masse gardé ; chaque réglage repart de l'origine.
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [10.0, 10.0], 1.0);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    let masse = world.body_mass(v).expect("masse");
    let centre = world.body_center_of_mass(v).expect("centre");
    world.scale_body_mass(v, 2.0);
    assert!((world.body_mass(v).expect("masse") - 2.0 * masse).abs() < 1e-2 * masse);
    assert!((world.body_center_of_mass(v).expect("centre") - centre).length() < 1e-4);
    world.scale_body_mass(v, 0.5);
    assert!(
        (world.body_mass(v).expect("masse") - 0.5 * masse).abs() < 1e-2 * masse,
        "0,5 de l'origine, pas de la masse doublée"
    );
    world.scale_body_mass(v, 1.0);
    assert!((world.body_mass(v).expect("masse") - masse).abs() < 1e-3 * masse);
    world.scale_body_mass(v, f32::NAN);
    world.scale_body_mass(v, 0.0);
    assert!(
        (world.body_mass(v).expect("masse") - masse).abs() < 1e-3 * masse,
        "un facteur non positif ou non fini ne change rien"
    );
}

/// Une charge de `masse` kg, pavé de 1 × 0,4 × 1 bloc centré en `centre` du châssis.
fn charge(masse: f32, centre: Vec3) -> BodyLoad {
    BodyLoad {
        mass: masse,
        center: centre,
        rotation: Quat::IDENTITY,
        size: Vec3::new(1.0, 0.4, 1.0),
    }
}

/// La compression moyenne des roues avant et celle des roues arrière.
fn compressions(world: &PhysicsWorld) -> (f32, f32) {
    let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
    (
        (roues[0].compression + roues[1].compression) / 2.0,
        (roues[2].compression + roues[3].compression) / 2.0,
    )
}

#[test]
fn adr217_d8_une_charge_enfonce_la_suspension_et_change_l_assiette() {
    // D8, Q4 : la masse de référence des ressorts est celle du corps à vide. 600 kg sur l'arrière d'un châssis de
    // 1 200 kg : il descend, l'arrière plus que l'avant, et ne dérive pas. R-1060 garde la raideur du véhicule à vide ;
    // chargé, la compression moyenne tend vers g (M + L) / (k M) = 0,49 (0,484 mesuré). Témoin : avec la masse de
    // référence du corps chargé, elle restait 0,307, celle à vide (vu le 2026-12-17).
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 3.0);
    let vide = world.pose(v).expect("pose").translation;
    let (avant_vide, arriere_vide) = compressions(&world);
    assert!(world.set_body_loads(v, &[charge(600.0, Vec3::new(0.0, 0.2, 1.2))]));
    assert_eq!(
        world.is_sleeping(v),
        Some(false),
        "la charge réveille le corps"
    );
    avancer(&mut world, 4.0);
    let charge_ = world.pose(v).expect("pose").translation;
    let (avant, arriere) = compressions(&world);
    let attendue = GRAVITE * (MASSE + 600.0) / (30.0 * MASSE);
    assert!(
        ((avant + arriere) / 2.0 - attendue).abs() < 0.02,
        "compression moyenne {} au lieu de {attendue} ({avant_vide}, {arriere_vide} à vide)",
        (avant + arriere) / 2.0
    );
    assert!(
        vide.y - charge_.y > 0.03,
        "il s'enfonce : {} -> {}",
        vide.y,
        charge_.y
    );
    assert!(
        arriere - avant > 0.05 && (arriere_vide - avant_vide).abs() < 0.01,
        "l'arrière chargé s'enfonce plus : avant {avant}, arrière {arriere}"
    );
    assert!(
        charge_.x.abs() < 1e-3 && (charge_.z - vide.z).abs() < 0.01,
        "dérive {vide:?} -> {charge_:?}"
    );
    let avant_retrait = world.pose(v).expect("pose").translation;
    avancer(&mut world, 2.0);
    assert!(
        (world.pose(v).expect("pose").translation.y - avant_retrait.y).abs() < 0.005,
        "chargé, il tient sa hauteur sans s'enfoncer davantage"
    );
    assert!(world.set_body_loads(v, &[]));
    avancer(&mut world, 4.0);
    let rendu = world.pose(v).expect("pose").translation;
    assert!(
        (rendu.y - vide.y).abs() < 0.01,
        "déchargé, il remonte : {} au lieu de {}",
        rendu.y,
        vide.y
    );
}

#[test]
fn adr217_d7_niveau_zero_rend_la_masse_au_bit_pres_et_les_appels_ne_s_accumulent_pas() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [10.0, 10.0], 1.0);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    let masse = world.body_mass(v).expect("masse");
    let centre = world.body_center_of_mass(v).expect("centre");
    assert!(world.set_body_loads(v, &[charge(0.0, Vec3::ZERO)]));
    assert_eq!(
        world.body_mass(v).map(f32::to_bits),
        Some(masse.to_bits()),
        "une charge nulle sur un corps sans charge ne le touche pas"
    );
    for _ in 0..3 {
        world.set_body_loads(v, &[charge(400.0, Vec3::new(0.0, 0.0, 1.0))]);
    }
    let chargee = world.body_mass(v).expect("masse");
    assert!(
        (chargee - (masse + 400.0)).abs() < 1e-2,
        "{chargee} : pas d'accumulation"
    );
    let recul = world.body_center_of_mass(v).expect("centre").z - centre.z;
    assert!(
        (recul - 400.0 / (masse + 400.0)).abs() < 1e-4,
        "le centre de masse recule vers la charge : {recul}"
    );
    world.set_body_loads(v, &[charge(0.0, Vec3::new(0.0, 0.0, 1.0))]);
    assert_eq!(
        world.body_mass(v).map(f32::to_bits),
        Some(masse.to_bits()),
        "niveau 0 : la masse au bit près"
    );
    assert_eq!(world.body_center_of_mass(v), Some(centre), "et son centre");
}

#[test]
fn adr217_d7_la_charge_se_compose_apres_mass() {
    // Ordre : masse de la definition, puis `mass`, puis les charges ; la suspension se rapporte à la masse réglée.
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [10.0, 10.0], 1.0);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    let masse = world.body_mass(v).expect("masse");
    world.set_body_loads(v, &[charge(500.0, Vec3::ZERO)]);
    world.scale_body_mass(v, 2.0);
    assert!((world.body_mass(v).expect("masse") - (2.0 * masse + 500.0)).abs() < 0.1);
    assert!((world.body_unloaded_mass(v).expect("masse") - 2.0 * masse).abs() < 0.1);
    world.scale_body_mass(v, 1.0);
    assert!((world.body_mass(v).expect("masse") - (masse + 500.0)).abs() < 0.1);
    world.set_body_loads(v, &[]);
    assert!((world.body_mass(v).expect("masse") - masse).abs() < 0.1);
    assert_eq!(
        world.body_unloaded_mass(v).map(f32::to_bits),
        world.body_mass(v).map(f32::to_bits),
        "sans charge, la masse de référence est la masse du corps"
    );
}

/// Lance une berline à 20 m/s puis freine à fond jusqu'à l'arrêt ; rend la vitesse au début du
/// freinage et la distance parcourue.
fn freiner(desc: VehicleDesc, friction: f32) -> (f32, f32) {
    let (mut world, v) = sur_le_plat(desc, [40.0, 400.0], friction);
    world.apply_impulse(v, Vec3::NEG_Z * MASSE * 20.0, Vec3::ZERO, false);
    world.advance(TICK);
    let depart = world.pose(v).expect("pose").translation.z;
    let vitesse = vers_l_avant(&world, v);
    conduire(&mut world, entree(0.0, 1.0, 0.0));
    for _ in 0..(10.0 / TICK) as u32 {
        world.advance(TICK);
        if vers_l_avant(&world, v) < 0.05 {
            break;
        }
    }
    assert!(vers_l_avant(&world, v) < 0.05, "arrêté");
    (vitesse, depart - world.pose(v).expect("pose").translation.z)
}

/// Une berline sur un champ de hauteurs plat à deux cellules, l'une à gauche de l'autre, d'adhérences `gauche` et
/// `droite`, freinée à fond depuis 20 m/s pendant une seconde : son cap, positif à gauche.
fn cap_apres_freinage_sur_deux_sols(gauche: f32, droite: f32) -> f32 {
    cap_apres_freinage(contact(gauche), contact(droite), 0.0, 0.0)
}

/// Le même essai avec les matériaux des deux cellules, sur une route mouillée de `mouille`, les pneus usés de `usure`.
fn cap_apres_freinage(
    gauche: ContactMaterial,
    droite: ContactMaterial,
    mouille: f32,
    usure: f32,
) -> f32 {
    let mut world = monde();
    let sol = world
        .add_assembly(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Heightfield {
                    rows: 2,
                    cols: 3,
                    heights: vec![0.0; 6],
                    scale: [80.0, 1.0, 800.0],
                },
                density: 1.0,
                material: contact(1.0),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("champ");
    let cellules = CellMaterials::new(2, [80.0, 800.0], vec![gauche, droite]);
    world.set_cell_materials(sol, cellules.expect("cellules"));
    let v = poser(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
        berline(),
        &QUATRE,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    assert!(world.set_vehicle_wet(ASSEMBLY, mouille));
    for roue in 0..QUATRE.len() {
        assert!(world.set_wheel_wear(ASSEMBLY, roue, usure));
    }
    world.apply_impulse(v, Vec3::NEG_Z * MASSE * 20.0, Vec3::ZERO, false);
    world.advance(TICK);
    conduire(&mut world, entree(0.0, 1.0, 0.0));
    avancer(&mut world, 1.0);
    cap(&world, v)
}

#[test]
fn adr180_la_roue_lit_le_materiau_de_la_cellule_qu_elle_touche() {
    let egal = cap_apres_freinage_sur_deux_sols(1.0, 1.0);
    // Freiné plus fort d'un côté, le véhicule tourne vers lui.
    let droite = cap_apres_freinage_sur_deux_sols(0.2, 1.0);
    let gauche = cap_apres_freinage_sur_deux_sols(1.0, 0.2);
    assert!(egal.abs() < 0.02, "sol égal : {egal} rad");
    assert!(droite < -0.1, "adhérent à droite : {droite} rad");
    assert!(gauche > 0.1, "adhérent à gauche : {gauche} rad");
}

#[test]
fn adr180_le_mouille_et_l_usure_s_appliquent_au_materiau_de_la_cellule() {
    // Même adhérence au sec des deux côtés ; mouillée, la cellule de gauche n'en garde qu'un cinquième.
    let glissante = ContactMaterial {
        wet: 0.2,
        ..contact(1.0)
    };
    let sec = cap_apres_freinage(glissante, contact(1.0), 0.0, 0.0);
    let mouille = cap_apres_freinage(glissante, contact(1.0), 1.0, 0.0);
    let use_et_mouille = cap_apres_freinage(glissante, contact(1.0), 1.0, 1.0);
    assert!(sec.abs() < 0.02, "au sec : {sec} rad");
    assert!(mouille < -0.1, "mouillé, adhérent à droite : {mouille} rad");
    assert!(
        use_et_mouille < -0.1,
        "mouillé et usé, adhérent à droite : {use_et_mouille} rad"
    );
}

#[test]
fn t322_la_distance_d_arret_est_reproductible_et_coherente_avec_le_freinage() {
    let (vitesse, distance) = freiner(berline(), 1.0);
    let (vitesse_bis, distance_bis) = freiner(berline(), 1.0);
    assert_eq!(
        (vitesse.to_bits(), distance.to_bits()),
        (vitesse_bis.to_bits(), distance_bis.to_bits()),
        "reproductible au bit près"
    );
    // Freins plus forts que l'adhérence : les roues bloquent, et le pneu freine entre son pic et sa
    // queue (tail_value 0,75). Calcul, pas une mesure : v² / (2 µ g).
    let au_pic = vitesse * vitesse / (2.0 * GRAVITE);
    let a_la_queue = vitesse * vitesse / (2.0 * 0.75 * GRAVITE);
    assert!(
        distance > au_pic && distance < 1.05 * a_la_queue,
        "{distance} m à {vitesse} m/s, attendu entre {au_pic} et {a_la_queue}"
    );
    let (_, sur_la_glace) = freiner(berline(), 0.3);
    assert!(
        sur_la_glace > 2.5 * distance,
        "R-1070 : {sur_la_glace} contre {distance}"
    );
}

/// Le cercle des moindres carrés de points `(x, z)` : son centre et son rayon (méthode de Kåsa).
fn cercle(points: &[(f64, f64)]) -> (f64, f64, f64) {
    let n = points.len() as f64;
    let (mx, mz) = points
        .iter()
        .fold((0.0, 0.0), |(a, b), (x, z)| (a + x / n, b + z / n));
    let (mut suu, mut svv, mut suv, mut suuu, mut svvv, mut suvv, mut svuu) =
        (0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
    for (x, z) in points {
        let (u, v) = (x - mx, z - mz);
        suu += u * u;
        svv += v * v;
        suv += u * v;
        suuu += u * u * u;
        svvv += v * v * v;
        suvv += u * v * v;
        svuu += v * u * u;
    }
    let (b1, b2) = (0.5 * (suuu + suvv), 0.5 * (svvv + svuu));
    let det = suu * svv - suv * suv;
    let uc = (b1 * svv - b2 * suv) / det;
    let vc = (suu * b2 - suv * b1) / det;
    let rayon = (uc * uc + vc * vc + (suu + svv) / n).sqrt();
    (mx + uc, mz + vc, rayon)
}

#[test]
fn t323_le_rayon_du_virage_suit_l_angle_et_l_empattement() {
    let mut d = berline();
    d.steering.speed_sensitivity = 0.0;
    let (mut world, v) = sur_le_plat(d, [200.0, 200.0], 1.0);
    let mut points = Vec::new();
    for tick in 0..(30.0 / TICK) as u32 {
        // Une allure lente et tenue : le pneu glisse peu, la géométrie l'emporte.
        let vitesse = world.velocity(v).expect("vitesse").length();
        let gaz = ((3.0 - vitesse) * 0.3).clamp(0.0, 0.3);
        conduire(&mut world, entree(gaz, 0.0, 0.5));
        world.advance(TICK);
        if tick as f32 * TICK > 10.0 {
            let p = world.pose(v).expect("pose").translation;
            points.push((f64::from(p.x), f64::from(p.z)));
        }
    }
    let (cx, _, rayon) = cercle(&points);
    // Calcul : le centre du virage est sur l'essieu arrière, à L / tan δ ; le centre de masse, à
    // 1,4 m devant cet essieu, décrit un cercle de rayon √((L / tan δ)² + 1,4²).
    let angle = 0.5 * 0.61f64;
    let empattement = 2.8f64;
    let attendu = ((empattement / angle.tan()).powi(2) + 1.4 * 1.4).sqrt();
    assert!(
        (rayon - attendu).abs() < 0.1 * attendu,
        "rayon {rayon} au lieu de {attendu}"
    );
    assert!(cx > 0.0, "à droite : centre en x = {cx}");
}

#[test]
fn adr159_d7_braquer_a_droite_tourne_a_droite() {
    let (mut world, v) = sur_le_plat(berline(), [200.0, 200.0], 1.0);
    conduire(&mut world, entree(0.3, 0.0, 1.0));
    avancer(&mut world, 3.0);
    let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
    assert!(roues[0].steer_angle > 0.1 && roues[1].steer_angle > roues[0].steer_angle);
    assert_eq!(roues[2].steer_angle, 0.0, "l'arrière ne braque pas");
    assert!(
        world.angular_velocity(v).expect("lacet").y < -0.1,
        "rotation horaire vue de dessus"
    );
    assert!(cap(&world, v) < -0.3, "cap {}", cap(&world, v));
    assert!(world.pose(v).expect("pose").translation.x > 0.5);
}

/// Une berline qui accélère de -Z sur une route de friction 1, à travers une plaque de glace de
/// `z = -30` à `z = -50`. Rend le glissement des roues motrices relevé à chaque tick, avec la position.
fn traverser_la_glace(desc: VehicleDesc, gaz: f32) -> Vec<(f32, f32)> {
    let mut world = monde();
    dalle(&mut world, 0.0, -5.0, 0.0, [20.0, 25.0], 1.0);
    dalle(&mut world, 0.0, -40.0, 0.0, [20.0, 10.0], 0.05);
    dalle(&mut world, 0.0, -150.0, 0.0, [20.0, 100.0], 1.0);
    let v = poser(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 10.0),
        Quat::IDENTITY,
        desc,
        &QUATRE,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    conduire(&mut world, entree(gaz, 0.0, 0.0));
    let mut releves = Vec::new();
    for _ in 0..(25.0 / TICK) as u32 {
        world.advance(TICK);
        let z = world.pose(v).expect("pose").translation.z;
        let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
        releves.push((z, roues[2].slip_long.max(roues[3].slip_long)));
        if z < -120.0 {
            break;
        }
    }
    releves
}

#[test]
fn t324_sur_la_glace_le_pneu_decroche_puis_reprend_sans_branche_dediee() {
    let releves = traverser_la_glace(berline(), 0.5);
    // Les roues arrière sont à +1,4 du centre : sur la glace quand le centre est entre -51,4 et -31,4.
    let pire = |de: f32, a: f32| {
        releves
            .iter()
            .filter(|(z, _)| *z < de && *z > a)
            .fold(0.0f32, |m, (_, g)| m.max(*g))
    };
    let avant = pire(5.0, -25.0);
    let glace = pire(-33.0, -50.0);
    let apres = releves
        .iter()
        .filter(|(z, _)| *z < -75.0)
        .map(|(_, g)| *g)
        .next_back()
        .expect("sorti de la glace");
    assert!(avant < 0.12, "sur la route, sous le pic : {avant}");
    assert!(glace > 0.5, "sur la glace, il patine : {glace}");
    assert!(apres < 0.12, "revenu sur la route, il reprend : {apres}");
}

#[test]
fn t327_six_roues_sans_code_specifique() {
    let mut d = berline();
    d.wheels = vec![roue(); 6];
    for (rang, roue) in d.wheels.iter_mut().enumerate() {
        roue.flags = if rang < 2 {
            wheel_flags::STEERED
        } else {
            wheel_flags::DRIVEN | wheel_flags::HANDBRAKE
        };
    }
    let six = [
        (-0.8, -1.6),
        (0.8, -1.6),
        (-0.8, 0.6),
        (0.8, 0.6),
        (-0.8, 1.8),
        (0.8, 1.8),
    ];
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [200.0, 200.0], 1.0);
    let v = poser(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
        d,
        &six,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 1.0);
    let repos = world.pose(v).expect("pose").translation;
    assert!(
        (repos.y - hauteur_equilibre()).abs() < 0.03,
        "posé : {repos:?}"
    );
    conduire(&mut world, entree(0.4, 0.0, 0.0));
    avancer(&mut world, 4.0);
    let tout_droit = world.pose(v).expect("pose").translation;
    assert!(tout_droit.z < -5.0, "il avance : {tout_droit:?}");
    conduire(&mut world, entree(0.3, 0.0, -1.0));
    avancer(&mut world, 3.0);
    assert!(
        cap(&world, v) > 0.3,
        "il tourne à gauche : {}",
        cap(&world, v)
    );
    let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
    assert_eq!(roues.len(), 6);
    assert!(roues.iter().all(|r| r.on_ground));
}

#[test]
fn t327_une_roue_et_un_patin_sans_code_specifique() {
    let mut d = berline();
    d.wheels = vec![roue()];
    d.wheels[0].flags = wheel_flags::DRIVEN;
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [200.0, 200.0], 1.0);
    // Le patin : une semelle glissante sous l'avant du châssis, au niveau du sol ; son frottement est
    // le plus petit des deux, pas leur moyenne.
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let patin = BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.3, 0.05, 0.3],
        },
        density: 1.0,
        material: ContactMaterial {
            friction_combine: CombineRule::Min,
            ..contact(0.02)
        },
        translation: Vec3::new(0.0, -hauteur_equilibre() + 0.05, -1.4),
        rotation: Quat::IDENTITY,
    };
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur_equilibre() + 0.05, 0.0),
            Quat::IDENTITY,
            &[collider(DEMI, MASSE / volume, 0.5), patin],
        )
        .expect("châssis");
    world.attach_vehicle(
        ASSEMBLY,
        &[chassis],
        d,
        &[WheelMount {
            body: 0,
            center: Vec3::new(0.0, -REPOS, 1.4),
        }],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 1.0);
    conduire(&mut world, entree(0.3, 0.0, 0.0));
    avancer(&mut world, 5.0);
    let p = world.pose(chassis).expect("pose");
    assert!(p.translation.z < -5.0, "il avance : {:?}", p.translation);
    assert!(p.translation.is_finite());
    assert!((p.rotation * Vec3::Y).y > 0.9, "sans se retourner");
    let roue = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0];
    assert!(roue.on_ground && roue.spin_speed > 1.0, "{roue:?}");
}

/// Une berline dont la roue arrière droite est au-dessus d'une fosse ; rend sa vitesse après une
/// seconde d'accélération, et la vitesse de rotation de la roue en l'air.
fn sortir_de_la_fosse(kind: u8) -> (f32, f32) {
    let mut d = berline();
    d.differential.kind = kind;
    let mut world = monde();
    // La fosse : x > 0,4 et 0,9 < z < 3, sous la roue arrière droite (0,8 ; 1,4).
    dalle(&mut world, -9.8, 0.0, 0.0, [10.2, 30.0], 1.0);
    dalle(&mut world, 10.4, -14.55, 0.0, [10.0, 15.45], 1.0);
    dalle(&mut world, 10.4, 16.5, 0.0, [10.0, 13.5], 1.0);
    let v = poser(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
        d,
        &QUATRE,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 1.0);
    assert!(!world.vehicle_wheels(ASSEMBLY).expect("véhicule")[3].on_ground);
    // En marche avant, la roue en l'air rejoint le sol après 0,5 m : on juge avant.
    conduire(&mut world, entree(0.6, 0.0, 0.0));
    let mut en_l_air = 0.0;
    for _ in 0..(1.0 / TICK) as u32 {
        world.advance(TICK);
        let roue = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[3];
        if roue.on_ground {
            break;
        }
        en_l_air = roue.spin_speed;
    }
    (vers_l_avant(&world, v), en_l_air)
}

#[test]
fn t328_bloque_une_roue_en_l_air_ne_consomme_pas_tout_le_couple() {
    let (libre, roue_libre) = sortir_de_la_fosse(differential_kind::OPEN);
    let (bloque, roue_bloquee) = sortir_de_la_fosse(differential_kind::LOCKED);
    assert!(
        bloque > 2.0 * libre.max(0.05),
        "bloqué {bloque} m/s, libre {libre} m/s"
    );
    assert!(
        roue_libre > 2.0 * roue_bloquee,
        "la roue en l'air s'emballe en libre : {roue_libre} contre {roue_bloquee}"
    );
}

/// Une berline posée sur une pente de 10 degrés, l'avant vers le haut ; rend sa dérive pendant cinq
/// secondes, une fois posée, et si elle était encore éveillée à la fin.
fn sur_la_pente(conducteur: Option<VehicleInput>) -> (f32, bool) {
    let mut world = monde();
    let pente = Quat::from_rotation_x(10.0_f32.to_radians());
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            pente,
            &[collider([30.0, 0.5, 200.0], 1000.0, 1.0)],
        )
        .expect("pente");
    let v = poser(
        &mut world,
        Vec3::new(0.0, 1.0, 0.0),
        pente,
        berline(),
        &QUATRE,
    );
    if let Some(e) = conducteur {
        conduire(&mut world, e);
    }
    avancer(&mut world, 3.0);
    let a = world.pose(v).expect("pose").translation;
    avancer(&mut world, 5.0);
    let b = world.pose(v).expect("pose").translation;
    ((b - a).length(), world.is_sleeping(v) == Some(false))
}

#[test]
fn t320_le_frein_a_main_tient_la_pente_sans_deriver() {
    // Le conducteur touche à peine le volant : le véhicule reste éveillé, et la tenue se mesure sous
    // le pas, pas sous le sommeil.
    let (derive, eveille) = sur_la_pente(Some(VehicleInput {
        handbrake: 1.0,
        steer: 0.001,
        ..VehicleInput::NONE
    }));
    assert!(eveille, "mesurée éveillé");
    assert!(derive < 0.002, "dérive de {derive} m en 5 s");
    let (libre, _) = sur_la_pente(Some(VehicleInput::NONE));
    assert!(libre > 1.0, "frein relâché, il descend : {libre} m");
}

#[test]
fn adr159_q3_sans_conducteur_il_ne_devale_pas() {
    let (derive, _) = sur_la_pente(None);
    assert!(derive < 0.005, "dérive de {derive} m en 5 s");
}

#[test]
fn adr163_d1_le_rapport_du_vehicule_dit_son_regime_sa_charge_son_rapport_et_son_conducteur() {
    let (mut world, _) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    conduire(&mut world, entree(0.6, 0.0, 0.4));
    avancer(&mut world, 2.0);
    let rapports = world.vehicle_reports();
    assert_eq!(rapports.len(), 1, "un véhicule éveillé, un rapport");
    let rapport = rapports[0];
    let telemetrie = world.vehicle_telemetry(ASSEMBLY).expect("véhicule");
    assert_eq!(rapport.handle, ASSEMBLY);
    assert!(
        (rapport.rpm - telemetrie.engine_rpm).abs() < 1e-3,
        "régime {} contre {}",
        rapport.rpm,
        telemetrie.engine_rpm
    );
    assert!(
        rapport.rpm > 800.0,
        "le moteur tourne au-dessus du ralenti : {}",
        rapport.rpm
    );
    assert_eq!(rapport.gear, telemetrie.gear);
    assert!(rapport.gear >= 1, "en marche avant : {}", rapport.gear);
    let attendue = if telemetrie.shifting { 0.0 } else { 0.6 };
    assert!(
        rapport.load <= 0.6 + 1e-6 && (telemetrie.shifting || rapport.load > 0.0),
        "charge {} pour un accélérateur à 0,6 (attendue au plus {attendue})",
        rapport.load
    );
    assert_ne!(
        rapport.flags & vehicle_report_flags::RUNNING,
        0,
        "un motopropulseur tourne"
    );
    assert_ne!(
        rapport.flags & vehicle_report_flags::DRIVER,
        0,
        "le conducteur est assis"
    );
    assert_eq!(
        rapport.flags & vehicle_report_flags::SHIFTING != 0,
        telemetrie.shifting
    );
    // La direction est la position que la vitesse de braquage a atteinte, celle que les roues suivent.
    assert!(
        (rapport.steer - telemetrie.steer).abs() < 1e-6,
        "direction {} contre {}",
        rapport.steer,
        telemetrie.steer
    );
    assert!(
        rapport.steer > 0.3 && rapport.steer <= 0.4 + 1e-6,
        "la direction a rejoint la consigne de 0,4 : {}",
        rapport.steer
    );

    // Sans conducteur, le drapeau tombe, et le pied levé ne charge plus le moteur.
    assert_eq!(
        world.set_vehicle_input(ASSEMBLY, &VehicleInput::NONE, false),
        Some(false)
    );
    avancer(&mut world, 0.5);
    let rapport = world.vehicle_reports()[0];
    assert_eq!(
        rapport.flags & vehicle_report_flags::DRIVER,
        0,
        "personne au volant"
    );
    assert!(
        rapport.load.abs() < 1e-6,
        "charge {} sans accélérateur",
        rapport.load
    );
}

#[test]
fn adr159_d6_en_automatique_le_frein_tenu_a_l_arret_recule() {
    let (mut world, v) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    let depart = world.pose(v).expect("pose").translation.z;
    conduire(&mut world, entree(0.0, 0.6, 0.0));
    avancer(&mut world, 3.0);
    let telemetrie = world.vehicle_telemetry(ASSEMBLY).expect("véhicule");
    assert_eq!(telemetrie.gear, -1, "marche arrière engagée");
    let recul = world.pose(v).expect("pose").translation.z - depart;
    assert!(recul > 1.0, "il recule vers +Z : {recul} m");
    // L'accélérateur, en marche arrière, freine.
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    assert!(world.velocity(v).expect("vitesse").z.abs() < 0.5);
}

#[test]
fn en_automatique_la_boite_monte_ses_rapports_sans_depasser_le_regime_maximal() {
    let (mut world, v) = sur_le_plat(berline(), [40.0, 1500.0], 1.0);
    conduire(&mut world, entree(0.6, 0.0, 0.0));
    let mut rapport = 1;
    let mut montees = 0;
    let mut regime_max: f32 = 0.0;
    for _ in 0..(20.0 / TICK) as u32 {
        world.advance(TICK);
        let t = world.vehicle_telemetry(ASSEMBLY).expect("véhicule");
        regime_max = regime_max.max(t.engine_rpm);
        if t.gear > rapport {
            montees += 1;
        }
        assert!(
            t.gear >= rapport,
            "jamais de descente en accélérant : {} puis {}",
            rapport,
            t.gear
        );
        rapport = t.gear;
    }
    assert!(montees >= 2, "{montees} montée(s), rapport {rapport}");
    assert!(regime_max <= 7000.5, "régime {regime_max}");
    assert!(vers_l_avant(&world, v) > 25.0);
}

#[test]
fn en_manuelle_le_point_mort_n_entraine_rien() {
    let mut d = berline();
    d.transmission.kind = transmission_kind::MANUAL;
    let (mut world, v) = sur_le_plat(d, [100.0, 100.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 2.0);
    let t = world.vehicle_telemetry(ASSEMBLY).expect("véhicule");
    assert_eq!(t.gear, 0);
    assert!(
        t.engine_rpm > 6900.0,
        "le moteur s'emballe à vide : {}",
        t.engine_rpm
    );
    assert!(vers_l_avant(&world, v).abs() < 0.01, "rien n'avance");
    conduire(
        &mut world,
        VehicleInput {
            gear: 1,
            ..entree(0.5, 0.0, 0.0)
        },
    );
    avancer(&mut world, 2.0);
    assert_eq!(world.vehicle_telemetry(ASSEMBLY).expect("véhicule").gear, 1);
    assert!(vers_l_avant(&world, v) > 1.0, "en première, il part");
}

#[test]
fn r1090_l_abs_raccourcit_le_freinage_et_garde_les_roues_vivantes() {
    let (_, bloque) = freiner(berline(), 1.0);
    let mut d = berline();
    d.flags |= vehicle_flags::ABS;
    let (_, abs) = freiner(d, 1.0);
    assert!(
        abs < 0.92 * bloque,
        "ABS {abs} m, roues bloquées {bloque} m"
    );
}

#[test]
fn r1090_l_antipatinage_limite_le_patinage_et_tire_plus_loin() {
    let lancer = |d: VehicleDesc| {
        let (mut world, v) = sur_le_plat(d, [40.0, 300.0], 0.3);
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        let mut pire: f32 = 0.0;
        for _ in 0..(3.0 / TICK) as u32 {
            world.advance(TICK);
            let r = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
            pire = pire.max(r[2].slip_long);
        }
        (vers_l_avant(&world, v), pire)
    };
    let (sans, patinage_sans) = lancer(berline());
    let mut d = berline();
    d.flags |= vehicle_flags::TRACTION_CONTROL;
    let (avec, patinage_avec) = lancer(d);
    assert!(
        patinage_sans > 1.0,
        "sans antipatinage, il patine : {patinage_sans}"
    );
    assert!(
        patinage_avec < 0.5 * patinage_sans,
        "{patinage_avec} contre {patinage_sans}"
    );
    assert!(avec > sans, "plus vite avec : {avec} contre {sans}");
}

#[test]
fn r1090_le_controle_de_stabilite_ramene_le_lacet_vers_celui_vise() {
    // Un arrière moins adhérent en latéral que l'avant : à la limite, sans correcteur, il part en
    // tête-à-queue.
    let survireuse = || {
        let mut d = berline();
        for roue in d.wheels.iter_mut().skip(2) {
            roue.mu_lat = 0.7;
        }
        d
    };
    let virer = |d: VehicleDesc| {
        let (mut world, v) = sur_le_plat(d, [400.0, 400.0], 0.6);
        world.apply_impulse(v, Vec3::NEG_Z * MASSE * 18.0, Vec3::ZERO, false);
        avancer(&mut world, 0.5);
        let mut ecart = 0.0;
        for _ in 0..(2.5 / TICK) as u32 {
            conduire(&mut world, entree(0.0, 0.0, 1.0));
            world.advance(TICK);
            let vitesse = vers_l_avant(&world, v);
            let t = world.vehicle_telemetry(ASSEMBLY).expect("véhicule");
            let angle = t.steer * 0.61 * (1.0 - 0.6 * (vitesse.abs() / 30.0).min(1.0));
            let vise = ax_vehicle::brakes::target_yaw_rate(vitesse, angle, 2.8, 0.6, GRAVITE);
            ecart += (world.angular_velocity(v).expect("lacet").y - vise).abs() * TICK;
        }
        (ecart, cap(&world, v))
    };
    let (sans, cap_sans) = virer(survireuse());
    let mut d = survireuse();
    d.flags |= vehicle_flags::STABILITY_CONTROL;
    let (avec, cap_avec) = virer(d);
    assert!(avec < 0.5 * sans, "écart cumulé {avec} avec, {sans} sans");
    assert!(
        cap_sans < -2.0,
        "sans correcteur, il tourne sur lui-même : {cap_sans}"
    );
    assert!(cap_avec > -2.0, "avec : {cap_avec}");
}

#[test]
fn aero_l_appui_charge_les_roues_avec_la_vitesse() {
    let charge = |appui: f32| {
        let mut d = berline();
        d.aero.downforce_front = appui;
        d.aero.downforce_rear = appui;
        let (mut world, v) = sur_le_plat(d, [40.0, 800.0], 1.0);
        world.apply_impulse(v, Vec3::NEG_Z * MASSE * 30.0, Vec3::ZERO, false);
        avancer(&mut world, 1.0);
        world
            .vehicle_wheels(ASSEMBLY)
            .expect("véhicule")
            .iter()
            .map(|r| r.load)
            .sum::<f32>()
    };
    let sans = charge(0.0);
    let avec = charge(2.0);
    // Calcul : ½ ρ c v² à chaque essieu, vers 29 m/s : environ 2 000 N.
    assert!(
        (sans - MASSE * GRAVITE).abs() < 0.05 * MASSE * GRAVITE,
        "{sans}"
    );
    assert!(avec > sans + 1000.0, "appui : {avec} contre {sans}");
}

#[test]
fn adr159_d3_une_entree_reveille_le_vehicule_et_le_conducteur_seul_non() {
    let (mut world, v) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    avancer(&mut world, 6.0);
    assert_eq!(
        world.is_sleeping(v),
        Some(true),
        "conducteur assis, sans entrée : il dort"
    );
    conduire(
        &mut world,
        VehicleInput {
            handbrake: 1.0,
            ..VehicleInput::NONE
        },
    );
    avancer(&mut world, 0.1);
    assert_eq!(
        world.is_sleeping(v),
        Some(true),
        "le frein à main seul ne le réveille pas"
    );
    conduire(&mut world, entree(0.5, 0.0, 0.0));
    assert_eq!(world.is_sleeping(v), Some(false));
    avancer(&mut world, 1.0);
    assert!(vers_l_avant(&world, v) > 0.5);
}

#[test]
fn adr208_d3_tangage_roulis_et_lacet_reveillent_le_vehicule_et_sont_bornes() {
    for axe in 0..3 {
        let (mut world, v) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
        avancer(&mut world, 6.0);
        assert_eq!(
            world.is_sleeping(v),
            Some(true),
            "axe {axe} : endormi d'abord"
        );
        let mut tenu = VehicleInput::NONE;
        *[&mut tenu.pitch, &mut tenu.roll, &mut tenu.yaw][axe] = -0.5;
        conduire(&mut world, tenu);
        assert_eq!(world.is_sleeping(v), Some(false), "axe {axe} : réveillé");
        // Tenu, il le garde éveillé au-delà du délai d'endormissement.
        avancer(&mut world, 6.0);
        assert_eq!(
            world.is_sleeping(v),
            Some(false),
            "axe {axe} : tenu éveillé"
        );
        // Sans conducteur, l'axe ne réveille rien.
        let (mut seul, w) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
        avancer(&mut seul, 6.0);
        assert_eq!(seul.set_vehicle_input(ASSEMBLY, &tenu, false), Some(false));
        avancer(&mut seul, 0.1);
        assert_eq!(
            seul.is_sleeping(w),
            Some(true),
            "axe {axe} : sans conducteur"
        );
    }
    // Bornés, et un NaN compté (R-1110) : le bloc d'état relit ce que le natif a retenu.
    let (mut world, _) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    let folle = VehicleInput {
        pitch: 4.0,
        roll: f32::NAN,
        yaw: -7.0,
        ..VehicleInput::NONE
    };
    assert_eq!(world.set_vehicle_input(ASSEMBLY, &folle, true), Some(true));
    let snapshot = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    let retenue = snapshot.input;
    assert_eq!((retenue.pitch, retenue.roll, retenue.yaw), (1.0, 0.0, -1.0));
    // Le bloc d'état (version 9) les porte : le rejeu de la prédiction repart de la même entrée.
    let etat = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(snapshot),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let relu = ax_physics::state::AssemblyState::decode(&etat.encode()).expect("bloc lisible");
    assert_eq!(relu, etat);
}

#[test]
fn r1110_une_entree_non_finie_compte_pour_zero() {
    let (mut world, v) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    let folle = VehicleInput {
        throttle: f32::NAN,
        steer: 9.0,
        ..VehicleInput::NONE
    };
    assert_eq!(world.set_vehicle_input(ASSEMBLY, &folle, true), Some(true));
    avancer(&mut world, 1.0);
    assert_eq!(
        world.vehicle_telemetry(ASSEMBLY).expect("véhicule").steer,
        1.0,
        "bornée à 1"
    );
    assert!(vers_l_avant(&world, v).abs() < 0.01, "NaN n'accélère pas");
    let autre = Handle {
        index: 9,
        generation: 1,
    };
    assert_eq!(
        world.set_vehicle_input(autre, &folle, true),
        None,
        "pas un véhicule"
    );
}

#[test]
fn adr159_d8_le_conducteur_absent_serre_le_frein_et_present_le_relache() {
    let (mut world, v) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    world.apply_impulse(v, Vec3::NEG_Z * MASSE * 3.0, Vec3::ZERO, false);
    avancer(&mut world, 1.0);
    let roule = vers_l_avant(&world, v);
    assert!(roule > 1.5, "conducteur assis, roues libres : {roule}");
    assert_eq!(
        world.set_vehicle_input(ASSEMBLY, &VehicleInput::NONE, false),
        Some(false)
    );
    avancer(&mut world, 2.0);
    assert!(
        vers_l_avant(&world, v).abs() < 0.05,
        "siège libre : frein serré"
    );
    assert!(!world.vehicle_telemetry(ASSEMBLY).expect("véhicule").driver);
}

/// Les entrées d'une manœuvre : pied au plancher, la direction qui va et vient.
fn manoeuvre(ticks: u32) -> Vec<VehicleInput> {
    (0..ticks)
        .map(|k| entree(1.0, 0.0, if (k / 10) % 2 == 0 { 0.6 } else { -0.6 }))
        .collect()
}

/// Joue des entrées, une par tick, et rend la pose et la vitesse du châssis à la fin.
fn jouer(world: &mut PhysicsWorld, v: BodyId, entrees: &[VehicleInput]) -> (Vec3, Quat, Vec3) {
    for e in entrees {
        conduire(world, *e);
        world.advance(TICK);
    }
    let (position, rotation, vitesse, _) = world.live_body(v).expect("châssis");
    (position, rotation, vitesse)
}

#[test]
fn adr168_d1_l_etat_du_vehicule_se_relit_et_se_rend() {
    let (mut world, _) = sur_le_plat(berline(), [40.0, 2500.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.4));
    avancer(&mut world, 1.0);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("un véhicule");
    assert_eq!(etat.wheels.len(), 4);
    assert!(
        etat.engine_speed > 0.0 && etat.steering > 0.0,
        "il roule, braqué : {etat:?}"
    );
    // Dans le bloc, puis relu : le même état.
    let bloc = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(etat.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let relu = ax_physics::state::AssemblyState::decode(&bloc.encode()).expect("lisible");
    assert_eq!(relu.vehicle.as_ref(), Some(&etat));

    avancer(&mut world, 0.5);
    assert_ne!(
        world.vehicle_snapshot(ASSEMBLY).as_ref(),
        Some(&etat),
        "le véhicule a changé"
    );
    assert!(world.restore_vehicle(ASSEMBLY, &etat));
    assert_eq!(
        world.vehicle_snapshot(ASSEMBLY),
        Some(etat),
        "rendu tel quel"
    );
    let mut trois = world.vehicle_snapshot(ASSEMBLY).unwrap();
    trois.wheels.pop();
    assert!(
        !world.restore_vehicle(ASSEMBLY, &trois),
        "trois roues pour quatre : refusé"
    );
    assert!(
        !monde().restore_vehicle(ASSEMBLY, &trois),
        "sans véhicule, rien"
    );
}

#[test]
fn adr168_d5_restaurer_puis_rejouer_redonne_la_course_d_origine() {
    // R-1682 : le client restaure l'état du serveur puis rejoue ses entrées, un tick par entrée. Sur une même
    // plateforme, l'état exporté suffit à refaire la même course au bit près : la rotation des roues, gardée par
    // leur entraînement, comprise. Ici le châssis ne touche rien : l'état de contact que rapier garde d'un pas à
    // l'autre, et que le bloc ne porte pas, n'entre pas en jeu.
    let (mut world, v) = sur_le_plat(berline(), [40.0, 2500.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    let corps = world.live_body(v).expect("châssis");
    let vehicule = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    let entrees = manoeuvre(64);
    let origine = jouer(&mut world, v, &entrees);
    let fin = world.vehicle_snapshot(ASSEMBLY);
    assert!((origine.0 - corps.0).length() > 3.0, "la manœuvre a roulé");

    world.set_live_body(v, corps.0, corps.1, corps.2, corps.3);
    assert!(world.restore_vehicle(ASSEMBLY, &vehicule));
    let rejeu = jouer(&mut world, v, &entrees);
    assert_eq!(
        rejeu, origine,
        "le rejeu redonne la pose et la vitesse d'origine"
    );
    assert_eq!(
        world.vehicle_snapshot(ASSEMBLY),
        fin,
        "et l'état du véhicule"
    );
}

/// La berline, avec un démarreur de `temps` secondes (ADR-176 D1).
fn berline_a_demarreur(temps: f32) -> VehicleDesc {
    let mut d = berline();
    d.engine.starter_time = temps;
    d
}

/// Une entrée de conducteur, contact mis ou coupé.
fn avec_contact(e: VehicleInput, mis: bool) -> VehicleInput {
    VehicleInput {
        native_flags: if mis { native_input_flags::IGNITION } else { 0 },
        ..e
    }
}

#[test]
fn adr176_d1_un_moteur_a_demarreur_ne_donne_rien_tant_que_le_contact_n_est_pas_mis() {
    let (mut world, v) = sur_le_plat(berline_a_demarreur(0.5), [100.0, 100.0], 1.0);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(!etat.engine.running(), "il attend son démarreur : {etat:?}");
    assert_eq!(etat.engine_speed, 0.0, "arrêté, il ne tourne pas");
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), false));
    avancer(&mut world, 2.0);
    assert!(
        vers_l_avant(&world, v).abs() < 0.05,
        "plein gaz, contact coupé : il n'avance pas ({})",
        vers_l_avant(&world, v)
    );
    let rapport = world.vehicle_telemetry(ASSEMBLY).expect("véhicule");
    assert_eq!(rapport.engine_rpm, 0.0, "régime nul");
    for rapport in world.vehicle_reports() {
        assert_eq!(
            rapport.flags & vehicle_report_flags::RUNNING,
            0,
            "pas tournant"
        );
    }
}

#[test]
fn adr176_d1_le_contact_lance_le_demarreur_puis_le_moteur_tourne_et_emporte_le_vehicule() {
    let (mut world, v) = sur_le_plat(berline_a_demarreur(0.5), [100.0, 100.0], 1.0);
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), true));
    avancer(&mut world, 0.25);
    let pendant = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(
        pendant.engine.cranking(),
        "le démarreur tourne : {pendant:?}"
    );
    assert!(
        vers_l_avant(&world, v).abs() < 0.05,
        "le démarreur ne donne aucun couple"
    );
    avancer(&mut world, 0.5);
    let apres = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(apres.engine.running(), "le moteur a pris : {apres:?}");
    avancer(&mut world, 3.0);
    assert!(
        vers_l_avant(&world, v) > 3.0,
        "il roule : {}",
        vers_l_avant(&world, v)
    );
    let rapports = world.vehicle_reports();
    assert_eq!(rapports.len(), 1);
    assert_ne!(
        rapports[0].flags & vehicle_report_flags::RUNNING,
        0,
        "tournant"
    );
    assert!(
        rapports[0].rpm >= 800.0,
        "au moins au ralenti : {}",
        rapports[0].rpm
    );
}

#[test]
fn adr176_d1_couper_le_contact_arrete_le_moteur_et_la_boite_automatique_passe_au_point_mort() {
    let (mut world, v) = sur_le_plat(berline_a_demarreur(0.2), [200.0, 200.0], 1.0);
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), true));
    avancer(&mut world, 4.0);
    let avant = vers_l_avant(&world, v);
    assert!(avant > 3.0, "il roule : {avant}");
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), false));
    avancer(&mut world, 0.5);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(!etat.engine.running(), "arrêté : {etat:?}");
    assert_eq!(etat.load, 0.0, "plus de charge");
    // Plein gaz et moteur arrêté : le véhicule n'accélère plus, il roule sur son erreur (aucune traînée dans cette
    // description). Moteur tournant, il aurait gagné plusieurs m/s en deux secondes.
    let apres_coupure = vers_l_avant(&world, v);
    avancer(&mut world, 2.0);
    assert!(
        vers_l_avant(&world, v) < apres_coupure + 0.05,
        "sans moteur, le gaz ne donne plus rien : {} puis {}",
        apres_coupure,
        vers_l_avant(&world, v)
    );
}

#[test]
fn adr198_un_moteur_rendu_tournant_tourne_des_le_premier_pas_sans_demarreur() {
    let (mut world, v) = sur_le_plat(berline_a_demarreur(0.5), [100.0, 100.0], 1.0);
    assert!(world.start_vehicle_engine(ASSEMBLY), "c'est un véhicule");
    let ne = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(ne.engine.running(), "il naît tournant : {ne:?}");
    assert!(ne.engine_speed > 0.0, "au ralenti : {ne:?}");
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), true));
    avancer(&mut world, 0.1);
    let apres = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(
        apres.engine.running(),
        "le contact encore mis ne relance pas le démarreur : {apres:?}"
    );
    avancer(&mut world, 3.0);
    assert!(
        vers_l_avant(&world, v) > 3.0,
        "il roule : {}",
        vers_l_avant(&world, v)
    );
}

#[test]
fn adr198_un_moteur_rendu_tournant_s_arrete_si_le_contact_est_coupe() {
    let (mut world, _) = sur_le_plat(berline_a_demarreur(0.5), [100.0, 100.0], 1.0);
    assert!(world.start_vehicle_engine(ASSEMBLY));
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), false));
    avancer(&mut world, 0.1);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(!etat.engine.running(), "contact coupé : arrêté ({etat:?})");
}

#[test]
fn adr198_rendre_le_moteur_d_une_assembly_sans_vehicule_ne_fait_rien() {
    let (mut world, _) = sur_le_plat(berline_a_demarreur(0.5), [100.0, 100.0], 1.0);
    assert!(!world.start_vehicle_engine(Handle::new(999, 1)));
}

#[test]
fn adr176_d1_le_contact_seul_reveille_un_vehicule_gare() {
    let (mut world, _) = sur_le_plat(berline_a_demarreur(0.4), [100.0, 100.0], 1.0);
    avancer(&mut world, 1.0);
    // Aucun accélérateur, aucun frein, aucune direction : seul le contact change.
    conduire(&mut world, avec_contact(VehicleInput::NONE, true));
    avancer(&mut world, 1.0);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(
        etat.engine.running(),
        "le démarreur a tourné jusqu'au bout : {etat:?}"
    );
    conduire(&mut world, avec_contact(VehicleInput::NONE, false));
    avancer(&mut world, 0.2);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(
        !etat.engine.running(),
        "et le contact coupé l'a arrêté : {etat:?}"
    );
}

#[test]
fn adr176_d1_sans_demarreur_le_contact_est_sans_effet() {
    let (mut world, v) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), false));
    avancer(&mut world, 3.0);
    assert!(vers_l_avant(&world, v) > 3.0, "il roule contact « coupé »");
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(etat.engine.running());
}

#[test]
fn adr176_d1_l_etat_du_moteur_et_le_contact_passent_dans_le_bloc_d_etat() {
    let (mut world, _) = sur_le_plat(berline_a_demarreur(0.5), [100.0, 100.0], 1.0);
    conduire(&mut world, avec_contact(entree(0.3, 0.0, 0.0), true));
    avancer(&mut world, 0.25);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(etat.engine.cranking());
    assert_ne!(etat.input.native_flags & native_input_flags::IGNITION, 0);
    let bloc = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(etat.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let relu = ax_physics::state::AssemblyState::decode(&bloc.encode()).expect("lisible");
    assert_eq!(
        relu.vehicle.as_ref(),
        Some(&etat),
        "le démarreur et le contact se relisent"
    );
    // Rendu au monde, l'état refait le même démarrage.
    avancer(&mut world, 1.0);
    assert!(world.restore_vehicle(ASSEMBLY, &etat));
    assert_eq!(world.vehicle_snapshot(ASSEMBLY), Some(etat));
}

/// La berline à démarreur avec un petit réservoir (0,5 l) et une batterie (ADR-176 D3) : 36 l/h à vide, 360 l/h à pleine
/// charge, à régime maximal.
fn berline_a_reservoir() -> VehicleDesc {
    let mut d = berline_a_demarreur(0.2);
    d.energy = EnergyDesc {
        capacities: [0.5, 1.0, 0.0, 0.0],
        fuel_store: 0,
        battery_store: 1,
        starter_draw: 0.02,
        charge_rate: 0.002,
        consumption: vec![[0.0, 36.0], [1.0, 360.0]],
    };
    d
}

/// Pose l'énergie d'un véhicule : le test fait ce que `SET_ENERGY` fera.
fn poser_l_energie(world: &mut PhysicsWorld, fuel: f64, battery: f64) {
    let mut etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    etat.energy.stores = [fuel, battery, 0.0, 0.0];
    assert!(world.restore_vehicle(ASSEMBLY, &etat));
}

#[test]
fn adr176_d3_un_vehicule_neuf_a_son_reservoir_plein_et_le_brule_en_roulant() {
    let (mut world, v) = sur_le_plat(berline_a_reservoir(), [200.0, 200.0], 1.0);
    let neuf = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(neuf.energy.stores[0], 0.5f32 as f64);
    assert_eq!(neuf.energy.stores[1], 1.0);
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), true));
    avancer(&mut world, 3.0);
    let apres = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(apres.engine.running(), "il roule : {apres:?}");
    assert!(
        apres.energy.stores[0] < neuf.energy.stores[0] && apres.energy.stores[0] > 0.0,
        "il a brûlé un peu : {} litre",
        apres.energy.stores[0]
    );
    assert!(
        apres.energy.stores[1] > 0.99 && apres.energy.stores[1] <= 1.0,
        "le démarreur a tiré 0,004, le moteur l'a rendu : {}",
        apres.energy.stores[1]
    );
    assert!(vers_l_avant(&world, v) > 3.0);
}

#[test]
fn adr176_d3_le_reservoir_vide_arrete_le_moteur_et_il_ne_repart_pas_sans_nouveau_front() {
    let (mut world, _) = sur_le_plat(berline_a_reservoir(), [2000.0, 2000.0], 1.0);
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), true));
    for _ in 0..60 {
        avancer(&mut world, 1.0);
        if !world
            .vehicle_snapshot(ASSEMBLY)
            .expect("véhicule")
            .engine
            .running()
        {
            break;
        }
    }
    let panne = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(!panne.engine.running(), "panne sèche : {panne:?}");
    assert_eq!(panne.energy.stores[0], 0.0);
    assert_eq!(panne.load, 0.0, "plus de charge moteur");
    // On remplit, contact toujours mis : pas de front, pas de démarrage.
    poser_l_energie(&mut world, 0.5, 1.0);
    avancer(&mut world, 1.0);
    assert!(
        !world
            .vehicle_snapshot(ASSEMBLY)
            .expect("véhicule")
            .engine
            .running(),
        "plein fait, contact tenu : il reste arrêté"
    );
    // Le contact coupé puis remis relance le démarreur.
    conduire(&mut world, avec_contact(entree(0.0, 0.0, 0.0), false));
    avancer(&mut world, 0.2);
    conduire(&mut world, avec_contact(entree(0.0, 0.0, 0.0), true));
    avancer(&mut world, 1.0);
    assert!(
        world
            .vehicle_snapshot(ASSEMBLY)
            .expect("véhicule")
            .engine
            .running(),
        "un nouveau front le relance"
    );
}

#[test]
fn adr176_d3_sans_carburant_ou_sans_batterie_le_demarreur_ne_part_pas() {
    for (fuel, battery) in [(0.0, 1.0), (0.5, 0.0)] {
        let (mut world, _) = sur_le_plat(berline_a_reservoir(), [100.0, 100.0], 1.0);
        poser_l_energie(&mut world, fuel, battery);
        conduire(&mut world, avec_contact(entree(0.0, 0.0, 0.0), true));
        avancer(&mut world, 1.0);
        let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
        assert!(
            !etat.engine.running() && !etat.engine.cranking(),
            "carburant {fuel}, batterie {battery} : {etat:?}"
        );
        assert_eq!(
            etat.energy.stores[1], battery,
            "un démarreur qui ne part pas ne tire rien"
        );
    }
}

#[test]
fn adr176_d3_un_vehicule_endormi_ne_brule_rien() {
    let (mut world, _) = sur_le_plat(berline_a_reservoir(), [100.0, 100.0], 1.0);
    conduire(&mut world, avec_contact(VehicleInput::NONE, true));
    avancer(&mut world, 1.0);
    // Le moteur tourne au ralenti ; sans autre commande, le véhicule finit par s'endormir.
    avancer(&mut world, 10.0);
    assert!(world.vehicle_reports().is_empty(), "il dort");
    let avant = world.vehicle_snapshot(ASSEMBLY).expect("véhicule").energy;
    avancer(&mut world, 10.0);
    assert_eq!(
        world.vehicle_snapshot(ASSEMBLY).expect("véhicule").energy,
        avant,
        "endormi, il ne brûle rien (la combustion suit l'éveil)"
    );
}

#[test]
fn adr176_d3_la_consommation_est_deterministe_au_bit_pres() {
    let course = || {
        let (mut world, _) = sur_le_plat(berline_a_reservoir(), [200.0, 200.0], 1.0);
        conduire(&mut world, avec_contact(entree(0.8, 0.0, 0.1), true));
        avancer(&mut world, 4.0);
        world.vehicle_snapshot(ASSEMBLY).expect("véhicule").energy
    };
    let (a, b) = (course(), course());
    assert_eq!(a.stores[0].to_bits(), b.stores[0].to_bits());
    assert_eq!(a.stores[1].to_bits(), b.stores[1].to_bits());
}

#[test]
fn adr176_d3_l_energie_se_relit_dans_le_bloc_d_etat_et_reste_dans_les_capacites() {
    let (mut world, _) = sur_le_plat(berline_a_reservoir(), [100.0, 100.0], 1.0);
    conduire(&mut world, avec_contact(entree(0.3, 0.0, 0.0), true));
    avancer(&mut world, 2.0);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    let bloc = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(etat.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let octets = bloc.encode();
    let relu = ax_physics::state::AssemblyState::decode(&octets).expect("lisible");
    assert_eq!(
        relu.vehicle.as_ref(),
        Some(&etat),
        "carburant et batterie se relisent"
    );
    // Un état relu qui dépasse les capacités y est ramené.
    poser_l_energie(&mut world, 1e6, 1e6);
    let borne = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(borne.energy.stores[0], 0.5f32 as f64);
    assert_eq!(borne.energy.stores[1], 1.0);
}

#[test]
fn adr176_d3_set_energy_pose_le_plein_sans_reveiller_et_garde_ce_qui_est_nan() {
    let (mut world, _) = sur_le_plat(berline_a_reservoir(), [100.0, 100.0], 1.0);
    avancer(&mut world, 3.0);
    assert!(world.vehicle_reports().is_empty(), "il dort");
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.25, f32::NAN, f32::NAN, f32::NAN]));
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(etat.energy.stores[0], 0.25);
    assert_eq!(etat.energy.stores[1], 1.0, "NaN garde la batterie");
    assert!(
        world.vehicle_reports().is_empty(),
        "un plein ne réveille pas"
    );
    assert!(world.set_vehicle_energy(ASSEMBLY, [99.0, -3.0, 0.0, 0.0]));
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(etat.energy.stores[0], 0.5f32 as f64, "ramené à la capacité");
    assert_eq!(etat.energy.stores[1], 0.0, "ramené à zéro");
    assert!(
        !monde().set_vehicle_energy(ASSEMBLY, [1.0; 4]),
        "pas de véhicule"
    );
}

#[test]
fn adr176_d3_le_rapport_porte_le_carburant_et_la_batterie() {
    let (mut world, _) = sur_le_plat(berline_a_reservoir(), [100.0, 100.0], 1.0);
    conduire(&mut world, avec_contact(entree(0.5, 0.0, 0.0), true));
    avancer(&mut world, 1.0);
    let rapports = world.vehicle_reports();
    assert_eq!(rapports.len(), 1);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(rapports[0].stores[0], etat.energy.stores[0] as f32);
    assert_eq!(rapports[0].stores[1], etat.energy.stores[1] as f32);
    assert!(rapports[0].stores[0] > 0.0 && rapports[0].stores[0] < 0.5);
}

#[test]
fn adr182_le_moteur_brule_la_reserve_qu_il_nomme_et_laisse_les_autres() {
    // Le moteur au rang 2, le démarreur au rang 0, une cargaison au rang 1 : chacun la sienne.
    let mut d = berline_a_reservoir();
    d.energy.capacities = [1.0, 5.0, 0.5, 0.0];
    d.energy.fuel_store = 2;
    d.energy.battery_store = 0;
    let (mut world, _) = sur_le_plat(d, [200.0, 200.0], 1.0);
    conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), true));
    avancer(&mut world, 3.0);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(etat.engine.running(), "{etat:?}");
    assert!(
        etat.energy.stores[2] < 0.5 && etat.energy.stores[2] > 0.0,
        "le moteur brûle le rang 2 : {:?}",
        etat.energy
    );
    assert!(etat.energy.stores[0] > 0.99, "le démarreur au rang 0");
    assert_eq!(etat.energy.stores[1], 5.0, "la cargaison ne bouge pas");
    let rapport = world.vehicle_reports()[0];
    assert_eq!(
        rapport.stores,
        etat.energy.stores.map(|store| store as f32),
        "le rapport porte les quatre réserves"
    );
    // La cargaison se pose et se garde, sans toucher au reste.
    assert!(world.set_vehicle_energy(ASSEMBLY, [f32::NAN, 2.0, f32::NAN, f32::NAN]));
    let pose = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(pose.energy.stores[1], 2.0);
    assert_eq!(pose.energy.stores[2], etat.energy.stores[2]);
}

/// La berline dont les pneus s'usent de `taux` par kilojoule de frottement (ADR-176 D4).
fn berline_a_pneus_uses(taux: f32) -> VehicleDesc {
    let mut d = berline();
    for roue in &mut d.wheels {
        roue.wear_rate = taux;
        roue.wear_grip_loss = 0.4;
    }
    d
}

fn usures(world: &PhysicsWorld) -> Vec<f64> {
    world
        .vehicle_snapshot(ASSEMBLY)
        .expect("véhicule")
        .wheels
        .iter()
        .map(|roue| roue.wear)
        .collect()
}

#[test]
fn adr176_d4_un_pneu_qui_patine_s_use_et_un_pneu_qui_roule_a_peine() {
    // Plein gaz de l'arrêt : les roues motrices (les deux dernières) patinent, les roues avant roulent.
    let (mut world, _) = sur_le_plat(berline_a_pneus_uses(0.02), [300.0, 300.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 3.0);
    let depart = usures(&world);
    assert!(
        depart[2] > 0.0 && depart[3] > 0.0,
        "les roues motrices s'usent : {depart:?}"
    );
    assert!(
        depart[2] > 4.0 * depart[0].max(1e-12) && depart[3] > 4.0 * depart[1].max(1e-12),
        "bien plus que les roues avant, qui roulent : {depart:?}"
    );
    // Lancé, puis laissé rouler en ligne droite, sans gaz ni frein : le pneu ne glisse plus, l'usure ne monte presque plus.
    conduire(&mut world, entree(0.0, 0.0, 0.0));
    avancer(&mut world, 2.0);
    let avant = usures(&world);
    avancer(&mut world, 3.0);
    let apres = usures(&world);
    let gain = apres[2] - avant[2];
    assert!(
        gain >= 0.0 && gain < 0.2 * (depart[2]).max(1e-9),
        "à vitesse établie, peu d'usure ({gain}) devant celle du départ ({})",
        depart[2]
    );
}

#[test]
fn adr176_d4_un_pneu_use_adhere_moins_et_un_pneu_sans_taux_ne_s_use_jamais() {
    let course = |usure: f32| {
        let (mut world, v) = sur_le_plat(berline_a_pneus_uses(0.0), [300.0, 300.0], 1.0);
        for roue in 0..4 {
            assert!(world.set_wheel_wear(ASSEMBLY, roue, usure));
        }
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        avancer(&mut world, 3.0);
        (vers_l_avant(&world, v), usures(&world))
    };
    let (neuf, usures_neuf) = course(0.0);
    let (use_, _) = course(1.0);
    assert!(
        use_ < neuf,
        "un pneu usé à fond accélère moins : {use_} contre {neuf}"
    );
    assert!(
        usures_neuf.iter().all(|u| *u == 0.0),
        "sans taux, aucune usure : {usures_neuf:?}"
    );
}

#[test]
fn adr176_d4_un_vehicule_endormi_n_use_rien_et_set_wheel_wear_ne_le_reveille_pas() {
    let (mut world, _) = sur_le_plat(berline_a_pneus_uses(0.05), [100.0, 100.0], 1.0);
    avancer(&mut world, 3.0);
    assert!(world.vehicle_reports().is_empty(), "il dort");
    assert!(usures(&world).iter().all(|u| *u == 0.0));
    assert!(world.set_wheel_wear(ASSEMBLY, 1, 0.25));
    assert!(
        world.vehicle_reports().is_empty(),
        "poser l'usure ne réveille pas"
    );
    assert!(world.set_wheel_wear(ASSEMBLY, 2, f32::NAN), "NaN garde");
    assert!(world.set_wheel_wear(ASSEMBLY, 3, 9.0));
    assert!(!world.set_wheel_wear(ASSEMBLY, 9, 0.5), "pas de roue 9");
    assert!(!monde().set_wheel_wear(ASSEMBLY, 0, 0.5), "pas de véhicule");
    let u = usures(&world);
    assert_eq!(u, vec![0.0, f64::from(0.25f32), 0.0, 1.0], "borné à [0, 1]");
}

#[test]
fn adr176_d4_l_usure_se_relit_dans_le_bloc_d_etat_et_se_rend() {
    let (mut world, _) = sur_le_plat(berline_a_pneus_uses(0.02), [300.0, 300.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 2.0);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(etat.wheels.iter().any(|roue| roue.wear > 0.0));
    let bloc = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(etat.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let octets = bloc.encode();
    assert_eq!(octets.len() % 8, 0, "un bloc reste un multiple de 8");
    let relu = ax_physics::state::AssemblyState::decode(&octets).expect("lisible");
    assert_eq!(relu.vehicle.as_ref(), Some(&etat), "l'usure se relit");
    avancer(&mut world, 2.0);
    assert!(world.restore_vehicle(ASSEMBLY, &etat));
    assert_eq!(world.vehicle_snapshot(ASSEMBLY), Some(etat), "et se rend");
    let rapports = world.wheel_reports();
    assert!(rapports.iter().all(|r| r.wear >= 0.0 && r.wear <= 1.0));
}

#[test]
fn adr176_d4_un_pneu_use_montre_un_second_cercle_dans_l_overlay_des_roues() {
    use ax_math::{DVec3, FloatingOrigin};
    use ax_model::dm::debug::overlay;

    let (mut world, _) = sur_le_plat(berline_a_pneus_uses(0.0), [20.0, 20.0], 1.0);
    let origine = FloatingOrigin::new(DVec3::ZERO);
    let traits = |world: &PhysicsWorld| {
        world
            .debug_drafts(&origine, DVec3::ZERO, overlay::WHEELS)
            .iter()
            .find(|plage| plage.overlay == overlay::rank(overlay::WHEELS))
            .map_or(0, |plage| plage.segments.len())
    };
    conduire(&mut world, entree(0.0, 0.0, 0.0));
    assert_eq!(
        traits(&world),
        4 * 16,
        "des pneus neufs : un cercle par roue"
    );
    assert!(world.set_wheel_wear(ASSEMBLY, 2, 0.5));
    assert_eq!(
        traits(&world),
        4 * 16 + 16,
        "un pneu usé : un second cercle, plus petit"
    );
    for roue in 0..4 {
        assert!(world.set_wheel_wear(ASSEMBLY, roue, 1.0));
    }
    assert_eq!(traits(&world), 4 * 16 * 2);
}

/// Une dalle dont le matériau perd de son frottement mouillé : `wet` est son facteur (ADR-176 D5).
fn dalle_a_mouille(world: &mut PhysicsWorld, demi: [f32; 2], friction: f32, wet: f32) {
    let mut sol = collider([demi[0], 0.5, demi[1]], 1000.0, friction);
    sol.material.wet = wet;
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            &[sol],
        )
        .expect("dalle");
}

/// La berline de `desc` sur une dalle de matériau `wet`, `mouille` posé sur le véhicule, plein gaz trois secondes : la
/// vitesse.
fn vitesse_apres_trois_secondes(desc: VehicleDesc, wet_materiau: f32, mouille: f32) -> f32 {
    let mut world = monde();
    dalle_a_mouille(&mut world, [300.0, 300.0], 1.0, wet_materiau);
    let v = poser(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
        desc,
        &QUATRE,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    assert!(world.set_vehicle_wet(ASSEMBLY, mouille));
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 3.0);
    vers_l_avant(&world, v)
}

#[test]
fn adr176_d5_une_route_mouillee_adhere_moins_selon_son_materiau() {
    let mut desc = berline();
    desc.wheels.iter_mut().for_each(|roue| roue.wet_grip = 1.0);
    let sec = vitesse_apres_trois_secondes(desc.clone(), 0.5, 0.0);
    let humide = vitesse_apres_trois_secondes(desc.clone(), 0.5, 0.5);
    let mouille = vitesse_apres_trois_secondes(desc.clone(), 0.5, 1.0);
    assert!(
        mouille < humide && humide < sec,
        "plus il est mouillé, moins il accélère : sec {sec}, humide {humide}, mouillé {mouille}"
    );
    // Un matériau qui ne perd rien (wet = 1, le défaut) n'a aucune raison de glisser plus : au bit près.
    let insensible = vitesse_apres_trois_secondes(desc.clone(), 1.0, 1.0);
    let reference = vitesse_apres_trois_secondes(desc, 1.0, 0.0);
    assert_eq!(
        insensible.to_bits(),
        reference.to_bits(),
        "un matériau sans `wet` ne change rien"
    );
}

#[test]
fn adr176_d5_un_pneu_pluie_rend_ce_que_la_route_mouillee_ote() {
    let mut ordinaire = berline();
    ordinaire
        .wheels
        .iter_mut()
        .for_each(|roue| roue.wet_grip = 1.0);
    let mut pluie = berline();
    pluie.wheels.iter_mut().for_each(|roue| roue.wet_grip = 2.0);
    let sec = vitesse_apres_trois_secondes(ordinaire.clone(), 0.5, 0.0);
    let ordinaire_mouille = vitesse_apres_trois_secondes(ordinaire, 0.5, 1.0);
    let pluie_mouille = vitesse_apres_trois_secondes(pluie, 0.5, 1.0);
    assert!(ordinaire_mouille < sec, "le pneu ordinaire glisse");
    // wet (0,5) x wet_grip (2) = 1 : le pneu pluie retrouve l'adhérence du sec, au bit près.
    assert_eq!(
        pluie_mouille.to_bits(),
        sec.to_bits(),
        "pluie {pluie_mouille}, sec {sec}"
    );
}

#[test]
fn adr176_d5_set_vehicle_wet_ne_reveille_pas_borne_et_garde_le_nan() {
    let (mut world, _) = sur_le_plat(berline(), [100.0, 100.0], 1.0);
    avancer(&mut world, 3.0);
    assert!(world.vehicle_reports().is_empty(), "il dort");
    let mouille = |world: &PhysicsWorld| world.vehicle_snapshot(ASSEMBLY).expect("véhicule").wet;
    assert!(world.set_vehicle_wet(ASSEMBLY, 0.4));
    assert!(
        world.vehicle_reports().is_empty(),
        "poser le mouillé ne réveille pas"
    );
    assert_eq!(mouille(&world), f64::from(0.4f32));
    assert!(world.set_vehicle_wet(ASSEMBLY, f32::NAN), "NaN garde");
    assert_eq!(mouille(&world), f64::from(0.4f32));
    assert!(world.set_vehicle_wet(ASSEMBLY, 9.0));
    assert_eq!(mouille(&world), 1.0, "borné");
    assert!(world.set_vehicle_wet(ASSEMBLY, -3.0));
    assert_eq!(mouille(&world), 0.0, "borné");
    assert!(!monde().set_vehicle_wet(ASSEMBLY, 0.5), "pas de véhicule");
}

#[test]
fn adr176_d5_le_mouille_se_relit_dans_le_bloc_d_etat_et_se_rend() {
    let (mut world, _) = sur_le_plat(berline(), [300.0, 300.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    assert!(world.set_vehicle_wet(ASSEMBLY, 0.6));
    avancer(&mut world, 1.0);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(etat.wet, f64::from(0.6f32));
    let bloc = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(etat.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let octets = bloc.encode();
    assert_eq!(octets.len() % 8, 0, "un bloc reste un multiple de 8");
    let relu = ax_physics::state::AssemblyState::decode(&octets).expect("lisible");
    assert_eq!(relu.vehicle.as_ref(), Some(&etat), "le mouillé se relit");
    assert!(world.set_vehicle_wet(ASSEMBLY, 0.0));
    assert!(world.restore_vehicle(ASSEMBLY, &etat));
    assert_eq!(world.vehicle_snapshot(ASSEMBLY), Some(etat), "et se rend");
}

/// Le coût au natif de l'énergie, de l'usure et du mouillé (ADR-176, grille D7) : un pas de simulation d'un véhicule plein gaz,
/// avec et sans ces trois états. Une mesure, pas un test : `cargo test -p ax-physics --test vehicles --release -- --ignored
/// --nocapture adr176_cout`. Chaque configuration se joue sept fois ; la médiane et le minimum sont affichés, en nanosecondes par
/// pas.
#[test]
#[ignore = "mesure : à lancer à la main, en release"]
fn adr176_cout_de_l_energie_de_l_usure_et_du_mouille() {
    use std::time::Instant;

    fn pas(desc: VehicleDesc, contact: bool, mouille: f32) -> f64 {
        let (mut world, _) = sur_le_plat(desc, [400.0, 400.0], 1.0);
        conduire(&mut world, avec_contact(entree(1.0, 0.0, 0.0), contact));
        world.set_vehicle_wet(ASSEMBLY, mouille);
        avancer(&mut world, 1.0);
        let n = 2000;
        let debut = Instant::now();
        for _ in 0..n {
            world.advance(TICK);
        }
        debut.elapsed().as_nanos() as f64 / f64::from(n)
    }

    let mut tout = berline_a_reservoir();
    for roue in &mut tout.wheels {
        roue.wear_rate = 0.02;
        roue.wear_grip_loss = 0.4;
        roue.wet_grip = 1.2;
    }
    let configurations: [(&str, VehicleDesc, bool, f32); 4] = [
        ("sans rien (berline)", berline(), false, 0.0),
        (
            "energie (reservoir, batterie, demarreur)",
            berline_a_reservoir(),
            true,
            0.0,
        ),
        ("usure des pneus", berline_a_pneus_uses(0.02), false, 0.0),
        ("energie + usure + mouille a 0,5", tout, true, 0.5),
    ];
    for (nom, desc, contact, mouille) in configurations {
        let mut mesures: Vec<f64> = (0..7)
            .map(|_| pas(desc.clone(), contact, mouille))
            .collect();
        mesures.sort_by(|a, b| a.total_cmp(b));
        println!(
            "COUT {nom} : mediane {:.0} ns/pas, minimum {:.0} ns/pas",
            mesures[3], mesures[0]
        );
    }
}

/// Le coût au natif d'un sol dont chaque tuile porte plusieurs matériaux (ADR-180, précision 14d) : 128 véhicules sur un
/// sol plat de sections, en une boîte par section, en trois couches de trois colliders, et les trois couches en un seul
/// composé. Une mesure, pas un test : `cargo test -p ax-physics --test vehicles --release -- --ignored --nocapture
/// adr180_cout`.
#[test]
#[ignore = "mesure : à lancer à la main, en release"]
fn adr180_cout_d_un_sol_a_plusieurs_materiaux() {
    use ax_physics::{CompoundPart, Stage};
    use std::time::Instant;

    // Les couches d'un monde plat dans la section du sol, sur son épaisseur de quatre blocs : roche-mère, terre, herbe.
    const COUCHES: [(f32, f32, f32); 3] = [(0.0, 1.0, 0.9), (1.0, 3.0, 0.7), (3.0, 4.0, 0.8)];

    fn boite(bas: f32, haut: f32) -> (Vec3, Shape) {
        (
            Vec3::new(8.0, (bas + haut) * 0.5, 8.0),
            Shape::Cuboid {
                half_extents: [8.0, (haut - bas) * 0.5, 8.0],
            },
        )
    }

    fn colliders(forme: usize) -> Vec<BodyCollider> {
        let un = |centre: Vec3, shape: Shape, friction: f32| BodyCollider {
            shape,
            density: 1.0,
            material: contact(friction),
            translation: centre,
            rotation: Quat::IDENTITY,
        };
        match forme {
            0 => {
                let (centre, shape) = boite(0.0, 4.0);
                vec![un(centre, shape, 0.8)]
            }
            1 => COUCHES
                .iter()
                .map(|&(bas, haut, friction)| {
                    let (centre, shape) = boite(bas, haut);
                    un(centre, shape, friction)
                })
                .collect(),
            _ => {
                let parts = COUCHES
                    .iter()
                    .map(|&(bas, haut, _)| {
                        let (translation, shape) = boite(bas, haut);
                        CompoundPart {
                            translation,
                            rotation: Quat::IDENTITY,
                            shape,
                        }
                    })
                    .collect();
                vec![un(Vec3::ZERO, Shape::Compound { parts }, 0.8)]
            }
        }
    }

    fn passe(forme: usize) -> (f64, f64, f64) {
        let mut world = monde();
        for x in 0..13 {
            for z in 0..7 {
                let tuile = world
                    .add_assembly(
                        BodyKind::Static,
                        Vec3::new(x as f32 * 16.0, 0.0, z as f32 * 16.0),
                        Quat::IDENTITY,
                        &colliders(forme),
                    )
                    .expect("tuile");
                world.set_collision_groups(tuile, CollisionGroups::WORLD_TILE);
            }
        }
        let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
        let mut handles = Vec::new();
        for rang in 0..128u32 {
            let position = Vec3::new(
                10.0 + (rang % 16) as f32 * 12.0,
                4.0 + hauteur_equilibre(),
                10.0 + (rang / 16) as f32 * 12.0,
            );
            let chassis = world
                .add_assembly(
                    BodyKind::Dynamic,
                    position,
                    Quat::IDENTITY,
                    &[collider(DEMI, MASSE / volume, 0.5)],
                )
                .expect("châssis");
            let montures: Vec<WheelMount> = QUATRE
                .iter()
                .map(|&(x, z)| WheelMount {
                    body: 0,
                    center: Vec3::new(x, -REPOS, z),
                })
                .collect();
            let handle = Handle::new(rang + 1, 1);
            world.attach_vehicle(
                handle,
                &[chassis],
                berline(),
                &montures,
                &[],
                &[],
                CollisionGroups::ALL,
            );
            handles.push(handle);
        }
        // En cercle, lentement : chacun reste sur son carré de sol.
        for &handle in &handles {
            world.set_vehicle_input(handle, &entree(0.15, 0.0, 1.0), true);
        }
        avancer(&mut world, 5.0);
        let n = 600;
        let (mut integration, mut vehicules) = (0u64, 0u64);
        let debut = Instant::now();
        for _ in 0..n {
            world.advance(TICK);
            integration += world.stage_duration(Stage::Integration);
            vehicules += world.stage_duration(Stage::Vehicles);
        }
        let total = debut.elapsed().as_nanos() as f64 / f64::from(n) / 1e6;
        (
            total,
            integration as f64 / f64::from(n) / 1e6,
            vehicules as f64 / f64::from(n) / 1e6,
        )
    }

    let noms = [
        "une boite par section",
        "trois colliders par section",
        "un compose de trois boites",
    ];
    let mut mesures = [Vec::new(), Vec::new(), Vec::new()];
    // Les formes alternent : une dérive de la machine les touche toutes.
    for _ in 0..7 {
        for (forme, passes) in mesures.iter_mut().enumerate() {
            passes.push(passe(forme));
        }
    }
    for (nom, mut passes) in noms.into_iter().zip(mesures) {
        passes.sort_by(|a, b| a.0.total_cmp(&b.0));
        let (total, integration, vehicules) = passes[3];
        println!(
            "COUT {nom} : mediane {total:.3} ms/pas (minimum {:.3}), integration {integration:.3}, vehicules {vehicules:.3}",
            passes[0].0
        );
    }
}

#[test]
fn adr181_chaque_roue_rapporte_le_materiau_qu_elle_touche() {
    let materiau = |index: u16| ContactMaterial {
        index,
        ..contact(0.8)
    };
    // À gauche, une dalle d'une boîte au matériau 3 ; à droite, un champ de hauteurs à une cellule au matériau 5, dont
    // le dominant, 9, ne doit sortir nulle part.
    let mut world = monde();
    let dalle = |world: &mut PhysicsWorld, x: f32, shape: Shape, material: ContactMaterial| {
        world
            .add_assembly(
                BodyKind::Static,
                Vec3::new(x, 0.0, 0.0),
                Quat::IDENTITY,
                &[BodyCollider {
                    shape,
                    density: 1.0,
                    material,
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("sol")
    };
    let boite = Shape::Cuboid {
        half_extents: [10.0, 0.5, 40.0],
    };
    let gauche = dalle(&mut world, -10.0, boite, materiau(3));
    // La boîte a son dessus à y = 0,5 : le champ s'y tient aussi.
    let champ = Shape::Heightfield {
        rows: 2,
        cols: 2,
        heights: vec![0.5; 4],
        scale: [20.0, 1.0, 80.0],
    };
    let champ = dalle(&mut world, 10.0, champ, materiau(9));
    let cellules = CellMaterials::new(1, [20.0, 80.0], vec![materiau(5)]).expect("cellule");
    world.set_cell_materials(champ, cellules);
    let v = poser(
        &mut world,
        Vec3::new(0.0, 0.5 + hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
        berline(),
        &QUATRE,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    let materiaux = |world: &PhysicsWorld| {
        world
            .wheel_reports()
            .iter()
            .map(|roue| roue.material)
            .collect::<Vec<_>>()
    };
    // QUATRE : gauche, droite, gauche, droite.
    assert_eq!(materiaux(&world), vec![3, 5, 3, 5]);
    // Le sol retiré, les roues en l'air n'en touchent aucun.
    world.remove_body(gauche);
    world.remove_body(champ);
    avancer(&mut world, 0.05);
    assert!(world.pose(v).is_some());
    assert_eq!(materiaux(&world), vec![NO_MATERIAL; 4]);
}

// --- ADR-182 D3 : les moteurs électriques. ---

/// Une berline électrique : un moteur sur les deux roues arrière, tirant la réserve de rang 0 (kWh), sans moteur à
/// combustion, boîte directe.
fn electrique_pure(capacite: f32) -> VehicleDesc {
    let mut d = berline();
    d.flags = vehicle_flags::POWERTRAIN | vehicle_flags::NO_ENGINE;
    d.transmission.kind = transmission_kind::DIRECT;
    d.transmission.final_drive = 1.0;
    d.torque_curve.clear();
    d.gears.clear();
    d.energy = EnergyDesc {
        capacities: [capacite, 0.0, 0.0, 0.0],
        ..EnergyDesc::NONE
    };
    d.motors = vec![MotorDesc {
        store: 0,
        coupling: motor_coupling::WHEELS,
        wheels: 0b1100,
        max_rpm: 9000.0,
        efficiency: 0.9,
        ratio: 8.0,
        regen_lift_off: 20.0,
        regen_brake: 60.0,
        regen_efficiency: 0.7,
        torque_curve: vec![[0.0, 150.0], [4000.0, 150.0], [9000.0, 60.0]],
    }];
    d
}

/// L'entrée, le premier moteur électrique autorisé.
fn moteur_autorise(e: VehicleInput) -> VehicleInput {
    VehicleInput {
        native_flags: native_input_flags::motor(0),
        ..e
    }
}

fn rapport(world: &PhysicsWorld) -> VehicleReport {
    world.vehicle_reports()[0]
}

fn reserve(world: &PhysicsWorld) -> f64 {
    world
        .vehicle_snapshot(ASSEMBLY)
        .expect("véhicule")
        .energy
        .stores[0]
}

/// L'énergie cinétique de translation du châssis, en kWh.
fn cinetique(vitesse: f32) -> f64 {
    0.5 * f64::from(MASSE) * f64::from(vitesse * vitesse) / 3.6e6
}

#[test]
fn adr182_d3_un_vehicule_electrique_roule_sur_sa_reserve_et_paie_la_puissance() {
    let (mut world, v) = sur_le_plat(electrique_pure(50.0), [400.0, 400.0], 1.0);
    conduire(&mut world, moteur_autorise(entree(1.0, 0.0, 0.0)));
    let mut par_les_rapports = 0.0f64;
    for _ in 0..240 {
        world.advance(TICK);
        par_les_rapports += f64::from(rapport(&world).motor_power[0]) * f64::from(TICK) / 3600.0;
    }
    let vitesse = vers_l_avant(&world, v);
    assert!(vitesse > 5.0, "il roule : {vitesse}");
    let tiree = 50.0 - reserve(&world);
    // La puissance rapportée est celle du dernier sous-pas de chaque tick : à quelques pour cent près.
    assert!(
        (par_les_rapports - tiree).abs() < tiree * 0.05,
        "rapportée {par_les_rapports}, tirée {tiree}"
    );
    let mecanique = tiree * 0.9;
    assert!(
        mecanique > cinetique(vitesse) && mecanique < cinetique(vitesse) * 1.6,
        "le travail du moteur couvre l'élan et les pertes : {mecanique} pour {}",
        cinetique(vitesse)
    );
    let r = rapport(&world);
    let attendu = vitesse / RAYON * 8.0 * 60.0 / std::f32::consts::TAU;
    assert!(
        (r.motor_rpm[0] - attendu).abs() < attendu * 0.15,
        "le régime suit les roues : {} pour {attendu}",
        r.motor_rpm[0]
    );
    assert_eq!(r.rpm, 0.0, "aucun moteur à combustion");
    assert_eq!(r.flags & vehicle_report_flags::RUNNING, 0);
}

#[test]
fn adr182_d3_sans_autorisation_ou_a_vide_le_moteur_ne_donne_rien() {
    let (mut world, v) = sur_le_plat(electrique_pure(50.0), [400.0, 400.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 2.0);
    assert!(vers_l_avant(&world, v).abs() < 0.05, "sans autorisation");
    assert_eq!(reserve(&world), 50.0);

    let (mut world, v) = sur_le_plat(electrique_pure(50.0), [400.0, 400.0], 1.0);
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.0, f32::NAN, f32::NAN, f32::NAN]));
    conduire(&mut world, moteur_autorise(entree(1.0, 0.0, 0.0)));
    avancer(&mut world, 2.0);
    assert!(vers_l_avant(&world, v).abs() < 0.05, "réserve vide");
    assert_eq!(reserve(&world), 0.0);
}

#[test]
fn adr182_d3_au_lever_de_pied_il_recupere_sans_jamais_repartir_en_arriere() {
    let lancer = |d: VehicleDesc| {
        let (mut world, v) = sur_le_plat(d, [400.0, 400.0], 1.0);
        conduire(&mut world, moteur_autorise(entree(1.0, 0.0, 0.0)));
        avancer(&mut world, 4.0);
        // La réserve à demi : de la place pour récupérer.
        assert!(world.set_vehicle_energy(ASSEMBLY, [25.0, f32::NAN, f32::NAN, f32::NAN]));
        conduire(&mut world, moteur_autorise(VehicleInput::NONE));
        (world, v)
    };
    let (mut world, v) = lancer(electrique_pure(50.0));
    let mut sans = electrique_pure(50.0);
    sans.motors[0].regen_lift_off = 0.0;
    sans.motors[0].regen_brake = 0.0;
    let (mut libre, v_libre) = lancer(sans);
    let au_lacher = vers_l_avant(&world, v);
    world.advance(TICK);
    assert!(
        rapport(&world).motor_power[0] < 0.0,
        "il rend de la puissance"
    );
    libre.advance(TICK);
    assert_eq!(
        rapport(&libre).motor_power[0],
        0.0,
        "sans récupération, rien"
    );
    avancer(&mut libre, 2.0);
    let mut le_plus_bas = f32::MAX;
    for _ in 0..120 {
        world.advance(TICK);
        le_plus_bas = le_plus_bas.min(vers_l_avant(&world, v));
    }
    assert!(
        vers_l_avant(&world, v) < vers_l_avant(&libre, v_libre) - 0.5,
        "la récupération freine : {} contre {}",
        vers_l_avant(&world, v),
        vers_l_avant(&libre, v_libre)
    );
    for _ in 0..2400 {
        world.advance(TICK);
        le_plus_bas = le_plus_bas.min(vers_l_avant(&world, v));
    }
    assert!(le_plus_bas > -0.05, "jamais en arrière : {le_plus_bas}");
    assert!(
        vers_l_avant(&world, v).abs() < 0.3,
        "arrêté : {}",
        vers_l_avant(&world, v)
    );
    let rendue = reserve(&world) - 25.0;
    assert!(
        rendue > cinetique(au_lacher) * 0.2 && rendue < cinetique(au_lacher) * 0.8,
        "une part de l'élan revient : {rendue} pour {}",
        cinetique(au_lacher)
    );
}

#[test]
fn adr182_d3_le_frein_recupere_davantage_et_une_reserve_pleine_ne_recupere_rien() {
    let lancer = |plein: bool| {
        let (mut world, v) = sur_le_plat(electrique_pure(50.0), [400.0, 400.0], 1.0);
        conduire(&mut world, moteur_autorise(entree(1.0, 0.0, 0.0)));
        avancer(&mut world, 4.0);
        let contenu = if plein { 50.0 } else { 25.0 };
        assert!(world.set_vehicle_energy(ASSEMBLY, [contenu, f32::NAN, f32::NAN, f32::NAN]));
        (world, v)
    };
    let (mut pied, _) = lancer(false);
    conduire(&mut pied, moteur_autorise(VehicleInput::NONE));
    pied.advance(TICK);
    let (mut frein, _) = lancer(false);
    conduire(&mut frein, moteur_autorise(entree(0.0, 0.5, 0.0)));
    frein.advance(TICK);
    assert!(
        rapport(&frein).motor_power[0] < rapport(&pied).motor_power[0] * 1.5,
        "la pédale ajoute de la récupération : {} contre {}",
        rapport(&frein).motor_power[0],
        rapport(&pied).motor_power[0]
    );
    let (mut plein, _) = lancer(true);
    conduire(&mut plein, moteur_autorise(VehicleInput::NONE));
    avancer(&mut plein, 1.0);
    assert_eq!(rapport(&plein).motor_power[0], 0.0, "plein : rien");
    assert_eq!(reserve(&plein), 50.0);
}

#[test]
fn adr182_d3_un_moteur_sur_la_boite_avance_et_recule_avec_le_rapport_engage() {
    let mut d = electrique_pure(50.0);
    d.transmission = berline().transmission;
    d.gears = berline().gears;
    d.motors[0].coupling = motor_coupling::TRANSMISSION;
    d.motors[0].wheels = 0;
    d.motors[0].ratio = 0.0;
    let (mut world, v) = sur_le_plat(d, [400.0, 400.0], 1.0);
    conduire(&mut world, moteur_autorise(entree(0.6, 0.0, 0.0)));
    avancer(&mut world, 3.0);
    assert!(vers_l_avant(&world, v) > 3.0, "{}", vers_l_avant(&world, v));
    assert!(rapport(&world).motor_rpm[0] > 100.0);
    assert!(reserve(&world) < 50.0);
    // Le frein tenu à l'arrêt engage la marche arrière ; il devient alors l'accélérateur (ADR-159 D6).
    conduire(&mut world, moteur_autorise(entree(0.0, 0.6, 0.0)));
    avancer(&mut world, 12.0);
    assert!(
        vers_l_avant(&world, v) < -1.0,
        "en arrière : {}",
        vers_l_avant(&world, v)
    );
    assert_eq!(rapport(&world).gear, -1);
}

// --- ADR-182 D4 : l'hybride, paramètre et prolongateur d'autonomie. ---

/// Une berline électrique à prolongateur : le moteur à combustion de la berline brûle la réserve de rang 1 et charge
/// la batterie de rang 0 (petite, pour la voir se remplir en quelques secondes) entre 30 % et 60 %.
fn a_prolongateur() -> VehicleDesc {
    let mut d = electrique_pure(0.05);
    let thermique = berline();
    d.flags = vehicle_flags::POWERTRAIN;
    d.engine = thermique.engine;
    d.torque_curve = thermique.torque_curve;
    d.energy = EnergyDesc {
        capacities: [0.05, 40.0, 0.0, 0.0],
        fuel_store: 1,
        consumption: vec![[0.0, 2.0], [1.0, 20.0]],
        ..EnergyDesc::NONE
    };
    d.generator = Some(GeneratorDesc {
        store: 0,
        power_kw: 30.0,
        efficiency: 0.9,
        start_below: 0.3,
        stop_above: 0.6,
    });
    d
}

/// Le moteur à combustion tourne, d'après le rapport ; un véhicule endormi n'en rapporte pas.
fn tourne(world: &PhysicsWorld) -> bool {
    world
        .vehicle_reports()
        .first()
        .is_some_and(|r| r.flags & vehicle_report_flags::RUNNING != 0)
}

fn contenus(world: &PhysicsWorld) -> [f64; 4] {
    world
        .vehicle_snapshot(ASSEMBLY)
        .expect("véhicule")
        .energy
        .stores
}

#[test]
fn adr182_d4_le_prolongateur_charge_entre_ses_seuils_sans_entrainer_les_roues() {
    let (mut world, v) = sur_le_plat(a_prolongateur(), [400.0, 400.0], 1.0);
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.01, f32::NAN, f32::NAN, f32::NAN]));
    // Un coup de frein réveille le véhicule ; ensuite aucune pédale : seul le prolongateur travaille, et il le tient
    // éveillé jusqu'à son seuil haut.
    conduire(&mut world, moteur_autorise(entree(0.0, 1.0, 0.0)));
    world.advance(TICK);
    assert_ne!(
        rapport(&world).flags & vehicle_report_flags::RUNNING,
        0,
        "sous 30 % : il démarre"
    );
    conduire(&mut world, moteur_autorise(VehicleInput::NONE));
    for _ in 0..30 {
        world.advance(TICK);
    }
    let r = rapport(&world);
    assert!(
        r.rpm > 1000.0,
        "il tourne à son régime de puissance : {}",
        r.rpm
    );
    assert!(
        r.load > 0.0 && r.load <= 1.0,
        "sa charge est sa puissance : {}",
        r.load
    );
    let mut arrete_a = None;
    for _ in 0..600 {
        world.advance(TICK);
        // Arrêté, il laisse le véhicule s'endormir : il n'y a alors plus de rapport.
        if !tourne(&world) {
            arrete_a = Some(contenus(&world)[0] / 0.05);
            break;
        }
    }
    let seuil = arrete_a.expect("il s'arrête au seuil haut");
    assert!(
        (0.6..0.66).contains(&seuil),
        "arrêt au-dessus de 60 % : {seuil}"
    );
    let apres = contenus(&world);
    assert!(apres[1] < 40.0, "il a brûlé du carburant");
    assert!(
        vers_l_avant(&world, v).abs() < 0.05,
        "les roues ne sont pas entraînées : {}",
        vers_l_avant(&world, v)
    );
    // Entre les deux seuils, réveillé, il reste arrêté.
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.022, f32::NAN, f32::NAN, f32::NAN]));
    conduire(&mut world, moteur_autorise(entree(0.0, 1.0, 0.0)));
    world.advance(TICK);
    assert!(!tourne(&world), "44 % : pas encore");
    // Carburant vide : sous le seuil, il ne charge pas.
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.01, 0.0, f32::NAN, f32::NAN]));
    conduire(&mut world, moteur_autorise(VehicleInput::NONE));
    conduire(&mut world, moteur_autorise(entree(0.0, 1.0, 0.0)));
    avancer(&mut world, TICK);
    assert!(!tourne(&world), "sans carburant");
    assert_eq!(contenus(&world)[0], f64::from(0.01_f32));
}

#[test]
fn adr182_d4_l_etat_du_prolongateur_se_sauve_et_se_rejoue() {
    let (mut world, _) = sur_le_plat(a_prolongateur(), [400.0, 400.0], 1.0);
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.01, f32::NAN, f32::NAN, f32::NAN]));
    conduire(&mut world, moteur_autorise(entree(0.0, 1.0, 0.0)));
    world.advance(TICK);
    conduire(&mut world, moteur_autorise(VehicleInput::NONE));
    avancer(&mut world, 0.5);
    // Au-dessus du seuil bas, sous le seuil haut : il charge parce qu'il avait commencé.
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.02, f32::NAN, f32::NAN, f32::NAN]));
    avancer(&mut world, TICK);
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(etat.generating, "40 % : il continue");
    avancer(&mut world, 0.3);
    let reference = contenus(&world);
    assert!(world.restore_vehicle(ASSEMBLY, &etat));
    avancer(&mut world, 0.3);
    assert_eq!(contenus(&world), reference, "rejoué à l'identique");
}

#[test]
fn adr182_d4_le_couple_d_un_moteur_se_regle_et_se_coupe() {
    let rouler = |couple: f32| {
        let (mut world, v) = sur_le_plat(electrique_pure(50.0), [400.0, 400.0], 1.0);
        let mut reglage = ax_vehicle::tuning::Tuning::base();
        reglage.motors[0] = couple;
        assert_eq!(world.set_vehicle_tuning(ASSEMBLY, &reglage), Some(()));
        conduire(&mut world, moteur_autorise(entree(1.0, 0.0, 0.0)));
        avancer(&mut world, 3.0);
        vers_l_avant(&world, v)
    };
    let base = rouler(f32::NAN);
    assert!(rouler(0.0).abs() < 0.05, "coupé");
    assert!(rouler(300.0) > base * 1.4, "doublé");
    assert!(
        (rouler(150.0) - base).abs() < 1e-4,
        "le pic de la courbe est la base"
    );
}

#[test]
fn adr182_d4_en_parallele_les_couples_s_additionnent() {
    let rouler = |autorise: bool| {
        let mut d = berline();
        d.energy = EnergyDesc {
            capacities: [10.0, 0.0, 0.0, 0.0],
            ..EnergyDesc::NONE
        };
        d.motors = electrique_pure(10.0).motors;
        let (mut world, v) = sur_le_plat(d, [400.0, 400.0], 1.0);
        let e = entree(0.5, 0.0, 0.0);
        conduire(&mut world, if autorise { moteur_autorise(e) } else { e });
        avancer(&mut world, 3.0);
        (vers_l_avant(&world, v), contenus(&world)[0])
    };
    let (thermique, pleine) = rouler(false);
    let (hybride, entamee) = rouler(true);
    assert!(hybride > thermique + 1.0, "{hybride} contre {thermique}");
    assert_eq!(pleine, 10.0, "sans autorisation, rien ne sort");
    assert!(entamee < 10.0);
}

/// La durée de l'étape des véhicules, en microsecondes par tick, sur 5 000 ticks pleins gaz.
fn cout_des_vehicules(desc: VehicleDesc, entree_tenue: VehicleInput) -> f64 {
    use ax_physics::Stage;
    let prolongateur = desc.generator.is_some();
    let (mut world, _) = sur_le_plat(desc, [4000.0, 4000.0], 1.0);
    if prolongateur {
        // La batterie sous son seuil : le prolongateur tourne pendant toute la mesure.
        assert!(world.set_vehicle_energy(ASSEMBLY, [100.0, f32::NAN, f32::NAN, f32::NAN]));
    }
    conduire(&mut world, entree_tenue);
    avancer(&mut world, 1.0);
    let n = 5_000u32;
    let mut vehicules = 0u64;
    for _ in 0..n {
        world.advance(TICK);
        vehicules += world.stage_duration(Stage::Vehicles);
    }
    vehicules as f64 / f64::from(n) / 1e3
}

#[test]
#[ignore = "mesure : à lancer à la main, en release"]
fn adr182_cout_des_moteurs_electriques_et_du_prolongateur() {
    let quatre = {
        let mut d = electrique_pure(1000.0);
        let un = d.motors[0].clone();
        d.motors = (0..4)
            .map(|rank| MotorDesc {
                wheels: 1 << rank,
                ..un.clone()
            })
            .collect();
        d
    };
    let mut hybride = a_prolongateur();
    hybride.energy.capacities[0] = 1000.0;
    hybride.energy.capacities[1] = 1000.0;
    let plein = entree(1.0, 0.0, 0.0);
    let avec = VehicleInput {
        native_flags: native_input_flags::MOTORS,
        ..plein
    };
    // Les mêmes cas en alternance, sept fois : le minimum de chacun écarte le bruit de la machine.
    let mut mesures = [f64::MAX; 4];
    for _ in 0..7 {
        for (rang, mesure) in mesures.iter_mut().enumerate() {
            let valeur = match rang {
                0 => cout_des_vehicules(berline(), plein),
                1 => cout_des_vehicules(electrique_pure(1000.0), moteur_autorise(plein)),
                2 => cout_des_vehicules(quatre.clone(), avec),
                _ => cout_des_vehicules(hybride.clone(), moteur_autorise(plein)),
            };
            *mesure = mesure.min(valeur);
        }
    }
    println!(
        "étape des véhicules, µs/tick : thermique {:.2}, un moteur {:.2}, quatre moteurs {:.2}, hybride série {:.2}",
        mesures[0], mesures[1], mesures[2], mesures[3]
    );
}

// --- R-1061, ADR-159 D5 : l'anti-roulis. ---

/// La berline aux deux essieux déclarés, d'anti-roulis `raideur` sur chacun.
fn a_essieux(raideur: f32) -> VehicleDesc {
    let mut d = berline();
    for (rang, roue) in d.wheels.iter_mut().enumerate() {
        roue.axle = u16::from(rang >= 2);
        roue.suspension.anti_roll = raideur;
    }
    d
}

/// Le roulis, en radians : l'angle du haut du véhicule avec la verticale, autour de son avant.
fn roulis(world: &PhysicsWorld, v: BodyId) -> f32 {
    let rotation = world.pose(v).expect("pose").rotation;
    let droite = rotation * Vec3::X;
    droite.y.asin()
}

/// Le plus grand roulis d'un virage tenu à droite après quatre secondes de ligne droite.
fn roulis_en_virage(desc: VehicleDesc) -> f32 {
    let (mut world, v) = sur_le_plat(desc, [400.0, 400.0], 1.0);
    conduire(&mut world, entree(0.5, 0.0, 0.0));
    avancer(&mut world, 4.0);
    conduire(&mut world, entree(0.3, 0.0, 0.35));
    let mut pire = 0.0f32;
    for _ in 0..90 {
        world.advance(TICK);
        pire = pire.max(roulis(&world, v).abs());
    }
    pire
}

#[test]
fn r1061_l_anti_roulis_d_un_essieu_redresse_en_virage() {
    let sans = roulis_en_virage(a_essieux(0.0));
    let avec = roulis_en_virage(a_essieux(25.0));
    assert!(sans > 0.02, "le virage fait pencher : {sans}");
    assert!(
        avec < sans * 0.75,
        "l'anti-roulis redresse : {avec} contre {sans}"
    );
}

#[test]
fn r1061_sans_essieu_declare_ou_a_plat_l_anti_roulis_ne_change_rien() {
    // À l'arrêt sur le plat, les deux roues d'un essieu sont aussi comprimées : rien ne passe de l'une à l'autre.
    let poser_au_repos = |raideur: f32| {
        let (mut world, v) = sur_le_plat(a_essieux(raideur), [20.0, 20.0], 1.0);
        avancer(&mut world, 1.0);
        world.pose(v).expect("pose").translation.y
    };
    assert!((poser_au_repos(0.0) - poser_au_repos(25.0)).abs() < 1e-4);
    // Un essieu qui n'a qu'une roue déclarée ne reçoit rien : l'anti-roulis ne se devine pas.
    let seul = |raideur: f32| {
        let mut d = a_essieux(raideur);
        d.wheels[1].axle = NONE_U16;
        d.wheels[3].axle = NONE_U16;
        roulis_en_virage(d)
    };
    assert_eq!(seul(0.0), seul(25.0));
}

// --- CAP-53 : ce que la fréquence des sous-pas change, en précision et en coût. ---

/// La durée d'un tick de jeu, que le pilote donne au monde.
const TICK_DE_JEU: f32 = 0.05;

/// Un monde au pas physique `dt`, une dalle, et des berlines écartées de dix blocs, la première à l'origine.
fn monde_au_pas(dt: f32, vehicules: u32) -> (PhysicsWorld, Vec<BodyId>) {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(dt, 8).expect("pas autorisé"));
    dalle(&mut world, 0.0, 0.0, 0.0, [4000.0, 4000.0], 1.0);
    let mut poses = Vec::new();
    for rang in 0..vehicules {
        let handle = Handle {
            index: 1 + rang,
            generation: 1,
        };
        let at = Vec3::new(rang as f32 * 10.0, hauteur_equilibre(), 0.0);
        poses.push(poser_sous(
            &mut world,
            handle,
            at,
            Quat::IDENTITY,
            berline(),
            &QUATRE,
        ));
        assert_eq!(
            world.set_vehicle_input(handle, &VehicleInput::NONE, true),
            Some(false)
        );
    }
    for _ in 0..20 {
        world.advance(TICK_DE_JEU);
    }
    (world, poses)
}

/// Le scénario d'une berline au pas `dt` : tremblement au repos (mm), temps pour 20 m/s (s), distance d'arrêt depuis
/// là (m), puis position (m) et cap (degrés) après un virage de trois secondes.
fn scenario(dt: f32) -> (f32, f32, f32, [f32; 2], f32) {
    let (mut world, v) = monde_au_pas(dt, 1);
    let v = v[0];
    // Un conducteur au frein à main tient la berline éveillée sans la faire reculer : son tremblement se mesure, pas
    // son sommeil.
    conduire(
        &mut world,
        VehicleInput {
            handbrake: 1.0,
            ..VehicleInput::NONE
        },
    );
    let hauteurs: Vec<f32> = (0..40)
        .map(|_| {
            world.advance(TICK_DE_JEU);
            world.pose(v).expect("pose").translation.y
        })
        .collect();
    let moyenne = hauteurs.iter().sum::<f32>() / hauteurs.len() as f32;
    let tremblement = hauteurs
        .iter()
        .map(|y| (y - moyenne).abs())
        .fold(0.0, f32::max)
        * 1e3;
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    let mut t20 = f32::NAN;
    let mut avant = 0.0;
    for tick in 1..600 {
        world.advance(TICK_DE_JEU);
        let vitesse = vers_l_avant(&world, v);
        if vitesse >= 20.0 {
            t20 = (tick as f32 - (vitesse - 20.0) / (vitesse - avant)) * TICK_DE_JEU;
            break;
        }
        avant = vitesse;
    }
    let depart = world.pose(v).expect("pose").translation.z;
    conduire(&mut world, entree(0.0, 1.0, 0.0));
    for _ in 0..200 {
        world.advance(TICK_DE_JEU);
        if vers_l_avant(&world, v) < 0.05 {
            break;
        }
    }
    let arret = depart - world.pose(v).expect("pose").translation.z;
    conduire(&mut world, entree(0.5, 0.0, 0.0));
    for _ in 0..80 {
        world.advance(TICK_DE_JEU);
    }
    conduire(&mut world, entree(0.3, 0.0, 0.35));
    for _ in 0..60 {
        world.advance(TICK_DE_JEU);
    }
    let fin = world.pose(v).expect("pose").translation;
    (
        tremblement,
        t20,
        arret,
        [fin.x, fin.z],
        cap(&world, v).to_degrees(),
    )
}

/// Le temps réel d'un tick de jeu pour 32 berlines à plein gaz, en millisecondes ; le minimum de cinq passes.
fn cout_au_pas(dt: f32) -> f64 {
    (0..5)
        .map(|_| {
            let (mut world, poses) = monde_au_pas(dt, 32);
            for rang in 0..poses.len() as u32 {
                let handle = Handle {
                    index: 1 + rang,
                    generation: 1,
                };
                assert_eq!(
                    world.set_vehicle_input(handle, &entree(0.5, 0.0, 0.2), true),
                    Some(false)
                );
            }
            let debut = std::time::Instant::now();
            for _ in 0..400 {
                world.advance(TICK_DE_JEU);
            }
            debut.elapsed().as_secs_f64() * 1e3 / 400.0
        })
        .fold(f64::MAX, f64::min)
}

#[test]
#[ignore = "mesure : à lancer à la main, en release"]
fn cap53_frequences_des_sous_pas() {
    for hz in [30.0f32, 60.0, 120.0] {
        let (tremblement, t20, arret, fin, cap) = scenario(1.0 / hz);
        println!(
            "CAP53 physique {hz:>3} Hz : tremblement {tremblement:.3} mm, 20 m/s en {t20:.3} s, arrêt {arret:.3} m, \
             virage fini en ({:.3}, {:.3}) cap {cap:.2} deg, 32 véhicules {:.3} ms/tick",
            fin[0],
            fin[1],
            cout_au_pas(1.0 / hz)
        );
    }
}

#[test]
fn adr183_d3_un_vehicule_fige_ne_roule_pas_et_ne_consomme_rien() {
    let (mut world, v) = sur_le_plat(electrique_pure(50.0), [400.0, 400.0], 1.0);
    world.set_body_identity(v, ASSEMBLY, 0);
    conduire(&mut world, moteur_autorise(entree(1.0, 0.0, 0.0)));
    avancer(&mut world, 2.0);
    assert!(vers_l_avant(&world, v) > 3.0, "il roule");

    assert!(world.set_frozen(ASSEMBLY, true));
    let pose = world.pose(v).expect("pose");
    let pleine = reserve(&world);
    avancer(&mut world, 1.0);
    let apres = world.pose(v).expect("pose");
    assert!(
        (apres.translation - pose.translation).length() < 1.0e-5,
        "figé, il ne bouge plus : {:?} puis {:?}",
        pose.translation,
        apres.translation
    );
    // Le solveur déduit la vitesse d'un corps cinématique de sa pose suivante : un bruit d'arrondi.
    let bruit = world.velocity(v).expect("vitesse").length();
    assert!(bruit < 1.0e-3, "à l'arrêt : {bruit}");
    assert_eq!(reserve(&world), pleine, "rien ne se consomme");
    let r = rapport(&world);
    assert_eq!(r.motor_power[0], 0.0);
    assert_eq!(r.motor_rpm[0], 0.0);
    assert_eq!(r.load, 0.0);
    let roues = world.wheel_reports();
    assert_eq!(roues.len(), 4, "ses roues restent rapportées, à l'arrêt");
    assert!(roues.iter().all(|roue| roue.spin_speed == 0.0));

    assert!(world.set_frozen(ASSEMBLY, false));
    assert_eq!(
        world.velocity(v).expect("vitesse"),
        Vec3::ZERO,
        "défigé, il repart à l'arrêt"
    );
    avancer(&mut world, 1.0);
    assert!(vers_l_avant(&world, v) > 1.0, "le conducteur le relance");
}

#[test]
fn adr183_d3_un_moteur_a_combustion_fige_ne_tourne_pas() {
    let (mut world, v) = sur_le_plat(berline(), [400.0, 400.0], 1.0);
    world.set_body_identity(v, ASSEMBLY, 0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    assert!(rapport(&world).rpm > 0.0);
    assert!(world.set_frozen(ASSEMBLY, true));
    avancer(&mut world, 0.5);
    let r = rapport(&world);
    assert_eq!(r.rpm, 0.0);
    assert_eq!(r.flags & vehicle_report_flags::RUNNING, 0);
    assert!(world.set_frozen(ASSEMBLY, false));
    avancer(&mut world, 0.5);
    assert!(rapport(&world).rpm > 0.0, "il tourne de nouveau");
}

/// Un véhicule lancé puis suspendu, comme à un chargement ou une reliure (ADR-153 D4) : sa vitesse est mise de côté.
fn lance_puis_suspendu() -> (PhysicsWorld, BodyId, f32) {
    let (mut world, v) = sur_le_plat(berline(), [400.0, 400.0], 1.0);
    world.set_body_identity(v, ASSEMBLY, 0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 3.0);
    let avant = vers_l_avant(&world, v);
    assert!(avant > 3.0, "lancé : {avant}");
    conduire(&mut world, VehicleInput::NONE);
    world.suspend_assembly(v);
    assert_eq!(world.is_sleeping(v), Some(true));
    (world, v, avant)
}

#[test]
fn adr153_d4_l_entree_qui_reveille_un_vehicule_suspendu_lui_rend_sa_vitesse() {
    let (mut world, v, avant) = lance_puis_suspendu();
    conduire(&mut world, entree(0.3, 0.0, 0.0));
    assert_eq!(
        world.is_sleeping(v),
        Some(false),
        "ADR-159 : une entrée qui fait bouger réveille"
    );
    avancer(&mut world, TICK);
    let apres = vers_l_avant(&world, v);
    assert!(
        apres > 0.9 * avant,
        "il repart avec sa vitesse : {avant} puis {apres}"
    );
}

#[test]
fn adr153_d4_le_conducteur_qui_commande_deja_reveille_un_vehicule_suspendu_avec_sa_vitesse() {
    let (mut world, v) = sur_le_plat(berline(), [400.0, 400.0], 1.0);
    world.set_body_identity(v, ASSEMBLY, 0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 3.0);
    let avant = vers_l_avant(&world, v);
    world.suspend_assembly(v);
    avancer(&mut world, TICK);
    let apres = vers_l_avant(&world, v);
    assert!(
        apres > 0.9 * avant,
        "il repart avec sa vitesse : {avant} puis {apres}"
    );
}

// --- T-329 : cent véhicules simultanés, budget respecté ou dégradation propre ---------------------
//
// La « dégradation propre » se lit dans le cahier des charges, pas dans le code : un palier à la fois, après
// trois fenêtres au-dessus du budget (R-1870, §25.6), avec sa cause (R-1880) ; elle endort, diffère, réduit la
// finesse, sans supprimer ni téléporter (R-1890) ; ce qu'elle dit endormi dort, et ce qui s'endort est dit ;
// hors du rayon et au-delà du plafond, rien ne se simule (R-612, R-613) ; au palier `SAFE`, seuls les conduits
// par un joueur sont simulés et répondent, les autres sont figés, signalés, et repartent avec leur vitesse
// (R-1892, R-1893) ; la remontée attend 30 s au calme, puis 10 s par palier.
//
// Le temps d'un tick est injecté — tant de nanosecondes par véhicule simulé —, jamais lu à l'horloge (R-2220) :
// l'essai ne dépend pas de la machine.

/// Cent véhicules (§12.9).
const CENT: u32 = 100;
/// Quatre joueurs au volant ; les autres véhicules ont un conducteur qui n'en est pas un (mod, mob).
const PILOTES: u32 = 4;
/// `budgets.sim_ns_per_tick` par défaut.
const BUDGET_NS: u64 = 3_000_000;
/// `budgets.max_active_bodies` de l'essai : au palier 3, 80 corps pour 100 véhicules.
const PLAFOND: usize = 160;
const TICK_SERVEUR: f32 = 1.0 / 20.0;

/// La flotte et ce qu'on a vu d'elle au tick précédent.
struct Flotte {
    driver: SimDriver,
    etats: Vec<BodyState>,
    /// La vitesse de chaque véhicule au dernier tick où il était éveillé.
    vitesse_eveillee: Vec<f32>,
    /// Le chemin parcouru par chaque véhicule depuis la dernière remise à zéro, en blocs.
    chemin: Vec<f64>,
    ticks: u64,
    transitions: Vec<(u64, DegradationTransition)>,
    /// Les joueurs au volant freinent.
    pilotes_freinent: bool,
}

fn handle(rang: u32) -> Handle {
    Handle::new(rang + 1, 1)
}

/// Les joueurs conduisent les véhicules du milieu de la grille.
fn est_pilote(rang: u32) -> bool {
    [44, 45, 54, 55].contains(&rang)
}

fn eveille(etat: &BodyState) -> bool {
    etat.flags & body_state_flags::SLEEPING == 0
}

fn vitesse(etat: &BodyState) -> f32 {
    Vec3::from_array(etat.lin_vel).length()
}

impl Flotte {
    /// Cent berlines sur une dalle, dix par rang tous les dix-huit blocs : les coins de la grille sont au-delà du rayon du palier 2.
    fn new() -> Self {
        let mut driver = SimDriver::with_settings(SimSettings {
            max_active_bodies: PLAFOND,
            sim_budget_ns: BUDGET_NS,
            ..SimSettings::default()
        });
        let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
        let montures: Vec<WheelMount> = QUATRE
            .iter()
            .map(|&(x, z)| WheelMount {
                body: 0,
                center: Vec3::new(x, -REPOS, z),
            })
            .collect();
        for rang in 0..CENT {
            let x = (f64::from(rang % 10) - 4.5) * 18.0;
            let z = (f64::from(rang / 10) - 4.5) * 18.0;
            let chassis = driver
                .create_assembly(
                    0,
                    handle(rang),
                    WorldTransform {
                        position: [x, f64::from(hauteur_equilibre()), z],
                        rotation: [0.0, 0.0, 0.0, 1.0],
                    },
                    BodyKind::Dynamic,
                    &[collider(DEMI, MASSE / volume, 0.5)],
                )
                .expect("châssis");
            driver.attach_vehicle(
                0,
                handle(rang),
                &[chassis],
                berline(),
                &montures,
                &[],
                &[],
                CollisionGroups::ALL,
            );
            if est_pilote(rang) {
                assert!(driver.set_piloted(handle(rang), true));
            }
        }
        dalle(
            driver.world_mut(0).expect("monde"),
            0.0,
            0.0,
            0.0,
            [200.0, 200.0],
            1.0,
        );
        let etats = Self::releves(&driver);
        Self {
            driver,
            etats,
            vitesse_eveillee: vec![0.0; CENT as usize],
            chemin: vec![0.0; CENT as usize],
            ticks: 0,
            transitions: Vec::new(),
            pilotes_freinent: false,
        }
    }

    /// Les états des véhicules, par rang : tous là, une fois chacun, finis (R-1890).
    fn releves(driver: &SimDriver) -> Vec<BodyState> {
        let mut etats = driver.collect_states();
        etats.sort_by_key(|etat| etat.handle.index);
        assert_eq!(etats.len(), CENT as usize, "aucun véhicule supprimé");
        for (rang, etat) in etats.iter().enumerate() {
            assert_eq!(etat.handle, handle(rang as u32));
            assert!(
                etat.position.iter().all(|v| v.is_finite())
                    && etat.lin_vel.iter().all(|v| v.is_finite()),
                "véhicule {rang} : {etat:?}"
            );
        }
        etats
    }

    /// Un tick du serveur, `par_vehicule` nanosecondes comptées par véhicule simulé ; juge ce qui doit tenir
    /// à chaque tick, quel que soit le palier.
    fn tick(&mut self, par_vehicule: u64) {
        self.ticks += 1;
        // Ce que le tick précédent a laissé : chaque conducteur roule en rond à 3 m/s.
        for (rang, etat) in self.etats.iter().enumerate() {
            let rang = rang as u32;
            let commande = if est_pilote(rang) && self.pilotes_freinent {
                entree(0.0, 1.0, 0.0)
            } else {
                entree(if vitesse(etat) < 3.0 { 0.4 } else { 0.0 }, 0.0, 1.0)
            };
            self.driver.world_mut(0).expect("monde").set_vehicle_input(
                handle(rang),
                &commande,
                true,
            );
        }
        // Le joueur du milieu et ceux qui conduisent : le rayon se mesure au plus proche (R-612).
        let mut observateurs = vec![DVec3::ZERO];
        observateurs.extend(
            self.etats
                .iter()
                .enumerate()
                .filter(|(rang, _)| est_pilote(*rang as u32))
                .map(|(_, etat)| DVec3::from_array(etat.position)),
        );
        self.driver.begin_tick();
        self.driver.set_observers(0, &observateurs);
        let activite = self.driver.manage_activity();
        self.driver.advance_all(TICK_SERVEUR);
        let apres = Self::releves(&self.driver);
        let simules = apres.iter().filter(|etat| eveille(etat)).count() as u64;
        let transition = self.driver.record_tick_duration(simules * par_vehicule);
        let niveau_du_tick = transition.map_or(self.driver.degradation_level(), |t| t.from);
        if let Some(transition) = transition {
            self.transitions.push((self.ticks, transition));
        }
        let evenements = self.driver.drain_events();
        let signales: BTreeSet<u32> = evenements
            .iter()
            .filter(|e| e.kind == event_kind::CLAMPED && e.data == event_data::CLAMPED_BUDGET)
            .map(|e| e.assembly_a.index - 1)
            .collect();
        let endormis: BTreeSet<u32> = evenements
            .iter()
            .filter(|e| e.kind == event_kind::SLEEP)
            .map(|e| e.assembly_a.index - 1)
            .collect();
        let tick = self.ticks;
        let degrade = niveau_du_tick != DegradationLevel::Normal;
        let rayon = if niveau_du_tick >= DegradationLevel::Degraded2 {
            96.0
        } else {
            128.0
        };
        for (rang, (avant, etat)) in self.etats.iter().zip(&apres).enumerate() {
            let rang = rang as u32;
            let ou = |quoi: &str| {
                format!("tick {tick}, palier {niveau_du_tick:?}, véhicule {rang} : {quoi}")
            };
            // R-1890 : rien n'est téléporté ni jeté en l'air.
            let pas = DVec3::from_array(etat.position) - DVec3::from_array(avant.position);
            let permis = f64::from((vitesse(avant).max(vitesse(etat)) + 1.0) * TICK_SERVEUR) + 0.05;
            assert!(
                pas.length() <= permis,
                "{}",
                ou(&format!("déplacé de {} blocs", pas.length()))
            );
            assert!(
                (0.4..2.0).contains(&etat.position[1]),
                "{}",
                ou(&format!("hauteur {}", etat.position[1]))
            );
            self.chemin[rang as usize] += pas.length();
            // Ce qui est dit endormi dort, et ce qui s'endort est dit (R-1880, R-1893).
            if signales.contains(&rang) || endormis.contains(&rang) {
                assert!(!eveille(etat), "{}", ou("signalé endormi, et simulé"));
            }
            if eveille(avant) && !eveille(etat) {
                assert!(degrade, "{}", ou("endormi au nominal"));
                assert!(
                    endormis.contains(&rang) && signales.contains(&rang),
                    "{}",
                    ou("endormi sans signal")
                );
            }
            if eveille(etat) {
                // R-612 : rien ne se simule au-delà du rayon de tout joueur.
                let distance = observateurs
                    .iter()
                    .map(|o| o.distance(DVec3::from_array(etat.position)))
                    .fold(f64::INFINITY, f64::min);
                assert!(
                    distance <= rayon + 1.0,
                    "{}",
                    ou(&format!("simulé à {distance} blocs, rayon {rayon}"))
                );
                // Un réveil rend la vitesse d'avant (R-1890, « elle diffère »).
                if !eveille(avant) {
                    let gardee = self.vitesse_eveillee[rang as usize];
                    assert!(
                        (vitesse(etat) - gardee).abs() < 1.0,
                        "{}",
                        ou(&format!(
                            "reparti à {} m/s au lieu de {gardee}",
                            vitesse(etat)
                        ))
                    );
                }
                self.vitesse_eveillee[rang as usize] = vitesse(etat);
            } else {
                // Un corps cinématique tenu par `SAFE` garde le bruit d'arrondi de rapier sur sa vitesse, un millimètre par
                // seconde à 80 blocs de l'origine : c'est sa position, plus bas, qui dit qu'il ne bouge pas.
                assert!(
                    vitesse(etat) < 0.01,
                    "{}",
                    ou(&format!("endormi et en mouvement : {} m/s", vitesse(etat)))
                );
                if !eveille(avant) {
                    assert!(pas.length() < 1.0e-6, "{}", ou("endormi et déplacé"));
                }
            }
        }
        // R-613 : le plafond de corps actifs, divisé par deux au palier 3.
        if niveau_du_tick >= DegradationLevel::Degraded3 {
            let actifs = apres.iter().filter(|etat| eveille(etat)).count();
            assert!(
                actifs <= PLAFOND / 2,
                "tick {tick} : {actifs} actifs pour un plafond de {}",
                PLAFOND / 2
            );
        }
        // R-1893 : en `SAFE`, les seuls conduits par un joueur ; les autres figés et signalés tels.
        if niveau_du_tick == DegradationLevel::Safe {
            assert_eq!(activite.safe_held, (CENT - PILOTES) as usize, "tick {tick}");
            for (rang, etat) in apres.iter().enumerate() {
                let pilote = est_pilote(rang as u32);
                assert_eq!(eveille(etat), pilote, "tick {tick}, véhicule {rang}");
                assert_eq!(
                    etat.flags & body_state_flags::SUSPENDED != 0,
                    !pilote,
                    "tick {tick}, véhicule {rang}"
                );
            }
        } else {
            assert_eq!(activite.safe_held, 0, "tick {tick}");
        }
        self.etats = apres;
    }

    fn jouer(&mut self, ticks: usize, par_vehicule: u64) {
        for _ in 0..ticks {
            self.tick(par_vehicule);
        }
    }

    fn niveau(&self) -> DegradationLevel {
        self.driver.degradation_level()
    }

    /// Joue jusqu'au palier voulu, en `max` ticks au plus.
    fn jusqu_a(&mut self, palier: DegradationLevel, par_vehicule: u64, max: usize) {
        for _ in 0..max {
            if self.niveau() == palier {
                return;
            }
            self.tick(par_vehicule);
        }
        assert_eq!(self.niveau(), palier, "pas atteint en {max} ticks");
    }
}

#[test]
fn t329_cent_vehicules_tiennent_le_budget_ou_se_degradent_proprement() {
    use DegradationLevel::{Degraded1, Degraded2, Degraded3, Normal, Safe};
    let mut flotte = Flotte::new();

    // Budget tenu : 20 µs par véhicule, 2 ms pour les cent. Rien ne se dégrade, tous roulent.
    flotte.jouer(4 * WINDOW_TICKS, 20_000);
    assert_eq!(flotte.niveau(), Normal);
    assert!(flotte.etats.iter().all(eveille), "les cent sont simulés");
    assert!(
        flotte.chemin.iter().all(|c| *c > 10.0),
        "les cent roulent : {:?}",
        flotte.chemin
    );

    // Surcharge : 40 µs par véhicule, 4 ms pour les cent. Les paliers descendent jusqu'à `SAFE`.
    flotte.jusqu_a(Safe, 40_000, 20 * WINDOW_TICKS);
    flotte.chemin.fill(0.0);
    flotte.jouer(WINDOW_TICKS, 40_000);
    // R-1892 : jouable — les joueurs roulent, leur frein répond, les figés ne bougent pas.
    for (rang, chemin) in flotte.chemin.iter().enumerate() {
        if est_pilote(rang as u32) {
            assert!(*chemin > 10.0, "le joueur {rang} roule : {chemin}");
        } else {
            assert!(*chemin < 1.0e-3, "le figé {rang} ne bouge pas : {chemin}");
        }
    }
    // Le frein d'un joueur répond (R-1892) : une demi-seconde suffit à le presque arrêter. Plus longtemps, la boîte
    // automatique passerait la marche arrière.
    let allure: Vec<f32> = [44usize, 45, 54, 55]
        .iter()
        .map(|&r| vitesse(&flotte.etats[r]))
        .collect();
    assert!(
        allure.iter().all(|v| *v > 2.0),
        "ils roulaient : {allure:?}"
    );
    flotte.pilotes_freinent = true;
    flotte.jouer(10, 40_000);
    for rang in [44usize, 45, 54, 55] {
        let v = vitesse(&flotte.etats[rang]);
        assert!(v < 0.5, "le joueur {rang} freine : {v} m/s");
    }
    flotte.pilotes_freinent = false;
    flotte.jouer(40, 40_000);

    let descente: Vec<_> = flotte
        .transitions
        .iter()
        .map(|(_, t)| (t.from, t.to))
        .collect();
    assert_eq!(
        descente,
        [
            (Normal, Degraded1),
            (Degraded1, Degraded2),
            (Degraded2, Degraded3),
            (Degraded3, Safe)
        ],
        "un palier à la fois, dans l'ordre (T-640)"
    );
    for paire in flotte.transitions.windows(2) {
        assert!(
            paire[1].0 - paire[0].0 >= 3 * WINDOW_TICKS as u64,
            "trois fenêtres : {paire:?}"
        );
    }
    assert!(
        flotte
            .transitions
            .iter()
            .all(|(_, t)| t.budget_ns == BUDGET_NS && t.p95_ns > BUDGET_NS),
        "chaque descente dit sa cause (R-1880) : {:?}",
        flotte.transitions
    );

    // La surcharge passée : 10 µs par véhicule, 1 ms pour les cent. La remontée rend tout. Ce qui se passe quand la
    // surcharge dure plus de 30 s après `SAFE` n'est pas jugé ici : la question est posée (ADR-192, précisions).
    let entree_safe = flotte.transitions.last().expect("descente").0;
    flotte.transitions.clear();
    flotte.jusqu_a(Normal, 10_000, 20 * WINDOW_TICKS);
    flotte.chemin.fill(0.0);
    flotte.jouer(2 * WINDOW_TICKS, 10_000);
    let remontee: Vec<_> = flotte
        .transitions
        .iter()
        .map(|(_, t)| (t.from, t.to))
        .collect();
    assert_eq!(
        remontee,
        [
            (Safe, Degraded3),
            (Degraded3, Degraded2),
            (Degraded2, Degraded1),
            (Degraded1, Normal)
        ],
        "un palier à la fois (T-641)"
    );
    // Trente secondes au calme avant la première remontée, dix entre deux.
    assert!(
        flotte.transitions[0].0 - entree_safe >= 6 * WINDOW_TICKS as u64,
        "30 s au calme après `SAFE` : {entree_safe}, {:?}",
        flotte.transitions
    );
    for paire in flotte.transitions.windows(2) {
        assert!(
            paire[1].0 - paire[0].0 >= 200,
            "10 s par palier : {paire:?}"
        );
    }
    assert!(
        flotte.etats.iter().all(eveille),
        "les cent sont de nouveau simulés"
    );
    assert!(
        flotte
            .etats
            .iter()
            .all(|e| e.flags & body_state_flags::SUSPENDED == 0),
        "aucun ne reste figé"
    );
    assert!(
        flotte.chemin.iter().all(|c| *c > 10.0),
        "les cent roulent de nouveau : {:?}",
        flotte.chemin
    );
}

// ADR-204 D2, D3 : le véhicule sans roue et ses propulseurs (T-335, T-327 à zéro roue).

/// Une tuyère qui pousse vers l'avant (-Z), 6 kN, la moitié en arrière, une réponse de 0,3 s ; avec `store`, elle brûle
/// 360 unités par heure à pleine charge.
fn tuyere(store: u8) -> ThrusterDesc {
    ThrusterDesc {
        node: 0,
        drive: thruster_drive::DIRECT,
        store,
        flags: 0,
        axis: [0.0, 0.0, -1.0],
        max_thrust: 6000.0,
        reverse: 0.5,
        response: 0.3,
        max_torque: 0.0,
        shaft_rpm: 0.0,
        consumption: if store == NO_STORE {
            Vec::new()
        } else {
            vec![[0.0, 0.0], [1.0, 360.0]]
        },
    }
}

/// Un ventilateur mené par l'arbre : 5 kN et 120 N·m à 3 000 tr/min d'arbre.
fn ventilateur() -> ThrusterDesc {
    ThrusterDesc {
        node: 0,
        drive: thruster_drive::SHAFT,
        store: NO_STORE,
        flags: 0,
        axis: [0.0, 0.0, -1.0],
        max_thrust: 5000.0,
        reverse: 0.5,
        response: 0.0,
        max_torque: 120.0,
        shaft_rpm: 3000.0,
        consumption: Vec::new(),
    }
}

/// Un véhicule sans roue : rien que sa definition, une réserve de 10 unités, ses propulseurs.
fn sans_roue(propulseurs: Vec<ThrusterDesc>) -> VehicleDesc {
    let mut d = description(0);
    d.energy.capacities[0] = 10.0;
    d.thrusters = propulseurs;
    d
}

/// Un moteur à combustion et une boîte manuelle à un rapport, sans roue : le ventilateur est sa seule charge.
fn moteur_a_ventilateur() -> VehicleDesc {
    let mut d = sans_roue(vec![ventilateur()]);
    d.flags = vehicle_flags::POWERTRAIN;
    d.transmission.kind = transmission_kind::MANUAL;
    d.transmission.efficiency = 0.95;
    d.gears = vec![-1.0, 0.0, 1.0];
    d.engine.idle_rpm = 800.0;
    d.engine.max_rpm = 6000.0;
    d.torque_curve = vec![
        [0.0, 0.0],
        [1000.0, 150.0],
        [4000.0, 200.0],
        [6000.0, 150.0],
    ];
    d
}

/// Un châssis posé à plat sur une dalle de frottement `friction`, sans roue, ses propulseurs au milieu de l'arrière.
fn poser_sans_roue(world: &mut PhysicsWorld, desc: VehicleDesc, friction: f32) -> BodyId {
    dalle(world, 0.0, 0.0, 0.0, [400.0, 400.0], friction);
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, DEMI[1], 0.0),
            Quat::IDENTITY,
            &[collider(DEMI, MASSE / volume, friction)],
        )
        .expect("châssis");
    let montures: Vec<ThrusterMount> = desc
        .thrusters
        .iter()
        .map(|t| ThrusterMount {
            body: 0,
            point: Vec3::new(0.0, 0.0, DEMI[2]),
            axis: Vec3::from_array(t.axis).normalize(),
        })
        .collect();
    world.attach_vehicle(
        ASSEMBLY,
        &[chassis],
        desc,
        &[],
        &[],
        &montures,
        CollisionGroups::ALL,
    );
    chassis
}

#[test]
fn t327_zero_roue_sans_code_specifique() {
    // ADR-204 D3 : le même pas que les autres véhicules, sans roue — l'entrée du conducteur mène sa tuyère.
    let mut world = monde();
    let v = poser_sans_roue(&mut world, sans_roue(vec![tuyere(NO_STORE)]), 0.02);
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    let depart = world.pose(v).expect("pose").translation;
    assert!(world.vehicle_wheels(ASSEMBLY).expect("véhicule").is_empty());
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 3.0);
    let p = world.pose(v).expect("pose");
    assert!(
        p.translation.z < depart.z - 10.0,
        "il avance : {:?}",
        p.translation
    );
    assert!((p.translation.x - depart.x).abs() < 0.05, "tout droit");
    assert!((p.rotation * Vec3::Y).y > 0.99, "à plat");
}

#[test]
fn t335_une_tuyere_pousse_freine_par_sa_poussee_inverse_et_vide_sa_reserve() {
    let mut world = monde();
    let v = poser_sans_roue(&mut world, sans_roue(vec![tuyere(0)]), 0.02);
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    assert!(
        world.thruster_reports().iter().all(|r| r.level == 0.0),
        "au repos, rien ne pousse"
    );
    // La réponse : un premier ordre de 0,3 s, pas un échelon.
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    world.advance(TICK);
    let premier = world.thruster_reports()[0];
    assert!(
        premier.level > 0.0 && premier.level < 0.2,
        "au premier tick, une part : {premier:?}"
    );
    avancer(&mut world, 3.0);
    let lance = world.thruster_reports()[0];
    assert_eq!(lance.index, 0);
    assert_eq!(lance.level, 1.0, "pleine poussée : {lance:?}");
    assert_eq!(lance.thrust, 6000.0);
    let vitesse = vers_l_avant(&world, v);
    // 6 kN sur 1 200 kg, moins le frottement de la glace : environ 4,8 m/s², moins la montée de 0,3 s : 12,9 m/s
    // attendus. Une impulsion qui ne serait pas la force fois la durée du sous-pas sortirait de ces bornes.
    assert!(
        vitesse > 12.0 && vitesse < 14.0,
        "il a pris de la vitesse : {vitesse}"
    );
    let reste = world
        .vehicle_snapshot(ASSEMBLY)
        .expect("véhicule")
        .energy
        .stores[0];
    // 360 unités par heure pendant à peu près 3 s, à la charge de sa commande : à peu près 0,3 unité.
    assert!(
        reste < 10.0 - 0.25 && reste > 10.0 - 0.35,
        "la réserve se vide : {reste}"
    );
    // Freiner : la poussée inverse, la moitié de la poussée.
    conduire(&mut world, entree(0.0, 1.0, 0.0));
    avancer(&mut world, 2.0);
    let inverse = world.thruster_reports()[0];
    // Deux secondes, près de sept constantes de temps : à un millième près de la poussée inverse.
    assert!(
        (inverse.thrust + 3000.0).abs() < 10.0 && (inverse.level - 0.5).abs() < 0.003,
        "{inverse:?}"
    );
    let freine = vers_l_avant(&world, v);
    // La glace seule lui ôterait 0,4 m/s en deux secondes ; la poussée inverse, une fois établie, 2,5 m/s par seconde.
    assert!(
        freine < vitesse - 3.0,
        "la poussée inverse le ralentit : {vitesse} -> {freine}"
    );
    // Relâché, le niveau retombe à zéro, exactement.
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 5.0);
    assert_eq!(
        world.thruster_reports().first().map_or(0.0, |r| r.thrust),
        0.0
    );
    // Vide, elle ne pousse plus.
    assert!(world.set_vehicle_energy(ASSEMBLY, [0.0; 4]));
    let arret = vers_l_avant(&world, v);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    assert_eq!(world.thruster_reports()[0].thrust, 0.0);
    assert!(
        vers_l_avant(&world, v) <= arret + 1e-3,
        "sans carburant, rien ne pousse"
    );
}

#[test]
fn t335_un_ventilateur_mene_par_l_arbre_fait_avancer_et_le_moteur_trouve_son_regime() {
    let mut world = monde();
    let v = poser_sans_roue(&mut world, moteur_a_ventilateur(), 0.02);
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    conduire(&mut world, en_prise(1.0, 0.0));
    // L'arbre et le moteur convergent avec une constante d'une seconde environ : huit secondes la font oublier.
    avancer(&mut world, 8.0);
    let mut regimes = Vec::new();
    for _ in 0..60 {
        world.advance(TICK);
        regimes.push(
            world
                .vehicle_telemetry(ASSEMBLY)
                .expect("véhicule")
                .engine_rpm,
        );
    }
    let (bas, haut) = regimes
        .iter()
        .fold((f32::MAX, f32::MIN), |(b, h), r| (b.min(*r), h.max(*r)));
    // Le moteur trouve son régime contre la charge : son couple égale celui du ventilateur, sous le régime maximal.
    assert!(
        bas > 3000.0 && haut < 5900.0,
        "un régime établi entre le pic de charge et le limiteur : {bas} à {haut}"
    );
    assert!(haut - bas < 0.02 * haut, "établi : {bas} à {haut}");
    let rapport = world.thruster_reports()[0];
    assert!(rapport.thrust > 5000.0, "il pousse : {rapport:?}");
    let s = haut / 3000.0;
    assert!(
        (rapport.thrust - 5000.0 * s * s).abs() < 0.03 * rapport.thrust,
        "la poussée suit le carré du régime : {} à {haut} tr/min",
        rapport.thrust
    );
    assert!(vers_l_avant(&world, v) > 10.0, "il avance");
}

#[test]
fn t1594_l_arbre_libre_rapporte_son_propre_regime_et_l_arrete_a_zero() {
    let mut world = monde();
    poser_sans_roue(&mut world, moteur_a_ventilateur(), 0.02);
    conduire(&mut world, VehicleInput::NONE);
    world.advance(TICK);
    assert_eq!(world.thruster_reports()[0].rpm, 0, "arrêté");
    conduire(&mut world, en_prise(1.0, 0.0));
    avancer(&mut world, 8.0);
    let moteur = world
        .vehicle_telemetry(ASSEMBLY)
        .expect("véhicule")
        .engine_rpm;
    let lu = f32::from(world.thruster_reports()[0].rpm) * ThrusterReport::RPM_STEP;
    // Prise directe, embrayage engagé : l'arbre tourne avec le moteur.
    assert!(
        lu > 3000.0 && (lu - moteur).abs() < 0.02 * moteur,
        "l'arbre à {lu} tr/min, le moteur à {moteur}"
    );
}

#[test]
fn t1594_l_arbre_d_un_vehicule_a_roues_motrices_rapporte_le_regime_des_roues() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [40.0, 400.0], 0.9);
    let mut desc = berline();
    desc.thrusters = vec![ventilateur()];
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur_equilibre(), 300.0),
            Quat::IDENTITY,
            &[collider(DEMI, MASSE / volume, 0.5)],
        )
        .expect("châssis");
    let roues: Vec<WheelMount> = QUATRE
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, z),
        })
        .collect();
    let helice = ThrusterMount {
        body: 0,
        point: Vec3::new(0.0, 0.0, DEMI[2]),
        axis: Vec3::NEG_Z,
    };
    world.attach_vehicle(
        ASSEMBLY,
        &[chassis],
        desc,
        &roues,
        &[],
        &[helice],
        CollisionGroups::ALL,
    );
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 1.0);
    conduire(&mut world, en_prise(0.6, 0.0));
    avancer(&mut world, 4.0);
    let roues = world.wheel_reports();
    let tours: Vec<f32> = roues
        .iter()
        .map(|r| r.spin_speed * 60.0 / std::f32::consts::TAU)
        .collect();
    let (bas, haut) = tours
        .iter()
        .fold((f32::MAX, f32::MIN), |(b, h), t| (b.min(*t), h.max(*t)));
    let lu = f32::from(world.thruster_reports()[0].rpm) * ThrusterReport::RPM_STEP;
    assert!(bas > 50.0, "il roule : {tours:?}");
    assert!(
        lu >= bas - 1.0 && lu <= haut + 1.0,
        "l'arbre à {lu} tr/min, les roues à {tours:?}"
    );
    // Lancé en arrière au point mort, l'arbre tourne à l'envers et le rapport le dit.
    conduire(&mut world, VehicleInput::NONE);
    world.apply_impulse(chassis, Vec3::Z * MASSE * 30.0, Vec3::ZERO, false);
    avancer(&mut world, 1.0);
    let lu = f32::from(world.thruster_reports()[0].rpm) * ThrusterReport::RPM_STEP;
    assert!(lu < -50.0, "l'arbre à l'envers : {lu} tr/min");
}

/// L'accélérateur et le frein, en première.
fn en_prise(throttle: f32, brake: f32) -> VehicleInput {
    VehicleInput {
        gear: 1,
        ..entree(throttle, brake, 0.0)
    }
}

/// Une course complète du véhicule sans roue aux deux propulseurs : rend les bits de sa pose, de sa réserve et de son
/// régime.
fn course_a_deux_propulseurs() -> Vec<u32> {
    let mut d = moteur_a_ventilateur();
    d.thrusters.insert(0, tuyere(0));
    let mut world = monde();
    let v = poser_sans_roue(&mut world, d, 0.02);
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    conduire(&mut world, en_prise(0.8, 0.0));
    avancer(&mut world, 2.0);
    conduire(&mut world, en_prise(0.0, 0.6));
    avancer(&mut world, 1.0);
    let pose = world.pose(v).expect("pose");
    let snapshot = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    let mut bits: Vec<u32> = pose
        .translation
        .to_array()
        .iter()
        .chain(pose.rotation.to_array().iter())
        .map(|value| value.to_bits())
        .collect();
    bits.push((snapshot.energy.stores[0] as f32).to_bits());
    bits.push(snapshot.engine_speed.to_bits());
    bits.push(snapshot.shaft_speed.to_bits());
    bits.extend(snapshot.thrusters.iter().map(|t| t.level.to_bits()));
    bits
}

#[test]
fn t335_deux_executions_donnent_les_memes_bits() {
    let a = course_a_deux_propulseurs();
    let b = course_a_deux_propulseurs();
    assert_eq!(a, b, "C-16 : même entrée, mêmes bits");
    assert_eq!(a.len(), 12, "pose, réserve, régime, arbre, deux niveaux");
}

#[test]
fn adr204_d3_une_commande_posee_par_java_mene_un_propulseur_lie_a_une_source() {
    let mut lie = tuyere(NO_STORE);
    lie.flags = thruster_flags::COMMANDED;
    lie.response = 0.0;
    let mut world = monde();
    let v = poser_sans_roue(&mut world, sans_roue(vec![lie]), 0.02);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    assert_eq!(
        world.thruster_reports().first().map_or(0.0, |r| r.thrust),
        0.0,
        "lié à une source, il n'écoute pas l'accélérateur"
    );
    // Une commande hors bornes est ramenée à 1 ; une liste d'une autre longueur est ignorée.
    assert!(world.set_thrusters(ASSEMBLY, &[5.0, 1.0], None).is_none());
    assert!(world.set_thrusters(ASSEMBLY, &[5.0], None).is_some());
    avancer(&mut world, 1.0);
    assert_eq!(world.thruster_reports()[0].thrust, 6000.0);
    assert!(vers_l_avant(&world, v) > 3.0);
    // Une commande non finie compte pour zéro, et elle reste posée d'un tick à l'autre.
    assert!(world.set_thrusters(ASSEMBLY, &[f32::NAN], None).is_some());
    avancer(&mut world, 0.5);
    assert_eq!(
        world.thruster_reports().first().map_or(0.0, |r| r.thrust),
        0.0
    );
}

#[test]
fn adr204_d8_un_niveau_pose_repart_a_la_poussee_qu_il_avait() {
    let mut world = monde();
    let _v = poser_sans_roue(&mut world, sans_roue(vec![tuyere(NO_STORE)]), 0.02);
    conduire(&mut world, entree(0.75, 0.0, 0.0));
    // Restauré à 0,75 : la poussée est là dès le premier pas, sans parcourir sa réponse.
    assert!(world
        .set_thrusters(ASSEMBLY, &[0.0], Some(&[0.75]))
        .is_some());
    world.advance(TICK);
    assert_eq!(world.thruster_reports()[0].thrust, 4500.0);
}

#[test]
fn adr204_d3_le_bloc_d_etat_porte_les_propulseurs_et_l_arbre() {
    use ax_physics::state::{AssemblyState, StateError, STATE_VERSION};
    let mut d = moteur_a_ventilateur();
    d.thrusters.insert(0, tuyere(0));
    let mut world = monde();
    let _v = poser_sans_roue(&mut world, d, 0.02);
    conduire(&mut world, en_prise(1.0, 0.0));
    avancer(&mut world, 1.0);
    let snapshot = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(snapshot.thrusters.len(), 2);
    assert!(snapshot.thrusters[0].level > 0.9 && snapshot.shaft_speed > 100.0);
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
    assert_eq!(
        STATE_VERSION, 16,
        "16 depuis l'escamotage des roues (CAP-100, ADR-228), 15 depuis les paires écartées (ADR-214 D10), 14 depuis les températures (ADR-214 D6), 13 depuis la commande des pattes et les pas imposés (ADR-219 D9, tranche 6), 12 depuis le braquage des surfaces (ADR-214 D4) et les surfaces mobiles (ADR-216 D6), 11 depuis les bandes des chenilles (ADR-217), les bogies (ADR-218 D9) et les pattes (ADR-219 D8), 10 depuis les moteurs (ADR-216) et l'état tombé (ADR-215 D5), 9 depuis tangage, roulis et lacet (ADR-208 D3)"
    );
    assert_eq!(
        u16::from_le_bytes([octets[12], octets[13]]),
        2,
        "propulseurs à l'en-tête"
    );
    assert_eq!(AssemblyState::decode(&octets), Ok(etat.clone()));
    // Un niveau hors de [-1, 1] n'est pas un état que le pas produit.
    let mut faux = octets.clone();
    let fin = faux.len();
    faux[fin - 8..fin - 4].copy_from_slice(&1.5f32.to_le_bytes());
    assert_eq!(AssemblyState::decode(&faux), Err(StateError::NotFinite));
    // Rendu au véhicule, l'état repart de là : la réserve, l'arbre, les niveaux.
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 3.0);
    assert!(world.restore_vehicle(ASSEMBLY, &snapshot));
    let rendu = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(rendu.thrusters, snapshot.thrusters);
    assert_eq!(rendu.shaft_speed.to_bits(), snapshot.shaft_speed.to_bits());
    // Un état d'un autre nombre de propulseurs ne se rend pas.
    let mut autre = snapshot.clone();
    autre.thrusters.pop();
    assert!(!world.restore_vehicle(ASSEMBLY, &autre));
}

/// Un châssis sans roue tourné de `lacet` radians autour de +Y, sur une dalle de frottement `friction`.
fn poser_sans_roue_tourne(
    world: &mut PhysicsWorld,
    desc: VehicleDesc,
    friction: f32,
    lacet: f32,
) -> BodyId {
    dalle(world, 0.0, 0.0, 0.0, [400.0, 400.0], friction);
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, DEMI[1], 0.0),
            Quat::from_rotation_y(lacet),
            &[collider(DEMI, MASSE / volume, friction)],
        )
        .expect("châssis");
    let montures: Vec<ThrusterMount> = desc
        .thrusters
        .iter()
        .map(|t| ThrusterMount {
            body: 0,
            point: Vec3::new(0.0, 0.0, DEMI[2]),
            axis: Vec3::from_array(t.axis).normalize(),
        })
        .collect();
    world.attach_vehicle(
        ASSEMBLY,
        &[chassis],
        desc,
        &[],
        &[],
        &montures,
        CollisionGroups::ALL,
    );
    chassis
}

#[test]
fn adr204_d3_la_poussee_suit_le_corps_qui_porte_le_propulseur() {
    // Tourné d'un quart de tour à gauche, son avant (-Z) regarde -X : c'est là qu'il avance.
    let mut world = monde();
    let v = poser_sans_roue_tourne(
        &mut world,
        sans_roue(vec![tuyere(NO_STORE)]),
        0.02,
        std::f32::consts::FRAC_PI_2,
    );
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 2.0);
    let p = world.pose(v).expect("pose").translation;
    assert!(
        p.x < -5.0 && p.z.abs() < 0.5,
        "vers son avant tourné : {p:?}"
    );
}

#[test]
fn adr204_d3_un_propulseur_qui_pousse_tient_son_vehicule_eveille() {
    // Une source pousse 100 N contre un frottement qui le retient : il ne bouge pas, mais il ne s'endort pas.
    let mut lie = tuyere(NO_STORE);
    lie.flags = thruster_flags::COMMANDED;
    lie.max_thrust = 100.0;
    let mut world = monde();
    let v = poser_sans_roue(&mut world, sans_roue(vec![lie]), 0.8);
    assert!(world.set_thrusters(ASSEMBLY, &[1.0], None).is_some());
    avancer(&mut world, 6.0);
    assert_eq!(world.is_sleeping(v), Some(false), "il pousse encore");
    // La commande retombée, le niveau s'éteint et il s'endort.
    assert!(world.set_thrusters(ASSEMBLY, &[0.0], None).is_some());
    avancer(&mut world, 6.0);
    assert_eq!(world.is_sleeping(v), Some(true), "éteint, il dort");
}

#[test]
fn adr204_d3_une_commande_hors_bornes_est_ramenee_avant_d_etre_gardee() {
    let mut lie = tuyere(NO_STORE);
    lie.flags = thruster_flags::COMMANDED;
    let mut world = monde();
    let _v = poser_sans_roue(&mut world, sans_roue(vec![lie]), 0.02);
    assert!(world
        .set_thrusters(ASSEMBLY, &[5.0], Some(&[-7.0]))
        .is_some());
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(etat.thrusters[0].command, 1.0);
    assert_eq!(etat.thrusters[0].level, -1.0);
}

#[test]
fn adr204_d2_set_parameters_regle_la_poussee_d_un_propulseur_par_son_rang() {
    // ADR-204 D2, CAP-03 : le réglage d'une instance traverse le flux de commandes ; la place de chaque propulseur est
    // celle de la structure partagée, non celle que le décodeur recompose.
    let mut driver = SimDriver::new();
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = driver
        .create_assembly(
            0,
            ASSEMBLY,
            WorldTransform {
                position: [0.0, f64::from(DEMI[1]), 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            BodyKind::Dynamic,
            &[collider(DEMI, MASSE / volume, 0.0)],
        )
        .expect("châssis");
    let mut premiere = tuyere(NO_STORE);
    premiere.flags = thruster_flags::COMMANDED;
    let montures = [ThrusterMount {
        body: 0,
        point: Vec3::new(0.0, 0.0, DEMI[2]),
        axis: Vec3::new(0.0, 0.0, -1.0),
    }; 2];
    driver.attach_vehicle(
        0,
        ASSEMBLY,
        &[chassis],
        sans_roue(vec![premiere.clone(), premiere]),
        &[],
        &[],
        &montures,
        CollisionGroups::ALL,
    );
    dalle(
        driver.world_mut(0).expect("monde"),
        0.0,
        0.0,
        0.0,
        [400.0, 400.0],
        0.0,
    );

    let mut reglage = vec![0u8; SetParameters::BYTES];
    reglage[0..4].copy_from_slice(&ASSEMBLY.index.to_le_bytes());
    reglage[4..8].copy_from_slice(&ASSEMBLY.generation.to_le_bytes());
    let fin = std::mem::offset_of!(SetParameters, gear_count);
    for champ in (8..fin).step_by(4) {
        reglage[champ..champ + 4].copy_from_slice(&f32::NAN.to_le_bytes());
    }
    let seconde = std::mem::offset_of!(SetParameters, thruster_max_thrust) + 4;
    reglage[seconde..seconde + 4].copy_from_slice(&2500.0f32.to_le_bytes());
    let mut flux = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    flux.extend_from_slice(&0u32.to_le_bytes());
    flux.extend_from_slice(&opcode::SET_PARAMETERS.to_le_bytes());
    flux.extend_from_slice(&(reglage.len() as u32).to_le_bytes());
    flux.extend_from_slice(&reglage);
    while !flux.len().is_multiple_of(8) {
        flux.push(0);
    }
    let effet = apply_command_stream(&mut driver, &flux, 1).expect("flux lu");
    assert_eq!(effet.applied, 1);

    assert!(driver.apply_set_thrusters(ASSEMBLY, &[1.0, 1.0], None));
    for _ in 0..120 {
        driver.advance_all(TICK);
    }
    let poussees: Vec<f32> = driver
        .collect_reports()
        .thrusters
        .iter()
        .map(|rapport| rapport.thrust)
        .collect();
    assert_eq!(poussees.len(), 2);
    assert!(
        (poussees[0] - 6000.0).abs() < 60.0,
        "la fiche : {poussees:?}"
    );
    assert!(
        (poussees[1] - 2500.0).abs() < 25.0,
        "le réglage, à son rang : {poussees:?}"
    );
}

/// ADR-207 D1 : un véhicule qui change de grappe garde ses roues sur ses corps d'arrivée.
#[test]
fn adr207_le_vehicule_migre_roule_encore_sur_ses_roues() {
    let mut depart = monde();
    let chassis = vehicule(&mut depart, Vec3::new(0.0, 1.2, 0.0), Quat::IDENTITY);
    depart.set_body_identity(chassis, ASSEMBLY, 0);
    let mut arrivee = monde();
    dalle(&mut arrivee, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    // Un corps déjà là : les handles d'arrivée diffèrent de ceux du départ.
    arrivee
        .add_assembly(
            BodyKind::Static,
            Vec3::new(15.0, 1.0, 15.0),
            Quat::IDENTITY,
            &[collider([0.5, 0.5, 0.5], 1.0, 0.5)],
        )
        .expect("corps d'arrivée");

    let migres = depart
        .transfer_assemblies(&mut arrivee, &[ASSEMBLY])
        .expect("migration");
    let chassis = migres[0].1[0];
    assert!(depart.vehicle_wheels(ASSEMBLY).is_none(), "parti du départ");
    avancer(&mut arrivee, 4.0);
    let y = arrivee.pose(chassis).expect("pose").translation.y;
    assert!(
        (y - hauteur_equilibre()).abs() < 0.02,
        "porté par ses roues : hauteur {y}"
    );
    let roues = arrivee.vehicle_wheels(ASSEMBLY).expect("véhicule arrivé");
    assert!(roues.iter().all(|roue| roue.on_ground));
}

// --- ADR-215 : les deux-roues, un équilibre déclaré (CAP-19). ---

/// Demi-dimensions et masse du cadre d'un deux-roues d'essai : étroit, haut, long de deux mètres.
const MOTO_DEMI: [f32; 3] = [0.2, 0.3, 1.0];
const MOTO_MASSE: f32 = 250.0;
/// Ses deux roues, alignées : l'avant braque, l'arrière entraîne. Empattement 1,4.
const MOTO_ROUES: [(f32, f32); 2] = [(0.0, -0.7), (0.0, 0.7)];

fn equilibre() -> ax_model::dm::vehicle::BalanceDesc {
    ax_model::dm::vehicle::BalanceDesc {
        max_lean: 0.8,
        fall_angle: 1.0,
        response: 8.0,
        damping: 1.0,
        max_torque: 3000.0,
        rest_speed: 1.0,
        parked: ax_model::dm::vehicle::balance_parked::UPRIGHT,
        rider_pitch_torque: 0.0,
        assist: 1.0,
    }
}

/// Un deux-roues sans moteur : `set_wheel_torques` le pousse.
fn moto(balance: Option<ax_model::dm::vehicle::BalanceDesc>) -> VehicleDesc {
    let mut d = description(2);
    d.wheels[0].flags = wheel_flags::STEERED;
    d.wheels[1].flags = wheel_flags::DRIVEN | wheel_flags::HANDBRAKE;
    d.balance = balance;
    d
}

/// Un deux-roues posé sur une route plate de 600 m de côté, penché de `roulis` à droite.
fn sur_la_route(desc: VehicleDesc, roulis: f32) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [300.0, 300.0], 1.0);
    let volume = 8.0 * MOTO_DEMI[0] * MOTO_DEMI[1] * MOTO_DEMI[2];
    let cadre = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur_equilibre(), 0.0),
            Quat::from_axis_angle(Vec3::NEG_Z, roulis),
            &[collider(MOTO_DEMI, MOTO_MASSE / volume, 0.5)],
        )
        .expect("cadre");
    let montures: Vec<WheelMount> = MOTO_ROUES
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, z),
        })
        .collect();
    world.attach_vehicle(
        ASSEMBLY,
        &[cadre],
        desc,
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    (world, cadre)
}

/// L'inclinaison lue par le test, indépendamment du natif : positive à droite.
fn inclinaison(world: &PhysicsWorld, v: BodyId) -> f32 {
    let rotation = world.pose(v).expect("pose").rotation;
    let haut = rotation * Vec3::Y;
    let avant = rotation * Vec3::NEG_Z;
    let plat = Vec3::new(avant.x, 0.0, avant.z).normalize();
    let droite = plat.cross(Vec3::Y);
    haut.dot(droite).atan2(haut.y)
}

/// Pousse la roue arrière pour tenir la vitesse `vise`, et tient le guidon à `steer`, un tick.
fn rouler(world: &mut PhysicsWorld, v: BodyId, vise: f32, steer: f32) {
    let vitesse = world.velocity(v).expect("vitesse").length();
    let couple = ((vise - vitesse) * 400.0).clamp(-300.0, 300.0);
    conduire(world, entree(0.0, 0.0, steer));
    world
        .set_wheel_torques(ASSEMBLY, &[0.0, couple])
        .expect("deux roues");
    world.advance(TICK);
}

#[test]
fn adr215_d5_sur_sa_bequille_il_reste_droit_sans_deriver() {
    let (mut world, v) = sur_la_route(moto(Some(equilibre())), 0.05);
    let depart = world.pose(v).expect("pose").translation;
    avancer(&mut world, 10.0);
    let fin = world.pose(v).expect("pose").translation;
    let penche = inclinaison(&world, v);
    assert!(penche.abs() < 0.01, "inclinaison {penche}");
    let derive = Vec3::new(fin.x - depart.x, 0.0, fin.z - depart.z).length();
    assert!(derive < 0.05, "dérive {derive} m");
    let etat = world.vehicle_balance(ASSEMBLY).expect("équilibre déclaré");
    assert!(!etat.fallen);
}

#[test]
fn adr215_d3_temoin_correction_coupee_ou_absente_il_tombe() {
    let coupee = ax_model::dm::vehicle::BalanceDesc {
        assist: 0.0,
        ..equilibre()
    };
    let (mut world, v) = sur_la_route(moto(Some(coupee)), 0.05);
    avancer(&mut world, 5.0);
    let penche = inclinaison(&world, v);
    assert!(penche > 1.0, "assist 0 : couché, {penche}");
    assert!(world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen);
    // Sans bloc, rien à lire (sa suspension, à l'ancrage, le retient : le témoin de D4).
    let (world, _) = sur_la_route(moto(None), 0.05);
    assert!(
        world.vehicle_balance(ASSEMBLY).is_none(),
        "rien à lire sans bloc"
    );
}

/// L'inclinaison et l'inclinaison d'équilibre `atan(v·ω/g)` relevées à chaque tick d'un virage tenu à `vise` m/s, de 8 à
/// 12 s, et la consigne du natif.
fn virage_etabli(vise: f32, steer: f32) -> Vec<(f32, f32, f32)> {
    let mut d = moto(Some(equilibre()));
    d.steering.speed_sensitivity = 0.0;
    let (mut world, v) = sur_la_route(d, 0.0);
    let mut releves = Vec::new();
    for tick in 0..(12.0 / TICK) as u32 {
        rouler(&mut world, v, vise, steer);
        if tick as f32 * TICK > 8.0 {
            let vitesse = world.velocity(v).expect("vitesse");
            let lacet = world.angular_velocity(v).expect("lacet").y;
            let horizontale = Vec3::new(vitesse.x, 0.0, vitesse.z).length();
            // À droite, le lacet est négatif (horaire vu de dessus).
            let equilibre = (-horizontale * lacet / GRAVITE).atan();
            let consigne = world
                .vehicle_balance(ASSEMBLY)
                .expect("déclaré")
                .lean_target;
            releves.push((inclinaison(&world, v), equilibre, consigne));
        }
    }
    releves
}

#[test]
fn adr215_d2_en_virage_etabli_l_inclinaison_tient_atan_v2_sur_r_g() {
    for steer in [0.2f32, -0.2] {
        let releves = virage_etabli(8.0, steer);
        let n = releves.len() as f32;
        let (penche, attendu, consigne) = releves.iter().fold((0.0, 0.0, 0.0), |(a, b, c), r| {
            (a + r.0 / n, b + r.1 / n, c + r.2 / n)
        });
        assert!(
            penche * steer.signum() > 0.2,
            "penché du côté du virage : {penche}"
        );
        // Tolérance écrite : 5 % de l'inclinaison d'équilibre du virage parcouru.
        assert!(
            (penche - attendu).abs() < 0.05 * attendu.abs(),
            "inclinaison {penche}, équilibre du virage {attendu}, consigne {consigne}"
        );
        assert!(
            (penche - consigne).abs() < 0.05 * consigne.abs(),
            "inclinaison {penche}, consigne {consigne}"
        );
    }
    // C-16 : deux courses identiques, au bit près.
    let a = virage_etabli(8.0, 0.2);
    let b = virage_etabli(8.0, 0.2);
    assert!(a
        .iter()
        .zip(&b)
        .all(|(x, y)| x.0.to_bits() == y.0.to_bits() && x.2.to_bits() == y.2.to_bits()));
}

/// La vitesse de roulis, vers la droite, d'un deux-roues lâché penché de 0,3 rad à l'arrêt, après 0,1 s.
fn roulis_au_lacher(balance: Option<ax_model::dm::vehicle::BalanceDesc>) -> f32 {
    let (mut world, v) = sur_la_route(moto(balance), 0.3);
    avancer(&mut world, 0.1);
    let rotation = world.pose(v).expect("pose").rotation;
    let avant = rotation * Vec3::NEG_Z;
    let axe = Vec3::new(avant.x, 0.0, avant.z).normalize();
    world.angular_velocity(v).expect("rotation").dot(axe)
}

#[test]
fn adr215_d4_temoin_la_charge_a_l_ancrage_retient_un_vehicule_penche() {
    // Sans correction (assist 0), la seule différence est le point de la suspension : au contact avec `balance`, à
    // l'ancrage sans lui. À l'ancrage, le moment parasite t·N·sin φ (t ≈ 0,85 m, N ≈ m·g) compense presque celui de la
    // gravité, m·g·h·sin φ (h = 0,95 m) : le véhicule penché tombe bien moins vite qu'il ne devrait.
    let contact = roulis_au_lacher(Some(ax_model::dm::vehicle::BalanceDesc {
        assist: 0.0,
        ..equilibre()
    }));
    let ancrage = roulis_au_lacher(None);
    // Le calcul : α = m·g·h·sin φ / (I + m·h²) ≈ 687 / 236 ≈ 2,9 rad/s² ; 0,29 rad/s après 0,1 s.
    assert!(
        contact > 0.1 && contact < 0.4,
        "au contact, il tombe comme la gravité le veut : {contact} rad/s"
    );
    assert!(
        ancrage.abs() < 0.35 * contact,
        "à l'ancrage, retenu : {ancrage} contre {contact} rad/s"
    );
}

#[test]
fn adr215_d5_tombe_il_reste_couche_puis_un_conducteur_a_l_arret_le_releve() {
    let (mut world, v) = sur_la_route(moto(Some(equilibre())), 1.1);
    avancer(&mut world, 3.0);
    assert!(inclinaison(&world, v) > 1.0, "couché sur son cadre");
    assert!(world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen);
    // L'état « tombé » se garde dans le bloc d'état et se rend.
    let couche = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(couche.fallen);
    let etat = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(couche.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    assert_eq!(
        ax_physics::state::AssemblyState::decode(&etat.encode()),
        Ok(etat)
    );
    // Endormi couché, il se réveille quand le conducteur monte, et se relève.
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 4.0);
    let penche = inclinaison(&world, v);
    assert!(penche.abs() < 0.05, "relevé : {penche}");
    let etat = world.vehicle_balance(ASSEMBLY).expect("déclaré");
    assert!(!etat.fallen);
    assert!(world.restore_vehicle(ASSEMBLY, &couche));
    assert!(
        world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen,
        "rendu tombé"
    );
}

#[test]
fn adr215_d5_recharge_couche_il_se_relit_tombe_par_son_seul_angle() {
    // Un état neuf, pas tombé, posé couché : le premier sous-pas le lit tombé, et la béquille ne le relève pas.
    let (mut world, v) = sur_la_route(moto(Some(equilibre())), 1.2);
    world.advance(TICK);
    assert!(world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen);
    avancer(&mut world, 3.0);
    assert!(inclinaison(&world, v) > 1.0, "toujours couché");
}

#[test]
fn adr215_d5_le_pilote_qui_saute_en_virage_le_laisse_tomber() {
    let mut d = moto(Some(equilibre()));
    d.steering.speed_sensitivity = 0.0;
    let (mut world, v) = sur_la_route(d, 0.0);
    for _ in 0..(6.0 / TICK) as u32 {
        rouler(&mut world, v, 8.0, 0.2);
    }
    assert!(inclinaison(&world, v) > 0.2, "penché dans le virage");
    world
        .set_wheel_torques(ASSEMBLY, &[0.0, 0.0])
        .expect("deux roues");
    assert_eq!(
        world.set_vehicle_input(ASSEMBLY, &VehicleInput::NONE, false),
        Some(false)
    );
    avancer(&mut world, 3.0);
    assert!(inclinaison(&world, v) > 1.0, "lâché en mouvement, il tombe");
    assert!(world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen);
}

/// Le tangage du cadre, positif nez levé.
fn tangage(world: &PhysicsWorld, v: BodyId) -> f32 {
    let avant = world.pose(v).expect("pose").rotation * Vec3::NEG_Z;
    avant.y.asin()
}

#[test]
fn adr215_d6_le_poids_du_pilote_cabre_et_un_moteur_fort_leve_l_avant() {
    // D6 : le couple déclaré, mené par `pitch`, lève le nez.
    let d = moto(Some(ax_model::dm::vehicle::BalanceDesc {
        rider_pitch_torque: 3000.0,
        ..equilibre()
    }));
    let (mut world, v) = sur_la_route(d, 0.0);
    avancer(&mut world, 0.5);
    conduire(
        &mut world,
        VehicleInput {
            pitch: 1.0,
            ..VehicleInput::NONE
        },
    );
    let mut cabre = false;
    for _ in 0..(1.0 / TICK) as u32 {
        world.advance(TICK);
        let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
        cabre |= !roues[0].on_ground && roues[1].on_ground && tangage(&world, v) > 0.05;
        println!(
            "pilote : tangage {} avant {} arrière {}",
            tangage(&world, v),
            roues[0].on_ground,
            roues[1].on_ground
        );
    }
    assert!(cabre, "sur la roue arrière, nez levé");
    // À vérifier d'ADR-215 D6 : sans couple de pilote, un moteur assez fort lève l'avant par le seul pneu.
    let (mut world, v) = sur_la_route(moto(Some(equilibre())), 0.0);
    avancer(&mut world, 0.5);
    let mut leve = false;
    for _ in 0..(1.0 / TICK) as u32 {
        conduire(&mut world, VehicleInput::NONE);
        world
            .set_wheel_torques(ASSEMBLY, &[0.0, 1500.0])
            .expect("deux roues");
        world.advance(TICK);
        let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
        leve |= !roues[0].on_ground && tangage(&world, v) > 0.02;
        println!(
            "moteur : tangage {} avant {} {}",
            tangage(&world, v),
            roues[0].on_ground,
            roues[0].load
        );
    }
    assert!(
        leve,
        "le pneu arrière, sous le centre de masse, cabre le véhicule"
    );
}

#[test]
fn adr215_d7_l_assistance_reglee_a_zero_le_laisse_tomber_et_le_rapport_le_dit() {
    // Penché de 0,3 rad : l'équilibre le redresse encore quand l'assistance tombe à 0, il ne s'est pas endormi.
    let (mut world, v) = sur_la_route(moto(Some(equilibre())), 0.3);
    avancer(&mut world, 0.1);
    assert_eq!(
        rapport(&world).flags & vehicle_report_flags::FALLEN,
        0,
        "debout"
    );
    assert_eq!(
        world.set_vehicle_tuning(
            ASSEMBLY,
            &ax_vehicle::tuning::Tuning {
                balance_assist: 0.0,
                ..ax_vehicle::tuning::Tuning::base()
            }
        ),
        Some(())
    );
    let (mut tombe, mut dit) = (false, false);
    for _ in 0..(5.0 / TICK) as u32 {
        world.advance(TICK);
        if world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen {
            tombe = true;
            dit = world
                .vehicle_reports()
                .first()
                .is_some_and(|r| r.flags & vehicle_report_flags::FALLEN != 0);
            break;
        }
    }
    assert!(
        tombe,
        "assistance à 0 : tombé en 5 s, {}",
        inclinaison(&world, v)
    );
    assert!(dit, "le rapport le dit au même pas");
    assert!(inclinaison(&world, v) > 0.5);
}

#[test]
fn adr215_d7_le_rapport_porte_l_inclinaison_de_consigne() {
    let mut d = moto(Some(equilibre()));
    d.steering.speed_sensitivity = 0.0;
    let (mut world, v) = sur_la_route(d, 0.0);
    for _ in 0..(8.0 / TICK) as u32 {
        rouler(&mut world, v, 8.0, 0.2);
    }
    let consigne = world
        .vehicle_balance(ASSEMBLY)
        .expect("déclaré")
        .lean_target;
    assert!(consigne > 0.2, "{consigne}");
    let r = rapport(&world);
    assert_eq!(r.lean_target, VehicleReport::quantize_lean(consigne));
    // Sans équilibre, rien.
    let (mut world, _) = sur_le_plat(berline(), [40.0, 40.0], 1.0);
    conduire(&mut world, entree(0.5, 0.0, 0.0));
    avancer(&mut world, 0.1);
    let r = rapport(&world);
    assert_eq!(
        (r.lean_target, r.flags & vehicle_report_flags::FALLEN),
        (0, 0)
    );
}

/// Ce que mesure un virage de deux-roues : rayon du centre de masse et rayon attendu, glissements latéraux moyens de
/// l'avant et de l'arrière, vitesse au début de la roue libre et à la fin.
struct VirageMoto {
    rayon: f64,
    attendu: f64,
    glissement_avant: f64,
    glissement_arriere: f64,
    vitesse_lachee: f32,
    vitesse_finale: f32,
}

/// Un deux-roues tenu à `vise` m/s, guidon à `steer`, ses roues déclarées avant puis arrière ou, `inverse`, arrière puis
/// avant ; `libre` : au bout de 6 s, plus aucun couple, le guidon tenu. Points relevés de 8 à 20 s (16 s en roue
/// libre). Le rayon attendu (R-1075) : le centre du virage est sur l'axe de la roue arrière, à `L / tan δ_sol` ;
/// penchée de `φ`, la roue avant braque au sol de `tan δ·cos φ` (précisions d'ADR-215) ; le centre de masse est à
/// 0,7 m devant l'arrière.
fn virage_moto(vise: f32, steer: f32, inverse: bool, libre: bool) -> VirageMoto {
    let mut d = moto(Some(equilibre()));
    d.steering.speed_sensitivity = 0.0;
    let roues: [(f32, f32); 2] = if inverse {
        d.wheels[0].flags = wheel_flags::DRIVEN | wheel_flags::HANDBRAKE;
        d.wheels[1].flags = wheel_flags::STEERED;
        [MOTO_ROUES[1], MOTO_ROUES[0]]
    } else {
        MOTO_ROUES
    };
    let (avant, arriere) = if inverse { (1, 0) } else { (0, 1) };
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [300.0, 300.0], 1.0);
    let volume = 8.0 * MOTO_DEMI[0] * MOTO_DEMI[1] * MOTO_DEMI[2];
    let v = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur_equilibre(), 0.0),
            Quat::IDENTITY,
            &[collider(MOTO_DEMI, MOTO_MASSE / volume, 0.5)],
        )
        .expect("cadre");
    let montures: Vec<WheelMount> = roues
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, z),
        })
        .collect();
    world.attach_vehicle(ASSEMBLY, &[v], d, &montures, &[], &[], CollisionGroups::ALL);
    let mut points = Vec::new();
    let (mut penche, mut gav, mut gar, mut n) = (0.0f64, 0.0f64, 0.0f64, 0.0f64);
    let duree = 20.0;
    let mut v_libre = 0.0;
    for tick in 0..(duree / TICK) as u32 {
        let t = tick as f32 * TICK;
        if libre && t > 6.0 {
            if v_libre == 0.0 {
                v_libre = world.velocity(v).expect("v").length();
            }
            conduire(&mut world, entree(0.0, 0.0, steer));
            world
                .set_wheel_torques(ASSEMBLY, &[0.0, 0.0])
                .expect("deux");
            world.advance(TICK);
        } else {
            let vitesse = world.velocity(v).expect("vitesse").length();
            let couple = ((vise - vitesse) * 400.0).clamp(-300.0, 300.0);
            conduire(&mut world, entree(0.0, 0.0, steer));
            let mut c = [0.0, 0.0];
            c[arriere] = couple;
            world.set_wheel_torques(ASSEMBLY, &c).expect("deux");
            world.advance(TICK);
        }
        if t > 8.0 && !(libre && t > 16.0) {
            let p = world.pose(v).expect("pose").translation;
            points.push((f64::from(p.x), f64::from(p.z)));
            let w = world.vehicle_wheels(ASSEMBLY).expect("roues");
            penche += f64::from(inclinaison(&world, v));
            gav += f64::from(w[avant].slip_lat);
            gar += f64::from(w[arriere].slip_lat);
            n += 1.0;
        }
    }
    let (_, _, rayon) = cercle(&points);
    let phi = penche / n;
    let delta = f64::from(steer) * 0.61;
    let r_arr = 1.4 / (delta.tan() * phi.cos());
    let attendu = (r_arr * r_arr + 0.49).sqrt();
    let mesure = VirageMoto {
        rayon,
        attendu,
        glissement_avant: gav / n,
        glissement_arriere: gar / n,
        vitesse_lachee: v_libre,
        vitesse_finale: world.velocity(v).expect("v").length(),
    };
    println!(
        "T-323 deux-roues v={vise} steer={steer} inverse={inverse} libre={libre} : rayon {rayon:.3} attendu {attendu:.3} \
         rapport {:.3} inclinaison {phi:.3} glissement avant {:.4} arrière {:.4} vitesse lâchée {:.3} finale {:.3}",
        rayon / attendu,
        mesure.glissement_avant,
        mesure.glissement_arriere,
        mesure.vitesse_lachee,
        mesure.vitesse_finale
    );
    mesure
}

/// Les virages mesurés quand T-323 n'était pas tenu sur le deux-roues (ADR-215, précisions) : lents et serrés, rapides.
const VIRAGES_MOTO: [(f32, f32); 7] = [
    (3.0, 0.1),
    (3.0, 0.2),
    (3.0, 0.5),
    (5.0, 0.2),
    (5.0, 0.3),
    (5.0, 0.5),
    (8.0, 0.2),
];

#[test]
fn t323_le_rayon_du_virage_d_un_deux_roues_suit_l_angle_au_sol_et_l_empattement_dans_les_deux_ordres(
) {
    for (vise, steer) in VIRAGES_MOTO {
        let direct = virage_moto(vise, steer, false, false);
        let inverse = virage_moto(vise, steer, true, false);
        for m in [&direct, &inverse] {
            // T-323 : ± 10 %, comme la berline.
            assert!(
                (m.rayon - m.attendu).abs() < 0.1 * m.attendu,
                "{vise} m/s, guidon {steer} : rayon {} au lieu de {}",
                m.rayon,
                m.attendu
            );
        }
        // R-1075 : l'ordre des roues ne change pas le virage. Résolus l'un après l'autre, les deux ordres donnaient des
        // rayons de 0,53 à 0,68 et de 1,35 à 1,65 fois l'attendu.
        assert!(
            (direct.rayon - inverse.rayon).abs() < 0.02 * direct.rayon,
            "{vise} m/s, guidon {steer} : {} dans l'ordre déclaré, {} inversé",
            direct.rayon,
            inverse.rayon
        );
    }
}

#[test]
fn r1075_en_roue_libre_dans_un_virage_serre_le_deux_roues_ne_prend_pas_de_vitesse() {
    // Résolu l'un après l'autre, il passait de 3,0 à 4,4 m/s en 14 s (de 3,0 à 4,0 ses roues inversées).
    for inverse in [false, true] {
        let m = virage_moto(3.0, 0.5, inverse, true);
        assert!(m.vitesse_lachee > 2.5, "lancé : {}", m.vitesse_lachee);
        assert!(
            m.vitesse_finale <= m.vitesse_lachee * 1.01,
            "de {} à {} m/s sans couple",
            m.vitesse_lachee,
            m.vitesse_finale
        );
    }
}

/// Le glissement latéral cinématique d'une roue : la vitesse de son point de contact, lue sur le mouvement du cadre après
/// le tick, le long de la droite de la roue au sol, sur sa vitesse le long de son avant (ADR-215, T-386).
fn glissement_du_contact(world: &PhysicsWorld, v: BodyId, roue: &ax_physics::WheelState) -> f32 {
    let pose = world.pose(v).expect("pose");
    let vitesse = world.velocity(v).expect("vitesse");
    let rotation = world.angular_velocity(v).expect("rotation");
    let au_contact = vitesse + rotation.cross(roue.reach - pose.translation);
    let avant = pose.rotation * (Quat::from_rotation_y(-roue.steer_angle) * Vec3::NEG_Z);
    let tangente = Vec3::new(avant.x, 0.0, avant.z).normalize();
    let droite = tangente.cross(Vec3::Y);
    au_contact.dot(droite).atan2(au_contact.dot(tangente).abs())
}

#[test]
fn t386_le_glissement_lateral_rapporte_d_un_deux_roues_penche_est_celui_de_son_contact() {
    // Précisions d'ADR-215 : à 3 m/s, guidon 0,5, le glissement rapporté valait 0,21 rad pour 0,2 g. Le pneu lisait sa
    // courbe à la vitesse latérale que les impulsions de suspension du sous-pas donnent au contact par le roulis, et
    // qu'il annule aussitôt : non un glissement, l'effet d'un pas de temps.
    for (vise, steer) in [(3.0f32, 0.5f32), (5.0, 0.3), (8.0, 0.2)] {
        let mut d = moto(Some(equilibre()));
        d.steering.speed_sensitivity = 0.0;
        let (mut world, v) = sur_la_route(d, 0.0);
        let (mut rapporte, mut cinematique, mut penche, mut n) =
            ([0.0f32; 2], [0.0f32; 2], 0.0f32, 0.0f32);
        for tick in 0..(12.0 / TICK) as u32 {
            rouler(&mut world, v, vise, steer);
            if tick as f32 * TICK > 8.0 {
                let roues = world.vehicle_wheels(ASSEMBLY).expect("roues").to_vec();
                for (i, roue) in roues.iter().enumerate() {
                    rapporte[i] += roue.slip_lat;
                    cinematique[i] += glissement_du_contact(&world, v, roue);
                }
                penche += inclinaison(&world, v);
                n += 1.0;
            }
        }
        let penche = penche / n;
        println!(
            "T-386 v={vise} steer={steer} : inclinaison {penche:.3} rapporté avant {:.4} arrière {:.4}, contact avant {:.4} \
             arrière {:.4}",
            rapporte[0] / n,
            rapporte[1] / n,
            cinematique[0] / n,
            cinematique[1] / n
        );
        assert!(penche.abs() > 0.1, "penché dans le virage : {penche}");
        for i in 0..2 {
            let (r, c) = (rapporte[i] / n, cinematique[i] / n);
            assert!(
                (r - c).abs() < 0.02,
                "{vise} m/s, guidon {steer}, roue {i} : rapporté {r}, contact {c}"
            );
        }
    }
}

/// Un deux-roues qui tourne à 5 m/s, guidon tenu à `steer`, en virage établi ; `queue` est la valeur de la courbe
/// longitudinale de ses pneus quand la roue est bloquée, la part du cercle de friction que prend un freinage à fond.
fn moto_en_virage(steer: f32, queue: f32, abs: bool) -> (PhysicsWorld, BodyId) {
    let mut d = moto(Some(equilibre()));
    d.steering.speed_sensitivity = 0.0;
    if abs {
        d.flags |= vehicle_flags::ABS;
    }
    for roue in &mut d.wheels {
        roue.long.tail_value = queue;
    }
    let (mut world, v) = sur_la_route(d, 0.0);
    for _ in 0..(8.0 / TICK) as u32 {
        rouler(&mut world, v, 5.0, steer);
    }
    (world, v)
}

/// Un tick de frein, de 0 à 1, moteur coupé ; rend l'accélération horizontale, le long de la vitesse puis à sa droite.
fn freiner_penche(world: &mut PhysicsWorld, v: BodyId, frein: f32, steer: f32) -> (f32, f32) {
    let avant = world.velocity(v).expect("vitesse");
    conduire(world, entree(0.0, frein, steer));
    world
        .set_wheel_torques(ASSEMBLY, &[0.0, 0.0])
        .expect("deux roues");
    world.advance(TICK);
    let a = (world.velocity(v).expect("vitesse") - avant) / TICK;
    let cap = Vec3::new(avant.x, 0.0, avant.z).normalize();
    (a.dot(cap), a.dot(cap.cross(Vec3::Y)))
}

#[test]
fn t386_penche_il_freine_de_ce_que_le_cercle_de_friction_laisse() {
    // R-1076 : le cercle compte la force latérale exercée, celle qui porte le virage, et non celle que promet le glissement
    // d'essai de R-1075. Une roue bloquée, qui prend `queue` du cercle, garde donc sa force droite tant que √(1 − (a/g)²) la
    // laisse, a/g = tan φ, et sinon cette part. Jugé au premier tick de frein : la charge y est encore le poids, et
    // l'équilibre ne relève pas encore le véhicule. Avant le 2026-12-26 : 0,824 au lieu de 1 à `queue` 0,75.
    for queue in [0.75f32, 1.0] {
        let (mut world, v) = moto_en_virage(0.0, queue, false);
        let (droit, _) = freiner_penche(&mut world, v, 1.0, 0.0);
        let (mut world, v) = moto_en_virage(0.3, queue, false);
        let phi = inclinaison(&world, v);
        let (penche, tourne) = freiner_penche(&mut world, v, 1.0, 0.3);
        let attendu = ((1.0 - phi.tan().powi(2)).max(0.0).sqrt() / queue).min(1.0);
        let rapport = penche / droit;
        println!(
            "T-386 freinage, roue bloquée à {queue} : droit {:.3} m/s², penché de {phi:.3} rad {:.3}, rapport {rapport:.3} pour \
             {attendu:.3}, tourne à {tourne:.3} pour {:.3}",
            -droit,
            -penche,
            phi.tan() * GRAVITE
        );
        assert!(-droit > 0.7 * queue * GRAVITE, "il freine : {droit}");
        assert!(
            (rapport - attendu).abs() < 0.03,
            "roue bloquée à {queue} : rapport {rapport}, le cercle laisse {attendu}"
        );
        assert!(
            penche.hypot(tourne) < 1.01 * GRAVITE,
            "le cercle n'est pas dépassé : {penche}, {tourne}"
        );
    }
}

#[test]
fn t386_il_s_arrete_de_son_virage_sans_tomber() {
    // Au dixième du frein : à fond, ce deux-roues sans antiblocage ni pilote passe par-dessus sa roue avant.
    for abs in [false, true] {
        let (mut world, v) = moto_en_virage(0.3, 0.75, abs);
        let depart = inclinaison(&world, v);
        let (mut pire, mut temps) = (depart.abs(), 0.0f32);
        while temps < 3.0 {
            freiner_penche(&mut world, v, 0.1, 0.3);
            pire = pire.max(inclinaison(&world, v).abs());
            temps += TICK;
        }
        let tombe = world.vehicle_balance(ASSEMBLY).expect("équilibre").fallen;
        println!("T-386 arrêt en virage, ABS {abs} : {temps:.2} s, inclinaison au plus {pire:.3} rad, tombé {tombe}, {:.3} m/s", world.velocity(v).expect("vitesse").length());
        assert!(!tombe && pire < depart.abs() + 0.1);
        assert!(world.velocity(v).expect("vitesse").length() < 1.0);
    }
}

/// Un deux-roues posé sur une dalle inclinée de `pente` rad, d'axe `axe` (X : la pente monte vers son avant, −Z ;
/// Z : elle monte vers sa gauche), sa base sur la dalle à l'origine.
fn moto_sur_la_pente(desc: VehicleDesc, axe: Vec3, pente: f32) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    let tourne = Quat::from_axis_angle(axe, pente);
    let normale = tourne * Vec3::Y;
    world
        .add_assembly(
            BodyKind::Static,
            -normale * 0.5,
            tourne,
            &[collider([300.0, 0.5, 300.0], 1000.0, 1.0)],
        )
        .expect("pente");
    let volume = 8.0 * MOTO_DEMI[0] * MOTO_DEMI[1] * MOTO_DEMI[2];
    let cadre = world
        .add_assembly(
            BodyKind::Dynamic,
            normale * hauteur_equilibre(),
            tourne,
            &[collider(MOTO_DEMI, MOTO_MASSE / volume, 0.5)],
        )
        .expect("cadre");
    let montures: Vec<WheelMount> = MOTO_ROUES
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, z),
        })
        .collect();
    world.attach_vehicle(
        ASSEMBLY,
        &[cadre],
        desc,
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    (world, cadre)
}

#[test]
fn t391_sur_une_pente_garee_elle_tient_droite_et_ne_glisse_pas_et_elle_la_monte_droite() {
    let pente = 10.0f32.to_radians();
    // Garée dans le sens de la pente, puis en travers : la béquille la tient droite contre la verticale de la gravité,
    // non contre la normale du sol (ADR-215 D2), et le frein de stationnement de la roue arrière la retient.
    for axe in [Vec3::X, Vec3::Z] {
        let (mut world, v) = moto_sur_la_pente(moto(Some(equilibre())), axe, pente);
        avancer(&mut world, 1.0);
        let depart = world.pose(v).expect("pose").translation;
        avancer(&mut world, 10.0);
        let fin = world.pose(v).expect("pose").translation;
        let penche = inclinaison(&world, v);
        println!(
            "T-391 garée, axe {axe:?} : inclinaison {penche:.4}, glissé de {:.4} m",
            (fin - depart).length()
        );
        assert!(penche.abs() < 0.02, "axe {axe:?} : droite, {penche}");
        assert!(
            (fin - depart).length() < 0.05,
            "axe {axe:?} : glissée de {} m",
            (fin - depart).length()
        );
        assert!(!world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen);
    }
    // Conduite, elle la monte droite.
    let (mut world, v) = moto_sur_la_pente(moto(Some(equilibre())), Vec3::X, pente);
    let depart = world.pose(v).expect("pose").translation;
    let mut pire = 0.0f32;
    for _ in 0..(8.0 / TICK) as u32 {
        rouler(&mut world, v, 3.0, 0.0);
        pire = pire.max(inclinaison(&world, v).abs());
    }
    let fin = world.pose(v).expect("pose").translation;
    println!(
        "T-391 montée : {:.2} m de dénivelé, inclinaison au pire {pire:.4}",
        fin.y - depart.y
    );
    // Partie arrêtée, 8 s à 3 m/s au plus le long de 10° : un peu moins de 4,2 m de dénivelé.
    assert!(
        fin.y - depart.y > 2.0,
        "elle monte : {} m",
        fin.y - depart.y
    );
    assert!(pire < 0.05, "droite en montant : {pire}");
    assert!(!world.vehicle_balance(ASSEMBLY).expect("déclaré").fallen);
}

// ADR-213 D4 : l'hélice d'un propulseur (T-509).

/// Une tuyère sans réserve ni retard, mise à l'eau : son disque de 0,4 bloc au point du propulseur.
fn helice_a_l_eau(avance: f32, reaction: f32) -> ax_vehicle::thruster::Propeller {
    ax_vehicle::thruster::Propeller {
        medium: ax_vehicle::thruster::propeller_medium::WATER,
        diameter: 0.4,
        advance_speed: avance,
        reaction_torque: reaction,
        inertia: 0.0,
    }
}

fn tuyere_franche() -> ThrusterDesc {
    let mut t = tuyere(NO_STORE);
    t.response = 0.0;
    t
}

/// Le châssis sans roue, sa tuyère à l'hélice donnée, plein gaz pendant `secondes` ; dans une eau qui le couvre ou non.
fn pousser_a_l_eau(
    helice: Option<ax_vehicle::thruster::Propeller>,
    eau: Option<f32>,
    secondes: f32,
) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    let v = poser_sans_roue(&mut world, sans_roue(vec![tuyere_franche()]), 0.02);
    if let Some(densite) = eau {
        world.set_fluid(Some(ax_physics::FluidEnvironment {
            surface_y: 100.0,
            density: densite,
        }));
    }
    if let Some(helice) = helice {
        assert_eq!(world.set_propellers(ASSEMBLY, &[(0, helice)]), Some(0));
    }
    conduire(&mut world, VehicleInput::NONE);
    avancer(&mut world, 0.5);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, secondes);
    (world, v)
}

#[test]
fn t509_une_helice_hors_de_l_eau_ne_pousse_pas() {
    let (world, v) = pousser_a_l_eau(Some(helice_a_l_eau(0.0, 0.0)), None, 1.0);
    assert_eq!(
        world.thruster_reports()[0].thrust,
        0.0,
        "hors de l'eau, rien"
    );
    assert!(
        world.velocity(v).unwrap().length() < 0.05,
        "il ne bouge pas"
    );
    // La même tuyère sans hélice déclarée pousse partout (ADR-204 à l'identique).
    let (temoin, _) = pousser_a_l_eau(None, None, 1.0);
    assert!(temoin.thruster_reports()[0].thrust > 5900.0);
}

#[test]
fn t509_sous_l_eau_la_poussee_suit_la_densite() {
    let (eau_douce, _) = pousser_a_l_eau(Some(helice_a_l_eau(0.0, 0.0)), Some(1000.0), 0.1);
    let (eau_de_mer, _) = pousser_a_l_eau(Some(helice_a_l_eau(0.0, 0.0)), Some(1025.0), 0.1);
    let douce = eau_douce.thruster_reports()[0].thrust;
    let mer = eau_de_mer.thruster_reports()[0].thrust;
    assert!((douce - 6000.0).abs() < 1.0, "eau douce : {douce}");
    assert!((mer - 6150.0).abs() < 1.5, "eau de mer : {mer}");
}

#[test]
fn t509_la_poussee_tombe_avec_l_avance() {
    // Avance déclarée de 3 m/s : la poussée vaut 6 000 · (1 − v/3) à la vitesse v du point le long de son axe.
    let (world, v) = pousser_a_l_eau(Some(helice_a_l_eau(3.0, 0.0)), Some(1000.0), 2.0);
    let vitesse = -world.velocity(v).unwrap().z;
    let poussee = world.thruster_reports()[0].thrust;
    assert!(vitesse > 0.3, "il avance : {vitesse}");
    assert!(poussee < 6000.0 * 0.95, "la poussée baisse : {poussee}");
    assert!(
        (poussee - 6000.0 * (1.0 - vitesse / 3.0)).abs() < 6000.0 * 0.05,
        "{poussee} à {vitesse} m/s"
    );
}

#[test]
fn t509_le_couple_de_reaction_tourne_le_corps_autour_de_l_axe() {
    // L'axe de poussée est −Z : un couple de réaction positif fait tourner autour de −Z.
    let premier = |reaction: f32| {
        let mut world = monde();
        let v = poser_sans_roue(&mut world, sans_roue(vec![tuyere_franche()]), 0.02);
        world.set_fluid(Some(ax_physics::FluidEnvironment {
            surface_y: 100.0,
            density: 1000.0,
        }));
        assert_eq!(
            world.set_propellers(ASSEMBLY, &[(0, helice_a_l_eau(0.0, reaction))]),
            Some(0)
        );
        conduire(&mut world, VehicleInput::NONE);
        avancer(&mut world, 0.5);
        let avant = world.angular_velocity(v).unwrap().z;
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        world.advance(TICK);
        world.angular_velocity(v).unwrap().z - avant
    };
    let sans = premier(0.0);
    let avec = premier(4000.0);
    assert!(
        avec < sans - 1.0e-3,
        "le roulis autour de −Z : {avec} contre {sans}"
    );
}

#[test]
fn t509_une_helice_hors_bornes_ou_hors_rang_est_refusee() {
    let mut world = monde();
    poser_sans_roue(&mut world, sans_roue(vec![tuyere_franche()]), 0.02);
    let mut folle = helice_a_l_eau(0.0, 0.0);
    folle.medium = 9;
    assert_eq!(
        world.set_propellers(ASSEMBLY, &[(0, folle), (3, helice_a_l_eau(0.0, 0.0))]),
        Some(2)
    );
}

// --- ADR-213 D4, tranche 4 : un moteur électrique mène l'arbre des hélices d'un véhicule sans roue. ---

/// Un véhicule sans roue, sans moteur à combustion : un moteur électrique couplé à la boîte (directe) mène le
/// ventilateur par l'arbre, sur la réserve de rang 0 (kWh).
fn electrique_a_ventilateur(capacite: f32) -> VehicleDesc {
    let mut d = sans_roue(vec![ventilateur()]);
    d.flags = vehicle_flags::POWERTRAIN | vehicle_flags::NO_ENGINE;
    d.transmission.kind = transmission_kind::DIRECT;
    d.transmission.final_drive = 1.0;
    d.transmission.efficiency = 0.95;
    d.torque_curve.clear();
    d.gears.clear();
    d.energy = EnergyDesc {
        capacities: [capacite, 0.0, 0.0, 0.0],
        ..EnergyDesc::NONE
    };
    d.motors = vec![MotorDesc {
        store: 0,
        coupling: motor_coupling::TRANSMISSION,
        wheels: 0,
        max_rpm: 6000.0,
        efficiency: 0.9,
        ratio: 0.0,
        regen_lift_off: 0.0,
        regen_brake: 0.0,
        regen_efficiency: 0.7,
        torque_curve: vec![[0.0, 150.0], [6000.0, 150.0]],
    }];
    d
}

#[test]
fn t512_un_moteur_electrique_mene_l_arbre_d_un_vehicule_sans_roue() {
    let mut world = monde();
    let v = poser_sans_roue(&mut world, electrique_a_ventilateur(10.0), 0.02);
    conduire(&mut world, moteur_autorise(VehicleInput::NONE));
    avancer(&mut world, 0.5);
    conduire(&mut world, moteur_autorise(entree(1.0, 0.0, 0.0)));
    avancer(&mut world, 8.0);
    let snapshot = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert!(
        snapshot.shaft_speed > 100.0,
        "le moteur fait tourner l'arbre : {} rad/s",
        snapshot.shaft_speed
    );
    let poussee = world.thruster_reports()[0].thrust;
    assert!(poussee > 1000.0, "le ventilateur pousse : {poussee} N");
    assert!(
        snapshot.energy.stores[0] < 10.0,
        "la réserve se vide : {}",
        snapshot.energy.stores[0]
    );
    assert!(
        vers_l_avant(&world, v) > 1.0,
        "il avance : {} m/s",
        vers_l_avant(&world, v)
    );
    // Moteur non autorisé, rien ne tourne : c'est bien lui qui mène l'arbre.
    let mut world = monde();
    let v = poser_sans_roue(&mut world, electrique_a_ventilateur(10.0), 0.02);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 4.0);
    assert_eq!(world.thruster_reports()[0].thrust, 0.0);
    assert!(
        vers_l_avant(&world, v).abs() < 0.05,
        "sans moteur, il reste"
    );
}

// ADR-213 D5, A247 : la poussée vectorielle d'un propulseur, sans second corps.

/// Une tuyère qui braque sa poussée autour de +Y, de `angle` rad à pleine entrée `entree`, le gain valant 1.
fn orientable(entree: u8, angle: f32) -> ax_vehicle::thruster::Gimbal {
    ax_vehicle::thruster::Gimbal {
        input: entree,
        axis: [0.0, 1.0, 0.0],
        gain: 1.0,
        max_angle: angle,
    }
}

/// Le châssis sans roue, sa tuyère orientable posée, plein gaz deux secondes, la direction à `steer` : sa vitesse de
/// lacet, sa vitesse, et la poussée que la tuyère a donnée.
fn virer_a_la_tuyere(gimbal: Option<ax_vehicle::thruster::Gimbal>, steer: f32) -> (f32, Vec3, f32) {
    let mut world = monde();
    let v = poser_sans_roue(&mut world, sans_roue(vec![tuyere_franche()]), 0.02);
    if let Some(gimbal) = gimbal {
        assert_eq!(world.set_gimbals(ASSEMBLY, &[(0, gimbal)]), Some(0));
    }
    conduire(&mut world, entree(1.0, 0.0, steer));
    avancer(&mut world, 2.0);
    (
        world.angular_velocity(v).expect("châssis").y,
        world.velocity(v).expect("châssis"),
        world.thruster_reports()[0].thrust,
    )
}

#[test]
fn a247_une_poussee_vectorielle_fait_virer_le_chassis_du_cote_de_la_direction() {
    use ax_vehicle::thruster::gimbal_input;
    let (droit, vitesse, poussee) = virer_a_la_tuyere(None, 0.0);
    assert!(
        droit.abs() < 1.0e-3 && vitesse.x.abs() < 1.0e-3,
        "{droit} {vitesse:?}"
    );
    // Sans braquage déclaré, la direction ne change rien : ADR-204 à l'identique.
    let (sans, _, _) = virer_a_la_tuyere(None, 1.0);
    assert!(
        sans.abs() < 1.0e-3,
        "la direction ne braque pas une tuyère sans gimbal : {sans}"
    );
    // Direction à droite : la poussée, à l'arrière, part vers la gauche ; l'avant vire à droite (lacet négatif).
    let (droite, _, poussee_droite) =
        virer_a_la_tuyere(Some(orientable(gimbal_input::STEER, 0.5)), 1.0);
    let (gauche, _, _) = virer_a_la_tuyere(Some(orientable(gimbal_input::STEER, 0.5)), -1.0);
    assert!(droite < -0.05, "à droite : lacet {droite}");
    assert!(gauche > 0.05, "à gauche : lacet {gauche}");
    assert!(
        (droite + gauche).abs() < 0.05 * droite.abs(),
        "symétrique : {droite} et {gauche}"
    );
    // La poussée garde sa norme : seul son sens change.
    assert!(
        (poussee_droite - poussee).abs() < 1.0,
        "{poussee_droite} contre {poussee}"
    );
    // À demi-braquage l'angle est la moitié : un demi-radian à pleine entrée, un quart à moitié.
    let (moitie, _, _) = virer_a_la_tuyere(Some(orientable(gimbal_input::STEER, 0.5)), 0.5);
    assert!(
        moitie < 0.0 && moitie > droite,
        "à moitié : {moitie} entre 0 et {droite}"
    );
    // Une tuyère liée à une autre entrée n'écoute pas la direction.
    let (lacet, _, _) = virer_a_la_tuyere(Some(orientable(gimbal_input::YAW, 0.5)), 1.0);
    assert!(lacet.abs() < 1.0e-3, "{lacet}");
}

#[test]
fn a247_la_poussee_vectorielle_est_jugee_au_natif() {
    use ax_vehicle::thruster::{gimbal_input, Gimbal};
    let mut world = monde();
    poser_sans_roue(&mut world, sans_roue(vec![tuyere_franche()]), 0.02);
    let bon = orientable(gimbal_input::STEER, 0.5);
    assert_eq!(world.set_gimbals(ASSEMBLY, &[(0, bon)]), Some(0));
    for refuse in [
        (3, bon),
        (
            0,
            Gimbal {
                max_angle: 2.0,
                ..bon
            },
        ),
        (
            0,
            Gimbal {
                max_angle: -0.1,
                ..bon
            },
        ),
        (0, Gimbal { gain: 1.5, ..bon }),
        (
            0,
            Gimbal {
                axis: [0.0; 3],
                ..bon
            },
        ),
        (
            0,
            Gimbal {
                axis: [f32::NAN, 0.0, 1.0],
                ..bon
            },
        ),
        (0, Gimbal { input: 9, ..bon }),
    ] {
        assert_eq!(
            world.set_gimbals(ASSEMBLY, &[refuse]),
            Some(1),
            "{refuse:?}"
        );
    }
    let inconnu = Handle {
        index: 9,
        generation: 1,
    };
    assert_eq!(world.set_gimbals(inconnu, &[(0, bon)]), None);
}

/// Une table thermique de points `(x, y)`.
fn table_thermique(points: &[[f32; 2]]) -> ThermalTable {
    let mut table = ThermalTable {
        count: u8::try_from(points.len()).expect("au plus six points"),
        ..ThermalTable::default()
    };
    table.points[..points.len()].copy_from_slice(points);
    table
}

/// La température du moteur de la berline : 5 K/s à pleine charge, retour vers l'air en 40 s, couple réduit à froid.
fn moteur_thermique(power: &[[f32; 2]], crank: &[[f32; 2]]) -> ThermalDesc {
    ThermalDesc {
        target: thermal_target::ENGINE,
        rank: 0,
        cooling: 40.0,
        airflow_cooling: 0.0,
        heat: table_thermique(&[[0.0, 0.0], [1.0, 5.0]]),
        power: table_thermique(power),
        crank: table_thermique(crank),
    }
}

#[test]
fn adr214_d6_le_froid_retire_du_couple_et_la_temperature_monte_sous_charge() {
    let vitesse = |power: &[[f32; 2]]| {
        let mut d = berline();
        d.thermals = vec![moteur_thermique(power, &[])];
        let (mut world, v) = sur_le_plat(d, [200.0, 200.0], 1.0);
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        avancer(&mut world, 3.0);
        let snapshot = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
        (vers_l_avant(&world, v), snapshot.thermals[0])
    };
    let (plein, chaud) = vitesse(&[[200.0, 1.0]]);
    let (froid, _) = vitesse(&[[200.0, 0.5]]);
    assert!(
        froid < 0.8 * plein,
        "un moteur à la moitié de son couple accélère moins : {froid} m/s contre {plein}"
    );
    assert!(
        chaud > 288.15 + 3.0,
        "trois secondes à pleine charge l'ont chauffé : {chaud} K"
    );
    // Sans la déclarer, la température n'existe pas : rien dans le véhicule, rien rapporté.
    let (mut world, _) = sur_le_plat(berline(), [200.0, 200.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    assert!(world
        .vehicle_snapshot(ASSEMBLY)
        .expect("véhicule")
        .thermals
        .is_empty());
    assert!(world.thermal_reports().is_empty());
}

#[test]
fn adr214_d6_le_rapport_donne_la_temperature_et_le_facteur_de_puissance() {
    let mut d = berline();
    d.thermals = vec![moteur_thermique(&[[273.0, 0.5], [343.0, 1.0]], &[])];
    let (mut world, _) = sur_le_plat(d, [200.0, 200.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 1.0);
    let rapports = world.thermal_reports();
    assert_eq!(rapports.len(), 1);
    assert_eq!(rapports[0].index, 0, "le moteur au rang 0");
    assert!(rapports[0].temperature > 288.15);
    let attendu = 0.5 + 0.5 * (rapports[0].temperature - 273.0) / 70.0;
    assert!(
        (rapports[0].power - attendu).abs() < 1.0e-4,
        "{} contre {attendu}",
        rapports[0].power
    );
}

#[test]
fn adr214_d6_le_froid_allonge_le_demarreur() {
    let demarre_apres = |crank: &[[f32; 2]]| {
        let mut d = berline();
        d.engine.starter_time = 1.0;
        d.thermals = vec![moteur_thermique(&[], crank)];
        d.energy = EnergyDesc::NONE;
        let (mut world, _) = sur_le_plat(d, [200.0, 200.0], 1.0);
        let mut contact = entree(0.0, 0.0, 0.0);
        contact.native_flags |= native_input_flags::IGNITION;
        conduire(&mut world, contact);
        let mut secondes = 0.0;
        while secondes < 6.0 {
            world.advance(TICK);
            secondes += TICK;
            if world.vehicle_reports()[0].flags & vehicle_report_flags::RUNNING != 0 {
                return secondes;
            }
        }
        f32::INFINITY
    };
    let normal = demarre_apres(&[]);
    assert!(
        (normal - 1.0).abs() < 0.1,
        "sans table, le démarreur du moteur : {normal} s"
    );
    // À 288,15 K, la table [[253 K, 4 s], [293 K, 0,8 s]] donne 4 − 3,2 × 35,15 / 40 = 1,19 s.
    let froid = demarre_apres(&[[253.0, 4.0], [293.0, 0.8]]);
    assert!(
        (froid - 1.19).abs() < 0.1,
        "à l'air standard, la table l'allonge : {froid} s"
    );
}

#[test]
fn adr214_d6_un_vehicule_endormi_refroidit_et_la_temperature_se_rattrape_au_reveil() {
    let mut d = berline();
    d.engine.starter_time = 1.0;
    d.thermals = vec![moteur_thermique(&[], &[])];
    let (mut world, _) = sur_le_plat(d, [200.0, 200.0], 1.0);
    // Chauffé à 400 K par une sauvegarde, moteur arrêté (démarreur, contact coupé).
    assert_eq!(world.set_temperatures(ASSEMBLY, &[], &[400.0]), Some(1));
    assert_eq!(
        world.vehicle_snapshot(ASSEMBLY).expect("véhicule").thermals,
        vec![400.0]
    );
    avancer(&mut world, 60.0);
    // Un conducteur qui bouge réveille le véhicule : le refroidissement dormi se rattrape. exp(−60/40) = 0,2231.
    conduire(&mut world, entree(0.0, 0.0, 0.5));
    avancer(&mut world, 0.1);
    let froid = world.vehicle_snapshot(ASSEMBLY).expect("véhicule").thermals[0];
    let attendu = 288.15 + (400.0 - 288.15) * (-60.0f32 / 40.0).exp();
    assert!(
        (froid - attendu).abs() < 3.0,
        "60 s plus tard : {froid} K contre {attendu}"
    );
    // Un compte qui n'est pas celui du véhicule refuse tout ; un véhicule inconnu n'est pas un véhicule.
    assert_eq!(world.set_temperatures(ASSEMBLY, &[1.0], &[400.0]), Some(0));
    assert_eq!(world.set_temperatures(ASSEMBLY, &[], &[f32::NAN]), Some(0));
    assert_eq!(
        world.set_temperatures(
            Handle {
                index: 9,
                generation: 1
            },
            &[],
            &[400.0]
        ),
        None
    );
}

#[test]
fn adr214_d6_la_temperature_d_un_propulseur_module_sa_poussee() {
    let poussee = |power: &[[f32; 2]]| {
        let mut world = monde();
        let mut d = description(0);
        d.thrusters = vec![ThrusterDesc {
            node: 0,
            drive: thruster_drive::DIRECT,
            store: NO_STORE,
            flags: 0,
            axis: [0.0, 1.0, 0.0],
            max_thrust: 20_000.0,
            reverse: 0.0,
            response: 0.0,
            max_torque: 0.0,
            shaft_rpm: 0.0,
            consumption: Vec::new(),
        }];
        d.thermals = vec![ThermalDesc {
            target: thermal_target::THRUSTER,
            rank: 0,
            cooling: 40.0,
            airflow_cooling: 0.0,
            heat: ThermalTable::default(),
            power: table_thermique(power),
            crank: ThermalTable::default(),
        }];
        let chassis = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, 100.0, 0.0),
                Quat::IDENTITY,
                &[collider(
                    DEMI,
                    MASSE / (8.0 * DEMI[0] * DEMI[1] * DEMI[2]),
                    0.5,
                )],
            )
            .expect("corps");
        world.set_gravity_scale(chassis, 0.0);
        world.attach_vehicle(
            ASSEMBLY,
            &[chassis],
            d,
            &[],
            &[],
            &[ThrusterMount {
                body: 0,
                point: Vec3::ZERO,
                axis: Vec3::Y,
            }],
            CollisionGroups::ALL,
        );
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        world.advance(TICK);
        world.advance(TICK);
        world.thruster_reports()[0].thrust
    };
    assert_eq!(poussee(&[]), 20_000.0, "sans table, la poussée entière");
    let reduite = poussee(&[[200.0, 0.25]]);
    assert!(
        (reduite - 5_000.0).abs() < 1.0,
        "un quart de la poussée à froid : {reduite}"
    );
}

#[test]
fn adr214_d6_le_bloc_d_etat_porte_les_temperatures() {
    use ax_physics::state::{AssemblyState, StateError};
    let mut d = berline();
    d.thermals = vec![moteur_thermique(&[], &[])];
    let (mut world, _) = sur_le_plat(d, [200.0, 200.0], 1.0);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 2.0);
    let snapshot = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(snapshot.thermals.len(), 1);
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
    assert_eq!(
        u16::from_le_bytes([octets[26], octets[27]]),
        1,
        "les températures au u16 de l'octet 26 de l'en-tête"
    );
    assert_eq!(AssemblyState::decode(&octets), Ok(etat.clone()));
    let mut faux = octets.clone();
    let fin = faux.len();
    faux[fin - 8..fin - 4].copy_from_slice(&f32::NAN.to_le_bytes());
    assert_eq!(AssemblyState::decode(&faux), Err(StateError::NotFinite));
    // Rendue au véhicule, la température repart de là.
    assert_eq!(world.set_temperatures(ASSEMBLY, &[], &[330.0]), Some(1));
    assert!(world.restore_vehicle(ASSEMBLY, &snapshot));
    assert_eq!(
        world.vehicle_snapshot(ASSEMBLY).expect("véhicule").thermals,
        snapshot.thermals
    );
    let mut autre = snapshot;
    autre.thermals.clear();
    assert!(
        !world.restore_vehicle(ASSEMBLY, &autre),
        "un autre nombre de températures"
    );
}

#[test]
fn adr214_d6_deux_vehicules_chauffes_memes_bits() {
    let essai = || {
        let mut d = berline();
        d.thermals = vec![moteur_thermique(&[[273.0, 0.5], [343.0, 1.0]], &[])];
        let (mut world, v) = sur_le_plat(d, [200.0, 200.0], 1.0);
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        avancer(&mut world, 5.0);
        (
            world.vehicle_snapshot(ASSEMBLY).expect("véhicule").thermals[0].to_bits(),
            world
                .pose(v)
                .expect("pose")
                .translation
                .to_array()
                .map(f32::to_bits),
        )
    };
    assert_eq!(essai(), essai());
}

// CAP-100, ADR-228 : les roues escamotables.

/// Une jambe qui remonte de `course` blocs en `duree` secondes, sans tourner.
fn glissiere(course: f32, duree: f32) -> Retract {
    Retract {
        pivot: [0.0; 3],
        axis: [1.0, 0.0, 0.0],
        angle: 0.0,
        offset: [0.0, course, 0.0],
        time: duree,
        under_load: false,
    }
}

/// Le même escamotage pour les quatre roues.
fn quatre(retract: Retract) -> Vec<(u16, Retract)> {
    (0..4).map(|rang| (rang, retract)).collect()
}

/// La même commande pour les quatre roues, la position laissée au natif.
fn commander(world: &mut PhysicsWorld, commande: f32) {
    let entree = Retraction {
        position: f32::NAN,
        command: commande,
    };
    assert!(world.set_retractions(ASSEMBLY, &[entree; 4]).is_some());
}

/// La position d'escamotage de chaque roue.
fn positions(world: &PhysicsWorld) -> Vec<f32> {
    world
        .wheel_retractions(ASSEMBLY)
        .expect("véhicule")
        .iter()
        .map(|etat| etat.position)
        .collect()
}

#[test]
fn cap100_une_roue_sortie_ne_change_pas_un_bit_de_la_course() {
    // Le même véhicule, la même manœuvre : sans escamotage, et avec un escamotage que rien ne commande.
    let course = |retracts: Option<Retract>| {
        let (mut world, v) = sur_le_plat(berline(), [40.0, 2500.0], 1.0);
        if let Some(retract) = retracts {
            assert_eq!(
                world.set_wheel_retracts(ASSEMBLY, &quatre(retract)),
                Some(0)
            );
        }
        let fin = jouer(&mut world, v, &manoeuvre(240));
        (
            fin.0.to_array().map(f32::to_bits),
            fin.1.to_array().map(f32::to_bits),
            fin.2.to_array().map(f32::to_bits),
            world.vehicle_snapshot(ASSEMBLY),
            world.wheel_reports(),
        )
    };
    let sans = course(None);
    let tourne = Retract {
        angle: 1.3,
        pivot: [0.3, 0.1, -0.2],
        axis: [0.1, 0.2, 1.0],
        ..glissiere(0.4, 2.0)
    };
    assert_eq!(course(Some(tourne)), sans);
    let etat = sans.3.expect("véhicule");
    assert!(etat.retractions.is_empty(), "rien au bloc d'état");
}

#[test]
fn cap100_en_vol_la_roue_se_range_a_sa_vitesse_et_ressort() {
    let mut world = monde();
    vehicule(&mut world, Vec3::new(0.0, 4000.0, 0.0), Quat::IDENTITY);
    // La roue avant droite ne s'escamote pas : le témoin de la hauteur, au même instant du pas.
    let mut jambes = quatre(glissiere(0.5, 2.0));
    jambes.remove(1);
    assert_eq!(world.set_wheel_retracts(ASSEMBLY, &jambes), Some(0));
    avancer(&mut world, 0.1);
    assert_eq!(positions(&world), [0.0; 4], "rien ne la commande");
    commander(&mut world, 1.0);
    avancer(&mut world, 1.0);
    for (rang, position) in positions(&world).into_iter().enumerate() {
        if rang == 1 {
            assert_eq!(position, 0.0, "sans escamotage");
            continue;
        }
        assert!((position - 0.5).abs() < 1.0e-3, "à mi-course : {position}");
    }
    // L'ancrage du rayon suit la jambe : un quart de bloc plus haut qu'une roue sortie.
    let hauteur = |world: &PhysicsWorld| {
        let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
        roues[0].anchor.y - roues[1].anchor.y
    };
    let moitie = hauteur(&world);
    let quantum = world.wheel_reports()[0].retraction;
    assert!((f32::from(quantum) / 65535.0 - 0.5).abs() < 1.0e-3);
    avancer(&mut world, 1.2);
    assert_eq!(
        positions(&world),
        [1.0, 0.0, 1.0, 1.0],
        "rangée, au bit près"
    );
    assert_eq!(world.wheel_reports()[3].retraction, u16::MAX);
    let rangee = hauteur(&world);
    assert!(
        (rangee - moitie - 0.25).abs() < 2.0e-3,
        "{moitie} puis {rangee}"
    );
    commander(&mut world, 0.0);
    avancer(&mut world, 2.2);
    assert_eq!(positions(&world), [0.0; 4], "ressortie, au bit près");
    assert!((hauteur(&world) - rangee + 0.5).abs() < 2.0e-3);
}

#[test]
fn cap100_la_jambe_qui_tourne_emmene_le_contact_de_la_roue() {
    // Chaque roue bascule de 90° autour d'une charnière, un demi-bloc au-dessus d'elle, vers l'avant (+X mène +Y à +Z :
    // l'angle négatif mène le bas de la jambe à -Z).
    let mut world = monde();
    let v = vehicule(&mut world, Vec3::new(0.0, 4000.0, 0.0), Quat::IDENTITY);
    let jambes: Vec<(u16, Retract)> = QUATRE
        .iter()
        .enumerate()
        .map(|(rang, &(x, z))| {
            (
                rang as u16,
                Retract {
                    pivot: [x, 0.0, z],
                    angle: std::f32::consts::FRAC_PI_2,
                    offset: [0.0; 3],
                    ..glissiere(0.0, 1.0)
                },
            )
        })
        .collect();
    assert_eq!(world.set_wheel_retracts(ASSEMBLY, &jambes), Some(0));
    commander(&mut world, 1.0);
    avancer(&mut world, 1.1);
    let chassis = world.pose(v).expect("pose").translation;
    for (roue, (x, z)) in world
        .vehicle_wheels(ASSEMBLY)
        .expect("véhicule")
        .iter()
        .zip(QUATRE)
    {
        let ancrage = roue.anchor - chassis;
        assert!(
            (ancrage.x - x).abs() < 0.01 && (ancrage.z - (z - REPOS)).abs() < 0.02,
            "{ancrage:?} pour ({x}, {z})"
        );
    }
}

#[test]
fn cap100_une_roue_rangee_ne_porte_plus_et_le_ventre_touche_le_sol() {
    let tomber = |commande: f32| {
        let mut world = monde();
        dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
        let v = vehicule(&mut world, Vec3::new(0.0, 1.5, 0.0), Quat::IDENTITY);
        assert_eq!(
            world.set_wheel_retracts(ASSEMBLY, &quatre(glissiere(0.5, 2.0))),
            Some(0)
        );
        // Une sauvegarde rend la position avant le premier pas.
        let entree = Retraction {
            position: commande,
            command: commande,
        };
        assert!(world.set_retractions(ASSEMBLY, &[entree; 4]).is_some());
        avancer(&mut world, 3.0);
        (
            world.pose(v).expect("pose").translation.y,
            world.vehicle_wheels(ASSEMBLY).expect("véhicule").to_vec(),
        )
    };
    let (posee, roues) = tomber(0.0);
    assert!((posee - hauteur_equilibre()).abs() < 0.02, "{posee}");
    assert!(roues.iter().all(|roue| roue.on_ground && roue.load > 0.0));
    let (ventre, roues) = tomber(1.0);
    assert!((ventre - DEMI[1]).abs() < 0.03, "sur le ventre : {ventre}");
    assert!(roues
        .iter()
        .all(|roue| !roue.on_ground && roue.load == 0.0 && roue.material.is_none()));
}

#[test]
fn cap100_au_sol_la_roue_attend_sauf_si_sa_definition_le_permet() {
    let ranger = |under_load: bool, commande: f32| {
        let mut world = monde();
        dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
        let v = vehicule(
            &mut world,
            Vec3::new(0.0, hauteur_equilibre(), 0.0),
            Quat::IDENTITY,
        );
        let jambe = Retract {
            under_load,
            ..glissiere(0.5, 1.0)
        };
        assert_eq!(world.set_wheel_retracts(ASSEMBLY, &quatre(jambe)), Some(0));
        avancer(&mut world, 8.0);
        assert_eq!(world.is_sleeping(v), Some(true), "posé, il dort");
        commander(&mut world, commande);
        avancer(&mut world, 8.0);
        (world, v)
    };
    let (world, v) = ranger(false, 1.0);
    assert_eq!(positions(&world), [0.0; 4], "elle porte : elle attend");
    assert!((world.pose(v).expect("pose").translation.y - hauteur_equilibre()).abs() < 0.02);
    assert_eq!(
        world.is_sleeping(v),
        Some(true),
        "une roue retenue ne le tient pas éveillé"
    );
    // À mi-course, la garde au sol descend d'autant : une hauteur réglable.
    let (mut world, v) = ranger(true, 0.5);
    assert_eq!(positions(&world), [0.5; 4]);
    let y = world.pose(v).expect("pose").translation.y;
    assert!((y - (hauteur_equilibre() - 0.25)).abs() < 0.03, "{y}");
    assert_eq!(world.is_sleeping(v), Some(true), "arrivée, il se rendort");
    // Et ressortir soulève le véhicule, roues au sol.
    commander(&mut world, 0.0);
    avancer(&mut world, 3.0);
    let y = world.pose(v).expect("pose").translation.y;
    assert!((y - hauteur_equilibre()).abs() < 0.03, "{y}");
}

#[test]
fn cap100_une_course_lente_sous_charge_ne_s_endort_pas_en_chemin() {
    // 5 mm par seconde, sous le seuil de sommeil des corps : seule la course de la première roue le tient éveillé.
    let (mut world, v) = sur_le_plat(berline(), [40.0, 40.0], 1.0);
    let lente = Retract {
        under_load: true,
        ..glissiere(0.3, 60.0)
    };
    assert_eq!(world.set_wheel_retracts(ASSEMBLY, &quatre(lente)), Some(0));
    avancer(&mut world, 5.0);
    assert_eq!(world.is_sleeping(v), Some(true), "à l'arrêt, il dort");
    let sortie = Retraction {
        position: f32::NAN,
        command: 0.0,
    };
    let range = Retraction {
        command: 1.0,
        ..sortie
    };
    assert!(world
        .set_retractions(ASSEMBLY, &[range, sortie, sortie, sortie])
        .is_some());
    avancer(&mut world, 30.0);
    assert_eq!(world.is_sleeping(v), Some(false), "la course continue");
    let positions = positions(&world);
    assert!((positions[0] - 0.5).abs() < 2.0e-3, "{positions:?}");
    assert_eq!(positions[1..], [0.0; 3]);
}

#[test]
fn cap100_une_seule_roue_au_sol_retient_toutes_les_autres() {
    let mut world = monde();
    // Une dalle sous la seule roue avant gauche.
    dalle(&mut world, -0.8, -1.4, 0.0, [0.3, 0.3], 0.8);
    vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    let mut jambes = quatre(glissiere(0.5, 1.0));
    jambes[3].1.under_load = true;
    assert_eq!(world.set_wheel_retracts(ASSEMBLY, &jambes), Some(0));
    avancer(&mut world, 0.1);
    assert!(world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0].on_ground);
    assert!(!world.vehicle_wheels(ASSEMBLY).expect("véhicule")[1].on_ground);
    commander(&mut world, 1.0);
    world.advance(TICK);
    let position = positions(&world);
    assert_eq!(position[..3], [0.0; 3]);
    assert!(position[3] > 0.0, "la quatrième en a le droit");
}

#[test]
fn cap100_une_roue_directrice_se_remet_droite_en_se_rangeant() {
    // Le témoin est la même roue d'un véhicule sans escamotage : les deux roues d'un essieu ne braquent pas du même angle.
    let braquer = |jambes: &[(u16, Retract)]| {
        let mut world = monde();
        poser(
            &mut world,
            Vec3::new(0.0, 4000.0, 0.0),
            Quat::IDENTITY,
            berline(),
            &QUATRE,
        );
        assert_eq!(world.set_wheel_retracts(ASSEMBLY, jambes), Some(0));
        conduire(&mut world, entree(0.0, 0.0, 1.0));
        commander(&mut world, 0.5);
        avancer(&mut world, 1.0);
        world
    };
    let mut temoin = braquer(&[]);
    let sortie = temoin.vehicle_wheels(ASSEMBLY).expect("véhicule")[0].steer_angle;
    // Une position rendue à une roue qui ne s'escamote plus se garde, mais ne se dessine pas : la roue est sortie.
    let gardee = Retraction {
        position: 0.7,
        command: 0.7,
    };
    assert!(temoin.set_retractions(ASSEMBLY, &[gardee; 4]).is_some());
    temoin.advance(TICK);
    assert_eq!(positions(&temoin), [0.7; 4]);
    assert_eq!(temoin.wheel_reports()[0].retraction, 0);
    let mut world = braquer(&[(0, glissiere(0.5, 1.0))]);
    let rangee = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0].steer_angle;
    assert!(sortie > 0.1, "{sortie}");
    assert!(
        (rangee / sortie - 0.5).abs() < 1.0e-3,
        "à mi-course, la moitié : {rangee} pour {sortie}"
    );
    commander(&mut world, 1.0);
    avancer(&mut world, 1.0);
    let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
    assert_eq!(roues[0].steer_angle, 0.0);
    // Sans escamotage, une position n'a pas d'effet.
    assert_eq!(positions(&world)[1], 0.0);
    assert_eq!(world.wheel_reports()[1].retraction, 0);
}

#[test]
fn cap100_l_etat_garde_la_course_et_le_rejeu_la_refait_au_bit_pres() {
    let (mut world, v) = sur_le_plat(berline(), [40.0, 2500.0], 1.0);
    let jambe = Retract {
        under_load: true,
        ..glissiere(0.4, 2.0)
    };
    assert_eq!(world.set_wheel_retracts(ASSEMBLY, &quatre(jambe)), Some(0));
    commander(&mut world, 0.75);
    conduire(&mut world, entree(1.0, 0.0, 0.0));
    avancer(&mut world, 0.5);
    let corps = world.live_body(v).expect("châssis");
    let etat = world.vehicle_snapshot(ASSEMBLY).expect("véhicule");
    assert_eq!(etat.retractions.len(), 4);
    assert!(etat
        .retractions
        .iter()
        .all(|r| r.command == 0.75 && r.position > 0.2 && r.position < 0.3));

    let assembly = |vehicle: ax_physics::state::VehicleSnapshot| ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(vehicle),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let bloc = assembly(etat.clone()).encode();
    assert_eq!(bloc[..2], 16u16.to_le_bytes());
    assert_eq!(bloc[30..32], 4u16.to_le_bytes(), "compté dans l'en-tête");
    let mut sans = etat.clone();
    sans.retractions.clear();
    assert_eq!(bloc.len(), assembly(sans).encode().len() + 4 * 8);
    let relu = ax_physics::state::AssemblyState::decode(&bloc).expect("lisible");
    assert_eq!(relu.vehicle.as_ref(), Some(&etat));
    // Les huit octets de la dernière roue finissent le bloc : la position, puis la commande.
    for (depuis_la_fin, valeur) in [(8, 1.5f32), (8, -0.1), (4, f32::NAN), (4, 1.01)] {
        let mut hostile = bloc.clone();
        let at = hostile.len() - depuis_la_fin;
        hostile[at..at + 4].copy_from_slice(&valeur.to_le_bytes());
        assert_eq!(
            ax_physics::state::AssemblyState::decode(&hostile),
            Err(ax_physics::state::StateError::NotFinite)
        );
    }
    let mut trop = bloc.clone();
    trop[30..32].copy_from_slice(&33u16.to_le_bytes());
    assert_eq!(
        ax_physics::state::AssemblyState::decode(&trop),
        Err(ax_physics::state::StateError::TooLarge)
    );
    // Un bloc sans véhicule n'en porte pas la place : seul le compte de l'en-tête le trahit.
    let mut corps_seul = vec![0u8; 32];
    corps_seul[..2].copy_from_slice(&16u16.to_le_bytes());
    corps_seul[30..32].copy_from_slice(&1u16.to_le_bytes());
    assert_eq!(
        ax_physics::state::AssemblyState::decode(&corps_seul),
        Err(ax_physics::state::StateError::Length),
        "un escamotage sans véhicule"
    );

    let entrees = manoeuvre(64);
    let origine = jouer(&mut world, v, &entrees);
    let fin = world.vehicle_snapshot(ASSEMBLY);
    commander(&mut world, 0.0);
    avancer(&mut world, 1.0);
    world.set_live_body(v, corps.0, corps.1, corps.2, corps.3);
    assert!(world.restore_vehicle(ASSEMBLY, &etat));
    assert_eq!(world.vehicle_snapshot(ASSEMBLY).as_ref(), Some(&etat));
    assert_eq!(jouer(&mut world, v, &entrees), origine);
    assert_eq!(world.vehicle_snapshot(ASSEMBLY), fin);

    // Un état sans escamotage dit toutes les roues sorties ; un compte faux est refusé.
    let mut sorties = etat.clone();
    sorties.retractions.clear();
    assert!(world.restore_vehicle(ASSEMBLY, &sorties));
    assert_eq!(positions(&world), [0.0; 4]);
    let mut trois = etat;
    trois.retractions.pop();
    assert!(!world.restore_vehicle(ASSEMBLY, &trois));
}

#[test]
fn cap100_une_roue_rangee_ne_trace_ni_rayon_ni_ressort() {
    use ax_math::{DVec3, FloatingOrigin};
    use ax_model::dm::debug::overlay;

    let mut world = monde();
    vehicule(&mut world, Vec3::new(0.0, 4000.0, 0.0), Quat::IDENTITY);
    assert_eq!(
        world.set_wheel_retracts(ASSEMBLY, &[(2, glissiere(0.5, 1.0))]),
        Some(0)
    );
    let compter = |world: &PhysicsWorld| {
        let plages = world.debug_drafts(
            &FloatingOrigin::new(DVec3::ZERO),
            DVec3::ZERO,
            overlay::RAYCASTS | overlay::WHEELS | overlay::SUSPENSION,
        );
        [overlay::RAYCASTS, overlay::SUSPENSION, overlay::WHEELS].map(|bit| {
            plages
                .iter()
                .find(|plage| plage.overlay == overlay::rank(bit))
                .map_or(0, |plage| plage.segments.len())
        })
    };
    commander(&mut world, 1.0);
    avancer(&mut world, 0.5);
    assert_eq!(compter(&world), [4, 4, 64]);
    avancer(&mut world, 0.6);
    assert_eq!(compter(&world), [3, 3, 64]);
}

#[test]
fn cap100_la_portee_du_reveil_suit_la_course_et_se_rend() {
    // Une jambe qui descend de trois blocs : une tuile qui change là-dessous réveille le véhicule endormi.
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    let dessous = (Vec3::new(-1.0, -6.0, -1.0), Vec3::new(1.0, -4.0, 1.0));
    let reveille = |world: &mut PhysicsWorld| {
        avancer(world, 8.0);
        assert_eq!(world.is_sleeping(v), Some(true));
        world.wake_vehicles_near(dessous.0, dessous.1);
        world.is_sleeping(v) == Some(false)
    };
    assert!(!reveille(&mut world), "hors de portée");
    assert_eq!(
        world.set_wheel_retracts(ASSEMBLY, &quatre(glissiere(-3.0, 1.0))),
        Some(0)
    );
    assert!(reveille(&mut world), "à portée de la course");
    // La même liste ne le réveille pas ; une liste vide rend la portée d'avant.
    avancer(&mut world, 8.0);
    assert_eq!(
        world.set_wheel_retracts(ASSEMBLY, &quatre(glissiere(-3.0, 1.0))),
        Some(0)
    );
    assert_eq!(world.is_sleeping(v), Some(true));
    assert_eq!(world.set_wheel_retracts(ASSEMBLY, &[]), Some(0));
    assert_eq!(world.is_sleeping(v), Some(true), "rien n'a bougé");
    assert!(!reveille(&mut world), "hors de portée de nouveau");
}

#[test]
fn cap100_un_train_relu_la_ou_il_etait_ne_reveille_pas_son_vehicule() {
    // Posé sur le ventre, endormi : ce qu'une sauvegarde rend ne le réveille pas (ADR-153 D4) ; une commande, si.
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 8.0);
    assert_eq!(world.is_sleeping(v), Some(true));
    assert_eq!(
        world.set_wheel_retracts(ASSEMBLY, &quatre(glissiere(0.5, 1.0))),
        Some(0)
    );
    let relues = [Retraction {
        position: 1.0,
        command: 1.0,
    }; 4];
    assert!(world.set_retractions(ASSEMBLY, &relues).is_some());
    assert_eq!(positions(&world), [1.0; 4]);
    assert_eq!(world.is_sleeping(v), Some(true), "là où elles étaient");
    commander(&mut world, 0.0);
    assert_eq!(world.is_sleeping(v), Some(false), "elles sortent");
    // Un escamotage redéclaré pendant qu'une roue est rangée la déplace : il réveille.
    assert!(world.set_retractions(ASSEMBLY, &relues).is_some());
    avancer(&mut world, 8.0);
    assert_eq!(world.is_sleeping(v), Some(true));
    assert_eq!(
        world.set_wheel_retracts(ASSEMBLY, &quatre(glissiere(0.25, 1.0))),
        Some(0)
    );
    assert_eq!(world.is_sleeping(v), Some(false));
}

#[test]
fn cap100_l_escamotage_est_juge_au_natif() {
    let mut world = monde();
    vehicule(&mut world, Vec3::new(0.0, 4000.0, 0.0), Quat::IDENTITY);
    let bon = glissiere(0.5, 1.0);
    let faux = Retract { time: 0.0, ..bon };
    assert_eq!(
        world.set_wheel_retracts(ASSEMBLY, &[(0, bon), (4, bon), (1, faux)]),
        Some(2)
    );
    let inconnu = Handle {
        index: 9,
        generation: 1,
    };
    assert_eq!(world.set_wheel_retracts(inconnu, &[(0, bon)]), None);
    assert!(world.set_retractions(inconnu, &[]).is_none());
    assert!(world.wheel_retractions(inconnu).is_none());
    let demande = |command: f32| Retraction {
        position: f32::NAN,
        command,
    };
    assert!(
        world
            .set_retractions(ASSEMBLY, &[demande(1.0); 3])
            .is_none(),
        "trois pour quatre"
    );
    assert!(world
        .set_retractions(
            ASSEMBLY,
            &[
                demande(7.0),
                demande(-1.0),
                demande(f32::NAN),
                demande(0.25)
            ]
        )
        .is_some());
    let commandes: Vec<f32> = world
        .wheel_retractions(ASSEMBLY)
        .expect("véhicule")
        .iter()
        .map(|etat| etat.command)
        .collect();
    assert_eq!(commandes, [1.0, 0.0, 0.0, 0.25]);
}

#[test]
fn cap100_le_flux_de_commandes_pose_l_escamotage_et_sa_commande() {
    let mut driver = SimDriver::new();
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = driver
        .create_assembly(
            0,
            ASSEMBLY,
            WorldTransform {
                position: [0.0, 200.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            BodyKind::Dynamic,
            &[collider(DEMI, MASSE / volume, 0.0)],
        )
        .expect("châssis");
    let montures = QUATRE.map(|(x, z)| WheelMount {
        body: 0,
        center: Vec3::new(x, -REPOS, z),
    });
    driver.attach_vehicle(
        0,
        ASSEMBLY,
        &[chassis],
        description(4),
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    let flux = |op: u32, charge: &[u8]| {
        let mut flux = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
        flux.extend_from_slice(&0u32.to_le_bytes());
        flux.extend_from_slice(&op.to_le_bytes());
        flux.extend_from_slice(&(charge.len() as u32).to_le_bytes());
        flux.extend_from_slice(charge);
        while !flux.len().is_multiple_of(8) {
            flux.push(0);
        }
        flux
    };
    let entete = |compte: u16| {
        let mut octets = ASSEMBLY.index.to_le_bytes().to_vec();
        octets.extend_from_slice(&ASSEMBLY.generation.to_le_bytes());
        octets.extend_from_slice(&compte.to_le_bytes());
        octets.extend_from_slice(&[0; 2]);
        octets
    };
    // Rang, drapeaux, charnière, axe, angle, glissement, durée : la roue 1 descend sa jambe au sol, la 2 non, la 3 porte un
    // drapeau inconnu.
    let mut charge = entete(3);
    for (rang, drapeaux) in [(1u16, 1u16), (2, 0), (3, 2)] {
        charge.extend_from_slice(&rang.to_le_bytes());
        charge.extend_from_slice(&drapeaux.to_le_bytes());
        for valeur in [0.8f32, 0.0, -1.4, 0.0, 0.0, 1.0, 0.5, 0.0, 0.25, 0.0, 2.0] {
            charge.extend_from_slice(&valeur.to_le_bytes());
        }
    }
    let op = opcode::SET_WHEEL_RETRACTS;
    let effet = apply_command_stream(&mut driver, &flux(op, &charge), 1).expect("lu");
    assert_eq!((effet.applied, effet.sanitized), (1, 1), "un refus");
    let mut commandes = entete(4);
    for (commande, position) in [
        (1.0f32, f32::NAN),
        (1.0, f32::NAN),
        (0.0, 0.5),
        (1.0, f32::NAN),
    ] {
        commandes.extend_from_slice(&commande.to_le_bytes());
        commandes.extend_from_slice(&position.to_le_bytes());
    }
    let op_commandes = opcode::SET_RETRACTIONS;
    let effet = apply_command_stream(&mut driver, &flux(op_commandes, &commandes), 1).expect("lu");
    assert_eq!(effet.applied, 1);
    for (op, charge) in [(op, &charge), (op_commandes, &commandes)] {
        for coupe in [8, charge.len() - 4] {
            assert!(apply_command_stream(&mut driver, &flux(op, &charge[..coupe]), 1).is_err());
        }
        let mut trop = charge.clone();
        trop[8..10].copy_from_slice(&33u16.to_le_bytes());
        trop.resize(12 + 33 * 48, 0);
        assert!(apply_command_stream(&mut driver, &flux(op, &trop), 1).is_err());
    }
    for _ in 0..60 {
        driver.advance_all(TICK);
    }
    let etats = driver
        .world_mut(0)
        .expect("monde")
        .wheel_retractions(ASSEMBLY)
        .expect("véhicule")
        .to_vec();
    let position = |rang: usize| etats[rang].position;
    assert_eq!(position(0), 0.0, "pas escamotable");
    assert!((position(1) - 0.5).abs() < 1.0e-3, "{etats:?}");
    assert!(position(2).abs() < 1.0e-3, "elle ressort : {etats:?}");
    assert_eq!(position(3), 0.0, "drapeau refusé");
    // La jambe 1 a tourné de 0,25 rad autour de +Z et glissé d'un huitième de bloc : son ancrage le montre.
    let monde = driver.world_mut(0).expect("monde");
    let hauteur = |monde: &PhysicsWorld, rang: usize| {
        monde.vehicle_wheels(ASSEMBLY).expect("véhicule")[rang]
            .anchor
            .y
    };
    let ecart = hauteur(monde, 1) - hauteur(monde, 0);
    let attendu = 0.125 + REPOS * (1.0 - 0.25f32.cos());
    assert!((ecart - attendu).abs() < 5.0e-3, "{ecart} pour {attendu}");
}

/// Une matière qui se marque sous un appui, d'indice 0, et le sol neutre.
fn tole_molle() -> ax_physics::MaterialTable {
    ax_physics::MaterialTable::from_dm(&[ax_physics::PhysicsMaterial {
        name_hash: 0,
        friction: 0.8,
        restitution: 0.0,
        rolling_friction: 0.0,
        friction_combine: 0,
        restitution_combine: 0,
        wet: 0,
        density: 1000.0,
        hardness: 0.1,
        stiffness: 1.0e9,
        elasticity: 0.1,
        plasticity: 0.9,
        yield_strength: 1.0e8,
        fracture_strength: 2.0e8,
        deformation_resistance: 1.0,
        max_strain: 0.2,
        damping: 0.1,
        fracture_energy: 1.0e4,
        hardness_pressure: 3.0e5,
        indenter_radius_ref: 0.05,
        spread_factor: 1.0,
        thickness_spread: 1.0,
        damage_multiplier: 1.0,
        energy_absorption: 1.0,
        scratch_resistance: 0.5,
        burn_threshold: 1.0e5,
        soil_rate: 0.0,
        sound_group: 0,
        particle_group: 0,
        flags: 0,
    }])
}

const EPAVE: Handle = Handle {
    index: 9,
    generation: 1,
};

/// Une épave molle posée au sol sous l'engin, de dessus à 0.
fn epave(world: &mut PhysicsWorld) {
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -1.5, 0.0),
            Quat::IDENTITY,
            &[collider([8.0, 0.5, 8.0], 1000.0, 0.8)],
        )
        .expect("sol");
    let id = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                material: ContactMaterial::unresolved(0),
                ..collider([4.0, 0.5, 4.0], 500.0, 0.8)
            }],
        )
        .expect("épave");
    world.set_body_identity(id, EPAVE, 0);
}

/// Les impacts d'écrasement du temps donné : `(assembly, énergie, y)`, et le dernier tick qui en porte.
fn ecrasements(world: &mut PhysicsWorld, secondes: f32) -> (Vec<(Handle, f32, f64)>, usize) {
    let (mut tous, mut dernier) = (Vec::new(), 0);
    for tick in 0..(secondes / TICK).round() as usize {
        world.advance(TICK);
        for impact in world.take_impacts().0 {
            if impact.desc.source == ax_model::dm::impact::ImpactOrigin::Crush as u8 {
                tous.push((impact.desc.assembly, impact.desc.energy, impact.point.y));
                dernier = tick;
            }
        }
    }
    (tous, dernier)
}

#[test]
fn t1357_une_roue_ecrase_ce_qu_elle_porte_et_un_engin_a_l_arret_ne_le_ronge_pas() {
    let mut world = monde();
    epave(&mut world);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 0.0),
        Quat::IDENTITY,
    );
    world.set_body_identity(v, ASSEMBLY, 0);
    world.refresh_materials(&tole_molle());
    let (pose, dernier) = ecrasements(&mut world, 15.0);
    // Le toit prend l'appui des roues ; l'engin, à sa charge de repos, rien.
    assert!(pose
        .iter()
        .any(|(sur, _, y)| *sur == EPAVE && y.abs() < 0.1));
    assert!(pose.iter().all(|(sur, ..)| *sur == EPAVE));
    assert!(dernier < 600, "encore au tick {dernier}");
    // Réveillé et tenu, il n'enfonce plus rien : l'équilibre est atteint.
    world.apply_impulse(v, Vec3::new(0.0, -5.0, 0.0), Vec3::ZERO, true);
    let (encore, _) = ecrasements(&mut world, 5.0);
    let (avant, apres): (f32, f32) = (
        pose.iter().map(|i| i.1).sum(),
        encore.iter().map(|i| i.1).sum(),
    );
    assert!(apres < 0.02 * avant, "{apres} J après {avant} J");
}

/// Un engin au châssis aussi mou que l'épave, à la hauteur donnée au-dessus d'elle.
fn engin_mou(hauteur: f32) -> PhysicsWorld {
    let mut world = monde();
    epave(&mut world);
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                material: ContactMaterial::unresolved(0),
                ..collider(DEMI, MASSE / volume, 0.5)
            }],
        )
        .expect("châssis");
    let montures: Vec<WheelMount> = QUATRE
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, z),
        })
        .collect();
    world.attach_vehicle(
        ASSEMBLY,
        &[chassis],
        description(4),
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    world.set_body_identity(chassis, ASSEMBLY, 0);
    world.refresh_materials(&tole_molle());
    world
}

#[test]
fn t1357_une_reception_au_dela_de_la_charge_admise_marque_aussi_l_engin() {
    let mut world = monde();
    epave(&mut world);
    let v = vehicule(&mut world, Vec3::new(0.0, 4.0, 0.0), Quat::IDENTITY);
    world.set_body_identity(v, ASSEMBLY, 0);
    // Le châssis est neutre (acier) : il ne marque pas ; mou, il marque.
    world.refresh_materials(&tole_molle());
    let (dur, _) = ecrasements(&mut world, 2.0);
    assert!(dur.iter().all(|(sur, ..)| *sur == EPAVE));
    let mut world = engin_mou(4.0);
    let (mou, _) = ecrasements(&mut world, 2.0);
    assert!(mou.iter().any(|(sur, ..)| *sur == ASSEMBLY));
    // Le même, posé à son équilibre : ses roues le portent sans le marquer.
    let mut world = engin_mou(hauteur_equilibre());
    let (pose, _) = ecrasements(&mut world, 5.0);
    assert!(pose.iter().any(|(sur, ..)| *sur == EPAVE));
    assert!(pose.iter().all(|(sur, ..)| *sur == EPAVE));
}

// --- Ce qui suit la tôle : l'ancrage des roues, leur grippage, les propulseurs, la traînée (CAP-124, ADR-242). ---

/// T-1490 (T-961) — l'ancrage d'une roue que la tôle a déplacé déplace son rayon : la caisse se pose autrement, le véhicule le dit,
/// et un décalage identique ne refait rien (R-1053).
#[test]
fn t1490_l_ancrage_d_une_roue_suit_la_tole() {
    // Le même véhicule, à plat, sans décalage et l'ancrage de sa roue avant gauche monté de 15 cm ; l'inclinaison de la caisse
    // dit où chaque coin s'est posé.
    let inclinaison = |decalage: Option<Vec3>| {
        let mut world = monde();
        dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
        let v = vehicule(
            &mut world,
            Vec3::new(0.0, hauteur_equilibre(), 0.0),
            Quat::IDENTITY,
        );
        if let Some(shift) = decalage {
            let enfoncee = FollowShift {
                wheels: vec![shift],
                ..FollowShift::default()
            };
            assert_eq!(world.set_vehicle_follow(ASSEMBLY, &enfoncee), Some(true));
            assert_eq!(
                world.set_vehicle_follow(ASSEMBLY, &enfoncee),
                Some(false),
                "le même décalage ne change rien"
            );
            assert_eq!(world.vehicle_follow(ASSEMBLY), Some(&enfoncee));
        } else {
            assert_eq!(
                world.vehicle_follow(ASSEMBLY),
                Some(&FollowShift::default()),
                "rien n'a bougé"
            );
        }
        avancer(&mut world, 2.0);
        let haut = world.pose(v).expect("pose").rotation * Vec3::Y;
        (haut.x + haut.z, world.pose(v).expect("pose").translation.y)
    };
    // La roue avant gauche est en (−0,8 ; −1,4) : son ancrage monté, elle porte moins, et ce coin s'enfonce — la normale de la
    // caisse penche vers lui, vers −x et −z ; son ancrage descendu, elle porte plus, et le coin se lève.
    let (droite, hauteur) = inclinaison(None);
    let (monte, _) = inclinaison(Some(Vec3::new(0.0, 0.15, 0.0)));
    let (descendu, _) = inclinaison(Some(Vec3::new(0.0, -0.15, 0.0)));
    assert!(
        droite.abs() < 0.005,
        "sans décalage, la caisse est à plat : {droite}"
    );
    assert!(
        monte < droite - 0.01,
        "l'ancrage monté de 15 cm enfonce le coin de la roue : {droite} -> {monte}"
    );
    assert!(
        descendu > droite + 0.01,
        "l'ancrage descendu de 15 cm le lève : {droite} -> {descendu}"
    );
    assert!((hauteur - hauteur_equilibre()).abs() < 0.03, "{hauteur}");
    // Une assembly qui n'est pas un véhicule ne suit rien.
    let mut world = monde();
    let inconnue = Handle {
        index: 9,
        generation: 9,
    };
    assert_eq!(
        world.set_vehicle_follow(inconnue, &FollowShift::default()),
        None
    );
    assert_eq!(world.vehicle_follow(inconnue), None);
}

/// T-1490 (T-961) — une roue grippée ne tourne plus : le véhicule roule, la roue grippée se tait, le rapport le dit et les
/// autres roues roulent (R-1053).
#[test]
fn t1490_une_roue_grippee_ne_tourne_plus() {
    let mut world = monde();
    dalle(&mut world, 0.0, 0.0, 0.0, [40.0, 200.0], 0.8);
    let v = vehicule(
        &mut world,
        Vec3::new(0.0, hauteur_equilibre(), 100.0),
        Quat::IDENTITY,
    );
    avancer(&mut world, 1.0);
    world.apply_impulse(v, Vec3::NEG_Z * MASSE * 8.0, Vec3::ZERO, false);
    let grippee = FollowShift {
        jammed: vec![true, false, false, false],
        ..FollowShift::default()
    };
    assert_eq!(world.set_vehicle_follow(ASSEMBLY, &grippee), Some(true));
    avancer(&mut world, 1.5);
    let roues = world.vehicle_wheels(ASSEMBLY).expect("véhicule");
    let vitesse = world.velocity(v).expect("vitesse").z.abs();
    assert!(vitesse > 2.0, "il roule encore : {vitesse}");
    assert!(
        roues[0].spin_speed.abs() * RAYON < 0.25 * vitesse,
        "la roue grippée se traîne : {} contre {vitesse}",
        roues[0].spin_speed * RAYON
    );
    assert!(
        roues[1].spin_speed.abs() * RAYON > 0.7 * vitesse,
        "les autres roulent : {roues:?}"
    );
    let rapports = world.wheel_reports();
    let signalees: Vec<bool> = rapports
        .iter()
        .map(|r| r.flags & wheel_report_flags::JAMMED != 0)
        .collect();
    assert_eq!(
        signalees,
        vec![true, false, false, false],
        "le rapport dit quelle roue est grippée"
    );

    // Dégrippée, elle reprend la vitesse du sol.
    assert_eq!(
        world.set_vehicle_follow(ASSEMBLY, &FollowShift::default()),
        Some(true)
    );
    avancer(&mut world, 2.0);
    let vitesse = world.velocity(v).expect("vitesse").z.abs();
    let roue = world.vehicle_wheels(ASSEMBLY).expect("véhicule")[0];
    assert!(
        (roue.spin_speed.abs() * RAYON - vitesse).abs() < 0.3 * vitesse.max(1.0),
        "{roue:?} / {vitesse}"
    );
}

/// T-1491 — le point de poussée d'un propulseur que la tôle a déplacé fait tourner le véhicule : la même poussée, hors de son
/// axe (R-941).
#[test]
fn t1491_le_propulseur_pousse_d_ou_la_tole_l_a_mis() {
    let cap = |decalage: f32| {
        let mut world = monde();
        let v = poser_sans_roue(&mut world, sans_roue(vec![tuyere(NO_STORE)]), 0.02);
        if decalage != 0.0 {
            let shift = FollowShift {
                thrusters: vec![Vec3::new(decalage, 0.0, 0.0)],
                ..FollowShift::default()
            };
            assert_eq!(world.set_vehicle_follow(ASSEMBLY, &shift), Some(true));
        }
        conduire(&mut world, entree(1.0, 0.0, 0.0));
        avancer(&mut world, 2.0);
        let rotation = world.pose(v).expect("pose").rotation;
        (rotation * Vec3::NEG_Z).x
    };
    assert!(
        cap(0.0).abs() < 0.01,
        "sur son axe, tout droit : {}",
        cap(0.0)
    );
    // La poussée vers l'avant (−Z), appliquée à droite de l'axe (+X), fait tourner le nez vers la gauche (−X) ; à gauche, l'inverse.
    assert!(
        cap(0.6) < -0.1,
        "à droite de son axe, il vire à gauche : {}",
        cap(0.6)
    );
    assert!(
        cap(-0.6) > 0.1,
        "à gauche de son axe, il vire à droite : {}",
        cap(-0.6)
    );
}

/// T-963 — la traînée du véhicule monte avec le facteur que la déformation lui donne : à vitesse égale, il ralentit plus ;
/// un facteur sous 1 ou non fini se borne à 1 (R-1100).
#[test]
fn t1491_la_trainee_suit_le_facteur_de_la_tole() {
    let vitesse_apres = |facteur: f32| {
        let mut desc = description(4);
        desc.aero.drag_coefficient = 1.0;
        desc.aero.frontal_area = 4.0;
        let mut world = monde();
        dalle(&mut world, 0.0, 0.0, 0.0, [40.0, 400.0], 0.8);
        let v = poser(
            &mut world,
            Vec3::new(0.0, hauteur_equilibre(), 300.0),
            Quat::IDENTITY,
            desc,
            &QUATRE,
        );
        avancer(&mut world, 1.0);
        let shift = FollowShift {
            drag_scale: facteur,
            ..FollowShift::default()
        };
        world.set_vehicle_follow(ASSEMBLY, &shift);
        world.apply_impulse(v, Vec3::NEG_Z * MASSE * 25.0, Vec3::ZERO, false);
        avancer(&mut world, 2.0);
        world.velocity(v).expect("vitesse").z.abs()
    };
    let nominale = vitesse_apres(1.0);
    let triple = vitesse_apres(3.0);
    assert!(nominale > 15.0, "{nominale}");
    assert!(
        triple < nominale - 2.0,
        "la traînée triple freine : {triple} contre {nominale}"
    );
    assert_eq!(
        vitesse_apres(0.2).to_bits(),
        nominale.to_bits(),
        "sous 1, le facteur vaut 1"
    );
    assert_eq!(
        vitesse_apres(f32::NAN).to_bits(),
        nominale.to_bits(),
        "non fini, il vaut 1"
    );
    assert_eq!(
        vitesse_apres(f32::INFINITY).to_bits(),
        nominale.to_bits(),
        "infini, il vaut 1"
    );
}

/// T-1490 — un véhicule endormi qu'une tuile réveille à portée de sa roue : l'ancrage que la tôle a éloigné de son centre étend
/// d'autant la portée où il se réveille (R-1053).
#[test]
fn t1490_la_portee_de_reveil_suit_la_roue_decalee() {
    let endormi = |decalage: f32| {
        let mut world = monde();
        dalle(&mut world, 0.0, 0.0, 0.0, [20.0, 20.0], 0.8);
        let v = vehicule(
            &mut world,
            Vec3::new(0.0, hauteur_equilibre(), 0.0),
            Quat::IDENTITY,
        );
        avancer(&mut world, 6.0);
        assert_eq!(world.is_sleeping(v), Some(true));
        let shift = FollowShift {
            wheels: vec![Vec3::new(0.0, 0.0, decalage)],
            ..FollowShift::default()
        };
        world.set_vehicle_follow(ASSEMBLY, &shift);
        assert_eq!(
            world.is_sleeping(v),
            Some(true),
            "le décalage ne réveille rien"
        );
        // Une tuile à 30 m : hors de portée d'un véhicule de cette taille.
        world.wake_vehicles_near(Vec3::new(30.0, -1.0, -8.0), Vec3::new(46.0, 15.0, 8.0));
        world.is_sleeping(v)
    };
    assert_eq!(endormi(0.0), Some(true), "loin, il dort");
    assert_eq!(
        endormi(40.0),
        Some(false),
        "sa roue décalée de 40 m l'atteint"
    );
}
