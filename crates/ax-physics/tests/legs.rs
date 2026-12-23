//! T-373 — un marcheur au natif (ADR-219, tranche 2, amendement A144) : soutien au pied, cycle, placement, refus
//! d'un appui, virage. Le corps est une boîte ; ses pattes ne sont qu'un soutien par rayon (Q1).

use ax_math::{Quat, Vec3};
use ax_model::dm::vehicle::{
    AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc, GaitDesc, LegDesc,
    LegsBalance, LegsDesc, SteeringDesc, TransmissionDesc, VehicleDesc, VehicleInput, MAX_LEGS,
    NO_STORE,
};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, CollisionGroups, ContactMaterial, Handle, LegMount, LegsError,
    PhysicsConfig, PhysicsWorld, Shape,
};
use ax_vehicle::legs::FootholdRefusal;

const TICK: f32 = 1.0 / 60.0;
const ASSEMBLY: Handle = Handle {
    index: 1,
    generation: 1,
};
const MASSE: f32 = 200.0;
const DEMI: [f32; 3] = [0.4, 0.15, 0.6];
/// La hauteur du centre du corps au-dessus du sol, pieds posés : celle du modèle.
const HAUTEUR: f32 = 0.8;
const MARCHE: f32 = 1.0;
const TROT: f32 = 2.5;
const LACET: f32 = 0.5;
/// L'accélérateur d'une marche à 95 % de sa vitesse maximale : sous la bascule vers le trot.
const PAS: f32 = 0.95 * MARCHE / TROT;

fn monde() -> PhysicsWorld {
    PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"))
}

fn collider(half_extents: [f32; 3], density: f32, friction: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid { half_extents },
        density,
        material: ContactMaterial {
            friction,
            ..ContactMaterial::default()
        },
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Une dalle fixe de dessus à `y`, de `z0` à `z1`, large de 20 blocs.
fn dalle(world: &mut PhysicsWorld, z0: f32, z1: f32, y: f32, friction: f32) {
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, y - 0.5, 0.5 * (z0 + z1)),
            Quat::IDENTITY,
            &[collider([10.0, 0.5, 0.5 * (z1 - z0)], 1000.0, friction)],
        )
        .expect("dalle");
}

fn phases(valeurs: [f32; 4]) -> [f32; MAX_LEGS] {
    let mut p = [0.0; MAX_LEGS];
    p[..4].copy_from_slice(&valeurs);
    p
}

fn pattes(edge_walk: bool) -> LegsDesc {
    let patte = LegDesc {
        nodes: Vec::new(),
        bend: [0.0, 0.0, 1.0],
        stance: [0.0, 0.0],
        step_height: 0.6,
    };
    LegsDesc {
        legs: vec![patte; 4],
        gaits: vec![
            GaitDesc {
                max_speed: TROT,
                period: 0.6,
                duty: 0.5,
                lift: 0.15,
                phase: phases([0.0, 0.5, 0.5, 0.0]),
            },
            GaitDesc {
                max_speed: MARCHE,
                period: 1.0,
                duty: 0.75,
                lift: 0.15,
                phase: phases([0.0, 0.5, 0.75, 0.25]),
            },
        ],
        support_stiffness: 30.0,
        support_damping: 2.0 * 30.0f32.sqrt(),
        max_turn_rate: LACET,
        edge_walk,
        balance: None,
        ..options()
    }
}

/// Les réglages de la tranche 6, tous éteints : ni attitude selon la pente, ni relèvement, ni course de hauteur, ni borne
/// de force, ni réserve.
fn options() -> LegsDesc {
    LegsDesc {
        legs: Vec::new(),
        gaits: Vec::new(),
        support_stiffness: 30.0,
        support_damping: 2.0 * 30.0f32.sqrt(),
        max_turn_rate: LACET,
        edge_walk: false,
        balance: None,
        slope_attitude: false,
        get_up: false,
        height_range: 0.0,
        max_force: 0.0,
        speed_scale: 1.0,
        store: NO_STORE,
        consumption: Vec::new(),
    }
}

fn description(legs: Option<LegsDesc>) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs,
        foils: Vec::new(),
        envelopes: Vec::new(),
        engine: EngineDesc {
            idle_rpm: 800.0,
            max_rpm: 7000.0,
            inertia: 0.3,
            braking_torque: 25.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: 0,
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
        surfaces: Vec::new(),
    }
}

/// Les hanches, `(x, z)` : avant gauche, avant droite, arrière gauche, arrière droite (-Z avant).
const HANCHES: [(f32, f32); 4] = [(-0.35, -0.5), (0.35, -0.5), (-0.35, 0.5), (0.35, 0.5)];

/// La chaîne d'une patte au repos, au repère du corps : hanche, genou plié vers l'arrière, pied au sol.
fn chaine(x: f32, z: f32) -> Vec<Vec3> {
    let genou = (0.45f32 * 0.45 - 0.35 * 0.35).sqrt();
    vec![
        Vec3::new(x, -0.1, z),
        Vec3::new(x, -0.45, z + genou),
        Vec3::new(x, -HAUTEUR, z),
    ]
}

fn marcheur(world: &mut PhysicsWorld, position: Vec3, legs: LegsDesc) -> BodyId {
    Marcheur::quadrupede(legs).poser(world, position)
}

/// Un marcheur à monter : ses pattes, son équilibre, ses hanches, et s'il porte des colliders de pattes.
struct Marcheur {
    legs: LegsDesc,
    balance: Option<LegsBalance>,
    hanches: Vec<(f32, f32)>,
    colliders: bool,
    rotation: Quat,
}

/// Le rayon des colliders de pattes.
const RAYON_PATTE: f32 = 0.05;

impl Marcheur {
    fn quadrupede(legs: LegsDesc) -> Self {
        Self {
            legs,
            balance: None,
            hanches: HANCHES.to_vec(),
            colliders: false,
            rotation: Quat::IDENTITY,
        }
    }

