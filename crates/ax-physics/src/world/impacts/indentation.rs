//! L'indentation plastique à pression constante (13.3bis, R-1155 à R-1158) et l'équilibre d'une charge tenue (ADR-235
//! D3, D4), en fonctions pures. `+ - * / sqrt` seulement.
//!
//! ```text
//! V = E / H             d = sqrt(V / (pi * R))          A = 2 * sqrt(pi * R * V)
//! d_eq = max(0, F / H - A0) / (2 * pi * R)              E(d) = H * pi * R * d^2
//! ```

use core::f32::consts::PI;

/// Plus petite pression d'écoulement admise, en pascals (13.3bis).
pub(crate) const MIN_HARDNESS: f32 = 1.0e5;
/// Plus grande pression d'écoulement admise, en pascals.
pub(crate) const MAX_HARDNESS: f32 = 1.0e11;
/// Plus petite épaisseur admise, en mètres : elle donne `R_min` et `A_min`, qui ne s'annulent donc jamais (R-1158).
pub(crate) const MIN_THICKNESS: f32 = 1.0e-4;
/// Plus grand rayon d'indenteur, en mètres : celui du format du réseau (ADR-232).
pub(crate) const MAX_RADIUS: f32 = 1024.0;

/// Ce qui borne l'empreinte d'une pièce : sa tôle et sa taille.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Bounds {
    /// Épaisseur apparente, en mètres.
    pub thickness: f32,
    /// Plus petite demi-dimension de la boîte frappée, en mètres.
    pub smallest_half: f32,
    /// Aire projetée de la boîte frappée sur le plan de contact, en mètres carrés.
    pub projected_area: f32,
}

impl Bounds {
    fn thickness(&self) -> f32 {
        finite_or(self.thickness, MIN_THICKNESS).max(MIN_THICKNESS)
    }

    /// `[R_min, R_max]`.
    pub(crate) fn radius(&self) -> (f32, f32) {
        let low = (self.thickness() * 0.5).min(MAX_RADIUS);
        let high = finite_or(self.smallest_half, MAX_RADIUS).min(MAX_RADIUS);
        (low, high.max(low))
    }

    /// `[A_min, A_max]`.
    pub(crate) fn area(&self) -> (f32, f32) {
        let low = (self.thickness() * self.thickness()).min(MAX_RADIUS * MAX_RADIUS);
        let high =
            finite_or(self.projected_area, MAX_RADIUS * MAX_RADIUS).min(MAX_RADIUS * MAX_RADIUS);
        (low, high.max(low))
    }
}

fn finite_or(value: f32, fallback: f32) -> f32 {
    if value.is_finite() {
        value
    } else {
        fallback
    }
}

/// La forme de l'indenteur (R-1156).
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) enum Nature {
    /// Ni pointe ni large appui.
    Plain,
    /// Une pointe : le rayon est divisé par ce facteur, dans `[1, 64]`.
    Sharp(f32),
    /// Un appui large : le rayon est multiplié par ce facteur, dans `[1, 16]`.
    Blunt(f32),
}

/// `R_eff` : le rayon de référence, élargi à celui du disque de même aire que l'empreinte, puis la nature, puis les
/// bornes de la pièce.
pub(crate) fn effective_radius(
    reference: f32,
    footprint: f32,
    nature: Nature,
    bounds: &Bounds,
) -> f32 {
    let disc = (finite_or(footprint, 0.0).max(0.0) / PI).sqrt();
    let base = finite_or(reference, 0.0).max(disc);
    let shaped = match nature {
        Nature::Plain => base,
        Nature::Sharp(factor) => base / finite_or(factor, 1.0).clamp(1.0, 64.0),
        Nature::Blunt(factor) => base * finite_or(factor, 1.0).clamp(1.0, 16.0),
    };
    let (low, high) = bounds.radius();
    shaped.clamp(low, high)
}

/// La pression d'écoulement bornée ; une valeur non finie vaut la borne haute, qui ne marque pas.
pub(crate) fn bounded_hardness(hardness: f32) -> f32 {
    finite_or(hardness, MAX_HARDNESS).clamp(MIN_HARDNESS, MAX_HARDNESS)
}

/// Une empreinte.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Indentation {
    /// Enfoncement, en mètres.
    pub depth: f32,
    /// Aire de contact, en mètres carrés.
    pub area: f32,
    /// L'enfoncement dépassait la moitié du rayon et y a été ramené (H-I3).
    pub clamped: bool,
}

