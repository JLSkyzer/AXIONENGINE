//! Un corps que le moteur endort de lui-même (FM-22, R-612, R-613) au milieu de corps qui bougent encore (T-1782).
//!
//! Le solveur n'endort que des piles entières. Un corps endormi seul y reste, et son poids s'ajoutait à chaque pas sans qu'aucun
//! contact ne le retienne plus : une voiture écrasée traversait le sol sous l'engin qui l'écrasait.

use ax_math::{Quat, Vec3};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, ContactMaterial, PhysicsConfig, PhysicsWorld, Shape,
};

const DT: f32 = 1.0 / 60.0;

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(DT, 4).expect("configuration"));
    caisse(&mut world, BodyKind::Static, [40.0, 0.5, 40.0], -0.5, 0.0);
    world
}

/// Une caisse centrée en `y`, de frottement `friction`.
fn caisse(
    world: &mut PhysicsWorld,
    kind: BodyKind,
    half_extents: [f32; 3],
    y: f32,
    friction: f32,
) -> BodyId {
    let collider = BodyCollider {
        shape: Shape::Cuboid { half_extents },
        density: 100.0,
        material: ContactMaterial {
            friction,
            ..ContactMaterial::default()
        },
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    };
    world
        .add_assembly(kind, Vec3::new(0.0, y, 0.0), Quat::IDENTITY, &[collider])
        .expect("corps valide")
}

fn pas(world: &mut PhysicsWorld, count: usize) {
    for _ in 0..count {
        world.advance(DT);
    }
}

fn place(world: &PhysicsWorld, id: BodyId) -> Vec3 {
    world.pose(id).expect("corps présent").translation
}

/// Donne au corps la vitesse `dv` le long de X.
fn pousser(world: &mut PhysicsWorld, id: BodyId, half: [f32; 3], dv: f32) {
    let mass = 100.0 * 8.0 * half[0] * half[1] * half[2];
    world.apply_impulse(id, Vec3::X * mass * dv, Vec3::ZERO, false);
}

/// Un plateau sur le sol, un palet qui glisse dessus sans frottement : le plateau s'endort, le palet non.
#[test]
fn t1782_un_corps_endormi_sous_un_corps_qui_bouge_reste_sur_son_appui() {
    let mut world = monde();
    let plateau = caisse(&mut world, BodyKind::Dynamic, [4.0, 0.5, 2.0], 0.5, 0.0);
    let palet = [0.25, 0.25, 0.25];
    let glisse = caisse(&mut world, BodyKind::Dynamic, palet, 1.25, 0.0);
    pas(&mut world, 30);
    pousser(&mut world, glisse, palet, 1.0);
    pas(&mut world, 5);
    let (avant, depart) = (place(&world, plateau), place(&world, glisse));
    world.suspend_assembly(plateau);
    for rang in 1..=60 {
        world.advance(DT);
        let chute = avant.y - place(&world, plateau).y;
        assert!(
            chute.abs() < 1.0e-3,
            "pas {rang} : le plateau a bougé de {chute} m"
        );
    }
    assert_eq!(
        world.is_sleeping(plateau),
        Some(true),
        "rien ne l'a réveillé"
    );
    let palet = place(&world, glisse);
    assert!(
        palet.x - depart.x > 0.9 && (palet.y - depart.y).abs() < 1.0e-2,
        "le palet glisse toujours dessus : {depart} puis {palet}"
    );
}

/// Ce qui porte un corps endormi s'en va : le corps se réveille et tombe, au lieu de rester en l'air.
#[test]
fn t1782_un_appui_qui_s_en_va_reveille_ce_qu_il_portait() {
    let mut world = monde();
    let bas = [0.5, 0.5, 0.5];
    let appui = caisse(&mut world, BodyKind::Dynamic, bas, 0.5, 0.0);
    let porte = caisse(&mut world, BodyKind::Dynamic, [0.5, 0.25, 0.5], 1.25, 0.0);
    pas(&mut world, 30);
    world.suspend_assembly(porte);
    pousser(&mut world, appui, bas, 3.0);
    pas(&mut world, 120);
    let reste = place(&world, porte).y;
    assert!(
        (reste - 0.25).abs() < 2.0e-2,
        "le corps porté est posé au sol, pas à {reste} m"
    );
}

/// Une pile endormie pièce par pièce, sous un palet qui la tient éveillée : en réveiller une réveille les autres.
#[test]
fn t1782_reveiller_un_corps_reveille_ceux_qui_dorment_avec_lui() {
    let mut world = monde();
    let bas = [4.0, 0.5, 2.0];
    let camion = caisse(&mut world, BodyKind::Dynamic, bas, 0.5, 0.0);
    let charge = caisse(&mut world, BodyKind::Dynamic, [2.0, 0.25, 1.0], 1.25, 1.0);
    let palet = [0.25, 0.25, 0.25];
    let glisse = caisse(&mut world, BodyKind::Dynamic, palet, 1.75, 0.0);
    pas(&mut world, 30);
    pousser(&mut world, glisse, palet, 0.5);
    pas(&mut world, 5);
    world.suspend_assembly(camion);
    world.suspend_assembly(charge);
    pas(&mut world, 10);
    assert_eq!(
        [camion, charge, glisse].map(|id| world.is_sleeping(id)),
        [Some(true), Some(true), Some(false)],
        "la pile dort, le palet non"
    );
    pousser(&mut world, camion, bas, 1.0);
    pas(&mut world, 2);
    assert_eq!(
        [camion, charge].map(|id| world.is_sleeping(id)),
        [Some(false); 2],
        "le camion part, sa charge ne reste pas un mur"
    );
}
