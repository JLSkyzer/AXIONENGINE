//! La table des grappes d'une dimension (`axion_sim_clusters`, ADR-207 D6), lue comme Java le fera : deux assemblies
//! créées à 100 000 blocs l'une de l'autre font deux grappes, que la table nomme avec leur origine, leur étendue et l'assembly
//! qu'elles portent ; une dimension sans grappe rend une table vide.
//!
//! Un seul test, son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

mod common;

use ax_model::buffer::{BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, ColliderDesc, ColliderShape};
use axion_native::abi::{
    axion_buffer_acquire, axion_buffer_release, axion_init, axion_shutdown, axion_sim_clusters,
    axion_sim_collect, axion_sim_submit, AxionBufferInfo, AxionCollectResult,
    AXION_E_INVALID_BUFFER, AXION_OK, AXION_SIDE_SERVER,
};
use common::{creation, Modele};

/// L'empreinte de la definition de la boîte.
const DEFINITION: u64 = 0x0DEF_0000_0000_0207;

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

/// Les deux assemblies : (7, 1) près de l'origine, (8, 1) à 100 000 blocs, trop loin pour la même grappe.
const POSITIONS: [(u32, f64); 2] = [(7, 5.0), (8, 100_000.0)];

/// Flux `SimIn` : en-tête, une commande CREATE_ASSEMBLY de la boîte pour chacune des deux assemblies, et un joueur près
/// de chacune pour qu'elles restent éveillées.
fn command_stream() -> Vec<u8> {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes()); // _pad
    let mut push = |op: u32, payload: &[u8]| {
        stream.extend_from_slice(&op.to_le_bytes());
        stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        stream.extend_from_slice(payload);
    };
    for (index, x) in POSITIONS {
        let spawn = WorldTransform {
            position: [x, 10.0, -2.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        push(
            opcode::CREATE_ASSEMBLY,
            &creation(Handle::new(index, 1), 0, spawn, DEFINITION, 0, None),
        );
    }
    let mut observers = 0u64.to_le_bytes().to_vec();
    observers.extend_from_slice(&2u32.to_le_bytes());
    observers.extend_from_slice(&0u32.to_le_bytes());
    for (_, x) in POSITIONS {
        for value in [x + 3.0, 10.0, -2.0] {
            observers.extend_from_slice(&value.to_le_bytes());
        }
    }
    push(opcode::SET_OBSERVERS, &observers);
    stream
}

fn release(ctx: u64, kind: BufferKind) {
    let info = acquire(ctx, kind, 0);
    assert_eq!(
        unsafe { axion_buffer_release(ctx, kind.as_u32(), info.generation) },
        AXION_OK,
        "release {kind}"
    );
}

/// Lit la table de `dimension` : `(code, longueur complète, octets écrits)`, avec une capacité de `cap` octets.
fn table(ctx: u64, dimension: u64, cap: usize) -> (i32, usize, Vec<u8>) {
    let mut out = vec![0xEEu8; cap];
    let mut needed = usize::MAX;
    let pointer = if cap == 0 {
        std::ptr::null_mut()
    } else {
        out.as_mut_ptr()
    };
    let code = unsafe { axion_sim_clusters(ctx, dimension, pointer, cap, &raw mut needed) };
    (code, needed, out)
}

fn u32_at(bytes: &[u8], at: usize) -> u32 {
    u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap())
}

fn f64_at(bytes: &[u8], at: usize) -> f64 {
    f64::from_le_bytes(bytes[at..at + 8].try_into().unwrap())
}

