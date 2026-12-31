// Modified for AXION ENGINE (ADR-152, ADR-202, 2026-12-25): a solid impact is submitted to
// `PhysicsHooks::axion_keep_sweep_hit`, convex piece by convex piece (P8); 2026-12-30: the core of every convex
// piece is swept too, so that a body already in contact cannot cross what it touches (P10); 2026-12-31: the hook is
// told which piece moves, and judges the impacts of a fast collider that carries its flag (P12).
// See third_party/rapier3d/AXION.md.
//! Sweep machinery of the continuous-collision pass: fast-collider descriptions,
//! per-pair time-of-impact casts (proxy sweeps + nonlinear fallback),
//! and the per-body continuous solve.

use crate::alloc_prelude::*;
use crate::dynamics::{RigidBody, RigidBodyHandle, RigidBodySet};
use crate::geometry::{Collider, ColliderHandle, ColliderSet};
use crate::math::{Pose, Real, Vector};
use crate::parry::bounding_volume::Aabb;
use crate::parry::bounding_volume::BoundingVolume;
use crate::parry::partitioning::Bvh;
use crate::pipeline::{
    ActiveHooks, AxionSweepHit, AxionSweptPiece, PairFilterContext, PhysicsHooks,
};
#[cfg(feature = "dim2")]
use parry::query::sweep_toi::CORE_FRACTION;
use parry::query::sweep_toi::{
    SimplexCache, Sweep, SweepCompositeFastShape, SweepToiStatus, ToiProxy, proxy_distance,
    sweep_time_of_impact, sweep_time_of_impact_composite,
};
use parry::query::{NonlinearRigidMotion, QueryDispatcher, ShapeCastOptions};
use parry::shape::{Ball, Shape, TypedShape};

/// Is `rb` a *fixed* CCD target? A parentless collider (`rb == None`) and a
/// `Fixed` parent body are both fixed. Kinematic and dynamic parents are not.
fn is_fixed_target(rb: Option<&RigidBody>) -> bool {
    rb.map(|b| b.is_fixed()).unwrap_or(true)
}

/// Is `rb` a bullet (a dynamic body with the full-CCD upgrade)? Bullets never sweep against
/// other bullets.
pub(super) fn is_bullet(rb: &RigidBody) -> bool {
    rb.is_dynamic() && rb.ccd.ccd_enabled
}

/// The target-selection rule for a fast body `rb1`: a non-bullet fast body only sweeps
/// against **fixed** targets; a bullet sweeps against every body type except other bullets.
fn tier_allows(rb1: &RigidBody, rb2: Option<&RigidBody>) -> bool {
    if is_bullet(rb1) {
        !rb2.map(is_bullet).unwrap_or(false)
    } else {
        is_fixed_target(rb2)
    }
}

/// Returns `true` if the user's `filter_contact_pair` hook rejected this pair. Mirrors the
/// narrow-phase filter in `NarrowPhase::compute_contacts` so CCD respects the same user-level
/// filtering (issue #754).
#[inline]
#[allow(clippy::too_many_arguments)]
fn pair_filtered_out_by_hooks(
    hooks: &dyn PhysicsHooks,
    bodies: &RigidBodySet,
    colliders: &ColliderSet,
    co1: &Collider,
    co2: &Collider,
    ch1: ColliderHandle,
    ch2: ColliderHandle,
    bh1: RigidBodyHandle,
    bh2: Option<RigidBodyHandle>,
) -> bool {
    let active_hooks = co1.flags.active_hooks | co2.flags.active_hooks;
    if !active_hooks.contains(ActiveHooks::FILTER_CONTACT_PAIRS) {
        return false;
    }
    let context = PairFilterContext {
        bodies,
        colliders,
        rigid_body1: Some(bh1),
        rigid_body2: bh2,
        collider1: ch1,
        collider2: ch2,
    };
    hooks.filter_contact_pair(&context).is_none()
}

/// Is this shape one of the composite shapes handled by
/// [`sweep_time_of_impact_composite`]?
fn is_composite_shape(shape: &dyn Shape) -> bool {
    matches!(
        shape.as_typed_shape(),
        TypedShape::TriMesh(_)
            | TypedShape::Polyline(_)
            | TypedShape::HeightField(_)
            | TypedShape::Compound(_)
    )
}

/// Is this a shape the continuous phase never sweeps as the *fast* (moving) shape?
/// Mesh-like bodies rely on speculative contacts only. Also kept out of `ccd_thickness`:
/// a mesh's zero thickness would flag the body fast every step for nothing.
pub(crate) fn shape_never_ccd_swept(shape: &dyn Shape) -> bool {
    matches!(
        shape.as_typed_shape(),
        TypedShape::TriMesh(_)
            | TypedShape::Polyline(_)
            | TypedShape::HeightField(_)
            | TypedShape::Voxels(_)
    )
}

/// The pose a target collider holds during the continuous pass. Targets are stationary at
/// their end-of-step pose (static targets trivially; dynamic/kinematic targets of bullets
/// read the — possibly already clamped — solved `next_position`).
fn target_collider_pose(co: &Collider, rb: Option<&RigidBody>) -> Pose {
    match (rb, co.parent.as_ref()) {
        (Some(rb), Some(parent)) => rb.pos.next_position * parent.pos_wrt_parent,
        _ => co.pos.0,
    }
}

