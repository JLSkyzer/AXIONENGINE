//! T-1322 à T-1327 — l'impact arrondi (R-292, R-1675, ADR-232).

use ax_det::impact::{
    ImpactCodes, ImpactError, KernelImpact, QuantizedImpact, DIRECTION_MAX, MAX_CONTACT_AREA,
    MAX_DEFORM_ENERGY, MAX_INDENTER_RADIUS, MIN_CONTACT_AREA, MIN_INDENTER_RADIUS, POINT_MAX,
};
use ax_det::{digest64, DetRng};
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{impact_flags, ImpactDesc, NO_AUTHOR, NO_INDEX};

/// Un choc de 1 000 kg à 12 m/s : 72 000 J, plus que ce qu'un demi-flottant porte.
fn desc() -> ImpactDesc {
    ImpactDesc {
        assembly: Handle::new(1, 1),
        other: Handle::ABSENT,
        part: 2,
        zone: NO_INDEX,
        region: 5,
        _pad: 0,
        point_local: [1.234_567, -0.4, 29.999],
        normal_local: [0.6, 0.0, -0.8],
        tangent_local: [0.8, 0.0, 0.6],
        energy: 72_000.0,
        normal_energy: 60_000.0,
        shear_energy: 12_000.0,
        deform_energy: 41_234.567,
        stress: 3.21e8,
        indenter_radius: 0.05,
        effective_mass: 1_000.0,
        contact_area: 0.0123,
        rel_speed: 12.0,
        material_self: 1,
        material_other: 2,
        source: 0,
        flags: impact_flags::BLUNT,
        _pad2: 0,
        seq: 17,
        author: 421,
    }
}

fn bits(k: &KernelImpact) -> Vec<u32> {
    let mut out = vec![k.seq, u32::from(k.region), u32::from(k.flags)];
    let scalaires = [
        k.shear_ratio,
        k.deform_energy,
        k.stress,
        k.indenter_radius,
        k.contact_area,
    ];
    for groupe in [&k.point[..], &k.normal, &k.tangent, &scalaires] {
        out.extend(groupe.iter().map(|v| v.to_bits()));
    }
    out
}

fn codes() -> ImpactCodes {
    *QuantizedImpact::from_desc(&desc()).expect("valide").codes()
}

fn direction(code: [i16; 2]) -> [f32; 3] {
    let codes = ImpactCodes {
        normal: code,
        ..codes()
    };
    QuantizedImpact::from_codes(codes)
        .expect("valide")
        .kernel()
        .normal
}

#[test]
fn t1322_un_flottant_compact_se_relit_sans_arrondi() {
    // Relu puis arrondi de nouveau, un code ne bouge pas, et les valeurs croissent avec lui.
    let mut d = desc();
    let mut c = codes();
    let mut previous = -1.0f32;
    for code in 0..=0x7F_7FFFu32 {
        let value = f32::from_bits(code << 8);
        assert!(value > previous);
        previous = value;
        // Un code sur 61, premier avec toute puissance de deux, puis tous ceux du bord.
        if code.is_multiple_of(61) || code > 0x7F_7F00 {
            c.stress = code;
            let impact = QuantizedImpact::from_codes(c).expect("fini");
            assert_eq!(impact.kernel().stress.to_bits(), value.to_bits());
            d.stress = value;
            let again = QuantizedImpact::from_desc(&d).expect("fini");
            assert_eq!(again.codes().stress, code);
        }
    }
}

#[test]
fn t1322_l_erreur_d_un_flottant_compact_est_bornee() {
    let mut rng = DetRng::new(1302);
    let mut d = desc();
    for _ in 0..50_000 {
        d.stress = 1.0e12 * rng.next_f32() + 1.0;
        let relu = QuantizedImpact::from_desc(&d)
            .expect("fini")
            .kernel()
            .stress;
        let erreur = (f64::from(relu) - f64::from(d.stress)).abs() / f64::from(d.stress);
        assert!(erreur <= 1.0 / 65_536.0, "{} -> {relu}", d.stress);
    }
}

#[test]
fn t1323_une_direction_relue_est_unitaire_et_proche() {
    let mut rng = DetRng::new(1303);
    let mut d = desc();
    let mut pire = 0.0f64;
    let norme = |v: [f32; 3]| v.iter().map(|c| f64::from(*c).powi(2)).sum::<f64>().sqrt();
    for _ in 0..200_000 {
        let mut tirage = || rng.next_f32() * 2.0 - 1.0;
        let v = [tirage(), tirage(), tirage()];
        if norme(v) < 1.0e-3 {
            continue;
        }
        d.normal_local = v;
        let relu = QuantizedImpact::from_desc(&d)
            .expect("non nulle")
            .kernel()
            .normal;
        assert!((norme(relu) - 1.0).abs() < 1.0e-6, "{v:?} -> {relu:?}");
        let ecart = v
            .iter()
            .zip(relu)
            .map(|(a, b)| (f64::from(*a) / norme(v) - f64::from(b)).powi(2))
            .sum::<f64>()
            .sqrt();
        pire = pire.max(ecart);
    }
    assert!(pire < 0.01f64.to_radians(), "{} degré", pire.to_degrees());
}

