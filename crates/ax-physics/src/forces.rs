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

/// `atan2(y, x)` en `f32` par les seules opérations exactes d'IEEE 754 (R-510, ADR-214 D12) : l'incidence d'une surface
/// portante (D4) entre dans la physique que le client prédit, et l'`atan2f` de la bibliothèque n'est pas la même sur
/// toute plateforme. Réduction au premier octant (`t = min/max` dans [0 ; 1]), puis autour de π/4 au-delà de
/// `tan(π/8)` (`t' = (t − 1)/(t + 1)`, `|t'| ≤ tan(π/8)`), et la série de `atan` jusqu'au degré 15, dont le reste est
/// sous 2·10⁻⁸ ; les quadrants se recomposent par symétries exactes. Rend 0 pour `(0, 0)` et NaN si un argument l'est.
#[must_use]
pub fn det_atan2(y: f32, x: f32) -> f32 {
    use std::f32::consts::{FRAC_PI_2, FRAC_PI_4, PI};
    const TAN_PI_8: f32 = 0.414_213_57;
    if y.is_nan() || x.is_nan() {
        return f32::NAN;
    }
    let (ay, ax) = (y.abs(), x.abs());
    if ay == 0.0 && ax == 0.0 {
        return 0.0;
    }
    let (num, den, swapped) = if ay > ax {
        (ax, ay, true)
    } else {
        (ay, ax, false)
    };
    // `den` est le plus grand des deux, non nul ; un infini donne 0 ou NaN, ramené à 0 (l'angle d'un axe).
    let t = num / den;
    let t = if t.is_finite() { t } else { 0.0 };
    let (base, u) = if t > TAN_PI_8 {
        (FRAC_PI_4, (t - 1.0) / (t + 1.0))
    } else {
        (0.0, t)
    };
    let u2 = u * u;
    let series = u
        * (1.0
            + u2 * (-1.0 / 3.0
                + u2 * (1.0 / 5.0
                    + u2 * (-1.0 / 7.0
                        + u2 * (1.0 / 9.0
                            + u2 * (-1.0 / 11.0 + u2 * (1.0 / 13.0 + u2 * (-1.0 / 15.0))))))));
    let mut angle = base + series;
    if swapped {
        angle = FRAC_PI_2 - angle;
    }
    if x < 0.0 {
        angle = PI - angle;
    }
    if y < 0.0 {
        -angle
    } else {
        angle
    }
}

/// Le profil d'une surface portante à incidence (ADR-214 D4, ADR-213 D5, CAP-17) : `cl` et `cd` selon l'incidence,
/// linéaires par morceaux. Java compile en cette table les paramètres d'un profil (`cl_alpha`, `alpha_zero`,
/// `stall_angle`, `cd0`, traînée induite) ou la reprend telle qu'un créateur l'écrit : le natif n'a qu'une loi.
#[derive(Debug, Clone, PartialEq)]
pub struct Foil {
    /// La corde de la surface, dans le repère de son corps : le −Z de son node, unitaire. L'envergure est
    /// `corde × normale`, que l'écoulement ne porte pas.
    pub local_chord: Vec3,
    /// La table, par incidence croissante dans [−π ; π] : incidence (rad), `cl`, `cd`. Au moins deux points ; au-delà
    /// de ses bornes, la valeur du bout.
    pub table: Vec<[f32; 3]>,
    /// L'incidence en deçà de laquelle la surface décroche, en rad.
    pub stall_low: f32,
    /// L'incidence au-delà de laquelle la surface décroche, en rad.
    pub stall_high: f32,
    /// La part du braquage qui décale l'incidence, dans [0 ; 1] : une gouverne n'est qu'une part de la surface.
    pub effectiveness: f32,
    /// Le braquage courant, en rad (un état : bloc d'état, réplication).
    pub deflection: f32,
    /// Le facteur de portance d'instance, `surface.<n>.lift` (CAP-96), dans [0 ; 4].
    pub lift_scale: f32,
    /// Le facteur de traînée d'instance, `surface.<n>.drag` (CAP-96), dans [0 ; 4].
    pub drag_scale: f32,
    /// Son rang parmi les surfaces de sa definition.
    pub rank: u16,
}

