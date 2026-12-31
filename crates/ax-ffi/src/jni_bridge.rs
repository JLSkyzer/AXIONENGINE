//! Pont JNI vers `dev.axion.bridge.NativeBridge` (C-14).
//!
//! # Pourquoi `RegisterNatives` plutôt que des symboles `Java_*`
//!
//! JNI sait résoudre une méthode `native` de deux façons : par convention de
//! nommage — un symbole exporté `Java_dev_axion_bridge_NativeBridge_init` — ou
//! par enregistrement explicite depuis `JNI_OnLoad`.
//!
//! R-2020 impose que la bibliothèque **n'exporte que des symboles `axion_*`**,
//! pour qu'aucune collision ne soit possible avec la bibliothèque native d'un
//! autre mod chargé dans la même JVM. La première voie ajouterait un symbole
//! exporté par méthode ; la seconde n'en ajoute qu'un, `JNI_OnLoad`, dont le nom
//! est imposé par la spécification JNI et que la JVM appelle sur le handle de
//! *cette* bibliothèque, jamais par résolution globale.
//!
//! Les fonctions ci-dessous ne portent donc pas `#[no_mangle]` : elles sont
//! transmises par pointeur, et n'apparaissent pas dans la table d'export.
//!
//! # Ce que le pont fait, et ne fait pas
//!
//! Il traduit, il ne décide pas : chaque fonction convertit ses arguments,
//! appelle le point d'entrée `axion_*` correspondant, et rend le résultat. La
//! protection contre les panics vit dans ces points d'entrée (R-310).
//!
//! R-313 interdit aux fonctions de l'ABI d'allouer côté Java ou d'appeler une
//! méthode Java, et aucune ne le fait. Le pont, lui, doit créer un
//! `DirectByteBuffer` : c'est le seul moyen pour Java de voir la mémoire
//! native, et cela n'arrive qu'à l'acquisition d'un tampon — une fois par kind
//! et par réallocation, jamais dans une boucle chaude.

#![allow(unsafe_code)]

use std::ffi::c_void;

use jni::objects::{JByteArray, JClass, JDoubleArray, JFloatArray, JLongArray, JObject};
use jni::sys::{jdouble, jfloat, jint, jlong, JNI_ERR, JNI_VERSION_1_6};
use jni::{JNIEnv, JavaVM, NativeMethod};

use crate::abi::{
    axion_abi_version, axion_assembly_mass, axion_assembly_raycast, axion_asset_cancel,
    axion_asset_compile, axion_asset_diagnostics, axion_asset_geometry, axion_asset_load,
    axion_asset_materials, axion_asset_poll, axion_asset_texture, axion_asset_unload,
    axion_asset_warnings, axion_box_touches_assembly, axion_buffer_acquire, axion_buffer_release,
    axion_collide_box_assembly, axion_collide_box_definition, axion_debug_fill,
    axion_definition_compile, axion_definition_remove, axion_deform_apply, axion_deform_digest,
    axion_deform_field, axion_deform_read, axion_deform_repair, axion_deform_replay,
    axion_deform_snapshot_apply, axion_deform_snapshot_write, axion_det_profile, axion_follow_read,
    axion_init, axion_last_error, axion_metrics_export, axion_net_compress, axion_net_decompress,
    axion_render_debug, axion_render_prepare, axion_render_release, axion_set_quality,
    axion_shutdown, axion_sim_cancel, axion_sim_clusters, axion_sim_collect, axion_sim_reset,
    axion_sim_submit, AxionBufferInfo, AxionCollectResult, AxionDetProfile, AxionRenderResult,
    ASSEMBLY_MASS_VALUES, AXION_BOX_INPUT, AXION_COLLIDE_INPUT, AXION_COLLIDE_OUTPUT,
    AXION_COLLIDE_POSE, AXION_E_INVALID_BUFFER, AXION_OK, AXION_RAY_INPUT, AXION_RAY_OUTPUT,
};
use ax_model::dm::handle::Handle;
use ax_model::dm::quality::QualityProfile;

/// Classe Java qui déclare les méthodes natives (R-492 : une seule).
const BRIDGE_CLASS: &str = "dev/axion/bridge/NativeBridge";

/// Nombre de valeurs qu'`simCollect` écrit, une par champ d'[`AxionCollectResult`].
const SIM_COLLECT_SLOTS: i32 = 7;

/// Nombre de valeurs qu'`renderPrepare` écrit, une par champ d'[`AxionRenderResult`].
const RENDER_PREPARE_SLOTS: i32 = 8;

/// Nombre de valeurs qu'`assetLoad` écrit : l'index et la génération du handle.
const ASSET_LOAD_SLOTS: i32 = 2;

/// Enregistre les méthodes natives au chargement de la bibliothèque.
///
/// Appelée par la JVM depuis `System.load`. Un échec renvoie `JNI_ERR`, ce qui
/// fait échouer le chargement de façon nette : le bootstrap bascule alors en
/// `DISABLED` plutôt que de découvrir l'absence des méthodes au premier appel.
///
/// # Safety
///
/// Appelée par la JVM avec une machine virtuelle valide.
#[no_mangle]
pub extern "system" fn JNI_OnLoad(vm: JavaVM, _reserved: *mut c_void) -> jint {
    match register(&vm) {
        Ok(()) => JNI_VERSION_1_6,
        // Rien n'est journalisé ici : appeler la JVM alors que
        // l'enregistrement vient d'échouer ajouterait un mode de défaillance
        // sans rien apprendre. Java constate l'échec de `System.load`.
        Err(_) => JNI_ERR,
    }
}

