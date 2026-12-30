//! Emprise des corps dans `SIM_OUT` (ADR-120), exercée par l'ABI comme Java le
//! fera : un corps créé par CREATE_ASSEMBLY, tourné et décalé, est collecté ; son
//! emprise suit les `BodyState` dans le même lot, et l'en-tête annonce le schéma 1.
//!
//! Un seul test, son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

mod common;

use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyBounds, BodyDesc, BodyState, ColliderDesc, ColliderShape};
use axion_native::abi::{
    axion_buffer_acquire, axion_buffer_release, axion_init, axion_shutdown, axion_sim_collect,
    axion_sim_submit, AxionBufferInfo, AxionCollectResult, AXION_OK, AXION_SIDE_SERVER,
};
use common::{creation, Modele};

/// L'empreinte de la definition de la boîte.
const DEFINITION: u64 = 0x0DEF_0000_0000_0120;

/// Rotation de spawn : 90° autour de Z, quaternion `(x, y, z, w)`.
const QUART_DE_TOUR_Z: [f32; 4] = [
    0.0,
    0.0,
    core::f32::consts::FRAC_1_SQRT_2,
    core::f32::consts::FRAC_1_SQRT_2,
];

fn acquire(ctx: u64, kind: BufferKind, min_capacity: u64) -> AxionBufferInfo {
    let mut info = AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    };
    let code = unsafe { axion_buffer_acquire(ctx, kind.as_u32(), min_capacity, &raw mut info) };
    assert_eq!(code, AXION_OK, "acquire {kind}");
    assert!(!info.ptr.is_null());
    info
}

fn release(ctx: u64, kind: BufferKind) {
    let info = acquire(ctx, kind, 0);
    assert_eq!(
        unsafe { axion_buffer_release(ctx, kind.as_u32(), info.generation) },
        AXION_OK,
        "release {kind}"
    );
}

/// Une boîte non cubique, posée sur l'origine du corps : demi-dimensions
/// (1, 0.25, 0.5), centre local (0, 0.25, 0).
fn boite_posee() -> ColliderDesc {
    let mut local = Transform::identity();
    local.translation = [0.0, 0.25, 0.0];
    ColliderDesc {
        shape: ColliderShape::Box {
            half_extents: [1.0, 0.25, 0.5],
        },
        local,
        material: u16::MAX,
        _pad: 0,
        group: u32::MAX,
        mask: u32::MAX,
        flags: 0,
        density: 1000.0,
        damage_zone: u16::MAX,
        part: u16::MAX,
        region: u16::MAX,
        _pad2: 0,
        hull_points_offset: 0,
        hull_points_count: 0,
    }
}

/// Flux `SimIn` : en-tête + une commande CREATE_ASSEMBLY de la boîte au handle (7, 1), spawn
/// tourné.
fn command_stream() -> Vec<u8> {
    let spawn = WorldTransform {
        position: [5.0, 10.0, -2.0],
        rotation: QUART_DE_TOUR_Z,
    };
    let payload = creation(Handle::new(7, 1), 0, spawn, DEFINITION, 0, None);

    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes()); // _pad
    stream.extend_from_slice(&opcode::CREATE_ASSEMBLY.to_le_bytes());
    stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    stream.extend_from_slice(&payload);
    stream
}

