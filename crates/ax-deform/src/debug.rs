//! Les traits des overlays de la déformation — `deform_lattice`, `deform_heat`, `strain` (C-67, §31.4, ADR-249).
//!
//! Lecture seule (R-1020) : la grille de chaque région, à la position que ses champs plastique et élastique lui donnent,
//! dans **l'espace de sa part** (mètres, repère rigide du node racine de la part). Java pose chaque région à la pose dessinée
//! de ce node ([`debug_frame::PART`](ax_model::dm::debug::debug_frame::PART)) ; le rang de la région est dans les drapeaux de
//! la plage, à côté du niveau et de la nature ([`deform_flags`]).
//!
//! Rien n'est calculé si aucun des trois overlays n'est demandé (R-2280).

use crate::region::RegionDef;
use crate::store::DeformStore;
use crate::surface::plastic_displacement;
use crate::tear::{cell_index, is_torn};
use ax_det::Step3;
use ax_model::dm::debug::{deform_flags, overlay, DebugSegment};
use ax_model::dm::handle::Handle;

/// Les overlays que ce module trace.
pub const OVERLAYS: u64 = overlay::GRIDS;

/// L'allongement relatif d'une arête, `|L − L₀| / L₀`, qui atteint le niveau 7 de `strain` : 20 %. Constante de tracé,
/// sans effet sur la simulation.
pub const STRAIN_FULL: f32 = 0.2;

/// Sous cet allongement relatif, une arête est intacte : au-dessus des arrondis de `f32`.
const STRAIN_NOISE: f32 = 1.0e-4;

/// Côté de la croix d'un nœud ancré, en part de la plus petite maille.
const ANCHOR_MARK: f32 = 0.2;

/// Le plus haut niveau de `deform_heat` et de `strain`.
const TOP_LEVEL: u32 = 7;

/// Les traits d'une région pour un overlay, sous les mêmes drapeaux.
#[derive(Debug, Clone, PartialEq)]
pub struct RegionLines {
    /// Rang de la région dans la definition.
    pub region: u16,
    /// Rang de l'overlay au §31.4.
    pub overlay: u32,
    /// Drapeaux, voir [`deform_flags`] ; le rang de la région compris.
    pub flags: u32,
    /// Segments, dans l'espace de la part.
    pub segments: Vec<DebugSegment>,
}

/// Les traits des overlays de `mask` pour une assembly ; vide si elle est inconnue ou si `mask` n'en demande aucun.
///
/// Les plages les plus informatives viennent d'abord — ancrages et déplacements, cellules déchirées, puis les niveaux du plus
/// haut au plus bas —, pour qu'un budget trop court garde ce qui se lit.
#[must_use]
pub fn region_lines(store: &DeformStore, handle: Handle, mask: u64) -> Vec<RegionLines> {
    let mut out = Vec::new();
    if mask & OVERLAYS == 0 {
        return out;
    }
    let Some(definition) = store.definition(handle) else {
        return out;
    };
    let mut plastic = Vec::new();
    if store.read_plastic(handle, &mut plastic).is_none() {
        return out;
    }
    for (rank, region) in definition.regions().iter().enumerate() {
        let rank = rank as u16;
        let grid = Grid::new(
            region,
            &plastic[usize::from(rank)],
            &store.elastic(handle, rank),
        );
        if mask & overlay::DEFORM_LATTICE != 0 {
            grid.lattice(rank, &mut out);
        }
        if mask & overlay::DEFORM_HEAT != 0 {
            grid.heat(rank, &mut out);
        }
        if mask & overlay::STRAIN != 0 {
            grid.strain(rank, &store.torn(handle, rank), &mut out);
        }
    }
    // Tri stable : d'abord ce qui n'est pas un niveau, puis les niveaux décroissants, les régions dans leur ordre.
    out.sort_by_key(|lines| (lines.overlay, core::cmp::Reverse(priority(lines.flags))));
    out
}

