//! Tests de C-31 : fondation du monde physique et catalogue des formes.

use ax_math::{DVec3, FloatingOrigin, Quat, Vec3};
use ax_physics::{
    body_state_flags, check_order, event_data, event_kind, AirEnvironment, BodyBounds,
    BodyCollider, BodyError, BodyId, BodyKind, CollisionGroups, CombineRule, CompoundPart,
    ConfigError, ContactMaterial, EnvironmentZone, FluidEnvironment, Gusts, Handle, LiftSurface,
    PhysicsConfig, PhysicsWorld, SensorMode, Shape, SimMode, SpatialFilter, Stage, ZoneOp,
    ZoneShape, NO_MATERIAL,
};

fn config() -> PhysicsConfig {
    PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration par défaut valide")
}

#[test]
fn une_bille_tombe_sous_la_gravite() {
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .expect("une bille est une forme valide");
    let start = world.pose(ball).unwrap().translation.y;
    // Une seconde de simulation, un tick à la fois.
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
    }
    let end = world.pose(ball).unwrap().translation.y;
    // Chute libre : ½·g·t² ≈ 4.9 m en 1 s. On exige une chute nette sans imposer
    // la valeur analytique, le solveur intégrant par pas.
    assert!(
        end < start - 4.0,
        "la bille aurait dû tomber (start={start}, end={end})"
    );
}

#[test]
fn meme_sequence_meme_resultat() {
    // R-1020 : reproductibilité sur une même machine et un même binaire.
    let run = || {
        let mut world = PhysicsWorld::new(config());
        world
            .add_body(
                BodyKind::Static,
                Vec3::new(0.0, 0.0, 0.0),
                Quat::IDENTITY,
                Shape::Cuboid {
                    half_extents: [5.0, 0.5, 5.0],
                },
            )
            .expect("un sol est valide");
        let ball = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.1, 5.0, -0.2),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .expect("une bille est valide");
        // Cinq secondes : la bille tombe, rebondit un peu, puis s'endort.
        for _ in 0..300 {
            world.advance(1.0 / 60.0);
        }
        world.pose(ball).unwrap()
    };
    assert_eq!(
        run(),
        run(),
        "deux exécutions identiques doivent donner la même pose"
    );
}

#[test]
fn fixed_dt_hors_ensemble_refuse() {
    // R-990 : 1/50 n'appartient pas à {1/30, 1/60, 1/120}.
    assert_eq!(
        PhysicsConfig::new(1.0 / 50.0, 4),
        Err(ConfigError::FixedDtNotAllowed)
    );
    assert!(PhysicsConfig::new(1.0 / 30.0, 4).is_ok());
    assert!(PhysicsConfig::new(1.0 / 120.0, 4).is_ok());
}

#[test]
fn max_substeps_nul_refuse() {
    assert_eq!(
        PhysicsConfig::new(1.0 / 60.0, 0),
        Err(ConfigError::ZeroMaxSubsteps)
    );
}

#[test]
fn accumulateur_clampe_pas_de_spirale() {
    // R-990 : un gros retard ne déclenche jamais plus de max_substeps sous-pas.
    let mut world = PhysicsWorld::new(config());
    let substeps = world.advance(10.0); // dix secondes d'un coup
    assert_eq!(
        substeps, 4,
        "au plus max_substeps sous-pas malgré le retard"
    );
}

#[test]
fn un_tick_d_un_vingtieme_de_seconde_fait_trois_sous_pas_des_le_premier() {
    // En f32, 1/20 s ne se divise pas exactement en trois sous-pas de 1/60 s : après deux
    // soustractions, l'accumulateur gardait un reliquat de 0,9999998 sous-pas. Le premier tick
    // n'en faisait que deux, et la simulation restait ensuite d'un sous-pas en retard sur le
    // serveur — une chute libre mesurée depuis son départ s'écartait de 1,45 % de ½·g·t² à 2 s.
    let mut world = PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("réglage valide"));
    for tick in 1..=100 {
        assert_eq!(world.advance(1.0 / 20.0), 3, "tick {tick}");
    }
}

#[test]
fn un_corps_retire_n_a_plus_de_pose() {
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 1.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.25 },
        )
        .expect("une bille est valide");
    assert_eq!(world.body_count(), 1);
    assert!(world.remove_body(ball));
    assert_eq!(world.body_count(), 0);
    assert!(world.pose(ball).is_none());
    // Un second retrait ne trouve plus rien.
    assert!(!world.remove_body(ball));
}

#[test]
fn toutes_les_primitives_s_ajoutent() {
    // §10.3 : le catalogue portable par un corps dynamique.
    let mut world = PhysicsWorld::new(config());
    let primitives = [
        Shape::Cuboid {
            half_extents: [0.5, 0.5, 0.5],
        },
        Shape::Ball { radius: 0.5 },
        Shape::Capsule {
            half_height: 0.5,
            radius: 0.25,
        },
        Shape::Cylinder {
            half_height: 0.5,
            radius: 0.25,
        },
        Shape::Cone {
            half_height: 0.5,
            radius: 0.25,
        },
    ];
    for shape in primitives {
        world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, 2.0, 0.0),
                Quat::IDENTITY,
                shape,
            )
            .expect("chaque primitive est valide");
    }
    assert_eq!(world.body_count(), 5);
}

#[test]
fn enveloppe_convexe_valide() {
    // Un tétraèdre : quatre points non coplanaires.
    let mut world = PhysicsWorld::new(config());
    let shape = Shape::ConvexHull {
        points: vec![
            [0.0, 0.0, 0.0],
            [1.0, 0.0, 0.0],
            [0.0, 1.0, 0.0],
            [0.0, 0.0, 1.0],
        ],
    };
    assert!(world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 2.0, 0.0),
            Quat::IDENTITY,
            shape
        )
        .is_ok());
}

#[test]
fn enveloppe_convexe_trop_peu_de_points() {
    let mut world = PhysicsWorld::new(config());
    let shape = Shape::ConvexHull {
        points: vec![[0.0, 0.0, 0.0], [1.0, 0.0, 0.0], [0.0, 1.0, 0.0]],
    };
    assert_eq!(
        world.add_body(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, shape),
        Err(BodyError::ConvexHullTooFewPoints)
    );
}

#[test]
fn enveloppe_convexe_trop_de_points() {
    let mut world = PhysicsWorld::new(config());
    let shape = Shape::ConvexHull {
        points: vec![[0.0, 0.0, 0.0]; 257],
    };
    assert_eq!(
        world.add_body(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, shape),
        Err(BodyError::ConvexHullTooManyPoints)
    );
}

#[test]
fn enveloppe_convexe_degeneree() {
    // Quatre points confondus : un seul point distinct, aucune enveloppe. rapier
    // tolère des points coplanaires (il en fait une enveloppe plate) ; il ne rend
    // `None` que pour une entrée réellement dégénérée, ce que ce cas garantit.
    let mut world = PhysicsWorld::new(config());
    let shape = Shape::ConvexHull {
        points: vec![[0.5, 0.5, 0.5]; 4],
    };
    assert_eq!(
        world.add_body(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, shape),
        Err(BodyError::DegenerateConvexHull)
    );
}

#[test]
fn compose_valide() {
    let mut world = PhysicsWorld::new(config());
    let shape = Shape::Compound {
        parts: vec![
            CompoundPart {
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
                shape: Shape::Ball { radius: 0.5 },
            },
            CompoundPart {
                translation: Vec3::new(1.0, 0.0, 0.0),
                rotation: Quat::IDENTITY,
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.5, 0.5],
                },
            },
        ],
    };
    assert!(world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 2.0, 0.0),
            Quat::IDENTITY,
            shape
        )
        .is_ok());
}

#[test]
fn compose_vide_refuse() {
    let mut world = PhysicsWorld::new(config());
    let shape = Shape::Compound { parts: vec![] };
    assert_eq!(
        world.add_body(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, shape),
        Err(BodyError::EmptyCompound)
    );
}

#[test]
fn compose_trop_de_parts_refuse() {
    let mut world = PhysicsWorld::new(config());
    let part = CompoundPart {
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
        shape: Shape::Ball { radius: 0.1 },
    };
    let shape = Shape::Compound {
        parts: vec![part; 65],
    };
    assert_eq!(
        world.add_body(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, shape),
        Err(BodyError::CompoundTooManyParts)
    );
}

/// Hauteur d'une bille après 3 s, lâchée à y = 3 au-dessus d'un sol statique du
/// groupe 0. Les groupes de la bille décident si elle rencontre le sol (§10.4).
fn hauteur_bille_apres_3s(ball_memberships: &[u32], ball_filter: &[u32]) -> f32 {
    let mut world = PhysicsWorld::new(config());
    let ground = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, 0.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [5.0, 0.5, 5.0],
            },
        )
        .expect("un sol est valide");
    world.set_collision_groups(ground, CollisionGroups::from_indices(&[0], &[0]));
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 3.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .expect("une bille est valide");
    world.set_collision_groups(
        ball,
        CollisionGroups::from_indices(ball_memberships, ball_filter),
    );
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
    }
    world.pose(ball).unwrap().translation.y
}

#[test]
fn groupes_compatibles_la_bille_repose() {
    // R-980 : bille membre du groupe 0 et filtrant 0, comme le sol — elles se
    // rencontrent, la bille s'arrête au-dessus du sol (sommet en y = 0.5).
    let y = hauteur_bille_apres_3s(&[0], &[0]);
    assert!(y > 0.5, "la bille aurait dû reposer sur le sol (y={y})");
}

#[test]
fn groupes_incompatibles_la_bille_traverse() {
    // R-980 : bille membre du groupe 1 et filtrant 1 ; le sol est dans le groupe
    // 0. Le test AND échoue des deux côtés — aucune collision, la bille traverse.
    let y = hauteur_bille_apres_3s(&[1], &[1]);
    assert!(y < -1.0, "la bille aurait dû traverser le sol (y={y})");
}

#[test]
fn ccd_se_declare_sur_un_corps() {
    // La CCD se déclare et se retire par corps ; rapier en tire ensuite les
    // sous-pas d'interpolation. Le comportement anti-traversée est le contrat de
    // rapier (renforcé par ses contacts spéculatifs) ; ici on vérifie que la
    // déclaration prend bien, et qu'elle n'empêche pas la simulation normale.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.2 },
        )
        .expect("une bille est valide");
    assert_eq!(
        world.is_ccd_enabled(ball),
        Some(false),
        "désactivée par défaut"
    );
    world.set_ccd_enabled(ball, true);
    assert_eq!(world.is_ccd_enabled(ball), Some(true));
    // Un corps avec CCD tombe toujours normalement.
    let start = world.pose(ball).unwrap().translation.y;
    for _ in 0..30 {
        world.advance(1.0 / 60.0);
    }
    assert!(
        world.pose(ball).unwrap().translation.y < start,
        "la bille tombe malgré la CCD"
    );
    world.set_ccd_enabled(ball, false);
    assert_eq!(world.is_ccd_enabled(ball), Some(false));
}

// R-612 et R-613 (gestion d'activité autour des joueurs) : `tests/activity.rs`.

fn bille_haute(world: &mut PhysicsWorld) -> ax_physics::BodyId {
    world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .expect("une bille est valide")
}

#[test]
fn la_trainee_ralentit_la_chute() {
    // §10.6 : une forte traînée plafonne la vitesse de chute à une valeur
    // terminale bien inférieure à la chute libre.
    let mut world = PhysicsWorld::new(config());
    let libre = bille_haute(&mut world);
    let freinee = bille_haute(&mut world);
    world.set_drag(freinee, 2.0, 1.0); // Cd·A = 2 m²
    for _ in 0..120 {
        world.advance(1.0 / 60.0);
    }
    let y_libre = world.pose(libre).unwrap().translation.y;
    let y_freinee = world.pose(freinee).unwrap().translation.y;
    assert!(
        y_freinee > y_libre + 5.0,
        "la bille freinée doit être bien plus haut (libre={y_libre}, freinée={y_freinee})"
    );
    // Sa vitesse de chute est plafonnée (terminale), loin de la chute libre.
    let vy_freinee = world.velocity(freinee).unwrap().y;
    let vy_libre = world.velocity(libre).unwrap().y;
    assert!(
        vy_freinee > vy_libre + 5.0,
        "vitesse plafonnée (freinée={vy_freinee}, libre={vy_libre})"
    );
}

#[test]
fn le_vent_pousse_via_la_trainee() {
    // §10.6 : le vent n'agit qu'à travers la traînée. Corps sans gravité, vent
    // de +x : la traînée le pousse vers +x.
    let mut world = PhysicsWorld::new(config());
    let voile = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_gravity_scale(voile, 0.0);
    world.set_drag(voile, 2.0, 2.0);
    world.set_wind(Vec3::new(5.0, 0.0, 0.0));
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
    }
    let x = world.pose(voile).unwrap().translation.x;
    assert!(
        x > 0.5,
        "le vent aurait dû pousser le corps vers +x (x={x})"
    );
}

#[test]
fn meme_sequence_meme_resultat_avec_forces() {
    // R-1020 : le profil de forces vit dans une HashMap consultée par clé pendant
    // l'itération déterministe de rapier ; deux exécutions doivent coïncider.
    let run = || {
        let mut world = PhysicsWorld::new(config());
        world.set_wind(Vec3::new(3.0, 0.0, -1.0));
        let ball = bille_haute(&mut world);
        world.set_drag(ball, 1.5, 0.8);
        for _ in 0..200 {
            world.advance(1.0 / 60.0);
        }
        world.pose(ball).unwrap()
    };
    assert_eq!(
        run(),
        run(),
        "la simulation avec forces reste reproductible"
    );
}

/// Une aile plate (boîte fine) sans gravité, portant une surface de normale et
/// d'aire données, placée dans un vent horizontal de +x.
fn aile(world: &mut PhysicsWorld, normal: Vec3) -> ax_physics::BodyId {
    let wing = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [1.0, 0.1, 1.0],
            },
        )
        .expect("une aile est valide");
    world.set_gravity_scale(wing, 0.0);
    world.set_lift_surfaces(
        wing,
        vec![LiftSurface {
            local_point: Vec3::ZERO,
            local_normal: normal,
            area: 1.0,
            lift_coefficient: 0.5,
            foil: None,
            reading: Default::default(),
        }],
    );
    world.set_wind(Vec3::new(5.0, 0.0, 0.0));
    wing
}

#[test]
fn une_aile_dans_le_vent_porte() {
    // §10.6, R-1000 : une aile de normale +y dans un vent horizontal porte vers
    // le haut — le « vol » sans système dédié.
    let mut world = PhysicsWorld::new(config());
    let wing = aile(&mut world, Vec3::Y);
    let start = world.pose(wing).unwrap().translation.y;
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
    }
    let end = world.pose(wing).unwrap().translation.y;
    assert!(
        end > start + 0.5,
        "l'aile aurait dû s'élever (start={start}, end={end})"
    );
}

