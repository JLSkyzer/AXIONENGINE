//! T-1499 — un coup de Minecraft creuse la tôle, et ce qui est monté dessus la suit, par la vraie frontière (CAP-124, ADR-242) :
//! le buggy d'exemple compilé par la chaîne d'assets ; des `ExternalImpact` d'`IMPACT_IN`, comme `DamageIntake` et l'API en
//! envoient, l'un au-dessus du toit, l'autre au milieu de la boîte ; puis `axion_follow_read`, qui doit rendre un décalage au
//! toit et une traînée qui monte.
//!
//! Le chantier 9 n'avait essayé que `DEFORM_IN`, qui nomme sa région : il ne passait donc pas par le collider généré, dont le
//! node ne porte aucune région, et un coup de Minecraft abîmait la santé de la pièce sans jamais creuser sa tôle. Les trois
//! GameTests de la CI l'ont vu : décalage 0, traînée 1. L'asset réel s'y trouve : un essai à région nommée ne l'aurait pas vu.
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
use ax_model::dm::definition::{reference_category, DefinitionRef};
use ax_model::dm::follow::{follow_flags, FollowDesc};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{impact_flags, ExternalImpact, ImpactOrigin};
use ax_model::dm::physics::{BodyDesc, PhysicsMaterial};
use ax_model::dm::scene::name_hash;
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_follow_read, axion_init, axion_last_error, axion_sim_collect, axion_sim_submit,
    AxionBufferInfo, AxionCollectResult, AXION_E_INVALID_HANDLE, AXION_OK, AXION_SECTION_NODE,
    AXION_SECTION_PHYS, AXION_SIDE_SERVER,
};
use common::{creation, ecrire, relacher, Modele};

const ASSET: u64 = 0x0A51_0000_0000_1499;
/// La definition dont le node « caisse » suit sa tôle.
const FOLLOWING: u64 = 0x0DEF_0000_0000_1499;
/// La même, sans section : rien n'y suit.
const PLAIN: u64 = 0x0DEF_0000_0000_149A;

fn raw(handle: Handle) -> u64 {
    u64::from(handle.index) | u64::from(handle.generation) << 32
}

/// Le buggy d'exemple, compilé comme le jeu le compile : un châssis, une carrosserie, un capot et quatre roues, chacun sa pièce
/// d'asset, deux colliders générés que portent des nodes sans région (`chassis_collider`, `capot_collider`).
fn buggy() -> Vec<u8> {
    let path = concat!(
        env!("CARGO_MANIFEST_DIR"),
        "/../../content/test/axion/models/test/buggy_tole.glb"
    );
    let source = std::fs::read(path).unwrap_or_else(|error| panic!("{path} : {error}"));
    let options = CompileOptions {
        asset_id: ASSET,
        source_hash: 1,
        limits: ImportLimits::new(1 << 26),
        dynamic_body: true,
        authored: AssetOptions::DEFAULT,
    };
    compile(&source, SourceFormat::Glb, &options, |_| None)
        .expect("compilation")
        .bytes
}

/// Le `DEFN` : le châssis, la carrosserie et le capot sont des parts qui ont de la santé ; si `follow`, le toit, le siège et les quatre roues
/// suivent leur tôle, à traînée de gain 2 plafonnée à 1.
fn defn(follow: bool) -> Vec<u8> {
    let mut model = Modele::seul(Vec::new(), BodyDesc::undeclared(1));
    model.names = ["chassis", "carrosserie", "capot"]
        .map(str::to_owned)
        .to_vec();
    model.parts = (0..3)
        .map(|root| DefinitionPart {
            root,
            material: 0,
            flags: part_flags::DEFORMABLE,
        })
        .collect();
    let mut definition = Definition::read_le(&model.defn()).expect("DEFN lisible");
    // Comme `vehicule_tole` : le repère du toit, que la tôle du châssis porte à fleur de peau, le siège et les quatre roues.
    let followers = [
        "toit",
        "siege_conducteur",
        "roue_avant_gauche",
        "roue_avant_droite",
        "roue_arriere_gauche",
        "roue_arriere_droite",
    ];
    let first = u32::try_from(definition.refs.len()).expect("rang");
    for name in followers {
        definition.refs.push(DefinitionRef {
            name_hash: name_hash(name),
            category: reference_category::NODE,
        });
    }
    let part = |health: f32| PartDamageDesc {
        max_health: health,
        propagation: 0.0,
        scratched: 0.95,
        damaged: 0.65,
        heavy: 0.30,
    };
    definition.damage = Some(DamageDesc {
        zones: Vec::new(),
        parts: vec![part(600.0), part(250.0), part(80.0)],
    });
    definition.follow = follow.then(|| FollowDesc {
        flags: follow_flags::WHEELS | follow_flags::DRAG,
        drag_gain: 2.0,
        drag_max: 1.0,
        nodes: (first..first + 6).collect(),
    });
    let mut bytes = Vec::new();
    definition.write_le(&mut bytes);
    bytes
}