/// **La loi à incidence** d'une surface portante (ADR-214 D4, ADR-213 D5, CAP-17), pure et partagée par l'air et l'eau :
/// la force que rend un profil, au repère du monde, et ce qu'il a rendu (incidence, portance signée, décrochage).
///
/// - `area` : la surface, en m² ; `normal` et `chord` : sa normale (+Y de son node) et sa corde (−Z), unitaires, au
///   repère du monde ; l'envergure est `corde × normale`, et l'écoulement le long d'elle ne porte pas ;
/// - `relative` : la vitesse du point de la surface **relative au milieu** (l'air et son vent, ou l'eau), en m/s ;
/// - `density` : la masse volumique du milieu au point, en kg/m³.
///
/// L'incidence `α = atan2(−v·n, v·c)` (positive quand le milieu arrive du côté opposé à la normale, `det_atan2`, R-510)
/// est décalée de `effectiveness · deflection` ; portance `½·ρ·q²·A·cl(α)·lift_scale` selon `f × s` (perpendiculaire à
/// l'écoulement `f`, du côté de la normale pour `cl > 0`), traînée `½·ρ·q²·A·cd(α)·drag_scale` le long de `f`. Rend
/// `None` sans écoulement dans le plan, pour une aire nulle ou un repère dégénéré, ou une force non finie.
#[must_use]
pub fn foil_force_at(
    foil: &Foil,
    area: f32,
    normal: Vec3,
    chord: Vec3,
    relative: Vec3,
    density: f32,
) -> (Option<Vec3>, FoilReading) {
    let alpha_rest = foil.effectiveness * foil.deflection;
    let rest = FoilReading {
        alpha: alpha_rest,
        lift: 0.0,
        stalled: alpha_rest < foil.stall_low || alpha_rest > foil.stall_high,
    };
    let span = chord.cross(normal).normalize_or_zero();
    if area <= 0.0 || normal == Vec3::ZERO || chord == Vec3::ZERO || span == Vec3::ZERO {
        return (None, rest);
    }
    let in_plane = relative - span * relative.dot(span);
    let speed_sq = in_plane.length_squared();
    if speed_sq <= f32::EPSILON {
        return (None, rest);
    }
    let speed = speed_sq.sqrt();
    let alpha = det_atan2(-in_plane.dot(normal), in_plane.dot(chord)) + alpha_rest;
    let (cl, cd) = foil.coefficients(alpha);
    // L'écoulement vu de la surface : le milieu va à l'inverse de son mouvement.
    let flow = -in_plane / speed;
    let pressure = 0.5 * density * speed_sq * area;
    let lift = pressure * cl * foil.lift_scale;
    let drag = pressure * cd * foil.drag_scale;
    let force = flow.cross(span) * lift + flow * drag;
    let reading = FoilReading {
        alpha,
        lift,
        stalled: alpha < foil.stall_low || alpha > foil.stall_high,
    };
    (force.is_finite().then_some(force), reading)
}

/// Une enveloppe plus légère que l'air (ADR-214 D7, CAP-63), au profil aérodynamique du corps qui la porte : sa poussée
/// s'applique au point de son node.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Envelope {
    /// Le point d'application, dans le repère de son corps : le node qui la porte.
    pub local_point: Vec3,
    /// Son volume effectif, en m³ : celui de la definition, ou le paramètre d'instance `envelope.<n>.volume`.
    pub volume: f32,
    /// La densité de son gaz porteur, en kg/m³ ; `None` pour l'air chaud, dont la densité suit la température.
    pub gas_density: Option<f32>,
    /// La température de l'air chaud, en K (un état : bloc d'état) ; sans effet pour un gaz porteur.
    pub temperature: f32,
    /// Ce qu'elle a rendu au dernier sous-pas.
    pub reading: EnvelopeReading,
}

/// Ce qu'une enveloppe a rendu au dernier sous-pas (ADR-214 D7) : la source `envelope.<n>.lift`.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct EnvelopeReading {
    /// Sa poussée, en N, positive à l'opposé de la gravité.
    pub lift: f32,
    /// Son point est dans un fluide : elle ne porte pas dans l'air.
    pub in_fluid: bool,
}

/// **La loi d'une enveloppe** (ADR-214 D7, CAP-63), pure : la poussée `(ρ_air − ρ_gaz) · V · |g|`, opposée à `gravity`,
/// au repère du monde.
///
/// - `air_density`, `air_temperature` : l'air au point de l'enveloppe (altitude et zones comprises), en kg/m³ et en K ;
/// - `gas_density` : la densité du gaz porteur ; `None`, de l'air chaud à `temperature` K, de densité
///   `ρ_air · T_air / T` (gaz parfait à la pression de l'air qui l'entoure) ;
/// - `volume` en m³, `gravity` en m/s².
///
/// Une enveloppe plus dense que l'air pèse (poussée négative). Rend la force et sa grandeur signée ; une force nulle si
/// un terme n'est pas fini ou une température n'est pas positive.
#[must_use]
pub fn envelope_lift_at(
    air_density: f32,
    air_temperature: f32,
    gas_density: Option<f32>,
    temperature: f32,
    volume: f32,
    gravity: Vec3,
) -> (Vec3, f32) {
    let gas = match gas_density {
        Some(density) => density,
        None if temperature > 0.0 => air_density * (air_temperature / temperature),
        None => return (Vec3::ZERO, 0.0),
    };
    let lift = (air_density - gas) * volume * gravity.length();
    let force = -gravity * ((air_density - gas) * volume);
    if lift.is_finite() && force.is_finite() {
        (force, lift)
    } else {
        (Vec3::ZERO, 0.0)
    }
}

