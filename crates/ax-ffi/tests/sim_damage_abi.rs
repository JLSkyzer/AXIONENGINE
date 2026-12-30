//! C-35 par l'ABI, comme Java l'exerce (ADR-236 D6, D7, D9, T-1377) : une definition au `DEFN` 15 porte son profil de dommage,
//! `IMPACT_IN` est lu au `submit` (ABI 83), l'impact abîme la part, et `SIM_OUT` 26 rapporte la santé en dernière section.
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
use ax_model::dm::scene::{NONE_U16, NONE_U32, NO_PARENT};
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

/// Le rapport de la part `part` de l'assembly de test dans `SIM_OUT`, avec les 32 octets de compteurs qui le précèdent : la
/// section du dommage suit celles de l'état, des emprises, des pattes, des chenilles et des impacts, dont la place dépend de ce
/// que la scène porte ; on la retrouve à la signature de son premier rapport (handle, part, étape d'avant et d'après).
fn section_du_dommage(ctx: u64, part: u16, avant: u8, apres: u8) -> Vec<u8> {
    let out = acquerir(ctx, BufferKind::SimOut, 0);
    let view =
        unsafe { std::slice::from_raw_parts(out.ptr, usize::try_from(out.capacity).unwrap()) };
    let header = BufferHeader::read(view).expect("en-tête SIM_OUT");
    assert_eq!(
        header.schema_version, 27,
        "SIM_OUT porte le dommage depuis le schéma 26"
    );
    let mut signature = Vec::new();
    signature.extend_from_slice(&ASSEMBLY.index.to_le_bytes());
    signature.extend_from_slice(&ASSEMBLY.generation.to_le_bytes());
    signature.extend_from_slice(&part.to_le_bytes());
    signature.extend_from_slice(&[avant, apres]);
    let at = view[HEADER_BYTES + 32..]
        .windows(signature.len())
        .position(|window| window == signature)
        .map(|rank| rank + HEADER_BYTES + 32)
        .expect("le rapport de la part est dans SIM_OUT");
    let section = view[at - 32..at + 40].to_vec();
    relacher(ctx, out);
    section
}

#[test]
fn t1377_un_impact_de_impact_in_abime_la_part_et_sim_out_26_le_rapporte() {
    let mut ctx = 0u64;
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK, "init");
    // T-1361 (suite) : une zone qui ne se situe que par une région que l'asset n'a pas est refusée, nommée, jamais ignorée.
    let region_seule = DamageZoneDesc {
        node: NONE_U32,
        part: NONE_U16,
        parent: NONE_U16,
        multiplier: 2.0,
        deform_multiplier: 1.0,
        region_hash: 0x0123_4567_89AB_CDEF,
    };
    let (code, rendu) = inscrire(ctx, &boite(), vec![region_seule]);
    assert_ne!(
        code, AXION_OK,
        "la région de la zone n'est pas dans l'asset"
    );
    assert!(
        rendu.contains("ne se situe que par une région"),
        "le refus nomme la zone : {rendu:?}"
    );
    assert_eq!(
        inscrire(ctx, &boite(), Vec::new()).0,
        AXION_OK,
        "le DEFN 15 et sa section de dommage se compilent"
    );
    let spawn = WorldTransform {
        position: [5.0, 10.0, -2.0],
        rotation: [0.0, 0.0, 0.0, 1.0],
    };
    // Le tick de création : rien à rapporter. La gravité par défaut ne touche pas une boîte en chute libre.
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
        .expect("l'assembly a un profil de dommage")
    };
    assert_eq!(santé(ctx)[0], (1.0, 0), "intacte à la création");

    // 200 000 J, dont le matériau par défaut garde la moitié (`energy_absorption` 0,5) : 100 000 J sur 100 points à 5 000 J le
    // point, 20 points, il reste 0,8.
    tick(ctx, &[], &[coup(2.0e5)]);
    let apres = santé(ctx);
    assert!((apres[0].0 - 0.8).abs() < 1.0e-3, "{apres:?}");
    assert_eq!(apres[0].1, 1, "éraflée");
    let section = section_du_dommage(ctx, 0, 0, 1);
    assert_eq!(
        u32::from_le_bytes(section[0..4].try_into().unwrap()),
        1,
        "un rapport"
    );
    let rapport = &section[32..];
    assert_eq!(
        u32::from_le_bytes(rapport[0..4].try_into().unwrap()),
        7,
        "l'assembly"
    );
    assert_eq!(
        u16::from_le_bytes(rapport[8..10].try_into().unwrap()),
        0,
        "la part"
    );
    assert_eq!((rapport[10], rapport[11]), (0, 1), "de intacte à éraflée");
    let sante_rapportee = f32::from_le_bytes(rapport[12..16].try_into().unwrap());
    assert!((sante_rapportee - 0.8).abs() < 1.0e-3, "{sante_rapportee}");
    assert_eq!(
        u32::from_le_bytes(rapport[32..36].try_into().unwrap()),
        9,
        "l'auteur"
    );

    // Un tampon plus court que l'annonce est refusé en entier : aucun impact de plus.
    let info = acquerir(ctx, BufferKind::ImpactIn, 64);
    let view = unsafe {
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    BufferHeader {
        kind: BufferKind::ImpactIn,
        generation: info.generation,
        schema_version: 1,
        payload_len: 64,
        element_count: 1,
        crc32c: 0,
    }
    .write(view);
    let refus = unsafe { axion_sim_submit(ctx, 1, 0, 1_000_000) };
    assert_ne!(refus, AXION_OK, "l'annonce dépasse le tampon");
    relacher(ctx, info);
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