/// Iterates the enabled colliders whose broad-phase (swept) AABB intersects `aabb`. Queries the
/// BVH directly (not via `QueryPipeline`) so the closure stays `Sync` for the parallel per-body
/// sweeps; the CCD sites use the default, pass-everything query filter anyway.
fn intersect_swept_aabb<'a>(
    bvh: &'a Bvh,
    colliders: &'a ColliderSet,
    aabb: Aabb,
) -> impl Iterator<Item = (ColliderHandle, &'a Collider)> + 'a {
    bvh.leaves(move |node| node.aabb().intersects(&aabb))
        .filter_map(move |leaf| {
            // NOTE: do **not** recompute and check the latest collider AABB: checking only
            //       against the one in the BVH is what makes the query conservative (the
            //       leaves hold the swept AABBs).
            let (co, ch) = colliders.get_unknown_gen(leaf)?;
            Some((ch, co))
        })
}

/// The candidate targets a fast body sweeps against. Non-bullets only ever hit **fixed** targets:
/// a flat AABB list skips walking the shared BVH past the dynamic neighbours (costly in dense
/// piles). Bullets and fixed-heavy worlds fall back to the full BVH.
#[derive(Copy, Clone)]
pub(super) enum CcdTargets<'a> {
    /// Flat list of the fixed colliders and their (slightly fattened) AABBs.
    FixedList(&'a [(ColliderHandle, Aabb)]),
    /// The full broad-phase BVH.
    FullBvh(&'a Bvh),
}

/// Maximum number of fixed colliders stored in the flat list before falling back to the
/// full broad-phase BVH.
const FIXED_TARGETS_LIST_MAX: usize = 512;

/// Collects the enabled fixed-target colliders (parentless + attached to `Fixed` bodies),
/// AABBs fattened by the prediction (speculative) distance. Returns `None` when there are
/// more than [`FIXED_TARGETS_LIST_MAX`] of them.
pub(super) fn collect_fixed_targets(
    bodies: &RigidBodySet,
    colliders: &ColliderSet,
    prediction_distance: Real,
) -> Option<Vec<(ColliderHandle, Aabb)>> {
    let mut fixed = Vec::new();
    for (ch, co) in colliders.iter_enabled() {
        let rb = co.parent.and_then(|p| bodies.get(p.handle));
        if is_fixed_target(rb) {
            if fixed.len() == FIXED_TARGETS_LIST_MAX {
                return None;
            }
            let aabb = co.shape.compute_aabb(&co.pos).loosened(prediction_distance);
            fixed.push((ch, aabb));
        }
    }
    Some(fixed)
}

/// A convex piece of the fast collider: its point-cloud proxy plus its own sweep (the
/// collider's sweep composed with the piece's local pose for compound children).
struct FastSubShape<'a> {
    proxy: ToiProxy<'a>,
    sweep: Sweep,
    /// The piece's centroid in its sweep's local frame, used for the initial-overlap core
    /// ball.
    local_centroid: Vector,
    /// The piece's smallest extent (inner radius).
    min_extent: Real,
    /// AXION (P12): the piece, and its rank in the compound.
    piece: &'a dyn Shape,
    rank: usize,
}

/// How the continuous phase sweeps the fast collider's shape.
// Only ever a stack local, built once per fast collider per step: boxing the convex variant
// to even out the sizes would buy an allocation on that path and nothing else.
#[allow(clippy::large_enum_variant)]
enum FastShapeKind<'a> {
    /// A single convex point-cloud shape: the exact proxy sweep.
    Convex(FastSubShape<'a>),
    /// A compound: each point-cloud child sweeps independently, each running its own TOI.
    /// Children without a point-cloud proxy are skipped.
    Compound(Vec<FastSubShape<'a>>),
    /// Cylinders, cones, half-spaces, custom shapes: nonlinear shape-cast fallback.
    Nonlinear,
}

/// Description of the fast collider shared by all its pair casts.
struct FastColliderInfo<'a> {
    collider: &'a Collider,
    body: &'a RigidBody,
    kind: FastShapeKind<'a>,
}

impl<'a> FastColliderInfo<'a> {
    /// Builds the fast-collider description for a sweep from collider pose `start` to `end`, or
    /// `None` for never-swept shapes (meshes, heightfields, polylines, voxels — and compounds with
    /// no point-cloud child). `local_com` makes every sweep rotate about the true center of mass.
    fn new(
        collider: &'a Collider,
        body: &'a RigidBody,
        start: &Pose,
        end: &Pose,
        local_com: Vector,
    ) -> Option<Self> {
        let shape = collider.shape.as_ref();
        if shape_never_ccd_swept(shape) {
            return None;
        }

        let kind = if let Some(proxy) = ToiProxy::from_shape(shape) {
            FastShapeKind::Convex(FastSubShape {
                proxy,
                sweep: Sweep::from_poses(start, end, local_com),
                local_centroid: shape.mass_properties(1.0).local_com,
                min_extent: shape.ccd_thickness(),
                piece: shape,
                rank: 0,
            })
        } else if let TypedShape::Compound(compound) = shape.as_typed_shape() {
            let children: Vec<_> = compound
                .shapes()
                .iter()
                .enumerate()
                .filter_map(|(rank, (child_pose, child_shape))| {
                    let proxy = ToiProxy::from_shape(child_shape.as_ref())?;
                    Some(FastSubShape {
                        proxy,
                        sweep: Sweep::from_poses(
                            &(*start * *child_pose),
                            &(*end * *child_pose),
                            child_pose.inverse_transform_point(local_com),
                        ),
                        local_centroid: child_shape.mass_properties(1.0).local_com,
                        min_extent: child_shape.ccd_thickness(),
                        piece: child_shape.as_ref(),
                        rank,
                    })
                })
                .collect();
            if children.is_empty() {
                return None;
            }
            FastShapeKind::Compound(children)
        } else {
            FastShapeKind::Nonlinear
        };

        Some(Self {
            collider,
            body,
            kind,
        })
    }
}

/// A target collider's shape, classified once per pair before the per-piece casts.
// Stack-local per pair, like [`FastShapeKind`] — indirection would only add an allocation.
#[allow(clippy::large_enum_variant)]
enum TargetKind<'a> {
    /// Point-cloud target: the exact proxy-vs-proxy sweep.
    Proxy(ToiProxy<'a>),
    /// Composite target handled by [`sweep_time_of_impact_composite`].
    Composite,
}

/// A hit against a sensor (or a pair with mismatched solver groups), recorded during the
/// sweep for later intersection-event emission. Never clamps positions.
pub(super) struct PseudoHit {
    pub(super) ch1: ColliderHandle,
    pub(super) ch2: ColliderHandle,
    pub(super) fraction: Real,
}

/// Result of the continuous solve of one fast body.
pub(super) struct BodyContinuousResult {
    pub(super) handle: RigidBodyHandle,
    /// The earliest solid impact fraction in `[0, 1]`; `1.0` if the body sweeps freely.
    pub(super) fraction: Real,
    pub(super) pseudo_hits: Vec<PseudoHit>,
    /// AXION (P10): the brake of the core impact that gave `fraction`, if one did.
    pub(super) brake: Option<AxionBrake>,
}

/// Casts the fast collider against one target and returns the accepted impact fraction.
/// Solid pairs stop only at strictly >0 fractions (on initial overlap, 2D retries with a core
/// ball while 3D advances); pseudo pairs (sensors, mismatched groups) report any genuine impact.
#[allow(clippy::too_many_arguments)]
fn cast_collider_pair(
    dispatcher: &dyn QueryDispatcher,
    fast: &FastColliderInfo,
    co2: &Collider,
    rb2: Option<&RigidBody>,
    max_fraction: Real,
    dt: Real,
    linear_slop: Real,
    is_pseudo: bool,
) -> Option<Real> {
    let target_pose = target_collider_pose(co2, rb2);

    let sub_shapes: &[FastSubShape] = match &fast.kind {
        FastShapeKind::Convex(sub) => core::slice::from_ref(sub),
        FastShapeKind::Compound(children) => children,
        FastShapeKind::Nonlinear => {
            return fallback_nonlinear_fraction(
                dispatcher,
                fast,
                co2,
                &target_pose,
                max_fraction,
                dt,
                is_pseudo,
            );
        }
    };

    let shape2 = co2.shape.as_ref();
    let target = match ToiProxy::from_shape(shape2) {
        Some(proxy) => TargetKind::Proxy(proxy),
        None if is_composite_shape(shape2) => TargetKind::Composite,
        // Targets with neither a point-cloud proxy nor a supported composite sweep
        // (cylinders, cones, voxels, custom shapes): one whole-collider nonlinear cast.
        None => {
            return fallback_nonlinear_fraction(
                dispatcher,
                fast,
                co2,
                &target_pose,
                max_fraction,
                dt,
                is_pseudo,
            );
        }
    };

    // Each accepted piece fraction tightens `max_fraction`, so the returned value is the
    // earliest impact across all the pieces (both the solid and pseudo accept conditions
    // only pass at or below the current bound).
    let mut best = None;
    let mut max_fraction = max_fraction;
    for sub in sub_shapes {
        if let Some(fraction) = cast_sub_shape(
            sub,
            &target,
            shape2,
            &target_pose,
            max_fraction,
            linear_slop,
            is_pseudo,
        ) {
            best = Some(fraction);
            max_fraction = fraction;
        }
    }
    best
}

/// Casts one convex piece of the fast collider against the target collider's shape and
/// returns the accepted impact fraction (see [`cast_collider_pair`]), or `None`.
fn cast_sub_shape(
    sub: &FastSubShape,
    target: &TargetKind,
    shape2: &dyn Shape,
    target_pose: &Pose,
    max_fraction: Real,
    linear_slop: Real,
    is_pseudo: bool,
) -> Option<Real> {
    let output = match target {
        TargetKind::Proxy(target_proxy) => {
            let target_sweep = Sweep::constant(target_pose, Vector::ZERO);
            sweep_time_of_impact(
                target_proxy,
                &target_sweep,
                &sub.proxy,
                &sub.sweep,
                max_fraction,
                linear_slop,
            )
        }
        TargetKind::Composite => {
            // Heightfields are treated as one-sided in 3D; oriented polylines and
            // oriented meshes enable the one-sided early-outs from their own flags inside
            // the composite dispatch.
            #[cfg(feature = "dim2")]
            let one_sided = false;
            #[cfg(feature = "dim3")]
            let one_sided = matches!(shape2.as_typed_shape(), TypedShape::HeightField(_));

            let fast_desc = SweepCompositeFastShape {
                proxy: &sub.proxy,
                sweep: &sub.sweep,
                local_centroid: sub.local_centroid,
                min_extent: sub.min_extent,
            };
            sweep_time_of_impact_composite(
                shape2,
                target_pose,
                fast_desc,
                one_sided,
                is_pseudo,
                max_fraction,
                linear_slop,
            )?
        }
    };

    if is_pseudo {
        // Any genuine impact counts (initial overlaps are filtered later by the endpoint
        // intersection re-check); `Separated` does not.
        return match output.status {
            SweepToiStatus::Hit | SweepToiStatus::Failed | SweepToiStatus::Overlapped
                if output.fraction <= max_fraction =>
            {
                Some(output.fraction)
            }
            _ => None,
        };
    }

    if 0.0 < output.fraction && output.fraction < max_fraction {
        return Some(output.fraction);
    }

    #[cfg(feature = "dim2")]
    if output.fraction == 0.0 {
        // Fallback to the TOI of a small core circle around the fast shape centroid,
        // so a body already touching a surface isn't pinned at fraction 0.
        if let TargetKind::Proxy(target_proxy) = target {
            let core = ToiProxy::point(sub.local_centroid, CORE_FRACTION * sub.min_extent);
            let target_sweep = Sweep::constant(target_pose, Vector::ZERO);
            let output = sweep_time_of_impact(
                target_proxy,
                &target_sweep,
                &core,
                &sub.sweep,
                max_fraction,
                linear_slop,
            );
            if 0.0 < output.fraction && output.fraction < max_fraction {
                return Some(output.fraction);
            }
        }
    }

    None
}

/// AXION (P8): the motion of the fast collider in the nonlinear casts, shared by the two of them.
fn nonlinear_motion(fast: &FastColliderInfo) -> Option<NonlinearRigidMotion> {
    let rb1 = fast.body;
    let parent1 = fast.collider.parent.as_ref()?;
    Some(
        NonlinearRigidMotion::new(
            rb1.pos.position,
            rb1.mprops.local_mprops.local_com,
            rb1.ccd_vels.linvel,
            rb1.ccd_vels.angvel,
        )
        .prepend(parent1.pos_wrt_parent),
    )
}

/// Nonlinear shape-cast fallback for pairs the proxy sweep can't handle (cylinder, cone or
/// custom fast shapes; cylinder, cone, voxels or custom targets). Motion is derived from
/// the solved effective velocities, like rapier's historical CCD.
fn fallback_nonlinear_fraction(
    dispatcher: &dyn QueryDispatcher,
    fast: &FastColliderInfo,
    co2: &Collider,
    target_pose: &Pose,
    max_fraction: Real,
    dt: Real,
    is_pseudo: bool,
) -> Option<Real> {
    if dt == 0.0 {
        return None;
    }

    let motion1 = nonlinear_motion(fast)?;
    let motion2 = NonlinearRigidMotion::constant_position(*target_pose);

    let hit = dispatcher
        .cast_shapes_nonlinear(
            &motion1,
            fast.collider.shape.as_ref(),
            &motion2,
            co2.shape.as_ref(),
            0.0,
            dt,
            is_pseudo, // Sensors stop at the first penetration.
        )
        .ok()??;

    let fraction = hit.time_of_impact / dt;
    if is_pseudo {
        (fraction <= max_fraction).then_some(fraction)
    } else {
        (0.0 < fraction && fraction < max_fraction).then_some(fraction)
    }
}

// ---- AXION (P8, ADR-202) ----

/// Casts the fast collider against one target whose surface the user's hook judges, and returns the
/// earliest impact the hook keeps.
///
/// `plain` is what [`cast_collider_pair`] found. As long as the hook keeps every impact, that value is
/// returned untouched. Otherwise the pair is cast again convex piece by convex piece — a compound target
/// is several solids, and a refused impact with one of them says nothing of the others.
#[allow(clippy::too_many_arguments)]
fn judged_fraction(
    dispatcher: &dyn QueryDispatcher,
    hooks: &dyn PhysicsHooks,
    bodies: &RigidBodySet,
    colliders: &ColliderSet,
    fast: &FastColliderInfo,
    swept: &SweptPoses,
    ch1: ColliderHandle,
    ch2: ColliderHandle,
    co2: &Collider,
    rb2: Option<&RigidBody>,
    plain: Real,
    max_fraction: Real,
    dt: Real,
    linear_slop: Real,
) -> Option<Real> {
    let target_pose = target_collider_pose(co2, rb2);
    let whole = [(Pose::IDENTITY, co2.shape.clone())];
    let (pieces, compound) = match co2.shape.as_typed_shape() {
        TypedShape::Compound(compound) => (compound.shapes(), true),
        _ => (&whole[..], false),
    };
    let shape = fast.collider.shape.as_ref();
    let start = shape.compute_aabb(&swept.start);
    let swept_aabb = start.merged(&shape.compute_aabb(&swept.end));

    let target_moving = rb2.filter(|rb2| !rb2.is_fixed());

    let mut refused = false;
    let mut best = max_fraction;
    for (rank, (piece_pose, piece)) in pieces.iter().enumerate() {
        let pose = target_pose * *piece_pose;
        // The children of a compound are culled as `sweep_time_of_impact_composite` does; a lone shape has
        // already been selected, with looser bounds.
        if compound && !piece.compute_aabb(&pose).intersects(&swept_aabb) {
            continue;
        }
        // `slide`: how the point of the moving piece at the impact travels over the whole step.
        let keep = |point: Vector, normal: Vector, slide: Vector, start, ahead, reach, mover_piece| {
            let drift = target_moving.map_or(Vector::ZERO, |rb2| {
                let before =
                    rb2.pos.position * rb2.pos.next_position.inverse_transform_point(point);
                point - before
            });
            hooks.axion_keep_sweep_hit(&AxionSweepHit {
                bodies,
                target: ch2,
                target_moves: target_moving.is_some(),
                closing: (drift - slide).dot(normal),
                target_shape: piece.as_ref(),
                target_pose: pose,
                point,
                normal,
                start,
                ahead,
                reach,
                colliders,
                target_piece: rank,
                mover: ch1,
                mover_piece,
                slide: slide - drift,
            })
        };
        let subs: &[FastSubShape] = match &fast.kind {
            FastShapeKind::Convex(sub) => core::slice::from_ref(sub),
            FastShapeKind::Compound(children) => children,
            FastShapeKind::Nonlinear => &[],
        };
        let Some(target_proxy) = ToiProxy::from_shape(piece.as_ref()).filter(|_| !subs.is_empty())
        else {
            // A fast shape, or a target, without a point-cloud proxy.
            if let Some((fraction, point, normal)) =
                nonlinear_impact(dispatcher, fast, piece.as_ref(), &pose, best, dt)
            {
                let ahead = shape
                    .compute_aabb(&swept.at(fraction))
                    .merged(&shape.compute_aabb(&swept.end));
                let on_fast = swept.at(fraction).inverse_transform_point(point);
                let slide =
                    swept.end.transform_point(on_fast) - swept.start.transform_point(on_fast);
                let lone = shape.as_compound().is_none().then(|| AxionSweptPiece {
                    rank: 0,
                    shape,
                    start: swept.start,
                    impact: swept.at(fraction),
                    end: swept.end,
                });
                if keep(point, normal, slide, start, ahead, 1.25 * linear_slop, lone) {
                    best = fraction;
                } else {
                    refused = true;
                }
            }
            continue;
        };
        for sub in subs {
            let cast = |proxy: &ToiProxy, max: Real| {
                let still = Sweep::constant(&pose, Vector::ZERO);
                sweep_time_of_impact(&target_proxy, &still, proxy, &sub.sweep, max, linear_slop)
                    .fraction
            };
            let fraction = cast(&sub.proxy, best);
            if fraction == 0.0 && compound {
                // Already in contact: what `sweep_time_of_impact_composite` does of the children of a
                // compound, a cast of a ball at the core of the piece. Such an impact always stands.
                let radius = (0.75 * sub.min_extent).max(4.0 * linear_slop) + linear_slop;
                let core = cast(&ToiProxy::point(sub.local_centroid, radius), best);
                if 0.0 < core && core < best {
                    best = core;
                }
            }
            if !(0.0 < fraction && fraction < best) {
                continue;
            }
            let at_impact = sub.sweep.transform_at(fraction);
            let gap = proxy_distance(
                &pose.inv_mul(&at_impact),
                &target_proxy,
                &sub.proxy,
                false,
                &mut SimplexCache::default(),
            );
            let ahead = sub
                .proxy
                .compute_aabb(&at_impact)
                .merged(&sub.proxy.compute_aabb(&sub.sweep.final_transform()));
            // The separation at which the sweep takes a pair for touching, tolerance included.
            let radii = target_proxy.radius + sub.proxy.radius;
            let reach = linear_slop.max(radii - linear_slop) + 0.25 * linear_slop - radii;
            let normal = pose.rotation * gap.normal;
            let point = pose.transform_point(gap.point_a) + normal * target_proxy.radius;
            let on_fast = at_impact.inverse_transform_point(point);
            let slide = sub.sweep.final_transform().transform_point(on_fast)
                - sub.sweep.transform_at(0.0).transform_point(on_fast);
            // Overlapped cores have no closest points to judge: the impact stands.
            if gap.distance <= 0.0
                || keep(
                    point,
                    normal,
                    slide,
                    sub.proxy.compute_aabb(&sub.sweep.transform_at(0.0)),
                    ahead,
                    reach,
                    Some(AxionSweptPiece {
                        rank: sub.rank,
                        shape: sub.piece,
                        start: sub.sweep.transform_at(0.0),
                        impact: at_impact,
                        end: sub.sweep.final_transform(),
                    }),
                )
            {
                best = fraction;
            } else {
                refused = true;
            }
        }
    }

    if refused {
        (best < max_fraction).then_some(best)
    } else {
        Some(plain)
    }
}

/// The poses of the fast collider over the step.
struct SweptPoses {
    start: Pose,
    end: Pose,
    local_com: Vector,
}

impl SweptPoses {
    fn at(&self, fraction: Real) -> Pose {
        Sweep::from_poses(&self.start, &self.end, self.local_com).transform_at(fraction)
    }
}

/// [`fallback_nonlinear_fraction`] against one convex piece, with the world-space point of the impact on
/// that piece and its outward normal.
fn nonlinear_impact(
    dispatcher: &dyn QueryDispatcher,
    fast: &FastColliderInfo,
    piece: &dyn Shape,
    pose: &Pose,
    max_fraction: Real,
    dt: Real,
) -> Option<(Real, Vector, Vector)> {
    if dt == 0.0 {
        return None;
    }
    let motion1 = nonlinear_motion(fast)?;
    let hit = dispatcher
        .cast_shapes_nonlinear(
            &motion1,
            fast.collider.shape.as_ref(),
            &NonlinearRigidMotion::constant_position(*pose),
            piece,
            0.0,
            dt,
            false,
        )
        .ok()??;
    let fraction = hit.time_of_impact / dt;
    (0.0 < fraction && fraction < max_fraction).then(|| {
        (
            fraction,
            pose.transform_point(hit.witness2),
            pose.rotation * hit.normal2,
        )
    })
}

/// AXION (P10): the radii of the ball swept at the centroid of a convex piece, as fractions of the largest one that
/// fits there. The first is a quarter short of the surface, so that a body that rests or slides never meets it; the
/// smaller ones take over when a previous impact already left the larger one in contact.
const AXION_CORE_FRACTIONS: [Real; 4] = [0.75, 0.5, 0.25, 0.0];

/// AXION (P10): a convex piece of the fast collider, reduced to the ball that fits at its centroid.
struct AxionCore<'a> {
    piece: &'a dyn Shape,
    centroid: Vector,
    inner_radius: Real,
    start: Pose,
    end: Pose,
    local_com: Vector,
}

