//! T-1650 (T-824) — deux côtés divergés convergent : le champ d'un client tenu sans corps reçoit d'autres chocs que le serveur,
//! leurs empreintes diffèrent ; l'instantané que le serveur écrit, appliqué au client par `axion_deform_snapshot_apply`, les
//! rend égales, et le client marche de nouveau sur la forme du serveur. La décision de renvoyer est à Java (`DeformSyncTest`,
//! T-1447) ; ici se juge ce qu'il renvoie, à la vraie frontière.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/caisse.rs"]
mod caisse;
mod common;

use ax_det::{ImpactCodes, QuantizedImpact};
use ax_model::buffer::{BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{deform_regions_flags, opcode};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::handle::Handle;
use ax_net::impact::write_block;
use axion_native::abi::{
    axion_deform_apply, axion_deform_replay, axion_deform_snapshot_apply,
    axion_deform_snapshot_write, axion_init, AXION_OK, AXION_SIDE_SERVER,
};
use caisse::{create, digest, inscrire, last_error, materials, pas, put, raw, tick, DEFINITION};
use common::relacher;

fn blow(seq: u32, x: i32) -> QuantizedImpact {
    let compact = |v: f32| v.to_bits() >> 8;
    QuantizedImpact::from_codes(ImpactCodes {
        seq,
        region: 0,
        flags: 0,
        author: 0,
        point: [x, 307, 0],
        normal: [0, 32_767],
        shear: 0,
        tangent: [0, 0],
        deform_energy: compact(100_000.0),
        stress: compact(4.0e9),
        indenter_radius: compact(0.15),
        contact_area: compact(0.4),
    })
    .expect("impact admis")
}

fn feed(ctx: u64, assembly: Handle, impacts: &[QuantizedImpact]) -> u32 {
    let mut inner = Vec::new();
    write_block(impacts, &mut inner).expect("bloc");
    let mut bytes = Vec::new();
    DeformBlock {
        assembly,
        impact_count: impacts.len() as u32,
        bytes: &inner,
    }
    .write_le(&mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, impacts.len());
    impacts.len() as u32
}

/// L'instantané que le serveur écrit du champ d'une assembly : la charge de `NET_OUT`.
fn instantane(ctx: u64, handle: Handle) -> Vec<u8> {
    let mut size = 0;
    // SAFETY: `size` est une variable locale.
    let code = unsafe { axion_deform_snapshot_write(ctx, raw(handle), &raw mut size) };
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
    let info = common::acquerir(ctx, BufferKind::NetOut, 0);
    // SAFETY: le tampon est acquis, et la copie se fait avant qu'il ne soit rendu.
    let out = unsafe { std::slice::from_raw_parts(info.ptr.add(HEADER_BYTES), size as usize) };
    let out = out.to_vec();
    relacher(ctx, info);
    out
}

#[test]
fn t1650_t824_un_champ_diverge_converge_par_l_instantane_du_serveur() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);
    let (server, a) = create(2, 0);
    pas(ctx, &[materials(2.5e8), a]);

    // Le client tient le champ d'un engin sans corps, comme un joueur qui le suit.
    let client = Handle::new(12, 1);
    let mut payload = [client.index, client.generation, 0, 0, 8]
        .iter()
        .chain(&[deform_regions_flags::REPLAYED | deform_regions_flags::FROM_DEFINITION])
        .flat_map(|word| word.to_le_bytes())
        .collect::<Vec<u8>>();
    payload.extend_from_slice(&DEFINITION.to_le_bytes());
    tick(ctx, &[(opcode::SET_DEFORM_REGIONS, payload)]);

    // Le serveur prend deux chocs ; le client en rejoue un autre : ses empreintes ne peuvent pas être celles du serveur.
    let count = feed(ctx, server, &[blow(2, -300), blow(4, 200)]);
    let mut pages = 0;
    // SAFETY: `pages` est une variable locale.
    assert_eq!(
        unsafe { axion_deform_apply(ctx, count, &raw mut pages) },
        AXION_OK
    );
    pas(ctx, &[]);
    let count = feed(ctx, client, &[blow(3, 450)]);
    // SAFETY: `pages` est une variable locale.
    assert_eq!(
        unsafe { axion_deform_replay(ctx, count, &raw mut pages) },
        AXION_OK,
        "{}",
        last_error(ctx)
    );
    let authoritative = digest(ctx, server).expect("le serveur tient son champ");
    let diverged = digest(ctx, client).expect("le client tient le sien");
    assert!(!authoritative.is_empty() && !diverged.is_empty());
    assert_ne!(diverged, authoritative, "les deux côtés ont divergé");

    let blob = instantane(ctx, server);
    // SAFETY: `blob` est une variable locale de la longueur annoncée.
    let code = unsafe { axion_deform_snapshot_apply(ctx, raw(client), blob.as_ptr(), blob.len()) };
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
    assert_eq!(
        digest(ctx, client).expect("le client tient son champ"),
        authoritative,
        "après le renvoi, les deux empreintes sont égales"
    );
    assert_eq!(
        instantane(ctx, client),
        blob,
        "et le champ lui-même, octet pour octet"
    );
    assert_eq!(
        digest(ctx, server).ok(),
        Some(authoritative),
        "le serveur n'a rien changé"
    );
}