/// L'empreinte que creuse `energy` joules ; `None` si l'énergie est négative ou non finie (`E-8020`).
///
/// `radius` et `hardness` sortent d'[`effective_radius`] et de [`bounded_hardness`] : ni l'un ni l'autre ne s'annule.
pub(crate) fn indent(
    energy: f32,
    hardness: f32,
    radius: f32,
    bounds: &Bounds,
) -> Option<Indentation> {
    if !energy.is_finite() || energy < 0.0 {
        return None;
    }
    let volume = energy / hardness;
    let depth = (volume / (PI * radius)).sqrt();
    let clamped = depth > radius * 0.5;
    let (depth, area) = if clamped {
        (radius * 0.5, PI * radius * radius)
    } else {
        (depth, 2.0 * (PI * radius * volume).sqrt())
    };
    let (low, high) = bounds.area();
    Some(Indentation {
        depth,
        area: area.clamp(low, high),
        clamped,
    })
}

/// La profondeur où `force` newtons, tenus sur une empreinte de `footprint` m², cessent de s'enfoncer (ADR-235 D4).
pub(crate) fn equilibrium_depth(force: f32, hardness: f32, footprint: f32, radius: f32) -> f32 {
    if !force.is_finite() || force <= 0.0 {
        return 0.0;
    }
    ((force / hardness - footprint).max(0.0) / (2.0 * PI * radius)).min(radius * 0.5)
}

/// L'énergie qui creuse `depth` mètres : l'inverse d'[`indent`].
pub(crate) fn energy_for_depth(depth: f32, hardness: f32, radius: f32) -> f32 {
    hardness * PI * radius * depth * depth
}

/// La profondeur que creuse `energy` : l'inverse d'[`energy_for_depth`], sans borne.
pub(crate) fn depth_for_energy(energy: f32, hardness: f32, radius: f32) -> f32 {
    (energy / (hardness * PI * radius)).sqrt()
}

/// Les parts de deux côtés, de dureté `a` et `b` : la plus tendre prend la plus grande, leur somme vaut 1 (ADR-235 D2).
pub(crate) fn shares(a: f32, b: f32) -> (f32, f32) {
    let (a, b) = (bounded_hardness(a), bounded_hardness(b));
    let first = b / (a + b);
    (first, 1.0 - first)
}

#[cfg(test)]
mod tests {
    use super::*;

    const TOLE: Bounds = Bounds {
        thickness: 0.002,
        smallest_half: 1.0,
        projected_area: 4.0,
    };

    /// Une grandeur et ses exposants (kg, m, s) : T-830b recalcule le modèle avec ses unités.
    #[derive(Clone, Copy, Debug)]
    struct Q(f64, [f64; 3]);
    impl Q {
        fn fois(self, o: Q) -> Q {
            Q(self.0 * o.0, core::array::from_fn(|i| self.1[i] + o.1[i]))
        }
        fn sur(self, o: Q) -> Q {
            Q(self.0 / o.0, core::array::from_fn(|i| self.1[i] - o.1[i]))
        }
        fn racine(self) -> Q {
            Q(self.0.sqrt(), self.1.map(|e| e / 2.0))
        }
        fn moins(self, o: Q) -> Q {
            assert_eq!(
                self.1, o.1,
                "on ne retranche que des grandeurs de même unité"
            );
            Q(self.0 - o.0, self.1)
        }
    }
    const M: [f64; 3] = [0.0, 1.0, 0.0];
    const M2: [f64; 3] = [0.0, 2.0, 0.0];
    const M3: [f64; 3] = [0.0, 3.0, 0.0];
    const PA: [f64; 3] = [1.0, -1.0, -2.0];
    const J: [f64; 3] = [1.0, 2.0, -2.0];
    const N: [f64; 3] = [1.0, 1.0, -2.0];

    fn proche(obtenu: f32, attendu: f64) {
        let ecart = (f64::from(obtenu) - attendu).abs() / attendu.abs().max(1e-30);
        assert!(ecart < 1e-5, "{obtenu} pour {attendu}");
    }

