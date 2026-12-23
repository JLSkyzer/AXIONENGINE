//! Mesure du pas de simulation sous la charge des surfaces à incidence et des sillages (ADR-214 D4, D8, tranche 9).
//!
//! La scène : un convoi de véhicules sans roue ni moteur, de la même cellule (un cube de 2 m), qui vont à 30 m/s vers −Z,
//! chacun à 10 blocs du précédent ; sans gravité. Le chronomètre entoure `PhysicsWorld::advance`, le pas d'un tick de 1/60 s.
//! Quatre variantes, rejouées pour 1, 10, 50 et 100 véhicules :
//!
//! 1. sans surface ni sillage (la base) ;
//! 2. six surfaces à incidence par véhicule (deux ailes, deux plans de profondeur, deux dérives), gouvernes braquées ;
//! 3. un sillage par véhicule : chacun suit un émetteur dans son cylindre, et le plafond de D8 garde les plus proches ;
//! 4. les deux ensemble.
//!
//! ```bash
//! cargo run --release -p ax-physics --example charge_air
//! ```

use std::time::Instant;

use ax_math::{Quat, Vec3};
use ax_model::dm::vehicle::{
    foil_control, transmission_kind, AeroDesc, AeroSurfaceDesc, AssistDesc, BrakesDesc,
    DifferentialDesc, EnergyDesc, EngineDesc, FoilDesc, SteeringDesc, TransmissionDesc,
    VehicleDesc, VehicleInput, WakeDesc,
};
use ax_physics::{
    BodyCollider, BodyKind, CollisionGroups, ContactMaterial, Handle, PhysicsConfig, PhysicsWorld,
    Shape, SurfaceMount,
};

const TICK: f32 = 1.0 / 60.0;
const WARMUP: usize = 30;
const TICKS: usize = 300;
const SPEED: f32 = 30.0;
const SPACING: f32 = 10.0;

fn profile(control: u8, gain: f32) -> FoilDesc {
    let pi = std::f32::consts::PI;
    let stall = 15.0_f32.to_radians();
    FoilDesc {
        control,
        gain,
        rate: 1.0,
        max_deflection: 0.4,
        effectiveness: 0.5,
        stall_low: -stall,
        stall_high: stall,
        table: vec![
            [-pi, 0.0, 1.2],
            [-stall - 0.1, -0.7, 0.4],
            [-stall, -stall * std::f32::consts::TAU, 0.05],
            [0.0, 0.0, 0.02],
            [stall, stall * std::f32::consts::TAU, 0.05],
            [stall + 0.1, 0.7, 0.4],
            [pi, 0.0, 1.2],
        ],
    }
}

fn vehicle(surfaces: bool, wake: bool) -> VehicleDesc {
    let foils = if surfaces {
        vec![
            profile(foil_control::ROLL, 1.0),
            profile(foil_control::ROLL, -1.0),
            profile(foil_control::PITCH, -1.0),
            profile(foil_control::PITCH, -1.0),
            profile(foil_control::YAW, -1.0),
            profile(foil_control::YAW, -1.0),
        ]
    } else {
        Vec::new()
    };
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        surfaces: foils
            .iter()
            .map(|_| AeroSurfaceDesc {
                node: 0,
                area: 4.0,
                cl: 0.0,
                cd: 0.0,
            })
            .collect(),
        foils,
        envelopes: Vec::new(),
        thermals: Vec::new(),
        wake: wake.then_some(WakeDesc {
            length: 20.0,
            radius: 3.0,
            reduction: 0.3,
            downforce: 0.0,
        }),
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
            drag_coefficient: 1.0,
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

fn scene(count: u32, surfaces: bool, wake: bool) -> Vec<f64> {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    world.set_gravity(Vec3::ZERO);
    let points = [
        Vec3::new(-2.0, 0.0, 0.0),
        Vec3::new(2.0, 0.0, 0.0),
        Vec3::new(-1.0, 0.0, 3.0),
        Vec3::new(1.0, 0.0, 3.0),
        Vec3::new(0.0, 1.0, 3.0),
        Vec3::new(0.0, 1.0, 3.5),
    ];
    for rank in 0..count {
        let body = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, 80.0, rank as f32 * SPACING),
                Quat::IDENTITY,
                &[BodyCollider {
                    shape: Shape::Cuboid {
                        half_extents: [1.0, 1.0, 1.0],
                    },
                    density: 12.5,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("cube");
        let mounts: Vec<SurfaceMount> = if surfaces {
            points
                .iter()
                .map(|&point| SurfaceMount {
                    body: 0,
                    point,
                    normal: Vec3::Y,
                    chord: Vec3::NEG_Z,
                })
                .collect()
        } else {
            Vec::new()
        };
        let handle = Handle {
            index: rank + 1,
            generation: 1,
        };
        world.attach_vehicle(
            handle,
            &[body],
            vehicle(surfaces, wake),
            &[],
            &mounts,
            &[],
            CollisionGroups::ALL,
        );
        let mass = world.body_mass(body).expect("corps");
        world.apply_impulse(body, Vec3::new(0.0, 0.0, -SPEED) * mass, Vec3::ZERO, false);
        if surfaces {
            let input = VehicleInput {
                pitch: 0.3,
                roll: 0.2,
                ..VehicleInput::NONE
            };
            let _ = world.set_vehicle_input(handle, &input, true);
        }
    }
    let mut durations = Vec::with_capacity(TICKS);
    for tick in 0..WARMUP + TICKS {
        let started = Instant::now();
        world.advance(TICK);
        let elapsed = started.elapsed().as_secs_f64() * 1000.0;
        if tick >= WARMUP {
            durations.push(elapsed);
        }
    }
    durations
}

fn report(label: &str, count: u32, mut durations: Vec<f64>) {
    durations.sort_by(f64::total_cmp);
    let n = durations.len();
    let mean = durations.iter().sum::<f64>() / n as f64;
    let rank = (n * 95).div_ceil(100).max(1) - 1;
    println!(
        "{label:<40} {count:>4} véhicules  moyenne {mean:>8.3} ms  médiane {:>8.3} ms  p95 {:>8.3} ms  max {:>8.3} ms",
        durations[n / 2],
        durations[rank],
        durations[n - 1]
    );
}

fn main() {
    for count in [1, 10, 50, 100] {
        report(
            "base (sans surface ni sillage)",
            count,
            scene(count, false, false),
        );
        report("six surfaces à incidence", count, scene(count, true, false));
        report("un sillage par véhicule", count, scene(count, false, true));
        report(
            "six surfaces et un sillage",
            count,
            scene(count, true, true),
        );
        println!();
    }
}
