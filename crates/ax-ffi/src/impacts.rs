//! Les impacts à la frontière (C-41, ADR-235 D6, D9) : ce qu'un choc frappe sur chaque collider d'une definition, et le
//! rapport que Java lit.

use crate::definition::GENERIC_STEEL;
use ax_asset::deform::{world_transforms, Affine};
use ax_deform::compiled::Placement;
use ax_deform::CompiledRegions;
use ax_math::{Mat3, Quat, Vec3};
use ax_model::dm::damage::{DamageDesc, DamageZoneDesc};
use ax_model::dm::definition::{Definition, SummaryNode};
use ax_model::dm::impact_report::{ImpactReport, ImpactSectionHeader};
use ax_model::dm::physics::ColliderDesc;
use ax_model::dm::scene::{NodeDesc, NONE_U16, NONE_U32};
use ax_physics::{
    DamageProfile, ImpactCells, ImpactCounters, ImpactTarget, PartProfile, ResolvedImpact,
};

/// Pour chaque zone de dommage dans l'ordre de la definition : le node qu'elle couvre ([`NONE_U32`] sans), la part qu'elle
/// couvre et la région de déformation qu'elle couvre, par son rang dans l'asset ([`NONE_U16`] sans, l'un et l'autre).
pub(crate) type ZoneLinks = Vec<(u32, u16, u16)>;

/// Ce qu'un choc frappe sur chaque collider de chaque corps, au rang où [`crate::assembly`] l'a rangé.
///
/// La part est celle que le collider nomme, sinon la part de la definition dont le node racine est le plus proche ancêtre
/// du node porteur, sinon la racine (FM-32). `parts` donne le node racine de chaque part de la definition.
///
/// `regions` donne les régions de l'asset et le node racine de chaque corps. Un collider dont la région y est reçoit sa maille, et le
/// repère de la part de cette région : celui où le champ vit (ADR-245 D7).
/// `zones` donne, pour chaque zone de dommage de la definition dans son ordre, le node, la part et la région qu'elle couvre
/// (voir [`ZoneLinks`]). La zone d'un collider est celle du node le plus proche, lui-même ou un ancêtre, qui en nomme une ;
/// sinon celle de sa région ; sinon celle de sa part ; sinon, sans zone déclarée, celle que l'asset lui donne (ADR-236 D6).
pub(crate) fn targets(
    bodies: usize,
    colliders: &[ColliderDesc],
    nodes: &[NodeDesc],
    anatomy: &[SummaryNode],
    parts: &[u32],
    regions: Option<(&CompiledRegions, &[u32])>,
    zones: &[(u32, u16, u16)],
) -> Vec<Vec<ImpactTarget>> {
    let world = regions.map_or_else(Vec::new, |_| world_transforms(nodes));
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
            carrier.and_then(|node| part_of_node(nodes, parts, node))
        };
        // Un collider généré (« chassis_collider ») ne porte aucune région : ses chocs arrivent sur la pièce qui le porte, dont la
        // première région est celle que `refit::followed` lui fait suivre. Sans cela, un coup sur lui abîmerait la santé de sa
        // pièce sans jamais creuser sa tôle.
        let mut whole = false;
        let region = if collider.region != NONE_U16 {
            collider.region
        } else {
            carrier
                .map(|node| nodes[node].region)
                .filter(|region| *region != NONE_U16)
                .or_else(|| {
                    let (regions, _) = regions?;
                    let part = nodes[carrier?].part;
                    first_region_of_part(regions, part)
                })
                // Ni le collider, ni son node, ni la pièce de l'asset de son node n'ont de région (un asset sans pièce déclarée : la
                // seule pièce de l'asset est celle du mesh, le collider est un frère) : la tôle de la part de la definition qui le
                // porte, la première région rigide que son node racine contient (ADR-241 D9, T-1590).
                .or_else(|| {
                    let (regions, _) = regions?;
                    // Seulement quand le node n'est d'aucune pièce de l'asset : une pièce déclarée qui n'a pas de région n'en
                    // emprunte pas une autre (T-1499).
                    (nodes[carrier?].part == NONE_U16).then_some(())?;
                    let root = *parts.get(usize::from(part?))?;
                    first_region_under(nodes, regions, root)
                })
                // Aucun node ne le porte : c'est le collider de l'asset entier (`collision.mode`). La première tôle de son corps ;
                // le champ creuse de lui-même les autres pièces à portée du choc (ADR-245 D7, T-1653).
                .or_else(|| {
                    let (regions, _) = regions.filter(|_| carrier.is_none())?;
                    let first = first_region_of_body(regions, anatomy, body);
                    whole = first.is_some();
                    first
                })
                .unwrap_or(NONE_U16)
        };
        let zone = if zones.is_empty() {
            collider.damage_zone
        } else {
            carrier
                .and_then(|node| zone_of_node(nodes, zones, node))
                .or_else(|| {
                    (region != NONE_U16)
                        .then(|| zones.iter().position(|(_, _, covered)| *covered == region))
                        .flatten()
                })
                .or_else(|| {
                    part.and_then(|part| zones.iter().position(|(_, covered, _)| *covered == part))
                })
                .and_then(|rank| u16::try_from(rank).ok())
                .unwrap_or(NONE_U16)
        };
        let mut target = ImpactTarget {
            zone,
            region,
            whole,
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
        if let Some((regions, roots)) = regions {
            let rank = usize::from(target.region);
            if let Some(cells) = regions.cells(rank) {
                target.cells = Some(ImpactCells {
                    center: Vec3::from_array(cells.center),
                    rotation: Quat::from_array(cells.rotation),
                    half: Vec3::from_array(cells.half),
                    resolution: cells.resolution,
                    thickness: cells.thickness,
                    max_disp: cells.max_disp,
                });
                let place = &regions.placements()[rank];
                (target.part_translation, target.part_rotation) =
                    region_pose(anatomy, &world, roots, body, place);
            }
        }
        slot.push(target);
    }
    targets
}

