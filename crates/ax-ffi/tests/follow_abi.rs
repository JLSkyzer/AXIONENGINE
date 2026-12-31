//! T-1493 — ce que la tôle emporte, par la vraie frontière (CAP-124, ADR-242) : une caisse compilée dont le node suit sa tôle
//! (section `FOLLOW` du `DEFN` 16), un choc par `DEFORM_IN`, et `axion_follow_read` qui rend le décalage du node et la traînée,
//! puis seulement l'en-tête tant que rien ne change.
//!
//! T-1720 — chez un client qui tient le champ d'un engin pour le serveur qui le raconte (ADR-240), avec ou sans corps dans son
//! monde, la même lecture rend la même chose : le siège, la vue et le repère du véhicule d'un autre joueur suivent sa tôle.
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
use ax_model::dm::commands::{deform_regions_flags, opcode, CommandStreamHeader};
use ax_model::dm::definition::{part_flags, Definition, DefinitionPart};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::follow::{follow_flags, FollowDesc};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, PhysicsMaterial};
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_deform_apply, axion_deform_replay, axion_deform_snapshot_apply,
    axion_deform_snapshot_write, axion_follow_read, axion_init, axion_last_error,
    axion_sim_collect, axion_sim_submit, AxionBufferInfo, AxionCollectResult,
    AXION_E_INVALID_BUFFER, AXION_E_INVALID_HANDLE, AXION_OK, AXION_SECTION_NODE,
    AXION_SECTION_PHYS, AXION_SIDE_SERVER,
};
use common::{creation, ecrire, relacher, Modele};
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

/// Tient chez un client le champ de `handle`, sur les régions de `definition` ; `0` le rend.
fn hold(handle: Handle, definition: u64) -> (u32, Vec<u8>) {
    let flags = deform_regions_flags::REPLAYED | deform_regions_flags::FROM_DEFINITION;
    let mut payload: Vec<u8> = [handle.index, handle.generation, 0, 0, 8, flags]
        .iter()
        .flat_map(|word| word.to_le_bytes())
        .collect();
    payload.extend_from_slice(&definition.to_le_bytes());
    (opcode::SET_DEFORM_REGIONS, payload)
}

fn replay(ctx: u64) {
    let mut pages = 0;
    // SAFETY: `pages` est une variable locale.
    let code = unsafe { axion_deform_replay(ctx, 0, &raw mut pages) };
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
}

fn gone(handle: Handle) -> (u32, Vec<u8>) {
    let payload = [handle.index.to_le_bytes(), handle.generation.to_le_bytes()].concat();
    (opcode::REMOVE_ASSEMBLY, payload)
}

/// T-1720 — ce que le serveur lit de `server`, un client qui en a reçu le champ le lit aussi.
fn t1720_un_client_lit_ce_que_le_serveur_lit(ctx: u64, server: Handle) {
    let (_, offset, drag, ruptures, length) = follow(ctx, server, 0).expect("le serveur");
    assert!(ruptures > 0, "la tôle a cédé");
    let held = Handle::new(12, 1);
    tick(ctx, &[hold(held, FOLLOWING)]);
    replay(ctx);
    assert_eq!(follow(ctx, held, 0), Ok((0, [0.0; 3], 1.0, 0, 32)), "neuf");

    let mut size = 0u32;
    // SAFETY: `size` est une variable locale.
    let code = unsafe { axion_deform_snapshot_write(ctx, raw(server), &raw mut size) };
    assert_eq!(code, AXION_OK);
    let out = common::acquerir(ctx, BufferKind::NetOut, 0);
    // SAFETY: le tampon est acquis, et la vue meurt avant qu'il ne soit rendu.
    let view =
        unsafe { std::slice::from_raw_parts(out.ptr, usize::try_from(out.capacity).unwrap()) };
    let blob = view[HEADER_BYTES..HEADER_BYTES + size as usize].to_vec();
    relacher(ctx, out);
    // SAFETY: `blob` vit pendant l'appel.
    let code = unsafe { axion_deform_snapshot_apply(ctx, raw(held), blob.as_ptr(), blob.len()) };
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
    replay(ctx);
    let seen = follow(ctx, held, 0).expect("le client");
    assert_eq!(
        (seen.1, seen.2, seen.3, seen.4),
        (offset, drag, ruptures, length)
    );

    // Son monde prédit crée le corps, le refait et le retire : le champ reste, et ce qu'il emporte avec lui.
    for commands in [
        vec![create(held.index, FOLLOWING).1],
        vec![gone(held)],
        vec![create(held.index, FOLLOWING).1],
        vec![gone(held)],
    ] {
        tick(ctx, &commands);
        replay(ctx);
        assert_eq!(follow(ctx, held, 0), Ok(seen));
    }
    // Tenu sur une definition où rien ne suit, puis rendu : plus rien à lire.
    for definition in [PLAIN, 0] {
        tick(ctx, &[hold(held, definition)]);
        assert_eq!(follow(ctx, held, 0), Err(AXION_E_INVALID_HANDLE));
        tick(ctx, &[hold(held, FOLLOWING)]);
        assert!(follow(ctx, held, 0).is_ok());
    }
    tick(ctx, &[hold(held, 0)]);
}

