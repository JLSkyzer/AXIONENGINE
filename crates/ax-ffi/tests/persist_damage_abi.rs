//! La santé, les étapes et les énergies d'une part traversent la sauvegarde par l'ABI (ADR-241, T-1470) : une definition au `DEFN`
//! 15 porte son profil de dommage, un impact abîme la part, `axion_deform_snapshot_write` écrit l'état exact derrière l'instantané,
//! et `axion_deform_snapshot_apply` (portée 2) le rend à une autre assembly.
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
    axion_asset_load, axion_asset_unload, axion_definition_compile, axion_deform_snapshot_apply,
    axion_deform_snapshot_write, axion_init, axion_shutdown, axion_sim_collect, axion_sim_submit,
    AxionCollectResult, AXION_OK, AXION_SECTION_ANIM, AXION_SECTION_NODE, AXION_SECTION_PHYS,
    AXION_SIDE_SERVER,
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

fn raw(handle: Handle) -> u64 {
    u64::from(handle.index) | u64::from(handle.generation) << 32
}

/// L'octet de portée d'un instantané : 2, « relu par nom », celui d'une sauvegarde (ADR-241 D2).
const SCOPE_BY_NAME: u8 = 2;

/// T-1470 — la santé, l'étape et les énergies d'une part traversent la sauvegarde telles quelles, en nombres complets : ce que
/// l'ABI écrit derrière l'instantané, une autre assembly de la même definition le relit, et le réseau n'en lit rien (INV-17).
#[test]
fn t1470_la_sante_les_etapes_et_les_energies_traversent_la_sauvegarde() {
    let mut ctx = 0u64;
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK, "init");
    assert_eq!(inscrire(ctx, &boite(), Vec::new()).0, AXION_OK);
    let sources: Vec<Handle> = (0..4)
        .map(|rang| Handle {
            index: 20 + rang,
            generation: 1,
        })
        .collect();
    let creations: Vec<(u32, Vec<u8>)> = sources
        .iter()
        .map(|handle| {
            let spawn = WorldTransform {
                position: [f64::from(handle.index) * 10.0, 10.0, -2.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            (
                opcode::CREATE_ASSEMBLY,
                creation(*handle, 0, spawn, DEFINITION, 0, None),
            )
        })
        .collect();
    tick(ctx, &creations, &[]);
    let (saved, restored, network, unknown) = (sources[0], sources[1], sources[2], sources[3]);
    // 6 · 10⁵ J sur une part de 100 points : la moitié est gardée, 60 points à 5 000 J le point, il reste 0,4.
    let frappe = ExternalImpact {
        assembly: saved,
        point: [f64::from(saved.index) * 10.0, 10.5, -2.0],
        ..coup(6.0e5)
    };
    tick(ctx, &[], &[frappe]);
    let (health, energies) = context::with(ctx, false, |session| {
        (
            session
                .physics()
                .part_health(saved)
                .expect("dommage déclaré"),
            session
                .physics()
                .part_energies(saved, 0)
                .expect("part connue"),
        )
    })
    .unwrap();
    assert!((health[0].0 - 0.4).abs() < 1.0e-3, "{health:?}");
    assert!(
        energies.0.max(energies.1) > 65_504.0,
        "bien au-delà d'un demi-flottant : {energies:?}"
    );

    // L'écriture : un instantané sans région, puis la section de parts, « AXPD » en dernier.
    let mut size = 0u32;
    assert_eq!(
        unsafe { axion_deform_snapshot_write(ctx, raw(saved), &raw mut size) },
        AXION_OK
    );
    let out = acquerir(ctx, BufferKind::NetOut, 0);
    let view =
        unsafe { std::slice::from_raw_parts(out.ptr, usize::try_from(out.capacity).unwrap()) };
    let mut blob = view[HEADER_BYTES..HEADER_BYTES + size as usize].to_vec();
    relacher(ctx, out);
    assert_eq!(&blob[..4], &[2, 0, 0, 0], "version 2, aucune région");
    assert_eq!(&blob[blob.len() - 4..], b"AXPD");
    assert_eq!(blob.len(), 4 + 2 + 24 + 8, "une part de 24 octets");

    let relire = |handle: Handle, blob: &[u8]| unsafe {
        axion_deform_snapshot_apply(ctx, raw(handle), blob.as_ptr(), blob.len())
    };
    let sante = |handle: Handle| {
        context::with(ctx, false, |session| {
            (
                session.physics().part_health(handle).unwrap()[0],
                session.physics().part_energies(handle, 0).unwrap(),
            )
        })
        .unwrap()
    };
    // Le réseau (portée 0) ne relit pas la santé : le client ne la tient pas ; sans région, il n'a rien à relire.
    assert_ne!(relire(network, &blob), AXION_OK);
    assert_eq!(sante(network).0, (1.0, 0), "la santé reste au serveur");
    // La sauvegarde (portée 2) la rend telle quelle.
    blob[1] = SCOPE_BY_NAME;
    assert_eq!(relire(restored, &blob), AXION_OK);
    assert_eq!(
        sante(restored),
        sante(saved),
        "au bit près : santé, étape, énergies"
    );
    assert_eq!(sante(restored).1, energies);
    // Un instantané sans région d'une autre forme, ou une assembly inconnue, est refusé sans rien changer.
    assert_ne!(relire(unknown, &[2, 2, 1, 0]), AXION_OK);
    assert_eq!(sante(unknown).0, (1.0, 0));
    let inconnue = Handle {
        index: 90,
        generation: 1,
    };
    assert_ne!(relire(inconnue, &blob), AXION_OK);
    // Une section abîmée n'est pas prise pour une section : l'instantané est jugé tel quel, et refusé.
    let mut abime = blob.clone();
    let fin = abime.len();
    abime[fin - 8] ^= 0x7F;
    assert_ne!(relire(unknown, &abime), AXION_OK);
    assert_eq!(sante(unknown).0, (1.0, 0));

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
