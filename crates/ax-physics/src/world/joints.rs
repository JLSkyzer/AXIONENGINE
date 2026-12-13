//! Les joints du monde (C-34, ADR-151 D4, D5 ; ADR-152) : leur création dans l'`ImpulseJointSet`
//! de rapier, et l'étape 5, qui lit ce qu'ils ont transmis après la résolution et les rompt au-delà
//! de leurs seuils.

use super::PhysicsWorld;
use crate::body::BodyId;
use crate::debug::{
    cross, DebugDraft, AXIS_LENGTH, JOINT_CROSS, LIMIT_ARC_STEPS, LIMIT_RADIUS, LIMIT_TICK,
};
use crate::joint::{
    AxisMode, BreakThresholds, JointCounts, JointError, JointId, JointKind, JointMotor,
    JointReport, JointSpec,
};
use crate::sim::handle_key;
use ax_math::{DVec3, FloatingOrigin, Quat, Vec3};
use ax_model::dm::debug::{debug_body_flags, debug_frame, overlay, DebugSegment};
use ax_model::dm::handle::Handle;
use ax_model::dm::joints::{joint_state_flags, JointState};
use ax_model::dm::physics::{event_kind, PhysicsEvent, NO_MATERIAL};
use rapier3d::prelude::{
    GenericJoint, GenericJointBuilder, ImpulseJointHandle, JointAxesMask, JointAxis, MotorModel,
    Pose as RapierPose, RopeJointBuilder, SpringJointBuilder,
};

/// Les six axes d'un joint, dans l'ordre de `JointSpec::axes`.
const AXES: [JointAxis; 6] = [
    JointAxis::LinX,
    JointAxis::LinY,
    JointAxis::LinZ,
    JointAxis::AngX,
    JointAxis::AngY,
    JointAxis::AngZ,
];

/// Le rang, dans la table des joints, du joint d'une attache (ADR-171 D6) : aucune definition n'en
/// déclare autant, il ne se confond avec aucun joint d'assembly.
pub(super) const ATTACHMENT_INDEX: u16 = u16::MAX;

/// Un joint du monde : son joint rapier, ses seuils et ce que l'étape 5 en a lu.
#[derive(Debug, Clone)]
pub(super) struct JointEntry {
    /// Son assembly et son rang dans la definition, pour ses événements.
    pub(super) assembly: Handle,
    pub(super) index: u16,
    /// Le joint d'une attache (ADR-171 D6) : son identifiant et l'assembly de l'autre extrémité,
    /// `None` pour un ancrage au monde. Il ne paraît pas dans les états des joints d'assembly.
    pub(super) attachment: Option<(u32, Option<Handle>)>,
    /// Le joint, absent une fois rompu.
    pub(super) joint: Option<ImpulseJointHandle>,
    /// Ses deux corps, gardés après la rupture : l'overlay `joints` trace encore ses ancrages.
    pub(super) bodies: [BodyId; 2],
    /// Le joint tel que déclaré : ses limites et sa friction d'origine, que le grippage resserre
    /// et rend (D6).
    pub(super) spec: JointSpec,
    pub(super) breaking: BreakThresholds,
    pub(super) report: JointReport,
}

impl PhysicsWorld {
    /// Crée un joint entre deux corps (C-34, ADR-151 D4, ADR-152) : un joint impulsionnel de
    /// rapier, résolu avec les contacts à chaque sous-pas ; son moteur et sa friction interne sont
    /// résolus avec ses axes bloqués.
    ///
    /// # Errors
    ///
    /// [`JointError`] : un corps absent, les deux bouts sur un même corps, un réglage non fini ou une
    /// plage croisée.
    pub fn add_joint(
        &mut self,
        assembly: Handle,
        index: u16,
        body_a: BodyId,
        body_b: BodyId,
        spec: &JointSpec,
    ) -> Result<JointId, JointError> {
        if body_a == body_b {
            return Err(JointError::SameBody);
        }
        if self.inner.bodies.get(body_a.handle()).is_none()
            || self.inner.bodies.get(body_b.handle()).is_none()
        {
            return Err(JointError::MissingBody);
        }
        if !settings_are_valid(spec) {
            return Err(JointError::InvalidSetting);
        }
        // Le joint ne réveille ses corps que s'il en joint un endormi : rapier différerait le réveil
        // au pas suivant, et défairait le sommeil d'une assembly qui naît endormie (ADR-153 D4).
        // Un corps fixe compte pour endormi chez rapier, et n'a rien à réveiller.
        let asleep = [body_a, body_b].iter().any(|id| {
            self.inner
                .bodies
                .get(id.handle())
                .is_some_and(|body| body.is_dynamic() && body.is_sleeping())
        });
        let joint = self.inner.impulse_joints.insert(
            body_a.handle(),
            body_b.handle(),
            rapier_joint(spec),
            asleep,
        );
        let id = JointId(self.next_joint);
        self.next_joint += 1;
        self.joints.insert(
            id.0,
            JointEntry {
                assembly,
                index,
                attachment: None,
                joint: Some(joint),
                bodies: [body_a, body_b],
                spec: spec.clone(),
                breaking: spec.breaking,
                report: JointReport {
                    force: 0.0,
                    torque: 0.0,
                    energy: 0.0,
                    fraction: 1.0,
                    broken: false,
                },
            },
        );
        Ok(id)
    }

