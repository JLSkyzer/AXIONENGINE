//! La migration d'assemblies d'un monde à un autre (ADR-207 D1, tranche 2) : une grappe qui en absorbe une autre, ou qui
//! se sépare, déplace des ensembles attachés entiers d'un `PhysicsWorld` à un autre de **même origine**. Le changement
//! d'origine, quand il y en a un, passe par le rebasage d'un monde de transit ([`super::rebase`]) : ce module ne touche
//! à aucune coordonnée.
//!
//! Les corps, leurs colliders et leurs joints sont recopiés dans `rapier` (les objets eux-mêmes, clonés : pose, pose
//! suivante, vitesses, sommeil, masse, impulsions des joints) ; l'état de contact de la phase étroite ne suit pas, comme
//! à chaque correction de prédiction (ADR-168). L'inventaire de ce qu'AXION garde par corps, par collider, par assembly
//! ou par joint, relevé au code le 2026-12-13 (précision de la tranche 2 d'ADR-207) :
//!
//! - par corps : profil aérodynamique, identité, sommeil connu, bornes de vitesse (R-180), dernière pose valide (R-181),
//!   drapeaux de garde-fou et journal de clamp, sommeil forcé par l'activité (R-612) et sa vitesse, ancienneté (R-613),
//!   seuil et déclaration de CCD, masse d'origine (ADR-167 D6), fenêtre FM-22, amortissement et sa sauvegarde ;
//! - par collider : son matériau de contact (ADR-149), son capteur déclaré (ADR-174 D5), ce qu'un choc y frappe (ADR-235
//!   D6) ;
//! - par assembly : ses membres, son gel et ses cibles (ADR-183), son pilote (ADR-192), ce que `SAFE` tient, ses joints
//!   restaurés à rapporter, ses emplacements de capteurs, son véhicule (ADR-159), ses bogies et la traction de sa rame,
//!   inverseur compris (ADR-218), ses creux, son auteur et son rang d'impact (ADR-235) ;
//! - par joint : son entrée (rang, seuils, rapport), ses couplages (ADR-188) et ses attaches (ADR-171) avec le corps fixe
//!   d'un ancrage au monde.
//!
//! Ne suivent pas : ce qui ne vaut que pendant un pas (forces à appliquer, mouvement d'avant sous-pas, impulsions du tick,
//! événements, identités des colliders partis), les tuiles et les volumes de fluide (le pilote les repose depuis sa
//! réserve), les proxies d'entités (redéclarés à chaque tick), et ce qui est propre au monde (horloges, compteurs, fenêtre
//! FM-22 en cours, accumulateur).

use super::PhysicsWorld;
use crate::body::BodyId;
use crate::sim::handle_key;
use ax_math::Vec3;
use ax_model::dm::handle::Handle;
use rapier3d::prelude::{ColliderHandle, RigidBodyHandle};
use std::collections::{BTreeMap, BTreeSet, HashMap};

/// Pourquoi une migration a été refusée. Rien n'a changé.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TransferError {
    /// Les deux mondes n'ont pas la même origine : la migration ne convertit aucune coordonnée.
    OriginMismatch,
    /// Une assembly demandée n'est pas dans le monde source.
    UnknownAssembly,
    /// Le monde source porte des multicorps, qu'AXION ne crée pas et que la migration ne sait pas recopier.
    Multibodies,
}

/// Une assembly migrée : son handle et ses corps dans le monde d'arrivée, le corps racine d'abord.
pub type Migrated = (Handle, Vec<BodyId>);

/// Une assembly vue par la formation des grappes (ADR-207 D1).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AssemblyNode {
    /// L'assembly.
    pub assembly: Handle,
    /// La position locale de son corps racine.
    pub root: Vec3,
    /// Un de ses corps dynamiques est éveillé.
    pub awake: bool,
    /// Son nombre de corps.
    pub bodies: usize,
}

impl PhysicsWorld {
    /// Chaque assembly du monde, dans l'ordre de leurs clés (R-1020) : ce que la formation des grappes en lit.
    #[must_use]
    pub fn assembly_nodes(&self) -> Vec<AssemblyNode> {
        self.members
            .values()
            .filter_map(|members| {
                let root = members.first()?;
                let assembly = self.identity.get(root)?.assembly;
                let body = self.inner.bodies.get(root.handle())?;
                let awake = members
                    .iter()
                    .filter_map(|id| self.inner.bodies.get(id.handle()))
                    .any(|body| body.is_dynamic() && !body.is_sleeping());
                Some(AssemblyNode {
                    assembly,
                    root: body.translation(),
                    awake,
                    bodies: members.len(),
                })
            })
            .collect()
    }

