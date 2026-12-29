//! T-1329 — l'empreinte datée d'une région (R-291, R-1677, ADR-232).

use ax_det::digest_field;
use ax_net::digest::{
    read_block, write_block, DigestVerdict, RegionDigest, MAX_DIGEST_BYTES, MIN_DIGEST_BYTES,
};
use ax_net::BlockError;

fn empreintes() -> Vec<RegionDigest> {
    [(0, 0), (31, 12), (32, 300), (4_095, u32::MAX)]
        .into_iter()
        .map(|(region, last_seq)| RegionDigest {
            region,
            last_seq,
            digest: digest_field(&[region as i8, last_seq as i8, 3]),
        })
        .collect()
}

#[test]
fn t1329_le_bloc_fait_l_aller_retour_au_bit_pres() {
    let envoyees = empreintes();
    let mut octets = Vec::new();
    write_block(&envoyees, &mut octets).expect("écrit");
    assert_eq!(read_block(&octets, 4_096), Ok(envoyees.clone()));
    let mut encore = Vec::new();
    write_block(&read_block(&octets, 4_096).expect("déjà lu"), &mut encore).expect("écrit");
    assert_eq!(encore, octets);

    // La disposition, octet par octet.
    let une = RegionDigest {
        region: 5,
        last_seq: 300,
        digest: 0x0102_0304_0506_0708,
    };
    let mut octets = Vec::new();
    write_block(&[une], &mut octets).expect("écrit");
    assert_eq!(octets, [1, 5, 0xAC, 0x02, 8, 7, 6, 5, 4, 3, 2, 1]);
}

#[test]
fn t1329_un_bloc_abime_est_refuse() {
    let mut octets = Vec::new();
    write_block(&empreintes(), &mut octets).expect("écrit");
    for longueur in 0..octets.len() {
        assert!(read_block(&octets[..longueur], 4_096).is_err());
    }
    // Une région de trop pour la definition, puis des octets en trop.
    assert_eq!(read_block(&octets, 4_095), Err(BlockError::Region));
    octets.push(0);
    assert_eq!(read_block(&octets, 4_096), Err(BlockError::Trailing));
    // Plus d'empreintes que de régions, et aucune.
    assert_eq!(read_block(&octets, 3), Err(BlockError::Count));
    assert_eq!(read_block(&[0], 4_096), Err(BlockError::Count));

    // Deux fois la même région : ni écrite, ni lue.
    let double = [empreintes()[1]; 2];
    let mut sortie = vec![9];
    assert_eq!(write_block(&double, &mut sortie), Err(BlockError::Region));
    assert_eq!(write_block(&[], &mut sortie), Err(BlockError::Count));
    assert_eq!(sortie, [9]);
    let mut repete = Vec::new();
    write_block(&double[..1], &mut repete).expect("écrit");
    repete.extend_from_within(1..);
    repete[0] = 2;
    assert_eq!(read_block(&repete, 4_096), Err(BlockError::Region));
}

#[test]
fn t1329_la_taille_d_une_empreinte_est_bornee() {
    for (region, last_seq, attendu) in [
        (0, 0, MIN_DIGEST_BYTES),
        (u16::MAX - 1, u32::MAX, MAX_DIGEST_BYTES),
    ] {
        let mut octets = Vec::new();
        let une = RegionDigest {
            region,
            last_seq,
            digest: 0,
        };
        write_block(&[une], &mut octets).expect("écrit");
        assert_eq!(octets.len() - 1, attendu);
    }
}

#[test]
fn t1329_un_choc_en_route_n_est_pas_une_divergence() {
    let serveur = RegionDigest {
        region: 4,
        last_seq: 20,
        digest: 0xA,
    };
    // Le client n'a pas encore l'impact 20 : son champ diffère, et rien n'a divergé.
    let en_retard = RegionDigest {
        last_seq: 19,
        digest: 0xB,
        ..serveur
    };
    assert_eq!(serveur.compare(&en_retard), DigestVerdict::NotComparable);
    // Au même impact, un champ différent est à renvoyer, et la région est nommée.
    let fausse = RegionDigest {
        digest: 0xB,
        ..serveur
    };
    assert_eq!(serveur.compare(&fausse), DigestVerdict::Diverged);
    assert_eq!(serveur.compare(&serveur), DigestVerdict::Same);
    let autre = RegionDigest {
        region: 5,
        ..serveur
    };
    assert_eq!(serveur.compare(&autre), DigestVerdict::NotComparable);
}