    /// Oublie les joints d'une assembly et retire de rapier ceux qui y sont encore ; ses attaches
    /// partent avec elle (ADR-171 D6).
    pub fn remove_assembly_joints(&mut self, assembly: Handle) {
        self.remove_assembly_attachments(assembly);
        // ADR-188 : ses couplages partent avec ses joints.
        self.remove_assembly_couplings(assembly);
        let gone: Vec<u64> = self
            .joints
            .iter()
            .filter(|(_, entry)| entry.assembly == assembly && entry.attachment.is_none())
            .map(|(key, _)| *key)
            .collect();
        for key in gone {
            if let Some(handle) = self.joints.remove(&key).and_then(|entry| entry.joint) {
                self.inner.impulse_joints.remove(handle, true);
            }
        }
    }

    /// Marque le joint `key` comme celui de l'attache `id`, dont l'autre extrémité est `other`.
    pub(super) fn mark_attachment_joint(&mut self, key: u64, id: u32, other: Option<Handle>) {
        if let Some(entry) = self.joints.get_mut(&key) {
            entry.attachment = Some((id, other));
        }
    }

    /// Oublie le joint `key` et le retire de rapier s'il y est encore, en réveillant ses corps.
    pub(super) fn remove_joint_entry(&mut self, key: u64) {
        if let Some(handle) = self.joints.remove(&key).and_then(|entry| entry.joint) {
            self.inner.impulse_joints.remove(handle, true);
        }
    }

    /// Rend souple la corde `key` (ADR-171, précision 8d) : elle s'étire au lieu de claquer.
    pub(super) fn soften_rope(&mut self, key: u64) {
        if let Some(handle) = self.joints.get(&key).and_then(|entry| entry.joint) {
            if let Some(joint) = self.inner.impulse_joints.get_mut(handle, false) {
                let _ = joint.data.set_softness(super::attachments::rope_softness());
            }
        }
    }

    /// Change la longueur de la corde `key` (un treuil, ADR-171 D5) ; ses corps se réveillent.
    pub(super) fn set_rope_length(&mut self, key: u64, length: f32) {
        let Some(entry) = self.joints.get_mut(&key) else {
            return;
        };
        entry.spec.max_length = length;
        let rope = super::attachments::rope_of(&entry.spec, length);
        if let Some(handle) = entry.joint {
            if let Some(joint) = self.inner.impulse_joints.get_mut(handle, true) {
                // La souplesse d'une corde survit à sa nouvelle longueur.
                let softness = joint.data.softness;
                joint.data = rope;
                let _ = joint.data.set_softness(softness);
            }
        }
    }

    /// Ce que l'étape 5 a lu du joint d'une attache, et la distance entre ses deux ancrages, en
    /// blocs ; `None` pour un joint inconnu. Rompu, la distance se lit encore entre ses corps.
    pub(super) fn attachment_joint_report(&self, key: u64) -> Option<(JointReport, f32)> {
        let entry = self.joints.get(&key)?;
        let [body_a, body_b] = entry.bodies;
        let distance = match (
            self.inner.bodies.get(body_a.handle()),
            self.inner.bodies.get(body_b.handle()),
        ) {
            (Some(a), Some(b)) => {
                let anchor_a =
                    a.position().translation + a.position().rotation * entry.spec.frame_a.0;
                let anchor_b =
                    b.position().translation + b.position().rotation * entry.spec.frame_b.0;
                anchor_a.distance(anchor_b)
            }
            _ => 0.0,
        };
        Some((entry.report, distance))
    }

    /// Ce que l'étape 5 a lu d'un joint au dernier sous-pas ; `None` pour un joint inconnu.
    #[must_use]
    pub fn joint_report(&self, id: JointId) -> Option<JointReport> {
        self.joints.get(&id.0).map(|entry| entry.report)
    }

    /// Les comptes des joints du monde.
    #[must_use]
    pub fn joint_counts(&self) -> JointCounts {
        JointCounts {
            active: self
                .joints
                .values()
                .filter(|entry| !entry.report.broken)
                .count(),
            solved: self.joints_solved,
            broken: self.joints_broken,
        }
    }

    /// Rompt un joint : il quitte rapier, reste connu, rompu, et émet un seul `JOINT_BROKEN`. Rend
    /// faux s'il est inconnu ou déjà rompu.
    pub fn break_joint(&mut self, id: JointId) -> bool {
        self.break_entry(id.0, 0.0)
    }