#[test]
fn t1493_le_node_suit_la_tole_par_la_frontiere() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);
    let (follower, a) = create(1, FOLLOWING);
    let (plain, b) = create(2, PLAIN);
    tick(ctx, &[materials(2.5e8), a, b]);

    // Intacte : rien n'a bougé, la version est 0, le bloc a son node, et la traînée vaut 1.
    assert_eq!(
        follow(ctx, follower, 0),
        Ok((0, [0.0; 3], 1.0, 0, 32)),
        "intacte"
    );
    // Une assembly dont la definition ne dit rien de ce qui suit n'a rien à lire ; une inconnue non plus.
    assert_eq!(
        follow(ctx, plain, 0),
        Err(AXION_E_INVALID_HANDLE),
        "sans section"
    );
    assert_eq!(
        follow(ctx, Handle::new(follower.index, 2), 0),
        Err(AXION_E_INVALID_HANDLE),
        "génération périmée"
    );

    strike(ctx, follower);
    tick(ctx, &[]);
    let (version, offset, drag, ruptures, length) = follow(ctx, follower, 0).expect("elle suit");
    assert_ne!(version, 0, "le choc a changé quelque chose");
    assert_eq!(
        length,
        32 + 16 * usize::from(ruptures),
        "l'en-tête, le node, les ruptures"
    );
    assert!(
        offset[1] < -0.001,
        "le node descend avec la tôle : {offset:?}"
    );
    assert!(
        offset[0].abs() < 0.05 && offset[2].abs() < 0.05,
        "il ne dérive pas de côté : {offset:?}"
    );
    assert!(
        drag > 1.0 && drag <= 2.0,
        "la traînée monte, bornée par le plafond : {drag}"
    );

    // Relu à la version courante, le bloc se réduit à son en-tête ; à une autre, il est entier.
    assert_eq!(follow(ctx, follower, version).expect("en-tête").4, 16);
    assert_eq!(
        follow(ctx, follower, version.wrapping_add(7))
            .expect("bloc")
            .4,
        length
    );
    // Après un tick sans rien de neuf, la version ne bouge pas.
    tick(ctx, &[]);
    assert_eq!(follow(ctx, follower, 0).expect("elle suit").0, version);

    // Des pointeurs nuls sont refusés sans tuer la session.
    // SAFETY: des pointeurs nuls, que l'appel refuse avant de les lire.
    let code = unsafe {
        axion_follow_read(
            ctx,
            raw(follower),
            0,
            std::ptr::null_mut(),
            16,
            std::ptr::null_mut(),
        )
    };
    assert_eq!(code, AXION_E_INVALID_BUFFER);
    // Un tampon trop court : la longueur complète est rendue, rien n'est écrit.
    let mut short = [0xAAu8; 8];
    let mut needed = 0usize;
    // SAFETY: `short` et `needed` sont des variables locales.
    let code = unsafe {
        axion_follow_read(
            ctx,
            raw(follower),
            0,
            short.as_mut_ptr(),
            short.len(),
            &raw mut needed,
        )
    };
    assert_eq!((code, needed, short), (AXION_OK, length, [0xAA; 8]));

    t1720_un_client_lit_ce_que_le_serveur_lit(ctx, follower);

    // Retirée, elle ne suit plus rien.
    tick(ctx, &[gone(follower)]);
    assert_eq!(follow(ctx, follower, 0), Err(AXION_E_INVALID_HANDLE));
}
