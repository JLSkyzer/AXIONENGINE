//! Les couplages de C-34 (ADR-188 D1, D2) : un engrenage lie deux rotations, une crémaillère une rotation et une
//! translation, par un rapport de vitesses que le natif impose après la résolution de `rapier`.
//!
//! Le montage : un corps fixe sert de bâti ; chaque roue lui est reliée par un `Revolute` autour de son propre centre,
//! la crémaillère par un `Prismatic`. Sans gravité, un couple constant mène la roue d'entrée.

use ax_math::{Quat, Vec3};
use ax_model::dm::handle::Handle;
use ax_physics::{
    AxisMode, BodyCollider, BodyId, BodyKind, BreakThresholds, ContactMaterial, CouplingError,
    CouplingKind, CouplingSpec, JointId, JointKind, JointSpec, PhysicsConfig, PhysicsWorld, Shape,
    MAX_COUPLINGS,
};

/// Un tick de Minecraft.
const TICK: f32 = 1.0 / 20.0;
const ASSEMBLY: Handle = Handle {
    index: 1,
    generation: 1,
};
/// L'écart de rapport que l'engrenage tient (ADR-188, preuves) : un centième de la vitesse.
const TOLERANCE_RAPPORT: f32 = 0.01;

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    world.set_gravity(Vec3::ZERO);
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

/// Un corps dynamique de 65 kg environ : une boule de 0,25 bloc de rayon et de densité 1000.
fn corps(world: &mut PhysicsWorld, position: Vec3) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            position,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Ball { radius: 0.25 },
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

/// Un bâti et deux roues de même axe Z, à deux blocs l'une de l'autre, chacune sur son arbre.
struct Train {
    world: PhysicsWorld,
    entree: BodyId,
    sortie: BodyId,
    arbre_entree: JointId,
    arbre_sortie: JointId,
}

fn train() -> Train {
    let mut world = monde();
    let fixe = bati(&mut world);
    let entree = corps(&mut world, Vec3::new(-0.5, 0.0, 0.0));
    let sortie = corps(&mut world, Vec3::new(0.5, 0.0, 0.0));
    let arbre_entree = world
        .add_joint(
            ASSEMBLY,
            0,
            fixe,
            entree,
            &arbre(JointKind::Revolute, Vec3::Z, Vec3::new(-0.5, 0.0, 0.0)),
        )
        .unwrap();
    let arbre_sortie = world
        .add_joint(
            ASSEMBLY,
            1,
            fixe,
            sortie,
            &arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.5, 0.0, 0.0)),
        )
        .unwrap();
    Train {
        world,
        entree,
        sortie,
        arbre_entree,
        arbre_sortie,
    }
}

fn spin(world: &PhysicsWorld, id: BodyId) -> f32 {
    world.angular_velocity(id).unwrap().z
}

/// Mène la roue d'entrée d'un couple constant et rend, à chaque tick, `(ω_entrée, ω_sortie)`.
fn mener(train: &mut Train, ticks: usize, couple: f32) -> Vec<(f32, f32)> {
    (0..ticks)
        .map(|_| {
            train
                .world
                .apply_torque(train.entree, Vec3::new(0.0, 0.0, couple));
            train.world.advance(TICK);
            (
                spin(&train.world, train.entree),
                spin(&train.world, train.sortie),
            )
        })
        .collect()
}

#[test]
fn un_engrenage_deux_pour_un_tient_son_rapport() {
    let mut t = train();
    let id = t
        .world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: t.arbre_entree,
                joint_b: t.arbre_sortie,
                ratio: 2.0,
            },
        )
        .unwrap();
    let vitesses = mener(&mut t, 120, 40.0);
    // La roue d'entrée tourne ; la sortie tourne en sens inverse, deux fois plus vite.
    let (entree, sortie) = vitesses[119];
    assert!(entree.abs() > 1.0, "la roue d'entrée tourne : {entree}");
    // L'écart de position que le rapport laisse, une fois installé : borné, pas nul (ADR-188 D2).
    let ecart = t.world.coupling_report(id).unwrap().position_error.abs();
    println!("ADR188 engrenage 2:1 : écart de position {ecart} rad");
    assert!(ecart < 0.05, "écart de position {ecart} rad");
    let pire = vitesses
        .iter()
        .skip(5)
        .map(|(e, s)| ((s + 2.0 * e).abs()) / (2.0 * e.abs()))
        .fold(0.0f32, f32::max);
    assert!(
        pire < TOLERANCE_RAPPORT,
        "rapport tenu à {:.2} % (au plus {:.2} %)",
        pire * 100.0,
        TOLERANCE_RAPPORT * 100.0
    );
    assert!(sortie * entree < 0.0, "sens inversé : {entree} et {sortie}");
}