    /// Le joint de rang `index` de l'assembly `assembly`, rompu compris ; `None` s'il n'existe pas.
    #[must_use]
    pub fn assembly_joint(&self, assembly: Handle, index: u16) -> Option<JointId> {
        self.joints
            .iter()
            .find(|(_, entry)| entry.assembly == assembly && entry.index == index)
            .map(|(key, _)| JointId(*key))
    }

    /// L'état de chaque joint d'une assembly dont un corps est éveillé, rompu compris, dans
    /// l'ordre de création des joints (ADR-151 D7, R-1020) ; et, une fois, celui des joints d'une
    /// assembly restaurée juste avant le tick, même endormie (ADR-153 D3).
    #[must_use]
    pub fn joint_states(&self) -> Vec<JointState> {
        self.joints
            .values()
            .filter(|entry| entry.attachment.is_none())
            .filter(|entry| {
                self.joints_reported_once
                    .contains(&handle_key(entry.assembly))
                    || self.assembly_bodies(entry.assembly).iter().any(|id| {
                        self.inner
                            .bodies
                            .get(id.handle())
                            .is_some_and(|body| !body.is_sleeping())
                    })
            })
            .map(|entry| {
                let mut flags = 0;
                if entry.report.broken {
                    flags |= joint_state_flags::BROKEN;
                }
                if entry.report.fraction < 1.0 {
                    flags |= joint_state_flags::JAMMED;
                }
                let (position, velocity) = self.joint_motion(entry);
                JointState {
                    handle: entry.assembly,
                    index: entry.index,
                    flags,
                    fraction: entry.report.fraction,
                    force: entry.report.force,
                    torque: entry.report.torque,
                    position,
                    velocity,
                }
            })
            .collect()
    }

    /// La position et la vitesse d'un joint (ADR-204 D5), lues sur les poses et vitesses de ses deux corps après le
    /// dernier sous-pas — rompu compris : ses corps restent connus. Les repères du joint coïncident à la pose de la
    /// definition ; la position se mesure depuis elle :
    ///
    /// - `revolute` : angle du second repère autour de l'axe X du premier, dans ]−π ; π], positif dans le sens direct
    ///   autour de cet axe ; sa vitesse, la vitesse angulaire relative projetée sur l'axe ;
    /// - `prismatic` : déplacement du second ancrage le long de l'axe X du premier, en blocs ; sa dérivée exacte ;
    /// - `rope`, `spring` : distance des deux ancrages, en blocs ; sa dérivée, la vitesse relative le long de l'écart ;
    /// - `spherical`, `generic` : angle de la rotation relative, dans [0 ; π] ; sa vitesse, la norme de la vitesse
    ///   angulaire relative ;
    /// - `fixed` : 0 et 0.
    ///
    /// `(0, 0)` si un corps manque.
    pub(super) fn joint_motion(&self, entry: &JointEntry) -> (f32, f32) {
        let [body_a, body_b] = entry.bodies;
        let (Some(a), Some(b)) = (
            self.inner.bodies.get(body_a.handle()),
            self.inner.bodies.get(body_b.handle()),
        ) else {
            return (0.0, 0.0);
        };
        let (anchor_a, rotation_a) = entry.spec.frame_a;
        let (anchor_b, rotation_b) = entry.spec.frame_b;
        let pose_a = a.position();
        let pose_b = b.position();
        let frame_a = pose_a.rotation * rotation_a;
        let frame_b = pose_b.rotation * rotation_b;
        let point_a = pose_a.translation + pose_a.rotation * anchor_a;
        let point_b = pose_b.translation + pose_b.rotation * anchor_b;
        // Vitesses des ancrages, chacun emporté par son corps.
        let velocity_a = a.velocity_at_point(point_a);
        let velocity_b = b.velocity_at_point(point_b);
        let spin = b.angvel() - a.angvel();
        match entry.spec.kind {
            JointKind::Fixed => (0.0, 0.0),
            JointKind::Revolute => {
                // La rotation relative, exprimée dans le premier repère : sa part autour de X.
                let relative = frame_a.inverse() * frame_b;
                let angle = 2.0 * relative.x.atan2(relative.w);
                (wrap_angle(angle), spin.dot(frame_a * Vec3::X))
            }
            JointKind::Prismatic => {
                let axis = frame_a * Vec3::X;
                let gap = point_b - point_a;
                // d/dt (gap · axe) = (v_b − v_a) · axe + gap · (ω_a × axe).
                let rate = (velocity_b - velocity_a).dot(axis) + gap.dot(a.angvel().cross(axis));
                (gap.dot(axis), rate)
            }
            JointKind::Rope | JointKind::Spring => {
                let gap = point_b - point_a;
                let distance = gap.length();
                let rate = if distance > f32::EPSILON {
                    (velocity_b - velocity_a).dot(gap / distance)
                } else {
                    0.0
                };
                (distance, rate)
            }
            JointKind::Spherical | JointKind::Generic => {
                let relative = frame_a.inverse() * frame_b;
                let angle = 2.0 * relative.w.abs().min(1.0).acos();
                (angle, spin.length())
            }
        }
    }

