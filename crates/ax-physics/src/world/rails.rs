//! Les véhicules sur rails (ADR-218, CAP-19) : des voies, et des bogies dont les essieux y sont tenus par le solveur.
//!
//! Une **voie** ([`RailTrack`], `ax-vehicle`) vit dans le repère d'un porteur : un corps de la scène (une voie qui bouge,
//! D2), ou, pour une voie du monde, un repère fixe posé à son **origine** en coordonnées du monde. Ce repère devient un
//! corps fixe sans collider, son ancre, au premier bogie qui s'y engage ; un monde sans véhicule n'en porte aucun. Le
//! rebasage de l'origine flottante (ADR-207) translate l'ancre avec tout le reste, et la voie la suit ; une voie sans
//! ancre se replace par son origine. Chaque segment d'une voie porte un genre ([`rail_segment_kind`]) : un rail
//! motorisé alimenté ou éteint (D6, Q2).
//!
//! Un **bogie** est sur un corps de l'assembly ; son nœud donne son repère (−Z l'avant, +Y le haut, §6.5) ; ses essieux
//! sont sur son avant, à `height` sous le nœud. Chaque essieu est un joint de `rapier` entre le porteur et le corps du
//! bogie (D4) : de côté et en hauteur bloqué, libre le long de la voie ; le premier essieu du premier bogie d'un corps
//! tient aussi le roulis. Avant chaque sous-pas, le repère du joint est replacé au point de la voie le plus proche de
//! l'essieu et avance pendant le pas avec la voie (correctif P7 du `rapier` vendorisé) : la courbe, la boucle et la
//! vrille tournent la vitesse sans la rogner. Pas de ressort ni de pose imposée : chocs, attaches, poids et passagers
//! agissent.
//!
//! Un bogie **cherche** sa voie quand il naît avec son véhicule, quand on le pose (`place_on_rail`) et quand la voie qui
//! le porte est remplacée : à chaque sous-pas, pendant [`SEEK_SUBSTEPS`] sous-pas, la voie dont tous ses essieux sont à
//! moins de [`MAX_PLACE_GAP`] ; il s'y engage, ou déraille faute d'en trouver.
//!
//! La rétention (D5) : `captive` tient dessus, dessous et de côté jusqu'à `break_force` ; `gravity` porte sans tirer — le
//! bogie décolle quand la charge s'annule, déraille au-delà de `flange` de décollage ou quand l'effort latéral dépasse
//! `derail_ratio` fois la charge. En bout de voie ouverte, `buffer` arrête l'essieu au bout, `open` laisse sortir : le
//! bogie déraille. Déraillé, le corps est libre sur ses colliders.
//!
//! **Raccords et aiguillages** (tranche 3) : chaque essieu a sa voie. Un essieu qui passe le bout d'une voie continue
//! sur la voie dont un bout coïncide avec celui-là, au monde, en position (à [`JOIN_GAP`] près) et dans son sens de
//! marche (à [`JOIN_COS`] près) : des modules d'un grand huit, une voie de modèle posée au bout des rails du monde, un
//! pont tournant aligné. Plusieurs voies s'y raccordent : l'aiguillage de la voie quittée ([`RailControls::next`])
//! choisit, puis celle qu'un autre essieu du bogie tient déjà, puis la plus petite. Un bout sans raccord est un heurtoir
//! ou une sortie ; le heurtoir arrête l'essieu au bout sans le renvoyer : en approche, le moteur de son joint ne lui
//! laisse que la vitesse qui l'arrête au bout à [`BUFFER_DECELERATION`]. Une voie peut porter des **sections** commandées (D6, [`RailSection`]) :
//! chaîne, frein, gare, lanceur ; en marche, chacune mène l'essieu par le moteur de son joint.
//!
//! Domaine mesuré (`tests/rails_guidage.rs`) : la voie tourne de 0,3 rad par pas au plus sous un essieu.

use super::PhysicsWorld;
use crate::body::BodyId;
use crate::sim::handle_key;
use ax_math::{DVec3, Mat3, Quat, Vec3};
use ax_model::dm::commands::{rail_section_kind, rail_segment_kind};
use ax_model::dm::handle::Handle;
use ax_model::dm::vehicle::{
    bogie_report_flags, BogieReport, PoweredRailDesc, TractionDesc, VehicleInput,
};
use ax_vehicle::rail::{RailFrame, RailTrack};
use rapier3d::prelude::{
    GenericJoint, GenericJointBuilder, ImpulseJointHandle, JointAxesMask, JointAxis, MotorModel,
    Pose as RapierPose, RigidBody, RigidBodyBuilder,
};
use std::collections::{BTreeMap, BTreeSet};

/// Le plus de bogies d'une assembly (ADR-218 D3).
pub const MAX_BOGIES: usize = 32;
/// Le plus d'essieux d'un bogie.
pub const MAX_AXLES: usize = 4;
/// La plus grande distance, en blocs, d'un essieu à la voie où son bogie se pose : au-delà, le refus
/// [`RailGuideError::OffTrack`], ou la recherche qui continue.
pub const MAX_PLACE_GAP: f32 = 0.5;
/// Les sous-pas pendant lesquels un bogie cherche sa voie avant de dérailler : une seconde à 60 Hz.
pub const SEEK_SUBSTEPS: u32 = 60;
/// Le premier identifiant des voies que le monde numérote lui-même ([`PhysicsWorld::add_rail_track`]) ; celles qu'on lui
/// donne ([`PhysicsWorld::set_world_rail_track`]) restent en deçà.
pub const AUTO_TRACK_BASE: u32 = 1 << 31;
/// Le côté ouvert d'une butée : aussi loin qu'aucun essieu n'ira en un pas.
const LIMIT_FAR: f32 = 1.0e6;
/// Une vitesse le long de la voie sous laquelle un bogie est à l'arrêt, en blocs/s : un rail alimenté le pousse alors
/// vers son avant.
const STILL: f32 = 0.05;
/// Le moteur rigide d'un rail motorisé : il vise sa vitesse à chaque sous-pas, plafonné par sa force (ADR-216).
const RIGID: f32 = f32::MAX;
/// La part du poids par essieu sous laquelle sa charge ne se compte plus dans le rapport de déraillement (A293) : un
/// essieu qui ne porte rien encore a une charge et un effort de côté de l'ordre du bruit du solveur, et leur rapport ne
/// dit rien. Un effort de côté réel dépasse ce plancher et fait toujours dérailler un essieu délesté.
const LIGHT_AXLE: f32 = 0.01;

/// L'écart, en blocs, sous lequel deux bouts de voie se raccordent au monde (tranche 3). Plus large que celui des
/// segments d'une voie : une voie de modèle qui bouge s'aligne à la main ou par un joint.
pub const JOIN_GAP: f32 = 0.05;

/// Le cosinus sous lequel deux bouts ne se raccordent pas : leurs sens de marche diffèrent de 8° au plus.
pub const JOIN_COS: f32 = 0.99;

/// La décélération du heurtoir, en blocs/s² : en approche, l'essieu ne va pas plus vite que ce qui l'arrête au bout à
/// cette décélération (`√(2·a·d)` à `d` du bout). Un arrêt net en un sous-pas, sous un centre de masse haut, faisait piquer
/// le wagon contre le heurtoir et le renvoyait (0,45 m/s mesurés, wagonnet de mine à 6 m/s).
pub const BUFFER_DECELERATION: f32 = 20.0;

/// Le plus de sections d'une voie : un bit chacune dans [`RailControls::active`].
pub const MAX_SECTIONS: usize = 32;

/// Une voie du monde physique.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct RailTrackId(pub u32);

/// Un bogie du monde physique.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct BogieId(pub u32);

/// Comment la voie retient un bogie (ADR-218 D5, Q1).
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum RailRetention {
    /// Roues dessus, dessous et de côté : le bogie ne quitte la voie que sous un effort, en newtons, au-delà de
    /// `break_force` ; 0 : jamais. Le grand huit et ses inversions.
    Captive {
        /// L'effort d'un essieu, en newtons, qui arrache le bogie ; 0 : aucun.
        break_force: f32,
    },
    /// La voie porte mais ne tire pas : le train.
    Gravity {
        /// Le rapport de l'effort latéral à la charge d'un essieu au-delà duquel il déraille ; strictement positif.
        derail_ratio: f32,
        /// La hauteur, en blocs, dont un essieu se soulève avant de dérailler ; strictement positive.
        flange: f32,
    },
}

/// Ce qu'un bout de voie ouverte fait d'un essieu qui l'atteint (ADR-218 D5).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TrackEndMode {
    /// Un heurtoir : l'essieu s'arrête au bout.
    Buffer,
    /// L'essieu sort : le bogie déraille.
    Open,
}

/// Un bogie à poser sur une voie (ADR-218 D3).
#[derive(Clone, Debug, PartialEq)]
pub struct BogieSpec {
    /// Le corps qui le porte : la caisse, ou un corps à elle lié par un pivot.
    pub body: BodyId,
    /// Son nœud, au repère du corps : −Z l'avant, +Y le haut.
    pub frame: (Vec3, Quat),
    /// La position de chaque essieu sur l'avant du nœud, en blocs ; un à [`MAX_AXLES`].
    pub axles: Vec<f32>,
    /// La hauteur du nœud au-dessus du rail, en blocs.
    pub height: f32,
    /// La rétention.
    pub retention: RailRetention,
    /// Le bout de voie ouverte.
    pub end: TrackEndMode,
    /// Ce que lui font les rails motorisés, s'il le déclare (D6, Q2) ; sans, ils sont sans effet sur lui.
    pub powered: Option<PoweredRailDesc>,
    /// Il est moteur : la traction de son véhicule pousse chacun de ses essieux (D6, tranche 4).
    pub driven: bool,
    /// La traction de son véhicule ; demandée par `driven`.
    pub traction: Option<TractionDesc>,
}

/// L'état d'un bogie : ce qui se lit, se sauvegarde et se restaure (ADR-218 D9, D10).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct BogieState {
    /// Sa voie ; sans voie trouvée encore, [`RailTrackId`]`(u32::MAX)`.
    pub track: RailTrackId,
    /// L'abscisse, sur la voie, du point du rail sous son nœud.
    pub abscissa: f32,
    /// Le segment de la voie qui porte cette abscisse.
    pub segment: u32,
    /// Son avant va-t-il dans le sens de la voie.
    pub forward: bool,
    /// Déraillé : son corps est libre.
    pub derailed: bool,
    /// Un de ses essieux ne porte plus de charge (`gravity`).
    pub lifted: bool,
    /// Il cherche sa voie.
    pub seeking: bool,
    /// Sa vitesse le long de la voie, en blocs/s, positive vers son avant.
    pub speed: f32,
    /// Le chemin parcouru le long de la voie, en blocs, positif vers son avant.
    pub travel: f32,
    /// Le genre de la section en marche sous son premier essieu ([`rail_section_kind`]) ; 0 : aucune.
    pub section: u8,
    /// La courbure de la voie sous lui, en 1/bloc.
    pub curvature: f32,
    /// La pente vers son avant : le sinus de l'angle de la voie avec l'horizontale, positif en montée.
    pub grade: f32,
}

