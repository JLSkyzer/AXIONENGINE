//! La géométrie de debug de la session (C-67, ADR-121, ADR-249) : les plages de la physique, puis celles de la
//! déformation, sous le même budget.

use crate::context::Session;
use ax_deform::debug::{region_lines, OVERLAYS as DEFORM_OVERLAYS};
use ax_math::DVec3;
use ax_model::dm::debug::debug_frame;
use ax_model::dm::handle::Handle;
use ax_physics::{select_drafts, DebugDraft, DebugSelection};

/// La géométrie des overlays de `mask` pour une dimension, les plus proches de `camera` d'abord, au plus `max_segments`
/// segments. Lecture seule. Sans overlay de la déformation au masque, les champs ne sont pas lus (R-2280).
pub(crate) fn selection(
    session: &mut Session,
    dimension: u64,
    camera: DVec3,
    mask: u64,
    max_segments: u32,
) -> DebugSelection {
    let mut drafts = session.physics().debug_drafts(dimension, camera, mask);
    if mask & DEFORM_OVERLAYS != 0 {
        for handle in session.deform().store.declared_handles() {
            let Some(anchor) = anchor_of(session, handle, dimension, camera) else {
                continue;
            };
            for lines in region_lines(&session.deform().store, handle, mask) {
                drafts.push(DebugDraft {
                    handle,
                    overlay: lines.overlay,
                    frame: debug_frame::PART,
                    flags: lines.flags,
                    anchor,
                    segments: lines.segments,
                });
            }
        }
    }
    select_drafts(drafts, camera, max_segments)
}

/// Où trier les plages d'une assembly : à la position de son corps ; `None` s'il est dans une autre dimension. Sans corps — le
/// champ qu'un client d'un serveur distant tient (ADR-240) —, à la caméra : Java ne dessine que les assemblies de sa
/// frame.
fn anchor_of(
    session: &mut Session,
    handle: Handle,
    dimension: u64,
    camera: DVec3,
) -> Option<DVec3> {
    let physics = session.physics();
    let Some((of, body)) = physics.assembly_body(handle) else {
        return Some(camera);
    };
    if of != dimension {
        return None;
    }
    let world = physics.assembly_world_ref(handle)?;
    let pose = world.pose(body)?;
    Some(world.origin().to_world(pose.translation))
}
