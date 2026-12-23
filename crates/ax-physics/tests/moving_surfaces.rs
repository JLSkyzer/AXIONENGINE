//! T-968 : les surfaces mobiles au banc de physique (CAP-78, ADR-216 D5, D6) — une caisse suit un tapis fixe dans le
//! sens de sa vitesse et à sa vitesse, le dessous et les flancs n'entraînent rien, un convoyeur libre et léger recule,
//! un véhicule à roues est entraîné, une commande qui change réveille une caisse endormie, la commande 0 ne fait rien,
//! le bloc d'état porte la commande ; et le coût du crochet, mesuré. T-1015 : un collider `ground_free` (ADR-217 D5) ne
//! tient pas son corps au sol, mais heurte un flanc et porte ce qu'on pose dessus.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::physics::BodyDesc;
use ax_model::dm::scene::NONE_U16;
use ax_model::dm::vehicle::{
    transmission_kind, AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc,
    SteeringDesc, SuspensionDesc, TireCurve, TransmissionDesc, VehicleDesc, VehicleInput,
    WheelDesc,
};
use ax_physics::{
    event_data, event_kind, AssemblyBody, BodyCollider, BodyId, BodyKind, CollisionGroups,
    CombineRule, ContactMaterial, EntityProxy, Handle, MovingSurfaceSpec, PhysicsConfig,
    PhysicsWorld, ProxyShape, Shape, SimDriver, SimSettings, SurfaceError, WheelMount,
};

const TICK: f32 = 1.0 / 20.0;
const TAPIS: Handle = Handle {
    index: 3,
    generation: 1,
};
const VEHICULE: Handle = Handle {
    index: 4,
    generation: 1,
};
/// La vitesse du tapis pour une commande de 1, au repère de son node : deux blocs par seconde vers -Z.
const VITESSE: Vec3 = Vec3::new(0.0, 0.0, -2.0);
/// L'angle des faces qui entraînent : 45°.
const ANGLE: f32 = 0.79;

fn monde() -> PhysicsWorld {
    PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"))
}

fn matiere(friction: f32, combine: CombineRule) -> ContactMaterial {
    ContactMaterial {
        friction,
        friction_combine: combine,
        ..ContactMaterial::default()
    }
}

fn boite(demi: [f32; 3], density: f32, material: ContactMaterial) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid { half_extents: demi },
        density,
        material,
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Un tapis de `demi` demi-côtés, de dessus à y = 0, de genre `kind`.
fn tapis(world: &mut PhysicsWorld, kind: BodyKind, demi: [f32; 3], density: f32) -> BodyId {
    world
        .add_assembly(
            kind,
            Vec3::new(0.0, -demi[1], 0.0),
            Quat::IDENTITY,
            &[boite(demi, density, matiere(1.0, CombineRule::Average))],
        )
        .expect("tapis")
}

/// La surface du tapis, son node tourné de `rotation` dans le corps.
fn surface(rotation: Quat, velocity: Vec3) -> MovingSurfaceSpec {
    MovingSurfaceSpec {
        body: 0,
        colliders: vec![0],
        rotation,
        velocity,
        max_angle: ANGLE,
        ground_free: false,
    }
}

/// Une caisse de 50 cm de côté, de 125 kg, posée sur le dessus à y = 0, en `(x, z)`.
fn caisse(world: &mut PhysicsWorld, x: f32, z: f32) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(x, 0.25, z),
            Quat::IDENTITY,
            &[boite([0.25; 3], 1000.0, matiere(1.0, CombineRule::Average))],
        )
        .expect("caisse")
}

fn avancer(world: &mut PhysicsWorld, ticks: usize) {
    for _ in 0..ticks {
        world.advance(TICK);
    }
}

/// Un tapis fixe de 16 × 16 blocs portant la surface, et une caisse posée au repos dessus.
fn scene(rotation: Quat) -> (PhysicsWorld, BodyId, BodyId) {
    let mut world = monde();
    let belt = tapis(&mut world, BodyKind::Static, [8.0, 0.5, 8.0], 1000.0);
    world
        .attach_moving_surfaces(TAPIS, &[belt], &[surface(rotation, VITESSE)])
        .expect("surface");
    let crate_ = caisse(&mut world, 0.0, 0.0);
    avancer(&mut world, 10);
    (world, belt, crate_)
}

