//! Les couplages d'une assembly (C-34, ADR-188 D1, D2, ADR-203) : un engrenage lie deux rotations, une crémaillère une
//! rotation et une translation, par un rapport de vitesses.
//!
//! `rapier` n'a pas de joint de ce genre. Avant chaque pas, le couplage lui donne une **ligne de contrainte** de plus :
//! l'écart de vitesse `C` de ses deux joints à leur rapport, porté par les deux, trois ou quatre corps de ces joints — un
//! corps partagé entre les deux joints compte une fois, ses lignes sommées —, et ces deux joints. Le solveur de
//! `rapier` (correctif P5 du paquet vendorisé, ADR-203) la résout à chaque sous-pas interne, juste après les joints et
//! avant les contacts, puis intègre les positions : une charge qui pèse sur l'un des corps — le moteur d'un joint, frein
//! ou ressort, ou le poids d'une pièce désaxée que les axes bloqués de son joint font tourner — passe aux autres dans le
//! pas même. La correction de dérive ramène, de `β` par sous-pas d'AXION et bornée, l'écart de position `e` que le
//! couplage garde entre les pas.
//!
//! L'ordre est celui de la création (C-16) ; aucune structure à parcours indéterminé.

use super::PhysicsWorld;
use crate::joint::{
    CouplingError, CouplingId, CouplingKind, CouplingReport, CouplingSpec, JointKind, MAX_COUPLINGS,
};
use ax_math::Vec3;
use ax_model::dm::handle::Handle;
use rapier3d::dynamics::{AxionCoupling, AxionCouplingRow};
use rapier3d::prelude::RigidBodyHandle;

