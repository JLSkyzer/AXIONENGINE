//! Un couplage sous charge (C-34, ADR-188 D2, ADR-203) : une charge posée sur la pièce **menée** — frein ou ressort (le
//! moteur de son joint), poids désaxé sous la pesanteur — passe par le couplage à la pièce menante, quelle que soit la
//! masse de la menée. Avant ADR-203, le couplage se résolvait hors du solveur de `rapier`, avant et après son pas : une
//! roue de 4 kg freinée à 5 N·m faisait 4,6 rad au lieu de 15, et la menante ne sentait rien.
//!
//! Le montage : un bâti fixe ; la menante, menée par le moteur en vitesse de son joint (3 rad/s, 100 N·m au plus) ; la
//! menée, une boule de densité 1000 dont on fait varier le rayon (0,10 : 4 kg ; 0,15 : 14 kg ; 0,25 : 65 kg). Les angles
//! se lisent sur les **orientations**, tick par tick, repliés au plus court (leçon du 2026-12-11), et les positions
//! d'une coulisse sur sa translation.

use ax_math::{Quat, Vec3};
use ax_model::dm::handle::Handle;
use ax_physics::{
    AxisMode, BodyCollider, BodyId, BodyKind, BreakThresholds, ContactMaterial, CouplingId,
    CouplingKind, CouplingSpec, JointKind, JointMotor, JointSpec, PhysicsConfig, PhysicsWorld,
    Shape,
};

/// Un tick de Minecraft.
const TICK: f32 = 1.0 / 20.0;
/// Dix secondes.
const TICKS: usize = 200;
const ASSEMBLY: Handle = Handle {
    index: 1,
    generation: 1,
};
/// La vitesse que vise le moteur de la menante, en rad/s.
const VITESSE: f32 = 3.0;
/// Ce que la menée peut manquer de son chemin sur dix secondes, en radians ou en blocs : l'écart de position qu'un
/// couplage tient (ADR-188, tranche 1a : sous 0,05).
const MANQUE: f32 = 0.05;
const PESANTEUR: Vec3 = Vec3::new(0.0, -9.81, 0.0);

/// Ce qui pèse sur la pièce menée.
#[derive(Clone, Copy, Debug)]
enum Charge {
    Aucune,
    /// Le moteur du joint mené vise une vitesse nulle, à ce couple ou cette force au plus.
    Frein(f32),
    /// Le moteur du joint mené est un ressort de rappel vers zéro, de cette raideur.
    Ressort(f32),
    /// Un ressort de rappel vers zéro, de cette raideur et de cet amortissement.
    RessortAmorti(f32, f32),
    /// La menée est désaxée de ce bras, et la pesanteur s'applique.
    Desaxee(f32),
    /// Pour une coulisse verticale : son poids.
    Poids,
}

fn monde(pesanteur: bool) -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    world.set_gravity(if pesanteur { PESANTEUR } else { Vec3::ZERO });
    world
}

fn bati(world: &mut PhysicsWorld) -> BodyId {
    world
        .add_body(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            Shape::Ball { radius: 0.05 },
        )
        .unwrap()
}

fn boule(world: &mut PhysicsWorld, position: Vec3, rayon: f32) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            position,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Ball { radius: rayon },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap()
}