#[test]
fn sans_couplage_la_sortie_reste_immobile() {
    let mut t = train();
    let vitesses = mener(&mut t, 60, 40.0);
    assert!(vitesses[59].0.abs() > 1.0);
    assert!(
        vitesses[59].1.abs() < 1.0e-3,
        "rien ne mène la sortie : {}",
        vitesses[59].1
    );
}

#[test]
fn une_cremaillere_tient_son_rapport() {
    let mut world = monde();
    let fixe = bati(&mut world);
    let pignon = corps(&mut world, Vec3::ZERO);
    let chariot = corps(&mut world, Vec3::new(0.0, -0.5, 0.0));
    let arbre_pignon = world
        .add_joint(
            ASSEMBLY,
            0,
            fixe,
            pignon,
            &arbre(JointKind::Revolute, Vec3::Z, Vec3::ZERO),
        )
        .unwrap();
    let coulisse = world
        .add_joint(
            ASSEMBLY,
            1,
            fixe,
            chariot,
            &arbre(JointKind::Prismatic, Vec3::X, Vec3::new(0.0, -0.5, 0.0)),
        )
        .unwrap();
    let cremaillere = world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Rack,
                joint_a: arbre_pignon,
                joint_b: coulisse,
                ratio: 0.25,
            },
        )
        .unwrap();
    let mut pire = 0.0f32;
    for tick in 0..120 {
        world.apply_torque(pignon, Vec3::new(0.0, 0.0, 30.0));
        world.advance(TICK);
        let omega = spin(&world, pignon);
        let v = world.velocity(chariot).unwrap().x;
        if tick >= 5 {
            pire = pire.max((v - 0.25 * omega).abs() / (0.25 * omega.abs()));
        }
    }
    assert!(
        world.velocity(chariot).unwrap().x.abs() > 0.1,
        "le chariot avance"
    );
    assert!(
        pire < TOLERANCE_RAPPORT,
        "rapport tenu à {:.2} %",
        pire * 100.0
    );
    // La position aussi : le chariot a fait un quart du chemin du pignon, à l'écart que le rapport laisse près.
    let ecart = world
        .coupling_report(cremaillere)
        .unwrap()
        .position_error
        .abs();
    println!("ADR188 crémaillère : écart de position {ecart} bloc");
    assert!(ecart < 0.05, "écart de position {ecart} bloc");
}

#[test]
fn deux_executions_donnent_les_memes_bits() {
    let mesure = || {
        let mut t = train();
        t.world
            .add_coupling(
                ASSEMBLY,
                0,
                &CouplingSpec {
                    kind: CouplingKind::Gear,
                    joint_a: t.arbre_entree,
                    joint_b: t.arbre_sortie,
                    ratio: 2.0,
                },
            )
            .unwrap();
        let vitesses = mener(&mut t, 200, 40.0);
        let pose = t.world.pose(t.sortie).unwrap();
        (
            vitesses
                .iter()
                .map(|(e, s)| (e.to_bits(), s.to_bits()))
                .collect::<Vec<_>>(),
            pose.rotation.to_array().map(f32::to_bits),
        )
    };
    assert_eq!(mesure(), mesure(), "C-16 : bit pour bit");
}

