//! Tests des chenilles au natif (ADR-217, tranche 2) : repos, pente, ligne droite, pivot, virages, glace, marche.

use ax_math::{DVec3, FloatingOrigin, Quat, Vec3};
use ax_model::dm::debug::{debug_frame, overlay};
use ax_model::dm::tracks::track_report_flags;
use ax_model::dm::vehicle::{
    transmission_kind, vehicle_flags, AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc,
    EnergyDesc, EngineDesc, SteeringDesc, SuspensionDesc, TireCurve, TransmissionDesc, VehicleDesc,
    VehicleInput, WheelDesc,
};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, BodyLoad, CollisionGroups, ContactMaterial, Handle,
    MovingSurfaceSpec, PhysicsConfig, PhysicsWorld, RoadWheel, Roller, Shape, TrackError,
    TrackSpec, TrackSteering, TrackSteeringMode,
};

const TICK: f32 = 1.0 / 60.0;
const ENGIN: Handle = Handle {
    index: 1,
    generation: 1,
};
/// La masse du châssis, en kg.
const MASSE: f32 = 4000.0;
/// Les demi-dimensions du châssis : son dessous est à 0,45 bloc du sol au repos.
const DEMI: [f32; 3] = [1.2, 0.35, 2.2];
/// Le centre des galets sous le centre du châssis, et leur rayon : le châssis repose à 0,8 bloc du sol.
const GALET_Y: f32 = -0.55;
const GALET_R: f32 = 0.25;
const HAUTEUR: f32 = 0.8;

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

/// Une dalle fixe de dessus à `y`, centrée en `(x, z)`, tournée de `rotation`.
fn dalle(world: &mut PhysicsWorld, centre: Vec3, demi: [f32; 2], rotation: Quat, friction: f32) {
    world
        .add_assembly(
            BodyKind::Static,
            centre - rotation * Vec3::new(0.0, 0.5, 0.0),
            rotation,
            &[collider([demi[0], 0.5, demi[1]], 1000.0, friction)],
        )
        .expect("dalle");
}

fn courbe() -> TireCurve {
    TireCurve {
        peak_slip: 0.12,
        peak_value: 1.0,
        tail_slip: 0.5,
        tail_value: 0.75,
    }
}

fn suspension() -> SuspensionDesc {
    SuspensionDesc {
        rest_length: 0.3,
        max_travel: 0.25,
        stiffness: 30.0,
        damping_compression: 2.3,
        damping_rebound: 2.8,
        max_force: 200_000.0,
        anti_roll: 0.0,
    }
}

fn pneu() -> WheelDesc {
    WheelDesc {
        node: 0,
        flags: 0,
        axle: 0xFFFF,
        radius: GALET_R,
        width: 0.5,
        mass: 0.0,
        suspension: suspension(),
        mu_long: 1.0,
        // Une bande d'acier glisse de côté plus qu'un pneu ne dérape : c'est ce qui la laisse pivoter.
        mu_lat: 0.6,
        long: courbe(),
        lat: courbe(),
        wear_rate: 0.0,
        wear_grip_loss: 0.4,
        wet_grip: 1.0,
    }
}

/// Un engin sans roue : un moteur à couple plein dès l'arrêt, une boîte directe, des freins sur les barbotins.
fn engin() -> VehicleDesc {
    VehicleDesc {
        flags: vehicle_flags::POWERTRAIN,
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
            max_rpm: 9000.0,
            inertia: 0.3,
            braking_torque: 25.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: transmission_kind::DIRECT,
            final_drive: 10.0,
            shift_time: 0.0,
            auto_shift_up_rpm: 6200.0,
            auto_shift_down_rpm: 2200.0,
            efficiency: 0.95,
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
            max_torque_front: 6000.0,
            max_torque_rear: 6000.0,
            handbrake_torque: 6000.0,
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
        torque_curve: vec![[0.0, 600.0], [3000.0, 600.0], [9000.0, 200.0]],
        gears: Vec::new(),
        surfaces: Vec::new(),
    }
}

/// Une chenille à cinq galets, du côté `x`, le barbotin à l'arrière, le tendeur devant, plus haut que les galets et
/// devant le châssis.
fn chenille(x: f32, rampes: bool) -> TrackSpec {
    TrackSpec {
        body: 0,
        sprocket: Roller {
            center: Vec3::new(x, -0.35, 2.4),
            radius: 0.3,
        },
        idler: Roller {
            center: Vec3::new(x, -0.35, -2.4),
            radius: 0.3,
        },
        road_wheels: [-1.6, -0.8, 0.0, 0.8, 1.6]
            .iter()
            .map(|&z| RoadWheel {
                center: Vec3::new(x, GALET_Y, z),
                radius: GALET_R,
                suspension: suspension(),
            })
            .collect(),
        samples_per_gap: 1,
        ramps: rampes,
        inertia: 20.0,
        tire: pneu(),
        driven: true,
    }
}

fn direction(mode: TrackSteeringMode) -> TrackSteering {
    TrackSteering {
        mode,
        max_torque: 6000.0,
        pivot: true,
        pivot_speed: 1.0,
    }
}

/// Un engin à deux chenilles posé à `position`, tourné de `rotation`.
fn poser(
    world: &mut PhysicsWorld,
    position: Vec3,
    rotation: Quat,
    desc: VehicleDesc,
    mode: TrackSteeringMode,
    rampes: bool,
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
    world.attach_vehicle(ENGIN, &[chassis], desc, &[], &[], &[], CollisionGroups::ALL);
    world
        .attach_tracks(
            ENGIN,
            vec![chenille(-1.0, rampes), chenille(1.0, rampes)],
            direction(mode),
        )
        .expect("chenilles");
    chassis
}

fn avancer(world: &mut PhysicsWorld, secondes: f32) {
    for _ in 0..(secondes / TICK).round() as u32 {
        world.advance(TICK);
    }
}

fn conduire(world: &mut PhysicsWorld, throttle: f32, steer: f32) {
    let entree = VehicleInput {
        throttle,
        steer,
        ..VehicleInput::NONE
    };
    assert_eq!(world.set_vehicle_input(ENGIN, &entree, true), Some(false));
}

/// Le cap, en radians : l'angle de l'avant (-Z) autour de +Y, positif à gauche.
fn cap(world: &PhysicsWorld, v: BodyId) -> f32 {
    let avant = world.pose(v).expect("pose").rotation * Vec3::NEG_Z;
    (-avant.x).atan2(-avant.z)
}

/// Un engin sur un sol plat d'adhérence `friction`, posé à l'équilibre, le conducteur assis.
fn sur_le_plat(
    desc: VehicleDesc,
    mode: TrackSteeringMode,
    friction: f32,
) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    dalle(
        &mut world,
        Vec3::ZERO,
        [200.0, 200.0],
        Quat::IDENTITY,
        friction,
    );
    let v = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR, 0.0),
        Quat::IDENTITY,
        desc,
        mode,
        true,
    );
    conduire(&mut world, 0.0, 0.0);
    avancer(&mut world, 1.0);
    (world, v)
}

