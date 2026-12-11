// Added for AXION ENGINE (ADR-203, 2026-12-11): velocity couplings between joints (gears, racks), solved inside the
// substep loop together with the two joints they tie. See third_party/rapier3d/AXION.md, patch P5.
//! A coupling is one velocity row spread over up to four bodies, `Σ linear·v + angular·ω + bias = 0`, that ties the free
//! axes of two impulse joints (a gear ties two rotations, a rack a rotation and a translation).
//!
//! Rapier has no joint of this kind. The user describes each coupling before the step ([`AxionCoupling`]): its row, and
//! the two joints it ties. The staged solver solves, on worker 0, once per pass of every substep, right after the joints
//! and before the contacts, the **mechanism** as one block: the coupling row and every row of its two joints (locked
//! axes, motors, limits, frictions). Solved one after the other, these rows fight: a motor on one joint undoes what the
//! coupling did through the other, and a coupling whose impulse lands mostly on the motor side lets a load on the other
//! side crawl (Gauss-Seidel converges at the rate of their correlation, close to one for a light pinion on a heavy rack).
//! Solved as a block, the equality rows (locked axes and the coupling) are enforced exactly, and the bounded rows
//! (motors, limits, frictions) are solved by projected Gauss-Seidel in the subspace where the equalities hold — their
//! Schur complement —, where a motor feels the whole mechanism's inertia. A load that a joint motor or a joint's locked
//! axes put on one coupled body therefore reaches the other bodies inside the substep, before the positions are
//! integrated.
//!
//! Deterministic (C-16 of AXION): fixed loop orders, no fused multiply-add, a fixed number of sweeps.

use crate::dynamics::solver::joint_constraint::joint_velocity_constraint::JointConstraint;
use crate::dynamics::solver::solver_body::SolverBodies;
use crate::dynamics::{ImpulseJointHandle, RigidBodyHandle, RigidBodySet};
use crate::math::{AngVector, Real, SPATIAL_DIM, Vector};
use core::ops::Range;

/// The most bodies one coupling row spans: the two bodies of each of its two joints.
pub const AXION_COUPLING_MAX_BODIES: usize = 4;

/// The most rows one joint yields (locked axes, motors, limits and frictions of every axis).
const MAX_JOINT_ROWS: usize = 4 * SPATIAL_DIM;
/// The most rows of one mechanism: the rows of its two joints, and the coupling.
const MAX_ROWS: usize = 2 * MAX_JOINT_ROWS + 1;
/// Projected Gauss-Seidel sweeps over the bounded rows, in the equalities' subspace.
const BOUNDED_SWEEPS: usize = 16;
/// An equality row whose pivot falls under this share of its own diagonal is a combination of the rows before it: it
/// takes no impulse (two joints that lock the same axes of the same bodies).
const DEPENDENT_PIVOT: Real = 1.0e-6;
/// Bounds at or past this magnitude are no bound: the row is an equality.
const UNBOUNDED: Real = 1.0e30;

/// What one body weighs in a coupling row.
#[derive(Copy, Clone, Debug, PartialEq)]
pub struct AxionCouplingRow {
    /// The body.
    pub body: RigidBodyHandle,
    /// The weight of its linear velocity, in world space.
    pub linear: Vector,
    /// The weight of its angular velocity, in world space.
    pub angular: AngVector,
}

/// One coupling for the next step: the velocity row `Σ linear·v + angular·ω` that the solver drives to `−bias`, and the
/// two joints it ties.
///
/// A body may appear twice (a frame shared by both joints): its rows add up. A fixed or sleeping body, or a
/// handle that no longer exists, is treated as the world: it does not move and takes no impulse. A joint that is not
/// among this step's solved impulse joints is left to its own solve, and the coupling row is then solved alone.
#[derive(Copy, Clone, Debug, Default, PartialEq)]
pub struct AxionCoupling {
    /// The rows; `None` past the last one.
    pub rows: [Option<AxionCouplingRow>; AXION_COUPLING_MAX_BODIES],
    /// The velocity bias of the biased passes (position-drift correction), in the row's unit; the stabilization
    /// passes solve without it.
    pub bias: Real,
    /// The two joints the coupling ties, solved with it as one block.
    pub joints: [Option<ImpulseJointHandle>; 2],
}

