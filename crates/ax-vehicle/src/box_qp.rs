//! Le problème quadratique borné d'un petit nombre de variables (R-1075, ADR-215, précisions de la tranche 1 bis).
//!
//! Trouver `x` qui minimise `½·xᵀ·A·x + bᵀ·x` sous `lo ≤ x ≤ hi`, `A` symétrique définie positive et `lo ≤ 0 ≤ hi`. La
//! solution est unique : elle ne dépend pas de l'ordre des variables. Le gradient `A·x + b` s'annule pour une variable
//! entre ses bornes ; il pousse vers l'extérieur pour une variable à sa borne.
//!
//! Méthode : ensembles actifs, primale, depuis `x = 0`, réalisable. Chaque itération minimise sur les variables libres
//! (Cholesky : additions, multiplications, divisions et racines carrées seulement, sans FMA, C-16), avance jusqu'à la
//! première borne rencontrée et y fixe sa variable ; à l'optimum du sous-espace, elle libère la variable fixée dont le
//! gradient pousse vers l'intérieur, la plus forte, la première à égalité. L'objectif décroît à chaque pas : la méthode
//! finit. Un plafond d'itérations la borne de toute façon ; la solution reste alors dans ses bornes et vaut mieux que 0.

use ax_model::dm::vehicle::MAX_WHEELS;

/// Au plus [`MAX_WHEELS`] variables.
const N: usize = MAX_WHEELS;

/// Un problème posé : `a` (seul son coin `n × n` compte), `b`, `lo`, `hi`.
#[derive(Debug, Clone)]
pub struct BoxQp {
    /// Nombre de variables, au plus [`MAX_WHEELS`].
    pub n: usize,
    /// La matrice, symétrique, définie positive sur les variables utilisables.
    pub a: [[f32; N]; N],
    /// Le terme linéaire.
    pub b: [f32; N],
    /// Bornes basses, `≤ 0`.
    pub lo: [f32; N],
    /// Bornes hautes, `≥ 0`.
    pub hi: [f32; N],
}

impl BoxQp {
    /// Un problème de `n` variables, tout à zéro.
    #[must_use]
    pub fn new(n: usize) -> Self {
        Self {
            n: n.min(N),
            a: [[0.0; N]; N],
            b: [0.0; N],
            lo: [0.0; N],
            hi: [0.0; N],
        }
    }

    /// Le gradient `A·x + b` à la variable `i`.
    #[must_use]
    pub fn gradient(&self, x: &[f32; N], i: usize) -> f32 {
        let mut g = self.b[i];
        for (a, x) in self.a[i].iter().zip(x).take(self.n) {
            g += a * x;
        }
        g
    }