fn arbre(kind: JointKind, axe: Vec3, position: Vec3) -> JointSpec {
    let rotation = Quat::from_rotation_arc(Vec3::X, axe.normalize());
    JointSpec {
        kind,
        frame_a: (position, rotation),
        frame_b: (Vec3::ZERO, rotation),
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

fn moteur_de_charge(charge: Charge) -> Option<JointMotor> {
    match charge {
        Charge::Frein(couple) => Some(JointMotor::Velocity {
            speed: 0.0,
            max_force: couple,
        }),
        Charge::Ressort(raideur) => Some(JointMotor::Position {
            target: 0.0,
            speed: 0.0,
            stiffness: raideur,
            damping: 0.0,
            max_force: f32::INFINITY,
        }),
        Charge::RessortAmorti(raideur, amortissement) => Some(JointMotor::Position {
            target: 0.0,
            speed: 0.0,
            stiffness: raideur,
            damping: amortissement,
            max_force: f32::INFINITY,
        }),
        Charge::Aucune | Charge::Desaxee(_) | Charge::Poids => None,
    }
}

fn angle(world: &PhysicsWorld, id: BodyId) -> f32 {
    let q = world.pose(id).unwrap().rotation;
    2.0 * q.z.atan2(q.w)
}

/// Ce qu'une course de dix secondes a fait.
#[derive(Debug)]
struct Course {
    /// Le chemin de la menante, en radians.
    menante: f32,
    /// Le chemin de la menée, en radians (engrenage) ou en blocs (crémaillère).
    menee: f32,
    /// Le plus grand écart de position que le couplage a rapporté.
    pire_ecart: f32,
    /// Les bits des poses finales, pour C-16.
    bits: Vec<u32>,
}

/// Un engrenage de ce rapport, la menante d'entrée menée par son moteur au couple `couple_menant` au plus.
fn engrenage(rapport: f32, rayon: f32, charge: Charge, couple_menant: f32) -> Course {
    let desaxe = match charge {
        Charge::Desaxee(bras) => bras,
        _ => 0.0,
    };
    let mut world = monde(desaxe != 0.0);
    let fixe = bati(&mut world);
    let entree = boule(&mut world, Vec3::new(-0.5, 0.0, 0.0), 0.10);
    let sortie = boule(&mut world, Vec3::new(0.5 + desaxe, 0.0, 0.0), rayon);
    let mut a = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(-0.5, 0.0, 0.0));
    a.motor = Some(JointMotor::Velocity {
        speed: VITESSE,
        max_force: couple_menant,
    });
    let mut b = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.5, 0.0, 0.0));
    b.frame_b.0 = Vec3::new(-desaxe, 0.0, 0.0);
    b.motor = moteur_de_charge(charge);
    let a = world.add_joint(ASSEMBLY, 0, fixe, entree, &a).unwrap();
    let b = world.add_joint(ASSEMBLY, 1, fixe, sortie, &b).unwrap();
    let couplage = world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: a,
                joint_b: b,
                ratio: rapport,
            },
        )
        .unwrap();
    courir(&mut world, couplage, entree, sortie, angle, true)
}

/// Une crémaillère : un pignon centré mené par son moteur, une coulisse de ce rayon sur l'axe `axe`, à un bloc de côté :
/// sur sa course, elle ne touche ni le pignon ni le bâti.
fn cremaillere(rapport: f32, rayon: f32, axe: Vec3, charge: Charge) -> Course {
    let mut world = monde(matches!(charge, Charge::Poids));
    let fixe = bati(&mut world);
    let pignon = boule(&mut world, Vec3::ZERO, 0.10);
    let depart = Vec3::new(0.0, -0.5, 1.0);
    let chariot = boule(&mut world, depart, rayon);
    let mut a = arbre(JointKind::Revolute, Vec3::Z, Vec3::ZERO);
    a.motor = Some(JointMotor::Velocity {
        speed: VITESSE,
        max_force: 100.0,
    });
    let mut b = arbre(JointKind::Prismatic, axe, depart);
    b.motor = moteur_de_charge(charge);
    let a = world.add_joint(ASSEMBLY, 0, fixe, pignon, &a).unwrap();
    let b = world.add_joint(ASSEMBLY, 1, fixe, chariot, &b).unwrap();
    let couplage = world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Rack,
                joint_a: a,
                joint_b: b,
                ratio: rapport,
            },
        )
        .unwrap();
    let depart = world.pose(chariot).unwrap().translation;
    courir(
        &mut world,
        couplage,
        pignon,
        chariot,
        move |world, id| (world.pose(id).unwrap().translation - depart).dot(axe),
        false,
    )
}

fn courir(
    world: &mut PhysicsWorld,
    couplage: CouplingId,
    menante: BodyId,
    menee: BodyId,
    coordonnee: impl Fn(&PhysicsWorld, BodyId) -> f32,
    menee_tourne: bool,
) -> Course {
    let tour = core::f32::consts::TAU;
    let replie = |pas: f32| (pas + tour / 2.0).rem_euclid(tour) - tour / 2.0;
    let mut chemin = [0.0f32; 2];
    let mut avant = [angle(world, menante), coordonnee(world, menee)];
    let mut pire_ecart = 0.0f32;
    for _ in 0..TICKS {
        world.advance(TICK);
        let ici = [angle(world, menante), coordonnee(world, menee)];
        chemin[0] += replie(ici[0] - avant[0]);
        chemin[1] += if menee_tourne {
            replie(ici[1] - avant[1])
        } else {
            ici[1] - avant[1]
        };
        avant = ici;
        let rapport = world.coupling_report(couplage).unwrap();
        assert!(!rapport.broken, "le couplage tient ses joints");
        pire_ecart = pire_ecart.max(rapport.position_error.abs());
    }
    let mut bits = Vec::new();
    for id in [menante, menee] {
        let pose = world.pose(id).unwrap();
        bits.extend(pose.rotation.to_array().map(f32::to_bits));
        bits.extend(pose.translation.to_array().map(f32::to_bits));
    }
    Course {
        menante: chemin[0],
        menee: chemin[1],
        pire_ecart,
        bits,
    }
}