/// Ce qu'un bogie garde d'un état à l'autre de son assembly (ADR-218 D9) : déraillé ou non, et son parcours. Sa place
/// sur la voie se retrouve depuis la pose de son corps.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct BogieSnapshot {
    /// Déraillé.
    pub derailed: bool,
    /// Le chemin parcouru, en blocs.
    pub travel: f32,
}

/// Une section commandée d'une voie (ADR-218 D6), au repère de la voie : de `start` sur `length` blocs dans le sens de
/// la voie, en passant le premier bout sur une voie fermée.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RailSection {
    /// L'abscisse où elle commence, dans le sens de la voie.
    pub start: f32,
    /// Sa longueur, en blocs, strictement positive.
    pub length: f32,
    /// +1 : elle mène dans le sens de la voie ; −1 : à rebours.
    pub sense: f32,
    /// Son genre, voir [`rail_section_kind`].
    pub kind: u8,
    /// La vitesse qu'elle vise, en blocs/s.
    pub speed: f32,
    /// L'effort qu'elle donne à chaque essieu, en newtons.
    pub force: f32,
}

impl RailSection {
    /// La section d'une voie qui va de son bout `from` à son bout `to` (rangs des bouts, dans l'ordre de la voie) : dans
    /// le sens de la voie si `from < to`, à rebours sinon ; sur une voie fermée, toujours dans son sens, quitte à passer
    /// le premier bout. `None` : un rang hors de la voie, ou deux rangs qui ne délimitent rien.
    #[must_use]
    pub fn between(
        track: &RailTrack,
        from: usize,
        to: usize,
        kind: u8,
        speed: f32,
        force: f32,
    ) -> Option<Self> {
        let closed = track.is_closed();
        let ends = track.segments().len() + usize::from(!closed);
        if from >= ends || to >= ends || from == to {
            return None;
        }
        let abscissa = |end: usize| -> f32 {
            track.segments()[..end]
                .iter()
                .map(ax_vehicle::rail::RailSegment::length)
                .sum()
        };
        let (a, b) = (abscissa(from), abscissa(to));
        let (start, length, sense) = if closed {
            (a, (b - a).rem_euclid(track.length()), 1.0)
        } else if a < b {
            (a, b - a, 1.0)
        } else {
            (b, a - b, -1.0)
        };
        let section = Self {
            start,
            length,
            sense,
            kind,
            speed,
            force,
        };
        section.is_valid().then_some(section)
    }

    fn is_valid(&self) -> bool {
        self.start.is_finite()
            && self.length.is_finite()
            && self.length > 0.0
            && (self.sense == 1.0 || self.sense == -1.0)
            && (rail_section_kind::LIFT..=rail_section_kind::LAST).contains(&self.kind)
            && self.speed.is_finite()
            && self.speed >= 0.0
            && self.force.is_finite()
            && self.force > 0.0
    }

    /// L'abscisse `s` est-elle dans la section, sur une voie de longueur `length`.
    fn contains(&self, s: f32, length: f32, closed: bool) -> bool {
        let from = if closed {
            (s - self.start).rem_euclid(length)
        } else {
            s - self.start
        };
        (0.0..=self.length).contains(&from)
    }

    /// La vitesse, le long de la tangente de la voie, que la section donne à un essieu qui y va à `along` ; `None` si
    /// elle le laisse faire.
    fn target(&self, along: f32) -> Option<f32> {
        let own = along * self.sense;
        let wanted = match self.kind {
            rail_section_kind::LIFT | rail_section_kind::STATION => self.speed,
            rail_section_kind::BOOST if own < self.speed => self.speed,
            rail_section_kind::BRAKE if along.abs() > self.speed => {
                return Some(along.signum() * self.speed);
            }
            _ => return None,
        };
        Some(wanted * self.sense)
    }
}

/// Les commandes d'une voie (ADR-218 D6, aiguillages) : ses sections en marche, et la voie où continuer à chacun de ses
/// bouts quand plusieurs s'y raccordent.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RailControls {
    /// Bit `i` : la section `i` est en marche.
    pub active: u32,
    /// L'aiguillage au premier bout, puis au dernier ; `None` : aucune préférence.
    pub next: [Option<RailTrackId>; 2],
}

impl Default for RailControls {
    /// Toutes les sections en marche, aucune préférence.
    fn default() -> Self {
        Self {
            active: u32::MAX,
            next: [None, None],
        }
    }
}

/// Pourquoi une voie ou un bogie est refusé ; chaque refus se nomme (ADR-218, bornes).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RailGuideError {
    /// Le corps n'existe pas dans ce monde, ou n'est pas dynamique.
    MissingBody,
    /// La voie n'existe pas.
    MissingTrack,
    /// Le bogie n'existe pas.
    MissingBogie,
    /// Une valeur non finie, une hauteur négative, une rotation non normée, un réglage de rétention hors de sa plage, un
    /// genre de segment inconnu ou un genre par segment manquant.
    InvalidSetting,
    /// Un bogie sans essieu.
    NoAxle,
    /// Plus de [`MAX_AXLES`] essieux.
    TooManyAxles,
    /// Plus de [`MAX_BOGIES`] bogies dans l'assembly.
    TooManyBogies,
    /// Un essieu à plus de [`MAX_PLACE_GAP`] de la voie.
    OffTrack,
}

/// Les voies et les bogies d'un monde.
#[derive(Debug, Default)]
pub(super) struct Rails {
    tracks: BTreeMap<u32, TrackEntry>,
    bogies: BTreeMap<u32, BogieEntry>,
    next_track: u32,
    next_bogie: u32,
    /// Ce que le conducteur de chaque assembly à bogies moteurs demande au sous-pas, par clé de handle (D6).
    drives: BTreeMap<u64, DriveState>,
}

/// La traction d'une assembly au sous-pas : ce que le conducteur demande, et l'inverseur, que Java sauvegarde par bogie
/// moteur (`REVERSE` du rapport, `SET_RAIL_REVERSE` à la relecture, ADR-218 D6).
#[derive(Clone, Copy, Debug, Default, PartialEq)]
struct DriveState {
    /// Marche arrière : accélérateur et frein s'échangent, comme pour une voiture (ADR-159 D6).
    reverse: bool,
    /// Le temps, en secondes, que la touche de l'autre sens est tenue à l'arrêt.
    hold: f32,
    /// L'accélérateur demandé, dans [0, 1], l'échange fait.
    throttle: f32,
    /// Le frein demandé, dans [0, 1], frein à main compris, l'échange fait.
    brake: f32,
    /// Un conducteur tient le siège `driver`.
    manned: bool,
}

/// Ce que les bogies d'assemblies qui changent de monde emportent (ADR-207 D1).
pub(super) struct LeavingBogies {
    /// Chaque bogie : son assembly, son rang, sa description et son état.
    bogies: Vec<(Handle, u16, BogieSpec, BogieState)>,
    /// La traction de leurs assemblies, par clé de handle : l'inverseur ne vit nulle part ailleurs au natif (D6).
    drives: Vec<(u64, DriveState)>,
}

/// La vitesse, en m/s, sous laquelle une rame sans conducteur est à l'arrêt et que sa force de tenue la retient : celle
/// de la boîte d'une voiture (`NEAR_STOP`).
const PARKED_SPEED: f32 = ax_vehicle::transmission::NEAR_STOP;

#[derive(Debug)]
pub(super) struct TrackEntry {
    track: RailTrack,
    /// Le corps porteur ; `None` : une voie du monde.
    owner: Option<BodyId>,
    /// Une voie du monde : l'origine de son repère, en coordonnées du monde.
    origin: DVec3,
    /// Une voie du monde : son ancre, créée au premier bogie qui s'y engage.
    anchor: Option<BodyId>,
    /// Le genre de chaque segment, voir [`rail_segment_kind`].
    kinds: Vec<u8>,
    /// Ses sections commandées, au plus [`MAX_SECTIONS`].
    sections: Vec<RailSection>,
    /// Ses commandes.
    controls: RailControls,
    /// Sa boîte au repère du porteur, élargie de [`MAX_PLACE_GAP`] : un bogie qui cherche ne regarde que les voies dont
    /// la boîte le contient.
    bounds: (Vec3, Vec3),
}

#[derive(Debug, Clone)]
struct Axle {
    offset: f32,
    /// Sa voie : celle du bogie, ou celle qu'il a prise à un raccord.
    track: u32,
    /// +1 : l'avant du bogie va dans le sens de sa voie ; −1 : à rebours.
    direction: f32,
    joint: Option<ImpulseJointHandle>,
    /// L'abscisse de son point de rail, d'où la recherche du prochain part.
    abscissa: f32,
    /// Il tient le roulis du corps.
    holds_roll: bool,
}

#[derive(Debug, Clone)]
struct BogieEntry {
    assembly: Handle,
    /// Son rang dans son assembly : l'ordre de sa definition.
    index: u16,
    spec: BogieSpec,
    /// +1 : l'avant va dans le sens de la voie ; −1 : à rebours.
    direction: f32,
    axles: Vec<Axle>,
    state: BogieState,
    /// Les sous-pas de recherche qui lui restent ; 0 : il ne cherche pas.
    seeking: u32,
    /// L'abscisse de son nœud sur la voie de son premier essieu, sans la borner aux bouts : le parcours la suit.
    raw: f32,
    /// Le joint du heurtoir, ancré au centre de masse du corps : la vitesse qui arrête le bogie au bout de la voie
    /// passe par lui, non par le rail (voir [`Self::drive_buffer`]).
    buffer: Option<BufferJoint>,
}

/// Le joint du heurtoir d'un bogie, et le corps porteur de sa voie à sa création.
#[derive(Debug, Clone, Copy)]
struct BufferJoint {
    handle: ImpulseJointHandle,
    carrier: BodyId,
}

/// Ce qu'un essieu demande au heurtoir d'un pas : la vitesse que le bogie ne doit pas passer vers le bout, et de quoi
/// poser le joint du heurtoir sur le repère de la voie de cet essieu.
#[derive(Debug, Clone, Copy)]
struct StopRequest {
    /// La vitesse permise vers le bout, en blocs/s, positive : `√(2·a·d)` à `d` du bout.
    allowed: f32,
    /// Sa vitesse visée, relative au repère du joint (le long de son X).
    target: f32,
    /// La vitesse dont le repère avance le long de son X.
    slide: f32,
    /// Sa voie.
    track: u32,
    /// Le repère du joint à la voie : sa position et sa rotation.
    frame: (Vec3, Quat),
}

/// Aucune voie encore.
const NO_TRACK: RailTrackId = RailTrackId(u32::MAX);

impl BogieSpec {
    fn is_valid(&self) -> bool {
        let (position, rotation) = self.frame;
        let retention = match self.retention {
            RailRetention::Captive { break_force } => break_force.is_finite() && break_force >= 0.0,
            RailRetention::Gravity {
                derail_ratio,
                flange,
            } => {
                derail_ratio.is_finite() && derail_ratio > 0.0 && flange.is_finite() && flange > 0.0
            }
        };
        position.is_finite()
            && rotation.is_finite()
            && (rotation.length() - 1.0).abs() < 1.0e-3
            && self.height.is_finite()
            && self.height >= 0.0
            && self.axles.iter().all(|a| a.is_finite())
            && self.powered.is_none_or(|p| p.is_sound())
            && self.traction.is_none_or(|t| t.is_sound())
            && (!self.driven || self.traction.is_some())
            && retention
    }