#[test]
fn t968_une_caisse_suit_le_tapis_dans_le_sens_de_sa_vitesse() {
    let (mut world, _, crate_) = scene(Quat::IDENTITY);
    assert_eq!(world.set_surface_commands(TAPIS, &[1.0]), Some(()));
    avancer(&mut world, 30);
    let v = world.velocity(crate_).unwrap();
    // Tolérance : 5 % de la vitesse commandée, le solveur tenant le frottement par itérations.
    assert!(
        (v.z - VITESSE.z).abs() < 0.1 && v.x.abs() < 0.05 && v.y.abs() < 0.05,
        "la caisse suit le tapis à -2 blocs/s en Z : {v:?}"
    );
    let z = world.pose(crate_).unwrap().translation.z;
    assert!(z < -2.0, "elle a avancé vers -Z : {z}");
    // La commande met la vitesse à l'échelle, son signe compris.
    world.set_surface_commands(TAPIS, &[-0.5]);
    avancer(&mut world, 30);
    let v = world.velocity(crate_).unwrap();
    assert!((v.z - 1.0).abs() < 0.05, "à -0,5 : +1 bloc/s en Z : {v:?}");
}

#[test]
fn t968_le_repere_du_node_tourne_la_vitesse() {
    // Le node tourné d'un quart de tour autour de Y : -Z du node est -X du monde.
    let (mut world, _, crate_) = scene(Quat::from_rotation_y(core::f32::consts::FRAC_PI_2));
    world.set_surface_commands(TAPIS, &[1.0]);
    avancer(&mut world, 30);
    let v = world.velocity(crate_).unwrap();
    assert!(
        (v.x + 2.0).abs() < 0.1 && v.z.abs() < 0.05,
        "le tapis tourné entraîne vers -X : {v:?}"
    );
}

#[test]
fn t968_le_corps_qui_tourne_emporte_la_vitesse_de_sa_surface() {
    // Le corps, et non le node, tourné d'un quart de tour autour de Y : un tapis posé de côté entraîne de côté.
    let mut world = monde();
    let belt = world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::from_rotation_y(core::f32::consts::FRAC_PI_2),
            &[boite(
                [8.0, 0.5, 8.0],
                1000.0,
                matiere(1.0, CombineRule::Average),
            )],
        )
        .expect("tapis");
    world
        .attach_moving_surfaces(TAPIS, &[belt], &[surface(Quat::IDENTITY, VITESSE)])
        .expect("surface");
    let crate_ = caisse(&mut world, 0.0, 0.0);
    avancer(&mut world, 10);
    world.set_surface_commands(TAPIS, &[1.0]);
    avancer(&mut world, 30);
    let v = world.velocity(crate_).unwrap();
    assert!(
        (v.x + 2.0).abs() < 0.1 && v.z.abs() < 0.05,
        "le tapis posé de côté entraîne vers -X : {v:?}"
    );
}

#[test]
fn t968_le_dessous_et_les_flancs_n_entrainent_rien() {
    // Le +Y du node vers le bas : la face sur laquelle la caisse repose est le dessous de la surface.
    let dessous = Quat::from_rotation_x(core::f32::consts::PI);
    // Le +Y du node vers +X : la face du dessus est un flanc, à 90° de lui.
    let flanc = Quat::from_rotation_z(-core::f32::consts::FRAC_PI_2);
    for (nom, rotation) in [("dessous", dessous), ("flanc", flanc)] {
        let (mut world, _, crate_) = scene(rotation);
        world.set_surface_commands(TAPIS, &[1.0]);
        avancer(&mut world, 30);
        let v = world.velocity(crate_).unwrap();
        let p = world.pose(crate_).unwrap().translation;
        assert!(
            v.length() < 0.01 && p.x.abs() < 0.01 && p.z.abs() < 0.01,
            "{nom} : rien n'entraîne la caisse, {v:?} en {p:?}"
        );
    }
}

