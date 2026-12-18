//! Les ballasts (ADR-213 D6, tranche 4) : un ballast est une masse que le corps porte à son node, posée par la même
//! commande que les charges portées (`SET_LOADS`, ADR-217 D7). Plonger, remonter et l'assiette en viennent seuls.

use ax_math::{Quat, Vec3};
use ax_physics::{
    BodyCollider, BodyFloat, BodyId, BodyKind, BodyLoad, BodyWater, ContactMaterial, FluidVolume,
    PhysicsConfig, PhysicsWorld, Shape,
};

const TICK: f32 = 1.0 / 60.0;

/// Un bassin profond : `[-16, 16]` en x et z, du fond `-30` à la surface `0`.
fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    world.set_fluid_volumes(
        [0, 0, 0],
        vec![FluidVolume {
            min: Vec3::new(-16.0, -30.0, -16.0),
            max: Vec3::new(16.0, 0.0, 16.0),
            density: 1000.0,
        }],
    );
    world
}

/// Une coque de 1 × 1 × 4 m, de 800 kg (200 kg/m³), portée par un flotteur de sa taille (4 m³) : à vide, elle flotte
/// enfoncée d'un cinquième de sa hauteur.
fn coque(world: &mut PhysicsWorld, centre: Vec3) -> BodyId {
    let id = world
        .add_assembly(
            BodyKind::Dynamic,
            centre,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.5, 2.0],
                },
                density: 200.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("une coque est valide");
    assert!(world.set_body_water(
        id,
        BodyWater {
            floats: vec![BodyFloat {
                center: Vec3::ZERO,
                rotation: Quat::IDENTITY,
                size: Vec3::new(1.0, 1.0, 4.0),
                volume: 4.0,
            }],
            drag: Some(Vec3::new(4.0, 4.0, 1.0)),
            damping: Some(1.0),
        },
    ));
    id
}

/// Les deux caisses de ballast, à l'avant (−z) et à l'arrière, chacune de `avant` et `arriere` kg.
fn ballasts(avant: f32, arriere: f32) -> Vec<BodyLoad> {
    [(avant, -1.5f32), (arriere, 1.5)]
        .into_iter()
        .filter(|(masse, _)| *masse > 0.0)
        .map(|(mass, z)| BodyLoad {
            mass,
            center: Vec3::new(0.0, -0.2, z),
            rotation: Quat::IDENTITY,
            size: Vec3::new(0.8, 0.4, 0.8),
        })
        .collect()
}

fn avancer(world: &mut PhysicsWorld, secondes: f32) {
    for _ in 0..(secondes / TICK).round() as u32 {
        world.advance(TICK);
    }
}

fn hauteur(world: &PhysicsWorld, id: BodyId) -> f32 {
    world.pose(id).expect("le corps existe").translation.y
}

/// Le tangage, en degrés : positif nez (−z) en haut.
fn tangage(world: &PhysicsWorld, id: BodyId) -> f32 {
    let avant = world.pose(id).expect("le corps existe").rotation * Vec3::NEG_Z;
    avant.y.asin().to_degrees()
}

#[test]
fn t511_des_ballasts_pleins_font_plonger_puis_vides_remonter() {
    let mut world = monde();
    let id = coque(&mut world, Vec3::new(0.0, 0.0, 0.0));
    avancer(&mut world, 20.0);
    // À vide : 800 kg sur 4 m³, l'origine à 0,5 − 0,2 = 0,3 m au-dessus de la surface.
    let vide = hauteur(&world, id);
    assert!((vide - 0.3).abs() < 0.03, "à vide : {vide}");

    // Pleins : 2 × 1 800 kg, 4 400 kg pour 4 000 kg d'eau déplacée toute immergée : la coque descend sous la surface et
    // y continue, plus lourde que l'eau qu'elle déplace.
    assert!(world.set_body_loads(id, &ballasts(1800.0, 1800.0)));
    avancer(&mut world, 10.0);
    let plongee = hauteur(&world, id);
    assert!(
        plongee < -1.5,
        "ballasts pleins, la coque plonge : {plongee}"
    );
    let mut descend = world.velocity(id).expect("le corps existe").y;
    assert!(descend < 0.0, "elle descend encore : {descend} m/s");

    // Vidés : elle remonte et reprend sa hauteur à vide.
    assert!(world.set_body_loads(id, &[]));
    avancer(&mut world, 40.0);
    let remontee = hauteur(&world, id);
    assert!(
        (remontee - vide).abs() < 0.03,
        "ballasts vides : {remontee}, à vide {vide}"
    );
    descend = world.velocity(id).expect("le corps existe").y;
    assert!(descend.abs() < 0.05, "au repos : {descend} m/s");
}

#[test]
fn t511_la_masse_d_un_ballast_s_ajoute_au_corps_et_s_en_retire_au_bit_pres() {
    let mut world = monde();
    let id = coque(&mut world, Vec3::new(0.0, 0.0, 0.0));
    let origine = world.body_mass(id).expect("le corps existe");
    assert!(
        (origine - 800.0).abs() < 1e-3,
        "masse d'origine : {origine}"
    );
    assert!(world.set_body_loads(id, &ballasts(500.0, 250.0)));
    let chargee = world.body_mass(id).expect("le corps existe");
    assert!((chargee - 1550.0).abs() < 1e-2, "chargée : {chargee}");
    assert!(world.set_body_loads(id, &[]));
    assert_eq!(
        world.body_mass(id).expect("le corps existe").to_bits(),
        origine.to_bits(),
        "vidée, la masse d'origine au bit près"
    );
}

#[test]
fn t511_un_ballast_avant_plein_met_le_nez_en_bas_un_arriere_le_releve() {
    // 2 000 kg pour 4 m³ : la coque flotte à mi-hauteur ; seule la répartition du ballast change.
    let assiette = |avant: f32, arriere: f32| {
        let mut world = monde();
        let id = coque(&mut world, Vec3::new(0.0, 0.0, 0.0));
        assert!(world.set_body_loads(id, &ballasts(avant, arriere)));
        avancer(&mut world, 30.0);
        tangage(&world, id)
    };
    let droit = assiette(600.0, 600.0);
    let nez_bas = assiette(1200.0, 0.0);
    let nez_haut = assiette(0.0, 1200.0);
    assert!(droit.abs() < 1.0, "ballasts égaux, à plat : {droit}°");
    assert!(nez_bas < -3.0, "ballast avant : {nez_bas}°");
    assert!(nez_haut > 3.0, "ballast arrière : {nez_haut}°");
    assert!(
        (nez_bas + nez_haut).abs() < 0.5,
        "symétrie : {nez_bas}° et {nez_haut}°"
    );
}
