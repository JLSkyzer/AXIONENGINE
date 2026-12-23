//! T-983, T-984 : le profil de qualité remis au rendu ne change rien à la simulation (R-841, ADR-192 D4). La
//! même scène — des caisses qui tombent en biais sur un socle fixe — avance 90 ticks sans profil, puis sous
//! chaque niveau de chaque champ de DM-18 ; les états des corps, octet pour octet, sont les mêmes.
//!
//! Une session cliente, comme en solo, où le serveur intégré et le rendu partagent la session native.
//!
//! Un seul test : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

mod common;

use ax_det::digest::digest64;
use ax_math::Vec3;
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, ColliderDesc, ColliderShape};
use ax_model::dm::quality::{QualityProfile, QUALITY_LEVEL_MAX};
use axion_native::abi::{
    axion_init, axion_set_quality, axion_shutdown, axion_sim_collect, axion_sim_submit,
    AxionCollectResult, AXION_OK, AXION_SIDE_CLIENT,
};
use common::{acquerir, creation, relacher, Modele};

const SOCLE: u64 = 0x0DEF_0000_0000_0983;
const CAISSE: u64 = 0x0DEF_0000_0000_0984;

/// Les ticks simulés : la chute, les chocs et le début du repos.
const TICKS: u64 = 90;

/// Les caisses lâchées sur le socle.
const CAISSES: usize = 3;
/// Les corps rapportés à chaque tick : les caisses et le socle fixe (R-702, amendement A260).
const RAPPORTES: usize = CAISSES + 1;

/// Octets d'un `BodyState` (DM-08).
const ETAT: usize = 80;

/// Les champs de niveau de DM-18, avant les six octets réservés.
const CHAMPS: usize = QualityProfile::BYTES - 6;

fn boite(demi: f32) -> ColliderDesc {
    ColliderDesc {
        shape: ColliderShape::Box {
            half_extents: [demi, 0.5, demi],
        },
        local: Transform::identity(),
        material: u16::MAX,
        _pad: 0,
        group: u32::MAX,
        mask: u32::MAX,
        flags: 0,
        density: 1000.0,
        damage_zone: u16::MAX,
        part: u16::MAX,
        region: u16::MAX,
        _pad2: 0,
        hull_points_offset: 0,
        hull_points_count: 0,
    }
}

/// Ajoute une commande au flux, payload rembourré à 8 octets.
fn push(stream: &mut Vec<u8>, op: u32, payload: &[u8]) {
    stream.extend_from_slice(&op.to_le_bytes());
    stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    stream.extend_from_slice(payload);
    stream.resize(stream.len().next_multiple_of(8), 0);
}

