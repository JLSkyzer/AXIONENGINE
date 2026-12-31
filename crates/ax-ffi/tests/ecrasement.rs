//! T-1711 — l'écrasement finit où que l'engin se pose (14.14, CAP-125, CAP-126, R-1180), par la vraie frontière et sans jeu.
//!
//! T-1621 le jugeait en jeu à une seule place : vert deux fois, puis le tombereau a marqué le buggy à chaque tick sans jamais
//! s'arrêter, pour quelques centimètres d'écart. Ici, le même buggy de tôle passe sous un engin posé à vingt-quatre places.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/choc.rs"]
mod choc;
mod common;

use ax_model::dm::commands::opcode;
use ax_model::dm::geometry::{Transform, WorldTransform};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, ColliderDesc, ColliderShape};
use ax_model::dm::scene::NONE_U16;
use axion_native::abi::{axion_deform_digest, axion_init, AXION_OK, AXION_SIDE_SERVER};
use choc::{
    defn, inscrire, joueurs, materiaux, modele, tick, ACIER, ASSET, DEFINITION, PIERRE, TOLE,
};
use common::{creation, Modele};

const PLACES: usize = 24;
/// Le dessus de la dalle, en mètres.
const SOL: f64 = 97.0;
/// Des ticks pour tomber, écraser et se poser.
const TICKS: usize = 700;
/// Sans une marque de plus pendant deux secondes, l'écrasement est arrêté : la règle de T-1621.
const CALME: usize = 40;

/// Une dalle de pierre d'un bloc dans la section `(x, 6, 0)`.
fn dalle(x: i32) -> (u32, Vec<u8>) {
    let mut payload = 0u64.to_le_bytes().to_vec();
    for value in [x, 6, 0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload.extend_from_slice(&1u32.to_le_bytes());
    payload.extend_from_slice(&PIERRE.to_le_bytes());
    payload.extend_from_slice(&[0u8; 6]);
    for value in [0.0f32, 0.0, 0.0, 16.0, 1.0, 16.0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    (opcode::SET_WORLD_COLLISION, payload)
}

/// L'engin : 4,2 t d'acier sur deux longs patins, à la place des chenilles.
fn engin() -> Modele {
    let patin = |x: f32| ColliderDesc {
        shape: ColliderShape::Box {
            half_extents: [0.2, 0.25, 1.4],
        },
        local: Transform {
            translation: [x, 0.25, 0.0],
            ..Transform::identity()
        },
        material: ACIER,
        _pad: 0,
        group: u32::MAX,
        mask: u32::MAX,
        flags: 0,
        density: 1000.0,
        damage_zone: NONE_U16,
        part: NONE_U16,
        region: NONE_U16,
        _pad2: 0,
        hull_points_offset: 0,
        hull_points_count: 0,
    };
    let mut body = BodyDesc::undeclared(2);
    body.mass = 4200.0;
    body.center_of_mass = [0.0, 0.5, 0.0];
    Modele::seul(vec![patin(-0.8), patin(0.8)], body)
}

fn empreinte(ctx: u64, handle: Handle) -> Vec<u8> {
    let raw = u64::from(handle.index) | u64::from(handle.generation) << 32;
    let (mut out, mut length) = (vec![0u8; 4096], 0);
    // SAFETY: `out` a la capacité annoncée, `length` est local.
    let code =
        unsafe { axion_deform_digest(ctx, raw, out.as_mut_ptr(), out.len(), &raw mut length) };
    assert_eq!(code, AXION_OK);
    assert!(length <= out.len());
    out.truncate(length);
    out
}

#[test]
fn t1711_l_ecrasement_finit_ou_que_l_engin_se_pose() {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    // Le buggy d'exemple sans ses roues, posé sur son châssis : 340 kg, ses trois parts en tôle.
    let mut body = BodyDesc::undeclared(2);
    body.mass = 340.0;
    body.center_of_mass = [0.0, 0.45, 0.0];
    let buggy = defn(
        body,
        &[
            ("chassis", TOLE, 600.0),
            ("carrosserie", TOLE, 250.0),
            ("capot", TOLE, 80.0),
        ],
    );
    inscrire(ctx, ASSET, &modele("buggy", ASSET), &[(DEFINITION, buggy)]);
    assert_eq!(engin().inscrire(ctx, DEFINITION + 1), AXION_OK);

    let en_travers = [
        0.0,
        core::f32::consts::FRAC_1_SQRT_2,
        0.0,
        core::f32::consts::FRAC_1_SQRT_2,
    ];
    let pas = |mut commands: Vec<(u32, Vec<u8>)>| {
        commands.push(joueurs(PLACES));
        tick(ctx, &commands)
    };
    let couples: Vec<(Handle, Handle, f64)> = (0..PLACES as u32)
        .map(|rang| {
            // De 2,3 cm en 2,3 cm : une maille du buggy est parcourue plusieurs fois, jamais au même endroit.
            let ecart = f64::from(rang) * 0.023;
            (
                Handle::new(2 * rang + 1, 1),
                Handle::new(2 * rang + 2, 1),
                ecart,
            )
        })
        .collect();
    let centre = |rang: usize| rang as f64 * 16.0 + 8.0;
    let mut commands = vec![materiaux()];
    for (rang, (dessous, _, _)) in couples.iter().enumerate() {
        commands.push(dalle(rang as i32));
        let spawn = WorldTransform {
            position: [centre(rang), SOL, 8.0],
            rotation: en_travers,
        };
        commands.push((
            opcode::CREATE_ASSEMBLY,
            creation(*dessous, 0, spawn, DEFINITION, 0, None),
        ));
    }
    pas(commands);
    for _ in 0..40 {
        pas(Vec::new());
    }
    for (rang, (dessous, _, _)) in couples.iter().enumerate() {
        assert!(
            empreinte(ctx, *dessous).is_empty(),
            "place {rang} : intact avant l'engin"
        );
    }
    pas(couples
        .iter()
        .enumerate()
        .map(|(rang, (_, dessus, ecart))| {
            let spawn = WorldTransform {
                position: [centre(rang) + ecart, SOL + 1.6, 8.0 + ecart * 0.5],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            (
                opcode::CREATE_ASSEMBLY,
                creation(*dessus, 0, spawn, DEFINITION + 1, 0, None),
            )
        })
        .collect());

    let mut vues: Vec<Vec<u8>> = vec![Vec::new(); PLACES];
    let mut marques = [0usize; PLACES];
    let mut derniere = [0usize; PLACES];
    for t in 0..TICKS {
        pas(Vec::new());
        for (rang, (dessous, _, _)) in couples.iter().enumerate() {
            let vue = empreinte(ctx, *dessous);
            if vue != vues[rang] {
                vues[rang] = vue;
                marques[rang] += 1;
                derniere[rang] = t;
            }
        }
    }
    for (rang, (_, _, ecart)) in couples.iter().enumerate() {
        println!(
            "écart {:5.1} cm | {:3} marques, la dernière au tick {:3}",
            ecart * 100.0,
            marques[rang],
            derniere[rang]
        );
    }
    for rang in 0..PLACES {
        assert!(marques[rang] > 0, "place {rang} : la tôle garde une marque");
        assert!(
            derniere[rang] + CALME < TICKS,
            "place {rang} : l'écrasement ne s'arrête pas, {} marques, la dernière au tick {}",
            marques[rang],
            derniere[rang]
        );
    }
}
