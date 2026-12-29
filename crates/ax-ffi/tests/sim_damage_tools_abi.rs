//! Les outils du dommage par l'ABI, comme Java les exerce (ADR-243 D3, D4, T-1503) : `SET_DAMAGE_GATE` (169) refuse ou réduit
//! l'énergie des impacts d'une assembly pour un tick, `SET_DAMAGE_SCALES` (170) règle bosses, santé et arrachement d'une
//! dimension, et ce qui est hors de ses bornes est refusé sans rien changer (ABI 84).
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

mod common;

use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::damage::{DamageDesc, DamageZoneDesc, PartDamageDesc};
use ax_model::dm::definition::{Definition, DefinitionPart};
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{impact_flags, ExternalImpact, ImpactOrigin};
use ax_model::dm::physics::{BodyDesc, ColliderDesc, ColliderShape};
use ax_model::dm::scene::NO_PARENT;
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_definition_compile, axion_init, axion_shutdown,
    axion_sim_collect, axion_sim_submit, AxionCollectResult, AXION_OK, AXION_SECTION_ANIM,
    AXION_SECTION_NODE, AXION_SECTION_PHYS, AXION_SIDE_SERVER,
};
use axion_native::context;
use common::{acquerir, creation, ecrire, noeud, relacher, Modele};

const DEFINITION: u64 = 0x0DEF_0000_0000_0236;
const ASSEMBLY: Handle = Handle {
    index: 7,
    generation: 1,
};

fn boite() -> Modele {
    let collider = ColliderDesc {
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
    };
    Modele {
        nodes: vec![noeud("boite", NO_PARENT, Transform::identity(), 0)],
        names: vec!["boite".to_owned()],
        parts: vec![DefinitionPart {
            root: 0,
            material: u16::MAX,
            flags: 0,
        }],
        ..Modele::seul(vec![collider], BodyDesc::undeclared(2))
    }
}

/// La definition de la boîte, avec la section de dommage : une part de 100 points de vie, aux seuils par défaut.
fn defn_avec_dommage(modele: &Modele, zones: Vec<DamageZoneDesc>) -> Vec<u8> {
    let mut definition = Definition::read_le(&modele.defn()).expect("DEFN lisible");
    definition.damage = Some(DamageDesc {
        zones,
        parts: vec![PartDamageDesc {
            max_health: 100.0,
            propagation: 0.0,
            scratched: 0.95,
            damaged: 0.65,
            heavy: 0.30,
        }],
    });
    let mut bytes = Vec::new();
    definition.write_le(&mut bytes);
    bytes
}

/// Compile la definition de la boîte ; rend le code et ce que la compilation a rendu (la liste des refus, le cas échéant).
fn inscrire(ctx: u64, modele: &Modele, zones: Vec<DamageZoneDesc>) -> (i32, String) {
    let asset_id = DEFINITION ^ 0x0A55_E700_0000_0000;
    let entree = ecrire(ctx, &modele.a3d(asset_id));
    let mut handle = Handle::ABSENT;
    let charge = unsafe {
        axion_asset_load(
            ctx,
            asset_id,
            AXION_SECTION_NODE | AXION_SECTION_PHYS | AXION_SECTION_ANIM,
            &raw mut handle,
        )
    };
    relacher(ctx, entree);
    assert_eq!(charge, AXION_OK, "l'asset se charge");
    let defn = defn_avec_dommage(modele, zones);
    let entree = ecrire(ctx, &defn);
    let mut size = u64::MAX;
    let code = unsafe {
        axion_definition_compile(ctx, DEFINITION, handle, defn.len() as u64, &raw mut size)
    };
    relacher(ctx, entree);
    let mut rendu = String::new();
    if size != u64::MAX {
        let sortie = acquerir(ctx, BufferKind::AssetOut, 0);
        let vue = unsafe {
            std::slice::from_raw_parts(sortie.ptr, usize::try_from(sortie.capacity).unwrap())
        };
        let fin = (HEADER_BYTES + usize::try_from(size).unwrap()).min(vue.len());
        rendu = String::from_utf8_lossy(&vue[HEADER_BYTES..fin]).into_owned();
        relacher(ctx, sortie);
    }
    assert_eq!(unsafe { axion_asset_unload(ctx, handle) }, AXION_OK);
    (code, rendu)
}

