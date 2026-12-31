// Added for AXION ENGINE (ADR-248, 2026-12-31): what an outside support pushes a body with, bounded inside the substep
// loop. See third_party/rapier3d/AXION.md, patch P11.
//! A support that Rapier does not know — a wheel, a track or a foot that carries by a ray — pushes the body under it by
//! an impulse the user applies before the step. That impulse is the load of a heavy machine: laid on a light loose body,
//! it throws it far faster than the support itself can follow, and creates energy.
//!
//! The impulse stays whole, so that the load still reaches what the body lies on. After the contacts of every pass, and
//! before the positions are integrated, each [`AxionPushLimit`] takes back from the body, at the same point, what makes
//! it flee faster than its support: never more than the impulse gave. What was taken back is given again as soon as the
//! contacts slow the body under that speed: a body that something holds ends with the whole push.
//!
//! Deterministic (C-16 of AXION): fixed orders, no fused multiply-add, a fixed number of sweeps.

use crate::dynamics::solver::solver_body::SolverBodies;
use crate::dynamics::{RigidBodyHandle, RigidBodySet};
use crate::math::{AngVector, Real, Vector};
use crate::utils::CrossProduct;

/// Sweeps over the limits of a group, in each pass: several supports push the same body at several points.
pub(crate) const AXION_PUSH_SWEEPS: usize = 4;

/// The bound of one push for the next step: along `direction`, the body's point may not move faster than `speed` as long
/// as this takes back no more than `impulse`.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct AxionPushLimit {
    /// The pushed body. A fixed, kinematic or sleeping body, or a handle that no longer exists, is left alone.
    pub body: RigidBodyHandle,
    /// The unit direction of the push, in world space.
    pub direction: Vector,
    /// From the body's center of mass to the pushed point, in world space.
    pub arm: Vector,
    /// The speed of the point along `direction` that the support can follow.
    pub speed: Real,
    /// The magnitude of the impulse the user applied.
    pub impulse: Real,
}

/// A limit as the solver reads it.
#[derive(Clone, Debug)]
pub(crate) struct SolverPushLimit {
    id: u32,
    linear: Vector,
    angular: AngVector,
    speed: Real,
    /// The magnitude of the impulse, and what is taken back of it so far.
    impulse: Real,
    taken: Real,
    /// The first solver slot of the substep solve-group of the body.
    pub(crate) group_start: usize,
}

impl SolverPushLimit {
    /// Resolves a user limit against this step's solver bodies; `group_of` maps a solver slot to the first slot of its
    /// solve-group.
    pub(crate) fn new(
        limit: &AxionPushLimit,
        bodies: &RigidBodySet,
        group_of: impl Fn(u32) -> usize,
    ) -> Option<Self> {
        let body = bodies.get(limit.body)?;
        if !body.is_dynamic() || body.is_sleeping() || !(limit.impulse > 0.0) {
            return None;
        }
        let id = body.ids.active_set_id;
        Some(Self {
            id,
            linear: limit.direction,
            angular: limit.arm.gcross(limit.direction),
            speed: limit.speed,
            impulse: limit.impulse,
            taken: 0.0,
            group_start: group_of(id),
        })
    }

    /// Brings the body's point to the speed at most: takes back from the impulse, or gives again what was taken.
    pub(crate) fn solve(&mut self, solver_bodies: &mut SolverBodies) {
        let mut vel = solver_bodies.get_vel(self.id);
        let excess = self.linear.dot(vel.linear) + self.angular.dot(vel.angular) - self.speed;
        if !(excess > 0.0) && self.taken == 0.0 {
            return;
        }
        let pose = solver_bodies.get_pose(self.id);
        let push = pose.im * self.linear;
        let turn = pose.ii * self.angular;
        let inverse = self.linear.dot(push) + self.angular.dot(turn);
        if !(inverse > 0.0) {
            return;
        }
        let taken = (self.taken + excess / inverse).max(0.0).min(self.impulse);
        let change = taken - self.taken;
        if !change.is_finite() {
            return;
        }
        self.taken = taken;
        vel.linear -= push * change;
        vel.angular -= turn * change;
        solver_bodies.set_vel(self.id, vel);
    }
}
