//! Les véhicules dans le pas (C-33, étape 3 de R-660, ADR-159 D2, D3, D4, D6, D7, D8).
//!
//! Le modèle vit dans `ax-vehicle`, en fonctions pures ; ce module lance les rayons, lit les corps,
//! tient l'état du conducteur, de la boîte, de la direction et du moteur, et applique le résultat.
//! Chaque roue agit par impulsion : `F · dt` au sous-pas, ce que la force aurait donné, sans rien
//! laisser dans l'accumulateur de forces de Rapier d'un sous-pas à l'autre.

use super::impacts::{Support, SupportGround};
use super::{inverse_effective_mass_term, PhysicsWorld};
use crate::body::BodyId;
use crate::debug::{DebugDraft, ROUND_SUBDIVISIONS};
use crate::forces::{Envelope, EnvelopeReading, Foil, FoilReading, LiftSurface};
use crate::groups::CollisionGroups;
use crate::sim::handle_key;
use ax_math::{DVec3, FloatingOrigin, Mat3, Quat, Vec3};
use ax_model::dm::debug::{debug_frame, overlay, DebugSegment};
use ax_model::dm::handle::Handle;
use ax_model::dm::scene::NONE_U16;
use ax_model::dm::vehicle::{
    envelope_kind, envelope_report_flags, foil_control, native_input_flags, surface_report_flags,
    thermal_target, thruster_drive, thruster_flags, transmission_kind, vehicle_flags,
    vehicle_report_flags, wheel_flags, wheel_report_flags, BalanceDesc, EnvelopeReport,
    SurfaceReport, ThermalReport, ThrusterReport, VehicleDesc, VehicleInput, VehicleReport,
    WakeReport, WheelReport, MAX_ENVELOPES, MAX_ENVELOPE_VOLUME, MAX_FOILS, MAX_MOTORS, MAX_STORES,
    MAX_THERMALS, MAX_THRUSTERS,
};
use ax_vehicle::balance::{self, BalanceState, Situation};
use ax_vehicle::energy::{Burn, EnergyState};
use ax_vehicle::engine::EngineState;
use ax_vehicle::motor::Motors;
use ax_vehicle::powertrain::{self, DriveCommand, WheelDrive};
use ax_vehicle::retract::Retract;
use ax_vehicle::steering::{self, Geometry, Steering};
use ax_vehicle::thermal;
use ax_vehicle::thruster::{self, Gimbal, Propeller, Rotor, Shaft};
use ax_vehicle::transmission::Gearbox;
use ax_vehicle::tuning::Tuning;
use ax_vehicle::{brakes, differential, engine, suspension, tire};
use rapier3d::dynamics::AxionPushLimit;
use rapier3d::prelude::{
    Collider, ColliderHandle, QueryFilter as RapierQueryFilter, QueryFilterFlags, Ray, RigidBody,
    RigidBodyHandle,
};

mod tracks;
pub use tracks::{
    RoadWheel, Roller, TrackError, TrackSpec, TrackState, TrackSteering, TrackSteeringMode,
    MAX_ROAD_WHEELS, MAX_SAMPLES_PER_GAP, MAX_TRACKS,
};
mod legs;

pub use legs::{FootState, LegCommand, LegMount, LegsError, LegsTelemetry};

/// Où une roue est montée (ADR-159 D3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WheelMount {
    /// Le rang, parmi les corps de l'assembly, du corps qui la porte.
    pub body: usize,
    /// Le centre de la roue au repos, dans le repère de ce corps, en blocs.
    pub center: Vec3,
}

/// Où une surface portante est montée (12.7), dans l'ordre des `surfaces` de la definition.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SurfaceMount {
    /// Le rang, parmi les corps de l'assembly, du corps qui la porte.
    pub body: usize,
    /// Son point d'application, dans le repère de ce corps, en blocs.
    pub point: Vec3,
    /// Sa normale, dans le repère de ce corps : le +Y de son node.
    pub normal: Vec3,
    /// Sa corde, dans le repère de ce corps : le −Z de son node (ADR-214 D4).
    pub chord: Vec3,
}

/// Où est chaque surface portante : son corps, son rang parmi les surfaces de ce corps, son point au repos.
type SurfaceSlots = Vec<(RigidBodyHandle, usize, Vec3)>;

/// Le couple qui tient une roue grippée (CAP-124, R-1053) : celui d'un frein qui ne cède jamais, le même que les essais de
/// la chaîne de transmission posent pour une roue bloquée.
const JAM_HOLD_TORQUE: f32 = 1.0e5;

/// Ce que la déformation fait à ce qui est monté sur la tôle (CAP-124, ADR-242 D5) : de combien chaque point de montage a
/// bougé dans le repère de son corps, quelles roues sont grippées, et de combien la traînée a crû. Chaque liste est au rang
/// des roues, des propulseurs ou des surfaces de la definition ; une liste plus courte laisse le reste à sa place de repos.
#[derive(Debug, Clone, PartialEq)]
pub struct FollowShift {
    /// L'ancrage de chaque roue, en blocs (R-1053).
    pub wheels: Vec<Vec3>,
    /// Les roues grippées : elles ne tournent plus (R-1053).
    pub jammed: Vec<bool>,
    /// Le point de poussée de chaque propulseur.
    pub thrusters: Vec<Vec3>,
    /// Le point de chaque surface portante.
    pub surfaces: Vec<Vec3>,
    /// Le facteur de `Cd · A`, au moins 1 (R-1100).
    pub drag_scale: f32,
}

impl Default for FollowShift {
    fn default() -> Self {
        Self {
            wheels: Vec::new(),
            jammed: Vec::new(),
            thrusters: Vec::new(),
            surfaces: Vec::new(),
            drag_scale: 1.0,
        }
    }
}

impl FollowShift {
    /// Le déplacement du point `index` d'une liste ; nul au-delà de la liste.
    fn at(list: &[Vec3], index: usize) -> Vec3 {
        list.get(index).copied().unwrap_or(Vec3::ZERO)
    }

    /// Le plus grand écart d'une roue à sa place de repos, en blocs.
    #[must_use]
    pub fn wheel_reach(&self) -> f32 {
        self.wheels
            .iter()
            .map(|shift| shift.length())
            .fold(0.0, f32::max)
    }
}

/// Où une enveloppe plus légère que l'air porte (ADR-214 D7), dans l'ordre des `envelopes` de la definition.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EnvelopeMount {
    /// Le rang, parmi les corps de l'assembly, du corps qui porte son node.
    pub body: usize,
    /// Son point d'application, dans le repère de ce corps, en blocs.
    pub point: Vec3,
}

/// Où un propulseur pousse (ADR-204 D3), dans l'ordre des `thrusters` de la definition.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ThrusterMount {
    /// Le rang, parmi les corps de l'assembly, du corps qui porte son node.
    pub body: usize,
    /// Son point d'application, dans le repère de ce corps, en blocs.
    pub point: Vec3,
    /// Le sens de sa poussée, unitaire, dans le repère de ce corps.
    pub axis: Vec3,
}

/// L'état d'une roue, à la fin du dernier sous-pas.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct WheelState {
    /// Vitesse de rotation, en rad/s, positive en marche avant.
    pub spin_speed: f32,
    /// Compression, `0` au repos et `1` en butée.
    pub compression: f32,
    /// Angle de braquage, en radians, positif à droite.
    pub steer_angle: f32,
    /// Le rayon touche le sol.
    pub on_ground: bool,
    /// L'index du matériau touché au dernier sous-pas (ADR-181) ; `None` en l'air ou sur un collider sans matériau.
    pub material: Option<u16>,
    /// Force de suspension, en newtons.
    pub load: f32,
    /// Glissement longitudinal.
    pub slip_long: f32,
    /// Glissement latéral, en radians.
    pub slip_lat: f32,
    /// Usure du pneu, dans [0, 1] (ADR-176 D4) : en `f64`, comme le carburant, parce qu'un sous-pas en ajoute peu.
    pub wear: f64,
    /// Origine du dernier rayon, en repère du monde physique.
    pub anchor: Vec3,
    /// Bout du dernier rayon : le contact, ou sa portée.
    pub reach: Vec3,
}

/// Où en est l'escamotage d'une roue (CAP-100, ADR-228) : 0 sortie, 1 rangée.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct Retraction {
    /// Sa position.
    pub position: f32,
    /// Ce que sa source demande.
    pub command: f32,
}

impl Retraction {
    /// Bornée à [0, 1], une valeur non finie comptant pour zéro.
    fn bounded(self) -> Self {
        let bound = |value: f32| bounded_unit(value).max(0.0);
        Self {
            position: bound(self.position),
            command: bound(self.command),
        }
    }
}

/// Ce que le pas sait du groupe motopropulseur et de la direction d'un véhicule.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct VehicleTelemetry {
    /// Régime du moteur, en tr/min.
    pub engine_rpm: f32,
    /// Rang du rapport engagé, relatif au rapport nul.
    pub gear: i8,
    /// Un changement de rapport est en cours.
    pub shifting: bool,
    /// Position de la direction, dans [-1, 1], positive à droite.
    pub steer: f32,
    /// Le siège `driver` est occupé.
    pub driver: bool,
}

/// Ce que l'équilibre d'un véhicule sait au dernier sous-pas (ADR-215 D7).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BalanceTelemetry {
    /// Le véhicule est tombé (D5).
    pub fallen: bool,
    /// L'inclinaison de consigne, en radians, positive à droite (D2) ; 0 quand l'équilibre lâche.
    pub lean_target: f32,
    /// L'inclinaison lue, en radians, positive à droite.
    pub lean: f32,
}

/// Le contact d'une roue au sous-pas : ce que la passe des impulsions relit après le moteur.
#[derive(Debug, Clone, Copy, Default)]
struct Contact {
    /// Le point de contact.
    point: Vec3,
    /// La normale du sol au contact : la direction de la force de suspension.
    normal: Vec3,
    /// L'avant de la roue dans le plan de contact.
    tangent: Vec3,
    /// Sa droite dans le plan de contact.
    right: Vec3,
    /// La vitesse longitudinale du contact au début du sous-pas, gravité comprise.
    ground_speed: f32,
    /// Le corps dynamique touché, qui reçoit la réaction.
    ground: Option<RigidBodyHandle>,
    /// La masse que la roue porte, qui met la suspension à l'échelle (R-1060).
    mass_ref: f32,
    /// La résistance au roulement du matériau touché.
    rolling: f32,
    /// Le collider touché.
    touched: Option<ColliderHandle>,
    /// Ce que le corps touché peut gagner de vitesse, à fuir la roue, avant que sa suspension ne le pousse plus (ADR-248).
    release: f32,
}

/// Ce dont un appui pousse le corps dynamique qu'il a sous lui (ADR-159 D3, ADR-248) : la réaction entière, pour que la
/// charge passe à ce qui porte ce corps, et la vitesse au-delà de laquelle l'appui ne le suit plus. Sans cette borne, la
/// charge d'un engin posée d'un coup sur une plaque libre lui donne des centaines de mètres par seconde, et une énergie que
/// rien n'a fournie.
#[derive(Debug, Clone, Copy)]
struct Push {
    /// Le corps de l'engin qui a reçu l'impulsion opposée, et où.
    carrier: (RigidBodyHandle, Vec3),
    ground: RigidBodyHandle,
    /// L'impulsion sur le sol, à `point`.
    impulse: Vec3,
    point: Vec3,
    /// Ce que le point peut gagner de vitesse le long de l'impulsion, en m/s, sur celle d'avant le sous-pas.
    gain: f32,
}

/// Un véhicule dans le monde.
#[derive(Debug)]
pub(super) struct Vehicle {
    assembly: Handle,
    /// La description que le pas lit : la base, réglée par les paramètres de l'instance (ADR-167 D6).
    desc: VehicleDesc,
    /// La description de la definition, jamais touchée : chaque réglage repart d'elle.
    base: VehicleDesc,
    /// Tous les corps de l'assembly : les rayons les ignorent (R-1051).
    bodies: Vec<RigidBodyHandle>,
    /// Le corps de chaque roue, et son rang de montage.
    carriers: Vec<RigidBodyHandle>,
    /// Le centre au repos de chaque roue, dans le repère de son corps.
    centers: Vec<Vec3>,
    /// Ce que la tôle a déplacé de ce qui est monté dessus (CAP-124) ; rien de déplacé, tant qu'elle n'a pas bougé.
    follow: FollowShift,
    /// Le corps, le rang parmi ses surfaces portantes et le point au repos de chaque surface de la definition (CAP-124).
    surface_slots: SurfaceSlots,
    /// La hauteur de l'ancrage de chaque roue au-dessus de son centre au repos : le modèle montre
    /// le véhicule **posé** (§6.5), ressort déjà comprimé de `g / raideur`.
    anchor_heights: Vec<f32>,
    /// La compression de chaque roue quand le véhicule est posé, `g / raideur` bornée à 1 : la position
    /// de la roue dans le modèle (§6.5).
    settled: Vec<f32>,
    /// Le nombre de roues de chaque roue sur son corps : le diviseur de `mass_ref`.
    sharing: Vec<f32>,
    groups: CollisionGroups,
    /// Distance du corps racine à laquelle une tuile peut toucher un rayon.
    reach: f32,
    /// Cette distance, toutes roues sorties : ce qu'un escamotage élargit, et ce qu'on retrouve sans lui.
    extended_reach: f32,
    wheels: Vec<WheelState>,
    /// L'escamotage de chaque roue (CAP-100, ADR-228, `SET_WHEEL_RETRACTS`) ; vide si aucune ne s'escamote.
    retracts: Vec<Option<Retract>>,
    /// La position et la commande de chaque roue, de 0 (sortie) à 1 (rangée) : un état (bloc d'état). Sans effet sur une
    /// roue sans escamotage.
    retractions: Vec<Retraction>,
    /// Tampon réutilisé : corps, impulsion, point.
    impulses: Vec<(RigidBodyHandle, Vec3, Vec3)>,
    /// Tampon réutilisé : les réactions sur les corps dynamiques touchés.
    pushes: Vec<Push>,
    /// Les appuis de ses rayons au sous-pas, pour le solveur d'impacts (ADR-235 D5).
    supports: Vec<Support>,
    /// La dernière entrée du siège `driver`, bornée (R-1110).
    input: VehicleInput,
    /// Le siège `driver` est occupé (D8) ; sans lui, le frein de stationnement est serré (Q3).
    driver: bool,
    /// Vitesse du moteur, en rad/s.
    engine_speed: f32,
    /// Arrêté, démarreur ou tournant (ADR-176 D1) ; tournant toujours sans `starter`.
    engine: EngineState,
    /// Le carburant et la batterie (ADR-176 D3) ; sans effet sans `energy` déclarée.
    energy: EnergyState,
    /// Le mouillé de la route sous le véhicule, dans [0, 1] : une entrée que Java pose (ADR-176 D5).
    wet: f64,
    gearbox: Gearbox,
    steering: Steering,
    geometry: Geometry,
    /// Chaque roue est devant le centre de masse de son corps (D7).
    front: Vec<bool>,
    /// La position de chaque roue en X, relative au milieu de la voie.
    lateral: Vec<f32>,
    /// Le nombre de roues avant et arrière : l'appui de chaque essieu s'y partage.
    axle_counts: [f32; 2],
    /// Tampons réutilisés au sous-pas, une entrée par roue.
    drives: Vec<WheelDrive>,
    contacts: Vec<Contact>,
    grounded: Vec<bool>,
    /// Le pire patinage des roues motrices au sous-pas précédent, que l'antipatinage lit.
    traction_slip: f32,
    /// La charge du moteur au dernier sous-pas : l'accélérateur qu'il reçoit, après l'antipatinage et la coupure
    /// d'un passage de rapport (ADR-163 D1).
    load: f32,
    /// Le régime et la puissance de chaque moteur électrique au dernier sous-pas (ADR-182 D5).
    motor_rpm: [f32; MAX_MOTORS],
    motor_power: [f32; MAX_MOTORS],
    /// Le prolongateur d'autonomie charge (ADR-182 D4) : l'état de son hystérésis, dans le bloc d'état.
    generating: bool,
    /// Le corps, le point et l'axe de chaque propulseur, dans l'ordre de la definition (ADR-204 D3).
    thruster_mounts: Vec<(RigidBodyHandle, Vec3, Vec3)>,
    /// La commande que Java a posée pour chaque propulseur lié à une source (`SET_THRUSTERS`), gardée d'un tick à l'autre.
    thruster_commands: [f32; MAX_THRUSTERS],
    /// Le niveau suivi de chaque propulseur direct, signé, dans [-1, 1].
    thruster_levels: [f32; MAX_THRUSTERS],
    /// L'arbre de sortie et ses propulseurs menés par l'arbre.
    shaft: Shaft,
    /// Ce que chaque propulseur a d'une hélice (ADR-213 D4, `SET_PROPELLERS`) ; le défaut : ADR-204 à l'identique.
    propellers: [Propeller; MAX_THRUSTERS],
    /// La poussée vectorielle de chaque propulseur (ADR-213 D5, A247, `SET_GIMBALS`) ; le défaut : l'axe ne bouge pas.
    gimbals: [Gimbal; MAX_THRUSTERS],
    /// Ce que chaque propulseur a d'un rotor (ADR-214 D5, `SET_ROTORS`) : cyclique, effet de sol, autorotation, courbe
    /// d'entrée ; le défaut n'ajoute rien.
    rotors: [Rotor; MAX_THRUSTERS],
    /// La poussée de chaque propulseur au dernier sous-pas, en newtons, signée.
    thrust: [f32; MAX_THRUSTERS],
    /// L'état de l'équilibre (ADR-215 D5) ; sans effet sans `balance` déclaré.
    balance: BalanceState,
    /// L'inclinaison de consigne et l'inclinaison lues au dernier sous-pas (ADR-215 D7).
    lean_target: f32,
    lean: f32,
    /// L'impulsion de couple du sous-pas sur le corps racine : l'équilibre et le poids du pilote (ADR-215 D3, D6).
    torque: Vec3,
    /// Ses chenilles (ADR-217, tranche 2) : leurs bandes suivent ses roues dans `drives`.
    tracks: Option<Box<tracks::Tracks>>,
    /// Les pattes montées (ADR-219), s'il en déclare.
    walker: Option<legs::Walker>,
    /// Le corps de chaque surface à incidence, et son rang parmi les surfaces de ce corps (ADR-214 D4), au rang de la
    /// surface dans la definition.
    surface_mounts: Vec<(RigidBodyHandle, usize)>,
    /// La commande que Java a posée pour chaque surface liée à une source (`SET_SURFACES`), dans [−1, 1].
    surface_commands: [f32; MAX_FOILS],
    /// Les facteurs d'instance `surface.<n>.lift` et `.drag` de chaque surface (CAP-96), posés par `SET_SURFACES`.
    surface_scales: [[f32; 2]; MAX_FOILS],
    /// Le braquage de chaque surface, en rad : un état (bloc d'état).
    deflections: [f32; MAX_FOILS],
    /// Le corps de chaque enveloppe et son rang parmi les enveloppes de ce corps (ADR-214 D7), au rang de l'enveloppe ;
    /// vide tant que [`PhysicsWorld::attach_envelopes`] ne les a pas montées.
    envelope_mounts: Vec<(RigidBodyHandle, usize)>,
    /// La commande du brûleur de chaque enveloppe, dans [0, 1], posée par `SET_ENVELOPES`.
    envelope_commands: [f32; MAX_ENVELOPES],
    /// Le volume effectif de chaque enveloppe, en m³ (`envelope.<n>.volume`, CAP-03), posé par `SET_ENVELOPES`.
    envelope_volumes: [f32; MAX_ENVELOPES],
    /// La température du gaz de chaque enveloppe, en K : un état (bloc d'état) pour l'air chaud, celle de l'air autour
    /// pour un gaz porteur.
    temperatures: [f32; MAX_ENVELOPES],
    /// La température du moteur (rang 0) et de chaque propulseur (rang `1 + n`), en K (ADR-214 D6) : un état (bloc
    /// d'état). 0 : pas encore posée, elle prend celle de l'air au premier sous-pas.
    thermal: [f32; MAX_THERMALS],
    /// Le temps, en s, que le véhicule a dormi depuis le dernier sous-pas simulé : son refroidissement se rattrape à
    /// son réveil (ADR-214 D6).
    thermal_idle: f32,
}

