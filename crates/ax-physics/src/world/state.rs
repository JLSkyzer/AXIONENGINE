//! L'état complet d'une assembly vivante (ADR-168 D1) : ce que le serveur exporte à chaque tick pour corriger le client
//! qui prédit, et ce que ce client restaure avant de rejouer ses entrées (R-1682).
//!
//! Un bloc **opaque pour Java** : le serveur l'écrit, le canal le porte tel quel, le client le rend au natif. Il est
//! versionné et petit-boutiste, ses longueurs fixes, et toute lecture le valide : comptes égaux à ceux de l'assembly
//! vivante, valeurs finies, quaternions normés (R-1650, R-1693).
//!
//! ```text
//! en-tête    32 o : version u16 | drapeaux u16 (bit 0 : véhicule, bit 1 : marcheur) | corps u16 | joints u16 |
//!            roues u16 | couplages u16 (ADR-201 D1) | propulseurs u16 (ADR-204 D3) | chenilles u16 (ADR-217) |
//!            bogies u16 (ADR-218 D9) | pattes u16 (ADR-219 D8) | surfaces à incidence u16 (ADR-214 D4, version 12) |
//!            enveloppes u16 (ADR-214 D7, version 12 prolongée : ce `u16` était à zéro) | surfaces mobiles u16
//!            (ADR-216 D6, version 12 réunie) | températures u16 (ADR-214 D6, version 14) | exclusions u16 (ADR-214 D10,
//!            version 15) | 2 o à 0 : 32 o en tout depuis la version 12 réunie (24 en version 11)
//! corps      64 o chacun, dans l'ordre de l'assembly : position monde f64×3 | rotation f32×4 | vitesse f32×3 |
//!            vitesse angulaire f32×3
//! joints     24 o chacun, dans l'ordre de la definition : rompu u8 | moteur u8 (bit 0 : commandé, bit 1 : il tient sa
//!            position) | 2 o à 0 | position (rampe ou position tenue), cible, vitesse, force commandées f32×4 |
//!            4 o à 0 (ADR-216 D3)
//! couplages   8 o chacun, dans l'ordre de la definition : écart de position f32 (radians ou blocs) | 4 o à 0
//!            (ADR-201 D1 : ce que la correction de dérive de chaque couplage a encore à ramener)
//! véhicule  120 o : entrée (accélérateur, frein, direction, embrayage, frein à main f32 | rapport i8 | drapeaux u8) |
//!            conducteur u8 | contact tenu u8 (ADR-176 D1) | régime f32 | boîte (rang i8, cible i8) |
//!            moteur (phase u8, contact du pas précédent u8) | minuteur f32 | maintien f32 | direction f32 | patinage f32 |
//!            charge f32 | temps restant au démarreur f32 | réserves f64×4 (ADR-176 D3, ADR-182) |
//!            mouillé f64 (ADR-176 D5) | prolongateur u8 (ADR-182 D4) | tombé u8 (ADR-215 D5) | 2 o à 0 |
//!            vitesse de l'arbre des propulseurs f32 (ADR-204 D3) | tangage, roulis, lacet f32 | commandes 9 à 16 u8 | 3 o à 0
//!            (ADR-208 D3) : 120 o en tout
//! roues      40 o chacune : rotation, compression, braquage, charge, glissement long, glissement latéral, couple
//!            posé f32 | contact u8 | 3 o à 0 | usure f64 (ADR-176 D4)
//! propulseurs 8 o chacun, dans l'ordre de la definition (ADR-204 D3) : niveau suivi f32 | commande posée f32
//! chenilles  8 o chacune, dans l'ordre de la definition (ADR-217 D3) : vitesse de rotation du barbotin f32 | 4 o à 0
//! marcheur  56 o, s'il a des pattes (ADR-219 D8, 24 o avant la tranche 6) : allure u8 (255 : aucune) | au repos u8 |
//!            tombé u8 | arrêté u8 | phase f32 | sens arrêté f32×3 | 4 o à 0 | pas de côté commandé f32 | hauteur
//!            commandée f32 | allure imposée u8 (255 : libre) | 3 o à 0 | hauteur du corps f32 | durée couché f32 |
//!            avance commandée f32 | virage commandé f32 (NaN : celui du conducteur) | 4 o à 0
//! pattes    88 o chacune, dans l'ordre de la definition (48 o avant la tranche 6) : étape u8 (bit 0 en appui, bit 1 au
//!            sol, bit 2 se pose sur un sol, bit 3 un pied est imposé, bit 4 un pas imposé est en cours, bit 5 il
//!            rentre, bit 6 posé par ce pas) | pas refusé u8 (0 aucun, 1 vide, 2 trop haut, 3 trop bas, 4 trop raide) |
//!            2 o à 0 | pied, cible, point levé f32×3 chacun, au repère du corps qui porte la patte | frottement f32 |
//!            4 o à 0 | pied imposé, départ et arrivée du pas imposé f32×3 chacun | avancement du pas imposé f32
//! surfaces    8 o chacune, dans l'ordre de la definition (ADR-214 D4, version 12) : braquage f32, en rad | 4 o à 0
//! enveloppes  8 o chacune, dans l'ordre de la definition (ADR-214 D7) : température de son gaz f32, en K, positive |
//!            4 o à 0 ; comme toute entrée du bloc, un multiple de 8 octets, que Java exige du bloc entier
//! températures 8 o chacune, dans l'ordre de la definition : celle du moteur, puis de chaque propulseur déclaré (ADR-214 D6,
//!            version 14) : température f32, en K | 4 o à 0
//! escamotage  8 o par roue, dans l'ordre de la definition (CAP-100, ADR-228, version 16), ou rien si toutes les roues sont
//!            sorties et y restent : position f32 | commande f32, dans [0, 1]
//! bogies      8 o chacun, dans l'ordre de la definition (ADR-218 D9) : déraillé u8 | 3 o à 0 | parcours f32 ; sa
//!            place sur la voie se retrouve depuis la pose de son corps
//! surfaces mobiles 8 o chacune, dans l'ordre de `moving_surfaces` de la definition (ADR-216 D6), véhicule ou non :
//!            commande f32, dans [-1, 1] | 4 o à 0
//! exclusions  24 o chacune, dans l'ordre des clés de paire (ADR-214 D10, version 15) : assembly partenaire (index u32,
//!            génération u32) | marge f32, dans [0, 64] | ticks dégagés requis u16 | ticks au plus u16 | ticks dégagés
//!            comptés u16 | ticks écoulés u16 | 4 o à 0
//! ```
//!
//! Le bloc ne porte ni les paramètres réglés (ADR-167 D6), que Java renvoie, ni l'état de contact que rapier garde d'un
//! pas à l'autre : un rejeu depuis un état restauré reste proche de la course d'origine, sans lui être identique au bit
//! près (précisions d'ADR-168).

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::vehicle::{native_input_flags, VehicleInput, MAX_STORES};
use ax_vehicle::energy::EnergyState;
use ax_vehicle::engine::{EnginePhase, EngineState};

use super::PhysicsWorld;
use crate::body::BodyId;
use crate::joint::JointDrive;
use ax_model::dm::handle::Handle;