impl<'a> AxionCore<'a> {
    /// The cores of the convex pieces of `shape`, which travels along `swept`.
    fn of(shape: &'a dyn Shape, swept: &SweptPoses) -> Vec<Self> {
        let core = |piece: &'a dyn Shape, pose: &Pose| {
            let centroid = piece.mass_properties(1.0).local_com;
            let inner_radius = axion_inner_radius(piece, centroid);
            (inner_radius.is_finite() && inner_radius > 0.0).then(|| Self {
                piece,
                centroid,
                inner_radius,
                start: swept.start * *pose,
                end: swept.end * *pose,
                local_com: pose.inverse_transform_point(swept.local_com),
            })
        };
        match shape.as_typed_shape() {
            TypedShape::Compound(compound) => compound
                .shapes()
                .iter()
                .filter(|(_, piece)| !shape_never_ccd_swept(piece.as_ref()))
                .filter_map(|(pose, piece)| core(piece.as_ref(), pose))
                .collect(),
            _ => core(shape, &Pose::IDENTITY).into_iter().collect(),
        }
    }

    /// The earliest impact of the core, from `start` to its end pose, against `target` held still at `target_pose`:
    /// its fraction, before `max_fraction`, the outward normal of the target, and the radius of the ball that met it.
    fn impact(
        &self,
        dispatcher: &dyn QueryDispatcher,
        target: &dyn Shape,
        target_pose: &Pose,
        start: &Pose,
        max_fraction: Real,
        linear_slop: Real,
    ) -> Option<(Real, Vector, Real)> {
        let sweep = Sweep::from_poses(start, &self.end, self.local_com);
        let still = Sweep::constant(target_pose, Vector::ZERO);
        let one_sided = matches!(target.as_typed_shape(), TypedShape::HeightField(_));
        AXION_CORE_FRACTIONS.iter().find_map(|scale| {
            let radius = self.inner_radius * *scale;
            let ball = ToiProxy::point(self.centroid, radius);
            let (fraction, normal) = if let Some(proxy) = ToiProxy::from_shape(target) {
                let hit =
                    sweep_time_of_impact(&proxy, &still, &ball, &sweep, max_fraction, linear_slop);
                (hit.fraction, hit.normal)
            } else if is_composite_shape(target) {
                let fast = SweepCompositeFastShape {
                    proxy: &ball,
                    sweep: &sweep,
                    local_centroid: self.centroid,
                    min_extent: radius,
                };
                let hit = sweep_time_of_impact_composite(
                    target,
                    target_pose,
                    fast,
                    one_sided,
                    false,
                    max_fraction,
                    linear_slop,
                )?;
                (hit.fraction, hit.normal)
            } else {
                // Cylinders, cones, voxels, custom shapes: the ball goes straight from one end to the other.
                let from = start.transform_point(self.centroid);
                let travel = self.end.transform_point(self.centroid) - from;
                let hit = dispatcher
                    .cast_shapes(
                        &target_pose.inv_mul(&Pose::from_translation(from)),
                        target_pose.rotation.inverse() * travel,
                        target,
                        &Ball::new(radius.max(linear_slop)),
                        ShapeCastOptions {
                            max_time_of_impact: max_fraction,
                            stop_at_penetration: false,
                            ..ShapeCastOptions::default()
                        },
                    )
                    .ok()??;
                (hit.time_of_impact, target_pose.rotation * hit.normal1)
            };
            (0.0 < fraction && fraction < max_fraction).then_some((fraction, normal, radius))
        })
    }
}

