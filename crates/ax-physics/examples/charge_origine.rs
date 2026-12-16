//! Mesure du coût de l'origine flottante et de l'échelle des distances (ADR-207, tranche 5, grille D7 « Coût »).
//!
//! Quatre mesures, à la machine telle qu'elle est (rien ne chiffre ici ce qu'une autre machine ferait) :
//!
//! 1. **Un rebasage** (`rebase_dimension`) d'un monde qui porte `N` corps et des tuiles de sol : la durée d'un rebasage, médiane
//!    et pire de 60. D7 dit qu'il est proportionnel aux colliders de la grappe : la mesure le chiffre pour 100, 1 000 et
//!    5 000 corps.
//! 2. **Un rebasage selon les tuiles du monde** : un seul corps, 64, 1 024 puis 4 096 sections de sol.
//! 3. **Une migration** : une assembly téléportée à 100 000 blocs (naissance d'une grappe, migration), puis ramenée (migration
//!    et fusion, la grappe vide détruite), sur un monde qui porte `N` autres corps : la durée du tick qui la voit, contre un
//!    tick ordinaire.
//! 4. **L'échelle des distances sur un tick** : `K` assemblies, isolées (à plus de `far` blocs les unes des autres) puis denses
//!    (chacune voit les autres dans sa bande), un tick complet
//!    (dans l'ordre de la frontière, rebasage compris), sans échelle puis à l'échelle 10 ; la différence des médianes est le
//!    coût de la requête de voisinage par assembly et par tick.
//!
//! ```bash
//! cargo run --release -p ax-physics --example charge_origine
//! ```