#[test]
fn une_aile_de_profil_ne_porte_pas() {
    // Normale +x, alignée avec l'axe de l'écoulement (le vent est en x) : la
    // composante de la normale orthogonale à l'écoulement est nulle, pas de
    // portance. Sans gravité ni traînée, l'aile ne bouge pas.
    let mut world = PhysicsWorld::new(config());
    let wing = aile(&mut world, Vec3::X);
    let start = world.pose(wing).unwrap().translation;
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
    }
    let end = world.pose(wing).unwrap().translation;
    assert!(
        (end - start).length() < 0.01,
        "une aile de profil ne devrait pas bouger"
    );
}

/// Une caisse cubique immergée à y = −3, dans un fluide dont la densité est
/// donnée relativement à celle du corps (1 par défaut chez rapier).
fn caisse_immergee(world: &mut PhysicsWorld, densite_fluide: f32) -> ax_physics::BodyId {
    world.set_fluid(Some(FluidEnvironment {
        surface_y: 0.0,
        density: densite_fluide,
    }));
    world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, -3.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [0.5, 0.5, 0.5],
            },
        )
        .expect("une caisse est valide")
}

#[test]
fn flottabilite_fait_remonter() {
    // §10.6 : un fluide plus dense que le corps le fait remonter vers la surface.
    let mut world = PhysicsWorld::new(config());
    let caisse = caisse_immergee(&mut world, 2.0);
    world.set_drag(caisse, 1.0, 1.0); // amortit l'oscillation
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
    }
    let y = world.pose(caisse).unwrap().translation.y;
    assert!(
        y > -1.5,
        "la caisse aurait dû remonter vers la surface (y={y})"
    );
}

#[test]
fn corps_plus_dense_que_le_fluide_coule() {
    // §10.6 : un fluide moins dense que le corps ne le soutient pas — il coule.
    let mut world = PhysicsWorld::new(config());
    let caisse = caisse_immergee(&mut world, 0.5);
    for _ in 0..120 {
        world.advance(1.0 / 60.0);
    }
    let y = world.pose(caisse).unwrap().translation.y;
    assert!(y < -3.5, "la caisse trop dense aurait dû couler (y={y})");
}

/// Altitude, après une demi-seconde sous un fluide de densité 1000, d'un corps posé à
/// y = −10 avec la même densité : à l'équilibre, il ne doit pas bouger.
fn altitude_apres_une_demi_seconde(world: &mut PhysicsWorld, corps: BodyId) -> f32 {
    for _ in 0..30 {
        world.advance(1.0 / 60.0);
    }
    world.pose(corps).unwrap().translation.y
}

fn cube_de_densite_1000(x: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.5; 3],
        },
        density: 1000.0,
        material: ContactMaterial::default(),
        translation: Vec3::new(x, 0.0, 0.0),
        rotation: Quat::IDENTITY,
    }
}

#[test]
fn t375_un_cube_tourne_de_la_densite_du_fluide_reste_en_place() {
    // R-642, §10.6 : F = ρ·V_immergé·g, les huit coins de l'AABB n'approchant que la part
    // immergée. Tourné de 45°, un cube a une AABB deux fois plus grosse que lui : la prendre
    // pour son volume le ferait jaillir — c'est ce qui l'a fait rebondir sans fin en jeu.
    let mut world = PhysicsWorld::new(config());
    world.set_fluid(Some(FluidEnvironment {
        surface_y: 0.0,
        density: 1000.0,
    }));
    let cube = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, -10.0, 0.0),
            Quat::from_rotation_y(std::f32::consts::FRAC_PI_4),
            &[cube_de_densite_1000(0.0)],
        )
        .expect("un cube est valide");

    let y = altitude_apres_une_demi_seconde(&mut world, cube);
    assert!(
        (y + 10.0).abs() < 0.05,
        "le cube aurait dû rester à y = −10 (y={y})"
    );
}

#[test]
fn t375_la_poussee_d_un_corps_compte_tous_ses_colliders() {
    // Deux cubes en un corps, à la densité du fluide : la poussée porte sur les deux
    // volumes, sous les huit coins de l'AABB qui les englobe tous deux.
    let mut world = PhysicsWorld::new(config());
    world.set_fluid(Some(FluidEnvironment {
        surface_y: 0.0,
        density: 1000.0,
    }));
    let paire = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, -10.0, 0.0),
            Quat::IDENTITY,
            &[cube_de_densite_1000(-0.5), cube_de_densite_1000(0.5)],
        )
        .expect("deux cubes forment un corps valide");

    let y = altitude_apres_une_demi_seconde(&mut world, paire);
    assert!(
        (y + 10.0).abs() < 0.05,
        "la paire aurait dû rester à y = −10 (y={y})"
    );
}

#[test]
fn t375_un_cube_lache_dans_l_eau_en_tournant_ne_rejaillit_pas() {
    // Le cas vu en jeu le 2026-10-06 : un cube de la densité de l'eau, lâché de haut, qui
    // tourne en tombant. Rien ne lui rend d'énergie : une fois entré dans l'eau, il ne doit
    // pas en ressortir — il en jaillissait, puis rebondissait sans fin.
    let mut world = PhysicsWorld::new(config());
    world.set_fluid(Some(FluidEnvironment {
        surface_y: 0.0,
        density: 1000.0,
    }));
    let cube = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            &[cube_de_densite_1000(0.0)],
        )
        .expect("un cube est valide");
    // Une impulsion hors du centre de masse : il tombe en tournant.
    world.apply_impulse(
        cube,
        Vec3::new(0.0, 0.0, 400.0),
        Vec3::new(0.0, 0.5, 0.0),
        true,
    );

    let mut entre = false;
    let mut plus_haut_ensuite = f32::NEG_INFINITY;
    for _ in 0..600 {
        world.advance(1.0 / 60.0);
        let y = world.pose(cube).unwrap().translation.y;
        entre |= y < 0.0;
        if entre {
            plus_haut_ensuite = plus_haut_ensuite.max(y);
        }
    }
    assert!(entre, "le cube aurait dû entrer dans l'eau");
    assert!(
        plus_haut_ensuite < 0.5,
        "le cube est ressorti de l'eau jusqu'à y = {plus_haut_ensuite}"
    );
}

#[test]
fn gravity_scale_zero_fait_flotter() {
    // §10.6 : gravity_scale nul annule la chute.
    let mut world = PhysicsWorld::new(config());
    let flotteur = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_gravity_scale(flotteur, 0.0);
    for _ in 0..120 {
        world.advance(1.0 / 60.0);
    }
    let y = world.pose(flotteur).unwrap().translation.y;
    assert!(
        (y - 5.0).abs() < 0.01,
        "sans gravité le corps ne tombe pas (y={y})"
    );
}

/// Un sol statique et une bille posée dessus, au repos : elle finit par dormir.
fn bille_au_repos(world: &mut PhysicsWorld) -> BodyId {
    world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [5.0, 0.5, 5.0],
            },
        )
        .expect("un sol est valide");
    world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.5, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .expect("une bille est valide")
}

#[test]
fn un_corps_qui_s_endort_emet_sleep() {
    // §10.7 : l'endormissement d'un corps produit un événement SLEEP portant son
    // identité (assembly, node, matériau).
    let mut world = PhysicsWorld::new(config());
    let ball = bille_au_repos(&mut world);
    world.set_body_identity(ball, Handle::new(7, 1), 3);
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
    }
    assert_eq!(
        world.is_sleeping(ball),
        Some(true),
        "la bille devrait dormir"
    );
    let events = world.drain_events();
    let sleep = events
        .iter()
        .find(|event| event.kind == event_kind::SLEEP)
        .expect("un événement SLEEP");
    assert_eq!(sleep.assembly_a, Handle::new(7, 1));
    assert_eq!(sleep.node_a, 3);
    // Un événement à un seul corps n'a pas de contact, donc pas de matériau (ADR-149 D5).
    assert_eq!(sleep.material_a, NO_MATERIAL);
    assert_eq!(sleep.assembly_b, Handle::ABSENT);
    // Vidé : un second drain ne rend rien.
    assert!(world.drain_events().is_empty());
}

#[test]
fn sans_identite_l_evenement_est_absent() {
    // §10.7 : un corps sans identité déclarée émet à Handle::ABSENT.
    let mut world = PhysicsWorld::new(config());
    let _ball = bille_au_repos(&mut world);
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
    }
    let events = world.drain_events();
    let sleep = events
        .iter()
        .find(|event| event.kind == event_kind::SLEEP)
        .expect("un événement SLEEP");
    assert_eq!(sleep.assembly_a, Handle::ABSENT);
}

#[test]
fn le_plafond_compte_les_pertes() {
    // R-1011 : au-delà du plafond, les événements sont écartés mais comptés —
    // jamais de perte silencieuse.
    let mut world = PhysicsWorld::new(config());
    world.set_max_events_per_tick(1);
    world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [10.0, 0.5, 10.0],
            },
        )
        .expect("un sol est valide");
    for i in 0..5 {
        world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(i as f32 * 2.0, 0.5, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .expect("une bille est valide");
    }
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
    }
    assert!(
        world.dropped_event_count() > 0,
        "les SLEEP au-delà du plafond doivent être comptés"
    );
    assert!(
        world.drain_events().len() <= 1,
        "le lot ne dépasse pas le plafond"
    );
}

/// Un sol statique (sommet en y = 0) et une bille lâchée de y = 2, avec leurs
/// identités. Renvoie (monde, bille, sol) après câblage, avant simulation.
/// Un sol et une bille de densité 1, au contact neutre, dont les colliders portent les index de
/// matériau 3 et 9 (ADR-149) : sans table, l'index est porté tel quel jusqu'aux événements.
fn monde_impact() -> (PhysicsWorld, BodyId, BodyId) {
    let mut world = PhysicsWorld::new(config());
    let collider = |shape: Shape, material: u16| BodyCollider {
        shape,
        density: 1.0,
        material: ContactMaterial::unresolved(material),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    };
    let ground = world
        .add_assembly(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            &[collider(
                Shape::Cuboid {
                    half_extents: [5.0, 0.5, 5.0],
                },
                3,
            )],
        )
        .expect("un sol est valide");
    world.set_body_identity(ground, Handle::new(1, 1), 0);
    let ball = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 2.0, 0.0),
            Quat::IDENTITY,
            &[collider(Shape::Ball { radius: 0.5 }, 9)],
        )
        .expect("une bille est valide");
    world.set_body_identity(ball, Handle::new(5, 1), 2);
    (world, ball, ground)
}

#[test]
fn t305_un_contact_emet_contact_start_complet() {
    // §10.7, R-615 : l'impact produit un CONTACT_START peuplé.
    let (mut world, _ball, _ground) = monde_impact();
    let mut start = None;
    for _ in 0..90 {
        world.advance(1.0 / 60.0);
        if let Some(event) = world
            .drain_events()
            .into_iter()
            .find(|event| event.kind == event_kind::CONTACT_START)
        {
            start = Some(event);
            break;
        }
    }
    let event = start.expect("un CONTACT_START à l'impact");

    // Normale quasi verticale, contact près du sol.
    assert!(
        event.normal[1].abs() > 0.9,
        "normale verticale attendue : {:?}",
        event.normal
    );
    assert!(
        event.point[1].abs() < 0.2,
        "contact près du sol : {:?}",
        event.point
    );
    assert!(
        event.impulse > 0.0,
        "impulsion positive attendue : {}",
        event.impulse
    );
    // Vitesse relative au point : celle de l'approche, que le choc va absorber — une
    // chute de 1,5 m arrive à √(2·9,81·1,5) ≈ 5,4 m/s. Lue après la résolution, elle
    // serait déjà presque nulle, et la vitesse d'un impact ne se verrait jamais.
    assert!(
        (4.5..6.0).contains(&event.relative_velocity),
        "vitesse d'approche à l'impact : {}",
        event.relative_velocity
    );

    // Masse effective : au contact bas d'une sphère, r×n = 0, donc la masse
    // effective vaut la masse de la bille (rayon 0.5, densité 1) ≈ 0.524 kg. Le
    // sol statique n'y contribue pas.
    assert!(
        (0.45..0.65).contains(&event.effective_mass),
        "masse effective ≈ masse de la bille : {}",
        event.effective_mass
    );

    // La paire porte les deux identités et les matériaux de leurs colliders (ADR-149 D5), dans
    // un ordre quelconque.
    let paire = [
        (event.assembly_a, event.material_a),
        (event.assembly_b, event.material_b),
    ];
    assert!(
        paire.contains(&(Handle::new(5, 1), 9)),
        "identité de la bille : {paire:?}"
    );
    assert!(
        paire.contains(&(Handle::new(1, 1), 3)),
        "identité du sol : {paire:?}"
    );
}

#[test]
fn la_fin_d_un_contact_emet_contact_end() {
    // §10.7 : quand le contact cesse (ici le sol est retiré), un CONTACT_END est
    // émis, sans données de contact.
    let (mut world, _ball, ground) = monde_impact();
    // Laisse la bille se poser et vide les CONTACT_START.
    for _ in 0..120 {
        world.advance(1.0 / 60.0);
    }
    let _ = world.drain_events();
    // Le retrait du sol fait cesser le contact.
    assert!(world.remove_body(ground));
    world.advance(1.0 / 60.0);
    let events = world.drain_events();
    let end = events
        .iter()
        .find(|event| event.kind == event_kind::CONTACT_END)
        .expect("un CONTACT_END après le retrait du sol");
    assert_eq!(end.impulse, 0.0);
    assert_eq!(end.point, [0.0; 3]);
}

#[test]
fn t305_un_impact_emet_contact_impulse() {
    // §10.7 : un contact persistant assez fort produit un CONTACT_IMPULSE
    // au-dessus du seuil (R-1012).
    let (mut world, _ball, _ground) = monde_impact();
    let mut found = None;
    for _ in 0..90 {
        world.advance(1.0 / 60.0);
        if let Some(event) = world
            .drain_events()
            .into_iter()
            .find(|event| event.kind == event_kind::CONTACT_IMPULSE)
        {
            found = Some(event);
            break;
        }
    }
    let event = found.expect("un CONTACT_IMPULSE pendant l'impact");
    assert!(
        event.impulse >= 0.5,
        "impulsion au-dessus du seuil : {}",
        event.impulse
    );
    assert!(event.effective_mass > 0.0, "masse effective peuplée");
}

