//! Les jointures d'un engin : les faces qu'une de ses pièces cache à une autre (C-31, ADR-202 D7, amendement A438).
//!
//! Un corps est fait de pièces convexes : plusieurs colliders posés bout à bout, ou les morceaux d'un collider que le refit
//! a taillé (ADR-238 D1). Rapier teste chaque pièce seule : la face par où deux pièces se touchent est pour lui une vraie
//! face. Un obstacle qui frôle un flanc y butait à chaque jointure, et le choc poussait la tôle le long d'elle-même : un creux
//! que rien ne montre (recette de M6, 2026-12-31 : la coque de 60 m, la berline sous le char).
//!
//! C'est le défaut des tuiles du sol ([`super::solids`]), et la même règle : avant le solveur, un point de contact est retiré
//! si sa normale penche vers une face cachée qui passe par lui. Ici les pièces sont des convexes quelconques, dans un repère
//! qui tourne, et leur auteur les pose à quelques centimètres près : la sonde va plus loin devant la face.
//!
//! Une plaque mince posée devant une pièce ne la cache pas : l'obstacle qui l'a traversée serait repoussé vers la pièce, et
//! n'aurait plus rien pour l'arrêter. Une pièce n'en cache une autre que là où l'on sort d'elle par le côté, pas droit devant.
//!
//! La collision continue juge ses impacts de même ([`sweep_on_seam`]), sur toute la part de la face que l'obstacle atteint :
//! elle ne rend qu'un point, là où un contact en a plusieurs.
//!
//! Dans le doute, le contact demeure : une forme ronde n'a pas de face, et une pièce qui ne heurterait pas l'obstacle — un
//! capteur, un autre groupe, une bande de chenille que le sol traverse (ADR-217 D5) — ne cache rien.

use std::collections::HashMap;

use ax_math::Vec3;
use rapier3d::parry::bounding_volume::{Aabb, BoundingVolume};
use rapier3d::parry::shape::{Shape, TypedShape};
use rapier3d::prelude::{
    ActiveHooks, AxionSweepHit, Collider, ColliderHandle, ColliderSet, ContactModificationContext,
    Pose, RigidBody, RigidBodyHandle, RigidBodySet,
};

use super::solids::{WorldSolids, LEAN, PROBE};
use super::{surfaces, PhysicsWorld};

/// Devant une face, la distance à laquelle on cherche la pièce qui la cache, en blocs : deux colliders voisins d'un modèle
/// laissent souvent quelques centimètres entre eux, où aucun obstacle n'entre.
const REACH: f32 = 1.0 / 16.0;
/// Le retrait de la sonde depuis les bords de la face, en blocs : le bord d'une face cachée est caché, même si la pièce
/// voisine est plus étroite de quelques centimètres.
const INSET: f32 = 1.0 / 32.0;
/// La tolérance, en blocs, sur la place d'un point de contact par rapport à la face qui le porte ; et le retrait de la sonde
/// pour une normale qui penche à peine : elle porte le corps, et seule une voisine à fleur le porterait à sa place.
const TOUCH: f32 = 1.0 / 128.0;
/// Le cosinus de 60° : deux directions plus proches que cela sont la même, pour ce module.
const SAME_WAY: f32 = 0.5;
/// Le plus de coins d'une part de face jugée d'un bloc par la collision continue.
const MOST_CORNERS: usize = 16;

/// Une pièce convexe d'un collider : sa forme, sa pose dans le monde.
struct Piece<'a> {
    shape: &'a dyn Shape,
    pose: Pose,
}

/// Une face plane d'une pièce, dans le repère de celle-ci.
struct Face<'a> {
    normal: Vec3,
    corners: Corners<'a>,
}

enum Corners<'a> {
    Boxed([Vec3; 4]),
    Hull {
        points: &'a [Vec3],
        ranks: &'a [u32],
    },
}

impl Face<'_> {
    fn count(&self) -> usize {
        match &self.corners {
            Corners::Boxed(corners) => corners.len(),
            Corners::Hull { ranks, .. } => ranks.len(),
        }
    }

    fn corner(&self, index: usize) -> Vec3 {
        match &self.corners {
            Corners::Boxed(corners) => corners[index],
            Corners::Hull { points, ranks } => points[ranks[index] as usize],
        }
    }

    /// Les coins de la part de la face que contient `bounds`, et leur nombre : zéro si elle n'en contient rien, ou si la face a
    /// trop de coins pour être jugée.
    fn within(&self, bounds: &Aabb) -> ([Vec3; MOST_CORNERS], usize) {
        let mut kept = [Vec3::ZERO; MOST_CORNERS];
        let mut count = self.count();
        if count > MOST_CORNERS {
            return (kept, 0);
        }
        for (index, corner) in kept.iter_mut().enumerate().take(count) {
            *corner = self.corner(index);
        }
        for axis in 0..3 {
            for (side, limit) in [(1.0, bounds.maxs[axis]), (-1.0, -bounds.mins[axis])] {
                let (from, many) = (kept, count);
                count = 0;
                for index in 0..many {
                    let (a, b) = (from[index], from[(index + 1) % many]);
                    let (out_a, out_b) = (side * a[axis] - limit, side * b[axis] - limit);
                    let crossing = (out_a < 0.0 && out_b > 0.0) || (out_a > 0.0 && out_b < 0.0);
                    let cut = crossing.then(|| a + (b - a) * (out_a / (out_a - out_b)));
                    for corner in (out_a <= 0.0).then_some(a).into_iter().chain(cut) {
                        if count == MOST_CORNERS {
                            return (kept, 0);
                        }
                        kept[count] = corner;
                        count += 1;
                    }
                }
            }
        }
        (kept, count)
    }

    /// Le point d'où sonder devant la face : `point` ramené sur elle, à `inset` de ses bords ou en son milieu si elle est
    /// plus étroite ; `None` si elle ne passe pas par `point`.
    fn probe(&self, point: Vec3, inset: f32) -> Option<Vec3> {
        let count = self.count();
        if count < 3 || self.normal.dot(point - self.corner(0)).abs() > TOUCH {
            return None;
        }
        let middle = (0..count).fold(Vec3::ZERO, |sum, i| sum + self.corner(i)) / count as f32;
        let mut inside = point - self.normal * self.normal.dot(point - self.corner(0));
        for index in 0..count {
            let from = self.corner(index);
            let along = self.corner((index + 1) % count) - from;
            let across = self.normal.cross(along).normalize_or_zero();
            let room = across.dot(middle - from);
            let (across, room) = if room < 0.0 {
                (-across, -room)
            } else {
                (across, room)
            };
            if across.dot(point - from) < -TOUCH {
                return None;
            }
            let short = inset.min(room) - across.dot(inside - from);
            if short > 0.0 {
                inside += across * short;
            }
        }
        Some(inside)
    }
}

