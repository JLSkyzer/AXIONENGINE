//! T-1416 — la collision déformée par la vraie frontière (ADR-238) : une definition compilée dont une part se déforme, une
//! assembly fixe née d'elle, un choc par `DEFORM_IN`, et le balayage d'une boîte qui descend dans le creux de **cette** assembly.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

use ax_asset::a3d::{encode_colliders, encode_nodes, A3dWriter, SectionTag};
use ax_asset::compile::COMPILER_VERSION;
use ax_det::{ImpactCodes, QuantizedImpact};
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader, CreateAssembly, RefitColliders};
use ax_model::dm::definition::{
    part_flags, reference_category, Definition, DefinitionHeader, DefinitionPart, DefinitionRef,
};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::DeformRegionDesc;
use ax_model::dm::physics::{BodyDesc, ColliderDesc, ColliderShape, PhysicsMaterial};
use ax_model::dm::scene::{name_hash, NodeDesc, NONE_U16, NONE_U32, NO_PARENT};
use axion_native::abi::{
    axion_asset_load, axion_buffer_acquire, axion_buffer_release, axion_collide_box_assembly,
    axion_collide_box_definition, axion_definition_compile, axion_deform_apply, axion_init,
    axion_sim_collect, axion_sim_submit, AxionBufferInfo, AxionCollectResult, AXION_COLLIDE_OUTPUT,
    AXION_COLLIDE_SWEEP, AXION_E_INVALID_BUFFER, AXION_E_INVALID_HANDLE, AXION_OK,
    AXION_SECTION_ANIM, AXION_SECTION_NODE, AXION_SECTION_PHYS, AXION_SECTION_SKEL,
    AXION_SIDE_SERVER,
};

const RAIL: u64 = 0x5237;
const BENT: Handle = Handle::new(3, 1);
const STRAIGHT: Handle = Handle::new(4, 1);

fn acquire(ctx: u64, kind: BufferKind, capacity: usize) -> (&'static mut [u8], AxionBufferInfo) {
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
    (view, info)
}

