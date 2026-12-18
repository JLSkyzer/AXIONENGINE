//! Mesure du pas de simulation et de la récolte sous la charge des volumes d'eau d'un lac
//! (C-38, R-642).
//!
//! L'essai en jeu du 2026-10-06 a vu le pas passer 4 à 9 ms dans son étape d'intégration avec
//! des cubes dans l'eau et près d'elle, puis, les cubes endormis par la dégradation, la récolte
//! coûter 8 à 11 ms hors du pas. La scène : un lac de 7 × 7 colonnes de sections, l'eau sur deux
//! sections de haut (de y = 32 à la surface, posée en y = 62 à 8/9 de bloc), un fond solide, et
//! six cubes flottants (densité 600). Le chronomètre entoure `advance_all`, puis
//! `collect_reports`, comme `axion_sim_collect`.
//!
//! La scène est jouée deux fois : l'eau en **une boîte par bloc**, ce que le pont Forge envoie,
//! puis **fusionnée** en une boîte par section et par hauteur d'eau.
//!
//! ADR-213, tranche 5 : l'eau fusionnée se rejoue avec la coque déclarée de chaque cube — huit
//! octants (sans bloc `water`), un flotteur, puis 64 flotteurs (le plafond de D2) — et avec deux
//! ballasts dont la masse change à chaque tick (`SET_LOADS`, D6) : le coût d'une cellule et celui
//! d'un ballast qui se remplit.
//!
//! ```bash
//! cargo run --release -p ax-physics --example charge_eau
//! ```

use std::time::Instant;

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyFloat, BodyKind, BodyLoad, ContactMaterial, Handle, Shape, SimDriver,
};

const DIM: u64 = 0;
const TICK_DT: f32 = 1.0 / 20.0;
/// Débit du planificateur de tuiles : `world.tiles_per_tick`, défaut 8.
const TILES_PER_TICK: usize = 8;
/// Masse volumique de l'eau douce, celle du pont Forge.
const WATER_DENSITY: f32 = 1000.0;
/// Hauteur d'un bloc d'eau sous l'air, celle que Minecraft donne à une source en surface.
const SURFACE_HEIGHT: f32 = 8.0 / 9.0;

/// L'eau d'une section : `full` couches pleines, puis, si `top`, une couche de surface de cette
/// hauteur. Une boîte par bloc d'eau.
/// Les boîtes de fluide d'une même masse volumique, au format de `set_world_fluid_tile` (ADR-213 D3).
fn dense(boxes: &[[f32; 6]], density: f32) -> Vec<[f32; 7]> {
    boxes
        .iter()
        .map(|b| [b[0], b[1], b[2], b[3], b[4], b[5], density])
        .collect()
}

fn water_per_block(full: u32, top: Option<f32>) -> Vec<[f32; 6]> {
    let mut boxes = Vec::new();
    for x in 0..16u32 {
        for z in 0..16u32 {
            let (fx, fz) = (x as f32, z as f32);
            for y in 0..full {
                let fy = y as f32;
                boxes.push([fx, fy, fz, fx + 1.0, fy + 1.0, fz + 1.0]);
            }
            if let Some(height) = top {
                let fy = full as f32;
                boxes.push([fx, fy, fz, fx + 1.0, fy + height, fz + 1.0]);
            }
        }
    }
    boxes
}

/// La même eau fusionnée : une boîte pour les couches pleines, une pour la surface.
fn water_merged(full: u32, top: Option<f32>) -> Vec<[f32; 6]> {
    let mut boxes = Vec::new();
    if full > 0 {
        boxes.push([0.0, 0.0, 0.0, 16.0, full as f32, 16.0]);
    }
    if let Some(height) = top {
        let fy = full as f32;
        boxes.push([0.0, fy, 0.0, 16.0, fy + height, 16.0]);
    }
    boxes
}

/// Une colonne du lac : le fond solide (section y = 1), l'eau pleine (y = 2), l'eau de surface
/// (y = 3 : quatorze couches pleines, puis la surface en y = 62).
#[derive(Clone, Copy)]
enum Tile {
    Floor,
    Water { full: u32, top: Option<f32> },
}

