//! Types de forces environnementales déclaratives (§10.6).

use ax_math::{DVec3, Vec3};

/// Le fluide d'une dimension, pour la flottabilité (§10.6).
///
/// Modèle simple : une surface **plate** au niveau `surface_y` et une densité
/// uniforme. La présence réelle de l'eau, par bloc, viendra du fournisseur de
/// collision du monde (C-38) ; ce niveau plat couvre, sous lui, ce que les volumes
/// localisés laissent (ADR-213 D1).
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
/// Le volume d'un corps s'y partage en huit cellules, les octants de son emprise locale ;
/// chacune compte la part de son étendue verticale que le fluide couvre (§10.6, ADR-213
/// D1) : l'immersion est continue, et une boîte à plat s'enfonce de sa densité relative.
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

/// La durée d'un tick du serveur, en secondes : l'horloge des rafales avance de `tick × TICK_SECONDS` (ADR-214 D2).
pub const ENV_TICK_SECONDS: f64 = 1.0 / 20.0;

/// Les rafales d'une dimension (ADR-214 D2, CAP-89) : un **bruit de valeurs** sur un réseau entier de pas `length`
/// (blocs) dans l'espace et `period` (s) dans le temps. Chaque sommet `(i, j, k, n)` tire un vecteur d'un hachage entier
/// de la graine et de ses coordonnées ; un point s'interpole entre les seize sommets qui l'entourent par le lissage
/// `3t² − 2t³`. Le vecteur est mis à l'échelle de `amplitude` (m/s), sa composante verticale de `vertical` en plus, et
/// sa norme bornée à `amplitude`.
///
/// Aucune fonction transcendante ni table de hachage parcourue (R-510, R-1020) : le même point au même instant donne
/// les mêmes bits sur toute plateforme ; un rejeu qui retrouve l'instant retrouve la rafale.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Gusts {
    /// La plus grande vitesse d'une rafale, en m/s, de 0 à 10⁴.
    pub amplitude: f32,
    /// Le pas du réseau dans l'espace, en blocs, strictement positif.
    pub length: f32,
    /// Le pas du réseau dans le temps, en secondes, strictement positif.
    pub period: f32,
    /// La part verticale, de 0 (rafales horizontales) à 1.
    pub vertical: f32,
    /// La graine : deux dimensions de mêmes réglages et de graines différentes n'ont pas les mêmes rafales.
    pub seed: u32,
}

impl Gusts {
    /// Borne haute de l'amplitude (ADR-214 D3) et des deux pas.
    pub const MAX_VALUE: f32 = 1.0e4;

    /// Vrai si chaque champ est fini et dans ses bornes : amplitude dans [0 ; 10⁴], pas dans ]0 ; 10⁴], part verticale
    /// dans [0 ; 1]. Le natif refuse le reste (compte `sanitized`) ; Java l'a déjà refusé et nommé.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        let step = |value: f32| value.is_finite() && value > 0.0 && value <= Self::MAX_VALUE;
        self.amplitude.is_finite()
            && (0.0..=Self::MAX_VALUE).contains(&self.amplitude)
            && step(self.length)
            && step(self.period)
            && self.vertical.is_finite()
            && (0.0..=1.0).contains(&self.vertical)
    }

    /// La rafale au point `world` (blocs du monde) à l'instant `time` (s), en m/s.
    #[must_use]
    pub fn sample(&self, world: DVec3, time: f64) -> Vec3 {
        if self.amplitude == 0.0 {
            return Vec3::ZERO;
        }
        let length = f64::from(self.length);
        let (i, fx) = cell(world.x / length);
        let (j, fy) = cell(world.y / length);
        let (k, fz) = cell(world.z / length);
        let (n, ft) = cell(time / f64::from(self.period));
        let weights = [smooth(fx), smooth(fy), smooth(fz), smooth(ft)];
        let mut sum = Vec3::ZERO;
        for corner in 0..16u32 {
            let bit = |axis: u32| (corner >> axis) & 1;
            let mut weight = 1.0;
            for (axis, w) in weights.iter().enumerate() {
                weight *= if bit(axis as u32) == 0 { 1.0 - w } else { *w };
            }
            let value = lattice(
                self.seed,
                i + i64::from(bit(0)),
                j + i64::from(bit(1)),
                k + i64::from(bit(2)),
                n + i64::from(bit(3)),
            );
            sum += value * weight;
        }
        let scaled = Vec3::new(
            sum.x * self.amplitude,
            sum.y * self.amplitude * self.vertical,
            sum.z * self.amplitude,
        );
        let norm = scaled.length();
        if norm > self.amplitude {
            scaled * (self.amplitude / norm)
        } else {
            scaled
        }
    }
}