    /// Remet à zéro l'énergie absorbée par chaque joint : elle se compte sur un tick (D5).
    pub(super) fn start_joint_tick(&mut self) {
        // ADR-153 D3 : les joints restaurés avant ce tick sont rapportés à sa fin, une fois.
        self.joints_reported_once = std::mem::take(&mut self.joints_restored);
        for entry in self.joints.values_mut() {
            entry.report.energy = 0.0;
        }
    }

    /// Étape 5 (C-40, R-660 ; ADR-151 D5, ADR-152), après la résolution d'un sous-pas : ce que
    /// chaque joint résolu a transmis, l'énergie qu'il a absorbée, et sa rupture au-delà d'un seuil,
    /// dans l'ordre de création des joints (R-1020). Un joint dont les deux corps dorment n'est pas
    /// résolu (R-631) : rapier ne l'a pas touché, rien ne se lit.
    pub(super) fn resolve_joints(&mut self, dt: f32) {
        self.joints_solved = 0;
        let keys: Vec<u64> = self.joints.keys().copied().collect();
        for key in keys {
            let Some(handle) = self.joints.get(&key).and_then(|entry| entry.joint) else {
                continue;
            };
            let Some(joint) = self.inner.impulse_joints.get(handle) else {
                continue;
            };
            let (Some(body1), Some(body2)) = (
                self.inner.bodies.get(joint.body1()),
                self.inner.bodies.get(joint.body2()),
            ) else {
                continue;
            };
            if body1.is_sleeping() && body2.is_sleeping() {
                continue;
            }
            self.joints_solved += 1;
            // Ce que rapier publie (ADR-152) : l'impulsion que le joint a appliquée à son second
            // corps sur le sous-pas, par ses axes tenus — bloqués et butées — et par ses moteur et
            // friction ; linéaire, puis angulaire autour de l'ancrage.
            let (held_linear, held_angular) = spatial(joint.applied_held);
            let (driven_linear, driven_angular) = spatial(joint.applied_driven);
            let linear = held_linear + driven_linear;
            let force = linear.length() / dt;
            let torque = (held_angular + driven_angular).length() / dt;
            // L'énergie qu'il absorbe : ½·|λ·c|, λ l'impulsion de ses axes tenus et c la vitesse du
            // second corps relativement au premier, à l'ancrage, avant le sous-pas.
            let anchor = (body2.position() * joint.data.local_frame2).translation;
            let before = |body| {
                self.pre_step
                    .get(&body)
                    .map_or((Vec3::ZERO, Vec3::ZERO), |motion| {
                        (motion.velocity_at(anchor), motion.angvel)
                    })
            };
            let (linvel1, angvel1) = before(joint.body1());
            let (linvel2, angvel2) = before(joint.body2());
            let absorbed = 0.5
                * (held_linear.dot(linvel2 - linvel1) + held_angular.dot(angvel2 - angvel1)).abs();

            let Some(entry) = self.joints.get_mut(&key) else {
                continue;
            };
            entry.report.force = force;
            entry.report.torque = torque;
            entry.report.energy += absorbed;
            let breaking = entry.breaking;
            if force > breaking.force
                || torque > breaking.torque
                || entry.report.energy > breaking.energy
            {
                self.break_entry(key, linear.length());
            }
        }
    }

    /// Rompt le joint `key` et émet son `JOINT_BROKEN`, portant `impulse`.
    fn break_entry(&mut self, key: u64, impulse: f32) -> bool {
        let Some(entry) = self.joints.get(&key) else {
            return false;
        };
        let Some(handle) = entry.joint else {
            return false;
        };
        let event = self.joint_event(key, handle, event_kind::JOINT_BROKEN, impulse);
        self.unlink_entry(key, true);
        self.joints_broken += 1;
        if let Some(event) = event {
            self.push_event(event);
        }
        true
    }

    /// Retire de rapier le joint `key`, qui reste connu, rompu ; rend son joint rapier, ou `None`
    /// s'il est inconnu ou déjà rompu. `wake` réveille ses corps : une rupture les laisse aller, un état
    /// rendu à une assembly qui naît endormie ne la réveille pas (ADR-153 D4).
    fn unlink_entry(&mut self, key: u64, wake: bool) -> Option<ImpulseJointHandle> {
        let entry = self.joints.get_mut(&key)?;
        let handle = entry.joint.take()?;
        entry.report.broken = true;
        self.inner.impulse_joints.remove(handle, wake);
        Some(handle)
    }

