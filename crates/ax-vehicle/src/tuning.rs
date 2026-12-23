//! Les paramètres réglés d'une instance (ADR-167 D1, D6).
//!
//! Java compose les causes et envoie la valeur effective de chaque paramètre ; ce module en dérive la description
//! que le pas lit, depuis la description de **base** de la definition, sans jamais la toucher. NaN garde la base :
//! c'est ainsi que se dit un paramètre que l'instance n'a pas, ou qu'elle ne règle pas.

use ax_model::dm::vehicle::{VehicleDesc, MAX_MOTORS, MAX_THRUSTERS};

use crate::engine;

/// Les valeurs effectives des paramètres natifs d'un véhicule, NaN pour garder la base. Les facteurs valent 1 à la
/// base ; les rapports, s'il y en a, sont la table entière de la definition, point mort compris.
#[derive(Debug, Clone, PartialEq)]
pub struct Tuning {
    /// Le pic de la courbe de couple, en N·m.
    pub torque: f32,
    /// Le régime du limiteur, en tr/min.
    pub max_rpm: f32,
    /// Le rapport de pont.
    pub final_drive: f32,
    /// La durée d'un passage, en secondes.
    pub shift_time: f32,
    /// Le couple de freinage avant, en N·m.
    pub brake_front: f32,
    /// Le couple de freinage arrière, en N·m.
    pub brake_rear: f32,
    /// Le couple du frein à main, en N·m.
    pub handbrake: f32,
    /// Facteur de `mu_long` et `mu_lat` de chaque roue.
    pub grip: f32,
    /// Facteur de la raideur de chaque suspension.
    pub stiffness: f32,
    /// Facteur des amortissements de chaque suspension.
    pub damping: f32,
    /// Le braquage maximal, en radians.
    pub max_angle: f32,
    /// Le coefficient de traînée.
    pub drag: f32,
    /// L'appui avant.
    pub downforce_front: f32,
    /// L'appui arrière.
    pub downforce_rear: f32,
    /// Le pic de la courbe de chaque moteur électrique, à son rang, en N·m (ADR-182 D4).
    pub motors: [f32; MAX_MOTORS],
    /// Le facteur de la récupération de chaque moteur électrique, à son rang : 1 à la fiche, 0 aucune (ADR-182, F).
    pub regen: [f32; MAX_MOTORS],
    /// La poussée maximale de chaque propulseur, à son rang, en newtons (ADR-204 D2).
    pub thrusters: [f32; MAX_THRUSTERS],
    /// Le facteur du couple de l'équilibre, dans [0, 1] (ADR-215 D7).
    pub balance_assist: f32,
    /// Le couple le plus fort de l'équilibre, en N·m (ADR-215 D7).
    pub balance_max_torque: f32,
    /// La plus forte force qu'un pied de marcheur exerce, en newtons (ADR-219 D9) ; NaN garde la fiche.
    pub legs_max_force: f32,
    /// Le facteur de la vitesse voulue d'un marcheur (ADR-219 D9), 1 à la fiche.
    pub legs_speed_scale: f32,
    /// La table des rapports, vide pour garder celle de la base.
    pub gears: Vec<f32>,
}

impl Tuning {
    /// Aucun réglage : la base en tout.
    #[must_use]
    pub fn base() -> Self {
        Self {
            torque: f32::NAN,
            max_rpm: f32::NAN,
            final_drive: f32::NAN,
            shift_time: f32::NAN,
            brake_front: f32::NAN,
            brake_rear: f32::NAN,
            handbrake: f32::NAN,
            grip: f32::NAN,
            stiffness: f32::NAN,
            damping: f32::NAN,
            max_angle: f32::NAN,
            drag: f32::NAN,
            downforce_front: f32::NAN,
            downforce_rear: f32::NAN,
            motors: [f32::NAN; MAX_MOTORS],
            regen: [f32::NAN; MAX_MOTORS],
            thrusters: [f32::NAN; MAX_THRUSTERS],
            balance_assist: f32::NAN,
            balance_max_torque: f32::NAN,
            legs_max_force: f32::NAN,
            legs_speed_scale: f32::NAN,
            gears: Vec::new(),
        }
    }

