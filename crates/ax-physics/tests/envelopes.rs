//! Tests des enveloppes plus légères que l'air d'un véhicule (ADR-214 D7, CAP-63) : la poussée selon la densité de
//! l'air à l'altitude du node, le ballon à gaz qui se stabilise à l'altitude que la formule donne, la montgolfière qui
//! monte au brûleur et redescend sans lui, l'enveloppe dans un fluide, `SET_ENVELOPES`, le bloc d'état, deux vols aux
//! mêmes bits.

use ax_math::{Quat, Vec3};
use ax_model::dm::commands::{opcode, SetEnvelopes};
use ax_model::dm::vehicle::{
    envelope_kind, envelope_report_flags, transmission_kind, AeroDesc, AssistDesc, BrakesDesc,
    DifferentialDesc, EnergyDesc, EngineDesc, EnvelopeDesc, SteeringDesc, TransmissionDesc,
    VehicleDesc,
};
use ax_physics::{
    envelope_lift_at, heat_envelope, AirEnvironment, BodyCollider, BodyId, BodyKind,
    CollisionGroups, ContactMaterial, EnvelopeMount, FluidEnvironment, Handle, PhysicsConfig,
    PhysicsWorld, Shape,
};

const TICK: f32 = 1.0 / 60.0;
const BALLON: Handle = Handle {
    index: 1,
    generation: 1,
};
/// L'air des essais : la densité standard au niveau 0, une hauteur d'échelle de 50 blocs pour que l'équilibre se
/// trouve en peu de blocs, 288,15 K.
const AIR: AirEnvironment = AirEnvironment {
    density: 1.225,
    reference_y: 0.0,
    scale_height: 50.0,
    temperature: 288.15,
};

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    world.set_air(Some(AIR));
    world
}

fn gaz(volume: f32, densite: f32) -> EnvelopeDesc {
    EnvelopeDesc {
        node: 0,
        kind: envelope_kind::GAS,
        volume,
        gas_density: densite,
        heat: 0.0,
        cooling: 0.0,
        max_temperature: 0.0,
    }
}

fn air_chaud(volume: f32) -> EnvelopeDesc {
    EnvelopeDesc {
        node: 0,
        kind: envelope_kind::HOT_AIR,
        volume,
        gas_density: 0.0,
        heat: 3.0,
        cooling: 30.0,
        max_temperature: 400.0,
    }
}

