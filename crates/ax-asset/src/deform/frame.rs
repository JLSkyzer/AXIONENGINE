//! Géométrie en `f64` de la compilation de déformation : repères, ACP, quaternions.
//!
//! Que des `+ − × ÷ √` (R-592) : aucune fonction transcendante, aucun FMA, un ordre d'opérations fixe. Deux machines qui
//! compilent le même asset obtiennent les mêmes octets.

use ax_model::dm::geometry::Transform;
use ax_model::dm::scene::NodeDesc;

/// Un vecteur de l'espace.
pub(crate) type Vec3 = [f64; 3];

/// Transformation affine : `p ↦ lineaire · p + translation`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Affine {
    /// Matrice, rangée par rangée.
    pub linear: [[f64; 3]; 3],
    /// Translation.
    pub translation: [f64; 3],
}

pub(crate) fn dot(a: Vec3, b: Vec3) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

pub(crate) fn cross(a: Vec3, b: Vec3) -> Vec3 {
    [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]
}

pub(crate) fn sub(a: Vec3, b: Vec3) -> Vec3 {
    [a[0] - b[0], a[1] - b[1], a[2] - b[2]]
}

pub(crate) fn add(a: Vec3, b: Vec3) -> Vec3 {
    [a[0] + b[0], a[1] + b[1], a[2] + b[2]]
}

pub(crate) fn scale(a: Vec3, factor: f64) -> Vec3 {
    [a[0] * factor, a[1] * factor, a[2] * factor]
}

impl Affine {
    /// La transformation neutre.
    pub const IDENTITY: Self = Self {
        linear: [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]],
        translation: [0.0; 3],
    };

    /// Échelle, puis rotation, puis translation : l'ordre de glTF et de DM-02.
    #[must_use]
    pub fn from_local(local: &Transform) -> Self {
        let [x, y, z, w] = local.rotation.map(f64::from);
        let norm2 = x * x + y * y + z * z + w * w;
        // `2 / |q|²` plutôt que `2` : un quaternion que C-22 a accepté est proche de l'unité sans l'être exactement.
        let s = if norm2 > 0.0 { 2.0 / norm2 } else { 0.0 };
        let rotation = [
            [
                1.0 - s * (y * y + z * z),
                s * (x * y - z * w),
                s * (x * z + y * w),
            ],
            [
                s * (x * y + z * w),
                1.0 - s * (x * x + z * z),
                s * (y * z - x * w),
            ],
            [
                s * (x * z - y * w),
                s * (y * z + x * w),
                1.0 - s * (x * x + y * y),
            ],
        ];
        let [sx, sy, sz] = local.scale.map(f64::from);
        let mut linear = [[0.0; 3]; 3];
        for (row, out) in linear.iter_mut().enumerate() {
            out[0] = rotation[row][0] * sx;
            out[1] = rotation[row][1] * sy;
            out[2] = rotation[row][2] * sz;
        }
        Self {
            linear,
            translation: local.translation.map(f64::from),
        }
    }

    /// Applique la transformation à un point.
    #[must_use]
    pub fn apply(&self, p: [f64; 3]) -> [f64; 3] {
        let row = |r: usize| dot(self.linear[r], p) + self.translation[r];
        [row(0), row(1), row(2)]
    }

    /// `self` appliquée après `inner` : `p ↦ self(inner(p))`.
    #[must_use]
    pub fn then_inner(&self, inner: &Self) -> Self {
        let mut linear = [[0.0; 3]; 3];
        for (row, out) in linear.iter_mut().enumerate() {
            for (column, cell) in out.iter_mut().enumerate() {
                *cell = self.linear[row][0] * inner.linear[0][column]
                    + self.linear[row][1] * inner.linear[1][column]
                    + self.linear[row][2] * inner.linear[2][column];
            }
        }
        Self {
            linear,
            translation: self.apply(inner.translation),
        }
    }

    /// L'inverse, ou `None` si la partie linéaire est singulière.
    #[must_use]
    pub fn inverse(&self) -> Option<Self> {
        let m = &self.linear;
        let c0 = cross(m[1], m[2]);
        let c1 = cross(m[2], m[0]);
        let c2 = cross(m[0], m[1]);
        let det = dot(m[0], c0);
        if !det.is_finite() || det.abs() < 1e-18 {
            return None;
        }
        // Lignes de l'inverse : les cofacteurs, transposés, divisés par le déterminant.
        let inverse = [
            [c0[0] / det, c1[0] / det, c2[0] / det],
            [c0[1] / det, c1[1] / det, c2[1] / det],
            [c0[2] / det, c1[2] / det, c2[2] / det],
        ];
        let rotated = [
            dot(inverse[0], self.translation),
            dot(inverse[1], self.translation),
            dot(inverse[2], self.translation),
        ];
        Some(Self {
            linear: inverse,
            translation: [-rotated[0], -rotated[1], -rotated[2]],
        })
    }
}

