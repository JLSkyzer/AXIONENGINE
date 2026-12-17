//! T-312 (ADR-130), par l'ABI comme Java l'exerce : la description DM-08 d'un corps, portée par sa
//! definition compilée (ADR-156), lui est appliquée. Un joueur proche le garde éveillé
//! (R-612) ; une seconde simulée sépare le témoin, qui tombe, du corps à gravité
//! nulle déclarée, qui reste à sa hauteur.
//!
//! Son propre binaire : la session native est globale au processus, et les tests
//! s'y succèdent sous un verrou.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

mod common;

use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{
    opcode, AssemblyBodyEntry, CommandStreamHeader, SetParameters, ROOT_BODY,
};
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, ColliderDesc, ColliderShape};
use ax_model::dm::scene::NONE_U32;
use axion_native::abi::{
    axion_buffer_acquire, axion_buffer_release, axion_init, axion_shutdown, axion_sim_collect,
    axion_sim_submit, AxionBufferInfo, AxionCollectResult, AXION_OK, AXION_SIDE_SERVER,
};
use common::{creation, Modele};

/// L'empreinte de la definition du corps d'essai.
const DEFINITION: u64 = 0x0DEF_0000_0000_0130;

static CONTEXTE: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// Masse déclarée (`physics.mass`) du corps des essais de paramètre, en kg.
const MASSE: f32 = 100.0;

/// Impulsion des essais de paramètre, en N·s.
const IMPULSION: f32 = 100.0;

/// Position monde du corps d'essai.
const CORPS: [f64; 3] = [5.0, 10.0, -2.0];

/// Une seconde à 20 ticks par seconde.
const TICKS: u64 = 20;

fn empty_info() -> AxionBufferInfo {
    AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    }
}

fn release_buffer(ctx: u64, kind: BufferKind) {
    let mut info = empty_info();
    unsafe {
        axion_buffer_acquire(ctx, kind.as_u32(), 0, &raw mut info);
        axion_buffer_release(ctx, kind.as_u32(), info.generation);
    }
}

fn push(stream: &mut Vec<u8>, op: u32, payload: &[u8]) {
    stream.extend_from_slice(&op.to_le_bytes());
    stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    stream.extend_from_slice(payload);
    while !stream.len().is_multiple_of(8) {
        stream.push(0);
    }
}

