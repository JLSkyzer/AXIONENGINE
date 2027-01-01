//! C-28 — la compilation de déformation : régions, poids, ancrages, enveloppes, réseau structurel (ADR-234).
//!
//! Elle passe après l'optimisation et la génération des colliders, quand la géométrie est définitive, et avant le dernier
//! passage de la liste de contrôle. **Entièrement hors ligne** (R-590) : rien de ce qu'elle calcule ne se recalcule au runtime ;
//! **déterministe** (R-592) : `f64` pour la géométrie, que `+ − × ÷ √`, aucun FMA, aucun parcours d'une table de hachage.
//!
//! # Ce qu'elle produit
//!
//! - les **régions** (DM-12) d'abord de chaque part, automatiques (OBB par ACP, résolution selon la maille, pavage des grandes
//!   pièces, D2 et D3) ou déclarées ;
//! - le **poids** et la **région** de chaque sommet, dans `Vertex` (R-883) ;
//! - les **ancrages** des faces soudées, les **liaisons** des points d'enveloppe des colliders, la table des **coutures** ;
//! - le **réseau structurel** des parts (DM-14, 15.1bis), avec ses capacités ;
//! - la **tôle découpée** : pour chaque mesh trop grossier pour montrer un creux, ses triangles recoupés à la maille du champ,
//!   que le rendu ne dessine qu'une fois la pièce abîmée (D11, `refine`).

mod anchors;
mod frame;
mod graph;
mod parts;
mod plan;
mod refine;
mod seams;

use crate::a3d::{DeformSection, StructureSection};
use crate::import::{ImportLimits, ImportedAsset};
use crate::options::AssetOptions;
use anchors::{Anchors, Triangle};
use ax_model::dm::geometry::{mesh_flags, NO_REGION_U8};
use ax_model::dm::integrity::{
    region_flags, DeformRegionDesc, HullBindingDesc, RefinedMeshDesc, StructuralPartDesc,
    REGIONS_FORMAT_MAX,
};
use ax_model::dm::physics::{collider_flags, ColliderShape};
use ax_model::dm::scene::{name_hash, part_flags, PartDesc, NONE_U16, NONE_U32};
use frame::{dot, Vec3};
pub use frame::{world_transforms, Affine};
use graph::{Box3, GraphInput};
use plan::{plan_group, Group, GroupPlan, Planned, Point};
use refine::{refine, Cell, Owner};
use seams::{build_seams, seam_faces, SeamInfo};

/// Ce que la compilation de déformation a produit.
#[derive(Debug, Clone, PartialEq)]
pub struct DeformBuild {
    /// La section `DEFM`.
    pub deform: DeformSection,
    /// La section `STRC`.
    pub structure: StructureSection,
    /// Les parts, telles que la validation les lit (DM-11).
    pub parts: Vec<PartDesc>,
    /// Ce qu'on en dit à l'auteur et aux métriques.
    pub summary: DeformSummary,
}

/// Les mesures et le rapport d'une compilation de déformation.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct DeformSummary {
    /// Régions compilées (`axion.deform.regions_compiled`).
    pub regions: usize,
    /// Nœuds de lattice, toutes régions confondues (`axion.deform.lattice_nodes`).
    pub lattice_nodes: usize,
    /// Liaisons produites, déclarées ou générées (`axion.struct.links_generated`).
    pub links: usize,
    /// Nœuds de couture non propriétaires.
    pub seam_nodes: usize,
    /// Points d'enveloppe liés.
    pub bindings: usize,
    /// Octets des deux sections, avant compression.
    pub section_bytes: usize,
    /// Facteur dont la maille a grandi pour tenir dans les limites (1 : elle n'a pas bougé), D8.
    pub cell_growth: f64,
    /// Meshes qui ont une version découpée à la maille du champ (D11).
    pub refined_meshes: usize,
    /// Triangles que ces versions ont de plus que leurs sources.
    pub added_triangles: usize,
    /// Sommets ajoutés pour elles.
    pub added_vertices: usize,
    /// Les valeurs que le calcul a estimées pour les liaisons, une ligne chacune, en clair (R-1316).
    pub link_report: Vec<String>,
}

/// Remet à zéro le poids des sommets sans région : un sommet qu'aucun lattice ne tient n'a rien à pondérer.
///
/// L'import le laisse pleinement déformable (255) tant que la compilation de déformation n'a pas décidé.
pub(crate) fn clear_unassigned_weights(asset: &mut ImportedAsset) {
    for vertex in &mut asset.vertices {
        if vertex.region == NO_REGION_U8 {
            vertex.def_w = 0;
        }
    }
}

