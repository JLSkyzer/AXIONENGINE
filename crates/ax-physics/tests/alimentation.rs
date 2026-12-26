//! CAP-102, ADR-229 : une assembly attachée verse ses réserves dans celles de son porteur, à son débit ; largable, elle
//! emporte ce qui lui reste. Le partage lui-même se juge dans `ax-vehicle/src/feed.rs` ; ici, l'attache, le sommeil, la
//! rupture, le gel, la commande `SET_ATTACHMENT_FEEDS` et deux passes aux mêmes bits.

use ax_math::{Quat, Vec3};
use ax_model::dm::attachments::{attachment_kind, AttachmentFeed, SetAttachmentFeeds};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::vehicle::{
    transmission_kind, AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc,
    SteeringDesc, TransmissionDesc, VehicleDesc, MAX_STORES,
};
use ax_physics::{
    apply_command_stream, AttachEnd, AttachmentSpec, BodyCollider, BodyId, BodyKind,
    CollisionGroups, ContactMaterial, Handle, PhysicsConfig, PhysicsWorld, Shape, SimDriver,
};

const TICK: f32 = 1.0 / 60.0;
const PORTEUR: Handle = Handle {
    index: 1,
    generation: 1,
};
const RESERVOIR: Handle = Handle {
    index: 2,
    generation: 1,
};
const AUTRE: Handle = Handle {
    index: 3,
    generation: 1,
};
const SANS_LIMITE: [[f32; MAX_STORES]; 2] = [[0.0; MAX_STORES]; 2];

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    world.set_gravity(Vec3::ZERO);
    world
}

/// Un véhicule sans roue ni moteur, qui ne porte que des réserves.
fn citerne(capacites: [f32; MAX_STORES]) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc {
            capacities: capacites,
            ..EnergyDesc::NONE
        },
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        surfaces: Vec::new(),
        foils: Vec::new(),
        envelopes: Vec::new(),
        thermals: Vec::new(),
        wake: None,
        engine: EngineDesc {
            idle_rpm: 800.0,
            max_rpm: 6000.0,
            inertia: 0.3,
            braking_torque: 25.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: transmission_kind::DIRECT,
            final_drive: 1.0,
            shift_time: 0.0,
            auto_shift_up_rpm: 6000.0,
            auto_shift_down_rpm: 2000.0,
            efficiency: 1.0,
        },
        differential: DifferentialDesc {
            kind: 0,
            front_rear_split: 0.0,
            lock: 0.0,
        },
        steering: SteeringDesc {
            max_angle: 0.0,
            speed: 3.0,
            return_speed: 4.0,
            speed_sensitivity: 0.0,
            ackermann: 0.0,
        },
        brakes: BrakesDesc {
            max_torque_front: 0.0,
            max_torque_rear: 0.0,
            handbrake_torque: 0.0,
            abs_slip_threshold: 0.15,
        },
        aero: AeroDesc {
            drag_coefficient: 0.0,
            frontal_area: 1.0,
            downforce_front: 0.0,
            downforce_rear: 0.0,
        },
        assists: AssistDesc {
            traction_slip_threshold: 0.2,
            stability_yaw_tolerance: 0.15,
        },
        wheels: Vec::new(),
        torque_curve: Vec::new(),
        gears: Vec::new(),
    }
}

/// Un cube de 1 bloc à `x`, véhicule sans roue aux réserves `capacites`, qui en contient `contenu`.
fn poser(
    world: &mut PhysicsWorld,
    handle: Handle,
    x: f32,
    capacites: [f32; MAX_STORES],
    contenu: [f32; MAX_STORES],
) -> BodyId {
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(x, 0.0, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.5, 0.5],
                },
                density: 500.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("cube");
    world.set_body_identity(corps, handle, 0);
    world.attach_vehicle(
        handle,
        &[corps],
        citerne(capacites),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    assert!(world.set_vehicle_energy(handle, contenu));
    corps
}

/// Attache `reservoir` (extrémité `a`) à son porteur, à `x` de lui.
fn attacher(
    world: &mut PhysicsWorld,
    id: u32,
    reservoir: (Handle, BodyId),
    porteur: BodyId,
    x: f32,
) {
    world
        .attach(
            id,
            reservoir.0,
            reservoir.1,
            AttachEnd::Body {
                assembly: PORTEUR,
                body: porteur,
                frame: (Vec3::new(x, 0.0, 0.0), Quat::IDENTITY),
            },
            &AttachmentSpec {
                kind: attachment_kind::RIGID,
                frame_a: (Vec3::ZERO, Quat::IDENTITY),
                max_force: f32::INFINITY,
                max_torque: f32::INFINITY,
                cone: 0.0,
                length: 0.0,
                min_length: 0.0,
                max_length: 0.0,
                speed: 0.0,
            },
        )
        .expect("attache");
}

