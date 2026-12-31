//! T-1726 — les overlays `deform_lattice`, `deform_heat` et `strain` à travers la vraie frontière (ADR-249) : des champs sans
//! corps, comme en tient un client d'un serveur distant, tracés en repère de part, sous le budget de l'appel.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

use ax_det::{ImpactCodes, QuantizedImpact};
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::debug::{
    debug_flags, debug_frame, deform_flags, overlay, DebugRange, DEBUG_HEADER_BYTES,
};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::DeformRegionDesc;
use ax_model::dm::physics::PhysicsMaterial;
use axion_native::abi::{
    axion_buffer_acquire, axion_buffer_release, axion_debug_fill, axion_deform_apply, axion_init,
    axion_sim_collect, axion_sim_submit, AxionBufferInfo, AxionCollectResult, AXION_OK,
    AXION_OVERLAY_DEFORM_HEAT, AXION_OVERLAY_DEFORM_LATTICE, AXION_OVERLAY_STRAIN,
    AXION_SIDE_CLIENT,
};

const HELD: Handle = Handle {
    index: 3,
    generation: 1,
};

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

/// Ce qu'un appel a déposé dans `DEBUG` : les drapeaux, les plages omises et les plages.
fn fill(ctx: u64, mask: u64, max_segments: u32) -> (u32, u32, Vec<DebugRange>) {
    let mut size = 0u64;
    // SAFETY: `size` est une variable locale.
    let code =
        unsafe { axion_debug_fill(ctx, mask, 99, 0.0, 0.0, 0.0, max_segments, &raw mut size) };
    assert_eq!(code, AXION_OK);
    let (view, generation) = acquire(ctx, BufferKind::Debug, 0);
    let payload = &view[HEADER_BYTES..HEADER_BYTES + usize::try_from(size).unwrap()];
    let u32_at = |at: usize| u32::from_le_bytes(payload[at..at + 4].try_into().unwrap());
    let ranges = (0..u32_at(0) as usize)
        .map(|i| {
            let at = DEBUG_HEADER_BYTES + i * DebugRange::BYTES;
            DebugRange::read_le(payload[at..at + DebugRange::BYTES].try_into().unwrap())
        })
        .collect();
    let out = (u32_at(8), u32_at(12), ranges);
    // SAFETY: la vue n'est plus lue.
    assert_eq!(
        unsafe { axion_buffer_release(ctx, BufferKind::Debug.as_u32(), generation) },
        AXION_OK
    );
    out
}

fn region_of(range: &DebugRange) -> u32 {
    (range.flags & deform_flags::REGION_MASK) >> deform_flags::REGION_SHIFT
}

#[test]
fn t1726_les_champs_sans_corps_se_tracent_en_repere_de_part() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_CLIENT, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    tick(
        ctx,
        &[
            (opcode::SET_DEFORM_REGIONS, regions(HELD, 0, 0)),
            (opcode::SET_PHYSICS_MATERIALS, materials()),
        ],
    );
    let mask = AXION_OVERLAY_DEFORM_LATTICE | AXION_OVERLAY_DEFORM_HEAT | AXION_OVERLAY_STRAIN;

    // À plat : par région, la grille du lattice, les ancrages de la seconde, et un seul niveau 0 de chaleur et d'allongement.
    let (flags, omitted, ranges) = fill(ctx, mask, u32::MAX);
    assert_eq!((flags, omitted), (0, 0));
    assert!(ranges
        .iter()
        .all(|r| r.handle == HELD && r.frame == debug_frame::PART));
    let of = |bit: u64, region: u32| {
        ranges
            .iter()
            .filter(|r| r.overlay == overlay::rank(bit) && region_of(r) == region)
            .map(|r| (r.flags & !deform_flags::REGION_MASK, r.segment_count))
            .collect::<Vec<_>>()
    };
    let edges = 7 * 4 * 8 + 8 * 3 * 8 + 8 * 4 * 7;
    assert_eq!(of(AXION_OVERLAY_DEFORM_LATTICE, 0), [(0, edges)]);
    assert_eq!(
        of(AXION_OVERLAY_DEFORM_LATTICE, 1),
        [(deform_flags::ANCHORED, 8 * 3), (0, edges)]
    );
    for region in [0, 1] {
        assert_eq!(of(AXION_OVERLAY_DEFORM_HEAT, region), [(0, edges)]);
        assert_eq!(of(AXION_OVERLAY_STRAIN, region), [(0, edges)]);
    }

    // Un choc sur la région 0 : ses nœuds chauffent, la région 1 reste froide.
    let mut bytes = Vec::new();
    block(HELD, &[hit(1, 0)], &mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, 1);
    let mut pages = 0;
    // SAFETY: `pages` est local.
    assert_eq!(
        unsafe { axion_deform_apply(ctx, 1, &raw mut pages) },
        AXION_OK
    );
    let (_, _, ranges) = fill(ctx, AXION_OVERLAY_DEFORM_HEAT, u32::MAX);
    assert!(ranges
        .iter()
        .all(|r| r.overlay == overlay::rank(AXION_OVERLAY_DEFORM_HEAT)));
    assert!(ranges
        .iter()
        .any(|r| region_of(r) == 0 && r.flags & deform_flags::LEVEL_MASK > 0));
    assert!(ranges
        .iter()
        .all(|r| region_of(r) == 0 || r.flags & deform_flags::LEVEL_MASK == 0));

    // Un budget trop court : aucune plage coupée, les omises comptées.
    let (flags, omitted, kept) = fill(ctx, mask, 500);
    assert_eq!(flags, debug_flags::TRUNCATED);
    assert!(omitted > 0);
    assert!(kept.iter().map(|r| r.segment_count).sum::<u32>() <= 500);
}
