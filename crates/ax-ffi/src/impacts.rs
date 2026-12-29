//! Les impacts à la frontière (C-41, ADR-235 D6, D9) : ce qu'un choc frappe sur chaque collider d'une definition, et le
//! rapport que Java lit.

use ax_math::{Quat, Vec3};
use ax_model::dm::definition::SummaryNode;
use ax_model::dm::impact_report::{ImpactReport, ImpactSectionHeader};
use ax_model::dm::physics::ColliderDesc;
use ax_model::dm::scene::{NodeDesc, NONE_U16, NONE_U32};
use ax_physics::{ImpactCounters, ImpactTarget, ResolvedImpact};

/// Ce qu'un choc frappe sur chaque collider de chaque corps, au rang où [`crate::assembly`] l'a rangé.
///
/// La part est celle que le collider nomme, sinon la part de la definition dont le node racine est le plus proche ancêtre
/// du node porteur, sinon la racine (FM-32). `parts` donne le node racine de chaque part de la definition.
pub(crate) fn targets(
    bodies: usize,
    colliders: &[ColliderDesc],
    nodes: &[NodeDesc],
    anatomy: &[SummaryNode],
    parts: &[u32],
) -> Vec<Vec<ImpactTarget>> {
    let mut targets: Vec<Vec<ImpactTarget>> = vec![Vec::new(); bodies];
    for (index, collider) in colliders.iter().enumerate() {
        let carrier = nodes
            .iter()
            .position(|node| node.collider as usize == index && node.collider != NONE_U32);
        let body = carrier
            .and_then(|node| anatomy.get(node))
            .map_or(0, |node| node.body as usize);
        let Some(slot) = targets.get_mut(body) else {
            continue;
        };
        let part = if usize::from(collider.part) < parts.len() {
            Some(collider.part)
        } else {
            carrier.and_then(|node| nearest_part(nodes, parts, node))
        };
        let mut target = ImpactTarget {
            zone: collider.damage_zone,
            region: if collider.region == NONE_U16 {
                carrier.map_or(NONE_U16, |node| nodes[node].region)
            } else {
                collider.region
            },
            ..ImpactTarget::default()
        };
        if let Some(part) = part {
            target.part = part;
            // Le repère de la part est celui de son node racine ; dans un autre corps que le collider, il n'y est pas fixe :
            // le repère du corps le remplace.
            if let Some(root) = anatomy
                .get(parts[usize::from(part)] as usize)
                .filter(|root| root.body as usize == body)
            {
                target.part_translation = Vec3::from_array(root.translation);
                target.part_rotation = Quat::from_array(root.rotation);
            }
        }
        slot.push(target);
    }
    targets
}

/// La part dont le node racine est `node` ou son plus proche ancêtre. Une chaîne plus longue que la table est un cycle, que
/// C-22 refuse : elle s'arrête là.
fn nearest_part(nodes: &[NodeDesc], parts: &[u32], node: usize) -> Option<u16> {
    let mut current = node;
    for _ in 0..nodes.len() {
        if let Some(rank) = parts.iter().position(|root| *root as usize == current) {
            return u16::try_from(rank).ok();
        }
        let parent = nodes.get(current)?.parent;
        if parent == NONE_U32 {
            return None;
        }
        current = parent as usize;
    }
    None
}

/// Écrit la section des impacts de `SIM_OUT` (schéma 25).
pub(crate) fn write_section(
    impacts: &[ResolvedImpact],
    counters: &ImpactCounters,
    out: &mut Vec<u8>,
) {
    let header = ImpactSectionHeader {
        aggregated: counters.aggregated,
        rejected: counters.rejected,
        clipped: counters.clipped,
        deep_clamped: counters.deep_clamped,
        energy_sum: counters.energy_sum,
    };
    let reports: Vec<ImpactReport> = impacts.iter().map(report).collect();
    ImpactReport::write_section(&header, &reports, out);
}