/// Une commande ou un niveau de propulseur borné : une valeur non finie compte pour zéro.
fn bounded_unit(value: f32) -> f32 {
    if value.is_finite() {
        value.clamp(-1.0, 1.0)
    } else {
        0.0
    }
}

/// Le moteur à combustion tourne : il existe, il a pris, et, prolongateur, sa réserve le demande (ADR-182 D3, D4).
fn combustion(desc: &VehicleDesc, engine: &EngineState, generating: bool) -> bool {
    desc.flags & vehicle_flags::NO_ENGINE == 0
        && engine.running()
        && (desc.generator.is_none() || generating)
}

/// R-1061, ADR-159 D5 : chaque essieu déclaré, deux roues de même `axle`, passe de la charge de la roue la moins
/// comprimée à la plus comprimée, dans les bornes de chacune. Une roue en l'air compte pour sa compression pendante et
/// ne reçoit rien ; un essieu d'une seule roue, ou sans anti-roulis, ne change rien.
fn transfer_anti_roll(vehicle: &mut Vehicle) {
    let desc = &vehicle.desc;
    for left in 0..vehicle.wheels.len() {
        let axle = desc.wheels[left].axle;
        if axle == NONE_U16 {
            continue;
        }
        let Some(right) = (left + 1..vehicle.wheels.len()).find(|&o| desc.wheels[o].axle == axle)
        else {
            continue;
        };
        let compressions = [
            vehicle.wheels[left].compression,
            vehicle.wheels[right].compression,
        ];
        for (index, own, other) in [
            (left, compressions[0], compressions[1]),
            (right, compressions[1], compressions[0]),
        ] {
            let suspension = &desc.wheels[index].suspension;
            let drive = &mut vehicle.drives[index];
            if !drive.grounded || suspension.anti_roll <= 0.0 {
                continue;
            }
            let mass_ref = vehicle.contacts[index].mass_ref;
            let force = suspension::anti_roll(suspension, mass_ref, own, other);
            drive.load = (drive.load + force).clamp(0.0, suspension.max_force);
        }
    }
}

/// ADR-215 D2 : l'adhérence latérale `µ` d'un véhicule, la moyenne de ses roues au sol au sous-pas précédent (matériau,
/// usure et mouillé compris) ; sans roue au sol, celle de ses pneus déclarés.
fn lateral_grip(vehicle: &Vehicle) -> f32 {
    let wheels = &vehicle.desc.wheels;
    let (sum, count) = vehicle
        .drives
        .iter()
        .zip(wheels)
        .zip(&vehicle.grounded)
        .filter(|(_, grounded)| **grounded)
        .fold((0.0, 0.0), |(s, n), ((drive, wheel), _)| {
            (s + drive.surface * wheel.mu_lat, n + 1.0)
        });
    if count > 0.0 {
        sum / count
    } else if wheels.is_empty() {
        0.0
    } else {
        wheels.iter().map(|wheel| wheel.mu_lat).sum::<f32>() / wheels.len() as f32
    }
}

/// La traînée d'un véhicule sur son corps racine (12.7) : la sienne, plus celle de chaque surface portante.
/// Le régime d'un moteur à la création, en rad/s : le ralenti s'il tourne ; zéro s'il attend son démarreur, s'il est
/// absent, ou si la transmission est directe.
fn starting_speed(desc: &VehicleDesc, engine: &EngineState) -> f32 {
    if desc.transmission.kind == transmission_kind::DIRECT
        || !engine.running()
        || desc.flags & vehicle_flags::NO_ENGINE != 0
    {
        0.0
    } else {
        desc.engine.idle_rpm / engine::RPM_PER_RAD_S
    }
}

/// La vitesse commune des roues motrices, pesée par leur part, en rad/s : ce que la sortie du pont entraîne. 0 sans elles.
fn wheel_carrier(vehicle: &Vehicle) -> f32 {
    vehicle.drives.iter().map(|d| d.share * d.spin).sum()
}

/// La vitesse que le sol rendrait au porte-satellites, en rad/s, si ses roues et ses bandes ne patinaient plus (R-2293). Une roue
/// en l'air garde la sienne.
fn grip_carrier(vehicle: &Vehicle) -> f32 {
    let wheels = &vehicle
        .tracks
        .as_ref()
        .map_or(&vehicle.desc, |tracks| tracks.drive_desc())
        .wheels;
    vehicle
        .drives
        .iter()
        .zip(wheels)
        .map(|(drive, wheel)| {
            let spin = if drive.grounded {
                (drive.ground_speed / wheel.radius).clamp(0.0, drive.spin.max(0.0))
            } else {
                drive.spin
            };
            drive.share * spin
        })
        .sum()
}

/// La vitesse de l'arbre des propulseurs, en rad/s (ADR-204 D3) : la sienne sans roue motrice, celle des roues motrices sinon.
fn shaft_speed(vehicle: &Vehicle) -> f32 {
    if vehicle.drives.iter().all(|drive| drive.share <= 0.0) {
        vehicle.shaft.speed
    } else {
        wheel_carrier(vehicle)
    }
}

/// La traînée centrale du véhicule, `Cd · A`. Aux schémas 1 à 17, la traînée propre de chaque surface s'y ajoute ; une
/// surface à incidence (ADR-214 D4) traîne en son point, et n'y compte pas.
fn vehicle_drag(desc: &VehicleDesc) -> f32 {
    let surfaces = if desc.foils.is_empty() {
        desc.surfaces
            .iter()
            .map(|surface| surface.cd * surface.area)
            .sum::<f32>()
    } else {
        0.0
    };
    desc.aero.drag_coefficient * desc.aero.frontal_area + surfaces
}

/// Le braquage visé d'une surface (ADR-214 D4) : sa commande — l'axe de l'entrée ou la source que Java a posée, fois le
/// gain — bornée à [−1, 1], fois le braquage maximal.
fn deflection_target(
    control: u8,
    gain: f32,
    input: &VehicleInput,
    commanded: f32,
    max: f32,
) -> f32 {
    let command = match control {
        foil_control::PITCH => input.pitch * gain,
        foil_control::ROLL => input.roll * gain,
        foil_control::YAW => input.yaw * gain,
        foil_control::COMMANDED => commanded * gain,
        _ => 0.0,
    };
    bounded_unit(command) * max
}

/// La correction de roulis d'un sous-pas (ADR-215 D3) : un couple autour du centre de masse de la racine et une force en
/// son centre, qui ensemble la font tourner autour de la ligne de ses contacts.
#[derive(Debug, Clone, Copy)]
struct Roll {
    /// Le couple, en N·m.
    torque: Vec3,
    /// La force, en N.
    force: Vec3,
    /// Le centre de masse de la racine, où la force s'applique.
    center: Vec3,
}

impl Vehicle {
    /// Le corps, le point et l'axe du propulseur `rank`, là où la tôle l'a mis (CAP-124) : son point de repos, plus le décalage que
    /// la déformation lui a donné (R-941). Les trois endroits qui lisent un propulseur passent par ici.
    fn thruster_mount(&self, rank: usize) -> (RigidBodyHandle, Vec3, Vec3) {
        let (carrier, point, axis) = self.thruster_mounts[rank];
        (
            carrier,
            point + FollowShift::at(&self.follow.thrusters, rank),
            axis,
        )
    }

    /// Translate ce que le véhicule garde en coordonnées locales du monde d'un tick à l'autre (rebasage de l'origine
    /// flottante, ADR-207 D2) : l'ancrage et le bout du rayon de chaque roue, que rapportent `vehicle_wheels` et
    /// l'overlay. Ses contacts et ses impulsions se refont à chaque sous-pas ; le reste est relatif à ses corps.
    pub(super) fn shift(&mut self, shift: Vec3) {
        for wheel in &mut self.wheels {
            wheel.anchor += shift;
            wheel.reach += shift;
        }
        if let Some(walker) = &mut self.walker {
            walker.shift(shift);
        }
    }

    /// Le point où la suspension d'une roue au sol pousse son corps : son contact pour un véhicule qui déclare son
    /// équilibre (ADR-215 D4), dont le moment en roulis ne doit pas dépendre de l'inclinaison ; son ancrage sinon, à
    /// l'identique d'avant lui.
    fn load_point(&self, index: usize) -> Vec3 {
        if self.desc.balance.is_some() {
            self.contacts[index].point
        } else {
            self.wheels[index].anchor
        }
    }

    /// L'escamotage d'une roue et sa position ; `None` pour une roue qui ne s'escamote pas.
    fn retract(&self, index: usize) -> Option<(Retract, f32)> {
        let spec = (*self.retracts.get(index)?)?;
        Some((spec, self.retractions[index].position))
    }

    /// Avance l'escamotage de chaque roue d'un sous-pas ; rend vrai si l'une d'elles a bougé. Une roue ne se range pas tant
    /// qu'une roue du véhicule touchait le sol au sous-pas précédent, sauf si sa definition le permet.
    fn fold_wheels(&mut self, dt: f32) -> bool {
        let held = self.wheels.iter().any(|wheel| wheel.on_ground);
        let mut moved = false;
        for (spec, state) in self.retracts.iter().zip(&mut self.retractions) {
            let Some(spec) = spec else { continue };
            let next = spec.advance(state.position, state.command, held, dt);
            moved |= next != state.position;
            state.position = next;
        }
        moved
    }

    /// L'assembly du véhicule.
    pub(super) fn assembly(&self) -> Handle {
        self.assembly
    }

    /// Passe le véhicule aux corps d'un autre monde (ADR-207 D1, migration) : chaque corps qu'il désigne prend celui que
    /// `map` lui donne. Le sol d'un contact qui n'a pas suivi est oublié : le contact se refait au sous-pas suivant.
    pub(super) fn remap(&mut self, map: &dyn Fn(RigidBodyHandle) -> Option<RigidBodyHandle>) {
        let keep = |handle: &mut RigidBodyHandle| {
            if let Some(mapped) = map(*handle) {
                *handle = mapped;
            }
        };
        self.bodies.iter_mut().for_each(keep);
        self.carriers.iter_mut().for_each(keep);
        for (body, _, _) in &mut self.impulses {
            keep(body);
        }
        for push in &mut self.pushes {
            keep(&mut push.ground);
            keep(&mut push.carrier.0);
        }
        for (body, _, _) in &mut self.thruster_mounts {
            keep(body);
        }
        for (body, _) in &mut self.surface_mounts {
            keep(body);
        }
        for (body, _) in &mut self.envelope_mounts {
            keep(body);
        }
        for contact in &mut self.contacts {
            contact.ground = contact.ground.and_then(map);
        }
        if let Some(tracks) = &mut self.tracks {
            tracks.remap(map);
        }
        if let Some(walker) = &mut self.walker {
            walker.remap(map);
        }
    }
}

impl PhysicsWorld {
    /// Fait d'une assembly un véhicule. `mounts` en donne une par roue de `desc`, dans son ordre ;
    /// `surfaces`, une par surface portante ; `thrusters`, une par propulseur (ADR-204 D3). Sa traînée et ses surfaces
    /// portantes entrent dans le profil aérodynamique de ses corps (12.7). Un véhicule peut n'avoir aucune roue.
    ///
    /// # Panics
    ///
    /// Si une monture désigne un corps hors de `bodies`, ou si `mounts` n'a pas une entrée par roue, ou `thrusters` une
    /// par propulseur.
    #[allow(clippy::too_many_arguments)]
    pub fn attach_vehicle(
        &mut self,
        assembly: Handle,
        bodies: &[BodyId],
        desc: VehicleDesc,
        mounts: &[WheelMount],
        surfaces: &[SurfaceMount],
        thrusters: &[ThrusterMount],
        groups: CollisionGroups,
    ) {
        assert_eq!(desc.wheels.len(), mounts.len(), "une monture par roue");
        assert_eq!(
            desc.thrusters.len(),
            thrusters.len(),
            "une monture par propulseur"
        );
        let count = desc.wheels.len();
        let carriers: Vec<RigidBodyHandle> = mounts
            .iter()
            .map(|mount| bodies[mount.body].handle())
            .collect();
        let sharing = carriers
            .iter()
            .map(|carrier| carriers.iter().filter(|other| *other == carrier).count() as f32)
            .collect();
        let reach = mounts
            .iter()
            .zip(&desc.wheels)
            .map(|(mount, wheel)| {
                mount.center.length()
                    + wheel.suspension.rest_length
                    + suspension::ray_length(&wheel.suspension, wheel.radius)
            })
            .fold(0.0, f32::max);
        let gravity = self.config.gravity.length();
        let settled: Vec<f32> = desc
            .wheels
            .iter()
            .map(|wheel| {
                if wheel.suspension.stiffness > 0.0 {
                    (gravity / wheel.suspension.stiffness).min(1.0)
                } else {
                    0.0
                }
            })
            .collect();
        let anchor_heights = desc
            .wheels
            .iter()
            .zip(&settled)
            .map(|(wheel, settled)| {
                wheel.suspension.rest_length - settled * wheel.suspension.max_travel
            })
            .collect();
        // D7 : une roue est à l'avant si elle est devant (-Z) le centre de masse de son corps.
        let front: Vec<bool> = mounts
            .iter()
            .map(|mount| {
                let com = self
                    .inner
                    .bodies
                    .get(bodies[mount.body].handle())
                    .map_or(Vec3::ZERO, |body| {
                        body.mass_properties().local_mprops.local_com
                    });
                mount.center.z < com.z
            })
            .collect();
        let positions: Vec<[f32; 2]> = mounts
            .iter()
            .map(|mount| [mount.center.x, mount.center.z])
            .collect();
        let steered: Vec<bool> = desc
            .wheels
            .iter()
            .map(|wheel| wheel.flags & wheel_flags::STEERED != 0)
            .collect();
        let geometry = Geometry::new(&positions, &steered);
        let lateral = positions.iter().map(|p| p[0] - geometry.center_x).collect();
        let powered = desc.flags & vehicle_flags::POWERTRAIN != 0;
        let driven: Vec<bool> = desc
            .wheels
            .iter()
            .map(|wheel| powered && wheel.flags & wheel_flags::DRIVEN != 0)
            .collect();
        let mut shares = vec![0.0; count];
        differential::shares(&desc.differential, &driven, &front, &mut shares);
        let mut couplings = vec![NONE_U16; count];
        differential::groups(&desc.wheels, &driven, &front, &mut couplings);
        // Les roues d'un même corps partagent son mouvement au micro-pas : chacune y est rangée sous
        // la première d'entre elles.
        let drives = shares
            .iter()
            .zip(&couplings)
            .zip(&carriers)
            .map(|((share, group), carrier)| WheelDrive {
                share: *share,
                group: *group,
                carrier: carriers
                    .iter()
                    .position(|first| first == carrier)
                    .and_then(|rank| u16::try_from(rank).ok())
                    .unwrap_or(0),
                ..WheelDrive::default()
            })
            .collect();
        let fronts = front.iter().filter(|f| **f).count() as f32;
        let engine = EngineState::new(desc.engine.starter_time);
        let engine_speed = starting_speed(&desc, &engine);
        let (surface_mounts, surface_slots) = self.attach_aero(assembly, bodies, &desc, surfaces);
        let wheels = vec![WheelState::default(); count];
        self.vehicles.push(Vehicle {
            assembly,
            bodies: bodies.iter().map(|id| id.handle()).collect(),
            carriers,
            centers: mounts.iter().map(|mount| mount.center).collect(),
            follow: FollowShift::default(),
            surface_slots,
            anchor_heights,
            settled,
            sharing,
            groups,
            reach,
            extended_reach: reach,
            retracts: Vec::new(),
            retractions: vec![Retraction::default(); count],
            impulses: Vec::with_capacity(count * 4),
            pushes: Vec::new(),
            supports: Vec::new(),
            wheels,
            input: VehicleInput::NONE,
            driver: false,
            engine_speed,
            engine,
            energy: EnergyState::full(&desc.energy),
            wet: 0.0,
            gearbox: Gearbox::new(&desc),
            steering: Steering::default(),
            geometry,
            front,
            lateral,
            axle_counts: [fronts, count as f32 - fronts],
            drives,
            contacts: vec![Contact::default(); count],
            grounded: vec![false; count],
            traction_slip: 0.0,
            load: 0.0,
            motor_rpm: [0.0; MAX_MOTORS],
            motor_power: [0.0; MAX_MOTORS],
            generating: false,
            thruster_mounts: thrusters
                .iter()
                .map(|mount| (bodies[mount.body].handle(), mount.point, mount.axis))
                .collect(),
            thruster_commands: [0.0; MAX_THRUSTERS],
            thruster_levels: [0.0; MAX_THRUSTERS],
            shaft: Shaft::default(),
            propellers: [Propeller::default(); MAX_THRUSTERS],
            gimbals: [Gimbal::default(); MAX_THRUSTERS],
            rotors: [Rotor::default(); MAX_THRUSTERS],
            thrust: [0.0; MAX_THRUSTERS],
            balance: BalanceState::default(),
            lean_target: 0.0,
            lean: 0.0,
            torque: Vec3::ZERO,
            tracks: None,
            walker: None,
            surface_mounts,
            surface_commands: [0.0; MAX_FOILS],
            surface_scales: [[1.0; 2]; MAX_FOILS],
            deflections: [0.0; MAX_FOILS],
            envelope_mounts: Vec::new(),
            envelope_commands: [0.0; MAX_ENVELOPES],
            envelope_volumes: [0.0; MAX_ENVELOPES],
            temperatures: [0.0; MAX_ENVELOPES],
            thermal: [0.0; MAX_THERMALS],
            thermal_idle: 0.0,
            base: desc.clone(),
            desc,
        });
    }

