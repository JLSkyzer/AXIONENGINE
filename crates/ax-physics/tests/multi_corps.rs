//! ADR-151 D2 : une assembly porte plusieurs corps, un par node racine.
//!
//! Le corps racine d'abord : l'entité le suit, et les commandes sans node le visent. Les
//! corps d'une même assembly ne se touchent pas (§10.4), sauf déclaration ; l'assembly
//! reste l'unité d'activité, de garde-fou et de sommeil.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::joints::joint_state_flags;
use ax_model::dm::physics::{body_state_flags, event_kind, BodyBounds, BodyDesc};
use ax_physics::{
    AssemblyBody, AssemblyJoint, AxisMode, BodyCollider, BodyId, BodyKind, BreakThresholds,
    CollisionGroups, ContactMaterial, EntityProxy, Handle, Jam, JointKind, JointSpec, ProxyShape,
    Shape, SimDriver, SimSettings,
};
use ax_vehicle::tuning::Tuning;

const ASSEMBLY: Handle = Handle {
    index: 7,
    generation: 1,
};

/// Une boîte d'un bloc de côté, de densité `density`, au centre de son corps.
fn boite(density: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.5; 3],
        },
        density,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Un corps dynamique d'une boîte, au node `node`, posé en `translation` dans l'assembly.
fn corps(node: u32, translation: Vec3) -> AssemblyBody {
    AssemblyBody {
        node,
        translation,
        rotation: Quat::IDENTITY,
        kind: BodyKind::Dynamic,
        colliders: vec![boite(1000.0)],
        desc: BodyDesc::undeclared(2),
    }
}

/// Un pilote sans gravité en dimension 0, de rayon et de plafond donnés.
fn pilote(radius: f32, cap: usize) -> SimDriver {
    let mut driver = SimDriver::with_settings(SimSettings {
        simulation_radius: radius,
        max_active_bodies: cap,
        ..SimSettings::default()
    });
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    driver
}

fn spawn(position: [f64; 3], rotation: Quat) -> WorldTransform {
    WorldTransform {
        position,
        rotation: rotation.to_array(),
    }
}

fn creer(
    driver: &mut SimDriver,
    handle: Handle,
    at: WorldTransform,
    bodies: &[AssemblyBody],
    self_collision: bool,
) -> Option<Vec<BodyId>> {
    driver.create_assembly_bodies(
        0,
        handle,
        at,
        bodies,
        &[],
        CollisionGroups::ALL,
        0.0,
        self_collision,
    )
}

fn position(driver: &mut SimDriver, body: BodyId) -> Vec3 {
    driver
        .world_mut(0)
        .and_then(|world| world.pose(body))
        .expect("le corps existe")
        .translation
}

fn dort(driver: &mut SimDriver, body: BodyId) -> bool {
    driver
        .world_mut(0)
        .and_then(|world| world.is_sleeping(body))
        .expect("le corps existe")
}

#[test]
fn adr151_une_assembly_porte_ses_corps_le_corps_racine_d_abord() {
    let mut driver = pilote(128.0, 2048);
    let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
    let corps_crees = creer(
        &mut driver,
        ASSEMBLY,
        spawn([10.0, 64.0, 10.0], quart),
        &[corps(0, Vec3::ZERO), corps(3, Vec3::new(2.0, 0.0, 0.0))],
        false,
    )
    .expect("deux boîtes valides");

    assert_eq!(corps_crees.len(), 2);
    let (dimension, routes) = driver.assembly_bodies(ASSEMBLY).expect("routée");
    assert_eq!(dimension, 0);
    assert_eq!(routes, corps_crees.as_slice(), "le corps racine d'abord");
    assert_eq!(driver.assembly_body(ASSEMBLY), Some((0, corps_crees[0])));

    // Chaque corps rapporte son node ; le second est posé par la pose de spawn composée
    // avec la sienne : (2, 0, 0) tourné d'un quart de tour autour de Y donne (0, 0, -2).
    let reports = driver.collect_reports();
    let nodes: Vec<(Handle, u32)> = reports.states.iter().map(|s| (s.handle, s.node)).collect();
    assert_eq!(nodes, vec![(ASSEMBLY, 0), (ASSEMBLY, 3)]);
    let second = reports.states[1].position;
    assert!((second[0] - 10.0).abs() < 1e-4, "x = {}", second[0]);
    assert!((second[2] - 8.0).abs() < 1e-4, "z = {}", second[2]);
}

#[test]
fn adr151_les_corps_d_une_assembly_ne_se_touchent_pas_sauf_declaration() {
    // Deux boîtes qui se chevauchent d'un demi-bloc : séparées, elles s'écartent ; d'une
    // même assembly, elles restent où elles sont (§10.4) ; déclarées, elles s'écartent.
    let ecart_apres = |self_collision: bool, meme_assembly: bool| -> f32 {
        let mut driver = pilote(128.0, 2048);
        let at = spawn([0.0, 64.0, 0.0], Quat::IDENTITY);
        let (a, b) = if meme_assembly {
            let ids = creer(
                &mut driver,
                ASSEMBLY,
                at,
                &[corps(0, Vec3::ZERO), corps(1, Vec3::new(0.5, 0.0, 0.0))],
                self_collision,
            )
            .unwrap();
            (ids[0], ids[1])
        } else {
            let a = creer(&mut driver, ASSEMBLY, at, &[corps(0, Vec3::ZERO)], false).unwrap()[0];
            let at_b = spawn([0.5, 64.0, 0.0], Quat::IDENTITY);
            let autre = Handle::new(8, 1);
            let b = creer(&mut driver, autre, at_b, &[corps(0, Vec3::ZERO)], false).unwrap()[0];
            (a, b)
        };
        for _ in 0..20 {
            driver.advance_all(1.0 / 20.0);
        }
        (position(&mut driver, b) - position(&mut driver, a)).length()
    };

    let filtrees = ecart_apres(false, true);
    assert!(
        (filtrees - 0.5).abs() < 1e-5,
        "aucun contact interne : {filtrees}"
    );
    let declarees = ecart_apres(true, true);
    assert!(
        declarees > 0.9,
        "collisions internes déclarées : {declarees}"
    );
    let separees = ecart_apres(false, false);
    assert!(separees > 0.9, "deux assemblies se touchent : {separees}");
}

#[test]
fn adr151_retirer_l_assembly_retire_tous_ses_corps() {
    let mut driver = pilote(128.0, 2048);
    creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), corps(1, Vec3::new(3.0, 0.0, 0.0))],
        false,
    )
    .unwrap();
    assert_eq!(driver.world_mut(0).unwrap().body_count(), 2);

    assert!(driver.apply_remove_assembly(ASSEMBLY));

    assert_eq!(driver.world_mut(0).unwrap().body_count(), 0);
    assert!(driver.assembly_bodies(ASSEMBLY).is_none());
    assert!(driver.collect_reports().states.is_empty());
}

#[test]
fn adr151_la_gestion_d_activite_endort_et_reveille_l_assembly_entiere() {
    let mut driver = pilote(32.0, 2048);
    let ids = creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), corps(1, Vec3::new(3.0, 0.0, 0.0))],
        false,
    )
    .unwrap();

    // Aucun joueur à portée : les deux corps s'endorment, et le compte est en corps.
    driver.begin_tick();
    driver.set_observers(0, &[DVec3::new(500.0, 64.0, 0.0)]);
    let report = driver.manage_activity();
    assert_eq!(report.slept_by_radius, 2);
    assert!(dort(&mut driver, ids[0]) && dort(&mut driver, ids[1]));

    // Un joueur revient : les deux se réveillent ensemble.
    driver.begin_tick();
    driver.set_observers(0, &[DVec3::new(1.0, 64.0, 0.0)]);
    let report = driver.manage_activity();
    assert_eq!(report.woken, 2);
    assert_eq!(report.active, 2);
    assert!(!dort(&mut driver, ids[0]) && !dort(&mut driver, ids[1]));
}

