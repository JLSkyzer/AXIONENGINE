//! Les propulseurs d'un véhicule (ADR-204 D2, D3) : une poussée au node qui les porte, le long de leur axe.
//!
//! Un propulseur **direct** (une tuyère) suit sa commande au premier ordre, de constante `response`, et brûle sa réserve
//! à la charge `|commande|` ; vide, il ne pousse plus. Un propulseur **mené par l'arbre** (un ventilateur, une hélice à
//! pas fixe) est une charge sur l'arbre de sortie du groupe motopropulseur : avec `s = ω / ω_arbre`, il prend
//! `max_torque · s·|s|` et pousse `max_thrust · s·|s|` (× `reverse` quand `s < 0`), au pas près. Le groupe
//! motopropulseur l'intègre à ses micro-pas ([`crate::powertrain`]) ; ce module en donne la loi.
//!
//! Tout est en `f32`, par opérations simples, sans `mul_add` ni fonction transcendante (C-16) ; l'énergie, en `f64`,
//! comme celle du moteur (INV-14).

use crate::energy::consumption;
use crate::engine::RPM_PER_RAD_S;
use ax_model::dm::vehicle::{
    thruster_drive, thruster_flags, ThrusterDesc, VehicleDesc, VehicleInput, MAX_STORES,
    MAX_THRUSTERS, NO_STORE,
};

/// L'inertie de l'arbre de sortie d'un véhicule dont aucune roue n'est motrice, en kg·m² : celle qui porte ses
/// propulseurs menés par l'arbre. Choix d'ADR-204 (tranche 2), faute de valeur déclarée : l'hélice du chantier 6
/// déclarera la sienne.
pub const SHAFT_INERTIA: f32 = 0.5;

/// L'écart à sa commande sous lequel un propulseur direct y est posé : sans lui, un niveau qui retombe vers zéro s'en
/// approcherait sans l'atteindre, et tiendrait le véhicule éveillé. Choix d'ADR-204 (tranche 2) : un dix-millième de la
/// poussée maximale.
pub const LEVEL_SNAP: f32 = 1.0e-4;

/// L'arbre de sortie et ses propulseurs pour un sous-pas : ce que le groupe motopropulseur lit et rend.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Shaft {
    /// Le pas de chaque propulseur mené par l'arbre, à son rang dans la definition, dans [0, 1] ; 0 pour un direct.
    pub pitch: [f32; MAX_THRUSTERS],
    /// La vitesse propre de l'arbre, en rad/s, quand aucune roue n'est motrice ; sinon, il tourne avec elles.
    pub speed: f32,
    /// La poussée moyenne du sous-pas de chaque propulseur mené par l'arbre, en newtons, signée.
    pub thrust: [f32; MAX_THRUSTERS],
    /// L'inertie de l'arbre sans roue motrice, en kg·m² : [`SHAFT_INERTIA`], ou la somme des `inertia` déclarées par ses
    /// hélices (ADR-213 D4).
    pub inertia: f32,
    /// Le couple que l'air donne à chaque propulseur mené par l'arbre, en N·m, dans le sens où il tourne : l'autorotation
    /// d'un rotor qui descend (ADR-214 D5, [`Rotor::autorotation_torque`]). 0 sans rotor ; posé par le monde avant chaque
    /// sous-pas.
    pub drive: [f32; MAX_THRUSTERS],
}

impl Default for Shaft {
    fn default() -> Self {
        Self {
            pitch: [0.0; MAX_THRUSTERS],
            speed: 0.0,
            thrust: [0.0; MAX_THRUSTERS],
            inertia: SHAFT_INERTIA,
            drive: [0.0; MAX_THRUSTERS],
        }
    }
}

/// Le milieu où pousse une hélice (ADR-213 D4), champ `medium` de [`Propeller`].
pub mod propeller_medium {
    /// Tout milieu : le comportement d'ADR-204, à l'identique. Le défaut.
    pub const ANY: u8 = 0;
    /// L'eau : la poussée et la charge suivent la part immergée du disque et la masse volumique du fluide.
    pub const WATER: u8 = 1;
    /// L'air : la poussée et la charge suivent la part sèche du disque et la masse volumique de l'air au disque
    /// (ADR-214 D5).
    pub const AIR: u8 = 2;
    /// La dernière valeur connue.
    pub const LAST: u8 = AIR;
}

/// Ce qui braque la poussée d'un propulseur orientable (ADR-213 D5, A247), champ `input` de [`Gimbal`].
pub mod gimbal_input {
    /// Aucune : la poussée garde son axe. Le défaut.
    pub const NONE: u8 = 0;
    /// La direction de l'entrée du véhicule (`steer`, positive à droite), fois le gain.
    pub const STEER: u8 = 1;
    /// Le lacet de l'entrée (ADR-208 D3), fois le gain.
    pub const YAW: u8 = 2;
    /// Le tangage de l'entrée, fois le gain.
    pub const PITCH: u8 = 3;
    /// Le roulis de l'entrée, fois le gain.
    pub const ROLL: u8 = 4;
    /// La dernière valeur connue.
    pub const LAST: u8 = ROLL;
}