#[test]
fn t305_un_glissement_publie_l_impulsion_tangentielle() {
    // R-615 : un bloc qui glisse sur le sol frotte ; l'impulsion tangentielle publiée suit
    // la loi de Coulomb et vaut μ fois l'impulsion normale tant qu'il glisse — μ = 0,5,
    // moyenne des matériaux par défaut.
    let mut world = PhysicsWorld::new(config());
    world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [50.0, 0.5, 50.0],
            },
        )
        .expect("un sol est valide");
    let bloc = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.5, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5; 3],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("un bloc est valide");
    // Posé sur le sol, il s'y assied ; puis une tonne lancée à 5 m/s.
    for _ in 0..10 {
        world.advance(1.0 / 60.0);
    }
    let _ = world.drain_events();
    world.apply_impulse(bloc, Vec3::new(5000.0, 0.0, 0.0), Vec3::ZERO, false);

    world.advance(1.0 / 60.0);

    let impulsions = events_of(&mut world, event_kind::CONTACT_IMPULSE);
    let event = impulsions
        .first()
        .expect("le bloc pèse sur le sol : un CONTACT_IMPULSE");
    let ratio = event.tangent_impulse / event.impulse;
    assert!(
        (ratio - 0.5).abs() < 0.01,
        "Coulomb en glissement, t/n = μ : {ratio} (n = {}, t = {})",
        event.impulse,
        event.tangent_impulse
    );
}

#[test]
fn un_seuil_haut_filtre_les_impulsions() {
    // R-1012 : sous un seuil très élevé, aucun CONTACT_IMPULSE ne remonte.
    let (mut world, _ball, _ground) = monde_impact();
    world.set_contact_event_threshold(1.0e6);
    let mut impulses = 0;
    for _ in 0..120 {
        world.advance(1.0 / 60.0);
        impulses += world
            .drain_events()
            .into_iter()
            .filter(|event| event.kind == event_kind::CONTACT_IMPULSE)
            .count();
    }
    assert_eq!(impulses, 0, "aucun CONTACT_IMPULSE sous un seuil énorme");
}

#[test]
fn t305_une_paire_emet_une_impulsion_par_tick_la_plus_forte_de_ses_sous_pas() {
    // R-1011 (ADR-146) : à quatre sous-pas par tick, une paire n'émet qu'un CONTACT_IMPULSE
    // par tick, celui de son impulsion la plus forte. Le témoin avance d'un sous-pas par
    // tick : mêmes sous-pas, donc une impulsion par sous-pas, à comparer. Le seuil descend
    // sous l'impulsion de la bille au repos (0,52 kg, `mg·dt` ≈ 0,085 N·s) : chaque sous-pas
    // au contact émet, et pas seulement celui de l'impact.
    let (mut temoin, _, _) = monde_impact();
    let (mut world, _, _) = monde_impact();
    temoin.set_contact_event_threshold(0.01);
    world.set_contact_event_threshold(0.01);
    let mut ticks_a_impulsions_distinctes = 0;
    for tick in 0..30 {
        let mut par_sous_pas = Vec::new();
        for _ in 0..4 {
            assert_eq!(temoin.advance(1.0 / 60.0), 1);
            par_sous_pas.extend(events_of(&mut temoin, event_kind::CONTACT_IMPULSE));
        }
        assert_eq!(world.advance(4.0 / 60.0), 4);
        let impulsions = events_of(&mut world, event_kind::CONTACT_IMPULSE);

        let plus_forte = par_sous_pas.iter().copied().reduce(|kept, next| {
            if next.impulse > kept.impulse {
                next
            } else {
                kept
            }
        });
        assert_eq!(
            impulsions,
            plus_forte.into_iter().collect::<Vec<_>>(),
            "tick {tick} : la plus forte des sous-pas {:?}",
            par_sous_pas.iter().map(|e| e.impulse).collect::<Vec<_>>()
        );
        if par_sous_pas
            .windows(2)
            .any(|pair| pair[0].impulse != pair[1].impulse)
        {
            ticks_a_impulsions_distinctes += 1;
        }
    }
    // Sans impulsions distinctes d'un sous-pas à l'autre, « la plus forte » ne se
    // distinguerait ni de la première ni de la dernière.
    assert!(
        ticks_a_impulsions_distinctes > 0,
        "le scénario doit produire des impulsions distinctes au sein d'un tick"
    );
}

/// Un cube de 1 m et 1 000 kg, posé à `centre`, et la dalle statique donnée par `(centre, demi-dimensions)`.
fn cube_et_dalle(
    config: PhysicsConfig,
    centre: Vec3,
    dalle: (Vec3, [f32; 3]),
) -> (PhysicsWorld, BodyId) {
    let mut world = PhysicsWorld::new(config);
    world
        .add_body(
            BodyKind::Static,
            dalle.0,
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: dalle.1,
            },
        )
        .expect("une dalle est valide");
    let cube = world
        .add_assembly(
            BodyKind::Dynamic,
            centre,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5; 3],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("un cube est valide");
    (world, cube)
}

#[test]
fn r615_l_impulsion_d_une_paire_au_repos_est_celle_de_tous_ses_points() {
    // R-615, R-1011 : l'unique événement d'une paire porte l'impulsion de la paire. Un cube posé à plat touche par
    // plusieurs points ; ensemble ils rendent son poids sur le pas, m·g·dt = 1000 × 9,81 / 60 ≈ 163,5 N·s.
    let (mut world, _) = cube_et_dalle(
        config(),
        Vec3::new(0.0, 0.5, 0.0),
        (Vec3::new(0.0, -0.5, 0.0), [50.0, 0.5, 50.0]),
    );
    for _ in 0..30 {
        world.advance(1.0 / 60.0);
    }
    let _ = world.drain_events();
    world.advance(1.0 / 60.0);
    let event = *events_of(&mut world, event_kind::CONTACT_IMPULSE)
        .first()
        .expect("le cube pèse sur la dalle");
    let poids = 1000.0 * 9.81 / 60.0;
    assert!(
        (event.impulse - poids).abs() < 0.05 * poids,
        "impulsion de la paire : {} N·s, attendu {poids}",
        event.impulse
    );
}

#[test]
fn r615_un_choc_a_plat_rapporte_la_quantite_de_mouvement_arretee() {
    // Un cube de 1 000 kg lancé à plat à 5 m/s contre un mur, sans pesanteur : le choc arrête 5 000 N·s, et les
    // CONTACT_IMPULSE de la paire les rapportent — c'est ce que Java partage avec une entité heurtée (ADR-123 §7).
    let mut sans_pesanteur = config();
    sans_pesanteur.gravity = Vec3::ZERO;
    let (mut world, cube) = cube_et_dalle(
        sans_pesanteur,
        Vec3::ZERO,
        (Vec3::new(2.0, 0.0, 0.0), [0.5, 5.0, 5.0]),
    );
    world.apply_impulse(cube, Vec3::new(5000.0, 0.0, 0.0), Vec3::ZERO, false);
    let mut rapportee = 0.0;
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
        rapportee += events_of(&mut world, event_kind::CONTACT_IMPULSE)
            .iter()
            .map(|event| event.impulse)
            .sum::<f32>();
    }
    assert!(
        (4500.0..5500.0).contains(&rapportee),
        "impulsions rapportées : {rapportee} N·s sur 5 000 arrêtées"
    );
}

#[test]
fn un_capteur_emet_enter_puis_exit() {
    // §10.7 : un corps traversant un capteur produit SENSOR_ENTER puis
    // SENSOR_EXIT ; le capteur ne l'arrête pas.
    let mut world = PhysicsWorld::new(config());
    let sensor = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, 0.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [2.0, 0.5, 2.0],
            },
        )
        .expect("un capteur est valide");
    world.set_sensor(sensor, true);
    world.set_body_identity(sensor, Handle::new(9, 1), 0);
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.3 },
        )
        .expect("une bille est valide");
    world.set_body_identity(ball, Handle::new(4, 1), 0);

    let mut enter = None;
    let mut exit = false;
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
        for event in world.drain_events() {
            if event.kind == event_kind::SENSOR_ENTER {
                enter = Some(event);
            }
            if event.kind == event_kind::SENSOR_EXIT {
                exit = true;
            }
        }
    }
    let enter = enter.expect("un SENSOR_ENTER quand la bille entre");
    assert!(
        exit,
        "un SENSOR_EXIT quand la bille ressort (elle traverse)"
    );
    // Le capteur ne résout rien : pas de données de contact.
    assert_eq!(enter.impulse, 0.0);
    let paire = [enter.assembly_a, enter.assembly_b];
    assert!(paire.contains(&Handle::new(9, 1)), "identité du capteur");
    assert!(paire.contains(&Handle::new(4, 1)), "identité de la bille");
    // La bille a bien traversé, pas rebondi.
    assert!(
        world.pose(ball).unwrap().translation.y < -1.0,
        "la bille traverse le capteur"
    );
}

#[test]
fn body_states_compose_la_position_monde() {
    // DM-08 : la position monde (f64) est recomposée depuis la simulation f32 par
    // l'origine flottante de la dimension.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(3, 1), 7);
    let origin = FloatingOrigin::new(DVec3::new(1000.0, 0.0, 0.0));
    let states = world.body_states(&origin);
    assert_eq!(states.len(), 1);
    let state = states[0];
    assert_eq!(state.handle, Handle::new(3, 1));
    assert!(
        (state.position[0] - 1000.0).abs() < 1e-3,
        "x monde : {}",
        state.position[0]
    );
    assert!(
        (state.position[1] - 5.0).abs() < 1e-3,
        "y monde : {}",
        state.position[1]
    );
}

#[test]
fn body_states_rapporte_les_statiques_et_filtre_les_anonymes() {
    // DM-08 : seuls les corps identifiés sont rapportés, statiques compris (ADR-216, précision du 2026-12-23).
    let mut world = PhysicsWorld::new(config());
    let sol = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [5.0, 0.5, 5.0],
            },
        )
        .unwrap();
    world.set_body_identity(sol, Handle::new(1, 1), 0);
    // Dynamique sans identité : exclu.
    world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(3.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    // Dynamique identifié : inclus.
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.5, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(9, 1), 0);
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
    }
    let states = world.body_states(&FloatingOrigin::new(DVec3::ZERO));
    let handles: Vec<Handle> = states.iter().map(|state| state.handle).collect();
    assert_eq!(
        handles,
        [Handle::new(1, 1), Handle::new(9, 1)],
        "les deux corps identifiés, le statique compris ; pas l'anonyme"
    );
    assert!(
        states
            .iter()
            .all(|state| state.flags & body_state_flags::SLEEPING != 0),
        "un statique dort toujours, et la bille posée finit par dormir"
    );
}

#[test]
fn body_states_marque_in_fluid() {
    // DM-08 : un corps immergé porte le drapeau IN_FLUID.
    let mut world = PhysicsWorld::new(config());
    world.set_fluid(Some(FluidEnvironment {
        surface_y: 10.0,
        density: 2.0,
    }));
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(4, 1), 0);
    let states = world.body_states(&FloatingOrigin::new(DVec3::ZERO));
    assert_eq!(states.len(), 1);
    assert!(
        states[0].flags & body_state_flags::IN_FLUID != 0,
        "immergé sous la surface"
    );
}

/// Une dalle statique de 10 × 1 × 10 blocs, de dessus à y = 0, dans les groupes `groups`.
fn dalle(world: &mut PhysicsWorld, groups: CollisionGroups) -> BodyId {
    let sol = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [5.0, 0.5, 5.0],
            },
        )
        .unwrap();
    world.set_collision_groups(sol, groups);
    sol
}

/// Les drapeaux du seul état rapporté.
fn drapeaux(world: &PhysicsWorld) -> u32 {
    let states = world.body_states(&FloatingOrigin::new(DVec3::ZERO));
    assert_eq!(states.len(), 1);
    states[0].flags
}

#[test]
fn adr204_touching_ground_suit_le_contact_avec_le_monde() {
    // ADR-204 D5 : posée sur une tuile du monde, la bille touche le sol ; en l'air, non.
    let mut world = PhysicsWorld::new(config());
    dalle(&mut world, CollisionGroups::WORLD_TILE);
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 1.5, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(4, 1), 0);
    world.advance(1.0 / 60.0);
    assert_eq!(
        drapeaux(&world) & body_state_flags::TOUCHING_GROUND,
        0,
        "à un bloc du sol, elle ne le touche pas"
    );
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
    }
    assert_ne!(
        drapeaux(&world) & body_state_flags::TOUCHING_GROUND,
        0,
        "posée sur la tuile, elle touche le sol"
    );
}

#[test]
fn adr204_touching_ground_ignore_un_corps_d_assembly() {
    // ADR-204 D5 : la même bille posée sur le corps d'une autre assembly ne touche pas le monde.
    let mut world = PhysicsWorld::new(config());
    let plateau = dalle(&mut world, CollisionGroups::ALL);
    world.set_body_identity(plateau, Handle::new(9, 1), 0);
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.6, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(4, 1), 0);
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
    }
    let states = world.body_reports(&FloatingOrigin::new(DVec3::ZERO)).states;
    let bille = states
        .iter()
        .find(|state| state.handle == Handle::new(4, 1))
        .unwrap();
    assert_eq!(bille.flags & body_state_flags::TOUCHING_GROUND, 0);
}