/// Vrai si `judge` retient l'une des faces planes de `shape` dont `wanted` veut la normale. Une forme ronde n'en a pas.
fn any_face(
    shape: &dyn Shape,
    wanted: impl Fn(Vec3) -> bool,
    mut judge: impl FnMut(&Face) -> bool,
) -> bool {
    match shape.as_typed_shape() {
        TypedShape::Cuboid(cuboid) => {
            let half = cuboid.half_extents;
            (0..6).any(|rank| {
                let (axis, side) = (rank / 2, if rank % 2 == 0 { -1.0 } else { 1.0 });
                let (u, v) = ((axis + 1) % 3, (axis + 2) % 3);
                let mut outward = Vec3::ZERO;
                outward[axis] = side;
                if !wanted(outward) {
                    return false;
                }
                let corners = [(-1.0, -1.0), (1.0, -1.0), (1.0, 1.0), (-1.0, 1.0)].map(|(a, b)| {
                    let mut corner = Vec3::ZERO;
                    corner[axis] = half[axis] * side;
                    corner[u] = half[u] * a;
                    corner[v] = half[v] * b;
                    corner
                });
                judge(&Face {
                    normal: outward,
                    corners: Corners::Boxed(corners),
                })
            })
        }
        TypedShape::ConvexPolyhedron(hull) => hull.faces().iter().any(|face| {
            let first = face.first_vertex_or_edge as usize;
            let ranks =
                &hull.vertices_adj_to_face()[first..first + face.num_vertices_or_edges as usize];
            wanted(face.normal)
                && judge(&Face {
                    normal: face.normal,
                    corners: Corners::Hull {
                        points: hull.points(),
                        ranks,
                    },
                })
        }),
        _ => false,
    }
}

/// Vrai si une pièce, dans son repère, cache la face devant laquelle est `point`, de normale `ahead` : elle le contient, et sa
/// surface la plus proche de lui n'est pas droit devant.
fn hides(shape: &dyn Shape, point: Vec3, ahead: Vec3) -> bool {
    let way_out = match shape.as_typed_shape() {
        TypedShape::Cuboid(cuboid) => {
            let depth = cuboid.half_extents - point.abs();
            if depth.min_element() < 0.0 {
                return false;
            }
            let axis = depth.min_position();
            let mut way = Vec3::ZERO;
            way[axis] = point[axis].signum();
            way
        }
        TypedShape::ConvexPolyhedron(hull) => {
            let (mut nearest, mut way) = (f32::NEG_INFINITY, Vec3::ZERO);
            for face in hull.faces() {
                let on_face = hull.vertices_adj_to_face()[face.first_vertex_or_edge as usize];
                let out = face.normal.dot(point - hull.points()[on_face as usize]);
                if out > 0.0 {
                    return false;
                }
                if out > nearest {
                    (nearest, way) = (out, face.normal);
                }
            }
            way
        }
        _ => {
            let surface = shape.project_local_point(point, false);
            if !surface.is_inside {
                return false;
            }
            (surface.point - point).normalize_or_zero()
        }
    };
    way_out.dot(ahead) <= SAME_WAY
}

/// Les pièces d'un collider dont la boîte contient `world`.
fn pieces_around(collider: &Collider, world: Vec3) -> impl Iterator<Item = Piece<'_>> {
    let compound = collider.shape().as_compound();
    let local = collider.position().inverse_transform_point(world);
    let parts = compound
        .filter(|compound| compound.local_aabb().contains_local_point(local))
        .into_iter()
        .flat_map(move |compound| {
            compound
                .shapes()
                .iter()
                .zip(compound.aabbs())
                .filter(move |(_, bounds)| bounds.contains_local_point(local))
                .map(|((pose, shape), _)| (*pose, shape.as_ref()))
        });
    let whole = compound
        .is_none()
        .then(|| (Pose::IDENTITY, collider.shape()));
    whole.into_iter().chain(parts).map(|(pose, shape)| Piece {
        shape,
        pose: *collider.position() * pose,
    })
}

/// La pièce heurtée d'un corps qui en a plusieurs.
struct Struck<'a> {
    handle: ColliderHandle,
    body: &'a RigidBody,
    colliders: &'a ColliderSet,
    piece: Piece<'a>,
}

impl<'a> Struck<'a> {
    /// La pièce de rang `rank` d'un collider, si son corps en a plusieurs et n'est pas une tuile du monde.
    fn of(
        tiles: &WorldSolids,
        bodies: &'a RigidBodySet,
        colliders: &'a ColliderSet,
        handle: ColliderHandle,
        rank: usize,
    ) -> Option<Self> {
        let collider = colliders.get(handle)?;
        let body = bodies.get(collider.parent()?)?;
        let compound = collider.shape().as_compound();
        if (body.colliders().len() < 2 && compound.is_none()) || tiles.section_of(handle).is_some()
        {
            return None;
        }
        let (pose, shape) = match compound {
            Some(compound) => {
                let (pose, shape) = compound.shapes().get(rank)?;
                (*pose, shape.as_ref())
            }
            None => (Pose::IDENTITY, collider.shape()),
        };
        Some(Self {
            handle,
            body,
            colliders,
            piece: Piece {
                shape,
                pose: *collider.position() * pose,
            },
        })
    }

