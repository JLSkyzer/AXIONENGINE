//! Les pattes d'un marcheur dans le pas (ADR-219 D2, D3, tranche 2, R-1108) : un soutien au pied, posé par rayon.
//!
//! Chaque patte est un point d'appui : en appui, son pied reste au point du sol où il s'est posé, et le corps qui la
//! porte y reçoit un soutien ressort-amortisseur relatif à la masse (R-1060) et une force tangentielle vers la vitesse
//! voulue, bornée par le cône de frottement du sol ; en vol, il suit l'arc de son allure vers le point que le placement a
//! choisi et qu'un rayon a admis. Les lois sont celles d'`ax_vehicle::legs` ; ce module lance les rayons, tient l'état et
//! pose les impulsions, `F · dt` au sous-pas, comme les roues.

use super::{PhysicsWorld, Vehicle};
use crate::body::BodyId;
use crate::world::state::{FootSnapshot, LegsSnapshot};
use ax_math::{Mat3, Quat, Vec3};
use ax_model::dm::handle::Handle;
use ax_model::dm::vehicle::{GaitDesc, LegsDesc, VehicleInput, MAX_GAITS, MAX_LEGS};
use ax_vehicle::balance;
use ax_vehicle::legs::{
    accept_foothold, advance_phase, chain_lengths, fit_stride, foot_target, hip_travel, leg_phase,
    match_phase, rotation_between, select_gait, solve_chain, stage, swing_origin, swing_point,
    ChainError, FootholdRefusal, LegStage, CHAIN_ITERATIONS, GAIT_SWITCH_TOLERANCE,
};
use rapier3d::prelude::{
    ActiveHooks, Collider, ColliderHandle, QueryFilter as RapierQueryFilter, QueryFilterFlags, Ray,
    RigidBodyHandle, RigidBodySet,
};

/// L'écart horizontal, en mètres, sous lequel un pied est chez lui : à son point neutre. Sans commande, quand tous les
/// pieds le sont, le cycle s'arrête et le marcheur se tient (D3).
const REST_TOLERANCE: f32 = 0.05;

/// Ce qu'un rayon de placement cherche sous `step_height` de descente, en mètres, avant de dire « du vide » plutôt que
/// « trop bas ».
const RAY_MARGIN: f32 = 0.5;

/// Où une patte est montée : son corps, et sa chaîne au repos, de la hanche au pied, au repère de ce corps.
#[derive(Debug, Clone, PartialEq)]
pub struct LegMount {
    /// Le rang du corps qui la porte, dans les corps de l'assembly.
    pub body: usize,
    /// La hanche, les articulations et le pied au repos : le modèle montre le marcheur posé (§6.5).
    pub joints: Vec<Vec3>,
    /// Le collider de chaque segment, à son rang parmi ceux du corps porteur (D6) : vide, aucun ; sinon un par segment,
    /// de la hanche au pied, `None` pour un segment sans collider. Une capsule d'axe Y, centrée sur le segment : le pas la
    /// pose sur la pose calculée de la patte. Sa masse est retirée : celle du marcheur est celle de la definition.
    pub colliders: Vec<Option<usize>>,
}

/// Des pattes refusées au montage.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LegsError {
    /// L'assembly n'est pas un véhicule.
    NotAVehicle,
    /// Le véhicule ne déclare pas de pattes.
    NoLegs,
    /// Pas une monture par patte déclarée.
    MountCount,
    /// Une monture désigne un corps hors de l'assembly.
    Body {
        /// Le rang de la patte.
        leg: usize,
    },
    /// Les colliders d'une patte : ni aucun ni un par segment, ou un rang hors des colliders de son corps.
    Collider {
        /// Le rang de la patte.
        leg: usize,
    },
    /// Une chaîne refusée.
    Chain {
        /// Le rang de la patte.
        leg: usize,
        /// Pourquoi.
        error: ChainError,
    },
}

/// Ce qu'une patte fait, au dernier sous-pas.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FootState {
    /// En appui (sinon en vol).
    pub stance: bool,
    /// En appui sur un sol : elle porte.
    pub on_ground: bool,
    /// Le pied, au repère local du monde.
    pub foot: Vec3,
    /// Le point où il se pose (en vol) ou s'est posé (en appui).
    pub target: Vec3,
    /// Le dernier pas refusé, et pourquoi, jusqu'au prochain pas admis du premier coup.
    pub refused: Option<FootholdRefusal>,
    /// La force de soutien, en newtons.
    pub load: f32,
}

/// Les pattes d'un marcheur, au dernier sous-pas.
#[derive(Debug, Clone, PartialEq)]
pub struct LegsTelemetry {
    /// L'allure en cours, à son rang dans la definition ; aucune sans allure déclarée.
    pub gait: Option<usize>,
    /// La phase du cycle, dans [0, 1).
    pub phase: f32,
    /// Le marcheur se tient : cycle arrêté, tous les pieds chez eux.
    pub resting: bool,
    /// L'équilibre a lâché : le marcheur est tombé (D4).
    pub fallen: bool,
    /// Chaque patte, dans l'ordre de la definition.
    pub feet: Vec<FootState>,
}

