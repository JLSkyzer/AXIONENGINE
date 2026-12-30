//! Les combinaisons que chaque brique, seule, n'éprouve pas : un planeur remorqué, une nacelle sous un ballon, un
//! véhicule à roues qui tire une remorque à roues (ADR-171 D6 pour les attaches, ADR-214 pour l'air, ADR-159 pour les
//! roues).
//!
//! Les défauts se cachent entre deux briques : une attache posée sur une assembly qui porte un véhicule, un corps
//! porté par une enveloppe qui en tire un autre, une remorque dont les roues portent la moitié du poids. Chaque essai
//! compose deux assemblies par une attache et juge ce que la composition fait, pas ce que chaque pièce fait.

use ax_math::{Quat, Vec3};
use ax_model::dm::attachments::attachment_kind;
use ax_model::dm::handle::Handle;
use ax_model::dm::scene::NONE_U16;
use ax_model::dm::vehicle::{
    envelope_kind, foil_control, transmission_kind, vehicle_flags, wheel_flags, AeroDesc,
    AeroSurfaceDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc,
    EnvelopeDesc, FoilDesc, SteeringDesc, SuspensionDesc, TireCurve, TransmissionDesc, VehicleDesc,
    VehicleInput, WheelDesc,
};
use ax_physics::{
    AirEnvironment, AttachEnd, AttachmentSpec, BodyCollider, BodyId, BodyKind, CollisionGroups,
    ContactMaterial, EnvelopeMount, PhysicsConfig, PhysicsWorld, Shape, SurfaceMount, WheelMount,
};

const TICK: f32 = 1.0 / 60.0;

fn assembly(index: u32) -> Handle {
    Handle {
        index,
        generation: 1,
    }
}