    /// Les assemblies du monde, dans l'ordre de leurs clés (R-1020).
    #[must_use]
    pub fn assembly_handles(&self) -> Vec<Handle> {
        self.members
            .values()
            .filter_map(|members| {
                members
                    .first()
                    .and_then(|id| self.identity.get(id))
                    .map(|identity| identity.assembly)
            })
            .collect()
    }

    /// La position locale du corps racine de chaque assembly, dans l'ordre de leurs clés : les nœuds d'une grappe
    /// (ADR-207 D1).
    #[must_use]
    pub fn assembly_root_positions(&self) -> Vec<Vec3> {
        self.members
            .values()
            .filter_map(|members| members.first())
            .filter_map(|id| self.inner.bodies.get(id.handle()))
            .map(|body| body.translation())
            .collect()
    }

    /// La position locale de chaque corps des assemblies, éveillé ou non.
    #[must_use]
    pub fn assembly_body_positions(&self) -> Vec<Vec3> {
        self.members
            .values()
            .flatten()
            .filter_map(|id| self.inner.bodies.get(id.handle()))
            .map(|body| body.translation())
            .collect()
    }

    /// L'ensemble attaché d'une assembly (ADR-171 D7) : elle et celles que des attaches vivantes lui relient, dans
    /// l'ordre de leurs clés.
    #[must_use]
    pub fn attached_ensemble(&self, assembly: Handle) -> Vec<Handle> {
        self.ensemble_assemblies(assembly)
    }

    /// Le nombre de corps des assemblies du monde (sans tuiles, ancrages ni proxies) : la taille d'une grappe, qui
    /// décide laquelle absorbe l'autre (ADR-207 D1).
    #[must_use]
    pub fn assembly_body_count(&self) -> usize {
        self.members.values().map(Vec::len).sum()
    }

    /// Dit si un corps d'une assembly est éveillé et dynamique : une assembly qui dort ne relie pas deux grappes
    /// (ADR-207 D1).
    #[must_use]
    pub fn assembly_awake(&self, assembly: Handle) -> bool {
        self.members
            .get(&handle_key(assembly))
            .into_iter()
            .flatten()
            .filter_map(|id| self.inner.bodies.get(id.handle()))
            .any(|body| body.is_dynamic() && !body.is_sleeping())
    }

    /// Déplace l'origine **sans** rien translater : tout le contenu du monde change de place dans le monde d'un même
    /// écart, au bit près entre ses corps (ADR-207 D2, téléportation lointaine). Réservé à un monde de transit qui ne
    /// porte que l'ensemble qu'on téléporte.
    pub(crate) fn carry_origin(&mut self, origin: ax_math::DVec3) {
        self.origin = ax_math::FloatingOrigin::new(origin);
    }

    /// Rend à chaque ancrage au monde son point après un [`carry_origin`](Self::carry_origin) de `carry` : une attache au
    /// monde tient à son point, elle ne suit pas l'ensemble qu'on téléporte, comme lors d'un saut dans sa propre grappe.
    pub(crate) fn hold_world_anchors(&mut self, carry: ax_math::DVec3) {
        let shift = carry.as_vec3();
        for entry in self.attachments.values() {
            if let Some(body) = entry
                .anchor
                .and_then(|id| self.inner.bodies.get_mut(id.handle()))
            {
                body.set_translation(body.translation() - shift, false);
            }
        }
    }