#[test]
fn adr217_d2_au_repos_il_tient_sa_hauteur_sans_deriver() {
    // R-1060 : chaque échantillon de sol à la compression g / k, comme une roue ; le châssis à sa hauteur posée.
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [20.0, 20.0], Quat::IDENTITY, 0.8);
    let v = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR + 0.2, 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    avancer(&mut world, 3.0);
    let a = world.pose(v).expect("pose").translation;
    assert!(
        (a.y - HAUTEUR).abs() < 0.03,
        "hauteur {} au lieu de {HAUTEUR}",
        a.y
    );
    assert!(a.x.abs() < 1e-3 && a.z.abs() < 1e-3, "dérive {a:?}");
    let etats = world.vehicle_tracks(ENGIN).expect("chenilles");
    assert_eq!(etats.len(), 2);
    let sol = &etats[0].loads[..etats[0].ground_samples];
    assert_eq!(
        sol.len(),
        9,
        "cinq galets et un échantillon entre chaque paire"
    );
    let total: f32 = etats.iter().flat_map(|e| e.loads.iter()).sum();
    assert!(
        (total - MASSE * 9.81).abs() < 0.05 * MASSE * 9.81,
        "les échantillons portent le poids : {total} N"
    );
    assert!(
        etats[0].loads[etats[0].ground_samples..]
            .iter()
            .all(|l| *l == 0.0),
        "au plat, les rampes ne touchent pas"
    );
    avancer(&mut world, 5.0);
    let b = world.pose(v).expect("pose").translation;
    assert!((a - b).length() < 0.005, "rampement {a:?} -> {b:?}");
}

#[test]
fn adr217_d3_en_pente_frein_serre_il_ne_rampe_pas() {
    // Sans conducteur, le frein de stationnement serre les barbotins : sur 15°, l'engin tient.
    let mut world = monde();
    let pente = Quat::from_rotation_x(15f32.to_radians());
    dalle(&mut world, Vec3::ZERO, [20.0, 20.0], pente, 0.9);
    let v = poser(
        &mut world,
        pente * Vec3::new(0.0, HAUTEUR, 0.0),
        pente,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    avancer(&mut world, 3.0);
    let a = world.pose(v).expect("pose").translation;
    avancer(&mut world, 5.0);
    let b = world.pose(v).expect("pose").translation;
    assert!(
        (a - b).length() < 0.01,
        "rampement en pente : {a:?} -> {b:?}"
    );
}

#[test]
fn adr217_d3_en_ligne_droite_il_avance_droit() {
    let (mut world, v) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.9);
    let depart = world.pose(v).expect("pose").translation;
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 4.0);
    let p = world.pose(v).expect("pose").translation - depart;
    let distance = -p.z;
    assert!(distance > 10.0, "il avance : {distance} blocs");
    assert!(p.x.abs() < 0.02 * distance, "écart {} sur {distance}", p.x);
    assert!(cap(&world, v).abs() < 0.02, "cap {}", cap(&world, v));
    let bandes = world.vehicle_tracks(ENGIN).expect("chenilles");
    let vitesse = -world.velocity(v).expect("vitesse").z;
    assert!(
        (bandes[0].speed - vitesse).abs() < 0.1 * vitesse,
        "la bande roule à la vitesse de l'engin : {} contre {vitesse}",
        bandes[0].speed
    );
}

#[test]
fn adr217_d4_a_l_arret_steer_seul_le_fait_pivoter_sur_place() {
    // Q3 : à l'arrêt, sans gaz, `steer` seul fait tourner les bandes en sens opposés ; `steer` positif tourne à droite.
    let (mut world, v) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.9);
    let depart = world.pose(v).expect("pose").translation;
    conduire(&mut world, 0.0, 1.0);
    avancer(&mut world, 3.0);
    let tourne = cap(&world, v);
    let p = world.pose(v).expect("pose").translation - depart;
    assert!(tourne < -0.5, "il pivote à droite : cap {tourne}");
    assert!(
        (p.x * p.x + p.z * p.z).sqrt() < 0.3,
        "sur place : le centre a bougé de {p:?}"
    );
    let bandes = world.vehicle_tracks(ENGIN).expect("chenilles");
    assert!(
        bandes[0].speed > 0.0 && bandes[1].speed < 0.0,
        "gauche en avant, droite en arrière : {} et {}",
        bandes[0].speed,
        bandes[1].speed
    );
}

#[test]
fn adr217_d4_temoin_sans_moteur_rien_ne_pivote() {
    let mut desc = engin();
    desc.flags |= vehicle_flags::NO_ENGINE;
    let (mut world, v) = sur_le_plat(desc, TrackSteeringMode::Differential, 0.9);
    conduire(&mut world, 0.0, 1.0);
    avancer(&mut world, 3.0);
    assert!(cap(&world, v).abs() < 0.01, "cap {}", cap(&world, v));
}

/// Le cap après `secondes` à 0,6 de gaz, `steer` donné.
fn virage(mode: TrackSteeringMode, steer: f32, secondes: f32) -> f32 {
    let (mut world, v) = sur_le_plat(engin(), mode, 0.9);
    conduire(&mut world, 0.6, steer);
    avancer(&mut world, secondes);
    cap(&world, v)
}

#[test]
fn adr217_d4_il_tourne_des_deux_cotes() {
    let droite = virage(TrackSteeringMode::Differential, 0.5, 1.5);
    let gauche = virage(TrackSteeringMode::Differential, -0.5, 1.5);
    assert!(
        droite < -0.3 && gauche > 0.3,
        "droite {droite}, gauche {gauche}"
    );
    assert!(
        (droite + gauche).abs() < 0.15 * gauche,
        "symétrique : {droite} et {gauche}"
    );
}

#[test]
fn adr217_d4_embrayage_frein_tourne_autour_de_la_chenille_arretee_sans_pivoter() {
    let (mut world, v) = sur_le_plat(engin(), TrackSteeringMode::ClutchBrake, 0.9);
    conduire(&mut world, 0.0, 1.0);
    avancer(&mut world, 2.0);
    assert!(
        cap(&world, v).abs() < 0.01,
        "pas de pivot : cap {}",
        cap(&world, v)
    );
    // Vu le 2026-12-17 : un demi-tour en 3 s ; le cap se lit avant d'avoir tourné de π.
    let tourne = virage(TrackSteeringMode::ClutchBrake, 1.0, 1.5);
    assert!(
        tourne < -0.3,
        "il tourne à droite, gaz donnés : cap {tourne}"
    );
}

#[test]
fn adr217_d2_sur_la_glace_la_bande_patine() {
    // R-1070 : l'adhérence du matériau borne la traction ; la bande tourne plus vite que l'engin n'avance.
    let (mut world, v) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.05);
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 2.0);
    let vitesse = -world.velocity(v).expect("vitesse").z;
    assert!(
        vitesse < 0.05 * 9.81 * 2.0 * 1.3,
        "la glace borne l'accélération : {vitesse} m/s en 2 s"
    );
    let bande = world.vehicle_tracks(ENGIN).expect("chenilles")[0].speed;
    assert!(
        bande > 2.0 * vitesse,
        "la bande patine : {bande} contre {vitesse}"
    );
}

/// Un engin lancé vers une marche de `hauteur` dont le bord est à 3 blocs devant son tendeur ; rend sa position après
/// dix secondes plein gaz.
fn franchir(hauteur: f32, rampes: bool) -> Vec3 {
    let mut world = monde();
    dalle(
        &mut world,
        Vec3::new(0.0, 0.0, 20.0),
        [20.0, 25.0],
        Quat::IDENTITY,
        0.9,
    );
    dalle(
        &mut world,
        Vec3::new(0.0, hauteur, -205.0),
        [20.0, 200.0],
        Quat::IDENTITY,
        0.9,
    );
    let v = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR, 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        rampes,
    );
    conduire(&mut world, 0.0, 0.0);
    avancer(&mut world, 1.0);
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 10.0);
    world.pose(v).expect("pose").translation
}

#[test]
fn adr217_d2_les_rampes_montent_une_marche_que_le_temoin_ne_monte_pas() {
    // Le dessous du châssis est à 0,45 bloc : une marche de 0,7 l'arrête de front. Le tendeur, devant et plus haut,
    // la touche d'abord par ses échantillons de rampe, qui portent et tirent le long du tracé.
    let avec = franchir(0.7, true);
    let sans = franchir(0.7, false);
    assert!(
        avec.z < -12.0 && avec.y > 0.7 + HAUTEUR - 0.1,
        "les rampes la franchissent : {avec:?}"
    );
    assert!(sans.z > -6.0, "le témoin sans rampe bute : {sans:?}");
}