    /// La solution. Une variable de bornes égales, de diagonale nulle ou non finie, ou de terme linéaire non fini, reste
    /// à 0.
    #[must_use]
    pub fn solve(&self) -> [f32; N] {
        let n = self.n;
        let mut x = [0.0f32; N];
        let mut free = [false; N];
        let usable: [bool; N] = core::array::from_fn(|i| {
            i < n
                && self.lo[i] < self.hi[i]
                && self.a[i][i] > 0.0
                && self.a[i][i].is_finite()
                && self.b[i].is_finite()
        });
        let scale = (0..n)
            .filter(|&i| usable[i])
            .fold(0.0f32, |m, i| m.max(self.b[i].abs()));
        // Un gradient sous un millionième de la plus forte vitesse ne libère rien : le bruit d'arrondi ne relance pas.
        let tolerance = scale * 1.0e-6;
        for _ in 0..(4 * n + 4) {
            let mut rank = [0usize; N];
            let mut m = 0;
            for (i, &f) in free.iter().enumerate().take(n) {
                if f {
                    rank[m] = i;
                    m += 1;
                }
            }
            if m > 0 {
                let Some(target) = self.subspace(&x, &free, &rank, m) else {
                    break;
                };
                // Jusqu'à la première borne rencontrée, la première dans l'ordre à égalité.
                let mut step = 1.0f32;
                let mut blocking = None;
                for (&i, &goal) in rank.iter().zip(&target).take(m) {
                    let d = goal - x[i];
                    let bound = if goal < self.lo[i] {
                        self.lo[i]
                    } else if goal > self.hi[i] {
                        self.hi[i]
                    } else {
                        continue;
                    };
                    // La cible passe la borne : `|bound − x| < |d|`, et `t` est dans [0, 1].
                    let t = ((bound - x[i]) / d).clamp(0.0, 1.0);
                    if blocking.is_none() || t < step {
                        step = t;
                        blocking = Some((i, bound));
                    }
                }
                for (&i, &goal) in rank.iter().zip(&target).take(m) {
                    x[i] = (x[i] + step * (goal - x[i])).clamp(self.lo[i], self.hi[i]);
                }
                if let Some((i, bound)) = blocking {
                    x[i] = bound;
                    free[i] = false;
                    continue;
                }
            }
            // À l'optimum du sous-espace : libérer la variable fixée qui veut entrer, la plus forte.
            let mut best = None;
            let mut strongest = tolerance;
            for i in 0..n {
                if free[i] || !usable[i] {
                    continue;
                }
                let g = self.gradient(&x, i);
                // À sa borne basse, elle veut monter si g < 0 ; à sa borne haute, descendre si g > 0.
                let pull = if x[i] < self.hi[i] && g < 0.0 {
                    -g
                } else if x[i] > self.lo[i] && g > 0.0 {
                    g
                } else {
                    0.0
                };
                if pull > strongest {
                    strongest = pull;
                    best = Some(i);
                }
            }
            match best {
                Some(i) => free[i] = true,
                None => break,
            }
        }
        x
    }