/// Octets qu'`encode_deform` et `encode_structure` écriraient pour ces dénombrements.
fn section_bytes(
    regions: &[(usize, usize)],
    bindings: usize,
    seams: usize,
    parts: usize,
    links: usize,
    refined: usize,
) -> usize {
    let anchors: usize = regions.iter().map(|(nodes, _)| nodes.div_ceil(8)).sum();
    let names: usize = regions.iter().map(|(_, name)| 1 + name).sum();
    32 + regions.len() * 88
        + anchors.next_multiple_of(4)
        + bindings * HullBindingDesc::BYTES
        + seams * 8
        + refined * RefinedMeshDesc::BYTES
        + names
        + 16
        + parts * StructuralPartDesc::BYTES
        + links * 56
        + (parts * 2).next_multiple_of(4)
}

/// La compilation de déformation d'un asset optimisé.
///
/// Rend `None` quand rien n'est à compiler : option `enabled` fausse, ou aucune géométrie.
///
/// # Effets
///
/// Pose la région et le poids de chaque sommet, la part et la région de chaque node, la région et le drapeau `DEFORMABLE` de
/// chaque mesh qu'une région couvre.
#[allow(clippy::too_many_lines)]
pub(crate) fn compile_deformation(
    asset: &mut ImportedAsset,
    options: &AssetOptions,
    limits: &ImportLimits,
    warnings: &mut Vec<String>,
) -> Option<DeformBuild> {
    let deform = &options.deformation;
    if !deform.enabled || asset.vertices.is_empty() {
        return None;
    }
    let world = frame::world_transforms(&asset.nodes);
    let parts = parts::resolve(asset, warnings);
    if parts.list.is_empty() {
        return None;
    }
    let inverse_root: Vec<Affine> = parts
        .list
        .iter()
        .map(|part| {
            world[part.root_node].inverse().unwrap_or_else(|| {
                warnings.push(format!(
                    "part « {} » : la transformation de son node racine n'est pas inversible, repère de l'asset retenu",
                    part.name
                ));
                Affine::IDENTITY
            })
        })
        .collect();

    // Les sommets de chaque part, regroupés par région déclarée.
    let (groups, boxes) = collect_groups(asset, &parts, &world, &inverse_root, warnings);

    // La taille des liaisons ne dépend pas de la maille : on connaît le nombre de points d'enveloppe à lier.
    let hull_points = count_hull_points(asset, &parts);

    // D8 : la maille grandit uniformément tant que les régions sont trop nombreuses, ou les sections trop lourdes.
    let max_regions = (deform.max_regions as usize).min(REGIONS_FORMAT_MAX);
    let max_bytes = usize::try_from(limits.max_deform_bytes()).unwrap_or(usize::MAX);
    let eligible =
        |group: &Group| !group.all_rigid() && (group.declared.is_some() || deform.auto_regions);
    let plan_all = |scale: f64| -> Vec<Option<GroupPlan>> {
        groups
            .iter()
            .enumerate()
            .map(|(rank, group)| eligible(group).then(|| plan_group(rank, group, deform, scale)))
            .collect()
    };
    let mut plans = plan_all(1.0);

    // Le réseau structurel : ni son nombre de liaisons, ni les épaisseurs dont il part ne dépendent de la maille.
    let part_thickness: Vec<f64> = (0..parts.list.len())
        .map(|rank| {
            let from_regions = plans
                .iter()
                .enumerate()
                .filter(|(group, _)| groups[*group].part == rank)
                .filter_map(|(_, plan)| plan.as_ref())
                .flat_map(|plan| plan.regions.iter())
                .map(|region| f64::from(region.thickness))
                .fold(f64::INFINITY, f64::min);
            if from_regions.is_finite() {
                from_regions
            } else {
                boxes[rank].map_or(0.01, |b| b.smallest_dimension().max(0.001))
            }
        })
        .collect();
    let mut link_warnings = Vec::new();
    let mut links = graph::build(
        asset,
        &GraphInput {
            parts: &parts,
            boxes: &boxes,
            thickness: &part_thickness,
            options: &options.structure,
        },
        &mut link_warnings,
    );
    warnings.extend(link_warnings);
    for link in &mut links {
        let local = inverse_root[usize::from(link.desc.part_a)].apply(link.center);
        link.desc.anchor_local = local.map(|c| c as f32);
    }

    // Au plus une version découpée par mesh : la table se compte avant de savoir lesquels en auront une.
    let refined_meshes = if deform.max_added_triangles == 0 {
        0
    } else {
        asset.meshes.len()
    };
    // Octets que les deux sections prendraient pour ces plans, avant d'être écrites (ADR-234 D8).
    let estimate = |plans: &[Option<GroupPlan>]| -> (usize, usize) {
        let flat: Vec<(usize, &Planned)> = plans
            .iter()
            .enumerate()
            .filter_map(|(rank, plan)| plan.as_ref().map(|p| (rank, p)))
            .flat_map(|(rank, plan)| plan.regions.iter().map(move |region| (rank, region)))
            .collect();
        let infos: Vec<SeamInfo> = flat.iter().map(|(_, p)| seam_info(p)).collect();
        let sizes: Vec<(usize, usize)> = flat
            .iter()
            .map(|(group, p)| {
                let tile = if p.tiled.iter().any(|t| *t) { 12 } else { 0 };
                (p.node_count(), (groups[*group].name.len() + tile).min(64))
            })
            .collect();
        let bytes = section_bytes(
            &sizes,
            hull_points,
            build_seams(&infos).len(),
            parts.list.len(),
            links.len(),
            refined_meshes,
        );
        (flat.len(), bytes)
    };
    let mut cell_scale = 1.0f64;
    for _ in 0..64 {
        let (count, bytes) = estimate(&plans);
        if count <= max_regions && bytes <= max_bytes {
            break;
        }
        // Une maille plus grosse allège les sections, et réduit le nombre de tuiles d'une pièce pavée ; elle ne retire pas une
        // région qui est la seule de sa pièce.
        let tiled = plans.iter().flatten().any(|plan| plan.regions.len() > 1);
        if bytes <= max_bytes && !tiled {
            break;
        }
        let grown = plan_all(cell_scale * 1.25);
        if grown == plans {
            // Une maille plus grosse ne change plus rien (chaque pièce est déjà au plus petit lattice) : insister n'y fera rien,
            // c'est l'abandon des pièces les moins prioritaires qui reste.
            break;
        }
        cell_scale *= 1.25;
        plans = grown;
    }
    if cell_scale > 1.0 {
        warnings.push(format!(
            "déformation : maille agrandie de {cell_scale:.2} fois pour tenir en {max_regions} région(s) \
             et {max_bytes} octets de données (R-190, assets.max_deform_bytes) ; \
             relevez `deformation.max_regions` pour une maille plus fine"
        ));
    }
    shed_regions(&groups, &mut plans, warnings, |plans| {
        let (count, bytes) = estimate(plans);
        count <= max_regions && bytes <= max_bytes
    });

    // Les régions, dans l'ordre : les parts, puis les groupes de chaque part, puis les tuiles.
    let flat: Vec<(usize, &Planned)> = plans
        .iter()
        .enumerate()
        .filter_map(|(rank, plan)| plan.as_ref().map(|p| (rank, p)))
        .flat_map(|(rank, plan)| plan.regions.iter().map(move |region| (rank, region)))
        .collect();
    if flat.is_empty() {
        warnings.push("déformation : aucune région à compiler".to_owned());
    }
    let infos: Vec<SeamInfo> = flat.iter().map(|(_, p)| seam_info(p)).collect();
    let seam_mask = seam_faces(&infos);
    let seam_table = build_seams(&infos);

    // Les régions.
    let mut regions: Vec<DeformRegionDesc> = Vec::with_capacity(flat.len());
    let mut names: Vec<String> = Vec::with_capacity(flat.len());
    let mut anchor_masks: Vec<u8> = Vec::new();
    let mut first_region_of_group: Vec<Option<usize>> = vec![None; groups.len()];
    let mut region_range_of_part: Vec<(usize, usize)> = vec![(0, 0); parts.list.len()];
    let mut anchors: Vec<Anchors> = Vec::with_capacity(flat.len());
    let triangles = part_triangles(asset, &parts, &world);
    for (rank, (group_rank, planned)) in flat.iter().enumerate() {
        let group = &groups[*group_rank];
        let part_rank = group.part;
        if first_region_of_group[*group_rank].is_none() {
            first_region_of_group[*group_rank] = Some(rank);
        }
        let range = &mut region_range_of_part[part_rank];
        if range.1 == 0 {
            range.0 = rank;
        }
        range.1 += 1;

        let base = if planned.flags & region_flags::TILED == 0 {
            group.name.clone()
        } else {
            format!(
                "{}.t{}_{}_{}",
                group.name, planned.tile[0], planned.tile[1], planned.tile[2]
            )
        };
        let name = parts::unique(&base, &names);
        let mut desc = DeformRegionDesc {
            name_hash: name_hash(&name),
            root_node: group
                .declaring_node
                .unwrap_or(parts.list[part_rank].root_node) as u32,
            part: part_rank as u16,
            res: planned.res,
            flags: planned.flags,
            obb_center: planned.center.map(|c| c as f32),
            obb_half: planned.half.map(|h| h as f32),
            obb_rot: planned.rotation,
            thickness: planned.thickness,
            max_disp: 0.0,
            anchor_mask_offset: anchor_masks.len() as u32,
            node_count: planned.node_count() as u32,
            hull_binding_offset: 0,
            hull_binding_count: 0,
            material: 0,
            _pad: 0,
        };
        // Les nœuds ancrés : les faces déclarées, et ce qu'une part liée touche des autres (A417). Une face de couture n'est
        // jamais un bord.
        let welded = links
            .iter()
            .filter(|_| deform.anchor_borders)
            .filter_map(|link| {
                let (a, b) = (usize::from(link.desc.part_a), usize::from(link.desc.part_b));
                match (a == part_rank, b == part_rank) {
                    (true, false) => Some(b),
                    (false, true) => Some(a),
                    _ => None,
                }
            })
            .flat_map(|other| &triangles[other]);
        let held = Anchors::new(
            planned,
            declared_faces(group, planned) & !seam_mask[rank],
            seam_mask[rank],
            &inverse_root[part_rank],
            f64::from(options.structure.max_gap),
            welded,
        );
        let count = held.write(planned, &mut anchor_masks);
        if count > 0 {
            desc.flags |= region_flags::ANCHORED_BORDER;
        }
        if count == planned.node_count() {
            warnings.push(format!(
                "région « {name} » : `anchor_faces` tient tous ses nœuds, elle ne se déformera jamais"
            ));
        }
        anchors.push(held);
        regions.push(desc);
        names.push(name);
    }

    // Les sommets : leur région, et leur poids. La découpe garde ce que chacun était avant.
    let mut owners: Vec<Option<Owner>> = vec![None; asset.vertices.len()];
    let mut node_first_region: Vec<Option<usize>> = vec![None; asset.nodes.len()];
    for (rank, (group_rank, planned)) in flat.iter().enumerate() {
        let group = &groups[*group_rank];
        for member in &planned.members {
            let point = group.points[*member];
            let vertex = &mut asset.vertices[point.vertex as usize];
            vertex.region = rank as u8;
            let owner = Owner {
                group: *group_rank,
                p: point.p,
                rigid: point.rigid,
                authored: f64::from(vertex.def_w) / 255.0,
            };
            vertex.def_w = deform_weight(&owner, planned, &anchors[rank], deform.rigid_margin);
            owners[point.vertex as usize] = Some(owner);
        }
    }
    clear_unassigned_weights(asset);

    // Les parts et les nodes.
    let mut part_descs: Vec<PartDesc> = Vec::with_capacity(parts.list.len());
    for (rank, part) in parts.list.iter().enumerate() {
        let (first, count) = region_range_of_part[rank];
        let rigid = groups
            .iter()
            .filter(|g| g.part == rank)
            .all(Group::all_rigid);
        part_descs.push(PartDesc {
            name_hash: name_hash(&part.name),
            root_node: part.root_node as u32,
            parent_part: part.parent.map_or(NONE_U16, |p| p as u16),
            _pad: 0,
            flags: part_flags::STRUCTURAL | if rigid { part_flags::NO_DEFORM } else { 0 },
            max_health: 0.0,
            structural_capacity: 0.0,
            detach_threshold: 0.0,
            propagation: 0.0,
            mass: 0.0,
            material: NONE_U16,
            region_first: if count == 0 { NONE_U16 } else { first as u16 },
            region_count: count as u16,
            _pad2: 0,
            mesh_intact: NONE_U32,
            mesh_damaged: NONE_U32,
            mesh_destroyed: NONE_U32,
            debris_definition: 0,
        });
    }
    for (node, part) in parts.node_part.iter().enumerate() {
        asset.nodes[node].part = part.map_or(NONE_U16, |p| p as u16);
    }
    for (group_rank, group) in groups.iter().enumerate() {
        if let Some(first) = first_region_of_group[group_rank] {
            for node in group_nodes(asset, &parts, group) {
                node_first_region[node] = Some(first);
            }
        }
    }
    for (node, first) in node_first_region.iter().enumerate() {
        if let Some(first) = first {
            asset.nodes[node].region = *first as u16;
        }
    }
    for mesh in &mut asset.meshes {
        if mesh.vertex_count == 0 {
            continue;
        }
        let region = asset.vertices[mesh.vertex_offset as usize].region;
        if region != NO_REGION_U8 {
            mesh.region = u16::from(region);
            mesh.flags |= mesh_flags::DEFORMABLE;
        }
    }

    // La borne de déplacement se lit sur la pièce entière (R-1211), une fois toutes ses tuiles connues. Elles n'ont pas toutes autant de
    // mailles : elles prennent la plus petite, pour que deux tuiles aient le même pas et disent le même bord à leur couture (R-2282).
    let mut shared = vec![f32::INFINITY; groups.len()];
    for (rank, (group, _)) in flat.iter().enumerate() {
        let piece = DeformRegionDesc::piece_half(&regions, rank);
        let limit = regions[rank].max_disp_limit_in(piece);
        let declared = groups[*group]
            .declared
            .as_ref()
            .and_then(|d| d.max_disp)
            .filter(|d| d.is_finite() && *d > 0.0);
        if let Some(declared) = declared.filter(|declared| *declared > limit) {
            warnings.push(format!(
                "région « {} » : max_disp {declared} m au-delà du plafond de R-1211 ({limit} m), ramené à ce plafond",
                names[rank]
            ));
        }
        shared[*group] = shared[*group].min(declared.unwrap_or(limit).min(limit));
    }
    for ((group, _), region) in flat.iter().zip(&mut regions) {
        region.max_disp = shared[*group];
    }

    // La tôle découpée : elle vient après tout ce qui se décide sur la géométrie de l'auteur, et n'en change rien.
    let cells: Vec<Option<Cell>> = plans
        .iter()
        .map(|plan| plan.as_ref().map(GroupPlan::cell))
        .collect();
    let refinement = refine(
        asset,
        &owners,
        &cells,
        deform.max_added_triangles as usize,
        |owner| {
            let (Some(plan), Some(first)) = (
                plans[owner.group].as_ref(),
                first_region_of_group[owner.group],
            ) else {
                return (NO_REGION_U8, 0);
            };
            let tile = plan.tile_of(owner.p);
            let weight = deform_weight(
                owner,
                &plan.regions[tile],
                &anchors[first + tile],
                deform.rigid_margin,
            );
            ((first + tile) as u8, weight)
        },
    );
    if refinement.growth > 1.0 {
        warnings.push(format!(
            "déformation : la tôle découpée l'est à {:.2} fois la maille du champ, pour ajouter au plus {} triangle(s) ; \
             relevez `deformation.max_added_triangles` pour des creux plus fins",
            refinement.growth, deform.max_added_triangles
        ));
    }

    // Les points d'enveloppe.
    let bindings = bind_hulls(
        asset,
        &parts,
        &world,
        &inverse_root,
        &regions,
        &region_range_of_part,
        &flat,
    );
    let mut ordered: Vec<(usize, HullBindingDesc)> = bindings;
    ordered.sort_by_key(|(region, binding)| (*region, binding.collider, binding.point));
    for (region, _) in &ordered {
        regions[*region].hull_binding_count += 1;
    }
    let mut offset = 0u32;
    for region in &mut regions {
        region.hull_binding_offset = offset;
        offset += region.hull_binding_count;
    }

    // Le réseau.
    let link_descs: Vec<_> = links.iter().map(|l| l.desc).collect();
    let order = graph::topological_order(parts.list.len(), &link_descs);
    let structure = StructureSection {
        parts: part_descs
            .iter()
            .map(|part| StructuralPartDesc {
                name_hash: part.name_hash,
                root_node: part.root_node,
                parent_part: part.parent_part,
                region_first: part.region_first,
                region_count: part.region_count,
                _pad: 0,
                _pad2: 0,
            })
            .collect(),
        links: link_descs,
        order,
    };
    let deform_section = DeformSection {
        names,
        regions,
        anchor_masks,
        bindings: ordered.into_iter().map(|(_, binding)| binding).collect(),
        seams: seam_table,
        refined: refinement.meshes,
    };

    let mut link_report = Vec::new();
    for link in &links {
        if let Some((area, lever)) = link.joint {
            let a = &parts.list[usize::from(link.desc.part_a)].name;
            let b = &parts.list[usize::from(link.desc.part_b)].name;
            link_report.push(format!(
                "liaison {a} — {b} ({}) : aire {area:.4} m², bras {lever:.3} m, capacity {:.1} J, tensile {:.1} N, shear {:.1} N, torque {:.1} N·m",
                graph::kind_name(link.desc.kind),
                link.desc.capacity,
                link.desc.tensile,
                link.desc.shear,
                link.desc.torque
            ));
        }
    }
    let lattice_nodes = deform_section
        .regions
        .iter()
        .map(|r| r.node_count as usize)
        .sum();
    let section_bytes = crate::a3d::encode_deform(&deform_section).map_or(0, |b| b.len())
        + crate::a3d::encode_structure(&structure).map_or(0, |b| b.len());
    let summary = DeformSummary {
        regions: deform_section.regions.len(),
        lattice_nodes,
        links: structure.links.len(),
        seam_nodes: deform_section.seams.len(),
        bindings: deform_section.bindings.len(),
        section_bytes,
        cell_growth: cell_scale,
        refined_meshes: deform_section.refined.len(),
        added_triangles: refinement.added_triangles,
        added_vertices: refinement.added_vertices,
        link_report,
    };
    Some(DeformBuild {
        deform: deform_section,
        structure,
        parts: part_descs,
        summary,
    })
}

