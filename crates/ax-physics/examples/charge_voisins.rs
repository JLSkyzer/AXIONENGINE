//! Mesure du coût des voisins d'ailleurs de l'échelle des distances (ADR-207 D5, précision du 2026-12-17, A178).
//!
//! L'échelle d'un ensemble se juge désormais aussi sur les **autres grappes** de sa dimension et sur le **relief** des
//! chunks chargés. Deux mesures, à la machine telle qu'elle est (rien ne chiffre ici ce qu'une autre machine ferait) :
//!
//! 1. **Les autres grappes** : `G` grappes d'une balle chacune (son joueur à côté), à 1 000 blocs les unes des autres, toutes
//!    dans la bande d'une échelle `near` = 100, `far` = 100 000 : chaque balle interroge toutes les autres grappes. Un tick
//!    complet, sans échelle puis à l'échelle ; l'écart des médianes, divisé par `G`, est le coût par assembly et par tick.
//! 2. **Le relief** : une balle à 2 000 blocs d'altitude au-dessus de `C` colonnes (un carré de chunks), `near` = 16,
//!    `far` = 4 000 : la colonne sous elle est la plus proche, les autres se comptent par régions. Un tick avec le relief,
//!    contre le même sans lui.
//!
//! ```bash
//! cargo run --release -p ax-physics --example charge_voisins
//! ```

use std::time::Instant;

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyKind, ContactMaterial, DistanceScale, Handle, ScaleAxes, Shape, SimDriver,
    SimMode, TerrainColumn,
};

const DIM: u64 = 0;
const TICK_DT: f32 = 1.0 / 20.0;

fn balle() -> BodyCollider {
    BodyCollider {
        shape: Shape::Ball { radius: 0.5 },
        density: 500.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

fn pilote() -> SimDriver {
    let mut driver = SimDriver::new();
    driver.set_mode(SimMode::Server);
    driver.apply_dimension_env(DIM, Vec3::ZERO, Vec3::ZERO, None);
    driver
}

fn poser(driver: &mut SimDriver, rang: u32, position: DVec3, vitesse: Vec3) {
    driver
        .create_assembly(
            DIM,
            Handle::new(rang, 1),
            WorldTransform {
                position: position.to_array(),
                rotation: Quat::IDENTITY.to_array(),
            },
            BodyKind::Dynamic,
            &[balle()],
        )
        .expect("un corps valide");
    let handle = Handle::new(rang, 1);
    let world = driver.assembly_world_ref(handle).expect("le monde");
    let (_, corps) = driver.assembly_body(handle).expect("le corps");
    let masse = world.body_mass(corps).expect("masse");
    driver.apply_impulse(
        handle,
        ax_model::dm::commands::ROOT_BODY,
        vitesse * masse,
        Vec3::ZERO,
        false,
    );
}

fn tick(driver: &mut SimDriver, observateurs: &[DVec3]) {
    driver.begin_tick();
    driver.set_observers(DIM, observateurs);
    driver.sync_entity_proxies();
    let _ = driver.manage_activity();
    driver.advance_all(TICK_DT);
    let _ = driver.collect_reports();
    let _ = driver.drain_events();
    driver.release_idle_dimensions();
    let _ = driver.manage_clusters();
    let _ = driver.rebase_where_needed();
}

fn mediane_et_pire(mut durees: Vec<f64>) -> (f64, f64) {
    durees.sort_by(|a, b| a.partial_cmp(b).expect("des durées finies"));
    (durees[durees.len() / 2], durees[durees.len() - 1])
}

/// Les ticks d'un pilote, médiane et pire de 200, après 20 de mise en route.
fn mesurer(driver: &mut SimDriver, observateurs: &[DVec3]) -> (f64, f64) {
    for _ in 0..20 {
        tick(driver, observateurs);
    }
    let mut durees = Vec::new();
    for _ in 0..200 {
        let debut = Instant::now();
        tick(driver, observateurs);
        durees.push(debut.elapsed().as_secs_f64() * 1e3);
    }
    mediane_et_pire(durees)
}

fn grappes(nombre: u32, echelle: bool) -> (f64, f64, usize) {
    let mut driver = pilote();
    if echelle {
        driver.set_distance_scale(
            DIM,
            DistanceScale::new(20.0, ScaleAxes::Horizontal, 100.0, 100_000.0)
                .expect("une échelle valide"),
        );
    }
    let mut observateurs = Vec::new();
    for rang in 0..nombre {
        let position = DVec3::new(1_000.0 * f64::from(rang), 2_000.0, 0.5);
        poser(&mut driver, rang, position, Vec3::new(0.0, 0.0, 0.2));
        observateurs.push(position);
    }
    let (mediane, pire) = mesurer(&mut driver, &observateurs);
    (mediane, pire, driver.cluster_keys(DIM).len())
}

fn relief(cote: i32, avec: bool) -> (f64, f64) {
    let mut driver = pilote();
    driver.set_distance_scale(
        DIM,
        DistanceScale::new(20.0, ScaleAxes::Horizontal, 16.0, 4_000.0).expect("une échelle valide"),
    );
    if avec {
        let mut colonnes = Vec::new();
        for x in -cote / 2..cote - cote / 2 {
            for z in -cote / 2..cote - cote / 2 {
                colonnes.push(TerrainColumn {
                    chunk_x: x,
                    chunk_z: z,
                    bottom: -64,
                    top: 64 + (x * 7 + z * 13).rem_euclid(40),
                });
            }
        }
        driver.set_terrain_columns(DIM, &colonnes);
    }
    let position = DVec3::new(8.0, 2_000.0, 8.0);
    poser(&mut driver, 0, position, Vec3::new(0.2, 0.0, 0.0));
    mesurer(&mut driver, &[position])
}

fn main() {
    println!("ADR-207 D5, A178 : coût des voisins d'ailleurs de l'échelle des distances\n");
    for nombre in [2, 8, 32] {
        let (sans, sans_pire, n) = grappes(nombre, false);
        let (avec, avec_pire, _) = grappes(nombre, true);
        println!(
            "{nombre:>2} assemblies dans {n:>2} grappes : sans échelle {sans:.4} ms (pire {sans_pire:.4}), à l'échelle {avec:.4} ms (pire {avec_pire:.4}) — écart médian {:.4} ms, soit {:.2} µs par assembly",
            avec - sans,
            (avec - sans) * 1e3 / f64::from(nombre)
        );
    }
    println!();
    for cote in [21, 66, 210] {
        let (sans, sans_pire) = relief(cote, false);
        let (avec, avec_pire) = relief(cote, true);
        println!(
            "relief de {:>6} colonnes : sans {sans:.4} ms (pire {sans_pire:.4}), avec {avec:.4} ms (pire {avec_pire:.4}) — écart médian {:.2} µs par tick pour une assembly",
            cote * cote,
            (avec - sans) * 1e3
        );
    }
}