/// Charge le buggy et inscrit ses deux definitions.
fn inscrire(ctx: u64) {
    let input = ecrire(ctx, &buggy());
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
    // Un node par 16 octets après l'en-tête : son rang, puis son décalage.
    let mut offset = [0.0f32; 3];
    let mut longest = 0.0f32;
    // Le nombre de nodes est dans l'en-tête : ce qui suit leurs 16 octets chacun, ce sont les ruptures.
    let nodes = usize::from(u16::from_le_bytes([bytes[4], bytes[5]]));
    for node in 0..nodes {
        let at = 16 + 16 * node + 4;
        let read = [word(at), word(at + 4), word(at + 8)].map(f32::from_le_bytes);
        let norm = (read[0] * read[0] + read[1] * read[1] + read[2] * read[2]).sqrt();
        if norm > longest {
            (longest, offset) = (norm, read);
        }
    }
    Ok((version, offset, drag, ruptures, length))
}

/// Un coup de 300 kJ : un véhicule de 1,5 t à 20 m/s, une collision de route. En dessous, une tôle de 2 mm ne garde rien : le
/// champ ne retient que des déplacements d'un demi-pas (4 mm) au moins, et un coup de 20 kJ en reste à des fractions de pas.
const COLLISION: f32 = 3.0e5;

#[test]
fn t1499_un_coup_de_minecraft_creuse_la_tole_et_ce_qui_la_suit_bouge() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);
    let (toit, a) = create(1, FOLLOWING);
    let (plain, b) = create(2, PLAIN);
    let (centre, c) = create(3, FOLLOWING);
    tick(ctx, &[materials(2.5e8), a, b, c], &[]);
    tick(ctx, &[], &[]);

    // Intactes : rien n'a bougé.
    for handle in [toit, centre] {
        assert_eq!(
            follow(ctx, handle, 0),
            Ok((0, [0.0; 3], 1.0, 0, 112)),
            "intacte"
        );
    }

    // Le premier est frappé au dessus du toit, le deuxième au milieu de sa boîte, le troisième n'a pas de section.
    tick(
        ctx,
        &[],
        &[
            coup(toit, [0.0, 101.25, -0.53], COLLISION),
            coup(centre, [0.0, 100.8, 0.0], COLLISION),
            coup(plain, [0.0, 100.8, 0.0], COLLISION),
        ],
    );
    tick(ctx, &[], &[]);
    tick(ctx, &[], &[]);

    let (version, offset, drag, ruptures, _) = follow(ctx, toit, 0).expect("elle suit");
    assert_ne!(
        version, 0,
        "le coup a changé quelque chose : décalage {offset:?}, traînée {drag}, ruptures {ruptures}"
    );
    let moved = (offset[0] * offset[0] + offset[1] * offset[1] + offset[2] * offset[2]).sqrt();
    assert!(
        moved > 1e-4,
        "le repère du toit suit la tôle enfoncée : décalage {offset:?}"
    );
    assert!(
        drag > 1.0 && drag <= 2.0,
        "la traînée monte, bornée par le plafond : {drag}"
    );
    // Le coup au milieu de la boîte, celui de `Entity.hurt`, creuse aussi la tôle : sans région de collider, il ne creusait rien.
    let (_, _, drag, _, _) = follow(ctx, centre, 0).expect("elle suit");
    assert!(
        drag > 1.0 && drag <= 2.0,
        "un coup au milieu de la boîte froisse la tôle : traînée {drag}"
    );
    assert_eq!(
        follow(ctx, plain, 0),
        Err(AXION_E_INVALID_HANDLE),
        "sans section, rien ne se lit, et le même coup n'a rien changé à son voisin"
    );
}