    /// Un événement du joint `key` (§10.7, ADR-151 D7) : l'assembly des deux côtés, les nodes
    /// racines de ses deux corps, l'ancrage en monde, `impulse`, et son rang dans `data`.
    fn joint_event(
        &self,
        key: u64,
        handle: ImpulseJointHandle,
        kind: u32,
        impulse: f32,
    ) -> Option<PhysicsEvent> {
        let entry = self.joints.get(&key)?;
        // ADR-171 D6 : la rupture d'une attache est son détachement, son identifiant dans `data`.
        if let Some((id, other)) = entry.attachment {
            return Some(super::attachments::attachment_event(
                event_kind::DETACH_ATTACHMENT,
                entry.assembly,
                other,
                id,
                ax_model::dm::attachments::detach_cause::BROKEN,
            ))
            .map(|mut event| {
                event.impulse = impulse;
                event
            });
        }
        let (assembly, index) = (entry.assembly, entry.index);
        let mut event = PhysicsEvent {
            kind,
            assembly_a: assembly,
            assembly_b: assembly,
            node_a: 0,
            node_b: 0,
            point: [0.0; 3],
            normal: [0.0; 3],
            impulse,
            tangent_impulse: 0.0,
            relative_velocity: 0.0,
            effective_mass: 0.0,
            material_a: NO_MATERIAL,
            material_b: NO_MATERIAL,
            data: u32::from(index),
        };
        if let Some(joint) = self.inner.impulse_joints.get(handle) {
            if let Some(body1) = self.inner.bodies.get(joint.body1()) {
                // ADR-207 D3 : l'ancrage du joint, au monde.
                event.point = self
                    .origin
                    .to_world((body1.position() * joint.data.local_frame1).translation)
                    .to_array();
            }
            let identity = |body| {
                self.identity
                    .get(&BodyId::from_handle(body))
                    .map_or(0, |identity| identity.node)
            };
            event.node_a = identity(joint.body1());
            event.node_b = identity(joint.body2());
        }
        Some(event)
    }

    /// Grippe un joint (ADR-151 D6). À `misalignment`, son désalignement d'ancrage en blocs, sa
    /// courbe donne la fraction f de plage qui lui reste : ses limites se resserrent vers sa
    /// position courante, et sa friction interne va de la sienne à celle du grippage quand f va
    /// de 1 à 0. Un `JOINT_JAMMED` part quand il entre dans cet état (f < 1) et quand il en sort ;
    /// un désalignement nul lui rend exactement ses réglages d'origine (R-632).
    ///
    /// Faux, sans effet, pour un joint inconnu, rompu ou sans grippage, ou un désalignement négatif
    /// ou non fini.
    pub fn jam_joint(&mut self, id: JointId, misalignment: f32) -> bool {
        self.jam_entry(id, misalignment, true)
    }

    /// Rend à un joint tout juste créé l'état que sa sauvegarde a gardé (ADR-153 D3) : rompu, il
    /// quitte rapier ; grippé, il reçoit son désalignement, sa plage resserrée autour de sa
    /// position restaurée. Sans événement ni compte de rupture : un état rendu n'est ni une
    /// rupture ni une entrée en grippage. Faux, sans effet, pour un joint inconnu ou déjà rompu,
    /// ou un désalignement que [`Self::jam_joint`] refuserait.
    pub fn restore_joint(&mut self, id: JointId, broken: bool, misalignment: f32) -> bool {
        if let Some(entry) = self.joints.get(&id.0) {
            self.joints_restored.insert(handle_key(entry.assembly));
        }
        if broken {
            return self.unlink_entry(id.0, false).is_some();
        }
        misalignment == 0.0 || self.jam_entry(id, misalignment, false)
    }

    /// Le grippage de [`Self::jam_joint`] ; `announce` dit si un `JOINT_JAMMED` part à l'entrée et
    /// à la sortie de l'état, et si ses corps se réveillent.
    fn jam_entry(&mut self, id: JointId, misalignment: f32, announce: bool) -> bool {
        if !(misalignment.is_finite() && misalignment >= 0.0) {
            return false;
        }
        let Some(entry) = self.joints.get(&id.0) else {
            return false;
        };
        let (Some(handle), Some(jam), Some(limits), Some(axis)) = (
            entry.joint,
            entry.spec.jam.clone(),
            entry.spec.limits,
            free_axis(entry.spec.kind),
        ) else {
            return false;
        };
        let fraction = jam.fraction(misalignment);
        let jammed = fraction < 1.0;
        let was_jammed = entry.report.fraction < 1.0;
        let base = entry.spec.friction.unwrap_or(0.0);
        let moving = moving_axes(&entry.spec);
        let (narrowed, friction) = if jammed {
            let current = self
                .joint_coordinate(handle, axis)
                .unwrap_or(0.0)
                .clamp(limits[0], limits[1]);
            (
                [
                    current - fraction * (current - limits[0]),
                    current + fraction * (limits[1] - current),
                ],
                base + (jam.friction - base) * (1.0 - fraction),
            )
        } else {
            (limits, base)
        };
        // Commandé, le grippage réveille l'assembly pour agir ; rendu, il la laisse dormir (ADR-153 D4).
        if let Some(joint) = self.inner.impulse_joints.get_mut(handle, announce) {
            joint.data.set_limits(axis, narrowed);
            for axis in moving {
                joint.data.set_friction(axis, friction);
            }
        }
        if let Some(entry) = self.joints.get_mut(&id.0) {
            entry.report.fraction = fraction;
        }
        if announce && jammed != was_jammed {
            if let Some(event) = self.joint_event(id.0, handle, event_kind::JOINT_JAMMED, 0.0) {
                self.push_event(event);
            }
        }
        true
    }