/// AXION (P10): what the impact of a core takes from the velocity of the body.
#[derive(Copy, Clone)]
pub(super) struct AxionBrake {
    /// The outward normal of the target.
    pub(super) normal: Vector,
    /// From the centre of mass to the centre of the core, at the impact.
    pub(super) lever: Vector,
    /// The velocity of the target there.
    pub(super) target_vel: Vector,
}

/// AXION (P10): the impact of a core. `brake` is `None` against a dynamic target, which the solver alone may push.
struct AxionCoreHit {
    fraction: Real,
    brake: Option<AxionBrake>,
}

/// AXION (P10): the radius of the largest ball centred at `centroid` that a convex shape contains.
fn axion_inner_radius(shape: &dyn Shape, centroid: Vector) -> Real {
    match shape.as_typed_shape() {
        TypedShape::ConvexPolyhedron(hull) => hull
            .faces()
            .iter()
            .map(|face| {
                let vertex = hull.vertices_adj_to_face()[face.first_vertex_or_edge as usize];
                face.normal.dot(hull.points()[vertex as usize] - centroid)
            })
            .fold(Real::MAX, Real::min),
        // Parry has no projection for the centre of a ball, and puts that of a cylinder on its side, however flat it is.
        TypedShape::Ball(ball) => ball.radius,
        TypedShape::Capsule(capsule) => capsule.radius,
        TypedShape::Cylinder(cylinder) => cylinder.half_height.min(cylinder.radius),
        TypedShape::RoundCylinder(round) => {
            round.inner_shape.half_height.min(round.inner_shape.radius) + round.border_radius
        }
        TypedShape::HalfSpace(_) => 0.0,
        _ => (shape.project_local_point(centroid, false).point - centroid).length(),
    }
}