/// La poussée vectorielle d'un propulseur (ADR-213 D5, A247) : sa poussée tourne autour de `axis`, dans le
/// repère du corps qui le porte, d'un angle `gain · entrée · max_angle` — la tuyère d'une moto à eau, le moteur hors-bord
/// d'un canot, la tuyère d'un sous-marin, sans second corps à articuler. L'angle se lit sur l'entrée du véhicule à chaque
/// sous-pas : il ne garde aucun état, donc aucun bloc d'état et aucune prédiction de plus.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Gimbal {
    /// Voir [`gimbal_input`].
    pub input: u8,
    /// L'axe de rotation, dans le repère du corps qui porte le propulseur ; de norme au moins [`Gimbal::MIN_AXIS`].
    pub axis: [f32; 3],
    /// Le gain signé de l'entrée, dans [−1 ; 1].
    pub gain: f32,
    /// L'angle à pleine entrée, en rad, dans [0 ; π/2].
    pub max_angle: f32,
}

impl Default for Gimbal {
    fn default() -> Self {
        Self {
            input: gimbal_input::NONE,
            axis: [0.0, 1.0, 0.0],
            gain: 0.0,
            max_angle: 0.0,
        }
    }
}

impl Gimbal {
    /// La plus petite norme d'axe admise.
    pub const MIN_AXIS: f32 = 1.0e-3;

    /// Vrai pour un braquage que le natif accepte (R-1110) : entrée connue, valeurs finies, axe non nul, gain dans
    /// [−1 ; 1], angle dans [0 ; π/2].
    #[must_use]
    pub fn is_valid(&self) -> bool {
        let norm = self.axis.iter().map(|v| v * v).sum::<f32>();
        self.input <= gimbal_input::LAST
            && self.axis.iter().all(|v| v.is_finite())
            && norm.is_finite()
            && norm >= Self::MIN_AXIS * Self::MIN_AXIS
            && self.gain.is_finite()
            && (-1.0..=1.0).contains(&self.gain)
            && self.max_angle.is_finite()
            && (0.0..=std::f32::consts::FRAC_PI_2).contains(&self.max_angle)
    }

    /// L'angle de la poussée pour cette entrée, en rad, signé : `gain · entrée · max_angle`, l'entrée bornée à [−1 ; 1] ;
    /// zéro sans entrée liée ou pour une entrée non finie.
    #[must_use]
    pub fn angle(&self, input: &VehicleInput) -> f32 {
        let raw = match self.input {
            gimbal_input::STEER => input.steer,
            gimbal_input::YAW => input.yaw,
            gimbal_input::PITCH => input.pitch,
            gimbal_input::ROLL => input.roll,
            _ => return 0.0,
        };
        if raw.is_finite() {
            raw.clamp(-1.0, 1.0) * self.gain * self.max_angle
        } else {
            0.0
        }
    }
}

/// La masse volumique de référence d'une hélice à l'eau, en kg/m³ : celle où elle donne `max_thrust` (ADR-213 D4).
pub const REFERENCE_WATER_DENSITY: f32 = 1000.0;

/// La masse volumique de référence d'une hélice ou d'un rotor dans l'air, en kg/m³ : celle où il donne `max_thrust`
/// (ADR-214 D5). Celle de l'air standard, `STANDARD_AIR_DENSITY` du monde (un essai du monde les tient égales).
pub const REFERENCE_AIR_DENSITY: f32 = 1.225;

/// Ce qu'une hélice ajoute à un propulseur d'ADR-204 (ADR-213 D4). Le défaut ne change rien.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Propeller {
    /// Voir [`propeller_medium`].
    pub medium: u8,
    /// Le diamètre de son disque, en blocs : la part immergée se juge sur sa hauteur.
    pub diameter: f32,
    /// La vitesse d'avance, en m/s, le long de l'axe et relative à l'eau, où la poussée à pleine commande tombe à zéro ;
    /// 0 : aucune perte à l'avance.
    pub advance_speed: f32,
    /// Le couple de réaction à pleine poussée, en N·m, autour de l'axe ; signé par le sens de rotation.
    pub reaction_torque: f32,
    /// L'inertie de son arbre, en kg·m² ; 0 : non déclarée.
    pub inertia: f32,
}

impl Default for Propeller {
    fn default() -> Self {
        Self {
            medium: propeller_medium::ANY,
            diameter: 0.0,
            advance_speed: 0.0,
            reaction_torque: 0.0,
            inertia: 0.0,
        }
    }
}