    fn poser(self, world: &mut PhysicsWorld, position: Vec3) -> BodyId {
        let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
        let mut colliders = vec![collider(DEMI, MASSE / volume, 0.5)];
        let chaines: Vec<Vec<Vec3>> = self.hanches.iter().map(|&(x, z)| chaine(x, z)).collect();
        let mut rangs = Vec::new();
        for joints in &chaines {
            let mut patte = Vec::new();
            if self.colliders {
                for segment in joints.windows(2) {
                    let longueur = (segment[1] - segment[0]).length();
                    patte.push(Some(colliders.len()));
                    colliders.push(BodyCollider {
                        shape: Shape::Capsule {
                            half_height: 0.5 * longueur,
                            radius: RAYON_PATTE,
                        },
                        density: 1000.0,
                        material: ContactMaterial::default(),
                        translation: (segment[0] + segment[1]) * 0.5,
                        rotation: Quat::IDENTITY,
                    });
                }
            }
            rangs.push(patte);
        }
        let corps = world
            .add_assembly(BodyKind::Dynamic, position, self.rotation, &colliders)
            .expect("corps");
        let mut legs = self.legs;
        legs.balance = self.balance;
        let mut desc = description(Some(legs));
        if desc.legs.as_ref().is_some_and(|l| l.store != NO_STORE) {
            desc.energy.capacities[0] = 10.0;
        }
        world.attach_vehicle(
            ASSEMBLY,
            &[corps],
            desc,
            &[],
            &[],
            &[],
            CollisionGroups::ALL,
        );
        let montures: Vec<LegMount> = chaines
            .into_iter()
            .zip(rangs)
            .map(|(joints, colliders)| LegMount {
                body: 0,
                joints,
                colliders,
            })
            .collect();
        world
            .attach_legs(ASSEMBLY, &[corps], &montures)
            .expect("pattes montées");
        corps
    }
}

fn equilibre() -> LegsBalance {
    LegsBalance {
        response: 10.0,
        damping: 1.0,
        max_torque: 20_000.0,
        fall_angle: 0.9,
        assist: 1.0,
    }
}

/// L'inclinaison du corps : l'angle de son haut à la verticale.
fn inclinaison(rotation: Quat) -> f32 {
    (rotation * Vec3::Y).y.clamp(-1.0, 1.0).acos()
}

fn avancer(world: &mut PhysicsWorld, secondes: f32) {
    for _ in 0..(secondes / TICK).round() as u32 {
        world.advance(TICK);
    }
}

fn conduire(world: &mut PhysicsWorld, throttle: f32, steer: f32) {
    let e = VehicleInput {
        throttle,
        steer,
        ..VehicleInput::NONE
    };
    assert_eq!(world.set_vehicle_input(ASSEMBLY, &e, true), Some(false));
}

/// Le cap du corps, en radians, positif vers la gauche (autour de +Y).
fn cap(rotation: Quat) -> f32 {
    let avant = rotation * Vec3::NEG_Z;
    (-avant.x).atan2(-avant.z)
}

#[test]
fn t373_debout_sans_derive_ni_tremblement() {
    let mut world = monde();
    dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
    let corps = marcheur(
        &mut world,
        Vec3::new(0.0, HAUTEUR + 0.05, 0.0),
        pattes(false),
    );
    avancer(&mut world, 3.0);
    let a = world.pose(corps).expect("pose").translation;
    assert!((a.y - HAUTEUR).abs() < 0.02, "hauteur {}", a.y);
    assert!(a.x.abs() < 0.01 && a.z.abs() < 0.01, "dérive {a:?}");
    let pattes = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    assert!(
        pattes.feet.iter().all(|f| f.stance && f.on_ground),
        "{pattes:?}"
    );
    avancer(&mut world, 5.0);
    let b = world.pose(corps).expect("pose").translation;
    assert!((a - b).length() < 0.005, "{a:?} -> {b:?}");
    let v = world.velocity(corps).expect("vitesse");
    assert!(v.length() < 0.01, "tremble à {v:?}");
}

/// Le déplacement moyen le long de -Z entre 3 et 8 s, à l'accélérateur `throttle`.
fn vitesse_de_marche(throttle: f32, friction: f32) -> (f32, f32, Option<usize>) {
    let mut world = monde();
    dalle(&mut world, -40.0, 10.0, 0.0, friction);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    conduire(&mut world, throttle, 0.0);
    avancer(&mut world, 2.5);
    let a = world.pose(corps).expect("pose").translation;
    let mut plus_bas = f32::MAX;
    for _ in 0..(5.0 / TICK) as u32 {
        world.advance(TICK);
        plus_bas = plus_bas.min(world.pose(corps).expect("pose").translation.y);
    }
    let b = world.pose(corps).expect("pose").translation;
    assert!(b.x.abs() < 0.3, "écart latéral {b:?}");
    assert!(plus_bas > 0.6, "le corps s'est affaissé à {plus_bas}");
    let allure = world.vehicle_legs(ASSEMBLY).expect("marcheur").gait;
    ((a.z - b.z) / 5.0, plus_bas, allure)
}

#[test]
fn t373_il_marche_a_la_vitesse_demandee() {
    let (v, _, allure) = vitesse_de_marche(PAS, 0.8);
    assert!(
        (v - 0.95 * MARCHE).abs() < 0.15 * MARCHE,
        "marche à {v} m/s"
    );
    assert_eq!(allure, Some(1), "la marche");
}

#[test]
fn t373_l_allure_suit_la_vitesse_demandee() {
    let mut world = monde();
    dalle(&mut world, -40.0, 10.0, 0.0, 0.8);
    marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    assert_eq!(
        world.vehicle_legs(ASSEMBLY).expect("marcheur").gait,
        Some(1)
    );
    assert!(world.vehicle_legs(ASSEMBLY).expect("marcheur").resting);
    conduire(&mut world, 1.0, 0.0);
    avancer(&mut world, 0.1);
    let pattes = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    assert_eq!(pattes.gait, Some(0), "le trot");
    assert!(!pattes.resting);
}

#[test]
fn t373_sur_la_glace_il_patine() {
    let mut world = monde();
    dalle(&mut world, -40.0, 10.0, 0.0, 0.02);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 0.0);
    avancer(&mut world, 1.0);
    let v = -world.velocity(corps).expect("vitesse").z;
    assert!(v < 0.4, "sur la glace, {v} m/s après 1 s");
    assert!(v > 0.0, "il avance un peu");
}

#[test]
fn t373_il_tourne_a_droite() {
    let mut world = monde();
    dalle(&mut world, -40.0, 40.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 1.0);
    avancer(&mut world, 1.0);
    let a = cap(world.pose(corps).expect("pose").rotation);
    avancer(&mut world, 3.0);
    let b = cap(world.pose(corps).expect("pose").rotation);
    let lacet = (b - a) / 3.0;
    assert!(
        (lacet + LACET).abs() < 0.25 * LACET,
        "lacet {lacet} rad/s, à droite"
    );
}

#[test]
fn t373_au_bord_du_vide_il_refuse_le_pas_et_s_arrete() {
    let mut world = monde();
    // Le sol finit à z = -2 ; le vide devant.
    dalle(&mut world, -2.0, 10.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 0.0);
    let mut refus = false;
    for _ in 0..(10.0 / TICK) as u32 {
        world.advance(TICK);
        let p = world.pose(corps).expect("pose").translation;
        assert!(p.y > 0.6, "il est tombé : {p:?}");
        refus |= world
            .vehicle_legs(ASSEMBLY)
            .expect("marcheur")
            .feet
            .iter()
            .any(|f| f.refused == Some(FootholdRefusal::NoGround));
    }
    assert!(refus, "un pas refusé, nommé");
    let p = world.pose(corps).expect("pose").translation;
    assert!(p.z > -2.0, "arrêté avant le bord : {p:?}");
}