/// AXION (P10): the first impact of the core of a piece of the fast collider with the target.
///
/// The casts above give up on a pair already in contact at the start of the step: a body that the previous step
/// stopped on a corner turns around that corner instead of stopping, its centre keeps going, and nothing held it back.
///
/// A fixed target whose surface the hook judges is taken piece by piece, as in [`judged_fraction`]: a refused impact
/// stops nothing. A target that moves is judged in its own frame instead.
#[allow(clippy::too_many_arguments)]
fn axion_core_fraction(
    dispatcher: &dyn QueryDispatcher,
    hooks: &dyn PhysicsHooks,
    bodies: &RigidBodySet,
    colliders: &ColliderSet,
    cores: &[AxionCore],
    ch1: ColliderHandle,
    ch2: ColliderHandle,
    co2: &Collider,
    rb2: Option<&RigidBody>,
    max_fraction: Real,
    linear_slop: Real,
) -> Option<AxionCoreHit> {
    let target_pose = target_collider_pose(co2, rb2);
    // How the target moved over the step: its end-of-step pose is where the sweep holds it.
    let carried = rb2
        .filter(|rb2| !rb2.is_fixed())
        .map(|rb2| rb2.pos.next_position * rb2.pos.position.inverse());
    let judged = carried.is_none()
        && co2
            .flags
            .active_hooks
            .contains(ActiveHooks::MODIFY_SOLVER_CONTACTS);
    let whole = [(Pose::IDENTITY, co2.shape.clone())];
    let pieces = match co2.shape.as_typed_shape() {
        TypedShape::Compound(compound) if judged => compound.shapes(),
        _ => &whole[..],
    };
    let mut best = None;
    let mut max_fraction = max_fraction;
    for core in cores {
        let ball = ToiProxy::point(core.centroid, AXION_CORE_FRACTIONS[0] * core.inner_radius);
        let swept = ball
            .compute_aabb(&core.start)
            .merged(&ball.compute_aabb(&core.end));
        for (rank, (piece_pose, piece)) in pieces.iter().enumerate() {
            let pose = target_pose * *piece_pose;
            let piece_aabb = piece.compute_aabb(&pose).loosened(linear_slop);
            if !swept.intersects(&piece_aabb) {
                continue;
            }
            let impact = |start: &Pose, max: Real| {
                core.impact(dispatcher, piece.as_ref(), &pose, start, max, linear_slop)
            };
            // A target that travels with the body is not in its way: the impact must exist in the target's frame too.
            if let Some(carried) = carried {
                if impact(&(carried * core.start), 1.0).is_none() {
                    continue;
                }
            }
            let Some((fraction, normal, radius)) = impact(&core.start, max_fraction) else {
                continue;
            };
            let at_impact =
                Sweep::from_poses(&core.start, &core.end, core.local_com).transform_at(fraction);
            let centre = at_impact.transform_point(core.centroid);
            if judged {
                let travel = core.end.transform_point(core.centroid)
                    - core.start.transform_point(core.centroid);
                let bounds = |pose: &Pose| core.piece.compute_aabb(pose);
                let keep = hooks.axion_keep_sweep_hit(&AxionSweepHit {
                    bodies,
                    target: ch2,
                    target_moves: false,
                    closing: -travel.dot(normal),
                    target_shape: piece.as_ref(),
                    target_pose: pose,
                    // The distance at which the sweep takes the ball for touching.
                    point: centre - normal * linear_slop.max(radius - linear_slop),
                    normal,
                    start: bounds(&core.start),
                    ahead: bounds(&at_impact).merged(&bounds(&core.end)),
                    reach: 1.25 * linear_slop,
                    colliders,
                    target_piece: rank,
                    mover: ch1,
                    mover_piece: None,
                    slide: travel,
                });
                if !keep {
                    continue;
                }
            }
            let brake = (!rb2.is_some_and(|rb2| rb2.is_dynamic())).then(|| AxionBrake {
                normal,
                lever: centre - at_impact.transform_point(core.local_com),
                target_vel: rb2.map_or(Vector::ZERO, |rb2| rb2.velocity_at_point(centre)),
            });
            best = Some(AxionCoreHit { fraction, brake });
            max_fraction = fraction;
        }
    }
    best
}