/// Un tick : `commands` dans `SIM_IN`, `impacts` dans `IMPACT_IN`.
fn tick(ctx: u64, commands: &[(u32, Vec<u8>)], impacts: &[ExternalImpact]) {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    for (op, payload) in commands {
        stream.extend_from_slice(&op.to_le_bytes());
        stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        stream.extend_from_slice(payload);
        while !stream.len().is_multiple_of(8) {
            stream.push(0);
        }
    }
    let info = acquerir(ctx, BufferKind::SimIn, stream.len() as u64);
    let view = unsafe {
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    BufferHeader {
        kind: BufferKind::SimIn,
        generation: info.generation,
        schema_version: 0,
        payload_len: stream.len() as u64,
        element_count: commands.len() as u32,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + stream.len()].copy_from_slice(&stream);
    if !impacts.is_empty() {
        let mut bytes = Vec::new();
        for impact in impacts {
            impact.write_le(&mut bytes);
        }
        let info = acquerir(ctx, BufferKind::ImpactIn, bytes.len() as u64);
        let view = unsafe {
            std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
        };
        BufferHeader {
            kind: BufferKind::ImpactIn,
            generation: info.generation,
            schema_version: 1,
            payload_len: bytes.len() as u64,
            element_count: impacts.len() as u32,
            crc32c: 0,
        }
        .write(view);
        view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(&bytes);
    }
    let code = unsafe {
        axion_sim_submit(
            ctx,
            1,
            u32::try_from(commands.len()).unwrap(),
            u32::try_from(impacts.len()).unwrap(),
        )
    };
    assert_eq!(code, AXION_OK, "submit");
    let mut result = AxionCollectResult::default();
    assert_eq!(
        unsafe { axion_sim_collect(ctx, u64::MAX, &raw mut result) },
        AXION_OK,
        "collect"
    );
}

fn coup(energy: f32) -> ExternalImpact {
    ExternalImpact {
        assembly: ASSEMBLY,
        point: [5.0, 10.5, -2.0],
        normal: [0.0, 1.0, 0.0],
        energy,
        contact_area: 0.0,
        effective_mass: 0.0,
        source_id: u16::MAX,
        origin: ImpactOrigin::Api as u8,
        flags: impact_flags::BLUNT,
        author: 9,
    }
}

/// Le payload de `SET_DAMAGE_GATE` : l'assembly de test et un facteur.
fn gate(factor: f32) -> (u32, Vec<u8>) {
    let mut payload = Vec::new();
    payload.extend_from_slice(&ASSEMBLY.index.to_le_bytes());
    payload.extend_from_slice(&ASSEMBLY.generation.to_le_bytes());
    payload.extend_from_slice(&factor.to_le_bytes());
    payload.extend_from_slice(&0u32.to_le_bytes());
    (opcode::SET_DAMAGE_GATE, payload)
}

/// Le payload de `SET_DAMAGE_SCALES` : une dimension et ses trois multiplicateurs.
fn scales(dimension: u64, deform: f32, health: f32, tear: f32) -> (u32, Vec<u8>) {
    let mut payload = Vec::new();
    payload.extend_from_slice(&dimension.to_le_bytes());
    for value in [deform, health, tear] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload.extend_from_slice(&0u32.to_le_bytes());
    (opcode::SET_DAMAGE_SCALES, payload)
}

#[test]
fn t1503_le_jugement_et_les_multiplicateurs_passent_la_frontiere_et_les_refus_ne_changent_rien() {
    let mut ctx = 0u64;
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK, "init");
    assert_eq!(inscrire(ctx, &boite(), Vec::new()).0, AXION_OK);
    let spawn = WorldTransform {
        position: [5.0, 10.0, -2.0],
        rotation: [0.0, 0.0, 0.0, 1.0],
    };
    tick(
        ctx,
        &[(
            opcode::CREATE_ASSEMBLY,
            creation(ASSEMBLY, 0, spawn, DEFINITION, 0, None),
        )],
        &[],
    );
    let santé = |ctx| {
        context::with(ctx, false, |session| {
            session.physics().part_health(ASSEMBLY)
        })
        .unwrap()
        .expect("l'assembly a un profil de dommage")[0]
            .0
    };
    assert_eq!(santé(ctx), 1.0);
    // 200 000 J gardent 100 000 J au matériau par défaut : 20 points sur 100 sans jugement. Refusé : rien.
    tick(ctx, &[gate(0.0)], &[coup(2.0e5)]);
    assert_eq!(santé(ctx), 1.0, "un jugement de 0 refuse l'impact");
    // Réduit de moitié : 10 points.
    tick(ctx, &[gate(0.5)], &[coup(2.0e5)]);
    assert!((santé(ctx) - 0.9).abs() < 1.0e-3, "{}", santé(ctx));
    // Un jugement ne vaut que pour son tick : le coup suivant, sans lui, perd 20 points.
    tick(ctx, &[], &[coup(2.0e5)]);
    assert!((santé(ctx) - 0.7).abs() < 1.0e-3, "{}", santé(ctx));
    // La santé de la dimension 0 réglée à 0,5 : 10 points de moins pour le même coup.
    tick(ctx, &[scales(0, 1.0, 0.5, 1.0)], &[coup(2.0e5)]);
    assert!((santé(ctx) - 0.6).abs() < 1.0e-3, "{}", santé(ctx));
    // Un réglage d'une autre dimension ne touche pas celle-ci.
    tick(ctx, &[scales(9, 1.0, 0.0, 1.0)], &[coup(2.0e5)]);
    assert!((santé(ctx) - 0.5).abs() < 1.0e-3, "{}", santé(ctx));
    // Hors bornes : refusés, le réglage d'avant reste, le jugement reste neutre.
    tick(
        ctx,
        &[scales(0, 1.0, 99.0, 1.0), gate(2.0), gate(f32::NAN)],
        &[coup(2.0e5)],
    );
    assert!((santé(ctx) - 0.4).abs() < 1.0e-3, "{}", santé(ctx));
    // Retour à 1, 1, 1 : le coup perd de nouveau 20 points.
    tick(ctx, &[scales(0, 1.0, 1.0, 1.0)], &[coup(2.0e5)]);
    assert!((santé(ctx) - 0.2).abs() < 1.0e-3, "{}", santé(ctx));
    for kind in [
        BufferKind::SimIn,
        BufferKind::ImpactIn,
        BufferKind::SimOut,
        BufferKind::Events,
    ] {
        relacher(ctx, acquerir(ctx, kind, 0));
    }
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK, "arrêt équilibré");
}