/// Le rang d'intérêt d'une plage.
fn priority(flags: u32) -> u32 {
    let marked = flags & (deform_flags::ANCHORED | deform_flags::MOVED | deform_flags::TORN);
    if marked != 0 {
        TOP_LEVEL + 1
    } else {
        flags & deform_flags::LEVEL_MASK
    }
}

/// Une arête de la grille : ses deux nœuds, son axe et les indices du premier.
#[derive(Debug, Clone, Copy)]
struct Edge {
    a: usize,
    b: usize,
    axis: usize,
    at: [usize; 3],
}

/// La grille d'une région, au repos et déplacée.
struct Grid<'a> {
    region: &'a RegionDef,
    res: [usize; 3],
    rest: Vec<[f32; 3]>,
    moved: Vec<[f32; 3]>,
}

impl<'a> Grid<'a> {
    /// `plastic` et `elastic` sont vides pour une région dont rien n'a bougé.
    fn new(region: &'a RegionDef, plastic: &[Step3], elastic: &[[f32; 3]]) -> Self {
        let lattice = region.lattice();
        let res = lattice.res().map(usize::from);
        let mut rest = Vec::with_capacity(lattice.node_count());
        for z in 0..res[2] {
            for y in 0..res[1] {
                for x in 0..res[0] {
                    rest.push(lattice.node(x, y, z));
                }
            }
        }
        let moved = rest
            .iter()
            .enumerate()
            .map(|(node, at)| {
                let mut at = *at;
                if !plastic.is_empty() {
                    let d = plastic_displacement(region, plastic, node);
                    at = core::array::from_fn(|c| at[c] + d[c]);
                }
                if let Some(e) = elastic.get(node) {
                    at = core::array::from_fn(|c| at[c] + e[c]);
                }
                at
            })
            .collect();
        Self {
            region,
            res,
            rest,
            moved,
        }
    }

    /// De combien un nœud a bougé, en mètres.
    fn shift(&self, node: usize) -> f32 {
        distance(self.rest[node], self.moved[node])
    }