/// La première région rigide de la pièce de l'asset `part`, [`NONE`](NONE_U16) à défaut : celle dont `refit::followed` prend le
/// repère pour la collision de cette pièce.
fn first_region_of_part(regions: &CompiledRegions, part: u16) -> Option<u16> {
    if part == NONE_U16 {
        return None;
    }
    (0u16..)
        .zip(regions.descs())
        .zip(regions.placements())
        .find(|((_, desc), place)| desc.part == part && place.rigid)
        .map(|((rank, _), _)| rank)
}

/// La première région rigide dont le node racine est `root` ou en descend : la tôle que porte le sous-arbre d'une part de la
/// definition, [`NONE`](NONE_U16) à défaut. Une chaîne plus longue que la table est un cycle, que C-22 refuse : elle s'arrête là.
fn first_region_under(nodes: &[NodeDesc], regions: &CompiledRegions, root: u32) -> Option<u16> {
    if root == NONE_U32 {
        return None;
    }
    let under = |start: u32| {
        let mut current = start;
        for _ in 0..=nodes.len() {
            if current == root {
                return true;
            }
            match nodes.get(current as usize).map(|node| node.parent) {
                Some(parent) if parent != NONE_U32 => current = parent,
                _ => return false,
            }
        }
        false
    };
    (0u16..)
        .zip(regions.placements())
        .find(|(_, place)| place.rigid && under(place.root))
        .map(|(rank, _)| rank)
}

/// La première région rigide du corps `body`, [`NONE`](NONE_U16) à défaut. Une région que l'anatomie ne place pas est à la racine.
fn first_region_of_body(
    regions: &CompiledRegions,
    anatomy: &[SummaryNode],
    body: usize,
) -> Option<u16> {
    (0u16..)
        .zip(regions.placements())
        .find(|(_, place)| {
            place.rigid
                && anatomy
                    .get(place.root as usize)
                    .map_or(0, |root| root.body as usize)
                    == body
        })
        .map(|(rank, _)| rank)
}

