//! Les ancrages : ce qui tient les bords d'une région (5.21 étapes 6 et 8, R-594, ADR-234 D4, amendement A417).
//!
//! Une soudure tient une face **là où la part voisine la touche**, pas la face entière. La règle d'avant ancrait toute la face dès que la
//! boîte englobante d'une voisine l'effleurait : un poteau de huit centimètres figeait un mètre de glissière, et un châssis, dont la
//! boîte contient les roues, figeait les roues entières. Une région sans nœud libre ne se cabosse jamais.
//!
//! ```text
//!        face ─┬────┬────┬────┬────┬─     un nœud tient une demi-maille de part et d'autre ; il est ancré quand un
//!              │    │▓▓▓▓│    │    │      triangle de la voisine passe devant cette place, à `struct.max_gap` près
//!                   voisine
//! ```

use super::frame::{cross, dot, sub, Affine, Vec3};
use super::plan::Planned;
use ax_model::dm::integrity::region_flags;

/// Un triangle, dans l'espace de l'asset.
pub(crate) type Triangle = [Vec3; 3];

const UNIT: [Vec3; 3] = [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]];

/// Les nœuds tenus d'une région, face par face : `axe × 2 + côté`, comme les bits de `anchor_faces`.
#[derive(Debug, Clone, Default)]
pub(crate) struct Anchors {
    /// Pour chaque face, ses nœuds tenus, le premier axe tangent d'abord ; vide si rien ne la tient.
    faces: [Vec<bool>; 6],
}

/// Les deux axes d'une face.
const fn tangents(axis: usize) -> (usize, usize) {
    match axis {
        0 => (1, 2),
        1 => (0, 2),
        _ => (0, 1),
    }
}

/// Le côté d'une cellule du lattice le long de chaque axe.
fn cell(planned: &Planned) -> Vec3 {
    [0, 1, 2].map(|axis| 2.0 * planned.half[axis] / f64::from(planned.res[axis].max(2) - 1))
}

/// Un triangle et une boîte alignée sur les axes se touchent-ils ? Les treize axes séparateurs.
fn meets(triangle: &Triangle, center: Vec3, half: Vec3) -> bool {
    let v = triangle.map(|p| sub(p, center));
    let apart = |axis: Vec3| {
        let reach = half[0] * axis[0].abs() + half[1] * axis[1].abs() + half[2] * axis[2].abs();
        let along = v.map(|p| dot(p, axis));
        along[0].min(along[1]).min(along[2]) > reach
            || along[0].max(along[1]).max(along[2]) < -reach
    };
    let edges = [sub(v[1], v[0]), sub(v[2], v[1]), sub(v[0], v[2])];
    !(UNIT.iter().any(|axis| apart(*axis))
        || apart(cross(edges[0], edges[1]))
        || edges
            .iter()
            .any(|edge| UNIT.iter().any(|axis| apart(cross(*axis, *edge)))))
}

