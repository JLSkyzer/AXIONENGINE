//! C-45 côté monde (ADR-238 D3, D4) : la forme d'un collider change sans impulsion, sans réveil et sans perte de masse.

use ax_math::{Mat3, Quat, Vec3};
use ax_physics::{
    BodyCollider, BodyDesc, BodyError, BodyId, BodyKind, BodyLoad, CompoundPart, ContactMaterial,
    PhysicsConfig, PhysicsWorld, RefitShape, Shape, SpatialFilter,
};

const DT: f32 = 1.0 / 60.0;
const MASS_THRESHOLD: f32 = 0.05;

fn slab(half: [f32; 3]) -> Shape {
    Shape::Cuboid { half_extents: half }
}

fn collider(shape: Shape, at: Vec3) -> BodyCollider {
    BodyCollider {
        shape,
        density: 100.0,
        material: ContactMaterial::default(),
        translation: at,
        rotation: Quat::IDENTITY,
    }
}

fn world() -> PhysicsWorld {
    PhysicsWorld::new(PhysicsConfig::new(DT, 4).expect("configuration"))
}

fn add(world: &mut PhysicsWorld, kind: BodyKind, y: f32, colliders: &[BodyCollider]) -> BodyId {
    world
        .add_assembly(kind, Vec3::new(0.0, y, 0.0), Quat::IDENTITY, colliders)
        .expect("corps valide")
}

fn steps(world: &mut PhysicsWorld, count: usize) {
    for _ in 0..count {
        world.advance(DT);
    }
}

fn block(low: [f32; 3], high: [f32; 3]) -> Vec<Vec3> {
    (0..8)
        .map(|c: usize| {
            Vec3::from_array(std::array::from_fn(|a| {
                if c >> a & 1 == 0 {
                    low[a]
                } else {
                    high[a]
                }
            }))
        })
        .collect()
}

/// Une dalle de 2 × 0,4 × 2 creusée en son milieu jusqu'à `depth` sous son dessus : quatre bords, un fond.
fn dug(depth: f32) -> RefitShape {
    let floor = 0.2 - depth;
    RefitShape::carved(
        &[
            block([-1.0, -0.2, -1.0], [-0.6, 0.2, 1.0]),
            block([0.6, -0.2, -1.0], [1.0, 0.2, 1.0]),
            block([-0.6, -0.2, -1.0], [0.6, 0.2, -0.6]),
            block([-0.6, -0.2, 0.6], [0.6, 0.2, 1.0]),
            block([-0.6, -0.2, -0.6], [0.6, floor, 0.6]),
        ],
        &[],
    )
    .expect("dalle creusée")
}

/// Le sol, une dalle dynamique dessus, une caisse étroite sur la dalle ; tout dort.
fn asleep() -> (PhysicsWorld, [BodyId; 2]) {
    let mut world = world();
    add(
        &mut world,
        BodyKind::Static,
        -0.5,
        &[collider(slab([10.0, 0.5, 10.0]), Vec3::ZERO)],
    );
    let base = add(
        &mut world,
        BodyKind::Dynamic,
        0.2,
        &[collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO)],
    );
    let top = add(
        &mut world,
        BodyKind::Dynamic,
        0.7,
        &[collider(slab([0.3, 0.3, 0.3]), Vec3::ZERO)],
    );
    for _ in 0..600 {
        steps(&mut world, 1);
        if world.is_sleeping(base) == Some(true) && world.is_sleeping(top) == Some(true) {
            return (world, [base, top]);
        }
    }
    panic!("la pile ne s'endort pas");
}