#[test]
fn t373_avec_edge_walk_il_tombe() {
    let mut world = monde();
    dalle(&mut world, -2.0, 10.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(true));
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 0.0);
    avancer(&mut world, 10.0);
    let p = world.pose(corps).expect("pose").translation;
    assert!(p.y < 0.0, "le témoin tombe : {p:?}");
}

#[test]
fn t373_il_monte_une_marche_d_un_demi_bloc() {
    let mut world = monde();
    dalle(&mut world, -1.5, 10.0, 0.0, 0.8);
    dalle(&mut world, -30.0, -1.5, 0.5, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 0.0);
    avancer(&mut world, 8.0);
    let p = world.pose(corps).expect("pose").translation;
    assert!(p.z < -4.0, "il a passé la marche : {p:?}");
    assert!(
        (p.y - (HAUTEUR + 0.5)).abs() < 0.1,
        "posé sur la marche : {p:?}"
    );
}

#[test]
fn t373_memes_bits_d_une_course_a_l_autre() {
    let course = || {
        let mut world = monde();
        dalle(&mut world, -40.0, 40.0, 0.0, 0.8);
        let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
        avancer(&mut world, 0.5);
        conduire(&mut world, 0.7, 0.4);
        avancer(&mut world, 4.0);
        let p = world.pose(corps).expect("pose");
        let pieds: Vec<[f32; 3]> = world
            .vehicle_legs(ASSEMBLY)
            .expect("marcheur")
            .feet
            .iter()
            .map(|f| f.foot.to_array())
            .collect();
        (p.translation.to_array(), p.rotation.to_array(), pieds)
    };
    let a = course();
    let b = course();
    assert_eq!(format!("{:?}", a).as_bytes(), format!("{:?}", b).as_bytes());
    let bits = |v: &[f32]| v.iter().map(|x| x.to_bits()).collect::<Vec<_>>();
    assert_eq!(bits(&a.0), bits(&b.0));
    assert_eq!(bits(&a.1), bits(&b.1));
}

#[test]
fn t373_refus_nommes_au_montage() {
    let mut world = monde();
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 2.0, 0.0),
            Quat::IDENTITY,
            &[collider(DEMI, MASSE / volume, 0.5)],
        )
        .expect("corps");
    let une = |joints| LegMount {
        body: 0,
        joints,
        colliders: Vec::new(),
    };
    assert_eq!(
        world.attach_legs(ASSEMBLY, &[corps], &[une(chaine(0.0, 0.0))]),
        Err(LegsError::NotAVehicle)
    );
    world.attach_vehicle(
        ASSEMBLY,
        &[corps],
        description(Some(pattes(false))),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    assert_eq!(
        world.attach_legs(ASSEMBLY, &[corps], &[une(chaine(0.0, 0.0))]),
        Err(LegsError::MountCount)
    );
    let mut montures: Vec<LegMount> = HANCHES.iter().map(|&(x, z)| une(chaine(x, z))).collect();
    montures[2].joints[1] = montures[2].joints[0];
    assert_eq!(
        world.attach_legs(ASSEMBLY, &[corps], &montures),
        Err(LegsError::Chain {
            leg: 2,
            error: ax_vehicle::legs::ChainError::ZeroLength
        })
    );
    montures[2].body = 3;
    assert_eq!(
        world.attach_legs(ASSEMBLY, &[corps], &montures),
        Err(LegsError::Body { leg: 2 })
    );
}

// ---------------------------------------------------------------------------------------------------------------
// T-374 : l'équilibre à moins de trois appuis (D4)
// ---------------------------------------------------------------------------------------------------------------

/// La vitesse moyenne le long de -Z entre 3 et 8 s, la plus forte inclinaison sur ce temps, et l'écart de côté rapporté à
/// l'avance.
fn course_equilibree(m: Marcheur, throttle: f32) -> (f32, f32, f32) {
    let mut world = monde();
    dalle(&mut world, -60.0, 10.0, 0.0, 0.8);
    let corps = m.poser(&mut world, Vec3::new(0.0, HAUTEUR, 0.0));
    avancer(&mut world, 0.5);
    conduire(&mut world, throttle, 0.0);
    let mut pire: f32 = 0.0;
    let mut debut = Vec3::ZERO;
    for i in 0..(7.5 / TICK) as u32 {
        world.advance(TICK);
        let pose = world.pose(corps).expect("pose");
        if i + 1 >= (2.5 / TICK) as u32 {
            pire = pire.max(inclinaison(pose.rotation));
        }
        if i + 1 == (2.5 / TICK) as u32 {
            debut = pose.translation;
        }
    }
    let fin = world.pose(corps).expect("pose").translation;
    let ecart = (fin.x - debut.x).abs() / (debut.z - fin.z).abs().max(0.5);
    ((debut.z - fin.z) / 5.0, pire, ecart)
}

#[test]
fn t374_au_trot_l_equilibre_le_tient() {
    let mut m = Marcheur::quadrupede(pattes(false));
    m.balance = Some(equilibre());
    let (v, pire, ecart) = course_equilibree(m, 1.0);
    assert!(pire < 0.25, "inclinaison {pire}");
    assert!(ecart < 0.1, "il trotte en arc : {ecart}");
    assert!((v - TROT).abs() < 0.2 * TROT, "trot à {v} m/s");
}

#[test]
fn t374_au_trot_sans_equilibre_il_roule_temoin() {
    let (_, sans, _) = course_equilibree(Marcheur::quadrupede(pattes(false)), 1.0);
    let mut m = Marcheur::quadrupede(pattes(false));
    m.balance = Some(equilibre());
    let (_, avec, _) = course_equilibree(m, 1.0);
    assert!(
        sans > 0.3 && sans > 1.5 * avec,
        "le témoin roule : {sans} sans équilibre, {avec} avec"
    );
}

/// Un bipède : deux hanches côte à côte, une allure à phases opposées.
fn bipede(balance: Option<LegsBalance>) -> Marcheur {
    let patte = LegDesc {
        nodes: Vec::new(),
        bend: [0.0, 0.0, 1.0],
        stance: [0.0, 0.0],
        step_height: 0.4,
    };
    let legs = LegsDesc {
        legs: vec![patte; 2],
        gaits: vec![GaitDesc {
            max_speed: 0.8,
            period: 0.8,
            duty: 0.6,
            lift: 0.1,
            phase: phases([0.0, 0.5, 0.0, 0.0]),
        }],
        support_stiffness: 30.0,
        support_damping: 2.0 * 30.0f32.sqrt(),
        max_turn_rate: LACET,
        edge_walk: false,
        balance: None,
        ..options()
    };
    Marcheur {
        legs,
        balance,
        hanches: vec![(-0.2, 0.0), (0.2, 0.0)],
        colliders: false,
        rotation: Quat::from_rotation_x(0.05),
    }
}

