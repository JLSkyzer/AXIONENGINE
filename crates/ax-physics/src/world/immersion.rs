//! L'immersion continue d'un corps dans les fluides du monde (§10.6, R-642, ADR-213 D1).
//!
//! Le volume d'un corps se partage en **cellules** : les huit octants de son emprise locale, `V_colliders / 8` chacun.
//! L'immersion d'une cellule est la part de son étendue verticale, à la pose du sous-pas, que couvre du fluide : un
//! segment vertical à son centre, dont on somme les recouvrements avec les boîtes de fluide (de toutes les sections) puis
//! avec la surface plate de la dimension. Aucune recherche d'une « surface » : une poche d'air se compte d'elle-même, et
//! une boîte à plat s'enfonce de sa densité relative, quelle qu'elle soit.
//!
//! La part d'une cellule que son segment passe **dans un solide** du monde, sous la plus haute eau que touche le corps,
//! compte comme immergée, avec la densité moyenne de l'eau qu'il touche : le corps n'y est pas, seule son emprise. La
//! compter sèche décentrerait la poussée d'un corps posé sur un fond inégal (leçon du 2026-10-06).

use super::FluidSection;
use crate::forces::FluidEnvironment;
use ax_math::{Quat, Vec3};
use rapier3d::prelude::{ColliderSet, Pose, RigidBody};
use std::collections::BTreeMap;

/// Nombre de cellules d'un corps sans flotteur : les octants de son emprise locale.
pub(super) const OCTANTS: usize = 8;

/// Demi-étendue verticale minimale d'une cellule, en blocs : un corps plat se juge sur ce segment autour de son centre.
const MIN_HALF_HEIGHT: f32 = 1.0e-4;

/// Une cellule d'un corps et ce que le fluide en couvre.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(super) struct Cell {
    /// Centre de la cellule, au repère local du monde physique.
    pub center: Vec3,
    /// Volume de la cellule, en m³.
    pub volume: f32,
    /// Part immergée de son étendue verticale, de 0 à 1.
    pub part: f32,
    /// `Σ ρ·longueur / étendue` : la masse volumique du fluide pondérée par la part qu'il couvre, en kg/m³. La poussée
    /// de la cellule vaut `−g · density_part · volume`.
    pub density_part: f32,
    /// Milieu de la partie immergée, où s'applique la poussée : sur la verticale du centre.
    pub buoyancy_point: Vec3,
}

impl Cell {
    /// Masse volumique moyenne du fluide sur la part immergée, 0 hors fluide.
    pub fn density(&self) -> f32 {
        if self.part > 0.0 {
            self.density_part / self.part
        } else {
            0.0
        }
    }
}

/// L'immersion d'un corps : ses huit cellules, et ce qu'elles disent ensemble.
#[derive(Debug, Clone, PartialEq)]
pub(super) struct Immersion {
    /// Part immergée du volume du corps, de 0 à 1 (`body.immersion`, `IN_FLUID`).
    pub fraction: f32,
    /// Étendue de l'emprise locale du corps, sur ses trois axes, en blocs : les faces de la traînée par défaut.
    pub size: Vec3,
    /// Les cellules, dans l'ordre des octants (bit 0 : x haut, bit 1 : y haut, bit 2 : z haut).
    pub cells: [Cell; OCTANTS],
    /// Demi-étendue verticale des cellules, en blocs : elle dépend de l'orientation du corps.
    pub half_height: f32,
    /// Le gradient de `half_height` selon une petite rotation du corps (axe-angle au repère du monde), nul si la
    /// demi-étendue est au plancher [`MIN_HALF_HEIGHT`] : le couple que la forme des cellules doit à leur orientation.
    pub half_height_gradient: Vec3,
}

/// Un recouvrement d'un segment vertical par un fluide : `[bas, haut]` et sa masse volumique.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Span {
    low: f32,
    high: f32,
    density: f32,
}