/// La température de l'air chaud d'une enveloppe après `dt` secondes (ADR-214 D7) : elle monte de `heat · command` K/s,
/// revient vers `air_temperature` en `cooling` secondes (relaxation au premier ordre, bornée à un pas entier), et ne
/// dépasse pas `max_temperature`. `command` est dans [0, 1].
#[must_use]
pub fn heat_envelope(
    temperature: f32,
    air_temperature: f32,
    command: f32,
    heat: f32,
    cooling: f32,
    max_temperature: f32,
    dt: f32,
) -> f32 {
    let warmed = temperature + heat * command * dt;
    let relax = (dt / cooling).min(1.0);
    let next = warmed + (air_temperature - warmed) * relax;
    next.min(max_temperature)
}

/// Ce qu'une surface à incidence a rendu au dernier sous-pas (ADR-214 D4) : les sources `surface.<n>.alpha`,
/// `.lift` et `.stalled`.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct FoilReading {
    /// L'incidence effective, braquage compris, en rad.
    pub alpha: f32,
    /// La portance, en N, signée selon la normale de la surface.
    pub lift: f32,
    /// Vrai si l'incidence est hors de la plage d'avant le décrochage.
    pub stalled: bool,
}

impl Foil {
    /// `cl` et `cd` à l'incidence `alpha` (rad), ramenée dans ]−π ; π], par interpolation linéaire de la table.
    #[must_use]
    pub fn coefficients(&self, alpha: f32) -> (f32, f32) {
        use std::f32::consts::{PI, TAU};
        let mut a = alpha;
        if a > PI {
            a -= TAU;
        } else if a <= -PI {
            a += TAU;
        }
        let table = &self.table;
        let Some(first) = table.first() else {
            return (0.0, 0.0);
        };
        if a <= first[0] {
            return (first[1], first[2]);
        }
        for pair in table.windows(2) {
            let (lo, hi) = (pair[0], pair[1]);
            if a <= hi[0] {
                let span = hi[0] - lo[0];
                let t = if span > 0.0 { (a - lo[0]) / span } else { 1.0 };
                return (lo[1] + (hi[1] - lo[1]) * t, lo[2] + (hi[2] - lo[2]) * t);
            }
        }
        let last = table[table.len() - 1];
        (last[1], last[2])
    }

