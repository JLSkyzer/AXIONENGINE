//! T-371 et T-372 — les pattes d'un marcheur en fonctions pures (ADR-219, tranche 1, amendement A143).
//!
//! T-371 : la cinématique inverse (D5) atteint ce qui est à portée, tend la patte vers ce qui ne l'est pas, garde les
//! longueurs, plie du côté déclaré, et rend les mêmes bits d'une course à l'autre comme d'une machine à l'autre
//! (empreinte d'or : seules `+ - * /` et `sqrt` y entrent, C-16).
//!
//! T-372 : le cycle (D3) : phase, appui et vol, arc du pied, allure choisie avec hystérésis, placement du pied (D2) et
//! refus d'un point d'appui.
//!
//! T-402 (tranche 5, amendement A151) : le chemin de la hanche, la foulée tenue à portée, la phase où reprendre le cycle
//! et le point de levée d'un vol repris.

use ax_math::{Quat, Vec3};
use ax_vehicle::legs::{
    accept_foothold, advance_phase, chain_lengths, fit_stride, foot_target, hip_travel, leg_phase,
    match_phase, rotation_between, select_gait, solve_chain, solve_two_bone, stage, swing_origin,
    swing_point, ChainError, FootholdRefusal, LegStage, CHAIN_ITERATIONS, GAIT_HYSTERESIS,
    GAIT_SWITCH_TOLERANCE, MAX_SEGMENTS,
};

const EPS: f32 = 1.0e-5;

fn longueurs(joints: &[Vec3]) -> Vec<f32> {
    joints.windows(2).map(|w| (w[1] - w[0]).length()).collect()
}

/// La distance signée d'un point au plan qui contient la droite `a → b`, comptée du côté de `bend`.
fn cote(point: Vec3, a: Vec3, b: Vec3, bend: Vec3) -> f32 {
    let axe = (b - a).normalize();
    let ecart = point - a - axe * (point - a).dot(axe);
    let pli = bend - axe * bend.dot(axe);
    ecart.dot(pli.normalize())
}

// ---------------------------------------------------------------------------------------------------------------
// T-371 : cinématique inverse
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t371_deux_segments_atteignent_la_cible_pliee_du_cote_declare() {
    let hanche = Vec3::new(0.3, 1.2, -0.4);
    let bend = Vec3::new(0.0, 0.0, -1.0);
    for (cible, haut, bas) in [
        (Vec3::new(0.35, 0.1, -0.2), 0.7, 0.6),
        (Vec3::new(0.9, 0.6, -0.4), 0.5, 0.5),
        (Vec3::new(0.3, 0.8, -0.4), 0.7, 0.6),
    ] {
        let s = solve_two_bone(hanche, cible, haut, bas, bend);
        assert!(s.reached, "{cible} est à portée");
        assert!(
            (s.foot - cible).length() < EPS,
            "pied {} contre {cible}",
            s.foot
        );
        assert!(((s.knee - hanche).length() - haut).abs() < EPS);
        assert!(((s.foot - s.knee).length() - bas).abs() < EPS);
        assert!(
            cote(s.knee, hanche, cible, bend) > 0.0,
            "le genou plie vers bend"
        );
    }
    // Le pli change de côté avec `bend`.
    let s = solve_two_bone(hanche, Vec3::new(0.3, 0.2, -0.4), 0.7, 0.6, -bend);
    assert!(cote(s.knee, hanche, Vec3::new(0.3, 0.2, -0.4), bend) < 0.0);
}

