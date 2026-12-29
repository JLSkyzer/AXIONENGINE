//! La découpe d'un convexe le long d'une grille : les plans se posent là où le champ plie, le pire endroit d'abord.

use ax_math::{DVec3, Vec3};
use parry3d::shape::ConvexPolyhedron;

/// Points d'échantillonnage d'un convexe au plus : au-delà, un plan sur deux s'en va.
const MAX_SAMPLES: usize = 1024;

/// Écart minimal entre deux plans, en part de l'étendue du convexe : en deçà, un éclat ne porterait rien.
const MIN_SPACING: f64 = 0.01;

/// Un morceau plus mince que cela au repos ne compte pas : son voisin le couvre.
const SLIVER: f64 = 1.0e-4;

/// Deux sommets plus proches que cela n'en font qu'un.
const SAME: f64 = 1.0e-6;

/// Un convexe : ses sommets, ses arêtes, et ses faces par leur normale sortante et leur distance à l'origine.
#[derive(Debug, Clone)]
pub(crate) struct Solid {
    points: Vec<DVec3>,
    edges: Vec<[usize; 2]>,
    faces: Vec<(DVec3, f64)>,
    /// Le long de chaque axe, les plans où le convexe peut se couper, ses deux bouts compris.
    planes: [Vec<f64>; 3],
}

impl Solid {
    /// L'enveloppe d'un nuage, coupable aux abscisses de `cuts` le long de chaque axe. `None` pour un nuage sans volume.
    pub fn new(cloud: &[Vec3], cuts: &[Vec<f64>; 3]) -> Option<Self> {
        let hull = ConvexPolyhedron::from_convex_hull(cloud)?;
        let points: Vec<DVec3> = hull.points().iter().map(|p| p.as_dvec3()).collect();
        let edges = hull
            .edges()
            .iter()
            .map(|edge| edge.vertices.map(|v| v as usize))
            .collect();
        let faces = hull
            .faces()
            .iter()
            .map(|face| {
                let normal = face.normal.as_dvec3();
                let reach = points
                    .iter()
                    .map(|p| p.dot(normal))
                    .fold(f64::NEG_INFINITY, f64::max);
                (normal, reach)
            })
            .collect();
        let low = points
            .iter()
            .fold(DVec3::INFINITY, |low, p| low.min(*p))
            .to_array();
        let high = points
            .iter()
            .fold(DVec3::NEG_INFINITY, |high, p| high.max(*p))
            .to_array();
        if (0..3).any(|axis| high[axis] - low[axis] <= SLIVER) {
            return None;
        }
        let mut planes: [Vec<f64>; 3] = core::array::from_fn(|axis| {
            let spacing = (high[axis] - low[axis]) * MIN_SPACING;
            let mut inner: Vec<f64> = cuts[axis]
                .iter()
                .copied()
                .filter(|at| *at > low[axis] + spacing && *at < high[axis] - spacing)
                .collect();
            inner.sort_by(f64::total_cmp);
            let mut planes = vec![low[axis]];
            for at in inner {
                if at - planes[planes.len() - 1] > spacing {
                    planes.push(at);
                }
            }
            planes.push(high[axis]);
            planes
        });
        while planes.iter().map(Vec::len).product::<usize>() > MAX_SAMPLES {
            let longest = (0..3)
                .rev()
                .max_by_key(|axis| planes[*axis].len())
                .expect("trois axes");
            let last = planes[longest].len() - 1;
            let mut rank = 0;
            planes[longest].retain(|_| {
                rank += 1;
                (rank - 1) % 2 == 0 || rank - 1 == last
            });
        }
        Some(Self {
            points,
            edges,
            faces,
            planes,
        })
    }

    /// Les plans le long de chaque axe.
    pub fn planes(&self) -> &[Vec<f64>; 3] {
        &self.planes
    }

    fn index(&self, at: [usize; 3]) -> usize {
        (at[2] * self.planes[1].len() + at[1]) * self.planes[0].len() + at[0]
    }