    /// Vrai si la table est utilisable : au moins deux points, finis, d'incidence strictement croissante dans
    /// [−π ; π], `cd` positif ou nul ; plage de décrochage ordonnée ; facteurs et efficacité bornés.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        use std::f32::consts::PI;
        self.table.len() >= 2
            && self.table.iter().all(|p| {
                p.iter().all(|v| v.is_finite()) && (-PI..=PI).contains(&p[0]) && p[2] >= 0.0
            })
            && self.table.windows(2).all(|p| p[1][0] > p[0][0])
            && self.stall_low.is_finite()
            && self.stall_high.is_finite()
            && self.stall_low <= self.stall_high
            && (0.0..=1.0).contains(&self.effectiveness)
            && (0.0..=4.0).contains(&self.lift_scale)
            && (0.0..=4.0).contains(&self.drag_scale)
            && self.local_chord.is_finite()
    }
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
/// surface, créant donc le moment qui fait tanguer, rouler et virer. C'est la loi
/// des surfaces des schémas 1 à 17 (ADR-214 Q2).
///
/// # Loi à incidence (ADR-214 D4, schéma 18)
///
/// Avec un [`Foil`], la surface suit la loi à incidence : l'écoulement relatif à
/// l'air (vent, rafale et zones compris), privé de sa part d'envergure, fait avec la
/// corde l'incidence `α = atan2(−v·n, v·c)` ; le braquage la décale de
/// `efficacité · δ`. Portance `½·ρ·q²·A·cl(α)` perpendiculaire à l'écoulement,
/// traînée `½·ρ·q²·A·cd(α)` le long de lui, toutes deux au point de la surface, avec
/// la densité du milieu où il est : un fluide qui le couvre, sinon l'air à son altitude.
#[derive(Debug, Clone, PartialEq)]
pub struct LiftSurface {
    /// Point d'application, en coordonnées locales du corps (blocs).
    pub local_point: Vec3,
    /// Normale de la surface, en coordonnées locales (normalisée à l'usage).
    pub local_normal: Vec3,
    /// Aire de référence, en m².
    pub area: f32,
    /// Coefficient de portance `Cl` (loi des schémas 1 à 17 ; sans effet avec `foil`).
    pub lift_coefficient: f32,
    /// Le profil à incidence (ADR-214 D4) ; sans lui, la loi d'avant.
    pub foil: Option<Foil>,
    /// Ce que la loi à incidence a rendu au dernier sous-pas.
    pub reading: FoilReading,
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
    fn adr214_det_atan2_suit_atan2_et_ses_quadrants() {
        let mut pire = 0.0_f64;
        for i in 0..720 {
            let angle =
                f64::from(i) * std::f64::consts::TAU / 720.0 - std::f64::consts::PI + 1.0e-3;
            for rayon in [1.0e-3_f64, 0.7, 13.0, 4.0e4] {
                let (y, x) = ((angle.sin() * rayon) as f32, (angle.cos() * rayon) as f32);
                let attendu = f64::from(y).atan2(f64::from(x));
                let ecart = (f64::from(det_atan2(y, x)) - attendu).abs();
                pire = pire.max(ecart);
            }
        }
        assert!(pire < 1.0e-6, "atan2 : écart absolu {pire}");
        assert_eq!(det_atan2(0.0, 0.0), 0.0);
        assert_eq!(det_atan2(0.0, 2.0), 0.0);
        assert!((det_atan2(1.0, 0.0) - std::f32::consts::FRAC_PI_2).abs() < 1.0e-7);
        assert!((det_atan2(-1.0, 0.0) + std::f32::consts::FRAC_PI_2).abs() < 1.0e-7);
        assert!((det_atan2(0.0, -1.0) - std::f32::consts::PI).abs() < 1.0e-7);
        assert!(det_atan2(f32::NAN, 1.0).is_nan());
    }

    fn profil(table: Vec<[f32; 3]>) -> Foil {
        Foil {
            local_chord: Vec3::NEG_Z,
            table,
            stall_low: -0.26,
            stall_high: 0.26,
            effectiveness: 1.0,
            deflection: 0.0,
            lift_scale: 1.0,
            drag_scale: 1.0,
            rank: 0,
        }
    }

    #[test]
    fn adr214_la_table_d_un_profil_s_interpole_et_se_borne() {
        let pi = std::f32::consts::PI;
        let foil = profil(vec![
            [-pi, 0.0, 1.0],
            [-0.26, -1.5, 0.05],
            [0.0, 0.0, 0.02],
            [0.26, 1.5, 0.05],
            [0.4, 0.8, 0.6],
            [pi, 0.0, 1.0],
        ]);
        assert!(foil.is_sound());
        assert_eq!(
            foil.coefficients(0.0),
            (0.0, 0.02),
            "symétrique : rien à incidence nulle"
        );
        let (cl, cd) = foil.coefficients(0.13);
        assert!(
            (cl - 0.75).abs() < 1.0e-6 && (cd - 0.035).abs() < 1.0e-6,
            "{cl} {cd}"
        );
        assert!(
            foil.coefficients(-0.13).0 < 0.0,
            "porte avec le signe de l'incidence"
        );
        assert!(
            foil.coefficients(0.4).0 < foil.coefficients(0.26).0,
            "décroche au-delà"
        );
        // Un tour de plus ramène dans ]−π ; π].
        let (tour, une) = (
            foil.coefficients(0.13 + std::f32::consts::TAU),
            foil.coefficients(0.13),
        );
        assert!(
            (tour.0 - une.0).abs() < 1.0e-5 && (tour.1 - une.1).abs() < 1.0e-6,
            "{tour:?} {une:?}"
        );
        let mut faux = foil.clone();
        faux.table.swap(1, 2);
        assert!(!faux.is_sound(), "incidence non croissante");
        let mut faux = foil.clone();
        faux.table[2][2] = -0.1;
        assert!(!faux.is_sound(), "traînée négative");
        let mut faux = foil;
        faux.lift_scale = 5.0;
        assert!(!faux.is_sound(), "facteur au-delà de 4");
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