#[test]
fn t1323_les_axes_se_relisent_exactement() {
    let mut d = desc();
    for axe in 0..3 {
        for signe in [1.0f32, -1.0] {
            let mut v = [0.0; 3];
            v[axe] = signe;
            d.normal_local = v;
            let relu = QuantizedImpact::from_desc(&d).expect("axe").kernel().normal;
            assert_eq!(relu, v);
        }
    }
}

#[test]
fn t1323_les_bits_d_une_direction_relue_sont_figes() {
    // Ce que deux machines doivent calculer pareil. Une valeur changée ici change le champ de tous les joueurs : elle
    // demande une nouvelle DET_KERNEL_VERSION, jamais une nouvelle empreinte seule.
    let mut octets = Vec::new();
    let limite = i32::from(DIRECTION_MAX);
    for a in (-limite..=limite).step_by(331) {
        for b in (-limite..=limite).step_by(337) {
            for composante in direction([a as i16, b as i16]) {
                octets.extend_from_slice(&composante.to_bits().to_le_bytes());
            }
        }
    }
    let empreinte = digest64(&octets);
    assert_eq!(empreinte, 0xFC4E_1DF8_2EFD_770C, "{empreinte:#018X}");
}

#[test]
fn t1324_le_point_est_sur_une_grille_relue_exactement() {
    let mut d = desc();
    for code in [
        0,
        1,
        -1,
        1023,
        1024,
        -30 * 1024,
        61_441,
        POINT_MAX,
        -POINT_MAX,
    ] {
        let metres = code as f32 / 1024.0;
        // La valeur de la grille ne bouge pas ; à moins d'un demi-pas, elle y revient.
        for delta in [0.0, 0.4 / 1024.0, -0.4 / 1024.0] {
            if code.abs() == POINT_MAX && delta != 0.0 {
                continue;
            }
            d.point_local = [metres + delta, 0.0, 0.0];
            let impact = QuantizedImpact::from_desc(&d).expect("dans la plage");
            assert_eq!(impact.codes().point[0], code, "{metres} + {delta}");
            assert_eq!(impact.kernel().point[0].to_bits(), metres.to_bits());
        }
    }
    for hors in [1024.0, -1024.0, f32::NAN, f32::INFINITY, f32::MAX] {
        d.point_local = [0.0, hors, 0.0];
        assert_eq!(QuantizedImpact::from_desc(&d), Err(ImpactError::Point));
    }
}

#[test]
fn t1325_arrondir_un_impact_deja_arrondi_ne_change_rien() {
    let mut rng = DetRng::new(1305);
    let mut d = desc();
    for seq in 1..20_000 {
        let mut v = || rng.next_f32() * 2.0 - 1.0;
        d.seq = seq;
        d.point_local = [v() * 30.0, v() * 30.0, v() * 30.0];
        d.deform_energy = (v() + 1.0) * 1.0e6;
        d.stress = (v() + 1.0) * 1.0e9;
        d.indenter_radius = (v() + 1.001) * 0.5;
        d.contact_area = (v() + 1.001) * 0.5;
        d.shear_energy = (v() + 1.0) * 1.0e5;
        let premier = QuantizedImpact::from_desc(&d).expect("valide");
        let k = premier.kernel();
        let relu = ImpactDesc {
            point_local: k.point,
            normal_energy: 1.0 - k.shear_ratio,
            shear_energy: k.shear_ratio,
            deform_energy: k.deform_energy,
            stress: k.stress,
            indenter_radius: k.indenter_radius,
            contact_area: k.contact_area,
            ..d
        };
        let second = QuantizedImpact::from_desc(&relu).expect("valide");
        assert_eq!(second, premier);
        assert_eq!(bits(&second.kernel()), bits(&k));
    }
}

#[test]
fn t1325_l_auteur_voyage_sans_toucher_au_champ() {
    let mut d = desc();
    let conduit = QuantizedImpact::from_desc(&d).expect("valide");
    assert_eq!(conduit.codes().author, 421);
    d.author = NO_AUTHOR;
    let seul = QuantizedImpact::from_desc(&d).expect("valide");
    assert_eq!(seul.codes().author, NO_AUTHOR);
    assert_eq!(bits(&conduit.kernel()), bits(&seul.kernel()));
}