    /// Plages `joints` et `limits` (ADR-151 D7) : une par joint et par overlay, en repère
    /// d'origine, dans l'ordre de création des joints (R-1020), ancrées à l'ancrage du premier
    /// corps. Leurs drapeaux disent l'état du joint : rompu, grippé.
    ///
    /// - `joints` : une croix à l'ancrage du premier corps, le segment jusqu'à celui du second —
    ///   confondus tant que le joint tient —, et l'axe X du repère commun, à la longueur des axes
    ///   de `bodies`. Un joint rompu garde ses ancrages, qui s'écartent.
    /// - `limits` : pour l'axe libre limité d'un `revolute`, l'arc de sa plage courante —
    ///   resserrée par un grippage — autour de l'axe, ses deux rayons extrêmes et le rayon de sa
    ///   position, plus long ; pour celui d'un `prismatic`, le segment de sa plage le long de
    ///   l'axe, un trait à chaque borne et une croix à sa position. Rien pour un joint rompu ou
    ///   sans limites.
    pub(super) fn joint_drafts(
        &self,
        origin: &FloatingOrigin,
        camera: DVec3,
        mask: u64,
    ) -> Vec<DebugDraft> {
        let relative = |local: Vec3| (origin.to_world(local) - camera).as_vec3().to_array();
        let mut drafts = Vec::new();
        for entry in self.joints.values() {
            let (Some(body_a), Some(body_b)) = (
                self.inner.bodies.get(entry.bodies[0].handle()),
                self.inner.bodies.get(entry.bodies[1].handle()),
            ) else {
                continue;
            };
            let (pose_a, pose_b) = (body_a.position(), body_b.position());
            let anchor_a = pose_a.translation + pose_a.rotation * entry.spec.frame_a.0;
            let anchor_b = pose_b.translation + pose_b.rotation * entry.spec.frame_b.0;
            let rotation = pose_a.rotation * entry.spec.frame_a.1;
            let mut flags = 0;
            if entry.report.broken {
                flags |= debug_body_flags::JOINT_BROKEN;
            }
            if entry.report.fraction < 1.0 {
                flags |= debug_body_flags::JOINT_JAMMED;
            }
            let draft = |bit: u64, segments: Vec<DebugSegment>| DebugDraft {
                handle: entry.assembly,
                overlay: overlay::rank(bit),
                frame: debug_frame::ORIGIN,
                flags,
                anchor: origin.to_world(anchor_a),
                segments,
            };
            if mask & overlay::JOINTS != 0 {
                let mut segments = Vec::new();
                cross(anchor_a, JOINT_CROSS, relative, &mut segments);
                segments.push(DebugSegment {
                    a: relative(anchor_a),
                    b: relative(anchor_b),
                });
                segments.push(DebugSegment {
                    a: relative(anchor_a),
                    b: relative(anchor_a + rotation * Vec3::X * AXIS_LENGTH),
                });
                drafts.push(draft(overlay::JOINTS, segments));
            }
            if mask & overlay::LIMITS != 0 {
                if let Some(segments) = self.limit_segments(entry, anchor_a, rotation, &relative) {
                    drafts.push(draft(overlay::LIMITS, segments));
                }
            }
        }
        drafts
    }

