//! ADR-207, tranche 1 : le rebasage de l'origine flottante (R-462, R-610, CAP-82).
//!
//! Preuves de la tranche : (a) une scène posée à un million de blocs suit au bit près la même scène à l'origine ;
//! (b) un rebasage en plein mouvement ne déplace aucune position du monde de plus de 0,12 mm, ne change aucune vitesse,
//! ne réveille ni n'endort rien, et les requêtes le voient avant le pas suivant ; (c) chaque état local de l'inventaire
//! suit le rebasage — ici les fluides, la cible cinématique, le corps figé mené et le capteur ; la roue, l'attache au
//! monde, FM-22 et R-181 sont dans `vehicles.rs`, `attaches.rs` et `world.rs` ; (d) un contact loin de l'origine
//! rapporte son point du monde.
//!
//! Chaque tick suit l'ordre de la frontière (`axion_sim_submit` puis `axion_sim_collect`) : observateurs, proxies,
//! gestion d'activité, pas, récolte, mondes vides libérés, puis rebasage.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    event_kind, section_origin, BodyCollider, BodyId, BodyKind, BodyState, ContactMaterial,
    FluidEnvironment, FluidVolume, Handle, PhysicsConfig, PhysicsEvent, PhysicsWorld, RebaseError,
    Shape, SimDriver, SimMode,
};

/// Un million de blocs à l'est et au nord, un multiple de 16 : la scène lointaine est la scène proche translatée.
const LOIN: DVec3 = DVec3::new(1_000_000.0, 0.0, -1_000_000.0);
const CUBE: Handle = Handle::new(1, 1);
const BILLE: Handle = Handle::new(2, 1);
/// Un tick de Minecraft.
const TICK: f32 = 1.0 / 20.0;

fn cube_collider() -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.5, 0.5, 0.5],
        },
        density: 500.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

fn poser(
    driver: &mut SimDriver,
    handle: Handle,
    position: DVec3,
    rotation: Quat,
    shape: Shape,
) -> BodyId {
    driver
        .create_assembly(
            0,
            handle,
            WorldTransform {
                position: position.to_array(),
                rotation: rotation.to_array(),
            },
            BodyKind::Dynamic,
            &[BodyCollider {
                shape,
                ..cube_collider()
            }],
        )
        .expect("un corps valide")
}

/// La scène d'essai, translatée de `decalage` (multiple de 16) : un sol d'une section, un cube qui tombe en tournant
/// et une bille lancée de biais. Rend le corps du cube et celui de la bille.
fn scene(driver: &mut SimDriver, decalage: DVec3) -> (BodyId, BodyId) {
    let section = [
        (decalage.x / 16.0) as i32,
        (decalage.y / 16.0) as i32,
        (decalage.z / 16.0) as i32,
    ];
    assert!(driver.set_world_tile(
        0,
        section,
        &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
        ContactMaterial::default()
    ));
    let cube = poser(
        driver,
        CUBE,
        decalage + DVec3::new(8.3, 3.2, 7.9),
        Quat::from_euler(ax_math::EulerRot::XYZ, 0.3, 0.7, -0.2),
        cube_collider().shape,
    );
    let bille = poser(
        driver,
        BILLE,
        decalage + DVec3::new(3.1, 2.5, 4.6),
        Quat::IDENTITY,
        Shape::Ball { radius: 0.4 },
    );
    let world = driver.world_mut(0).expect("le monde de la scène");
    let masse = world.body_mass(bille).expect("masse");
    world.apply_impulse(bille, Vec3::new(2.5, 1.0, 1.75) * masse, Vec3::ZERO, false);
    (cube, bille)
}

/// Un tick, dans l'ordre de la frontière ; rend les événements récoltés.
fn tick(driver: &mut SimDriver, observateur: DVec3) -> Vec<PhysicsEvent> {
    driver.begin_tick();
    driver.set_observers(0, &[observateur]);
    driver.sync_entity_proxies();
    driver.manage_activity();
    driver.advance_all(TICK);
    let events = driver.drain_events();
    driver.release_idle_dimensions();
    driver.rebase_where_needed();
    events
}