// ---- end AXION ----

/// How the per-body sweep treats *pseudo* pairs (a sensor collider, or mismatched solver
/// groups): the continuous pass records them for intersection-event emission; the substep
/// splitter ignores them since they never clamp motion.
#[derive(Copy, Clone, PartialEq, Eq)]
pub(super) enum PseudoHitMode {
    Record,
    Ignore,
}

/// Runs the continuous sweep of a single fast body from its current pose to `end_body_pose`:
/// sweeps each of its colliders through `targets`, keeps the earliest solid impact fraction,
/// and records sensor crossings in [`PseudoHitMode::Record`] mode. Shared by the continuous
/// pass (end pose = solved `next_position`) and the substep splitter (end pose = the
/// forces/velocities integration, pseudo pairs ignored).
#[allow(clippy::too_many_arguments)]
pub(super) fn sweep_fast_body(
    handle: RigidBodyHandle,
    bodies: &RigidBodySet,
    colliders: &ColliderSet,
    end_body_pose: Pose,
    targets: CcdTargets,
    dispatcher: &dyn QueryDispatcher,
    hooks: &dyn PhysicsHooks,
    dt: Real,
    linear_slop: Real,
    pseudo_mode: PseudoHitMode,
) -> BodyContinuousResult {
    let rb1 = &bodies[handle];
    let mut fraction: Real = 1.0;
    let mut pseudo_hits = Vec::new();
    // AXION (P10): set while the earliest impact is that of a core.
    let mut brake = None;

    for ch1 in &rb1.colliders.0 {
        let co1 = &colliders[*ch1];
        let Some(parent1) = co1.parent.as_ref() else {
            continue;
        };
        if pseudo_mode == PseudoHitMode::Ignore && co1.is_sensor() {
            continue; // Sensors never clamp motion, so they can't affect the earliest impact.
        }

        let start = rb1.pos.position * parent1.pos_wrt_parent;
        let end = end_body_pose * parent1.pos_wrt_parent;
        let local_com = parent1
            .pos_wrt_parent
            .inverse_transform_point(rb1.mprops.local_mprops.local_com);
        let Some(fast) = FastColliderInfo::new(co1, rb1, &start, &end, local_com) else {
            // Never-swept shape (mesh, heightfield, polyline, voxels): no CCD.
            continue;
        };
        // AXION (P8).
        let swept_poses = SweptPoses {
            start,
            end,
            local_com,
        };

        // Swept box: union of the collider's AABBs at the start and end poses.
        let start_aabb = co1.shape.compute_aabb(&start);
        let end_aabb = co1.shape.compute_aabb(&end);
        let swept_aabb = start_aabb.merged(&end_aabb);

        // AXION (P10): the cores are only needed once something is on the way.
        let mut cores: Option<Vec<AxionCore>> = None;

        let mut handle_candidate = |ch2: ColliderHandle, co2: &Collider| {
            if ch2 == *ch1 {
                return;
            }
            let bh2 = co2.parent.map(|p| p.handle);
            if bh2 == Some(handle) {
                return; // Skip same body.
            }
            let rb2 = bh2.and_then(|h| bodies.get(h));
            if !tier_allows(rb1, rb2) {
                return;
            }
            if !co1.flags.collision_groups.test(co2.flags.collision_groups) {
                return;
            }

            let is_pseudo = co1.is_sensor()
                || co2.is_sensor()
                || !co1.flags.solver_groups.test(co2.flags.solver_groups);
            if is_pseudo && pseudo_mode == PseudoHitMode::Ignore {
                return;
            }
            if pair_filtered_out_by_hooks(
                hooks, bodies, colliders, co1, co2, *ch1, ch2, handle, bh2,
            ) {
                return;
            }

            let cast = cast_collider_pair(
                dispatcher,
                &fast,
                co2,
                rb2,
                fraction,
                dt,
                linear_slop,
                is_pseudo,
            );
            // AXION (P8, ADR-202): the hook that removes solver contacts judges the impacts too, and those
            // with a target that moves, which the sweep holds still at its end-of-step pose. As for the contacts, the flag
            // of either collider is enough (P12).
            let judged = !is_pseudo
                && (!is_fixed_target(rb2)
                    || (co1.flags.active_hooks | co2.flags.active_hooks)
                        .contains(ActiveHooks::MODIFY_SOLVER_CONTACTS));
            let cast = match cast {
                Some(plain) if judged => judged_fraction(
                    dispatcher,
                    hooks,
                    bodies,
                    colliders,
                    &fast,
                    &swept_poses,
                    *ch1,
                    ch2,
                    co2,
                    rb2,
                    plain,
                    fraction,
                    dt,
                    linear_slop,
                ),
                cast => cast,
            };
            if let Some(hit_fraction) = cast {
                if is_pseudo {
                    pseudo_hits.push(PseudoHit {
                        ch1: *ch1,
                        ch2,
                        fraction: hit_fraction,
                    });
                } else {
                    fraction = hit_fraction;
                    brake = None;
                }
            }
            // AXION (P10).
            if !is_pseudo {
                let cores =
                    cores.get_or_insert_with(|| AxionCore::of(co1.shape.as_ref(), &swept_poses));
                if let Some(core) = axion_core_fraction(
                    dispatcher,
                    hooks,
                    bodies,
                    colliders,
                    cores,
                    *ch1,
                    ch2,
                    co2,
                    rb2,
                    fraction,
                    linear_slop,
                ) {
                    fraction = core.fraction;
                    brake = core.brake;
                }
            }
        };

        match targets {
            CcdTargets::FixedList(fixed) => {
                for (ch2, aabb2) in fixed {
                    if aabb2.intersects(&swept_aabb) {
                        handle_candidate(*ch2, &colliders[*ch2]);
                    }
                }
            }
            CcdTargets::FullBvh(bvh) => {
                for (ch2, co2) in intersect_swept_aabb(bvh, colliders, swept_aabb) {
                    handle_candidate(ch2, co2);
                }
            }
        }
    }

    BodyContinuousResult {
        handle,
        fraction,
        pseudo_hits,
        brake,
    }
}