impl Propeller {
    /// La plus grande valeur de `diameter`, en blocs, d'`advance_speed`, en m/s, et d'`inertia`, en kg·m².
    pub const MAX_VALUE: f32 = 1.0e3;
    /// Le plus grand couple de réaction, en valeur absolue, en N·m.
    pub const MAX_REACTION_TORQUE: f32 = 1.0e6;

    /// Vrai pour une hélice que le natif accepte (R-1110) : milieu connu, valeurs finies, diamètre, avance et inertie
    /// dans `[0, MAX_VALUE]`, couple de réaction dans `[−MAX_REACTION_TORQUE, MAX_REACTION_TORQUE]`.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        let bounded = |value: f32| (0.0..=Self::MAX_VALUE).contains(&value);
        self.medium <= propeller_medium::LAST
            && bounded(self.diameter)
            && bounded(self.advance_speed)
            && bounded(self.inertia)
            && self.reaction_torque.abs() <= Self::MAX_REACTION_TORQUE
    }

    /// Le facteur du milieu (ADR-213 D4, ADR-214 D5) : 1 en tout milieu ; à l'eau, `part · ρ / 1000` ; dans l'air,
    /// `(1 − part) · ρ / 1,225`. `part` est la part immergée du disque, de 0 à 1 ; `density` la masse volumique moyenne du
    /// fluide qui la couvre à l'eau, celle de l'air au disque dans l'air (1,225 : le facteur de `1 − part`, au bit près).
    #[must_use]
    pub fn medium_factor(&self, part: f32, density: f32) -> f32 {
        let part = if part.is_finite() {
            part.clamp(0.0, 1.0)
        } else {
            0.0
        };
        match self.medium {
            propeller_medium::WATER if density.is_finite() && density > 0.0 => {
                part * density / REFERENCE_WATER_DENSITY
            }
            propeller_medium::WATER => 0.0,
            propeller_medium::AIR if density.is_finite() && density >= 0.0 => {
                (1.0 - part) * (density / REFERENCE_AIR_DENSITY)
            }
            propeller_medium::AIR => 0.0,
            _ => 1.0,
        }
    }

    /// Le facteur de l'avance (ADR-213 D4) : `1 − avance / (advance_speed · |s|)`, borné à [0, 1], où `avance` est la
    /// vitesse du point le long de la poussée, relative au fluide, et `s` la commande ou le régime rapporté au nominal.
    /// 1 sans `advance_speed` ; 0 pour une hélice arrêtée.
    #[must_use]
    pub fn advance_factor(&self, advance: f32, s: f32) -> f32 {
        if self.advance_speed <= 0.0 {
            return 1.0;
        }
        let limit = self.advance_speed * s.abs();
        if limit.is_nan() || limit <= 0.0 || !advance.is_finite() {
            return 0.0;
        }
        (1.0 - advance / limit).clamp(0.0, 1.0)
    }
}

/// Le nombre de points d'une courbe d'un rotor ([`Curve`]).
pub const CURVE_POINTS: usize = 6;

/// Une courbe linéaire par morceaux, `x` croissant : l'effet de sol d'un rotor (hauteur en blocs, facteur) ou la courbe
/// d'entrée d'un propulseur (vitesse de l'air en m/s, facteur). Sans point, le facteur est 1 ; hors de ses bornes, il
/// garde la valeur de l'extrémité.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Curve {
    /// Le nombre de points, au plus [`CURVE_POINTS`].
    pub count: u8,
    /// Les points `(x, facteur)`, les `count` premiers.
    pub points: [[f32; 2]; CURVE_POINTS],
}

impl Default for Curve {
    fn default() -> Self {
        Self {
            count: 0,
            points: [[0.0; 2]; CURVE_POINTS],
        }
    }
}

impl Curve {
    /// Le plus grand facteur d'une courbe.
    pub const MAX_FACTOR: f32 = 4.0;

    /// Vrai pour une courbe que le natif accepte (R-1110) : au plus [`CURVE_POINTS`] points, finis, `x` strictement
    /// croissant, facteur dans `[0, MAX_FACTOR]`, valeurs de `x` d'au plus 10⁶ en valeur absolue.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        let count = usize::from(self.count);
        if count > CURVE_POINTS {
            return false;
        }
        let points = &self.points[..count];
        points.iter().all(|[x, factor]| {
            x.is_finite()
                && x.abs() <= 1.0e6
                && factor.is_finite()
                && (0.0..=Self::MAX_FACTOR).contains(factor)
        }) && points.windows(2).all(|pair| pair[0][0] < pair[1][0])
    }

    /// Le facteur en `x` : 1 sans point, la valeur de l'extrémité hors des bornes, l'interpolation linéaire entre deux
    /// points. `NaN` rend 1.
    #[must_use]
    pub fn at(&self, x: f32) -> f32 {
        let count = usize::from(self.count).min(CURVE_POINTS);
        if count == 0 || x.is_nan() {
            return 1.0;
        }
        let points = &self.points[..count];
        if x <= points[0][0] {
            return points[0][1];
        }
        for pair in points.windows(2) {
            if x <= pair[1][0] {
                let span = pair[1][0] - pair[0][0];
                return pair[0][1] + (pair[1][1] - pair[0][1]) * ((x - pair[0][0]) / span);
            }
        }
        points[count - 1][1]
    }

    /// Le plus grand `x` de la courbe, 0 sans point.
    #[must_use]
    pub fn reach(&self) -> f32 {
        match usize::from(self.count).min(CURVE_POINTS) {
            0 => 0.0,
            count => self.points[count - 1][0],
        }
    }
}