/// Version du format : 16 depuis l'escamotage des roues (CAP-100, ADR-228), compté dans les deux derniers octets de l'en-tête ; 15 depuis les paires d'assemblies dont la collision est écartée (ADR-214 D10), comptées dans les quatre derniers octets de l'en-tête ; 14 depuis la température du moteur et des propulseurs (ADR-214 D6), comptée dans l'en-tête de 32 octets ; 13 depuis la commande d'un marcheur et les pas qu'elle impose (ADR-219 D8, D9, tranche 6) ; 12 depuis le braquage de chaque surface à incidence (ADR-214 D4), la température des enveloppes (ADR-214 D7) et la commande des surfaces mobiles (ADR-216 D6), comptés dans un en-tête de 32 octets ; 11 depuis la vitesse de la bande de chaque chenille (ADR-217 D3), les bogies d'un véhicule sur rails (ADR-218 D9), les pattes d'un marcheur (ADR-219 D8) et l'en-tête de 24 octets ; 10 depuis la consigne des moteurs de joints (ADR-216) et l'état « tombé » de l'équilibre
/// (ADR-215 D5) ; 9 depuis le tangage, le roulis, le lacet et les commandes 9 à 16 de l'entrée (ADR-208 D3) ; 8
/// depuis les propulseurs (ADR-204 D3).
pub const STATE_VERSION: u16 = 16;
/// Octets de l'en-tête (24 depuis la version 11 : chenilles, bogies et pattes ; 32 depuis la version 12 : surfaces à
/// incidence, enveloppes et surfaces mobiles).
pub const HEADER_BYTES: usize = 32;
/// Octets d'un corps.
pub const BODY_BYTES: usize = 64;
/// Octets d'un joint.
pub const JOINT_BYTES: usize = 24;
/// Octets d'un couplage (ADR-201 D1).
pub const COUPLING_BYTES: usize = 8;
/// Octets de l'état du véhicule, roues à part.
pub const VEHICLE_BYTES: usize = 120;
/// Octets d'une roue.
pub const WHEEL_BYTES: usize = 40;
/// Octets de l'escamotage d'une roue (CAP-100).
pub const RETRACTION_BYTES: usize = 8;
/// Octets d'un propulseur (ADR-204 D3).
pub const THRUSTER_BYTES: usize = 8;
/// Octets d'une chenille (ADR-217 D3).
pub const TRACK_BYTES: usize = 8;
/// Octets d'un bogie (ADR-218 D9).
pub const BOGIE_BYTES: usize = 8;
/// Octets de l'état d'un marcheur, pattes à part (ADR-219 D8).
pub const WALKER_BYTES: usize = 56;
/// Octets d'une patte (ADR-219 D8).
pub const LEG_BYTES: usize = 88;
/// Octets d'une surface à incidence (ADR-214 D4).
pub const SURFACE_BYTES: usize = 8;
/// Le plus de surfaces à incidence (ADR-214 D4).
const MAX_FOILS: usize = ax_model::dm::vehicle::MAX_FOILS;
/// Octets d'une enveloppe (ADR-214 D7).
pub const ENVELOPE_BYTES: usize = 8;
/// Le plus d'enveloppes (ADR-214 D7).
const MAX_ENVELOPES: usize = ax_model::dm::vehicle::MAX_ENVELOPES;
/// Octets d'une température du moteur ou d'un propulseur (ADR-214 D6).
pub const THERMAL_BYTES: usize = 8;
/// Le plus de températures (ADR-214 D6).
const MAX_THERMALS: usize = ax_model::dm::vehicle::MAX_THERMALS;
/// Octets d'une surface mobile (ADR-216 D6).
pub const MOVING_SURFACE_BYTES: usize = 8;
/// Drapeau d'en-tête : le véhicule a des pattes.
const FLAG_LEGS: u16 = 2;
/// Le plus de pattes (ADR-219 D1).
const MAX_LEGS: usize = ax_model::dm::vehicle::MAX_LEGS;
/// Drapeau d'en-tête : l'assembly est un véhicule.
const FLAG_VEHICLE: u16 = 1;
/// Drapeaux du moteur d'un joint : il est commandé ; il tient sa position.
const JOINT_DRIVEN: u8 = 1;
const JOINT_HOLDING: u8 = 2;
/// Écart toléré du carré de la norme d'un quaternion à 1.
const UNIT_TOLERANCE: f32 = 1e-3;
/// Les plus grands comptes que le format porte (R-190 : 64 corps, 128 joints ; R-1052 : 32 roues).
const MAX_BODIES: usize = 64;
const MAX_JOINTS: usize = 128;
const MAX_WHEELS: usize = 32;
const MAX_COUPLINGS: usize = crate::joint::MAX_COUPLINGS;
const MAX_THRUSTERS: usize = ax_model::dm::vehicle::MAX_THRUSTERS;
const MAX_TRACKS: usize = ax_model::dm::tracks::MAX_TRACKS;
const MAX_BOGIES: usize = super::rails::MAX_BOGIES;
const MAX_MOVING_SURFACES: usize = ax_model::dm::surfaces::MAX_MOVING_SURFACES;
/// Octets d'une paire écartée (ADR-214 D10).
pub const EXCLUSION_BYTES: usize = 24;
/// Le plus de paires écartées qu'un état d'assembly porte : ce qu'il y a de plus, il ne le dit pas.
pub const MAX_EXCLUSIONS: usize = 64;

/// Le plus grand bloc possible, en octets : de quoi borner toute lecture.
pub const MAX_STATE_BYTES: usize = HEADER_BYTES
    + MAX_BODIES * BODY_BYTES
    + MAX_JOINTS * JOINT_BYTES
    + MAX_COUPLINGS * COUPLING_BYTES
    + VEHICLE_BYTES
    + MAX_WHEELS * WHEEL_BYTES
    + MAX_THRUSTERS * THRUSTER_BYTES
    + MAX_TRACKS * TRACK_BYTES
    + WALKER_BYTES
    + MAX_LEGS * LEG_BYTES
    + MAX_FOILS * SURFACE_BYTES
    + MAX_ENVELOPES * ENVELOPE_BYTES
    + MAX_THERMALS * THERMAL_BYTES
    + MAX_WHEELS * RETRACTION_BYTES
    + MAX_BOGIES * BOGIE_BYTES
    + MAX_MOVING_SURFACES * MOVING_SURFACE_BYTES
    + MAX_EXCLUSIONS * EXCLUSION_BYTES;

/// Pourquoi un état ne se lit pas, ou ne se pose pas.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StateError {
    /// Plus court que ses comptes ne le disent, ou plus long.
    Length,
    /// Une version que ce natif ne connaît pas.
    Version(u16),
    /// Un compte au-delà de ce que le format porte.
    TooLarge,
    /// Une valeur non finie.
    NotFinite,
    /// Un quaternion qui n'est pas unitaire.
    Rotation,
    /// L'assembly n'existe pas dans ce pilote.
    UnknownAssembly,
    /// Les comptes ne sont pas ceux de l'assembly vivante.
    Mismatch,
    /// Un joint intact dans l'état est rompu ici : il ne se recoud pas, l'assembly se recrée.
    Irreconcilable,
}

/// Un corps vivant : sa pose dans le monde, ses vitesses.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LiveBody {
    /// Position monde, en blocs.
    pub position: DVec3,
    /// Orientation, unitaire.
    pub rotation: Quat,
    /// Vitesse, en m/s.
    pub linvel: Vec3,
    /// Vitesse angulaire, en rad/s.
    pub angvel: Vec3,
}