    /// Déplace les ensembles attachés de `assemblies` dans `dest`, de même origine (ADR-207 D1) : corps, colliders,
    /// joints, couplages, attaches, véhicules et tout l'état qu'AXION garde pour eux (voir l'en-tête du module). Rend
    /// les assemblies migrées, dans l'ordre de leurs clés, avec leurs corps dans `dest`.
    ///
    /// # Errors
    /// [`TransferError`] ; rien n'a alors changé.
    pub fn transfer_assemblies(
        &mut self,
        dest: &mut PhysicsWorld,
        assemblies: &[Handle],
    ) -> Result<Vec<Migrated>, TransferError> {
        if self.origin.origin() != dest.origin.origin() {
            return Err(TransferError::OriginMismatch);
        }
        if self.inner.multibody_joints.iter().next().is_some() {
            return Err(TransferError::Multibodies);
        }
        // L'ensemble attaché entier : une attache ne relie jamais deux mondes.
        let mut keys: BTreeSet<u64> = BTreeSet::new();
        for assembly in assemblies {
            if !self.members.contains_key(&handle_key(*assembly)) {
                return Err(TransferError::UnknownAssembly);
            }
            keys.extend(
                self.ensemble_assemblies(*assembly)
                    .into_iter()
                    .map(handle_key),
            );
        }
        let attachment_ids: Vec<u32> = self
            .attachments
            .iter()
            .filter(|(_, entry)| keys.contains(&handle_key(entry.a)))
            .map(|(id, _)| *id)
            .collect();
        // Les corps, dans l'ordre des assemblies puis de leurs membres, puis les ancrages au monde de leurs attaches.
        let mut bodies: Vec<BodyId> = keys
            .iter()
            .flat_map(|key| self.members[key].iter().copied())
            .collect();
        bodies.extend(
            attachment_ids
                .iter()
                .filter_map(|id| self.attachments[id].anchor),
        );

        // 1. `rapier` : corps et colliders recopiés, la masse recalculée des colliders comme à la création.
        let mut body_map: HashMap<BodyId, BodyId> = HashMap::new();
        let mut collider_map: HashMap<ColliderHandle, ColliderHandle> = HashMap::new();
        for id in &bodies {
            let Some(body) = self.inner.bodies.get(id.handle()) else {
                continue;
            };
            let colliders = body.colliders().to_vec();
            let handle = dest.inner.bodies.insert(body.clone());
            for collider in colliders {
                if let Some(copy) = self.inner.colliders.get(collider).cloned() {
                    let inserted = dest.inner.colliders.insert_with_parent(
                        copy,
                        handle,
                        &mut dest.inner.bodies,
                    );
                    collider_map.insert(collider, inserted);
                }
            }
            if let Some(copy) = dest.inner.bodies.get_mut(handle) {
                copy.recompute_mass_properties_from_colliders(&dest.inner.colliders);
            }
            body_map.insert(*id, BodyId::from_handle(handle));
        }
        let to_body = |id: BodyId| body_map.get(&id).copied();
        let to_handle = |handle: RigidBodyHandle| {
            body_map
                .get(&BodyId::from_handle(handle))
                .map(|id| id.handle())
        };

        // 2. Les joints, dans l'ordre de leurs rangs : leur impulsion recopiée, rangs neufs dans `dest`.
        let joint_keys: Vec<u64> = self
            .joints
            .iter()
            .filter(|(_, entry)| keys.contains(&handle_key(entry.assembly)))
            .map(|(key, _)| *key)
            .collect();
        let mut joint_map: BTreeMap<u64, u64> = BTreeMap::new();
        for key in joint_keys {
            let Some(mut entry) = self.joints.remove(&key) else {
                continue;
            };
            if let Some(handle) = entry.joint {
                let copy = self.inner.impulse_joints.get(handle).cloned();
                self.inner.impulse_joints.remove(handle, false);
                entry.joint = copy.and_then(|joint| {
                    let a = to_handle(joint.body1())?;
                    let b = to_handle(joint.body2())?;
                    let inserted = dest.inner.impulse_joints.insert(a, b, joint.data, false);
                    if let Some(new) = dest.inner.impulse_joints.get_mut(inserted, false) {
                        new.impulses = joint.impulses;
                        new.applied_held = joint.applied_held;
                        new.applied_driven = joint.applied_driven;
                    }
                    Some(inserted)
                });
            }
            for body in &mut entry.bodies {
                if let Some(mapped) = to_body(*body) {
                    *body = mapped;
                }
            }
            let new_key = dest.next_joint;
            dest.next_joint += 1;
            dest.joints.insert(new_key, entry);
            joint_map.insert(key, new_key);
        }
        let coupling_keys: Vec<u64> = self
            .couplings
            .iter()
            .filter(|(_, entry)| keys.contains(&handle_key(entry.assembly)))
            .map(|(key, _)| *key)
            .collect();
        for key in coupling_keys {
            if let Some(mut entry) = self.couplings.remove(&key) {
                for joint in &mut entry.joints {
                    if let Some(mapped) = joint_map.get(joint) {
                        *joint = *mapped;
                    }
                }
                dest.couplings.insert(dest.next_coupling, entry);
                dest.next_coupling += 1;
            }
        }
        for id in attachment_ids {
            if let Some(mut entry) = self.attachments.remove(&id) {
                if let Some(mapped) = joint_map.get(&entry.joint) {
                    entry.joint = *mapped;
                }
                entry.anchor = entry.anchor.and_then(to_body);
                dest.attachments.insert(id, entry);
            }
        }

        // 3. L'état d'AXION par corps.
        fn carry<V>(
            from: &mut HashMap<BodyId, V>,
            to: &mut HashMap<BodyId, V>,
            map: &HashMap<BodyId, BodyId>,
            bodies: &[BodyId],
        ) {
            for id in bodies {
                if let (Some(value), Some(mapped)) = (from.remove(id), map.get(id)) {
                    to.insert(*mapped, value);
                }
            }
        }
        carry(&mut self.aero, &mut dest.aero, &body_map, &bodies);
        carry(&mut self.identity, &mut dest.identity, &body_map, &bodies);
        carry(
            &mut self.sleep_state,
            &mut dest.sleep_state,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.velocity_limits,
            &mut dest.velocity_limits,
            &body_map,
            &bodies,
        );
        // ADR-211 D6 : le plafond interne du solveur suit la plus grande borne arrivée.
        let arrived = dest
            .velocity_limits
            .values()
            .fold(0.0_f32, |most, &(linear, _)| most.max(linear));
        dest.raise_solver_speed_cap(arrived);
        carry(
            &mut self.last_valid,
            &mut dest.last_valid,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.guard_flags,
            &mut dest.guard_flags,
            &body_map,
            &bodies,
        );
        // R-180 : l'instant du dernier clamp journalisé se compte sur l'horloge de son monde ; il garde son âge sur celle
        // d'arrivée.
        for id in &bodies {
            if let (Some(at), Some(mapped)) = (self.clamp_journal_at.remove(id), body_map.get(id)) {
                let age = self.sim_clock - at;
                dest.clamp_journal_at.insert(*mapped, dest.sim_clock - age);
            }
        }
        carry(
            &mut self.forced_sleep,
            &mut dest.forced_sleep,
            &body_map,
            &bodies,
        );
        carry(&mut self.births, &mut dest.births, &body_map, &bodies);
        carry(
            &mut self.ccd_threshold,
            &mut dest.ccd_threshold,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.mass_origins,
            &mut dest.mass_origins,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.mass_factors,
            &mut dest.mass_factors,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.body_loads,
            &mut dest.body_loads,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.body_water,
            &mut dest.body_water,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.stack_watch,
            &mut dest.stack_watch,
            &body_map,
            &bodies,
        );
        carry(
            &mut self.damping_backup,
            &mut dest.damping_backup,
            &body_map,
            &bodies,
        );
        for id in &bodies {
            if let Some(mapped) = body_map.get(id) {
                if self.ccd_declared.remove(id) {
                    dest.ccd_declared.insert(*mapped);
                }
                if self.stack_damped.remove(id) {
                    dest.stack_damped.insert(*mapped);
                }
                if self.stack_commanded.remove(id) {
                    dest.stack_commanded.insert(*mapped);
                }
            }
        }
        // L'ancienneté de R-613 se compare dans un monde : les rangs venus d'ailleurs restent, le compteur les dépasse.
        if let Some(oldest) = bodies
            .iter()
            .filter_map(|id| dest.births.get(body_map.get(id)?))
            .max()
        {
            dest.birth_clock.at_least(oldest + 1);
        }

        // 4. Par collider.
        for (old, new) in &collider_map {
            if let Some(material) = self.collider_materials.remove(old) {
                dest.collider_materials.insert(*new, material);
            }
            if let Some(mass) = self.refit_masses.remove(old) {
                dest.refit_masses.insert(*new, mass);
            }
            if let Some(target) = self.impacts.targets.remove(old) {
                dest.impacts.targets.insert(*new, target);
            }
            if let Some(sensor) = self.declared_sensors.remove(old) {
                dest.declared_sensors.insert(*new, sensor);
            }
        }

        // ADR-216 D6 : les surfaces mobiles, leurs corps et leurs colliders retraduits.
        self.transfer_surfaces(dest, &keys, &body_map, &collider_map);

        // 5. Par assembly.
        let remap_body = |id: &mut BodyId| {
            if let Some(mapped) = body_map.get(id) {
                *id = *mapped;
            }
        };
        let mut migrated = Vec::with_capacity(keys.len());
        for key in &keys {
            if let Some(mut members) = self.members.remove(key) {
                members.iter_mut().for_each(remap_body);
                if let Some(assembly) = members
                    .first()
                    .and_then(|id| dest.identity.get(id))
                    .map(|identity| identity.assembly)
                {
                    migrated.push((assembly, members.clone()));
                }
                dest.members.insert(*key, members);
            }
            if let Some(mut frozen) = self.frozen.remove(key) {
                frozen.iter_mut().for_each(remap_body);
                dest.frozen.insert(*key, frozen);
            }
            if let Some(mut targets) = self.frozen_targets.remove(key) {
                for target in &mut targets {
                    remap_body(&mut target.body);
                }
                dest.frozen_targets.insert(*key, targets);
            }
            if self.piloted.remove(key) {
                dest.piloted.insert(*key);
            }
            // A181 : l'échelle propre à l'assembly la suit, et son dernier jugement avec elle.
            if let Some(scale) = self.assembly_scales.remove(key) {
                dest.assembly_scales.insert(*key, scale);
            }
            if let Some(effective) = self.effective_scales.remove(key) {
                dest.effective_scales.insert(*key, effective);
            }
            if let Some(impacts) = self.impacts.assemblies.remove(key) {
                dest.impacts.assemblies.insert(*key, impacts);
            }
            // ADR-236 : la santé, les étapes et la file de dommage suivent l'assembly.
            if let Some(damage) = self.damage.assemblies.remove(key) {
                self.damage.queued = self.damage.queued.saturating_sub(damage.queue_len());
                dest.damage.queued += damage.queue_len();
                dest.damage.assemblies.insert(*key, damage);
            }
            if let Some(mut held) = self.safe_held.remove(key) {
                for entry in &mut held {
                    entry.remap(&to_body);
                }
                dest.safe_held.insert(*key, held);
            }
            if self.joints_restored.remove(key) {
                dest.joints_restored.insert(*key);
            }
            if self.joints_reported_once.remove(key) {
                dest.joints_reported_once.insert(*key);
            }
            let slots: Vec<(u64, u32)> = self
                .sensor_slots
                .range((*key, 0)..=(*key, u32::MAX))
                .map(|(slot, _)| *slot)
                .collect();
            for slot in slots {
                if let Some(collider) = self.sensor_slots.remove(&slot) {
                    if let Some(mapped) = collider_map.get(&collider) {
                        dest.sensor_slots.insert(slot, *mapped);
                    }
                }
            }
        }
        let (moving, staying): (Vec<_>, Vec<_>) = std::mem::take(&mut self.vehicles)
            .into_iter()
            .partition(|vehicle| keys.contains(&handle_key(vehicle.assembly())));
        self.vehicles = staying;
        for mut vehicle in moving {
            vehicle.remap(&to_handle);
            dest.vehicles.push(vehicle);
        }
        // ADR-218 : les bogies suivent leurs corps ; dans le monde d'arrivée, ils cherchent leur voie, que le pilote a
        // posée dans chaque grappe de la dimension.
        let tracks = self.take_rail_tracks(&to_body);
        dest.adopt_rail_tracks(tracks, &to_body);
        let bogies = self.take_rail_bogies(&keys);
        dest.adopt_rail_bogies(bogies, &to_body);

        // 6. Les corps quittent `rapier` : leurs colliders et ce qui restait de leurs joints partent avec eux.
        for id in &bodies {
            self.inner.remove_body(id.handle());
        }
        Ok(migrated)
    }
}