#[test]
fn t371_hors_de_portee_la_patte_se_tend_vers_la_cible() {
    let hanche = Vec3::new(0.0, 2.0, 0.0);
    let loin = Vec3::new(3.0, -2.0, 0.0);
    let s = solve_two_bone(hanche, loin, 0.7, 0.6, Vec3::Z);
    assert!(!s.reached);
    let dir = (loin - hanche).normalize();
    assert!((s.foot - (hanche + dir * 1.3)).length() < EPS);
    assert!((s.knee - (hanche + dir * 0.7)).length() < EPS);
    // Trop près : la cible est sous la portée minimale |haut − bas|, le pied s'arrête sur la droite, à cette distance.
    let pres = hanche + Vec3::new(0.0, -0.05, 0.0);
    let s = solve_two_bone(hanche, pres, 0.7, 0.6, Vec3::Z);
    assert!(!s.reached);
    assert!(((s.foot - hanche).length() - 0.1).abs() < EPS);
    assert!(((s.knee - hanche).length() - 0.7).abs() < EPS);
    // Cible sur la hanche : direction indéfinie, une réponse finie et déterministe quand même.
    let s = solve_two_bone(hanche, hanche, 0.7, 0.6, Vec3::Z);
    assert!(s.foot.is_finite() && s.knee.is_finite());
    // `bend` parallèle à la patte : un pli quand même, fini, aux bonnes longueurs.
    let s = solve_two_bone(hanche, Vec3::new(0.0, 1.0, 0.0), 0.7, 0.6, Vec3::Y);
    assert!(s.reached && s.knee.is_finite());
    assert!(((s.knee - hanche).length() - 0.7).abs() < EPS);
}

#[test]
fn t371_une_chaine_longue_atteint_la_cible_en_gardant_ses_longueurs() {
    let bend = Vec3::new(0.0, 0.0, 1.0);
    for segments in [3usize, 5, MAX_SEGMENTS] {
        // Une patte au repos, droite et verticale, de segments égaux de 0,4.
        let repos: Vec<Vec3> = (0..=segments)
            .map(|i| Vec3::new(0.0, 2.0 - 0.4 * i as f32, 0.0))
            .collect();
        let lengths = chain_lengths(&repos).expect("chaîne valide");
        let portee: f32 = lengths.iter().sum();
        for cible in [
            Vec3::new(0.2, 2.0 - 0.6 * portee, -0.3),
            Vec3::new(-0.4, 2.0 - 0.8 * portee, 0.1),
            Vec3::new(0.5 * portee, 2.0 - 0.5 * portee, 0.0),
        ] {
            let mut joints = repos.clone();
            let atteint = solve_chain(&mut joints, &lengths, cible, bend, CHAIN_ITERATIONS)
                .expect("chaîne valide");
            assert!(atteint, "{segments} segments, {cible}");
            assert_eq!(joints[0], repos[0], "la hanche ne bouge pas");
            assert!(
                (joints[segments] - cible).length() < 1.0e-3,
                "{segments} segments : pied {} contre {cible}",
                joints[segments]
            );
            for (l, attendu) in longueurs(&joints).iter().zip(&lengths) {
                assert!(
                    (l - attendu).abs() < 1.0e-4,
                    "longueur {l} contre {attendu}"
                );
            }
            for (j, &articulation) in joints.iter().enumerate().take(segments).skip(1) {
                assert!(
                    cote(articulation, repos[0], cible, bend) >= -1.0e-4,
                    "{segments} segments : articulation {j} pliée à l'envers"
                );
            }
        }
        // Hors de portée : droite, vers la cible.
        let mut joints = repos.clone();
        let loin = Vec3::new(portee * 2.0, 2.0, 0.0);
        let atteint =
            solve_chain(&mut joints, &lengths, loin, bend, CHAIN_ITERATIONS).expect("valide");
        assert!(!atteint);
        let dir = (loin - joints[0]).normalize();
        assert!((joints[segments] - (joints[0] + dir * portee)).length() < 1.0e-4);
    }
}

