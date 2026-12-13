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
}

impl Default for Shaft {
    fn default() -> Self {
        Self {
            pitch: [0.0; MAX_THRUSTERS],
            speed: 0.0,
            thrust: [0.0; MAX_THRUSTERS],
        }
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
}
