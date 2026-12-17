//! Types de forces environnementales déclaratives (§10.6).

use ax_math::Vec3;

/// Le fluide d'une dimension, pour la flottabilité (§10.6).
///
/// Modèle simple : une surface **plate** au niveau `surface_y` et une densité
/// uniforme. La présence réelle de l'eau, par bloc, viendra du fournisseur de
/// collision du monde (C-38) ; ce niveau plat suffit à porter le modèle de
/// flottabilité, dont le volume immergé est de toute façon approché par les huit
/// coins de l'AABB d'un corps.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FluidEnvironment {
    /// Altitude de la surface du fluide, en blocs. Un point d'altitude
    /// inférieure est immergé.
    pub surface_y: f32,
    /// Masse volumique du fluide, en kg/m³ (eau douce ≈ 1000).
    pub density: f32,
}

/// Masse volumique de l'air au niveau de la mer, en kg/m³ (§10.6, terme ρ de la traînée) : celle d'une dimension qui ne
/// déclare pas son air (ADR-214 D1). Valeur physique standard, non un chiffre de performance.
pub const STANDARD_AIR_DENSITY: f32 = 1.225;

/// L'air déclaré d'une dimension (ADR-214 D1, CAP-83) : `ρ(y) = density · exp(−(y − reference_y) / scale_height)`, `y`
/// en blocs du monde (1 bloc = 1 m).
///
/// Une dimension qui ne le déclare pas garde l'air d'avant ADR-214, [`STANDARD_AIR_DENSITY`] partout, au bit près.
/// `temperature` est celle de l'air au niveau de référence, sans gradient (ADR-214 D1) : le natif la garde pour les lois
/// qui la liront (moteur, air chaud), Java la lit pour ses sources.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AirEnvironment {
    /// Masse volumique au niveau de référence, en kg/m³, positive ou nulle.
    pub density: f32,
    /// Altitude de référence, en blocs du monde.
    pub reference_y: f32,
    /// Hauteur d'échelle, en blocs, strictement positive.
    pub scale_height: f32,
    /// Température de l'air au niveau de référence, en K, strictement positive.
    pub temperature: f32,
}

impl AirEnvironment {
    /// Borne haute de la masse volumique et de la hauteur d'échelle acceptées (ADR-214 D3, « Bornes »).
    pub const MAX_VALUE: f32 = 1.0e4;

    /// Vrai si chaque champ est fini et dans ses bornes : densité dans [0 ; 10⁴], hauteur d'échelle dans ]0 ; +∞[,
    /// température dans ]0 ; 10⁴]. Le natif refuse le reste (compte `sanitized`) ; Java l'a déjà refusé et nommé.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        self.density.is_finite()
            && (0.0..=Self::MAX_VALUE).contains(&self.density)
            && self.reference_y.is_finite()
            && self.scale_height.is_finite()
            && self.scale_height > 0.0
            && self.temperature.is_finite()
            && self.temperature > 0.0
            && self.temperature <= Self::MAX_VALUE
    }

    /// La masse volumique de l'air à l'altitude `world_y` (blocs du monde), en kg/m³.
    #[must_use]
    pub fn density_at(&self, world_y: f64) -> f32 {
        let height = (world_y - f64::from(self.reference_y)) as f32;
        self.density * det_exp(-height / self.scale_height)
    }
}

/// La masse volumique de l'air au point d'altitude `world_y` : celle de l'air déclaré, ou [`STANDARD_AIR_DENSITY`] sans
/// déclaration (ADR-214 D1).
#[must_use]
pub fn air_density_at(air: Option<&AirEnvironment>, world_y: f64) -> f32 {
    air.map_or(STANDARD_AIR_DENSITY, |air| air.density_at(world_y))
}

/// `exp(x)` en `f32` par les seules opérations exactes d'IEEE 754 (R-510, ADR-214 D12) : l'`expf` de la bibliothèque de
/// la plateforme n'est pas le même sous Linux et sous Windows, et la densité de l'air entre dans la physique que le
/// client prédit. Réduction `x = k·ln 2 + r`, `|r| ≤ ln 2 / 2`, `ln 2` en deux parties (celles de Cephes, dont la
/// première est exacte en peu de bits), puis le polynôme de Taylor de degré 7 de `exp(r)`, dont le reste est sous
/// 1,3·10⁻⁷ en relatif, et `2^k` posé en bits. `x` est borné à [−87 ; 88], où `2^k` reste un `f32` normal : en deçà la
/// densité vaut moins de 10⁻³⁷ de la référence, au-delà elle passerait l'infini.
#[must_use]
pub fn det_exp(x: f32) -> f32 {
    const LN2_HI: f32 = 0.693_359_4;
    const LN2_LO: f32 = -2.121_944_4e-4;
    if x.is_nan() {
        return x;
    }
    let x = x.clamp(-87.0, 88.0);
    let k = (x * std::f32::consts::LOG2_E + 0.5).floor();
    let r = (x - k * LN2_HI) - k * LN2_LO;
    let p = 1.0
        + r * (1.0
            + r * (1.0 / 2.0
                + r * (1.0 / 6.0
                    + r * (1.0 / 24.0
                        + r * (1.0 / 120.0 + r * (1.0 / 720.0 + r * (1.0 / 5040.0)))))));
    // k est entier dans [−126 ; 127] : l'exposant biaisé reste dans [1 ; 254].
    let biased = (k as i32 + 127) as u32;
    p * f32::from_bits(biased << 23)
}