/// T-858 — un refit n'éveille ni le corps ni ce qu'il touche, et ne change aucune vitesse.
#[test]
fn t858_un_refit_ne_reveille_ni_n_accelere_personne() {
    let (mut world, stack) = asleep();
    let before = stack.map(|id| world.pose(id));
    assert!(world.refit_collider(stack[0], 0, &dug(0.1), false, MASS_THRESHOLD));
    steps(&mut world, 30);
    for (id, pose) in stack.iter().zip(before) {
        assert_eq!(world.is_sleeping(*id), Some(true));
        assert_eq!(world.pose(*id), pose, "personne ne bouge");
        assert_eq!(world.velocity(*id), Some(Vec3::ZERO));
    }
    // La forme de repos revient sans plus de bruit.
    let rest = RefitShape::rest(&slab([1.0, 0.2, 1.0])).expect("dalle");
    assert!(world.refit_collider(stack[0], 0, &rest, true, MASS_THRESHOLD));
    steps(&mut world, 5);
    assert!(stack.iter().all(|id| world.is_sleeping(*id) == Some(true)));

    // Chargée, la dalle recompose sa masse : elle ne se réveille pas davantage.
    world.scale_body_mass(stack[0], 2.0);
    world.scale_body_mass(stack[0], 1.0);
    for _ in 0..600 {
        steps(&mut world, 1);
        if stack.iter().all(|id| world.is_sleeping(*id) == Some(true)) {
            break;
        }
    }
    assert!(stack.iter().all(|id| world.is_sleeping(*id) == Some(true)));
    assert!(world.refit_collider(stack[0], 0, &dug(0.1), false, MASS_THRESHOLD));
    assert!(stack.iter().all(|id| world.is_sleeping(*id) == Some(true)));
    steps(&mut world, 5);
    assert!(stack.iter().all(|id| world.is_sleeping(*id) == Some(true)));

    // En vol, la vitesse et la rotation passent le refit au bit près.
    let flying = add(
        &mut world,
        BodyKind::Dynamic,
        50.0,
        &[collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO)],
    );
    steps(&mut world, 20);
    let (linear, angular) = (world.velocity(flying), world.angular_velocity(flying));
    assert!(linear.expect("vitesse").y < -1.0);
    assert!(world.refit_collider(flying, 0, &dug(0.3), false, MASS_THRESHOLD));
    assert_eq!(world.velocity(flying), linear);
    assert_eq!(world.angular_velocity(flying), angular);
    assert_eq!(world.is_sleeping(flying), Some(false));
}

/// T-1405 — un corps éveillé suit la forme : ce qui reposait sur la tôle descend dans le creux, et les requêtes le voient
/// avant tout pas (R-652).
#[test]
fn t1405_un_corps_eveille_tombe_dans_le_creux() {
    for kind in [BodyKind::Static, BodyKind::Kinematic] {
        let mut world = world();
        let plate = add(
            &mut world,
            kind,
            0.0,
            &[collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO)],
        );
        let ball = add(
            &mut world,
            BodyKind::Dynamic,
            0.31,
            &[collider(Shape::Ball { radius: 0.1 }, Vec3::ZERO)],
        );
        // Une bille qui ne dort jamais : elle n'attend pas qu'on la réveille.
        world.apply_body_desc(
            ball,
            &BodyDesc {
                can_sleep: 0,
                ..BodyDesc::undeclared(2)
            },
        );
        steps(&mut world, 60);
        assert!((world.pose(ball).expect("bille").translation.y - 0.3).abs() < 0.01);

        let down = |world: &PhysicsWorld| {
            world
                .raycast_bodies(&[plate], Vec3::new(0.0, 5.0, 0.0), Vec3::NEG_Y, 10.0)
                .expect("la dalle est touchée")
                .distance
        };
        assert!((down(&world) - 4.8).abs() < 1.0e-4);
        assert!(world.refit_collider(plate, 0, &dug(0.3), false, MASS_THRESHOLD));
        assert!((down(&world) - 5.1).abs() < 1.0e-4, "aussitôt");
        steps(&mut world, 60);
        assert!(
            (world.pose(ball).expect("bille").translation.y - 0.0).abs() < 0.01,
            "au fond du creux"
        );
    }
}

/// T-1783 — un corps posé dont la tôle change sans qu'il bouge repose aussitôt sur sa forme nouvelle : aucun contact ne reste
/// sur l'ancienne.
#[test]
fn t1783_un_corps_pose_repose_sur_sa_forme_nouvelle() {
    let mut world = world();
    add(
        &mut world,
        BodyKind::Static,
        -0.5,
        &[collider(slab([10.0, 0.5, 10.0]), Vec3::ZERO)],
    );
    let plate = add(
        &mut world,
        BodyKind::Dynamic,
        0.2,
        &[collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO)],
    );
    world.apply_body_desc(
        plate,
        &BodyDesc {
            can_sleep: 0,
            ..BodyDesc::undeclared(2)
        },
    );
    steps(&mut world, 30);
    // Le dessous remonte deux fois : de la boîte à un morceau taillé, puis d'un morceau à l'autre.
    for raised in [0.1, 0.2] {
        let shape = RefitShape::carved(&[block([-1.0, raised - 0.2, -1.0], [1.0, 0.2, 1.0])], &[])
            .expect("dalle amincie");
        assert!(world.refit_collider(plate, 0, &shape, false, MASS_THRESHOLD));
        steps(&mut world, 60);
        let height = world.pose(plate).expect("dalle").translation.y;
        assert!(
            (height - (0.2 - raised)).abs() < 1.0e-2,
            "dessous remonté de {raised} m : la dalle est à {height} m"
        );
    }
}