/// Le même engin, avec la bande d'un contenu : une boîte par chenille, aussi longue que son tracé, surface mobile
/// `ground_free` (ADR-217 D5). Devant lui, à 5 blocs, un obstacle de `hauteur` ; rend sa position après dix secondes
/// plein gaz.
fn franchir_avec_ses_bandes(hauteur: f32) -> Vec3 {
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [20.0, 200.0], Quat::IDENTITY, 0.9);
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, hauteur * 0.5, -105.0),
            Quat::IDENTITY,
            &[collider([20.0, hauteur * 0.5, 100.0], 1000.0, 0.9)],
        )
        .expect("obstacle");
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let bande = |x: f32| BodyCollider {
        translation: Vec3::new(x, -0.3, 0.0),
        ..collider([0.2, 0.4, 2.7], 1.0, 0.5)
    };
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, HAUTEUR, 0.0),
            Quat::IDENTITY,
            &[collider(DEMI, MASSE / volume, 0.5), bande(-1.0), bande(1.0)],
        )
        .expect("châssis");
    world.attach_vehicle(
        ENGIN,
        &[chassis],
        engin(),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    world
        .attach_tracks(
            ENGIN,
            vec![chenille(-1.0, true), chenille(1.0, true)],
            direction(TrackSteeringMode::Differential),
        )
        .expect("chenilles");
    let surface = |rang: usize| MovingSurfaceSpec {
        body: 0,
        colliders: vec![rang],
        rotation: Quat::IDENTITY,
        velocity: Vec3::new(0.0, 0.0, -40.0),
        max_angle: 0.5,
        ground_free: true,
    };
    world
        .attach_moving_surfaces(ENGIN, &[chassis], &[surface(1), surface(2)])
        .expect("bandes");
    conduire(&mut world, 0.0, 0.0);
    avancer(&mut world, 1.0);
    conduire(&mut world, 1.0, 0.0);
    let mut nez = 0.0f32;
    for _ in 0..600 {
        world.advance(TICK);
        nez = nez.min(world.pose(chassis).expect("pose").translation.z);
    }
    let p = world.pose(chassis).expect("pose").translation;
    Vec3::new(p.x, p.y, nez)
}

#[test]
fn t1207_la_face_avant_d_une_bande_ne_bute_pas_a_la_marche_que_sa_rampe_monte() {
    for hauteur in [0.25, 0.5, 0.7, 1.0] {
        let p = franchir_avec_ses_bandes(hauteur);
        println!("T-1207 : marche de {hauteur}, bandes au contenu : {p:?}");
        assert!(
            p.z < -12.0 && p.y > hauteur + 0.5,
            "une marche de {hauteur} arrête l'engin dont les bandes ont un collider : {p:?}"
        );
    }
}

#[test]
fn t1207_un_mur_arrete_toujours_l_engin_a_ses_bandes() {
    // Le mur est à 5 blocs ; le châssis s'étend à 2,2 devant son centre, la bande à 2,7.
    let p = franchir_avec_ses_bandes(6.0);
    println!("T-1207 : mur, bandes au contenu : {p:?}");
    assert!(p.z > -2.85, "l'engin entre dans le mur : {p:?}");
}

#[test]
fn adr217_refus_nommes() {
    let mut world = monde();
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 2.0, 0.0),
            Quat::IDENTITY,
            &[collider(DEMI, 100.0, 0.5)],
        )
        .expect("châssis");
    let pas_un_vehicule = world.attach_tracks(
        ENGIN,
        vec![chenille(-1.0, true)],
        direction(TrackSteeringMode::Differential),
    );
    assert_eq!(pas_un_vehicule, Err(TrackError::NotAVehicle));
    world.attach_vehicle(
        ENGIN,
        &[chassis],
        engin(),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    let mut un_galet = chenille(-1.0, true);
    un_galet.road_wheels.truncate(1);
    let mut corps = chenille(-1.0, true);
    corps.body = 3;
    let mut rayon = chenille(-1.0, true);
    rayon.sprocket.radius = 0.0;
    let mut gaps = chenille(-1.0, true);
    gaps.samples_per_gap = 5;
    for (spec, attendu) in [
        (un_galet, TrackError::RoadWheels),
        (corps, TrackError::Body),
        (rayon, TrackError::Value),
        (gaps, TrackError::Samples),
    ] {
        assert_eq!(
            world.attach_tracks(
                ENGIN,
                vec![spec],
                direction(TrackSteeringMode::Differential)
            ),
            Err(attendu)
        );
    }
    assert_eq!(
        world.attach_tracks(
            ENGIN,
            vec![chenille(-1.0, true); 9],
            direction(TrackSteeringMode::Differential)
        ),
        Err(TrackError::TooManyTracks)
    );
    assert!(
        world.vehicle_tracks(ENGIN).is_none(),
        "un refus ne pose rien"
    );
}

#[test]
fn adr217_d3_la_vitesse_des_bandes_passe_le_bloc_d_etat() {
    // Bloc d'état 11 : la vitesse du barbotin de chaque chenille ; restaurée, la bande repart de là.
    let (mut world, _) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.9);
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 1.0);
    let instantane = world.vehicle_snapshot(ENGIN).expect("véhicule");
    assert_eq!(instantane.tracks.len(), 2);
    assert!(
        instantane.tracks[0] > 1.0,
        "la bande tourne : {:?}",
        instantane.tracks
    );
    let etat = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(instantane.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let bloc = etat.encode();
    assert_eq!(
        u16::from_le_bytes([bloc[0], bloc[1]]),
        ax_physics::state::STATE_VERSION,
        "la version du bloc"
    );
    assert_eq!(ax_physics::state::AssemblyState::decode(&bloc), Ok(etat));
    let mut arrete = instantane.clone();
    arrete.tracks = vec![0.0, 0.0];
    assert!(world.restore_vehicle(ENGIN, &arrete));
    assert_eq!(
        world.vehicle_tracks(ENGIN).expect("chenilles")[0].speed,
        0.0
    );
    let mut faux = instantane;
    faux.tracks.pop();
    assert!(
        !world.restore_vehicle(ENGIN, &faux),
        "une bande de moins ne se pose pas"
    );
}

#[test]
fn adr217_d6_le_rapport_dit_la_bande_le_chemin_la_charge_et_la_compression() {
    // Au repos : chaque chenille pose sur le sol, ses galets à leur compression de pose, soit 0 relativement au modèle.
    let (mut world, v) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.9);
    assert!(
        world.track_reports().is_empty(),
        "un véhicule qui dort ne rapporte rien : Java garde le dernier rapport"
    );
    // Un souffle de gaz le réveille sans le faire avancer d'un galet.
    conduire(&mut world, 0.02, 0.0);
    avancer(&mut world, 0.2);
    let repos = world.track_reports();
    assert_eq!(repos.len(), 2, "une ligne par chenille");
    for (rang, rapport) in repos.iter().enumerate() {
        assert_eq!(rapport.handle, ENGIN);
        assert_eq!(usize::from(rapport.track), rang);
        assert_eq!(
            rapport.flags & track_report_flags::ON_GROUND,
            1,
            "elle porte"
        );
        assert!(
            rapport.grounded > 0.99,
            "tous ses échantillons : {}",
            rapport.grounded
        );
        assert!(
            rapport.load > 0.5 * MASSE * 9.81 / 2.0,
            "elle porte sa part : {}",
            rapport.load
        );
        for galet in 0..5 {
            assert!(
                rapport.compression[galet].abs() < 0.15,
                "le galet {galet} est à sa pose : {}",
                rapport.compression[galet]
            );
        }
        assert_eq!(rapport.compression[5], 0.0, "au-delà des galets : 0");
    }
    // En marche : la bande tourne plus vite que le sol ne défile (elle patine un peu), et son chemin est celui du châssis
    // au moins : la somme de sa vitesse, en double.
    let depart = world.pose(v).expect("pose").translation;
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 3.0);
    let fait = (world.pose(v).expect("pose").translation - depart).length();
    let marche = world.track_reports();
    for rapport in &marche {
        assert!(rapport.speed > 1.0, "la bande tourne : {}", rapport.speed);
        assert!(
            f64::from(fait) * 0.9 < rapport.travel && rapport.travel < f64::from(fait) * 1.8,
            "chemin de la bande {} pour {} m parcourus",
            rapport.travel,
            fait
        );
    }
    // Le chemin de la bande est la somme de sa vitesse : un pas de plus l'augmente de vitesse × pas, à 1 % près.
    let avant = marche[0];
    avancer(&mut world, 0.5);
    let apres = world.track_reports()[0];
    let attendu = f64::from(0.5 * 0.5 * (avant.speed + apres.speed));
    assert!(
        ((apres.travel - avant.travel) - attendu).abs() < 0.05 * attendu.abs().max(1.0),
        "écart de chemin {} pour {attendu}",
        apres.travel - avant.travel
    );
}

