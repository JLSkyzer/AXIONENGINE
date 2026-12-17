//! L'équilibre d'un véhicule déclaré (ADR-215) : la consigne d'inclinaison, la correction bornée, la chute et l'arrêt.
//!
//! Repère du véhicule (§6.5) : -Z avant, +X droite, +Y haut. L'inclinaison `φ` est positive quand le haut du véhicule
//! penche à droite, comme un braquage positif tourne à droite.
//!
//! Le serveur et le client qui prédit exécutent ces fonctions à l'identique (C-16) : aucune fonction de la `libm` de la
//! plateforme n'y entre. L'arc tangente et la tangente sont écrites ici par additions, multiplications, divisions et
//! racines carrées, toutes correctement arrondies par IEEE 754, sans `mul_add`.

use ax_math::Vec3;
use ax_model::dm::vehicle::{balance_parked, BalanceDesc};

/// π / 2, en `f32`.
const HALF_PI: f32 = std::f32::consts::FRAC_PI_2;

/// La plus grande valeur absolue d'un braquage dont la tangente se calcule : au-delà, elle est bornée.
const MAX_STEER: f32 = 1.5;

/// L'arc tangente, par les seules opérations exactes d'IEEE 754.
///
/// Au-delà de 1 en valeur absolue, `atan x = ±π/2 − atan(1/x)` ; puis deux réductions de moitié de l'angle,
/// `atan x = 2·atan(x / (1 + √(1 + x²)))`, ramènent l'argument sous `tan(π/16) ≈ 0,199`, où sept termes de la série de
/// Taylor laissent une erreur sous 10⁻¹¹. Rend 0 pour ce qui n'est pas un nombre.
#[must_use]
pub fn atan(x: f32) -> f32 {
    if x.is_nan() {
        return 0.0;
    }
    if x.is_infinite() {
        return if x > 0.0 { HALF_PI } else { -HALF_PI };
    }
    let (sign, a) = if x < 0.0 { (-1.0, -x) } else { (1.0, x) };
    let (offset, a) = if a > 1.0 {
        (HALF_PI, -1.0 / a)
    } else {
        (0.0, a)
    };
    let mut t = a;
    for _ in 0..2 {
        t = t / (1.0 + (1.0 + t * t).sqrt());
    }
    let t2 = t * t;
    // t·(1 − t²/3 + t⁴/5 − t⁶/7 + t⁸/9 − t¹⁰/11 + t¹²/13), en Horner.
    let mut series = 1.0 / 13.0;
    for denominator in [11.0, 9.0, 7.0, 5.0, 3.0, 1.0] {
        series = 1.0 / denominator - t2 * series;
    }
    sign * (offset + 4.0 * t * series)
}

/// L'arc tangente de `y / x`, dans ]−π, π], par [`atan`]. Rend 0 pour `(0, 0)`.
#[must_use]
pub fn atan2(y: f32, x: f32) -> f32 {
    if x > 0.0 {
        atan(y / x)
    } else if x < 0.0 {
        if y >= 0.0 {
            atan(y / x) + std::f32::consts::PI
        } else {
            atan(y / x) - std::f32::consts::PI
        }
    } else if y > 0.0 {
        HALF_PI
    } else if y < 0.0 {
        -HALF_PI
    } else {
        0.0
    }
}

/// La tangente d'un angle borné à ±1,5 rad, par les séries du sinus et du cosinus (erreur sous 10⁻⁹ à la borne). Rend 0
/// pour ce qui n'est pas un nombre.
#[must_use]
pub fn tan(x: f32) -> f32 {
    if x.is_nan() {
        return 0.0;
    }
    let x = x.clamp(-MAX_STEER, MAX_STEER);
    let x2 = x * x;
    // sin x = x·(1 − x²/(2·3)·(1 − x²/(4·5)·(…))) et cos x = 1 − x²/(1·2)·(1 − x²/(3·4)·(…)), jusqu'au terme 16.
    let mut sin = 1.0;
    for n in [16.0f32, 14.0, 12.0, 10.0, 8.0, 6.0, 4.0, 2.0] {
        sin = 1.0 - x2 / (n * (n + 1.0)) * sin;
    }
    let mut cos = 1.0;
    for n in [15.0f32, 13.0, 11.0, 9.0, 7.0, 5.0, 3.0, 1.0] {
        cos = 1.0 - x2 / (n * (n + 1.0)) * cos;
    }
    x * sin / cos
}

