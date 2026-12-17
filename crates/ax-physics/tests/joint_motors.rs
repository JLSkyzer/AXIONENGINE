//! T-964 : les joints commandés au banc de physique (CAP-77, ADR-216 D1 à D3) — la consigne d'un moteur posée à chaud, la
//! rampe d'un servo, le plafond de force, le maintien à vitesse nulle, les refus, le sommeil, le grippage et la rupture,
//! le bloc d'état.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::joints::{joint_state_flags, JointState};
use ax_model::dm::physics::BodyDesc;
use ax_physics::{
    AssemblyBody, AssemblyJoint, AxisMode, BodyCollider, BodyId, BodyKind, BreakThresholds,
    CollisionGroups, ContactMaterial, Jam, JointId, JointKind, JointMotor, JointOrder, JointSpec,
    PhysicsConfig, PhysicsWorld, Shape, SimDriver, SimSettings,
};

const TICK: f32 = 1.0 / 20.0;
const ASSEMBLY: ax_physics::Handle = ax_physics::Handle {
    index: 1,
    generation: 1,
};

fn monde(gravite: bool) -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    if !gravite {
        world.set_gravity(Vec3::ZERO);
    }
    world
}

fn collider(shape: Shape, density: f32) -> BodyCollider {
    BodyCollider {
        shape,
        density,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

fn ancre(world: &mut PhysicsWorld) -> BodyId {
    world
        .add_body(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            Shape::Ball { radius: 0.05 },
        )
        .unwrap()
}

fn boule(world: &mut PhysicsWorld, position: Vec3) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            position,
            Quat::IDENTITY,
            &[collider(Shape::Ball { radius: 0.25 }, 1000.0)],
        )
        .unwrap()
}

/// Un joint dont le repère est à `ancrage` dans le premier corps, son axe X sur `axe`, le second corps posé en
/// `position_b` (le premier à l'origine).
fn joint(kind: JointKind, axe: Vec3, ancrage: Vec3, position_b: Vec3) -> JointSpec {
    let rotation = Quat::from_rotation_arc(Vec3::X, axe.normalize());
    JointSpec {
        kind,
        frame_a: (ancrage, rotation),
        frame_b: (ancrage - position_b, rotation),
        limits: None,
        motor: None,
        friction: None,
        breaking: BreakThresholds::NONE,
        axes: [AxisMode::Locked; 6],
        max_length: 0.0,
        rest_length: 0.0,
        stiffness: 0.0,
        damping: 0.0,
        collide: false,
        jam: None,
    }
}

const SERVO: JointMotor = JointMotor::Position {
    target: 0.0,
    speed: 0.0,
    stiffness: 4000.0,
    damping: 600.0,
    max_force: f32::INFINITY,
};

const VITESSE: JointMotor = JointMotor::Velocity {
    speed: 0.0,
    max_force: f32::INFINITY,
};

/// Une charnière autour de Z à la boule en (1, 0, 0), sans gravité.
fn charniere(motor: JointMotor, limits: Option<[f32; 2]>) -> (PhysicsWorld, BodyId, JointId) {
    let mut world = monde(false);
    let a = ancre(&mut world);
    let at = Vec3::new(1.0, 0.0, 0.0);
    let b = boule(&mut world, at);
    let mut spec = joint(JointKind::Revolute, Vec3::Z, Vec3::ZERO, at);
    spec.motor = Some(motor);
    spec.limits = limits;
    let id = world.add_joint(ASSEMBLY, 0, a, b, &spec).unwrap();
    (world, b, id)
}

fn angle(world: &PhysicsWorld, body: BodyId) -> f32 {
    let q = world.pose(body).unwrap().rotation;
    2.0 * q.z.atan2(q.w)
}

fn avancer(world: &mut PhysicsWorld, ticks: usize) {
    for _ in 0..ticks {
        world.advance(TICK);
    }
}

fn consigne(target: f32, speed: f32, max_force: f32) -> JointOrder {
    JointOrder {
        target,
        speed,
        max_force,
        position: None,
    }
}