    /// Pose l'hélice de chaque propulseur d'un véhicule (ADR-213 D4, `SET_PROPELLERS`) : son milieu, son diamètre, sa
    /// vitesse d'avance, son couple de réaction, l'inertie de son arbre. La liste remplace la précédente : un propulseur
    /// qu'elle ne nomme pas revient au comportement d'ADR-204. L'inertie de l'arbre sans roue est la somme de celles que
    /// ses propulseurs d'arbre déclarent, sinon [`thruster::SHAFT_INERTIA`]. Une entrée à rang inconnu ou que
    /// [`Propeller::is_valid`] refuse est ignorée et comptée. `None` si l'assembly n'est pas un véhicule ; sinon le nombre
    /// de refus.
    pub fn set_propellers(
        &mut self,
        assembly: Handle,
        propellers: &[(u16, Propeller)],
    ) -> Option<u32> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let count = vehicle.desc.thrusters.len();
        let mut posed = [Propeller::default(); MAX_THRUSTERS];
        let mut refused = 0;
        for (rank, propeller) in propellers {
            let rank = usize::from(*rank);
            if rank < count && propeller.is_valid() {
                posed[rank] = *propeller;
            } else {
                refused += 1;
            }
        }
        let declared: f32 = vehicle
            .desc
            .thrusters
            .iter()
            .zip(&posed)
            .filter(|(spec, _)| spec.drive == thruster_drive::SHAFT)
            .map(|(_, propeller)| propeller.inertia)
            .sum();
        vehicle.shaft.inertia = if declared > 0.0 {
            declared
        } else {
            thruster::SHAFT_INERTIA
        };
        if vehicle.propellers != posed {
            vehicle.propellers = posed;
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(refused)
    }

    /// Pose la poussée vectorielle de chaque propulseur d'un véhicule (ADR-213 D5, A247, `SET_GIMBALS`) : l'entrée qui
    /// le braque, l'axe autour duquel sa poussée tourne, le gain et l'angle maximal. La liste remplace la précédente :
    /// un propulseur qu'elle ne nomme pas garde son axe. Une entrée à rang inconnu ou que [`Gimbal::is_valid`] refuse
    /// est ignorée et comptée. `None` si l'assembly n'est pas un véhicule ; sinon le nombre de refus.
    pub fn set_gimbals(&mut self, assembly: Handle, gimbals: &[(u16, Gimbal)]) -> Option<u32> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let count = vehicle.desc.thrusters.len();
        let mut posed = [Gimbal::default(); MAX_THRUSTERS];
        let mut refused = 0;
        for (rank, gimbal) in gimbals {
            let rank = usize::from(*rank);
            if rank < count && gimbal.is_valid() {
                posed[rank] = *gimbal;
            } else {
                refused += 1;
            }
        }
        if vehicle.gimbals != posed {
            vehicle.gimbals = posed;
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(refused)
    }

