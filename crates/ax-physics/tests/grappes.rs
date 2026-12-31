//! ADR-207, tranche 2 : les grappes de simulation (R-610, R-462, R-613, CAP-82, CAP-37).
//!
//! Preuves de la tranche, au natif : deux joueurs à 100 000 blocs l'un de l'autre font deux grappes, chaque corps à
//! moins de 1 024 blocs de son origine ; un véhicule qui roule vers l'autre fusionne avant le choc, et le choc a lieu ;
//! aucune oscillation à la distance de fusion ; une téléportation à 640 et à 100 000 blocs emporte un ensemble attaché
//! entier, au bit près entre ses corps ; le plafond de R-613 se juge sur toutes les grappes ; tuiles et volumes de
//! fluide se posent dans la grappe la plus proche ; une migration garde l'état au bit près ; même ordre d'itération
//! d'une passe à l'autre.
//!
//! Chaque tick suit l'ordre de la frontière (`axion_sim_submit` puis `axion_sim_collect`) : observateurs, proxies,
//! gestion d'activité, pas, récolte, mondes vides libérés, gestion des grappes, puis rebasage.

use ax_math::{DVec3, FloatingOrigin, Quat, Vec3};
use ax_model::dm::attachments::{attachment_kind, Attach};
use ax_model::dm::commands::ROOT_BODY;
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    ActivityReport, AssemblyBody, AxisMode, BodyCollider, BodyDesc, BodyId, BodyKind, BodyState,
    BreakThresholds, CollisionGroups, ContactMaterial, EntityProxy, Handle, JointKind, JointSpec,
    PhysicsConfig, PhysicsWorld, ProxyShape, Shape, SimDriver, SimSettings, CLUSTER_HYSTERESIS,
};

/// Les boîtes de fluide d'une même masse volumique, au format de `set_world_fluid_tile` (ADR-213 D3).
fn dense(boxes: &[[f32; 6]], density: f32) -> Vec<[f32; 7]> {
    boxes
        .iter()
        .map(|b| [b[0], b[1], b[2], b[3], b[4], b[5], density])
        .collect()
}

const TICK: f32 = 1.0 / 20.0;
const A: Handle = Handle::new(1, 1);
const B: Handle = Handle::new(2, 1);
const C: Handle = Handle::new(3, 1);
const D: Handle = Handle::new(4, 1);

fn boite(demi: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [demi, demi, demi],
        },
        density: 500.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

fn creer(driver: &mut SimDriver, handle: Handle, position: DVec3, kind: BodyKind) -> BodyId {
    driver
        .create_assembly(
            0,
            handle,
            WorldTransform {
                position: position.to_array(),
                rotation: Quat::IDENTITY.to_array(),
            },
            kind,
            &[boite(1.0)],
        )
        .expect("une boîte valide")
}

/// Un pilote sans gravité : les véhicules d'essai filent droit, comme conduits.
fn pilote_sans_gravite(settings: SimSettings) -> SimDriver {
    let mut driver = SimDriver::with_settings(settings);
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    driver
}

/// Lance une assembly à `vitesse`, par une impulsion à son centre de masse.
fn lancer(driver: &mut SimDriver, handle: Handle, vitesse: Vec3) {
    let world = driver.assembly_world_ref(handle).expect("assembly");
    let (_, body) = driver.assembly_body(handle).expect("assembly");
    let masse = world.body_mass(body).expect("masse");
    driver.apply_impulse(handle, ROOT_BODY, vitesse * masse, Vec3::ZERO, false);
}

/// Un tick, dans l'ordre de la frontière ; rend la gestion d'activité et le nombre de migrations.
fn tick(driver: &mut SimDriver, observateurs: &[DVec3]) -> (ActivityReport, usize) {
    driver.begin_tick();
    driver.set_observers(0, observateurs);
    driver.sync_entity_proxies();
    let activite = driver.manage_activity();
    driver.advance_all(TICK);
    let _ = driver.collect_reports();
    let _ = driver.drain_events();
    driver.release_idle_dimensions();
    let migrations = driver.manage_clusters();
    driver.rebase_where_needed();
    (activite, migrations)
}

/// La position du monde du corps racine d'une assembly.
fn position(driver: &SimDriver, handle: Handle) -> DVec3 {
    let world = driver.assembly_world_ref(handle).expect("assembly");
    let (_, body) = driver.assembly_body(handle).expect("assembly");
    world
        .origin()
        .to_world(world.pose(body).expect("pose").translation)
}

fn vitesse(driver: &SimDriver, handle: Handle) -> Vec3 {
    let world = driver.assembly_world_ref(handle).expect("assembly");
    let (_, body) = driver.assembly_body(handle).expect("assembly");
    world.velocity(body).expect("vitesse")
}

