//! T-1590 — l'état de départ d'une épave (CAP-129, ADR-241 D9) laisse un champ de déformation,
//! sur le vrai asset compilé : `siege.gltf`, que la `definition` d'exemple `test/caisse_epave` charge, avec ses colliders
//! `auto_box` générés — des nodes sans région. Java envoie l'état de départ comme il envoie tout coup de l'API : la santé de la part
//! par `SET_PART_HEALTH`, puis un `ExternalImpact` d'`IMPACT_IN` de 300 kJ au point (0, 1, 0), normale vers le haut, sans aire de
//! contact. Avant le repli de région d'`impacts::targets` (ADR-242, T-1499), ce coup abîmait la santé de la caisse sans jamais
//! creuser sa tôle : la sauvegarde ne portait aucune clé de champ, et les GameTests de la CI l'ont vu. Un essai à asset synthétique,
//! dont les colliders portent leur région, ne l'aurait pas vu.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

mod common;

use ax_asset::compile::{compile, CompileOptions};
use ax_asset::import::{ImportLimits, SourceFormat};
use ax_asset::options::AssetOptions;
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::damage::{DamageDesc, PartDamageDesc};
use ax_model::dm::definition::{part_flags, Definition, DefinitionPart};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{impact_flags, ExternalImpact, ImpactOrigin};
use ax_model::dm::physics::{BodyDesc, PhysicsMaterial};
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_deform_snapshot_apply, axion_deform_snapshot_write, axion_init, axion_last_error,
    axion_sim_collect, axion_sim_submit, AxionBufferInfo, AxionCollectResult, AXION_OK,
    AXION_SECTION_NODE, AXION_SECTION_PHYS, AXION_SIDE_SERVER,
};
use axion_native::context;
use common::{acquerir, creation, ecrire, relacher, Modele};

const ASSET: u64 = 0x0A51_0000_0000_1480;
/// La definition de `test/caisse_epave` : la caisse (200 points de vie) et la porte (1 point).
const EPAVE: u64 = 0x0DEF_0000_0000_1480;

fn raw(handle: Handle) -> u64 {
    u64::from(handle.index) | u64::from(handle.generation) << 32
}

/// `siege.gltf` de `content/test`, compilé comme le jeu le compile : un node racine « caisse » et sa boîte, un siège, une porte, et
/// des colliders `auto_box` portés par des nodes sans région.
fn siege() -> Vec<u8> {
    let path = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../content/test/axion/models/test/siege.gltf"
    );
    let source = std::fs::read(path).unwrap_or_else(|error| panic!("{path} : {error}"));
    let options = CompileOptions {
        asset_id: ASSET,
        source_hash: 1,
        limits: ImportLimits::new(1 << 26),
        dynamic_body: true,
        authored: AssetOptions::DEFAULT,
    };
    compile(&source, SourceFormat::Gltf, &options, |_| None)
        .expect("compilation")
        .bytes
}

/// Le `DEFN` de `test/caisse_epave` : deux parts, `caisse` (200 points, étapes 0,95 / 0,65 / 0,30) et `porte` (1 point).
fn defn() -> Vec<u8> {
    let mut model = Modele::seul(Vec::new(), BodyDesc::undeclared(1));
    model.names = ["caisse", "porte_d"].map(str::to_owned).to_vec();
    model.parts = (0..2)
        .map(|root| DefinitionPart {
            root,
            material: 0,
            flags: part_flags::DEFORMABLE,
        })
        .collect();
    let mut definition = Definition::read_le(&model.defn()).expect("DEFN lisible");
    let part = |health: f32| PartDamageDesc {
        max_health: health,
        propagation: 0.5,
        scratched: 0.95,
        damaged: 0.65,
        heavy: 0.30,
    };
    definition.damage = Some(DamageDesc {
        zones: Vec::new(),
        parts: vec![part(200.0), part(1.0)],
    });
    let mut bytes = Vec::new();
    definition.write_le(&mut bytes);
    bytes
}