    /// Pose l'escamotage des roues d'un véhicule (CAP-100, ADR-228, `SET_WHEEL_RETRACTS`). La liste remplace la précédente :
    /// une roue qu'elle ne nomme pas ne s'escamote pas. Une entrée à rang inconnu ou que [`Retract::is_valid`] refuse est
    /// ignorée et comptée. Un changement qui déplace une roue ou va en déplacer une réveille le véhicule ; un corps relu
    /// endormi, toutes roues sorties, le reste (ADR-153 D4). `None` si l'assembly n'est pas un véhicule ; sinon le nombre de
    /// refus.
    pub fn set_wheel_retracts(
        &mut self,
        assembly: Handle,
        retracts: &[(u16, Retract)],
    ) -> Option<u32> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let mut posed = vec![None; vehicle.wheels.len()];
        let mut refused = 0;
        for (rank, retract) in retracts {
            match posed.get_mut(usize::from(*rank)) {
                Some(slot) if retract.is_valid() => *slot = Some(*retract),
                _ => refused += 1,
            }
        }
        if posed.iter().all(Option::is_none) {
            posed.clear();
        }
        if vehicle.retracts != posed {
            // Une roue rangée peut porter plus loin du corps que sortie : une tuile qui change là doit réveiller le véhicule.
            vehicle.reach = posed
                .iter()
                .zip(&vehicle.centers)
                .zip(&vehicle.desc.wheels)
                .filter_map(|((spec, center), wheel)| {
                    let spec: &Retract = spec.as_ref()?;
                    Some(
                        spec.reach(*center)
                            + wheel.suspension.rest_length
                            + suspension::ray_length(&wheel.suspension, wheel.radius),
                    )
                })
                .fold(vehicle.extended_reach, f32::max);
            vehicle.retracts = posed;
            let extended = Retraction::default();
            if vehicle.retractions.iter().any(|state| *state != extended) {
                let woken = vehicle.bodies.clone();
                self.wake_vehicle_bodies(&woken);
            }
        }
        Some(refused)
    }

    /// Pose la commande de l'escamotage de chaque roue d'un véhicule (CAP-100, ADR-228, `SET_RETRACTIONS`), dans l'ordre de sa
    /// definition, et sa position quand elle est finie : ce qu'une sauvegarde gardait. Bornées à [0, 1], une commande non
    /// finie comptant pour zéro. Un changement réveille le véhicule si une roue n'est pas où sa commande la veut ; des roues
    /// relues là où elles étaient le laissent endormi. `None`, sans rien changer, si l'assembly n'est pas un véhicule ou si
    /// la liste n'a pas une entrée par roue.
    pub fn set_retractions(&mut self, assembly: Handle, entries: &[Retraction]) -> Option<()> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        if entries.len() != vehicle.retractions.len() {
            return None;
        }
        let mut changed = false;
        for (state, entry) in vehicle.retractions.iter_mut().zip(entries) {
            let position = if entry.position.is_finite() {
                entry.position
            } else {
                state.position
            };
            let next = Retraction {
                position,
                command: entry.command,
            }
            .bounded();
            changed |= *state != next && next.command != next.position;
            *state = next;
        }
        if changed {
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(())
    }

    /// L'escamotage de chaque roue d'un véhicule, dans l'ordre de sa definition ; `None` si l'assembly n'en est pas un.
    #[must_use]
    pub fn wheel_retractions(&self, assembly: Handle) -> Option<&[Retraction]> {
        self.vehicle(assembly)
            .map(|vehicle| vehicle.retractions.as_slice())
    }

    /// Pose le rotor de chaque propulseur d'un véhicule (ADR-214 D5, `SET_ROTORS`) : son cyclique (inclinaison maximale,
    /// gains, commandes lues à une source), son effet de sol, son autorotation et sa courbe d'entrée. La liste remplace la
    /// précédente : un propulseur qu'elle ne nomme pas revient sans rotor. Une entrée à rang inconnu ou que
    /// [`Rotor::is_valid`] refuse est ignorée et comptée. Un changement réveille le véhicule. `None` si l'assembly n'est
    /// pas un véhicule ; sinon le nombre de refus.
    pub fn set_rotors(&mut self, assembly: Handle, rotors: &[(u16, Rotor)]) -> Option<u32> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let count = vehicle.desc.thrusters.len();
        let mut posed = [Rotor::default(); MAX_THRUSTERS];
        let mut refused = 0;
        for (rank, rotor) in rotors {
            let rank = usize::from(*rank);
            if rank < count && rotor.is_valid() {
                posed[rank] = *rotor;
            } else {
                refused += 1;
            }
        }
        if vehicle.rotors != posed {
            vehicle.rotors = posed;
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(refused)
    }

    /// Pose la commande et les facteurs d'instance de chaque surface à incidence d'un véhicule (ADR-214 D4, CAP-96),
    /// dans l'ordre de sa definition : la commande ne vaut que pour celles que leur definition lie à une source, et tient
    /// jusqu'au prochain appel ; les facteurs `lift` et `drag` multiplient sa portance et sa traînée. Une commande non
    /// finie compte pour zéro, hors de [−1, 1] y est ramenée ; un facteur non fini ou hors de [0, 4] y est ramené (1
    /// pour un non-fini). Un changement réveille le véhicule. Rend `None` si l'assembly n'est pas un véhicule, ou si
    /// la liste n'a pas une entrée par surface à incidence.
    pub fn set_surfaces(&mut self, assembly: Handle, entries: &[[f32; 3]]) -> Option<()> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        if entries.len() != vehicle.desc.foils.len() {
            return None;
        }
        let scale = |value: f32| {
            if value.is_finite() {
                value.clamp(0.0, 4.0)
            } else {
                1.0
            }
        };
        let mut changed = false;
        for (rank, entry) in entries.iter().enumerate() {
            let command = bounded_unit(entry[0]);
            let scales = [scale(entry[1]), scale(entry[2])];
            changed |=
                vehicle.surface_commands[rank] != command || vehicle.surface_scales[rank] != scales;
            vehicle.surface_commands[rank] = command;
            vehicle.surface_scales[rank] = scales;
        }
        if changed {
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(())
    }

    /// Monte les enveloppes plus légères que l'air d'un véhicule (ADR-214 D7, CAP-63) : `mounts` en donne une par
    /// enveloppe de sa definition, dans son ordre. Chacune entre au profil aérodynamique du corps qui la porte, à son
    /// volume déclaré, son gaz à la température de l'air qui l'entoure. Rend `None`, sans rien changer, si l'assembly
    /// n'est pas un véhicule ou si `mounts` n'a pas une entrée par enveloppe.
    ///
    /// # Panics
    ///
    /// Si une monture désigne un corps hors de `bodies`.
    pub fn attach_envelopes(
        &mut self,
        assembly: Handle,
        bodies: &[BodyId],
        mounts: &[EnvelopeMount],
    ) -> Option<()> {
        let rank = self
            .vehicles
            .iter()
            .position(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let descs = self.vehicles[rank].desc.envelopes.clone();
        if descs.len() != mounts.len() {
            return None;
        }
        let field = self.air_field();
        let mut temperatures = [0.0; MAX_ENVELOPES];
        let mut placed = vec![(RigidBodyHandle::invalid(), 0); descs.len()];
        let mut by_body: Vec<(BodyId, Vec<Envelope>)> = Vec::new();
        for (index, (mount, desc)) in mounts.iter().zip(&descs).enumerate() {
            let body = bodies[mount.body];
            let point = self
                .inner
                .bodies
                .get(body.handle())
                .map_or(mount.point, |rigid| {
                    let pose = rigid.position();
                    pose.translation + pose.rotation * mount.point
                });
            let temperature = field.sample(point).air_temperature;
            temperatures[index] = temperature;
            let slot = match by_body.iter().position(|(id, _)| *id == body) {
                Some(slot) => slot,
                None => {
                    by_body.push((body, Vec::new()));
                    by_body.len() - 1
                }
            };
            placed[index] = (body.handle(), by_body[slot].1.len());
            by_body[slot].1.push(Envelope {
                local_point: mount.point,
                volume: desc.volume,
                gas_density: (desc.kind == envelope_kind::GAS).then_some(desc.gas_density),
                temperature,
                reading: EnvelopeReading::default(),
            });
        }
        for (body, envelopes) in by_body {
            self.set_body_envelopes(body, envelopes);
        }
        let vehicle = &mut self.vehicles[rank];
        vehicle.envelope_mounts = placed;
        vehicle.temperatures = temperatures;
        vehicle.envelope_commands = [0.0; MAX_ENVELOPES];
        for (volume, desc) in vehicle.envelope_volumes.iter_mut().zip(&descs) {
            *volume = desc.volume;
        }
        Some(())
    }

    /// Pose la commande du brûleur et le volume de chaque enveloppe d'un véhicule (ADR-214 D7, CAP-03), dans l'ordre de
    /// sa definition : la commande ne vaut que pour l'air chaud, et tient jusqu'au prochain appel. Une commande non finie
    /// compte pour zéro, hors de [0, 1] y est ramenée ; un volume non fini compte pour celui de la definition, hors de
    /// [0, 10⁶] y est ramené. Un changement réveille le véhicule. Rend `None` si l'assembly n'est pas un véhicule, ou si la
    /// liste n'a pas une entrée par enveloppe montée.
    pub fn set_envelopes(&mut self, assembly: Handle, entries: &[[f32; 2]]) -> Option<()> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        if entries.len() != vehicle.envelope_mounts.len() {
            return None;
        }
        let mut changed = false;
        for (rank, (entry, desc)) in entries.iter().zip(&vehicle.desc.envelopes).enumerate() {
            let command = if entry[0].is_finite() {
                entry[0].clamp(0.0, 1.0)
            } else {
                0.0
            };
            let volume = if entry[1].is_finite() {
                entry[1].clamp(0.0, MAX_ENVELOPE_VOLUME)
            } else {
                desc.volume
            };
            changed |= vehicle.envelope_commands[rank] != command
                || vehicle.envelope_volumes[rank] != volume;
            vehicle.envelope_commands[rank] = command;
            vehicle.envelope_volumes[rank] = volume;
        }
        if changed {
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(())
    }

    /// Mène la température du moteur et des propulseurs d'un véhicule sur `dt` (ADR-214 D6) : elle monte selon la charge
    /// du sous-pas précédent, revient vers l'air du corps racine en `cooling` s (plus vite quand l'air circule), et se
    /// borne à `[0 ; 10⁴]` K. Une température non posée prend celle de l'air ; celle d'un véhicule qui a dormi se
    /// rattrape d'abord : il a refroidi pendant son sommeil, sans charge.
    fn step_thermals(&mut self, vehicle: &mut Vehicle, dt: f32) {
        let Some(root) = vehicle
            .bodies
            .first()
            .and_then(|handle| self.inner.bodies.get(*handle))
        else {
            return;
        };
        let point = root.mass_properties().world_com;
        let sample = self.air_field().sample(point);
        let airspeed = (root.velocity_at_point(point) - sample.wind).length();
        let idle = std::mem::take(&mut vehicle.thermal_idle);
        let combustion = combustion(&vehicle.desc, &vehicle.engine, vehicle.generating);
        for thermal_desc in &vehicle.desc.thermals {
            let slot = thermal_desc.slot();
            let mut temperature = vehicle.thermal[slot];
            if temperature.partial_cmp(&0.0) != Some(std::cmp::Ordering::Greater) {
                temperature = sample.air_temperature;
            } else if idle > 0.0 {
                let retained = crate::forces::det_exp(-idle / thermal::cooling_time(thermal_desc));
                temperature = thermal::relax(temperature, sample.air_temperature, retained);
            }
            let (load, heating) = if thermal_desc.target == thermal_target::ENGINE {
                (vehicle.load, combustion)
            } else {
                let rank = usize::from(thermal_desc.rank);
                let max = vehicle.desc.thrusters[rank].max_thrust;
                (vehicle.thrust[rank].abs() / max, true)
            };
            vehicle.thermal[slot] = thermal::step(
                thermal_desc,
                temperature,
                load,
                heating,
                sample.air_temperature,
                airspeed,
                dt,
            );
        }
    }

    /// Mène la température de chaque enveloppe à air chaud d'un véhicule sur `dt` (ADR-214 D7) : elle monte de `heat`
    /// fois la commande du brûleur, revient vers l'air qui l'entoure en `cooling` s, et ne passe pas sa température
    /// maximale ; celle d'un gaz porteur est celle de l'air. Pose la température et le volume au profil que la loi lit.
    /// Rend vrai si un brûleur chauffe, si un air chaud n'a pas rejoint la température de l'air, ou si ses enveloppes
    /// portent un véhicule qui ne touche rien : `rapier` endormirait un ballon au sommet d'une oscillation, là où sa
    /// vitesse s'annule, et la poussée, qui ne réveille pas, l'y laisserait suspendu loin de son équilibre.
    fn heat_envelopes(&mut self, vehicle: &mut Vehicle, dt: f32) -> bool {
        /// Un air chaud à moins de cet écart de l'air qui l'entoure, brûleur éteint, l'a rejoint : la relaxation n'y
        /// arrive qu'à l'infini, et le véhicule ne s'endormirait jamais.
        const SETTLED: f32 = 1.0e-3;
        let mut busy = false;
        {
            let field = self.air_field();
            for (rank, &(body, _)) in vehicle.envelope_mounts.iter().enumerate() {
                let Some(rigid) = self.inner.bodies.get(body) else {
                    continue;
                };
                let desc = &vehicle.desc.envelopes[rank];
                let point = {
                    let pose = rigid.position();
                    let (_, index) = vehicle.envelope_mounts[rank];
                    let local = self
                        .aero
                        .get(&BodyId::from_handle(body))
                        .and_then(|profile| profile.envelopes.get(index))
                        .map_or(Vec3::ZERO, |envelope| envelope.local_point);
                    pose.translation + pose.rotation * local
                };
                let air = field.sample(point).air_temperature;
                if desc.kind == envelope_kind::HOT_AIR {
                    let command = vehicle.envelope_commands[rank];
                    let mut next = crate::forces::heat_envelope(
                        vehicle.temperatures[rank],
                        air,
                        command,
                        desc.heat,
                        desc.cooling,
                        desc.max_temperature,
                        dt,
                    );
                    if command == 0.0 && (next - air).abs() <= SETTLED {
                        next = air;
                    }
                    vehicle.temperatures[rank] = next;
                    busy |= command > 0.0 || next != air;
                } else {
                    vehicle.temperatures[rank] = air;
                }
            }
        }
        self.pose_envelopes(vehicle);
        busy || self.floating(vehicle)
    }

    /// Vrai si les enveloppes d'un véhicule portent (poussée totale positive) et qu'aucun collider de ses corps n'a de
    /// contact actif : il flotte en l'air.
    fn floating(&self, vehicle: &Vehicle) -> bool {
        let lift: f32 = vehicle
            .envelope_mounts
            .iter()
            .filter_map(|&(body, index)| {
                self.aero
                    .get(&BodyId::from_handle(body))
                    .and_then(|profile| profile.envelopes.get(index))
                    .map(|envelope| envelope.reading.lift)
            })
            .sum();
        lift > 0.0
            && !vehicle.bodies.iter().any(|&handle| {
                self.inner.bodies.get(handle).is_some_and(|body| {
                    body.colliders().iter().any(|&collider| {
                        self.inner
                            .contact_pairs_with(collider)
                            .any(rapier3d::prelude::ContactPair::has_any_active_contact)
                    })
                })
            })
    }

    /// Pose la température et le volume effectif de chaque enveloppe d'un véhicule au profil que la loi lit.
    fn pose_envelopes(&mut self, vehicle: &Vehicle) {
        for (rank, &(body, index)) in vehicle.envelope_mounts.iter().enumerate() {
            if let Some(envelope) = self
                .aero
                .get_mut(&BodyId::from_handle(body))
                .and_then(|profile| profile.envelopes.get_mut(index))
            {
                envelope.temperature = vehicle.temperatures[rank];
                envelope.volume = vehicle.envelope_volumes[rank];
            }
        }
    }

    /// Mène le braquage de chaque surface à incidence d'un véhicule vers sa commande, au plus à sa vitesse, sur `dt`, et
    /// le pose, avec ses facteurs d'instance, au profil de la surface que la loi lit (ADR-214 D4). Rend vrai si une
    /// surface n'a pas fini de se braquer.
    fn steer_surfaces(&mut self, vehicle: &mut Vehicle, dt: f32) -> bool {
        let mut moving = false;
        for (rank, foil) in vehicle.desc.foils.iter().enumerate() {
            let target = deflection_target(
                foil.control,
                foil.gain,
                &vehicle.input,
                vehicle.surface_commands[rank],
                foil.max_deflection,
            );
            let current = vehicle.deflections[rank];
            let step = foil.rate * dt;
            let next = current + (target - current).clamp(-step, step);
            vehicle.deflections[rank] = next;
            moving |= next != target;
            let (body, index) = vehicle.surface_mounts[rank];
            if let Some(surface) = self
                .aero
                .get_mut(&BodyId::from_handle(body))
                .and_then(|profile| profile.lift_surfaces.get_mut(index))
            {
                if let Some(state) = surface.foil.as_mut() {
                    state.deflection = next;
                    state.lift_scale = vehicle.surface_scales[rank][0];
                    state.drag_scale = vehicle.surface_scales[rank][1];
                }
            }
        }
        moving
    }

    /// Pose la commande de chaque propulseur d'un véhicule (ADR-204 D3), dans l'ordre de sa definition : seuls ceux qu'elle
    /// lie à une source la lisent, et elle vaut jusqu'au prochain appel. Avec `levels`, chaque propulseur direct est aussi
    /// posé à ce niveau, signé, avant le pas suivant (D8). Une valeur non finie compte pour zéro, une valeur hors de
    /// [-1, 1] y est ramenée. Une commande lue ou un niveau non nul réveille le véhicule. Rend `None` si l'assembly n'est
    /// pas un véhicule, ou si une liste n'a pas autant de valeurs que de propulseurs.
    pub fn set_thrusters(
        &mut self,
        assembly: Handle,
        commands: &[f32],
        levels: Option<&[f32]>,
    ) -> Option<()> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let count = vehicle.desc.thrusters.len();
        if commands.len() != count || levels.is_some_and(|levels| levels.len() != count) {
            return None;
        }
        let mut wake = false;
        for (rank, spec) in vehicle.desc.thrusters.iter().enumerate() {
            let command = bounded_unit(commands[rank]);
            vehicle.thruster_commands[rank] = command;
            wake |= spec.flags & thruster_flags::COMMANDED != 0 && command != 0.0;
            if let Some(levels) = levels {
                if spec.drive == thruster_drive::DIRECT {
                    let level = bounded_unit(levels[rank]);
                    vehicle.thruster_levels[rank] = level;
                    wake |= level != 0.0;
                }
            }
        }
        if wake {
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(())
    }

    /// Pose le couple de chaque roue d'un véhicule (R-1082, ADR-167 D9), dans l'ordre de sa definition : il s'ajoute à
    /// celui du motopropulseur au sous-pas suivant, et vaut jusqu'au prochain appel. Une liste vide n'en pose aucun ;
    /// un couple non fini compte pour zéro. Un couple non nul réveille le véhicule. Rend `None` si l'assembly n'est pas
    /// un véhicule, ou si la liste n'a pas autant de couples que de roues.
    pub fn set_wheel_torques(&mut self, assembly: Handle, torques: &[f32]) -> Option<()> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let wheels = vehicle.wheels.len();
        if !torques.is_empty() && torques.len() != wheels {
            return None;
        }
        for (rank, drive) in vehicle.drives.iter_mut().take(wheels).enumerate() {
            let torque = torques.get(rank).copied().unwrap_or(0.0);
            drive.torque = if torque.is_finite() { torque } else { 0.0 };
        }
        if vehicle.drives.iter().any(|drive| drive.torque != 0.0) {
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(())
    }

    /// Règle les paramètres d'un véhicule (ADR-167 D6) : sa description effective se dérive de nouveau de sa base,
    /// sa traînée se reverse à son corps racine, et il est réveillé. Le véhicule n'est pas replacé : le réglage agit au
    /// sous-pas suivant, comme une force. Rend `None` si l'assembly n'est pas un véhicule.
    pub fn set_vehicle_tuning(&mut self, assembly: Handle, tuning: &Tuning) -> Option<()> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        vehicle.desc = tuning.apply(&vehicle.base);
        if let Some(tracks) = &mut vehicle.tracks {
            tracks.retune(&vehicle.desc);
        }
        let drag = vehicle_drag(&vehicle.desc) * vehicle.follow.drag_scale;
        let bodies = vehicle.bodies.clone();
        if let Some(&root) = bodies.first() {
            self.set_drag(BodyId::from_handle(root), drag, 1.0);
        }
        self.wake_vehicle_bodies(&bodies);
        Some(())
    }

    /// CAP-124 : pose ce que la déformation a fait de ce qui est monté sur la tôle d'un véhicule : l'ancrage de ses roues, le
    /// point de ses propulseurs et de ses surfaces portantes, ses roues grippées et sa traînée (R-1053, R-1100). Le réglage
    /// agit au sous-pas suivant ; il ne réveille rien : c'est l'impact qui a réveillé le véhicule. Rend `None` si
    /// l'assembly n'est pas un véhicule, vrai si quelque chose a changé.
    pub fn set_vehicle_follow(&mut self, assembly: Handle, shift: &FollowShift) -> Option<bool> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        let mut shift = shift.clone();
        if !(shift.drag_scale.is_finite() && shift.drag_scale >= 1.0) {
            shift.drag_scale = 1.0;
        }
        if vehicle.follow == shift {
            return Some(false);
        }
        let base_drag = vehicle_drag(&vehicle.desc);
        let drag_changed = vehicle.follow.drag_scale != shift.drag_scale;
        let slots = vehicle.surface_slots.clone();
        let root = vehicle.bodies.first().copied();
        let scale = shift.drag_scale;
        let surfaces = shift.surfaces.clone();
        vehicle.follow = shift;
        for (rank, (body, index, rest)) in slots.iter().enumerate() {
            let moved = *rest + FollowShift::at(&surfaces, rank);
            if let Some(surface) = self
                .aero
                .get_mut(&BodyId::from_handle(*body))
                .and_then(|profile| profile.lift_surfaces.get_mut(*index))
            {
                surface.local_point = moved;
            }
        }
        if drag_changed && base_drag > 0.0 {
            if let Some(root) = root {
                self.set_drag(BodyId::from_handle(root), base_drag * scale, 1.0);
            }
        }
        Some(true)
    }

    /// Le déplacement que la tôle a imposé à l'ancrage de chaque roue d'un véhicule, et les roues grippées ; ce que Java lit
    /// pour montrer la roue où elle est (CAP-124). `None` si l'assembly n'est pas un véhicule.
    #[must_use]
    pub fn vehicle_follow(&self, assembly: Handle) -> Option<&FollowShift> {
        self.vehicles
            .iter()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
            .map(|vehicle| &vehicle.follow)
    }

    /// 12.7 : la traînée du véhicule sur son corps racine, ses surfaces portantes sur leurs corps ; aux schémas 1 à 17,
    /// la traînée propre de chaque surface s'ajoute à celle du véhicule. Une surface à incidence (ADR-214 D4) reçoit son
    /// profil ; rend, pour chacune, le corps qui la porte et son rang parmi les surfaces de ce corps.
    fn attach_aero(
        &mut self,
        assembly: Handle,
        bodies: &[BodyId],
        desc: &VehicleDesc,
        surfaces: &[SurfaceMount],
    ) -> (Vec<(RigidBodyHandle, usize)>, SurfaceSlots) {
        let drag = vehicle_drag(desc);
        if let Some(&root) = bodies.first() {
            if drag > 0.0 {
                self.set_drag(root, drag, 1.0);
                // ADR-214 D8 : un véhicule qui traîne laisse un sillage, celui que sa definition déclare ou, sans, celui des
                // valeurs par défaut tirées de l'emprise de son corps racine.
                let extents = self
                    .inner
                    .bodies
                    .get(root.handle())
                    .and_then(|body| self.body_bounds(body))
                    .map_or(Vec3::ZERO, |bounds| {
                        Vec3::from_array(bounds.max) - Vec3::from_array(bounds.min)
                    });
                if let Some(profile) = self.aero.get_mut(&root) {
                    profile.wake = Some(super::wake::Wake::resolve(desc.wake.as_ref(), extents));
                }
            }
        }
        let mut foil_mounts = vec![(RigidBodyHandle::invalid(), 0); desc.foils.len()];
        let mut slots = vec![(RigidBodyHandle::invalid(), 0, Vec3::ZERO); surfaces.len()];
        for (rank, body) in bodies.iter().enumerate() {
            let mut lifts = Vec::new();
            for (index, (mount, surface)) in surfaces.iter().zip(&desc.surfaces).enumerate() {
                if mount.body != rank {
                    continue;
                }
                let foil = desc.foils.get(index).map(|foil| {
                    foil_mounts[index] = (body.handle(), lifts.len());
                    Foil {
                        local_chord: mount.chord,
                        table: foil.table.clone(),
                        stall_low: foil.stall_low,
                        stall_high: foil.stall_high,
                        effectiveness: foil.effectiveness,
                        deflection: 0.0,
                        lift_scale: 1.0,
                        drag_scale: 1.0,
                        rank: u16::try_from(index).unwrap_or(u16::MAX),
                    }
                });
                slots[index] = (body.handle(), lifts.len(), mount.point);
                lifts.push(LiftSurface {
                    local_point: mount.point,
                    local_normal: mount.normal,
                    area: surface.area,
                    lift_coefficient: surface.cl,
                    foil,
                    reading: FoilReading::default(),
                });
            }
            if !lifts.is_empty() {
                self.set_lift_surfaces(*body, lifts);
            }
            // ADR-214 D8 : un corps ne subit pas le sillage de sa propre assembly.
            if let Some(profile) = self.aero.get_mut(body) {
                profile.group = Some(handle_key(assembly));
            }
        }
        (foil_mounts, slots)
    }

    /// L'entrée que le conducteur donne à un véhicule, et si le siège `driver` est occupé (ADR-218 D6, la traction des
    /// bogies) ; `None` si l'assembly n'est pas un véhicule.
    pub(super) fn drive_input(&self, assembly: Handle) -> Option<(VehicleInput, bool)> {
        self.vehicles
            .iter()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
            .map(|vehicle| (vehicle.input, vehicle.driver))
    }

    /// Pose l'entrée du siège `driver` d'un véhicule (ADR-159 D8, étape 1). Elle est bornée de nouveau
    /// (R-1110) ; une entrée qui fait bouger le véhicule le réveille, la seule présence du conducteur
    /// non, sauf quand il monte sur un véhicule tombé (ADR-215 D5). Rend `None` si l'assembly n'est pas un véhicule, sinon vrai si une valeur n'était pas
    /// finie.
    pub fn set_vehicle_input(
        &mut self,
        assembly: Handle,
        input: &VehicleInput,
        driver: bool,
    ) -> Option<bool> {
        let (clean, non_finite) = input.sanitized();
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        // Le contact change : un véhicule garé, endormi, doit voir son moteur démarrer ou s'arrêter (ADR-176 D1).
        // L'autorisation d'un moteur électrique, elle, ne réveille rien : il faut l'accélérateur.
        let ignition_changed =
            (clean.native_flags ^ vehicle.input.native_flags) & native_input_flags::IGNITION != 0
                && vehicle.desc.engine.starter_time > 0.0;
        // ADR-215 D5 : un conducteur qui monte sur un véhicule tombé, endormi couché, le réveille pour le relever.
        let righting = driver && !vehicle.driver && vehicle.balance.fallen;
        vehicle.input = clean;
        vehicle.driver = driver;
        if (driver && clean.moves()) || ignition_changed || righting {
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(non_finite)
    }

    /// Rend tournant le moteur d'un véhicule tout juste créé (ADR-198 D2) : celui de son corps précédent tournait. Le
    /// régime part du ralenti. Rend faux si l'assembly n'est pas un véhicule.
    pub fn start_vehicle_engine(&mut self, assembly: Handle) -> bool {
        let Some(vehicle) = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
        else {
            return false;
        };
        vehicle.engine = EngineState::resumed();
        vehicle.engine_speed = starting_speed(&vehicle.desc, &vehicle.engine);
        true
    }

    /// Pose le contenu des réserves d'un véhicule (ADR-176 D3, ADR-182) : un NaN garde la valeur, une valeur négative
    /// ou au-dessus de la capacité y est ramenée. Ne réveille pas le véhicule : un plein fait à l'arrêt n'a rien à
    /// simuler. Rend faux si l'assembly n'est pas un véhicule.
    pub fn set_vehicle_energy(&mut self, assembly: Handle, stores: [f32; MAX_STORES]) -> bool {
        let Some(vehicle) = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
        else {
            return false;
        };
        for (held, store) in vehicle.energy.stores.iter_mut().zip(stores) {
            if store.is_finite() {
                *held = f64::from(store);
            }
        }
        vehicle.energy.clamp(&vehicle.desc.energy);
        true
    }

    /// Pose le mouillé de la route sous un véhicule (ADR-176 D5) : un NaN garde la valeur, une valeur hors de [0, 1] y est
    /// ramenée. Ne réveille pas le véhicule : un mouillé posé à l'arrêt n'a rien à simuler. Rend faux si l'assembly n'est pas
    /// un véhicule.
    pub fn set_vehicle_wet(&mut self, assembly: Handle, wet: f32) -> bool {
        let Some(vehicle) = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
        else {
            return false;
        };
        if wet.is_finite() {
            vehicle.wet = f64::from(wet).clamp(0.0, 1.0);
        }
        true
    }

    /// Pose l'usure d'une roue (ADR-176 D4) : un NaN garde la valeur, une valeur hors de [0, 1] y est ramenée. Ne réveille
    /// pas le véhicule. Rend faux si l'assembly n'est pas un véhicule ou n'a pas cette roue.
    pub fn set_wheel_wear(&mut self, assembly: Handle, wheel: usize, wear: f32) -> bool {
        let Some(state) = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
            .and_then(|vehicle| vehicle.wheels.get_mut(wheel))
        else {
            return false;
        };
        if wear.is_finite() {
            state.wear = f64::from(wear).clamp(0.0, 1.0);
        }
        true
    }

    /// L'état des roues d'un véhicule, ou `None` si l'assembly n'en est pas un.
    #[must_use]
    pub fn vehicle_wheels(&self, assembly: Handle) -> Option<&[WheelState]> {
        self.vehicle(assembly)
            .map(|vehicle| vehicle.wheels.as_slice())
    }

    /// Le moteur, la boîte et la direction d'un véhicule, ou `None` si l'assembly n'en est pas un.
    #[must_use]
    pub fn vehicle_telemetry(&self, assembly: Handle) -> Option<VehicleTelemetry> {
        self.vehicle(assembly).map(|vehicle| VehicleTelemetry {
            engine_rpm: vehicle.engine_speed * engine::RPM_PER_RAD_S,
            gear: vehicle.gearbox.gear(),
            shifting: vehicle.gearbox.shifting(),
            steer: vehicle.steering.position(),
            driver: vehicle.driver,
        })
    }

    /// L'équilibre d'un véhicule au dernier sous-pas (ADR-215 D7) ; `None` si l'assembly n'est pas un véhicule ou qu'il
    /// n'en déclare pas.
    #[must_use]
    pub fn vehicle_balance(&self, assembly: Handle) -> Option<BalanceTelemetry> {
        self.vehicle(assembly)
            .filter(|vehicle| vehicle.desc.balance.is_some())
            .map(|vehicle| BalanceTelemetry {
                fallen: vehicle.balance.fallen,
                lean_target: vehicle.lean_target,
                lean: vehicle.lean,
            })
    }

    fn vehicle(&self, assembly: Handle) -> Option<&Vehicle> {
        self.vehicles
            .iter()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
    }

    /// L'état des roues de chaque véhicule éveillé, pour Java (ADR-159 D9). La compression y est
    /// relative à la pose du modèle : `0` quand la roue est où le modèle la dessine, positive quand elle
    /// monte vers la caisse, en fraction du débattement.
    #[must_use]
    pub fn wheel_reports(&self) -> Vec<WheelReport> {
        let mut reports = Vec::new();
        for vehicle in self.vehicles.iter().filter(|v| !self.vehicle_asleep(v)) {
            for (index, state) in vehicle.wheels.iter().enumerate() {
                reports.push(WheelReport {
                    handle: vehicle.assembly,
                    index: u16::try_from(index).unwrap_or(u16::MAX),
                    flags: if state.on_ground {
                        wheel_report_flags::ON_GROUND
                    } else {
                        0
                    } | if vehicle.follow.jammed.get(index) == Some(&true) {
                        wheel_report_flags::JAMMED
                    } else {
                        0
                    },
                    spin_speed: state.spin_speed,
                    compression: state.compression.clamp(-1.0, 1.0) - vehicle.settled[index],
                    steer_angle: state.steer_angle,
                    slip_long: state.slip_long,
                    slip_lat: state.slip_lat,
                    wear: state.wear as f32,
                    material: state.material.unwrap_or(ax_model::dm::physics::NO_MATERIAL),
                    retraction: WheelReport::quantize_retraction(
                        vehicle.retract(index).map_or(0.0, |(_, position)| position),
                    ),
                });
            }
        }
        reports
    }

    /// L'état interne d'un véhicule, d'un pas au suivant (ADR-168 D1) ; `None` si l'assembly n'en est pas un.
    #[must_use]
    pub fn vehicle_snapshot(&self, assembly: Handle) -> Option<super::state::VehicleSnapshot> {
        let vehicle = self
            .vehicles
            .iter()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        Some(super::state::VehicleSnapshot {
            input: vehicle.input,
            driver: vehicle.driver,
            engine_speed: vehicle.engine_speed,
            engine: vehicle.engine,
            energy: vehicle.energy,
            wet: vehicle.wet,
            generating: vehicle.generating,
            gearbox: vehicle.gearbox.parts(),
            steering: vehicle.steering.position(),
            traction_slip: vehicle.traction_slip,
            load: vehicle.load,
            shaft_speed: vehicle.shaft.speed,
            fallen: vehicle.balance.fallen,
            legs: vehicle
                .walker
                .as_ref()
                .map(|walker| walker.snapshot(&self.inner.bodies)),
            surfaces: vehicle.deflections[..vehicle.desc.foils.len()].to_vec(),
            // CAP-100 : rien quand toutes les roues sont sorties et y restent, le bloc de l'écrasante majorité des véhicules.
            retractions: if vehicle
                .retractions
                .iter()
                .all(|state| *state == Retraction::default())
            {
                Vec::new()
            } else {
                vehicle.retractions.clone()
            },
            envelopes: vehicle.temperatures[..vehicle.envelope_mounts.len()].to_vec(),
            thermals: vehicle
                .desc
                .thermals
                .iter()
                .map(|desc| vehicle.thermal[desc.slot()])
                .collect(),
            thrusters: (0..vehicle.desc.thrusters.len())
                .map(|rank| super::state::ThrusterSnapshot {
                    level: vehicle.thruster_levels[rank],
                    command: vehicle.thruster_commands[rank],
                })
                .collect(),
            // ADR-217 D3 : la bande de chaque chenille, après les roues dans `drives`.
            tracks: vehicle.drives[vehicle.wheels.len()..]
                .iter()
                .map(|drive| drive.spin)
                .collect(),
            wheels: vehicle
                .wheels
                .iter()
                .zip(&vehicle.drives)
                .map(|(wheel, drive)| super::state::WheelSnapshot {
                    spin_speed: drive.spin,
                    compression: wheel.compression,
                    steer_angle: wheel.steer_angle,
                    load: wheel.load,
                    slip_long: wheel.slip_long,
                    slip_lat: wheel.slip_lat,
                    torque: drive.torque,
                    on_ground: wheel.on_ground,
                    wear: wheel.wear,
                })
                .collect(),
        })
    }

    /// Rend à un véhicule son état interne (ADR-168 D1). Rend faux si l'assembly n'est pas un véhicule, ou si l'état n'a
    /// pas une roue par roue du véhicule ; rien n'est changé alors.
    pub fn restore_vehicle(
        &mut self,
        assembly: Handle,
        snapshot: &super::state::VehicleSnapshot,
    ) -> bool {
        let Some(vehicle) = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))
        else {
            return false;
        };
        if snapshot.wheels.len() != vehicle.wheels.len()
            || snapshot.thrusters.len() != vehicle.desc.thrusters.len()
            || snapshot.tracks.len() != vehicle.drives.len() - vehicle.wheels.len()
            || !legs::fits(vehicle.walker.as_ref(), snapshot.legs.as_ref())
            || snapshot.surfaces.len() != vehicle.desc.foils.len()
            || snapshot.envelopes.len() != vehicle.envelope_mounts.len()
            || snapshot.thermals.len() != vehicle.desc.thermals.len()
            || !(snapshot.retractions.is_empty()
                || snapshot.retractions.len() == vehicle.wheels.len())
        {
            return false;
        }
        // CAP-100 : un état sans escamotage dit toutes les roues sorties.
        for (rank, state) in vehicle.retractions.iter_mut().enumerate() {
            *state = snapshot
                .retractions
                .get(rank)
                .copied()
                .unwrap_or_default()
                .bounded();
        }
        // ADR-214 D6 : la température du moteur et des propulseurs, positive ; 0 la laisse prendre celle de l'air.
        for (saved, desc) in snapshot.thermals.iter().zip(&vehicle.desc.thermals) {
            vehicle.thermal[desc.slot()] = if saved.is_finite() && *saved > 0.0 {
                saved.min(ax_model::dm::vehicle::MAX_THERMAL_VALUE)
            } else {
                0.0
            };
        }
        vehicle.thermal_idle = 0.0;
        // ADR-214 D7 : la température de chaque enveloppe, positive et bornée à son maximum pour l'air chaud ; la loi la
        // relit au sous-pas suivant.
        for (rank, (saved, desc)) in snapshot
            .envelopes
            .iter()
            .zip(&vehicle.desc.envelopes)
            .enumerate()
        {
            if saved.is_finite() && *saved > 0.0 {
                vehicle.temperatures[rank] = if desc.kind == envelope_kind::HOT_AIR {
                    saved.min(desc.max_temperature)
                } else {
                    *saved
                };
            }
        }
        // ADR-214 D4 : le braquage de chaque surface, borné à son maximum ; la loi le relit au sous-pas suivant.
        for (rank, (saved, foil)) in snapshot
            .surfaces
            .iter()
            .zip(&vehicle.desc.foils)
            .enumerate()
        {
            vehicle.deflections[rank] = if saved.is_finite() {
                saved.clamp(-foil.max_deflection, foil.max_deflection)
            } else {
                0.0
            };
        }
        // ADR-219 D8 : les pattes, aux poses des corps déjà restaurées.
        if let (Some(walker), Some(saved)) = (&mut vehicle.walker, &snapshot.legs) {
            walker.restore(saved, &self.inner.bodies);
        }
        vehicle.input = snapshot.input;
        vehicle.driver = snapshot.driver;
        vehicle.engine_speed = snapshot.engine_speed;
        vehicle.engine = snapshot.engine;
        vehicle.energy = snapshot.energy;
        vehicle.energy.clamp(&vehicle.desc.energy);
        vehicle.wet = snapshot.wet.clamp(0.0, 1.0);
        vehicle.generating = snapshot.generating && vehicle.desc.generator.is_some();
        let (gear, target, shift_left, hold) = snapshot.gearbox;
        vehicle.gearbox = Gearbox::from_parts(&vehicle.desc, gear, target, shift_left, hold);
        vehicle.steering = Steering::at(snapshot.steering);
        vehicle.traction_slip = snapshot.traction_slip;
        vehicle.load = snapshot.load;
        // ADR-215 D5 : tombé ne se garde que sur un véhicule qui déclare son équilibre.
        vehicle.balance.fallen = snapshot.fallen && vehicle.desc.balance.is_some();
        // ADR-204 D3 : l'arbre et le niveau de chaque propulseur ; la poussée se recalcule au pas suivant.
        vehicle.shaft.speed = if snapshot.shaft_speed.is_finite() {
            snapshot.shaft_speed
        } else {
            0.0
        };
        for (rank, saved) in snapshot.thrusters.iter().enumerate() {
            vehicle.thruster_levels[rank] = bounded_unit(saved.level);
            vehicle.thruster_commands[rank] = bounded_unit(saved.command);
        }
        let wheels = vehicle.wheels.len();
        for (drive, spin) in vehicle.drives[wheels..].iter_mut().zip(&snapshot.tracks) {
            drive.spin = if spin.is_finite() { *spin } else { 0.0 };
        }
        for ((wheel, drive), saved) in vehicle
            .wheels
            .iter_mut()
            .zip(&mut vehicle.drives)
            .zip(&snapshot.wheels)
        {
            wheel.spin_speed = saved.spin_speed;
            wheel.compression = saved.compression;
            wheel.steer_angle = saved.steer_angle;
            wheel.load = saved.load;
            wheel.slip_long = saved.slip_long;
            wheel.slip_lat = saved.slip_lat;
            wheel.on_ground = saved.on_ground;
            // Le matériau touché n'est pas un état : le prochain pas le relit.
            wheel.material = None;
            wheel.wear = if saved.wear.is_finite() {
                saved.wear.clamp(0.0, 1.0)
            } else {
                0.0
            };
            // La rotation de la roue vit dans son entraînement : `spin_speed` n'en est que la copie publiée.
            drive.spin = saved.spin_speed;
            drive.slip_long = saved.slip_long;
            drive.torque = saved.torque;
        }
        true
    }

    /// L'état du motopropulseur de chaque véhicule éveillé, pour Java (ADR-163 D1).
    #[must_use]
    pub fn vehicle_reports(&self) -> Vec<VehicleReport> {
        self.vehicles
            .iter()
            .filter(|v| !self.vehicle_asleep(v))
            .map(|vehicle| {
                if self.is_stilled(vehicle.assembly) {
                    return still_report(vehicle);
                }
                let mut flags = 0;
                if vehicle.gearbox.shifting() {
                    flags |= vehicle_report_flags::SHIFTING;
                }
                if vehicle.desc.flags & vehicle_flags::POWERTRAIN != 0
                    && combustion(&vehicle.desc, &vehicle.engine, vehicle.generating)
                {
                    flags |= vehicle_report_flags::RUNNING;
                }
                if vehicle.driver {
                    flags |= vehicle_report_flags::DRIVER;
                }
                if vehicle.balance.fallen {
                    flags |= vehicle_report_flags::FALLEN;
                }
                VehicleReport {
                    handle: vehicle.assembly,
                    rpm: vehicle.engine_speed * engine::RPM_PER_RAD_S,
                    load: vehicle.load,
                    gear: vehicle.gearbox.gear(),
                    flags,
                    lean_target: VehicleReport::quantize_lean(vehicle.lean_target),
                    steer: vehicle.steering.position(),
                    stores: vehicle.energy.stores.map(|store| store as f32),
                    motor_rpm: vehicle.motor_rpm,
                    motor_power: vehicle.motor_power,
                }
            })
            .collect()
    }

    /// L'état de chaque propulseur de chaque véhicule éveillé, pour Java (ADR-204 D3) : sa poussée au dernier sous-pas et son
    /// niveau, `|poussée| / max_thrust`. Un véhicule figé ne pousse pas. Avec eux, le régime de l'arbre à la fin du pas
    /// (A412) : le même pour tous ceux qu'il mène, 0 pour un direct.
    #[must_use]
    pub fn thruster_reports(&self) -> Vec<ThrusterReport> {
        let mut reports = Vec::new();
        for vehicle in self.vehicles.iter().filter(|v| !self.vehicle_asleep(v)) {
            let stilled = self.is_stilled(vehicle.assembly);
            let rpm = ThrusterReport::quantize_rpm(shaft_speed(vehicle) * engine::RPM_PER_RAD_S);
            for (rank, spec) in vehicle.desc.thrusters.iter().enumerate() {
                let thrust = if stilled { 0.0 } else { vehicle.thrust[rank] };
                reports.push(ThrusterReport {
                    handle: vehicle.assembly,
                    index: u16::try_from(rank).unwrap_or(u16::MAX),
                    rpm: if spec.drive == thruster_drive::SHAFT {
                        rpm
                    } else {
                        0
                    },
                    thrust,
                    level: (thrust.abs() / spec.max_thrust.max(f32::EPSILON)).min(1.0),
                });
            }
        }
        reports
    }

    /// L'état de chaque surface à incidence de chaque véhicule éveillé, pour Java (ADR-214 D4) : son braquage, et ce que
    /// la loi a rendu au dernier sous-pas (incidence, portance, décrochage).
    #[must_use]
    pub fn surface_reports(&self) -> Vec<SurfaceReport> {
        let mut reports = Vec::new();
        for vehicle in self.vehicles.iter().filter(|v| !self.vehicle_asleep(v)) {
            for (rank, &(body, index)) in vehicle.surface_mounts.iter().enumerate() {
                let reading = self
                    .aero
                    .get(&BodyId::from_handle(body))
                    .and_then(|profile| profile.lift_surfaces.get(index))
                    .map_or(FoilReading::default(), |surface| surface.reading);
                reports.push(SurfaceReport {
                    handle: vehicle.assembly,
                    index: u16::try_from(rank).unwrap_or(u16::MAX),
                    flags: if reading.stalled {
                        surface_report_flags::STALLED
                    } else {
                        0
                    },
                    deflection: vehicle.deflections[rank],
                    alpha: reading.alpha,
                    lift: reading.lift,
                });
            }
        }
        reports
    }

    /// L'état de chaque enveloppe de chaque véhicule éveillé, pour Java (ADR-214 D7) : la température de son gaz, et la
    /// poussée que la loi a rendue au dernier sous-pas.
    #[must_use]
    pub fn envelope_reports(&self) -> Vec<EnvelopeReport> {
        let mut reports = Vec::new();
        for vehicle in self.vehicles.iter().filter(|v| !self.vehicle_asleep(v)) {
            for (rank, &(body, index)) in vehicle.envelope_mounts.iter().enumerate() {
                let reading = self
                    .aero
                    .get(&BodyId::from_handle(body))
                    .and_then(|profile| profile.envelopes.get(index))
                    .map_or(EnvelopeReading::default(), |envelope| envelope.reading);
                reports.push(EnvelopeReport {
                    handle: vehicle.assembly,
                    index: u16::try_from(rank).unwrap_or(u16::MAX),
                    flags: if reading.in_fluid {
                        envelope_report_flags::IN_FLUID
                    } else {
                        0
                    },
                    temperature: vehicle.temperatures[rank],
                    lift: reading.lift,
                });
            }
        }
        reports
    }

    /// La température du moteur et de chaque propulseur de chaque véhicule éveillé qui en déclare, pour Java (ADR-214 D6) :
    /// celle du dernier sous-pas, et le facteur de puissance qu'elle donne. Une température pas encore posée n'est pas
    /// rapportée.
    #[must_use]
    pub fn thermal_reports(&self) -> Vec<ThermalReport> {
        let mut reports = Vec::new();
        for vehicle in self.vehicles.iter().filter(|v| !self.vehicle_asleep(v)) {
            for desc in &vehicle.desc.thermals {
                let temperature = vehicle.thermal[desc.slot()];
                if temperature.partial_cmp(&0.0) != Some(std::cmp::Ordering::Greater) {
                    continue;
                }
                reports.push(ThermalReport {
                    handle: vehicle.assembly,
                    index: u16::try_from(desc.slot()).unwrap_or(u16::MAX),
                    flags: 0,
                    temperature,
                    power: thermal::power_factor(Some(desc), temperature),
                });
            }
        }
        reports
    }

    /// La réduction de traînée que chaque véhicule éveillé, qui laisse un sillage, a subie dans ceux des autres au dernier
    /// sous-pas (ADR-214 D8) : la source `body.wake`. Un véhicule endormi garde, côté Java, le dernier rapport.
    #[must_use]
    pub fn wake_reports(&self) -> Vec<WakeReport> {
        self.vehicles
            .iter()
            .filter(|vehicle| !self.vehicle_asleep(vehicle))
            .filter_map(|vehicle| {
                let root = BodyId::from_handle(*vehicle.bodies.first()?);
                self.aero.get(&root)?.wake?;
                Some(WakeReport {
                    handle: vehicle.assembly,
                    reduction: self.wake_reading(root),
                })
            })
            .collect()
    }

    /// Pose les températures qu'une sauvegarde a gardées (`SET_TEMPERATURES`, ADR-214 D6, D7) : celle de chaque enveloppe,
    /// puis celle du moteur et de chaque propulseur déclarés, dans l'ordre de la definition. Une valeur non finie ou
    /// négative ou nulle est laissée telle quelle ; un compte qui n'est pas celui du véhicule refuse tout. Rend le
    /// nombre de températures posées, `None` si l'assembly n'est pas un véhicule.
    pub fn set_temperatures(
        &mut self,
        assembly: Handle,
        envelopes: &[f32],
        thermals: &[f32],
    ) -> Option<u32> {
        let vehicle = self
            .vehicles
            .iter_mut()
            .find(|vehicle| handle_key(vehicle.assembly) == handle_key(assembly))?;
        if envelopes.len() != vehicle.desc.envelopes.len()
            || thermals.len() != vehicle.desc.thermals.len()
        {
            return Some(0);
        }
        let mut posed = 0;
        for (rank, (saved, desc)) in envelopes.iter().zip(&vehicle.desc.envelopes).enumerate() {
            if desc.kind == envelope_kind::HOT_AIR && saved.is_finite() && *saved > 0.0 {
                vehicle.temperatures[rank] = saved.min(desc.max_temperature);
                posed += 1;
            }
        }
        for (saved, desc) in thermals.iter().zip(&vehicle.desc.thermals) {
            if saved.is_finite() && *saved > 0.0 {
                vehicle.thermal[desc.slot()] = saved.min(ax_model::dm::vehicle::MAX_THERMAL_VALUE);
                posed += 1;
            }
        }
        let woken = vehicle.bodies.clone();
        self.wake_vehicle_bodies(&woken);
        Some(posed)
    }

    /// Arrête les roues d'un véhicule qu'on fige (ADR-183 D3) ; le moteur, la boîte et les réserves restent.
    pub(super) fn still_vehicle(&mut self, assembly: Handle) {
        for vehicle in &mut self.vehicles {
            if handle_key(vehicle.assembly) != handle_key(assembly) {
                continue;
            }
            for wheel in &mut vehicle.wheels {
                wheel.spin_speed = 0.0;
                wheel.slip_long = 0.0;
                wheel.slip_lat = 0.0;
            }
        }
    }

    /// Tous les corps du véhicule dorment : ses roues ne sont ni simulées ni rapportées.
    fn vehicle_asleep(&self, vehicle: &Vehicle) -> bool {
        vehicle.bodies.iter().all(|handle| {
            self.inner
                .bodies
                .get(*handle)
                .is_none_or(rapier3d::prelude::RigidBody::is_sleeping)
        })
    }

    /// Oublie les véhicules qu'un corps retiré portait.
    pub(super) fn forget_vehicle_body(&mut self, id: BodyId) {
        self.vehicles
            .retain(|vehicle| !vehicle.bodies.contains(&id.handle()));
    }

    /// ADR-159 D3 : réveille les véhicules à portée d'un volume de tuile qui change. Leur châssis ne
    /// touche pas le sol : Rapier ne les réveillerait jamais.
    pub fn wake_vehicles_near(&mut self, min: Vec3, max: Vec3) {
        let mut woken = Vec::new();
        for vehicle in &self.vehicles {
            let Some(&root) = vehicle.bodies.first() else {
                continue;
            };
            let Some(center) = self
                .inner
                .bodies
                .get(root)
                .map(|b| b.position().translation)
            else {
                continue;
            };
            let gap = (min - center).max(center - max).max(Vec3::ZERO);
            if gap.length() <= vehicle.reach + vehicle.follow.wheel_reach() {
                woken.extend_from_slice(&vehicle.bodies);
            }
        }
        self.wake_vehicle_bodies(&woken);
    }

    /// Réveille les corps d'un véhicule. Suspendu par la gestion d'activité — un chargement, une reliure, le budget —, il
    /// repart avec la vitesse mise de côté (ADR-153 D4, R-1890) : Rapier la remet à zéro en l'endormant, et un simple
    /// réveil la perdrait. Un corps que `SAFE` tient figé garde la sienne jusqu'à ce que `SAFE` le rende.
    fn wake_vehicle_bodies(&mut self, bodies: &[RigidBodyHandle]) {
        for &handle in bodies {
            let id = BodyId::from_handle(handle);
            // Un véhicule conduit passe ici à chaque sous-pas : l'ensemble ne se parcourt que s'il y a une vitesse à rendre.
            if self.forced_sleep.contains_key(&id) && !self.is_safe_held(id) {
                self.end_forced_sleep(id);
            }
            if let Some(body) = self.inner.bodies.get_mut(handle) {
                body.wake_up(true);
                self.stack_commanded.insert(id);
            }
        }
    }

    /// Le rang du véhicule de `assembly` dont les réserves peuvent couler (ADR-229) : ni figé, ni endormi par la
    /// dégradation, comme au pas des véhicules.
    pub(super) fn feeding_vehicle(&self, assembly: Handle) -> Option<usize> {
        let rank = self
            .vehicles
            .iter()
            .position(|vehicle| vehicle.assembly == assembly)?;
        let held = self.is_stilled(assembly)
            || self.vehicles[rank]
                .bodies
                .iter()
                .any(|&body| self.is_degraded_sleep(BodyId::from_handle(body)));
        (!held).then_some(rank)
    }

    /// Les réserves d'un véhicule, telles qu'un versement les voit.
    pub(super) fn tank(&self, rank: usize) -> ax_vehicle::feed::Tank {
        let vehicle = &self.vehicles[rank];
        ax_vehicle::feed::Tank {
            stores: vehicle.energy.stores,
            capacities: vehicle.desc.energy.capacities.map(f64::from),
            limits: [0.0; MAX_STORES],
        }
    }

    /// Rend à un véhicule ses réserves après un versement, et le tient éveillé tant que ça coule.
    pub(super) fn pour(&mut self, rank: usize, stores: [f64; MAX_STORES], flowing: bool) {
        self.vehicles[rank].energy.stores = stores;
        if flowing {
            let bodies = self.vehicles[rank].bodies.clone();
            self.wake_vehicle_bodies(&bodies);
        }
    }

    /// Étape 3 de R-660, à chaque sous-pas : rayons, suspension, pneus, moteur, direction et freins
    /// de chaque véhicule éveillé. Un conducteur qui commande tient le sien éveillé : endormi entre
    /// deux sous-pas, un corps perd sa vitesse, et sa suspension rebondirait à chaque réveil.
    pub(super) fn step_vehicles(&mut self, dt: f32) {
        if self.vehicles.is_empty() {
            return;
        }
        // ADR-229, CAP-102 : ce que les attaches versent, avant que les moteurs n'y puisent.
        self.step_feeds(dt);
        let mut vehicles = std::mem::take(&mut self.vehicles);
        // ADR-219 D6 : les pieds dont le crochet de contact retire les points, refaits à chaque sous-pas.
        self.leg_feet.clear();
        for vehicle in &mut vehicles {
            // ADR-183 D3, ADR-192 D5 : figé, ses roues et ses moteurs ne tournent pas ; rien ne s'y consomme.
            if self.is_stilled(vehicle.assembly) {
                continue;
            }
            // R-1890 : ce que la dégradation endort — hors du rayon réduit, au-delà du plafond réduit — dort, quoi que son
            // conducteur commande ; seule la gestion d'activité le réveille. Sans cela, il se simulait malgré son
            // `CLAMPED`, et la dégradation ne retirait rien de la charge d'un véhicule conduit par un mod.
            if vehicle
                .bodies
                .iter()
                .any(|&body| self.is_degraded_sleep(BodyId::from_handle(body)))
            {
                continue;
            }
            // Un couple posé sur une roue fait avancer le véhicule comme un conducteur qui accélère (R-1082).
            let driven = vehicle.drives.iter().any(|drive| drive.torque != 0.0);
            // Le démarreur tourne : le véhicule reste éveillé jusqu'à ce que son moteur ait pris (ADR-176 D1) ; un
            // prolongateur qui charge le tient éveillé jusqu'à son seuil haut (ADR-182 D4).
            let charging = vehicle.generating && vehicle.engine.running();
            // ADR-204 D3 : un propulseur qui pousse encore, ou que sa source commande, le tient éveillé.
            let thrusting = vehicle
                .desc
                .thrusters
                .iter()
                .enumerate()
                .any(|(rank, spec)| {
                    vehicle.thruster_levels[rank] != 0.0
                        || (spec.flags & thruster_flags::COMMANDED != 0
                            && vehicle.thruster_commands[rank] != 0.0)
                });
            // ADR-214 D4 : une gouverne qui n'a pas rejoint sa commande le tient éveillé.
            let steering = !vehicle.desc.foils.is_empty() && self.steer_surfaces(vehicle, dt);
            // ADR-214 D7 : un brûleur qui chauffe, ou un air chaud qui n'a pas rejoint l'air, le tient éveillé.
            let heating = !vehicle.envelope_mounts.is_empty() && self.heat_envelopes(vehicle, dt);
            // CAP-100 : une roue qui se range ou qui sort le tient éveillé ; retenue par le sol, elle ne bouge pas.
            let folding = !vehicle.retracts.is_empty() && vehicle.fold_wheels(dt);
            // ADR-219 D7 : un marcheur dont le sol bouge se réveille avec lui — ses pieds ne touchent ce sol que par des
            // rayons, Rapier ne les relie pas, et un marcheur endormi sur une plateforme qui part resterait en place.
            let grounds = vehicle
                .walker
                .as_ref()
                .map(legs::Walker::grounds)
                .unwrap_or_default();
            let ground_moves = grounds.iter().any(|ground| {
                self.inner
                    .bodies
                    .get(*ground)
                    .is_some_and(|body| !body.is_fixed() && !body.is_sleeping())
            });
            if (vehicle.driver && vehicle.input.moves())
                || driven
                || charging
                || thrusting
                || steering
                || heating
                || folding
                || vehicle.engine.cranking()
                // ADR-219 D3 : un marcheur qui n'a pas fini son pas reste éveillé.
                || vehicle.walker.as_ref().is_some_and(legs::Walker::busy)
                || ground_moves
            {
                self.wake_vehicle_bodies(&vehicle.bodies);
                // Et celui qui marche tient éveillé le sol dynamique qu'il pousse : la réaction de ses pieds n'est pas
                // posée sur un corps endormi.
                if vehicle.walker.as_ref().is_some_and(legs::Walker::busy) {
                    let pushed: Vec<RigidBodyHandle> = grounds
                        .into_iter()
                        .filter(|ground| {
                            self.inner
                                .bodies
                                .get(*ground)
                                .is_some_and(|body| body.is_dynamic())
                        })
                        .collect();
                    self.wake_vehicle_bodies(&pushed);
                }
            } else if self.vehicle_asleep(vehicle) {
                vehicle.thermal_idle += dt;
                continue;
            }
            if !vehicle.desc.thermals.is_empty() {
                self.step_thermals(vehicle, dt);
            }
            self.plan_vehicle(vehicle, dt);
            self.collect_supports(&mut vehicle.supports);
            // Une poussée posée sur un corps endormi s'y accumulerait en vitesse, qu'il rendrait d'un coup au réveil. Un corps du
            // véhicule qui dort est à l'équilibre : rien ne s'y pose.
            for (handle, impulse, point) in vehicle.impulses.drain(..) {
                if let Some(body) = self.inner.bodies.get_mut(handle) {
                    if !body.is_sleeping() {
                        body.apply_impulse_at_point(impulse, point, false);
                    }
                }
            }
            self.push_grounds(vehicle, dt);
            // ADR-215 D3, D6 : le couple de l'équilibre et du pilote, sur la racine, sans réveil.
            let torque = std::mem::take(&mut vehicle.torque);
            if torque != Vec3::ZERO {
                if let Some(body) = vehicle
                    .bodies
                    .first()
                    .and_then(|root| self.inner.bodies.get_mut(*root))
                    .filter(|root| !root.is_sleeping())
                {
                    body.apply_torque_impulse(torque, false);
                }
            }
            self.place_leg_colliders(vehicle);
        }
        self.vehicles = vehicles;
    }

    /// Pose sur chaque corps dynamique touché la réaction des appuis du véhicule, et donne au solveur la vitesse que chacune
    /// ne doit pas lui faire dépasser (ADR-248) : après les contacts, il reprend au corps ce qui le fait fuir plus vite que
    /// son appui, et le reprend aussi à l'engin. Un corps que ses contacts tiennent ne rend rien, et la charge entière passe à
    /// ce qui le porte.
    ///
    /// Le sol dynamique qui dort se réveille sous un véhicule qui bouge : ses rayons ne le relient à rien pour Rapier, un
    /// contact l'aurait fait (T-1712).
    fn push_grounds(&mut self, vehicle: &mut Vehicle, dt: f32) {
        if vehicle.pushes.is_empty() {
            return;
        }
        let moving = vehicle
            .bodies
            .iter()
            .filter_map(|handle| self.inner.bodies.get(*handle))
            .any(|body| !body.is_sleeping() && body.activation().time_since_can_sleep == 0.0);
        let mut limits = std::mem::take(&mut self.inner.physics_pipeline.axion_push_limits);
        for push in &vehicle.pushes {
            let asleep = |world: &Self| {
                world
                    .inner
                    .bodies
                    .get(push.ground)
                    .is_none_or(rapier3d::prelude::RigidBody::is_sleeping)
            };
            if asleep(self) && moving {
                self.wake_vehicle_bodies(&[push.ground]);
            }
            if asleep(self) {
                continue;
            }
            let Some(body) = self.inner.bodies.get(push.ground) else {
                continue;
            };
            let impulse = push.impulse.length();
            if impulse > 0.0 {
                let direction = push.impulse / impulse;
                let falling = (self.inner.gravity * body.gravity_scale()).dot(direction) * dt;
                limits.push(AxionPushLimit {
                    body: push.ground,
                    direction,
                    arm: push.point - body.mass_properties().world_com,
                    speed: body.velocity_at_point(push.point).dot(direction)
                        + push.gain.max(0.0)
                        + falling.max(0.0),
                    force: impulse / dt,
                    support: self.inner.bodies.get(push.carrier.0).map(|body| {
                        (
                            push.carrier.0,
                            push.carrier.1 - body.mass_properties().world_com,
                        )
                    }),
                });
            }
        }
        self.inner.physics_pipeline.axion_push_limits = limits;
        vehicle.pushes.clear();
    }

    /// Plages `raycasts`, `wheels` et `suspension` (ADR-146, ADR-159), en repère d'origine.
    pub(super) fn vehicle_drafts(
        &self,
        origin: &FloatingOrigin,
        camera: DVec3,
        mask: u64,
        drafts: &mut Vec<DebugDraft>,
    ) {
        let relative = |p: Vec3| (origin.to_world(p) - camera).as_vec3().to_array();
        for vehicle in &self.vehicles {
            let mut rays = Vec::new();
            let mut circles = Vec::new();
            let mut springs = Vec::new();
            for (index, state) in vehicle.wheels.iter().enumerate() {
                let Some(body) = self.inner.bodies.get(vehicle.carriers[index]) else {
                    continue;
                };
                let radius = vehicle.desc.wheels[index].radius;
                let up = (state.anchor - state.reach).normalize_or_zero();
                let center = state.reach + up * radius;
                // CAP-100 : une roue rangée ne lance pas de rayon ; il ne se trace pas.
                if vehicle
                    .retract(index)
                    .is_none_or(|(_, position)| position < 1.0)
                {
                    rays.push(DebugSegment {
                        a: relative(state.anchor),
                        b: relative(state.reach),
                    });
                    springs.push(DebugSegment {
                        a: relative(state.anchor),
                        b: relative(center),
                    });
                }
                let forward = body.position().rotation
                    * (Quat::from_rotation_y(-state.steer_angle) * Vec3::NEG_Z);
                let point = |step: u32| {
                    let angle = std::f32::consts::TAU * step as f32 / ROUND_SUBDIVISIONS as f32;
                    center + (forward * angle.cos() + up * angle.sin()) * radius
                };
                for step in 0..ROUND_SUBDIVISIONS {
                    circles.push(DebugSegment {
                        a: relative(point(step)),
                        b: relative(point(step + 1)),
                    });
                }
                // ADR-176 D4 : un pneu usé montre un second cercle, d'autant plus petit qu'il est usé. Neuf, rien ne change.
                if state.wear > 0.0 {
                    let inner = (1.0 - state.wear as f32).clamp(0.05, 1.0);
                    let worn = |step: u32| {
                        let angle = std::f32::consts::TAU * step as f32 / ROUND_SUBDIVISIONS as f32;
                        center + (forward * angle.cos() + up * angle.sin()) * radius * inner
                    };
                    for step in 0..ROUND_SUBDIVISIONS {
                        circles.push(DebugSegment {
                            a: relative(worn(step)),
                            b: relative(worn(step + 1)),
                        });
                    }
                }
            }
            self.track_segments(vehicle, &relative, &mut rays, &mut circles, &mut springs);
            let anchor = vehicle.wheels.first().map_or_else(
                || {
                    vehicle
                        .bodies
                        .first()
                        .and_then(|root| self.inner.bodies.get(*root))
                        .map_or(DVec3::ZERO, |root| {
                            origin.to_world(root.position().translation)
                        })
                },
                |state| origin.to_world(state.anchor),
            );
            for (bit, segments) in [
                (overlay::RAYCASTS, rays),
                (overlay::WHEELS, circles),
                (overlay::SUSPENSION, springs),
            ] {
                if mask & bit != 0 && !segments.is_empty() {
                    drafts.push(DebugDraft {
                        handle: vehicle.assembly,
                        overlay: overlay::rank(bit),
                        frame: debug_frame::ORIGIN,
                        flags: 0,
                        anchor,
                        segments,
                    });
                }
            }
        }
    }

    /// Passe en lecture : conducteur, boîte, direction, rayons, moteur et pneus, puis les impulsions.
    fn plan_vehicle(&self, vehicle: &mut Vehicle, dt: f32) {
        let Some(root) = vehicle
            .bodies
            .first()
            .and_then(|handle| self.inner.bodies.get(*handle))
        else {
            return;
        };
        let rotation: Quat = root.position().rotation;
        let up = rotation * Vec3::Y;
        let forward = rotation * Vec3::NEG_Z;
        let velocity = root.linvel();
        let forward_speed = velocity.dot(forward);
        let yaw_rate = root.angvel().dot(up);
        // ADR-214 D2 : le vent au centre de masse du corps racine, rafale comprise.
        let air_speed = (velocity - self.wind_at(root.mass_properties().world_com)).dot(forward);
        // ADR-214 D1 : l'appui lit la densité de l'air au centre de masse du corps racine.
        let air_density = self.air_density_at(root.mass_properties().world_com);
        let gravity = self.inner.gravity;

        // ADR-176 D1 : le contact tenu avance l'état du moteur. Il vient de la dernière entrée reçue, conducteur ou non :
        // le conducteur qui descend ne coupe pas le moteur.
        let ignition = vehicle.input.native_flags & native_input_flags::IGNITION != 0;
        let supply = vehicle.energy.supply(&vehicle.desc.energy);
        // ADR-182 D4 : un prolongateur ne met le contact au moteur que quand sa réserve le demande.
        let generator = vehicle.desc.generator;
        if let Some(g) = &generator {
            vehicle.generating = ax_vehicle::generator::wants(
                g,
                vehicle.energy.stores[usize::from(g.store)],
                vehicle.desc.energy.capacity(g.store),
                vehicle.generating,
            );
        }
        let wanted = generator.is_none() || vehicle.generating;
        // ADR-214 D6 : le froid allonge le démarreur, selon la table `crank` de la température du moteur.
        let starter_time = thermal::crank_time(
            vehicle.desc.thermal_of(0),
            vehicle.thermal[0],
            vehicle.desc.engine.starter_time,
        );
        vehicle
            .engine
            .step(starter_time, ignition && wanted, supply, dt);

        // D8, Q3 : sans conducteur, le frein de stationnement est serré.
        let input = if vehicle.driver {
            vehicle.input
        } else {
            VehicleInput {
                handbrake: 1.0,
                ..VehicleInput::NONE
            }
        };
        // ADR-204 D3 : sans roue motrice, l'arbre des propulseurs tourne seul ; la boîte lit son régime.
        let free_shaft = thruster::has_shaft(&vehicle.desc)
            && vehicle.drives.iter().all(|drive| drive.share <= 0.0);
        let carrier = if free_shaft {
            vehicle.shaft.speed
        } else {
            wheel_carrier(vehicle)
        };
        let ratio = vehicle.gearbox.ratio(&vehicle.desc);
        let judged = vehicle
            .gearbox
            .update(&vehicle.desc, &input, forward_speed, dt);
        let demand = vehicle.gearbox.demand(&vehicle.desc, &input);
        vehicle
            .steering
            .update(&vehicle.desc.steering, input.steer, dt);
        let mut angle = vehicle.steering.position()
            * steering::max_angle(&vehicle.desc.steering, velocity.length());
        // ADR-215 D2 : le guidon ne demande pas un virage que l'inclinaison ne tient pas. L'adhérence latérale est celle des
        // roues au sol au sous-pas précédent, celle des pneus déclarés sans roue au sol.
        let grip = if vehicle.desc.balance.is_some() {
            lateral_grip(vehicle)
        } else {
            0.0
        };
        if let Some(desc) = vehicle.desc.balance {
            let limit = balance::steer_limit(
                &desc,
                vehicle.geometry.wheelbase,
                forward_speed,
                grip,
                gravity.length(),
            );
            angle = angle.clamp(-limit, limit);
        }

        self.cast_wheels(vehicle, &input, demand.brake, angle, dt);
        // ADR-217 D4 : la direction des chenilles demande un moteur qui tourne, thermique ou électrique.
        let turning = combustion(&vehicle.desc, &vehicle.engine, vehicle.generating)
            || !vehicle.desc.motors.is_empty();
        self.cast_tracks(vehicle, &input, demand.brake, turning, dt);
        self.balance_vehicle(vehicle, root, &input, grip, dt);
        // ADR-219 D2, D3 : les pattes.
        self.step_legs(vehicle, &input, dt);
        // R-2293 : le rapport se juge une fois le sol lu sous chaque roue et chaque bande, avant que le couple ne passe.
        if judged {
            let rpm = |carrier: f32| (ratio * carrier).abs() * engine::RPM_PER_RAD_S;
            let settled = if free_shaft {
                carrier
            } else {
                grip_carrier(vehicle)
            };
            vehicle
                .gearbox
                .shift_automatically(&vehicle.desc, rpm(carrier), rpm(settled));
        }

        let desc = &vehicle.desc;
        let mut throttle = vehicle.gearbox.demand(desc, &input).throttle;
        if desc.flags & vehicle_flags::TRACTION_CONTROL != 0 {
            throttle *=
                brakes::traction_scale(desc.assists.traction_slip_threshold, vehicle.traction_slip);
        }
        if desc.flags & vehicle_flags::STABILITY_CONTROL != 0 {
            let (sum, count) = vehicle
                .drives
                .iter()
                .zip(&desc.wheels)
                .filter(|(drive, _)| drive.grounded)
                .fold((0.0, 0.0), |(s, n), (drive, wheel)| {
                    (s + drive.surface * wheel.mu_lat, n + 1.0)
                });
            let grip = if count > 0.0 { sum / count } else { 0.0 };
            let target = brakes::target_yaw_rate(
                forward_speed,
                angle,
                vehicle.geometry.wheelbase,
                grip,
                gravity.length(),
            );
            let correction = brakes::stability_correction(
                desc.assists.stability_yaw_tolerance,
                forward_speed,
                yaw_rate,
                target,
            );
            if let Some(correction) = correction {
                if let Some(wheel) = brakes::stability_wheel(
                    &correction,
                    &vehicle.lateral,
                    &vehicle.front,
                    &vehicle.grounded,
                ) {
                    vehicle.drives[wheel].brake += correction.strength
                        * brakes::pedal_torque(&desc.brakes, correction.front, 1.0);
                }
            }
        }
        let running = combustion(desc, &vehicle.engine, vehicle.generating);
        // Un prolongateur n'entraîne rien : sa charge est celle de sa génération, non la pédale.
        let plan = generator.map(|g| ax_vehicle::generator::plan(desc, &g));
        vehicle.load = match &plan {
            _ if desc.flags & vehicle_flags::POWERTRAIN == 0 || !running => 0.0,
            Some(plan) => plan.load,
            None => throttle.clamp(0.0, 1.0),
        };
        // Un moteur arrêté ne tient aucun rapport en automatique : la boîte passe au point mort (ADR-176 D1). En
        // manuelle, le rapport engagé reste, et les roues entraînent le moteur par l'embrayage.
        // Avec des moteurs électriques, la boîte garde son rapport : ils roulent sans le moteur à combustion, que
        // l'embrayage laisse débrayé (ADR-182 D3).
        let neutral = !running
            && desc.transmission.kind == transmission_kind::AUTOMATIC
            && desc.motors.is_empty();
        let command = DriveCommand {
            running: running && generator.is_none(),
            ratio: if desc.flags & vehicle_flags::POWERTRAIN != 0 && !neutral {
                vehicle.gearbox.ratio(desc)
            } else {
                0.0
            },
            throttle,
            brake: demand.brake,
            clutch: input.clutch,
            abs: (desc.flags & vehicle_flags::ABS != 0).then_some(desc.brakes.abs_slip_threshold),
            // ADR-214 D6 : le facteur de couple de la température du moteur.
            power: thermal::power_factor(desc.thermal_of(0), vehicle.thermal[0]),
        };
        let mut motors = Motors::new(
            (vehicle.input.native_flags & native_input_flags::MOTORS) >> 1,
            vehicle.energy.stores,
        );
        // ADR-213 D4 : le milieu où chaque hélice pousse, la part immergée de son disque et le fluide qui la couvre ; 1
        // pour un propulseur sans hélice déclarée, qui garde ADR-204 au bit près.
        let mut medium = [1.0f32; MAX_THRUSTERS];
        for (rank, propeller) in vehicle
            .propellers
            .iter()
            .enumerate()
            .take(desc.thrusters.len())
        {
            if propeller.medium == thruster::propeller_medium::ANY {
                continue;
            }
            let (carrier, point, _) = vehicle.thruster_mount(rank);
            let Some(body) = self.inner.bodies.get(carrier) else {
                continue;
            };
            let pose = body.position();
            let world_point = pose.translation + pose.rotation * point;
            let (part, density) = super::immersion::point_immersion(
                &self.fluid_volumes,
                &self.fluid,
                self.origin.origin().y,
                world_point,
                0.5 * propeller.diameter,
            );
            // ADR-214 D5 : dans l'air, la poussée suit la masse volumique de l'air au disque.
            let density = if propeller.medium == thruster::propeller_medium::AIR {
                self.air_density_at(world_point)
            } else {
                density
            };
            medium[rank] = propeller.medium_factor(part, density);
        }
        // ADR-214 D5 : le couple que l'air rend à un rotor qui descend (autorotation) ; 0 sans rotor ni autorotation.
        vehicle.shaft.drive = [0.0; MAX_THRUSTERS];
        for (rank, rotor) in vehicle.rotors.iter().enumerate().take(desc.thrusters.len()) {
            if rotor.autorotation <= 0.0 || desc.thrusters[rank].drive != thruster_drive::SHAFT {
                continue;
            }
            let (carrier, point, axis) = vehicle.thruster_mount(rank);
            let Some(body) = self.inner.bodies.get(carrier) else {
                continue;
            };
            let pose = body.position();
            let world_point = pose.translation + pose.rotation * point;
            let relative = body.velocity_at_point(world_point) - self.wind_at(world_point);
            let descent = -relative.dot(pose.rotation * axis);
            let ratio = self.air_density_at(world_point) / thruster::REFERENCE_AIR_DENSITY;
            vehicle.shaft.drive[rank] = rotor.autorotation_torque(descent, ratio);
        }
        // ADR-204 D2 : le pas de chaque propulseur mené par l'arbre, de sa source ou 1 ; hors de son milieu, l'hélice ne
        // prend plus de charge et le moteur monte en régime (ADR-213 D4).
        for (rank, spec) in desc.thrusters.iter().enumerate() {
            vehicle.shaft.pitch[rank] = if spec.drive == thruster_drive::SHAFT {
                let pitch = thruster::command(
                    spec,
                    vehicle.thruster_commands[rank],
                    &vehicle.input,
                    vehicle.driver,
                );
                if vehicle.propellers[rank] == Propeller::default() {
                    pitch
                } else {
                    pitch * medium[rank]
                }
            } else {
                0.0
            };
        }
        // ADR-217 D3 : le groupe motopropulseur voit une roue de plus par chenille, sa bande.
        let drive_desc = vehicle
            .tracks
            .as_ref()
            .map_or(desc, |tracks| tracks.drive_desc());
        powertrain::step_with_shaft(
            drive_desc,
            &command,
            &mut vehicle.engine_speed,
            &mut vehicle.drives,
            &mut motors,
            &mut vehicle.shaft,
            dt,
        );
        vehicle.energy.stores = motors.stores;
        vehicle.motor_rpm = motors.rpm;
        vehicle.motor_power = motors.power;
        if let Some(plan) = plan {
            // Il monte à son régime par son propre couple, et retombe de même.
            let target = if running { plan.speed } else { 0.0 };
            let step = engine::peak_torque(&desc.torque_curve)
                / desc.engine.inertia.max(f32::EPSILON)
                * dt;
            vehicle.engine_speed += (target - vehicle.engine_speed).clamp(-step, step);
        }
        // ADR-176 D3 : le moteur qui tourne brûle, le démarreur qui tourne décharge la batterie.
        vehicle.energy.step(
            &desc.energy,
            Burn {
                running,
                cranking: vehicle.engine.cranking(),
                load: vehicle.load,
                rpm: Burn::rpm_of(vehicle.engine_speed),
                max_rpm: desc.engine.max_rpm,
            },
            dt,
        );
        if let (Some(plan), Some(g)) = (plan, generator) {
            if running && plan.speed > 0.0 {
                let share = (vehicle.engine_speed / plan.speed).clamp(0.0, 1.0);
                let kwh = f64::from(plan.electric_kw * share) * f64::from(dt) / 3600.0;
                vehicle.energy.stores[usize::from(g.store)] += kwh;
                vehicle.energy.clamp(&desc.energy);
            }
        }
        // ADR-204 D3 : l'arbre a poussé, puis chaque propulseur direct, dans l'ordre de la definition (C-16).
        for (rank, spec) in desc.thrusters.iter().enumerate() {
            vehicle.thrust[rank] = if spec.drive == thruster_drive::SHAFT {
                vehicle.shaft.thrust[rank]
            } else {
                let target = thruster::command(
                    spec,
                    vehicle.thruster_commands[rank],
                    &vehicle.input,
                    vehicle.driver,
                );
                thruster::step_direct(
                    spec,
                    target,
                    &mut vehicle.thruster_levels[rank],
                    &mut vehicle.energy.stores,
                    dt,
                )
            };
            let (carrier, point, mut axis) = vehicle.thruster_mount(rank);
            // ADR-213 D5 : la poussée vectorielle, lue sur l'entrée du véhicule ; l'axe tourne autour de celui du braquage.
            let gimbal = vehicle.gimbals[rank];
            let deflection = gimbal.angle(&vehicle.input);
            if deflection != 0.0 {
                axis =
                    Quat::from_axis_angle(Vec3::from(gimbal.axis).normalize(), deflection) * axis;
            }
            let propeller = vehicle.propellers[rank];
            if propeller != Propeller::default() && vehicle.thrust[rank] != 0.0 {
                // ADR-213 D4 : la part du milieu (déjà dans le pas d'un propulseur d'arbre), puis la perte à l'avance du
                // point, le long de la poussée et relative au fluide immobile.
                let raw = vehicle.thrust[rank];
                let scaled = if spec.drive == thruster_drive::SHAFT {
                    raw
                } else {
                    raw * medium[rank]
                };
                let s = if spec.drive == thruster_drive::SHAFT {
                    let pitch = vehicle.shaft.pitch[rank];
                    let full = spec.max_thrust * if raw < 0.0 { spec.reverse } else { 1.0 };
                    if pitch > 0.0 && full > 0.0 {
                        (raw.abs() / (full * pitch)).sqrt()
                    } else {
                        0.0
                    }
                } else {
                    vehicle.thruster_levels[rank]
                };
                let advance = self.inner.bodies.get(carrier).map_or(0.0, |body| {
                    let pose = body.position();
                    let world_point = pose.translation + pose.rotation * point;
                    // Dans l'air, l'avance se compte relativement à l'air : vent, rafales et zones compris (ADR-214 D5).
                    let air = if propeller.medium == thruster::propeller_medium::AIR {
                        self.wind_at(world_point)
                    } else {
                        Vec3::ZERO
                    };
                    (body.velocity_at_point(world_point) - air).dot(pose.rotation * axis)
                        * raw.signum()
                });
                vehicle.thrust[rank] = scaled * propeller.advance_factor(advance, s);
            }
            let mut thrust = vehicle.thrust[rank];
            if thrust == 0.0 {
                continue;
            }
            // ADR-214 D6 : la poussée suit la température du propulseur, selon sa table `power`.
            if let Some(thermal_desc) = desc.thermal_of(1 + rank) {
                thrust *= thermal::power_factor(Some(thermal_desc), vehicle.thermal[1 + rank]);
                vehicle.thrust[rank] = thrust;
            }
            let Some(body) = self.inner.bodies.get(carrier) else {
                continue;
            };
            let pose = body.position();
            let world_point = pose.translation + pose.rotation * point;
            let mut world_axis = pose.rotation * axis;
            // ADR-214 D5 : la courbe d'entrée, l'effet de sol et le cyclique d'un rotor ou d'un propulseur d'air.
            let rotor = vehicle.rotors[rank];
            if rotor != Rotor::default() {
                if rotor.inlet.count > 0 {
                    let inflow = (body.velocity_at_point(world_point) - self.wind_at(world_point))
                        .dot(world_axis)
                        * thrust.signum();
                    thrust *= rotor.inlet.at(inflow);
                }
                if rotor.ground.count > 0 {
                    let reach = rotor.ground.reach();
                    let solids =
                        self.query_pipeline(RapierQueryFilter::only_fixed().exclude_sensors());
                    let height = solids
                        .cast_ray_and_get_normal(
                            &Ray::new(world_point, -world_axis * thrust.signum()),
                            reach,
                            true,
                        )
                        .map_or(reach, |(_, hit)| hit.time_of_impact);
                    thrust *= rotor.ground.at(height);
                }
                if rotor.tilt_slope > 0.0 {
                    let (pitch, roll) = rotor.cyclic(
                        if vehicle.driver {
                            vehicle.input.pitch
                        } else {
                            0.0
                        },
                        if vehicle.driver {
                            vehicle.input.roll
                        } else {
                            0.0
                        },
                    );
                    let flat = |direction: Vec3| {
                        let part = direction - world_axis * direction.dot(world_axis);
                        if part.length_squared() > 1.0e-6 {
                            part.normalize()
                        } else {
                            Vec3::ZERO
                        }
                    };
                    let back = flat(pose.rotation * Vec3::Z);
                    let right = flat(pose.rotation * Vec3::X);
                    world_axis =
                        (world_axis + (back * pitch + right * roll) * rotor.tilt_slope).normalize();
                }
                vehicle.thrust[rank] = thrust;
            }
            vehicle
                .impulses
                .push((carrier, world_axis * (thrust * dt), world_point));
            // ADR-213 D4 : le couple de réaction de l'hélice, autour de son axe, en proportion de sa poussée : un couple
            // pur, deux impulsions opposées à un demi-bloc de part et d'autre du point.
            if propeller.reaction_torque != 0.0 && spec.max_thrust > 0.0 {
                let angular = propeller.reaction_torque * thrust / spec.max_thrust * dt;
                let side = world_axis.any_orthonormal_vector();
                let lever = world_axis.cross(side);
                vehicle
                    .impulses
                    .push((carrier, lever * angular, world_point + side * 0.5));
                vehicle
                    .impulses
                    .push((carrier, -lever * angular, world_point - side * 0.5));
            }
        }

        // Les impulsions, et le patinage que l'antipatinage lira au sous-pas suivant.
        vehicle.traction_slip = 0.0;
        // ADR-214 D8 : dans un sillage, l'appui baisse de la part que la definition en déclare (`aero.wake.downforce`).
        let wake_scale = vehicle
            .bodies
            .first()
            .and_then(|root| self.aero.get(&BodyId::from_handle(*root)))
            .map_or(1.0, |profile| {
                profile
                    .wake
                    .map_or(1.0, |wake| wake.downforce_scale(profile.wake_reading))
            });
        let downforce = [desc.aero.downforce_front, desc.aero.downforce_rear].map(|coefficient| {
            0.5 * air_density * coefficient * air_speed * air_speed * wake_scale
        });
        for index in 0..vehicle.wheels.len() {
            let wheel = &desc.wheels[index];
            let drive = &vehicle.drives[index];
            let contact = vehicle.contacts[index];
            let state = &mut vehicle.wheels[index];
            state.spin_speed = drive.spin;
            state.slip_long = drive.slip_long;
            let axle = usize::from(!vehicle.front[index]);
            if downforce[axle] > 0.0 && vehicle.axle_counts[axle] > 0.0 {
                // 12.7 : l'appui d'un essieu, partagé entre ses roues, à leur ancrage.
                let carrier_up = self
                    .inner
                    .bodies
                    .get(vehicle.carriers[index])
                    .map_or(up, |body| body.position().rotation * Vec3::Y);
                let impulse = -carrier_up * downforce[axle] / vehicle.axle_counts[axle] * dt;
                vehicle
                    .impulses
                    .push((vehicle.carriers[index], impulse, state.anchor));
            }
            if !drive.grounded {
                continue;
            }
            // ADR-176 D4 : le pneu s'use du travail que son glissement fait contre le sol, en kilojoules : la charge, par
            // la vitesse à laquelle la gomme glisse, par le temps du sous-pas. Un pneu qui roule sans glisser s'use à
            // peine ; un burnout l'use vite. En `f64`, additions simples, sans `mul_add` (INV-14).
            if wheel.wear_rate > 0.0 {
                let slip_speed = f64::from(drive.spin * wheel.radius - contact.ground_speed).abs()
                    + f64::from(drive.lateral_speed).abs();
                let work = f64::from(drive.load) * slip_speed * f64::from(dt) / 1000.0;
                state.wear = (state.wear + f64::from(wheel.wear_rate) * work).min(1.0);
            }
            let motorised = desc
                .motors
                .iter()
                .any(|motor| motor.wheels & (1 << index) != 0);
            if drive.share > 0.0 || motorised {
                vehicle.traction_slip = vehicle.traction_slip.max(brakes::traction_slip(
                    drive.spin * wheel.radius,
                    contact.ground_speed,
                ));
            }
            let tire_impulse =
                (contact.tangent * drive.force_long + contact.right * drive.force_lat) * dt;
            vehicle
                .impulses
                .push((vehicle.carriers[index], tire_impulse, contact.point));
            // ADR-159 D3 : un corps dynamique sous la roue reçoit la réaction.
            if let Some(ground) = contact.ground {
                // Un frottement n'entraîne pas au-delà de la vitesse de la gomme.
                let slip = contact.tangent * (drive.ground_speed - drive.spin * wheel.radius)
                    + contact.right * drive.lateral_speed;
                vehicle.pushes.push(Push {
                    carrier: (vehicle.carriers[index], contact.point),
                    ground,
                    impulse: -tire_impulse,
                    point: contact.point,
                    gain: slip.dot(-tire_impulse.normalize_or_zero()),
                });
            }
        }
        Self::push_track_forces(vehicle, dt);
    }

    /// ADR-215 D3, D5, D6 : l'impulsion de couple du sous-pas sur le corps racine d'un véhicule qui déclare son équilibre.
    /// Le poids du pilote, mené par `pitch`, au sol comme en l'air ; puis la correction de roulis vers l'inclinaison que
    /// l'état de l'équilibre tient, `(I + m·h²)·α` bornée, autour de l'avant projeté à l'horizontale. Une impulsion sans
    /// réveil : elle ne tient pas un véhicule éveillé.
    fn balance_vehicle(
        &self,
        vehicle: &mut Vehicle,
        root: &RigidBody,
        input: &VehicleInput,
        grip: f32,
        dt: f32,
    ) {
        let Some(desc) = vehicle.desc.balance else {
            return;
        };
        // ADR-219 D4 : un marcheur tient son équilibre par ses pieds (`legs`), non par ses roues.
        if vehicle.walker.is_some() {
            return;
        }
        let rotation: Quat = root.position().rotation;
        let root_handle = vehicle.bodies[0];
        // Un couple seul, sans force : le pneu le compte comme il compte la suspension, par la vitesse qu'il donne aux
        // contacts.
        let mut counted = Vec3::ZERO;
        if vehicle.driver && desc.rider_pitch_torque != 0.0 {
            // D6 : positif, le nez se lève (une rotation autour de la droite du véhicule).
            let pitch = if input.pitch.is_finite() {
                input.pitch.clamp(-1.0, 1.0)
            } else {
                0.0
            };
            counted += rotation * Vec3::X * (desc.rider_pitch_torque * pitch * dt);
        }
        vehicle.lean_target = 0.0;
        if let Some(roll) = self.roll_correction(vehicle, &desc, root, grip) {
            if roll.force == Vec3::ZERO {
                counted += roll.torque * dt;
            } else {
                vehicle.torque += roll.torque * dt;
                vehicle
                    .impulses
                    .push((root_handle, roll.force * dt, roll.center));
            }
        }
        if counted == Vec3::ZERO {
            return;
        }
        vehicle.torque += counted;
        for index in 0..vehicle.wheels.len() {
            if !vehicle.drives[index].grounded || vehicle.carriers[index] != root_handle {
                continue;
            }
            let drive = &mut vehicle.drives[index];
            let angular = drive.carrier_inv_inertia * counted;
            drive.ground_speed += drive.offset.cross(drive.tangent).dot(angular);
            drive.lateral_speed += drive.offset.cross(drive.right).dot(angular);
            drive.slip_lat = tire::slip_lat(drive.lateral_speed, drive.ground_speed);
            vehicle.contacts[index].ground_speed = drive.ground_speed;
        }
    }

    /// ADR-215 D3, D5 : la correction de roulis vers l'inclinaison que l'état de l'équilibre tient ; `None` quand il
    /// lâche. Le moment `(I + m·h²)·α`, borné, fait tourner le corps autour de la ligne des contacts de ses roues au sol
    /// (`h` : la distance de son centre de masse à cette ligne, perpendiculairement à l'axe ; nulle sans roue au sol, un
    /// véhicule couché qu'on relève pivotant sur son cadre). Il se pose en deux parts : `I·α` autour du centre de masse,
    /// et la force `m·α·(axe × bras)` au centre de masse, qui laisse immobiles les contacts. Le pneu n'a rien à reprendre ;
    /// posé en couple seul, le corps tournait autour de son centre, et le pneu ramenait ses contacts par des forces
    /// latérales qui le faisaient glisser (précisions de la tranche 1 d'ADR-215).
    fn roll_correction(
        &self,
        vehicle: &mut Vehicle,
        desc: &BalanceDesc,
        root: &RigidBody,
        grip: f32,
    ) -> Option<Roll> {
        let rotation: Quat = root.position().rotation;
        // D2 : la verticale est celle de la gravité du monde, pas la normale du sol.
        let gravity = self.inner.gravity;
        let g = gravity.length();
        if g.is_nan() || g <= 0.0 {
            return None;
        }
        let vertical = -gravity / g;
        let lean = balance::lean(rotation * Vec3::Y, rotation * Vec3::NEG_Z, vertical)?;
        vehicle.lean = lean.angle;
        let velocity = root.linvel();
        // L'accélération latérale du virage parcouru, `ω × v` du lacet autour de la verticale, positive à droite.
        let turning = vertical.cross(velocity) * root.angvel().dot(vertical);
        let lateral = turning.dot(lean.axis.cross(vertical));
        let situation = Situation {
            angle: lean.angle,
            speed: velocity.length(),
            driver: vehicle.driver,
            grounded: vehicle.grounded.iter().any(|grounded| *grounded),
            target: balance::lean_target(desc, lateral, velocity.length(), grip, g),
        };
        let hold = vehicle.balance.step(desc, &situation)?;
        vehicle.lean_target = hold;
        let props = root.mass_properties();
        let inverse = props.effective_world_inv_inertia;
        let inverse = Mat3::from_cols(
            Vec3::new(inverse.m11, inverse.m12, inverse.m13),
            Vec3::new(inverse.m12, inverse.m22, inverse.m23),
            Vec3::new(inverse.m13, inverse.m23, inverse.m33),
        );
        let along = lean.axis.dot(inverse * lean.axis);
        if along.is_nan() || along <= 0.0 {
            return None;
        }
        let root_handle = vehicle.bodies[0];
        let (sum, count) = (0..vehicle.wheels.len())
            .filter(|&index| vehicle.grounded[index] && vehicle.carriers[index] == root_handle)
            .fold((Vec3::ZERO, 0.0), |(sum, n), index| {
                (sum + vehicle.contacts[index].point, n + 1.0)
            });
        let arm = if count > 0.0 {
            let arm = props.world_com - sum / count;
            arm - lean.axis * arm.dot(lean.axis)
        } else {
            Vec3::ZERO
        };
        let own = 1.0 / along;
        let mass = root.mass();
        let inertia = own + mass * arm.length_squared();
        let rate = root.angvel().dot(lean.axis);
        let moment = balance::correction(desc, hold, lean.angle, rate, inertia);
        // Tombé, on le relève : il repose sur son cadre, dont le point d'appui n'est pas connu ; le moment se pose en
        // couple seul.
        if vehicle.balance.fallen {
            return Some(Roll {
                torque: lean.axis * moment,
                force: Vec3::ZERO,
                center: props.world_com,
            });
        }
        let alpha = moment / inertia;
        Some(Roll {
            torque: lean.axis * (own * alpha),
            force: lean.axis.cross(arm) * (mass * alpha),
            center: props.world_com,
        })
    }

    /// Lance le rayon de chaque roue : compression, charge, plan de contact et vitesses du contact,
    /// freins ; remplit `drives` et `contacts`, et pousse les impulsions de suspension.
    fn cast_wheels(
        &self,
        vehicle: &mut Vehicle,
        input: &VehicleInput,
        brake: f32,
        angle: f32,
        dt: f32,
    ) {
        let own = &vehicle.bodies;
        // R-1051 : ni sa propre assembly, ni les capteurs ; les proxies d'entités, par son filtre.
        let predicate = |_: ColliderHandle, collider: &Collider| {
            !collider
                .parent()
                .is_some_and(|parent| own.contains(&parent))
        };
        let filter = RapierQueryFilter {
            flags: QueryFilterFlags::EXCLUDE_SENSORS,
            groups: Some(vehicle.groups.without_entity_proxies().to_rapier()),
            exclude_collider: None,
            exclude_rigid_body: None,
            predicate: Some(&predicate),
        };
        let pipeline = self.query_pipeline(filter);
        let desc = &vehicle.desc;
        // Le solveur TGS de Rapier intègre la gravité en `k` sous-itérations : la position avance à la
        // vitesse moyenne du sous-pas, `v + g·dt·(k + 1) / 2k`, pas à sa vitesse finale. C'est elle que
        // le pneu annule, sans quoi un véhicule freiné remonterait ou descendrait la pente.
        let iterations = self
            .inner
            .integration_parameters
            .num_solver_iterations
            .max(1) as f32;
        let gravity = self.inner.gravity * ((iterations + 1.0) / (2.0 * iterations));

        for index in 0..vehicle.wheels.len() {
            let retract = vehicle.retract(index);
            let wheel = &desc.wheels[index];
            let state = &mut vehicle.wheels[index];
            let drive = &mut vehicle.drives[index];
            let contact = &mut vehicle.contacts[index];
            *contact = Contact::default();
            drive.grounded = false;
            drive.load = 0.0;
            drive.ground_speed = 0.0;
            drive.slip_lat = 0.0;
            // Les freins d'abord : une roue en l'air se freine aussi.
            drive.brake = brakes::pedal_torque(&desc.brakes, vehicle.front[index], brake);
            drive.hold = if wheel.flags & wheel_flags::HANDBRAKE != 0 {
                brakes::handbrake_torque(&desc.brakes, input.handbrake)
            } else {
                0.0
            };
            // R-1053 : une roue que la tôle enfoncée a grippée ne tourne plus.
            if vehicle.follow.jammed.get(index) == Some(&true) {
                drive.hold += JAM_HOLD_TORQUE;
            }
            vehicle.grounded[index] = false;
            let Some(body) = self.inner.bodies.get(vehicle.carriers[index]) else {
                continue;
            };
            let props = body.mass_properties();
            let inverse = props.effective_world_inv_inertia;
            drive.carrier_mass = body.mass();
            drive.carrier_inv_inertia = Mat3::from_cols(
                Vec3::new(inverse.m11, inverse.m12, inverse.m13),
                Vec3::new(inverse.m12, inverse.m22, inverse.m23),
                Vec3::new(inverse.m13, inverse.m23, inverse.m33),
            );
            let center_local =
                vehicle.centers[index] + FollowShift::at(&vehicle.follow.wheels, index);
            let steer = if wheel.flags & wheel_flags::STEERED != 0 {
                vehicle.geometry.wheel_angle(
                    desc.steering.ackermann,
                    angle,
                    center_local.x,
                    center_local.z,
                )
            } else {
                0.0
            };
            // CAP-100 : une roue qui se range se remet droite, et son centre suit sa jambe ; les autres gardent leur calcul.
            let (steer, center_local) = match retract {
                Some((spec, position)) => (
                    steer * (1.0 - position),
                    spec.center(center_local, position),
                ),
                None => (steer, center_local),
            };
            state.steer_angle = steer;
            let pose = body.position();
            let rotation: Quat = pose.rotation;
            let up = rotation * Vec3::Y;
            // D7 : le braquage tourne l'avant de la roue autour de son haut, positif à droite.
            let forward = rotation * (Quat::from_rotation_y(-steer) * Vec3::NEG_Z);
            let center = pose.translation + rotation * center_local;
            let anchor = center + up * vehicle.anchor_heights[index];
            let down = -up;
            let length = suspension::ray_length(&wheel.suspension, wheel.radius);
            state.anchor = anchor;

            // CAP-100 : rangée, la roue ne touche plus rien ; elle est en l'air, quoi qu'il y ait sous sa trappe.
            let stowed = retract.is_some_and(|(_, position)| position >= 1.0);
            let hit = if stowed {
                None
            } else {
                pipeline.cast_ray_and_get_normal(&Ray::new(anchor, down), length, true)
            };
            let Some((collider, hit)) = hit else {
                // 12.2, étape 5 : en l'air, seule la traînée de rotation s'applique.
                state.on_ground = false;
                state.material = None;
                state.compression =
                    suspension::compression(&wheel.suspension, wheel.radius, length);
                state.load = 0.0;
                state.slip_long = 0.0;
                state.slip_lat = 0.0;
                state.reach = anchor + down * length;
                continue;
            };
            let point = anchor + down * hit.time_of_impact;
            // Un rayon né dans un solide n'a pas de normale.
            let normal = if hit.normal.length_squared() > 0.5 {
                hit.normal
            } else {
                up
            };
            state.on_ground = true;
            state.reach = point;

            let ground = self
                .inner
                .colliders
                .get(collider)
                .and_then(Collider::parent)
                .and_then(|parent| self.inner.bodies.get(parent).map(|ground| (parent, ground)));
            // ADR-216 D6 : une surface mobile ajoute sa vitesse à celle du corps touché, sur une face qui entraîne.
            let belt = self
                .surface_velocity_at(collider, normal)
                .unwrap_or(Vec3::ZERO);
            let ground_at = |at: Vec3| {
                ground.map_or(Vec3::ZERO, |(_, ground)| ground.velocity_at_point(at)) + belt
            };

            // ADR-217 D8 : la masse de référence est celle du corps à vide ; une charge portée enfonce la suspension.
            let unloaded = self
                .body_unloaded_mass(BodyId::from_handle(vehicle.carriers[index]))
                .unwrap_or_else(|| body.mass());
            let mass_ref = unloaded / vehicle.sharing[index];
            let compression =
                suspension::compression(&wheel.suspension, wheel.radius, hit.time_of_impact);
            let approach = (body.velocity_at_point(anchor) - ground_at(point)).dot(down);
            let rate = suspension::compression_rate(&wheel.suspension, approach);
            let load = suspension::force(&wheel.suspension, mass_ref, compression, rate);
            state.compression = compression;
            state.load = load;

            // Le plan de contact : l'avant de la roue projeté, puis sa droite. La vitesse du contact
            // compte la gravité du sous-pas : un pneu qui tient le véhicule sur une pente la reprend
            // dans le même sous-pas, sans laisser de dérive.
            let tangent = (forward - normal * forward.dot(normal)).normalize_or_zero();
            let right = tangent.cross(normal);
            let relative = body.velocity_at_point(point) - ground_at(point)
                + gravity * body.gravity_scale() * dt;
            let v_long = relative.dot(tangent);
            let v_lat = relative.dot(right);
            let slip_lat = tire::slip_lat(v_lat, v_long);
            state.slip_lat = slip_lat;

            // R-1070 : le matériau de la surface touchée multiplie le coefficient du pneu.
            // ADR-180 D2 : sur un champ de hauteurs, le matériau de la cellule touchée.
            let material = self
                .cell_materials
                .get(&collider)
                .zip(self.inner.colliders.get(collider))
                .map(|(cells, field)| cells.at(point - field.translation()))
                .or_else(|| self.collider_materials.get(&collider).copied());
            drive.grounded = true;
            state.material = material
                .map(|m| m.index)
                .filter(|&index| index != ax_model::dm::physics::NO_MATERIAL);
            drive.load = load;
            // ADR-176 D4 : un pneu usé adhère moins ; l'usure agit ici, sur ce que le matériau laisse, et jamais sur la
            // description du pneu, que les réglages d'une instance refont à chaque pas (ADR-167 D6).
            let worn = (1.0 - state.wear as f32 * wheel.wear_grip_loss).clamp(0.0, 1.0);
            // ADR-176 D5 : sur route mouillée, le matériau (`wet`) et le pneu (`wet_grip`) disent ce qui reste ; un pneu pluie
            // (au-delà de 1) rend ce que le matériau ôte. Le mouillé est celui du véhicule : sous un toit, il ne glisse pas.
            let damp = 1.0
                - vehicle.wet as f32
                    * (1.0 - (material.map_or(1.0, |m| m.wet) * wheel.wet_grip).min(1.0));
            // ADR-214 D3 : l'adhérence qu'une zone d'un mod donne au sol en ce point (un orage, du verglas).
            let zone_grip = if self.zones().is_empty() {
                1.0
            } else {
                self.environment_at(point).grip
            };
            drive.surface = material.map_or(1.0, |m| m.friction) * worn * damp * zone_grip;
            drive.ground_speed = v_long;
            drive.lateral_speed = v_lat;
            drive.slip_lat = slip_lat;
            drive.tangent = tangent;
            drive.right = right;
            drive.offset = point - props.world_com;
            vehicle.grounded[index] = true;
            *contact = Contact {
                point,
                normal,
                tangent,
                right,
                ground_speed: v_long,
                ground: ground
                    .filter(|(_, ground)| ground.is_dynamic())
                    .map(|(parent, _)| parent),
                mass_ref,
                rolling: material.map_or(0.0, |m| m.rolling_friction),
                touched: Some(collider),
                release: ground.map_or(0.0, |(_, ground)| {
                    (ground_at(point) - body.velocity_at_point(point)).dot(normal)
                        + suspension::release_speed(
                            &wheel.suspension,
                            mass_ref,
                            compression,
                            inverse_effective_mass_term(Some(ground), point, normal),
                        )
                }),
            };
        }
        transfer_anti_roll(vehicle);
        // Les charges établies, anti-roulis compris : la résistance au roulement, puis les impulsions de suspension.
        for index in 0..vehicle.wheels.len() {
            if !vehicle.drives[index].grounded {
                continue;
            }
            let wheel = &vehicle.desc.wheels[index];
            let contact = vehicle.contacts[index];
            let drive = &mut vehicle.drives[index];
            let load = drive.load;
            vehicle.wheels[index].load = load;
            drive.hold += brakes::rolling_torque(contact.rolling, load, wheel.radius);
            let suspension_impulse = contact.normal * load * dt;
            let at = vehicle.load_point(index);
            vehicle
                .impulses
                .push((vehicle.carriers[index], suspension_impulse, at));
            if let Some(ground) = contact.ground {
                vehicle.pushes.push(Push {
                    carrier: (vehicle.carriers[index], at),
                    ground,
                    impulse: -suspension_impulse,
                    point: contact.point,
                    gain: contact.release,
                });
            }
            vehicle.supports.push(Support {
                carrier: vehicle.carriers[index],
                slot: index as u32,
                touched: contact
                    .touched
                    .map_or(SupportGround::World, SupportGround::Collider),
                point: contact.point,
                normal: contact.normal,
                radius: wheel.radius,
                load,
                rest: contact.mass_ref * self.inner.gravity.length(),
            });
        }
        Self::count_suspension(vehicle, dt);
    }

    /// Les impulsions de suspension du sous-pas changent elles aussi la vitesse de chaque contact, par
    /// la translation et la rotation de leur corps : le pneu les compte. Sans elles, il annulerait la
    /// vitesse de son contact en partie par un tangage que les ressorts défont aussitôt, et un véhicule
    /// freiné glisserait le long d'une pente.
    ///
    /// Le glissement d'essai qui en sort (`drive.slip_lat`) borne l'impulsion latérale de R-1075 : celle que le
    /// pneu devrait donner pour arrêter son contact de côté. Il n'est pas le glissement du contact : penché, un
    /// deux-roues reçoit de sa suspension, par le roulis, une vitesse latérale au contact que le pneu annule dans
    /// le même sous-pas, et ce glissement d'essai valait dix fois celui du contact (0,21 rad pour 0,022, à 3 m/s,
    /// guidon 0,5). Le rapport de la roue garde le glissement du contact en début de sous-pas (T-386).
    fn count_suspension(vehicle: &mut Vehicle, dt: f32) {
        let count = vehicle.wheels.len();
        for index in 0..count {
            let drive = vehicle.drives[index];
            if !drive.grounded {
                continue;
            }
            let center = vehicle.contacts[index].point - drive.offset;
            let mut linear = Vec3::ZERO;
            let mut angular = Vec3::ZERO;
            for other in 0..count {
                if !vehicle.drives[other].grounded
                    || vehicle.carriers[other] != vehicle.carriers[index]
                {
                    continue;
                }
                let impulse = vehicle.contacts[other].normal * vehicle.drives[other].load * dt;
                linear += impulse / drive.carrier_mass.max(f32::EPSILON);
                angular +=
                    drive.carrier_inv_inertia * (vehicle.load_point(other) - center).cross(impulse);
            }
            let along = |direction: Vec3| {
                direction.dot(linear) + drive.offset.cross(direction).dot(angular)
            };
            let wheel = &mut vehicle.drives[index];
            wheel.ground_speed += along(drive.tangent);
            wheel.lateral_speed += along(drive.right);
            wheel.slip_lat = tire::slip_lat(wheel.lateral_speed, wheel.ground_speed);
            vehicle.contacts[index].ground_speed = wheel.ground_speed;
        }
    }
}

/// Le rapport d'un véhicule figé (ADR-183 D3) : rien ne tourne, ses réserves, son rapport engagé et sa chute restent.
fn still_report(vehicle: &Vehicle) -> VehicleReport {
    let mut flags = 0;
    if vehicle.driver {
        flags |= vehicle_report_flags::DRIVER;
    }
    if vehicle.balance.fallen {
        flags |= vehicle_report_flags::FALLEN;
    }
    VehicleReport {
        handle: vehicle.assembly,
        rpm: 0.0,
        load: 0.0,
        gear: vehicle.gearbox.gear(),
        flags,
        lean_target: 0,
        steer: vehicle.steering.position(),
        stores: vehicle.energy.stores.map(|store| store as f32),
        motor_rpm: Default::default(),
        motor_power: Default::default(),
    }
}