impl Anchors {
    /// Les ancrages d'une région : les faces que l'auteur déclare (`declared`, un bit chacune), entières, et ce que `neighbours`,
    /// les triangles des parts liées, touchent des autres. `free` sont les faces qui ne sont pas des bords (coutures).
    ///
    /// Des soudures trouvées seules ne figent jamais une région entière : si elles tenaient tous ses nœuds, elles n'en tiennent
    /// aucun. Une pièce noyée dans sa voisine n'a pas de cœur à distinguer d'un bord ; elle suit le creux de sa voisine (A415).
    pub(crate) fn new<'a>(
        planned: &Planned,
        declared: u8,
        free: u8,
        to_part: &Affine,
        gap: f64,
        neighbours: impl Iterator<Item = &'a Triangle>,
    ) -> Self {
        let mut anchors = Self::default();
        for (face, held) in anchors.faces.iter_mut().enumerate() {
            if declared >> face & 1 == 1 {
                let (u, v) = tangents(face / 2);
                *held = vec![true; usize::from(planned.res[u]) * usize::from(planned.res[v])];
            }
        }
        let by_author = anchors.clone();
        // Une coque ne se tient pas par ses surfaces : ses faces de la plus petite dimension ne sont pas des bords.
        let thin = (planned.flags & region_flags::SHELL != 0).then(|| {
            (0..3)
                .min_by(|a, b| planned.half[*a].total_cmp(&planned.half[*b]))
                .unwrap_or(0)
        });
        let weldable: Vec<usize> = (0..6)
            .filter(|face| (declared | free) >> face & 1 == 0 && thin != Some(face / 2))
            .collect();
        // `struct.max_gap` est une longueur de l'asset ; le lattice est dans le repère de sa part, qui peut être à une autre échelle.
        let column = |c: usize| [0, 1, 2].map(|row| to_part.linear[row][c]);
        let gap = gap
            * (0..3)
                .map(|c| dot(column(c), column(c)).sqrt())
                .fold(0.0, f64::max);
        for triangle in neighbours {
            let local = triangle.map(|p| {
                let d = sub(to_part.apply(p), planned.center);
                planned.axes.map(|axis| dot(d, axis))
            });
            for face in &weldable {
                anchors.weld(planned, *face, gap, &local);
            }
        }
        if (0..planned.node_count()).all(|node| anchors.holds(planned, node)) {
            return by_author;
        }
        anchors
    }

    /// Tient les nœuds d'une face devant lesquels ce triangle passe.
    fn weld(&mut self, planned: &Planned, face: usize, gap: f64, triangle: &Triangle) {
        let (axis, (u, v)) = (face / 2, tangents(face / 2));
        let cell = cell(planned);
        let sign = if face.is_multiple_of(2) { -1.0 } else { 1.0 };
        // Devant la face jusqu'à l'écart admis, derrière jusqu'à la moitié de la maille : au-delà, c'est la face d'en face.
        let mut center = [0.0; 3];
        let mut half = [0.0; 3];
        center[axis] = sign * (planned.half[axis] + (gap - cell[axis] * 0.5) * 0.5);
        half[axis] = (gap + cell[axis] * 0.5) * 0.5;
        let span = |axis: usize| {
            let values = triangle.map(|p| p[axis]);
            (
                values[0].min(values[1]).min(values[2]),
                values[0].max(values[1]).max(values[2]),
            )
        };
        let (low, high) = span(axis);
        if low > center[axis] + half[axis] || high < center[axis] - half[axis] {
            return;
        }
        let mut ranges = [(0usize, 0usize); 2];
        for (range, tangent) in ranges.iter_mut().zip([u, v]) {
            let half = cell[tangent] * 0.5 + gap;
            let (low, high) = span(tangent);
            let last = f64::from(planned.res[tangent].max(2) - 1);
            let first = ((low - half + planned.half[tangent]) / cell[tangent]).ceil();
            let end = ((high + half + planned.half[tangent]) / cell[tangent]).floor();
            if first > last || end < 0.0 {
                return;
            }
            *range = (first.max(0.0) as usize, end.min(last) as usize);
        }
        // La place d'un nœud sur la face : une demi-maille de part et d'autre, sans sortir de la face, puis l'écart admis.
        let place = |tangent: usize, rank: usize| {
            let border = planned.half[tangent];
            let at = rank as f64 * cell[tangent] - border;
            let low = (at - cell[tangent] * 0.5).max(-border) - gap;
            let high = (at + cell[tangent] * 0.5).min(border) + gap;
            ((low + high) * 0.5, (high - low) * 0.5)
        };
        let width = usize::from(planned.res[u]);
        for j in ranges[1].0..=ranges[1].1 {
            for i in ranges[0].0..=ranges[0].1 {
                if self.faces[face]
                    .get(i + width * j)
                    .copied()
                    .unwrap_or(false)
                {
                    continue;
                }
                (center[u], half[u]) = place(u, i);
                (center[v], half[v]) = place(v, j);
                if meets(triangle, center, half) {
                    if self.faces[face].is_empty() {
                        self.faces[face] = vec![false; width * usize::from(planned.res[v])];
                    }
                    self.faces[face][i + width * j] = true;
                }
            }
        }
    }

    /// Ce nœud du lattice est-il tenu ?
    pub(crate) fn holds(&self, planned: &Planned, node: usize) -> bool {
        let res = planned.res.map(usize::from);
        let at = [
            node % res[0],
            node / res[0] % res[1],
            node / (res[0] * res[1]),
        ];
        self.faces.iter().enumerate().any(|(face, held)| {
            let (axis, (u, v)) = (face / 2, tangents(face / 2));
            let border = if face % 2 == 0 { 0 } else { res[axis] - 1 };
            !held.is_empty() && at[axis] == border && held[at[u] + res[u] * at[v]]
        })
    }

    /// Écrit le bitset d'ancrage d'une région, un bit par nœud, x d'abord, et rend le nombre de nœuds tenus.
    pub(crate) fn write(&self, planned: &Planned, out: &mut Vec<u8>) -> usize {
        let count = planned.node_count();
        let start = out.len();
        out.resize(start + count.div_ceil(8), 0);
        let mut held = 0;
        for node in (0..count).filter(|node| self.holds(planned, *node)) {
            out[start + node / 8] |= 1 << (node % 8);
            held += 1;
        }
        held
    }

    /// Ce qui reste de souplesse à un point : 0 là où la région est tenue, 1 au-delà de `margin` (`smoothstep`, A397).
    pub(crate) fn slack(&self, planned: &Planned, p: Vec3, margin: f64) -> f64 {
        if margin <= 0.0 {
            return 1.0;
        }
        let d = sub(p, planned.center);
        let local = planned.axes.map(|axis| dot(d, axis));
        let cell = cell(planned);
        let mut nearest = f64::INFINITY;
        for (face, held) in self.faces.iter().enumerate() {
            let (axis, (u, v)) = (face / 2, tangents(face / 2));
            let off = if face % 2 == 0 {
                planned.half[axis] + local[axis]
            } else {
                planned.half[axis] - local[axis]
            }
            .max(0.0);
            if held.is_empty() || off >= margin {
                continue;
            }
            // Les nœuds dont la place est à moins d'une marge du point, le long de chaque tangente.
            let near = |tangent: usize| {
                let at = local[tangent] + planned.half[tangent];
                let reach = margin + cell[tangent] * 0.5;
                let last = f64::from(planned.res[tangent].max(2) - 1);
                let first = ((at - reach) / cell[tangent]).ceil().clamp(0.0, last);
                let end = ((at + reach) / cell[tangent]).floor().clamp(0.0, last);
                (first as usize..=end as usize).map(move |rank| {
                    let away = (at - rank as f64 * cell[tangent]).abs() - cell[tangent] * 0.5;
                    (rank, away.max(0.0))
                })
            };
            for (j, dv) in near(v) {
                for (i, du) in near(u) {
                    if held[i + usize::from(planned.res[u]) * j] {
                        nearest = nearest.min((off * off + du * du + dv * dv).sqrt());
                    }
                }
            }
        }
        let x = (nearest / margin).clamp(0.0, 1.0);
        x * x * (3.0 - 2.0 * x)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Une barre de deux mètres sur trente centimètres et dix d'épaisseur, 12 × 3 × 2 nœuds.
    fn barre(flags: u8) -> Planned {
        Planned {
            group: 0,
            tile: [0; 3],
            grid: [1; 3],
            tiled: [false; 3],
            axes: UNIT,
            center: [0.0; 3],
            half: [1.0, 0.15, 0.05],
            res: [12, 3, 2],
            flags,
            thickness: 0.002,
            rotation: [0.0, 0.0, 0.0, 1.0],
            members: Vec::new(),
        }
    }

    /// Les douze triangles d'une boîte.
    fn boite(center: Vec3, half: Vec3) -> Vec<Triangle> {
        let coin = |i: usize| {
            [0, 1, 2].map(|axis| {
                center[axis]
                    + if i >> axis & 1 == 1 {
                        half[axis]
                    } else {
                        -half[axis]
                    }
            })
        };
        [
            [0, 1, 3, 2],
            [4, 5, 7, 6],
            [0, 1, 5, 4],
            [2, 3, 7, 6],
            [0, 2, 6, 4],
            [1, 3, 7, 5],
        ]
        .iter()
        .flat_map(|q| {
            [
                [coin(q[0]), coin(q[1]), coin(q[2])],
                [coin(q[0]), coin(q[2]), coin(q[3])],
            ]
        })
        .collect()
    }

    fn tenus(planned: &Planned, anchors: &Anchors) -> Vec<usize> {
        (0..planned.node_count())
            .filter(|node| anchors.holds(planned, *node))
            .collect()
    }

    #[test]
    fn t1632_un_poteau_ne_tient_la_barre_que_la_ou_il_la_touche() {
        let barre = barre(0);
        // Un poteau de huit centimètres derrière la barre, à soixante centimètres de son milieu.
        let poteau = boite([0.6, -0.2, -0.09], [0.04, 0.4, 0.04]);
        let anchors = Anchors::new(&barre, 0, 0, &Affine::IDENTITY, 0.01, poteau.iter());
        let tenus = tenus(&barre, &anchors);
        assert!(!tenus.is_empty(), "le poteau tient la barre");
        for node in tenus {
            let x = (node % 12) as f64 * 2.0 / 11.0 - 1.0;
            assert!((x - 0.6).abs() < 0.2, "nœud tenu à {x} m, loin du poteau");
        }
        // Un sommet derrière le poteau est raide, le milieu de la barre est souple.
        assert_eq!(anchors.slack(&barre, [0.6, 0.0, -0.05], 0.05), 0.0);
        assert_eq!(anchors.slack(&barre, [0.0, 0.0, -0.05], 0.05), 1.0);
    }

    #[test]
    fn t1632_une_grande_plaque_sans_sommet_devant_le_noeud_le_tient_quand_meme() {
        // Une plaque de vingt mètres : ses sommets sont loin, ses triangles passent devant chaque nœud.
        let barre = barre(0);
        let plaque = boite([0.0, -0.2, 0.0], [10.0, 0.049, 10.0]);
        let anchors = Anchors::new(&barre, 0, 0, &Affine::IDENTITY, 0.01, plaque.iter());
        for node in 0..barre.node_count() {
            let bas = node / 12 % 3 == 0;
            assert_eq!(anchors.holds(&barre, node), bas, "nœud {node}");
        }
    }

    #[test]
    fn t1632_des_soudures_ne_figent_jamais_une_region_entiere() {
        let barre = barre(0);
        let gangue = boite([0.0; 3], [1.02, 0.17, 0.07]);
        let anchors = Anchors::new(&barre, 0, 0, &Affine::IDENTITY, 0.05, gangue.iter());
        assert!(tenus(&barre, &anchors).is_empty());
        // Ce que l'auteur déclare reste tenu.
        let anchors = Anchors::new(&barre, 1, 0, &Affine::IDENTITY, 0.05, gangue.iter());
        assert_eq!(tenus(&barre, &anchors).len(), 6, "la face -x, 3 × 2 nœuds");
    }

    #[test]
    fn t1632_ni_les_coutures_ni_les_faces_d_une_coque_ne_se_soudent() {
        let plaque = boite([0.0, 0.0, -0.09], [2.0, 2.0, 0.04]);
        let couture = Anchors::new(&barre(0), 0, 1 << 4, &Affine::IDENTITY, 0.01, plaque.iter());
        let coque = barre(region_flags::SHELL);
        let coque = Anchors::new(&coque, 0, 0, &Affine::IDENTITY, 0.01, plaque.iter());
        for anchors in [couture, coque] {
            assert!(anchors.faces[4].is_empty());
        }
    }

    #[test]
    fn t1632_l_ecart_admis_suit_l_echelle_de_la_part() {
        // La part est dessinée cent fois plus grande que l'asset : un écart de deux centimètres y mesure deux mètres.
        let mut barre = barre(0);
        barre.half = [100.0, 15.0, 5.0];
        let mut to_part = Affine::IDENTITY;
        for (axis, row) in to_part.linear.iter_mut().enumerate() {
            row[axis] = 100.0;
        }
        let poteau = boite([0.6, 0.0, -0.10], [0.04, 0.4, 0.04]);
        let pres = Anchors::new(&barre, 0, 0, &to_part, 0.02, poteau.iter());
        assert!(!tenus(&barre, &pres).is_empty());
        let loin = Anchors::new(&barre, 0, 0, &to_part, 0.005, poteau.iter());
        assert!(tenus(&barre, &loin).is_empty());
    }
}