    /// La description effective, dérivée de la base.
    ///
    /// - le couple met la courbe à l'échelle de son pic, sa forme gardée ; un moteur sans couple n'a rien à mettre à
    ///   l'échelle ;
    /// - le limiteur emmène les seuils de la boîte automatique dans le même rapport ; la courbe n'est pas étirée ;
    /// - les facteurs multiplient les valeurs de chaque roue ;
    /// - une table de rapports d'une autre longueur que celle de la base est ignorée, comme une valeur non finie
    ///   autre que NaN : Java les a déjà bornées, le natif ne devine rien.
    #[must_use]
    pub fn apply(&self, base: &VehicleDesc) -> VehicleDesc {
        let mut desc = base.clone();
        if let Some(torque) = finite(self.torque) {
            let peak = engine::peak_torque(&base.torque_curve);
            if peak > 0.0 {
                let scale = torque / peak;
                for point in &mut desc.torque_curve {
                    point[1] *= scale;
                }
            }
        }
        if let Some(max_rpm) = finite(self.max_rpm) {
            let ratio = max_rpm / base.engine.max_rpm;
            desc.engine.max_rpm = max_rpm;
            desc.transmission.auto_shift_up_rpm = base.transmission.auto_shift_up_rpm * ratio;
            desc.transmission.auto_shift_down_rpm = base.transmission.auto_shift_down_rpm * ratio;
        }
        set(&mut desc.transmission.final_drive, self.final_drive);
        set(&mut desc.transmission.shift_time, self.shift_time);
        set(&mut desc.brakes.max_torque_front, self.brake_front);
        set(&mut desc.brakes.max_torque_rear, self.brake_rear);
        set(&mut desc.brakes.handbrake_torque, self.handbrake);
        set(&mut desc.steering.max_angle, self.max_angle);
        set(&mut desc.aero.drag_coefficient, self.drag);
        set(&mut desc.aero.downforce_front, self.downforce_front);
        set(&mut desc.aero.downforce_rear, self.downforce_rear);
        // Le couple d'un moteur électrique met sa courbe à l'échelle de son pic, comme celui du moteur à combustion.
        for (rank, (motor, of)) in desc.motors.iter_mut().zip(&base.motors).enumerate() {
            let Some(torque) = self.motors.get(rank).copied().and_then(finite) else {
                continue;
            };
            let peak = engine::peak_torque(&of.torque_curve);
            if peak > 0.0 {
                let scale = torque / peak;
                for (point, from) in motor.torque_curve.iter_mut().zip(&of.torque_curve) {
                    point[1] = from[1] * scale;
                }
            }
        }
        // La récupération d'un moteur électrique multiplie ses deux couples : au lever de pied et au frein.
        for (rank, (motor, of)) in desc.motors.iter_mut().zip(&base.motors).enumerate() {
            let Some(factor) = self.regen.get(rank).copied().and_then(finite) else {
                continue;
            };
            motor.regen_lift_off = of.regen_lift_off * factor;
            motor.regen_brake = of.regen_brake * factor;
        }
        // ADR-204 D2 : la poussée maximale d'un propulseur, telle quelle ; Java l'a bornée.
        for (thruster, value) in desc.thrusters.iter_mut().zip(self.thrusters) {
            set(&mut thruster.max_thrust, value);
        }
        // ADR-215 D7 : l'équilibre, s'il est déclaré ; le facteur borné à [0, 1], le couple à ce qui n'est pas négatif.
        if let Some(balance) = desc.balance.as_mut() {
            if let Some(assist) = finite(self.balance_assist) {
                balance.assist = assist.clamp(0.0, 1.0);
            }
            if let Some(torque) = finite(self.balance_max_torque) {
                balance.max_torque = torque.max(0.0);
            }
        }
        // ADR-219 D4, D9 : l'équilibre d'un marcheur reprend les deux mêmes paramètres que celui des roues.
        if let Some(legs) = desc.legs.as_mut() {
            if let Some(balance) = legs.balance.as_mut() {
                if let Some(assist) = finite(self.balance_assist) {
                    balance.assist = assist.clamp(0.0, 1.0);
                }
                if let Some(torque) = finite(self.balance_max_torque) {
                    balance.max_torque = torque.max(0.0);
                }
            }
            if let Some(force) = finite(self.legs_max_force) {
                legs.max_force = force.max(0.0);
            }
            if let Some(scale) = finite(self.legs_speed_scale) {
                legs.speed_scale = scale.max(0.0);
            }
        }
        for (wheel, of) in desc.wheels.iter_mut().zip(&base.wheels) {
            if let Some(grip) = finite(self.grip) {
                wheel.mu_long = of.mu_long * grip;
                wheel.mu_lat = of.mu_lat * grip;
            }
            if let Some(stiffness) = finite(self.stiffness) {
                wheel.suspension.stiffness = of.suspension.stiffness * stiffness;
            }
            if let Some(damping) = finite(self.damping) {
                wheel.suspension.damping_compression = of.suspension.damping_compression * damping;
                wheel.suspension.damping_rebound = of.suspension.damping_rebound * damping;
            }
        }
        if self.gears.len() == base.gears.len() {
            for (gear, value) in desc.gears.iter_mut().zip(&self.gears) {
                set(gear, *value);
            }
        }
        desc
    }
}

fn finite(value: f32) -> Option<f32> {
    value.is_finite().then_some(value)
}

fn set(field: &mut f32, value: f32) {
    if let Some(value) = finite(value) {
        *field = value;
    }
}

#[cfg(test)]
mod tests {
    use super::Tuning;
    use crate::tests_support::vehicule as description;

    #[test]
    fn sans_reglage_la_base_en_tout() {
        let base = description();
        assert_eq!(Tuning::base().apply(&base), base);
    }

