//! Le monde physique d'une dimension (C-31, fiche 5.23).

use ax_math::{DVec3, FloatingOrigin, Mat3, Quat, Vec3};
use rapier3d::dynamics::RigidBodyAdditionalMassProps;
use rapier3d::geometry::{Contact, ContactManifold};
use rapier3d::parry::bounding_volume::Aabb;
use rapier3d::parry::mass_properties::MassProperties;
use rapier3d::parry::query::ShapeCastOptions;
use rapier3d::parry::utils::Array2;
use rapier3d::prelude::{
    ActiveCollisionTypes, ActiveEvents, ActiveHooks, AxionSweepHit, CoefficientCombineRule,
    Collider, ColliderBuilder, ColliderHandle, ColliderSet, CollisionEvent, CollisionEventFlags,
    ContactModificationContext, ContactPair, EventHandler, PairFilterContext, PhysicsHooks,
    PhysicsWorld as RapierWorld, Pose as RapierPose, QueryFilter as RapierQueryFilter,
    QueryFilterFlags, Ray, Real, RigidBody, RigidBodyBuilder, RigidBodyHandle, RigidBodySet,
    RigidBodyType, SharedShape, SolverFlags, Vector,
};

use crate::activity::{Candidate, Observers};
use crate::proxies::{EntityProxy, ProxyShape};
use crate::query::{AssemblyRayHit, RayHit, SensorMode, SpatialFilter, SweepHit};
use crate::scheduler::{SimMode, Stage, StageLog};
use std::time::Instant;

use crate::body::{
    BodyCollider, BodyError, BodyId, BodyKind, CombineRule, CompoundPart, ContactMaterial, Shape,
    MAX_COMPOUND_PARTS, MAX_CONVEX_HULL_POINTS, MIN_CONVEX_HULL_POINTS,
};
use crate::config::PhysicsConfig;
use crate::debug::{
    append_outline, box_edges, cross, DebugDraft, AXIS_LENGTH, CONTACT_CROSS, MASS_CROSS,
    NORMAL_LENGTH,
};
use crate::forces::{
    envelope_lift_at, AirEnvironment, AirField, Envelope, EnvelopeReading, FluidEnvironment,
    FluidVolume, Foil, FoilReading, Gusts, LiftSurface, ENV_TICK_SECONDS,
};
use crate::groups::{CollisionGroups, ReservedGroup};
use crate::materials::MaterialTable;
use crate::sim::handle_key;
use crate::zones::{EnvironmentZone, ZoneSample};
use ax_model::dm::debug::{debug_body_flags, debug_frame, overlay, DebugSegment};
use ax_model::dm::handle::Handle;
use ax_model::dm::joints::JointState;
use ax_model::dm::physics::{
    body_state_flags, event_data, event_kind, BodyBounds, BodyDesc, BodyState, PhysicsEvent,
    NO_MATERIAL,
};
use ax_model::dm::vehicle::{VehicleReport, WheelReport};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::sync::atomic::{AtomicU64, Ordering};

pub(crate) mod attachments;
pub use attachments::{AttachEnd, AttachError, AttachmentSpec};
pub use exclusions::{PairExclusion, MAX_PAIR_EXCLUSIONS};
mod couplings;
mod damage;
mod distance;
mod immersion;
mod impacts;
pub use damage::{DamageProfile, DeformImpact, PartDamageState, PartProfile};
pub use impacts::{
    ImpactCells, ImpactCounters, ImpactSettings, ImpactTarget, ResolvedImpact, MAX_DENTS,
};
mod joints;
mod rails;
pub use rails::{
    BogieId, BogieSnapshot, BogieSpec, BogieState, RailControls, RailGuideError, RailRetention,
    RailSection, RailTrackId, TrackEndMode, AUTO_TRACK_BASE, BUFFER_DECELERATION, JOIN_COS,
    JOIN_GAP, MAX_AXLES, MAX_BOGIES, MAX_PLACE_GAP, MAX_SECTIONS, SEEK_SUBSTEPS,
};
mod rebase;
pub use rebase::RebaseError;
mod refit;
pub use refit::RefitShape;
mod safe;
mod seams;
mod solids;
pub mod state;
mod surfaces;
pub use surfaces::{MovingSurfaceSpec, SurfaceError};
mod transfer;
pub use transfer::{AssemblyNode, Migrated, TransferError};
mod exclusions;
pub mod vehicles;
mod wake;

/// Plafond par défaut d'événements par tick (§10.7, `physics.max_events_per_tick`).
const DEFAULT_MAX_EVENTS_PER_TICK: usize = 4096;

/// Seuil par défaut sous lequel un contact ne remonte pas à Java (§10.7,
/// `physics.contact_event_threshold`), en N·s.
const DEFAULT_CONTACT_EVENT_THRESHOLD: f32 = 0.5;

/// Amortissement linéaire d'un corps dans un fluide, en s⁻¹ (ADR-213 D2) : `F = −c · m · part · v` au point de chaque
/// cellule immergée, pour qu'un corps au repos s'arrête là où la traînée quadratique s'évanouit. Choix de modèle, non un
/// chiffre de performance ; une definition le réglera (tranche 2).
const DEFAULT_FLUID_DAMPING: f32 = 0.5;

/// Coefficient de traînée des faces de l'emprise d'un corps dans un fluide, sans déclaration (ADR-213 D2).
const DEFAULT_FLUID_DRAG_CD: f32 = 1.0;

/// Borne linéaire par défaut, en m/s (R-180). Au-delà, la vitesse est clampée.
const DEFAULT_MAX_LINEAR_VEL: f32 = 300.0;

/// Part d'un sous-pas en deçà de laquelle un reliquat d'accumulateur compte pour un sous-pas
/// entier (R-990) : de quoi absorber l'arrondi f32 d'un tick divisé en sous-pas, jamais un
/// sous-pas réellement manquant.
const SUBSTEP_TOLERANCE: f32 = 1e-3;

/// Borne angulaire par défaut, en rad/s (R-180). Au-delà, la vitesse est clampée.
const DEFAULT_MAX_ANGULAR_VEL: f32 = 100.0;

/// Le plafond interne du solveur de `rapier` par défaut, en m/s (`normalized_max_linear_velocity`, ADR-211 D6).
const RAPIER_MAX_LINEAR_VEL: f32 = 400.0;

/// Période minimale entre deux journalisations de clamp d'un même corps, en s
/// (R-180 : « au plus une fois par body et par minute »). Comptée en temps
/// simulé, donc déterministe.
const CLAMP_JOURNAL_PERIOD: f64 = 60.0;

/// Borne de coordonnée locale au-delà de laquelle une position est jugée hors du
/// monde (R-181). En repère d'origine flottante les coordonnées restent proches
/// de zéro ; une valeur au-delà de dix millions de blocs — bien en deçà du
/// débordement `f32`, bien au-delà de toute position légitime — signale une
/// explosion du solveur, à traiter comme FM-20.
const WORLD_COORD_LIMIT: f32 = 1.0e7;

/// Paramètres de force environnementale attachés à un corps (§10.6).
///
/// La flottabilité (fluide) enrichira ce profil dans une tranche suivante.
#[derive(Debug, Clone, Default)]
struct AeroProfile {
    /// Produit `Cd · A` (coefficient de traînée × aire de référence), en m².
    drag_cd_a: f32,
    /// Surfaces portantes déclarées (§10.6, R-1000).
    lift_surfaces: Vec<LiftSurface>,
    /// Enveloppes plus légères que l'air (ADR-214 D7), posées par leur véhicule.
    envelopes: Vec<Envelope>,
    /// Le sillage que ce corps laisse (ADR-214 D8) : posé sur le corps racine d'un véhicule qui traîne.
    wake: Option<wake::Wake>,
    /// L'assembly qui porte ce corps : un corps ne subit pas le sillage de la sienne.
    group: Option<u64>,
    /// La réduction de traînée que ce corps a subie au dernier sous-pas (ADR-214 D8), de 0 à 1 : la source `body.wake`.
    wake_reading: f32,
}

/// Moitié de la plus petite étendue d'une forme, dans son repère (fiche 5.23) ; pour
/// un composé, celle de sa pièce la plus fine — c'est elle qui traverserait.
fn half_thinnest_extent(shape: &dyn rapier3d::parry::shape::Shape) -> f32 {
    match shape.as_compound() {
        Some(compound) => compound
            .shapes()
            .iter()
            .map(|(_, part)| half_thinnest_extent(&**part))
            .fold(f32::INFINITY, f32::min),
        None => shape.compute_local_aabb().half_extents().min_element(),
    }
}

/// Une force ou un couple demandés sur un corps pour le prochain pas (ADR-183 D1).
#[derive(Debug, Clone, Copy)]
struct ExternalForce {
    body: BodyId,
    force: Vec3,
    /// Point d'application au repère du corps ; au centre de masse sans.
    local_point: Option<Vec3>,
    torque: Vec3,
    /// Vrai : `force` et `torque` sont au repère du corps, tournés par sa pose à chaque sous-pas (ADR-204 D7).
    local: bool,
}

/// Le plan de forces d'un corps pour un sous-pas : une force centrale (traînée)
/// et des forces appliquées à des points (portances, qui créent un moment).
struct BodyForcePlan {
    handle: RigidBodyHandle,
    central: Vec3,
    at_points: Vec<(Vec3, Vec3)>,
    /// Couple pur, au repère du monde (ADR-213 D1 : celui que la forme des cellules doit à l'orientation).
    torque: Vec3,
    /// Ce que chaque surface à incidence a rendu, par rang dans le profil, quand cela a changé (ADR-214 D4).
    readings: Vec<(usize, FoilReading)>,
    /// Ce que chaque enveloppe a rendu, par rang dans le profil, quand cela a changé (ADR-214 D7).
    envelope_readings: Vec<(usize, EnvelopeReading)>,
    /// La réduction de traînée que le corps a subie dans des sillages (ADR-214 D8).
    wake: f32,
}

/// Identité d'un corps pour les événements (§10.7) : à quelle assembly et quel
/// node il correspond. Un corps sans identité déclarée émet des événements à
/// [`Handle::ABSENT`]. Le matériau, lui, est celui du collider qui touche (ADR-149 D5).
#[derive(Debug, Clone, Copy, Default)]
struct BodyIdentity {
    assembly: Handle,
    node: u32,
}

/// Bit du `user_data` d'un collider : il appartient à une assembly à plusieurs corps, que
/// [`AssemblyPairFilter`] filtre (§10.4, ADR-151 D2).
const PAIR_FILTERED: u128 = 1;
/// Bit du `user_data` : l'assembly déclare ses collisions internes (`physics.self_collision`).
const PAIR_SELF_COLLIDES: u128 = 1 << 1;
/// Décalage de l'identifiant d'assembly (`handle_key`) dans le `user_data`.
const PAIR_ASSEMBLY_SHIFT: u32 = 64;

/// Les crochets de contact du monde. Rapier n'appelle chacun que pour une paire dont un collider l'active : ce qui
/// n'en active aucun n'en paie rien.
///
/// - Le filtre des paires (§10.4, ADR-151 D2) : deux colliders marqués de la même assembly ne se touchent pas, sauf si
///   elle déclare ses collisions internes. La marque est dans le `user_data` de chaque collider, posée par
///   [`PhysicsWorld::seal_assembly`] sur les seules assemblies à plusieurs corps.
/// - Le contact d'un champ de hauteurs du monde (ADR-180 D2) : le frottement et le rebond d'une variété sont la moyenne,
///   sur ses points, de ceux de la cellule touchée combinés à ceux de l'autre collider — Rapier n'en tient qu'un jeu par
///   variété. Posé par [`PhysicsWorld::set_cell_materials`].
/// - Les faces enfouies des tuiles en boîtes (C-38, ADR-202) : un point de contact sur la face commune de deux boîtes du
///   monde — deux tuiles voisines, deux colliders d'une tuile — est retiré avant le solveur. Posé par
///   [`PhysicsWorld::set_world_solids`].
/// - Les jointures d'un corps fait de plusieurs pièces (ADR-202 D7, [`seams`]) : la même règle, pour la face d'une pièce
///   qu'une autre du même corps cache. Posé à la création du corps et au refit d'un collider.
/// - Les surfaces mobiles (ADR-216 D6) : la vitesse d'une surface de commande non nulle, projetée sur le plan de
///   contact, devient la vitesse tangentielle relative de ses points. Posé par
///   [`PhysicsWorld::attach_moving_surfaces`]. Jamais contre le proxy d'une entité (ADR-216 D7) : son entraînement est
///   le portage Java, qui donne la vitesse de la bande au proxy.
/// - Les colliders de bande d'une chenille (ADR-217 D5), surface `ground_free` : leurs points de contact avec le monde par
///   le bas du corps et par les bouts avant et arrière sont retirés, le sol et les marches étant tenus par les
///   échantillons et les rampes. Posé par
///   [`PhysicsWorld::attach_moving_surfaces`].
struct ContactHooks<'a> {
    cells: &'a HashMap<ColliderHandle, CellMaterials>,
    materials: &'a HashMap<ColliderHandle, ContactMaterial>,
    solids: &'a solids::WorldSolids,
    feet: &'a HashMap<ColliderHandle, Vec3>,
    surfaces: &'a HashMap<ColliderHandle, surfaces::SurfaceHook>,
    /// Les colliders qui ne tiennent pas leur corps au sol (ADR-217 D5), quelle que soit la commande de leur surface.
    ground_free: &'a HashMap<ColliderHandle, surfaces::GroundFreeHook>,
    /// Les colliders des proxies d'entités du tick, que les surfaces n'entraînent pas.
    proxies: &'a HashMap<ColliderHandle, u32>,
    /// ADR-214 D10 : les paires d'assemblies qui ne se touchent plus le temps de se dégager, et leurs corps.
    exclusions: &'a BTreeMap<(u64, u64), exclusions::PairExclusion>,
    excluded_bodies: &'a HashMap<RigidBodyHandle, u64>,
}

impl PhysicsHooks for ContactHooks<'_> {
    /// La collision continue juge ses impacts comme les contacts (ADR-202 D4, D7) : une boîte d'une tuile n'arrête pas un
    /// corps par une face qu'une autre boîte du monde cache, ni une pièce d'un engin par celle qu'une autre pièce cache.
    /// Tout autre collider fixe garde ses impacts.
    ///
    /// Une cible qui se déplace n'arrête que ce qui s'en rapproche (ADR-202 D5) : le balayage la tient pour immobile à sa
    /// pose de fin de pas, et prendrait pour un choc le joueur ou la charge que le véhicule emporte. Un rapprochement d'au
    /// plus [`solids::PROBE`] en un pas ne traverse rien : le solveur de contacts le tient.
    fn axion_keep_sweep_hit(&self, hit: &AxionSweepHit) -> bool {
        (!hit.target_moves || hit.closing > solids::PROBE)
            && !self.sweep_buried(hit)
            && !seams::sweep_on_seam(self.solids, self.ground_free, hit)
    }

    fn filter_contact_pair(&self, context: &PairFilterContext) -> Option<SolverFlags> {
        let mark = |handle| {
            context
                .colliders
                .get(handle)
                .map_or(0, |collider| collider.user_data)
        };
        let (a, b) = (mark(context.collider1), mark(context.collider2));
        let same_assembly = a & PAIR_FILTERED != 0
            && b & PAIR_FILTERED != 0
            && a >> PAIR_ASSEMBLY_SHIFT == b >> PAIR_ASSEMBLY_SHIFT;
        if same_assembly && a & PAIR_SELF_COLLIDES == 0 {
            None
        } else if let (Some(first), Some(second)) = (context.rigid_body1, context.rigid_body2) {
            // ADR-214 D10 : une charge qu'on largue, un engin qu'on lance, ne touchent pas leur porteur tant qu'ils s'en
            // dégagent.
            if exclusions::bodies_excluded(self.exclusions, self.excluded_bodies, first, second) {
                None
            } else {
                Some(SolverFlags::COMPUTE_IMPULSES)
            }
        } else {
            Some(SolverFlags::COMPUTE_IMPULSES)
        }
    }

    fn modify_solver_contacts(&self, context: &mut ContactModificationContext) {
        self.drop_buried_contacts(context);
        seams::drop_seam_contacts(self.solids, self.ground_free, context);
        self.drop_foot_contacts(context);
        // ADR-216 D6 : la vitesse d'une surface mobile, sur les points qui restent.
        surfaces::drop_ground_contacts(self.ground_free, context);
        surfaces::drive_contacts(self.surfaces, self.proxies, context);
        let (field, other, field_is_first) = match (
            self.cells.get(&context.collider1),
            self.cells.get(&context.collider2),
        ) {
            (Some(cells), _) => ((context.collider1, cells), context.collider2, true),
            (None, Some(cells)) => ((context.collider2, cells), context.collider1, false),
            (None, None) => return,
        };
        let Some(collider) = context.colliders.get(field.0) else {
            return;
        };
        let other = self.materials.get(&other).copied().unwrap_or_default();
        let (mut friction, mut restitution) = (0.0f32, 0.0f32);
        for contact in context.solver_contacts.iter() {
            // Dans le crochet, les ancres sont les points du monde.
            let world = if field_is_first {
                contact.anchor1
            } else {
                contact.anchor2
            };
            let cell = field
                .1
                .at(collider.position().inverse_transform_point(world));
            friction += CombineRule::combine(
                (cell.friction, cell.friction_combine),
                (other.friction, other.friction_combine),
            );
            restitution += CombineRule::combine(
                (cell.restitution, cell.restitution_combine),
                (other.restitution, other.restitution_combine),
            );
        }
        let count = context.solver_contacts.len();
        if count > 0 {
            *context.friction = friction / count as f32;
            *context.restitution = restitution / count as f32;
        }
    }
}

/// Le rayon autour du pied d'une patte (ADR-219 D6) dans lequel le crochet retire les points de contact de son dernier
/// segment : le pied porte par son rayon, et son collider, qui le touche à la pose, ne doit pas le porter une seconde
/// fois. Choix de la tranche 2 : de quoi couvrir la capsule d'un pied, quinze centimètres.
const FOOT_CONTACT_RADIUS: f32 = 0.15;

impl ContactHooks<'_> {
    /// ADR-219 D6 : retire les points de contact du dernier segment d'une patte posés près de son pied.
    fn drop_foot_contacts(&self, context: &mut ContactModificationContext) {
        if self.feet.is_empty() {
            return;
        }
        let foot = self
            .feet
            .get(&context.collider1)
            .or_else(|| self.feet.get(&context.collider2));
        let Some(&foot) = foot else {
            return;
        };
        context.solver_contacts.retain(|contact| {
            // Dans le crochet, les ancres sont les points du monde.
            (contact.anchor1 - foot).length() > FOOT_CONTACT_RADIUS
                && (contact.anchor2 - foot).length() > FOOT_CONTACT_RADIUS
        });
    }

    /// Vrai si une boîte d'une tuile arrêterait ce corps par une face qu'une autre boîte du monde cache (ADR-202 D4).
    fn sweep_buried(&self, hit: &AxionSweepHit) -> bool {
        let Some((section, body)) = self.solids.section_of(hit.target) else {
            return false;
        };
        let (Some(origin), Some(cuboid)) = (
            hit.bodies.get(body).map(|b| b.position().translation),
            hit.target_shape.as_cuboid(),
        ) else {
            return false;
        };
        // Une tuile n'est jamais tournée : la boîte reste alignée sur les axes, à l'origine de sa section près.
        let centre = hit.target_pose.translation - origin;
        let corners = |min: Vec3, max: Vec3| [min.x, min.y, min.z, max.x, max.y, max.z];
        let bounds = |b: &Aabb| corners(b.mins - origin, b.maxs - origin);
        self.solids.sweep_buried(
            section,
            &solids::SweepImpact {
                carrier: corners(centre - cuboid.half_extents, centre + cuboid.half_extents),
                point: hit.point - origin,
                normal: hit.normal,
                start: bounds(&hit.start),
                ahead: bounds(&hit.ahead),
                reach: hit.reach,
            },
        )
    }

    /// Retire les points de contact posés sur une face enfouie d'une tuile en boîtes (ADR-202) : la face commune de
    /// deux boîtes du monde n'est pas une surface, et le contact qu'elle donnait à un corps enfoncé d'un rien près de la
    /// jointure dépendait de l'ordre de pose des tuiles. Le point est jugé sur la tuile, la normale tournée vers son
    /// dehors ; la réponse ne dépend que de la géométrie des tuiles posées.
    fn drop_buried_contacts(&self, context: &mut ContactModificationContext) {
        let (tile, tile_is_first) = match (
            self.solids.section_of(context.collider1),
            self.solids.section_of(context.collider2),
        ) {
            // Deux tuiles ne se touchent pas : statiques toutes deux.
            (Some(_), Some(_)) | (None, None) => return,
            (Some(tile), None) => (tile, true),
            (None, Some(tile)) => (tile, false),
        };
        let (section, body) = tile;
        let Some(origin) = context.bodies.get(body).map(|b| b.position().translation) else {
            return;
        };
        let outward = if tile_is_first {
            *context.normal
        } else {
            -*context.normal
        };
        let solids = self.solids;
        let Some(boxes) = solids.section(section) else {
            return;
        };
        context.solver_contacts.retain(|contact| {
            // Dans le crochet, les ancres sont les points du monde.
            let on_tile = if tile_is_first {
                contact.anchor1
            } else {
                contact.anchor2
            };
            !solids.buried_in(section, boxes, on_tile - origin, outward)
        });
    }
}

/// Ce qu'une paire de capteur donne (ADR-174 D5).
enum SensorEvent {
    /// L'événement d'un capteur déclaré.
    Declared(PhysicsEvent),
    /// Rien : deux capteurs, ou un capteur et sa propre assembly.
    Ignored,
    /// Un corps fait capteur sans déclaration : l'événement d'identité d'avant.
    Undeclared,
}

/// Dernière pose finie et dans le monde d'un corps, mémorisée pour la
/// restauration de R-181 (retour au dernier état valide sur NaN ou débordement).
#[derive(Debug, Clone, Copy)]
struct ValidPose {
    translation: Vec3,
    rotation: Quat,
}

/// Vitesse d'un corps au moment où la gestion d'activité l'a endormi (R-612, R-613) ;
/// `rapier` l'annule en l'endormant, son réveil la lui rend.
#[derive(Debug, Clone, Copy)]
struct ForcedSleep {
    linvel: Vec3,
    angvel: Vec3,
    /// Endormi par la dégradation (ADR-192, R-1890) : hors du rayon réduit ou du plafond réduit, là où le palier
    /// nominal l'aurait laissé simulé. Une commande de son conducteur ne le réveille pas.
    degraded: bool,
}

/// Le chemin d'un corps figé qu'on mène (ADR-183 D4) : d'où il part, où il arrive au prochain pas.
#[derive(Debug, Clone, Copy)]
struct FrozenTarget {
    body: BodyId,
    from: Pose,
    to: Pose,
}

/// Mouvement d'un corps juste avant un sous-pas : de quoi connaître la vitesse d'un de ses
/// points à l'approche d'un contact, avant que la résolution ne l'absorbe (R-615).
#[derive(Debug, Clone, Copy)]
struct PreStepMotion {
    linvel: Vec3,
    angvel: Vec3,
    center_of_mass: Vec3,
}

impl PreStepMotion {
    /// Vitesse du point `point` (repère monde local) du corps : `v + ω × (p − c)`.
    fn velocity_at(&self, point: Vec3) -> Vec3 {
        self.linvel + self.angvel.cross(point - self.center_of_mass)
    }
}

/// Collecteur d'événements de collision d'un sous-pas.
///
/// `rapier` appelle son gestionnaire pendant `step_with_events` ; on n'y retient
/// que les paires de colliders et le drapeau capteur, puis on reconstruit les
/// événements après le pas, où l'on a accès aux identités et aux paires de
/// contact. Le `Mutex` satisfait le `Send + Sync` du trait ; le monde étant
/// mono-thread, il n'est jamais contendu.
#[derive(Default)]
struct ContactCollector {
    started: std::sync::Mutex<Vec<(ColliderHandle, ColliderHandle, bool)>>,
    stopped: std::sync::Mutex<Vec<(ColliderHandle, ColliderHandle, bool)>>,
}

impl ContactCollector {
    fn take_started(&self) -> Vec<(ColliderHandle, ColliderHandle, bool)> {
        std::mem::take(&mut self.started.lock().expect("collecteur non empoisonné"))
    }

    fn take_stopped(&self) -> Vec<(ColliderHandle, ColliderHandle, bool)> {
        std::mem::take(&mut self.stopped.lock().expect("collecteur non empoisonné"))
    }
}

impl EventHandler for ContactCollector {
    fn handle_collision_event(
        &self,
        _bodies: &RigidBodySet,
        _colliders: &ColliderSet,
        event: CollisionEvent,
        _contact_pair: Option<&ContactPair>,
    ) {
        match event {
            CollisionEvent::Started(a, b, flags) => self
                .started
                .lock()
                .expect("collecteur non empoisonné")
                .push((a, b, flags.contains(CollisionEventFlags::SENSOR))),
            CollisionEvent::Stopped(a, b, flags) => self
                .stopped
                .lock()
                .expect("collecteur non empoisonné")
                .push((a, b, flags.contains(CollisionEventFlags::SENSOR))),
        }
    }

    fn handle_contact_force_event(
        &self,
        _dt: Real,
        _bodies: &RigidBodySet,
        _colliders: &ColliderSet,
        _contact_pair: &ContactPair,
        _total_force_magnitude: Real,
    ) {
        // Les forces de contact ne sont pas employées ici : les impulsions se
        // lisent sur la paire de contact après le pas.
    }
}

/// Une charge portée par un corps (ADR-217 D7) : un pavé plein, dans le repère du corps.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BodyLoad {
    /// Sa masse, en kg ; nulle, elle ne pèse rien.
    pub mass: f32,
    /// Son centre, en blocs.
    pub center: Vec3,
    /// Sa rotation.
    pub rotation: Quat,
    /// Ses côtés, en blocs.
    pub size: Vec3,
}

impl BodyLoad {
    /// Vrai pour une charge que le natif accepte (R-1110) : masse finie de 0 à
    /// [`ax_model::dm::commands::MAX_LOAD_MASS`], centre fini, rotation unitaire, côtés finis et strictement positifs.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        (0.0..=ax_model::dm::commands::MAX_LOAD_MASS).contains(&self.mass)
            && self.center.is_finite()
            && self.rotation.is_finite()
            && (self.rotation.length_squared() - 1.0).abs() < 1e-3
            && self.size.is_finite()
            && self.size.min_element() > 0.0
    }

    /// Ses propriétés de masse : celles d'un pavé plein homogène, `I = m (b² + c²) / 12` sur chacun de ses axes.
    fn mass_properties(&self) -> MassProperties {
        let square = self.size * self.size;
        let inertia = Vec3::new(
            square.y + square.z,
            square.x + square.z,
            square.x + square.y,
        ) * (self.mass / 12.0);
        MassProperties::with_principal_inertia_frame(self.center, self.mass, inertia, self.rotation)
    }
}

/// Un flotteur (ADR-213 D2) : une boîte posée dans le repère d'un corps, qui prend la place de ses octants dans l'eau.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BodyFloat {
    /// Son centre, dans le repère du corps, en blocs.
    pub center: Vec3,
    /// Sa rotation dans le repère du corps.
    pub rotation: Quat,
    /// Ses côtés, en blocs.
    pub size: Vec3,
    /// Son volume, en m³ : celui de sa boîte, ou celui que la definition déclare.
    pub volume: f32,
}

impl BodyFloat {
    /// Vrai pour un flotteur que le natif accepte (R-1110) : centre fini, rotation unitaire, côtés finis et
    /// strictement positifs, volume fini, strictement positif et au plus [`ax_model::dm::commands::MAX_FLOAT_VOLUME`].
    #[must_use]
    pub fn is_valid(&self) -> bool {
        self.center.is_finite()
            && self.rotation.is_finite()
            && (self.rotation.length_squared() - 1.0).abs() < 1e-3
            && self.size.is_finite()
            && self.size.min_element() > 0.0
            && self.volume > 0.0
            && self.volume <= ax_model::dm::commands::MAX_FLOAT_VOLUME
    }
}

/// Ce que le bloc `water` d'une definition dit d'un corps (ADR-213 D2).
#[derive(Debug, Clone, PartialEq, Default)]
pub struct BodyWater {
    /// Ses flotteurs ; vides, ses huit octants.
    pub floats: Vec<BodyFloat>,
    /// Les surfaces `Cd·A` de sa traînée dans l'eau, en m², sur ses axes x (de côté), y (vertical) et z (en avant) ;
    /// `None` : les faces de son emprise, `Cd` de 1.
    pub drag: Option<Vec3>,
    /// Son amortissement linéaire dans l'eau, en s⁻¹ ; `None` : la valeur par défaut, 0,5.
    pub damping: Option<f32>,
}

/// La masse d'un corps sans ses charges (ADR-217 D8) : sa masse telle quelle s'il n'en porte pas, au bit près ;
/// sinon son origine mise à l'échelle par `mass`.
fn unloaded_mass(
    origins: &HashMap<BodyId, MassProperties>,
    factors: &HashMap<BodyId, f32>,
    loads: &HashMap<BodyId, MassProperties>,
    id: BodyId,
    mass: f32,
) -> f32 {
    if !loads.contains_key(&id) {
        return mass;
    }
    origins.get(&id).map_or(mass, |origin| {
        origin.mass() * factors.get(&id).copied().unwrap_or(1.0)
    })
}

/// Pose rigide d'un corps : translation et rotation, sans échelle.
///
/// Exprimée en `f32` **relativement à l'origine flottante** de la dimension
/// (R-462) ; la composition avec la position monde en `f64` se fait à la
/// frontière (tranche 4). Les types viennent de `glam` via `ax_math` (R-460).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Pose {
    /// Translation locale, en blocs.
    pub translation: Vec3,
    /// Rotation, quaternion `(x, y, z, w)` (R-461).
    pub rotation: Quat,
}

/// Le compteur des rangs de naissance de R-613, que les grappes d'une dimension se partagent : un corps né dans une
/// grappe neuve n'y passe pas pour le plus ancien du plafond de corps actifs.
#[derive(Debug, Clone, Default)]
pub(crate) struct BirthClock(std::sync::Arc<AtomicU64>);

impl BirthClock {
    /// Le rang du prochain corps, que le compteur dépasse ensuite.
    fn take(&self) -> u64 {
        self.0.fetch_add(1, Ordering::Relaxed)
    }

    /// Que les prochains rangs dépassent `next` : les corps venus d'ailleurs restent plus anciens.
    pub(crate) fn at_least(&self, next: u64) {
        self.0.fetch_max(next, Ordering::Relaxed);
    }

    /// Le rang du prochain corps, sans le prendre.
    #[cfg(test)]
    pub(crate) fn next(&self) -> u64 {
        self.0.load(Ordering::Relaxed)
    }
}