/// L'état interne d'une roue, d'un pas au suivant.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WheelSnapshot {
    /// Vitesse de rotation, en rad/s.
    pub spin_speed: f32,
    /// Compression, de 0 à 1.
    pub compression: f32,
    /// Braquage, en radians.
    pub steer_angle: f32,
    /// Force de suspension, en newtons.
    pub load: f32,
    /// Glissement longitudinal.
    pub slip_long: f32,
    /// Glissement latéral, en radians.
    pub slip_lat: f32,
    /// Couple posé par les contrôleurs (R-1082), en N·m.
    pub torque: f32,
    /// Le rayon touchait le sol.
    pub on_ground: bool,
    /// Usure du pneu, dans [0, 1] (ADR-176 D4).
    pub wear: f64,
}

/// L'état interne d'un propulseur, d'un pas au suivant (ADR-204 D3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ThrusterSnapshot {
    /// Le niveau suivi d'un propulseur direct, signé, dans [-1, 1] ; 0 pour un mené par l'arbre.
    pub level: f32,
    /// La commande que Java a posée (`SET_THRUSTERS`), dans [-1, 1].
    pub command: f32,
}

/// L'état d'une patte d'un marcheur (ADR-219 D8). Les points sont au repère du corps qui la porte : un client dont
/// l'origine flottante n'est pas celle du serveur les relit justes, aux poses des corps restaurées.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FootSnapshot {
    /// En appui.
    pub stance: bool,
    /// En appui sur un sol.
    pub on_ground: bool,
    /// Le pied en vol se posera sur un sol.
    pub landing: bool,
    /// Le dernier pas refusé.
    pub refused: Option<ax_vehicle::legs::FootholdRefusal>,
    /// Le pied, la cible et le point levé, au repère du corps porteur.
    pub foot: Vec3,
    /// La cible.
    pub target: Vec3,
    /// Le point levé.
    pub liftoff: Vec3,
    /// Le frottement sous le pied.
    pub friction: f32,
    /// Le point d'appui que la commande impose (tranche 6), au repère du corps porteur.
    pub order: Option<Vec3>,
    /// Le pas imposé : en cours (`led`), de retour à son point neutre (`returning`), posé sur un sol à l'arrivée
    /// (`planted`), son avancement, ses deux points au repère du corps porteur.
    pub led: bool,
    /// Voir `led`.
    pub returning: bool,
    /// Voir `led`.
    pub planted: bool,
    /// Voir `led`.
    pub led_progress: f32,
    /// Voir `led`.
    pub led_from: Vec3,
    /// Voir `led`.
    pub led_to: Vec3,
}

/// L'état des pattes d'un marcheur (ADR-219 D8).
#[derive(Debug, Clone, PartialEq)]
pub struct LegsSnapshot {
    /// L'allure en cours.
    pub gait: Option<u8>,
    /// La phase du cycle, dans [0, 1).
    pub phase: f32,
    /// Au repos.
    pub resting: bool,
    /// Tombé (D4).
    pub fallen: bool,
    /// Le sens où un pas refusé arrête la marche.
    pub blocked: Option<Vec3>,
    /// L'avance et le virage commandés à la place du conducteur, aucun : le sien (tranche 6).
    pub forward: Option<f32>,
    /// Voir `forward`.
    pub turn: Option<f32>,
    /// La commande de pas de côté et de hauteur, l'allure imposée (tranche 6).
    pub strafe: f32,
    /// Voir `strafe`.
    pub height_command: f32,
    /// Voir `strafe`.
    pub forced_gait: Option<u8>,
    /// La hauteur du corps au-dessus du repos, en mètres.
    pub height: f32,
    /// Depuis combien de secondes le marcheur tombé est immobile.
    pub down_time: f32,
    /// Chaque patte, dans l'ordre de la definition.
    pub feet: Vec<FootSnapshot>,
}

/// L'état interne d'un véhicule, d'un pas au suivant.
#[derive(Debug, Clone, PartialEq)]
pub struct VehicleSnapshot {
    /// L'entrée tenue.
    pub input: VehicleInput,
    /// Le siège `driver` est occupé.
    pub driver: bool,
    /// Vitesse du moteur, en rad/s.
    pub engine_speed: f32,
    /// La boîte : rang engagé, rang visé, temps restant au changement, maintien.
    pub gearbox: (i8, i8, f32, f32),
    /// Position de la direction, dans [-1, 1].
    pub steering: f32,
    /// Pire patinage des roues motrices au sous-pas précédent.
    pub traction_slip: f32,
    /// Charge du moteur au dernier sous-pas.
    pub load: f32,
    /// L'état du moteur : arrêté, démarreur, tournant (ADR-176 D1).
    pub engine: EngineState,
    /// Le contenu des réserves (ADR-176 D3, ADR-182) ; zéro sans énergie déclarée.
    pub energy: EnergyState,
    /// Le mouillé de la route sous le véhicule, dans [0, 1] (ADR-176 D5).
    pub wet: f64,
    /// Le prolongateur d'autonomie charge : sa réserve est passée sous son seuil bas et n'a pas encore atteint le haut
    /// (ADR-182 D4).
    pub generating: bool,
    /// La vitesse propre de l'arbre des propulseurs, en rad/s, quand aucune roue n'est motrice (ADR-204 D3).
    pub shaft_speed: f32,
    /// L'équilibre a lâché : le véhicule est tombé (ADR-215 D5).
    pub fallen: bool,
    /// Chaque roue, dans l'ordre de la definition.
    pub wheels: Vec<WheelSnapshot>,
    /// Chaque propulseur, dans l'ordre de la definition (ADR-204 D3).
    pub thrusters: Vec<ThrusterSnapshot>,
    /// La vitesse de rotation du barbotin de chaque chenille, en rad/s, dans l'ordre de la definition (ADR-217 D3).
    pub tracks: Vec<f32>,
    /// Ses pattes, s'il en a de montées (ADR-219 D8).
    pub legs: Option<LegsSnapshot>,
    /// Le braquage de chaque surface à incidence, en rad, dans l'ordre de la definition (ADR-214 D4).
    pub surfaces: Vec<f32>,
    /// L'escamotage de chaque roue, dans l'ordre de la definition (CAP-100) ; vide : toutes sorties, sans commande.
    pub retractions: Vec<super::vehicles::Retraction>,
    /// La température du gaz de chaque enveloppe, en K, dans l'ordre de la definition (ADR-214 D7).
    pub envelopes: Vec<f32>,
    /// La température du moteur et des propulseurs déclarés, en K, dans l'ordre de la definition (ADR-214 D6) ; 0 : pas
    /// encore posée.
    pub thermals: Vec<f32>,
}

/// L'état d'un joint d'une assembly : rompu ou non, et ce que son moteur commandé tient (ADR-216).
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct JointSnapshot {
    /// Il est rompu.
    pub broken: bool,
    /// Son moteur commandé ; `None` s'il suit la definition.
    pub drive: Option<JointDrive>,
}

