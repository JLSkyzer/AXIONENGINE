//! Mesure du pas de simulation quand des corps glissent sur les jointures des tuiles du sol (C-38, ADR-202).
//!
//! Le crochet des faces enfouies (ADR-202) s'appelle pour chaque variété de contact d'un corps avec une tuile en boîtes,
//! à chaque sous-pas : son pire cas est un sol fait de nombreuses tuiles, couvert de caisses qui le touchent toutes et
//! glissent d'une tuile à l'autre. La scène : un sol plat de 8 × 8 sections (64 tuiles d'une dalle), 1 024 caisses d'un
//! bloc, une sur quatre à cheval sur une jointure, relancées tous les dix ticks à 4 m/s le long de x ou de z, dans un sens
//! puis dans l'autre, pour qu'aucune ne s'endorme. Le chronomètre entoure `advance_all`, comme `axion_sim_collect` ;
//! 20 ticks de chauffe, puis 200 ticks mesurés, cinq fois.
//!
//! ```bash
//! cargo run --release -p ax-physics --example charge_jointures
//! ```

use std::time::Instant;

use ax_math::{Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{BodyCollider, BodyKind, ContactMaterial, Handle, Shape, SimDriver};

const DIM: u64 = 0;
const TICK_DT: f32 = 1.0 / 20.0;
const SECTIONS: i32 = 8;
const PAR_COTE: u32 = 32;
const CHAUFFE: usize = 20;
const MESURES: usize = 200;
const PASSES: usize = 5;
/// Une caisse d'un bloc à 500 kg/m³.
const MASSE: f32 = 500.0;

fn scene() -> SimDriver {
    let mut driver = SimDriver::new();
    for x in 0..SECTIONS {
        for z in 0..SECTIONS {
            driver.set_world_tile(
                DIM,
                [x, 0, z],
                &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
                ContactMaterial::default(),
            );
        }
    }
    for i in 0..PAR_COTE {
        for j in 0..PAR_COTE {
            // Quatre caisses par section le long de x : la dernière à cheval sur la jointure (x = 16 k), les autres au
            // milieu de la tuile.
            let x = f64::from(i / 4) * 16.0 + f64::from(i % 4 + 1) * 4.0 - 0.25;
            let z = 2.0 + f64::from(j) * 4.0;
            let index = i * PAR_COTE + j;
            let handle = Handle::new(index + 1, 1);
            let centre = [x, 1.5, z];
            driver.create_assembly(
                DIM,
                handle,
                WorldTransform {
                    position: centre,
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Cuboid {
                        half_extents: [0.5; 3],
                    },
                    density: MASSE,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            );
        }
    }
    driver
}

/// Relance chaque caisse à 4 m/s, le long de x pour les unes, de z pour les autres, dans le sens de `signe`.
fn relancer(driver: &mut SimDriver, signe: f32) {
    let caisses: Vec<_> = driver.collect_states();
    for etat in caisses {
        let le_long = if etat.handle.index % 2 == 0 {
            Vec3::X
        } else {
            Vec3::Z
        };
        let actuelle = Vec3::from(etat.lin_vel);
        let voulue = le_long * (4.0 * signe);
        let centre = Vec3::new(
            etat.position[0] as f32,
            etat.position[1] as f32,
            etat.position[2] as f32,
        );
        driver.apply_impulse(
            etat.handle,
            ax_model::dm::commands::ROOT_BODY,
            (voulue - actuelle) * MASSE,
            centre,
            false,
        );
    }
}

fn main() {
    for passe in 1..=PASSES {
        let mut driver = scene();
        let mut signe = 1.0;
        for tick in 0..CHAUFFE {
            if tick % 10 == 0 {
                relancer(&mut driver, signe);
                signe = -signe;
            }
            driver.advance_all(TICK_DT);
            let _ = driver.drain_events();
        }
        let mut durees: Vec<f64> = Vec::with_capacity(MESURES);
        for tick in 0..MESURES {
            if tick % 10 == 0 {
                relancer(&mut driver, signe);
                signe = -signe;
            }
            let debut = Instant::now();
            driver.advance_all(TICK_DT);
            durees.push(debut.elapsed().as_secs_f64() * 1000.0);
            let _ = driver.drain_events();
        }
        let moyenne = durees.iter().sum::<f64>() / durees.len() as f64;
        durees.sort_by(f64::total_cmp);
        let p95 = durees[(durees.len() * 95) / 100 - 1];
        let eveilles = driver
            .collect_states()
            .iter()
            .filter(|s| s.lin_vel.iter().any(|v| v.abs() > 1.0e-3))
            .count();
        println!(
            "passe {passe} : pas moyen {moyenne:.3} ms, p95 {p95:.3} ms, médian {:.3} ms ({eveilles} caisses encore en mouvement)",
            durees[durees.len() / 2]
        );
    }
}
