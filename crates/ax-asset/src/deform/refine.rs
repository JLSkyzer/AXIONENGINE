//! La tôle découpée : de quoi montrer un creux là où le modèle n'a pas de sommet (ADR-234 D11, amendement A416).
//!
//! Le champ déplace des **sommets**. Un capot fait d'une boîte de douze triangles n'en a qu'à ses coins : un choc au milieu
//! creuse le lattice, et rien ne le montre. La compilation ajoute donc, pour chaque mesh d'une région, une seconde liste de
//! triangles dont aucune arête ne dépasse la maille du lattice. Au repos c'est la même surface : on ne fait que couper des
//! arêtes.
//!
//! # Ce qui ne change pas
//!
//! - les sommets et les triangles de l'auteur, dans leur ordre : les nouveaux sommets suivent ceux de leur mesh, et la liste
//!   découpée est un mesh de plus, comme un niveau de détail. **Un objet intact se dessine avec les triangles d'avant** ;
//! - les régions, les ancrages, les colliders, les liaisons : tout cela est déjà décidé quand la découpe passe.
//!
//! # Sans fente
//!
//! Une arête se coupe selon sa seule longueur, en un point que ses deux bouts décident sans regarder qui la parcourt : deux
//! triangles d'une même région qui la partagent la coupent au même point, même quand une arête vive y dédouble les sommets. Le
//! point est au bout d'un nombre **entier** de parts de l'arête, et non en son milieu : un panneau de cinq mailles en donne
//! cinq, là où des moitiés successives en feraient huit. Seul un triangle devenu trop petit pour en être un (aire
//! sous `MIN_TRIANGLE_AREA`) disparaît, et il ne couvrait rien.
//!
//! # Les niveaux de détail
//!
//! Le mesh d'un niveau de détail se découpe lui aussi, à une maille doublée par niveau : un creux ne disparaît pas quand le
//! dessin change de niveau, il perd en finesse comme le reste.

use super::frame::{add, dot, scale, Vec3};
use crate::import::ImportedAsset;
use crate::validate::triangle_area;
use ax_model::dm::geometry::{encode_normal, MeshDesc, Vertex};
use ax_model::dm::integrity::RefinedMeshDesc;
use ax_model::dm::limits;
use std::collections::BTreeMap;

/// Ce qu'une arête peut dépasser de la maille avant d'être coupée : l'arrondi d'un modèle déjà découpé à la maille.
const TOLERANCE: f64 = 1.01;

/// Passes de découpe au plus : chacune ramène les arêtes trop longues aux deux tiers de leur longueur, ou moins.
const MAX_PASSES: usize = 32;

/// Ce que la compilation sait d'un sommet au moment de le découper.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(super) struct Owner {
    /// Son groupe : la région déclarée, ou la part.
    pub group: usize,
    /// Sa place, dans l'espace de sa part.
    pub p: Vec3,
    /// Le node qui le porte est rigide.
    pub rigid: bool,
    /// Le poids que l'auteur lui donne, de 0 à 1.
    pub authored: f64,
}

/// La cellule du lattice d'un groupe : ses axes, et sa longueur sur chacun.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(super) struct Cell {
    /// Axes du lattice, unitaires.
    pub axes: [Vec3; 3],
    /// Longueur d'une cellule par axe, en mètres.
    pub size: Vec3,
}

impl Cell {
    /// En combien de parts l'arête se coupe pour qu'aucune ne dépasse la cellule, agrandie de `growth`, sur aucun axe ; 1 : elle
    /// tient. `(a, b)` et `(b, a)` répondent pareil.
    fn parts(&self, a: Vec3, b: Vec3, growth: f64) -> u32 {
        let edge = [b[0] - a[0], b[1] - a[1], b[2] - a[2]];
        (0..3)
            .map(|axis| {
                let cells =
                    dot(edge, self.axes[axis]).abs() / (self.size[axis] * growth * TOLERANCE);
                (cells.ceil() as u32).max(1)
            })
            .fold(1, u32::max)
    }
}

