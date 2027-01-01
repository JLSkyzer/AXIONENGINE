// Added for AXION ENGINE (ADR-238, 2026-12-29): P9. See third_party/rapier3d/AXION.md.
//! T-1419: `Collider::axion_set_shape` swaps a shape without waking the body, nor what rests on it. `set_shape` still does.
//! T-1783: either way, a body at rest lies on its new shape from the next step, not on the old one until it moves.

use rapier3d::prelude::*;

/// A box asleep on another box asleep on the ground.
fn stack() -> (PhysicsWorld, RigidBodyHandle, RigidBodyHandle, ColliderHandle) {
    let mut world = PhysicsWorld::new();
    world.insert_collider(ColliderBuilder::cuboid(10.0, 0.5, 10.0), None);
    let (low, collider) = world.insert(
        RigidBodyBuilder::dynamic().translation(Vector::new(0.0, 1.0, 0.0)),
        ColliderBuilder::cuboid(1.0, 0.5, 1.0),
    );
    let (high, _) = world.insert(
        RigidBodyBuilder::dynamic().translation(Vector::new(0.0, 2.0, 0.0)),
        ColliderBuilder::cuboid(0.5, 0.5, 0.5),
    );
    for _ in 0..600 {
        world.step();
        if world.bodies[low].is_sleeping() && world.bodies[high].is_sleeping() {
            return (world, low, high, collider);
        }
    }
    panic!("the stack never fell asleep");
}

#[test]
fn a_quiet_shape_change_wakes_nobody() {
    let (mut world, low, high, collider) = stack();
    let poses = [low, high].map(|body| *world.bodies[body].position());
    world.colliders[collider].axion_set_shape(SharedShape::cuboid(1.0, 0.3, 1.0));
    for _ in 0..10 {
        world.step();
    }
    for (body, pose) in [low, high].iter().zip(poses) {
        assert!(world.bodies[*body].is_sleeping());
        assert_eq!(*world.bodies[*body].position(), pose);
    }
    // Woken, they fall onto the new shape: the contacts were refreshed.
    world.bodies[high].wake_up(true);
    for _ in 0..120 {
        world.step();
    }
    assert!(world.bodies[high].translation().y < 1.9);
}

#[test]
fn a_body_at_rest_settles_on_its_new_shape() {
    for quiet in [true, false] {
        let mut world = PhysicsWorld::new();
        world.insert_collider(ColliderBuilder::cuboid(10.0, 0.5, 10.0), None);
        let (body, collider) = world.insert(
            RigidBodyBuilder::dynamic()
                .translation(Vector::new(0.0, 1.0, 0.0))
                .can_sleep(false),
            ColliderBuilder::cuboid(1.0, 0.5, 1.0),
        );
        for _ in 0..30 {
            world.step();
        }
        let shape = SharedShape::cuboid(1.0, 0.3, 1.0);
        if quiet {
            world.colliders[collider].axion_set_shape(shape);
        } else {
            world.colliders[collider].set_shape(shape);
        }
        for _ in 0..60 {
            world.step();
        }
        let y = world.bodies[body].translation().y;
        assert!((y - 0.8).abs() < 1.0e-2, "quiet {quiet}: it rests at {y}");
    }
}

#[test]
fn a_plain_shape_change_still_wakes() {
    let (mut world, low, high, collider) = stack();
    world.colliders[collider].set_shape(SharedShape::cuboid(1.0, 0.3, 1.0));
    world.step();
    assert!(!world.bodies[low].is_sleeping() || !world.bodies[high].is_sleeping());

    // Both in the same step, in either order: the loud one wins.
    for quiet_first in [true, false] {
        let (mut world, low, high, collider) = stack();
        let collider = &mut world.colliders[collider];
        let shape = SharedShape::cuboid(1.0, 0.3, 1.0);
        if quiet_first {
            collider.axion_set_shape(shape.clone());
        }
        collider.set_shape(shape.clone());
        if !quiet_first {
            collider.axion_set_shape(shape);
        }
        world.step();
        assert!(!world.bodies[low].is_sleeping() || !world.bodies[high].is_sleeping());
    }
}