/// La réserve 0 de `a` se vide dans la réserve 0 de `b`.
fn verse(rate: f32) -> AttachmentFeed {
    AttachmentFeed {
        from: 0,
        store: 0,
        targets: 1,
        _pad: 0,
        rate,
    }
}

fn avancer(world: &mut PhysicsWorld, ticks: u32) {
    for _ in 0..ticks {
        world.advance(TICK);
    }
}

fn contenu(world: &PhysicsWorld, handle: Handle) -> f64 {
    world
        .vehicle_snapshot(handle)
        .expect("véhicule")
        .energy
        .stores[0]
}

/// Un porteur de 100 qui contient 10, un réservoir de 80 plein, attachés, qui verse 6 par seconde.
fn attelage() -> (PhysicsWorld, BodyId, BodyId) {
    let mut world = monde();
    let porteur = poser(
        &mut world,
        PORTEUR,
        0.0,
        [100.0, 0.0, 0.0, 0.0],
        [10.0, 0.0, 0.0, 0.0],
    );
    let reservoir = poser(
        &mut world,
        RESERVOIR,
        3.0,
        [80.0, 0.0, 0.0, 0.0],
        [80.0, 0.0, 0.0, 0.0],
    );
    attacher(&mut world, 1, (RESERVOIR, reservoir), porteur, 3.0);
    assert_eq!(
        world.set_attachment_feeds(1, SANS_LIMITE, &[verse(6.0)]),
        Some(0)
    );
    (world, porteur, reservoir)
}

#[test]
fn cap102_le_reservoir_attache_verse_puis_largue_emporte_le_reste() {
    let (mut world, _, _) = attelage();
    avancer(&mut world, 60);
    let (p, r) = (contenu(&world, PORTEUR), contenu(&world, RESERVOIR));
    assert!((p - 16.0).abs() < 1.0e-3, "6 en une seconde : {p}");
    assert!((p + r - 90.0).abs() < 1.0e-9, "rien ne se perd : {p} + {r}");
    // Largué, il garde ce qui lui reste et le porteur ne reçoit plus rien.
    assert!(world.detach(1));
    avancer(&mut world, 60);
    assert_eq!(contenu(&world, PORTEUR), p);
    assert_eq!(contenu(&world, RESERVOIR), r);
}

#[test]
fn cap102_ca_coule_a_l_arret_et_ca_s_endort_quand_c_est_fini() {
    let (mut world, porteur, reservoir) = attelage();
    // 80 à verser à 6 par seconde : 13,4 s, très au-delà du délai d'endormissement.
    avancer(&mut world, 60 * 12);
    assert_eq!(world.is_sleeping(porteur), Some(false), "ça coule encore");
    avancer(&mut world, 60 * 12);
    assert_eq!(contenu(&world, RESERVOIR), 0.0, "vidé, exactement");
    assert!((contenu(&world, PORTEUR) - 90.0).abs() < 1.0e-9);
    assert_eq!(world.is_sleeping(porteur), Some(true));
    assert_eq!(world.is_sleeping(reservoir), Some(true));
}

#[test]
fn cap102_l_extremite_b_donne_aussi_et_la_limite_de_celle_qui_recoit_vaut() {
    let (mut world, _, _) = attelage();
    // Le porteur (b) verse vers le réservoir (a), qui est vide et n'accepte que 2 par seconde.
    assert!(world.set_vehicle_energy(RESERVOIR, [0.0, f32::NAN, f32::NAN, f32::NAN]));
    let mut limites = SANS_LIMITE;
    limites[0][0] = 2.0;
    let retour = AttachmentFeed {
        from: 1,
        ..verse(6.0)
    };
    assert_eq!(world.set_attachment_feeds(1, limites, &[retour]), Some(0));
    avancer(&mut world, 60);
    let r = contenu(&world, RESERVOIR);
    assert!((r - 2.0).abs() < 1.0e-3, "{r}");
}

