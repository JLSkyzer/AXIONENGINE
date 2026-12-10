//! Les couplages d'une assembly (C-34, ADR-188 D1, D2) : un engrenage lie deux rotations, une crémaillère une rotation et
//! une translation, par un rapport de vitesses.
//!
//! `rapier` n'a pas de joint de ce genre. Le couplage se résout donc **après** lui, à chaque sous-pas, comme une ligne de
//! contrainte de plus : l'écart de vitesse `C` des deux joints à leur rapport, une impulsion `λ = −(C + β·e/Δt) / K` répartie
//! sur leurs corps selon l'inertie effective de chacun — `K` somme, corps par corps, la ligne de contrainte au carré sur la
//! masse ou l'inertie inverse, si bien qu'un corps partagé entre les deux joints compte une fois — et `e`, l'écart de
//! position, que la correction de dérive ramène de `β` à chaque sous-pas, borné. Elle a un sous-pas de retard sur le solveur
//! de `rapier` : l'erreur de rapport est celle que l'essai mesure, pas zéro.
//!
//! L'ordre est celui de la création (C-16) ; aucune structure à parcours indéterminé.

use super::PhysicsWorld;
use crate::joint::{
    CouplingError, CouplingId, CouplingKind, CouplingReport, CouplingSpec, JointKind, MAX_COUPLINGS,
};
use ax_math::Vec3;
use ax_model::dm::handle::Handle;
use rapier3d::prelude::RigidBodyHandle;

/// Le rapport que le natif accepte, en valeur absolue : en deçà ou au-delà, aucun mécanisme ne se tient.
pub(crate) const RATIO_MIN: f32 = 1.0e-3;
/// Voir [`RATIO_MIN`].
pub(crate) const RATIO_MAX: f32 = 1.0e3;
/// La part de l'écart de position que chaque sous-pas ramène.
const BAUMGARTE: f32 = 0.2;
/// La plus grande vitesse corrective, en rad/s ou en blocs/s : une correction n'éjecte rien.
const MAX_BIAS: f32 = 2.0;
/// En deçà, l'écart de vitesse n'est que du bruit : aucune impulsion, et aucun réveil.
const EPSILON: f32 = 1.0e-4;

/// Un couplage du monde : ses deux joints, son rapport et ce qu'il suit de leur position.
#[derive(Debug, Clone)]
pub(super) struct CouplingEntry {
    pub(super) assembly: Handle,
    pub(super) index: u16,
    pub(super) kind: CouplingKind,
    /// Les clés de ses deux joints dans `PhysicsWorld::joints`.
    pub(super) joints: [u64; 2],
    /// Le rapport en vigueur : celui de la fiche, ou celui qu'une instance a réglé (ADR-188 D5).
    pub(super) ratio: f32,
    /// Le rapport de la fiche : ce que NaN rend, et dont le signe ne change jamais.
    base_ratio: f32,
    /// Les dernières coordonnées lues de chaque joint (angle ramené à ]−π, π], ou position) ; `None` avant la première.
    /// L'écart de position (`report.position_error`) s'accumule de leurs pas, chaque angle ramené au plus court : un
    /// engrenage tourne de plusieurs tours, et l'écart reste petit — un client qui le reçoit du serveur (ADR-201 D1) le
    /// continue au bit près, sans coordonnées déroulées que l'état ne porte pas.
    last: Option<[f32; 2]>,
    report: CouplingReport,
}

/// Ce qu'un joint dit de lui, à un sous-pas.
struct Reading {
    bodies: [RigidBodyHandle; 2],
    /// L'axe libre du joint, dans le monde.
    axis: Vec3,
    /// Sa vitesse relative le long de l'axe, `b` par rapport à `a`.
    rate: f32,
    /// Sa coordonnée : un angle ramené à ]−π, π], ou une position.
    coordinate: f32,
    rotary: bool,
}

/// Une ligne de la contrainte : ce que la vitesse d'un corps pèse dans l'écart.
struct Row {
    body: RigidBodyHandle,
    linear: Vec3,
    angular: Vec3,
}