/// L'attitude d'un véhicule en roulis, lue sur son corps racine.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Lean {
    /// L'inclinaison, en radians, positive à droite.
    pub angle: f32,
    /// L'axe du roulis : l'avant du véhicule projeté à l'horizontale, unitaire. Un couple positif autour de lui penche
    /// le véhicule à droite.
    pub axis: Vec3,
}

/// L'inclinaison d'un corps dont le haut est `up` et l'avant `forward`, sous la verticale unitaire `vertical` (l'opposé
/// de la gravité). `None` si l'avant est presque vertical : un véhicule cabré à la verticale n'a pas de roulis lisible.
#[must_use]
pub fn lean(up: Vec3, forward: Vec3, vertical: Vec3) -> Option<Lean> {
    let flat = forward - vertical * forward.dot(vertical);
    let length = flat.length();
    if length.is_nan() || length <= 1.0e-3 {
        return None;
    }
    let axis = flat / length;
    let right = axis.cross(vertical);
    Some(Lean {
        angle: atan2(up.dot(right), up.dot(vertical)),
        axis,
    })
}

/// La part de l'adhérence latérale que la direction demande au plus (D2, précisions de la tranche 3) : le reste, au cercle
/// de friction, accélère et freine. Bornée à toute l'adhérence, la direction tenait le deux-roues au bord de la glissade,
/// et des gaz à fond en virage le couchaient vers l'intérieur (mesuré en jeu, T-389).
pub const STEER_GRIP_SHARE: f32 = 0.7;

/// Le braquage le plus fort que l'inclinaison peut tenir à la vitesse `speed` (D2), à l'inclinaison
/// `φ_lim = min(max_lean, atan(STEER_GRIP_SHARE·µ))`.
///
/// Une roue braque autour du haut de son corps : penchée de `φ`, elle ne braque plus au sol que de
/// `tan δ_sol = tan δ·cos φ`, et le virage a la courbure `κ = tan δ·cos φ / L`. L'équilibre `tan φ = v²·κ / g` à `φ_lim`
/// donne `tan δ = L·g·tan φ_lim·√(1 + tan² φ_lim) / v²`. Sans empattement, sans gravité ou à l'arrêt, aucune borne
/// (`f32::INFINITY`).
#[must_use]
pub fn steer_limit(desc: &BalanceDesc, wheelbase: f32, speed: f32, grip: f32, gravity: f32) -> f32 {
    let v2 = speed * speed;
    if !(wheelbase > 0.0 && gravity > 0.0 && v2 > 0.0) || speed.abs() < desc.rest_speed {
        return f32::INFINITY;
    }
    let t = lean_tangent_limit(desc, grip * STEER_GRIP_SHARE);
    atan(wheelbase * gravity * t * (1.0 + t * t).sqrt() / v2)
}

/// `tan φ_lim = min(tan max_lean, µ)`.
fn lean_tangent_limit(desc: &BalanceDesc, grip: f32) -> f32 {
    tan(desc.max_lean.clamp(0.0, MAX_STEER)).min(grip.max(0.0))
}

/// L'inclinaison de consigne (D2) : celle qui équilibre le virage que le véhicule décrit, `φ* = atan(a / g)`, `a` étant
/// son accélération latérale (`ω·v`, lacet mesuré par vitesse, positive à droite). Bornée à `±φ_lim`, nulle à l'arrêt
/// (sous `rest_speed`) ou sans gravité.
///
/// Le guidon commande le virage par les pneus, et l'inclinaison suit le virage parcouru, non celui que la géométrie
/// promet : un couple qui tiendrait une autre inclinaison n'aurait pas de réaction, et son appui au sol tirerait le
/// véhicule de côté (mesuré : à 3 m/s, un virage de 3,06 m de rayon au lieu de 4,5).
#[must_use]
pub fn lean_target(
    desc: &BalanceDesc,
    lateral_acceleration: f32,
    speed: f32,
    grip: f32,
    gravity: f32,
) -> f32 {
    if !(gravity > 0.0 && lateral_acceleration.is_finite()) || speed.abs() < desc.rest_speed {
        return 0.0;
    }
    let limit = atan(lean_tangent_limit(desc, grip));
    atan(lateral_acceleration / gravity).clamp(-limit, limit)
}