fn seam_info(planned: &Planned) -> SeamInfo {
    SeamInfo {
        group: planned.group,
        tile: planned.tile,
        res: planned.res,
        tiled: planned.tiled,
    }
}

/// Les nodes qui portent la géométrie d'un groupe.
fn group_nodes(asset: &ImportedAsset, parts: &parts::Parts, group: &Group) -> Vec<usize> {
    let part = &parts.list[group.part];
    part.nodes
        .iter()
        .copied()
        .filter(|node| {
            parts::has_geometry(asset, *node)
                && group_key(asset, parts, group.part, *node) == group.declaring_node
        })
        .collect()
}

/// Le node qui déclare la région d'un node de part : le plus proche ancêtre, lui compris, de la même part, qui en déclare une.
fn group_key(
    asset: &ImportedAsset,
    parts: &parts::Parts,
    part: usize,
    node: usize,
) -> Option<usize> {
    parts::nearest_ancestor_or_self(&asset.nodes, node, |candidate| {
        parts.node_part[candidate] == Some(part)
            && asset
                .deform_notes
                .get(candidate)
                .is_some_and(|notes| notes.region.is_some())
    })
}

/// Rassemble les sommets de chaque part dans son repère, par région déclarée, et la boîte de chaque part dans l'asset.
fn collect_groups(
    asset: &ImportedAsset,
    parts: &parts::Parts,
    world: &[Affine],
    inverse_root: &[Affine],
    warnings: &mut Vec<String>,
) -> (Vec<Group>, Vec<Option<Box3>>) {
    let mut claimed: Vec<Option<usize>> = vec![None; asset.vertices.len()];
    let mut groups: Vec<Group> = Vec::new();
    let mut boxes: Vec<Option<Box3>> = vec![None; parts.list.len()];
    let mut shared = 0usize;
    for (rank, part) in parts.list.iter().enumerate() {
        let first_group = groups.len();
        for &node in &part.nodes {
            if !parts::has_geometry(asset, node) {
                continue;
            }
            let declaring = group_key(asset, parts, rank, node);
            let rigid = parts::nearest_ancestor_or_self(&asset.nodes, node, |candidate| {
                asset
                    .deform_notes
                    .get(candidate)
                    .is_some_and(|notes| notes.no_deform)
            })
            .is_some();
            let slot = match groups[first_group..]
                .iter()
                .position(|g| g.declaring_node == declaring)
            {
                Some(slot) => first_group + slot,
                None => {
                    let declared = declaring
                        .and_then(|d| asset.deform_notes.get(d))
                        .and_then(|notes| notes.region.clone());
                    let name = declared
                        .as_ref()
                        .and_then(|d| d.name.clone())
                        .or_else(|| {
                            declaring.map(|d| asset.node_names.get(d).cloned().unwrap_or_default())
                        })
                        .filter(|name| !name.is_empty())
                        .unwrap_or_else(|| part.name.clone());
                    groups.push(Group {
                        part: rank,
                        declaring_node: declaring,
                        declared,
                        name: parts::bounded(&name),
                        points: Vec::new(),
                    });
                    groups.len() - 1
                }
            };
            let to_part = inverse_root[rank].then_inner(&world[node]);
            let to_asset = &world[node];
            for mesh_rank in asset.nodes[node].meshes() {
                let Some(mesh) = asset.meshes.get(mesh_rank as usize) else {
                    continue;
                };
                let start = mesh.vertex_offset as usize;
                let end = start + mesh.vertex_count as usize;
                for (vertex, claim) in claimed.iter_mut().enumerate().take(end).skip(start) {
                    // Les LOD d'un mesh partagent sa plage de sommets : ils ne sont pas un partage.
                    match *claim {
                        Some(owner) if owner == node => continue,
                        Some(_) => {
                            shared += 1;
                            continue;
                        }
                        None => *claim = Some(node),
                    }
                    let position = asset.vertices[vertex].position.map(f64::from);
                    groups[slot].points.push(Point {
                        vertex: vertex as u32,
                        p: to_part.apply(position),
                        rigid,
                    });
                    let placed = to_asset.apply(position);
                    let entry = boxes[rank].get_or_insert(Box3 {
                        min: placed,
                        max: placed,
                    });
                    for (axis, value) in placed.iter().enumerate() {
                        entry.min[axis] = entry.min[axis].min(*value);
                        entry.max[axis] = entry.max[axis].max(*value);
                    }
                }
            }
        }
    }
    if shared > 0 {
        warnings.push(format!(
            "déformation : {shared} sommet(s) partagé(s) entre plusieurs nodes (un mesh instancié) : \
             la région est celle du premier node qui le porte"
        ));
    }
    groups.retain(|group| !group.points.is_empty());
    (groups, boxes)
}

