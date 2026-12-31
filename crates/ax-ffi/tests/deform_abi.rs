//! T-1397 — IF-04 et les opcodes de déformation, à travers la vraie frontière (ADR-237) : des régions et des matériaux par
//! `SIM_IN`, des impacts par `DEFORM_IN`, des pages par `DEFORM_OUT`, une empreinte, un instantané, une réparation.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

use ax_det::{ImpactCodes, QuantizedImpact};
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader, SetDeformLevel};
use ax_model::dm::deform::{DeformBlock, DeformPage};
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::DeformRegionDesc;
use ax_model::dm::physics::PhysicsMaterial;
use axion_native::abi::{
    axion_buffer_acquire, axion_buffer_release, axion_deform_apply, axion_deform_digest,
    axion_deform_field, axion_deform_read, axion_deform_repair, axion_deform_replay,
    axion_deform_snapshot_apply, axion_deform_snapshot_write, axion_init, axion_last_error,
    axion_sim_cancel, axion_sim_collect, axion_sim_submit, AxionBufferInfo, AxionCollectResult,
    AXION_DEFORM_READ_RUPTURED, AXION_E_DEFORM_IMPACT, AXION_E_INVALID_BUFFER,
    AXION_E_INVALID_HANDLE, AXION_OK, AXION_SIDE_CLIENT,
};
use axion_native::context;

const SERVED: Handle = Handle {
    index: 3,
    generation: 1,
};
const REPLAYED: Handle = Handle {
    index: 4,
    generation: 7,
};
const RESTORED: Handle = Handle {
    index: 5,
    generation: 1,
};
const UNKNOWN: Handle = Handle {
    index: 6,
    generation: 1,
};

fn raw(handle: Handle) -> u64 {
    u64::from(handle.index) | u64::from(handle.generation) << 32
}

fn acquire(ctx: u64, kind: BufferKind, capacity: usize) -> (&'static mut [u8], u32) {
    let mut info = AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    };
    // SAFETY: `info` est une variable locale.
    let code = unsafe { axion_buffer_acquire(ctx, kind.as_u32(), capacity as u64, &raw mut info) };
    assert_eq!(code, AXION_OK, "{kind:?}");
    // SAFETY: le tampon vit autant que la session, et chaque appelant lâche la vue avant l'appel natif suivant.
    let view = unsafe {
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    (view, info.generation)
}

