//! La collision déformée dans la session (C-45, ADR-238) : ce que la definition compilée dit de ses colliders au repos, et ce
//! que le refit publie.

use crate::assembly::Prepared;
use ax_asset::deform::world_transforms;
use ax_deform::CompiledRegions;
use ax_model::dm::physics::{collider_flags, ColliderDesc, ColliderShape};
use ax_model::dm::scene::NodeDesc;
use ax_physics::ImpactTarget;
use ax_refit::{RefitReport, RestAssembly, RestCollider, RestPart};
use ax_telemetry::{MetricId, Telemetry, TelemetryBuilder};
use std::sync::Arc;

/// Les régions d'un asset, et le node racine de chaque corps.
type Regions<'a> = Option<(&'a CompiledRegions, &'a [u32])>;

/// La collision au repos d'une definition ; `None` si aucun de ses colliders ne se refait.
///
/// Un collider suit le champ là où ses chocs arrivent ([`crate::impacts::targets`]). Un asset qui porte ses régions dit lesquelles
/// sont à la pièce du collider : lui seul les suit, dans leur repère (ADR-245 D6). Sans elles, ce sont celles que
/// `SET_DEFORM_REGIONS` donnera à sa part de la definition, au repère de cette part.
pub(crate) fn rest(
    prepared: &Prepared,
    nodes: &[NodeDesc],
    colliders: &[ColliderDesc],
    children: &[ColliderDesc],
    targets: &[Vec<ImpactTarget>],
    regions: Regions<'_>,
) -> Option<Arc<RestAssembly>> {
    let world = regions.map_or_else(Vec::new, |_| world_transforms(nodes));
    let bodies = prepared
        .bodies
        .iter()
        .zip(&prepared.carriers)
        .zip(targets)
        .enumerate()
        .map(|(body, ((built, carriers), targets))| {
            built
                .colliders
                .iter()
                .zip(carriers)
                .zip(targets)
                .map(|((collider, node), target)| {
                    let carrier = nodes.get(*node as usize);
                    let desc = carrier.and_then(|node| colliders.get(node.collider as usize));
                    let flags = desc.map_or(0, |desc| desc.flags);
                    let part = match regions {
                        None => Some(RestPart {
                            index: target.part,
                            regions: None,
                            translation: target.part_translation,
                            rotation: target.part_rotation,
                        }),
                        Some((regions, roots)) => followed(regions, carrier, target).map(|ranks| {
                            let place = &regions.placements()[usize::from(ranks[0])];
                            let (translation, rotation) = crate::impacts::region_pose(
                                &prepared.anatomy,
                                &world,
                                roots,
                                body,
                                place,
                            );
                            RestPart {
                                index: target.part,
                                regions: Some(ranks),
                                translation,
                                rotation,
                            }
                        }),
                    };
                    let bends = flags & collider_flags::REFITTABLE != 0
                        || part.as_ref().is_some_and(|part| part.regions.is_some());
                    RestCollider {
                        collider: collider.clone(),
                        part,
                        refittable: bends && flags & collider_flags::NO_REFIT == 0,
                        kept_children: desc.map_or_else(Vec::new, |d| kept_children(d, children)),
                    }
                })
                .collect()
        })
        .collect();
    RestAssembly::new(bodies).map(Arc::new)
}

/// Les régions de l'asset qu'un collider suit : celles de la pièce de la région qu'il nomme, sinon de la pièce de son node. Un
/// collider qu'aucun node ne porte, celui de l'asset entier, suit la seule pièce qui en ait. Jamais vide.
fn followed(
    regions: &CompiledRegions,
    carrier: Option<&NodeDesc>,
    target: &ImpactTarget,
) -> Option<Vec<u16>> {
    let descs = regions.descs();
    let part = match (descs.get(usize::from(target.region)), carrier) {
        (Some(named), _) => named.part,
        (None, Some(node)) => node.part,
        (None, None) => {
            let first = descs.first()?.part;
            if descs.iter().any(|desc| desc.part != first) {
                return None;
            }
            first
        }
    };
    let ranks: Vec<u16> = (0u16..)
        .zip(descs)
        .zip(regions.placements())
        .filter(|((_, desc), place)| desc.part == part && place.rigid)
        .map(|((rank, _), _)| rank)
        .collect();
    (!ranks.is_empty()).then_some(ranks)
}

fn kept_children(desc: &ColliderDesc, children: &[ColliderDesc]) -> Vec<usize> {
    let ColliderShape::Compound {
        children_offset,
        children_count,
    } = desc.shape
    else {
        return Vec::new();
    };
    children
        .iter()
        .skip(children_offset as usize)
        .take(children_count as usize)
        .enumerate()
        .filter(|(_, child)| child.flags & collider_flags::NO_REFIT != 0)
        .map(|(rank, _)| rank)
        .collect()
}

/// Ce que le refit publie (R-500, 31.1).
#[derive(Debug, Clone, Copy)]
pub(crate) struct RefitMetrics {
    applied: MetricId,
    restored: MetricId,
    failed: MetricId,
    deferred: MetricId,
    pending: MetricId,
    assemblies: MetricId,
    lag: MetricId,
    step: MetricId,
}

impl RefitMetrics {
    pub(crate) fn register(builder: &mut TelemetryBuilder) -> Self {
        let mut counter = |name: &str| {
            builder
                .counter(&format!("axion.refit.{name}"), "count")
                .expect("métrique de refit")
        };
        let [applied, restored, failed, deferred] =
            ["applied", "restored", "failed", "deferred"].map(&mut counter);
        let mut gauge =
            |name: &str, unit: &'static str| builder.gauge(name, unit).expect("jauge de refit");
        Self {
            applied,
            restored,
            failed,
            deferred,
            pending: gauge("axion.refit.pending", "count"),
            assemblies: gauge("axion.refit.assemblies", "count"),
            // Une jauge est entière : le retard se dit en micromètres.
            lag: gauge("axion.deform.collider_lag_um", "um"),
            step: builder
                .duration("axion.refit.step_ns")
                .expect("métrique du pas de refit"),
        }
    }

    pub(crate) fn record(
        &self,
        registry: &Telemetry,
        report: &RefitReport,
        deformed: usize,
        nanos: u64,
    ) {
        registry.add(self.applied, u64::from(report.applied));
        registry.add(self.restored, u64::from(report.restored));
        registry.add(self.failed, u64::from(report.failed));
        registry.add(self.deferred, u64::from(report.pending));
        registry.set(self.pending, u64::from(report.pending));
        registry.set(self.assemblies, deformed as u64);
        registry.set(self.lag, (f64::from(report.lag) * 1.0e6) as u64);
        registry.record(self.step, nanos);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::impacts::tests::{node, regions};
    use ax_model::dm::scene::{NONE_U16, NONE_U32};

    /// T-1417 — un collider que nul node ne porte ne choisit pas entre deux pièces, mais suit la région qu'on lui nomme.
    #[test]
    fn t1417_un_collider_sans_node_ne_devine_pas_sa_piece() {
        let nodes = [node(NONE_U32, 0, NONE_U16), node(0, 1, NONE_U16)];
        let regions = regions(&nodes);
        let mut target = ImpactTarget::default();
        assert_eq!(followed(&regions, None, &target), None);
        target.region = 1;
        assert_eq!(followed(&regions, None, &target), Some(vec![1]));
    }
}