    #[test]
    fn t1342_chaque_grandeur_a_son_unite() {
        let (e, h, r) = (Q(800.0, J), Q(3.0e5, PA), Q(0.3, M));
        let pi = Q(core::f64::consts::PI, [0.0; 3]);
        let deux = Q(2.0, [0.0; 3]);
        let v = e.sur(h);
        assert_eq!(v.1, M3);
        let d = v.sur(pi.fois(r)).racine();
        assert_eq!(d.1, M);
        let a = deux.fois(pi.fois(r).fois(v).racine());
        assert_eq!(a.1, M2);
        assert_eq!(e.sur(a.fois(Q(0.002, M))).1, PA, "sigma");
        let creux = indent(800.0, 3.0e5, 0.3, &TOLE).unwrap();
        assert!(!creux.clamped);
        proche(creux.depth, d.0);
        proche(creux.area, a.0);

        // La charge tenue : une force sur une dureté est une aire.
        let (f, a0) = (Q(4000.0, N), Q(0.004, M2));
        let eq = f.sur(h).moins(a0).sur(deux.fois(pi).fois(r));
        assert_eq!(eq.1, M);
        proche(equilibrium_depth(4000.0, 3.0e5, 0.004, 0.3), eq.0);
        let travail = h.fois(pi).fois(r).fois(eq).fois(eq);
        assert_eq!(travail.1, J);
        proche(energy_for_depth(eq.0 as f32, 3.0e5, 0.3), travail.0);
    }

    #[test]
    fn t1342_sans_energie_rien_ne_s_enfonce() {
        let creux = indent(0.0, 7.5e8, 0.05, &TOLE).unwrap();
        assert_eq!(creux.depth, 0.0);
        assert_eq!(creux.area, 0.002 * 0.002);
        assert!(!creux.clamped);
    }

    #[test]
    fn t1342_un_faible_choc_marque_a_peine() {
        let creux = indent(5.1, 7.5e8, 0.05, &TOLE).unwrap();
        assert!(creux.depth > 0.0 && creux.depth < 0.05 * 0.05);
        assert!(creux.area > 4.0e-6 && creux.area < 4.0);
    }

    #[test]
    fn t1342_l_empreinte_croit_comme_la_racine_de_l_energie() {
        let premier = indent(10.0, 7.5e8, 0.05, &TOLE).unwrap();
        let mut avant = premier;
        for pas in 1..20 {
            let facteur = 1.0 + pas as f32;
            let creux = indent(10.0 * facteur, 7.5e8, 0.05, &TOLE).unwrap();
            assert!(creux.depth > avant.depth && creux.area > avant.area);
            let attendu = facteur.sqrt();
            assert!((creux.depth / premier.depth / attendu - 1.0).abs() < 0.01);
            assert!((creux.area / premier.area / attendu - 1.0).abs() < 0.01);
            avant = creux;
        }
    }

    #[test]
    fn t1342_un_choc_enorme_est_borne_et_se_dit() {
        let creux = indent(1.0e9, 7.5e8, 0.05, &TOLE).unwrap();
        assert!(creux.clamped);
        assert_eq!(creux.depth, 0.025);
        assert_eq!(creux.area, PI * 0.05 * 0.05);
        // Juste sous la borne, rien n'est ramené.
        let limite = energy_for_depth(0.0249, 7.5e8, 0.05);
        assert!(!indent(limite, 7.5e8, 0.05, &TOLE).unwrap().clamped);
        for fausse in [-1.0, f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
            assert!(indent(fausse, 7.5e8, 0.05, &TOLE).is_none());
        }
        // Une petite pièce borne l'aire.
        let etroite = Bounds {
            projected_area: 0.001,
            ..TOLE
        };
        assert_eq!(indent(1.0e9, 7.5e8, 0.05, &etroite).unwrap().area, 0.001);
    }

    /// Un générateur congruentiel : l'essai rejoue les mêmes tirages partout.
    fn tirage(etat: &mut u64) -> f32 {
        *etat = etat
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        ((*etat >> 40) as f32) / ((1u32 << 24) as f32)
    }

