//! La température d'un moteur ou d'un propulseur (ADR-214 D6, CAP-93).
//!
//! Des fonctions pures : la température monte avec la charge (`heat`, K/s), revient vers celle de l'air en `cooling`
//! secondes, plus vite quand l'air circule (`airflow_cooling`), et module le couple ou la poussée (`power`) et le temps du
//! démarreur (`crank`). Le monde les appelle à chaque sous-pas, dans l'ordre de la definition (C-16) ; elles
//! n'emploient ni `exp` ni aucune fonction transcendante : un refroidissement long (un véhicule endormi) se rattrape par
//! [`relax`], dont l'appelant donne la part qui reste, calculée par `det_exp`.

use ax_model::dm::vehicle::{ThermalDesc, MAX_THERMAL_VALUE};

/// Avance la température d'un sous-pas de `dt` secondes. `load` est la charge de 0 à 1 ; `heating` dit si la source
/// chauffe (un moteur arrêté ne chauffe pas) ; `air_temperature` est celle de l'air autour, `airspeed` la vitesse de l'air
/// sur le corps, en m/s. Bornée à `[0 ; 10⁴]` K.
#[must_use]
pub fn step(
    desc: &ThermalDesc,
    temperature: f32,
    load: f32,
    heating: bool,
    air_temperature: f32,
    airspeed: f32,
    dt: f32,
) -> f32 {
    let heat = if heating {
        desc.heat.at(load.clamp(0.0, 1.0)).unwrap_or(0.0)
    } else {
        0.0
    };
    let warmed = temperature + heat * dt;
    let tau = desc.cooling / (1.0 + desc.airflow_cooling * airspeed.max(0.0));
    let cooled = warmed + (air_temperature - warmed) * (dt / tau).min(1.0);
    cooled.clamp(0.0, MAX_THERMAL_VALUE)
}

/// Ramène la température vers celle de l'air : `retained` est la part de l'écart qui reste (de 0 à 1), que l'appelant tire
/// de `exp(−durée / τ)` avec le `det_exp` du monde.
#[must_use]
pub fn relax(temperature: f32, air_temperature: f32, retained: f32) -> f32 {
    (air_temperature + (temperature - air_temperature) * retained.clamp(0.0, 1.0))
        .clamp(0.0, MAX_THERMAL_VALUE)
}

/// La constante de temps de refroidissement à vitesse d'air nulle, en s : le `τ` de [`relax`] pour un véhicule endormi.
#[must_use]
pub fn cooling_time(desc: &ThermalDesc) -> f32 {
    desc.cooling
}

/// Le facteur de couple ou de poussée à cette température : 1 sans table `power`.
#[must_use]
pub fn power_factor(desc: Option<&ThermalDesc>, temperature: f32) -> f32 {
    desc.and_then(|desc| desc.power.at(temperature))
        .unwrap_or(1.0)
}