/// Le couple de correction autour de l'axe du roulis, en N·m (D3) : `(I + m·h²)·α`, avec
/// `α = ω²·(φ* − φ) − 2·ζ·ω·dφ/dt`, borné par `max_torque`, puis multiplié par `assist`.
#[must_use]
pub fn correction(desc: &BalanceDesc, target: f32, angle: f32, rate: f32, inertia: f32) -> f32 {
    let omega = desc.response.max(0.0);
    let alpha = omega * omega * (target - angle) - 2.0 * desc.damping.max(0.0) * omega * rate;
    let limit = desc.max_torque.max(0.0);
    let torque = (inertia.max(0.0) * alpha).clamp(-limit, limit);
    let torque = torque * desc.assist.clamp(0.0, 1.0);
    if torque.is_finite() {
        torque
    } else {
        0.0
    }
}

/// Ce que l'équilibre sait du véhicule au sous-pas (D5).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Situation {
    /// L'inclinaison, en radians.
    pub angle: f32,
    /// La vitesse du corps racine, en m/s.
    pub speed: f32,
    /// Le siège `driver` est occupé.
    pub driver: bool,
    /// Une roue au moins touche le sol.
    pub grounded: bool,
    /// La consigne en roulant, [`lean_target`].
    pub target: f32,
}

/// L'état de l'équilibre d'un sous-pas au suivant (D5) : seul « tombé » se garde.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct BalanceState {
    /// Le véhicule est tombé : au-delà de `fall_angle`, il ne se relève que par un conducteur à l'arrêt.
    pub fallen: bool,
}