    /// Les valeurs des `m` variables libres `rank[..m]` qui annulent leur gradient, les autres fixées ; `None` si leur
    /// matrice n'est pas définie positive.
    fn subspace(
        &self,
        x: &[f32; N],
        free: &[bool; N],
        rank: &[usize; N],
        m: usize,
    ) -> Option<[f32; N]> {
        // Cholesky : L·Lᵀ = A_FF.
        let mut l = [[0.0f32; N]; N];
        for r in 0..m {
            for c in 0..=r {
                let mut sum = self.a[rank[r]][rank[c]];
                for (lr, lc) in l[r][..c].iter().zip(&l[c][..c]) {
                    sum -= lr * lc;
                }
                if r == c {
                    if sum.is_nan() || sum <= 0.0 {
                        return None;
                    }
                    l[r][r] = sum.sqrt();
                } else {
                    l[r][c] = sum / l[c][c];
                }
            }
        }
        // L·y = −(b_F + A_FB·x_B), puis Lᵀ·z = y.
        let mut y = [0.0f32; N];
        for r in 0..m {
            let i = rank[r];
            let mut rhs = -self.b[i];
            for ((a, xj), &fixed) in self.a[i].iter().zip(x).zip(free).take(self.n) {
                if !fixed {
                    rhs -= a * xj;
                }
            }
            for (lk, yk) in l[r][..r].iter().zip(&y[..r]) {
                rhs -= lk * yk;
            }
            y[r] = rhs / l[r][r];
        }
        let mut z = [0.0f32; N];
        for r in (0..m).rev() {
            let mut rhs = y[r];
            for (lk, zk) in l[r + 1..m].iter().zip(&z[r + 1..m]) {
                rhs -= lk[r] * zk;
            }
            z[r] = rhs / l[r][r];
        }
        Some(z)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn probleme(a: &[&[f32]], b: &[f32], lo: &[f32], hi: &[f32]) -> BoxQp {
        let mut p = BoxQp::new(b.len());
        for (i, ligne) in a.iter().enumerate() {
            p.a[i][..ligne.len()].copy_from_slice(ligne);
        }
        p.b[..b.len()].copy_from_slice(b);
        p.lo[..lo.len()].copy_from_slice(lo);
        p.hi[..hi.len()].copy_from_slice(hi);
        p
    }

    /// Les conditions d'optimalité : gradient nul entre les bornes, sortant à une borne.
    fn optimal(p: &BoxQp, x: &[f32; N]) -> bool {
        (0..p.n).all(|i| {
            let g = p.gradient(x, i);
            let tol = 1e-4 * (1.0 + p.b[i].abs());
            let dedans = (p.lo[i] - 1e-6..=p.hi[i] + 1e-6).contains(&x[i]);
            let interieur = x[i] > p.lo[i] && x[i] < p.hi[i];
            dedans
                && if interieur {
                    g.abs() <= tol
                } else if x[i] <= p.lo[i] {
                    g >= -tol
                } else {
                    g <= tol
                }
        })
    }

    #[test]
    fn sans_borne_atteinte_la_solution_annule_le_gradient() {
        let p = probleme(
            &[&[2.0, 1.0], &[1.0, 2.0]],
            &[-3.0, -3.0],
            &[-10.0, -10.0],
            &[10.0, 10.0],
        );
        let x = p.solve();
        assert!(
            (x[0] - 1.0).abs() < 1e-5 && (x[1] - 1.0).abs() < 1e-5,
            "{x:?}"
        );
    }

    #[test]
    fn une_borne_atteinte_fixe_sa_variable_et_les_autres_compensent() {
        // Sans borne : x = (1, 1) ; x0 borné à 0,5, x1 compense : 2·x1 = 3 − 0,5.
        let p = probleme(
            &[&[2.0, 1.0], &[1.0, 2.0]],
            &[-3.0, -3.0],
            &[0.0, 0.0],
            &[0.5, 10.0],
        );
        let x = p.solve();
        assert!(
            (x[0] - 0.5).abs() < 1e-6 && (x[1] - 1.25).abs() < 1e-5,
            "{x:?}"
        );
        assert!(optimal(&p, &x));
    }

    #[test]
    fn la_solution_ne_depend_pas_de_l_ordre_des_variables() {
        // Deux contacts fortement couplés (0,88), comme ceux d'un deux-roues étroit.
        let a = [
            [0.093f32, 0.082, 0.01],
            [0.082, 0.093, 0.02],
            [0.01, 0.02, 0.05],
        ];
        let b = [0.4f32, 0.35, -0.1];
        let lo = [-8.0f32, -2.0, 0.0];
        let hi = [0.0f32, 0.0, 1.0];
        let directe = probleme(&[&a[0], &a[1], &a[2]], &b, &lo, &hi);
        let x = directe.solve();
        assert!(optimal(&directe, &x));
        let ordre = [2usize, 0, 1];
        let mut permute = BoxQp::new(3);
        for (r, &i) in ordre.iter().enumerate() {
            for (c, &j) in ordre.iter().enumerate() {
                permute.a[r][c] = a[i][j];
            }
            permute.b[r] = b[i];
            permute.lo[r] = lo[i];
            permute.hi[r] = hi[i];
        }
        let y = permute.solve();
        for (r, &i) in ordre.iter().enumerate() {
            assert!(
                (y[r] - x[i]).abs() < 1e-4 * (1.0 + x[i].abs()),
                "{x:?} contre {y:?}"
            );
        }
    }

    #[test]
    fn des_bornes_egales_ou_une_diagonale_nulle_laissent_la_variable_a_zero() {
        let p = probleme(
            &[&[1.0, 0.0], &[0.0, 0.0]],
            &[-1.0, -1.0],
            &[0.0, 0.0],
            &[0.0, 5.0],
        );
        let x = p.solve();
        assert_eq!((x[0], x[1]), (0.0, 0.0));
    }

    #[test]
    fn la_solution_est_la_meme_au_bit_pres_d_une_fois_a_l_autre() {
        let p = probleme(
            &[&[0.093, 0.082], &[0.082, 0.093]],
            &[0.4, 0.35],
            &[-3.0, -3.0],
            &[0.0, 0.0],
        );
        let (x, y) = (p.solve(), p.solve());
        assert_eq!(x.map(f32::to_bits), y.map(f32::to_bits));
    }
}