impl PhysicsWorld {
    /// Crée un couplage entre deux joints de la même assembly (ADR-188 D1).
    ///
    /// # Errors
    ///
    /// [`CouplingError`] : un joint absent ou d'une autre assembly, le même joint deux fois, des types qui ne s'accordent
    /// pas, un rapport hors de [`RATIO_MIN`] à [`RATIO_MAX`], ou seize couplages déjà posés.
    pub fn add_coupling(
        &mut self,
        assembly: Handle,
        index: u16,
        spec: &CouplingSpec,
    ) -> Result<CouplingId, CouplingError> {
        if spec.joint_a == spec.joint_b {
            return Err(CouplingError::SameJoint);
        }
        if !spec.ratio.is_finite() || !(RATIO_MIN..=RATIO_MAX).contains(&spec.ratio.abs()) {
            return Err(CouplingError::InvalidRatio);
        }
        let (Some(first), Some(second)) = (
            self.joints.get(&spec.joint_a.0),
            self.joints.get(&spec.joint_b.0),
        ) else {
            return Err(CouplingError::MissingJoint);
        };
        if first.assembly != assembly || second.assembly != assembly {
            return Err(CouplingError::DifferentAssembly);
        }
        let compatible = match spec.kind {
            CouplingKind::Gear => {
                first.spec.kind == JointKind::Revolute && second.spec.kind == JointKind::Revolute
            }
            CouplingKind::Rack => {
                first.spec.kind == JointKind::Revolute && second.spec.kind == JointKind::Prismatic
            }
        };
        if !compatible {
            return Err(CouplingError::IncompatibleKinds);
        }
        if self
            .couplings
            .values()
            .filter(|coupling| coupling.assembly == assembly)
            .count()
            >= MAX_COUPLINGS
        {
            return Err(CouplingError::TooMany);
        }
        let id = CouplingId(self.next_coupling);
        self.next_coupling += 1;
        self.couplings.insert(
            id.0,
            CouplingEntry {
                assembly,
                index,
                kind: spec.kind,
                joints: [spec.joint_a.0, spec.joint_b.0],
                ratio: spec.ratio,
                base_ratio: spec.ratio,
                last: None,
                report: CouplingReport::default(),
            },
        );
        Ok(id)
    }

    /// Ce que le dernier sous-pas a vu d'un couplage ; `None` pour un couplage inconnu.
    #[must_use]
    pub fn coupling_report(&self, id: CouplingId) -> Option<CouplingReport> {
        self.couplings.get(&id.0).map(|entry| entry.report)
    }

    /// L'assembly d'un couplage et son rang dans la definition ; `None` pour un couplage inconnu.
    #[must_use]
    pub fn coupling_assembly(&self, id: CouplingId) -> Option<(Handle, u16)> {
        self.couplings
            .get(&id.0)
            .map(|entry| (entry.assembly, entry.index))
    }

    /// Règle le rapport de chaque couplage d'une assembly, à son rang dans la definition (ADR-188 D5) : `magnitudes[rang]`
    /// est la **valeur absolue** du rapport, que le natif remet au signe de celui de la fiche — un engrenage ne change pas
    /// de sens en route. NaN, ou une valeur hors de [`RATIO_MIN`] à [`RATIO_MAX`], garde le rapport de la fiche. Un rapport
    /// qui change reprend la position à zéro écart : le couplage tient ce qu'il trouve, il ne rattrape pas l'écart que le
    /// nouveau rapport aurait fait. Rend le nombre de couplages dont le rapport a changé.
    pub fn set_coupling_ratios(
        &mut self,
        assembly: Handle,
        magnitudes: &[f32; MAX_COUPLINGS],
    ) -> usize {
        let mut changed = 0;
        for entry in self.couplings.values_mut() {
            if entry.assembly != assembly {
                continue;
            }
            let magnitude = magnitudes
                .get(usize::from(entry.index))
                .copied()
                .unwrap_or(f32::NAN);
            let wanted = if magnitude.is_finite() && (RATIO_MIN..=RATIO_MAX).contains(&magnitude) {
                magnitude.copysign(entry.base_ratio)
            } else {
                entry.base_ratio
            };
            if wanted.to_bits() == entry.ratio.to_bits() {
                continue;
            }
            entry.ratio = wanted;
            // Le couplage tient la position d'aujourd'hui sous le nouveau rapport.
            entry.report.position_error = 0.0;
            changed += 1;
        }
        changed
    }