/// T-1406 — une forme qui déborde de l'ancienne est vue des requêtes de zone avant tout pas ; un contact neuf avec un corps
/// éveillé réveille, un autre changement du même collider aussi.
#[test]
fn t1406_la_phase_large_suit_et_un_vrai_contact_reveille() {
    let (mut world, stack) = asleep();
    let probe = |world: &PhysicsWorld| {
        world
            .overlap(
                &Shape::Ball { radius: 0.05 },
                Vec3::new(1.8, 0.2, 0.0),
                Quat::IDENTITY,
                SpatialFilter::default(),
            )
            .contains(&stack[0])
    };
    assert!(!probe(&world));
    let wide =
        RefitShape::carved(&[block([-1.0, -0.2, -1.0], [2.0, 0.2, 1.0])], &[]).expect("dalle");
    assert!(world.refit_collider(stack[0], 0, &wide, false, MASS_THRESHOLD));
    assert!(probe(&world), "la feuille de l'arbre suit dans l'appel");

    let ball = add(
        &mut world,
        BodyKind::Dynamic,
        3.0,
        &[collider(
            Shape::Ball { radius: 0.2 },
            Vec3::new(1.5, 0.0, 0.0),
        )],
    );
    steps(&mut world, 10);
    assert_eq!(
        world.is_sleeping(stack[0]),
        Some(true),
        "la bille tombe encore"
    );
    let mut woken = false;
    for _ in 0..60 {
        steps(&mut world, 1);
        woken |= world.is_sleeping(stack[0]) == Some(false);
    }
    assert!(woken, "la bille l'a heurtée là où la forme neuve déborde");
    assert!(world.pose(ball).expect("bille").translation.y > 0.3);

    // Le refit et un vrai déplacement du collider dans le même pas : le réveil reste.
    let (mut world, stack) = asleep();
    assert!(world.refit_collider(stack[0], 0, &dug(0.1), false, MASS_THRESHOLD));
    assert!(world.set_collider_local(stack[0], 0, Vec3::new(0.0, 0.01, 0.0), Quat::IDENTITY));
    steps(&mut world, 1);
    assert_eq!(world.is_sleeping(stack[1]), Some(false));
}

type Weight = (f32, Vec3, Mat3);

fn weight(world: &PhysicsWorld, id: BodyId) -> Weight {
    let mass = world.body_mass(id).expect("masse");
    let centre = world.body_center_of_mass(id).expect("centre");
    (mass, centre, world.body_inertia(id).expect("inertie"))
}

fn close(a: Weight, b: Weight) -> bool {
    (a.0 - b.0).abs() <= b.0 * 1.0e-4
        && (a.1 - b.1).length() <= 1.0e-4
        && a.2.abs_diff_eq(b.2, b.0 * 1.0e-3)
}