    /// Les segments de l'overlay `limits` d'un joint (voir [`Self::joint_drafts`]) : ceux de chaque axe
    /// qu'il laisse bouger et dont rapier tient une plage, dans l'ordre de `JointSpec::axes` ; `None`
    /// pour un joint rompu ou sans plage.
    fn limit_segments(
        &self,
        entry: &JointEntry,
        anchor: Vec3,
        rotation: Quat,
        relative: &impl Fn(Vec3) -> [f32; 3],
    ) -> Option<Vec<DebugSegment>> {
        let handle = entry.joint?;
        let data = &self.inner.impulse_joints.get(handle)?.data;
        let segment = |a: Vec3, b: Vec3| DebugSegment {
            a: relative(a),
            b: relative(b),
        };
        let basis = [rotation * Vec3::X, rotation * Vec3::Y, rotation * Vec3::Z];
        let mut segments = Vec::new();
        for axis in moving_axes(&entry.spec) {
            let Some(limits) = data.limits(axis) else {
                continue;
            };
            let (min, max) = (limits.min, limits.max);
            let Some(position) = self.joint_coordinate(handle, axis) else {
                continue;
            };
            // L'axe et les deux autres du repère, dans l'ordre direct : u × v porte l'axe.
            let rank = component(axis);
            let (unit, u, v) = (basis[rank], basis[(rank + 1) % 3], basis[(rank + 2) % 3]);
            if is_angular(axis) {
                // Une rotation d'angle θ autour de l'axe porte u vers cos θ · u + sin θ · v.
                let radial = |angle: f32| u * angle.cos() + v * angle.sin();
                for step in 0..LIMIT_ARC_STEPS {
                    let from = min + (max - min) * step as f32 / LIMIT_ARC_STEPS as f32;
                    let to = min + (max - min) * (step + 1) as f32 / LIMIT_ARC_STEPS as f32;
                    segments.push(segment(
                        anchor + radial(from) * LIMIT_RADIUS,
                        anchor + radial(to) * LIMIT_RADIUS,
                    ));
                }
                for bound in [min, max] {
                    segments.push(segment(anchor, anchor + radial(bound) * LIMIT_RADIUS));
                }
                segments.push(segment(
                    anchor,
                    anchor + radial(position) * (LIMIT_RADIUS * 1.25),
                ));
            } else {
                let tick = u * (LIMIT_TICK * 0.5);
                segments.push(segment(anchor + unit * min, anchor + unit * max));
                for bound in [min, max] {
                    let at = anchor + unit * bound;
                    segments.push(segment(at - tick, at + tick));
                }
                cross(
                    anchor + unit * position,
                    LIMIT_TICK,
                    relative,
                    &mut segments,
                );
            }
        }
        (!segments.is_empty()).then_some(segments)
    }

    /// La coordonnée d'un joint sur un de ses axes, dans la mesure de rapier : l'angle de la
    /// rotation relative de ses repères autour de cet axe, dans ]−π, π], ou l'écart de ses
    /// ancrages le long de lui.
    fn joint_coordinate(&self, handle: ImpulseJointHandle, axis: JointAxis) -> Option<f32> {
        let joint = self.inner.impulse_joints.get(handle)?;
        let frame1 = *self.inner.bodies.get(joint.body1())?.position() * joint.data.local_frame1;
        let frame2 = *self.inner.bodies.get(joint.body2())?.position() * joint.data.local_frame2;
        let rank = component(axis);
        Some(if is_angular(axis) {
            let relative = frame1.rotation.inverse() * frame2.rotation;
            let relative = if relative.w < 0.0 {
                -relative
            } else {
                relative
            };
            2.0 * relative.to_array()[rank].atan2(relative.w)
        } else {
            let unit = [Vec3::X, Vec3::Y, Vec3::Z][rank];
            (frame2.translation - frame1.translation).dot(frame1.rotation * unit)
        })
    }
}

/// Une impulsion de rapier (ADR-152) : linéaire, puis angulaire.
fn spatial(impulse: [f32; 6]) -> (Vec3, Vec3) {
    (
        Vec3::new(impulse[0], impulse[1], impulse[2]),
        Vec3::new(impulse[3], impulse[4], impulse[5]),
    )
}

/// Les réglages d'un joint sont finis, et ses plages ordonnées.
fn settings_are_valid(spec: &JointSpec) -> bool {
    let (anchor_a, rotation_a) = spec.frame_a;
    let (anchor_b, rotation_b) = spec.frame_b;
    let ordered =
        |range: [f32; 2]| range[0].is_finite() && range[1].is_finite() && range[0] <= range[1];
    let non_negative = |value: f32| value.is_finite() && value >= 0.0;
    anchor_a.is_finite()
        && anchor_b.is_finite()
        && rotation_a.is_finite()
        && rotation_b.is_finite()
        && spec.limits.is_none_or(ordered)
        && spec.friction.is_none_or(non_negative)
        // Un grippage resserre des limites déclarées, sur l'axe libre de son joint (D6).
        && spec.jam.as_ref().is_none_or(|jam| {
            jam.is_valid() && spec.limits.is_some() && free_axis(spec.kind).is_some()
        })
        && spec.axes.iter().all(|mode| match mode {
            AxisMode::Limited(range) => ordered(*range),
            AxisMode::Locked | AxisMode::Free => true,
        })
        && [
            spec.max_length,
            spec.rest_length,
            spec.stiffness,
            spec.damping,
        ]
        .into_iter()
        .all(non_negative)
}

/// L'axe libre d'un joint `Revolute` ou `Prismatic` : l'axe X de ses repères.
fn free_axis(kind: JointKind) -> Option<JointAxis> {
    match kind {
        JointKind::Revolute => Some(JointAxis::AngX),
        JointKind::Prismatic => Some(JointAxis::LinX),
        _ => None,
    }
}