    /// Le déplacement à chaque croisement de plans, x le plus vite.
    fn sample(&self, field: &impl Fn(DVec3) -> Vec3) -> Vec<Vec3> {
        let [xs, ys, zs] = &self.planes;
        let mut out = Vec::with_capacity(xs.len() * ys.len() * zs.len());
        for z in zs {
            for y in ys {
                for x in xs {
                    out.push(field(DVec3::new(*x, *y, *z)));
                }
            }
        }
        out
    }

    /// Le pire écart du champ à ce qu'un seul morceau en rendrait sur la cellule `low..=high`, et le plan qui le réduit.
    fn judge(&self, moved: &[Vec3], low: [usize; 3], high: [usize; 3]) -> Cell {
        let mut worst = Cell {
            low,
            high,
            error: 0.0,
            axis: 0,
            at: 0,
        };
        let get = |at: [usize; 3]| moved[self.index(at)];
        for axis in 0..3 {
            let (a, b) = ((axis + 1) % 3, (axis + 2) % 3);
            let (from, to) = (self.planes[axis][low[axis]], self.planes[axis][high[axis]]);
            if high[axis] - low[axis] < 2 {
                continue;
            }
            for i in low[a]..=high[a] {
                for j in low[b]..=high[b] {
                    let mut at = [0; 3];
                    (at[a], at[b]) = (i, j);
                    let mut end = at;
                    (at[axis], end[axis]) = (low[axis], high[axis]);
                    let (start, end) = (get(at), get(end));
                    for k in low[axis] + 1..high[axis] {
                        at[axis] = k;
                        let part = ((self.planes[axis][k] - from) / (to - from)) as f32;
                        worst.keep((get(at) - (start + (end - start) * part)).length(), axis, k);
                    }
                }
            }
        }
        // Une face gauchie : son enveloppe s'en écarte au plus du quart de la torsion.
        for axis in 0..3 {
            let (a, b) = ((axis + 1) % 3, (axis + 2) % 3);
            let span = |of: usize| self.planes[of][high[of]] - self.planes[of][low[of]];
            let Some(cut) = [a, b]
                .into_iter()
                .filter(|of| high[*of] - low[*of] >= 2)
                .reduce(|x, y| if span(y) > span(x) { y } else { x })
            else {
                continue;
            };
            for side in [low[axis], high[axis]] {
                let corner = |i: usize, j: usize| {
                    let mut at = [0; 3];
                    (at[axis], at[a], at[b]) = (side, i, j);
                    get(at)
                };
                let twist =
                    corner(low[a], low[b]) - corner(high[a], low[b]) - corner(low[a], high[b])
                        + corner(high[a], high[b]);
                worst.keep(twist.length() * 0.25, cut, (low[cut] + high[cut]) / 2);
            }
        }
        worst
    }