    /// Le point de rail d'un essieu, au repère du corps.
    fn contact(&self, offset: f32) -> Vec3 {
        self.frame.0 + self.frame.1 * Vec3::new(0.0, -self.height, -offset)
    }

    /// Le point de rail sous le nœud, au repère du corps.
    fn node_contact(&self) -> Vec3 {
        self.contact(0.0)
    }

    /// Le repère d'un essieu au corps : X l'avant, Y le haut, Z la droite.
    fn axle_rotation(&self) -> Quat {
        self.frame.1 * Quat::from_mat3(&Mat3::from_cols(-Vec3::Z, Vec3::Y, Vec3::X))
    }
}

/// Le repère du joint d'un essieu au porteur, à un point de la voie : X la tangente dans le sens de l'avant du bogie, Y le
/// haut, Z la droite.
fn track_rotation(frame: &RailFrame, direction: f32) -> Quat {
    let x = frame.tangent * direction;
    Quat::from_mat3(&Mat3::from_cols(x, frame.up, x.cross(frame.up))).normalize()
}

/// La vitesse angulaire, en rad/s, qui mène `from` à `to` en `dt` ; sans `sin` ni `cos` (C-16) : le tournant d'un pas est
/// petit, et le correctif P7 le rend de la même façon.
fn turn_rate(from: Quat, to: Quat, dt: f32) -> Vec3 {
    let mut q = to * from.inverse();
    if q.w < 0.0 {
        q = -q;
    }
    Vec3::new(q.x, q.y, q.z) * (2.0 / dt)
}

/// La pose du porteur, et de quoi connaître sa vitesse en un point du monde.
struct Carrier {
    pose: RapierPose,
    linear: Vec3,
    angular: Vec3,
    center: Vec3,
}

impl Carrier {
    fn of(body: &RigidBody) -> Self {
        Self {
            pose: *body.position(),
            linear: body.linvel(),
            angular: body.angvel(),
            center: body.center_of_mass(),
        }
    }

    /// Un repère fixe, en `translation` du monde local.
    fn fixed(translation: Vec3) -> Self {
        Self {
            pose: RapierPose::from_parts(translation, Quat::IDENTITY),
            linear: Vec3::ZERO,
            angular: Vec3::ZERO,
            center: translation,
        }
    }

    fn velocity_at(&self, point: Vec3) -> Vec3 {
        self.linear + self.angular.cross(point - self.center)
    }

    fn to_track(&self, point: Vec3) -> Vec3 {
        self.pose.inverse_transform_point(point)
    }

    fn to_track_vector(&self, vector: Vec3) -> Vec3 {
        self.pose.rotation.inverse() * vector
    }
}

/// La différence d'abscisses `b − a` sur une voie, au plus court sur une voie fermée.
fn advance_between(track: &RailTrack, a: f32, b: f32) -> f32 {
    let delta = b - a;
    if !track.is_closed() {
        return delta;
    }
    let length = track.length();
    if delta > length * 0.5 {
        delta - length
    } else if delta < -length * 0.5 {
        delta + length
    } else {
        delta
    }
}

/// La boîte d'une voie, élargie de [`MAX_PLACE_GAP`].
fn track_bounds(track: &RailTrack) -> (Vec3, Vec3) {
    let mut low = Vec3::splat(f32::INFINITY);
    let mut high = Vec3::splat(f32::NEG_INFINITY);
    let steps = 16;
    for k in 0..=steps {
        let point = track
            .frame(track.length() * k as f32 / steps as f32)
            .position;
        low = low.min(point);
        high = high.max(point);
    }
    for segment in track.segments() {
        for k in 0..=8 {
            let point = segment.frame(segment.length() * k as f32 / 8.0).position;
            low = low.min(point);
            high = high.max(point);
        }
    }
    let margin = Vec3::splat(MAX_PLACE_GAP);
    (low - margin, high + margin)
}

fn inside(bounds: &(Vec3, Vec3), point: Vec3) -> bool {
    point.cmpge(bounds.0).all() && point.cmple(bounds.1).all()
}

impl PhysicsWorld {
    /// Ajoute une voie, au repère de `owner` (une voie qui bouge avec ce corps, et lui rend la réaction) ou du monde local
    /// d'aujourd'hui. Ses segments sont d'un même genre, simple. Le monde la numérote.
    ///
    /// # Errors
    ///
    /// [`RailGuideError::MissingBody`] : `owner` n'existe pas dans ce monde.
    pub fn add_rail_track(
        &mut self,
        owner: Option<BodyId>,
        track: RailTrack,
    ) -> Result<RailTrackId, RailGuideError> {
        if let Some(owner) = owner {
            if self.inner.bodies.get(owner.handle()).is_none() {
                return Err(RailGuideError::MissingBody);
            }
        }
        let id = AUTO_TRACK_BASE + self.rails.next_track;
        self.rails.next_track += 1;
        let kinds = vec![rail_segment_kind::PLAIN; track.segments().len()];
        let bounds = track_bounds(&track);
        self.rails.tracks.insert(
            id,
            TrackEntry {
                track,
                owner,
                origin: self.origin.origin(),
                anchor: None,
                kinds,
                sections: Vec::new(),
                controls: RailControls::default(),
                bounds,
            },
        );
        Ok(RailTrackId(id))
    }

    /// Pose ou remplace la voie du monde `id`, de repère à `origin` (coordonnées du monde), un genre par segment
    /// ([`rail_segment_kind`]). Les bogies qui roulaient sur la voie remplacée cherchent leur voie de nouveau.
    ///
    /// # Errors
    ///
    /// [`RailGuideError::InvalidSetting`] : un identifiant des voies numérotées par le monde, une origine non finie, un
    /// genre inconnu ou pas un genre par segment.
    pub fn set_world_rail_track(
        &mut self,
        id: RailTrackId,
        origin: DVec3,
        track: RailTrack,
        kinds: Vec<u8>,
    ) -> Result<(), RailGuideError> {
        if id.0 >= AUTO_TRACK_BASE
            || !origin.is_finite()
            || kinds.len() != track.segments().len()
            || kinds.iter().any(|kind| *kind > rail_segment_kind::LAST)
        {
            return Err(RailGuideError::InvalidSetting);
        }
        self.remove_rail_track(id);
        let bounds = track_bounds(&track);
        self.rails.tracks.insert(
            id.0,
            TrackEntry {
                track,
                owner: None,
                origin,
                anchor: None,
                kinds,
                sections: Vec::new(),
                controls: RailControls::default(),
                bounds,
            },
        );
        Ok(())
    }

    /// Retire une voie ; les bogies qui y roulaient cherchent leur voie de nouveau. Faux si elle n'existe pas.
    pub fn remove_rail_track(&mut self, id: RailTrackId) -> bool {
        let riding: Vec<u32> = self
            .rails
            .bogies
            .iter()
            .filter(|(_, bogie)| {
                !bogie.state.derailed
                    && (bogie.state.track == id
                        || bogie.axles.iter().any(|axle| axle.track == id.0))
            })
            .map(|(key, _)| *key)
            .collect();
        for key in riding {
            self.disengage_bogie(key);
            if let Some(bogie) = self.rails.bogies.get_mut(&key) {
                bogie.seeking = SEEK_SUBSTEPS;
                bogie.state.seeking = true;
                bogie.state.track = NO_TRACK;
            }
        }
        let Some(entry) = self.rails.tracks.remove(&id.0) else {
            return false;
        };
        if let Some(anchor) = entry.anchor {
            self.inner.bodies.remove(
                anchor.handle(),
                &mut self.inner.islands,
                &mut self.inner.colliders,
                &mut self.inner.impulse_joints,
                &mut self.inner.multibody_joints,
                true,
            );
        }
        true
    }

    /// Pose ou remplace la voie `id`, portée par le corps `owner` (ADR-218 D2, tranche 3) : ses bouts sont au repère de
    /// ce corps, elle bouge avec lui et lui rend la réaction ; elle part avec lui d'une grappe à l'autre, et disparaît
    /// avec lui. Un genre par segment. Les bogies qui roulaient sur la voie remplacée cherchent leur voie de nouveau.
    ///
    /// # Errors
    ///
    /// [`RailGuideError::MissingBody`] : `owner` n'existe pas ou n'est pas dynamique ; [`RailGuideError::InvalidSetting`] :
    /// un identifiant des voies numérotées par le monde, un genre inconnu ou pas un genre par segment.
    pub fn set_owned_rail_track(
        &mut self,
        id: RailTrackId,
        owner: BodyId,
        track: RailTrack,
        kinds: Vec<u8>,
    ) -> Result<(), RailGuideError> {
        if id.0 >= AUTO_TRACK_BASE
            || kinds.len() != track.segments().len()
            || kinds.iter().any(|kind| *kind > rail_segment_kind::LAST)
        {
            return Err(RailGuideError::InvalidSetting);
        }
        if self.inner.bodies.get(owner.handle()).is_none() {
            return Err(RailGuideError::MissingBody);
        }
        self.remove_rail_track(id);
        let bounds = track_bounds(&track);
        self.rails.tracks.insert(
            id.0,
            TrackEntry {
                track,
                owner: Some(owner),
                origin: DVec3::ZERO,
                anchor: None,
                kinds,
                sections: Vec::new(),
                controls: RailControls::default(),
                bounds,
            },
        );
        Ok(())
    }

    /// Les sections commandées de la voie `id` (ADR-218 D6), qui remplacent les précédentes.
    ///
    /// # Errors
    ///
    /// [`RailGuideError::MissingTrack`] ; [`RailGuideError::InvalidSetting`] : plus de [`MAX_SECTIONS`] sections, ou une
    /// section invalide (genre inconnu, longueur nulle, vitesse négative, effort nul, valeur non finie), ou qui dépasse
    /// la voie ouverte.
    pub fn set_rail_sections(
        &mut self,
        id: RailTrackId,
        sections: Vec<RailSection>,
    ) -> Result<(), RailGuideError> {
        let Some(entry) = self.rails.tracks.get_mut(&id.0) else {
            return Err(RailGuideError::MissingTrack);
        };
        let length = entry.track.length();
        let closed = entry.track.is_closed();
        let fits = |section: &RailSection| {
            section.is_valid()
                && (closed && section.length <= length + 1.0e-3
                    || section.start >= -1.0e-3
                        && section.start + section.length <= length + 1.0e-3)
        };
        if sections.len() > MAX_SECTIONS || !sections.iter().all(fits) {
            return Err(RailGuideError::InvalidSetting);
        }
        entry.sections = sections;
        Ok(())
    }

    /// Les commandes de la voie `id` : ses sections en marche et ses aiguillages. Faux si elle n'existe pas. Les corps
    /// des bogies qui y roulent se réveillent : un wagon endormi sur une section qu'on met en marche part.
    pub fn set_rail_controls(&mut self, id: RailTrackId, controls: RailControls) -> bool {
        let Some(entry) = self.rails.tracks.get_mut(&id.0) else {
            return false;
        };
        let changed = entry.controls != controls;
        entry.controls = controls;
        if changed {
            let riding: Vec<BodyId> = self
                .rails
                .bogies
                .values()
                .filter(|bogie| {
                    !bogie.state.derailed && bogie.axles.iter().any(|axle| axle.track == id.0)
                })
                .map(|bogie| bogie.spec.body)
                .collect();
            for body in riding {
                if let Some(body) = self.inner.bodies.get_mut(body.handle()) {
                    body.wake_up(true);
                }
            }
        }
        true
    }

