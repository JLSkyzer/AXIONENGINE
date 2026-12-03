//! ADR-192 D6 : le profil de qualité remis par `axion_set_quality` borne les palettes d'os du rendu (table
//! 24.2) sous `render.max_skinned_instances`, et le skinning CPU (Q-0) ne garde que ce plafond.
//!
//! Vingt bras à deux os, tous devant la caméra. Un seul test, son propre binaire : la session native est
//! globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "../../ax-asset/tests/modeles_animes/mod.rs"]
mod modeles_animes;

use ax_asset::compile::{compile, CompileOptions};
use ax_asset::import::{ImportLimits, SourceFormat};
use ax_asset::options::AssetOptions;
use ax_math::{Mat4, Quat, Vec3};
use ax_model::buffer::{BufferKind, HEADER_BYTES};
use ax_model::dm::animation::anim_action;
use ax_model::dm::handle::Handle;
use ax_model::dm::quality::QualityProfile;
use ax_render_prep::{Camera, Candidate};
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_buffer_release, axion_init,
    axion_render_animate, axion_render_prepare, axion_render_release, axion_set_quality,
    axion_shutdown, AxionBufferInfo, AxionRenderResult, AXION_E_INVALID_BUFFER, AXION_OK,
    AXION_SECTION_GEOM, AXION_SECTION_NODE, AXION_SIDE_CLIENT,
};
use axion_native::render::{IN_FRAME_HEADER, OUT_HEADER};

const ASSET_ID: u64 = 0x0A51_0C0B_E000_0192;
const BRAS: u32 = 20;

fn acquire(ctx: u64, kind: BufferKind, min: u64) -> AxionBufferInfo {
    let mut out = AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    };
    let code = unsafe { axion_buffer_acquire(ctx, kind.as_u32(), min, &raw mut out) };
    assert_eq!(code, AXION_OK, "acquisition de {kind:?}");
    out
}

fn view(buffer: &AxionBufferInfo) -> &'static mut [u8] {
    unsafe { std::slice::from_raw_parts_mut(buffer.ptr, usize::try_from(buffer.capacity).unwrap()) }
}

fn release(ctx: u64, buffer: &AxionBufferInfo) {
    assert_eq!(
        unsafe { axion_buffer_release(ctx, buffer.kind, buffer.generation) },
        AXION_OK
    );
}

/// Projection en perspective d'OpenGL, comme celle de Minecraft.
fn camera(count: u32) -> Camera {
    let (near, far) = (0.05f32, 1024.0f32);
    let f = 1.0 / (35f32.to_radians()).tan();
    let mut m = [0f32; 16];
    m[0] = f / (16.0 / 9.0);
    m[5] = f;
    m[10] = (far + near) / (near - far);
    m[11] = -1.0;
    m[14] = 2.0 * far * near / (near - far);
    Camera {
        projection: Mat4::from_cols_array(&m),
        view_rotation: Quat::IDENTITY,
        viewport_width: 1920,
        viewport_height: 1080,
        max_distance: 128.0,
        lod_bias: 0,
        quality: 2,
        candidate_count: count,
        max_instances: 0,
    }
}

/// Une commande `PLAY` du clip 0 sur la couche 0 de l'assembly `id`, au tick 0.
fn jouer(id: u32, asset: Handle) -> Vec<u8> {
    let mut out = Vec::new();
    for value in [id, 0, asset.index, asset.generation] {
        out.extend_from_slice(&value.to_le_bytes());
    }
    out.extend_from_slice(&0f64.to_le_bytes());
    for value in [anim_action::PLAY, 0, 0] {
        out.extend_from_slice(&value.to_le_bytes());
    }
    for value in [1.0f32, 0.0, 1.0] {
        out.extend_from_slice(&value.to_le_bytes());
    }
    out.extend_from_slice(&[0; 8]);
    out
}

