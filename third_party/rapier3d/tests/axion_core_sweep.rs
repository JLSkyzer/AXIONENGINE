// Added for AXION ENGINE (ADR-152, ADR-202, 2026-12-30): P10. See third_party/rapier3d/AXION.md.
//! T-1605: the core of a fast convex piece is swept against what the piece already touches: a body stopped on one of its corners
//! does not turn around it into the obstacle.

use rapier3d::prelude::*;

const SHOTS: u32 = 60;

struct Sequence(u32);

impl Sequence {
    fn next(&mut self) -> Real {
        self.0 = self.0.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        (self.0 >> 8) as Real / 16_777_216.0
    }

    fn turn(&mut self) -> Vector {
        Vector::new(self.next(), self.next(), self.next()) * 6.0 - Vector::splat(3.0)
    }
}

fn wedge() -> ColliderBuilder {
    ColliderBuilder::convex_hull(&[
        Vector::new(-1.0, -0.5, -0.5),
        Vector::new(1.0, -0.5, -0.5),
        Vector::new(1.0, -0.5, 0.5),
        Vector::new(-1.0, -0.5, 0.5),
        Vector::new(-1.0, 0.5, -0.5),
        Vector::new(-1.0, 0.5, 0.5),
    ])
    .expect("a hull")
}

/// Two boxes far from the centre of mass, one much lighter than the other.
fn hammer() -> Vec<ColliderBuilder> {
    vec![
        ColliderBuilder::cuboid(0.3, 0.3, 0.3)
            .translation(Vector::new(-1.0, 0.0, 0.0))
            .density(10.0),
        ColliderBuilder::cuboid(0.3, 0.3, 0.3)
            .translation(Vector::new(1.0, 0.0, 0.0))
            .density(1.0),
    ]
}

/// Shoots `shape` downwards at `target`, whose top is at y = 0, and returns the number of shots whose centre of mass
/// ends up under `floor(steps)`.
fn crossings(
    target: impl Fn() -> (RigidBodyBuilder, ColliderBuilder),
    shape: impl Fn() -> Vec<ColliderBuilder>,
    speed: Real,
    floor: impl Fn(i32) -> Real,
) -> usize {
    let mut sequence = Sequence(7);
    (0..SHOTS)
        .filter(|_| {
            let mut world = PhysicsWorld::new();
            let (body, collider) = target();
            world.insert(body, collider);
            let start = 3.0 + sequence.next() * speed / 60.0;
            let body = world.insert_body(
                RigidBodyBuilder::dynamic()
                    .translation(Vector::new(0.0, start, 0.0))
                    .rotation(sequence.turn())
                    .linvel(Vector::new(0.0, -speed, 0.0))
                    .ccd_enabled(true),
            );
            for collider in shape() {
                world.insert_collider(collider, Some(body));
            }
            (1..=40).any(|step| {
                world.step();
                let at = world.bodies[body].center_of_mass();
                at.x.abs() < 15.0 && at.z.abs() < 15.0 && at.y < floor(step)
            })
        })
        .count()
}

#[test]
fn a_fixed_plate_is_never_crossed_whatever_its_shape() {
    let plates: [(&str, fn() -> ColliderBuilder); 3] = [
        ("cuboid", || ColliderBuilder::cuboid(20.0, 0.1, 20.0)),
        ("cylinder", || ColliderBuilder::cylinder(0.1, 20.0)),
        ("compound", || {
            ColliderBuilder::compound(vec![
                (
                    Pose::from_translation(Vector::new(-10.0, 0.0, 0.0)),
                    SharedShape::cuboid(10.0, 0.1, 20.0),
                ),
                (
                    Pose::from_translation(Vector::new(10.0, 0.0, 0.0)),
                    SharedShape::cuboid(10.0, 0.1, 20.0),
                ),
            ])
        }),
    ];
    let mut crossed = Vec::new();
    for (name, plate) in plates {
        for speed in [60.0, 150.0, 380.0] {
            let target = || {
                (
                    RigidBodyBuilder::fixed().translation(Vector::new(0.0, -0.1, 0.0)),
                    plate(),
                )
            };
            for (shape, count) in [
                (
                    "wedge",
                    crossings(target, || vec![wedge()], speed, |_| -0.2),
                ),
                ("hammer", crossings(target, hammer, speed, |_| -0.2)),
            ] {
                if count > 0 {
                    crossed.push(format!("{shape} through {name} at {speed}: {count}"));
                }
            }
        }
    }
    assert!(crossed.is_empty(), "{crossed:?}");
}