    /// Vrai si une autre pièce de ce corps, que `foe` heurte aussi, cache la face `face` au point `probe` de celle-ci. Convexe,
    /// la pièce elle-même ne contient jamais ce qui est devant sa face.
    fn covered(
        &self,
        ground_free: &HashMap<ColliderHandle, surfaces::GroundFreeHook>,
        foe: &Collider,
        face: &Face,
        probe: Vec3,
    ) -> bool {
        let pose = self.piece.pose;
        let world = pose.transform_point(probe + face.normal * REACH);
        let ahead = pose.rotation * face.normal;
        self.body.colliders().iter().any(|&handle| {
            let Some(collider) = self.colliders.get(handle) else {
                return false;
            };
            let struck_too = handle == self.handle
                || (!collider.is_sensor()
                    && collider.is_enabled()
                    && !ground_free.contains_key(&handle)
                    && collider.collision_groups().test(foe.collision_groups()));
            struck_too
                && pieces_around(collider, world).any(|piece| {
                    hides(
                        piece.shape,
                        piece.pose.inverse_transform_point(world),
                        piece.pose.rotation.inverse() * ahead,
                    )
                })
        })
    }
}

/// Retire les points de contact posés sur une face qu'une autre pièce du même corps cache.
pub(super) fn drop_seam_contacts(
    tiles: &WorldSolids,
    ground_free: &HashMap<ColliderHandle, surfaces::GroundFreeHook>,
    context: &mut ContactModificationContext,
) {
    let ranks = [context.manifold.subshape1, context.manifold.subshape2];
    let pair = [context.collider1, context.collider2];
    for side in 0..2 {
        let (bodies, colliders) = (context.bodies, context.colliders);
        let Some(struck) = Struck::of(tiles, bodies, colliders, pair[side], ranks[side] as usize)
        else {
            continue;
        };
        let Some(foe) = colliders.get(pair[1 - side]) else {
            continue;
        };
        // La normale va du premier collider au second : sortante pour l'un, entrante pour l'autre.
        let outward = if side == 0 {
            *context.normal
        } else {
            -*context.normal
        };
        let pose = struck.piece.pose;
        let normal = pose.rotation.inverse() * outward;
        let mut points = core::mem::take(context.solver_contacts);
        points.retain(|contact| {
            // Dans le crochet, les ancres sont les points du monde.
            let world = if side == 0 {
                contact.anchor1
            } else {
                contact.anchor2
            };
            let point = pose.inverse_transform_point(world);
            let leaning = |outward: Vec3| outward.dot(normal) > LEAN;
            !any_face(struck.piece.shape, leaning, |face| {
                let inset = if face.normal.dot(normal) > SAME_WAY {
                    INSET
                } else {
                    TOUCH
                };
                face.probe(point, inset)
                    .is_some_and(|probe| struck.covered(ground_free, foe, face, probe))
            })
        });
        *context.solver_contacts = points;
    }
}

/// Un impact de la collision continue, vu de l'une de ses deux pièces, dans le repère de celle-ci.
struct Swept<'a> {
    struck: Struck<'a>,
    foe: &'a Collider,
    foe_shape: &'a dyn Shape,
    /// Les poses de l'autre pièce au début du pas, à l'impact et à la fin.
    foe_poses: [Pose; 3],
    point: Vec3,
    /// La direction de l'autre pièce, à l'impact.
    outward: Vec3,
    /// Le chemin du point de l'autre pièce sur tout le pas.
    slide: Vec3,
    /// La distance sous laquelle le balayage tient les deux pièces pour déjà en contact.
    reach: f32,
}

impl Swept<'_> {
    /// Vrai si l'impact est sur une jointure. La règle est celle des tuiles ([`WorldSolids::sweep_buried`]) : l'autre pièce
    /// traverse une face cachée, ou elle touchait déjà, avant le pas, les faces libres qui bordent la jointure ; et d'ici la
    /// fin du pas elle ne s'enfonce dans aucune de celles-ci.
    fn on_seam(&self, ground_free: &HashMap<ColliderHandle, surfaces::GroundFreeHook>) -> bool {
        let [start, impact, end] = &self.foe_poses;
        let ahead = self
            .foe_shape
            .compute_aabb(impact)
            .merged(&self.foe_shape.compute_aabb(end))
            .loosened(TOUCH);
        let hidden = |face: &Face| {
            let (corners, count) = face.within(&ahead);
            let middle = corners[..count].iter().sum::<Vec3>() / count.max(1) as f32;
            count > 0
                && corners[..count].iter().chain([&middle]).all(|corner| {
                    face.probe(*corner, INSET).is_some_and(|probe| {
                        self.struck.covered(ground_free, self.foe, face, probe)
                    })
                })
        };
        let already_on = |face: &Face| {
            self.foe_shape.as_support_map().is_some_and(|foe| {
                let nearest = foe.support_point(start, -face.normal);
                face.normal.dot(nearest - face.corner(0)) <= self.reach
            })
        };
        let (mut seam, mut through, mut open, mut touching) = (false, false, false, true);
        let sinks = any_face(
            self.struck.piece.shape,
            |_| true,
            |face| {
                if face.probe(self.point, 0.0).is_none() {
                    return false;
                }
                let lean = face.normal.dot(self.outward);
                if hidden(face) {
                    seam = true;
                    through |= lean > LEAN;
                    return false;
                }
                if lean > -LEAN {
                    open = true;
                    touching &= already_on(face);
                }
                face.normal.dot(self.slide) < -PROBE
            },
        );
        !sinks && seam && (through || (open && touching))
    }
}

/// Vrai si la collision continue arrêterait un corps sur une jointure : celle de la cible, ou la sienne.
pub(super) fn sweep_on_seam(
    tiles: &WorldSolids,
    ground_free: &HashMap<ColliderHandle, surfaces::GroundFreeHook>,
    hit: &AxionSweepHit,
) -> bool {
    let Some(mover) = &hit.mover_piece else {
        return false;
    };
    let struck = |handle, rank| Struck::of(tiles, hit.bodies, hit.colliders, handle, rank);
    let (target, moving) = (
        struck(hit.target, hit.target_piece),
        struck(hit.mover, mover.rank),
    );
    if target.is_none() && moving.is_none() {
        return false;
    }
    let (Some(target_collider), Some(mover_collider)) =
        (hit.colliders.get(hit.target), hit.colliders.get(hit.mover))
    else {
        return false;
    };
    // Le balayage tient la cible à sa pose de fin de pas.
    let held = hit.target_pose;
    let before = target_collider
        .parent()
        .and_then(|body| hit.bodies.get(body))
        .filter(|_| hit.target_moves)
        .map_or(held, |body| {
            *body.position() * body.next_position().inverse() * held
        });
    let on_target = target.is_some_and(|struck| {
        let turn = held.rotation.inverse();
        Swept {
            struck,
            foe: mover_collider,
            foe_shape: mover.shape,
            foe_poses: [
                before.inv_mul(&mover.start),
                held.inv_mul(&mover.impact),
                held.inv_mul(&mover.end),
            ],
            point: held.inverse_transform_point(hit.point),
            outward: turn * hit.normal,
            slide: turn * hit.slide,
            reach: hit.reach,
        }
        .on_seam(ground_free)
    });
    on_target
        || moving.is_some_and(|struck| {
            let turn = mover.impact.rotation.inverse();
            Swept {
                struck,
                foe: target_collider,
                foe_shape: hit.target_shape,
                foe_poses: [
                    mover.start.inv_mul(&before),
                    mover.impact.inv_mul(&held),
                    mover.end.inv_mul(&held),
                ],
                point: mover.impact.inverse_transform_point(hit.point),
                outward: turn * -hit.normal,
                slide: turn * -hit.slide,
                reach: hit.reach,
            }
            .on_seam(ground_free)
        })
}

