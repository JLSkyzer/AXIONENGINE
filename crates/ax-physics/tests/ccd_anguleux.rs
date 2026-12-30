//! Un corps rapide ne traverse pas le sol, quelles que soient sa forme et son orientation (C-31, fiche 5.23 ; correctif P10
//! du Rapier embarqué, ADR-152).
//!
//! Le défaut d'origine : le balayage arrêtait bien le corps à son premier contact, un coin. Le pas suivant, le solveur
//! annulait la vitesse de ce coin en faisant tourner le corps autour de lui, le centre continuait, et le balayage ne
//! disait plus rien d'une paire déjà en contact : le corps se vissait à travers la dalle.

use ax_math::{Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyKind, CompoundPart, ContactMaterial, Handle, Shape, SimDriver, SimSettings,
};

const DIM: u64 = 0;
const CORPS: Handle = Handle {
    index: 1,
    generation: 1,
};
const DT: f32 = 1.0 / 60.0;
/// Les tirs de chaque forme sur chaque sol à chaque vitesse, orientations et inclinaisons tirées d'une suite fixe.
const TIRS: u32 = 60;

/// Une suite fixe : le même essai joue toujours les mêmes tirs.
struct Suite(u32);

impl Suite {
    fn suivant(&mut self) -> f32 {
        self.0 = self.0.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        (self.0 >> 8) as f32 / 16_777_216.0
    }

    fn rotation(&mut self) -> Quat {
        let mut angle = || self.suivant() * core::f32::consts::TAU;
        Quat::from_rotation_y(angle())
            * Quat::from_rotation_x(angle())
            * Quat::from_rotation_z(angle())
    }
}

fn boite(x: f32, y: f32, z: f32) -> Shape {
    Shape::Cuboid {
        half_extents: [x, y, z],
    }
}

fn piece(translation: Vec3, shape: Shape) -> CompoundPart {
    CompoundPart {
        translation,
        rotation: Quat::IDENTITY,
        shape,
    }
}

fn formes() -> Vec<(&'static str, Shape)> {
    let coin = vec![
        [-1.0, -0.5, -0.5],
        [1.0, -0.5, -0.5],
        [1.0, -0.5, 0.5],
        [-1.0, -0.5, 0.5],
        [-1.0, 0.5, -0.5],
        [-1.0, 0.5, 0.5],
    ];
    let compose = vec![
        piece(Vec3::new(-0.6, 0.0, 0.0), boite(0.5, 0.4, 0.4)),
        piece(Vec3::new(0.6, 0.2, 0.0), boite(0.5, 0.2, 0.4)),
    ];
    vec![
        ("caisse", boite(1.0, 0.5, 0.5)),
        ("lame", boite(1.0, 0.1, 0.5)),
        ("coin", Shape::ConvexHull { points: coin }),
        ("composé", Shape::Compound { parts: compose }),
        (
            "capsule",
            Shape::Capsule {
                half_height: 0.7,
                radius: 0.4,
            },
        ),
        (
            "cylindre",
            Shape::Cylinder {
                half_height: 0.7,
                radius: 0.4,
            },
        ),
        (
            "cône",
            Shape::Cone {
                half_height: 0.7,
                radius: 0.5,
            },
        ),
        ("bille", Shape::Ball { radius: 0.5 }),
    ]
}

/// Un sol dont le dessus est en y = 1.
#[derive(Clone, Copy, Debug)]
enum Sol {
    /// Une seule boîte par section.
    Dalle { epaisseur: f32 },
    /// Seize boîtes par section, donc un collider composé.
    Bandes { epaisseur: f32 },
    /// Un champ de hauteurs : une surface sans épaisseur, qui vaut ici le sol d'un bloc qu'il remplace en jeu.
    Champ,
}

impl Sol {
    fn epaisseur(self) -> f32 {
        match self {
            Self::Dalle { epaisseur } | Self::Bandes { epaisseur } => epaisseur,
            Self::Champ => 1.0,
        }
    }

