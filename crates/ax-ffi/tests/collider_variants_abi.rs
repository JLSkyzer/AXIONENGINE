//! T-1639 — les colliders de rechange par la vraie frontière (R-1275, R-595) : une definition dont une part en déclare un, deux
//! assemblies nées d'elle, et le balayage d'une boîte qui se pose sur l'un ou sur l'autre selon l'étape de la part.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

use ax_asset::a3d::{encode_colliders, encode_nodes, A3dWriter, SectionTag};
use ax_asset::compile::COMPILER_VERSION;
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{
    opcode, refit_flags, CommandStreamHeader, CreateAssembly, RefitColliders,
};
use ax_model::dm::damage::{part_stage, DamageDesc, PartDamageDesc};
use ax_model::dm::definition::{
    definition_flags, part_flags, reference_category, Definition, DefinitionHeader, DefinitionPart,
    DefinitionRef,
};
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{collider_flags, BodyDesc, ColliderDesc, ColliderShape};
use ax_model::dm::scene::{name_hash, NodeDesc, NONE_U16, NONE_U32, NO_PARENT};
use ax_model::dm::variants::{ColliderVariant, VariantsDesc};
use axion_native::abi::{
    axion_asset_load, axion_buffer_acquire, axion_buffer_release, axion_collide_box_assembly,
    axion_definition_compile, axion_init, axion_sim_collect, axion_sim_submit, AxionBufferInfo,
    AxionCollectResult, AXION_COLLIDE_OUTPUT, AXION_COLLIDE_SWEEP, AXION_OK, AXION_SECTION_NODE,
    AXION_SECTION_PHYS, AXION_SIDE_SERVER,
};

const ASSET: u64 = 0x5237;
/// La definition qui déclare le collider de rechange, et ses variantes fautives.
const FENCE: u64 = 1;
const STRUCK: Handle = Handle::new(3, 1);
const WHOLE: Handle = Handle::new(4, 1);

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

fn release(ctx: u64, info: AxionBufferInfo) {
    // SAFETY: le tampon vient d'être acquis, et sa vue n'est plus lue.
    let code = unsafe { axion_buffer_release(ctx, info.kind, info.generation) };
    assert_eq!(code, AXION_OK);
}

/// Soumet des commandes et joue un tick.
fn tick(ctx: u64, commands: &[(u32, Vec<u8>)]) {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    for (op, payload) in commands {
        stream.extend_from_slice(&op.to_le_bytes());
        stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        stream.extend_from_slice(payload);
        stream.resize(stream.len().next_multiple_of(8), 0);
    }
    let (view, info) = acquire(ctx, BufferKind::SimIn, stream.len());
    BufferHeader {
        kind: BufferKind::SimIn,
        generation: info.generation,
        schema_version: 1,
        payload_len: stream.len() as u64,
        element_count: commands.len() as u32,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + stream.len()].copy_from_slice(&stream);
    let mut result = AxionCollectResult::default();
    // SAFETY: `result` est une variable locale.
    unsafe {
        assert_eq!(axion_sim_submit(ctx, 1, commands.len() as u32, 0), AXION_OK);
        assert_eq!(axion_sim_collect(ctx, u64::MAX, &raw mut result), AXION_OK);
    }
}