#[test]
fn adr217_d3_le_couple_d_un_controleur_fait_tourner_la_chenille_sans_accelerateur() {
    // CAP-61 : trackTorque, le couple d'un contrôleur sur le barbotin d'une chenille, sans moteur ni accélérateur.
    let (mut world, _) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.9);
    conduire(&mut world, 0.0, 0.0);
    avancer(&mut world, 0.5);
    let nul = world.track_reports();
    assert!(
        nul.iter().all(|r| r.speed.abs() < 0.05),
        "elle ne bouge pas : {:?}",
        nul
    );
    assert_eq!(
        world.set_track_torques(ENGIN, &[3000.0]),
        None,
        "une chenille de moins : refusé"
    );
    assert_eq!(
        world.set_track_torques(
            Handle {
                index: 9,
                generation: 9
            },
            &[0.0, 0.0]
        ),
        None,
        "pas un véhicule chenillé"
    );
    assert_eq!(world.set_track_torques(ENGIN, &[4000.0, 0.0]), Some(()));
    avancer(&mut world, 2.0);
    let poussee = world.track_reports();
    assert!(
        poussee[0].speed > 0.5,
        "la bande poussée tourne : {}",
        poussee[0].speed
    );
    assert!(
        poussee[0].speed > poussee[1].speed + 0.3,
        "l'autre chenille ne reçoit rien : {} contre {}",
        poussee[0].speed,
        poussee[1].speed
    );
    // Le couple vaut jusqu'au suivant ; une liste vide le retire.
    assert_eq!(world.set_track_torques(ENGIN, &[]), Some(()));
    let encore = world.track_reports()[0].speed;
    avancer(&mut world, 3.0);
    assert!(
        world.track_reports()[0].speed < encore,
        "sans couple, la bande ralentit"
    );
}

/// Le coût mesuré des chenilles (ADR-217, « Preuve attendue », tranche 5) : le temps d'un pas de 1/60 s d'un monde de
/// `n` engins qui roulent à plein gaz sur une dalle — chaque chenille à 0, 1 puis 4 échantillons par intervalle de galet
/// (le maximum). Un engin posé s'endort et ne coûte plus rien : il faut les faire rouler pour mesurer. Le test ne juge
/// aucun seuil et écrit ses chiffres, à lire sur une machine au calme ; un autre processus qui calcule en même temps les
/// fausse, et la ligne le dit en indiquant le nombre de processeurs.
#[test]
fn adr217_cout_des_chenilles_mesure() {
    let mesurer = |n: usize, echantillons: u8| -> f64 {
        let mut world = monde();
        dalle(&mut world, Vec3::ZERO, [400.0, 400.0], Quat::IDENTITY, 1.0);
        let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
        let mut engins = Vec::new();
        for rang in 0..n {
            // Des colonnes de 6 blocs, des rangées de 8 : tous roulent vers -Z sans se rejoindre.
            let position = Vec3::new(
                (rang % 8) as f32 * 6.0 - 20.0,
                HAUTEUR,
                (rang / 8) as f32 * 8.0 + 40.0,
            );
            let chassis = world
                .add_assembly(
                    BodyKind::Dynamic,
                    position,
                    Quat::IDENTITY,
                    &[collider(DEMI, MASSE / volume, 0.5)],
                )
                .expect("châssis");
            let handle = Handle {
                index: 10 + rang as u32,
                generation: 1,
            };
            world.attach_vehicle(
                handle,
                &[chassis],
                engin(),
                &[],
                &[],
                &[],
                CollisionGroups::ALL,
            );
            let mut chenilles = vec![chenille(-1.0, true), chenille(1.0, true)];
            for chenille in &mut chenilles {
                chenille.samples_per_gap = echantillons;
            }
            world
                .attach_tracks(
                    handle,
                    chenilles,
                    direction(TrackSteeringMode::Differential),
                )
                .expect("chenilles");
            engins.push(handle);
        }
        let entree = VehicleInput {
            throttle: 1.0,
            ..VehicleInput::NONE
        };
        let pas = |world: &mut PhysicsWorld| {
            for handle in &engins {
                world.set_vehicle_input(*handle, &entree, true);
            }
            world.advance(TICK);
        };
        // Le démarrage, puis la mesure : 300 pas, soit cinq secondes de marche.
        for _ in 0..120 {
            pas(&mut world);
        }
        let debut = std::time::Instant::now();
        for _ in 0..300 {
            pas(&mut world);
        }
        debut.elapsed().as_secs_f64() * 1000.0 / 300.0
    };
    // Une passe à vide d'abord, pour chauffer caches et allocateur.
    let _ = mesurer(1, 1);
    let processeurs = std::thread::available_parallelism().map_or(0, usize::from);
    for n in [1_usize, 4, 16] {
        let zero = mesurer(n, 0);
        let un = mesurer(n, 1);
        let maximum = mesurer(n, ax_model::dm::tracks::MAX_SAMPLES_PER_GAP);
        println!(
            "ADR-217 coût, {n} engin(s) à plein gaz, ms par pas de 1/60 s ({processeurs} processeurs) : 0 échantillon \
             par intervalle {zero:.4} ({:.4} ms par engin) ; 1 échantillon {un:.4} ({:.4} par engin) ; {} \
             échantillons {maximum:.4} ({:.4} par engin)",
            zero / n as f64,
            un / n as f64,
            ax_model::dm::tracks::MAX_SAMPLES_PER_GAP,
            maximum / n as f64,
        );
        assert!(zero.is_finite() && un.is_finite() && maximum.is_finite());
    }
}

#[test]
fn adr217_d6_les_overlays_des_roues_tracent_aussi_les_chenilles() {
    // A305 : `raycasts`, `wheels` et `suspension` tracent chaque échantillon de chenille comme une roue : un rayon, un
    // ressort pour ceux du sol, un cercle de seize traits pour chacun, rampes et barbotin compris.
    let (world, _) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.8);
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
        assert_eq!(plage.handle, ENGIN);
        plage.segments.clone()
    };
    // Cinq galets et quatre intervalles à un échantillon : neuf échantillons de sol par chenille ; deux rampes (30° et
    // 60°) au barbotin et deux au tendeur : treize échantillons.
    let par_chenille = 9 + 4;
    let rayons = segments(overlay::RAYCASTS);
    assert_eq!(rayons.len(), 2 * par_chenille, "un rayon par échantillon");
    assert_eq!(
        segments(overlay::SUSPENSION).len(),
        2 * 9,
        "un ressort par échantillon de sol"
    );
    assert_eq!(
        segments(overlay::WHEELS).len(),
        2 * par_chenille * 16,
        "seize traits par cercle"
    );
    // Les rayons de sol finissent sur le sol : posé à l'équilibre, leur bout est à la hauteur de la dalle.
    let au_sol = rayons.iter().filter(|r| r.b[1].abs() < 0.02).count();
    assert!(au_sol >= 2 * 9, "les rayons de sol touchent : {au_sol}");
}