#[test]
fn adr151_une_assembly_reste_a_portee_tant_que_l_un_de_ses_corps_l_est() {
    // R-612 par assembly : sa racine est à 60 blocs du joueur, au-delà du rayon de 32, mais
    // son second corps est à 10 blocs ; elle reste éveillée, entière.
    let mut driver = pilote(32.0, 2048);
    let ids = creer(
        &mut driver,
        ASSEMBLY,
        spawn([60.0, 64.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), corps(1, Vec3::new(-50.0, 0.0, 0.0))],
        false,
    )
    .unwrap();

    driver.begin_tick();
    driver.set_observers(0, &[DVec3::new(0.0, 64.0, 0.0)]);
    let report = driver.manage_activity();

    assert_eq!(report.slept_by_radius, 0);
    assert_eq!(report.active, 2);
    assert!(!dort(&mut driver, ids[0]) && !dort(&mut driver, ids[1]));
}

#[test]
fn adr151_le_plafond_de_corps_actifs_prend_une_assembly_entiere_ou_pas_du_tout() {
    // R-613 compte des corps : sous un plafond de deux, une assembly de trois corps, plus
    // proche, ne tient pas ; la bille d'un corps, plus loin, garde sa place.
    let mut driver = pilote(128.0, 2);
    let trois = creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
        &[
            corps(0, Vec3::ZERO),
            corps(1, Vec3::new(3.0, 0.0, 0.0)),
            corps(2, Vec3::new(6.0, 0.0, 0.0)),
        ],
        false,
    )
    .unwrap();
    let seul = creer(
        &mut driver,
        Handle::new(9, 1),
        spawn([40.0, 64.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO)],
        false,
    )
    .unwrap()[0];

    driver.begin_tick();
    driver.set_observers(0, &[DVec3::new(0.0, 64.0, 0.0)]);
    let report = driver.manage_activity();

    assert_eq!(report.slept_by_cap, 3);
    assert_eq!(report.active, 1);
    assert!(trois.iter().all(|id| dort(&mut driver, *id)));
    assert!(!dort(&mut driver, seul));
}

#[test]
fn adr151_un_corps_hors_du_monde_ramene_toute_son_assembly() {
    // R-181 : le second corps naît hors du monde ; au premier pas il est restauré, et le
    // corps racine avec lui, endormi — un seul état invalide compté, un seul RECOVERED.
    let mut driver = pilote(128.0, 2048);
    let ids = creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), corps(1, Vec3::new(2.0e7, 0.0, 0.0))],
        false,
    )
    .unwrap();
    driver.world_mut(0).unwrap().apply_impulse(
        ids[0],
        Vec3::new(0.0, 0.0, 5000.0),
        Vec3::ZERO,
        false,
    );

    driver.advance_all(1.0 / 20.0);

    let world = driver.world_mut(0).unwrap();
    assert_eq!(world.invalid_state_count(), 1);
    let recovered: Vec<_> = world
        .drain_events()
        .into_iter()
        .filter(|event| event.kind == event_kind::RECOVERED)
        .collect();
    assert_eq!(recovered.len(), 1);
    assert_eq!(recovered[0].node_a, 1, "le corps fautif");
    let reports = driver.collect_reports();
    for state in &reports.states {
        assert!(
            state.flags & body_state_flags::SLEEPING != 0,
            "node {} endormi",
            state.node
        );
    }
    let racine = reports.states.iter().find(|state| state.node == 0).unwrap();
    assert!(
        racine.position[2].abs() < 1e-3,
        "le corps racine revient à sa pose valide : z = {}",
        racine.position[2]
    );
}

#[test]
fn adr151_la_masse_de_l_assembly_se_repartit_au_prorata_des_densites() {
    let masses = |bodies: &[AssemblyBody], assembly_mass: f32| -> Option<Vec<f32>> {
        let mut driver = pilote(128.0, 2048);
        let ids = driver.create_assembly_bodies(
            0,
            ASSEMBLY,
            spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
            bodies,
            &[],
            CollisionGroups::ALL,
            assembly_mass,
            false,
        )?;
        let world = driver.world_mut(0).unwrap();
        Some(ids.iter().map(|id| world.body_mass(*id).unwrap()).collect())
    };
    let deux = [corps(0, Vec3::ZERO), corps(1, Vec3::new(3.0, 0.0, 0.0))];

    // Deux boîtes égales : 100 kg pour l'assembly, 50 chacune.
    let egales = masses(&deux, 100.0).unwrap();
    assert!(
        (egales[0] - 50.0).abs() < 1e-3 && (egales[1] - 50.0).abs() < 1e-3,
        "{egales:?}"
    );

    // Une masse déclarée de 30 kg sur le second : le reste au premier.
    let mut declaree = deux.clone();
    declaree[1].desc.mass = 30.0;
    let partagees = masses(&declaree, 100.0).unwrap();
    assert!((partagees[0] - 70.0).abs() < 1e-3 && (partagees[1] - 30.0).abs() < 1e-3);

    // Des masses déclarées qui atteignent celle de l'assembly : refusée, rien ne reste.
    declaree[1].desc.mass = 100.0;
    assert!(masses(&declaree, 100.0).is_none());
}

#[test]
fn adr151_un_centre_de_masse_declare_n_empeche_pas_la_repartition() {
    // Le centre de masse déclaré seul fait passer la masse des densités en masse déclarée (R-622) : la
    // part de l'assembly doit la mettre à l'échelle elle aussi. Au film du remorquage (ADR-171, 8d),
    // une remorque de 340 kg en pesait 1954, son volume à 1000 kg/m³.
    let mut driver = pilote(128.0, 2048);
    let mut deux = [corps(0, Vec3::ZERO), corps(1, Vec3::new(3.0, 0.0, 0.0))];
    deux[0].desc.center_of_mass = [0.0, 0.2, 0.0];
    let ids = driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
            &deux,
            &[],
            CollisionGroups::ALL,
            100.0,
            false,
        )
        .unwrap();
    let world = driver.world_mut(0).unwrap();
    let masses: Vec<f32> = ids.iter().map(|id| world.body_mass(*id).unwrap()).collect();
    assert!(
        (masses[0] - 50.0).abs() < 1e-3 && (masses[1] - 50.0).abs() < 1e-3,
        "100 kg partagés au prorata : {masses:?}"
    );
    let centre = world.body_center_of_mass(ids[0]).unwrap() - Vec3::new(0.0, 64.0, 0.0);
    assert!(
        (centre - Vec3::new(0.0, 0.2, 0.0)).length() < 1e-3,
        "le centre déclaré reste : {centre}"
    );
}

#[test]
fn adr167_set_parameters_met_chaque_corps_a_l_echelle_de_la_masse_declaree() {
    // D6, CAP-34 : 100 kg déclarés portés à 250 multiplient la masse de chaque corps par 2,5, depuis son origine ;
    // NaN, zéro ou une valeur infinie ne changent rien, et une assembly sans masse déclarée n'a pas de base.
    let deux = [corps(0, Vec3::ZERO), corps(1, Vec3::new(3.0, 0.0, 0.0))];
    let regler = |declaree: f32, reglages: &[f32]| -> Vec<f32> {
        let mut driver = pilote(128.0, 2048);
        let ids = driver
            .create_assembly_bodies(
                0,
                ASSEMBLY,
                spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
                &deux,
                &[],
                CollisionGroups::ALL,
                declaree,
                false,
            )
            .expect("deux boîtes valides");
        for masse in reglages {
            assert!(driver.apply_set_parameters(ASSEMBLY, *masse, &Tuning::base()));
        }
        let world = driver.world_mut(0).unwrap();
        ids.iter().map(|id| world.body_mass(*id).unwrap()).collect()
    };
    let proche = |masses: &[f32], attendue: f32| {
        assert!(
            masses.iter().all(|m| (m - attendue).abs() < 1e-2),
            "{masses:?}, attendu {attendue} chacun"
        );
    };
    proche(&regler(100.0, &[250.0]), 125.0);
    proche(&regler(100.0, &[250.0, 150.0]), 75.0);
    proche(
        &regler(100.0, &[250.0, f32::NAN, 0.0, f32::INFINITY]),
        125.0,
    );
    proche(&regler(0.0, &[250.0]), 1000.0);
    assert!(!pilote(128.0, 2048).apply_set_parameters(ASSEMBLY, 250.0, &Tuning::base()));
}