/// Une lisse à 1 bloc de haut, et ses rechanges : « pliee », plus haute, décalée et tournée d'un quart de tour ; « rompue », un nœud
/// sans collider ; « tenue », une pièce dont le collider est `no_refit`. Avec `bent`, « tordue », dont l'échelle n'est pas uniforme : un
/// asset à part, puisqu'un tel collider est refusé dès qu'il n'est pas de rechange.
fn asset(bent: bool) -> Vec<u8> {
    let quarter = std::f32::consts::FRAC_1_SQRT_2;
    let node = |name: &str, parent, local, collider| NodeDesc {
        name_hash: name_hash(name),
        parent,
        local,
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
    let at = |x, y| Transform {
        translation: [x, y, 0.0],
        ..Transform::identity()
    };
    let turned = Transform {
        rotation: [0.0, quarter, 0.0, quarter],
        ..at(0.0, 0.5)
    };
    let stretched = Transform {
        scale: [1.0, 2.0, 1.0],
        ..at(0.0, 0.5)
    };
    let mut nodes = vec![
        node("base", NO_PARENT, at(0.0, 0.0), NONE_U32),
        node("lisse", 0, at(0.0, 1.0), 0),
        node("pliee", 1, turned, 1),
        node("rompue", 1, at(0.0, 0.0), NONE_U32),
        node("tenue", 0, at(8.0, 1.0), 2),
    ];
    let mut names = ["base", "lisse", "pliee", "rompue", "tenue"]
        .map(str::to_owned)
        .to_vec();
    let collider = |half_extents, flags| ColliderDesc {
        shape: ColliderShape::Box { half_extents },
        local: Transform::identity(),
        material: NONE_U16,
        _pad: 0,
        group: u32::MAX,
        mask: u32::MAX,
        flags,
        density: 1000.0,
        damage_zone: NONE_U16,
        part: NONE_U16,
        region: NONE_U16,
        _pad2: 0,
        hull_points_offset: 0,
        hull_points_count: 0,
    };
    let mut colliders = vec![
        collider([1.0, 0.1, 0.8], 0),
        collider([0.2, 0.1, 0.9], 0),
        collider([0.2, 0.1, 0.2], collider_flags::NO_REFIT),
    ];
    if bent {
        nodes.push(node("tordue", 1, stretched, 3));
        names.push("tordue".to_owned());
        colliders.push(collider([0.2, 0.1, 0.2], 0));
    }
    let mut writer = A3dWriter::new(ASSET + u64::from(bent), 0, COMPILER_VERSION);
    for (tag, bytes) in [
        (
            SectionTag::NODE,
            encode_nodes(&nodes, &names).expect("NODE"),
        ),
        (
            SectionTag::PHYS,
            encode_colliders(&colliders, &[], &[]).expect("PHYS"),
        ),
    ] {
        writer.section(tag, &bytes).expect("section");
    }
    writer.finish().expect("conteneur")
}

/// Un corps fixe à deux parts, « lisse » et « tenue » ; `spare` est le node de rechange de la part `part` dès `DAMAGED`.
fn definition(part: u16, spare: &str) -> Vec<u8> {
    let node = |name: &str| DefinitionRef {
        name_hash: name_hash(name),
        category: reference_category::NODE,
    };
    let declared = |root| DefinitionPart {
        root,
        material: 0,
        flags: part_flags::DEFORMABLE,
    };
    let health = PartDamageDesc {
        max_health: 100.0,
        propagation: 0.5,
        scratched: 0.95,
        damaged: 0.65,
        heavy: 0.30,
    };
    let mut bytes = Vec::new();
    Definition {
        header: DefinitionHeader {
            flags: definition_flags::NO_DEFORMATION,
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
        refs: vec![node("lisse"), node("tenue"), node(spare)],
        bodies: Vec::new(),
        joints: Vec::new(),
        jam_points: Vec::new(),
        couplings: Vec::new(),
        parts: vec![declared(0), declared(1)],
        vehicle: None,
        tracks: None,
        moving_surfaces: None,
        damage: Some(DamageDesc {
            zones: Vec::new(),
            parts: vec![health, health],
        }),
        follow: None,
        joint_drives: None,
        variants: Some(VariantsDesc {
            entries: vec![ColliderVariant {
                node: 2,
                part,
                stage: part_stage::DAMAGED,
            }],
        }),
    }
    .write_le(&mut bytes);
    bytes
}

/// Compile une definition : le code, et ce que la compilation en dit.
fn compile(ctx: u64, asset: Handle, id: u64, bytes: &[u8]) -> (i32, String) {
    let (view, info) = acquire(ctx, BufferKind::AssetIn, bytes.len());
    view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(bytes);
    let mut size = 0;
    // SAFETY: `size` est local, le tampon vient d'être écrit.
    let code =
        unsafe { axion_definition_compile(ctx, id, asset, bytes.len() as u64, &raw mut size) };
    release(ctx, info);
    let (view, info) = acquire(ctx, BufferKind::AssetOut, 0);
    let answer = &view[HEADER_BYTES..HEADER_BYTES + usize::try_from(size).unwrap()];
    let answer = String::from_utf8_lossy(answer).into_owned();
    release(ctx, info);
    (code, answer)
}

fn create(handle: Handle, x: f64) -> (u32, Vec<u8>) {
    let mut payload = Vec::new();
    CreateAssembly {
        handle,
        dimension: 0,
        spawn: WorldTransform {
            position: [x, 64.0, 0.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        },
        definition: FENCE,
        flags: 0,
        _pad: [0; 7],
    }
    .write_le(&mut payload);
    (opcode::CREATE_ASSEMBLY, payload)
}

/// `SET_PART_HEALTH` : une réparation, ou une sauvegarde relue.
fn health(handle: Handle, part: u16, fraction: f32) -> (u32, Vec<u8>) {
    let mut payload = [handle.index, handle.generation]
        .map(u32::to_le_bytes)
        .concat();
    payload.extend_from_slice(&part.to_le_bytes());
    payload.extend_from_slice(&0u16.to_le_bytes());
    payload.extend_from_slice(&fraction.to_le_bytes());
    (opcode::SET_PART_HEALTH, payload)
}

/// `REFIT_COLLIDERS`, avec l'étape qu'un client tient de son serveur.
fn staged(handle: Handle, part: u16, stage: u8, flags: u8) -> (u32, Vec<u8>) {
    let mut payload = [handle.index, handle.generation]
        .map(u32::to_le_bytes)
        .concat();
    payload.extend_from_slice(&part.to_le_bytes());
    payload.extend_from_slice(&[stage, flags]);
    assert_eq!(payload.len(), RefitColliders::BYTES);
    (opcode::REFIT_COLLIDERS, payload)
}

/// La hauteur où un joueur se pose sur l'assembly née en `x`, tombant de 3 blocs à `beside` de son milieu ; `None` : dans le vide.
fn landing(ctx: u64, handle: Handle, x: f64, beside: f64) -> Option<f64> {
    let pose = [x, 64.0, 0.0, 0.0, 0.0, 0.0, 1.0];
    let at = x + beside;
    let input = [
        at - 0.05,
        67.0,
        -0.05,
        at + 0.05,
        68.8,
        0.05,
        0.0,
        -3.0,
        0.0,
    ];
    let mut out = [f64::NAN; AXION_COLLIDE_OUTPUT];
    // SAFETY: une pose, neuf valeurs, la réponse : des tableaux locaux.
    let code = unsafe {
        axion_collide_box_assembly(
            ctx,
            u64::from(handle.index) | u64::from(handle.generation) << 32,
            FENCE,
            AXION_COLLIDE_SWEEP,
            pose.as_ptr(),
            1,
            input.as_ptr(),
            out.as_mut_ptr(),
        )
    };
    assert_eq!(code, AXION_OK);
    #[allow(clippy::float_cmp)] // un drapeau
    (out[0] == 1.0).then(|| 67.0 - 3.0 * out[2])
}

#[test]
fn t1639_une_part_change_de_collider_avec_son_etape() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, sortie locale.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    let load = |bent: bool| {
        let bytes = asset(bent);
        let mut handle = Handle::ABSENT;
        let (view, info) = acquire(ctx, BufferKind::AssetIn, bytes.len());
        view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(&bytes);
        let mask = AXION_SECTION_NODE | AXION_SECTION_PHYS;
        let id = ASSET + u64::from(bent);
        // SAFETY: sortie locale, tampon écrit avant l'appel.
        let code = unsafe { axion_asset_load(ctx, id, mask, &raw mut handle) };
        assert_eq!(code, AXION_OK);
        release(ctx, info);
        handle
    };
    let (asset_handle, bent) = (load(false), load(true));

    // Ce qui ne peut pas servir se dit : un node sans collider, ou qui ne se pose pas, est refusé ; un collider `no_refit` reste.
    for (asset, spare) in [(asset_handle, "rompue"), (bent, "tordue")] {
        let (code, answer) = compile(ctx, asset, 9, &definition(0, spare));
        assert_ne!(code, AXION_OK, "{spare}");
        assert!(answer.contains("R-1275"), "{spare} : {answer}");
    }
    let (code, answer) = compile(ctx, asset_handle, 9, &definition(1, "pliee"));
    assert_eq!(code, AXION_OK, "{answer}");
    assert!(
        answer.contains("parts[1].collider_variants") && answer.contains("no_refit"),
        "{answer}"
    );
    let (code, answer) = compile(ctx, asset_handle, FENCE, &definition(0, "pliee"));
    assert_eq!(code, AXION_OK, "{answer}");
    assert!(!answer.contains("collider_variants"), "{answer}");

    tick(ctx, &[create(STRUCK, 0.0), create(WHOLE, 20.0)]);
    let near = |a: Option<f64>, b: f64| (a.expect("touchée") - b).abs() < 1.0e-3;
    // La lisse est à 65,1 ; celle de rechange, qui monte à 65,6, n'est pas encore un collider de l'assembly.
    assert!(near(landing(ctx, STRUCK, 0.0, 0.0), 65.1));
    assert!(near(landing(ctx, STRUCK, 0.0, 0.95), 65.1));

    // Abîmée, la part prend l'autre, à sa place et tournée : elle s'étend de 0,9 le long de x, et plus au-delà.
    tick(ctx, &[health(STRUCK, 0, 0.5)]);
    assert!(near(landing(ctx, STRUCK, 0.0, 0.0), 65.6));
    assert!(near(landing(ctx, STRUCK, 0.0, 0.8), 65.6));
    assert_eq!(landing(ctx, STRUCK, 0.0, 0.98), None);
    assert!(near(landing(ctx, WHOLE, 20.0, 0.0), 65.1), "l'autre");
    // L'autre part garde le sien, quoi qu'il arrive à celle-ci.
    assert!(near(landing(ctx, STRUCK, 0.0, 8.0), 65.1));

    // Réparée, elle reprend sa forme.
    tick(ctx, &[health(STRUCK, 0, 1.0)]);
    assert!(near(landing(ctx, STRUCK, 0.0, 0.95), 65.1));

    // Un client n'a que l'étape que son serveur lui dit ; sans le drapeau, une demande n'en change pas.
    tick(ctx, &[staged(STRUCK, 0, part_stage::HEAVY, 0)]);
    assert!(near(landing(ctx, STRUCK, 0.0, 0.0), 65.1));
    let told = |stage| staged(STRUCK, 0, stage, refit_flags::STAGED | refit_flags::FLAT);
    tick(ctx, &[told(part_stage::HEAVY)]);
    assert!(near(landing(ctx, STRUCK, 0.0, 0.0), 65.6));
    tick(ctx, &[told(part_stage::INTACT)]);
    assert!(near(landing(ctx, STRUCK, 0.0, 0.0), 65.1));
}
