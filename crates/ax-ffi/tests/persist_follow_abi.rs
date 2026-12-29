//! T-1471 (avec le chantier 9) — ce que la tôle emporte survit à la sauvegarde (ADR-241, ADR-242) : une caisse dont le node suit sa tôle est frappée,
//! son champ écrit par `axion_deform_snapshot_write` puis relu **par nom** sur une autre assembly de la même definition, et
//! `axion_follow_read` rend à la seconde le décalage et la traînée de la première. Le suivi n'est pas sauvegardé : il se
//! recalcule du champ relu, qui est tout ce que la sauvegarde garde.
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
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::definition::{part_flags, Definition, DefinitionPart};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::follow::{follow_flags, FollowDesc};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, PhysicsMaterial};
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_deform_apply, axion_deform_snapshot_apply, axion_deform_snapshot_write,
    axion_follow_read, axion_init, axion_last_error, axion_sim_collect, axion_sim_submit,
    AxionBufferInfo, AxionCollectResult, AXION_OK, AXION_SECTION_NODE, AXION_SECTION_PHYS,
    AXION_SIDE_SERVER,
};
use common::{acquerir, creation, ecrire, relacher, Modele};
use core::fmt::Write as _;

const ASSET: u64 = 0x0A51_0000_0000_0242;
/// La definition dont le node « caisse » suit sa tôle.
const FOLLOWING: u64 = 0x0DEF_0000_0000_0242;
/// La même, sans section : rien n'y suit.
const PLAIN: u64 = 0x0DEF_0000_0000_0243;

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

/// Le `DEFN` de la caisse : une part déformable à son node, et, si `follow`, ce node qui suit sa tôle, à traînée de gain 2
/// plafonnée à 1.
fn defn(follow: bool) -> Vec<u8> {
    let mut model = Modele::seul(Vec::new(), BodyDesc::undeclared(1));
    model.names = vec!["caisse".to_owned()];
    model.parts = vec![DefinitionPart {
        root: 0,
        material: 0,
        flags: part_flags::DEFORMABLE,
    }];
    let mut definition = Definition::read_le(&model.defn()).expect("DEFN lisible");
    definition.follow = follow.then(|| FollowDesc {
        flags: follow_flags::WHEELS | follow_flags::DRAG,
        drag_gain: 2.0,
        drag_max: 1.0,
        nodes: vec![0],
    });
    let mut bytes = Vec::new();
    definition.write_le(&mut bytes);
    bytes
}

