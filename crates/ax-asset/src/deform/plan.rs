//! Le plan des régions d'un groupe de sommets : OBB, résolution, pavage des grandes pièces (ADR-234 D2 et D3).

use super::frame::{add, dot, quaternion_of_axes, scale, snapped_axes, sub, Vec3};
use super::refine::Cell;
use crate::import::{DeclaredMode, DeclaredRegion};
use crate::options::DeformOptions;
use ax_model::dm::integrity::{region_flags, LATTICE_MAX_RES, LATTICE_MIN_RES};
use std::collections::BTreeMap;

/// Un sommet d'une pièce, dans l'espace de sa part.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Point {
    /// Rang du sommet dans l'asset.
    pub vertex: u32,
    /// Position, dans l'espace de la part.
    pub p: Vec3,
    /// Le sommet est rigide : un node sous `no_deform` le porte.
    pub rigid: bool,
}

/// Les sommets d'une part qu'une même région déclarée couvre, ou que l'automatique couvre ensemble.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Group {
    /// La part.
    pub part: usize,
    /// Le node qui déclare la région, ou `None` pour le reste de la part.
    pub declaring_node: Option<usize>,
    /// La région déclarée.
    pub declared: Option<DeclaredRegion>,
    /// Nom de base de ses régions.
    pub name: String,
    /// Ses sommets.
    pub points: Vec<Point>,
}

impl Group {
    /// Aucun de ses sommets ne se déforme : rien à lattice.
    pub(crate) fn all_rigid(&self) -> bool {
        self.points.iter().all(|point| point.rigid)
    }
}

/// Une région prévue, avant qu'on lui donne son rang.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Planned {
    /// Rang de son groupe.
    pub group: usize,
    /// Coordonnées de la tuile dans la grille du groupe ; nulles hors pavage.
    pub tile: [u32; 3],
    /// Nombre de tuiles du groupe par axe.
    pub grid: [u32; 3],
    /// Axes pavés.
    pub tiled: [bool; 3],
    /// Axes de l'OBB, en colonnes de sa rotation.
    pub axes: [Vec3; 3],
    /// Centre de l'OBB.
    pub center: Vec3,
    /// Demi-dimensions.
    pub half: Vec3,
    /// Résolution.
    pub res: [u8; 3],
    /// Drapeaux de région.
    pub flags: u8,
    /// Épaisseur, en mètres.
    pub thickness: f32,
    /// Quaternion de l'OBB.
    pub rotation: [f32; 4],
    /// Rangs, dans les sommets du groupe, de ceux que la région porte.
    pub members: Vec<usize>,
}

impl Planned {
    /// Nombre de nœuds du lattice.
    pub(crate) fn node_count(&self) -> usize {
        self.res.iter().map(|r| usize::from(*r)).product()
    }
}

/// Le plan d'un groupe.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct GroupPlan {
    /// Ses régions, dans l'ordre des tuiles.
    pub regions: Vec<Planned>,
    /// La grille de tuiles ne couvre-t-elle pas l'OBB entière ? (Un pavage.)
    pub tiled: bool,
}

impl GroupPlan {
    /// La cellule de ses lattices : toutes ses tuiles ont la même, à la grille globale près.
    pub(crate) fn cell(&self) -> Cell {
        let region = &self.regions[0];
        Cell {
            axes: region.axes,
            size: [0, 1, 2]
                .map(|axis| 2.0 * region.half[axis] / f64::from(region.res[axis].max(2) - 1)),
        }
    }

    /// Le rang de la tuile qui tient un point, comme la compilation y range un sommet : sur un bord commun, la suivante.
    pub(crate) fn tile_of(&self, p: Vec3) -> usize {
        // Les tuiles vont dans l'ordre de leurs coordonnées : la dernière qui commence avant le point sur chaque axe pavé.
        self.regions
            .iter()
            .rposition(|region| {
                (0..3).all(|axis| {
                    !region.tiled[axis] || p[axis] >= region.center[axis] - region.half[axis]
                })
            })
            .unwrap_or(0)
    }
}

/// Le plus petit pas d'une grille de pavage : 2⁻¹⁰ m.
const GRID_QUANTUM: f64 = 1.0 / 1024.0;

/// Une pièce est mince quand sa plus petite dimension ne vaut pas 15 % de la suivante (5.21).
const THIN_RATIO: f64 = 0.15;

/// Épaisseur minimale d'une coque, en mètres.
const MIN_SHELL_THICKNESS: f64 = 0.001;

/// Maille minimale d'un lattice par défaut, en mètres (5.21).
const MIN_AUTO_CELL: f64 = 0.10;

fn round_half_up(value: f64) -> f64 {
    (value + 0.5).floor()
}