    #[test]
    fn le_couple_met_la_courbe_a_l_echelle_et_le_limiteur_emmene_les_seuils() {
        let base = description();
        let peak = crate::engine::peak_torque(&base.torque_curve);
        let reglee = Tuning {
            torque: peak * 1.5,
            max_rpm: base.engine.max_rpm * 1.25,
            ..Tuning::base()
        }
        .apply(&base);
        for (a, b) in reglee.torque_curve.iter().zip(&base.torque_curve) {
            assert_eq!(a[0], b[0], "les régimes ne bougent pas");
            assert!((a[1] - b[1] * 1.5).abs() < 1e-3, "{a:?} {b:?}");
        }
        assert!((crate::engine::peak_torque(&reglee.torque_curve) - peak * 1.5).abs() < 1e-3);
        assert!(
            (reglee.transmission.auto_shift_up_rpm - base.transmission.auto_shift_up_rpm * 1.25)
                .abs()
                < 1e-3
        );
    }

    #[test]
    fn les_facteurs_multiplient_chaque_roue_et_les_rapports_se_posent_par_table() {
        let base = description();
        let mut gears = base.gears.clone();
        if let Some(first) = gears.iter_mut().find(|gear| **gear > 0.0) {
            *first *= 0.8;
        }
        let reglee = Tuning {
            grip: 1.2,
            stiffness: 0.5,
            damping: 2.0,
            gears: gears.clone(),
            ..Tuning::base()
        }
        .apply(&base);
        for (a, b) in reglee.wheels.iter().zip(&base.wheels) {
            assert!((a.mu_long - b.mu_long * 1.2).abs() < 1e-6);
            assert!((a.mu_lat - b.mu_lat * 1.2).abs() < 1e-6);
            assert!((a.suspension.stiffness - b.suspension.stiffness * 0.5).abs() < 1e-6);
            assert!(
                (a.suspension.damping_rebound - b.suspension.damping_rebound * 2.0).abs() < 1e-6
            );
        }
        assert_eq!(reglee.gears, gears);
        let mal = Tuning {
            gears: vec![1.0],
            ..Tuning::base()
        }
        .apply(&base);
        assert_eq!(
            mal.gears, base.gears,
            "une table d'une autre longueur est ignorée"
        );
    }

    #[test]
    fn adr182_la_recuperation_met_a_l_echelle_les_couples_de_regeneration() {
        let mut base = description();
        base.motors.push(ax_model::dm::vehicle::MotorDesc {
            store: 0,
            coupling: 0,
            wheels: 0b1100,
            max_rpm: 9000.0,
            efficiency: 0.9,
            ratio: 8.0,
            regen_lift_off: 20.0,
            regen_brake: 60.0,
            regen_efficiency: 0.7,
            torque_curve: vec![[0.0, 150.0], [9000.0, 60.0]],
        });
        assert_eq!(Tuning::base().apply(&base), base, "sans réglage, la fiche");
        let reglee = |facteur: f32| {
            Tuning {
                regen: [facteur, f32::NAN, f32::NAN, f32::NAN],
                ..Tuning::base()
            }
            .apply(&base)
        };
        let double = reglee(2.0);
        assert_eq!(
            (
                double.motors[0].regen_lift_off,
                double.motors[0].regen_brake
            ),
            (40.0, 120.0)
        );
        assert_eq!(
            double.motors[0].regen_efficiency, 0.7,
            "le rendement ne bouge pas"
        );
        assert_eq!(double.motors[0].torque_curve, base.motors[0].torque_curve);
        let aucune = reglee(0.0);
        assert_eq!(
            (
                aucune.motors[0].regen_lift_off,
                aucune.motors[0].regen_brake
            ),
            (0.0, 0.0)
        );
    }

    #[test]
    fn une_valeur_non_finie_garde_la_base() {
        let base = description();
        let reglee = Tuning {
            brake_front: f32::INFINITY,
            drag: 0.4,
            ..Tuning::base()
        }
        .apply(&base);
        assert_eq!(reglee.brakes.max_torque_front, base.brakes.max_torque_front);
        assert_eq!(reglee.aero.drag_coefficient, 0.4);
    }
    #[test]
    fn adr215_d7_l_equilibre_se_regle_borne_et_seulement_s_il_est_declare() {
        let mut base = description();
        let sans = Tuning {
            balance_assist: 0.5,
            balance_max_torque: 10.0,
            ..Tuning::base()
        };
        assert_eq!(sans.apply(&base).balance, None, "rien à régler sans bloc");
        base.balance = Some(ax_model::dm::vehicle::BalanceDesc {
            max_lean: 0.8,
            fall_angle: 1.0,
            response: 8.0,
            damping: 1.0,
            max_torque: 3000.0,
            rest_speed: 1.0,
            parked: ax_model::dm::vehicle::balance_parked::UPRIGHT,
            rider_pitch_torque: 0.0,
            assist: 1.0,
        });
        let reglee = sans.apply(&base).balance.expect("déclaré");
        assert_eq!((reglee.assist, reglee.max_torque), (0.5, 10.0));
        let hors = Tuning {
            balance_assist: 3.0,
            balance_max_torque: -5.0,
            ..Tuning::base()
        }
        .apply(&base)
        .balance
        .expect("déclaré");
        assert_eq!((hors.assist, hors.max_torque), (1.0, 0.0), "bornés");
        assert_eq!(Tuning::base().apply(&base), base, "NaN garde la fiche");
    }
}