/// Un monde physique — un par dimension (R-610).
///
/// Enveloppe le monde `rapier` (ADR-002) ; aucun de ses types ne franchit cette
/// frontière (R-1753). Le pas est **fixe** (R-990) : [`advance`](Self::advance)
/// accumule le temps réel et exécute des sous-pas de `fixed_dt`, sans spirale de
/// rattrapage. Mono-thread, ce qui suffit à la reproductibilité même-machine de
/// R-1020 (ADR-005) : la parallélisation à fusion ordonnée viendra plus tard.
pub struct PhysicsWorld {
    inner: RapierWorld,
    config: PhysicsConfig,
    /// L'origine flottante du monde (R-462, ADR-207 D2) : tout l'état de `rapier` et d'AXION est en coordonnées
    /// locales, `monde = origine + local`. Zéro à la création ; seul [`rebase`](Self::rebase) la déplace, en
    /// translatant tout l'état local d'un même vecteur.
    origin: FloatingOrigin,
    /// Temps écoulé non encore simulé, en s. Toujours dans `[0, fixed_dt)` après
    /// [`advance`](Self::advance).
    accumulator: f32,
    /// Vent de la dimension (§10.6, `physics.wind`), défaut nul.
    wind: Vec3,
    /// L'air déclaré de la dimension (ADR-214 D1) ; sans, [`STANDARD_AIR_DENSITY`](crate::forces::STANDARD_AIR_DENSITY) partout.
    air: Option<AirEnvironment>,
    /// Les rafales de la dimension (ADR-214 D2) ; sans, aucune.
    gusts: Option<Gusts>,
    /// L'instant des rafales, en s : `tick × 1/20` au dernier `SET_ENV_CLOCK`, plus les sous-pas faits depuis.
    gust_time: f64,
    /// Les zones d'environnement d'un mod (ADR-214 D3), dans leur ordre.
    zones: Vec<EnvironmentZone>,
    /// Vrai si le dernier sous-pas a posé la gravité d'une zone (ADR-220 D1).
    zone_gravity_applied: bool,
    /// Fluide de la dimension pour la flottabilité (§10.6) : une surface plate,
    /// absente par défaut. Les volumes d'eau **localisés** du monde vivent à part,
    /// dans `fluid_volumes`.
    fluid: Option<FluidEnvironment>,
    /// Volumes de fluide localisés du fournisseur de collision du monde (C-38, R-642),
    /// en coordonnées locales, par section 16³, dans l'ordre des sections (R-1020). Chaque
    /// section porte ses boîtes d'eau et la boîte qui les englobe.
    fluid_volumes: BTreeMap<[i32; 3], FluidSection>,
    /// Vrai si la dernière passe de [`Self::apply_aero_forces`] a posé des forces d'environnement, qu'il faudra
    /// retirer quand plus rien ne les repose (ADR-213 D1).
    environment_forces_posed: bool,
    /// Rôle de la simulation (C-40, R-662) : serveur autoritaire par défaut.
    mode: SimMode,
    /// Étapes exécutées au dernier tick, dans leur ordre, et leurs durées (C-40, R-660,
    /// R-661), observationnelles.
    stage_log: StageLog,
    /// Profils de force par corps. **Consultée par clé** pendant l'itération
    /// déterministe des corps `rapier`, jamais itérée elle-même : son ordre de
    /// parcours n'entre donc dans aucun résultat de simulation (R-1020).
    aero: HashMap<BodyId, AeroProfile>,
    /// Identités des corps, pour peupler les événements (§10.7).
    identity: HashMap<BodyId, BodyIdentity>,
    /// Corps de chaque assembly, par `handle_key`, dans l'ordre de leur identité : le premier
    /// est le corps racine, que l'entité suit (ADR-151 D2). L'assembly est l'unité
    /// d'activité, de garde-fou et de sommeil. Ordonnée (R-1020).
    members: BTreeMap<u64, Vec<BodyId>>,
    /// L'échelle des distances de la dimension (CAP-113, ADR-207 D5) : sans effet tant qu'elle vaut 1.
    distance_scale: crate::distance_scale::DistanceScale,
    /// L'échelle effective de chaque ensemble attaché au dernier tick, par `handle_key` de chacune de ses assemblies ;
    /// absente, elle vaut 1. Ordonnée (R-1020).
    effective_scales: BTreeMap<u64, f32>,
    /// L'échelle des distances propre à une assembly (A181, CAP-117), par `handle_key` : elle remplace pour elle celle
    /// de la dimension. Suit l'assembly d'une grappe à l'autre et part avec son dernier corps. Ordonnée (R-1020).
    assembly_scales: BTreeMap<u64, crate::distance_scale::DistanceScale>,
    /// Joints du monde (C-34, ADR-151 D4), par rang de création : l'ordre de l'étape 5 (R-1020).
    joints: BTreeMap<u64, joints::JointEntry>,
    /// Les couplages entre deux joints d'une assembly, par ordre de création (ADR-188).
    couplings: BTreeMap<u64, couplings::CouplingEntry>,
    next_coupling: u64,
    /// Rang du prochain joint créé.
    next_joint: u64,
    /// Attaches du monde (C-48, ADR-171 D6), par identifiant : l'ordre de leurs rapports (R-1020).
    attachments: BTreeMap<u32, attachments::AttachmentEntry>,
    /// Joints résolus au dernier sous-pas (R-631).
    joints_solved: usize,
    /// Ruptures de joints depuis la création du monde.
    joints_broken: u64,
    /// Assemblies dont l'état des joints vient d'être restauré (ADR-153 D3) : leurs joints sont
    /// rapportés au prochain tick, même endormies, puis plus qu'éveillées. Ordonnées (R-1020).
    joints_restored: BTreeSet<u64>,
    /// Celles du tick courant, que [`joints::JointEntry`] rapporte quoi qu'il arrive.
    joints_reported_once: BTreeSet<u64>,
    /// Matériau de contact de chaque collider d'assembly ou de tuile (DM-07, ADR-149) : son
    /// index, que portent les événements et par lequel une table nouvelle se propage, et son
    /// roulement (D6). Consultée par clé, jamais itérée (R-1020) : la propagation suit l'ordre
    /// des colliders de `rapier`.
    collider_materials: HashMap<ColliderHandle, ContactMaterial>,
    /// Les matériaux par cellule des champs de hauteurs du monde (ADR-180 D1).
    cell_materials: HashMap<ColliderHandle, CellMaterials>,
    /// Les boîtes des tuiles du monde, par section, dont le crochet de contact écarte les faces enfouies (ADR-202).
    world_solids: solids::WorldSolids,
    /// Le pied de chaque dernier segment de patte à collider (ADR-219 D6), au sous-pas : le crochet de contact retire
    /// les points de ce collider à son voisinage.
    leg_feet: HashMap<ColliderHandle, Vec3>,
    /// Les surfaces mobiles des assemblies (ADR-216 D5, D6).
    moving_surfaces: surfaces::MovingSurfaces,
    /// Les véhicules, dans leur ordre d'apparition (ADR-159).
    vehicles: Vec<vehicles::Vehicle>,
    /// Les voies et les bogies des véhicules sur rails (ADR-218).
    rails: rails::Rails,
    /// Dernier état de sommeil connu de chaque corps dynamique, pour détecter les
    /// transitions SLEEP/WAKE. Consultée par clé, jamais itérée (R-1020).
    sleep_state: HashMap<BodyId, bool>,
    /// Lot d'événements du tick courant (§10.7), vidé par `drain_events`.
    events: Vec<PhysicsEvent>,
    /// Plafond d'événements par tick (R-1011).
    max_events_per_tick: usize,
    /// Seuil d'impulsion sous lequel un CONTACT_IMPULSE ne remonte pas (R-1012).
    contact_event_threshold: f32,
    /// Sillages comptés au plus par corps (`physics.wake_max_per_body`, ADR-214 D8).
    wake_max_per_body: usize,
    /// Les paires d'assemblies dont la collision est écartée le temps de se dégager (ADR-214 D10), par clés d'assembly.
    exclusions: BTreeMap<(u64, u64), exclusions::PairExclusion>,
    /// Les corps de ces assemblies, avec la clé de la leur : ce que le crochet de contact consulte.
    excluded_bodies: HashMap<RigidBodyHandle, u64>,
    /// Compteur cumulé d'événements perdus faute de place (R-1011, aucune perte
    /// silencieuse).
    dropped_events: u64,
    /// Compteur cumulé d'événements fondus, au-delà du plafond, dans celui de leur paire
    /// déjà au lot (R-1011) : leur détail n'est pas transmis, ce qui se compte aussi.
    aggregated_events: u64,
    /// Place au lot du premier événement de chaque identité (genre, assemblies, nodes),
    /// pour l'agrégation au-delà du plafond (R-1011). Consultée par clé, jamais itérée
    /// (R-1020) ; vidée avec le lot.
    event_slots: HashMap<EventKey, usize>,
    /// L'impulsion la plus forte de chaque paire de colliders depuis le début du tick
    /// (R-1011, ADR-146) : versée au lot une fois, après le dernier sous-pas, dans l'ordre
    /// des clés (R-1020).
    tick_impulses: BTreeMap<(u64, u64), PhysicsEvent>,
    /// Pour chaque paire au contact d'une entité vanilla, la somme depuis le début du tick de ses impulsions,
    /// normale puis tangentielle (ADR-123 §7) : celles que son événement rapporte. Consultée par clé.
    tick_entity_impulses: BTreeMap<(u64, u64), (f32, f32)>,
    /// Bornes de vitesse propres à un corps (R-180). À défaut, les valeurs par
    /// défaut de la fiche (300 m/s, 100 rad/s) s'appliquent. Consultée par clé,
    /// jamais itérée (R-1020).
    velocity_limits: HashMap<BodyId, (f32, f32)>,
    /// Dernière pose valide connue de chaque corps, pour la restauration R-181.
    /// Semée à la création du corps. Consultée par clé, jamais itérée (R-1020).
    last_valid: HashMap<BodyId, ValidPose>,
    /// Drapeaux de garde-fou du tick courant (R-180 CLAMPED), peuplés pendant
    /// `advance` et lus par `body_states`. Reconstruits à chaque `advance` :
    /// un corps clampé à un tick antérieur ne le reste pas. Consultée par clé,
    /// jamais itérée (R-1020).
    guard_flags: HashMap<BodyId, u32>,
    /// Instant simulé de la dernière journalisation de clamp par corps, pour le
    /// débit d'au plus une par minute (R-180). Consultée par clé (R-1020).
    clamp_journal_at: HashMap<BodyId, f64>,
    /// Horloge simulée cumulée, en s, qui cadence le débit de journalisation.
    sim_clock: f64,
    /// Nombre cumulé de clamps journalisés (R-180), après filtrage par le débit.
    clamp_journal_count: u64,
    /// Nombre cumulé d'états invalides restaurés (R-181, `E-2030`).
    invalid_state_count: u64,
    /// Nombre cumulé d'emprises incalculables (ADR-120). Atomique parce que le
    /// rapport se produit en lecture (`&self`) ; aucun accès concurrent n'existe
    /// aujourd'hui, l'ordre relâché suffit.
    bounds_unavailable: AtomicU64,
    /// Corps endormis par la gestion d'activité (R-612, R-613), avec la vitesse qu'ils
    /// avaient. L'entrée disparaît dès que le corps se réveille — de notre fait, ou de
    /// celui du solveur (un contact qui commence) : il repart alors de son état courant.
    /// Consultée par clé, jamais itérée (R-1020).
    forced_sleep: HashMap<BodyId, ForcedSleep>,
    /// Les assemblies figées (ADR-183 D3), chacune avec les corps que le gel a rendus cinématiques.
    frozen: HashMap<u64, Vec<BodyId>>,
    /// Où mener les corps figés au prochain pas (ADR-183 D4).
    frozen_targets: HashMap<u64, Vec<FrozenTarget>>,
    /// Les assemblies qu'un joueur conduit (`SET_PILOTED`, ADR-192 D5), par clé.
    piloted: HashSet<u64>,
    /// Les corps que le palier `SAFE` tient figés, par clé d'assembly (ADR-192 D5).
    safe_held: BTreeMap<u64, Vec<safe::SafeHeld>>,
    /// Forces et couples demandés pour le prochain pas (ADR-183 D1), dans l'ordre de leurs commandes (R-1020) ;
    /// vidés après lui.
    external: Vec<ExternalForce>,
    /// Rang de création de chaque corps, l'ancienneté de R-613 : l'ordre d'itération de
    /// `rapier` réutilise les emplacements libérés et n'en donne qu'une approximation.
    /// Consultée par clé, jamais itérée (R-1020).
    births: HashMap<BodyId, u64>,
    /// Moitié de la plus petite dimension de chaque corps dynamique (fiche 5.23) : quand le
    /// corps parcourt plus que cela en un sous-pas, sa CCD complète s'active d'elle-même.
    /// Consultée par clé, jamais itérée (R-1020).
    ccd_threshold: HashMap<BodyId, f32>,
    /// Corps dont la CCD est déclarée (definition, API) : toujours active, jamais basculée.
    ccd_declared: HashSet<BodyId>,
    /// La masse d'origine des corps dont un réglage a mis la masse à l'échelle (ADR-167 D6) ou chargés (ADR-217 D7).
    mass_origins: HashMap<BodyId, MassProperties>,
    /// Ce que pèse chaque collider dont la forme a été refaite, ou dont la masse est passée dans l'origine de son corps
    /// (ADR-238 D4).
    refit_masses: HashMap<ColliderHandle, refit::RefitMass>,
    /// Le facteur de `mass` de chaque corps mis à l'échelle (ADR-167 D6), 1 sans entrée : les charges se composent
    /// après lui (ADR-217 D7). Consultée par clé, jamais itérée (R-1020).
    mass_factors: HashMap<BodyId, f32>,
    /// La somme des charges portées par chaque corps chargé (ADR-217 D7), sans entrée pour un corps sans charge.
    /// Consultée par clé, jamais itérée (R-1020).
    body_loads: HashMap<BodyId, MassProperties>,
    /// Ce que le bloc `water` d'une definition dit de chaque corps (ADR-213 D2) : ses flotteurs, sa traînée et son
    /// amortissement dans l'eau ; sans entrée, les huit octants et les valeurs par défaut. Consultée par clé, jamais
    /// itérée (R-1020).
    body_water: HashMap<BodyId, BodyWater>,
    /// Le compteur des rangs de naissance, commun aux grappes de la dimension (R-613).
    birth_clock: BirthClock,
    /// Mouvement des corps éveillés et non fixes juste avant le sous-pas en cours : la
    /// vitesse relative d'un contact se lit là, à l'approche — lue après la résolution,
    /// elle vaudrait zéro au moment même d'un choc (R-615). Relevé à chaque sous-pas ;
    /// consulté par clé, jamais itéré (R-1020).
    pre_step: HashMap<RigidBodyHandle, PreStepMotion>,
    /// Palier 1 de la dégradation appliqué (§25.6, FM-21) : une itération de solveur et un
    /// sous-pas de moins que la configuration.
    solver_degraded: bool,
    /// Surveillance des empilements (FM-22) : départ et chemin de chaque corps éveillé sur
    /// la fenêtre d'une seconde simulée en cours. Consultée par clé, jamais itérée (R-1020).
    stack_watch: HashMap<BodyId, StackWatch>,
    /// Sous-pas écoulés dans la fenêtre FM-22 en cours.
    stack_window_substeps: u32,
    /// Corps amortis au palier 1 à la fin de la fenêtre précédente : encore instables, ils
    /// passent au palier 2. Consultée par clé (R-1020).
    stack_damped: HashSet<BodyId>,
    /// Les corps qu'une commande a réveillés pendant la fenêtre FM-22 en cours — conduite, moteur de joint, force de l'API :
    /// qui les commande les garde, FM-22 ne les prend pas pour une pièce coincée.
    stack_commanded: HashSet<BodyId>,
    /// Amortissements linéaire et angulaire d'origine des corps portés à
    /// [`STACK_DAMPING`] par FM-22, rendus quand l'empilement se calme ou s'endort.
    /// Consultée par clé (R-1020).
    damping_backup: HashMap<BodyId, (f32, f32)>,
    /// Proxies des entités vanilla du tick (R-614) : entité → corps cinématique. Ordonnée :
    /// parcours déterministe (R-1020).
    proxies: BTreeMap<u32, ProxyBody>,
    /// Entité de chaque collider de proxy, pour l'identité des événements (ADR-123 §6).
    /// Consultée par clé, jamais itérée (R-1020).
    proxy_colliders: HashMap<ColliderHandle, u32>,
    /// Colliders des proxies retirés à la dernière synchronisation, gardés jusqu'à la
    /// suivante : la fin de leurs contacts, émise au pas qui suit, porte encore leur entité.
    /// Consultée par clé (R-1020).
    departed_proxy_colliders: HashMap<ColliderHandle, u32>,
    /// Les capteurs déclarés (ADR-174 D5) : leur assembly et leur rang, pour l'identité de leurs événements.
    /// Consultée par clé (R-1020) ; un collider retiré y reste jusqu'à la fin des événements du pas.
    declared_sensors: HashMap<ColliderHandle, (Handle, u32)>,
    /// Le collider de chaque capteur déclaré, par assembly et par rang : un second `SET_SENSOR` le remplace.
    sensor_slots: BTreeMap<(u64, u32), ColliderHandle>,
    /// L'identité des colliders d'un corps retiré, gardée jusqu'à la fin des événements du pas qui suit : la sortie
    /// d'un capteur, émise après le retrait, dit encore qui en sort (ADR-174 D5). Consultée par clé (R-1020).
    departed_colliders: HashMap<ColliderHandle, BodyIdentity>,
    /// Le solveur d'impacts (C-41, ADR-235).
    impacts: impacts::ImpactState,
    /// La chaîne de dommage (C-35, ADR-236).
    damage: damage::DamageState,
}

/// Le corps cinématique d'un proxy d'entité et la forme qu'il porte.
#[derive(Debug, Clone, Copy)]
struct ProxyBody {
    /// Masse du proxy, `0` pour un corps cinématique (ADR-178 D6).
    mass: f32,
    body: BodyId,
    collider: ColliderHandle,
    shape: ProxyShape,
    half_extents: [f32; 3],
}

/// Départ et chemin d'un corps sur la fenêtre FM-22 en cours.
#[derive(Debug, Clone, Copy)]
struct StackWatch {
    start: Vec3,
    last: Vec3,
    path: f32,
    /// Le plus loin de `start` que le corps soit allé.
    reach: f32,
    start_rotation: Quat,
    /// Le plus petit `|q₀·q|` : le cosinus de la moitié du plus grand angle pris depuis `start_rotation`.
    facing: f32,
}

/// Amortissement linéaire et angulaire du palier 1 de FM-22 : à 1/60 s par sous-pas, la
/// vitesse se divise par deux en environ 0,15 s (ADR-123 §10).
const STACK_DAMPING: f32 = 5.0;

/// Durée d'une fenêtre de surveillance FM-22, en secondes simulées (ADR-123 §10).
const STACK_WINDOW_SECONDS: f32 = 1.0;

/// Un corps instable parcourt plus de ce multiple du seuil de sommeil sur une fenêtre,
/// sans s'éloigner de plus du seuil lui-même : il s'agite sur place (ADR-123 §10).
const STACK_PATH_FACTOR: f32 = 10.0;

/// États et emprises des corps rapportés par un tick (DM-08, ADR-120).
///
/// Deux tableaux parallèles, produits par un même parcours : `bounds[i]` est
/// l'emprise du corps de `states[i]`. C'est la forme dans laquelle ils
/// traversent la frontière, l'un après l'autre dans `SIM_OUT`.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct BodyReports {
    /// États des corps.
    pub states: Vec<BodyState>,
    /// Emprises des mêmes corps, dans le même ordre.
    pub bounds: Vec<BodyBounds>,
    /// États des joints des assemblies éveillées, après les emprises dans `SIM_OUT` (ADR-151
    /// D7).
    pub joints: Vec<JointState>,
    /// États des roues des véhicules éveillés, après les joints dans `SIM_OUT` (ADR-159 D9).
    pub wheels: Vec<WheelReport>,
    /// États des motopropulseurs des véhicules éveillés, après les roues dans `SIM_OUT` (ADR-163 D1).
    pub vehicles: Vec<VehicleReport>,
    /// États des attaches, après les états complets exportés dans `SIM_OUT` (ADR-171 D6, schéma 7).
    pub attachments: Vec<ax_model::dm::attachments::AttachmentReport>,
    /// États des couplages éveillés, après les attaches dans `SIM_OUT` (ADR-201 D2, schéma 11).
    pub couplings: Vec<ax_model::dm::joints::CouplingState>,
    /// États des propulseurs des véhicules éveillés, après les couplages dans `SIM_OUT` (ADR-204 D3, schéma 12).
    pub thrusters: Vec<ax_model::dm::vehicle::ThrusterReport>,
    /// L'environnement des mêmes corps que `states`, dans le même ordre, après les propulseurs dans `SIM_OUT`
    /// (ADR-204 D5, schéma 13).
    pub environments: Vec<ax_model::dm::physics::BodyEnvironment>,
    /// États des bogies, après les environnements dans `SIM_OUT` (ADR-218 D10, schéma 17).
    pub bogies: Vec<ax_model::dm::vehicle::BogieReport>,
    /// La pose de chaque patte des marcheurs éveillés (ADR-219 D5).
    pub legs: Vec<ax_model::dm::vehicle::LegReport>,
    /// Les surfaces à incidence des véhicules éveillés, après les pattes dans `SIM_OUT` (ADR-214 D4, schéma 18).
    pub surfaces: Vec<ax_model::dm::vehicle::SurfaceReport>,
    /// Les enveloppes des véhicules éveillés, après les surfaces dans `SIM_OUT` (ADR-214 D7, schéma 18 prolongé).
    pub envelopes: Vec<ax_model::dm::vehicle::EnvelopeReport>,
    /// Les chenilles des véhicules éveillés, après les enveloppes dans `SIM_OUT` (ADR-217 D6, schéma 20).
    pub tracks: Vec<ax_model::dm::tracks::TrackReport>,
    /// La température du moteur et des propulseurs des véhicules éveillés, après les chenilles dans `SIM_OUT` (ADR-214 D6,
    /// schéma 21).
    pub thermals: Vec<ax_model::dm::vehicle::ThermalReport>,
    /// La réduction de traînée que chaque véhicule éveillé a subie dans des sillages, après les températures dans `SIM_OUT`
    /// (ADR-214 D8, schéma 22).
    pub wakes: Vec<ax_model::dm::vehicle::WakeReport>,
    /// L'état de chaque marcheur éveillé, que Java sauvegarde, après les sillages dans `SIM_OUT` (ADR-219 D8, schéma 23).
    pub walkers: Vec<ax_model::dm::state::AssemblyStateReport>,
}

impl BodyReports {
    /// Ajoute les rapports d'un autre lot à la suite de celui-ci, en gardant
    /// l'appariement.
    pub fn append(&mut self, mut other: BodyReports) {
        self.states.append(&mut other.states);
        self.bounds.append(&mut other.bounds);
        self.joints.append(&mut other.joints);
        self.wheels.append(&mut other.wheels);
        self.vehicles.append(&mut other.vehicles);
        self.attachments.append(&mut other.attachments);
        self.couplings.append(&mut other.couplings);
        self.thrusters.append(&mut other.thrusters);
        self.environments.append(&mut other.environments);
        self.bogies.append(&mut other.bogies);
        self.legs.append(&mut other.legs);
        self.surfaces.append(&mut other.surfaces);
        self.envelopes.append(&mut other.envelopes);
        self.tracks.append(&mut other.tracks);
        self.thermals.append(&mut other.thermals);
        self.wakes.append(&mut other.wakes);
        self.walkers.append(&mut other.walkers);
    }
}

/// Compteurs cumulés d'un monde : ce qu'il n'a pas pu faire ou a dû corriger, sans jamais
/// le taire. Le pilote les additionne sur toutes les dimensions, détruites comprises
/// (R-610) : un tel compteur ne décroît jamais.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct WorldCounters {
    /// Événements perdus faute de place dans un lot (R-1011).
    pub dropped_events: u64,
    /// Événements fondus, au-delà du plafond, dans celui de leur paire (R-1011).
    pub aggregated_events: u64,
    /// Clamps de vitesse journalisés, au débit d'un par corps et par minute (R-180).
    pub clamp_journal: u64,
    /// États non finis ou hors du monde restaurés (R-181, `E-2030`).
    pub invalid_states: u64,
    /// Emprises incalculables, rapportées comme la boîte nulle (ADR-120).
    pub bounds_unavailable: u64,
}

impl core::ops::Add for WorldCounters {
    type Output = Self;

    fn add(self, other: Self) -> Self {
        Self {
            dropped_events: self.dropped_events + other.dropped_events,
            aggregated_events: self.aggregated_events + other.aggregated_events,
            clamp_journal: self.clamp_journal + other.clamp_journal,
            invalid_states: self.invalid_states + other.invalid_states,
            bounds_unavailable: self.bounds_unavailable + other.bounds_unavailable,
        }
    }
}

impl core::ops::AddAssign for WorldCounters {
    fn add_assign(&mut self, other: Self) {
        *self = *self + other;
    }
}

impl PhysicsWorld {
    /// Crée un monde vide à partir d'une configuration.
    #[must_use]
    pub fn new(config: PhysicsConfig) -> Self {
        let mut inner = RapierWorld::new();
        // `rapier` 0.35 emploie `glam` (par `glamx`), unifié à la version
        // d'AXION : le vecteur de gravité se pose sans conversion.
        inner.gravity = config.gravity;
        let params = &mut inner.integration_parameters;
        params.dt = config.fixed_dt();
        // rapier 0.35 emploie un solveur TGS-soft, distinct du couple
        // vélocité/position du CDC ; la correspondance est consignée dans
        // ADR-112. Au moins une itération, sans quoi rapier ne progresse pas.
        params.num_solver_iterations = config.velocity_iterations.max(1) as usize;
        params.num_internal_pgs_iterations = config.position_iterations.max(1) as usize;
        // Frottement de Coulomb, une contrainte par point de contact : le modèle
        // « simplifié », défaut de rapier, n'en résout qu'une par groupe de quatre et
        // ne rend aucune impulsion tangentielle, que R-615 exige (ADR-112).
        params.friction_model = rapier3d::prelude::FrictionModel::Coulomb;
        Self {
            inner,
            config,
            origin: FloatingOrigin::new(DVec3::ZERO),
            accumulator: 0.0,
            wind: Vec3::ZERO,
            air: None,
            gusts: None,
            gust_time: 0.0,
            zones: Vec::new(),
            zone_gravity_applied: false,
            fluid: None,
            fluid_volumes: BTreeMap::new(),
            environment_forces_posed: false,
            mode: SimMode::default(),
            stage_log: StageLog::default(),
            aero: HashMap::new(),
            identity: HashMap::new(),
            members: BTreeMap::new(),
            distance_scale: crate::distance_scale::DistanceScale::NONE,
            effective_scales: BTreeMap::new(),
            assembly_scales: BTreeMap::new(),
            joints: BTreeMap::new(),
            couplings: BTreeMap::new(),
            next_coupling: 0,
            next_joint: 0,
            attachments: BTreeMap::new(),
            joints_solved: 0,
            joints_broken: 0,
            joints_restored: BTreeSet::new(),
            joints_reported_once: BTreeSet::new(),
            collider_materials: HashMap::new(),
            cell_materials: HashMap::new(),
            world_solids: solids::WorldSolids::default(),
            leg_feet: HashMap::new(),
            moving_surfaces: surfaces::MovingSurfaces::default(),
            vehicles: Vec::new(),
            rails: rails::Rails::default(),
            sleep_state: HashMap::new(),
            events: Vec::new(),
            max_events_per_tick: DEFAULT_MAX_EVENTS_PER_TICK,
            contact_event_threshold: DEFAULT_CONTACT_EVENT_THRESHOLD,
            wake_max_per_body: wake::DEFAULT_MAX_PER_BODY,
            exclusions: BTreeMap::new(),
            excluded_bodies: HashMap::new(),
            dropped_events: 0,
            aggregated_events: 0,
            event_slots: HashMap::new(),
            tick_impulses: BTreeMap::new(),
            tick_entity_impulses: BTreeMap::new(),
            velocity_limits: HashMap::new(),
            last_valid: HashMap::new(),
            guard_flags: HashMap::new(),
            clamp_journal_at: HashMap::new(),
            sim_clock: 0.0,
            clamp_journal_count: 0,
            invalid_state_count: 0,
            bounds_unavailable: AtomicU64::new(0),
            forced_sleep: HashMap::new(),
            frozen: HashMap::new(),
            frozen_targets: HashMap::new(),
            piloted: HashSet::new(),
            safe_held: BTreeMap::new(),
            external: Vec::new(),
            births: HashMap::new(),
            ccd_threshold: HashMap::new(),
            ccd_declared: HashSet::new(),
            mass_origins: HashMap::new(),
            refit_masses: HashMap::new(),
            mass_factors: HashMap::new(),
            body_loads: HashMap::new(),
            body_water: HashMap::new(),
            birth_clock: BirthClock::default(),
            pre_step: HashMap::new(),
            solver_degraded: false,
            stack_watch: HashMap::new(),
            stack_window_substeps: 0,
            stack_damped: HashSet::new(),
            stack_commanded: HashSet::new(),
            damping_backup: HashMap::new(),
            proxies: BTreeMap::new(),
            proxy_colliders: HashMap::new(),
            departed_proxy_colliders: HashMap::new(),
            declared_sensors: HashMap::new(),
            sensor_slots: BTreeMap::new(),
            departed_colliders: HashMap::new(),
            impacts: impacts::ImpactState::default(),
            damage: damage::DamageState::default(),
        }
    }