/// Ce que la découpe a fait.
#[derive(Debug, Clone, PartialEq)]
pub(super) struct Refinement {
    /// Les meshes découpés, par mesh source croissant.
    pub meshes: Vec<RefinedMeshDesc>,
    /// Triangles que les listes découpées ont de plus que leurs sources.
    pub added_triangles: usize,
    /// Sommets ajoutés.
    pub added_vertices: usize,
    /// Facteur dont la maille visée a grandi pour tenir dans le budget ; 1 : elle n'a pas bougé.
    pub growth: f64,
}

/// Une plage de sommets, et ce qu'on lui ajoute.
struct Range {
    offset: usize,
    count: usize,
    added: Vec<Added>,
    /// Les sommets posés sur une arête, par ses deux bouts et son nombre de parts.
    cuts: BTreeMap<(u32, u32, u32), u32>,
}

/// Un sommet ajouté.
#[derive(Clone, Copy)]
struct Added {
    vertex: Vertex,
    raw_uv: [f32; 2],
    owner: Option<Owner>,
    /// L'arête qu'il coupe, par ses deux bouts dans la plage, et à quelle fraction.
    ends: [u32; 2],
    t: f64,
}

/// Les listes découpées d'un essai : ce que chaque plage reçoit, et les triangles de chaque mesh.
struct Attempt {
    ranges: BTreeMap<usize, Range>,
    lists: Vec<(usize, Vec<u32>)>,
}

/// Découpe les meshes déformables d'un asset à la maille de leur région.
///
/// `owners` a une entrée par sommet, `cells` une par groupe. `place` rend la région et le poids d'un sommet nouveau. `budget`
/// borne les triangles ajoutés : au-delà, la maille visée grandit jusqu'à ce qu'ils tiennent, comme celle du lattice
/// (ADR-234 D8).
pub(super) fn refine(
    asset: &mut ImportedAsset,
    owners: &[Option<Owner>],
    cells: &[Option<Cell>],
    budget: usize,
    place: impl Fn(&Owner) -> (u8, u8),
) -> Refinement {
    let sources = sources(asset, owners, cells);
    if budget == 0 || sources.is_empty() || !ranges_are_disjoint(&asset.meshes) {
        return Refinement {
            meshes: Vec::new(),
            added_triangles: 0,
            added_vertices: 0,
            growth: 1.0,
        };
    }
    let mut growth = 1.0f64;
    loop {
        if let Some(found) = attempt(asset, owners, cells, &sources, growth, budget) {
            return apply(asset, found, growth, &place);
        }
        // Une maille assez grande ne coupe plus rien, et rien ajouté tient dans tout budget : la boucle finit.
        growth *= 1.25;
    }
}

/// Les meshes que la découpe regarde : ceux dont les sommets ont une région souple, niveaux de détail compris.
fn sources(asset: &ImportedAsset, owners: &[Option<Owner>], cells: &[Option<Cell>]) -> Vec<usize> {
    (0..asset.meshes.len())
        .filter(|rank| {
            let mesh = &asset.meshes[*rank];
            mesh.index_count > 0 && cell_of(mesh, owners, cells).is_some()
        })
        .collect()
}

/// La cellule du lattice qui tient un mesh ; `None` : aucune région, ou une pièce rigide. Une plage de sommets a un seul node,
/// donc un seul groupe.
fn cell_of(mesh: &MeshDesc, owners: &[Option<Owner>], cells: &[Option<Cell>]) -> Option<Cell> {
    if mesh.vertex_count == 0 {
        return None;
    }
    let owner = owners[mesh.vertex_offset as usize].filter(|owner| !owner.rigid)?;
    cells[owner.group]
}

/// Deux meshes partagent toute leur plage de sommets, ou rien : c'est ce que la fusion et les niveaux de détail laissent.
fn ranges_are_disjoint(meshes: &[MeshDesc]) -> bool {
    let mut ranges: Vec<(u32, u32)> = meshes
        .iter()
        .filter(|mesh| mesh.vertex_count > 0)
        .map(|mesh| (mesh.vertex_offset, mesh.vertex_count))
        .collect();
    ranges.sort_unstable();
    ranges.dedup();
    ranges
        .windows(2)
        .all(|pair| pair[0].0 + pair[0].1 <= pair[1].0)
}