/// Ce qu'un rotor ou un propulseur d'air ajoute à une hélice (ADR-214 D5). Le défaut ne change rien : aucun cyclique,
/// aucun effet de sol, aucune autorotation, aucune courbe d'entrée.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Rotor {
    /// La tangente de l'inclinaison maximale de l'axe de poussée, que le cyclique plein donne ; 0 sans cyclique. Java la
    /// tire de `max_tilt` par `StrictMath.tan` : le natif n'emploie aucune fonction trigonométrique (R-510).
    pub tilt_slope: f32,
    /// Le couple que l'air donne à l'arbre quand le disque descend dans l'air, en N·m par m/s de descente, à la densité de
    /// référence ; 0 : aucune autorotation.
    pub autorotation: f32,
    /// Le gain du cyclique de tangage sur l'entrée `pitch`, signé, dans `[−8, 8]` ; sans effet si [`rotor_flags::PITCH_SOURCE`].
    pub pitch_gain: f32,
    /// Le gain du cyclique de roulis sur l'entrée `roll`, signé ; sans effet si [`rotor_flags::ROLL_SOURCE`].
    pub roll_gain: f32,
    /// La commande de tangage que Java a lue à sa source, dans `[−1, 1]` ; ne vaut que si [`rotor_flags::PITCH_SOURCE`].
    pub pitch_command: f32,
    /// La commande de roulis que Java a lue à sa source ; ne vaut que si [`rotor_flags::ROLL_SOURCE`].
    pub roll_command: f32,
    /// Voir [`rotor_flags`].
    pub flags: u32,
    /// L'effet de sol : la hauteur du disque au-dessus d'un solide fixe, mesurée le long de l'axe de poussée vers l'arrière
    /// (blocs), et le facteur de poussée.
    pub ground: Curve,
    /// La courbe d'entrée : la vitesse de l'air le long de l'axe au disque (m/s), et le facteur de poussée.
    pub inlet: Curve,
}

/// Les drapeaux de [`Rotor`].
pub mod rotor_flags {
    /// Le cyclique de tangage se lit à une source (`pitch_command`), non à l'entrée du conducteur.
    pub const PITCH_SOURCE: u32 = 1;
    /// Le cyclique de roulis se lit à une source (`roll_command`).
    pub const ROLL_SOURCE: u32 = 2;
    /// Tous les drapeaux connus.
    pub const ALL: u32 = PITCH_SOURCE | ROLL_SOURCE;
}

impl Default for Rotor {
    fn default() -> Self {
        Self {
            tilt_slope: 0.0,
            autorotation: 0.0,
            pitch_gain: 0.0,
            roll_gain: 0.0,
            pitch_command: 0.0,
            roll_command: 0.0,
            flags: 0,
            ground: Curve::default(),
            inlet: Curve::default(),
        }
    }
}

impl Rotor {
    /// La plus grande pente d'inclinaison : 45°.
    pub const MAX_TILT_SLOPE: f32 = 1.0;
    /// Le plus grand gain de cyclique, en valeur absolue.
    pub const MAX_GAIN: f32 = 8.0;
    /// Le plus grand couple d'autorotation, en N·m par m/s.
    pub const MAX_AUTOROTATION: f32 = 1.0e6;