#[test]
fn adr217_d8_un_ballast_enfonce_la_chenille_et_garde_la_raideur_du_vide() {
    // D8, ADR-213 D6 : l'eau d'un ballast pèse par le chemin des charges ; la masse de référence des suspensions reste
    // celle du véhicule à vide — l'engin ballasté descend de ce que la charge ajoute (la compression passe de 1 à 1,5 fois
    // sa valeur à vide, un demi-débattement de l'équilibre), et chaque galet porte sa part du poids total.
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [20.0, 20.0], Quat::IDENTITY, 0.8);
    let v = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR + 0.2, 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    avancer(&mut world, 3.0);
    let vide = world.pose(v).expect("pose").translation.y;
    let masse_a_vide = world.body_unloaded_mass(v).expect("masse");
    let ballast = [-1.0f32, 1.0]
        .into_iter()
        .map(|z| BodyLoad {
            mass: 1000.0,
            center: Vec3::new(0.0, 0.0, z),
            rotation: Quat::IDENTITY,
            size: Vec3::new(0.8, 0.4, 0.8),
        })
        .collect::<Vec<_>>();
    assert!(world.set_body_loads(v, &ballast));
    assert!(
        (world.body_mass(v).expect("masse") - (masse_a_vide + 2000.0)).abs() < 1e-2,
        "le ballast pèse"
    );
    assert!(
        (world.body_unloaded_mass(v).expect("masse") - masse_a_vide).abs() < 1e-3,
        "la masse de référence des suspensions ne le compte pas"
    );
    avancer(&mut world, 3.0);
    let plein = world.pose(v).expect("pose").translation.y;
    let attendu = 0.5 * (9.81 / 30.0) * 0.25;
    assert!(
        (vide - plein - attendu).abs() < 0.015,
        "il descend de {} blocs au lieu de {attendu}",
        vide - plein
    );
    let etats = world.vehicle_tracks(ENGIN).expect("chenilles");
    let total: f32 = etats.iter().flat_map(|e| e.loads.iter()).sum();
    let poids = (MASSE + 2000.0) * 9.81;
    assert!(
        (total - poids).abs() < 0.05 * poids,
        "les échantillons portent le poids ballasté : {total} N pour {poids}"
    );
    // Vidé, il retrouve sa hauteur.
    assert!(world.set_body_loads(v, &[]));
    avancer(&mut world, 3.0);
    let revenu = world.pose(v).expect("pose").translation.y;
    assert!(
        (revenu - vide).abs() < 0.01,
        "vidé : {revenu} au lieu de {vide}"
    );
}

/// Un engin à boîte automatique, au point mort sans gaz.
fn engin_automatique() -> VehicleDesc {
    let mut desc = engin();
    desc.transmission.kind = transmission_kind::AUTOMATIC;
    desc.transmission.final_drive = 5.5;
    desc.transmission.shift_time = 0.4;
    desc.transmission.auto_shift_up_rpm = 2500.0;
    desc.transmission.auto_shift_down_rpm = 1200.0;
    desc.engine.idle_rpm = 900.0;
    desc.engine.max_rpm = 2800.0;
    desc.engine.inertia = 1.2;
    desc.engine.braking_torque = 105.0;
    desc.torque_curve = vec![
        [0.0, 0.0],
        [900.0, 560.0],
        [1800.0, 700.0],
        [2400.0, 595.0],
        [2800.0, 420.0],
    ];
    desc.gears = vec![-5.0, 0.0, 6.0, 4.5];
    desc
}

#[test]
fn adr217_d3_une_chenille_au_point_mort_tient_une_pente_douce_sur_un_sol_sans_roulement() {
    // A307 : la dalle ne déclare aucun frottement de roulement (matériau par défaut), elle penche d'un demi-degré, le
    // conducteur est assis, les gaz à zéro, la boîte automatique au point mort. Sans résistance au roulement, la bande
    // libre n'oppose rien à la pente (0,085 m/s² : un mètre en cinq secondes) : le tombereau garé glissait sur un sol
    // qui n'était pas de niveau. La chenille a son propre frottement de roulement (`TRACK_ROLLING_FRICTION`, de
    // l'ordre de 1,7° de pente tenue) : le même engin reste là où il est.
    let desc = engin_automatique();
    let pente = Quat::from_rotation_x(0.5_f32.to_radians());
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [200.0, 200.0], pente, 0.8);
    let v = poser(
        &mut world,
        pente * Vec3::new(0.0, HAUTEUR + 0.1, 0.0),
        pente,
        desc,
        TrackSteeringMode::Differential,
        true,
    );
    conduire(&mut world, 0.0, 0.0);
    // Un millième de newton-mètre aux barbotins, sans effet sur la pente, pour que le véhicule reste éveillé : un corps
    // qui glisse à quelques centimètres par seconde s'endormirait sous le seuil de Rapier, et l'essai ne verrait rien.
    assert_eq!(world.set_track_torques(ENGIN, &[1.0e-3, 1.0e-3]), Some(()));
    avancer(&mut world, 2.0);
    let avant = world.pose(v).expect("pose").translation;
    avancer(&mut world, 5.0);
    let apres = world.pose(v).expect("pose").translation;
    assert!(
        (apres - avant).length() < 0.02,
        "il a glissé de {} m en cinq secondes sur un demi-degré de pente",
        (apres - avant).length()
    );
}

// T-1769 (R-2293, ADR-159 D6) : une boîte automatique dont les bandes patinent garde sa première et pousse sans arrêt. Jugé à la
// vitesse des bandes, le rapport du dessus coupait le couple ; elles s'arrêtaient, il n'allait plus, et tout recommençait :
// le char ne poussait qu'un tick sur dix.
#[test]
fn t1769_une_chenille_qui_patine_ne_fait_pas_hesiter_la_boite() {
    let (mut world, _) = sur_le_plat(engin_automatique(), TrackSteeringMode::Differential, 0.05);
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 0.5);
    let mut pousse = 0;
    for _ in 0..120 {
        world.advance(TICK);
        let rapport = world.vehicle_reports()[0];
        let bandes = world.track_reports();
        assert_eq!(rapport.gear, 1, "la première");
        assert!(
            bandes[0].slip_long > 1.0,
            "elles patinent : {}",
            bandes[0].slip_long
        );
        pousse += u32::from(rapport.load > 0.0);
    }
    assert_eq!(pousse, 120, "sous-pas où le moteur pousse, sur 120");
    // Le témoin : là où elles mordent, la seconde passe comme avant.
    let (mut world, _) = sur_le_plat(engin_automatique(), TrackSteeringMode::Differential, 0.9);
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 10.0);
    assert_eq!(world.vehicle_reports()[0].gear, 2);
}

/// Un engin dont chaque chenille a `echantillons` rayons entre deux galets, à l'équilibre sur une dalle portant une
/// arête de 0,2 bloc de large et de `arete` de haut, à mi-chemin des galets de z = 0 et z = 0,8.
fn sur_une_arete(echantillons: u8, arete: f32) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [200.0, 200.0], Quat::IDENTITY, 0.8);
    if arete > 0.0 {
        dalle(
            &mut world,
            Vec3::new(0.0, arete, 0.4),
            [3.0, 0.1],
            Quat::IDENTITY,
            0.8,
        );
    }
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, HAUTEUR, 0.0),
            Quat::IDENTITY,
            &[collider(DEMI, MASSE / volume, 0.5)],
        )
        .expect("châssis");
    world.attach_vehicle(
        ENGIN,
        &[chassis],
        engin(),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    let chenilles = [-1.0, 1.0]
        .map(|x| TrackSpec {
            samples_per_gap: echantillons,
            ..chenille(x, true)
        })
        .to_vec();
    world
        .attach_tracks(ENGIN, chenilles, direction(TrackSteeringMode::Differential))
        .expect("chenilles");
    conduire(&mut world, 0.0, 0.0);
    avancer(&mut world, 3.0);
    (world, chassis)
}