#[test]
fn t964_la_cible_d_un_servo_avance_en_rampe_a_la_vitesse_commandee() {
    let (mut world, b, id) = charniere(SERVO, None);
    assert!(world.set_joint_order(id, &consigne(1.0, 0.5, 1.0e6)));
    avancer(&mut world, 20);
    let apres_une_seconde = angle(&world, b);
    assert!(
        (0.4..=0.55).contains(&apres_une_seconde),
        "à 0,5 rad/s, une seconde mène à 0,5 : {apres_une_seconde}"
    );
    let rampe = world.joint_drive(id).unwrap().position;
    assert!((rampe - 0.5).abs() < 1e-3, "rampe {rampe}");
    avancer(&mut world, 40);
    let fin = angle(&world, b);
    assert!((fin - 1.0).abs() < 0.02, "cible atteinte : {fin}");
    assert_eq!(world.joint_drive(id).unwrap().position, 1.0);
}

#[test]
fn t964_la_vitesse_et_la_force_d_un_moteur_se_commandent() {
    let (mut world, b, id) = charniere(VITESSE, None);
    let vitesse = |world: &PhysicsWorld| world.angular_velocity(b).unwrap().z;
    // Une force nulle : la consigne de vitesse ne fait rien.
    assert!(world.set_joint_order(id, &consigne(0.0, 1.5, 0.0)));
    avancer(&mut world, 10);
    assert!(
        vitesse(&world).abs() < 1e-3,
        "sans force : {}",
        vitesse(&world)
    );
    assert!(world.set_joint_order(id, &consigne(0.0, 1.5, 1.0e6)));
    avancer(&mut world, 10);
    assert!((vitesse(&world) - 1.5).abs() < 0.02, "{}", vitesse(&world));
    assert!(world.set_joint_order(id, &consigne(0.0, -0.5, 1.0e6)));
    avancer(&mut world, 10);
    assert!((vitesse(&world) + 0.5).abs() < 0.02, "{}", vitesse(&world));
}

#[test]
fn t964_une_glissiere_se_commande_en_rampe() {
    let mut world = monde(true);
    let a = ancre(&mut world);
    let at = Vec3::new(1.0, 0.0, 0.0);
    let b = boule(&mut world, at);
    let mut spec = joint(JointKind::Prismatic, Vec3::Y, Vec3::ZERO, at);
    spec.motor = Some(JointMotor::Position {
        target: 0.0,
        speed: 0.0,
        stiffness: 1.0e5,
        damping: 2.0e4,
        max_force: f32::INFINITY,
    });
    let id = world.add_joint(ASSEMBLY, 0, a, b, &spec).unwrap();
    assert!(world.set_joint_order(id, &consigne(2.0, 1.0, 1.0e6)));
    avancer(&mut world, 20);
    let mi_course = world.pose(b).unwrap().translation.y;
    assert!((0.9..=1.05).contains(&mi_course), "{mi_course}");
    avancer(&mut world, 60);
    let fin = world.pose(b).unwrap().translation.y;
    assert!((fin - 2.0).abs() < 0.02, "{fin}");
}

/// Un bras lourd sur une base dynamique posée au sol, secoué à chaque seconde : ce que devient son angle après
/// `ticks` ticks à vitesse commandée nulle, sa force plafonnée à `max_force`.
fn derive_secouee(max_force: f32, ticks: u32) -> f32 {
    let mut world = monde(true);
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -1.0, 0.0),
            Quat::IDENTITY,
            &[collider(
                Shape::Cuboid {
                    half_extents: [50.0, 0.5, 50.0],
                },
                1.0,
            )],
        )
        .unwrap();
    let a = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[collider(
                Shape::Cuboid {
                    half_extents: [1.5, 0.5, 1.5],
                },
                1000.0,
            )],
        )
        .unwrap();
    let ancrage = Vec3::new(0.0, 2.0, 0.0);
    let at = ancrage + Vec3::new(2.0, 0.0, 0.0);
    let b = world
        .add_assembly(
            BodyKind::Dynamic,
            at,
            Quat::IDENTITY,
            &[collider(
                Shape::Cuboid {
                    half_extents: [0.25; 3],
                },
                2000.0,
            )],
        )
        .unwrap();
    let mut spec = joint(JointKind::Revolute, Vec3::Z, ancrage, at);
    spec.motor = Some(VITESSE);
    let id = world.add_joint(ASSEMBLY, 0, a, b, &spec).unwrap();
    assert!(world.set_joint_order(id, &consigne(0.0, 0.0, max_force)));
    for tick in 1..=ticks {
        let signe = if (tick / 20) % 2 == 0 { 1.0 } else { -0.6 };
        let choc = if tick % 20 == 0 { 300.0 * signe } else { 0.0 };
        world.apply_impulse(b, Vec3::new(0.0, choc, 0.0), Vec3::ZERO, false);
        world.advance(TICK);
    }
    // Deux secondes sans choc : le bras revient à sa place.
    for _ in 0..40 {
        world.apply_impulse(b, Vec3::ZERO, Vec3::ZERO, false);
        world.advance(TICK);
    }
    let (pa, pb) = (world.pose(a).unwrap(), world.pose(b).unwrap());
    let relative = pa.rotation.inverse() * pb.rotation;
    2.0 * relative.z.atan2(relative.w)
}