/// L'état des pattes d'un véhicule.
#[derive(Debug)]
pub(super) struct Walker {
    carriers: Vec<RigidBodyHandle>,
    /// La hanche, au repère de son corps.
    hips: Vec<Vec3>,
    /// La hauteur de la hanche au-dessus du pied, au repos : celle que le soutien tient.
    rest_heights: Vec<f32>,
    /// La longueur de chaque patte, tendue.
    reaches: Vec<f32>,
    gait: Option<usize>,
    phase: f32,
    resting: bool,
    feet: Vec<FootState>,
    /// Le point où chaque pied s'est levé.
    liftoff: Vec<Vec3>,
    /// Le pied se pose sur un sol (sinon dans le vide, `edge: walk`).
    landing: Vec<bool>,
    /// Le frottement sous chaque pied.
    friction: Vec<f32>,
    /// Le corps mobile (dynamique ou cinématique) qui porte chaque pied, et le pied dans son repère (D7) : le pied posé
    /// le suit. Aucun sur le monde fixe.
    ground: Vec<Option<RigidBodyHandle>>,
    ground_local: Vec<Vec3>,
    /// De même pour le point où chaque pied en vol se posera.
    target_ground: Vec<Option<RigidBodyHandle>>,
    target_local: Vec<Vec3>,
    /// Les longueurs des segments de chaque patte.
    lengths: Vec<Vec<f32>>,
    /// La chaîne au repos de chaque patte, au repère de son corps : le point de départ de la pose.
    joints: Vec<Vec<Vec3>>,
    /// Le rang du collider de chaque segment, s'il en a (D6).
    colliders: Vec<Vec<Option<usize>>>,
    /// L'équilibre a lâché (D4).
    fallen: bool,
    /// Ce que le sous-pas pose ensuite : chaque collider de segment, `(corps, rang, translation, rotation)` au repère de
    /// son corps, et le pied de chaque patte dont le dernier segment a un collider, `(corps, rang, pied)`.
    poses: Vec<(RigidBodyHandle, usize, Vec3, Quat)>,
    feet_contacts: Vec<(RigidBodyHandle, usize, Vec3)>,
    /// La direction horizontale d'un pas refusé : la vitesse voulue n'y avance plus tant que la commande y pousse.
    blocked: Option<Vec3>,
}

impl Walker {
    /// Translate ce qui est gardé en coordonnées locales du monde (rebasage, ADR-207 D2).
    pub(super) fn shift(&mut self, shift: Vec3) {
        for foot in &mut self.feet {
            foot.foot += shift;
            foot.target += shift;
        }
        for point in &mut self.liftoff {
            *point += shift;
        }
    }

    /// Passe aux corps d'un autre monde (ADR-207 D1) ; un sol qui n'a pas suivi est oublié.
    pub(super) fn remap(&mut self, map: &dyn Fn(RigidBodyHandle) -> Option<RigidBodyHandle>) {
        for carrier in &mut self.carriers {
            if let Some(mapped) = map(*carrier) {
                *carrier = mapped;
            }
        }
        for ground in self.ground.iter_mut().chain(&mut self.target_ground) {
            *ground = ground.and_then(map);
        }
        self.poses.clear();
        self.feet_contacts.clear();
    }

    /// L'état des pattes (ADR-219 D8), les points au repère de leur corps porteur.
    pub(super) fn snapshot(&self, bodies: &RigidBodySet) -> LegsSnapshot {
        let local = |leg: usize, point: Vec3| {
            bodies
                .get(self.carriers[leg])
                .map_or(point, |body| to_frame(body, point))
        };
        LegsSnapshot {
            gait: self.gait.and_then(|rank| u8::try_from(rank).ok()),
            phase: self.phase,
            resting: self.resting,
            fallen: self.fallen,
            blocked: self.blocked,
            feet: self
                .feet
                .iter()
                .enumerate()
                .map(|(leg, foot)| FootSnapshot {
                    stance: foot.stance,
                    on_ground: foot.on_ground,
                    landing: self.landing[leg],
                    refused: foot.refused,
                    foot: local(leg, foot.foot),
                    target: local(leg, foot.target),
                    liftoff: local(leg, self.liftoff[leg]),
                    friction: self.friction[leg],
                })
                .collect(),
        }
    }

    /// Rend aux pattes un état (ADR-219 D8), aux poses de leurs corps porteurs. Le corps mobile sous un pied n'est pas
    /// dans l'état : le pied posé reste au point du monde où l'état le met, jusqu'à son prochain appui.
    pub(super) fn restore(&mut self, saved: &LegsSnapshot, bodies: &RigidBodySet) {
        self.gait = saved.gait.map(usize::from);
        self.phase = saved.phase;
        self.resting = saved.resting;
        self.fallen = saved.fallen;
        self.blocked = saved.blocked;
        for (leg, foot) in saved.feet.iter().enumerate() {
            let world = |point: Vec3| {
                bodies
                    .get(self.carriers[leg])
                    .map_or(point, |body| from_frame(body, point))
            };
            self.feet[leg] = FootState {
                stance: foot.stance,
                on_ground: foot.on_ground,
                foot: world(foot.foot),
                target: world(foot.target),
                refused: foot.refused,
                load: 0.0,
            };
            self.liftoff[leg] = world(foot.liftoff);
            self.landing[leg] = foot.landing;
            self.friction[leg] = foot.friction;
            self.ground[leg] = None;
            self.target_ground[leg] = None;
        }
        self.poses.clear();
        self.feet_contacts.clear();
    }

    /// Le marcheur a un pas en cours : il doit rester éveillé.
    pub(super) fn busy(&self) -> bool {
        !self.resting
    }
}

/// Un état de pattes va au marcheur : les deux absents, ou autant de pattes, et une allure qu'il déclare.
pub(super) fn fits(walker: Option<&Walker>, saved: Option<&LegsSnapshot>) -> bool {
    match (walker, saved) {
        (None, None) => true,
        (Some(walker), Some(saved)) => saved.feet.len() == walker.feet.len(),
        _ => false,
    }
}

/// La patte se tend au plus de 2 % au-delà de sa longueur avant de lâcher son appui.
const REACH_SLACK: f32 = 1.02;

/// Un point du monde au repère d'un corps.
fn to_frame(body: &rapier3d::prelude::RigidBody, point: Vec3) -> Vec3 {
    let pose = body.position();
    pose.rotation.inverse() * (point - pose.translation)
}

/// Un point au repère d'un corps, dans le monde.
fn from_frame(body: &rapier3d::prelude::RigidBody, local: Vec3) -> Vec3 {
    let pose = body.position();
    pose.translation + pose.rotation * local
}

/// Le rayon de la semelle d'un pied, en mètres : le moment de pivot qu'un pied posé tient vaut au plus le frottement fois
/// sa charge fois ce rayon. Choix de la tranche 4 d'ADR-219, faute de semelle déclarée.
const FOOT_GRIP_RADIUS: f32 = 0.1;

