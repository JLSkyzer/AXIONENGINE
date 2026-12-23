//! Tests des paires d'assemblies dont la collision est écartée le temps de se dégager (ADR-214 D10, CAP-98) : la paire
//! écartée ne se touche pas, le natif la lève quand les boîtes sont dégagées ou au bout de `max_ticks`, le contact revient,
//! l'état la porte, la commande `SET_PAIR_EXCLUSION` la pose, deux passes aux mêmes bits.

use ax_math::{Quat, Vec3};
use ax_model::dm::commands::{opcode, CommandStreamHeader, SetPairExclusion};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::state::{AssemblyState, StateError};
use ax_physics::{
    apply_command_stream, BodyCollider, BodyId, BodyKind, ContactMaterial, Handle, PhysicsConfig,
    PhysicsWorld, Shape, SimDriver,
};

const TICK: f32 = 1.0 / 60.0;
const PORTEUR: Handle = Handle {
    index: 1,
    generation: 1,
};
const CHARGE: Handle = Handle {
    index: 2,
    generation: 1,
};

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    world.set_gravity(Vec3::ZERO);
    world
}

fn cube() -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [1.0, 1.0, 1.0],
        },
        density: 100.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Un cube de 2 blocs de côté, de l'assembly `handle`, en `position`, qui va à `vitesse`.
fn poser(world: &mut PhysicsWorld, handle: Handle, position: Vec3, vitesse: Vec3) -> BodyId {
    let corps = world
        .add_assembly(BodyKind::Dynamic, position, Quat::IDENTITY, &[cube()])
        .expect("cube");
    world.set_body_identity(corps, handle, 0);
    let masse = world.body_mass(corps).expect("corps");
    world.apply_impulse(corps, vitesse * masse, Vec3::ZERO, false);
    corps
}

fn avancer(world: &mut PhysicsWorld, ticks: u32) {
    for _ in 0..ticks {
        world.advance(TICK);
    }
}

/// Deux cubes qui se chevauchent à moitié : sans exclusion, le contact les repousse.
fn chevauchement(world: &mut PhysicsWorld) -> (BodyId, BodyId) {
    let porteur = poser(world, PORTEUR, Vec3::ZERO, Vec3::ZERO);
    let charge = poser(world, CHARGE, Vec3::new(1.0, 0.0, 0.0), Vec3::ZERO);
    (porteur, charge)
}

#[test]
fn adr214_d10_une_paire_ecartee_ne_se_touche_pas_et_sans_elle_le_contact_repousse() {
    let mut libre = monde();
    let (_, charge) = chevauchement(&mut libre);
    avancer(&mut libre, 10);
    assert!(
        libre.velocity(charge).expect("corps").x > 0.1,
        "sans exclusion, le chevauchement repousse la charge"
    );

    let mut ecarte = monde();
    let (porteur, charge) = chevauchement(&mut ecarte);
    assert!(ecarte.exclude_pair(PORTEUR, CHARGE, 0.0, 5, 600));
    assert!(ecarte.pair_excluded(CHARGE, PORTEUR), "dans les deux sens");
    avancer(&mut ecarte, 10);
    assert_eq!(
        ecarte.velocity(charge).expect("corps"),
        Vec3::ZERO,
        "écartée, la paire ne se touche pas"
    );
    assert_eq!(ecarte.velocity(porteur).expect("corps"), Vec3::ZERO);
}

#[test]
fn adr214_d10_le_natif_la_leve_quand_les_boites_sont_degagees_pendant_assez_de_ticks() {
    let mut world = monde();
    let (_, charge) = chevauchement(&mut world);
    // La charge s'éloigne à 6 m/s (0,1 bloc par sous-pas) : dégagée de la marge de 0,5 au bout de 0,7 s environ.
    let masse = world.body_mass(charge).expect("corps");
    world.apply_impulse(charge, Vec3::new(6.0 * masse, 0.0, 0.0), Vec3::ZERO, false);
    assert!(world.exclude_pair(PORTEUR, CHARGE, 0.5, 5, 6000));
    let mut ticks = 0;
    while world.pair_excluded(PORTEUR, CHARGE) && ticks < 600 {
        avancer(&mut world, 1);
        ticks += 1;
    }
    println!("paire levée après {ticks} ticks");
    assert!(!world.pair_excluded(PORTEUR, CHARGE), "levée");
    // Les boîtes se dégagent quand la charge est à 2 + 0,5 blocs, soit 1,5 bloc de plus : 0,25 s à 6 m/s, 15 ticks, puis 5
    // ticks consécutifs.
    assert!(
        (17..=26).contains(&ticks),
        "levée à la condition, pas avant : {ticks}"
    );
    assert!(world.pair_exclusions().is_empty());
}