#[cfg(test)]
mod tests {
    use super::super::*;
    use crate::body::BodyId;
    use crate::{
        AxisMode, BodyCollider, BodyKind, BreakThresholds, ContactMaterial, CouplingKind,
        CouplingSpec, JointKind, JointSpec, PhysicsConfig, PhysicsWorld, Shape,
    };
    use ax_math::{Quat, Vec3};
    use ax_model::dm::attachments::attachment_kind;
    use ax_model::dm::commands::sensor_shape;
    use ax_model::dm::handle::Handle;

    const TICK: f32 = 1.0 / 20.0;
    const MIGRE: Handle = Handle::new(1, 1);
    const FIGEE: Handle = Handle::new(2, 1);
    const DEJA_LA: Handle = Handle::new(9, 1);

    fn boite() -> BodyCollider {
        BodyCollider {
            shape: Shape::Cuboid {
                half_extents: [0.5, 0.5, 0.5],
            },
            density: 500.0,
            material: ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }
    }

    fn charniere() -> JointSpec {
        JointSpec {
            kind: JointKind::Revolute,
            frame_a: (Vec3::ZERO, Quat::IDENTITY),
            frame_b: (Vec3::new(-2.0, 0.0, 0.0), Quat::IDENTITY),
            limits: None,
            motor: None,
            friction: None,
            breaking: BreakThresholds::NONE,
            axes: [AxisMode::Locked; 6],
            max_length: 0.0,
            rest_length: 0.0,
            stiffness: 0.0,
            damping: 0.0,
            collide: false,
            jam: None,
        }
    }