#[test]
fn adr223_d4_retirer_des_echantillons_change_ce_que_la_bande_porte() {
    // T-1186 : pourquoi le gouverneur (FM-21) ne baisse pas `samples_per_gap`. Au plat, l'engin tient à la même hauteur
    // mais braque moins vite avec moins d'échantillons ; sur une arête plus étroite que l'intervalle des galets, ils
    // décident de ce que la bande porte. Un palier changerait donc la conduite au gré de la charge du serveur, et le monde
    // prédit du client, qui ne connaît pas ce palier, le démentirait.
    let mesure = |echantillons: u8, arete: f32| {
        let (mut world, v) = sur_une_arete(echantillons, arete);
        let repos = world.pose(v).expect("pose").translation.y;
        conduire(&mut world, 0.0, 1.0);
        avancer(&mut world, 2.0);
        (repos, cap(&world, v).abs())
    };
    let plat = [0, 1, 4].map(|n| mesure(n, 0.0));
    let arete = [0, 1, 4].map(|n| mesure(n, 0.15));
    println!("T-1186 : (hauteur, cap après 2 s de braquage) à 0, 1 et 4 échantillons par intervalle : au plat {plat:?} ; sur l'arête {arete:?}");
    for (hauteur, _) in plat {
        assert!((hauteur - plat[1].0).abs() < 0.005, "au plat : {plat:?}");
    }
    assert!(
        plat[0].1 < 0.97 * plat[1].1 && plat[1].1 < 0.98 * plat[2].1,
        "le braquage suit le nombre d'échantillons : {plat:?}"
    );
    // Mesuré : 1,6 cm.
    assert!(
        arete[1].0 - arete[0].0 > 0.01,
        "l'arête ne porte l'engin que si un échantillon la voit : {arete:?}"
    );
}

/// Pose `masse` kg sur le châssis, `recul` blocs derrière son centre (devant si négatif).
fn charger(world: &mut PhysicsWorld, v: BodyId, masse: f32, recul: f32) {
    let charge = BodyLoad {
        mass: masse,
        center: Vec3::new(0.0, 0.0, recul),
        rotation: Quat::IDENTITY,
        size: Vec3::new(0.8, 0.4, 0.8),
    };
    assert!(world.set_body_loads(v, &[charge]));
}

/// Un engin au point mort, sans commande, tenu éveillé, sous une charge, sur un sol incliné de `pente` degrés : son
/// chemin en cinq secondes, une fois tassé, et la charge de ses échantillons de rampe.
fn gare(masse: f32, recul: f32, pente: f32) -> (Vec3, f32) {
    let sol = Quat::from_rotation_x(pente.to_radians());
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [200.0, 200.0], sol, 0.8);
    let v = poser(
        &mut world,
        sol * Vec3::new(0.0, HAUTEUR, 0.0),
        sol,
        engin_automatique(),
        TrackSteeringMode::Differential,
        true,
    );
    charger(&mut world, v, masse, recul);
    conduire(&mut world, 0.0, 0.0);
    // Sans effet sur son mouvement : seulement éveillé. Le sommeil cachait la dérive au serveur.
    assert_eq!(world.set_track_torques(ENGIN, &[1.0e-3, 1.0e-3]), Some(()));
    avancer(&mut world, 3.0);
    let avant = world.pose(v).expect("pose").translation;
    avancer(&mut world, 5.0);
    let chemin = world.pose(v).expect("pose").translation - avant;
    let rampes = world
        .vehicle_tracks(ENGIN)
        .expect("chenilles")
        .iter()
        .flat_map(|e| e.loads[e.ground_samples..].to_vec())
        .sum();
    (chemin, rampes)
}

#[test]
fn adr225_d1_charge_sur_sa_rampe_il_reste_ou_il_est_gare() {
    // T-1194. Avant : 3,59 m en cinq secondes sous 3 t reculées de 1,2 bloc, autant vers l'arrière chargé à l'avant.
    for (masse, recul) in [
        (3000.0, 0.0),
        (2000.0, 1.2),
        (3000.0, 1.2),
        (5000.0, 1.6),
        (3000.0, -1.2),
        (5000.0, -1.6),
    ] {
        for pente in [0.0, 1.0, -1.0] {
            let (chemin, rampes) = gare(masse, recul, pente);
            println!(
                "T-1194 : {masse} kg à {recul}, pente {pente}° : {chemin:?}, rampes {rampes} N"
            );
            assert_eq!(
                rampes > 0.0,
                recul != 0.0,
                "seule une charge décentrée pose une rampe : {rampes} N"
            );
            assert!(
                chemin.length() < 0.01,
                "{masse} kg à {recul}, pente {pente}° : il a bougé de {chemin:?}"
            );
        }
    }
}

#[test]
fn adr225_d1_frein_serre_en_pente_charge_sur_sa_rampe_il_tient() {
    for pente in [15.0f32, -15.0] {
        let sol = Quat::from_rotation_x(pente.to_radians());
        let mut world = monde();
        dalle(&mut world, Vec3::ZERO, [20.0, 20.0], sol, 0.9);
        let v = poser(
            &mut world,
            sol * Vec3::new(0.0, HAUTEUR, 0.0),
            sol,
            engin(),
            TrackSteeringMode::Differential,
            true,
        );
        charger(&mut world, v, 3000.0, 1.2);
        avancer(&mut world, 3.0);
        let a = world.pose(v).expect("pose").translation;
        avancer(&mut world, 5.0);
        let b = world.pose(v).expect("pose").translation;
        assert!((a - b).length() < 0.01, "pente {pente}° : {a:?} -> {b:?}");
    }
}

/// Dix secondes plein gaz vers `marches` marches de `hauteur` et de `giron`, sous une charge : la position finale.
fn gravir(marches: u32, hauteur: f32, giron: f32, masse: f32, recul: f32) -> Vec3 {
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [20.0, 200.0], Quat::IDENTITY, 0.9);
    for rang in 0..marches {
        let dessus = hauteur * (rang + 1) as f32;
        let bord = 5.0 + rang as f32 * giron;
        world
            .add_assembly(
                BodyKind::Static,
                Vec3::new(0.0, dessus * 0.5, -(bord + 100.0)),
                Quat::IDENTITY,
                &[collider([20.0, dessus * 0.5, 100.0], 1000.0, 0.9)],
            )
            .expect("marche");
    }
    let v = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR, 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    if masse > 0.0 {
        charger(&mut world, v, masse, recul);
    }
    conduire(&mut world, 0.0, 0.0);
    avancer(&mut world, 1.0);
    conduire(&mut world, 1.0, 0.0);
    for _ in 0..600 {
        world.advance(TICK);
        if world.pose(v).expect("pose").translation.z < -(14.0 + marches as f32 * giron) {
            break;
        }
    }
    world.pose(v).expect("pose").translation
}

