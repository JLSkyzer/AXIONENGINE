//! ADR-207 D5, précision du 2026-12-17 (A178) : l'échelle des distances voit **tout voisin** de la dimension, quelle que
//! soit la grappe qui le porte, et le relief des chunks chargés que nulle tuile ne pose.
//!
//! Le défaut : `s_eff` ne se jugeait que dans la grappe de l'ensemble. Une grappe réunit ce qui est à moins de
//! `2 × sim.simulation_radius + 64` blocs (320 par défaut) ; avec `near` = 2 000, deux engins à 200 blocs avaient
//! l'échelle 1, à 500 blocs chacun l'échelle entière. De même, une tuile posée dans la grappe voisine, ou un sol que la
//! portée des tuiles (`world.tile_radius`) ne pose pas, ne comptait pas.
//!
//! Chaque tick suit l'ordre de la frontière : observateurs, gestion d'activité, pas, récolte, grappes, rebasage.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyKind, ContactMaterial, DistanceScale, Handle, ScaleAxes, Shape, SimDriver,
    SimMode, TerrainColumn,
};

const TICK: f32 = 1.0 / 20.0;
const A: Handle = Handle::new(1, 1);
const B: Handle = Handle::new(2, 1);

fn balle() -> BodyCollider {
    BodyCollider {
        shape: Shape::Ball { radius: 0.5 },
        density: 500.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// L'échelle 20 sur les axes horizontaux, fondue de `near` à `far`.
fn vingt(near: f32, far: f32) -> DistanceScale {
    DistanceScale::new(20.0, ScaleAxes::Horizontal, near, far).expect("une échelle valide")
}

/// Un pilote serveur sans gravité, l'échelle posée sur la dimension 0.
fn pilote(echelle: DistanceScale, mode: SimMode) -> SimDriver {
    let mut driver = SimDriver::new();
    driver.set_mode(mode);
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    driver.set_distance_scale(0, echelle);
    driver
}

/// Une balle lancée à `vitesse`, en `position`.
fn lancer(driver: &mut SimDriver, handle: Handle, position: DVec3, vitesse: Vec3) {
    driver
        .create_assembly(
            0,
            handle,
            WorldTransform {
                position: position.to_array(),
                rotation: Quat::IDENTITY.to_array(),
            },
            BodyKind::Dynamic,
            &[balle()],
        )
        .expect("un corps valide");
    let world = driver.assembly_world_ref(handle).expect("le monde");
    let (_, corps) = driver.assembly_body(handle).expect("le corps");
    let masse = world.body_mass(corps).expect("masse");
    driver.apply_impulse(
        handle,
        ax_model::dm::commands::ROOT_BODY,
        vitesse * masse,
        Vec3::ZERO,
        false,
    );
}

/// Un tick, dans l'ordre de la frontière, un observateur (un joueur) sur chaque assembly donnée.
fn tick(driver: &mut SimDriver, assemblies: &[Handle]) {
    let observateurs: Vec<DVec3> = assemblies.iter().map(|h| etat(driver, *h).0).collect();
    driver.begin_tick();
    driver.set_observers(0, &observateurs);
    driver.sync_entity_proxies();
    let _ = driver.manage_activity();
    driver.advance_all(TICK);
    let _ = driver.collect_reports();
    let _ = driver.drain_events();
    driver.release_idle_dimensions();
    let _ = driver.manage_clusters();
    let _ = driver.rebase_where_needed();
}

/// Position du monde et échelle effective de l'assembly `handle`.
fn etat(driver: &SimDriver, handle: Handle) -> (DVec3, f32) {
    let reports = driver.collect_reports();
    let rang = reports
        .states
        .iter()
        .position(|s| s.handle == handle)
        .expect("l'assembly est au rapport");
    (
        DVec3::from_array(reports.states[rang].position),
        reports.environments[rang].distance_scale,
    )
}

/// Deux balles à `ecart` blocs l'une de l'autre en x, à 200 blocs d'altitude, qui filent en z ; chacune son joueur.
fn deux_engins(echelle: DistanceScale, ecart: f64) -> SimDriver {
    let mut driver = pilote(echelle, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 200.0, 0.5),
        Vec3::new(0.0, 0.0, 10.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(0.5 + ecart, 200.0, 0.5),
        Vec3::new(0.0, 0.0, 10.0),
    );
    for _ in 0..10 {
        tick(&mut driver, &[A, B]);
    }
    driver
}

#[test]
fn deux_engins_de_deux_grappes_a_moins_de_near_restent_a_l_echelle_1() {
    // Le cas signalé : `near` = 2 000, deux engins à 200 blocs (une grappe) puis à 500 (deux grappes).
    let echelle = vingt(2_000.0, 4_000.0);
    for ecart in [200.0, 500.0] {
        let driver = deux_engins(echelle, ecart);
        let grappes = driver.cluster_keys(0).len();
        assert_eq!(
            grappes,
            if ecart < 320.0 { 1 } else { 2 },
            "à {ecart} blocs : grappes de la dimension"
        );
        for engin in [A, B] {
            assert_eq!(
                etat(&driver, engin).1,
                1.0,
                "à {ecart} blocs ({grappes} grappe(s)), l'engin {engin:?} a un voisin à moins de near"
            );
        }
    }
}

#[test]
fn le_fondu_vaut_d_une_grappe_a_l_autre() {
    // Entre `near` et `far`, l'échelle d'un engin est celle de la distance à son voisin de l'autre grappe, comme s'il
    // était dans la sienne ; au-delà de `far`, l'échelle entière.
    let echelle = vingt(300.0, 3_000.0);
    let mut precedente = 1.0_f32;
    for ecart in [500.0, 1_000.0, 2_000.0, 2_900.0] {
        let driver = deux_engins(echelle, ecart);
        assert_eq!(driver.cluster_keys(0).len(), 2, "à {ecart} blocs");
        let attendu = echelle.effective((ecart - 1.0) as f32);
        for engin in [A, B] {
            let s = etat(&driver, engin).1;
            assert!(
                (s - attendu).abs() <= attendu * 1e-3,
                "à {ecart} blocs, l'engin {engin:?} : s_eff {s}, la bande en promet {attendu}"
            );
            assert!(s > precedente, "le fondu croît : {s} après {precedente}");
        }
        precedente = etat(&driver, A).1;
    }
    let loin = deux_engins(echelle, 5_000.0);
    for engin in [A, B] {
        assert_eq!(
            etat(&loin, engin).1,
            20.0,
            "au-delà de far, l'échelle entière"
        );
    }
}

#[test]
fn une_tuile_posee_dans_la_grappe_voisine_compte() {
    // A en x = 0, B en x = 790 : deux grappes. La tuile de la section x 400..416, plus près de B (382 blocs de son
    // centre) que de A (408), se pose dans la grappe de B ; elle est à 399,5 blocs de A, sous `near`, et B au-delà.
    let echelle = vingt(600.0, 6_000.0);
    let mut driver = pilote(echelle, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(0.5, 8.0, 8.5),
        Vec3::new(0.0, 0.0, 1.0),
    );
    lancer(
        &mut driver,
        B,
        DVec3::new(790.5, 8.0, 8.5),
        Vec3::new(0.0, 0.0, 1.0),
    );
    for _ in 0..5 {
        tick(&mut driver, &[A, B]);
    }
    assert_eq!(driver.cluster_keys(0).len(), 2, "deux grappes");
    let sans_tuile = etat(&driver, A).1;
    assert!(
        sans_tuile > 1.0,
        "B, à 789 blocs, est au-delà de near : {sans_tuile}"
    );
    assert!(driver.set_world_tile(
        0,
        [25, 0, 0],
        &[[0.0, 0.0, 0.0, 16.0, 16.0, 16.0]],
        ContactMaterial::default()
    ));
    let grappe_de_b = driver.assembly_cluster(B).expect("la grappe de B");
    assert_eq!(
        driver
            .world_tile_posed(0, [25, 0, 0])
            .map(|(grappe, _)| grappe),
        Some(grappe_de_b.1),
        "la tuile est posée dans la grappe de B"
    );
    tick(&mut driver, &[A, B]);
    assert_eq!(
        etat(&driver, A).1,
        1.0,
        "la tuile de la grappe voisine est à moins de near"
    );
}

#[test]
fn le_relief_d_un_chunk_charge_compte_sans_tuile() {
    // Un engin à 1 500 blocs d'altitude au-dessus d'un sol que nulle tuile ne pose : le relief du chunk, dont le
    // dessus est à y = 64, est à 1 435,5 blocs, sous `near`.
    let echelle = vingt(2_000.0, 4_000.0);
    let mut driver = pilote(echelle, SimMode::Server);
    lancer(
        &mut driver,
        A,
        DVec3::new(8.5, 1_500.0, 8.5),
        Vec3::new(10.0, 0.0, 0.0),
    );
    tick(&mut driver, &[A]);
    assert_eq!(etat(&driver, A).1, 20.0, "sans relief connu, rien autour");
    driver.set_terrain_columns(
        0,
        &[TerrainColumn {
            chunk_x: 0,
            chunk_z: 0,
            bottom: -64,
            top: 64,
        }],
    );
    tick(&mut driver, &[A]);
    assert_eq!(
        etat(&driver, A).1,
        1.0,
        "le sol du chunk est à moins de near"
    );
    // Un chunk loin de tout, au-delà de far : rien n'y change.
    driver.set_terrain_columns(
        0,
        &[TerrainColumn {
            chunk_x: 0,
            chunk_z: 0,
            bottom: 0,
            top: 0,
        }],
    );
    driver.set_terrain_columns(
        0,
        &[TerrainColumn {
            chunk_x: 1_000,
            chunk_z: 0,
            bottom: -64,
            top: 64,
        }],
    );
    tick(&mut driver, &[A]);
    assert_eq!(
        etat(&driver, A).1,
        20.0,
        "une colonne vidée se retire ; une autre à 16 000 blocs est au-delà de far"
    );
    // Entre near et far : le fondu, à la distance du dessus de la colonne.
    let mut bas = pilote(vingt(1_000.0, 2_000.0), SimMode::Server);
    lancer(
        &mut bas,
        A,
        DVec3::new(8.5, 1_564.0 + 0.5, 8.5),
        Vec3::new(1.0, 0.0, 0.0),
    );
    bas.set_terrain_columns(
        0,
        &[TerrainColumn {
            chunk_x: 0,
            chunk_z: 0,
            bottom: -64,
            top: 64,
        }],
    );
    tick(&mut bas, &[A]);
    let attendu = vingt(1_000.0, 2_000.0).effective(1_500.0);
    let s = etat(&bas, A).1;
    assert!(
        (s - attendu).abs() <= attendu * 1e-3,
        "à 1 500 blocs du relief : s_eff {s}, la bande en promet {attendu}"
    );
}

#[test]
fn le_monde_predit_voit_le_relief_comme_le_serveur() {
    // Le monde prédit n'a qu'une grappe ; le relief que Java lui donne (les chunks du client) se juge par le même code.
    let echelle = vingt(2_000.0, 4_000.0);
    let colonne = TerrainColumn {
        chunk_x: 0,
        chunk_z: 0,
        bottom: -64,
        top: 64,
    };
    let mut serveur = pilote(echelle, SimMode::Server);
    let mut predit = pilote(echelle, SimMode::ClientPredicted);
    for driver in [&mut serveur, &mut predit] {
        lancer(
            driver,
            A,
            DVec3::new(8.5, 1_500.0, 8.5),
            Vec3::new(10.0, 0.0, 0.0),
        );
        driver.set_terrain_columns(0, &[colonne]);
        tick(driver, &[A]);
    }
    assert_eq!(etat(&serveur, A).1, 1.0);
    assert_eq!(
        etat(&predit, A).1,
        1.0,
        "le monde prédit voit le même relief"
    );
    predit.clear_terrain_columns(0);
    tick(&mut predit, &[A]);
    assert_eq!(etat(&predit, A).1, 20.0, "le relief retiré d'un bloc");
}