    /// Le rapport en vigueur d'un couplage ; `None` pour un couplage inconnu.
    #[must_use]
    pub fn coupling_ratio(&self, id: CouplingId) -> Option<f32> {
        self.couplings.get(&id.0).map(|entry| entry.ratio)
    }

    /// Les couplages d'une assembly, triés par leur rang dans la definition : l'ordre de l'état exporté (ADR-201 D1).
    fn assembly_couplings(&self, assembly: Handle) -> Vec<u64> {
        let mut keys: Vec<(u16, u64)> = self
            .couplings
            .iter()
            .filter(|(_, entry)| entry.assembly == assembly)
            .map(|(key, entry)| (entry.index, *key))
            .collect();
        keys.sort_unstable();
        keys.into_iter().map(|(_, key)| key).collect()
    }

    /// L'écart de position de chaque couplage d'une assembly, dans l'ordre de la definition (ADR-201 D1) : ce que la
    /// correction de dérive a encore à ramener, et que l'état exporté porte.
    #[must_use]
    pub(crate) fn assembly_coupling_drifts(&self, assembly: Handle) -> Vec<f32> {
        self.assembly_couplings(assembly)
            .into_iter()
            .filter_map(|key| self.couplings.get(&key))
            .map(|entry| entry.report.position_error)
            .collect()
    }

    /// Rend à chaque couplage d'une assembly l'écart de position d'un état restauré (ADR-201 D1), dans l'ordre de la
    /// definition. Les coordonnées se relisent aux poses posées : le couplage tient désormais **cet** écart, et sa correction
    /// de dérive le ramène comme celle du serveur. Un couplage dont un joint est rompu garde ce qu'il a.
    pub(crate) fn restore_coupling_drifts(&mut self, assembly: Handle, drifts: &[f32]) {
        for (key, drift) in self.assembly_couplings(assembly).into_iter().zip(drifts) {
            let Some(joints) = self.couplings.get(&key).map(|entry| entry.joints) else {
                continue;
            };
            let (Some(first), Some(second)) = (self.reading(joints[0]), self.reading(joints[1]))
            else {
                continue;
            };
            let raw = [first.coordinate, second.coordinate];
            let Some(entry) = self.couplings.get_mut(&key) else {
                continue;
            };
            entry.last = Some(raw);
            entry.report.position_error = *drift;
        }
    }

    /// Ce que le dernier sous-pas a vu des couplages éveillés (ADR-201 D2), dans l'ordre de leur création : la section des
    /// couplages de `SIM_OUT`. Un couplage est éveillé tant qu'un corps dynamique de ses deux joints l'est ; celui d'un joint rompu
    /// se rapporte tant que l'autre joint tourne.
    #[must_use]
    pub fn coupling_states(&self) -> Vec<ax_model::dm::joints::CouplingState> {
        use ax_model::dm::joints::{coupling_state_flags, CouplingState};
        self.couplings
            .values()
            .filter(|entry| {
                entry
                    .joints
                    .iter()
                    .filter_map(|key| self.joints.get(key))
                    .flat_map(|joint| joint.bodies)
                    .any(|id| {
                        self.inner
                            .bodies
                            .get(id.handle())
                            .is_some_and(|body| body.is_dynamic() && !body.is_sleeping())
                    })
            })
            .map(|entry| CouplingState {
                handle: entry.assembly,
                index: entry.index,
                flags: if entry.report.broken {
                    coupling_state_flags::BROKEN
                } else {
                    0
                },
                ratio: entry.ratio,
                velocity_error: entry.report.velocity_error,
                position_error: entry.report.position_error,
            })
            .collect()
    }

    /// Retire les couplages d'une assembly : ses joints partent, ils partent avec eux.
    pub(super) fn remove_assembly_couplings(&mut self, assembly: Handle) {
        self.couplings.retain(|_, entry| entry.assembly != assembly);
    }