/// La transformation en espace asset de chaque node, dans l'ordre des nodes (un parent précède ses enfants, C-22).
#[must_use]
pub fn world_transforms(nodes: &[NodeDesc]) -> Vec<Affine> {
    let mut world: Vec<Affine> = Vec::with_capacity(nodes.len());
    for node in nodes {
        let local = Affine::from_local(&node.local);
        let placed = world
            .get(node.parent as usize)
            .map_or(local, |parent| parent.then_inner(&local));
        world.push(placed);
    }
    world
}

/// Valeurs et vecteurs propres d'une matrice symétrique, par la méthode de Jacobi.
///
/// Rend les valeurs propres, et les vecteurs propres **en colonnes** : le vecteur `j` est
/// `(v[0][j], v[1][j], v[2][j])`. Que `+ − × ÷ √`, un nombre de balayages borné, l'ordre des couples fixe.
pub(crate) fn symmetric_eigen(mut a: [[f64; 3]; 3]) -> ([f64; 3], [[f64; 3]; 3]) {
    let mut v = [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]];
    for _ in 0..48 {
        let off = a[0][1] * a[0][1] + a[0][2] * a[0][2] + a[1][2] * a[1][2];
        let diag = a[0][0] * a[0][0] + a[1][1] * a[1][1] + a[2][2] * a[2][2];
        if off == 0.0 || off <= 1e-30 * diag {
            break;
        }
        for (p, q) in [(0usize, 1usize), (0, 2), (1, 2)] {
            if a[p][q] == 0.0 {
                continue;
            }
            let theta = (a[q][q] - a[p][p]) / (2.0 * a[p][q]);
            let sign = if theta < 0.0 { -1.0 } else { 1.0 };
            let t = sign / (theta.abs() + (theta * theta + 1.0).sqrt());
            let c = 1.0 / (t * t + 1.0).sqrt();
            let s = t * c;
            let (app, aqq, apq) = (a[p][p], a[q][q], a[p][q]);
            a[p][p] = app - t * apq;
            a[q][q] = aqq + t * apq;
            a[p][q] = 0.0;
            a[q][p] = 0.0;
            let r = 3 - p - q;
            let (arp, arq) = (a[r][p], a[r][q]);
            a[r][p] = c * arp - s * arq;
            a[p][r] = a[r][p];
            a[r][q] = c * arq + s * arp;
            a[q][r] = a[r][q];
            for row in &mut v {
                let (vp, vq) = (row[p], row[q]);
                row[p] = c * vp - s * vq;
                row[q] = s * vp + c * vq;
            }
        }
    }
    ([a[0][0], a[1][1], a[2][2]], v)
}