#[test]
fn t371_deux_segments_et_un_segment_par_la_chaine() {
    let repos = [
        Vec3::new(0.0, 1.0, 0.0),
        Vec3::new(0.0, 0.5, 0.0),
        Vec3::ZERO,
    ];
    let lengths = chain_lengths(&repos).expect("valide");
    let mut joints = repos;
    let cible = Vec3::new(0.3, 0.2, 0.0);
    assert!(solve_chain(&mut joints, &lengths, cible, Vec3::X, CHAIN_ITERATIONS).expect("valide"));
    let s = solve_two_bone(repos[0], cible, 0.5, 0.5, Vec3::X);
    assert_eq!(
        [joints[1], joints[2]],
        [s.knee, s.foot],
        "même solution analytique"
    );

    let mut un = [Vec3::new(0.0, 1.0, 0.0), Vec3::ZERO];
    let l = chain_lengths(&un).expect("valide");
    assert!(!solve_chain(&mut un, &l, Vec3::new(2.0, 1.0, 0.0), Vec3::Z, 4).expect("valide"));
    assert!((un[1] - Vec3::new(1.0, 1.0, 0.0)).length() < EPS);
}

#[test]
fn t371_refus_nommes() {
    let trop: Vec<Vec3> = (0..=MAX_SEGMENTS + 1)
        .map(|i| Vec3::new(0.0, -(i as f32), 0.0))
        .collect();
    assert_eq!(chain_lengths(&trop), Err(ChainError::TooManySegments));
    assert_eq!(chain_lengths(&[Vec3::ZERO]), Err(ChainError::TooShort));
    assert_eq!(
        chain_lengths(&[Vec3::ZERO, Vec3::ZERO]),
        Err(ChainError::ZeroLength)
    );
    let mut joints = [Vec3::ZERO, Vec3::Y, Vec3::X];
    assert_eq!(
        solve_chain(&mut joints, &[1.0], Vec3::X, Vec3::Z, 4),
        Err(ChainError::LengthMismatch)
    );
}

#[test]
fn t371_la_rotation_d_un_segment_sans_trigonometrie() {
    for (de, vers) in [
        (Vec3::NEG_Y, Vec3::new(0.3, -0.9, 0.1)),
        (Vec3::NEG_Y, Vec3::NEG_Y),
        (Vec3::NEG_Y, Vec3::Y),
        (Vec3::X, Vec3::NEG_X),
        (Vec3::new(0.2, -1.0, 0.4), Vec3::new(-0.7, 0.1, 0.2)),
    ] {
        let q = rotation_between(de, vers);
        assert!((q.length() - 1.0).abs() < 1.0e-6);
        let tourne = q * de.normalize();
        assert!(
            (tourne - vers.normalize()).length() < 1.0e-5,
            "{de} vers {vers} : {tourne}"
        );
    }
    assert_eq!(rotation_between(Vec3::ZERO, Vec3::Y), Quat::IDENTITY);
}

/// FNV-1a sur les bits : une empreinte que l'on peut figer.
fn empreinte(valeurs: impl IntoIterator<Item = f32>) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for v in valeurs {
        for octet in v.to_bits().to_le_bytes() {
            h ^= u64::from(octet);
            h = h.wrapping_mul(0x0100_0000_01b3);
        }
    }
    h
}

fn grille_ik() -> u64 {
    let repos: Vec<Vec3> = (0..=4)
        .map(|i| Vec3::new(0.0, -0.45 * i as f32, 0.0))
        .collect();
    let lengths = chain_lengths(&repos).expect("valide");
    let mut sortie = Vec::new();
    for i in 0..17 {
        for k in 0..13 {
            let cible = Vec3::new(
                -0.8 + 0.1 * i as f32,
                -1.9 + 0.11 * k as f32,
                0.07 * k as f32,
            );
            let s = solve_two_bone(Vec3::ZERO, cible, 0.8, 0.7, Vec3::new(0.0, 0.0, 1.0));
            sortie.extend([s.knee, s.foot].iter().flat_map(|v: &Vec3| v.to_array()));
            let mut joints = repos.clone();
            solve_chain(&mut joints, &lengths, cible, Vec3::Z, CHAIN_ITERATIONS).expect("valide");
            sortie.extend(joints.iter().flat_map(|v: &Vec3| v.to_array()));
            let q = rotation_between(Vec3::NEG_Y, cible);
            sortie.extend(q.to_array());
        }
    }
    empreinte(sortie)
}