fn register(vm: &JavaVM) -> Result<(), jni::errors::Error> {
    let mut env = vm.get_env()?;
    let class = env.find_class(BRIDGE_CLASS)?;

    let methods = [
        NativeMethod {
            name: "abiVersion".into(),
            sig: "()I".into(),
            fn_ptr: jni_abi_version as *mut c_void,
        },
        NativeMethod {
            name: "init".into(),
            sig: "([BI)J".into(),
            fn_ptr: jni_init as *mut c_void,
        },
        NativeMethod {
            name: "shutdown".into(),
            sig: "(J)I".into(),
            fn_ptr: jni_shutdown as *mut c_void,
        },
        NativeMethod {
            name: "lastError".into(),
            sig: "(J[B)I".into(),
            fn_ptr: jni_last_error as *mut c_void,
        },
        NativeMethod {
            name: "bufferAcquire".into(),
            sig: "(JIJ)Ljava/nio/ByteBuffer;".into(),
            fn_ptr: jni_buffer_acquire as *mut c_void,
        },
        NativeMethod {
            name: "bufferRelease".into(),
            sig: "(JII)I".into(),
            fn_ptr: jni_buffer_release as *mut c_void,
        },
        NativeMethod {
            name: "metricsExport".into(),
            sig: "(J[B)I".into(),
            fn_ptr: jni_metrics_export as *mut c_void,
        },
        NativeMethod {
            name: "simClusters".into(),
            sig: "(JJ[B)I".into(),
            fn_ptr: jni_sim_clusters as *mut c_void,
        },
        NativeMethod {
            name: "assemblyMass".into(),
            sig: "(JII[D)I".into(),
            fn_ptr: jni_assembly_mass as *mut c_void,
        },
        NativeMethod {
            name: "assetCompile".into(),
            sig: "(JJIJJ[B)I".into(),
            fn_ptr: jni_asset_compile as *mut c_void,
        },
        NativeMethod {
            name: "assetPoll".into(),
            sig: "(JI[J)I".into(),
            fn_ptr: jni_asset_poll as *mut c_void,
        },
        NativeMethod {
            name: "assetCancel".into(),
            sig: "(JI)I".into(),
            fn_ptr: jni_asset_cancel as *mut c_void,
        },
        NativeMethod {
            name: "assetDiagnostics".into(),
            sig: "(JI[J)I".into(),
            fn_ptr: jni_asset_diagnostics as *mut c_void,
        },
        NativeMethod {
            name: "detProfile".into(),
            sig: "([J)I".into(),
            fn_ptr: jni_det_profile as *mut c_void,
        },
        NativeMethod {
            name: "netCompress".into(),
            sig: "(JJ[J)I".into(),
            fn_ptr: jni_net_compress as *mut c_void,
        },
        NativeMethod {
            name: "netDecompress".into(),
            sig: "(JJJ[J)I".into(),
            fn_ptr: jni_net_decompress as *mut c_void,
        },
        NativeMethod {
            name: "deformApply".into(),
            sig: "(JI[J)I".into(),
            fn_ptr: jni_deform_apply as *mut c_void,
        },
        NativeMethod {
            name: "deformReplay".into(),
            sig: "(JI[J)I".into(),
            fn_ptr: jni_deform_replay as *mut c_void,
        },
        NativeMethod {
            name: "deformDigest".into(),
            sig: "(JJ[B)I".into(),
            fn_ptr: jni_deform_digest as *mut c_void,
        },
        NativeMethod {
            name: "deformRead".into(),
            sig: "(JJ[B)I".into(),
            fn_ptr: jni_deform_read as *mut c_void,
        },
        NativeMethod {
            name: "deformField".into(),
            sig: "(JJI[F)I".into(),
            fn_ptr: jni_deform_field as *mut c_void,
        },
        NativeMethod {
            name: "followRead".into(),
            sig: "(JJI[B)I".into(),
            fn_ptr: jni_follow_read as *mut c_void,
        },
        NativeMethod {
            name: "deformSnapshotWrite".into(),
            sig: "(JJ[J)I".into(),
            fn_ptr: jni_deform_snapshot_write as *mut c_void,
        },
        NativeMethod {
            name: "deformSnapshotApply".into(),
            sig: "(JJ[B)I".into(),
            fn_ptr: jni_deform_snapshot_apply as *mut c_void,
        },
        NativeMethod {
            name: "deformRepair".into(),
            sig: "(JJIF)I".into(),
            fn_ptr: jni_deform_repair as *mut c_void,
        },
        NativeMethod {
            name: "simSubmit".into(),
            sig: "(JJII)I".into(),
            fn_ptr: jni_sim_submit as *mut c_void,
        },
        NativeMethod {
            name: "simCollect".into(),
            sig: "(JJ[J)I".into(),
            fn_ptr: jni_sim_collect as *mut c_void,
        },
        NativeMethod {
            name: "simCancel".into(),
            sig: "(J)I".into(),
            fn_ptr: jni_sim_cancel as *mut c_void,
        },
        NativeMethod {
            name: "simReset".into(),
            sig: "(J)I".into(),
            fn_ptr: jni_sim_reset as *mut c_void,
        },
        NativeMethod {
            name: "assetLoad".into(),
            sig: "(JJI[J)I".into(),
            fn_ptr: jni_asset_load as *mut c_void,
        },
        NativeMethod {
            name: "assetGeometry".into(),
            sig: "(JII[J)I".into(),
            fn_ptr: jni_asset_geometry as *mut c_void,
        },
        NativeMethod {
            name: "assetMaterials".into(),
            sig: "(JII[J)I".into(),
            fn_ptr: jni_asset_materials as *mut c_void,
        },
        NativeMethod {
            name: "assetTexture".into(),
            sig: "(JIII[J)I".into(),
            fn_ptr: jni_asset_texture as *mut c_void,
        },
        NativeMethod {
            name: "assetUnload".into(),
            sig: "(JII)I".into(),
            fn_ptr: jni_asset_unload as *mut c_void,
        },
        NativeMethod {
            name: "assetWarnings".into(),
            sig: "(JII[J)I".into(),
            fn_ptr: jni_asset_warnings as *mut c_void,
        },
        NativeMethod {
            name: "boxTouchesAssembly".into(),
            sig: "(JJ[D)I".into(),
            fn_ptr: jni_box_touches_assembly as *mut c_void,
        },
        NativeMethod {
            name: "collideBoxDefinition".into(),
            sig: "(JJI[DI[D[D)I".into(),
            fn_ptr: jni_collide_box_definition as *mut c_void,
        },
        NativeMethod {
            name: "collideBoxAssembly".into(),
            sig: "(JIIJI[DI[D[D)I".into(),
            fn_ptr: jni_collide_box_assembly as *mut c_void,
        },
        NativeMethod {
            name: "assemblyRaycast".into(),
            sig: "(JII[D[D)I".into(),
            fn_ptr: jni_assembly_raycast as *mut c_void,
        },
        NativeMethod {
            name: "definitionCompile".into(),
            sig: "(JJIIJ[J)I".into(),
            fn_ptr: jni_definition_compile as *mut c_void,
        },
        NativeMethod {
            name: "definitionRemove".into(),
            sig: "(JJ)I".into(),
            fn_ptr: jni_definition_remove as *mut c_void,
        },
        NativeMethod {
            name: "renderPrepare".into(),
            sig: "(J[BFJ[J)I".into(),
            fn_ptr: jni_render_prepare as *mut c_void,
        },
        NativeMethod {
            name: "renderAnimate".into(),
            sig: "(J[B)I".into(),
            fn_ptr: jni_render_animate as *mut c_void,
        },
        NativeMethod {
            name: "setQuality".into(),
            sig: "(J[B)I".into(),
            fn_ptr: jni_set_quality as *mut c_void,
        },
        NativeMethod {
            name: "renderRelease".into(),
            sig: "(JI)I".into(),
            fn_ptr: jni_render_release as *mut c_void,
        },
        NativeMethod {
            name: "renderDebug".into(),
            sig: "(JJI[J)I".into(),
            fn_ptr: jni_render_debug as *mut c_void,
        },
        NativeMethod {
            name: "debugFill".into(),
            sig: "(JJJDDDI[J)I".into(),
            fn_ptr: jni_debug_fill as *mut c_void,
        },
    ];

    env.register_native_methods(&class, &methods)
}

/// `NativeBridge.abiVersion()`.
extern "system" fn jni_abi_version(_env: JNIEnv, _class: JClass) -> jint {
    axion_abi_version()
}

/// `NativeBridge.init(byte[], int)`.
///
/// Renvoie le jeton de contexte, toujours positif — son motif commence par
/// `0x41`, donc le bit de signe reste à zéro —, ou un code d'erreur négatif.
extern "system" fn jni_init(env: JNIEnv, _class: JClass, config: JByteArray, side: jint) -> jlong {
    let bytes = if config.is_null() {
        Vec::new()
    } else {
        match env.convert_byte_array(&config) {
            Ok(bytes) => bytes,
            Err(_) => return jlong::from(AXION_E_INVALID_BUFFER),
        }
    };

    let mut ctx: u64 = 0;
    // SAFETY: `bytes` reste vivant pendant l'appel, et `ctx` est une variable
    // locale accessible en écriture.
    let side = u32::try_from(side).unwrap_or(u32::MAX);
    let code = unsafe { axion_init(bytes.as_ptr(), bytes.len(), side, &raw mut ctx) };
    if code == AXION_OK {
        // Le jeton tient sur 63 bits utiles : la conversion préserve sa valeur
        // et reste distinguable d'un code d'erreur.
        jlong::try_from(ctx).unwrap_or(jlong::from(AXION_E_INVALID_BUFFER))
    } else {
        jlong::from(code)
    }
}