#[test]
fn adr204_la_part_immergee_suit_la_surface() {
    // ADR-204 D5 : centre à la surface, la moitié des coins de l'emprise est immergée ; au-dessus, rien ; dessous,
    // tout. Elle est au rang de l'état, et nulle si et seulement si IN_FLUID manque.
    let part = |y: f32| {
        let mut world = PhysicsWorld::new(config());
        world.set_fluid(Some(FluidEnvironment {
            surface_y: 10.0,
            density: 1000.0,
        }));
        let ball = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, y, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        world.set_body_identity(ball, Handle::new(4, 1), 0);
        let reports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
        assert_eq!(reports.environments.len(), reports.states.len());
        let immersion = reports.environments[0].immersion;
        assert_eq!(
            immersion > 0.0,
            reports.states[0].flags & body_state_flags::IN_FLUID != 0
        );
        immersion
    };
    assert_eq!(part(10.0), 0.5);
    assert_eq!(part(12.0), 0.0);
    assert_eq!(part(5.0), 1.0);
    // Sans fluide déclaré, nulle.
    let mut sec = PhysicsWorld::new(config());
    let ball = sec
        .add_body(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    sec.set_body_identity(ball, Handle::new(4, 1), 0);
    let reports = sec.body_reports(&FloatingOrigin::new(DVec3::ZERO));
    assert_eq!(reports.environments[0].immersion, 0.0);
}

#[test]
fn contacts_deterministes() {
    // R-1020 : le lot d'événements de contact est reproductible.
    let run = || {
        let (mut world, _b, _g) = monde_impact();
        let mut events = Vec::new();
        for _ in 0..90 {
            world.advance(1.0 / 60.0);
            events.extend(world.drain_events());
        }
        events
    };
    assert_eq!(run(), run());
}

#[test]
fn evenements_deterministes() {
    // R-1020 : le lot d'événements est reproductible d'une exécution à l'autre.
    let run = || {
        let mut world = PhysicsWorld::new(config());
        let ball = bille_au_repos(&mut world);
        world.set_body_identity(ball, Handle::new(1, 1), 0);
        for _ in 0..180 {
            world.advance(1.0 / 60.0);
        }
        world.drain_events()
    };
    assert_eq!(run(), run());
}

// --- Garde-fous R-180 / R-181 (tranche 4c) ---------------------------------

#[test]
fn t306_le_clamp_borne_la_vitesse_lineaire() {
    // R-180 : au-delà de la borne, la vitesse est ramenée à celle-ci, le drapeau
    // CLAMPED est posé et le fait est journalisé.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(1, 1), 0);
    world.set_velocity_limits(ball, 5.0, 100.0);
    // Une forte impulsion propulse la bille bien au-delà de 5 m/s.
    world.apply_impulse(ball, Vec3::new(1000.0, 0.0, 0.0), Vec3::ZERO, false);

    world.advance(1.0 / 60.0);

    let speed = world.velocity(ball).unwrap().length();
    assert!(
        (speed - 5.0).abs() < 1.0e-2,
        "vitesse ramenée à la borne, obtenu {speed}"
    );
    let states = world.body_states(&FloatingOrigin::new(DVec3::ZERO));
    assert_eq!(states.len(), 1);
    assert!(
        states[0].flags & body_state_flags::CLAMPED != 0,
        "drapeau CLAMPED posé"
    );
    assert_eq!(world.clamp_journal_count(), 1, "un clamp journalisé");
    assert_eq!(world.invalid_state_count(), 0, "aucun état invalide");
    // ADR-123 §11 : le clamp journalisé part vers Java, CLAMPED de code 1.
    let clamped = events_of(&mut world, event_kind::CLAMPED);
    assert_eq!(clamped.len(), 1);
    assert_eq!(clamped[0].data, event_data::CLAMPED_VELOCITY);
    assert_eq!(clamped[0].assembly_a, Handle::new(1, 1));
}

/// Vide le lot d'événements du monde et en garde ceux du genre `kind`.
fn events_of(world: &mut PhysicsWorld, kind: u32) -> Vec<ax_physics::PhysicsEvent> {
    world
        .drain_events()
        .into_iter()
        .filter(|event| event.kind == kind)
        .collect()
}

#[test]
fn t306_le_clamp_borne_la_vitesse_angulaire() {
    // R-180 : la borne angulaire agit indépendamment de la linéaire.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_velocity_limits(ball, 300.0, 2.0);
    // Impulsion appliquée hors du centre : elle crée une rotation rapide.
    world.apply_impulse(
        ball,
        Vec3::new(0.0, 0.0, 500.0),
        Vec3::new(0.4, 0.0, 0.0),
        true,
    );

    world.advance(1.0 / 60.0);

    let ang_speed = world.angular_velocity(ball).unwrap().length();
    assert!(
        ang_speed <= 2.0 + 1.0e-2,
        "vitesse angulaire bornée, obtenu {ang_speed}"
    );
    assert_eq!(world.clamp_journal_count(), 1);
}

#[test]
fn t306_sans_depassement_aucun_clamp() {
    // Sous les bornes par défaut (300 m/s), une impulsion modérée ne clampe rien.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(2, 1), 0);
    world.apply_impulse(ball, Vec3::new(1.0, 0.0, 0.0), Vec3::ZERO, false);

    world.advance(1.0 / 60.0);

    let states = world.body_states(&FloatingOrigin::new(DVec3::ZERO));
    assert!(
        states[0].flags & body_state_flags::CLAMPED == 0,
        "pas de clamp"
    );
    assert_eq!(world.clamp_journal_count(), 0);
    assert!(events_of(&mut world, event_kind::CLAMPED).is_empty());
}

#[test]
fn t306_un_etat_non_fini_est_restaure_et_endormi() {
    // R-181 / FM-20 / E-2030 : une impulsion NaN rend l'état non fini ; le corps
    // revient au dernier état valide (sa pose de départ) et est endormi.
    let mut world = PhysicsWorld::new(config());
    let spawn = Vec3::new(0.0, 5.0, 0.0);
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            spawn,
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(3, 1), 0);
    world.apply_impulse(ball, Vec3::NAN, Vec3::ZERO, false);

    world.advance(1.0 / 60.0);

    assert_eq!(world.invalid_state_count(), 1, "un état invalide restauré");
    let states = world.body_states(&FloatingOrigin::new(DVec3::ZERO));
    assert_eq!(states.len(), 1);
    let position = states[0].position;
    assert!(
        position.iter().all(|c| c.is_finite()),
        "position finie après restauration"
    );
    assert!(
        (position[1] - 5.0).abs() < 1.0e-3,
        "revenu à la pose de départ, y={}",
        position[1]
    );
    assert!(
        states[0].flags & body_state_flags::SLEEPING != 0,
        "endormi de force"
    );
    // ADR-123 §8 : la restauration se voit — RECOVERED, corps et code 2030.
    let recovered = events_of(&mut world, event_kind::RECOVERED);
    assert_eq!(recovered.len(), 1);
    assert_eq!(recovered[0].assembly_a, Handle::new(3, 1));
    assert_eq!(recovered[0].data, event_data::RECOVERED_INVALID_STATE);
}

#[test]
fn t306_une_position_hors_du_monde_est_restauree() {
    // R-181 : une position finie mais hors des limites du monde déclenche une
    // restauration. Un corps dynamique ne peut y parvenir par la dynamique (sa
    // vitesse est bornée) ; on l'y place donc directement, cas qu'un appelant
    // fautif pourrait provoquer. Faute d'état valide antérieur, il est parqué à
    // l'origine, endormi.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(2.0e7, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(5, 1), 0);

    world.advance(1.0 / 60.0);

    assert_eq!(
        world.invalid_state_count(),
        1,
        "un état hors du monde restauré"
    );
    let states = world.body_states(&FloatingOrigin::new(DVec3::ZERO));
    let position = states[0].position;
    assert!(
        position.iter().all(|c| c.is_finite()),
        "position finie après restauration"
    );
    assert!(
        position[0].abs() < 1.0,
        "parqué à l'origine, x={}",
        position[0]
    );
    assert!(
        states[0].flags & body_state_flags::SLEEPING != 0,
        "endormi de force"
    );
    let recovered = events_of(&mut world, event_kind::RECOVERED);
    assert_eq!(recovered.len(), 1);
    assert_eq!(recovered[0].assembly_a, Handle::new(5, 1));
    assert_eq!(recovered[0].data, event_data::RECOVERED_INVALID_STATE);
}

#[test]
fn t306_la_journalisation_du_clamp_est_debitee_par_minute() {
    // R-180 : un clamp est journalisé au plus une fois par corps et par minute.
    // On maintient la bille au-dessus de sa borne à chaque tick ; le compteur ne
    // bouge qu'une fois avant la minute, une seconde fois après l'avoir franchie.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_velocity_limits(ball, 1.0, 100.0);

    // Dix ticks (bien en deçà d'une minute) : un seul clamp journalisé.
    let mut clamped = 0;
    for _ in 0..10 {
        world.apply_impulse(ball, Vec3::new(100.0, 0.0, 0.0), Vec3::ZERO, false);
        world.advance(1.0 / 60.0);
        clamped += events_of(&mut world, event_kind::CLAMPED).len();
    }
    assert_eq!(
        world.clamp_journal_count(),
        1,
        "un seul clamp dans la première minute"
    );
    assert_eq!(clamped, 1, "un seul CLAMPED, au débit du journal");

    // Assez de ticks pour franchir 60 s simulées (3600 sous-pas) : un second.
    for _ in 0..3600 {
        world.apply_impulse(ball, Vec3::new(100.0, 0.0, 0.0), Vec3::ZERO, false);
        world.advance(1.0 / 60.0);
        clamped += events_of(&mut world, event_kind::CLAMPED).len();
    }
    assert_eq!(
        world.clamp_journal_count(),
        2,
        "un second clamp après la minute"
    );
    assert_eq!(clamped, 2);
}

#[test]
fn t306_les_garde_fous_sont_deterministes() {
    // R-1020 : clamp et restauration produisent le même état d'une exécution à
    // l'autre.
    let run = || {
        let mut world = PhysicsWorld::new(config());
        let a = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, 5.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        world.set_body_identity(a, Handle::new(7, 1), 0);
        world.set_velocity_limits(a, 5.0, 100.0);
        let b = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(3.0, 5.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        world.set_body_identity(b, Handle::new(8, 1), 0);
        world.apply_impulse(a, Vec3::new(1000.0, 0.0, 0.0), Vec3::ZERO, false);
        world.apply_impulse(b, Vec3::NAN, Vec3::ZERO, false);
        for _ in 0..30 {
            world.advance(1.0 / 60.0);
        }
        (
            world.body_states(&FloatingOrigin::new(DVec3::ZERO)),
            world.clamp_journal_count(),
            world.invalid_state_count(),
            world.drain_events(),
        )
    };
    assert_eq!(run(), run());
}

// --- FM-22 : empilement instable (ADR-123 §10) ------------------------------

/// Un sol statique, face supérieure en y = 0.
fn sol_statique(world: &mut PhysicsWorld) {
    world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [10.0, 0.5, 10.0],
            },
        )
        .expect("un sol est valide");
}

/// Un bloc d'une tonne, cube de 1 m centré à la hauteur `y`.
fn bloc(world: &mut PhysicsWorld, y: f32) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, y, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5; 3],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("un bloc est valide")
}

/// Un sous-pas pendant lequel `corps` est secoué sur place : sa vitesse horizontale est
/// portée à ±1 m/s, en alternance d'un sous-pas à l'autre.
fn secoue(world: &mut PhysicsWorld, corps: BodyId, pas: u32) {
    let cible = if pas.is_multiple_of(2) { 1.0 } else { -1.0 };
    let masse = world.body_mass(corps).unwrap();
    let vx = world.velocity(corps).unwrap().x;
    world.apply_impulse(
        corps,
        Vec3::new((cible - vx) * masse, 0.0, 0.0),
        Vec3::ZERO,
        false,
    );
    world.advance(1.0 / 60.0);
}

#[test]
fn t307_un_bloc_qui_s_agite_sur_un_empilement_est_amorti_puis_endormi() {
    // FM-22 : en une seconde, le bloc du dessus parcourt près d'un mètre sans aller nulle
    // part, en appui sur un autre corps dynamique.
    let mut world = PhysicsWorld::new(config());
    sol_statique(&mut world);
    let dessous = bloc(&mut world, 0.5);
    let dessus = bloc(&mut world, 1.5);
    world.set_body_identity(dessus, Handle::new(4, 1), 0);
    let mut signaux = Vec::new();

    // Une seconde d'agitation : palier 1, le bloc et son voisin amortis.
    for pas in 0..60 {
        secoue(&mut world, dessus, pas);
        signaux.extend(events_of(&mut world, event_kind::CLAMPED));
    }
    assert_eq!(signaux.len(), 1, "{signaux:?}");
    assert_eq!(
        (signaux[0].assembly_a, signaux[0].data),
        (Handle::new(4, 1), event_data::CLAMPED_STACKING)
    );
    assert_eq!(world.damping(dessus), Some((5.0, 5.0)));
    assert_eq!(world.damping(dessous), Some((5.0, 5.0)));

    // Une seconde de plus, toujours agité malgré l'amortissement : palier 2, le groupe dort.
    for pas in 60..120 {
        secoue(&mut world, dessus, pas);
        signaux.extend(events_of(&mut world, event_kind::CLAMPED));
    }
    assert_eq!(signaux.len(), 2, "{signaux:?}");
    assert_eq!(world.is_sleeping(dessus), Some(true));
    assert_eq!(world.is_sleeping(dessous), Some(true));
    assert_eq!(
        world.damping(dessus),
        Some((0.0, 0.0)),
        "amortissement d'origine rendu"
    );
    assert_eq!(world.damping(dessous), Some((0.0, 0.0)));
}

#[test]
fn t307_un_empilement_calme_retrouve_ses_amortissements() {
    let mut world = PhysicsWorld::new(config());
    sol_statique(&mut world);
    let dessous = bloc(&mut world, 0.5);
    let dessus = bloc(&mut world, 1.5);
    for pas in 0..60 {
        secoue(&mut world, dessus, pas);
    }
    assert_eq!(world.damping(dessus), Some((5.0, 5.0)));

    // Plus rien ne le secoue : à la fin de la fenêtre amortie, l'empilement est calme.
    for _ in 0..60 {
        world.advance(1.0 / 60.0);
    }

    assert_eq!(world.damping(dessus), Some((0.0, 0.0)));
    assert_eq!(world.damping(dessous), Some((0.0, 0.0)));
    assert_eq!(
        events_of(&mut world, event_kind::CLAMPED).len(),
        1,
        "seul le palier 1 s'est signalé"
    );
}

#[test]
fn t307_un_bloc_seul_sur_le_sol_n_est_pas_un_empilement() {
    // FM-22 vise les empilements : sans voisin dynamique, l'agitation ne déclenche rien.
    let mut world = PhysicsWorld::new(config());
    sol_statique(&mut world);
    let seul = bloc(&mut world, 0.5);
    for pas in 0..120 {
        secoue(&mut world, seul, pas);
    }
    assert!(events_of(&mut world, event_kind::CLAMPED).is_empty());
    assert_eq!(world.damping(seul), Some((0.0, 0.0)));
}

/// Une plaque légère, de 13 kg.
fn plaque_a(world: &mut PhysicsWorld, place: Vec3, material: ContactMaterial) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            place,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.4, 0.025, 0.4],
                },
                density: 400.0,
                material,
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("une plaque est valide")
}

/// Une plaque légère (13 kg) posée sur un bloc d'une tonne, tous deux au repos sur le sol.
fn plaque_sur_un_bloc() -> (PhysicsWorld, BodyId, BodyId) {
    let mut world = PhysicsWorld::new(config());
    sol_statique(&mut world);
    let dessous = bloc(&mut world, 0.5);
    let plaque = plaque_a(
        &mut world,
        Vec3::new(0.0, 1.025, 0.0),
        ContactMaterial::default(),
    );
    for _ in 0..120 {
        world.advance(1.0 / 60.0);
    }
    assert_eq!(world.is_sleeping(dessous), Some(true), "la pile dort");
    (world, dessous, plaque)
}

/// Un sous-pas pendant lequel la vitesse horizontale de `corps` est portée à `vx`.
fn pousse_a(world: &mut PhysicsWorld, corps: BodyId, vx: f32) {
    let masse = world.body_mass(corps).unwrap();
    let ecart = vx - world.velocity(corps).unwrap().x;
    world.apply_impulse(corps, Vec3::new(ecart * masse, 0.0, 0.0), Vec3::ZERO, true);
    world.advance(1.0 / 60.0);
}

