//! T-1325, T-1327, T-1328 — le bloc d'impacts du réseau (R-1675, R-1676, R-1693, ADR-232).

use ax_det::impact::{ImpactCodes, ImpactError, QuantizedImpact, POINT_MAX};
use ax_det::DetRng;
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{ImpactDesc, NO_AUTHOR, NO_INDEX};
use ax_net::impact::{read_block, write_block, MAX_IMPACT_BYTES, MIN_IMPACT_BYTES};
use ax_net::BlockError;

/// Un choc tel que C-41 et C-35 le laissent, tiré au sort, avec toutes les décimales d'un `f32`.
fn choc(rng: &mut DetRng, seq: u32) -> ImpactDesc {
    let mut v = |amplitude: f32| (rng.next_f32() * 2.0 - 1.0) * amplitude;
    let droit = seq.is_multiple_of(5);
    ImpactDesc {
        assembly: Handle::new(3, 1),
        other: Handle::ABSENT,
        part: 0,
        zone: NO_INDEX,
        region: (seq % 32) as u16,
        _pad: 0,
        point_local: [v(4.0), v(2.0), v(30.0)],
        normal_local: [v(1.0), v(1.0), 1.0],
        tangent_local: [v(1.0), 1.0, v(1.0)],
        energy: 1.0e5,
        normal_energy: 5.0e4 + v(4.0e4),
        shear_energy: if droit { 0.0 } else { 5.0e4 + v(4.0e4) },
        deform_energy: 5.0e4 + v(5.0e4),
        stress: 5.0e8 + v(5.0e8),
        indenter_radius: 0.06 + v(0.05),
        effective_mass: 1_000.0,
        contact_area: 0.06 + v(0.05),
        rel_speed: 12.0,
        material_self: 0,
        material_other: 0,
        source: 0,
        flags: (seq % 16) as u8,
        _pad2: 0,
        seq,
        author: if droit { NO_AUTHOR } else { seq * 7 },
    }
}

fn chocs(graine: u64, nombre: u32) -> Vec<QuantizedImpact> {
    let mut rng = DetRng::new(graine);
    (1..=nombre)
        .map(|rang| QuantizedImpact::from_desc(&choc(&mut rng, rang * 3)).expect("valide"))
        .collect()
}

fn ecrit(impacts: &[QuantizedImpact]) -> Vec<u8> {
    let mut octets = Vec::new();
    write_block(impacts, &mut octets).expect("écrit");
    octets
}

