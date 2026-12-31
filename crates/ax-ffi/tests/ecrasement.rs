//! T-1711 — l'écrasement finit où que l'engin se pose (14.14, CAP-125, CAP-126, R-1180), par la vraie frontière et sans jeu.
//!
//! T-1621 le jugeait en jeu à une seule place : vert deux fois, puis le tombereau a marqué le buggy à chaque tick sans jamais
//! s'arrêter, pour quelques centimètres d'écart. Ici, le même buggy de tôle passe sous un engin posé à vingt-quatre places, sur
//! deux patins pleins d'abord, puis sur de vraies chenilles : elles s'appuient par des rayons, un autre chemin que les contacts.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/choc.rs"]
mod choc;
mod common;

use ax_model::dm::commands::{opcode, AssemblyBodyEntry};
use ax_model::dm::definition::{reference_category, Definition, DefinitionRef};
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::joints::{joint_flags, joint_kind, JointDesc};
use ax_model::dm::physics::{BodyDesc, ColliderDesc, ColliderShape};
use ax_model::dm::scene::{name_hash, NONE_U16};
use ax_model::dm::surfaces::{MovingSurfaceDesc, MovingSurfacesDesc};
use ax_model::dm::tracks::{
    track_flags, track_steering, RoadWheelDesc, TrackDesc, TrackTire, TracksDesc,
};
use ax_model::dm::vehicle::{
    transmission_kind, vehicle_flags, wheel_flags, AeroDesc, AssistDesc, BrakesDesc,
    DifferentialDesc, EnergyDesc, EngineDesc, SteeringDesc, SuspensionDesc, TireCurve,
    TransmissionDesc, VehicleDesc, WheelDesc,
};
use axion_native::abi::{axion_deform_digest, axion_init, AXION_OK, AXION_SIDE_SERVER};
use choc::{
    defn, inscrire, joueurs, materiaux, modele, tick, ACIER, ASSET, DEFINITION, PIERRE, TOLE,
};
use common::{creation, Modele};

const PLACES: usize = 24;
/// Ce sur quoi l'engin s'appuie.
const APPUIS: [&str; 2] = ["patins", "chenilles"];
const COUPLES: usize = APPUIS.len() * PLACES;
/// Le dessus de la dalle, en mètres.
const SOL: f64 = 97.0;
/// Des ticks pour tomber, écraser et se poser.
const TICKS: usize = 700;
/// Sans une marque de plus pendant deux secondes, l'écrasement est arrêté : la règle de T-1621.
const CALME: usize = 40;

