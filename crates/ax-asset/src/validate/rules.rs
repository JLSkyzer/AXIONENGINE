//! La liste de contrôle de la fiche 5.15, groupe par groupe.

use super::error::{Located, Violation};
use super::model::AssetView;
use super::ValidationReport;
use ax_model::dm::animation::channel;
use ax_model::dm::geometry::{mesh_flags, uv_range_conflict, MeshDesc, UvRange};
use ax_model::dm::limits;
use ax_model::dm::material::NO_TEXTURE;
use ax_model::dm::physics::{ColliderShape, CONVEX_MAX_POINTS, CONVEX_MIN_POINTS};
use ax_model::dm::scene::{node_flags, NONE_U16, NONE_U32};

/// Valide un asset et rend toutes ses violations (C-22).
///
/// `raw_uvs`, quand il est fourni, porte les coordonnées de texture **avant**
/// normalisation, celles que R-142 borne à `[-8, 9]`. Une fois l'asset compilé,
/// les UV sont des `UNORM16` : la question ne se pose plus, et la tranche est
/// alors vide.
#[must_use]
pub fn validate(asset: &AssetView<'_>, raw_uvs: &[[f32; 2]]) -> ValidationReport {
    let mut report = ValidationReport::default();

    check_limits(asset, &mut report);
    check_hierarchy(asset, &mut report);
    check_node_meshes(asset, &mut report);
    check_geometry(asset, &mut report);
    check_materials(asset, &mut report);
    check_raw_uvs(raw_uvs, &mut report);
    check_vertices(asset, &mut report);
    check_skeleton(asset, &mut report);
    check_animations(asset, &mut report);
    check_physics(asset, &mut report);
    check_deformation(asset, &mut report);
    check_structure(asset, &mut report);
    check_names(asset, &mut report);

    report
}

