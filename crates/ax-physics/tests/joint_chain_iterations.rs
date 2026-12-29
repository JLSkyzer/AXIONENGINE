//! Les chaînes de joints à moteur tiennent au moins huit itérations de solveur (ADR-216, précision du 2026-12-29) : une
//! grande roue à l'arrêt — quatre nacelles pendues à une roue de 1,5 t, sur un socle de 8 t — ne tremble plus sous
//! le seuil de ce qu'on appelle arrêtée.
//!
//! La roue de démonstration tournait au repos à 0,008 rad/s efficaces, avec des pointes à 0,02 et plus : un GameTest qui
//! jugeait « arrêtée » sous 0,02 rad/s rougissait au hasard. Le tremblement n'est pas physique (la roue tient sa
//! position à 1e-4 rad près) : c'est ce qu'un solveur à quatre itérations laisse de résidu sur un couplage raide.

use ax_math::{Quat, Vec3};
use ax_physics::{
    AxisMode, BodyCollider, BodyId, BodyKind, BreakThresholds, ContactMaterial, JointKind,
    JointMotor, JointOrder, JointSpec, PhysicsConfig, PhysicsWorld, Shape,
};

const TICK: f32 = 1.0 / 20.0;
const ASSEMBLY: ax_physics::Handle = ax_physics::Handle {
    index: 1,
    generation: 1,
};
/// Le centre de la roue, au-dessus du sol.
const MOYEU: f32 = 4.6;
/// Le rayon des pivots des nacelles.
const RAYON: f32 = 3.2;

fn collider(half: [f32; 3], centre: Vec3, rotation: Quat, masse: f32, volume: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid { half_extents: half },
        density: masse / volume,
        material: ContactMaterial::default(),
        translation: centre,
        rotation,
    }
}

fn charniere(axe_ancre: Vec3, position_b: Vec3, motor: JointMotor) -> JointSpec {
    JointSpec {
        kind: JointKind::Revolute,
        frame_a: (axe_ancre, Quat::from_rotation_arc(Vec3::X, Vec3::Z)),
        frame_b: (
            axe_ancre - position_b,
            Quat::from_rotation_arc(Vec3::X, Vec3::Z),
        ),
        limits: None,
        motor: Some(motor),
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

struct Roue {
    monde: PhysicsWorld,
    socle: BodyId,
    roue: BodyId,
    nacelles: [BodyId; 4],
}

/// La grande roue de démonstration, aux masses et aux cotes de son modèle : socle de 8 t, roue de 1,5 t à huit
/// segments de jante, quatre nacelles de 250 kg pendues à leur pivot sur la jante, un moteur en vitesse à zéro sur
/// la roue (80 kN·m) et un frein de 200 N·m sur chaque nacelle.
fn grande_roue(velocity_iterations: u32, chaine: u32, chute: f32) -> Roue {
    let mut configuration = PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration");
    configuration.velocity_iterations = velocity_iterations;
    configuration.motor_chain_iterations = chaine;
    let mut monde = PhysicsWorld::new(configuration);
    monde
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            &[collider(
                [20.0, 0.5, 20.0],
                Vec3::ZERO,
                Quat::IDENTITY,
                1.0,
                1.0,
            )],
        )
        .unwrap();
    // Les cotes du modèle : une dalle de 5,6 x 0,2 x 3,2 m et le poste de l'opérateur (1,1 x 1 x 0,5 m) sur un bord ;
    // la masse de 8 t se répartit au volume.
    let (dalle, poste) = (5.6 * 0.2 * 3.2, 1.1 * 1.0 * 0.5);
    let volume = dalle + poste;
    let masse = 8000.0;
    let socle = monde
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, chute, 0.0),
            Quat::IDENTITY,
            &[
                collider(
                    [2.8, 0.1, 1.6],
                    Vec3::new(0.0, 0.1, 0.0),
                    Quat::IDENTITY,
                    masse,
                    volume,
                ),
                collider(
                    [0.55, 0.5, 0.25],
                    Vec3::new(3.5, 0.5, 1.4),
                    Quat::IDENTITY,
                    masse,
                    volume,
                ),
            ],
        )
        .unwrap();
    let segment = 0.4 * 0.4 * 0.3;
    let jante: Vec<BodyCollider> = (0..8)
        .map(|k| {
            let angle = k as f32 * std::f32::consts::FRAC_PI_4;
            collider(
                [0.2, 0.2, 0.15],
                Vec3::new(RAYON * angle.cos(), RAYON * angle.sin(), 0.0),
                Quat::from_rotation_z(angle),
                1500.0,
                8.0 * segment,
            )
        })
        .collect();
    let roue = monde
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, MOYEU + chute, 0.0),
            Quat::IDENTITY,
            &jante,
        )
        .unwrap();
    let pivots = [
        Vec3::new(RAYON, 0.0, 0.0),
        Vec3::new(0.0, RAYON, 0.0),
        Vec3::new(-RAYON, 0.0, 0.0),
        Vec3::new(0.0, -RAYON, 0.0),
    ];
    let mut nacelles = [socle; 4];
    for (rang, pivot) in pivots.iter().enumerate() {
        nacelles[rang] = monde
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(pivot.x, MOYEU + chute + pivot.y, pivot.z),
                Quat::IDENTITY,
                &[collider(
                    [0.6, 0.45, 0.52],
                    Vec3::new(0.0, -0.6, 0.0),
                    Quat::IDENTITY,
                    250.0,
                    1.2 * 0.9 * 1.04,
                )],
            )
            .unwrap();
    }
    let vitesse_nulle = |force| JointMotor::Velocity {
        speed: 0.0,
        max_force: force,
    };
    let moyeu = Vec3::new(0.0, MOYEU, 0.0);
    let joint_roue = monde
        .add_joint(
            ASSEMBLY,
            0,
            socle,
            roue,
            &charniere(moyeu, moyeu, vitesse_nulle(80_000.0)),
        )
        .unwrap();
    for (rang, pivot) in pivots.iter().enumerate() {
        monde
            .add_joint(
                ASSEMBLY,
                rang as u16 + 1,
                roue,
                nacelles[rang],
                &charniere(*pivot, *pivot, vitesse_nulle(200.0)),
            )
            .unwrap();
    }
    // La commande du joint : la manette à zéro, tenue à chaque tick par la definition.
    assert!(monde.set_joint_order(
        joint_roue,
        &JointOrder {
            target: 0.0,
            speed: 0.0,
            max_force: 80_000.0,
            position: None,
        }
    ));
    Roue {
        monde,
        socle,
        roue,
        nacelles,
    }
}