/// L'état complet d'une assembly.
#[derive(Debug, Clone, PartialEq)]
pub struct AssemblyState {
    /// Ses corps, dans l'ordre de l'assembly (racine d'abord).
    pub bodies: Vec<LiveBody>,
    /// Chacun de ses joints, dans l'ordre de la definition.
    pub joints: Vec<JointSnapshot>,
    /// L'écart de position de chacun de ses couplages, dans l'ordre de la definition (ADR-201 D1) : sans lui, un client qui
    /// restaure tiendrait la position qu'il trouve, et sa correction de dérive ne serait pas celle du serveur.
    pub couplings: Vec<f32>,
    /// Son véhicule, s'il en est un.
    pub vehicle: Option<VehicleSnapshot>,
    /// Ses bogies, dans l'ordre de la definition (ADR-218 D9).
    pub bogies: Vec<super::rails::BogieSnapshot>,
    /// La commande de chacune de ses surfaces mobiles, dans l'ordre de la definition (ADR-216 D6).
    pub moving_surfaces: Vec<f32>,
    /// Les paires dont elle est une extrémité et dont la collision est écartée (ADR-214 D10), dans l'ordre des clés.
    pub exclusions: Vec<ExclusionSnapshot>,
}

/// Une paire d'assemblies dont la collision est écartée, vue d'une de ses extrémités (ADR-214 D10).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ExclusionSnapshot {
    /// L'autre assembly de la paire.
    pub partner: Handle,
    /// La marge de dégagement, en blocs.
    pub margin: f32,
    /// Les ticks consécutifs dégagés qui lèvent la paire.
    pub clear_ticks: u16,
    /// Le plus de ticks qu'elle dure.
    pub max_ticks: u16,
    /// Les ticks consécutifs dégagés déjà comptés.
    pub clear: u16,
    /// Les ticks écoulés depuis qu'elle est posée.
    pub age: u16,
}

impl AssemblyState {
    /// Le bloc, dans le format du module.
    #[must_use]
    pub fn encode(&self) -> Vec<u8> {
        let wheels = self
            .vehicle
            .as_ref()
            .map_or(0, |vehicle| vehicle.wheels.len());
        let thrusters = self
            .vehicle
            .as_ref()
            .map_or(0, |vehicle| vehicle.thrusters.len());
        let tracks = self
            .vehicle
            .as_ref()
            .map_or(0, |vehicle| vehicle.tracks.len());
        let legs = self
            .vehicle
            .as_ref()
            .and_then(|vehicle| vehicle.legs.as_ref());
        let surfaces = self
            .vehicle
            .as_ref()
            .map_or(0, |vehicle| vehicle.surfaces.len());
        let envelopes = self
            .vehicle
            .as_ref()
            .map_or(0, |vehicle| vehicle.envelopes.len());
        let thermals = self
            .vehicle
            .as_ref()
            .map_or(0, |vehicle| vehicle.thermals.len());
        let retractions = self
            .vehicle
            .as_ref()
            .map_or(0, |vehicle| vehicle.retractions.len());
        let mut out = Vec::with_capacity(
            HEADER_BYTES
                + self.bodies.len() * BODY_BYTES
                + self.joints.len() * JOINT_BYTES
                + self.couplings.len() * COUPLING_BYTES
                + if self.vehicle.is_some() {
                    VEHICLE_BYTES
                } else {
                    0
                }
                + wheels * WHEEL_BYTES
                + thrusters * THRUSTER_BYTES
                + tracks * TRACK_BYTES
                + legs.map_or(0, |legs| WALKER_BYTES + legs.feet.len() * LEG_BYTES)
                + surfaces * SURFACE_BYTES
                + envelopes * ENVELOPE_BYTES
                + thermals * THERMAL_BYTES
                + retractions * RETRACTION_BYTES
                + self.bogies.len() * BOGIE_BYTES
                + self.moving_surfaces.len() * MOVING_SURFACE_BYTES
                + self.exclusions.len().min(MAX_EXCLUSIONS) * EXCLUSION_BYTES,
        );
        out.extend_from_slice(&STATE_VERSION.to_le_bytes());
        let flags = if self.vehicle.is_some() {
            FLAG_VEHICLE
        } else {
            0
        } | if legs.is_some() { FLAG_LEGS } else { 0 };
        out.extend_from_slice(&flags.to_le_bytes());
        for count in [
            self.bodies.len(),
            self.joints.len(),
            wheels,
            self.couplings.len(),
            thrusters,
            tracks,
            self.bogies.len(),
            legs.map_or(0, |legs| legs.feet.len()),
            surfaces,
            envelopes,
            self.moving_surfaces.len(),
            thermals,
            self.exclusions.len().min(MAX_EXCLUSIONS),
            retractions,
        ] {
            out.extend_from_slice(&u16::try_from(count).unwrap_or(u16::MAX).to_le_bytes());
        }
        for body in &self.bodies {
            for value in body.position.to_array() {
                out.extend_from_slice(&value.to_le_bytes());
            }
            for value in body.rotation.to_array() {
                out.extend_from_slice(&value.to_le_bytes());
            }
            for value in body
                .linvel
                .to_array()
                .into_iter()
                .chain(body.angvel.to_array())
            {
                out.extend_from_slice(&value.to_le_bytes());
            }
        }
        for joint in &self.joints {
            out.push(u8::from(joint.broken));
            out.push(joint.drive.map_or(0, |drive| {
                JOINT_DRIVEN | if drive.holding { JOINT_HOLDING } else { 0 }
            }));
            out.extend_from_slice(&[0; 2]);
            let drive = joint.drive.map_or([0.0; 4], |drive| {
                [drive.position, drive.target, drive.speed, drive.max_force]
            });
            for value in drive {
                out.extend_from_slice(&value.to_le_bytes());
            }
            out.extend_from_slice(&[0; 4]);
        }
        for drift in &self.couplings {
            out.extend_from_slice(&drift.to_le_bytes());
            out.extend_from_slice(&[0; 4]);
        }
        if let Some(vehicle) = &self.vehicle {
            let input = &vehicle.input;
            for value in [
                input.throttle,
                input.brake,
                input.steer,
                input.clutch,
                input.handbrake,
            ] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            out.push(input.gear.to_le_bytes()[0]);
            out.push(input.flags.to_le_bytes()[0]);
            out.push(u8::from(vehicle.driver));
            // Le contact tenu : l'entrée rejouée le garde (ADR-176 D1). Ce remplissage était à zéro avant lui.
            out.push(input.native_flags);
            out.extend_from_slice(&vehicle.engine_speed.to_le_bytes());
            let (gear, target, shift_left, hold) = vehicle.gearbox;
            out.push(gear.to_le_bytes()[0]);
            out.push(target.to_le_bytes()[0]);
            // L'état du moteur (ADR-176 D1) : la phase, et le contact du pas précédent. Remplissage jusqu'ici.
            out.push(match vehicle.engine.phase {
                EnginePhase::Stopped => 0,
                EnginePhase::Cranking => 1,
                EnginePhase::Running => 2,
            });
            out.push(u8::from(vehicle.engine.ignition));
            for value in [
                shift_left,
                hold,
                vehicle.steering,
                vehicle.traction_slip,
                vehicle.load,
            ] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            // Le temps restant au démarreur (ADR-176 D1), puis les réserves (ADR-176 D3, ADR-182).
            out.extend_from_slice(&vehicle.engine.remaining.to_le_bytes());
            for store in vehicle.energy.stores {
                out.extend_from_slice(&store.to_le_bytes());
            }
            out.extend_from_slice(&vehicle.wet.to_le_bytes());
            // ADR-182 D4 : le prolongateur, sur huit octets pour garder les roues alignées ; ADR-204 D3 : l'arbre des
            // propulseurs dans les quatre derniers.
            out.push(u8::from(vehicle.generating));
            // ADR-215 D5 : tombé, dans le premier octet qui suit (version 10).
            out.push(u8::from(vehicle.fallen));
            out.extend_from_slice(&[0; 2]);
            out.extend_from_slice(&vehicle.shaft_speed.to_le_bytes());
            // ADR-208 D3 : tangage, roulis et lacet, puis l'octet fort des commandes génériques, sur seize octets.
            for value in [input.pitch, input.roll, input.yaw] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            out.push(input.flags.to_le_bytes()[1]);
            out.extend_from_slice(&[0; 3]);
            for wheel in &vehicle.wheels {
                for value in [
                    wheel.spin_speed,
                    wheel.compression,
                    wheel.steer_angle,
                    wheel.load,
                    wheel.slip_long,
                    wheel.slip_lat,
                    wheel.torque,
                ] {
                    out.extend_from_slice(&value.to_le_bytes());
                }
                out.push(u8::from(wheel.on_ground));
                out.extend_from_slice(&[0; 3]);
                out.extend_from_slice(&wheel.wear.to_le_bytes());
            }
            for thruster in &vehicle.thrusters {
                out.extend_from_slice(&thruster.level.to_le_bytes());
                out.extend_from_slice(&thruster.command.to_le_bytes());
            }
            for spin in &vehicle.tracks {
                out.extend_from_slice(&spin.to_le_bytes());
                out.extend_from_slice(&[0; 4]);
            }
            if let Some(legs) = &vehicle.legs {
                encode_legs(legs, &mut out);
            }
            for deflection in &vehicle.surfaces {
                out.extend_from_slice(&deflection.to_le_bytes());
                out.extend_from_slice(&[0; 4]);
            }
            for temperature in &vehicle.envelopes {
                out.extend_from_slice(&temperature.to_le_bytes());
                out.extend_from_slice(&[0; 4]);
            }
            for temperature in &vehicle.thermals {
                out.extend_from_slice(&temperature.to_le_bytes());
                out.extend_from_slice(&[0; 4]);
            }
            for retraction in &vehicle.retractions {
                out.extend_from_slice(&retraction.position.to_le_bytes());
                out.extend_from_slice(&retraction.command.to_le_bytes());
            }
        }
        for bogie in &self.bogies {
            out.push(u8::from(bogie.derailed));
            out.extend_from_slice(&[0; 3]);
            out.extend_from_slice(&bogie.travel.to_le_bytes());
        }
        for command in &self.moving_surfaces {
            out.extend_from_slice(&command.to_le_bytes());
            out.extend_from_slice(&[0; 4]);
        }
        for exclusion in self.exclusions.iter().take(MAX_EXCLUSIONS) {
            out.extend_from_slice(&exclusion.partner.index.to_le_bytes());
            out.extend_from_slice(&exclusion.partner.generation.to_le_bytes());
            out.extend_from_slice(&exclusion.margin.to_le_bytes());
            for value in [
                exclusion.clear_ticks,
                exclusion.max_ticks,
                exclusion.clear,
                exclusion.age,
            ] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            out.extend_from_slice(&[0; 4]);
        }
        out
    }

