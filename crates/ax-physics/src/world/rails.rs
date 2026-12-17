//! Les véhicules sur rails (ADR-218, CAP-19) : des voies, et des bogies dont les essieux y sont tenus par le solveur.
//!
//! Une **voie** ([`RailTrack`], `ax-vehicle`) vit dans le repère d'un corps porteur : un corps de la scène (une voie qui
//! bouge, D2), ou l'ancre fixe des voies du monde, un corps fixe sans collider posé à l'origine du monde physique. Le
//! rebasage de l'origine flottante (ADR-207) translate l'ancre avec tout le reste : la voie suit.
//!
//! Un **bogie** est sur un corps de l'assembly ; son nœud donne son repère (−Z l'avant, +Y le haut, §6.5) ; ses essieux
//! sont sur son avant, à `height` sous le nœud. Chaque essieu est un joint de `rapier` entre le porteur et le corps du
//! bogie (D4) : de côté et en hauteur bloqué, libre le long de la voie ; le premier essieu du premier bogie d'un corps
//! tient aussi le roulis. Avant chaque sous-pas, le repère du joint est replacé au point de la voie le plus proche de
//! l'essieu et avance pendant le pas avec la voie (correctif P7 du `rapier` vendorisé) : la courbe, la boucle et la
//! vrille tournent la vitesse sans la rogner. Pas de ressort ni de pose imposée : chocs, attaches, poids et passagers
//! agissent.
//!
//! La rétention (D5) : `captive` tient dessus, dessous et de côté jusqu'à `break_force` ; `gravity` porte sans tirer — le
//! bogie décolle quand la charge s'annule, déraille au-delà de `flange` de décollage ou quand l'effort latéral dépasse
//! `derail_ratio` fois la charge. En bout de voie ouverte, `buffer` arrête l'essieu au bout, `open` laisse sortir : le
//! bogie déraille. Déraillé, le corps est libre sur ses colliders.
//!
//! Domaine mesuré (`tests/rails_guidage.rs`) : la voie tourne de 0,3 rad par pas au plus sous un essieu.

use super::PhysicsWorld;
use crate::body::BodyId;
use ax_math::{Mat3, Quat, Vec3};
use ax_model::dm::handle::Handle;
use ax_vehicle::rail::{RailFrame, RailTrack};
use rapier3d::prelude::{
    GenericJoint, GenericJointBuilder, ImpulseJointHandle, JointAxesMask, JointAxis,
    Pose as RapierPose, RigidBody, RigidBodyBuilder,
};
use std::collections::BTreeMap;

/// Le plus de bogies d'une assembly (ADR-218 D3).
pub const MAX_BOGIES: usize = 32;
/// Le plus d'essieux d'un bogie.
pub const MAX_AXLES: usize = 4;
/// La plus grande distance, en blocs, d'un essieu à la voie où son bogie se pose : au-delà, le refus
/// [`RailGuideError::OffTrack`].
pub const MAX_PLACE_GAP: f32 = 0.5;
/// Le côté ouvert d'une butée : aussi loin qu'aucun essieu n'ira en un pas.
const LIMIT_FAR: f32 = 1.0e6;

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
}

/// L'état d'un bogie : ce qui se lit, se sauvegarde et se restaure (ADR-218 D9, D10).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct BogieState {
    /// Sa voie.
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
    /// Sa vitesse le long de la voie, en blocs/s, positive vers son avant.
    pub speed: f32,
    /// Le chemin parcouru le long de la voie, en blocs, positif vers son avant.
    pub travel: f32,
    /// La courbure de la voie sous lui, en 1/bloc.
    pub curvature: f32,
    /// La pente vers son avant : le sinus de l'angle de la voie avec l'horizontale, positif en montée.
    pub grade: f32,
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
    /// Une valeur non finie, une hauteur négative, une rotation non normée, un réglage de rétention hors de sa plage.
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
    /// L'ancre fixe des voies du monde, créée avec la première.
    anchor: Option<BodyId>,
}

#[derive(Debug)]
struct TrackEntry {
    track: RailTrack,
    /// Le corps porteur ; `None` : l'ancre.
    owner: Option<BodyId>,
}

#[derive(Debug)]
struct Axle {
    offset: f32,
    joint: Option<ImpulseJointHandle>,
    /// L'abscisse de son point de rail, d'où la recherche du prochain part.
    abscissa: f32,
    /// Il tient le roulis du corps.
    holds_roll: bool,
}