fn collider(demi: [f32; 3], masse: f32, friction: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid { half_extents: demi },
        density: masse / (8.0 * demi[0] * demi[1] * demi[2]),
        material: ContactMaterial {
            friction,
            ..ContactMaterial::default()
        },
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Une attache, son socket `a` en `ancrage` dans son corps ; une corde de `longueur` blocs, qui tient `force` newtons.
fn attache(kind: u8, ancrage: Vec3, longueur: f32, force: f32) -> AttachmentSpec {
    AttachmentSpec {
        kind,
        frame_a: (ancrage, Quat::IDENTITY),
        max_force: force,
        max_torque: f32::INFINITY,
        cone: 0.6,
        length: longueur,
        min_length: 0.5,
        max_length: 40.0,
        speed: 1.0,
    }
}

fn ancrage(world: &PhysicsWorld, corps: BodyId, local: Vec3) -> Vec3 {
    let pose = world.pose(corps).expect("pose");
    pose.translation + pose.rotation * local
}

// ---------------------------------------------------------------------------------------------------------------
// Un planeur remorqué : une corde entre un remorqueur qui tient sa vitesse et un planeur à surfaces portantes.
// ---------------------------------------------------------------------------------------------------------------

fn profil() -> FoilDesc {
    let pi = std::f32::consts::PI;
    let decrochage = 15.0_f32.to_radians();
    FoilDesc {
        control: foil_control::PITCH,
        gain: 1.0,
        rate: 1.0,
        max_deflection: 0.4,
        effectiveness: 0.5,
        stall_low: -decrochage,
        stall_high: decrochage,
        table: vec![
            [-pi, 0.0, 1.2],
            [-decrochage - 0.1, -0.7, 0.4],
            [-decrochage, -decrochage * std::f32::consts::TAU, 0.05],
            [0.0, 0.0, 0.02],
            [decrochage, decrochage * std::f32::consts::TAU, 0.05],
            [decrochage + 0.1, 0.7, 0.4],
            [pi, 0.0, 1.2],
        ],
    }
}

/// Un véhicule sans roue ni moteur, aux seules surfaces `foils` (le planeur des essais de l'air).
fn planeur(foils: Vec<FoilDesc>) -> VehicleDesc {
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
            frontal_area: 0.0,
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

/// Le remorqueur : une caisse de 2 000 kg, sans gravité, dont la vitesse est tenue par une impulsion à chaque tick.
struct Remorquage {
    world: PhysicsWorld,
    remorqueur: BodyId,
    planeur: BodyId,
    vitesse: f32,
}

impl Remorquage {
    /// Le remorqueur en `z = 0`, le planeur 14 blocs derrière, tous deux lancés à `vitesse` m/s vers -Z, la corde de 10
    /// blocs entre leurs ancrages (la distance des ancrages à la pose : 10).
    fn poser(vitesse: f32, force_de_la_corde: f32) -> Self {
        let mut world =
            PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
        world.set_air(Some(AirEnvironment {
            density: 1.225,
            reference_y: 0.0,
            scale_height: 1.0e6,
            temperature: 288.15,
        }));
        world.set_gravity(Vec3::ZERO);
        let remorqueur = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, 80.0, 0.0),
                Quat::IDENTITY,
                &[collider([1.0, 0.5, 2.0], 2000.0, 0.5)],
            )
            .expect("remorqueur");
        let planeur = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, 80.0, 14.0),
                Quat::IDENTITY,
                &[collider([2.0, 0.2, 1.0], 320.0, 0.5)],
            )
            .expect("planeur");
        world.attach_vehicle(
            assembly(2),
            &[planeur],
            planeur_desc(),
            &[],
            &[SurfaceMount {
                body: 0,
                point: Vec3::new(0.0, 0.0, 0.0),
                normal: Vec3::Y,
                chord: Vec3::NEG_Z,
            }],
            &[],
            CollisionGroups::ALL,
        );
        // Le crochet du remorqueur est à son arrière (+Z), l'anneau du planeur à son nez (-Z) : 2 + 2 blocs de corps, 10
        // blocs de corde entre eux, 14 d'un centre à l'autre moins les deux demi-longueurs.
        world
            .attach(
                1,
                assembly(1),
                remorqueur,
                AttachEnd::Body {
                    assembly: assembly(2),
                    body: planeur,
                    frame: (Vec3::new(0.0, 0.0, -1.0), Quat::IDENTITY),
                },
                &attache(
                    attachment_kind::ROPE,
                    Vec3::new(0.0, 0.0, 2.0),
                    11.0,
                    force_de_la_corde,
                ),
            )
            .expect("corde");
        for corps in [remorqueur, planeur] {
            let masse = world.body_mass(corps).expect("masse");
            world.apply_impulse(
                corps,
                Vec3::new(0.0, 0.0, -vitesse) * masse,
                Vec3::ZERO,
                false,
            );
        }
        Self {
            world,
            remorqueur,
            planeur,
            vitesse,
        }
    }

    /// Un tick : le remorqueur reprend sa vitesse (il tire, rien ne le freine), puis le monde avance.
    fn avancer(&mut self) {
        let masse = self.world.body_mass(self.remorqueur).expect("masse");
        let v = self.world.velocity(self.remorqueur).expect("vitesse");
        let ecart = Vec3::new(0.0, 0.0, -self.vitesse) - v;
        self.world
            .apply_impulse(self.remorqueur, ecart * masse, Vec3::ZERO, false);
        self.world.advance(TICK);
    }
}

fn planeur_desc() -> VehicleDesc {
    planeur(vec![profil()])
}

