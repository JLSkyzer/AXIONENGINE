//! Un sommet sous le champ (14.2) : ce que le shader calcule, écrit pour le processeur — outil, collision et comparaison
//! d'images s'en servent.

use crate::region::RegionDef;
use crate::task::{length2, CellAt};
use ax_det::{dequantize_i8, Lattice, Step3};

/// Un sommet déplacé.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Moved {
    /// Sa position.
    pub position: [f32; 3],
    /// Sa normale, unitaire.
    pub normal: [f32; 3],
    /// Le gradient de déformation, par colonnes.
    pub gradient: [[f32; 3]; 3],
    /// `det(F) ≤ 0` : la normale de repos a été gardée (R-1201).
    pub inverted: bool,
}

/// Déplace un sommet et sa normale par un champ, `weight` étant `def_w`.
///
/// `v' = v + w·D(u)`, `F = I + w·Σ ∇wᵢ ⊗ dᵢ`, `n' = cof(F)·n` normalisée (R-1200). `displacement` donne le déplacement
/// d'un nœud de `lattice`, en mètres.
#[must_use]
pub fn move_vertex(
    lattice: &Lattice,
    displacement: impl Fn(usize) -> [f32; 3],
    position: [f32; 3],
    normal: [f32; 3],
    weight: f32,
) -> Moved {
    let cell = CellAt::find(lattice, position);
    let moved = cell.blend(&displacement);
    // Le long de chaque axe de la boîte, la pente du déplacement ; ramenée à la part, c'est la colonne `Δd ⊗ a / |a|²`.
    let mut gradient = [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]];
    for axis in 0..3 {
        let bit = 1 << axis;
        let mut slope = [0.0f32; 3];
        for corner in (0..8).filter(|c| c & bit == 0) {
            let share: f32 = (0..3)
                .filter(|other| *other != axis)
                .map(|other| {
                    if corner >> other & 1 == 1 {
                        cell.at[other]
                    } else {
                        1.0 - cell.at[other]
                    }
                })
                .product();
            let (a, b) = (
                displacement(cell.nodes[corner]),
                displacement(cell.nodes[corner | bit]),
            );
            for c in 0..3 {
                slope[c] += (b[c] - a[c]) * share;
            }
        }
        let along = lattice.axes()[axis];
        let length = lattice.cell()[axis];
        for (column, part) in gradient.iter_mut().zip(along) {
            for c in 0..3 {
                column[c] += slope[c] * part / (length * length) * weight;
            }
        }
    }
    let [a, b, c] = gradient;
    let cofactor = [cross(b, c), cross(c, a), cross(a, b)];
    let determinant = a[0] * cofactor[0][0] + a[1] * cofactor[0][1] + a[2] * cofactor[0][2];
    let turned: [f32; 3] = core::array::from_fn(|i| {
        cofactor[0][i] * normal[0] + cofactor[1][i] * normal[1] + cofactor[2][i] * normal[2]
    });
    let length = length2(turned).sqrt();
    let inverted = determinant <= 0.0 || length <= 0.0;
    Moved {
        position: core::array::from_fn(|i| position[i] + moved[i] * weight),
        normal: if inverted {
            normal
        } else {
            turned.map(|v| v / length)
        },
        gradient,
        inverted,
    }
}

/// Le déplacement plastique d'un nœud d'une région, en mètres.
#[must_use]
pub fn plastic_displacement(region: &RegionDef, nodes: &[Step3], node: usize) -> [f32; 3] {
    nodes[node].map(|c| dequantize_i8(c, region.law.step()))
}

fn cross(a: [f32; 3], b: [f32; 3]) -> [f32; 3] {
    [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]
}