/// R-462 : la grappe se rebase quand le centre de sa zone dépasse 1 024 blocs de son origine. Avec un véhicule et son
/// joueur, la zone couvre le mouvement d'un tick (le joueur est déclaré avant le pas) : un corps reste à moins de 1 024
/// blocs plus ce mouvement, 1,5 bloc à 30 m/s.
fn tout_pres_de_son_origine(driver: &SimDriver) {
    for grappe in driver.clusters() {
        assert!(
            grappe.reach < 1025.5,
            "grappe {:?} : un corps à {} blocs de son origine",
            (grappe.dimension, grappe.cluster),
            grappe.reach
        );
    }
}

#[test]
fn deux_joueurs_a_100000_blocs_font_deux_grappes_chacune_pres_de_son_origine() {
    let mut driver = pilote_sans_gravite(SimSettings::default());
    creer(
        &mut driver,
        A,
        DVec3::new(0.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(100_000.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    lancer(&mut driver, A, Vec3::new(0.0, 0.0, 30.0));
    lancer(&mut driver, B, Vec3::new(0.0, 0.0, -30.0));
    // 40 s à 30 m/s : 1 200 blocs chacun, de quoi rebaser chaque grappe au moins une fois.
    for _ in 0..800 {
        let joueurs = [position(&driver, A), position(&driver, B)];
        tick(&mut driver, &joueurs);
        assert_eq!(driver.cluster_count(), 2, "deux grappes, une par joueur");
        assert_ne!(driver.assembly_cluster(A), driver.assembly_cluster(B));
        tout_pres_de_son_origine(&driver);
    }
    assert!(
        position(&driver, A).z > 1_100.0,
        "A a roulé : {}",
        position(&driver, A)
    );
    assert!(
        position(&driver, B).z < -1_100.0,
        "B a roulé : {}",
        position(&driver, B)
    );
    for grappe in driver.clusters() {
        assert_ne!(
            grappe.origin,
            DVec3::ZERO,
            "chaque grappe a quitté l'origine du monde"
        );
    }
}

/// B part de 2 000 blocs vers A, immobile ; A et B ont chacun leur joueur. Rend la distance à laquelle les grappes ont
/// fusionné et la vitesse de A après le choc.
fn choc(driver: &mut SimDriver) -> (Option<f64>, Vec3) {
    creer(driver, A, DVec3::new(0.5, 64.0, 0.5), BodyKind::Dynamic);
    creer(driver, B, DVec3::new(2_000.5, 64.0, 0.5), BodyKind::Dynamic);
    lancer(driver, B, Vec3::new(-40.0, 0.0, 0.0));
    let mut fusion = None;
    for _ in 0..1_200 {
        let joueurs = [position(driver, A), position(driver, B)];
        tick(driver, &joueurs);
        if fusion.is_none() && driver.assembly_cluster(A) == driver.assembly_cluster(B) {
            fusion = Some(position(driver, B).distance(position(driver, A)));
        }
        tout_pres_de_son_origine(driver);
    }
    (fusion, vitesse(driver, A))
}

#[test]
fn un_vehicule_qui_roule_vers_l_autre_fusionne_avant_le_choc() {
    let mut driver = pilote_sans_gravite(SimSettings::default());
    let (fusion, apres) = choc(&mut driver);
    let fusion = fusion.expect("les deux grappes ont fusionné");
    assert!(
        fusion > 2.0 && fusion <= driver.merge_distance(),
        "fusion à {fusion} blocs : avant le contact, sous la distance de fusion"
    );
    assert_eq!(driver.cluster_count(), 1);
    assert!(apres.x < -1.0, "A, heurté, part vers -x : {apres}");
}

#[test]
fn pas_d_oscillation_a_la_distance_de_fusion() {
    let mut driver = pilote_sans_gravite(SimSettings::default());
    let fusion = driver.merge_distance();
    creer(
        &mut driver,
        A,
        DVec3::new(0.5, 64.0, 0.5),
        BodyKind::Kinematic,
    );
    let place = |x: f64| DVec3::new(0.5 + x, 64.0, 0.5);
    creer(&mut driver, B, place(fusion + 40.0), BodyKind::Kinematic);
    let mener = |driver: &mut SimDriver, x: f64| {
        driver.apply_set_kinematic(B, ROOT_BODY, place(x), Quat::IDENTITY);
        let joueurs = [position(driver, A), place(x)];
        tick(driver, &joueurs).1
    };
    assert_eq!(mener(&mut driver, fusion + 40.0), 0);
    assert_eq!(
        driver.cluster_count(),
        2,
        "au-delà de la distance de fusion"
    );
    assert_eq!(mener(&mut driver, fusion - 8.0), 1, "sous elle, une fusion");
    assert_eq!(driver.cluster_count(), 1);
    let mut migrations = 0;
    for pas in 0..20 {
        let x = if pas % 2 == 0 {
            fusion + 8.0
        } else {
            fusion - 8.0
        };
        migrations += mener(&mut driver, x);
        assert_eq!(driver.cluster_count(), 1, "l'hystérésis garde la grappe");
    }
    assert_eq!(
        migrations, 0,
        "aucune migration de part et d'autre de la distance de fusion"
    );
    assert_eq!(mener(&mut driver, fusion + CLUSTER_HYSTERESIS + 8.0), 1);
    assert_eq!(
        driver.cluster_count(),
        2,
        "au-delà de l'hystérésis, la séparation"
    );
}

fn attache_rigide(ecart: f32) -> Attach {
    let repere = |x: f32| [x, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0];
    Attach {
        id: 7,
        kind: attachment_kind::RIGID,
        _pad0: [0; 3],
        a: A,
        a_node: 0,
        b_node: 0,
        b: B,
        a_frame: repere(ecart / 2.0),
        _pad1: 0,
        b_frame: repere(-ecart / 2.0),
        _pad2: 0,
        world: [0.0; 3],
        max_force: f32::INFINITY,
        max_torque: f32::INFINITY,
        cone: 0.0,
        length: 0.0,
        min_length: 0.0,
        max_length: 0.0,
        speed: 0.0,
        _pad3: 0,
    }
}

#[test]
fn une_teleportation_a_640_puis_a_100000_blocs_emporte_l_ensemble_avec_son_joueur() {
    let mut driver = pilote_sans_gravite(SimSettings::default());
    // C garde la grappe de départ ; A et B, attachés, font l'ensemble qu'on téléporte (CAP-37).
    creer(
        &mut driver,
        C,
        DVec3::new(-20.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        A,
        DVec3::new(0.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(3.5037, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    assert!(driver.apply_attach(&attache_rigide(3.0037)));
    let depart = driver.assembly_cluster(A).expect("grappe");
    assert_eq!(driver.assembly_cluster(B), Some(depart));
    assert_eq!(driver.assembly_cluster(C), Some(depart));
    for _ in 0..5 {
        let joueurs = [position(&driver, A), position(&driver, C)];
        tick(&mut driver, &joueurs);
    }
    let ecart = position(&driver, B) - position(&driver, A);

    let mut sauts = Vec::new();
    for arrivee in [
        DVec3::new(640.5, 64.0, 0.5),
        DVec3::new(100_640.5, 64.0, 0.5),
    ] {
        driver.move_assembly(A, arrivee, Quat::IDENTITY, true);
        let grappe = driver.assembly_cluster(A).expect("grappe");
        sauts.push(grappe);
        assert_ne!(grappe, depart, "l'ensemble quitte la grappe de départ");
        assert_eq!(
            driver.assembly_cluster(B),
            Some(grappe),
            "l'ensemble entier"
        );
        let arrive = position(&driver, A);
        assert!(
            arrive.distance(arrivee) < 1e-4,
            "la racine arrive où on l'envoie : {arrive}"
        );
        let garde = position(&driver, B) - position(&driver, A);
        assert!(
            garde.distance(ecart) < 1e-4,
            "B garde sa place près de A : {garde} pour {ecart}"
        );
        tout_pres_de_son_origine(&driver);
        // Le joueur à bord suit : il n'éloigne pas sa grappe de son ensemble.
        for _ in 0..5 {
            let joueurs = [position(&driver, A), position(&driver, C)];
            tick(&mut driver, &joueurs);
            tout_pres_de_son_origine(&driver);
        }
        assert_eq!(driver.assembly_cluster(A), Some(grappe));
        assert_eq!(driver.assembly_cluster(C), Some(depart), "C reste chez lui");
    }
    assert_ne!(sauts[0], sauts[1]);
    assert_eq!(
        driver.cluster_count(),
        2,
        "la grappe des 640 blocs, vidée, a disparu"
    );
    let apres = position(&driver, B) - position(&driver, A);
    assert!(apres.distance(ecart) < 1e-3, "l'attache tient : {apres}");
}

#[test]
fn le_plafond_de_corps_actifs_se_juge_sur_toutes_les_grappes() {
    let mut driver = pilote_sans_gravite(SimSettings {
        max_active_bodies: 1,
        ..SimSettings::default()
    });
    creer(
        &mut driver,
        A,
        DVec3::new(0.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(100_000.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    lancer(&mut driver, A, Vec3::new(0.0, 0.0, 5.0));
    lancer(&mut driver, B, Vec3::new(0.0, 0.0, 5.0));
    let joueurs = [position(&driver, A), position(&driver, B)];
    let (premier, _) = tick(&mut driver, &joueurs);
    assert_eq!(driver.cluster_count(), 2);
    assert_eq!(
        premier.slept_by_cap, 1,
        "le corps de trop s'endort, bien que seul dans sa grappe"
    );
    let joueurs = [position(&driver, A), position(&driver, B)];
    let (activite, _) = tick(&mut driver, &joueurs);
    assert!(
        activite.over_cap,
        "deux corps à portée pour un plafond d'un"
    );
    assert_eq!(
        activite.active, 1,
        "un seul actif, toutes grappes comprises"
    );
}

/// À distance égale d'un observateur, le plafond garde le plus jeune (R-613) : la grappe neuve d'un corps tout juste né
/// ne le fait pas passer pour le plus ancien. Trois corps naissent dans la première grappe : le compteur de la
/// dimension est déjà à 3 quand le quatrième naît dans une autre.
#[test]
fn le_plafond_garde_le_plus_jeune_d_une_grappe_a_l_autre() {
    plafond_entre_grappes(false);
}

/// Le monde de la première grappe peut naître avant tout corps, par `world_or_create` (le contexte de la frontière
/// s'en sert) : son compteur de naissances est celui de la dimension, lui aussi.
#[test]
fn le_plafond_garde_le_plus_jeune_quand_le_premier_monde_est_cree_a_la_main() {
    plafond_entre_grappes(true);
}

fn plafond_entre_grappes(monde_d_abord: bool) {
    let reglages = SimSettings {
        max_active_bodies: 2,
        ..SimSettings::default()
    };
    // `apply_dimension_env` ouvre le premier monde s'il n'existe pas : pour que `world_or_create` le crée, il passe avant.
    let mut driver = if monde_d_abord {
        let mut driver = SimDriver::with_settings(reglages);
        let config = PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration");
        let _ = driver.world_or_create(0, config, FloatingOrigin::new(DVec3::ZERO));
        driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
        driver
    } else {
        pilote_sans_gravite(reglages)
    };
    creer(
        &mut driver,
        A,
        DVec3::new(-1.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(6.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        D,
        DVec3::new(2.5, 64.0, 4.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        C,
        DVec3::new(100_004.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    for handle in [A, B, C, D] {
        lancer(&mut driver, handle, Vec3::new(0.0, 0.0, 5.0));
    }
    assert_ne!(driver.assembly_cluster(B), driver.assembly_cluster(C));
    // Un observateur à quatre blocs de chacun, sans qu'aucune boîte n'en touche une autre : l'égalité de distance ne
    // laisse que l'âge pour trancher.
    let joueurs = [DVec3::new(2.5, 64.0, 0.5), DVec3::new(100_000.5, 64.0, 0.5)];
    let (rapport, _) = tick(&mut driver, &joueurs);
    assert_eq!(rapport.slept_by_cap, 2, "deux corps de trop");
    let dort = |handle: Handle| {
        let (_, corps) = driver.assembly_body(handle).expect("assembly");
        driver
            .assembly_world_ref(handle)
            .expect("monde")
            .is_sleeping(corps)
            .expect("corps")
    };
    assert!(!dort(C), "le plus jeune reste éveillé");
    assert!(!dort(D), "le deuxième plus jeune aussi");
    assert!(dort(B), "le troisième s'endort");
    assert!(dort(A), "le plus ancien s'endort");
}

#[test]
fn tuiles_et_fluides_se_posent_dans_la_grappe_la_plus_proche() {
    let mut driver = SimDriver::new();
    creer(
        &mut driver,
        A,
        DVec3::new(8.0, 66.0, 8.0),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(100_008.0, 66.0, 8.0),
        BodyKind::Dynamic,
    );
    let ici = [0, 4, 0];
    let loin = [6_250, 4, 0];
    let sol = [[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]];
    assert!(driver.set_world_tile(0, ici, &sol, ContactMaterial::default()));
    assert!(driver.set_world_tile(0, loin, &sol, ContactMaterial::default()));
    assert!(driver.set_world_fluid_tile(
        0,
        [6_250, 3, 0],
        &dense(&[[0.0, 0.0, 0.0, 16.0, 16.0, 16.0]], 1000.0)
    ));
    let grappe_a = driver.assembly_cluster(A).expect("grappe").1;
    let grappe_b = driver.assembly_cluster(B).expect("grappe").1;
    assert_ne!(grappe_a, grappe_b);
    assert_eq!(driver.world_tile_posed(0, ici).map(|t| t.0), Some(grappe_a));
    assert_eq!(
        driver.world_tile_posed(0, loin).map(|t| t.0),
        Some(grappe_b)
    );
    assert_eq!(driver.world_fluid_posed(0, [6_250, 3, 0]), Some(grappe_b));
    for _ in 0..60 {
        let joueurs = [position(&driver, A), position(&driver, B)];
        tick(&mut driver, &joueurs);
    }
    // Chacun repose sur sa tuile, le dessus à y = 65 : le centre d'une boîte de 2 blocs à 66.
    for handle in [A, B] {
        let y = position(&driver, handle).y;
        assert!(
            (y - 66.0).abs() < 0.05,
            "{handle:?} repose sur sa tuile : y = {y}"
        );
    }
    tout_pres_de_son_origine(&driver);
}

/// Un état d'assembly lu bit à bit.
fn bits(state: &BodyState) -> Vec<u64> {
    let mut out: Vec<u64> = state.position.iter().map(|v| v.to_bits()).collect();
    out.extend(state.rotation.iter().map(|v| u64::from(v.to_bits())));
    out.extend(state.lin_vel.iter().map(|v| u64::from(v.to_bits())));
    out.extend(state.ang_vel.iter().map(|v| u64::from(v.to_bits())));
    out.push(u64::from(state.flags));
    out
}

#[test]
fn l_ordre_d_iteration_est_le_meme_d_une_passe_a_l_autre() {
    let passe = || {
        let mut driver = pilote_sans_gravite(SimSettings::default());
        let mut releves = Vec::new();
        creer(
            &mut driver,
            A,
            DVec3::new(0.5, 64.0, 0.5),
            BodyKind::Dynamic,
        );
        creer(
            &mut driver,
            B,
            DVec3::new(1_000.5, 64.0, 0.5),
            BodyKind::Dynamic,
        );
        creer(
            &mut driver,
            C,
            DVec3::new(100_000.5, 64.0, 0.5),
            BodyKind::Dynamic,
        );
        lancer(&mut driver, B, Vec3::new(-40.0, 0.0, 0.0));
        for _ in 0..600 {
            let joueurs = [
                position(&driver, A),
                position(&driver, B),
                position(&driver, C),
            ];
            tick(&mut driver, &joueurs);
            let etats: Vec<(u32, Vec<u64>)> = driver
                .collect_reports()
                .states
                .iter()
                .map(|state| (state.handle.index, bits(state)))
                .collect();
            releves.push((
                driver
                    .clusters()
                    .iter()
                    .map(|g| (g.cluster, g.origin.to_array().map(f64::to_bits)))
                    .collect::<Vec<_>>(),
                etats,
            ));
        }
        releves
    };
    assert!(
        passe() == passe(),
        "deux passes, mêmes grappes et mêmes états au bit près, dans le même ordre"
    );
}

fn joint_libre(ancre: Vec3) -> JointSpec {
    JointSpec {
        kind: JointKind::Revolute,
        frame_a: (Vec3::ZERO, Quat::IDENTITY),
        frame_b: (-ancre, Quat::IDENTITY),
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

/// Deux corps sur une charnière, lancés en tournant, et un cube posé sur un sol : de quoi voir joints, impulsions,
/// masse, sommeil et contact.
fn scene_jumelle() -> (PhysicsWorld, [BodyId; 3]) {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    let racine = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 40.0, 0.0),
            Quat::IDENTITY,
            &[boite(0.5)],
        )
        .expect("racine");
    let bras = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(2.0, 40.0, 0.0),
            Quat::IDENTITY,
            &[boite(0.3)],
        )
        .expect("bras");
    world.set_body_identity(racine, A, 0);
    world.set_body_identity(bras, A, 1);
    world
        .add_joint(A, 0, racine, bras, &joint_libre(Vec3::new(2.0, 0.0, 0.0)))
        .expect("charnière");
    world.apply_impulse(
        bras,
        Vec3::new(0.0, 0.0, 30.0),
        Vec3::new(0.3, 0.0, 0.0),
        true,
    );
    let sol = world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(20.0, 0.0, 0.0),
            Quat::IDENTITY,
            &[boite(4.0)],
        )
        .expect("sol");
    let _ = sol;
    let cube = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(20.0, 5.0, 0.0),
            Quat::IDENTITY,
            &[boite(0.5)],
        )
        .expect("cube");
    world.set_body_identity(cube, B, 0);
    (world, [racine, bras, cube])
}

#[test]
fn une_migration_garde_l_etat_au_bit_pres() {
    let (mut jumelle, corps_jumelle) = scene_jumelle();
    let (mut source, _) = scene_jumelle();
    // Un monde d'arrivée déjà occupé : les corps migrés y prennent d'autres places que chez la jumelle.
    let mut arrivee = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    let autre = arrivee
        .add_assembly(
            BodyKind::Static,
            Vec3::new(-500.0, 0.0, 0.0),
            Quat::IDENTITY,
            &[boite(1.0)],
        )
        .expect("un autre corps");
    let _ = autre;
    for _ in 0..30 {
        jumelle.advance(TICK);
        source.advance(TICK);
    }
    let migrees = source
        .transfer_assemblies(&mut arrivee, &[A])
        .expect("migration");
    assert_eq!(migrees.len(), 1);
    assert_eq!(migrees[0].0, A);
    let corps: Vec<BodyId> = migrees[0].1.clone();
    assert_eq!(corps.len(), 2);
    assert_eq!(source.assembly_body_count(), 1, "le cube reste");
    for _ in 0..100 {
        jumelle.advance(TICK);
        arrivee.advance(TICK);
    }
    for (vu, attendu) in corps.iter().zip(&corps_jumelle[..2]) {
        let vu = arrivee.live_body(*vu).expect("corps migré");
        let attendu = jumelle.live_body(*attendu).expect("corps jumeau");
        assert_eq!(
            format!("{:?}", vu),
            format!("{:?}", attendu),
            "le corps migré suit sa jumelle au bit près"
        );
        let bit = |v: (Vec3, Quat, Vec3, Vec3)| {
            [v.0.to_array(), v.2.to_array(), v.3.to_array()]
                .concat()
                .into_iter()
                .chain(v.1.to_array())
                .map(f32::to_bits)
                .collect::<Vec<_>>()
        };
        assert_eq!(bit(vu), bit(attendu));
    }
}

/// Un identifiant d'attache ne nomme qu'une attache, d'une grappe à l'autre : c'est par lui qu'on la défait.
#[test]
fn un_identifiant_d_attache_ne_sert_qu_une_fois_d_une_grappe_a_l_autre() {
    let mut driver = pilote_sans_gravite(SimSettings::default());
    creer(
        &mut driver,
        A,
        DVec3::new(0.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(100_000.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    assert_ne!(driver.assembly_cluster(A), driver.assembly_cluster(B));
    let corde = |de: Handle, x: f64| Attach {
        a: de,
        b: Handle::ABSENT,
        kind: attachment_kind::ROPE,
        a_frame: [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0],
        world: [x, 68.0, 0.5],
        length: 4.0,
        min_length: 4.0,
        max_length: 4.0,
        ..attache_rigide(0.0)
    };
    assert!(driver.apply_attach(&corde(A, 0.5)));
    assert!(
        !driver.apply_attach(&corde(B, 100_000.5)),
        "identifiant déjà pris"
    );
    assert!(driver.apply_detach(7));
    assert!(!driver.apply_detach(7), "il n'y en avait qu'une");
}

fn corps(node: u32, translation: Vec3) -> AssemblyBody {
    AssemblyBody {
        node,
        translation,
        rotation: Quat::IDENTITY,
        kind: BodyKind::Dynamic,
        colliders: vec![boite(1.0)],
        desc: BodyDesc::undeclared(2),
    }
}

#[test]
fn t1714_une_piece_qui_tombe_dans_le_vide_n_emporte_pas_l_origine() {
    // Un capot arraché tombe sans fin : il est encore de son assembly. L'origine reste près de ce qui se joue, dont la
    // précision du `f32` ne se dégrade pas (4 km de chute : un quart de millimètre par pas).
    let mut driver = pilote_sans_gravite(SimSettings::default());
    let ici = DVec3::new(8.0, 64.0, 8.0);
    driver
        .create_assembly_bodies(
            0,
            Handle::new(1, 1),
            WorldTransform {
                position: ici.to_array(),
                rotation: Quat::IDENTITY.to_array(),
            },
            &[corps(0, Vec3::ZERO), corps(1, Vec3::new(3.0, 0.0, 0.0))],
            &[],
            CollisionGroups::ALL,
            1000.0,
            false,
        )
        .expect("deux corps sans joint");
    let origine = driver.origin(0).expect("grappe");
    let world = driver.world_mut(0).expect("grappe");
    let piece = world
        .assembly_bodies(Handle::new(1, 1))
        .get(1)
        .copied()
        .expect("la pièce");
    let masse = world.body_mass(piece).expect("masse");
    world.apply_impulse(piece, Vec3::NEG_Y * 250.0 * masse, Vec3::ZERO, false);
    for _ in 0..400 {
        tick(&mut driver, &[ici]);
    }
    let world = driver.world_mut(0).expect("grappe");
    let chute = world.pose(piece).expect("pose").translation.y;
    assert!(chute < -4000.0, "elle tombe : {chute}");
    assert_eq!(driver.origin(0), Some(origine), "l'origine n'a pas suivi");
}

#[test]
fn le_sol_deja_charge_rejoint_une_grappe_des_sa_naissance() {
    for nombre in [1usize, 2] {
        let mut driver = SimDriver::new();
        creer(
            &mut driver,
            A,
            DVec3::new(8.0, 66.0, 8.0),
            BodyKind::Dynamic,
        );
        let loin = [6_250, 4, 0];
        let sous_le_sol = [6_250, 3, 0];
        assert!(driver.set_world_tile(
            0,
            loin,
            &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
            ContactMaterial::default()
        ));
        assert!(driver.set_world_fluid_tile(
            0,
            sous_le_sol,
            &dense(&[[0.0, 0.0, 0.0, 16.0, 16.0, 16.0]], 1000.0)
        ));
        let position = DVec3::new(100_008.0, 66.0, 8.0);
        if nombre == 1 {
            creer(&mut driver, B, position, BodyKind::Dynamic);
        } else {
            driver
                .create_assembly_bodies(
                    0,
                    B,
                    WorldTransform {
                        position: position.to_array(),
                        rotation: Quat::IDENTITY.to_array(),
                    },
                    &[corps(0, Vec3::ZERO), corps(1, Vec3::new(3.0, 0.0, 0.0))],
                    &[],
                    CollisionGroups::ALL,
                    1000.0,
                    false,
                )
                .expect("deux corps");
        }
        let grappe_b = driver.assembly_cluster(B).expect("grappe").1;
        assert_ne!(grappe_b, driver.assembly_cluster(A).expect("grappe").1);
        assert_eq!(
            driver.world_tile_posed(0, loin).map(|tuile| tuile.0),
            Some(grappe_b),
            "{nombre} corps : la tuile"
        );
        assert_eq!(
            driver.world_fluid_posed(0, sous_le_sol),
            Some(grappe_b),
            "{nombre} corps : le fluide"
        );
    }
}

/// Deux assemblies à 100 000 blocs l'une de l'autre, chacune dans sa grappe.
fn deux_grappes() -> SimDriver {
    let mut driver = pilote_sans_gravite(SimSettings::default());
    creer(
        &mut driver,
        A,
        DVec3::new(0.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(100_000.5, 64.0, 0.5),
        BodyKind::Dynamic,
    );
    assert_ne!(driver.assembly_cluster(A), driver.assembly_cluster(B));
    driver
}

#[test]
fn une_attache_entre_deux_grappes_les_reunit_avant_de_se_poser() {
    let mut driver = deux_grappes();
    assert!(driver.apply_attach(&Attach {
        kind: attachment_kind::ROPE,
        length: 200_000.0,
        ..attache_rigide(0.0)
    }));
    assert_eq!(driver.assembly_cluster(A), driver.assembly_cluster(B));
}

#[test]
fn un_proxy_d_entite_ne_va_que_dans_sa_grappe() {
    let mut driver = deux_grappes();
    // La déclaration vaut pour le tick : elle se fait après son début.
    driver.begin_tick();
    driver.set_entity_proxies(
        0,
        vec![EntityProxy {
            entity: 1,
            center: DVec3::new(2.5, 64.0, 0.5),
            half_extents: [0.3, 0.9, 0.3],
            velocity: Vec3::ZERO,
            shape: ProxyShape::Capsule,
            mass: 0.0,
        }],
    );
    driver.sync_entity_proxies();
    let comptes = [A, B].map(|handle| {
        driver
            .assembly_world_ref(handle)
            .expect("monde")
            .entity_proxy_count()
    });
    assert_eq!(comptes, [1, 0]);
}

#[test]
fn l_environnement_d_une_dimension_vaut_pour_toutes_ses_grappes() {
    let mut driver = deux_grappes();
    driver.apply_dimension_env(0, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
    let joueurs = [position(&driver, A), position(&driver, B)];
    tick(&mut driver, &joueurs);
    for handle in [A, B] {
        assert!(
            vitesse(&driver, handle).y < -0.1,
            "{handle:?} tombe : {}",
            vitesse(&driver, handle)
        );
    }
}

/// Une attache au monde tient à un point du monde, près comme loin : ce qu'on téléporte est ramené vers elle, jamais
/// elle vers lui.
#[test]
fn une_attache_au_monde_ne_suit_pas_un_ensemble_teleporte() {
    for saut in [30.0, 640.0] {
        let mut driver = pilote_sans_gravite(SimSettings::default());
        creer(
            &mut driver,
            C,
            DVec3::new(-20.5, 64.0, 0.5),
            BodyKind::Dynamic,
        );
        creer(
            &mut driver,
            A,
            DVec3::new(0.5, 64.0, 0.5),
            BodyKind::Dynamic,
        );
        assert!(driver.apply_attach(&Attach {
            b: Handle::ABSENT,
            kind: attachment_kind::ROPE,
            a_frame: [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0],
            world: [0.5, 68.0, 0.5],
            length: 4.0,
            ..attache_rigide(0.0)
        }));
        driver.move_assembly(A, DVec3::new(0.5 + saut, 64.0, 0.5), Quat::IDENTITY, true);
        for _ in 0..10 {
            let joueurs = [position(&driver, A), position(&driver, C)];
            tick(&mut driver, &joueurs);
        }
        let x = position(&driver, A).x;
        assert!(
            x < 0.5 + saut - 0.1,
            "saut de {saut} blocs : la corde ramène vers son point, x = {x}"
        );
    }
}

/// Le sol d'une section change : ce qui y dort se réveille (C-38, ADR-159 D3).
#[test]
fn un_sol_change_reveille_le_dormeur() {
    let mut driver = SimDriver::new();
    creer(
        &mut driver,
        A,
        DVec3::new(8.0, 66.0, 8.0),
        BodyKind::Dynamic,
    );
    assert!(driver.set_world_tile(
        0,
        [0, 4, 0],
        &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
        ContactMaterial::default()
    ));
    let endormi = |driver: &SimDriver| {
        let (_, corps) = driver.assembly_body(A).expect("assembly");
        driver
            .assembly_world_ref(A)
            .expect("monde")
            .is_sleeping(corps)
            .expect("corps")
    };
    for _ in 0..200 {
        let joueurs = [position(&driver, A)];
        tick(&mut driver, &joueurs);
    }
    assert!(endormi(&driver), "A dort sur son sol");
    assert!(driver.set_world_tile(
        0,
        [0, 4, 0],
        &[[0.0, 0.0, 0.0, 16.0, 0.5, 16.0]],
        ContactMaterial::default()
    ));
    let joueurs = [position(&driver, A)];
    tick(&mut driver, &joueurs);
    assert!(!endormi(&driver), "le sol a changé");
}

/// Le cas des GameTests : une grappe lointaine et ses observateurs restent dans le monde, la tuile arrive avant ce qui
/// dort dessus, puis change.
#[test]
fn un_sol_qui_change_reveille_le_dormeur_avec_une_grappe_lointaine_restee() {
    let mut driver = SimDriver::new();
    let lointain: Handle = Handle::new(4, 1);
    creer(
        &mut driver,
        lointain,
        DVec3::new(100_008.0, 66.0, 8.0),
        BodyKind::Dynamic,
    );
    let sol = [[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]];
    assert!(driver.set_world_tile(0, [0, 4, 0], &sol, ContactMaterial::default()));
    creer(
        &mut driver,
        A,
        DVec3::new(8.0, 66.0, 8.0),
        BodyKind::Dynamic,
    );
    let endormi = |driver: &SimDriver| {
        let (_, corps) = driver.assembly_body(A).expect("assembly");
        driver
            .assembly_world_ref(A)
            .expect("monde")
            .is_sleeping(corps)
            .expect("corps")
    };
    for _ in 0..200 {
        let joueurs = [position(&driver, A), position(&driver, lointain)];
        tick(&mut driver, &joueurs);
    }
    assert!(endormi(&driver), "A dort sur son sol");
    assert_ne!(
        driver.assembly_cluster(A),
        driver.assembly_cluster(lointain)
    );
    assert_eq!(
        driver.world_tile_posed(0, [0, 4, 0]).map(|tuile| tuile.0),
        driver.assembly_cluster(A).map(|(_, grappe)| grappe),
        "le sol est dans la grappe de A"
    );
    assert!(driver.set_world_tile(
        0,
        [0, 4, 0],
        &[[0.0, 0.0, 0.0, 16.0, 0.5, 16.0]],
        ContactMaterial::default()
    ));
    let joueurs = [position(&driver, A), position(&driver, lointain)];
    tick(&mut driver, &joueurs);
    assert!(!endormi(&driver), "le sol a changé");
}

/// Sans rien dessous, un dormeur qui change de grappe garde son sommeil : seul un contact refait le réveille.
#[test]
fn un_dormeur_sans_contact_garde_son_sommeil_en_migrant() {
    let mut driver = pilote_sans_gravite(SimSettings::default());
    creer(
        &mut driver,
        A,
        DVec3::new(8.0, 66.0, 8.0),
        BodyKind::Dynamic,
    );
    creer(
        &mut driver,
        B,
        DVec3::new(456.0, 66.0, 8.0),
        BodyKind::Dynamic,
    );
    let endormi = |driver: &SimDriver, handle: Handle| {
        let (_, corps) = driver.assembly_body(handle).expect("assembly");
        driver
            .assembly_world_ref(handle)
            .expect("monde")
            .is_sleeping(corps)
            .expect("corps")
    };
    for _ in 0..200 {
        let joueurs = [position(&driver, A), position(&driver, B)];
        tick(&mut driver, &joueurs);
    }
    assert!(endormi(&driver, A) && endormi(&driver, B), "A et B dorment");
    assert_ne!(driver.assembly_cluster(A), driver.assembly_cluster(B));
    let joueurs = [
        position(&driver, A),
        position(&driver, B),
        DVec3::new(232.0, 66.0, 8.0),
    ];
    tick(&mut driver, &joueurs);
    tick(&mut driver, &joueurs);
    assert_eq!(
        driver.assembly_cluster(A),
        driver.assembly_cluster(B),
        "l'un des deux a changé de grappe"
    );
    assert!(
        endormi(&driver, A) && endormi(&driver, B),
        "ils dorment encore"
    );
}