#[test]
fn adr214_d10_au_plus_max_ticks_puis_le_contact_revient() {
    let mut world = monde();
    let (porteur, charge) = chevauchement(&mut world);
    assert!(world.exclude_pair(PORTEUR, CHARGE, 0.0, 5, 8));
    avancer(&mut world, 7);
    assert!(world.pair_excluded(PORTEUR, CHARGE), "pas encore : 7 ticks");
    assert_eq!(world.velocity(charge).expect("corps"), Vec3::ZERO);
    avancer(&mut world, 1);
    assert!(
        !world.pair_excluded(PORTEUR, CHARGE),
        "levée au huitième tick, boîtes encore chevauchées"
    );
    avancer(&mut world, 10);
    assert!(
        world.velocity(charge).expect("corps").x > 0.1
            && world.velocity(porteur).expect("corps").x < -0.1,
        "le contact est revenu : ils se repoussent"
    );
}

#[test]
fn adr214_d10_refuse_ce_qui_n_est_pas_une_paire_et_borne_ses_valeurs() {
    let mut world = monde();
    chevauchement(&mut world);
    assert!(
        !world.exclude_pair(PORTEUR, PORTEUR, 0.0, 1, 1),
        "une paire a deux assemblies"
    );
    assert!(
        !world.exclude_pair(
            PORTEUR,
            Handle {
                index: 9,
                generation: 1
            },
            0.0,
            1,
            1
        ),
        "assembly inconnue"
    );
    assert!(
        !world.exclude_pair(PORTEUR, CHARGE, f32::NAN, 1, 1),
        "marge non finie"
    );
    // Les bornes : marge ramenée dans [0 ; 64], comptes à 1 au moins.
    assert!(world.exclude_pair(PORTEUR, CHARGE, 1.0e6, 0, 0));
    let paire = world.pair_exclusions()[0];
    assert_eq!(paire.margin, SetPairExclusion::MAX_MARGIN);
    assert_eq!((paire.clear_ticks, paire.max_ticks), (1, 1));
    assert!(
        world.exclude_pair(CHARGE, PORTEUR, -3.0, 4, 9),
        "se remplace"
    );
    let paire = world.pair_exclusions()[0];
    assert_eq!(
        (paire.margin, paire.clear_ticks, paire.max_ticks),
        (0.0, 4, 9)
    );
    assert_eq!(world.pair_exclusions().len(), 1);
}

#[test]
fn adr214_d10_l_etat_porte_la_paire_et_la_rend_au_monde_qui_rejoue() {
    let mut serveur = monde();
    chevauchement(&mut serveur);
    assert!(serveur.exclude_pair(PORTEUR, CHARGE, 0.75, 5, 200));
    avancer(&mut serveur, 3);
    let vue = serveur.exclusion_snapshots(PORTEUR);
    assert_eq!(vue.len(), 1);
    assert_eq!(vue[0].partner, CHARGE);
    assert_eq!((vue[0].age, vue[0].margin), (3, 0.75));
    assert_eq!(serveur.exclusion_snapshots(CHARGE)[0].partner, PORTEUR);
    // Le bloc d'état : écrit, relu à l'identique ; un compte nul est refusé.
    let etat = AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: None,
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: vue.clone(),
    };
    let octets = etat.encode();
    assert_eq!(AssemblyState::decode(&octets), Ok(etat.clone()));
    let mut nul = octets.clone();
    let fin = nul.len();
    nul[fin - 12..fin - 10].copy_from_slice(&0u16.to_le_bytes());
    assert_eq!(AssemblyState::decode(&nul), Err(StateError::Mismatch));
    // Le monde du client la retrouve, compteurs compris, et lève celle que le serveur a levée.
    let mut client = monde();
    chevauchement(&mut client);
    client.restore_pair_exclusions(PORTEUR, &vue);
    assert!(client.pair_excluded(PORTEUR, CHARGE));
    assert_eq!(client.pair_exclusions(), serveur.pair_exclusions());
    client.restore_pair_exclusions(PORTEUR, &[]);
    assert!(!client.pair_excluded(PORTEUR, CHARGE), "levée côté serveur");
}

#[test]
fn adr214_d10_la_paire_part_avec_son_assembly() {
    let mut world = monde();
    chevauchement(&mut world);
    assert!(world.exclude_pair(PORTEUR, CHARGE, 0.0, 5, 200));
    world.remove_assembly_joints(CHARGE);
    assert!(!world.pair_excluded(PORTEUR, CHARGE));
}

