//! T-1441, T-1442 — le champ par le réseau, à travers la vraie frontière (ADR-240) : `DEFORM_NET` rend à la récolte les impacts
//! que le champ a pris, et un client tient le champ d'un engin que son monde physique n'a pas toujours.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/caisse.rs"]
mod caisse;
mod common;

use ax_det::{ImpactCodes, QuantizedImpact};
use ax_model::buffer::{BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{create_assembly_flags, deform_regions_flags, opcode};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::handle::Handle;
use ax_net::impact::{read_block, write_block};
use axion_native::abi::{
    axion_collide_box_assembly, axion_deform_apply, axion_deform_replay,
    axion_deform_snapshot_write, axion_init, axion_metrics_export, axion_shutdown,
    AXION_COLLIDE_OUTPUT, AXION_COLLIDE_SWEEP, AXION_E_INVALID_HANDLE, AXION_OK, AXION_SIDE_SERVER,
};
use caisse::{create, digest, inscrire, last_error, materials, pas, put, raw, tick, DEFINITION};
use common::relacher;

fn blow(seq: u32, x: i32) -> QuantizedImpact {
    let compact = |v: f32| v.to_bits() >> 8;
    QuantizedImpact::from_codes(ImpactCodes {
        seq,
        region: 0,
        flags: 0,
        author: 0,
        point: [x, 307, 0],
        normal: [0, 32_767],
        shear: 0,
        tangent: [0, 0],
        deform_energy: compact(100_000.0),
        stress: compact(4.0e9),
        indenter_radius: compact(0.15),
        contact_area: compact(0.4),
    })
    .expect("impact admis")
}

/// Met des impacts dans `DEFORM_IN`, dans leur ordre.
fn feed(ctx: u64, blocks: &[(Handle, Vec<QuantizedImpact>)]) -> u32 {
    let mut bytes = Vec::new();
    let mut count = 0;
    for (assembly, impacts) in blocks {
        let mut inner = Vec::new();
        write_block(impacts, &mut inner).expect("bloc");
        let block = DeformBlock {
            assembly: *assembly,
            impact_count: impacts.len() as u32,
            bytes: &inner,
        };
        block.write_le(&mut bytes);
        count += impacts.len() as u32;
    }
    put(ctx, BufferKind::DeformIn, &bytes, count as usize);
    count
}

fn replay(ctx: u64, count: u32) {
    let mut pages = 0;
    // SAFETY: `pages` est une variable locale.
    let code = unsafe { axion_deform_replay(ctx, count, &raw mut pages) };
    assert_eq!(code, AXION_OK, "{}", last_error(ctx));
}

/// La charge de `DEFORM_NET`, puis le tampon rendu.
fn sent(ctx: u64, bytes: u32) -> Vec<u8> {
    let info = common::acquerir(ctx, BufferKind::DeformNet, 0);
    // SAFETY: le tampon est acquis, et la vue meurt avant qu'il ne soit rendu.
    let view =
        unsafe { std::slice::from_raw_parts(info.ptr, usize::try_from(info.capacity).unwrap()) };
    let out = view[HEADER_BYTES..HEADER_BYTES + bytes as usize].to_vec();
    relacher(ctx, info);
    out
}

/// Valeur d'une métrique, lue dans l'export JSON de la session (R-502).
fn metrique(ctx: u64, nom: &str) -> u64 {
    let mut needed = 0usize;
    // SAFETY: la première passe ne demande que la taille.
    let code = unsafe { axion_metrics_export(ctx, std::ptr::null_mut(), 0, &raw mut needed) };
    assert_eq!(code, AXION_OK, "taille de l'export");
    let mut buffer = vec![0u8; needed];
    let mut written = 0usize;
    // SAFETY: `buffer` a la capacité annoncée.
    let code =
        unsafe { axion_metrics_export(ctx, buffer.as_mut_ptr(), buffer.len(), &raw mut written) };
    assert_eq!(code, AXION_OK, "export");
    let json = String::from_utf8(buffer).expect("export UTF-8");
    let marque = format!("\"name\": \"{nom}\"");
    json.lines()
        .find(|ligne| ligne.contains(&marque))
        .and_then(|ligne| ligne.split("\"value\": ").nth(1))
        .map(|valeur| {
            valeur
                .chars()
                .take_while(char::is_ascii_digit)
                .collect::<String>()
        })
        .and_then(|chiffres| chiffres.parse().ok())
        .unwrap_or_else(|| panic!("{nom} absente de l'export : {json}"))
}

fn hold(handle: Handle, definition: u64, flags: u32) -> (u32, Vec<u8>) {
    let mut payload = [handle.index, handle.generation, 0, 0, 8, flags]
        .iter()
        .flat_map(|word| word.to_le_bytes())
        .collect::<Vec<u8>>();
    payload.extend_from_slice(&definition.to_le_bytes());
    (opcode::SET_DEFORM_REGIONS, payload)
}

const HELD: u32 = deform_regions_flags::REPLAYED | deform_regions_flags::FROM_DEFINITION;

/// La hauteur où se pose une boîte qui tombe sur l'engin du rang `index`, sa caisse centrée à 100 blocs de haut.
fn landing(ctx: u64, handle: Handle) -> f64 {
    let x = f64::from(handle.index) * 10.0;
    let pose = [x, 100.0, 0.0, 0.0, 0.0, 0.0, 1.0];
    let input = [
        x - 0.05,
        102.0,
        -0.05,
        x + 0.05,
        103.8,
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
            raw(handle),
            DEFINITION,
            AXION_COLLIDE_SWEEP,
            pose.as_ptr(),
            1,
            input.as_ptr(),
            out.as_mut_ptr(),
        )
    };
    assert_eq!(code, AXION_OK);
    102.0 - 3.0 * out[2]
}