/// L'empreinte d'or de la grille : la même sur toute la matrice de validation (5.12bis). Elle ne change que par une
/// décision qui change la loi (et le dit dans ADR-219).
const EMPREINTE_IK: u64 = 0x0635_8be8_a49b_ac25;

#[test]
fn t371_memes_bits_d_une_course_a_l_autre_et_empreinte_d_or() {
    let a = grille_ik();
    assert_eq!(a, grille_ik());
    assert_eq!(a, EMPREINTE_IK, "empreinte {a:#018x}");
}

// ---------------------------------------------------------------------------------------------------------------
// T-372 : le cycle
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t372_la_phase_avance_et_reste_dans_l_intervalle() {
    let mut phase = 0.0f32;
    for _ in 0..600 {
        phase = advance_phase(phase, 1.0 / 60.0, 1.2);
        assert!((0.0..1.0).contains(&phase), "{phase}");
    }
    // 600 pas de 1/60 s sur une période de 1,2 s : 8 tours et un tiers.
    assert!((phase - 1.0 / 3.0).abs() < 1.0e-3, "{phase}");
    assert_eq!(advance_phase(0.25, 0.1, 0.0), 0.25, "période nulle : figé");
    assert_eq!(advance_phase(0.25, 0.0, 1.0), 0.25);
    assert!(
        (advance_phase(0.1, -0.3, 1.0) - 0.8).abs() < 1.0e-6,
        "à reculons"
    );
    assert!((leg_phase(0.75, 0.5) - 0.25).abs() < 1.0e-7);
    assert!((0.0..1.0).contains(&leg_phase(0.999_999_9, 0.000_000_1)));
}

#[test]
fn t372_appui_puis_vol() {
    assert_eq!(stage(0.0, 0.75), LegStage::Stance { progress: 0.0 });
    assert_eq!(stage(0.375, 0.75), LegStage::Stance { progress: 0.5 });
    assert_eq!(stage(0.75, 0.75), LegStage::Swing { progress: 0.0 });
    assert_eq!(stage(0.875, 0.75), LegStage::Swing { progress: 0.5 });
    assert_eq!(stage(0.5, 1.0), LegStage::Stance { progress: 0.5 });
    assert_eq!(stage(0.5, 0.0), LegStage::Swing { progress: 0.5 });
}

fn appuis(phase: f32, decalages: &[f32], duty: f32) -> usize {
    decalages
        .iter()
        .filter(|&&d| matches!(stage(leg_phase(phase, d), duty), LegStage::Stance { .. }))
        .count()
}

#[test]
fn t372_la_marche_garde_trois_appuis_la_course_a_des_phases_de_vol() {
    let marche = [0.0, 0.5, 0.75, 0.25];
    let course = [0.0, 0.5, 0.5, 0.0];
    let mut vol = false;
    for i in 0..1000 {
        let phase = i as f32 / 1000.0;
        assert!(appuis(phase, &marche, 0.75) >= 3, "marche, phase {phase}");
        vol |= appuis(phase, &course, 0.4) == 0;
    }
    assert!(vol, "duty sous 0,5 : des instants sans appui");
}

#[test]
fn t372_l_arc_du_pied() {
    let de = Vec3::new(0.0, 0.0, 0.5);
    let vers = Vec3::new(0.0, 1.0, -0.5);
    assert_eq!(swing_point(de, vers, 0.0, 0.35, Vec3::Y), de);
    assert!((swing_point(de, vers, 1.0, 0.35, Vec3::Y) - vers).length() < 1.0e-7);
    let sommet = swing_point(de, vers, 0.5, 0.35, Vec3::Y);
    assert!((sommet - ((de + vers) * 0.5 + Vec3::Y * 0.35)).length() < 1.0e-6);
    for i in 0..=20 {
        let s = i as f32 / 20.0;
        let p = swing_point(de, vers, s, 0.35, Vec3::Y);
        assert!(
            p.y >= de.y + (vers.y - de.y) * s - 1.0e-6,
            "jamais sous la corde"
        );
    }
    // Progression hors de [0, 1] : bornée.
    assert_eq!(swing_point(de, vers, -1.0, 0.35, Vec3::Y), de);
}

