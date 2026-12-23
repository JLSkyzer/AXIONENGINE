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
}

impl Default for Shaft {
    fn default() -> Self {
        Self {
            pitch: [0.0; MAX_THRUSTERS],
            speed: 0.0,
            thrust: [0.0; MAX_THRUSTERS],
            inertia: SHAFT_INERTIA,
        }
    }
}

/// Le milieu où pousse une hélice (ADR-213 D4), champ `medium` de [`Propeller`].
pub mod propeller_medium {
    /// Tout milieu : le comportement d'ADR-204, à l'identique. Le défaut.
    pub const ANY: u8 = 0;
    /// L'eau : la poussée et la charge suivent la part immergée du disque et la masse volumique du fluide.
    pub const WATER: u8 = 1;
    /// L'air : la poussée et la charge suivent la part sèche du disque.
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

    /// Le facteur du milieu (ADR-213 D4) : 1 en tout milieu ; à l'eau, `part · ρ / 1000` ; dans l'air, `1 − part`.
    /// `part` est la part immergée du disque, de 0 à 1, `density` la masse volumique moyenne du fluide qui la couvre.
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
            propeller_medium::AIR => 1.0 - part,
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
            air.medium_factor(0.25, 1000.0),
            0.75,
            "dans l'air, la part sèche"
        );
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
}
