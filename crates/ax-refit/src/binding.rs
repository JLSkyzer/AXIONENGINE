//! Un collider dans le repère de ses régions : ce qui le découpe, ce qui le déplace, et de combien il est en retard.

use crate::carve::{carve, Solid};
use crate::rest::RestCollider;
use ax_deform::surface::{distance2, plastic_displacement, Anchorage};
use ax_deform::{DeformDefinition, RegionDef};
use ax_det::{Lattice, Step3};
use ax_math::{DMat3, DVec3, Quat, Vec3};
use ax_physics::{BodyError, CompoundPart, RefitShape, Shape};

/// Convexes d'un collider au plus : le plafond d'un composé (R-970).
const MAX_PIECES: usize = 64;

/// Une découpe suit le champ au quart du seuil de refit : la forme fraîche n'est pas elle-même en retard (D1).
const TOLERANCE: f32 = 0.25;

/// Deux grilles dont les axes s'écartent de moins que cela partagent leurs plans.
const PARALLEL: f64 = 1.0e-4;

/// Un collider lié aux régions de sa part.
#[derive(Debug)]
pub(crate) struct Binding {
    solids: Vec<Solid>,
    /// Les formes filles `NO_REFIT` d'un composé.
    kept: Vec<CompoundPart>,
    /// Du repère de découpe à la part : une rotation.
    to_part: DMat3,
    /// Du repère de découpe au collider, et l'origine.
    to_collider: DMat3,
    origin: DVec3,
    /// D'un déplacement de la part au collider.
    push: ax_math::Mat3,
    /// Les régions qui le touchent.
    regions: Vec<u16>,
    /// Les nœuds dont il dépend : `(région, nœud)`.
    nodes: Vec<(u16, u16)>,
}

/// Les axes d'une grille, unitaires, en colonnes.
fn frame(lattice: &Lattice) -> DMat3 {
    let axis = |a: usize| {
        Vec3::from_array(lattice.axes()[a])
            .as_dvec3()
            .normalize_or_zero()
    };
    DMat3::from_cols(axis(0), axis(1), axis(2))
}

/// Les positions des nœuds d'une grille, dans son ordre.
fn node_positions(lattice: &Lattice) -> impl Iterator<Item = Vec3> + '_ {
    let [nx, ny, nz] = lattice.res().map(usize::from);
    let [a, b, c] = lattice.axes().map(Vec3::from_array);
    let origin = Vec3::from_array(lattice.origin());
    (0..nx * ny * nz).map(move |node| {
        let (x, y, z) = (node % nx, node / nx % ny, node / (nx * ny));
        origin + a * x as f32 + b * y as f32 + c * z as f32
    })
}

/// La région d'une part la plus proche d'un point, la première à égalité : celle qu'un sommet suivrait.
fn nearest(definition: &DeformDefinition, among: &[u16], point: [f32; 3]) -> u16 {
    let mut best = (f32::INFINITY, among[0]);
    for rank in among {
        let far = distance2(definition.regions()[usize::from(*rank)].lattice(), point);
        if far < best.0 {
            best = (far, *rank);
            if far == 0.0 {
                break;
            }
        }
    }
    best.1
}

impl Binding {
    /// Lie un collider aux régions de sa part. `None` s'il ne se refait pas : sans part ni région, `NO_REFIT`, ou une forme
    /// sans volume.
    pub fn new(rest: &RestCollider, definition: &DeformDefinition) -> Option<Self> {
        let part = rest.part.as_ref().filter(|_| rest.refittable)?;
        let of_part: Vec<u16> = (0u16..)
            .zip(definition.regions())
            .filter(|(rank, region)| match &part.regions {
                Some(own) => own.contains(rank),
                None => region.part() == part.index,
            })
            .map(|(rank, _)| rank)
            .collect();
        let mut kept = Vec::new();
        let clouds = clouds(rest, &mut kept)?;

        // Du collider à la part.
        let back = part.rotation.inverse();
        let turn = back * rest.collider.rotation;
        let shift = back * (rest.collider.translation - part.translation);
        let in_part = |p: Vec3| turn * p + shift;
        let centre = {
            let all = clouds.iter().flatten().map(|p| in_part(*p));
            let (low, high) = all.fold((Vec3::INFINITY, Vec3::NEG_INFINITY), |(low, high), p| {
                (low.min(p), high.max(p))
            });
            (low + high) * 0.5
        };
        if of_part.is_empty() || !centre.is_finite() {
            return None;
        }
        // Le repère de découpe est celui de la région qui couvre son milieu.
        let lead = nearest(definition, &of_part, centre.to_array());
        let to_part = frame(definition.regions()[usize::from(lead)].lattice());
        let from_part = to_part.transpose();

        let mut cuts: [Vec<f64>; 3] = Default::default();
        for rank in &of_part {
            let lattice = definition.regions()[usize::from(*rank)].lattice();
            let turned = from_part * frame(lattice);
            if !turned.abs_diff_eq(DMat3::IDENTITY, PARALLEL) {
                continue;
            }
            let origin = (from_part * Vec3::from_array(lattice.origin()).as_dvec3()).to_array();
            for axis in 0..3 {
                let cell = f64::from(lattice.cell()[axis]);
                cuts[axis]
                    .extend((0..lattice.res()[axis]).map(|i| origin[axis] + cell * f64::from(i)));
            }
        }
        let solids: Vec<Solid> = clouds
            .iter()
            .map(|cloud| {
                let cloud: Vec<Vec3> = cloud
                    .iter()
                    .map(|p| (from_part * in_part(*p).as_dvec3()).as_vec3())
                    .collect();
                Solid::new(&cloud, &cuts)
            })
            .collect::<Option<_>>()?;

        let outward = turn.inverse();
        let mut binding = Self {
            solids,
            kept,
            to_part,
            to_collider: ax_math::Mat3::from_quat(outward).as_dmat3() * to_part,
            origin: (outward * -shift).as_dvec3(),
            push: ax_math::Mat3::from_quat(outward),
            regions: Vec::new(),
            nodes: Vec::new(),
        };
        binding.find_nodes(definition, &of_part);
        Some(binding)
    }

