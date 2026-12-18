//! ADR-153 D3, D4 : une assembly rechargée reprend l'état que sa sauvegarde a gardé — la pose et les
//! vitesses de chaque corps, ses joints rompus ou grippés —, sans événement, et naît endormie comme la
//! gestion d'activité endort : ses vitesses gelées, rendues à son réveil.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::joints::joint_state_flags;
use ax_model::dm::physics::{body_state_flags, event_kind, BodyDesc, BodyState};
use ax_physics::{
    AssemblyBody, AssemblyJoint, AxisMode, BodyCollider, BodyId, BodyKind, BreakThresholds,
    CollisionGroups, ContactMaterial, Handle, Jam, JointKind, JointSpec, SavedBody, SavedJoint,
    Shape, SimDriver, SimSettings,
};

const ASSEMBLY: Handle = Handle {
    index: 7,
    generation: 1,
};

const TICK: f32 = 1.0 / 20.0;

fn boite() -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.5; 3],
        },
        density: 1000.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

fn corps(node: u32, translation: Vec3) -> AssemblyBody {
    AssemblyBody {
        node,
        translation,
        rotation: Quat::IDENTITY,
        kind: BodyKind::Dynamic,
        colliders: vec![boite()],
        desc: BodyDesc::undeclared(2),
    }
}

/// Un pilote sans gravité en dimension 0.
fn pilote() -> SimDriver {
    let mut driver = SimDriver::with_settings(SimSettings {
        simulation_radius: 64.0,
        max_active_bodies: 2048,
        ..SimSettings::default()
    });
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    driver
}

fn rompus(etat: &ax_physics::state::AssemblyState) -> Vec<bool> {
    etat.joints.iter().map(|joint| joint.broken).collect()
}

fn joint(kind: JointKind, ancre_b: Vec3, jam: Option<Jam>) -> JointSpec {
    JointSpec {
        kind,
        frame_a: (Vec3::ZERO, Quat::IDENTITY),
        frame_b: (-ancre_b, Quat::IDENTITY),
        limits: jam.as_ref().map(|_| [-1.0, 1.0]),
        motor: None,
        friction: None,
        breaking: BreakThresholds::NONE,
        axes: [AxisMode::Locked; 6],
        max_length: 0.0,
        rest_length: 0.0,
        stiffness: 0.0,
        damping: 0.0,
        collide: false,
        jam,
    }
}