#[test]
fn t372_l_allure_suit_la_vitesse_avec_hysteresis() {
    // Déclarées dans le désordre : le choix suit les vitesses, pas l'ordre.
    let max = [5.0, 2.0, 12.0];
    let (marche, trot, galop) = (1usize, 0usize, 2usize);
    let mut g = select_gait(&max, None, 0.0);
    assert_eq!(g, marche);
    g = select_gait(&max, Some(g), 1.9);
    assert_eq!(g, marche);
    g = select_gait(&max, Some(g), 2.1);
    assert_eq!(g, trot);
    g = select_gait(&max, Some(g), 2.0 * (1.0 - GAIT_HYSTERESIS) + 0.01);
    assert_eq!(g, trot, "sous la bascule montante, mais dans la bande");
    g = select_gait(&max, Some(g), 2.0 * (1.0 - GAIT_HYSTERESIS) - 0.01);
    assert_eq!(g, marche);
    g = select_gait(&max, Some(g), 30.0);
    assert_eq!(g, galop, "au-delà de la plus rapide : la plus rapide");
    g = select_gait(&max, Some(g), -1.0);
    assert_eq!(g, marche, "à reculons : la vitesse en valeur absolue");
    assert_eq!(
        select_gait(&max, Some(7), 0.0),
        marche,
        "rang inconnu : repris"
    );
    assert_eq!(select_gait(&[], None, 3.0), 0);
    // Ex aequo : la première déclarée.
    assert_eq!(select_gait(&[3.0, 3.0], None, 1.0), 0);
}

#[test]
fn t372_le_pied_se_pose_en_avant_de_la_vitesse_et_corrige_l_ecart() {
    let neutre = Vec3::new(-0.9, 0.0, -0.8);
    let duree = 0.9;
    // Au repos : le point neutre.
    assert_eq!(
        foot_target(neutre, Vec3::ZERO, Vec3::ZERO, duree, 1.0, 9.81),
        neutre
    );
    // À la vitesse voulue : la moitié de la course de l'appui devant le neutre, pour que le pied passe sous la hanche
    // au milieu de l'appui.
    let v = Vec3::new(0.0, 0.0, -2.0);
    let p = foot_target(neutre, v, v, duree, 1.0, 9.81);
    assert!((p - (neutre + v * (duree * 0.5))).length() < 1.0e-6);
    // Trop vite : plus loin devant, de √(h/g) par m/s d'écart, pour freiner.
    let p2 = foot_target(neutre, v * 1.5, v, duree, 1.0, 9.81);
    let attendu = neutre + v * 1.5 * (duree * 0.5) + (v * 0.5) * (1.0f32 / 9.81).sqrt();
    assert!((p2 - attendu).length() < 1.0e-6);
    // Sans gravité ni hauteur : aucune correction, mais pas de nombre perdu.
    let p3 = foot_target(neutre, v * 1.5, v, duree, 0.0, 0.0);
    assert!((p3 - (neutre + v * 1.5 * (duree * 0.5))).length() < 1.0e-6);
}

