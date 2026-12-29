//! T-1548 — une assembly naît avec les régions que le compilateur a écrites (ADR-245 D6) : la source compilée, l'asset chargé avec
//! `NODE | PHYS` comme au serveur, la definition compilée, puis `CREATE_ASSEMBLY` et des impacts, à travers la vraie frontière.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

mod common;

use ax_asset::collider::ColliderMode;
use ax_asset::compile::{compile, CompileOptions};
use ax_asset::import::{ImportLimits, SourceFormat};
use ax_asset::options::AssetOptions;
use ax_det::{ImpactCodes, QuantizedImpact};
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{create_assembly_flags, opcode, CommandStreamHeader, RefitColliders};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, PhysicsMaterial};
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_deform_apply, axion_deform_digest, axion_deform_replay, axion_init, axion_last_error,
    axion_sim_collect, axion_sim_submit, AxionBufferInfo, AxionCollectResult,
    AXION_E_INVALID_HANDLE, AXION_OK, AXION_SECTION_NODE, AXION_SECTION_PHYS, AXION_SIDE_SERVER,
};
use common::{creation, ecrire, relacher, Modele};
use core::fmt::Write as _;

const ASSET: u64 = 0x0A51_0000_0000_0245;
const DEFINITION: u64 = 0x0DEF_0000_0000_0245;

fn raw(handle: Handle) -> u64 {
    u64::from(handle.index) | u64::from(handle.generation) << 32
}

/// Une caisse de 1,2 × 0,6 × 1,2 m.
fn caisse() -> Vec<u8> {
    let mut obj = String::from("o caisse\n");
    for corner in 0..8 {
        let sign = |bit: u32| if corner >> bit & 1 == 1 { 1.0f32 } else { -1.0 };
        writeln!(
            obj,
            "v {} {} {}",
            0.6 * sign(0),
            0.3 * sign(1),
            0.6 * sign(2)
        )
        .unwrap();
    }
    for [a, b, c, d] in [
        [1, 3, 4, 2],
        [5, 6, 8, 7],
        [1, 2, 6, 5],
        [3, 7, 8, 4],
        [1, 5, 7, 3],
        [2, 4, 8, 6],
    ] {
        writeln!(obj, "f {a} {b} {c}\nf {a} {c} {d}").unwrap();
    }
    let options = CompileOptions {
        asset_id: ASSET,
        source_hash: 1,
        limits: ImportLimits::new(1 << 24),
        dynamic_body: true,
        authored: AssetOptions::with_collider_mode(ColliderMode::AutoBox),
    };
    compile(obj.as_bytes(), SourceFormat::Obj, &options, |_| None)
        .expect("compilation")
        .bytes
}

/// Charge la caisse et inscrit sa definition, sans rien demander de la déformation.
fn inscrire(ctx: u64) {
    let input = ecrire(ctx, &caisse());
    let mut asset = Handle::ABSENT;
    let code = unsafe {
        axion_asset_load(
            ctx,
            ASSET,
            AXION_SECTION_NODE | AXION_SECTION_PHYS,
            &raw mut asset,
        )
    };
    relacher(ctx, input);
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
    let defn = Modele::seul(Vec::new(), BodyDesc::undeclared(1)).defn();
    let input = ecrire(ctx, &defn);
    let mut size = u64::MAX;
    let code = unsafe {
        axion_definition_compile(ctx, DEFINITION, asset, defn.len() as u64, &raw mut size)
    };
    relacher(ctx, input);
    let output = common::acquerir(ctx, BufferKind::AssetOut, 0);
    // SAFETY: le tampon est acquis, et la vue meurt avant qu'il ne soit rendu.
    let view = unsafe {
        std::slice::from_raw_parts(output.ptr, usize::try_from(output.capacity).unwrap())
    };
    let answer = &view[HEADER_BYTES..HEADER_BYTES + usize::try_from(size).unwrap()];
    assert_eq!(code, AXION_OK, "{}", String::from_utf8_lossy(answer));
    relacher(ctx, output);
    assert_eq!(unsafe { axion_asset_unload(ctx, asset) }, AXION_OK);
}