fn flux_pose(a: Handle, b: Handle, marge: f32, degage: u16, plus: u16) -> Vec<u8> {
    let mut charge = Vec::with_capacity(SetPairExclusion::BYTES);
    for valeur in [a.index, a.generation, b.index, b.generation] {
        charge.extend_from_slice(&valeur.to_le_bytes());
    }
    charge.extend_from_slice(&marge.to_le_bytes());
    charge.extend_from_slice(&degage.to_le_bytes());
    charge.extend_from_slice(&plus.to_le_bytes());
    let mut flux = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    flux.extend_from_slice(&0u32.to_le_bytes());
    flux.extend_from_slice(&opcode::SET_PAIR_EXCLUSION.to_le_bytes());
    flux.extend_from_slice(&(charge.len() as u32).to_le_bytes());
    flux.extend_from_slice(&charge);
    while !flux.len().is_multiple_of(8) {
        flux.push(0);
    }
    flux
}

fn assembly(driver: &mut SimDriver, dimension: u64, handle: Handle, x: f64) {
    driver
        .create_assembly(
            dimension,
            handle,
            WorldTransform {
                position: [x, 100.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            BodyKind::Dynamic,
            &[cube()],
        )
        .expect("assembly");
}

#[test]
fn adr214_d10_set_pair_exclusion_pose_la_paire_et_refuse_ce_qui_ne_va_pas() {
    assert_eq!(opcode::SET_PAIR_EXCLUSION, 75);
    assert_eq!(SetPairExclusion::BYTES, 24);
    let mut driver = SimDriver::new();
    assembly(&mut driver, 0, PORTEUR, 0.0);
    assembly(&mut driver, 0, CHARGE, 1.0);
    let effet =
        apply_command_stream(&mut driver, &flux_pose(PORTEUR, CHARGE, 0.5, 4, 30), 1).expect("lu");
    assert_eq!(effet.applied, 1);
    let monde = driver.world_mut(0).expect("monde");
    assert!(monde.pair_excluded(PORTEUR, CHARGE));
    let paire = monde.pair_exclusions()[0];
    assert_eq!(
        (paire.margin, paire.clear_ticks, paire.max_ticks),
        (0.5, 4, 30)
    );
    // Un état d'assembly exporté par le pilote porte la paire.
    let octets = driver.export_assembly_state(CHARGE).expect("état");
    let etat = AssemblyState::decode(&octets).expect("relu");
    assert_eq!(etat.exclusions.len(), 1);
    assert_eq!(etat.exclusions[0].partner, PORTEUR);
    // Une marge non finie est refusée ; une assembly d'une autre dimension, sans effet.
    let mut autre = SimDriver::new();
    assembly(&mut autre, 0, PORTEUR, 0.0);
    assembly(&mut autre, 0, CHARGE, 1.0);
    let refus = apply_command_stream(&mut autre, &flux_pose(PORTEUR, CHARGE, f32::NAN, 4, 30), 1)
        .expect("lu");
    assert_eq!(
        (refus.applied, refus.sanitized),
        (0, 1),
        "une marge non finie est refusée"
    );
    assert!(autre
        .world_mut(0)
        .expect("monde")
        .pair_exclusions()
        .is_empty());
    let mut deux = SimDriver::new();
    assembly(&mut deux, 0, PORTEUR, 0.0);
    assembly(&mut deux, 1, CHARGE, 1.0);
    apply_command_stream(&mut deux, &flux_pose(PORTEUR, CHARGE, 0.5, 4, 30), 1).expect("lu");
    assert!(deux
        .world_mut(0)
        .expect("monde")
        .pair_exclusions()
        .is_empty());
    assert!(deux
        .world_mut(1)
        .expect("monde")
        .pair_exclusions()
        .is_empty());
}

#[test]
fn adr214_d10_deux_passes_aux_memes_bits() {
    let passe = || {
        let mut world = monde();
        let (_, charge) = chevauchement(&mut world);
        let masse = world.body_mass(charge).expect("corps");
        world.apply_impulse(
            charge,
            Vec3::new(2.0 * masse, 0.5 * masse, 0.0),
            Vec3::ZERO,
            false,
        );
        assert!(world.exclude_pair(CHARGE, PORTEUR, 0.25, 6, 90));
        let mut leve = None;
        for tick in 0..120 {
            avancer(&mut world, 1);
            if leve.is_none() && !world.pair_excluded(PORTEUR, CHARGE) {
                leve = Some(tick);
            }
        }
        (
            leve,
            world
                .velocity(charge)
                .expect("corps")
                .to_array()
                .map(f32::to_bits),
            world
                .pose(charge)
                .expect("pose")
                .translation
                .to_array()
                .map(f32::to_bits),
        )
    };
    let premiere = passe();
    assert!(premiere.0.is_some(), "levée");
    assert_eq!(passe(), premiere);
}