#[test]
fn un_couplage_mal_forme_est_refuse() {
    let mut t = train();
    let fixe_a_part = bati(&mut t.world);
    let chariot = corps(&mut t.world, Vec3::new(0.0, 2.0, 0.0));
    let coulisse = t
        .world
        .add_joint(
            ASSEMBLY,
            2,
            fixe_a_part,
            chariot,
            &arbre(JointKind::Prismatic, Vec3::X, Vec3::new(0.0, 2.0, 0.0)),
        )
        .unwrap();
    let engrenage = |ratio: f32, a: JointId, b: JointId| CouplingSpec {
        kind: CouplingKind::Gear,
        joint_a: a,
        joint_b: b,
        ratio,
    };
    let (a, b) = (t.arbre_entree, t.arbre_sortie);
    assert_eq!(
        t.world
            .add_coupling(ASSEMBLY, 0, &engrenage(0.0, a, b))
            .unwrap_err(),
        CouplingError::InvalidRatio
    );
    assert_eq!(
        t.world
            .add_coupling(ASSEMBLY, 0, &engrenage(f32::NAN, a, b))
            .unwrap_err(),
        CouplingError::InvalidRatio
    );
    assert_eq!(
        t.world
            .add_coupling(ASSEMBLY, 0, &engrenage(5000.0, a, b))
            .unwrap_err(),
        CouplingError::InvalidRatio
    );
    assert_eq!(
        t.world
            .add_coupling(ASSEMBLY, 0, &engrenage(2.0, a, a))
            .unwrap_err(),
        CouplingError::SameJoint
    );
    assert_eq!(
        t.world
            .add_coupling(ASSEMBLY, 0, &engrenage(2.0, a, coulisse))
            .unwrap_err(),
        CouplingError::IncompatibleKinds,
        "un engrenage lie deux rotations"
    );
    let cremaillere = CouplingSpec {
        kind: CouplingKind::Rack,
        joint_a: a,
        joint_b: b,
        ratio: 0.25,
    };
    assert_eq!(
        t.world.add_coupling(ASSEMBLY, 0, &cremaillere).unwrap_err(),
        CouplingError::IncompatibleKinds,
        "une crémaillère lie une rotation et une translation"
    );
    let autre = Handle {
        index: 2,
        generation: 1,
    };
    assert_eq!(
        t.world
            .add_coupling(autre, 0, &engrenage(2.0, a, b))
            .unwrap_err(),
        CouplingError::DifferentAssembly,
        "les deux joints sont ceux de l'assembly du couplage"
    );
    // Un joint retiré avec son assembly n'existe plus.
    let ephemere = Handle {
        index: 3,
        generation: 1,
    };
    let d_avant = t
        .world
        .add_joint(
            ephemere,
            0,
            fixe_a_part,
            chariot,
            &arbre(JointKind::Revolute, Vec3::Z, Vec3::new(0.0, 2.0, 0.0)),
        )
        .unwrap();
    t.world.remove_assembly_joints(ephemere);
    assert_eq!(
        t.world
            .add_coupling(ASSEMBLY, 0, &engrenage(2.0, a, d_avant))
            .unwrap_err(),
        CouplingError::MissingJoint
    );
}

#[test]
fn au_plus_seize_couplages_par_assembly() {
    let mut t = train();
    let spec = CouplingSpec {
        kind: CouplingKind::Gear,
        joint_a: t.arbre_entree,
        joint_b: t.arbre_sortie,
        ratio: 1.0,
    };
    for rang in 0..MAX_COUPLINGS {
        t.world
            .add_coupling(ASSEMBLY, u16::try_from(rang).unwrap(), &spec)
            .unwrap();
    }
    assert_eq!(
        t.world.add_coupling(ASSEMBLY, 99, &spec).unwrap_err(),
        CouplingError::TooMany
    );
}

#[test]
fn les_couplages_partent_avec_les_joints_de_leur_assembly() {
    let mut t = train();
    let spec = CouplingSpec {
        kind: CouplingKind::Gear,
        joint_a: t.arbre_entree,
        joint_b: t.arbre_sortie,
        ratio: 2.0,
    };
    let id = t.world.add_coupling(ASSEMBLY, 4, &spec).unwrap();
    assert_eq!(t.world.coupling_assembly(id), Some((ASSEMBLY, 4)));
    assert!(t.world.coupling_report(id).is_some());
    t.world.remove_assembly_joints(ASSEMBLY);
    assert!(
        t.world.coupling_report(id).is_none(),
        "le couplage a disparu avec ses joints"
    );
}

/// ADR-188 D2 : un couplage posé sur des roues qui ont déjà tourné tient la position qu'il trouve, il ne ramène pas la
/// sortie vers un zéro qu'elle n'a jamais eu.
#[test]
fn un_couplage_pose_en_route_tient_la_position_qu_il_trouve() {
    let mut t = train();
    mener(&mut t, 30, 40.0);
    let id = t
        .world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: t.arbre_entree,
                joint_b: t.arbre_sortie,
                ratio: 2.0,
            },
        )
        .unwrap();
    // L'entrée a tourné : le couplage trouve un angle qui n'est pas nul, qu'il doit garder.
    let depart = angle(&t.world, t.entree);
    assert!(
        depart.abs() > 0.5,
        "l'entrée a tourné avant le couplage : {depart} rad"
    );
    let mut derniers = [depart, angle(&t.world, t.sortie)];
    let mut chemins = [0.0f32; 2];
    for _ in 0..60 {
        mener(&mut t, 1, 40.0);
        for (rang, roue) in [t.entree, t.sortie].into_iter().enumerate() {
            let a = angle(&t.world, roue);
            let d = a - derniers[rang];
            chemins[rang] += d - core::f32::consts::TAU * (d / core::f32::consts::TAU).round();
            derniers[rang] = a;
        }
    }
    let ecart = t.world.coupling_report(id).unwrap().position_error.abs();
    assert!(ecart < 0.05, "écart de position {ecart} rad");
    // La sortie a fait deux fois le chemin de l'entrée depuis la pose, à l'envers : elle n'a pas couru vers un zéro.
    assert!(
        (chemins[1] + 2.0 * chemins[0]).abs() < 0.1,
        "chemins depuis la pose : entrée {}, sortie {}",
        chemins[0],
        chemins[1]
    );
}