    #[test]
    fn t1342_dix_mille_tirages_restent_finis() {
        let mut etat = 7;
        let speciales = [0.0, -1.0, f32::NAN, f32::INFINITY, f32::MIN_POSITIVE, 1e30];
        let valeur = |etat: &mut u64, echelle: f32| {
            let choix = tirage(etat);
            if choix < 0.3 {
                speciales[(choix / 0.05) as usize % speciales.len()]
            } else {
                tirage(etat) * echelle
            }
        };
        for _ in 0..10_000 {
            let bounds = Bounds {
                thickness: valeur(&mut etat, 0.1),
                smallest_half: valeur(&mut etat, 4.0),
                projected_area: valeur(&mut etat, 16.0),
            };
            let nature = match (tirage(&mut etat) * 3.0) as u32 {
                0 => Nature::Plain,
                1 => Nature::Sharp(valeur(&mut etat, 80.0)),
                _ => Nature::Blunt(valeur(&mut etat, 20.0)),
            };
            let radius = effective_radius(
                valeur(&mut etat, 2.0),
                valeur(&mut etat, 9.0),
                nature,
                &bounds,
            );
            let (r_min, r_max) = bounds.radius();
            assert!(radius.is_finite() && radius >= r_min && radius <= r_max && r_min > 0.0);
            let hardness = bounded_hardness(valeur(&mut etat, 2.0e11));
            assert!((MIN_HARDNESS..=MAX_HARDNESS).contains(&hardness));
            let creux = indent(tirage(&mut etat) * 1.0e9, hardness, radius, &bounds).unwrap();
            let (a_min, a_max) = bounds.area();
            assert!(creux.depth.is_finite() && creux.depth <= radius * 0.5);
            assert!(creux.area.is_finite() && creux.area >= a_min && creux.area <= a_max);
            assert!(a_min > 0.0);
            let eq = equilibrium_depth(valeur(&mut etat, 1e8), hardness, 0.01, radius);
            assert!(eq.is_finite() && (0.0..=radius * 0.5).contains(&eq));
        }
    }

    #[test]
    fn t1343_une_pointe_perce_et_un_plat_etale() {
        let rayon = |nature| effective_radius(0.1, 0.0, nature, &TOLE);
        let creux = |nature| indent(500.0, 3.0e6, rayon(nature), &TOLE).unwrap();
        assert_eq!(rayon(Nature::Sharp(8.0)), 0.1 / 8.0);
        assert_eq!(rayon(Nature::Blunt(2.0)), 0.2);
        let (pointe, simple, plat) = (
            creux(Nature::Sharp(2.0)),
            creux(Nature::Plain),
            creux(Nature::Blunt(2.0)),
        );
        assert!(pointe.depth > simple.depth && simple.depth > plat.depth);
        assert!(pointe.area < simple.area && simple.area < plat.area);
        // Les facteurs hors plage sont ramenés, jamais pris tels quels.
        assert_eq!(rayon(Nature::Sharp(0.1)), 0.1);
        assert_eq!(rayon(Nature::Sharp(1000.0)), 0.1 / 64.0);
        assert_eq!(rayon(Nature::Blunt(1000.0)), 1.0, "bornée par la pièce");
        // L'empreinte élargit le rayon.
        let large = effective_radius(0.05, PI * 0.25, Nature::Plain, &TOLE);
        assert!((large - 0.5).abs() < 1e-6);
    }

    #[test]
    fn t1344_le_plus_tendre_prend_plus_et_la_somme_reste_un() {
        let (tole, bloc) = shares(3.0e5, 7.5e8);
        assert!(tole > 0.999 && bloc < 0.001);
        assert_eq!(shares(2.0e8, 2.0e8), (0.5, 0.5));
        assert_eq!(shares(3.0e8, 1.0e8), (0.25, 0.75));
        for (a, b) in [(1.0, 1e30), (f32::NAN, 1e6), (0.0, 0.0), (4e7, 9e9)] {
            let (x, y) = shares(a, b);
            assert_eq!(x + y, 1.0);
            assert!((0.0..=1.0).contains(&x));
        }
    }

    #[test]
    fn t1350_une_charge_s_arrete_ou_l_aire_la_porte() {
        // 30 kN à 3e5 Pa demandent 0,1 m² ; l'empreinte en offre 0,04.
        let profondeur = equilibrium_depth(3.0e4, 3.0e5, 0.04, 0.5);
        assert!((profondeur - 0.06 / PI).abs() < 1e-6);
        assert_eq!(equilibrium_depth(3.0e4, 3.0e5, 0.1, 0.5), 0.0);
        assert_eq!(equilibrium_depth(3.0e4, 7.5e8, 0.04, 0.5), 0.0);
        assert_eq!(equilibrium_depth(1.0e9, 3.0e5, 0.0, 0.5), 0.25);
        assert_eq!(equilibrium_depth(f32::NAN, 3.0e5, 0.0, 0.5), 0.0);
        assert_eq!(equilibrium_depth(-5.0, 3.0e5, 0.0, 0.5), 0.0);
        let energie = energy_for_depth(profondeur, 3.0e5, 0.5);
        let creux = indent(energie, 3.0e5, 0.5, &TOLE).unwrap();
        assert!((creux.depth - profondeur).abs() < 1e-6);
        assert!((depth_for_energy(energie, 3.0e5, 0.5) - profondeur).abs() < 1e-6);
    }
}