/// Une dalle de pierre d'un bloc dans la section `(x, 6, 0)`.
fn dalle(x: i32) -> (u32, Vec<u8>) {
    let mut payload = 0u64.to_le_bytes().to_vec();
    for value in [x, 6, 0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload.extend_from_slice(&1u32.to_le_bytes());
    payload.extend_from_slice(&PIERRE.to_le_bytes());
    payload.extend_from_slice(&[0u8; 6]);
    for value in [0.0f32, 0.0, 0.0, 16.0, 1.0, 16.0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    (opcode::SET_WORLD_COLLISION, payload)
}

/// L'engin : 4,2 t d'acier sur deux longs patins, à la place des chenilles.
fn engin() -> Modele {
    let patin = |x: f32| ColliderDesc {
        shape: ColliderShape::Box {
            half_extents: [0.2, 0.25, 1.4],
        },
        local: Transform {
            translation: [x, 0.25, 0.0],
            ..Transform::identity()
        },
        material: ACIER,
        _pad: 0,
        group: u32::MAX,
        mask: u32::MAX,
        flags: 0,
        density: 1000.0,
        damage_zone: NONE_U16,
        part: NONE_U16,
        region: NONE_U16,
        _pad2: 0,
        hull_points_offset: 0,
        hull_points_count: 0,
    };
    let mut body = BodyDesc::undeclared(2);
    body.mass = 4200.0;
    body.center_of_mass = [0.0, 0.5, 0.0];
    Modele::seul(vec![patin(-0.8), patin(0.8)], body)
}

const COURBE: TireCurve = TireCurve {
    peak_slip: 0.12,
    peak_value: 1.0,
    tail_slip: 0.5,
    tail_value: 0.75,
};

/// Une référence de plus au node de ce nom.
fn reference(definition: &mut Definition, name: &str) -> u32 {
    definition.refs.push(DefinitionRef {
        name_hash: name_hash(name),
        category: reference_category::NODE,
    });
    definition.refs.len() as u32 - 1
}

/// Les octets d'une definition, relus : un champ refusé se nomme ici.
fn octets(definition: &Definition) -> Vec<u8> {
    let mut bytes = Vec::new();
    definition.write_le(&mut bytes);
    if let Err(error) = Definition::read_le(&bytes) {
        panic!("DEFN refusé : {error:?}");
    }
    bytes
}

/// Un véhicule arrêté, sans conducteur : son frein de stationnement est serré.
fn vehicule(wheels: Vec<WheelDesc>) -> VehicleDesc {
    VehicleDesc {
        flags: vehicle_flags::POWERTRAIN,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        foils: Vec::new(),
        envelopes: Vec::new(),
        thermals: Vec::new(),
        wake: None,
        engine: EngineDesc {
            idle_rpm: 900.0,
            max_rpm: 2800.0,
            inertia: 1.2,
            braking_torque: 105.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: transmission_kind::DIRECT,
            final_drive: 5.5,
            shift_time: 0.0,
            auto_shift_up_rpm: 2500.0,
            auto_shift_down_rpm: 1200.0,
            efficiency: 0.85,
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
            max_torque_front: 9000.0,
            max_torque_rear: 9000.0,
            handbrake_torque: 14_000.0,
            abs_slip_threshold: 0.15,
        },
        aero: AeroDesc {
            drag_coefficient: 0.9,
            frontal_area: 3.5,
            downforce_front: 0.0,
            downforce_rear: 0.0,
        },
        assists: AssistDesc {
            traction_slip_threshold: 0.2,
            stability_yaw_tolerance: 0.15,
        },
        wheels,
        torque_curve: vec![[0.0, 560.0], [1800.0, 700.0], [2800.0, 420.0]],
        gears: Vec::new(),
        surfaces: Vec::new(),
    }
}

/// Le buggy d'exemple : 340 kg sur ses quatre roues, ses trois parts en tôle, son capot sur une charnière qui casse à 6 kN.
fn buggy() -> Vec<u8> {
    let mut body = BodyDesc::undeclared(2);
    body.mass = 340.0;
    body.center_of_mass = [0.0, 0.45, 0.0];
    body.ccd = 1;
    let parts = [
        ("chassis", TOLE, 600.0),
        ("carrosserie", TOLE, 250.0),
        ("capot", TOLE, 80.0),
    ];
    let mut definition = Definition::read_le(&defn(body, &parts)).expect("DEFN lisible");
    let wheels = [
        ("roue_avant_gauche", 0),
        ("roue_avant_droite", 0),
        ("roue_arriere_gauche", 1),
        ("roue_arriere_droite", 1),
    ]
    .map(|(name, axle)| WheelDesc {
        node: reference(&mut definition, name),
        flags: if axle == 1 {
            wheel_flags::HANDBRAKE | wheel_flags::DRIVEN
        } else {
            wheel_flags::STEERED
        },
        axle,
        radius: 0.3,
        width: 0.22,
        mass: 12.0,
        suspension: SuspensionDesc {
            rest_length: 0.25,
            max_travel: 0.18,
            stiffness: 25.0,
            damping_compression: 2.0,
            damping_rebound: 2.5,
            max_force: 20_000.0,
            anti_roll: 0.0,
        },
        mu_long: 1.0,
        mu_lat: 1.0,
        long: COURBE,
        lat: COURBE,
        wear_rate: 0.0,
        wear_grip_loss: 0.0,
        wet_grip: 1.0,
    })
    .to_vec();
    definition.vehicle = Some(vehicule(wheels));
    let chassis = reference(&mut definition, "chassis");
    definition.bodies.push(AssemblyBodyEntry {
        desc: body,
        root_node: chassis,
    });
    let capot = reference(&mut definition, "capot");
    definition.joints.push(JointDesc {
        kind: joint_kind::REVOLUTE,
        flags: joint_flags::LIMITS,
        body_a: 0,
        body_b: NONE_U16,
        axes: [0; 6],
        b_node: capot,
        anchor: [0.0; 3],
        axis: [1.0, 0.0, 0.0],
        limits: [0.0, 1.2],
        motor_speed: 0.0,
        motor_target: 0.0,
        motor_stiffness: 0.0,
        motor_damping: 0.0,
        motor_max_force: f32::INFINITY,
        friction: 0.0,
        break_force: 6000.0,
        break_torque: f32::INFINITY,
        break_energy: f32::INFINITY,
        jam_friction: 0.0,
        jam_first: 0,
        jam_count: 0,
        axis_limits: [[0.0; 2]; 6],
        max_length: 0.0,
        rest_length: 0.0,
        stiffness: 0.0,
        damping: 0.0,
    });
    octets(&definition)
}

/// Le tombereau d'exemple d'un seul corps, benne comprise : 4,2 t sur ses deux chenilles à trois galets, sans conducteur.
fn tombereau() -> Vec<u8> {
    let mut body = BodyDesc::undeclared(2);
    body.mass = 4200.0;
    let vide = Modele::seul(Vec::new(), body).defn();
    let mut definition = Definition::read_le(&vide).expect("DEFN lisible");
    let mut node = |name: String| reference(&mut definition, &name);
    let tracks = ["g", "d"]
        .map(|cote| TrackDesc {
            sprocket_node: node(format!("barbotin_{cote}")),
            sprocket_radius: 0.33,
            idler_node: node(format!("tendeur_{cote}")),
            idler_radius: 0.29,
            inertia: 18.0,
            samples_per_gap: 1,
            flags: track_flags::DRIVEN,
            tire: TrackTire {
                mu_long: 1.0,
                mu_lat: 0.6,
                long: COURBE,
                lat: COURBE,
                wet_grip: 1.0,
            },
            road_wheels: (1..=3)
                .map(|rang| RoadWheelDesc {
                    node: node(format!("galet_{cote}{rang}")),
                    radius: 0.3,
                    suspension: SuspensionDesc {
                        rest_length: 0.15,
                        max_travel: 0.15,
                        stiffness: 160.0,
                        damping_compression: 14.0,
                        damping_rebound: 16.8,
                        max_force: 70_000.0,
                        anti_roll: 0.0,
                    },
                })
                .collect(),
        })
        .to_vec();
    let surfaces = ["g", "d"]
        .map(|cote| MovingSurfaceDesc {
            node: node(format!("bande_{cote}_collider")),
            velocity: [0.0, 0.0, -40.0],
            max_angle: 0.6,
            ground_free: true,
        })
        .to_vec();
    definition.tracks = Some(TracksDesc {
        mode: track_steering::DIFFERENTIAL,
        pivot: true,
        max_torque: 16_000.0,
        pivot_speed: 1.2,
        tracks,
    });
    definition.moving_surfaces = Some(MovingSurfacesDesc { surfaces });
    definition.vehicle = Some(vehicule(Vec::new()));
    octets(&definition)
}

fn empreinte(ctx: u64, handle: Handle) -> Vec<u8> {
    let raw = u64::from(handle.index) | u64::from(handle.generation) << 32;
    let (mut out, mut length) = (vec![0u8; 4096], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code =
        unsafe { axion_deform_digest(ctx, raw, out.as_mut_ptr(), out.len(), &raw mut length) };
    assert_eq!(code, AXION_OK);
    assert!(length <= out.len());
    out.truncate(length);
    out
}

/// Sans les budgets de temps : quatre-vingt-seize engins dans un seul monde les dépassent, et ce qui attend alors le tick
/// suivant dépend de la machine. Deux passes ne se compareraient pas (R-1020).
fn sans_budget_de_temps() -> Vec<u8> {
    let entrees = [
        "budgets.sim_ns_per_tick",
        "budgets.damage_ns_per_tick",
        "budgets.deformation_ns_per_tick",
    ]
    .map(|chemin| {
        (
            ciborium::Value::Text(chemin.to_owned()),
            ciborium::Value::Integer(0.into()),
        )
    });
    let mut octets = Vec::new();
    ciborium::into_writer(&ciborium::Value::Map(entrees.to_vec()), &mut octets).expect("cbor");
    octets
}

#[test]
fn t1711_l_ecrasement_finit_ou_que_l_engin_se_pose() {
    let mut ctx = 0u64;
    let configuration = sans_budget_de_temps();
    // SAFETY: `configuration` vit le temps de l'appel, `ctx` est local.
    let code = unsafe {
        axion_init(
            configuration.as_ptr(),
            configuration.len(),
            AXION_SIDE_SERVER,
            &raw mut ctx,
        )
    };
    assert_eq!(code, AXION_OK);
    inscrire(
        ctx,
        ASSET,
        &modele("buggy", ASSET),
        &[(DEFINITION, buggy())],
    );
    assert_eq!(engin().inscrire(ctx, DEFINITION + 1), AXION_OK);
    inscrire(
        ctx,
        ASSET + 2,
        &modele("crawler_dumper", ASSET + 2),
        &[(DEFINITION + 2, tombereau())],
    );

    let en_travers = [
        0.0,
        core::f32::consts::FRAC_1_SQRT_2,
        0.0,
        core::f32::consts::FRAC_1_SQRT_2,
    ];
    let pas = |mut commands: Vec<(u32, Vec<u8>)>| {
        commands.push(joueurs(COUPLES));
        tick(ctx, &commands)
    };
    let couples: Vec<(Handle, Handle, f64)> = (0..COUPLES as u32)
        .map(|rang| {
            // De 2,3 cm en 2,3 cm : une maille du buggy est parcourue plusieurs fois, jamais au même endroit.
            let ecart = f64::from(rang % PLACES as u32) * 0.023;
            (
                Handle::new(2 * rang + 1, 1),
                Handle::new(2 * rang + 2, 1),
                ecart,
            )
        })
        .collect();
    let centre = |rang: usize| rang as f64 * 16.0 + 8.0;
    let mut commands = vec![materiaux()];
    for (rang, (dessous, _, _)) in couples.iter().enumerate() {
        commands.push(dalle(rang as i32));
        let spawn = WorldTransform {
            position: [centre(rang), SOL, 8.0],
            rotation: en_travers,
        };
        commands.push((
            opcode::CREATE_ASSEMBLY,
            creation(*dessous, 0, spawn, DEFINITION, 0, None),
        ));
    }
    pas(commands);
    for _ in 0..40 {
        pas(Vec::new());
    }
    for (rang, (dessous, _, _)) in couples.iter().enumerate() {
        assert!(
            empreinte(ctx, *dessous).is_empty(),
            "place {rang} : intact avant l'engin"
        );
    }
    pas(couples
        .iter()
        .enumerate()
        .map(|(rang, (_, dessus, ecart))| {
            let spawn = WorldTransform {
                position: [centre(rang) + ecart, SOL + 1.6, 8.0 + ecart * 0.5],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            let engin = DEFINITION + 1 + (rang / PLACES) as u64;
            (
                opcode::CREATE_ASSEMBLY,
                creation(*dessus, 0, spawn, engin, 0, None),
            )
        })
        .collect());

    let mut vues: Vec<Vec<u8>> = vec![Vec::new(); COUPLES];
    let mut marques = [0usize; COUPLES];
    let mut derniere = [0usize; COUPLES];
    let (mut tardives, mut calme) = ([0usize; COUPLES], [0usize; COUPLES]);
    for t in 0..TICKS {
        pas(Vec::new());
        for (rang, (dessous, _, _)) in couples.iter().enumerate() {
            let vue = empreinte(ctx, *dessous);
            if vue != vues[rang] {
                vues[rang] = vue;
                marques[rang] += 1;
                tardives[rang] += usize::from(t >= TICKS / 2);
                calme[rang] = calme[rang].max(t - derniere[rang]);
                derniere[rang] = t;
            }
        }
    }
    for (rang, (_, _, ecart)) in couples.iter().enumerate() {
        println!(
            "{} | écart {:5.1} cm | {:3} marques dont {:3} tardives, la dernière au tick {:3}, calme {:3}",
            APPUIS[rang / PLACES],
            ecart * 100.0,
            marques[rang],
            tardives[rang],
            derniere[rang],
            calme[rang].max(TICKS - 1 - derniere[rang])
        );
    }
    for rang in 0..COUPLES {
        assert!(marques[rang] > 0, "place {rang} : la tôle garde une marque");
        assert!(
            derniere[rang] + CALME < TICKS,
            "place {rang} : l'écrasement ne s'arrête pas, {} marques, la dernière au tick {}",
            marques[rang],
            derniere[rang]
        );
    }
}