impl BalanceState {
    /// Avance l'état et rend l'inclinaison à tenir, ou `None` si l'équilibre lâche (D5).
    ///
    /// - Debout, au-delà de `fall_angle` : tombé, plus de couple.
    /// - Tombé : un conducteur sous `rest_speed` le relève vers 0, roues au sol ou non ; il cesse d'être tombé revenu
    ///   sous `max_lean`. Sans conducteur ou plus vite, il reste couché.
    /// - Debout, en l'air : aucun couple.
    /// - Debout, avec conducteur : la consigne, 0 sous `rest_speed`.
    /// - Debout, sans conducteur : sous `rest_speed` et `parked` `upright`, tenu droit ; sinon lâché.
    pub fn step(&mut self, desc: &BalanceDesc, s: &Situation) -> Option<f32> {
        let magnitude = s.angle.abs();
        let resting = s.speed.abs() < desc.rest_speed;
        if self.fallen {
            if !(s.driver && resting) {
                return None;
            }
            if magnitude <= desc.max_lean {
                self.fallen = false;
            }
            return Some(0.0);
        }
        if magnitude > desc.fall_angle {
            self.fallen = true;
            return None;
        }
        if !s.grounded {
            return None;
        }
        if s.driver {
            return Some(if resting { 0.0 } else { s.target });
        }
        (resting && desc.parked == balance_parked::UPRIGHT).then_some(0.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn equilibre() -> BalanceDesc {
        BalanceDesc {
            max_lean: 0.8,
            fall_angle: 1.0,
            response: 6.0,
            damping: 1.0,
            max_torque: 2000.0,
            rest_speed: 1.0,
            parked: balance_parked::UPRIGHT,
            rider_pitch_torque: 0.0,
            assist: 1.0,
        }
    }

    #[test]
    fn l_arc_tangente_et_la_tangente_suivent_la_libm_a_l_arrondi_pres() {
        for i in -2000..=2000 {
            let x = i as f32 * 0.01;
            assert!((atan(x) - x.atan()).abs() < 5.0e-7, "atan({x})");
            let a = i as f32 * 0.00075;
            assert!(
                (tan(a) - a.tan()).abs() < 5.0e-6 * (1.0 + a.tan().abs()),
                "tan({a}) = {} contre {}",
                tan(a),
                a.tan()
            );
        }
        assert!((atan(1.0e30) - HALF_PI).abs() < 1.0e-7);
        assert_eq!(atan(f32::INFINITY), HALF_PI);
        assert_eq!(atan(f32::NAN), 0.0);
        assert_eq!(tan(f32::NAN), 0.0);
        for (y, x) in [
            (1.0f32, 1.0f32),
            (1.0, -1.0),
            (-1.0, -1.0),
            (-1.0, 1.0),
            (0.3, -2.0),
            (0.0, -1.0),
        ] {
            assert!((atan2(y, x) - y.atan2(x)).abs() < 3.0e-7, "atan2({y}, {x})");
        }
        assert_eq!(atan2(0.0, 0.0), 0.0);
    }

    #[test]
    fn adr215_l_inclinaison_est_positive_a_droite_et_suit_la_verticale() {
        let vertical = Vec3::Y;
        let droit = lean(Vec3::Y, Vec3::NEG_Z, vertical).expect("lisible");
        assert!(droit.angle.abs() < 1.0e-7);
        assert!((droit.axis - Vec3::NEG_Z).length() < 1.0e-7);
        // Penché de 0,3 rad à droite : le haut part vers +X, une rotation autour de l'avant (-Z).
        let rotation = ax_math::Quat::from_axis_angle(Vec3::NEG_Z, 0.3);
        let penche = lean(rotation * Vec3::Y, rotation * Vec3::NEG_Z, vertical).expect("lisible");
        assert!((penche.angle - 0.3).abs() < 1.0e-6, "{}", penche.angle);
        // Le cap ne change pas le roulis.
        let cap = ax_math::Quat::from_rotation_y(1.2) * rotation;
        let tourne = lean(cap * Vec3::Y, cap * Vec3::NEG_Z, vertical).expect("lisible");
        assert!((tourne.angle - 0.3).abs() < 1.0e-6, "{}", tourne.angle);
        // En pente (tangage p), un roulis r autour de l'avant du cadre se lit contre la verticale, dans le plan qui
        // contient l'avant projeté : atan2(sin r, cos r · cos p).
        let pente = ax_math::Quat::from_rotation_x(0.4) * rotation;
        let monte = lean(pente * Vec3::Y, pente * Vec3::NEG_Z, vertical).expect("lisible");
        let attendu = 0.3f32.sin().atan2(0.3f32.cos() * 0.4f32.cos());
        assert!(
            (monte.angle - attendu).abs() < 1.0e-6,
            "{} {attendu}",
            monte.angle
        );
        // Debout à la verticale : pas de roulis lisible.
        assert!(lean(Vec3::Z, Vec3::Y, vertical).is_none());
    }

    #[test]
    fn adr215_d2_la_consigne_equilibre_le_virage_parcouru() {
        let d = equilibre();
        let g = 9.81f32;
        let consigne = lean_target(&d, 4.9, 8.0, 1.0, g);
        assert!(
            (consigne - (4.9f32 / g).atan()).abs() < 1.0e-6,
            "{consigne}"
        );
        assert!(
            (lean_target(&d, -4.9, 8.0, 1.0, g) + consigne).abs() < 1.0e-7,
            "à gauche, penché à gauche"
        );
        assert_eq!(lean_target(&d, 4.9, 0.5, 1.0, g), 0.0, "à l'arrêt");
        assert_eq!(lean_target(&d, 4.9, 8.0, 1.0, 0.0), 0.0, "sans gravité");
        assert_eq!(lean_target(&d, f32::NAN, 8.0, 1.0, g), 0.0);
        // Bornée par max_lean, puis par l'adhérence : atan(0,5) < 0,8.
        assert!((lean_target(&d, 30.0, 8.0, 2.0, g) - 0.8).abs() < 1.0e-6);
        assert!((lean_target(&d, 30.0, 8.0, 0.5, g) - 0.5f32.atan()).abs() < 1.0e-6);
    }

    #[test]
    fn adr215_d2_le_braquage_est_borne_par_ce_que_l_inclinaison_tient() {
        let d = equilibre();
        let (empattement, g, v) = (1.4, 9.81, 15.0);
        let borne = steer_limit(&d, empattement, v, 2.0, g);
        let t = 0.8f32.tan();
        let attendu = (empattement * g * t * (1.0 + t * t).sqrt() / (v * v)).atan();
        assert!((borne - attendu).abs() < 1.0e-6);
        // À la borne, la roue penchée de 0,8 décrit le virage que 0,8 équilibre : tan φ = v²·tan δ·cos φ / (L·g).
        assert!(
            (0.8f32.tan() - v * v * borne.tan() * 0.8f32.cos() / (empattement * g)).abs() < 1.0e-4
        );
        assert_eq!(steer_limit(&d, empattement, 0.5, 2.0, g), f32::INFINITY);
        assert_eq!(steer_limit(&d, 0.0, v, 2.0, g), f32::INFINITY);
        // T-389 : bornée par l'adhérence, la direction n'en demande que STEER_GRIP_SHARE ; le reste, au cercle de
        // friction, accélère et freine. Sur la pierre (µ = 0,6), tan φ = 0,42 et non 0,6.
        let borne = steer_limit(&d, empattement, v, 0.6, g);
        let t = 0.6 * STEER_GRIP_SHARE;
        let attendu = (empattement * g * t * (1.0 + t * t).sqrt() / (v * v)).atan();
        assert!(
            (borne - attendu).abs() < 1.0e-6,
            "{borne} au lieu de {attendu}"
        );
        // La consigne, elle, garde toute l'adhérence : un virage pris plus serré se tient jusqu'à atan µ.
        assert!((lean_target(&d, 30.0, 8.0, 0.6, g) - 0.6f32.atan()).abs() < 1.0e-6);
    }

    #[test]
    fn adr215_d3_la_correction_est_un_ressort_amorti_borne_et_mis_a_l_echelle() {
        let mut d = equilibre();
        let inertie = 40.0;
        let couple = correction(&d, 0.1, 0.0, 0.0, inertie);
        assert!((couple - inertie * 36.0 * 0.1).abs() < 1.0e-3);
        let amorti = correction(&d, 0.0, 0.0, 0.5, inertie);
        assert!((amorti + inertie * 2.0 * 6.0 * 0.5).abs() < 1.0e-3);
        assert_eq!(correction(&d, 1.0, -1.0, 0.0, inertie), 2000.0, "borné");
        d.assist = 0.25;
        assert_eq!(correction(&d, 1.0, -1.0, 0.0, inertie), 500.0, "assist");
        d.assist = 0.0;
        assert_eq!(correction(&d, 1.0, -1.0, 0.0, inertie), 0.0);
    }

    fn situation(angle: f32, speed: f32, driver: bool) -> Situation {
        Situation {
            angle,
            speed,
            driver,
            grounded: true,
            target: 0.2,
        }
    }

    #[test]
    fn adr215_d5_chute_releve_bequille_et_pilote_qui_saute() {
        let mut d = equilibre();
        let mut etat = BalanceState::default();
        assert_eq!(
            etat.step(&d, &situation(0.1, 10.0, true)),
            Some(0.2),
            "en roulant, la consigne"
        );
        assert_eq!(
            etat.step(&d, &situation(0.1, 0.5, true)),
            Some(0.0),
            "à l'arrêt, droit"
        );
        assert_eq!(
            etat.step(
                &d,
                &Situation {
                    grounded: false,
                    ..situation(0.1, 10.0, true)
                }
            ),
            None,
            "en l'air, rien"
        );
        // Le pilote saute : lâché en mouvement, tenu sur la béquille à l'arrêt.
        assert_eq!(etat.step(&d, &situation(0.1, 10.0, false)), None);
        assert_eq!(etat.step(&d, &situation(0.1, 0.5, false)), Some(0.0));
        d.parked = balance_parked::FREE;
        assert_eq!(
            etat.step(&d, &situation(0.1, 0.5, false)),
            None,
            "sans béquille"
        );
        d.parked = balance_parked::UPRIGHT;
        // Au-delà de fall_angle : tombé, et il le reste sans conducteur ou en mouvement.
        assert_eq!(etat.step(&d, &situation(1.1, 0.0, false)), None);
        assert!(etat.fallen);
        assert_eq!(
            etat.step(&d, &situation(0.9, 0.0, false)),
            None,
            "pas de béquille couché"
        );
        assert_eq!(
            etat.step(&d, &situation(1.2, 5.0, true)),
            None,
            "pas en mouvement"
        );
        // Un conducteur à l'arrêt le relève, roues en l'air comprises ; il cesse d'être tombé sous max_lean.
        let couche = Situation {
            grounded: false,
            ..situation(1.2, 0.0, true)
        };
        assert_eq!(etat.step(&d, &couche), Some(0.0));
        assert!(etat.fallen);
        assert_eq!(etat.step(&d, &situation(0.85, 0.0, true)), Some(0.0));
        assert!(etat.fallen, "entre max_lean et fall_angle, encore tombé");
        assert_eq!(etat.step(&d, &situation(0.7, 0.0, true)), Some(0.0));
        assert!(!etat.fallen);
    }
}