/// LIMITES — les plafonds par asset.
fn check_limits(asset: &AssetView<'_>, report: &mut ValidationReport) {
    let cas: [(&'static str, usize, usize); 9] = [
        ("nodes", asset.nodes.len(), limits::MAX_NODES),
        ("sommets", asset.vertices.len(), limits::MAX_VERTICES),
        ("indices", asset.indices.len(), limits::MAX_INDICES),
        (
            "matériaux",
            asset.materials.map_or(0, <[_]>::len),
            limits::MAX_MATERIALS,
        ),
        ("textures", asset.texture_count, limits::MAX_TEXTURES),
        ("animations", asset.animations.len(), limits::MAX_ANIMATIONS),
        ("parts", asset.parts.len(), limits::MAX_PARTS),
        ("colliders", asset.colliders.len(), limits::MAX_COLLIDERS),
        (
            "régions",
            asset.regions.len(),
            asset.max_regions.unwrap_or(limits::MAX_REGIONS),
        ),
    ];
    for (what, count, limit) in cas {
        if count > limit {
            report.push(
                Violation::LimitExceeded { what, count, limit },
                Located::Asset,
            );
        }
    }
    if asset.bones.len() > limits::MAX_BONES {
        report.push(
            Violation::TooManyBones {
                count: asset.bones.len(),
            },
            Located::Asset,
        );
    }
    if asset.links.len() > limits::MAX_STRUCTURAL_LINKS {
        report.push(
            Violation::LimitExceeded {
                what: "liaisons structurelles",
                count: asset.links.len(),
                limit: limits::MAX_STRUCTURAL_LINKS,
            },
            Located::Asset,
        );
    }
}

/// STRUCTURE — ordre topologique, profondeur, échelle des nodes à collider.
///
/// L'ordre topologique est vérifié en exigeant `parent < index`. Cela suffit à
/// garantir l'acyclicité : un cycle demanderait qu'un node soit son propre
/// ancêtre, donc qu'un index soit inférieur à lui-même. Il n'y a donc pas de
/// détection de cycle séparée — elle serait du code inatteignable.
fn check_hierarchy(asset: &AssetView<'_>, report: &mut ValidationReport) {
    let mut depths = vec![0u32; asset.nodes.len()];
    // Échelle uniforme du node et de tous ses ancêtres : la pose d'un collider se compose
    // depuis la racine de l'asset (ADR-151 D2).
    let mut uniform_chain = vec![true; asset.nodes.len()];

    for (index, node) in asset.nodes.iter().enumerate() {
        let at = Located::Node(index);

        if !node.local.is_finite() {
            report.push(Violation::NotFinite("la transformation locale"), at);
        } else {
            let norm = node.local.rotation_norm();
            if !(limits::MIN_QUAT_NORM..=limits::MAX_QUAT_NORM).contains(&norm) {
                report.push(Violation::RotationNotNormalized, at);
            }
        }

        // R-120 : une échelle non uniforme déforme un collider convexe en
        // quelque chose que le solveur ne sait plus décrire — la sienne, ou celle
        // d'un ancêtre, qui s'y compose.
        let parent_uniform = node.is_root()
            || uniform_chain
                .get(node.parent as usize)
                .filter(|_| (node.parent as usize) < index)
                .copied()
                .unwrap_or(true);
        uniform_chain[index] = parent_uniform && node.local.has_uniform_scale();
        if node.collider != NONE_U32 && !uniform_chain[index] {
            report.push(Violation::NonUniformScaleOnCollider, at);
        }

        if node.is_root() {
            depths[index] = 1;
            continue;
        }

        let parent = node.parent as usize;
        if parent >= asset.nodes.len() {
            report.push(
                Violation::ParentOutOfRange {
                    parent: node.parent,
                },
                at,
            );
            depths[index] = 1;
            continue;
        }
        if parent >= index {
            report.push(Violation::ParentAfterChild { parent }, at);
            depths[index] = 1;
            continue;
        }

        depths[index] = depths[parent] + 1;
        if depths[index] > limits::MAX_NODE_DEPTH {
            report.push(
                Violation::DepthExceeded {
                    depth: depths[index],
                },
                at,
            );
        }
    }
}

/// STRUCTURE — les meshes que chaque node porte existent (ADR-122 §5).
///
/// `mesh .. mesh + mesh_count` doit tenir dans le tableau de l'asset, compté en
/// `u64` : la somme de deux `u32` peut déborder, et un débordement ramènerait
/// une plage fausse dans les bornes. Un node sans mesh n'en compte aucun.
fn check_node_meshes(asset: &AssetView<'_>, report: &mut ValidationReport) {
    for (index, node) in asset.nodes.iter().enumerate() {
        let at = Located::Node(index);
        if node.mesh == NONE_U32 {
            if node.mesh_count != 0 {
                report.push(
                    Violation::MeshCountWithoutMesh {
                        count: node.mesh_count,
                    },
                    at,
                );
            }
            continue;
        }
        let count = u32::from(node.mesh_count.max(1));
        if u64::from(node.mesh) + u64::from(count) > asset.meshes.len() as u64 {
            report.push(
                Violation::MeshRangeOutOfAsset {
                    mesh: node.mesh,
                    count,
                    mesh_total: asset.meshes.len(),
                },
                at,
            );
        }
    }
}

/// GÉOMÉTRIE — plages, indices, aires de triangle, boîtes englobantes, plages
/// d'UV.
fn check_geometry(asset: &AssetView<'_>, report: &mut ValidationReport) {
    // Un sommet partagé ne se décode que d'une façon (ADR-122 §4).
    if let Some((first, other)) = uv_range_conflict(asset.meshes) {
        report.push(Violation::UvRangeConflict { other }, Located::Mesh(first));
    }

    for (index, mesh) in asset.meshes.iter().enumerate() {
        let at = Located::Mesh(index);

        if UvRange::from_bits(mesh.uv0_range).is_none() {
            report.push(
                Violation::InvalidUvRange {
                    bits: mesh.uv0_range,
                },
                at,
            );
        }

        if !within(mesh.vertex_offset, mesh.vertex_count, asset.vertices.len()) {
            report.push(Violation::RangeOutOfAsset { what: "sommets" }, at);
            continue;
        }
        if !within(mesh.index_offset, mesh.index_count, asset.indices.len()) {
            report.push(Violation::RangeOutOfAsset { what: "indices" }, at);
            continue;
        }
        if mesh.index_count % 3 != 0 {
            report.push(
                Violation::IndexCountNotTriangles {
                    count: mesh.index_count,
                },
                at,
            );
            continue;
        }

        check_aabb(mesh, at, report);
        check_triangles(asset, mesh, index, report);
    }
}

fn check_aabb(mesh: &MeshDesc, at: Located, report: &mut ValidationReport) {
    let finite = mesh
        .aabb_min
        .iter()
        .chain(&mesh.aabb_max)
        .all(|value| value.is_finite());
    let ordered = mesh
        .aabb_min
        .iter()
        .zip(&mesh.aabb_max)
        .all(|(low, high)| low <= high);
    let bounded = mesh
        .aabb_min
        .iter()
        .zip(&mesh.aabb_max)
        .all(|(low, high)| high - low <= limits::MAX_AABB_EXTENT);

    if !(finite && ordered && bounded) {
        report.push(Violation::InvalidAabb, at);
    }
}

fn check_triangles(
    asset: &AssetView<'_>,
    mesh: &MeshDesc,
    mesh_index: usize,
    report: &mut ValidationReport,
) {
    let first = mesh.index_offset as usize;
    let count = mesh.index_count as usize;

    for (rank, triangle) in asset.indices[first..first + count]
        .chunks_exact(3)
        .enumerate()
    {
        let at = Located::Triangle {
            mesh: mesh_index,
            triangle: rank,
        };

        let mut positions = [[0.0f32; 3]; 3];
        let mut usable = true;
        for (corner, local) in triangle.iter().enumerate() {
            if *local >= mesh.vertex_count {
                report.push(
                    Violation::IndexOutOfRange {
                        index: *local,
                        vertex_count: mesh.vertex_count,
                    },
                    Located::Index(first + rank * 3 + corner),
                );
                usable = false;
                continue;
            }
            positions[corner] = asset.vertices[(mesh.vertex_offset + local) as usize].position;
        }
        if !usable {
            continue;
        }

        let area = triangle_area(&positions);
        if !area.is_finite() || area <= limits::MIN_TRIANGLE_AREA {
            // Un triangle plus petit n'a pas de normale exploitable : la
            // direction qu'on en tirerait ne dépendrait que de l'arrondi.
            report.push(Violation::DegenerateTriangle { area }, at);
        }
    }
}

/// Aire d'un triangle, moitié de la norme du produit vectoriel.
///
/// Partagée avec C-23 : un LOD généré écarte ses triangles dégénérés avec
/// **cette** fonction, pour que la validation de sortie ne puisse pas en juger
/// autrement à un arrondi près.
pub(crate) fn triangle_area(positions: &[[f32; 3]; 3]) -> f32 {
    let edge = |from: usize, to: usize| {
        [
            positions[to][0] - positions[from][0],
            positions[to][1] - positions[from][1],
            positions[to][2] - positions[from][2],
        ]
    };
    let u = edge(0, 1);
    let v = edge(0, 2);
    let cross = [
        u[1] * v[2] - u[2] * v[1],
        u[2] * v[0] - u[0] * v[2],
        u[0] * v[1] - u[1] * v[0],
    ];
    0.5 * (cross[0] * cross[0] + cross[1] * cross[1] + cross[2] * cross[2]).sqrt()
}

/// Drapeaux de mesh qu'un matériau impose (ADR-122 §3).
const MATERIAL_MESH_FLAGS: u8 = mesh_flags::TRANSPARENT | mesh_flags::DOUBLE_SIDED;

/// Noms des six slots, dans l'ordre de `MaterialDesc::texture_slots`.
const SLOT_NAMES: [&str; 6] = ["albedo", "normal", "orm", "emissive", "height", "damage"];

/// MATÉRIAUX — DM-05, slots de texture, index de matériau des meshes,
/// drapeaux recopiés (ADR-122 §8).
///
/// Sans table de matériaux — asset antérieur à ADR-122, ou chargé sans
/// `MATL` —, le matériau par défaut s'applique à chaque mesh et ses index ne
/// désignent rien : il n'y a rien à contrôler.
fn check_materials(asset: &AssetView<'_>, report: &mut ValidationReport) {
    let Some(materials) = asset.materials else {
        return;
    };

    for (index, material) in materials.iter().enumerate() {
        let at = Located::Material(index);
        if let Err(reason) = material.check() {
            report.push(Violation::InvalidMaterial { reason }, at);
        }
        for (slot, texture) in SLOT_NAMES.into_iter().zip(material.texture_slots()) {
            if texture != NO_TEXTURE && usize::from(texture) >= asset.texture_count {
                report.push(
                    Violation::TextureOutOfRange {
                        slot,
                        texture,
                        texture_count: asset.texture_count,
                    },
                    at,
                );
            }
        }
    }

    for (index, mesh) in asset.meshes.iter().enumerate() {
        let at = Located::Mesh(index);
        let Some(material) = materials.get(usize::from(mesh.material)) else {
            report.push(
                Violation::MaterialOutOfRange {
                    material: mesh.material,
                    material_count: materials.len(),
                },
                at,
            );
            continue;
        };
        // Le culling et le tri natifs lisent ces drapeaux dans le mesh, sans
        // charger `MATL` : une copie fausse ferait trier un mesh opaque, ou
        // cacher la face arrière d'une vitre.
        let imposed = material.mesh_flags();
        let carried = mesh.flags & MATERIAL_MESH_FLAGS;
        if carried != imposed {
            report.push(
                Violation::MeshFlagsDisagreeWithMaterial {
                    mesh_flags: carried,
                    material_flags: imposed,
                },
                at,
            );
        }
    }
}

/// UV — bornes avant normalisation (R-142).
fn check_raw_uvs(raw_uvs: &[[f32; 2]], report: &mut ValidationReport) {
    for (index, uv) in raw_uvs.iter().enumerate() {
        for value in uv {
            if !value.is_finite() {
                report.push(
                    Violation::NotFinite("une coordonnée de texture"),
                    Located::Vertex(index),
                );
            } else if !(limits::MIN_UV..=limits::MAX_UV).contains(value) {
                report.push(
                    Violation::UvOutOfRange { value: *value },
                    Located::Vertex(index),
                );
            }
        }
    }
}

/// GÉOMÉTRIE, NORMALES et SKIN — au niveau du sommet.
///
/// Les UV compilés sont des `UNORM16` et le poids de déformation un `UNORM8` :
/// leurs bornes tiennent par construction, et les vérifier reviendrait à
/// vérifier que le type fait ce qu'il dit.
fn check_vertices(asset: &AssetView<'_>, report: &mut ValidationReport) {
    let bone_count = asset.bones.len();
    let skinned = bone_count > 0;

    for (index, vertex) in asset.vertices.iter().enumerate() {
        let at = Located::Vertex(index);

        if !vertex.position.iter().all(|value| value.is_finite()) {
            report.push(Violation::NotFinite("la position"), at);
        }
        let missing = asset.missing_normals.get(index).copied().unwrap_or(false);
        if !missing && vertex.normal[0..3].iter().all(|value| *value == 0) {
            report.push(Violation::NormalNotNormalizable, at);
        }
        if skinned {
            if vertex.weight_sum() == 0 {
                report.push(Violation::WeightsNotNormalizable, at);
            }
            for bone in vertex.bones {
                if usize::from(bone) >= bone_count {
                    report.push(Violation::BoneOutOfRange { bone, bone_count }, at);
                }
            }
        }
    }
}

/// SQUELETTE — les os désignent des nodes, leurs matrices sont finies, et aucun mesh ne se dit
/// skinné sans squelette (DM-10).
fn check_skeleton(asset: &AssetView<'_>, report: &mut ValidationReport) {
    for (index, bone) in asset.bones.iter().enumerate() {
        let at = Located::Bone(index);
        if bone.node as usize >= asset.nodes.len() {
            report.push(
                Violation::NodeOutOfRange {
                    node: bone.node,
                    node_count: asset.nodes.len(),
                },
                at,
            );
        }
        if !bone.inverse_bind.iter().all(|value| value.is_finite()) {
            report.push(Violation::NotFinite("la matrice de liaison inverse"), at);
        }
    }
    if asset.bones.is_empty() {
        for (index, mesh) in asset.meshes.iter().enumerate() {
            if mesh.flags & mesh_flags::SKINNED != 0 {
                report.push(Violation::SkinnedWithoutSkeleton, Located::Mesh(index));
            }
        }
    }
}

/// Valide les seuls clips d'un asset, contre ses nodes : la seconde passe de R-540 au chargement,
/// quand le reste de l'asset a déjà été jugé par la lecture de ses sections.
#[must_use]
pub fn validate_animations(
    nodes: &[ax_model::dm::scene::NodeDesc],
    animations: &[ax_model::dm::animation::AnimationDesc],
    tracks: &[ax_model::dm::animation::TrackDesc],
    keys: &[f32],
) -> ValidationReport {
    let mut report = ValidationReport::default();
    check_animations(
        &AssetView {
            nodes,
            animations,
            tracks,
            keys,
            ..AssetView::default()
        },
        &mut report,
    );
    report
}

/// ANIMATIONS — pistes bornées et jouables, nodes visés existants, temps de clés croissants,
/// valeurs finies, rotations unitaires, durée couvrant les clés (DM-10, R-200).
fn check_animations(asset: &AssetView<'_>, report: &mut ValidationReport) {
    // Le temps de la dernière clé de chaque piste, quand ses clés se lisent.
    let mut last_times = vec![None; asset.tracks.len()];
    for (index, track) in asset.tracks.iter().enumerate() {
        let at = Located::Track(index);
        if track.target_node as usize >= asset.nodes.len() {
            report.push(
                Violation::NodeOutOfRange {
                    node: track.target_node,
                    node_count: asset.nodes.len(),
                },
                at,
            );
        }
        let Some(stride) = track.key_stride() else {
            report.push(
                Violation::UnknownTrackFormat {
                    channel: track.channel,
                    interp: track.interp,
                },
                at,
            );
            continue;
        };
        if track.key_count == 0 {
            report.push(Violation::TrackWithoutKeys, at);
            continue;
        }
        let start = track.key_offset as usize;
        let Some(keys) = (track.key_count as usize)
            .checked_mul(stride)
            .and_then(|length| start.checked_add(length))
            .and_then(|end| asset.keys.get(start..end))
        else {
            report.push(Violation::RangeOutOfAsset { what: "clés" }, at);
            continue;
        };
        let mut previous = None;
        for (rank, key) in keys.chunks_exact(stride).enumerate() {
            let time = key[0];
            if !time.is_finite() || time < 0.0 || previous.is_some_and(|before| time <= before) {
                report.push(Violation::KeyTimesNotIncreasing { key: rank }, at);
                break;
            }
            previous = Some(time);
            if !key[1..].iter().all(|value| value.is_finite()) {
                report.push(Violation::NotFinite("une valeur de clé"), at);
                break;
            }
            if track.channel == channel::ROTATION {
                // La valeur est le quaternion du milieu en `CUBIC_SPLINE`, encadré de ses
                // tangentes, que rien ne demande unitaires.
                let value = if stride == 13 { &key[5..9] } else { &key[1..5] };
                let norm = value.iter().map(|part| part * part).sum::<f32>().sqrt();
                if !(limits::MIN_QUAT_NORM..=limits::MAX_QUAT_NORM).contains(&norm) {
                    report.push(Violation::RotationNotNormalized, at);
                    break;
                }
            }
        }
        last_times[index] = previous;
    }

    for (index, animation) in asset.animations.iter().enumerate() {
        let at = Located::Animation(index);
        if animation.track_count as usize > limits::MAX_ACTIVE_TRACKS {
            report.push(
                Violation::TooManyTracks {
                    count: animation.track_count as usize,
                },
                at,
            );
        }
        if !animation.duration.is_finite() || animation.duration < 0.0 {
            report.push(Violation::NotFinite("la durée"), at);
            continue;
        }
        let start = animation.track_offset as usize;
        let Some(times) = start
            .checked_add(animation.track_count as usize)
            .and_then(|end| last_times.get(start..end))
        else {
            report.push(Violation::RangeOutOfAsset { what: "pistes" }, at);
            continue;
        };
        if let Some(last) = times
            .iter()
            .flatten()
            .copied()
            .reduce(f32::max)
            .filter(|last| *last > animation.duration)
        {
            report.push(
                Violation::DurationBeforeLastKey {
                    duration: animation.duration,
                    last,
                },
                at,
            );
        }
    }
}

/// PHYSIQUE — densité, formes, enveloppes convexes, masses.
fn check_physics(asset: &AssetView<'_>, report: &mut ValidationReport) {
    for (index, collider) in asset.colliders.iter().enumerate() {
        let at = Located::Collider(index);

        if !collider.density.is_finite() || collider.density <= 0.0 {
            report.push(
                Violation::InvalidDensity {
                    density: collider.density,
                },
                at,
            );
        }
        if !collider.shape.has_valid_dimensions() {
            report.push(
                Violation::InvalidShapeDimension {
                    shape: collider.shape.name(),
                },
                at,
            );
        }
        if asset.dynamic_body && !collider.shape.allowed_on_dynamic_body() {
            report.push(
                Violation::ShapeForbiddenOnDynamicBody {
                    shape: collider.shape.name(),
                },
                at,
            );
        }
        if let ColliderShape::ConvexHull { points_count, .. } = collider.shape {
            if !(CONVEX_MIN_POINTS..=CONVEX_MAX_POINTS).contains(&points_count) {
                report.push(
                    Violation::ConvexPointCount {
                        count: points_count,
                    },
                    at,
                );
            }
        }
    }

    for (index, part) in asset.parts.iter().enumerate() {
        let at = Located::Part(index);
        // Les parts de la compilation de déformation ne portent aucune valeur de jeu — masse, seuils, matériau : la
        // definition les pose (ADR-234 D1). Leur masse n'est pas à juger.
        if !asset.deformation_compiled
            && (!part.mass.is_finite()
                || !(limits::MIN_PART_MASS..=limits::MAX_PART_MASS).contains(&part.mass))
        {
            report.push(Violation::MassOutOfRange { mass: part.mass }, at);
        }
        check_fraction(part.detach_threshold, "detach_threshold", at, report);
        check_fraction(part.propagation, "propagation", at, report);
    }
}

fn check_fraction(value: f32, field: &'static str, at: Located, report: &mut ValidationReport) {
    if !value.is_finite() || !(0.0..=1.0).contains(&value) {
        report.push(Violation::FractionOutOfRange { field, value }, at);
    }
}

/// DÉFORMATION — lattices, OBB, déplacements, ancrages, appartenance.
fn check_deformation(asset: &AssetView<'_>, report: &mut ValidationReport) {
    for (index, region) in asset.regions.iter().enumerate() {
        let at = Located::Region(index);

        for (axis, value) in region.res.iter().enumerate() {
            if !(ax_model::dm::integrity::LATTICE_MIN_RES
                ..=ax_model::dm::integrity::LATTICE_MAX_RES)
                .contains(value)
            {
                report.push(
                    Violation::LatticeResolution {
                        axis,
                        value: *value,
                    },
                    at,
                );
            }
        }

        let expected = region.expected_node_count();
        if region.node_count != expected {
            report.push(
                Violation::NodeCountMismatch {
                    declared: region.node_count,
                    expected,
                },
                at,
            );
        }

        if !region.has_volume() {
            report.push(Violation::DegenerateObb, at);
        }
        if !region.thickness.is_finite() || region.thickness <= 0.0 {
            report.push(
                Violation::InvalidThickness {
                    thickness: region.thickness,
                },
                at,
            );
        }

        // R-1211 : au-delà de la moitié de la plus petite dimension, le volume se retourne sur lui-même et le champ n'a
        // plus de sens géométrique. Pour une coque, la dimension est celle du panneau, pas son épaisseur (ADR-234 D7) ; pour une
        // tuile, celle de sa pièce (ADR-253 D8).
        let limit = region.max_disp_limit_in(
            ax_model::dm::integrity::DeformRegionDesc::piece_half(asset.regions, index),
        );
        if !region.max_disp.is_finite() || region.max_disp <= 0.0 || region.max_disp > limit {
            report.push(
                Violation::MaxDisplacementOutOfRange {
                    max_disp: region.max_disp,
                    limit,
                },
                at,
            );
        }

        if region.has(ax_model::dm::integrity::region_flags::ANCHORED_BORDER)
            && !has_anchor(asset, region.anchor_mask_offset, region.node_count)
        {
            report.push(Violation::RegionWithoutAnchor, at);
        }

        // Les listes de la région ne sortent pas de leurs tableaux : ce que le chargement lirait en place.
        if asset.deformation_compiled {
            let bytes = region.node_count.div_ceil(8) as usize;
            let start = region.anchor_mask_offset as usize;
            if start
                .checked_add(bytes)
                .is_none_or(|end| end > asset.anchor_masks.len())
            {
                report.push(Violation::RegionListOutOfRange { list: "ancrages" }, at);
            }
            let first = region.hull_binding_offset as usize;
            let count = region.hull_binding_count as usize;
            if first
                .checked_add(count)
                .is_none_or(|end| end > asset.hull_bindings.len())
            {
                report.push(
                    Violation::RegionListOutOfRange {
                        list: "liaisons d'enveloppe",
                    },
                    at,
                );
            } else {
                check_bindings(
                    asset,
                    region,
                    &asset.hull_bindings[first..first + count],
                    at,
                    report,
                );
            }
        }
        if !asset.parts.is_empty() && usize::from(region.part) >= asset.parts.len() {
            report.push(Violation::RegionPartOutOfRange { part: region.part }, at);
        }
    }

    if asset.deformation_compiled {
        for (index, vertex) in asset.vertices.iter().enumerate() {
            if vertex.region != ax_model::dm::geometry::NO_REGION_U8
                && usize::from(vertex.region) >= asset.regions.len()
            {
                report.push(
                    Violation::VertexRegionOutOfRange {
                        region: vertex.region,
                        region_count: asset.regions.len(),
                    },
                    Located::Vertex(index),
                );
            }
        }
        check_seams(asset, report);
    }

    // Chaque node DEFORMABLE appartient à exactement une région. Le champ
    // `region` étant unique, « au plus une » tient par construction ; c'est
    // « au moins une » qu'il faut vérifier.
    for (index, node) in asset.nodes.iter().enumerate() {
        if !node.has(node_flags::DEFORMABLE) {
            continue;
        }
        if node.region == NONE_U16 || usize::from(node.region) >= asset.regions.len() {
            report.push(Violation::DeformableWithoutRegion, Located::Node(index));
        }
    }
}

/// Les liaisons d'enveloppe d'une région : collider existant, cellule dans le lattice, position dans la cellule.
fn check_bindings(
    asset: &AssetView<'_>,
    region: &ax_model::dm::integrity::DeformRegionDesc,
    bindings: &[ax_model::dm::integrity::HullBindingDesc],
    at: Located,
    report: &mut ValidationReport,
) {
    for binding in bindings {
        let cell_ok = (0..3).all(|axis| {
            u16::from(binding.cell[axis]) + 2 <= u16::from(region.res[axis])
                && binding.frac[axis].is_finite()
                && (0.0..=1.0).contains(&binding.frac[axis])
        });
        if !cell_ok || usize::from(binding.collider) >= asset.colliders.len() {
            report.push(Violation::HullBindingInvalid, at);
            // Une liaison fautive suffit à nommer la région.
            return;
        }
    }
}

/// La table de coutures : des rangs valides, un propriétaire plus petit qui n'est pas lui-même une couture, et des nœuds
/// qui se placent aux **mêmes bits** (ADR-234 D3, CAP-128).
fn check_seams(asset: &AssetView<'_>, report: &mut ValidationReport) {
    let key = |seam: &ax_model::dm::integrity::SeamNodeDesc| (seam.region, seam.node);
    for (index, seam) in asset.seams.iter().enumerate() {
        let at = Located::Region(usize::from(seam.region));
        let (Some(region), Some(owner)) = (
            asset.regions.get(usize::from(seam.region)),
            asset.regions.get(usize::from(seam.owner_region)),
        ) else {
            report.push(
                Violation::SeamInvalid {
                    reason: "région hors de la table",
                },
                at,
            );
            continue;
        };
        if u32::from(seam.node) >= region.node_count
            || u32::from(seam.owner_node) >= owner.node_count
        {
            report.push(
                Violation::SeamInvalid {
                    reason: "nœud hors du lattice",
                },
                at,
            );
            continue;
        }
        if (seam.owner_region, seam.owner_node) >= (seam.region, seam.node) {
            report.push(
                Violation::SeamInvalid {
                    reason: "propriétaire de rang non inférieur",
                },
                at,
            );
        }
        if index > 0 && key(&asset.seams[index - 1]) >= key(seam) {
            report.push(
                Violation::SeamInvalid {
                    reason: "table non triée",
                },
                at,
            );
        }
        if asset
            .seams
            .binary_search_by_key(&(seam.owner_region, seam.owner_node), key)
            .is_ok()
        {
            report.push(
                Violation::SeamInvalid {
                    reason: "propriétaire lui-même couture",
                },
                at,
            );
        }
        let mine = region.node_position(region.node_coordinates(usize::from(seam.node)));
        let theirs = owner.node_position(owner.node_coordinates(usize::from(seam.owner_node)));
        if mine.map(f32::to_bits) != theirs.map(f32::to_bits) {
            report.push(
                Violation::SeamInvalid {
                    reason: "les deux nœuds ne se placent pas aux mêmes bits",
                },
                at,
            );
        }
    }
}

/// Indique si au moins un nœud du bitset d'ancrage est posé.
fn has_anchor(asset: &AssetView<'_>, offset: u32, node_count: u32) -> bool {
    let bytes = node_count.div_ceil(8) as usize;
    let start = offset as usize;
    let Some(mask) = asset.anchor_masks.get(start..start + bytes) else {
        // Un bitset hors bornes ne contient aucun ancrage : le signaler comme
        // « sans ancrage » vaut mieux que de lire à côté.
        return false;
    };
    mask.iter().any(|byte| *byte != 0)
}

/// STRUCTURE — graphe de parts et liaisons.
fn check_structure(asset: &AssetView<'_>, report: &mut ValidationReport) {
    for (index, part) in asset.parts.iter().enumerate() {
        let at = Located::Part(index);
        if part.is_root() {
            continue;
        }
        let parent = usize::from(part.parent_part);
        if parent >= asset.parts.len() {
            report.push(
                Violation::OrphanPart {
                    parent: part.parent_part,
                },
                at,
            );
        } else if has_part_cycle(asset, index) {
            report.push(Violation::PartCycle, at);
        }
    }

    // Les régions d'une part se suivent, et sont les siennes (DM-11).
    if !asset.regions.is_empty() || asset.deformation_compiled {
        for (index, part) in asset.parts.iter().enumerate() {
            if part.region_count == 0 {
                continue;
            }
            let first = usize::from(part.region_first);
            let end = first + usize::from(part.region_count);
            let own = asset
                .regions
                .get(first..end)
                .is_some_and(|range| range.iter().all(|region| usize::from(region.part) == index));
            if !own {
                report.push(Violation::PartRegionRange, Located::Part(index));
            }
        }
    }
    // Le réseau est une liste de parts rangées une fois chacune (D6) : une boucle de liaisons est admise, un rang manquant ou
    // répété ne l'est pas.
    if asset.deformation_compiled && !asset.parts.is_empty() {
        let mut seen = vec![false; asset.parts.len()];
        let permutation = asset.part_order.len() == asset.parts.len()
            && asset.part_order.iter().all(|rank| {
                let rank = usize::from(*rank);
                rank < seen.len() && !core::mem::replace(&mut seen[rank], true)
            });
        if !permutation {
            report.push(Violation::PartOrderInvalid, Located::Asset);
        }
    }

    for (index, link) in asset.links.iter().enumerate() {
        let at = Located::Link(index);

        for part in [link.part_a, link.part_b] {
            if usize::from(part) >= asset.parts.len() {
                report.push(Violation::LinkPartOutOfRange { part }, at);
            }
        }
        if link.part_a == link.part_b {
            report.push(Violation::LinkToItself, at);
        }
        if !link.has_positive_capacities() {
            report.push(Violation::InvalidCapacity, at);
        }
        if link.kind().is_none() {
            report.push(Violation::UnknownLinkKind { raw: link.kind }, at);
        }
        check_fraction(link.propagation, "propagation", at, report);
    }
}

/// Remonte la chaîne des parents jusqu'à une racine, ou jusqu'à revenir sur ses
/// pas.
///
/// Le graphe de parts n'est pas contraint à l'ordre topologique — le cahier des
/// charges ne l'exige que de la hiérarchie de nodes —, un parcours est donc
/// nécessaire. Il est borné par le nombre de parts : au-delà, on a forcément
/// repassé quelque part.
fn has_part_cycle(asset: &AssetView<'_>, from: usize) -> bool {
    let mut current = from;
    for _ in 0..=asset.parts.len() {
        let part = &asset.parts[current];
        if part.is_root() {
            return false;
        }
        let parent = usize::from(part.parent_part);
        if parent >= asset.parts.len() {
            return false;
        }
        current = parent;
    }
    true
}

/// NOMS — uniques par catégorie, ASCII imprimable, au plus 64 octets.
fn check_names(asset: &AssetView<'_>, report: &mut ValidationReport) {
    let mut seen: Vec<(&str, &str)> = Vec::with_capacity(asset.names.len());

    for entry in asset.names {
        let at = Located::Asset;

        if entry.name.is_empty() {
            report.push(Violation::InvalidName { reason: "vide" }, at);
        } else if entry.name.len() > limits::MAX_NAME_BYTES {
            report.push(
                Violation::InvalidName {
                    reason: "plus de 64 octets",
                },
                at,
            );
        } else if !entry
            .name
            .bytes()
            .all(|byte| byte.is_ascii_graphic() || byte == b' ')
        {
            // Un nom non imprimable ne se retrouve dans aucun message d'erreur
            // ni dans aucun outil : il rendrait le modèle indébogable.
            report.push(
                Violation::InvalidName {
                    reason: "caractère non imprimable",
                },
                at,
            );
        }

        if seen.contains(&(entry.category, entry.name)) {
            report.push(
                Violation::DuplicateName {
                    category: entry.category,
                },
                at,
            );
        } else {
            seen.push((entry.category, entry.name));
        }
    }
}

/// Indique si `offset..offset + count` tient dans `len`.
fn within(offset: u32, count: u32, len: usize) -> bool {
    match offset.checked_add(count) {
        Some(end) => end as usize <= len,
        None => false,
    }
}

/// Sommet neutre, pour les tests.
#[cfg(test)]
pub(crate) fn vertex(position: [f32; 3]) -> ax_model::dm::geometry::Vertex {
    ax_model::dm::geometry::Vertex {
        position,
        normal: [0, 127, 0, 0],
        tangent: [127, 0, 0, 127],
        uv0: [0; 2],
        uv1: [0; 2],
        color: [255; 4],
        bones: [0; 4],
        weights: [255, 0, 0, 0],
        region: ax_model::dm::geometry::NO_REGION_U8,
        def_w: 0,
        _pad: [0; 6],
    }
}