    /// Lit un bloc et le valide : longueur exacte, version connue, comptes bornés, valeurs finies, quaternions normés.
    ///
    /// # Errors
    ///
    /// [`StateError`] : ce qui ne va pas, le premier trouvé.
    pub fn decode(bytes: &[u8]) -> Result<Self, StateError> {
        let mut reader = Reader { bytes, at: 0 };
        let version = reader.u16()?;
        if version != STATE_VERSION {
            return Err(StateError::Version(version));
        }
        let flags = reader.u16()?;
        let bodies = usize::from(reader.u16()?);
        let joints = usize::from(reader.u16()?);
        let wheels = usize::from(reader.u16()?);
        let couplings = usize::from(reader.u16()?);
        let thrusters = usize::from(reader.u16()?);
        let tracks = usize::from(reader.u16()?);
        let bogies_count = usize::from(reader.u16()?);
        let legs = usize::from(reader.u16()?);
        let surfaces = usize::from(reader.u16()?);
        let envelopes = usize::from(reader.u16()?);
        let moving_surfaces = usize::from(reader.u16()?);
        let thermals = usize::from(reader.u16()?);
        let exclusions = usize::from(reader.u16()?);
        let retractions = usize::from(reader.u16()?);
        let walker = flags & FLAG_LEGS != 0;
        if legs > MAX_LEGS {
            return Err(StateError::TooLarge);
        }
        if bodies > MAX_BODIES
            || joints > MAX_JOINTS
            || wheels > MAX_WHEELS
            || couplings > MAX_COUPLINGS
            || thrusters > MAX_THRUSTERS
            || tracks > MAX_TRACKS
            || bogies_count > MAX_BOGIES
            || surfaces > MAX_FOILS
            || envelopes > MAX_ENVELOPES
            || thermals > MAX_THERMALS
            || moving_surfaces > MAX_MOVING_SURFACES
            || exclusions > MAX_EXCLUSIONS
            || retractions > MAX_WHEELS
        {
            return Err(StateError::TooLarge);
        }
        let vehicle = flags & FLAG_VEHICLE != 0;
        let expected = HEADER_BYTES
            + bodies * BODY_BYTES
            + joints * JOINT_BYTES
            + couplings * COUPLING_BYTES
            + if vehicle {
                VEHICLE_BYTES
                    + wheels * WHEEL_BYTES
                    + thrusters * THRUSTER_BYTES
                    + tracks * TRACK_BYTES
                    + surfaces * SURFACE_BYTES
                    + envelopes * ENVELOPE_BYTES
                    + thermals * THERMAL_BYTES
                    + retractions * RETRACTION_BYTES
            } else {
                0
            }
            + if walker {
                WALKER_BYTES + legs * LEG_BYTES
            } else {
                0
            }
            + bogies_count * BOGIE_BYTES
            + moving_surfaces * MOVING_SURFACE_BYTES
            + exclusions * EXCLUSION_BYTES;
        if bytes.len() != expected
            || (!vehicle
                && (wheels != 0
                    || thrusters != 0
                    || tracks != 0
                    || surfaces != 0
                    || envelopes != 0
                    || thermals != 0
                    || retractions != 0
                    || walker))
            || (!walker && legs != 0)
        {
            return Err(StateError::Length);
        }
        let mut state = AssemblyState {
            bodies: Vec::with_capacity(bodies),
            joints: Vec::with_capacity(joints),
            couplings: Vec::with_capacity(couplings),
            vehicle: None,
            bogies: Vec::with_capacity(bogies_count),
            moving_surfaces: Vec::with_capacity(moving_surfaces),
            exclusions: Vec::with_capacity(exclusions),
        };
        for _ in 0..bodies {
            let position = DVec3::new(reader.f64()?, reader.f64()?, reader.f64()?);
            let rotation =
                Quat::from_xyzw(reader.f32()?, reader.f32()?, reader.f32()?, reader.f32()?);
            let linvel = Vec3::new(reader.f32()?, reader.f32()?, reader.f32()?);
            let angvel = Vec3::new(reader.f32()?, reader.f32()?, reader.f32()?);
            if !(position.is_finite()
                && rotation.is_finite()
                && linvel.is_finite()
                && angvel.is_finite())
            {
                return Err(StateError::NotFinite);
            }
            if (rotation.length_squared() - 1.0).abs() > UNIT_TOLERANCE {
                return Err(StateError::Rotation);
            }
            // Gardé au bit près : rapier tient ses rotations presque unitaires, et un état relu doit se réécrire
            // à l'identique.
            state.bodies.push(LiveBody {
                position,
                rotation,
                linvel,
                angvel,
            });
        }
        for _ in 0..joints {
            let broken = reader.u8()? != 0;
            let flags = reader.u8()?;
            reader.skip(2)?;
            let [position, target, speed, max_force] =
                [reader.f32()?, reader.f32()?, reader.f32()?, reader.f32()?];
            reader.skip(4)?;
            if ![position, target, speed, max_force]
                .into_iter()
                .all(f32::is_finite)
            {
                return Err(StateError::NotFinite);
            }
            state.joints.push(JointSnapshot {
                broken,
                drive: (flags & JOINT_DRIVEN != 0).then_some(JointDrive {
                    target,
                    speed,
                    max_force,
                    position,
                    holding: flags & JOINT_HOLDING != 0,
                }),
            });
        }
        for _ in 0..couplings {
            let drift = reader.f32()?;
            if !drift.is_finite() {
                return Err(StateError::NotFinite);
            }
            state.couplings.push(drift);
            reader.skip(4)?;
        }
        if vehicle {
            let mut input = VehicleInput {
                throttle: reader.f32()?,
                brake: reader.f32()?,
                steer: reader.f32()?,
                clutch: reader.f32()?,
                handbrake: reader.f32()?,
                pitch: 0.0,
                roll: 0.0,
                yaw: 0.0,
                gear: i8::from_le_bytes([reader.u8()?]),
                native_flags: 0,
                flags: u16::from(reader.u8()?),
            };
            let driver = reader.u8()? != 0;
            input.native_flags = reader.u8()? & native_input_flags::ALL;
            let engine_speed = reader.f32()?;
            let gear = i8::from_le_bytes([reader.u8()?]);
            let target = i8::from_le_bytes([reader.u8()?]);
            let phase = match reader.u8()? {
                0 => EnginePhase::Stopped,
                1 => EnginePhase::Cranking,
                2 => EnginePhase::Running,
                _ => return Err(StateError::Mismatch),
            };
            let ignition = reader.u8()? != 0;
            let shift_left = reader.f32()?;
            let hold = reader.f32()?;
            let steering = reader.f32()?;
            let traction_slip = reader.f32()?;
            let load = reader.f32()?;
            let remaining = reader.f32()?;
            let mut stores = [0.0f64; MAX_STORES];
            for store in &mut stores {
                *store = reader.f64()?;
                if !(store.is_finite() && *store >= 0.0) {
                    return Err(StateError::NotFinite);
                }
            }
            let wet = reader.f64()?;
            if !(wet.is_finite() && (0.0..=1.0).contains(&wet)) {
                return Err(StateError::NotFinite);
            }
            let generating = reader.u8()? != 0;
            let fallen = reader.u8()? != 0;
            reader.skip(2)?;
            let shaft_speed = reader.f32()?;
            input.pitch = reader.f32()?;
            input.roll = reader.f32()?;
            input.yaw = reader.f32()?;
            input.flags |= u16::from(reader.u8()?) << 8;
            reader.skip(3)?;
            let scalars = [
                remaining,
                input.throttle,
                input.brake,
                input.steer,
                input.clutch,
                input.handbrake,
                input.pitch,
                input.roll,
                input.yaw,
                engine_speed,
                shift_left,
                hold,
                steering,
                traction_slip,
                load,
                shaft_speed,
            ];
            if !scalars.iter().all(|value| value.is_finite()) {
                return Err(StateError::NotFinite);
            }
            let mut snapshot = VehicleSnapshot {
                input,
                driver,
                engine_speed,
                gearbox: (gear, target, shift_left, hold),
                steering,
                traction_slip,
                load,
                engine: EngineState {
                    phase,
                    remaining,
                    ignition,
                },
                energy: EnergyState { stores },
                wet,
                generating,
                shaft_speed,
                fallen,
                wheels: Vec::with_capacity(wheels),
                thrusters: Vec::with_capacity(thrusters),
                tracks: Vec::with_capacity(tracks),
                legs: None,
                surfaces: Vec::with_capacity(surfaces),
                envelopes: Vec::with_capacity(envelopes),
                thermals: Vec::with_capacity(thermals),
                retractions: Vec::with_capacity(retractions),
            };
            for _ in 0..wheels {
                let wheel = WheelSnapshot {
                    spin_speed: reader.f32()?,
                    compression: reader.f32()?,
                    steer_angle: reader.f32()?,
                    load: reader.f32()?,
                    slip_long: reader.f32()?,
                    slip_lat: reader.f32()?,
                    torque: reader.f32()?,
                    on_ground: reader.u8()? != 0,
                    wear: 0.0,
                };
                reader.skip(3)?;
                let wear = reader.f64()?;
                if !(wear.is_finite() && (0.0..=1.0).contains(&wear)) {
                    return Err(StateError::NotFinite);
                }
                let wheel = WheelSnapshot { wear, ..wheel };
                let values = [
                    wheel.spin_speed,
                    wheel.compression,
                    wheel.steer_angle,
                    wheel.load,
                    wheel.slip_long,
                    wheel.slip_lat,
                    wheel.torque,
                ];
                if !values.iter().all(|value| value.is_finite()) {
                    return Err(StateError::NotFinite);
                }
                snapshot.wheels.push(wheel);
            }
            for _ in 0..thrusters {
                let thruster = ThrusterSnapshot {
                    level: reader.f32()?,
                    command: reader.f32()?,
                };
                // Un niveau ou une commande hors de [-1, 1] n'est pas un état que le pas produit.
                if ![thruster.level, thruster.command]
                    .iter()
                    .all(|value| value.is_finite() && (-1.0..=1.0).contains(value))
                {
                    return Err(StateError::NotFinite);
                }
                snapshot.thrusters.push(thruster);
            }
            for _ in 0..tracks {
                let spin = reader.f32()?;
                reader.skip(4)?;
                if !spin.is_finite() {
                    return Err(StateError::NotFinite);
                }
                snapshot.tracks.push(spin);
            }
            if walker {
                snapshot.legs = Some(decode_legs(&mut reader, legs)?);
            }
            for _ in 0..surfaces {
                let deflection = reader.f32()?;
                reader.skip(4)?;
                if !deflection.is_finite() {
                    return Err(StateError::NotFinite);
                }
                snapshot.surfaces.push(deflection);
            }
            for _ in 0..envelopes {
                let temperature = reader.f32()?;
                reader.skip(4)?;
                if !temperature.is_finite() {
                    return Err(StateError::NotFinite);
                }
                snapshot.envelopes.push(temperature);
            }
            for _ in 0..thermals {
                let temperature = reader.f32()?;
                reader.skip(4)?;
                if !temperature.is_finite() {
                    return Err(StateError::NotFinite);
                }
                snapshot.thermals.push(temperature);
            }
            for _ in 0..retractions {
                let retraction = super::vehicles::Retraction {
                    position: reader.f32()?,
                    command: reader.f32()?,
                };
                // Une position ou une commande hors de [0, 1] n'est pas un état que le pas produit.
                if ![retraction.position, retraction.command]
                    .iter()
                    .all(|value| value.is_finite() && (0.0..=1.0).contains(value))
                {
                    return Err(StateError::NotFinite);
                }
                snapshot.retractions.push(retraction);
            }
            state.vehicle = Some(snapshot);
        }
        for _ in 0..bogies_count {
            let derailed = match reader.u8()? {
                0 => false,
                1 => true,
                _ => return Err(StateError::Mismatch),
            };
            reader.skip(3)?;
            let travel = reader.f32()?;
            if !travel.is_finite() {
                return Err(StateError::NotFinite);
            }
            state
                .bogies
                .push(super::rails::BogieSnapshot { derailed, travel });
        }
        for _ in 0..moving_surfaces {
            let command = reader.f32()?;
            reader.skip(4)?;
            // Une commande hors de [-1, 1] n'est pas un état que le monde tient.
            if !(command.is_finite() && (-1.0..=1.0).contains(&command)) {
                return Err(StateError::NotFinite);
            }
            state.moving_surfaces.push(command);
        }
        for _ in 0..exclusions {
            let partner = Handle::new(reader.u32()?, reader.u32()?);
            let margin = reader.f32()?;
            let clear_ticks = reader.u16()?;
            let max_ticks = reader.u16()?;
            let clear = reader.u16()?;
            let age = reader.u16()?;
            reader.skip(4)?;
            // Une marge hors de ses bornes, ou un compte nul, n'est pas un état que le monde tient.
            if !margin.is_finite() {
                return Err(StateError::NotFinite);
            }
            if !(0.0..=ax_model::dm::commands::SetPairExclusion::MAX_MARGIN).contains(&margin)
                || clear_ticks == 0
                || max_ticks == 0
            {
                return Err(StateError::Mismatch);
            }
            state.exclusions.push(ExclusionSnapshot {
                partner,
                margin,
                clear_ticks,
                max_ticks,
                clear,
                age,
            });
        }
        Ok(state)
    }
}

