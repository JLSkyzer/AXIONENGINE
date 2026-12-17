//! Mesure des contacts aux grandes vitesses (ADR-211 D9, CAP-107).
//!
//! Une balle de 0,5 bloc de rayon est lancée, gravité nulle, contre une dalle de collision du monde d'un bloc
//! d'épaisseur (une tuile de R-640, posée comme le fait Java), à plusieurs vitesses, avec la détection continue (CCD)
//! automatique d'AXION (celle d'un corps qui ne la déclare pas) puis déclarée, la vitesse maximale de l'assembly relevée
//! par `SET_SPEED_LIMIT` (le chemin de la frontière). L'observateur suit la balle. Deux
//! scènes : la dalle sous la balle (un engin qui pique vers le sol) et la dalle devant elle (un mur).
//!
//! Pour chaque cas, la mesure dit si la balle **traverse** (elle finit de l'autre côté de la dalle) ou **s'arrête**
//! (elle reste du côté d'où elle vient), et sa vitesse restante. Rien ici ne chiffre ce qu'une autre machine ou une
//! autre forme ferait : c'est un relevé de cette scène, rejouable.
//!
//! ```bash
//! cargo run --release -p ax-physics --example vitesse_haute
//! ```

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{BodyCollider, BodyKind, ContactMaterial, Handle, Shape, SimDriver, SimMode};

const DIM: u64 = 0;
/// Un tick du serveur de Minecraft, que le natif découpe en pas de `sim.fixed_dt`.
const TICK_DT: f32 = 1.0 / 20.0;
const VITESSES: [f32; 6] = [100.0, 300.0, 680.0, 1_700.0, 3_400.0, 10_000.0];

fn balle() -> BodyCollider {
    BodyCollider {
        shape: Shape::Ball { radius: 0.5 },
        density: 500.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

#[derive(Clone, Copy)]
enum Scene {
    /// La dalle de y = 0 à 1, sous la balle qui descend.
    Sol,
    /// La dalle de x = 16 à 17, devant la balle qui avance.
    Mur,
}

/// Lance la balle à `vitesse` m/s, à un tick et demi de la dalle, et rend la coordonnée d'arrivée sur l'axe du tir et
/// la vitesse restante, après dix ticks.
fn tir(scene: Scene, vitesse: f32, ccd: bool) -> (f64, f32) {
    let mut driver = SimDriver::new();
    driver.set_mode(SimMode::Server);
    driver.apply_dimension_env(DIM, Vec3::ZERO, Vec3::ZERO, None);
    let ecart = f64::from(vitesse * TICK_DT * 1.5);
    let (section, boite, depart, direction) = match scene {
        Scene::Sol => (
            [0, 0, 0],
            [0.0, 0.0, 0.0, 16.0, 1.0, 16.0],
            DVec3::new(8.0, 1.5 + ecart, 8.0),
            Vec3::NEG_Y,
        ),
        Scene::Mur => (
            [1, 0, 0],
            [0.0, 0.0, 0.0, 1.0, 16.0, 16.0],
            DVec3::new(15.5 - ecart, 8.0, 8.0),
            Vec3::X,
        ),
    };
    assert!(driver.set_world_tile(DIM, section, &[boite], ContactMaterial::default()));
    let handle = Handle::new(1, 1);
    let corps = driver
        .create_assembly(
            DIM,
            handle,
            WorldTransform {
                position: depart.to_array(),
                rotation: Quat::IDENTITY.to_array(),
            },
            BodyKind::Dynamic,
            &[balle()],
        )
        .expect("un corps valide");
    // Le chemin de la frontière : SET_SPEED_LIMIT relève la borne de R-180.
    assert!(driver.set_speed_limit(handle, vitesse));
    let world = driver.world_mut(DIM).expect("le monde");
    if ccd {
        world.set_ccd_enabled(corps, true);
    }
    let masse = world.body_mass(corps).expect("masse");
    world.apply_impulse(corps, direction * vitesse * masse, Vec3::ZERO, false);
    for _ in 0..10 {
        // L'observateur suit la balle, comme un joueur à bord : loin de lui, elle serait suspendue (R-612).
        let ici = driver
            .collect_states()
            .first()
            .map_or(depart, |etat| DVec3::from_array(etat.position));
        driver.begin_tick();
        driver.set_observers(DIM, &[ici]);
        let _ = driver.manage_activity();
        driver.advance_all(TICK_DT);
        let _ = driver.collect_reports();
        let _ = driver.drain_events();
        let _ = driver.manage_clusters();
        let _ = driver.rebase_where_needed();
    }
    let etat = driver
        .collect_states()
        .into_iter()
        .next()
        .expect("l'état de la balle");
    let vitesse_restante = Vec3::from_array(etat.lin_vel).length();
    let arrivee = match scene {
        Scene::Sol => etat.position[1],
        Scene::Mur => etat.position[0],
    };
    (arrivee, vitesse_restante)
}

fn main() {
    println!(
        "Balle de 0,5 bloc contre une dalle de 1 bloc, gravité nulle, tick de {TICK_DT} s (ADR-211 D9)"
    );
    for (scene, nom, traverse) in [
        (Scene::Sol, "sol", (|y: f64| y < 0.0) as fn(f64) -> bool),
        (Scene::Mur, "mur", |x: f64| x > 17.0),
    ] {
        for ccd in [false, true] {
            for vitesse in VITESSES {
                let (arrivee, reste) = tir(scene, vitesse, ccd);
                println!(
                    "{nom} — CCD {} — {vitesse:>7} m/s : {} (arrivée {arrivee:.2}, vitesse restante {reste:.1} m/s)",
                    if ccd { "déclarée" } else { "automatique" },
                    if traverse(arrivee) {
                        "TRAVERSE"
                    } else {
                        "s'arrête"
                    },
                );
            }
        }
    }
}