#[test]
fn cap102_une_liste_vide_coupe_tout_et_une_attache_rompue_aussi() {
    let (mut world, _, _) = attelage();
    assert_eq!(world.set_attachment_feeds(1, SANS_LIMITE, &[]), Some(0));
    avancer(&mut world, 30);
    assert_eq!(contenu(&world, PORTEUR), 10.0, "robinet fermé");

    let mut fragile = monde();
    let porteur = poser(
        &mut fragile,
        PORTEUR,
        0.0,
        [100.0, 0.0, 0.0, 0.0],
        [10.0, 0.0, 0.0, 0.0],
    );
    let cuve = poser(
        &mut fragile,
        RESERVOIR,
        3.0,
        [80.0, 0.0, 0.0, 0.0],
        [80.0, 0.0, 0.0, 0.0],
    );
    fragile
        .attach(
            1,
            RESERVOIR,
            cuve,
            AttachEnd::Body {
                assembly: PORTEUR,
                body: porteur,
                frame: (Vec3::new(3.0, 0.0, 0.0), Quat::IDENTITY),
            },
            &AttachmentSpec {
                kind: attachment_kind::RIGID,
                frame_a: (Vec3::ZERO, Quat::IDENTITY),
                max_force: 10.0,
                max_torque: f32::INFINITY,
                cone: 0.0,
                length: 0.0,
                min_length: 0.0,
                max_length: 0.0,
                speed: 0.0,
            },
        )
        .expect("attache");
    fragile.set_attachment_feeds(1, SANS_LIMITE, &[verse(6.0)]);
    avancer(&mut fragile, 10);
    assert!(
        contenu(&fragile, PORTEUR) > 10.5,
        "elle verse tant qu'elle tient"
    );
    let masse = fragile.body_mass(cuve).expect("corps");
    fragile.apply_impulse(cuve, Vec3::new(50.0 * masse, 0.0, 0.0), Vec3::ZERO, false);
    // Quatre sous-pas d'un coup : elle rompt au premier, et rien ne coule aux trois suivants, avant même que le monde ne
    // retire l'attache. Un sous-pas en verse un dixième.
    let avant = contenu(&fragile, PORTEUR);
    fragile.advance(4.0 * TICK);
    let apres = contenu(&fragile, PORTEUR);
    assert!(
        apres - avant < 0.15,
        "elle a versé rompue : {avant} puis {apres}"
    );
    avancer(&mut fragile, 1);
    assert!(fragile.attachment_ids().is_empty(), "rompue");
    avancer(&mut fragile, 30);
    assert_eq!(contenu(&fragile, PORTEUR), apres);
}

#[test]
fn cap102_rien_ne_coule_d_un_vehicule_fige_ni_vers_lui() {
    for fige in [PORTEUR, RESERVOIR] {
        let (mut world, _, _) = attelage();
        assert!(world.set_frozen(fige, true));
        avancer(&mut world, 30);
        assert_eq!(contenu(&world, PORTEUR), 10.0, "{fige:?} figé");
        assert!(world.set_frozen(fige, false));
        avancer(&mut world, 30);
        assert!(
            contenu(&world, PORTEUR) > 12.9,
            "rendu au moteur, ça reprend"
        );
    }
}

#[test]
fn cap102_un_ancrage_au_monde_ne_verse_rien() {
    let mut world = monde();
    let cuve = poser(
        &mut world,
        RESERVOIR,
        0.0,
        [80.0, 0.0, 0.0, 0.0],
        [80.0, 0.0, 0.0, 0.0],
    );
    world
        .attach(
            1,
            RESERVOIR,
            cuve,
            AttachEnd::World(Vec3::ZERO),
            &AttachmentSpec {
                kind: attachment_kind::RIGID,
                frame_a: (Vec3::ZERO, Quat::IDENTITY),
                max_force: f32::INFINITY,
                max_torque: f32::INFINITY,
                cone: 0.0,
                length: 0.0,
                min_length: 0.0,
                max_length: 0.0,
                speed: 0.0,
            },
        )
        .expect("ancrage");
    assert_eq!(
        world.set_attachment_feeds(1, SANS_LIMITE, &[verse(6.0)]),
        None
    );
    avancer(&mut world, 30);
    assert_eq!(contenu(&world, RESERVOIR), 80.0);
}

