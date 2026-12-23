//! Tests du sillage des corps qui traînent (ADR-214 D8, CAP-90) : un véhicule dans le sillage d'un autre traîne moins, de
//! la réduction que la distance donne ; rien hors du cylindre, devant l'émetteur ou sous la vitesse minimale ; le plafond
//! garde les sillages les plus proches ; le sillage se coupe par sa réduction ; deux passes aux mêmes bits.

use ax_math::{Quat, Vec3};
use ax_model::dm::vehicle::{
    transmission_kind, AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc,
    SteeringDesc, TransmissionDesc, VehicleDesc, WakeDesc,
};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, CollisionGroups, ContactMaterial, Handle, PhysicsConfig,
    PhysicsWorld, Shape,
};

const TICK: f32 = 1.0 / 60.0;
/// La traînée des essais, `Cd·A` en m².
const CD_A: f32 = 10.0;
/// La vitesse des essais, en m/s, vers −Z : le sillage part donc vers +Z.
const VITESSE: f32 = 30.0;

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    world.set_gravity(Vec3::ZERO);
    world
}

fn sillage(longueur: f32, rayon: f32, reduction: f32) -> WakeDesc {
    WakeDesc {
        length: longueur,
        radius: rayon,
        reduction,
        downforce: 0.0,
    }
}

/// Un véhicule sans roue ni moteur, de traînée `CD_A`, et son sillage.
fn vehicule(wake: Option<WakeDesc>) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        surfaces: Vec::new(),
        foils: Vec::new(),
        envelopes: Vec::new(),
        thermals: Vec::new(),
        wake,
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
            drag_coefficient: CD_A,
            frontal_area: 1.0,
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

fn handle(rang: u32) -> Handle {
    Handle {
        index: rang,
        generation: 1,
    }
}

/// Un cube de 2 m de côté et de 100 kg en `position`, qui va à `vitesse` : le véhicule `rang` de son monde.
fn poser(
    world: &mut PhysicsWorld,
    rang: u32,
    wake: Option<WakeDesc>,
    position: Vec3,
    vitesse: Vec3,
) -> BodyId {
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            position,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [1.0, 1.0, 1.0],
                },
                density: 12.5,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("cube");
    world.attach_vehicle(
        handle(rang),
        &[corps],
        vehicule(wake),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    let masse = world.body_mass(corps).expect("corps");
    world.apply_impulse(corps, vitesse * masse, Vec3::ZERO, false);
    corps
}

fn va() -> Vec3 {
    Vec3::new(0.0, 0.0, -VITESSE)
}

/// La réduction rapportée du véhicule `rang`, si le rapport le dit.
fn reduction(world: &PhysicsWorld, rang: u32) -> Option<f32> {
    world
        .wake_reports()
        .iter()
        .find(|report| report.handle == handle(rang))
        .map(|report| report.reduction)
}

/// Le ralentissement d'un corps sur un tick, en m/s.
fn ralentissement(world: &mut PhysicsWorld, corps: BodyId) -> f32 {
    let avant = world.velocity(corps).expect("corps").z;
    world.advance(TICK);
    world.velocity(corps).expect("corps").z - avant
}

#[test]
fn adr214_d8_un_vehicule_dans_le_sillage_traine_moins_de_la_reduction_que_la_distance_donne() {
    // Sillage de 20 blocs, 3 de rayon, 0,4 à son départ : à 5 blocs derrière, 0,4 · (1 − 5/20) = 0,3.
    let mut world = monde();
    poser(
        &mut world,
        1,
        Some(sillage(20.0, 3.0, 0.4)),
        Vec3::ZERO,
        va(),
    );
    let suiveur = poser(&mut world, 2, None, Vec3::new(0.0, 0.0, 5.0), va());
    let mut seul = monde();
    let temoin = poser(&mut seul, 2, None, Vec3::new(0.0, 0.0, 5.0), va());
    let dans = ralentissement(&mut world, suiveur);
    let hors = ralentissement(&mut seul, temoin);
    let lu = reduction(&world, 2).expect("le suiveur est rapporté");
    println!("sillage : réduction lue {lu:.4}, ralentissement {dans:.5} contre {hors:.5} seul");
    assert!(
        (lu - 0.3).abs() < 0.01,
        "0,4 · (1 − 5/20) à 5 blocs derrière : {lu}"
    );
    // Le corps va vers −Z : la traînée augmente sa vitesse en z, d'autant moins qu'il est dans le sillage.
    assert!(
        dans < hors,
        "moins de freinage : {dans} contre {hors} (positifs, le corps va vers −Z)"
    );
    let rapport = dans / hors;
    assert!(
        (rapport - (1.0 - lu)).abs() < 0.03,
        "le freinage vaut (1 − r) fois celui du corps seul : {rapport} contre {}",
        1.0 - lu
    );
    // Le meneur lui-même n'est dans aucun sillage.
    assert_eq!(reduction(&world, 1), Some(0.0));
}