impl PhysicsWorld {
    /// Fait juger les contacts des colliders d'un corps fait de plusieurs pièces. Un corps d'une seule pièce n'a pas de
    /// jointure, et n'en paie rien.
    pub(super) fn judge_seams(&mut self, body: RigidBodyHandle) {
        let Some(body) = self.inner.bodies.get(body) else {
            return;
        };
        let colliders = body.colliders();
        let several = colliders.len() > 1
            || colliders
                .iter()
                .filter_map(|handle| self.inner.colliders.get(*handle))
                .any(|collider| collider.shape().as_compound().is_some());
        if !several {
            return;
        }
        for handle in colliders {
            if let Some(collider) = self.inner.colliders.get_mut(*handle) {
                collider.set_active_hooks(
                    collider.active_hooks() | ActiveHooks::MODIFY_SOLVER_CONTACTS,
                );
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::body::{BodyCollider, BodyId, BodyKind, CompoundPart, ContactMaterial};
    use crate::{CollisionGroups, PhysicsConfig};
    use ax_math::Quat;
    use rapier3d::prelude::{AxionSweptPiece, PhysicsHooks};

    const TICK: f32 = 1.0 / 20.0;

    fn boite(half: [f32; 3], at: Vec3) -> BodyCollider {
        BodyCollider {
            shape: crate::Shape::Cuboid { half_extents: half },
            density: 100.0,
            material: ContactMaterial {
                friction: 0.0,
                ..ContactMaterial::default()
            },
            translation: at,
            rotation: Quat::IDENTITY,
        }
    }

    fn monde() -> PhysicsWorld {
        let mut config = PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration valide");
        config.gravity = Vec3::ZERO;
        PhysicsWorld::new(config)
    }

    fn vitesse(world: &PhysicsWorld, id: BodyId) -> Vec3 {
        world.inner.bodies.get(id.handle()).expect("corps").linvel()
    }

    /// Un corps de deux boîtes qui avance vers +z à 3 m/s dans un monde où tout est tourné de `tour`, contre un poteau fixe d'un
    /// mètre de côté posé en `poteau`. La vitesse du corps le long de son axe, après 10 ticks : le poteau créé avant lui, puis
    /// après, ce qui échange les deux côtés de leurs contacts.
    fn heurte(
        pieces: &[BodyCollider],
        poteau: Vec3,
        tour: Quat,
        regle: impl Fn(&mut PhysicsWorld, BodyId),
    ) -> [f32; 2] {
        [true, false].map(|poteau_avant| {
            let mut world = monde();
            let poser = |world: &mut PhysicsWorld| {
                world
                    .add_assembly(
                        BodyKind::Static,
                        tour * poteau,
                        tour,
                        &[boite([0.5; 3], Vec3::ZERO)],
                    )
                    .expect("poteau");
            };
            if poteau_avant {
                poser(&mut world);
            }
            let corps = world
                .add_assembly(BodyKind::Dynamic, Vec3::ZERO, tour, pieces)
                .expect("corps");
            if !poteau_avant {
                poser(&mut world);
            }
            regle(&mut world, corps);
            world
                .inner
                .bodies
                .get_mut(corps.handle())
                .expect("corps")
                .set_linvel(tour * Vec3::new(0.0, 0.0, 3.0), true);
            for _ in 0..10 {
                world.advance(TICK);
            }
            (tour.inverse() * vitesse(&world, corps)).z
        })
    }

    /// Vrai si le corps a passé son chemin, dans les deux ordres ; faux s'il a été arrêté dans les deux.
    fn passe(reste: [f32; 2]) -> bool {
        assert!(
            reste.iter().all(|v| *v > 2.9) || reste.iter().all(|v| *v < 1.0),
            "ni passé, ni arrêté, ou selon l'ordre : {reste:?} m/s"
        );
        reste[0] > 2.9
    }

    fn libre(_: &mut PhysicsWorld, _: BodyId) {}

    /// Le poteau entre de 2 cm dans le flanc et dépasse de 5 mm la jointure de `z = 0`, devant la pièce arrière.
    const FROLE: Vec3 = Vec3::new(1.0 - 0.02 + 0.5, 0.0, 0.5 - 0.005);

    fn deux(ecart: f32) -> [BodyCollider; 2] {
        [
            boite([1.0, 1.0, 2.0], Vec3::new(0.0, 0.0, -2.0 - ecart * 0.5)),
            boite([1.0, 1.0, 2.0], Vec3::new(0.0, 0.0, 2.0 + ecart * 0.5)),
        ]
    }

    #[test]
    fn t1756_la_jointure_n_arrete_rien_dans_tous_les_reperes() {
        for tour in [
            Quat::IDENTITY,
            Quat::from_rotation_y(0.7),
            Quat::from_rotation_x(-1.1) * Quat::from_rotation_z(0.4),
        ] {
            for ecart in [0.0, 0.04] {
                let poteau = FROLE - Vec3::new(0.0, 0.0, ecart * 0.5);
                let reste = heurte(&deux(ecart), poteau, tour, libre);
                assert!(passe(reste), "écart {ecart}, {tour} : {reste:?} m/s");
            }
        }
    }

    // Une fente où l'obstacle tient n'est pas une jointure.
    #[test]
    fn t1756_une_fente_large_arrete_toujours() {
        let reste = heurte(
            &deux(0.3),
            FROLE - Vec3::new(0.0, 0.0, 0.15),
            Quat::IDENTITY,
            libre,
        );
        assert!(!passe(reste), "la fente de 30 cm : {reste:?} m/s");
    }

    // La cabine dépasse le capot : la part de sa face avant que le capot ne couvre pas arrête l'obstacle.
    #[test]
    fn t1756_une_marche_arrete_toujours() {
        let pieces = [
            boite([1.0, 1.0, 2.0], Vec3::new(0.0, 0.0, -2.0)),
            boite([1.0, 0.5, 2.0], Vec3::new(0.0, -0.5, 2.0)),
        ];
        for haut in [0.55, 0.9] {
            let reste = heurte(
                &pieces,
                Vec3::new(0.0, haut + 0.5, 0.5 - 0.005),
                Quat::IDENTITY,
                libre,
            );
            assert!(!passe(reste), "à {haut} m, la marche : {reste:?} m/s");
        }
    }

    /// Les points de contact que le solveur a reçus d'un collider du corps contre le poteau, après un pas.
    fn points_tenus(pieces: &[BodyCollider], poteau: Vec3, demi: [f32; 3], rang: usize) -> usize {
        let mut world = monde();
        world
            .add_assembly(
                BodyKind::Static,
                poteau,
                Quat::IDENTITY,
                &[boite(demi, Vec3::ZERO)],
            )
            .expect("poteau");
        let corps = world
            .add_assembly(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, pieces)
            .expect("corps");
        world.advance(1.0 / 60.0);
        let collider = world
            .inner
            .bodies
            .get(corps.handle())
            .expect("corps")
            .colliders()[rang];
        world
            .inner
            .narrow_phase
            .contact_pairs_with(collider)
            .flat_map(|pair| pair.manifolds.iter())
            .map(|manifold| manifold.data.solver_contacts.len())
            .sum()
    }

    // Une plaque mince ne cache pas la pièce qu'elle couvre : ce qui l'a traversée est encore arrêté.
    #[test]
    fn t1756_une_plaque_mince_ne_cache_pas_ce_qu_elle_couvre() {
        let couvert = |epaisseur: f32| {
            [
                boite([1.0, 1.0, 2.0], Vec3::new(0.0, 0.0, -2.0)),
                boite(
                    [1.0, 1.0, epaisseur * 0.5],
                    Vec3::new(0.0, 0.0, epaisseur * 0.5),
                ),
            ]
        };
        let pointe = [0.02, 0.02, 0.02];
        let enfoncee = Vec3::new(0.0, 0.0, 0.015);
        assert!(points_tenus(&couvert(0.1), enfoncee, pointe, 0) > 0);
        // Au ras du flanc, on sort d'une pièce longue par le côté : c'est une jointure.
        let flanc = Vec3::new(1.0, 0.0, 0.015);
        assert_eq!(points_tenus(&couvert(2.0), flanc, pointe, 0), 0);
        assert!(points_tenus(&couvert(2.0), flanc, pointe, 1) > 0);
    }

    // Un engin un peu penché garde son appui au bord d'une pièce, si la voisine est plus haute qu'elle.
    #[test]
    fn t1756_un_appui_qui_penche_a_peine_demeure() {
        let pieces = |plus_haut: f32, penche: f32| {
            [
                boite([1.0, 0.5, 1.0], Vec3::new(0.0, 0.5, -1.0)),
                boite([1.0, 0.5, 1.0], Vec3::new(0.0, 0.5 + plus_haut, 1.0)),
            ]
            .map(|piece| {
                let penche = Quat::from_rotation_x(penche);
                BodyCollider {
                    translation: penche * piece.translation,
                    rotation: penche,
                    ..piece
                }
            })
        };
        let arete = Vec3::new(0.0, -0.5 + 0.004, 0.0);
        assert!(points_tenus(&pieces(0.02, 0.05), arete, [4.0, 0.5, 0.01], 0) > 0);
        assert!(points_tenus(&pieces(0.0, 0.05), arete, [4.0, 0.5, 0.01], 1) > 0);
        // Un sol large sous le bord : sa normale à lui, qui penche vers la voisine.
        for penche in [0.05, 0.3] {
            let sol = arete + Vec3::new(0.0, 0.0, -0.45);
            assert!(
                points_tenus(&pieces(0.02, penche), sol, [4.0, 0.5, 0.5], 0) > 0,
                "penché de {penche} rad, le bord n'est plus porté"
            );
        }
    }

    // Ce que l'obstacle traverse ne cache pas la face derrière.
    #[test]
    fn t1756_une_piece_que_l_obstacle_ne_heurte_pas_ne_cache_rien() {
        let avant = |world: &PhysicsWorld, corps: BodyId| {
            world
                .inner
                .bodies
                .get(corps.handle())
                .expect("corps")
                .colliders()[1]
        };
        let capteur = |world: &mut PhysicsWorld, corps: BodyId| {
            let avant = avant(world, corps);
            world.inner.colliders[avant].set_sensor(true);
        };
        let groupe = |world: &mut PhysicsWorld, corps: BodyId| {
            let avant = avant(world, corps);
            let personne = CollisionGroups::from_masks(u32::MAX, 0);
            world.inner.colliders[avant].set_collision_groups(personne.to_rapier());
        };
        for reste in [
            heurte(&deux(0.0), FROLE, Quat::IDENTITY, capteur),
            heurte(&deux(0.0), FROLE, Quat::IDENTITY, groupe),
        ] {
            assert!(!passe(reste), "la face découverte : {reste:?} m/s");
        }
    }

    // Les morceaux d'un collider taillé par le refit, des enveloppes convexes.
    #[test]
    fn t1756_les_morceaux_d_une_forme_taillee_n_ont_pas_de_jointure() {
        let morceau = |de: f32, a: f32| CompoundPart {
            shape: crate::Shape::ConvexHull {
                points: [-1.0f32, 1.0]
                    .iter()
                    .flat_map(|x| [-1.0f32, 1.0].map(|y| (*x, y)))
                    .flat_map(|(x, y)| [[x, y, de], [x, y, a]])
                    .collect(),
            },
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        };
        let taillee = BodyCollider {
            shape: crate::Shape::Compound {
                parts: vec![morceau(-4.0, 0.0), morceau(0.0, 4.0)],
            },
            ..boite([1.0; 3], Vec3::ZERO)
        };
        for tour in [Quat::IDENTITY, Quat::from_rotation_y(0.7)] {
            let reste = heurte(core::slice::from_ref(&taillee), FROLE, tour, libre);
            assert!(passe(reste), "{tour} : {reste:?} m/s");
        }
    }

    /// Un impact du balayage : le mobile part de `depart`, fait `chemin` pendant le pas, et touche la cible à la fraction `part`
    /// de ce chemin, au point `point`, dans la direction `normale`. La cible finit à l'origine, après avoir fait `derive`.
    struct Impact<'a> {
        cible: &'a [BodyCollider],
        mobile: &'a [BodyCollider],
        /// Les pièces qui se touchent : celle de la cible, celle du mobile.
        rangs: [usize; 2],
        depart: Vec3,
        chemin: Vec3,
        part: f32,
        point: Vec3,
        normale: Vec3,
        derive: Vec3,
    }

    /// Vrai si la règle écarte cet impact.
    fn ecarte(impact: &Impact) -> bool {
        let mut world = monde();
        let mut pose = |pieces, at, genre| {
            world
                .add_assembly(genre, at, Quat::IDENTITY, pieces)
                .expect("corps")
                .handle()
        };
        let cible = pose(impact.cible, -impact.derive, BodyKind::Kinematic);
        let mobile = pose(impact.mobile, impact.depart, BodyKind::Dynamic);
        world.inner.bodies[cible].set_next_kinematic_position(Pose::IDENTITY);
        let (bodies, colliders) = (&world.inner.bodies, &world.inner.colliders);
        let [touchee, qui_touche] = [(cible, impact.rangs[0]), (mobile, impact.rangs[1])]
            .map(|(corps, rang)| bodies[corps].colliders()[rang]);
        let place = |handle: ColliderHandle, at: Vec3| {
            Pose::from_translation(at) * *colliders[handle].position_wrt_parent().expect("pièce")
        };
        let forme = colliders[qui_touche].shape();
        let [start, touche, end] = [0.0, impact.part, 1.0]
            .map(|part| place(qui_touche, impact.depart + impact.chemin * part));
        sweep_on_seam(
            &world.world_solids,
            &world.moving_surfaces.ground_free,
            &AxionSweepHit {
                bodies,
                target: touchee,
                target_shape: colliders[touchee].shape(),
                target_pose: place(touchee, Vec3::ZERO),
                target_moves: impact.derive != Vec3::ZERO,
                closing: 1.0,
                point: impact.point,
                normal: impact.normale,
                start: forme.compute_aabb(&start),
                ahead: forme
                    .compute_aabb(&touche)
                    .merged(&forme.compute_aabb(&end)),
                reach: 0.002,
                colliders,
                target_piece: 0,
                mover: qui_touche,
                mover_piece: Some(AxionSweptPiece {
                    rank: 0,
                    shape: forme,
                    start,
                    impact: touche,
                    end,
                }),
                slide: impact.chemin - impact.derive,
            },
        )
    }

    // La règle, impact par impact : ce que chaque condition écarte, et ce qu'elle garde.
    #[test]
    fn t1757_un_impact_n_est_ecarte_que_sur_une_jointure() {
        let (joint, fendu, petite) = (deux(0.0), deux(0.04), [boite([0.2; 3], Vec3::ZERO)]);
        let haute = [boite([0.2, 0.4, 0.2], Vec3::ZERO)];
        // Elle glisse contre le flanc et arrive au bord de la pièce avant.
        let glisse = Impact {
            cible: &joint,
            mobile: &petite,
            rangs: [1, 0],
            depart: Vec3::new(1.2, 0.0, -1.0),
            chemin: Vec3::new(0.0, 0.0, 2.0),
            part: 0.4,
            point: Vec3::new(1.0, 0.2, 0.0),
            normale: Vec3::X,
            derive: Vec3::ZERO,
        };
        assert!(ecarte(&glisse), "elle touchait déjà le flanc");
        assert!(
            !ecarte(&Impact {
                chemin: Vec3::new(-0.05, 0.0, 2.0),
                ..glisse
            }),
            "elle entre dans le flanc"
        );
        assert!(
            !ecarte(&Impact {
                derive: Vec3::new(0.01, 0.0, 0.0),
                ..glisse
            }),
            "le flanc est venu à elle : elle ne le touchait pas"
        );
        assert!(
            !ecarte(&Impact {
                depart: Vec3::new(1.21, 0.0, -1.0),
                chemin: Vec3::new(-0.015, 0.0, 2.0),
                ..glisse
            }),
            "elle ne touchait rien avant le pas"
        );
        // Son coin descend dans une fente de 4 cm, et y trouve la face cachée de la pièce avant.
        assert!(
            ecarte(&Impact {
                cible: &fendu,
                depart: Vec3::new(1.204, 0.0, -0.201),
                chemin: Vec3::new(-0.0155, 0.0, 0.05),
                part: 0.42,
                point: Vec3::new(0.9975, 0.2, 0.02),
                normale: -Vec3::Z,
                ..glisse
            }),
            "elle traverse une face cachée"
        );
        // La pièce arrière ne couvre que le bas de la face : le milieu de ce que l'obstacle atteint, pas son coin.
        let marche = [
            boite([1.0, 0.5, 2.0], Vec3::new(0.0, -0.5, -2.0)),
            boite([1.0, 1.0, 2.0], Vec3::new(0.0, 0.0, 2.0)),
        ];
        assert!(
            !ecarte(&Impact {
                cible: &marche,
                depart: Vec3::new(1.2, -0.1, -1.0),
                point: Vec3::new(1.0, -0.3, 0.0),
                ..glisse
            }),
            "le coin de la face est libre"
        );
        // Deux pièces arrière, un creux de 40 cm entre elles : les coins sont couverts, pas le milieu.
        let creux = [
            boite([1.0, 0.4, 2.0], Vec3::new(0.0, -0.6, -2.0)),
            boite([1.0, 0.4, 2.0], Vec3::new(0.0, 0.6, -2.0)),
            boite([1.0, 1.0, 2.0], Vec3::new(0.0, 0.0, 2.0)),
        ];
        assert!(
            !ecarte(&Impact {
                cible: &creux,
                mobile: &haute,
                rangs: [2, 0],
                point: Vec3::new(1.0, 0.4, 0.0),
                ..glisse
            }),
            "le milieu de la face est libre"
        );
        // La jointure de ce qui bouge : sa pièce arrière rencontre un poteau que sa pièce avant a longé.
        let poteau = [boite([0.2; 3], Vec3::new(1.2, 0.0, 0.5))];
        let longe = Impact {
            cible: &poteau,
            mobile: &joint,
            rangs: [0, 0],
            depart: Vec3::new(0.0, 0.0, -1.0),
            part: 0.65,
            point: Vec3::new(1.0, 0.2, 0.3),
            normale: -Vec3::X,
            ..glisse
        };
        assert!(ecarte(&longe), "le poteau touchait déjà son flanc");
        assert!(
            !ecarte(&Impact {
                mobile: &joint[..1],
                ..longe
            }),
            "sans pièce avant, son nez heurte le poteau"
        );
    }

    /// Ce que le balayage a dit de chaque impact : le rang de la pièce touchée, celui de la pièce qui bouge, son chemin vu de la
    /// cible.
    #[derive(Default)]
    struct Releve(std::sync::Mutex<Vec<(usize, usize, Vec3)>>);

    impl PhysicsHooks for Releve {
        fn axion_keep_sweep_hit(&self, hit: &AxionSweepHit) -> bool {
            let mover = hit.mover_piece.as_ref().expect("une pièce");
            self.0
                .lock()
                .expect("relevé")
                .push((hit.target_piece, mover.rank, hit.slide));
            true
        }
    }

    // Rapier embarqué (P12) : le crochet sait quelle pièce touche quelle pièce, et le chemin de l'une vu de l'autre ; il est
    // appelé dès que l'un des deux colliders le demande, ici celui qui bouge.
    #[test]
    fn t1757_le_balayage_dit_les_deux_pieces_et_leur_chemin() {
        use rapier3d::prelude::{
            ColliderBuilder, PhysicsWorld as Monde, RigidBodyBuilder, SharedShape,
        };
        let deux = || {
            let boite = SharedShape::cuboid(0.5, 0.5, 0.5);
            ColliderBuilder::compound(vec![
                (
                    Pose::from_translation(Vec3::new(0.0, 0.0, -0.5)),
                    boite.clone(),
                ),
                (Pose::from_translation(Vec3::new(0.0, 0.0, 0.5)), boite),
            ])
        };
        let en = |z: f32| Pose::from_translation(Vec3::new(0.0, 0.0, z));
        for (corps, chemin) in [
            (RigidBodyBuilder::fixed(), 100.0),
            (RigidBodyBuilder::kinematic_velocity_based(), 120.0),
        ] {
            let mut monde = Monde::new();
            monde.gravity = Vec3::ZERO;
            monde.insert(
                corps.pose(en(3.0)).linvel(Vec3::new(0.0, 0.0, -20.0)),
                deux(),
            );
            monde.insert(
                RigidBodyBuilder::dynamic()
                    .pose(en(0.0))
                    .linvel(Vec3::new(0.0, 0.0, 100.0))
                    .ccd_enabled(true),
                deux().active_hooks(ActiveHooks::MODIFY_SOLVER_CONTACTS),
            );
            let releve = Releve::default();
            monde.step_with_events(&releve, &());
            let vus = releve.0.into_inner().expect("relevé");
            let pas = monde.integration_parameters.dt;
            // La pièce avant de l'un touche la pièce arrière de l'autre.
            let direct = vus
                .iter()
                .find(|(cible, mobile, _)| (*cible, *mobile) == (0, 1));
            let (_, _, vu) = direct.unwrap_or_else(|| panic!("impact attendu, vus : {vus:?}"));
            assert!(
                (*vu - Vec3::new(0.0, 0.0, chemin * pas)).length() < 1e-3,
                "chemin {vu}, attendu {} m",
                chemin * pas
            );
        }
    }

    /// Ce qu'une voiture a fait en une demi-seconde.
    #[derive(Debug)]
    struct Course {
        /// Sa vitesse et son chemin le long de la glissière.
        vitesse: f32,
        chemin: f32,
        /// De combien, au pire, elle est entrée dans la glissière à la fin d'un tick.
        enfonce: f32,
    }

    /// Une voiture faite de `voiture`, lancée à `rapide` m/s le long d'une glissière fixe faite de `troncons`, qu'elle serre de
    /// 2 m/s, ou qui recule, lourde, à `recule` m/s : sa vitesse le long de la glissière et le chemin fait, après une demi-seconde.
    fn longe(
        troncons: &[BodyCollider],
        voiture: &[BodyCollider],
        rapide: f32,
        recule: f32,
    ) -> Course {
        let mut world = monde();
        let lourds: Vec<BodyCollider> = troncons
            .iter()
            .map(|troncon| BodyCollider {
                density: 1.0e6,
                ..troncon.clone()
            })
            .collect();
        let genre = if recule == 0.0 {
            BodyKind::Static
        } else {
            BodyKind::Dynamic
        };
        let glissiere = world
            .add_assembly(genre, Vec3::new(1.0, 0.0, 0.0), Quat::IDENTITY, &lourds)
            .expect("glissière");
        world
            .inner
            .bodies
            .get_mut(glissiere.handle())
            .expect("corps")
            .set_linvel(Vec3::new(0.0, 0.0, -recule), true);
        let voiture = world
            .add_assembly(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, voiture)
            .expect("voiture");
        world
            .inner
            .bodies
            .get_mut(voiture.handle())
            .expect("corps")
            .set_linvel(Vec3::new(2.0, 0.0, rapide), true);
        let mut enfonce = 0.0f32;
        for _ in 0..10 {
            world.advance(TICK);
            let deux = |corps: BodyId| {
                world
                    .inner
                    .bodies
                    .get(corps.handle())
                    .expect("corps")
                    .colliders()
            };
            for a in deux(voiture) {
                for b in deux(glissiere) {
                    let (a, b) = (&world.inner.colliders[*a], &world.inner.colliders[*b]);
                    let contact = rapier3d::parry::query::contact(
                        a.position(),
                        a.shape(),
                        b.position(),
                        b.shape(),
                        0.0,
                    );
                    if let Ok(Some(contact)) = contact {
                        enfonce = enfonce.max(-contact.dist);
                    }
                }
            }
        }
        let place = world
            .inner
            .bodies
            .get(voiture.handle())
            .expect("corps")
            .translation();
        Course {
            vitesse: vitesse(&world, voiture).z,
            chemin: place.z,
            enfonce,
        }
    }

    // La collision continue juge les mêmes faces : une glissière en tronçons se longe comme une glissière d'un seul tenant.
    #[test]
    fn t1757_une_glissiere_en_troncons_se_longe_comme_une_seule() {
        let en_un = |pieces: &[BodyCollider]| {
            [BodyCollider {
                shape: crate::Shape::Compound {
                    parts: pieces
                        .iter()
                        .map(|piece| CompoundPart {
                            shape: piece.shape.clone(),
                            translation: piece.translation,
                            rotation: piece.rotation,
                        })
                        .collect(),
                },
                ..boite([1.0; 3], Vec3::ZERO)
            }]
        };
        let troncons: Vec<BodyCollider> = (0..40)
            .map(|i| boite([0.1, 0.5, 1.0], Vec3::new(0.0, 0.0, 2.0 * i as f32 - 3.0)))
            .collect();
        let entiere = [boite([0.1, 0.5, 40.0], Vec3::new(0.0, 0.0, 36.0))];
        let seule = [boite([0.9, 0.7, 2.1], Vec3::ZERO)];
        let en_trois = [-1.4f32, 0.0, 1.4].map(|z| boite([0.9, 0.7, 0.7], Vec3::new(0.0, 0.0, z)));
        let (troncons_en_un, trois_en_un) = (en_un(&troncons), en_un(&en_trois));
        for (rapide, recule) in [(10.0f32, 0.0f32), (40.0, 0.0), (90.0, 0.0), (45.0, 45.0)] {
            let Course {
                vitesse: temoin,
                chemin: attendu,
                ..
            } = longe(&entiere, &seule, rapide, recule);
            for (nom, glissiere, voiture) in [
                ("glissière en tronçons", &troncons[..], &seule[..]),
                ("voiture en trois", &entiere[..], &en_trois[..]),
                ("les deux", &troncons[..], &en_trois[..]),
                ("glissière composée", &troncons_en_un[..], &seule[..]),
                ("voiture composée", &entiere[..], &trois_en_un[..]),
            ] {
                let Course {
                    vitesse, chemin, ..
                } = longe(glissiere, voiture, rapide, recule);
                eprintln!("{nom}, {rapide} et {recule} m/s : {vitesse} m/s et {chemin} m, témoin {temoin} et {attendu}");
                assert!(
                    (vitesse - temoin).abs() < 0.05 * rapide && (chemin - attendu).abs() < 0.05 * attendu,
                    "{nom}, à {rapide} et {recule} m/s : {vitesse} m/s et {chemin} m, d'un seul tenant {temoin} et {attendu}"
                );
            }
        }
    }

    // Et une voiture en trois pièces longe un poteau comme une seule : la face cachée est celle de ce qui roule.
    #[test]
    fn t1757_une_voiture_en_trois_longe_un_poteau_comme_une_seule() {
        let poteau = [boite([0.1, 0.5, 0.2], Vec3::new(0.0, 0.0, 1.5))];
        let seule = [boite([0.9, 0.7, 2.1], Vec3::ZERO)];
        let en_trois = [-1.4f32, 0.0, 1.4].map(|z| boite([0.9, 0.7, 0.7], Vec3::new(0.0, 0.0, z)));
        for (rapide, recule) in [(10.0f32, 0.0f32), (40.0, 0.0), (90.0, 0.0), (45.0, 45.0)] {
            let (temoin, course) = (
                longe(&poteau, &seule, rapide, recule),
                longe(&poteau, &en_trois, rapide, recule),
            );
            assert!(
                (course.vitesse - temoin.vitesse).abs() < 0.05 * rapide
                    && (course.chemin - temoin.chemin).abs() < 0.05 * temoin.chemin,
                "à {rapide} et {recule} m/s : {course:?}, d'un seul tenant {temoin:?}"
            );
        }
    }

    // Juger les impacts n'ouvre aucun passage : un tronçon qui dépasse, un bout de glissière et un mur mince de panneaux
    // arrêtent toujours, à toute vitesse, une voiture d'une ou de trois pièces.
    #[test]
    fn t1757_ce_qui_depasse_arrete_toujours_la_collision_continue() {
        let mut depasse: Vec<BodyCollider> = (0..6)
            .map(|i| boite([0.1, 0.5, 1.0], Vec3::new(0.0, 0.0, 2.0 * i as f32 - 3.0)))
            .collect();
        depasse.push(boite([0.4, 0.5, 1.0], Vec3::new(0.0, 0.0, 9.0)));
        let bout = [boite([0.4, 0.5, 1.0], Vec3::new(-0.6, 0.0, 9.0))];
        let mur: Vec<BodyCollider> = (0..5)
            .map(|i| boite([0.5, 2.0, 0.1], Vec3::new(i as f32 - 3.0, 0.0, 8.1)))
            .collect();
        let seule = [boite([0.9, 0.7, 2.1], Vec3::ZERO)];
        let en_trois = [-1.4f32, 0.0, 1.4].map(|z| boite([0.9, 0.7, 0.7], Vec3::new(0.0, 0.0, z)));
        for rapide in [10.0f32, 40.0, 90.0, 200.0] {
            for voiture in [&seule[..], &en_trois[..]] {
                for (nom, obstacle) in [
                    ("dépasse", &depasse[..]),
                    ("bout", &bout[..]),
                    ("mur", &mur[..]),
                ] {
                    let course = longe(obstacle, voiture, rapide, 0.0);
                    eprintln!("{nom}, {} pièces, {rapide} m/s : {course:?}", voiture.len());
                    // Déviée, elle garde peu de sa vitesse ; passée au travers, elle l'aurait toute.
                    assert!(
                        course.enfonce < 0.05 && (rapide < 40.0 || course.vitesse < 0.1 * rapide),
                        "{nom}, {} pièces, à {rapide} m/s : {course:?}",
                        voiture.len()
                    );
                }
            }
        }
    }
}
