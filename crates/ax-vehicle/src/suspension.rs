//! La suspension d'une roue par rayon (12.2, 12.3, ADR-159 D3).

use ax_model::dm::vehicle::SuspensionDesc;

/// Longueur du rayon de la roue, depuis son ancrage (12.2, R-1050 : le rayon de la roue compris).
#[must_use]
pub fn ray_length(desc: &SuspensionDesc, radius: f32) -> f32 {
    desc.rest_length + desc.max_travel + radius
}

/// La compression à la distance `distance` de l'ancrage : `0` au repos, `1` en butée, négative
/// quand la roue descend sous sa longueur de repos.
#[must_use]
pub fn compression(desc: &SuspensionDesc, radius: f32, distance: f32) -> f32 {
    (desc.rest_length + radius - distance) / desc.max_travel
}

/// La vitesse de compression, depuis la vitesse à laquelle le point de contact se rapproche de
/// l'ancrage (ADR-159 D3).
///
/// Sur un sol plat, c'est `d(compression)/dt`. Au bord d'un bloc, la distance saute d'un sous-pas à
/// l'autre : une différence finie y vaudrait un pic, qui porterait l'amortisseur à `max_force`.
#[must_use]
pub fn compression_rate(desc: &SuspensionDesc, approach_speed: f32) -> f32 {
    approach_speed / desc.max_travel
}

/// La force de suspension, en newtons (12.2).
///
/// `mass_ref` multiplie ressort **et** amortisseur (R-1060). La compression est bornée à 1 pour
/// le ressort : au-delà, la butée est le collider du châssis.
#[must_use]
pub fn force(desc: &SuspensionDesc, mass_ref: f32, compression: f32, rate: f32) -> f32 {
    let spring = desc.stiffness * compression.min(1.0) * mass_ref;
    let damping = if rate >= 0.0 {
        desc.damping_compression
    } else {
        desc.damping_rebound
    };
    (spring + damping * rate * mass_ref).clamp(0.0, desc.max_force)
}

/// La vitesse, en m/s, à laquelle un sol qui fuit ne reçoit plus rien de la suspension (ADR-248).
///
/// L'amortisseur retient la roue : la force de [`force`] s'annule quand le sol s'éloigne à `ressort / amortissement`. Un
/// corps libre n'emporte pas non plus plus d'énergie que le ressort n'en rend, `inverse_mass` étant l'inverse de sa masse
/// apparente au contact : c'est la seule borne d'une suspension sans amortissement de détente.
#[must_use]
pub fn release_speed(
    desc: &SuspensionDesc,
    mass_ref: f32,
    compression: f32,
    inverse_mass: f32,
) -> f32 {
    let held = compression.clamp(0.0, 1.0);
    let spring = desc.stiffness * held;
    let stored = (spring * held * desc.max_travel * mass_ref * inverse_mass)
        .max(0.0)
        .sqrt();
    if desc.damping_rebound > 0.0 {
        stored.min(spring * desc.max_travel / desc.damping_rebound)
    } else {
        stored
    }
}

/// La force qu'un anti-roulis ajoute à la roue d'un essieu, en newtons (R-1061, ADR-159 D5) : sa raideur, relative à la
/// masse comme le ressort (R-1060), par l'écart de compression avec l'autre roue de l'essieu. Positive pour la roue la
/// plus comprimée, qu'elle charge ; négative pour l'autre, qu'elle soulage.
#[must_use]
pub fn anti_roll(desc: &SuspensionDesc, mass_ref: f32, compression: f32, other: f32) -> f32 {
    desc.anti_roll * (compression.min(1.0) - other.min(1.0)) * mass_ref
}

#[cfg(test)]
mod tests {
    use super::*;

    const GRAVITE: f32 = 9.81;
    const RAYON: f32 = 0.36;

    fn exemple() -> SuspensionDesc {
        SuspensionDesc {
            rest_length: 0.35,
            max_travel: 0.25,
            stiffness: 30.0,
            damping_compression: 2.3,
            damping_rebound: 2.8,
            max_force: 60_000.0,
            anti_roll: 0.0,
        }
    }