fn put(ctx: u64, kind: BufferKind, bytes: &[u8], count: usize) {
    let (view, generation) = acquire(ctx, kind, bytes.len());
    BufferHeader {
        kind,
        generation,
        schema_version: 1,
        payload_len: bytes.len() as u64,
        element_count: count as u32,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(bytes);
}

/// Soumet des commandes et joue un tick de simulation.
fn tick(ctx: u64, commands: &[(u32, Vec<u8>)]) {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    for (op, payload) in commands {
        stream.extend_from_slice(&op.to_le_bytes());
        stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        stream.extend_from_slice(payload);
        stream.resize(stream.len().next_multiple_of(8), 0);
    }
    put(ctx, BufferKind::SimIn, &stream, commands.len());
    let mut result = AxionCollectResult::default();
    // SAFETY: `result` est une variable locale.
    unsafe {
        assert_eq!(axion_sim_submit(ctx, 1, commands.len() as u32, 0), AXION_OK);
        assert_eq!(axion_sim_collect(ctx, u64::MAX, &raw mut result), AXION_OK);
    }
}

fn materials() -> Vec<u8> {
    let steel = PhysicsMaterial {
        yield_strength: 2.5e8,
        fracture_strength: 4.0e8,
        hardness_pressure: 7.5e8,
        plasticity: 0.8,
        damping: 0.1,
        deformation_resistance: 1.0,
        spread_factor: 1.0,
        thickness_spread: 1.0,
        ..PhysicsMaterial::read_le(&[0; PhysicsMaterial::BYTES]).expect("matériau")
    };
    let mut payload = [1u32.to_le_bytes(), 0u32.to_le_bytes()].concat();
    steel.write_le(&mut payload);
    payload
}

fn words(handle: Handle, rest: &[u32]) -> Vec<u8> {
    [handle.index, handle.generation]
        .iter()
        .chain(rest)
        .flat_map(|word| word.to_le_bytes())
        .collect()
}

/// Deux régions de 8 × 4 × 8 nœuds, l'une par part ; la seconde a sa première rangée de nœuds ancrée.
fn regions(handle: Handle, flags: u32, material: u16) -> Vec<u8> {
    let nodes = 8 * 4 * 8u32;
    let mut payload = words(handle, &[2, 0, nodes / 8 * 2, flags]);
    for part in 0..2u16 {
        DeformRegionDesc {
            name_hash: u64::from(part),
            root_node: 0,
            part,
            res: [8, 4, 8],
            flags: 0,
            obb_center: [f32::from(part) * 2.0, 0.0, 0.0],
            obb_half: [0.7, 0.3, 0.7],
            obb_rot: [0.0, 0.0, 0.0, 1.0],
            thickness: 0.002,
            max_disp: 0.2,
            anchor_mask_offset: u32::from(part) * nodes / 8,
            node_count: nodes,
            hull_binding_offset: 0,
            hull_binding_count: 0,
            material,
            _pad: 0,
        }
        .write_le(&mut payload);
    }
    let mut masks = vec![0u8; nodes as usize / 8 * 2];
    masks[nodes as usize / 8] = 0xFF;
    payload.extend_from_slice(&masks);
    payload
}

fn hit(seq: u32, region: u16) -> QuantizedImpact {
    let compact = |v: f32| v.to_bits() >> 8;
    QuantizedImpact::from_codes(ImpactCodes {
        seq,
        region,
        flags: 0,
        author: 0,
        point: [i32::from(region) * 2048, 0, 700],
        normal: [0, 0],
        shear: 0,
        tangent: [0, 0],
        deform_energy: compact(300_000.0),
        stress: compact(4.0e9),
        indenter_radius: compact(0.05),
        contact_area: compact(0.05),
    })
    .expect("impact admis")
}

/// Un bloc de `DEFORM_IN`, tel que le réseau l'apporte.
fn block(handle: Handle, impacts: &[QuantizedImpact], out: &mut Vec<u8>) {
    let mut bytes = Vec::new();
    ax_net::impact::write_block(impacts, &mut bytes).expect("bloc");
    DeformBlock {
        assembly: handle,
        impact_count: impacts.len() as u32,
        bytes: &bytes,
    }
    .write_le(out);
}

type Deform = unsafe extern "C" fn(u64, u32, *mut u32) -> i32;

/// Appelle `apply` ou `replay` et rend le code et les pages de chaque assembly, dans l'ordre d'écriture.
fn deform(ctx: u64, call: Deform, impacts: u32) -> (i32, Vec<(Handle, u16)>) {
    let mut count = u32::MAX;
    // SAFETY: `count` est une variable locale.
    let code = unsafe { call(ctx, impacts, &raw mut count) };
    assert_ne!(count, u32::MAX, "le compte est écrit, code {code}");
    let mut pages = Vec::new();
    if count > 0 {
        let (view, _) = acquire(ctx, BufferKind::DeformOut, 0);
        // T-1550 : les pages sont au schéma 2, celui où l'octet 7 d'un résidu porte des drapeaux (ADR-246).
        let header = BufferHeader::read(view).expect("en-tête");
        assert_eq!(header.schema_version, 2);
        let mut rest = &view[HEADER_BYTES..];
        for _ in 0..count {
            let (page, used) = DeformPage::read_le(rest).expect("page lisible");
            pages.push((page.assembly, page.region));
            rest = &rest[used..];
        }
        // T-1620 : Java n'a que l'en-tête pour savoir où les pages s'arrêtent.
        assert_eq!(
            header.payload_len,
            (view.len() - HEADER_BYTES - rest.len()) as u64
        );
    }
    (code, pages)
}

fn digest(ctx: u64, handle: Handle) -> Vec<u8> {
    let (mut out, mut length) = (vec![0u8; 256], usize::MAX);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code =
        unsafe { axion_deform_digest(ctx, raw(handle), out.as_mut_ptr(), 256, &raw mut length) };
    assert_eq!(code, AXION_OK);
    out.truncate(length);
    out
}

/// Ce qu'une région montre à travers la frontière : ses drapeaux, ses nœuds par axe, moyen, maximal, déformation relative.
type Shown = (u8, [u8; 3], [f32; 3]);

/// Le niveau et les régions que rend `axion_deform_read`.
fn read(ctx: u64, handle: Handle) -> (u32, Vec<Shown>) {
    let mut length = 0;
    // SAFETY: capacité nulle, `length` est local.
    let code =
        unsafe { axion_deform_read(ctx, raw(handle), std::ptr::null_mut(), 0, &raw mut length) };
    assert_eq!(code, AXION_OK);
    let (mut out, mut written) = (vec![0u8; length], 0);
    // SAFETY: `out` a la capacité annoncée, `written` est local.
    let code =
        unsafe { axion_deform_read(ctx, raw(handle), out.as_mut_ptr(), length, &raw mut written) };
    assert_eq!((code, written), (AXION_OK, length));
    let word = |at: usize| u32::from_le_bytes(out[at..at + 4].try_into().unwrap());
    let (count, level) = (word(0), word(4));
    let mut at = 8;
    let regions = (0..count)
        .map(|_| {
            let name = usize::from(u16::from_le_bytes([out[at + 6], out[at + 7]]));
            let shown = (
                out[at + 5],
                [out[at + 2], out[at + 3], out[at + 4]],
                [12, 16, 20].map(|c| f32::from_bits(word(at + c))),
            );
            assert_eq!(word(at + 8), 0, "rien ne se déchire ici");
            at += 24 + name;
            shown
        })
        .collect();
    assert_eq!(at, length);
    (level, regions)
}

/// Le plus grand déplacement que rend `axion_deform_field`, et le nombre de `f32` de la région.
fn field(ctx: u64, handle: Handle, region: u32) -> (usize, f32) {
    let mut length = 0;
    // SAFETY: capacité nulle, `length` est local.
    let code = unsafe {
        axion_deform_field(
            ctx,
            raw(handle),
            region,
            std::ptr::null_mut(),
            0,
            &raw mut length,
        )
    };
    assert_eq!(code, AXION_OK);
    let mut out = vec![0.0f32; length];
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code = unsafe {
        axion_deform_field(
            ctx,
            raw(handle),
            region,
            out.as_mut_ptr(),
            out.len(),
            &raw mut length,
        )
    };
    assert_eq!((code, length), (AXION_OK, out.len()));
    let largest = out
        .chunks_exact(3)
        .map(|d| (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt())
        .fold(0.0, f32::max);
    (out.len(), largest)
}

fn last_error(ctx: u64) -> String {
    let (mut out, mut length) = (vec![0u8; 512], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code = unsafe { axion_last_error(ctx, out.as_mut_ptr(), 512, &raw mut length) };
    assert_eq!(code, AXION_OK);
    out.truncate(length);
    String::from_utf8(out).expect("UTF-8")
}

#[test]
fn t1397_le_champ_traverse_la_frontiere() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_CLIENT, &raw mut ctx) };
    assert_eq!(code, AXION_OK);

    // La table et les régions du même flux, les régions d'abord : la table se lit la première.
    tick(
        ctx,
        &[
            (opcode::SET_DEFORM_REGIONS, regions(SERVED, 0, 0)),
            (opcode::SET_DEFORM_REGIONS, regions(REPLAYED, 1, 0)),
            (opcode::SET_DEFORM_REGIONS, regions(RESTORED, 0, 0)),
            (opcode::SET_PHYSICS_MATERIALS, materials()),
        ],
    );
    assert!(digest(ctx, SERVED).is_empty(), "intacte : pas d'empreinte");
    // T-1747 : intacte, la tôle se lit à zéro.
    let intact = read(ctx, SERVED).1;
    assert!(intact.iter().all(|r| r.0 == 0 && r.2 == [0.0; 3]));

    // Une région au matériau absent : refusée en le disant, le tick a eu lieu et l'assembly n'a pas de champ.
    tick(ctx, &[(opcode::SET_DEFORM_REGIONS, regions(UNKNOWN, 0, 9))]);
    assert!(last_error(ctx).contains("E-8010"), "{}", last_error(ctx));

    // Une commande trop longue, ou au drapeau inconnu, aussi.
    for bad in [
        [regions(UNKNOWN, 0, 0), vec![0; 8]].concat(),
        regions(UNKNOWN, 1 << 5, 0),
    ] {
        tick(ctx, &[(opcode::SET_DEFORM_REGIONS, bad)]);
        assert!(last_error(ctx).contains("illisible"), "{}", last_error(ctx));
        let mut length = 0;
        // SAFETY: capacité nulle, `length` est local.
        let code = unsafe {
            axion_deform_digest(ctx, raw(UNKNOWN), std::ptr::null_mut(), 0, &raw mut length)
        };
        assert_eq!(code, AXION_E_INVALID_HANDLE);
    }

    // Trois impacts appliqués, les mêmes rejoués en deux appels : le même champ.
    let impacts = [hit(1, 0), hit(2, 1), hit(3, 0)];
    let mut bytes = Vec::new();
    block(SERVED, &impacts, &mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, 3);
    let (code, pages) = deform(ctx, axion_deform_apply, 3);
    assert_eq!(code, AXION_OK);
    assert!(pages.contains(&(SERVED, 0)) && pages.contains(&(SERVED, 1)));
    assert!(pages.iter().all(|(handle, _)| *handle == SERVED));

    bytes.clear();
    block(REPLAYED, &impacts[..1], &mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, 1);
    assert_eq!(deform(ctx, axion_deform_replay, 1).0, AXION_OK);
    assert_ne!(digest(ctx, REPLAYED), digest(ctx, SERVED));
    bytes.clear();
    block(REPLAYED, &impacts[1..], &mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, 2);
    let (code, pages) = deform(ctx, axion_deform_replay, 2);
    assert_eq!(code, AXION_OK);
    assert!(pages.contains(&(REPLAYED, 1)));
    let reference = digest(ctx, SERVED);
    assert!(!reference.is_empty());
    assert_eq!(digest(ctx, REPLAYED), reference);

    // T-1747 : ce que la tôle montre, le même des deux côtés, et le même que son champ nœud par nœud.
    let (level, regions) = read(ctx, SERVED);
    assert!(level <= 4);
    assert_eq!(regions.len(), 2);
    for (rank, (flags, res, [mean, max, strain])) in (0u32..).zip(&regions) {
        // 4 GPa passent la rupture du métal : surchargée, la région a cédé sans se déchirer (R-1282, R-1283).
        assert_eq!(*flags, AXION_DEFORM_READ_RUPTURED);
        let nodes: usize = res.iter().map(|r| usize::from(*r)).product();
        let (floats, largest) = field(ctx, SERVED, rank);
        assert_eq!(floats, nodes * 3);
        assert_eq!(*max, largest);
        assert!(*max > 0.0 && *mean > 0.0 && mean < max && *strain > 0.0);
    }
    let mut length = 0;
    // SAFETY: capacité nulle, `length` est local.
    unsafe {
        let none = std::ptr::null_mut();
        assert_eq!(
            axion_deform_read(ctx, raw(UNKNOWN), none, 0, &raw mut length),
            AXION_E_INVALID_HANDLE
        );
        assert_eq!(
            axion_deform_field(
                ctx,
                raw(UNKNOWN),
                0,
                std::ptr::null_mut(),
                0,
                &raw mut length
            ),
            AXION_E_INVALID_HANDLE
        );
        for absent in [2, 70_000] {
            assert_eq!(
                axion_deform_field(
                    ctx,
                    raw(SERVED),
                    absent,
                    std::ptr::null_mut(),
                    0,
                    &raw mut length
                ),
                AXION_E_INVALID_BUFFER
            );
        }
    }

    // Un tableau trop court : la longueur, et rien d'écrit.
    let (mut short, mut length) = ([0xAAu8; 2], 0);
    // SAFETY: `short` a la capacité annoncée, `length` est local.
    let code =
        unsafe { axion_deform_digest(ctx, raw(SERVED), short.as_mut_ptr(), 2, &raw mut length) };
    assert_eq!((code, length), (AXION_OK, reference.len()));
    assert_eq!(short, [0xAA; 2]);

    // Un bloc pour une assembly sans région est refusé seul ; l'autre sert.
    bytes.clear();
    block(UNKNOWN, &impacts[..1], &mut bytes);
    block(SERVED, &[hit(4, 1)], &mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, 2);
    assert_eq!(deform(ctx, axion_deform_apply, 2).0, AXION_E_DEFORM_IMPACT);
    assert!(last_error(ctx).contains("6/1"), "{}", last_error(ctx));
    let served = digest(ctx, SERVED);
    assert_ne!(served, reference);
    // Un bloc qui annonce deux impacts et n'en porte qu'un est écarté entier.
    let mut lying = Vec::new();
    ax_net::impact::write_block(&[hit(9, 0)], &mut lying).expect("bloc");
    bytes.clear();
    DeformBlock {
        assembly: SERVED,
        impact_count: 2,
        bytes: &lying,
    }
    .write_le(&mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, 2);
    assert_eq!(deform(ctx, axion_deform_apply, 2).0, AXION_E_DEFORM_IMPACT);
    assert_eq!(digest(ctx, SERVED), served);
    // Plus d'impacts que le tampon n'en porte : la suite ne se lit pas.
    let mut count = 0;
    // SAFETY: `count` est local ; le pointeur nul est l'objet du second appel.
    unsafe {
        assert_eq!(
            axion_deform_apply(ctx, 50_000, &raw mut count),
            AXION_E_INVALID_BUFFER
        );
        assert_eq!(
            axion_deform_apply(ctx, 0, std::ptr::null_mut()),
            AXION_E_INVALID_BUFFER
        );
    }

    // L'instantané passe d'une assembly à une autre, sans rejeu (R-1721).
    let mut size = 0u32;
    // SAFETY: `size` est local.
    assert_eq!(
        unsafe { axion_deform_snapshot_write(ctx, raw(SERVED), &raw mut size) },
        AXION_OK
    );
    let mut blob = acquire(ctx, BufferKind::NetOut, 0).0[HEADER_BYTES..][..size as usize].to_vec();
    let restore = |handle: Handle, blob: &[u8]| {
        // SAFETY: `blob` est vivant pendant l'appel.
        unsafe { axion_deform_snapshot_apply(ctx, raw(handle), blob.as_ptr(), blob.len()) }
    };
    assert_eq!(restore(RESTORED, &blob), AXION_OK);
    assert_eq!(digest(ctx, RESTORED), served);
    assert_eq!(restore(UNKNOWN, &blob), AXION_E_INVALID_HANDLE);
    blob.truncate(blob.len() - 1);
    assert_eq!(restore(RESTORED, &blob), AXION_E_INVALID_BUFFER);
    assert_eq!(digest(ctx, RESTORED), served, "refusé, il ne change rien");

    // Réparer une part, puis toutes.
    let repair = |handle: Handle, part: u32, amount: f32| {
        // SAFETY: aucun pointeur.
        unsafe { axion_deform_repair(ctx, raw(handle), part, amount) }
    };
    assert_eq!(repair(RESTORED, 0, 1.0), AXION_OK);
    let partly = digest(ctx, RESTORED);
    assert!(!partly.is_empty() && partly != served);
    // T-1747 : la région redressée à plat n'est plus rompue, l'autre l'est encore.
    let straightened = read(ctx, RESTORED).1;
    assert_eq!(straightened[0].0, 0);
    assert_eq!(straightened[0].2, [0.0; 3]);
    assert_eq!(straightened[1].0, AXION_DEFORM_READ_RUPTURED);
    assert_eq!(repair(RESTORED, u32::MAX, 1.0), AXION_OK);
    assert!(digest(ctx, RESTORED).is_empty());
    assert_eq!(repair(RESTORED, u32::MAX, 0.0), AXION_E_INVALID_BUFFER);
    assert_eq!(repair(RESTORED, 70_000, 1.0), AXION_E_INVALID_BUFFER);
    assert_eq!(repair(UNKNOWN, 0, 1.0), AXION_E_INVALID_HANDLE);

    // Q-0 n'a plus rien à montrer, et le champ n'en sait rien ; revenir le montre de nouveau (R-1231).
    let drain = || while !deform(ctx, axion_deform_apply, 0).1.is_empty() {};
    drain();
    tick(ctx, &[(opcode::SET_DEFORM_LEVEL, words(SERVED, &[0]))]);
    drain();
    // Un niveau inconnu ne change rien.
    tick(ctx, &[(opcode::SET_DEFORM_LEVEL, words(SERVED, &[9]))]);
    let (_, pages) = deform(ctx, axion_deform_apply, 0);
    assert!(pages.iter().all(|(handle, _)| *handle != SERVED));
    assert_eq!(digest(ctx, SERVED), served);
    tick(
        ctx,
        &[
            (
                opcode::SET_DEFORM_LEVEL,
                words(SERVED, &[SetDeformLevel::SESSION]),
            ),
            (opcode::OBSERVE_DEFORM, words(SERVED, &[4.0f32.to_bits()])),
        ],
    );
    let (_, pages) = deform(ctx, axion_deform_apply, 0);
    assert!(pages.contains(&(SERVED, 0)));

    // `REMOVE_ASSEMBLY` rend le champ, et la fermeture ne fuit rien.
    tick(ctx, &[(opcode::REMOVE_ASSEMBLY, words(SERVED, &[]))]);
    let mut length = 0;
    // SAFETY: capacité nulle, `length` est local.
    let code =
        unsafe { axion_deform_digest(ctx, raw(SERVED), std::ptr::null_mut(), 0, &raw mut length) };
    assert_eq!(code, AXION_E_INVALID_HANDLE);

    // SAFETY: `ctx` est vivant jusqu'à l'arrêt.
    unsafe {
        assert_eq!(axion_sim_cancel(ctx), AXION_OK);
        for kind in [
            BufferKind::SimIn,
            BufferKind::SimOut,
            BufferKind::Events,
            BufferKind::DeformIn,
            BufferKind::DeformOut,
            BufferKind::NetOut,
        ] {
            let generation = acquire(ctx, kind, 0).1;
            axion_buffer_release(ctx, kind.as_u32(), generation);
        }
    }
    let balance = context::close(ctx).expect("fermeture");
    assert_eq!(balance.deform_bytes, 0);
}