    /// Retient les régions et les nœuds dont le collider dépend : ceux des cellules où ses plans se croisent, et ceux que sa
    /// boîte contient.
    fn find_nodes(&mut self, definition: &DeformDefinition, of_part: &[u16]) {
        let mut used: Vec<Vec<bool>> = of_part
            .iter()
            .map(|rank| {
                vec![
                    false;
                    definition.regions()[usize::from(*rank)]
                        .lattice()
                        .node_count()
                ]
            })
            .collect();
        for solid in &self.solids {
            let [xs, ys, zs] = solid.planes();
            for z in zs {
                for y in ys {
                    for x in xs {
                        let point = (self.to_part * DVec3::new(*x, *y, *z)).as_vec3().to_array();
                        let rank = nearest(definition, of_part, point);
                        let slot = of_part.iter().position(|r| *r == rank).expect("région");
                        let lattice = definition.regions()[usize::from(rank)].lattice();
                        let anchorage = Anchorage::find(lattice, point);
                        for (node, weight) in anchorage.nodes.iter().zip(anchorage.weights) {
                            used[slot][usize::from(*node)] |= weight > 0.0;
                        }
                    }
                }
            }
            for (slot, rank) in of_part.iter().enumerate() {
                let lattice = definition.regions()[usize::from(*rank)].lattice();
                for (node, at) in node_positions(lattice).enumerate() {
                    let at = (self.to_part.transpose() * at.as_dvec3()).to_array();
                    used[slot][node] |= [xs, ys, zs]
                        .iter()
                        .zip(at)
                        .all(|(planes, at)| planes[0] <= at && at <= planes[planes.len() - 1]);
                }
            }
        }
        for (slot, rank) in of_part.iter().enumerate() {
            let before = self.nodes.len();
            self.nodes.extend(
                (0u16..)
                    .zip(&used[slot])
                    .filter(|(_, used)| **used)
                    .map(|(node, _)| (*rank, node)),
            );
            if self.nodes.len() > before {
                self.regions.push(*rank);
            }
        }
    }

    /// Le pas de chaque nœud dont il dépend ; nul pour une région sans champ.
    pub fn read(&self, plastic: &[Vec<Step3>], out: &mut Vec<Step3>) {
        out.clear();
        out.extend(self.nodes.iter().map(|(region, node)| {
            plastic
                .get(usize::from(*region))
                .and_then(|steps| steps.get(usize::from(*node)))
                .copied()
                .unwrap_or([0; 3])
        }));
    }

    /// De combien le champ a bougé entre deux lectures de [`Self::read`], au nœud qui a le plus bougé, en blocs ; `then` vide
    /// vaut un champ nul. Entre deux nœuds, un point a bougé d'au plus cela.
    pub fn lag(&self, definition: &DeformDefinition, then: &[Step3], now: &[Step3]) -> f32 {
        let mut worst = 0.0f32;
        for (rank, (region, _)) in self.nodes.iter().enumerate() {
            let (old, new) = (then.get(rank).copied().unwrap_or([0; 3]), now[rank]);
            if old == new {
                continue;
            }
            let region = &definition.regions()[usize::from(*region)];
            let at = |step: Step3| Vec3::from_array(plastic_displacement(region, &[step], 0));
            worst = worst.max((at(new) - at(old)).length_squared());
        }
        worst.sqrt()
    }