    /// Les commandes de la voie `id`.
    #[must_use]
    pub fn rail_controls(&self, id: RailTrackId) -> Option<RailControls> {
        self.rails.tracks.get(&id.0).map(|entry| entry.controls)
    }

    /// Les sections de la voie `id`.
    #[must_use]
    pub fn rail_sections(&self, id: RailTrackId) -> Option<&[RailSection]> {
        self.rails
            .tracks
            .get(&id.0)
            .map(|entry| entry.sections.as_slice())
    }

    /// Les voies portées par des corps qui quittent ce monde (ADR-207 D1) ; [`Self::adopt_rail_tracks`] les reçoit.
    pub(super) fn take_rail_tracks(
        &mut self,
        to_body: &dyn Fn(BodyId) -> Option<BodyId>,
    ) -> Vec<(u32, TrackEntry)> {
        let ids: Vec<u32> = self
            .rails
            .tracks
            .iter()
            .filter(|(_, entry)| entry.owner.and_then(to_body).is_some())
            .map(|(id, _)| *id)
            .collect();
        ids.into_iter()
            .filter_map(|id| self.rails.tracks.remove(&id).map(|entry| (id, entry)))
            .collect()
    }

    /// Reçoit les voies portées par des corps venus d'un autre monde.
    pub(super) fn adopt_rail_tracks(
        &mut self,
        tracks: Vec<(u32, TrackEntry)>,
        to_body: &dyn Fn(BodyId) -> Option<BodyId>,
    ) {
        for (id, mut entry) in tracks {
            entry.owner = entry.owner.and_then(to_body);
            if entry.owner.is_some() {
                self.rails.tracks.insert(id, entry);
            }
        }
    }

    /// Les voies dont le corps porteur a disparu partent ; leurs bogies cherchent leur voie au pas suivant.
    fn drop_orphan_tracks(&mut self) {
        let orphans: Vec<u32> = self
            .rails
            .tracks
            .iter()
            .filter(|(_, entry)| {
                entry
                    .owner
                    .is_some_and(|owner| self.inner.bodies.get(owner.handle()).is_none())
            })
            .map(|(id, _)| *id)
            .collect();
        for id in orphans {
            self.remove_rail_track(RailTrackId(id));
        }
    }

    /// La voie qui continue celle-ci à son premier bout (`far` faux) ou à son dernier (ADR-218 tranche 3), pour le
    /// bogie `bogie` : sa voie, le bout par lequel on y entre (faux : le premier) ; `None` sans raccord.
    fn junction(&self, track: u32, far: bool, bogie: u32) -> Option<(u32, bool)> {
        let entry = self.rails.tracks.get(&track)?;
        if entry.track.is_closed() {
            return None;
        }
        let carrier = self.carrier_of(track)?;
        let end = entry
            .track
            .frame(if far { entry.track.length() } else { 0.0 });
        let point = carrier.pose.transform_point(end.position);
        // Le sens de marche en sortant : la tangente au dernier bout, son opposé au premier.
        let leaving = carrier.pose.rotation * end.tangent * if far { 1.0 } else { -1.0 };
        let mut candidates: Vec<(u32, bool)> = Vec::new();
        for (other, candidate) in &self.rails.tracks {
            if *other == track || candidate.track.is_closed() {
                continue;
            }
            let Some(other_carrier) = self.carrier_of(*other) else {
                continue;
            };
            for enter_far in [false, true] {
                let frame = candidate.track.frame(if enter_far {
                    candidate.track.length()
                } else {
                    0.0
                });
                let there = other_carrier.pose.transform_point(frame.position);
                // Le sens de marche en entrant : la tangente au premier bout, son opposé au dernier.
                let entering = other_carrier.pose.rotation
                    * frame.tangent
                    * if enter_far { -1.0 } else { 1.0 };
                if (there - point).length() <= JOIN_GAP && entering.dot(leaving) >= JOIN_COS {
                    candidates.push((*other, enter_far));
                }
            }
        }
        if candidates.is_empty() {
            return None;
        }
        let preferred = entry.controls.next[usize::from(far)];
        if let Some(chosen) = candidates
            .iter()
            .find(|(other, _)| preferred == Some(RailTrackId(*other)))
        {
            return Some(*chosen);
        }
        let held: Vec<u32> = self
            .rails
            .bogies
            .get(&bogie)
            .map(|b| b.axles.iter().map(|axle| axle.track).collect())
            .unwrap_or_default();
        if let Some(chosen) = candidates.iter().find(|(other, _)| held.contains(other)) {
            return Some(*chosen);
        }
        candidates.into_iter().min()
    }

    /// La section en marche de la voie `track` sous l'abscisse `s`.
    fn active_section(&self, track: u32, s: f32) -> Option<RailSection> {
        let entry = self.rails.tracks.get(&track)?;
        let length = entry.track.length();
        let closed = entry.track.is_closed();
        entry
            .sections
            .iter()
            .enumerate()
            .find(|(rank, section)| {
                entry.controls.active & (1 << rank) != 0 && section.contains(s, length, closed)
            })
            .map(|(_, section)| *section)
    }