use std::time::Instant;

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{
    BodyCollider, BodyKind, ContactMaterial, DistanceScale, Handle, ScaleAxes, Shape, SimDriver,
    SimMode,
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

/// Une balle à `position`, lancée à `vitesse` m/s.
fn poser(driver: &mut SimDriver, rang: u32, position: DVec3, vitesse: Vec3) {
    let corps = driver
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
    let world = driver.world_mut(DIM).expect("le monde");
    let masse = world.body_mass(corps).expect("masse");
    world.apply_impulse(corps, vitesse * masse, Vec3::ZERO, false);
}

/// Les sections d'un sol de `cote` × `cote` sections, dont le dessus est à y = 1.
fn poser_sol(driver: &mut SimDriver, cote: i32) -> usize {
    let mut posees = 0;
    for x in 0..cote {
        for z in 0..cote {
            if driver.set_world_tile(
                DIM,
                [x, 0, z],
                &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
                ContactMaterial::default(),
            ) {
                posees += 1;
            }
        }
    }
    posees
}

/// Un tick dans l'ordre de la frontière, l'observateur en `centre`.
fn tick(driver: &mut SimDriver, centre: DVec3) {
    driver.begin_tick();
    driver.set_observers(DIM, &[centre]);
    driver.sync_entity_proxies();
    let _ = driver.manage_activity();
    driver.advance_all(TICK_DT);
    let _ = driver.collect_reports();
    let _ = driver.drain_events();
    let _ = driver.manage_clusters();
    let _ = driver.rebase_where_needed();
}

fn mediane_et_pire(mut durees: Vec<f64>) -> (f64, f64) {
    durees.sort_by(|a, b| a.partial_cmp(b).expect("des durées finies"));
    let pire = durees[durees.len() - 1];
    (durees[durees.len() / 2], pire)
}

fn rebasage(corps: u32, cote: i32) {
    let mut driver = pilote();
    let tuiles = poser_sol(&mut driver, cote);
    let cote = (f64::from(corps)).sqrt().ceil() as u32;
    for rang in 0..corps {
        let x = 4.0 + 2.0 * f64::from(rang % cote);
        let z = 4.0 + 2.0 * f64::from(rang / cote);
        poser(&mut driver, rang, DVec3::new(x, 5.0, z), Vec3::ZERO);
    }
    tick(&mut driver, DVec3::new(64.0, 5.0, 64.0));
    let mut durees = Vec::new();
    for fois in 0..60 {
        let origine = if fois % 2 == 0 {
            DVec3::new(1024.0, 0.0, 0.0)
        } else {
            DVec3::ZERO
        };
        let debut = Instant::now();
        driver
            .rebase_dimension(DIM, origine)
            .expect("un rebasage valide");
        durees.push(debut.elapsed().as_secs_f64() * 1e3);
    }
    let (mediane, pire) = mediane_et_pire(durees);
    println!(
        "rebasage : {corps:>5} corps, {tuiles} tuiles — médiane {mediane:.3} ms, pire {pire:.3} ms (sur 60)"
    );
}

/// `assemblies` balles espacées de `pas` blocs ; échelle 10 de bande `near` à `far` si `echelle`.
fn tick_a_l_echelle(assemblies: u32, pas: f64, bande: (f32, f32), echelle: bool) -> (f64, f64) {
    let mut driver = pilote();
    if echelle {
        driver.set_distance_scale(
            DIM,
            DistanceScale::new(10.0, ScaleAxes::Horizontal, bande.0, bande.1)
                .expect("une échelle valide"),
        );
    }
    let cote = (f64::from(assemblies)).sqrt().ceil() as u32;
    for rang in 0..assemblies {
        let x = pas * f64::from(rang % cote);
        let z = pas * f64::from(rang / cote);
        poser(
            &mut driver,
            rang,
            DVec3::new(x, 200.0, z),
            Vec3::new(1.0, 0.0, 0.5),
        );
    }
    let milieu = pas / 2.0 * f64::from(cote);
    let centre = DVec3::new(milieu, 200.0, milieu);
    for _ in 0..20 {
        tick(&mut driver, centre);
    }
    let mut durees = Vec::new();
    for _ in 0..100 {
        let debut = Instant::now();
        tick(&mut driver, centre);
        durees.push(debut.elapsed().as_secs_f64() * 1e3);
    }
    mediane_et_pire(durees)
}

/// Une assembly téléportée à 100 000 blocs puis ramenée, sur un monde qui porte `autres` corps : le tick qui la voit partir
/// (naissance d'une grappe, migration), celui qui la voit revenir (migration, fusion, grappe vide détruite), et un tick ordinaire.
fn migration(autres: u32) {
    let mut driver = pilote();
    let cote = (f64::from(autres)).sqrt().ceil() as u32;
    for rang in 0..autres {
        let x = 4.0 + 2.0 * f64::from(rang % cote);
        let z = 4.0 + 2.0 * f64::from(rang / cote);
        poser(
            &mut driver,
            rang,
            DVec3::new(x, 200.0, z),
            Vec3::new(0.5, 0.0, 0.0),
        );
    }
    let mobile = Handle::new(autres, 1);
    let repos = DVec3::new(2.0, 200.0, 2.0);
    poser(&mut driver, autres, repos, Vec3::new(0.5, 0.0, 0.0));
    let centre = DVec3::new(2.0 * f64::from(cote), 200.0, 2.0 * f64::from(cote));
    for _ in 0..20 {
        tick(&mut driver, centre);
    }
    let (mut ordinaires, mut departs, mut retours) = (Vec::new(), Vec::new(), Vec::new());
    for _ in 0..20 {
        let debut = Instant::now();
        tick(&mut driver, centre);
        ordinaires.push(debut.elapsed().as_secs_f64() * 1e3);
        driver.move_assembly(
            mobile,
            DVec3::new(100_000.0, 200.0, 100_000.0),
            Quat::IDENTITY,
            true,
        );
        let debut = Instant::now();
        tick(&mut driver, centre);
        departs.push(debut.elapsed().as_secs_f64() * 1e3);
        driver.move_assembly(mobile, repos, Quat::IDENTITY, true);
        let debut = Instant::now();
        tick(&mut driver, centre);
        retours.push(debut.elapsed().as_secs_f64() * 1e3);
    }
    let (ordinaire, _) = mediane_et_pire(ordinaires);
    let (depart, depart_pire) = mediane_et_pire(departs);
    let (retour, retour_pire) = mediane_et_pire(retours);
    println!(
        "migration sur {autres:>4} autres corps : tick ordinaire {ordinaire:.3} ms ; départ à 100 000 blocs {depart:.3} ms (pire {depart_pire:.3}) ; retour et fusion {retour:.3} ms (pire {retour_pire:.3}) (médianes de 20)"
    );
}

fn main() {
    println!("ADR-207, tranche 5 : coût de l'origine flottante et de l'échelle des distances\n");
    for corps in [100, 1_000, 5_000] {
        rebasage(corps, 8);
    }
    for cote in [8, 32, 64] {
        rebasage(1, cote);
    }
    println!();
    for autres in [10, 100, 1_000] {
        migration(autres);
    }
    println!();
    // Isolées : 28 blocs entre elles, bande de 4 à 16 : aucune ne voit de voisin. Denses : 6 blocs entre elles, bande par
    // défaut de 16 à 64 : chacune voit toutes les autres.
    for (nom, pas, bande) in [
        ("isolées", 28.0, (4.0, 16.0)),
        ("denses", 6.0, (16.0, 64.0)),
    ] {
        for assemblies in [25, 100, 196] {
            let (sans, sans_pire) = tick_a_l_echelle(assemblies, pas, bande, false);
            let (avec, avec_pire) = tick_a_l_echelle(assemblies, pas, bande, true);
            println!(
                "tick à {assemblies:>3} assemblies {nom} : sans échelle {sans:.3} ms (pire {sans_pire:.3}), à l'échelle 10 {avec:.3} ms (pire {avec_pire:.3}) — écart médian {:.3} ms, soit {:.1} µs par assembly",
                avec - sans,
                (avec - sans) * 1e3 / f64::from(assemblies)
            );
        }
    }
}
