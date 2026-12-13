// Modified for AXION ENGINE (ADR-152, ADR-207, 2026-12-13): new file. Translates a whole world
// without waking or putting anything to sleep (P6). See third_party/rapier3d/AXION.md.
//! AXION (P6): translating a whole world, for a floating origin.
//!
//! Moving every body with `RigidBody::set_position` is not a pure translation: each moved
//! collider is a *user change*, and the narrow phase wakes the parent of a user-modified
//! collider and every body it touches (`handle_user_changes_on_colliders`), while a moved fixed
//! body wakes its joint partners (`handle_user_changes_to_rigid_bodies`). A rebase of the
//! floating origin moves the frame, not the bodies: nothing must wake, nothing must fall asleep.
//!
//! [`PhysicsWorld::axion_translate`] therefore takes the path the end of a step takes for bodies
//! it integrated: poses written directly, collider poses recomposed from their parent, world mass
//! properties refreshed, and the broad-phase leaves refreshed through `set_aabb` (whose
//! `pending_set_aabb` protocol lets the next update account for them) — no change flag is set.
//! Contact manifolds are kept: their points live in the colliders' own frames, which a common
//! translation does not change. Their *recycling* state is not: a recycled pair reuses solver data
//! frozen in world space at its last full update (the anchor on a world-attached side), so every
//! pair forgets it and the next step recomputes its contacts in full. Each body's sleep check also
//! keeps its previous pose, translated with the rest. Both found by AXION's tests: a stack lost its
//! FM-22 contacts, and a settling vehicle stayed awake and sank, while they were left behind.

use crate::alloc_prelude::*;
use crate::geometry::ColliderHandle;
use crate::math::Vector;
use crate::pipeline::PhysicsWorld;

/// Why [`PhysicsWorld::axion_translate`] refused to translate a world. Nothing was changed.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum AxionTranslateError {
    /// The shift is not finite.
    NotFinite,
    /// The world holds multibody joints: their links cache world poses (and a fixed root its
    /// world frame) that this translation does not move.
    Multibodies,
}

impl PhysicsWorld {
    /// AXION (P6): translates every body, collider and broad-phase leaf of the world by `shift`,
    /// keeping velocities, sleep states, contacts and joints as they are.
    ///
    /// Each translated position is the correctly rounded sum of the old one and `shift`: when
    /// `shift` and every result are representable (multiples of 16 below 2²⁴ ulps), the translation
    /// is exact. To be called between two steps, never during one.
    pub fn axion_translate(&mut self, shift: Vector) -> Result<(), AxionTranslateError> {
        if !shift.is_finite() {
            return Err(AxionTranslateError::NotFinite);
        }
        if self.multibody_joints.multibodies().next().is_some() {
            return Err(AxionTranslateError::Multibodies);
        }
        // The tree may still be lent to a deferred optimization pass: take it back first.
        self.physics_pipeline
            .join_deferred_bvh_optimize(&mut self.broad_phase);

        for (_, body) in self.bodies.bodies.iter_mut() {
            body.pos.position.translation += shift;
            body.pos.next_position.translation += shift;
            // The sleep check measures each step's actual displacement from this pose: left behind, a
            // translated body would look as if it had just jumped by `shift`, and would not fall asleep.
            body.activation.sleep_prev_pose.translation += shift;
            body.mprops
                .update_world_mass_properties(body.body_type, &body.pos.position);
        }

        for (_, collider) in self.colliders.colliders.iter_mut() {
            match collider.parent {
                Some(parent) => {
                    if let Some(body) = self.bodies.get(parent.handle) {
                        collider.pos.0 = body.pos.position * parent.pos_wrt_parent;
                    }
                }
                None => collider.pos.0.translation += shift,
            }
        }

        self.narrow_phase.axion_forget_recycling();

        let handles: Vec<ColliderHandle> = self.colliders.iter().map(|(handle, _)| handle).collect();
        for handle in handles {
            let collider = &self.colliders[handle];
            // A disabled collider has no leaf, and an inserted one not yet seen by the
            // broad phase gets its leaf at the next update: only existing leaves move.
            let leaf = handle.into_raw_parts().0;
            if !collider.is_enabled() || self.broad_phase.tree.leaf_node(leaf).is_none() {
                continue;
            }
            let aabb = collider.compute_broad_phase_aabb(&self.integration_parameters, &self.bodies);
            if aabb.mins.is_finite() && aabb.maxs.is_finite() {
                self.broad_phase
                    .set_aabb(&self.integration_parameters, handle, aabb);
            }
        }
        Ok(())
    }
}

#[cfg(test)]
#[cfg(all(feature = "dim3", feature = "f32"))]
mod test {
    use crate::math::Vector;
    use crate::prelude::{ColliderBuilder, PhysicsWorld, QueryFilter, Ray, RigidBodyBuilder};

    /// A box at rest on a fixed ground, asleep, stays asleep and in contact after a translation;
    /// a ray cast between the translation and the next step hits the translated ground.
    #[test]
    fn a_translation_wakes_nothing_and_moves_the_queries() {
        let mut world = PhysicsWorld::default();
        world.insert(
            RigidBodyBuilder::fixed(),
            ColliderBuilder::cuboid(10.0, 0.5, 10.0),
        );
        let (cube, _) = world.insert(
            RigidBodyBuilder::dynamic().translation(Vector::new(0.0, 1.0, 0.0)),
            ColliderBuilder::cuboid(0.5, 0.5, 0.5),
        );
        for _ in 0..600 {
            world.step();
        }
        assert!(world.bodies[cube].is_sleeping(), "the cube settled asleep");
        let before = world.bodies[cube].translation();

        let shift = Vector::new(-1024.0, -64.0, 2048.0);
        world.axion_translate(shift).expect("no multibody");

        assert!(world.bodies[cube].is_sleeping(), "the translation woke nothing");
        assert_eq!(world.bodies[cube].translation(), before + shift);
        let ray = Ray::new(Vector::new(-1024.0, 10.0, 2048.0), Vector::new(0.0, -1.0, 0.0));
        let hit = world
            .query_pipeline_with_filter(QueryFilter::default())
            .cast_ray(&ray, 100.0, true);
        assert!(hit.is_some(), "the broad phase follows the translation before any step");

        for _ in 0..120 {
            world.step();
        }
        assert!(world.bodies[cube].is_sleeping(), "still asleep after the next steps");
        assert_eq!(world.bodies[cube].translation(), before + shift);
    }
}