#[test]
fn t968_la_commande_zero_ne_fait_rien_et_arrete_la_caisse() {
    let (mut world, _, crate_) = scene(Quat::IDENTITY);
    assert_eq!(world.set_surface_commands(TAPIS, &[0.0]), Some(()));
    avancer(&mut world, 30);
    let p = world.pose(crate_).unwrap().translation;
    assert!(p.x.abs() < 1e-3 && p.z.abs() < 1e-3, "immobile : {p:?}");
    world.set_surface_commands(TAPIS, &[1.0]);
    avancer(&mut world, 20);
    world.set_surface_commands(TAPIS, &[0.0]);
    avancer(&mut world, 20);
    let v = world.velocity(crate_).unwrap();
    assert!(
        v.length() < 0.01,
        "le tapis arrêté, le frottement l'arrête : {v:?}"
    );
    // Une valeur non finie compte pour zéro, une valeur hors bornes y est ramenée ; un autre nombre est ignoré.
    world.set_surface_commands(TAPIS, &[f32::NAN]);
    assert_eq!(world.surface_commands(TAPIS), vec![0.0]);
    world.set_surface_commands(TAPIS, &[3.0]);
    assert_eq!(world.surface_commands(TAPIS), vec![1.0]);
    assert_eq!(world.set_surface_commands(TAPIS, &[0.5, 0.5]), None);
    assert_eq!(world.surface_commands(TAPIS), vec![1.0]);
    assert_eq!(world.set_surface_commands(VEHICULE, &[1.0]), None);
}

#[test]
fn t968_les_refus_d_une_surface() {
    let mut world = monde();
    let belt = tapis(&mut world, BodyKind::Static, [2.0, 0.5, 2.0], 1000.0);
    let refus = |world: &mut PhysicsWorld, spec: MovingSurfaceSpec| {
        world.attach_moving_surfaces(TAPIS, &[belt], &[spec])
    };
    let mut hors = surface(Quat::IDENTITY, VITESSE);
    hors.body = 1;
    assert_eq!(refus(&mut world, hors), Err(SurfaceError::UnknownBody));
    let mut hors = surface(Quat::IDENTITY, VITESSE);
    hors.colliders = vec![1];
    assert_eq!(refus(&mut world, hors), Err(SurfaceError::UnknownCollider));
    let trop_vite = surface(Quat::IDENTITY, Vec3::new(0.0, 0.0, 41.0));
    assert_eq!(refus(&mut world, trop_vite), Err(SurfaceError::Invalid));
    let mut plat = surface(Quat::IDENTITY, VITESSE);
    plat.max_angle = 0.0;
    assert_eq!(refus(&mut world, plat), Err(SurfaceError::Invalid));
    assert_eq!(world.surface_count(TAPIS), 0, "rien n'est posé");
}

#[test]
fn t968_un_convoyeur_libre_et_leger_recule_sous_sa_charge() {
    let mut world = monde();
    // Un sol sans frottement, pour que rien d'autre que la caisse ne tienne le convoyeur.
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -1.5, 0.0),
            Quat::IDENTITY,
            &[boite(
                [20.0, 0.5, 20.0],
                1000.0,
                matiere(0.0, CombineRule::Min),
            )],
        )
        .unwrap();
    // 4 × 1 × 4 blocs à 2 kg/m³ : 32 kg, sous une caisse de 125 kg.
    let belt = tapis(&mut world, BodyKind::Dynamic, [2.0, 0.5, 2.0], 2.0);
    world
        .attach_moving_surfaces(TAPIS, &[belt], &[surface(Quat::IDENTITY, VITESSE)])
        .unwrap();
    let crate_ = caisse(&mut world, 0.0, 0.0);
    avancer(&mut world, 10);
    world.set_surface_commands(TAPIS, &[1.0]);
    avancer(&mut world, 10);
    let (vc, vb) = (
        world.velocity(crate_).unwrap(),
        world.velocity(belt).unwrap(),
    );
    assert!(vb.z > 0.5, "le convoyeur recule, vers +Z : {vb:?}");
    assert!(vc.z < 0.0, "la caisse avance, vers -Z : {vc:?}");
    assert!(
        ((vc.z - vb.z) - VITESSE.z).abs() < 0.1,
        "la caisse glisse sur le tapis à sa vitesse : {} ",
        vc.z - vb.z
    );
    // Les impulsions vont aux deux corps : la quantité de mouvement horizontale reste nulle.
    let (mc, mb) = (125.0, 32.0);
    let p = mc * vc.z + mb * vb.z;
    assert!(p.abs() < 5.0, "quantité de mouvement {p} kg·m/s");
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
        radius: 0.45,
        width: 0.24,
        mass: 20.0,
        suspension: SuspensionDesc {
            rest_length: 0.5,
            max_travel: 0.3,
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
        wear_grip_loss: 0.0,
        wet_grip: 1.0,
    }
}