fn report(impact: &ResolvedImpact) -> ImpactReport {
    let desc = &impact.desc;
    ImpactReport {
        assembly: desc.assembly,
        other: desc.other,
        point: impact.point.to_array(),
        normal: impact.normal.to_array(),
        energy: desc.energy,
        normal_energy: desc.normal_energy,
        shear_energy: desc.shear_energy,
        rel_speed: desc.rel_speed,
        effective_mass: desc.effective_mass,
        indenter_radius: desc.indenter_radius,
        contact_area: desc.contact_area,
        depth: impact.depth,
        seq: desc.seq,
        author: desc.author,
        other_entity: impact.other_entity,
        part: desc.part,
        zone: desc.zone,
        region: desc.region,
        material_self: desc.material_self,
        material_other: desc.material_other,
        source: desc.source,
        flags: desc.flags,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_model::dm::geometry::Transform;
    use ax_model::dm::physics::ColliderShape;

    fn node(parent: u32, collider: u32, region: u16) -> NodeDesc {
        NodeDesc {
            name_hash: 0,
            parent,
            local: Transform::identity(),
            flags: 0,
            mesh: NONE_U32,
            collider,
            bone: NONE_U32,
            part: NONE_U16,
            region,
            lod_mask: u8::MAX,
            state: 0,
            mesh_count: 0,
        }
    }

    fn boite(part: u16, zone: u16, region: u16) -> ColliderDesc {
        ColliderDesc {
            shape: ColliderShape::Box {
                half_extents: [0.25; 3],
            },
            local: Transform::identity(),
            material: NONE_U16,
            _pad: 0,
            group: u32::MAX,
            mask: u32::MAX,
            flags: 0,
            density: 1000.0,
            damage_zone: zone,
            part,
            region,
            _pad2: 0,
            hull_points_offset: 0,
            hull_points_count: 0,
        }
    }

    fn pose(body: u32, x: f32) -> SummaryNode {
        SummaryNode {
            parent: NONE_U32,
            body,
            translation: [x, 0.0, 0.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        }
    }

    /// Racine (part 1) → caisse sans part ; porte (part 0) sur un second corps ; un collider sans node.
    #[test]
    fn t1351_chaque_collider_dit_la_part_la_zone_et_la_region_qu_un_choc_frappe() {
        let nodes = [
            node(NONE_U32, NONE_U32, NONE_U16),
            node(0, 1, 4),
            node(1, 2, NONE_U16),
        ];
        let anatomy = [pose(0, 1.0), pose(0, 2.0), pose(1, 3.0)];
        let colliders = [
            boite(NONE_U16, NONE_U16, NONE_U16),
            boite(NONE_U16, 6, NONE_U16),
            boite(NONE_U16, 7, 8),
        ];
        let found = targets(2, &colliders, &nodes, &anatomy, &[2, 0]);
        assert_eq!(found[0].len(), 2);
        assert_eq!(found[1].len(), 1);
        // Sans node porteur : la racine de l'assembly, au repère du corps.
        assert_eq!(found[0][0], ImpactTarget::default());
        // La caisse n'est pas une part : celle de son ancêtre, à la pose de cet ancêtre.
        assert_eq!(
            (found[0][1].part, found[0][1].zone, found[0][1].region),
            (1, 6, 4)
        );
        assert_eq!(found[0][1].part_translation, Vec3::X);
        assert_eq!(
            (found[1][0].part, found[1][0].zone, found[1][0].region),
            (0, 7, 8)
        );
        assert_eq!(found[1][0].part_translation, Vec3::X * 3.0);
    }

    /// Le collider qui nomme sa part l'emporte sur la hiérarchie ; une part d'un autre corps garde le repère du corps.
    #[test]
    fn t1351_la_part_nommee_l_emporte() {
        let nodes = [node(NONE_U32, 0, NONE_U16), node(0, NONE_U32, NONE_U16)];
        let anatomy = [pose(0, 1.0), pose(1, 3.0)];
        let found = targets(
            2,
            &[boite(1, NONE_U16, NONE_U16)],
            &nodes,
            &anatomy,
            &[0, 1],
        );
        assert_eq!(found[0][0].part, 1);
        assert_eq!(found[0][0].part_translation, Vec3::ZERO);
    }
}