    /// Trois corps en ligne, deux charnières : de quoi poser un couplage.
    fn assembly(world: &mut PhysicsWorld, handle: Handle, z: f32) -> [BodyId; 3] {
        [0u32, 1, 2].map(|node| {
            let id = world
                .add_assembly(
                    BodyKind::Dynamic,
                    Vec3::new(2.0 * node as f32, 0.0, z),
                    Quat::IDENTITY,
                    &[boite()],
                )
                .expect("corps");
            world.set_body_identity(id, handle, node);
            id
        })
    }

    /// Un monde de départ, et un monde d'arrivée déjà habité : rangs et handles y diffèrent de ceux du départ, si bien
    /// qu'une référence non traduite se voit.
    struct Scene {
        depart: PhysicsWorld,
        arrivee: PhysicsWorld,
        corps: [BodyId; 3],
    }

    fn scene() -> Scene {
        let mut depart = PhysicsWorld::new(PhysicsConfig::default());
        let mut arrivee = PhysicsWorld::new(PhysicsConfig::default());
        let [a, b, _] = assembly(&mut arrivee, DEJA_LA, 50.0);
        arrivee
            .add_joint(DEJA_LA, 0, a, b, &charniere())
            .expect("joint du monde d'arrivée");
        let corps = assembly(&mut depart, MIGRE, 0.0);
        Scene {
            depart,
            arrivee,
            corps,
        }
    }