#[test]
fn t372_un_point_d_appui_se_refuse_en_le_nommant() {
    let haut = Vec3::Y;
    let sol = Vec3::new(0.0, 64.0, 0.0);
    // Le frottement 0,8 tient une pente de atan(0,8) ≈ 38,7°.
    let mu = 0.8;
    assert_eq!(
        accept_foothold(sol, None, haut, 1.0, mu),
        Err(FootholdRefusal::NoGround)
    );
    let plat = (Vec3::new(0.3, 64.0, 0.0), Vec3::Y);
    assert_eq!(accept_foothold(sol, Some(plat), haut, 1.0, mu), Ok(()));
    let marche = (Vec3::new(0.3, 65.0, 0.0), Vec3::Y);
    assert_eq!(accept_foothold(sol, Some(marche), haut, 1.0, mu), Ok(()));
    let mur = (Vec3::new(0.3, 65.5, 0.0), Vec3::Y);
    assert_eq!(
        accept_foothold(sol, Some(mur), haut, 1.0, mu),
        Err(FootholdRefusal::TooHigh)
    );
    let trou = (Vec3::new(0.3, 62.5, 0.0), Vec3::Y);
    assert_eq!(
        accept_foothold(sol, Some(trou), haut, 1.0, mu),
        Err(FootholdRefusal::TooLow)
    );
    let douce = Vec3::new(0.0, 1.0, 0.7).normalize();
    assert_eq!(
        accept_foothold(sol, Some((sol, douce)), haut, 1.0, mu),
        Ok(())
    );
    let raide = Vec3::new(0.0, 1.0, 0.9).normalize();
    assert_eq!(
        accept_foothold(sol, Some((sol, raide)), haut, 1.0, mu),
        Err(FootholdRefusal::TooSteep)
    );
    // Sur la glace, la même pente douce glisse.
    assert_eq!(
        accept_foothold(sol, Some((sol, douce)), haut, 1.0, 0.1),
        Err(FootholdRefusal::TooSteep)
    );
}

// ---------------------------------------------------------------------------------------------------------------
// T-402 : la foulée à portée et la reprise du cycle
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t402_la_hanche_va_vers_la_vitesse_voulue_a_l_acceleration_permise() {
    let voulue = Vec3::new(0.0, 0.0, -2.0);
    // Atteinte en 0,25 s à 8 m/s² : 0,25 m d'accélération, puis 0,25 s à 2 m/s.
    let (chemin, fin) = hip_travel(Vec3::ZERO, voulue, 8.0, 0.5);
    assert!(
        (chemin - Vec3::new(0.0, 0.0, -0.75)).length() < EPS,
        "{chemin:?}"
    );
    assert_eq!(fin, voulue);
    // Pas atteinte : accélérée tout du long.
    let (chemin, fin) = hip_travel(Vec3::ZERO, voulue, 2.0, 0.5);
    assert!(
        (chemin - Vec3::new(0.0, 0.0, -0.25)).length() < EPS,
        "{chemin:?}"
    );
    assert!((fin - Vec3::new(0.0, 0.0, -1.0)).length() < EPS, "{fin:?}");
    // Freinée de même, et sans accélération possible ni temps : elle garde sa vitesse.
    let (chemin, _) = hip_travel(voulue, Vec3::ZERO, 8.0, 0.5);
    assert!(
        (chemin - Vec3::new(0.0, 0.0, -0.25)).length() < EPS,
        "{chemin:?}"
    );
    assert_eq!(
        hip_travel(voulue, Vec3::ZERO, 0.0, 0.5),
        (voulue * 0.5, voulue)
    );
    assert_eq!(
        hip_travel(voulue, Vec3::ZERO, 8.0, 0.0),
        (Vec3::ZERO, voulue)
    );
}

#[test]
fn t402_le_pied_se_pose_pour_rester_a_portee_de_toute_la_foulee() {
    let foulee = Vec3::new(0.0, 0.0, -0.7);
    let portee = 0.57;
    // Ce qui tient est rendu tel quel.
    let voulu = Vec3::new(0.0, 0.0, -0.35);
    assert_eq!(fit_stride(voulu, foulee, portee), voulu);
    // Trop en arrière pour accélérer : avancé juste assez pour que la levée soit à portée.
    let p = fit_stride(Vec3::new(0.0, 0.0, 0.2), foulee, portee);
    assert!(((p - foulee).length() - portee).abs() < EPS, "{p:?}");
    assert!(p.length() <= portee + EPS);
    // Trop en avant pour freiner : ramené à la portée.
    let p = fit_stride(Vec3::new(0.0, 0.0, -0.9), foulee, portee);
    assert!((p.length() - portee).abs() < EPS, "{p:?}");
    // De côté : l'écart latéral est gardé tant qu'il laisse la place à la foulée, puis borné.
    let p = fit_stride(Vec3::new(0.1, 0.0, -0.35), foulee, portee);
    assert!((p - Vec3::new(0.1, 0.0, -0.35)).length() < EPS, "{p:?}");
    let p = fit_stride(Vec3::new(0.9, 0.0, -0.35), foulee, portee);
    assert!(
        p.length() <= portee + EPS && (p - foulee).length() <= portee + EPS,
        "{p:?}"
    );
    // Une foulée plus longue que deux portées : son milieu ; sans foulée : la portée seule.
    assert_eq!(fit_stride(voulu, foulee * 2.0, portee), foulee);
    assert!(
        (fit_stride(Vec3::new(1.0, 0.0, 0.0), Vec3::ZERO, portee).length() - portee).abs() < EPS
    );
    assert_eq!(fit_stride(voulu, foulee, 0.0), voulu);
}