#[test]
fn a_kinematic_plate_on_the_move_is_never_crossed() {
    // The plate comes up at 6 m/s: what the brake removes is the approach, not the velocity.
    let target = || {
        (
            RigidBodyBuilder::kinematic_velocity_based()
                .translation(Vector::new(0.0, -0.1, 0.0))
                .linvel(Vector::new(0.0, 6.0, 0.0)),
            ColliderBuilder::cuboid(20.0, 0.1, 20.0),
        )
    };
    for speed in [60.0, 150.0, 380.0] {
        let under = |step| step as Real / 10.0 - 0.2;
        assert_eq!(
            crossings(target, || vec![wedge()], speed, under),
            0,
            "{speed}"
        );
    }
}

#[test]
fn a_dynamic_target_keeps_the_momentum() {
    // The brake has no reaction: it must never act against a body the solver can push.
    let mut sequence = Sequence(7);
    for shot in 0..SHOTS {
        let mut world = PhysicsWorld::new();
        world.gravity = Vector::ZERO;
        let (plate, _) = world.insert(
            RigidBodyBuilder::dynamic(),
            ColliderBuilder::cuboid(5.0, 0.5, 5.0).density(100.0),
        );
        let (body, _) = world.insert(
            RigidBodyBuilder::dynamic()
                .translation(Vector::new(0.0, 3.0 + sequence.next(), 0.0))
                .rotation(sequence.turn())
                .linvel(Vector::new(0.0, -300.0, 0.0))
                .ccd_enabled(true),
            wedge(),
        );
        let momentum = |world: &PhysicsWorld| {
            [plate, body]
                .iter()
                .map(|h| world.bodies[*h].linvel() * world.bodies[*h].mass())
                .fold(Vector::ZERO, |sum, p| sum + p)
        };
        let before = momentum(&world);
        for _ in 0..20 {
            world.step();
        }
        let lost = (momentum(&world) - before).length() / before.length();
        assert!(lost < 1.0e-3, "shot {shot}: {lost} of the momentum is gone");
    }
}

#[test]
fn a_target_that_travels_along_does_not_stop_the_body() {
    // A thin kinematic plate follows a fast body: at the end of the step it stands where the body went through.
    let mut world = PhysicsWorld::new();
    world.gravity = Vector::ZERO;
    let speed = Vector::new(60.0, 0.0, 0.0);
    world.insert(
        RigidBodyBuilder::kinematic_velocity_based()
            .translation(Vector::new(-0.515, 0.0, 0.0))
            .linvel(speed),
        ColliderBuilder::cuboid(0.01, 1.0, 1.0),
    );
    let (body, _) = world.insert(
        RigidBodyBuilder::dynamic().linvel(speed).ccd_enabled(true),
        ColliderBuilder::cuboid(0.5, 0.5, 0.5),
    );
    for step in 1..=30 {
        world.step();
        let x = world.bodies[body].translation().x;
        assert!((x - step as Real).abs() < 0.02, "step {step}: x = {x}");
    }
}

#[test]
fn a_body_that_slides_flat_is_not_braked() {
    let mut world = PhysicsWorld::new();
    world.insert_collider(ColliderBuilder::cuboid(500.0, 0.5, 5.0).friction(0.0), None);
    let (body, _) = world.insert(
        RigidBodyBuilder::dynamic()
            .translation(Vector::new(-400.0, 1.0, 0.0))
            .linvel(Vector::new(200.0, 0.0, 0.0))
            .ccd_enabled(true),
        ColliderBuilder::cuboid(1.0, 0.5, 0.5).friction(0.0),
    );
    for _ in 0..120 {
        world.step();
    }
    let x = world.bodies[body].translation().x;
    assert!(x.abs() < 0.5, "x = {x}");
}