#[test]
fn adr151_une_forme_refusee_n_en_laisse_aucun() {
    let mut driver = pilote(128.0, 2048);
    let mut fautif = corps(1, Vec3::new(3.0, 0.0, 0.0));
    fautif.colliders[0].shape = Shape::ConvexHull {
        points: vec![[0.0; 3], [1.0, 0.0, 0.0]],
    };
    let crees = creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), fautif],
        false,
    );

    assert!(crees.is_none());
    assert_eq!(driver.world_mut(0).unwrap().body_count(), 0);
    assert!(driver.assembly_bodies(ASSEMBLY).is_none());
}

/// Un joint `Fixed` entre le corps `a` et le corps `b` posé en `b_at` dans l'assembly, ancré à
/// l'origine du repère de `a`.
fn soudure(a: usize, b: usize, b_at: Vec3) -> AssemblyJoint {
    AssemblyJoint {
        index: 4,
        body_a: a,
        body_b: b,
        spec: JointSpec {
            kind: JointKind::Fixed,
            frame_a: (Vec3::ZERO, Quat::IDENTITY),
            frame_b: (-b_at, Quat::IDENTITY),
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
        },
    }
}

/// Une assembly dont la racine est statique et le second corps pend à deux blocs, sous la
/// pesanteur, reliés par `joints`.
fn pendue(driver: &mut SimDriver, joints: &[AssemblyJoint]) -> Option<Vec<BodyId>> {
    driver.apply_dimension_env(0, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
    let mut racine = corps(0, Vec3::ZERO);
    racine.kind = BodyKind::Static;
    racine.desc = BodyDesc::undeclared(0);
    driver.create_assembly_bodies(
        0,
        ASSEMBLY,
        spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
        &[racine, corps(1, Vec3::new(2.0, 0.0, 0.0))],
        joints,
        CollisionGroups::ALL,
        0.0,
        false,
    )
}

#[test]
fn adr151_les_joints_relient_les_corps_de_l_assembly() {
    // Soudé à la racine statique, le second corps reste en place ; sans joint, il tombe.
    let hauteur = |joints: &[AssemblyJoint]| {
        let mut driver = pilote(128.0, 2048);
        let ids = pendue(&mut driver, joints).expect("assembly valide");
        for _ in 0..20 {
            driver.advance_all(1.0 / 20.0);
        }
        let counts = driver.world_mut(0).unwrap().joint_counts();
        (position(&mut driver, ids[1]).y, counts.active)
    };
    let (tenu, actifs) = hauteur(&[soudure(0, 1, Vec3::new(2.0, 0.0, 0.0))]);
    assert_eq!(actifs, 1);
    let (libre, aucun) = hauteur(&[]);
    assert_eq!(aucun, 0);
    let depart = position_initiale();
    assert!((tenu - depart).abs() < 0.01, "soudé : {tenu}");
    assert!(libre < depart - 1.0, "libre, il tombe : {libre}");
}

/// La hauteur de spawn des assemblies de ces tests, dans le repère local du monde.
fn position_initiale() -> f32 {
    let mut driver = pilote(128.0, 2048);
    let ids = pendue(&mut driver, &[]).expect("assembly valide");
    position(&mut driver, ids[1]).y
}

#[test]
fn adr151_un_joint_refuse_n_en_laisse_aucun() {
    // Un joint vers un corps hors de l'assembly : ni corps ni joint ne restent.
    let mut driver = pilote(128.0, 2048);
    let joints = [
        soudure(0, 1, Vec3::new(2.0, 0.0, 0.0)),
        soudure(0, 5, Vec3::new(2.0, 0.0, 0.0)),
    ];
    assert!(pendue(&mut driver, &joints).is_none());
    let world = driver.world_mut(0).unwrap();
    assert_eq!(world.body_count(), 0);
    assert_eq!(world.joint_counts().active, 0);
    assert!(driver.assembly_bodies(ASSEMBLY).is_none());
}

#[test]
fn adr151_retirer_l_assembly_retire_ses_joints() {
    let mut driver = pilote(128.0, 2048);
    pendue(&mut driver, &[soudure(0, 1, Vec3::new(2.0, 0.0, 0.0))]).unwrap();
    assert!(driver.apply_remove_assembly(ASSEMBLY));
    assert_eq!(driver.world_mut(0).unwrap().joint_counts().active, 0);
}

/// Une charnière grippable de la racine au second corps : plage [−1, 1], grippage à moitié à
/// 0,1 bloc.
fn charniere(b_at: Vec3) -> AssemblyJoint {
    let mut joint = soudure(0, 1, b_at);
    joint.spec.kind = JointKind::Revolute;
    joint.spec.limits = Some([-1.0, 1.0]);
    joint.spec.jam = Some(Jam {
        curve: vec![[0.1, 0.5], [0.2, 0.0]],
        friction: 0.0,
    });
    joint
}

#[test]
fn adr151_jam_joint_et_break_joint_visent_un_joint_par_son_rang() {
    let mut driver = pilote(128.0, 2048);
    pendue(&mut driver, &[charniere(Vec3::new(2.0, 0.0, 0.0))]).unwrap();
    driver.advance_all(1.0 / 20.0);
    let etat = |driver: &mut SimDriver| driver.collect_reports().joints;
    let libre = etat(&mut driver);
    assert_eq!(libre.len(), 1, "un état par joint d'assembly éveillée");
    assert_eq!(
        (libre[0].handle, libre[0].index, libre[0].flags),
        (ASSEMBLY, 4, 0)
    );
    // Le second corps, une boîte d'une tonne, pend à deux blocs de l'ancrage : la force porte son
    // poids, le couple ce poids au bout d'un bras de deux blocs.
    let poids = 1000.0 * 9.81;
    assert!(
        (libre[0].force - poids).abs() < 0.05 * poids,
        "force {}",
        libre[0].force
    );
    assert!(
        (libre[0].torque - 2.0 * poids).abs() < 0.05 * 2.0 * poids,
        "couple {}",
        libre[0].torque
    );

    assert!(driver.apply_jam_joint(ASSEMBLY, 4, 0.1));
    let grippe = etat(&mut driver);
    assert_eq!(grippe[0].flags, joint_state_flags::JAMMED);
    assert!((grippe[0].fraction - 0.5).abs() < 1e-6);
    assert!(
        !driver.apply_jam_joint(ASSEMBLY, 5, 0.1),
        "aucun joint de ce rang"
    );
    let autre = Handle {
        index: 8,
        generation: 1,
    };
    assert!(
        !driver.apply_jam_joint(autre, 4, 0.1),
        "aucune assembly de ce handle"
    );

    assert!(driver.apply_break_joint(ASSEMBLY, 4));
    assert!(!driver.apply_break_joint(ASSEMBLY, 4), "déjà rompu");
    let rompu = etat(&mut driver);
    assert_eq!(
        rompu[0].flags,
        joint_state_flags::BROKEN | joint_state_flags::JAMMED
    );
    let events = driver.drain_events();
    assert!(events
        .iter()
        .any(|event| event.kind == event_kind::JOINT_BROKEN && event.data == 4));
}

/// Une assembly sans pesanteur : racine statique à l'origine, second corps à deux blocs sur X, déplacé de `moved` et
/// tourné de `turn` depuis cette pose de definition, reliés par un joint `kind` ancré à l'origine de la racine, son axe
/// X sur `axis` ; rend le pilote, ses corps et l'état du joint avant tout pas.
fn joint_pose(
    kind: JointKind,
    axis: Vec3,
    moved: Vec3,
    turn: Quat,
) -> (SimDriver, Vec<BodyId>, ax_model::dm::joints::JointState) {
    let b_at = Vec3::new(2.0, 0.0, 0.0);
    let mut driver = pilote(128.0, 2048);
    let mut racine = corps(0, Vec3::ZERO);
    racine.kind = BodyKind::Static;
    racine.desc = BodyDesc::undeclared(0);
    let mut second = corps(1, b_at + moved);
    second.rotation = turn;
    let mut joint = soudure(0, 1, b_at);
    let frame = Quat::from_rotation_arc(Vec3::X, axis.normalize());
    joint.spec.kind = kind;
    joint.spec.frame_a = (Vec3::ZERO, frame);
    joint.spec.frame_b = (-b_at, frame);
    joint.spec.max_length = 10.0;
    joint.spec.rest_length = 1.0;
    let ids = driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
            &[racine, second],
            &[joint],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("assembly valide");
    let etats = driver.collect_reports().joints;
    assert_eq!(etats.len(), 1);
    (driver, ids, etats[0])
}

fn proche(mesure: f32, attendu: f32, quoi: &str) {
    assert!(
        (mesure - attendu).abs() < 1e-4,
        "{quoi} : {mesure}, attendu {attendu}"
    );
}

#[test]
fn adr204_la_position_d_une_charniere_suit_son_sens_direct() {
    // ADR-204 D5 : l'angle du second repère autour de l'axe X du premier, depuis la pose de la definition, positif
    // dans le sens direct, ramené dans ]−π ; π].
    for (axe, angle) in [
        (Vec3::X, 0.5f32),
        (Vec3::X, -0.5),
        (Vec3::Z, 0.3),
        (Vec3::Y, -1.2),
        (Vec3::X, 3.0),
    ] {
        let (_, _, etat) = joint_pose(
            JointKind::Revolute,
            axe,
            Vec3::ZERO,
            Quat::from_axis_angle(axe, angle),
        );
        proche(etat.position, angle, "angle de la charnière");
        proche(etat.velocity, 0.0, "au repos");
    }
    // Au-delà d'un demi-tour, l'angle revient de l'autre côté.
    let (_, _, etat) = joint_pose(
        JointKind::Revolute,
        Vec3::X,
        Vec3::ZERO,
        Quat::from_rotation_x(std::f32::consts::PI + 0.2),
    );
    proche(
        etat.position,
        0.2 - std::f32::consts::PI,
        "ramené dans ]−π ; π]",
    );
    // À la pose de la definition, 0.
    let (_, _, etat) = joint_pose(JointKind::Revolute, Vec3::Z, Vec3::ZERO, Quat::IDENTITY);
    proche(etat.position, 0.0, "à la pose de la definition");
}

#[test]
fn adr204_la_vitesse_d_une_charniere_est_signee_sur_son_axe() {
    // Une impulsion hors du centre fait tourner le second corps : la vitesse du joint est sa vitesse angulaire
    // relative projetée sur l'axe, du signe de la rotation.
    let (mut driver, ids, _) = joint_pose(JointKind::Revolute, Vec3::Z, Vec3::ZERO, Quat::IDENTITY);
    let world = driver.world_mut(0).unwrap();
    world.apply_impulse(
        ids[1],
        Vec3::new(0.0, 500.0, 0.0),
        Vec3::new(0.5, 0.0, 0.0),
        true,
    );
    let spin = world.angular_velocity(ids[1]).unwrap();
    assert!(spin.z > 0.1, "le corps tourne autour de +Z : {spin}");
    let etat = driver.collect_reports().joints[0];
    proche(etat.velocity, spin.z, "vitesse sur l'axe");
}

#[test]
fn adr204_la_position_d_une_glissiere_et_d_une_corde() {
    // Une glissière le long de Y : le second corps posé 0,4 bloc plus haut que sa pose de definition.
    let (mut driver, ids, _) =
        joint_pose(JointKind::Prismatic, Vec3::Y, Vec3::ZERO, Quat::IDENTITY);
    let world = driver.world_mut(0).unwrap();
    world.apply_impulse(ids[1], Vec3::new(0.0, -300.0, 0.0), Vec3::ZERO, false);
    let descente = world.velocity(ids[1]).unwrap().y;
    assert!(descente < -0.1, "{descente}");
    let etat = driver.collect_reports().joints[0];
    proche(etat.position, 0.0, "à sa pose de definition");
    proche(etat.velocity, descente, "dérivée du déplacement");
    let (_, _, etat) = joint_pose(
        JointKind::Prismatic,
        Vec3::Y,
        Vec3::new(0.0, 0.4, 0.0),
        Quat::IDENTITY,
    );
    proche(etat.position, 0.4, "déplacement le long de l'axe");
    let (_, _, etat) = joint_pose(
        JointKind::Prismatic,
        Vec3::Y,
        Vec3::new(0.0, -0.25, 0.0),
        Quat::IDENTITY,
    );
    proche(etat.position, -0.25, "négatif en sens inverse");
    // Une corde : la distance des ancrages, ici écartés de 0,5 bloc.
    let (mut driver, ids, etat) = joint_pose(
        JointKind::Rope,
        Vec3::X,
        Vec3::new(0.0, 0.0, 0.5),
        Quat::IDENTITY,
    );
    proche(etat.position, 0.5, "distance des ancrages");
    let world = driver.world_mut(0).unwrap();
    world.apply_impulse(ids[1], Vec3::new(0.0, 0.0, 400.0), Vec3::ZERO, false);
    let eloigne = world.velocity(ids[1]).unwrap().z;
    let etat = driver.collect_reports().joints[0];
    proche(etat.velocity, eloigne, "la corde s'allonge");
}

#[test]
fn adr204_une_rotule_mesure_l_angle_de_sa_rotation() {
    let axe = Vec3::new(1.0, 2.0, -0.5).normalize();
    let (_, _, etat) = joint_pose(
        JointKind::Spherical,
        Vec3::X,
        Vec3::ZERO,
        Quat::from_axis_angle(axe, -0.7),
    );
    proche(etat.position, 0.7, "angle de la rotation, sans signe");
    let (_, _, etat) = joint_pose(
        JointKind::Fixed,
        Vec3::X,
        Vec3::ZERO,
        Quat::from_rotation_y(0.4),
    );
    proche(etat.position, 0.0, "un joint fixe ne bouge pas");
}

#[test]
fn adr151_jam_joint_ne_vise_que_le_joint_de_l_assembly_nommee() {
    // Deux assemblies, chacune une charnière de même rang : gripper l'une laisse l'autre libre.
    let mut driver = pilote(128.0, 2048);
    pendue(&mut driver, &[charniere(Vec3::new(2.0, 0.0, 0.0))]).unwrap();
    let voisine = Handle {
        index: 8,
        generation: 1,
    };
    let mut racine = corps(0, Vec3::ZERO);
    racine.kind = BodyKind::Static;
    racine.desc = BodyDesc::undeclared(0);
    driver
        .create_assembly_bodies(
            0,
            voisine,
            spawn([20.0, 64.0, 0.0], Quat::IDENTITY),
            &[racine, corps(1, Vec3::new(2.0, 0.0, 0.0))],
            &[charniere(Vec3::new(2.0, 0.0, 0.0))],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .unwrap();
    driver.advance_all(1.0 / 20.0);

    assert!(driver.apply_jam_joint(voisine, 4, 0.1));
    let etats = driver.collect_reports().joints;
    let flags_de = |handle| {
        etats
            .iter()
            .find(|etat| etat.handle == handle)
            .map(|etat| etat.flags)
    };
    assert_eq!(flags_de(voisine), Some(joint_state_flags::JAMMED));
    assert_eq!(flags_de(ASSEMBLY), Some(0), "l'autre assembly reste libre");
}

#[test]
fn adr151_la_racine_fixe_d_une_assembly_a_plusieurs_corps_est_rapportee() {
    // Sans gravité, une racine statique soudée à un corps qui finit par s'endormir : la racine est
    // rapportée pour l'emprise de l'entité, et dort quand l'autre corps dort. Un corps statique seul
    // l'est aussi, endormi, avec son emprise (ADR-216, précision du 2026-12-23).
    let mut driver = pilote(128.0, 2048);
    let mut racine = corps(0, Vec3::ZERO);
    racine.kind = BodyKind::Static;
    racine.desc = BodyDesc::undeclared(0);
    let ids = driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
            &[racine.clone(), corps(1, Vec3::new(2.0, 0.0, 0.0))],
            &[soudure(0, 1, Vec3::new(2.0, 0.0, 0.0))],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .unwrap();
    let seule = Handle {
        index: 8,
        generation: 1,
    };
    creer(
        &mut driver,
        seule,
        spawn([20.0, 64.0, 0.0], Quat::IDENTITY),
        &[racine],
        false,
    )
    .unwrap();
    driver.advance_all(1.0 / 20.0);

    let racine_rapportee = |driver: &mut SimDriver| {
        let reports = driver.collect_reports();
        let seul = reports
            .states
            .iter()
            .position(|state| state.handle == seule)
            .expect("un corps statique seul est rapporté");
        assert_eq!(reports.states[seul].position, [20.0, 64.0, 0.0]);
        assert_eq!(
            reports.states[seul].flags & body_state_flags::SLEEPING,
            body_state_flags::SLEEPING,
            "seul, il dort toujours"
        );
        assert_ne!(
            reports.bounds[seul],
            BodyBounds::EMPTY,
            "avec son emprise, celle de l'entité"
        );
        let rang = reports
            .states
            .iter()
            .position(|state| state.handle == ASSEMBLY && state.node == 0)
            .expect("la racine fixe est rapportée");
        assert_eq!(reports.bounds.len(), reports.states.len());
        assert!(
            reports.bounds[rang].max[1] > reports.bounds[rang].min[1],
            "avec son emprise"
        );
        reports.states[rang].flags & body_state_flags::SLEEPING != 0
    };
    assert!(
        !racine_rapportee(&mut driver),
        "éveillée tant que l'autre corps l'est"
    );
    for _ in 0..200 {
        driver.advance_all(1.0 / 20.0);
    }
    assert!(dort(&mut driver, ids[1]), "le corps soudé s'est endormi");
    assert!(racine_rapportee(&mut driver), "elle dort avec lui");
}

#[test]
fn adr151_une_assembly_endormie_ne_rapporte_pas_ses_joints() {
    // Sans gravité, la soudure tient le second corps immobile : l'assembly s'endort, et ses
    // joints ne sont plus rapportés ; une impulsion la réveille.
    let mut driver = pilote(128.0, 2048);
    let ids = driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
            &[corps(0, Vec3::ZERO), corps(1, Vec3::new(2.0, 0.0, 0.0))],
            &[soudure(0, 1, Vec3::new(2.0, 0.0, 0.0))],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .unwrap();
    driver.advance_all(1.0 / 20.0);
    assert_eq!(driver.collect_reports().joints.len(), 1, "éveillée");
    for _ in 0..200 {
        driver.advance_all(1.0 / 20.0);
    }
    assert!(
        dort(&mut driver, ids[0]) && dort(&mut driver, ids[1]),
        "endormie"
    );
    assert!(driver.collect_reports().joints.is_empty(), "endormie, rien");
}

#[test]
fn adr183_d4_une_assembly_a_plusieurs_corps_menee_tourne_d_un_bloc() {
    let mut driver = pilote(128.0, 2048);
    let ids = creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 10.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), corps(3, Vec3::new(2.0, 0.0, 0.0))],
        false,
    )
    .expect("assembly créée");
    assert!(driver.set_frozen(ASSEMBLY, true));
    let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
    for k in 1..=20 {
        let part = k as f32 / 20.0;
        driver.apply_set_kinematic(
            ASSEMBLY,
            ax_model::dm::commands::ROOT_BODY,
            DVec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY.slerp(quart, part),
        );
        driver.advance_all(0.05);
    }
    let racine = position(&mut driver, ids[0]);
    let second = position(&mut driver, ids[1]);
    let ecart = second - racine;
    assert!(
        (ecart - Vec3::new(0.0, 0.0, -2.0)).length() < 1.0e-3,
        "le second corps tourne autour de la racine : {ecart:?}"
    );
}