    fn edges(&self) -> impl Iterator<Item = Edge> + '_ {
        let res = self.res;
        let strides = [1, res[0], res[0] * res[1]];
        (0..self.rest.len()).flat_map(move |node| {
            let at = [
                node % res[0],
                node / res[0] % res[1],
                node / (res[0] * res[1]),
            ];
            (0..3)
                .filter(move |axis| at[*axis] + 1 < res[*axis])
                .map(move |axis| Edge {
                    a: node,
                    b: node + strides[axis],
                    axis,
                    at,
                })
        })
    }

    fn segment(&self, edge: Edge) -> DebugSegment {
        DebugSegment {
            a: self.moved[edge.a],
            b: self.moved[edge.b],
        }
    }

    fn lattice(&self, rank: u16, out: &mut Vec<RegionLines>) {
        let overlay = overlay::rank(overlay::DEFORM_LATTICE);
        let lines = |kind: u32, segments: Vec<DebugSegment>| RegionLines {
            region: rank,
            overlay,
            flags: deform_flags::of_region(rank) | kind,
            segments,
        };
        let half = self
            .region
            .lattice()
            .cell()
            .into_iter()
            .fold(f32::MAX, f32::min)
            * ANCHOR_MARK
            * 0.5;
        let mut anchored = Vec::new();
        for node in (0..self.rest.len()).filter(|node| self.region.anchored(*node)) {
            let at = self.moved[node];
            for axis in 0..3 {
                let (mut a, mut b) = (at, at);
                a[axis] -= half;
                b[axis] += half;
                anchored.push(DebugSegment { a, b });
            }
        }
        // Un pas du champ au moins : à la quantification près, un nœud qui n'a pas bougé n'a pas de trait.
        let least = self.region.law().step() * 0.999;
        let moved = (0..self.rest.len())
            .filter(|node| self.shift(*node) >= least)
            .map(|node| DebugSegment {
                a: self.rest[node],
                b: self.moved[node],
            })
            .collect::<Vec<_>>();
        let grid = self.edges().map(|edge| self.segment(edge)).collect();
        for (kind, segments) in [
            (deform_flags::ANCHORED, anchored),
            (deform_flags::MOVED, moved),
            (0, grid),
        ] {
            if !segments.is_empty() {
                out.push(lines(kind, segments));
            }
        }
    }

    fn heat(&self, rank: u16, out: &mut Vec<RegionLines>) {
        let law = self.region.law();
        let mut levels: [Vec<DebugSegment>; 8] = Default::default();
        for edge in self.edges() {
            let shift = self.shift(edge.a).max(self.shift(edge.b));
            let level = if shift < law.step() * 0.5 {
                0
            } else {
                level_of(shift / law.max_disp())
            };
            levels[level as usize].push(self.segment(edge));
        }
        push_levels(rank, overlay::rank(overlay::DEFORM_HEAT), levels, out);
    }

    fn strain(&self, rank: u16, torn: &[u8], out: &mut Vec<RegionLines>) {
        let overlay = overlay::rank(overlay::STRAIN);
        let cell = self.region.lattice().cell();
        let mut levels: [Vec<DebugSegment>; 8] = Default::default();
        let mut broken = Vec::new();
        for edge in self.edges() {
            if !torn.is_empty() && self.borders_torn(edge, torn) {
                broken.push(self.segment(edge));
                continue;
            }
            let rest = cell[edge.axis];
            let ratio = (distance(self.moved[edge.a], self.moved[edge.b]) - rest).abs() / rest;
            let level = if ratio < STRAIN_NOISE {
                0
            } else {
                level_of(ratio / STRAIN_FULL)
            };
            levels[level as usize].push(self.segment(edge));
        }
        if !broken.is_empty() {
            out.push(RegionLines {
                region: rank,
                overlay,
                flags: deform_flags::of_region(rank) | deform_flags::TORN,
                segments: broken,
            });
        }
        push_levels(rank, overlay, levels, out);
    }

    /// Une des cellules que l'arête borde — quatre au plus — est déchirée.
    fn borders_torn(&self, edge: Edge, torn: &[u8]) -> bool {
        let res = self.region.lattice().res();
        let [u, v] = match edge.axis {
            0 => [1, 2],
            1 => [0, 2],
            _ => [0, 1],
        };
        let around = |axis: usize| {
            let at = edge.at[axis];
            [at.checked_sub(1), (at + 1 < self.res[axis]).then_some(at)]
        };
        around(u).into_iter().flatten().any(|cu| {
            around(v).into_iter().flatten().any(|cv| {
                let mut cell = edge.at;
                cell[u] = cu;
                cell[v] = cv;
                is_torn(torn, cell_index(res, cell))
            })
        })
    }
}

/// Le niveau d'une part `ratio` de la borne : de 1 à 7, chaque niveau couvrant un septième ; 7 à la borne et au-delà.
fn level_of(ratio: f32) -> u32 {
    // La marge garde au niveau k une part qui vaut exactement k septièmes à l'arrondi près.
    let level = (ratio * TOP_LEVEL as f32 - 1.0e-3).ceil();
    (level.max(1.0) as u32).min(TOP_LEVEL)
}

fn push_levels(
    rank: u16,
    overlay: u32,
    levels: [Vec<DebugSegment>; 8],
    out: &mut Vec<RegionLines>,
) {
    for (level, segments) in levels.into_iter().enumerate().rev() {
        if !segments.is_empty() {
            out.push(RegionLines {
                region: rank,
                overlay,
                flags: deform_flags::of_region(rank) | level as u32,
                segments,
            });
        }
    }
}

fn distance(a: [f32; 3], b: [f32; 3]) -> f32 {
    (0..3).map(|c| (b[c] - a[c]).powi(2)).sum::<f32>().sqrt()
}