/// Un volume de fluide **localisé**, produit par le fournisseur de collision du monde
/// (C-38, R-642) : une boîte d'eau (ou autre fluide) en coordonnées **locales** du monde
/// physique, avec sa densité.
///
/// Les fluides sont des **volumes de flottabilité** — des « capteurs » : ils ne
/// collisionnent pas solidement, ils portent et freinent les corps qui les traversent.
/// Le volume immergé d'un corps y est approché par l'échantillonnage des **huit coins de
/// son AABB** (§10.6) : chaque coin dans un volume compte pour un huitième du corps. Le
/// modèle est explicitement approximatif et assumé comme tel.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FluidVolume {
    /// Coin bas (min) de la boîte, en blocs (coords locales du monde physique).
    pub min: Vec3,
    /// Coin haut (max) de la boîte, en blocs (coords locales du monde physique).
    pub max: Vec3,
    /// Masse volumique du fluide, en kg/m³ (eau douce ≈ 1000). Strictement positive.
    pub density: f32,
}

impl FluidVolume {
    /// Vrai si le point (coords locales) est dans la boîte, bornes incluses.
    #[must_use]
    pub fn contains(&self, p: Vec3) -> bool {
        p.x >= self.min.x
            && p.x <= self.max.x
            && p.y >= self.min.y
            && p.y <= self.max.y
            && p.z >= self.min.z
            && p.z <= self.max.z
    }
}

/// Une surface portante déclarée sur un corps (§10.6, R-1000).
///
/// C'est ce qui rend avions et bateaux possibles **sans système dédié** : une
/// aile, une voile, un empennage sont des surfaces portantes, pas des systèmes.
/// Un corps peut en porter plusieurs.
///
/// # Modèle de portance
///
/// Le §10.6 fixe la **magnitude** de la portance, `0.5·ρ·Cl·A·|v|²`, mais pas sa
/// **direction**. Le moteur la choisit ainsi : la portance est perpendiculaire à
/// la vitesse relative au point de la surface, dans la direction de la composante
/// de la normale orthogonale à cet écoulement. Une surface dont la normale est
/// alignée avec l'écoulement (de profil) ne porte pas ; une surface qui lui fait
/// face porte au maximum. `Cl` reste un coefficient déclaré constant — le modèle
/// ne le fait pas varier avec l'incidence. La force s'applique **au point** de la
/// surface, créant donc le moment qui fait tanguer, rouler et virer.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LiftSurface {
    /// Point d'application, en coordonnées locales du corps (blocs).
    pub local_point: Vec3,
    /// Normale de la surface, en coordonnées locales (normalisée à l'usage).
    pub local_normal: Vec3,
    /// Aire de référence, en m².
    pub area: f32,
    /// Coefficient de portance `Cl`.
    pub lift_coefficient: f32,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn adr214_det_exp_suit_exp_a_l_arrondi_pres() {
        let mut x = -87.0_f32;
        while x <= 88.0 {
            let attendu = f64::from(x).exp();
            let ecart = ((f64::from(det_exp(x)) - attendu) / attendu).abs();
            assert!(ecart < 4.0e-7, "exp({x}) : écart relatif {ecart}");
            x += 0.013_7;
        }
        assert_eq!(det_exp(0.0), 1.0);
        assert!(det_exp(f32::NAN).is_nan());
        assert!(det_exp(-1.0e6) > 0.0, "borné, jamais nul ni sous-normal");
        assert!(det_exp(1.0e6).is_finite(), "borné, jamais infini");
    }

    #[test]
    fn adr214_densite_de_l_air_selon_l_altitude() {
        let air = AirEnvironment {
            density: 1.225,
            reference_y: 63.0,
            scale_height: 8500.0,
            temperature: 288.15,
        };
        assert_eq!(
            air.density_at(63.0),
            1.225,
            "au niveau de référence, la densité déclarée"
        );
        for y in [-64.0_f64, 0.0, 200.0, 320.0, 8563.0] {
            let attendu = 1.225 * (-(y - 63.0) / 8500.0).exp();
            let lu = f64::from(air.density_at(y));
            assert!(
                ((lu - attendu) / attendu).abs() < 1.0e-6,
                "ρ({y}) = {lu}, attendu {attendu}"
            );
        }
        assert!(
            air.density_at(320.0) < air.density_at(63.0),
            "l'air s'allège en montant"
        );
        assert!(
            air.density_at(-64.0) > air.density_at(63.0),
            "et s'alourdit en descendant"
        );
        // Sans air déclaré, la constante d'avant, au bit près, à toute altitude.
        for y in [-64.0, 63.0, 1.0e6] {
            assert_eq!(air_density_at(None, y).to_bits(), 1.225_f32.to_bits());
        }
    }

    #[test]
    fn adr214_air_hors_bornes_refuse() {
        let ok = AirEnvironment {
            density: 1.225,
            reference_y: 63.0,
            scale_height: 8500.0,
            temperature: 288.15,
        };
        assert!(ok.is_valid());
        assert!(
            AirEnvironment { density: 0.0, ..ok }.is_valid(),
            "le vide est un air"
        );
        assert!(!AirEnvironment {
            density: -0.1,
            ..ok
        }
        .is_valid());
        assert!(!AirEnvironment {
            density: 1.0e4 + 1.0,
            ..ok
        }
        .is_valid());
        assert!(!AirEnvironment {
            scale_height: 0.0,
            ..ok
        }
        .is_valid());
        assert!(!AirEnvironment {
            scale_height: f32::INFINITY,
            ..ok
        }
        .is_valid());
        assert!(!AirEnvironment {
            temperature: 0.0,
            ..ok
        }
        .is_valid());
        assert!(!AirEnvironment {
            temperature: 1.0e4 + 1.0,
            ..ok
        }
        .is_valid());
        assert!(!AirEnvironment {
            reference_y: f32::NAN,
            ..ok
        }
        .is_valid());
    }
}