    /// Avant le pas (ADR-188 D2) : chaque couplage impose son rapport aux vitesses **telles qu'elles seront** une fois les
    /// forces et les couples demandés intégrés par `rapier`, au début de son pas — sans quoi la roue qu'on mène prendrait
    /// sa part de couple hors du rapport, et la position l'intégrerait avant que le couplage la rattrape.
    pub(super) fn couple_ahead(&mut self, dt: f32) {
        let keys: Vec<u64> = self.couplings.keys().copied().collect();
        for key in keys {
            self.resolve_coupling(key, dt, true);
        }
    }

    /// Étape 5, suite (ADR-188 D2) : chaque couplage impose son rapport à ses deux joints, après leur résolution, dans
    /// l'ordre de leur création ; il ramène aussi l'écart de position que ce qui précède a laissé.
    pub(super) fn resolve_couplings(&mut self, dt: f32) {
        let keys: Vec<u64> = self.couplings.keys().copied().collect();
        for key in keys {
            self.resolve_coupling(key, dt, false);
        }
    }

    fn reading(&self, key: u64) -> Option<Reading> {
        let entry = self.joints.get(&key)?;
        entry.joint.as_ref()?;
        let [id_a, id_b] = entry.bodies;
        let (a, b) = (
            self.inner.bodies.get(id_a.handle())?,
            self.inner.bodies.get(id_b.handle())?,
        );
        let (pose_a, pose_b) = (a.position(), b.position());
        let frame_a = pose_a.rotation * entry.spec.frame_a.1;
        let frame_b = pose_b.rotation * entry.spec.frame_b.1;
        let axis = frame_a * Vec3::X;
        let rotary = entry.spec.kind == JointKind::Revolute;
        let (rate, coordinate) = if rotary {
            let relative = frame_a.inverse() * frame_b;
            (
                (b.angvel() - a.angvel()).dot(axis),
                wrap(2.0 * relative.x.atan2(relative.w)),
            )
        } else {
            let anchor_a = pose_a.translation + pose_a.rotation * entry.spec.frame_a.0;
            let anchor_b = pose_b.translation + pose_b.rotation * entry.spec.frame_b.0;
            (
                (b.linvel() - a.linvel()).dot(axis),
                (anchor_b - anchor_a).dot(axis),
            )
        };
        Some(Reading {
            bodies: [id_a.handle(), id_b.handle()],
            axis,
            rate,
            coordinate,
            rotary,
        })
    }