/// A coupling as the solver reads it: solver-body slots (`u32::MAX` for the world side), jacobians, and the scalar
/// builders of its two joints.
#[derive(Clone, Debug)]
pub(crate) struct SolverCoupling {
    ids: [u32; AXION_COUPLING_MAX_BODIES],
    linear: [Vector; AXION_COUPLING_MAX_BODIES],
    angular: [AngVector; AXION_COUPLING_MAX_BODIES],
    bias: Real,
    /// The handles of its two joints, resolved to builders by [`Self::bind_builders`].
    joints: [Option<ImpulseJointHandle>; 2],
    /// The scalar builders of its two joints (their rows: `joint_rows[builder]`).
    pub(crate) builders: [Option<usize>; 2],
    /// The first solver slot of the substep solve-group the coupling is solved with (groups are disjoint, non-empty
    /// slot ranges: their first slot names them).
    pub(crate) group_start: usize,
}

/// One row of a mechanism, in a common form: what it measures of each body's velocity, and what a unit impulse does to
/// it. `measure · v + rhs − cfm_gain · impulse` is the row's residual; an impulse `x` changes it by `−a_ii · x` on
/// itself.
#[derive(Copy, Clone)]
struct BlockRow {
    /// Per body slot of the mechanism: the measured linear then angular velocity weights.
    measure: [[Real; 6]; AXION_COUPLING_MAX_BODIES],
    /// Per body slot: the velocity change of a unit impulse, linear then angular.
    effect: [[Real; 6]; AXION_COUPLING_MAX_BODIES],
    /// The residual to bring to zero.
    residual: Real,
    /// The row's own diagonal (with its softness).
    diagonal: Real,
    /// The impulse it already carries in this substep, and its bounds.
    impulse: Real,
    bounds: [Real; 2],
    /// Its place in the joint constraints, or `None` for the coupling row.
    source: Option<usize>,
}

impl BlockRow {
    const ZERO: Self = Self {
        measure: [[0.0; 6]; AXION_COUPLING_MAX_BODIES],
        effect: [[0.0; 6]; AXION_COUPLING_MAX_BODIES],
        residual: 0.0,
        diagonal: 0.0,
        impulse: 0.0,
        bounds: [-Real::MAX, Real::MAX],
        source: None,
    };

    fn is_equality(&self) -> bool {
        self.bounds[0] <= -UNBOUNDED && self.bounds[1] >= UNBOUNDED
    }
}

fn put(target: &mut [Real; 6], linear: Vector, angular: AngVector, sign: Real) {
    let l = linear.to_array();
    let a = angular.to_array();
    for k in 0..3 {
        target[k] += sign * l[k];
        target[3 + k] += sign * a[k];
    }
}

fn dot6(a: &[Real; 6], b: &[Real; 6]) -> Real {
    let mut sum = 0.0;
    for k in 0..6 {
        sum += a[k] * b[k];
    }
    sum
}