#[test]
fn sim_out_porte_l_emprise_apres_les_etats() {
    let mut ctx = 0u64;
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK, "init");
    let boite = Modele::seul(vec![boite_posee()], BodyDesc::undeclared(2));
    assert_eq!(
        boite.inscrire(ctx, DEFINITION),
        AXION_OK,
        "la definition se compile"
    );

    // CREATE_ASSEMBLY, comme NativeSimulation l'écrit : charge après l'en-tête
    // pré-rempli par le natif, puis submit, puis release.
    let stream = command_stream();
    let info = acquire(ctx, BufferKind::SimIn, stream.len() as u64);
    let view = unsafe {
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    view[HEADER_BYTES..HEADER_BYTES + stream.len()].copy_from_slice(&stream);
    assert_eq!(
        unsafe { axion_sim_submit(ctx, 1, 1, 0) },
        AXION_OK,
        "submit"
    );
    assert_eq!(
        unsafe { axion_buffer_release(ctx, BufferKind::SimIn.as_u32(), info.generation) },
        AXION_OK
    );

    let mut result = AxionCollectResult::default();
    assert_eq!(
        unsafe { axion_sim_collect(ctx, u64::MAX, &raw mut result) },
        AXION_OK,
        "collect"
    );
    let count = result.state_count as usize;
    assert_eq!(count, 1, "un corps rapporté");

    // L'en-tête annonce le schéma 2 de SIM_OUT : les emprises suivent les états (ADR-120), et
    // chaque état porte le node racine de son corps (ADR-151 D7).
    let out = acquire(ctx, BufferKind::SimOut, 0);
    let out_view =
        unsafe { std::slice::from_raw_parts(out.ptr, usize::try_from(out.capacity).unwrap()) };
    let header = BufferHeader::read(out_view).expect("en-tête SIM_OUT lisible");
    assert_eq!(header.kind, BufferKind::SimOut);
    assert_eq!(
        header.schema_version, 27,
        "schéma de SIM_OUT (ADR-218 D10 et ADR-219 : les sections des bogies puis des pattes, après les environnements des corps ; ADR-214 D4 : celle des surfaces après les pattes ; ADR-219 tranche 6 : la phase, l'allure, la cible et la charge de chaque patte ; ADR-217 D6 : celle des chenilles après les enveloppes ; ADR-214 D6 puis D8 : les sections des températures et des sillages, après les chenilles ; ADR-219 D8 : celle de l'état des marcheurs, en dernier ; ADR-228 : l'escamotage dans le rapport d'une roue ; ADR-235 D9 : la section des impacts, que la version 24 du code ne portait pas encore alors que l'ADR la disait 25 ; ADR-236 D7 : celle du dommage, en dernier ; A412 : le régime de l'arbre dans le rapport d'un propulseur)"
    );
    let node = &out_view[HEADER_BYTES + 76..HEADER_BYTES + 80];
    assert_eq!(
        u32::from_le_bytes(node.try_into().unwrap()),
        0,
        "le corps racine, au node 0"
    );
    assert!(
        out_view.len() >= HEADER_BYTES + count * (BodyState::BYTES + BodyBounds::BYTES),
        "la charge couvre états et emprises"
    );

    // État au rang 0 : le corps créé, à sa poignée.
    let index = u32::from_le_bytes(out_view[HEADER_BYTES..HEADER_BYTES + 4].try_into().unwrap());
    assert_eq!(index, 7, "poignée du corps");

    // Emprise au rang 0, après les `count` états : la boîte (1, 0.25, 0.5) centrée
    // en (0, 0.25, 0), tournée de 90° autour de Z — demi-dimensions monde
    // (0.25, 1, 0.5), centre (-0.25, 0, 0).
    let at = HEADER_BYTES + count * BodyState::BYTES;
    let bounds = BodyBounds::read_le(out_view[at..at + BodyBounds::BYTES].try_into().unwrap());
    let attendu = BodyBounds {
        min: [-0.5, -1.0, -0.5],
        max: [0.0, 1.0, 0.5],
    };
    for axis in 0..3 {
        assert!(
            (bounds.min[axis] - attendu.min[axis]).abs() < 1.0e-5
                && (bounds.max[axis] - attendu.max[axis]).abs() < 1.0e-5,
            "emprise {bounds:?}, attendue {attendu:?}"
        );
    }

    // Les autres kinds n'ont pas de schéma versionné : 0.
    let events = acquire(ctx, BufferKind::Events, 0);
    let events_view = unsafe {
        std::slice::from_raw_parts(events.ptr, usize::try_from(events.capacity).unwrap())
    };
    assert_eq!(
        BufferHeader::read(events_view)
            .expect("en-tête EVENTS")
            .schema_version,
        0
    );

    release(ctx, BufferKind::SimOut);
    release(ctx, BufferKind::Events);
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK, "arrêt équilibré");
}