/// Ce que l'appelant fait à chaque assembly, à chaque tick, dans [`cout_des_gestes`].
#[derive(Clone, Copy, PartialEq)]
enum Geste {
    Rien,
    Force,
    Teleportation,
    Menee,
}

/// Le temps réel d'un tick de jeu pour 64 assemblies de deux corps, chacune recevant `geste` à chaque tick, en
/// millisecondes : le minimum de cinq passes de 200 ticks. Le geste et le pas sont comptés ensemble, comme au serveur.
fn cout_des_gestes(geste: Geste) -> f64 {
    (0..5)
        .map(|_| {
            let mut driver = pilote(1024.0, 4096);
            // Sous la pesanteur, toutes tombent et restent éveillées : le témoin simule autant de corps que les gestes.
            driver.apply_dimension_env(0, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
            let handles: Vec<Handle> = (0..64u32)
                .map(|rang| {
                    let handle = Handle {
                        index: rang + 1,
                        generation: 1,
                    };
                    creer(
                        &mut driver,
                        handle,
                        spawn([f64::from(rang) * 6.0, 10.0, 0.0], Quat::IDENTITY),
                        &[corps(0, Vec3::ZERO), corps(1, Vec3::new(2.0, 0.0, 0.0))],
                        false,
                    )
                    .expect("assembly créée");
                    if geste == Geste::Menee {
                        assert!(driver.set_frozen(handle, true));
                    }
                    handle
                })
                .collect();
            driver.set_observers(0, &[DVec3::new(192.0, 10.0, 0.0)]);
            let debut = std::time::Instant::now();
            for tick in 0..200u32 {
                let t = tick as f32 * 0.05;
                for (rang, handle) in handles.iter().enumerate() {
                    let x = rang as f64 * 6.0;
                    match geste {
                        Geste::Rien => {}
                        Geste::Force => driver.apply_force(
                            *handle,
                            ax_model::dm::commands::ROOT_BODY,
                            Vec3::new(0.0, 500.0, 0.0),
                            Vec3::ZERO,
                            false,
                        ),
                        Geste::Teleportation => driver.move_assembly(
                            *handle,
                            DVec3::new(x, 10.0 + f64::from(t.sin()), 0.0),
                            Quat::IDENTITY,
                            false,
                        ),
                        Geste::Menee => driver.apply_set_kinematic(
                            *handle,
                            ax_model::dm::commands::ROOT_BODY,
                            DVec3::new(x, 10.0, 0.0),
                            Quat::from_rotation_y(t),
                        ),
                    }
                }
                driver.manage_activity();
                driver.advance_all(0.05);
            }
            debut.elapsed().as_secs_f64() * 1e3 / 200.0
        })
        .fold(f64::MAX, f64::min)
}

#[test]
#[ignore = "mesure : à lancer à la main, en release, la machine au calme"]
fn adr183_cout_des_gestes() {
    let rien = cout_des_gestes(Geste::Rien);
    for (nom, geste) in [
        ("force", Geste::Force),
        ("téléportation", Geste::Teleportation),
        ("menée", Geste::Menee),
    ] {
        let cout = cout_des_gestes(geste);
        println!(
            "ADR183 coût : 64 assemblies, {nom} à chaque tick : {cout:.4} ms/tick, sans geste {rien:.4} ; \
             {:.2} µs par geste",
            (cout - rien) * 1e3 / 64.0
        );
    }
}

// ---------------------------------------------------------------------------------------------------------------------
// ADR-204 D7 : pousser, tourner et mener un corps nommé, par son rang dans `bodies`.
// ---------------------------------------------------------------------------------------------------------------------

/// Deux boîtes d'une tonne libres, sans pesanteur : la racine à l'origine, la seconde à deux blocs sur X, tournée de
/// `turn`.
fn deux_libres(turn: Quat) -> (SimDriver, Vec<BodyId>) {
    let mut driver = pilote(128.0, 2048);
    let mut second = corps(3, Vec3::new(2.0, 0.0, 0.0));
    second.rotation = turn;
    let ids = creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 10.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), second],
        false,
    )
    .expect("assembly créée");
    (driver, ids)
}