/// Le rapport que le natif accepte, en valeur absolue : en deçà ou au-delà, aucun mécanisme ne se tient.
pub(crate) const RATIO_MIN: f32 = 1.0e-3;
/// Voir [`RATIO_MIN`].
pub(crate) const RATIO_MAX: f32 = 1.0e3;
/// La part de l'écart de position que chaque sous-pas ramène.
const BAUMGARTE: f32 = 0.2;
/// La plus grande vitesse corrective, en rad/s ou en blocs/s : une correction n'éjecte rien.
const MAX_BIAS: f32 = 2.0;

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
        self.refresh_chain_iterations();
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

    /// Avant le pas (ADR-188 D2, ADR-203) : chaque couplage donne au solveur de `rapier` sa ligne de contrainte — l'écart
    /// de vitesse de ses deux joints à leur rapport, réparti sur leurs corps — et la correction de dérive de l'écart de
    /// position qu'il garde. Le solveur la résout avec les joints, à chaque sous-pas interne, avant d'intégrer les
    /// positions : un frein, un ressort ou un poids sur la pièce menée passe à la menante dans le pas même.
    pub(super) fn couple_ahead(&mut self, dt: f32) {
        let mut couplings = core::mem::take(&mut self.inner.physics_pipeline.axion_couplings);
        couplings.clear();
        let keys: Vec<u64> = self.couplings.keys().copied().collect();
        for key in keys {
            if let Some(coupling) = self.coupling_constraint(key, dt) {
                couplings.push(coupling);
            }
        }
        self.inner.physics_pipeline.axion_couplings = couplings;
    }

    /// Après le pas (ADR-188 D2, ADR-203) : ce que chaque couplage a tenu — l'écart de vitesse laissé, l'écart de position
    /// accru de ce que la combinaison des deux pas a laissé, et la rupture d'un joint —, dans l'ordre de leur création.
    pub(super) fn resolve_couplings(&mut self) {
        let keys: Vec<u64> = self.couplings.keys().copied().collect();
        for key in keys {
            self.measure_coupling(key);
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

    /// Les deux lectures d'un couplage, ou `None` si un de ses joints est rompu ou disparu.
    fn readings(&self, key: u64) -> Option<(CouplingKind, f32, Reading, Reading)> {
        let entry = self.couplings.get(&key)?;
        let (kind, joints, ratio) = (entry.kind, entry.joints, entry.ratio);
        Some((
            kind,
            ratio,
            self.reading(joints[0])?,
            self.reading(joints[1])?,
        ))
    }

    /// La ligne de contrainte d'un couplage pour le prochain pas, ou `None` : joint rompu, ou aucun corps dynamique
    /// éveillé. Un corps endormi du couplage est réveillé dès qu'un autre l'est : le solveur tient un corps endormi pour
    /// fixe, et un couplage entre deux îles de `rapier` — l'une éveillée, l'autre non — bloquerait la première contre
    /// la seconde. Le corps réveillé prend le temps d'immobilité du plus actif des corps éveillés : il ne se rendort pas
    /// avant lui, et les deux îles se rendorment au même pas quand toutes deux sont immobiles — sans se réveiller l'une
    /// l'autre à tour de rôle.
    fn coupling_constraint(&mut self, key: u64, dt: f32) -> Option<AxionCoupling> {
        let (kind, ratio, first, second) = self.readings(key)?;
        let (_, rows) = constraint_rows(kind, ratio, &first, &second);
        // La correction de dérive se pose là où la vitesse sert à intégrer la position : dans le pas.
        let stored = self
            .couplings
            .get(&key)
            .map_or(0.0, |entry| entry.report.position_error);
        let bias = (BAUMGARTE * stored / dt).clamp(-MAX_BIAS, MAX_BIAS);
        // Un corps partagé par les deux joints y paraît deux fois : le solveur somme ses lignes, il compte une fois.
        let awake = rows.iter().any(|row| {
            self.inner
                .bodies
                .get(row.body)
                .is_some_and(|body| body.is_dynamic() && !body.is_sleeping())
        });
        if !awake {
            return None;
        }
        let clock = rows
            .iter()
            .filter_map(|row| self.inner.bodies.get(row.body))
            .filter(|body| body.is_dynamic() && !body.is_sleeping())
            .map(|body| body.activation().time_since_can_sleep)
            .fold(f32::INFINITY, f32::min);
        for row in &rows {
            if let Some(body) = self.inner.bodies.get_mut(row.body) {
                if body.is_dynamic() && body.is_sleeping() {
                    body.wake_up(true);
                    body.activation_mut().time_since_can_sleep = clock;
                }
            }
        }
        let joints = self.couplings.get(&key)?.joints;
        let mut coupling = AxionCoupling {
            bias,
            joints: joints.map(|joint| self.joints.get(&joint).and_then(|entry| entry.joint)),
            ..AxionCoupling::default()
        };
        for (slot, row) in coupling.rows.iter_mut().zip(&rows) {
            *slot = Some(AxionCouplingRow {
                body: row.body,
                linear: row.linear,
                angular: row.angular,
            });
        }
        Some(coupling)
    }

    /// Ce que le pas a laissé d'un couplage : l'écart de position, nul à la première lecture — le couplage tient ce qu'il
    /// trouve —, puis accru de ce que la combinaison des deux pas, chaque angle ramené au plus court, a laissé ; l'écart
    /// de vitesse ; la rupture d'un joint.
    fn measure_coupling(&mut self, key: u64) {
        let Some((kind, ratio, first, second)) = self.readings(key) else {
            if let Some(entry) = self.couplings.get_mut(&key) {
                entry.report.broken = true;
            }
            return;
        };
        let (speed, _) = constraint_rows(kind, ratio, &first, &second);
        let raw = [first.coordinate, second.coordinate];
        let Some(entry) = self.couplings.get_mut(&key) else {
            return;
        };
        let mut drift = 0.0;
        if let Some(last) = entry.last {
            let mut step = [0.0f32; 2];
            for (rank, reading) in [&first, &second].into_iter().enumerate() {
                let delta = raw[rank] - last[rank];
                step[rank] = if reading.rotary { wrap(delta) } else { delta };
            }
            drift = entry.report.position_error + combination(kind, ratio, step);
        }
        entry.last = Some(raw);
        entry.report.velocity_error = speed;
        entry.report.position_error = drift;
        entry.report.broken = false;
    }
}

/// L'écart de vitesse d'un couplage à son rapport, et les lignes de sa contrainte (ADR-188 D2).
fn constraint_rows(
    kind: CouplingKind,
    ratio: f32,
    first: &Reading,
    second: &Reading,
) -> (f32, [Row; 4]) {
    match kind {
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