#[test]
fn t1713_une_piece_qui_vibre_ne_tient_pas_eveillee_une_pile_au_repos() {
    // FM-22 : la plaque vibre à ±0,2 m/s, 3 mm autour de sa place : trop vite pour que Rapier l'endorme, trop peu de chemin
    // pour les dix seuils. Ce qui la porte ne bouge pas.
    let (mut world, dessous, plaque) = plaque_sur_un_bloc();
    let mut dort = 0;
    for pas in 0..240 {
        // Une vibration est interne à la pile : endormie, plus rien ne la secoue.
        if world.is_sleeping(plaque) == Some(true) && pas > 0 {
            world.advance(1.0 / 60.0);
            dort += 1;
        } else {
            pousse_a(&mut world, plaque, if pas % 2 == 0 { 0.2 } else { -0.2 });
        }
    }
    assert!(dort > 60, "la plaque s'endort : {dort} sous-pas");
    assert_eq!(
        world.is_sleeping(dessous),
        Some(true),
        "et la pile avec elle"
    );
    assert_eq!(
        world.damping(plaque),
        Some((0.0, 0.0)),
        "amortissement rendu"
    );
}

#[test]
fn t1713_la_piece_compte_les_appuis_de_son_assembly() {
    // Une pièce articulée qui vibre ne touche ce qui l'entoure qu'un sous-pas sur deux, ou jamais : c'est son assembly qui est
    // prise dans la pile. Ici la plaque vibre à côté, et le bloc dont elle est une pièce repose sur un autre.
    let mut world = PhysicsWorld::new(config());
    sol_statique(&mut world);
    let _dessous = bloc(&mut world, 0.5);
    let dessus = bloc(&mut world, 1.5);
    let plaque = plaque_a(
        &mut world,
        Vec3::new(3.0, 0.025, 0.0),
        ContactMaterial::default(),
    );
    let ensemble = Handle::new(4, 1);
    world.set_body_identity(dessus, ensemble, 0);
    world.set_body_identity(plaque, ensemble, 1);
    let mut dort = 0;
    for pas in 0..240 {
        if world.is_sleeping(plaque) == Some(true) && pas > 0 {
            world.advance(1.0 / 60.0);
            dort += 1;
        } else {
            pousse_a(&mut world, plaque, if pas % 2 == 0 { 0.2 } else { -0.2 });
        }
    }
    assert!(dort > 60, "la plaque s'endort : {dort} sous-pas");
}

#[test]
fn t1713_une_piece_qui_tourne_sur_place_n_est_pas_freinee() {
    // Une toupie, une roue libre : son centre ne bouge pas, mais elle n'est pas coincée.
    let mut world = PhysicsWorld::new(config());
    sol_statique(&mut world);
    let _dessous = bloc(&mut world, 0.5);
    let glissant = ContactMaterial {
        friction: 0.0,
        friction_combine: CombineRule::Min,
        ..ContactMaterial::default()
    };
    let toupie = plaque_a(&mut world, Vec3::new(0.0, 1.025, 0.0), glissant);
    for _ in 0..30 {
        world.advance(1.0 / 60.0);
    }
    // Un couple pur : deux poussées opposées, de part et d'autre du centre.
    for cote in [1.0, -1.0] {
        world.apply_impulse(
            toupie,
            Vec3::new(0.0, 0.0, -5.0 * cote),
            Vec3::new(0.4 * cote, 0.0, 0.0),
            true,
        );
    }
    let depart = world.angular_velocity(toupie).unwrap().y;
    assert!(depart.abs() > 1.0, "elle tourne : {depart} rad/s");
    for pas in 0..240 {
        world.advance(1.0 / 60.0);
        assert_eq!(world.damping(toupie), Some((0.0, 0.0)), "pas {pas}");
        assert_eq!(world.is_sleeping(toupie), Some(false), "pas {pas}");
    }
    let place = world.pose(toupie).unwrap().translation;
    assert!(place.x.hypot(place.z) < 0.05, "restée sur place : {place}");
}

#[test]
fn t1713_une_piece_qui_balance_ou_qu_on_commande_n_est_pas_freinee() {
    // Elle va et vient de 10 cm en une seconde pile : revenue à sa place à la fin de la fenêtre, elle l'a pourtant quittée.
    let (mut world, _, plaque) = plaque_sur_un_bloc();
    for pas in 0..240u32 {
        let phase = core::f32::consts::TAU * pas as f32 / 60.0;
        pousse_a(
            &mut world,
            plaque,
            0.1 * core::f32::consts::TAU * phase.cos(),
        );
        assert_eq!(world.damping(plaque), Some((0.0, 0.0)), "pas {pas}");
        assert_eq!(world.is_sleeping(plaque), Some(false), "pas {pas}");
    }

    // Une force de l'API la tient sur place, en vibration : qui commande un corps le garde.
    let (mut world, _, plaque) = plaque_sur_un_bloc();
    for pas in 0..240 {
        world.apply_force(plaque, Vec3::Y, None);
        pousse_a(&mut world, plaque, if pas % 2 == 0 { 0.2 } else { -0.2 });
        assert_eq!(world.damping(plaque), Some((0.0, 0.0)), "pas {pas}");
        assert_eq!(world.is_sleeping(plaque), Some(false), "pas {pas}");
    }
}

#[test]
fn la_masse_vient_de_la_densite_du_collider() {
    // R-622 : la masse est calculée depuis la densité du collider. Un cube de
    // demi-dimensions [1,1,1] occupe 2×2×2 = 8 m³ ; à 1000 kg/m³, il pèse 8000 kg.
    let mut world = PhysicsWorld::new(config());
    let cube = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [1.0, 1.0, 1.0],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("un cube est une forme valide");
    let mass = world.body_mass(cube).expect("le corps existe");
    assert!(
        (mass - 8000.0).abs() < 1.0,
        "masse = densité × volume, attendu 8000, obtenu {mass}"
    );
}

#[test]
fn la_masse_est_proportionnelle_a_la_densite() {
    // Doubler la densité double la masse (R-622) : c'est ce qui distingue le vrai
    // câblage des densités d'un défaut rapier uniforme.
    let masse = |density: f32| {
        let mut world = PhysicsWorld::new(config());
        let ball = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::ZERO,
                Quat::IDENTITY,
                &[BodyCollider {
                    shape: Shape::Ball { radius: 0.5 },
                    density,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("une bille est valide");
        world.body_mass(ball).expect("le corps existe")
    };
    let simple = masse(1000.0);
    let double = masse(2000.0);
    assert!(simple > 0.0, "masse strictement positive");
    assert!(
        (double - 2.0 * simple).abs() < simple * 1.0e-3,
        "densité doublée → masse doublée, {double} vs 2×{simple}"
    );
}

#[test]
fn le_centre_de_masse_penche_vers_le_collider_dense() {
    // Deux cubes identiques, l'un en +x, l'autre en −x ; le +x deux fois plus
    // dense. Le centre de masse doit pencher vers le cube dense (R-622,
    // multi-matériaux). COM analytique : (2000·(+1) + 1000·(−1)) / 3000 = +1/3.
    let cube = || Shape::Cuboid {
        half_extents: [0.5, 0.5, 0.5],
    };
    let mut world = PhysicsWorld::new(config());
    let body = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[
                BodyCollider {
                    shape: cube(),
                    density: 2000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::new(1.0, 0.0, 0.0),
                    rotation: Quat::IDENTITY,
                },
                BodyCollider {
                    shape: cube(),
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::new(-1.0, 0.0, 0.0),
                    rotation: Quat::IDENTITY,
                },
            ],
        )
        .expect("deux cubes sont valides");
    let com = world.body_center_of_mass(body).expect("le corps existe");
    assert!(
        (com.x - 1.0 / 3.0).abs() < 0.05,
        "le COM penche vers le cube dense (+1/3 en x), obtenu {}",
        com.x
    );
    assert!(
        com.y.abs() < 1.0e-3 && com.z.abs() < 1.0e-3,
        "le COM reste centré en y et z, obtenu {com:?}"
    );
}

/// Un champ de hauteurs plat, minimal (2×2), pour les tests de forme.
fn flat_heightfield() -> Shape {
    Shape::Heightfield {
        rows: 2,
        cols: 2,
        heights: vec![0.0, 0.0, 0.0, 0.0],
        scale: [16.0, 1.0, 16.0],
    }
}

#[test]
fn un_champ_de_hauteurs_est_refuse_sur_un_corps_dynamique() {
    // INV-13 (R-970) : les formes concaves du monde n'existent pas sur du dynamique.
    let mut world = PhysicsWorld::new(config());
    let err = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            flat_heightfield(),
        )
        .expect_err("un champ de hauteurs dynamique est refusé");
    assert_eq!(err, BodyError::HeightfieldOnDynamicBody);
    // Refus avant toute insertion : le monde reste vide.
    assert_eq!(world.body_count(), 0);
}

#[test]
fn un_champ_de_hauteurs_dynamique_est_refuse_meme_enfoui_dans_un_compound() {
    // La garde INV-13 descend dans les compounds : une fille concave reste interdite.
    let mut world = PhysicsWorld::new(config());
    let err = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            Shape::Compound {
                parts: vec![CompoundPart {
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                    shape: flat_heightfield(),
                }],
            },
        )
        .expect_err("un compound à fille champ de hauteurs est refusé sur dynamique");
    assert_eq!(err, BodyError::HeightfieldOnDynamicBody);
    assert_eq!(world.body_count(), 0);
}

#[test]
fn un_champ_de_hauteurs_est_accepte_sur_un_corps_statique() {
    // Sur du décor statique, le champ de hauteurs est une forme valide (C-38, R-641).
    let mut world = PhysicsWorld::new(config());
    let body = world
        .add_body(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            flat_heightfield(),
        )
        .expect("un champ de hauteurs statique est accepté");
    assert_eq!(world.body_count(), 1);
    assert!(world.body_center_of_mass(body).is_some());
}

#[test]
fn un_champ_de_hauteurs_valide_ses_dimensions() {
    let mut world = PhysicsWorld::new(config());
    let attempt = |world: &mut PhysicsWorld, shape: Shape| {
        world.add_body(BodyKind::Static, Vec3::ZERO, Quat::IDENTITY, shape)
    };

    // Moins de 2 lignes : aucune cellule.
    assert_eq!(
        attempt(
            &mut world,
            Shape::Heightfield {
                rows: 1,
                cols: 2,
                heights: vec![0.0, 0.0],
                scale: [16.0, 1.0, 16.0],
            }
        ),
        Err(BodyError::HeightfieldTooSmall)
    );
    // Nombre de hauteurs incohérent.
    assert_eq!(
        attempt(
            &mut world,
            Shape::Heightfield {
                rows: 2,
                cols: 2,
                heights: vec![0.0, 0.0, 0.0],
                scale: [16.0, 1.0, 16.0],
            }
        ),
        Err(BodyError::HeightfieldSizeMismatch)
    );
    // Échelle x nulle.
    assert_eq!(
        attempt(
            &mut world,
            Shape::Heightfield {
                rows: 2,
                cols: 2,
                heights: vec![0.0, 0.0, 0.0, 0.0],
                scale: [0.0, 1.0, 16.0],
            }
        ),
        Err(BodyError::HeightfieldInvalidScale)
    );
    // Hauteur non finie.
    assert_eq!(
        attempt(
            &mut world,
            Shape::Heightfield {
                rows: 2,
                cols: 2,
                heights: vec![0.0, f32::NAN, 0.0, 0.0],
                scale: [16.0, 1.0, 16.0],
            }
        ),
        Err(BodyError::HeightfieldNonFiniteHeight)
    );
    // Aucun de ces refus n'a inséré de corps.
    assert_eq!(world.body_count(), 0);
}

// --- C-39 : requêtes spatiales (fiche 5.31) --------------------------------------------

/// Un sol statique 20×2×20 centré à l'origine, avancé un pas pour peupler le broad-phase.
fn world_with_ground() -> (PhysicsWorld, BodyId) {
    let mut world = PhysicsWorld::new(config());
    let ground = world
        .add_body(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [10.0, 1.0, 10.0],
            },
        )
        .expect("un sol est valide");
    // Une requête lit la géométrie laissée par le dernier pas : on avance une fois pour
    // que le collider entre dans le broad-phase.
    world.advance(1.0 / 60.0);
    (world, ground)
}

#[test]
fn t380_un_rayon_touche_le_sol() {
    let (world, ground) = world_with_ground();
    let hit = world
        .raycast(
            Vec3::new(0.0, 10.0, 0.0),
            Vec3::new(0.0, -1.0, 0.0),
            50.0,
            SpatialFilter::new(),
        )
        .expect("le rayon touche le sol");
    assert_eq!(hit.body, ground);
    // Sommet du sol à y=1 : distance 10 - 1 = 9.
    assert!(
        (hit.distance - 9.0).abs() < 1.0e-3,
        "distance {}",
        hit.distance
    );
    assert!(
        (hit.point.y - 1.0).abs() < 1.0e-3,
        "point.y {}",
        hit.point.y
    );
    assert!(
        hit.normal.y > 0.9,
        "normale vers le haut, obtenu {:?}",
        hit.normal
    );
}

#[test]
fn t380_un_rayon_dans_le_vide_ne_touche_rien() {
    let (world, _) = world_with_ground();
    assert!(
        world
            .raycast(
                Vec3::new(0.0, 10.0, 0.0),
                Vec3::new(0.0, 1.0, 0.0), // vers le haut, loin du sol
                50.0,
                SpatialFilter::new(),
            )
            .is_none(),
        "aucun corps au-dessus"
    );
}

#[test]
fn t383_le_filtre_exclut_un_corps() {
    let (world, ground) = world_with_ground();
    let hit = world.raycast(
        Vec3::new(0.0, 10.0, 0.0),
        Vec3::new(0.0, -1.0, 0.0),
        50.0,
        SpatialFilter::new().excluding(ground),
    );
    assert!(hit.is_none(), "le sol exclu n'est plus heurté");
}

#[test]
fn t382_overlap_trouve_le_sol() {
    let (world, ground) = world_with_ground();
    // Une petite boîte à l'origine recouvre le sol.
    let bodies = world.overlap(
        &Shape::Cuboid {
            half_extents: [0.5, 0.5, 0.5],
        },
        Vec3::new(0.0, 0.5, 0.0),
        Quat::IDENTITY,
        SpatialFilter::new(),
    );
    assert!(
        bodies.contains(&ground),
        "le sol est recouvert, obtenu {bodies:?}"
    );
    // Loin du sol : aucun recouvrement.
    let none = world.overlap(
        &Shape::Ball { radius: 0.5 },
        Vec3::new(0.0, 50.0, 0.0),
        Quat::IDENTITY,
        SpatialFilter::new(),
    );
    assert!(none.is_empty(), "rien à 50 blocs de haut, obtenu {none:?}");
}