    /// Les sommets du convexe pris entre les plans `low` et `high`, au repos. Vide si rien n'y tient.
    fn clip(&self, low: [usize; 3], high: [usize; 3]) -> Vec<DVec3> {
        // Les plans du bord ne coupent rien : l'arrondi ne doit pas y perdre un sommet.
        let floor: [f64; 3] = core::array::from_fn(|a| {
            if low[a] == 0 {
                f64::NEG_INFINITY
            } else {
                self.planes[a][low[a]]
            }
        });
        let ceiling: [f64; 3] = core::array::from_fn(|a| {
            if high[a] + 1 == self.planes[a].len() {
                f64::INFINITY
            } else {
                self.planes[a][high[a]]
            }
        });
        let mut out: Vec<DVec3> = Vec::new();
        let mut keep = |point: DVec3| {
            if !out
                .iter()
                .any(|seen| (*seen - point).abs().max_element() <= SAME)
            {
                out.push(point);
            }
        };
        // Un sommet du morceau est sur une arête du convexe coupée par la boîte, ou sur une arête de la boîte coupée par le
        // convexe : il n'y en a pas d'autre.
        for edge in &self.edges {
            let (start, end) = (self.points[edge[0]], self.points[edge[1]]);
            let (from, along) = (start.to_array(), (end - start).to_array());
            let mut span = Some((0.0, 1.0));
            for a in 0..3 {
                span = span
                    .and_then(|s| cut(s, from[a] - floor[a], along[a]))
                    .and_then(|s| cut(s, ceiling[a] - from[a], -along[a]));
            }
            if let Some((enter, leave)) = span {
                keep(start + (end - start) * enter);
                keep(start + (end - start) * leave);
            }
        }
        for axis in 0..3 {
            let (a, b) = ((axis + 1) % 3, (axis + 2) % 3);
            for (i, j) in [(0, 0), (1, 0), (0, 1), (1, 1)] {
                let pick = |of: usize, side: i32| if side == 0 { floor[of] } else { ceiling[of] };
                let (x, y) = (pick(a, i), pick(b, j));
                // Un bord de la grille est hors du convexe ou sur lui : ses arêtes n'ajoutent rien.
                if !x.is_finite() || !y.is_finite() {
                    continue;
                }
                let end = |along: f64| {
                    let mut point = [0.0; 3];
                    (point[a], point[b], point[axis]) = (x, y, along);
                    DVec3::from_array(point)
                };
                let start = end(floor[axis].max(self.planes[axis][0]));
                let stop = end(ceiling[axis].min(self.planes[axis][self.planes[axis].len() - 1]));
                let along = stop - start;
                let mut span = Some((0.0, 1.0));
                for (normal, reach) in &self.faces {
                    span = span.and_then(|s| cut(s, reach - normal.dot(start), -normal.dot(along)));
                }
                if let Some((enter, leave)) = span {
                    keep(start + along * enter);
                    keep(start + along * leave);
                }
            }
        }
        out
    }
}

/// Réduit l'intervalle `[enter, leave]` d'un segment à ce qui garde `room + slope·t ≥ 0`.
fn cut((enter, leave): (f64, f64), room: f64, slope: f64) -> Option<(f64, f64)> {
    if room == f64::INFINITY {
        return Some((enter, leave));
    }
    if slope == 0.0 {
        return (room >= 0.0).then_some((enter, leave));
    }
    let at = -room / slope;
    let (enter, leave) = if slope > 0.0 {
        (enter.max(at), leave)
    } else {
        (enter, leave.min(at))
    };
    (enter <= leave).then_some((enter, leave))
}

/// Un morceau en cours de découpe : ses plans, et son pire écart.
#[derive(Debug, Clone, Copy)]
struct Cell {
    low: [usize; 3],
    high: [usize; 3],
    error: f32,
    axis: usize,
    at: usize,
}

impl Cell {
    fn keep(&mut self, error: f32, axis: usize, at: usize) {
        if error > self.error {
            (self.error, self.axis, self.at) = (error, axis, at);
        }
    }
}