/// Mesure l'immersion d'un corps, placé à `pose`, dans les fluides donnés (ADR-213 D1). `None` si le corps n'a pas de
/// collider, pas de volume, ou si aucune de ses cellules ne touche un fluide.
///
/// `pose` est la pose du corps où juger : la sienne pour ce qu'il est, celle où il sera pendant le pas pour la force
/// qu'on y tiendra (`apply_aero_forces`). `in_solid` dit si un point du monde local est dans un solide fixe (les tuiles
/// du monde).
pub(super) fn sample_immersion(
    body: &RigidBody,
    pose: &Pose,
    colliders: &ColliderSet,
    sections: &BTreeMap<[i32; 3], FluidSection>,
    flat: &Option<FluidEnvironment>,
    origin_y: f64,
    in_solid: impl Fn(Vec3) -> bool,
) -> Option<Immersion> {
    // L'emprise locale : l'union des AABB des colliders dans le repère du corps.
    let mut lo = Vec3::splat(f32::INFINITY);
    let mut hi = Vec3::splat(f32::NEG_INFINITY);
    for collider in body
        .colliders()
        .iter()
        .filter_map(|handle| colliders.get(*handle))
    {
        let Some(local) = collider.position_wrt_parent() else {
            continue;
        };
        let aabb = collider.shape().compute_aabb(local);
        lo = lo.min(aabb.mins);
        hi = hi.max(aabb.maxs);
    }
    if !(lo.is_finite() && hi.is_finite() && lo.cmple(hi).all()) {
        return None;
    }
    let rotation: Quat = pose.rotation;
    let quarter = (hi - lo) * 0.25;
    // Demi-étendue verticale d'une cellule tournée : la projection de ses trois demi-axes sur la verticale.
    let axes = [rotation * Vec3::X, rotation * Vec3::Y, rotation * Vec3::Z];
    let quarters = [quarter.x, quarter.y, quarter.z];
    // Demi-étendue verticale d'une cellule tournée : la norme des projections verticales de ses trois demi-axes,
    // `√Σ(qᵢ·aᵢ·ŷ)²`. Exacte à plat et pour un corps couché sur une face ; lisse partout, contrairement à `Σ qᵢ·|aᵢ·ŷ|`,
    // dont le pli à plat faisait d'une caisse qui flotte un oscillateur entretenu (essais du 2026-12-17).
    let projected = axes
        .iter()
        .zip(quarters)
        .map(|(axis, quarter)| (axis.y * quarter) * (axis.y * quarter))
        .sum::<f32>()
        .sqrt();
    let half_height = projected.max(MIN_HALF_HEIGHT);
    // ∂(a·ŷ)/∂φ = (−a_z, 0, a_x) pour une petite rotation δφ du monde ; ∂h/∂φ = Σ qᵢ²·(aᵢ·ŷ)·∂(aᵢ·ŷ)/∂φ / h.
    let half_height_gradient = if projected > MIN_HALF_HEIGHT {
        axes.iter()
            .zip(quarters)
            .fold(Vec3::ZERO, |sum, (axis, quarter)| {
                sum + Vec3::new(-axis.z, 0.0, axis.x) * (quarter * quarter * axis.y)
            })
            / projected
    } else {
        Vec3::ZERO
    };
    let surface = flat.filter(|fluid| fluid.density > 0.0).map(|fluid| {
        (
            (f64::from(fluid.surface_y) - origin_y) as f32,
            fluid.density,
        )
    });

    let mut centers = [Vec3::ZERO; OCTANTS];
    let mut spans: [Vec<Span>; OCTANTS] = Default::default();
    let mut waterline = f32::NEG_INFINITY;
    let mut touched = false;
    for (octant, center) in centers.iter_mut().enumerate() {
        let local = lo
            + quarter
                * Vec3::new(
                    octant_side(octant, 0),
                    octant_side(octant, 1),
                    octant_side(octant, 2),
                );
        *center = pose.translation + rotation * local;
        let cell_spans = &mut spans[octant];
        fluid_spans(
            sections,
            surface,
            *center,
            center.y - half_height,
            center.y + half_height,
            cell_spans,
        );
        if let Some(top) = cell_spans.last().map(|span| span.high) {
            waterline = waterline.max(top);
            touched = true;
        }
    }
    if !touched {
        return None;
    }
    // Le volume des colliders, non celui de l'emprise, qui le dépasse (leçon du 2026-10-06). Calculé une fois le fluide
    // touché, pour qu'un corps hors de l'eau n'en paie rien.
    let volume: f32 = body
        .colliders()
        .iter()
        .filter_map(|handle| colliders.get(*handle))
        .map(rapier3d::prelude::Collider::volume)
        .sum();
    if !(volume > 0.0 && volume.is_finite()) {
        return None;
    }
    // La densité moyenne de l'eau que le corps touche, pour la part de ses cellules prise dans un solide.
    let (weighted, length) =
        spans
            .iter()
            .flatten()
            .fold((0.0f32, 0.0f32), |(weighted, length), span| {
                let extent = span.high - span.low;
                (weighted + span.density * extent, length + extent)
            });
    let mean_density = if length > 0.0 { weighted / length } else { 0.0 };
    let cell_volume = volume / OCTANTS as f32;
    let mut cells = [Cell {
        center: Vec3::ZERO,
        volume: cell_volume,
        part: 0.0,
        density_part: 0.0,
        buoyancy_point: Vec3::ZERO,
    }; OCTANTS];
    let mut submerged = 0.0f32;
    for octant in 0..OCTANTS {
        let center = centers[octant];
        let low = center.y - half_height;
        let high = (center.y + half_height).min(waterline);
        fill_solid_gaps(
            &mut spans[octant],
            center,
            low,
            high,
            mean_density,
            &in_solid,
        );
        let cell = &mut cells[octant];
        cell.center = center;
        cell.buoyancy_point = center;
        let extent = 2.0 * half_height;
        let mut covered = 0.0f32;
        let mut weighted = 0.0f32;
        let mut moment = 0.0f32;
        for span in &spans[octant] {
            let length = span.high - span.low;
            covered += length;
            weighted += span.density * length;
            moment += span.density * length * (0.5 * (span.low + span.high));
        }
        if covered > 0.0 && weighted > 0.0 {
            cell.part = (covered / extent).min(1.0);
            cell.density_part = weighted / extent;
            cell.buoyancy_point = Vec3::new(center.x, moment / weighted, center.z);
        }
        submerged += cell.part;
    }
    Some(Immersion {
        fraction: (submerged / OCTANTS as f32).min(1.0),
        size: hi - lo,
        cells,
        half_height,
        half_height_gradient,
    })
}