/// Les triangles du plus fin niveau de chaque part, dans l'espace de l'asset : ce qui touche ses voisines.
fn part_triangles(
    asset: &ImportedAsset,
    parts: &parts::Parts,
    world: &[Affine],
) -> Vec<Vec<Triangle>> {
    let mut triangles = vec![Vec::new(); parts.list.len()];
    for (part, out) in parts.list.iter().zip(&mut triangles) {
        for &node in &part.nodes {
            if !parts::has_geometry(asset, node) {
                continue;
            }
            for mesh in asset.nodes[node].meshes() {
                let Some(mesh) = asset.meshes.get(mesh as usize) else {
                    continue;
                };
                let first = mesh.index_offset as usize;
                let indices = &asset.indices[first..first + mesh.index_count as usize];
                out.extend(indices.chunks_exact(3).map(|triangle| {
                    [0, 1, 2].map(|corner| {
                        let vertex = (mesh.vertex_offset + triangle[corner]) as usize;
                        world[node].apply(asset.vertices[vertex].position.map(f64::from))
                    })
                }));
            }
        }
    }
    triangles
}

/// Retire les groupes les moins prioritaires tant que `fits` refuse les plans : D8, quand même la maille la plus grossière
/// ne tient pas dans les limites.
fn shed_regions(
    groups: &[Group],
    plans: &mut [Option<GroupPlan>],
    warnings: &mut Vec<String>,
    fits: impl Fn(&[Option<GroupPlan>]) -> bool,
) {
    if fits(plans) {
        return;
    }
    // Les groupes déclarés d'abord, puis les plus étendus ; à égalité, le rang.
    let mut priority: Vec<usize> = (0..groups.len()).filter(|g| plans[*g].is_some()).collect();
    let volume = |rank: usize| -> f64 {
        plans[rank].as_ref().map_or(0.0, |p| {
            p.regions
                .iter()
                .map(|r| r.half[0] * r.half[1] * r.half[2])
                .sum()
        })
    };
    let weights: Vec<f64> = (0..groups.len()).map(volume).collect();
    priority.sort_by(|a, b| {
        groups[*b]
            .declared
            .is_some()
            .cmp(&groups[*a].declared.is_some())
            .then(weights[*b].total_cmp(&weights[*a]))
            .then(a.cmp(b))
    });
    while !fits(plans) {
        let Some(dropped) = priority.pop() else { break };
        warnings.push(format!(
            "déformation : région « {} » non compilée, les limites de régions et de taille des données sont atteintes \
             (`deformation.max_regions`, `assets.max_deform_bytes`) : la pièce reste rigide",
            groups[dropped].name
        ));
        plans[dropped] = None;
    }
}