#[test]
fn t1441_t1442_le_champ_passe_par_le_reseau() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    inscrire(ctx);
    let (server, a) = create(2, 0);
    let (other, b) = create(3, 0);
    let result = pas(ctx, &[materials(2.5e8), a, b]);
    assert_eq!(result.net_bytes, 0, "rien n'a bougé, rien ne part");

    // T-1441 — 70 impacts au serveur, un rang répété, un autre engin : à la récolte, des blocs de 64 au plus, par engin.
    let blows: Vec<_> = (1..=70)
        .map(|n| blow(n * 2, (n as i32 % 9 - 4) * 100))
        .collect();
    let count = feed(ctx, &[(other, vec![blow(1, 0)]), (server, blows.clone())]);
    let mut pages = 0;
    // SAFETY: `pages` est une variable locale.
    assert_eq!(
        unsafe { axion_deform_apply(ctx, count, &raw mut pages) },
        AXION_OK
    );
    let again = feed(ctx, &[(server, vec![blow(140, 0), blow(141, 0)])]);
    // SAFETY: `pages` est une variable locale.
    assert_eq!(
        unsafe { axion_deform_apply(ctx, again, &raw mut pages) },
        AXION_OK
    );
    let result = pas(ctx, &[]);
    let payload = sent(ctx, result.net_bytes);
    // T-1458 : ce que pèsent ces chocs et l'instantané du champ qu'ils laissent ; `--nocapture` les montre.
    let mut size = 0;
    // SAFETY: `size` est une variable locale.
    let code = unsafe { axion_deform_snapshot_write(ctx, raw(server), &raw mut size) };
    assert_eq!(code, AXION_OK);
    println!(
        "T-1458 : 72 impacts en {} octets, un instantané d'une région en {size} octets",
        payload.len()
    );
    let mut rest = &payload[..];
    let mut blocks = Vec::new();
    while !rest.is_empty() {
        let (block, used) = DeformBlock::read_le(rest).expect("bloc entier");
        let impacts = read_block(block.bytes, 64, 1).expect("bloc du réseau");
        assert_eq!(impacts.len(), block.impact_count as usize);
        blocks.push((block.assembly, impacts));
        rest = &rest[used..];
    }
    let mut last = blows;
    last.push(blow(141, 0));
    let tail = last.split_off(64);
    assert_eq!(
        blocks,
        [(server, last), (server, tail), (other, vec![blow(1, 0)])],
        "le rang 140, déjà vu, ne part pas"
    );
    assert_eq!(pas(ctx, &[]).net_bytes, 0, "une seule fois");

    // T-1442 — un client tient le champ d'un engin sans corps : mêmes blocs, même empreinte, même forme pour les joueurs.
    let held = Handle::new(12, 1);
    tick(ctx, &[hold(held, DEFINITION, HELD)]);
    assert_eq!(digest(ctx, held), Ok(Vec::new()));
    let flat = landing(ctx, held);
    assert!((flat - 100.3).abs() < 1.0e-3, "{flat}");
    let mine: Vec<_> = blocks
        .iter()
        .filter(|(of, _)| *of == server)
        .map(|(_, impacts)| (held, impacts.clone()))
        .collect();
    let count = feed(ctx, &mine);
    assert_eq!(tick(ctx, &[]), 0, "un pas prédit ne refait rien");
    replay(ctx, count);
    assert_eq!(digest(ctx, held), digest(ctx, server));
    let hollow = landing(ctx, held);
    assert!(hollow < flat - 0.02, "{hollow}");
    assert_eq!(pas(ctx, &[]).net_bytes, 0, "un rejeu n'envoie rien");

    // Le monde prédit crée le corps, en proxy puis pour de bon, et le retire : le champ et la forme restent.
    let gone = |handle: Handle| {
        let payload = [handle.index.to_le_bytes(), handle.generation.to_le_bytes()].concat();
        (opcode::REMOVE_ASSEMBLY, payload)
    };
    let marked = digest(ctx, held);
    for flags in [create_assembly_flags::KINEMATIC, 0] {
        tick(ctx, &[create(12, flags).1]);
        assert_eq!(digest(ctx, held), marked);
        assert!((landing(ctx, held) - hollow).abs() < 1.0e-6);
        // Le corps neuf naît droit : le rejeu suivant lui rend la forme, une fois.
        let refits = || metrique(ctx, "axion.refit.applied");
        let before = refits();
        replay(ctx, 0);
        assert!(refits() > before, "le corps reprend sa forme");
        let after = refits();
        replay(ctx, 0);
        assert_eq!(refits(), after);
        // Retiré et refait sans rejeu entre les deux : le corps est neuf quand même.
        tick(ctx, &[gone(held)]);
        tick(ctx, &[create(12, flags).1]);
        replay(ctx, 0);
        assert!(refits() > after, "le corps refait reprend sa forme");
        tick(ctx, &[gone(held)]);
        assert_eq!(digest(ctx, held), marked);
        assert!((landing(ctx, held) - hollow).abs() < 1.0e-6);
        replay(ctx, 0);
    }

    // Le redonner l'efface ; le rendre l'oublie, et l'assembly suivante du même nom naît comme toute autre.
    tick(ctx, &[hold(held, DEFINITION, HELD)]);
    replay(ctx, 0);
    assert_eq!(digest(ctx, held), Ok(Vec::new()));
    assert!((landing(ctx, held) - flat).abs() < 1.0e-6, "droite");
    tick(ctx, &[hold(held, 0, HELD)]);
    assert_eq!(digest(ctx, held), Err(AXION_E_INVALID_HANDLE));
    tick(ctx, &[create(12, 0).1]);
    tick(ctx, &[gone(held)]);
    assert_eq!(digest(ctx, held), Err(AXION_E_INVALID_HANDLE));
    // Une definition absente ne tient rien ; une forme fausse se refuse.
    tick(ctx, &[hold(held, 77, HELD)]);
    assert_eq!(digest(ctx, held), Err(AXION_E_INVALID_HANDLE));
    for flags in [
        deform_regions_flags::FROM_DEFINITION,
        HELD | 1 << 3,
        deform_regions_flags::REPLAYED | deform_regions_flags::TEARS,
    ] {
        tick(ctx, &[hold(held, DEFINITION, flags)]);
        assert!(last_error(ctx).contains("E-8010"));
        assert_eq!(digest(ctx, held), Err(AXION_E_INVALID_HANDLE));
    }
    let (op, mut long) = hold(held, DEFINITION, HELD);
    long.push(0);
    tick(ctx, &[(op, long)]);
    assert_eq!(digest(ctx, held), Err(AXION_E_INVALID_HANDLE));

    // Tout rendu, la session se ferme.
    for kind in [
        BufferKind::SimIn,
        BufferKind::DeformIn,
        BufferKind::NetOut,
        BufferKind::SimOut,
        BufferKind::Events,
    ] {
        relacher(ctx, common::acquerir(ctx, kind, 0));
    }
    assert_eq!(unsafe { axion_shutdown(ctx) }, AXION_OK);
}