/// Ce que `own` kg pèsent dans la dalle creusée de 0,3, calculé boîte par boîte, avec le cube posé en `other`.
fn expected(own: f32, other: Option<Vec3>) -> Weight {
    let boxes = [
        ([-1.0, -0.2, -1.0], [-0.6, 0.2, 1.0]),
        ([0.6, -0.2, -1.0], [1.0, 0.2, 1.0]),
        ([-0.6, -0.2, -1.0], [0.6, 0.2, -0.6]),
        ([-0.6, -0.2, 0.6], [0.6, 0.2, 1.0]),
        ([-0.6, -0.2, -0.6], [0.6, -0.1, 0.6]),
    ];
    let mut pieces: Vec<(f32, Vec3, Vec3)> = boxes
        .iter()
        .map(|(low, high)| {
            let (low, high) = (Vec3::from_array(*low), Vec3::from_array(*high));
            let side = high - low;
            (side.x * side.y * side.z, (low + high) * 0.5, side)
        })
        .collect();
    let volume: f32 = pieces.iter().map(|p| p.0).sum();
    for piece in &mut pieces {
        piece.0 *= own / volume;
    }
    if let Some(at) = other {
        pieces.push((100.0 * 0.125, at, Vec3::splat(0.5)));
    }
    let mass: f32 = pieces.iter().map(|p| p.0).sum();
    let centre = pieces.iter().map(|p| p.1 * p.0).sum::<Vec3>() / mass;
    let inertia = pieces
        .iter()
        .map(|(m, at, side)| {
            let d = *at - centre;
            let own = Vec3::new(
                side.y * side.y + side.z * side.z,
                side.x * side.x + side.z * side.z,
                side.x * side.x + side.y * side.y,
            ) * (m / 12.0);
            Mat3::from_diagonal(own + Vec3::splat(m * d.length_squared()))
                - Mat3::from_cols(d * d.x, d * d.y, d * d.z) * *m
        })
        .fold(Mat3::ZERO, |sum, i| sum + i);
    (mass, centre, inertia)
}

/// T-1407 — la masse se garde ; le centre et l'inertie suivent la forme au-delà du seuil, et reviennent au repos.
#[test]
fn t1407_la_masse_se_garde_et_le_centre_suit() {
    let side = Vec3::new(1.5, 0.0, 0.0);
    for loaded in [false, true] {
        let mut world = world();
        let id = add(
            &mut world,
            BodyKind::Dynamic,
            0.0,
            &[
                collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO),
                collider(slab([0.25; 3]), side),
            ],
        );
        if loaded {
            // La masse passe dans l'origine du corps, puis en sort : le refit doit la retrouver.
            world.scale_body_mass(id, 2.0);
            world.scale_body_mass(id, 1.0);
        }
        let rest = weight(&world, id);
        assert!((rest.0 - 172.5).abs() < 0.01);

        // Deux pour cent de volume en moins : rien ne bouge.
        assert!(world.refit_collider(id, 0, &dug(0.022), false, MASS_THRESHOLD));
        assert!(
            close(weight(&world, id), rest),
            "sous le seuil, chargé : {loaded}"
        );

        assert!(world.refit_collider(id, 0, &dug(0.3), false, MASS_THRESHOLD));
        let now = weight(&world, id);
        let wanted = expected(160.0, Some(side));
        assert!(
            close(now, wanted),
            "{now:?} contre {wanted:?}, chargé : {loaded}"
        );
        assert!(!close(now, rest));
        steps(&mut world, 1);
        assert!((world.body_mass(id).expect("masse") - rest.0).abs() < 0.01);

        // Un réglage posé après le refit part de la forme pliée.
        world.scale_body_mass(id, 2.0);
        assert!((world.body_mass(id).expect("masse") - 2.0 * rest.0).abs() < 0.05);
        world.scale_body_mass(id, 1.0);

        let whole = RefitShape::rest(&slab([1.0, 0.2, 1.0])).expect("dalle");
        assert!(world.refit_collider(id, 0, &whole, true, MASS_THRESHOLD));
        let back = weight(&world, id);
        assert!((back.0 - rest.0).abs() < 0.01);
        assert!(back.2.abs_diff_eq(rest.2, 0.2), "{back:?} contre {rest:?}");
    }

    // La dalle ailleurs qu'à l'origine du corps, sa masse réunie : c'est là que sa forme pèse.
    let away = Vec3::new(0.0, 0.0, 3.0);
    let mut world = world();
    let id = add(
        &mut world,
        BodyKind::Dynamic,
        0.0,
        &[
            collider(slab([1.0, 0.2, 1.0]), away),
            collider(slab([0.25; 3]), side + away),
        ],
    );
    world.scale_body_mass(id, 2.0);
    world.scale_body_mass(id, 1.0);
    assert!(world.refit_collider(id, 0, &dug(0.3), false, MASS_THRESHOLD));
    let (mass, centre, inertia) = expected(160.0, Some(side));
    let now = weight(&world, id);
    assert!(close(now, (mass, centre + away, inertia)), "{now:?}");
    // Un refit sous le seuil ne rend pas sa masse au collider : le pas la compterait deux fois.
    assert!(world.refit_collider(id, 0, &dug(0.29), false, MASS_THRESHOLD));
    steps(&mut world, 1);
    assert!((world.body_mass(id).expect("masse") - mass).abs() < 0.01);
}