    /// Les essieux d'un bogie passés au bout raccordé de leur voie y changent de voie (ADR-218 tranche 3) : leur joint
    /// est refait sur la voie qui continue, à l'abscisse du point le plus proche.
    fn cross_junctions(&mut self, id: u32) {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return;
        };
        if bogie.state.derailed || bogie.seeking > 0 {
            return;
        }
        let Some(body) = self.inner.bodies.get(bogie.spec.body.handle()) else {
            return;
        };
        let body_pose = *body.position();
        let front = body_pose.rotation * (bogie.spec.frame.1 * -Vec3::Z);
        let mut crossings = Vec::new();
        for (rank, axle) in bogie.axles.iter().enumerate() {
            let Some(entry) = self.rails.tracks.get(&axle.track) else {
                continue;
            };
            if entry.track.is_closed() {
                continue;
            }
            let Some(carrier) = self.carrier_of(axle.track) else {
                continue;
            };
            let world = body_pose.transform_point(bogie.spec.contact(axle.offset));
            let s = entry.track.closest(carrier.to_track(world), axle.abscissa);
            let far = if s > entry.track.length() {
                true
            } else if s < 0.0 {
                false
            } else {
                continue;
            };
            let Some((next, enter_far)) = self.junction(axle.track, far, id) else {
                continue;
            };
            let Some(next_carrier) = self.carrier_of(next) else {
                continue;
            };
            let next_track = &self.rails.tracks[&next].track;
            let guess = if enter_far { next_track.length() } else { 0.0 };
            let abscissa = next_track
                .closest(next_carrier.to_track(world), guess)
                .clamp(0.0, next_track.length());
            let tangent = next_track.frame(abscissa).tangent;
            let direction = if next_carrier.to_track_vector(front).dot(tangent) >= 0.0 {
                1.0
            } else {
                -1.0
            };
            crossings.push((rank, next, abscissa, direction));
        }
        for (rank, next, abscissa, direction) in crossings {
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                let axle = &mut bogie.axles[rank];
                if let Some(handle) = axle.joint.take() {
                    self.inner.impulse_joints.remove(handle, true);
                }
                axle.track = next;
                axle.abscissa = abscissa;
                axle.direction = direction;
                if rank == 0 {
                    bogie.direction = direction;
                }
            }
            self.engage_axle(id, rank);
        }
    }

    /// La voie `id`.
    #[must_use]
    pub fn rail_track(&self, id: RailTrackId) -> Option<&RailTrack> {
        self.rails.tracks.get(&id.0).map(|entry| &entry.track)
    }

    /// Le nombre de voies du monde.
    #[must_use]
    pub fn rail_track_count(&self) -> usize {
        self.rails.tracks.len()
    }

    /// Le porteur d'une voie : le corps qui la porte, son ancre, ou son repère fixe tant qu'elle n'en a pas.
    fn carrier_of(&self, track: u32) -> Option<Carrier> {
        let entry = self.rails.tracks.get(&track)?;
        match entry.owner.or(entry.anchor) {
            Some(id) => self.inner.bodies.get(id.handle()).map(Carrier::of),
            None => Some(Carrier::fixed(
                (entry.origin - self.origin.origin()).as_vec3(),
            )),
        }
    }

    /// Le corps auquel les essieux d'une voie se joignent : son porteur, ou son ancre, créée au besoin à son repère.
    fn carrier_body(&mut self, track: u32) -> Option<BodyId> {
        let entry = self.rails.tracks.get(&track)?;
        if let Some(id) = entry.owner.or(entry.anchor) {
            return self.inner.bodies.get(id.handle()).map(|_| id);
        }
        let translation = (entry.origin - self.origin.origin()).as_vec3();
        let handle = self
            .inner
            .bodies
            .insert(RigidBodyBuilder::fixed().translation(translation).build());
        let anchor = BodyId::from_handle(handle);
        if let Some(entry) = self.rails.tracks.get_mut(&track) {
            entry.anchor = Some(anchor);
        }
        Some(anchor)
    }

    fn check_spec(&self, assembly: Handle, spec: &BogieSpec) -> Result<(), RailGuideError> {
        if spec.axles.is_empty() {
            return Err(RailGuideError::NoAxle);
        }
        if spec.axles.len() > MAX_AXLES {
            return Err(RailGuideError::TooManyAxles);
        }
        if !spec.is_valid() {
            return Err(RailGuideError::InvalidSetting);
        }
        let Some(body) = self.inner.bodies.get(spec.body.handle()) else {
            return Err(RailGuideError::MissingBody);
        };
        let anchor = self
            .rails
            .tracks
            .values()
            .any(|entry| entry.anchor == Some(spec.body));
        if !body.is_dynamic() || anchor {
            return Err(RailGuideError::MissingBody);
        }
        let count = self
            .rails
            .bogies
            .values()
            .filter(|bogie| bogie.assembly == assembly)
            .count();
        if count >= MAX_BOGIES {
            return Err(RailGuideError::TooManyBogies);
        }
        Ok(())
    }

    fn insert_bogie(&mut self, assembly: Handle, spec: &BogieSpec) -> u32 {
        let index = self
            .rails
            .bogies
            .values()
            .filter(|bogie| bogie.assembly == assembly)
            .count() as u16;
        let id = self.rails.next_bogie;
        self.rails.next_bogie += 1;
        let axles = spec
            .axles
            .iter()
            .map(|offset| Axle {
                offset: *offset,
                track: NO_TRACK.0,
                direction: 1.0,
                joint: None,
                abscissa: 0.0,
                holds_roll: false,
            })
            .collect();
        self.rails.bogies.insert(
            id,
            BogieEntry {
                assembly,
                index,
                spec: spec.clone(),
                direction: 1.0,
                axles,
                state: BogieState {
                    track: NO_TRACK,
                    abscissa: 0.0,
                    segment: 0,
                    forward: true,
                    derailed: false,
                    lifted: false,
                    seeking: false,
                    speed: 0.0,
                    travel: 0.0,
                    section: 0,
                    curvature: 0.0,
                    grade: 0.0,
                },
                seeking: 0,
                raw: 0.0,
                buffer: None,
            },
        );
        id
    }

    /// Pose un bogie sur une voie : chaque essieu y est tenu dès le pas suivant (ADR-218 D3, D4).
    ///
    /// # Errors
    ///
    /// [`RailGuideError`] : corps ou voie absents, réglage invalide, aucun ou trop d'essieux, trop de bogies dans
    /// l'assembly, un essieu trop loin de la voie.
    pub fn add_bogie(
        &mut self,
        assembly: Handle,
        track: RailTrackId,
        spec: &BogieSpec,
    ) -> Result<BogieId, RailGuideError> {
        self.check_spec(assembly, spec)?;
        if !self.rails.tracks.contains_key(&track.0) {
            return Err(RailGuideError::MissingTrack);
        }
        if self.fit_on(spec, track.0).is_none() {
            return Err(RailGuideError::OffTrack);
        }
        let id = self.insert_bogie(assembly, spec);
        self.seat_bogie(id, track.0);
        Ok(BogieId(id))
    }

    /// Fait d'une assembly un véhicule sur rails : ses bogies, dans l'ordre de sa definition, cherchent leur voie
    /// (ADR-218 D3). Rend le nombre de bogies posés ; un bogie refusé ne l'est pas.
    pub fn attach_rail_bogies(&mut self, assembly: Handle, specs: &[BogieSpec]) -> usize {
        let mut created = 0;
        for spec in specs {
            if self.check_spec(assembly, spec).is_err() {
                continue;
            }
            let id = self.insert_bogie(assembly, spec);
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                bogie.seeking = SEEK_SUBSTEPS;
                bogie.state.seeking = true;
            }
            created += 1;
        }
        created
    }

    /// Les bogies d'une assembly, dans leur ordre.
    fn bogies_of(&self, assembly: Handle) -> Vec<u32> {
        let mut ids: Vec<(u16, u32)> = self
            .rails
            .bogies
            .iter()
            .filter(|(_, bogie)| bogie.assembly == assembly)
            .map(|(id, bogie)| (bogie.index, *id))
            .collect();
        ids.sort_unstable();
        ids.into_iter().map(|(_, id)| id).collect()
    }

    /// Le nombre de bogies d'une assembly.
    #[must_use]
    pub fn rail_bogie_count(&self, assembly: Handle) -> usize {
        self.bogies_of(assembly).len()
    }

    /// Les identifiants des bogies d'une assembly, dans leur ordre.
    #[must_use]
    pub fn rail_bogies(&self, assembly: Handle) -> Vec<BogieId> {
        self.bogies_of(assembly).into_iter().map(BogieId).collect()
    }

    /// Pose sur la voie les bogies d'une assembly (ADR-218 D5, D10) : elle prend l'assiette et le lacet de la voie sous
    /// le nœud de son premier bogie, ce nœud au rail ([`Self::align_on_track`]) ; puis chaque bogie cherche la voie la plus
    /// proche de ses essieux, déraillé ou non. Faux si elle n'a aucun bogie.
    pub fn place_on_rail(&mut self, assembly: Handle) -> bool {
        let ids = self.bogies_of(assembly);
        for id in &ids {
            self.disengage_bogie(*id);
        }
        if let Some(first) = ids.first() {
            self.align_on_track(assembly, *first);
        }
        for id in &ids {
            if let Some(bogie) = self.rails.bogies.get_mut(id) {
                bogie.state.derailed = false;
                bogie.state.lifted = false;
                bogie.state.seeking = true;
                bogie.seeking = SEEK_SUBSTEPS;
            }
        }
        !ids.is_empty()
    }

    /// Redresse une assembly sur la voie la plus proche du nœud d'un de ses bogies (à [`MAX_PLACE_GAP`] au plus) : son
    /// avant dans le sens de la voie que le sien suit le mieux, le haut du bogie au haut de la voie, le nœud au point du
    /// rail dessous. Un wagon posé à plat sur une pente retrouvait sa voie à un demi-bloc près, puis déraillait, un essieu
    /// soulevé de plus que son boudin : la pose le met d'abord à l'assiette de la voie. D'un même mouvement rigide
    /// ([`PhysicsWorld::move_assembly`]), vitesses tournées avec lui. Faux sans voie à portée.
    fn align_on_track(&mut self, assembly: Handle, id: u32) -> bool {
        let Some(spec) = self.rails.bogies.get(&id).map(|b| b.spec.clone()) else {
            return false;
        };
        let Some(old) = self
            .inner
            .bodies
            .get(spec.body.handle())
            .map(|b| *b.position())
        else {
            return false;
        };
        let mut best: Option<(f32, u32, f32)> = None;
        for (track, entry) in &self.rails.tracks {
            let Some(carrier) = self.carrier_of(*track) else {
                continue;
            };
            let node = carrier.to_track(old.transform_point(spec.node_contact()));
            if !inside(&entry.bounds, node) {
                continue;
            }
            let (abscissa, gap) = entry.track.nearest(node);
            if gap <= MAX_PLACE_GAP && best.is_none_or(|(least, _, _)| gap < least) {
                best = Some((gap, *track, abscissa));
            }
        }
        let Some((_, track, abscissa)) = best else {
            return false;
        };
        let Some(carrier) = self.carrier_of(track) else {
            return false;
        };
        let frame = self.rails.tracks[&track].track.frame(abscissa);
        let forward = carrier.to_track_vector(old.rotation * (spec.frame.1 * -Vec3::Z));
        let direction = if forward.dot(frame.tangent) >= 0.0 {
            1.0
        } else {
            -1.0
        };
        let rotation = (carrier.pose.rotation
            * track_rotation(&frame, direction)
            * spec.axle_rotation().inverse())
        .normalize();
        let translation =
            carrier.pose.transform_point(frame.position) - rotation * spec.node_contact();
        // Le même mouvement rigide pour tous les corps : le delta de ce corps-ci, appliqué au corps racine.
        let Some(root) = self
            .members
            .get(&handle_key(assembly))
            .and_then(|members| members.first())
            .copied()
        else {
            return false;
        };
        let Some(root_pose) = self.pose(root) else {
            return false;
        };
        let turn = rotation * old.rotation.inverse();
        self.move_assembly(
            assembly,
            translation + turn * (root_pose.translation - old.translation),
            (turn * root_pose.rotation).normalize(),
            false,
        )
    }

    /// Fait dérailler tous les bogies d'une assembly. Faux si elle n'en a aucun.
    pub fn derail_assembly(&mut self, assembly: Handle) -> bool {
        let ids = self.bogies_of(assembly);
        for id in &ids {
            self.derail_bogie(BogieId(*id));
        }
        !ids.is_empty()
    }

    /// Où les essieux d'un bogie se poseraient sur une voie : l'abscisse de chacun, le sens du bogie, l'abscisse de son
    /// nœud et le plus grand écart ; `None` si un essieu est à plus de [`MAX_PLACE_GAP`].
    fn fit_on(&self, spec: &BogieSpec, track: u32) -> Option<(Vec<f32>, f32, f32, f32)> {
        let body = self.inner.bodies.get(spec.body.handle())?;
        let carrier = self.carrier_of(track)?;
        let entry = self.rails.tracks.get(&track)?;
        let body_pose = *body.position();
        let node = carrier.to_track(body_pose.transform_point(spec.node_contact()));
        if !inside(&entry.bounds, node) {
            return None;
        }
        let rail = &entry.track;
        let mut abscissae = Vec::with_capacity(spec.axles.len());
        let mut worst: f32 = 0.0;
        for offset in &spec.axles {
            let point = carrier.to_track(body_pose.transform_point(spec.contact(*offset)));
            let (abscissa, gap) = rail.nearest(point);
            if gap > MAX_PLACE_GAP {
                return None;
            }
            worst = worst.max(gap);
            abscissae.push(abscissa);
        }
        let (node_abscissa, _) = rail.nearest(node);
        let frame = rail.frame(node_abscissa);
        let forward = carrier.to_track_vector(body_pose.rotation * (spec.frame.1 * -Vec3::Z));
        let direction = if forward.dot(frame.tangent) >= 0.0 {
            1.0
        } else {
            -1.0
        };
        Some((abscissae, direction, node_abscissa, worst))
    }

    /// Engage un bogie sur une voie où il tient ([`Self::fit_on`]).
    fn seat_bogie(&mut self, id: u32, track: u32) -> bool {
        let Some(spec) = self.rails.bogies.get(&id).map(|b| b.spec.clone()) else {
            return false;
        };
        let Some((abscissae, direction, node, _)) = self.fit_on(&spec, track) else {
            return false;
        };
        let Some(bogie) = self.rails.bogies.get_mut(&id) else {
            return false;
        };
        for (axle, abscissa) in bogie.axles.iter_mut().zip(abscissae) {
            axle.abscissa = abscissa;
            axle.track = track;
            axle.direction = direction;
        }
        bogie.direction = direction;
        bogie.state.track = RailTrackId(track);
        bogie.state.abscissa = node;
        bogie.raw = node;
        bogie.state.forward = direction > 0.0;
        bogie.state.derailed = false;
        bogie.state.seeking = false;
        bogie.seeking = 0;
        self.engage_bogie(id);
        self.refresh_bogie_state(id, 0.0);
        true
    }

    /// Un bogie qui cherche sa voie : la voie où tous ses essieux tiennent au plus près, dans l'ordre des voies à égalité.
    fn seek_bogie(&mut self, id: u32) -> bool {
        let Some(spec) = self.rails.bogies.get(&id).map(|b| b.spec.clone()) else {
            return false;
        };
        let mut best: Option<(f32, u32)> = None;
        for track in self.rails.tracks.keys() {
            if let Some((_, _, _, worst)) = self.fit_on(&spec, *track) {
                if best.is_none_or(|(gap, _)| worst < gap) {
                    best = Some((worst, *track));
                }
            }
        }
        best.is_some_and(|(_, track)| self.seat_bogie(id, track))
    }

    /// Crée les joints des essieux d'un bogie, chacun sur sa voie, à son abscisse.
    fn engage_bogie(&mut self, id: u32) {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return;
        };
        let body = bogie.spec.body;
        // Le roulis d'un corps n'est tenu qu'une fois : par le premier essieu du premier bogie engagé sur lui.
        let roll_taken = self.rails.bogies.iter().any(|(other, entry)| {
            *other != id
                && entry.spec.body == body
                && !entry.state.derailed
                && entry
                    .axles
                    .iter()
                    .any(|axle| axle.holds_roll && axle.joint.is_some())
        });
        let count = bogie.axles.len();
        if let Some(bogie) = self.rails.bogies.get_mut(&id) {
            for (rank, axle) in bogie.axles.iter_mut().enumerate() {
                axle.holds_roll = rank == 0 && !roll_taken;
            }
            bogie.state.derailed = false;
        }
        for rank in 0..count {
            self.engage_axle(id, rank);
        }
    }

    /// Crée le joint d'un essieu sur sa voie, à son abscisse.
    fn engage_axle(&mut self, id: u32, rank: usize) {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return;
        };
        let body = bogie.spec.body;
        let track = bogie.axles[rank].track;
        if self.inner.bodies.get(body.handle()).is_none() {
            return;
        }
        let Some(carrier) = self.carrier_body(track) else {
            return;
        };
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return;
        };
        let axle = &bogie.axles[rank];
        let rail = &self.rails.tracks[&track].track;
        let frame = rail.frame(axle.abscissa);
        let joint = axle_joint(
            &bogie.spec,
            axle.offset,
            &frame,
            axle.direction,
            axle.holds_roll,
        );
        let handle = self
            .inner
            .impulse_joints
            .insert(carrier.handle(), body.handle(), joint, true);
        if let Some(bogie) = self.rails.bogies.get_mut(&id) {
            bogie.axles[rank].joint = Some(handle);
        }
    }

    /// Retire les joints des essieux d'un bogie.
    fn disengage_bogie(&mut self, id: u32) {
        let Some(bogie) = self.rails.bogies.get_mut(&id) else {
            return;
        };
        for axle in &mut bogie.axles {
            if let Some(handle) = axle.joint.take() {
                self.inner.impulse_joints.remove(handle, true);
            }
            axle.holds_roll = false;
        }
        if let Some(buffer) = bogie.buffer.take() {
            self.inner.impulse_joints.remove(buffer.handle, true);
        }
    }

    /// Le heurtoir d'un pas (ADR-218 D5, tranche 8) : le moteur qui ne laisse au bogie que la vitesse qui l'arrête au
    /// bout. Il vit sur un joint à part, ancré au **centre de masse** du corps, sans aucun axe bloqué : un heurtoir pousse
    /// à hauteur de caisse, et l'effort qui arrête le wagon n'a pas de bras de levier sur ses essieux. Posé au rail, ce
    /// même effort (20 m/s² sur 0,35 bloc de centre de masse, 1,2 d'empattement : 7 contre 5,9, la moitié de `g` par le
    /// demi-empattement) soulevait l'essieu arrière et faisait basculer le wagon, mesuré dès 4 m/s. `None` : le moteur
    /// est lâché ; le joint reste, sans effet.
    fn drive_buffer(&mut self, id: u32, stop: Option<StopRequest>) {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return;
        };
        let Some(stop) = stop else {
            if let Some(buffer) = bogie.buffer {
                if let Some(joint) = self.inner.impulse_joints.get_mut(buffer.handle, false) {
                    joint.data.set_axion_frame_velocity([0.0; 6]);
                    joint.data.motor_axes.remove(JointAxesMask::LIN_X);
                }
            }
            return;
        };
        let body = bogie.spec.body;
        let axle_rotation = bogie.spec.axle_rotation();
        let Some(carrier) = self.carrier_body(stop.track) else {
            return;
        };
        let Some(centre) = self
            .inner
            .bodies
            .get(body.handle())
            .map(|b| b.position().inverse_transform_point(b.center_of_mass()))
        else {
            return;
        };
        let stale = self
            .rails
            .bogies
            .get(&id)
            .and_then(|b| b.buffer)
            .filter(|buffer| buffer.carrier != carrier);
        if let Some(buffer) = stale {
            self.inner.impulse_joints.remove(buffer.handle, true);
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                bogie.buffer = None;
            }
        }
        if self
            .rails
            .bogies
            .get(&id)
            .is_none_or(|bogie| bogie.buffer.is_none())
        {
            let joint = GenericJointBuilder::new(JointAxesMask::empty())
                .local_frame1(RapierPose::from_parts(stop.frame.0, stop.frame.1))
                .local_frame2(RapierPose::from_parts(centre, axle_rotation))
                .contacts_enabled(true)
                .build();
            let handle =
                self.inner
                    .impulse_joints
                    .insert(carrier.handle(), body.handle(), joint, true);
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                bogie.buffer = Some(BufferJoint { handle, carrier });
            }
        }
        let Some(buffer) = self.rails.bogies.get(&id).and_then(|b| b.buffer) else {
            return;
        };
        if let Some(joint) = self.inner.impulse_joints.get_mut(buffer.handle, false) {
            let data = &mut joint.data;
            data.set_local_frame1(RapierPose::from_parts(stop.frame.0, stop.frame.1));
            data.set_axion_frame_velocity([stop.slide, 0.0, 0.0, 0.0, 0.0, 0.0]);
            data.set_motor_model(JointAxis::LinX, MotorModel::AccelerationBased);
            data.set_motor(JointAxis::LinX, 0.0, stop.target, 0.0, RIGID);
            data.set_motor_max_force(JointAxis::LinX, RIGID);
        }
    }

    /// Fait dérailler un bogie : son corps devient libre (ADR-218 D5). Faux s'il n'existe pas ou a déjà déraillé.
    pub fn derail_bogie(&mut self, id: BogieId) -> bool {
        match self.rails.bogies.get(&id.0) {
            Some(bogie) if !bogie.state.derailed => {}
            _ => return false,
        }
        self.disengage_bogie(id.0);
        if let Some(bogie) = self.rails.bogies.get_mut(&id.0) {
            bogie.state.derailed = true;
            bogie.state.lifted = false;
            bogie.state.seeking = false;
            bogie.seeking = 0;
        }
        true
    }

    /// Retire un bogie et ses joints. Faux s'il n'existe pas.
    pub fn remove_bogie(&mut self, id: BogieId) -> bool {
        self.disengage_bogie(id.0);
        self.rails.bogies.remove(&id.0).is_some()
    }

    /// L'état du bogie `id`, tel que le dernier pas l'a laissé.
    #[must_use]
    pub fn bogie_state(&self, id: BogieId) -> Option<BogieState> {
        self.rails.bogies.get(&id.0).map(|bogie| bogie.state)
    }

    /// Restaure l'état d'un bogie (ADR-218 D9) : sa voie, son abscisse, son sens et son parcours ; déraillé, il est
    /// libre ; sinon ses essieux sont tenus de nouveau, à leur place sur la voie depuis cette abscisse.
    ///
    /// # Errors
    ///
    /// [`RailGuideError::MissingBogie`], [`RailGuideError::MissingTrack`], [`RailGuideError::InvalidSetting`] pour une
    /// valeur non finie.
    pub fn restore_bogie(&mut self, id: BogieId, state: &BogieState) -> Result<(), RailGuideError> {
        if !self.rails.bogies.contains_key(&id.0) {
            return Err(RailGuideError::MissingBogie);
        }
        let Some(track) = self.rails.tracks.get(&state.track.0) else {
            return Err(RailGuideError::MissingTrack);
        };
        let finite = [
            state.abscissa,
            state.speed,
            state.travel,
            state.curvature,
            state.grade,
        ]
        .iter()
        .all(|v| v.is_finite());
        if !finite {
            return Err(RailGuideError::InvalidSetting);
        }
        let abscissae: Vec<f32> = {
            let bogie = &self.rails.bogies[&id.0];
            let direction = if state.forward { 1.0 } else { -1.0 };
            bogie
                .axles
                .iter()
                .map(|axle| track.track.wrap(state.abscissa + direction * axle.offset))
                .collect()
        };
        self.disengage_bogie(id.0);
        if let Some(bogie) = self.rails.bogies.get_mut(&id.0) {
            bogie.state = *state;
            bogie.raw = state.abscissa;
            bogie.seeking = 0;
            bogie.direction = if state.forward { 1.0 } else { -1.0 };
            let direction = bogie.direction;
            for (axle, abscissa) in bogie.axles.iter_mut().zip(abscissae) {
                axle.abscissa = abscissa;
                axle.track = state.track.0;
                axle.direction = direction;
            }
        }
        if !state.derailed {
            self.engage_bogie(id.0);
        }
        Ok(())
    }

    /// Ce que les bogies d'une assembly gardent d'un état à l'autre (ADR-218 D9), dans leur ordre.
    #[must_use]
    pub fn rail_snapshot(&self, assembly: Handle) -> Vec<BogieSnapshot> {
        self.bogies_of(assembly)
            .iter()
            .map(|id| {
                let bogie = &self.rails.bogies[id];
                BogieSnapshot {
                    derailed: bogie.state.derailed,
                    travel: bogie.state.travel,
                }
            })
            .collect()
    }

    /// Rend aux bogies d'une assembly ce qu'un état a gardé, après la pose de ses corps : déraillé, il est libre ; sur la
    /// voie, il y reste s'il y était, ou cherche la voie la plus proche. Faux si le nombre ne correspond pas.
    pub fn restore_rail(&mut self, assembly: Handle, snapshot: &[BogieSnapshot]) -> bool {
        let ids = self.bogies_of(assembly);
        if ids.len() != snapshot.len() || snapshot.iter().any(|s| !s.travel.is_finite()) {
            return false;
        }
        for (id, saved) in ids.iter().zip(snapshot) {
            let engaged = self.rails.bogies[id]
                .axles
                .iter()
                .any(|axle| axle.joint.is_some());
            if saved.derailed {
                self.derail_bogie(BogieId(*id));
            } else if !engaged {
                if let Some(bogie) = self.rails.bogies.get_mut(id) {
                    bogie.state.derailed = false;
                    bogie.state.seeking = true;
                    bogie.seeking = SEEK_SUBSTEPS;
                }
            }
            if let Some(bogie) = self.rails.bogies.get_mut(id) {
                bogie.state.travel = saved.travel;
            }
        }
        true
    }

    /// Pose l'inverseur de la traction d'une assembly (`SET_RAIL_REVERSE`, ADR-218 D6) : vrai, la rame marche à
    /// reculons (accélérateur et frein échangés), tel que l'état sauvegardé l'a gardé. Faux sans bogie moteur.
    pub fn set_rail_reverse(&mut self, assembly: Handle, reverse: bool) -> bool {
        let driven = self
            .rails
            .bogies
            .values()
            .any(|bogie| bogie.assembly == assembly && bogie.spec.driven);
        if driven {
            let drive = self.rails.drives.entry(handle_key(assembly)).or_default();
            drive.reverse = reverse;
            drive.hold = 0.0;
        }
        driven
    }

    /// L'inverseur de la traction d'une assembly : vrai, elle marche à reculons. Faux sans bogie moteur.
    #[must_use]
    pub fn rail_reverse(&self, assembly: Handle) -> bool {
        self.rails
            .drives
            .get(&handle_key(assembly))
            .is_some_and(|drive| drive.reverse)
    }

    /// Ce que chaque bogie dit à Java à la fin d'un tick (ADR-218 D10), dans l'ordre des assemblies puis des bogies.
    #[must_use]
    pub fn bogie_reports(&self) -> Vec<BogieReport> {
        let mut entries: Vec<&BogieEntry> = self.rails.bogies.values().collect();
        entries.sort_by_key(|bogie| (handle_key(bogie.assembly), bogie.index));
        entries
            .into_iter()
            .map(|bogie| {
                let s = &bogie.state;
                let mut flags = 0;
                if s.derailed {
                    flags |= bogie_report_flags::DERAILED;
                } else if s.seeking {
                    flags |= bogie_report_flags::SEEKING;
                } else {
                    flags |= bogie_report_flags::ON_TRACK;
                }
                if s.lifted {
                    flags |= bogie_report_flags::LIFTED;
                }
                if s.forward {
                    flags |= bogie_report_flags::FORWARD;
                }
                if bogie.spec.driven
                    && self
                        .rails
                        .drives
                        .get(&handle_key(bogie.assembly))
                        .is_some_and(|drive| drive.reverse)
                {
                    flags |= bogie_report_flags::REVERSE;
                }
                flags |= u16::from(s.section) << bogie_report_flags::SECTION_SHIFT;
                BogieReport {
                    handle: bogie.assembly,
                    bogie: bogie.index,
                    flags,
                    track: s.track.0,
                    segment: s.segment,
                    abscissa: s.abscissa,
                    speed: s.speed,
                    travel: s.travel,
                    grade: s.grade,
                    curvature: s.curvature,
                }
            })
            .collect()
    }

    /// Les bogies des assemblies `keys` quittent ce monde (ADR-207 D1) : leurs joints partent, ils seront reçus par
    /// [`Self::adopt_rail_bogies`] dans le monde d'arrivée, et la traction de chaque assembly, inverseur compris, avec eux.
    pub(super) fn take_rail_bogies(&mut self, keys: &BTreeSet<u64>) -> LeavingBogies {
        let ids: Vec<u32> = self
            .rails
            .bogies
            .iter()
            .filter(|(_, bogie)| keys.contains(&handle_key(bogie.assembly)))
            .map(|(id, _)| *id)
            .collect();
        let mut taken = Vec::with_capacity(ids.len());
        for id in ids {
            self.disengage_bogie(id);
            if let Some(bogie) = self.rails.bogies.remove(&id) {
                taken.push((bogie.assembly, bogie.index, bogie.spec, bogie.state));
            }
        }
        LeavingBogies {
            bogies: taken,
            drives: keys
                .iter()
                .filter_map(|key| self.rails.drives.remove_entry(key))
                .collect(),
        }
    }

    /// Reçoit des bogies d'un autre monde, leurs corps devenus `to_body` : déraillés, ils le restent ; les autres
    /// cherchent leur voie, que le pilote a posée dans chaque grappe de la dimension.
    pub(super) fn adopt_rail_bogies(
        &mut self,
        leaving: LeavingBogies,
        to_body: &dyn Fn(BodyId) -> Option<BodyId>,
    ) {
        self.rails.drives.extend(leaving.drives);
        for (assembly, index, mut spec, state) in leaving.bogies {
            let Some(body) = to_body(spec.body) else {
                continue;
            };
            spec.body = body;
            let id = self.rails.next_bogie;
            self.rails.next_bogie += 1;
            let axles = spec
                .axles
                .iter()
                .map(|offset| Axle {
                    offset: *offset,
                    track: NO_TRACK.0,
                    direction: 1.0,
                    joint: None,
                    abscissa: 0.0,
                    holds_roll: false,
                })
                .collect();
            let seeking = if state.derailed { 0 } else { SEEK_SUBSTEPS };
            self.rails.bogies.insert(
                id,
                BogieEntry {
                    assembly,
                    index,
                    spec,
                    direction: if state.forward { 1.0 } else { -1.0 },
                    axles,
                    state: BogieState {
                        seeking: seeking > 0,
                        ..state
                    },
                    seeking,
                    raw: state.abscissa,
                    buffer: None,
                },
            );
        }
    }

    /// Avant un sous-pas (ADR-218 D4) : un bogie qui cherche sa voie la cherche ; un bogie engagé replace le repère du
    /// joint de chaque essieu au point de la voie le plus proche, et lui donne la vitesse dont il avance avec la voie
    /// pendant le pas, et le moteur d'un rail motorisé. Un essieu qui dépasse un bout ouvert fait dérailler son bogie ; un
    /// heurtoir le borne. Le bogie d'un corps disparu part.
    pub(super) fn guide_bogies(&mut self, dt: f32) {
        if self.rails.bogies.is_empty() {
            return;
        }
        self.drop_orphan_tracks();
        self.update_drives(dt);
        let ids: Vec<u32> = self.rails.bogies.keys().copied().collect();
        for id in ids {
            self.cross_junctions(id);
            let seeking = self.rails.bogies.get(&id).map_or(0, |bogie| bogie.seeking);
            if seeking > 0 && !self.seek_bogie(id) {
                if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                    bogie.seeking -= 1;
                    if bogie.seeking == 0 {
                        bogie.state.seeking = false;
                        bogie.state.derailed = true;
                    }
                }
                continue;
            }
            match self.guide_bogie(id, dt) {
                Guide::Held => {}
                Guide::Lost => {
                    // Le corps est parti : `rapier` a retiré ses joints avec lui.
                    self.rails.bogies.remove(&id);
                }
                Guide::Unseated => {
                    self.disengage_bogie(id);
                    if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                        bogie.seeking = SEEK_SUBSTEPS;
                        bogie.state.seeking = true;
                        bogie.state.track = NO_TRACK;
                    }
                }
                Guide::Left => {
                    self.derail_bogie(BogieId(id));
                }
            }
        }
    }

    /// La traction de chaque assembly à bogies moteurs (D6) : l'entrée de son conducteur, et son inverseur, qui change de
    /// sens quand le frein est tenu à l'arrêt (ou l'accélérateur, en marche arrière), comme la boîte d'une voiture.
    fn update_drives(&mut self, dt: f32) {
        let mut speeds: BTreeMap<u64, (Handle, f32, u32)> = BTreeMap::new();
        for bogie in self.rails.bogies.values() {
            if bogie.spec.driven && !bogie.state.derailed {
                let entry =
                    speeds
                        .entry(handle_key(bogie.assembly))
                        .or_insert((bogie.assembly, 0.0, 0));
                entry.1 += bogie.state.speed;
                entry.2 += 1;
            }
        }
        self.rails.drives.retain(|key, _| speeds.contains_key(key));
        for (key, (assembly, sum, count)) in speeds {
            let (input, manned) = self
                .drive_input(assembly)
                .unwrap_or((VehicleInput::NONE, false));
            let speed = if count == 0 { 0.0 } else { sum / count as f32 };
            let drive = self.rails.drives.entry(key).or_default();
            drive.manned = manned;
            if !manned {
                drive.throttle = 0.0;
                drive.brake = 0.0;
                drive.hold = 0.0;
                continue;
            }
            let other = if drive.reverse {
                input.throttle
            } else {
                input.brake
            };
            if other > 0.0 && speed.abs() < ax_vehicle::transmission::NEAR_STOP {
                drive.hold += dt;
                if drive.hold >= ax_vehicle::transmission::REVERSE_HOLD {
                    drive.hold = 0.0;
                    drive.reverse = !drive.reverse;
                }
            } else {
                drive.hold = 0.0;
            }
            let (push, brake) = if drive.reverse {
                (input.brake, input.throttle)
            } else {
                (input.throttle, input.brake)
            };
            drive.throttle = push.clamp(0.0, 1.0);
            drive.brake = brake.max(input.handbrake).clamp(0.0, 1.0);
        }
    }

    /// Le moteur d'un essieu de bogie moteur (D6, tranche 4) : `own` est sa vitesse vers l'avant du bogie. Le frein ramène
    /// à l'arrêt sans jamais l'inverser ; l'accélérateur pousse jusqu'à la fraction de la vitesse maximale qu'il
    /// demande, sans retenir au-delà ; sans conducteur, la force de tenue retient une rame arrêtée. Rend (vitesse visée
    /// relative au repère du joint, force).
    fn traction_motor(&self, bogie: &BogieEntry, own: f32) -> Option<(f32, f32)> {
        let traction = bogie.spec.traction?;
        if !bogie.spec.driven {
            return None;
        }
        let drive = self.rails.drives.get(&handle_key(bogie.assembly))?;
        if !drive.manned {
            return (traction.hold_force > 0.0 && own.abs() < PARKED_SPEED)
                .then_some((-own, traction.hold_force));
        }
        if drive.brake > 0.0 {
            return Some((-own, drive.brake * traction.brake_force));
        }
        if drive.throttle > 0.0 {
            let (sense, top) = if drive.reverse {
                (-1.0, traction.reverse_speed)
            } else {
                (1.0, traction.max_speed)
            };
            let wanted = sense * top * drive.throttle;
            return (own * sense < wanted * sense).then_some((wanted - own, traction.force));
        }
        None
    }

    fn guide_bogie(&mut self, id: u32, dt: f32) -> Guide {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return Guide::Held;
        };
        let Some(body) = self.inner.bodies.get(bogie.spec.body.handle()) else {
            return Guide::Lost;
        };
        if bogie.state.derailed || bogie.seeking > 0 || body.is_sleeping() {
            return Guide::Held;
        }
        let body_pose = *body.position();
        let mut updates = Vec::with_capacity(bogie.axles.len());
        let mut stops: Vec<StopRequest> = Vec::new();
        for axle in &bogie.axles {
            let Some(carrier) = self.carrier_of(axle.track) else {
                return Guide::Unseated;
            };
            let entry = &self.rails.tracks[&axle.track];
            let track = &entry.track;
            let direction = axle.direction;
            let length = track.length();
            let closed = track.is_closed();
            let world = body_pose.transform_point(bogie.spec.contact(axle.offset));
            let point = carrier.to_track(world);
            let s = track.closest(point, axle.abscissa);
            let held = if closed { s } else { s.clamp(0.0, length) };
            let velocity =
                carrier.to_track_vector(body.velocity_at_point(world) - carrier.velocity_at(world));
            let frame = track.frame(held);
            let along = velocity.dot(frame.tangent);
            let ahead = held + along * dt;
            // Le bout qu'il passe, ou passera en un pas, s'il n'a pas de raccord : un heurtoir ou une sortie.
            let at_end = if closed {
                None
            } else if s >= length || ahead >= length {
                Some(true)
            } else if s <= 0.0 || ahead <= 0.0 {
                Some(false)
            } else {
                None
            }
            .filter(|far| self.junction(axle.track, *far, id).is_none());
            let beyond = s < 0.0 || s > length;
            if at_end.is_some() && beyond && bogie.spec.end == TrackEndMode::Open {
                return Guide::Left;
            }
            let buffer = at_end.filter(|_| bogie.spec.end == TrackEndMode::Buffer);
            let rotation = track_rotation(&frame, direction);
            let (position, rotation, slide, limit, stop) = match buffer {
                Some(far) => {
                    // Au bout lointain, l'essieu reste en deçà le long de la tangente ; au départ, au-delà. Le repère
                    // du joint porte la tangente dans le sens de l'avant du bogie.
                    let toward = if far { 1.0 } else { -1.0 };
                    let stays_before = toward * direction;
                    // La butée tient là où l'essieu est déjà, s'il a passé le bout : elle l'empêche d'aller plus loin
                    // sans le repousser. Repoussé, il gardait la vitesse de la correction (0,45 m/s mesurés sur le
                    // wagonnet de mine, dont le centre de masse haut le fait piquer contre le heurtoir).
                    let past = if far { s - length } else { -s }.max(0.0);
                    let limit = if stays_before > 0.0 {
                        [-LIMIT_FAR, past]
                    } else {
                        [-past, LIMIT_FAR]
                    };
                    // En approche, le moteur du joint ne lui laisse que la vitesse qui l'arrête au bout : la butée
                    // arrête sans renvoyer (une butée seule ne s'engage qu'une fois dépassée, et sa correction de
                    // position rendait l'élan).
                    let stop = (along * toward > 0.0).then(|| {
                        let remaining = if far { length - s } else { s }.max(0.0);
                        let allowed = (2.0 * BUFFER_DECELERATION * remaining)
                            .sqrt()
                            .min(remaining / dt);
                        (allowed, toward * allowed * direction)
                    });
                    // Le repère est au bout même : la butée y arrête l'essieu.
                    let end = track.frame(if far { length } else { 0.0 });
                    (
                        end.position,
                        track_rotation(&end, direction),
                        [0.0; 6],
                        Some(limit),
                        stop,
                    )
                }
                None => {
                    let next = track.frame(if closed {
                        track.wrap(ahead)
                    } else {
                        ahead.clamp(0.0, length)
                    });
                    let turn = rotation.inverse()
                        * turn_rate(rotation, track_rotation(&next, direction), dt);
                    // Vers un heurtoir, il ne va pas plus vite que ce qui l'y arrête à `BUFFER_DECELERATION`.
                    let toward = if along >= 0.0 { 1.0 } else { -1.0 };
                    let remaining = if toward > 0.0 { length - s } else { s };
                    let allowed = (2.0 * BUFFER_DECELERATION * remaining.max(0.0)).sqrt();
                    let braking = !closed
                        && bogie.spec.end == TrackEndMode::Buffer
                        && along.abs() > allowed
                        && self.junction(axle.track, toward > 0.0, id).is_none();
                    let stop = braking.then_some((allowed, (toward * allowed - along) * direction));
                    (
                        frame.position,
                        rotation,
                        [along * direction, 0.0, 0.0, turn.x, turn.y, turn.z],
                        None,
                        stop,
                    )
                }
            };
            // D6 : une section en marche mène tout essieu ; sinon, un rail motorisé ne mène que le bogie qui le déclare
            // (Q2) : alimenté, il le pousse vers `on_speed` dans son sens de marche (vers son avant à l'arrêt) ; éteint,
            // il le freine. La vitesse visée est relative au repère du joint, qui avance déjà de `along`.
            let section = self.active_section(axle.track, held).and_then(|section| {
                section
                    .target(along)
                    .map(|wanted| ((wanted - along) * direction, section.force))
            });
            let (index, _) = track.locate(held);
            let kind = entry
                .kinds
                .get(index)
                .copied()
                .unwrap_or(rail_segment_kind::PLAIN);
            let powered = bogie.spec.powered.and_then(|powered| {
                let own = along * direction;
                match kind {
                    rail_segment_kind::POWERED_ON => {
                        let sense = if own.abs() < STILL { 1.0 } else { own.signum() };
                        Some((sense * powered.on_speed - own, powered.on_force))
                    }
                    rail_segment_kind::POWERED_OFF => Some((-own, powered.off_force)),
                    _ => None,
                }
            });
            // Le heurtoir ne passe pas par le moteur de l'essieu : voir `drive_buffer`.
            if let Some((allowed, target)) = stop {
                stops.push(StopRequest {
                    allowed,
                    target,
                    slide: slide[0],
                    track: axle.track,
                    frame: (position, rotation),
                });
            }
            let motor = section
                .or(powered)
                .or_else(|| self.traction_motor(bogie, along * direction));
            updates.push((axle.joint, held, position, rotation, slide, limit, motor));
        }
        for (rank, (joint, held, position, rotation, slide, limit, motor)) in
            updates.into_iter().enumerate()
        {
            if let Some(handle) = joint {
                if let Some(joint) = self.inner.impulse_joints.get_mut(handle, false) {
                    let data = &mut joint.data;
                    data.set_local_frame1(RapierPose::from_parts(position, rotation));
                    data.set_axion_frame_velocity(slide);
                    match limit {
                        Some(limit) => {
                            data.set_limits(JointAxis::LinX, limit);
                        }
                        None => data.limit_axes.remove(JointAxesMask::LIN_X),
                    }
                    match motor {
                        Some((target, force)) => {
                            data.set_motor_model(JointAxis::LinX, MotorModel::AccelerationBased);
                            data.set_motor(JointAxis::LinX, 0.0, target, 0.0, RIGID);
                            data.set_motor_max_force(JointAxis::LinX, force);
                        }
                        None => data.motor_axes.remove(JointAxesMask::LIN_X),
                    }
                }
            }
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                bogie.axles[rank].abscissa = held;
            }
        }
        // L'essieu le plus près du bout mène : la plus petite vitesse permise.
        let stop = stops
            .iter()
            .min_by(|a, b| a.allowed.total_cmp(&b.allowed))
            .copied();
        self.drive_buffer(id, stop);
        Guide::Held
    }

    /// Après un sous-pas (ADR-218 D5) : ce que chaque essieu a reçu de la voie décide de la rupture (`captive`), du
    /// décollage et du déraillement (`gravity`) ; puis l'état du bogie.
    pub(super) fn resolve_bogies(&mut self, dt: f32) {
        if self.rails.bogies.is_empty() {
            return;
        }
        let ids: Vec<u32> = self.rails.bogies.keys().copied().collect();
        for id in ids {
            let Some(bogie) = self.rails.bogies.get(&id) else {
                continue;
            };
            if bogie.state.derailed || bogie.seeking > 0 {
                continue;
            }
            let Some(body) = self.inner.bodies.get(bogie.spec.body.handle()) else {
                continue;
            };
            if body.is_sleeping() {
                continue;
            }
            let body_pose = *body.position();
            let light_load = LIGHT_AXLE * body.mass() * self.inner.gravity.length()
                / bogie.axles.len().max(1) as f32;
            let mut derail = false;
            let mut lifted = false;
            for axle in &bogie.axles {
                let Some(carrier) = self.carrier_of(axle.track) else {
                    continue;
                };
                let track = &self.rails.tracks[&axle.track].track;
                let Some(joint) = axle.joint.and_then(|h| self.inner.impulse_joints.get(h)) else {
                    continue;
                };
                // L'impulsion que la voie a donnée au corps du bogie sur le pas (correctif P3), au repère du joint.
                let held = Vec3::new(
                    joint.applied_held[0],
                    joint.applied_held[1],
                    joint.applied_held[2],
                );
                let axes = carrier.pose.rotation * joint.data.local_frame1.rotation;
                let load = held.dot(axes * Vec3::Y) / dt;
                let lateral = held.dot(axes * Vec3::Z).abs() / dt;
                match bogie.spec.retention {
                    RailRetention::Captive { break_force } => {
                        if break_force > 0.0
                            && (load * load + lateral * lateral).sqrt() > break_force
                        {
                            derail = true;
                        }
                    }
                    RailRetention::Gravity {
                        derail_ratio,
                        flange,
                    } => {
                        let point = carrier
                            .to_track(body_pose.transform_point(bogie.spec.contact(axle.offset)));
                        let frame = track.frame(track.closest(point, axle.abscissa));
                        let lift = (point - frame.position).dot(frame.up);
                        if lift > flange
                            || (load > 0.0 && lateral > derail_ratio * load.max(light_load))
                        {
                            derail = true;
                        }
                        if load <= 0.0 {
                            lifted = true;
                        }
                    }
                }
            }
            if derail {
                self.derail_bogie(BogieId(id));
                continue;
            }
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                bogie.state.lifted = lifted;
            }
            self.refresh_bogie_state(id, dt);
        }
    }

    /// Relit, sur la voie de son premier essieu, l'abscisse, la vitesse, le parcours, la courbure, la pente et la section
    /// d'un bogie.
    fn refresh_bogie_state(&mut self, id: u32, dt: f32) {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return;
        };
        let Some(body) = self.inner.bodies.get(bogie.spec.body.handle()) else {
            return;
        };
        let Some(first) = bogie.axles.first() else {
            return;
        };
        let track_id = first.track;
        let Some(carrier) = self.carrier_of(track_id) else {
            return;
        };
        let track = &self.rails.tracks[&track_id].track;
        let world = body.position().transform_point(bogie.spec.node_contact());
        let point = carrier.to_track(world);
        let same_track = bogie.state.track.0 == track_id;
        let s = if same_track {
            track.closest(point, bogie.raw)
        } else {
            track.closest(point, track.nearest(point).0)
        };
        let held = if track.is_closed() {
            s
        } else {
            s.clamp(0.0, track.length())
        };
        let frame = track.frame(held);
        let velocity =
            carrier.to_track_vector(body.velocity_at_point(world) - carrier.velocity_at(world));
        let direction = first.direction;
        let speed = velocity.dot(frame.tangent) * direction;
        // Sur la même voie, le parcours suit l'abscisse ; à un raccord, la vitesse du pas.
        let moved = if dt <= 0.0 {
            0.0
        } else if same_track {
            advance_between(track, bogie.raw, s) * direction
        } else {
            speed * dt
        };
        let (segment, _) = track.locate(held);
        let curvature = track.curvature(held);
        // La pente au monde : la tangente du porteur ramenée au monde.
        let grade = (carrier.pose.rotation * frame.tangent).y * direction;
        let section = self
            .active_section(track_id, first.abscissa)
            .map_or(0, |section| section.kind);
        if let Some(bogie) = self.rails.bogies.get_mut(&id) {
            bogie.state.track = RailTrackId(track_id);
            bogie.state.forward = direction > 0.0;
            bogie.state.abscissa = held;
            bogie.raw = s;
            bogie.state.segment = segment as u32;
            bogie.state.speed = speed;
            bogie.state.travel += moved;
            bogie.state.curvature = curvature;
            bogie.state.grade = grade;
            bogie.state.section = section;
        }
    }
}