#[test]
fn cap102_un_versement_mal_forme_est_refuse_et_compte() {
    let (mut world, _, _) = attelage();
    let faux = [
        AttachmentFeed {
            from: 2,
            ..verse(6.0)
        },
        AttachmentFeed {
            store: 4,
            ..verse(6.0)
        },
        AttachmentFeed {
            targets: 0,
            ..verse(6.0)
        },
        AttachmentFeed {
            targets: 0x10,
            ..verse(6.0)
        },
        verse(0.0),
        verse(-1.0),
        verse(f32::NAN),
        verse(f32::INFINITY),
    ];
    assert_eq!(world.set_attachment_feeds(1, SANS_LIMITE, &faux), Some(8));
    let mut limites = SANS_LIMITE;
    limites[0][1] = f32::NAN;
    limites[1][0] = -1.0;
    assert_eq!(world.set_attachment_feeds(1, limites, &[]), Some(2));
    assert_eq!(
        world.set_attachment_feeds(9, SANS_LIMITE, &[verse(1.0)]),
        None,
        "attache inconnue"
    );
    avancer(&mut world, 30);
    assert_eq!(contenu(&world, PORTEUR), 10.0);
}

#[test]
fn cap102_deux_reservoirs_deux_ordres_les_memes_bits() {
    let jouer = |ids: [u32; 2]| {
        let mut world = monde();
        let porteur = poser(
            &mut world,
            PORTEUR,
            0.0,
            [30.0, 0.0, 0.0, 0.0],
            [10.0, 0.0, 0.0, 0.0],
        );
        for (rang, handle) in [RESERVOIR, AUTRE].into_iter().enumerate() {
            let x = [3.0, -3.0][rang];
            let cuve = poser(
                &mut world,
                handle,
                x,
                [80.0, 0.0, 0.0, 0.0],
                [80.0, 0.0, 0.0, 0.0],
            );
            attacher(&mut world, ids[rang], (handle, cuve), porteur, x);
            world.set_attachment_feeds(ids[rang], SANS_LIMITE, &[verse(0.7)]);
        }
        avancer(&mut world, 60 * 20);
        [PORTEUR, RESERVOIR, AUTRE].map(|handle| contenu(&world, handle))
    };
    let premier = jouer([1, 2]);
    assert_eq!(
        premier.map(f64::to_bits),
        jouer([1, 2]).map(f64::to_bits),
        "deux passes"
    );
    assert_eq!(premier[0], 30.0, "le porteur est plein");
    assert_eq!(
        premier[1].to_bits(),
        premier[2].to_bits(),
        "les deux réservoirs se vident ensemble"
    );
    assert_eq!(
        premier.map(f64::to_bits),
        jouer([2, 1]).map(f64::to_bits),
        "quel que soit l'ordre des attaches"
    );
}

fn flux(id: u32, limites: [[f32; MAX_STORES]; 2], feeds: &[AttachmentFeed]) -> Vec<u8> {
    let mut charge = Vec::new();
    charge.extend_from_slice(&id.to_le_bytes());
    charge.extend_from_slice(&u32::try_from(feeds.len()).expect("peu").to_le_bytes());
    for limite in limites.into_iter().flatten() {
        charge.extend_from_slice(&limite.to_le_bytes());
    }
    for feed in feeds {
        charge.extend_from_slice(&[feed.from, feed.store, feed.targets, 0]);
        charge.extend_from_slice(&feed.rate.to_le_bytes());
    }
    assert_eq!(
        charge.len(),
        SetAttachmentFeeds::BYTES + feeds.len() * AttachmentFeed::BYTES
    );
    let mut flux = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    flux.extend_from_slice(&0u32.to_le_bytes());
    flux.extend_from_slice(&opcode::SET_ATTACHMENT_FEEDS.to_le_bytes());
    flux.extend_from_slice(&u32::try_from(charge.len()).expect("court").to_le_bytes());
    flux.extend_from_slice(&charge);
    while !flux.len().is_multiple_of(8) {
        flux.push(0);
    }
    flux
}

#[test]
fn cap102_set_attachment_feeds_se_lit_se_borne_et_ne_fait_rien_sur_une_attache_inconnue() {
    assert_eq!(opcode::SET_ATTACHMENT_FEEDS, 136);
    let mut driver = SimDriver::new();
    // Une attache inconnue : elle vient de rompre, le flux n'est pas fautif, la commande est comptée.
    let effet =
        apply_command_stream(&mut driver, &flux(7, SANS_LIMITE, &[verse(6.0)]), 1).expect("lu");
    assert_eq!((effet.applied, effet.sanitized), (1, 1));
    // Plus de versements que de réserves : le flux est refusé.
    let trop = vec![verse(6.0); SetAttachmentFeeds::MAX_FEEDS + 1];
    assert!(apply_command_stream(&mut driver, &flux(7, SANS_LIMITE, &trop), 1).is_err());
}