fn put(ctx: u64, kind: BufferKind, bytes: &[u8], count: usize) {
    let mut info = AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    };
    // SAFETY: `info` est local ; le tampon vit autant que la session, et la vue meurt avec cette fonction.
    let view = unsafe {
        let code = axion_buffer_acquire(ctx, kind.as_u32(), bytes.len() as u64, &raw mut info);
        assert_eq!(code, AXION_OK, "{kind:?}");
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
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

/// Joue un tick ; rend les colliders refaits.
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

fn materials(yield_strength: f32) -> (u32, Vec<u8>) {
    let steel = PhysicsMaterial {
        yield_strength,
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
    (opcode::SET_PHYSICS_MATERIALS, payload)
}

fn create(index: u32, flags: u8) -> (Handle, (u32, Vec<u8>)) {
    let handle = Handle::new(index, 1);
    let spawn = WorldTransform {
        position: [f64::from(index) * 10.0, 100.0, 0.0],
        rotation: [0.0, 0.0, 0.0, 1.0],
    };
    let payload = creation(handle, 0, spawn, DEFINITION, flags, None);
    (handle, (opcode::CREATE_ASSEMBLY, payload))
}

fn digest(ctx: u64, handle: Handle) -> Result<Vec<u8>, i32> {
    let (mut out, mut length) = (vec![0u8; 256], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code =
        unsafe { axion_deform_digest(ctx, raw(handle), out.as_mut_ptr(), 256, &raw mut length) };
    out.truncate(length);
    if code == AXION_OK {
        Ok(out)
    } else {
        Err(code)
    }
}

fn last_error(ctx: u64) -> String {
    let (mut out, mut length) = (vec![0u8; 512], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    unsafe { axion_last_error(ctx, out.as_mut_ptr(), 512, &raw mut length) };
    out.truncate(length.min(512));
    String::from_utf8_lossy(&out).into_owned()
}

type Deform = unsafe extern "C" fn(u64, u32, *mut u32) -> i32;

/// Un choc sur le dessus de la caisse, par `call`.
fn strike(ctx: u64, call: Deform, handle: Handle) {
    let compact = |v: f32| v.to_bits() >> 8;
    let impact = QuantizedImpact::from_codes(ImpactCodes {
        seq: 1,
        region: 0,
        flags: 0,
        author: 0,
        point: [0, 307, 0],
        normal: [0, 32_767],
        shear: 0,
        tangent: [0, 0],
        deform_energy: compact(300_000.0),
        stress: compact(4.0e9),
        indenter_radius: compact(0.05),
        contact_area: compact(0.05),
    })
    .expect("impact admis");
    let mut inner = Vec::new();
    ax_net::impact::write_block(&[impact], &mut inner).expect("bloc");
    let mut bytes = Vec::new();
    DeformBlock {
        assembly: handle,
        impact_count: 1,
        bytes: &inner,
    }
    .write_le(&mut bytes);
    put(ctx, BufferKind::DeformIn, &bytes, 1);
    let mut pages = 0;
    // SAFETY: `pages` est une variable locale.
    assert_eq!(unsafe { call(ctx, 1, &raw mut pages) }, AXION_OK);
}

#[test]
fn t1548_une_assembly_nait_avec_les_regions_de_son_asset() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);

    // Sans table de matériaux, l'assembly existe mais n'a pas de champ, et c'est dit.
    let (bare, command) = create(1, 0);
    tick(ctx, &[command]);
    assert!(last_error(ctx).contains("E-8010"), "{}", last_error(ctx));
    assert_eq!(digest(ctx, bare), Err(AXION_E_INVALID_HANDLE));

    // La table du même flux se lit avant la création, où qu'elle soit.
    let (first, a) = create(2, 0);
    let (second, b) = create(3, 0);
    tick(ctx, &[a, b, materials(2.5e8)]);
    assert_eq!(digest(ctx, first), Ok(Vec::new()), "un champ, intact");
    strike(ctx, axion_deform_apply, first);
    let marked = digest(ctx, first).expect("champ");
    assert!(!marked.is_empty());
    assert_eq!(digest(ctx, second), Ok(Vec::new()));
    strike(ctx, axion_deform_apply, second);
    assert_eq!(digest(ctx, second).expect("champ"), marked);

    // Un proxy n'avance qu'au rejeu : l'horloge de la simulation ne le touche pas.
    let (proxy, command) = create(4, create_assembly_flags::KINEMATIC);
    tick(ctx, &[command]);
    strike(ctx, axion_deform_apply, proxy);
    assert_eq!(digest(ctx, proxy), Ok(Vec::new()));
    strike(ctx, axion_deform_replay, proxy);
    assert_eq!(digest(ctx, proxy).expect("champ"), marked);

    // Une autre table : les assemblies d'avant gardent leur acier, les suivantes prennent le neuf, plus dur.
    let (hard, command) = create(5, 0);
    tick(ctx, &[materials(3.9e9), command]);
    strike(ctx, axion_deform_apply, hard);
    assert_ne!(digest(ctx, hard).expect("champ"), marked);
    assert_eq!(digest(ctx, first).expect("champ"), marked);

    // T-1416 — la collision suit les régions de l'asset, sans que la definition n'en dise rien (ADR-238 D8).
    let mut refit = [first.index.to_le_bytes(), first.generation.to_le_bytes()].concat();
    refit.extend_from_slice(&u32::from(RefitColliders::ALL).to_le_bytes());
    assert_eq!(tick(ctx, &[(opcode::REFIT_COLLIDERS, refit)]), 1);
}