/// Le tenseur d'inertie d'un corps au repère du monde (nul pour un corps sans inertie).
fn world_inertia(body: &rapier3d::prelude::RigidBody) -> Mat3 {
    let inverse = body.mass_properties().effective_world_inv_inertia;
    let inverse = Mat3::from_cols(
        Vec3::new(inverse.m11, inverse.m12, inverse.m13),
        Vec3::new(inverse.m12, inverse.m22, inverse.m23),
        Vec3::new(inverse.m13, inverse.m23, inverse.m33),
    );
    if inverse.determinant() == 0.0 {
        Mat3::ZERO
    } else {
        inverse.inverse()
    }
}

/// `v` privé de sa part le long de `up`.
fn horizontal(v: Vec3, up: Vec3) -> Vec3 {
    v - up * v.dot(up)
}

/// La plus grande vitesse des allures, 0 sans allure.
fn top_speed(gaits: &[GaitDesc]) -> f32 {
    gaits.iter().map(|g| g.max_speed).fold(0.0, f32::max)
}

impl PhysicsWorld {
    /// Monte les pattes d'un véhicule qui les déclare (ADR-219 D1), une monture par patte, dans l'ordre de la
    /// definition. Les pieds partent en appui, au point de leur chaîne au repos, et cherchent le sol au premier sous-pas.
    ///
    /// # Errors
    ///
    /// [`LegsError`], en nommant la patte fautive.
    pub fn attach_legs(
        &mut self,
        assembly: Handle,
        bodies: &[BodyId],
        mounts: &[LegMount],
    ) -> Result<(), LegsError> {
        let index = self
            .vehicles
            .iter()
            .position(|v| v.assembly == assembly)
            .ok_or(LegsError::NotAVehicle)?;
        let desc = self.vehicles[index]
            .desc
            .legs
            .as_ref()
            .ok_or(LegsError::NoLegs)?;
        if desc.legs.len() != mounts.len() {
            return Err(LegsError::MountCount);
        }
        let mut carriers = Vec::with_capacity(mounts.len());
        let mut feet = Vec::with_capacity(mounts.len());
        let mut rest_heights = Vec::with_capacity(mounts.len());
        let mut reaches = Vec::with_capacity(mounts.len());
        let mut all_lengths = Vec::with_capacity(mounts.len());
        for (leg, mount) in mounts.iter().enumerate() {
            let carrier = bodies
                .get(mount.body)
                .ok_or(LegsError::Body { leg })?
                .handle();
            let lengths =
                chain_lengths(&mount.joints).map_err(|error| LegsError::Chain { leg, error })?;
            let ranks = self
                .inner
                .bodies
                .get(carrier)
                .map_or(0, |body| body.colliders().len());
            if !(mount.colliders.is_empty() || mount.colliders.len() == lengths.len())
                || mount.colliders.iter().flatten().any(|&rank| rank >= ranks)
            {
                return Err(LegsError::Collider { leg });
            }
            all_lengths.push(lengths.clone());
            let hip = mount.joints[0];
            let foot_local = mount.joints[mount.joints.len() - 1];
            let foot = self.inner.bodies.get(carrier).map_or(foot_local, |body| {
                let pose = body.position();
                pose.translation + pose.rotation * foot_local
            });
            carriers.push(carrier);
            rest_heights.push(hip.y - foot_local.y);
            reaches.push(lengths.iter().sum());
            feet.push(FootState {
                stance: true,
                on_ground: false,
                foot,
                target: foot,
                refused: None,
                load: 0.0,
            });
        }
        let count = mounts.len();
        // D6 : les colliders des pattes ne pèsent rien ; le pied ne porte pas par le sien (crochet de contact). La masse
        // du corps reste celle qu'il avait, la definition l'ayant répartie sur tous ses colliders : les autres la reprennent.
        let mut touched: Vec<(RigidBodyHandle, f32)> = Vec::new();
        for (mount, carrier) in mounts.iter().zip(&carriers) {
            let Some(handles) = self
                .inner
                .bodies
                .get(*carrier)
                .map(|b| b.colliders().to_vec())
            else {
                continue;
            };
            for (segment, rank) in mount.colliders.iter().enumerate() {
                let Some(rank) = rank else { continue };
                if let Some(collider) = self.inner.colliders.get_mut(handles[*rank]) {
                    collider.set_density(0.0);
                    if segment + 1 == mount.colliders.len() {
                        collider.set_active_hooks(
                            collider.active_hooks() | ActiveHooks::MODIFY_SOLVER_CONTACTS,
                        );
                    }
                }
            }
            if !mount.colliders.is_empty() && !touched.iter().any(|(handle, _)| handle == carrier) {
                let mass = self.inner.bodies.get(*carrier).map_or(0.0, |b| b.mass());
                touched.push((*carrier, mass));
            }
        }
        for &(carrier, before) in &touched {
            let after = match self.inner.bodies.get_mut(carrier) {
                Some(body) => {
                    body.recompute_mass_properties_from_colliders(&self.inner.colliders);
                    body.mass()
                }
                None => continue,
            };
            if after > 0.0 && before > 0.0 && after != before {
                self.scale_density(BodyId::from_handle(carrier), before / after);
            }
        }
        self.vehicles[index].walker = Some(Walker {
            carriers,
            hips: mounts.iter().map(|m| m.joints[0]).collect(),
            rest_heights,
            reaches,
            gait: None,
            phase: 0.0,
            // Posé, il se tient : ses pieds cherchent le sol sans faire de pas.
            resting: true,
            liftoff: feet.iter().map(|f| f.foot).collect(),
            feet,
            landing: vec![false; count],
            friction: vec![1.0; count],
            ground: vec![None; count],
            ground_local: vec![Vec3::ZERO; count],
            target_ground: vec![None; count],
            target_local: vec![Vec3::ZERO; count],
            lengths: all_lengths,
            joints: mounts.iter().map(|m| m.joints.clone()).collect(),
            colliders: mounts.iter().map(|m| m.colliders.clone()).collect(),
            fallen: false,
            poses: Vec::new(),
            feet_contacts: Vec::new(),
            blocked: None,
        });
        Ok(())
    }