impl SolverCoupling {
    /// Resolves a user coupling against this step's solver bodies. `group_of` maps a solver slot to the first slot of
    /// its solve-group; with several groups, a body outside the coupling's group (the last group over its bodies, the
    /// rule of the joints) is treated as the world. Rows on the world alone yield `None`.
    pub(crate) fn new(
        coupling: &AxionCoupling,
        bodies: &RigidBodySet,
        group_of: impl Fn(u32) -> usize,
    ) -> Option<Self> {
        let mut solver = Self {
            ids: [u32::MAX; AXION_COUPLING_MAX_BODIES],
            linear: [Vector::ZERO; AXION_COUPLING_MAX_BODIES],
            angular: [AngVector::ZERO; AXION_COUPLING_MAX_BODIES],
            bias: coupling.bias,
            joints: coupling.joints,
            builders: [None; 2],
            group_start: 0,
        };
        let mut any = false;
        for (k, row) in coupling.rows.iter().enumerate() {
            let Some(row) = row else {
                continue;
            };
            let Some(rb) = bodies.get(row.body) else {
                continue;
            };
            // The joints' rule (`ImpulseJointSet`): an awake dynamic or kinematic body has a solver slot.
            if rb.is_dynamic_or_kinematic() && !rb.is_sleeping() {
                solver.ids[k] = rb.ids.active_set_id;
                solver.linear[k] = row.linear;
                solver.angular[k] = row.angular;
                any = true;
            }
        }
        if !any {
            return None;
        }
        solver.group_start = solver
            .ids
            .iter()
            .filter(|id| **id != u32::MAX)
            .map(|id| group_of(*id))
            .max()
            .unwrap_or(0);
        for k in 0..AXION_COUPLING_MAX_BODIES {
            if solver.ids[k] != u32::MAX && group_of(solver.ids[k]) != solver.group_start {
                solver.ids[k] = u32::MAX;
            }
        }
        Some(solver)
    }

    /// Binds the coupling's two joints to the scalar builder that solves each: `handle_of_builder` gives the handle of a
    /// builder's joint, in builder order.
    pub(crate) fn bind_builders(&mut self, builder: usize, handle: ImpulseJointHandle) {
        for (slot, joint) in self.joints.iter().enumerate() {
            if *joint == Some(handle) && self.builders[slot].is_none() {
                self.builders[slot] = Some(builder);
            }
        }
    }