/// Prépare une frame des vingt bras ; rend le nombre de retenus skinnés laissés au repos.
fn au_repos(ctx: u64, asset: Handle) -> u32 {
    let input = acquire(
        ctx,
        BufferKind::RenderIn,
        (IN_FRAME_HEADER + BRAS as usize * Candidate::BYTES) as u64,
    );
    let bytes = view(&input);
    bytes[HEADER_BYTES..HEADER_BYTES + 8].copy_from_slice(&20f64.to_le_bytes());
    for rang in 0..BRAS {
        let candidate = Candidate {
            id: rang + 1,
            asset: asset.index,
            generation: asset.generation,
            flags: 0,
            position: Vec3::new(0.0, 0.0, -5.0 - rang as f32),
            scale: 1.0,
            rotation: Quat::IDENTITY,
            bounds: None,
        };
        let at = HEADER_BYTES + IN_FRAME_HEADER + rang as usize * Candidate::BYTES;
        bytes[at..at + Candidate::BYTES].copy_from_slice(&candidate.to_bytes());
    }
    let mut result = AxionRenderResult::default();
    let desc = camera(BRAS).to_bytes();
    assert_eq!(
        unsafe { axion_render_prepare(ctx, desc.as_ptr(), 0.0, 1_000_000_000, &raw mut result) },
        AXION_OK
    );
    assert_eq!(result.instance_count, BRAS);
    let out = acquire(ctx, BufferKind::RenderOut, 0);
    let at = HEADER_BYTES + 20;
    assert!(at < HEADER_BYTES + OUT_HEADER);
    let capped = u32::from_le_bytes(view(&out)[at..at + 4].try_into().unwrap());
    release(ctx, &input);
    release(ctx, &out);
    assert_eq!(
        unsafe { axion_render_release(ctx, result.frame_id) },
        AXION_OK
    );
    capped
}

fn profil(ctx: u64, skinning: u8) -> i32 {
    let mut bytes = [0u8; QualityProfile::BYTES];
    bytes[6] = skinning;
    unsafe { axion_set_quality(ctx, bytes.as_ptr().cast()) }
}

#[test]
fn adr192_d6_le_profil_borne_les_palettes_du_rendu() {
    let mut ctx = 0u64;
    assert_eq!(
        unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_CLIENT, &raw mut ctx) },
        AXION_OK
    );
    let options = CompileOptions {
        asset_id: ASSET_ID,
        source_hash: 0,
        limits: ImportLimits::new(1 << 20),
        dynamic_body: true,
        authored: AssetOptions::DEFAULT,
    };
    let container = compile(
        modeles_animes::bras().as_bytes(),
        SourceFormat::Gltf,
        &options,
        |_| None,
    )
    .expect("compilation")
    .bytes;
    let asset_in = acquire(ctx, BufferKind::AssetIn, container.len() as u64);
    view(&asset_in)[HEADER_BYTES..HEADER_BYTES + container.len()].copy_from_slice(&container);
    let mut asset = Handle::ABSENT;
    assert_eq!(
        unsafe {
            axion_asset_load(
                ctx,
                ASSET_ID,
                AXION_SECTION_NODE | AXION_SECTION_GEOM,
                &raw mut asset,
            )
        },
        AXION_OK
    );
    release(ctx, &asset_in);
    let mut commandes = Vec::new();
    for id in 1..=BRAS {
        commandes.extend(jouer(id, asset));
    }
    let mut applied = 0;
    assert_eq!(
        unsafe { axion_render_animate(ctx, commandes.as_ptr(), commandes.len(), &raw mut applied) },
        AXION_OK
    );
    assert_eq!(applied, BRAS);

    assert_eq!(
        au_repos(ctx, asset),
        0,
        "avant tout profil, la configuration seule"
    );
    assert_eq!(profil(ctx, 1), AXION_OK);
    assert_eq!(au_repos(ctx, asset), 4, "Q-1 : seize palettes");
    assert_eq!(profil(ctx, 0), AXION_OK);
    assert_eq!(
        au_repos(ctx, asset),
        0,
        "Q-0, au CPU : le seul plafond de la configuration"
    );
    assert_eq!(profil(ctx, 5), AXION_E_INVALID_BUFFER, "au-delà de Q-4");
    assert_eq!(
        unsafe { axion_set_quality(ctx, std::ptr::null()) },
        AXION_E_INVALID_BUFFER
    );
    assert_eq!(au_repos(ctx, asset), 0, "un refus ne change rien");

    assert_eq!(unsafe { axion_asset_unload(ctx, asset) }, AXION_OK);
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK);
}