#[test]
fn t374_un_bipede_tient_debout_par_son_equilibre_et_bascule_sans() {
    for (balance, tient) in [(Some(equilibre()), true), (None, false)] {
        let mut world = monde();
        dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
        let corps = bipede(balance).poser(&mut world, Vec3::new(0.0, HAUTEUR, 0.0));
        avancer(&mut world, 10.0);
        let pose = world.pose(corps).expect("pose");
        let penche = inclinaison(pose.rotation);
        if tient {
            assert!(penche < 0.02, "debout : {penche}");
            assert!((pose.translation.y - HAUTEUR).abs() < 0.03, "{pose:?}");
        } else {
            assert!(penche > 0.5, "le témoin bascule : {penche}");
        }
    }
}

#[test]
fn t374_un_bipede_marche_par_son_equilibre() {
    let (v, pire, ecart) = course_equilibree(bipede(Some(equilibre())), 0.9);
    assert!(ecart < 0.1, "il marche en arc : {ecart}");
    assert!(pire < 0.3, "inclinaison {pire}");
    assert!(v > 0.5 * 0.9 * 0.8, "marche à {v} m/s");
}

// ---------------------------------------------------------------------------------------------------------------
// T-381 : les colliders des pattes (D6)
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t381_les_colliders_des_pattes_n_ajoutent_ni_masse_ni_appui() {
    let mut hauteurs = Vec::new();
    for colliders in [false, true] {
        let mut world = monde();
        dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
        let mut m = Marcheur::quadrupede(pattes(false));
        m.colliders = colliders;
        let corps = m.poser(&mut world, Vec3::new(0.0, HAUTEUR, 0.0));
        // La masse que le corps avait, capsules comprises : leurs densités tombent à zéro, les autres colliders reprennent
        // leur part (comme la masse déclarée d'une definition, répartie sur tous ses colliders).
        let capsules: f32 = chaine(0.0, 0.0)
            .windows(2)
            .map(|s| {
                let h = (s[1] - s[0]).length();
                1000.0
                    * std::f32::consts::PI
                    * RAYON_PATTE
                    * RAYON_PATTE
                    * (h + 4.0 / 3.0 * RAYON_PATTE)
            })
            .sum::<f32>()
            * 4.0;
        let attendue = if colliders { MASSE + capsules } else { MASSE };
        let masse = world.body_mass(corps).expect("masse");
        assert!(
            (masse - attendue).abs() < 1.0e-2 * attendue,
            "{masse} contre {attendue}"
        );
        avancer(&mut world, 4.0);
        hauteurs.push(world.pose(corps).expect("pose").translation);
    }
    assert!(
        (hauteurs[0] - hauteurs[1]).length() < 0.005,
        "le pied porte par son collider : {hauteurs:?}"
    );
}

#[test]
fn t381_une_patte_arrete_une_caisse() {
    let mut fins = Vec::new();
    for colliders in [true, false] {
        let mut world = monde();
        dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
        let mut m = Marcheur::quadrupede(pattes(false));
        m.colliders = colliders;
        m.poser(&mut world, Vec3::new(0.0, HAUTEUR, 0.0));
        avancer(&mut world, 0.5);
        // Une caisse lancée à 4 m/s vers la patte avant gauche, sous le corps.
        let depart = Vec3::new(-1.5, 0.32, -0.38);
        let caisse = world
            .add_assembly(
                BodyKind::Dynamic,
                depart,
                Quat::IDENTITY,
                &[collider([0.15, 0.15, 0.15], 200.0, 0.0)],
            )
            .expect("caisse");
        world.set_live_body(
            caisse,
            depart,
            Quat::IDENTITY,
            Vec3::new(4.0, 0.0, 0.0),
            Vec3::ZERO,
        );
        avancer(&mut world, 2.0);
        fins.push(world.pose(caisse).expect("pose").translation);
    }
    // Le témoin passe sous le corps ; avec ses colliders, la patte arrête la caisse ou la dévie.
    assert!(fins[1].x > 0.0, "le témoin passe : {:?}", fins[1]);
    assert!(
        fins[0].x < fins[1].x - 0.3,
        "la patte ne la touche pas : {fins:?}"
    );
}

// ---------------------------------------------------------------------------------------------------------------
// T-382 : sols en mouvement (D7), instantané et restauration (D8)
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t382_sur_un_pont_qui_avance_il_suit_sans_glisser() {
    let mut world = monde();
    let pont = world
        .add_assembly(
            BodyKind::Kinematic,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            &[collider([5.0, 0.5, 5.0], 1000.0, 0.8)],
        )
        .expect("pont");
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    let mut x = 0.0;
    let mut ecart_pieds: Option<f32> = None;
    for i in 0..240 {
        x += TICK;
        world.set_kinematic_pose(pont, Vec3::new(x, -0.5, 0.0), Quat::IDENTITY);
        world.advance(TICK);
        let pied = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet[0];
        if i == 120 {
            ecart_pieds = Some(pied.foot.x - x);
        }
        if i > 120 {
            let e = ecart_pieds.expect("lu");
            assert!(
                ((pied.foot.x - x) - e).abs() < 0.01,
                "le pied glisse sur le pont"
            );
        }
    }
    let p = world.pose(corps).expect("pose").translation;
    let v = world.velocity(corps).expect("vitesse");
    assert!(
        (v.x - 1.0).abs() < 0.02,
        "il va à la vitesse du pont : {v:?}"
    );
    assert!((p.x - x).abs() < 0.3, "il suit le pont : {p:?} contre {x}");
}