#[test]
fn un_planeur_remorque_suit_son_remorqueur_et_la_corde_ne_claque_pas() {
    // Trente mètres par seconde, sans gravité : le planeur, aile à plat, n'a que la traînée de son profil. Il doit
    // rejoindre la vitesse du remorqueur, la corde rester tendue sans rompre, et le planeur ne pas dériver de côté.
    let mut r = Remorquage::poser(30.0, 5_000.0);
    let mut pire: f32 = 0.0;
    for _ in 0..(20 * 60) {
        r.avancer();
        assert!(
            r.world
                .drain_events()
                .iter()
                .all(|e| e.kind != ax_model::dm::physics::event_kind::DETACH_ATTACHMENT),
            "la corde de 5 kN a rompu"
        );
        let rapports = r.world.attachment_reports();
        pire = pire.max(rapports[0].force);
    }
    let v = r.world.velocity(r.planeur).expect("vitesse");
    assert!(
        (v.z + 30.0).abs() < 1.0,
        "le planeur a la vitesse du remorqueur : {v:?}"
    );
    assert!(
        v.x.abs() < 0.5 && v.y.abs() < 0.5,
        "il ne dérive pas : {v:?}"
    );
    assert!(pire < 5_000.0, "la corde a tenu : pic {pire} N");
    let ecart = ancrage(&r.world, r.remorqueur, Vec3::new(0.0, 0.0, 2.0)).distance(ancrage(
        &r.world,
        r.planeur,
        Vec3::new(0.0, 0.0, -1.0),
    ));
    assert!(ecart < 11.5, "la corde retient le planeur : {ecart} blocs");
    let pose = r.world.pose(r.planeur).expect("pose");
    assert!(
        (pose.rotation * Vec3::NEG_Z).z < -0.95,
        "le nez du planeur suit l'avant du remorqueur : {:?}",
        pose.rotation * Vec3::NEG_Z
    );
}

#[test]
fn deux_remorquages_donnent_les_memes_bits() {
    let jouer = || {
        let mut r = Remorquage::poser(30.0, 5_000.0);
        for _ in 0..(5 * 60) {
            r.avancer();
        }
        let p = r.world.pose(r.planeur).expect("pose");
        (
            p.translation.to_array().map(f32::to_bits),
            p.rotation.to_array().map(f32::to_bits),
        )
    };
    assert_eq!(jouer(), jouer());
}

// ---------------------------------------------------------------------------------------------------------------
// Une nacelle sous un ballon : la corde porte le poids de la nacelle, le ballon s'équilibre plus bas.
// ---------------------------------------------------------------------------------------------------------------

const AIR: AirEnvironment = AirEnvironment {
    density: 1.225,
    reference_y: 0.0,
    scale_height: 50.0,
    temperature: 288.15,
};

fn ballon_desc(volume: f32, densite: f32) -> VehicleDesc {
    let mut d = planeur(Vec::new());
    d.envelopes = vec![EnvelopeDesc {
        node: 0,
        kind: envelope_kind::GAS,
        volume,
        gas_density: densite,
        heat: 0.0,
        cooling: 0.0,
        max_temperature: 0.0,
    }];
    d.aero = AeroDesc {
        drag_coefficient: 1.0,
        frontal_area: 20.0,
        downforce_front: 0.0,
        downforce_rear: 0.0,
    };
    d
}

/// L'altitude d'équilibre d'un ballon à gaz de masse `masse` : `y = y₀ − H·ln((ρ_gaz + m/V)/ρ₀)` (ADR-214 D7).
fn equilibre(masse: f32, volume: f32, densite_gaz: f32) -> f32 {
    let rho = f64::from(densite_gaz) + f64::from(masse) / f64::from(volume);
    (f64::from(AIR.reference_y) - f64::from(AIR.scale_height) * (rho / f64::from(AIR.density)).ln())
        as f32
}

/// Un ballon de `masse_ballon` kg et sa nacelle de `masse_nacelle` kg, pendue à une corde de 6 blocs.
fn ballon_et_nacelle(masse_ballon: f32, masse_nacelle: f32) -> (PhysicsWorld, BodyId, BodyId) {
    let (volume, densite) = (100.0, 0.164);
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    world.set_air(Some(AIR));
    let ballon = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            &[collider([1.0, 1.0, 1.0], masse_ballon, 0.5)],
        )
        .expect("ballon");
    let nacelle = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0 - 7.0, 0.0),
            Quat::IDENTITY,
            &[collider([0.5, 0.5, 0.5], masse_nacelle, 0.5)],
        )
        .expect("nacelle");
    world.attach_vehicle(
        assembly(1),
        &[ballon],
        ballon_desc(volume, densite),
        &[],
        &[],
        &[],
        CollisionGroups::ALL,
    );
    assert_eq!(
        world.attach_envelopes(
            assembly(1),
            &[ballon],
            &[EnvelopeMount {
                body: 0,
                point: Vec3::ZERO,
            }],
        ),
        Some(())
    );
    world
        .attach(
            1,
            assembly(1),
            ballon,
            AttachEnd::Body {
                assembly: assembly(2),
                body: nacelle,
                frame: (Vec3::new(0.0, 0.5, 0.0), Quat::IDENTITY),
            },
            &attache(
                attachment_kind::ROPE,
                Vec3::new(0.0, -1.0, 0.0),
                6.0,
                f32::INFINITY,
            ),
        )
        .expect("corde");
    (world, ballon, nacelle)
}