#[derive(Debug)]
struct BogieEntry {
    assembly: Handle,
    spec: BogieSpec,
    /// +1 : l'avant va dans le sens de la voie ; −1 : à rebours.
    direction: f32,
    axles: Vec<Axle>,
    state: BogieState,
}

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

impl PhysicsWorld {
    /// Ajoute une voie, au repère de `owner` (une voie qui bouge avec ce corps, et lui rend la réaction) ou du monde.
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
        } else {
            self.rail_anchor();
        }
        let id = self.rails.next_track;
        self.rails.next_track += 1;
        self.rails.tracks.insert(id, TrackEntry { track, owner });
        Ok(RailTrackId(id))
    }

    /// Retire une voie ; les bogies qui y roulent déraillent. Faux si elle n'existe pas.
    pub fn remove_rail_track(&mut self, id: RailTrackId) -> bool {
        if self.rails.tracks.remove(&id.0).is_none() {
            return false;
        }
        let riding: Vec<u32> = self
            .rails
            .bogies
            .iter()
            .filter(|(_, bogie)| bogie.state.track == id)
            .map(|(key, _)| *key)
            .collect();
        for key in riding {
            self.derail_bogie(BogieId(key));
        }
        true
    }

    /// La voie `id`.
    #[must_use]
    pub fn rail_track(&self, id: RailTrackId) -> Option<&RailTrack> {
        self.rails.tracks.get(&id.0).map(|entry| &entry.track)
    }

    /// L'ancre des voies du monde : un corps fixe sans collider à l'origine, sans identité, qui n'entre dans aucun
    /// rapport de corps.
    fn rail_anchor(&mut self) -> BodyId {
        if let Some(anchor) = self.rails.anchor {
            if self.inner.bodies.get(anchor.handle()).is_some() {
                return anchor;
            }
        }
        let handle = self.inner.bodies.insert(RigidBodyBuilder::fixed().build());
        let anchor = BodyId::from_handle(handle);
        self.rails.anchor = Some(anchor);
        anchor
    }

    fn carrier_of(&self, track: u32) -> Option<(BodyId, Carrier)> {
        let entry = self.rails.tracks.get(&track)?;
        let id = entry.owner.or(self.rails.anchor)?;
        let body = self.inner.bodies.get(id.handle())?;
        Some((id, Carrier::of(body)))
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
        if spec.axles.is_empty() {
            return Err(RailGuideError::NoAxle);
        }
        if spec.axles.len() > MAX_AXLES {
            return Err(RailGuideError::TooManyAxles);
        }
        if !spec.is_valid() {
            return Err(RailGuideError::InvalidSetting);
        }
        if !self.rails.tracks.contains_key(&track.0) {
            return Err(RailGuideError::MissingTrack);
        }
        let Some(body) = self.inner.bodies.get(spec.body.handle()) else {
            return Err(RailGuideError::MissingBody);
        };
        if !body.is_dynamic() || Some(spec.body) == self.rails.anchor {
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
        let body_pose = *body.position();
        let (_, carrier) = self
            .carrier_of(track.0)
            .ok_or(RailGuideError::MissingBody)?;
        let rail = &self.rails.tracks[&track.0].track;
        let mut axles = Vec::with_capacity(spec.axles.len());
        for offset in &spec.axles {
            let point = carrier.to_track(body_pose.transform_point(spec.contact(*offset)));
            let (abscissa, gap) = rail.nearest(point);
            if gap > MAX_PLACE_GAP {
                return Err(RailGuideError::OffTrack);
            }
            axles.push(Axle {
                offset: *offset,
                joint: None,
                abscissa,
                holds_roll: false,
            });
        }
        let node = carrier.to_track(body_pose.transform_point(spec.node_contact()));
        let (abscissa, _) = rail.nearest(node);
        let frame = rail.frame(abscissa);
        let forward = carrier.to_track_vector(body_pose.rotation * (spec.frame.1 * -Vec3::Z));
        let direction = if forward.dot(frame.tangent) >= 0.0 {
            1.0
        } else {
            -1.0
        };
        let (segment, _) = rail.locate(abscissa);
        let state = BogieState {
            track,
            abscissa,
            segment: segment as u32,
            forward: direction > 0.0,
            derailed: false,
            lifted: false,
            speed: 0.0,
            travel: 0.0,
            curvature: rail.curvature(abscissa),
            grade: frame.tangent.y * direction,
        };
        let id = self.rails.next_bogie;
        self.rails.next_bogie += 1;
        self.rails.bogies.insert(
            id,
            BogieEntry {
                assembly,
                spec: spec.clone(),
                direction,
                axles,
                state,
            },
        );
        self.engage_bogie(id);
        self.refresh_bogie_state(id, 0.0);
        Ok(BogieId(id))
    }

    /// Crée les joints des essieux d'un bogie, à son abscisse.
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
        let Some((carrier, _)) = self.carrier_of(bogie.state.track.0) else {
            return;
        };
        if self.inner.bodies.get(body.handle()).is_none() {
            return;
        }
        let track = &self.rails.tracks[&bogie.state.track.0].track;
        let mut joints = Vec::with_capacity(bogie.axles.len());
        for (rank, axle) in bogie.axles.iter().enumerate() {
            let holds_roll = rank == 0 && !roll_taken;
            let frame = track.frame(axle.abscissa);
            let joint = axle_joint(
                &bogie.spec,
                axle.offset,
                &frame,
                bogie.direction,
                holds_roll,
            );
            joints.push((joint, holds_roll));
        }
        let mut handles = Vec::with_capacity(joints.len());
        for (joint, holds_roll) in joints {
            let handle =
                self.inner
                    .impulse_joints
                    .insert(carrier.handle(), body.handle(), joint, true);
            handles.push((handle, holds_roll));
        }
        if let Some(bogie) = self.rails.bogies.get_mut(&id) {
            for (axle, (handle, holds_roll)) in bogie.axles.iter_mut().zip(handles) {
                axle.joint = Some(handle);
                axle.holds_roll = holds_roll;
            }
            bogie.state.derailed = false;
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
            bogie.direction = if state.forward { 1.0 } else { -1.0 };
            for (axle, abscissa) in bogie.axles.iter_mut().zip(abscissae) {
                axle.abscissa = abscissa;
            }
        }
        if !state.derailed {
            self.engage_bogie(id.0);
        }
        Ok(())
    }

    /// Avant un sous-pas (ADR-218 D4) : replace le repère du joint de chaque essieu au point de la voie le plus proche,
    /// et lui donne la vitesse dont il avance avec la voie pendant le pas. Un essieu qui dépasse un bout ouvert fait
    /// dérailler son bogie ; un heurtoir le borne.
    pub(super) fn guide_bogies(&mut self, dt: f32) {
        if self.rails.bogies.is_empty() {
            return;
        }
        let ids: Vec<u32> = self.rails.bogies.keys().copied().collect();
        for id in ids {
            match self.guide_bogie(id, dt) {
                Guide::Held => {}
                Guide::Lost => {
                    self.disengage_bogie(id);
                    if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                        bogie.state.derailed = true;
                    }
                }
                Guide::Left => {
                    self.derail_bogie(BogieId(id));
                }
            }
        }
    }

    fn guide_bogie(&mut self, id: u32, dt: f32) -> Guide {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return Guide::Held;
        };
        if bogie.state.derailed {
            return Guide::Held;
        }
        let Some(body) = self.inner.bodies.get(bogie.spec.body.handle()) else {
            // Le corps est parti : `rapier` a retiré ses joints avec lui.
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                for axle in &mut bogie.axles {
                    axle.joint = None;
                }
            }
            return Guide::Lost;
        };
        if body.is_sleeping() {
            return Guide::Held;
        }
        let Some((_, carrier)) = self.carrier_of(bogie.state.track.0) else {
            return Guide::Lost;
        };
        let body_pose = *body.position();
        let track = &self.rails.tracks[&bogie.state.track.0].track;
        let direction = bogie.direction;
        let length = track.length();
        let closed = track.is_closed();
        let mut updates = Vec::with_capacity(bogie.axles.len());
        for axle in &bogie.axles {
            let world = body_pose.transform_point(bogie.spec.contact(axle.offset));
            let point = carrier.to_track(world);
            let s = track.closest(point, axle.abscissa);
            let beyond = !closed && (s < 0.0 || s > length);
            if beyond && bogie.spec.end == TrackEndMode::Open {
                return Guide::Left;
            }
            let held = if closed { s } else { s.clamp(0.0, length) };
            let velocity =
                carrier.to_track_vector(body.velocity_at_point(world) - carrier.velocity_at(world));
            let frame = track.frame(held);
            let along = velocity.dot(frame.tangent);
            let ahead = held + along * dt;
            let rotation = track_rotation(&frame, direction);
            // Un heurtoir : l'essieu ne passe pas le bout ; il y est, ou y sera en un pas.
            let buffer = if closed || bogie.spec.end != TrackEndMode::Buffer {
                None
            } else if s >= length || ahead >= length {
                Some(true)
            } else if s <= 0.0 || ahead <= 0.0 {
                Some(false)
            } else {
                None
            };
            let (position, rotation, slide, limit) = match buffer {
                Some(far) => {
                    // Au bout lointain, l'essieu reste en deçà le long de la tangente ; au départ, au-delà. Le repère
                    // du joint porte la tangente dans le sens de l'avant du bogie.
                    let stays_before = if far { 1.0 } else { -1.0 } * direction;
                    let limit = if stays_before > 0.0 {
                        [-LIMIT_FAR, 0.0]
                    } else {
                        [0.0, LIMIT_FAR]
                    };
                    // Le repère est au bout même : la butée y arrête l'essieu.
                    let end = track.frame(if far { length } else { 0.0 });
                    (
                        end.position,
                        track_rotation(&end, direction),
                        [0.0; 6],
                        Some(limit),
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
                    (
                        frame.position,
                        rotation,
                        [along * direction, 0.0, 0.0, turn.x, turn.y, turn.z],
                        None,
                    )
                }
            };
            updates.push((axle.joint, held, position, rotation, slide, limit));
        }
        for (rank, (joint, held, position, rotation, slide, limit)) in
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
                }
            }
            if let Some(bogie) = self.rails.bogies.get_mut(&id) {
                bogie.axles[rank].abscissa = held;
            }
        }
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
            if bogie.state.derailed {
                continue;
            }
            let Some(body) = self.inner.bodies.get(bogie.spec.body.handle()) else {
                continue;
            };
            if body.is_sleeping() {
                continue;
            }
            let Some((_, carrier)) = self.carrier_of(bogie.state.track.0) else {
                continue;
            };
            let body_pose = *body.position();
            let track = &self.rails.tracks[&bogie.state.track.0].track;
            let mut derail = false;
            let mut lifted = false;
            for axle in &bogie.axles {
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
                        if lift > flange || (load > 0.0 && lateral > derail_ratio * load) {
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

    /// Relit l'abscisse, la vitesse, le parcours, la courbure et la pente d'un bogie.
    fn refresh_bogie_state(&mut self, id: u32, dt: f32) {
        let Some(bogie) = self.rails.bogies.get(&id) else {
            return;
        };
        let Some(body) = self.inner.bodies.get(bogie.spec.body.handle()) else {
            return;
        };
        let Some((_, carrier)) = self.carrier_of(bogie.state.track.0) else {
            return;
        };
        let track = &self.rails.tracks[&bogie.state.track.0].track;
        let world = body.position().transform_point(bogie.spec.node_contact());
        let point = carrier.to_track(world);
        let s = track.closest(point, bogie.state.abscissa);
        let held = if track.is_closed() {
            s
        } else {
            s.clamp(0.0, track.length())
        };
        let frame = track.frame(held);
        let velocity =
            carrier.to_track_vector(body.velocity_at_point(world) - carrier.velocity_at(world));
        let direction = bogie.direction;
        let moved = if dt > 0.0 {
            advance_between(track, bogie.state.abscissa, held) * direction
        } else {
            0.0
        };
        let (segment, _) = track.locate(held);
        let curvature = track.curvature(held);
        let speed = velocity.dot(frame.tangent) * direction;
        let grade = frame.tangent.y * direction;
        if let Some(bogie) = self.rails.bogies.get_mut(&id) {
            bogie.state.abscissa = held;
            bogie.state.segment = segment as u32;
            bogie.state.speed = speed;
            bogie.state.travel += moved;
            bogie.state.curvature = curvature;
            bogie.state.grade = grade;
        }
    }
}

/// Ce que le guidage d'un pas fait d'un bogie.
enum Guide {
    /// Tenu, ou rien à faire.
    Held,
    /// Son corps ou sa voie a disparu.
    Lost,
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