/// La menante fait son chemin (le moteur la mène à sa vitesse : la charge reportée tient sous ses 100 N·m), et la
/// menée fait le sien, au rapport, à [`MANQUE`] près.
fn exige_engrenage(rapport: f32, rayon: f32, charge: Charge) {
    let course = engrenage(rapport, rayon, charge, 100.0);
    let attendu_menante = VITESSE * TICKS as f32 * TICK;
    let attendu_menee = -rapport * course.menante;
    let manque = course.menee - attendu_menee;
    println!("engrenage {rapport} rayon {rayon} {charge:?} : {course:?}, manque {manque}");
    assert!(
        (course.menante - attendu_menante).abs() < 0.02 * attendu_menante,
        "engrenage {rapport}, menée de rayon {rayon}, {charge:?} : la menante fait {:.3} rad sur {attendu_menante}",
        course.menante
    );
    assert!(
        manque.abs() < MANQUE,
        "engrenage {rapport}, menée de rayon {rayon}, {charge:?} : la menée fait {:.3} rad sur {attendu_menee:.3} \
         (manque {manque:.3})",
        course.menee
    );
    assert!(
        course.pire_ecart < MANQUE,
        "engrenage {rapport}, menée de rayon {rayon}, {charge:?} : écart de position {:.4} rad",
        course.pire_ecart
    );
}

#[test]
fn un_engrenage_mene_une_roue_legere_freinee() {
    for rapport in [0.5, 2.0, -0.5] {
        for rayon in [0.10, 0.15, 0.25] {
            exige_engrenage(rapport, rayon, Charge::Frein(5.0));
        }
    }
}

#[test]
fn un_engrenage_mene_une_roue_legere_sous_un_frein_fort() {
    // 50 N·m sur la menée : au rapport 0,5, 25 N·m à la menante, sous ses 100.
    for rayon in [0.10, 0.25] {
        exige_engrenage(0.5, rayon, Charge::Frein(50.0));
    }
}

#[test]
fn un_engrenage_mene_une_roue_legere_contre_un_ressort() {
    // 0,5 N·m/rad : au bout des 15 rad de la menée, 7,5 N·m de rappel.
    for rapport in [0.5, 2.0] {
        for rayon in [0.10, 0.25] {
            exige_engrenage(rapport, rayon, Charge::Ressort(0.5));
        }
    }
}

#[test]
fn un_engrenage_mene_une_roue_legere_desaxee_sous_la_pesanteur() {
    for rayon in [0.10, 0.15, 0.25] {
        exige_engrenage(0.5, rayon, Charge::Desaxee(0.15));
    }
    // Au rapport 2, la roue de 65 kg désaxée renverrait jusqu'à 192 N·m à la menante, plus que ses 100 : elle calerait,
    // et c'est juste (`la_menante_sent_la_charge_de_la_menee`). Les deux plus légères, au plus 42 N·m.
    for rayon in [0.10, 0.15] {
        exige_engrenage(2.0, rayon, Charge::Desaxee(0.15));
    }
}

/// Le poids désaxé de 65 kg qu'un moteur de 100 N·m ne peut lever au rapport 2 (192 N·m renvoyés au plus) : la menante
/// ne fait pas son chemin, et le rapport tient quand même.
#[test]
fn une_roue_trop_lourde_pour_le_moteur_le_cale() {
    let course = engrenage(2.0, 0.25, Charge::Desaxee(0.15), 100.0);
    println!("trop lourde : {course:?}");
    assert!(
        course.menante.abs() < 3.0,
        "la menante devait caler sous la roue désaxée ; elle fait {:.2} rad",
        course.menante
    );
    assert!(
        (course.menee + 2.0 * course.menante).abs() < MANQUE,
        "le rapport tient ({:.3} et {:.3})",
        course.menante,
        course.menee
    );
}