/// Taille des convexes sous un champ, en `budget` morceaux au plus — un par convexe au moins —, et rend les sommets de chacun,
/// déplacés. Le pire écart se coupe d'abord ; la découpe s'arrête quand aucun ne dépasse `tolerance`.
///
/// `field` donne le déplacement d'un point du repère de découpe ; `place` mène ce point et son déplacement au repère de sortie.
pub(crate) fn carve(
    solids: &[Solid],
    field: impl Fn(DVec3) -> Vec3,
    place: impl Fn(DVec3, Vec3) -> Vec3,
    tolerance: f32,
    budget: usize,
) -> Vec<Vec<Vec3>> {
    let moved: Vec<Vec<Vec3>> = solids.iter().map(|solid| solid.sample(&field)).collect();
    let mut cells: Vec<(usize, Cell)> = solids
        .iter()
        .enumerate()
        .map(|(rank, solid)| {
            let high = core::array::from_fn(|a| solid.planes[a].len() - 1);
            (rank, solid.judge(&moved[rank], [0; 3], high))
        })
        .collect();
    while cells.len() < budget {
        let mut worst = 0;
        for (rank, (_, cell)) in cells.iter().enumerate() {
            if cell.error > cells[worst].1.error {
                worst = rank;
            }
        }
        let Some((rank, cell)) = cells
            .get(worst)
            .copied()
            .filter(|(_, cell)| cell.error > tolerance)
        else {
            break;
        };
        let (mut below, mut above) = (cell.high, cell.low);
        below[cell.axis] = cell.at;
        above[cell.axis] = cell.at;
        cells[worst].1 = solids[rank].judge(&moved[rank], cell.low, below);
        cells.push((rank, solids[rank].judge(&moved[rank], above, cell.high)));
    }
    cells
        .iter()
        .filter_map(|(rank, cell)| {
            let rest = solids[*rank].clip(cell.low, cell.high);
            let low = rest.iter().fold(DVec3::INFINITY, |low, p| low.min(*p));
            let high = rest
                .iter()
                .fold(DVec3::NEG_INFINITY, |high, p| high.max(*p));
            (rest.len() >= 4 && (high - low).min_element() > SLIVER)
                .then(|| rest.iter().map(|p| place(*p, field(*p))).collect())
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cube() -> Vec<Vec3> {
        (0..8)
            .map(|c| {
                Vec3::new(
                    if c & 1 == 0 { -1.0 } else { 1.0 },
                    if c & 2 == 0 { -0.1 } else { 0.1 },
                    if c & 4 == 0 { -1.0 } else { 1.0 },
                )
            })
            .collect()
    }

    fn even() -> [Vec<f64>; 3] {
        let along: Vec<f64> = (1..8).map(|i| -1.0 + 0.25 * f64::from(i)).collect();
        [along.clone(), Vec::new(), along]
    }

    fn volume(hulls: &[Vec<Vec3>]) -> f32 {
        use parry3d::shape::Shape;
        hulls
            .iter()
            .map(|h| {
                ConvexPolyhedron::from_convex_hull(h)
                    .expect("enveloppe")
                    .mass_properties(1.0)
                    .mass()
            })
            .sum()
    }

    fn placed(at: DVec3, by: Vec3) -> Vec3 {
        at.as_vec3() + by
    }

    /// T-1400 — sans champ, ou sous un champ affine, un convexe reste entier.
    #[test]
    fn t1400_un_champ_affine_ne_coupe_rien() {
        let solid = [Solid::new(&cube(), &even()).expect("cube")];
        for slope in [0.0, 0.3] {
            let hulls = carve(
                &solid,
                |p| Vec3::new(0.1, slope * p.x as f32, 0.0),
                placed,
                0.01,
                64,
            );
            assert_eq!(hulls.len(), 1, "pente {slope}");
            assert_eq!(hulls[0].len(), 8);
            assert!((volume(&hulls) - 0.8).abs() < 1.0e-4);
        }
    }

    /// T-1400 — un champ qui vrille plie la face sans plier aucune de ses lignes : il coupe aussi.
    #[test]
    fn t1400_une_face_gauchie_se_coupe() {
        let solid = [Solid::new(&cube(), &even()).expect("cube")];
        let twist = |p: DVec3| Vec3::new(0.0, (0.2 * p.x * p.z) as f32, 0.0);
        assert!(carve(&solid, twist, placed, 0.02, 64).len() > 4);
    }

    /// T-1403 — une grille trop fine s'éclaircit sans perdre les bouts du convexe.
    #[test]
    fn t1403_une_grille_fine_garde_ses_bouts() {
        let fine: Vec<f64> = (1..41).map(|i| -1.0 + 2.0 * f64::from(i) / 41.0).collect();
        let solid = Solid::new(&cube(), &[fine.clone(), Vec::new(), fine]).expect("cube");
        for axis in [0, 2] {
            let planes = &solid.planes()[axis];
            assert_eq!((planes[0], planes[planes.len() - 1]), (-1.0, 1.0));
            assert!((11..42).contains(&planes.len()));
        }
    }

    /// T-1401 — coupé sans être déplacé, un convexe quelconque se retrouve entier : les morceaux le pavent.
    #[test]
    fn t1401_les_morceaux_pavent_le_convexe() {
        // Le champ ne sert qu'à faire couper ; il ne déplace rien à la sortie.
        let bumpy = |p: DVec3| Vec3::new(0.0, ((p.x * p.x + 0.7 * p.z * p.z) * 0.4) as f32, 0.0);
        let mut tilted = cube();
        for p in &mut tilted {
            *p = Vec3::new(p.x + 0.3 * p.z, p.y * (1.0 + p.x * 0.5), p.z - 0.2 * p.x);
        }
        tilted.push(Vec3::new(0.1, 0.4, 0.2));
        for cloud in [cube(), tilted] {
            let whole = volume(std::slice::from_ref(&cloud));
            let solid = [Solid::new(&cloud, &even()).expect("convexe")];
            let hulls = carve(&solid, bumpy, |at, _| at.as_vec3(), 0.01, 64);
            assert!(hulls.len() > 8, "{} morceaux", hulls.len());
            assert!(
                (volume(&hulls) - whole).abs() < whole * 1.0e-3,
                "{} contre {whole}",
                volume(&hulls)
            );
        }
    }

    /// T-1402 — le nombre de morceaux est borné, et un creux local ne coupe que là où il est.
    #[test]
    fn t1402_la_decoupe_est_bornee_et_locale() {
        let solid = [Solid::new(&cube(), &even()).expect("cube")];
        let dent = |p: DVec3| {
            let far = (p - DVec3::new(0.5, 0.0, 0.5)).length();
            Vec3::new(0.0, -(0.2 - 0.6 * far).max(0.0) as f32, 0.0)
        };
        let fine = carve(&solid, dent, placed, 0.01, 64);
        assert!((3..=24).contains(&fine.len()), "{} morceaux", fine.len());
        for budget in [1, 3, 5] {
            assert_eq!(carve(&solid, dent, placed, 0.01, budget).len(), budget);
        }
        let coarse = carve(&solid, dent, placed, 0.05, 64);
        assert!(coarse.len() < fine.len());
    }

    /// T-1403 — les plans s'éclaircissent au plafond d'échantillons, bouts gardés ; deux plans collés n'en font qu'un.
    #[test]
    fn t1403_les_plans_sont_bornes() {
        let many: Vec<f64> = (1..64).map(|i| -1.0 + f64::from(i) / 32.0).collect();
        let solid = Solid::new(&cube(), &[many.clone(), Vec::new(), many]).expect("cube");
        let planes = solid.planes();
        assert!(planes.iter().map(Vec::len).product::<usize>() <= MAX_SAMPLES);
        assert!(planes[0].len() > 8 && planes[2].len() > 8);
        for axis in [0, 2] {
            assert_eq!(planes[axis][0], -1.0);
            assert_eq!(planes[axis][planes[axis].len() - 1], 1.0);
        }
        let near = Solid::new(
            &cube(),
            &[vec![0.5, -0.999, 0.501, 0.0, 7.0], vec![], vec![]],
        );
        assert_eq!(near.expect("cube").planes()[0], [-1.0, 0.0, 0.5, 1.0]);
    }

    /// T-1404 — un nuage plat n'a pas de volume : pas de convexe.
    #[test]
    fn t1404_un_nuage_plat_est_refuse() {
        let flat: Vec<Vec3> = cube()
            .into_iter()
            .map(|p| p * Vec3::new(1.0, 0.0, 1.0))
            .collect();
        assert!(Solid::new(&flat, &even()).is_none());
        assert!(Solid::new(&[], &even()).is_none());
    }
}