/// L'angle d'une roue autour de z, en radians.
fn angle(world: &PhysicsWorld, id: BodyId) -> f32 {
    let q = world.pose(id).unwrap().rotation;
    2.0 * q.z.atan2(q.w)
}

/// ADR-201 D2 : un joint rompu rompt son couplage, que le rapport et l'état de `SIM_OUT` disent.
#[test]
fn un_joint_rompu_se_dit_dans_l_etat_du_couplage() {
    let (mut t, id) = train_couple(2.0);
    mener(&mut t, 10, 40.0);
    assert!(!t.world.coupling_report(id).unwrap().broken);
    assert_eq!(t.world.coupling_states()[0].flags, 0);
    assert!(t.world.break_joint(t.arbre_sortie));
    mener(&mut t, 1, 40.0);
    assert!(
        t.world.coupling_report(id).unwrap().broken,
        "le couplage est rompu"
    );
    let etats = t.world.coupling_states();
    assert_eq!(etats.len(), 1, "l'entrée, menée, tient l'assembly éveillée");
    assert_eq!(
        etats[0].flags & ax_model::dm::joints::coupling_state_flags::BROKEN,
        ax_model::dm::joints::coupling_state_flags::BROKEN,
        "l'état le dit"
    );
}

/// ADR-201 D2 : une assembly endormie ne rapporte pas ses couplages — `SIM_OUT` ne porte que les éveillées, et Java garde
/// leur dernier état.
#[test]
fn une_assembly_endormie_ne_rapporte_pas_ses_couplages() {
    let (mut t, _) = train_couple(2.0);
    mener(&mut t, 10, 40.0);
    assert_eq!(
        t.world.coupling_states().len(),
        1,
        "éveillée, elle rapporte"
    );
    // La gestion d'activité l'endort (22.4) : ses roues ne bougent plus, son couplage n'a rien à dire.
    t.world.suspend_assembly(t.entree);
    t.world.suspend_assembly(t.sortie);
    assert_eq!(t.world.is_sleeping(t.entree), Some(true));
    assert!(
        t.world.coupling_states().is_empty(),
        "endormie, elle ne rapporte rien"
    );
}

/// Un engrenage de rapport `base` sur le train d'essai.
fn train_couple(base: f32) -> (Train, ax_physics::CouplingId) {
    let mut t = train();
    let id = t
        .world
        .add_coupling(
            ASSEMBLY,
            0,
            &CouplingSpec {
                kind: CouplingKind::Gear,
                joint_a: t.arbre_entree,
                joint_b: t.arbre_sortie,
                ratio: base,
            },
        )
        .unwrap();
    (t, id)
}

/// Les rapports d'une assembly : `magnitude` au rang 0, NaN ailleurs.
fn regler(magnitude: f32) -> [f32; MAX_COUPLINGS] {
    let mut rapports = [f32::NAN; MAX_COUPLINGS];
    rapports[0] = magnitude;
    rapports
}

#[test]
fn un_rapport_regle_en_route_est_tenu_aussitot() {
    // ADR-188 D5 : le rapport change sans que le couplage rattrape l'écart de position que l'ancien aurait laissé.
    let (mut t, id) = train_couple(2.0);
    mener(&mut t, 60, 40.0);
    assert_ne!(t.world.coupling_report(id).unwrap().position_error, 0.0);
    assert_eq!(t.world.set_coupling_ratios(ASSEMBLY, &regler(3.0)), 1);
    assert_eq!(t.world.coupling_ratio(id), Some(3.0));
    assert_eq!(
        t.world.coupling_report(id).unwrap().position_error,
        0.0,
        "le nouveau rapport repart de la position d'aujourd'hui"
    );
    let vitesses = mener(&mut t, 90, 40.0);
    let pire = vitesses
        .iter()
        .skip(3)
        .map(|(e, s)| ((s + 3.0 * e).abs()) / (3.0 * e.abs()))
        .fold(0.0f32, f32::max);
    assert!(
        pire < TOLERANCE_RAPPORT,
        "le nouveau rapport est tenu à {:.2} %",
        pire * 100.0
    );
    let ecart = t.world.coupling_report(id).unwrap().position_error.abs();
    assert!(ecart < 0.05, "écart de position {ecart} rad, sans saut");
}