#[test]
fn t382_instantane_puis_restauration() {
    use ax_physics::state::{AssemblyState, LiveBody};
    let mut world = monde();
    dalle(&mut world, -60.0, 10.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 0.3);
    avancer(&mut world, 2.0);
    let (p, r, v, w) = world.live_body(corps).expect("corps");
    let etat = AssemblyState {
        bodies: vec![LiveBody {
            position: p.as_dvec3(),
            rotation: r,
            linvel: v,
            angvel: w,
        }],
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: world.vehicle_snapshot(ASSEMBLY),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
    };
    assert!(etat.vehicle.as_ref().is_some_and(|v| v.legs.is_some()));
    let relu = AssemblyState::decode(&etat.encode()).expect("relu");
    assert_eq!(relu, etat, "le bloc d'état garde les pattes");
    avancer(&mut world, 1.0);
    let a = (
        world.pose(corps).expect("pose"),
        world.vehicle_legs(ASSEMBLY).expect("marcheur"),
    );
    world.set_live_body(corps, p, r, v, w);
    assert!(world.restore_vehicle(ASSEMBLY, relu.vehicle.as_ref().expect("véhicule")));
    avancer(&mut world, 1.0);
    let b = (
        world.pose(corps).expect("pose"),
        world.vehicle_legs(ASSEMBLY).expect("marcheur"),
    );
    assert!(
        (a.0.translation - b.0.translation).length() < 1.0e-3,
        "{:?} contre {:?}",
        a.0,
        b.0
    );
    assert_eq!(a.1.gait, b.1.gait);
    for (x, y) in a.1.feet.iter().zip(&b.1.feet) {
        assert_eq!(x.stance, y.stance);
        assert!((x.foot - y.foot).length() < 1.0e-3);
    }
    // Un état d'un autre nombre de pattes ne se pose pas.
    let mut autre = relu.vehicle.expect("véhicule");
    autre.legs.as_mut().expect("pattes").feet.pop();
    assert!(!world.restore_vehicle(ASSEMBLY, &autre));
}

/// T-401 (ADR-219, tranche 5, A151) : un pied posé reste où il s'est posé, au départ de la marche, au pas, au trot et
/// aux changements d'allure ; le film des marcheurs le montrait sauter de 0,58 à 0,65 m en un tick.
#[test]
fn t401_un_pied_pose_ne_glisse_pas_au_pas_au_trot_ni_au_changement() {
    let mut world = monde();
    dalle(&mut world, -80.0, 10.0, 0.0, 0.8);
    let mut m = Marcheur::quadrupede(pattes(false));
    m.balance = Some(equilibre());
    m.poser(&mut world, Vec3::new(0.0, HAUTEUR, 0.0));
    avancer(&mut world, 0.5);
    let mut avant = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet;
    let mut pire: f32 = 0.0;
    let mut saut: f32 = 0.0;
    // Le pas, le trot, le retour au pas, l'arrêt depuis le pas ; puis le trot et l'arrêt depuis le trot (le film).
    for (gaz, secondes) in [
        (PAS, 3.0),
        (1.0, 3.0),
        (PAS, 3.0),
        (0.0, 2.0),
        (1.0, 3.0),
        (0.0, 2.0),
    ] {
        conduire(&mut world, gaz, 0.0);
        for _ in 0..(secondes / TICK) as u32 {
            world.advance(TICK);
            let pieds = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet;
            for (a, b) in avant.iter().zip(&pieds) {
                if a.stance && a.on_ground && b.stance && b.on_ground {
                    pire = pire.max((b.foot - a.foot).length());
                }
                saut = saut.max((b.foot - a.foot).length());
            }
            avant = pieds;
        }
    }
    assert!(pire < 1.0e-3, "un pied posé a glissé de {pire} m");
    // Ni posé ni en vol, un pied ne saute : en vol, mesuré à 0,093 m par tick au plus ; le saut était de 0,3 à 0,65 m.
    assert!(saut < 0.15, "un pied a sauté de {saut} m en un tick");
}