/// Ce que le guidage d'un pas fait d'un bogie.
enum Guide {
    /// Tenu, ou rien à faire.
    Held,
    /// Son corps a disparu.
    Lost,
    /// Sa voie a disparu : il la cherche de nouveau.
    Unseated,
    /// Un essieu est sorti par un bout ouvert.
    Left,
}

/// Le joint d'un essieu : de côté bloqué, en hauteur bloqué (`captive`) ou borné par-dessous (`gravity`), le roulis s'il
/// le tient ; libre le long de la voie, en lacet et en tangage.
fn axle_joint(
    spec: &BogieSpec,
    offset: f32,
    frame: &RailFrame,
    direction: f32,
    holds_roll: bool,
) -> GenericJoint {
    let mut locked = JointAxesMask::LIN_Z;
    if matches!(spec.retention, RailRetention::Captive { .. }) {
        locked |= JointAxesMask::LIN_Y;
    }
    if holds_roll {
        locked |= JointAxesMask::ANG_X;
    }
    let mut builder = GenericJointBuilder::new(locked)
        .local_frame1(RapierPose::from_parts(
            frame.position,
            track_rotation(frame, direction),
        ))
        .local_frame2(RapierPose::from_parts(
            spec.contact(offset),
            spec.axle_rotation(),
        ))
        .contacts_enabled(true);
    if matches!(spec.retention, RailRetention::Gravity { .. }) {
        // L'essieu reste au-dessus du rail : la voie pousse, ne tire pas.
        builder = builder.limits(JointAxis::LinY, [0.0, LIMIT_FAR]);
    }
    builder.build()
}