#[test]
fn le_signe_de_la_fiche_ne_change_pas_et_nan_la_rend() {
    // Un engrenage de rapport −2 tourne dans le même sens : la valeur absolue réglée garde ce sens.
    let (mut t, id) = train_couple(-2.0);
    assert_eq!(t.world.set_coupling_ratios(ASSEMBLY, &regler(3.0)), 1);
    assert_eq!(t.world.coupling_ratio(id), Some(-3.0));
    // Hors de 0,001 à 1000, ou non fini : la fiche.
    for invalide in [0.0, 0.0005, 5000.0, f32::INFINITY, -3.0, f32::NAN] {
        t.world.set_coupling_ratios(ASSEMBLY, &regler(3.0));
        t.world.set_coupling_ratios(ASSEMBLY, &regler(invalide));
        assert_eq!(t.world.coupling_ratio(id), Some(-2.0), "{invalide}");
    }
    // Une assembly inconnue, ou sans couplage, ne change rien.
    let autre = Handle {
        index: 9,
        generation: 1,
    };
    assert_eq!(t.world.set_coupling_ratios(autre, &regler(3.0)), 0);
}

#[test]
fn un_rapport_regle_donne_les_memes_bits() {
    let mesure = || {
        let (mut t, _) = train_couple(2.0);
        mener(&mut t, 40, 40.0);
        t.world.set_coupling_ratios(ASSEMBLY, &regler(0.5));
        mener(&mut t, 40, 40.0)
            .into_iter()
            .map(|(e, s)| (e.to_bits(), s.to_bits()))
            .collect::<Vec<_>>()
    };
    assert_eq!(mesure(), mesure());
}

/// Le temps réel d'un tick de jeu pour `trains` réducteurs menés, chacun dans son assembly, avec ou sans leur engrenage,
/// en millisecondes ; le minimum de cinq passes de 400 ticks.
fn cout_des_reducteurs(trains: u32, couples: bool) -> f64 {
    (0..5)
        .map(|_| {
            let mut world = monde();
            let fixe = bati(&mut world);
            let mut entrees = Vec::new();
            for rang in 0..trains {
                let assembly = Handle {
                    index: rang + 1,
                    generation: 1,
                };
                let x = rang as f32 * 3.0;
                let entree = corps(&mut world, Vec3::new(x - 0.5, 0.0, 0.0));
                let sortie = corps(&mut world, Vec3::new(x + 0.5, 0.0, 0.0));
                let a = world
                    .add_joint(
                        assembly,
                        0,
                        fixe,
                        entree,
                        &arbre(JointKind::Revolute, Vec3::Z, Vec3::new(x - 0.5, 0.0, 0.0)),
                    )
                    .unwrap();
                let b = world
                    .add_joint(
                        assembly,
                        1,
                        fixe,
                        sortie,
                        &arbre(JointKind::Revolute, Vec3::Z, Vec3::new(x + 0.5, 0.0, 0.0)),
                    )
                    .unwrap();
                if couples {
                    world
                        .add_coupling(
                            assembly,
                            0,
                            &CouplingSpec {
                                kind: CouplingKind::Gear,
                                joint_a: a,
                                joint_b: b,
                                ratio: 2.0,
                            },
                        )
                        .unwrap();
                }
                entrees.push(entree);
            }
            let debut = std::time::Instant::now();
            for _ in 0..400 {
                for entree in &entrees {
                    world.apply_torque(*entree, Vec3::new(0.0, 0.0, 40.0));
                }
                world.advance(TICK);
            }
            debut.elapsed().as_secs_f64() * 1e3 / 400.0
        })
        .fold(f64::MAX, f64::min)
}

#[test]
#[ignore = "mesure : à lancer à la main, en release, la machine au calme"]
fn adr188_cout_des_couplages() {
    for trains in [16u32, 64] {
        let avec = cout_des_reducteurs(trains, true);
        let sans = cout_des_reducteurs(trains, false);
        println!(
            "ADR188 coût : {trains} réducteurs menés, {avec:.4} ms/tick avec leur engrenage, {sans:.4} sans ; \
             {:.2} µs par couplage et par tick",
            (avec - sans) * 1e3 / f64::from(trains)
        );
    }
}