/// Fake hook that simply detects if hooks are enabled during CCD.
///
/// This lets us know if another pass is needed when the hooks are non-sync.
#[cfg(all(feature = "parallel", feature = "unsync-callbacks"))]
#[derive(Default)]
struct HookProbe(core::sync::atomic::AtomicBool);

#[cfg(all(feature = "parallel", feature = "unsync-callbacks"))]
impl PhysicsHooks for HookProbe {
    fn filter_contact_pair(
        &self,
        _: &crate::pipeline::PairFilterContext,
    ) -> Option<crate::geometry::SolverFlags> {
        self.0.store(true, core::sync::atomic::Ordering::Relaxed);
        // Irrelevant: reaching this discards the whole pass in favour of the serial redo.
        Some(crate::geometry::SolverFlags::COMPUTE_IMPULSES)
    }

    // AXION (P8): same reason.
    fn axion_keep_sweep_hit(&self, _: &AxionSweepHit) -> bool {
        self.0.store(true, core::sync::atomic::Ordering::Relaxed);
        true
    }
}

/// Maps `f` (typically an expensive time-of-impact computation) over the given body handles,
/// in parallel when the `parallel` feature is enabled.
///
/// `f` takes the hooks rather than capturing them, so that a non-`Sync` build can hand the
/// workers a stand-in and keep the user's callback on this thread.
#[cfg(feature = "parallel")]
pub(super) fn map_bodies_parallel<T: Send>(
    handles: &[RigidBodyHandle],
    hooks: &dyn PhysicsHooks,
    f: impl Fn(RigidBodyHandle, &dyn PhysicsHooks) -> T + Sync + Send,
) -> Vec<T> {
    // Below a few dozen bodies the rayon fan-out (pool wake + join) costs more
    // than the sweeps themselves.
    let map_with = |hooks: &(dyn PhysicsHooks + Sync)| {
        if handles.len() >= 64 {
            use rayon::prelude::*;
            return handles.par_iter().map(|h| f(*h, hooks)).collect();
        }
        handles.iter().map(|h| f(*h, hooks)).collect()
    };

    #[cfg(not(feature = "unsync-callbacks"))]
    return map_with(hooks);

    #[cfg(feature = "unsync-callbacks")]
    {
        let probe = HookProbe::default();
        let swept = map_with(&probe);
        if !probe.0.load(core::sync::atomic::Ordering::Relaxed) {
            // No sweep met a hook-flagged pair, so the stand-in answered nothing.
            return swept;
        }
        // One did: redo on this thread with the real hooks. Sweeps only read the body and
        // collider sets and return their result — the caller applies it — so throwing the
        // first pass away is free of side effects.
        drop(swept);
        handles.iter().map(|h| f(*h, hooks)).collect()
    }
}

/// Serial fallback for non-`parallel` builds. Keeps the same shape as the parallel one so
/// both call sites read alike; nothing here needs the hooks to be `Sync`.
#[cfg(not(feature = "parallel"))]
pub(super) fn map_bodies_parallel<T>(
    handles: &[RigidBodyHandle],
    hooks: &dyn PhysicsHooks,
    f: impl Fn(RigidBodyHandle, &dyn PhysicsHooks) -> T,
) -> Vec<T> {
    handles.iter().map(|h| f(*h, hooks)).collect()
}

// AXION (P10, T-1605).
#[cfg(test)]
mod axion_core_tests {
    use super::*;
    use crate::dynamics::RigidBodyBuilder;
    use crate::geometry::{ColliderBuilder, SharedShape};
    use crate::math::Rotation;
    use parry::query::DefaultQueryDispatcher;

    const SLOP: Real = 0.005;

    fn at(x: Real, y: Real, z: Real) -> Pose {
        Pose::from_translation(Vector::new(x, y, z))
    }