/// Un véhicule de quatre roues sans moteur, l'avant vers -Z.
fn description() -> VehicleDesc {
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
        wheels: vec![roue(); 4],
        torque_curve: Vec::new(),
        gears: Vec::new(),
        surfaces: Vec::new(),
    }
}

/// Un véhicule de 1 200 kg sur un grand tapis fixe, roues libres, au repos ; `velocity` est celle du tapis.
fn vehicule_sur_tapis(velocity: Vec3) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    let belt = tapis(&mut world, BodyKind::Static, [40.0, 0.5, 40.0], 1000.0);
    world
        .attach_moving_surfaces(TAPIS, &[belt], &[surface(Quat::IDENTITY, velocity)])
        .unwrap();
    let demi = [0.9, 0.2, 2.0];
    let volume = 8.0 * demi[0] * demi[1] * demi[2];
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.95, 0.0),
            Quat::IDENTITY,
            &[boite(
                demi,
                1200.0 / volume,
                matiere(0.5, CombineRule::Average),
            )],
        )
        .unwrap();
    let montures: Vec<WheelMount> = [(-0.8, -1.4), (0.8, -1.4), (-0.8, 1.4), (0.8, 1.4)]
        .iter()
        .map(|&(x, z)| WheelMount {
            body: 0,
            center: Vec3::new(x, -0.5, z),
        })
        .collect();
    world.attach_vehicle(
        VEHICULE,
        &[chassis],
        description(),
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    world.set_vehicle_input(VEHICULE, &VehicleInput::NONE, true);
    avancer(&mut world, 20);
    (world, chassis)
}

#[test]
fn t968_un_vehicule_a_roues_est_entraine_par_le_tapis() {
    // Le tapis vers +X, de côté pour le véhicule : ses pneus le tiennent latéralement, roues libres.
    let (mut world, chassis) = vehicule_sur_tapis(Vec3::new(2.0, 0.0, 0.0));
    let avant = world.pose(chassis).unwrap().translation;
    assert!(
        avant.x.abs() < 0.01,
        "commande 0 : il ne bouge pas, {avant:?}"
    );
    world.set_surface_commands(TAPIS, &[1.0]);
    avancer(&mut world, 60);
    let v = world.velocity(chassis).unwrap();
    assert!(
        (v.x - 2.0).abs() < 0.2,
        "le véhicule suit le tapis à 2 blocs/s en X : {v:?}"
    );
    // Freiné, il suit aussi un tapis qui va dans son axe.
    let (mut world, chassis) = vehicule_sur_tapis(Vec3::new(0.0, 0.0, -2.0));
    world.set_vehicle_input(
        VEHICULE,
        &VehicleInput {
            brake: 1.0,
            ..VehicleInput::NONE
        },
        true,
    );
    world.set_surface_commands(TAPIS, &[1.0]);
    avancer(&mut world, 60);
    let v = world.velocity(chassis).unwrap();
    assert!(
        (v.z + 2.0).abs() < 0.2,
        "freiné, il suit le tapis à -2 blocs/s en Z : {v:?}"
    );
}

#[test]
fn t968_une_commande_qui_change_reveille_une_caisse_endormie() {
    let (mut world, _, crate_) = scene(Quat::IDENTITY);
    for _ in 0..400 {
        if world.is_sleeping(crate_) == Some(true) {
            break;
        }
        world.advance(TICK);
    }
    assert_eq!(
        world.is_sleeping(crate_),
        Some(true),
        "la caisse s'endort sur le tapis arrêté"
    );
    world.set_surface_commands(TAPIS, &[1.0]);
    assert_eq!(
        world.is_sleeping(crate_),
        Some(false),
        "la commande la réveille"
    );
    avancer(&mut world, 30);
    let v = world.velocity(crate_).unwrap();
    assert!(
        (v.z - VITESSE.z).abs() < 0.1,
        "puis elle suit le tapis : {v:?}"
    );
}