/// La covariance des sommets d'un groupe, divisée par leur nombre.
fn covariance(points: &[Point]) -> [[f64; 3]; 3] {
    let n = points.len() as f64;
    let mut mean = [0.0; 3];
    for point in points {
        mean = add(mean, point.p);
    }
    mean = scale(mean, 1.0 / n);
    let mut cov = [[0.0; 3]; 3];
    for point in points {
        let d = sub(point.p, mean);
        for (row, cov_row) in cov.iter_mut().enumerate() {
            for (column, cell) in cov_row.iter_mut().enumerate() {
                *cell += d[row] * d[column];
            }
        }
    }
    for row in &mut cov {
        for cell in row {
            *cell /= n;
        }
    }
    cov
}

/// Les bornes des sommets sur chaque axe.
fn extents(points: &[Point], axes: &[Vec3; 3]) -> [(f64, f64); 3] {
    let mut out = [(f64::INFINITY, f64::NEG_INFINITY); 3];
    for point in points {
        for (axis, bounds) in axes.iter().zip(out.iter_mut()) {
            let value = dot(point.p, *axis);
            bounds.0 = bounds.0.min(value);
            bounds.1 = bounds.1.max(value);
        }
    }
    out
}

const IDENTITY_AXES: [Vec3; 3] = [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]];

/// Plan d'un groupe à la maille `scale × maille cible`.
///
/// `scale` vaut 1 d'abord ; la compilation le grandit (D8) quand les régions sont trop nombreuses.
pub(crate) fn plan_group(
    group_rank: usize,
    group: &Group,
    options: &DeformOptions,
    cell_scale: f64,
) -> GroupPlan {
    let declared = group.declared.as_ref();
    let frame = snapped_axes(covariance(&group.points));
    let bounds = extents(&group.points, &frame);
    let mut dims = [
        bounds[0].1 - bounds[0].0,
        bounds[1].1 - bounds[1].0,
        bounds[2].1 - bounds[2].0,
    ];
    dims.sort_by(f64::total_cmp);
    let shell = match declared.and_then(|d| d.mode) {
        Some(DeclaredMode::Shell) => true,
        Some(DeclaredMode::Volume) => false,
        None => dims[1] > 0.0 && dims[0] <= THIN_RATIO * dims[1],
    };
    let thickness = declared
        .and_then(|d| d.thickness)
        .filter(|t| t.is_finite() && *t > 0.0)
        .unwrap_or_else(|| {
            if shell {
                dims[0].max(MIN_SHELL_THICKNESS) as f32
            } else {
                options.sheet_thickness
            }
        });
    let cell = options.target_cell_size.map_or_else(
        || (4.0 * f64::from(thickness)).max(MIN_AUTO_CELL),
        f64::from,
    ) * cell_scale;
    let caps: [i64; 3] = options
        .max_resolution
        .map(|r| i64::from(r).clamp(i64::from(LATTICE_MIN_RES), i64::from(LATTICE_MAX_RES)));
    let flags = if shell {
        region_flags::SHELL
    } else {
        region_flags::VOLUME
    } | if declared.is_some_and(|d| d.allow_tear) {
        region_flags::ALLOW_TEAR
    } else {
        0
    };

    let all_members: Vec<usize> = (0..group.points.len()).collect();
    let needs = |bounds: &[(f64, f64); 3]| -> [i64; 3] {
        let mut out = [2i64; 3];
        for axis in 0..3 {
            let length = bounds[axis].1 - bounds[axis].0;
            out[axis] = (round_half_up(length / cell) as i64).max(i64::from(LATTICE_MIN_RES));
        }
        out
    };

    // Une résolution déclarée borne la pièce : jamais de pavage.
    if let Some(resolution) = declared.and_then(|d| d.resolution) {
        let res = resolution.map(|r| r.clamp(LATTICE_MIN_RES, LATTICE_MAX_RES));
        return GroupPlan {
            regions: vec![single(
                group_rank,
                &frame,
                &bounds,
                res,
                flags,
                thickness,
                all_members,
            )],
            tiled: false,
        };
    }

    let wanted = needs(&bounds);
    if (0..3).all(|axis| wanted[axis] <= caps[axis]) {
        let res = [0, 1, 2].map(|axis| wanted[axis] as u8);
        return GroupPlan {
            regions: vec![single(
                group_rank,
                &frame,
                &bounds,
                res,
                flags,
                thickness,
                all_members,
            )],
            tiled: false,
        };
    }

    // Le pavage : dans le repère de la part, sur une grille globale, pour que les coutures soient exactes (D3).
    let bounds = extents(&group.points, &IDENTITY_AXES);
    let wanted = needs(&bounds);
    let step = ((cell / GRID_QUANTUM).round().max(1.0)) * GRID_QUANTUM;
    let mut axis_plan: Vec<AxisPlan> = Vec::with_capacity(3);
    for axis in 0..3 {
        let (lo, hi) = bounds[axis];
        if wanted[axis] <= caps[axis] {
            axis_plan.push(AxisPlan::Tight {
                lo,
                hi,
                res: wanted[axis] as u8,
            });
        } else {
            let first = (lo / step).floor() as i64;
            let last = ((hi / step).ceil() as i64).max(first + 1);
            let cells = last - first;
            let per_tile = caps[axis] - 1;
            let tiles = (cells + per_tile - 1) / per_tile;
            let ranges: Vec<(i64, i64)> = (0..tiles)
                .map(|k| (first + cells * k / tiles, first + cells * (k + 1) / tiles))
                .collect();
            axis_plan.push(AxisPlan::Tiled { ranges });
        }
    }

    // Toutes les tuiles de la grille existent, même sans sommet : une région est un volume de champ, pas un ensemble de
    // sommets — un impact tombe où la coque est creuse —, et c'est ce qui garantit qu'aucune fente ne sépare deux tuiles.
    let mut by_tile: BTreeMap<[u32; 3], Vec<usize>> = BTreeMap::new();
    let counts = [0, 1, 2].map(|axis| match &axis_plan[axis] {
        AxisPlan::Tiled { ranges } => ranges.len() as u32,
        AxisPlan::Tight { .. } => 1,
    });
    for x in 0..counts[0] {
        for y in 0..counts[1] {
            for z in 0..counts[2] {
                by_tile.insert([x, y, z], Vec::new());
            }
        }
    }
    // Chaque sommet va à la tuile de sa cellule.
    for (rank, point) in group.points.iter().enumerate() {
        let mut tile = [0u32; 3];
        for axis in 0..3 {
            if let AxisPlan::Tiled { ranges } = &axis_plan[axis] {
                let cell_index = (point.p[axis] / step).floor() as i64;
                let k = ranges.partition_point(|(start, _)| *start <= cell_index);
                tile[axis] = k.saturating_sub(1) as u32;
            }
        }
        by_tile.entry(tile).or_default().push(rank);
    }
    let grid = [0, 1, 2].map(|axis| match &axis_plan[axis] {
        AxisPlan::Tiled { ranges } => ranges.len() as u32,
        AxisPlan::Tight { .. } => 1,
    });
    let tiled_axes = [0, 1, 2].map(|axis| matches!(axis_plan[axis], AxisPlan::Tiled { .. }));

    let regions = by_tile
        .into_iter()
        .map(|(tile, members)| {
            let mut center = [0.0; 3];
            let mut half = [0.0; 3];
            let mut res = [0u8; 3];
            for axis in 0..3 {
                match &axis_plan[axis] {
                    AxisPlan::Tight { lo, hi, res: r } => {
                        center[axis] = (lo + hi) * 0.5;
                        half[axis] = ((hi - lo) * 0.5).max(MIN_HALF);
                        res[axis] = *r;
                    }
                    AxisPlan::Tiled { ranges } => {
                        let (start, end) = ranges[tile[axis] as usize];
                        let lo = start as f64 * step;
                        let hi = end as f64 * step;
                        center[axis] = (lo + hi) * 0.5;
                        half[axis] = (hi - lo) * 0.5;
                        res[axis] = (end - start + 1) as u8;
                    }
                }
            }
            Planned {
                group: group_rank,
                tile,
                grid,
                tiled: tiled_axes,
                axes: IDENTITY_AXES,
                center,
                half,
                res,
                flags: flags | region_flags::TILED,
                thickness,
                rotation: [0.0, 0.0, 0.0, 1.0],
                members,
            }
        })
        .collect();
    GroupPlan {
        regions,
        tiled: true,
    }
}