    fn core_of(shape: &dyn Shape, start: Pose, end: Pose) -> AxionCore<'_> {
        let swept = SweptPoses {
            start,
            end,
            local_com: Vector::ZERO,
        };
        AxionCore::of(shape, &swept).pop().expect("a core")
    }

    #[test]
    fn the_inner_radius_is_that_of_the_ball_that_fits() {
        let radius = |shape: SharedShape| {
            axion_inner_radius(shape.as_ref(), shape.mass_properties(1.0).local_com)
        };
        let near = |a: Real, b: Real| assert!((a - b).abs() < 1.0e-4, "{a} for {b}");
        near(radius(SharedShape::cuboid(1.0, 0.1, 0.5)), 0.1);
        near(radius(SharedShape::ball(0.3)), 0.3);
        near(radius(SharedShape::capsule_y(1.0, 0.4)), 0.4);
        // Flat, then long.
        near(radius(SharedShape::cylinder(0.2, 1.0)), 0.2);
        near(radius(SharedShape::cylinder(2.0, 0.6)), 0.6);
        // A right tetrahedron: its centroid is at a quarter of each edge.
        let hull = SharedShape::convex_hull(&[
            Vector::ZERO,
            Vector::new(1.0, 0.0, 0.0),
            Vector::new(0.0, 1.0, 0.0),
            Vector::new(0.0, 0.0, 1.0),
        ]);
        near(radius(hull.expect("a hull")), 0.25 / Real::sqrt(3.0));
    }

    #[test]
    fn the_core_meets_every_kind_of_target_at_the_same_place() {
        // A cube whose face touches the plane y = 0, going down by one unit.
        let cube = SharedShape::cuboid(0.5, 0.5, 0.5);
        let core = core_of(cube.as_ref(), at(0.0, 0.5, 0.0), at(0.0, -0.5, 0.0));
        let targets = [
            (
                "cuboid",
                at(0.0, -1.0, 0.0),
                SharedShape::cuboid(5.0, 1.0, 5.0),
            ),
            (
                "compound",
                Pose::IDENTITY,
                SharedShape::compound(vec![(
                    at(0.0, -1.0, 0.0),
                    SharedShape::cuboid(5.0, 1.0, 5.0),
                )]),
            ),
            (
                "cylinder",
                at(0.0, -1.0, 0.0),
                SharedShape::cylinder(1.0, 5.0),
            ),
        ];
        for (name, pose, shape) in targets {
            let (fraction, normal, _) = core
                .impact(
                    &DefaultQueryDispatcher,
                    shape.as_ref(),
                    &pose,
                    &core.start,
                    1.0,
                    SLOP,
                )
                .unwrap_or_else(|| panic!("{name} is crossed"));
            // The first ball has a radius of 0.375.
            assert!((fraction - 0.125).abs() < 0.01, "{name}: {fraction}");
            assert!(normal.y > 0.999, "{name}: {normal:?}");
        }
    }

    #[test]
    fn a_core_turns_with_the_body_around_its_centre_of_mass() {
        let shape = SharedShape::compound(vec![(
            at(2.0, 0.0, 0.0),
            SharedShape::cuboid(0.5, 0.5, 0.5),
        )]);
        let quarter = Rotation::from_rotation_z(core::f32::consts::FRAC_PI_2 as Real);
        let end = Pose::from_parts(Vector::new(0.0, 4.0, 0.0), quarter);
        let core = core_of(shape.as_ref(), Pose::IDENTITY, end);
        let half = Sweep::from_poses(&core.start, &core.end, core.local_com).transform_at(0.5);
        let side = 2.0 * Real::sqrt(0.5);
        let gap = half.transform_point(core.centroid) - Vector::new(side, 2.0 + side, 0.0);
        assert!(gap.length() < 1.0e-4, "{gap:?}");
    }

    /// Sweeps two half cubes held one unit either side of their centre of mass, already against `targets`, down by one unit.
    fn sweep(targets: Vec<(RigidBodyBuilder, ColliderBuilder)>) -> BodyContinuousResult {
        let (mut bodies, mut colliders) = (RigidBodySet::new(), ColliderSet::new());
        let list: Vec<_> = targets
            .into_iter()
            .map(|(body, collider)| {
                let body = bodies.insert(body);
                let handle = colliders.insert_with_parent(collider, body, &mut bodies);
                let co = &colliders[handle];
                (handle, co.compute_aabb().loosened(0.1))
            })
            .collect();
        let body = bodies.insert(
            RigidBodyBuilder::dynamic()
                .translation(Vector::new(0.0, 0.5, 0.0))
                .ccd_enabled(true),
        );
        for x in [-1.0, 1.0] {
            colliders.insert_with_parent(
                ColliderBuilder::cuboid(0.5, 0.5, 0.5).translation(Vector::new(x, 0.0, 0.0)),
                body,
                &mut bodies,
            );
        }
        bodies[body].recompute_mass_properties_from_colliders(&colliders);
        sweep_fast_body(
            body,
            &bodies,
            &colliders,
            at(0.0, -0.5, 0.0),
            CcdTargets::FixedList(&list),
            &DefaultQueryDispatcher,
            &(),
            1.0 / 60.0,
            SLOP,
            PseudoHitMode::Ignore,
        )
    }

    /// A box of half-extent 0.4 whose top is at `top`, under the half at `x`.
    fn block(x: Real, top: Real) -> ColliderBuilder {
        ColliderBuilder::cuboid(0.4, 0.4, 0.4).translation(Vector::new(x, top - 0.4, 0.0))
    }

    #[test]
    fn the_brake_says_where_the_core_was_and_how_the_target_moves() {
        let lift = RigidBodyBuilder::kinematic_velocity_based().linvel(Vector::new(0.0, 6.0, 0.0));
        let hit = sweep(vec![(lift, block(1.0, 0.0))]);
        let brake = hit.brake.expect("a core impact");
        assert!((hit.fraction - 0.125).abs() < 0.01, "{}", hit.fraction);
        assert!((brake.normal - Vector::Y).length() < 1.0e-3);
        assert!(
            (brake.lever - Vector::X).length() < 1.0e-3,
            "{:?}",
            brake.lever
        );
        assert_eq!(brake.target_vel, Vector::new(0.0, 6.0, 0.0));
    }

    #[test]
    fn an_earlier_plain_impact_takes_the_brake_away() {
        // The left half is stopped by its core at 0.125, then the right one by its face at 0.05.
        let hit = sweep(vec![
            (RigidBodyBuilder::fixed(), block(-1.0, 0.0)),
            (RigidBodyBuilder::fixed(), block(1.0, -0.05)),
        ]);
        assert!((hit.fraction - 0.05).abs() < 0.01, "{}", hit.fraction);
        assert!(hit.brake.is_none());
    }
}