/// Les listes découpées à cette maille, ou `None` : elles dépassent le budget ou les bornes du format.
fn attempt(
    asset: &ImportedAsset,
    owners: &[Option<Owner>],
    cells: &[Option<Cell>],
    sources: &[usize],
    growth: f64,
    budget: usize,
) -> Option<Attempt> {
    let mut ranges: BTreeMap<usize, Range> = BTreeMap::new();
    let mut lists = Vec::new();
    let (mut triangles, mut indices, mut vertices) = (0usize, 0usize, 0usize);
    for &rank in sources {
        let mesh = &asset.meshes[rank];
        let Some(cell) = cell_of(mesh, owners, cells) else {
            continue;
        };
        let growth = growth * f64::from(1u32 << mesh.lod.min(7));
        let offset = mesh.vertex_offset as usize;
        let range = ranges.entry(offset).or_insert_with(|| Range {
            offset,
            count: mesh.vertex_count as usize,
            added: Vec::new(),
            cuts: BTreeMap::new(),
        });
        let before = range.added.len();
        let start = mesh.index_offset as usize;
        let authored = mesh.index_count as usize / 3;
        let mut current: Vec<[u32; 3]> = asset.indices[start..start + mesh.index_count as usize]
            .chunks_exact(3)
            .map(|t| [t[0], t[1], t[2]])
            .collect();
        let mut split = false;
        for _ in 0..MAX_PASSES {
            let mut next = Vec::with_capacity(current.len());
            let mut again = false;
            for triangle in &current {
                again |= cut(asset, owners, &cell, growth, range, *triangle, &mut next);
                if triangles + next.len().saturating_sub(authored) > budget {
                    return None;
                }
            }
            if !again {
                break;
            }
            split = true;
            current = next;
        }
        if !split {
            continue;
        }
        let list: Vec<u32> = current
            .into_iter()
            .filter(|triangle| {
                let corners = triangle.map(|v| vertex_of(asset, range, v).position);
                triangle_area(&corners) > limits::MIN_TRIANGLE_AREA
            })
            .flatten()
            .collect();
        triangles += (list.len() / 3).saturating_sub(authored);
        indices += list.len();
        vertices += range.added.len() - before;
        if asset.vertices.len() + vertices > limits::MAX_VERTICES
            || asset.indices.len() + indices > limits::MAX_INDICES
        {
            return None;
        }
        lists.push((rank, list));
    }
    Some(Attempt { ranges, lists })
}

/// Coupe un triangle selon ses arêtes trop longues. Rend vrai s'il en avait une.
fn cut(
    asset: &ImportedAsset,
    owners: &[Option<Owner>],
    cell: &Cell,
    growth: f64,
    range: &mut Range,
    triangle: [u32; 3],
    out: &mut Vec<[u32; 3]>,
) -> bool {
    let place = triangle.map(|v| owner_of(owners, range, v));
    let parts = [0, 1, 2].map(|k| match (place[k], place[(k + 1) % 3]) {
        (Some(a), Some(b)) => cell.parts(a.p, b.p, growth),
        _ => 1,
    });
    let long = parts.map(|n| n > 1);
    let mut mid = |k: usize| {
        let ends = [triangle[k], triangle[(k + 1) % 3]];
        cut_point(asset, owners, range, ends, parts[k])
    };
    match long {
        [false, false, false] => {
            out.push(triangle);
            return false;
        }
        [true, true, true] => {
            let [a, b, c] = triangle;
            let (ab, bc, ca) = (mid(0), mid(1), mid(2));
            out.extend([[a, ab, ca], [ab, b, bc], [ca, bc, c], [ab, bc, ca]]);
        }
        _ if long.iter().filter(|l| **l).count() == 1 => {
            let k = long.iter().position(|l| *l).unwrap_or(0);
            let [a, b, c] = [triangle[k], triangle[(k + 1) % 3], triangle[(k + 2) % 3]];
            let m = mid(k);
            out.extend([[a, m, c], [m, b, c]]);
        }
        _ => {
            // L'arête gardée va de `c` à `a` ; `b` est le coin des deux autres.
            let kept = long.iter().position(|l| !*l).unwrap_or(0);
            let (first, second) = ((kept + 1) % 3, (kept + 2) % 3);
            let [a, b, c] = [triangle[first], triangle[second], triangle[kept]];
            let (ab, bc) = (mid(first), mid(second));
            out.push([ab, b, bc]);
            // Le quadrilatère restant se coupe par sa plus courte diagonale ; à égalité, par le premier coin.
            let length =
                |x: u32, y: u32| match (owner_of(owners, range, x), owner_of(owners, range, y)) {
                    (Some(x), Some(y)) => {
                        let d = [x.p[0] - y.p[0], x.p[1] - y.p[1], x.p[2] - y.p[2]];
                        dot(d, d)
                    }
                    _ => 0.0,
                };
            if length(a, bc) <= length(ab, c) {
                out.extend([[a, ab, bc], [a, bc, c]]);
            } else {
                out.extend([[a, ab, c], [ab, bc, c]]);
            }
        }
    }
    true
}