    /// Les pattes d'un véhicule, ou `None` s'il n'en a pas de montées.
    #[must_use]
    pub fn vehicle_legs(&self, assembly: Handle) -> Option<LegsTelemetry> {
        let walker = self
            .vehicles
            .iter()
            .find(|v| v.assembly == assembly)?
            .walker
            .as_ref()?;
        Some(LegsTelemetry {
            gait: walker.gait,
            phase: walker.phase,
            resting: walker.resting,
            fallen: walker.fallen,
            feet: walker.feet.clone(),
        })
    }

    /// La pose de chaque patte des marcheurs éveillés (ADR-219 D5), pour le rendu : la chaîne posée par la cinématique
    /// inverse, de la hanche au pied, au repère du corps porteur.
    #[must_use]
    pub fn leg_reports(&self) -> Vec<ax_model::dm::vehicle::LegReport> {
        let mut reports = Vec::new();
        for vehicle in &self.vehicles {
            let (Some(walker), Some(desc)) = (&vehicle.walker, &vehicle.desc.legs) else {
                continue;
            };
            if self.vehicle_asleep(vehicle) {
                continue;
            }
            for (leg, foot) in walker.feet.iter().enumerate() {
                let Some(body) = self.inner.bodies.get(walker.carriers[leg]) else {
                    continue;
                };
                let mut joints = walker.joints[leg].clone();
                let target = to_frame(body, foot.foot);
                let bend = Vec3::from_array(desc.legs[leg].bend);
                if solve_chain(
                    &mut joints,
                    &walker.lengths[leg],
                    target,
                    bend,
                    CHAIN_ITERATIONS,
                )
                .is_err()
                {
                    continue;
                }
                let mut points = [[0.0f32; 3]; ax_model::dm::vehicle::MAX_LEG_SEGMENTS + 1];
                for (point, joint) in points.iter_mut().zip(&joints) {
                    *point = joint.to_array();
                }
                reports.push(ax_model::dm::vehicle::LegReport {
                    handle: vehicle.assembly,
                    index: u16::try_from(leg).unwrap_or(u16::MAX),
                    flags: u8::from(foot.stance) | u8::from(foot.on_ground) << 1,
                    count: u8::try_from(joints.len()).unwrap_or(u8::MAX),
                    joints: points,
                });
            }
        }
        reports
    }

    /// Le frottement du sol au point touché, mouillé compris, et son corps s'il n'est pas fixe (D7).
    fn foot_ground(
        &self,
        collider: ColliderHandle,
        point: Vec3,
        wet: f64,
    ) -> (f32, Option<RigidBodyHandle>) {
        let material = self
            .cell_materials
            .get(&collider)
            .zip(self.inner.colliders.get(collider))
            .map(|(cells, field)| cells.at(point - field.translation()))
            .or_else(|| self.collider_materials.get(&collider).copied());
        let damp = 1.0 - wet as f32 * (1.0 - material.map_or(1.0, |m| m.wet).min(1.0));
        let friction = material.map_or(1.0, |m| m.friction) * damp;
        let ground = self
            .inner
            .colliders
            .get(collider)
            .and_then(Collider::parent)
            .filter(|parent| {
                self.inner
                    .bodies
                    .get(*parent)
                    .is_some_and(|b| !b.is_fixed())
            });
        (friction, ground)
    }

    /// Le sous-pas des pattes d'un véhicule (ADR-219 D2, D3) : la phase, chaque patte, puis les impulsions de soutien.
    #[allow(clippy::too_many_lines)]
    pub(super) fn step_legs(&self, vehicle: &mut Vehicle, input: &VehicleInput, dt: f32) {
        let Some(mut walker) = vehicle.walker.take() else {
            return;
        };
        let Some(desc) = vehicle.desc.legs.clone() else {
            vehicle.walker = Some(walker);
            return;
        };
        self.walk(vehicle, &mut walker, &desc, input, dt);
        vehicle.walker = Some(walker);
    }

