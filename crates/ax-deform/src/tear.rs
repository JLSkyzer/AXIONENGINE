//! La déchirure (14.10, ADR-245) : quelles cellules cèdent, et l'écart que leurs sommets prennent.
//!
//! Le masque se calcule des seuls impacts arrondis, à tout niveau et des deux côtés, et ne touche jamais le plastique.
//! L'écart, lui, n'existe que là où il se voit : c'est une fonction du plastique et du masque, qui ne se stocke pas.

use crate::region::RegionDef;
use crate::surface::{move_vertex, plastic_displacement};
use crate::task::{units, CellAt, RESIDUAL_SHARE};
use ax_det::dent::cell_nodes;
use ax_det::{Dent, Step3};

/// Passes de la recherche de la direction de plus grand étirement.
const STRETCH_PASSES: usize = 12;

/// Cellules d'une grille.
#[must_use]
pub const fn cell_count(res: [u8; 3]) -> usize {
    (res[0] as usize - 1) * (res[1] as usize - 1) * (res[2] as usize - 1)
}

/// Octets du masque d'une grille : un bit par cellule, x d'abord, le premier au bit de poids faible du premier octet.
#[must_use]
pub const fn mask_bytes(res: [u8; 3]) -> usize {
    cell_count(res).div_ceil(8)
}

/// Le rang d'une cellule dans le masque.
#[must_use]
pub fn cell_index(res: [u8; 3], cell: [usize; 3]) -> usize {
    let along = res.map(|r| usize::from(r) - 1);
    cell[0] + along[0] * (cell[1] + along[1] * cell[2])
}

/// Le rang de la cellule d'un point ; hors de la boîte, la plus proche.
#[must_use]
pub fn cell_of(region: &RegionDef, point: [f32; 3]) -> usize {
    cell_index(
        region.lattice.res(),
        CellAt::find(&region.lattice, point).cell,
    )
}

/// La cellule est déchirée. Un masque vide n'en a aucune.
#[must_use]
pub fn is_torn(mask: &[u8], cell: usize) -> bool {
    mask.get(cell / 8).is_some_and(|b| b >> (cell % 8) & 1 == 1)
}

/// Cellules déchirées d'un masque.
#[must_use]
pub fn torn_count(mask: &[u8]) -> u32 {
    mask.iter().map(|b| b.count_ones()).sum()
}

/// Ce qu'un impact dépasse de la rupture.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub(crate) struct Excess {
    /// Cellules que cet impact a déchirées.
    pub cells: u32,
    /// Énergie au-delà de la rupture, en joules ; `0` sous elle.
    pub energy: f32,
    /// Contrainte de pointe dans la région si elle dépasse la rupture, en pascals.
    pub stress: f32,
}

/// Le point de la boîte `[low, high]` (en cellules) le plus proche d'un point, dans l'espace de la part.
fn nearest(def: &RegionDef, at: [f32; 3], low: [f32; 3], high: [f32; 3]) -> [f32; 3] {
    let mut point = def.lattice.origin();
    for axis in 0..3 {
        let along = def.lattice.axes()[axis];
        let near = at[axis].max(low[axis]).min(high[axis]);
        for c in 0..3 {
            point[c] += along[c] * near;
        }
    }
    point
}

/// Le point de la région le plus proche d'un impact.
fn closest(def: &RegionDef, dent: &Dent) -> [f32; 3] {
    let at = units(&def.lattice, dent.point);
    let high = def.lattice.res().map(|r| f32::from(r - 1));
    nearest(def, at, [0.0; 3], high)
}

/// Le poids d'un impact au point de la région qui en est le plus proche ; nul s'il ne l'atteint pas.
pub(crate) fn reach(def: &RegionDef, dent: &Dent) -> f32 {
    dent.weight(closest(def, dent))
}

/// Étape 7 de 14.4 : marque dans `torn` les cellules dont la contrainte dépasse la rupture, et mesure l'excès. Sans masque,
/// seul l'excès se mesure (R-1283).
pub(crate) fn mark(
    def: &RegionDef,
    dent: &Dent,
    energy: f32,
    torn: Option<&mut Vec<u8>>,
) -> Excess {
    let limit = def.fracture;
    let peak = dent.pressed(closest(def, dent));
    if peak.partial_cmp(&limit) != Some(core::cmp::Ordering::Greater) {
        return Excess::default();
    }
    let mut excess = Excess {
        cells: 0,
        energy: energy * ((peak - limit) / peak),
        stress: peak,
    };
    let Some(torn) = torn else { return excess };
    let res = def.lattice.res();
    let at = units(&def.lattice, dent.point);
    let ranges: [core::ops::Range<usize>; 3] = core::array::from_fn(|axis| {
        let reach = dent.print / def.lattice.cell()[axis];
        // Une conversion en entier borne d'elle-même à zéro.
        let first = (at[axis] - reach).floor() as usize;
        let last = (at[axis] + reach).ceil() as usize;
        first..last.min(usize::from(res[axis]) - 1)
    });
    for z in ranges[2].clone() {
        for y in ranges[1].clone() {
            for x in ranges[0].clone() {
                let index = cell_index(res, [x, y, z]);
                if is_torn(torn, index) {
                    continue;
                }
                let low = [x, y, z].map(|c| c as f32);
                let stress = dent.pressed(nearest(def, at, low, low.map(|c| c + 1.0)));
                if stress > limit && !cell_nodes(res, x, y, z).iter().all(|n| def.anchored(*n)) {
                    torn[index / 8] |= 1 << (index % 8);
                    excess.cells += 1;
                }
            }
        }
    }
    excess
}