fn etats(driver: &SimDriver) -> Vec<BodyState> {
    let mut states = driver.collect_reports().states;
    states.sort_by_key(|state| (state.handle.index, state.node));
    states
}

fn bits(values: &[f32]) -> Vec<u32> {
    values.iter().map(|value| value.to_bits()).collect()
}

/// La scène posée à `decalage` (multiple de 16) suit **au bit près** la même scène à l'origine : état, événements, points.
fn la_scene_lointaine_suit_la_scene_proche(decalage: DVec3) {
    let mut proche = SimDriver::new();
    let mut lointain = SimDriver::new();
    scene(&mut proche, DVec3::ZERO);
    scene(&mut lointain, decalage);
    assert_eq!(proche.origin(0).expect("monde").origin(), DVec3::ZERO);
    assert_eq!(
        lointain.origin(0).expect("monde").origin(),
        decalage,
        "le monde vide a pris pour origine la section de son premier contenu"
    );

    let mut contacts = 0;
    for numero in 0..200 {
        let pres = tick(&mut proche, DVec3::new(8.0, 2.0, 8.0));
        let loin = tick(&mut lointain, decalage + DVec3::new(8.0, 2.0, 8.0));
        let (a, b) = (etats(&proche), etats(&lointain));
        assert_eq!(a.len(), b.len(), "tick {numero}");
        for (a, b) in a.iter().zip(&b) {
            assert_eq!(a.handle, b.handle);
            let rapportee = [
                b.position[0] - decalage.x,
                b.position[1] - decalage.y,
                b.position[2] - decalage.z,
            ];
            assert_eq!(
                rapportee, a.position,
                "tick {numero}, {:?} : position",
                a.handle
            );
            assert_eq!(
                bits(&a.rotation),
                bits(&b.rotation),
                "tick {numero} : rotation"
            );
            assert_eq!(
                bits(&a.lin_vel),
                bits(&b.lin_vel),
                "tick {numero} : vitesse"
            );
            assert_eq!(
                bits(&a.ang_vel),
                bits(&b.ang_vel),
                "tick {numero} : vitesse angulaire"
            );
            assert_eq!(a.flags, b.flags, "tick {numero} : drapeaux");
        }
        assert_eq!(pres.len(), loin.len(), "tick {numero} : événements");
        for (a, b) in pres.iter().zip(&loin) {
            assert_eq!(a.kind, b.kind);
            let rapporte = [
                b.point[0] - decalage.x,
                b.point[1] - decalage.y,
                b.point[2] - decalage.z,
            ];
            if a.point == [0.0; 3] {
                assert_eq!(b.point, [0.0; 3], "un événement sans point n'en prend pas");
            } else {
                assert_eq!(rapporte, a.point, "tick {numero} : point du contact");
                contacts += 1;
            }
            assert_eq!(bits(&[a.impulse]), bits(&[b.impulse]));
        }
    }
    assert!(contacts > 0, "la scène a des contacts à comparer");
    assert_eq!(
        lointain.origin(0).expect("monde").origin(),
        decalage,
        "aucun rebasage de plus"
    );
}

#[test]
fn a_une_scene_a_un_million_de_blocs_suit_au_bit_pres_la_meme_scene_a_l_origine() {
    la_scene_lointaine_suit_la_scene_proche(LOIN);
}

/// Les bornes de D7 : une position jusqu'au bord du monde, 3·10⁷ blocs (29 999 984, un multiple de 16, dans les deux
/// signes). L'écart d'origine tient en `f32` exactement (30 000 000 / 16 < 2²⁴), et les positions du monde sont des `f64`.
#[test]
fn au_bord_du_monde_la_scene_suit_au_bit_pres_la_meme_scene_a_l_origine() {
    la_scene_lointaine_suit_la_scene_proche(DVec3::new(29_999_984.0, 0.0, -29_999_984.0));
}