#[test]
fn adr225_d1_il_monte_encore_tout_ce_qu_il_montait() {
    // T-1195 : chaque cas était franchi par la loi d'avant (relevé du 2026-12-25) ; le premier est un bloc entier.
    for (marches, hauteur, giron, masse, recul) in [
        (1, 1.0, 1.0, 0.0, 0.0),
        (1, 1.1, 1.0, 0.0, 0.0),
        (1, 0.7, 1.0, 3000.0, 0.0),
        (1, 0.8, 1.0, 3000.0, 1.2),
        (1, 0.5, 1.0, 3000.0, -1.2),
        (8, 0.25, 0.5, 0.0, 0.0),
        (8, 0.5, 1.0, 0.0, 0.0),
        (8, 0.25, 0.5, 3000.0, 0.0),
        (8, 0.25, 0.5, 3000.0, 1.2),
    ] {
        let p = gravir(marches, hauteur, giron, masse, recul);
        println!("T-1195 : {marches} marche(s) de {hauteur} au pas de {giron}, {masse} kg à {recul} : {p:?}");
        assert!(
            p.z < -(12.0 + marches as f32 * giron) && p.y > marches as f32 * hauteur + 0.5,
            "{marches} marche(s) de {hauteur} au pas de {giron}, {masse} kg à {recul} : arrêté à {p:?}"
        );
    }
}

#[test]
fn adr225_d1_charge_sur_sa_rampe_il_gravit_une_pente_et_se_rejoue_au_bit_pres() {
    let jouer = || {
        // Une pente de 10° dont l'avant (-Z) monte : 12 kN à vaincre pour 7 t, 19 au plus aux barbotins.
        let sol = Quat::from_rotation_x(10f32.to_radians());
        let mut world = monde();
        dalle(&mut world, Vec3::ZERO, [200.0, 200.0], sol, 0.9);
        let v = poser(
            &mut world,
            sol * Vec3::new(0.0, HAUTEUR, 0.0),
            sol,
            engin(),
            TrackSteeringMode::Differential,
            true,
        );
        charger(&mut world, v, 3000.0, 1.2);
        conduire(&mut world, 1.0, 0.0);
        avancer(&mut world, 4.0);
        world.pose(v).expect("pose")
    };
    let (une, deux) = (jouer(), jouer());
    assert!(
        une.translation.y > HAUTEUR + 0.7,
        "il monte : {:?}",
        une.translation
    );
    let bits = |p: &ax_physics::Pose| {
        let (t, r) = (p.translation, p.rotation);
        [t.x, t.y, t.z, r.x, r.y, r.z, r.w].map(f32::to_bits)
    };
    assert_eq!(bits(&une), bits(&deux), "le même pas, au bit près");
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
fn t1358_une_chenille_ecrase_l_epave_qu_elle_porte_puis_s_arrete_de_l_enfoncer() {
    let mut world = monde();
    epave(&mut world);
    let v = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR, 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    world.set_body_identity(v, ENGIN, 0);
    world.refresh_materials(&tole_molle());
    let (tous, dernier) = ecrasements(&mut world, 15.0);
    assert!(tous
        .iter()
        .any(|(sur, _, y)| *sur == EPAVE && y.abs() < 0.1));
    assert!(tous.iter().all(|(sur, ..)| *sur == EPAVE));
    assert!(dernier < 600, "encore au tick {dernier}");
}

/// Une plaque mince de `masse` posée de travers sur un bloc, l'engin lâché dessus de `chute` : sa plus grande vitesse.
fn plaque_sous_l_engin(masse: f32, chute: f32, ecart: Vec3) -> f32 {
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [40.0, 40.0], Quat::IDENTITY, 0.8);
    let bloc = 0.3;
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(1.0, bloc / 2.0, 0.0),
            Quat::IDENTITY,
            &[collider([0.3, bloc / 2.0, 0.3], 1000.0, 0.8)],
        )
        .expect("bloc");
    let demi = [0.5, 0.02, 0.4];
    let plaque = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(1.0, bloc + demi[1], 0.0) + ecart,
            Quat::IDENTITY,
            &[collider(
                demi,
                masse / (8.0 * demi[0] * demi[1] * demi[2]),
                0.5,
            )],
        )
        .expect("plaque");
    poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR + bloc + chute, 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    let mut plus = 0.0f32;
    for _ in 0..40 {
        avancer(&mut world, TICK);
        plus = plus.max(world.velocity(plaque).expect("plaque").length());
    }
    plus
}

#[test]
fn t1716_une_plaque_legere_n_est_pas_ejectee_par_la_chenille_qui_l_ecrase() {
    let chute = 0.5;
    // Une chenille ne pousse pas plus vite qu'elle ne tombe et ne se détend ; le double pour ce que la plaque bascule. La
    // charge posée d'un coup la jetait à 57 m/s, et un capot écrasé à 265 m/s.
    let detente = 30.0 * 0.25 / 2.8;
    let borne = 2.0 * ((2.0 * 9.81 * (chute + 0.3f32)).sqrt() + detente);
    let mut trop = Vec::new();
    for x in -3..=3 {
        for z in -3..=3 {
            let ecart = Vec3::new(x as f32 * 0.15, 0.0, z as f32 * 0.15);
            let vitesse = plaque_sous_l_engin(13.0, chute, ecart);
            println!("{ecart:?} : {vitesse:.1} m/s");
            if vitesse > borne {
                trop.push((ecart, vitesse));
            }
        }
    }
    assert!(trop.is_empty(), "plus de {borne:.1} m/s : {trop:?}");
}

/// R-1054 (T-1784) : dans le vide, l'engin et la plaque qu'il presse ne gagnent ensemble que leur poids. Ce que la plaque ne prend
/// pas de la poussée, parce qu'elle fuit, l'engin ne le prend pas non plus : il s'élèverait, ou s'en irait, tout seul.
#[test]
fn t1784_une_chenille_ne_prend_aucun_elan_sur_ce_qui_lui_cede() {
    let mince = [1.6, 0.02, 2.6];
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
        let engin = poser(
            &mut world,
            Vec3::new(0.0, HAUTEUR, 0.0),
            Quat::IDENTITY,
            engin(),
            TrackSteeringMode::Differential,
            true,
        );
        let pas = 12;
        let mut pressee = false;
        for _ in 0..pas {
            world.advance(TICK);
            pressee |= world
                .vehicle_tracks(ENGIN)
                .expect("chenilles")
                .iter()
                .any(|t| t.loads.iter().any(|l| *l > 0.0));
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

/// R-1054 (T-1785) : un engin qui force contre la ridelle de la plaque qui le porte ne la fait pas avancer. Ses chenilles la
/// poussent en arrière d'autant qu'il pousse la ridelle en avant : rien ne vient du dehors, et le sol la tient.
#[test]
fn t1785_un_engin_qui_force_contre_ce_qui_le_porte_ne_le_deplace_pas() {
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [40.0, 40.0], Quat::IDENTITY, 0.8);
    let mince = [1.6, 0.02, 3.2];
    let mut ridelle = collider([1.2, 0.3, 0.1], 200.0, 0.5);
    ridelle.translation = Vec3::new(0.0, 0.8, -2.5);
    let plaque = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, mince[1], 0.0),
            Quat::IDENTITY,
            &[
                collider(mince, 300.0 / (8.0 * mince[0] * mince[1] * mince[2]), 0.8),
                ridelle,
            ],
        )
        .expect("plaque");
    let engin = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR + 2.0 * mince[1], 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 3.0);
    let ou = |world: &PhysicsWorld, corps| world.pose(corps).expect("pose").translation;
    let (avant, depart) = (ou(&world, plaque), ou(&world, engin));
    assert!(
        depart.z < -0.15,
        "il n'a pas rejoint la ridelle : {depart:?}"
    );
    avancer(&mut world, 10.0);
    let chemin = ou(&world, plaque) - avant;
    println!("en 10 s, la plaque a bougé de {chemin:?} m");
    assert!(
        chemin.length() < 0.01,
        "la plaque bouge de {chemin:?} m toute seule"
    );
}