#[test]
fn une_nacelle_pendue_a_un_ballon_s_equilibre_a_l_altitude_de_leur_masse_commune() {
    let (masse_ballon, masse_nacelle) = (40.0, 20.0);
    let (volume, densite) = (100.0, 0.164);
    let (mut world, ballon, nacelle) = ballon_et_nacelle(masse_ballon, masse_nacelle);
    let masse = world.body_mass(ballon).expect("masse") + world.body_mass(nacelle).expect("masse");
    let cible = equilibre(masse, volume, densite);
    assert!(
        cible > 18.0,
        "l'équilibre est au-dessus du départ : {cible}"
    );
    // Il monte, la corde se tend et la nacelle suit.
    for _ in 0..(30 * 60) {
        world.advance(TICK);
    }
    let haut = world.pose(ballon).expect("pose").translation;
    let bas = world.pose(nacelle).expect("pose").translation;
    assert!(haut.y > 14.0, "le ballon monte : {haut:?}");
    assert!(bas.y < haut.y, "la nacelle reste sous le ballon : {bas:?}");
    // Dix-huit minutes : l'oscillation amortie par la traînée du ballon.
    for _ in 0..(1080 * 60) {
        world.advance(TICK);
    }
    let mut somme = 0.0_f64;
    let mut corde_somme = 0.0_f64;
    let mut ecart_max = 0.0_f32;
    for _ in 0..(60 * 60) {
        world.advance(TICK);
        let haut = world.pose(ballon).expect("pose").translation;
        let bas = world.pose(nacelle).expect("pose").translation;
        somme += f64::from(haut.y);
        corde_somme += f64::from(world.attachment_reports()[0].force);
        ecart_max = ecart_max.max((haut - bas).length());
    }
    let moyenne = (somme / 3600.0) as f32;
    assert!(
        (moyenne - cible).abs() < 0.5,
        "l'altitude moyenne du ballon ({moyenne}) est celle que la formule donne pour les deux masses ({cible})"
    );
    let corde = (corde_somme / 3600.0) as f32;
    let poids = world.body_mass(nacelle).expect("masse") * 9.81;
    assert!(
        (corde - poids).abs() < 0.1 * poids,
        "la corde porte le poids de la nacelle en moyenne : {corde} N pour {poids} N"
    );
    // Six blocs de corde, un bloc d'ancrage sous le ballon et un demi-bloc au-dessus de la nacelle : 7,5 blocs de centre
    // à centre, plus ce dont la corde s'étire sous le poids (ADR-171, précision 8d : elle s'étire au lieu de claquer).
    assert!(
        ecart_max < 7.5 * 1.1,
        "la nacelle n'est jamais plus loin que la corde étirée de moins d'un dixième : {ecart_max} blocs"
    );
}

// ---------------------------------------------------------------------------------------------------------------
// Un véhicule à roues qui tire une remorque à deux roues.
// ---------------------------------------------------------------------------------------------------------------

const RAYON: f32 = 0.45;
const REPOS: f32 = 0.5;

fn courbe() -> TireCurve {
    TireCurve {
        peak_slip: 0.12,
        peak_value: 1.0,
        tail_slip: 0.5,
        tail_value: 0.75,
    }
}