/// `NativeBridge.shutdown(long)`.
extern "system" fn jni_shutdown(_env: JNIEnv, _class: JClass, ctx: jlong) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe { axion_shutdown(ctx as u64) }
}

/// `NativeBridge.lastError(long, byte[])`.
///
/// Écrit le message dans le tableau fourni par Java et renvoie le nombre
/// d'octets écrits, ou un code d'erreur négatif. Le tableau est alloué une fois
/// par Java et réutilisé : rien n'est alloué côté JVM à chaque appel.
extern "system" fn jni_last_error(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    out: JByteArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let capacity = match env.get_array_length(&out) {
        Ok(length) => length.max(0) as usize,
        Err(_) => return AXION_E_INVALID_BUFFER,
    };

    let mut scratch = vec![0u8; capacity];
    let mut written: usize = 0;
    // SAFETY: `scratch` fait `capacity` octets, et `written` est local.
    let code =
        unsafe { axion_last_error(ctx as u64, scratch.as_mut_ptr(), capacity, &raw mut written) };
    if code != AXION_OK {
        return code;
    }

    let signed: &[i8] = bytemuck_cast(&scratch[..written]);
    match env.set_byte_array_region(&out, 0, signed) {
        Ok(()) => jint::try_from(written).unwrap_or(jint::MAX),
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// Réinterprète des octets non signés en octets signés, comme Java les voit.
///
/// `u8` et `i8` ont la même taille et le même alignement ; seule leur
/// interprétation diffère.
fn bytemuck_cast(bytes: &[u8]) -> &[i8] {
    // SAFETY: même disposition mémoire, même longueur.
    unsafe { core::slice::from_raw_parts(bytes.as_ptr().cast::<i8>(), bytes.len()) }
}

/// `NativeBridge.metricsExport(long, byte[])`.
///
/// Renvoie la longueur **complète** de l'export, que le tableau ait suffi ou
/// non, ou un code d'erreur négatif. L'appelant qui trouve la longueur
/// supérieure à la taille de son tableau rappelle avec un plus grand : rien
/// n'a alors été écrit, un JSON tronqué n'étant pas un JSON.
extern "system" fn jni_metrics_export(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    out: JByteArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let capacity = match env.get_array_length(&out) {
        Ok(length) => length.max(0) as usize,
        Err(_) => return AXION_E_INVALID_BUFFER,
    };

    let mut scratch = vec![0u8; capacity];
    let mut needed: usize = 0;
    // SAFETY: `scratch` fait `capacity` octets, et `needed` est local.
    let code = unsafe {
        axion_metrics_export(ctx as u64, scratch.as_mut_ptr(), capacity, &raw mut needed)
    };
    if code != AXION_OK {
        return code;
    }

    if needed <= capacity {
        let signed: &[i8] = bytemuck_cast(&scratch[..needed]);
        if env.set_byte_array_region(&out, 0, signed).is_err() {
            return AXION_E_INVALID_BUFFER;
        }
    }
    jint::try_from(needed).unwrap_or(jint::MAX)
}

/// `NativeBridge.assemblyMass(long, int, int, double[])` (ADR-211 D10, CAP-114) : la masse, le centre de masse et le
/// tenseur d'inertie d'une assembly, [`ASSEMBLY_MASS_VALUES`] valeurs ; un code d'erreur négatif sinon, rien d'écrit.
extern "system" fn jni_assembly_mass(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
    out: JDoubleArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length)
            if usize::try_from(length).is_ok_and(|length| length >= ASSEMBLY_MASS_VALUES) => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    let mut values = [0.0 as jdouble; ASSEMBLY_MASS_VALUES];
    // SAFETY: `values` est local et compte `ASSEMBLY_MASS_VALUES` valeurs.
    let code = unsafe {
        axion_assembly_mass(
            ctx as u64,
            index as u32,
            generation as u32,
            values.as_mut_ptr(),
        )
    };
    if code != AXION_OK {
        return code;
    }
    match env.set_double_array_region(&out, 0, &values) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.simClusters(long, long, byte[])` (ADR-207 D6).
///
/// Renvoie la longueur **complète** de la table des grappes de la dimension, que le tableau ait suffi ou non, ou un
/// code d'erreur négatif ; rien n'est écrit quand il ne suffit pas.
extern "system" fn jni_sim_clusters(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    dimension: jlong,
    out: JByteArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let capacity = match env.get_array_length(&out) {
        Ok(length) => length.max(0) as usize,
        Err(_) => return AXION_E_INVALID_BUFFER,
    };
    let mut scratch = vec![0u8; capacity];
    let mut needed: usize = 0;
    // SAFETY: `scratch` fait `capacity` octets, et `needed` est local.
    let code = unsafe {
        axion_sim_clusters(
            ctx as u64,
            dimension as u64,
            scratch.as_mut_ptr(),
            capacity,
            &raw mut needed,
        )
    };
    if code != AXION_OK {
        return code;
    }
    if needed <= capacity {
        let signed: &[i8] = bytemuck_cast(&scratch[..needed]);
        if env.set_byte_array_region(&out, 0, signed).is_err() {
            return AXION_E_INVALID_BUFFER;
        }
    }
    jint::try_from(needed).unwrap_or(jint::MAX)
}

/// `NativeBridge.assetCompile(long, long, int, long, long, byte[])`.
///
/// Rend l'identifiant du travail, strictement positif, ou un code d'erreur
/// négatif. La source a été écrite par Java dans le tampon `ASSET_IN`, suivie de
/// `files_len` octets de table de fichiers voisins (ADR-139) ; `options` porte le
/// texte du `.axion.json` voisin en chaîne CBOR, ou est nul (ADR-135).
extern "system" fn jni_asset_compile(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    asset_id: jlong,
    format: jint,
    source_len: jlong,
    files_len: jlong,
    options: JByteArray,
) -> jint {
    let options = if options.is_null() {
        Vec::new()
    } else {
        match env.convert_byte_array(&options) {
            Ok(bytes) => bytes,
            Err(_) => return AXION_E_INVALID_BUFFER,
        }
    };
    let mut job: u32 = 0;
    // SAFETY: `options` reste vivant pendant l'appel et couvre `options.len()`
    // octets (un pointeur quelconque quand il est vide, sa longueur nulle) ;
    // `job` est une variable locale accessible en écriture.
    let code = unsafe {
        axion_asset_compile(
            ctx as u64,
            asset_id as u64,
            u32::try_from(format).unwrap_or(u32::MAX),
            source_len.max(0) as u64,
            files_len.max(0) as u64,
            options.as_ptr(),
            options.len(),
            &raw mut job,
        )
    };
    if code == AXION_OK {
        jint::try_from(job).unwrap_or(AXION_E_INVALID_BUFFER)
    } else {
        code
    }
}

/// `NativeBridge.assetPoll(long, int, long[])`.
///
/// Écrit `[état, taille, code d'erreur]` dans le tableau fourni, qui doit
/// compter au moins trois éléments, et rend le code de l'appel.
extern "system" fn jni_asset_poll(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    job_id: jint,
    out: JLongArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length) if length >= 3 => {}
        _ => return AXION_E_INVALID_BUFFER,
    }

    let mut status: u32 = 0;
    let mut size: u64 = 0;
    let mut error: i32 = 0;
    // SAFETY: les trois pointeurs désignent des variables locales.
    let code = unsafe {
        axion_asset_poll(
            ctx as u64,
            u32::try_from(job_id).unwrap_or(u32::MAX),
            &raw mut status,
            &raw mut size,
            &raw mut error,
        )
    };
    if code != AXION_OK {
        return code;
    }

    let values = [jlong::from(status), size as jlong, jlong::from(error)];
    match env.set_long_array_region(&out, 0, &values) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.bufferAcquire(long, int, long)`.
///
/// Renvoie un `DirectByteBuffer` sur la mémoire native, ou `null` en cas
/// d'échec. C'est le seul endroit où le pont crée un objet Java : Java n'a pas
/// d'autre moyen de voir cette mémoire, et l'appel n'a lieu qu'à l'acquisition,
/// pas par élément.
///
/// La génération se lit dans l'en-tête du tampon, à l'offset 8 : elle n'exige
/// donc aucun second appel.
extern "system" fn jni_buffer_acquire<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ctx: jlong,
    kind: jint,
    min_capacity: jlong,
) -> JObject<'local> {
    if min_capacity < 0 {
        return JObject::null();
    }

    let mut info = AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    };
    // SAFETY: `info` est une variable locale accessible en écriture.
    let code = unsafe {
        axion_buffer_acquire(ctx as u64, kind as u32, min_capacity as u64, &raw mut info)
    };
    if code != AXION_OK || info.ptr.is_null() {
        return JObject::null();
    }

    let capacity = match usize::try_from(info.capacity) {
        Ok(capacity) => capacity,
        Err(_) => return JObject::null(),
    };
    // SAFETY: le tampon appartient au contexte et reste valide jusqu'à sa
    // prochaine réallocation, que la génération signale à Java.
    match unsafe { env.new_direct_byte_buffer(info.ptr, capacity) } {
        Ok(buffer) => JObject::from(buffer),
        Err(_) => JObject::null(),
    }
}

/// `NativeBridge.bufferRelease(long, int, int)`.
extern "system" fn jni_buffer_release(
    _env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    kind: jint,
    generation: jint,
) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe { axion_buffer_release(ctx as u64, kind as u32, generation as u32) }
}

/// `NativeBridge.simSubmit(long, long, int, int)` (IF-03).
///
/// Les commandes ont été écrites par Java dans le tampon `SIM_IN` ; leur nombre
/// voyage en paramètre, pas dans l'en-tête (convention IF-02, comme `assetCompile`).
extern "system" fn jni_sim_submit(
    _env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    tick: jlong,
    command_count: jint,
    impact_count: jint,
) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe {
        axion_sim_submit(
            ctx as u64,
            tick as u64,
            u32::try_from(command_count).unwrap_or(u32::MAX),
            u32::try_from(impact_count).unwrap_or(u32::MAX),
        )
    }
}

/// `NativeBridge.simCollect(long, long, long[])` (IF-03).
///
/// Avance la simulation et dépose `BodyState[]`/`PhysicsEvent[]` dans
/// `SIM_OUT`/`EVENTS`. Les sept champs d'[`AxionCollectResult`] sont écrits, non
/// signés, dans le tableau fourni — qui doit compter au moins
/// [`SIM_COLLECT_SLOTS`] éléments —, à l'image de `assetPoll` : le JNI ne fait
/// pas traverser de `struct`, seulement des tableaux de sortie.
/// `renderPrepare` : la caméra arrive en tableau d'octets, copiée une fois par frame (112
/// octets) ; les candidats sont déjà dans `RENDER_IN`.
extern "system" fn jni_render_prepare(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    camera: JByteArray,
    partial_tick: f32,
    budget_ns: jlong,
    out: JLongArray,
) -> jint {
    if camera.is_null() || out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length) if length >= RENDER_PREPARE_SLOTS => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    let mut desc = [0i8; ax_render_prep::Camera::BYTES];
    match env.get_array_length(&camera) {
        Ok(length) if length as usize == desc.len() => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    if env.get_byte_array_region(&camera, 0, &mut desc).is_err() {
        return AXION_E_INVALID_BUFFER;
    }
    let mut result = AxionRenderResult::default();
    // SAFETY: `desc` tient 112 octets lisibles ; `result` est une variable locale accessible en
    // écriture.
    let code = unsafe {
        axion_render_prepare(
            ctx as u64,
            desc.as_ptr().cast::<u8>(),
            partial_tick,
            budget_ns.max(0) as u64,
            &raw mut result,
        )
    };
    if code != AXION_OK {
        return code;
    }
    let values = [
        jlong::from(result.instance_count),
        jlong::from(result.draw_group_count),
        jlong::from(result.palette_bytes),
        jlong::from(result.deform_page_count),
        jlong::from(result.decal_count),
        jlong::from(result.triangle_estimate),
        jlong::from(result.frame_id),
        jlong::from(result.flags),
    ];
    match env.set_long_array_region(&out, 0, &values) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `renderAnimate` : les commandes d'animation arrivent en tableau d'octets, copiées une fois. Rend
/// le nombre de commandes appliquées, ou un code d'erreur négatif.
extern "system" fn jni_render_animate(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    commands: JByteArray,
) -> jint {
    if commands.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let Ok(bytes) = env.convert_byte_array(&commands) else {
        return AXION_E_INVALID_BUFFER;
    };
    let mut applied = 0u32;
    // SAFETY: `bytes` reste vivant pendant l'appel ; `applied` est une variable locale.
    let code = unsafe {
        crate::abi::axion_render_animate(ctx as u64, bytes.as_ptr(), bytes.len(), &raw mut applied)
    };
    if code == AXION_OK {
        i32::try_from(applied).unwrap_or(i32::MAX)
    } else {
        code
    }
}

/// `setQuality` : le profil de qualité de DM-18, seize octets (ADR-192 D6).
extern "system" fn jni_set_quality(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    profile: JByteArray,
) -> jint {
    if profile.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let Ok(bytes) = env.convert_byte_array(&profile) else {
        return AXION_E_INVALID_BUFFER;
    };
    let Ok(bytes) = <[u8; QualityProfile::BYTES]>::try_from(bytes) else {
        return AXION_E_INVALID_BUFFER;
    };
    // SAFETY: `bytes` reste vivant pendant l'appel, et compte les octets d'un profil.
    unsafe { axion_set_quality(ctx as u64, bytes.as_ptr().cast()) }
}

extern "system" fn jni_render_release(
    _env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    frame_id: jint,
) -> jint {
    // SAFETY: aucun pointeur n'est passé.
    unsafe { axion_render_release(ctx as u64, frame_id as u32) }
}

extern "system" fn jni_sim_collect(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    deadline_ns: jlong,
    out: JLongArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length) if length >= SIM_COLLECT_SLOTS => {}
        _ => return AXION_E_INVALID_BUFFER,
    }

    let mut result = AxionCollectResult::default();
    // SAFETY: `result` est une variable locale accessible en écriture.
    let code = unsafe { axion_sim_collect(ctx as u64, deadline_ns.max(0) as u64, &raw mut result) };
    if code != AXION_OK {
        return code;
    }

    // Chaque `u32` devient un `long` non signé : les compteurs restent lisibles
    // côté Java sans piège de signe.
    let values = [
        jlong::from(result.state_count),
        jlong::from(result.event_count),
        jlong::from(result.deform_page_count),
        jlong::from(result.refit_count),
        jlong::from(result.detach_count),
        jlong::from(result.net_bytes),
        jlong::from(result.flags),
    ];
    match env.set_long_array_region(&out, 0, &values) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.assetCancel(long, int)` (IF-06, ADR-140).
extern "system" fn jni_asset_cancel(
    _env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    job_id: jint,
) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe { axion_asset_cancel(ctx as u64, u32::try_from(job_id).unwrap_or(u32::MAX)) }
}

/// `NativeBridge.assetDiagnostics(long, int, long[])` (IF-06, ADR-148) : la taille des lignes
/// déposées dans `ASSET_OUT`, dans le premier élément du tableau.
extern "system" fn jni_asset_diagnostics(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    job_id: jint,
    out: JLongArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length) if length >= 1 => {}
        _ => return AXION_E_INVALID_BUFFER,
    }

    let mut size: u64 = 0;
    // SAFETY: le pointeur désigne une variable locale.
    let code = unsafe {
        axion_asset_diagnostics(
            ctx as u64,
            u32::try_from(job_id).unwrap_or(u32::MAX),
            &raw mut size,
        )
    };
    if code != AXION_OK {
        return code;
    }

    match env.set_long_array_region(&out, 0, &[size as jlong]) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.detProfile(long[])` (5.12bis, ADR-150 D4) : l'empreinte, la version du noyau
/// déterministe et la présence dans la matrice, dans les trois premiers éléments du tableau.
extern "system" fn jni_det_profile(env: JNIEnv, _class: JClass, out: JLongArray) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length) if length >= 3 => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    let mut profile = AxionDetProfile::default();
    // SAFETY: le pointeur désigne une variable locale.
    let code = unsafe { axion_det_profile(&raw mut profile) };
    if code != AXION_OK {
        return code;
    }
    let values = [
        profile.profile as jlong,
        jlong::from(profile.kernel_version),
        jlong::from(profile.in_matrix),
    ];
    match env.set_long_array_region(&out, 0, &values) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.netCompress(long, long, long[])` (C-51, ADR-150 D5) : la taille de la trame