fn bits(impact: &QuantizedImpact) -> Vec<u32> {
    let k = impact.kernel();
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

#[test]
fn t1325_le_client_relit_au_bit_pres_ce_que_le_serveur_applique() {
    let envoyes = chocs(1305, 5_000);
    let octets = ecrit(&envoyes);
    let recus = read_block(&octets, 5_000, 32).expect("lu");
    assert_eq!(recus.len(), envoyes.len());
    for (recu, envoye) in recus.iter().zip(&envoyes) {
        assert_eq!(bits(recu), bits(envoye));
        assert_eq!(recu.codes().author, envoye.codes().author);
    }
    // Et une seule écriture par impact : relire puis réécrire rend les octets.
    assert_eq!(ecrit(&recus), octets);
}

#[test]
fn t1325_les_octets_d_un_bloc_sont_figes() {
    let impact = QuantizedImpact::from_codes(ImpactCodes {
        seq: 300,
        region: 5,
        flags: 0b0010,
        author: 421,
        point: [1, -1, 1024],
        normal: [0x0102, -2],
        shear: 51,
        tangent: [0, 32_767],
        deform_energy: 0x47_2110,
        stress: 0x4D_9909,
        indenter_radius: 0x3D_4CCD,
        contact_area: 0x3C_4985,
    })
    .expect("valide");
    #[rustfmt::skip]
    let attendu = [
        1,                      // un impact
        0xAC, 0x02,             // rang 300
        5,                      // région
        0b0010,                 // drapeaux
        0xA5, 0x03,             // auteur 421
        2, 1, 0x80, 0x10,       // point, zigzag
        0x02, 0x01, 0xFE, 0xFF, // normale
        51,                     // part tangentielle
        0x00, 0x00, 0xFF, 0x7F, // tangente
        0x10, 0x21, 0x47,       // E_def
        0x09, 0x99, 0x4D,       // sigma
        0xCD, 0x4C, 0x3D,       // R_eff
        0x85, 0x49, 0x3C,       // aire
    ];
    assert_eq!(ecrit(&[impact]), attendu);
    assert_eq!(read_block(&attendu, 1, 6), Ok(vec![impact]));
}

#[test]
fn t1325_le_nombre_de_regions_n_est_pas_dans_le_format() {
    let base = *chocs(5, 1)[0].codes();
    for region in [0, 31, 32, 127, 128, 4_095, NO_INDEX - 1] {
        let impact =
            QuantizedImpact::from_codes(ImpactCodes { region, ..base }).expect("région admise");
        let octets = ecrit(&[impact]);
        assert_eq!(read_block(&octets, 1, region + 1), Ok(vec![impact]));
        assert_eq!(read_block(&octets, 1, region), Err(BlockError::Region));
    }
}

#[test]
fn t1327_un_bloc_abime_est_refuse_sans_paniquer() {
    let octets = ecrit(&chocs(1307, 12));

    for longueur in 0..octets.len() {
        assert!(
            read_block(&octets[..longueur], 64, 32).is_err(),
            "{longueur}"
        );
    }
    let mut suivi = octets.clone();
    suivi.push(0);
    assert_eq!(read_block(&suivi, 64, 32), Err(BlockError::Trailing));

    // Chaque bit : le bloc est refusé, ou lu comme un autre bloc bien formé, qui se réécrit pareil.
    for position in 0..octets.len() {
        for bit in 0..8 {
            let mut abime = octets.clone();
            abime[position] ^= 1 << bit;
            if let Ok(lus) = read_block(&abime, 64, 32) {
                assert_eq!(ecrit(&lus), abime);
            }
        }
    }

    // Des octets quelconques derrière un compte et un rang plausibles : ce qui se lit est fini.
    let mut rng = DetRng::new(13_070);
    let mut lus = 0;
    for _ in 0..200_000 {
        let longueur = 24 + (rng.next_f32() * 10.0) as usize;
        let mut bruit: Vec<u8> = (0..longueur)
            .map(|_| (rng.next_f32() * 256.0) as u8)
            .collect();
        bruit[..4].copy_from_slice(&[1, 1, 0, 0]);
        if let Ok(impacts) = read_block(&bruit, 64, 32) {
            lus += 1;
            for impact in &impacts {
                assert!(bits(impact)[3..]
                    .iter()
                    .all(|b| f32::from_bits(*b).is_finite()));
            }
        }
    }
    assert!(lus > 0, "le bruit n'a jamais atteint le noyau");
}

#[test]
fn t1327_chaque_defaut_porte_son_nom() {
    let octets = ecrit(&chocs(1, 2));
    assert_eq!(read_block(&[], 64, 32), Err(BlockError::Truncated));
    assert_eq!(read_block(&[0], 64, 32), Err(BlockError::Count));
    assert_eq!(read_block(&octets, 1, 32), Err(BlockError::Count));
    // Un compte immense devant quelques octets n'alloue rien.
    let mut immense = vec![0xFF, 0xFF, 0xFF, 0xFF, 0x0F];
    immense.extend_from_slice(&octets);
    assert_eq!(
        read_block(&immense, usize::MAX, 32),
        Err(BlockError::Truncated)
    );
    // Un varint de deux octets pour la valeur 2.
    let mut long = vec![0x82, 0x00];
    long.extend_from_slice(&octets[1..]);
    assert_eq!(read_block(&long, 64, 32), Err(BlockError::Varint));
    // Un écart de rang nul.
    let mut fige = octets.clone();
    fige[1] = 0;
    assert_eq!(read_block(&fige, 64, 32), Err(BlockError::Sequence));
    // Un rang qui déborde : l'écart de 5 après le dernier rang possible.
    let seul = |seq| {
        let codes = ImpactCodes {
            seq,
            ..*chocs(1, 1)[0].codes()
        };
        ecrit(&[QuantizedImpact::from_codes(codes).expect("valide")])
    };
    let mut deborde = seul(u32::MAX);
    deborde[0] = 2;
    deborde.extend_from_slice(&seul(5)[1..]);
    assert_eq!(read_block(&deborde, 64, 32), Err(BlockError::Sequence));
    // Une valeur que le noyau refuse : l'aire du dernier impact, nulle.
    let mut plat = octets.clone();
    let fin = plat.len();
    plat[fin - 3..].fill(0);
    assert_eq!(
        read_block(&plat, 64, 32),
        Err(BlockError::Impact(ImpactError::ContactArea))
    );
}

#[test]
fn t1327_un_bloc_impossible_ne_s_ecrit_pas() {
    let mut octets = vec![9];
    assert_eq!(write_block(&[], &mut octets), Err(BlockError::Count));
    let mut envoyes = chocs(2, 2);
    envoyes.swap(0, 1);
    assert_eq!(
        write_block(&envoyes, &mut octets),
        Err(BlockError::Sequence)
    );
    assert_eq!(octets, [9]);
}

#[test]
fn t1328_la_taille_d_un_impact_est_bornee() {
    let taille = |codes: ImpactCodes| {
        ecrit(&[QuantizedImpact::from_codes(codes).expect("valide")]).len() - 1
    };
    let base = *chocs(3, 1)[0].codes();
    let grand = ImpactCodes {
        seq: u32::MAX,
        region: NO_INDEX - 1,
        author: u32::MAX,
        point: [POINT_MAX, -POINT_MAX, POINT_MAX],
        shear: 1,
        ..base
    };
    assert_eq!(taille(grand), MAX_IMPACT_BYTES);
    let petit = ImpactCodes {
        seq: 1,
        region: 0,
        author: NO_AUTHOR,
        point: [0; 3],
        shear: 0,
        tangent: [0, 0],
        ..base
    };
    assert_eq!(taille(petit), MIN_IMPACT_BYTES);

    // Un véhicule de huit mètres, dont les impacts se suivent, sans auteur : sous les 32 octets que 21.6 annonçait.
    let mut rng = DetRng::new(1308);
    let envoyes: Vec<_> = (1..=1_000)
        .map(|seq| {
            let mut d = choc(&mut rng, seq);
            d.point_local[2] /= 7.5;
            d.author = NO_AUTHOR;
            QuantizedImpact::from_desc(&d).expect("valide")
        })
        .collect();
    let octets = ecrit(&envoyes).len();
    assert!(octets <= 32 * envoyes.len(), "{octets}");
}