fn owner_of(owners: &[Option<Owner>], range: &Range, local: u32) -> Option<Owner> {
    let local = local as usize;
    if local < range.count {
        owners[range.offset + local]
    } else {
        range.added[local - range.count].owner
    }
}

fn vertex_of(asset: &ImportedAsset, range: &Range, local: u32) -> Vertex {
    let local = local as usize;
    if local < range.count {
        asset.vertices[range.offset + local]
    } else {
        range.added[local - range.count].vertex
    }
}

fn raw_uv_of(asset: &ImportedAsset, range: &Range, local: u32) -> [f32; 2] {
    let local = local as usize;
    if local < range.count {
        asset
            .raw_uvs
            .get(range.offset + local)
            .copied()
            .unwrap_or([0.0; 2])
    } else {
        range.added[local - range.count].raw_uv
    }
}

/// Le sommet qui coupe une arête de `parts` parts, créé à sa première demande : à la moitié de ses parts, arrondie vers le bout
/// que ses coordonnées rangent en premier. Deux sommets d'une arête vive sont à la même place : leur arête se coupe au même
/// point, quel que soit le rang ou le sens dans lequel un triangle la donne.
fn cut_point(
    asset: &ImportedAsset,
    owners: &[Option<Owner>],
    range: &mut Range,
    ends: [u32; 2],
    parts: u32,
) -> u32 {
    let place = ends.map(|end| owner_of(owners, range, end).map_or([0.0; 3], |owner| owner.p));
    let order = (0..3)
        .map(|axis| place[0][axis].total_cmp(&place[1][axis]))
        .find(|order| order.is_ne())
        .unwrap_or_else(|| ends[0].cmp(&ends[1]));
    let [a, b] = if order.is_gt() {
        [ends[1], ends[0]]
    } else {
        ends
    };
    // Un nombre pair de parts se coupe au milieu, quel qu'il soit : le même sommet sert à tous les niveaux de détail.
    let key = (a, b, if parts.is_multiple_of(2) { 2 } else { parts });
    if let Some(known) = range.cuts.get(&key) {
        return *known;
    }
    let t = f64::from(key.2 / 2) / f64::from(key.2);
    let uv = [raw_uv_of(asset, range, a), raw_uv_of(asset, range, b)];
    let owner = match (owner_of(owners, range, a), owner_of(owners, range, b)) {
        (Some(x), Some(y)) => Some(Owner {
            group: x.group,
            p: add(scale(x.p, 1.0 - t), scale(y.p, t)),
            rigid: x.rigid,
            authored: x.authored * (1.0 - t) + y.authored * t,
        }),
        _ => None,
    };
    let local = (range.count + range.added.len()) as u32;
    range.added.push(Added {
        vertex: between(&vertex_of(asset, range, a), &vertex_of(asset, range, b), t),
        raw_uv: [0, 1].map(|k| mix(uv[0][k], uv[1][k], t)),
        owner,
        ends: [a, b],
        t,
    });
    range.cuts.insert(key, local);
    local
}

/// La valeur à la fraction `t` du chemin de `a` à `b`.
fn mix(a: f32, b: f32, t: f64) -> f32 {
    (f64::from(a) * (1.0 - t) + f64::from(b) * t) as f32
}

