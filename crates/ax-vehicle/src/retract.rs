//! L'escamotage d'une roue (CAP-100, ADR-228) : le train d'atterrissage qui se range, la roue d'un amphibie qui remonte.
//!
//! Une roue escamotable tourne autour d'une charnière, glisse, ou les deux, de `0` (sortie) à `1` (rangée), à vitesse
//! constante : sa course entière dure `time`. Ce module donne la loi, sans monde ni état ; `ax-physics` tient la position
//! et la commande de chaque roue, et le client les rejoue à l'identique pour la prédiction.
//!
//! Une roue sortie rend son centre de la definition **au bit près** : aucun calcul ne s'y ajoute (C-16).

use ax_math::{Quat, Vec3};

/// Ce que l'escamotage d'une roue est, dans le repère du corps qui la porte.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Retract {
    /// La charnière de la jambe, en blocs.
    pub pivot: [f32; 3],
    /// L'axe de rotation ; de norme au moins [`Retract::MIN_AXIS`].
    pub axis: [f32; 3],
    /// L'angle de la course entière, en rad, signé, dans [−π ; π] ; 0 pour une jambe qui ne fait que glisser.
    pub angle: f32,
    /// Le glissement de la course entière, en blocs ; nul pour une jambe qui ne fait que tourner.
    pub offset: [f32; 3],
    /// La durée de la course entière, en s, dans [[`Retract::MIN_TIME`] ; [`Retract::MAX_TIME`]].
    pub time: f32,
    /// Vrai si la roue se range même quand le véhicule porte sur ses roues ; faux, elle attend qu'aucune ne touche.
    pub under_load: bool,
}

impl Retract {
    /// La plus petite norme d'axe admise.
    pub const MIN_AXIS: f32 = 1.0e-3;
    /// La plus petite durée d'une course, en s : un tick de Minecraft.
    pub const MIN_TIME: f32 = 0.05;
    /// La plus grande durée d'une course, en s.
    pub const MAX_TIME: f32 = 600.0;
    /// La plus grande coordonnée admise d'une charnière ou d'un glissement, en blocs.
    pub const MAX_LENGTH: f32 = 1024.0;

