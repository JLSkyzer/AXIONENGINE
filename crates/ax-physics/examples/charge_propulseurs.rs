//! Mesure du pas de simulation d'engins sans roue : leurs propulseurs et les forces nommées de leurs contrôleurs (C-33,
//! ADR-204 D3, D7).
//!
//! La scène : cent châssis de 160 kg qui glissent sur une dalle de glace, sans roue, leurs propulseurs à plein. Quatre
//! configurations : aucun propulseur (le témoin), un, seize (le plafond de D2), puis un propulseur et soixante-quatre
//! forces nommées par engin et par tick (le plafond de D7), posées comme `SET_BODY_FORCES` les pose. Le chronomètre
//! entoure la pose des forces et `advance_all` ; 20 ticks de chauffe, puis 200 ticks mesurés, cinq fois.
//!
//! ```bash
//! cargo run --release -p ax-physics --example charge_propulseurs
//! ```

use std::time::Instant;

use ax_math::{Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::vehicle::{
    thruster_drive, thruster_flags, transmission_kind, AeroDesc, AssistDesc, BrakesDesc,
    DifferentialDesc, EnergyDesc, EngineDesc, SteeringDesc, ThrusterDesc, TransmissionDesc,
    VehicleDesc, NO_STORE,
};
use ax_physics::{
    BodyCollider, BodyKind, BodyPush, CollisionGroups, ContactMaterial, Handle, Shape, SimDriver,
    ThrusterMount,
};

const DIM: u64 = 0;
const TICK_DT: f32 = 1.0 / 20.0;
const ENGINS: u32 = 100;
const CHAUFFE: usize = 20;
const MESURES: usize = 200;
const PASSES: usize = 5;
const DEMI: [f32; 3] = [0.5, 0.2, 1.0];
/// La masse de la luge d'exemple, en kg.
const MASSE: f32 = 160.0;

fn tuyere() -> ThrusterDesc {
    ThrusterDesc {
        node: 0,
        drive: thruster_drive::DIRECT,
        store: NO_STORE,
        flags: thruster_flags::COMMANDED,
        axis: [0.0, 0.0, -1.0],
        max_thrust: 100.0,
        reverse: 0.5,
        response: 0.4,
        max_torque: 0.0,
        shaft_rpm: 0.0,
        consumption: Vec::new(),
    }
}

fn engin(propulseurs: usize) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: vec![tuyere(); propulseurs],
        balance: None,
        rail: None,
        legs: None,
        foils: Vec::new(),
        envelopes: Vec::new(),
        thermals: Vec::new(),
        wake: None,
        engine: EngineDesc {
            idle_rpm: 800.0,
            max_rpm: 7000.0,
            inertia: 0.3,
            braking_torque: 25.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: transmission_kind::DIRECT,
            final_drive: 1.0,
            shift_time: 0.0,
            auto_shift_up_rpm: 6200.0,
            auto_shift_down_rpm: 2200.0,
            efficiency: 1.0,
        },
        differential: DifferentialDesc {
            kind: 0,
            front_rear_split: 0.0,
            lock: 0.0,
        },
        steering: SteeringDesc {
            max_angle: 0.61,
            speed: 3.0,
            return_speed: 4.0,
            speed_sensitivity: 0.6,
            ackermann: 1.0,
        },
        brakes: BrakesDesc {
            max_torque_front: 0.0,
            max_torque_rear: 0.0,
            handbrake_torque: 0.0,
            abs_slip_threshold: 0.15,
        },
        aero: AeroDesc {
            drag_coefficient: 0.8,
            frontal_area: 0.6,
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
        surfaces: Vec::new(),
    }
}

fn poignee(rang: u32) -> Handle {
    Handle::new(rang + 1, 1)
}