/// Bit d'une patte, dans son octet d'étape, que seule une reprise porte (`RESUME_LEGS`) : la definition l'a, la
/// sauvegarde ne l'avait pas. Le reste de ses octets ne se lit pas.
pub const LEG_NEW: u8 = 1 << 7;

/// L'état d'un marcheur seul (ADR-219 D8), tel que `SIM_OUT` le rend et que `RESUME_LEGS` le reprend : [`WALKER_BYTES`]
/// octets, puis [`LEG_BYTES`] par patte, la disposition du bloc d'état.
#[must_use]
pub fn encode_walker(legs: &LegsSnapshot) -> Vec<u8> {
    let mut out = Vec::with_capacity(WALKER_BYTES + legs.feet.len() * LEG_BYTES);
    encode_legs(legs, &mut out);
    out
}

/// Ce que porte une reprise : l'état du marcheur, et chaque patte, `None` pour une patte nouvelle ([`LEG_NEW`]).
pub type WalkerState = (LegsSnapshot, Vec<Option<FootSnapshot>>);

/// Lit l'état d'un marcheur seul.
///
/// # Errors
///
/// [`StateError`] : une longueur qui n'est pas celle d'un nombre entier de pattes, trop de pattes, une valeur non finie.
pub fn decode_walker(bytes: &[u8]) -> Result<WalkerState, StateError> {
    let feet = bytes
        .len()
        .checked_sub(WALKER_BYTES)
        .filter(|rest| rest % LEG_BYTES == 0)
        .ok_or(StateError::Length)?
        / LEG_BYTES;
    if feet > MAX_LEGS {
        return Err(StateError::TooLarge);
    }
    let legs = decode_legs(&mut Reader { bytes, at: 0 }, feet)?;
    let each = legs
        .feet
        .iter()
        .enumerate()
        .map(|(leg, foot)| (bytes[WALKER_BYTES + leg * LEG_BYTES] & LEG_NEW == 0).then_some(*foot))
        .collect();
    Ok((legs, each))
}