#[test]
fn d_un_contact_loin_de_l_origine_rapporte_son_point_du_monde() {
    // ADR-207 D3 : le point d'un événement est celui du monde, en `f64`. Le sol de la scène lointaine a sa face haute
    // à y = 1 ; un `f32` du monde ne porterait les x et z de la scène qu'au 1/16 de bloc près.
    let mut driver = SimDriver::new();
    scene(&mut driver, LOIN);
    let mut points = Vec::new();
    for _ in 0..80 {
        for event in tick(&mut driver, LOIN + DVec3::new(8.0, 2.0, 8.0)) {
            // Les contacts avec le sol : la tuile n'a pas d'assembly.
            let avec_le_sol = event.assembly_a.is_absent() || event.assembly_b.is_absent();
            if event.kind == event_kind::CONTACT_START && avec_le_sol && event.point != [0.0; 3] {
                points.push(DVec3::from_array(event.point));
            }
        }
    }
    assert!(!points.is_empty(), "des contacts avec le sol");
    for point in &points {
        let local = *point - LOIN;
        assert!(
            (0.0..=16.0).contains(&local.x) && (0.0..=16.0).contains(&local.z),
            "sur la section du sol : {point}"
        );
        assert!((local.y - 1.0).abs() < 0.05, "à sa face haute : {point}");
    }
    assert!(
        points
            .iter()
            .any(|point| (point.x * 16.0).fract() != 0.0 || (point.z * 16.0).fract() != 0.0),
        "des points hors de la grille du 1/16 de bloc qu'aurait un f32 du monde : {points:?}"
    );
}