    /// Vrai pour un rotor que le natif accepte (R-1110) : valeurs finies et dans leurs bornes, drapeaux connus, courbes
    /// valides, l'effet de sol à hauteurs positives.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        let ground_ok = self.ground.is_valid()
            && self.ground.points[..usize::from(self.ground.count).min(CURVE_POINTS)]
                .iter()
                .all(|point| point[0] >= 0.0);
        (0.0..=Self::MAX_TILT_SLOPE).contains(&self.tilt_slope)
            && (0.0..=Self::MAX_AUTOROTATION).contains(&self.autorotation)
            && self.pitch_gain.abs() <= Self::MAX_GAIN
            && self.roll_gain.abs() <= Self::MAX_GAIN
            && self.pitch_command.abs() <= 1.0
            && self.roll_command.abs() <= 1.0
            && self.flags & !rotor_flags::ALL == 0
            && ground_ok
            && self.inlet.is_valid()
    }

    /// Les commandes du cyclique, `(tangage, roulis)`, dans `[−1, 1]` : l'entrée du conducteur par son gain, ou la
    /// commande lue à une source.
    #[must_use]
    pub fn cyclic(&self, pitch_input: f32, roll_input: f32) -> (f32, f32) {
        let clean = |value: f32| {
            if value.is_finite() {
                value.clamp(-1.0, 1.0)
            } else {
                0.0
            }
        };
        let pitch = if self.flags & rotor_flags::PITCH_SOURCE != 0 {
            self.pitch_command
        } else {
            pitch_input * self.pitch_gain
        };
        let roll = if self.flags & rotor_flags::ROLL_SOURCE != 0 {
            self.roll_command
        } else {
            roll_input * self.roll_gain
        };
        (clean(pitch), clean(roll))
    }

    /// Le couple d'autorotation, en N·m : `autorotation · ρ/ρ₀ · descente`, `descente` étant la vitesse (m/s) à laquelle le
    /// disque s'enfonce dans l'air le long de son axe de poussée, nulle en montée.
    #[must_use]
    pub fn autorotation_torque(&self, descent: f32, density_ratio: f32) -> f32 {
        if self.autorotation <= 0.0 || !descent.is_finite() || !density_ratio.is_finite() {
            return 0.0;
        }
        self.autorotation * density_ratio.max(0.0) * descent.max(0.0)
    }
}

/// La charge d'un propulseur mené par l'arbre à la vitesse `omega` de l'arbre, en rad/s : le couple qu'il prend, en
/// N·m, et la poussée qu'il donne, en N, tous deux du signe de `omega`.
#[must_use]
pub fn shaft_load(desc: &ThrusterDesc, pitch: f32, omega: f32) -> (f32, f32) {
    if desc.drive != thruster_drive::SHAFT || desc.shaft_rpm <= 0.0 {
        return (0.0, 0.0);
    }
    let s = omega * RPM_PER_RAD_S / desc.shaft_rpm;
    let square = s * s.abs();
    let thrust = desc.max_thrust * pitch * square;
    (
        desc.max_torque * pitch * square,
        if s < 0.0 {
            thrust * desc.reverse
        } else {
            thrust
        },
    )
}

/// Vrai si la definition déclare au moins un propulseur mené par l'arbre.
#[must_use]
pub fn has_shaft(desc: &VehicleDesc) -> bool {
    desc.thrusters
        .iter()
        .any(|thruster| thruster.drive == thruster_drive::SHAFT)
}

/// La commande d'un propulseur pour ce pas : celle que Java a posée s'il est lié à une source ; sinon `throttle − brake`
/// du conducteur pour un direct, 0 sans conducteur, et un pas de 1 pour un mené par l'arbre (ADR-204 D2). Bornée à
/// [-1, 1], au pas [0, 1].
#[must_use]
pub fn command(desc: &ThrusterDesc, posed: f32, input: &VehicleInput, driver: bool) -> f32 {
    let raw = if desc.flags & thruster_flags::COMMANDED != 0 {
        posed
    } else if desc.drive == thruster_drive::SHAFT {
        1.0
    } else if driver {
        input.throttle - input.brake
    } else {
        0.0
    };
    let raw = if raw.is_finite() { raw } else { 0.0 };
    if desc.drive == thruster_drive::SHAFT {
        raw.clamp(0.0, 1.0)
    } else {
        raw.clamp(-1.0, 1.0)
    }
}

/// La poussée d'un propulseur direct au niveau `level`, signé : `max_thrust` en avant, `reverse` de lui en arrière.
#[must_use]
pub fn direct_thrust(desc: &ThrusterDesc, level: f32) -> f32 {
    if level < 0.0 {
        level * desc.max_thrust * desc.reverse
    } else {
        level * desc.max_thrust
    }
}

/// Avance d'un sous-pas de `dt` le propulseur direct `desc` vers sa commande `target` : son niveau `level` la suit au
/// premier ordre ; sa réserve, dans `stores`, se vide à la charge `|target|` ; vide, il retombe à zéro sur-le-champ.
/// Rend sa poussée, en newtons.
pub fn step_direct(
    desc: &ThrusterDesc,
    target: f32,
    level: &mut f32,
    stores: &mut [f64; MAX_STORES],
    dt: f32,
) -> f32 {
    if desc.store != NO_STORE {
        let Some(content) = stores.get_mut(usize::from(desc.store)) else {
            *level = 0.0;
            return 0.0;
        };
        if *content <= 0.0 {
            *level = 0.0;
            return 0.0;
        }
        let per_hour = f64::from(consumption(&desc.consumption, target.abs()));
        *content = (*content - per_hour / 3600.0 * f64::from(dt)).max(0.0);
    }
    let rate = if desc.response > 0.0 {
        (dt / desc.response).min(1.0)
    } else {
        1.0
    };
    *level += (target - *level) * rate;
    if (target - *level).abs() < LEVEL_SNAP {
        *level = target;
    }
    direct_thrust(desc, *level)
}