    /// Ajoute un corps et son collider ; renvoie sa référence.
    ///
    /// La forme est validée **avant** la création du corps : si elle est refusée
    /// (§10.3), rien n'est inséré dans le monde.
    ///
    /// # Errors
    /// [`BodyError`] si la forme est invalide — enveloppe convexe hors de 4..256
    /// points ou dégénérée, composé vide ou de plus de 64 formes filles.
    pub fn add_body(
        &mut self,
        kind: BodyKind,
        position: Vec3,
        rotation: Quat,
        shape: Shape,
    ) -> Result<BodyId, BodyError> {
        // Un seul collider, densité neutre 1.0 (défaut rapier) : ce chemin sert la
        // collision et le mouvement, pas la masse déclarée — voir `add_assembly`.
        self.add_assembly(
            kind,
            position,
            rotation,
            &[BodyCollider {
                shape,
                density: 1.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
    }

    /// Ajoute un corps composé d'un ou plusieurs colliders, chacun avec sa densité
    /// et sa pose relative ; renvoie sa référence.
    ///
    /// rapier somme les propriétés de masse des colliders : la masse, le centre de
    /// masse et l'inertie du corps découlent des **densités déclarées** (R-622,
    /// moitié « calculée depuis les densités »), un collider par matériau. Les
    /// propriétés sont recalculées dès l'insertion, sans attendre un pas.
    ///
    /// Toutes les formes sont validées **avant** toute insertion : si l'une est
    /// refusée (§10.3), rien n'entre dans le monde.
    ///
    /// # Errors
    /// [`BodyError`] à la première forme invalide — enveloppe convexe hors de
    /// 4..256 points ou dégénérée, composé vide ou de plus de 64 formes filles.
    pub fn add_assembly(
        &mut self,
        kind: BodyKind,
        position: Vec3,
        rotation: Quat,
        colliders: &[BodyCollider],
    ) -> Result<BodyId, BodyError> {
        // INV-13 (R-970) : les formes concaves du monde — ici `Heightfield` — ne
        // vivent que sur du décor non dynamique. Refus avant toute construction.
        if matches!(kind, BodyKind::Dynamic)
            && colliders
                .iter()
                .any(|collider| shape_forbids_dynamic(&collider.shape))
        {
            return Err(BodyError::HeightfieldOnDynamicBody);
        }
        // Valider toutes les formes d'abord : un corps à moitié inséré serait pire
        // qu'un refus propre.
        let mut shapes = Vec::with_capacity(colliders.len());
        for collider in colliders {
            shapes.push(shared_shape_of(&collider.shape)?);
        }
        let ccd_threshold = shapes
            .iter()
            .map(|shape| half_thinnest_extent(&**shape))
            .fold(f32::INFINITY, f32::min);

        let body_type = match kind {
            BodyKind::Static => RigidBodyType::Fixed,
            BodyKind::Kinematic => RigidBodyType::KinematicPositionBased,
            BodyKind::Dynamic => RigidBodyType::Dynamic,
        };
        let mut body = RigidBodyBuilder::new(body_type)
            .pose(RapierPose::from_parts(position, rotation))
            .build();
        // Seuils de sommeil de la fiche 5.23 ; l'angulaire diffère du défaut
        // rapier (ADR-112). Inerte sur un corps non dynamique.
        let activation = body.activation_mut();
        activation.normalized_linear_threshold = self.config.sleep_linear_threshold;
        activation.angular_threshold = self.config.sleep_angular_threshold;
        activation.time_until_sleep = self.config.sleep_time;

        let handle = self.inner.bodies.insert(body);
        for (shape, collider) in shapes.into_iter().zip(colliders) {
            let built = ColliderBuilder::new(shape)
                .density(collider.density)
                // Friction et restitution du matériau de contact (R-643) et leurs modes
                // (ADR-149 D3) : ce que rapier combine au contact.
                .friction(collider.material.friction)
                .restitution(collider.material.restitution)
                .friction_combine_rule(solver_rule(collider.material.friction_combine))
                .restitution_combine_rule(solver_rule(collider.material.restitution_combine))
                .position(RapierPose::from_parts(
                    collider.translation,
                    collider.rotation,
                ))
                .active_events(ActiveEvents::COLLISION_EVENTS)
                .build();
            let inserted =
                self.inner
                    .colliders
                    .insert_with_parent(built, handle, &mut self.inner.bodies);
            self.collider_materials.insert(inserted, collider.material);
        }
        self.judge_seams(handle);
        // Masse à jour dès la création : recalcul depuis les colliders, sans
        // attendre un pas de simulation (utile aux lectures immédiates de masse).
        if let Some(body) = self.inner.bodies.get_mut(handle) {
            body.recompute_mass_properties_from_colliders(&self.inner.colliders);
        }

        let id = BodyId::from_handle(handle);
        self.births.insert(id, self.birth_clock.take());
        if matches!(kind, BodyKind::Dynamic) && ccd_threshold.is_finite() {
            self.ccd_threshold.insert(id, ccd_threshold);
        }
        // Pose de départ comme premier état valide, si elle l'est : une
        // restauration R-181 dès le premier sous-pas a alors un repli fini vers
        // lequel revenir. Un corps placé hors du monde n'est pas semé — on ne
        // reviendrait pas à une pose invalide ; à défaut de repli, la
        // restauration le parque à l'origine, endormi.
        if state_is_valid(position, rotation, Vec3::ZERO, Vec3::ZERO) {
            self.last_valid.insert(
                id,
                ValidPose {
                    translation: position,
                    rotation,
                },
            );
        }
        Ok(id)
    }

    /// {@return la masse du corps, en kg, ou `None` s'il n'existe pas}
    ///
    /// Somme des masses de ses colliders (densité × volume, R-622), ou masse
    /// déclarée ([`Self::apply_body_desc`]). Un corps statique ou cinématique est
    /// de masse infinie pour le solveur, mais rapier rapporte encore celle de ses
    /// colliders (vérifié par `t312_un_corps_statique_ignore_sa_description`).
    #[must_use]
    pub fn body_mass(&self, id: BodyId) -> Option<f32> {
        self.inner.bodies.get(id.handle()).map(RigidBody::mass)
    }

    /// La masse, le centre de masse (repère local du monde) et le tenseur d'inertie autour de lui (repère du monde) d'une
    /// assembly entière, ses corps dynamiques réunis (ADR-211 D10, CAP-114) : la somme des masses, le barycentre, et la
    /// somme des tenseurs de chaque corps tournés dans le monde et déplacés au centre commun (théorème de
    /// Huygens-Steiner). `None` pour une assembly sans corps dynamique ici.
    #[must_use]
    pub fn assembly_mass_properties(&self, assembly: Handle) -> Option<(f32, Vec3, Mat3)> {
        let members = self.members.get(&handle_key(assembly))?;
        let bodies: Vec<&RigidBody> = members
            .iter()
            .filter_map(|id| self.inner.bodies.get(id.handle()))
            .filter(|body| body.is_dynamic())
            .collect();
        let mass: f32 = bodies.iter().map(|body| body.mass()).sum();
        if bodies.is_empty() || mass.is_nan() || mass <= 0.0 {
            return None;
        }
        let centre = bodies
            .iter()
            .map(|body| body.mass_properties().world_com * body.mass())
            .fold(Vec3::ZERO, |sum, moment| sum + moment)
            / mass;
        let mut inertia = Mat3::ZERO;
        for body in bodies {
            let rotation = Mat3::from_quat(*body.rotation());
            let local = body
                .mass_properties()
                .local_mprops
                .reconstruct_inertia_matrix();
            let d = body.mass_properties().world_com - centre;
            let shift = Mat3::from_diagonal(Vec3::splat(d.length_squared()))
                - Mat3::from_cols(d * d.x, d * d.y, d * d.z);
            inertia += rotation * local * rotation.transpose() + shift * body.mass();
        }
        Some((mass, centre, inertia))
    }

    /// Multiplie la densité de chaque collider d'un corps par `factor`, et la masse déclarée
    /// qui les remplace s'il en porte une, puis recalcule sa masse : la masse d'une assembly se
    /// répartit ainsi entre ses corps (ADR-151 D2), centre de masse et forme de l'inertie
    /// gardés. Un centre de masse déclaré seul fait passer la masse des densités en masse
    /// déclarée ([`Self::apply_body_desc`], R-622) : sans elle, la part de l'assembly ne
    /// l'atteignait pas. Sans effet sur un corps absent.
    pub fn scale_density(&mut self, id: BodyId, factor: f32) {
        let colliders = match self.inner.bodies.get(id.handle()) {
            Some(body) => body.colliders().to_vec(),
            None => return,
        };
        for handle in colliders {
            if let Some(collider) = self.inner.colliders.get_mut(handle) {
                collider.set_density(collider.density() * factor);
            }
        }
        if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
            match body
                .mass_properties()
                .additional_local_mprops
                .as_deref()
                .copied()
            {
                Some(RigidBodyAdditionalMassProps::MassProps(declared)) => {
                    body.set_additional_mass_properties(
                        MassProperties::with_inertia_matrix(
                            declared.local_com,
                            declared.mass() * factor,
                            declared.reconstruct_inertia_matrix() * factor,
                        ),
                        true,
                    );
                }
                Some(RigidBodyAdditionalMassProps::Mass(declared)) => {
                    body.set_additional_mass(declared * factor, true);
                }
                None => {}
            }
            body.recompute_mass_properties_from_colliders(&self.inner.colliders);
        }
    }

    /// Met la masse d'un corps à l'échelle de sa masse d'origine (ADR-167 D6, `mass`) : masse et inertie multipliées
    /// par `factor`, centre de masse gardé. La première fois, les propriétés du corps — densités de ses colliders et
    /// masse déclarée — sont gardées comme origine et passent toutes en masse déclarée ; chaque appel repart d'elles,
    /// si bien que `factor = 1` rend la masse d'origine. Le corps est réveillé. Sans effet sur un corps absent ou non
    /// dynamique, ou pour un facteur qui n'est pas strictement positif et fini ; sans effet non plus pour `factor = 1`
    /// sur un corps jamais mis à l'échelle, qui garde sa masse au bit près et son sommeil — tout réglage d'un autre
    /// paramètre porte la masse à sa base.
    pub fn scale_body_mass(&mut self, id: BodyId, factor: f32) {
        if !(factor > 0.0 && factor.is_finite()) {
            return;
        }
        let handle = id.handle();
        let colliders = match self.inner.bodies.get(handle) {
            Some(body) if body.is_dynamic() => body.colliders().to_vec(),
            _ => return,
        };
        if factor == 1.0 && !self.mass_origins.contains_key(&id) {
            return;
        }
        self.mass_factors.insert(id, factor);
        self.compose_body_mass(id, &colliders, true);
    }

    /// Pose les charges portées d'un corps (ADR-217 D7) : chacune est un pavé plein, de masse, de centre, de rotation
    /// et de côtés donnés dans le repère du corps, ajouté à sa masse d'origine mise à l'échelle par `mass`. Masse,
    /// centre de masse et inertie sont recomposés depuis cette origine : les appels ne s'accumulent pas, et une liste
    /// vide — ou de masses nulles — rend la masse d'avant les charges, au bit près pour un corps que `mass` n'a pas
    /// réglé. Le corps est réveillé. Faux, sans effet, sur un corps absent ou non dynamique ; une liste sans masse sur
    /// un corps sans charge ne le touche pas.
    pub fn set_body_loads(&mut self, id: BodyId, loads: &[BodyLoad]) -> bool {
        let colliders = match self.inner.bodies.get(id.handle()) {
            Some(body) if body.is_dynamic() => body.colliders().to_vec(),
            _ => return false,
        };
        let sum = loads
            .iter()
            .filter(|load| load.mass > 0.0)
            .fold(MassProperties::default(), |sum, load| {
                sum + load.mass_properties()
            });
        if sum.mass() > 0.0 {
            self.body_loads.insert(id, sum);
        } else if self.body_loads.remove(&id).is_none() {
            return true;
        }
        self.compose_body_mass(id, &colliders, true);
        true
    }

    /// Pose ce que le bloc `water` d'une definition dit d'un corps (ADR-213 D2) : ses flotteurs, sa traînée et son
    /// amortissement dans l'eau. Une description vide (sans flotteur, ni traînée, ni amortissement) rend le corps à ses
    /// octants et aux valeurs par défaut, au bit près. Un flotteur que [`BodyFloat::is_valid`] refuse est ignoré ; une
    /// traînée ou un amortissement négatifs ou non finis sont ignorés. Le corps est réveillé quand ce qu'il a change.
    /// Faux, sans effet, sur un corps absent.
    pub fn set_body_water(&mut self, id: BodyId, water: BodyWater) -> bool {
        if self.inner.bodies.get(id.handle()).is_none() {
            return false;
        }
        let water = BodyWater {
            floats: water
                .floats
                .into_iter()
                .filter(BodyFloat::is_valid)
                .map(|float| BodyFloat {
                    rotation: float.rotation.normalize(),
                    ..float
                })
                .collect(),
            drag: water
                .drag
                .filter(|drag| drag.is_finite() && drag.min_element() >= 0.0),
            damping: water
                .damping
                .filter(|damping| damping.is_finite() && *damping >= 0.0),
        };
        let changed = if water == BodyWater::default() {
            self.body_water.remove(&id).is_some()
        } else {
            self.body_water.insert(id, water.clone()) != Some(water)
        };
        if changed {
            if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
                body.wake_up(true);
            }
        }
        true
    }

    /// Ce que le bloc `water` d'une definition dit d'un corps (ADR-213 D2), tel que le natif l'a accepté ; `None` pour un
    /// corps à ses octants et aux valeurs par défaut, ou absent.
    #[must_use]
    pub fn body_water(&self, id: BodyId) -> Option<&BodyWater> {
        self.body_water.get(&id)
    }

    /// Le volume des cellules d'un corps dans l'eau, en m³ (ADR-213 D2) : celui des flotteurs donnés s'il en a, sinon
    /// celui de ses colliders. 0 pour un corps absent. La traînée déclarée d'une assembly se partage entre ses corps
    /// selon lui.
    #[must_use]
    pub fn body_cell_volume(&self, id: BodyId, floats: &[BodyFloat]) -> f32 {
        if !floats.is_empty() {
            return floats.iter().map(|float| float.volume).sum();
        }
        self.inner.bodies.get(id.handle()).map_or(0.0, |body| {
            body.colliders()
                .iter()
                .filter_map(|handle| self.inner.colliders.get(*handle))
                .map(Collider::volume)
                .sum()
        })
    }

    /// Recompose la masse d'un corps dynamique depuis son origine : la masse d'origine, mise à l'échelle par `mass`,
    /// puis ses charges (ADR-167 D6, ADR-217 D7). La première fois, ses propriétés — densités de ses colliders et masse
    /// déclarée — sont gardées comme origine et passent toutes en masse déclarée. Sans facteur réglé, l'origine sert
    /// telle quelle. `wake` réveille le corps : un réglage le fait, un refit non (R-1270).
    fn compose_body_mass(&mut self, id: BodyId, colliders: &[ColliderHandle], wake: bool) {
        let handle = id.handle();
        if !self.mass_origins.contains_key(&id) {
            self.keep_collider_masses(colliders);
        }
        let origin = *self
            .mass_origins
            .entry(id)
            .or_insert_with(|| self.inner.bodies[handle].mass_properties().local_mprops);
        for collider in colliders {
            if let Some(collider) = self.inner.colliders.get_mut(*collider) {
                collider.set_density(0.0);
            }
        }
        let base = match self.mass_factors.get(&id) {
            Some(&factor) => MassProperties::with_inertia_matrix(
                origin.local_com,
                origin.mass() * factor,
                origin.reconstruct_inertia_matrix() * factor,
            ),
            None => origin,
        };
        let total = match self.body_loads.get(&id) {
            Some(loads) => base + *loads,
            None => base,
        };
        let body = &mut self.inner.bodies[handle];
        body.set_additional_mass_properties(total, wake);
        body.recompute_mass_properties_from_colliders(&self.inner.colliders);
    }

    /// La masse d'un corps sans ses charges portées, celle que `mass` lui donne : la masse de référence de ses
    /// suspensions (ADR-217 D8), qui gardent la raideur du corps à vide. `None` pour un corps absent.
    #[must_use]
    pub fn body_unloaded_mass(&self, id: BodyId) -> Option<f32> {
        let body = self.inner.bodies.get(id.handle())?;
        Some(unloaded_mass(
            &self.mass_origins,
            &self.mass_factors,
            &self.body_loads,
            id,
            body.mass(),
        ))
    }

    /// {@return le centre de masse du corps, en repère monde, ou `None`}
    ///
    /// Décalé vers les colliders les plus denses (R-622). Pour un corps à l'origine
    /// sans rotation, le repère monde coïncide avec le repère local.
    #[must_use]
    pub fn body_center_of_mass(&self, id: BodyId) -> Option<Vec3> {
        self.inner
            .bodies
            .get(id.handle())
            .map(|body| body.mass_properties().world_com)
    }

    /// Le tenseur d'inertie d'un corps autour de son centre de masse, dans son repère ; `None` pour un corps absent.
    #[must_use]
    pub fn body_inertia(&self, id: BodyId) -> Option<Mat3> {
        self.inner.bodies.get(id.handle()).map(|body| {
            body.mass_properties()
                .local_mprops
                .reconstruct_inertia_matrix()
        })
    }

    /// Avance la simulation d'au plus `max_substeps` sous-pas de `fixed_dt`,
    /// selon le temps réel écoulé. Renvoie le nombre de sous-pas exécutés.
    ///
    /// L'accumulateur est **clampé** à `max_substeps · fixed_dt` avant la
    /// boucle : au-delà, le retard est abandonné plutôt que rattrapé, ce qui
    /// évite la spirale où chaque tick prend plus de retard qu'il n'en comble
    /// (R-990).
    pub fn advance(&mut self, frame_dt: f32) -> u32 {
        let (substeps, starts) = self.advance_unscaled(frame_dt);
        // ADR-207 D5 : l'échelle des distances, après le dernier sous-pas — la physique n'a rien vu. Un monde seul ne
        // connaît que ses voisins ; le pilote passe par `advance_unscaled` pour y ajouter ceux des autres grappes et le
        // relief (précision du 2026-12-17).
        if let Some(starts) = starts {
            self.apply_distance_scale(&starts, &BTreeMap::new());
        }
        substeps
    }

    /// Le pas sans l'échelle des distances : rend le nombre de sous-pas et, si l'échelle est à appliquer (un réglage,
    /// au moins un sous-pas), le départ de chaque assembly, que [`apply_distance_scale`](Self::apply_distance_scale)
    /// attend.
    pub(crate) fn advance_unscaled(&mut self, frame_dt: f32) -> (u32, Option<Vec<(Handle, Vec3)>>) {
        self.stage_log.reset();
        // R-662 (INV-17) : le client n'exécute pas l'intégration physique autoritaire — il
        // reçoit les états du serveur et interpole. Aucun sous-pas de ce côté.
        if self.mode == SimMode::Client {
            return (0, None);
        }
        let dt = self.config.fixed_dt();
        let ceiling = dt * self.max_substeps() as f32;
        self.accumulator = (self.accumulator + frame_dt.max(0.0)).min(ceiling);
        // ADR-211 D6 : le plafond interne du solveur suit les bornes des corps présents.
        self.refresh_solver_speed_cap();
        // Un reliquat à un millième de sous-pas près vaut un sous-pas entier : en f32, un tick de
        // 1/20 s ne se divise pas exactement en trois sous-pas de 1/60 s, et le troisième se
        // perdait au premier tick — la simulation restait ensuite d'un sous-pas en retard.
        let full_step = dt * (1.0 - SUBSTEP_TOLERANCE);
        // Les drapeaux de garde-fou ne valent que pour le tick courant : un corps
        // clampé à un tick antérieur ne l'est plus tant qu'il ne dépasse pas de
        // nouveau. On repart donc de zéro à chaque `advance`, même à 0 sous-pas.
        self.guard_flags.clear();
        self.start_joint_tick();
        // ADR-171 D6 : une attache rompue a été rapportée une dernière fois ; elle part.
        self.purge_broken_attachments();
        let mut substeps = 0;
        // ADR-207 D5 : d'où chaque ensemble part, pour reculer ce qu'il parcourt au large.
        let scale_start = self.scale_start();
        // ADR-183 D4 : le chemin des corps figés qu'on mène se partage entre les sous-pas de ce tick.
        let planned = if self.frozen_targets.is_empty() {
            0
        } else {
            planned_substeps(self.accumulator, dt, full_step)
        };
        while self.accumulator >= full_step {
            self.sim_clock += f64::from(dt);
            if planned > 0 {
                self.drive_substep((substeps + 1) as f32 / planned as f32);
            }

            // ADR-235 D1 : la vitesse d'avant le sous-pas, donc d'avant les impulsions des véhicules. Relevée après elles, une
            // caisse immobile entre ses suspensions et sa charge passerait pour heurtée à chaque pas (T-1711).
            self.record_pre_step_motion();
            // Étape 3 (C-40, R-660 ; ADR-159) : rayons, suspension et pneus des véhicules. Puis
            // étape 4 : intégration physique — forces, intégration Rapier,
            // puis garde-fous R-180/R-181 avant la récolte, pour lire un état sain.
            if !self.vehicles.is_empty() {
                let vehicles_start = Instant::now();
                self.step_vehicles(dt);
                self.stage_log
                    .record(Stage::Vehicles, elapsed_nanos(vehicles_start));
            }

            let integration_start = Instant::now();
            // ADR-171 D5 : chaque treuil rejoint sa longueur cible, à sa vitesse.
            self.advance_winches(dt);
            // ADR-216 D3 : chaque moteur commandé suit sa consigne.
            self.advance_joint_motors(dt);
            // ADR-183 D1 : les forces demandées se reposent à chaque sous-pas, après la remise à zéro et la traînée.
            self.reset_external_forces();
            self.apply_aero_forces();
            self.apply_external_forces();
            self.update_automatic_ccd(dt);
            // ADR-188 D2, ADR-203 : les couplages, résolus par `rapier` avec les joints, à chaque sous-pas interne.
            self.couple_ahead(dt);
            // ADR-218 D4 : chaque essieu d'un bogie, tenu à la voie par un joint replacé au point le plus proche.
            self.guide_bogies(dt);
            let collector = ContactCollector::default();
            let hooks = ContactHooks {
                cells: &self.cell_materials,
                materials: &self.collider_materials,
                solids: &self.world_solids,
                feet: &self.leg_feet,
                surfaces: &self.moving_surfaces.index,
                ground_free: &self.moving_surfaces.ground_free,
                proxies: &self.proxy_colliders,
                exclusions: &self.exclusions,
                excluded_bodies: &self.excluded_bodies,
            };
            self.inner.step_with_events(&hooks, &collector);
            // ADR-248 : les bornes des réactions ne valent que ce sous-pas.
            self.inner.physics_pipeline.axion_push_limits.clear();
            // ADR-235 D1 : le travail des contacts, avant qu'un garde-fou ne touche aux vitesses.
            self.collect_contact_work();
            // ADR-214 D2 : l'horloge des rafales avance d'un sous-pas.
            self.gust_time += f64::from(dt);
            self.enforce_body_guardrails();
            self.apply_rolling_friction();
            self.stage_log
                .record(Stage::Integration, elapsed_nanos(integration_start));

            // Étape 5 (C-40, R-660 ; ADR-151 D5) : les joints, après leur résolution — efforts,
            // énergie absorbée, ruptures.
            let joints_start = Instant::now();
            self.resolve_joints(dt);
            // ADR-188 D2, ADR-203 : ce que les couplages ont tenu sur ce pas.
            self.resolve_couplings();
            // ADR-218 D5 : ce que la voie a tenu — rupture, décollage, déraillement — et l'état des bogies.
            self.resolve_bogies(dt);
            self.stage_log
                .record(Stage::Joints, elapsed_nanos(joints_start));

            // Étape 6 (C-40, R-660) : collecte des contacts et des événements.
            let contacts_start = Instant::now();
            self.collect_contact_events(&collector);
            self.collect_contact_impulses();
            self.collect_sleep_events();
            self.watch_stacking();
            self.stage_log
                .record(Stage::Contacts, elapsed_nanos(contacts_start));

            self.accumulator = (self.accumulator - dt).max(0.0);
            substeps += 1;
        }
        // ADR-183 D1 : elles valaient ce pas ; sans sous-pas, elles attendent le suivant. De même des poses où mener les
        // corps figés (D4).
        if substeps > 0 {
            self.reset_external_forces();
            self.external.clear();
            self.frozen_targets.clear();
            // ADR-214 D10 : un tick de plus pour chaque paire écartée ; celles qui se sont dégagées sont levées.
            self.step_exclusions();
        }
        // R-1011 (ADR-146) : un CONTACT_IMPULSE par paire et par tick, celui du sous-pas le plus fort — avec une
        // entité vanilla, ses impulsions sont celles de tous les sous-pas (ADR-123 §7).
        self.flush_contact_impulses();
        // Étapes 7 à 12 (C-40, R-660) : la **chaîne de dommage** s'exécute une seule fois
        // par tick, après le dernier sous-pas, pour rendre son coût indépendant du nombre
        // de sous-pas. Étape 7 (C-41, ADR-235) : les impacts. Étape 8 (C-35, ADR-236) : le dommage. Les suivantes sont à C-42..C-45.
        if substeps > 0 {
            let impacts_start = Instant::now();
            self.resolve_impacts(substeps);
            self.stage_log
                .record(Stage::Impacts, elapsed_nanos(impacts_start));
            // Étape 8 (C-35, ADR-236) : la répartition de ce que l'étape 7 vient de résoudre.
            let damage_start = Instant::now();
            self.resolve_damage();
            self.stage_log
                .record(Stage::Damage, elapsed_nanos(damage_start));
        }

        (substeps, scale_start.filter(|_| substeps > 0))
    }

    /// Remet à zéro les forces et les couples des corps qui en ont reçu de demandés (ADR-183 D1) : `rapier` les garde
    /// d'un pas à l'autre.
    fn reset_external_forces(&mut self) {
        for external in &self.external {
            if let Some(body) = self.inner.bodies.get_mut(external.body.handle()) {
                body.reset_forces(false);
                body.reset_torques(false);
            }
        }
    }

    /// Pose les forces et les couples demandés sur leurs corps, un point au repère du corps pris à sa pose du
    /// sous-pas. Un corps qu'ils poussent se réveille ; une assembly endormie par l'activité le reste (ADR-153 D4).
    fn apply_external_forces(&mut self) {
        for external in &self.external {
            if self.forced_sleep.contains_key(&external.body) {
                continue;
            }
            let Some(body) = self.inner.bodies.get_mut(external.body.handle()) else {
                continue;
            };
            body.wake_up(true);
            self.stack_commanded.insert(external.body);
            // ADR-204 D7 : une force du repère du corps tourne avec lui, à la pose du sous-pas.
            let (force, torque) = if external.local {
                let turn = body.position().rotation;
                (turn * external.force, turn * external.torque)
            } else {
                (external.force, external.torque)
            };
            match external.local_point {
                Some(point) => {
                    let world = body.position().transform_point(point);
                    body.add_force_at_point(force, world, false);
                }
                None => body.add_force(force, false),
            }
            body.add_torque(torque, false);
        }
    }

    /// CCD automatique (fiche 5.23) : avant le sous-pas, la CCD complète d'un corps
    /// dynamique éveillé, non déclarée, s'active si `|v|·dt` dépasse la moitié de sa
    /// plus petite dimension, et se coupe sinon — elle ne coûte qu'aux corps qui
    /// pourraient traverser une forme en un pas. Les corps sont parcourus dans l'ordre
    /// de `rapier` ; chaque bascule ne touche que son corps (R-1020).
    fn update_automatic_ccd(&mut self, dt: f32) {
        for (handle, body) in self.inner.bodies.iter_mut() {
            if !body.is_dynamic() || body.is_sleeping() {
                continue;
            }
            let id = BodyId::from_handle(handle);
            if self.ccd_declared.contains(&id) {
                continue;
            }
            let Some(&threshold) = self.ccd_threshold.get(&id) else {
                continue;
            };
            let fast = body.linvel().length() * dt > threshold;
            if body.is_ccd_enabled() != fast {
                body.enable_ccd(fast);
            }
        }
    }

    /// Fait respecter les garde-fous par corps après un sous-pas (R-180, R-181).
    ///
    /// Deux sources d'état invalide (R-181, `E-2030`), traitées dans cet ordre :
    ///
    /// 1. **Non fini** (NaN, infini) — `rapier` le détecte à ses points de
    ///    contrôle, ramène la pose au dernier état valide, annule vitesses et
    ///    forces, et **désactive** le corps (sa quarantaine, qui contient aussi
    ///    la propagation par les contacts et la CCD). On lit ce rapport, on
    ///    convertit la désactivation en **sommeil forcé** — fidèle à R-181 et au
    ///    principe « endort, jamais ne supprime » (R-612) — et on compte l'E-2030.
    /// 2. **Fini mais hors du monde** (au-delà de [`WORLD_COORD_LIMIT`]) — que la
    ///    quarantaine de `rapier` ne couvre pas, une telle valeur étant finie. On
    ///    le détecte soi-même, on restaure le dernier état valide connu et on
    ///    endort.
    ///
    /// Puis R-180 : les vitesses d'un corps sain dépassant leurs bornes sont
    /// clampées, le drapeau `CLAMPED` posé et le fait journalisé au plus une fois
    /// par corps et par minute ; sa pose devient le dernier état valide.
    ///
    /// Comme [`apply_aero_forces`](Self::apply_aero_forces), on relève d'abord
    /// l'état dans l'ordre déterministe de `rapier`, puis on agit : l'emprunt en
    /// lecture des corps est clos avant les mutations.
    fn enforce_body_guardrails(&mut self) {
        // (1) Quarantaine de `rapier` : le non-fini, déjà ramené au dernier état
        // valide et désactivé. On réveille pour endormir — un corps endormi
        // reste dans la simulation et pourra se réveiller, un corps désactivé en
        // sort. Le rapport est propre à ce monde et vidé à chaque pas.
        let quarantined: Vec<RigidBodyHandle> = self.inner.quarantine().bodies().to_vec();
        // Les corps déjà ramenés ce pas : l'assembly d'un corps restauré l'est entière, sans
        // qu'aucun de ses autres corps ne compte pour un état invalide (ADR-151 D2).
        let mut restored: HashSet<BodyId> = HashSet::new();
        for handle in quarantined {
            let id = BodyId::from_handle(handle);
            if let Some(body) = self.inner.bodies.get_mut(handle) {
                body.set_enabled(true);
                body.sleep();
            }
            restored.insert(id);
            self.signal_recovered(id);
            for member in self.assembly_members(id) {
                if restored.insert(member) {
                    self.restore_body(member);
                }
            }
        }

        // (2) Bornes de vitesse (R-180) et hors-monde fini (R-181).
        let snapshot: Vec<(BodyId, RigidBodyHandle, Vec3, Quat, Vec3, Vec3)> = self
            .inner
            .bodies
            .iter()
            .filter(|(_, body)| body.is_dynamic())
            .map(|(handle, body)| {
                let pose = body.position();
                (
                    BodyId::from_handle(handle),
                    handle,
                    pose.translation,
                    pose.rotation,
                    body.linvel(),
                    body.angvel(),
                )
            })
            .collect();

        // Une assembly dont un corps est invalide revient entière à son dernier état valide.
        let invalid: HashSet<BodyId> = snapshot
            .iter()
            .filter(|(_, _, translation, rotation, linvel, angvel)| {
                !state_is_valid(*translation, *rotation, *linvel, *angvel)
            })
            .map(|(id, ..)| *id)
            .collect();
        let mut pulled_back: HashSet<BodyId> = HashSet::new();
        for (id, ..) in &snapshot {
            if invalid.contains(id) {
                pulled_back.extend(self.assembly_members(*id));
            }
        }
        for (id, handle, translation, rotation, linvel, angvel) in snapshot {
            if restored.contains(&id) {
                continue;
            }
            if pulled_back.contains(&id) {
                self.restore_body(id);
                if invalid.contains(&id) {
                    self.signal_recovered(id);
                }
                continue;
            }
            self.clamp_velocities(id, handle, linvel, angvel);
            // Cette pose finie devient le repli d'une éventuelle restauration.
            self.last_valid.insert(
                id,
                ValidPose {
                    translation,
                    rotation,
                },
            );
        }
    }

    /// Restaure un corps à son dernier état valide connu et l'endort (R-181,
    /// `E-2030`), pour une position finie mais hors du monde — ou parce qu'un autre corps
    /// de son assembly l'est (ADR-151 D2) ; c'est l'appelant qui signale l'état invalide.
    fn restore_body(&mut self, id: BodyId) {
        // Un corps passé par `add_body` a toujours un repli semé ; à défaut,
        // l'origine et l'identité, finies par construction.
        let valid = self.last_valid.get(&id).copied().unwrap_or(ValidPose {
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        });
        if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
            body.set_position(
                RapierPose::from_parts(valid.translation, valid.rotation),
                false,
            );
            body.set_linvel(Vec3::ZERO, false);
            body.set_angvel(Vec3::ZERO, false);
            // Sommeil forcé : un corps parti hors du monde ne poursuit pas sa
            // course ce tick.
            body.sleep();
        }
    }

    /// Compte une restauration (R-181, `E-2030`) et la rend visible : un `RECOVERED`
    /// portant le corps et le code 2030 (ADR-123 §8), que Java journalise pour
    /// « signaler le scénario ».
    fn signal_recovered(&mut self, id: BodyId) {
        self.invalid_state_count += 1;
        self.push_single_body_event(
            id,
            event_kind::RECOVERED,
            event_data::RECOVERED_INVALID_STATE,
        );
    }

    /// Clampe les vitesses d'un corps à leurs bornes (R-180) ; pose le drapeau
    /// `CLAMPED` et journalise (débit d'une par minute) si une borne a mordu.
    fn clamp_velocities(
        &mut self,
        id: BodyId,
        handle: RigidBodyHandle,
        linvel: Vec3,
        angvel: Vec3,
    ) {
        let (max_linear, max_angular) = self
            .velocity_limits
            .get(&id)
            .copied()
            .unwrap_or((DEFAULT_MAX_LINEAR_VEL, DEFAULT_MAX_ANGULAR_VEL));
        let mut clamped = false;
        if let Some(body) = self.inner.bodies.get_mut(handle) {
            let linear_speed = linvel.length();
            if linear_speed > max_linear && linear_speed > 0.0 {
                body.set_linvel(linvel * (max_linear / linear_speed), false);
                clamped = true;
            }
            let angular_speed = angvel.length();
            if angular_speed > max_angular && angular_speed > 0.0 {
                body.set_angvel(angvel * (max_angular / angular_speed), false);
                clamped = true;
            }
        }
        if clamped {
            *self.guard_flags.entry(id).or_default() |= body_state_flags::CLAMPED;
            self.journalise_clamp(id);
        }
    }

    /// Journalise un clamp au plus une fois par corps et par minute simulée
    /// (R-180). Sans framework de log dans ce crate pur, la journalisation prend
    /// la forme d'un compteur, à l'image de `dropped_events`, et d'un événement
    /// `CLAMPED` que Java consigne. Le débit reste testable.
    fn journalise_clamp(&mut self, id: BodyId) {
        let now = self.sim_clock;
        let due = match self.clamp_journal_at.get(&id) {
            Some(&last) => now - last >= CLAMP_JOURNAL_PERIOD,
            None => true,
        };
        if due {
            self.clamp_journal_at.insert(id, now);
            self.clamp_journal_count += 1;
            // Au débit du journal, un `CLAMPED` de code 1 porte le fait jusqu'à Java
            // (ADR-123 §11) ; le drapeau `CLAMPED` de l'état, lui, vaut à chaque tick.
            self.push_single_body_event(id, event_kind::CLAMPED, event_data::CLAMPED_VELOCITY);
        }
    }

    /// Construit les événements de contact (§10.7, R-615) du dernier sous-pas.
    ///
    /// CONTACT_START à l'apparition d'un contact (données complètes de la paire),
    /// CONTACT_END à sa disparition (identités seules, plus de contact). Les
    /// paires de capteurs sont ignorées ici — leurs événements SENSOR arrivent
    /// avec les capteurs (tranche suivante). L'ordre suit l'émission déterministe
    /// de `rapier` (R-1020).
    fn collect_contact_events(&mut self, collector: &ContactCollector) {
        for (a, b, sensor) in collector.take_started() {
            if sensor {
                match self.build_sensor_event(a, b, event_kind::SENSOR_ENTER) {
                    SensorEvent::Declared(event) => self.push_event(event),
                    SensorEvent::Ignored => {}
                    SensorEvent::Undeclared => {
                        let event = self.build_identity_event(a, b, event_kind::SENSOR_ENTER);
                        self.push_event(event);
                    }
                }
            } else if let Some(event) = self.build_contact_event(a, b, event_kind::CONTACT_START) {
                self.push_event(event);
            }
        }
        for (a, b, sensor) in collector.take_stopped() {
            let kind = if sensor {
                event_kind::SENSOR_EXIT
            } else {
                event_kind::CONTACT_END
            };
            if sensor {
                match self.build_sensor_event(a, b, kind) {
                    SensorEvent::Declared(event) => {
                        self.push_event(event);
                        continue;
                    }
                    SensorEvent::Ignored => continue,
                    SensorEvent::Undeclared => {}
                }
            }
            let event = self.build_identity_event(a, b, kind);
            self.push_event(event);
        }
        // Les capteurs déclarés retirés avec leur corps : leurs sorties sont émises, ils s'oublient.
        let colliders = &self.inner.colliders;
        self.declared_sensors
            .retain(|handle, _| colliders.get(*handle).is_some());
        self.departed_colliders.clear();
    }

    /// L'événement d'un capteur déclaré (ADR-174 D5) : le capteur en `a`, son rang dans `data`, l'autre en `b`.
    /// Deux capteurs entre eux, ou un capteur et un autre corps de sa propre assembly, ne font rien.
    fn build_sensor_event(&self, a: ColliderHandle, b: ColliderHandle, kind: u32) -> SensorEvent {
        let (sensor, other, mark) =
            match (self.declared_sensors.get(&a), self.declared_sensors.get(&b)) {
                (Some(_), Some(_)) => return SensorEvent::Ignored,
                (Some(mark), None) => (a, b, *mark),
                (None, Some(mark)) => (b, a, *mark),
                (None, None) => return SensorEvent::Undeclared,
            };
        if self.proxy_entity(other).is_none() {
            let identity = self
                .departed_colliders
                .get(&other)
                .copied()
                .unwrap_or_else(|| self.contact_body(other).0);
            if identity.assembly == mark.0 || identity.assembly.is_absent() {
                return SensorEvent::Ignored;
            }
        }
        let mut event = self.build_identity_event(sensor, other, kind);
        if let Some(departed) = self.departed_colliders.get(&other) {
            // L'autre a été retiré : son identité est celle qu'il avait.
            event.assembly_b = departed.assembly;
            event.node_b = departed.node;
        }
        event.assembly_a = mark.0;
        event.data |= event_data::SENSOR_DECLARED | (mark.1 << event_data::SENSOR_INDEX_SHIFT);
        SensorEvent::Declared(event)
    }

    /// Pose un capteur déclaré (ADR-174 D5) sur un corps d'une assembly, à un repère dans ce corps ; celui de même
    /// rang déjà posé est remplacé. Il ne résout aucun contact et n'a pas de masse ; il voit les autres assemblies
    /// et les proxies d'entités, pas le monde. Faux pour un corps, une forme ou une taille invalides.
    pub fn set_declared_sensor(
        &mut self,
        assembly: Handle,
        body: BodyId,
        index: u32,
        frame: (Vec3, Quat),
        shape: u32,
        size: [f32; 3],
    ) -> bool {
        use ax_model::dm::commands::sensor_shape;
        let positive = |value: f32| value.is_finite() && value > 0.0;
        let shared = match shape {
            sensor_shape::BOX if size.iter().all(|value| positive(*value)) => {
                SharedShape::cuboid(size[0] * 0.5, size[1] * 0.5, size[2] * 0.5)
            }
            sensor_shape::SPHERE if positive(size[0]) => SharedShape::ball(size[0]),
            _ => return false,
        };
        if !frame.0.is_finite()
            || !frame.1.is_finite()
            || self.inner.bodies.get(body.handle()).is_none()
        {
            return false;
        }
        let slot = (handle_key(assembly), index);
        if let Some(previous) = self.sensor_slots.remove(&slot) {
            self.inner.colliders.remove(
                previous,
                &mut self.inner.islands,
                &mut self.inner.bodies,
                true,
            );
        }
        let groups = CollisionGroups::from_indices(
            &[ReservedGroup::Sensor.bit(), ReservedGroup::Assembly.bit()],
            &[
                ReservedGroup::Assembly.bit(),
                ReservedGroup::EntityProxy.bit(),
            ],
        );
        let collider = ColliderBuilder::new(shared)
            .sensor(true)
            .density(0.0)
            .collision_groups(groups.to_rapier())
            .active_collision_types(ActiveCollisionTypes::all())
            .position(RapierPose::from_parts(frame.0, frame.1.normalize()))
            .active_events(ActiveEvents::COLLISION_EVENTS)
            .build();
        let inserted = self.inner.colliders.insert_with_parent(
            collider,
            body.handle(),
            &mut self.inner.bodies,
        );
        self.declared_sensors.insert(inserted, (assembly, index));
        self.sensor_slots.insert(slot, inserted);
        true
    }

    /// Index du matériau d'un collider (ADR-149 D5), ou [`NO_MATERIAL`].
    fn material_of(&self, collider: ColliderHandle) -> u16 {
        self.collider_materials
            .get(&collider)
            .map_or(NO_MATERIAL, |material| material.index)
    }

    /// Le matériau d'un collider au point `world` : celui de sa cellule pour un champ de hauteurs du monde (ADR-180 D2).
    fn material_at(&self, handle: ColliderHandle, world: Vec3) -> ContactMaterial {
        if let (Some(cells), Some(collider)) = (
            self.cell_materials.get(&handle),
            self.inner.colliders.get(handle),
        ) {
            return cells.at(collider.position().inverse_transform_point(world));
        }
        self.collider_materials
            .get(&handle)
            .copied()
            .unwrap_or_default()
    }

    /// Freine le roulement de chaque contact actif (ADR-149 D6) : une impulsion angulaire
    /// opposée à la rotation relative des deux corps — sa part tangente au plan de contact, la
    /// rotation autour de la normale n'étant pas du roulement —, de module
    /// `μr × impulsion normale × bras de levier`, `μr` combiné comme le frottement de la paire.
    ///
    /// Chaque impulsion est bornée par ce qui annulerait la rotation relative, partagé entre
    /// les deux corps selon leur inertie : la rotation est freinée, jamais inversée. Un corps
    /// endormi ou non dynamique n'est pas touché. Les vitesses sont lues avant toute
    /// application, dans l'ordre des paires de `rapier` (R-1020).
    fn apply_rolling_friction(&mut self) {
        let mut impulses: Vec<(RigidBodyHandle, Vec3)> = Vec::new();
        for pair in self.inner.contact_pairs() {
            if !pair.has_any_active_contact() {
                continue;
            }
            let Some((manifold, contact)) = solved_contact(pair) else {
                continue;
            };
            let Some(collider) = self.inner.colliders.get(pair.collider1) else {
                continue;
            };
            let point = contact_point(collider, manifold, contact);
            let first = self.material_at(pair.collider1, point);
            let second = self.material_at(pair.collider2, point);
            let rolling = CombineRule::combine(
                (first.rolling_friction, first.friction_combine),
                (second.rolling_friction, second.friction_combine),
            );
            if rolling <= 0.0 {
                continue;
            }
            let (normal_impulse, _) = pair_impulses(pair);
            if normal_impulse <= 0.0 {
                continue;
            }
            let normal = manifold.data.normal;
            let parent = |collider: ColliderHandle| {
                self.inner
                    .colliders
                    .get(collider)
                    .and_then(Collider::parent)
            };
            let bodies = [parent(pair.collider1), parent(pair.collider2)];
            let spin = |body: Option<RigidBodyHandle>| {
                body.and_then(|handle| self.inner.bodies.get(handle))
                    .map_or(Vec3::ZERO, |body| body.angvel())
            };
            let relative = spin(bodies[0]) - spin(bodies[1]);
            let rolling_part = relative - normal * relative.dot(normal);
            let speed = rolling_part.length();
            if speed <= ROLLING_EPSILON {
                continue;
            }
            let axis = rolling_part / speed;
            // Inertie inverse de chaque corps libre autour de l'axe, et son bras de levier.
            let free = |body: Option<RigidBodyHandle>| {
                let handle = body?;
                let body = self.inner.bodies.get(handle)?;
                if !body.is_dynamic() || body.is_sleeping() {
                    return None;
                }
                let props = body.mass_properties();
                let inverse = axis.dot(props.effective_world_inv_inertia.mul_vec(axis));
                (inverse > 0.0).then(|| (handle, inverse, (point - props.world_com).length()))
            };
            let sides = [free(bodies[0]), free(bodies[1])];
            let total: f32 = sides.iter().flatten().map(|(_, inverse, _)| inverse).sum();
            if total <= 0.0 {
                continue;
            }
            let stop = speed / total;
            for (side, sign) in sides.into_iter().zip([-1.0f32, 1.0]) {
                if let Some((handle, _, lever)) = side {
                    let magnitude = (rolling * normal_impulse * lever).min(stop);
                    impulses.push((handle, axis * (sign * magnitude)));
                }
            }
        }
        for (handle, impulse) in impulses {
            if let Some(body) = self.inner.bodies.get_mut(handle) {
                body.apply_torque_impulse(impulse, false);
            }
        }
    }