/// Les points d'enveloppe de colliders que la compilation liera : une borne pour la taille des sections.
fn count_hull_points(asset: &ImportedAsset, parts: &parts::Parts) -> usize {
    let mut total = 0;
    for (node, desc) in asset.nodes.iter().enumerate() {
        if desc.collider == NONE_U32 || parts.node_part[node].is_none() {
            continue;
        }
        if let Some(collider) = asset.colliders.get(desc.collider as usize) {
            total += hull_sources(asset, collider)
                .iter()
                .map(|(_, count, _)| *count)
                .sum::<usize>();
        }
    }
    total
}

/// Les enveloppes d'un collider : `(premier point, nombre de points, repère de l'enveloppe dans celui du node)`.
fn hull_sources(
    asset: &ImportedAsset,
    collider: &ax_model::dm::physics::ColliderDesc,
) -> Vec<(usize, usize, Affine)> {
    if collider.has(collider_flags::NO_REFIT) {
        return Vec::new();
    }
    let base = Affine::from_local(&collider.local);
    match collider.shape {
        ColliderShape::ConvexHull {
            points_offset,
            points_count,
        } => vec![(points_offset as usize, points_count as usize, base)],
        ColliderShape::Compound {
            children_offset,
            children_count,
        } => {
            let start = children_offset as usize;
            let mut out = Vec::new();
            for child in asset
                .compound_children
                .get(start..start + children_count as usize)
                .unwrap_or(&[])
            {
                if child.has(collider_flags::NO_REFIT) {
                    continue;
                }
                if let ColliderShape::ConvexHull {
                    points_offset,
                    points_count,
                } = child.shape
                {
                    out.push((
                        points_offset as usize,
                        points_count as usize,
                        base.then_inner(&Affine::from_local(&child.local)),
                    ));
                }
            }
            out
        }
        _ => Vec::new(),
    }
}