/// Le temps du démarreur à cette température : celui de la table `crank` s'il y en a une, sinon `base`. Sans démarreur
/// (`base` nul), rien ne démarre : 0.
#[must_use]
pub fn crank_time(desc: Option<&ThermalDesc>, temperature: f32, base: f32) -> f32 {
    if base <= 0.0 {
        return 0.0;
    }
    // Plancher à 1 ms : un temps nul dirait « pas de démarreur » à `EngineState::step`.
    desc.and_then(|desc| desc.crank.at(temperature))
        .unwrap_or(base)
        .max(1.0e-3)
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_model::dm::vehicle::{thermal_target, ThermalTable};

    fn table(points: &[[f32; 2]]) -> ThermalTable {
        let mut table = ThermalTable {
            count: u8::try_from(points.len()).expect("au plus six"),
            ..ThermalTable::default()
        };
        table.points[..points.len()].copy_from_slice(points);
        table
    }

    fn moteur() -> ThermalDesc {
        ThermalDesc {
            target: thermal_target::ENGINE,
            rank: 0,
            cooling: 40.0,
            airflow_cooling: 0.02,
            heat: table(&[[0.0, 0.2], [1.0, 2.5]]),
            power: table(&[[273.0, 0.7], [343.0, 1.0], [400.0, 1.0], [430.0, 0.6]]),
            crank: table(&[[253.0, 4.0], [293.0, 0.8]]),
        }
    }

    #[test]
    fn adr214_d6_la_temperature_monte_selon_la_charge_et_revient_vers_l_air() {
        let desc = moteur();
        // Pleine charge, immobile : +2,5 K/s moins le retour vers l'air (40 s).
        let mut t = 288.15;
        for _ in 0..4000 {
            t = step(&desc, t, 1.0, true, 288.15, 0.0, 0.05);
        }
        // À l'équilibre, 2,5 K/s = (T − T_air)/40 : 100 K de plus que l'air, à quelques pour cent près.
        assert!(
            (t - 388.15).abs() < 3.0,
            "après 200 s à pleine charge : {t}"
        );
        // Charge coupée, il redescend vers l'air.
        for _ in 0..4000 {
            t = step(&desc, t, 0.0, false, 288.15, 0.0, 0.05);
        }
        assert!((t - 288.15).abs() < 1.0, "200 s plus tard : {t}");
    }

    #[test]
    fn adr214_d6_l_air_qui_circule_refroidit_plus_vite() {
        let desc = moteur();
        let immobile = step(&desc, 400.0, 0.0, false, 288.15, 0.0, 1.0);
        let en_vol = step(&desc, 400.0, 0.0, false, 288.15, 50.0, 1.0);
        assert!(en_vol < immobile, "{en_vol} < {immobile}");
        // Deux fois plus vite à 50 m/s : 1 + 0,02 × 50.
        let part = |t: f32| (400.0 - t) / (400.0 - 288.15);
        assert!((part(en_vol) / part(immobile) - 2.0).abs() < 0.05);
    }

    #[test]
    fn adr214_d6_un_moteur_arrete_ne_chauffe_pas() {
        let desc = moteur();
        let t = step(&desc, 300.0, 1.0, false, 300.0, 0.0, 1.0);
        assert_eq!(t, 300.0);
    }

    #[test]
    fn adr214_d6_la_puissance_et_le_demarrage_suivent_la_temperature() {
        let desc = moteur();
        assert_eq!(power_factor(Some(&desc), 273.0), 0.7);
        assert_eq!(power_factor(Some(&desc), 343.0), 1.0);
        assert_eq!(power_factor(Some(&desc), 430.0), 0.6);
        assert_eq!(
            power_factor(Some(&desc), 500.0),
            0.6,
            "au-delà : l'extrémité"
        );
        assert_eq!(power_factor(None, 100.0), 1.0, "sans table, 1");
        // Le froid allonge le démarrage ; sans démarreur, rien ne démarre.
        assert_eq!(crank_time(Some(&desc), 253.0, 1.0), 4.0);
        assert!((crank_time(Some(&desc), 273.0, 1.0) - 2.4).abs() < 1.0e-5);
        assert_eq!(crank_time(Some(&desc), 330.0, 1.0), 0.8);
        assert_eq!(crank_time(Some(&desc), 253.0, 0.0), 0.0);
        assert_eq!(
            crank_time(None, 253.0, 1.5),
            1.5,
            "sans table, celui du moteur"
        );
    }

    #[test]
    fn adr214_d6_le_rattrapage_d_un_long_refroidissement() {
        assert_eq!(relax(400.0, 300.0, 1.0), 400.0);
        assert_eq!(relax(400.0, 300.0, 0.0), 300.0);
        assert_eq!(relax(400.0, 300.0, 0.5), 350.0);
        assert_eq!(
            relax(400.0, 300.0, 3.0),
            400.0,
            "une part hors bornes est bornée"
        );
    }

    #[test]
    fn adr214_d6_une_table_hors_bornes_est_refusee() {
        let mut desc = moteur();
        assert!(desc.is_sound());
        desc.power = table(&[[300.0, 5.0]]);
        assert!(!desc.is_sound(), "un facteur de plus de 4");
        let mut desc = moteur();
        desc.heat = table(&[[0.5, 1.0], [0.2, 2.0]]);
        assert!(!desc.is_sound(), "des charges désordonnées");
        let mut desc = moteur();
        desc.cooling = 0.0;
        assert!(!desc.is_sound(), "un refroidissement nul");
        let mut desc = moteur();
        desc.target = thermal_target::THRUSTER;
        assert!(!desc.is_sound(), "un propulseur n'a pas de démarreur");
        let mut desc = moteur();
        desc.heat.points[5] = [1.0, 1.0];
        assert!(!desc.is_sound(), "un point hors du compte doit être à zéro");
    }
}