/// Un joueur à l'origine de la dimension 0, redit à chaque tick (R-610, R-612).
fn joueur() -> Vec<u8> {
    let mut payload = 0u64.to_le_bytes().to_vec();
    payload.extend_from_slice(&1u32.to_le_bytes());
    payload.extend_from_slice(&0u32.to_le_bytes());
    for value in [0.0f64, 64.0, 0.0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload
}

/// La naissance du socle et de trois caisses décalées, qui se heurtent en tombant.
fn naissances() -> Vec<(u32, Vec<u8>)> {
    let pose = |x: f64, y: f64, z: f64| WorldTransform {
        position: [x, y, z],
        rotation: [0.0, 0.0, 0.0, 1.0],
    };
    [
        (SOCLE, pose(0.0, 64.0, 0.0)),
        (CAISSE, pose(0.35, 65.6, 0.0)),
        (CAISSE, pose(-0.3, 67.0, 0.2)),
        (CAISSE, pose(0.1, 68.5, -0.4)),
    ]
    .into_iter()
    .enumerate()
    .map(|(rang, (definition, spawn))| {
        let handle = Handle::new(u32::try_from(rang).unwrap() + 1, 1);
        (
            opcode::CREATE_ASSEMBLY,
            creation(handle, 0, spawn, definition, 0, None),
        )
    })
    .collect()
}

/// Avance un tick portant `commandes` ; rend les octets des états des corps.
fn tick(ctx: u64, numero: u64, commandes: &[(u32, Vec<u8>)]) -> Vec<u8> {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    for (op, payload) in commandes {
        push(&mut stream, *op, payload);
    }
    let count = u32::try_from(commandes.len()).unwrap();
    let entree = acquerir(ctx, BufferKind::SimIn, stream.len() as u64);
    let view = unsafe {
        std::slice::from_raw_parts_mut(entree.ptr, usize::try_from(entree.capacity).unwrap())
    };
    BufferHeader {
        kind: BufferKind::SimIn,
        generation: entree.generation,
        schema_version: 0,
        payload_len: stream.len() as u64,
        element_count: count,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + stream.len()].copy_from_slice(&stream);
    assert_eq!(unsafe { axion_sim_submit(ctx, numero, count, 0) }, AXION_OK);
    let mut result = AxionCollectResult::default();
    assert_eq!(
        unsafe { axion_sim_collect(ctx, u64::MAX, &raw mut result) },
        AXION_OK
    );
    let sortie = acquerir(ctx, BufferKind::SimOut, 0);
    let view = unsafe {
        std::slice::from_raw_parts(sortie.ptr, usize::try_from(sortie.capacity).unwrap())
    };
    let etats = view[HEADER_BYTES..HEADER_BYTES + result.state_count as usize * ETAT].to_vec();
    relacher(ctx, sortie);
    relacher(ctx, entree);
    etats
}

/// L'empreinte de chaque tick de la scène dans une session neuve, sous `profil`.
fn empreintes(profil: Option<[u8; QualityProfile::BYTES]>) -> Vec<u64> {
    let mut ctx = 0u64;
    assert_eq!(
        unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_CLIENT, &raw mut ctx) },
        AXION_OK
    );
    let mut socle = BodyDesc::undeclared(0);
    socle.can_sleep = 0;
    assert_eq!(
        Modele::seul(vec![boite(4.0)], socle).inscrire(ctx, SOCLE),
        AXION_OK
    );
    assert_eq!(
        Modele::seul(vec![boite(0.5)], BodyDesc::undeclared(2)).inscrire(ctx, CAISSE),
        AXION_OK
    );
    if let Some(bytes) = profil {
        assert_eq!(
            unsafe { axion_set_quality(ctx, bytes.as_ptr().cast()) },
            AXION_OK
        );
    }

    let mut suite = Vec::new();
    let mut premier = Vec::new();
    let mut dernier = Vec::new();
    for numero in 1..=TICKS {
        let mut commandes = if numero == 1 {
            naissances()
        } else {
            Vec::new()
        };
        commandes.push((opcode::SET_OBSERVERS, joueur()));
        let etats = tick(ctx, numero, &commandes);
        assert_eq!(
            etats.len(),
            RAPPORTES * ETAT,
            "les trois caisses et le socle fixe, tick {numero}"
        );
        suite.push(digest64(&etats));
        if numero == 1 {
            premier = etats.clone();
        }
        dernier = etats;
    }
    // La scène a bien vécu : les caisses sont descendues et au moins une a été déviée par un choc.
    let position = |etats: &[u8], corps: usize| {
        let lire = |at: usize| {
            f64::from_le_bytes(
                etats[corps * ETAT + at..corps * ETAT + at + 8]
                    .try_into()
                    .unwrap(),
            ) as f32
        };
        Vec3::new(lire(8), lire(16), lire(24))
    };
    assert!(
        (0..RAPPORTES).any(|corps| position(&dernier, corps).y < position(&premier, corps).y - 0.5)
    );
    assert!((0..RAPPORTES).any(|corps| {
        let avant = position(&premier, corps);
        let apres = position(&dernier, corps);
        (avant.x - apres.x).abs() > 0.05 || (avant.z - apres.z).abs() > 0.05
    }));
    // R-322 : le tampon des événements que le dernier collect a publié se rend avant l'arrêt.
    relacher(ctx, acquerir(ctx, BufferKind::Events, 0));
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK);
    suite
}

#[test]
fn t983_t984_aucun_profil_de_qualite_ne_change_la_simulation() {
    let reference = empreintes(None);
    assert_eq!(reference.len() as u64, TICKS);
    for champ in 0..CHAMPS {
        for niveau in 0..=QUALITY_LEVEL_MAX {
            let mut bytes = [0u8; QualityProfile::BYTES];
            bytes[champ] = niveau;
            assert_eq!(
                empreintes(Some(bytes)),
                reference,
                "champ {champ} au niveau {niveau}"
            );
        }
    }
}