/// Lie les points d'enveloppe des colliders de chaque part au lattice qui les contient (5.21 étape 9, 14.9).
fn bind_hulls(
    asset: &ImportedAsset,
    parts: &parts::Parts,
    world: &[Affine],
    inverse_root: &[Affine],
    regions: &[DeformRegionDesc],
    ranges: &[(usize, usize)],
    flat: &[(usize, &Planned)],
) -> Vec<(usize, HullBindingDesc)> {
    let mut out = Vec::new();
    for (node, desc) in asset.nodes.iter().enumerate() {
        if desc.collider == NONE_U32 {
            continue;
        }
        let Some(part) = parts.node_part[node] else {
            continue;
        };
        let (first, count) = ranges[part];
        if count == 0 {
            continue;
        }
        let collider_rank = desc.collider as usize;
        let Some(collider) = asset.colliders.get(collider_rank) else {
            continue;
        };
        let Ok(collider_id) = u16::try_from(collider_rank) else {
            continue;
        };
        let to_part = inverse_root[part].then_inner(&world[node]);
        let mut rank = 0usize;
        for (start, length, frame) in hull_sources(asset, collider) {
            let placed = to_part.then_inner(&frame);
            for point in asset.hull_points.get(start..start + length).unwrap_or(&[]) {
                let this = rank;
                rank += 1;
                let Ok(point_id) = u16::try_from(this) else {
                    continue;
                };
                let p = placed.apply(point.map(f64::from));
                if let Some((region, binding)) = bind_point(
                    p,
                    first..first + count,
                    regions,
                    flat,
                    collider_id,
                    point_id,
                ) {
                    out.push((region, binding));
                }
            }
        }
    }
    out
}