#[cfg(test)]
mod tests {
    use super::*;

    const DT: f32 = 1.0 / 60.0;

    fn tuyere() -> ThrusterDesc {
        ThrusterDesc {
            node: 0,
            drive: thruster_drive::DIRECT,
            store: 0,
            flags: 0,
            axis: [0.0, 0.0, 1.0],
            max_thrust: 4000.0,
            reverse: 0.4,
            response: 0.3,
            max_torque: 0.0,
            shaft_rpm: 0.0,
            consumption: vec![[0.0, 0.0], [1.0, 120.0]],
        }
    }

    fn helice() -> ThrusterDesc {
        ThrusterDesc {
            node: 0,
            drive: thruster_drive::SHAFT,
            store: NO_STORE,
            flags: 0,
            axis: [0.0, 0.0, -1.0],
            max_thrust: 2500.0,
            reverse: 0.5,
            response: 0.0,
            max_torque: 180.0,
            shaft_rpm: 2400.0,
            consumption: Vec::new(),
        }
    }

    #[test]
    fn adr204_d2_la_commande_d_un_direct_est_l_accelerateur_moins_le_frein_du_conducteur() {
        let entree = VehicleInput {
            throttle: 0.75,
            brake: 0.25,
            ..VehicleInput::NONE
        };
        assert_eq!(command(&tuyere(), 0.9, &entree, true), 0.5);
        assert_eq!(
            command(&tuyere(), 0.9, &entree, false),
            0.0,
            "sans conducteur"
        );
        let freine = VehicleInput {
            brake: 1.0,
            ..VehicleInput::NONE
        };
        assert_eq!(command(&tuyere(), 0.0, &freine, true), -1.0);
        let mut lie = tuyere();
        lie.flags = thruster_flags::COMMANDED;
        assert_eq!(command(&lie, -0.3, &entree, true), -0.3, "la source posée");
        assert_eq!(command(&lie, 7.0, &entree, true), 1.0);
        assert_eq!(command(&lie, f32::NAN, &entree, true), 0.0);
        // Mené par l'arbre : un pas de 1, ou la source bornée à [0, 1].
        assert_eq!(command(&helice(), 0.0, &entree, false), 1.0);
        let mut pas = helice();
        pas.flags = thruster_flags::COMMANDED;
        assert_eq!(command(&pas, -0.5, &entree, true), 0.0);
        assert_eq!(command(&pas, 0.25, &entree, true), 0.25);
    }

    #[test]
    fn adr204_d2_un_direct_suit_sa_commande_au_premier_ordre_et_vide_sa_reserve() {
        let desc = tuyere();
        let mut niveau = 0.0;
        let mut reserves = [10.0, 0.0, 0.0, 0.0];
        let poussee = step_direct(&desc, 1.0, &mut niveau, &mut reserves, DT);
        let pas = DT / 0.3;
        assert_eq!(niveau, pas, "un pas de la réponse");
        assert_eq!(poussee, pas * 4000.0);
        // 120 unités par heure à pleine charge, sur un sous-pas.
        let brule = 120.0 / 3600.0 * f64::from(DT);
        assert!((reserves[0] - (10.0 - brule)).abs() < 1e-12);
        for _ in 0..600 {
            step_direct(&desc, 1.0, &mut niveau, &mut reserves, DT);
        }
        assert_eq!(niveau, 1.0, "il atteint sa commande, exactement");
        // Relâché, il retombe à zéro exactement : il ne tient pas le véhicule éveillé.
        let mut pas_faits = 0;
        while niveau != 0.0 && pas_faits < 2000 {
            step_direct(&desc, 0.0, &mut niveau, &mut reserves, DT);
            pas_faits += 1;
        }
        assert_eq!(niveau, 0.0, "à zéro après {pas_faits} sous-pas");
        assert!(
            pas_faits > 60,
            "au premier ordre, pas d'un coup : {pas_faits}"
        );
        // En poussée inverse, `reverse` de la poussée.
        let mut inverse = -1.0;
        let arriere = step_direct(&desc, -1.0, &mut inverse, &mut reserves, DT);
        assert_eq!(arriere, -1600.0);
        // Vide, il ne pousse plus, sur-le-champ.
        let mut vide = [0.0, 0.0, 0.0, 0.0];
        let mut haut = 1.0;
        assert_eq!(step_direct(&desc, 1.0, &mut haut, &mut vide, DT), 0.0);
        assert_eq!(haut, 0.0);
        // Sans réserve, rien ne se consomme ; sans réponse, il est à sa commande.
        let mut libre = tuyere();
        libre.store = NO_STORE;
        libre.consumption.clear();
        libre.response = 0.0;
        let mut niveau = 0.0;
        let mut intactes = [5.0, 0.0, 0.0, 0.0];
        assert_eq!(
            step_direct(&libre, 0.5, &mut niveau, &mut intactes, DT),
            2000.0
        );
        assert_eq!(intactes[0], 5.0);
    }