    /// Le collider taillé et déplacé par le champ, dans son repère.
    ///
    /// # Errors
    ///
    /// Un morceau sans volume (R-1271).
    pub fn shape(
        &self,
        definition: &DeformDefinition,
        plastic: &[Vec<Step3>],
        threshold: f32,
    ) -> Result<RefitShape, BodyError> {
        let regions = definition.regions();
        let field = |at: DVec3| {
            let point = (self.to_part * at).as_vec3().to_array();
            let rank = match self.regions.as_slice() {
                [only] => *only,
                several => nearest(definition, several, point),
            };
            let region: &RegionDef = &regions[usize::from(rank)];
            let steps = plastic
                .get(usize::from(rank))
                .map_or(&[][..], Vec::as_slice);
            if steps.is_empty() {
                return Vec3::ZERO;
            }
            Vec3::from_array(Anchorage::find(region.lattice(), point).plastic(region, steps))
        };
        let place = |at: DVec3, moved: Vec3| {
            (self.origin + self.to_collider * at).as_vec3() + self.push * moved
        };
        let hulls = carve(
            &self.solids,
            field,
            place,
            threshold * TOLERANCE,
            MAX_PIECES - self.kept.len(),
        );
        if hulls.is_empty() {
            return Err(BodyError::DegenerateConvexHull);
        }
        RefitShape::carved(&hulls, &self.kept)
    }
}

/// Cosinus de 0° à 90° par pas de 15°, écrits et non calculés : ceux de la bibliothèque C diffèrent d'une machine à l'autre.
const COS_15: [f64; 7] = [
    1.0,
    0.965_925_826_289_068_3,
    0.866_025_403_784_438_6,
    core::f64::consts::FRAC_1_SQRT_2,
    0.5,
    0.258_819_045_102_520_76,
    0.0,
];

/// Cosinus de `15° × step`.
fn cos15(step: i32) -> f32 {
    let step = step.rem_euclid(24);
    let folded = if step > 12 { 24 - step } else { step };
    let value = if folded > 6 {
        -COS_15[(12 - folded) as usize]
    } else {
        COS_15[folded as usize]
    };
    value as f32
}

fn sin15(step: i32) -> f32 {
    cos15(step - 6)
}

/// Ajoute un cercle horizontal d'un point tous les `15° × every`.
fn ring(out: &mut Vec<Vec3>, height: f32, radius: f32, every: usize) {
    out.extend(
        (0..24)
            .step_by(every)
            .map(|step| Vec3::new(radius * cos15(step), height, radius * sin15(step))),
    );
}

/// Les sommets d'une forme convexe ; un nuage inscrit pour une forme courbe (R-970). `None` pour les autres.
fn cloud(shape: &Shape) -> Option<Vec<Vec3>> {
    let mut out = Vec::new();
    match shape {
        Shape::Cuboid { half_extents } => {
            let half = Vec3::from_array(*half_extents);
            out.extend((0..8).map(|corner| {
                let side = |bit: i32| if corner & bit == 0 { -1.0 } else { 1.0 };
                half * Vec3::new(side(1), side(2), side(4))
            }));
        }
        Shape::Ball { radius } => dome_pair(&mut out, 0.0, *radius),
        Shape::Capsule {
            half_height,
            radius,
        } => dome_pair(&mut out, *half_height, *radius),
        Shape::Cylinder {
            half_height,
            radius,
        } => {
            ring(&mut out, -half_height, *radius, 1);
            ring(&mut out, *half_height, *radius, 1);
        }
        Shape::Cone {
            half_height,
            radius,
        } => {
            ring(&mut out, -half_height, *radius, 1);
            out.push(Vec3::new(0.0, *half_height, 0.0));
        }
        Shape::ConvexHull { points } => out.extend(points.iter().map(|p| Vec3::from_array(*p))),
        Shape::Compound { .. } | Shape::Heightfield { .. } => return None,
    }
    Some(out)
}

/// Deux demi-sphères écartées de `half_height` de part et d'autre du centre.
fn dome_pair(out: &mut Vec<Vec3>, half_height: f32, radius: f32) {
    for side in [-1.0, 1.0] {
        for latitude in [0, 2, 4] {
            let height = side * (half_height + radius * sin15(latitude));
            ring(
                out,
                height,
                radius * cos15(latitude),
                1 + latitude as usize / 2,
            );
        }
        out.push(Vec3::new(0.0, side * (half_height + radius), 0.0));
    }
}

/// Le nuage de chaque convexe d'un collider, dans son repère ; `kept` reçoit les filles qui ne se refont pas.
fn clouds(rest: &RestCollider, kept: &mut Vec<CompoundPart>) -> Option<Vec<Vec<Vec3>>> {
    let Shape::Compound { parts } = &rest.collider.shape else {
        return Some(vec![cloud(&rest.collider.shape)?]);
    };
    let mut out = Vec::with_capacity(parts.len());
    for (rank, part) in parts.iter().enumerate() {
        match cloud(&part.shape).filter(|_| !rest.kept_children.contains(&rank)) {
            Some(points) => {
                let turn: Quat = part.rotation;
                out.push(
                    points
                        .iter()
                        .map(|p| part.translation + turn * *p)
                        .collect(),
                );
            }
            None => kept.push(part.clone()),
        }
    }
    (!out.is_empty()).then_some(out)
}