/// Le sommet à la fraction `t` du chemin de `a` à `b`.
fn between(a: &Vertex, b: &Vertex, t: f64) -> Vertex {
    let round = |x: f64, y: f64| (x * (1.0 - t) + y * t + 0.5).floor();
    let (bones, weights) = blend_bones(a, b, t);
    Vertex {
        position: [0, 1, 2].map(|k| mix(a.position[k], b.position[k], t)),
        normal: direction(a.normal, b.normal, t),
        tangent: direction(a.tangent, b.tangent, t),
        uv0: [0, 1].map(|k| round(a.uv0[k].into(), b.uv0[k].into()) as u16),
        uv1: [0, 1].map(|k| round(a.uv1[k].into(), b.uv1[k].into()) as u16),
        color: [0, 1, 2, 3].map(|k| round(a.color[k].into(), b.color[k].into()) as u8),
        bones,
        weights,
        ..*a
    }
}

/// La direction à la fraction `t` du chemin de deux directions quantifiées ; la première si elles s'annulent. Le quatrième octet,
/// le signe de la bitangente, est celui de la première : la génération des tangentes dédouble un sommet dont le signe change.
fn direction(a: [i8; 4], b: [i8; 4], t: f64) -> [i8; 4] {
    if a == b {
        return a;
    }
    let sum = [0, 1, 2].map(|k| mix(a[k].into(), b[k].into(), t));
    if sum.iter().all(|value| value.abs() < 1.0) {
        return a;
    }
    let [x, y, z, _] = encode_normal(sum);
    [x, y, z, a[3]]
}

/// Les os d'un sommet entre deux autres : les poids mêlés par os, les quatre plus forts, de somme 255 (R-141).
fn blend_bones(a: &Vertex, b: &Vertex, t: f64) -> ([u8; 4], [u8; 4]) {
    if a.bones == b.bones && a.weights == b.weights {
        return (a.bones, a.weights);
    }
    let mut sum: BTreeMap<u8, f64> = BTreeMap::new();
    for (vertex, share) in [(a, 1.0 - t), (b, t)] {
        for (bone, weight) in vertex.bones.iter().zip(vertex.weights) {
            if weight > 0 {
                *sum.entry(*bone).or_default() += f64::from(weight) * share;
            }
        }
    }
    let mut ranked: Vec<(u8, f64)> = sum.into_iter().collect();
    ranked.sort_by(|x, y| y.1.total_cmp(&x.1).then(x.0.cmp(&y.0)));
    ranked.truncate(4);
    let total: f64 = ranked.iter().map(|(_, weight)| weight).sum();
    if total <= 0.0 {
        return (a.bones, a.weights);
    }
    let (mut bones, mut weights) = ([0u8; 4], [0u8; 4]);
    let mut left = u32::from(Vertex::WEIGHT_SUM);
    for (slot, (bone, weight)) in ranked.iter().enumerate().skip(1) {
        let share = weight * f64::from(Vertex::WEIGHT_SUM) / total;
        bones[slot] = *bone;
        weights[slot] = share.floor() as u8;
        left -= u32::from(weights[slot]);
    }
    // Le plus fort prend le reste : la somme est exacte.
    bones[0] = ranked[0].0;
    weights[0] = left as u8;
    (bones, weights)
}

