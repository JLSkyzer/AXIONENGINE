//! T-950 — la porte du jalon : une porte de tôle frappée se déforme, et la poignée qu'elle porte à fleur de peau n'est plus où
//! elle était — un désalignement mesuré par `axion_follow_read` (CAP-124, ADR-242). Une porte voisine, non frappée, garde sa
//! poignée en place. Par la vraie frontière : `porte_tole.gltf` compilé par la chaîne d'assets, un `ExternalImpact`
//! d'`IMPACT_IN`, comme `DamageIntake` et l'API en envoient.
//!
//! T-1653 — la même porte sans node collider, son collider étant celui de l'asset entier (`collision.mode` = `auto_box`) : le
//! même coup doit la creuser de même.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/choc.rs"]
mod choc;
mod common;

use ax_asset::collider::ColliderMode;
use ax_asset::compile::{compile, CompileOptions};
use ax_asset::import::{ImportLimits, SourceFormat};
use ax_asset::options::AssetOptions;
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::definition::{reference_category, Definition, DefinitionRef};
use ax_model::dm::follow::{follow_flags, FollowDesc};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{impact_flags, ExternalImpact, ImpactOrigin};
use ax_model::dm::physics::BodyDesc;
use ax_model::dm::scene::name_hash;
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_follow_read, axion_init, axion_sim_collect, axion_sim_submit, AxionBufferInfo,
    AxionCollectResult, AXION_OK, AXION_SECTION_NODE, AXION_SECTION_PHYS, AXION_SIDE_SERVER,
};
use std::sync::OnceLock;

const ASSET: u64 = 0x0A51_0000_0000_0950;
const DEFINITION: u64 = 0x0DEF_0000_0000_0950;
/// La même porte sans node collider.
const ASSET_SANS: u64 = 0x0A51_0000_0000_1653;
const DEFINITION_SANS: u64 = 0x0DEF_0000_0000_1653;

fn porte(nom: &str, asset_id: u64, authored: AssetOptions) -> Vec<u8> {
    let path = format!(
        "{}/../../content/test/axion/models/test/{nom}.gltf",
        env!("CARGO_MANIFEST_DIR")
    );
    let source = std::fs::read(&path).unwrap_or_else(|error| panic!("{path} : {error}"));
    let options = CompileOptions {
        asset_id,
        source_hash: 1,
        limits: ImportLimits::new(1 << 24),
        dynamic_body: true,
        authored,
    };
    compile(&source, SourceFormat::Gltf, &options, |_| None)
        .expect("compilation")
        .bytes
}

/// Le `DEFN` : la porte est une part de tôle qui a de la santé ; la poignée suit la tôle.
fn defn() -> Vec<u8> {
    let bytes = choc::defn(BodyDesc::undeclared(1), &[("porte", choc::TOLE, 1.0e6)]);
    let mut definition = Definition::read_le(&bytes).expect("DEFN lisible");
    let rank = u32::try_from(definition.refs.len()).expect("rang");
    definition.refs.push(DefinitionRef {
        name_hash: name_hash("poignee"),
        category: reference_category::NODE,
    });
    definition.follow = Some(FollowDesc {
        flags: follow_flags::DRAG,
        drag_gain: 2.0,
        drag_max: 1.0,
        nodes: vec![rank],
    });
    let mut bytes = Vec::new();
    definition.write_le(&mut bytes);
    bytes
}

/// Charge la porte et compile sa definition ; un refus dit pourquoi.
fn inscrire(ctx: u64, asset_id: u64, definition: u64, modele: &[u8]) {
    let input = common::ecrire(ctx, modele);
    let mut asset = Handle::ABSENT;
    // SAFETY: `asset` est local.
    let code = unsafe {
        axion_asset_load(
            ctx,
            asset_id,
            AXION_SECTION_NODE | AXION_SECTION_PHYS,
            &raw mut asset,
        )
    };
    common::relacher(ctx, input);
    assert_eq!(code, AXION_OK);
    let bytes = defn();
    let input = common::ecrire(ctx, &bytes);
    let mut size = u64::MAX;
    // SAFETY: `size` est local.
    let code = unsafe {
        axion_definition_compile(ctx, definition, asset, bytes.len() as u64, &raw mut size)
    };
    common::relacher(ctx, input);
    let output = common::acquerir(ctx, BufferKind::AssetOut, 0);
    // SAFETY: le tampon est acquis, et la vue meurt avant qu'il ne soit rendu.
    let view = unsafe {
        std::slice::from_raw_parts(output.ptr, usize::try_from(output.capacity).unwrap())
    };
    let answer = &view[HEADER_BYTES..HEADER_BYTES + usize::try_from(size).unwrap()];
    assert_eq!(code, AXION_OK, "{}", String::from_utf8_lossy(answer));
    common::relacher(ctx, output);
    // SAFETY: aucun pointeur.
    assert_eq!(unsafe { axion_asset_unload(ctx, asset) }, AXION_OK);
}