    /// Construit un événement de contact peuplé des données R-615 de la paire,
    /// ou `None` si la paire n'a plus de contact exploitable. Sert pour
    /// CONTACT_START comme pour CONTACT_IMPULSE.
    fn build_contact_event(
        &self,
        a: ColliderHandle,
        b: ColliderHandle,
        kind: u32,
    ) -> Option<PhysicsEvent> {
        let pair = self.inner.contact_pair(a, b)?;
        let (manifold, contact) = solved_contact(pair)?;
        let (impulse, tangent_impulse) = pair_impulses(pair);
        let normal = manifold.data.normal;
        let world_point = contact_point(self.inner.colliders.get(a)?, manifold, contact);

        let (identity_a, body_a) = self.contact_body(a);
        let (identity_b, body_b) = self.contact_body(b);

        // Vitesses d'avant la résolution du sous-pas : celles de l'approche (R-615).
        let velocity_a = self.pre_step_velocity(a, world_point);
        let velocity_b = self.pre_step_velocity(b, world_point);
        // Vitesse relative projetée sur la normale : la vitesse de rapprochement.
        let relative_velocity = (velocity_a - velocity_b).dot(normal);

        let mut event = PhysicsEvent {
            kind,
            assembly_a: identity_a.assembly,
            assembly_b: identity_b.assembly,
            node_a: identity_a.node,
            node_b: identity_b.node,
            // ADR-207 D3 : le point du monde, recomposé en `f64` par l'origine du monde qui l'émet.
            point: self.origin.to_world(world_point).to_array(),
            normal: normal.to_array(),
            impulse,
            tangent_impulse,
            relative_velocity,
            effective_mass: effective_mass_at(world_point, normal, body_a, body_b),
            material_a: self.material_at(a, world_point).index,
            material_b: self.material_at(b, world_point).index,
            data: 0,
        };
        self.attribute_entity(&mut event, a, b);
        Some(event)
    }

    /// Retient, à chaque sous-pas, le CONTACT_IMPULSE (§10.7) de chaque paire de contact
    /// active dont l'impulsion dépasse le seuil (R-1012).
    ///
    /// Un seul événement par paire et par tick : le contact [`solved_contact`] du sous-pas,
    /// et des sous-pas, le plus fort — l'agrégation par paire de R-1011, impulsion maximale
    /// conservée (ADR-146), que [`Self::flush_contact_impulses`] verse au lot après le
    /// dernier sous-pas. Une entité vanilla, elle, reçoit tout ce qu'elle a porté sur le tick :
    /// les impulsions des sous-pas de sa paire s'additionnent (ADR-123 §7, précision du
    /// 2026-11-26), le détail restant celui du plus fort. Le seuil écarte les contacts légers de la remontée vers Java — et, au
    /// passage, le bruit des contacts au repos, dont l'impulsion par pas (`mg·dt`) reste
    /// faible. La voie « sous seuil mais vers C-41 » (usure) attend C-41.
    fn collect_contact_impulses(&mut self) {
        let pairs: Vec<(ColliderHandle, ColliderHandle)> = self
            .inner
            .contact_pairs()
            .map(|pair| (pair.collider1, pair.collider2))
            .collect();
        let threshold = self.contact_event_threshold;
        for (a, b) in pairs {
            if let Some(event) = self.build_contact_event(a, b, event_kind::CONTACT_IMPULSE) {
                if event.impulse >= threshold {
                    let pair = pair_key(a, b);
                    if event.data & event_data::CONTACT_OTHER_ENTITY != 0 {
                        let total = self.tick_entity_impulses.entry(pair).or_default();
                        total.0 += event.impulse;
                        total.1 += event.tangent_impulse;
                    }
                    keep_strongest(&mut self.tick_impulses, pair, event);
                }
            }
        }
    }

    /// Verse au lot les impulsions retenues du tick, dans l'ordre des paires (R-1020).
    fn flush_contact_impulses(&mut self) {
        let mut totals = core::mem::take(&mut self.tick_entity_impulses);
        for (pair, mut event) in core::mem::take(&mut self.tick_impulses) {
            if let Some((normal, tangent)) = totals.remove(&pair) {
                event.impulse = normal;
                event.tangent_impulse = tangent;
            }
            self.push_event(event);
        }
    }

    /// Construit un événement aux identités seules, les champs de contact étant
    /// nuls : CONTACT_END (plus de contact) ou SENSOR_ENTER/EXIT (un capteur ne
    /// résout aucun contact, il ne rapporte qu'un chevauchement).
    fn build_identity_event(
        &self,
        a: ColliderHandle,
        b: ColliderHandle,
        kind: u32,
    ) -> PhysicsEvent {
        let (identity_a, _) = self.contact_body(a);
        let (identity_b, _) = self.contact_body(b);
        let mut event = PhysicsEvent {
            kind,
            assembly_a: identity_a.assembly,
            assembly_b: identity_b.assembly,
            node_a: identity_a.node,
            node_b: identity_b.node,
            point: [0.0; 3],
            normal: [0.0; 3],
            impulse: 0.0,
            tangent_impulse: 0.0,
            relative_velocity: 0.0,
            effective_mass: 0.0,
            material_a: self.material_of(a),
            material_b: self.material_of(b),
            data: 0,
        };
        self.attribute_entity(&mut event, a, b);
        event
    }

    /// Identité d'une entité vanilla dans un événement (ADR-123 §6). Si l'un des corps est
    /// le proxy d'une entité, l'autre — l'assembly — passe en `a`, la normale suivant ; en
    /// `b`, `{ index: entité, generation: 0 }`, node et matériau nuls ; et `data` porte le
    /// bit `CONTACT_OTHER_ENTITY`. La génération 0 dit « pas une assembly » (R-111) : un
    /// lecteur qui ne teste que `is_absent()` n'y voit toujours pas d'assembly. Un contact dit
    /// aussi la part qui touche ([`event_data::CONTACT_PART_SHIFT`]) ; un capteur, non : ses
    /// bits hauts portent son rang.
    fn attribute_entity(&self, event: &mut PhysicsEvent, a: ColliderHandle, b: ColliderHandle) {
        let (entity, own) = match (self.proxy_entity(a), self.proxy_entity(b)) {
            (None, Some(entity)) => (entity, a),
            (Some(entity), None) => {
                core::mem::swap(&mut event.assembly_a, &mut event.assembly_b);
                core::mem::swap(&mut event.node_a, &mut event.node_b);
                core::mem::swap(&mut event.material_a, &mut event.material_b);
                if event.normal != [0.0; 3] {
                    event.normal = event.normal.map(|component| -component);
                }
                (entity, b)
            }
            _ => return,
        };
        event.assembly_b = Handle::new(entity, 0);
        event.node_b = 0;
        event.material_b = NO_MATERIAL;
        event.data |= event_data::CONTACT_OTHER_ENTITY;
        if matches!(
            event.kind,
            event_kind::CONTACT_START | event_kind::CONTACT_IMPULSE | event_kind::CONTACT_END
        ) {
            if let Some(target) = self.impacts.targets.get(&own) {
                event.data |= (u32::from(target.part) + 1) << event_data::CONTACT_PART_SHIFT;
            }
        }
    }

    /// Entité dont `collider` est le proxy, présent ou retiré à la dernière synchronisation.
    fn proxy_entity(&self, collider: ColliderHandle) -> Option<u32> {
        self.proxy_colliders
            .get(&collider)
            .or_else(|| self.departed_proxy_colliders.get(&collider))
            .copied()
    }

    /// Remplace les proxies d'entités du monde par ceux du tick (R-614, ADR-123 §5) : une
    /// entité déclarée a son corps cinématique, posé en son centre et lancé à sa vitesse ;
    /// une entité qui ne l'est plus perd le sien. Un proxy inutilisable est ignoré ; une
    /// entité déclarée deux fois ne garde que sa première déclaration. Un proxy qui change
    /// de forme la change en place : ses contacts en cours ne s'interrompent pas.
    pub(crate) fn sync_entity_proxies(&mut self, proxies: &[EntityProxy], origin: &FloatingOrigin) {
        self.departed_proxy_colliders.clear();
        let mut declared = BTreeSet::new();
        for proxy in proxies {
            let center = origin.to_local(proxy.center);
            if !proxy.is_valid() || !center.is_finite() || !declared.insert(proxy.entity) {
                continue;
            }
            match self.proxies.get(&proxy.entity).copied() {
                Some(existing) if existing.mass.to_bits() == proxy.mass.to_bits() => {
                    self.update_proxy(existing, proxy, center);
                }
                // Une autre masse, donc une autre nature de corps : le proxy se refait.
                Some(_) => {
                    self.discard_proxy(proxy.entity);
                    self.create_proxy(proxy, center);
                }
                None => self.create_proxy(proxy, center),
            }
        }
        let stale: Vec<u32> = self
            .proxies
            .keys()
            .copied()
            .filter(|entity| !declared.contains(entity))
            .collect();
        for entity in stale {
            if let Some(proxy) = self.proxies.remove(&entity) {
                self.proxy_colliders.remove(&proxy.collider);
                self.departed_proxy_colliders.insert(proxy.collider, entity);
                self.inner.remove_body(proxy.body.handle());
            }
        }
    }

    /// Retire le corps d'un proxy, pour le refaire d'une autre nature.
    fn discard_proxy(&mut self, entity: u32) {
        if let Some(proxy) = self.proxies.remove(&entity) {
            self.proxy_colliders.remove(&proxy.collider);
            self.inner.remove_body(proxy.body.handle());
        }
    }

    /// Crée le corps d'un proxy : cinématique sans masse, dynamique sans rotation avec la sienne (ADR-178 D6) ; à la
    /// vitesse de l'entité, membre du groupe `entity_proxy`, ne heurtant que le groupe `assembly`.
    fn create_proxy(&mut self, proxy: &EntityProxy, center: Vec3) {
        let Ok(shape) = shared_shape_of(&proxy.collision_shape()) else {
            return;
        };
        let body = if proxy.mass > 0.0 {
            RigidBodyBuilder::dynamic()
                .translation(center)
                .linvel(proxy.velocity)
                .lock_rotations()
                .additional_mass(proxy.mass)
                .can_sleep(false)
                .build()
        } else {
            RigidBodyBuilder::kinematic_velocity_based()
                .translation(center)
                .linvel(proxy.velocity)
                .build()
        };
        let handle = self.inner.bodies.insert(body);
        let groups = CollisionGroups::from_indices(
            &[ReservedGroup::EntityProxy.bit()],
            &[ReservedGroup::Assembly.bit()],
        );
        // La masse d'un proxy dynamique vient du corps seul : sa forme n'en ajoute aucune.
        let collider = ColliderBuilder::new(shape)
            .collision_groups(groups.to_rapier())
            .active_events(ActiveEvents::COLLISION_EVENTS)
            .density(0.0)
            .build();
        let collider =
            self.inner
                .colliders
                .insert_with_parent(collider, handle, &mut self.inner.bodies);
        self.proxy_colliders.insert(collider, proxy.entity);
        self.proxies.insert(
            proxy.entity,
            ProxyBody {
                mass: proxy.mass,
                body: BodyId::from_handle(handle),
                collider,
                shape: proxy.shape,
                half_extents: proxy.half_extents,
            },
        );
    }

    /// Repose un proxy existant pour le tick : centre, vitesse, et forme si elle a changé.
    fn update_proxy(&mut self, existing: ProxyBody, proxy: &EntityProxy, center: Vec3) {
        if existing.shape != proxy.shape || existing.half_extents != proxy.half_extents {
            let Ok(shape) = shared_shape_of(&proxy.collision_shape()) else {
                return;
            };
            if let Some(collider) = self.inner.colliders.get_mut(existing.collider) {
                collider.set_shape(shape);
            }
            if let Some(entry) = self.proxies.get_mut(&proxy.entity) {
                entry.shape = proxy.shape;
                entry.half_extents = proxy.half_extents;
            }
        }
        if let Some(body) = self.inner.bodies.get_mut(existing.body.handle()) {
            body.set_position(RapierPose::from_translation(center), true);
            body.set_linvel(proxy.velocity, true);
        }
    }

    /// Nombre de proxies d'entités du monde (R-614).
    #[must_use]
    pub fn entity_proxy_count(&self) -> usize {
        self.proxies.len()
    }

    /// Relève le mouvement des corps éveillés et non fixes avant le sous-pas (R-615). Un
    /// corps fixe ou endormi n'y figure pas : sa vitesse d'approche est nulle.
    fn record_pre_step_motion(&mut self) {
        self.pre_step.clear();
        for (handle, body) in self.inner.bodies.iter() {
            if body.is_fixed() || body.is_sleeping() {
                continue;
            }
            self.pre_step.insert(
                handle,
                PreStepMotion {
                    linvel: body.linvel(),
                    angvel: body.angvel(),
                    center_of_mass: body.mass_properties().world_com,
                },
            );
        }
    }

    /// Vitesse, avant le sous-pas, du point `point` du corps qui porte `collider` ; nulle
    /// pour un corps fixe, endormi, ou un collider sans corps.
    fn pre_step_velocity(&self, collider: ColliderHandle, point: Vec3) -> Vec3 {
        self.inner
            .colliders
            .get(collider)
            .and_then(Collider::parent)
            .and_then(|parent| self.pre_step.get(&parent))
            .map_or(Vec3::ZERO, |motion| motion.velocity_at(point))
    }

    /// Rend l'identité et le corps parent d'un collider.
    fn contact_body(&self, collider: ColliderHandle) -> (BodyIdentity, Option<&RigidBody>) {
        let parent = self
            .inner
            .colliders
            .get(collider)
            .and_then(|collider| collider.parent());
        let body = parent.and_then(|handle| self.inner.bodies.get(handle));
        let identity = parent
            .map(|handle| {
                self.identity
                    .get(&BodyId::from_handle(handle))
                    .copied()
                    .unwrap_or_default()
            })
            .unwrap_or_default();
        (identity, body)
    }

    /// Émet les événements SLEEP/WAKE (§10.7) des corps qui ont changé d'état de
    /// sommeil au dernier sous-pas, dans l'ordre déterministe de `rapier`.
    fn collect_sleep_events(&mut self) {
        let current: Vec<(BodyId, bool)> = self
            .inner
            .bodies
            .iter()
            .filter(|(_, body)| body.is_dynamic())
            .map(|(handle, body)| (BodyId::from_handle(handle), body.is_sleeping()))
            .collect();
        for (id, sleeping) in current {
            // `insert` rend l'état précédent : une transition n'existe que s'il
            // était connu et différent. Première apparition d'un corps = pas
            // d'événement.
            if let Some(previous) = self.sleep_state.insert(id, sleeping) {
                if previous != sleeping {
                    let kind = if sleeping {
                        event_kind::SLEEP
                    } else {
                        // Réveillé par le solveur, un corps endormi par la gestion
                        // d'activité repart de son état courant : la vitesse retenue
                        // ne vaut plus.
                        self.forced_sleep.remove(&id);
                        event_kind::WAKE
                    };
                    self.push_single_body_event(id, kind, 0);
                }
            }
        }
    }

    /// Construit et met en file un événement portant sur un seul corps (§10.7) ; `data`
    /// suit le genre (ADR-123 §11).
    fn push_single_body_event(&mut self, id: BodyId, kind: u32, data: u32) {
        let identity = self.identity.get(&id).copied().unwrap_or_default();
        let event = PhysicsEvent {
            kind,
            assembly_a: identity.assembly,
            assembly_b: Handle::ABSENT,
            node_a: identity.node,
            node_b: 0,
            point: [0.0; 3],
            normal: [0.0; 3],
            impulse: 0.0,
            tangent_impulse: 0.0,
            relative_velocity: 0.0,
            effective_mass: 0.0,
            // Un événement à un seul corps n'a pas de contact, donc pas de matériau (D5).
            material_a: NO_MATERIAL,
            material_b: NO_MATERIAL,
            data,
        };
        self.push_event(event);
    }

    /// Ajoute un événement au lot (§10.7). Au-delà du plafond (R-1011), il se fond dans le
    /// premier de même identité — genre, assemblies, nodes — déjà au lot, qui garde
    /// l'impulsion la plus forte ; sans un tel événement, il est perdu. L'un et l'autre se
    /// comptent : aucune perte silencieuse.
    fn push_event(&mut self, event: PhysicsEvent) {
        let key = event_key(&event);
        if self.events.len() < self.max_events_per_tick {
            self.event_slots.entry(key).or_insert(self.events.len());
            self.events.push(event);
            return;
        }
        match self.event_slots.get(&key) {
            Some(&slot) => {
                if event.impulse > self.events[slot].impulse {
                    self.events[slot] = event;
                }
                self.aggregated_events += 1;
            }
            None => self.dropped_events += 1,
        }
    }

    /// Surveille les empilements après un sous-pas (FM-22, ADR-123 §10) : cumule le chemin
    /// de chaque corps dynamique éveillé et décide à la fin de chaque fenêtre d'une seconde
    /// simulée. Ne lit que l'état simulé et compte les sous-pas : même scène, mêmes
    /// décisions (R-1020).
    fn watch_stacking(&mut self) {
        for (handle, body) in self.inner.bodies.iter() {
            if !body.is_dynamic() || body.is_sleeping() {
                continue;
            }
            let (position, rotation) = (body.translation(), *body.rotation());
            let watch = self
                .stack_watch
                .entry(BodyId::from_handle(handle))
                .or_insert(StackWatch {
                    start: position,
                    last: position,
                    path: 0.0,
                    reach: 0.0,
                    start_rotation: rotation,
                    facing: 1.0,
                });
            watch.path += (position - watch.last).length();
            watch.reach = watch.reach.max((position - watch.start).length());
            watch.facing = watch.facing.min(watch.start_rotation.dot(rotation).abs());
            watch.last = position;
        }
        self.stack_window_substeps += 1;
        let window = (STACK_WINDOW_SECONDS / self.config.fixed_dt()).round() as u32;
        if self.stack_window_substeps >= window.max(1) {
            self.stack_window_substeps = 0;
            self.settle_stacking();
        }
    }