#[test]
fn b_un_rebasage_en_plein_mouvement_ne_deplace_rien_ne_reveille_rien_et_les_requetes_le_voient() {
    // Deux pilotes jumeaux ; l'un se rebase entre deux ticks, le cube endormi sur le sol, la bille en vol.
    let mut temoin = SimDriver::new();
    let mut rebase = SimDriver::new();
    let observateur = DVec3::new(8.0, 2.0, 8.0);
    for driver in [&mut temoin, &mut rebase] {
        scene(driver, DVec3::ZERO);
        for _ in 0..200 {
            tick(driver, observateur);
        }
        // La bille repart en l'air, en tournant.
        let world = driver.world_mut(0).expect("monde");
        let bille = world.assembly_bodies(BILLE)[0];
        let masse = world.body_mass(bille).expect("masse");
        world.apply_impulse(
            bille,
            Vec3::new(-1.0, 4.0, 0.5) * masse,
            Vec3::new(0.1, 0.0, 0.2),
            true,
        );
        tick(driver, observateur);
    }
    let avant = etats(&temoin);
    let cube = avant.iter().find(|s| s.handle == CUBE).expect("cube");
    assert!(
        cube.flags & ax_physics::body_state_flags::SLEEPING != 0,
        "le cube dort sur le sol"
    );
    let bille = avant.iter().find(|s| s.handle == BILLE).expect("bille");
    assert!(
        bille.flags & ax_physics::body_state_flags::SLEEPING == 0,
        "la bille vole"
    );

    // Une origine près de la scène, comme la règle la choisit : les coordonnées locales y restent petites. Une origine
    // à des centaines de blocs grossirait le pas du `f32` de chaque position, et la suite divergerait de quelques
    // millimètres par seconde (relevé le 2026-12-13 avec (512, 64, −768)) : la perte que le rebasage combat.
    let origine = DVec3::new(16.0, 0.0, -16.0);
    assert_eq!(rebase.rebase_dimension(0, origine), Ok(true));
    assert_eq!(rebase.origin(0).expect("monde").origin(), origine);

    let apres = etats(&rebase);
    for (a, b) in avant.iter().zip(&apres) {
        assert_eq!(a.handle, b.handle);
        let ecart = DVec3::from_array(a.position).distance(DVec3::from_array(b.position));
        assert!(ecart <= 1.2e-4, "{:?} déplacé de {ecart} bloc", a.handle);
        assert_eq!(bits(&a.lin_vel), bits(&b.lin_vel), "vitesse inchangée");
        assert_eq!(
            bits(&a.ang_vel),
            bits(&b.ang_vel),
            "vitesse angulaire inchangée"
        );
        assert_eq!(bits(&a.rotation), bits(&b.rotation), "rotation inchangée");
        assert_eq!(a.flags, b.flags, "sommeil inchangé");
    }
    // Une requête avant le pas suivant voit le monde rebasé : la phase large a suivi.
    let au_dessus = DVec3::from_array(cube.position) + DVec3::new(0.0, 5.0, 0.0);
    let vers_le_bas = Vec3::new(0.0, -1.0, 0.0);
    let (_, touche_temoin) = temoin
        .assembly_raycast(CUBE, au_dessus, vers_le_bas, 10.0)
        .expect("le rayon touche le cube");
    let (_, touche) = rebase
        .assembly_raycast(CUBE, au_dessus, vers_le_bas, 10.0)
        .expect("le rayon touche encore le cube, avant tout pas");
    assert!(
        touche.distance(touche_temoin) <= 1.2e-4,
        "{touche_temoin} → {touche}"
    );
    // Et par la phase large de tout le monde : le sol, sous le cube à côté.
    let sous = DVec3::new(2.0, 5.0, 12.0);
    let sol_vu = |driver: &mut SimDriver| {
        let world = driver.world_mut(0).expect("monde");
        let origine = world.origin();
        world
            .raycast(
                origine.to_local(sous),
                vers_le_bas,
                10.0,
                ax_physics::SpatialFilter::new(),
            )
            .map(|hit| origine.to_world(hit.point))
    };
    let sol_temoin = sol_vu(&mut temoin).expect("le rayon touche le sol");
    let sol = sol_vu(&mut rebase).expect("le rayon touche encore le sol, avant tout pas");
    assert!(sol.distance(sol_temoin) <= 1.2e-4, "{sol_temoin} → {sol}");

    // La suite : le cube reste endormi, aucun contact ne recommence ; en vol balistique, la bille suit sa jumelle à
    // l'arrondi près. Après ses rebonds, la comparaison n'est pas faite.
    for numero in 0..40 {
        let evenements = tick(&mut rebase, observateur);
        tick(&mut temoin, observateur);
        if numero == 4 {
            let en_vol = |driver: &SimDriver| {
                let bille = etats(driver)
                    .into_iter()
                    .find(|s| s.handle == BILLE)
                    .expect("bille");
                DVec3::from_array(bille.position)
            };
            let (a, b) = (en_vol(&temoin), en_vol(&rebase));
            assert!(a.y > 1.5, "la bille vole encore : {a}");
            assert!(
                a.distance(b) < 2.0e-4,
                "en vol, la bille suit sa jumelle : {a} → {b}"
            );
        }
        assert!(
            evenements
                .iter()
                .all(|e| !(e.kind == event_kind::CONTACT_START
                    && (e.assembly_a == CUBE || e.assembly_b == CUBE))
                    && !(e.kind == event_kind::WAKE && e.assembly_a == CUBE)),
            "tick {numero} : le cube n'a ni réveil ni contact neuf : {evenements:?}"
        );
    }
    let cube_de = |driver: &SimDriver| {
        etats(driver)
            .into_iter()
            .find(|s| s.handle == CUBE)
            .expect("cube")
    };
    let (a, b) = (cube_de(&temoin), cube_de(&rebase));
    assert!(
        b.flags & ax_physics::body_state_flags::SLEEPING != 0,
        "le cube dort toujours"
    );
    let ecart = DVec3::from_array(a.position).distance(DVec3::from_array(b.position));
    assert!(ecart <= 1.2e-4, "le cube n'a pas bougé : {ecart} bloc");
}

