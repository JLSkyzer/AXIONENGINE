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
//! - **Les voisins d'ailleurs** (précision du 2026-12-17, A178) : un monde ne connaît que sa grappe. Le pilote lui passe,
//!   par ensemble, la distance du plus proche voisin des **autres grappes** de la dimension et du **relief** des chunks
//!   chargés ([`crate::sim::TerrainColumn`]) ; `s_eff` se juge sur la plus petite des deux.
//! - **Le réglage d'une assembly** (précision du 2026-12-17, A181, CAP-117) : une assembly peut porter le sien, qui
//!   remplace pour elle celui de la dimension (une échelle de 1 l'en exempte). Chaque membre d'un ensemble donne
//!   l'échelle de son réglage à la distance du plus proche voisin de l'ensemble ; l'ensemble prend **la plus petite**,
//!   avec ses axes : un membre sans échelle le tient à 1, quel que soit l'ordre des membres. La recherche porte jusqu'au
//!   plus grand `far` des membres.

use super::{handle_key, PhysicsWorld};
use crate::distance_scale::{DistanceScale, ScaleAxes};
use ax_math::Vec3;
use ax_model::dm::handle::Handle;
use rapier3d::parry::bounding_volume::Aabb;
use rapier3d::parry::query;
use rapier3d::prelude::{Pose as RapierPose, QueryFilter as RapierQueryFilter, Vector};
use std::collections::{BTreeMap, BTreeSet};

/// Les réglages d'échelle des membres d'un ensemble (A181) : chacun le sien, ou celui de la dimension. `near` et `far`
/// sont les plus grands des membres : en deçà de `near`, tous valent 1 ; au-delà de `far`, chacun vaut son échelle.
#[derive(Clone, Debug)]
pub(crate) struct EnsembleScale {
    settings: Vec<DistanceScale>,
    /// La plus grande distance en deçà de laquelle un membre vaut 1 : au-dessous, l'ensemble vaut 1.
    pub(crate) near: f32,
    /// La plus grande distance où un membre fond encore : au-delà, la distance ne change plus rien.
    pub(crate) far: f32,
}

impl EnsembleScale {
    /// `s_eff` de l'ensemble à `distance` blocs du plus proche voisin, et ses axes : la plus petite échelle de ses
    /// membres ; à égalité, les axes horizontaux l'emportent sur `all`, quel que soit l'ordre des membres.
    pub(crate) fn effective(&self, distance: f32) -> (f32, ScaleAxes) {
        self.settings
            .iter()
            .map(|setting| (setting.effective(distance), setting.axes()))
            .fold((f32::INFINITY, ScaleAxes::All), |least, (scale, axes)| {
                if scale < least.0 || (scale == least.0 && axes == ScaleAxes::Horizontal) {
                    (scale, axes)
                } else {
                    least
                }
            })
    }
}

/// Un collider d'un ensemble, en coordonnées du monde, pour mesurer son voisinage dans un autre monde (ADR-207 D5,
/// précision du 2026-12-17).
#[derive(Clone)]
pub(crate) struct ScaleProbe {
    /// La position du collider.
    pub(crate) translation: ax_math::DVec3,
    /// Sa rotation.
    pub(crate) rotation: ax_math::Quat,
    /// Sa forme.
    pub(crate) shape: rapier3d::prelude::SharedShape,
    /// Le coin bas de sa boîte englobante.
    pub(crate) min: ax_math::DVec3,
    /// Le coin haut de sa boîte englobante.
    pub(crate) max: ax_math::DVec3,
}

impl PhysicsWorld {
    /// Règle l'échelle des distances de ce monde (ADR-207 D5). `DistanceScale::NONE` la retire : plus rien ne se
    /// calcule, et les échelles effectives retombent à 1, sauf celles des assemblies qui portent leur propre réglage
    /// (A181), rejugées au prochain pas.
    pub fn set_distance_scale(&mut self, scale: DistanceScale) {
        self.distance_scale = scale;
        if scale.is_none() {
            let judged: Vec<Handle> = self
                .members
                .iter()
                .filter(|(key, _)| self.effective_scales.contains_key(*key))
                .filter_map(|(_, members)| self.identity.get(members.first()?))
                .map(|identity| identity.assembly)
                .collect();
            self.forget_unscaled_judgments(&judged);
        }
    }