fn roue() -> WheelDesc {
    WheelDesc {
        node: 0,
        flags: 0,
        axle: NONE_U16,
        radius: RAYON,
        width: 0.24,
        mass: 20.0,
        suspension: SuspensionDesc {
            rest_length: REPOS,
            max_travel: 0.3,
            stiffness: 30.0,
            damping_compression: 2.3,
            damping_rebound: 2.8,
            max_force: 60_000.0,
            anti_roll: 0.0,
        },
        mu_long: 1.0,
        mu_lat: 1.0,
        long: courbe(),
        lat: courbe(),
        wear_rate: 0.0,
        wear_grip_loss: 0.4,
        wet_grip: 1.0,
    }
}

/// Un véhicule de `roues` roues, sans moteur : la base d'une remorque.
fn sur_roues(roues: usize) -> VehicleDesc {
    let mut d = planeur(Vec::new());
    d.steering.max_angle = 0.61;
    d.brakes.max_torque_front = 3000.0;
    d.brakes.max_torque_rear = 1800.0;
    d.wheels = vec![roue(); roues];
    d.surfaces = Vec::new();
    d
}

/// La voiture : quatre roues, l'arrière entraîne, boîte automatique (les valeurs des essais de C-33).
fn voiture() -> VehicleDesc {
    let mut d = sur_roues(4);
    d.flags = vehicle_flags::POWERTRAIN;
    d.transmission = TransmissionDesc {
        kind: transmission_kind::AUTOMATIC,
        final_drive: 3.7,
        shift_time: 0.25,
        auto_shift_up_rpm: 6200.0,
        auto_shift_down_rpm: 2200.0,
        efficiency: 0.92,
    };
    d.torque_curve = vec![
        [0.0, 0.0],
        [1000.0, 180.0],
        [3000.0, 260.0],
        [5500.0, 240.0],
        [7000.0, 180.0],
    ];
    d.gears = vec![-3.2, 0.0, 3.5, 2.1, 1.4, 1.0, 0.8];
    d.engine.max_rpm = 7000.0;
    for (rang, roue) in d.wheels.iter_mut().enumerate() {
        roue.flags = if rang < 2 {
            wheel_flags::STEERED
        } else {
            wheel_flags::DRIVEN | wheel_flags::HANDBRAKE
        };
    }
    d
}

fn dalle(world: &mut PhysicsWorld) {
    world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            &[collider([60.0, 0.5, 600.0], 1.0e6, 1.0)],
        )
        .expect("dalle");
}

fn monter(
    world: &mut PhysicsWorld,
    handle: Handle,
    z: f32,
    desc: VehicleDesc,
    roues: &[(f32, f32)],
) -> BodyId {
    let chassis = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, REPOS + RAYON, z),
            Quat::IDENTITY,
            &[collider([0.9, 0.2, 2.0], 1200.0, 0.5)],
        )
        .expect("châssis");
    let montures: Vec<WheelMount> = roues
        .iter()
        .map(|&(x, zr)| WheelMount {
            body: 0,
            center: Vec3::new(x, -REPOS, zr),
        })
        .collect();
    world.attach_vehicle(
        handle,
        &[chassis],
        desc,
        &montures,
        &[],
        &[],
        CollisionGroups::ALL,
    );
    chassis
}

/// La voiture en `z = 0`, sa remorque à deux roues attelée derrière (l'attelage à `z = 2,1` de la voiture), au repos.
fn attelage() -> (PhysicsWorld, BodyId, BodyId) {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    dalle(&mut world);
    let voiture_corps = monter(
        &mut world,
        assembly(1),
        0.0,
        voiture(),
        &[(-0.8, -1.4), (0.8, -1.4), (-0.8, 1.4), (0.8, 1.4)],
    );
    let remorque = monter(
        &mut world,
        assembly(2),
        4.2,
        sur_roues(2),
        &[(-0.8, 0.4), (0.8, 0.4)],
    );
    world
        .attach(
            1,
            assembly(1),
            voiture_corps,
            AttachEnd::Body {
                assembly: assembly(2),
                body: remorque,
                frame: (Vec3::new(0.0, 0.0, -2.1), Quat::IDENTITY),
            },
            &attache(
                attachment_kind::HITCH,
                Vec3::new(0.0, 0.0, 2.1),
                3.0,
                f32::INFINITY,
            ),
        )
        .expect("attelage");
    (world, voiture_corps, remorque)
}