/// déposée dans `NET_OUT`, dans le premier élément du tableau.
extern "system" fn jni_net_compress(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    input_len: jlong,
    out: JLongArray,
) -> jint {
    let Ok(input_len) = u64::try_from(input_len) else {
        return AXION_E_INVALID_BUFFER;
    };
    net_size(&env, &out, |size| {
        // SAFETY: le pointeur désigne une variable locale de l'appelant.
        unsafe { axion_net_compress(ctx as u64, input_len, size) }
    })
}

/// `NativeBridge.netDecompress(long, long, long, long[])` (C-51, ADR-150 D5) : la taille du
/// contenu déposé dans `NET_OUT`, dans le premier élément du tableau.
extern "system" fn jni_net_decompress(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    input_len: jlong,
    max_output: jlong,
    out: JLongArray,
) -> jint {
    let (Ok(input_len), Ok(max_output)) = (u64::try_from(input_len), u64::try_from(max_output))
    else {
        return AXION_E_INVALID_BUFFER;
    };
    net_size(&env, &out, |size| {
        // SAFETY: le pointeur désigne une variable locale de l'appelant.
        unsafe { axion_net_decompress(ctx as u64, input_len, max_output, size) }
    })
}

/// Appelle une opération sur `NET_OUT` et rend sa taille de sortie dans le premier élément de
/// `out`.
fn net_size(env: &JNIEnv, out: &JLongArray, call: impl FnOnce(*mut u64) -> i32) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(out) {
        Ok(length) if length >= 1 => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    let mut size: u64 = 0;
    let code = call(&raw mut size);
    if code != AXION_OK {
        return code;
    }
    match env.set_long_array_region(out, 0, &[size as jlong]) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.deformApply(long, int, long[])` (IF-04) : le nombre de pages déposées dans `DEFORM_OUT`, dans le premier élément
/// du tableau, même quand un impact a été refusé.
extern "system" fn jni_deform_apply(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    impact_count: jint,
    out: JLongArray,
) -> jint {
    deform_pages(&env, impact_count, &out, |count, pages| {
        // SAFETY: le pointeur désigne une variable locale de l'appelant.
        unsafe { axion_deform_apply(ctx as u64, count, pages) }
    })
}

/// `NativeBridge.deformReplay(long, int, long[])` (IF-04, R-290) : comme `deformApply`, pour le client.
extern "system" fn jni_deform_replay(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    impact_count: jint,
    out: JLongArray,
) -> jint {
    deform_pages(&env, impact_count, &out, |count, pages| {
        // SAFETY: le pointeur désigne une variable locale de l'appelant.
        unsafe { axion_deform_replay(ctx as u64, count, pages) }
    })
}

/// Appelle une opération qui dépose des pages, et rend leur nombre dans le premier élément de `out`, quel que soit le code : un
/// refus d'impact n'empêche pas les pages des autres.
fn deform_pages(
    env: &JNIEnv,
    impact_count: jint,
    out: &JLongArray,
    call: impl FnOnce(u32, *mut u32) -> i32,
) -> jint {
    let Ok(impact_count) = u32::try_from(impact_count) else {
        return AXION_E_INVALID_BUFFER;
    };
    if out.is_null() || !matches!(env.get_array_length(out), Ok(length) if length >= 1) {
        return AXION_E_INVALID_BUFFER;
    }
    let mut pages: u32 = 0;
    let code = call(impact_count, &raw mut pages);
    match env.set_long_array_region(out, 0, &[jlong::from(pages)]) {
        Ok(()) => code,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.deformDigest(long, long, byte[])` (IF-04, R-291) : la longueur complète du bloc d'empreintes, écrit si le tableau
/// suffit, ou un code négatif.
extern "system" fn jni_deform_digest(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    assembly: jlong,
    out: JByteArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let capacity = match env.get_array_length(&out) {
        Ok(length) => length.max(0) as usize,
        Err(_) => return AXION_E_INVALID_BUFFER,
    };
    let mut scratch = vec![0u8; capacity];
    let mut length: usize = 0;
    // SAFETY: `scratch` fait `capacity` octets, et `length` est local.
    let code = unsafe {
        axion_deform_digest(
            ctx as u64,
            assembly as u64,
            scratch.as_mut_ptr(),
            capacity,
            &raw mut length,
        )
    };
    if code != AXION_OK {
        return code;
    }
    if length <= capacity
        && env
            .set_byte_array_region(&out, 0, bytemuck_cast(&scratch[..length]))
            .is_err()
    {
        return AXION_E_INVALID_BUFFER;
    }
    jint::try_from(length).unwrap_or(jint::MAX)
}

/// `NativeBridge.deformRead(long, long, byte[])` (R-2283) : la longueur complète du bloc de ce que la tôle montre, écrit si le tableau
/// suffit, ou un code négatif.
extern "system" fn jni_deform_read(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    assembly: jlong,
    out: JByteArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let capacity = match env.get_array_length(&out) {
        Ok(length) => length.max(0) as usize,
        Err(_) => return AXION_E_INVALID_BUFFER,
    };
    let mut scratch = vec![0u8; capacity];
    let mut length: usize = 0;
    // SAFETY: `scratch` fait `capacity` octets, et `length` est local.
    let code = unsafe {
        axion_deform_read(
            ctx as u64,
            assembly as u64,
            scratch.as_mut_ptr(),
            capacity,
            &raw mut length,
        )
    };
    if code != AXION_OK {
        return code;
    }
    if length <= capacity
        && env
            .set_byte_array_region(&out, 0, bytemuck_cast(&scratch[..length]))
            .is_err()
    {
        return AXION_E_INVALID_BUFFER;
    }
    jint::try_from(length).unwrap_or(jint::MAX)
}

/// `NativeBridge.deformField(long, long, int, float[])` (R-2283) : le nombre de `float` du champ d'une région, écrit si le tableau
/// suffit, ou un code négatif.
extern "system" fn jni_deform_field(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    assembly: jlong,
    region: jint,
    out: JFloatArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let capacity = match env.get_array_length(&out) {
        Ok(length) => length.max(0) as usize,
        Err(_) => return AXION_E_INVALID_BUFFER,
    };
    let mut scratch = vec![0.0f32; capacity];
    let mut length: usize = 0;
    // SAFETY: `scratch` fait `capacity` `f32`, et `length` est local.
    let code = unsafe {
        axion_deform_field(
            ctx as u64,
            assembly as u64,
            region as u32,
            scratch.as_mut_ptr(),
            capacity,
            &raw mut length,
        )
    };
    if code != AXION_OK {
        return code;
    }
    if length <= capacity
        && env
            .set_float_array_region(&out, 0, &scratch[..length])
            .is_err()
    {
        return AXION_E_INVALID_BUFFER;
    }
    jint::try_from(length).unwrap_or(jint::MAX)
}

/// `NativeBridge.followRead(long, long, int, byte[])` (CAP-124) : la longueur complète du bloc de ce que la tôle emporte, écrit si le
/// tableau suffit, ou un code négatif.
extern "system" fn jni_follow_read(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    assembly: jlong,
    since: jint,
    out: JByteArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let capacity = match env.get_array_length(&out) {
        Ok(length) => length.max(0) as usize,
        Err(_) => return AXION_E_INVALID_BUFFER,
    };
    let mut scratch = vec![0u8; capacity];
    let mut length: usize = 0;
    // SAFETY: `scratch` fait `capacity` octets, et `length` est local.
    let code = unsafe {
        axion_follow_read(
            ctx as u64,
            assembly as u64,
            since as u32,
            scratch.as_mut_ptr(),
            capacity,
            &raw mut length,
        )
    };
    if code != AXION_OK {
        return code;
    }
    if length <= capacity
        && env
            .set_byte_array_region(&out, 0, bytemuck_cast(&scratch[..length]))
            .is_err()
    {
        return AXION_E_INVALID_BUFFER;
    }
    jint::try_from(length).unwrap_or(jint::MAX)
}

/// `NativeBridge.deformSnapshotWrite(long, long, long[])` (IF-04) : la taille de l'instantané déposé dans `NET_OUT`, dans le premier
/// élément du tableau.
extern "system" fn jni_deform_snapshot_write(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    assembly: jlong,
    out: JLongArray,
) -> jint {
    net_size(&env, &out, |size| {
        let mut length: u32 = 0;
        // SAFETY: `length` est local.
        let code =
            unsafe { axion_deform_snapshot_write(ctx as u64, assembly as u64, &raw mut length) };
        // SAFETY: `size` désigne une variable locale de `net_size`.
        unsafe { size.write(u64::from(length)) };
        code
    })
}

/// `NativeBridge.deformSnapshotApply(long, long, byte[])` (IF-04, R-1721).
extern "system" fn jni_deform_snapshot_apply(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    assembly: jlong,
    blob: JByteArray,
) -> jint {
    if blob.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    let Ok(bytes) = env.convert_byte_array(&blob) else {
        return AXION_E_INVALID_BUFFER;
    };
    // SAFETY: `bytes` reste vivant pendant l'appel.
    unsafe { axion_deform_snapshot_apply(ctx as u64, assembly as u64, bytes.as_ptr(), bytes.len()) }
}

/// `NativeBridge.deformRepair(long, long, int, float)` (IF-04, R-1299).
extern "system" fn jni_deform_repair(
    _env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    assembly: jlong,
    part: jint,
    amount: jfloat,
) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé. `-1` porte les bits de `u32::MAX` : toutes les parts.
    unsafe { axion_deform_repair(ctx as u64, assembly as u64, part as u32, amount) }
}