#[test]
fn sans_charge_l_engrenage_tient_toujours() {
    for rayon in [0.10, 0.25] {
        exige_engrenage(0.5, rayon, Charge::Aucune);
    }
}

/// D1 : « une charge sur l'un se transmet à l'autre ». Freinée à 5 N·m au rapport 0,5, la menée renvoie 2,5 N·m à la
/// menante ; son moteur n'en donne qu'un : tout s'arrête, quelle que soit la masse de la menée.
#[test]
fn la_menante_sent_la_charge_de_la_menee() {
    for rayon in [0.10, 0.25] {
        let course = engrenage(0.5, rayon, Charge::Frein(5.0), 1.0);
        println!("moteur trop faible, rayon {rayon} : {course:?}");
        assert!(
            course.menante.abs() < 0.5,
            "menée de rayon {rayon} freinée : la menante, trop faible, devait caler ; elle fait {:.2} rad",
            course.menante
        );
        assert!(
            (course.menee + 0.5 * course.menante).abs() < MANQUE,
            "menée de rayon {rayon} : le rapport tient à l'arrêt ({:.3} et {:.3})",
            course.menante,
            course.menee
        );
    }
}

/// Un engrenage de rapport 0,5 sans moteur, la menée tenue par un ressort amorti (`raideur`, 1 N·m·s/rad), la menante
/// poussée par un couple de `couple` N·m à chaque tick ; rend les angles des deux roues après `ticks` ticks.
fn ressort_contre_un_couple(rayon: f32, raideur: f32, couple: f32, ticks: usize) -> (f32, f32) {
    let mut world = monde(false);
    let fixe = bati(&mut world);
    let entree = boule(&mut world, Vec3::new(-0.5, 0.0, 0.0), 0.10);
    let sortie = boule(&mut world, Vec3::new(0.5, 0.0, 0.0), rayon);
    let a = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(-0.5, 0.0, 0.0));
    let mut b = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.5, 0.0, 0.0));
    b.motor = moteur_de_charge(Charge::RessortAmorti(raideur, 1.0));
    let a = world.add_joint(ASSEMBLY, 0, fixe, entree, &a).unwrap();
    let b = world.add_joint(ASSEMBLY, 1, fixe, sortie, &b).unwrap();
    world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: a,
                joint_b: b,
                ratio: 0.5,
            },
        )
        .unwrap();
    for _ in 0..ticks {
        world.apply_torque(entree, Vec3::new(0.0, 0.0, couple));
        world.advance(TICK);
    }
    (angle(&world, entree), angle(&world, sortie))
}

/// Un ressort sur la menée et un couple sur la menante s'équilibrent là où le couple du ressort, renvoyé par le
/// rapport, vaut l'autre : au rapport 0,5, `k · (0,5 · θ_a) · 0,5 = C`, soit `θ_a = 4 C / k` — 2 rad pour 1 N·m contre
/// 2 N·m/rad, la menée à −1 rad (un ressort de joint vise un angle d'un demi-tour au plus). La souplesse du ressort
/// est une ligne du bloc (ADR-203 D2) ; perdue, l'équilibre se déplace. Et les deux roues sont deux îles de `rapier` :
/// la menée, immobile, s'endormait pendant que le couple réveillait la menante, et le couplage la tenait alors contre
/// un corps tenu pour fixe, à 1,76 rad.
#[test]
fn un_ressort_mene_s_equilibre_contre_un_couple() {
    for rayon in [0.10, 0.15] {
        let (menante, menee) = ressort_contre_un_couple(rayon, 2.0, 1.0, TICKS);
        println!("équilibre, rayon {rayon} : menante {menante}, menée {menee}");
        assert!(
            (menante - 2.0).abs() < 0.01,
            "menée de rayon {rayon} : la menante s'arrête à 2 rad, elle est à {menante:.4}"
        );
        assert!(
            (menee + 1.0).abs() < 0.01,
            "menée de rayon {rayon} : la menée s'arrête à −1 rad, elle est à {menee:.4}"
        );
    }
}