    /// Fin d'une fenêtre FM-22. Un corps éveillé en contact avec un autre corps dynamique,
    /// qui a parcouru plus de dix fois le seuil de sommeil sans s'éloigner de plus du seuil
    /// lui-même, s'agite sur place. S'agite aussi, à moins de chemin, la pièce coincée : trop vive pour s'endormir, elle n'a
    /// quitté ni sa place ni son orientation de toute la fenêtre, ni aucun de ceux qui l'entourent, et rien ne la commande
    /// (T-1713). Un capot de 13 kg sous 4 t vibre ainsi sans fin, et tient toute la pile éveillée. Il ne touche ce qui l'écrase
    /// qu'un sous-pas sur deux : ce qui entoure une pièce, c'est ce que touche son assembly.
    ///
    /// - **palier 1** : lui et ses voisins dynamiques sont amortis pour la fenêtre suivante ;
    /// - **palier 2** : encore instable après une fenêtre amortie, lui et ses voisins sont
    ///   endormis, leurs amortissements d'origine rendus ;
    /// - un corps amorti dont l'empilement s'est calmé retrouve son amortissement.
    ///
    /// Le proxy d'une entité (R-614) compte comme voisin, mais ne se juge ni ne s'amortit : sa place vient du jeu, reposée à
    /// chaque tick, et non du solveur. Un joueur qui marche à contre-sens d'une rame y ferait 5 m de chemin sur place, et la
    /// rame entière s'amortirait avec lui (T-1035).
    ///
    /// Chaque palier émet un `CLAMPED` de code 3 pour le corps instable (ADR-123 §11).
    fn settle_stacking(&mut self) {
        let threshold = self.config.sleep_linear_threshold * STACK_WINDOW_SECONDS;
        let neighbors = self.dynamic_neighbors();
        let proxies: HashSet<BodyId> = self.proxies.values().map(|proxy| proxy.body).collect();
        let watches = std::mem::take(&mut self.stack_watch);
        let previously_damped = std::mem::take(&mut self.stack_damped);
        let commanded = std::mem::take(&mut self.stack_commanded);
        let turned = (0.5 * self.config.sleep_angular_threshold * STACK_WINDOW_SECONDS).cos();
        // Un corps qui n'a pas bougé de la fenêtre, et que rien ne commande ; endormi, il n'est pas suivi.
        let in_place = |id: &BodyId| {
            !proxies.contains(id)
                && !commanded.contains(id)
                && watches
                    .get(id)
                    .is_none_or(|watch| watch.reach < threshold && watch.facing > turned)
        };

        let mut unstable = Vec::new();
        let mut to_damp = Vec::new();
        let mut to_sleep = Vec::new();
        for (handle, body) in self.inner.bodies.iter() {
            if !body.is_dynamic() || body.is_sleeping() {
                continue;
            }
            let id = BodyId::from_handle(handle);
            if proxies.contains(&id) {
                continue;
            }
            let Some(watch) = watches.get(&id) else {
                continue;
            };
            let touched = neighbors.get(&id);
            let wandered = (watch.last - watch.start).length();
            let shaken = touched.is_some()
                && wandered < threshold
                && watch.path > STACK_PATH_FACTOR * threshold;
            let restless = !body.activation().is_eligible_for_sleep() && in_place(&id);
            if !shaken && !restless {
                continue;
            }
            let mut around: Vec<BodyId> = touched.cloned().unwrap_or_default();
            if !shaken {
                let members = self.assembly_members(id);
                around.extend(
                    members
                        .iter()
                        .filter_map(|member| neighbors.get(member))
                        .flatten()
                        .filter(|other| !members.contains(other)),
                );
                if around.is_empty() {
                    continue;
                }
            }
            // Le corps instable, ses voisins, et chacun avec toute son assembly (ADR-151 D2).
            let group: Vec<BodyId> = std::iter::once(id)
                .chain(
                    around
                        .iter()
                        .copied()
                        .filter(|other| !proxies.contains(other)),
                )
                .flat_map(|member| self.assembly_members(member))
                .collect();
            let caught = || around.iter().chain(&group).all(in_place);
            if !shaken && !caught() {
                continue;
            }
            unstable.push(id);
            if previously_damped.contains(&id) {
                to_sleep.extend(group);
            } else {
                self.stack_damped.insert(id);
                to_damp.extend(group);
            }
        }

        // Palier 2 d'abord : un corps qui s'endort ne reste ni amorti ni surveillé.
        let sleeping: HashSet<BodyId> = to_sleep.iter().copied().collect();
        for &id in &to_sleep {
            self.stack_damped.remove(&id);
            if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
                if let Some((linear, angular)) = self.damping_backup.remove(&id) {
                    body.set_linear_damping(linear);
                    body.set_angular_damping(angular);
                }
                body.sleep();
            }
        }
        let damped: HashSet<BodyId> = to_damp
            .into_iter()
            .filter(|id| !sleeping.contains(id))
            .collect();
        // Un parcours dans l'ordre de `rapier` amortit le groupe et rend son amortissement
        // à qui n'en fait plus partie.
        for (handle, body) in self.inner.bodies.iter_mut() {
            let id = BodyId::from_handle(handle);
            if damped.contains(&id) {
                self.damping_backup
                    .entry(id)
                    .or_insert((body.linear_damping(), body.angular_damping()));
                body.set_linear_damping(STACK_DAMPING);
                body.set_angular_damping(STACK_DAMPING);
            } else if let Some((linear, angular)) = self.damping_backup.remove(&id) {
                body.set_linear_damping(linear);
                body.set_angular_damping(angular);
            }
        }
        for id in unstable {
            self.push_single_body_event(id, event_kind::CLAMPED, event_data::CLAMPED_STACKING);
        }
    }

    /// Voisins dynamiques de chaque corps dynamique, d'après les paires en contact actif,
    /// dans l'ordre déterministe des paires de `rapier` (R-1020).
    fn dynamic_neighbors(&self) -> HashMap<BodyId, Vec<BodyId>> {
        let parent = |collider: ColliderHandle| {
            self.inner
                .colliders
                .get(collider)
                .and_then(Collider::parent)
        };
        let dynamic = |handle: RigidBodyHandle| {
            self.inner
                .bodies
                .get(handle)
                .is_some_and(RigidBody::is_dynamic)
        };
        let mut neighbors: HashMap<BodyId, Vec<BodyId>> = HashMap::new();
        for pair in self.inner.contact_pairs() {
            if !pair.has_any_active_contact() {
                continue;
            }
            let (Some(a), Some(b)) = (parent(pair.collider1), parent(pair.collider2)) else {
                continue;
            };
            if a != b && dynamic(a) && dynamic(b) {
                let (a, b) = (BodyId::from_handle(a), BodyId::from_handle(b));
                neighbors.entry(a).or_default().push(b);
                neighbors.entry(b).or_default().push(a);
            }
        }
        neighbors
    }

    /// Les sillages de ce sous-pas (ADR-214 D8) : chaque corps qui a un sillage et qui va, relativement à l'air de son centre
    /// de masse, plus vite que [`wake::MIN_SPEED`] en laisse un derrière lui, le long de cette vitesse. Dans l'ordre des corps
    /// de `rapier`, qui est déterministe ; un corps cinématique y compte comme les autres, à la vitesse que `rapier` lui tient.
    fn wake_emitters(&self, field: &AirField<'_>) -> wake::Wakes {
        if self.aero.values().all(|profile| profile.wake.is_none()) {
            return wake::Wakes::default();
        }
        wake::Wakes::new(self.inner.bodies.iter().filter_map(|(handle, body)| {
            let profile = self.aero.get(&BodyId::from_handle(handle))?;
            let origin = body.mass_properties().world_com;
            let relative = body.linvel() - field.wind_at(origin);
            let speed = relative.length();
            // Sous le seuil, ou non fini : pas de direction.
            if !(speed >= wake::MIN_SPEED && speed.is_finite()) {
                return None;
            }
            Some(wake::Emitter {
                group: profile.group?,
                origin,
                direction: -relative / speed,
                wake: profile.wake?,
            })
        }))
    }

    /// La réduction de traînée qu'un corps a subie dans les sillages au dernier sous-pas (ADR-214 D8), de 0 à 1 ; 0 pour un corps
    /// sans profil.
    pub(crate) fn wake_reading(&self, id: BodyId) -> f32 {
        self.aero
            .get(&id)
            .map_or(0.0, |profile| profile.wake_reading)
    }

    /// Applique les forces environnementales de chaque corps avant un sous-pas
    /// (§10.6) : la traînée de l'air, relative au vent, sur sa part sèche ; la portance ;
    /// et dans un fluide, au point de chaque cellule immergée (ADR-213 D1, D2), la poussée
    /// d'Archimède, la traînée et l'amortissement, relatifs à l'eau immobile.
    ///
    /// Les forces `rapier` persistent d'un pas à l'autre ; on les remet à zéro
    /// puis on les repose à chaque sous-pas, à partir de la vitesse courante. La
    /// gravité, appliquée par `rapier`, n'est pas touchée. L'ordre de parcours
    /// est celui, déterministe, des corps `rapier` (R-1020).
    fn apply_aero_forces(&mut self) {
        let has_fluid = self.fluid.is_some() || !self.fluid_volumes.is_empty();
        // ADR-220 D1 : une zone qui change la gravité tire tout corps dynamique ; au sous-pas qui suit son retrait, tous
        // sont encore planifiés, pour que sa force tombe.
        let zone_gravity = self.zones.iter().any(|zone| zone.gravity.is_some());
        let plan_all = has_fluid || zone_gravity || self.zone_gravity_applied;
        self.zone_gravity_applied = zone_gravity;
        if self.aero.is_empty() && !plan_all {
            // Les forces `rapier` persistent : la dernière eau retirée, ce qu'elle posait — la poussée d'un corps qui
            // flottait, endormi compris — resterait appliqué sans fin. Une remise à zéro, une fois.
            if self.environment_forces_posed {
                self.environment_forces_posed = false;
                for (_, body) in self.inner.bodies.iter_mut() {
                    if body.is_dynamic() {
                        body.reset_forces(false);
                        body.reset_torques(false);
                    }
                }
            }
            return;
        }
        self.environment_forces_posed = true;
        // ADR-214 D1, D2 : le vent, ses rafales et la densité de l'air se lisent au point où chaque force agit.
        let field = self.air_field();
        let flat_fluid = self.fluid;
        // ADR-207 D2 : la surface plate se compare au monde, l'origine pouvant être hors de zéro en Y.
        let origin_y = self.origin.origin().y;
        let gravity = self.inner.gravity;
        let dt = self.config.fixed_dt();
        // ADR-213, précision de la tranche 1 bis : `rapier` tient les forces posées ici pendant ses `n` sous-pas
        // internes, où le corps se déplace. Une force qui dépend de la pose — la poussée d'un fluide, la force d'une zone
        // de gravité (ADR-220 D1) — s'y juge donc à la pose
        // moyenne où ces sous-pas l'auraient évaluée, `dt·(n−1)/(2n)` plus loin selon la vitesse : jugée au début du
        // pas, elle retardait, et le retard faisait entrer de l'énergie (`(n−1)/(2n)·(ω·dt)²` par pas) dans tout
        // mouvement que la poussée rappelle. À un sous-pas, l'avance est nulle et rien ne change.
        let substeps = self
            .inner
            .integration_parameters
            .num_solver_iterations
            .max(1) as f32;
        let lead = dt * (substeps - 1.0) / (2.0 * substeps);
        // ADR-213, tranche 6 : la surface a l'épaisseur que le pas résout (`immersion::sample_immersion`).
        let soft = immersion::soft_resolution(gravity, dt);
        // Références partagées prises avant l'itération : `bodies.iter()` n'emprunte
        // alors que `inner.bodies`, laissant lire `colliders`, `aero`, les volumes.
        let colliders = &self.inner.colliders;
        let aero = &self.aero;
        let fluid_volumes = &self.fluid_volumes;
        let body_water = &self.body_water;
        // Les solides fixes — les tuiles du monde —, pour la part des cellules qui y déborde.
        let solids = self.query_pipeline(RapierQueryFilter::only_fixed().exclude_sensors());
        // ADR-214 D8 : les sillages de ce sous-pas, rangés dans une grille, lus par chaque corps qui traîne.
        let wakes = self.wake_emitters(&field);
        let wake_max = self.wake_max_per_body;
        // Passe 1, en lecture : calcule le plan de chaque corps dans l'ordre
        // déterministe de `rapier`, en consultant son profil par clé. Avec un
        // fluide, **tout** corps dynamique est planifié — même hors de l'eau —
        // pour que sa poussée précédente soit remise à zéro à la sortie.
        let plans: Vec<BodyForcePlan> = self
            .inner
            .bodies
            .iter()
            .filter(|(_, body)| body.is_dynamic() && !body.is_sleeping())
            .filter_map(|(handle, body)| {
                let profile = aero.get(&BodyId::from_handle(handle));
                if profile.is_none() && !plan_all {
                    return None;
                }
                // La pose où juger le fluide et la zone de gravité, et de combien son centre de masse y est déplacé : les
                // points d'application en sont ramenés, pour que chaque force garde, autour du centre de masse
                // d'aujourd'hui, le bras de levier qu'elle a à la pose jugée.
                let predicted = ((has_fluid || zone_gravity) && lead > 0.0)
                    .then(|| body.predict_position_using_velocity(lead));
                let (fluid_pose, shift) = match &predicted {
                    Some(pose) => (
                        pose,
                        pose.translation + pose.rotation * body.local_center_of_mass()
                            - body.center_of_mass(),
                    ),
                    None => (body.position(), Vec3::ZERO),
                };
                let water = body_water.get(&BodyId::from_handle(handle));
                let immersion = if has_fluid {
                    immersion::sample_immersion(
                        body,
                        fluid_pose,
                        water.map_or(&[][..], |water| &water.floats),
                        colliders,
                        fluid_volumes,
                        &flat_fluid,
                        origin_y,
                        soft,
                        |p| solids.intersect_point(p).next().is_some(),
                    )
                } else {
                    None
                };
                let mut central = Vec3::ZERO;
                let mut at_points = Vec::new();
                let mut torque = Vec3::ZERO;
                let mut readings = Vec::new();
                let mut envelope_readings = Vec::new();
                let mut wake_reduction = 0.0;
                if let Some(profile) = profile {
                    let center = body.mass_properties().world_com;
                    // ADR-214 D8 : dans le sillage d'un autre corps, la traînée est réduite d'autant.
                    if !wakes.is_empty() {
                        wake_reduction =
                            wakes.reduction_at(profile.group.unwrap_or(u64::MAX), center, wake_max);
                    }
                    // L'air ne traîne que la part sèche (ADR-213 D2) ; hors de l'eau, la traînée d'avant au bit près.
                    let drag_cd_a = match &immersion {
                        Some(im) => profile.drag_cd_a * (1.0 - im.fraction),
                        None => profile.drag_cd_a,
                    } * (1.0 - wake_reduction);
                    central = drag_force(
                        body,
                        field.wind_at(center),
                        drag_cd_a,
                        field.density_at(center),
                    );
                    let pose = body.position();
                    for (rank, surface) in profile.lift_surfaces.iter().enumerate() {
                        match &surface.foil {
                            // ADR-214 D4 : la loi à incidence, dans le milieu où est le point.
                            Some(foil) => {
                                let (forces, reading) =
                                    foil_force(body, pose, surface, foil, |point| {
                                        // Dans un fluide, l'eau immobile d'ADR-213 (Q4) ; sinon l'air, vent compris.
                                        match fluid_density_at(
                                            point,
                                            &flat_fluid,
                                            origin_y,
                                            fluid_volumes,
                                        ) {
                                            Some(density) => (Vec3::ZERO, density),
                                            None => (field.wind_at(point), field.density_at(point)),
                                        }
                                    });
                                at_points.extend(forces);
                                if reading != surface.reading {
                                    readings.push((rank, reading));
                                }
                            }
                            None => at_points.extend(lift_force(
                                body,
                                pose,
                                surface,
                                |point| field.wind_at(point),
                                |point| field.density_at(point),
                            )),
                        }
                    }
                    // ADR-214 D7 : chaque enveloppe porte au point de son node, dans l'air qui l'entoure ; dans un
                    // fluide, elle ne porte plus dans l'air, et la flottaison des cellules (ADR-213 D1) prend le relais.
                    for (rank, envelope) in profile.envelopes.iter().enumerate() {
                        let point = pose.translation + pose.rotation * envelope.local_point;
                        let reading =
                            if fluid_density_at(point, &flat_fluid, origin_y, fluid_volumes)
                                .is_some()
                            {
                                EnvelopeReading {
                                    lift: 0.0,
                                    in_fluid: true,
                                }
                            } else {
                                let air = field.sample(point);
                                let (force, lift) = envelope_lift_at(
                                    air.air_density,
                                    air.air_temperature,
                                    envelope.gas_density,
                                    envelope.temperature,
                                    envelope.volume,
                                    air.gravity,
                                );
                                if force != Vec3::ZERO {
                                    at_points.push((force, point));
                                }
                                EnvelopeReading {
                                    lift,
                                    in_fluid: false,
                                }
                            };
                        if reading != envelope.reading {
                            envelope_readings.push((rank, reading));
                        }
                    }
                }
                // ADR-220 D1 : après la traînée, qu'elle ne remplace pas.
                if zone_gravity {
                    // La différence entre la gravité de la zone et celle que `rapier` applique, au centre de masse de la
                    // pose jugée, à l'échelle de gravité du corps.
                    let local = field
                        .sample(body.mass_properties().world_com + shift)
                        .gravity;
                    if local != gravity {
                        central += (local - gravity) * (body.mass() * body.gravity_scale());
                    }
                }
                if let Some(im) = &immersion {
                    torque = fluid_cell_forces(
                        body,
                        im,
                        water,
                        fluid_pose.rotation,
                        shift,
                        gravity,
                        dt,
                        &mut at_points,
                    );
                }
                Some(BodyForcePlan {
                    handle,
                    central,
                    at_points,
                    torque,
                    readings,
                    envelope_readings,
                    wake: wake_reduction,
                })
            })
            .collect();
        // Passe 2, en écriture : remise à zéro une seule fois par corps, puis
        // repose de toutes ses forces (les forces `rapier` s'accumulent). Les couples
        // aussi : `add_force_at_point` ajoute au couple du corps, que `reset_forces` ne
        // touche pas. Sans `reset_torques`, le couple d'une poussée décentrée ou d'une
        // portance s'ajoutait à lui-même à chaque sous-pas, sans fin, et persistait hors
        // de l'eau : un cube au repos que l'eau gagnait tournait jusqu'au plafond de
        // `rapier` (47 rad/s) et traversait le terrain (CI de 6cdc2ec, 2026-10-12).
        for plan in plans {
            if let Some(profile) = self.aero.get_mut(&BodyId::from_handle(plan.handle)) {
                profile.wake_reading = plan.wake;
            }
            if !plan.envelope_readings.is_empty() {
                if let Some(profile) = self.aero.get_mut(&BodyId::from_handle(plan.handle)) {
                    for (rank, reading) in &plan.envelope_readings {
                        if let Some(envelope) = profile.envelopes.get_mut(*rank) {
                            envelope.reading = *reading;
                        }
                    }
                }
            }
            if !plan.readings.is_empty() {
                if let Some(profile) = self.aero.get_mut(&BodyId::from_handle(plan.handle)) {
                    for (rank, reading) in &plan.readings {
                        if let Some(surface) = profile.lift_surfaces.get_mut(*rank) {
                            surface.reading = *reading;
                        }
                    }
                }
            }
            if let Some(body) = self.inner.bodies.get_mut(plan.handle) {
                body.reset_forces(false);
                body.reset_torques(false);
                body.add_force(plan.central, false);
                for (force, point) in plan.at_points {
                    body.add_force_at_point(force, point, false);
                }
                if plan.torque != Vec3::ZERO {
                    body.add_torque(plan.torque, false);
                }
            }
        }
    }

    /// Déplace d'un même mouvement rigide les corps d'une assembly et ceux des assemblies que des attaches lui relient
    /// (ADR-183 D2) : son corps racine arrive à la position locale et à la rotation données, les vitesses tournent avec
    /// l'ensemble, ou s'annulent avec `reset`. Les contacts et la détection continue repartent de la nouvelle pose ; un
    /// ancrage au monde n'est pas déplacé. Une assembly endormie par l'activité le reste, ses vitesses gardées tournées.
    /// Faux sans l'assembly ou pour une pose non finie.
    pub fn move_assembly(
        &mut self,
        assembly: Handle,
        position: Vec3,
        rotation: Quat,
        reset: bool,
    ) -> bool {
        if !position.is_finite()
            || !rotation.is_finite()
            || rotation.length_squared() <= f32::EPSILON
        {
            return false;
        }
        let Some(root) = self
            .members
            .get(&handle_key(assembly))
            .and_then(|members| members.first())
            .copied()
        else {
            return false;
        };
        let Some(old) = self.pose(root) else {
            return false;
        };
        let turn = rotation.normalize() * old.rotation.inverse();
        let turned = |velocity: Vec3| if reset { Vec3::ZERO } else { turn * velocity };
        for member in self.ensemble_assemblies(assembly) {
            // Une pose demandée avant la téléportation ne la ramène pas en arrière.
            self.frozen_targets.remove(&handle_key(member));
            let bodies = self
                .members
                .get(&handle_key(member))
                .cloned()
                .unwrap_or_default();
            for id in bodies {
                let suspended = if let Some(sleep) = self.forced_sleep.get_mut(&id) {
                    sleep.linvel = turned(sleep.linvel);
                    sleep.angvel = turned(sleep.angvel);
                    true
                } else {
                    false
                };
                let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
                    continue;
                };
                let pose = *body.position();
                let moved = RapierPose::from_parts(
                    position + turn * (pose.translation - old.translation),
                    (turn * pose.rotation).normalize(),
                );
                let (linear, angular) = (turned(body.linvel()), turned(body.angvel()));
                body.set_position(moved, !suspended);
                if !suspended {
                    body.set_linvel(linear, true);
                    body.set_angvel(angular, true);
                }
                if body.is_kinematic() {
                    body.set_next_kinematic_position(moved);
                }
            }
        }
        true
    }

    /// Demande une force en repère monde pour le prochain pas, au centre de masse, ou au point du repère du corps
    /// donné (ADR-183 D1). Une valeur non finie est ignorée.
    pub fn apply_force(&mut self, id: BodyId, force: Vec3, local_point: Option<Vec3>) {
        if force.is_finite() && local_point.is_none_or(Vec3::is_finite) {
            self.external.push(ExternalForce {
                body: id,
                force,
                local_point,
                torque: Vec3::ZERO,
                local: false,
            });
        }
    }

    /// Demande un couple en repère monde pour le prochain pas (ADR-183 D1). Une valeur non finie est ignorée.
    pub fn apply_torque(&mut self, id: BodyId, torque: Vec3) {
        if torque.is_finite() {
            self.external.push(ExternalForce {
                body: id,
                force: Vec3::ZERO,
                local_point: None,
                torque,
                local: false,
            });
        }
    }

    /// Demande la force et le couple d'un contrôleur pour le prochain pas (`SET_BODY_FORCES`, ADR-204 D7) : au repère
    /// du monde, ou à celui du corps, tourné avec lui à chaque sous-pas. Faux, et ignorés, si une valeur n'est pas finie
    /// ou si le corps n'existe pas.
    pub fn push_body(&mut self, id: BodyId, push: &crate::sim::BodyPush) -> bool {
        if !push.force.is_finite()
            || !push.torque.is_finite()
            || !push.point.is_none_or(Vec3::is_finite)
            || self.inner.bodies.get(id.handle()).is_none()
        {
            return false;
        }
        self.external.push(ExternalForce {
            body: id,
            force: push.force,
            local_point: push.point,
            torque: push.torque,
            local: push.local,
        });
        true
    }

    /// Fige une assembly, ou la rend au moteur (ADR-183 D3). Figés, ses corps dynamiques sont cinématiques, à l'arrêt :
    /// rien ne les pousse, ils portent et bloquent ; ses roues ne tournent pas et ses moteurs sont en pause. Rendus au
    /// moteur, ils repartent à l'arrêt. Faux pour une assembly inconnue.
    pub fn set_frozen(&mut self, assembly: Handle, frozen: bool) -> bool {
        let key = handle_key(assembly);
        let Some(members) = self.members.get(&key).cloned() else {
            return false;
        };
        if frozen == self.frozen.contains_key(&key) {
            return true;
        }
        // Une assembly que `SAFE` tient revient au moteur avant que l'API ne la fige.
        self.release_safe(key);
        if frozen {
            let mut held = Vec::with_capacity(members.len());
            for id in members {
                let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
                    continue;
                };
                if !body.is_dynamic() {
                    continue;
                }
                // Une vitesse gardée par la gestion d'activité ne vaut plus.
                self.forced_sleep.remove(&id);
                body.set_linvel(Vec3::ZERO, true);
                body.set_angvel(Vec3::ZERO, true);
                body.set_body_type(RigidBodyType::KinematicPositionBased, true);
                let place = *body.position();
                body.set_next_kinematic_position(place);
                held.push(id);
            }
            self.frozen.insert(key, held);
            self.still_vehicle(assembly);
        } else {
            self.frozen_targets.remove(&key);
            for id in self.frozen.remove(&key).unwrap_or_default() {
                let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
                    continue;
                };
                body.set_body_type(RigidBodyType::Dynamic, true);
                body.set_linvel(Vec3::ZERO, true);
                body.set_angvel(Vec3::ZERO, true);
                body.wake_up(true);
            }
        }
        true
    }

    /// Mène une assembly figée (ADR-183 D4) : au prochain pas, son corps racine arrive à la pose locale donnée, les
    /// autres suivent du même mouvement rigide, le chemin réparti sur les sous-pas ; le solveur en déduit la vitesse, si
    /// bien qu'elle pousse et porte. Faux si elle n'est pas figée ; une pose non finie est ignorée.
    pub fn drive_frozen(&mut self, assembly: Handle, position: Vec3, rotation: Quat) -> bool {
        let key = handle_key(assembly);
        let Some(held) = self.frozen.get(&key) else {
            return false;
        };
        if !position.is_finite()
            || !rotation.is_finite()
            || rotation.length_squared() <= f32::EPSILON
        {
            return true;
        }
        let Some(old) = self
            .members
            .get(&key)
            .and_then(|members| members.first())
            .and_then(|root| self.pose(*root))
        else {
            return true;
        };
        let turn = rotation.normalize() * old.rotation.inverse();
        let targets = held
            .iter()
            .filter_map(|&body| {
                let from = self.pose(body)?;
                let to = Pose {
                    translation: position + turn * (from.translation - old.translation),
                    rotation: (turn * from.rotation).normalize(),
                };
                Some(FrozenTarget { body, from, to })
            })
            .collect();
        self.frozen_targets.insert(key, targets);
        true
    }

    /// Mène un seul corps d'une assembly figée (ADR-204 D7, Q4) : au prochain pas, il arrive à la pose locale donnée,
    /// le chemin réparti sur les sous-pas ; les autres restent où ils sont, sauf s'ils sont menés eux aussi. Faux si elle
    /// n'est pas figée ou si le corps n'est pas l'un des siens que le gel tient ; une pose non finie est ignorée.
    pub fn drive_frozen_body(
        &mut self,
        assembly: Handle,
        body: BodyId,
        position: Vec3,
        rotation: Quat,
    ) -> bool {
        let key = handle_key(assembly);
        if !self
            .frozen
            .get(&key)
            .is_some_and(|held| held.contains(&body))
        {
            return false;
        }
        if !position.is_finite()
            || !rotation.is_finite()
            || rotation.length_squared() <= f32::EPSILON
        {
            return true;
        }
        let Some(from) = self.pose(body) else {
            return false;
        };
        let target = FrozenTarget {
            body,
            from,
            to: Pose {
                translation: position,
                rotation: rotation.normalize(),
            },
        };
        let targets = self.frozen_targets.entry(key).or_default();
        targets.retain(|held| held.body != body);
        targets.push(target);
        true
    }

    /// Pose la pose suivante de chaque corps figé qu'on mène, à la fraction `part` de son chemin.
    fn drive_substep(&mut self, part: f32) {
        for target in self.frozen_targets.values().flatten() {
            let Some(body) = self.inner.bodies.get_mut(target.body.handle()) else {
                continue;
            };
            let next = RapierPose::from_parts(
                target.from.translation.lerp(target.to.translation, part),
                target.from.rotation.slerp(target.to.rotation, part),
            );
            body.set_next_kinematic_position(next);
        }
    }

    /// Pose courante d'un corps, ou `None` s'il n'existe plus.
    #[must_use]
    pub fn pose(&self, id: BodyId) -> Option<Pose> {
        self.inner.bodies.get(id.handle()).map(|body| {
            // `rapier` rend une pose `glam` : translation et rotation se lisent
            // directement dans les types d'AXION (mêmes types, R-460).
            let pose = body.position();
            Pose {
                translation: pose.translation,
                rotation: pose.rotation,
            }
        })
    }

    /// Pose le collider de rang `index` d'un corps dans le repère de ce corps : un collider porté
    /// par un node animé suit sa pose (R-1430, ADR-155). Les rangs sont ceux de la création. La
    /// masse du corps suit au pas suivant, comme rapier le fait d'un collider modifié. Un corps
    /// endormi de lui-même se réveille — rapier ne le fait pas, et le collider traverserait ce qu'il
    /// pousse — ; un corps suspendu par la gestion d'activité le reste (ADR-153 D4). Faux si le
    /// corps ou le rang n'existent pas, ou si la pose n'est pas finie.
    pub fn set_collider_local(
        &mut self,
        id: BodyId,
        index: usize,
        translation: Vec3,
        rotation: Quat,
    ) -> bool {
        if !translation.is_finite() || !rotation.is_finite() {
            return false;
        }
        let Some(handle) = self
            .inner
            .bodies
            .get(id.handle())
            .and_then(|body| body.colliders().get(index).copied())
        else {
            return false;
        };
        let Some(collider) = self.inner.colliders.get_mut(handle) else {
            return false;
        };
        collider.set_position_wrt_parent(RapierPose::from_parts(translation, rotation));
        if !self.forced_sleep.contains_key(&id) {
            if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
                body.wake_up(true);
            }
        }
        true
    }

    /// Le node que porte un corps d'assembly, `None` pour un corps sans identité.
    #[must_use]
    pub fn body_node(&self, id: BodyId) -> Option<u32> {
        self.identity.get(&id).map(|identity| identity.node)
    }

    /// Vrai si le corps existe et est cinématique.
    #[must_use]
    pub fn is_kinematic(&self, id: BodyId) -> bool {
        self.inner
            .bodies
            .get(id.handle())
            .is_some_and(rapier3d::dynamics::RigidBody::is_kinematic)
    }

    /// Impose la pose d'un corps cinématique pour le prochain pas (§10.2).
    ///
    /// Sans effet si le corps n'existe pas. Sur un corps non cinématique,
    /// `rapier` ignore l'ordre.
    pub fn set_kinematic_pose(&mut self, id: BodyId, position: Vec3, rotation: Quat) {
        // Un corps que `SAFE` tient n'est mené par personne (ADR-192 D5).
        if self.is_safe_held(id) {
            return;
        }
        if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
            body.set_next_kinematic_position(RapierPose::from_parts(position, rotation));
        }
    }

    /// Applique ou lève le palier 1 de la dégradation (§25.6, FM-21) : une itération de
    /// solveur et un sous-pas de moins que la configuration. Le reste de la configuration
    /// du monde est inchangé ; lever le palier rend exactement les valeurs configurées.
    pub fn set_degraded_solver(&mut self, degraded: bool) {
        self.solver_degraded = degraded;
        self.inner.integration_parameters.num_solver_iterations = self.solver_iterations() as usize;
        self.refresh_chain_iterations();
    }

    /// Itérations de solveur que rapier applique à ce corps : celles du monde ([`solver_iterations`](Self::solver_iterations)),
    /// plus celles qu'une chaîne de joints à moteur ajoute (ADR-216, précision du 2026-12-29) ; `None` pour un corps
    /// inconnu.
    #[must_use]
    pub fn body_solver_iterations(&self, id: BodyId) -> Option<u32> {
        let body = self.inner.bodies.get(id.handle())?;
        Some(self.solver_iterations() + body.additional_solver_iterations() as u32)
    }

    /// Itérations du solveur appliquées : `physics.velocity_iterations` (au moins 1), une
    /// de moins au palier 1 de la dégradation sans descendre sous 2 (§25.6).
    #[must_use]
    pub fn solver_iterations(&self) -> u32 {
        let configured = self.config.velocity_iterations.max(1);
        if self.solver_degraded {
            configured.saturating_sub(1).max(configured.min(2))
        } else {
            configured
        }
    }

    /// Sous-pas maximaux par tick appliqués : `sim.max_substeps`, un de moins au palier 1
    /// de la dégradation sans descendre sous 1 (§25.6). Le temps que l'accumulateur ne peut
    /// plus rattraper est abandonné, jamais rejoué (R-990).
    #[must_use]
    pub fn max_substeps(&self) -> u32 {
        let configured = self.config.max_substeps();
        if self.solver_degraded {
            configured.saturating_sub(1).max(1)
        } else {
            configured
        }
    }

    /// Fixe la gravité de la dimension (§10.6, R-611). Prend effet au prochain
    /// pas.
    pub fn set_gravity(&mut self, gravity: Vec3) {
        self.inner.gravity = gravity;
    }

    /// Applique une impulsion à un corps (§10.5, API), instantanée.
    ///
    /// Sans effet si le corps n'existe pas ou n'est pas dynamique. Au point
    /// `local_point` (coordonnées locales du corps) si `at_point`, sinon au
    /// centre de masse ; réveille le corps. Suspendu par la gestion d'activité, il retrouve d'abord la vitesse mise
    /// de côté, à laquelle l'impulsion s'ajoute (ADR-153 D4, R-1890) : un simple réveil la perdrait. Un corps que
    /// `SAFE` tient figé garde la sienne jusqu'à ce que `SAFE` le rende.
    pub fn apply_impulse(&mut self, id: BodyId, impulse: Vec3, local_point: Vec3, at_point: bool) {
        if self.forced_sleep.contains_key(&id) && !self.is_safe_held(id) {
            self.end_forced_sleep(id);
        }
        if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
            if at_point {
                let world_point = body.position().transform_point(local_point);
                body.apply_impulse_at_point(impulse, world_point, true);
            } else {
                body.apply_impulse(impulse, true);
            }
        }
    }

    /// Attribue ses groupes de collision à un corps (§10.4, R-980).
    ///
    /// Sans effet si le corps n'existe pas. Le corps porte un seul collider ; le
    /// filtre s'y applique. À défaut d'appel, un corps est membre de tous les
    /// groupes et entre en collision avec tous ([`CollisionGroups::ALL`]).
    pub fn set_collision_groups(&mut self, id: BodyId, groups: CollisionGroups) {
        // On copie les handles avant de muter : `bodies` et `colliders` sont deux
        // ensembles distincts, mais l'emprunt du corps doit finir avant l'accès
        // mutable aux colliders.
        let handles: Vec<_> = match self.inner.bodies.get(id.handle()) {
            Some(body) => body.colliders().to_vec(),
            None => return,
        };
        let interaction = groups.to_rapier();
        for handle in handles {
            if let Some(collider) = self.inner.colliders.get_mut(handle) {
                collider.set_collision_groups(interaction);
            }
        }
    }

    /// Déclare la détection continue de collision (CCD) complète d'un corps, ou rend
    /// le corps à la CCD automatique.
    ///
    /// Sans effet si le corps n'existe pas. Déclarée, la CCD complète — balayage des
    /// corps fixes, cinématiques et dynamiques — reste active. Sinon, elle s'active
    /// d'elle-même au sous-pas où `|v|·dt > 0.5·min_dim` (fiche 5.23), et se coupe
    /// en deçà ; contre les seuls colliders fixes, `rapier` balaie de toute façon un
    /// corps rapide.
    pub fn set_ccd_enabled(&mut self, id: BodyId, enabled: bool) {
        if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
            body.enable_ccd(enabled);
            if enabled {
                self.ccd_declared.insert(id);
            } else {
                self.ccd_declared.remove(&id);
            }
        }
    }

    /// Amortissements linéaire et angulaire d'un corps, ou `None` s'il n'existe pas.
    #[must_use]
    pub fn damping(&self, id: BodyId) -> Option<(f32, f32)> {
        self.inner
            .bodies
            .get(id.handle())
            .map(|body| (body.linear_damping(), body.angular_damping()))
    }

    /// Dit si une assembly est au repos : chacun de ses corps mobiles dort, ou a été endormi par la gestion d'activité ; une
    /// assembly dont aucun corps ne bouge (décor, épave fixe) l'est toujours. `None` si l'assembly n'a aucun corps.
    #[must_use]
    pub fn assembly_asleep(&self, assembly: Handle) -> Option<bool> {
        let bodies = self.assembly_bodies(assembly);
        if bodies.is_empty() {
            return None;
        }
        Some(bodies.iter().all(|id| {
            self.inner.bodies.get(id.handle()).is_none_or(|body| {
                !body.is_dynamic_or_kinematic()
                    || body.is_sleeping()
                    || self.forced_sleep.contains_key(id)
            })
        }))
    }

    /// Indique si un corps dort, ou `None` s'il n'existe pas.
    #[must_use]
    pub fn is_sleeping(&self, id: BodyId) -> Option<bool> {
        self.inner
            .bodies
            .get(id.handle())
            .map(rapier3d::prelude::RigidBody::is_sleeping)
    }

    /// Indique si la CCD est activée sur un corps, ou `None` s'il n'existe pas.
    #[must_use]
    pub fn is_ccd_enabled(&self, id: BodyId) -> Option<bool> {
        self.inner
            .bodies
            .get(id.handle())
            .map(rapier3d::prelude::RigidBody::is_ccd_enabled)
    }

    /// Vitesse linéaire d'un corps, en m/s, ou `None` s'il n'existe pas.
    #[must_use]
    pub fn velocity(&self, id: BodyId) -> Option<Vec3> {
        self.inner
            .bodies
            .get(id.handle())
            .map(rapier3d::prelude::RigidBody::linvel)
    }

    /// Vitesse angulaire d'un corps, en rad/s, ou `None` s'il n'existe pas.
    #[must_use]
    pub fn angular_velocity(&self, id: BodyId) -> Option<Vec3> {
        self.inner
            .bodies
            .get(id.handle())
            .map(rapier3d::prelude::RigidBody::angvel)
    }

    /// Fixe le vent de la dimension (§10.6, `physics.wind`).
    ///
    /// Le vent n'agit qu'à travers la traînée : un corps sans traînée l'ignore.
    pub fn set_wind(&mut self, wind: Vec3) {
        self.wind = wind;
    }

    /// Vent courant de la dimension.
    #[must_use]
    pub fn wind(&self) -> Vec3 {
        self.wind
    }

    /// Fixe (ou retire, avec `None`) l'air déclaré de la dimension (ADR-214 D1). Sans, la densité de l'air vaut
    /// [`STANDARD_AIR_DENSITY`](crate::forces::STANDARD_AIR_DENSITY) partout, comme avant ADR-214. Prend effet au prochain sous-pas.
    pub fn set_air(&mut self, air: Option<AirEnvironment>) {
        self.air = air;
    }

    /// L'air déclaré de la dimension, ou `None`.
    #[must_use]
    pub fn air(&self) -> Option<AirEnvironment> {
        self.air
    }

    /// La masse volumique de l'air au point local `local` du monde, en kg/m³ (ADR-214 D1) : l'altitude se compare au
    /// monde, l'origine pouvant être hors de zéro en Y (ADR-207 D2).
    #[must_use]
    pub fn air_density_at(&self, local: Vec3) -> f32 {
        // ADR-214 D3 : zones comprises ; sans zone, l'air déclaré seul, au bit près.
        self.air_field().density_at(local)
    }

    /// Fixe (ou retire, avec `None`) les rafales de la dimension (ADR-214 D2).
    pub fn set_gusts(&mut self, gusts: Option<Gusts>) {
        self.gusts = gusts;
    }

    /// Les rafales de la dimension, ou `None`.
    #[must_use]
    pub fn gusts(&self) -> Option<Gusts> {
        self.gusts
    }

    /// Recale l'horloge des rafales sur le tick `tick` du serveur (`SET_ENV_CLOCK`, ADR-214 D2) : le monde prédit d'un
    /// client la recale sur le tick du serveur auquel chaque pas correspond, et retrouve ainsi les mêmes rafales.
    pub fn set_env_clock(&mut self, tick: u64) {
        self.gust_time = tick as f64 * ENV_TICK_SECONDS;
    }

    /// L'instant des rafales, en s.
    #[must_use]
    pub fn gust_time(&self) -> f64 {
        self.gust_time
    }

    /// Le vent au point local `local`, rafale comprise, en m/s (ADR-214 D2).
    #[must_use]
    pub fn wind_at(&self, local: Vec3) -> Vec3 {
        self.air_field().wind_at(local)
    }

    /// L'air de la dimension tel que les forces le lisent, à l'instant courant, zones comprises.
    pub(crate) fn air_field(&self) -> AirField<'_> {
        AirField {
            wind: self.wind,
            air: self.air,
            gusts: self.gusts,
            time: self.gust_time,
            origin: self.origin.origin(),
            gravity: self.inner.gravity,
            zones: &self.zones,
        }
    }

    /// Pose les zones d'environnement de la dimension (`SET_ENV_ZONES`, ADR-214 D3), dans l'ordre où elles se composent :
    /// elles remplacent les précédentes ; une liste vide les retire.
    pub fn set_zones(&mut self, zones: Vec<EnvironmentZone>) {
        self.zones = zones;
    }

    /// Les zones d'environnement de la dimension, dans leur ordre.
    #[must_use]
    pub fn zones(&self) -> &[EnvironmentZone] {
        &self.zones
    }

    /// Tout l'environnement au point local `local`, zones comprises (ADR-214 D3).
    #[must_use]
    pub fn environment_at(&self, local: Vec3) -> ZoneSample {
        self.air_field().sample(local)
    }

    /// Fixe (ou retire, avec `None`) le fluide de la dimension (§10.6).
    ///
    /// Tant qu'un fluide est présent, tout corps dynamique dont une cellule plonge
    /// sous la surface reçoit poussée et traînée (ADR-213 D1). Un changement réveille
    /// tous les corps endormis : la surface plate s'étend à toute la dimension.
    pub fn set_fluid(&mut self, fluid: Option<FluidEnvironment>) {
        if self.fluid != fluid {
            self.wake_bodies_in(Vec3::splat(f32::NEG_INFINITY), Vec3::splat(f32::INFINITY));
        }
        self.fluid = fluid;
    }

    /// Fluide courant de la dimension, ou `None`.
    #[must_use]
    pub fn fluid(&self) -> Option<FluidEnvironment> {
        self.fluid
    }

    /// Pose (ou remplace) les volumes de fluide d'une section 16³ (C-38, R-642).
    ///
    /// Les volumes sont en coordonnées **locales**. Une liste vide retire la section.
    /// Tout corps dynamique dont une cellule touche un volume reçoit poussée et traînée
    /// du fluide (ADR-213 D1). Des volumes qui changent réveillent les corps endormis dont
    /// l'emprise touche l'ancienne ou la nouvelle étendue : un corps posé au fond d'une eau
    /// qu'on retire retombe, une caisse au sec que l'eau gagne flotte.
    pub fn set_fluid_volumes(&mut self, section: [i32; 3], volumes: Vec<FluidVolume>) {
        if volumes.is_empty() {
            self.remove_fluid_volumes(section);
            return;
        }
        let fresh = FluidSection::new(volumes);
        let old = self.fluid_volumes.get(&section).map(|old| {
            let same = old.volumes == fresh.volumes;
            (old.min, old.max, same)
        });
        match old {
            Some((_, _, true)) => {}
            Some((min, max, false)) => {
                self.wake_bodies_in(min.min(fresh.min), max.max(fresh.max));
            }
            None => self.wake_bodies_in(fresh.min, fresh.max),
        }
        self.fluid_volumes.insert(section, fresh);
    }

    /// Retire les volumes de fluide d'une section ; rend vrai s'ils existaient. Les corps
    /// endormis qui les touchaient se réveillent (ADR-213 D1).
    pub fn remove_fluid_volumes(&mut self, section: [i32; 3]) -> bool {
        match self.fluid_volumes.remove(&section) {
            Some(old) => {
                self.wake_bodies_in(old.min, old.max);
                true
            }
            None => false,
        }
    }

    /// Réveille les corps dynamiques endormis dont l'emprise touche la boîte `[min, max]` (coords locales). Un corps que
    /// la gestion d'activité tient suspendu (ADR-153 D4) le reste : elle le rendra elle-même.
    fn wake_bodies_in(&mut self, min: Vec3, max: Vec3) {
        let mut woken = Vec::new();
        for (handle, body) in self.inner.bodies.iter() {
            if !body.is_dynamic() || !body.is_sleeping() {
                continue;
            }
            if self.forced_sleep.contains_key(&BodyId::from_handle(handle)) {
                continue;
            }
            let touches = body
                .colliders()
                .iter()
                .filter_map(|collider| self.inner.colliders.get(*collider))
                .any(|collider| {
                    let aabb = collider.compute_aabb();
                    aabb.mins.cmple(max).all() && aabb.maxs.cmpge(min).all()
                });
            if touches {
                woken.push(handle);
            }
        }
        for handle in woken {
            if let Some(body) = self.inner.bodies.get_mut(handle) {
                body.wake_up(true);
            }
        }
    }

    /// Nombre de sections portant des volumes de fluide.
    #[must_use]
    pub fn fluid_volume_count(&self) -> usize {
        self.fluid_volumes.len()
    }

    /// Déclare l'identité d'un corps pour ses événements (§10.7) : l'assembly et le
    /// node qu'il représente. Sans effet si le corps n'existe pas. Le matériau d'un
    /// contact est celui du collider qui touche (ADR-149 D5).
    ///
    /// À défaut, un corps émet ses événements à [`Handle::ABSENT`]. Le monde ne
    /// fait que transporter cette identité : il n'en interprète rien (moteur
    /// générique, pas de branche sur un contenu).
    ///
    /// Les corps d'une même assembly s'y rangent dans l'ordre de leur identité : le premier
    /// est son corps racine (ADR-151 D2).
    pub fn set_body_identity(&mut self, id: BodyId, assembly: Handle, node: u32) {
        if self.inner.bodies.get(id.handle()).is_none() {
            return;
        }
        if let Some(previous) = self.identity.insert(id, BodyIdentity { assembly, node }) {
            if previous.assembly != assembly {
                self.forget_member(previous.assembly, id);
            }
        }
        if !assembly.is_absent() {
            let members = self.members.entry(handle_key(assembly)).or_default();
            if !members.contains(&id) {
                members.push(id);
            }
        }
    }

    /// Retire un corps de la liste de son assembly, et la liste vide.
    fn forget_member(&mut self, assembly: Handle, id: BodyId) {
        let key = handle_key(assembly);
        if let Some(members) = self.members.get_mut(&key) {
            members.retain(|member| *member != id);
            if members.is_empty() {
                self.members.remove(&key);
                // A181 : le réglage d'échelle propre à l'assembly part avec son dernier corps.
                self.assembly_scales.remove(&key);
                self.effective_scales.remove(&key);
            }
        }
    }

    /// Marque les colliders d'une assembly à plusieurs corps pour le filtre de paires
    /// (§10.4, ADR-151 D2) : ses corps ne se touchent pas entre eux, sauf
    /// `self_collision`. Sans effet sur une assembly inconnue ou à un seul corps, que rien
    /// ne filtre.
    pub fn seal_assembly(&mut self, assembly: Handle, self_collision: bool) {
        let key = handle_key(assembly);
        let members = match self.members.get(&key) {
            Some(members) if members.len() > 1 => members.clone(),
            _ => return,
        };
        let mut mark = PAIR_FILTERED | (u128::from(key) << PAIR_ASSEMBLY_SHIFT);
        if self_collision {
            mark |= PAIR_SELF_COLLIDES;
        }
        for id in members {
            let colliders = match self.inner.bodies.get(id.handle()) {
                Some(body) => body.colliders().to_vec(),
                None => continue,
            };
            for handle in colliders {
                if let Some(collider) = self.inner.colliders.get_mut(handle) {
                    collider.user_data = mark;
                    collider.set_active_hooks(
                        collider.active_hooks() | ActiveHooks::FILTER_CONTACT_PAIRS,
                    );
                }
            }
        }
    }

    /// Les corps de l'assembly d'un corps, le corps racine d'abord (ADR-151 D2) ; le corps
    /// seul s'il n'a pas d'identité ou que son assembly n'en a qu'un. L'assembly est l'unité
    /// d'activité, de garde-fou et de sommeil : un joint ne relie jamais un corps qu'on a
    /// endormi ou restauré à un corps qui ne l'a pas été.
    fn assembly_members(&self, id: BodyId) -> Vec<BodyId> {
        self.identity
            .get(&id)
            .and_then(|identity| self.members.get(&handle_key(identity.assembly)))
            .filter(|members| members.len() > 1 && members.contains(&id))
            .cloned()
            .unwrap_or_else(|| vec![id])
    }

    /// Les corps que la gestion d'activité traite d'un bloc avec `id` : ceux de son assembly
    /// (ADR-151 D2), et ceux des assemblies que des attaches lui relient, de proche en proche —
    /// l'ensemble d'ADR-171 D7, qui s'endort, se réveille et se plafonne comme un tout (CAP-37).
    fn activity_members(&self, id: BodyId) -> Vec<BodyId> {
        let Some(assembly) = self.identity.get(&id).map(|identity| identity.assembly) else {
            return vec![id];
        };
        let ensemble = self.ensemble_assemblies(assembly);
        if ensemble.len() < 2 {
            return self.assembly_members(id);
        }
        ensemble
            .iter()
            .flat_map(|handle| self.assembly_bodies(*handle).iter().copied())
            .collect()
    }

    /// Vrai pour un corps d'une assembly à plusieurs corps qui n'en est pas la racine :
    /// la gestion d'activité relève l'assembly par sa racine.
    fn is_secondary(&self, id: BodyId) -> bool {
        self.identity
            .get(&id)
            .and_then(|identity| self.members.get(&handle_key(identity.assembly)))
            .is_some_and(|members| members.len() > 1 && members[0] != id)
    }

    /// Les corps d'une assembly, le corps racine d'abord ; vide si elle n'en a aucun dans
    /// ce monde.
    #[must_use]
    pub fn assembly_bodies(&self, assembly: Handle) -> &[BodyId] {
        self.members
            .get(&handle_key(assembly))
            .map_or(&[], Vec::as_slice)
    }

    /// Résout de nouveau le matériau de chaque collider d'après la table de la session
    /// (ADR-149 D1) : un rechargement qui change un matériau atteint les corps et tuiles déjà
    /// créés. Les colliders sont parcourus dans l'ordre de `rapier` (R-1020) ; un collider sans
    /// matériau garde le contact neutre. Rend le nombre de colliders mis à jour.
    pub fn refresh_materials(&mut self, table: &MaterialTable) -> usize {
        let mut refreshed = 0;
        for (handle, collider) in self.inner.colliders.iter_mut() {
            let Some(material) = self.collider_materials.get_mut(&handle) else {
                continue;
            };
            if material.index == NO_MATERIAL {
                continue;
            }
            *material = table.resolve(material.index);
            apply_contact(collider, material);
            refreshed += 1;
        }
        for cells in self.cell_materials.values_mut() {
            cells.refresh(table);
        }
        self.set_impact_materials(table);
        refreshed
    }

    /// Donne à un champ de hauteurs du monde — un corps à un seul collider — les matériaux de
    /// ses cellules (ADR-180 D1).
    pub fn set_cell_materials(&mut self, body: BodyId, cells: CellMaterials) {
        if let Some(&collider) = self
            .inner
            .bodies
            .get(body.handle())
            .and_then(|body| body.colliders().first())
        {
            self.cell_materials.insert(collider, cells);
            if let Some(collider) = self.inner.colliders.get_mut(collider) {
                collider.set_active_hooks(
                    collider.active_hooks() | ActiveHooks::MODIFY_SOLVER_CONTACTS,
                );
            }
        }
    }

    /// Déclare un corps comme la tuile en boîtes d'une section (C-38, ADR-202) : `boxes`, en blocs relatifs à l'origine
    /// de la section, sont celles que portent ses colliders, et le corps est posé à cette origine. Le crochet de contact
    /// retire dès lors les points posés sur une face de ces boîtes qu'une autre boîte du monde cache — de cette tuile ou
    /// d'une voisine. Remplace ce que la section portait ; le retrait du corps l'oublie.
    pub fn set_world_solids(&mut self, body: BodyId, section: [i32; 3], boxes: Vec<[f32; 6]>) {
        let Some(rigid) = self.inner.bodies.get(body.handle()) else {
            return;
        };
        let colliders: Vec<ColliderHandle> = rigid.colliders().to_vec();
        for handle in &colliders {
            if let Some(collider) = self.inner.colliders.get_mut(*handle) {
                collider.set_active_hooks(
                    collider.active_hooks() | ActiveHooks::MODIFY_SOLVER_CONTACTS,
                );
            }
        }
        self.world_solids
            .insert(section, body.handle(), &colliders, boxes);
    }

    /// Les matériaux de contact des colliders d'un corps, dans l'ordre de ses colliders.
    #[must_use]
    pub fn body_materials(&self, id: BodyId) -> Vec<ContactMaterial> {
        self.inner
            .bodies
            .get(id.handle())
            .map_or_else(Vec::new, |body| {
                body.colliders()
                    .iter()
                    .filter_map(|collider| self.collider_materials.get(collider).copied())
                    .collect()
            })
    }

    /// Fixe le plafond d'événements par tick (R-1011). Au moins 1.
    pub fn set_max_events_per_tick(&mut self, max: usize) {
        self.max_events_per_tick = max.max(1);
    }

    /// Fixe le nombre de sillages qu'un corps compte au plus (`physics.wake_max_per_body`, ADR-214 D8) : les plus proches
    /// de leur départ. Au moins 1.
    pub fn set_wake_max_per_body(&mut self, max: usize) {
        self.wake_max_per_body = max.max(1);
    }

    /// Fixe le seuil d'impulsion des CONTACT_IMPULSE (§10.7, R-1012), en N·s.
    ///
    /// En dessous, un contact ne remonte pas dans le lot (destiné à Java). Une
    /// valeur négative laisse tout passer.
    pub fn set_contact_event_threshold(&mut self, threshold: f32) {
        self.contact_event_threshold = threshold;
    }

    /// Retire et renvoie le lot d'événements accumulé (§10.7, R-1010).
    ///
    /// À appeler une fois par tick, côté autoritatif. Le lot est vidé ; les
    /// événements du tick suivant repartent de zéro.
    pub fn drain_events(&mut self) -> Vec<PhysicsEvent> {
        self.event_slots.clear();
        core::mem::take(&mut self.events)
    }

    /// Nombre cumulé d'événements perdus faute de place dans un lot (R-1011).
    ///
    /// Jamais de perte silencieuse : ce compteur croît dès qu'un événement est
    /// écarté pour cause de plafond atteint, sans événement de sa paire où se fondre.
    #[must_use]
    pub fn dropped_event_count(&self) -> u64 {
        self.dropped_events
    }

    /// Nombre cumulé d'événements fondus, au-delà du plafond, dans celui de leur paire
    /// (R-1011) : leur impulsion est gardée si elle est la plus forte, leur détail perdu.
    #[must_use]
    pub fn aggregated_event_count(&self) -> u64 {
        self.aggregated_events
    }

    /// Fixe les bornes de vitesse d'un corps (R-180), en m/s et rad/s.
    ///
    /// Sans effet si le corps n'existe pas. À défaut d'appel, les défauts de la
    /// fiche s'appliquent (300 m/s, 100 rad/s). Une borne négative ou nulle
    /// n'aurait pas de sens : elles sont ramenées à zéro, ce qui fige la vitesse
    /// correspondante — usage légitime pour un corps qu'on veut immobiliser.
    pub fn set_velocity_limits(&mut self, id: BodyId, max_linear: f32, max_angular: f32) {
        if self.inner.bodies.get(id.handle()).is_none() {
            return;
        }
        self.velocity_limits
            .insert(id, (max_linear.max(0.0), max_angular.max(0.0)));
        self.raise_solver_speed_cap(max_linear);
    }

    /// Relève le plafond interne du solveur de `rapier` à `max_linear` m/s s'il est plus bas (ADR-211 D6, CAP-107), dès
    /// qu'une borne le dépasse ; [`refresh_solver_speed_cap`](Self::refresh_solver_speed_cap) le remet au juste avant
    /// chaque pas.
    pub(crate) fn raise_solver_speed_cap(&mut self, max_linear: f32) {
        let params = &mut self.inner.integration_parameters;
        if max_linear.is_finite() && max_linear > params.normalized_max_linear_velocity {
            params.normalized_max_linear_velocity = max_linear;
        }
    }

    /// Le plafond interne du solveur de `rapier` (ADR-211 D6, CAP-107) : la plus grande borne linéaire des corps
    /// présents, et au moins le défaut de `rapier` (400 m/s).
    ///
    /// `rapier` borne toute vitesse linéaire à la fin de chaque sous-pas de son solveur
    /// (`normalized_max_linear_velocity`) : sans ce relèvement, aucune borne au-delà de 400 m/s n'aurait d'effet. Il se
    /// recalcule avant chaque pas, si bien qu'il redescend quand l'engin rapide ralentit sa borne ou s'en va : le serveur
    /// et le monde prédit, qui ne portent pas les mêmes corps, simulent ainsi leurs corps communs de même. R-180,
    /// appliquée par AXION après chaque sous-pas, reste la borne de chaque corps ; un monde dont aucune borne ne dépasse
    /// 400 m/s garde le défaut de `rapier`, bit pour bit.
    fn refresh_solver_speed_cap(&mut self) {
        let present = self
            .velocity_limits
            .iter()
            .filter(|(id, _)| self.inner.bodies.get(id.handle()).is_some())
            .fold(RAPIER_MAX_LINEAR_VEL, |most, (_, &(linear, _))| {
                most.max(linear)
            });
        self.inner
            .integration_parameters
            .normalized_max_linear_velocity = present;
    }

    /// Fixe la borne linéaire de chaque corps d'une assembly (ADR-211 D6, `SET_SPEED_LIMIT`, CAP-107), en m/s ; leur
    /// borne angulaire (R-180) est gardée, et rien ne se réveille. La borne suit un corps qui change de grappe
    /// (`world/transfer.rs`).
    ///
    /// Rend faux, sans rien changer, pour une valeur non finie, nulle ou négative, ou une assembly sans corps ici.
    pub fn set_assembly_speed_limit(&mut self, assembly: Handle, max_linear: f32) -> bool {
        if !(max_linear.is_finite() && max_linear > 0.0) {
            return false;
        }
        let Some(members) = self.members.get(&handle_key(assembly)) else {
            return false;
        };
        for &id in members {
            let angular = self
                .velocity_limits
                .get(&id)
                .map_or(DEFAULT_MAX_ANGULAR_VEL, |&(_, angular)| angular);
            self.velocity_limits.insert(id, (max_linear, angular));
        }
        self.raise_solver_speed_cap(max_linear);
        true
    }

    /// Impose la vitesse d'une assembly (ADR-211 D10, `SET_ASSEMBLY_VELOCITY`, CAP-114), en repère monde : `linear` est
    /// celle du corps racine (le premier de l'assembly), `angular` la rotation de l'ensemble ; ce qui vaut `None` garde la
    /// valeur du corps racine. Chaque corps dynamique reçoit le mouvement rigide qui en découle, `v + ω × r` (`r` de
    /// centre de masse à centre de masse), borné par ses limites (R-180), et se réveille. Un corps figé ou cinématique
    /// n'est pas touché.
    ///
    /// Rend faux, sans rien changer, pour une valeur non finie ou une assembly sans corps ici.
    pub fn set_assembly_velocity(
        &mut self,
        assembly: Handle,
        linear: Option<Vec3>,
        angular: Option<Vec3>,
    ) -> bool {
        if linear.is_some_and(|v| !v.is_finite()) || angular.is_some_and(|w| !w.is_finite()) {
            return false;
        }
        let Some(members) = self.members.get(&handle_key(assembly)).cloned() else {
            return false;
        };
        let Some(root) = members
            .first()
            .and_then(|root| self.inner.bodies.get(root.handle()))
        else {
            return false;
        };
        let centre = root.mass_properties().world_com;
        let linear = linear.unwrap_or_else(|| root.linvel());
        let angular = angular.unwrap_or_else(|| root.angvel());
        for id in members {
            let (max_linear, max_angular) = self.velocity_limits(id);
            if self.forced_sleep.contains_key(&id) && !self.is_safe_held(id) {
                self.end_forced_sleep(id);
            }
            let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
                continue;
            };
            if !body.is_dynamic() {
                continue;
            }
            let mut v = linear + angular.cross(body.mass_properties().world_com - centre);
            if v.length() > max_linear {
                v *= max_linear / v.length();
            }
            let mut w = angular;
            if w.length() > max_angular {
                w *= max_angular / w.length();
            }
            body.set_linvel(v, true);
            body.set_angvel(w, true);
        }
        true
    }

    /// Les bornes de vitesse d'un corps (R-180), linéaire en m/s et angulaire en rad/s : celles de sa description, de
    /// `SET_SPEED_LIMIT`, ou les défauts.
    #[must_use]
    pub fn velocity_limits(&self, id: BodyId) -> (f32, f32) {
        self.velocity_limits
            .get(&id)
            .copied()
            .unwrap_or((DEFAULT_MAX_LINEAR_VEL, DEFAULT_MAX_ANGULAR_VEL))
    }

    /// Nombre cumulé de clamps journalisés (R-180), après le débit d'au plus un
    /// par corps et par minute. Destiné à la métrique de la frontière (C-15).
    #[must_use]
    pub fn clamp_journal_count(&self) -> u64 {
        self.clamp_journal_count
    }

    /// Nombre cumulé d'états non finis ou hors du monde restaurés (R-181,
    /// `E-2030`). Jamais de restauration silencieuse : ce compteur en fait foi.
    #[must_use]
    pub fn invalid_state_count(&self) -> u64 {
        self.invalid_state_count
    }

    /// Nombre cumulé d'emprises incalculables, rapportées comme la boîte nulle
    /// (ADR-120). Jamais de valeur inventée en silence : ce compteur en fait foi.
    #[must_use]
    pub fn bounds_unavailable_count(&self) -> u64 {
        self.bounds_unavailable.load(Ordering::Relaxed)
    }

    /// Tous les compteurs cumulés du monde, d'un coup.
    #[must_use]
    pub fn counters(&self) -> WorldCounters {
        WorldCounters {
            dropped_events: self.dropped_events,
            aggregated_events: self.aggregated_events,
            clamp_journal: self.clamp_journal_count,
            invalid_states: self.invalid_state_count,
            bounds_unavailable: self.bounds_unavailable_count(),
        }
    }

    /// Produit l'état des corps mobiles identifiés (DM-08) — vue des seuls
    /// états de [`body_reports`](Self::body_reports).
    #[must_use]
    pub fn body_states(&self, origin: &FloatingOrigin) -> Vec<BodyState> {
        self.body_reports(origin).states
    }

    /// Produit l'état et l'emprise des corps mobiles identifiés (DM-08,
    /// ADR-120), pour le cycle de simulation (IF-03).
    ///
    /// Un seul rapport par corps portant une identité ; un corps sans identité n'est
    /// pas routable vers Java. Un corps **statique** est rapporté comme les autres
    /// (ADR-216, précision du 2026-12-23) : il ne bouge pas, mais son emprise est celle
    /// de l'entité, sans laquelle rien ne se pose sur lui hors de son bloc central ; il
    /// porte SLEEPING quand tous les autres corps de son assembly dorment, donc toujours
    /// quand il est seul. La position monde (`f64`) est recomposée depuis la
    /// simulation `f32` par l'origine flottante de la dimension (R-462). L'ordre
    /// suit l'itération déterministe de `rapier` (R-1020).
    ///
    /// États et emprises sortent de **ce même parcours** : `bounds[i]` est
    /// l'emprise du corps de `states[i]`, par construction.
    ///
    /// Flags peuplés : SLEEPING, TOUCHING_GROUND (un contact actif avec une collision du monde au dernier sous-pas,
    /// ADR-204 D5), IN_FLUID, CLAMPED (garde-fou R-180 du tick) et SUSPENDED. DEFORMED et DAMAGED sont ceux de l'assembly
    /// entière : la session les ajoute, elle seule tient les champs (A415). La
    /// part immergée de chaque corps va à `environments`, au même rang ; elle n'est pas nulle si et seulement si
    /// IN_FLUID est posé : un seul échantillonnage donne les deux.
    #[must_use]
    pub fn body_reports(&self, origin: &FloatingOrigin) -> BodyReports {
        let mut reports = BodyReports::default();
        let grounded = self.bodies_touching_world();
        let fluid = self.fluid.is_some() || !self.fluid_volumes.is_empty();
        for (handle, body) in self.inner.bodies.iter() {
            let id = BodyId::from_handle(handle);
            let identity = match self.identity.get(&id) {
                Some(identity) if !identity.assembly.is_absent() => identity,
                _ => continue,
            };
            // Un corps statique dort quand les autres corps de son assembly dorment tous
            // (ADR-151 D8) ; seul, toujours.
            let fixed = !body.is_dynamic_or_kinematic();
            let pose = body.position();
            let world = origin.to_world(pose.translation);

            // Drapeaux de garde-fou du tick (CLAMPED), posés pendant `advance`.
            let mut flags = self.guard_flags.get(&id).copied().unwrap_or(0);
            let sleeping = if fixed {
                self.assembly_bodies(identity.assembly)
                    .iter()
                    .all(|member| {
                        self.is_safe_held(*member)
                            || self.inner.bodies.get(member.handle()).is_none_or(|other| {
                                !other.is_dynamic_or_kinematic() || other.is_sleeping()
                            })
                    })
            } else {
                body.is_sleeping() || self.is_safe_held(id)
            };
            if sleeping {
                flags |= body_state_flags::SLEEPING;
            }
            // ADR-153 D4 : endormi par la gestion d'activité, ses vitesses gelées l'attendent ;
            // celles de l'état sont nulles, comme celles de tout corps endormi.
            if self.forced_sleep.contains_key(&id) {
                flags |= body_state_flags::SUSPENDED;
            }
            let immersion = if fluid {
                self.body_immersion(handle)
            } else {
                0.0
            };
            if immersion > 0.0 {
                flags |= body_state_flags::IN_FLUID;
            }
            if grounded.contains(&handle) {
                flags |= body_state_flags::TOUCHING_GROUND;
            }
            reports
                .environments
                .push(ax_model::dm::physics::BodyEnvironment {
                    immersion,
                    distance_scale: self.assembly_distance_scale(identity.assembly),
                });

            reports.states.push(BodyState {
                handle: identity.assembly,
                position: world.to_array(),
                rotation: pose.rotation.to_array(),
                lin_vel: body.linvel().to_array(),
                ang_vel: body.angvel().to_array(),
                flags,
                node: identity.node,
            });
            reports
                .bounds
                .push(self.body_bounds(body).unwrap_or_else(|| {
                    self.bounds_unavailable.fetch_add(1, Ordering::Relaxed);
                    BodyBounds::EMPTY
                }));
        }
        reports.joints = self.joint_states();
        reports.attachments = self.attachment_reports();
        reports.couplings = self.coupling_states();
        reports.wheels = self.wheel_reports();
        reports.vehicles = self.vehicle_reports();
        reports.thrusters = self.thruster_reports();
        reports.bogies = self.bogie_reports();
        reports.legs = self.leg_reports();
        reports.surfaces = self.surface_reports();
        reports.envelopes = self.envelope_reports();
        reports.tracks = self.track_reports();
        reports.thermals = self.thermal_reports();
        reports.wakes = self.wake_reports();
        reports.walkers = self.walker_states();
        reports
    }

    /// Emprise d'un corps (ADR-120) : union des emprises de ses colliders,
    /// alignée sur les axes du monde, **relative à sa translation**.
    ///
    /// Calculée depuis la **pose courante du corps** — celle que rapporte
    /// [`body_reports`](Self::body_reports) — composée avec la pose locale de
    /// chaque collider, jamais depuis la position de collider en cache : une
    /// restauration R-181 (`set_position`) ne resynchronise les colliders qu'au
    /// pas suivant, et l'emprise contredirait alors la pose rapportée.
    ///
    /// Le calcul se fait sous la seule **rotation** du corps : l'emprise d'une
    /// forme translatée n'est que l'emprise translatée, si bien que le résultat
    /// sort directement relatif à l'origine du corps — sans soustraction de deux
    /// grandeurs voisines, ni dépendance à l'origine flottante.
    ///
    /// `None` si l'emprise est incalculable : aucun collider, collider sans
    /// parent, valeur non finie.
    fn body_bounds(&self, body: &RigidBody) -> Option<BodyBounds> {
        let orientation = RapierPose::from_parts(Vec3::ZERO, body.position().rotation);
        let mut union: Option<(Vec3, Vec3)> = None;
        for handle in body.colliders() {
            let collider = self.inner.colliders.get(*handle)?;
            let local = collider.position_wrt_parent()?;
            let aabb = collider.shape().compute_aabb(&(orientation * local));
            union = Some(match union {
                None => (aabb.mins, aabb.maxs),
                Some((min, max)) => (min.min(aabb.mins), max.max(aabb.maxs)),
            });
        }
        let (min, max) = union?;
        if !(min.is_finite() && max.is_finite()) {
            return None;
        }
        Some(BodyBounds {
            min: min.to_array(),
            max: max.to_array(),
        })
    }

    /// Arêtes des colliders de chaque corps d'assembly, en repère du corps : les
    /// plages de l'overlay `colliders` (C-67, ADR-121), une par corps.
    #[must_use]
    pub fn collider_outlines(&self, origin: &FloatingOrigin) -> Vec<DebugDraft> {
        // Le repère du corps ne dépend pas de la caméra.
        self.debug_drafts(origin, DVec3::ZERO, overlay::COLLIDERS)
    }

    /// Plages des overlays de `mask` pour les corps d'assembly de ce monde (C-67,
    /// amendement A1 d'ADR-121) : `colliders`, `aabb`, `bodies` et `center_of_mass`
    /// par corps, `contacts` et `normals` par assembly. Les tuiles du monde viennent
    /// de [`Self::tile_draft`], que le pilote appelle pour chacune.
    ///
    /// Lecture seule. Corps retenus : ceux qui portent une identité d'assembly,
    /// **statiques compris** — les tuiles n'en ont pas. Ordre de `rapier` (R-1020).
    /// En repère du corps, la forme courante de chaque collider à sa pose relative,
    /// ses axes, son centre de masse. En repère d'origine, la position monde (`f64`,
    /// par l'origine flottante) moins `camera`. L'ancre est la position monde du
    /// corps.
    #[must_use]
    pub fn debug_drafts(
        &self,
        origin: &FloatingOrigin,
        camera: DVec3,
        mask: u64,
    ) -> Vec<DebugDraft> {
        let relative = |local: Vec3| (origin.to_world(local) - camera).as_vec3().to_array();
        let mut drafts = Vec::new();
        for (handle, body) in self.inner.bodies.iter() {
            let Some(assembly) = self.assembly_of(handle) else {
                continue;
            };
            let flags = body_debug_flags(body);
            let anchor = origin.to_world(body.position().translation);
            let draft = |bit: u64, frame: u32, segments: Vec<DebugSegment>| DebugDraft {
                handle: assembly,
                overlay: overlay::rank(bit),
                frame,
                flags,
                anchor,
                segments,
            };
            if mask & overlay::COLLIDERS != 0 {
                let mut segments = Vec::new();
                for collider_handle in body.colliders() {
                    let Some(collider) = self.inner.colliders.get(*collider_handle) else {
                        continue;
                    };
                    // Un collider rattaché à un corps a toujours sa pose relative ;
                    // sans elle, il n'est pas de ce corps.
                    let Some(local) = collider.position_wrt_parent() else {
                        continue;
                    };
                    append_outline(collider.shape(), local, &mut segments);
                }
                drafts.push(draft(overlay::COLLIDERS, debug_frame::BODY, segments));
            }
            if mask & overlay::AABB != 0 {
                let mut segments = Vec::new();
                for collider_handle in body.colliders() {
                    if let Some(collider) = self.inner.colliders.get(*collider_handle) {
                        let aabb = collider.compute_aabb();
                        box_edges(aabb.mins, aabb.maxs, relative, &mut segments);
                    }
                }
                drafts.push(draft(overlay::AABB, debug_frame::ORIGIN, segments));
            }
            if mask & overlay::BODIES != 0 {
                let segments = [Vec3::X, Vec3::Y, Vec3::Z]
                    .map(|axis| DebugSegment {
                        a: [0.0; 3],
                        b: (axis * AXIS_LENGTH).to_array(),
                    })
                    .to_vec();
                drafts.push(draft(overlay::BODIES, debug_frame::BODY, segments));
            }
            if mask & overlay::CENTER_OF_MASS != 0 {
                let mut segments = Vec::new();
                let center = body.mass_properties().local_mprops.local_com;
                cross(center, MASS_CROSS, |p: Vec3| p.to_array(), &mut segments);
                drafts.push(draft(overlay::CENTER_OF_MASS, debug_frame::BODY, segments));
            }
        }
        if mask & (overlay::CONTACTS | overlay::NORMALS) != 0 {
            drafts.extend(self.contact_drafts(origin, camera, mask));
        }
        if mask & (overlay::JOINTS | overlay::LIMITS) != 0 {
            drafts.extend(self.joint_drafts(origin, camera, mask));
        }
        if mask & (overlay::RAYCASTS | overlay::WHEELS | overlay::SUSPENSION) != 0 {
            self.vehicle_drafts(origin, camera, mask, &mut drafts);
        }
        drafts
    }

    /// Plages `contacts` et `normals` (amendement A1 d'ADR-121) : les points de contact
    /// actifs du dernier pas — pénétrants, ou ayant porté une impulsion —, lus dans la
    /// phase étroite où ils persistent, en repère d'origine. Chaque paire va à
    /// l'assembly de son premier collider qui en porte une ; une paire sans assembly,
    /// entre deux tuiles, n'est pas tracée. Une croix par point ; une normale par
    /// point, celle de sa variété, du premier collider vers le second. Une plage par
    /// assembly et par overlay, dans l'ordre des clés de handle.
    fn contact_drafts(&self, origin: &FloatingOrigin, camera: DVec3, mask: u64) -> Vec<DebugDraft> {
        let relative = |local: Vec3| (origin.to_world(local) - camera).as_vec3().to_array();
        // Clé du handle → (assembly, ancre, drapeaux, croix, normales) ; ordonnée (R-1020).
        type Owner = (Handle, DVec3, u32, Vec<DebugSegment>, Vec<DebugSegment>);
        let mut owners: BTreeMap<u64, Owner> = BTreeMap::new();
        for pair in self.inner.contact_pairs() {
            if !pair.has_any_active_contact() {
                continue;
            }
            let owner = [pair.collider1, pair.collider2].into_iter().find_map(|c| {
                let parent = self.inner.colliders.get(c)?.parent()?;
                Some((self.assembly_of(parent)?, parent))
            });
            let Some((assembly, parent)) = owner else {
                continue;
            };
            let (Some(first), Some(body)) = (
                self.inner.colliders.get(pair.collider1),
                self.inner.bodies.get(parent),
            ) else {
                continue;
            };
            let entry = owners.entry(handle_key(assembly)).or_insert_with(|| {
                (
                    assembly,
                    origin.to_world(body.position().translation),
                    body_debug_flags(body),
                    Vec::new(),
                    Vec::new(),
                )
            });
            for manifold in pair.solver_manifolds() {
                let normal = manifold.data.normal;
                for contact in &manifold.points {
                    if contact.dist > 0.0 && contact.data.impulse <= 0.0 {
                        continue;
                    }
                    let point = contact_point(first, manifold, contact);
                    cross(point, CONTACT_CROSS, relative, &mut entry.3);
                    entry.4.push(DebugSegment {
                        a: relative(point),
                        b: relative(point + normal * NORMAL_LENGTH),
                    });
                }
            }
        }
        let mut drafts = Vec::new();
        for (assembly, anchor, flags, crosses, normals) in owners.into_values() {
            for (bit, segments) in [(overlay::CONTACTS, crosses), (overlay::NORMALS, normals)] {
                if mask & bit != 0 {
                    drafts.push(DebugDraft {
                        handle: assembly,
                        overlay: overlay::rank(bit),
                        frame: debug_frame::ORIGIN,
                        flags,
                        anchor,
                        segments,
                    });
                }
            }
        }
        drafts
    }

    /// Plage `world_tiles` d'une tuile du monde (C-38, amendement A1 d'ADR-121) : les
    /// arêtes de ses colliders, en repère d'origine, ancrée au centre de leur boîte
    /// englobante. `None` si le corps n'existe pas ou n'a rien à tracer. Lecture seule.
    #[must_use]
    pub fn tile_draft(
        &self,
        id: BodyId,
        origin: &FloatingOrigin,
        camera: DVec3,
    ) -> Option<DebugDraft> {
        let body = self.inner.bodies.get(id.handle())?;
        let mut local = Vec::new();
        let mut bounds: Option<(Vec3, Vec3)> = None;
        for collider_handle in body.colliders() {
            let Some(collider) = self.inner.colliders.get(*collider_handle) else {
                continue;
            };
            // La pose du collider dans le monde flottant : la tuile est un corps fixe.
            append_outline(collider.shape(), collider.position(), &mut local);
            let aabb = collider.compute_aabb();
            bounds = Some(match bounds {
                None => (aabb.mins, aabb.maxs),
                Some((min, max)) => (min.min(aabb.mins), max.max(aabb.maxs)),
            });
        }
        let (min, max) = bounds?;
        if local.is_empty() {
            return None;
        }
        let relative = |p: [f32; 3]| {
            (origin.to_world(Vec3::from_array(p)) - camera)
                .as_vec3()
                .to_array()
        };
        let segments = local
            .into_iter()
            .map(|segment| DebugSegment {
                a: relative(segment.a),
                b: relative(segment.b),
            })
            .collect();
        Some(DebugDraft {
            handle: Handle::ABSENT,
            overlay: overlay::rank(overlay::WORLD_TILES),
            frame: debug_frame::ORIGIN,
            flags: 0,
            anchor: origin.to_world((min + max) * 0.5),
            segments,
        })
    }

    /// L'assembly que porte un corps, ou `None` s'il n'en porte pas (tuile, proxy).
    fn assembly_of(&self, handle: RigidBodyHandle) -> Option<Handle> {
        self.identity
            .get(&BodyId::from_handle(handle))
            .map(|identity| identity.assembly)
            .filter(|assembly| !assembly.is_absent())
    }

    /// La part immergée d'un corps, de 0 à 1 : celle du volume de ses cellules que couvre un volume localisé ou la
    /// surface plate de la dimension (§10.6, R-642, ADR-213 D1), par la fonction même qui pose sa poussée. 0 hors de tout
    /// fluide.
    fn body_immersion(&self, handle: RigidBodyHandle) -> f32 {
        let Some(body) = self.inner.bodies.get(handle) else {
            return 0.0;
        };
        let solids = self.query_pipeline(RapierQueryFilter::only_fixed().exclude_sensors());
        immersion::sample_immersion(
            body,
            body.position(),
            self.body_water
                .get(&BodyId::from_handle(handle))
                .map_or(&[][..], |water| &water.floats),
            &self.inner.colliders,
            &self.fluid_volumes,
            &self.fluid,
            self.origin.origin().y,
            // La part que l'on rapporte est la part géométrique : la surface tenue à l'épaisseur que le pas résout est un
            // modèle de la poussée (A245), non une mesure du corps.
            0.0,
            |p| solids.intersect_point(p).next().is_some(),
        )
        .map_or(0.0, |immersion| immersion.fraction)
    }

    /// Les corps qui touchent une collision du monde au dernier sous-pas (ADR-204 D5, DM-08 `TOUCHING_GROUND`) : un
    /// contact actif — pénétrant, ou qui a porté une impulsion — avec un collider membre du groupe `world` que ne porte
    /// aucun corps d'assembly (une tuile, le terrain).
    fn bodies_touching_world(&self) -> HashSet<RigidBodyHandle> {
        let world_bit = 1u32 << ReservedGroup::World.bit();
        let is_world = |collider: ColliderHandle| {
            self.inner.colliders.get(collider).is_some_and(|c| {
                c.collision_groups().memberships.bits() & world_bit != 0
                    && c.parent()
                        .is_none_or(|parent| self.assembly_of(parent).is_none())
            })
        };
        let parent = |collider: ColliderHandle| {
            self.inner
                .colliders
                .get(collider)
                .and_then(Collider::parent)
        };
        let mut grounded = HashSet::new();
        for pair in self.inner.contact_pairs() {
            if !pair.has_any_active_contact() {
                continue;
            }
            for (this, other) in [
                (pair.collider1, pair.collider2),
                (pair.collider2, pair.collider1),
            ] {
                if is_world(other) && !is_world(this) {
                    if let Some(body) = parent(this) {
                        grounded.insert(body);
                    }
                }
            }
        }
        grounded
    }

    /// Multiplie la gravité ressentie par un corps (§10.6, `gravity_scale`).
    ///
    /// Sans effet si le corps n'existe pas. `0` fait flotter le corps, `2` le
    /// rend deux fois plus lourd.
    pub fn set_gravity_scale(&mut self, id: BodyId, scale: f32) {
        if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
            body.set_gravity_scale(scale, true);
        }
    }

    /// Applique sa description DM-08 à un corps dynamique tout juste créé
    /// (ADR-130) : masse, centre de masse et inertie déclarés, amortissements,
    /// CCD, sommeil, échelle de gravité, plafonds de vitesse (R-180).
    ///
    /// **R-622** : déclarés, masse, centre et inertie remplacent ceux que les
    /// densités des colliders donnent — les colliders cessent alors de compter
    /// (densité nulle), et le corps porte les propriétés déclarées. Ce qui n'est
    /// pas déclaré vient des densités : une masse seule met à l'échelle
    /// l'inertie calculée, sans changer sa répartition ; un centre seul la
    /// déplace par le théorème de Huygens.
    ///
    /// Sans effet si le corps n'existe pas ou n'est pas dynamique : un corps
    /// statique ou cinématique n'a ni masse ni vitesse propres pour le solveur.
    /// La description doit être valide ([`BodyDesc::validate`]).
    pub fn apply_body_desc(&mut self, id: BodyId, desc: &BodyDesc) {
        let handle = id.handle();
        let colliders = match self.inner.bodies.get(handle) {
            Some(body) if body.is_dynamic() => body.colliders().to_vec(),
            _ => return,
        };
        if desc.ccd == 1 {
            self.ccd_declared.insert(id);
        } else {
            self.ccd_declared.remove(&id);
        }
        let declared = desc.declared_mass().is_some()
            || desc.declared_center_of_mass().is_some()
            || desc.declared_inertia().is_some();
        if declared {
            let computed = self.inner.bodies[handle].mass_properties().local_mprops;
            let computed_mass = computed.mass();
            let mass = desc.declared_mass().unwrap_or(computed_mass);
            let center = desc
                .declared_center_of_mass()
                .map_or(computed.local_com, Vec3::from_array);
            let properties = match desc.declared_inertia() {
                Some(inertia) => MassProperties::new(center, mass, Vec3::from_array(inertia)),
                None => {
                    // Même répartition, à la masse retenue, autour du centre retenu.
                    let scale = if computed_mass > 0.0 {
                        mass / computed_mass
                    } else {
                        0.0
                    };
                    let offset = center - computed.local_com;
                    let shifted = computed.reconstruct_inertia_matrix() * scale
                        + (Mat3::IDENTITY * offset.length_squared()
                            - Mat3::from_cols(
                                offset * offset.x,
                                offset * offset.y,
                                offset * offset.z,
                            ))
                            * mass;
                    MassProperties::with_inertia_matrix(center, mass, shifted)
                }
            };
            for collider in &colliders {
                if let Some(collider) = self.inner.colliders.get_mut(*collider) {
                    collider.set_density(0.0);
                }
            }
            let body = &mut self.inner.bodies[handle];
            body.set_additional_mass_properties(properties, true);
            body.recompute_mass_properties_from_colliders(&self.inner.colliders);
        }
        let body = &mut self.inner.bodies[handle];
        body.set_linear_damping(desc.linear_damping);
        body.set_angular_damping(desc.angular_damping);
        body.enable_ccd(desc.ccd == 1);
        body.set_gravity_scale(desc.gravity_scale, true);
        if desc.can_sleep == 0 {
            // Comme `RigidBodyBuilder::can_sleep(false)` de rapier : jamais endormi de
            // lui-même ; le sommeil forcé de R-612 reste celui du monde.
            let activation = body.activation_mut();
            activation.normalized_linear_threshold = -1.0;
            activation.angular_threshold = -1.0;
        }
        self.set_velocity_limits(id, desc.max_linear_vel, desc.max_angular_vel);
    }

    /// Déclare la traînée d'un corps (§10.6) par son coefficient et son aire de
    /// référence. La force vaut `−0.5·ρ·Cd·A·|v|·v`, relative au vent.
    ///
    /// Sans effet si le corps n'existe pas. Un produit `Cd·A` nul retire la
    /// traînée.
    pub fn set_drag(&mut self, id: BodyId, drag_coefficient: f32, area: f32) {
        if self.inner.bodies.get(id.handle()).is_none() {
            return;
        }
        self.aero.entry(id).or_default().drag_cd_a = drag_coefficient * area;
    }

    /// Déclare les surfaces portantes d'un corps (§10.6, R-1000).
    ///
    /// Sans effet si le corps n'existe pas. Remplace les surfaces déclarées ; une
    /// liste vide retire la portance. C'est le seul mécanisme du « vol » : il n'y
    /// a ni système avion ni système bateau, seulement des surfaces.
    pub fn set_lift_surfaces(&mut self, id: BodyId, surfaces: Vec<LiftSurface>) {
        if self.inner.bodies.get(id.handle()).is_none() {
            return;
        }
        self.aero.entry(id).or_default().lift_surfaces = surfaces;
    }

    /// Déclare les enveloppes plus légères que l'air d'un corps (ADR-214 D7) ; sans effet si le corps n'existe pas.
    /// Remplace celles déclarées ; une liste vide les retire.
    pub(crate) fn set_body_envelopes(&mut self, id: BodyId, envelopes: Vec<Envelope>) {
        if self.inner.bodies.get(id.handle()).is_none() {
            return;
        }
        self.aero.entry(id).or_default().envelopes = envelopes;
    }

    /// Relève les corps sujets à la gestion d'activité (R-612, R-613, ADR-123 §3) : les
    /// corps dynamiques éveillés, et ceux qu'elle a endormis — chacun avec sa distance au
    /// plus proche des `observers` et son rang de création. Un corps endormi
    /// naturellement n'y figure pas : il ne compte pas parmi les actifs, et rien ne le
    /// réveille.
    ///
    /// Le relevé suit l'ordre d'itération de `rapier` (R-1020). Un client ne relève rien :
    /// la gestion d'activité est autoritaire (R-662).
    pub(crate) fn survey_activity(
        &mut self,
        dimension: u64,
        observers: &Observers,
        out: &mut Vec<Candidate>,
    ) {
        if self.mode == SimMode::Client {
            return;
        }
        // Une assembly se relève par son corps racine, avec tous ses corps (ADR-151 D2) — fût-il
        // fixe : une porte sur son montant s'endort et se réveille par son battant (ADR-153 D4).
        let roots: Vec<BodyId> = self
            .inner
            .bodies
            .iter()
            .map(|(handle, _)| BodyId::from_handle(handle))
            .filter(|id| !self.is_secondary(*id))
            .filter(|id| {
                self.assembly_members(*id).iter().any(|member| {
                    self.inner
                        .bodies
                        .get(member.handle())
                        .is_some_and(RigidBody::is_dynamic)
                })
            })
            .collect();
        // Un ensemble se relève une fois, par la première de ses racines dans l'ordre du monde
        // (ADR-171 D7) : ses autres assemblies le suivent.
        let mut covered = std::collections::BTreeSet::new();
        for id in roots {
            if let Some(identity) = self.identity.get(&id) {
                let ensemble = self.ensemble_assemblies(identity.assembly);
                if ensemble.len() > 1
                    && !ensemble
                        .iter()
                        .all(|handle| covered.insert(crate::sim::handle_key(*handle)))
                {
                    continue;
                }
            }
            let members = self.activity_members(id);
            // À portée dès que l'un de ses corps l'est (R-612) : une assembly étirée ne
            // s'endort pas sous les yeux d'un joueur parce que sa racine est loin.
            let distance = members
                .iter()
                .filter_map(|member| self.inner.bodies.get(member.handle()))
                .filter_map(|body| observers.nearest(body.translation()))
                .reduce(f32::min);
            let awake = members.iter().any(|member| {
                self.inner
                    .bodies
                    .get(member.handle())
                    .is_some_and(|body| body.is_dynamic() && !body.is_sleeping())
            });
            if awake {
                // Réveillée hors d'un pas (une impulsion venue de Java) : la vitesse retenue
                // ne vaut plus pour ses corps éveillés ; ceux que la gestion tenait encore
                // endormis repartent avec elle — l'assembly ne se coupe pas en deux.
                for member in &members {
                    let sleeping = self
                        .inner
                        .bodies
                        .get(member.handle())
                        .is_some_and(RigidBody::is_sleeping);
                    if sleeping {
                        self.wake_forced(*member);
                    } else {
                        self.forced_sleep.remove(member);
                    }
                }
            } else if !members
                .iter()
                .any(|member| self.forced_sleep.contains_key(member))
            {
                continue;
            }
            out.push(Candidate {
                dimension,
                body: id,
                bodies: members.len(),
                distance,
                birth: self.births.get(&id).copied().unwrap_or_default(),
                awake,
            });
        }
    }

    /// Endort un corps au nom de la gestion d'activité (R-612, R-613) et retient sa
    /// vitesse. **Endort, jamais ne supprime.** `budget` dit que seule la dégradation
    /// l'endort (FM-21) : un `CLAMPED` de code 2 le signale (ADR-123 §11).
    ///
    /// Sans effet sur un corps absent, non dynamique ou déjà endormi. L'assembly du corps
    /// s'endort entière (ADR-151 D2) ; le `CLAMPED` part une fois, pour ce corps.
    pub(crate) fn force_sleep(&mut self, id: BodyId, budget: bool) {
        let mut slept = false;
        for member in self.activity_members(id) {
            let Some(body) = self.inner.bodies.get_mut(member.handle()) else {
                continue;
            };
            if !body.is_dynamic() || body.is_sleeping() {
                continue;
            }
            let frozen = ForcedSleep {
                linvel: body.linvel(),
                angvel: body.angvel(),
                degraded: budget,
            };
            body.sleep();
            self.forced_sleep.insert(member, frozen);
            slept = true;
        }
        if slept && budget {
            self.push_single_body_event(id, event_kind::CLAMPED, event_data::CLAMPED_BUDGET);
        }
    }

    /// Réveille un corps endormi par la gestion d'activité et lui rend la vitesse qu'il
    /// avait : sa simulation reprend où elle s'était suspendue (R-1890). Toute son
    /// assembly se réveille avec lui (ADR-151 D2).
    ///
    /// Sans effet sur un corps que la gestion n'a pas endormi.
    pub(crate) fn end_forced_sleep(&mut self, id: BodyId) {
        for member in self.activity_members(id) {
            self.wake_forced(member);
        }
    }

    /// Rend à un corps tout juste créé la pose et les vitesses que sa sauvegarde a gardées
    /// (ADR-153 D3), avant tout pas ; sa dernière pose valide (R-181) devient celle-ci. Sans
    /// effet si le corps n'existe pas.
    pub fn restore_saved_body(
        &mut self,
        id: BodyId,
        position: Vec3,
        rotation: Quat,
        linvel: Vec3,
        angvel: Vec3,
    ) {
        let Some(body) = self.inner.bodies.get_mut(id.handle()) else {
            return;
        };
        body.set_position(RapierPose::from_parts(position, rotation), false);
        body.set_linvel(linvel, false);
        body.set_angvel(angvel, false);
        if state_is_valid(position, rotation, linvel, angvel) {
            self.last_valid.insert(
                id,
                ValidPose {
                    translation: position,
                    rotation,
                },
            );
        }
    }

    /// Endort l'assembly d'un corps tout juste créé comme la gestion d'activité l'endort (22.4,
    /// ADR-153 D4) : ses vitesses gelées, rendues quand cette gestion la réveille.
    pub fn suspend_assembly(&mut self, id: BodyId) {
        self.force_sleep(id, false);
    }

    /// Vrai pour un corps que la dégradation tient endormi (ADR-192, R-1890).
    pub(super) fn is_degraded_sleep(&self, id: BodyId) -> bool {
        self.forced_sleep
            .get(&id)
            .is_some_and(|sleep| sleep.degraded)
    }

    /// Réveille un seul corps endormi par la gestion d'activité, avec sa vitesse ; sans
    /// effet sur un autre.
    fn wake_forced(&mut self, id: BodyId) {
        let Some(frozen) = self.forced_sleep.remove(&id) else {
            return;
        };
        if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
            body.wake_up(true);
            body.set_linvel(frozen.linvel, false);
            body.set_angvel(frozen.angvel, false);
        }
    }

    /// Fait d'un corps un capteur, ou l'en retire (§10.4).
    ///
    /// Sans effet si le corps n'existe pas. Un capteur détecte les
    /// chevauchements — il émet SENSOR_ENTER/SENSOR_EXIT (§10.7) — mais ne
    /// résout aucun contact : rien ne rebondit dessus.
    pub fn set_sensor(&mut self, id: BodyId, is_sensor: bool) {
        let handles: Vec<_> = match self.inner.bodies.get(id.handle()) {
            Some(body) => body.colliders().to_vec(),
            None => return,
        };
        for handle in handles {
            if let Some(collider) = self.inner.colliders.get_mut(handle) {
                collider.set_sensor(is_sensor);
            }
        }
    }

    /// Retire un corps ; renvoie vrai s'il existait.
    pub fn remove_body(&mut self, id: BodyId) -> bool {
        self.forget_vehicle_body(id);
        self.forget_surface_body(id);
        self.aero.remove(&id);
        if let Some(identity) = self.identity.remove(&id) {
            self.forget_member(identity.assembly, id);
            // ADR-174 D5 : la sortie d'un capteur, émise au pas qui suit le retrait, dit encore qui en sort.
            if let Some(body) = self.inner.bodies.get(id.handle()) {
                for collider in body.colliders() {
                    self.departed_colliders.insert(*collider, identity);
                }
            }
        }
        self.sleep_state.remove(&id);
        self.velocity_limits.remove(&id);
        self.last_valid.remove(&id);
        self.guard_flags.remove(&id);
        self.clamp_journal_at.remove(&id);
        self.forced_sleep.remove(&id);
        self.forget_safe(id);
        for held in self.frozen.values_mut() {
            held.retain(|member| *member != id);
        }
        let members = &self.members;
        self.frozen.retain(|key, _| members.contains_key(key));
        self.frozen_targets.retain(|key, targets| {
            targets.retain(|target| target.body != id);
            members.contains_key(key)
        });
        self.births.remove(&id);
        self.ccd_threshold.remove(&id);
        self.ccd_declared.remove(&id);
        self.mass_origins.remove(&id);
        self.mass_factors.remove(&id);
        self.body_loads.remove(&id);
        self.body_water.remove(&id);
        self.stack_watch.remove(&id);
        self.stack_damped.remove(&id);
        self.stack_commanded.remove(&id);
        self.damping_backup.remove(&id);
        if let Some(body) = self.inner.bodies.get(id.handle()) {
            let colliders = body.colliders().to_vec();
            for collider in &colliders {
                self.collider_materials.remove(collider);
                self.cell_materials.remove(collider);
                self.refit_masses.remove(collider);
                self.world_solids.remove_collider(*collider);
            }
            self.forget_impact_body(&colliders);
        }
        self.inner.remove_body(id.handle()).is_some()
    }

    /// Nombre de corps dans le monde.
    #[must_use]
    pub fn body_count(&self) -> usize {
        self.inner.bodies.len()
    }

    /// Nombre de colliders dans le monde : les feuilles de l'arbre de la phase large.
    #[must_use]
    pub fn collider_count(&self) -> usize {
        self.inner.colliders.len()
    }

    /// Emprises monde de tous les colliders, dans l'ordre de rapier.
    #[cfg(test)]
    pub(crate) fn collider_aabbs(&self) -> Vec<(Vec3, Vec3)> {
        self.inner
            .colliders
            .iter()
            .map(|(_, collider)| {
                let aabb = collider.compute_aabb();
                (aabb.mins, aabb.maxs)
            })
            .collect()
    }

    /// Fixe le rôle de la simulation (C-40, R-662). En [`SimMode::Client`], `advance`
    /// n'exécute pas l'intégration autoritaire.
    pub fn set_mode(&mut self, mode: SimMode) {
        self.mode = mode;
    }

    /// Prend le compteur de naissances d'une dimension (R-613) : le plafond de corps actifs garde le plus jeune, et
    /// « plus jeune » vaut d'une grappe à l'autre. À faire avant que le monde ne reçoive un corps.
    pub(crate) fn share_birth_clock(&mut self, clock: &BirthClock) {
        self.birth_clock = clock.clone();
    }

    /// Rôle courant de la simulation (C-40).
    #[must_use]
    pub fn mode(&self) -> SimMode {
        self.mode
    }

    /// Durée cumulée d'une étape sur le dernier tick, en nanosecondes (C-40, R-661,
    /// observationnel).
    #[must_use]
    pub fn stage_duration(&self, stage: Stage) -> u64 {
        self.stage_log.duration(stage)
    }

    /// Étapes exécutées au dernier tick, dans leur ordre (C-40, T-390) : à chaque sous-pas,
    /// l'intégration puis les contacts ; rien en mode client (R-662).
    #[must_use]
    pub fn executed_stages(&self) -> &[Stage] {
        self.stage_log.executed()
    }

    // --- C-39 : requêtes spatiales (fiche 5.31) -----------------------------------------
    // Toutes en lecture seule (`&self`, R-650) ; elles lisent la géométrie de collision
    // laissée par le dernier `advance` (l'état du début du tick, R-651).

    /// Lance un rayon et rend le premier corps heurté (C-39, R-650).
    ///
    /// `direction` est normalisée ; `max_distance` borne la portée, en blocs. `None` si le
    /// rayon ne heurte rien, si la direction est nulle ou si `max_distance` est non fini/≤ 0.
    #[must_use]
    pub fn raycast(
        &self,
        origin: Vec3,
        direction: Vec3,
        max_distance: f32,
        filter: SpatialFilter,
    ) -> Option<RayHit> {
        let dir = direction.normalize_or_zero();
        if dir == Vec3::ZERO || !max_distance.is_finite() || max_distance <= 0.0 {
            return None;
        }
        let rfilter = to_rapier_filter(&filter);
        let pipeline = self.query_pipeline(rfilter);
        let ray = Ray::new(origin, dir);
        let (handle, hit) = pipeline.cast_ray_and_get_normal(&ray, max_distance, true)?;
        let body = self.body_of_collider(handle)?;
        Some(RayHit {
            body,
            distance: hit.time_of_impact,
            point: origin + dir * hit.time_of_impact,
            normal: hit.normal,
        })
    }

    /// Lance un rayon contre les seuls colliders solides des corps donnés, et rend l'impact le plus
    /// proche (ADR-158 D2) : le rang du corps dans `bodies` et celui du collider dans ce corps. Les
    /// autres corps du monde ne masquent rien : c'est l'assembly qu'on vise, pas ce qui la cache.
    /// À distance égale, le premier dans l'ordre des corps puis des colliders l'emporte.
    ///
    /// `direction` est normalisée. `None` si rien n'est touché, si l'origine ou la direction ne sont
    /// pas finies, si la direction est nulle, ou si `max_distance` est non fini ou ≤ 0.
    #[must_use]
    pub fn raycast_bodies(
        &self,
        bodies: &[BodyId],
        origin: Vec3,
        direction: Vec3,
        max_distance: f32,
    ) -> Option<AssemblyRayHit> {
        if !origin.is_finite() || !direction.is_finite() {
            return None;
        }
        let dir = direction.normalize_or_zero();
        if dir == Vec3::ZERO || !max_distance.is_finite() || max_distance <= 0.0 {
            return None;
        }
        let ray = Ray::new(origin, dir);
        let mut best: Option<AssemblyRayHit> = None;
        for (rank, id) in bodies.iter().enumerate() {
            let Some(body) = self.inner.bodies.get(id.handle()) else {
                continue;
            };
            for (index, handle) in body.colliders().iter().enumerate() {
                let Some(collider) = self.inner.colliders.get(*handle) else {
                    continue;
                };
                if collider.is_sensor() {
                    continue;
                }
                let limit = best.map_or(max_distance, |hit| hit.distance);
                let Some(hit) = collider.shape().cast_ray_and_get_normal(
                    collider.position(),
                    &ray,
                    limit,
                    true,
                ) else {
                    continue;
                };
                if best.is_none_or(|current| hit.time_of_impact < current.distance) {
                    best = Some(AssemblyRayHit {
                        body: rank,
                        collider: index,
                        distance: hit.time_of_impact,
                        point: origin + dir * hit.time_of_impact,
                        normal: hit.normal,
                    });
                }
            }
        }
        best
    }

    /// Dit si une boîte alignée sur les axes touche un collider solide d'une assembly (ADR-158 D5). Le
    /// terrain et les entités vanilla, qui sont aussi des corps du monde, ne comptent pas : Minecraft
    /// juge ceux-là. Faux si la boîte n'est pas une forme valide.
    #[must_use]
    pub fn box_touches_assembly(&self, center: Vec3, half_extents: [f32; 3]) -> bool {
        let Ok(shared) = shared_shape_of(&Shape::Cuboid { half_extents }) else {
            return false;
        };
        let filter = SpatialFilter::new();
        let rfilter = to_rapier_filter(&filter);
        let pipeline = self.query_pipeline(rfilter);
        let pose = RapierPose::from_parts(center, Quat::IDENTITY);
        let touched = pipeline
            .intersect_shape(pose, shared.as_ref())
            .any(|(_, collider)| {
                collider
                    .parent()
                    .is_some_and(|parent| self.assembly_of(parent).is_some())
            });
        touched
    }

    /// Balaye une forme le long de `direction` et rend le premier corps heurté (C-39).
    ///
    /// `max_distance` borne la distance parcourue, en blocs. `None` si aucun impact, si la
    /// direction est nulle, ou si la forme de requête est invalide.
    #[must_use]
    pub fn sweep(
        &self,
        shape: &Shape,
        position: Vec3,
        rotation: Quat,
        direction: Vec3,
        max_distance: f32,
        filter: SpatialFilter,
    ) -> Option<SweepHit> {
        let dir = direction.normalize_or_zero();
        if dir == Vec3::ZERO || !max_distance.is_finite() || max_distance <= 0.0 {
            return None;
        }
        let shared = shared_shape_of(shape).ok()?;
        let rfilter = to_rapier_filter(&filter);
        let pipeline = self.query_pipeline(rfilter);
        let pose = RapierPose::from_parts(position, rotation);
        let options = ShapeCastOptions::with_max_time_of_impact(max_distance);
        let (handle, hit) = pipeline.cast_shape(&pose, dir, shared.as_ref(), options)?;
        let body = self.body_of_collider(handle)?;
        Some(SweepHit {
            body,
            time_of_impact: hit.time_of_impact,
            point: hit.witness1,
            normal: hit.normal1,
        })
    }

    /// Rend tous les corps dont un collider recouvre la forme donnée (C-39), sans doublon.
    ///
    /// Liste vide si la forme de requête est invalide.
    #[must_use]
    pub fn overlap(
        &self,
        shape: &Shape,
        position: Vec3,
        rotation: Quat,
        filter: SpatialFilter,
    ) -> Vec<BodyId> {
        let Ok(shared) = shared_shape_of(shape) else {
            return Vec::new();
        };
        let rfilter = to_rapier_filter(&filter);
        let pipeline = self.query_pipeline(rfilter);
        let pose = RapierPose::from_parts(position, rotation);
        let mut bodies = Vec::new();
        for (handle, _collider) in pipeline.intersect_shape(pose, shared.as_ref()) {
            if let Some(body) = self.body_of_collider(handle) {
                if !bodies.contains(&body) {
                    bodies.push(body);
                }
            }
        }
        bodies
    }

    /// Version par lot de [`raycast`](Self::raycast) : un rayon `(origine, direction,
    /// distance max)` par entrée. Chaque requête est indépendante et sans effet de bord
    /// (R-650) — parallélisable ; l'implémentation reste séquentielle et déterministe.
    #[must_use]
    pub fn raycast_batch(
        &self,
        rays: &[(Vec3, Vec3, f32)],
        filter: SpatialFilter,
    ) -> Vec<Option<RayHit>> {
        rays.iter()
            .map(|&(origin, direction, max)| self.raycast(origin, direction, max, filter))
            .collect()
    }

    /// Version par lot de [`sweep`](Self::sweep) : la **même** forme balayée depuis
    /// plusieurs poses `(position, rotation, direction, distance max)`.
    #[must_use]
    pub fn sweep_batch(
        &self,
        shape: &Shape,
        motions: &[(Vec3, Quat, Vec3, f32)],
        filter: SpatialFilter,
    ) -> Vec<Option<SweepHit>> {
        motions
            .iter()
            .map(|&(position, rotation, direction, max)| {
                self.sweep(shape, position, rotation, direction, max, filter)
            })
            .collect()
    }

    /// Version par lot d'[`overlap`](Self::overlap) : la **même** forme testée à plusieurs
    /// poses `(position, rotation)`.
    #[must_use]
    pub fn overlap_batch(
        &self,
        shape: &Shape,
        poses: &[(Vec3, Quat)],
        filter: SpatialFilter,
    ) -> Vec<Vec<BodyId>> {
        poses
            .iter()
            .map(|&(position, rotation)| self.overlap(shape, position, rotation, filter))
            .collect()
    }

    /// Construit la `QueryPipeline` de `rapier` sur l'état courant, avec le filtre donné.
    fn query_pipeline<'a>(
        &'a self,
        filter: RapierQueryFilter<'a>,
    ) -> rapier3d::prelude::QueryPipeline<'a> {
        self.inner.broad_phase.as_query_pipeline(
            self.inner.narrow_phase.query_dispatcher(),
            &self.inner.bodies,
            &self.inner.colliders,
            filter,
        )
    }

    /// Corps parent d'un collider, ou `None` (collider sans parent).
    fn body_of_collider(&self, handle: ColliderHandle) -> Option<BodyId> {
        self.inner
            .colliders
            .get(handle)
            .and_then(Collider::parent)
            .map(BodyId::from_handle)
    }
}