/// Le repère d'une région vu du corps `body` : la pose de sa racine dans ce corps, ou sa pose de repos si un joint l'en détache.
pub(crate) fn region_pose(
    anatomy: &[SummaryNode],
    world: &[Affine],
    roots: &[u32],
    body: usize,
    place: &Placement,
) -> (Vec3, Quat) {
    anatomy
        .get(place.root as usize)
        .filter(|root| root.body as usize == body)
        .map_or_else(
            || rest_pose(world, roots, body, &place.to_asset),
            |root| {
                (
                    Vec3::from_array(root.translation),
                    Quat::from_array(root.rotation),
                )
            },
        )
}

/// Un repère rigide de l'asset, vu du corps `body` à la pose de repos. Une région peut s'étendre sur un corps qu'un joint détache de
/// la racine de sa part : sa matière suit ce corps, et ses coordonnées de repos restent les siennes.
fn rest_pose(world: &[Affine], roots: &[u32], body: usize, place: &Affine) -> (Vec3, Quat) {
    // Le corps racine a pour repère l'asset (ADR-151 D2).
    let root = roots
        .get(body)
        .filter(|_| body != 0)
        .and_then(|root| world.get(*root as usize));
    let vector = |v: [f64; 3]| Vec3::from_array(v.map(|c| c as f32));
    let rotation = |linear: &[[f64; 3]; 3]| {
        let column = |c: usize| vector([0, 1, 2].map(|r| linear[r][c])).normalize_or_zero();
        Quat::from_mat3(&Mat3::from_cols(column(0), column(1), column(2)))
    };
    let (at, turn) = (vector(place.translation), rotation(&place.linear));
    root.map_or((at, turn), |root| {
        let back = rotation(&root.linear).conjugate();
        (
            back * (at - vector(root.translation)),
            (back * turn).normalize(),
        )
    })
}

/// La part de la definition qui porte un node, et le matériau de la plus proche qui en déclare un : la racine (FM-32) et l'acier
/// générique (R-1032) à défaut.
pub(crate) fn owner(
    nodes: &[NodeDesc],
    parts: &[u32],
    materials: &[u16],
    node: usize,
) -> (u16, u16) {
    let part = part_of_node(nodes, parts, node).unwrap_or(0);
    // Une part déclarée plus loin l'emporte sur une précédente de même racine, comme pour les colliders.
    let (declared, named): (Vec<u32>, Vec<u16>) = parts
        .iter()
        .copied()
        .zip(materials.iter().copied())
        .rev()
        .filter(|(_, material)| *material != NONE_U16)
        .unzip();
    let material =
        part_of_node(nodes, &declared, node).map_or(GENERIC_STEEL, |rank| named[usize::from(rank)]);
    (part, material)
}

/// Le rang de la zone qui couvre `node` : celle de son plus proche ancêtre, lui compris, que la definition nomme.
fn zone_of_node(nodes: &[NodeDesc], zones: &[(u32, u16, u16)], node: usize) -> Option<usize> {
    let mut current = node;
    for _ in 0..nodes.len() {
        if let Some(rank) = zones
            .iter()
            .position(|(covered, _, _)| *covered != NONE_U32 && *covered as usize == current)
        {
            return Some(rank);
        }
        let parent = nodes.get(current)?.parent;
        if parent == NONE_U32 {
            return None;
        }
        current = parent as usize;
    }
    None
}