fn conduire(world: &mut PhysicsWorld, throttle: f32, steer: f32) {
    let entree = VehicleInput {
        throttle,
        steer,
        ..VehicleInput::NONE
    };
    assert_eq!(
        world.set_vehicle_input(assembly(1), &entree, true),
        Some(false)
    );
}

#[test]
fn une_voiture_tire_sa_remorque_a_roues_droit_devant_sans_la_faire_deriver() {
    let (mut world, voiture_corps, remorque) = attelage();
    conduire(&mut world, 0.0, 0.0);
    for _ in 0..60 {
        world.advance(TICK);
    }
    conduire(&mut world, 0.7, 0.0);
    let mut derive: f32 = 0.0;
    let mut lacet: f32 = 0.0;
    for _ in 0..(15 * 60) {
        world.advance(TICK);
        let a = world.pose(voiture_corps).expect("pose");
        let b = world.pose(remorque).expect("pose");
        derive = derive.max((b.translation.x - a.translation.x).abs());
        let avant = b.rotation * Vec3::NEG_Z;
        lacet = lacet.max(avant.x.abs());
    }
    let v = -world.velocity(voiture_corps).expect("vitesse").z;
    assert!(v > 5.0, "la voiture avance en tirant : {v} m/s");
    let remorque_v = -world.velocity(remorque).expect("vitesse").z;
    assert!(
        (remorque_v - v).abs() < 1.0,
        "la remorque suit à la vitesse de la voiture : {remorque_v} contre {v}"
    );
    let ecart = ancrage(&world, voiture_corps, Vec3::new(0.0, 0.0, 2.1)).distance(ancrage(
        &world,
        remorque,
        Vec3::new(0.0, 0.0, -2.1),
    ));
    assert!(
        ecart < 0.1,
        "l'attelage tient ses ancrages ensemble : {ecart}"
    );
    assert!(
        derive < 0.5,
        "la remorque reste dans le sillage : dérive {derive} blocs"
    );
    assert!(lacet < 0.2, "la remorque ne louvoie pas : {lacet}");
    let roues = world.wheel_reports();
    assert!(
        roues
            .iter()
            .filter(|r| r.handle == assembly(2))
            .all(|r| r.flags & ax_model::dm::vehicle::wheel_report_flags::ON_GROUND != 0),
        "les roues de la remorque portent"
    );
}

#[test]
fn une_voiture_qui_braque_entraine_sa_remorque_dans_la_courbe() {
    let (mut world, voiture_corps, remorque) = attelage();
    conduire(&mut world, 0.0, 0.0);
    for _ in 0..60 {
        world.advance(TICK);
    }
    conduire(&mut world, 0.6, 0.4);
    for _ in 0..(6 * 60) {
        world.advance(TICK);
    }
    let a = world.pose(voiture_corps).expect("pose").translation;
    let b = world.pose(remorque).expect("pose").translation;
    assert!(a.x.abs() > 1.0, "la voiture a quitté sa ligne : {a:?}");
    assert!(
        a.x.signum() == b.x.signum() || b.x.abs() < 0.2,
        "la remorque tourne du même côté que la voiture : {a:?} {b:?}"
    );
    let ecart = ancrage(&world, voiture_corps, Vec3::new(0.0, 0.0, 2.1)).distance(ancrage(
        &world,
        remorque,
        Vec3::new(0.0, 0.0, -2.1),
    ));
    assert!(ecart < 0.1, "l'attelage tient en courbe : {ecart}");
    assert!(
        a.y > 0.3 && b.y > 0.3 && a.y < 2.0 && b.y < 2.0,
        "l'une et l'autre sur leurs roues : {a:?} {b:?}"
    );
}