/// Côté d'un octant sur un axe, en quarts d'emprise depuis le coin bas : 1 pour la moitié basse, 3 pour la haute.
fn octant_side(octant: usize, axis: usize) -> f32 {
    if octant & (1 << axis) == 0 {
        1.0
    } else {
        3.0
    }
}

/// Les recouvrements du segment vertical `[low, high]` à la verticale de `at` par les fluides, triés et disjoints.
///
/// Les boîtes des sections priment ; la surface plate de la dimension (`surface` : altitude locale et masse volumique)
/// couvre ce qu'elles laissent sous elle. Deux boîtes qui se touchent sur la verticale du point (bornes incluses) ne se
/// comptent qu'une fois : la première dans l'ordre des sections, puis des boîtes.
fn fluid_spans(
    sections: &BTreeMap<[i32; 3], FluidSection>,
    surface: Option<(f32, f32)>,
    at: Vec3,
    low: f32,
    high: f32,
    out: &mut Vec<Span>,
) {
    out.clear();
    let mut found = Vec::new();
    for section in sections.values() {
        if at.x < section.min.x
            || at.x > section.max.x
            || at.z < section.min.z
            || at.z > section.max.z
            || high < section.min.y
            || low > section.max.y
        {
            continue;
        }
        for volume in &section.volumes {
            if volume.density.is_nan()
                || volume.density <= 0.0
                || at.x < volume.min.x
                || at.x > volume.max.x
                || at.z < volume.min.z
                || at.z > volume.max.z
            {
                continue;
            }
            let span_low = volume.min.y.max(low);
            let span_high = volume.max.y.min(high);
            if span_high > span_low {
                found.push(Span {
                    low: span_low,
                    high: span_high,
                    density: volume.density,
                });
            }
        }
    }
    // Tri stable par le bas : l'ordre des sections et des boîtes départage les égaux.
    found.sort_by(|a, b| a.low.total_cmp(&b.low));
    let mut cursor = f32::NEG_INFINITY;
    for span in found {
        let span_low = span.low.max(cursor);
        if span.high > span_low {
            out.push(Span {
                low: span_low,
                ..span
            });
            cursor = span.high;
        }
    }
    if let Some((surface_y, density)) = surface {
        let top = high.min(surface_y);
        if top > low {
            fill_gaps(out, low, top, |_| true, density);
        }
    }
}

/// Ajoute à `spans` (triés, disjoints) les trous de `[low, high]` qu'ils laissent et qu'`accept` reçoit (par leur
/// milieu), à la masse volumique donnée. Le résultat reste trié.
fn fill_gaps(
    spans: &mut Vec<Span>,
    low: f32,
    high: f32,
    accept: impl Fn(f32) -> bool,
    density: f32,
) {
    if density.is_nan() || density <= 0.0 {
        return;
    }
    let mut gaps = Vec::new();
    let mut cursor = low;
    for span in spans.iter() {
        if span.low > cursor && cursor < high {
            gaps.push((cursor, span.low.min(high)));
        }
        cursor = cursor.max(span.high);
    }
    if cursor < high {
        gaps.push((cursor, high));
    }
    let before = spans.len();
    for (gap_low, gap_high) in gaps {
        if accept(0.5 * (gap_low + gap_high)) {
            spans.push(Span {
                low: gap_low,
                high: gap_high,
                density,
            });
        }
    }
    if spans.len() != before {
        spans.sort_by(|a, b| a.low.total_cmp(&b.low));
    }
}

/// La part du segment d'une cellule prise dans un solide sous la plus haute eau du corps compte comme immergée.
fn fill_solid_gaps(
    spans: &mut Vec<Span>,
    center: Vec3,
    low: f32,
    high: f32,
    density: f32,
    in_solid: &impl Fn(Vec3) -> bool,
) {
    if high <= low {
        return;
    }
    fill_gaps(
        spans,
        low,
        high,
        |y| in_solid(Vec3::new(center.x, y, center.z)),
        density,
    );
}