/// Ce que la definition dit du dommage, prêt pour le monde : les zones, et par part sa santé, ses seuils, sa part parente
/// (la plus proche part ancêtre dans l'arbre des nodes) et son matériau (ADR-236 D6).
///
/// `zones` est ce qu'attend [`targets`]. Une zone se situe par un node, une part ou une région : la région se retrouve par
/// l'empreinte de son nom dans celles que l'asset compilé porte (C-28) ; une région que l'asset n'a pas est refusée,
/// nommée, plutôt qu'ignorée.
pub(crate) fn damage_profile(
    definition: &Definition,
    asset_nodes: &[NodeDesc],
    ref_nodes: &[u32],
    parts: &[u32],
    regions: Option<&CompiledRegions>,
) -> Result<Option<(DamageProfile, ZoneLinks)>, String> {
    let Some(DamageDesc {
        zones: described,
        parts: described_parts,
    }) = definition.damage.as_ref()
    else {
        return Ok(None);
    };
    let mut links = Vec::with_capacity(described.len());
    for (rank, zone) in described.iter().enumerate() {
        let node = if zone.node == NONE_U32 {
            NONE_U32
        } else {
            ref_nodes
                .get(zone.node as usize)
                .copied()
                .unwrap_or(NONE_U32)
        };
        let region = if zone.region_hash == 0 {
            NONE_U16
        } else {
            let found = regions.and_then(|regions| {
                regions
                    .descs()
                    .iter()
                    .position(|desc| desc.name_hash == zone.region_hash)
                    .and_then(|at| u16::try_from(at).ok())
            });
            match found {
                Some(rank) => rank,
                // Une zone qui nomme aussi un node ou une part se résout sans elle : seule la région seule n'a pas d'autre appui.
                None if node == NONE_U32 && zone.part == NONE_U16 => {
                    return Err(format!(
                        "la zone de dommage {rank} ne se situe que par une région, que l'asset de la definition n'a pas : \
                         nomme une région de l'asset, un node ou une part"
                    ));
                }
                None => NONE_U16,
            }
        };
        links.push((node, zone.part, region));
    }
    let parts_profile = described_parts
        .iter()
        .enumerate()
        .map(|(rank, desc)| PartProfile {
            desc: *desc,
            parent: parts
                .get(rank)
                .filter(|root| **root != NONE_U32)
                .and_then(|root| asset_nodes.get(*root as usize))
                .filter(|root| root.parent != NONE_U32)
                .and_then(|root| nearest_part(asset_nodes, parts, root.parent as usize))
                .unwrap_or(NONE_U16),
            material: definition
                .parts
                .get(rank)
                .map_or(NONE_U16, |part| part.material),
        })
        .collect();
    let zones: Vec<DamageZoneDesc> = described.clone();
    Ok(Some((
        DamageProfile {
            zones,
            parts: parts_profile,
        },
        links,
    )))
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

/// La part de la definition qui porte `node`, par son node racine (`parts`).
///
/// C'est celle du node ou de son plus proche ancêtre. Mais une pièce de l'asset se nomme sur autant de nodes que l'auteur veut
/// (`axion.part`) : une calandre et un pare-chocs, frères, sont la même pièce, et la definition la désigne par l'un d'eux. En sortant
/// de cette pièce vers son ancêtre, une part dont la racine est au sommet d'une de ses branches l'emporte donc. Une part posée plus
/// bas dans une branche n'en est qu'un morceau : elle ne prend pas le reste.
fn part_of_node(nodes: &[NodeDesc], parts: &[u32], node: usize) -> Option<u16> {
    let piece = |node: u32| nodes.get(node as usize).map_or(NONE_U16, |node| node.part);
    let tops = |wanted: u16| {
        parts.iter().position(|root| {
            nodes
                .get(*root as usize)
                .is_some_and(|top| top.part == wanted && piece(top.parent) != wanted)
        })
    };
    let mut current = node;
    for _ in 0..nodes.len() {
        let here = nodes.get(current)?;
        let found = parts
            .iter()
            .position(|root| *root as usize == current)
            .or_else(|| {
                (here.part != NONE_U16 && piece(here.parent) != here.part)
                    .then(|| tops(here.part))
                    .flatten()
            });
        if let Some(rank) = found {
            return u16::try_from(rank).ok();
        }
        if here.parent == NONE_U32 {
            return None;
        }
        current = here.parent as usize;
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
pub(crate) mod tests {
    use super::*;
    use ax_model::dm::geometry::Transform;
    use ax_model::dm::physics::ColliderShape;

    pub(crate) fn node(parent: u32, collider: u32, region: u16) -> NodeDesc {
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
        let found = targets(2, &colliders, &nodes, &anatomy, &[2, 0], None, &[]);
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
            None,
            &[],
        );
        assert_eq!(found[0][0].part, 1);
        assert_eq!(found[0][0].part_translation, Vec3::ZERO);
    }

    /// Les régions d'une caisse (node 0) et d'une porte (node 1, à 3 m et tournée d'un quart de tour autour de `y`) dont la
    /// seconde région, rang 1, a la porte pour racine de part.
    pub(crate) fn regions(nodes: &[NodeDesc]) -> CompiledRegions {
        use ax_asset::a3d::DeformSection;
        use ax_model::dm::integrity::{DeformRegionDesc, StructuralPartDesc};
        let region = |part: u16| DeformRegionDesc {
            name_hash: u64::from(part),
            root_node: 0,
            part,
            res: [4, 3, 2],
            flags: 0,
            obb_center: [0.1, 0.2, 0.3],
            obb_half: [1.0, 0.5, 0.25],
            obb_rot: [0.0, 0.0, 0.0, 1.0],
            thickness: 0.002,
            max_disp: 0.1,
            anchor_mask_offset: 0,
            node_count: 24,
            hull_binding_offset: 0,
            hull_binding_count: 0,
            material: 0,
            _pad: 0,
        };
        let part = |root_node: u32| StructuralPartDesc {
            name_hash: 0,
            root_node,
            parent_part: NONE_U16,
            region_first: 0,
            region_count: 1,
            _pad: 0,
            _pad2: 0,
        };
        let section = DeformSection {
            regions: vec![region(0), region(1)],
            names: vec!["caisse".to_owned(), "porte".to_owned()],
            anchor_masks: vec![0; 3],
            bindings: Vec::new(),
            seams: Vec::new(),
            refined: Vec::new(),
        };
        CompiledRegions::new(section, &[part(0), part(1)], nodes, None).expect("régions")
    }

    /// T-1548 — un collider dont la région est connue reçoit sa maille et le repère de la part de cette région : lu de
    /// l'anatomie sur le même corps, calculé au repos sur un autre.
    #[test]
    fn t1548_un_choc_vise_la_maille_et_le_repere_de_sa_region() {
        let mut nodes = [node(NONE_U32, 0, 0), node(0, 1, 1)];
        nodes[1].local.translation = [3.0, 0.0, 0.0];
        let turn = [
            0.0,
            core::f32::consts::FRAC_1_SQRT_2,
            0.0,
            core::f32::consts::FRAC_1_SQRT_2,
        ];
        nodes[1].local.rotation = turn;
        let regions = regions(&nodes);
        let anatomy = [pose(0, 0.5), pose(1, 7.0)];
        let colliders = [
            boite(NONE_U16, NONE_U16, 0),
            boite(NONE_U16, NONE_U16, 1),
            boite(NONE_U16, NONE_U16, 9),
        ];
        let mut carried = nodes.to_vec();
        carried.push(node(0, 2, 9));
        let poses = [pose(0, 0.5), pose(1, 7.0), pose(0, 2.0)];
        let found = targets(
            2,
            &colliders,
            &carried,
            &poses,
            &[0],
            Some((&regions, &[0, 1])),
            &[],
        );
        let cells = found[0][0].cells.expect("la maille de la caisse");
        assert_eq!(cells.center, Vec3::new(0.1, 0.2, 0.3));
        assert_eq!(cells.half, Vec3::new(1.0, 0.5, 0.25));
        assert_eq!((cells.resolution, cells.thickness), ([4, 3, 2], 0.002));
        assert_eq!(cells.max_disp, 0.1);
        assert_eq!(found[0][0].part_translation, Vec3::X * 0.5);
        // La porte n'est pas une part de la definition : la sienne reste la caisse, son repère est celui de l'asset.
        assert_eq!(found[1][0].part, 0);
        assert!(found[1][0].cells.is_some());
        assert_eq!(found[1][0].part_translation, Vec3::X * 7.0);
        // Une région hors de la table ne change rien.
        assert_eq!(found[0][1].cells, None);
        assert_eq!(found[0][1].part_translation, Vec3::X * 0.5);

        // Le collider de la porte frappé sur la région de la caisse : celle-ci vue du corps de la porte, au repos.
        let crossed = [node(NONE_U32, NONE_U32, NONE_U16), nodes[1]];
        let mut far = boite(NONE_U16, NONE_U16, 0);
        far.region = 0;
        let mut crossed = crossed;
        crossed[1].collider = 0;
        crossed[1].region = NONE_U16;
        let found = targets(
            2,
            &[far],
            &crossed,
            &anatomy,
            &[0],
            Some((&regions, &[0, 1])),
            &[],
        );
        let target = &found[1][0];
        let inverse = Quat::from_array(turn).conjugate();
        assert!((target.part_translation - inverse * (Vec3::X * -3.0)).length() < 1.0e-5);
        assert!(target.part_rotation.dot(inverse).abs() > 0.999_99);

        // À l'inverse, la région de la porte frappée sur le corps racine, dont le repère est l'asset et non son node.
        let mut raised = crossed;
        raised[0].local.translation = [0.0, 5.0, 0.0];
        (raised[0].collider, raised[1].collider) = (0, NONE_U32);
        let regions = self::regions(&raised);
        let near = boite(NONE_U16, NONE_U16, 1);
        let found = targets(
            2,
            &[near],
            &raised,
            &anatomy,
            &[0],
            Some((&regions, &[0, 1])),
            &[],
        );
        let target = &found[0][0];
        assert!((target.part_translation - Vec3::new(3.0, 5.0, 0.0)).length() < 1.0e-5);
        assert!(target.part_rotation.dot(Quat::from_array(turn)).abs() > 0.999_99);
    }

    /// T-1499 — un collider généré, porté par un node sans région, frappe la première région de la pièce de ce node : sans elle,
    /// un coup abîme la santé de la pièce sans jamais creuser sa tôle. Une région que le collider ou son node nomme l'emporte, et
    /// une pièce sans région n'en donne pas.
    #[test]
    fn t1499_un_collider_sans_region_frappe_la_premiere_region_de_sa_piece() {
        // Le node 0 est la caisse ; le node 1, le collider généré que porte la pièce 1 (la porte), sans région ; le node 2, un
        // collider de la pièce 7, que l'asset n'a pas de région pour.
        let mut nodes = [
            node(NONE_U32, NONE_U32, 0),
            node(0, 0, NONE_U16),
            node(0, 1, NONE_U16),
            node(0, 2, 0),
        ];
        nodes[1].part = 1;
        nodes[2].part = 7;
        let regions = regions(&nodes);
        let anatomy = [pose(0, 0.0), pose(0, 0.0), pose(0, 0.0), pose(0, 0.0)];
        let colliders = [
            boite(NONE_U16, NONE_U16, NONE_U16),
            boite(NONE_U16, NONE_U16, NONE_U16),
            boite(NONE_U16, NONE_U16, 1),
        ];
        let found = targets(
            1,
            &colliders,
            &nodes,
            &anatomy,
            &[0],
            Some((&regions, &[0])),
            &[],
        );
        assert_eq!(found[0][0].region, 1, "la première région de sa pièce");
        assert_eq!(found[0][1].region, NONE_U16, "une pièce sans région");
        assert_eq!(found[0][2].region, 1, "la région que le collider nomme");
        // Sans régions d'asset, rien ne change.
        let bare = targets(1, &colliders, &nodes, &anatomy, &[0], None, &[]);
        assert_eq!(bare[0][0].region, NONE_U16);
    }

    /// T-1653 — le collider de l'asset entier, qu'aucun node ne porte, frappe la première tôle de son corps ; un corps qui n'en a pas
    /// n'emprunte pas celle d'un autre.
    #[test]
    fn t1653_le_collider_de_l_asset_entier_frappe_la_tole_de_son_corps() {
        let nodes = [node(NONE_U32, NONE_U32, 0), node(0, NONE_U32, 1)];
        let regions = regions(&nodes);
        let colliders = [boite(NONE_U16, NONE_U16, NONE_U16)];
        let frappe = |corps: [u32; 2]| {
            let anatomy = corps.map(|body| pose(body, 0.0));
            targets(
                2,
                &colliders,
                &nodes,
                &anatomy,
                &[0],
                Some((&regions, &[0, 1])),
                &[],
            )[0][0]
        };
        let found = frappe([0, 1]);
        assert_eq!(found.region, 0, "la première région de son corps");
        assert!(found.cells.is_some());
        assert_eq!(
            frappe([1, 1]).region,
            NONE_U16,
            "aucune tôle dans son corps"
        );
    }

    /// T-1590 — un asset sans pièce déclarée (`siege.gltf`) : le collider généré est le frère du mesh, aucun de leurs nodes ne porte de
    /// pièce, et la seule région a pour racine le node du mesh. Le collider frappe la tôle de la part de la definition qui le porte :
    /// la première région rigide que le node racine de cette part contient. Une part dont le sous-arbre n'a pas de région n'en donne
    /// pas, une pièce déclarée sans région n'en emprunte pas une autre (T-1499), et une région que le collider ou son node nomme
    /// l'emporte toujours.
    #[test]
    fn t1590_un_collider_frere_du_mesh_frappe_la_tole_de_la_part_qui_le_porte() {
        // Le node 0 est la racine, la part de la definition ; le node 1, le mesh qui porte la région ; le node 2, le collider
        // généré (frère, sans pièce) ; le node 3, hors de tout : un node racine à part.
        let nodes = [
            node(NONE_U32, NONE_U32, NONE_U16),
            node(0, NONE_U32, 0),
            node(0, 0, NONE_U16),
            node(NONE_U32, 1, NONE_U16),
        ];
        let regions = regions(&nodes);
        let anatomy = [pose(0, 0.0), pose(0, 0.0), pose(0, 0.0), pose(0, 0.0)];
        let colliders = [
            boite(NONE_U16, NONE_U16, NONE_U16),
            boite(NONE_U16, NONE_U16, NONE_U16),
        ];
        // Une seule part : la racine du node 0. La région `regions()` a pour racine le node 0.
        let found = targets(
            1,
            &colliders,
            &nodes,
            &anatomy,
            &[0],
            Some((&regions, &[0])),
            &[],
        );
        assert_eq!(
            found[0][0].region, 0,
            "le frère du mesh frappe la tôle de sa part"
        );
        // Le collider du node 3 ne descend d'aucune part : rien à frapper.
        assert_eq!(found[0][1].region, NONE_U16, "hors de toute part");
        // Une part dont la racine est le node 3 ne contient pas la région.
        let ailleurs = targets(
            1,
            &colliders,
            &nodes,
            &anatomy,
            &[3],
            Some((&regions, &[3])),
            &[],
        );
        assert_eq!(
            ailleurs[0][1].region, NONE_U16,
            "la région n'est pas dans son sous-arbre"
        );
    }

    /// T-1548 — la part et le matériau d'une région : ceux de sa plus proche part, la racine et l'acier générique à défaut.
    #[test]
    fn t1548_une_region_prend_la_part_et_le_materiau_de_son_node() {
        let nodes = [
            node(NONE_U32, NONE_U32, NONE_U16),
            node(0, NONE_U32, NONE_U16),
            node(1, NONE_U32, NONE_U16),
        ];
        assert_eq!(owner(&nodes, &[1, 0], &[5, 6], 2), (0, 5));
        assert_eq!(owner(&nodes, &[1, 0], &[5, 6], 0), (1, 6));
        // Une part sans matériau garde la région ; le matériau vient de la suivante.
        assert_eq!(owner(&nodes, &[1, 0], &[NONE_U16, 6], 2), (0, 6));
        assert_eq!(owner(&nodes, &[1], &[NONE_U16], 2), (0, GENERIC_STEEL));
        assert_eq!(owner(&nodes, &[], &[], 2), (0, GENERIC_STEEL));
        // Deux parts de même racine : le matériau de la dernière déclarée.
        assert_eq!(owner(&nodes, &[1, 1], &[5, 6], 2), (0, 6));
    }

    /// T-1773 — une pièce que l'asset nomme sur plusieurs nodes frères : la definition la désigne par n'importe lequel.
    #[test]
    fn t1773_une_piece_portee_par_plusieurs_nodes_se_trouve_par_chacun() {
        let of = |parent: u32, part: u16| NodeDesc {
            part,
            ..node(parent, NONE_U32, NONE_U16)
        };
        // 0 la voiture, sans pièce ; 1 la calandre et 2 le pare-chocs, deux nodes de la pièce 1 ; 3 la caisse, pièce 0, qui porte 4,
        // une antenne de la même pièce ; 5 un phare de la pièce 1, posé sur la caisse.
        let nodes = [
            of(NONE_U32, NONE_U16),
            of(0, 1),
            of(0, 1),
            of(0, 0),
            of(3, 0),
            of(3, 1),
        ];
        // La definition désigne la caisse et le pare-chocs ; la région est à la racine de la pièce, la calandre.
        assert_eq!(owner(&nodes, &[3, 2], &[5, 6], 1), (1, 6));
        assert_eq!(owner(&nodes, &[3, 2], &[5, 6], 2), (1, 6));
        // Posé sur la caisse, le phare est du pare-chocs : sa pièce le dit avant son ancêtre.
        assert_eq!(owner(&nodes, &[3, 2], &[5, 6], 5), (1, 6));
        // Une part posée au milieu d'une pièce n'en est qu'un morceau : le reste ne lui revient pas.
        assert_eq!(owner(&nodes, &[0, 4], &[5, 6], 3), (0, 5));
        assert_eq!(owner(&nodes, &[0, 4], &[5, 6], 4), (1, 6));
        // Aucun node de la pièce n'est désigné : l'ancêtre, comme avant.
        assert_eq!(owner(&nodes, &[0], &[5], 1), (0, 5));
    }

    /// T-1371 : la zone d'un collider est celle du node le plus proche qui en nomme une, sinon celle de sa part, sinon aucune.
    #[test]
    fn t1371_la_zone_d_un_collider_vient_de_son_node_puis_de_sa_part() {
        // 0 racine (collider 0, part 0) → 1 capot (collider 1) → 2 phare (collider 2).
        let nodes = [
            node(NONE_U32, 0, NONE_U16),
            node(0, 1, NONE_U16),
            node(1, 2, NONE_U16),
        ];
        let anatomy = [pose(0, 0.0), pose(0, 1.0), pose(0, 2.0)];
        let colliders = [
            boite(NONE_U16, NONE_U16, NONE_U16),
            boite(NONE_U16, NONE_U16, NONE_U16),
            boite(NONE_U16, NONE_U16, NONE_U16),
        ];
        // Zone 0 : le capot (node 1) ; zone 1 : la part 0 sans node.
        let zones = [(1, NONE_U16, NONE_U16), (NONE_U32, 0, NONE_U16)];
        let found = targets(1, &colliders, &nodes, &anatomy, &[0], None, &zones);
        // Le collider du node 1 et celui du node 2 (son enfant) sont dans la zone du capot ; celui de la racine a la part 0.
        assert_eq!(found[0][0].zone, 1);
        assert_eq!(found[0][1].zone, 0);
        assert_eq!(found[0][2].zone, 0);
        // Sans part ni zone qui le couvre : aucune.
        let none = targets(
            1,
            &colliders,
            &nodes,
            &anatomy,
            &[],
            None,
            &[(NONE_U32, 5, NONE_U16)],
        );
        assert!(none[0].iter().all(|target| target.zone == NONE_U16));
        // Une zone qui ne couvre qu'une région : les colliders de cette région, et eux seuls (la région vient du collider).
        let region_four = [(NONE_U32, NONE_U16, 4)];
        let colliders = [boite(NONE_U16, NONE_U16, 4), boite(NONE_U16, NONE_U16, 5)];
        let found = targets(1, &colliders, &nodes, &anatomy, &[], None, &region_four);
        assert_eq!(found[0][0].zone, 0);
        assert_eq!(found[0][1].zone, NONE_U16);
    }
}