#[test]
fn la_zone_qui_s_eloigne_rebase_sa_dimension_au_serveur_et_au_client_predit_pas_au_client_nu() {
    for mode in [SimMode::Server, SimMode::ClientPredicted, SimMode::Client] {
        let mut driver = SimDriver::new();
        driver.set_mode(mode);
        scene(&mut driver, DVec3::ZERO);
        tick(&mut driver, DVec3::new(8.0, 2.0, 8.0));
        assert_eq!(
            driver.origin(0).expect("monde").origin(),
            DVec3::ZERO,
            "{mode:?} : zone proche"
        );

        // Le cube est mené à 5 000 blocs, le joueur avec lui ; la bille n'est plus.
        assert!(driver.apply_remove_assembly(BILLE));
        let ici = DVec3::new(5_000.3, 70.0, -40.6);
        driver.move_assembly(CUBE, ici, Quat::IDENTITY, false);
        let loin = tick(&mut driver, ici + DVec3::new(1.0, 1.0, 1.0));
        assert!(
            loin.iter().all(|e| e.kind != event_kind::RECOVERED),
            "{mode:?}"
        );
        // ADR-207 D2 : au serveur, la téléportation lointaine emmène le cube dans la grappe d'arrivée ; son monde est
        // celui qu'on lit, la grappe de départ restant là jusqu'à la gestion des grappes.
        let origine = driver
            .assembly_world_ref(CUBE)
            .expect("le monde du cube")
            .origin()
            .origin();
        match mode {
            // ADR-207 D4 (tranche 3) : le monde prédit est une grappe comme une autre ; seul le client qui n'intègre
            // rien (`Client`, R-662) n'a rien à rebaser.
            SimMode::Server | SimMode::ClientPredicted => {
                assert_eq!(origine, section_origin(origine), "un multiple de 16");
                let cube = etats(&driver)
                    .into_iter()
                    .find(|s| s.handle == CUBE)
                    .expect("cube");
                let centre = DVec3::from_array(cube.position);
                assert!(
                    (centre - origine).length() < 64.0,
                    "l'origine a suivi la zone : {origine} pour un cube en {centre}"
                );
            }
            _ => assert_eq!(
                origine,
                DVec3::ZERO,
                "le client qui n'intègre rien ne se rebase pas"
            ),
        }
    }
}

#[test]
fn la_surface_du_fluide_de_dimension_reste_une_altitude_du_monde_apres_un_rebasage_vertical() {
    // ADR-207 D2 : la surface plate se compare au monde. Comparée en local, après un rebasage qui monte l'origine de
    // 64 blocs, le bloc flottant serait sous la surface de tout son volume et jaillirait.
    let flotte = |rebase: bool| -> f64 {
        let mut world =
            PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
        world.set_fluid(Some(FluidEnvironment {
            surface_y: 64.5,
            density: 1000.0,
        }));
        let bloc = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(2.0, 65.5, -3.0),
                Quat::IDENTITY,
                &[cube_collider()],
            )
            .expect("bloc");
        for pas in 0..600 {
            // En pleine chute dans l'eau : un corps endormi ne subirait plus de force, oubli ou pas.
            if rebase && pas == 20 {
                assert_eq!(world.is_sleeping(bloc), Some(false), "éveillé au rebasage");
                world.rebase(DVec3::new(0.0, 64.0, 0.0)).expect("rebasage");
            }
            world.advance(1.0 / 60.0);
        }
        world
            .origin()
            .to_world(world.pose(bloc).expect("bloc").translation)
            .y
    };
    let (temoin, rebase) = (flotte(false), flotte(true));
    // Le témoin ne finit pas toujours à l'équilibre (relevé le 2026-12-13 : 64,9 pour un équilibre vers 64,5, sans
    // rebasage) ; seule la comparaison au jumeau juge le rebasage.
    assert!(
        temoin > 63.5,
        "le bloc ne traverse pas l'eau : y = {temoin}"
    );
    assert!(
        (rebase - temoin).abs() < 1.0e-3,
        "même flottaison : {temoin} → {rebase}"
    );
}