fn lake() -> Vec<([i32; 3], Tile)> {
    let mut tiles = Vec::new();
    for x in -4..=2 {
        for z in -3..=3 {
            tiles.push(([x, 1, z], Tile::Floor));
            tiles.push((
                [x, 2, z],
                Tile::Water {
                    full: 16,
                    top: None,
                },
            ));
            tiles.push((
                [x, 3, z],
                Tile::Water {
                    full: 14,
                    top: Some(SURFACE_HEIGHT),
                },
            ));
        }
    }
    tiles
}

fn floating_cube() -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.5, 0.5, 0.5],
        },
        density: 600.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

/// Le joueur, au bord du lac : sans lui, R-612 endormirait les cubes.
const OBSERVER: DVec3 = DVec3::new(-8.0, 64.0, 0.0);

/// Un tick tel que le jouent `axion_sim_submit` puis `axion_sim_collect` ; rend la durée
/// d'`advance_all` puis celle de `collect_reports`, en ms.
fn tick(driver: &mut SimDriver) -> (f64, f64) {
    driver.begin_tick();
    driver.set_observers(DIM, &[OBSERVER]);
    driver.sync_entity_proxies();
    driver.manage_activity();
    let started = Instant::now();
    driver.advance_all(TICK_DT);
    let step = started.elapsed().as_secs_f64() * 1000.0;
    let started = Instant::now();
    let reports = driver.collect_reports();
    let collect = started.elapsed().as_secs_f64() * 1000.0;
    std::hint::black_box(reports);
    let _ = driver.drain_events();
    driver.release_idle_dimensions();
    (step, collect)
}

fn report(phase: &str, mut durations: Vec<f64>) {
    durations.sort_by(f64::total_cmp);
    let count = durations.len();
    let mean = durations.iter().sum::<f64>() / count as f64;
    // p95 au rang le plus proche, comme le gouverneur.
    let rank = (count * 95).div_ceil(100).max(1) - 1;
    println!(
        "{phase:<44} {count:>4} ticks  moyenne {mean:>8.3} ms  médiane {:>8.3} ms  p95 {:>8.3} ms  max {:>8.3} ms",
        durations[count / 2],
        durations[rank],
        durations[count - 1]
    );
}

/// La coque de chaque cube (ADR-213 D2, D6).
#[derive(Clone, Copy, PartialEq)]
enum Coque {
    /// Sans bloc `water` : ses huit octants.
    Octants,
    /// `n` flotteurs, une grille de boîtes qui partagent le cube.
    Flotteurs(u32),
    /// Un flotteur, et deux ballasts dont la masse change à chaque tick.
    Ballasts,
}

/// `n` flotteurs (un carré parfait ou 64) qui partagent le cube d'un mètre en colonnes.
fn flotteurs(n: u32) -> Vec<(u16, BodyFloat)> {
    let cote = (n as f32).sqrt().round().max(1.0) as u32;
    let pas = 1.0 / cote as f32;
    (0..cote * cote)
        .map(|rang| {
            let (i, j) = (rang % cote, rang / cote);
            (
                0,
                BodyFloat {
                    center: Vec3::new(
                        -0.5 + pas * (i as f32 + 0.5),
                        0.0,
                        -0.5 + pas * (j as f32 + 0.5),
                    ),
                    rotation: Quat::IDENTITY,
                    size: Vec3::new(pas, 1.0, pas),
                    volume: pas * pas,
                },
            )
        })
        .collect()
}

/// Les deux ballasts du tick `t` : leur masse va et vient de 0 à 120 kg.
fn ballasts(t: u32) -> Vec<(u16, BodyLoad)> {
    let niveau = (t % 40) as f32 / 40.0;
    [-0.3f32, 0.3]
        .into_iter()
        .map(|z| {
            (
                0,
                BodyLoad {
                    mass: 120.0 * niveau,
                    center: Vec3::new(0.0, -0.2, z),
                    rotation: Quat::IDENTITY,
                    size: Vec3::new(0.4, 0.3, 0.3),
                },
            )
        })
        .collect()
}