/// T-401, le parcours du film des marcheurs : pas, virage au pas, trot, arrêt depuis le trot, la marche déclarée
/// d'abord comme au quadrupède d'exemple. L'arrêt se joue à chaque tick d'un cycle de trot : le film a vu un pied posé
/// lâcher quand l'arrêt tombait à un moment du cycle que l'essai, arrêté ailleurs, ne voyait pas.
#[test]
fn t401_le_parcours_du_film_ne_fait_glisser_aucun_pied_pose() {
    let mut legs = pattes(false);
    legs.gaits.reverse();
    let cycle = (legs.gaits[1].period / TICK).round() as u32;
    for decalage in 0..cycle {
        let mut world = monde();
        dalle(&mut world, -80.0, 80.0, 0.0, 0.8);
        let mut m = Marcheur::quadrupede(legs.clone());
        m.balance = Some(equilibre());
        m.poser(&mut world, Vec3::new(0.0, HAUTEUR, 0.0));
        avancer(&mut world, 2.5);
        let mut avant = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet;
        let mut pire: f32 = 0.0;
        let trot = 3.5 + decalage as f32 * TICK;
        for (gaz, volant, secondes) in [
            (0.35, 0.0, 9.0),
            (0.35, 1.0, 4.0),
            (1.0, 0.0, trot),
            (0.0, 0.0, 1.5),
        ] {
            conduire(&mut world, gaz, volant);
            for _ in 0..(secondes / TICK).round() as u32 {
                world.advance(TICK);
                let pieds = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet;
                for (a, b) in avant.iter().zip(&pieds) {
                    if a.stance && a.on_ground && b.stance && b.on_ground {
                        pire = pire.max((b.foot - a.foot).length());
                    }
                }
                avant = pieds;
            }
        }
        assert!(
            pire < 1.0e-3,
            "arrêt {decalage} ticks plus tard : un pied posé a glissé de {pire} m"
        );
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Tranche 6 (ADR-219 D3, D4, D9) : la commande d'un marcheur, la hauteur, le pied imposé, l'énergie, l'assiette selon la
// pente, le relèvement, la force bornée.
// ---------------------------------------------------------------------------------------------------------------

use ax_physics::LegCommand;

/// La commande d'un quadrupède : pas de côté, hauteur, allure imposée et pieds imposés (au monde local).
fn commande(strafe: f32, height: f32, gait: Option<usize>, feet: [Option<Vec3>; 4]) -> LegCommand {
    LegCommand {
        strafe,
        height,
        gait,
        feet: feet.to_vec(),
        ..LegCommand::none(4)
    }
}

fn poser_commande(world: &mut PhysicsWorld, c: &LegCommand) {
    assert!(
        world.set_leg_command(ASSEMBLY, c).is_some(),
        "refusée : {c:?}"
    );
}

#[test]
fn t6_une_commande_refusee_ne_change_rien() {
    let mut world = monde();
    dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
    marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    // Une allure absente, une patte de trop, un point qui n'est pas fini : refusés.
    let bonne = commande(0.5, 0.0, Some(1), [None; 4]);
    poser_commande(&mut world, &bonne);
    assert!(world
        .set_leg_command(ASSEMBLY, &commande(0.0, 0.0, Some(2), [None; 4]))
        .is_none());
    assert!(world
        .set_leg_command(
            ASSEMBLY,
            &LegCommand {
                feet: vec![None; 5],
                ..bonne.clone()
            }
        )
        .is_none());
    assert!(world
        .set_leg_command(
            ASSEMBLY,
            &commande(0.0, 0.0, None, [Some(Vec3::NAN), None, None, None])
        )
        .is_none());
    // Une valeur hors bornes est ramenée, une valeur non finie compte pour zéro.
    poser_commande(&mut world, &commande(f32::NAN, 7.0, None, [None; 4]));
}

#[test]
fn t6_le_pas_de_cote_va_a_droite_a_la_vitesse_de_l_allure() {
    for (strafe, signe) in [(PAS, 1.0f32), (-PAS, -1.0)] {
        let mut world = monde();
        dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
        let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
        avancer(&mut world, 0.5);
        conduire(&mut world, 0.0, 0.0);
        poser_commande(&mut world, &commande(strafe, 0.0, None, [None; 4]));
        avancer(&mut world, 3.0);
        let a = world.pose(corps).expect("pose").translation;
        avancer(&mut world, 4.0);
        let b = world.pose(corps).expect("pose").translation;
        let v = signe * (b.x - a.x) / 4.0;
        assert!(
            (v - 0.95 * MARCHE).abs() < 0.2 * MARCHE,
            "pas de côté à {v} m/s (signe {signe})"
        );
        assert!(
            (b.z - a.z).abs() < 0.1 * (b.x - a.x).abs(),
            "il dérive en avant : {a:?} {b:?}"
        );
        assert!(b.y > 0.7, "le corps s'est affaissé : {b:?}");
    }
}

#[test]
fn t6_l_avance_et_le_virage_commandes_menent_un_marcheur_sans_conducteur_et_prennent_sa_place() {
    // Sans siège occupé, la commande seule mène : avance le long de l'avant (−Z), virage à droite négatif en cap.
    let mut world = monde();
    dalle(&mut world, -60.0, 60.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    let depart = world.pose(corps).expect("pose").translation;
    avancer(&mut world, 2.0);
    let repos = world.pose(corps).expect("pose").translation;
    assert!((repos - depart).length() < 0.02, "il marche sans commande");
    poser_commande(
        &mut world,
        &LegCommand {
            forward: Some(PAS),
            ..LegCommand::none(4)
        },
    );
    avancer(&mut world, 5.0);
    let a = world.pose(corps).expect("pose").translation;
    assert!(
        repos.z - a.z > 2.0 && (a.x - repos.x).abs() < 0.3,
        "il n'avance pas droit : {repos:?} -> {a:?}"
    );
    poser_commande(
        &mut world,
        &LegCommand {
            forward: Some(0.0),
            turn: Some(1.0),
            ..LegCommand::none(4)
        },
    );
    let cap0 = cap(world.pose(corps).expect("pose").rotation);
    avancer(&mut world, 2.0);
    let cap1 = cap(world.pose(corps).expect("pose").rotation);
    assert!(
        cap0 - cap1 > 0.3,
        "il ne tourne pas à droite : {cap0} -> {cap1}"
    );

    // Une avance commandée prend la place de celle du conducteur ; la sienne revient quand la commande la retire.
    let mut world = monde();
    dalle(&mut world, -60.0, 60.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    conduire(&mut world, 1.0, 0.0);
    poser_commande(
        &mut world,
        &LegCommand {
            forward: Some(0.0),
            ..LegCommand::none(4)
        },
    );
    let p = world.pose(corps).expect("pose").translation;
    avancer(&mut world, 3.0);
    let q = world.pose(corps).expect("pose").translation;
    assert!(
        (q - p).length() < 0.1,
        "le conducteur l'emporte : {p:?} -> {q:?}"
    );
    poser_commande(&mut world, &LegCommand::none(4));
    avancer(&mut world, 4.0);
    let r = world.pose(corps).expect("pose").translation;
    assert!(
        q.z - r.z > 1.0,
        "le conducteur ne mène plus : {q:?} -> {r:?}"
    );
}

#[test]
fn t6_la_hauteur_du_corps_suit_la_commande_dans_sa_course() {
    let mut legs = pattes(false);
    legs.height_range = 0.15;
    let mut world = monde();
    dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), legs);
    avancer(&mut world, 1.0);
    let repos = world.pose(corps).expect("pose").translation.y;
    for (cmd, attendu) in [(1.0, repos + 0.15), (-1.0, repos - 0.15), (0.0, repos)] {
        poser_commande(&mut world, &commande(0.0, cmd, None, [None; 4]));
        avancer(&mut world, 2.5);
        let y = world.pose(corps).expect("pose").translation.y;
        assert!((y - attendu).abs() < 0.03, "hauteur {y} contre {attendu}");
        assert!(
            (world.vehicle_legs(ASSEMBLY).expect("marcheur").height - (attendu - repos)).abs()
                < 1.0e-4
        );
    }
    // Une course nulle : la commande ne change rien.
    let mut world = monde();
    dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    poser_commande(&mut world, &commande(0.0, 1.0, None, [None; 4]));
    avancer(&mut world, 3.0);
    assert!((world.pose(corps).expect("pose").translation.y - repos).abs() < 0.03);
}

#[test]
fn t6_l_allure_imposee_tient_malgre_la_vitesse_demandee() {
    let mut world = monde();
    dalle(&mut world, -40.0, 10.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 0.5);
    // La marche (rang 1) imposée, l'accélérateur à fond : la vitesse demandée est celle de la marche, et le trot (rang 0)
    // n'est jamais pris.
    poser_commande(&mut world, &commande(0.0, 0.0, Some(1), [None; 4]));
    conduire(&mut world, 1.0, 0.0);
    for _ in 0..(4.0 / TICK) as u32 {
        world.advance(TICK);
        assert_eq!(
            world.vehicle_legs(ASSEMBLY).expect("marcheur").gait,
            Some(1)
        );
    }
    let v = -world.velocity(corps).expect("vitesse").z;
    assert!(v < 1.2 * MARCHE && v > 0.6 * MARCHE, "{v} m/s");
    // L'allure libre, le trot revient.
    poser_commande(&mut world, &commande(0.0, 0.0, None, [None; 4]));
    avancer(&mut world, 1.5);
    assert_eq!(
        world.vehicle_legs(ASSEMBLY).expect("marcheur").gait,
        Some(0)
    );
}

#[test]
fn t6_l_echelle_de_vitesse_et_la_borne_de_force_se_lisent_de_la_fiche() {
    let (plein, _, _) = vitesse_de_marche(PAS, 0.8);
    let mut moitie = pattes(false);
    moitie.speed_scale = 0.5;
    let mut world = monde();
    dalle(&mut world, -40.0, 10.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), moitie);
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 0.0);
    avancer(&mut world, 2.5);
    let a = world.pose(corps).expect("pose").translation;
    avancer(&mut world, 5.0);
    let b = world.pose(corps).expect("pose").translation;
    let v = (a.z - b.z) / 5.0;
    assert!((v - 0.5 * plein).abs() < 0.1 * plein, "{v} contre {plein}");
    // Une borne de force sous le poids d'un pied : il ne porte plus, le corps s'affaisse.
    let mut faible = pattes(false);
    faible.max_force = 0.3 * MASSE * 9.81 / 4.0;
    let mut world = monde();
    dalle(&mut world, -40.0, 10.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), faible);
    avancer(&mut world, 3.0);
    let y = world.pose(corps).expect("pose").translation.y;
    assert!(y < HAUTEUR - 0.2, "il devrait s'affaisser : {y}");
    // Une borne large ne change rien.
    let mut large = pattes(false);
    large.max_force = 1.0e6;
    let mut world = monde();
    dalle(&mut world, -40.0, 10.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), large);
    avancer(&mut world, 3.0);
    assert!((world.pose(corps).expect("pose").translation.y - HAUTEUR).abs() < 0.02);
}