    /// Migre, et rend les corps d'arrivée dans l'ordre de ceux du départ.
    fn migrer(scene: &mut Scene, assemblies: &[Handle]) -> [BodyId; 3] {
        let migrated = scene
            .depart
            .transfer_assemblies(&mut scene.arrivee, assemblies)
            .expect("migration");
        let (_, corps) = migrated
            .into_iter()
            .find(|(handle, _)| *handle == MIGRE)
            .expect("l'assembly migrée");
        [corps[0], corps[1], corps[2]]
    }

    #[test]
    fn ce_qui_est_garde_par_corps_suit_le_corps() {
        let mut s = scene();
        let b = s.corps[1];
        let d = &mut s.depart;
        d.aero.insert(
            b,
            AeroProfile {
                drag_cd_a: 1.5,
                lift_surfaces: Vec::new(),
                envelopes: Vec::new(),
                wake: None,
                group: None,
                wake_reading: 0.0,
            },
        );
        d.sleep_state.insert(b, true);
        d.velocity_limits.insert(b, (12.0, 3.0));
        d.last_valid.insert(
            b,
            ValidPose {
                translation: Vec3::new(1.0, 2.0, 3.0),
                rotation: Quat::IDENTITY,
            },
        );
        d.guard_flags.insert(b, 7);
        d.forced_sleep.insert(
            b,
            ForcedSleep {
                linvel: Vec3::new(1.0, 0.0, 0.0),
                angvel: Vec3::new(0.0, 2.0, 0.0),
                degraded: true,
            },
        );
        d.births.insert(b, 41);
        d.ccd_threshold.insert(b, 0.25);
        d.ccd_declared.insert(b);
        let origine = MassProperties::from_ball(2.0, 0.5);
        d.mass_origins.insert(b, origine);
        d.mass_factors.insert(b, 1.5);
        let charge = MassProperties::from_ball(3.0, 0.25);
        d.body_loads.insert(b, charge);
        d.stack_watch.insert(
            b,
            StackWatch {
                start: Vec3::X,
                last: Vec3::Y,
                path: 4.0,
                reach: 0.5,
                start_rotation: Quat::IDENTITY,
                facing: 0.9,
            },
        );
        d.stack_damped.insert(b);
        d.damping_backup.insert(b, (0.1, 0.2));
        let frottant = ContactMaterial {
            friction: 0.123,
            ..ContactMaterial::default()
        };
        let collider = d.inner.bodies[b.handle()].colliders()[0];
        d.collider_materials.insert(collider, frottant);
        d.keep_collider_masses(&[collider]);
        let poids = d.refit_masses[&collider].held;
        let masse = d.body_mass(b).expect("masse");

        let [_, n, _] = migrer(&mut s, &[MIGRE]);
        let a = &s.arrivee;
        assert_eq!(a.aero.get(&n).map(|p| p.drag_cd_a), Some(1.5), "traînée");
        assert_eq!(a.sleep_state.get(&n), Some(&true), "sommeil connu");
        assert_eq!(a.velocity_limits.get(&n), Some(&(12.0, 3.0)), "bornes");
        assert_eq!(
            a.last_valid.get(&n).map(|p| p.translation),
            Some(Vec3::new(1.0, 2.0, 3.0)),
            "dernière pose valide"
        );
        assert_eq!(a.guard_flags.get(&n), Some(&7), "drapeaux de garde-fou");
        assert_eq!(
            a.forced_sleep
                .get(&n)
                .map(|f| (f.linvel, f.angvel, f.degraded)),
            Some((Vec3::new(1.0, 0.0, 0.0), Vec3::new(0.0, 2.0, 0.0), true)),
            "sommeil forcé"
        );
        assert_eq!(a.births.get(&n), Some(&41), "ancienneté");
        assert!(
            a.birth_clock.next() > 41,
            "les corps à naître restent plus jeunes"
        );
        assert_eq!(a.ccd_threshold.get(&n), Some(&0.25), "seuil de CCD");
        assert!(a.ccd_declared.contains(&n), "CCD déclarée");
        assert_eq!(a.mass_origins.get(&n), Some(&origine), "masse d'origine");
        assert_eq!(a.mass_factors.get(&n), Some(&1.5), "facteur de `mass`");
        assert_eq!(a.body_loads.get(&n), Some(&charge), "charges portées");
        assert_eq!(a.stack_watch.get(&n).map(|w| w.path), Some(4.0), "FM-22");
        assert!(a.stack_damped.contains(&n), "amorti");
        assert_eq!(a.damping_backup.get(&n), Some(&(0.1, 0.2)), "amortissement");
        assert_eq!(
            a.body_mass(n),
            Some(masse),
            "la masse, ni perdue ni comptée deux fois"
        );
        let nouveau = a.inner.bodies[n.handle()].colliders()[0];
        assert_eq!(a.collider_materials.get(&nouveau), Some(&frottant));
        assert_eq!(
            a.refit_masses.get(&nouveau).map(|m| m.held),
            Some(poids),
            "ADR-238 D4"
        );
        assert!(
            !s.depart.velocity_limits.contains_key(&b),
            "rien ne reste au départ"
        );
    }

