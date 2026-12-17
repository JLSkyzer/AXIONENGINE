//! La coque déclarée (ADR-213 D2, tranche 2) : les flotteurs prennent la place des octants, la traînée se déclare par
//! axe du corps, l'amortissement se règle ; un corps rendu à ses octants garde ses bits.

use ax_math::{Quat, Vec3};
use ax_physics::{
    BodyCollider, BodyFloat, BodyId, BodyKind, BodyWater, ContactMaterial, FluidVolume,
    PhysicsConfig, PhysicsWorld, Shape,
};

const TICK: f32 = 1.0 / 60.0;

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"));
    // Un bassin : `[-8, 8]` en x et z, du fond `-8` à la surface `0`.
    world.set_fluid_volumes(
        [0, 0, 0],
        vec![FluidVolume {
            min: Vec3::new(-8.0, -8.0, -8.0),
            max: Vec3::new(8.0, 0.0, 8.0),
            density: 1000.0,
        }],
    );
    world
}

/// Un pont de 4 × 0,1 × 2 m à 500 kg/m³ (400 kg), son origine au milieu.
fn pont(world: &mut PhysicsWorld, centre: Vec3, rotation: Quat) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            centre,
            rotation,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [2.0, 0.05, 1.0],
                },
                density: 500.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("un pont est valide")
}

/// Deux flotteurs de 0,6 × 0,5 × 2 m (0,6 m³ chacun), à bâbord et à tribord du pont, centrés à sa hauteur.
fn flotteurs(rotation: Quat, size: Vec3, volume: f32) -> Vec<BodyFloat> {
    [-1.7f32, 1.7]
        .into_iter()
        .map(|x| BodyFloat {
            center: Vec3::new(x, 0.0, 0.0),
            rotation,
            size,
            volume,
        })
        .collect()
}

fn coque() -> BodyWater {
    BodyWater {
        floats: flotteurs(Quat::IDENTITY, Vec3::new(0.6, 0.5, 2.0), 0.6),
        drag: None,
        damping: None,
    }
}

fn avancer(world: &mut PhysicsWorld, secondes: f32) {
    for _ in 0..(secondes / TICK).round() as u32 {
        world.advance(TICK);
    }
}

/// La hauteur de repos de l'origine du pont, laissé flotter à plat.
fn hauteur_de_repos(water: Option<BodyWater>) -> f32 {
    let mut world = monde();
    let corps = pont(&mut world, Vec3::new(0.0, 0.1, 0.0), Quat::IDENTITY);
    if let Some(water) = water {
        assert!(world.set_body_water(corps, water));
    }
    avancer(&mut world, 30.0);
    world.pose(corps).expect("le corps existe").translation.y
}

#[test]
fn t504_les_flotteurs_portent_a_la_place_des_octants() {
    // Sans flotteur, le pont de densité 500 s'enfonce de moitié : son origine à la surface.
    let nu = hauteur_de_repos(None);
    assert!(nu.abs() < 0.01, "pont nu : {nu}");
    // Avec : 400 kg déplacent 0,4 m³ des 1,2 m³ des flotteurs, un tiers de leurs 0,5 m — leur fond à 0,167 sous la
    // surface, l'origine à 0,25 − 0,167 au-dessus. Le volume du pont ne compte plus.
    let porte = hauteur_de_repos(Some(coque()));
    let attendu = 0.25 - 0.5 / 3.0;
    assert!(
        (porte - attendu).abs() < 0.012,
        "pont sur flotteurs : {porte}, attendu {attendu}"
    );
}

#[test]
fn t504_le_volume_declare_d_un_flotteur_l_emporte_sur_sa_boite() {
    // 0,3 m³ déclarés par flotteur sur une boîte de 0,6 : la poussée d'une part immergée est moitié moindre, et le pont
    // s'enfonce de deux tiers de la boîte, l'origine à 0,333 − 0,25 sous la surface.
    let water = BodyWater {
        floats: flotteurs(Quat::IDENTITY, Vec3::new(0.6, 0.5, 2.0), 0.3),
        ..coque()
    };
    let y = hauteur_de_repos(Some(water));
    let attendu = 0.25 - 0.5 * 2.0 / 3.0;
    assert!(
        (y - attendu).abs() < 0.012,
        "volume déclaré : {y}, attendu {attendu}"
    );
}