#[test]
fn adr214_d8_rien_hors_du_cylindre_devant_l_emetteur_ou_sous_la_vitesse_minimale() {
    let mut world = monde();
    poser(
        &mut world,
        1,
        Some(sillage(20.0, 3.0, 0.4)),
        Vec3::ZERO,
        va(),
    );
    // Trop sur le côté : le rayon est de 3 blocs.
    poser(&mut world, 2, None, Vec3::new(5.0, 0.0, 5.0), va());
    // Devant l'émetteur : le sillage part derrière.
    poser(&mut world, 3, None, Vec3::new(0.0, 0.0, -8.0), va());
    // Au-delà de la longueur.
    poser(&mut world, 4, None, Vec3::new(0.0, 0.0, 25.0), va());
    world.advance(TICK);
    for rang in [2, 3, 4] {
        assert_eq!(reduction(&world, rang), Some(0.0), "le véhicule {rang}");
    }
    // Un émetteur qui va à moins de 1 m/s relativement à l'air ne laisse pas de sillage.
    let mut lent = monde();
    poser(
        &mut lent,
        1,
        Some(sillage(20.0, 3.0, 0.4)),
        Vec3::ZERO,
        Vec3::new(0.0, 0.0, -0.5),
    );
    poser(&mut lent, 2, None, Vec3::new(0.0, 0.0, 5.0), Vec3::ZERO);
    lent.advance(TICK);
    assert_eq!(reduction(&lent, 2), Some(0.0), "sous la vitesse minimale");
}

#[test]
fn adr214_d8_une_reduction_nulle_coupe_le_sillage_et_sans_declaration_il_est_celui_de_l_emprise() {
    let mut coupe = monde();
    poser(
        &mut coupe,
        1,
        Some(sillage(20.0, 3.0, 0.0)),
        Vec3::ZERO,
        va(),
    );
    poser(&mut coupe, 2, None, Vec3::new(0.0, 0.0, 5.0), va());
    coupe.advance(TICK);
    assert_eq!(reduction(&coupe, 2), Some(0.0), "la definition le coupe");
    // Sans déclaration : un cube de 2 blocs laisse, tiré de son emprise, 6 blocs de long et √(4/π) de rayon, réduits de
    // 0,3 à son départ ; à 2,5 blocs derrière : 0,3 · (1 − 2,5/6).
    let mut defaut = monde();
    poser(&mut defaut, 1, None, Vec3::ZERO, va());
    poser(&mut defaut, 2, None, Vec3::new(0.0, 0.0, 2.5), va());
    defaut.advance(TICK);
    let lu = reduction(&defaut, 2).expect("rapporté");
    let attendu = WakeDesc::DEFAULT_REDUCTION * (1.0 - 2.5 / 6.0);
    assert!((lu - attendu).abs() < 0.02, "{lu} contre {attendu}");
}

#[test]
fn adr214_d8_le_plafond_garde_les_sillages_les_plus_proches() {
    // Trois meneurs en file, chacun à 0,5 de réduction à son départ, de 40 blocs.
    let construire = |plafond: usize| {
        let mut world = monde();
        world.set_wake_max_per_body(plafond);
        for (rang, z) in [(1, -12.0), (2, -8.0), (3, -4.0)] {
            poser(
                &mut world,
                rang,
                Some(sillage(40.0, 3.0, 0.5)),
                Vec3::new(0.0, 0.0, z),
                va(),
            );
        }
        poser(&mut world, 4, None, Vec3::ZERO, va());
        world.advance(TICK);
        world
    };
    // À 4, 8 et 12 blocs : 0,5·0,9 = 0,45 ; 0,5·0,8 = 0,4 ; 0,5·0,7 = 0,35.
    let un = reduction(&construire(1), 4).expect("rapporté");
    let deux = reduction(&construire(2), 4).expect("rapporté");
    let trois = reduction(&construire(3), 4).expect("rapporté");
    assert!((un - 0.45).abs() < 0.03, "le plus proche seul : {un}");
    let attendu = 1.0 - (1.0 - 0.45) * (1.0 - 0.4);
    assert!(
        (deux - attendu).abs() < 0.03,
        "les deux plus proches : {deux} contre {attendu}"
    );
    let attendu = 1.0 - (1.0 - 0.45) * (1.0 - 0.4) * (1.0 - 0.35);
    assert!(
        (trois - attendu).abs() < 0.03,
        "les trois : {trois} contre {attendu}"
    );
    assert!(
        un < deux && deux < trois,
        "chaque sillage de plus réduit davantage"
    );
}

#[test]
fn adr214_d8_deux_passes_aux_memes_bits_quel_que_soit_l_ordre_des_meneurs() {
    let passe = |ordre: [u32; 3]| {
        let mut world = monde();
        for rang in ordre {
            let z = -4.0 * f32::from(u8::try_from(rang).expect("petit"));
            poser(
                &mut world,
                rang,
                Some(sillage(40.0, 3.0, 0.5)),
                Vec3::new(0.0, 0.0, z),
                va(),
            );
        }
        let suiveur = poser(&mut world, 9, None, Vec3::new(0.0, 0.0, 2.0), va());
        for _ in 0..30 {
            world.advance(TICK);
        }
        (
            world
                .velocity(suiveur)
                .expect("corps")
                .to_array()
                .map(f32::to_bits),
            reduction(&world, 9).expect("rapporté").to_bits(),
        )
    };
    let premiere = passe([1, 2, 3]);
    assert_eq!(passe([1, 2, 3]), premiere, "deux passes identiques");
    // Les meneurs ne sont pas attachés dans le même ordre : les mêmes distances, donc la même réduction ; le corps du
    // suiveur ne dépend que de ce qu'il lit.
    let permutee = passe([3, 1, 2]);
    assert_eq!(permutee.1, premiere.1, "même réduction à l'octet près");
}