    #[allow(clippy::too_many_lines)]
    fn walk(
        &self,
        vehicle: &mut Vehicle,
        walker: &mut Walker,
        desc: &LegsDesc,
        input: &VehicleInput,
        dt: f32,
    ) {
        let Some(root) = vehicle
            .bodies
            .first()
            .and_then(|handle| self.inner.bodies.get(*handle))
        else {
            return;
        };
        let gravity = self.inner.gravity;
        let g = gravity.length();
        let up = if g > 0.0 { -gravity / g } else { Vec3::Y };
        let rotation = root.position().rotation;
        let forward = horizontal(rotation * Vec3::NEG_Z, up).normalize_or_zero();
        let right = horizontal(rotation * Vec3::X, up).normalize_or_zero();
        let com = root.mass_properties().world_com;

        // D3 : avant et virage, du conducteur ; sans lui, rien.
        let (command, turn) = if vehicle.driver {
            (
                (input.throttle - input.brake).clamp(-1.0, 1.0),
                input.steer.clamp(-1.0, 1.0),
            )
        } else {
            (0.0, 0.0)
        };
        let mut wanted = forward * (command * top_speed(&desc.gaits));
        // Q3 : un pas refusé arrête la marche dans son sens tant que la commande y pousse.
        if let Some(dir) = walker.blocked {
            let along = wanted.dot(dir);
            if along > 0.0 {
                wanted -= dir * along;
            } else if along < 0.0 {
                walker.blocked = None;
            }
        }
        let spin = up * (-turn * desc.max_turn_rate);
        let commanded = wanted != Vec3::ZERO || spin != Vec3::ZERO;

        // L'allure, à la vitesse voulue, et la phase.
        let gaits = &desc.gaits[..desc.gaits.len().min(MAX_GAITS)];
        let mut speeds = [0.0f32; MAX_GAITS];
        for (speed, gait) in speeds.iter_mut().zip(gaits) {
            *speed = gait.max_speed;
        }
        let before = walker.gait;
        // Tranche 5 : l'allure se choisit à la vitesse voulue, mais ne redescend que quand le corps a aussi ralenti. À la
        // vitesse voulue seule, un arrêt depuis le trot passait aussitôt au pas, le corps encore à 2,3 m/s : un pied posé
        // du trot gardait un quart d'appui de pas de plus, et sortait de portée (film du 2026-12-17, pied lâché à 0,64 m).
        // La vitesse du corps ne fait pas monter d'allure : au pas, elle passe la vitesse voulue par à-coups.
        let body_speed = horizontal(root.linvel(), up).length();
        walker.gait = (!gaits.is_empty()).then(|| {
            let wanted_gait = select_gait(&speeds[..gaits.len()], walker.gait, wanted.length());
            match walker.gait {
                Some(current) if gaits[wanted_gait].max_speed < gaits[current].max_speed => {
                    select_gait(
                        &speeds[..gaits.len()],
                        walker.gait,
                        wanted.length().max(body_speed),
                    )
                }
                _ => wanted_gait,
            }
        });
        let legs = walker.feet.len().min(MAX_LEGS);

        // D3 : sans commande, le cycle s'arrête quand tous les pieds sont posés chez eux. Un pied chez lui ne refait pas
        // de pas (tranche 5) : celui qui se levait, sa cible chez lui, se reposait au sous-pas suivant, sautant de sa
        // levée à sa cible.
        let neutral_of = |leg: usize, hip_ground: Vec3| {
            let stance = desc.legs[leg].stance;
            hip_ground + right * stance[0] - forward * stance[1]
        };
        let home: Vec<bool> = (0..walker.feet.len())
            .map(|leg| {
                let Some(body) = self.inner.bodies.get(walker.carriers[leg]) else {
                    return true;
                };
                let pose = body.position();
                let hip = pose.translation + pose.rotation * walker.hips[leg];
                let neutral = neutral_of(leg, hip - up * walker.rest_heights[leg]);
                let foot = &walker.feet[leg];
                foot.stance
                    && (foot.on_ground || walker.landing[leg])
                    && horizontal(foot.foot - neutral, up).length() <= REST_TOLERANCE
            })
            .collect();
        // Tranche 5 : le cycle reprend, au départ comme au changement d'allure, à la phase de l'allure où les pattes sont
        // le plus près de ce qu'elles font (`match_phase`). Posé, un pied sous sa hanche est au milieu de son appui. Un
        // changement d'allure dont l'écart dépasse `GAIT_SWITCH_TOLERANCE` attend : l'allure d'avant tient.
        if let (Some(rank), false) = (walker.gait, walker.resting && !commanded) {
            let next = gaits[rank];
            let current: Option<Vec<LegStage>> = if walker.resting {
                Some(vec![LegStage::Stance { progress: 0.5 }; legs])
            } else {
                before.filter(|&b| b != rank).map(|b| {
                    let old = gaits[b];
                    (0..legs)
                        .map(|leg| {
                            let was = stage(leg_phase(walker.phase, old.phase[leg]), old.duty);
                            match (walker.feet[leg].stance, was) {
                                (true, LegStage::Stance { .. })
                                | (false, LegStage::Swing { .. }) => was,
                                (true, LegStage::Swing { .. }) => {
                                    LegStage::Stance { progress: 0.5 }
                                }
                                (false, LegStage::Stance { .. }) => {
                                    LegStage::Swing { progress: 0.5 }
                                }
                            }
                        })
                        .collect()
                })
            };
            if let Some(current) = current {
                let (phase, cost) = match_phase(&next.phase[..legs], next.duty, &current);
                if walker.resting || cost <= GAIT_SWITCH_TOLERANCE {
                    walker.phase = phase;
                    // Un pied en vol qui le reste garde sa place : son point de levée suit le nouvel avancement.
                    for leg in 0..legs {
                        let foot = walker.feet[leg];
                        if let (false, LegStage::Swing { progress }) = (
                            foot.stance,
                            stage(leg_phase(phase, next.phase[leg]), next.duty),
                        ) {
                            walker.liftoff[leg] =
                                swing_origin(foot.foot, foot.target, progress, next.lift, up);
                        }
                    }
                } else {
                    walker.gait = before;
                }
            }
        }
        let gait = walker.gait.map(|rank| gaits[rank]);
        if commanded {
            walker.resting = false;
        } else if !walker.resting {
            walker.resting = home.iter().all(|&h| h);
        }
        if let (Some(gait), false) = (gait, walker.resting) {
            walker.phase = advance_phase(walker.phase, dt, gait.period);
        }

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
        let wet = vehicle.wet;

        // Chaque patte : son étape, ses transitions, son pied.
        for (leg, &at_home) in home.iter().enumerate() {
            let Some(body) = self.inner.bodies.get(walker.carriers[leg]) else {
                continue;
            };
            let spec = &desc.legs[leg];
            let pose = body.position();
            let hip = pose.translation + pose.rotation * walker.hips[leg];
            let hip_ground = hip - up * walker.rest_heights[leg];
            let neutral = neutral_of(leg, hip_ground) - hip_ground;
            // D7 : un pied posé sur un corps mobile, et le point où se pose un pied en vol, suivent ce corps.
            if let Some(frame) = walker.ground[leg] {
                match self.inner.bodies.get(frame) {
                    Some(ground) if walker.feet[leg].stance && walker.feet[leg].on_ground => {
                        walker.feet[leg].foot = from_frame(ground, walker.ground_local[leg]);
                    }
                    Some(_) => {}
                    None => walker.ground[leg] = None,
                }
            }
            if let Some(frame) = walker.target_ground[leg] {
                match self.inner.bodies.get(frame) {
                    Some(ground) => {
                        walker.feet[leg].target = from_frame(ground, walker.target_local[leg]);
                    }
                    None => walker.target_ground[leg] = None,
                }
            }
            let phase_stance = match (gait, walker.resting) {
                (Some(gait), false) => {
                    match stage(leg_phase(walker.phase, gait.phase[leg]), gait.duty) {
                        LegStage::Stance { .. } => true,
                        LegStage::Swing { .. } => false,
                    }
                }
                _ => true,
            };
            let in_stance = phase_stance || (!commanded && at_home);
            // D2 : le placement, relatif au sol sous la hanche, quand il reste `1 − flown` du vol. Il vaut pour la hanche
            // au moment où le pied se pose, et à sa vitesse d'alors : pendant le vol, elle va vers la vitesse voulue, à
            // l'accélération que le frottement du sol permet. Le pied doit ensuite rester à portée de toute la foulée de
            // l'appui (tranche 5 : posé trop en arrière pour accélérer, ou trop en avant pour freiner, il sortait de
            // portée avant la levée et sautait sous la hanche).
            let velocity = horizontal(body.velocity_at_point(hip), up);
            let desired = horizontal(wanted + spin.cross(hip - com), up);
            let accel = walker.friction[leg].max(0.0) * g;
            let rest = walker.rest_heights[leg];
            let reach = walker.reaches[leg];
            // La portée horizontale de la patte, la hanche à `height` au-dessus du pied (au moins sa hauteur de repos).
            let radius_at = |height: f32| {
                let height = height.max(rest);
                (reach * reach - height * height).max(0.0).sqrt()
            };
            let plan = |gait: GaitDesc, flown: f32, radius: f32| {
                let stance_time = gait.duty * gait.period;
                let (advance, landing_velocity) = hip_travel(
                    velocity,
                    desired,
                    accel,
                    (1.0 - flown) * (1.0 - gait.duty) * gait.period,
                );
                let (stride, _) = hip_travel(landing_velocity, desired, accel, stance_time);
                let offset = fit_stride(
                    foot_target(neutral, landing_velocity, desired, stance_time, rest, g),
                    stride,
                    radius,
                );
                (advance, stride, advance + offset)
            };
            // Un point d'appui à `offset` du sol sous la hanche, cherché par un rayon, et son verdict (Q3).
            let probe = |offset: Vec3| {
                let origin = hip_ground + offset + up * spec.step_height;
                let length = 2.0 * spec.step_height + RAY_MARGIN;
                let hit = pipeline.cast_ray_and_get_normal(&Ray::new(origin, -up), length, true);
                let found = hit.map(|(collider, hit)| {
                    // Un rayon né dans un solide : un mur plus haut que le pas.
                    let point = origin - up * hit.time_of_impact;
                    let normal = if hit.time_of_impact > 0.0 && hit.normal.length_squared() > 0.5 {
                        hit.normal
                    } else {
                        Vec3::ZERO
                    };
                    (collider, point, normal)
                });
                let (friction, ground) = found.map_or((1.0, None), |(collider, point, _)| {
                    self.foot_ground(collider, point, wet)
                });
                let verdict = match found {
                    Some((_, _, normal)) if normal == Vec3::ZERO => Err(FootholdRefusal::TooHigh),
                    Some((_, point, normal)) => accept_foothold(
                        hip_ground,
                        Some((point, normal)),
                        up,
                        spec.step_height,
                        friction,
                    ),
                    None => Err(FootholdRefusal::NoGround),
                };
                (
                    found.map(|(_, point, _)| (point, friction, ground)),
                    verdict,
                )
            };
            let was_stance = walker.feet[leg].stance;
            if let (true, false, Some(gait)) = (was_stance, in_stance, gait) {
                // Lever : le placement (D2), admis par un rayon, sinon un pas plus court, sinon le même point. Le vol qui
                // reste : tout le vol d'un pas, moins ce qu'une reprise du cycle (départ, changement d'allure) en a déjà
                // passé.
                let flown = match stage(leg_phase(walker.phase, gait.phase[leg]), gait.duty) {
                    LegStage::Swing { progress } => progress,
                    LegStage::Stance { .. } => 0.0,
                };
                let (_, _, planned) = plan(gait, flown, radius_at(rest));
                let foot = walker.feet[leg].foot;
                walker.liftoff[leg] = foot;
                let mut first: Option<FootholdRefusal> = None;
                let mut chosen = None;
                for (attempt, offset) in [planned, neutral + (planned - neutral) * 0.5, neutral]
                    .into_iter()
                    .enumerate()
                {
                    let (found, verdict) = probe(offset);
                    match verdict {
                        Ok(()) => {
                            if found.is_some() {
                                chosen = found;
                            }
                            if attempt == 0 {
                                walker.feet[leg].refused = None;
                            }
                            break;
                        }
                        Err(refusal) => {
                            if first.is_none() {
                                first = Some(refusal);
                            }
                            if attempt == 0
                                && desc.edge_walk
                                && matches!(
                                    refusal,
                                    FootholdRefusal::NoGround | FootholdRefusal::TooLow
                                )
                            {
                                // `edge: walk` : le pas est fait, dans le vide.
                                walker.feet[leg].target = hip_ground + offset;
                                walker.target_ground[leg] = None;
                                walker.landing[leg] = false;
                                walker.feet[leg].refused = Some(refusal);
                                chosen = None;
                                first = None;
                                break;
                            }
                        }
                    }
                }
                if let Some(refusal) = first {
                    walker.feet[leg].refused = Some(refusal);
                    let step = horizontal(planned - neutral, up);
                    let dir = horizontal(wanted, up).normalize_or_zero();
                    if dir != Vec3::ZERO && step.dot(dir) > 0.0 {
                        walker.blocked = Some(dir);
                    }
                }
                match chosen {
                    Some((point, friction, ground)) => {
                        walker.feet[leg].target = point;
                        walker.landing[leg] = true;
                        walker.friction[leg] = friction;
                        walker.target_ground[leg] = ground;
                        walker.target_local[leg] = ground
                            .and_then(|handle| self.inner.bodies.get(handle))
                            .map_or(point, |body| to_frame(body, point));
                    }
                    None if first.is_some() => {
                        // Aucun appui autour : le pied se repose où il était.
                        walker.feet[leg].target = foot;
                        walker.landing[leg] = walker.feet[leg].on_ground;
                        walker.target_ground[leg] = walker.ground[leg];
                        walker.target_local[leg] = walker.ground_local[leg];
                    }
                    None => {}
                }
                // Un vol qui commence en cours (reprise du cycle) part d'où est le pied.
                walker.liftoff[leg] =
                    swing_origin(foot, walker.feet[leg].target, flown, gait.lift, up);
                walker.feet[leg].stance = false;
                walker.feet[leg].on_ground = false;
            } else if !was_stance && in_stance {
                // Poser.
                let foot = &mut walker.feet[leg];
                foot.stance = true;
                foot.foot = foot.target;
                foot.on_ground = walker.landing[leg];
                walker.ground[leg] = walker.target_ground[leg];
                walker.ground_local[leg] = walker.target_local[leg];
            }
            if let (false, true, Some(gait)) = (walker.feet[leg].stance, walker.landing[leg], gait)
            {
                // En vol, la commande a pu changer depuis la levée (tranche 5 : un trot ralenti au pas en plein vol
                // posait le pied hors de portée, et la patte le lâchait aussitôt). Si la cible, vue de la hanche à la
                // pose, ne tient plus la foulée qui suit à `REST_TOLERANCE` près, le placement se refait, et remplace la
                // cible s'il est admis du premier coup. Hors de ce cas, la cible ne bouge pas : refaire le placement à
                // chaque sous-pas faisait rebondir le corps (mesuré : la hanche à 0,96 m du pied pour 0,7). Le point de
                // levée se décale pour que le pied, au même avancement, reste où il est : aucun saut en vol.
                if let LegStage::Swing { progress } =
                    stage(leg_phase(walker.phase, gait.phase[leg]), gait.duty)
                {
                    let target = walker.feet[leg].target;
                    // Le corps qui tangue (un freinage lève l'arrière) retire de la portée : vue de la hanche d'alors.
                    let radius = radius_at((hip - target).dot(up));
                    let (advance, stride, planned) = plan(gait, progress, radius);
                    let landing = horizontal(target - hip_ground - advance, up);
                    if progress < 1.0
                        && (fit_stride(landing, stride, radius) - landing).length() > REST_TOLERANCE
                    {
                        if let (Some((point, friction, ground)), Ok(())) = probe(planned) {
                            walker.liftoff[leg] += (target - point) * (progress / (1.0 - progress));
                            walker.feet[leg].target = point;
                            walker.friction[leg] = friction;
                            walker.target_ground[leg] = ground;
                            walker.target_local[leg] = ground
                                .and_then(|handle| self.inner.bodies.get(handle))
                                .map_or(point, |body| to_frame(body, point));
                        }
                    }
                }
            }
            let foot = &mut walker.feet[leg];
            if !foot.stance {
                let progress =
                    match gait.map(|g| stage(leg_phase(walker.phase, g.phase[leg]), g.duty)) {
                        Some(LegStage::Swing { progress }) => progress,
                        _ => 1.0,
                    };
                let lift = gait.map_or(0.0, |g| g.lift);
                foot.foot = swing_point(walker.liftoff[leg], foot.target, progress, lift, up);
                foot.load = 0.0;
                continue;
            }
            if foot.on_ground && (hip - foot.foot).length() > walker.reaches[leg] * REACH_SLACK {
                // Hors de portée : la patte lâche son appui, et la recherche qui suit repose le pied sous la hanche. Un
                // dernier recours : le placement tient la foulée à portée (tranche 5) ; il sert encore quand le corps monte
                // au-dessus de son pied (une marche, un bord, un trot sans équilibre).
                foot.on_ground = false;
            }
            if !foot.on_ground {
                // Un pied en appui sans sol le cherche sous la hanche, à portée de la patte.
                let origin = hip + neutral;
                let length = walker.reaches[leg];
                if let Some((collider, hit)) =
                    pipeline.cast_ray_and_get_normal(&Ray::new(origin, -up), length, true)
                {
                    let point = origin - up * hit.time_of_impact;
                    let (friction, ground) = self.foot_ground(collider, point, wet);
                    foot.foot = point;
                    foot.target = point;
                    foot.on_ground = true;
                    walker.friction[leg] = friction;
                    walker.ground[leg] = ground;
                    walker.ground_local[leg] = ground
                        .and_then(|handle| self.inner.bodies.get(handle))
                        .map_or(point, |body| to_frame(body, point));
                } else {
                    foot.foot = origin - up * length;
                    foot.target = foot.foot;
                }
            }
        }

        // D2 : le soutien et la poussée de chaque pied posé, la masse partagée entre eux (R-1060).
        let iterations = self
            .inner
            .integration_parameters
            .num_solver_iterations
            .max(1) as f32;
        let settle = gravity * (dt * (iterations - 1.0) / (2.0 * iterations));
        let mut grip = 0.0f32;
        let supporting = walker
            .feet
            .iter()
            .filter(|f| f.stance && f.on_ground)
            .count();
        for leg in 0..walker.feet.len() {
            let foot = walker.feet[leg];
            if !(foot.stance && foot.on_ground) {
                walker.feet[leg].load = 0.0;
                continue;
            }
            let Some(body) = self.inner.bodies.get(walker.carriers[leg]) else {
                continue;
            };
            let pose = body.position();
            let hip = pose.translation + pose.rotation * walker.hips[leg];
            let ground_velocity = walker.ground[leg]
                .and_then(|handle| self.inner.bodies.get(handle))
                .map_or(Vec3::ZERO, |ground| ground.velocity_at_point(foot.foot));
            // Le solveur TGS de Rapier fait avancer la position à la vitesse moyenne du sous-pas : au repos, la vitesse lue
            // au début du sous-pas vaut `g·dt·(k − 1) / 2k` vers le bas sans que rien ne bouge. Sans la retirer,
            // l'amortisseur la combattrait, et le marcheur se tiendrait plus haut que son modèle (mesuré : 1,4 cm).
            let velocity = body.velocity_at_point(hip) - ground_velocity - settle;
            let mass = body.mass() / supporting as f32;
            let height = (hip - foot.foot).dot(up);
            let normal = (mass
                * (g + desc.support_stiffness * (walker.rest_heights[leg] - height)
                    - desc.support_damping * velocity.dot(up)))
            .max(0.0);
            let desired = horizontal(wanted + spin.cross(hip - com), up);
            let gain = 2.0 * desc.support_stiffness.max(0.0).sqrt();
            let mut tangential = (desired - horizontal(velocity, up)) * (mass * gain);
            let limit = walker.friction[leg].max(0.0) * normal;
            let size = tangential.length();
            if size > limit {
                tangential *= limit / size;
            }
            walker.feet[leg].load = normal;
            grip += walker.friction[leg].max(0.0) * normal * FOOT_GRIP_RADIUS;
            let impulse = (up * normal + tangential) * dt;
            vehicle
                .impulses
                .push((walker.carriers[leg], impulse, foot.foot));
            // ADR-159 D3 : un corps dynamique sous le pied reçoit la réaction ; un cinématique, non.
            if let Some(ground) = walker.ground[leg].filter(|handle| {
                self.inner
                    .bodies
                    .get(*handle)
                    .is_some_and(|b| b.is_dynamic())
            }) {
                vehicle.impulses.push((ground, -impulse, foot.foot));
            }
        }

        if supporting > 0 {
            // D2 : un pied posé tient aussi le lacet, par le frottement de sa semelle : sans lui, un seul appui qui pousse
            // hors de l'axe du corps (un bipède) le fait tourner, et il marche en arc (mesuré en GameTest : 2,7 m de
            // côté pour 3,5 m d'avance).
            let inertia = world_inertia(root);
            let yaw_inertia = up.dot(inertia * up);
            let gain = 2.0 * desc.support_stiffness.max(0.0).sqrt();
            let torque =
                (yaw_inertia * gain * (spin.dot(up) - root.angvel().dot(up))).clamp(-grip, grip);
            vehicle.torque += up * (torque * dt);
            self.hold_attitude(vehicle, walker, root, up, dt);
        }
        self.pose_legs(walker, desc);
    }