/// Une demi-dimension minimale, en mètres : un plan exact n'est pas un volume.
const MIN_HALF: f64 = 5e-4;

/// Ce que le plan d'un axe décide.
enum AxisPlan {
    /// L'axe tient dans un lattice : les bornes des sommets, telles quelles.
    Tight { lo: f64, hi: f64, res: u8 },
    /// L'axe est pavé : les plages de cellules de la grille globale, une par tuile.
    Tiled { ranges: Vec<(i64, i64)> },
}

/// Une région unique, sur l'OBB des sommets dans le repère `axes`.
fn single(
    group: usize,
    axes: &[Vec3; 3],
    bounds: &[(f64, f64); 3],
    res: [u8; 3],
    flags: u8,
    thickness: f32,
    members: Vec<usize>,
) -> Planned {
    let mut center = [0.0; 3];
    let mut half = [0.0; 3];
    for axis in 0..3 {
        let (lo, hi) = bounds[axis];
        half[axis] = ((hi - lo) * 0.5).max(MIN_HALF);
        center = add(center, scale(axes[axis], (lo + hi) * 0.5));
    }
    Planned {
        group,
        tile: [0; 3],
        grid: [1; 3],
        tiled: [false; 3],
        axes: *axes,
        center,
        half,
        res,
        flags,
        thickness,
        rotation: quaternion_of_axes(*axes),
        members,
    }
}
