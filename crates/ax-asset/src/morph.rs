//! Les cibles de forme d'un asset pendant sa compilation (14.8, R-1261, ADR-247).
//!
//! Une cible déplace des sommets : `POSITION` et `NORMAL` de `primitives[].targets[]` en glTF. Les passes de la compilation
//! fusionnent, dédoublent et ajoutent des sommets ; chacune doit emporter les déplacements avec eux. Chaque sommet porte donc un
//! seul nombre, le rang de sa **ligne** dans [`MorphPool`] : une passe le recopie comme n'importe quel autre attribut.
//!
//! Une ligne a un déplacement par cible, et deux lignes de même contenu sont la même : deux sommets se bougent pareil si, et
//! seulement si, leur rang est égal. La ligne 0 ne bouge rien. Un asset sans cible n'a ni ligne ni rang, et ne paie rien.

use std::collections::BTreeMap;

/// Ce qu'une cible fait d'un sommet, à plein poids.
#[derive(Debug, Default, Clone, Copy, PartialEq)]
pub struct MorphDelta {
    /// Déplacement de la position, en mètres.
    pub position: [f32; 3],
    /// Déplacement de la normale.
    pub normal: [f32; 3],
}

impl MorphDelta {
    /// Vrai si la cible laisse ce sommet où il est.
    #[must_use]
    pub fn is_zero(&self) -> bool {
        self.position
            .iter()
            .chain(&self.normal)
            .all(|value| *value == 0.0)
    }

    /// Les bits de ses six nombres, les deux zéros confondus.
    fn bits(&self) -> [u32; 6] {
        let [a, b, c] = self.position;
        let [d, e, f] = self.normal;
        [a, b, c, d, e, f].map(|value| if value == 0.0 { 0 } else { value.to_bits() })
    }
}

/// Les cibles d'un asset, et les lignes que ses sommets désignent.
#[derive(Debug, Default, Clone, PartialEq)]
pub struct MorphPool {
    names: Vec<String>,
    /// Une ligne après l'autre, un déplacement par cible.
    rows: Vec<MorphDelta>,
    known: BTreeMap<Vec<[u32; 6]>, u32>,
}

/// La ligne d'un sommet que rien ne bouge.
pub const REST_ROW: u32 = 0;

impl MorphPool {
    /// Les lignes de ces cibles ; aucune cible, aucune ligne.
    #[must_use]
    pub fn new(names: Vec<String>) -> Self {
        let mut pool = Self {
            names,
            ..Self::default()
        };
        if !pool.names.is_empty() {
            let rest = vec![MorphDelta::default(); pool.names.len()];
            pool.intern(&rest);
        }
        pool
    }

    /// Le nom de chaque cible, dans l'ordre du document.
    #[must_use]
    pub fn names(&self) -> &[String] {
        &self.names
    }

    /// Le déplacement que chaque cible donne à un sommet de cette ligne.
    #[must_use]
    pub fn row(&self, row: u32) -> &[MorphDelta] {
        let stride = self.names.len();
        &self.rows[row as usize * stride..(row as usize + 1) * stride]
    }

    /// Le rang de la ligne qui porte ces déplacements, créée à sa première demande.
    ///
    /// # Panics
    ///
    /// Si `deltas` n'a pas un déplacement par cible.
    pub fn intern(&mut self, deltas: &[MorphDelta]) -> u32 {
        assert_eq!(deltas.len(), self.names.len(), "un déplacement par cible");
        let key: Vec<[u32; 6]> = deltas.iter().map(MorphDelta::bits).collect();
        let next = (self.rows.len() / self.names.len().max(1)) as u32;
        let row = *self.known.entry(key).or_insert(next);
        if row == next {
            self.rows.extend_from_slice(deltas);
        }
        row
    }

    /// Passe chaque déplacement par `turn`, et sa position à l'échelle : l'asset change de repère (R-871), les rangs restent.
    pub fn reframe(&mut self, turn: impl Fn([f32; 3]) -> [f32; 3], scale: f32) {
        for delta in &mut self.rows {
            delta.position = turn(delta.position).map(|value| value * scale);
            delta.normal = turn(delta.normal);
        }
        self.known.clear();
        let stride = self.names.len().max(1);
        for (row, deltas) in self.rows.chunks_exact(stride).enumerate() {
            let key = deltas.iter().map(MorphDelta::bits).collect();
            self.known.entry(key).or_insert(row as u32);
        }
    }

    /// Le rang de la ligne à la fraction `t` du chemin de la ligne `a` à la ligne `b`.
    pub fn between(&mut self, a: u32, b: u32, t: f64) -> u32 {
        if a == b {
            return a;
        }
        let mix = |x: [f32; 3], y: [f32; 3]| {
            [0, 1, 2].map(|k| (f64::from(x[k]) * (1.0 - t) + f64::from(y[k]) * t) as f32)
        };
        let deltas: Vec<MorphDelta> = self
            .row(a)
            .iter()
            .zip(self.row(b))
            .map(|(x, y)| MorphDelta {
                position: mix(x.position, y.position),
                normal: mix(x.normal, y.normal),
            })
            .collect();
        self.intern(&deltas)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn delta(x: f32, n: f32) -> MorphDelta {
        MorphDelta {
            position: [x, 0.0, 0.0],
            normal: [0.0, n, 0.0],
        }
    }

    #[test]
    fn t1700_deux_lignes_de_meme_contenu_sont_la_meme() {
        let mut pool = MorphPool::new(vec!["a".into(), "b".into()]);
        assert_eq!(pool.intern(&[delta(0.0, 0.0), delta(-0.0, 0.0)]), REST_ROW);
        let one = pool.intern(&[delta(1.0, 0.0), delta(0.0, 0.5)]);
        assert_ne!(one, REST_ROW);
        assert_eq!(pool.intern(&[delta(1.0, 0.0), delta(0.0, 0.5)]), one);
        assert_ne!(
            pool.intern(&[delta(0.0, 0.5), delta(1.0, 0.0)]),
            one,
            "l'ordre des cibles compte"
        );
        assert_eq!(pool.row(one), [delta(1.0, 0.0), delta(0.0, 0.5)]);
        assert!(pool.row(REST_ROW).iter().all(MorphDelta::is_zero));
    }

    #[test]
    fn t1700_une_ligne_se_mele_a_une_autre() {
        let mut pool = MorphPool::new(vec!["a".into()]);
        let far = pool.intern(&[delta(2.0, 1.0)]);
        let near = pool.between(REST_ROW, far, 0.25);
        assert_eq!(pool.row(near), [delta(0.5, 0.25)]);
        assert_eq!(pool.between(far, far, 0.3), far);
    }

    #[test]
    fn t1700_changer_de_repere_garde_les_rangs() {
        let mut pool = MorphPool::new(vec!["a".into()]);
        let row = pool.intern(&[delta(2.0, 1.0)]);
        pool.reframe(|v| [v[0], v[2], -v[1]], 0.5);
        assert_eq!(pool.row(row)[0].position, [1.0, 0.0, 0.0], "à l'échelle");
        assert_eq!(
            pool.row(row)[0].normal,
            [0.0, 0.0, -1.0],
            "tournée, pas à l'échelle"
        );
        let turned = pool.row(row).to_vec();
        assert_eq!(pool.intern(&turned), row);
        assert_ne!(pool.intern(&[delta(9.0, 0.0)]), row);
    }

    #[test]
    fn t1700_sans_cible_rien_n_est_tenu() {
        let pool = MorphPool::new(Vec::new());
        assert!(pool.names().is_empty() && pool.rows.is_empty() && pool.known.is_empty());
    }
}