/// Écrit l'état d'un marcheur et de ses pattes (ADR-219 D8).
fn encode_legs(legs: &LegsSnapshot, out: &mut Vec<u8>) {
    out.push(legs.gait.unwrap_or(u8::MAX));
    out.push(u8::from(legs.resting));
    out.push(u8::from(legs.fallen));
    out.push(u8::from(legs.blocked.is_some()));
    out.extend_from_slice(&legs.phase.to_le_bytes());
    for value in legs.blocked.unwrap_or(Vec3::ZERO).to_array() {
        out.extend_from_slice(&value.to_le_bytes());
    }
    out.extend_from_slice(&[0; 4]);
    out.extend_from_slice(&legs.strafe.to_le_bytes());
    out.extend_from_slice(&legs.height_command.to_le_bytes());
    out.push(legs.forced_gait.unwrap_or(u8::MAX));
    out.extend_from_slice(&[0; 3]);
    out.extend_from_slice(&legs.height.to_le_bytes());
    out.extend_from_slice(&legs.down_time.to_le_bytes());
    out.extend_from_slice(&legs.forward.unwrap_or(f32::NAN).to_le_bytes());
    out.extend_from_slice(&legs.turn.unwrap_or(f32::NAN).to_le_bytes());
    out.extend_from_slice(&[0; 4]);
    for foot in &legs.feet {
        out.push(
            u8::from(foot.stance)
                | u8::from(foot.on_ground) << 1
                | u8::from(foot.landing) << 2
                | u8::from(foot.order.is_some()) << 3
                | u8::from(foot.led) << 4
                | u8::from(foot.returning) << 5
                | u8::from(foot.planted) << 6,
        );
        out.push(refusal_code(foot.refused));
        out.extend_from_slice(&[0; 2]);
        for point in [foot.foot, foot.target, foot.liftoff] {
            for value in point.to_array() {
                out.extend_from_slice(&value.to_le_bytes());
            }
        }
        out.extend_from_slice(&foot.friction.to_le_bytes());
        out.extend_from_slice(&[0; 4]);
        for point in [foot.order.unwrap_or(Vec3::ZERO), foot.led_from, foot.led_to] {
            for value in point.to_array() {
                out.extend_from_slice(&value.to_le_bytes());
            }
        }
        out.extend_from_slice(&foot.led_progress.to_le_bytes());
    }
}

fn refusal_code(refusal: Option<ax_vehicle::legs::FootholdRefusal>) -> u8 {
    use ax_vehicle::legs::FootholdRefusal;
    match refusal {
        None => 0,
        Some(FootholdRefusal::NoGround) => 1,
        Some(FootholdRefusal::TooHigh) => 2,
        Some(FootholdRefusal::TooLow) => 3,
        Some(FootholdRefusal::TooSteep) => 4,
    }
}