fn frapper(ctx: u64, impact: &ExternalImpact) {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    choc::put(ctx, &stream, 0);
    let mut bytes = Vec::new();
    impact.write_le(&mut bytes);
    let mut info = AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    };
    // SAFETY: `info` est local ; le tampon vit autant que la session, et la vue meurt avec cette fonction.
    let view = unsafe {
        let code = axion_buffer_acquire(
            ctx,
            BufferKind::ImpactIn.as_u32(),
            bytes.len() as u64,
            &raw mut info,
        );
        assert_eq!(code, AXION_OK);
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    BufferHeader {
        kind: BufferKind::ImpactIn,
        generation: info.generation,
        schema_version: 1,
        payload_len: bytes.len() as u64,
        element_count: 1,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(&bytes);
    let mut result = AxionCollectResult::default();
    // SAFETY: `result` est une variable locale.
    unsafe {
        assert_eq!(axion_sim_submit(ctx, 1, 0, 1), AXION_OK);
        assert_eq!(axion_sim_collect(ctx, u64::MAX, &raw mut result), AXION_OK);
    }
}

/// La version du bloc de suivi et le décalage du seul node qui suit, en mètres.
fn suivi(ctx: u64, handle: Handle) -> (u32, [f32; 3]) {
    let raw = u64::from(handle.index) | u64::from(handle.generation) << 32;
    let mut bytes = [0u8; 4096];
    let mut length = 0usize;
    // SAFETY: `bytes` et `length` sont des variables locales.
    let code = unsafe {
        axion_follow_read(
            ctx,
            raw,
            0,
            bytes.as_mut_ptr(),
            bytes.len(),
            &raw mut length,
        )
    };
    assert_eq!(code, AXION_OK);
    let word = |at: usize| <[u8; 4]>::try_from(&bytes[at..at + 4]).expect("mot");
    assert_eq!(u16::from_le_bytes([bytes[4], bytes[5]]), 1, "un node suit");
    // Après l'en-tête de 16 octets : le rang du node, puis son décalage.
    let offset = [20, 24, 28].map(|at| f32::from_le_bytes(word(at)));
    (u32::from_le_bytes(word(0)), offset)
}

/// Un coup d'un kilojoule sur la face avant de la porte du rang `rang`, à la place de sa poignée.
fn coup(assembly: Handle, rang: usize) -> ExternalImpact {
    ExternalImpact {
        assembly,
        point: [rang as f64 * 10.0 + 0.15, 100.66, 0.025],
        normal: [0.0, 0.0, 1.0],
        energy: 1.0e3,
        contact_area: 0.0,
        effective_mass: 0.0,
        source_id: u16::MAX,
        origin: ImpactOrigin::Api as u8,
        flags: impact_flags::BLUNT,
        author: 0,
    }
}

fn profondeur(ctx: u64, handle: Handle) -> f32 {
    choc::creux(&choc::champs(ctx, handle))
        .iter()
        .map(|(_, depth, _)| *depth)
        .fold(0.0, f32::max)
}

/// Les trois portes, chacune frappée ou non, jouées une fois : la session native est globale au processus.
struct Portes {
    frappee: (f32, (u32, [f32; 3])),
    voisine: (u32, [f32; 3]),
    sans_collider: (f32, f32),
}

fn portes() -> &'static Portes {
    static PORTES: OnceLock<Portes> = OnceLock::new();
    PORTES.get_or_init(|| {
        let mut ctx = 0u64;
        // SAFETY: configuration absente, `ctx` local.
        let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
        assert_eq!(code, AXION_OK);
        let avec = porte("porte_tole", ASSET, AssetOptions::DEFAULT);
        inscrire(ctx, ASSET, DEFINITION, &avec);
        let sans = porte(
            "porte_tole_sans_collider",
            ASSET_SANS,
            AssetOptions::with_collider_mode(ColliderMode::AutoBox),
        );
        inscrire(ctx, ASSET_SANS, DEFINITION_SANS, &sans);

        let handles = [Handle::new(1, 1), Handle::new(2, 1), Handle::new(3, 1)];
        let mut commands = vec![choc::materiaux()];
        for (rang, definition) in [DEFINITION, DEFINITION, DEFINITION_SANS]
            .into_iter()
            .enumerate()
        {
            let spawn = WorldTransform {
                position: [rang as f64 * 10.0, 100.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            commands.push((
                opcode::CREATE_ASSEMBLY,
                common::creation(handles[rang], 0, spawn, definition, 0, None),
            ));
        }
        commands.push(choc::joueurs(3));
        choc::tick(ctx, &commands);
        choc::tick(ctx, &[]);
        assert_eq!(suivi(ctx, handles[0]), (0, [0.0; 3]), "intacte");

        frapper(ctx, &coup(handles[0], 0));
        choc::tick(ctx, &[]);
        frapper(ctx, &coup(handles[2], 2));
        for _ in 0..3 {
            choc::tick(ctx, &[]);
        }
        let sante = axion_native::context::with(ctx, false, |session| {
            session.physics().part_health(handles[2])
        })
        .expect("session")
        .expect("parts")[0]
            .0;
        Portes {
            frappee: (profondeur(ctx, handles[0]), suivi(ctx, handles[0])),
            voisine: suivi(ctx, handles[1]),
            sans_collider: (sante, profondeur(ctx, handles[2])),
        }
    })
}

#[test]
fn t950_une_porte_frappee_desaligne_ce_qu_elle_porte() {
    let (creux, (version, offset)) = portes().frappee;
    let ecart = choc::longueur(offset);
    println!("T-950 : creux {creux} m, poignée déplacée de {offset:?} ({ecart} m)");
    assert!(creux > 0.01, "la tôle de la porte se déforme : {creux} m");
    assert_ne!(version, 0);
    assert!(ecart > 0.005, "la poignée est désalignée : {offset:?}");
    assert!(offset[2] < 0.0, "enfoncée vers l'intérieur : {offset:?}");
    assert_eq!(
        portes().voisine,
        (0, [0.0; 3]),
        "la porte voisine est intacte"
    );
}

#[test]
fn t1653_un_coup_creuse_aussi_une_porte_au_collider_d_asset_entier() {
    let (sante, creux) = portes().sans_collider;
    println!("T-1653 : santé {sante}, creux {creux} m");
    assert!(sante < 1.0, "le coup atteint la part : santé {sante}");
    assert!(
        creux > 0.01,
        "et creuse sa tôle comme avec un node collider : santé {sante}, creux {creux} m"
    );
}