#[test]
fn un_volume_de_fluide_localise_suit_le_rebasage() {
    // Les volumes d'eau du monde sont en local : un rebasage les translate. Oubliés, le bloc sortirait de l'eau.
    let flotte = |rebase: bool| -> f64 {
        let mut world =
            PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
        world.set_fluid_volumes(
            [0, 4, 0],
            vec![FluidVolume {
                min: Vec3::new(0.0, 60.0, 0.0),
                max: Vec3::new(16.0, 65.0, 16.0),
                density: 1000.0,
            }],
        );
        let bloc = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(8.0, 65.9, 8.0),
                Quat::IDENTITY,
                &[cube_collider()],
            )
            .expect("bloc");
        for pas in 0..600 {
            // En pleine chute dans l'eau : un corps endormi ne subirait plus de force, oubli ou pas.
            if rebase && pas == 20 {
                assert_eq!(world.is_sleeping(bloc), Some(false), "éveillé au rebasage");
                world
                    .rebase(DVec3::new(-1024.0, 48.0, 2048.0))
                    .expect("rebasage");
            }
            world.advance(1.0 / 60.0);
        }
        world
            .origin()
            .to_world(world.pose(bloc).expect("bloc").translation)
            .y
    };
    let (temoin, rebase) = (flotte(false), flotte(true));
    // Le témoin ne finit pas toujours à l'équilibre (relevé le 2026-12-13 : 66,3 au-dessus d'une eau qui s'arrête à
    // 65, sans rebasage) ; seule la comparaison au jumeau juge le rebasage.
    assert!(
        temoin > 63.5,
        "le bloc ne traverse pas l'eau : y = {temoin}"
    );
    assert!(
        (rebase - temoin).abs() < 1.0e-3,
        "même flottaison : {temoin} → {rebase}"
    );
}

#[test]
fn une_cible_cinematique_tenue_reste_au_meme_point_du_monde_apres_un_rebasage() {
    // La pose suivante d'un corps cinématique (sa cible) est en local : sans elle, il sauterait à l'ancienne
    // coordonnée locale au pas suivant.
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    let plateau = world
        .add_body(
            BodyKind::Kinematic,
            Vec3::new(1.0, 2.0, 3.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [1.0, 0.1, 1.0],
            },
        )
        .expect("plateau");
    world.set_kinematic_pose(plateau, Vec3::new(4.0, 2.5, -1.0), Quat::IDENTITY);
    world.advance(1.0 / 60.0);
    let au_monde = |world: &PhysicsWorld| {
        world
            .origin()
            .to_world(world.pose(plateau).expect("plateau").translation)
    };
    let avant = au_monde(&world);
    assert!(
        (avant - DVec3::new(4.0, 2.5, -1.0)).length() < 1.0e-5,
        "arrivé : {avant}"
    );

    world
        .rebase(DVec3::new(2048.0, -512.0, 1024.0))
        .expect("rebasage");
    for _ in 0..10 {
        world.advance(1.0 / 60.0);
    }
    let apres = au_monde(&world);
    assert!((apres - avant).length() < 1.2e-4, "{avant} → {apres}");
}

#[test]
fn un_corps_fige_mene_arrive_a_sa_cible_du_monde_quand_l_origine_se_rebase_avant_son_pas() {
    // ADR-183 D4 : la pose où mener un corps figé attend son sous-pas ; un tick sans sous-pas (pas fixe plus long que
    // le tick) la garde d'un tick à l'autre, et un rebasage peut tomber entre les deux.
    let mut driver = SimDriver::with_settings(ax_physics::SimSettings::default());
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    poser(
        &mut driver,
        CUBE,
        DVec3::new(10.0, 70.0, 10.0),
        Quat::IDENTITY,
        cube_collider().shape,
    );
    assert!(driver.set_frozen(CUBE, true));
    let cible = DVec3::new(14.25, 72.5, 9.0);
    driver.apply_set_kinematic(CUBE, 0, cible, Quat::IDENTITY);
    driver.advance_all(1.0e-3);
    assert!(
        (DVec3::from_array(etats(&driver)[0].position) - DVec3::new(10.0, 70.0, 10.0)).length()
            < 1.0e-6,
        "sans sous-pas, il attend"
    );

    assert_eq!(
        driver.rebase_dimension(0, DVec3::new(-2048.0, 0.0, 4096.0)),
        Ok(true)
    );
    driver.advance_all(TICK);
    let arrive = DVec3::from_array(etats(&driver)[0].position);
    assert!(
        (arrive - cible).length() < 1.2e-4,
        "arrivé à sa cible du monde : {arrive}"
    );
}