/// Charge l'asset et inscrit la definition.
fn inscrire(ctx: u64) {
    let input = ecrire(ctx, &siege());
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
    let bytes = defn();
    let input = ecrire(ctx, &bytes);
    let mut size = u64::MAX;
    let code =
        unsafe { axion_definition_compile(ctx, EPAVE, asset, bytes.len() as u64, &raw mut size) };
    relacher(ctx, input);
    let output = acquerir(ctx, BufferKind::AssetOut, 0);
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

/// Joue un tick, avec ses commandes dans `SIM_IN` et ses coups dans `IMPACT_IN`.
fn tick(ctx: u64, commands: &[(u32, Vec<u8>)], impacts: &[ExternalImpact]) {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    for (op, payload) in commands {
        stream.extend_from_slice(&op.to_le_bytes());
        stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        stream.extend_from_slice(payload);
        stream.resize(stream.len().next_multiple_of(8), 0);
    }
    put(ctx, BufferKind::SimIn, &stream, commands.len());
    if !impacts.is_empty() {
        let mut bytes = Vec::new();
        for impact in impacts {
            impact.write_le(&mut bytes);
        }
        put(ctx, BufferKind::ImpactIn, &bytes, impacts.len());
    }
    let mut result = AxionCollectResult::default();
    // SAFETY: `result` est une variable locale.
    unsafe {
        assert_eq!(
            axion_sim_submit(ctx, 1, commands.len() as u32, impacts.len() as u32),
            AXION_OK
        );
        assert_eq!(axion_sim_collect(ctx, u64::MAX, &raw mut result), AXION_OK);
    }
}

fn materials(yield_strength: f32) -> (u32, Vec<u8>) {
    let steel = PhysicsMaterial {
        yield_strength,
        fracture_strength: 4.0e8,
        hardness_pressure: 7.5e8,
        plasticity: 0.8,
        // Le dommage de Minecraft passe par ces trois-là : sans eux, l'impact arrive à zéro joule et ne creuse rien.
        energy_absorption: 0.5,
        damage_multiplier: 1.0,
        indenter_radius_ref: 0.05,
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

/// Ce que `DamageIntake` et l'API envoient : un impact de `IMPACT_IN` au point monde `at` (le spawn de l'assembly s'y ajoute en x), la
/// normale vers le haut, sans aire de contact : le natif prend le collider le plus proche et y pose le point.
fn coup(handle: Handle, at: [f64; 3], energy: f32) -> ExternalImpact {
    let base = f64::from(handle.index) * 10.0;
    ExternalImpact {
        assembly: handle,
        point: [base + at[0], at[1], at[2]],
        normal: [0.0, 1.0, 0.0],
        energy,
        contact_area: 0.0,
        effective_mass: 0.0,
        source_id: u16::MAX,
        origin: ImpactOrigin::Api as u8,
        flags: impact_flags::BLUNT,
        author: 0,
    }
}

/// Un coup de 300 kJ : un véhicule de 1,5 t à 20 m/s, une collision de route (le coup de `caisse_epave`).
const COLLISION: f32 = 3.0e5;

/// `SET_PART_HEALTH`, comme `SimCommandStream.setPartHealth` l'écrit : le handle, le rang de la part, les drapeaux, la fraction.
fn sante(handle: Handle, part: u16, fraction: f32) -> (u32, Vec<u8>) {
    let mut payload = Vec::new();
    payload.extend_from_slice(&handle.index.to_le_bytes());
    payload.extend_from_slice(&handle.generation.to_le_bytes());
    payload.extend_from_slice(&part.to_le_bytes());
    payload.extend_from_slice(&0u16.to_le_bytes());
    payload.extend_from_slice(&fraction.to_le_bytes());
    (opcode::SET_PART_HEALTH, payload)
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
fn t1590_un_etat_de_depart_de_300_kj_laisse_un_champ_sur_le_vrai_asset() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);
    let (epave, creation) = create(1, EPAVE);
    tick(ctx, &[materials(2.5e8), creation], &[]);
    tick(ctx, &[], &[]);

    // Intacte : un instantané sans région, la section de parts derrière.
    let intacte = ecrire_sauvegarde(ctx, epave);
    assert_eq!(
        &intacte[2..4],
        &[0, 0],
        "aucune région avant l'état de départ"
    );

    // L'état de départ de `test/caisse_epave`, comme `AssemblyRuntime.births` l'envoie : la santé de la caisse à 60 %, puis un
    // coup de 300 kJ au point (0, 1, 0), normale vers le haut.
    tick(
        ctx,
        &[sante(epave, 0, 0.6)],
        &[coup(epave, [0.0, 101.0, 0.0], COLLISION)],
    );
    tick(ctx, &[], &[]);
    tick(ctx, &[], &[]);

    let blob = ecrire_sauvegarde(ctx, epave);
    let regions = u16::from_le_bytes([blob[2], blob[3]]);
    assert!(
        regions >= 1,
        "l'état de départ creuse la tôle : le champ porte au moins une région, la sauvegarde donne donc une clé de champ ({regions})"
    );
    let (fraction, etape) = context::with(ctx, false, |session| {
        session.physics().part_health(epave).unwrap()[0]
    })
    .unwrap();
    assert!(
        fraction < 0.6,
        "la caisse a perdu de la santé au-delà de la fraction posée : {fraction}"
    );
    assert!(
        etape >= 2,
        "la caisse est « damaged » ou pire : étape {etape}"
    );

    // Le va-et-vient de la sauvegarde, par la frontière : une assembly neuve de la même definition — celle qu'un chargement vient de
    // faire naître — rapporte un état neuf (aucune région, santé pleine, étape 0) tant qu'on ne lui a rien rendu. C'est ce que Java
    // ne doit pas écrire par-dessus son NBT (`FieldSaves.save`, ADR-241 D4) ; rendue, elle redonne la santé, l'étape, les énergies
    // et le champ de la première, par nom.
    let (nee, naissance) = create(2, EPAVE);
    tick(ctx, &[naissance], &[]);
    tick(ctx, &[], &[]);
    let neuve = ecrire_sauvegarde(ctx, nee);
    assert_eq!(
        &neuve[2..4],
        &[0, 0],
        "une assembly qui vient de naître n'a aucun champ"
    );
    let neuf = context::with(ctx, false, |session| {
        session.physics().part_health(nee).unwrap()[0]
    })
    .unwrap();
    assert_eq!(
        neuf,
        (1.0, 0),
        "santé pleine, étape 0 : ce que la sauvegarde ne doit pas écraser"
    );

    let mut gardee = blob.clone();
    assert_eq!(gardee[1], 0, "le natif écrit la portée entière");
    gardee[1] = 2;
    // SAFETY: `gardee` vit pendant l'appel.
    let code = unsafe { axion_deform_snapshot_apply(ctx, raw(nee), gardee.as_ptr(), gardee.len()) };
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
    let rendue = ecrire_sauvegarde(ctx, nee);
    assert_eq!(
        u16::from_le_bytes([rendue[2], rendue[3]]),
        regions,
        "le champ revient"
    );
    // La section de parts (deux parts : 2 + 2 × 24 octets, sa longueur, « AXPD ») est la même, au bit près : santé, étape, énergies.
    let section = |blob: &[u8]| blob[blob.len() - 58..].to_vec();
    assert_eq!(&blob[blob.len() - 4..], b"AXPD");
    assert_eq!(
        section(&rendue),
        section(&blob),
        "la santé, l'étape et les énergies reviennent"
    );
    let rendu = context::with(ctx, false, |session| {
        session.physics().part_health(nee).unwrap()[0]
    })
    .unwrap();
    assert_eq!((rendu.0.to_bits(), rendu.1), (fraction.to_bits(), etape));
}