fn vitesse(driver: &mut SimDriver, body: BodyId) -> Vec3 {
    driver.world_mut(0).unwrap().velocity(body).unwrap()
}

fn vitesse_angulaire(driver: &mut SimDriver, body: BodyId) -> Vec3 {
    driver.world_mut(0).unwrap().angular_velocity(body).unwrap()
}

/// Proche à 2 % près d'un vecteur attendu, et nul ailleurs : une borne des deux côtés.
fn vers(mesure: Vec3, attendu: Vec3, quoi: &str) {
    assert!(
        (mesure - attendu).length() <= 0.02 * attendu.length().max(1e-3),
        "{quoi} : {mesure:?}, attendu {attendu:?}"
    );
}

#[test]
fn adr204_d7_une_force_vise_le_corps_de_son_rang() {
    // 1 000 N pendant un tick (trois sous-pas de 1/60 s) sur une tonne : 0,05 m/s.
    let attendu = Vec3::new(0.05, 0.0, 0.0);
    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    driver.apply_force(ASSEMBLY, 1, Vec3::new(1000.0, 0.0, 0.0), Vec3::ZERO, false);
    driver.advance_all(0.05);
    vers(vitesse(&mut driver, ids[1]), attendu, "le corps de rang 1");
    vers(
        vitesse(&mut driver, ids[0]),
        Vec3::ZERO,
        "la racine ne bouge pas",
    );

    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    driver.apply_force(
        ASSEMBLY,
        ax_model::dm::commands::ROOT_BODY,
        Vec3::new(1000.0, 0.0, 0.0),
        Vec3::ZERO,
        false,
    );
    driver.advance_all(0.05);
    vers(vitesse(&mut driver, ids[0]), attendu, "le corps racine");
    vers(
        vitesse(&mut driver, ids[1]),
        Vec3::ZERO,
        "le second ne bouge pas",
    );

    // Un rang inconnu : rien.
    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    driver.apply_force(ASSEMBLY, 2, Vec3::new(1000.0, 0.0, 0.0), Vec3::ZERO, false);
    driver.apply_torque(ASSEMBLY, 9, Vec3::new(0.0, 1000.0, 0.0));
    driver.apply_impulse(ASSEMBLY, 7, Vec3::new(1000.0, 0.0, 0.0), Vec3::ZERO, false);
    driver.advance_all(0.05);
    for id in ids {
        assert_eq!(
            vitesse(&mut driver, id),
            Vec3::ZERO,
            "aucun corps de ce rang"
        );
    }

    // Impulsion et couple sur le second corps : 1 000 N·s font 1 m/s ; 1 000 N·m pendant un tick sur un moment
    // d'inertie de 1000 / 6 kg·m² font 0,3 rad/s.
    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    driver.apply_impulse(ASSEMBLY, 1, Vec3::new(0.0, 0.0, 1000.0), Vec3::ZERO, false);
    driver.apply_torque(ASSEMBLY, 1, Vec3::new(0.0, 1000.0, 0.0));
    driver.advance_all(0.05);
    vers(
        vitesse(&mut driver, ids[1]),
        Vec3::new(0.0, 0.0, 1.0),
        "l'impulsion",
    );
    vers(
        vitesse_angulaire(&mut driver, ids[1]),
        Vec3::new(0.0, 0.3, 0.0),
        "le couple",
    );
    vers(vitesse(&mut driver, ids[0]), Vec3::ZERO, "la racine reste");
}