fn put(ctx: u64, kind: BufferKind, bytes: &[u8], count: usize) {
    let (view, info) = acquire(ctx, kind, bytes.len());
    BufferHeader {
        kind,
        generation: info.generation,
        schema_version: 1,
        payload_len: bytes.len() as u64,
        element_count: count as u32,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(bytes);
}

/// Soumet des commandes, joue un tick et rend les colliders refaits.
fn tick(ctx: u64, commands: &[(u32, Vec<u8>)]) -> u32 {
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
    result.refit_count
}

/// Une lisse de 2 × 0,2 × 1,6 posée à 1 bloc de haut, sous une racine sans forme.
fn asset() -> Vec<u8> {
    let node = |name: &str, parent, y, collider| NodeDesc {
        name_hash: name_hash(name),
        parent,
        local: Transform {
            translation: [0.0, y, 0.0],
            ..Transform::identity()
        },
        flags: 0,
        mesh: NONE_U32,
        collider,
        bone: NONE_U32,
        part: NONE_U16,
        region: NONE_U16,
        lod_mask: u8::MAX,
        state: 0,
        mesh_count: 0,
    };
    let nodes = [
        node("base", NO_PARENT, 0.0, NONE_U32),
        node("lisse", 0, 1.0, 0),
    ];
    let names = ["base".to_owned(), "lisse".to_owned()];
    let collider = ColliderDesc {
        shape: ColliderShape::Box {
            half_extents: [1.0, 0.1, 0.8],
        },
        local: Transform::identity(),
        material: NONE_U16,
        _pad: 0,
        group: u32::MAX,
        mask: u32::MAX,
        flags: 0,
        density: 1000.0,
        damage_zone: NONE_U16,
        part: NONE_U16,
        region: NONE_U16,
        _pad2: 0,
        hull_points_offset: 0,
        hull_points_count: 0,
    };
    let mut writer = A3dWriter::new(RAIL, 0, COMPILER_VERSION);
    for (tag, bytes) in [
        (
            SectionTag::NODE,
            encode_nodes(&nodes, &names).expect("NODE"),
        ),
        (
            SectionTag::PHYS,
            encode_colliders(&[collider], &[], &[]).expect("PHYS"),
        ),
    ] {
        writer.section(tag, &bytes).expect("section");
    }
    writer.finish().expect("conteneur")
}

/// Un corps fixe, dont la part « lisse » se déforme.
fn definition() -> Vec<u8> {
    let mut bytes = Vec::new();
    Definition {
        header: DefinitionHeader {
            flags: 0,
            group: 0b10,
            mask: u32::MAX,
            assembly_mass: 0.0,
            ref_count: 0,
            body_count: 0,
            joint_count: 0,
            jam_points: 0,
            part_count: 0,
            coupling_count: 0,
            physics: BodyDesc::undeclared(0),
            implicit: BodyDesc::undeclared(2),
        },
        refs: vec![DefinitionRef {
            name_hash: name_hash("lisse"),
            category: reference_category::NODE,
        }],
        bodies: Vec::new(),
        joints: Vec::new(),
        jam_points: Vec::new(),
        couplings: Vec::new(),
        parts: vec![DefinitionPart {
            root: 0,
            material: 0,
            flags: part_flags::DEFORMABLE,
        }],
        vehicle: None,
        tracks: None,
        moving_surfaces: None,
        damage: None,
        follow: None,
        joint_drives: None,
        variants: None,
    }
    .write_le(&mut bytes);
    bytes
}

fn materials() -> Vec<u8> {
    let sheet = PhysicsMaterial {
        yield_strength: 2.5e8,
        hardness_pressure: 3.0e6,
        plasticity: 0.8,
        damping: 0.1,
        fracture_strength: 4.0e8,
        deformation_resistance: 1.0,
        spread_factor: 1.0,
        thickness_spread: 1.0,
        ..PhysicsMaterial::read_le(&[0; PhysicsMaterial::BYTES]).expect("matériau")
    };
    let mut payload = [1u32.to_le_bytes(), 0u32.to_le_bytes()].concat();
    sheet.write_le(&mut payload);
    payload
}

fn words(handle: Handle, rest: &[u32]) -> Vec<u8> {
    [handle.index, handle.generation]
        .iter()
        .chain(rest)
        .flat_map(|word| word.to_le_bytes())
        .collect()
}

/// La région de la lisse, dans le repère de sa part : celui du node « lisse ».
fn region(handle: Handle) -> Vec<u8> {
    let nodes = 11 * 2 * 9u32;
    let anchors = (nodes as usize).div_ceil(8);
    let mut payload = words(handle, &[1, 0, anchors as u32, 0]);
    DeformRegionDesc {
        name_hash: 1,
        root_node: 1,
        part: 0,
        res: [11, 2, 9],
        flags: 0,
        obb_center: [0.0; 3],
        obb_half: [1.0, 0.1, 0.8],
        obb_rot: [0.0, 0.0, 0.0, 1.0],
        thickness: 0.002,
        max_disp: 0.3,
        anchor_mask_offset: 0,
        node_count: nodes,
        hull_binding_offset: 0,
        hull_binding_count: 0,
        material: 0,
        _pad: 0,
    }
    .write_le(&mut payload);
    payload.resize(payload.len() + anchors, 0);
    payload
}

fn create(handle: Handle, x: f64) -> Vec<u8> {
    let mut payload = Vec::new();
    CreateAssembly {
        handle,
        dimension: 0,
        spawn: WorldTransform {
            position: [x, 64.0, 0.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        },
        definition: RAIL,
        flags: 0,
        _pad: [0; 7],
    }
    .write_le(&mut payload);
    payload
}

/// La hauteur où un joueur se pose, tombant de 3 blocs au-dessus de la base de l'assembly posée en `x` ; le code sinon.
fn landing(ctx: u64, assembly: Option<Handle>, definition: u64, x: f64) -> Result<f64, i32> {
    let pose = [x, 64.0, 0.0, 0.0, 0.0, 0.0, 1.0];
    let input = [x - 0.05, 67.0, -0.05, x + 0.05, 68.8, 0.05, 0.0, -3.0, 0.0];
    let mut out = [f64::NAN; AXION_COLLIDE_OUTPUT];
    // SAFETY: une pose, neuf valeurs, la réponse : des tableaux locaux.
    let code = unsafe {
        match assembly {
            Some(handle) => axion_collide_box_assembly(
                ctx,
                u64::from(handle.index) | u64::from(handle.generation) << 32,
                definition,
                AXION_COLLIDE_SWEEP,
                pose.as_ptr(),
                1,
                input.as_ptr(),
                out.as_mut_ptr(),
            ),
            None => axion_collide_box_definition(
                ctx,
                definition,
                AXION_COLLIDE_SWEEP,
                pose.as_ptr(),
                1,
                input.as_ptr(),
                out.as_mut_ptr(),
            ),
        }
    };
    if code != AXION_OK {
        return Err(code);
    }
    assert_eq!(out[0], 1.0, "touché : {out:?}");
    Ok(67.0 - 3.0 * out[2])
}

fn strike(ctx: u64, handle: Handle) {
    let compact = |v: f32| v.to_bits() >> 8;
    let impact = QuantizedImpact::from_codes(ImpactCodes {
        seq: 1,
        region: 0,
        flags: 0,
        author: 0,
        point: [0, 102, 0],
        normal: [0, 32_767],
        shear: 0,
        tangent: [0, 0],
        deform_energy: compact(60_000.0),
        stress: compact(4.0e9),
        indenter_radius: compact(0.15),
        contact_area: compact(0.4),
    })
    .expect("impact admis");
    let mut bytes = Vec::new();
    ax_net::impact::write_block(&[impact], &mut bytes).expect("bloc");
    let mut block = Vec::new();
    DeformBlock {
        assembly: handle,
        impact_count: 1,
        bytes: &bytes,
    }
    .write_le(&mut block);
    put(ctx, BufferKind::DeformIn, &block, 1);
    let mut count = 0;
    // SAFETY: `count` est une variable locale.
    assert_eq!(
        unsafe { axion_deform_apply(ctx, 1, &raw mut count) },
        AXION_OK
    );
}

#[test]
fn t1416_le_balayage_descend_dans_le_creux_de_cette_assembly() {
    let mut ctx = 0u64;
    let mut asset_handle = Handle::ABSENT;
    // SAFETY: configuration absente, sorties locales, tampons écrits avant chaque appel.
    unsafe {
        assert_eq!(
            axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx),
            AXION_OK
        );
        let bytes = asset();
        let (view, info) = acquire(ctx, BufferKind::AssetIn, bytes.len());
        view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(&bytes);
        let mask =
            AXION_SECTION_NODE | AXION_SECTION_PHYS | AXION_SECTION_ANIM | AXION_SECTION_SKEL;
        assert_eq!(
            axion_asset_load(ctx, RAIL, mask, &raw mut asset_handle),
            AXION_OK
        );
        assert_eq!(
            axion_buffer_release(ctx, info.kind, info.generation),
            AXION_OK
        );
        let bytes = definition();
        let (view, info) = acquire(ctx, BufferKind::AssetIn, bytes.len());
        view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(&bytes);
        let mut size = 0;
        assert_eq!(
            axion_definition_compile(ctx, RAIL, asset_handle, bytes.len() as u64, &raw mut size),
            AXION_OK
        );
        assert_eq!(
            axion_buffer_release(ctx, info.kind, info.generation),
            AXION_OK
        );
    }
    let refits = tick(
        ctx,
        &[
            (opcode::SET_PHYSICS_MATERIALS, materials()),
            (opcode::CREATE_ASSEMBLY, create(BENT, 0.0)),
            (opcode::CREATE_ASSEMBLY, create(STRAIGHT, 10.0)),
            (opcode::SET_DEFORM_REGIONS, region(BENT)),
            (opcode::SET_DEFORM_REGIONS, region(STRAIGHT)),
        ],
    );
    assert_eq!(refits, 0, "intactes");
    let near = |a: Result<f64, i32>, b: f64| (a.expect("balayage") - b).abs() < 1.0e-3;
    assert!(near(landing(ctx, Some(BENT), RAIL, 0.0), 65.1));

    strike(ctx, BENT);
    let refits = tick(ctx, &[]);
    assert_eq!(refits, 1);
    let hollow = landing(ctx, Some(BENT), RAIL, 0.0).expect("balayage");
    assert!(hollow < 65.0, "dans le creux : {hollow}");
    assert!(
        near(landing(ctx, Some(STRAIGHT), RAIL, 10.0), 65.1),
        "l'autre"
    );
    assert!(near(landing(ctx, None, RAIL, 0.0), 65.1), "la definition");
    let stale = Handle::new(BENT.index, 2);
    assert!(near(landing(ctx, Some(stale), RAIL, 0.0), 65.1), "inconnue");
    assert_eq!(
        landing(ctx, Some(STRAIGHT), 99, 10.0),
        Err(AXION_E_INVALID_HANDLE)
    );
    // SAFETY: des pointeurs nuls, que l'appel refuse avant de les lire.
    let code = unsafe {
        axion_collide_box_assembly(
            ctx,
            3 | 1 << 32,
            RAIL,
            AXION_COLLIDE_SWEEP,
            std::ptr::null(),
            1,
            std::ptr::null(),
            std::ptr::null_mut(),
        )
    };
    assert_eq!(code, AXION_E_INVALID_BUFFER);

    // Une demande tronquée ne tue pas la session ; une demande juste ne refait pas ce qui est à jour.
    let ask = |payload: Vec<u8>| tick(ctx, &[(opcode::REFIT_COLLIDERS, payload)]);
    assert_eq!(ask(words(BENT, &[])), 0);
    assert_eq!(ask(words(BENT, &[u32::from(RefitColliders::ALL)])), 0);

    // Retirée, elle oublie sa forme ; le même handle renaît droit.
    let gone = (opcode::REMOVE_ASSEMBLY, words(BENT, &[]));
    tick(ctx, &[gone]);
    assert!(near(landing(ctx, Some(BENT), RAIL, 0.0), 65.1), "oubliée");
}
