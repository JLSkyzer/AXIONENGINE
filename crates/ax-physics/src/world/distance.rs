//! L'échelle des distances d'un monde (CAP-113, ADR-207 D5, R-102).
//!
//! La physique ne change pas : après le dernier sous-pas d'un tick, un ensemble attaché éloigné de tout est reculé, sur
//! le chemin qu'il vient de parcourir, d'une part `1 − 1/s_eff` de son déplacement, sur les axes réglés. Ses vitesses,
//! sa traînée et sa portance restent réelles (R-180 et CAP-107 bornent une vitesse réelle).
//!
//! - **Un ensemble** est le groupe d'assemblies que des attaches vivantes relient ([`PhysicsWorld::move_assembly`]
//!   le déplace d'un bloc) : il se juge et se recule comme un tout, du déplacement de la première de ses assemblies.
//! - **`s_eff`** vaut 1 à moins de `near` blocs de tout collider qui n'est pas à lui — tuile, autre assembly, proxy
//!   d'entité, hors capteurs — et l'échelle au-delà de `far` : voir [`DistanceScale::effective`].
//! - Le recul **suit le chemin balayé** : il ramène en arrière sur le segment que le pas a libre, jamais plus loin que
//!   son départ, et près d'un collider `s_eff` vaut 1 — il ne fait pas pénétrer un collider fixe.

use super::{handle_key, PhysicsWorld};
use crate::distance_scale::{DistanceScale, ScaleAxes};
use ax_math::Vec3;
use ax_model::dm::handle::Handle;
use rapier3d::parry::bounding_volume::Aabb;
use rapier3d::parry::query;
use rapier3d::prelude::{Pose as RapierPose, QueryFilter as RapierQueryFilter, Vector};
use std::collections::{BTreeMap, BTreeSet};

impl PhysicsWorld {
    /// Règle l'échelle des distances de ce monde (ADR-207 D5). `DistanceScale::NONE` la retire : plus rien ne se
    /// calcule, et les échelles effectives retombent à 1.
    pub fn set_distance_scale(&mut self, scale: DistanceScale) {
        self.distance_scale = scale;
        if scale.is_none() {
            self.effective_scales.clear();
        }
    }

    /// L'échelle des distances de ce monde.
    #[must_use]
    pub fn distance_scale(&self) -> DistanceScale {
        self.distance_scale
    }

    /// L'échelle effective (`s_eff`) de l'ensemble attaché d'une assembly au dernier tick : 1 près de tout collider,
    /// sans échelle de dimension, et pour une assembly inconnue ou jamais jugée.
    #[must_use]
    pub fn assembly_distance_scale(&self, assembly: Handle) -> f32 {
        self.effective_scales
            .get(&handle_key(assembly))
            .copied()
            .unwrap_or(1.0)
    }

    /// Le point de départ de chaque assembly avant les sous-pas du tick ; `None` sans échelle, pour ne rien payer.
    pub(super) fn scale_start(&self) -> Option<Vec<(Handle, Vec3)>> {
        if self.distance_scale.is_none() {
            return None;
        }
        Some(
            self.members
                .values()
                .filter_map(|members| members.first())
                .filter_map(|root| {
                    let assembly = self.identity.get(root)?.assembly;
                    let body = self.inner.bodies.get(root.handle())?;
                    Some((assembly, body.position().translation))
                })
                .collect(),
        )
    }