/// Un véhicule sans roue ni moteur, de traînée `cd_a`, et ses enveloppes.
fn nacelle(envelopes: Vec<EnvelopeDesc>, cd_a: f32) -> VehicleDesc {
    VehicleDesc {
        flags: 0,
        energy: EnergyDesc::NONE,
        motors: Vec::new(),
        generator: None,
        thrusters: Vec::new(),
        balance: None,
        rail: None,
        legs: None,
        surfaces: Vec::new(),
        foils: Vec::new(),
        envelopes,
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
            drag_coefficient: cd_a,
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

/// Une nacelle cubique de 2 m de côté et de `masse` kg, posée à `y`, ses enveloppes au centre de masse.
fn poser(world: &mut PhysicsWorld, desc: VehicleDesc, masse: f32, y: f32) -> BodyId {
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, y, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [1.0, 1.0, 1.0],
                },
                density: masse / 8.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("nacelle");
    let montures: Vec<EnvelopeMount> = desc
        .envelopes
        .iter()
        .map(|_| EnvelopeMount {
            body: 0,
            point: Vec3::ZERO,
        })
        .collect();
    world.attach_vehicle(BALLON, &[corps], desc, &[], &[], &[], CollisionGroups::ALL);
    assert_eq!(
        world.attach_envelopes(BALLON, &[corps], &montures),
        Some(())
    );
    corps
}

fn altitude(world: &PhysicsWorld, corps: BodyId) -> f32 {
    world.pose(corps).expect("corps").translation.y
}

#[test]
fn adr214_la_loi_d_une_enveloppe() {
    let g = Vec3::new(0.0, -9.81, 0.0);
    // Un gaz porteur : (ρ_air − ρ_gaz)·V·|g|, vers le haut.
    let (force, lift) = envelope_lift_at(1.225, 288.15, Some(0.164), 0.0, 100.0, g);
    let attendu = (1.225 - 0.164) * 100.0 * 9.81;
    assert!((lift - attendu).abs() < 1.0e-2, "{lift} contre {attendu}");
    assert!((force.y - attendu).abs() < 1.0e-2 && force.x == 0.0 && force.z == 0.0);
    // Opposée à la gravité, quelle qu'elle soit.
    let (force, _) = envelope_lift_at(1.225, 288.15, Some(0.164), 0.0, 100.0, Vec3::X * 3.0);
    assert!(force.x < 0.0 && force.y == 0.0);
    // Plus dense que l'air, elle pèse.
    assert!(envelope_lift_at(1.0, 288.15, Some(2.0), 0.0, 1.0, g).1 < 0.0);
    // L'air chaud : ρ_gaz = ρ_air · T_air / T ; à la température de l'air, rien.
    assert_eq!(envelope_lift_at(1.2, 288.15, None, 288.15, 50.0, g).1, 0.0);
    let (_, chaud) = envelope_lift_at(1.2, 288.15, None, 360.0, 50.0, g);
    let attendu = 1.2 * (1.0 - 288.15 / 360.0) * 50.0 * 9.81;
    assert!((chaud - attendu).abs() < 1.0e-3, "{chaud} contre {attendu}");
    // Une température nulle ou un terme non fini ne pousse pas.
    assert_eq!(envelope_lift_at(1.2, 288.15, None, 0.0, 50.0, g).1, 0.0);
    assert_eq!(
        envelope_lift_at(f32::NAN, 288.15, Some(0.1), 0.0, 50.0, g).1,
        0.0
    );
    // La chauffe : à pleine commande, +heat·dt, moins le retour vers l'air ; bornée à la température maximale.
    let t = heat_envelope(300.0, 288.15, 1.0, 3.0, 30.0, 400.0, 0.5);
    let attendu = 301.5 + (288.15 - 301.5) * (0.5 / 30.0);
    assert!((t - attendu).abs() < 1.0e-4, "{t}");
    assert_eq!(
        heat_envelope(399.9, 288.15, 1.0, 1.0e3, 30.0, 400.0, 1.0),
        400.0
    );
    // Sans brûleur, elle revient vers l'air sans le dépasser ; un pas plus long que le refroidissement y arrive.
    let t = heat_envelope(350.0, 288.15, 0.0, 3.0, 30.0, 400.0, 1.0);
    assert!(t < 350.0 && t > 288.15);
    assert_eq!(
        heat_envelope(350.0, 288.15, 0.0, 3.0, 0.5, 400.0, 1.0),
        288.15
    );
}

/// L'altitude d'équilibre d'un ballon à gaz : `ρ(y) = ρ_gaz + m/V`, soit `y = y₀ − H·ln((ρ_gaz + m/V)/ρ₀)`.
fn equilibre(masse: f32, volume: f32, densite_gaz: f32) -> f32 {
    let rho = f64::from(densite_gaz) + f64::from(masse) / f64::from(volume);
    (f64::from(AIR.reference_y) - f64::from(AIR.scale_height) * (rho / f64::from(AIR.density)).ln())
        as f32
}

#[test]
fn adr214_un_ballon_a_gaz_se_stabilise_a_l_altitude_que_la_formule_donne() {
    let (masse, volume, densite) = (60.0, 100.0, 0.164);
    let mut world = monde();
    let corps = poser(
        &mut world,
        nacelle(vec![gaz(volume, densite)], 20.0),
        masse,
        0.0,
    );
    let masse = world.body_mass(corps).expect("corps");
    let cible = equilibre(masse, volume, densite);
    assert!(
        cible > 15.0,
        "l'équilibre est au-dessus du départ : {cible}"
    );
    // Il monte d'abord.
    for _ in 0..60 {
        world.advance(TICK);
    }
    assert!(altitude(&world, corps) > 0.5, "il monte");
    let lu = world.envelope_reports();
    assert_eq!(lu.len(), 1);
    assert_eq!(lu[0].flags, 0);
    assert_eq!(lu[0].temperature, AIR.temperature, "l'air autour d'un gaz");
    assert!(
        lu[0].lift > masse * 9.81,
        "elle porte plus que le poids au départ"
    );
    // Vingt minutes : la traînée, quadratique, amortit lentement l'oscillation autour de l'équilibre, de période
    // 2π·√(H·m / (V·g·ρ)), 12,6 s ici.
    for _ in 0..(1189 * 60) {
        world.advance(TICK);
    }
    let mut pire = 0.0_f32;
    let mut somme = 0.0_f64;
    for _ in 0..(10 * 60) {
        world.advance(TICK);
        let ecart = altitude(&world, corps) - cible;
        pire = pire.max(ecart.abs());
        somme += f64::from(ecart);
    }
    println!(
        "ballon à gaz : équilibre {cible:.3}, écart le plus grand des dix dernières secondes {pire:.4}, \
         écart moyen {:.4}",
        somme / 600.0
    );
    assert!(
        pire < 0.1,
        "à 10 cm de l'équilibre de la formule ({cible}) : écart {pire}"
    );
}

#[test]
fn adr214_une_montgolfiere_monte_au_bruleur_et_redescend_sans_lui() {
    let mut world = monde();
    let corps = poser(
        &mut world,
        nacelle(vec![air_chaud(1000.0)], 8.0),
        200.0,
        0.0,
    );
    // Brûleur éteint, à la température de l'air : elle tombe, et rien ne la tient éveillée qu'elle-même.
    for _ in 0..30 {
        world.advance(TICK);
    }
    assert!(altitude(&world, corps) < 0.0, "sans brûleur, elle pèse");
    assert_eq!(world.envelope_reports()[0].temperature, AIR.temperature);
    // Brûleur à fond : 3 K/s, moins le retour vers l'air.
    let depart = altitude(&world, corps);
    assert_eq!(world.set_envelopes(BALLON, &[[1.0, 1000.0]]), Some(()));
    for _ in 0..60 {
        world.advance(TICK);
    }
    let t = world.envelope_reports()[0].temperature;
    assert!(
        t > AIR.temperature + 2.8 && t < AIR.temperature + 3.0,
        "une seconde de brûleur : {t}"
    );
    for _ in 0..(90 * 60) {
        world.advance(TICK);
    }
    let haut = altitude(&world, corps);
    let lu = world.envelope_reports()[0];
    assert!(haut > depart + 10.0, "elle monte : {depart} → {haut}");
    assert!(
        lu.temperature <= 400.0 && lu.temperature > 340.0,
        "{}",
        lu.temperature
    );
    assert!(world.velocity(corps).expect("corps").y > -1.0);
    // Brûleur coupé : elle refroidit et redescend.
    assert_eq!(world.set_envelopes(BALLON, &[[0.0, 1000.0]]), Some(()));
    for _ in 0..(90 * 60) {
        world.advance(TICK);
    }
    let lu = world.envelope_reports()[0];
    assert!(lu.temperature < 300.0, "refroidie : {}", lu.temperature);
    assert!(
        world.velocity(corps).expect("corps").y < 0.0,
        "elle redescend"
    );
    assert!(altitude(&world, corps) < haut, "plus bas qu'au sommet");
}

#[test]
fn adr214_set_envelopes_borne_et_regle_le_volume_a_chaud() {
    let mut world = monde();
    let corps = poser(&mut world, nacelle(vec![gaz(100.0, 0.164)], 0.0), 60.0, 0.0);
    world.advance(TICK);
    let plein = world.envelope_reports()[0].lift;
    // Le volume d'instance : moitié, moitié de poussée.
    assert_eq!(world.set_envelopes(BALLON, &[[0.0, 50.0]]), Some(()));
    world.advance(TICK);
    let moitie = world.envelope_reports()[0].lift;
    assert!(
        (moitie / plein - 0.5).abs() < 1.0e-2,
        "{moitie} contre {plein}"
    );
    // Un volume non fini compte pour celui de la definition ; un volume au-delà de 10⁶ m³ y est ramené.
    assert_eq!(
        world.set_envelopes(BALLON, &[[f32::NAN, f32::NAN]]),
        Some(())
    );
    world.advance(TICK);
    let lu = world.envelope_reports()[0].lift;
    assert!((lu / plein - 1.0).abs() < 1.0e-2, "{lu} contre {plein}");
    assert_eq!(world.set_envelopes(BALLON, &[[0.0, 1.0e9]]), Some(()));
    world.advance(TICK);
    assert!(world.envelope_reports()[0].lift < plein * 1.0e4 * 1.01);
    // Une liste qui n'a pas une entrée par enveloppe n'est pas posée ; une assembly qui n'est pas un véhicule non plus.
    assert_eq!(world.set_envelopes(BALLON, &[]), None);
    let autre = Handle {
        index: 9,
        generation: 1,
    };
    assert_eq!(world.set_envelopes(autre, &[[0.0, 1.0]]), None);
    // Monter des enveloppes qui ne sont pas une par enveloppe de la definition est refusé.
    assert_eq!(world.attach_envelopes(BALLON, &[corps], &[]), None);
    assert_eq!(opcode::SET_ENVELOPES, 60);
    assert_eq!(SetEnvelopes::BYTES + SetEnvelopes::ENTRY_BYTES, 20);
}

#[test]
fn adr214_une_enveloppe_dans_un_fluide_ne_porte_pas_dans_l_air() {
    // L'eau couvre le node : la poussée est celle des cellules du corps (ADR-213 D1), sans celle de l'enveloppe.
    let chute = |avec_enveloppe: bool| {
        let mut world = monde();
        world.set_fluid(Some(FluidEnvironment {
            surface_y: 50.0,
            density: 1000.0,
        }));
        let envelopes = if avec_enveloppe {
            vec![gaz(100.0, 0.164)]
        } else {
            Vec::new()
        };
        let corps = poser(&mut world, nacelle(envelopes, 0.0), 6000.0, 20.0);
        for _ in 0..30 {
            world.advance(TICK);
        }
        let p = world.pose(corps).expect("corps").translation;
        (p.to_array().map(f32::to_bits), world.envelope_reports())
    };
    let (sans, _) = chute(false);
    let (avec, lu) = chute(true);
    assert_eq!(
        sans, avec,
        "aucun double compte : au bit près du corps sans enveloppe"
    );
    assert_eq!(lu.len(), 1);
    assert_eq!(lu[0].lift, 0.0);
    assert_eq!(
        lu[0].flags & envelope_report_flags::IN_FLUID,
        envelope_report_flags::IN_FLUID
    );
}

#[test]
fn adr214_le_bloc_d_etat_porte_la_temperature_des_enveloppes() {
    use ax_physics::state::{AssemblyState, StateError, STATE_VERSION};
    let mut world = monde();
    poser(
        &mut world,
        nacelle(vec![gaz(10.0, 0.164), air_chaud(1000.0)], 8.0),
        200.0,
        0.0,
    );
    assert_eq!(
        world.set_envelopes(BALLON, &[[0.0, 10.0], [1.0, 1000.0]]),
        Some(())
    );
    for _ in 0..120 {
        world.advance(TICK);
    }
    let snapshot = world.vehicle_snapshot(BALLON).expect("véhicule");
    assert_eq!(snapshot.envelopes.len(), 2);
    assert_eq!(snapshot.envelopes[0], AIR.temperature);
    assert!(snapshot.envelopes[1] > AIR.temperature + 5.0);
    let etat = AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: Some(snapshot.clone()),
        bogies: Vec::new(),
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
    };
    let octets = etat.encode();
    assert_eq!(
        STATE_VERSION, 15,
        "le format se prolonge sans changer de numéro"
    );
    assert_eq!(
        u16::from_le_bytes([octets[22], octets[23]]),
        2,
        "les enveloppes au dernier u16 de l'en-tête"
    );
    assert_eq!(AssemblyState::decode(&octets), Ok(etat.clone()));
    let mut faux = octets.clone();
    let fin = faux.len();
    // La dernière enveloppe : sa température, puis 4 octets à zéro.
    faux[fin - 8..fin - 4].copy_from_slice(&f32::INFINITY.to_le_bytes());
    assert_eq!(AssemblyState::decode(&faux), Err(StateError::NotFinite));
    let mut court = octets.clone();
    court.truncate(octets.len() - 4);
    assert_eq!(AssemblyState::decode(&court), Err(StateError::Length));
    // Rendue au véhicule, la température repart de là.
    assert_eq!(
        world.set_envelopes(BALLON, &[[0.0, 10.0], [0.0, 1000.0]]),
        Some(())
    );
    for _ in 0..600 {
        world.advance(TICK);
    }
    assert!(world.restore_vehicle(BALLON, &snapshot));
    assert_eq!(
        world.vehicle_snapshot(BALLON).expect("véhicule").envelopes,
        snapshot.envelopes
    );
    let mut autre = snapshot;
    autre.envelopes.pop();
    assert!(
        !world.restore_vehicle(BALLON, &autre),
        "un autre nombre d'enveloppes"
    );
}

#[test]
fn adr214_deux_montgolfieres_memes_bits() {
    let vol = || {
        let mut world = monde();
        let corps = poser(
            &mut world,
            nacelle(vec![air_chaud(1000.0)], 8.0),
            200.0,
            0.0,
        );
        assert_eq!(world.set_envelopes(BALLON, &[[0.8, 950.0]]), Some(()));
        for _ in 0..(20 * 60) {
            world.advance(TICK);
        }
        let p = world.pose(corps).expect("pose");
        (
            p.translation.to_array().map(f32::to_bits),
            p.rotation.to_array().map(f32::to_bits),
            world.envelope_reports()[0].temperature.to_bits(),
        )
    };
    assert_eq!(vol(), vol());
}