#[test]
fn t964_a_vitesse_nulle_le_moteur_tient_la_position_sur_dix_minutes_de_chocs() {
    // Q1 d'ADR-216, mesuré avant le maintien : le moteur en vitesse seul dérive de 0,66 rad sur ces dix minutes, force
    // plafonnée à 20 kN·m.
    let ecart = derive_secouee(20_000.0, 12_000);
    assert!(ecart.abs() < 0.01, "le bras a dérivé de {ecart} rad");
}

#[test]
fn t964_une_consigne_invalide_est_refusee_et_la_precedente_reste() {
    let (mut world, _, id) = charniere(SERVO, None);
    assert!(world.set_joint_order(id, &consigne(0.5, 1.0, 100.0)));
    let tenue = world.joint_drive(id);
    for refusee in [
        consigne(f32::NAN, 1.0, 100.0),
        consigne(0.5, f32::INFINITY, 100.0),
        consigne(0.5, -1.0, 100.0),
        consigne(0.5, 1.0, -1.0),
        consigne(0.5, 1.0, f32::NAN),
        JointOrder {
            position: Some(f32::NAN),
            ..consigne(0.5, 1.0, 100.0)
        },
    ] {
        assert!(!world.set_joint_order(id, &refusee), "{refusee:?}");
        assert_eq!(world.joint_drive(id), tenue);
    }
    // Un joint sans moteur ne se commande pas.
    let mut world = monde(false);
    let a = ancre(&mut world);
    let at = Vec3::new(1.0, 0.0, 0.0);
    let b = boule(&mut world, at);
    let spec = joint(JointKind::Revolute, Vec3::Z, Vec3::ZERO, at);
    let libre = world.add_joint(ASSEMBLY, 0, a, b, &spec).unwrap();
    assert!(!world.set_joint_order(libre, &consigne(0.5, 1.0, 100.0)));
    // Un joint rompu non plus.
    let (mut world, _, rompu) = charniere(SERVO, None);
    assert!(world.break_joint(rompu));
    assert!(!world.set_joint_order(rompu, &consigne(0.5, 1.0, 100.0)));
}

#[test]
fn t964_un_servo_retenu_ne_repart_pas_a_l_envers() {
    // Une charnière limitée à [−3 ; 3] menée à −2,8, puis privée de force pendant que sa cible passe à 2,8 : l'écart de
    // la rampe à l'angle dépasse un demi-tour. La force rendue, le moteur doit repartir vers 2,8 par l'intérieur de la
    // plage, pas par le plus court chemin de l'angle.
    let (mut world, b, id) = charniere(SERVO, Some([-3.0, 3.0]));
    assert!(world.set_joint_order(id, &consigne(-2.8, 4.0, 1.0e6)));
    avancer(&mut world, 60);
    assert!(
        (angle(&world, b) + 2.8).abs() < 0.02,
        "{}",
        angle(&world, b)
    );
    assert!(world.set_joint_order(id, &consigne(2.8, 4.0, 0.0)));
    avancer(&mut world, 60);
    assert!(
        (angle(&world, b) + 2.8).abs() < 0.05,
        "sans force, immobile"
    );
    assert!(world.set_joint_order(id, &consigne(2.8, 4.0, 1.0e6)));
    avancer(&mut world, 80);
    assert!(
        (angle(&world, b) - 2.8).abs() < 0.05,
        "{}",
        angle(&world, b)
    );
}

#[test]
fn t964_une_rotation_sans_limites_prend_le_plus_court_chemin() {
    let (mut world, b, id) = charniere(SERVO, None);
    assert!(world.set_joint_order(id, &consigne(3.0, 6.0, 1.0e6)));
    avancer(&mut world, 40);
    assert!(world.set_joint_order(id, &consigne(-3.0, 0.2, 1.0e6)));
    // De 3 à −3 par π : 0,28 rad, soit 1,4 s à 0,2 rad/s — à une seconde, près de π, jamais près de 0. `angle` rend un
    // double demi-angle, qui sort de ]−π ; π] quand le quaternion du corps a sa partie réelle négative : les écarts se
    // lisent donc au tour près.
    avancer(&mut world, 20);
    assert!(angle(&world, b).abs() > 3.0, "{}", angle(&world, b));
    avancer(&mut world, 30);
    let ecart = (angle(&world, b) + 3.0).rem_euclid(std::f32::consts::TAU);
    assert!(
        ecart.min(std::f32::consts::TAU - ecart) < 0.02,
        "{}",
        angle(&world, b)
    );
}