    /// Juge chaque ensemble attaché éveillé, en retient `s_eff` pour les rapports, et recule ce qu'il vient de parcourir
    /// de `1 − 1/s_eff` de son déplacement, sur les axes réglés.
    pub(super) fn apply_distance_scale(&mut self, starts: &[(Handle, Vec3)]) {
        let scale = self.distance_scale;
        let mask = match scale.axes() {
            ScaleAxes::Horizontal => Vec3::new(1.0, 0.0, 1.0),
            ScaleAxes::All => Vec3::ONE,
        };
        let mut judged: BTreeSet<u64> = BTreeSet::new();
        let mut effective: BTreeMap<u64, f32> = BTreeMap::new();
        for &(assembly, start) in starts {
            if judged.contains(&handle_key(assembly)) {
                continue;
            }
            let ensemble = self.ensemble_assemblies(assembly);
            judged.extend(ensemble.iter().map(|member| handle_key(*member)));
            let Some(root) = self
                .members
                .get(&handle_key(assembly))
                .and_then(|members| members.first())
                .copied()
            else {
                continue;
            };
            let Some(body) = self.inner.bodies.get(root.handle()) else {
                continue;
            };
            // Un ensemble qui dort, que l'activité suspend ou qu'on mène à la main garde son dernier jugement : son
            // déplacement est nul, et le rapport ne doit pas osciller.
            if !body.is_dynamic() || body.is_sleeping() || self.forced_sleep.contains_key(&root) {
                for member in &ensemble {
                    if let Some(last) = self.effective_scales.get(&handle_key(*member)) {
                        effective.insert(handle_key(*member), *last);
                    }
                }
                continue;
            }
            let moved = body.position().translation - start;
            let s_eff = self.ensemble_scale(&ensemble);
            for member in &ensemble {
                effective.insert(handle_key(*member), s_eff);
            }
            if s_eff <= 1.0 {
                continue;
            }
            let back = -(moved * mask) * (1.0 - 1.0 / s_eff);
            if back != Vec3::ZERO && back.is_finite() {
                self.translate_ensemble(&ensemble, back);
            }
        }
        self.effective_scales = effective;
    }

    /// `s_eff` d'un ensemble : l'échelle du monde pour la distance de son plus proche voisin, le collider qui n'est pas
    /// à lui le plus proche de n'importe lequel des siens. Sans voisin à moins de `far`, l'échelle entière.
    fn ensemble_scale(&self, ensemble: &[Handle]) -> f32 {
        let scale = self.distance_scale;
        let own: Vec<_> = ensemble
            .iter()
            .filter_map(|member| self.members.get(&handle_key(*member)))
            .flatten()
            .map(|id| id.handle())
            .collect();
        let pipeline = self.query_pipeline(RapierQueryFilter::new().exclude_sensors());
        let reach = Vector::splat(scale.far());
        let mut nearest = f32::INFINITY;
        for &handle in &own {
            let Some(body) = self.inner.bodies.get(handle) else {
                continue;
            };
            for &collider_handle in body.colliders() {
                let Some(collider) = self.inner.colliders.get(collider_handle) else {
                    continue;
                };
                if collider.is_sensor() {
                    continue;
                }
                let aabb = collider.compute_aabb();
                let wide = Aabb::new(aabb.mins - reach, aabb.maxs + reach);
                for (_, other) in pipeline.intersect_aabb_conservative(wide) {
                    if other.parent().is_some_and(|parent| own.contains(&parent)) {
                        continue;
                    }
                    let Ok(gap) = query::distance(
                        collider.position(),
                        collider.shape(),
                        other.position(),
                        other.shape(),
                    ) else {
                        continue;
                    };
                    nearest = nearest.min(gap);
                    if nearest <= scale.near() {
                        return 1.0;
                    }
                }
            }
        }
        scale.effective(nearest)
    }

    /// Translate d'un même vecteur tous les corps de l'ensemble, sans toucher aux vitesses ni réveiller ce que
    /// l'activité endort.
    fn translate_ensemble(&mut self, ensemble: &[Handle], by: Vec3) {
        for member in ensemble {
            let bodies = self
                .members
                .get(&handle_key(*member))
                .cloned()
                .unwrap_or_default();
            for id in bodies {
                let suspended = self.forced_sleep.contains_key(&id);
                let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
                    continue;
                };
                let pose = *body.position();
                let moved = RapierPose::from_parts(pose.translation + by, pose.rotation);
                body.set_position(moved, !suspended);
                if body.is_kinematic() {
                    body.set_next_kinematic_position(moved);
                }
            }
        }
    }
}