/// Identité d'un événement pour l'agrégation de R-1011 : son genre, puis les assemblies et
/// nodes de ses deux côtés.
type EventKey = (u32, u64, u32, u64, u32);

/// L'identité d'un événement (R-1011).
fn event_key(event: &PhysicsEvent) -> EventKey {
    (
        event.kind,
        handle_key(event.assembly_a),
        event.node_a,
        handle_key(event.assembly_b),
        event.node_b,
    )
}

/// Clé d'une paire de colliders, la même quel que soit l'ordre où `rapier` la donne d'un
/// sous-pas à l'autre ; chaque collider à la manière de [`handle_key`], génération en poids
/// fort (R-1020).
fn pair_key(a: ColliderHandle, b: ColliderHandle) -> (u64, u64) {
    let key = |handle: ColliderHandle| {
        let (index, generation) = handle.into_raw_parts();
        (u64::from(generation) << 32) | u64::from(index)
    };
    let (a, b) = (key(a), key(b));
    (a.min(b), a.max(b))
}

/// Garde, pour une paire, l'événement à la plus forte impulsion (R-1011) ; à égalité, le
/// premier.
fn keep_strongest(
    kept: &mut BTreeMap<(u64, u64), PhysicsEvent>,
    pair: (u64, u64),
    event: PhysicsEvent,
) {
    match kept.entry(pair) {
        std::collections::btree_map::Entry::Vacant(slot) => {
            slot.insert(event);
        }
        std::collections::btree_map::Entry::Occupied(mut slot) => {
            if event.impulse > slot.get().impulse {
                slot.insert(event);
            }
        }
    }
}