/// Un engrenage au repos s'endort : réveiller l'un par l'autre ne les tient pas éveillés à tour de rôle.
#[test]
fn un_engrenage_au_repos_s_endort() {
    let mut world = monde(false);
    let fixe = bati(&mut world);
    let entree = boule(&mut world, Vec3::new(-0.5, 0.0, 0.0), 0.10);
    let sortie = boule(&mut world, Vec3::new(0.5, 0.0, 0.0), 0.25);
    let a = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(-0.5, 0.0, 0.0));
    let b = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.5, 0.0, 0.0));
    let a = world.add_joint(ASSEMBLY, 0, fixe, entree, &a).unwrap();
    let b = world.add_joint(ASSEMBLY, 1, fixe, sortie, &b).unwrap();
    world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: a,
                joint_b: b,
                ratio: 0.5,
            },
        )
        .unwrap();
    // Un coup sur la menante, puis rien : la friction n'existe pas, mais les deux roues ne bougent qu'à peine.
    world.apply_torque(entree, Vec3::new(0.0, 0.0, 0.01));
    let mut endormi = None;
    for tick in 0..TICKS {
        world.advance(TICK);
        if endormi.is_none() && world.coupling_states().is_empty() {
            endormi = Some(tick);
        }
    }
    println!("au repos : endormi au tick {endormi:?}");
    assert!(endormi.is_some(), "l'engrenage au repos s'endort");
    assert!(
        world.coupling_states().is_empty(),
        "et il reste endormi : rien ne réveille l'un par l'autre"
    );
}

/// La crémaillère : la coulisse fait `rapport × chemin du pignon`.
fn exige_cremaillere(rapport: f32, rayon: f32, axe: Vec3, charge: Charge) {
    let course = cremaillere(rapport, rayon, axe, charge);
    let attendu_pignon = VITESSE * TICKS as f32 * TICK;
    let attendu = rapport * course.menante;
    let manque = course.menee - attendu;
    println!("crémaillère {rapport} rayon {rayon} {charge:?} : {course:?}, manque {manque}");
    assert!(
        (course.menante - attendu_pignon).abs() < 0.02 * attendu_pignon,
        "crémaillère, coulisse de rayon {rayon}, {charge:?} : le pignon fait {:.3} rad sur {attendu_pignon}",
        course.menante
    );
    assert!(
        manque.abs() < MANQUE,
        "crémaillère, coulisse de rayon {rayon}, {charge:?} : elle fait {:.3} bloc sur {attendu:.3} (manque {manque:.3})",
        course.menee
    );
    assert!(
        course.pire_ecart < MANQUE,
        "crémaillère, coulisse de rayon {rayon}, {charge:?} : écart de position {:.4} bloc",
        course.pire_ecart
    );
}

#[test]
fn une_cremaillere_mene_une_coulisse_legere_freinee() {
    // 50 N sur la coulisse : au rayon 0,25, 12,5 N·m au pignon.
    for rayon in [0.10, 0.25] {
        exige_cremaillere(0.25, rayon, Vec3::X, Charge::Frein(50.0));
    }
}

#[test]
fn une_cremaillere_leve_une_coulisse_legere() {
    // Un ascenseur : 4 kg tirés vers le haut au rapport 0,25 (10 N·m au pignon) ou 0,05, 65 kg au rapport 0,05
    // (32 N·m). Au rapport 0,25, 65 kg demanderaient 160 N·m, plus que les 100 du moteur.
    for (rapport, rayon) in [(0.25, 0.10), (0.05, 0.10), (0.05, 0.25)] {
        exige_cremaillere(rapport, rayon, Vec3::Y, Charge::Poids);
    }
}

#[test]
fn une_cremaillere_tire_une_coulisse_legere_contre_un_ressort() {
    // 20 N/bloc : au bout des 7,5 blocs, 150 N de rappel, 37,5 N·m au pignon.
    for rayon in [0.10, 0.25] {
        exige_cremaillere(0.25, rayon, Vec3::X, Charge::Ressort(20.0));
    }
}

/// C-16 : un couplage sous charge rend les mêmes bits d'une exécution à l'autre.
#[test]
fn sous_charge_deux_executions_donnent_les_memes_bits() {
    for charge in [
        Charge::Frein(5.0),
        Charge::Desaxee(0.15),
        Charge::Ressort(0.5),
    ] {
        assert_eq!(
            engrenage(0.5, 0.10, charge, 100.0).bits,
            engrenage(0.5, 0.10, charge, 100.0).bits,
            "{charge:?}"
        );
    }
    assert_eq!(
        cremaillere(0.25, 0.10, Vec3::Y, Charge::Poids).bits,
        cremaillere(0.25, 0.10, Vec3::Y, Charge::Poids).bits
    );
}

