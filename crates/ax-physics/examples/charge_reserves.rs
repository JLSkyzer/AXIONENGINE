//! Mesure de ce que coûtent les versements d'une réserve à une autre à travers une attache (CAP-102, ADR-229).
//!
//! La scène : cent porteurs et cent réservoirs, attachés deux à deux, sans pesanteur, qui dérivent à 1 m/s pour que rien ne
//! s'endorme. Le témoin n'a aucun versement ; l'autre configuration en a un par attache, assez lent pour durer toute la
//! mesure. Le chronomètre entoure `advance` ; 20 ticks de chauffe, puis 200 ticks mesurés, cinq fois, les deux
//! configurations alternées.
//!
//! ```bash
//! cargo run --release -p ax-physics --example charge_reserves
//! ```

use std::time::Instant;

use ax_math::{Quat, Vec3};
use ax_model::dm::attachments::{attachment_kind, AttachmentFeed};
use ax_model::dm::vehicle::{
    transmission_kind, AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc,
    SteeringDesc, TransmissionDesc, VehicleDesc, MAX_STORES,
};
use ax_physics::{
    AttachEnd, AttachmentSpec, BodyCollider, BodyKind, CollisionGroups, ContactMaterial, Handle,
    PhysicsConfig, PhysicsWorld, Shape,
};

const TICK_DT: f32 = 1.0 / 20.0;
const PAIRES: u16 = 100;
const CHAUFFE: usize = 20;
const MESURES: usize = 200;
const PASSES: usize = 5;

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

fn poser(
    world: &mut PhysicsWorld,
    handle: Handle,
    position: Vec3,
    contenu: f32,
) -> ax_physics::BodyId {
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            position,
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
        citerne([100.0, 0.0, 0.0, 0.0]),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    assert!(world.set_vehicle_energy(handle, [contenu, 0.0, 0.0, 0.0]));
    let masse = world.body_mass(corps).expect("masse");
    world.apply_impulse(corps, Vec3::X * masse, Vec3::ZERO, false);
    corps
}

fn scene(verse: bool) -> PhysicsWorld {
    let mut world =
        PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration valide"));
    world.set_gravity(Vec3::ZERO);
    for paire in 0..PAIRES {
        let place = Vec3::new(
            f32::from(paire % 10) * 12.0,
            0.0,
            f32::from(paire / 10) * 12.0,
        );
        let rang = u32::from(paire);
        let (porteur, reservoir) = (Handle::new(2 * rang + 1, 1), Handle::new(2 * rang + 2, 1));
        let a = poser(&mut world, reservoir, place + Vec3::X * 3.0, 90.0);
        let b = poser(&mut world, porteur, place, 10.0);
        world
            .attach(
                rang + 1,
                reservoir,
                a,
                AttachEnd::Body {
                    assembly: porteur,
                    body: b,
                    frame: (Vec3::X * 3.0, Quat::IDENTITY),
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
        if verse {
            let feed = AttachmentFeed {
                from: 0,
                store: 0,
                targets: 1,
                _pad: 0,
                rate: 1.0,
            };
            let refus = world.set_attachment_feeds(rang + 1, [[0.0; MAX_STORES]; 2], &[feed]);
            assert_eq!(refus, Some(0));
        }
    }
    world
}

fn main() {
    let mut durees = [Vec::new(), Vec::new()];
    for _ in 0..PASSES {
        for (rang, durees) in durees.iter_mut().enumerate() {
            let verse = rang == 1;
            let mut world = scene(verse);
            for tick in 0..CHAUFFE + MESURES {
                let debut = Instant::now();
                world.advance(TICK_DT);
                if tick >= CHAUFFE {
                    durees.push(debut.elapsed().as_secs_f64() * 1.0e6);
                }
            }
            let contenu = world
                .vehicle_snapshot(Handle::new(1, 1))
                .expect("véhicule")
                .energy
                .stores[0];
            // Onze secondes à 1 par seconde : la mesure a bien porté sur ce qu'elle dit.
            assert_eq!(
                contenu > 20.0,
                verse,
                "contenu du premier porteur : {contenu}"
            );
        }
    }
    for (nom, durees) in ["sans versement (témoin)", "un versement par attache"]
        .iter()
        .zip(&mut durees)
    {
        durees.sort_by(f64::total_cmp);
        let n = durees.len();
        println!(
            "{nom} : {PAIRES} attaches, tick de 50 ms — p50 {:.1} µs, p90 {:.1} µs, p99 {:.1} µs ({n} ticks)",
            durees[n / 2],
            durees[n * 9 / 10],
            durees[n * 99 / 100]
        );
    }
}