/// Trois corps — la racine, `b` à deux blocs sur une charnière grippable, `c` à deux blocs de l'autre
/// côté, soudé — à (0, 64, 0).
fn creer(driver: &mut SimDriver) -> Vec<BodyId> {
    let joints = [
        AssemblyJoint {
            index: 0,
            body_a: 0,
            body_b: 1,
            spec: joint(
                JointKind::Revolute,
                Vec3::new(2.0, 0.0, 0.0),
                Some(Jam {
                    curve: vec![[0.1, 0.5]],
                    friction: 0.0,
                }),
            ),
        },
        AssemblyJoint {
            index: 1,
            body_a: 0,
            body_b: 2,
            spec: joint(JointKind::Fixed, Vec3::new(-2.0, 0.0, 0.0), None),
        },
    ];
    driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            WorldTransform {
                position: [0.0, 64.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            &[
                corps(0, Vec3::ZERO),
                corps(1, Vec3::new(2.0, 0.0, 0.0)),
                corps(2, Vec3::new(-2.0, 0.0, 0.0)),
            ],
            &joints,
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("trois boîtes valides")
}

/// L'état sauvegardé : chaque corps ailleurs que sa pose de repos, chacun à sa vitesse.
fn sauvegarde() -> Vec<SavedBody> {
    let tourne = Quat::from_rotation_y(0.5);
    vec![
        SavedBody {
            position: DVec3::new(10.25, 70.5, -3.125),
            rotation: tourne,
            linear: Vec3::new(3.0, 0.0, 0.0),
            angular: Vec3::new(0.0, 0.25, 0.0),
        },
        SavedBody {
            position: DVec3::new(12.0, 70.5, -2.0),
            rotation: tourne,
            linear: Vec3::new(3.0, 0.5, 0.0),
            angular: Vec3::new(0.0, 0.25, 0.0),
        },
        SavedBody {
            position: DVec3::new(8.5, 70.5, -4.25),
            rotation: tourne,
            linear: Vec3::new(3.0, -0.5, 0.0),
            angular: Vec3::new(0.0, 0.25, 0.0),
        },
    ]
}

fn etat(driver: &SimDriver, node: u32) -> BodyState {
    *driver
        .collect_reports()
        .states
        .iter()
        .find(|state| state.handle == ASSEMBLY && state.node == node)
        .expect("le corps est rapporté")
}

#[test]
fn adr153_d3_chaque_corps_reprend_sa_pose_et_ses_vitesses() {
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    let gardes = sauvegarde();
    assert!(driver.restore_assembly(0, ASSEMBLY, &corps_crees, &gardes, &[]));

    for (node, garde) in gardes.iter().enumerate() {
        let lu = etat(&driver, u32::try_from(node).unwrap());
        assert_eq!(
            lu.position,
            garde.position.to_array(),
            "position du corps {node}"
        );
        assert_eq!(
            lu.rotation,
            garde.rotation.to_array(),
            "rotation du corps {node}"
        );
        assert_eq!(
            lu.lin_vel,
            garde.linear.to_array(),
            "vitesse du corps {node}"
        );
        assert_eq!(
            lu.ang_vel,
            garde.angular.to_array(),
            "vitesse angulaire du corps {node}"
        );
    }
}

#[test]
fn adr153_d4_une_assembly_chargee_nait_endormie_et_se_reveille_a_ses_vitesses() {
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    let gardes = sauvegarde();
    driver.restore_assembly(0, ASSEMBLY, &corps_crees, &gardes, &[]);
    driver.suspend_assembly(ASSEMBLY);

    // Endormie : chaque corps dit SUSPENDED, ses vitesses nulles dans l'état, et ne bouge pas.
    driver.set_observers(0, &[]);
    driver.manage_activity();
    driver.advance_all(TICK);
    for (node, garde) in gardes.iter().enumerate() {
        let lu = etat(&driver, u32::try_from(node).unwrap());
        let attendu = body_state_flags::SLEEPING | body_state_flags::SUSPENDED;
        assert_eq!(lu.flags & attendu, attendu, "corps {node} endormi de force");
        assert_eq!(lu.lin_vel, [0.0; 3], "vitesses gelées, nulles dans l'état");
        assert_eq!(lu.position, garde.position.to_array(), "immobile");
    }

    // Un joueur à portée : la gestion d'activité la réveille, à ses vitesses.
    driver.set_observers(0, &[DVec3::new(10.0, 70.0, -3.0)]);
    driver.manage_activity();
    for (node, garde) in gardes.iter().enumerate() {
        let lu = etat(&driver, u32::try_from(node).unwrap());
        assert_eq!(
            lu.flags & body_state_flags::SUSPENDED,
            0,
            "corps {node} réveillé"
        );
        assert_eq!(
            lu.lin_vel,
            garde.linear.to_array(),
            "vitesse du corps {node} rendue"
        );
    }
    driver.advance_all(TICK);
    let racine = etat(&driver, 0);
    assert!(
        racine.position[0] > gardes[0].position.x + 0.1,
        "la racine reprend sa course : x = {}",
        racine.position[0]
    );
}

#[test]
fn adr153_d3_un_joint_restaure_rompu_ou_grippe_ne_s_annonce_pas() {
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    let gardes = sauvegarde();
    let joints = [
        SavedJoint {
            broken: false,
            misalignment: 0.1,
        },
        SavedJoint {
            broken: true,
            misalignment: 0.0,
        },
    ];
    assert!(driver.restore_assembly(0, ASSEMBLY, &corps_crees, &gardes, &joints));
    driver.suspend_assembly(ASSEMBLY);

    // Endormie, elle rapporte quand même ses joints au premier tick, une fois.
    driver.set_observers(0, &[]);
    driver.manage_activity();
    driver.advance_all(TICK);
    let reports = driver.collect_reports();
    let etats: Vec<_> = reports
        .joints
        .iter()
        .filter(|state| state.handle == ASSEMBLY)
        .collect();
    assert_eq!(etats.len(), 2, "les deux joints rapportés une fois");
    assert_eq!(
        etats[0].flags,
        joint_state_flags::JAMMED,
        "la charnière grippée"
    );
    assert!(
        (etats[0].fraction - 0.5).abs() < 1e-6,
        "à mi-plage : {}",
        etats[0].fraction
    );
    assert_eq!(
        etats[1].flags,
        joint_state_flags::BROKEN,
        "la soudure rompue"
    );

    let annonces: Vec<_> = driver
        .drain_events()
        .into_iter()
        .filter(|event| {
            event.kind == event_kind::JOINT_BROKEN || event.kind == event_kind::JOINT_JAMMED
        })
        .collect();
    assert!(
        annonces.is_empty(),
        "un état rendu ne s'annonce pas : {annonces:?}"
    );

    driver.advance_all(TICK);
    assert!(
        driver
            .collect_reports()
            .joints
            .iter()
            .all(|state| state.handle != ASSEMBLY),
        "endormie, elle ne les rapporte plus"
    );
}

#[test]
fn adr153_d3_un_etat_sans_un_corps_par_corps_est_refuse_sans_effet() {
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    let avant = etat(&driver, 1);
    assert!(!driver.restore_assembly(0, ASSEMBLY, &corps_crees, &sauvegarde()[..2], &[]));
    assert_eq!(etat(&driver, 1), avant, "rien n'a bougé");
}

/// Une porte : un montant fixe, et un battant dynamique sur une charnière.
fn creer_porte(driver: &mut SimDriver) -> Vec<BodyId> {
    let mut montant = corps(0, Vec3::ZERO);
    montant.kind = BodyKind::Static;
    montant.desc = BodyDesc::undeclared(0);
    let gond = AssemblyJoint {
        index: 0,
        body_a: 0,
        body_b: 1,
        spec: joint(JointKind::Revolute, Vec3::new(1.0, 0.0, 0.0), None),
    };
    driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            WorldTransform {
                position: [0.0, 64.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            &[montant, corps(1, Vec3::new(1.0, 0.0, 0.0))],
            &[gond],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("un montant et un battant valides")
}

#[test]
fn adr153_d4_une_assembly_a_racine_fixe_naît_endormie_et_se_reveille() {
    let mut driver = pilote();
    creer_porte(&mut driver);
    driver.suspend_assembly(ASSEMBLY);
    driver.set_observers(0, &[]);
    driver.manage_activity();
    driver.advance_all(TICK);
    assert_ne!(
        etat(&driver, 1).flags & body_state_flags::SUSPENDED,
        0,
        "le battant dort, gelé"
    );

    driver.set_observers(0, &[DVec3::new(0.0, 64.0, 0.0)]);
    let rapport = driver.manage_activity();
    assert_eq!(rapport.woken, 2, "l'assembly entière, réveillée à portée");
    assert_eq!(
        etat(&driver, 1).flags & body_state_flags::SUSPENDED,
        0,
        "le battant réveillé"
    );

    // R-612 : hors de portée de tout joueur, elle s'endort de nouveau.
    driver.set_observers(0, &[DVec3::new(500.0, 64.0, 0.0)]);
    let rapport = driver.manage_activity();
    assert_eq!(rapport.slept_by_radius, 2, "endormie hors de portée");
}

#[test]
fn adr153_d4_a_portee_d_un_joueur_elle_est_reveillee_par_la_gestion_d_activite() {
    // Un joueur déjà à portée au premier tick : née endormie, l'assembly est réveillée par la gestion
    // d'activité, qui la compte, à ses vitesses ; sans ce sommeil de naissance, rien ne serait réveillé.
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    let gardes = sauvegarde();
    driver.restore_assembly(0, ASSEMBLY, &corps_crees, &gardes, &[]);
    driver.suspend_assembly(ASSEMBLY);
    driver.set_observers(0, &[DVec3::new(10.0, 70.0, -3.0)]);
    let rapport = driver.manage_activity();
    assert_eq!(rapport.woken, 3, "ses trois corps réveillés");
    assert_eq!(rapport.slept_by_radius, 0);
    assert_eq!(etat(&driver, 0).lin_vel, gardes[0].linear.to_array());
}

/// Fait avancer le pilote d'un tick, un observateur au milieu de l'assembly : elle reste éveillée.
fn tick(driver: &mut SimDriver) {
    driver.set_observers(0, &[DVec3::new(0.0, 64.0, 0.0)]);
    driver.manage_activity();
    driver.advance_all(TICK);
}

#[test]
fn adr168_d1_l_etat_complet_fait_l_aller_retour_au_bit_pres() {
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    driver.restore_assembly(0, ASSEMBLY, &corps_crees, &sauvegarde(), &[]);
    for _ in 0..5 {
        tick(&mut driver);
    }
    let exporte = driver
        .export_assembly_state(ASSEMBLY)
        .expect("assembly vivante");
    assert_eq!(exporte.len() % 8, 0, "un bloc aligné sur 8");
    let lu = ax_physics::state::AssemblyState::decode(&exporte).expect("un bloc lisible");
    assert_eq!(lu.bodies.len(), 3);
    assert_eq!(rompus(&lu), vec![false, false]);
    assert!(lu.vehicle.is_none());
    assert_eq!(lu.encode(), exporte, "relu puis réécrit : les mêmes octets");

    // Restaurer l'état présent ne change rien ; restaurer un état d'avant rend chaque corps à sa pose d'alors.
    driver
        .import_assembly_state(ASSEMBLY, &exporte)
        .expect("le même état");
    assert_eq!(driver.export_assembly_state(ASSEMBLY).unwrap(), exporte);
    for _ in 0..10 {
        tick(&mut driver);
    }
    assert_ne!(
        driver.export_assembly_state(ASSEMBLY).unwrap(),
        exporte,
        "les corps ont bougé"
    );
    driver
        .import_assembly_state(ASSEMBLY, &exporte)
        .expect("l'état d'avant");
    assert_eq!(
        driver.export_assembly_state(ASSEMBLY).unwrap(),
        exporte,
        "rendu au bit près"
    );
}

#[test]
fn adr168_d1_un_etat_qui_ne_convient_pas_est_refuse_sans_rien_changer() {
    use ax_physics::state::StateError;
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    driver.restore_assembly(0, ASSEMBLY, &corps_crees, &sauvegarde(), &[]);
    tick(&mut driver);
    let exporte = driver.export_assembly_state(ASSEMBLY).unwrap();
    let refus = |driver: &mut SimDriver, octets: &[u8]| {
        driver.import_assembly_state(ASSEMBLY, octets).unwrap_err()
    };

    assert_eq!(
        refus(&mut driver, &exporte[..exporte.len() - 8]),
        StateError::Length
    );
    let mut version = exporte.clone();
    // La version d'avant tangage, roulis et lacet (ADR-208 D3) n'est plus lue.
    version[0] = 8;
    assert_eq!(refus(&mut driver, &version), StateError::Version(8));
    // Le premier corps suit l'en-tête (32 octets depuis le bloc 12 réuni, A167).
    let entete = ax_physics::state::HEADER_BYTES;
    let mut infini = exporte.clone();
    infini[entete..entete + 8].copy_from_slice(&f64::NAN.to_le_bytes());
    assert_eq!(refus(&mut driver, &infini), StateError::NotFinite);
    let mut tordu = exporte.clone();
    tordu[entete + 24..entete + 28].copy_from_slice(&2.0f32.to_le_bytes());
    assert_eq!(refus(&mut driver, &tordu), StateError::Rotation);
    let mut deux = ax_physics::state::AssemblyState::decode(&exporte).unwrap();
    deux.bodies.pop();
    assert_eq!(refus(&mut driver, &deux.encode()), StateError::Mismatch);
    assert_eq!(
        driver
            .import_assembly_state(
                Handle {
                    index: 99,
                    generation: 1
                },
                &exporte
            )
            .unwrap_err(),
        StateError::UnknownAssembly
    );
    assert_eq!(
        driver.export_assembly_state(ASSEMBLY).unwrap(),
        exporte,
        "aucun refus n'a rien changé"
    );
}

#[test]
fn adr168_d1_un_joint_rompu_se_rompt_et_ne_se_recoud_pas() {
    use ax_physics::state::StateError;
    let mut driver = pilote();
    let corps_crees = creer(&mut driver);
    driver.restore_assembly(0, ASSEMBLY, &corps_crees, &sauvegarde(), &[]);
    tick(&mut driver);
    let intact = driver.export_assembly_state(ASSEMBLY).unwrap();
    let mut rompu = ax_physics::state::AssemblyState::decode(&intact).unwrap();
    rompu.joints[1].broken = true;
    driver
        .import_assembly_state(ASSEMBLY, &rompu.encode())
        .expect("le serveur l'a rompu : il se rompt");
    let lu =
        ax_physics::state::AssemblyState::decode(&driver.export_assembly_state(ASSEMBLY).unwrap())
            .unwrap();
    assert_eq!(rompus(&lu), vec![false, true]);
    assert_eq!(
        driver.import_assembly_state(ASSEMBLY, &intact).unwrap_err(),
        StateError::Irreconcilable,
        "rompu ici, intact dans l'état : l'assembly doit se recréer"
    );
}

#[test]
fn adr168_d1_le_monde_predit_avance_le_client_qui_interpole_non() {
    for (mode, avance) in [
        (ax_physics::SimMode::ClientPredicted, true),
        (ax_physics::SimMode::Client, false),
    ] {
        let mut driver = pilote();
        driver.set_mode(mode);
        let corps_crees = creer(&mut driver);
        driver.restore_assembly(0, ASSEMBLY, &corps_crees, &sauvegarde(), &[]);
        let avant = driver.export_assembly_state(ASSEMBLY).unwrap();
        tick(&mut driver);
        assert_eq!(
            driver.export_assembly_state(ASSEMBLY).unwrap() != avant,
            avance,
            "{mode:?}"
        );
    }
}

/// Le plus grand écart d'orientation, en radians, entre les corps de deux états.
fn ecart_d_orientation(a: &[u8], b: &[u8]) -> f32 {
    let (a, b) = (
        ax_physics::state::AssemblyState::decode(a).unwrap(),
        ax_physics::state::AssemblyState::decode(b).unwrap(),
    );
    a.bodies
        .iter()
        .zip(&b.bodies)
        // Petit angle : deux fois la partie vectorielle de la rotation relative, exacte là où `acos` ne l'est plus.
        .map(|(a, b)| 2.0 * (a.rotation.inverse() * b.rotation).xyz().length())
        .fold(0.0, f32::max)
}

/// Un réducteur à deux étages dont la definition déclare ses couplages dans le désordre : le rang 1 avant le rang 0.
fn creer_reducteur_a_deux_etages(driver: &mut SimDriver) {
    let axe = Quat::from_rotation_arc(Vec3::X, Vec3::Z);
    let arbre = |ancre: Vec3, moteur: bool| JointSpec {
        frame_a: (ancre, axe),
        frame_b: (Vec3::ZERO, axe),
        motor: moteur.then_some(ax_physics::JointMotor::Velocity {
            speed: 3.0,
            // Le train ramène 6 850 kg·m² sur l'arbre moteur : depuis qu'il sent la charge (ADR-203), 400 N·m ne le
            // menaient qu'à 0,02 rad/s, sous le seuil de sommeil, et l'assembly s'endormait.
            max_force: 40_000.0,
        }),
        ..joint(JointKind::Revolute, Vec3::ZERO, None)
    };
    let bati = AssemblyBody {
        kind: BodyKind::Static,
        desc: BodyDesc::undeclared(0),
        ..corps(0, Vec3::ZERO)
    };
    let roues = [-2.0f32, 0.0, 2.0];
    let couplage =
        |index: u16, joint_a: u16, joint_b: u16, ratio: f32| ax_physics::AssemblyCoupling {
            index,
            kind: ax_physics::CouplingKind::Gear,
            joint_a,
            joint_b,
            ratio,
        };
    driver
        .create_assembly_bodies_coupled(
            0,
            ASSEMBLY,
            WorldTransform {
                position: [0.0, 64.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            &[
                bati,
                corps(1, Vec3::new(roues[0], 0.0, 0.0)),
                corps(2, Vec3::new(roues[1], 0.0, 0.0)),
                corps(3, Vec3::new(roues[2], 0.0, 0.0)),
            ],
            &[0u16, 1, 2].map(|rang| AssemblyJoint {
                index: rang,
                body_a: 0,
                body_b: usize::from(rang) + 1,
                spec: arbre(Vec3::new(roues[usize::from(rang)], 0.0, 0.0), rang == 0),
            }),
            &[couplage(1, 1, 2, 3.0), couplage(0, 0, 1, 2.0)],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("un réducteur valide");
}

#[test]
fn adr201_d1_l_etat_range_les_couplages_dans_l_ordre_de_la_definition() {
    let mut serveur = pilote();
    creer_reducteur_a_deux_etages(&mut serveur);
    for _ in 0..30 {
        tick(&mut serveur);
    }
    let lu = ax_physics::state::AssemblyState::decode(
        &serveur
            .export_assembly_state(ASSEMBLY)
            .expect("assembly vivante"),
    )
    .expect("un bloc lisible");
    let etats = serveur.world_mut(0).expect("le monde").coupling_states();
    assert_eq!(etats.len(), 2, "les deux couplages sont rapportés");
    assert_ne!(
        etats[0].position_error, etats[1].position_error,
        "deux écarts distincts : l'ordre se voit"
    );
    // Les deux étages partagent l'arbre du milieu et se résolvent l'un après l'autre (ADR-203) : le second garde un
    // écart de vitesse stable, que l'état rapporte.
    let second = etats
        .iter()
        .find(|etat| etat.index == 1)
        .expect("le second étage");
    assert!(
        second.velocity_error.abs() > 1.0e-4,
        "l'écart de vitesse du second étage est rapporté : {}",
        second.velocity_error
    );
    for etat in &etats {
        assert_eq!(
            lu.couplings[usize::from(etat.index)],
            etat.position_error,
            "l'écart du couplage de rang {} est à son rang dans l'état",
            etat.index
        );
    }
}

#[test]
fn adr201_d1_un_client_qui_restaure_un_reducteur_le_rejoue_comme_le_serveur() {
    // Le serveur mène le réducteur depuis sa création. Un couplage seul se tient au solveur, en bloc avec ses joints
    // (ADR-203) : son écart reste de l'ordre de 10⁻⁷ rad. Deux étages partagent l'arbre du milieu et se résolvent l'un
    // après l'autre : le second garde un écart de position, que la correction de dérive tient. Le client, lui, crée
    // l'assembly plus tard et restaure l'état du serveur : sans l'écart de chaque couplage dans l'état, il tiendrait ce
    // qu'il trouve, et rejouerait une autre course.
    let mut serveur = pilote();
    creer_reducteur_a_deux_etages(&mut serveur);
    for _ in 0..30 {
        tick(&mut serveur);
    }
    let exporte = serveur
        .export_assembly_state(ASSEMBLY)
        .expect("assembly vivante");
    let lu = ax_physics::state::AssemblyState::decode(&exporte).expect("un bloc lisible");
    assert_eq!(lu.couplings.len(), 2, "les couplages sont dans l'état");
    assert!(
        lu.couplings[1].abs() > 1.0e-4,
        "le serveur a un écart de position à tenir : {}",
        lu.couplings[1]
    );
    assert_eq!(lu.encode(), exporte, "relu puis réécrit : les mêmes octets");

    let mut client = pilote();
    client.set_mode(ax_physics::SimMode::ClientPredicted);
    creer_reducteur_a_deux_etages(&mut client);
    tick(&mut client);
    client
        .import_assembly_state(ASSEMBLY, &exporte)
        .expect("le même réducteur");
    let mut pire: f32 = 0.0;
    // Deux corrections : à la seconde, le client a lui-même roulé plus d'un demi-tour depuis la première, et ce qu'il
    // avait déroulé ne vaut plus rien une fois l'état du serveur posé.
    for correction in 0..2 {
        if correction == 1 {
            client
                .import_assembly_state(ASSEMBLY, &serveur.export_assembly_state(ASSEMBLY).unwrap())
                .expect("le même réducteur");
        }
        for _ in 0..40 {
            tick(&mut serveur);
            tick(&mut client);
            pire = pire.max(ecart_d_orientation(
                &serveur.export_assembly_state(ASSEMBLY).unwrap(),
                &client.export_assembly_state(ASSEMBLY).unwrap(),
            ));
        }
    }
    println!("MESURE réducteur restauré : écart d'orientation au pire {pire} rad en 2 × 40 ticks");
    assert!(
        pire < 1.0e-6,
        "le client rejoue la course du serveur : {pire} rad d'écart"
    );
}

#[test]
fn adr203_un_ecart_restaure_se_rattrape_sans_vitesse_residuelle() {
    // Un état restauré porte un écart de 0,3 rad sur le premier étage : la correction de dérive le ramène dans le pas
    // (ADR-188, β = 0,2 par sous-pas), et le pas rend des vitesses **au rapport** — la correction sert aux positions,
    // elle ne reste pas dans les vitesses (ADR-203 D1 : sans biais à la passe de stabilisation).
    let mut serveur = pilote();
    creer_reducteur_a_deux_etages(&mut serveur);
    for _ in 0..30 {
        tick(&mut serveur);
    }
    let mut lu = ax_physics::state::AssemblyState::decode(
        &serveur
            .export_assembly_state(ASSEMBLY)
            .expect("assembly vivante"),
    )
    .expect("un bloc lisible");
    lu.couplings[0] = 0.3;
    let mut client = pilote();
    client.set_mode(ax_physics::SimMode::ClientPredicted);
    creer_reducteur_a_deux_etages(&mut client);
    tick(&mut client);
    client
        .import_assembly_state(ASSEMBLY, &lu.encode())
        .expect("le même réducteur");
    tick(&mut client);
    let etats = client.world_mut(0).expect("le monde").coupling_states();
    let premier = etats
        .iter()
        .find(|etat| etat.index == 0)
        .expect("le premier étage est rapporté");
    println!(
        "MESURE écart restauré : vitesse {} rad/s, position {} rad après un tick",
        premier.velocity_error, premier.position_error
    );
    assert!(
        premier.position_error.abs() < 0.25,
        "la dérive se rattrape : {} rad",
        premier.position_error
    );
    assert!(
        premier.velocity_error.abs() < 0.05,
        "aucune vitesse de correction ne reste au rapport : {} rad/s",
        premier.velocity_error
    );
}