/// Écrit les sommets ajoutés à la suite de ceux de leur mesh, et chaque liste découpée comme un mesh de plus.
fn apply(
    asset: &mut ImportedAsset,
    found: Attempt,
    growth: f64,
    place: &impl Fn(&Owner) -> (u8, u8),
) -> Refinement {
    let before = asset.vertices.len();
    let uvs = asset.raw_uvs.len() == before;
    let normals = asset.missing_normals.len() == before;
    let tangents = asset.authored_tangents.len() == before;
    let morphs = asset.morph_rows.len() == before;
    let mut added_vertices = 0;
    // De la dernière plage à la première : insérer ne déplace que ce qui est déjà traité.
    for range in found.ranges.values().rev().filter(|r| !r.added.is_empty()) {
        let at = range.offset + range.count;
        let grown = range.added.len();
        asset.vertices.splice(
            at..at,
            range.added.iter().map(|added| {
                let (region, def_w) = added
                    .owner
                    .as_ref()
                    .map_or((added.vertex.region, added.vertex.def_w), place);
                Vertex {
                    region,
                    def_w,
                    ..added.vertex
                }
            }),
        );
        if uvs {
            asset
                .raw_uvs
                .splice(at..at, range.added.iter().map(|added| added.raw_uv));
        }
        if normals {
            asset
                .missing_normals
                .splice(at..at, core::iter::repeat_n(false, grown));
        }
        if tangents {
            let authored = asset.authored_tangents[range.offset];
            asset
                .authored_tangents
                .splice(at..at, core::iter::repeat_n(authored, grown));
        }
        if morphs {
            // Un sommet coupe une arête dont les deux bouts le précèdent : leurs lignes sont déjà là.
            let mut rows = asset.morph_rows[range.offset..at].to_vec();
            for added in &range.added {
                let [a, b] = added.ends.map(|end| rows[end as usize]);
                rows.push(asset.morphs.between(a, b, added.t));
            }
            asset
                .morph_rows
                .splice(at..at, rows.into_iter().skip(range.count));
        }
        for mesh in &mut asset.meshes {
            if mesh.vertex_count > 0 && mesh.vertex_offset as usize == range.offset {
                mesh.vertex_count += grown as u32;
            } else if mesh.vertex_offset as usize >= at {
                mesh.vertex_offset += grown as u32;
            }
        }
        added_vertices += grown;
    }
    let mut meshes = Vec::with_capacity(found.lists.len());
    let mut added_triangles = 0;
    for (source, list) in found.lists {
        let base = asset.meshes[source];
        let ordered = crate::foreign_heap::optimize_vertex_cache(&list, base.vertex_count as usize);
        added_triangles += (ordered.len()).saturating_sub(base.index_count as usize) / 3;
        meshes.push(RefinedMeshDesc {
            source: source as u32,
            refined: asset.meshes.len() as u32,
        });
        asset.meshes.push(MeshDesc {
            index_offset: asset.indices.len() as u32,
            index_count: ordered.len() as u32,
            ..base
        });
        asset.indices.extend_from_slice(&ordered);
    }
    Refinement {
        meshes,
        added_triangles,
        added_vertices,
        growth,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_model::dm::geometry::NO_REGION_U8;

    fn sommet(position: [f32; 3]) -> Vertex {
        Vertex {
            position,
            normal: [0, 0, 127, 0],
            tangent: [127, 0, 0, 127],
            uv0: [0, 65535],
            uv1: [0; 2],
            color: [255; 4],
            bones: [0; 4],
            weights: [255, 0, 0, 0],
            region: NO_REGION_U8,
            def_w: 0,
            _pad: [0; 6],
        }
    }

    #[test]
    fn t1623_un_sommet_ajoute_mele_chaque_attribut_et_garde_la_somme_des_poids() {
        let mut a = sommet([0.0, 2.0, 4.0]);
        let mut b = sommet([1.0, -2.0, 6.0]);
        a.normal = [127, 0, 0, 0];
        b.normal = [0, 127, 0, 0];
        b.uv0 = [1000, 0];
        a.color = [0, 255, 10, 255];
        a.bones = [3, 5, 0, 0];
        a.weights = [200, 55, 0, 0];
        b.bones = [5, 7, 9, 11];
        b.weights = [100, 100, 40, 15];
        let m = between(&a, &b, 0.5);
        assert_eq!(m.position, [0.5, 0.0, 5.0]);
        assert_eq!(m.normal, [90, 90, 0, 0]);
        assert_eq!(m.tangent, a.tangent);
        assert_eq!(m.uv0, [500, 32768]);
        assert_eq!(m.color, [128, 255, 133, 255]);
        // Os 3 (200), 5 (155), 7 (100), 9 (40) ; l'os 11 (15), cinquième, tombe.
        assert_eq!(m.bones, [3, 5, 7, 9]);
        assert_eq!(m.weight_sum(), Vertex::WEIGHT_SUM);
        assert!(
            m.weights.windows(2).all(|w| w[0] >= w[1]),
            "{:?}",
            m.weights
        );
        let m = between(&a, &b, 0.25);
        assert_eq!(m.position, [0.25, 1.0, 4.5]);
        assert_eq!(m.uv0, [250, 49151]);
        assert_eq!(m.color, [64, 255, 71, 255]);
        assert_eq!(m.weight_sum(), Vertex::WEIGHT_SUM);
        assert_eq!(between(&a, &a, 0.4), a, "entre deux fois le même, lui-même");
    }

    #[test]
    fn t1623_une_arete_se_coupe_en_parts_entieres_et_pareil_dans_les_deux_sens() {
        let cell = Cell {
            axes: [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]],
            size: [0.1, 0.2, 0.1],
        };
        let origin = [0.0; 3];
        assert_eq!(cell.parts(origin, [0.1, 0.0, 0.0], 1.0), 1);
        assert_eq!(cell.parts(origin, [0.5, 0.0, 0.0], 1.0), 5);
        assert_eq!(cell.parts([0.5, 0.0, 0.0], origin, 1.0), 5);
        assert_eq!(cell.parts(origin, [0.0, 0.5, 0.0], 1.0), 3);
        assert_eq!(
            cell.parts(origin, [0.5, 0.0, 0.0], 2.0),
            3,
            "un niveau de détail"
        );
        assert_eq!(cell.parts(origin, origin, 1.0), 1);
    }

    #[test]
    fn t1704_la_decoupe_emporte_les_cibles_de_forme() {
        use crate::morph::{MorphDelta, MorphPool};
        // Un triangle de 0,4 m sur une maille de 0,1 m : deux coupes de suite, un sommet né d'une arête déjà coupée.
        let coins = [[0.0, 0.0, 0.0], [0.4, 0.0, 0.0], [0.0, 0.4, 0.0]];
        let mut asset = ImportedAsset {
            meshes: vec![MeshDesc {
                vertex_offset: 0,
                vertex_count: 3,
                index_offset: 0,
                index_count: 3,
                material: 0,
                lod: 0,
                flags: 0,
                aabb_min: [0.0; 3],
                aabb_max: [0.4; 3],
                region: 0,
                uv0_range: 0,
            }],
            vertices: coins.map(sommet).to_vec(),
            indices: vec![0, 1, 2],
            ..ImportedAsset::default()
        };
        asset.morphs = MorphPool::new(vec!["creux".into()]);
        // La cible descend chaque sommet de son abscisse : exact à toute fraction d'arête.
        asset.morph_rows = coins
            .map(|p| {
                asset.morphs.intern(&[MorphDelta {
                    position: [0.0, 0.0, -p[0]],
                    normal: [0.0; 3],
                }])
            })
            .to_vec();
        let owners: Vec<Option<Owner>> = coins
            .iter()
            .map(|p| {
                Some(Owner {
                    group: 0,
                    p: p.map(f64::from),
                    rigid: false,
                    authored: 1.0,
                })
            })
            .collect();
        let cell = Cell {
            axes: [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]],
            size: [0.1; 3],
        };
        let done = refine(&mut asset, &owners, &[Some(cell)], 1000, |_| (0, 255));
        assert!(
            done.added_vertices > 3,
            "{} sommets ajoutés",
            done.added_vertices
        );
        assert_eq!(asset.morph_rows.len(), asset.vertices.len());
        for (vertex, row) in asset.vertices.iter().zip(&asset.morph_rows) {
            let moved = asset.morphs.row(*row)[0].position;
            assert!(
                (moved[2] + vertex.position[0]).abs() < 1e-6,
                "{:?} bouge de {moved:?}",
                vertex.position
            );
        }
    }

    #[test]
    fn t1623_deux_directions_opposees_rendent_la_premiere() {
        assert_eq!(
            direction([0, 0, 127, 0], [0, 0, -127, 0], 0.5),
            [0, 0, 127, 0]
        );
        assert_eq!(
            direction([127, 0, 0, -127], [0, 127, 0, -127], 0.5),
            [90, 90, 0, -127]
        );
    }

    #[test]
    fn t1623_des_plages_qui_se_chevauchent_ne_se_decoupent_pas() {
        let mesh = |vertex_offset, vertex_count| MeshDesc {
            vertex_offset,
            vertex_count,
            index_offset: 0,
            index_count: 3,
            material: 0,
            lod: 0,
            flags: 0,
            aabb_min: [0.0; 3],
            aabb_max: [1.0; 3],
            region: 0,
            uv0_range: 0,
        };
        // Deux niveaux d'un même mesh partagent toute leur plage ; deux meshes voisins se touchent.
        assert!(ranges_are_disjoint(&[mesh(0, 4), mesh(0, 4), mesh(4, 8)]));
        assert!(!ranges_are_disjoint(&[mesh(0, 4), mesh(3, 8)]));
    }
}