    /// Vrai pour un escamotage que le natif accepte (R-1110) : valeurs finies et bornées, axe non nul, et une course qui
    /// déplace quelque chose.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        let bounded = |v: &f32| v.is_finite() && v.abs() <= Self::MAX_LENGTH;
        let norm = self.axis.iter().map(|v| v * v).sum::<f32>();
        self.pivot.iter().all(bounded)
            && self.offset.iter().all(bounded)
            && self.axis.iter().all(|v| v.is_finite())
            && norm.is_finite()
            && norm >= Self::MIN_AXIS * Self::MIN_AXIS
            && self.angle.is_finite()
            && self.angle.abs() <= std::f32::consts::PI
            && (self.angle != 0.0 || self.offset.iter().any(|v| *v != 0.0))
            && self.time.is_finite()
            && (Self::MIN_TIME..=Self::MAX_TIME).contains(&self.time)
    }

    /// Le centre de la roue à la position `position`, dans le repère du corps ; `rest`, tel quel, quand elle est sortie.
    #[must_use]
    pub fn center(&self, rest: Vec3, position: f32) -> Vec3 {
        if position <= 0.0 {
            return rest;
        }
        let mut center = rest;
        if self.angle != 0.0 {
            let pivot = Vec3::from(self.pivot);
            let turn =
                Quat::from_axis_angle(Vec3::from(self.axis).normalize(), self.angle * position);
            center = pivot + turn * (rest - pivot);
        }
        center + Vec3::from(self.offset) * position
    }

    /// La position après `dt`, vers `target` : elle avance de `dt / time` au plus, et s'arrête sur sa cible. `held` (le
    /// véhicule porte sur ses roues) retient une roue qui se range, jamais une roue qui sort, sauf `under_load`.
    #[must_use]
    pub fn advance(&self, position: f32, target: f32, held: bool, dt: f32) -> f32 {
        let step = dt / self.time;
        if target > position {
            if held && !self.under_load {
                position
            } else {
                (position + step).min(target)
            }
        } else {
            (position - step).max(target)
        }
    }

    /// Une borne de la distance du centre de la roue à l'origine de son corps, à toute position de sa course.
    #[must_use]
    pub fn reach(&self, rest: Vec3) -> f32 {
        let pivot = Vec3::from(self.pivot);
        let swing = if self.angle == 0.0 {
            rest.length()
        } else {
            pivot.length() + (rest - pivot).length()
        };
        swing + Vec3::from(self.offset).length()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn jambe() -> Retract {
        Retract {
            pivot: [1.0, 0.0, 0.0],
            axis: [0.0, 0.0, 2.0],
            angle: std::f32::consts::FRAC_PI_2,
            offset: [0.0; 3],
            time: 2.0,
            under_load: false,
        }
    }

    #[test]
    fn cap100_une_roue_sortie_garde_son_centre_au_bit_pres() {
        let rest = Vec3::new(0.1, -0.7, 0.3);
        let center = jambe().center(rest, 0.0);
        assert_eq!(
            center.to_array().map(f32::to_bits),
            rest.to_array().map(f32::to_bits)
        );
    }

    #[test]
    fn cap100_la_jambe_tourne_autour_de_sa_charniere_et_glisse() {
        let rest = Vec3::new(1.0, -1.0, 0.5);
        // Un quart de tour autour de +Z, l'axe mis à l'unité : la jambe pendue passe à +X.
        let rangee = jambe().center(rest, 1.0);
        assert!(
            (rangee - Vec3::new(2.0, 0.0, 0.5)).length() < 1.0e-5,
            "{rangee:?}"
        );
        let moitie = jambe().center(rest, 0.5);
        let demi = std::f32::consts::FRAC_1_SQRT_2;
        assert!(
            (moitie - Vec3::new(1.0 + demi, -demi, 0.5)).length() < 1.0e-5,
            "{moitie:?}"
        );
        let glisse = Retract {
            angle: 0.0,
            offset: [0.0, 0.8, -0.2],
            ..jambe()
        };
        assert!((glisse.center(rest, 0.5) - Vec3::new(1.0, -0.6, 0.4)).length() < 1.0e-6);
        let deux = Retract {
            offset: [0.0, 0.8, 0.0],
            ..jambe()
        };
        assert!((deux.center(rest, 1.0) - Vec3::new(2.0, 0.8, 0.5)).length() < 1.0e-5);
    }

    #[test]
    fn cap100_la_course_dure_son_temps_et_s_arrete_sur_sa_cible() {
        let jambe = jambe();
        assert_eq!(jambe.advance(0.0, 1.0, false, 0.5), 0.25);
        assert_eq!(jambe.advance(0.9, 1.0, false, 0.5), 1.0);
        assert_eq!(jambe.advance(0.5, 0.6, false, 0.5), 0.6);
        assert_eq!(jambe.advance(1.0, 0.0, false, 0.5), 0.75);
        assert_eq!(jambe.advance(0.1, 0.0, false, 0.5), 0.0);
        assert_eq!(jambe.advance(0.4, 0.4, false, 0.5), 0.4);
    }

    #[test]
    fn cap100_une_roue_qui_porte_ne_se_range_pas_mais_sort() {
        let jambe = jambe();
        assert_eq!(jambe.advance(0.25, 1.0, true, 0.5), 0.25);
        assert_eq!(jambe.advance(0.5, 0.0, true, 0.5), 0.25);
        let plie = Retract {
            under_load: true,
            ..jambe
        };
        assert_eq!(plie.advance(0.25, 1.0, true, 0.5), 0.5);
    }

    #[test]
    fn cap100_la_borne_couvre_toute_la_course() {
        let rest = Vec3::new(1.0, -1.0, 0.5);
        for jambe in [
            jambe(),
            Retract {
                angle: -3.0,
                offset: [0.5, 0.4, -0.3],
                ..jambe()
            },
            Retract {
                angle: 0.0,
                offset: [0.0, 2.0, 0.0],
                ..jambe()
            },
        ] {
            let bound = jambe.reach(rest);
            for step in 0..=20 {
                let center = jambe.center(rest, step as f32 / 20.0);
                assert!(
                    center.length() <= bound + 1.0e-5,
                    "{center:?} hors de {bound}"
                );
            }
        }
        // Sans rotation, la borne ne compte pas la charnière.
        let glisse = Retract {
            angle: 0.0,
            offset: [0.0, 2.0, 0.0],
            pivot: [9.0; 3],
            ..jambe()
        };
        assert!((glisse.reach(rest) - (rest.length() + 2.0)).abs() < 1.0e-5);
        let tourne = Retract {
            pivot: [0.0, 3.0, 0.0],
            ..jambe()
        };
        assert!((tourne.reach(Vec3::new(0.0, 1.0, 0.0)) - 5.0).abs() < 1.0e-5);
    }

    #[test]
    fn cap100_un_escamotage_hors_bornes_est_refuse() {
        let bon = jambe();
        assert!(bon.is_valid());
        for limite in [
            Retract {
                angle: std::f32::consts::PI,
                ..bon
            },
            Retract {
                angle: 0.0,
                offset: [0.0, 0.0, 0.1],
                ..bon
            },
            Retract {
                time: Retract::MIN_TIME,
                ..bon
            },
            Retract {
                time: Retract::MAX_TIME,
                ..bon
            },
            Retract {
                pivot: [-Retract::MAX_LENGTH, 0.0, 0.0],
                ..bon
            },
            Retract {
                axis: [Retract::MIN_AXIS, 0.0, 0.0],
                ..bon
            },
        ] {
            assert!(limite.is_valid(), "{limite:?}");
        }
        for refuse in [
            Retract { angle: 0.0, ..bon },
            Retract { angle: 3.2, ..bon },
            Retract { angle: -3.2, ..bon },
            Retract {
                angle: f32::NAN,
                ..bon
            },
            Retract {
                axis: [0.0; 3],
                ..bon
            },
            Retract {
                axis: [Retract::MIN_AXIS * 0.5, 0.0, 0.0],
                ..bon
            },
            Retract {
                axis: [f32::INFINITY, 0.0, 0.0],
                ..bon
            },
            Retract {
                axis: [f32::MAX, 0.0, 0.0],
                ..bon
            },
            Retract {
                pivot: [0.0, f32::NAN, 0.0],
                ..bon
            },
            Retract {
                pivot: [0.0, 1025.0, 0.0],
                ..bon
            },
            Retract {
                offset: [0.0, -1025.0, 0.0],
                ..bon
            },
            Retract {
                offset: [f32::NAN, 0.0, 0.0],
                ..bon
            },
            Retract { time: 0.0, ..bon },
            Retract { time: 0.04, ..bon },
            Retract { time: 601.0, ..bon },
            Retract {
                time: f32::NAN,
                ..bon
            },
        ] {
            assert!(!refuse.is_valid(), "{refuse:?}");
        }
    }
}