    #[test]
    fn adr204_d2_la_charge_d_un_propulseur_d_arbre_va_comme_le_carre_du_regime() {
        let desc = helice();
        let nominal = 2400.0 / RPM_PER_RAD_S;
        let (couple, poussee) = shaft_load(&desc, 1.0, nominal);
        assert!((couple - 180.0).abs() < 1e-3 && (poussee - 2500.0).abs() < 1e-2);
        let (couple, poussee) = shaft_load(&desc, 1.0, nominal / 2.0);
        assert!((couple - 45.0).abs() < 1e-3 && (poussee - 625.0).abs() < 1e-2);
        let (couple, poussee) = shaft_load(&desc, 0.5, -nominal);
        assert!(
            (couple + 90.0).abs() < 1e-3,
            "il freine l'arbre dans les deux sens"
        );
        assert!((poussee + 625.0).abs() < 1e-2, "en arrière, × reverse");
        assert_eq!(shaft_load(&tuyere(), 1.0, nominal), (0.0, 0.0));
    }

    #[test]
    fn adr204_d2_une_reponse_plus_courte_que_le_sous_pas_pose_la_commande_sans_la_depasser() {
        let mut vive = tuyere();
        vive.store = NO_STORE;
        vive.consumption.clear();
        vive.response = 0.001;
        let mut niveau = 0.0;
        let mut reserves = [0.0; MAX_STORES];
        assert_eq!(
            step_direct(&vive, 0.6, &mut niveau, &mut reserves, DT),
            2400.0
        );
        assert_eq!(niveau, 0.6, "posée, sans dépasser");
    }

    #[test]
    fn adr213_d4_une_helice_a_l_eau_suit_sa_part_immergee_et_la_densite() {
        let helice = Propeller {
            medium: propeller_medium::WATER,
            diameter: 0.4,
            ..Propeller::default()
        };
        assert_eq!(
            helice.medium_factor(0.0, 1000.0),
            0.0,
            "hors de l'eau, rien"
        );
        assert_eq!(helice.medium_factor(1.0, 1000.0), 1.0);
        assert_eq!(helice.medium_factor(0.5, 1000.0), 0.5);
        assert!(
            (helice.medium_factor(1.0, 1025.0) - 1.025).abs() < 1e-6,
            "l'eau de mer pousse plus"
        );
        assert_eq!(helice.medium_factor(1.0, 0.0), 0.0);
        assert_eq!(helice.medium_factor(f32::NAN, 1000.0), 0.0);
        let air = Propeller {
            medium: propeller_medium::AIR,
            ..helice
        };
        assert_eq!(
            air.medium_factor(0.25, REFERENCE_AIR_DENSITY),
            0.75,
            "dans l'air standard, la part sèche, au bit près d'avant la densité"
        );
        assert_eq!(air.medium_factor(0.0, REFERENCE_AIR_DENSITY), 1.0);
        assert_eq!(
            air.medium_factor(0.0, 2.0 * REFERENCE_AIR_DENSITY),
            2.0,
            "deux fois plus dense, deux fois la poussée"
        );
        assert_eq!(air.medium_factor(0.0, 0.0), 0.0, "sans air, rien");
        assert_eq!(air.medium_factor(0.0, f32::NAN), 0.0);
        assert_eq!(
            Propeller::default().medium_factor(0.0, 0.0),
            1.0,
            "tout milieu : ADR-204 à l'identique"
        );
    }

    #[test]
    fn adr213_d4_la_poussee_tombe_a_zero_a_la_vitesse_d_avance() {
        let helice = Propeller {
            advance_speed: 8.0,
            ..Propeller::default()
        };
        assert_eq!(
            helice.advance_factor(0.0, 1.0),
            1.0,
            "à l'arrêt, toute la poussée"
        );
        assert_eq!(helice.advance_factor(4.0, 1.0), 0.5);
        assert_eq!(
            helice.advance_factor(8.0, 1.0),
            0.0,
            "à l'avance déclarée, plus rien"
        );
        assert_eq!(
            helice.advance_factor(4.0, 0.5),
            0.0,
            "à mi-régime, l'avance limite est moitié"
        );
        assert_eq!(
            helice.advance_factor(-3.0, 1.0),
            1.0,
            "en recul, pas plus qu'à l'arrêt"
        );
        assert_eq!(helice.advance_factor(1.0, 0.0), 0.0);
        assert_eq!(
            Propeller::default().advance_factor(50.0, 1.0),
            1.0,
            "sans avance déclarée, aucune perte"
        );
    }