/// Referme les cellules dont les huit nœuds sont revenus à zéro. Vrai si le masque a changé.
pub(crate) fn mend(def: &RegionDef, nodes: &[Step3], torn: &mut [u8]) -> bool {
    let res = def.lattice.res();
    let [rx, ry, rz] = res.map(|r| usize::from(r) - 1);
    let mut changed = false;
    for z in 0..rz {
        for y in 0..ry {
            for x in 0..rx {
                let index = cell_index(res, [x, y, z]);
                if is_torn(torn, index)
                    && cell_nodes(res, x, y, z).iter().all(|n| nodes[*n] == [0; 3])
                {
                    torn[index / 8] &= !(1 << (index % 8));
                    changed = true;
                }
            }
        }
    }
    changed
}

/// L'écart d'un sommet d'une cellule déchirée, en mètres, dans l'espace de la part ; `None` dans une cellule intacte.
///
/// La normale de rupture est la direction de plus grand étirement de la cellule. Chaque sommet part du côté où il est du
/// plan qui passe au centre, de l'allongement de la demi-cellule : un pas du champ au moins, un quart de `max_disp` au plus.
/// L'écart s'annule vers une voisine intacte, où la tôle tient encore.
#[must_use]
pub fn separation(
    region: &RegionDef,
    plastic: &[Step3],
    torn: &[u8],
    position: [f32; 3],
) -> Option<[f32; 3]> {
    let lattice = &region.lattice;
    let res = lattice.res();
    let at = CellAt::find(lattice, position);
    if !is_torn(torn, cell_index(res, at.cell)) {
        return None;
    }
    let mut center = lattice.origin();
    for (axis, along) in lattice.axes().iter().enumerate() {
        for c in 0..3 {
            center[c] += along[c] * (at.cell[axis] as f32 + 0.5);
        }
    }
    let gradient = move_vertex(
        lattice,
        |node| plastic_displacement(region, plastic, node),
        center,
        [0.0, 0.0, 1.0],
        1.0,
    )
    .gradient;
    let (normal, stretch) = widest(gradient);
    let half: f32 = lattice
        .axes()
        .iter()
        .map(|along| dot(*along, normal).abs())
        .sum::<f32>()
        * 0.5;
    let mut amount = ((stretch - 1.0) * half)
        .max(region.law.step())
        .min(region.law.max_disp() * RESIDUAL_SHARE);
    for axis in 0..3 {
        let cell = at.cell[axis];
        let last = usize::from(res[axis]) - 2;
        let sides = [
            (cell > 0, cell.wrapping_sub(1), at.at[axis]),
            (cell < last, cell + 1, 1.0 - at.at[axis]),
        ];
        for (exists, beside, distance) in sides {
            let mut other = at.cell;
            other[axis] = beside;
            if exists && !is_torn(torn, cell_index(res, other)) {
                amount *= (2.0 * distance).min(1.0);
            }
        }
    }
    let side = dot(core::array::from_fn(|c| position[c] - center[c]), normal);
    let amount = if side < 0.0 { -amount } else { amount };
    Some(normal.map(|c| c * amount))
}

/// La direction, unitaire et au repos, que `gradient` (par colonnes) étire le plus, et son étirement.
fn widest(gradient: [[f32; 3]; 3]) -> ([f32; 3], f32) {
    let metric: [[f32; 3]; 3] =
        core::array::from_fn(|i| core::array::from_fn(|j| dot(gradient[i], gradient[j])));
    // Le départ : la colonne la plus longue, la première à égalité.
    let mut v = metric[0];
    for column in &metric[1..] {
        if dot(*column, *column) > dot(v, v) {
            v = *column;
        }
    }
    let mut value = 0.0;
    for _ in 0..STRETCH_PASSES {
        let length = dot(v, v).sqrt();
        if length <= 0.0 {
            return ([1.0, 0.0, 0.0], 1.0);
        }
        let unit = v.map(|c| c / length);
        let next = metric.map(|row| dot(row, unit));
        value = dot(unit, next);
        v = next;
    }
    let length = dot(v, v).sqrt();
    (v.map(|c| c / length), value.sqrt())
}

fn dot(a: [f32; 3], b: [f32; 3]) -> f32 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

#[cfg(test)]
mod tests {
    use super::*;

    /// T-1541 — la direction de plus grand étirement d'un gradient, et son étirement.
    #[test]
    fn t1541_la_fente_s_ouvre_ou_la_tole_s_etire() {
        let (n, stretch) = widest([[1.1, 0.0, 0.0], [0.0, 1.5, 0.0], [0.0, 0.0, 0.9]]);
        assert!((n[1].abs() - 1.0).abs() < 1.0e-3, "{n:?}");
        assert!((stretch - 1.5).abs() < 1.0e-3, "{stretch}");
        // Un cisaillement de `y` le long de `x` s'étire vers la diagonale, pas le long d'un axe.
        let (n, stretch) = widest([[1.0, 0.0, 0.0], [1.0, 1.0, 0.0], [0.0, 0.0, 1.0]]);
        assert!(n[0] * n[1] > 0.4 && stretch > 1.6, "{n:?} {stretch}");
        assert_eq!(widest([[0.0; 3]; 3]), ([1.0, 0.0, 0.0], 1.0));
    }
}