/// Une entrée de `SET_BODY_FORCES` : rang du corps, repère, drapeaux, force, point, couple.
type Entree = (u16, u8, u8, [f32; 3], [f32; 3], [f32; 3]);

/// Un flux de commandes d'un seul `SET_BODY_FORCES`.
fn flux_des_forces(handle: Handle, entrees: &[Entree]) -> Vec<u8> {
    use ax_model::dm::commands::{opcode, CommandStreamHeader};
    let mut payload = handle.index.to_le_bytes().to_vec();
    payload.extend_from_slice(&handle.generation.to_le_bytes());
    payload.extend_from_slice(&u16::try_from(entrees.len()).unwrap().to_le_bytes());
    payload.extend_from_slice(&[0u8; 6]);
    for (corps, repere, drapeaux, force, point, couple) in entrees {
        payload.extend_from_slice(&corps.to_le_bytes());
        payload.push(*repere);
        payload.push(*drapeaux);
        for valeur in force.iter().chain(point).chain(couple) {
            payload.extend_from_slice(&valeur.to_le_bytes());
        }
    }
    let mut bytes = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    bytes.extend_from_slice(&0u32.to_le_bytes());
    bytes.extend_from_slice(&opcode::SET_BODY_FORCES.to_le_bytes());
    bytes.extend_from_slice(&u32::try_from(payload.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&payload);
    while !bytes.len().is_multiple_of(8) {
        bytes.push(0);
    }
    bytes
}

#[test]
fn adr204_d7_set_body_forces_tourne_une_force_locale_avec_le_corps() {
    use ax_model::dm::commands::{body_force_flags, body_force_frame};
    // Le second corps tourné d'un quart de tour autour de Y : son +X est le −Z du monde.
    let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
    let pousse = |repere: u8| {
        let (mut driver, ids) = deux_libres(quart);
        let bytes = flux_des_forces(
            ASSEMBLY,
            &[(1, repere, 0, [1000.0, 0.0, 0.0], [0.0; 3], [0.0; 3])],
        );
        let outcome = ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
        assert_eq!((outcome.applied, outcome.ignored), (1, 0));
        driver.advance_all(0.05);
        let v = vitesse(&mut driver, ids[1]);
        vers(vitesse(&mut driver, ids[0]), Vec3::ZERO, "la racine reste");
        v
    };
    vers(
        pousse(body_force_frame::LOCAL),
        Vec3::new(0.0, 0.0, -0.05),
        "repère du corps",
    );
    vers(
        pousse(body_force_frame::WORLD),
        Vec3::new(0.05, 0.0, 0.0),
        "repère du monde",
    );

    // Un couple local autour de +X du corps tourne autour de −Z du monde ; deux entrées sur le même corps s'additionnent.
    let (mut driver, ids) = deux_libres(quart);
    let couple = (
        1,
        body_force_frame::LOCAL,
        0,
        [0.0; 3],
        [0.0; 3],
        [500.0, 0.0, 0.0],
    );
    let bytes = flux_des_forces(ASSEMBLY, &[couple, couple]);
    ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
    driver.advance_all(0.05);
    vers(
        vitesse_angulaire(&mut driver, ids[1]),
        Vec3::new(0.0, 0.0, -0.3),
        "couple local additionné",
    );

    // Au point : une force à un bloc du centre, le long de +Y du corps, le fait aussi tourner ; le rang ROOT_BODY vise
    // la racine.
    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    let bytes = flux_des_forces(
        ASSEMBLY,
        &[(
            ax_model::dm::commands::ROOT_BODY,
            body_force_frame::WORLD,
            body_force_flags::AT_POINT,
            [1000.0, 0.0, 0.0],
            [0.0, 1.0, 0.0],
            [0.0; 3],
        )],
    );
    ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
    driver.advance_all(0.05);
    vers(
        vitesse(&mut driver, ids[0]),
        Vec3::new(0.05, 0.0, 0.0),
        "au point",
    );
    assert!(
        vitesse_angulaire(&mut driver, ids[0]).z < -0.1,
        "au-dessus du centre, elle fait tourner vers −Z : {:?}",
        vitesse_angulaire(&mut driver, ids[0])
    );
}

#[test]
fn adr204_d7_les_forces_d_un_tick_s_oublient_au_suivant() {
    use ax_model::dm::commands::body_force_frame;
    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    let bytes = flux_des_forces(
        ASSEMBLY,
        &[(
            1,
            body_force_frame::WORLD,
            0,
            [1000.0, 0.0, 0.0],
            [0.0; 3],
            [0.0; 3],
        )],
    );
    ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
    driver.advance_all(0.05);
    let apres_un = vitesse(&mut driver, ids[1]);
    driver.advance_all(0.05);
    driver.advance_all(0.05);
    vers(
        vitesse(&mut driver, ids[1]),
        apres_un,
        "sans nouvel envoi, plus de force",
    );
}

#[test]
fn adr204_d7_set_body_forces_refuse_un_flux_hors_bornes() {
    use ax_model::dm::commands::{body_force_frame, MAX_BODY_FORCES};
    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    let une = (
        1,
        body_force_frame::WORLD,
        0,
        [1000.0, 0.0, 0.0],
        [0.0; 3],
        [0.0; 3],
    );
    let trop = vec![une; usize::from(MAX_BODY_FORCES) + 1];
    assert_eq!(
        ax_physics::apply_command_stream(&mut driver, &flux_des_forces(ASSEMBLY, &trop), 1),
        Err(ax_physics::CommandError::InvalidField),
        "au-delà de 64 entrées"
    );
    let juste = vec![une; usize::from(MAX_BODY_FORCES)];
    assert!(
        ax_physics::apply_command_stream(&mut driver, &flux_des_forces(ASSEMBLY, &juste), 1)
            .is_ok()
    );
    driver.advance_all(0.05);
    vers(
        vitesse(&mut driver, ids[1]),
        Vec3::new(64.0 * 0.05, 0.0, 0.0),
        "les 64 entrées s'additionnent",
    );
    // Un repère inconnu, un rang inconnu, une valeur non finie : écartés, sans toucher aux autres.
    let (mut driver, ids2) = deux_libres(Quat::IDENTITY);
    let bytes = flux_des_forces(
        ASSEMBLY,
        &[
            (1, 7, 0, [1000.0, 0.0, 0.0], [0.0; 3], [0.0; 3]),
            (
                4,
                body_force_frame::WORLD,
                0,
                [1000.0, 0.0, 0.0],
                [0.0; 3],
                [0.0; 3],
            ),
            (
                1,
                body_force_frame::WORLD,
                0,
                [f32::NAN, 0.0, 0.0],
                [0.0; 3],
                [0.0; 3],
            ),
            (
                1,
                body_force_frame::WORLD,
                0,
                [1000.0, 0.0, 0.0],
                [0.0; 3],
                [0.0, f32::INFINITY, 0.0],
            ),
            (
                0,
                body_force_frame::WORLD,
                0,
                [0.0, 1000.0, 0.0],
                [0.0; 3],
                [0.0; 3],
            ),
        ],
    );
    ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
    driver.advance_all(0.05);
    vers(
        vitesse(&mut driver, ids2[1]),
        Vec3::ZERO,
        "rien de valable sur le second",
    );
    vers(
        vitesse(&mut driver, ids2[0]),
        Vec3::new(0.0, 0.05, 0.0),
        "le rang 0 vise la racine",
    );
}

#[test]
fn adr204_d7_un_corps_nomme_se_mene_seul_sur_une_assembly_figee() {
    let (mut driver, ids) = deux_libres(Quat::IDENTITY);
    let racine = position(&mut driver, ids[0]);
    let cible = DVec3::new(2.0, 13.0, 1.0);
    // Vivante, rien : seule une assembly figée se mène (Q4).
    driver.apply_set_kinematic(ASSEMBLY, 1, cible, Quat::IDENTITY);
    driver.advance_all(0.05);
    assert!(
        (position(&mut driver, ids[1]) - Vec3::new(2.0, 10.0, 0.0)).length() < 1e-3,
        "vivante, elle ne se mène pas"
    );
    assert!(driver.set_frozen(ASSEMBLY, true));
    let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
    driver.apply_set_kinematic(ASSEMBLY, 1, cible, quart);
    driver.advance_all(0.05);
    let second = driver.world_mut(0).unwrap().pose(ids[1]).unwrap();
    assert!(
        (second.translation - cible.as_vec3()).length() < 1e-3,
        "le corps de rang 1 arrive : {:?}",
        second.translation
    );
    assert!(second.rotation.angle_between(quart) < 1e-3, "et tourne");
    assert!(
        (position(&mut driver, ids[0]) - racine).length() < 1e-6,
        "la racine reste où elle est"
    );
    // Un rang inconnu : rien.
    driver.apply_set_kinematic(ASSEMBLY, 6, DVec3::new(9.0, 9.0, 9.0), Quat::IDENTITY);
    driver.advance_all(0.05);
    assert!((position(&mut driver, ids[1]) - cible.as_vec3()).length() < 1e-3);

    // Le rang 0 est le corps racine : il mène l'assembly entière, comme sans rang ; un corps mené au même pas arrive
    // à sa propre pose, la racine à la sienne.
    driver.apply_set_kinematic(ASSEMBLY, 0, DVec3::new(0.0, 20.0, 0.0), Quat::IDENTITY);
    driver.advance_all(0.05);
    let ecart = position(&mut driver, ids[1]) - position(&mut driver, ids[0]);
    assert!(
        (ecart - (cible.as_vec3() - racine)).length() < 1e-3,
        "le rang 0 mène tout d'un bloc : {ecart:?}"
    );
    driver.apply_set_kinematic(ASSEMBLY, 0, DVec3::new(0.0, 30.0, 0.0), Quat::IDENTITY);
    driver.apply_set_kinematic(ASSEMBLY, 1, DVec3::new(5.0, 30.0, 0.0), Quat::IDENTITY);
    driver.advance_all(0.05);
    assert!(
        (position(&mut driver, ids[0]) - Vec3::new(0.0, 30.0, 0.0)).length() < 1e-3,
        "la racine arrive à sa pose"
    );
    assert!(
        (position(&mut driver, ids[1]) - Vec3::new(5.0, 30.0, 0.0)).length() < 1e-3,
        "le corps nommé à la sienne"
    );
}

#[test]
fn adr204_d7_un_corps_que_le_gel_ne_tient_pas_ne_se_mene_pas() {
    // Un corps cinématique d'une assembly figée n'est pas tenu par le gel : il ne se mène pas par elle.
    let mut driver = pilote(128.0, 2048);
    let mut second = corps(3, Vec3::new(2.0, 0.0, 0.0));
    second.kind = BodyKind::Kinematic;
    second.desc = BodyDesc::undeclared(1);
    let ids = creer(
        &mut driver,
        ASSEMBLY,
        spawn([0.0, 10.0, 0.0], Quat::IDENTITY),
        &[corps(0, Vec3::ZERO), second],
        false,
    )
    .expect("assembly créée");
    assert!(driver.set_frozen(ASSEMBLY, true));
    driver.apply_set_kinematic(ASSEMBLY, 1, DVec3::new(2.0, 15.0, 0.0), Quat::IDENTITY);
    driver.advance_all(0.05);
    assert!(
        (position(&mut driver, ids[1]) - Vec3::new(2.0, 10.0, 0.0)).length() < 1e-4,
        "le corps cinématique reste"
    );
}

/// Un bras d'une tonne, à deux blocs d'une charnière d'axe Z sur une racine statique, sous la pesanteur.
fn bras(driver: &mut SimDriver) -> Vec<BodyId> {
    driver.apply_dimension_env(0, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
    let b_at = Vec3::new(2.0, 0.0, 0.0);
    let mut racine = corps(0, Vec3::ZERO);
    racine.kind = BodyKind::Static;
    racine.desc = BodyDesc::undeclared(0);
    let mut joint = soudure(0, 1, b_at);
    let frame = Quat::from_rotation_arc(Vec3::X, Vec3::Z);
    joint.spec.kind = JointKind::Revolute;
    joint.spec.frame_a = (Vec3::ZERO, frame);
    joint.spec.frame_b = (-b_at, frame);
    driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
            &[racine, corps(1, b_at)],
            &[joint],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("assembly valide")
}

/// La trajectoire de l'angle du bras sur `ticks` ticks : un régulateur qui lit la position et la vitesse du joint au
/// début de chaque tick et pose un couple local d'axe Z par `SET_BODY_FORCES` (s'il est `tenu`), une poussée vers le bas
/// au tick 20.
fn trajectoire_du_bras(tenu: bool, ticks: usize) -> Vec<f32> {
    use ax_model::dm::commands::body_force_frame;
    let mut driver = pilote(128.0, 2048);
    let ids = bras(&mut driver);
    let poids = 1000.0 * 9.81 * 2.0;
    let mut angles = Vec::with_capacity(ticks);
    for tick in 0..ticks {
        let etats = driver.collect_reports().joints;
        let (position, vitesse) = etats
            .first()
            .map_or((0.0, 0.0), |e| (e.position, e.velocity));
        angles.push(position);
        if tenu {
            let couple = poids * position.cos() - 100_000.0 * position - 40_000.0 * vitesse;
            let bytes = flux_des_forces(
                ASSEMBLY,
                &[(
                    1,
                    body_force_frame::LOCAL,
                    0,
                    [0.0; 3],
                    [0.0; 3],
                    [0.0, 0.0, couple],
                )],
            );
            ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
        }
        if tick == 20 {
            driver.apply_impulse(ASSEMBLY, 1, Vec3::new(0.0, -2000.0, 0.0), Vec3::ZERO, false);
        }
        driver.advance_all(0.05);
    }
    let _ = ids;
    angles
}

#[test]
fn adr204_d7_un_bras_tenu_par_un_regulateur_revient_apres_une_poussee() {
    // La preuve de la tranche 4, au natif : tenu à l'horizontale, poussé, il revient.
    let tenu = trajectoire_du_bras(true, 100);
    let avant = tenu[15..20].iter().fold(0f32, |m, a| m.max(a.abs()));
    assert!(avant < 0.02, "tenu avant la poussée : {avant}");
    let ecart = tenu[21..40].iter().fold(0f32, |m, a| m.min(*a));
    assert!(ecart < -0.05, "la poussée l'écarte vers le bas : {ecart}");
    let fin = tenu[80..].iter().fold(0f32, |m, a| m.max(a.abs()));
    assert!(fin < 0.01, "il revient à l'horizontale : {fin}");
    // Témoin sans régulateur : le bras tombe.
    let libre = trajectoire_du_bras(false, 40);
    assert!(
        libre[19] < -0.5,
        "sans régulateur, il tombe : {}",
        libre[19]
    );
}

#[test]
fn adr204_d7_deux_mondes_aux_memes_forces_restent_aux_memes_bits() {
    // Le serveur et le monde prédit reçoivent les mêmes sorties de contrôleur : mêmes bits (C-16).
    let pose_finale = || {
        use ax_model::dm::commands::body_force_frame;
        let mut driver = pilote(128.0, 2048);
        let ids = bras(&mut driver);
        for tick in 0..40u16 {
            let t = f32::from(tick);
            let bytes = flux_des_forces(
                ASSEMBLY,
                &[
                    (
                        1,
                        body_force_frame::LOCAL,
                        1,
                        [0.0, 50.0 * t, 0.0],
                        [0.5, 0.0, 0.0],
                        [0.0, 0.0, 20_000.0],
                    ),
                    (
                        1,
                        body_force_frame::WORLD,
                        0,
                        [10.0 * t, 0.0, 0.0],
                        [0.0; 3],
                        [0.0; 3],
                    ),
                ],
            );
            ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
            driver.advance_all(0.05);
        }
        let pose = driver.world_mut(0).unwrap().pose(ids[1]).unwrap();
        (
            pose.translation.to_array().map(f32::to_bits),
            pose.rotation.to_array().map(f32::to_bits),
        )
    };
    assert_eq!(pose_finale(), pose_finale());
}

/// L'angle de repos d'un bras de 20 kg, à un bloc d'une charnière d'axe Z sur une racine statique, tenu par un régulateur
/// de raideur 3000 N·m/rad (celui du GameTest d'ADR-204 D7), sous un joueur de `masse` kg (ADR-178 D6) reposé à chaque tick
/// comme le serveur le pose : sa boîte de 0,6 × 1,8 × 0,6, centrée à `levier` blocs de la charnière, repose sur le dessus du
/// bras par son coin le plus haut — la collision du joueur est celle de sa boîte (D1) —, `ecart` blocs plus haut ; son proxy a
/// la forme `forme`, à la vitesse nulle.
fn bras_sous_un_joueur(masse: f32, levier: f32, ecart: f32, forme: ProxyShape) -> f32 {
    use ax_model::dm::commands::body_force_frame;
    let mut driver = pilote(128.0, 2048);
    driver.apply_dimension_env(0, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
    let b_at = Vec3::new(1.0, 0.0, 0.0);
    let mut racine = corps(0, Vec3::ZERO);
    racine.kind = BodyKind::Static;
    racine.desc = BodyDesc::undeclared(0);
    let mut bras = corps(1, b_at);
    bras.colliders = vec![boite(20.0)];
    let mut joint = soudure(0, 1, b_at);
    let frame = Quat::from_rotation_arc(Vec3::X, Vec3::Z);
    joint.spec.kind = JointKind::Revolute;
    joint.spec.frame_a = (Vec3::ZERO, frame);
    joint.spec.frame_b = (-b_at, frame);
    let ids = driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            spawn([0.0, 64.0, 0.0], Quat::IDENTITY),
            &[racine, bras],
            &[joint],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("assembly valide");
    let poids_du_bras = 20.0 * 9.81 * 1.0;
    let mut angle = 0.0;
    for _ in 0..200 {
        let etats = driver.collect_reports().joints;
        let (position, vitesse) = etats
            .first()
            .map_or((0.0, 0.0), |e| (e.position, e.velocity));
        angle = position;
        let couple = poids_du_bras * position.cos() - 3000.0 * position - 370.0 * vitesse;
        let bytes = flux_des_forces(
            ASSEMBLY,
            &[(
                1,
                body_force_frame::LOCAL,
                0,
                [0.0; 3],
                [0.0; 3],
                [0.0, 0.0, couple],
            )],
        );
        driver.begin_tick();
        ax_physics::apply_command_stream(&mut driver, &bytes, 1).unwrap();
        if masse > 0.0 {
            let pose = driver
                .world_mut(0)
                .and_then(|world| world.pose(ids[1]))
                .expect("le bras existe");
            // Le dessus du bras, au monde : une droite passant par son milieu, de direction l'axe x du bras.
            let milieu = pose.translation + pose.rotation * Vec3::new(0.0, 0.5, 0.0);
            let long = pose.rotation * Vec3::X;
            let dessus = |x: f32| milieu.y + (x - milieu.x) * long.y / long.x;
            let pieds = dessus(levier - 0.3).max(dessus(levier + 0.3)) + ecart;
            driver.set_entity_proxies(
                0,
                vec![EntityProxy {
                    entity: 1,
                    center: DVec3::new(f64::from(levier), f64::from(pieds) + 0.9, 0.0),
                    half_extents: [0.3, 0.9, 0.3],
                    velocity: Vec3::ZERO,
                    shape: forme,
                    mass: masse,
                }],
            );
        }
        driver.sync_entity_proxies();
        driver.advance_all(0.05);
    }
    angle
}

#[test]
fn adr178_d6_un_joueur_porte_pese_sur_le_corps_secondaire_par_sa_boite() {
    // La précision d'ADR-178 du 2026-12-13. Au natif, le poids d'un joueur porté par un corps autre que le corps racine
    // s'applique à ce corps : le ressort du régulateur le porte, k·Δθ = m·g·r — quand le proxy a la forme de la boîte sur
    // laquelle le joueur se tient. Le bras penché, la boîte s'appuie sur son arête amont, à une demi-largeur (0,3) de son
    // centre vers la charnière : r est le levier de cette arête.
    let seul = bras_sous_un_joueur(0.0, 1.0, 0.0, ProxyShape::Box);
    assert!(seul.abs() < 1e-3, "sans joueur, le bras se tient : {seul}");
    for levier in [0.85f32, 1.0, 1.2] {
        let angle = bras_sous_un_joueur(80.0, levier, 0.0, ProxyShape::Box);
        let ressort = 3000.0 * (seul - angle);
        let poids = 80.0 * 9.81 * (levier - 0.3);
        assert!(
            ressort > 0.9 * poids && ressort < 1.1 * poids,
            "à {levier} bloc, k·Δθ = {ressort} N·m pour m·g·r = {poids} N·m (angle {angle})"
        );
    }
    // Une capsule à la même place : sa boîte repose sur le bras incliné par son coin, et le bas de la capsule flotte de
    // 0,3·(sin θ + cos θ − 1) ; reposé sans vitesse, un proxy ne tombe que de g·dt²/2 = 1,23 cm par tick : passé quelques
    // centièmes de radian, elle ne touche plus. C'était le défaut du bras (2026-12-13).
    let capsule = bras_sous_un_joueur(80.0, 1.0, 0.0, ProxyShape::Capsule);
    assert!(
        3000.0 * (seul - capsule) < 0.5 * 80.0 * 9.81,
        "une capsule ne porte pas la moitié du poids : {capsule}"
    );
    // Une boîte qui flotte de 2 cm ne touche jamais non plus : d'où la place posée sur le corps (`ServerCarry.settle`).
    let suspendu = bras_sous_un_joueur(80.0, 1.0, 0.02, ProxyShape::Box);
    assert!(
        (suspendu - seul).abs() < 1e-3,
        "à 2 cm au-dessus, il ne pèse pas : {suspendu}"
    );
}
