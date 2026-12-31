// Modified for AXION ENGINE (ADR-152, ADR-207, 2026-12-13): declares and exports `axion_translate`
// (P6), and `AxionSweepHit` (P8, ADR-202, 2026-12-25). See third_party/rapier3d/AXION.md.
//! Structure for combining the various physics components to perform an actual simulation.

#[cfg(feature = "alloc")]
pub use collision_pipeline::CollisionPipeline;
pub use event_handler::ActiveEvents;
#[cfg(all(feature = "std", feature = "alloc"))]
pub use event_handler::ChannelEventCollector;
#[cfg(feature = "alloc")]
pub use event_handler::EventHandler;
#[cfg(feature = "alloc")]
pub use physics_hooks::ActiveHooks;
#[cfg(feature = "alloc")]
pub use physics_hooks::{ContactModificationContext, PairFilterContext, PhysicsHooks};
// AXION (P8, ADR-202): what the continuous-collision sweep asks before stopping a body.
#[cfg(feature = "alloc")]
pub use physics_hooks::{AxionSweepHit, AxionSweptPiece};
#[cfg(feature = "alloc")]
pub use physics_pipeline::{PhysicsPipeline, Quarantine};
#[cfg(feature = "alloc")]
pub use physics_world::PhysicsWorld;
// AXION (P6, ADR-207): translating a whole world without waking anything.
#[cfg(feature = "alloc")]
pub use axion_translate::AxionTranslateError;
#[cfg(feature = "alloc")]
pub use query_pipeline::{QueryFilter, QueryFilterFlags, QueryPipeline, QueryPipelineMut};

#[cfg(all(feature = "debug-render", feature = "alloc"))]
pub use self::debug_render_pipeline::{
    DebugColor, DebugRenderBackend, DebugRenderMode, DebugRenderObject, DebugRenderPipeline,
    DebugRenderStyle,
};

// AXION (P6, ADR-207).
#[cfg(feature = "alloc")]
mod axion_translate;
#[cfg(feature = "alloc")]
mod collision_pipeline;
mod event_handler;
#[cfg(feature = "alloc")]
mod physics_hooks;
#[cfg(feature = "alloc")]
mod physics_pipeline;
#[cfg(feature = "alloc")]
mod physics_world;
#[cfg(feature = "alloc")]
mod query_pipeline;
#[cfg(feature = "alloc")]
mod user_changes;

#[cfg(all(feature = "debug-render", feature = "alloc"))]
mod debug_render_pipeline;