    #[test]
    fn adr213_d4_une_helice_hors_bornes_est_refusee() {
        assert!(Propeller::default().is_valid());
        for faute in [
            Propeller {
                medium: 3,
                ..Propeller::default()
            },
            Propeller {
                diameter: -1.0,
                ..Propeller::default()
            },
            Propeller {
                advance_speed: f32::NAN,
                ..Propeller::default()
            },
            Propeller {
                inertia: 2.0e3,
                ..Propeller::default()
            },
            Propeller {
                reaction_torque: 2.0e6,
                ..Propeller::default()
            },
        ] {
            assert!(!faute.is_valid(), "{faute:?}");
        }
    }

    fn courbe(points: &[[f32; 2]]) -> Curve {
        let mut courbe = Curve {
            count: points.len() as u8,
            ..Curve::default()
        };
        courbe.points[..points.len()].copy_from_slice(points);
        courbe
    }

    #[test]
    fn adr214_d5_une_courbe_s_interpole_et_se_borne() {
        let vide = Curve::default();
        assert_eq!(vide.at(12.0), 1.0, "sans point, le facteur est 1");
        assert!(vide.is_valid());
        let entree = courbe(&[[0.0, 0.0], [40.0, 1.0], [100.0, 1.5]]);
        assert!(entree.is_valid());
        assert_eq!(entree.at(-5.0), 0.0, "avant le premier point, sa valeur");
        assert_eq!(entree.at(0.0), 0.0, "à l'arrêt, rien");
        assert_eq!(entree.at(20.0), 0.5);
        assert_eq!(entree.at(40.0), 1.0);
        assert_eq!(entree.at(70.0), 1.25);
        assert_eq!(entree.at(500.0), 1.5, "au-delà, la valeur de l'extrémité");
        assert_eq!(entree.at(f32::NAN), 1.0);
        assert_eq!(entree.reach(), 100.0);
        assert!(!courbe(&[[1.0, 1.0], [1.0, 2.0]]).is_valid(), "x croissant");
        assert!(!courbe(&[[0.0, 5.0]]).is_valid(), "facteur au plus 4");
        assert!(!courbe(&[[0.0, f32::NAN]]).is_valid());
        let mut trop = vide;
        trop.count = 7;
        assert!(!trop.is_valid());
    }

    #[test]
    fn adr214_d5_le_cyclique_suit_l_entree_ou_la_source_et_se_borne() {
        let rotor = Rotor {
            tilt_slope: 0.1,
            pitch_gain: 1.0,
            roll_gain: -2.0,
            ..Rotor::default()
        };
        assert!(rotor.is_valid());
        assert_eq!(rotor.cyclic(0.5, 0.25), (0.5, -0.5));
        assert_eq!(rotor.cyclic(1.0, 1.0), (1.0, -1.0), "borné à ±1");
        assert_eq!(rotor.cyclic(f32::NAN, 0.0), (0.0, 0.0));
        let source = Rotor {
            flags: rotor_flags::PITCH_SOURCE,
            pitch_command: -0.75,
            ..rotor
        };
        assert_eq!(
            source.cyclic(1.0, 0.25),
            (-0.75, -0.5),
            "le tangage à sa source, le roulis à l'entrée"
        );
    }

    #[test]
    fn adr214_d5_l_autorotation_donne_un_couple_a_la_descente_seulement() {
        let rotor = Rotor {
            autorotation: 30.0,
            ..Rotor::default()
        };
        assert_eq!(rotor.autorotation_torque(4.0, 1.0), 120.0);
        assert_eq!(rotor.autorotation_torque(4.0, 0.5), 60.0, "air moins dense");
        assert_eq!(rotor.autorotation_torque(-4.0, 1.0), 0.0, "en montée, rien");
        assert_eq!(rotor.autorotation_torque(f32::NAN, 1.0), 0.0);
        assert_eq!(Rotor::default().autorotation_torque(9.0, 1.0), 0.0);
    }

    #[test]
    fn adr214_d5_un_rotor_hors_bornes_est_refuse() {
        assert!(Rotor::default().is_valid());
        for faute in [
            Rotor {
                tilt_slope: 1.5,
                ..Rotor::default()
            },
            Rotor {
                tilt_slope: f32::NAN,
                ..Rotor::default()
            },
            Rotor {
                autorotation: -1.0,
                ..Rotor::default()
            },
            Rotor {
                pitch_gain: 9.0,
                ..Rotor::default()
            },
            Rotor {
                roll_command: 2.0,
                ..Rotor::default()
            },
            Rotor {
                flags: 4,
                ..Rotor::default()
            },
            Rotor {
                ground: courbe(&[[-1.0, 1.0]]),
                ..Rotor::default()
            },
            Rotor {
                inlet: courbe(&[[1.0, 1.0], [0.0, 1.0]]),
                ..Rotor::default()
            },
        ] {
            assert!(!faute.is_valid(), "{faute:?}");
        }
    }
}
