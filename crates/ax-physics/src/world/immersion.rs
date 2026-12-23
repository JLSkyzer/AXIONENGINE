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
//!
//! Un corps qui a des **flotteurs** (ADR-213 D2, le bloc `water` d'une definition) perd ses octants : ses cellules sont
//! ses flotteurs, des boîtes posées dans son repère, chacune de son volume. La même mesure s'y applique, avec la
//! demi-étendue verticale de chaque boîte tournée.

use super::{BodyFloat, FluidSection};
use crate::forces::FluidEnvironment;
use ax_math::{Quat, Vec3};
use rapier3d::prelude::{ColliderSet, Pose, RigidBody};
use std::collections::BTreeMap;

/// Nombre de cellules d'un corps sans flotteur : les octants de son emprise locale.
pub(super) const OCTANTS: usize = 8;

/// Demi-étendue verticale minimale d'une cellule, en blocs : un corps plat se juge sur ce segment autour de son centre.
const MIN_HALF_HEIGHT: f32 = 1.0e-4;

/// La raideur que le pas résout, `κ = ω_c²·dt²` d'une cellule (voir [`sample_immersion`]). À 2, un corps entier a
/// `ω·dt ≤ 1` : la limite du domaine où le balayage de T-378 résolvait déjà le tirant, qui ne change donc pas. Essayé au
/// natif le 2026-12-23 sur 120 cas (4 tailles, 5 densités, 2 pas, 1, 4 et 16 itérations) : repos à 2, 1,5, 1 et 0,7 ; à 3,
/// un cas (une plaque de 0,5 × 0,2 × 0,5 m à 20 kg/m³, 1/30 s) saute encore à 0,34 m/s ; à 4 tous reposent. Le seuil
/// n'est pas net : 2 garde une marge, et c'est le bord de l'ancien domaine. Un choix de modèle, non une mesure de coût.
const SOFT_STIFFNESS: f32 = 2.0;

/// La longueur que le pas résout : `g·dt²/κ`, en blocs. Un tirant plus court ne se tient pas à un pas ; la surface prend
/// cette épaisseur (voir [`sample_immersion`]). 0 sans pesanteur.
pub(super) fn soft_resolution(gravity: Vec3, dt: f32) -> f32 {
    gravity.length() * dt * dt / SOFT_STIFFNESS
}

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
    /// Demi-étendue verticale de la cellule, en blocs : elle dépend de l'orientation du corps.
    pub half_height: f32,
    /// Le gradient de `half_height` selon une petite rotation du corps (axe-angle au repère du monde), nul si la
    /// demi-étendue est au plancher [`MIN_HALF_HEIGHT`] : le couple que la forme de la cellule doit à son orientation.
    pub half_height_gradient: Vec3,
    /// Sa part du volume des cellules du corps, de 0 à 1 : un huitième pour un octant, le volume du flotteur sur celui de
    /// tous les flotteurs du corps sinon. La traînée et l'amortissement du corps se partagent ainsi.
    pub share: f32,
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