/// Vitesse de roulement en deçà de laquelle le frottement de roulement ne s'applique plus,
/// en rad/s : en dessous, la direction de la rotation n'est plus définie.
const ROLLING_EPSILON: f32 = 1.0e-6;

/// Le mode du solveur d'un mode DM-07 (ADR-149 D3) : les mêmes, dans le même ordre.
fn solver_rule(rule: CombineRule) -> CoefficientCombineRule {
    match rule {
        CombineRule::Average => CoefficientCombineRule::Average,
        CombineRule::Min => CoefficientCombineRule::Min,
        CombineRule::Multiply => CoefficientCombineRule::Multiply,
        CombineRule::Max => CoefficientCombineRule::Max,
    }
}

/// Les points d'une variété que le solveur a vus à ce sous-pas, dans l'ordre de la variété. Un point qu'il n'a pas vu —
/// au-delà de la distance de prédiction, hors des quatre qu'il retient, ou retiré par le crochet des faces enfouies
/// (ADR-202) — garde l'impulsion du dernier sous-pas où il l'a été : elle n'est pas de ce sous-pas.
fn solved_points(manifold: &ContactManifold) -> impl Iterator<Item = &Contact> {
    manifold
        .points
        .iter()
        .enumerate()
        .filter(move |(index, _)| {
            manifold
                .data
                .solver_contacts
                .iter()
                .any(|solver| solver.contact_indices()[0] as usize == *index)
        })
        .map(|(_, contact)| contact)
}

/// Les impulsions d'une paire sur le sous-pas, normale puis tangentielle : la somme des modules de tous les points que
/// le solveur a vus ([`solved_points`]). Un événement vaut pour la paire entière (R-615, R-1011) ; un seul de ses points
/// n'en porte qu'une part — le quart pour une face posée à plat —, ou rien.
fn pair_impulses(pair: &ContactPair) -> (f32, f32) {
    pair.solver_manifolds().iter().flat_map(solved_points).fold(
        (0.0, 0.0),
        |(normal, tangent), contact| {
            (
                normal + contact.data.impulse,
                tangent + contact.data.tangent_impulse.norm(),
            )
        },
    )
}

/// Le contact d'une paire que lisent ses événements et son roulement (R-615, ADR-149 D6), avec sa variété : le plus
/// profond de ceux qui ont porté une impulsion, sinon le plus profond ; à égalité, le premier. Lu dans les variétés
/// que le solveur a vues : quand une paire en a plusieurs — formes composées, champ de hauteurs —, Rapier les regroupe
/// et range les impulsions dans ses grappes, celles des variétés d'origine restant nulles. Seuls comptent les points
/// que le solveur a vus à ce sous-pas ([`solved_points`]).
fn solved_contact(pair: &ContactPair) -> Option<(&ContactManifold, &Contact)> {
    pair.solver_manifolds()
        .iter()
        .flat_map(|manifold| solved_points(manifold).map(move |contact| (manifold, contact)))
        .min_by(|(_, a), (_, b)| {
            (a.data.impulse <= 0.0)
                .cmp(&(b.data.impulse <= 0.0))
                .then(a.dist.total_cmp(&b.dist))
        })
}

/// Le point d'un contact sur le premier collider de sa paire, en repère du monde, la pose de la pièce d'un composé
/// comprise.
fn contact_point(first: &Collider, manifold: &ContactManifold, contact: &Contact) -> Vec3 {
    let local = manifold.subshape_pos1().map_or(contact.local_p1, |pose| {
        pose.transform_point(contact.local_p1)
    });
    first.position().transform_point(local)
}

/// Pose sur un collider rapier le contact d'un matériau : coefficients et modes.
fn apply_contact(collider: &mut Collider, material: &ContactMaterial) {
    collider.set_friction(material.friction);
    collider.set_restitution(material.restitution);
    collider.set_friction_combine_rule(solver_rule(material.friction_combine));
    collider.set_restitution_combine_rule(solver_rule(material.restitution_combine));
}

/// Les matériaux d'un champ de hauteurs du monde, cellule par cellule (ADR-180 D1).
#[derive(Debug, Clone)]
pub struct CellMaterials {
    /// Cellules sur x.
    across: usize,
    /// Étendue sur x et z, en blocs ; le champ est centré sur son collider.
    extent: [f32; 2],
    /// Ligne-major : la ligne sur z, la colonne sur x.
    cells: Vec<ContactMaterial>,
}

impl CellMaterials {
    /// Les matériaux d'un champ de `across` colonnes, d'une étendue `extent` sur x et z ; `None`
    /// si `cells` n'en remplit pas un nombre entier et non nul de lignes.
    #[must_use]
    pub fn new(across: usize, extent: [f32; 2], cells: Vec<ContactMaterial>) -> Option<Self> {
        (across > 0 && !cells.is_empty() && cells.len().is_multiple_of(across)).then_some(Self {
            across,
            extent,
            cells,
        })
    }

    /// Le matériau de la cellule sous `local`, relatif au centre du champ ; hors de lui, celui
    /// de la cellule de bord la plus proche.
    pub(crate) fn at(&self, local: Vec3) -> ContactMaterial {
        let along = self.cells.len() / self.across;
        let index = |value: f32, extent: f32, count: usize| {
            // Le transtypage sature : une valeur négative ou non finie tombe sur la cellule 0.
            (((value / extent + 0.5) * count as f32).floor() as usize).min(count - 1)
        };
        let column = index(local.x, self.extent[0], self.across);
        let row = index(local.z, self.extent[1], along);
        self.cells[row * self.across + column]
    }

    /// Résout de nouveau chaque cellule d'après la table de la session (ADR-149 D1).
    fn refresh(&mut self, table: &MaterialTable) {
        for material in &mut self.cells {
            if material.index != NO_MATERIAL {
                *material = table.resolve(material.index);
            }
        }
    }
}

/// Les sous-pas qu'un accumulateur donnera : le compte de la boucle de [`PhysicsWorld::advance`].
fn planned_substeps(mut accumulator: f32, dt: f32, full_step: f32) -> u32 {
    let mut count = 0;
    while accumulator >= full_step {
        accumulator = (accumulator - dt).max(0.0);
        count += 1;
    }
    count
}

/// Genre et état d'un corps pour ses plages de debug (`debug_body_flags`) : aucun
/// drapeau de genre pour un corps dynamique.
fn body_debug_flags(body: &RigidBody) -> u32 {
    let mut flags = 0;
    if body.is_fixed() {
        flags |= debug_body_flags::STATIC;
    } else if body.is_kinematic() {
        flags |= debug_body_flags::KINEMATIC;
    }
    if body.is_sleeping() {
        flags |= debug_body_flags::SLEEPING;
    }
    flags
}

/// Nanosecondes écoulées depuis `start` (métrique d'étape C-40, R-661).
fn elapsed_nanos(start: Instant) -> u64 {
    start.elapsed().as_nanos() as u64
}

/// Traduit un [`SpatialFilter`] AXION en `QueryFilter` de `rapier`.
fn to_rapier_filter(filter: &SpatialFilter) -> RapierQueryFilter<'_> {
    let mut flags = QueryFilterFlags::empty();
    match filter.sensors {
        SensorMode::SolidsOnly => flags |= QueryFilterFlags::EXCLUDE_SENSORS,
        SensorMode::SensorsOnly => flags |= QueryFilterFlags::EXCLUDE_SOLIDS,
        SensorMode::Both => {}
    }
    RapierQueryFilter {
        flags,
        groups: filter.groups.map(CollisionGroups::to_rapier),
        exclude_collider: None,
        exclude_rigid_body: filter.exclude_body.map(BodyId::handle),
        predicate: None,
    }
}

/// Construit la forme `parry` d'une [`Shape`], en validant §10.3.
///
/// Un seul chemin de construction, récursif pour [`Shape::Compound`] : primitive
/// ou collider composé, la validation est la même partout.
/// Vrai si la forme — elle-même ou l'une de ses filles — est interdite sur un corps
/// dynamique (INV-13, R-970). Seule `Heightfield` l'est aujourd'hui ; la recherche
/// descend dans les `Compound` par prudence, une fille concave restant interdite.
fn shape_forbids_dynamic(shape: &Shape) -> bool {
    match shape {
        Shape::Heightfield { .. } => true,
        Shape::Compound { parts } => parts.iter().any(|part| shape_forbids_dynamic(&part.shape)),
        _ => false,
    }
}

pub(crate) fn shared_shape_of(shape: &Shape) -> Result<SharedShape, BodyError> {
    match shape {
        Shape::Cuboid {
            half_extents: [hx, hy, hz],
        } => Ok(SharedShape::cuboid(*hx, *hy, *hz)),
        Shape::Ball { radius } => Ok(SharedShape::ball(*radius)),
        Shape::Capsule {
            half_height,
            radius,
        } => Ok(SharedShape::capsule_y(*half_height, *radius)),
        Shape::Cylinder {
            half_height,
            radius,
        } => Ok(SharedShape::cylinder(*half_height, *radius)),
        Shape::Cone {
            half_height,
            radius,
        } => Ok(SharedShape::cone(*half_height, *radius)),
        Shape::ConvexHull { points } => {
            if points.len() < MIN_CONVEX_HULL_POINTS {
                return Err(BodyError::ConvexHullTooFewPoints);
            }
            if points.len() > MAX_CONVEX_HULL_POINTS {
                return Err(BodyError::ConvexHullTooManyPoints);
            }
            let cloud: Vec<Vec3> = points
                .iter()
                .map(|point| Vec3::from_array(*point))
                .collect();
            // `rapier` rend `None` si les points ne forment aucun volume
            // (coplanaires, colinéaires, ou confondus) : la forme n'existe pas.
            SharedShape::convex_hull(&cloud).ok_or(BodyError::DegenerateConvexHull)
        }
        Shape::Compound { parts } => {
            if parts.is_empty() {
                return Err(BodyError::EmptyCompound);
            }
            if parts.len() > MAX_COMPOUND_PARTS {
                return Err(BodyError::CompoundTooManyParts);
            }
            let mut children = Vec::with_capacity(parts.len());
            for part in parts {
                let CompoundPart {
                    translation,
                    rotation,
                    shape,
                } = part;
                children.push((
                    RapierPose::from_parts(*translation, *rotation),
                    shared_shape_of(shape)?,
                ));
            }
            Ok(SharedShape::compound(children))
        }
        Shape::Heightfield {
            rows,
            cols,
            heights,
            scale,
        } => {
            let rows = *rows as usize;
            let cols = *cols as usize;
            // parry exige au moins une cellule (≥ 2 lignes et 2 colonnes) et
            // paniquerait sinon : on refuse proprement en amont.
            if rows < 2 || cols < 2 {
                return Err(BodyError::HeightfieldTooSmall);
            }
            if heights.len() != rows * cols {
                return Err(BodyError::HeightfieldSizeMismatch);
            }
            let [sx, sy, sz] = *scale;
            if !sx.is_finite() || !sy.is_finite() || !sz.is_finite() || sx <= 0.0 || sz <= 0.0 {
                return Err(BodyError::HeightfieldInvalidScale);
            }
            if heights.iter().any(|h| !h.is_finite()) {
                return Err(BodyError::HeightfieldNonFiniteHeight);
            }
            // Nos hauteurs sont ligne-major (`row * cols + col`, `row` sur z) ;
            // l'`Array2` de parry est colonne-major et indexé `(i = ligne z, j = col x)`.
            // `from_fn` remplit dans l'ordre colonne-major : la conversion est exacte.
            let matrix = Array2::from_fn(rows, cols, |i, j| heights[i * cols + j]);
            Ok(SharedShape::heightfield(matrix, Vector::new(sx, sy, sz)))
        }
    }
}

/// Vrai si l'état d'un corps est fini et dans le monde (R-181).
///
/// Rejette toute composante non finie (NaN, infini) de la pose ou des vitesses,
/// ainsi qu'une translation dont un axe dépasse [`WORLD_COORD_LIMIT`] — les deux
/// symptômes d'une explosion du solveur (FM-20).
fn state_is_valid(translation: Vec3, rotation: Quat, linvel: Vec3, angvel: Vec3) -> bool {
    translation.is_finite()
        && rotation.is_finite()
        && linvel.is_finite()
        && angvel.is_finite()
        && translation.abs().max_element() <= WORLD_COORD_LIMIT
}