    fn poser(self, driver: &mut SimDriver) {
        let bas = 1.0 - self.epaisseur();
        let boites: Vec<[f32; 6]> = match self {
            Self::Dalle { .. } => vec![[0.0, bas, 0.0, 16.0, 1.0, 16.0]],
            Self::Bandes { .. } => (0..16u8)
                .map(|i| [f32::from(i), bas, 0.0, f32::from(i) + 1.0, 1.0, 16.0])
                .collect(),
            Self::Champ => Vec::new(),
        };
        let matiere = ContactMaterial::default();
        for x in -1..=1 {
            for z in -1..=1 {
                let section = [x, 0, z];
                let pose = if boites.is_empty() {
                    let plat = vec![1.0; 17 * 17];
                    driver.set_world_tile_heightfield(
                        DIM,
                        section,
                        17,
                        17,
                        plat,
                        [16.0, 1.0, 16.0],
                        matiere,
                    )
                } else {
                    driver.set_world_tile(DIM, section, &boites, matiere)
                };
                assert!(pose);
            }
        }
    }
}

/// Lance `forme` vers le sol à `vitesse`, et rend la hauteur la plus basse de son centre pendant quarante pas, ou jusqu'à ce
/// qu'il sorte du sol par le côté.
fn plus_bas(forme: &Shape, sol: Sol, vitesse: f32, suite: &mut Suite) -> f64 {
    let mut driver = SimDriver::with_settings(SimSettings::default());
    driver.apply_dimension_env(DIM, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
    sol.poser(&mut driver);
    let haut = 3.5 + f64::from(suite.suivant() * vitesse * DT);
    let rotation = suite.rotation();
    // Un tir sur deux est droit, l'autre penche jusqu'à 45°.
    let penche = (suite.suivant() * 2.0 - 1.0).max(0.0);
    driver.create_assembly(
        DIM,
        CORPS,
        WorldTransform {
            position: [8.0, haut, 8.0],
            rotation: rotation.to_array(),
        },
        BodyKind::Dynamic,
        &[BodyCollider {
            shape: forme.clone(),
            density: 500.0,
            material: ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }],
    );
    assert!(driver.set_speed_limit(CORPS, vitesse * 1.01));
    let cap = Vec3::new(penche, -1.0, 0.3 * penche).normalize();
    assert!(driver.set_assembly_velocity(CORPS, Some(cap * vitesse), None));
    let mut bas = f64::INFINITY;
    for _ in 0..40 {
        driver.advance_all(DT);
        let [x, y, z] = driver.collect_states()[0].position;
        if !(-15.0..31.0).contains(&x) || !(-15.0..31.0).contains(&z) {
            break;
        }
        bas = bas.min(y);
    }
    bas
}

fn aucune_traversee(sol: Sol) {
    let mut fautes = Vec::new();
    for (nom, forme) in formes() {
        for vitesse in [30.0, 60.0, 100.0, 300.0, 680.0, 3_400.0] {
            let mut suite = Suite(7);
            let passes: Vec<(u32, f64)> = (0..TIRS)
                .map(|tir| (tir, plus_bas(&forme, sol, vitesse, &mut suite)))
                .filter(|(_, bas)| *bas < f64::from(1.0 - sol.epaisseur()))
                .collect();
            if let Some((tir, bas)) = passes.first() {
                fautes.push(format!(
                    "{nom} à {vitesse} m/s : {} tirs sur {TIRS}, le premier est le {tir}, centre à y = {bas:.2}",
                    passes.len()
                ));
            }
        }
    }
    assert!(
        fautes.is_empty(),
        "{sol:?} traversé :\n{}",
        fautes.join("\n")
    );
}

#[test]
fn t1600_aucun_corps_ne_traverse_une_dalle_d_un_bloc() {
    aucune_traversee(Sol::Dalle { epaisseur: 1.0 });
}

#[test]
fn t1601_aucun_corps_ne_traverse_une_dalle_d_un_quart_de_bloc() {
    aucune_traversee(Sol::Dalle { epaisseur: 0.25 });
}

#[test]
fn t1602_aucun_corps_ne_traverse_un_sol_en_plusieurs_boites() {
    aucune_traversee(Sol::Bandes { epaisseur: 1.0 });
    aucune_traversee(Sol::Bandes { epaisseur: 0.25 });
}

#[test]
fn t1603_aucun_corps_ne_traverse_un_champ_de_hauteurs() {
    aucune_traversee(Sol::Champ);
}

#[test]
fn t1604_le_meme_tir_rend_les_memes_bits() {
    let forme = &formes()[2].1;
    let dalle = Sol::Dalle { epaisseur: 1.0 };
    let tir = || plus_bas(forme, dalle, 680.0, &mut Suite(1_234)).to_bits();
    assert_eq!(tir(), tir());
}