/// La vitesse que l'engin prend en une seconde, pied au plancher, sur un sol fixe ou sur une tôle de `plaque` kilogrammes qu'un
/// mur cale derrière lui. `couple` multiplie celui du moteur : à 1 la bande accroche, à 8 elle patine.
fn elan_pris(plaque: Option<f32>, sol: f32, couple: f32) -> f32 {
    let mut world = monde();
    dalle(&mut world, Vec3::ZERO, [40.0, 40.0], Quat::IDENTITY, sol);
    let mince = [1.6, 0.02, 12.0];
    if let Some(masse) = plaque {
        let mur = Vec3::new(0.0, 0.0, mince[2] + 0.5);
        world
            .add_assembly(
                BodyKind::Static,
                mur,
                Quat::IDENTITY,
                &[collider([3.0, 0.5, 0.5], 1000.0, 0.5)],
            )
            .expect("mur");
        let volume = 8.0 * mince[0] * mince[1] * mince[2];
        world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, mince[1], 0.0),
                Quat::IDENTITY,
                &[collider(mince, masse / volume, 0.8)],
            )
            .expect("tôle");
    }
    let mut desc = engin();
    for point in &mut desc.torque_curve {
        point[1] *= couple;
    }
    let engin = poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR + plaque.map_or(0.0, |_| 2.0 * mince[1]), 4.0),
        Quat::IDENTITY,
        desc,
        TrackSteeringMode::Differential,
        true,
    );
    conduire(&mut world, 0.0, 0.0);
    avancer(&mut world, 1.0);
    let avant = world.velocity(engin).expect("vitesse").z;
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 1.0);
    avant - world.velocity(engin).expect("vitesse").z
}

/// R-1054 (T-1788) : sur une tôle que quelque chose cale, un engin avance comme sur le sol, que ses bandes accrochent ou patinent.
#[test]
fn t1788_sur_une_tole_calee_un_engin_avance_comme_sur_le_sol() {
    for couple in [1.0, 8.0] {
        let nue = elan_pris(None, 0.8, couple);
        for (sol, masse) in [(0.8, 20.0), (0.0, 20.0), (0.8, 60.0), (0.0, 60.0)] {
            let part = elan_pris(Some(masse), sol, couple) / nue;
            println!("couple x{couple}, sol {sol}, {masse} kg : {part:.3} de l'élan");
            assert!(
                (part - 1.0).abs() < 0.01,
                "couple x{couple}, sol {sol}, {masse} kg : {part} de l'élan pris sur le sol"
            );
        }
    }
}

/// Ce que l'engin et les pièces sur lesquelles il roule ont fait de pire.
struct Passage {
    /// Le plus haut qu'il monte au-dessus de sa hauteur sur le sol, en mètres.
    monte: f32,
    /// Le plus qu'il penche, en degrés.
    penche: f32,
    /// La plus grande vitesse d'une pièce, en m/s.
    piece: f32,
}

/// Roule à 2,5 m/s sur trois pièces de `masse` kilogrammes couchées l'une après l'autre sous chaque chenille.
fn rouler_sur_des_pieces(demi: [f32; 3], masse: f32) -> Passage {
    let (mut world, v) = sur_le_plat(engin(), TrackSteeringMode::Differential, 0.8);
    let volume = 8.0 * demi[0] * demi[1] * demi[2];
    let depart = world.pose(v).expect("pose").translation;
    let mut pieces = Vec::new();
    for rang in 0..3u8 {
        for cote in [-1.0, 1.0] {
            let z = depart.z - 3.5 - demi[2] - 2.6 * f32::from(rang);
            pieces.push(
                world
                    .add_assembly(
                        BodyKind::Dynamic,
                        Vec3::new(cote, demi[1] + 0.001, z),
                        Quat::IDENTITY,
                        &[collider(demi, masse / volume, 0.5)],
                    )
                    .expect("pièce"),
            );
        }
    }
    let mut pire = Passage {
        monte: 0.0,
        penche: 0.0,
        piece: 0.0,
    };
    for _ in 0..480 {
        let allure = world.velocity(v).expect("vitesse").length();
        conduire(&mut world, if allure > 2.5 { 0.0 } else { 0.5 }, 0.0);
        world.advance(TICK);
        let pose = world.pose(v).expect("pose");
        let haut = (pose.rotation * Vec3::Y).y.clamp(-1.0, 1.0);
        pire.monte = pire.monte.max(pose.translation.y - depart.y);
        pire.penche = pire.penche.max(haut.acos().to_degrees());
        for piece in &pieces {
            let vite = world.velocity(*piece).map_or(0.0, Vec3::length);
            pire.piece = pire.piece.max(vite);
        }
    }
    let chemin = depart.z - world.pose(v).expect("pose").translation.z;
    assert!(chemin > 12.0, "il n'a pas passé les pièces : {chemin} m");
    pire
}

/// R-1054 (T-1787) : rouler sur une pièce détachée, jusqu'à mille fois plus légère que lui, ne soulève un engin que de son
/// épaisseur, et ne la lance pas.
#[test]
fn t1787_une_piece_detachee_sous_une_chenille_ne_lance_ni_l_engin_ni_elle() {
    for (nom, demi) in [
        ("capot", [0.6, 0.02, 0.7]),
        ("portière", [0.55, 0.04, 0.6]),
        ("panneau", [0.3, 0.01, 0.3]),
        ("aile", [0.15, 0.02, 1.0]),
    ] {
        for masse in [60.0, 20.0, 6.6, 4.0] {
            let pire = rouler_sur_des_pieces(demi, masse);
            println!(
                "{nom} de {masse} kg : monte {:.3} m, penche {:.1}°, pièce {:.2} m/s",
                pire.monte, pire.penche, pire.piece
            );
            assert!(
                pire.monte < 2.0 * demi[1] && pire.penche < 3.0 && pire.piece < 0.5,
                "{nom} de {masse} kg : il monte de {} m, penche de {}°, et la pièce part à {} m/s",
                pire.monte,
                pire.penche,
                pire.piece
            );
        }
    }
}

/// Ce que l'engin à l'équilibre donne de vitesse, en un sous-pas et au-delà de la pesanteur, à la plateforme libre qu'il a
/// sous lui, une plaque de `plaque` kilogrammes entre eux.
fn charge_transmise(plaque: Option<f32>) -> f32 {
    let mut world = monde();
    let demi = [4.0, 0.25, 4.0];
    let plateforme = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, -demi[1], 0.0),
            Quat::IDENTITY,
            &[collider(demi, 500.0, 0.8)],
        )
        .expect("plateforme");
    let mince = [1.6, 0.02, 2.6];
    if let Some(masse) = plaque {
        world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, mince[1], 0.0),
                Quat::IDENTITY,
                &[collider(
                    mince,
                    masse / (8.0 * mince[0] * mince[1] * mince[2]),
                    0.8,
                )],
            )
            .expect("plaque");
    }
    let dessus = plaque.map_or(0.0, |_| 2.0 * mince[1]);
    poser(
        &mut world,
        Vec3::new(0.0, HAUTEUR + dessus, 0.0),
        Quat::IDENTITY,
        engin(),
        TrackSteeringMode::Differential,
        true,
    );
    // Au premier sous-pas, les rayons ne voient encore rien : tout tombe ensemble.
    avancer(&mut world, TICK);
    let avant = world.velocity(plateforme).expect("plateforme").y;
    avancer(&mut world, TICK);
    avant - world.velocity(plateforme).expect("plateforme").y - 9.81 * TICK
}

#[test]
fn t1717_une_plaque_legere_passe_la_charge_de_l_engin_a_ce_qui_la_porte() {
    let nue = charge_transmise(None);
    assert!(nue > 0.0);
    for masse in [400.0, 60.0, 13.0] {
        let avec = charge_transmise(Some(masse));
        println!("{masse} kg : {avec} m/s au lieu de {nue}");
        assert!(
            (avec / nue - 1.0).abs() < 0.1,
            "{masse} kg : {avec} au lieu de {nue}"
        );
    }
}