    /// D4 : l'équilibre d'un marcheur qui le déclare (`legs.balance`), pieds au sol. Le couple borné
    /// `I·(ω²·e − 2·ζ·ω·Ω)` ramène son haut vers la verticale (`e` : l'axe et le sinus de l'écart du haut du corps au haut
    /// du monde, `Ω` : sa vitesse angulaire hors du lacet), multiplié par `assist`, borné par `max_torque`, posé en
    /// impulsion sans réveil sur le corps racine : un moment sans réaction, comme le pilote d'un deux-roues. Au-delà de
    /// `fall_angle`, tombé : plus de couple, jusqu'à revenir sous la moitié de cet angle.
    fn hold_attitude(
        &self,
        vehicle: &mut Vehicle,
        walker: &mut Walker,
        root: &rapier3d::prelude::RigidBody,
        up: Vec3,
        dt: f32,
    ) {
        let Some(desc) = vehicle.desc.legs.as_ref().and_then(|legs| legs.balance) else {
            return;
        };
        let body_up = root.position().rotation * Vec3::Y;
        let cos = body_up.dot(up);
        let error = body_up.cross(up);
        let sin = error.length();
        // Sans fonction de la libm (C-16) : comparé par la tangente, `sin > cos · tan(angle)`.
        let beyond = |angle: f32| cos <= 0.0 || sin > cos * balance::tan(angle);
        if walker.fallen {
            walker.fallen = beyond(0.5 * desc.fall_angle);
        } else {
            walker.fallen = beyond(desc.fall_angle);
        }
        if walker.fallen {
            return;
        }
        let spin = root.angvel();
        let tilting = spin - up * spin.dot(up);
        let omega = desc.response;
        let accel = error * (omega * omega) - tilting * (2.0 * desc.damping * omega);
        let mut torque = world_inertia(root) * accel * desc.assist.clamp(0.0, 1.0);
        let size = torque.length();
        if size > desc.max_torque {
            torque *= desc.max_torque / size;
        }
        vehicle.torque += torque * dt;
    }