/// Lit l'état d'un marcheur et de ses `count` pattes (ADR-219 D8).
fn decode_legs(reader: &mut Reader<'_>, count: usize) -> Result<LegsSnapshot, StateError> {
    use ax_vehicle::legs::FootholdRefusal;
    let gait = match reader.u8()? {
        u8::MAX => None,
        rank if usize::from(rank) < ax_model::dm::vehicle::MAX_GAITS => Some(rank),
        _ => return Err(StateError::Mismatch),
    };
    let resting = reader.u8()? != 0;
    let fallen = reader.u8()? != 0;
    let blocked = reader.u8()? != 0;
    let phase = reader.f32()?;
    let direction = Vec3::new(reader.f32()?, reader.f32()?, reader.f32()?);
    reader.skip(4)?;
    let strafe = reader.f32()?;
    let height_command = reader.f32()?;
    let forced_gait = match reader.u8()? {
        u8::MAX => None,
        rank if usize::from(rank) < ax_model::dm::vehicle::MAX_GAITS => Some(rank),
        _ => return Err(StateError::Mismatch),
    };
    reader.skip(3)?;
    let height = reader.f32()?;
    let down_time = reader.f32()?;
    // Une avance ou un virage absent s'écrit NaN ; un autre nombre non fini est refusé.
    let forward = reader.f32()?;
    let turn = reader.f32()?;
    reader.skip(4)?;
    if !(phase.is_finite()
        && (forward.is_nan() || forward.is_finite())
        && (turn.is_nan() || turn.is_finite())
        && (0.0..1.0).contains(&phase)
        && direction.is_finite()
        && strafe.is_finite()
        && height_command.is_finite()
        && height.is_finite()
        && down_time.is_finite())
    {
        return Err(StateError::NotFinite);
    }
    let mut legs = LegsSnapshot {
        gait,
        phase,
        resting,
        fallen,
        blocked: blocked.then_some(direction),
        forward: (!forward.is_nan()).then_some(forward),
        turn: (!turn.is_nan()).then_some(turn),
        strafe,
        height_command,
        forced_gait,
        height,
        down_time,
        feet: Vec::with_capacity(count),
    };
    for _ in 0..count {
        let stage = reader.u8()?;
        let refused = match reader.u8()? {
            0 => None,
            1 => Some(FootholdRefusal::NoGround),
            2 => Some(FootholdRefusal::TooHigh),
            3 => Some(FootholdRefusal::TooLow),
            4 => Some(FootholdRefusal::TooSteep),
            _ => return Err(StateError::Mismatch),
        };
        reader.skip(2)?;
        let mut points = [Vec3::ZERO; 3];
        for point in &mut points {
            *point = Vec3::new(reader.f32()?, reader.f32()?, reader.f32()?);
        }
        let friction = reader.f32()?;
        reader.skip(4)?;
        let mut led_points = [Vec3::ZERO; 3];
        for point in &mut led_points {
            *point = Vec3::new(reader.f32()?, reader.f32()?, reader.f32()?);
        }
        let led_progress = reader.f32()?;
        if !(points.iter().all(|p| p.is_finite())
            && led_points.iter().all(|p| p.is_finite())
            && friction.is_finite()
            && led_progress.is_finite())
        {
            return Err(StateError::NotFinite);
        }
        legs.feet.push(FootSnapshot {
            stance: stage & 1 != 0,
            on_ground: stage & 2 != 0,
            landing: stage & 4 != 0,
            refused,
            foot: points[0],
            target: points[1],
            liftoff: points[2],
            friction,
            order: (stage & 8 != 0).then_some(led_points[0]),
            led: stage & 16 != 0,
            returning: stage & 32 != 0,
            planted: stage & 64 != 0,
            led_progress,
            led_from: led_points[1],
            led_to: led_points[2],
        });
    }
    Ok(legs)
}

/// Un lecteur petit-boutiste qui refuse de lire au-delà de son bloc.
struct Reader<'a> {
    bytes: &'a [u8],
    at: usize,
}

impl Reader<'_> {
    fn take<const N: usize>(&mut self) -> Result<[u8; N], StateError> {
        let end = self.at.checked_add(N).ok_or(StateError::Length)?;
        let slice = self.bytes.get(self.at..end).ok_or(StateError::Length)?;
        self.at = end;
        let mut out = [0; N];
        out.copy_from_slice(slice);
        Ok(out)
    }

    fn skip(&mut self, count: usize) -> Result<(), StateError> {
        let end = self.at.checked_add(count).ok_or(StateError::Length)?;
        if end > self.bytes.len() {
            return Err(StateError::Length);
        }
        self.at = end;
        Ok(())
    }

    fn u8(&mut self) -> Result<u8, StateError> {
        Ok(self.take::<1>()?[0])
    }

    fn u16(&mut self) -> Result<u16, StateError> {
        Ok(u16::from_le_bytes(self.take()?))
    }

    fn u32(&mut self) -> Result<u32, StateError> {
        Ok(u32::from_le_bytes(self.take()?))
    }

    fn f32(&mut self) -> Result<f32, StateError> {
        Ok(f32::from_le_bytes(self.take()?))
    }

    fn f64(&mut self) -> Result<f64, StateError> {
        Ok(f64::from_le_bytes(self.take()?))
    }
}

impl PhysicsWorld {
    /// La pose locale et les vitesses d'un corps vivant ; `None` s'il n'existe pas.
    #[must_use]
    pub fn live_body(&self, id: BodyId) -> Option<(Vec3, Quat, Vec3, Vec3)> {
        let body = self.inner.bodies.get(id.handle())?;
        let pose = body.position();
        Some((
            pose.translation,
            pose.rotation,
            body.linvel(),
            body.angvel(),
        ))
    }

    /// Pose un corps vivant et le réveille, sa dernière pose valide (R-181) devenant celle-ci. Les rayons des roues
    /// partent de la pose du corps, à jour dès l'appel ; les colliders suivent au pas suivant, comme rapier le fait de
    /// toute pose posée.
    pub fn set_live_body(
        &mut self,
        id: BodyId,
        position: Vec3,
        rotation: Quat,
        linvel: Vec3,
        angvel: Vec3,
    ) {
        // Tenu par `SAFE` ou endormi par la gestion d'activité, il en sort : ses vitesses gelées ne valent plus.
        if let Some(assembly) = self.identity.get(&id).map(|identity| identity.assembly) {
            self.release_safe(crate::sim::handle_key(assembly));
        }
        self.forced_sleep.remove(&id);
        let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
            return;
        };
        body.set_position(super::RapierPose::from_parts(position, rotation), true);
        body.set_linvel(linvel, true);
        body.set_angvel(angvel, true);
        if super::state_is_valid(position, rotation, linvel, angvel) {
            self.last_valid.insert(
                id,
                super::ValidPose {
                    translation: position,
                    rotation,
                },
            );
        }
    }

    /// Le nombre de joints d'une assembly, rompus compris : les rangs de `0` au premier absent.
    #[must_use]
    pub(crate) fn assembly_joint_count(&self, assembly: Handle) -> u16 {
        let mut count = 0;
        while self.assembly_joint(assembly, count).is_some() {
            count += 1;
        }
        count
    }

    /// L'état du joint de ce rang ; `None` s'il n'existe pas.
    #[must_use]
    pub(crate) fn assembly_joint_snapshot(
        &self,
        assembly: Handle,
        index: u16,
    ) -> Option<JointSnapshot> {
        let id = self.assembly_joint(assembly, index)?;
        Some(JointSnapshot {
            broken: self.joint_report(id)?.broken,
            drive: self.joint_drive(id),
        })
    }

    /// Le joint de ce rang est-il rompu ; `None` s'il n'existe pas.
    #[must_use]
    pub(crate) fn assembly_joint_broken(&self, assembly: Handle, index: u16) -> Option<bool> {
        let id = self.assembly_joint(assembly, index)?;
        self.joint_report(id).map(|report| report.broken)
    }
}