/// Les axes qu'un joint laisse bouger, que sa friction freine.
fn moving_axes(spec: &JointSpec) -> Vec<JointAxis> {
    match spec.kind {
        JointKind::Revolute => vec![JointAxis::AngX],
        JointKind::Prismatic => vec![JointAxis::LinX],
        JointKind::Spherical => vec![JointAxis::AngX, JointAxis::AngY, JointAxis::AngZ],
        JointKind::Generic => spec
            .axes
            .iter()
            .zip(AXES)
            .filter(|(mode, _)| !matches!(mode, AxisMode::Locked))
            .map(|(_, axis)| axis)
            .collect(),
        JointKind::Fixed | JointKind::Rope | JointKind::Spring => Vec::new(),
    }
}

/// Le rang d'un axe parmi x, y, z.
fn component(axis: JointAxis) -> usize {
    AXES.iter().position(|known| *known == axis).unwrap_or(0) % 3
}

/// Vrai pour un axe de rotation.
fn is_angular(axis: JointAxis) -> bool {
    matches!(axis, JointAxis::AngX | JointAxis::AngY | JointAxis::AngZ)
}

/// Les axes bloqués d'un joint à repères.
fn locked_axes(spec: &JointSpec) -> JointAxesMask {
    match spec.kind {
        JointKind::Fixed => JointAxesMask::LOCKED_FIXED_AXES,
        JointKind::Revolute => JointAxesMask::LOCKED_REVOLUTE_AXES,
        JointKind::Prismatic => JointAxesMask::LOCKED_PRISMATIC_AXES,
        JointKind::Spherical => JointAxesMask::LOCKED_SPHERICAL_AXES,
        JointKind::Generic => spec
            .axes
            .iter()
            .zip(AXES)
            .filter(|(mode, _)| matches!(mode, AxisMode::Locked))
            .fold(JointAxesMask::empty(), |mask, (_, axis)| mask | axis.into()),
        JointKind::Rope | JointKind::Spring => JointAxesMask::empty(),
    }
}

/// Un moteur en vitesse rigide : sous un amortissement sans borne, rapier ne régularise plus la
/// ligne (`MotorModel::combine_coefficients`) et vise la vitesse à chaque sous-pas interne, plafonné
/// par la force seule.
const RIGID: f32 = f32::MAX;

/// Le joint rapier d'un joint : ses repères, ses axes bloqués, ses limites, son moteur et sa
/// friction interne. Un moteur en vitesse est rigide, plafonné par sa force ; un servo en position a
/// sa raideur et son amortissement en unités absolues ; la friction freine chaque axe mobile sans le
/// bloquer (ADR-152).
fn rapier_joint(spec: &JointSpec) -> GenericJoint {
    let (anchor_a, rotation_a) = spec.frame_a;
    let (anchor_b, rotation_b) = spec.frame_b;
    match spec.kind {
        JointKind::Rope => RopeJointBuilder::new(spec.max_length)
            .local_anchor1(anchor_a)
            .local_anchor2(anchor_b)
            .contacts_enabled(spec.collide)
            .build()
            .into(),
        JointKind::Spring => {
            SpringJointBuilder::new(spec.rest_length, spec.stiffness, spec.damping)
                .local_anchor1(anchor_a)
                .local_anchor2(anchor_b)
                .contacts_enabled(spec.collide)
                .build()
                .into()
        }
        _ => {
            let mut builder = GenericJointBuilder::new(locked_axes(spec))
                .local_frame1(RapierPose::from_parts(anchor_a, rotation_a))
                .local_frame2(RapierPose::from_parts(anchor_b, rotation_b))
                .contacts_enabled(spec.collide);
            if let Some(axis) = free_axis(spec.kind) {
                if let Some(limits) = spec.limits {
                    builder = builder.limits(axis, limits);
                }
                builder = match spec.motor {
                    Some(JointMotor::Velocity { speed, max_force }) => builder
                        .motor_model(axis, MotorModel::AccelerationBased)
                        .motor_velocity(axis, speed, RIGID)
                        .motor_max_force(axis, max_force),
                    Some(JointMotor::Position {
                        target,
                        speed,
                        stiffness,
                        damping,
                        max_force,
                    }) => builder
                        .motor_model(axis, MotorModel::ForceBased)
                        .set_motor(axis, target, speed, stiffness, damping)
                        .motor_max_force(axis, max_force),
                    None => builder,
                };
            }
            if spec.kind == JointKind::Generic {
                for (mode, axis) in spec.axes.iter().zip(AXES) {
                    if let AxisMode::Limited(limits) = mode {
                        builder = builder.limits(axis, *limits);
                    }
                }
            }
            if let Some(friction) = spec.friction {
                for axis in moving_axes(spec) {
                    builder = builder.friction(axis, friction);
                }
            }
            builder.build()
        }
    }
}

/// Ramène un angle dans ]−π ; π].
fn wrap_angle(angle: f32) -> f32 {
    let wrapped =
        (angle + std::f32::consts::PI).rem_euclid(std::f32::consts::TAU) - std::f32::consts::PI;
    if wrapped <= -std::f32::consts::PI {
        std::f32::consts::PI
    } else {
        wrapped
    }
}