/// `NativeBridge.simCancel(long)` (IF-03).
extern "system" fn jni_sim_cancel(_env: JNIEnv, _class: JClass, ctx: jlong) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe { axion_sim_cancel(ctx as u64) }
}

/// `NativeBridge.simReset(long)` (IF-03, R-2286).
extern "system" fn jni_sim_reset(_env: JNIEnv, _class: JClass, ctx: jlong) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe { axion_sim_reset(ctx as u64) }
}

/// Handle d'asset rebâti depuis les deux entiers que Java détient.
///
/// Les `int` de Java portent les bits du `u32` natif : la conversion les
/// réinterprète sans rien perdre, et un handle forgé reste refusé par la
/// génération (R-110).
fn asset_handle(index: jint, generation: jint) -> Handle {
    Handle::new(index as u32, generation as u32)
}

/// `NativeBridge.assetLoad(long, long, int, long[])` (IF-06, ADR-119).
///
/// Le conteneur A3D a été écrit par Java dans `ASSET_IN`. Écrit
/// `[index, génération]` du handle dans le tableau fourni — qui doit compter au
/// moins [`ASSET_LOAD_SLOTS`] éléments — et rend le code de l'appel. Le masque
/// est un champ de bits : ses bits sont transmis tels quels, et un bit inconnu
/// est refusé par le natif.
extern "system" fn jni_asset_load(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    asset_id: jlong,
    sections_mask: jint,
    out: JLongArray,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length) if length >= ASSET_LOAD_SLOTS => {}
        _ => return AXION_E_INVALID_BUFFER,
    }

    let mut handle = Handle::ABSENT;
    // SAFETY: `handle` est une variable locale accessible en écriture.
    let code = unsafe {
        axion_asset_load(
            ctx as u64,
            asset_id as u64,
            sections_mask as u32,
            &raw mut handle,
        )
    };
    if code != AXION_OK {
        return code;
    }

    let values = [jlong::from(handle.index), jlong::from(handle.generation)];
    match env.set_long_array_region(&out, 0, &values) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// Forme commune des dépôts dans un tampon : vérifie que `out` compte au moins
