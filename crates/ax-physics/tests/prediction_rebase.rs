//! ADR-207, tranche 3 : le monde prédit d'un client se rebase comme une grappe (D4, R-462).
//!
//! Preuves au natif : (a) un monde prédit qui roule à un million de blocs suit au bit près le même monde à l'origine,
//! rebasages compris ; sans rebasage il perdrait le pas du `f32` (0,0625 bloc à un million de blocs) ; (b) un tick marqué
//! « rejeu » ne rebase jamais, le tick en direct qui suit le fait ; (c) un monde de client qui n'est pas prédit (le
//! rôle `Client`, qui n'intègre rien) ne se rebase pas.
//!
//! Chaque tick suit l'ordre de la frontière (`axion_sim_submit` puis `axion_sim_collect`) : observateurs, proxies,
//! gestion d'activité, pas, récolte, mondes vides libérés, gestion des grappes, puis rebasage.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyId, BodyKind, ContactMaterial, Handle, Shape, SimDriver, SimMode,
};

/// Un million de blocs à l'est, un multiple de 16 : la scène lointaine est la scène proche translatée.
const LOIN: DVec3 = DVec3::new(1_000_000.0, 0.0, 0.0);
const VEHICULE: Handle = Handle::new(1, 1);
/// Un tick de Minecraft.
const TICK: f32 = 1.0 / 20.0;

fn boite() -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [1.0, 0.5, 2.0],
        },
        density: 500.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Un monde prédit sans gravité : le véhicule d'essai file droit, comme conduit, à `vitesse` blocs par seconde.
fn monde_predit(mode: SimMode, decalage: DVec3, vitesse: f32) -> (SimDriver, BodyId) {
    let mut driver = SimDriver::new();
    driver.set_mode(mode);
    driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
    let corps = driver
        .create_assembly(
            0,
            VEHICULE,
            WorldTransform {
                position: (decalage + DVec3::new(0.5, 64.0, 0.5)).to_array(),
                rotation: Quat::IDENTITY.to_array(),
            },
            BodyKind::Dynamic,
            &[boite()],
        )
        .expect("un corps valide");
    let world = driver.world_mut(0).expect("le monde");
    let masse = world.body_mass(corps).expect("masse");
    world.apply_impulse(
        corps,
        Vec3::new(vitesse, 0.0, 0.0) * masse,
        Vec3::ZERO,
        false,
    );
    (driver, corps)
}

/// Un tick, dans l'ordre de la frontière ; rend le nombre de mondes rebasés. Le joueur local, observateur du tick, est
/// sur le véhicule qu'il conduit. `rejeu` marque le tick comme un pas de rejeu, comme le fait le drapeau de
/// `SET_VEHICLE_INPUT`.
fn tick(driver: &mut SimDriver, corps: BodyId, rejeu: bool) -> usize {
    let joueur = position(driver, corps);
    tick_observe(driver, joueur, rejeu)
}

/// Un tick dont l'observateur est à `joueur`.
fn tick_observe(driver: &mut SimDriver, joueur: DVec3, rejeu: bool) -> usize {
    driver.begin_tick();
    driver.set_observers(0, &[joueur]);
    if rejeu {
        driver.mark_replay();
    }
    driver.sync_entity_proxies();
    let _ = driver.manage_activity();
    driver.advance_all(TICK);
    let _ = driver.collect_reports();
    let _ = driver.drain_events();
    driver.release_idle_dimensions();
    let _ = driver.manage_clusters();
    driver.rebase_where_needed()
}

fn position(driver: &SimDriver, corps: BodyId) -> DVec3 {
    let world = driver.cluster_world((0, 0)).expect("le monde");
    world
        .origin()
        .to_world(world.pose(corps).expect("pose").translation)
}

/// Fait rouler le monde, en direct, jusqu'à ce que le corps passe le seuil de rebasage : un rebasage est dû au tick
/// suivant.
fn jusqu_au_seuil(driver: &mut SimDriver, corps: BodyId) {
    for _ in 0..800 {
        let origine = driver.origin(0).expect("origine");
        if origine.needs_rebase(origine.to_local(position(driver, corps))) {
            return;
        }
        tick(driver, corps, false);
    }
    panic!("le seuil n'a pas été franchi");
}

#[test]
fn un_monde_predit_a_un_million_de_blocs_suit_au_bit_pres_le_meme_monde_a_l_origine() {
    let (mut proche, a) = monde_predit(SimMode::ClientPredicted, DVec3::ZERO, 30.0);
    let (mut loin, b) = monde_predit(SimMode::ClientPredicted, LOIN, 30.0);
    let mut rebasages = 0;
    // 40 s à 30 m/s : 1 200 blocs, de quoi rebaser chaque monde au moins une fois.
    for pas in 0..800 {
        rebasages += tick(&mut loin, b, false);
        tick(&mut proche, a, false);
        let ecart = position(&loin, b) - LOIN;
        let attendu = position(&proche, a);
        assert_eq!(
            ecart.to_array().map(f64::to_bits),
            attendu.to_array().map(f64::to_bits),
            "au pas {pas}, le monde lointain s'écarte du monde proche"
        );
    }
    assert!(rebasages >= 1, "le monde lointain s'est rebasé");
    let origine = loin.origin(0).expect("origine");
    let local = origine.to_local(position(&loin, b));
    assert!(
        local.length() < 1_100.0,
        "le corps reste près de l'origine de son monde : {local}"
    );
}

#[test]
fn un_rejeu_ne_rebase_jamais_et_le_pas_en_direct_suivant_le_fait() {
    let (mut driver, corps) = monde_predit(SimMode::ClientPredicted, DVec3::ZERO, 30.0);
    jusqu_au_seuil(&mut driver, corps);
    let origine_avant = driver.origin(0).expect("origine").origin();
    // Un rejeu de dix pas : l'origine ne bouge pas, une fois dépassé le seuil non plus.
    for _ in 0..10 {
        assert_eq!(
            tick(&mut driver, corps, true),
            0,
            "aucun rebasage pendant un rejeu"
        );
        assert_eq!(driver.origin(0).expect("origine").origin(), origine_avant);
    }
    // Le marqueur ne dure qu'un tick : le suivant, en direct, rebase.
    assert_eq!(
        tick(&mut driver, corps, false),
        1,
        "le pas en direct rebase"
    );
    assert_ne!(driver.origin(0).expect("origine").origin(), origine_avant);
}

#[test]
fn un_monde_client_qui_n_integre_rien_ne_se_rebase_pas() {
    // Un monde prédit qui roule jusqu'au seuil : un rebasage lui est dû (le deuxième essai le montre en direct)...
    let (mut driver, corps) = monde_predit(SimMode::ClientPredicted, DVec3::ZERO, 30.0);
    jusqu_au_seuil(&mut driver, corps);
    let origine = driver.origin(0).expect("origine").origin();
    // ... mais devenu un client qui n'intègre rien, il n'a plus à le faire.
    driver.set_mode(SimMode::Client);
    for _ in 0..10 {
        assert_eq!(tick(&mut driver, corps, false), 0);
        assert_eq!(driver.origin(0).expect("origine").origin(), origine);
    }
}