/// Les trois axes d'un point nuage, **ramenés aux axes de l'espace** : chaque axe propre est affecté à l'axe de l'espace dont
/// il est le plus proche, signé pour que cette composante soit positive, le troisième rendu direct. Un nuage dont les axes
/// tombent sous `1e-6` des axes de l'espace rend la base neutre, exactement.
///
/// `covariance` est la matrice de covariance du nuage.
pub(crate) fn snapped_axes(covariance: [[f64; 3]; 3]) -> [Vec3; 3] {
    let (_, vectors) = symmetric_eigen(covariance);
    let eigen: [Vec3; 3] = [
        [vectors[0][0], vectors[1][0], vectors[2][0]],
        [vectors[0][1], vectors[1][1], vectors[2][1]],
        [vectors[0][2], vectors[1][2], vectors[2][2]],
    ];
    let mut used = [false; 3];
    let mut axes = [[0.0; 3]; 3];
    for (target, axis) in axes.iter_mut().enumerate().take(2) {
        let mut best = usize::MAX;
        let mut best_value = -1.0;
        for (index, candidate) in eigen.iter().enumerate() {
            if !used[index] && candidate[target].abs() > best_value {
                best = index;
                best_value = candidate[target].abs();
            }
        }
        used[best] = true;
        let sign = if eigen[best][target] < 0.0 { -1.0 } else { 1.0 };
        *axis = scale(eigen[best], sign);
    }
    axes[2] = cross(axes[0], axes[1]);
    // Le plus petit écart aux axes de l'espace : sous 1e-6, la base est celle de l'espace.
    let mut tilted = false;
    for (index, axis) in axes.iter().enumerate() {
        for (component, value) in axis.iter().enumerate() {
            if component != index && value.abs() > 1e-6 {
                tilted = true;
            }
        }
    }
    if tilted {
        axes
    } else {
        [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]]
    }
}