#[test]
fn t504_un_flotteur_tourne_avec_son_node() {
    // Les mêmes boîtes, déclarées debout (0,5 × 0,6 × 2 m) et tournées d'un quart de tour autour de z par leur node :
    // couchées comme celles de la coque, elles portent au même niveau.
    let water = BodyWater {
        floats: flotteurs(
            Quat::from_rotation_z(std::f32::consts::FRAC_PI_2),
            Vec3::new(0.5, 0.6, 2.0),
            0.6,
        ),
        ..coque()
    };
    let tourne = hauteur_de_repos(Some(water));
    let droit = hauteur_de_repos(Some(coque()));
    assert!(
        (tourne - droit).abs() < 0.005,
        "tournés {tourne}, droits {droit}"
    );
}

/// Le roulis du pont incliné de 20° et lâché, sur les dix dernières secondes de `duree` : le plus grand angle, en degrés.
fn roulis_residuel(water: BodyWater, duree: f32) -> f32 {
    let mut world = monde();
    let corps = pont(
        &mut world,
        Vec3::new(0.0, 0.08, 0.0),
        Quat::from_rotation_z(20f32.to_radians()),
    );
    assert!(world.set_body_water(corps, water));
    let mesure = duree - 10.0;
    let mut pire = 0.0f32;
    for tick in 0..(duree / TICK).round() as u32 {
        world.advance(TICK);
        if tick as f32 * TICK >= mesure {
            let haut = world.pose(corps).unwrap().rotation * Vec3::Y;
            pire = pire.max(haut.y.clamp(-1.0, 1.0).acos().to_degrees());
        }
    }
    pire
}

#[test]
fn t505_une_coque_a_flotteurs_ecartes_se_redresse() {
    // Le couple de redressement des flotteurs à 1,7 m de l'axe, l'amortissement déclaré pris au point de chaque
    // flotteur : le pont incliné de 20° revient à plat.
    let water = BodyWater {
        damping: Some(1.0),
        ..coque()
    };
    let roulis = roulis_residuel(water, 40.0);
    assert!(roulis < 1.0, "roulis résiduel {roulis}°");
}

/// La vitesse le long de `direction` du pont qui flotte, lancé à 2 m/s dans cette direction, une seconde plus tard.
fn erre(water: BodyWater, direction: Vec3) -> f32 {
    let mut world = monde();
    let corps = pont(&mut world, Vec3::new(0.0, 0.08, 0.0), Quat::IDENTITY);
    assert!(world.set_body_water(corps, water));
    avancer(&mut world, 5.0);
    // 400 kg à 2 m/s.
    world.apply_impulse(corps, direction * 800.0, Vec3::ZERO, false);
    avancer(&mut world, 1.0);
    world.velocity(corps).unwrap().dot(direction)
}

#[test]
fn t506_la_trainee_declaree_suit_les_axes_du_corps() {
    // De côté (x) 6 m², en avant (z) 0,2 m² : le pont dérive peu de côté et garde son erre en avant. Les axes échangés,
    // l'effet s'échange : c'est la déclaration qui décide, non la forme.
    let declaree = |drag: Vec3| BodyWater {
        drag: Some(drag),
        damping: Some(0.0),
        ..coque()
    };
    let de_cote = erre(declaree(Vec3::new(6.0, 6.0, 0.2)), Vec3::X);
    let en_avant = erre(declaree(Vec3::new(6.0, 6.0, 0.2)), Vec3::Z);
    assert!(de_cote > 0.0, "jamais inversée : {de_cote}");
    assert!(
        en_avant > 1.5 * de_cote,
        "en avant {en_avant}, de côté {de_cote}"
    );
    let de_cote_echange = erre(declaree(Vec3::new(0.2, 6.0, 6.0)), Vec3::X);
    let en_avant_echange = erre(declaree(Vec3::new(0.2, 6.0, 6.0)), Vec3::Z);
    assert!(
        de_cote_echange > 1.5 * en_avant_echange,
        "échangés : de côté {de_cote_echange}, en avant {en_avant_echange}"
    );
    // Une traînée nulle et aucun amortissement : l'erre ne se perd presque pas (les flotteurs ne frottent pas).
    let libre = erre(declaree(Vec3::ZERO), Vec3::Z);
    assert!(libre > 1.95, "sans traînée : {libre}");
}