#[test]
fn t381_un_sweep_touche_le_sol_devant() {
    let (world, ground) = world_with_ground();
    // Une bille lâchée de haut, balayée vers le bas, touche le sol.
    let hit = world
        .sweep(
            &Shape::Ball { radius: 0.5 },
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            Vec3::new(0.0, -1.0, 0.0),
            50.0,
            SpatialFilter::new(),
        )
        .expect("le balayage touche le sol");
    assert_eq!(hit.body, ground);
    // Contact quand le bas de la bille atteint y=1 : centre à y≈1.5, distance ≈ 8.5.
    assert!(
        (hit.time_of_impact - 8.5).abs() < 0.1,
        "toi {}",
        hit.time_of_impact
    );
}

#[test]
fn t384_une_requete_ne_mute_pas_le_monde() {
    // R-650 : les requêtes sont en lecture seule.
    let (world, _) = world_with_ground();
    let before = world.body_count();
    let _ = world.raycast(
        Vec3::new(0.0, 10.0, 0.0),
        Vec3::NEG_Y,
        50.0,
        SpatialFilter::new(),
    );
    let _ = world.overlap(
        &Shape::Ball { radius: 1.0 },
        Vec3::ZERO,
        Quat::IDENTITY,
        SpatialFilter::new(),
    );
    assert_eq!(world.body_count(), before, "aucun corps ajouté ni retiré");
}

/// R-650 : les requêtes sont parallélisables. Le monde se partage entre threads (`Sync`, ce que
/// la compilation de ce test vérifie), et des requêtes lancées en même temps rendent ce que
/// rendent les mêmes, l'une après l'autre.
#[test]
fn t384_des_requetes_simultanees_rendent_ce_que_rendent_les_memes_en_serie() {
    fn partageable<T: Sync>(_: &T) {}
    let (world, _) = world_with_ground();
    partageable(&world);
    let rayons: Vec<(Vec3, Vec3)> = (0..64)
        .map(|i| {
            let x = (i % 8) as f32 - 3.5;
            let z = (i / 8) as f32 - 3.5;
            (Vec3::new(x, 10.0, z), Vec3::new(0.1 * x, -1.0, 0.1 * z))
        })
        .collect();
    let lancer = |&(origine, direction): &(Vec3, Vec3)| {
        world.raycast(origine, direction, 50.0, SpatialFilter::new())
    };
    let en_serie: Vec<_> = rayons.iter().map(lancer).collect();
    assert!(
        en_serie.iter().all(Option::is_some),
        "chaque rayon touche le sol"
    );

    let en_parallele: Vec<_> = std::thread::scope(|threads| {
        let parts: Vec<_> = rayons
            .chunks(8)
            .map(|part| threads.spawn(move || part.iter().map(lancer).collect::<Vec<_>>()))
            .collect();
        parts
            .into_iter()
            .flat_map(|part| part.join().expect("aucun thread ne panique"))
            .collect()
    });
    assert_eq!(en_serie, en_parallele);
}

#[test]
fn t384_le_raycast_par_lot_rend_un_resultat_par_rayon() {
    let (world, ground) = world_with_ground();
    let rays = [
        (Vec3::new(0.0, 10.0, 0.0), Vec3::NEG_Y, 50.0), // touche
        (Vec3::new(0.0, 10.0, 0.0), Vec3::Y, 50.0),     // manque
    ];
    let results = world.raycast_batch(&rays, SpatialFilter::new());
    assert_eq!(results.len(), 2);
    assert_eq!(results[0].expect("touche").body, ground);
    assert!(results[1].is_none(), "le second rayon manque");
}

/// Une plaque statique de 4 × 0,2 × 4 à la hauteur `y`.
fn plaque(world: &mut PhysicsWorld, y: f32) -> BodyId {
    world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, y, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [2.0, 0.1, 2.0],
            },
        )
        .expect("une plaque est valide")
}

#[test]
fn t383_un_filtre_de_groupes_ne_voit_que_les_groupes_vises() {
    // Deux plaques sur le trajet d'un rayon, l'une dans le groupe 5, l'autre dans le groupe 6 :
    // un rayon qui ne vise que le groupe 6 traverse la première.
    let (mut world, _) = world_with_ground();
    let haute = plaque(&mut world, 6.0);
    let basse = plaque(&mut world, 4.0);
    let tous: Vec<u32> = (0..32).collect();
    world.set_collision_groups(haute, CollisionGroups::from_indices(&[5], &tous));
    world.set_collision_groups(basse, CollisionGroups::from_indices(&[6], &tous));
    world.advance(1.0 / 60.0);
    let vers_le_bas = |filtre| {
        world
            .raycast(Vec3::new(0.0, 10.0, 0.0), Vec3::NEG_Y, 50.0, filtre)
            .map(|hit| hit.body)
    };
    assert_eq!(vers_le_bas(SpatialFilter::new()), Some(haute));
    assert_eq!(
        vers_le_bas(SpatialFilter::new().with_groups(CollisionGroups::from_indices(&tous, &[6]))),
        Some(basse)
    );
}

#[test]
fn t383_le_mode_capteurs_choisit_les_solides_ou_les_capteurs() {
    let (mut world, ground) = world_with_ground();
    let capteur = plaque(&mut world, 6.0);
    world.set_sensor(capteur, true);
    world.advance(1.0 / 60.0);
    let vers_le_bas = |mode| {
        world
            .raycast(
                Vec3::new(0.0, 10.0, 0.0),
                Vec3::NEG_Y,
                50.0,
                SpatialFilter::new().with_sensors(mode),
            )
            .map(|hit| hit.body)
    };
    assert_eq!(vers_le_bas(SensorMode::SolidsOnly), Some(ground));
    assert_eq!(vers_le_bas(SensorMode::SensorsOnly), Some(capteur));
    assert_eq!(
        vers_le_bas(SensorMode::Both),
        Some(capteur),
        "le capteur est le plus proche"
    );
}

#[test]
fn t381_le_balayage_par_lot_rend_le_balayage_de_chaque_pose() {
    let (world, ground) = world_with_ground();
    let bille = Shape::Ball { radius: 0.5 };
    let poses = [
        (Vec3::new(0.0, 10.0, 0.0), Quat::IDENTITY, Vec3::NEG_Y, 50.0),
        (Vec3::new(0.0, 10.0, 0.0), Quat::IDENTITY, Vec3::Y, 50.0),
    ];
    let lot = world.sweep_batch(&bille, &poses, SpatialFilter::new());
    assert_eq!(lot.len(), poses.len());
    for (&(position, rotation, direction, portee), resultat) in poses.iter().zip(&lot) {
        let seul = world.sweep(
            &bille,
            position,
            rotation,
            direction,
            portee,
            SpatialFilter::new(),
        );
        assert_eq!(
            resultat.map(|hit| (hit.body, hit.time_of_impact)),
            seul.map(|hit| (hit.body, hit.time_of_impact))
        );
    }
    assert_eq!(lot[0].map(|hit| hit.body), Some(ground));
    assert!(lot[1].is_none(), "vers le haut, rien");
}

#[test]
fn t382_le_recouvrement_par_lot_rend_celui_de_chaque_pose() {
    let (world, ground) = world_with_ground();
    let boite = Shape::Cuboid {
        half_extents: [0.5, 0.5, 0.5],
    };
    let poses = [
        (Vec3::new(0.0, 0.5, 0.0), Quat::IDENTITY),
        (Vec3::new(0.0, 50.0, 0.0), Quat::IDENTITY),
    ];
    let lot = world.overlap_batch(&boite, &poses, SpatialFilter::new());
    assert_eq!(lot.len(), poses.len());
    for (&(position, rotation), resultat) in poses.iter().zip(&lot) {
        assert_eq!(
            resultat,
            &world.overlap(&boite, position, rotation, SpatialFilter::new())
        );
    }
    assert_eq!(lot[0], vec![ground]);
    assert!(lot[1].is_empty());
}

#[test]
fn t384_une_requete_lit_le_monde_du_dernier_pas() {
    // R-651 : une requête rend l'état du début du tick, celui que le dernier pas a laissé. Une
    // plaque ajoutée depuis n'y est pas encore ; elle y entre au pas suivant.
    let (mut world, ground) = world_with_ground();
    let nouvelle = plaque(&mut world, 6.0);
    let vers_le_bas = |world: &PhysicsWorld| {
        world
            .raycast(
                Vec3::new(0.0, 10.0, 0.0),
                Vec3::NEG_Y,
                50.0,
                SpatialFilter::new(),
            )
            .map(|hit| hit.body)
    };
    assert_eq!(vers_le_bas(&world), Some(ground), "le monde du dernier pas");
    world.advance(1.0 / 60.0);
    assert_eq!(vers_le_bas(&world), Some(nouvelle), "après le pas suivant");
}

// --- C-40 : ordonnanceur de simulation (fiche 5.32) ------------------------------------

#[test]
fn le_serveur_integre_et_mesure_l_etape() {
    // Mode serveur (défaut) : une bille tombe, et l'étape d'intégration est mesurée.
    let mut world = PhysicsWorld::new(config());
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    let before = world.pose(ball).unwrap().translation.y;
    let substeps = world.advance(1.0 / 60.0);
    assert!(substeps >= 1, "le serveur exécute au moins un sous-pas");
    assert!(
        world.pose(ball).unwrap().translation.y < before,
        "la bille tombe sous la gravité"
    );
    // R-661 : l'étape d'intégration a une métrique (non nulle après un sous-pas).
    assert!(
        world.stage_duration(Stage::Integration) > 0,
        "l'étape d'intégration est mesurée"
    );
}

#[test]
fn le_client_n_integre_pas_l_autoritaire() {
    // R-662 (INV-17) : en mode client, aucune intégration autoritaire — la bille ne bouge
    // pas et aucun sous-pas ne s'exécute.
    let mut world = PhysicsWorld::new(config());
    world.set_mode(SimMode::Client);
    assert_eq!(world.mode(), SimMode::Client);
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    let before = world.pose(ball).unwrap().translation.y;
    for _ in 0..10 {
        assert_eq!(world.advance(1.0 / 60.0), 0, "aucun sous-pas côté client");
    }
    assert_eq!(
        world.pose(ball).unwrap().translation.y,
        before,
        "la bille ne bouge pas sans intégration autoritaire"
    );
    assert_eq!(world.stage_duration(Stage::Integration), 0);
    assert!(
        world.executed_stages().is_empty(),
        "aucune étape autoritaire côté client"
    );
}

#[test]
fn t390_le_pas_d_un_monde_suit_l_ordre_de_r660() {
    // Un tick de 1/20 s se joue en plusieurs sous-pas : chacun intègre, lit ses joints (étape 5,
    // ADR-151 D5) puis récolte les contacts, et la suite entière respecte l'ordre normatif.
    let mut world = PhysicsWorld::new(config());
    world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    let substeps = world.advance(1.0 / 20.0);
    assert!(
        substeps >= 2,
        "plusieurs sous-pas dans un tick : {substeps}"
    );
    let attendu: Vec<Stage> = (0..substeps)
        .flat_map(|_| [Stage::Integration, Stage::Joints, Stage::Contacts])
        // Les étapes 7 et 8, une seule fois, après le dernier sous-pas (ADR-235, ADR-236).
        .chain([Stage::Impacts, Stage::Damage])
        .collect();
    assert_eq!(world.executed_stages(), attendu.as_slice());
    assert_eq!(check_order(world.executed_stages()), Ok(()));

    // Le tick suivant repart d'un journal vide.
    let substeps = world.advance(1.0 / 60.0);
    assert_eq!(world.executed_stages().len(), 3 * substeps as usize + 2);
}
// --- ADR-120 : emprise physique courante des corps rapportés ------------------

/// Écart toléré sur une emprise calculée en `f32`.
const EPS_EMPRISE: f32 = 1.0e-5;

/// Vérifie une emprise rapportée, composante par composante.
fn assert_emprise(bounds: &BodyBounds, min: [f32; 3], max: [f32; 3]) {
    for axis in 0..3 {
        assert!(
            (bounds.min[axis] - min[axis]).abs() < EPS_EMPRISE,
            "min[{axis}] = {}, attendu {} ({bounds:?})",
            bounds.min[axis],
            min[axis]
        );
        assert!(
            (bounds.max[axis] - max[axis]).abs() < EPS_EMPRISE,
            "max[{axis}] = {}, attendu {} ({bounds:?})",
            bounds.max[axis],
            max[axis]
        );
    }
}

/// Le cube de test d'AXION : une boîte de 1 bloc posée sur l'origine du corps
/// (bas-centre), comme le collider `auto_box` du contenu de test.
fn cube_bas_centre() -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.5, 0.5, 0.5],
        },
        density: 1.0,
        material: ContactMaterial::default(),
        translation: Vec3::new(0.0, 0.5, 0.0),
        rotation: Quat::IDENTITY,
    }
}

#[test]
fn adr120_etats_et_emprises_sont_apparies() {
    // Un même parcours produit les deux tableaux : même longueur, même ordre, et
    // l'emprise de rang i est celle du corps de rang i — ici des formes de
    // tailles distinctes, reconnaissables, statique compris (R-702, amendement
    // A260). Anonyme : ni état ni emprise.
    let mut world = PhysicsWorld::new(config());
    let sol = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -0.5, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [5.0, 0.5, 5.0],
            },
        )
        .unwrap();
    world.set_body_identity(sol, Handle::new(1, 1), 0);
    world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(9.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 3.0 },
        )
        .unwrap();
    let bille = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(bille, Handle::new(2, 1), 0);
    let caisse = world
        .add_body(
            BodyKind::Kinematic,
            Vec3::new(4.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [1.0, 2.0, 3.0],
            },
        )
        .unwrap();
    world.set_body_identity(caisse, Handle::new(3, 1), 0);

    let reports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
    assert_eq!(reports.states.len(), 3);
    assert_eq!(reports.bounds.len(), reports.states.len());
    for (state, bounds) in reports.states.iter().zip(&reports.bounds) {
        if state.handle == Handle::new(1, 1) {
            assert_emprise(bounds, [-5.0, -0.5, -5.0], [5.0, 0.5, 5.0]);
        } else if state.handle == Handle::new(2, 1) {
            assert_emprise(bounds, [-0.5; 3], [0.5; 3]);
        } else {
            assert_eq!(state.handle, Handle::new(3, 1));
            assert_emprise(bounds, [-1.0, -2.0, -3.0], [1.0, 2.0, 3.0]);
        }
    }
    assert_eq!(world.bounds_unavailable_count(), 0);
}