/// T-1408 — une masse déclarée par l'auteur reste la sienne, avec ses charges.
#[test]
fn t1408_une_masse_declaree_ou_chargee_reste() {
    let mut world = world();
    let id = add(
        &mut world,
        BodyKind::Dynamic,
        0.0,
        &[collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO)],
    );
    let mut desc = BodyDesc::undeclared(2);
    desc.mass = 900.0;
    world.apply_body_desc(id, &desc);
    let declared = weight(&world, id);
    assert!((declared.0 - 900.0).abs() < 0.1);
    assert!(world.refit_collider(id, 0, &dug(0.3), false, MASS_THRESHOLD));
    steps(&mut world, 1);
    let after = weight(&world, id);
    assert_eq!(after.0, declared.0);
    assert!(after.2.abs_diff_eq(declared.2, 1.0e-3));

    // Une charge posée avant le refit y reste.
    let mut world = self::world();
    let id = add(
        &mut world,
        BodyKind::Dynamic,
        0.0,
        &[collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO)],
    );
    assert!(world.set_body_loads(
        id,
        &[BodyLoad {
            mass: 50.0,
            center: Vec3::new(0.0, 1.0, 0.0),
            rotation: Quat::IDENTITY,
            size: Vec3::ONE,
        }]
    ));
    assert!(world.refit_collider(id, 0, &dug(0.3), false, MASS_THRESHOLD));
    let (mass, centre, _) = weight(&world, id);
    assert!((mass - 210.0).abs() < 0.01);
    let bare = expected(160.0, None).1.y;
    assert!((centre.y - (bare * 160.0 + 50.0) / 210.0).abs() < 1.0e-3);
}

/// T-1408 — la collision continue suit la forme amincie : à 5 m/s, la dalle entière n'en a pas besoin, le fond du creux si.
#[test]
fn t1408_la_collision_continue_suit_la_finesse() {
    let mut world = world();
    let id = add(
        &mut world,
        BodyKind::Dynamic,
        100.0,
        &[collider(slab([1.0, 0.2, 1.0]), Vec3::ZERO)],
    );
    steps(&mut world, 30);
    assert_eq!(world.is_ccd_enabled(id), Some(false));
    assert!(world.refit_collider(id, 0, &dug(0.3), false, MASS_THRESHOLD));
    steps(&mut world, 1);
    assert_eq!(world.is_ccd_enabled(id), Some(true));
}

/// T-1409 — ce qui n'a pas de volume, rien, ou trop de morceaux ne fait pas une forme (R-1271) ; un corps ou un collider absents
/// non plus.
#[test]
fn t1409_une_forme_impossible_se_refuse() {
    let flat = block([-1.0, 0.0, -1.0], [1.0, 0.0, 1.0]);
    assert_eq!(
        RefitShape::carved(&[flat], &[]).err(),
        Some(BodyError::DegenerateConvexHull)
    );
    assert_eq!(
        RefitShape::carved(&[], &[]).err(),
        Some(BodyError::EmptyCompound)
    );
    let cube = block([0.0; 3], [1.0; 3]);
    assert_eq!(
        RefitShape::carved(&vec![cube.clone(); 65], &[]).err(),
        Some(BodyError::CompoundTooManyParts)
    );
    let kept = CompoundPart {
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
        shape: Shape::Ball { radius: 1.0 },
    };
    let mixed = RefitShape::carved(std::slice::from_ref(&cube), &[kept]).expect("mélange");
    assert_eq!(mixed.pieces(), 2);
    let one = RefitShape::carved(&[cube], &[]).expect("un convexe");
    assert_eq!(one.pieces(), 1);

    let mut world = world();
    let id = add(
        &mut world,
        BodyKind::Dynamic,
        0.0,
        &[collider(slab([1.0; 3]), Vec3::ZERO)],
    );
    assert!(!world.refit_collider(id, 1, &one, false, MASS_THRESHOLD));
    world.remove_body(id);
    assert!(!world.refit_collider(id, 0, &one, false, MASS_THRESHOLD));
}