    #[test]
    fn t1716_un_sol_qui_fuit_a_la_vitesse_de_detente_ne_recoit_plus_rien() {
        let desc = exemple();
        for compression in [0.2, 0.7, 1.0, 1.4] {
            // Un corps très léger : seul l'amortisseur borne.
            let v = release_speed(&desc, 500.0, compression, 10.0);
            assert_eq!(
                force(
                    &desc,
                    500.0,
                    compression,
                    compression_rate(&desc, -v * 1.001)
                ),
                0.0
            );
            assert!(
                force(
                    &desc,
                    500.0,
                    compression,
                    compression_rate(&desc, -v * 0.99)
                ) > 0.0
            );
        }
        assert_eq!(release_speed(&desc, 500.0, -0.3, 10.0), 0.0);
        // Sans amortissement, l'énergie du ressort : ½·k·c²·course = ½·v² par kilogramme.
        let sans = SuspensionDesc {
            damping_rebound: 0.0,
            ..desc
        };
        let v = release_speed(&sans, 500.0, 1.0, 0.1);
        let energie = 0.5 * 30.0 * 500.0 * 0.25;
        assert!((0.5 * v * v / 0.1 - energie).abs() < 1.0e-2 * energie);
        // Un corps lourd n'atteint pas la vitesse de l'amortisseur : l'énergie du ressort ne suffit pas.
        assert!(release_speed(&desc, 500.0, 1.0, 1.0e-4) < release_speed(&desc, 500.0, 1.0, 1.0));
    }

    #[test]
    fn r1050_le_rayon_comprend_le_rayon_de_la_roue() {
        assert!((ray_length(&exemple(), RAYON) - 0.96).abs() < 1e-5);
    }

    #[test]
    fn la_compression_vaut_zero_au_repos_et_un_en_butee() {
        let s = exemple();
        assert!(compression(&s, RAYON, 0.71).abs() < 1e-5);
        assert!((compression(&s, RAYON, 0.46) - 1.0).abs() < 1e-5);
        assert!(compression(&s, RAYON, 0.96) < 0.0);
    }

    #[test]
    fn r1060_l_equilibre_ne_depend_pas_de_la_masse() {
        let s = exemple();
        let c = GRAVITE / s.stiffness;
        for masse in [75.0, 300.0, 4000.0] {
            let ecart = force(&s, masse, c, 0.0) / (masse * GRAVITE) - 1.0;
            assert!(ecart.abs() < 1e-5, "masse {masse}");
        }
    }

    #[test]
    fn r1060_la_masse_multiplie_aussi_l_amortisseur() {
        let s = exemple();
        assert!((force(&s, 300.0, 0.0, 1.0) - 2.3 * 300.0).abs() < 1e-3);
        assert!((force(&s, 600.0, 0.0, 1.0) - 2.3 * 600.0).abs() < 1e-3);
    }

    #[test]
    fn compression_et_detente_ont_chacune_leur_amortissement() {
        let s = exemple();
        assert!((force(&s, 100.0, 0.5, -1.0) - (1500.0 - 280.0)).abs() < 1e-2);
        assert!((force(&s, 100.0, 0.5, 1.0) - (1500.0 + 230.0)).abs() < 1e-2);
    }

    #[test]
    fn r1061_l_anti_roulis_charge_la_roue_la_plus_comprimee() {
        let mut s = exemple();
        s.anti_roll = 20.0;
        assert!((anti_roll(&s, 100.0, 0.6, 0.4) - 400.0).abs() < 1e-2);
        assert!((anti_roll(&s, 100.0, 0.4, 0.6) + 400.0).abs() < 1e-2);
        assert_eq!(anti_roll(&s, 100.0, 0.5, 0.5), 0.0);
        assert!(
            (anti_roll(&s, 100.0, 3.0, 0.5) - 1000.0).abs() < 1e-2,
            "en butée au plus"
        );
        s.anti_roll = 0.0;
        assert_eq!(anti_roll(&s, 100.0, 0.9, 0.1), 0.0);
    }

    #[test]
    fn le_ressort_est_en_butee_au_dela_de_un() {
        let s = exemple();
        assert!((force(&s, 100.0, 1.0, 0.0) - force(&s, 100.0, 3.0, 0.0)).abs() < 1e-3);
    }

    #[test]
    fn la_force_ne_tire_jamais_et_reste_sous_son_plafond() {
        let s = exemple();
        assert!(force(&s, 100.0, -1.0, 0.0).abs() < 1e-6, "roue pendante");
        assert!(
            force(&s, 100.0, 0.1, -50.0).abs() < 1e-6,
            "détente violente"
        );
        assert!(
            (force(&s, 1e6, 1.0, 5.0) - s.max_force).abs() < 1e-3,
            "plafond"
        );
    }

    #[test]
    fn le_bord_d_un_bloc_ne_fait_pas_de_pic() {
        // La roue passe sur une marche : la distance saute, la vitesse du châssis non.
        let s = exemple();
        let lente = compression_rate(&s, 0.1);
        let sans_pic = force(&s, 300.0, 1.0, lente);
        assert!(sans_pic < 300.0 * (30.0 + 2.3 * lente) + 1.0);
        assert!(sans_pic < s.max_force);
    }
}