#[test]
fn t6_un_pied_impose_va_a_son_point_et_y_porte_puis_revient() {
    let mut world = monde();
    dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    avancer(&mut world, 1.0);
    let pied0 = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet[0].foot;
    // Le pied avant gauche, 0,25 m en avant et 0,1 m vers l'extérieur, au sol.
    let but = pied0 + Vec3::new(-0.1, 0.0, -0.25);
    poser_commande(
        &mut world,
        &commande(0.0, 0.0, None, [Some(but), None, None, None]),
    );
    avancer(&mut world, 0.2);
    let en_route = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    assert!(
        !en_route.feet[0].stance && en_route.feet[0].led,
        "il est levé, mené"
    );
    assert!(!en_route.resting, "un pas imposé réveille le cycle");
    assert!(
        en_route.feet[1..].iter().all(|f| f.stance && f.on_ground),
        "les autres tiennent"
    );
    avancer(&mut world, 1.5);
    let la = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    let f = &la.feet[0];
    assert!(f.stance && f.on_ground && f.led, "posé et tenu : {f:?}");
    assert!(
        (f.foot - but).length() < 0.03,
        "{:?} contre {but:?}",
        f.foot
    );
    assert!(f.load > 0.0, "il porte");
    assert!(la.resting, "le marcheur se tient de nouveau");
    let y = world.pose(corps).expect("pose").translation.y;
    assert!((y - HAUTEUR).abs() < 0.03, "{y}");
    // Il y reste : rien ne bouge en 3 s.
    avancer(&mut world, 3.0);
    let encore = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet[0].foot;
    assert!((encore - but).length() < 0.005);
    // L'ordre retiré, il rentre à son point neutre et rend la main au cycle.
    poser_commande(&mut world, &commande(0.0, 0.0, None, [None; 4]));
    avancer(&mut world, 1.5);
    let fin = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    assert!(!fin.feet[0].led, "main rendue");
    assert!(fin.feet[0].stance && fin.feet[0].on_ground);
    assert!(
        (fin.feet[0].foot - pied0).length() < 0.06,
        "revenu : {:?} contre {pied0:?}",
        fin.feet[0].foot
    );
}

#[test]
fn t6_un_pied_impose_en_l_air_reste_leve_et_les_autres_tiennent() {
    let mut world = monde();
    dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
    let mut m = Marcheur::quadrupede(pattes(false));
    m.balance = Some(equilibre());
    let corps = m.poser(&mut world, Vec3::new(0.0, HAUTEUR, 0.0));
    avancer(&mut world, 1.0);
    let pied0 = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet[1].foot;
    let en_l_air = pied0 + Vec3::new(0.0, 0.3, -0.1);
    poser_commande(
        &mut world,
        &commande(0.0, 0.0, None, [None, Some(en_l_air), None, None]),
    );
    avancer(&mut world, 3.0);
    let pattes = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    let f = &pattes.feet[1];
    assert!(!f.stance && !f.on_ground && f.led, "levé : {f:?}");
    assert!((f.foot - en_l_air).length() < 0.03, "{:?}", f.foot);
    assert_eq!(f.load, 0.0);
    let pose = world.pose(corps).expect("pose");
    assert!(
        inclinaison(pose.rotation) < 0.2,
        "il tient sur trois pattes"
    );
    assert!(pose.translation.y > 0.6, "{:?}", pose.translation);
    // Le sol revient : l'ordre retiré, le pied se repose.
    poser_commande(&mut world, &commande(0.0, 0.0, None, [None; 4]));
    avancer(&mut world, 2.0);
    let f = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet[1];
    assert!(f.stance && f.on_ground && !f.led, "{f:?}");
}

/// Un marcheur dont la réserve se vide à `par_heure` unités par heure à pleine charge.
fn marcheur_a_reserve(par_heure: f32) -> LegsDesc {
    let mut legs = pattes(false);
    legs.store = 0;
    legs.consumption = vec![[0.0, 0.0], [1.0, par_heure]];
    legs
}

/// Ce que contient la première réserve du véhicule.
fn contenu(world: &PhysicsWorld) -> f32 {
    world
        .vehicle_snapshot(ASSEMBLY)
        .expect("état")
        .energy
        .stores[0] as f32
}

fn reserve(unites: f32) -> [f32; ax_model::dm::vehicle::MAX_STORES] {
    let mut stores = [0.0; ax_model::dm::vehicle::MAX_STORES];
    stores[0] = unites;
    stores
}

#[test]
fn t6_la_marche_vide_la_reserve_et_vide_il_se_tient_sans_avancer() {
    let mut world = monde();
    dalle(&mut world, -60.0, 10.0, 0.0, 0.8);
    // Pleine charge : 9000 unités par heure ; à l'effort de la marche (0,38), une unité par seconde : 2 unités, 2 s de marche.
    let corps = marcheur(
        &mut world,
        Vec3::new(0.0, HAUTEUR, 0.0),
        marcheur_a_reserve(9000.0),
    );
    assert!(world.set_vehicle_energy(ASSEMBLY, reserve(2.0)));
    avancer(&mut world, 0.5);
    conduire(&mut world, PAS, 0.0);
    avancer(&mut world, 1.0);
    let milieu = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    assert!(!milieu.exhausted && milieu.effort > 0.3, "{milieu:?}");
    let reste = contenu(&world);
    assert!(reste > 0.4 && reste < 1.4, "il reste {reste}");
    avancer(&mut world, 2.0);
    let vide = world.vehicle_legs(ASSEMBLY).expect("marcheur");
    assert!(vide.exhausted, "{vide:?}");
    assert_eq!(contenu(&world), 0.0);
    // Vide, il se tient : la commande n'avance plus rien, le corps garde sa hauteur.
    avancer(&mut world, 2.0);
    let a = world.pose(corps).expect("pose").translation;
    avancer(&mut world, 3.0);
    let b = world.pose(corps).expect("pose").translation;
    assert!((a - b).length() < 0.05, "il avance encore : {a:?} {b:?}");
    assert!((b.y - HAUTEUR).abs() < 0.03, "{b:?}");
    // Sans réserve déclarée, la marche ne coûte rien.
    let mut libre = monde();
    dalle(&mut libre, -60.0, 10.0, 0.0, 0.8);
    marcheur(&mut libre, Vec3::new(0.0, HAUTEUR, 0.0), pattes(false));
    conduire(&mut libre, PAS, 0.0);
    avancer(&mut libre, 3.0);
    assert!(!libre.vehicle_legs(ASSEMBLY).expect("marcheur").exhausted);
}