/// Une boîte de collider, densité de l'eau.
fn box_collider() -> ColliderDesc {
    ColliderDesc {
        shape: ColliderShape::Box {
            half_extents: [0.5, 0.5, 0.5],
        },
        local: Transform::identity(),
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

/// Payload `CREATE_ASSEMBLY` du corps (7, 1), de la definition compilée sous [`DEFINITION`].
fn assembly() -> Vec<u8> {
    creation(
        Handle::new(7, 1),
        0,
        WorldTransform {
            position: CORPS,
            rotation: [0.0, 0.0, 0.0, 1.0],
        },
        DEFINITION,
        0,
        None,
    )
}

/// Un joueur, à quelques blocs du corps : il le garde éveillé (R-612).
fn joueur_proche() -> Vec<u8> {
    let mut payload = 0u64.to_le_bytes().to_vec();
    payload.extend_from_slice(&1u32.to_le_bytes());
    payload.extend_from_slice(&0u32.to_le_bytes());
    for value in [CORPS[0] + 3.0, CORPS[1], CORPS[2]] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload
}

/// Soumet et collecte un tick ; rend la position monde du premier `BodyState`.
fn tick(ctx: u64, tick: u64, commands: &[(u32, Vec<u8>)]) -> [f64; 3] {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    for (op, payload) in commands {
        push(&mut stream, *op, payload);
    }
    let mut info = empty_info();
    let code = unsafe {
        axion_buffer_acquire(
            ctx,
            BufferKind::SimIn.as_u32(),
            stream.len() as u64,
            &raw mut info,
        )
    };
    assert_eq!(code, AXION_OK, "acquire SimIn");
    let view = unsafe {
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    BufferHeader {
        kind: BufferKind::SimIn,
        generation: info.generation,
        schema_version: 0,
        payload_len: stream.len() as u64,
        element_count: u32::try_from(commands.len()).unwrap(),
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + stream.len()].copy_from_slice(&stream);
    let count = u32::try_from(commands.len()).unwrap();
    assert_eq!(unsafe { axion_sim_submit(ctx, tick, count, 0) }, AXION_OK);
    let mut result = AxionCollectResult::default();
    assert_eq!(
        unsafe { axion_sim_collect(ctx, u64::MAX, &raw mut result) },
        AXION_OK
    );
    assert_eq!(result.state_count, 1, "un corps rapporté");

    let mut out = empty_info();
    assert_eq!(
        unsafe { axion_buffer_acquire(ctx, BufferKind::SimOut.as_u32(), 0, &raw mut out) },
        AXION_OK
    );
    let out_view =
        unsafe { std::slice::from_raw_parts(out.ptr, usize::try_from(out.capacity).unwrap()) };
    // BodyState : position f64 à l'offset 8.
    let f = |offset: usize| {
        f64::from_le_bytes(
            out_view[HEADER_BYTES + offset..HEADER_BYTES + offset + 8]
                .try_into()
                .unwrap(),
        )
    };
    let position = [f(8), f(16), f(24)];
    assert_eq!(
        unsafe { axion_buffer_release(ctx, BufferKind::SimOut.as_u32(), out.generation) },
        AXION_OK
    );
    position
}

/// Crée le corps décrit par `desc` près d'un joueur, simule une seconde, et rend sa hauteur.
fn hauteur_apres_une_seconde(desc: BodyDesc) -> f64 {
    let _contexte = CONTEXTE
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    let mut ctx = 0u64;
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK, "init");
    // ADR-156 : la description du corps vient de sa definition compilée.
    assert_eq!(
        Modele::seul(vec![box_collider()], desc).inscrire(ctx, DEFINITION),
        AXION_OK
    );

    tick(
        ctx,
        1,
        &[
            (opcode::CREATE_ASSEMBLY, assembly()),
            (opcode::SET_OBSERVERS, joueur_proche()),
        ],
    );
    let mut position = CORPS;
    for t in 2..=TICKS {
        position = tick(ctx, t, &[(opcode::SET_OBSERVERS, joueur_proche())]);
    }

    release_buffer(ctx, BufferKind::SimIn);
    release_buffer(ctx, BufferKind::SimOut);
    release_buffer(ctx, BufferKind::Events);
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK, "shutdown");
    position[1]
}

#[test]
fn t312_la_description_du_corps_traverse_la_frontiere() {
    // Témoin : rien de déclaré, le corps tombe.
    let temoin = hauteur_apres_une_seconde(BodyDesc::undeclared(2));
    assert!(temoin < CORPS[1] - 1.0, "le témoin tombe, y={temoin}");
    // Gravité déclarée nulle : le même corps reste à sa hauteur.
    let flottant = hauteur_apres_une_seconde(BodyDesc {
        gravity_scale: 0.0,
        ..BodyDesc::undeclared(2)
    });
    assert!(
        (flottant - CORPS[1]).abs() < 1.0e-4,
        "gravité nulle transmise par la frontière, y={flottant}"
    );
}

/// `SET_PARAMETERS` du corps (7, 1) : la masse effective, tout le reste à sa base (NaN), sans rapport.
fn regler_la_masse(masse: f32) -> Vec<u8> {
    let mut payload = 7u32.to_le_bytes().to_vec();
    payload.extend_from_slice(&1u32.to_le_bytes());
    payload.extend_from_slice(&masse.to_le_bytes());
    while payload.len() < SetParameters::GEAR_COUNT_OFFSET {
        payload.extend_from_slice(&f32::NAN.to_le_bytes());
    }
    payload.resize(SetParameters::BYTES, 0);
    payload
}

/// Une impulsion centrale vers +X sur la racine du corps (7, 1).
fn impulsion() -> Vec<u8> {
    let mut payload = 7u32.to_le_bytes().to_vec();
    payload.extend_from_slice(&1u32.to_le_bytes());
    for value in [IMPULSION, 0.0, 0.0, 0.0, 0.0, 0.0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload.extend_from_slice(&0u32.to_le_bytes());
    payload.extend_from_slice(&ROOT_BODY.to_le_bytes());
    payload.extend_from_slice(&0u16.to_le_bytes());
    payload
}

/// Crée `modele`, sans pesanteur, le règle à `masse` s'il y a lieu, le frappe, et rend le chemin qu'il parcourt le
/// long de X en [`TICKS`] ticks.
fn chemin_apres_une_impulsion(modele: &Modele, masse: Option<f32>) -> f64 {
    let _contexte = CONTEXTE
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    let mut ctx = 0u64;
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK, "init");
    assert_eq!(modele.inscrire(ctx, DEFINITION), AXION_OK);
    let mut commandes = vec![
        (opcode::CREATE_ASSEMBLY, assembly()),
        (opcode::SET_OBSERVERS, joueur_proche()),
    ];
    if let Some(masse) = masse {
        commandes.push((opcode::SET_PARAMETERS, regler_la_masse(masse)));
    }
    tick(ctx, 1, &commandes);
    let mut position = tick(
        ctx,
        2,
        &[
            (opcode::APPLY_IMPULSE, impulsion()),
            (opcode::SET_OBSERVERS, joueur_proche()),
        ],
    );
    for t in 3..=TICKS {
        position = tick(ctx, t, &[(opcode::SET_OBSERVERS, joueur_proche())]);
    }
    release_buffer(ctx, BufferKind::SimIn);
    release_buffer(ctx, BufferKind::SimOut);
    release_buffer(ctx, BufferKind::Events);
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK, "shutdown");
    position[0] - CORPS[0]
}

#[test]
fn cap34_la_masse_reglee_d_une_assembly_d_un_seul_corps_atteint_la_physique() {
    // ADR-167 D6, ADR-176 D2 : `SET_PARAMETERS` porte la masse effective. Comme Java l'écrit, `DEFN` donne la masse
    // de l'assembly en tête et dans la description de son corps. Portée de 100 à 400 kg, la même impulsion doit la
    // mener quatre fois moins loin — sans `bodies`, ou avec un seul corps déclaré.
    let seul = Modele {
        assembly_mass: MASSE,
        ..Modele::seul(
            vec![box_collider()],
            BodyDesc {
                mass: MASSE,
                gravity_scale: 0.0,
                ..BodyDesc::undeclared(2)
            },
        )
    };
    let declare = Modele {
        bodies: vec![AssemblyBodyEntry {
            desc: seul.physics,
            root_node: NONE_U32,
        }],
        ..seul.clone()
    };
    for (nom, modele) in [("sans `bodies`", &seul), ("un corps déclaré", &declare)] {
        let temoin = chemin_apres_une_impulsion(modele, None);
        assert!(temoin > 0.5, "{nom} : le témoin avance, {temoin} m");
        let lourd = chemin_apres_une_impulsion(modele, Some(4.0 * MASSE));
        assert!(
            (lourd - temoin / 4.0).abs() < 1e-2 * temoin,
            "{nom} : quatre fois la masse, quatre fois moins de chemin : {lourd} m contre {temoin} m"
        );
    }
}