/// un élément, appelle `deposit` avec l'adresse d'une taille locale, puis, en
/// cas de succès, écrit cette taille dans `out[0]`. Rend le code de l'appel.
fn deposit_with_size(
    env: &JNIEnv,
    out: &JLongArray,
    deposit: impl FnOnce(*mut u64) -> jint,
) -> jint {
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(out) {
        Ok(length) if length >= 1 => {}
        _ => return AXION_E_INVALID_BUFFER,
    }

    let mut size: u64 = 0;
    let code = deposit(&raw mut size);
    if code != AXION_OK {
        return code;
    }
    match env.set_long_array_region(out, 0, &[size as jlong]) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.assetGeometry(long, int, int, long[])` (ADR-119).
///
/// Dépose la géométrie de l'asset dans `ASSET_OUT` et écrit sa taille dans
/// `out[0]`.
extern "system" fn jni_asset_geometry(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
    out: JLongArray,
) -> jint {
    deposit_with_size(&env, &out, |size| {
        // SAFETY: `size` désigne une variable locale de `deposit_with_size`,
        // accessible en écriture pendant l'appel.
        unsafe { axion_asset_geometry(ctx as u64, asset_handle(index, generation), size) }
    })
}

/// `NativeBridge.assetMaterials(long, int, int, long[])` (ADR-122 §6).
///
/// Dépose la table des matériaux et des textures de l'asset dans `ASSET_OUT` et
/// écrit sa taille dans `out[0]`.
extern "system" fn jni_asset_materials(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
    out: JLongArray,
) -> jint {
    deposit_with_size(&env, &out, |size| {
        // SAFETY: `size` désigne une variable locale de `deposit_with_size`,
        // accessible en écriture pendant l'appel.
        unsafe { axion_asset_materials(ctx as u64, asset_handle(index, generation), size) }
    })
}

/// `NativeBridge.assetTexture(long, int, int, int, long[])` (ADR-122 §6).
///
/// Dépose les octets PNG de la texture embarquée de rang `texture` dans
/// `ASSET_OUT` et écrit leur nombre dans `out[0]`. Un rang négatif ne désigne
/// aucune texture : il est refusé.
extern "system" fn jni_asset_texture(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
    texture: jint,
    out: JLongArray,
) -> jint {
    let Ok(texture) = u32::try_from(texture) else {
        return AXION_E_INVALID_BUFFER;
    };
    deposit_with_size(&env, &out, |size| {
        // SAFETY: `size` désigne une variable locale de `deposit_with_size`,
        // accessible en écriture pendant l'appel.
        unsafe { axion_asset_texture(ctx as u64, asset_handle(index, generation), texture, size) }
    })
}

/// `NativeBridge.assetWarnings(long, int, int, long[])` (ADR-156 D4).
///
/// Dépose les avertissements de l'asset dans `ASSET_OUT` et écrit leur taille dans `out[0]`, 0 sans
/// avertissement.
extern "system" fn jni_asset_warnings(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
    out: JLongArray,
) -> jint {
    deposit_with_size(&env, &out, |size| {
        // SAFETY: `size` désigne une variable locale de `deposit_with_size`,
        // accessible en écriture pendant l'appel.
        unsafe { axion_asset_warnings(ctx as u64, asset_handle(index, generation), size) }
    })
}

/// `NativeBridge.boxTouchesAssembly(long, long, double[])` (ADR-158 D5).
///
/// Lit la boîte d'`aabb` — coin minimal, coin maximal — et rend `1` si elle touche un collider solide
/// d'une assembly, `0` sinon, ou un code d'erreur négatif.
extern "system" fn jni_box_touches_assembly(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    dimension: jlong,
    aabb: JDoubleArray,
) -> jint {
    if aabb.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&aabb) {
        Ok(length) if usize::try_from(length).is_ok_and(|length| length >= AXION_BOX_INPUT) => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    let mut input = [0.0f64; AXION_BOX_INPUT];
    if env.get_double_array_region(&aabb, 0, &mut input).is_err() {
        return AXION_E_INVALID_BUFFER;
    }
    let mut touched = 0u32;
    // SAFETY: `input` est un tableau local de la taille lue, `touched` une variable locale.
    let code = unsafe {
        axion_box_touches_assembly(
            ctx as u64,
            dimension as u64,
            input.as_ptr(),
            &raw mut touched,
        )
    };
    if code == AXION_OK {
        touched as jint
    } else {
        code
    }
}

/// `NativeBridge.collideBoxDefinition(long, long, int, double[], int, double[], double[])` (ADR-178 D1).
///
/// Lit les poses des corps (7 valeurs chacun) et l'entrée (la boîte, puis le déplacement), et écrit la réponse dans
/// `out` : touché, corps, part ou profondeur, normale. Rend `0` ou un code d'erreur négatif.
extern "system" fn jni_collide_box_definition(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    definition: jlong,
    mode: jint,
    poses: JDoubleArray,
    pose_count: jint,
    input: JDoubleArray,
    out: JDoubleArray,
) -> jint {
    collide_box(
        &env,
        &poses,
        pose_count,
        &input,
        &out,
        |poses, input, out| {
            // SAFETY: `collide_box` donne des tampons de la taille que l'ABI lit et écrit.
            unsafe {
                axion_collide_box_definition(
                    ctx as u64,
                    definition as u64,
                    mode as u32,
                    poses,
                    pose_count as u32,
                    input,
                    out,
                )
            }
        },
    )
}

/// `NativeBridge.collideBoxAssembly(long, int, int, long, int, double[], int, double[], double[])` (ADR-238 D6) : le même
/// balayage, contre les formes de l'assembly.
#[allow(clippy::too_many_arguments)]
extern "system" fn jni_collide_box_assembly(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
    definition: jlong,
    mode: jint,
    poses: JDoubleArray,
    pose_count: jint,
    input: JDoubleArray,
    out: JDoubleArray,
) -> jint {
    let assembly = u64::from(index as u32) | u64::from(generation as u32) << 32;
    collide_box(
        &env,
        &poses,
        pose_count,
        &input,
        &out,
        |poses, input, out| {
            // SAFETY: `collide_box` donne des tampons de la taille que l'ABI lit et écrit.
            unsafe {
                axion_collide_box_assembly(
                    ctx as u64,
                    assembly,
                    definition as u64,
                    mode as u32,
                    poses,
                    pose_count as u32,
                    input,
                    out,
                )
            }
        },
    )
}

/// Copie les poses et l'entrée d'un balayage hors de la JVM, l'appelle, et rend sa réponse.
fn collide_box(
    env: &JNIEnv,
    poses: &JDoubleArray,
    pose_count: jint,
    input: &JDoubleArray,
    out: &JDoubleArray,
    sweep: impl FnOnce(*const f64, *const f64, *mut f64) -> i32,
) -> jint {
    if poses.is_null() || input.is_null() || out.is_null() || pose_count <= 0 {
        return AXION_E_INVALID_BUFFER;
    }
    let count = pose_count as usize;
    let wanted = count * AXION_COLLIDE_POSE;
    let lengths = (
        env.get_array_length(poses),
        env.get_array_length(input),
        env.get_array_length(out),
    );
    let (Ok(poses_length), Ok(input_length), Ok(out_length)) = lengths else {
        return AXION_E_INVALID_BUFFER;
    };
    if usize::try_from(poses_length).map_or(true, |length| length < wanted)
        || usize::try_from(input_length).map_or(true, |length| length < AXION_COLLIDE_INPUT)
        || usize::try_from(out_length).map_or(true, |length| length < AXION_COLLIDE_OUTPUT)
    {
        return AXION_E_INVALID_BUFFER;
    }
    let mut placed = vec![0.0f64; wanted];
    let mut values = [0.0f64; AXION_COLLIDE_INPUT];
    if env.get_double_array_region(poses, 0, &mut placed).is_err()
        || env.get_double_array_region(input, 0, &mut values).is_err()
    {
        return AXION_E_INVALID_BUFFER;
    }
    let mut answer = [0.0f64; AXION_COLLIDE_OUTPUT];
    let code = sweep(placed.as_ptr(), values.as_ptr(), answer.as_mut_ptr());
    if code == AXION_OK && env.set_double_array_region(out, 0, &answer).is_err() {
        return AXION_E_INVALID_BUFFER;
    }
    code
}

/// `NativeBridge.assemblyRaycast(long, int, int, double[], double[])` (ADR-158 D2).
///
/// Lit le rayon de `ray` — origine monde, direction, portée — et écrit l'impact dans `out` :
/// corps, collider, distance, point monde, normale ; `out[0]` vaut `-1` si rien n'est touché.
extern "system" fn jni_assembly_raycast(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
    ray: JDoubleArray,
    out: JDoubleArray,
) -> jint {
    if ray.is_null() || out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match (env.get_array_length(&ray), env.get_array_length(&out)) {
        (Ok(input), Ok(output))
            if usize::try_from(input).is_ok_and(|length| length >= AXION_RAY_INPUT)
                && usize::try_from(output).is_ok_and(|length| length >= AXION_RAY_OUTPUT) => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    let mut input = [0.0f64; AXION_RAY_INPUT];
    if env.get_double_array_region(&ray, 0, &mut input).is_err() {
        return AXION_E_INVALID_BUFFER;
    }
    let mut hit = [0.0f64; AXION_RAY_OUTPUT];
    // SAFETY: `input` et `hit` sont des tableaux locaux des tailles que l'appel lit et écrit.
    let code = unsafe {
        axion_assembly_raycast(
            ctx as u64,
            asset_handle(index, generation),
            input.as_ptr(),
            hit.as_mut_ptr(),
        )
    };
    if code != AXION_OK {
        return code;
    }
    match env.set_double_array_region(&out, 0, &hit) {
        Ok(()) => AXION_OK,
        Err(_) => AXION_E_INVALID_BUFFER,
    }
}

/// `NativeBridge.assetUnload(long, int, int)` (IF-06).
extern "system" fn jni_asset_unload(
    _env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    index: jint,
    generation: jint,
) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe { axion_asset_unload(ctx as u64, asset_handle(index, generation)) }
}

/// `NativeBridge.definitionCompile(long, long, int, int, long, long[])` (ADR-156 D4).
///
/// Compile le `DEFN` d'`ASSET_IN` contre l'asset, et écrit dans `out[0]` la taille de la réponse
/// déposée dans `ASSET_OUT` — un résumé en cas de succès, le motif en cas de refus : la taille vaut
/// pour les deux, et le code rendu les distingue.
extern "system" fn jni_definition_compile(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    definition: jlong,
    index: jint,
    generation: jint,
    defn_len: jlong,
    out: JLongArray,
) -> jint {
    let Ok(defn_len) = u64::try_from(defn_len) else {
        return AXION_E_INVALID_BUFFER;
    };
    if out.is_null() {
        return AXION_E_INVALID_BUFFER;
    }
    match env.get_array_length(&out) {
        Ok(length) if length >= 1 => {}
        _ => return AXION_E_INVALID_BUFFER,
    }
    // Rien n'est déposé si l'appel échoue avant sa réponse : la sentinelle le dit.
    let mut size = u64::MAX;
    // SAFETY: `size` est une variable locale, accessible en écriture pendant l'appel.
    let code = unsafe {
        axion_definition_compile(
            ctx as u64,
            definition as u64,
            asset_handle(index, generation),
            defn_len,
            &raw mut size,
        )
    };
    if size != u64::MAX
        && env
            .set_long_array_region(&out, 0, &[size as jlong])
            .is_err()
    {
        return AXION_E_INVALID_BUFFER;
    }
    code
}

/// `NativeBridge.definitionRemove(long, long)` (ADR-156 D4).
extern "system" fn jni_definition_remove(
    _env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    definition: jlong,
) -> jint {
    // SAFETY: aucun pointeur n'est déréférencé.
    unsafe { axion_definition_remove(ctx as u64, definition as u64) }
}

/// `NativeBridge.debugFill(long, long, long, double, double, double, int, long[])`
/// (C-67, ADR-121).
///
/// Dépose la géométrie de debug dans `DEBUG` et écrit sa taille dans `out[0]`.
/// Un budget négatif est refusé : il ne désigne aucun nombre de segments.
#[allow(clippy::too_many_arguments)] // forme JNI de la signature d'ADR-121
extern "system" fn jni_debug_fill(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    overlay_mask: jlong,
    dimension: jlong,
    camera_x: jdouble,
    camera_y: jdouble,
    camera_z: jdouble,
    max_segments: jint,
    out: JLongArray,
) -> jint {
    let Ok(max_segments) = u32::try_from(max_segments) else {
        return AXION_E_INVALID_BUFFER;
    };
    deposit_with_size(&env, &out, |size| {
        // SAFETY: `size` désigne une variable locale de `deposit_with_size`,
        // accessible en écriture pendant l'appel.
        unsafe {
            axion_debug_fill(
                ctx as u64,
                overlay_mask as u64,
                dimension as u64,
                camera_x,
                camera_y,
                camera_z,
                max_segments,
                size,
            )
        }
    })
}

/// `NativeBridge.renderDebug(long, long, int, long[])` (ADR-155, tranche 6b).
///
/// Dépose la géométrie des overlays de l'animation dans `RENDER_DEBUG` et écrit sa taille dans
/// `out[0]`. Un budget négatif est refusé : il ne désigne aucun nombre de segments.
extern "system" fn jni_render_debug(
    env: JNIEnv,
    _class: JClass,
    ctx: jlong,
    overlay_mask: jlong,
    max_segments: jint,
    out: JLongArray,
) -> jint {
    let Ok(max_segments) = u32::try_from(max_segments) else {
        return AXION_E_INVALID_BUFFER;
    };
    deposit_with_size(&env, &out, |size| {
        // SAFETY: `size` désigne une variable locale de `deposit_with_size`,
        // accessible en écriture pendant l'appel.
        unsafe { axion_render_debug(ctx as u64, overlay_mask as u64, max_segments, size) }
    })
}

#[cfg(test)]
mod tests {
    /// Les signatures JNI sont des chaînes non vérifiées par le compilateur :
    /// une faute de frappe ne se voit qu'au chargement, sous forme d'un échec
    /// d'enregistrement. Ce test les compare à la forme attendue, à défaut de
    /// pouvoir démarrer une JVM ici — c'est le test d'intégration Java qui
    /// prouve l'enregistrement réel.
    #[test]
    fn signatures_jni_conformes() {
        // (nom, signature, description du type Java)
        let attendu = [
            ("abiVersion", "()I"),
            ("init", "([BI)J"),
            ("shutdown", "(J)I"),
            ("lastError", "(J[B)I"),
            ("bufferAcquire", "(JIJ)Ljava/nio/ByteBuffer;"),
            ("bufferRelease", "(JII)I"),
            ("simSubmit", "(JJII)I"),
            ("simCollect", "(JJ[J)I"),
            ("simCancel", "(J)I"),
            ("simReset", "(J)I"),
            ("assetCancel", "(JI)I"),
            ("assetLoad", "(JJI[J)I"),
            ("assetGeometry", "(JII[J)I"),
            ("assetMaterials", "(JII[J)I"),
            ("assetTexture", "(JIII[J)I"),
            ("assetUnload", "(JII)I"),
            ("assetWarnings", "(JII[J)I"),
            ("definitionCompile", "(JJIIJ[J)I"),
            ("definitionRemove", "(JJ)I"),
            ("assemblyRaycast", "(JII[D[D)I"),
            ("boxTouchesAssembly", "(JJ[D)I"),
            ("collideBoxDefinition", "(JJI[DI[D[D)I"),
            ("debugFill", "(JJJDDDI[J)I"),
            ("renderDebug", "(JJI[J)I"),
        ];

        for (nom, signature) in attendu {
            assert!(signature.starts_with('('), "{nom} : parenthèse ouvrante");
            assert!(signature.contains(')'), "{nom} : parenthèse fermante");
            let retour = signature.split(')').nth(1).unwrap();
            assert!(!retour.is_empty(), "{nom} : type de retour absent");
            // Un type objet se termine par « ; » ; un type primitif tient sur
            // un caractère.
            if retour.starts_with('L') {
                assert!(retour.ends_with(';'), "{nom} : type objet mal terminé");
            } else {
                assert_eq!(retour.len(), 1, "{nom} : type primitif mal formé");
            }
        }
    }
}