/// Une dalle d'une pente de `angle` radians qui monte vers l'avant (-Z), son dessus passant par l'origine.
fn rampe(world: &mut PhysicsWorld, angle: f32, friction: f32) {
    let rotation = Quat::from_rotation_x(angle);
    let normale = rotation * Vec3::Y;
    world
        .add_assembly(
            BodyKind::Static,
            -normale * 0.5,
            rotation,
            &[collider([10.0, 0.5, 30.0], 1000.0, friction)],
        )
        .expect("rampe");
}

/// L'angle que fait le haut du corps avec la verticale, et celui qu'il fait avec le plan de la rampe.
fn assiette_sur_pente(slope_attitude: bool, angle: f32) -> (f32, Vec3) {
    let mut legs = pattes(false);
    legs.slope_attitude = slope_attitude;
    let mut m = Marcheur::quadrupede(legs);
    m.balance = Some(equilibre());
    let mut world = monde();
    rampe(&mut world, angle, 0.9);
    let corps = m.poser(&mut world, Vec3::new(0.0, HAUTEUR + 0.05, 0.0));
    avancer(&mut world, 8.0);
    let rotation = world.pose(corps).expect("pose").rotation;
    let cible = world.vehicle_legs(ASSEMBLY).expect("marcheur").attitude;
    (inclinaison(rotation), cible)
}

#[test]
fn t6_l_assiette_selon_la_pente_suit_le_plan_des_pieds_et_le_niveau_la_refuse() {
    let angle = 0.2;
    let (suivie, cible) = assiette_sur_pente(true, angle);
    let (niveau, vers_le_haut) = assiette_sur_pente(false, angle);
    assert!(
        (suivie - angle).abs() < 0.04,
        "selon la pente : {suivie} rad pour une pente de {angle}"
    );
    assert!(
        (cible.y.acos() - angle).abs() < 0.04,
        "la normale visée : {cible:?}"
    );
    assert!(niveau < 0.6 * angle, "de niveau : {niveau} rad");
    assert_eq!(vers_le_haut, Vec3::Y);
}

#[test]
fn t6_un_marcheur_couche_sur_le_flanc_ou_sur_le_dos_se_releve_s_il_le_declare_et_reste_couche_sinon(
) {
    for (roulis, releve, attendu) in [
        (1.6, true, true),
        (1.6, false, false),
        (3.0, true, true),
        (3.0, false, false),
    ] {
        let mut legs = pattes(false);
        legs.get_up = releve;
        let mut m = Marcheur::quadrupede(legs);
        m.balance = Some(equilibre());
        m.rotation = Quat::from_rotation_z(roulis);
        let mut world = monde();
        dalle(&mut world, -20.0, 20.0, 0.0, 0.8);
        let corps = m.poser(&mut world, Vec3::new(0.0, 0.7, 0.0));
        avancer(&mut world, 12.0);
        let pose = world.pose(corps).expect("pose");
        let penche = inclinaison(pose.rotation);
        let pattes = world.vehicle_legs(ASSEMBLY).expect("marcheur");
        if attendu {
            assert!(penche < 0.1, "relevé : {penche} rad");
            assert!(!pattes.fallen, "{pattes:?}");
            assert!((pose.translation.y - HAUTEUR).abs() < 0.05, "{pose:?}");
        } else {
            assert!(
                penche > 0.8 && pattes.fallen,
                "couché : {penche}, {pattes:?}"
            );
        }
    }
}

#[test]
fn t6_la_commande_se_sauve_et_se_rejoue_a_l_identique() {
    use ax_physics::state::{AssemblyState, LiveBody};
    let mut world = monde();
    dalle(&mut world, -60.0, 10.0, 0.0, 0.8);
    let mut legs = pattes(false);
    legs.height_range = 0.1;
    let corps = marcheur(&mut world, Vec3::new(0.0, HAUTEUR, 0.0), legs);
    avancer(&mut world, 1.0);
    let pied = world.vehicle_legs(ASSEMBLY).expect("marcheur").feet[2].foot;
    poser_commande(
        &mut world,
        &commande(
            0.3,
            0.5,
            None,
            [None, None, Some(pied + Vec3::new(0.0, 0.0, 0.3)), None],
        ),
    );
    avancer(&mut world, 0.15);
    let (p, r, v, w) = world.live_body(corps).expect("corps");
    let etat = AssemblyState {
        bodies: vec![LiveBody {
            position: p.as_dvec3(),
            rotation: r,
            linvel: v,
            angvel: w,
        }],
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: world.vehicle_snapshot(ASSEMBLY),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
    };
    let relu = AssemblyState::decode(&etat.encode()).expect("relu");
    assert_eq!(
        relu, etat,
        "le bloc d'état garde la commande et le pas imposé"
    );
    let legs = relu
        .vehicle
        .as_ref()
        .and_then(|v| v.legs.as_ref())
        .expect("pattes");
    assert!(
        legs.feet[2].order.is_some() && legs.feet[2].led,
        "{:?}",
        legs.feet[2]
    );
    assert_eq!(legs.strafe, 0.3);
    avancer(&mut world, 1.5);
    let a = (
        world.pose(corps).expect("pose"),
        world.vehicle_legs(ASSEMBLY).expect("marcheur"),
    );
    world.set_live_body(corps, p, r, v, w);
    assert!(world.restore_vehicle(ASSEMBLY, relu.vehicle.as_ref().expect("véhicule")));
    avancer(&mut world, 1.5);
    let b = (
        world.pose(corps).expect("pose"),
        world.vehicle_legs(ASSEMBLY).expect("marcheur"),
    );
    assert!(
        (a.0.translation - b.0.translation).length() < 1.0e-3,
        "{:?} contre {:?}",
        a.0,
        b.0
    );
    for (x, y) in a.1.feet.iter().zip(&b.1.feet) {
        assert_eq!(
            (x.stance, x.on_ground, x.led),
            (y.stance, y.on_ground, y.led)
        );
        assert!((x.foot - y.foot).length() < 1.0e-3);
    }
    assert!((a.1.height - b.1.height).abs() < 1.0e-4);
}