    /// Oublie le dernier jugement des ensembles d'`assemblies` que plus aucune échelle ne touche : un ensemble dont un
    /// membre est sans échelle (ni propre, ni de dimension) vaut 1, et rien ne le rejugera si le monde n'a plus aucun
    /// réglage (`scale_start` rend `None`) ou si l'ensemble dort (il garde alors son dernier jugement). L'absence du
    /// rapport vaut 1 : [`assembly_distance_scale`](Self::assembly_distance_scale). `effective_scales` ne se lit que pour
    /// ce rapport : aucun pas n'en dépend.
    fn forget_unscaled_judgments(&mut self, assemblies: &[Handle]) {
        let mut unscaled: BTreeSet<u64> = BTreeSet::new();
        for assembly in assemblies {
            if unscaled.contains(&handle_key(*assembly)) {
                continue;
            }
            let ensemble = self.ensemble_assemblies(*assembly);
            if self.ensemble_scale_settings(&ensemble).is_none() {
                unscaled.extend(ensemble.iter().map(|member| handle_key(*member)));
            }
        }
        self.effective_scales
            .retain(|key, _| !unscaled.contains(key));
    }

    /// L'échelle des distances de ce monde.
    #[must_use]
    pub fn distance_scale(&self) -> DistanceScale {
        self.distance_scale
    }

    /// Pose (`Some`) ou retire (`None`) l'échelle des distances propre à une assembly (A181, CAP-117) : elle remplace
    /// pour elle celle de la dimension. Faux, sans rien changer, pour une assembly sans corps dans ce monde.
    pub fn set_assembly_distance_scale(
        &mut self,
        assembly: Handle,
        setting: Option<DistanceScale>,
    ) -> bool {
        let key = handle_key(assembly);
        if !self.members.contains_key(&key) {
            return false;
        }
        match setting {
            Some(setting) => {
                self.assembly_scales.insert(key, setting);
            }
            None => {
                self.assembly_scales.remove(&key);
            }
        }
        // Un réglage qui laisse l'ensemble sans échelle (le retrait dans un monde qui n'en a pas, l'exemption) rend 1 tout
        // de suite : le monde ne le jugerait plus, ou l'ensemble dort.
        self.forget_unscaled_judgments(&[assembly]);
        true
    }

    /// L'échelle des distances propre à une assembly (A181) ; `None` sans réglage.
    #[must_use]
    pub fn assembly_own_distance_scale(&self, assembly: Handle) -> Option<DistanceScale> {
        self.assembly_scales.get(&handle_key(assembly)).copied()
    }