/// Sur un bâti **dynamique** (un châssis lourd, libre, sans pesanteur), le moteur mène la menante contre lui : le couplage
/// tient les deux joints, dont le bâti est le corps commun, et le bâti tourne en sens inverse (moment cinétique).
#[test]
fn un_engrenage_tient_sur_un_bati_dynamique() {
    let chassis_z = sur_un_bati_dynamique(0.0);
    // Moment cinétique nul : les roues (0,017 kg·m² chacune) tournent à 3 et −1,5 rad/s, le châssis (81 kg·m² environ)
    // en sens inverse de leur somme, à quelque 3·10⁻⁴ rad/s.
    assert!(
        chassis_z < -1.0e-4,
        "le châssis tourne en sens inverse des roues : {chassis_z} rad/s"
    );
}

/// Le châssis tourne lui-même, poussé par un couple : ce que le couplage mesure est la rotation **relative** de chaque
/// roue à lui (la ligne porte aussi le corps 1 de chaque joint, ADR-203 D1).
#[test]
fn un_engrenage_tient_sur_un_bati_qui_tourne() {
    let chassis_z = sur_un_bati_dynamique(200.0);
    assert!(chassis_z > 5.0, "le châssis tourne : {chassis_z} rad/s");
}

/// Un engrenage freiné sur un châssis dynamique, poussé autour de Z par `couple_sur_le_bati` ; rend la vitesse de
/// rotation finale du châssis.
fn sur_un_bati_dynamique(couple_sur_le_bati: f32) -> f32 {
    let mut world = monde(false);
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [1.0, 0.1, 0.3],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::new(0.0, -0.6, 0.0),
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    let entree = boule(&mut world, Vec3::new(-0.5, 0.0, 0.0), 0.10);
    let sortie = boule(&mut world, Vec3::new(0.5, 0.0, 0.0), 0.10);
    let mut a = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(-0.5, 0.0, 0.0));
    a.motor = Some(JointMotor::Velocity {
        speed: VITESSE,
        max_force: 100.0,
    });
    let mut b = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.5, 0.0, 0.0));
    b.motor = moteur_de_charge(Charge::Frein(5.0));
    let a = world.add_joint(ASSEMBLY, 0, chassis, entree, &a).unwrap();
    let b = world.add_joint(ASSEMBLY, 1, chassis, sortie, &b).unwrap();
    let couplage = world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: a,
                joint_b: b,
                ratio: 0.5,
            },
        )
        .unwrap();
    let tour = core::f32::consts::TAU;
    let replie = |pas: f32| (pas + tour / 2.0).rem_euclid(tour) - tour / 2.0;
    // Les angles relatifs au châssis : c'est ce que les joints et le couplage tiennent.
    let relatif =
        |world: &PhysicsWorld, id: BodyId| replie(angle(world, id) - angle(world, chassis));
    let mut avant = [relatif(&world, entree), relatif(&world, sortie)];
    let mut chemin = [0.0f32; 2];
    let mut pire = 0.0f32;
    for _ in 0..TICKS {
        world.apply_torque(chassis, Vec3::new(0.0, 0.0, couple_sur_le_bati));
        world.advance(TICK);
        let ici = [relatif(&world, entree), relatif(&world, sortie)];
        for k in 0..2 {
            chemin[k] += replie(ici[k] - avant[k]);
        }
        avant = ici;
        pire = pire.max(
            world
                .coupling_report(couplage)
                .unwrap()
                .position_error
                .abs(),
        );
    }
    println!(
        "bâti dynamique ({couple_sur_le_bati} N·m) : menante {} menée {} pire écart {pire}",
        chemin[0], chemin[1]
    );
    assert!(
        (chemin[0] - VITESSE * TICKS as f32 * TICK).abs() < 0.02 * 30.0,
        "la menante fait son chemin sur le châssis : {:.3} rad",
        chemin[0]
    );
    assert!(
        (chemin[1] + 0.5 * chemin[0]).abs() < MANQUE,
        "la menée suit au rapport sur le châssis : {:.3} et {:.3}",
        chemin[0],
        chemin[1]
    );
    assert!(pire < MANQUE, "écart de position {pire}");
    let chassis_z = world.angular_velocity(chassis).unwrap().z;
    println!("châssis : {chassis_z} rad/s");
    chassis_z
}