    fn resolve_coupling(&mut self, key: u64, dt: f32, ahead: bool) {
        let (kind, keys, ratio) = {
            let Some(entry) = self.couplings.get(&key) else {
                return;
            };
            (entry.kind, entry.joints, entry.ratio)
        };
        // Un joint rompu ou disparu rompt le couplage avec lui.
        let (Some(first), Some(second)) = (self.reading(keys[0]), self.reading(keys[1])) else {
            if let Some(entry) = self.couplings.get_mut(&key) {
                entry.report.broken = true;
            }
            return;
        };
        // L'écart de position : nul à la première lecture — le couplage tient ce qu'il trouve —, puis accru de ce que la
        // combinaison des deux pas, chaque angle ramené au plus court, a laissé. Avant le pas, rien ne bouge encore.
        let mut drift = 0.0;
        if !ahead {
            let raw = [first.coordinate, second.coordinate];
            let Some(entry) = self.couplings.get_mut(&key) else {
                return;
            };
            if let Some(last) = entry.last {
                let mut step = [0.0f32; 2];
                for (rank, reading) in [&first, &second].into_iter().enumerate() {
                    let delta = raw[rank] - last[rank];
                    step[rank] = if reading.rotary { wrap(delta) } else { delta };
                }
                drift = entry.report.position_error + combination(kind, ratio, step);
            }
            entry.last = Some(raw);
        }

        // L'écart de vitesse, et les lignes de la contrainte (ADR-188 D2).
        let (speed, rows) = match kind {
            CouplingKind::Gear => (
                second.rate + ratio * first.rate,
                [
                    rotation_row(second.bodies[1], second.axis),
                    rotation_row(second.bodies[0], -second.axis),
                    rotation_row(first.bodies[1], first.axis * ratio),
                    rotation_row(first.bodies[0], -first.axis * ratio),
                ],
            ),
            CouplingKind::Rack => (
                second.rate - ratio * first.rate,
                [
                    translation_row(second.bodies[1], second.axis),
                    translation_row(second.bodies[0], -second.axis),
                    rotation_row(first.bodies[1], -first.axis * ratio),
                    rotation_row(first.bodies[0], first.axis * ratio),
                ],
            ),
        };
        // La correction de dérive se pose là où la vitesse sert à intégrer la position : avant le pas. Après lui, elle serait
        // défaite par l'anticipation du pas suivant.
        let bias = if ahead {
            let stored = self
                .couplings
                .get(&key)
                .map_or(0.0, |entry| entry.report.position_error);
            (BAUMGARTE * stored / dt).clamp(-MAX_BIAS, MAX_BIAS)
        } else {
            0.0
        };
        if !ahead {
            let Some(entry) = self.couplings.get_mut(&key) else {
                return;
            };
            let report = &mut entry.report;
            report.velocity_error = speed;
            report.position_error = drift;
            report.broken = false;
        }
        // Un corps partagé par les deux joints ne compte qu'une fois : les lignes se somment par corps.
        let mut merged: Vec<Row> = Vec::with_capacity(4);
        for row in rows {
            match merged.iter_mut().find(|known| known.body == row.body) {
                Some(known) => {
                    known.linear += row.linear;
                    known.angular += row.angular;
                }
                None => merged.push(row),
            }
        }
        let mut stiffness = 0.0f32;
        let mut awake = false;
        let mut predicted = 0.0f32;
        for row in &merged {
            let Some(body) = self.inner.bodies.get(row.body) else {
                continue;
            };
            if !body.is_dynamic() {
                continue;
            }
            awake |= !body.is_sleeping();
            let props = body.mass_properties();
            stiffness += row.linear.dot(props.effective_inv_mass * row.linear)
                + row
                    .angular
                    .dot(props.effective_world_inv_inertia.mul_vec(row.angular));
            if ahead {
                // Ce que `rapier` ajoutera à ce corps au début de son pas : ses forces, ses couples et la pesanteur.
                let gained_linear = props.effective_inv_mass * body.user_force() * dt
                    + self.inner.gravity * (body.gravity_scale() * dt);
                let gained_angular = props
                    .effective_world_inv_inertia
                    .mul_vec(body.user_torque())
                    * dt;
                predicted += row.linear.dot(gained_linear) + row.angular.dot(gained_angular);
            }
        }
        let error = speed + predicted + bias;
        if error.abs() <= EPSILON || !awake || stiffness <= f32::EPSILON {
            return;
        }
        let lambda = -error / stiffness;
        for row in &merged {
            if let Some(body) = self.inner.bodies.get_mut(row.body) {
                if body.is_dynamic() {
                    body.apply_impulse(row.linear * lambda, true);
                    body.apply_torque_impulse(row.angular * lambda, true);
                }
            }
        }
    }
}

fn rotation_row(body: RigidBodyHandle, axis: Vec3) -> Row {
    Row {
        body,
        linear: Vec3::ZERO,
        angular: axis,
    }
}

fn translation_row(body: RigidBodyHandle, axis: Vec3) -> Row {
    Row {
        body,
        linear: axis,
        angular: Vec3::ZERO,
    }
}

/// La combinaison des deux coordonnées qu'un couplage tient constante : `b + r·a` pour un engrenage, `b − r·a` pour une
/// crémaillère. Linéaire : elle vaut aussi pour leurs pas.
fn combination(kind: CouplingKind, ratio: f32, coordinates: [f32; 2]) -> f32 {
    match kind {
        CouplingKind::Gear => coordinates[1] + ratio * coordinates[0],
        CouplingKind::Rack => coordinates[1] - ratio * coordinates[0],
    }
}

/// Ramène un angle dans ]−π, π].
fn wrap(angle: f32) -> f32 {
    let turns = (angle / core::f32::consts::TAU).round();
    angle - turns * core::f32::consts::TAU
}