fn scene(propulseurs: usize) -> SimDriver {
    let mut driver = SimDriver::new();
    let glace = ContactMaterial {
        friction: 0.05,
        ..ContactMaterial::default()
    };
    // Une dalle de 640 × 640 blocs : les engins ne la quittent pas pendant les passes.
    for x in -20..20 {
        for z in -20..20 {
            driver.set_world_tile(DIM, [x, 0, z], &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]], glace);
        }
    }
    let volume = 8.0 * DEMI[0] * DEMI[1] * DEMI[2];
    for rang in 0..ENGINS {
        let chassis = driver
            .create_assembly(
                DIM,
                poignee(rang),
                WorldTransform {
                    position: [
                        (f64::from(rang % 10) - 4.5) * 12.0,
                        1.0 + f64::from(DEMI[1]),
                        (f64::from(rang / 10) - 4.5) * 12.0,
                    ],
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Cuboid { half_extents: DEMI },
                    density: MASSE / volume,
                    material: glace,
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("châssis");
        let montures: Vec<ThrusterMount> = (0..propulseurs)
            .map(|_| ThrusterMount {
                body: 0,
                point: Vec3::new(0.0, 0.0, DEMI[2]),
                axis: Vec3::new(0.0, 0.0, -1.0),
            })
            .collect();
        driver.attach_vehicle(
            DIM,
            poignee(rang),
            &[chassis],
            engin(propulseurs),
            &[],
            &[],
            &montures,
            CollisionGroups::ALL,
        );
    }
    driver
}

fn main() {
    let configurations: [(&str, usize, usize); 4] = [
        ("aucun propulseur (témoin)", 0, 0),
        ("1 propulseur", 1, 0),
        ("16 propulseurs", 16, 0),
        ("1 propulseur, 64 forces", 1, 64),
    ];
    for (nom, propulseurs, forces) in configurations {
        // Les forces se compensent deux à deux : elles coûtent leur pose sans lancer les engins hors de la dalle.
        let poussees: Vec<BodyPush> = (0..forces)
            .map(|i| BodyPush {
                body: 0,
                local: true,
                force: Vec3::new(if i % 2 == 0 { 5.0 } else { -5.0 }, 0.0, 0.0),
                point: Some(Vec3::new(0.0, 0.1, 0.0)),
                torque: Vec3::ZERO,
            })
            .collect();
        let commandes = vec![1.0f32; propulseurs];
        let mut durees = Vec::with_capacity(PASSES * MESURES);
        let mut posees = 0usize;
        for _ in 0..PASSES {
            let mut driver = scene(propulseurs);
            for tick in 0..CHAUFFE + MESURES {
                // La commande change de signe toutes les secondes : la poussée travaille sans fin, sur place.
                let sens = if (tick / 20) % 2 == 0 { 1.0 } else { -1.0 };
                let tenues: Vec<f32> = commandes.iter().map(|c| c * sens).collect();
                for rang in 0..ENGINS {
                    if propulseurs > 0 {
                        assert!(driver.apply_set_thrusters(poignee(rang), &tenues, None));
                    }
                }
                let debut = Instant::now();
                for rang in 0..ENGINS {
                    if forces > 0 {
                        posees += driver.apply_set_body_forces(poignee(rang), &poussees);
                    }
                }
                driver.advance_all(TICK_DT);
                let duree = debut.elapsed().as_secs_f64() * 1000.0;
                if tick >= CHAUFFE {
                    durees.push(duree);
                }
            }
            assert_eq!(driver.collect_states().len(), ENGINS as usize);
        }
        assert_eq!(
            posees,
            forces * ENGINS as usize * PASSES * (CHAUFFE + MESURES)
        );
        durees.sort_by(f64::total_cmp);
        let n = durees.len();
        println!(
            "{nom} : {ENGINS} engins, tick de 50 ms — p50 {:.3} ms, p90 {:.3} ms, p99 {:.3} ms ({n} ticks)",
            durees[n / 2],
            durees[n * 9 / 10],
            durees[n * 99 / 100]
        );
    }
}