/// Le lattice qui contient `p` (le plus proche s'il est hors de tous), la cellule et la position dans la cellule.
fn bind_point(
    p: Vec3,
    candidates: core::ops::Range<usize>,
    regions: &[DeformRegionDesc],
    flat: &[(usize, &Planned)],
    collider: u16,
    point: u16,
) -> Option<(usize, HullBindingDesc)> {
    let mut best: Option<(f64, usize, [f64; 3])> = None;
    for rank in candidates {
        let planned = flat[rank].1;
        let d = [
            p[0] - planned.center[0],
            p[1] - planned.center[1],
            p[2] - planned.center[2],
        ];
        let mut outside = 0.0;
        let mut local = [0.0; 3];
        for (axis, component) in local.iter_mut().enumerate() {
            *component = dot(d, planned.axes[axis]);
            let over = (component.abs() - planned.half[axis]).max(0.0);
            outside += over * over;
        }
        if best.is_none_or(|(distance, _, _)| outside < distance) {
            best = Some((outside, rank, local));
        }
    }
    let (_, rank, local) = best?;
    let planned = flat[rank].1;
    let region = &regions[rank];
    let mut cell = [0u8; 3];
    let mut frac = [0.0f32; 3];
    for axis in 0..3 {
        let steps = f64::from(region.res[axis] - 1);
        let t = (((local[axis] + planned.half[axis]) / (2.0 * planned.half[axis])).clamp(0.0, 1.0))
            * steps;
        let index = t.floor().min(steps - 1.0);
        cell[axis] = index as u8;
        frac[axis] = (t - index) as f32;
    }
    Some((
        rank,
        HullBindingDesc {
            collider,
            point,
            cell,
            _pad: 0,
            frac,
        },
    ))
}

/// Les faces que l'auteur déclare ancrées (`anchor_faces`), là où elles bordent le groupe.
fn declared_faces(group: &Group, planned: &Planned) -> u8 {
    let Some(declared) = &group.declared else {
        return 0;
    };
    let mut mask = 0u8;
    for axis in 0..3 {
        for side in 0..2usize {
            let bit = 1u8 << (axis * 2 + side);
            if declared.anchor_faces & bit == 0 {
                continue;
            }
            let on_border = if planned.tiled[axis] {
                if side == 0 {
                    planned.tile[axis] == 0
                } else {
                    planned.tile[axis] + 1 == planned.grid[axis]
                }
            } else {
                true
            };
            if on_border {
                mask |= bit;
            }
        }
    }
    mask
}

/// Le poids d'un sommet, sur un octet : ce que l'auteur lui donne, réduit près de ce qui tient la région ; nul s'il est rigide.
fn deform_weight(owner: &Owner, planned: &Planned, anchors: &Anchors, margin: f32) -> u8 {
    if owner.rigid {
        return 0;
    }
    let factor = owner.authored * anchors.slack(planned, owner.p, f64::from(margin));
    (factor * 255.0).round() as u8
}
