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
//! Deux relevés s'y ajoutent (2026-12-26) : une caisse, de face et sur un coin, contre des dalles de 1, 0,5 et 0,25 bloc ;
//! et la **précision d'un vol libre** — l'écart entre la position rendue et `départ + v·t` au bout de dix secondes, et le
//! plus grand écart d'un pas de tick à `v·dt`, l'origine flottante suivant l'engin comme en jeu.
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

/// Une caisse de 2 × 1 × 1 blocs, celle d'un petit engin.
fn caisse() -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [1.0, 0.5, 0.5],
        },
        ..balle()
    }
}

/// Fait avancer d'un tick, l'observateur sur le premier corps, comme un joueur à bord : loin de lui, il serait suspendu
/// (R-612).
fn tick(driver: &mut SimDriver, depart: DVec3) {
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

/// Lance `forme`, tournée de `rotation`, contre un mur de `epaisseur` bloc en x = 16, et rend sa position d'arrivée en x.
fn tir_au_mur(forme: BodyCollider, rotation: Quat, vitesse: f32, epaisseur: f32) -> f64 {
    let mut driver = SimDriver::new();
    driver.set_mode(SimMode::Server);
    driver.apply_dimension_env(DIM, Vec3::ZERO, Vec3::ZERO, None);
    let mur = [0.0, 0.0, 0.0, epaisseur, 16.0, 16.0];
    assert!(driver.set_world_tile(DIM, [1, 0, 0], &[mur], ContactMaterial::default()));
    let depart = DVec3::new(14.5 - f64::from(vitesse * TICK_DT * 1.5), 8.0, 8.0);
    lancer(&mut driver, forme, depart, rotation, vitesse);
    for _ in 0..10 {
        tick(&mut driver, depart);
    }
    driver.collect_states()[0].position[0]
}

/// Crée le corps, relève sa vitesse maximale par le chemin de la frontière, et le lance vers +x.
fn lancer(
    driver: &mut SimDriver,
    forme: BodyCollider,
    depart: DVec3,
    rotation: Quat,
    vitesse: f32,
) {
    let handle = Handle::new(1, 1);
    let corps = driver
        .create_assembly(
            DIM,
            handle,
            WorldTransform {
                position: depart.to_array(),
                rotation: rotation.to_array(),
            },
            BodyKind::Dynamic,
            &[forme],
        )
        .expect("un corps valide");
    assert!(driver.set_speed_limit(handle, vitesse * 1.01));
    let world = driver.world_mut(DIM).expect("le monde");
    let masse = world.body_mass(corps).expect("masse");
    world.apply_impulse(corps, Vec3::X * vitesse * masse, Vec3::ZERO, false);
}

/// Un vol libre de dix secondes : l'écart final à `v·t`, le plus grand écart d'un tick à `v·dt`, et la distance, en blocs.
fn vol_libre(vitesse: f32) -> (f64, f64, f64) {
    let mut driver = SimDriver::new();
    driver.set_mode(SimMode::Server);
    driver.apply_dimension_env(DIM, Vec3::ZERO, Vec3::ZERO, None);
    let depart = DVec3::new(0.5, 100.0, 0.5);
    lancer(&mut driver, balle(), depart, Quat::IDENTITY, vitesse);
    // Deux ticks pour que l'impulsion soit prise ; la référence part de là, à la vitesse que le corps a vraiment.
    tick(&mut driver, depart);
    tick(&mut driver, depart);
    let reference = driver.collect_states()[0];
    let (x0, v) = (reference.position[0], f64::from(reference.lin_vel[0]));
    let (mut avant, mut pire) = (x0, 0.0f64);
    let pas = v * f64::from(TICK_DT);
    for _ in 0..200 {
        tick(&mut driver, depart);
        let x = driver.collect_states()[0].position[0];
        pire = pire.max((x - avant - pas).abs());
        avant = x;
    }
    (avant - x0 - pas * 200.0, pire, avant - x0)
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
        tick(&mut driver, depart);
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
    println!("Mur en x = 16, CCD automatique : T traverse, - s'arrête");
    let coin = Quat::from_rotation_z(0.6) * Quat::from_rotation_y(0.7);
    for (nom, forme, rotation) in [
        ("balle", balle(), Quat::IDENTITY),
        ("caisse de face", caisse(), Quat::IDENTITY),
        ("caisse sur un coin", caisse(), coin),
    ] {
        for epaisseur in [1.0f32, 0.5, 0.25] {
            let ligne: Vec<String> = VITESSES
                .iter()
                .map(|&vitesse| {
                    let x = tir_au_mur(forme.clone(), rotation, vitesse, epaisseur);
                    let passe = x > f64::from(16.0 + epaisseur);
                    format!("{vitesse} {} ({x:.2})", if passe { "T" } else { "-" })
                })
                .collect();
            println!("{nom}, {epaisseur} bloc : {}", ligne.join(" ; "));
        }
    }
    println!("Vol libre de 10 s, gravité nulle, sans traînée");
    for vitesse in VITESSES {
        let (ecart, pire, distance) = vol_libre(vitesse);
        println!(
            "{vitesse:>7} m/s : {distance:.0} blocs, écart final {ecart:.5} bloc, pire tick {pire:.6} bloc"
        );
    }
}