#[test]
fn un_capteur_ne_voit_ni_sortie_ni_entree_quand_l_origine_se_rebase() {
    // Le collider d'un capteur suit son corps dans le rebasage : la bille qui y dérive y reste, sans SENSOR_EXIT ni
    // SENSOR_ENTER nouveaux.
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    world.set_gravity(Vec3::ZERO);
    let capteur = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, 64.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [2.0, 2.0, 2.0],
            },
        )
        .expect("capteur");
    world.set_sensor(capteur, true);
    world.set_body_identity(capteur, Handle::new(9, 1), 0);
    let bille = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(-0.5, 64.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.2 },
        )
        .expect("bille");
    world.set_body_identity(bille, BILLE, 0);
    let masse = world.body_mass(bille).expect("masse");
    world.apply_impulse(bille, Vec3::new(0.02, 0.0, 0.0) * masse, Vec3::ZERO, false);
    let mut entrees = 0;
    for _ in 0..30 {
        world.advance(1.0 / 60.0);
        entrees += world
            .drain_events()
            .iter()
            .filter(|e| e.kind == event_kind::SENSOR_ENTER)
            .count();
    }
    assert_eq!(entrees, 1, "la bille est entrée dans le capteur");

    world
        .rebase(DVec3::new(1024.0, 1024.0, -1024.0))
        .expect("rebasage");
    for numero in 0..30 {
        world.advance(1.0 / 60.0);
        let evenements = world.drain_events();
        assert!(
            evenements
                .iter()
                .all(|e| e.kind != event_kind::SENSOR_EXIT && e.kind != event_kind::SENSOR_ENTER),
            "pas {numero} : {evenements:?}"
        );
    }
}

#[test]
fn un_rebasage_inexact_ou_non_fini_est_refuse_sans_rien_changer() {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
    let bloc = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(1.0, 2.0, 3.0),
            Quat::IDENTITY,
            &[cube_collider()],
        )
        .expect("bloc");
    let avant = world.pose(bloc);
    // 2³⁰ + 16 n'est pas un f32 exact : la translation arrondirait chaque position d'autant.
    assert_eq!(
        world.rebase(DVec3::new(1_073_741_840.0, 0.0, 0.0)),
        Err(RebaseError::Inexact)
    );
    assert_eq!(
        world.rebase(DVec3::new(f64::NAN, 0.0, 0.0)),
        Err(RebaseError::NotFinite)
    );
    assert_eq!(world.origin().origin(), DVec3::ZERO);
    assert_eq!(world.pose(bloc), avant);
}

#[test]
fn un_corps_en_vol_libre_rebase_suit_sa_jumelle_a_l_arrondi_pres() {
    // Sans contact, un rebasage sur la section du corps (le choix de la règle) ne change la trajectoire que de
    // l'arrondi : ses coordonnées locales restent petites. Sur une origine à 770 blocs, le même essai s'écartait de
    // 4 mm en une seconde (relevé le 2026-12-13) : l'arrondi d'un `f32` à cette distance, cumulé sur 160 sous-pas.
    let lance = |rebase: bool| -> DVec3 {
        let mut world =
            PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration"));
        let bille = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(3.0, 40.0, -2.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.4 },
            )
            .expect("bille");
        let masse = world.body_mass(bille).expect("masse");
        world.apply_impulse(
            bille,
            Vec3::new(2.0, 6.0, 1.5) * masse,
            Vec3::new(0.1, 0.0, 0.2),
            true,
        );
        for pas in 0..60 {
            if rebase && pas == 20 {
                let ici = world.pose(bille).expect("bille").translation.as_dvec3();
                world.rebase(section_origin(ici)).expect("rebasage");
                assert_ne!(world.origin().origin(), DVec3::ZERO, "l'origine a bougé");
            }
            world.advance(1.0 / 60.0);
        }
        world
            .origin()
            .to_world(world.pose(bille).expect("bille").translation)
    };
    let (a, b) = (lance(false), lance(true));
    assert!(a.distance(b) < 1.0e-4, "{a} → {b}");
}