    /// R-180 : un clamp journalisé il y a 30 s l'est toujours après la migration, sur une horloge qui n'est pas la même.
    #[test]
    fn le_debit_du_journal_de_clamp_garde_son_age_sur_l_horloge_d_arrivee() {
        for (ici, la_bas) in [(100.0, 5.0), (100.0, 4_000.0)] {
            let mut s = scene();
            let b = s.corps[1];
            s.depart.sim_clock = ici;
            s.arrivee.sim_clock = la_bas;
            s.depart.clamp_journal_at.insert(b, ici - 30.0);
            let [_, n, _] = migrer(&mut s, &[MIGRE]);
            assert_eq!(
                s.arrivee.clamp_journal_at.get(&n),
                Some(&(la_bas - 30.0)),
                "horloges {ici} et {la_bas}"
            );
        }
    }

    #[test]
    fn joints_couplages_attaches_et_capteurs_sont_retraduits() {
        let mut s = scene();
        let [a, b, c] = s.corps;
        let premier = s
            .depart
            .add_joint(MIGRE, 0, a, b, &charniere())
            .expect("joint a-b");
        let second = s
            .depart
            .add_joint(MIGRE, 1, b, c, &charniere())
            .expect("joint b-c");
        s.depart
            .add_coupling(
                MIGRE,
                0,
                &CouplingSpec {
                    kind: CouplingKind::Gear,
                    joint_a: premier,
                    joint_b: second,
                    ratio: 2.0,
                },
            )
            .expect("couplage");
        s.depart
            .attach(
                5,
                MIGRE,
                a,
                AttachEnd::World(Vec3::new(0.0, 4.0, 0.0)),
                &AttachmentSpec {
                    kind: attachment_kind::ROPE,
                    frame_a: (Vec3::ZERO, Quat::IDENTITY),
                    max_force: f32::INFINITY,
                    max_torque: f32::INFINITY,
                    cone: 0.0,
                    length: 4.0,
                    min_length: 4.0,
                    max_length: 4.0,
                    speed: 0.0,
                },
            )
            .expect("attache");
        assert!(s.depart.set_declared_sensor(
            MIGRE,
            a,
            0,
            (Vec3::ZERO, Quat::IDENTITY),
            sensor_shape::SPHERE,
            [1.0, 0.0, 0.0],
        ));
        // Des impulsions non nulles à transporter : la corde tendue sous la pesanteur, les charnières en tournant.
        s.depart
            .apply_impulse(c, Vec3::new(0.0, 900.0, 0.0), Vec3::ZERO, false);
        for _ in 0..10 {
            s.depart.advance(TICK);
        }
        let impulsions: Vec<_> = s
            .depart
            .joints
            .values()
            .map(|entry| {
                s.depart
                    .inner
                    .impulse_joints
                    .get(entry.joint.expect("vivant"))
                    .expect("joint")
                    .impulses
            })
            .collect();

        // Le joint du monde d'arrivée n'a jamais été résolu : ses impulsions sont nulles.
        let nulle = s
            .arrivee
            .inner
            .impulse_joints
            .iter()
            .next()
            .map(|(_, joint)| joint.impulses)
            .expect("joint du monde d'arrivée");
        assert!(
            impulsions.iter().any(|i| *i != nulle),
            "des impulsions à transporter"
        );

        let [na, _, _] = migrer(&mut s, &[MIGRE]);
        let arrivee = &s.arrivee;
        let migres: Vec<_> = arrivee
            .joints
            .iter()
            .filter(|(_, entry)| entry.assembly == MIGRE)
            .collect();
        assert_eq!(migres.len(), impulsions.len(), "tous les joints");
        for ((_, entry), attendue) in migres.iter().zip(&impulsions) {
            let joint = arrivee
                .inner
                .impulse_joints
                .get(entry.joint.expect("vivant"))
                .expect("joint recopié");
            assert_eq!(joint.impulses, *attendue, "impulsions du joint");
        }
        let couplage = arrivee.couplings.values().next().expect("couplage");
        for rang in &couplage.joints {
            assert_eq!(
                arrivee.joints.get(rang).map(|entry| entry.assembly),
                Some(MIGRE),
                "le couplage nomme les joints d'arrivée"
            );
        }
        let attache = arrivee.attachments.get(&5).expect("attache");
        assert!(
            !couplage.joints.contains(&attache.joint),
            "le joint de l'attache n'est pas celui d'un couplage : son rang d'arrivée, pas celui du départ"
        );
        assert_eq!(
            arrivee.joints.get(&attache.joint).map(|e| e.assembly),
            Some(MIGRE),
            "le joint de l'attache"
        );
        let ancrage = attache.anchor.expect("ancrage au monde");
        assert!(
            arrivee.inner.bodies.get(ancrage.handle()).is_some(),
            "l'ancrage a suivi"
        );
        let (_, capteur) = arrivee
            .sensor_slots
            .iter()
            .next()
            .expect("emplacement de capteur");
        assert_eq!(arrivee.declared_sensors.get(capteur), Some(&(MIGRE, 0)));
        assert_eq!(
            arrivee.inner.colliders[*capteur].parent(),
            Some(na.handle()),
            "le capteur est au corps d'arrivée"
        );
    }