/// Charge la caisse et inscrit ses deux definitions.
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
    for (hash, follow) in [(FOLLOWING, true), (PLAIN, false)] {
        let bytes = defn(follow);
        let input = ecrire(ctx, &bytes);
        let mut size = u64::MAX;
        let code = unsafe {
            axion_definition_compile(ctx, hash, asset, bytes.len() as u64, &raw mut size)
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
    }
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

fn create(index: u32, definition: u64) -> (Handle, (u32, Vec<u8>)) {
    let handle = Handle::new(index, 1);
    let spawn = WorldTransform {
        position: [f64::from(index) * 10.0, 100.0, 0.0],
        rotation: [0.0, 0.0, 0.0, 1.0],
    };
    let payload = creation(handle, 0, spawn, definition, 0, None);
    (handle, (opcode::CREATE_ASSEMBLY, payload))
}

fn last_error(ctx: u64) -> String {
    let (mut out, mut length) = (vec![0u8; 512], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    unsafe { axion_last_error(ctx, out.as_mut_ptr(), 512, &raw mut length) };
    out.truncate(length.min(512));
    String::from_utf8_lossy(&out).into_owned()
}

/// Un choc franc et large sur le dessus de la caisse : il enfonce la tôle jusqu'à la limite de sa région, au centre comme ailleurs.
fn strike(ctx: u64, handle: Handle) {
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
        deform_energy: compact(5.0e6),
        stress: compact(4.0e9),
        indenter_radius: compact(0.3),
        contact_area: compact(0.28),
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
    assert_eq!(
        unsafe { axion_deform_apply(ctx, 1, &raw mut pages) },
        AXION_OK
    );
}

/// Ce que `axion_follow_read` rend d'une assembly : sa version, le décalage du premier node, la traînée, le nombre de ruptures et
/// la longueur du bloc.
fn follow(ctx: u64, handle: Handle, since: u32) -> Result<(u32, [f32; 3], f32, u16, usize), i32> {
    let mut bytes = [0u8; 4096];
    let mut length = 0usize;
    // SAFETY: `bytes` et `length` sont des variables locales.
    let code = unsafe {
        axion_follow_read(
            ctx,
            raw(handle),
            since,
            bytes.as_mut_ptr(),
            bytes.len(),
            &raw mut length,
        )
    };
    if code != AXION_OK {
        return Err(code);
    }
    let word = |at: usize| <[u8; 4]>::try_from(&bytes[at..at + 4]).expect("mot");
    let version = u32::from_le_bytes(word(0));
    let ruptures = u16::from_le_bytes([bytes[6], bytes[7]]);
    let drag = f32::from_le_bytes(word(8));
    let offset = if length >= 32 {
        [
            f32::from_le_bytes(word(20)),
            f32::from_le_bytes(word(24)),
            f32::from_le_bytes(word(28)),
        ]
    } else {
        [f32::NAN; 3]
    };
    Ok((version, offset, drag, ruptures, length))
}

/// Ce que `axion_deform_snapshot_write` rend pour `handle`.
fn ecrire_sauvegarde(ctx: u64, handle: Handle) -> Vec<u8> {
    let mut size = 0u32;
    // SAFETY: `size` est une variable locale.
    assert_eq!(
        unsafe { axion_deform_snapshot_write(ctx, raw(handle), &raw mut size) },
        AXION_OK
    );
    let out = acquerir(ctx, BufferKind::NetOut, 0);
    // SAFETY: le tampon est acquis, et la vue meurt avant qu'il ne soit rendu.
    let view =
        unsafe { std::slice::from_raw_parts(out.ptr, usize::try_from(out.capacity).unwrap()) };
    let blob = view[HEADER_BYTES..HEADER_BYTES + size as usize].to_vec();
    relacher(ctx, out);
    blob
}

#[test]
fn t1471_un_vehicule_qui_suit_la_tole_se_relit_par_nom_et_suit_encore() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);
    let (source, a) = create(1, FOLLOWING);
    let (reborn, b) = create(2, FOLLOWING);
    tick(ctx, &[materials(2.5e8), a, b]);

    strike(ctx, source);
    tick(ctx, &[]);
    let (_, offset, drag, _, length) = follow(ctx, source, 0).expect("elle suit");
    assert!(
        offset[1] < -0.001 && drag > 1.0,
        "la tôle a bougé : {offset:?} {drag}"
    );
    // La jumelle intacte ne suit rien de plus que le repos.
    assert_eq!(follow(ctx, reborn, 0).expect("elle suit").1, [0.0; 3]);

    // La sauvegarde : l'instantané du natif, à la portée « relu par nom », sans rien du suivi.
    let mut blob = ecrire_sauvegarde(ctx, source);
    assert_eq!(blob[1], 0, "le natif écrit la portée entière");
    blob[1] = 2;
    // SAFETY: `blob` vit pendant l'appel.
    let code = unsafe { axion_deform_snapshot_apply(ctx, raw(reborn), blob.as_ptr(), blob.len()) };
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
    tick(ctx, &[]);

    // Relue, elle suit la tôle comme l'autre : le même décalage, la même traînée, au bit près.
    let (_, offset_again, drag_again, ruptures_again, length_again) =
        follow(ctx, reborn, 0).expect("elle suit");
    assert_eq!(offset_again, offset, "le même décalage");
    assert_eq!(drag_again, drag, "la même traînée");
    // Une rupture est un événement du natif (R-1282), pas un état du champ : la sauvegarde ne la rejoue pas, la relue n'en a
    // aucune tant qu'un nouveau choc n'en signale pas une. Limite dite par ADR-241, pas un oubli de ce test.
    assert_eq!(ruptures_again, 0, "aucune rupture rejouée");
    assert!(
        length > length_again,
        "la source en garde une, la relue non"
    );
}