/// L'immersion d'un corps : ses cellules, et ce qu'elles disent ensemble.
#[derive(Debug, Clone, PartialEq)]
pub(super) struct Immersion {
    /// Part immergée du volume du corps, de 0 à 1 (`body.immersion`, `IN_FLUID`).
    pub fraction: f32,
    /// Étendue de l'emprise locale du corps, sur ses trois axes, en blocs : les faces de la traînée par défaut.
    pub size: Vec3,
    /// Les cellules : sans flotteur, dans l'ordre des octants (bit 0 : x haut, bit 1 : y haut, bit 2 : z haut) ; avec,
    /// dans l'ordre des flotteurs.
    pub cells: Vec<Cell>,
    /// Vrai pour les huit octants : leurs cellules ont la même demi-étendue et le même gradient, et le couple de forme se
    /// calcule d'une fois, comme avant les flotteurs (au bit près).
    pub octants: bool,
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
/// du monde). `floats` : les flotteurs du corps ; vides, ses huit octants.
///
/// **La surface a l'épaisseur que le pas résout** (`resolution`, [`soft_resolution`]). La raideur d'une cellule qui
/// traverse la surface est `ρ·g·V/(2h)` : pour une plaque mince et légère (un tirant sous `g·dt²`), `ω·dt` passe 1,4, la
/// poussée jugée au début du pas fait sauter la plaque d'un pas à l'autre, et plus loin que 2 elle diverge (leçon du
/// 2026-12-23, ADR-213 tranche 6). Une cellule dont `ω_c²·dt² = g·dt²/(2h·ρ_rel)` dépasse [`SOFT_STIFFNESS`] — `ρ_rel` la
/// masse du corps sur celle du fluide qu'il déplacerait — voit donc son segment **prolongé vers le haut** jusqu'à
/// `resolution/ρ_rel` de long, depuis son bas : elle porte sur la même rampe, plus longue, et le corps se tient à un
/// tirant que le pas résout (au plus `g·dt²/κ`) au lieu de sauter. Rien ne change pour une cellule dont la rampe est
/// déjà assez longue : un corps dont le tirant est résolu garde ses bits. À la limite, quand la demi-hauteur d'une cellule
/// vaut la moitié de la rampe, le segment prolongé est celui de la cellule : la poussée et le couple de forme (qui garde
/// sa formule, avec la demi-hauteur du segment) sont continus d'un côté à l'autre. Un couple de forme propre aux cellules
/// prolongées — la dérivée selon le bas, essayée — retourne une plaque de 3 × 0,1 × 3 m à 50 kg/m³ inclinée de 15° : il
/// saute à la limite.
#[allow(clippy::too_many_arguments)]
pub(super) fn sample_immersion(
    body: &RigidBody,
    pose: &Pose,
    floats: &[BodyFloat],
    colliders: &ColliderSet,
    sections: &BTreeMap<[i32; 3], FluidSection>,
    flat: &Option<FluidEnvironment>,
    origin_y: f64,
    resolution: f32,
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
    let surface = flat.filter(|fluid| fluid.density > 0.0).map(|fluid| {
        (
            (f64::from(fluid.surface_y) - origin_y) as f32,
            fluid.density,
        )
    });
    // La forme de chaque cellule : son centre au repère du corps, sa demi-étendue verticale et son gradient, et son
    // volume déclaré (`None` : un huitième de celui des colliders).
    let mut shapes: Vec<(Vec3, f32, Vec3, Option<f32>)> =
        Vec::with_capacity(floats.len().max(OCTANTS));
    if floats.is_empty() {
        let quarter = (hi - lo) * 0.25;
        let (half_height, gradient) = vertical_extent(rotation, quarter);
        for octant in 0..OCTANTS {
            let local = lo
                + quarter
                    * Vec3::new(
                        octant_side(octant, 0),
                        octant_side(octant, 1),
                        octant_side(octant, 2),
                    );
            shapes.push((local, half_height, gradient, None));
        }
    } else {
        for float in floats {
            let (half_height, gradient) =
                vertical_extent(rotation * float.rotation, float.size * 0.5);
            shapes.push((float.center, half_height, gradient, Some(float.volume)));
        }
    }

    let mut centers = Vec::with_capacity(shapes.len());
    let mut spans: Vec<Vec<Span>> = vec![Vec::new(); shapes.len()];
    let mut waterline = f32::NEG_INFINITY;
    let mut touched = false;
    for (index, (local, half_height, _, _)) in shapes.iter().enumerate() {
        let center = pose.translation + rotation * *local;
        centers.push(center);
        let cell_spans = &mut spans[index];
        fluid_spans(
            sections,
            surface,
            center,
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
    // Sans flotteur, le volume des colliders, non celui de l'emprise, qui le dépasse (leçon du 2026-10-06). Calculé une
    // fois le fluide touché, pour qu'un corps hors de l'eau n'en paie rien.
    let octants = floats.is_empty();
    let cell_volume = if octants {
        let volume: f32 = body
            .colliders()
            .iter()
            .filter_map(|handle| colliders.get(*handle))
            .map(rapier3d::prelude::Collider::volume)
            .sum();
        if !(volume > 0.0 && volume.is_finite()) {
            return None;
        }
        volume / OCTANTS as f32
    } else {
        0.0
    };
    let float_total: f32 = floats.iter().map(|float| float.volume).sum();
    let floats_carry = float_total > 0.0 && float_total.is_finite();
    if !(octants || floats_carry) {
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
    // Les cellules à surface tenue : celles dont la rampe, plus courte que `resolution/ρ_rel`, serait trop raide pour le
    // pas. Leur segment se prolonge vers le haut, depuis le bas de la cellule.
    let total_volume = if octants {
        cell_volume * OCTANTS as f32
    } else {
        float_total
    };
    let ramp = if resolution > 0.0 && mean_density > 0.0 && total_volume > 0.0 {
        let relative = body.mass() / (mean_density * total_volume);
        if relative > 0.0 && relative.is_finite() {
            resolution / relative
        } else {
            0.0
        }
    } else {
        0.0
    };
    let mut soft = vec![false; shapes.len()];
    if ramp > 0.0 {
        for (index, (_, half_height, _, _)) in shapes.iter().enumerate() {
            if spans[index].is_empty() || 2.0 * half_height >= ramp {
                continue;
            }
            soft[index] = true;
            let bottom = centers[index].y - half_height;
            let cell_spans = &mut spans[index];
            fluid_spans(
                sections,
                surface,
                centers[index],
                bottom,
                bottom + ramp,
                cell_spans,
            );
            if let Some(top) = cell_spans.last().map(|span| span.high) {
                waterline = waterline.max(top);
            }
        }
    }
    let mut cells = Vec::with_capacity(shapes.len());
    let mut submerged = 0.0f32;
    for (index, (_, half_height, gradient, declared)) in shapes.iter().enumerate() {
        let center = centers[index];
        let (volume, share) = match declared {
            Some(volume) => (*volume, *volume / float_total),
            None => (cell_volume, 1.0 / OCTANTS as f32),
        };
        let low = center.y - half_height;
        // Le segment d'une cellule à surface tenue : de son bas à `ramp` plus haut.
        let (segment_half, segment_center) = if soft[index] {
            (0.5 * ramp, Vec3::new(center.x, low + 0.5 * ramp, center.z))
        } else {
            (*half_height, center)
        };
        let high = (segment_center.y + segment_half).min(waterline);
        fill_solid_gaps(
            &mut spans[index],
            center,
            low,
            high,
            mean_density,
            &in_solid,
        );
        let mut cell = Cell {
            center,
            volume,
            part: 0.0,
            density_part: 0.0,
            buoyancy_point: segment_center,
            half_height: segment_half,
            half_height_gradient: *gradient,
            share,
        };
        let extent = 2.0 * segment_half;
        let mut covered = 0.0f32;
        let mut weighted = 0.0f32;
        let mut moment = 0.0f32;
        for span in &spans[index] {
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
        submerged += if octants {
            cell.part
        } else {
            cell.part * cell.volume
        };
        cells.push(cell);
    }
    let fraction = if octants {
        submerged / OCTANTS as f32
    } else {
        submerged / float_total
    };
    Some(Immersion {
        fraction: fraction.min(1.0),
        size: hi - lo,
        cells,
        octants,
    })
}

/// La demi-étendue verticale d'une boîte de demi-côtés `half`, tournée de `rotation`, et son gradient selon une petite
/// rotation du monde.
///
/// La norme des projections verticales de ses trois demi-axes, `√Σ(qᵢ·aᵢ·ŷ)²` : exacte à plat et pour une boîte
/// couchée sur une face ; lisse partout, contrairement à `Σ qᵢ·|aᵢ·ŷ|`, dont le pli à plat faisait d'une caisse qui
/// flotte un oscillateur entretenu (essais du 2026-12-17). `∂(a·ŷ)/∂φ = (−a_z, 0, a_x)` pour une petite rotation `δφ`
/// du monde ; `∂h/∂φ = Σ qᵢ²·(aᵢ·ŷ)·∂(aᵢ·ŷ)/∂φ / h`. Au plancher [`MIN_HALF_HEIGHT`], le gradient est nul.
fn vertical_extent(rotation: Quat, half: Vec3) -> (f32, Vec3) {
    let axes = [rotation * Vec3::X, rotation * Vec3::Y, rotation * Vec3::Z];
    let quarters = [half.x, half.y, half.z];
    let projected = axes
        .iter()
        .zip(quarters)
        .map(|(axis, quarter)| (axis.y * quarter) * (axis.y * quarter))
        .sum::<f32>()
        .sqrt();
    let half_height = projected.max(MIN_HALF_HEIGHT);
    let gradient = if projected > MIN_HALF_HEIGHT {
        axes.iter()
            .zip(quarters)
            .fold(Vec3::ZERO, |sum, (axis, quarter)| {
                sum + Vec3::new(-axis.z, 0.0, axis.x) * (quarter * quarter * axis.y)
            })
            / projected
    } else {
        Vec3::ZERO
    };
    (half_height, gradient)
}

/// La part d'un segment vertical de demi-hauteur `half`, centré en `point` (repère local du monde), que couvre du fluide,
/// et la masse volumique moyenne de ce qui la couvre : le disque d'une hélice (ADR-213 D4). Une demi-hauteur nulle juge
/// le seul point, sur [`MIN_HALF_HEIGHT`]. `(0, 0)` hors de tout fluide.
pub(super) fn point_immersion(
    sections: &BTreeMap<[i32; 3], FluidSection>,
    flat: &Option<FluidEnvironment>,
    origin_y: f64,
    point: Vec3,
    half: f32,
) -> (f32, f32) {
    let half = half.max(MIN_HALF_HEIGHT);
    let surface = flat.filter(|fluid| fluid.density > 0.0).map(|fluid| {
        (
            (f64::from(fluid.surface_y) - origin_y) as f32,
            fluid.density,
        )
    });
    let mut spans = Vec::new();
    fluid_spans(
        sections,
        surface,
        point,
        point.y - half,
        point.y + half,
        &mut spans,
    );
    let (covered, weighted) = spans
        .iter()
        .fold((0.0f32, 0.0f32), |(covered, weighted), span| {
            let length = span.high - span.low;
            (covered + length, weighted + span.density * length)
        });
    if covered <= 0.0 {
        return (0.0, 0.0);
    }
    ((covered / (2.0 * half)).min(1.0), weighted / covered)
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