    #[test]
    fn ce_qui_est_garde_par_assembly_suit_l_assembly() {
        let mut s = scene();
        let figes = assembly(&mut s.depart, FIGEE, 20.0);
        assert!(s.depart.set_frozen(FIGEE, true));
        let cle = handle_key(FIGEE);
        let pose = s.depart.pose(figes[0]).expect("pose");
        s.depart.frozen_targets.insert(
            cle,
            vec![FrozenTarget {
                body: figes[0],
                from: pose,
                to: pose,
            }],
        );
        s.depart.set_piloted(FIGEE, true);
        s.depart.joints_restored.insert(cle);
        s.depart.joints_reported_once.insert(cle);
        // `SAFE` tient tout ensemble sans pilote : `MIGRE`.
        s.depart.apply_safe(true);

        let migrated = s
            .depart
            .transfer_assemblies(&mut s.arrivee, &[MIGRE, FIGEE])
            .expect("migration");
        let corps_de = |voulu: Handle| {
            migrated
                .iter()
                .find(|(handle, _)| *handle == voulu)
                .map(|(_, corps)| corps.clone())
                .expect("assembly migrée")
        };
        let a = &s.arrivee;
        assert_eq!(a.frozen.get(&cle), Some(&corps_de(FIGEE)), "gel");
        assert_eq!(
            a.frozen_targets.get(&cle).map(|t| t[0].body),
            Some(corps_de(FIGEE)[0]),
            "cible du gel"
        );
        assert!(a.piloted.contains(&cle), "pilote");
        assert!(a.joints_restored.contains(&cle), "joints restaurés");
        assert!(a.joints_reported_once.contains(&cle), "joints rapportés");
        assert!(a.safe_held.contains_key(&handle_key(MIGRE)), "SAFE");
        for id in corps_de(MIGRE) {
            assert!(a.is_safe_held(id), "le corps reste tenu");
        }
    }
}