/// Les allures du quadrupède d'exemple : (décalages, appui).
const PAS: ([f32; 4], f32) = ([0.0, 0.5, 0.75, 0.25], 0.75);
const TROT: ([f32; 4], f32) = ([0.0, 0.5, 0.5, 0.0], 0.5);

fn etapes(phase: f32, (decalages, appui): ([f32; 4], f32)) -> Vec<LegStage> {
    decalages
        .iter()
        .map(|&d| stage(leg_phase(phase, d), appui))
        .collect()
}

#[test]
fn t402_au_depart_aucune_patte_ne_commence_tout_son_appui_sous_la_hanche() {
    // Posé, chaque pied est sous sa hanche : au milieu de son appui.
    let poses = vec![LegStage::Stance { progress: 0.5 }; 4];
    for allure in [PAS, TROT] {
        let (phase, coupe) = match_phase(&allure.0, allure.1, &poses);
        assert_eq!(coupe, 0.0);
        for etape in etapes(phase, allure) {
            match etape {
                // Au pas d'exemple, garder la phase 0 donnait un appui à 0 : 0,75 s de foulée devant soi.
                LegStage::Stance { progress } => assert!(progress > 0.1, "{phase} : {etape:?}"),
                // Un vol qui reprend en cours garde au moins la moitié de son temps.
                LegStage::Swing { progress } => assert!(progress <= 0.5, "{phase} : {etape:?}"),
            }
        }
    }
}

#[test]
fn t402_un_changement_d_allure_ne_coupe_aucun_vol() {
    for (de, vers) in [(PAS, TROT), (TROT, PAS)] {
        let mut changements = 0;
        for k in 0..64 {
            let avant = etapes(k as f32 / 64.0, de);
            let (phase, coupe) = match_phase(&vers.0, vers.1, &avant);
            if coupe > GAIT_SWITCH_TOLERANCE {
                continue;
            }
            changements += 1;
            for (a, b) in avant.iter().zip(etapes(phase, vers)) {
                if let (LegStage::Swing { progress }, LegStage::Stance { .. }) = (a, b) {
                    assert!(1.0 - progress <= GAIT_SWITCH_TOLERANCE, "{a:?} -> {b:?}");
                }
            }
        }
        // Le changement trouve sa phase au moins une fois par demi-cycle.
        assert!(changements >= 2, "{changements}");
    }
}

#[test]
fn t402_un_vol_repris_part_d_ou_est_le_pied() {
    let haut = Vec3::Y;
    let pied = Vec3::new(0.3, 0.1, -0.2);
    let cible = Vec3::new(0.3, 0.0, -1.0);
    for avancement in [0.0, 0.3, 0.75] {
        let levee = swing_origin(pied, cible, avancement, 0.15, haut);
        let p = swing_point(levee, cible, avancement, 0.15, haut);
        assert!((p - pied).length() < 1.0e-5, "{avancement} : {p:?}");
        assert!((swing_point(levee, cible, 1.0, 0.15, haut) - cible).length() < 1.0e-5);
    }
    assert_eq!(swing_origin(pied, cible, 1.0, 0.15, haut), pied);
}