#[test]
fn t968_le_bloc_d_etat_porte_et_rend_la_commande() {
    let mut driver = SimDriver::with_settings(SimSettings {
        simulation_radius: 64.0,
        max_active_bodies: 2048,
        ..SimSettings::default()
    });
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    let body = AssemblyBody {
        node: 0,
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
        kind: BodyKind::Dynamic,
        colliders: vec![boite([1.0, 0.5, 1.0], 100.0, ContactMaterial::default())],
        desc: BodyDesc::undeclared(2),
    };
    let created = driver
        .create_assembly_bodies(
            0,
            TAPIS,
            WorldTransform {
                position: [0.0, 64.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            &[body],
            &[],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("assembly");
    let deux = [
        surface(Quat::IDENTITY, VITESSE),
        surface(Quat::IDENTITY, Vec3::X),
    ];
    assert!(driver.attach_moving_surfaces(0, TAPIS, &created, &deux));
    assert!(driver.apply_set_moving_surfaces(TAPIS, &[0.75, -0.25]));
    let bloc = driver.export_assembly_state(TAPIS).expect("état");
    let etat = ax_physics::state::AssemblyState::decode(&bloc).expect("lisible");
    assert_eq!(etat.moving_surfaces, vec![0.75, -0.25]);
    assert_eq!(etat.encode(), bloc, "relu, il se réécrit à l'identique");
    assert_eq!(
        u16::from_le_bytes([bloc[24], bloc[25]]),
        2,
        "compte à l'octet 24 de l'en-tête (bloc 12 réuni avec l'air, A167)"
    );
    // Une autre commande, puis l'état rendu : la commande du bloc revient.
    assert!(driver.apply_set_moving_surfaces(TAPIS, &[0.0, 1.0]));
    driver
        .import_assembly_state(TAPIS, &bloc)
        .expect("restauré");
    assert_eq!(driver.export_assembly_state(TAPIS).unwrap(), bloc);
    // Une commande hors de [-1, 1] dans un bloc n'est pas un état.
    let mut faux = bloc.clone();
    let fin = faux.len();
    faux[fin - 8..fin - 4].copy_from_slice(&1.5f32.to_le_bytes());
    assert!(ax_physics::state::AssemblyState::decode(&faux).is_err());
}

/// La somme, sur `ticks` ticks, des impulsions tangentielles que la bande donne au proxy d'une entité de `mass` kg posé
/// au repos sur un tapis fixe en marche — redéclaré chaque tick à sa place et à vitesse nulle, comme Java le fait pour
/// une entité que le portage n'entraîne pas.
fn entite_sur_tapis_en_marche(mass: f32, ticks: usize) -> f32 {
    let mut driver = SimDriver::new();
    driver.apply_dimension_env(0, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
    let belt = driver
        .create_assembly(
            0,
            TAPIS,
            WorldTransform {
                position: [0.0, -0.5, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            BodyKind::Static,
            &[boite(
                [4.0, 0.5, 4.0],
                1000.0,
                matiere(1.0, CombineRule::Average),
            )],
        )
        .expect("tapis");
    assert!(driver.attach_moving_surfaces(0, TAPIS, &[belt], &[surface(Quat::IDENTITY, VITESSE)]));
    assert!(driver.apply_set_moving_surfaces(TAPIS, &[1.0]));
    // Un cochon : 0,9 × 0,9 × 0,9, posé sur le dessus à y = 0.
    let cochon = EntityProxy {
        entity: 42,
        center: DVec3::new(0.0, 0.45, 0.0),
        half_extents: [0.45, 0.45, 0.45],
        velocity: Vec3::ZERO,
        shape: ProxyShape::Box,
        mass,
    };
    let mut tangentielle = 0.0;
    for _ in 0..ticks {
        driver.begin_tick();
        driver.set_entity_proxies(0, vec![cochon]);
        driver.sync_entity_proxies();
        driver.advance_all(TICK);
        tangentielle += driver
            .drain_events()
            .iter()
            .filter(|e| {
                e.kind == event_kind::CONTACT_IMPULSE
                    && e.data & event_data::CONTACT_OTHER_ENTITY != 0
            })
            .map(|e| e.tangent_impulse.abs())
            .sum::<f32>();
    }
    tangentielle
}

#[test]
fn t968_une_surface_n_entraine_pas_le_proxy_d_une_entite() {
    // ADR-216 D7, précision de la tranche 4 : les entités ne passent pas par le solveur ; leur entraînement est le
    // portage Java, qui donne à leur proxy la vitesse de la bande. Le crochet n'écrit donc aucune vitesse de surface
    // contre un proxy : sans quoi une entité que le portage n'entraîne pas (`carry: false`, limite, palier) glissait
    // contre son proxy à chaque sous-pas, un choc à chaque fois, jusqu'à la tuer (vu en jeu le 2026-12-18).
    // Un proxy de masse finie (un être vivant, ADR-210) et un proxy cinématique (masse nulle).
    for masse in [30.0, 0.0] {
        let tangentielle = entite_sur_tapis_en_marche(masse, 20);
        assert!(
            tangentielle < 0.5,
            "masse {masse} : aucune impulsion tangentielle de la bande sur le proxy, {tangentielle} N·s en 20 ticks"
        );
    }
}

/// Le coût du crochet de contact, mesuré et imprimé : cinquante caisses sur un tapis fixe, sans surface, avec une surface
/// arrêtée (le crochet actif, l'index vide), puis en marche ; et un témoin sans surface où les caisses glissent à la même
/// vitesse sur un tapis sans frottement, pour séparer ce que coûte le mouvement de ce que coûte le crochet ; 600 ticks
/// chacun. `cargo test --release -p ax-physics --test moving_surfaces cout -- --nocapture`. Rien n'est jugé sur le
/// temps : il dépend de la machine.
#[test]
fn t968_cout_du_crochet_mesure() {
    // 0 : sans surface, caisses au repos ; 1 : surface arrêtée ; 2 : surface en marche ; 3 : témoin, sans surface, caisses
    // lancées à 2 blocs/s sur un tapis sans frottement.
    let mesurer = |cas: u8| -> (f64, f32) {
        let mut world = monde();
        let friction = if cas == 3 { 0.0 } else { 1.0 };
        let belt = world
            .add_assembly(
                BodyKind::Static,
                Vec3::new(0.0, -0.5, 0.0),
                Quat::IDENTITY,
                &[boite(
                    [40.0, 0.5, 40.0],
                    1000.0,
                    matiere(friction, CombineRule::Min),
                )],
            )
            .unwrap();
        if cas == 1 || cas == 2 {
            world
                .attach_moving_surfaces(TAPIS, &[belt], &[surface(Quat::IDENTITY, VITESSE)])
                .unwrap();
        }
        let mut caisses = Vec::new();
        for i in 0..50 {
            caisses.push(caisse(
                &mut world,
                (i % 10) as f32 * 2.0 - 9.0,
                (i / 10) as f32 * 2.0 - 4.0,
            ));
        }
        avancer(&mut world, 10);
        match cas {
            1 => {
                world.set_surface_commands(TAPIS, &[0.0]);
            }
            2 => {
                world.set_surface_commands(TAPIS, &[1.0]);
            }
            3 => {
                for c in &caisses {
                    world.apply_impulse(*c, VITESSE * 125.0, Vec3::ZERO, false);
                }
            }
            _ => {}
        }
        // Les caisses tenues éveillées, pour mesurer le même nombre de paires dans tous les cas.
        let debut = std::time::Instant::now();
        for _ in 0..600 {
            for c in &caisses {
                // Une impulsion nulle réveille sans rien pousser.
                world.apply_impulse(*c, Vec3::ZERO, Vec3::ZERO, false);
            }
            world.advance(TICK);
        }
        let ms = debut.elapsed().as_secs_f64() * 1000.0 / 600.0;
        (ms, world.velocity(caisses[0]).unwrap().z)
    };
    // Une passe à vide d'abord, pour chauffer caches et allocateur.
    let _ = mesurer(0);
    let (sans, _) = mesurer(0);
    let (arretee, _) = mesurer(1);
    let (en_marche, vz) = mesurer(2);
    let (temoin, vt) = mesurer(3);
    println!(
        "T-968 coût, 50 caisses éveillées, ms par tick de 3 sous-pas : au repos sans surface {sans:.3} ; surface \
         arrêtée {arretee:.3} ({:+.1} %) ; surface en marche {en_marche:.3} ; témoin sans surface, caisses glissant à \
         la même vitesse {temoin:.3} ; en marche contre témoin {:+.1} %",
        (arretee / sans - 1.0) * 100.0,
        (en_marche / temoin - 1.0) * 100.0
    );
    assert!(vz < -1.5, "en marche, les caisses suivent : {vz}");
    assert!(vt < -1.5, "le témoin glisse : {vt}");
}

const SANS_SOL: Handle = Handle {
    index: 5,
    generation: 1,
};

/// La surface d'un corps dont le premier collider est `ground_free` : immobile, à la commande 1 sans effet.
fn sans_sol() -> MovingSurfaceSpec {
    MovingSurfaceSpec {
        ground_free: true,
        ..surface(Quat::IDENTITY, Vec3::ZERO)
    }
}

/// Un sol fixe de 16 × 16 blocs à y = 0, et une caisse de 50 cm posée dessus, `ground_free` ou non, tournée de
/// `rotation`.
fn caisse_sur_sol(libre: bool, rotation: Quat) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    tapis(&mut world, BodyKind::Static, [8.0, 0.5, 8.0], 1000.0);
    let caisse = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.25, 0.0),
            rotation,
            &[boite([0.25; 3], 1000.0, matiere(1.0, CombineRule::Average))],
        )
        .expect("caisse");
    if libre {
        world
            .attach_moving_surfaces(SANS_SOL, &[caisse], &[sans_sol()])
            .expect("surface");
    }
    avancer(&mut world, 30);
    (world, caisse)
}

#[test]
fn t992_un_collider_sans_sol_traverse_le_monde_par_le_bas() {
    let (world, caisse) = caisse_sur_sol(true, Quat::IDENTITY);
    let y = world.pose(caisse).unwrap().translation.y;
    assert!(
        y < -2.0,
        "sans contact avec le sol par le bas, la caisse tombe : {y}"
    );
    // Le témoin, sans le drapeau, repose.
    let (world, caisse) = caisse_sur_sol(false, Quat::IDENTITY);
    let y = world.pose(caisse).unwrap().translation.y;
    assert!((y - 0.25).abs() < 0.02, "le témoin repose sur le sol : {y}");
}

#[test]
fn t992_un_corps_retourne_est_porte_par_ses_colliders() {
    // Le bas du corps est alors vers le haut du monde : la face qui touche le sol n'est plus « le bas », elle porte.
    let (world, caisse) = caisse_sur_sol(true, Quat::from_rotation_x(core::f32::consts::PI));
    let y = world.pose(caisse).unwrap().translation.y;
    assert!(
        (y - 0.25).abs() < 0.02,
        "retournée, la caisse repose sur son dessus : {y}"
    );
}

#[test]
fn t992_un_flanc_heurte_toujours() {
    let mut world = monde();
    tapis(&mut world, BodyKind::Static, [8.0, 0.5, 8.0], 1000.0);
    // Un mur fixe à x = 2, très profond : il barre aussi la chute.
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(2.5, -2.0, 0.0),
            Quat::IDENTITY,
            &[boite(
                [0.5, 6.0, 4.0],
                1000.0,
                matiere(0.0, CombineRule::Min),
            )],
        )
        .expect("mur");
    let caisse = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.25, 0.0),
            Quat::IDENTITY,
            &[boite([0.25; 3], 1000.0, matiere(0.0, CombineRule::Min))],
        )
        .expect("caisse");
    world
        .attach_moving_surfaces(SANS_SOL, &[caisse], &[sans_sol()])
        .expect("surface");
    // 125 kg à 4 blocs/s vers +X.
    world.apply_impulse(caisse, Vec3::new(500.0, 0.0, 0.0), Vec3::ZERO, false);
    avancer(&mut world, 40);
    let p = world.pose(caisse).unwrap().translation;
    assert!(
        p.x < 1.76 && p.x > 1.0,
        "la caisse bute sur le flanc du mur, face à x = 2 : {p:?}"
    );
}

#[test]
fn t992_ce_qui_est_pose_dessus_est_porte() {
    // La surface est fixe et sans sol : un corps dynamique posé dessus garde son contact.
    let mut world = monde();
    let belt = tapis(&mut world, BodyKind::Static, [8.0, 0.5, 8.0], 1000.0);
    world
        .attach_moving_surfaces(TAPIS, &[belt], &[sans_sol()])
        .expect("surface");
    let caisse = caisse(&mut world, 0.0, 0.0);
    avancer(&mut world, 30);
    let y = world.pose(caisse).unwrap().translation.y;
    assert!(
        (y - 0.25).abs() < 0.02,
        "la caisse repose sur la bande : {y}"
    );
}