/// Le quaternion `(x, y, z, w)` d'une base directe donnée par ses trois axes (les colonnes de la rotation), neutre exactement
/// pour la base de l'espace.
pub(crate) fn quaternion_of_axes(axes: [Vec3; 3]) -> [f32; 4] {
    let identity = [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]];
    if axes == identity {
        return [0.0, 0.0, 0.0, 1.0];
    }
    // La rotation `R` a pour colonnes les axes : `R[ligne][colonne] = axes[colonne][ligne]`.
    let m = |row: usize, column: usize| axes[column][row];
    let trace = m(0, 0) + m(1, 1) + m(2, 2);
    let (x, y, z, w);
    if trace > 0.0 {
        let s = (trace + 1.0).sqrt() * 2.0;
        w = 0.25 * s;
        x = (m(2, 1) - m(1, 2)) / s;
        y = (m(0, 2) - m(2, 0)) / s;
        z = (m(1, 0) - m(0, 1)) / s;
    } else if m(0, 0) > m(1, 1) && m(0, 0) > m(2, 2) {
        let s = (1.0 + m(0, 0) - m(1, 1) - m(2, 2)).sqrt() * 2.0;
        w = (m(2, 1) - m(1, 2)) / s;
        x = 0.25 * s;
        y = (m(0, 1) + m(1, 0)) / s;
        z = (m(0, 2) + m(2, 0)) / s;
    } else if m(1, 1) > m(2, 2) {
        let s = (1.0 + m(1, 1) - m(0, 0) - m(2, 2)).sqrt() * 2.0;
        w = (m(0, 2) - m(2, 0)) / s;
        x = (m(0, 1) + m(1, 0)) / s;
        y = 0.25 * s;
        z = (m(1, 2) + m(2, 1)) / s;
    } else {
        let s = (1.0 + m(2, 2) - m(0, 0) - m(1, 1)).sqrt() * 2.0;
        w = (m(1, 0) - m(0, 1)) / s;
        x = (m(0, 2) + m(2, 0)) / s;
        y = (m(1, 2) + m(2, 1)) / s;
        z = 0.25 * s;
    }
    let length = (x * x + y * y + z * z + w * w).sqrt();
    [
        (x / length) as f32,
        (y / length) as f32,
        (z / length) as f32,
        (w / length) as f32,
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pres(a: f64, b: f64) -> bool {
        (a - b).abs() < 1e-9
    }

    #[test]
    fn l_inverse_d_une_transformation_la_defait() {
        let local = Transform {
            translation: [1.0, -2.0, 3.0],
            rotation: [0.0, 0.382_683_43, 0.0, 0.923_879_5],
            scale: [2.0, 1.0, 0.5],
        };
        let affine = Affine::from_local(&local);
        let inverse = affine.inverse().expect("inversible");
        let p = [0.3, 0.7, -1.1];
        let back = inverse.apply(affine.apply(p));
        for axis in 0..3 {
            assert!(pres(back[axis], p[axis]), "{back:?}");
        }
    }

    #[test]
    fn une_transformation_singuliere_n_a_pas_d_inverse() {
        let local = Transform {
            translation: [0.0; 3],
            rotation: [0.0, 0.0, 0.0, 1.0],
            scale: [1.0, 0.0, 1.0],
        };
        assert!(Affine::from_local(&local).inverse().is_none());
    }

    #[test]
    fn la_composition_place_le_fils_dans_le_pere() {
        let parent = NodeDesc {
            parent: u32::MAX,
            local: Transform {
                translation: [10.0, 0.0, 0.0],
                ..Transform::identity()
            },
            ..node()
        };
        let child = NodeDesc {
            parent: 0,
            local: Transform {
                translation: [0.0, 5.0, 0.0],
                ..Transform::identity()
            },
            ..node()
        };
        let world = world_transforms(&[parent, child]);
        assert_eq!(world[1].apply([0.0; 3]), [10.0, 5.0, 0.0]);
    }

    fn node() -> NodeDesc {
        NodeDesc {
            name_hash: 0,
            parent: u32::MAX,
            local: Transform::identity(),
            flags: 0,
            mesh: u32::MAX,
            collider: u32::MAX,
            bone: u32::MAX,
            part: u16::MAX,
            region: u16::MAX,
            lod_mask: 255,
            state: 0,
            mesh_count: 0,
        }
    }

    #[test]
    fn jacobi_retrouve_les_axes_d_une_matrice_diagonale() {
        let (values, vectors) =
            symmetric_eigen([[3.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 2.0]]);
        assert_eq!(values, [3.0, 1.0, 2.0]);
        assert_eq!(vectors[0][0], 1.0);
        assert_eq!(vectors[1][1], 1.0);
    }

    #[test]
    fn jacobi_diagonalise_une_matrice_pleine() {
        let a = [[2.0, 1.0, 0.5], [1.0, 3.0, 0.25], [0.5, 0.25, 1.0]];
        let (values, v) = symmetric_eigen(a);
        // A v_j = lambda_j v_j.
        for j in 0..3 {
            let column = [v[0][j], v[1][j], v[2][j]];
            for (row, line) in a.iter().enumerate() {
                assert!(pres(dot(*line, column), values[j] * column[row]));
            }
        }
    }

    #[test]
    fn une_base_alignee_sur_l_espace_est_neutre_au_bit() {
        // Un nuage allongé en x, plat en y : les axes propres sont ceux de l'espace.
        let axes = snapped_axes([[4.0, 1e-12, 0.0], [1e-12, 0.01, 0.0], [0.0, 0.0, 1.0]]);
        assert_eq!(axes, [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]]);
        assert_eq!(quaternion_of_axes(axes), [0.0, 0.0, 0.0, 1.0]);
    }

    #[test]
    fn des_axes_permutes_se_ramenent_aux_axes_de_l_espace() {
        // Allongé en z, plat en x : l'axe propre dominant est z, mais l'affectation reste x, y, z.
        let axes = snapped_axes([[0.01, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 9.0]]);
        assert_eq!(axes, [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]]);
    }

    #[test]
    fn un_panneau_incline_a_une_base_tournee_directe() {
        // Un panneau incliné de 45° autour de z : l'axe long est (1, 1, 0) / √2.
        let axes = snapped_axes([[1.0, 0.9, 0.0], [0.9, 1.0, 0.0], [0.0, 0.0, 0.01]]);
        let length = 1.0 / 2.0f64.sqrt();
        assert!(pres(axes[0][0].abs(), length) && pres(axes[0][1].abs(), length));
        assert!(
            pres(dot(cross(axes[0], axes[1]), axes[2]), 1.0),
            "base directe"
        );
        let q = quaternion_of_axes(axes);
        let norm = q.iter().map(|c| f64::from(*c).powi(2)).sum::<f64>();
        // Le quaternion est en `f32` : l'unité se tient à la précision de l'`f32`.
        assert!((norm - 1.0).abs() < 1e-6, "norme {norm}");
    }
}
