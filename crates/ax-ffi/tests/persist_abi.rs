//! T-1471 — le champ de déformation traverse la sauvegarde par la vraie frontière (ADR-241) : une assembly née avec les régions
//! de son asset est frappée, son champ écrit (`axion_deform_snapshot_write`), puis relu par nom sur une autre assembly de la même
//! definition (`axion_deform_snapshot_apply`, portée 2), qui retrouve le même champ, amorce ses creux et le dit ; le réseau
//! (portée 0) relit le champ strictement ; un nom de région qui n'est plus le sien laisse la région à zéro et le dit.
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
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, PhysicsMaterial};
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_deform_apply, axion_deform_digest, axion_deform_repair, axion_deform_snapshot_apply,
    axion_deform_snapshot_write, axion_init, axion_last_error, axion_sim_collect, axion_sim_submit,
    AxionBufferInfo, AxionCollectResult, AXION_OK, AXION_SECTION_NODE, AXION_SECTION_PHYS,
    AXION_SIDE_SERVER,
};
use axion_native::context;
use common::{acquerir, creation, ecrire, relacher, Modele};
use core::fmt::Write as _;

const ASSET: u64 = 0x0A51_0000_0000_0241;
const DEFINITION: u64 = 0x0DEF_0000_0000_0241;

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

/// Valeur d'une métrique de la session.
fn metrique(ctx: u64, nom: &str) -> u64 {
    let json = context::with(ctx, false, |session| session.metrics_json()).unwrap();
    let marque = format!("\"name\": \"{nom}\"");
    let ligne = json
        .lines()
        .find(|ligne| ligne.contains(&marque))
        .unwrap_or_else(|| panic!("{nom} absente de l'export : {json}"));
    ligne
        .split("\"value\": ")
        .nth(1)
        .expect("champ value")
        .chars()
        .take_while(char::is_ascii_digit)
        .collect::<String>()
        .parse()
        .expect("valeur entière")
}

/// Ce que `axion_deform_snapshot_write` rend pour `handle`.
fn ecrire_sauvegarde(ctx: u64, handle: Handle) -> Vec<u8> {
    let mut size = 0u32;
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

fn relire(ctx: u64, handle: Handle, blob: &[u8]) -> i32 {
    // SAFETY: `blob` vit pendant l'appel.
    unsafe { axion_deform_snapshot_apply(ctx, raw(handle), blob.as_ptr(), blob.len()) }
}

#[test]
fn t1471_le_champ_sauvegarde_revient_par_nom_amorce_ses_creux_et_se_dit() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);
    let ((frappee, a), (relue, b), (reseau, c), (renommee, d)) =
        (create(2, 0), create(3, 0), create(4, 0), create(5, 0));
    tick(ctx, &[a, b, c, d, materials(2.5e8)]);
    strike(ctx, axion_deform_apply, frappee);
    let marque = digest(ctx, frappee).expect("champ");
    assert!(!marque.is_empty(), "le choc marque");

    // Écrite, la sauvegarde est un instantané version 2 : rien derrière, la caisse n'a pas de dommage déclaré.
    let mut blob = ecrire_sauvegarde(ctx, frappee);
    assert_eq!(
        &blob[..2],
        &[2, 0],
        "version 2, portée 0 : le réseau peut l'envoyer tel quel"
    );
    assert_ne!(&blob[blob.len() - 4..], b"AXPD");
    let ecrites = metrique(ctx, "axion.deform.restored");

    // Le réseau relit strictement, par rang, sans rien dire.
    assert_eq!(relire(ctx, reseau, &blob), AXION_OK);
    assert_eq!(digest(ctx, reseau).expect("champ"), marque);
    assert_eq!(
        metrique(ctx, "axion.deform.restored"),
        ecrites,
        "le réseau ne compte pas une relecture de sauvegarde"
    );

    // La sauvegarde la relit par nom : la même région, le même champ, rien à dire, des creux amorcés.
    blob[1] = 2;
    assert_eq!(relire(ctx, relue, &blob), AXION_OK);
    assert_eq!(digest(ctx, relue).expect("champ"), marque, "au bit près");
    assert_eq!(metrique(ctx, "axion.deform.restored"), ecrites + 1);
    assert_eq!(metrique(ctx, "axion.deform.restore_unknown"), 0);
    assert_eq!(metrique(ctx, "axion.deform.restore_rejected"), 0);
    assert!(
        metrique(ctx, "axion.deform.restore_dents_seeded") > 0,
        "le champ relu amorce le registre des creux"
    );
    assert!(!last_error(ctx).contains("E-7013"), "{}", last_error(ctx));

    // Un nom qui n'est plus celui d'une région de la definition : la région est laissée de côté et dite, le champ repart de zéro.
    let mut autre = blob.clone();
    autre[4 + 18] ^= 0x5A;
    assert_eq!(relire(ctx, renommee, &autre), AXION_OK);
    assert_eq!(
        digest(ctx, renommee),
        Ok(Vec::new()),
        "la région que la sauvegarde nomme n'existe plus"
    );
    assert!(last_error(ctx).contains("E-7013"), "{}", last_error(ctx));
    assert_eq!(metrique(ctx, "axion.deform.restore_unknown"), 1);

    // Tronquée, la sauvegarde est refusée en entier : le champ de l'assembly n'a pas changé.
    let mut courte = blob.clone();
    courte.truncate(courte.len() - 1);
    assert_ne!(relire(ctx, relue, &courte), AXION_OK);
    assert_eq!(digest(ctx, relue).expect("champ"), marque);

    // T-1736 : réparée à moitié, la tôle garde ses creux au registre des chocs ; réparée en entier, il est vide, et une charge
    // posée dessus l'enfonce de nouveau. Une réparation n'est pas une relecture : la métrique de celle-ci ne bouge pas.
    let creux = |handle: Handle| {
        context::with(ctx, false, |session| session.physics().dents(handle)).expect("session")
    };
    let amorces = metrique(ctx, "axion.deform.restore_dents_seeded");
    let reparer = |amount: f32| {
        // SAFETY: aucun pointeur.
        unsafe { axion_deform_repair(ctx, raw(relue), u32::MAX, amount) }
    };
    assert!(creux(relue) > 0);
    assert_eq!(reparer(0.5), AXION_OK);
    assert!(creux(relue) > 0, "il en reste la moitié");
    assert_eq!(reparer(1.0), AXION_OK);
    assert_eq!(digest(ctx, relue), Ok(Vec::new()));
    assert_eq!(creux(relue), 0);
    assert_eq!(metrique(ctx, "axion.deform.restore_dents_seeded"), amorces);

    for kind in [
        BufferKind::SimIn,
        BufferKind::SimOut,
        BufferKind::Events,
        BufferKind::DeformIn,
        BufferKind::DeformOut,
        BufferKind::NetOut,
    ] {
        relacher(ctx, acquerir(ctx, kind, 0));
    }
}