/// La vitesse relative de la roue sur son socle, lue à chaque tick de 30 à 130 : le plus grand écart, et le carré moyen.
fn tremblement(roue: &mut Roue) -> (f32, f32) {
    let (mut plus_grand, mut somme, mut n) = (0.0_f32, 0.0_f32, 0.0_f32);
    for tick in 0..130 {
        roue.monde.advance(TICK);
        if tick >= 30 {
            let relative = roue.monde.angular_velocity(roue.roue).unwrap().z
                - roue.monde.angular_velocity(roue.socle).unwrap().z;
            plus_grand = plus_grand.max(relative.abs());
            somme += relative * relative;
            n += 1.0;
        }
    }
    (plus_grand, (somme / n).sqrt())
}

#[test]
fn adr216_les_corps_d_une_chaine_a_moteur_tiennent_huit_iterations() {
    let mut roue = grande_roue(4, 8, 0.05);
    let libre = roue
        .monde
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(10.0, 3.0, 0.0),
            Quat::IDENTITY,
            &[collider([0.25; 3], Vec3::ZERO, Quat::IDENTITY, 10.0, 0.125)],
        )
        .unwrap();
    let chaine = [
        roue.socle,
        roue.roue,
        roue.nacelles[0],
        roue.nacelles[1],
        roue.nacelles[2],
        roue.nacelles[3],
    ];
    for corps in chaine {
        assert_eq!(
            roue.monde.body_solver_iterations(corps),
            Some(8),
            "{corps:?}"
        );
    }
    assert_eq!(
        roue.monde.body_solver_iterations(libre),
        Some(4),
        "un corps hors chaîne garde la configuration"
    );
    // Le palier 1 de la dégradation (§25.6) rend la chaîne à la configuration, d'une itération de moins.
    roue.monde.set_degraded_solver(true);
    for corps in chaine {
        assert_eq!(
            roue.monde.body_solver_iterations(corps),
            Some(3),
            "{corps:?}"
        );
    }
    assert_eq!(roue.monde.body_solver_iterations(libre), Some(3));
    roue.monde.set_degraded_solver(false);
    for corps in chaine {
        assert_eq!(
            roue.monde.body_solver_iterations(corps),
            Some(8),
            "{corps:?}"
        );
    }
}

#[test]
fn adr216_une_chaine_deja_assez_iteree_n_en_ajoute_pas() {
    for configurees in [8, 12] {
        let roue = grande_roue(configurees, 8, 0.05);
        assert_eq!(
            roue.monde.body_solver_iterations(roue.roue),
            Some(configurees)
        );
    }
    // Zéro : le monde n'ajoute rien, la chaîne garde les itérations configurées.
    let roue = grande_roue(4, 0, 0.05);
    assert_eq!(roue.monde.body_solver_iterations(roue.roue), Some(4));
}

#[test]
fn adr216_la_grande_roue_arretee_s_endort_au_lieu_de_trembler() {
    // Posée de 5 cm (le GameTest) ou lâchée d'un mètre : dans les deux cas la roue s'arrête, sans pointe qui approche
    // le seuil de 0,02 rad/s sous lequel le GameTest la juge arrêtée, et s'endort.
    for chute in [0.05, 1.0] {
        let mut roue = grande_roue(4, 8, chute);
        let (plus_grand, efficace) = tremblement(&mut roue);
        assert!(
            plus_grand < 0.01,
            "chute {chute} : pointe {plus_grand} rad/s"
        );
        assert!(
            efficace < 0.004,
            "chute {chute} : efficace {efficace} rad/s"
        );
        assert_eq!(
            roue.monde.is_sleeping(roue.roue),
            Some(true),
            "chute {chute} : la roue s'endort"
        );
    }
}

#[test]
fn adr216_temoin_sans_les_iterations_ajoutees_la_roue_tremble_et_ne_s_endort_pas() {
    // Le témoin saboté : la même roue, les itérations ajoutées retirées (`motor_chain_iterations` à 0). Le tremblement
    // reparaît à l'échelle du seuil du GameTest (0,014 à 0,020 rad/s relevés de 30 à 130 ticks) et la roue ne s'endort pas :
    // le juge de l'essai précédent voit bien le défaut.
    for chute in [0.05, 1.0] {
        let mut roue = grande_roue(4, 0, chute);
        let (plus_grand, efficace) = tremblement(&mut roue);
        assert!(
            plus_grand > 0.01,
            "chute {chute} : pointe {plus_grand} rad/s"
        );
        assert!(
            efficace > 0.004,
            "chute {chute} : efficace {efficace} rad/s"
        );
        assert_eq!(
            roue.monde.is_sleeping(roue.roue),
            Some(false),
            "chute {chute} : la roue reste éveillée"
        );
    }
}