/// Deux arbres entre les **mêmes** corps (leurs axes bloqués se répètent : le bloc en écarte les doublons), couplés en
/// sens inverse : `ω = −ω`, la roue ne peut pas tourner, et rien ne diverge.
#[test]
fn deux_arbres_redondants_couples_bloquent_la_roue() {
    let mut world = monde(false);
    let fixe = bati(&mut world);
    let roue = boule(&mut world, Vec3::new(0.5, 0.0, 0.0), 0.10);
    let mut a = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.5, 0.0, 0.0));
    a.motor = Some(JointMotor::Velocity {
        speed: VITESSE,
        max_force: 1.0,
    });
    let b = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.5, 0.0, 0.0));
    let a = world.add_joint(ASSEMBLY, 0, fixe, roue, &a).unwrap();
    let b = world.add_joint(ASSEMBLY, 1, fixe, roue, &b).unwrap();
    let couplage = world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: a,
                joint_b: b,
                ratio: 1.0,
            },
        )
        .unwrap();
    let course = courir(&mut world, couplage, roue, roue, angle, true);
    println!("redondants : {course:?}");
    assert!(
        course.menante.abs() < 0.05,
        "la roue reste bloquée : {:.4} rad",
        course.menante
    );
    let pose = world.pose(roue).unwrap();
    assert!(
        pose.translation.is_finite() && pose.rotation.is_finite(),
        "rien ne diverge"
    );
    assert!(
        (pose.translation - Vec3::new(0.5, 0.0, 0.0)).length() < 1.0e-3,
        "la roue reste sur son axe : {:?}",
        pose.translation
    );
}

/// Le temps réel d'un tick de jeu pour `trains` engrenages de rapport 0,5 sous charge, chacun dans son assembly : la
/// menante à son moteur, la menée de 4 kg freinée à 5 N·m — le bloc d'ADR-203 D2 y a ses lignes bornées, les deux
/// moteurs. Avec ou sans leur couplage, en millisecondes ; le minimum de cinq passes de 400 ticks.
fn cout_sous_charge(trains: u32, couples: bool) -> f64 {
    (0..5)
        .map(|_| {
            let mut world = monde(false);
            let fixe = bati(&mut world);
            for rang in 0..trains {
                let assembly = Handle {
                    index: rang + 1,
                    generation: 1,
                };
                let x = rang as f32 * 3.0;
                let entree = boule(&mut world, Vec3::new(x - 0.5, 0.0, 0.0), 0.10);
                let sortie = boule(&mut world, Vec3::new(x + 0.5, 0.0, 0.0), 0.10);
                let mut a = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(x - 0.5, 0.0, 0.0));
                a.motor = Some(JointMotor::Velocity {
                    speed: VITESSE,
                    max_force: 100.0,
                });
                let mut b = arbre(JointKind::Revolute, Vec3::Z, Vec3::new(x + 0.5, 0.0, 0.0));
                b.motor = moteur_de_charge(Charge::Frein(5.0));
                let a = world.add_joint(assembly, 0, fixe, entree, &a).unwrap();
                let b = world.add_joint(assembly, 1, fixe, sortie, &b).unwrap();
                if couples {
                    world
                        .add_coupling(
                            assembly,
                            0,
                            &CouplingSpec {
                                kind: CouplingKind::Gear,
                                joint_a: a,
                                joint_b: b,
                                ratio: 0.5,
                            },
                        )
                        .unwrap();
                }
            }
            let debut = std::time::Instant::now();
            for _ in 0..400 {
                world.advance(TICK);
            }
            debut.elapsed().as_secs_f64() * 1e3 / 400.0
        })
        .fold(f64::MAX, f64::min)
}

#[test]
#[ignore = "mesure : à lancer à la main, en release, la machine au calme"]
fn adr203_cout_sous_charge() {
    for trains in [16u32, 64] {
        let avec = cout_sous_charge(trains, true);
        let sans = cout_sous_charge(trains, false);
        println!(
            "ADR203 coût sous charge : {trains} engrenages freinés, {avec:.4} ms/tick avec leur couplage, {sans:.4} sans ; \
             {:.2} µs par couplage et par tick",
            (avec - sans) * 1e3 / f64::from(trains)
        );
    }
}