#[test]
fn adr120_l_emprise_suit_l_orientation_du_corps() {
    // Le cas observé en jeu : le cube posé sur son origine (bas-centre). Droit,
    // son emprise est [-0.5, 0.5] × [0, 1] × [-0.5, 0.5] ; tourné, elle englobe.
    let demi_diagonale = std::f32::consts::FRAC_1_SQRT_2;
    let cas = [
        // Droit.
        (Quat::IDENTITY, [-0.5, 0.0, -0.5], [0.5, 1.0, 0.5]),
        // 45° autour de Y : demi-largeur 0.5·√2 en x et z, hauteur inchangée.
        (
            Quat::from_rotation_y(std::f32::consts::FRAC_PI_4),
            [-demi_diagonale, 0.0, -demi_diagonale],
            [demi_diagonale, 1.0, demi_diagonale],
        ),
        // Basculé de 90° autour de X : le centre passe de (0, 0.5, 0) à
        // (0, 0, 0.5) ; l'origine est au milieu d'une face latérale.
        (
            Quat::from_rotation_x(std::f32::consts::FRAC_PI_2),
            [-0.5, -0.5, 0.0],
            [0.5, 0.5, 1.0],
        ),
    ];
    for (rotation, min, max) in cas {
        let mut world = PhysicsWorld::new(config());
        let cube = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(3.0, 7.0, -2.0),
                rotation,
                &[cube_bas_centre()],
            )
            .unwrap();
        world.set_body_identity(cube, Handle::new(1, 1), 0);
        let reports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
        assert_emprise(&reports.bounds[0], min, max);
    }
}

#[test]
fn adr120_l_emprise_est_l_union_des_colliders() {
    // Plusieurs colliders, dont une forme composée : l'emprise les couvre tous.
    let mut world = PhysicsWorld::new(config());
    let bille_deportee = BodyCollider {
        shape: Shape::Ball { radius: 0.25 },
        density: 1.0,
        material: ContactMaterial::default(),
        translation: Vec3::new(2.0, 0.0, 0.0),
        rotation: Quat::IDENTITY,
    };
    let compose = BodyCollider {
        shape: Shape::Compound {
            parts: vec![CompoundPart {
                translation: Vec3::new(0.0, 0.0, -3.0),
                rotation: Quat::IDENTITY,
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.5, 0.5],
                },
            }],
        },
        density: 1.0,
        material: ContactMaterial::default(),
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    };
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 10.0, 0.0),
            Quat::IDENTITY,
            &[cube_bas_centre(), bille_deportee, compose],
        )
        .unwrap();
    world.set_body_identity(corps, Handle::new(1, 1), 0);
    let reports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
    assert_emprise(&reports.bounds[0], [-0.5, -0.5, -3.5], [2.25, 1.0, 0.5]);
}

#[test]
fn adr120_l_emprise_suit_la_pose_restauree() {
    // R-181 : un corps hors du monde est ramené à l'origine par `set_position`,
    // qui ne resynchronise ses colliders qu'au pas suivant. Une emprise lue dans
    // le cache des colliders resterait à 2e7 blocs de la pose rapportée ; celle
    // d'ADR-120 part de la pose rapportée.
    let mut world = PhysicsWorld::new(config());
    let bille = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(2.0e7, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(bille, Handle::new(5, 1), 0);

    world.advance(1.0 / 60.0);

    assert_eq!(
        world.invalid_state_count(),
        1,
        "la pose a bien été restaurée"
    );
    let reports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
    assert!(reports.states[0].position[0].abs() < 1.0, "pose restaurée");
    assert_emprise(&reports.bounds[0], [-0.5; 3], [0.5; 3]);
}

#[test]
fn adr120_l_emprise_ne_perd_rien_loin_de_l_origine() {
    // L'emprise est calculée sous la seule rotation du corps : loin de l'origine
    // de simulation, elle garde la précision d'un corps à l'origine. Une
    // soustraction « emprise absolue − translation » y perdrait de l'ordre d'un
    // ulp de 3e4 (environ 2e-3), bien au-delà de la tolérance.
    let angle = std::f32::consts::FRAC_PI_6;
    let mut world = PhysicsWorld::new(config());
    let caisse = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(30_000.3, 5.0, -30_000.7),
            Quat::from_rotation_z(angle),
            Shape::Cuboid {
                half_extents: [0.5, 0.5, 0.5],
            },
        )
        .unwrap();
    world.set_body_identity(caisse, Handle::new(1, 1), 0);
    let reports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
    // Demi-étendue d'une boîte tournée de 30° autour de z : 0.5·(cos 30° + sin 30°).
    let demi = 0.5 * (angle.cos() + angle.sin());
    assert_emprise(&reports.bounds[0], [-demi, -demi, -0.5], [demi, demi, 0.5]);
}

#[test]
fn adr120_une_emprise_incalculable_est_nulle_et_comptee() {
    // Un corps sans collider n'a pas d'emprise : il est rapporté avec la boîte
    // nulle, jamais une valeur inventée, et l'événement est compté.
    let mut world = PhysicsWorld::new(config());
    let vide = world
        .add_assembly(
            BodyKind::Kinematic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            &[],
        )
        .unwrap();
    world.set_body_identity(vide, Handle::new(1, 1), 0);
    let reports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
    assert_eq!(reports.bounds, vec![BodyBounds::EMPTY]);
    assert_eq!(world.bounds_unavailable_count(), 1);
}

// --- ADR-158 D2 : le rayon contre les seuls corps d'une assembly --------------------------

/// Une portière : un corps statique à deux colliders, le premier à x = 0, le second à x = 3 ; puis
/// un mur, autre corps, entre l'œil et la portière.
fn portiere() -> (PhysicsWorld, BodyId, BodyId) {
    let mut world = PhysicsWorld::new(config());
    let portiere = world
        .add_assembly(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[cube_de_densite_1000(0.0), cube_de_densite_1000(3.0)],
        )
        .expect("une portière est valide");
    let mur = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, 0.0, -2.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [10.0, 10.0, 0.1],
            },
        )
        .expect("un mur est valide");
    world.advance(1.0 / 60.0);
    (world, portiere, mur)
}

#[test]
fn adr158_le_rayon_rend_le_corps_et_le_collider_touches() {
    let (world, portiere, _) = portiere();
    let hit = world
        .raycast_bodies(
            &[portiere],
            Vec3::new(3.0, 0.0, -5.0),
            Vec3::new(0.0, 0.0, 1.0),
            10.0,
        )
        .expect("le second collider est devant le rayon");
    assert_eq!((hit.body, hit.collider), (0, 1));
    assert!((hit.distance - 4.5).abs() < 1.0e-3, "{}", hit.distance);
    assert!((hit.point.z + 0.5).abs() < 1.0e-3, "{:?}", hit.point);
    assert!(hit.normal.z < -0.9, "{:?}", hit.normal);

    let premier = world
        .raycast_bodies(
            &[portiere],
            Vec3::new(0.0, 0.0, -5.0),
            Vec3::new(0.0, 0.0, 1.0),
            10.0,
        )
        .expect("le premier collider");
    assert_eq!((premier.body, premier.collider), (0, 0));
}

#[test]
fn adr158_le_rayon_ignore_les_autres_corps_et_prend_le_plus_proche() {
    let (world, portiere, mur) = portiere();
    // Le mur est devant : seul `raycast` le voit, `raycast_bodies` vise la portière derrière lui.
    let mur_touche = world
        .raycast(
            Vec3::new(0.0, 0.0, -5.0),
            Vec3::new(0.0, 0.0, 1.0),
            10.0,
            SpatialFilter::new(),
        )
        .expect("le mur");
    assert_eq!(mur_touche.body, mur);
    let hit = world
        .raycast_bodies(
            &[portiere],
            Vec3::new(0.0, 0.0, -5.0),
            Vec3::new(0.0, 0.0, 1.0),
            10.0,
        )
        .expect("la portière derrière le mur");
    assert_eq!(hit.collider, 0);

    // Le long de l'axe x, le rayon traverse les deux colliders : le plus proche l'emporte, dans les
    // deux sens.
    let vers_x = world
        .raycast_bodies(
            &[portiere],
            Vec3::new(-5.0, 0.0, 0.0),
            Vec3::new(1.0, 0.0, 0.0),
            20.0,
        )
        .expect("touché");
    assert_eq!(vers_x.collider, 0);
    let vers_moins_x = world
        .raycast_bodies(
            &[portiere],
            Vec3::new(8.0, 0.0, 0.0),
            Vec3::new(-1.0, 0.0, 0.0),
            20.0,
        )
        .expect("touché");
    assert_eq!(vers_moins_x.collider, 1);

    // Deux corps : le rang rendu est celui dans la liste donnée.
    let deux = world
        .raycast_bodies(
            &[mur, portiere],
            Vec3::new(3.0, 0.0, 5.0),
            Vec3::new(0.0, 0.0, -1.0),
            10.0,
        )
        .expect("la portière, devant le mur de ce côté");
    assert_eq!((deux.body, deux.collider), (1, 1));
}

#[test]
fn adr158_le_rayon_ne_touche_rien_hors_de_portee_ni_un_capteur_ni_un_rayon_invalide() {
    let (mut world, portiere, _) = portiere();
    let devant = |world: &PhysicsWorld, max: f32| {
        world.raycast_bodies(
            &[portiere],
            Vec3::new(0.0, 0.0, -5.0),
            Vec3::new(0.0, 0.0, 1.0),
            max,
        )
    };
    assert!(devant(&world, 4.0).is_none(), "hors de portée");
    assert!(devant(&world, 0.0).is_none(), "portée nulle");
    assert!(devant(&world, f32::NAN).is_none(), "portée non finie");
    assert!(world
        .raycast_bodies(&[portiere], Vec3::ZERO, Vec3::ZERO, 10.0)
        .is_none());
    assert!(world
        .raycast_bodies(
            &[portiere],
            Vec3::new(f32::NAN, 0.0, 0.0),
            Vec3::new(0.0, 0.0, 1.0),
            10.0
        )
        .is_none());
    assert!(world
        .raycast_bodies(&[], Vec3::new(0.0, 0.0, -5.0), Vec3::Z, 10.0)
        .is_none());
    world.set_sensor(portiere, true);
    assert!(devant(&world, 10.0).is_none(), "un capteur ne se vise pas");
}

#[test]
fn adr158_a_distance_egale_le_premier_collider_l_emporte() {
    let mut world = PhysicsWorld::new(config());
    // Deux colliders confondus : le rayon les touche à la même distance.
    let doublon = world
        .add_assembly(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[cube_de_densite_1000(0.0), cube_de_densite_1000(0.0)],
        )
        .expect("deux cubes confondus sont valides");
    world.advance(1.0 / 60.0);
    let hit = world
        .raycast_bodies(
            &[doublon],
            Vec3::new(0.0, 0.0, -5.0),
            Vec3::new(0.0, 0.0, 1.0),
            10.0,
        )
        .expect("touché");
    assert_eq!(hit.collider, 0, "l'ordre des colliders départage");
}

// --- ADR-158 D5 : une boîte libre, vue des colliders des assemblies ------------------------

#[test]
fn adr158_une_boite_ne_compte_que_les_colliders_solides_des_assemblies() {
    let mut world = PhysicsWorld::new(config());
    let voiture = world
        .add_assembly(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[cube_de_densite_1000(0.0)],
        )
        .expect("une boîte est valide");
    world.set_body_identity(voiture, Handle::new(4, 1), 0);
    // Le terrain et les entités vanilla sont des corps sans assembly.
    world
        .add_body(
            BodyKind::Static,
            Vec3::new(5.0, 0.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [0.5; 3],
            },
        )
        .expect("un sol est valide");
    world.advance(1.0 / 60.0);

    assert!(world.box_touches_assembly(Vec3::ZERO, [0.2; 3]), "dedans");
    assert!(
        world.box_touches_assembly(Vec3::new(0.6, 0.0, 0.0), [0.2; 3]),
        "à cheval sur son flanc"
    );
    assert!(
        !world.box_touches_assembly(Vec3::new(1.0, 0.0, 0.0), [0.2; 3]),
        "à côté"
    );
    assert!(
        !world.box_touches_assembly(Vec3::new(5.0, 0.0, 0.0), [0.2; 3]),
        "un corps sans assembly : c'est Minecraft qui juge le terrain"
    );
    assert!(
        !world.box_touches_assembly(Vec3::ZERO, [-1.0; 3]),
        "une boîte invalide ne touche rien"
    );

    world.set_sensor(voiture, true);
    assert!(
        !world.box_touches_assembly(Vec3::ZERO, [0.2; 3]),
        "un capteur n'occupe pas la place"
    );
}

#[test]
fn adr174_un_capteur_declare_dit_son_rang_et_ignore_sa_propre_assembly() {
    // ADR-174 D5 : un capteur posé sur un corps, à un repère ; ce qui y entre et en sort donne SENSOR_ENTER
    // puis SENSOR_EXIT, le capteur en `a` et son rang dans `data`. Un corps de sa propre assembly n'y compte pas.
    let mut world = PhysicsWorld::new(config());
    let socle = world
        .add_body(
            BodyKind::Static,
            Vec3::new(0.0, -10.0, 0.0),
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [0.5, 0.5, 0.5],
            },
        )
        .expect("un socle est valide");
    world.set_body_identity(socle, Handle::new(9, 1), 0);
    assert!(world.set_declared_sensor(
        Handle::new(9, 1),
        socle,
        3,
        (Vec3::new(0.0, 10.0, 0.0), Quat::IDENTITY),
        ax_model::dm::commands::sensor_shape::BOX,
        [4.0, 1.0, 4.0],
    ));
    assert!(
        !world.set_declared_sensor(
            Handle::new(9, 1),
            socle,
            4,
            (Vec3::ZERO, Quat::IDENTITY),
            ax_model::dm::commands::sensor_shape::BOX,
            [0.0, 1.0, 1.0],
        ),
        "une taille nulle est refusée"
    );
    let bille = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.3 },
        )
        .expect("une bille est valide");
    world.set_body_identity(bille, Handle::new(4, 1), 0);
    let soeur = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(1.0, 5.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.3 },
        )
        .expect("une bille est valide");
    world.set_body_identity(soeur, Handle::new(9, 1), 7);

    let mut vus = Vec::new();
    for _ in 0..180 {
        world.advance(1.0 / 60.0);
        for event in world.drain_events() {
            if event.kind == event_kind::SENSOR_ENTER || event.kind == event_kind::SENSOR_EXIT {
                vus.push(event);
            }
        }
    }
    assert_eq!(
        vus.iter().map(|e| e.kind).collect::<Vec<_>>(),
        vec![event_kind::SENSOR_ENTER, event_kind::SENSOR_EXIT],
        "la bille entre puis sort ; la sœur de l'assembly ne compte pas"
    );
    for event in &vus {
        assert_eq!(event.assembly_a, Handle::new(9, 1), "le capteur en a");
        assert_eq!(event.assembly_b, Handle::new(4, 1), "la bille en b");
        assert_ne!(event.data & event_data::SENSOR_DECLARED, 0);
        assert_eq!(
            event.data >> event_data::SENSOR_INDEX_SHIFT,
            3,
            "le rang du capteur"
        );
    }
    assert!(
        world.pose(bille).unwrap().translation.y < -1.0,
        "le capteur ne l'arrête pas"
    );
}