#[test]
fn t1326_les_chocs_que_le_cahier_des_charges_annonce_tiennent() {
    let mut d = desc();
    // La scène de référence, puis la borne haute de la configuration, au bout d'une coque de 60 m.
    for (energie, x) in [(72_000.0f32, 0.0), (MAX_DEFORM_ENERGY, 59.5)] {
        d.deform_energy = energie;
        d.point_local[0] = x;
        let k = QuantizedImpact::from_desc(&d).expect("tient").kernel();
        assert!((k.deform_energy - energie).abs() / energie < 1.0 / 65_536.0);
        assert_eq!(k.point[0], x);
    }
}

#[test]
fn t1326_sans_energie_tangentielle_aucune_tangente_n_est_exigee() {
    let mut d = desc();
    d.shear_energy = 0.0;
    d.tangent_local = [0.0; 3];
    let k = QuantizedImpact::from_desc(&d).expect("choc droit").kernel();
    assert_eq!(k.shear_ratio, 0.0);
    assert_eq!(k.tangent, [0.0; 3]);
    // Et un glissement pur se dit en entier.
    let mut d = desc();
    d.normal_energy = 0.0;
    let k = QuantizedImpact::from_desc(&d).expect("glissement").kernel();
    assert_eq!(k.shear_ratio, 1.0);
}

#[test]
fn t1327_ce_qui_ne_peut_pas_entrer_dans_le_noyau_est_refuse_et_nomme() {
    let refuse = |change: fn(&mut ImpactDesc), attendu: ImpactError| {
        let mut d = desc();
        change(&mut d);
        assert_eq!(QuantizedImpact::from_desc(&d), Err(attendu));
    };
    refuse(|d| d.seq = 0, ImpactError::Sequence);
    refuse(|d| d.region = NO_INDEX, ImpactError::Region);
    refuse(|d| d.flags = 0x10, ImpactError::Flags);
    refuse(|d| d.normal_local = [0.0; 3], ImpactError::Normal);
    refuse(|d| d.normal_local[1] = f32::NAN, ImpactError::Normal);
    refuse(|d| d.normal_local = [f32::MAX; 3], ImpactError::Normal);
    refuse(|d| d.tangent_local = [0.0; 3], ImpactError::Tangent);
    refuse(|d| d.shear_energy = -1.0, ImpactError::Energy);
    refuse(|d| d.normal_energy = f32::NAN, ImpactError::Energy);
    refuse(|d| d.deform_energy = -1.0, ImpactError::Energy);
    refuse(|d| d.deform_energy = 1.1e9, ImpactError::Energy);
    refuse(|d| d.deform_energy = f32::INFINITY, ImpactError::Energy);
    refuse(|d| d.stress = f32::NAN, ImpactError::Stress);
    refuse(|d| d.stress = -1.0, ImpactError::Stress);
    refuse(|d| d.indenter_radius = 0.0, ImpactError::IndenterRadius);
    refuse(|d| d.indenter_radius = 1025.0, ImpactError::IndenterRadius);
    refuse(|d| d.contact_area = 0.0, ImpactError::ContactArea);
    refuse(|d| d.contact_area = f32::INFINITY, ImpactError::ContactArea);

    // Les bornes elles-mêmes passent.
    for (rayon, aire) in [
        (MIN_INDENTER_RADIUS, MIN_CONTACT_AREA),
        (MAX_INDENTER_RADIUS, MAX_CONTACT_AREA),
    ] {
        let mut d = desc();
        d.indenter_radius = rayon;
        d.contact_area = aire;
        let k = QuantizedImpact::from_desc(&d).expect("borne").kernel();
        assert_eq!((k.indenter_radius, k.contact_area), (rayon, aire));
    }
}

#[test]
fn t1327_des_entiers_impossibles_sont_refuses() {
    let refuse = |change: fn(&mut ImpactCodes), attendu: ImpactError| {
        let mut c = codes();
        change(&mut c);
        assert_eq!(QuantizedImpact::from_codes(c), Err(attendu));
    };
    refuse(|c| c.point[2] = POINT_MAX + 1, ImpactError::Point);
    refuse(|c| c.point[0] = i32::MIN, ImpactError::Point);
    refuse(|c| c.normal[0] = i16::MIN, ImpactError::Normal);
    refuse(|c| c.tangent[1] = i16::MIN, ImpactError::Tangent);
    // Une tangente sans énergie tangentielle : deux écritures du même impact, une seule est la bonne.
    refuse(|c| c.shear = 0, ImpactError::Tangent);
    // Un infini, un NaN, un nombre négatif et un code de plus de 24 bits.
    refuse(|c| c.stress = 0x7F_8000, ImpactError::Stress);
    refuse(|c| c.stress = 0x7F_FFFF, ImpactError::Stress);
    refuse(|c| c.stress = 0x80_0001, ImpactError::Stress);
    refuse(|c| c.stress = 0x0100_0000, ImpactError::Stress);
    refuse(|c| c.indenter_radius = 0, ImpactError::IndenterRadius);
}