/// Joue toute la scène avec l'eau que `water` donne pour une section.
fn scenario(title: &str, water: fn(u32, Option<f32>) -> Vec<[f32; 6]>) {
    scene(title, water, Coque::Octants);
}

/// Joue toute la scène avec l'eau que `water` donne pour une section, et la coque `coque` de chaque cube.
fn scene(title: &str, water: fn(u32, Option<f32>) -> Vec<[f32; 6]>, coque: Coque) {
    let tiles = lake();
    let total: usize = tiles
        .iter()
        .map(|(_, tile)| match *tile {
            Tile::Floor => 0,
            Tile::Water { full, top } => water(full, top).len(),
        })
        .sum();
    println!("\n{title} : {} sections, {total} boîtes d'eau", tiles.len());

    let mut driver = SimDriver::new();
    // Six cubes flottants, posés à la surface.
    for index in 0..6u32 {
        driver.create_assembly(
            DIM,
            Handle {
                index: index + 1,
                generation: 1,
            },
            WorldTransform {
                position: [
                    -40.0 + 12.0 * f64::from(index),
                    62.6,
                    f64::from(index) * 3.0,
                ],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            BodyKind::Dynamic,
            &[floating_cube()],
        );
        let handle = Handle {
            index: index + 1,
            generation: 1,
        };
        match coque {
            Coque::Octants => {}
            Coque::Flotteurs(nombre) => {
                driver.apply_set_water(handle, &flotteurs(nombre), None, None);
            }
            Coque::Ballasts => {
                driver.apply_set_water(handle, &flotteurs(1), None, None);
            }
        }
    }

    // 1. Diffusion : huit sections par tick, comme le planificateur.
    let mut apply = Vec::new();
    let mut streaming = Vec::new();
    for batch in tiles.chunks(TILES_PER_TICK) {
        let started = Instant::now();
        for (section, tile) in batch {
            match *tile {
                Tile::Floor => {
                    driver.set_world_tile(
                        DIM,
                        *section,
                        &[[0.0, 0.0, 0.0, 16.0, 16.0, 16.0]],
                        ContactMaterial::default(),
                    );
                }
                Tile::Water { full, top } => {
                    driver.set_world_fluid_tile(
                        DIM,
                        *section,
                        &dense(&water(full, top), WATER_DENSITY),
                    );
                }
            }
        }
        apply.push(started.elapsed().as_secs_f64() * 1000.0);
        streaming.push(tick(&mut driver).0);
    }
    report("pose des tuiles (hors advance_all)", apply);
    report("advance_all pendant la diffusion", streaming);

    // 2. Régime établi : les cubes flottent, plus aucune tuile ne change ; les ballasts, s'il y en a, se remplissent et se
    // vident, leur commande posée avant le pas comme le fait Java.
    let (steps, collects): (Vec<f64>, Vec<f64>) = (0..200u32)
        .map(|t| {
            if coque == Coque::Ballasts {
                for index in 0..6u32 {
                    driver.apply_set_loads(
                        Handle {
                            index: index + 1,
                            generation: 1,
                        },
                        &ballasts(t),
                    );
                }
            }
            tick(&mut driver)
        })
        .unzip();
    report("advance_all, régime établi", steps);
    report("collect_reports, régime établi", collects);
}

fn main() {
    scenario("Une boîte d'eau par bloc", water_per_block);
    scenario("Eau fusionnée", water_merged);
    scene(
        "Eau fusionnée, un flotteur par cube",
        water_merged,
        Coque::Flotteurs(1),
    );
    scene(
        "Eau fusionnée, 64 flotteurs par cube",
        water_merged,
        Coque::Flotteurs(64),
    );
    scene(
        "Eau fusionnée, un flotteur et deux ballasts qui changent à chaque tick",
        water_merged,
        Coque::Ballasts,
    );
}
