// Added for AXION ENGINE (ADR-123, 2027-01-01): P13. See third_party/rapier3d/AXION.md.
//! T-1782: a body its caller puts to sleep (`RigidBody::sleep`) in an island that stays awake is held where it is. Its
//! weight does not sink it, its joints still hold, and waking it brings back all it needs to rest.

use rapier3d::prelude::*;

fn ground() -> PhysicsWorld {
    let mut world = PhysicsWorld::new();
    world.insert_collider(
        ColliderBuilder::cuboid(40.0, 0.5, 40.0)
            .translation(Vector::new(0.0, -0.5, 0.0))
            .friction(0.0),
        None,
    );
    world
}

fn block(world: &mut PhysicsWorld, half: [f32; 3], y: f32) -> (RigidBodyHandle, ColliderHandle) {
    world.insert(
        RigidBodyBuilder::dynamic().translation(Vector::new(0.0, y, 0.0)),
        ColliderBuilder::cuboid(half[0], half[1], half[2]).friction(0.0),
    )
}

/// Two boxes on the ground, and a puck that slides on them and keeps their island awake.
fn stack() -> (
    PhysicsWorld,
    [(RigidBodyHandle, ColliderHandle); 2],
    RigidBodyHandle,
) {
    let mut world = ground();
    let low = block(&mut world, [8.0, 0.5, 2.0], 0.5);
    let high = block(&mut world, [8.0, 0.5, 2.0], 1.5);
    let (puck, _) = block(&mut world, [0.25, 0.25, 0.25], 2.25);
    for _ in 0..30 {
        world.step();
    }
    world.bodies[puck].set_linvel(Vector::new(0.5, 0.0, 0.0), true);
    for _ in 0..5 {
        world.step();
    }
    (world, [low, high], puck)
}

#[test]
fn a_held_body_stays_where_it_is() {
    let (mut world, [(low, _), (high, _)], puck) = stack();
    let before = [low, high].map(|h| world.bodies[h].translation());
    for h in [low, high] {
        world.bodies[h].sleep();
    }
    for _ in 0..120 {
        world.step();
    }
    assert!(!world.bodies[puck].is_sleeping(), "the puck still slides");
    for (h, before) in [low, high].into_iter().zip(before) {
        assert!(world.bodies[h].is_sleeping());
        assert!((world.bodies[h].translation() - before).length() < 1.0e-5);
    }
}

#[test]
fn waking_one_wakes_all_and_their_contacts_hold_again() {
    let (mut world, [(low, low_collider), (high, _)], _) = stack();
    for h in [low, high] {
        world.bodies[h].sleep();
    }
    world.step();
    // A shape changed while held: the pair is updated while neither side can move.
    world.colliders[low_collider].axion_set_shape(SharedShape::cuboid(8.0, 0.5, 2.0));
    for _ in 0..5 {
        world.step();
    }
    let before = [low, high].map(|h| world.bodies[h].translation().y);
    world.bodies[high].wake_up(true);
    for _ in 0..30 {
        world.step();
        for (h, before) in [low, high].into_iter().zip(before) {
            assert!(!world.bodies[h].is_sleeping());
            let sunk = before - world.bodies[h].translation().y;
            assert!(sunk.abs() < 2.0e-3, "sunk by {sunk}");
        }
    }
}

#[test]
fn a_joint_still_holds_what_is_awake_to_a_held_body() {
    let mut world = ground();
    let (post, _) = block(&mut world, [0.5, 2.0, 0.5], 2.0);
    let (bob, _) = world.insert(
        RigidBodyBuilder::dynamic().translation(Vector::new(0.8, 3.5, 1.4)),
        ColliderBuilder::cuboid(0.1, 0.1, 0.1).density(0.1),
    );
    // It swings beside the post, and never touches it.
    let (on_post, on_bob) = (Vector::new(0.8, 1.5, 0.0), Vector::new(0.0, 0.0, -1.4));
    world.impulse_joints.insert(
        post,
        bob,
        SphericalJointBuilder::new()
            .local_anchor1(on_post)
            .local_anchor2(on_bob),
        true,
    );
    for _ in 0..10 {
        world.step();
    }
    let gap = |world: &PhysicsWorld| {
        let at = |h: RigidBodyHandle, p: Vector| world.bodies[h].position().transform_point(p);
        (at(post, on_post) - at(bob, on_bob)).length()
    };
    for woken in [false, true] {
        if woken {
            world.bodies[post].wake_up(true);
        } else {
            world.bodies[post].sleep();
        }
        for step in 0..60 {
            world.step();
            let gap = gap(&world);
            assert!(
                gap < 2.0e-2,
                "woken {woken}, step {step}: the joint opened by {gap}"
            );
        }
        assert_eq!(world.bodies[post].is_sleeping(), !woken);
    }
}

#[test]
fn a_support_that_leaves_wakes_what_it_held() {
    let mut world = ground();
    let (support, _) = block(&mut world, [0.5, 0.5, 0.5], 0.5);
    let (held, _) = block(&mut world, [0.5, 0.25, 0.5], 1.25);
    for _ in 0..30 {
        world.step();
    }
    world.bodies[held].sleep();
    world.bodies[support].set_linvel(Vector::new(3.0, 0.0, 0.0), true);
    for _ in 0..120 {
        world.step();
    }
    let y = world.bodies[held].translation().y;
    assert!((y - 0.25).abs() < 2.0e-2, "left at {y}");
}