/// Le sommet entier sous `x` et la part de `x` au-delà, dans [0 ; 1[ : `floor` et une soustraction, exacts en `f64`.
fn cell(x: f64) -> (i64, f32) {
    let floor = x.floor();
    (floor as i64, (x - floor) as f32)
}

/// Le lissage `3t² − 2t³`, de dérivée nulle aux sommets.
fn smooth(t: f32) -> f32 {
    t * t * (3.0 - 2.0 * t)
}

/// Une étape de SplitMix64 : mélange entier, identique sur toute plateforme.
fn splitmix(mut x: u64) -> u64 {
    x = x.wrapping_add(0x9E37_79B9_7F4A_7C15);
    x = (x ^ (x >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x = (x ^ (x >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
    x ^ (x >> 31)
}

/// Le vecteur d'un sommet du réseau, chaque composante dans [−1 ; 1] : trois tranches de 21 bits du hachage, converties
/// sans arrondi (moins de 2²⁴) puis mises à l'échelle.
fn lattice(seed: u32, i: i64, j: i64, k: i64, n: i64) -> Vec3 {
    let mut h = splitmix(u64::from(seed));
    for coordinate in [i, j, k, n] {
        h = splitmix(h ^ coordinate as u64);
    }
    const MASK: u64 = (1 << 21) - 1;
    let unit = |bits: u64| (bits & MASK) as f32 * (2.0 / MASK as f32) - 1.0;
    Vec3::new(unit(h), unit(h >> 21), unit(h >> 42))
}

/// L'air autour d'un point, tel que les forces le lisent (ADR-214 D1 à D3) : le vent de la dimension et ses rafales, la
/// densité de l'air déclaré, la gravité, et les zones qu'un mod déclare par-dessus ; positions en coordonnées locales du
/// monde physique, ramenées au monde par son origine.
#[derive(Debug, Clone, Copy)]
pub(crate) struct AirField<'a> {
    /// Le vent uniforme, en m/s.
    pub wind: Vec3,
    /// L'air déclaré ; sans, l'air standard.
    pub air: Option<AirEnvironment>,
    /// Les rafales ; sans, aucune.
    pub gusts: Option<Gusts>,
    /// L'instant des rafales, en s.
    pub time: f64,
    /// L'origine du monde physique, en blocs du monde.
    pub origin: DVec3,
    /// La gravité de la dimension.
    pub gravity: Vec3,
    /// Les zones d'un mod, dans leur ordre (ADR-214 D3) ; vides, l'air d'avant au bit près.
    pub zones: &'a [crate::zones::EnvironmentZone],
}

impl AirField<'_> {
    /// Le vent au point local `local`, rafale et zones comprises, en m/s.
    pub fn wind_at(&self, local: Vec3) -> Vec3 {
        if !self.zones.is_empty() {
            return self.sample(local).wind;
        }
        match &self.gusts {
            Some(gusts) => self.wind + gusts.sample(self.origin + local.as_dvec3(), self.time),
            None => self.wind,
        }
    }

    /// La masse volumique de l'air au point local `local`, zones comprises, en kg/m³.
    pub fn density_at(&self, local: Vec3) -> f32 {
        if !self.zones.is_empty() {
            return self.sample(local).air_density;
        }
        air_density_at(self.air.as_ref(), self.origin.y + f64::from(local.y))
    }

    /// Tout l'environnement au point local `local`, zones comprises.
    pub fn sample(&self, local: Vec3) -> crate::zones::ZoneSample {
        let world = self.origin + local.as_dvec3();
        let base = crate::zones::ZoneBase {
            wind: self.wind,
            gust: self
                .gusts
                .as_ref()
                .map_or(Vec3::ZERO, |gusts| gusts.sample(world, self.time)),
            gravity: self.gravity,
            air_density: air_density_at(self.air.as_ref(), world.y),
            air_temperature: self
                .air
                .map_or(STANDARD_AIR_TEMPERATURE, |air| air.temperature),
        };
        crate::zones::sample_zones(self.zones, world, self.time, base)
    }
}

/// La température de l'air standard, en K, celle d'une dimension qui ne déclare pas son air (ADR-214 D1).
pub const STANDARD_AIR_TEMPERATURE: f32 = 288.15;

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

    fn rafales() -> Gusts {
        Gusts {
            amplitude: 4.0,
            length: 48.0,
            period: 6.0,
            vertical: 0.3,
            seed: 7,
        }
    }

    #[test]
    fn adr214_rafales_bornees_continues_et_reproductibles() {
        let g = rafales();
        assert!(g.is_valid());
        let mut differentes = 0;
        let mut avant = g.sample(DVec3::new(0.0, 64.0, 0.0), 0.0);
        for pas in 1..2000 {
            let t = f64::from(pas) * 0.05;
            let p = DVec3::new(
                f64::from(pas) * 0.7 - 300.0,
                64.0 + f64::from(pas % 50),
                -1.0e6,
            );
            let v = g.sample(p, t);
            assert!(v.length() <= 4.0 + 1e-5, "norme bornée : {v}");
            assert!(v.y.abs() <= 4.0 * 0.3 + 1e-5, "part verticale bornée : {v}");
            assert_eq!(
                v.to_array().map(f32::to_bits),
                g.sample(p, t).to_array().map(f32::to_bits)
            );
            if v != avant {
                differentes += 1;
            }
            avant = v;
        }
        assert!(
            differentes > 1900,
            "la rafale varie dans l'espace et le temps"
        );
        // Continue : un pas de 1 mm et de 1 ms ne la change presque pas.
        let p = DVec3::new(12.3, 70.1, -5.5);
        let d = g.sample(p, 3.0) - g.sample(p + DVec3::splat(0.001), 3.001);
        assert!(d.length() < 0.01, "continue : {d}");
        // Une autre graine, d'autres rafales ; une amplitude nulle, aucune.
        assert_ne!(g.sample(p, 3.0), Gusts { seed: 8, ..g }.sample(p, 3.0));
        assert_eq!(
            Gusts {
                amplitude: 0.0,
                ..g
            }
            .sample(p, 3.0),
            Vec3::ZERO
        );
        // Aux sommets mêmes, la valeur est celle du sommet : l'interpolation ne déborde pas.
        assert!(g.sample(DVec3::new(48.0, 96.0, -48.0), 12.0).length() <= 4.0 + 1e-5);
    }

    #[test]
    fn adr214_rafales_conformes_a_la_reference() {
        // Valeurs de référence calculées hors du crate (même algorithme, en f64) ; `Gusts.sample` de l'API Java les
        // retrouve aussi : le natif et les sources Java lisent la même rafale, à l'arrondi de f32 près.
        let g = rafales();
        for (p, t, attendu) in [
            (
                DVec3::new(10.5, 70.25, -33.0),
                12.35,
                [1.147_590_5_f32, 0.395_391_5, -0.615_632_6],
            ),
            (
                DVec3::new(-1000.0, 64.0, 2500.5),
                1234.5,
                [-0.381_279_8, -0.540_091_7, 0.984_765_5],
            ),
        ] {
            let v = g.sample(p, t);
            for (lu, ref_) in v.to_array().iter().zip(attendu) {
                assert!(
                    (lu - ref_).abs() < 2e-5,
                    "{p} à {t} : {v} contre {attendu:?}"
                );
            }
        }
    }

    #[test]
    fn adr214_rafales_hors_bornes_refusees() {
        let g = rafales();
        for faux in [
            Gusts {
                amplitude: -1.0,
                ..g
            },
            Gusts {
                amplitude: 2.0e4,
                ..g
            },
            Gusts { length: 0.0, ..g },
            Gusts {
                period: f32::NAN,
                ..g
            },
            Gusts { period: 2.0e4, ..g },
            Gusts { vertical: 1.5, ..g },
        ] {
            assert!(!faux.is_valid(), "{faux:?}");
        }
    }

    #[test]
    fn adr214_le_champ_d_air_ajoute_la_rafale_au_vent() {
        let champ = AirField {
            wind: Vec3::new(3.0, 0.0, 0.0),
            air: None,
            gusts: Some(rafales()),
            time: 2.5,
            origin: DVec3::new(1.0e6, 0.0, 0.0),
            gravity: Vec3::new(0.0, -9.81, 0.0),
            zones: &[],
        };
        let local = Vec3::new(5.0, 64.0, 2.0);
        assert_eq!(
            champ.wind_at(local),
            Vec3::new(3.0, 0.0, 0.0) + rafales().sample(DVec3::new(1.0e6 + 5.0, 64.0, 2.0), 2.5),
            "la rafale se lit au point du monde, origine comprise"
        );
        assert_eq!(
            AirField {
                gusts: None,
                ..champ
            }
            .wind_at(local),
            Vec3::new(3.0, 0.0, 0.0)
        );
        assert_eq!(champ.density_at(local), STANDARD_AIR_DENSITY);
    }
}