/// Traînée d'un corps : force centrale opposée à la vitesse relative au vent, dans un
/// milieu de masse volumique `rho` (air ou fluide, §10.6).
fn drag_force(body: &RigidBody, wind: Vec3, drag_cd_a: f32, rho: f32) -> Vec3 {
    if drag_cd_a <= 0.0 {
        return Vec3::ZERO;
    }
    let relative = body.linvel() - wind;
    let speed = relative.length();
    if speed <= f32::EPSILON {
        return Vec3::ZERO;
    }
    // F = −0.5·ρ·Cd·A·|v|·v.
    relative * (-0.5 * rho * drag_cd_a * speed)
}

/// Les forces du fluide au point de chaque cellule immergée d'un corps (ADR-213 D1, D2), ajoutées à `at_points` :
///
/// - la poussée d'Archimède `−g · ρ · V_cellule · part`, au milieu de la part immergée ;
/// - la traînée quadratique sur les axes du corps, `−½ · ρ · Cd·A_axe · |v_axe| · v_axe`, les faces de l'emprise avec
///   `Cd` de 1, partagées entre les cellules et selon leur part immergée ;
/// - l'amortissement linéaire `−c · m · part · v · part_du_volume`, `c` de 0,5 s⁻¹ sans déclaration.
///
/// Avec le bloc `water` d'une definition (`water`, ADR-213 D2) : les cellules sont ses flotteurs, la traînée ses
/// surfaces déclarées, l'amortissement le sien, partagés entre les cellules selon leur part du volume.
///
/// La vitesse est celle du point de la cellule, relative à l'eau, immobile : le roulis, le tangage et le lacet
/// s'amortissent sans coefficient de plus, et le vent ne pousse plus la part immergée. L'impulsion de la traînée et de
/// l'amortissement d'une cellule sur un sous-pas est bornée par la masse effective au point, partagée entre les
/// cellules : elle n'inverse jamais la vitesse relative.
///
/// La poussée dérive d'une énergie : `U = −g·∫V_immergé dy` par cellule, fonction de la hauteur de son centre et de sa
/// demi-étendue verticale `h`, qui dépend de l'orientation. La force verticale en est la dérivée selon la hauteur ; le
/// couple rendu, la dérivée selon `h`, `∂U/∂h = g·V·ρ̄part·(y_centre − y_poussée)/h`, fois le gradient de `h` selon la
/// rotation. Sans lui, la poussée ne dérivait d'aucune énergie : une caisse plate qui flotte entretenait un roulis de
/// 2° que l'amortissement ne réduisait jamais (essai du 2026-12-17). Nul pour une cellule toute immergée ou toute
/// sèche.
///
/// `im` est mesurée à la pose où `rapier` tiendra ces forces en moyenne (`apply_aero_forces`), de rotation `rotation`
/// et dont le centre de masse est à `shift` de l'actuel : chaque point s'en ramène de `shift`, gardant son bras de
/// levier, et la vitesse s'y lit.
#[allow(clippy::too_many_arguments)]
fn fluid_cell_forces(
    body: &RigidBody,
    im: &immersion::Immersion,
    water: Option<&BodyWater>,
    rotation: Quat,
    shift: Vec3,
    gravity: Vec3,
    dt: f32,
    at_points: &mut Vec<(Vec3, Vec3)>,
) -> Vec3 {
    let inverse = rotation.inverse();
    let size = im.size;
    // Cd·A par axe du corps : déclarées (ADR-213 D2), sinon la face de l'emprise perpendiculaire à l'axe, `Cd` de 1.
    let declared_drag = water.and_then(|water| water.drag);
    let face_areas = Vec3::new(size.y * size.z, size.x * size.z, size.x * size.y);
    let damping_rate = water
        .and_then(|water| water.damping)
        .unwrap_or(DEFAULT_FLUID_DAMPING);
    let mut shape_energy_rate = 0.0f32;
    let mut shape_torque = Vec3::ZERO;
    for cell in im.cells.iter().filter(|cell| cell.part > 0.0) {
        let share = cell.share;
        at_points.push((
            -gravity * (cell.density_part * cell.volume),
            cell.buoyancy_point - shift,
        ));
        let rate =
            -gravity.y * cell.volume * cell.density_part * (cell.center.y - cell.buoyancy_point.y)
                / cell.half_height;
        if im.octants {
            shape_energy_rate += rate;
        } else {
            shape_torque -= cell.half_height_gradient * rate;
        }
        let center = cell.center - shift;
        let velocity = body.velocity_at_point(center);
        let speed = velocity.length();
        if speed.is_nan() || speed <= f32::EPSILON {
            continue;
        }
        let drag_areas = match declared_drag {
            Some(drag) => drag * share,
            None => face_areas * (DEFAULT_FLUID_DRAG_CD * share),
        };
        let damping = damping_rate * body.mass() * share;
        let local = inverse * velocity;
        let drag_local = local * local.abs() * drag_areas * (-0.5 * cell.density() * cell.part);
        let force = rotation * drag_local - velocity * (damping * cell.part);
        // Borne : l'impulsion le long de la vitesse ne dépasse pas ce qui l'annule au point.
        let direction = velocity / speed;
        let opposing = -force.dot(direction);
        let limit = effective_mass_at(center, direction, Some(body), None) * share * speed / dt;
        let force = if opposing > limit && opposing > 0.0 {
            force * (limit / opposing)
        } else {
            force
        };
        at_points.push((force, center));
    }
    if im.octants {
        // τ = −∂U/∂h · ∇h, les huit octants ayant la même demi-étendue.
        im.cells.first().map_or(Vec3::ZERO, |cell| {
            -cell.half_height_gradient * shape_energy_rate
        })
    } else {
        shape_torque
    }
}

/// Portance d'une surface, appliquée au point de la surface (§10.6, R-1000).
///
/// Perpendiculaire à l'écoulement au point, dans la direction de la composante
/// de la normale qui lui est orthogonale. `None` si la surface est de profil
/// (normale alignée à l'écoulement) ou immobile relativement au vent.
fn lift_force(
    body: &RigidBody,
    pose: &RapierPose,
    surface: &LiftSurface,
    wind_at: impl Fn(Vec3) -> Vec3,
    air_density: impl Fn(Vec3) -> f32,
) -> Option<(Vec3, Vec3)> {
    if surface.lift_coefficient == 0.0 || surface.area <= 0.0 {
        return None;
    }
    let world_point = pose.translation + pose.rotation * surface.local_point;
    let world_normal = (pose.rotation * surface.local_normal).normalize_or_zero();
    if world_normal == Vec3::ZERO {
        return None;
    }
    let relative = body.velocity_at_point(world_point) - wind_at(world_point);
    let speed = relative.length();
    if speed <= f32::EPSILON {
        return None;
    }
    let flow = relative / speed;
    // Composante de la normale orthogonale à l'écoulement.
    let perpendicular = world_normal - flow * world_normal.dot(flow);
    let perpendicular_length = perpendicular.length();
    if perpendicular_length <= f32::EPSILON {
        return None;
    }
    let direction = perpendicular / perpendicular_length;
    let magnitude =
        0.5 * air_density(world_point) * surface.lift_coefficient * surface.area * speed * speed;
    Some((direction * magnitude, world_point))
}

/// La loi à incidence d'une surface portante (ADR-214 D4, ADR-213 D5, CAP-17) : portance et traînée au point de la
/// surface, et ce qu'elle a rendu (incidence, portance signée, décrochage).
///
/// `medium_at` rend, au point, la vitesse et la masse volumique du milieu : un fluide qui le couvre (immobile), sinon
/// l'air (vent, rafale, zones). L'écoulement est la vitesse du point relative au milieu, privée de sa part le long
/// de l'envergure (`corde × normale`). L'incidence `α = atan2(−v·n, v·c)` est positive quand l'écoulement vient du côté
/// de la normale opposé (la surface avance « nez haut »), puis décalée de `efficacité · δ`. Portance
/// `½·ρ·q²·A·cl(α)·facteur` selon `f × s` (perpendiculaire à l'écoulement `f`, côté normale pour `cl > 0`), traînée
/// `½·ρ·q²·A·cd(α)·facteur` le long de `f`. Une surface immobile dans son milieu ne pousse rien et lit son incidence à
/// zéro.
fn foil_force(
    body: &RigidBody,
    pose: &RapierPose,
    surface: &LiftSurface,
    foil: &Foil,
    medium_at: impl Fn(Vec3) -> (Vec3, f32),
) -> (Option<(Vec3, Vec3)>, FoilReading) {
    let world_point = pose.translation + pose.rotation * surface.local_point;
    let (medium_velocity, density) = medium_at(world_point);
    let (force, reading) = crate::forces::foil_force_at(
        foil,
        surface.area,
        (pose.rotation * surface.local_normal).normalize_or_zero(),
        (pose.rotation * foil.local_chord).normalize_or_zero(),
        body.velocity_at_point(world_point) - medium_velocity,
        density,
    );
    (force.map(|force| (force, world_point)), reading)
}

/// La masse volumique du fluide qui couvre un point du monde local (ADR-214 D4 : une surface immergée porte à la densité
/// de son fluide), ou `None` hors de tout fluide : la surface plate d'abord, puis les volumes des sections, dans l'ordre
/// de leurs clés.
fn fluid_density_at(
    point: Vec3,
    flat: &Option<FluidEnvironment>,
    origin_y: f64,
    sections: &BTreeMap<[i32; 3], FluidSection>,
) -> Option<f32> {
    if let Some(fluid) = flat.filter(|fluid| fluid.density > 0.0) {
        if f64::from(point.y) + origin_y < f64::from(fluid.surface_y) {
            return Some(fluid.density);
        }
    }
    sections
        .values()
        .filter(|section| point.cmpge(section.min).all() && point.cmple(section.max).all())
        .flat_map(|section| section.volumes.iter())
        .find(|volume| volume.density > 0.0 && volume.contains(point))
        .map(|volume| volume.density)
}

/// Les volumes de fluide d'une section 16³ (C-38, R-642), avec la boîte qui les englobe.
///
/// Une section d'eau en compte jusqu'à 4 096, un par bloc, et la verticale de chacune des
/// huit cellules de chaque corps s'y cherche à chaque sous-pas : une verticale hors de la
/// boîte englobante ne coupe aucun d'eux, et la recherche passe à la section suivante sans
/// les parcourir (ADR-213 D1).
#[derive(Debug, Clone)]
struct FluidSection {
    min: Vec3,
    max: Vec3,
    volumes: Vec<FluidVolume>,
}

impl FluidSection {
    fn new(volumes: Vec<FluidVolume>) -> Self {
        let (min, max) = volumes.iter().fold(
            (Vec3::splat(f32::INFINITY), Vec3::splat(f32::NEG_INFINITY)),
            |(min, max), volume| (min.min(volume.min), max.max(volume.max)),
        );
        Self { min, max, volumes }
    }
}

/// Masse effective au contact le long de la normale (§10.7, R-615), en kg.
///
/// `1/m_eff = Σ_corps ( n·(invMass ⊙ n) + (r×n)·I⁻¹·(r×n) )`, où `r` va du centre
/// de masse au point, et `I⁻¹` est l'inverse de l'inertie monde — ce qu'est le champ
/// `effective_world_inv_inertia` de `rapier`, que son commentaire dit être une racine (ADR-235
/// D10). Un corps statique n'y contribue pas (masse et inertie inverses nulles).
fn effective_mass_at(
    point: Vec3,
    normal: Vec3,
    body_a: Option<&RigidBody>,
    body_b: Option<&RigidBody>,
) -> f32 {
    let inverse = inverse_effective_mass_term(body_a, point, normal)
        + inverse_effective_mass_term(body_b, point, normal);
    if inverse > f32::EPSILON {
        1.0 / inverse
    } else {
        0.0
    }
}

/// Contribution d'un corps à l'inverse de la masse effective (terme linéaire +
/// angulaire). Nulle pour un corps absent, statique ou cinématique.
fn inverse_effective_mass_term(body: Option<&RigidBody>, point: Vec3, normal: Vec3) -> f32 {
    let Some(body) = body else {
        return 0.0;
    };
    let mass_properties = body.mass_properties();
    // Terme linéaire : Σ n_i² · invMass_i (anisotrope si des axes sont verrouillés).
    let linear = (normal * normal).dot(mass_properties.effective_inv_mass);
    // Terme angulaire : (r×n)·I⁻¹·(r×n).
    let lever = point - mass_properties.world_com;
    let lever_cross_normal = lever.cross(normal);
    let angular = lever_cross_normal.dot(
        mass_properties
            .effective_world_inv_inertia
            .mul_vec(lever_cross_normal),
    );
    linear + angular
}

#[cfg(test)]
mod tests {
    use super::*;

    fn monde() -> PhysicsWorld {
        PhysicsWorld::new(PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration valide"))
    }

    /// Lance une bille en vol libre, sans gravité, de `elan` m/s de plus, et rend sa vitesse après un pas : celle que
    /// la borne lui laisse.
    fn vitesse_apres_un_elan(world: &mut PhysicsWorld, id: BodyId, elan: f32) -> f32 {
        let masse = world.body_mass(id).expect("corps");
        world.apply_impulse(id, Vec3::new(masse * elan, 0.0, 0.0), Vec3::ZERO, false);
        let lancee = world.velocity(id).expect("corps").length();
        let pas = world.advance(1.0 / 60.0);
        let vitesse = world.velocity(id).expect("corps").length();
        eprintln!("élan {elan} : masse {masse}, lancée {lancee}, {pas} pas, vitesse {vitesse}");
        vitesse
    }

    #[test]
    fn adr211_d10_la_masse_et_l_inertie_d_une_assembly_reunissent_ses_corps() {
        let mut world = monde();
        let assembly = Handle::new(8, 1);
        let mut ids = Vec::new();
        for x in [-1.0, 1.0] {
            let id = world
                .add_body(
                    BodyKind::Dynamic,
                    Vec3::new(x, 0.0, 0.0),
                    Quat::IDENTITY,
                    Shape::Ball { radius: 0.5 },
                )
                .expect("corps");
            world.set_body_identity(id, assembly, 0);
            ids.push(id);
        }
        let m = world.body_mass(ids[0]).expect("masse");
        let (mass, centre, inertia) = world
            .assembly_mass_properties(assembly)
            .expect("l'assembly a des corps");
        assert!((mass - 2.0 * m).abs() < 1.0e-5, "{mass}");
        assert!(centre.length() < 1.0e-5, "{centre}");
        // Deux boules de rayon 0,5 à ±1 sur x : 2·(2/5·m·r²) sur l'axe x, plus 2·m·1² sur les deux autres.
        let propre = 0.4 * m * 0.25;
        assert!(
            (inertia.x_axis.x - 2.0 * propre).abs() < 1.0e-4,
            "{inertia}"
        );
        assert!(
            (inertia.y_axis.y - 2.0 * (propre + m)).abs() < 1.0e-4,
            "{inertia}"
        );
        assert!(
            (inertia.z_axis.z - 2.0 * (propre + m)).abs() < 1.0e-4,
            "{inertia}"
        );
        assert!(
            inertia.x_axis.y.abs() < 1.0e-5 && inertia.y_axis.z.abs() < 1.0e-5,
            "{inertia}"
        );
        assert!(world.assembly_mass_properties(Handle::new(9, 1)).is_none());
    }

    #[test]
    fn adr211_d10_imposer_la_vitesse_d_une_assembly_respecte_ses_bornes() {
        let mut world = monde();
        world.set_gravity(Vec3::ZERO);
        let id = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::ZERO,
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .expect("corps");
        let assembly = Handle::new(6, 1);
        world.set_body_identity(id, assembly, 0);
        assert!(world.set_assembly_velocity(assembly, Some(Vec3::new(12.0, 0.0, -5.0)), None));
        assert_eq!(world.velocity(id), Some(Vec3::new(12.0, 0.0, -5.0)));
        assert!(world.set_assembly_velocity(assembly, None, Some(Vec3::new(0.0, 2.0, 0.0))));
        assert_eq!(
            world.velocity(id),
            Some(Vec3::new(12.0, 0.0, -5.0)),
            "la linéaire gardée"
        );
        assert_eq!(world.angular_velocity(id), Some(Vec3::new(0.0, 2.0, 0.0)));
        // Le plafond : 300 m/s par défaut (R-180), puis la vitesse maximale réglée.
        assert!(world.set_assembly_velocity(assembly, Some(Vec3::new(1000.0, 0.0, 0.0)), None));
        assert!((world.velocity(id).expect("corps").length() - 300.0).abs() < 1.0e-3);
        assert!(world.set_assembly_speed_limit(assembly, 50.0));
        assert!(world.set_assembly_velocity(assembly, Some(Vec3::new(1000.0, 0.0, 0.0)), None));
        assert!((world.velocity(id).expect("corps").length() - 50.0).abs() < 1.0e-3);
        assert!(world.set_assembly_velocity(assembly, None, Some(Vec3::new(0.0, 500.0, 0.0))));
        assert!(
            (world.angular_velocity(id).expect("corps").length() - DEFAULT_MAX_ANGULAR_VEL).abs()
                < 1.0e-3
        );
        // Refus : non fini, assembly inconnue.
        assert!(!world.set_assembly_velocity(assembly, Some(Vec3::NAN), None));
        assert!(!world.set_assembly_velocity(Handle::new(9, 1), Some(Vec3::ONE), None));
    }

    #[test]
    fn adr211_d6_la_borne_lineaire_d_une_assembly_se_regle_a_chaud_l_angulaire_gardee() {
        let mut world = monde();
        world.set_gravity(Vec3::ZERO);
        let id = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::ZERO,
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .expect("corps");
        let assembly = Handle::new(4, 1);
        world.set_body_identity(id, assembly, 0);
        // R-180 : sans réglage, 300 m/s.
        let vitesse = vitesse_apres_un_elan(&mut world, id, 600.0);
        assert!((vitesse - 300.0).abs() < 1.0e-2, "{vitesse}");
        // Le plafond interne de `rapier` (400 m/s) reste le sien tant qu'aucune borne ne le dépasse.
        assert_eq!(
            world
                .inner
                .integration_parameters
                .normalized_max_linear_velocity,
            400.0
        );
        // CAP-107 : Mach 10, au-delà de la vitesse du son ; `rapier` ne la coupe plus à 400 m/s.
        assert!(world.set_assembly_speed_limit(assembly, 3400.0));
        assert_eq!(
            world
                .inner
                .integration_parameters
                .normalized_max_linear_velocity,
            3400.0
        );
        let vitesse = vitesse_apres_un_elan(&mut world, id, 6000.0);
        assert!((vitesse - 3400.0).abs() < 1.0e-1, "{vitesse}");
        assert_eq!(
            world.velocity_limits(id),
            (3400.0, DEFAULT_MAX_ANGULAR_VEL),
            "l'angulaire est gardée"
        );
        // Elle redescend aussi : le corps lancé est ramené à la nouvelle borne au pas suivant.
        assert!(world.set_assembly_speed_limit(assembly, 50.0));
        world.advance(1.0 / 60.0);
        assert!((world.velocity(id).expect("corps").length() - 50.0).abs() < 1.0e-3);
        // Le plafond interne suit les bornes présentes : il redescend avec elles, sans quoi un monde qui a porté un
        // engin rapide et le monde prédit, qui ne l'a jamais vu, ne simuleraient plus la même chose.
        assert_eq!(
            world
                .inner
                .integration_parameters
                .normalized_max_linear_velocity,
            400.0,
            "la plus grande borne présente est 50 m/s : le défaut de `rapier`"
        );
        assert!(world.set_assembly_speed_limit(assembly, 3400.0));
        assert!(world.remove_body(id));
        world.advance(1.0 / 60.0);
        assert_eq!(
            world
                .inner
                .integration_parameters
                .normalized_max_linear_velocity,
            400.0,
            "le corps retiré n'a plus de borne"
        );
        let id = world
            .add_body(
                BodyKind::Dynamic,
                Vec3::ZERO,
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .expect("corps");
        world.set_body_identity(id, assembly, 0);
        assert!(world.set_assembly_speed_limit(assembly, 50.0));
        // Une valeur hors domaine, une assembly inconnue : refusées, rien ne change.
        assert!(!world.set_assembly_speed_limit(assembly, f32::NAN));
        assert!(!world.set_assembly_speed_limit(assembly, 0.0));
        assert!(!world.set_assembly_speed_limit(assembly, f32::INFINITY));
        assert!(!world.set_assembly_speed_limit(Handle::new(9, 1), 10.0));
        assert_eq!(world.velocity_limits(id).0, 50.0);
    }

    /// Un événement d'un genre et d'une assembly donnés, d'impulsion et de point donnés.
    fn evenement(kind: u32, assembly: u32, impulse: f32, x: f32) -> PhysicsEvent {
        PhysicsEvent {
            kind,
            assembly_a: Handle::new(assembly, 1),
            assembly_b: Handle::new(99, 1),
            node_a: 0,
            node_b: 0,
            point: [f64::from(x), 0.0, 0.0],
            normal: [0.0, 1.0, 0.0],
            impulse,
            tangent_impulse: 0.0,
            relative_velocity: 0.0,
            effective_mass: 0.0,
            material_a: 0,
            material_b: 0,
            data: 0,
        }
    }

    #[test]
    fn r1011_au_dela_du_plafond_un_evenement_se_fond_dans_celui_de_sa_paire() {
        // R-1011 : au-delà du plafond, agrégation par paire, impulsion maximale conservée,
        // et ce qui ne trouve pas sa paire au lot se perd — compté, jamais tu.
        let mut world = monde();
        world.set_max_events_per_tick(2);
        let impulse = event_kind::CONTACT_IMPULSE;
        world.push_event(evenement(impulse, 1, 1.0, 0.0));
        world.push_event(evenement(impulse, 2, 1.0, 0.0));
        // Plus forte : elle remplace, détail compris.
        world.push_event(evenement(impulse, 1, 5.0, 7.0));
        // Plus faible : la plus forte reste.
        world.push_event(evenement(impulse, 1, 3.0, 9.0));
        // Même assembly, autre genre : une autre identité, sans place au lot.
        world.push_event(evenement(event_kind::CONTACT_START, 1, 8.0, 0.0));
        // Autre paire, sans place au lot.
        world.push_event(evenement(impulse, 3, 8.0, 0.0));

        assert_eq!(world.aggregated_event_count(), 2);
        assert_eq!(world.dropped_event_count(), 2);
        assert_eq!(world.counters().aggregated_events, 2);
        let lot = world.drain_events();
        assert_eq!(
            lot,
            vec![
                evenement(impulse, 1, 5.0, 7.0),
                evenement(impulse, 2, 1.0, 0.0)
            ]
        );
    }

    #[test]
    fn r1011_un_lot_vide_oublie_les_places_de_ses_evenements() {
        // Les places au lot ne valent que pour le lot : après `drain_events`, une paire qui
        // occupait la place 1 peut tenir la place 0, et l'agrégation doit l'y trouver.
        let mut world = monde();
        world.set_max_events_per_tick(2);
        let impulse = event_kind::CONTACT_IMPULSE;
        world.push_event(evenement(impulse, 1, 1.0, 0.0));
        world.push_event(evenement(impulse, 2, 1.0, 0.0));
        let _ = world.drain_events();

        world.push_event(evenement(impulse, 2, 1.0, 0.0));
        world.push_event(evenement(impulse, 3, 1.0, 0.0));
        world.push_event(evenement(impulse, 2, 9.0, 0.0));

        assert_eq!(
            world.drain_events(),
            vec![
                evenement(impulse, 2, 9.0, 0.0),
                evenement(impulse, 3, 1.0, 0.0)
            ]
        );
        assert_eq!(world.aggregated_event_count(), 1);
        assert_eq!(world.dropped_event_count(), 0);
    }

    #[test]
    fn r1011_un_evenement_se_fond_dans_le_premier_de_son_identite() {
        // Deux événements d'une même identité au lot — un lot que nul n'a vidé entre deux
        // ticks : celui qui déborde se fond dans le premier, le second reste tel quel.
        let mut world = monde();
        world.set_max_events_per_tick(3);
        let impulse = event_kind::CONTACT_IMPULSE;
        world.push_event(evenement(impulse, 1, 1.0, 0.0));
        world.push_event(evenement(impulse, 1, 2.0, 1.0));
        world.push_event(evenement(impulse, 2, 1.0, 0.0));
        world.push_event(evenement(impulse, 1, 5.0, 2.0));
        assert_eq!(
            world.drain_events(),
            vec![
                evenement(impulse, 1, 5.0, 2.0),
                evenement(impulse, 1, 2.0, 1.0),
                evenement(impulse, 2, 1.0, 0.0)
            ]
        );
    }

    #[test]
    fn adr149_retirer_un_corps_oublie_les_materiaux_de_ses_colliders() {
        // La table des matériaux par collider suit les corps : un corps retiré n'y laisse rien.
        let mut world = monde();
        let collider = BodyCollider {
            shape: Shape::Ball { radius: 0.5 },
            density: 1.0,
            material: ContactMaterial::unresolved(3),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        };
        let body = world
            .add_assembly(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, &[collider])
            .expect("bille");
        assert_eq!(world.collider_materials.len(), 1);
        assert!(world.remove_body(body));
        assert!(world.collider_materials.is_empty());
    }

    #[test]
    fn r1011_une_paire_garde_l_impulsion_la_plus_forte_de_ses_sous_pas() {
        // ADR-146 : la plus forte des sous-pas, quel que soit son rang ; à égalité, la
        // première, pour un résultat qui ne dépend que de l'ordre des sous-pas (R-1020).
        let impulse = event_kind::CONTACT_IMPULSE;
        let mut kept = BTreeMap::new();
        for (strength, x) in [(3.0, 1.0), (7.0, 2.0), (5.0, 3.0), (7.0, 4.0)] {
            keep_strongest(&mut kept, (1, 2), evenement(impulse, 1, strength, x));
        }
        keep_strongest(&mut kept, (1, 3), evenement(impulse, 2, 1.0, 0.0));
        assert_eq!(
            kept.into_values().collect::<Vec<_>>(),
            vec![
                evenement(impulse, 1, 7.0, 2.0),
                evenement(impulse, 2, 1.0, 0.0)
            ]
        );
    }

    #[test]
    fn r1011_une_paire_de_colliders_a_une_seule_cle() {
        // rapier peut donner une paire dans un ordre ou dans l'autre : la clé n'en dépend pas,
        // et deux paires distinctes ne se confondent pas, génération comprise.
        let a = ColliderHandle::from_raw_parts(3, 1);
        let b = ColliderHandle::from_raw_parts(1, 2);
        let c = ColliderHandle::from_raw_parts(3, 2);
        assert_eq!(pair_key(a, b), pair_key(b, a));
        assert_ne!(pair_key(a, b), pair_key(c, b));
        assert_eq!(pair_key(a, b), ((1 << 32) | 3, (2 << 32) | 1));
    }

    /// Un profil symétrique : cl = 2π·α jusqu'à ±0,26 rad, puis une chute ; cd = 0,02 au centre.
    fn profil_symetrique() -> Foil {
        let pi = std::f32::consts::PI;
        Foil {
            local_chord: Vec3::NEG_Z,
            table: vec![
                [-pi, 0.0, 1.2],
                [-0.4, -0.7, 0.5],
                [-0.26, -0.26 * std::f32::consts::TAU, 0.06],
                [0.0, 0.0, 0.02],
                [0.26, 0.26 * std::f32::consts::TAU, 0.06],
                [0.4, 0.7, 0.5],
                [pi, 0.0, 1.2],
            ],
            stall_low: -0.26,
            stall_high: 0.26,
            effectiveness: 1.0,
            deflection: 0.0,
            lift_scale: 1.0,
            drag_scale: 1.0,
            rank: 0,
        }
    }

    fn surface_a_incidence(point: Vec3) -> LiftSurface {
        LiftSurface {
            local_point: point,
            local_normal: Vec3::Y,
            area: 2.0,
            lift_coefficient: 0.0,
            foil: Some(profil_symetrique()),
            reading: FoilReading::default(),
        }
    }

    /// La force d'une surface d'un corps qui va à `vitesse` dans un air immobile de densité 1.
    fn force_a(vitesse: Vec3, surface: &LiftSurface) -> (Option<(Vec3, Vec3)>, FoilReading) {
        let body = rapier3d::prelude::RigidBodyBuilder::dynamic()
            .linvel(vitesse)
            .build();
        let foil = surface.foil.as_ref().expect("profil");
        foil_force(&body, body.position(), surface, foil, |_| (Vec3::ZERO, 1.0))
    }

    #[test]
    fn adr214_une_surface_symetrique_ne_porte_rien_a_incidence_nulle() {
        let surface = surface_a_incidence(Vec3::ZERO);
        // Elle avance le long de sa corde (−Z) : α = 0.
        let (force, lu) = force_a(Vec3::new(0.0, 0.0, -10.0), &surface);
        let (force, point) = force.expect("une traînée");
        assert_eq!(lu.alpha, 0.0);
        assert_eq!(force.y, 0.0, "aucune portance à incidence nulle");
        assert_eq!(force.x, 0.0);
        // ½·ρ·q²·A·cd = 0,5 · 1 · 100 · 2 · 0,02, vers l'arrière.
        assert!((force.z - 2.0).abs() < 1.0e-5, "traînée {force:?}");
        assert_eq!(point, Vec3::ZERO);
        assert!(!lu.stalled);
    }

    #[test]
    fn adr214_la_portance_suit_le_signe_de_l_incidence_et_tombe_au_decrochage() {
        let surface = surface_a_incidence(Vec3::ZERO);
        let portance = |descente: f32| {
            let (force, lu) = force_a(Vec3::new(0.0, -descente, -10.0), &surface);
            (force.expect("force").0, lu)
        };
        // Elle descend en avançant : l'air vient d'en dessous, α > 0, la portance monte.
        let (haut, lu) = portance(1.0);
        assert!(
            (lu.alpha - (0.1_f32).atan()).abs() < 1.0e-6,
            "α = {}",
            lu.alpha
        );
        assert!(haut.y > 0.0 && lu.lift > 0.0, "{haut:?}");
        let (bas, lu_bas) = portance(-1.0);
        assert!(
            bas.y < 0.0 && lu_bas.lift < 0.0,
            "α < 0 : portance vers le bas, {bas:?}"
        );
        assert!((lu.lift + lu_bas.lift).abs() < 1.0e-3, "symétrique");
        // La portance est perpendiculaire à l'écoulement : son produit avec la vitesse ne vient que de la traînée.
        // Au-delà de 0,26 rad, elle décroche.
        let (_, attache) = portance(2.6);
        let (_, decroche) = portance(4.5);
        assert!(!attache.stalled && decroche.stalled);
        assert!(
            decroche.lift < attache.lift,
            "la portance tombe au décrochage : {} puis {}",
            attache.lift,
            decroche.lift
        );
        // L'envergure ne porte pas : un dérapage pur ne change ni l'incidence ni la portance.
        let (_, derape) = force_a(Vec3::new(3.0, -1.0, -10.0), &surface);
        assert!((derape.alpha - lu.alpha).abs() < 1.0e-6);
        assert!((derape.lift - lu.lift).abs() < 1.0e-3);
    }

    #[test]
    fn adr214_le_braquage_et_les_facteurs_d_instance_changent_la_force() {
        let mut surface = surface_a_incidence(Vec3::ZERO);
        let droite = Vec3::new(0.0, 0.0, -10.0);
        let foil = surface.foil.as_mut().expect("profil");
        foil.deflection = 0.1;
        foil.effectiveness = 0.5;
        let (force, lu) = force_a(droite, &surface);
        assert!(
            (lu.alpha - 0.05).abs() < 1.0e-7,
            "α décalé de efficacité · δ"
        );
        assert!(
            force.expect("force").0.y > 0.0,
            "braquée, elle porte à incidence nulle"
        );
        let foil = surface.foil.as_mut().expect("profil");
        foil.deflection = 0.0;
        foil.lift_scale = 0.0;
        foil.drag_scale = 2.0;
        let (force, _) = force_a(Vec3::new(0.0, -1.0, -10.0), &surface);
        let (force, _) = force.expect("force");
        let flow = Vec3::new(0.0, 1.0, 10.0).normalize();
        assert!(
            force.normalize().dot(flow) > 1.0 - 1.0e-6,
            "sans portance, la seule traînée, le long de l'écoulement : {force:?}"
        );
    }

    #[test]
    fn adr214_une_surface_immobile_dans_son_milieu_ne_pousse_rien() {
        let surface = surface_a_incidence(Vec3::ZERO);
        let (force, lu) = force_a(Vec3::ZERO, &surface);
        assert!(force.is_none());
        assert_eq!(lu.lift, 0.0);
    }

    #[test]
    fn adr214_la_densite_du_fluide_au_point() {
        let flat = Some(FluidEnvironment {
            surface_y: 10.0,
            density: 1000.0,
        });
        let sections = BTreeMap::new();
        assert_eq!(
            fluid_density_at(Vec3::new(0.0, 9.0, 0.0), &flat, 0.0, &sections),
            Some(1000.0)
        );
        assert_eq!(
            fluid_density_at(Vec3::new(0.0, 11.0, 0.0), &flat, 0.0, &sections),
            None
        );
        // L'origine flottante : y local 9 est à 109 dans le monde.
        assert_eq!(
            fluid_density_at(Vec3::new(0.0, 9.0, 0.0), &flat, 100.0, &sections),
            None
        );
        let mut sections = BTreeMap::new();
        sections.insert(
            [0, 0, 0],
            FluidSection::new(vec![FluidVolume {
                min: Vec3::new(0.0, 0.0, 0.0),
                max: Vec3::new(1.0, 1.0, 1.0),
                density: 3000.0,
            }]),
        );
        assert_eq!(
            fluid_density_at(Vec3::splat(0.5), &None, 0.0, &sections),
            Some(3000.0)
        );
        assert_eq!(
            fluid_density_at(Vec3::splat(1.5), &None, 0.0, &sections),
            None
        );
    }

    #[test]
    fn adr214_les_rapports_de_deux_mondes_gardent_surfaces_et_enveloppes() {
        // Le pilote réunit les rapports de chaque monde par `append` : les enveloppes s'y perdaient, et leurs sources
        // ne se lisaient pas au serveur (GameTest de la montgolfière, 2026-12-18).
        let handle = Handle {
            index: 3,
            generation: 1,
        };
        let mut tous = BodyReports::default();
        let mut un = BodyReports::default();
        un.surfaces.push(ax_model::dm::vehicle::SurfaceReport {
            handle,
            index: 0,
            flags: 0,
            deflection: 0.1,
            alpha: 0.2,
            lift: 30.0,
        });
        un.envelopes.push(ax_model::dm::vehicle::EnvelopeReport {
            handle,
            index: 0,
            flags: 0,
            temperature: 350.0,
            lift: 4000.0,
        });
        tous.append(un);
        assert_eq!(tous.surfaces.len(), 1);
        assert_eq!(tous.envelopes.len(), 1);
        assert_eq!(tous.envelopes[0].temperature, 350.0);
    }
}