#[test]
fn t506_l_amortissement_declare_arrete_plus_tot() {
    // Lâché 0,3 m au-dessus de son repos, le pont pilonne ; un amortissement de 4 s⁻¹ l'arrête plus vite que 0,1 : sa
    // plus forte vitesse de la 2ᵉ à la 4ᵉ seconde.
    let pilonnement = |damping: f32| {
        let mut world = monde();
        let corps = pont(&mut world, Vec3::new(0.0, 0.38, 0.0), Quat::IDENTITY);
        assert!(world.set_body_water(
            corps,
            BodyWater {
                damping: Some(damping),
                ..coque()
            }
        ));
        avancer(&mut world, 2.0);
        let mut pire = 0.0f32;
        for _ in 0..120 {
            world.advance(TICK);
            pire = pire.max(world.velocity(corps).unwrap().length());
        }
        pire
    };
    let fort = pilonnement(4.0);
    let faible = pilonnement(0.1);
    assert!(fort < 0.5 * faible, "amorti {fort}, peu amorti {faible}");
}

/// La pose et la vitesse, en bits, d'un pont qui tombe dans l'eau pendant cinq secondes.
fn trajectoire(poser: impl Fn(&mut PhysicsWorld, BodyId)) -> [u32; 10] {
    let mut world = monde();
    let corps = pont(
        &mut world,
        Vec3::new(0.3, 0.6, -0.2),
        Quat::from_rotation_x(0.3) * Quat::from_rotation_z(0.2),
    );
    poser(&mut world, corps);
    avancer(&mut world, 5.0);
    let pose = world.pose(corps).unwrap();
    let v = world.velocity(corps).unwrap();
    [
        pose.translation.x.to_bits(),
        pose.translation.y.to_bits(),
        pose.translation.z.to_bits(),
        pose.rotation.x.to_bits(),
        pose.rotation.y.to_bits(),
        pose.rotation.z.to_bits(),
        pose.rotation.w.to_bits(),
        v.x.to_bits(),
        v.y.to_bits(),
        v.z.to_bits(),
    ]
}

#[test]
fn t507_un_corps_rendu_a_ses_octants_garde_ses_bits() {
    // Une description vide rend le corps aux octants et aux valeurs par défaut, au bit près d'un corps qui n'en a jamais
    // eu ; un amortissement déclaré égal au défaut aussi.
    let jamais = trajectoire(|_, _| {});
    let rendu = trajectoire(|world, corps| {
        world.set_body_water(corps, coque());
        world.set_body_water(corps, BodyWater::default());
    });
    assert_eq!(jamais, rendu);
    let defaut_declare = trajectoire(|world, corps| {
        world.set_body_water(
            corps,
            BodyWater {
                damping: Some(0.5),
                ..BodyWater::default()
            },
        );
    });
    assert_eq!(jamais, defaut_declare);
}

#[test]
fn t507_deux_executions_d_une_coque_aux_memes_bits() {
    let poser = |world: &mut PhysicsWorld, corps: BodyId| {
        world.set_body_water(
            corps,
            BodyWater {
                drag: Some(Vec3::new(2.4, 3.0, 0.4)),
                damping: Some(0.3),
                ..coque()
            },
        );
    };
    assert_eq!(trajectoire(poser), trajectoire(poser));
}

#[test]
fn t507_un_flotteur_invalide_est_ignore() {
    // Un côté nul, un volume négatif, une rotation non unitaire : refusés, le corps garde ses octants.
    let invalides = BodyWater {
        floats: vec![
            BodyFloat {
                center: Vec3::ZERO,
                rotation: Quat::IDENTITY,
                size: Vec3::new(0.0, 1.0, 1.0),
                volume: 1.0,
            },
            BodyFloat {
                center: Vec3::ZERO,
                rotation: Quat::IDENTITY,
                size: Vec3::ONE,
                volume: -1.0,
            },
            BodyFloat {
                center: Vec3::ZERO,
                rotation: Quat::from_xyzw(0.0, 0.0, 0.0, 2.0),
                size: Vec3::ONE,
                volume: 1.0,
            },
        ],
        drag: Some(Vec3::new(-1.0, 0.0, 0.0)),
        damping: Some(f32::NAN),
    };
    let jamais = trajectoire(|_, _| {});
    let ignore = trajectoire(|world, corps| {
        world.set_body_water(corps, invalides.clone());
    });
    assert_eq!(jamais, ignore);
}