    /// Les réglages des membres d'un ensemble (A181) ; `None` si l'un d'eux est sans échelle — l'ensemble reste à 1,
    /// rien n'est à chercher.
    pub(crate) fn ensemble_scale_settings(&self, ensemble: &[Handle]) -> Option<EnsembleScale> {
        let mut settings = Vec::with_capacity(ensemble.len());
        for member in ensemble {
            let setting = self
                .assembly_scales
                .get(&handle_key(*member))
                .copied()
                .unwrap_or(self.distance_scale);
            if setting.is_none() {
                return None;
            }
            settings.push(setting);
        }
        let near = settings.iter().fold(0.0_f32, |most, s| most.max(s.near()));
        let far = settings.iter().fold(0.0_f32, |most, s| most.max(s.far()));
        (!settings.is_empty()).then_some(EnsembleScale {
            settings,
            near,
            far,
        })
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
        // A181 : une assembly qui porte son propre réglage se juge même dans une dimension sans échelle.
        if self.distance_scale.is_none() && self.assembly_scales.is_empty() {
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
    ///
    /// `foreign` donne, par assembly (clé de handle), la distance du plus proche voisin que ce monde ne porte pas —
    /// autres grappes, relief — ; une assembly absente n'en a aucun à moins de `far`.
    pub(crate) fn apply_distance_scale(
        &mut self,
        starts: &[(Handle, Vec3)],
        foreign: &BTreeMap<u64, f32>,
    ) {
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
            // A181 : un membre sans échelle tient l'ensemble à 1.
            let Some(settings) = self.ensemble_scale_settings(&ensemble) else {
                for member in &ensemble {
                    effective.insert(handle_key(*member), 1.0);
                }
                continue;
            };
            let elsewhere = ensemble
                .iter()
                .filter_map(|member| foreign.get(&handle_key(*member)))
                .fold(f32::INFINITY, |nearest, gap| nearest.min(*gap));
            let (s_eff, axes) = self.ensemble_scale(&ensemble, elsewhere, &settings);
            for member in &ensemble {
                effective.insert(handle_key(*member), s_eff);
            }
            if s_eff <= 1.0 {
                continue;
            }
            let mask = match axes {
                ScaleAxes::Horizontal => Vec3::new(1.0, 0.0, 1.0),
                ScaleAxes::All => Vec3::ONE,
            };
            let back = -(moved * mask) * (1.0 - 1.0 / s_eff);
            if back != Vec3::ZERO && back.is_finite() {
                self.translate_ensemble(&ensemble, back);
            }
        }
        self.effective_scales = effective;
    }

    /// `s_eff` d'un ensemble et ses axes : les réglages de ses membres pour la distance de son plus proche voisin, le
    /// collider qui n'est pas à lui le plus proche de n'importe lequel des siens, ou `elsewhere`, le plus proche de ce
    /// que ce monde ne porte pas, s'il est plus près. Sans voisin à moins de `far`, l'échelle entière.
    fn ensemble_scale(
        &self,
        ensemble: &[Handle],
        elsewhere: f32,
        scale: &EnsembleScale,
    ) -> (f32, ScaleAxes) {
        if elsewhere <= scale.near {
            return scale.effective(elsewhere);
        }
        let own: Vec<_> = ensemble
            .iter()
            .filter_map(|member| self.members.get(&handle_key(*member)))
            .flatten()
            .map(|id| id.handle())
            .collect();
        let pipeline = self.query_pipeline(RapierQueryFilter::new().exclude_sensors());
        let reach = Vector::splat(scale.far);
        let mut nearest = elsewhere;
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
                    if nearest <= scale.near {
                        return scale.effective(nearest);
                    }
                }
            }
        }
        scale.effective(nearest)
    }

    /// Les assemblies dont l'échelle se jugera après ce pas : la première de chaque ensemble éveillé, dynamique et que
    /// l'activité ne suspend pas — celles dont [`apply_distance_scale`](Self::apply_distance_scale) mesure le voisinage
    /// —, chacune avec la bande de son ensemble (A181) et ses colliders, hors capteurs, en coordonnées du monde. Un
    /// ensemble qu'un membre sans échelle tient à 1 n'a rien à chercher.
    pub(crate) fn scale_probes(
        &self,
        starts: &[(Handle, Vec3)],
    ) -> Vec<(Handle, EnsembleScale, Vec<ScaleProbe>)> {
        let origin = self.origin();
        let mut judged: BTreeSet<u64> = BTreeSet::new();
        let mut probes = Vec::new();
        for &(assembly, _) in starts {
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
            if !body.is_dynamic() || body.is_sleeping() || self.forced_sleep.contains_key(&root) {
                continue;
            }
            let Some(settings) = self.ensemble_scale_settings(&ensemble) else {
                continue;
            };
            let mut shapes = Vec::new();
            for member in &ensemble {
                for id in self.members.get(&handle_key(*member)).into_iter().flatten() {
                    let Some(body) = self.inner.bodies.get(id.handle()) else {
                        continue;
                    };
                    for &collider_handle in body.colliders() {
                        let Some(collider) = self.inner.colliders.get(collider_handle) else {
                            continue;
                        };
                        if collider.is_sensor() {
                            continue;
                        }
                        let pose = collider.position();
                        let aabb = collider.compute_aabb();
                        shapes.push(ScaleProbe {
                            translation: origin.to_world(pose.translation),
                            rotation: pose.rotation,
                            shape: collider.shared_shape().clone(),
                            min: origin.to_world(aabb.mins),
                            max: origin.to_world(aabb.maxs),
                        });
                    }
                }
            }
            probes.push((assembly, settings, shapes));
        }
        probes
    }

    /// La distance, en blocs, du collider de ce monde le plus proche de l'une des sondes — un ensemble d'une autre
    /// grappe —, hors capteurs ; l'infini sans collider à moins de `reach`. S'arrête dès `enough` atteint.
    pub(crate) fn nearest_to(&self, probes: &[ScaleProbe], reach: f32, enough: f32) -> f32 {
        let origin = self.origin();
        let pipeline = self.query_pipeline(RapierQueryFilter::new().exclude_sensors());
        let wide = Vector::splat(reach);
        let mut nearest = f32::INFINITY;
        for probe in probes {
            let mins = origin.to_local(probe.min);
            let maxs = origin.to_local(probe.max);
            let pose = RapierPose::from_parts(origin.to_local(probe.translation), probe.rotation);
            for (_, other) in
                pipeline.intersect_aabb_conservative(Aabb::new(mins - wide, maxs + wide))
            {
                let Ok(gap) =
                    query::distance(&pose, probe.shape.as_ref(), other.position(), other.shape())
                else {
                    continue;
                };
                nearest = nearest.min(gap);
                if nearest <= enough {
                    return nearest;
                }
            }
        }
        nearest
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