#[test]
fn t964_le_grippage_gagne_sur_la_consigne() {
    let mut world = monde(false);
    let a = ancre(&mut world);
    let at = Vec3::new(1.0, 0.0, 0.0);
    let b = boule(&mut world, at);
    let mut spec = joint(JointKind::Revolute, Vec3::Z, Vec3::ZERO, at);
    spec.motor = Some(SERVO);
    spec.limits = Some([-2.0, 2.0]);
    spec.jam = Some(Jam {
        curve: vec![[0.1, 0.25]],
        friction: 0.0,
    });
    let id = world.add_joint(ASSEMBLY, 0, a, b, &spec).unwrap();
    assert!(world.jam_joint(id, 0.1));
    assert!(world.set_joint_order(id, &consigne(1.5, 2.0, 1.0e6)));
    avancer(&mut world, 60);
    let retenu = angle(&world, b);
    assert!(
        (retenu - 0.5).abs() < 0.02,
        "plage resserrée à 0,5 : {retenu}"
    );
}

#[test]
fn t964_une_rampe_ou_une_vitesse_tient_eveille_et_une_consigne_qui_change_reveille() {
    // Une rampe et une vitesse sous le seuil de sommeil : sans éveil tenu, l'assembly s'endormirait en route.
    let (mut world, b, id) = charniere(SERVO, None);
    assert!(world.set_joint_order(id, &consigne(0.05, 0.01, 1.0e6)));
    avancer(&mut world, 80);
    assert!(!world.is_sleeping(b).unwrap(), "rampe en cours : éveillée");
    assert!((world.joint_drive(id).unwrap().position - 0.04).abs() < 1e-3);
    avancer(&mut world, 120);
    assert!(world.is_sleeping(b).unwrap(), "arrivée : elle s'endort");
    assert!(world.set_joint_order(id, &consigne(0.05, 0.01, 1.0e6)));
    avancer(&mut world, 1);
    assert!(
        world.is_sleeping(b).unwrap(),
        "la même consigne ne réveille pas"
    );
    assert!(world.set_joint_order(id, &consigne(0.5, 1.0, 1.0e6)));
    avancer(&mut world, 1);
    assert!(
        !world.is_sleeping(b).unwrap(),
        "une autre consigne réveille"
    );

    let (mut world, b, id) = charniere(VITESSE, None);
    assert!(world.set_joint_order(id, &consigne(0.0, 0.01, 1.0e6)));
    avancer(&mut world, 200);
    assert!(
        !world.is_sleeping(b).unwrap(),
        "une vitesse non nulle tient éveillée"
    );
    assert!(world.set_joint_order(id, &consigne(0.0, 0.0, 1.0e6)));
    avancer(&mut world, 200);
    assert!(world.is_sleeping(b).unwrap(), "arrêtée : elle s'endort");
}

#[test]
fn t964_sans_consigne_le_moteur_garde_son_comportement() {
    let (mut world, b, id) = charniere(
        JointMotor::Velocity {
            speed: 0.01,
            max_force: f32::INFINITY,
        },
        None,
    );
    avancer(&mut world, 200);
    assert!(
        world.is_sleeping(b).unwrap(),
        "rien ne tient éveillé un moteur non commandé"
    );
    assert_eq!(world.joint_drive(id), None);
}

// --- Le pilote : la commande, le rapport et le bloc d'état -------------------------------------

fn pilote() -> SimDriver {
    let mut driver = SimDriver::with_settings(SimSettings {
        simulation_radius: 64.0,
        max_active_bodies: 2048,
        ..SimSettings::default()
    });
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    driver
}

fn corps(node: u32, translation: Vec3) -> AssemblyBody {
    AssemblyBody {
        node,
        translation,
        rotation: Quat::IDENTITY,
        kind: BodyKind::Dynamic,
        colliders: vec![collider(
            Shape::Cuboid {
                half_extents: [0.5; 3],
            },
            1000.0,
        )],
        desc: BodyDesc::undeclared(2),
    }
}