#[test]
fn la_table_des_grappes_nomme_la_grappe_de_l_assembly() {
    let mut ctx = 0u64;
    assert_eq!(
        unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) },
        AXION_OK,
        "init"
    );
    let boite = Modele::seul(vec![boite_posee()], BodyDesc::undeclared(2));
    assert_eq!(boite.inscrire(ctx, DEFINITION), AXION_OK);

    // Une dimension où rien n'est encore né : deux zéros, que la capacité suffise ou non.
    let (code, needed, out) = table(ctx, 0, 64);
    assert_eq!(
        (code, needed),
        (AXION_OK, 8),
        "table vide : les deux comptes"
    );
    assert_eq!(&out[..8], &[0u8; 8], "zéro grappe, zéro assembly");

    let stream = command_stream();
    let info = acquire(ctx, BufferKind::SimIn, stream.len() as u64);
    let view = unsafe {
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    view[HEADER_BYTES..HEADER_BYTES + stream.len()].copy_from_slice(&stream);
    assert_eq!(
        unsafe { axion_sim_submit(ctx, 1, 3, 0) },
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

    // Deux grappes de 40 octets, deux assemblies de 12 : 8 + 80 + 24.
    let (code, needed, out) = table(ctx, 0, 256);
    assert_eq!((code, needed), (AXION_OK, 112));
    assert_eq!(u32_at(&out, 0), 2, "une grappe par assembly");
    assert_eq!(u32_at(&out, 4), 2, "deux assemblies");
    let mut near = std::collections::BTreeMap::new();
    for rank in 0..2 {
        let at = 8 + rank * 40;
        let cluster = u32_at(&out, at);
        assert_eq!(u32_at(&out, at + 4), 1, "un corps d'assembly par grappe");
        let origin = [
            f64_at(&out, at + 8),
            f64_at(&out, at + 16),
            f64_at(&out, at + 24),
        ];
        assert!(
            origin.iter().all(|axis| axis.is_finite()),
            "origine {origin:?}"
        );
        let reach = f64_at(&out, at + 32);
        assert!(
            reach.is_finite() && (0.0..1025.5).contains(&reach),
            "étendue {reach}"
        );
        // Chaque grappe a son origine à moins de 1 024 blocs de l'assembly qu'elle porte : on retrouve laquelle.
        for (index, x) in POSITIONS {
            if (origin[0] - x).abs() < 1025.5 {
                assert!(
                    near.insert(index, cluster).is_none(),
                    "une grappe par assembly"
                );
            }
        }
    }
    assert_eq!(near.len(), 2, "chaque assembly a la grappe de son origine");
    assert_ne!(near[&7], near[&8], "deux grappes distinctes");
    for rank in 0..2 {
        let at = 8 + 80 + rank * 12;
        let (index, generation, cluster) =
            (u32_at(&out, at), u32_at(&out, at + 4), u32_at(&out, at + 8));
        assert_eq!(generation, 1);
        assert_eq!(
            cluster, near[&index],
            "l'assembly {index} est dans la grappe dont l'origine est près d'elle"
        );
    }
    assert_eq!(
        (u32_at(&out, 88), u32_at(&out, 100)),
        (7, 8),
        "les assemblies dans l'ordre de leurs handles"
    );

    // Une autre dimension n'en a aucune ; la capacité trop petite ne reçoit rien mais la longueur complète.
    let (code, needed, _) = table(ctx, 1, 64);
    assert_eq!((code, needed), (AXION_OK, 8));
    let (code, needed, out) = table(ctx, 0, 111);
    assert_eq!(
        (code, needed),
        (AXION_OK, 112),
        "toujours la longueur complète"
    );
    assert!(
        out.iter().all(|byte| *byte == 0xEE),
        "rien n'est écrit si la capacité ne suffit pas"
    );
    let (code, needed, _) = table(ctx, 0, 0);
    assert_eq!(
        (code, needed),
        (AXION_OK, 112),
        "une capacité nulle demande la longueur"
    );

    // Les refus : jeton inconnu, sortie nulle avec une capacité, longueur nulle.
    let mut len = 0usize;
    assert_ne!(
        unsafe { axion_sim_clusters(ctx + 1, 0, std::ptr::null_mut(), 0, &raw mut len) },
        AXION_OK,
        "jeton inconnu"
    );
    assert_eq!(
        unsafe { axion_sim_clusters(ctx, 0, std::ptr::null_mut(), 8, &raw mut len) },
        AXION_E_INVALID_BUFFER,
        "sortie nulle"
    );
    assert_eq!(
        unsafe { axion_sim_clusters(ctx, 0, std::ptr::null_mut(), 0, std::ptr::null_mut()) },
        AXION_E_INVALID_BUFFER,
        "longueur nulle"
    );
    release(ctx, BufferKind::SimOut);
    release(ctx, BufferKind::Events);
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK, "arrêt équilibré");
}