#[test]
fn adr174_un_corps_retire_dans_un_capteur_en_sort_avec_son_identite() {
    // ADR-174 D5 : une assembly retirée pendant qu'elle est dans un capteur en sort au pas qui suit, et la sortie
    // dit encore qui c'était — sans quoi le compte du capteur resterait faux.
    let mut world = PhysicsWorld::new(config());
    let socle = world
        .add_body(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            Shape::Cuboid {
                half_extents: [0.5, 0.5, 0.5],
            },
        )
        .expect("un socle est valide");
    world.set_body_identity(socle, Handle::new(9, 1), 0);
    assert!(world.set_declared_sensor(
        Handle::new(9, 1),
        socle,
        0,
        (Vec3::new(0.0, 3.0, 0.0), Quat::IDENTITY),
        ax_model::dm::commands::sensor_shape::SPHERE,
        [2.0, 0.0, 0.0],
    ));
    let bille = world
        .add_body(
            BodyKind::Kinematic,
            Vec3::new(0.0, 3.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.3 },
        )
        .expect("une bille est valide");
    world.set_body_identity(bille, Handle::new(4, 2), 0);
    let mut kinds = Vec::new();
    for tick in 0..6 {
        if tick == 3 {
            assert!(world.remove_body(bille));
        }
        world.advance(1.0 / 60.0);
        for event in world.drain_events() {
            if event.kind == event_kind::SENSOR_ENTER || event.kind == event_kind::SENSOR_EXIT {
                assert_eq!(
                    event.assembly_b,
                    Handle::new(4, 2),
                    "qui entre ou sort : {event:?}"
                );
                kinds.push(event.kind);
            }
        }
    }
    assert_eq!(
        kinds,
        vec![event_kind::SENSOR_ENTER, event_kind::SENSOR_EXIT]
    );
}

// --- ADR-207, tranche 1 : le rebasage de l'origine flottante (preuve c) ---------------------------------------

#[test]
fn adr207_fm22_juge_encore_l_empilement_quand_l_origine_se_rebase_en_pleine_fenetre() {
    // La fenêtre FM-22 garde le départ et la dernière position de chaque corps, en local : un rebasage au milieu de la
    // fenêtre les translate avec le reste. Oubliés, le corps aurait « parcouru » l'écart des deux origines et ne serait
    // plus jugé agité sur place : aucun palier.
    let mut world = PhysicsWorld::new(config());
    sol_statique(&mut world);
    let dessous = bloc(&mut world, 0.5);
    let dessus = bloc(&mut world, 1.5);
    world.set_body_identity(dessus, Handle::new(4, 1), 0);
    let mut signaux = Vec::new();
    for pas in 0..60 {
        if pas == 30 {
            world
                .rebase(DVec3::new(2048.0, 64.0, -1024.0))
                .expect("rebasage");
        }
        secoue(&mut world, dessus, pas);
        signaux.extend(events_of(&mut world, event_kind::CLAMPED));
    }
    assert_eq!(signaux.len(), 1, "{signaux:?}");
    assert_eq!(
        (signaux[0].assembly_a, signaux[0].data),
        (Handle::new(4, 1), event_data::CLAMPED_STACKING)
    );
    assert_eq!(world.damping(dessous), Some((5.0, 5.0)));
}

#[test]
fn adr207_r181_restaure_la_derniere_pose_valide_au_meme_point_du_monde_apres_un_rebasage() {
    // La dernière pose valide de chaque corps (R-181) est en local : un rebasage la translate. Elle sert à un corps
    // fini mais hors du monde (un état non fini, lui, passe par la quarantaine de `rapier`, qui le ramène seule).
    // Oubliée, le corps reviendrait à l'ancienne coordonnée locale, à l'écart des deux origines de sa place.
    let mut world = PhysicsWorld::new(config());
    world.set_gravity(Vec3::ZERO);
    let ball = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(3.0, 5.0, -2.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_body_identity(ball, Handle::new(3, 1), 0);
    world.advance(1.0 / 60.0);
    let avant = world.body_states(&world.origin())[0].position;

    world
        .rebase(DVec3::new(-1024.0, 2048.0, 1024.0))
        .expect("rebasage");
    // Un appelant fautif l'envoie hors du monde (au-delà de 10⁷ blocs de l'origine).
    world.restore_saved_body(
        ball,
        Vec3::new(2.0e7, 5.0, 0.0),
        Quat::IDENTITY,
        Vec3::ZERO,
        Vec3::ZERO,
    );
    world.advance(1.0 / 60.0);

    assert_eq!(
        world.invalid_state_count(),
        1,
        "un état hors du monde restauré"
    );
    let apres = world.body_states(&world.origin())[0].position;
    for axe in 0..3 {
        assert!(
            (apres[axe] - avant[axe]).abs() < 1.2e-4,
            "revenu à sa dernière pose valide du monde : {avant:?} → {apres:?}"
        );
    }
}

/// ADR-214 D1 : la vitesse en x, après un pas, d'une boule sans gravité au repos dans un vent de +x, à l'altitude `y`,
/// sous l'air `air`. Partie du repos, elle est proportionnelle à la traînée de ce pas, donc à la densité de l'air.
fn pousse_du_vent(air: Option<AirEnvironment>, y: f32) -> f32 {
    let mut world = PhysicsWorld::new(config());
    world.set_air(air);
    let voile = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, y, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_gravity_scale(voile, 0.0);
    world.set_drag(voile, 1.0, 1.0);
    world.set_wind(Vec3::new(5.0, 0.0, 0.0));
    world.advance(1.0 / 60.0);
    world.velocity(voile).unwrap().x
}

#[test]
fn adr214_la_trainee_lit_la_densite_de_l_air_a_son_altitude() {
    let air = |densite: f32| AirEnvironment {
        density: densite,
        reference_y: 0.0,
        scale_height: 100.0,
        temperature: 288.15,
    };
    // Sans air déclaré : l'air standard, au bit près de l'air déclaré à 1,225 au niveau de référence.
    let standard = pousse_du_vent(None, 0.0);
    assert!(standard > 0.0);
    assert_eq!(
        standard.to_bits(),
        pousse_du_vent(Some(air(1.225)), 0.0).to_bits()
    );
    // Un air deux fois plus dense pousse deux fois plus ; le vide ne pousse pas.
    let dense = pousse_du_vent(Some(air(2.45)), 0.0);
    assert!(
        (dense / standard - 2.0).abs() < 1.0e-3,
        "{dense} contre {standard}"
    );
    assert_eq!(pousse_du_vent(Some(air(0.0)), 0.0), 0.0);
    // Une hauteur d'échelle plus haut, l'air pèse e⁻¹ de celui du niveau de référence.
    let haut = pousse_du_vent(Some(air(1.225)), 100.0);
    assert!(
        (haut / standard - (-1.0_f32).exp()).abs() < 1.0e-3,
        "poussée en altitude {haut}, au sol {standard}"
    );
    // Sans air déclaré, l'altitude n'y fait rien.
    assert_eq!(pousse_du_vent(None, 100.0).to_bits(), standard.to_bits());
}

#[test]
fn adr214_la_portance_lit_la_densite_de_l_air_au_point_de_la_surface() {
    // Un pas depuis le repos : la vitesse prise est proportionnelle à la portance de ce pas.
    let monte = |air: Option<AirEnvironment>| {
        let mut world = PhysicsWorld::new(config());
        world.set_air(air);
        let wing = aile(&mut world, Vec3::Y);
        world.advance(1.0 / 60.0);
        world.velocity(wing).unwrap().y
    };
    let standard = monte(None);
    // L'aile est à y = 5 : au niveau de référence, la densité déclarée exactement.
    let mince = monte(Some(AirEnvironment {
        density: 0.6125,
        reference_y: 5.0,
        scale_height: 8500.0,
        temperature: 288.15,
    }));
    assert!(standard > 0.0);
    assert!(
        (mince / standard - 0.5).abs() < 1.0e-3,
        "un air deux fois moins dense porte deux fois moins ({mince} contre {standard})"
    );
}

/// ADR-214 D2 : la vitesse en x d'une boule sans gravité, au repos, après `pas` pas, dans un vent nul sous des rafales,
/// l'horloge recalée sur `tick`.
fn pousse_des_rafales(tick: u64, pas: u32, seed: u32) -> [u32; 3] {
    let mut world = PhysicsWorld::new(config());
    world.set_gusts(Some(Gusts {
        amplitude: 8.0,
        length: 16.0,
        period: 2.0,
        vertical: 0.5,
        seed,
    }));
    world.set_env_clock(tick);
    let voile = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(3.0, 70.0, -2.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.set_gravity_scale(voile, 0.0);
    world.set_drag(voile, 1.0, 1.0);
    for _ in 0..pas {
        world.advance(1.0 / 60.0);
    }
    world.velocity(voile).unwrap().to_array().map(f32::to_bits)
}

#[test]
fn adr214_les_rafales_poussent_et_se_rejouent_au_meme_tick() {
    let vitesse = |bits: [u32; 3]| Vec3::from_array(bits.map(f32::from_bits));
    let a = pousse_des_rafales(1_000, 30, 7);
    assert!(
        vitesse(a).length() > 0.0,
        "un vent nul, mais des rafales : le corps bouge"
    );
    assert_eq!(a, pousse_des_rafales(1_000, 30, 7), "même tick, mêmes bits");
    assert_ne!(
        a,
        pousse_des_rafales(1_400, 30, 7),
        "un autre instant, une autre rafale"
    );
    assert_ne!(
        a,
        pousse_des_rafales(1_000, 30, 8),
        "une autre graine, une autre rafale"
    );
    // Sans rafales, rien ne bouge : le monde d'avant, au bit près.
    let mut calme = PhysicsWorld::new(config());
    let voile = calme
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(3.0, 70.0, -2.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    calme.set_gravity_scale(voile, 0.0);
    calme.set_drag(voile, 1.0, 1.0);
    calme.set_env_clock(1_000);
    calme.advance(1.0 / 60.0);
    assert_eq!(calme.velocity(voile).unwrap(), Vec3::ZERO);
    // L'horloge avance d'un sous-pas à chaque sous-pas.
    let mut horloge = PhysicsWorld::new(config());
    horloge.set_env_clock(20);
    horloge.advance(1.0 / 60.0);
    assert!((horloge.gust_time() - (1.0 + 1.0 / 60.0)).abs() < 1e-9);
}

/// ADR-214 D3, ADR-220 D1 : une boîte autour du point (0, 70, 0), de fondu nul, qui remplace la gravité et ajoute un vent.
fn zone_lunaire(vent: Vec3) -> EnvironmentZone {
    EnvironmentZone {
        shape: ZoneShape::Box {
            min: DVec3::new(-10.0, 60.0, -10.0),
            max: DVec3::new(10.0, 80.0, 10.0),
        },
        fade: 0.0,
        wind: Some((vent, ZoneOp::Add)),
        gravity: Some((Vec3::new(0.0, -1.62, 0.0), ZoneOp::Replace)),
        air_density: None,
        air_temperature: None,
        grip: None,
        gusts: None,
    }
}

#[test]
fn adr214_une_zone_change_la_gravite_et_le_vent_de_ce_qui_la_traverse() {
    let chute = |zones: Vec<EnvironmentZone>, x: f32| {
        let mut world = PhysicsWorld::new(config());
        world.set_zones(zones);
        let bille = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(x, 70.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        world.set_drag(bille, 1.0, 1.0);
        for _ in 0..20 {
            world.advance(1.0 / 60.0);
        }
        world.velocity(bille).unwrap()
    };
    let libre = chute(vec![], 0.0);
    let lune = chute(vec![zone_lunaire(Vec3::new(5.0, 0.0, 0.0))], 0.0);
    // La gravité de la zone (1,62) plutôt que celle du monde (9,81), et le vent de la zone qui pousse.
    assert!(
        lune.y < 0.0 && lune.y > libre.y * 0.3,
        "chute lunaire {lune}, libre {libre}"
    );
    assert!(lune.x > 0.0, "le vent de la zone pousse : {lune}");
    // Hors de la zone, le monde d'avant, au bit près.
    let dehors = chute(vec![zone_lunaire(Vec3::new(5.0, 0.0, 0.0))], 100.0);
    assert_eq!(
        dehors.to_array().map(f32::to_bits),
        chute(vec![], 100.0).to_array().map(f32::to_bits)
    );
    // Retirée, sa force tombe au sous-pas suivant.
    let mut world = PhysicsWorld::new(config());
    world.set_zones(vec![zone_lunaire(Vec3::ZERO)]);
    let bille = world
        .add_body(
            BodyKind::Dynamic,
            Vec3::new(0.0, 70.0, 0.0),
            Quat::IDENTITY,
            Shape::Ball { radius: 0.5 },
        )
        .unwrap();
    world.advance(1.0 / 60.0);
    world.set_zones(vec![]);
    let avant = world.velocity(bille).unwrap().y;
    world.advance(1.0 / 60.0);
    let apres = world.velocity(bille).unwrap().y;
    assert!(
        ((apres - avant) - (-9.81 / 60.0)).abs() < 1e-3,
        "la gravité du monde revient : {}",
        apres - avant
    );
}

/// Le coût du rapport des corps statiques (R-702, amendement A260), mesuré et imprimé : mille corps statiques identifiés
/// d'une boîte, contre mille anonymes, que le rapport saute. `cargo test --release -p ax-physics --test world r702_cout
/// -- --nocapture`. Rien n'est jugé sur le temps : il dépend de la machine.
#[test]
fn r702_cout_du_rapport_des_statiques_mesure() {
    let mesurer = |identifies: bool| -> (f64, usize) {
        let mut world = PhysicsWorld::new(config());
        for i in 0..1000u32 {
            let body = world
                .add_body(
                    BodyKind::Static,
                    Vec3::new((i % 40) as f32 * 3.0, 0.0, (i / 40) as f32 * 3.0),
                    Quat::IDENTITY,
                    Shape::Cuboid {
                        half_extents: [0.5; 3],
                    },
                )
                .unwrap();
            if identifies {
                world.set_body_identity(body, Handle::new(i + 1, 1), 0);
            }
        }
        let origin = FloatingOrigin::new(DVec3::ZERO);
        let mut durees = Vec::new();
        let mut rapportes = 0;
        for _ in 0..500 {
            let debut = std::time::Instant::now();
            rapportes = world.body_reports(&origin).states.len();
            durees.push(debut.elapsed().as_secs_f64() * 1e6);
        }
        durees.sort_by(f64::total_cmp);
        (durees[250], rapportes)
    };
    let (sautes, aucun) = mesurer(false);
    let (dits, mille) = mesurer(true);
    println!("R-702, mille corps statiques : sautés {sautes:.1} µs, rapportés {dits:.1} µs par tick (médianes de 500)");
    assert_eq!((aucun, mille), (0, 1000));
}