/// Deux corps à (0, 64, 0), le second à deux blocs sur une charnière à servo autour de Z.
fn creer(driver: &mut SimDriver) {
    let at = Vec3::new(2.0, 0.0, 0.0);
    let mut spec = joint(JointKind::Revolute, Vec3::Z, Vec3::ZERO, at);
    spec.motor = Some(SERVO);
    driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            WorldTransform {
                position: [0.0, 64.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            &[corps(0, Vec3::ZERO), corps(1, at)],
            &[AssemblyJoint {
                index: 0,
                body_a: 0,
                body_b: 1,
                spec,
            }],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("deux boîtes valides");
}

fn tick(driver: &mut SimDriver) -> JointState {
    driver.set_observers(0, &[DVec3::new(0.0, 64.0, 0.0)]);
    driver.manage_activity();
    driver.advance_all(TICK);
    driver.collect_reports().joints[0]
}

#[test]
fn t964_le_pilote_commande_par_rang_rapporte_la_rampe_et_la_restaure() {
    let mut driver = pilote();
    creer(&mut driver);
    assert_eq!(tick(&mut driver).flags & joint_state_flags::DRIVEN, 0);

    let ordres = [
        (0u16, consigne(1.0, 0.5, 1.0e9)),
        (9u16, consigne(1.0, 0.5, 1.0e9)),
    ];
    assert_eq!(
        driver.apply_set_joint_motors(ASSEMBLY, &ordres),
        Some(1),
        "le rang 9 n'existe pas : une consigne refusée"
    );
    assert_eq!(
        driver.apply_set_joint_motors(
            ax_physics::Handle {
                index: 99,
                generation: 1
            },
            &ordres
        ),
        None
    );
    for _ in 0..10 {
        tick(&mut driver);
    }
    let a_mi_course = tick(&mut driver);
    assert_ne!(a_mi_course.flags & joint_state_flags::DRIVEN, 0);
    assert!(
        (a_mi_course.motor_position - 0.275).abs() < 1e-3,
        "{}",
        a_mi_course.motor_position
    );

    let exporte = driver.export_assembly_state(ASSEMBLY).expect("vivante");
    assert_eq!(exporte.len() % 8, 0, "un bloc aligné sur 8");
    let suite: Vec<f32> = (0..30).map(|_| tick(&mut driver).motor_position).collect();
    assert_eq!(suite[29], 1.0);
    driver
        .import_assembly_state(ASSEMBLY, &exporte)
        .expect("son propre état");
    assert_eq!(driver.export_assembly_state(ASSEMBLY).unwrap(), exporte);
    let rejouee: Vec<f32> = (0..30).map(|_| tick(&mut driver).motor_position).collect();
    assert_eq!(
        rejouee, suite,
        "la rampe reprend au même point, à la même vitesse"
    );

    // Un monde neuf, comme celui d'un client qui prédit : l'état porte la consigne entière.
    let mut client = pilote();
    creer(&mut client);
    client
        .import_assembly_state(ASSEMBLY, &exporte)
        .expect("un état de serveur");
    let chez_le_client: Vec<f32> = (0..30).map(|_| tick(&mut client).motor_position).collect();
    assert_eq!(chez_le_client, suite);
}

#[test]
fn t964_une_position_reprise_ne_reveille_pas_et_une_assembly_suspendue_garde_sa_consigne() {
    let mut driver = pilote();
    creer(&mut driver);
    driver.suspend_assembly(ASSEMBLY);
    let reprise = JointOrder {
        position: Some(0.4),
        ..consigne(0.4, 1.0, 1.0e9)
    };
    assert_eq!(
        driver.apply_set_joint_motors(ASSEMBLY, &[(0, reprise)]),
        Some(0)
    );
    // Sans observateur, l'activité la tient suspendue : la rampe n'avance pas, même vers une autre cible (R-612).
    driver.set_observers(0, &[]);
    driver.manage_activity();
    driver.advance_all(TICK);
    assert_eq!(
        driver.apply_set_joint_motors(ASSEMBLY, &[(0, consigne(2.0, 1.0, 1.0e9))]),
        Some(0)
    );
    for _ in 0..5 {
        driver.manage_activity();
        driver.advance_all(TICK);
    }
    let reveillee = tick(&mut driver);
    assert!(
        reveillee.motor_position < 0.5,
        "la rampe a attendu le réveil : {}",
        reveillee.motor_position
    );
}