    /// D5, D6 : la pose de chaque patte, de la hanche au pied, par la cinématique inverse, au repère de son corps ; et
    /// celle des colliders de ses segments, que [`Self::place_leg_colliders`] pose après le sous-pas des véhicules.
    fn pose_legs(&self, walker: &mut Walker, desc: &LegsDesc) {
        walker.poses.clear();
        walker.feet_contacts.clear();
        for leg in 0..walker.feet.len() {
            if walker.colliders[leg].is_empty() {
                continue;
            }
            let carrier = walker.carriers[leg];
            let Some(body) = self.inner.bodies.get(carrier) else {
                continue;
            };
            let foot = to_frame(body, walker.feet[leg].foot);
            let mut joints = walker.joints[leg].clone();
            let bend = Vec3::from_array(desc.legs[leg].bend);
            if solve_chain(
                &mut joints,
                &walker.lengths[leg],
                foot,
                bend,
                CHAIN_ITERATIONS,
            )
            .is_err()
            {
                continue;
            }
            let last = walker.colliders[leg].len() - 1;
            for (segment, rank) in walker.colliders[leg].iter().enumerate() {
                let Some(rank) = *rank else { continue };
                let (a, b) = (joints[segment], joints[segment + 1]);
                walker.poses.push((
                    carrier,
                    rank,
                    (a + b) * 0.5,
                    rotation_between(Vec3::Y, b - a),
                ));
                if segment == last {
                    walker
                        .feet_contacts
                        .push((carrier, rank, walker.feet[leg].foot));
                }
            }
        }
    }

    /// D6 : pose les colliders des pattes d'un véhicule là où le sous-pas les a calculés, et note le pied de chaque
    /// dernier segment pour le crochet de contact, qui retire les points de contact à son voisinage : le pied porte par
    /// son rayon, pas par son collider.
    pub(super) fn place_leg_colliders(&mut self, vehicle: &Vehicle) {
        let Some(walker) = &vehicle.walker else {
            return;
        };
        for &(carrier, rank, translation, rotation) in &walker.poses {
            let Some(&handle) = self
                .inner
                .bodies
                .get(carrier)
                .and_then(|body| body.colliders().get(rank))
            else {
                continue;
            };
            if let Some(collider) = self.inner.colliders.get_mut(handle) {
                collider.set_position_wrt_parent(super::super::RapierPose::from_parts(
                    translation,
                    rotation,
                ));
            }
        }
        for &(carrier, rank, foot) in &walker.feet_contacts {
            if let Some(&handle) = self
                .inner
                .bodies
                .get(carrier)
                .and_then(|body| body.colliders().get(rank))
            {
                self.leg_feet.insert(handle, foot);
            }
        }
    }
}