    /// Solves the mechanism — the coupling row and the rows of its two joints (`joint_rows`, in `constraints`) — as one
    /// block, from the current solver velocities, and applies the impulses: velocities, and each joint row's carried
    /// impulse.
    pub(crate) fn solve(
        &self,
        constraints: &mut [JointConstraint<Real, 1>],
        joint_rows: [Option<Range<usize>>; 2],
        solver_bodies: &mut SolverBodies,
        with_bias: bool,
    ) {
        // The mechanism's bodies: the coupling's, then those of its joints' rows.
        let mut slots = [u32::MAX; AXION_COUPLING_MAX_BODIES];
        let mut num_slots = 0;
        let mut slot_of = |id: u32, slots: &mut [u32; AXION_COUPLING_MAX_BODIES]| -> Option<usize> {
            if id == u32::MAX {
                return None;
            }
            if let Some(k) = slots[..num_slots].iter().position(|known| *known == id) {
                return Some(k);
            }
            if num_slots == AXION_COUPLING_MAX_BODIES {
                return None;
            }
            slots[num_slots] = id;
            num_slots += 1;
            Some(num_slots - 1)
        };

        let mut rows = [BlockRow::ZERO; MAX_ROWS];
        let mut count = 0;

        // The coupling row: it measures `Σ linear·v + angular·ω` and pushes each body against it.
        {
            let row = &mut rows[count];
            for k in 0..AXION_COUPLING_MAX_BODIES {
                let Some(s) = slot_of(self.ids[k], &mut slots) else {
                    continue;
                };
                let pose = solver_bodies.get_pose(self.ids[k]);
                put(&mut row.measure[s], self.linear[k], self.angular[k], 1.0);
                put(
                    &mut row.effect[s],
                    pose.im * self.linear[k],
                    pose.ii * self.angular[k],
                    -1.0,
                );
            }
            row.residual = if with_bias { self.bias } else { 0.0 };
            row.bounds = [-Real::MAX, Real::MAX];
            row.source = None;
            count += 1;
        }

        // The joints' rows, in the form `JointConstraint::solve_generic` gives them: it measures
        // `lin_jac·(v2 − v1) + ang_jac2·ω2 − ang_jac1·ω1` and pushes body 1 along `+im1·lin_jac, +ii_ang_jac1`,
        // body 2 along `−im2·lin_jac, −ii_ang_jac2`.
        for range in joint_rows.iter().flatten() {
            for index in range.clone() {
                if count == MAX_ROWS {
                    break;
                }
                let c = &constraints[index];
                let s1 = slot_of(c.solver_vel1[0], &mut slots);
                let s2 = slot_of(c.solver_vel2[0], &mut slots);
                if c.inv_lhs <= 0.0 || !c.inv_lhs.is_finite() {
                    continue;
                }
                let row = &mut rows[count];
                if let Some(s) = s1 {
                    put(&mut row.measure[s], -c.lin_jac, -c.ang_jac1, 1.0);
                    put(&mut row.effect[s], c.lin_jac * c.im1, c.ii_ang_jac1, 1.0);
                }
                if let Some(s) = s2 {
                    put(&mut row.measure[s], c.lin_jac, c.ang_jac2, 1.0);
                    put(&mut row.effect[s], c.lin_jac * c.im2, c.ii_ang_jac2, -1.0);
                }
                row.residual = c.rhs - c.cfm_gain * c.impulse;
                row.diagonal = 1.0 / c.inv_lhs;
                row.impulse = c.impulse;
                row.bounds = c.impulse_bounds;
                row.source = Some(index);
                count += 1;
            }
        }
        if num_slots == 0 {
            return;
        }

        let mut velocities = [[0.0 as Real; 6]; AXION_COUPLING_MAX_BODIES];
        for s in 0..num_slots {
            let vel = solver_bodies.get_vel(slots[s]);
            let l = vel.linear.to_array();
            let a = vel.angular.to_array();
            velocities[s] = [l[0], l[1], l[2], a[0], a[1], a[2]];
        }
        for row in rows[..count].iter_mut() {
            for s in 0..num_slots {
                row.residual += dot6(&row.measure[s], &velocities[s]);
            }
        }

        // The coupling row's own diagonal: what a unit impulse does to it.
        {
            let row = &mut rows[0];
            let mut diagonal = 0.0;
            for s in 0..num_slots {
                diagonal -= dot6(&row.measure[s], &row.effect[s]);
            }
            row.diagonal = diagonal;
        }

        // The equalities first, then the bounded rows.
        let mut order = [0usize; MAX_ROWS];
        let mut num_equalities = 0;
        for i in 0..count {
            if rows[i].is_equality() {
                order[num_equalities] = i;
                num_equalities += 1;
            }
        }
        let mut n = num_equalities;
        for i in 0..count {
            if !rows[i].is_equality() {
                order[n] = i;
                n += 1;
            }
        }

        // The block matrix, in that order: `a[i][j]` is what a unit impulse on row `j` removes from row `i`.
        let mut a = [[0.0 as Real; MAX_ROWS]; MAX_ROWS];
        for (p, &i) in order[..count].iter().enumerate() {
            for (q, &j) in order[..count].iter().enumerate() {
                a[p][q] = if p == q {
                    rows[i].diagonal
                } else {
                    let mut sum = 0.0;
                    for s in 0..num_slots {
                        sum -= dot6(&rows[i].measure[s], &rows[j].effect[s]);
                    }
                    sum
                };
            }
        }
        let mut b = [0.0 as Real; MAX_ROWS];
        for (p, &i) in order[..count].iter().enumerate() {
            b[p] = rows[i].residual;
        }

        // LDLᵀ of the equalities' block, a dependent row dropped.
        let ne = num_equalities;
        let mut l = [[0.0 as Real; MAX_ROWS]; MAX_ROWS];
        let mut d = [0.0 as Real; MAX_ROWS];
        let mut live = [false; MAX_ROWS];
        for k in 0..ne {
            let mut pivot = a[k][k];
            for p in 0..k {
                pivot -= l[k][p] * l[k][p] * d[p];
            }
            if !(pivot > DEPENDENT_PIVOT * a[k][k]) || !pivot.is_finite() {
                continue;
            }
            live[k] = true;
            d[k] = pivot;
            l[k][k] = 1.0;
            for i in k + 1..ne {
                let mut sum = a[i][k];
                for p in 0..k {
                    sum -= l[i][p] * l[k][p] * d[p];
                }
                l[i][k] = sum / pivot;
            }
        }
        let solve_equalities = |rhs: &[Real; MAX_ROWS]| -> [Real; MAX_ROWS] {
            let mut y = [0.0 as Real; MAX_ROWS];
            for i in 0..ne {
                if !live[i] {
                    continue;
                }
                let mut sum = rhs[i];
                for p in 0..i {
                    sum -= l[i][p] * y[p];
                }
                y[i] = sum;
            }
            for i in 0..ne {
                if live[i] {
                    y[i] /= d[i];
                }
            }
            for i in (0..ne).rev() {
                if !live[i] {
                    continue;
                }
                let mut sum = y[i];
                for p in i + 1..ne {
                    sum -= l[p][i] * y[p];
                }
                y[i] = sum;
            }
            y
        };

        // The bounded rows in the equalities' subspace: `s = a_bb − a_be·a_ee⁻¹·a_eb`, `c = b_b − a_be·a_ee⁻¹·b_e`.
        let nb = count - ne;
        let y = solve_equalities(&b);
        let mut columns = [[0.0 as Real; MAX_ROWS]; MAX_ROWS];
        for q in 0..nb {
            let mut column = [0.0 as Real; MAX_ROWS];
            for p in 0..ne {
                column[p] = a[p][ne + q];
            }
            columns[q] = solve_equalities(&column);
        }
        let mut schur = [[0.0 as Real; MAX_ROWS]; MAX_ROWS];
        let mut c = [0.0 as Real; MAX_ROWS];
        for p in 0..nb {
            let mut sum = b[ne + p];
            for k in 0..ne {
                sum -= a[ne + p][k] * y[k];
            }
            c[p] = sum;
            for q in 0..nb {
                let mut sum = a[ne + p][ne + q];
                for k in 0..ne {
                    sum -= a[ne + p][k] * columns[q][k];
                }
                schur[p][q] = sum;
            }
        }

        // Projected Gauss-Seidel on the bounded rows: their total impulse stays within their bounds.
        let mut x = [0.0 as Real; MAX_ROWS];
        for _ in 0..BOUNDED_SWEEPS {
            for p in 0..nb {
                if !(schur[p][p] > 0.0) {
                    continue;
                }
                let mut residual = c[p];
                for q in 0..nb {
                    residual -= schur[p][q] * x[ne + q];
                }
                let row = &rows[order[ne + p]];
                let wanted = row.impulse + x[ne + p] + residual / schur[p][p];
                let total = wanted.max(row.bounds[0]).min(row.bounds[1]);
                x[ne + p] = total - row.impulse;
            }
        }

        // The equalities' impulses, given the bounded ones.
        let mut rhs = b;
        for p in 0..ne {
            for q in 0..nb {
                rhs[p] -= a[p][ne + q] * x[ne + q];
            }
        }
        let xe = solve_equalities(&rhs);
        x[..ne].copy_from_slice(&xe[..ne]);
        if x[..count].iter().any(|v| !v.is_finite()) {
            return;
        }

        // Apply: the velocities, and the carried impulse of each joint row.
        for (p, &i) in order[..count].iter().enumerate() {
            let impulse = x[p];
            if impulse == 0.0 {
                continue;
            }
            let row = &rows[i];
            for s in 0..num_slots {
                for k in 0..6 {
                    velocities[s][k] += row.effect[s][k] * impulse;
                }
            }
            if let Some(index) = row.source {
                constraints[index].impulse += impulse;
            }
        }
        for s in 0..num_slots {
            let mut vel = solver_bodies.get_vel(slots[s]);
            let v = &velocities[s];
            vel.linear = Vector::new(v[0], v[1], v[2]);
            vel.angular = AngVector::new(v[3], v[4], v[5]);
            solver_bodies.set_vel(slots[s], vel);
        }
    }
}
