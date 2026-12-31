//! Pilote du cycle de simulation (IF-03), côté natif.
//!
//! Un [`SimDriver`] détient un [`PhysicsWorld`] par dimension (R-610) avec son
//! origine flottante, avance tous les mondes d'un tick, et récolte l'état
//! ([`BodyState`]) et les événements ([`PhysicsEvent`]) — la moitié « collect »
//! d'IF-03. L'enveloppe FFI (`ax-ffi`) n'y ajoute que la lecture des tampons et
//! les points d'entrée `axion_sim_*`.
//!
//! Les dimensions vivent dans une [`BTreeMap`] ordonnée par identifiant : leur
//! parcours est déterministe, donc l'ordre de `BodyState[]` et du lot
//! d'événements l'est aussi (R-1020).

use crate::activity::{self, ActivityLimits, ActivityReport, Decision, Observers, SleepCause};
use crate::body::{
    BodyCollider, BodyId, BodyKind, CompoundPart, ContactMaterial, Shape, MAX_COMPOUND_PARTS,
};
use crate::config::PhysicsConfig;
use crate::debug::{select_drafts, DebugDraft, DebugSelection};
use crate::distance_scale::DistanceScale;
use crate::forces::FluidVolume;
use crate::forces::{AirEnvironment, FluidEnvironment, Gusts};
use crate::governor::{DegradationLevel, DegradationTransition, Governor};
use crate::groups::CollisionGroups;
use crate::joint::{JointOrder, JointSpec, MAX_COUPLINGS};
use crate::materials::MaterialTable;
use crate::proxies::EntityProxy;
use crate::query::AssemblyRayHit;
use crate::scheduler::{SimMode, Stage};
use crate::terrain::TerrainColumn;
use crate::world::attachments::attachment_refused;
use crate::world::vehicles::{
    SurfaceMount, ThrusterMount, VehicleTelemetry, WheelMount, WheelState,
};
use crate::world::{
    shared_shape_of, AttachEnd, AttachmentSpec, BirthClock, BodyLoad, BodyReports, CellMaterials,
    PhysicsWorld, RebaseError, RefitShape, WorldCounters,
};
use ax_math::{DVec3, FloatingOrigin, Mat3, Quat, Vec3};
use ax_model::dm::attachments::{Attach, AttachmentFeed};
use ax_model::dm::debug::overlay;
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, BodyState, PhysicsEvent, PhysicsMaterial, NO_MATERIAL};
use ax_model::dm::vehicle::{VehicleDesc, VehicleInput, MAX_STORES};
use ax_vehicle::tuning::Tuning;
use std::collections::{BTreeMap, BTreeSet};

/// Un corps d'une assembly à créer (ADR-151 D2) : son node racine dans l'asset, sa pose dans
/// le repère de l'assembly — l'identité pour le corps racine —, son type, ses colliders dans
/// son propre repère et sa description DM-08.
#[derive(Debug, Clone)]
pub struct AssemblyBody {
    /// Node racine du corps, rapporté par ses `BodyState` et ses événements.
    pub node: u32,
    /// Position de son repère dans celui de l'assembly, en blocs.
    pub translation: Vec3,
    /// Rotation de son repère dans celui de l'assembly.
    pub rotation: Quat,
    /// Type de corps.
    pub kind: BodyKind,
    /// Colliders, posés dans le repère du corps.
    pub colliders: Vec<BodyCollider>,
    /// Description DM-08 (ADR-130) ; doit être valide.
    pub desc: BodyDesc,
}

impl AssemblyBody {
    /// L'emprise de ses colliders dans son propre repère, coin minimal puis coin maximal : la place qu'il demande avant
    /// d'exister (R-644). `None` sans collider, ou si une forme n'en a pas de finie.
    #[must_use]
    pub fn extent(&self) -> Option<[f32; 6]> {
        let mut union: Option<(Vec3, Vec3)> = None;
        for collider in &self.colliders {
            let shape = shared_shape_of(&collider.shape).ok()?;
            let aabb = shape.compute_aabb(&rapier3d::prelude::Pose::from_parts(
                collider.translation,
                collider.rotation,
            ));
            union = Some(union.map_or((aabb.mins, aabb.maxs), |(min, max)| {
                (min.min(aabb.mins), max.max(aabb.maxs))
            }));
        }
        let (min, max) = union.filter(|(min, max)| min.is_finite() && max.is_finite())?;
        Some([min.x, min.y, min.z, max.x, max.y, max.z])
    }
}

/// Un joint d'une assembly, créé avec ses corps (ADR-151 D4, D7).
#[derive(Debug, Clone, PartialEq)]
pub struct AssemblyJoint {
    /// Son rang dans la definition, que portent ses événements.
    pub index: u16,
    /// Les rangs de ses deux corps parmi ceux de l'assembly.
    pub body_a: usize,
    /// Le rang de son second corps.
    pub body_b: usize,
    /// Le joint, ses repères posés dans ceux de ses corps.
    pub spec: JointSpec,
}

/// Un couplage d'une assembly, créé avec ses joints (ADR-188 D1, D3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AssemblyCoupling {
    /// Son rang dans la definition.
    pub index: u16,
    /// Son type.
    pub kind: crate::joint::CouplingKind,
    /// Le rang du premier joint parmi ceux de l'assembly : une rotation.
    pub joint_a: u16,
    /// Le rang du second : une rotation (`Gear`) ou une translation (`Rack`).
    pub joint_b: u16,
    /// Le rapport.
    pub ratio: f32,
}

/// L'état d'un corps d'assembly que sa sauvegarde a gardé (ADR-153 D3) : sa pose monde et ses
/// vitesses monde.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SavedBody {
    /// Position monde, en blocs.
    pub position: DVec3,
    /// Rotation, unitaire.
    pub rotation: Quat,
    /// Vitesse linéaire monde, en m/s.
    pub linear: Vec3,
    /// Vitesse angulaire monde, en rad/s.
    pub angular: Vec3,
}

/// L'état d'un joint d'assembly que sa sauvegarde a gardé (ADR-153 D3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SavedJoint {
    /// Le joint est rompu.
    pub broken: bool,
    /// Désalignement de son ancrage, en blocs ; `0` ne grippe pas.
    pub misalignment: f32,
}

/// La simulation d'une grappe (ADR-207 D1) : son monde, qui porte son origine flottante (R-462).
struct DimensionSim {
    world: PhysicsWorld,
}

/// La clé d'une grappe : sa dimension, puis son identifiant stable dans la dimension (ADR-207 D1). Les grappes se
/// parcourent dans cet ordre (C-16, R-1020).
pub type ClusterKey = (u64, u32);

/// Ce qu'on peut lire d'une grappe (ADR-207 D1, D6) : sa clé, son origine, son nombre de corps d'assemblies et son
/// étendue, la plus grande distance d'un corps éveillé d'assembly à son origine, en blocs.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ClusterInfo {
    /// La dimension.
    pub dimension: u64,
    /// L'identifiant de la grappe dans sa dimension.
    pub cluster: u32,
    /// L'origine flottante de son monde.
    pub origin: DVec3,
    /// Le nombre de corps de ses assemblies.
    pub bodies: usize,
    /// La plus grande distance d'un corps d'assembly à l'origine, en blocs ; zéro sans corps.
    pub reach: f64,
}

/// L'hystérésis de la séparation (ADR-207 D1) : deux membres d'une même grappe ne se séparent qu'au-delà de la distance
/// de fusion plus elle, en blocs. Valeur de départ, non mesurée.
pub const CLUSTER_HYSTERESIS: f64 = 64.0;

/// Une tuile de collision gardée par le pilote, par dimension (ADR-207 D1) : ses colliders déjà découpés, ses boîtes pour
/// le crochet des faces enfouies et les matériaux de ses cellules, et la grappe où elle est posée.
#[derive(Debug, Clone)]
struct StoredTile {
    colliders: Vec<BodyCollider>,
    solids: Option<Vec<[f32; 6]>>,
    cells: Option<CellMaterials>,
    posed: Option<(u32, BodyId)>,
}

/// Les volumes de fluide d'une section gardés par le pilote, en coordonnées du monde, chacun avec sa masse volumique
/// (ADR-213 D3), et la grappe où ils sont posés.
#[derive(Debug, Clone)]
struct StoredFluid {
    boxes: Vec<(DVec3, DVec3, f32)>,
    posed: Option<u32>,
}

/// Un nœud de la formation des grappes (ADR-207 D1) : une assembly ou un joueur.
#[derive(Debug, Clone, Copy)]
struct ClusterNode {
    position: DVec3,
    /// La grappe où il est ; `None` pour un joueur loin de toute assembly.
    cluster: Option<u32>,
    /// Il relie : une assembly éveillée, un joueur. Une assembly endormie se rattache sans relier deux autres nœuds.
    links: bool,
    /// L'assembly, `None` pour un joueur.
    assembly: Option<Handle>,
}

/// Union-find à chemins compressés, sur des indices.
fn find(parents: &mut [usize], mut node: usize) -> usize {
    while parents[node] != node {
        parents[node] = parents[parents[node]];
        node = parents[node];
    }
    node
}

/// Réunit deux ensembles : le plus petit indice est la racine, ce qui rend le résultat indépendant de l'ordre des unions.
fn union(parents: &mut [usize], a: usize, b: usize) {
    let (ra, rb) = (find(parents, a), find(parents, b));
    if ra != rb {
        let (low, high) = if ra < rb { (ra, rb) } else { (rb, ra) };
        parents[high] = low;
    }
}

/// L'origine qu'un monde prend pour un contenu au point du monde `anchor` (ADR-207 D2) : le coin de la section 16³
/// qui le contient. Une origine multiple de 16 garde les sections entières en local, et `monde − origine` se calcule
/// sans perte en `f64` avant l'arrondi en `f32`.
#[must_use]
pub fn section_origin(anchor: DVec3) -> DVec3 {
    (anchor / 16.0).floor() * 16.0
}

/// Le coin d'une section 16³ en coordonnées du monde : `section × 16`.
fn section_corner(section: [i32; 3]) -> DVec3 {
    DVec3::new(
        f64::from(section[0]) * 16.0,
        f64::from(section[1]) * 16.0,
        f64::from(section[2]) * 16.0,
    )
}

/// Le centre de la zone d'une dimension (ADR-207 D1, une seule grappe en tranche 1) : celui de la boîte qui englobe
/// ses observateurs du tick et les corps éveillés de ses assemblies, en coordonnées du monde ; `None` si elle n'a ni
/// l'un ni l'autre.
fn zone_center(observers: &[DVec3], bodies: &[DVec3]) -> Option<DVec3> {
    let mut points = observers.iter().chain(bodies).filter(|p| p.is_finite());
    let first = *points.next()?;
    let (min, max) = points.fold((first, first), |(min, max), p| (min.min(*p), max.max(*p)));
    Some((min + max) * 0.5)
}

/// Réglages du pilote, lus de la configuration reçue par IF-01 (ADR-123 §1).
///
/// Tout monde naît de ces réglages — et non des défauts de la fiche — si bien qu'un
/// administrateur qui change `sim.fixed_dt` ou `physics.gravity` les voit appliqués.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SimSettings {
    /// Pas fixe, sous-pas, gravité par défaut (R-611), solveur, sommeil.
    pub physics: PhysicsConfig,
    /// `physics.contact_event_threshold`, en N·s (R-1012).
    pub contact_event_threshold: f32,
    /// `physics.max_events_per_tick` (R-1011).
    pub max_events_per_tick: usize,
    /// `physics.wake_max_per_body` (ADR-214 D8, CAP-90).
    pub wake_max_per_body: usize,
    /// `sim.simulation_radius`, en blocs (R-612).
    pub simulation_radius: f32,
    /// `budgets.max_active_bodies` (R-613).
    pub max_active_bodies: usize,
    /// `budgets.sim_ns_per_tick`, en nanosecondes : le budget de FM-21.
    pub sim_budget_ns: u64,
    /// Le solveur d'impacts (`damage.*`, ADR-235).
    pub impacts: crate::ImpactSettings,
    /// La chaîne de dommage (`damage.*`, `budgets.damage_ns_per_tick`, ADR-236).
    pub damage: crate::damage::DamageSettings,
}

impl Default for SimSettings {
    /// Les défauts de l'ANNEXE A.3.
    fn default() -> Self {
        Self {
            physics: PhysicsConfig::default(),
            contact_event_threshold: 0.5,
            max_events_per_tick: 4096,
            wake_max_per_body: 4,
            simulation_radius: 128.0,
            max_active_bodies: 2048,
            sim_budget_ns: 3_000_000,
            impacts: crate::ImpactSettings::default(),
            damage: crate::damage::DamageSettings::default(),
        }
    }
}

/// Environnement d'une dimension (§10.6, R-611) : gravité, vent, fluide plat.
///
/// Gardé par le pilote, hors du monde : il survit à la destruction d'un monde vide
/// (R-610) et s'applique à sa recréation (ADR-123 §1).
#[derive(Debug, Clone, Copy, PartialEq)]
struct DimensionEnv {
    gravity: Vec3,
    wind: Vec3,
    fluid: Option<FluidEnvironment>,
    /// L'air déclaré (ADR-214 D1) ; sans, l'air standard partout.
    air: Option<AirEnvironment>,
    /// Les rafales (ADR-214 D2) ; sans, aucune.
    gusts: Option<Gusts>,
}

/// Une force et un couple qu'un contrôleur pose sur un corps pour le prochain pas (`SET_BODY_FORCES`, ADR-204 D7).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BodyPush {
    /// Le rang du corps dans `bodies` de la definition ; [`ax_model::dm::commands::ROOT_BODY`] pour le corps racine.
    pub body: u16,
    /// Vrai : la force et le couple sont dans le repère du corps et tournent avec lui à chaque sous-pas ; faux : fixes
    /// dans le monde.
    pub local: bool,
    /// La force, en N.
    pub force: Vec3,
    /// Son point d'application dans le repère du corps ; au centre de masse sans.
    pub point: Option<Vec3>,
    /// Le couple, en N·m.
    pub torque: Vec3,
}

/// Vrai pour un rang qui désigne le corps racine : [`ax_model::dm::commands::ROOT_BODY`] ou 0 (ADR-204 D7).
fn is_root_rank(body: u16) -> bool {
    body == ax_model::dm::commands::ROOT_BODY || body == 0
}

/// Clé de routage d'un handle : génération en poids fort, index en poids faible.
pub(crate) fn handle_key(handle: Handle) -> u64 {
    (u64::from(handle.generation) << 32) | u64::from(handle.index)
}

/// Ce que le jugement de l'échelle des distances retient d'une grappe (ADR-207 D5, A178) : sa clé, le départ de chaque
/// assembly avant le pas, et la distance du plus proche voisin hors de la grappe de chaque ensemble jugé.
type ScaleJudgment = (ClusterKey, Vec<(Handle, Vec3)>, BTreeMap<u64, f32>);

/// Les axes que `SET_LEG_COMMAND` pose à un marcheur (ADR-219 D3, D9) : le pas de côté et la hauteur, toujours ; l'avance et le
/// virage, seulement quand une source les mène à la place du conducteur.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LegAxes {
    /// Le pas de côté voulu, dans [-1, 1].
    pub strafe: f32,
    /// La hauteur du corps voulue, dans [-1, 1].
    pub height: f32,
    /// L'avance voulue, à la place de celle du conducteur.
    pub forward: Option<f32>,
    /// Le virage voulu, à la place de celui du conducteur.
    pub turn: Option<f32>,
}

/// Pilote de simulation : un monde physique par dimension (R-610).
///
/// Tient aussi le routage d'un handle d'assembly vers ses corps et sa dimension,
/// pour appliquer les commandes de `SimIn` (ADR-114) qui ciblent un handle.
pub struct SimDriver {
    /// Les grappes de chaque dimension (ADR-207 D1, R-610), dans l'ordre de leurs clés.
    dimensions: BTreeMap<ClusterKey, DimensionSim>,
    /// L'identifiant de la prochaine grappe de chaque dimension : jamais réutilisé.
    next_cluster: BTreeMap<u64, u32>,
    /// Le compteur de rangs de naissance de chaque dimension, commun à ses grappes (R-613).
    birth_clocks: BTreeMap<u64, BirthClock>,
    /// handle → (grappe, corps), le corps racine d'abord (ADR-151 D2). Consultée par
    /// clé, jamais itérée (R-1020).
    routes: BTreeMap<u64, (ClusterKey, Vec<BodyId>)>,
    /// handle → masse déclarée de l'assembly (`physics.mass`), base du paramètre `mass` (ADR-167 D6), qu'elle ait un
    /// corps ou plusieurs. Consultée par clé, jamais itérée (R-1020).
    assembly_masses: BTreeMap<u64, f32>,
    /// (dimension, section 16³) → tuile de collision monde (C-38), gardée par dimension et posée dans une grappe
    /// (ADR-207 D1). Ordonnée : parcours déterministe (R-1020).
    tiles: BTreeMap<(u64, [i32; 3]), StoredTile>,
    /// (dimension, section 16³) → volumes de fluide (C-38, R-642), gardés de même.
    fluids: BTreeMap<(u64, [i32; 3]), StoredFluid>,
    /// Table des matériaux de la session (DM-07, ADR-149), reçue par `SET_PHYSICS_MATERIALS`.
    materials: MaterialTable,
    /// Réglages dont naît tout monde (IF-01, ADR-123 §1).
    settings: SimSettings,
    /// Environnement de chaque dimension réglée par `SET_DIMENSION_ENV`, gardé hors
    /// du monde pour survivre à sa destruction (R-610).
    envs: BTreeMap<u64, DimensionEnv>,
    /// L'échelle des distances de chaque dimension réglée (ADR-207 D5) : gardée par le pilote, comme l'environnement.
    scales: BTreeMap<u64, DistanceScale>,
    /// Le relief des chunks chargés de chaque dimension (`SET_TERRAIN_COLUMNS`, ADR-207 D5, A178) : ce que l'échelle des
    /// distances juge proche sans tuile posée.
    reliefs: BTreeMap<u64, crate::terrain::TerrainRelief>,
    /// Le dernier tick du serveur de chaque dimension (`SET_ENV_CLOCK`, ADR-214 D2) : l'horloge des rafales d'un monde neuf.
    env_clocks: BTreeMap<u64, u64>,
    /// Les zones d'environnement de chaque dimension (`SET_ENV_ZONES`, ADR-214 D3), gardées pour ses grappes à naître.
    env_zones: BTreeMap<u64, Vec<crate::zones::EnvironmentZone>>,
    /// Les trois multiplicateurs de dégâts de chaque dimension réglée : bosses, santé, arrachement (ADR-243 D4).
    damage_scales: BTreeMap<u64, [f32; 3]>,
    /// Observateurs du tick : positions monde finies des joueurs de chaque dimension
    /// (ADR-123 §2). État par tick, remis à zéro par [`begin_tick`](Self::begin_tick).
    observers: BTreeMap<u64, Vec<DVec3>>,
    /// Proxies d'entités vanilla déclarés pour le tick, par dimension (ADR-123 §5). État par
    /// tick, appliqué aux mondes par [`sync_entity_proxies`](Self::sync_entity_proxies).
    proxy_declarations: BTreeMap<u64, Vec<EntityProxy>>,
    /// Compteurs cumulés des mondes détruits (R-610), gardés dans les totaux : ils ne se
    /// perdent pas avec leur monde.
    retired: WorldCounters,
    /// Gouverneur FM-21 : la dégradation de la simulation sous surcharge (§25.5, §25.6).
    governor: Governor,
    /// Le rôle de tous les mondes, présents et à venir (R-662, ADR-168 D1), posé par `SET_SIM_MODE`.
    mode: SimMode,
    /// Retient-on les impacts que C-35 rend à C-42 (ADR-236 D5) : posé sur tout monde, d'aujourd'hui ou à naître.
    deform_handoff: bool,
    /// Le tick en cours rejoue un pas déjà joué (ADR-207 D4) : le monde prédit ne se rebase pas.
    replaying: bool,
    /// Les assemblies dont chaque collecte exporte l'état complet (ADR-168 D1, `SET_STATE_EXPORT`), avec le statut de
    /// leur dernière restauration. Consultée par clé, parcourue dans l'ordre des clés (R-1020).
    exports: BTreeMap<u64, (Handle, u32)>,
    /// Les voies du monde de chaque dimension (`SET_RAIL_TRACK`, ADR-218 D2), par (dimension, identifiant), posées dans
    /// toutes ses grappes et gardées pour celles qui naîtront.
    rail_tracks: BTreeMap<(u64, u32), StoredRailTrack>,
}

/// Une voie du monde gardée par le pilote (ADR-218 D2) : l'origine de son repère, en coordonnées du monde, la voie dans ce
/// repère et le genre de chaque segment.
#[derive(Debug, Clone)]
struct StoredRailTrack {
    origin: DVec3,
    track: ax_vehicle::rail::RailTrack,
    kinds: Vec<u8>,
    sections: Vec<crate::world::RailSection>,
    controls: crate::world::RailControls,
}

/// Un bout de voie du monde reçu par `SET_RAIL_TRACK` : position du monde, tangente, haut, genre du segment qui en part.
pub type WorldRailEnd = (DVec3, Vec3, Vec3, u8);

impl Default for SimDriver {
    /// Un pilote aux réglages par défaut de l'annexe A.3.
    fn default() -> Self {
        Self::with_settings(SimSettings::default())
    }
}

impl std::fmt::Debug for SimDriver {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        // Les mondes `rapier` ne sont pas `Debug` ; on n'expose que leur nombre.
        f.debug_struct("SimDriver")
            .field("dimensions", &self.dimensions.len())
            .field("routes", &self.routes.len())
            .field("tiles", &self.tiles.len())
            .finish()
    }
}

impl SimDriver {
    /// Crée un pilote sans aucune dimension, aux réglages par défaut de l'annexe A.3.
    #[must_use]
    pub fn new() -> Self {
        Self::default()
    }

    /// Crée un pilote sans aucune dimension, dont tout monde naîtra de `settings`
    /// (configuration reçue par IF-01, ADR-123 §1).
    #[must_use]
    pub fn with_settings(settings: SimSettings) -> Self {
        Self {
            dimensions: BTreeMap::new(),
            next_cluster: BTreeMap::new(),
            birth_clocks: BTreeMap::new(),
            routes: BTreeMap::new(),
            assembly_masses: BTreeMap::new(),
            tiles: BTreeMap::new(),
            fluids: BTreeMap::new(),
            materials: MaterialTable::default(),
            settings,
            envs: BTreeMap::new(),
            scales: BTreeMap::new(),
            reliefs: BTreeMap::new(),
            env_clocks: BTreeMap::new(),
            env_zones: BTreeMap::new(),
            damage_scales: BTreeMap::new(),
            observers: BTreeMap::new(),
            proxy_declarations: BTreeMap::new(),
            retired: WorldCounters::default(),
            governor: Governor::new(settings.sim_budget_ns),
            mode: SimMode::Server,
            deform_handoff: false,
            replaying: false,
            exports: BTreeMap::new(),
            rail_tracks: BTreeMap::new(),
        }
    }

    /// Repart d'une simulation vide, celle d'un serveur neuf (R-2286, ADR-251) : grappes, corps, tuiles, fluides, voies,
    /// environnements, exports et palier de dégradation. Restent les réglages, la table des matériaux et les compteurs cumulés.
    pub fn reset(&mut self) {
        let dimensions: BTreeSet<u64> = self.dimensions.keys().map(|key| key.0).collect();
        for dimension in dimensions {
            self.remove_dimension(dimension);
        }
        let old = std::mem::replace(self, Self::with_settings(self.settings));
        self.materials = old.materials;
        self.retired = old.retired;
    }

    /// Applique `SET_STATE_EXPORT` (ADR-168 D1) : demande, ou cesse de demander, l'export de l'état complet d'une
    /// assembly à chaque collecte.
    pub fn apply_set_state_export(&mut self, handle: Handle, enabled: bool) {
        if enabled {
            self.exports
                .entry(handle_key(handle))
                .or_insert((handle, ax_model::dm::state::state_status::OK));
        } else {
            self.exports.remove(&handle_key(handle));
        }
    }

    /// Applique `SET_ASSEMBLY_STATE` (ADR-168 D1, R-1682) : restaure l'état complet d'une assembly vivante. Un refus
    /// ne change rien ; il se lit au statut de son export suivant, si elle est exportée.
    pub fn apply_set_assembly_state(&mut self, handle: Handle, bytes: &[u8]) -> bool {
        use crate::world::state::StateError;
        use ax_model::dm::state::state_status;
        let status = match self.import_assembly_state(handle, bytes) {
            Ok(()) => return true,
            Err(StateError::Length) => state_status::LENGTH,
            Err(StateError::Version(_)) => state_status::VERSION,
            Err(StateError::TooLarge) => state_status::TOO_LARGE,
            Err(StateError::NotFinite) => state_status::NOT_FINITE,
            Err(StateError::Rotation) => state_status::ROTATION,
            Err(StateError::UnknownAssembly) => state_status::UNKNOWN_ASSEMBLY,
            Err(StateError::Mismatch) => state_status::MISMATCH,
            Err(StateError::Irreconcilable) => state_status::IRRECONCILABLE,
        };
        if let Some(entry) = self.exports.get_mut(&handle_key(handle)) {
            entry.1 = status;
        }
        false
    }

    /// L'état complet de chaque assembly exportée (ADR-168 D1), dans l'ordre des clés, avec le statut de sa dernière
    /// restauration, que la lecture remet à zéro. Une assembly qui n'existe plus est passée.
    pub fn exported_states(&mut self) -> Vec<ax_model::dm::state::AssemblyStateReport> {
        let handles: Vec<(u64, Handle, u32)> = self
            .exports
            .iter()
            .map(|(key, (handle, status))| (*key, *handle, *status))
            .collect();
        let mut out = Vec::with_capacity(handles.len());
        for (key, handle, status) in handles {
            if let Some(bytes) = self.export_assembly_state(handle) {
                out.push(ax_model::dm::state::AssemblyStateReport {
                    handle,
                    status,
                    bytes,
                });
            }
            if let Some(entry) = self.exports.get_mut(&key) {
                entry.1 = ax_model::dm::state::state_status::OK;
            }
        }
        out
    }

    /// Fixe le rôle de tous les mondes, ceux d'aujourd'hui et ceux qui naîtront (R-662, ADR-168
    /// D1) : `ClientPredicted` pour le monde prédit d'un client.
    pub fn set_mode(&mut self, mode: SimMode) {
        self.mode = mode;
        for sim in self.dimensions.values_mut() {
            sim.world.set_mode(mode);
        }
    }

    /// Demande à tout monde de retenir les impacts répartis par C-35, pour [`take_deform_impacts`](Self::take_deform_impacts)
    /// (ADR-236 D5) ; sans lui, rien ne s'amasse.
    pub fn set_deform_handoff(&mut self, keep: bool) {
        self.deform_handoff = keep;
        for sim in self.dimensions.values_mut() {
            sim.world.set_deform_handoff(keep);
        }
    }

    /// Le rôle des mondes (R-662).
    #[must_use]
    pub fn mode(&self) -> SimMode {
        self.mode
    }

    /// Réglages dont naît tout monde.
    #[must_use]
    pub fn settings(&self) -> &SimSettings {
        &self.settings
    }

    /// Construit le monde d'une dimension : réglages du pilote, puis environnement de
    /// la dimension s'il a été réglé — gravité de `physics.gravity` sinon (R-611).
    fn build_world(&self, dimension: u64) -> PhysicsWorld {
        let mut world = PhysicsWorld::new(self.settings.physics);
        world.set_mode(self.mode);
        world.set_contact_event_threshold(self.settings.contact_event_threshold);
        world.set_max_events_per_tick(self.settings.max_events_per_tick);
        world.set_wake_max_per_body(self.settings.wake_max_per_body);
        world.set_impact_settings(self.settings.impacts);
        world.set_damage_settings(self.settings.damage);
        if let Some(scales) = self.damage_scales.get(&dimension) {
            world.set_damage_scales(*scales);
        }
        world.set_deform_handoff(self.deform_handoff);
        world.set_impact_materials(&self.materials);
        world.set_degraded_solver(self.governor.level() >= DegradationLevel::Degraded1);
        if let Some(env) = self.envs.get(&dimension) {
            world.set_gravity(env.gravity);
            world.set_wind(env.wind);
            world.set_fluid(env.fluid);
            world.set_air(env.air);
            world.set_gusts(env.gusts);
        }
        if let Some(tick) = self.env_clocks.get(&dimension) {
            world.set_env_clock(*tick);
        }
        if let Some(zones) = self.env_zones.get(&dimension) {
            world.set_zones(zones.clone());
        }
        if let Some(scale) = self.scales.get(&dimension) {
            world.set_distance_scale(*scale);
        }
        self.pose_rail_tracks(dimension, &mut world);
        world
    }

    /// Pose dans un monde neuf les voies gardées de sa dimension (ADR-218 D2).
    fn pose_rail_tracks(&self, dimension: u64, world: &mut PhysicsWorld) {
        for ((_, id), stored) in self
            .rail_tracks
            .range((dimension, 0)..=(dimension, u32::MAX))
        {
            let id = crate::world::RailTrackId(*id);
            if world
                .set_world_rail_track(
                    id,
                    stored.origin,
                    stored.track.clone(),
                    stored.kinds.clone(),
                )
                .is_ok()
            {
                let _ = world.set_rail_sections(id, stored.sections.clone());
                world.set_rail_controls(id, stored.controls);
            }
        }
    }

    /// Pose ou remplace la voie `id` d'une dimension (`SET_RAIL_TRACK`, ADR-218 D2). Une voie du monde (`owner` vide)
    /// se pose dans toutes ses grappes et se garde pour celles qui naîtront ; une voie de modèle (tranche 3) est portée
    /// par le corps de rang `owner.1` de l'assembly `owner.0`, ses bouts au repère de ce corps, et vit dans la grappe de
    /// cette assembly. Les bouts sont dans l'ordre de parcours ; une voie fermée revient au premier. Ses sections
    /// commandées vont d'un bout à un autre. Faux, sans rien changer, si la voie ne se construit pas (un segment refusé,
    /// trop peu de bouts, un identifiant au moins `2³¹`, un genre inconnu, une section invalide, un corps absent).
    pub fn set_rail_track(
        &mut self,
        dimension: u64,
        id: u32,
        ends: &[WorldRailEnd],
        closed: bool,
        owner: Option<(Handle, u16)>,
        sections: &[ax_model::dm::commands::RailSectionDesc],
    ) -> bool {
        use ax_vehicle::rail::{RailEnd, RailSegment, RailTrack};
        if ends.len() < 2
            || id >= crate::world::AUTO_TRACK_BASE
            || ends.iter().any(|end| !end.0.is_finite())
        {
            return false;
        }
        // Le repère d'une voie du monde : son premier bout, ramené au bloc ; chaque point y est un `f32` proche de zéro.
        // Celui d'une voie de modèle : son corps.
        let origin = if owner.is_some() {
            DVec3::ZERO
        } else {
            ends[0].0.floor()
        };
        let local = |end: &WorldRailEnd| RailEnd {
            position: (end.0 - origin).as_vec3(),
            tangent: end.1,
            up: end.2,
        };
        let count = if closed { ends.len() } else { ends.len() - 1 };
        let mut segments = Vec::with_capacity(count);
        let mut kinds = Vec::with_capacity(count);
        for rank in 0..count {
            let next = (rank + 1) % ends.len();
            let Ok(segment) = RailSegment::new(local(&ends[rank]), local(&ends[next])) else {
                return false;
            };
            segments.push(segment);
            kinds.push(ends[rank].3);
        }
        let Ok(track) = RailTrack::new(segments, closed) else {
            return false;
        };
        let Some(sections) = sections
            .iter()
            .map(|desc| {
                crate::world::RailSection::between(
                    &track,
                    usize::from(desc.from),
                    usize::from(desc.to),
                    desc.kind,
                    desc.speed,
                    desc.force,
                )
            })
            .collect::<Option<Vec<_>>>()
        else {
            return false;
        };
        let track_id = crate::world::RailTrackId(id);
        if let Some((handle, rank)) = owner {
            let Some(sim) = self.handle_sim_mut(dimension, handle) else {
                return false;
            };
            let Some(body) = sim
                .world
                .assembly_bodies(handle)
                .get(usize::from(rank))
                .copied()
            else {
                return false;
            };
            return sim
                .world
                .set_owned_rail_track(track_id, body, track, kinds)
                .and_then(|()| sim.world.set_rail_sections(track_id, sections))
                .is_ok();
        }
        let stored = StoredRailTrack {
            origin,
            track,
            kinds,
            sections,
            controls: crate::world::RailControls::default(),
        };
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            let posed = sim.world.set_world_rail_track(
                track_id,
                stored.origin,
                stored.track.clone(),
                stored.kinds.clone(),
            );
            if posed
                .and_then(|()| {
                    sim.world
                        .set_rail_sections(track_id, stored.sections.clone())
                })
                .is_err()
            {
                return false;
            }
        }
        self.rail_tracks.insert((dimension, id), stored);
        true
    }

    /// Les commandes de la voie `id` d'une dimension (`SET_RAIL_TRACK` avec `CONTROLS`, ADR-218 D6) : ses sections en
    /// marche et ses aiguillages, dans chaque grappe qui la porte. Faux si aucune ne la porte.
    pub fn set_rail_controls(
        &mut self,
        dimension: u64,
        id: u32,
        controls: crate::world::RailControls,
    ) -> bool {
        let track_id = crate::world::RailTrackId(id);
        let mut found = false;
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            found |= sim.world.set_rail_controls(track_id, controls);
        }
        if let Some(stored) = self.rail_tracks.get_mut(&(dimension, id)) {
            stored.controls = controls;
            found = true;
        }
        found
    }

    /// Retire la voie du monde `id` d'une dimension (`REMOVE_RAIL_TRACK`) ; vrai si elle existait.
    pub fn remove_rail_track(&mut self, dimension: u64, id: u32) -> bool {
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            sim.world.remove_rail_track(crate::world::RailTrackId(id));
        }
        self.rail_tracks.remove(&(dimension, id)).is_some()
    }

    /// Le nombre de voies du monde gardées pour une dimension.
    #[must_use]
    pub fn rail_track_count(&self, dimension: u64) -> usize {
        self.rail_tracks
            .range((dimension, 0)..=(dimension, u32::MAX))
            .count()
    }

    /// Fait d'une assembly tout juste créée un véhicule sur rails : ses bogies cherchent leur voie (ADR-218 D3).
    /// `mounts` donne, pour chaque bogie de `rail`, le rang de son corps dans `bodies` et son nœud dans ce corps.
    pub fn attach_rail_bogies(
        &mut self,
        dimension: u64,
        handle: Handle,
        bodies: &[BodyId],
        rail: &ax_model::dm::vehicle::RailDesc,
        mounts: &[(usize, Vec3, Quat)],
    ) -> usize {
        use ax_model::dm::vehicle::{rail_end, rail_retention};
        let specs: Vec<crate::world::BogieSpec> = rail
            .bogies
            .iter()
            .zip(mounts)
            .filter_map(|(bogie, (body, position, rotation))| {
                Some(crate::world::BogieSpec {
                    body: *bodies.get(*body)?,
                    frame: (*position, *rotation),
                    axles: bogie.axles[..usize::from(bogie.axle_count)].to_vec(),
                    height: bogie.height,
                    retention: if bogie.retention == rail_retention::CAPTIVE {
                        crate::world::RailRetention::Captive {
                            break_force: bogie.break_force,
                        }
                    } else {
                        crate::world::RailRetention::Gravity {
                            derail_ratio: bogie.derail_ratio,
                            flange: bogie.flange,
                        }
                    },
                    end: if bogie.end == rail_end::BUFFER {
                        crate::world::TrackEndMode::Buffer
                    } else {
                        crate::world::TrackEndMode::Open
                    },
                    powered: rail.powered,
                    driven: bogie.driven,
                    traction: rail.traction,
                })
            })
            .collect();
        self.handle_sim_mut(dimension, handle)
            .map_or(0, |sim| sim.world.attach_rail_bogies(handle, &specs))
    }

    /// Pose sur la voie les bogies d'une assembly (`PLACE_ON_RAIL`, ADR-218 D5) ; faux sans bogie.
    pub fn place_on_rail(&mut self, handle: Handle) -> bool {
        let Some((key, _)) = self.routes.get(&handle_key(handle)) else {
            return false;
        };
        let key = *key;
        self.dimensions
            .get_mut(&key)
            .is_some_and(|sim| sim.world.place_on_rail(handle))
    }

    /// Fait dérailler les bogies d'une assembly (`DERAIL`, ADR-218 D5) ; faux sans bogie.
    pub fn derail(&mut self, handle: Handle) -> bool {
        let Some((key, _)) = self.routes.get(&handle_key(handle)) else {
            return false;
        };
        let key = *key;
        self.dimensions
            .get_mut(&key)
            .is_some_and(|sim| sim.world.derail_assembly(handle))
    }

    /// Pose l'inverseur de la traction d'une assembly (`SET_RAIL_REVERSE`, ADR-218 D6) ; faux sans bogie moteur.
    pub fn set_rail_reverse(&mut self, handle: Handle, reverse: bool) -> bool {
        let Some((key, _)) = self.routes.get(&handle_key(handle)) else {
            return false;
        };
        let key = *key;
        self.dimensions
            .get_mut(&key)
            .is_some_and(|sim| sim.world.set_rail_reverse(handle, reverse))
    }

    /// La distance de fusion des grappes (ADR-207 D1) : `2 × sim.simulation_radius + 64` blocs. Deux grappes dont des
    /// membres s'approchent en deçà fusionnent ; deux membres d'une grappe s'en séparent au-delà de cette distance plus
    /// [`CLUSTER_HYSTERESIS`].
    #[must_use]
    pub fn merge_distance(&self) -> f64 {
        2.0 * f64::from(self.settings.simulation_radius) + 64.0
    }

    /// Les clés des grappes d'une dimension, dans l'ordre de leurs identifiants.
    #[must_use]
    pub fn cluster_keys(&self, dimension: u64) -> Vec<ClusterKey> {
        self.dimensions
            .range((dimension, 0)..=(dimension, u32::MAX))
            .map(|(key, _)| *key)
            .collect()
    }

    /// La première grappe d'une dimension, celle que rendent [`world_mut`](Self::world_mut) et
    /// [`origin`](Self::origin).
    fn first_cluster(&self, dimension: u64) -> Option<ClusterKey> {
        self.dimensions
            .range((dimension, 0)..=(dimension, u32::MAX))
            .next()
            .map(|(key, _)| *key)
    }

    /// Crée une grappe vide dans une dimension, son monde posé sur `origin` (R-610, ADR-207 D1) ; son identifiant n'a
    /// jamais servi dans la dimension.
    pub(crate) fn new_cluster(&mut self, dimension: u64, origin: DVec3) -> ClusterKey {
        let next = self.next_cluster.entry(dimension).or_insert(0);
        let key = (dimension, *next);
        *next += 1;
        let mut world = self.build_world(dimension);
        world.share_birth_clock(self.birth_clocks.entry(dimension).or_default());
        // Un monde vide n'a rien à translater : seule une origine au-delà de 2²⁸ blocs (hors de tout monde Minecraft)
        // serait refusée, et le monde resterait à zéro.
        let _ = world.rebase(origin);
        self.dimensions.insert(key, DimensionSim { world });
        key
    }

    /// Les corps racines des assemblies des grappes d'une dimension, en coordonnées du monde, avec leur grappe, dans
    /// l'ordre des grappes puis des assemblies.
    fn assembly_nodes(&self, dimension: u64) -> Vec<(DVec3, u32)> {
        let mut nodes = Vec::new();
        for (key, sim) in self
            .dimensions
            .range((dimension, 0)..=(dimension, u32::MAX))
        {
            let origin = sim.world.origin();
            for local in sim.world.assembly_root_positions() {
                nodes.push((origin.to_world(local), key.1));
            }
        }
        nodes
    }

    /// La grappe du nœud le plus proche de `point`, et sa distance ; à égalité, le plus petit identifiant.
    fn nearest_node(nodes: &[(DVec3, u32)], point: DVec3) -> Option<(f64, u32)> {
        nodes
            .iter()
            .map(|(position, cluster)| (position.distance(point), *cluster))
            .min_by(|a, b| a.0.total_cmp(&b.0).then(a.1.cmp(&b.1)))
    }

    /// La grappe qui reçoit un contenu au point du monde `anchor` (ADR-207 D1), créée au premier besoin (R-610).
    ///
    /// - Au client prédit, la seule grappe de la dimension : son monde ne se sépare pas avant la tranche 3.
    /// - Une assembly va dans la grappe d'une assembly à moins de la distance de fusion, la plus proche ; à défaut dans
    ///   une grappe sans assembly dont le monde est vide ou dont l'origine est à moins de 1 024 blocs d'elle (celle qui
    ///   porte les tuiles d'ici) ; à défaut dans une grappe neuve, son origine au coin de la section du contenu.
    /// - Une tuile ou un volume de fluide va dans la grappe de l'assembly la plus proche, sans limite ; à défaut dans la
    ///   première grappe de la dimension, neuve s'il n'y en a pas.
    ///
    /// Tant que son monde est **vide** (ni corps ni volume de fluide), l'origine d'une grappe suit son premier contenu
    /// (ADR-207 D2, précision de la tranche 1) : à plus de 1 024 blocs d'elle, elle se pose au coin de sa section, ce
    /// qui ne déplace rien. Le contenu se convertit donc en local sans l'arrondi d'un `f32` loin de l'origine. Un monde
    /// occupé ne se rebase qu'entre deux ticks ([`rebase_where_needed`](Self::rebase_where_needed)).
    fn cluster_for(&mut self, dimension: u64, anchor: DVec3, assembly: bool) -> ClusterKey {
        let key = self.choose_cluster(dimension, anchor, assembly);
        if let Some(sim) = self.dimensions.get_mut(&key) {
            let origin = sim.world.origin();
            if anchor.is_finite()
                && sim.world.body_count() == 0
                && sim.world.fluid_volume_count() == 0
                && origin.needs_rebase(origin.to_local(anchor))
            {
                let _ = sim.world.rebase(section_origin(anchor));
            }
        }
        key
    }

    /// Le choix de [`cluster_for`](Self::cluster_for), sans la naissance sur le premier contenu.
    fn choose_cluster(&mut self, dimension: u64, anchor: DVec3, assembly: bool) -> ClusterKey {
        let first = self.first_cluster(dimension);
        if self.mode != SimMode::Server || !anchor.is_finite() {
            return first.unwrap_or_else(|| self.new_cluster(dimension, DVec3::ZERO));
        }
        let nodes = self.assembly_nodes(dimension);
        let nearest = Self::nearest_node(&nodes, anchor);
        if !assembly {
            return match (nearest, first) {
                (Some((_, cluster)), _) => (dimension, cluster),
                (None, Some(first)) => first,
                (None, None) => self.new_cluster(dimension, section_origin(anchor)),
            };
        }
        if let Some((distance, cluster)) = nearest {
            if distance < self.merge_distance() {
                return (dimension, cluster);
            }
        }
        let holder = self.cluster_keys(dimension).into_iter().find(|key| {
            let world = &self.dimensions[key].world;
            world.assembly_body_count() == 0
                && (world.body_count() == 0 && world.fluid_volume_count() == 0
                    || !world.origin().needs_rebase(world.origin().to_local(anchor)))
        });
        holder.unwrap_or_else(|| self.new_cluster(dimension, section_origin(anchor)))
    }

    /// Rend le monde d'une dimension, en le créant au premier besoin (R-610).
    ///
    /// `config` et `origin` ne servent qu'à la création — le monde neuf, vide, prend `origin` sans rien déplacer :
    /// sur une dimension déjà ouverte, le monde de sa première grappe est rendu tel quel.
    ///
    /// # Panics
    /// Si `origin` n'est pas un `f32` exact (au-delà de 2²⁸ blocs) : une origine d'essai l'est toujours.
    pub fn world_or_create(
        &mut self,
        dimension: u64,
        config: PhysicsConfig,
        origin: FloatingOrigin,
    ) -> &mut PhysicsWorld {
        let key = match self.first_cluster(dimension) {
            Some(key) => key,
            None => {
                let next = self.next_cluster.entry(dimension).or_insert(0);
                let key = (dimension, *next);
                *next += 1;
                let mut world = PhysicsWorld::new(config);
                world.set_mode(self.mode);
                world.share_birth_clock(self.birth_clocks.entry(dimension).or_default());
                world
                    .rebase(origin.origin())
                    .expect("un monde vide se pose sur toute origine exacte");
                self.pose_rail_tracks(dimension, &mut world);
                self.dimensions.insert(key, DimensionSim { world });
                key
            }
        };
        &mut self
            .dimensions
            .get_mut(&key)
            .expect("la grappe existe")
            .world
    }

    /// Rend le monde de la première grappe d'une dimension existante, ou `None`.
    #[must_use]
    pub fn world_mut(&mut self, dimension: u64) -> Option<&mut PhysicsWorld> {
        let key = self.first_cluster(dimension)?;
        self.dimensions.get_mut(&key).map(|sim| &mut sim.world)
    }

    /// Rend le monde d'une grappe, ou `None`.
    #[must_use]
    pub fn cluster_world(&self, key: ClusterKey) -> Option<&PhysicsWorld> {
        self.dimensions.get(&key).map(|sim| &sim.world)
    }

    /// Rend le monde d'une grappe, ou `None`.
    #[must_use]
    pub fn cluster_world_mut(&mut self, key: ClusterKey) -> Option<&mut PhysicsWorld> {
        self.dimensions.get_mut(&key).map(|sim| &mut sim.world)
    }

    /// La grappe où vit une assembly (ADR-207 D1), ou `None`.
    #[must_use]
    pub fn assembly_cluster(&self, handle: Handle) -> Option<ClusterKey> {
        self.routes.get(&handle_key(handle)).map(|(key, _)| *key)
    }

    /// Ce qu'on peut lire de chaque grappe, dans l'ordre de leurs clés (ADR-207 D6).
    #[must_use]
    pub fn clusters(&self) -> Vec<ClusterInfo> {
        self.dimensions
            .iter()
            .map(|(key, sim)| ClusterInfo {
                dimension: key.0,
                cluster: key.1,
                origin: sim.world.origin().origin(),
                bodies: sim.world.assembly_body_count(),
                reach: sim
                    .world
                    .assembly_body_positions()
                    .into_iter()
                    .map(|local| f64::from(local.length()))
                    .fold(0.0, f64::max),
            })
            .collect()
    }

    /// Les assemblies d'une dimension et la grappe de chacune, dans l'ordre de leurs handles (ADR-207 D6).
    #[must_use]
    pub fn assembly_clusters(&self, dimension: u64) -> Vec<(Handle, u32)> {
        self.routes
            .iter()
            .filter(|(_, (key, _))| key.0 == dimension)
            .map(|(raw, (key, _))| {
                let index = u32::try_from(raw & u64::from(u32::MAX)).unwrap_or(u32::MAX);
                let generation = u32::try_from(raw >> 32).unwrap_or(u32::MAX);
                (Handle::new(index, generation), key.1)
            })
            .collect()
    }

    /// L'origine flottante du monde de la première grappe d'une dimension, ou `None` si elle n'en a pas (R-462).
    #[must_use]
    pub fn origin(&self, dimension: u64) -> Option<FloatingOrigin> {
        let key = self.first_cluster(dimension)?;
        self.dimensions.get(&key).map(|sim| sim.world.origin())
    }

    /// Rebase le monde de la première grappe d'une dimension sur `origin` (ADR-207 D2) : tout son état local est
    /// translaté, aucune position du monde ne bouge au-delà de l'arrondi de sa nouvelle coordonnée locale. Rend
    /// `Ok(false)` pour une dimension sans monde.
    ///
    /// # Errors
    /// [`RebaseError`] du monde ; rien n'a alors changé.
    pub fn rebase_dimension(&mut self, dimension: u64, origin: DVec3) -> Result<bool, RebaseError> {
        let Some(key) = self.first_cluster(dimension) else {
            return Ok(false);
        };
        match self.dimensions.get_mut(&key) {
            Some(sim) => sim.world.rebase(origin).map(|()| true),
            None => Ok(false),
        }
    }

    /// La grappe de chaque observateur d'une dimension (ADR-207 D1) : celle de l'assembly la plus proche à moins de la
    /// distance de fusion plus l'hystérésis ; `None` loin de toute assembly. Une dimension sans assembly met tous ses
    /// observateurs dans sa première grappe.
    fn observer_clusters(
        &self,
        dimension: u64,
        nodes: &[(DVec3, u32)],
    ) -> Vec<(DVec3, Option<u32>)> {
        let observers = self
            .observers
            .get(&dimension)
            .map_or(&[][..], Vec::as_slice);
        let first = self.first_cluster(dimension).map(|key| key.1);
        let reach = self.merge_distance() + CLUSTER_HYSTERESIS;
        observers
            .iter()
            .map(|observer| {
                let cluster = if nodes.is_empty() {
                    first
                } else {
                    Self::nearest_node(nodes, *observer)
                        .filter(|(distance, _)| *distance <= reach)
                        .map(|(_, cluster)| cluster)
                };
                (*observer, cluster)
            })
            .collect()
    }

    /// Rebase chaque grappe dont la zone s'est écartée de plus de 1 024 blocs de son origine (R-462, ADR-207 D2) :
    /// la nouvelle origine est le coin de la section qui contient le centre de la zone (ses observateurs du tick, les
    /// corps éveillés de ses assemblies). À appeler entre deux ticks, après la récolte de `SIM_OUT` et la gestion des
    /// grappes ; rend le nombre de grappes rebasées.
    ///
    /// Au serveur et au monde prédit d'un client (`ClientPredicted`, ADR-207 D4) : une grappe comme une autre, autour du
    /// joueur local. Jamais pendant un rejeu : un tick marqué par [`mark_replay`](Self::mark_replay) ne rebase pas, le
    /// pas en direct qui suit le fait — un rejeu rejoue des pas depuis l'état du serveur, et l'origine qu'il a prise ne
    /// doit pas changer sous lui. Un client qui n'intègre rien (`Client`) n'a rien à rebaser.
    pub fn rebase_where_needed(&mut self) -> usize {
        if self.replaying || !matches!(self.mode, SimMode::Server | SimMode::ClientPredicted) {
            return 0;
        }
        let dimensions: BTreeSet<u64> = self.dimensions.keys().map(|key| key.0).collect();
        let mut rebased = 0;
        for dimension in dimensions {
            let nodes = self.assembly_nodes(dimension);
            let observers = self.observer_clusters(dimension, &nodes);
            for key in self.cluster_keys(dimension) {
                let sim = self
                    .dimensions
                    .get_mut(&key)
                    .expect("une grappe de la dimension");
                let origin = sim.world.origin();
                let bodies: Vec<DVec3> = sim
                    .world
                    .awake_assembly_positions()
                    .into_iter()
                    .map(|local| origin.to_world(local))
                    .collect();
                let watched: Vec<DVec3> = observers
                    .iter()
                    .filter(|(_, cluster)| *cluster == Some(key.1))
                    .map(|(position, _)| *position)
                    .collect();
                let Some(center) = zone_center(&watched, &bodies) else {
                    continue;
                };
                if origin.needs_rebase(origin.to_local(center))
                    && sim.world.rebase(section_origin(center)).is_ok()
                {
                    rebased += 1;
                }
            }
        }
        rebased
    }

    /// Détruit les grappes d'une dimension (R-610) ; rend vrai si elle en avait. Leurs compteurs restent dans les
    /// totaux de [`counters`](Self::counters), son environnement, ses tuiles et ses volumes de fluide dans le pilote.
    pub fn remove_dimension(&mut self, dimension: u64) -> bool {
        let keys = self.cluster_keys(dimension);
        for key in &keys {
            self.remove_cluster(*key);
        }
        !keys.is_empty()
    }

    /// Détruit une grappe ; ses tuiles et ses volumes de fluide restent gardés, à reposer.
    fn remove_cluster(&mut self, key: ClusterKey) {
        if let Some(sim) = self.dimensions.remove(&key) {
            self.retired += sim.world.counters();
        }
        let sections = (key.0, [i32::MIN; 3])..=(key.0, [i32::MAX; 3]);
        for tile in self.tiles.range_mut(sections.clone()).map(|(_, tile)| tile) {
            if tile.posed.is_some_and(|(cluster, _)| cluster == key.1) {
                tile.posed = None;
            }
        }
        for fluid in self.fluids.range_mut(sections).map(|(_, fluid)| fluid) {
            if fluid.posed == Some(key.1) {
                fluid.posed = None;
            }
        }
    }

    /// Détruit les mondes devenus sans objet (R-610, ADR-123 §4) : ceux qui ne portent
    /// aucun corps — assembly ni tuile de collision —, aucun volume de fluide, et dont la
    /// dimension n'a aucun observateur ce tick. À appeler en fin de tick, après la récolte.
    ///
    /// L'environnement de la dimension est gardé (ADR-123 §1) : son monde renaîtra au
    /// premier besoin tel qu'il était réglé. Le planificateur Java libère de lui-même les
    /// tuiles d'une dimension sans assembly ; le natif ne détruit donc jamais ce que Java
    /// croit encore posé. Rend le nombre de mondes détruits.
    pub fn release_idle_dimensions(&mut self) -> usize {
        let idle: Vec<ClusterKey> = self
            .dimensions
            .iter()
            .filter(|(key, sim)| {
                !self.observers.contains_key(&key.0)
                    && sim.world.body_count() == 0
                    && sim.world.fluid_volume_count() == 0
            })
            .map(|(&key, _)| key)
            .collect();
        for &key in &idle {
            self.remove_cluster(key);
        }
        idle.len()
    }

    /// Nombre de dimensions qui ont au moins une grappe.
    #[must_use]
    pub fn dimension_count(&self) -> usize {
        self.dimensions
            .keys()
            .map(|key| key.0)
            .collect::<BTreeSet<_>>()
            .len()
    }

    /// Nombre de grappes, toutes dimensions confondues : les mondes physiques (R-610, ADR-207 D1).
    #[must_use]
    pub fn cluster_count(&self) -> usize {
        self.dimensions.len()
    }

    /// Compteurs cumulés de toutes les dimensions, détruites comprises : aucun ne décroît
    /// quand un monde disparaît (R-610).
    #[must_use]
    pub fn counters(&self) -> WorldCounters {
        self.dimensions
            .values()
            .fold(self.retired, |total, sim| total + sim.world.counters())
    }

    /// Pose (ou remplace) la tuile de collision du monde d'une section 16³ (C-38).
    ///
    /// Une tuile est un corps **statique** portant ses boîtes en **compounds statiques**
    /// (fiche 5.30, étape 3) d'au plus 64 boîtes chacun (§10.3), regroupées par voisinage
    /// le long d'une courbe de Morton : une boîte seule reste une boîte. La phase large ne
    /// voit qu'une feuille par paquet — une section pleine en fait 64, et non 4 096. Or
    /// rapier refait tout l'arbre de sa phase large à chaque retrait de collider, en temps
    /// proportionnel à son nombre de feuilles : avec une feuille par bloc, le moindre proxy
    /// retiré coûtait 20 ms (exemple `charge_tuiles`). Les boîtes sont en blocs, **relatives
    /// à l'origine de la section** (`section × 16`) ; leur pose monde en découle, ramenée au
    /// repère local par l'origine flottante de la dimension (créée au besoin, R-610).
    ///
    /// Toutes les boîtes portent le **matériau physique dominant** de la section
    /// (`material`, R-643) : sa friction et sa restitution alimentent la friction des
    /// roues et l'énergie des impacts contre le monde.
    ///
    /// Rend vrai si une tuile a été posée. Une liste vide — ou dont aucune boîte n'est
    /// finie et non dégénérée — **retire** la tuile existante et rend faux : une section
    /// sans collision n'a pas de corps.
    pub fn set_world_tile(
        &mut self,
        dimension: u64,
        section: [i32; 3],
        boxes: &[[f32; 6]],
        material: ContactMaterial,
    ) -> bool {
        self.set_world_tile_palette(
            dimension,
            section,
            boxes,
            &[material],
            &vec![0; boxes.len()],
        )
    }

    /// [`set_world_tile`](Self::set_world_tile) à plusieurs matériaux (ADR-180 D1) : la boîte
    /// de rang `i` porte `palette[ranks[i]]`. Les boîtes d'un même matériau se groupent
    /// ensemble, dans l'ordre de la palette puis de la courbe de Morton : chaque collider garde
    /// un seul matériau, que la roue et les impacts lisent comme avant.
    pub fn set_world_tile_palette(
        &mut self,
        dimension: u64,
        section: [i32; 3],
        boxes: &[[f32; 6]],
        palette: &[ContactMaterial],
        ranks: &[u8],
    ) -> bool {
        // Une tuile est remplacée en bloc : l'ancienne part d'abord.
        self.remove_world_tile(dimension, section);

        let mut parts = Vec::with_capacity(boxes.len());
        // Les boîtes retenues, pour le crochet des faces enfouies (ADR-202).
        let mut solids = Vec::with_capacity(boxes.len());
        for (b, &rank) in boxes.iter().zip(ranks) {
            if usize::from(rank) >= palette.len() {
                continue;
            }
            let half = [
                (b[3] - b[0]) * 0.5,
                (b[4] - b[1]) * 0.5,
                (b[5] - b[2]) * 0.5,
            ];
            // Une boîte dégénérée ou non finie est ignorée, plutôt que de faire
            // refuser toute la tuile (donnée venue du monde, jamais crue sur parole).
            if half.iter().any(|h| !h.is_finite() || *h <= 0.0) {
                continue;
            }
            let center = Vec3::new(
                (b[0] + b[3]) * 0.5,
                (b[1] + b[4]) * 0.5,
                (b[2] + b[5]) * 0.5,
            );
            solids.push(*b);
            parts.push((
                (rank, morton_in_section(center)),
                CompoundPart {
                    translation: center,
                    rotation: Quat::IDENTITY,
                    shape: Shape::Cuboid { half_extents: half },
                },
            ));
        }
        if parts.is_empty() {
            return false;
        }
        // Tri stable : à code égal, l'ordre d'arrivée — le résultat ne dépend que de
        // l'entrée (R-1020). Un matériau, une palette d'une entrée : l'ordre d'avant.
        parts.sort_by_key(|(code, _)| *code);
        let mut colliders = Vec::new();
        for run in parts.chunk_by(|(a, _), (b, _)| a.0 == b.0) {
            for group in run.chunks(MAX_COMPOUND_PARTS) {
                let group: Vec<CompoundPart> = group.iter().map(|(_, part)| part.clone()).collect();
                colliders.push(tile_collider(group, palette[usize::from(run[0].0 .0)]));
            }
        }

        self.store_tile(
            dimension,
            section,
            StoredTile {
                colliders,
                solids: Some(solids),
                cells: None,
                posed: None,
            },
        )
    }

    /// Garde une tuile pour sa dimension et la pose dans la grappe qui doit la porter (ADR-207 D1) ; faux, sans rien
    /// garder, si son monde la refuse.
    fn store_tile(&mut self, dimension: u64, section: [i32; 3], tile: StoredTile) -> bool {
        let key = self.cluster_for(dimension, section_corner(section), false);
        self.tiles.insert((dimension, section), tile);
        if self.pose_tile(dimension, section, key.1) {
            true
        } else {
            self.tiles.remove(&(dimension, section));
            false
        }
    }

    /// Pose une tuile gardée dans une grappe, sans redécouper : ses colliders tels quels, son matériau repris de la table
    /// de la session. Faux si la grappe n'existe pas ou que son monde la refuse.
    fn pose_tile(&mut self, dimension: u64, section: [i32; 3], cluster: u32) -> bool {
        let Some(tile) = self.tiles.get(&(dimension, section)) else {
            return false;
        };
        let colliders: Vec<BodyCollider> = tile
            .colliders
            .iter()
            .map(|collider| BodyCollider {
                material: self.resolve_material(collider.material),
                ..collider.clone()
            })
            .collect();
        let (solids, cells) = (tile.solids.clone(), tile.cells.clone());
        let Some(sim) = self.dimensions.get_mut(&(dimension, cluster)) else {
            return false;
        };
        let local = sim.world.origin().to_local(section_corner(section));
        let Ok(body) = sim
            .world
            .add_assembly(BodyKind::Static, local, Quat::IDENTITY, &colliders)
        else {
            return false;
        };
        sim.world
            .set_collision_groups(body, CollisionGroups::WORLD_TILE);
        if let Some(solids) = solids {
            sim.world.set_world_solids(body, section, solids);
        }
        if let Some(cells) = cells {
            sim.world.set_cell_materials(body, cells);
        }
        if let Some(tile) = self.tiles.get_mut(&(dimension, section)) {
            tile.posed = Some((cluster, body));
        }
        self.wake_vehicles_at_tile((dimension, cluster), section);
        true
    }

    /// Retire une tuile de la grappe qui la porte ; elle reste gardée.
    fn unpose_tile(&mut self, dimension: u64, section: [i32; 3]) {
        let Some((cluster, body)) = self
            .tiles
            .get_mut(&(dimension, section))
            .and_then(|tile| tile.posed.take())
        else {
            return;
        };
        if let Some(sim) = self.dimensions.get_mut(&(dimension, cluster)) {
            sim.world.remove_body(body);
        }
        self.wake_vehicles_at_tile((dimension, cluster), section);
    }

    /// Pose des volumes de fluide gardés dans une grappe, ramenés au repère local de son monde.
    fn pose_fluid(&mut self, dimension: u64, section: [i32; 3], cluster: u32) -> bool {
        let Some(fluid) = self.fluids.get(&(dimension, section)) else {
            return false;
        };
        let Some(sim) = self.dimensions.get_mut(&(dimension, cluster)) else {
            return false;
        };
        let origin = sim.world.origin();
        let volumes: Vec<FluidVolume> = fluid
            .boxes
            .iter()
            .map(|(min, max, density)| FluidVolume {
                min: origin.to_local(*min),
                max: origin.to_local(*max),
                density: *density,
            })
            .collect();
        sim.world.set_fluid_volumes(section, volumes);
        if let Some(fluid) = self.fluids.get_mut(&(dimension, section)) {
            fluid.posed = Some(cluster);
        }
        true
    }

    /// Retire des volumes de fluide de la grappe qui les porte ; ils restent gardés.
    fn unpose_fluid(&mut self, dimension: u64, section: [i32; 3]) {
        if let Some(cluster) = self
            .fluids
            .get_mut(&(dimension, section))
            .and_then(|fluid| fluid.posed.take())
        {
            if let Some(sim) = self.dimensions.get_mut(&(dimension, cluster)) {
                sim.world.remove_fluid_volumes(section);
            }
        }
    }

    /// Repose les tuiles et les volumes de fluide d'une dimension dans la grappe de l'assembly la plus proche de leur
    /// section (ADR-207 D1), à égalité la plus petite ; ceux qui y sont déjà ne bougent pas, et une dimension d'une
    /// seule grappe y pose tout. Rend le nombre de sections reposées.
    fn reassign_world_content(&mut self, dimension: u64) -> usize {
        let keys = self.cluster_keys(dimension);
        let Some(&first) = keys.first() else {
            return 0;
        };
        let nodes = if keys.len() > 1 {
            self.assembly_nodes(dimension)
        } else {
            Vec::new()
        };
        let wanted = |section: [i32; 3]| {
            let center = section_corner(section) + DVec3::splat(8.0);
            Self::nearest_node(&nodes, center).map_or(first.1, |(_, cluster)| cluster)
        };
        let sections = (dimension, [i32::MIN; 3])..=(dimension, [i32::MAX; 3]);
        let tiles: Vec<([i32; 3], u32)> = self
            .tiles
            .range(sections.clone())
            .filter_map(|((_, section), tile)| {
                let target = wanted(*section);
                (tile.posed.map(|(cluster, _)| cluster) != Some(target))
                    .then_some((*section, target))
            })
            .collect();
        let fluids: Vec<([i32; 3], u32)> = self
            .fluids
            .range(sections)
            .filter_map(|((_, section), fluid)| {
                let target = wanted(*section);
                (fluid.posed != Some(target)).then_some((*section, target))
            })
            .collect();
        for (section, target) in &tiles {
            self.unpose_tile(dimension, *section);
            self.pose_tile(dimension, *section, *target);
        }
        for (section, target) in &fluids {
            self.unpose_fluid(dimension, *section);
            self.pose_fluid(dimension, *section, *target);
        }
        tiles.len() + fluids.len()
    }

    /// Donne à un champ de hauteurs posé le matériau de chacune de ses cellules (ADR-180
    /// D1, D2) : la roue et les contacts des corps lisent celui de la cellule qu'ils touchent. `cells` est en disposition
    /// ligne-major, `(rows − 1) × (cols − 1)`. Sans effet sans tuile à cette place, ou d'un
    /// nombre de cellules qui n'est pas le sien.
    pub fn set_world_tile_cells(
        &mut self,
        dimension: u64,
        section: [i32; 3],
        rows: u32,
        cols: u32,
        scale: [f32; 3],
        cells: Vec<ContactMaterial>,
    ) {
        let Some(tile) = self.tiles.get(&(dimension, section)) else {
            return;
        };
        let posed = tile.posed;
        let (across, along) = (
            cols.saturating_sub(1) as usize,
            rows.saturating_sub(1) as usize,
        );
        if cells.len() != across * along {
            return;
        }
        let Some(cells) = CellMaterials::new(across, [scale[0], scale[2]], cells) else {
            return;
        };
        if let Some((cluster, body)) = posed {
            if let Some(sim) = self.dimensions.get_mut(&(dimension, cluster)) {
                sim.world.set_cell_materials(body, cells.clone());
            }
        }
        // Gardés avec la tuile : une grappe qui la repose les lui rend (ADR-207 D1).
        if let Some(tile) = self.tiles.get_mut(&(dimension, section)) {
            tile.cells = Some(cells);
        }
    }

    /// Pose (ou remplace) une tuile de collision du monde sous forme de **champ de
    /// hauteurs** (C-38, R-641) : le repli d'une section trop découpée pour tenir en
    /// boîtes. Une tuile champ de hauteurs est, comme une tuile en boîtes, un corps
    /// **statique** — INV-13 (R-970) réserve les formes concaves au décor non dynamique.
    ///
    /// Le champ est **centré** sur son collider ; on le décale d'une demi-étendue
    /// (`scale.x/2`, `scale.z/2`) pour que son empreinte parte du coin `[0, 0]` de la
    /// section, comme les boîtes de [`set_world_tile`](Self::set_world_tile). La hauteur
    /// monde d'un sommet vaut `origine_y_section + height × scale.y`. Les hauteurs sont
    /// en disposition ligne-major (`heights[row * cols + col]`, `row` sur z, `col` sur x).
    ///
    /// Le champ porte le **matériau physique dominant** de la section (`material`,
    /// R-643), comme une tuile en boîtes.
    ///
    /// Rend vrai si la tuile a été posée. Un champ invalide — moins de 2 lignes/colonnes,
    /// taille incohérente, échelle x/z non positive, ou hauteur non finie — **retire** la
    /// tuile existante et rend faux, sans panique (donnée venue du monde, jamais crue sur
    /// parole).
    // Sept paramètres tous distincts et irréductibles (où, géométrie du champ, matériau) :
    // les envelopper dans une struct pour un unique setter serait une abstraction sans gain.
    #[allow(clippy::too_many_arguments)]
    pub fn set_world_tile_heightfield(
        &mut self,
        dimension: u64,
        section: [i32; 3],
        rows: u32,
        cols: u32,
        heights: Vec<f32>,
        scale: [f32; 3],
        material: ContactMaterial,
    ) -> bool {
        // Une tuile est remplacée en bloc : l'ancienne part d'abord.
        self.remove_world_tile(dimension, section);

        let collider = BodyCollider {
            shape: Shape::Heightfield {
                rows,
                cols,
                heights,
                scale,
            },
            // Sans effet : un corps statique a une masse infinie.
            density: 1.0,
            material,
            translation: Vec3::new(scale[0] * 0.5, 0.0, scale[2] * 0.5),
            rotation: Quat::IDENTITY,
        };

        // Un champ invalide fait échouer `add_assembly` (validé par `shared_shape_of`) :
        // la tuile reste retirée, aucun corps n'entre.
        self.store_tile(
            dimension,
            section,
            StoredTile {
                colliders: vec![collider],
                solids: None,
                cells: None,
                posed: None,
            },
        )
    }

    /// Retire la tuile de collision d'une section ; rend vrai si elle existait.
    pub fn remove_world_tile(&mut self, dimension: u64, section: [i32; 3]) -> bool {
        if !self.tiles.contains_key(&(dimension, section)) {
            return false;
        }
        self.unpose_tile(dimension, section);
        self.tiles.remove(&(dimension, section));
        true
    }

    /// ADR-159 D3 : une tuile qui change réveille les véhicules à sa portée.
    fn wake_vehicles_at_tile(&mut self, key: ClusterKey, section: [i32; 3]) {
        let Some(sim) = self.dimensions.get_mut(&key) else {
            return;
        };
        let corner = DVec3::new(
            f64::from(section[0]) * 16.0,
            f64::from(section[1]) * 16.0,
            f64::from(section[2]) * 16.0,
        );
        let min = sim.world.origin().to_local(corner);
        let max = sim.world.origin().to_local(corner + DVec3::splat(16.0));
        sim.world.wake_vehicles_near(min, max);
    }

    /// Fait d'une assembly tout juste créée un véhicule (ADR-159). `bodies` sont ceux que la création
    /// a rendus ; sans effet si sa dimension n'existe pas.
    #[allow(clippy::too_many_arguments)]
    pub fn attach_vehicle(
        &mut self,
        dimension: u64,
        handle: Handle,
        bodies: &[BodyId],
        desc: VehicleDesc,
        mounts: &[WheelMount],
        surfaces: &[SurfaceMount],
        thrusters: &[ThrusterMount],
        groups: CollisionGroups,
    ) {
        if let Some(sim) = self.handle_sim_mut(dimension, handle) {
            sim.world
                .attach_vehicle(handle, bodies, desc, mounts, surfaces, thrusters, groups);
        }
    }

    /// Pose les chenilles d'un véhicule de la dimension `dimension` (ADR-217) ; voir
    /// [`PhysicsWorld::attach_tracks`]. Faux, sans rien changer, pour une assembly absente ou un refus.
    pub fn attach_tracks(
        &mut self,
        dimension: u64,
        handle: Handle,
        specs: Vec<crate::TrackSpec>,
        steering: crate::TrackSteering,
    ) -> bool {
        self.handle_sim_mut(dimension, handle)
            .is_some_and(|sim| sim.world.attach_tracks(handle, specs, steering).is_ok())
    }

    /// Monte les pattes d'un véhicule de la dimension `dimension` (ADR-219) ; faux si l'assembly n'y vit pas ou si le
    /// natif refuse les montures.
    pub fn attach_legs(
        &mut self,
        dimension: u64,
        handle: Handle,
        bodies: &[BodyId],
        mounts: &[crate::LegMount],
    ) -> bool {
        self.handle_sim_mut(dimension, handle)
            .is_some_and(|sim| sim.world.attach_legs(handle, bodies, mounts).is_ok())
    }

    /// La grappe d'une assembly de la dimension `dimension`, ou `None` si elle n'y vit pas.
    fn handle_sim(&self, dimension: u64, handle: Handle) -> Option<&DimensionSim> {
        let (key, _) = self.routes.get(&handle_key(handle))?;
        (key.0 == dimension).then_some(())?;
        self.dimensions.get(key)
    }

    /// [`handle_sim`](Self::handle_sim), modifiable.
    fn handle_sim_mut(&mut self, dimension: u64, handle: Handle) -> Option<&mut DimensionSim> {
        let (key, _) = self.routes.get(&handle_key(handle))?;
        let key = *key;
        (key.0 == dimension).then_some(())?;
        self.dimensions.get_mut(&key)
    }

    /// L'état des roues d'un véhicule, ou `None` s'il n'y en a pas (ADR-159).
    #[must_use]
    pub fn vehicle_wheels(&self, dimension: u64, handle: Handle) -> Option<&[WheelState]> {
        self.handle_sim(dimension, handle)?
            .world
            .vehicle_wheels(handle)
    }

    /// Le moteur, la boîte et la direction d'un véhicule, ou `None` s'il n'y en a pas (ADR-159).
    #[must_use]
    pub fn vehicle_telemetry(&self, dimension: u64, handle: Handle) -> Option<VehicleTelemetry> {
        self.handle_sim(dimension, handle)?
            .world
            .vehicle_telemetry(handle)
    }

    /// Nombre de tuiles de collision monde actives, toutes dimensions confondues.
    #[must_use]
    pub fn world_tile_count(&self) -> usize {
        self.tiles.len()
    }

    /// Le corps de la tuile de collision d'une section, s'il y en a une de posée.
    #[must_use]
    pub fn world_tile_body(&self, dimension: u64, section: [i32; 3]) -> Option<BodyId> {
        self.world_tile_posed(dimension, section)
            .map(|(_, body)| body)
    }

    /// La grappe qui porte la tuile d'une section et son corps, si elle est posée (ADR-207 D1).
    #[must_use]
    pub fn world_tile_posed(&self, dimension: u64, section: [i32; 3]) -> Option<(u32, BodyId)> {
        self.tiles.get(&(dimension, section))?.posed
    }

    /// La grappe qui porte les volumes de fluide d'une section, s'ils sont posés (ADR-207 D1).
    #[must_use]
    pub fn world_fluid_posed(&self, dimension: u64, section: [i32; 3]) -> Option<u32> {
        self.fluids.get(&(dimension, section))?.posed
    }

    /// La dimension et le corps racine d'une assembly, si elle existe : celui que l'entité
    /// suit, et que visent les commandes sans node (ADR-151 D2).
    #[must_use]
    pub fn assembly_body(&self, handle: Handle) -> Option<(u64, BodyId)> {
        self.routes
            .get(&handle_key(handle))
            .and_then(|(key, bodies)| bodies.first().map(|body| (key.0, *body)))
    }

    /// La dimension et les corps d'une assembly, le corps racine d'abord (ADR-151 D2).
    #[must_use]
    pub fn assembly_bodies(&self, handle: Handle) -> Option<(u64, &[BodyId])> {
        self.routes
            .get(&handle_key(handle))
            .map(|(key, bodies)| (key.0, bodies.as_slice()))
    }

    /// Le monde où vit une assembly (ADR-207 D1), ou `None`.
    #[must_use]
    pub fn assembly_world_ref(&self, handle: Handle) -> Option<&PhysicsWorld> {
        let (key, _) = self.routes.get(&handle_key(handle))?;
        self.dimensions.get(key).map(|sim| &sim.world)
    }

    /// La masse, le centre de masse en coordonnées monde absolues, et le tenseur d'inertie autour de lui en repère monde
    /// d'une assembly (ADR-211 D10, CAP-114), ses corps dynamiques réunis. `None` si elle n'existe pas ou n'a pas de
    /// corps dynamique. Lecture seule : l'état du dernier pas.
    #[must_use]
    pub fn assembly_mass_properties(&self, handle: Handle) -> Option<(f32, DVec3, Mat3)> {
        let world = self.assembly_world_ref(handle)?;
        let (mass, centre, inertia) = world.assembly_mass_properties(handle)?;
        Some((mass, world.origin().to_world(centre), inertia))
    }

    /// Lance un rayon contre les seuls corps d'une assembly (ADR-158 D2), en coordonnées monde
    /// absolues : l'impact le plus proche, et son point en coordonnées monde. `None` si l'assembly
    /// n'existe pas ou que rien n'est touché. Lecture seule (R-650) : hors du pas, le monde est celui
    /// du dernier pas, l'état du début du tick (R-651).
    #[must_use]
    pub fn assembly_raycast(
        &self,
        handle: Handle,
        origin: DVec3,
        direction: Vec3,
        max_distance: f32,
    ) -> Option<(AssemblyRayHit, DVec3)> {
        let (dimension, bodies) = self.routes.get(&handle_key(handle))?;
        let sim = self.dimensions.get(dimension)?;
        if !origin.is_finite() {
            return None;
        }
        let local = sim.world.origin().to_local(origin);
        let hit = sim
            .world
            .raycast_bodies(bodies, local, direction, max_distance)?;
        Some((hit, sim.world.origin().to_world(hit.point)))
    }

    /// Dit si la boîte `min..max`, en coordonnées monde absolues, touche un collider solide d'une
    /// assembly de la dimension (ADR-158 D5). Faux pour une dimension sans simulation. Lecture seule
    /// (R-650).
    #[must_use]
    pub fn box_touches_assembly(&self, dimension: u64, min: DVec3, max: DVec3) -> bool {
        let half = (max - min) * 0.5;
        #[allow(clippy::cast_possible_truncation)] // une demi-largeur de boîte d'entité, en blocs
        let half_extents = [half.x as f32, half.y as f32, half.z as f32];
        // ADR-207 D1 : chaque grappe de la dimension est interrogée, chacune dans son repère.
        self.dimensions
            .range((dimension, 0)..=(dimension, u32::MAX))
            .any(|(_, sim)| {
                sim.world
                    .box_touches_assembly(sim.world.origin().to_local(min + half), half_extents)
            })
    }

    /// Dit si une assembly existe.
    #[must_use]
    pub fn has_assembly(&self, handle: Handle) -> bool {
        self.routes.contains_key(&handle_key(handle))
    }

    /// Pose un collider d'une assembly dans le repère de son corps (R-1430, ADR-155) : `body` est
    /// le rang du corps dans l'assembly, `index` celui du collider dans le corps. Faux si
    /// l'assembly, le corps ou le collider n'existent pas.
    pub fn set_assembly_collider(
        &mut self,
        handle: Handle,
        body: usize,
        index: usize,
        translation: Vec3,
        rotation: Quat,
    ) -> bool {
        let Some((dimension, id)) = self
            .routes
            .get(&handle_key(handle))
            .and_then(|(dimension, bodies)| Some((*dimension, *bodies.get(body)?)))
        else {
            return false;
        };
        self.dimensions.get_mut(&dimension).is_some_and(|sim| {
            sim.world
                .set_collider_local(id, index, translation, rotation)
        })
    }

    /// Remplace la forme d'un collider d'une assembly, comme [`PhysicsWorld::refit_collider`] : `body` est le rang du corps
    /// dans l'assembly, `index` celui du collider dans le corps. Faux si l'un d'eux n'existe pas.
    #[allow(clippy::too_many_arguments)]
    pub fn refit_collider(
        &mut self,
        handle: Handle,
        body: usize,
        index: usize,
        shape: &RefitShape,
        rest: bool,
        mass_threshold: f32,
    ) -> bool {
        let Some((key, id)) = self
            .routes
            .get(&handle_key(handle))
            .and_then(|(key, bodies)| Some((*key, *bodies.get(body)?)))
        else {
            return false;
        };
        self.dimensions.get_mut(&key).is_some_and(|sim| {
            sim.world
                .refit_collider(id, index, shape, rest, mass_threshold)
        })
    }

    /// Dit si un joueur de la dimension d'une assembly est à moins de `radius` blocs de son corps racine. Faux sans joueur,
    /// ou pour une assembly inconnue.
    #[must_use]
    pub fn assembly_near_observer(&self, handle: Handle, radius: f64) -> bool {
        let Some((dimension, root)) = self.assembly_body(handle) else {
            return false;
        };
        let Some(world) = self.assembly_world_ref(handle) else {
            return false;
        };
        let Some(pose) = world.pose(root) else {
            return false;
        };
        let at = world.origin().to_world(pose.translation);
        self.observers(dimension)
            .iter()
            .any(|observer| observer.distance_squared(at) <= radius * radius)
    }

    /// Nombre de colliders de toutes les dimensions : les feuilles des arbres de la phase
    /// large, que rapier refait en entier à chaque retrait de collider.
    #[must_use]
    pub fn collider_count(&self) -> usize {
        self.dimensions
            .values()
            .map(|sim| sim.world.collider_count())
            .sum()
    }

    /// Pose (ou remplace) les **volumes de fluide** d'une section 16³ (C-38, R-642) :
    /// des boîtes de fluide (« capteurs » de flottabilité), et non de la collision solide.
    ///
    /// Comme pour [`set_world_tile`](Self::set_world_tile), les boîtes sont en blocs,
    /// **relatives à l'origine de la section** (`section × 16`), et ramenées au repère
    /// local par l'origine flottante de la dimension (créée au besoin, R-610). Chacune
    /// porte en septième valeur la masse volumique de son fluide, en kg/m³ (ADR-213 D3).
    ///
    /// Rend vrai si des volumes ont été posés. Une boîte dégénérée, non finie, ou de
    /// densité non positive ou non finie est ignorée ; une liste qui n'en garde aucune
    /// **retire** les volumes de la section et rend faux (donnée venue du monde, jamais
    /// crue sur parole). Des volumes identiques à ceux déjà posés ne changent rien et ne
    /// réveillent personne.
    pub fn set_world_fluid_tile(
        &mut self,
        dimension: u64,
        section: [i32; 3],
        boxes: &[[f32; 7]],
    ) -> bool {
        let corner = section_corner(section);
        let mut volumes = Vec::with_capacity(boxes.len());
        for b in boxes {
            let min = corner + DVec3::new(f64::from(b[0]), f64::from(b[1]), f64::from(b[2]));
            let max = corner + DVec3::new(f64::from(b[3]), f64::from(b[4]), f64::from(b[5]));
            let density = b[6];
            // Une boîte dégénérée, non finie ou sans fluide est ignorée, pas toute la tuile.
            if !min.is_finite() || !max.is_finite() || !density.is_finite() || density <= 0.0 {
                continue;
            }
            if max.x <= min.x || max.y <= min.y || max.z <= min.z {
                continue;
            }
            volumes.push((min, max, density));
        }
        if volumes.is_empty() {
            self.remove_world_fluid_tile(dimension, section);
            return false;
        }
        let key = self.cluster_for(dimension, corner, false);
        if let Some(stored) = self.fluids.get(&(dimension, section)) {
            if stored.boxes == volumes && stored.posed == Some(key.1) {
                return true;
            }
        }
        self.unpose_fluid(dimension, section);
        self.fluids.insert(
            (dimension, section),
            StoredFluid {
                boxes: volumes,
                posed: None,
            },
        );
        self.pose_fluid(dimension, section, key.1)
    }

    /// Retire les volumes de fluide d'une section ; rend vrai s'ils existaient.
    pub fn remove_world_fluid_tile(&mut self, dimension: u64, section: [i32; 3]) -> bool {
        self.unpose_fluid(dimension, section);
        self.fluids.remove(&(dimension, section)).is_some()
    }

    /// Nombre de sections portant des volumes de fluide, toutes dimensions confondues.
    #[must_use]
    pub fn world_fluid_tile_count(&self) -> usize {
        self.fluids.len()
    }

    /// Ouvre un tick : remet à zéro l'état qui ne vaut que pour un tick. Une dimension
    /// sans `SET_OBSERVERS` dans le flux du tick n'a aucun observateur (ADR-123 §2), sans
    /// `SET_ENTITY_PROXIES` aucun proxy (§5).
    pub fn begin_tick(&mut self) {
        self.observers.clear();
        self.proxy_declarations.clear();
        self.replaying = false;
    }

    /// Marque le tick en cours comme un pas de rejeu de la prédiction (ADR-207 D4) : le monde prédit ne se rebase pas à
    /// sa fin. Le marqueur ne dure que ce tick ; [`begin_tick`](Self::begin_tick) l'efface.
    pub fn mark_replay(&mut self) {
        self.replaying = true;
    }

    /// Vrai si le tick en cours est un pas de rejeu.
    #[must_use]
    pub fn is_replay(&self) -> bool {
        self.replaying
    }

    /// Déclare les proxies des entités vanilla d'une dimension pour le tick (R-614,
    /// ADR-123 §5). Remplace une déclaration antérieure du même tick ; les mondes les
    /// reçoivent à [`sync_entity_proxies`](Self::sync_entity_proxies).
    pub fn set_entity_proxies(&mut self, dimension: u64, proxies: Vec<EntityProxy>) {
        self.proxy_declarations.insert(dimension, proxies);
    }

    /// Proxies déclarés pour une dimension ce tick ; vide sans déclaration.
    #[must_use]
    pub fn entity_proxies(&self, dimension: u64) -> &[EntityProxy] {
        self.proxy_declarations
            .get(&dimension)
            .map_or(&[], Vec::as_slice)
    }

    /// Applique à chaque monde les proxies déclarés ce tick (R-614, ADR-123 §5), à appeler
    /// après les commandes du tick et avant le pas : une entité déclarée a son corps
    /// cinématique, posé et lancé à sa vitesse ; une entité qui ne l'est plus perd le sien ;
    /// une dimension sans déclaration n'en garde aucun. N'ouvre aucun monde : sans
    /// assembly, une entité n'a rien à heurter.
    ///
    /// ADR-207 D1 : une entité prend corps dans la grappe de l'assembly la plus proche d'elle ; une dimension d'une
    /// seule grappe les y met toutes.
    pub fn sync_entity_proxies(&mut self) {
        let keys: Vec<ClusterKey> = self.dimensions.keys().copied().collect();
        let mut nodes: BTreeMap<u64, Vec<(DVec3, u32)>> = BTreeMap::new();
        for key in &keys {
            if !nodes.contains_key(&key.0) && self.cluster_keys(key.0).len() > 1 {
                nodes.insert(key.0, self.assembly_nodes(key.0));
            }
        }
        for key in keys {
            let declared = self
                .proxy_declarations
                .get(&key.0)
                .map_or(&[][..], Vec::as_slice);
            let mine: Vec<EntityProxy>;
            let declared = match nodes.get(&key.0) {
                Some(nodes) => {
                    mine = declared
                        .iter()
                        .filter(|proxy| {
                            Self::nearest_node(nodes, proxy.center)
                                .is_none_or(|(_, cluster)| cluster == key.1)
                        })
                        .copied()
                        .collect();
                    &mine[..]
                }
                None => declared,
            };
            let sim = self.dimensions.get_mut(&key).expect("une grappe existante");
            sim.world.sync_entity_proxies(declared, &sim.world.origin());
        }
    }

    /// Déclare les observateurs d'une dimension pour le tick : les positions monde de ses
    /// joueurs (ADR-123 §2). Remplace une déclaration antérieure du même tick ; les
    /// positions non finies sont écartées (donnée venue du jeu, jamais crue sur parole).
    ///
    /// N'ouvre aucun monde : un joueur seul n'a rien à simuler (R-610).
    pub fn set_observers(&mut self, dimension: u64, positions: &[DVec3]) {
        let finite: Vec<DVec3> = positions
            .iter()
            .copied()
            .filter(|position| position.is_finite())
            .collect();
        if finite.is_empty() {
            self.observers.remove(&dimension);
        } else {
            self.observers.insert(dimension, finite);
        }
    }

    /// Observateurs déclarés pour une dimension ce tick, en positions monde ; vide sans
    /// déclaration.
    #[must_use]
    pub fn observers(&self, dimension: u64) -> &[DVec3] {
        self.observers.get(&dimension).map_or(&[], Vec::as_slice)
    }

    /// Applique R-612 et R-613 autour des observateurs du tick (ADR-123 §3), à appeler
    /// après les commandes du tick et avant [`advance_all`](Self::advance_all) : un corps
    /// hors du rayon de tout joueur ne bouge pas ce tick.
    ///
    /// Le rayon se mesure dans chaque dimension depuis ses joueurs ; le plafond de corps
    /// actifs est un budget serveur, compté sur toutes les dimensions. Un corps endormi
    /// par cette gestion se réveille à portée, s'il a sa place sous le plafond, avec la
    /// vitesse qu'il avait ; un corps endormi naturellement n'est jamais réveillé.
    /// Endort, jamais ne supprime. Rend les comptes du tick, que la frontière journalise.
    pub fn manage_activity(&mut self) -> ActivityReport {
        // ADR-192 D5 : au palier `SAFE`, ce qu'aucun joueur ne conduit se fige avant la gestion ; en deçà,
        // tout revient au moteur.
        let safe = self.governor.level() >= DegradationLevel::Safe;
        let safe_held = self
            .dimensions
            .values_mut()
            .map(|sim| sim.world.apply_safe(safe))
            .sum();
        let limits = self.activity_limits();
        let mut candidates = Vec::new();
        // ADR-207 D1 : chaque grappe se relève sous le rang de sa clé ; le rayon se mesure depuis tous les joueurs de
        // sa dimension, le plafond se juge sur toutes les grappes.
        let keys: Vec<ClusterKey> = self.dimensions.keys().copied().collect();
        for (rank, sim) in self.dimensions.values_mut().enumerate() {
            let dimension = keys[rank].0;
            let rank = rank as u64;
            let positions = self
                .observers
                .get(&dimension)
                .map_or(&[][..], Vec::as_slice);
            let origin = &sim.world.origin();
            let observers = Observers::new(
                positions.iter().map(|position| origin.to_local(*position)),
                limits.nominal_radius,
            );
            sim.world.survey_activity(rank, &observers, &mut candidates);
        }

        // R-613 compte des corps : une assembly pèse tous les siens (ADR-151 D2).
        let in_reach: usize = candidates
            .iter()
            .filter(|candidate| candidate.distance.is_some_and(|d| d <= limits.radius))
            .map(|candidate| candidate.bodies)
            .sum();
        let mut report = ActivityReport {
            over_cap: in_reach > limits.nominal_cap,
            safe_held,
            ..ActivityReport::default()
        };
        let decisions = activity::plan(&candidates, limits);
        // Les actifs du tick, en corps : à portée, éveillés sans décision de sommeil, ou
        // réveillés — le plafond se remplit d'assemblies entières (ADR-151 D2).
        let mut decided = decisions.iter().peekable();
        for (index, candidate) in candidates.iter().enumerate() {
            while decided.next_if(|(at, _)| *at < index).is_some() {}
            let decision = decided
                .peek()
                .filter(|(at, _)| *at == index)
                .map(|(_, decision)| *decision);
            let in_reach = candidate.distance.is_some_and(|d| d <= limits.radius);
            let active = match decision {
                Some(Decision::Wake) => true,
                Some(Decision::Sleep { .. }) => false,
                None => candidate.awake && in_reach,
            };
            if active {
                report.active += candidate.bodies;
            }
        }
        for (index, decision) in decisions {
            let candidate = &candidates[index];
            let Some(sim) = usize::try_from(candidate.dimension)
                .ok()
                .and_then(|rank| keys.get(rank))
                .and_then(|key| self.dimensions.get_mut(key))
            else {
                continue;
            };
            match decision {
                Decision::Sleep { cause, budget } => {
                    sim.world.force_sleep(candidate.body, budget);
                    match cause {
                        SleepCause::Radius => report.slept_by_radius += candidate.bodies,
                        SleepCause::Cap => report.slept_by_cap += candidate.bodies,
                    }
                    if budget {
                        report.slept_by_budget += candidate.bodies;
                    }
                }
                Decision::Wake => {
                    sim.world.end_forced_sleep(candidate.body);
                    report.woken += candidate.bodies;
                }
            }
        }
        report
    }

    /// Rayon et plafond du tick : ceux des réglages, que nulle dégradation ne réduit
    /// encore.
    fn activity_limits(&self) -> ActivityLimits {
        let level = self.governor.level();
        let radius = self.settings.simulation_radius;
        let cap = self.settings.max_active_bodies;
        ActivityLimits {
            // Palier 2 : rayon de simulation −25 %, les corps lointains s'endorment.
            radius: if level >= DegradationLevel::Degraded2 {
                radius * 0.75
            } else {
                radius
            },
            nominal_radius: radius,
            // Palier 3 : plafond de corps actifs −50 %, arrondi au supérieur — jamais nul
            // s'il ne l'était pas.
            cap: if level >= DegradationLevel::Degraded3 {
                cap.div_ceil(2)
            } else {
                cap
            },
            nominal_cap: cap,
        }
    }

    /// Nourrit le gouverneur FM-21 de la durée mesurée d'un tick de simulation (§25.5) et
    /// applique son palier s'il change (§25.6) : le solveur de chaque monde au palier 1,
    /// le rayon et le plafond de la gestion d'activité aux paliers 2 et 3, dès le
    /// prochain `manage_activity`. Rend la transition et sa cause, que la frontière
    /// journalise (R-1880).
    pub fn record_tick_duration(&mut self, nanos: u64) -> Option<DegradationTransition> {
        let transition = self.governor.observe(nanos)?;
        let degraded_solver = transition.to >= DegradationLevel::Degraded1;
        for sim in self.dimensions.values_mut() {
            sim.world.set_degraded_solver(degraded_solver);
        }
        Some(transition)
    }

    /// Palier de dégradation courant (SM-02, FM-21).
    #[must_use]
    pub fn degradation_level(&self) -> DegradationLevel {
        self.governor.level()
    }

    /// p95 de la dernière fenêtre de mesure du gouverneur, en nanosecondes ; `None` avant
    /// la première fenêtre complète.
    #[must_use]
    pub fn last_p95_ns(&self) -> Option<u64> {
        self.governor.last_p95_ns()
    }

    /// Avance toutes les dimensions du temps réel écoulé.
    ///
    /// ADR-207 D5 (précision du 2026-12-17, A178) : l'échelle des distances se juge après les pas de **toutes** les
    /// grappes, sur l'état qu'ils laissent : un ensemble voit ses voisins de sa grappe, ceux des autres grappes de sa
    /// dimension et le relief de ses chunks chargés. Les jugements précèdent tous les reculs : aucun ne dépend de l'ordre
    /// des grappes.
    pub fn advance_all(&mut self, frame_dt: f32) {
        let mut pending: Vec<(ClusterKey, Vec<(Handle, Vec3)>)> = Vec::new();
        for (key, sim) in &mut self.dimensions {
            if let (_, Some(starts)) = sim.world.advance_unscaled(frame_dt) {
                pending.push((*key, starts));
            }
        }
        let judged: Vec<ScaleJudgment> = pending
            .into_iter()
            .map(|(key, starts)| {
                let foreign = self.foreign_gaps(key, &starts);
                (key, starts, foreign)
            })
            .collect();
        for (key, starts, foreign) in judged {
            if let Some(sim) = self.dimensions.get_mut(&key) {
                sim.world.apply_distance_scale(&starts, &foreign);
            }
        }
    }

    /// Pour chaque ensemble d'une grappe dont l'échelle se juge, la distance de son plus proche voisin hors de sa
    /// grappe : colliders des autres grappes de la dimension, relief des chunks chargés. Vide quand la dimension n'a ni
    /// autre grappe ni relief : rien ne se paie.
    fn foreign_gaps(&self, key: ClusterKey, starts: &[(Handle, Vec3)]) -> BTreeMap<u64, f32> {
        let mut gaps = BTreeMap::new();
        let Some(sim) = self.dimensions.get(&key) else {
            return gaps;
        };
        let relief = self.reliefs.get(&key.0).filter(|relief| !relief.is_empty());
        let others: Vec<&DimensionSim> = self
            .dimensions
            .range((key.0, 0)..=(key.0, u32::MAX))
            .filter(|(other, _)| **other != key)
            .map(|(_, other)| other)
            .collect();
        if others.is_empty() && relief.is_none() {
            return gaps;
        }
        for (assembly, band, probes) in sim.world.scale_probes(starts) {
            // A181 : la bande de l'ensemble, celle de ses membres réunis.
            let (near, far) = (band.near, band.far);
            let mut nearest = f32::INFINITY;
            if let Some(relief) = relief {
                for probe in &probes {
                    let gap = relief.nearest(probe.min, probe.max, f64::from(far), f64::from(near));
                    nearest = nearest.min(gap as f32);
                }
            }
            for other in &others {
                if nearest <= near {
                    break;
                }
                nearest = nearest.min(other.world.nearest_to(&probes, far, near));
            }
            if nearest.is_finite() {
                gaps.insert(handle_key(assembly), nearest);
            }
        }
        gaps
    }

    /// Pose ou retire des colonnes du relief d'une dimension (`SET_TERRAIN_COLUMNS`, ADR-207 D5, A178) : ce que Java sait
    /// des chunks chargés, pour l'échelle des distances. Une colonne vide retire celle de son chunk.
    pub fn set_terrain_columns(&mut self, dimension: u64, columns: &[TerrainColumn]) {
        let relief = self.reliefs.entry(dimension).or_default();
        relief.apply(columns);
        if relief.is_empty() {
            self.reliefs.remove(&dimension);
        }
    }

    /// Retire tout le relief d'une dimension.
    pub fn clear_terrain_columns(&mut self, dimension: u64) {
        self.reliefs.remove(&dimension);
    }

    /// Le nombre de colonnes du relief d'une dimension.
    #[must_use]
    pub fn terrain_columns(&self, dimension: u64) -> usize {
        self.reliefs
            .get(&dimension)
            .map_or(0, crate::terrain::TerrainRelief::len)
    }

    /// Durée d'une étape du pas au dernier [`advance_all`](Self::advance_all), toutes
    /// dimensions confondues, en nanosecondes (R-661) : les mondes s'avancent l'un après
    /// l'autre, leurs durées s'additionnent.
    #[must_use]
    pub fn stage_duration(&self, stage: Stage) -> u64 {
        self.dimensions
            .values()
            .map(|sim| sim.world.stage_duration(stage))
            .sum()
    }

    /// Étapes exécutées au dernier [`advance_all`](Self::advance_all), monde après monde dans
    /// l'ordre des dimensions (C-40, T-390) : d'abord les sous-pas de tous, puis ce qui les suit
    /// dans chacun (étapes 7 et au-delà). Les mondes ne se lisent pas l'un l'autre : cette suite
    /// vaut celle qu'ils ont suivie, et reste conforme à R-660 quand chacun l'est
    /// ([`check_world_orders`](Self::check_world_orders)).
    /// Un itérateur, pour que la lecture à chaque tick n'alloue rien.
    pub fn executed_stages(&self) -> impl Iterator<Item = Stage> + '_ {
        let substeps = self.dimensions.values().flat_map(|sim| {
            sim.world
                .executed_stages()
                .iter()
                .copied()
                .filter(|stage| stage.is_substep())
        });
        // Les étapes hors du bloc des sous-pas — la chaîne de dommage — ne se répètent pas d'un monde à l'autre dans
        // R-660 : chacune vaut une fois, à sa place, dès qu'un monde l'a exécutée (ADR-236 : l'étape 8 suit l'étape 7
        // de chaque monde, que les mondes se succèdent ou non).
        let chain = Stage::ORDER
            .into_iter()
            .filter(|stage| !stage.is_substep())
            .filter(|stage| {
                self.dimensions
                    .values()
                    .any(|sim| sim.world.executed_stages().contains(stage))
            });
        substeps.chain(chain)
    }

    /// Vérifie l'ordre des étapes de chaque monde au dernier pas (R-660).
    ///
    /// # Errors
    ///
    /// Le premier écart, nommé.
    pub fn check_world_orders(&self) -> Result<(), String> {
        self.dimensions
            .values()
            .try_for_each(|sim| crate::check_order(sim.world.executed_stages()))
    }

    /// Récolte l'état des corps mobiles de toutes les dimensions (DM-08) — vue
    /// des seuls états de [`collect_reports`](Self::collect_reports).
    #[must_use]
    pub fn collect_states(&self) -> Vec<BodyState> {
        self.collect_reports().states
    }

    /// Géométrie des overlays de `mask` dans une dimension (C-67, ADR-121 et son
    /// amendement A1) : les plages des corps d'assembly et, si `world_tiles` est
    /// demandé, celles des tuiles du monde, dans l'ordre de leurs sections. Les plus
    /// proches de `camera` (position monde) d'abord, au plus `max_segments` segments ;
    /// une plage qui ne tient pas est omise et comptée. Dimension inconnue : rien.
    /// Lecture seule.
    #[must_use]
    pub fn debug_overlays(
        &self,
        dimension: u64,
        camera: DVec3,
        mask: u64,
        max_segments: u32,
    ) -> DebugSelection {
        select_drafts(
            self.debug_drafts(dimension, camera, mask),
            camera,
            max_segments,
        )
    }

    /// Les plages de [`debug_overlays`](Self::debug_overlays) avant sélection : ce à quoi la session ajoute les siennes
    /// avant que le budget ne tranche sur l'ensemble (ADR-249).
    #[must_use]
    pub fn debug_drafts(&self, dimension: u64, camera: DVec3, mask: u64) -> Vec<DebugDraft> {
        // ADR-207 D1 : les plages de toutes les grappes de la dimension, chacune dans son repère.
        let mut drafts = Vec::new();
        for (key, sim) in self
            .dimensions
            .range((dimension, 0)..=(dimension, u32::MAX))
        {
            drafts.extend(sim.world.debug_drafts(&sim.world.origin(), camera, mask));
            if mask & overlay::WORLD_TILES != 0 {
                let sections = (dimension, [i32::MIN; 3])..=(dimension, [i32::MAX; 3]);
                for (cluster, id) in self
                    .tiles
                    .range(sections)
                    .filter_map(|(_, tile)| tile.posed)
                {
                    if cluster == key.1 {
                        drafts.extend(sim.world.tile_draft(id, &sim.world.origin(), camera));
                    }
                }
            }
        }
        drafts
    }

    /// Récolte l'état et l'emprise des corps mobiles de toutes les dimensions
    /// (DM-08, ADR-120).
    ///
    /// Concaténés dans l'ordre déterministe des dimensions puis des corps
    /// (R-1020), états et emprises ensemble : l'appariement de chaque dimension
    /// est conservé.
    #[must_use]
    pub fn collect_reports(&self) -> BodyReports {
        let mut reports = BodyReports::default();
        for sim in self.dimensions.values() {
            reports.append(sim.world.body_reports(&sim.world.origin()));
        }
        reports
    }

    /// Vide et concatène les lots d'événements de toutes les dimensions (§10.7).
    #[must_use]
    pub fn drain_events(&mut self) -> Vec<PhysicsEvent> {
        let mut events = Vec::new();
        for sim in self.dimensions.values_mut() {
            events.extend(sim.world.drain_events());
        }
        events
    }

    /// Vide les impacts résolus de toutes les dimensions, chacune dans l'ordre de R-670, et leurs compteurs (C-41,
    /// ADR-235). Une assembly est dans une seule grappe : ses rangs y sont croissants.
    #[must_use]
    pub fn take_impacts(&mut self) -> (Vec<crate::ResolvedImpact>, crate::ImpactCounters) {
        let mut impacts = Vec::new();
        let mut counters = crate::ImpactCounters::default();
        for sim in self.dimensions.values_mut() {
            let (resolved, counted) = sim.world.take_impacts();
            impacts.extend(resolved);
            counters.add(&counted);
        }
        (impacts, counters)
    }

    /// Dit ce qu'un choc frappe sur chaque corps d'une assembly tout juste créée, collider par collider (ADR-235 D6).
    /// Faux si un corps est inconnu ou n'a pas ce nombre de colliders ; les autres sont servis.
    pub fn attach_impact_targets(
        &mut self,
        dimension: u64,
        handle: Handle,
        created: &[BodyId],
        targets: &[Vec<crate::ImpactTarget>],
    ) -> bool {
        self.handle_sim_mut(dimension, handle).is_some_and(|sim| {
            created.len() == targets.len()
                && created
                    .iter()
                    .zip(targets)
                    .fold(true, |all, (body, targets)| {
                        sim.world.set_impact_targets(*body, targets) && all
                    })
        })
    }

    /// Pose le dommage d'une definition sur une assembly tout juste créée (ADR-236 D6). Faux si elle est inconnue.
    pub fn set_damage_profile(&mut self, handle: Handle, profile: crate::DamageProfile) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_damage_profile(handle, profile))
    }

    /// Applique `SET_DAMAGE_GATE` (ADR-243 D3) : le jugement d'un écouteur sur l'assembly, pour le tick qui vient. Faux si
    /// elle est inconnue.
    pub fn set_damage_gate(&mut self, handle: Handle, factor: f32) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_damage_gate(handle, factor))
    }

    /// Applique `SET_DAMAGE_SCALES` (ADR-243 D4) : bosses, santé et arrachement d'une dimension, dans toutes ses grappes, et
    /// pour celles qui naîtront. Trois fois 1 retire le réglage.
    pub fn set_damage_scales(&mut self, dimension: u64, scales: [f32; 3]) {
        if scales == ax_model::dm::damage::SetDamageScales::NEUTRAL {
            self.damage_scales.remove(&dimension);
        } else {
            self.damage_scales.insert(dimension, scales);
        }
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            sim.world.set_damage_scales(scales);
        }
    }

    /// Applique `SET_PART_HEALTH` (ADR-236 D8). Faux pour une assembly inconnue, une part hors table, une fraction hors de
    /// `[0, 1]`.
    pub fn set_part_health(&mut self, handle: Handle, part: Option<u16>, fraction: f32) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_part_health(handle, part, fraction))
    }

    /// Répartit sans budget tout ce que la file de dommage de l'assembly attend (ADR-241 D5) : ce que la sauvegarde fait
    /// avant de lire la santé et le champ. Rend le nombre d'impacts traités ; `0` pour une assembly inconnue.
    pub fn flush_damage(&mut self, handle: Handle) -> usize {
        self.assembly_world(handle)
            .map_or(0, |world| world.flush_damage(handle))
    }

    /// L'état de dommage exact de chaque part d'une assembly (ADR-241 D4) ; `None` sans dommage déclaré.
    pub fn export_part_damage(&mut self, handle: Handle) -> Option<Vec<crate::PartDamageState>> {
        self.assembly_world(handle)
            .and_then(|world| world.export_part_damage(handle))
    }

    /// Rend à des parts l'état que la sauvegarde avait lu (ADR-241 D4) : parts restaurées, parts laissées de côté.
    pub fn restore_part_damage(
        &mut self,
        handle: Handle,
        states: &[(u16, crate::PartDamageState)],
    ) -> (u32, u32) {
        self.assembly_world(handle)
            .map_or((0, states.len() as u32), |world| {
                world.restore_part_damage(handle, states)
            })
    }

    /// Oublie les creux d'une part, ou de toute l'assembly : sa tôle vient d'être réparée (ADR-235 D4).
    pub fn clear_dents(&mut self, handle: Handle, part: Option<u16>) {
        if let Some(world) = self.assembly_world(handle) {
            world.clear_dents(handle, part);
        }
    }

    /// Le nombre de creux que le solveur d'impacts retient d'une assembly.
    pub fn dents(&mut self, handle: Handle) -> usize {
        self.assembly_world(handle)
            .map_or(0, |world| world.dents(handle))
    }

    /// Dit qu'un creux existe déjà sous `point`, en espace de part (ADR-235 D4, ADR-241 D6). Faux si l'assembly est inconnue.
    pub fn seed_dent(
        &mut self,
        handle: Handle,
        target: &crate::ImpactTarget,
        point: ax_math::Vec3,
        radius: f32,
        depth: f32,
    ) -> bool {
        self.assembly_world(handle).is_some_and(|world| {
            world.seed_dent(handle, target, point, radius, depth);
            true
        })
    }

    /// Applique `QUEUE_EXPLOSION` (ADR-236 D8, D10) : l'explosion est convertie en impacts sur chaque assembly de la
    /// dimension, dans chacune de ses grappes. Rend le nombre d'impacts mis en file.
    pub fn queue_explosion(&mut self, explosion: &ax_model::dm::damage::QueueExplosion) -> u32 {
        self.dimensions
            .range_mut((explosion.dimension, 0)..=(explosion.dimension, u32::MAX))
            .map(|(_, sim)| sim.world.explode(explosion))
            .fold(0u32, u32::saturating_add)
    }

    /// Vide les rapports de dommage de toutes les dimensions et leurs compteurs (C-35, ADR-236 D7).
    #[must_use]
    pub fn take_damage(
        &mut self,
    ) -> (
        Vec<ax_model::dm::damage::PartDamageReport>,
        ax_model::dm::damage::DamageCounters,
    ) {
        let mut reports = Vec::new();
        let mut counters = ax_model::dm::damage::DamageCounters::default();
        for sim in self.dimensions.values_mut() {
            let (taken, counted) = sim.world.take_damage();
            reports.extend(taken);
            counters.add(&counted);
        }
        (reports, counters)
    }

    /// Les parts dont l'étape de dommage a changé depuis la dernière récolte, toutes dimensions, sans la vider : ce que C-45 refait
    /// au plus tôt (ADR-236 D5, ADR-238).
    #[must_use]
    pub fn stage_changes(&self) -> Vec<(Handle, u16, u8)> {
        self.dimensions
            .values()
            .flat_map(|sim| sim.world.stage_changes())
            .collect()
    }

    /// Vide les impacts arrondis que C-35 rend à la déformation (ADR-236 D5), dimension après dimension.
    #[must_use]
    pub fn take_deform_impacts(&mut self) -> Vec<crate::DeformImpact> {
        let mut impacts = Vec::new();
        for sim in self.dimensions.values_mut() {
            impacts.extend(sim.world.take_deform_impacts());
        }
        impacts
    }

    /// La santé de chaque part d'une assembly, en fraction, et son étape ; `None` sans dommage déclaré.
    #[must_use]
    pub fn part_health(&self, handle: Handle) -> Option<Vec<(f32, u8)>> {
        self.assembly_world_ref(handle)?.part_health(handle)
    }

    /// Vrai si une part de l'assembly n'a plus toute sa santé.
    #[must_use]
    pub fn is_damaged(&self, handle: Handle) -> bool {
        self.assembly_world_ref(handle)
            .is_some_and(|world| world.is_damaged(handle))
    }

    /// Les énergies de structure et d'usure qu'une part a reçues, en joules, en nombres complets (ADR-241 D4) ; `None` si
    /// l'assembly ou la part est inconnue.
    #[must_use]
    pub fn part_energies(&self, handle: Handle, part: u16) -> Option<(f64, f64)> {
        self.assembly_world_ref(handle)?.part_energies(handle, part)
    }

    /// Dit si une assembly est au repos : aucun de ses corps mobiles ne bouge (ADR-241 D8). `None` si elle est inconnue.
    #[must_use]
    pub fn assembly_asleep(&self, handle: Handle) -> Option<bool> {
        self.assembly_world_ref(handle)?.assembly_asleep(handle)
    }

    /// Applique `SET_IMPACT_AUTHOR` (ADR-235 D8) : l'entité qui mène l'assembly, `0` pour personne. Faux pour une
    /// assembly inconnue.
    pub fn set_impact_author(&mut self, handle: Handle, entity: u32) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_impact_author(handle, entity))
    }

    /// Met un impact d'origine extérieure en attente du prochain pas de l'assembly qu'il vise (C-41). Faux si elle est
    /// inconnue.
    pub fn queue_external_impact(&mut self, impact: ax_model::dm::impact::ExternalImpact) -> bool {
        self.assembly_world(impact.assembly).is_some_and(|world| {
            world.queue_external_impact(impact);
            true
        })
    }

    /// Attache une identité d'assembly à un corps et l'ajoute à son routage : le premier
    /// corps enregistré d'un handle est son corps racine (ADR-151 D2). Une assembly vit
    /// dans une seule dimension : l'enregistrer dans une autre recommence son routage.
    ///
    /// `CREATE_ASSEMBLY` y passe ; les tests s'en servent pour poser des corps routables.
    ///
    /// Le corps est dans le monde de la première grappe de la dimension, celui que rend
    /// [`world_mut`](Self::world_mut).
    pub fn register_body(&mut self, dimension: u64, handle: Handle, body: BodyId, node: u32) {
        if let Some(key) = self.first_cluster(dimension) {
            self.register_body_in(key, handle, body, node);
        }
    }

    /// [`register_body`](Self::register_body) dans une grappe donnée.
    fn register_body_in(&mut self, dimension: ClusterKey, handle: Handle, body: BodyId, node: u32) {
        let exists = if let Some(sim) = self.dimensions.get_mut(&dimension) {
            sim.world.set_body_identity(body, handle, node);
            true
        } else {
            false
        };
        if exists {
            let route = self
                .routes
                .entry(handle_key(handle))
                .or_insert_with(|| (dimension, Vec::new()));
            if route.0 != dimension {
                *route = (dimension, Vec::new());
            }
            if !route.1.contains(&body) {
                route.1.push(body);
            }
        }
    }

    /// Crée une assembly (`CREATE_ASSEMBLY`, IF-03) : un corps dans la dimension
    /// (créée au besoin, R-610), à la pose monde `spawn` ramenée au repère local
    /// par l'origine flottante, puis l'enregistre au routage.
    ///
    /// Rend le corps créé, ou `None` si une forme est refusée par le monde. Les
    /// colliders sont déjà convertis depuis la section `PHYS` compilée par la
    /// frontière (ax-ffi), qui seule dépend d'`ax-asset` ; chacun porte sa densité,
    /// d'où la masse et le centre de masse du corps (R-622). Rien n'est déclaré, et le
    /// corps est membre de tous les groupes : voir [`Self::create_assembly_with_desc`].
    pub fn create_assembly(
        &mut self,
        dimension: u64,
        handle: Handle,
        spawn: WorldTransform,
        kind: BodyKind,
        colliders: &[BodyCollider],
    ) -> Option<BodyId> {
        let code = match kind {
            BodyKind::Static => 0,
            BodyKind::Kinematic => 1,
            BodyKind::Dynamic => 2,
        };
        self.create_assembly_with_desc(
            dimension,
            handle,
            spawn,
            kind,
            colliders,
            &BodyDesc::undeclared(code),
            CollisionGroups::ALL,
        )
    }

    /// Comme [`Self::create_assembly`], puis applique au corps sa description
    /// DM-08 (ADR-130) : masse, centre et inertie déclarés, réglages — voir
    /// [`PhysicsWorld::apply_body_desc`]. La description doit être valide. Les
    /// groupes de collision de la definition (R-980) s'appliquent à tous ses colliders.
    // Huit paramètres distincts, chacun lu d'un champ de `CREATE_ASSEMBLY` : les grouper en une
    // struct ne servirait qu'à cet appel.
    #[allow(clippy::too_many_arguments)]
    pub fn create_assembly_with_desc(
        &mut self,
        dimension: u64,
        handle: Handle,
        spawn: WorldTransform,
        kind: BodyKind,
        colliders: &[BodyCollider],
        desc: &BodyDesc,
        groups: CollisionGroups,
    ) -> Option<BodyId> {
        // ADR-149 : chaque collider prend le contact de son index dans la table de la session ;
        // un collider sans index garde le contact qu'il porte.
        let colliders: Vec<BodyCollider> = colliders
            .iter()
            .map(|collider| BodyCollider {
                material: self.resolve_material(collider.material),
                ..collider.clone()
            })
            .collect();
        let key = self.cluster_for(dimension, DVec3::from_array(spawn.position), true);
        let sim = self.dimensions.get_mut(&key)?;
        let local = sim
            .world
            .origin()
            .to_local(DVec3::from_array(spawn.position));
        let rotation = Quat::from_array(spawn.rotation);
        let body = sim
            .world
            .add_assembly(kind, local, rotation, &colliders)
            .ok()?;
        sim.world.apply_body_desc(body, desc);
        sim.world.set_collision_groups(body, groups);
        // L'emprunt de `sim` s'achève ici ; le routage réutilise `register_body_in`.
        self.register_body_in(key, handle, body, 0);
        self.settle_new_cluster(key);
        Some(body)
    }

    /// Crée une assembly de plusieurs corps (`CREATE_ASSEMBLY`, ADR-151 D2, D7) : chaque
    /// corps à la pose de spawn composée avec sa pose dans l'assembly, sa description
    /// DM-08 appliquée et les groupes de la definition (R-980) sur tous ses colliders ; le
    /// corps racine d'abord, puis l'enregistrement de chacun à son node.
    ///
    /// `assembly_mass` (kg ; `0` : aucune) se répartit entre les corps dont la description
    /// ne déclare pas de masse, au prorata de celle que leurs densités donnent : leurs
    /// densités sont mises à l'échelle, ce qui garde centre de masse et forme de l'inertie.
    /// `self_collision` laisse les corps de l'assembly se toucher entre eux (§10.4). Les
    /// `joints` relient ensuite ses corps, dans leur ordre (ADR-151 D4).
    ///
    /// Tout ou rien : une forme refusée, des masses déclarées qui atteignent celle de
    /// l'assembly ou un joint refusé, et ni corps ni joint ne restent. Rend les corps créés,
    /// dans l'ordre de `bodies`.
    // Huit paramètres, chacun lu d'un champ ou d'une section de `CREATE_ASSEMBLY`.
    #[allow(clippy::too_many_arguments)]
    pub fn create_assembly_bodies(
        &mut self,
        dimension: u64,
        handle: Handle,
        spawn: WorldTransform,
        bodies: &[AssemblyBody],
        joints: &[AssemblyJoint],
        groups: CollisionGroups,
        assembly_mass: f32,
        self_collision: bool,
    ) -> Option<Vec<BodyId>> {
        self.create_assembly_bodies_coupled(
            dimension,
            handle,
            spawn,
            bodies,
            joints,
            &[],
            groups,
            assembly_mass,
            self_collision,
        )
    }

    /// Comme [`Self::create_assembly_bodies`], et lie ensuite des joints par des couplages (ADR-188 D1) : un couplage
    /// refusé — un rang de joint hors de l'assembly, ce que le monde refuse — défait tout, corps et joints compris.
    // Neuf paramètres, chacun lu d'un champ ou d'une section de `CREATE_ASSEMBLY` et de la definition compilée.
    #[allow(clippy::too_many_arguments)]
    pub fn create_assembly_bodies_coupled(
        &mut self,
        dimension: u64,
        handle: Handle,
        spawn: WorldTransform,
        bodies: &[AssemblyBody],
        joints: &[AssemblyJoint],
        couplings: &[AssemblyCoupling],
        groups: CollisionGroups,
        assembly_mass: f32,
        self_collision: bool,
    ) -> Option<Vec<BodyId>> {
        if bodies.is_empty() {
            return None;
        }
        let spawn_position = DVec3::from_array(spawn.position);
        let spawn_rotation = Quat::from_array(spawn.rotation);
        // ADR-207 D1 : tous les corps d'une assembly dans une seule grappe, choisie par sa pose de spawn.
        let dimension = self.cluster_for(dimension, spawn_position, true);
        let mut created = Vec::with_capacity(bodies.len());
        for body in bodies {
            // ADR-149 : chaque collider prend le contact de son index dans la table de la session.
            let colliders: Vec<BodyCollider> = body
                .colliders
                .iter()
                .map(|collider| BodyCollider {
                    material: self.resolve_material(collider.material),
                    ..collider.clone()
                })
                .collect();
            let world = spawn_position + (spawn_rotation * body.translation).as_dvec3();
            let rotation = spawn_rotation * body.rotation;
            let sim = self.dimensions.get_mut(&dimension)?;
            let local = sim.world.origin().to_local(world);
            if let Ok(id) = sim
                .world
                .add_assembly(body.kind, local, rotation, &colliders)
            {
                sim.world.apply_body_desc(id, &body.desc);
                sim.world.set_collision_groups(id, groups);
                created.push(id);
            } else {
                self.discard_bodies(dimension, &created);
                return None;
            }
        }
        if assembly_mass > 0.0
            && !self.share_assembly_mass(dimension, &created, bodies, assembly_mass)
        {
            self.discard_bodies(dimension, &created);
            return None;
        }
        if !self.join_assembly_bodies(dimension, handle, &created, joints)
            || !self.couple_assembly_joints(dimension, handle, couplings)
        {
            self.discard_bodies(dimension, &created);
            return None;
        }
        for (id, body) in created.iter().zip(bodies) {
            self.register_body_in(dimension, handle, *id, body.node);
        }
        if let Some(sim) = self.dimensions.get_mut(&dimension) {
            sim.world.seal_assembly(handle, self_collision);
        }
        if assembly_mass > 0.0 {
            self.assembly_masses
                .insert(handle_key(handle), assembly_mass);
        }
        self.settle_new_cluster(dimension);
        Some(created)
    }

    /// Une grappe qui vient de recevoir sa première assembly reprend les tuiles et les volumes de fluide qui sont plus
    /// près d'elle que de toute autre (ADR-207 D1) : sans cela, la première assembly d'une grappe neuve tomberait à
    /// travers le sol jusqu'à la gestion des grappes du tick.
    fn settle_new_cluster(&mut self, key: ClusterKey) {
        let fresh = self
            .dimensions
            .get(&key)
            .is_some_and(|sim| sim.world.assembly_handles().len() == 1);
        if fresh && self.cluster_keys(key.0).len() > 1 {
            self.reassign_world_content(key.0);
        }
    }

    /// Rend à une assembly tout juste créée par [`Self::create_assembly_bodies`] l'état que sa
    /// sauvegarde a gardé (ADR-153 D3), avant tout pas : chaque corps à sa pose et à ses
    /// vitesses, chaque joint rompu ou grippé — sa plage resserrée autour de sa position
    /// restaurée —, sans événement. `bodies` sont ceux que la création a rendus, dans l'ordre de
    /// ses corps ; `saved` en a un par corps, `joints` un par joint, dans l'ordre de la
    /// definition. Faux, sans effet, si `saved` n'a pas un état par corps.
    pub fn restore_assembly(
        &mut self,
        dimension: u64,
        handle: Handle,
        bodies: &[BodyId],
        saved: &[SavedBody],
        joints: &[SavedJoint],
    ) -> bool {
        if saved.len() != bodies.len() {
            return false;
        }
        let Some(sim) = self.handle_sim_mut(dimension, handle) else {
            return false;
        };
        for (id, state) in bodies.iter().zip(saved) {
            let local = sim.world.origin().to_local(state.position);
            sim.world
                .restore_saved_body(*id, local, state.rotation, state.linear, state.angular);
        }
        for (index, joint) in joints.iter().enumerate() {
            let Ok(index) = u16::try_from(index) else {
                break;
            };
            if let Some(id) = sim.world.assembly_joint(handle, index) {
                sim.world
                    .restore_joint(id, joint.broken, joint.misalignment);
            }
        }
        true
    }

    /// L'état complet d'une assembly vivante, dans le format de [`crate::world::state`] (ADR-168 D1) : ce que le
    /// serveur exporte à chaque tick vers le client qui la pilote. `None` si elle n'existe pas.
    #[must_use]
    pub fn export_assembly_state(&self, handle: Handle) -> Option<Vec<u8>> {
        let (dimension, bodies) = self.routes.get(&handle_key(handle))?;
        let sim = self.dimensions.get(dimension)?;
        let mut state = crate::world::state::AssemblyState {
            bodies: Vec::with_capacity(bodies.len()),
            joints: Vec::new(),
            couplings: sim.world.assembly_coupling_drifts(handle),
            vehicle: sim.world.vehicle_snapshot(handle),
            bogies: sim.world.rail_snapshot(handle),
            moving_surfaces: sim.world.surface_commands(handle),
            exclusions: sim.world.exclusion_snapshots(handle),
        };
        for id in bodies {
            let (position, rotation, linvel, angvel) = sim.world.live_body(*id)?;
            state.bodies.push(crate::world::state::LiveBody {
                position: sim.world.origin().to_world(position),
                rotation,
                linvel,
                angvel,
            });
        }
        for index in 0..sim.world.assembly_joint_count(handle) {
            let broken = crate::world::state::JointSnapshot {
                broken: true,
                drive: None,
            };
            state.joints.push(
                sim.world
                    .assembly_joint_snapshot(handle, index)
                    .unwrap_or(broken),
            );
        }
        Some(state.encode())
    }

    /// Rend à une assembly vivante l'état qu'un serveur a exporté (ADR-168 D1, R-1682) : ses corps posés et réveillés,
    /// ses joints rompus là où l'état les dit rompus, l'état interne de son véhicule. Rien n'est changé si l'état ne
    /// convient pas.
    ///
    /// # Errors
    ///
    /// [`StateError`](crate::world::state::StateError) : un bloc illisible, une assembly inconnue, des comptes qui ne
    /// sont pas les siens, ou un joint intact dans l'état mais rompu ici — l'assembly doit alors se recréer.
    pub fn import_assembly_state(
        &mut self,
        handle: Handle,
        bytes: &[u8],
    ) -> Result<(), crate::world::state::StateError> {
        use crate::world::state::{AssemblyState, StateError};
        let state = AssemblyState::decode(bytes)?;
        let (dimension, bodies) = self
            .routes
            .get(&handle_key(handle))
            .cloned()
            .ok_or(StateError::UnknownAssembly)?;
        let sim = self
            .dimensions
            .get_mut(&dimension)
            .ok_or(StateError::UnknownAssembly)?;
        let joints = sim.world.assembly_joint_count(handle);
        if state.bodies.len() != bodies.len()
            || state.joints.len() != usize::from(joints)
            || state.couplings.len() != sim.world.assembly_coupling_drifts(handle).len()
            || state.vehicle.is_some() != sim.world.vehicle_snapshot(handle).is_some()
            || state.vehicle.as_ref().is_some_and(|vehicle| {
                sim.world.vehicle_snapshot(handle).is_some_and(|live| {
                    live.wheels.len() != vehicle.wheels.len()
                        || live.legs.as_ref().map(|legs| legs.feet.len())
                            != vehicle.legs.as_ref().map(|legs| legs.feet.len())
                        || live.surfaces.len() != vehicle.surfaces.len()
                        || live.envelopes.len() != vehicle.envelopes.len()
                        || live.thermals.len() != vehicle.thermals.len()
                })
            })
            || state.bogies.len() != sim.world.rail_bogie_count(handle)
            || state.moving_surfaces.len() != sim.world.surface_count(handle)
        {
            return Err(StateError::Mismatch);
        }
        for (index, joint) in state.joints.iter().enumerate() {
            let index = u16::try_from(index).map_err(|_| StateError::TooLarge)?;
            if !joint.broken && sim.world.assembly_joint_broken(handle, index) == Some(true) {
                return Err(StateError::Irreconcilable);
            }
        }
        for (id, body) in bodies.iter().zip(&state.bodies) {
            let local = sim.world.origin().to_local(body.position);
            sim.world
                .set_live_body(*id, local, body.rotation, body.linvel, body.angvel);
        }
        for (index, joint) in state.joints.iter().enumerate() {
            if let Some(id) = u16::try_from(index)
                .ok()
                .and_then(|index| sim.world.assembly_joint(handle, index))
            {
                if joint.broken {
                    sim.world.restore_joint(id, true, 0.0);
                } else {
                    // ADR-216 D3 : le moteur reprend la consigne et la rampe du serveur.
                    sim.world.restore_joint_drive(id, joint.drive);
                }
            }
        }
        // ADR-201 D1 : chaque couplage reprend, aux poses qu'on vient de poser, l'écart que le serveur avait à ramener.
        sim.world.restore_coupling_drifts(handle, &state.couplings);
        if let Some(vehicle) = &state.vehicle {
            sim.world.restore_vehicle(handle, vehicle);
        }
        // ADR-218 D9 : les bogies, après les poses : sur la voie, ils retrouvent leur place depuis celle de leur corps.
        sim.world.restore_rail(handle, &state.bogies);
        // ADR-214 D10 : les paires dont la collision est écartée, celles que le serveur tenait.
        sim.world.restore_pair_exclusions(handle, &state.exclusions);
        // ADR-216 D6 : la commande de chaque surface mobile, celle que le serveur tenait.
        if !state.moving_surfaces.is_empty() {
            sim.world
                .set_surface_commands(handle, &state.moving_surfaces);
        }
        Ok(())
    }

    /// Endort une assembly tout juste créée, ses vitesses gelées, comme la gestion d'activité
    /// endort (22.4, ADR-153 D4) : cette gestion la réveillera à portée d'un joueur, et lui
    /// rendra ses vitesses.
    pub fn suspend_assembly(&mut self, handle: Handle) {
        let Some((key, bodies)) = self.routes.get(&handle_key(handle)) else {
            return;
        };
        let (key, root) = (*key, bodies.first().copied());
        if let (Some(sim), Some(root)) = (self.dimensions.get_mut(&key), root) {
            sim.world.suspend_assembly(root);
        }
    }

    /// Répartit la masse d'une assembly entre ses corps sans masse déclarée (ADR-151 D2), au
    /// prorata de celle que leurs densités donnent. Faux si les masses déclarées atteignent
    /// la sienne, ou si ces corps n'en ont aucune ; vrai sans rien faire si tous déclarent
    /// la leur.
    fn share_assembly_mass(
        &mut self,
        dimension: ClusterKey,
        created: &[BodyId],
        bodies: &[AssemblyBody],
        assembly_mass: f32,
    ) -> bool {
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return false;
        };
        let declared: f32 = bodies
            .iter()
            .map(|body| body.desc.mass)
            .filter(|mass| *mass > 0.0)
            .sum();
        let shared: Vec<BodyId> = created
            .iter()
            .zip(bodies)
            .filter(|(_, body)| body.desc.mass <= 0.0)
            .map(|(id, _)| *id)
            .collect();
        if shared.is_empty() {
            return true;
        }
        let computed: f32 = shared
            .iter()
            .filter_map(|id| sim.world.body_mass(*id))
            .sum();
        let remaining = assembly_mass - declared;
        if !(remaining > 0.0 && remaining.is_finite() && computed > 0.0 && computed.is_finite()) {
            return false;
        }
        let factor = remaining / computed;
        for id in shared {
            sim.world.scale_density(id, factor);
        }
        true
    }

    /// Relie les corps créés d'une assembly par ses joints. Faux, sans joint restant, si l'un
    /// est refusé : un rang de corps hors de l'assembly, ou un réglage que le monde refuse.
    fn join_assembly_bodies(
        &mut self,
        dimension: ClusterKey,
        handle: Handle,
        created: &[BodyId],
        joints: &[AssemblyJoint],
    ) -> bool {
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return joints.is_empty();
        };
        for joint in joints {
            let (Some(a), Some(b)) = (created.get(joint.body_a), created.get(joint.body_b)) else {
                sim.world.remove_assembly_joints(handle);
                return false;
            };
            if sim
                .world
                .add_joint(handle, joint.index, *a, *b, &joint.spec)
                .is_err()
            {
                sim.world.remove_assembly_joints(handle);
                return false;
            }
        }
        true
    }

    /// Lie des joints d'une assembly par ses couplages. Faux, sans joint ni couplage restant, si l'un est refusé.
    fn couple_assembly_joints(
        &mut self,
        dimension: ClusterKey,
        handle: Handle,
        couplings: &[AssemblyCoupling],
    ) -> bool {
        if couplings.is_empty() {
            return true;
        }
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return false;
        };
        for coupling in couplings {
            let (Some(a), Some(b)) = (
                sim.world.assembly_joint(handle, coupling.joint_a),
                sim.world.assembly_joint(handle, coupling.joint_b),
            ) else {
                sim.world.remove_assembly_joints(handle);
                return false;
            };
            let spec = crate::joint::CouplingSpec {
                kind: coupling.kind,
                joint_a: a,
                joint_b: b,
                ratio: coupling.ratio,
            };
            if sim
                .world
                .add_coupling(handle, coupling.index, &spec)
                .is_err()
            {
                sim.world.remove_assembly_joints(handle);
                return false;
            }
        }
        true
    }

    /// Retire les corps d'une assembly abandonnée, avant tout enregistrement.
    fn discard_bodies(&mut self, dimension: ClusterKey, created: &[BodyId]) {
        if let Some(sim) = self.dimensions.get_mut(&dimension) {
            for id in created {
                sim.world.remove_body(*id);
            }
        }
    }

    /// Remplace la table des matériaux de la session (`SET_PHYSICS_MATERIALS`, ADR-149) et la
    /// propage : chaque collider et chaque tuile déjà posés prennent le contact de leur index,
    /// dimension après dimension, dans l'ordre des clés (R-1020). Rend le nombre de colliders
    /// mis à jour.
    pub fn set_physics_materials(&mut self, materials: &[PhysicsMaterial]) -> usize {
        self.materials = MaterialTable::from_dm(materials);
        let table = &self.materials;
        self.dimensions
            .values_mut()
            .map(|sim| sim.world.refresh_materials(table))
            .sum()
    }

    /// Le contact de l'index `index` dans la table de la session (ADR-149) : un index absent
    /// ou hors de la table rend le contact neutre, qui garde l'index pour la table suivante.
    #[must_use]
    pub fn material(&self, index: u16) -> ContactMaterial {
        self.materials.resolve(index)
    }

    /// Le contact d'un collider d'assembly : celui de son index s'il en porte un, sinon le
    /// sien.
    fn resolve_material(&self, material: ContactMaterial) -> ContactMaterial {
        if material.index == NO_MATERIAL {
            material
        } else {
            self.materials.resolve(material.index)
        }
    }

    /// Applique `JAM_JOINT` (ADR-151 D6) : grippe le joint de rang `joint` de l'assembly au
    /// désalignement `misalignment`. Faux pour une assembly ou un joint inconnus, ou ce que
    /// [`PhysicsWorld::jam_joint`] refuse.
    pub fn apply_jam_joint(&mut self, handle: Handle, joint: u16, misalignment: f32) -> bool {
        self.assembly_world(handle).is_some_and(|world| {
            world
                .assembly_joint(handle, joint)
                .is_some_and(|id| world.jam_joint(id, misalignment))
        })
    }

    /// Applique `SET_JOINT_MOTORS` (CAP-77, ADR-216 D3) : la consigne de chaque moteur, par le rang de son joint dans
    /// la definition. `None` pour une assembly inconnue ; sinon le nombre de consignes refusées.
    pub fn apply_set_joint_motors(
        &mut self,
        handle: Handle,
        orders: &[(u16, JointOrder)],
    ) -> Option<u32> {
        let world = self.assembly_world(handle)?;
        let mut refused = 0;
        for (joint, order) in orders {
            let taken = world
                .assembly_joint(handle, *joint)
                .is_some_and(|id| world.set_joint_order(id, order));
            refused += u32::from(!taken);
        }
        Some(refused)
    }

    /// Applique `SET_VEHICLE_INPUT` (ADR-159, tranche 3) : l'entrée du siège `driver` d'un véhicule,
    /// et sa présence. `None` pour une assembly inconnue ou qui n'est pas un véhicule ; sinon vrai si
    /// une valeur de l'entrée n'était pas finie (R-1110 : elle compte pour zéro).
    pub fn apply_set_vehicle_input(
        &mut self,
        handle: Handle,
        input: &VehicleInput,
        driver: bool,
    ) -> Option<bool> {
        self.assembly_world(handle)?
            .set_vehicle_input(handle, input, driver)
    }

    /// CAP-124 : pose ce que la déformation a fait de ce qui est monté sur la tôle d'un véhicule (R-1053, R-1100) ; voir
    /// [`PhysicsWorld::set_vehicle_follow`]. `None` si l'assembly n'est pas un véhicule, vrai si quelque chose a changé.
    pub fn apply_vehicle_follow(
        &mut self,
        handle: Handle,
        shift: &crate::FollowShift,
    ) -> Option<bool> {
        self.assembly_world(handle)?
            .set_vehicle_follow(handle, shift)
    }

    /// Applique `SET_PARAMETERS` (ADR-167 D6) : la masse effective de l'assembly — chaque corps mis à l'échelle de sa
    /// masse d'origine, dans le rapport de la masse déclarée — puis, pour un véhicule, ses paramètres natifs. NaN garde
    /// la base ; une masse sans masse déclarée n'a pas de base, et ne change rien. Faux pour une assembly inconnue.
    pub fn apply_set_parameters(&mut self, handle: Handle, mass: f32, tuning: &Tuning) -> bool {
        let key = handle_key(handle);
        let Some((dimension, bodies)) = self.routes.get(&key) else {
            return false;
        };
        let (dimension, bodies) = (*dimension, bodies.clone());
        let declared = self.assembly_masses.get(&key).copied();
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return false;
        };
        if let Some(declared) = declared {
            if mass.is_finite() && mass > 0.0 {
                for body in &bodies {
                    sim.world.scale_body_mass(*body, mass / declared);
                }
            }
        }
        sim.world.set_vehicle_tuning(handle, tuning);
        true
    }

    /// Applique, de `SET_PARAMETERS`, le rapport de chaque couplage de l'assembly (ADR-188 D5) : la valeur absolue de chacun,
    /// à son rang dans la definition ; NaN garde la fiche. Faux pour une assembly inconnue.
    pub fn apply_set_coupling_ratios(
        &mut self,
        handle: Handle,
        magnitudes: &[f32; MAX_COUPLINGS],
    ) -> bool {
        let Some((dimension, _)) = self.routes.get(&handle_key(handle)) else {
            return false;
        };
        let dimension = *dimension;
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return false;
        };
        sim.world.set_coupling_ratios(handle, magnitudes);
        true
    }

    /// Applique `SET_SURFACES` (ADR-214 D4) : la commande et les facteurs d'instance de chaque surface à incidence d'un
    /// véhicule. Rend faux si l'assembly n'est pas un véhicule de ce pilote, ou si la liste n'a pas une entrée par
    /// surface ; rien n'est changé alors.
    pub fn apply_set_surfaces(&mut self, handle: Handle, entries: &[[f32; 3]]) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_surfaces(handle, entries).is_some())
    }

    /// Applique `SET_ENVELOPES` (ADR-214 D7) : la commande du brûleur et le volume de chaque enveloppe d'un véhicule.
    /// Rend faux si l'assembly n'est pas un véhicule de ce pilote, ou si la liste n'a pas une entrée par enveloppe ; rien
    /// n'est changé alors.
    pub fn apply_set_envelopes(&mut self, handle: Handle, entries: &[[f32; 2]]) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_envelopes(handle, entries).is_some())
    }

    /// Monte les enveloppes plus légères que l'air d'un véhicule tout juste attaché (ADR-214 D7) ; voir
    /// [`PhysicsWorld::attach_envelopes`]. Sans effet si l'assembly n'y vit pas.
    pub fn attach_envelopes(
        &mut self,
        dimension: u64,
        handle: Handle,
        bodies: &[BodyId],
        mounts: &[crate::EnvelopeMount],
    ) {
        if let Some(sim) = self.handle_sim_mut(dimension, handle) {
            sim.world.attach_envelopes(handle, bodies, mounts);
        }
    }

    /// Applique `SET_THRUSTERS` (ADR-204 D3, D8) : la commande de chaque propulseur d'un véhicule, et son niveau avec
    /// `levels`. Faux pour une assembly inconnue, qui n'est pas un véhicule, ou dont le nombre de propulseurs diffère.
    pub fn apply_set_thrusters(
        &mut self,
        handle: Handle,
        commands: &[f32],
        levels: Option<&[f32]>,
    ) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_thrusters(handle, commands, levels).is_some())
    }

    /// Applique `SET_LEG_COMMAND` (ADR-219 D3, D9) : la commande d'un marcheur, `orders` les points d'appui imposés, par rang
    /// de patte, au repère local du monde. Faux, sans rien changer, pour une assembly sans marcheur, une allure ou une patte
    /// qu'il n'a pas, ou un point qui n'est pas fini.
    pub fn apply_set_leg_command(
        &mut self,
        handle: Handle,
        axes: LegAxes,
        gait: Option<usize>,
        orders: &[(usize, DVec3)],
    ) -> bool {
        self.assembly_world(handle).is_some_and(|world| {
            let Some(legs) = world.vehicle_legs(handle) else {
                return false;
            };
            let origin = world.origin();
            let mut feet = vec![None; legs.feet.len()];
            for &(leg, point) in orders {
                match feet.get_mut(leg) {
                    Some(slot) => *slot = Some(origin.to_local(point)),
                    None => return false,
                }
            }
            world
                .set_leg_command(
                    handle,
                    &crate::LegCommand {
                        forward: axes.forward,
                        turn: axes.turn,
                        strafe: axes.strafe,
                        height: axes.height,
                        gait,
                        feet,
                    },
                )
                .is_some()
        })
    }

    /// Applique `RESUME_LEGS` (ADR-219 D8) : rend à un marcheur tout juste né la marche que sa sauvegarde gardait. Faux, sans
    /// rien changer, pour des octets illisibles, une assembly sans marcheur, un autre nombre de pattes, ou une allure
    /// qu'il n'a pas : il part alors du repos.
    pub fn apply_resume_legs(&mut self, handle: Handle, bytes: &[u8]) -> bool {
        let Ok((saved, feet)) = crate::world::state::decode_walker(bytes) else {
            return false;
        };
        self.assembly_world(handle)
            .is_some_and(|world| world.resume_legs(handle, &saved, &feet))
    }

    /// Applique `SET_MOVING_SURFACES` (ADR-216 D6) : la commande de chaque surface mobile d'une assembly. Faux pour une assembly
    /// inconnue, sans surface, ou dont le nombre de surfaces diffère.
    pub fn apply_set_moving_surfaces(&mut self, handle: Handle, commands: &[f32]) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_surface_commands(handle, commands).is_some())
    }

    /// Pose les surfaces mobiles d'une assembly tout juste créée (ADR-216 D6), sur ses corps `created`. Faux, sans rien
    /// poser, pour une assembly absente ou un refus.
    pub fn attach_moving_surfaces(
        &mut self,
        dimension: u64,
        handle: Handle,
        created: &[BodyId],
        specs: &[crate::MovingSurfaceSpec],
    ) -> bool {
        self.handle_sim_mut(dimension, handle).is_some_and(|sim| {
            sim.world
                .attach_moving_surfaces(handle, created, specs)
                .is_ok()
        })
    }

    /// Applique `SET_WHEEL_TORQUES` (R-1082, ADR-167 D9) : le couple de chaque roue d'un véhicule. Faux pour une
    /// assembly inconnue, qui n'est pas un véhicule, ou dont le nombre de roues diffère.
    pub fn apply_set_wheel_torques(&mut self, handle: Handle, torques: &[f32]) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_wheel_torques(handle, torques).is_some())
    }

    /// Applique `SET_TRACK_TORQUES` (ADR-217 D3) : le couple du barbotin de chaque chenille d'un véhicule. Faux pour une
    /// assembly inconnue, qui n'a pas de chenille, ou dont le nombre de chenilles diffère.
    pub fn apply_set_track_torques(&mut self, handle: Handle, torques: &[f32]) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_track_torques(handle, torques).is_some())
    }

    /// Applique `BREAK_JOINT` (ADR-151 D5) : rompt le joint de rang `joint` de l'assembly. Faux
    /// pour une assembly ou un joint inconnus, ou déjà rompu.
    pub fn apply_break_joint(&mut self, handle: Handle, joint: u16) -> bool {
        self.assembly_world(handle).is_some_and(|world| {
            world
                .assembly_joint(handle, joint)
                .is_some_and(|id| world.break_joint(id))
        })
    }

    /// Rend tournant le moteur d'un véhicule tout juste créé (ADR-198 D2, drapeau `ENGINE_RUNNING` de `CREATE_ASSEMBLY`).
    /// Faux si l'assembly est inconnue ou n'est pas un véhicule.
    pub fn start_vehicle_engine(&mut self, handle: Handle) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.start_vehicle_engine(handle))
    }

    /// Applique `SET_ENERGY` (ADR-176 D3, ADR-182) : les réserves d'un véhicule ; NaN garde la valeur. Faux si
    /// l'assembly est inconnue ou n'est pas un véhicule.
    pub fn apply_set_energy(&mut self, handle: Handle, stores: [f32; MAX_STORES]) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_vehicle_energy(handle, stores))
    }

    /// Applique `SET_WEAR` (ADR-176 D4) : l'usure de la roue de rang `wheel` ; NaN garde la valeur. Faux si l'assembly est
    /// inconnue, n'est pas un véhicule, ou n'a pas cette roue.
    pub fn apply_set_wear(&mut self, handle: Handle, wheel: usize, wear: f32) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_wheel_wear(handle, wheel, wear))
    }

    /// Applique `SET_WET` (ADR-176 D5) : le mouillé de la route sous le véhicule ; NaN garde la valeur. Faux si l'assembly
    /// est inconnue ou n'est pas un véhicule.
    pub fn apply_set_wet(&mut self, handle: Handle, wet: f32) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_vehicle_wet(handle, wet))
    }

    /// Applique `SET_SENSOR` (ADR-174 D5) : le capteur déclaré de rang `index`, sur le corps de node racine
    /// `body_node` de l'assembly. Faux pour une assembly, un corps ou une forme inconnus, ou une taille invalide.
    pub fn apply_set_sensor(&mut self, sensor: &ax_model::dm::commands::SetSensor) -> bool {
        let Some((dimension, bodies)) = self.routes.get(&handle_key(sensor.handle)) else {
            return false;
        };
        let dimension = *dimension;
        let bodies = bodies.clone();
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return false;
        };
        let Some(body) = bodies
            .iter()
            .copied()
            .find(|body| sim.world.body_node(*body) == Some(sensor.body_node))
        else {
            return false;
        };
        let f = sensor.frame;
        sim.world.set_declared_sensor(
            sensor.handle,
            body,
            sensor.index,
            (
                Vec3::new(f[0], f[1], f[2]),
                Quat::from_xyzw(f[3], f[4], f[5], f[6]),
            ),
            sensor.shape,
            sensor.size,
        )
    }

    /// Applique `ATTACH` (ADR-171 D6) : l'attache entre le corps de node racine `a_node` de `a` et
    /// celui de `b`, ou un point du monde quand `b` est absent. Les deux assemblies vivent dans la
    /// même dimension. Refusée — une extrémité inconnue, deux dimensions, un réglage invalide —, elle
    /// émet un `DETACH_ATTACHMENT` de cause `REFUSED`, pour que Java ne la croie pas posée. Vrai si
    /// elle est créée.
    pub fn apply_attach(&mut self, attach: &Attach) -> bool {
        let refused = |driver: &mut Self| {
            let other = (!attach.b.is_absent()).then_some(attach.b);
            if let Some((dimension, _)) = driver.routes.get(&handle_key(attach.a)) {
                let dimension = *dimension;
                if let Some(sim) = driver.dimensions.get_mut(&dimension) {
                    sim.world
                        .push_attachment_event(attachment_refused(attach.a, other, attach.id));
                }
            }
            false
        };
        let frame = |values: [f32; 7]| {
            (
                Vec3::new(values[0], values[1], values[2]),
                Quat::from_xyzw(values[3], values[4], values[5], values[6]),
            )
        };
        let Some((dimension, _)) = self.routes.get(&handle_key(attach.a)) else {
            return refused(self);
        };
        let dimension = *dimension;
        // Un identifiant ne nomme qu'une attache, toutes grappes comprises : c'est par lui seul qu'on la défait.
        if self
            .dimensions
            .values()
            .any(|sim| sim.world.holds_attachment(attach.id))
        {
            return refused(self);
        }
        // ADR-207 D1 : un ensemble attaché vit dans une seule grappe ; une attache entre deux grappes d'une dimension
        // fait d'abord passer l'ensemble de `b` dans celle de `a`.
        if let Some((other, _)) = self.routes.get(&handle_key(attach.b)) {
            let other = *other;
            if other.0 == dimension.0 && other != dimension {
                let ensemble = self.dimensions[&other].world.attached_ensemble(attach.b);
                if !self.migrate(other, dimension, &ensemble, DVec3::ZERO) {
                    return refused(self);
                }
            }
        }
        let bodies = self.routes[&handle_key(attach.a)].1.clone();
        let other = if attach.b.is_absent() {
            None
        } else {
            match self.routes.get(&handle_key(attach.b)) {
                Some((other_dimension, other_bodies)) if *other_dimension == dimension => {
                    Some(other_bodies.clone())
                }
                _ => return refused(self),
            }
        };
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return refused(self);
        };
        let body_of = |world: &PhysicsWorld, list: &[BodyId], node: u32| {
            list.iter()
                .copied()
                .find(|body| world.body_node(*body) == Some(node))
        };
        let Some(body) = body_of(&sim.world, &bodies, attach.a_node) else {
            return refused(self);
        };
        let end = match other {
            None => AttachEnd::World(sim.world.origin().to_local(DVec3::new(
                attach.world[0],
                attach.world[1],
                attach.world[2],
            ))),
            Some(list) => match body_of(&sim.world, &list, attach.b_node) {
                Some(other_body) => AttachEnd::Body {
                    assembly: attach.b,
                    body: other_body,
                    frame: frame(attach.b_frame),
                },
                None => return refused(self),
            },
        };
        let spec = AttachmentSpec {
            kind: attach.kind,
            frame_a: frame(attach.a_frame),
            max_force: attach.max_force,
            max_torque: attach.max_torque,
            cone: attach.cone,
            length: attach.length,
            min_length: attach.min_length,
            max_length: attach.max_length,
            speed: attach.speed,
        };
        if sim
            .world
            .attach(attach.id, attach.a, body, end, &spec)
            .is_ok()
        {
            true
        } else {
            refused(self)
        }
    }

    /// Applique `DETACH` : défait l'attache `id`, où qu'elle vive. Faux si elle est inconnue.
    pub fn apply_detach(&mut self, id: u32) -> bool {
        self.dimensions.values_mut().any(|sim| sim.world.detach(id))
    }

    /// Applique `SET_ATTACHMENT_LENGTH` (ADR-171 D5) : la longueur cible du treuil `id`. Faux pour une
    /// attache inconnue ou qui n'est pas un treuil.
    pub fn apply_set_attachment_length(&mut self, id: u32, target: f32) -> bool {
        self.dimensions
            .values_mut()
            .any(|sim| sim.world.set_attachment_target(id, target))
    }

    /// Applique `SET_ATTACHMENT_FEEDS` (ADR-229, CAP-102) : ce qui coule à travers l'attache `id`. Rend le nombre de valeurs
    /// refusées ; une attache inconnue — elle vient de rompre — ou un ancrage au monde en refuse une.
    pub fn apply_set_attachment_feeds(
        &mut self,
        id: u32,
        limits: [[f32; MAX_STORES]; 2],
        feeds: &[AttachmentFeed],
    ) -> u32 {
        self.dimensions
            .values_mut()
            .find_map(|sim| sim.world.set_attachment_feeds(id, limits, feeds))
            .unwrap_or(1)
    }

    /// Le monde de la dimension où vit une assembly.
    fn assembly_world(&mut self, handle: Handle) -> Option<&mut PhysicsWorld> {
        let (dimension, _) = self.routes.get(&handle_key(handle))?;
        let dimension = *dimension;
        self.dimensions
            .get_mut(&dimension)
            .map(|sim| &mut sim.world)
    }

    /// Applique `REMOVE_ASSEMBLY` : retire tous les corps de l'assembly et son routage.
    /// Rend vrai si l'un existait.
    pub fn apply_remove_assembly(&mut self, handle: Handle) -> bool {
        self.assembly_masses.remove(&handle_key(handle));
        self.exports.remove(&handle_key(handle));
        let Some((dimension, bodies)) = self.routes.remove(&handle_key(handle)) else {
            return false;
        };
        let Some(sim) = self.dimensions.get_mut(&dimension) else {
            return false;
        };
        sim.world.remove_assembly_joints(handle);
        let mut removed = false;
        for body in bodies {
            removed |= sim.world.remove_body(body);
        }
        removed
    }

    /// Applique `SET_KINEMATIC` : la pose monde imposée est ramenée au repère
    /// local de la dimension par l'origine flottante. Une assembly **figée** y est menée tout entière, d'un mouvement
    /// réparti sur les sous-pas du prochain pas (ADR-183 D4) ; le corps de rang `body` autre que le racine y va seul,
    /// les autres restent où ils sont (ADR-204 D7). Un corps inconnu, ou un autre corps d'une assembly qui n'est pas
    /// figée, est sans effet.
    pub fn apply_set_kinematic(
        &mut self,
        handle: Handle,
        body: u16,
        world_position: DVec3,
        rotation: Quat,
    ) {
        let Some((dimension, id)) = self.assembly_body_of(handle, body) else {
            return;
        };
        let root = is_root_rank(body);
        if let Some(sim) = self.dimensions.get_mut(&dimension) {
            let local = sim.world.origin().to_local(world_position);
            if root {
                if !sim.world.drive_frozen(handle, local, rotation) {
                    sim.world.set_kinematic_pose(id, local, rotation);
                }
            } else {
                sim.world.drive_frozen_body(handle, id, local, rotation);
            }
        }
    }

    /// Applique `SET_LOADS` (CAP-34, ADR-217 D7) : les charges portées de l'assembly, chacune sur le corps de son rang
    /// ([`ax_model::dm::commands::ROOT_BODY`] et 0 pour le corps racine). La liste remplace la précédente : un corps
    /// qu'aucune charge acceptée ne nomme n'en porte plus. Une charge à rang inconnu, à masse négative, non finie ou
    /// au-delà de [`ax_model::dm::commands::MAX_LOAD_MASS`], à côté non strictement positif, à valeur non finie ou à
    /// rotation non unitaire est refusée (R-1110). `None` pour une assembly inconnue ; sinon le nombre de refus.
    pub fn apply_set_loads(&mut self, handle: Handle, loads: &[(u16, BodyLoad)]) -> Option<u32> {
        let (dimension, bodies) = self.routes.get(&handle_key(handle))?;
        let (dimension, bodies) = (*dimension, bodies.clone());
        let mut carried: Vec<Vec<BodyLoad>> = vec![Vec::new(); bodies.len()];
        let mut refused = 0;
        for (body, load) in loads {
            let rank = if is_root_rank(*body) {
                0
            } else {
                usize::from(*body)
            };
            match carried.get_mut(rank) {
                Some(list) if load.is_valid() => list.push(BodyLoad {
                    rotation: load.rotation.normalize(),
                    ..*load
                }),
                _ => refused += 1,
            }
        }
        let sim = self.dimensions.get_mut(&dimension)?;
        for (id, list) in bodies.iter().zip(&carried) {
            sim.world.set_body_loads(*id, list);
        }
        Some(refused)
    }

    /// Applique `SET_PROPELLERS` (ADR-213 D4) : l'hélice de chaque propulseur d'un véhicule ; voir
    /// [`crate::PhysicsWorld::set_propellers`]. `None` pour une assembly inconnue ou qui n'est pas un véhicule ; sinon
    /// le nombre de refus.
    pub fn apply_set_propellers(
        &mut self,
        handle: Handle,
        propellers: &[(u16, ax_vehicle::thruster::Propeller)],
    ) -> Option<u32> {
        let (dimension, _) = self.routes.get(&handle_key(handle))?;
        let dimension = *dimension;
        self.dimensions
            .get_mut(&dimension)?
            .world
            .set_propellers(handle, propellers)
    }

    /// Applique `SET_GIMBALS` (ADR-213 D5, A247) : la poussée vectorielle de chaque propulseur d'un véhicule ; voir
    /// [`crate::PhysicsWorld::set_gimbals`]. `None` pour une assembly inconnue ou qui n'est pas un véhicule ; sinon le
    /// nombre de refus.
    pub fn apply_set_gimbals(
        &mut self,
        handle: Handle,
        gimbals: &[(u16, ax_vehicle::thruster::Gimbal)],
    ) -> Option<u32> {
        let (dimension, _) = self.routes.get(&handle_key(handle))?;
        let dimension = *dimension;
        self.dimensions
            .get_mut(&dimension)?
            .world
            .set_gimbals(handle, gimbals)
    }

    /// Applique `SET_WHEEL_RETRACTS` (ADR-228, CAP-100) : l'escamotage des roues d'un véhicule ; voir
    /// [`crate::PhysicsWorld::set_wheel_retracts`]. `None` pour une assembly inconnue ou qui n'est pas un véhicule ; sinon
    /// le nombre de refus.
    pub fn apply_set_wheel_retracts(
        &mut self,
        handle: Handle,
        retracts: &[(u16, ax_vehicle::retract::Retract)],
    ) -> Option<u32> {
        self.assembly_world(handle)?
            .set_wheel_retracts(handle, retracts)
    }

    /// Applique `SET_RETRACTIONS` (ADR-228, CAP-100) : la commande et la position de l'escamotage de chaque roue. Rend faux,
    /// sans rien changer, si l'assembly n'est pas un véhicule de ce pilote ou si la liste n'a pas une entrée par roue.
    pub fn apply_set_retractions(&mut self, handle: Handle, entries: &[crate::Retraction]) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_retractions(handle, entries).is_some())
    }

    /// Applique `SET_TEMPERATURES` (ADR-214 D6, D7) : les températures qu'une sauvegarde a gardées ; voir
    /// [`crate::PhysicsWorld::set_temperatures`]. Sans effet pour une assembly inconnue.
    pub fn apply_set_temperatures(&mut self, handle: Handle, envelopes: &[f32], thermals: &[f32]) {
        let Some((dimension, _)) = self.routes.get(&handle_key(handle)) else {
            return;
        };
        let dimension = *dimension;
        if let Some(entry) = self.dimensions.get_mut(&dimension) {
            entry.world.set_temperatures(handle, envelopes, thermals);
        }
    }

    /// Applique `SET_PAIR_EXCLUSION` (ADR-214 D10, CAP-98) : écarte la collision de deux assemblies de la même dimension jusqu'à
    /// ce qu'elles soient dégagées ; voir [`crate::PhysicsWorld::exclude_pair`]. Rend faux, sans effet, si l'une est inconnue ou
    /// si elles ne sont pas de la même dimension.
    pub fn apply_set_pair_exclusion(
        &mut self,
        a: Handle,
        b: Handle,
        margin: f32,
        clear_ticks: u16,
        max_ticks: u16,
    ) -> bool {
        let (Some((first, _)), Some((second, _))) = (
            self.routes.get(&handle_key(a)),
            self.routes.get(&handle_key(b)),
        ) else {
            return false;
        };
        if first != second {
            return false;
        }
        let dimension = *first;
        self.dimensions.get_mut(&dimension).is_some_and(|entry| {
            entry
                .world
                .exclude_pair(a, b, margin, clear_ticks, max_ticks)
        })
    }

    /// Applique `SET_ROTORS` (ADR-214 D5) : le rotor de chaque propulseur d'un véhicule ; voir
    /// [`crate::PhysicsWorld::set_rotors`]. `None` pour une assembly inconnue ou qui n'est pas un véhicule ; sinon le
    /// nombre de refus.
    pub fn apply_set_rotors(
        &mut self,
        handle: Handle,
        rotors: &[(u16, ax_vehicle::thruster::Rotor)],
    ) -> Option<u32> {
        let (dimension, _) = self.routes.get(&handle_key(handle))?;
        let dimension = *dimension;
        self.dimensions
            .get_mut(&dimension)?
            .world
            .set_rotors(handle, rotors)
    }

    /// Applique `SET_WATER` (ADR-213 D2) : les flotteurs, la traînée et l'amortissement dans l'eau d'une assembly. Chaque
    /// flotteur va au corps de son rang ([`ax_model::dm::commands::ROOT_BODY`] et 0 pour le corps racine) ; un corps
    /// qu'aucun ne nomme garde ses octants. La traînée déclarée se partage entre les corps selon le volume de leurs
    /// cellules ; l'amortissement vaut pour chacun. La description remplace la précédente. Un flotteur à rang inconnu ou
    /// que [`crate::world::BodyFloat::is_valid`] refuse, une traînée hors de `[0, MAX_WATER_DRAG]` ou un amortissement
    /// hors de `[0, MAX_WATER_DAMPING]` sont refusés et ignorés (R-1110). `None` pour une assembly inconnue ; sinon le
    /// nombre de refus.
    pub fn apply_set_water(
        &mut self,
        handle: Handle,
        floats: &[(u16, crate::world::BodyFloat)],
        drag: Option<Vec3>,
        damping: Option<f32>,
    ) -> Option<u32> {
        use ax_model::dm::commands::{MAX_WATER_DAMPING, MAX_WATER_DRAG};
        let (dimension, bodies) = self.routes.get(&handle_key(handle))?;
        let (dimension, bodies) = (*dimension, bodies.clone());
        let mut carried: Vec<Vec<crate::world::BodyFloat>> = vec![Vec::new(); bodies.len()];
        let mut refused = 0;
        for (body, float) in floats {
            let rank = if is_root_rank(*body) {
                0
            } else {
                usize::from(*body)
            };
            match carried.get_mut(rank) {
                Some(list) if float.is_valid() => list.push(*float),
                _ => refused += 1,
            }
        }
        let drag = match drag {
            Some(drag)
                if drag.is_finite()
                    && drag.min_element() >= 0.0
                    && drag.max_element() <= MAX_WATER_DRAG =>
            {
                Some(drag)
            }
            Some(_) => {
                refused += 1;
                None
            }
            None => None,
        };
        let damping = match damping {
            Some(damping) if (0.0..=MAX_WATER_DAMPING).contains(&damping) => Some(damping),
            Some(_) => {
                refused += 1;
                None
            }
            None => None,
        };
        let sim = self.dimensions.get_mut(&dimension)?;
        let volumes: Vec<f32> = bodies
            .iter()
            .zip(&carried)
            .map(|(id, list)| sim.world.body_cell_volume(*id, list))
            .collect();
        let total: f32 = volumes.iter().sum();
        for ((id, list), volume) in bodies.iter().zip(carried).zip(volumes) {
            let share = if total > 0.0 { volume / total } else { 0.0 };
            sim.world.set_body_water(
                *id,
                crate::world::BodyWater {
                    floats: list,
                    drag: drag.map(|drag| drag * share),
                    damping,
                },
            );
        }
        Some(refused)
    }

    /// La grappe et le corps de rang `body` d'une assembly, dans l'ordre de `bodies` de sa definition (ADR-204 D7) :
    /// [`ax_model::dm::commands::ROOT_BODY`] et 0 désignent le corps racine. `None` pour une assembly ou un rang inconnus.
    #[must_use]
    pub fn assembly_body_of(&self, handle: Handle, body: u16) -> Option<(ClusterKey, BodyId)> {
        let (dimension, bodies) = self.routes.get(&handle_key(handle))?;
        let rank = if is_root_rank(body) {
            0
        } else {
            usize::from(body)
        };
        bodies.get(rank).map(|id| (*dimension, *id))
    }

    /// Applique `SET_PILOTED` (ADR-192 D5) : un joueur est, ou n'est plus, aux commandes d'une assembly. Faux pour
    /// une assembly inconnue.
    pub fn set_piloted(&mut self, handle: Handle, piloted: bool) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_piloted(handle, piloted))
    }

    /// Applique `SET_FROZEN` (ADR-183 D3) : fige une assembly, ou la rend au moteur, à l'arrêt. Faux pour une assembly
    /// inconnue.
    pub fn set_frozen(&mut self, handle: Handle, frozen: bool) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_frozen(handle, frozen))
    }

    /// Applique `SET_SPEED_LIMIT` (ADR-211 D6, CAP-107) : la borne linéaire de chaque corps de l'assembly, dans la
    /// grappe qui la porte. Rend faux pour une assembly inconnue ou une valeur hors domaine.
    pub fn set_speed_limit(&mut self, handle: Handle, max_linear: f32) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_assembly_speed_limit(handle, max_linear))
    }

    /// Applique `SET_ASSEMBLY_VELOCITY` (ADR-211 D10, CAP-114) dans la grappe qui porte l'assembly.
    pub fn set_assembly_velocity(
        &mut self,
        handle: Handle,
        linear: Option<Vec3>,
        angular: Option<Vec3>,
    ) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_assembly_velocity(handle, linear, angular))
    }

    /// Applique `SET_ASSEMBLY_POSE` (ADR-168, précision 6c-C2) : chaque corps **cinématique** de l'assembly dont
    /// le node figure reçoit sa pose monde pour le pas suivant, ramenée au repère local par l'origine flottante. Un corps
    /// simulé n'est jamais déplacé ; une pose non finie, un node absent sont ignorés.
    pub fn apply_assembly_pose(&mut self, handle: Handle, poses: &[(u32, DVec3, Quat)]) {
        let Some((dimension, bodies)) = self.routes.get(&handle_key(handle)) else {
            return;
        };
        let Some(sim) = self.dimensions.get_mut(dimension) else {
            return;
        };
        for &(node, position, rotation) in poses {
            if !position.is_finite()
                || !rotation.is_finite()
                || rotation.length_squared() <= f32::EPSILON
            {
                continue;
            }
            let rotation = rotation.normalize();
            if let Some(&body) = bodies
                .iter()
                .find(|&&body| sim.world.body_node(body) == Some(node))
            {
                if sim.world.is_kinematic(body) {
                    let local = sim.world.origin().to_local(position);
                    sim.world.set_kinematic_pose(body, local, rotation);
                }
            }
        }
    }

    /// Applique `APPLY_IMPULSE` au corps de rang `body` (ADR-204 D7).
    pub fn apply_impulse(
        &mut self,
        handle: Handle,
        body: u16,
        impulse: Vec3,
        point: Vec3,
        at_point: bool,
    ) {
        if let Some((dimension, id)) = self.assembly_body_of(handle, body) {
            if let Some(sim) = self.dimensions.get_mut(&dimension) {
                sim.world.apply_impulse(id, impulse, point, at_point);
            }
        }
    }

    /// Applique `MOVE_ASSEMBLY` (ADR-183 D2) : le corps racine arrive à la pose monde demandée, les autres corps de
    /// l'assembly et ceux des assemblies que des attaches lui relient suivent d'un même mouvement rigide ; `reset` met
    /// leurs vitesses à zéro. Sans effet sur une assembly absente ou une pose non finie.
    pub fn move_assembly(
        &mut self,
        handle: Handle,
        world_position: DVec3,
        rotation: Quat,
        reset: bool,
    ) {
        if !world_position.is_finite() {
            return;
        }
        let Some((mut key, bodies)) = self.routes.get(&handle_key(handle)).cloned() else {
            return;
        };
        // ADR-207 D2 : au serveur, une téléportation qui quitte sa grappe va dans celle d'arrivée, neuve s'il le faut,
        // sans attendre le seuil ; l'ensemble y arrive porté d'un multiple de 16 blocs, au bit près entre ses corps, et
        // le pas qui reste se fait dans la grappe d'arrivée, près de son origine.
        if self.mode == SimMode::Server {
            let ensemble = self.dimensions[&key].world.attached_ensemble(handle);
            let target = self.teleport_cluster(key, &ensemble, world_position);
            if target != Some(key.1) {
                let root = bodies
                    .first()
                    .and_then(|id| self.dimensions[&key].world.pose(*id))
                    .map(|pose| {
                        self.dimensions[&key]
                            .world
                            .origin()
                            .to_world(pose.translation)
                    });
                let carry = root.map_or(DVec3::ZERO, |root| {
                    section_origin(world_position) - section_origin(root)
                });
                let to = match target {
                    Some(cluster) => (key.0, cluster),
                    None => self.new_cluster(key.0, section_origin(world_position)),
                };
                if self.migrate(key, to, &ensemble, carry) {
                    key = to;
                    self.reassign_world_content(key.0);
                }
            }
        }
        if let Some(sim) = self.dimensions.get_mut(&key) {
            let local = sim.world.origin().to_local(world_position);
            sim.world.move_assembly(handle, local, rotation, reset);
        }
    }

    /// Applique `APPLY_FORCE` : une force en repère monde sur le corps de rang `body` — le racine pour
    /// [`ax_model::dm::commands::ROOT_BODY`] (ADR-204 D7) —, au centre de masse ou en un point de son repère, pendant le
    /// prochain pas (ADR-183 D1). Sans effet sur une assembly ou un corps absents, ou endormis par l'activité.
    pub fn apply_force(
        &mut self,
        handle: Handle,
        body: u16,
        force: Vec3,
        point: Vec3,
        at_point: bool,
    ) {
        if let Some((dimension, id)) = self.assembly_body_of(handle, body) {
            if let Some(sim) = self.dimensions.get_mut(&dimension) {
                sim.world.apply_force(id, force, at_point.then_some(point));
            }
        }
    }

    /// Applique `APPLY_TORQUE` : un couple en repère monde sur le corps de rang `body`, pendant le prochain pas
    /// (ADR-183 D1, ADR-204 D7).
    pub fn apply_torque(&mut self, handle: Handle, body: u16, torque: Vec3) {
        if let Some((dimension, id)) = self.assembly_body_of(handle, body) {
            if let Some(sim) = self.dimensions.get_mut(&dimension) {
                sim.world.apply_torque(id, torque);
            }
        }
    }

    /// Applique `SET_BODY_FORCES` (ADR-204 D7) : les forces et les couples des contrôleurs d'une assembly, chacun sur le
    /// corps de son rang, tenus pendant les sous-pas du prochain pas puis oubliés. Une entrée qui nomme un corps inconnu
    /// est écartée. Rend le nombre d'entrées posées.
    pub fn apply_set_body_forces(&mut self, handle: Handle, pushes: &[BodyPush]) -> usize {
        let mut posed = 0;
        for push in pushes {
            let Some((dimension, id)) = self.assembly_body_of(handle, push.body) else {
                continue;
            };
            if let Some(sim) = self.dimensions.get_mut(&dimension) {
                posed += usize::from(sim.world.push_body(id, push));
            }
        }
        posed
    }

    /// Règle l'échelle des distances d'une dimension (CAP-113, ADR-207 D5) : toutes ses grappes, celles qui naîtront
    /// ensuite et celles que le pilote recrée après les avoir détruites vides la reçoivent. `DistanceScale::NONE` la
    /// retire.
    pub fn set_distance_scale(&mut self, dimension: u64, scale: DistanceScale) {
        if scale.is_none() {
            self.scales.remove(&dimension);
        } else {
            self.scales.insert(dimension, scale);
        }
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            sim.world.set_distance_scale(scale);
        }
    }

    /// Pose (`Some`) ou retire (`None`) l'échelle des distances propre à une assembly (A181, CAP-117), dans la grappe qui
    /// la porte : elle remplace pour son ensemble celle de la dimension — une échelle de 1 l'en exempte. Le réglage suit
    /// l'assembly d'une grappe à l'autre et part avec elle. Faux, sans rien changer, pour une assembly inconnue.
    pub fn set_assembly_distance_scale(
        &mut self,
        handle: Handle,
        setting: Option<DistanceScale>,
    ) -> bool {
        self.assembly_world(handle)
            .is_some_and(|world| world.set_assembly_distance_scale(handle, setting))
    }

    /// L'échelle des distances propre à une assembly (A181) ; `None` sans réglage ou pour une assembly inconnue.
    #[must_use]
    pub fn assembly_own_distance_scale(&self, handle: Handle) -> Option<DistanceScale> {
        self.assembly_world_ref(handle)?
            .assembly_own_distance_scale(handle)
    }

    /// L'échelle des distances d'une dimension ; [`DistanceScale::NONE`] sans réglage.
    #[must_use]
    pub fn distance_scale(&self, dimension: u64) -> DistanceScale {
        self.scales
            .get(&dimension)
            .copied()
            .unwrap_or(DistanceScale::NONE)
    }

    /// Applique `SET_DIMENSION_ENV` : gravité, vent et fluide d'une dimension,
    /// créée au besoin (§10.6).
    ///
    /// L'environnement est aussi **gardé par le pilote** : un monde détruit faute
    /// d'assembly et de joueur (R-610) le retrouve à sa recréation (ADR-123 §1).
    pub fn apply_dimension_env(
        &mut self,
        dimension: u64,
        gravity: Vec3,
        wind: Vec3,
        fluid: Option<FluidEnvironment>,
    ) {
        self.apply_dimension_env_with_air(dimension, gravity, wind, fluid, None);
    }

    /// [`apply_dimension_env`](Self::apply_dimension_env) avec l'air déclaré de la dimension (ADR-214 D1) : `None`
    /// rend l'air standard, [`crate::forces::STANDARD_AIR_DENSITY`] à toute altitude, au bit près d'avant ADR-214.
    pub fn apply_dimension_env_with_air(
        &mut self,
        dimension: u64,
        gravity: Vec3,
        wind: Vec3,
        fluid: Option<FluidEnvironment>,
        air: Option<AirEnvironment>,
    ) {
        self.envs.insert(
            dimension,
            DimensionEnv {
                gravity,
                wind,
                fluid,
                air,
                gusts: None,
            },
        );
        // Sans contenu, l'environnement n'a pas de lieu : un monde neuf naît à zéro, et son origine suivra son premier
        // contenu tant qu'il reste vide (ADR-207 D2). Toutes les grappes de la dimension le reçoivent.
        if self.first_cluster(dimension).is_none() {
            self.new_cluster(dimension, DVec3::ZERO);
        }
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            sim.world.set_gravity(gravity);
            sim.world.set_wind(wind);
            sim.world.set_fluid(fluid);
            sim.world.set_air(air);
            sim.world.set_gusts(None);
        }
    }

    /// Les rafales d'une dimension (ADR-214 D2), posées après son environnement : un `SET_DIMENSION_ENV` qui les porte
    /// les règle ici, un qui ne les porte pas les a déjà retirées. Sans environnement réglé, sans effet.
    pub fn set_dimension_gusts(&mut self, dimension: u64, gusts: Option<Gusts>) {
        let Some(env) = self.envs.get_mut(&dimension) else {
            return;
        };
        env.gusts = gusts;
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            sim.world.set_gusts(gusts);
        }
    }

    /// Pose les zones d'environnement d'une dimension (`SET_ENV_ZONES`, ADR-214 D3) dans toutes ses grappes, et les garde
    /// pour celles qui naîtront ; une liste vide les retire.
    pub fn set_env_zones(&mut self, dimension: u64, zones: Vec<crate::zones::EnvironmentZone>) {
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            sim.world.set_zones(zones.clone());
        }
        if zones.is_empty() {
            self.env_zones.remove(&dimension);
        } else {
            self.env_zones.insert(dimension, zones);
        }
    }

    /// Recale l'horloge des rafales de toutes les grappes d'une dimension sur le tick `tick` du serveur
    /// (`SET_ENV_CLOCK`, ADR-214 D2), et la garde pour les grappes qui naîtront.
    pub fn set_env_clock(&mut self, dimension: u64, tick: u64) {
        self.env_clocks.insert(dimension, tick);
        for (_, sim) in self
            .dimensions
            .range_mut((dimension, 0)..=(dimension, u32::MAX))
        {
            sim.world.set_env_clock(tick);
        }
    }

    /// Déplace les ensembles attachés de `assemblies` de la grappe `from` à la grappe `to` de la même dimension
    /// (ADR-207 D1), en coordonnées du monde. Deux mondes d'origines différentes passent par un monde de transit qui se
    /// rebase de l'une à l'autre ([`PhysicsWorld::rebase`]) ; `carry`, un multiple exact de 16 blocs, déplace en plus
    /// tout l'ensemble d'un même écart pendant le transit, au bit près entre ses corps (téléportation lointaine). Le
    /// routage suit. Faux, rien n'ayant changé, si une grappe manque ou qu'une étape est refusée.
    fn migrate(
        &mut self,
        from: ClusterKey,
        to: ClusterKey,
        assemblies: &[Handle],
        carry: DVec3,
    ) -> bool {
        if from == to && carry == DVec3::ZERO {
            return true;
        }
        if from == to || from.0 != to.0 {
            return false;
        }
        let Some(mut source) = self.dimensions.remove(&from) else {
            return false;
        };
        let Some(mut target) = self.dimensions.remove(&to) else {
            self.dimensions.insert(from, source);
            return false;
        };
        let source_origin = source.world.origin().origin();
        let target_origin = target.world.origin().origin();
        let migrated = if source_origin == target_origin && carry == DVec3::ZERO {
            source
                .world
                .transfer_assemblies(&mut target.world, assemblies)
                .ok()
        } else {
            let mut transit = PhysicsWorld::new(self.settings.physics);
            transit.set_mode(self.mode);
            let _ = transit.rebase(source_origin);
            match source.world.transfer_assemblies(&mut transit, assemblies) {
                Ok(moved) => {
                    let handles: Vec<Handle> = moved.iter().map(|(handle, _)| *handle).collect();
                    transit.carry_origin(source_origin + carry);
                    transit.hold_world_anchors(carry);
                    let arrived = transit.rebase(target_origin).ok().and_then(|()| {
                        transit
                            .transfer_assemblies(&mut target.world, &handles)
                            .ok()
                    });
                    if arrived.is_none() {
                        // Le transit refusé rend l'ensemble à sa grappe, là où il était.
                        let _ = transit.rebase(source_origin + carry);
                        transit.carry_origin(source_origin);
                        transit.hold_world_anchors(-carry);
                        let _ = transit.transfer_assemblies(&mut source.world, &handles);
                    }
                    arrived
                }
                Err(_) => None,
            }
        };
        self.dimensions.insert(from, source);
        self.dimensions.insert(to, target);
        let Some(migrated) = migrated else {
            return false;
        };
        for (handle, bodies) in migrated {
            self.routes.insert(handle_key(handle), (to, bodies));
        }
        true
    }

    /// La gestion des grappes (ADR-207 D1), au serveur, entre deux ticks : après la récolte de `SIM_OUT` et avant le
    /// rebasage ([`rebase_where_needed`](Self::rebase_where_needed)). Rend le nombre de migrations faites.
    ///
    /// Les nœuds d'une dimension sont ses assemblies (leur corps racine) et ses joueurs du tick. Deux nœuds se relient
    /// à moins de la distance de fusion ([`merge_distance`](Self::merge_distance)), ou de cette distance plus
    /// [`CLUSTER_HYSTERESIS`] s'ils sont déjà dans la même grappe — un joueur est dans celle de l'assembly la plus proche
    /// à cette distance. Seuls relient une assembly éveillée et un joueur ; une assembly endormie se rattache à ce qui
    /// relie près d'elle, sans relier deux endormies entre elles. Un ensemble attaché est toujours d'un seul tenant.
    /// Chaque composante qui relie devient une grappe : celle de ses grappes qui a le plus de corps, à égalité le plus
    /// petit identifiant, la garde et absorbe le reste (« la plus petite passe dans la plus grande ») ; une composante
    /// dont la grappe est déjà prise par une plus grande en reçoit une neuve. Une assembly endormie que rien ne relie
    /// reste où elle est. Une grappe sans assembly disparaît si sa dimension en a d'autres ; tuiles et volumes de fluide
    /// se reposent dans la grappe de l'assembly la plus proche.
    pub fn manage_clusters(&mut self) -> usize {
        if self.mode != SimMode::Server {
            return 0;
        }
        let dimensions: BTreeSet<u64> = self.dimensions.keys().map(|key| key.0).collect();
        let mut migrations = 0;
        for dimension in dimensions {
            migrations += self.manage_dimension_clusters(dimension);
        }
        migrations
    }

    /// [`manage_clusters`](Self::manage_clusters) pour une dimension.
    fn manage_dimension_clusters(&mut self, dimension: u64) -> usize {
        let merge = self.merge_distance();
        let split = merge + CLUSTER_HYSTERESIS;
        // Les nœuds : les assemblies, grappe par grappe, puis les joueurs.
        let mut nodes: Vec<ClusterNode> = Vec::new();
        let mut bodies: Vec<usize> = Vec::new();
        let mut index_of: BTreeMap<u64, usize> = BTreeMap::new();
        let mut ensembles: Vec<(usize, Handle)> = Vec::new();
        for key in self.cluster_keys(dimension) {
            let world = &self.dimensions[&key].world;
            let origin = world.origin();
            for node in world.assembly_nodes() {
                index_of.insert(handle_key(node.assembly), nodes.len());
                for other in world.attached_ensemble(node.assembly) {
                    ensembles.push((nodes.len(), other));
                }
                nodes.push(ClusterNode {
                    position: origin.to_world(node.root),
                    cluster: Some(key.1),
                    links: node.awake,
                    assembly: Some(node.assembly),
                });
                bodies.push(node.bodies);
            }
        }
        let assemblies = nodes.len();
        if assemblies == 0 {
            return 0;
        }
        let positions: Vec<(DVec3, u32)> = nodes
            .iter()
            .filter_map(|node| Some((node.position, node.cluster?)))
            .collect();
        for (position, cluster) in self.observer_clusters(dimension, &positions) {
            nodes.push(ClusterNode {
                position,
                cluster,
                links: true,
                assembly: None,
            });
        }
        // Les liens, par une grille de la taille du plus long : chaque paire voisine n'est vue qu'une fois, et l'union
        // ne dépend pas de l'ordre des paires.
        let mut parents: Vec<usize> = (0..nodes.len()).collect();
        for (index, other) in &ensembles {
            if let Some(&other) = index_of.get(&handle_key(*other)) {
                union(&mut parents, *index, other);
            }
        }
        let cell = |position: DVec3| {
            #[allow(clippy::cast_possible_truncation)]
            // une case de quelques centaines de blocs, dans le monde
            let at = |value: f64| (value / split).floor() as i64;
            (at(position.x), at(position.y), at(position.z))
        };
        let mut grid: BTreeMap<(i64, i64, i64), Vec<usize>> = BTreeMap::new();
        for (index, node) in nodes.iter().enumerate() {
            grid.entry(cell(node.position)).or_default().push(index);
        }
        for (index, node) in nodes.iter().enumerate() {
            let (x, y, z) = cell(node.position);
            for dx in -1..=1 {
                for dy in -1..=1 {
                    for dz in -1..=1 {
                        let Some(around) = grid.get(&(x + dx, y + dy, z + dz)) else {
                            continue;
                        };
                        for &other in around.iter().filter(|other| **other > index) {
                            let near = &nodes[other];
                            if !(node.links || near.links) {
                                continue;
                            }
                            let together = node.cluster.is_some() && node.cluster == near.cluster;
                            let reach = if together { split } else { merge };
                            if node.position.distance(near.position) < reach {
                                union(&mut parents, index, other);
                            }
                        }
                    }
                }
            }
        }
        // Les composantes, par leur racine ; seules comptent celles qui relient et portent une assembly.
        let mut components: BTreeMap<usize, Vec<usize>> = BTreeMap::new();
        let mut linking: BTreeSet<usize> = BTreeSet::new();
        for (index, node) in nodes.iter().enumerate() {
            let root = find(&mut parents, index);
            if index < assemblies {
                components.entry(root).or_default().push(index);
            }
            if node.links {
                linking.insert(root);
            }
        }
        let mut order: Vec<(usize, Vec<usize>)> = components
            .into_iter()
            .filter(|(root, _)| linking.contains(root))
            .collect();
        order.sort_by_key(|(root, members)| {
            (
                std::cmp::Reverse(members.iter().map(|m| bodies[*m]).sum::<usize>()),
                *root,
            )
        });
        let size = |driver: &Self, cluster: u32| {
            driver
                .dimensions
                .get(&(dimension, cluster))
                .map_or(0, |sim| sim.world.assembly_body_count())
        };
        let mut claimed: BTreeSet<u32> = BTreeSet::new();
        let mut moves: Vec<(u32, u32, Handle)> = Vec::new();
        let mut fresh: Vec<(usize, Vec<usize>)> = Vec::new();
        for (root, members) in order {
            let mut candidates: Vec<u32> = members
                .iter()
                .filter_map(|m| nodes[*m].cluster)
                .collect::<BTreeSet<_>>()
                .into_iter()
                .collect();
            candidates.sort_by_key(|cluster| (std::cmp::Reverse(size(&*self, *cluster)), *cluster));
            match candidates
                .into_iter()
                .find(|cluster| !claimed.contains(cluster))
            {
                Some(target) => {
                    claimed.insert(target);
                    for m in &members {
                        if let (Some(from), Some(assembly)) =
                            (nodes[*m].cluster, nodes[*m].assembly)
                        {
                            if from != target {
                                moves.push((from, target, assembly));
                            }
                        }
                    }
                }
                None => fresh.push((root, members)),
            }
        }
        for (_, members) in fresh {
            let anchor = nodes[members[0]].position;
            let target = self.new_cluster(dimension, section_origin(anchor)).1;
            for m in &members {
                if let (Some(from), Some(assembly)) = (nodes[*m].cluster, nodes[*m].assembly) {
                    moves.push((from, target, assembly));
                }
            }
        }
        // Une migration par grappe de départ et d'arrivée, ses ensembles ensemble.
        let mut grouped: BTreeMap<(u32, u32), Vec<Handle>> = BTreeMap::new();
        for (from, to, assembly) in moves {
            grouped.entry((from, to)).or_default().push(assembly);
        }
        let mut migrations = 0;
        for ((from, to), handles) in grouped {
            // Un ensemble déjà parti avec un autre membre n'est plus à sa place de départ.
            let handles: Vec<Handle> = handles
                .into_iter()
                .filter(|handle| self.assembly_cluster(*handle) == Some((dimension, from)))
                .collect();
            if !handles.is_empty()
                && self.migrate((dimension, from), (dimension, to), &handles, DVec3::ZERO)
            {
                migrations += 1;
            }
        }
        let emptied = self.drop_empty_clusters(dimension);
        if migrations > 0 || emptied > 0 || self.cluster_keys(dimension).len() > 1 {
            self.reassign_world_content(dimension);
        }
        migrations
    }

    /// Détruit les grappes sans assembly d'une dimension qui en a une avec ; rend leur nombre.
    fn drop_empty_clusters(&mut self, dimension: u64) -> usize {
        let keys: Vec<(ClusterKey, bool)> = self
            .cluster_keys(dimension)
            .into_iter()
            .map(|key| (key, self.dimensions[&key].world.assembly_body_count() > 0))
            .collect();
        if !keys.iter().any(|(_, occupied)| *occupied) {
            return 0;
        }
        let empty: Vec<ClusterKey> = keys
            .into_iter()
            .filter(|(_, occupied)| !occupied)
            .map(|(key, _)| key)
            .collect();
        for key in &empty {
            self.remove_cluster(*key);
        }
        empty.len()
    }

    /// La grappe d'arrivée d'un ensemble téléporté au point du monde `target` (ADR-207 D2) : celle de l'assembly la plus
    /// proche hors de l'ensemble, à moins de la distance de fusion ; sinon la sienne si une autre de ses assemblies est à
    /// moins de cette distance plus l'hystérésis ; sinon `None`, une grappe neuve.
    fn teleport_cluster(
        &self,
        from: ClusterKey,
        ensemble: &[Handle],
        target: DVec3,
    ) -> Option<u32> {
        let mut nearest: Option<(f64, u32)> = None;
        let mut home = false;
        for key in self.cluster_keys(from.0) {
            let world = &self.dimensions[&key].world;
            let origin = world.origin();
            for node in world.assembly_nodes() {
                if ensemble.contains(&node.assembly) {
                    continue;
                }
                let distance = origin.to_world(node.root).distance(target);
                if key == from && distance < self.merge_distance() + CLUSTER_HYSTERESIS {
                    home = true;
                }
                if nearest.is_none_or(|(best, cluster)| (distance, key.1) < (best, cluster)) {
                    nearest = Some((distance, key.1));
                }
            }
        }
        match nearest {
            Some((distance, cluster)) if distance < self.merge_distance() => Some(cluster),
            _ if home => Some(from.1),
            _ => None,
        }
    }
}

/// Le collider d'un paquet de boîtes d'une tuile : la boîte elle-même quand elle est
/// seule, un compound statique sinon. Densité sans effet : un corps statique a une masse
/// infinie.
fn tile_collider(mut group: Vec<CompoundPart>, material: ContactMaterial) -> BodyCollider {
    let (shape, translation) = if group.len() == 1 {
        let CompoundPart {
            translation, shape, ..
        } = group.swap_remove(0);
        (shape, translation)
    } else {
        (Shape::Compound { parts: group }, Vec3::ZERO)
    };
    BodyCollider {
        shape,
        density: 1.0,
        material,
        translation,
        rotation: Quat::IDENTITY,
    }
}

/// Code de Morton (courbe en z) d'un point d'une section 16³, quantifié au 1/16 de bloc —
/// la grille des formes de Minecraft. Des codes voisins désignent des points voisins :
/// trier les boîtes par ce code puis les grouper par 64 donne des paquets compacts (un
/// cube de 4³ blocs dans une section pleine), dont l'emprise ne recouvre que leurs voisins.
fn morton_in_section(point: Vec3) -> u32 {
    /// Écarte les 10 bits bas de `value` de deux zéros chacun.
    fn spread(value: u32) -> u32 {
        let mut v = value & 0x3ff;
        v = (v | (v << 16)) & 0x0300_00ff;
        v = (v | (v << 8)) & 0x0300_f00f;
        v = (v | (v << 4)) & 0x030c_30c3;
        (v | (v << 2)) & 0x0924_9249
    }
    // 0..=256 : neuf bits, dans les dix que `spread` écarte.
    let quantize = |coordinate: f32| (coordinate.clamp(0.0, 16.0) * 16.0) as u32;
    spread(quantize(point.x)) | (spread(quantize(point.y)) << 1) | (spread(quantize(point.z)) << 2)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::body::{BodyCollider, BodyKind, Shape};
    use crate::Handle;
    use ax_math::{DVec3, Quat, Vec3};

    /// Les boîtes de fluide d'une même masse volumique, au format de `set_world_fluid_tile` (ADR-213 D3).
    fn dense(boxes: &[[f32; 6]], density: f32) -> Vec<[f32; 7]> {
        boxes
            .iter()
            .map(|b| [b[0], b[1], b[2], b[3], b[4], b[5], density])
            .collect()
    }

    fn config() -> PhysicsConfig {
        PhysicsConfig::new(1.0 / 60.0, 4).unwrap()
    }

    #[test]
    fn t300_les_dimensions_se_creent_au_premier_besoin() {
        let mut driver = SimDriver::new();
        assert_eq!(driver.dimension_count(), 0);
        driver.world_or_create(0, config(), FloatingOrigin::new(DVec3::ZERO));
        driver.world_or_create(0, config(), FloatingOrigin::new(DVec3::ZERO));
        assert_eq!(driver.dimension_count(), 1, "un second accès ne recrée pas");
        assert!(driver.world_mut(0).is_some());
        assert!(driver.world_mut(7).is_none());
        assert!(driver.remove_dimension(0));
        assert!(!driver.remove_dimension(0));
    }

    #[test]
    fn t300_un_monde_sans_corps_fluide_ni_joueur_est_detruit_en_fin_de_tick() {
        // R-610 : `SET_DIMENSION_ENV` ouvre le monde ; sans rien à simuler ni joueur, la
        // fin du tick le détruit. L'environnement reste, et revient avec le monde.
        let mut driver = SimDriver::new();
        driver.apply_dimension_env(3, Vec3::new(0.0, -2.0, 0.0), Vec3::ZERO, None);
        assert_eq!(driver.dimension_count(), 1);

        assert_eq!(driver.release_idle_dimensions(), 1);
        assert_eq!(driver.dimension_count(), 0);
        assert_eq!(driver.release_idle_dimensions(), 0);

        bille(&mut driver, 3);
        let vy = vitesse_apres_une_seconde(&mut driver);
        assert!(
            (vy + 2.0).abs() < 0.1,
            "le monde recréé retrouve sa gravité : {vy}"
        );
    }

    #[test]
    fn t300_un_monde_vit_tant_qu_il_porte_une_assembly_une_tuile_un_fluide_ou_un_joueur() {
        let mut driver = SimDriver::new();
        bille(&mut driver, 1);
        assert!(driver.set_world_tile(
            2,
            [0, 0, 0],
            &[[0.0, 0.0, 0.0, 1.0, 1.0, 1.0]],
            ContactMaterial::default()
        ));
        assert!(driver.set_world_fluid_tile(
            3,
            [0, 0, 0],
            &dense(&[[0.0, 0.0, 0.0, 4.0, 4.0, 4.0]], 1000.0)
        ));
        driver.apply_dimension_env(4, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
        driver.begin_tick();
        driver.set_observers(4, &[DVec3::ZERO]);

        assert_eq!(driver.release_idle_dimensions(), 0);
        assert_eq!(driver.dimension_count(), 4);

        // Chaque raison retirée, son monde part — et lui seul.
        assert!(driver.apply_remove_assembly(Handle::new(1, 1)));
        assert_eq!(driver.release_idle_dimensions(), 1);
        assert!(driver.world_mut(1).is_none());
        assert!(driver.remove_world_tile(2, [0, 0, 0]));
        assert!(driver.remove_world_fluid_tile(3, [0, 0, 0]));
        assert_eq!(driver.release_idle_dimensions(), 2);
        assert!(driver.world_mut(4).is_some(), "son joueur le garde ce tick");
        // Un nouveau tick sans déclaration : la dimension n'a plus de joueur.
        driver.begin_tick();
        assert_eq!(driver.release_idle_dimensions(), 1);
        assert_eq!(driver.dimension_count(), 0);
    }

    #[test]
    fn t300_les_compteurs_d_un_monde_detruit_restent_dans_les_totaux() {
        // Un compteur de perte ne décroît jamais (R-1011) : détruire un monde n'efface pas
        // ce qu'il a compté.
        let mut driver = SimDriver::with_settings(SimSettings {
            max_events_per_tick: 1,
            ..SimSettings::default()
        });
        bille(&mut driver, 0);
        bille_au_handle(&mut driver, 0, Handle::new(2, 1));
        let (_, premiere) = driver.assembly_body(Handle::new(1, 1)).unwrap();
        let (_, seconde) = driver.assembly_body(Handle::new(2, 1)).unwrap();
        let world = driver.world_mut(0).unwrap();
        // Trois CLAMPED de budget pour une seule place : celui de la seconde bille, sans
        // événement de son identité au lot, est perdu ; le second de la première se fond dans
        // le premier (R-1011). L'un et l'autre sont comptés.
        world.force_sleep(premiere, true);
        world.force_sleep(seconde, true);
        world.end_forced_sleep(premiere);
        world.force_sleep(premiere, true);
        assert_eq!(driver.counters().dropped_events, 1);
        assert_eq!(driver.counters().aggregated_events, 1);

        assert!(driver.apply_remove_assembly(Handle::new(1, 1)));
        assert!(driver.apply_remove_assembly(Handle::new(2, 1)));
        assert_eq!(driver.release_idle_dimensions(), 1);

        assert_eq!(driver.counters().dropped_events, 1);
        assert_eq!(driver.counters().aggregated_events, 1);
    }

    /// Une bille dynamique créée en (0, 100, 0) de la dimension 0, au handle (1, 1).
    fn bille(driver: &mut SimDriver, dimension: u64) {
        bille_au_handle(driver, dimension, Handle::new(1, 1));
    }

    /// Une bille dynamique créée en (0, 100, 0) d'une dimension, au handle donné.
    fn bille_au_handle(driver: &mut SimDriver, dimension: u64, handle: Handle) {
        driver.create_assembly(
            dimension,
            handle,
            WorldTransform {
                position: [0.0, 100.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            BodyKind::Dynamic,
            &[BodyCollider {
                shape: Shape::Ball { radius: 0.5 },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        );
    }

    /// Vitesse verticale de la bille après une seconde simulée, en sous-pas de 1/60.
    fn vitesse_apres_une_seconde(driver: &mut SimDriver) -> f32 {
        for _ in 0..60 {
            driver.advance_all(1.0 / 60.0);
        }
        driver.collect_states()[0].lin_vel[1]
    }

    #[test]
    fn t301_la_gravite_d_un_monde_vient_des_reglages() {
        // R-611 / ADR-123 §1 : un monde naît des réglages du pilote — `physics.gravity`
        // configuré —, et non des défauts de la fiche.
        let mut physics = PhysicsConfig::default();
        physics.gravity = Vec3::new(0.0, -3.0, 0.0);
        let mut driver = SimDriver::with_settings(SimSettings {
            physics,
            ..SimSettings::default()
        });
        bille(&mut driver, 0);
        let vy = vitesse_apres_une_seconde(&mut driver);
        assert!(
            (vy + 3.0).abs() < 0.1,
            "vitesse après 1 s sous −3 m/s² : {vy}"
        );

        // Les défauts de l'annexe, eux, gardent −9,81.
        let mut defaut = SimDriver::new();
        bille(&mut defaut, 0);
        let vy = vitesse_apres_une_seconde(&mut defaut);
        assert!(
            (vy + 9.81).abs() < 0.2,
            "vitesse après 1 s sous −9,81 m/s² : {vy}"
        );
    }

    #[test]
    fn t301_l_environnement_d_une_dimension_survit_a_son_monde() {
        // ADR-123 §1 : `SET_DIMENSION_ENV` est gardé par le pilote ; un monde détruit
        // (R-610) le retrouve à sa recréation.
        let mut driver = SimDriver::new();
        driver.apply_dimension_env(4, Vec3::new(0.0, -2.0, 0.0), Vec3::ZERO, None);
        assert!(driver.remove_dimension(4));
        bille(&mut driver, 4);
        let vy = vitesse_apres_une_seconde(&mut driver);
        assert!(
            (vy + 2.0).abs() < 0.1,
            "la gravité réglée revient avec le monde : {vy}"
        );

        // Une autre dimension n'en hérite pas.
        let mut autre = SimDriver::new();
        autre.apply_dimension_env(4, Vec3::new(0.0, -2.0, 0.0), Vec3::ZERO, None);
        bille(&mut autre, 5);
        let vy = vitesse_apres_une_seconde(&mut autre);
        assert!(
            (vy + 9.81).abs() < 0.2,
            "une dimension sans environnement : {vy}"
        );
    }

    #[test]
    fn adr214_l_air_d_une_dimension_survit_a_son_monde() {
        // ADR-214 D1 : l'air déclaré est gardé par le pilote comme le reste de l'environnement.
        let air = AirEnvironment {
            density: 0.5,
            reference_y: 0.0,
            scale_height: 8500.0,
            temperature: 250.0,
        };
        let mut driver = SimDriver::new();
        driver.apply_dimension_env_with_air(
            4,
            Vec3::new(0.0, -2.0, 0.0),
            Vec3::ZERO,
            None,
            Some(air),
        );
        assert!(driver.remove_dimension(4));
        bille(&mut driver, 4);
        assert_eq!(driver.world_mut(4).unwrap().air(), Some(air));
        // L'environnement sans air rend l'air standard.
        driver.apply_dimension_env(4, Vec3::new(0.0, -2.0, 0.0), Vec3::ZERO, None);
        assert_eq!(driver.world_mut(4).unwrap().air(), None);
    }

    /// Une bille dynamique de la dimension, au handle et à la position monde donnés.
    fn bille_en(
        driver: &mut SimDriver,
        dimension: u64,
        handle: Handle,
        position: [f64; 3],
    ) -> BodyId {
        driver
            .create_assembly(
                dimension,
                handle,
                WorldTransform {
                    position,
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Ball { radius: 0.5 },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("une bille est valide")
    }

    /// Un pilote sans gravité, au pas de 1/120 s, de budget 1 µs : 2 µs le dépassent,
    /// 0,1 µs est le calme.
    fn pilote_degradable(radius: f32, cap: usize) -> SimDriver {
        let mut physics = PhysicsConfig::new(1.0 / 120.0, 4).unwrap();
        physics.gravity = Vec3::ZERO;
        SimDriver::with_settings(SimSettings {
            physics,
            simulation_radius: radius,
            max_active_bodies: cap,
            sim_budget_ns: 1_000,
            ..SimSettings::default()
        })
    }

    /// Nourrit le gouverneur de `count` fenêtres complètes de ticks à `nanos`.
    fn fenetres(driver: &mut SimDriver, count: usize, nanos: u64) {
        for _ in 0..count * crate::governor::WINDOW_TICKS {
            driver.record_tick_duration(nanos);
        }
    }

    /// Un tick dont le seul joueur de la dimension 0 se tient à l'origine.
    fn gestion_autour_de_l_origine(driver: &mut SimDriver) -> ActivityReport {
        driver.begin_tick();
        driver.set_observers(0, &[DVec3::ZERO]);
        driver.manage_activity()
    }

    #[test]
    fn t307_le_palier_1_retire_une_iteration_et_un_sous_pas_a_chaque_monde() {
        let mut driver = pilote_degradable(128.0, 2048);
        bille(&mut driver, 0);
        let world = driver.world_mut(0).unwrap();
        assert_eq!((world.solver_iterations(), world.max_substeps()), (4, 4));
        assert_eq!(
            world.advance(1.0 / 20.0),
            4,
            "six sous-pas demandés, quatre permis"
        );

        fenetres(&mut driver, 3, 2_000);

        assert_eq!(driver.degradation_level(), DegradationLevel::Degraded1);
        let world = driver.world_mut(0).unwrap();
        assert_eq!((world.solver_iterations(), world.max_substeps()), (3, 3));
        assert_eq!(world.advance(1.0 / 20.0), 3);
        // Un monde né pendant la dégradation la porte aussi.
        driver.apply_dimension_env(7, Vec3::ZERO, Vec3::ZERO, None);
        assert_eq!(driver.world_mut(7).unwrap().max_substeps(), 3);

        // Trente secondes de calme : le palier se lève et rend la configuration.
        fenetres(&mut driver, 6, 100);
        assert_eq!(driver.degradation_level(), DegradationLevel::Normal);
        assert_eq!(driver.world_mut(0).unwrap().max_substeps(), 4);
        assert_eq!(driver.world_mut(7).unwrap().solver_iterations(), 4);
    }

    #[test]
    fn t307_au_palier_2_les_corps_lointains_s_endorment_et_se_signalent() {
        use ax_model::dm::physics::{event_data, event_kind};
        let mut driver = pilote_degradable(100.0, 2048);
        // À 50 et 90 blocs du joueur : le rayon réduit à 75 n'en garde qu'une.
        let proche = bille_en(&mut driver, 0, Handle::new(1, 1), [50.0, 0.0, 0.0]);
        let lointaine = bille_en(&mut driver, 0, Handle::new(2, 1), [90.0, 0.0, 0.0]);
        fenetres(&mut driver, 6, 2_000);
        assert_eq!(driver.degradation_level(), DegradationLevel::Degraded2);

        let report = gestion_autour_de_l_origine(&mut driver);

        assert_eq!((report.slept_by_radius, report.slept_by_budget), (1, 1));
        let world = driver.world_mut(0).unwrap();
        assert_eq!(world.is_sleeping(proche), Some(false));
        assert_eq!(world.is_sleeping(lointaine), Some(true));
        let clamped: Vec<PhysicsEvent> = world
            .drain_events()
            .into_iter()
            .filter(|event| event.kind == event_kind::CLAMPED)
            .collect();
        assert_eq!(clamped.len(), 1);
        assert_eq!(
            (clamped[0].assembly_a, clamped[0].data),
            (Handle::new(2, 1), event_data::CLAMPED_BUDGET)
        );

        // Le palier levé (30 s, puis 10 s par palier), elle revient à portée et repart.
        fenetres(&mut driver, 8, 100);
        assert_eq!(driver.degradation_level(), DegradationLevel::Normal);
        assert_eq!(gestion_autour_de_l_origine(&mut driver).woken, 1);
    }

    #[test]
    fn t307_au_palier_3_le_plafond_de_corps_actifs_est_divise_par_deux() {
        let mut driver = pilote_degradable(128.0, 4);
        let corps: Vec<BodyId> = (1..=4)
            .map(|i| {
                bille_en(
                    &mut driver,
                    0,
                    Handle::new(i, 1),
                    [f64::from(i) * 3.0, 0.0, 0.0],
                )
            })
            .collect();
        fenetres(&mut driver, 9, 2_000);
        assert_eq!(driver.degradation_level(), DegradationLevel::Degraded3);

        let report = gestion_autour_de_l_origine(&mut driver);

        // Plafond 4 → 2 : les deux plus éloignés dorment, et seule la dégradation l'impose.
        assert_eq!((report.slept_by_cap, report.slept_by_budget), (2, 2));
        let world = driver.world_mut(0).unwrap();
        let dorment: Vec<bool> = corps
            .iter()
            .map(|body| world.is_sleeping(*body).unwrap())
            .collect();
        assert_eq!(dorment, [false, false, true, true]);
    }

    #[test]
    fn t307_un_sommeil_de_budget_se_signale_par_un_clamped_de_code_2() {
        // ADR-123 §11 : un corps que seule la dégradation endort (FM-21) émet un CLAMPED
        // portant son assembly et `data` = 2 ; un sommeil nominal n'émet rien de tel.
        use ax_model::dm::physics::{event_data, event_kind};
        let mut driver = SimDriver::new();
        bille(&mut driver, 0);
        let (_, body) = driver.assembly_body(Handle::new(1, 1)).unwrap();
        let world = driver.world_mut(0).unwrap();
        world.force_sleep(body, false);
        assert!(world.drain_events().is_empty());
        world.end_forced_sleep(body);

        world.force_sleep(body, true);

        let events = world.drain_events();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, event_kind::CLAMPED);
        assert_eq!(events[0].data, event_data::CLAMPED_BUDGET);
        assert_eq!(events[0].assembly_a, Handle::new(1, 1));
        assert!(events[0].assembly_b.is_absent());
    }

    #[test]
    fn create_assembly_cree_un_corps_route_a_sa_pose_monde() {
        let mut driver = SimDriver::new();
        let spawn = WorldTransform {
            position: [10.0, 5.0, -3.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        let created = driver.create_assembly(
            0,
            Handle::new(1, 1),
            spawn,
            BodyKind::Dynamic,
            &[BodyCollider {
                shape: Shape::Ball { radius: 0.5 },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        );
        assert!(created.is_some(), "le corps doit être créé");
        assert_eq!(
            driver.dimension_count(),
            1,
            "la dimension est créée au besoin"
        );

        // Le corps est identifié et routé : il apparaît dans l'état collecté, à sa
        // pose monde (origine à zéro → local = monde).
        driver.advance_all(1.0 / 60.0);
        let states = driver.collect_states();
        assert_eq!(states.len(), 1);
        assert_eq!(states[0].handle, Handle::new(1, 1));
        assert!((states[0].position[0] - 10.0).abs() < 1.0e-3);
        assert!((states[0].position[2] + 3.0).abs() < 1.0e-3);

        // Routable : une impulsion adressée au handle atteint bien le corps.
        driver.apply_impulse(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(5.0, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        driver.advance_all(1.0 / 60.0);
        let apres = driver.collect_states();
        assert!(apres[0].lin_vel[0] > 0.0, "l'impulsion a bien été routée");
    }

    /// Une bille dynamique de rayon 0,5, loin de tout, et sa masse.
    fn bille_libre() -> (SimDriver, f32) {
        let mut driver = SimDriver::new();
        proxy_bille(&mut driver, 1, BodyKind::Dynamic, 0.0);
        let masse = 1000.0 * 4.0 / 3.0 * core::f32::consts::PI * 0.125;
        (driver, masse)
    }

    fn vitesses(driver: &mut SimDriver) -> ([f32; 3], [f32; 3]) {
        let etat = driver.collect_states()[0];
        (etat.lin_vel, etat.ang_vel)
    }

    fn attache_rigide(a: u32, b: u32, ecart: f32) -> ax_model::dm::attachments::Attach {
        let repere = |x: f32| [x, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0];
        ax_model::dm::attachments::Attach {
            id: 1,
            kind: ax_model::dm::attachments::attachment_kind::RIGID,
            _pad0: [0; 3],
            a: Handle::new(a, 1),
            a_node: 0,
            b_node: 0,
            b: Handle::new(b, 1),
            a_frame: repere(ecart / 2.0),
            _pad1: 0,
            b_frame: repere(-ecart / 2.0),
            _pad2: 0,
            world: [0.0; 3],
            max_force: f32::INFINITY,
            max_torque: f32::INFINITY,
            cone: 0.0,
            length: 0.0,
            min_length: 0.0,
            max_length: 0.0,
            speed: 0.0,
            _pad3: 0,
        }
    }

    fn proche(vu: [f64; 3], attendu: [f64; 3], quoi: &str) {
        for axe in 0..3 {
            assert!(
                (vu[axe] - attendu[axe]).abs() < 1.0e-3,
                "{quoi} : {vu:?} pour {attendu:?}"
            );
        }
    }

    #[test]
    fn adr183_d2_une_assembly_deplacee_arrive_a_la_pose_ses_vitesses_tournees() {
        let (mut driver, masse) = bille_libre();
        driver.apply_impulse(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(2.0 * masse, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
        driver.move_assembly(Handle::new(1, 1), DVec3::new(20.0, 10.0, 5.0), quart, false);
        proche(position_de(&mut driver, 1), [20.0, 10.0, 5.0], "la bille");
        let (vitesse, _) = vitesses(&mut driver);
        assert!(
            (vitesse[2] + 2.0).abs() < 1.0e-3 && vitesse[0].abs() < 1.0e-3,
            "+x tournée d'un quart de tour autour de +y devient -z : {vitesse:?}"
        );
        driver.move_assembly(
            Handle::new(1, 1),
            DVec3::new(0.0, 5.0, 0.0),
            Quat::IDENTITY,
            true,
        );
        let (apres, rotation) = vitesses(&mut driver);
        assert!(
            apres
                .iter()
                .chain(rotation.iter())
                .all(|v| v.abs() < 1.0e-6),
            "reset : {apres:?}"
        );
        driver.move_assembly(
            Handle::new(1, 1),
            DVec3::new(f64::NAN, 0.0, 0.0),
            Quat::IDENTITY,
            true,
        );
        proche(
            position_de(&mut driver, 1),
            [0.0, 5.0, 0.0],
            "une pose non finie ne déplace rien",
        );
    }

    #[test]
    fn adr183_d2_les_assemblies_attachees_suivent_d_un_seul_mouvement() {
        let mut driver = SimDriver::new();
        proxy_bille(&mut driver, 1, BodyKind::Dynamic, 0.0);
        proxy_bille(&mut driver, 2, BodyKind::Dynamic, 2.0);
        proxy_bille(&mut driver, 3, BodyKind::Dynamic, 10.0);
        assert!(driver.apply_attach(&attache_rigide(1, 2, 2.0)));
        driver.advance_all(0.05);
        let loin = position_de(&mut driver, 3);
        let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
        let racine = position_de(&mut driver, 1);
        let second = position_de(&mut driver, 2);
        let ecart = second[0] - racine[0];
        driver.move_assembly(Handle::new(1, 1), DVec3::new(100.0, 50.0, 0.0), quart, true);
        proche(position_de(&mut driver, 1), [100.0, 50.0, 0.0], "la racine");
        let attendu = [100.0, 50.0 + (second[1] - racine[1]), -ecart];
        proche(position_de(&mut driver, 2), attendu, "l'attelée");
        proche(
            position_de(&mut driver, 3),
            loin,
            "une assembly sans attache ne bouge pas",
        );
        for _ in 0..10 {
            driver.advance_all(0.05);
        }
        let a = position_de(&mut driver, 1);
        let b = position_de(&mut driver, 2);
        let distance =
            ((a[0] - b[0]).powi(2) + (a[1] - b[1]).powi(2) + (a[2] - b[2]).powi(2)).sqrt();
        assert!(
            (distance - 2.0).abs() < 0.05,
            "l'attache tient : {distance}"
        );
    }

    #[test]
    fn adr183_une_force_vaut_le_prochain_tick_a_chaque_sous_pas() {
        // ADR-183 D1 : F·Δt/m sur le tick, puis plus rien.
        let (mut driver, masse) = bille_libre();
        driver.apply_force(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(10_000.0, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        driver.advance_all(0.05);
        let attendue = 10_000.0 * 0.05 / masse;
        let (lineaire, angulaire) = vitesses(&mut driver);
        assert!(
            (lineaire[0] - attendue).abs() < 0.01,
            "vx {} pour {attendue}",
            lineaire[0]
        );
        assert!(
            angulaire.iter().all(|v| v.abs() < 1.0e-4),
            "au centre, rien ne tourne"
        );
        driver.advance_all(0.05);
        let (apres, _) = vitesses(&mut driver);
        assert!(
            (apres[0] - lineaire[0]).abs() < 1.0e-4,
            "la force ne persiste pas : {} puis {}",
            lineaire[0],
            apres[0]
        );
    }

    #[test]
    fn adr183_deux_forces_s_ajoutent_et_un_point_decentre_fait_tourner() {
        let (mut driver, masse) = bille_libre();
        let haut = Vec3::new(0.0, 0.5, 0.0);
        for _ in 0..2 {
            driver.apply_force(
                Handle::new(1, 1),
                ax_model::dm::commands::ROOT_BODY,
                Vec3::new(1_000.0, 0.0, 0.0),
                haut,
                true,
            );
        }
        driver.advance_all(0.05);
        let (lineaire, angulaire) = vitesses(&mut driver);
        let attendue = 2_000.0 * 0.05 / masse;
        assert!(
            (lineaire[0] - attendue).abs() < 0.01,
            "vx {} pour {attendue}",
            lineaire[0]
        );
        assert!(
            angulaire[2] < -0.1,
            "pousser le haut vers +x fait tourner autour de -z : {angulaire:?}"
        );
        driver.advance_all(0.05);
        let (_, apres) = vitesses(&mut driver);
        assert!(
            (apres[2] - angulaire[2]).abs() < 1.0e-3,
            "aucun couple ne persiste"
        );
    }

    #[test]
    fn adr183_un_couple_vaut_le_prochain_tick() {
        // I d'une bille pleine : 2/5 m r².
        let (mut driver, masse) = bille_libre();
        let inertie = 0.4 * masse * 0.25;
        driver.apply_torque(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(0.0, 0.0, inertie * 10.0),
        );
        driver.advance_all(0.05);
        let (lineaire, angulaire) = vitesses(&mut driver);
        assert!(
            (angulaire[2] - 0.5).abs() < 0.01,
            "10 rad/s² pendant 0,05 s : {}",
            angulaire[2]
        );
        assert!(lineaire[0].abs() < 1.0e-4, "un couple ne pousse pas");
        driver.advance_all(0.05);
        let (_, apres) = vitesses(&mut driver);
        assert!(
            (apres[2] - angulaire[2]).abs() < 1.0e-3,
            "le couple ne persiste pas"
        );
    }

    #[test]
    fn adr183_une_force_non_finie_est_ignoree() {
        let (mut driver, _) = bille_libre();
        driver.apply_force(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(f32::NAN, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        driver.apply_torque(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(f32::INFINITY, 0.0, 0.0),
        );
        driver.advance_all(0.05);
        let (lineaire, angulaire) = vitesses(&mut driver);
        assert!(lineaire[0].abs() < 1.0e-4 && angulaire[0].abs() < 1.0e-4);
        assert!(lineaire
            .iter()
            .chain(angulaire.iter())
            .all(|v| v.is_finite()));
    }

    /// Une bille de rayon 0,5 d'un type donné, sur la route du handle `index`.
    /// Une boîte dynamique de demi-dimensions `demi`, centrée à la hauteur `y`.
    fn boite(driver: &mut SimDriver, index: u32, y: f64, demi: [f32; 3]) {
        driver
            .create_assembly(
                0,
                Handle::new(index, 1),
                WorldTransform {
                    position: [0.0, y, 0.0],
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Cuboid { half_extents: demi },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("boîte créée");
    }

    fn vitesse_de(driver: &mut SimDriver, index: u32) -> [f32; 3] {
        driver
            .collect_states()
            .into_iter()
            .find(|state| state.handle == Handle::new(index, 1))
            .expect("corps rapporté")
            .lin_vel
    }

    /// Le palier SAFE atteint : douze fenêtres en dépassement.
    fn en_safe(driver: &mut SimDriver) {
        fenetres(driver, 12, 2_000);
        assert_eq!(driver.degradation_level(), DegradationLevel::Safe);
    }

    fn drapeaux(driver: &mut SimDriver, index: u32) -> u32 {
        driver
            .collect_states()
            .into_iter()
            .find(|state| state.handle == Handle::new(index, 1))
            .expect("corps rapporté")
            .flags
    }

    #[test]
    fn t642_en_safe_seul_le_conduit_par_un_joueur_est_simule_le_reste_attend_intact() {
        use ax_model::dm::physics::{body_state_flags, event_data, event_kind};
        let mut driver = pilote_degradable(128.0, 2048);
        bille_en(&mut driver, 0, Handle::new(1, 1), [0.0, 0.0, 0.0]);
        bille_en(&mut driver, 0, Handle::new(2, 1), [0.0, 0.0, 10.0]);
        for index in [1, 2] {
            driver.apply_impulse(
                Handle::new(index, 1),
                ax_model::dm::commands::ROOT_BODY,
                Vec3::new(500.0, 0.0, 0.0),
                Vec3::ZERO,
                false,
            );
        }
        assert!(driver.set_piloted(Handle::new(1, 1), true));
        assert!(
            !driver.set_piloted(Handle::new(9, 1), true),
            "assembly inconnue"
        );
        driver.advance_all(0.05);
        let vitesse = vitesse_de(&mut driver, 2);
        en_safe(&mut driver);
        driver.world_mut(0).unwrap().drain_events();

        let report = gestion_autour_de_l_origine(&mut driver);

        assert_eq!(report.safe_held, 1);
        let places = [position_de(&mut driver, 1), position_de(&mut driver, 2)];
        for _ in 0..10 {
            driver.advance_all(0.05);
        }
        assert!(
            position_de(&mut driver, 1)[0] > places[0][0] + 0.1,
            "le conduit avance"
        );
        proche(
            position_de(&mut driver, 2),
            places[1],
            "l'autre est figée, sans téléportation",
        );
        assert_eq!(vitesse_de(&mut driver, 2), [0.0; 3]);
        assert_eq!(
            drapeaux(&mut driver, 2) & (body_state_flags::SLEEPING | body_state_flags::SUSPENDED),
            body_state_flags::SLEEPING | body_state_flags::SUSPENDED,
            "signalée"
        );
        let signaux: Vec<PhysicsEvent> = driver
            .world_mut(0)
            .unwrap()
            .drain_events()
            .into_iter()
            .filter(|event| event.kind == event_kind::CLAMPED)
            .collect();
        assert_eq!(signaux.len(), 1);
        assert_eq!(
            (signaux[0].assembly_a, signaux[0].data),
            (Handle::new(2, 1), event_data::CLAMPED_BUDGET)
        );

        // Remonté, elle repart avec la vitesse qu'elle avait.
        fenetres(&mut driver, 6, 100);
        assert_eq!(driver.degradation_level(), DegradationLevel::Degraded3);
        assert_eq!(gestion_autour_de_l_origine(&mut driver).safe_held, 0);
        assert_eq!(drapeaux(&mut driver, 2) & body_state_flags::SUSPENDED, 0);
        assert_eq!(vitesse_de(&mut driver, 2), vitesse);
    }

    #[test]
    fn t642_en_safe_le_volant_change_de_main_et_la_figee_suit() {
        let mut driver = pilote_degradable(128.0, 2048);
        bille_en(&mut driver, 0, Handle::new(1, 1), [0.0, 0.0, 0.0]);
        bille_en(&mut driver, 0, Handle::new(2, 1), [0.0, 0.0, 10.0]);
        assert!(driver.set_piloted(Handle::new(1, 1), true));
        en_safe(&mut driver);
        assert_eq!(gestion_autour_de_l_origine(&mut driver).safe_held, 1);

        assert!(driver.set_piloted(Handle::new(1, 1), false));
        assert!(driver.set_piloted(Handle::new(2, 1), true));
        assert_eq!(gestion_autour_de_l_origine(&mut driver).safe_held, 1);
        for index in [1, 2] {
            driver.apply_impulse(
                Handle::new(index, 1),
                ax_model::dm::commands::ROOT_BODY,
                Vec3::new(500.0, 0.0, 0.0),
                Vec3::ZERO,
                false,
            );
        }
        driver.advance_all(0.05);
        assert_eq!(vitesse_de(&mut driver, 1), [0.0; 3]);
        assert!(vitesse_de(&mut driver, 2)[0] > 0.1);
    }

    #[test]
    fn t642_en_safe_un_ensemble_attache_se_simule_ou_se_fige_entier() {
        let mut driver = pilote_degradable(128.0, 2048);
        proxy_bille(&mut driver, 1, BodyKind::Dynamic, 0.0);
        proxy_bille(&mut driver, 2, BodyKind::Dynamic, 2.0);
        assert!(driver.apply_attach(&attache_rigide(1, 2, 2.0)));
        en_safe(&mut driver);
        assert_eq!(gestion_autour_de_l_origine(&mut driver).safe_held, 2);

        assert!(driver.set_piloted(Handle::new(2, 1), true));
        assert_eq!(gestion_autour_de_l_origine(&mut driver).safe_held, 0);
    }

    #[test]
    fn t642_en_safe_une_figee_arrete_ce_qui_la_heurte_sans_se_reveiller() {
        let mut driver = pilote_degradable(128.0, 2048);
        bille_en(&mut driver, 0, Handle::new(1, 1), [0.0, 0.0, 0.0]);
        bille_en(&mut driver, 0, Handle::new(2, 1), [2.0, 0.0, 0.0]);
        assert!(driver.set_piloted(Handle::new(1, 1), true));
        en_safe(&mut driver);
        gestion_autour_de_l_origine(&mut driver);
        driver.apply_impulse(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(2_000.0, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        for _ in 0..20 {
            gestion_autour_de_l_origine(&mut driver);
            driver.advance_all(0.05);
        }
        proche(
            position_de(&mut driver, 2),
            [2.0, 0.0, 0.0],
            "elle ne cède pas",
        );
        assert!(position_de(&mut driver, 1)[0] < 1.1, "et arrête le conduit");
    }

    #[test]
    fn t642_en_safe_figer_par_l_api_reprend_la_main() {
        let mut driver = pilote_degradable(128.0, 2048);
        bille_en(&mut driver, 0, Handle::new(1, 1), [0.0, 0.0, 0.0]);
        driver.apply_impulse(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(500.0, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        driver.advance_all(0.05);
        en_safe(&mut driver);
        gestion_autour_de_l_origine(&mut driver);
        assert!(driver.set_frozen(Handle::new(1, 1), true));
        assert_eq!(gestion_autour_de_l_origine(&mut driver).safe_held, 0);

        // Rendue au moteur en SAFE, sans joueur : figée de nouveau, à l'arrêt.
        assert!(driver.set_frozen(Handle::new(1, 1), false));
        assert_eq!(gestion_autour_de_l_origine(&mut driver).safe_held, 1);
        fenetres(&mut driver, 6, 100);
        gestion_autour_de_l_origine(&mut driver);
        assert_eq!(vitesse_de(&mut driver, 1), [0.0; 3]);
    }

    #[test]
    fn adr183_d3_une_assembly_figee_ne_cede_a_rien_et_repart_a_l_arret() {
        let (mut driver, masse) = bille_libre();
        let bille = Handle::new(1, 1);
        driver.apply_impulse(
            bille,
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(2.0 * masse, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        driver.advance_all(0.05);
        assert!(driver.set_frozen(bille, true));
        let place = position_de(&mut driver, 1);
        driver.apply_impulse(
            bille,
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(10.0 * masse, 0.0, 0.0),
            Vec3::ZERO,
            false,
        );
        driver.apply_force(
            bille,
            ax_model::dm::commands::ROOT_BODY,
            Vec3::new(0.0, 100.0 * masse, 0.0),
            Vec3::ZERO,
            false,
        );
        for _ in 0..20 {
            driver.advance_all(0.05);
        }
        proche(position_de(&mut driver, 1), place, "figée");
        assert_eq!(vitesse_de(&mut driver, 1), [0.0; 3]);
        assert!(driver.set_frozen(bille, false));
        assert_eq!(vitesse_de(&mut driver, 1), [0.0; 3]);
        for _ in 0..10 {
            driver.advance_all(0.05);
        }
        assert!(
            position_de(&mut driver, 1)[1] < place[1] - 0.5,
            "elle retombe"
        );
        assert!(
            !driver.set_frozen(Handle::new(9, 1), true),
            "assembly inconnue"
        );
    }

    #[test]
    fn adr183_d3_figer_une_assembly_suspendue_la_sort_de_la_suspension() {
        let mut driver = SimDriver::new();
        proxy_bille(&mut driver, 1, BodyKind::Dynamic, 0.0);
        driver.suspend_assembly(Handle::new(1, 1));
        assert!(driver.set_frozen(Handle::new(1, 1), true));
        driver.advance_all(0.05);
        let etat = driver.collect_states()[0];
        assert_eq!(
            etat.flags & ax_model::dm::physics::body_state_flags::SUSPENDED,
            0
        );
    }

    #[test]
    fn adr183_d4_une_figee_porte_une_caisse_et_la_monte_quand_on_la_mene() {
        let mut driver = SimDriver::new();
        let plateau = Handle::new(1, 1);
        boite(&mut driver, 1, 5.0, [2.0, 0.25, 2.0]);
        assert!(driver.set_frozen(plateau, true));
        boite(&mut driver, 2, 5.8, [0.5, 0.5, 0.5]);
        for _ in 0..40 {
            driver.advance_all(0.05);
        }
        proche(
            position_de(&mut driver, 1),
            [0.0, 5.0, 0.0],
            "le plateau ne cède pas",
        );
        let posee = position_de(&mut driver, 2)[1];
        assert!(
            (posee - 5.75).abs() < 0.05,
            "la caisse repose dessus : {posee}"
        );
        for k in 1..=40 {
            let y = 5.0 + 0.05 * f64::from(k);
            driver.apply_set_kinematic(
                plateau,
                ax_model::dm::commands::ROOT_BODY,
                DVec3::new(0.0, y, 0.0),
                Quat::IDENTITY,
            );
            driver.advance_all(0.05);
            if k == 20 {
                let montee = vitesse_de(&mut driver, 1)[1];
                assert!(
                    (montee - 1.0).abs() < 0.05,
                    "0,05 bloc par tick, répartis sur les sous-pas, font 1 m/s : {montee}"
                );
            }
        }
        proche(
            position_de(&mut driver, 1),
            [0.0, 7.0, 0.0],
            "le plateau est arrivé",
        );
        let montee = position_de(&mut driver, 2)[1];
        assert!((montee - 7.75).abs() < 0.1, "la caisse a suivi : {montee}");
        driver.advance_all(0.05);
        assert_eq!(vitesse_de(&mut driver, 1), [0.0; 3], "arrivé, il s'arrête");
    }

    #[test]
    fn adr183_d4_une_figee_menee_tire_ce_qui_lui_est_attache() {
        let mut driver = SimDriver::new();
        proxy_bille(&mut driver, 1, BodyKind::Dynamic, 0.0);
        proxy_bille(&mut driver, 2, BodyKind::Dynamic, 2.0);
        assert!(driver.apply_attach(&attache_rigide(1, 2, 2.0)));
        assert!(driver.set_frozen(Handle::new(1, 1), true));
        let depart = position_de(&mut driver, 1);
        for k in 1..=40 {
            let x = depart[0] - 0.1 * f64::from(k);
            driver.apply_set_kinematic(
                Handle::new(1, 1),
                ax_model::dm::commands::ROOT_BODY,
                DVec3::new(x, depart[1], depart[2]),
                Quat::IDENTITY,
            );
            driver.advance_all(0.05);
        }
        let menee = position_de(&mut driver, 1);
        let attelee = position_de(&mut driver, 2);
        assert!(
            (menee[0] - (depart[0] - 4.0)).abs() < 1.0e-3,
            "menée : {menee:?}"
        );
        let ecart = ((menee[0] - attelee[0]).powi(2)
            + (menee[1] - attelee[1]).powi(2)
            + (menee[2] - attelee[2]).powi(2))
        .sqrt();
        assert!(
            (ecart - 2.0).abs() < 0.1,
            "l'attelée suit, à {ecart} blocs : {attelee:?}"
        );
    }

    #[test]
    fn adr183_d4_une_assembly_dynamique_ne_se_mene_pas() {
        let (mut driver, _) = bille_libre();
        driver.apply_set_kinematic(
            Handle::new(1, 1),
            ax_model::dm::commands::ROOT_BODY,
            DVec3::new(30.0, 5.0, 0.0),
            Quat::IDENTITY,
        );
        driver.advance_all(0.05);
        assert!(position_de(&mut driver, 1)[0].abs() < 1.0e-3);
    }

    fn proxy_bille(driver: &mut SimDriver, index: u32, kind: BodyKind, x: f64) {
        driver
            .create_assembly(
                0,
                Handle::new(index, 1),
                WorldTransform {
                    position: [x, 5.0, 0.0],
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                kind,
                &[BodyCollider {
                    shape: Shape::Ball { radius: 0.5 },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("bille créée");
    }

    fn position_de(driver: &mut SimDriver, index: u32) -> [f64; 3] {
        driver
            .collect_states()
            .into_iter()
            .find(|state| state.handle == Handle::new(index, 1))
            .expect("corps rapporté")
            .position
    }

    #[test]
    fn adr168_set_assembly_pose_pose_les_corps_cinematiques_seuls() {
        // ADR-168, précision 6c-C2 : un proxy cinématique va où on le pose ; un corps simulé ne se laisse pas
        // déplacer ; un node absent, une pose non finie ne changent rien.
        let mut driver = SimDriver::new();
        proxy_bille(&mut driver, 1, BodyKind::Kinematic, 0.0);
        proxy_bille(&mut driver, 2, BodyKind::Dynamic, 40.0);
        driver.apply_assembly_pose(
            Handle::new(1, 1),
            &[(0, DVec3::new(10.0, 5.0, 2.0), Quat::from_rotation_y(0.5))],
        );
        driver.apply_assembly_pose(
            Handle::new(2, 1),
            &[(0, DVec3::new(-30.0, 5.0, 0.0), Quat::IDENTITY)],
        );
        driver.advance_all(1.0 / 20.0);
        let proxy = position_de(&mut driver, 1);
        assert!(
            (proxy[0] - 10.0).abs() < 1.0e-4 && (proxy[2] - 2.0).abs() < 1.0e-4,
            "{proxy:?}"
        );
        assert!(
            position_de(&mut driver, 2)[0] > 39.0,
            "un corps simulé ne se téléporte pas"
        );

        driver.apply_assembly_pose(
            Handle::new(1, 1),
            &[(7, DVec3::new(0.0, 0.0, 0.0), Quat::IDENTITY)],
        );
        driver.apply_assembly_pose(
            Handle::new(1, 1),
            &[(0, DVec3::new(f64::NAN, 0.0, 0.0), Quat::IDENTITY)],
        );
        driver.apply_assembly_pose(
            Handle::new(1, 1),
            &[(0, DVec3::ZERO, Quat::from_xyzw(0.0, 0.0, 0.0, 0.0))],
        );
        driver.advance_all(1.0 / 20.0);
        let reste = position_de(&mut driver, 1);
        assert!(
            (reste[0] - 10.0).abs() < 1.0e-4,
            "node absent, pose non finie, rotation nulle : rien ne bouge"
        );
    }

    #[test]
    fn adr168_un_proxy_cinematique_pousse_un_corps_simule() {
        // ADR-168 D1 : les contacts avec les autres assemblies se prédisent — le proxy, posé pas à pas, pousse.
        let mut driver = SimDriver::new();
        driver.apply_dimension_env(0, Vec3::ZERO, Vec3::ZERO, None);
        proxy_bille(&mut driver, 1, BodyKind::Kinematic, 0.0);
        proxy_bille(&mut driver, 2, BodyKind::Dynamic, 1.2);
        for pas in 1..=10 {
            driver.apply_assembly_pose(
                Handle::new(1, 1),
                &[(
                    0,
                    DVec3::new(0.1 * f64::from(pas), 5.0, 0.0),
                    Quat::IDENTITY,
                )],
            );
            driver.advance_all(1.0 / 20.0);
        }
        let poussee = position_de(&mut driver, 2);
        assert!(
            poussee[0] > 1.5,
            "la bille simulée a été poussée : {poussee:?}"
        );
    }

    #[test]
    fn collect_couvre_les_dimensions_dans_l_ordre() {
        let mut driver = SimDriver::new();
        // Dimension 0 : origine décalée, une bille identifiée.
        let ball0 = driver
            .world_or_create(
                0,
                config(),
                FloatingOrigin::new(DVec3::new(1000.0, 0.0, 0.0)),
            )
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, 5.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        driver
            .world_mut(0)
            .unwrap()
            .set_body_identity(ball0, Handle::new(10, 1), 0);
        // Dimension 1 : origine à zéro, une bille identifiée.
        let ball1 = driver
            .world_or_create(1, config(), FloatingOrigin::new(DVec3::ZERO))
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, 2.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        driver
            .world_mut(1)
            .unwrap()
            .set_body_identity(ball1, Handle::new(20, 1), 0);

        driver.advance_all(1.0 / 60.0);
        let states = driver.collect_states();
        assert_eq!(states.len(), 2);
        // Dimension 0 d'abord (clé la plus basse), avec son origine recomposée.
        assert_eq!(states[0].handle, Handle::new(10, 1));
        assert!((states[0].position[0] - 1000.0).abs() < 1e-3);
        assert_eq!(states[1].handle, Handle::new(20, 1));
        assert!(states[1].position[0].abs() < 1e-3);
    }

    #[test]
    fn la_duree_d_une_etape_additionne_celles_des_dimensions() {
        // R-661 : chaque monde mesure ses étapes ; le pilote en rend la somme, que la
        // télémétrie publie pour le pas entier.
        let mut driver = SimDriver::new();
        assert_eq!(driver.stage_duration(Stage::Integration), 0, "aucun monde");
        for dimension in [0, 1] {
            driver
                .world_or_create(dimension, config(), FloatingOrigin::new(DVec3::ZERO))
                .add_body(
                    BodyKind::Dynamic,
                    Vec3::new(0.0, 5.0, 0.0),
                    Quat::IDENTITY,
                    Shape::Ball { radius: 0.5 },
                )
                .unwrap();
        }

        driver.advance_all(1.0 / 60.0);
        for stage in [Stage::Integration, Stage::Contacts] {
            let par_monde: u64 = [0, 1]
                .iter()
                .map(|&dimension| driver.world_mut(dimension).unwrap().stage_duration(stage))
                .sum();
            assert_eq!(driver.stage_duration(stage), par_monde, "{stage:?}");
        }
        // Les contacts d'une bille en chute libre peuvent tenir sous la résolution de
        // l'horloge ; le pas de rapier, non.
        assert!(
            driver.stage_duration(Stage::Integration) > 0,
            "intégration mesurée"
        );
    }

    #[test]
    fn collect_reports_garde_l_appariement_entre_dimensions() {
        // ADR-120 : la concaténation des dimensions garde chaque emprise au rang
        // de son état — des formes de tailles distinctes le rendent visible.
        let mut driver = SimDriver::new();
        let petite = driver
            .world_or_create(0, config(), FloatingOrigin::new(DVec3::ZERO))
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, 5.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        driver
            .world_mut(0)
            .unwrap()
            .set_body_identity(petite, Handle::new(10, 1), 0);
        let grande = driver
            .world_or_create(
                1,
                config(),
                FloatingOrigin::new(DVec3::new(5000.0, 0.0, 0.0)),
            )
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, 5.0, 0.0),
                Quat::IDENTITY,
                Shape::Cuboid {
                    half_extents: [1.0, 2.0, 3.0],
                },
            )
            .unwrap();
        driver
            .world_mut(1)
            .unwrap()
            .set_body_identity(grande, Handle::new(20, 1), 0);

        let reports = driver.collect_reports();
        assert_eq!(reports.states.len(), 2);
        assert_eq!(reports.bounds.len(), 2);
        assert_eq!(reports.states[0].handle, Handle::new(10, 1));
        assert_eq!(reports.bounds[0].max, [0.5, 0.5, 0.5]);
        assert_eq!(reports.states[1].handle, Handle::new(20, 1));
        assert_eq!(reports.bounds[1].max, [1.0, 2.0, 3.0]);
        assert_eq!(reports.bounds[1].min, [-1.0, -2.0, -3.0]);
    }

    #[test]
    fn collect_est_deterministe() {
        let run = || {
            let mut driver = SimDriver::new();
            let ball = driver
                .world_or_create(3, config(), FloatingOrigin::new(DVec3::ZERO))
                .add_body(
                    BodyKind::Dynamic,
                    Vec3::new(0.1, 5.0, 0.0),
                    Quat::IDENTITY,
                    Shape::Ball { radius: 0.5 },
                )
                .unwrap();
            driver
                .world_mut(3)
                .unwrap()
                .set_body_identity(ball, Handle::new(1, 1), 0);
            for _ in 0..120 {
                driver.advance_all(1.0 / 60.0);
            }
            driver.collect_states()
        };
        assert_eq!(run(), run());
    }

    #[test]
    fn t371_un_corps_repose_sur_une_tuile_de_collision_monde() {
        let mut driver = SimDriver::new();
        // Une tuile-sol : une dalle 16×1×16 au bas de la section (0, 0, 0).
        let posee = driver.set_world_tile(
            0,
            [0, 0, 0],
            &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
            ContactMaterial::default(),
        );
        assert!(posee, "la tuile est posée");
        assert_eq!(driver.world_tile_count(), 1);

        // Un corps dynamique lâché au-dessus de la dalle.
        let spawn = WorldTransform {
            position: [8.0, 6.0, 8.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        driver.create_assembly(
            0,
            Handle::new(1, 1),
            spawn,
            BodyKind::Dynamic,
            &[BodyCollider {
                shape: Shape::Ball { radius: 0.5 },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        );

        // Une chute : le corps doit reposer sur la dalle, pas la traverser.
        for _ in 0..180 {
            driver.advance_all(1.0 / 60.0);
        }
        let states = driver.collect_states();
        // La tuile est statique : seule la bille dynamique est collectée.
        assert_eq!(states.len(), 1, "seul le corps dynamique est collecté");
        let y = states[0].position[1];
        // Sommet de la dalle à y=1, plus le rayon 0.5 : le centre repose vers 1.5,
        // franchement au-dessus de 1 (pas de traversée) et bien en deçà du départ (6).
        assert!(y > 1.0, "le corps a traversé la dalle (y={y})");
        assert!(
            y < 2.0,
            "le corps ne s'est pas immobilisé sur la dalle (y={y})"
        );
    }

    #[test]
    fn t374_un_corps_repose_sur_une_tuile_champ_de_hauteurs() {
        let mut driver = SimDriver::new();
        // Une tuile-sol en champ de hauteurs : grille 2×2 plate à hauteur 1,
        // étendue 16×16, sur la section (0, 0, 0). Surface à y = 0 + 1×1 = 1.
        let posee = driver.set_world_tile_heightfield(
            0,
            [0, 0, 0],
            2,
            2,
            vec![1.0, 1.0, 1.0, 1.0],
            [16.0, 1.0, 16.0],
            ContactMaterial::default(),
        );
        assert!(posee, "la tuile champ de hauteurs est posée");
        assert_eq!(driver.world_tile_count(), 1);

        // Un corps dynamique lâché au-dessus du champ.
        let spawn = WorldTransform {
            position: [8.0, 6.0, 8.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        driver.create_assembly(
            0,
            Handle::new(1, 1),
            spawn,
            BodyKind::Dynamic,
            &[BodyCollider {
                shape: Shape::Ball { radius: 0.5 },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        );

        for _ in 0..180 {
            driver.advance_all(1.0 / 60.0);
        }
        let states = driver.collect_states();
        // La tuile est statique : seule la bille dynamique est collectée.
        assert_eq!(states.len(), 1, "seul le corps dynamique est collecté");
        let y = states[0].position[1];
        // Surface à y=1, plus le rayon 0.5 : le centre repose vers 1.5, au-dessus de
        // 1 (pas de traversée) et bien en deçà du départ (6).
        assert!(y > 1.0, "le corps a traversé le champ de hauteurs (y={y})");
        assert!(
            y < 2.0,
            "le corps ne s'est pas immobilisé sur le champ (y={y})"
        );
    }

    #[test]
    fn t374_une_tuile_champ_de_hauteurs_invalide_ne_se_pose_pas() {
        let mut driver = SimDriver::new();
        // Nombre de hauteurs incohérent avec rows×cols : refus propre, sans panique.
        assert!(!driver.set_world_tile_heightfield(
            0,
            [0, 0, 0],
            2,
            2,
            vec![1.0, 1.0, 1.0],
            [16.0, 1.0, 16.0],
            ContactMaterial::default(),
        ));
        assert_eq!(driver.world_tile_count(), 0);
        // Un champ valide se pose, puis un champ invalide sur la même section la retire.
        assert!(driver.set_world_tile_heightfield(
            0,
            [0, 0, 0],
            2,
            2,
            vec![0.0, 0.0, 0.0, 0.0],
            [16.0, 1.0, 16.0],
            ContactMaterial::default(),
        ));
        assert_eq!(driver.world_tile_count(), 1);
        assert!(!driver.set_world_tile_heightfield(
            0,
            [0, 0, 0],
            1, // moins de 2 lignes : invalide
            2,
            vec![0.0, 0.0],
            [16.0, 1.0, 16.0],
            ContactMaterial::default(),
        ));
        assert_eq!(driver.world_tile_count(), 0);
    }

    #[test]
    fn t375_le_materiau_de_tuile_change_la_friction() {
        // R-643 : la friction de la tuile freine un corps qui glisse dessus. Même
        // impulsion horizontale, deux frottements : le corps glisse plus loin sur la
        // tuile la moins rugueuse — c'est la friction des roues contre le monde.
        let distance_glissee = |friction: f32| {
            let mut driver = SimDriver::new();
            driver.set_world_tile(
                0,
                [0, 0, 0],
                &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
                ContactMaterial::sanitized(friction, 0.0),
            );
            // Une caisse posée sur la dalle (sommet y=1, demi-hauteur 0.5 → centre 1.5).
            let spawn = WorldTransform {
                position: [8.0, 1.5, 8.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            driver.create_assembly(
                0,
                Handle::new(1, 1),
                spawn,
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Cuboid {
                        half_extents: [0.5, 0.5, 0.5],
                    },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            );
            // Laisser la caisse se poser franchement avant de la pousser.
            for _ in 0..30 {
                driver.advance_all(1.0 / 60.0);
            }
            let depart = driver.collect_states()[0].position[0];
            // Une forte impulsion horizontale, au centre de masse (sans couple).
            driver.apply_impulse(
                Handle::new(1, 1),
                ax_model::dm::commands::ROOT_BODY,
                Vec3::new(4000.0, 0.0, 0.0),
                Vec3::ZERO,
                false,
            );
            for _ in 0..180 {
                driver.advance_all(1.0 / 60.0);
            }
            driver.collect_states()[0].position[0] - depart
        };
        let peu_rugueux = distance_glissee(0.0);
        let tres_rugueux = distance_glissee(2.0);
        assert!(
            peu_rugueux > 0.0,
            "l'impulsion pousse la caisse en +x (glissé {peu_rugueux})"
        );
        assert!(
            peu_rugueux > tres_rugueux * 1.5,
            "la caisse glisse plus loin sur une tuile peu rugueuse : {peu_rugueux} vs {tres_rugueux}"
        );
    }

    #[test]
    fn t375_le_materiau_de_tuile_change_le_rebond() {
        // R-643 : la restitution de la tuile renvoie un corps qui la percute — c'est
        // l'énergie des impacts contre le monde. Un sol rebondissant relance la bille
        // plus haut qu'un sol amortissant.
        let sommet_apres_impact = |restitution: f32| {
            let mut driver = SimDriver::new();
            driver.set_world_tile(
                0,
                [0, 0, 0],
                &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
                ContactMaterial::sanitized(0.5, restitution),
            );
            let spawn = WorldTransform {
                position: [8.0, 6.0, 8.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            };
            driver.create_assembly(
                0,
                Handle::new(1, 1),
                spawn,
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Ball { radius: 0.5 },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            );
            // Chute, impact, rebond : on suit le sommet atteint après le premier contact.
            // La position monde est recomposée en f64 par l'origine flottante.
            let mut a_touche = false;
            let mut sommet = 0.0_f64;
            for _ in 0..240 {
                driver.advance_all(1.0 / 60.0);
                let y = driver.collect_states()[0].position[1];
                if !a_touche && y < 1.7 {
                    a_touche = true;
                }
                if a_touche {
                    sommet = sommet.max(y);
                }
            }
            sommet
        };
        let rebondissant = sommet_apres_impact(1.0);
        let amortissant = sommet_apres_impact(0.0);
        assert!(
            rebondissant > amortissant + 0.2,
            "un sol rebondissant relance plus haut : {rebondissant} vs {amortissant}"
        );
    }

    /// Lâche un cube de densité donnée dans une section pourvue d'un sol de collision
    /// et, si `eau`, d'un volume d'eau (densité 1000) de y=1 à y=9. Rend l'altitude du
    /// corps après stabilisation. Le cube porte une traînée pour amortir le ballant.
    fn altitude_apres_chute(densite: f32, eau: bool, x: f64) -> f64 {
        let mut driver = SimDriver::new();
        // Sol de collision : dalle 16×1×16 au bas de la section.
        driver.set_world_tile(
            0,
            [0, 0, 0],
            &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
            ContactMaterial::default(),
        );
        if eau {
            // Eau localisée en x ∈ [0, 4], toute la profondeur, de y=1 à y=9.
            driver.set_world_fluid_tile(
                0,
                [0, 0, 0],
                &dense(&[[0.0, 1.0, 0.0, 4.0, 9.0, 16.0]], 1000.0),
            );
        }
        let spawn = WorldTransform {
            position: [x, 7.0, 8.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        let body = driver
            .create_assembly(
                0,
                Handle::new(1, 1),
                spawn,
                BodyKind::Dynamic,
                &[BodyCollider {
                    // Un cube : volume = volume de l'AABB, flottabilité sans biais.
                    shape: Shape::Cuboid {
                        half_extents: [0.5, 0.5, 0.5],
                    },
                    density: densite,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .expect("le corps est créé");
        // Une traînée amortit le ballant dans l'eau : le corps se stabilise.
        driver.world_mut(0).unwrap().set_drag(body, 1.0, 1.0);
        for _ in 0..600 {
            driver.advance_all(1.0 / 60.0);
        }
        driver.collect_states()[0].position[1]
    }

    #[test]
    fn un_corps_leger_flotte_dans_un_volume_de_fluide() {
        // R-642 : un cube moins dense que l'eau (500 < 1000) flotte, porté par le
        // volume de fluide de la tuile — il se stabilise près de la surface (y=9), très
        // au-dessus du fond (sommet de dalle y=1).
        let y = altitude_apres_chute(500.0, true, 2.0);
        assert!(y > 6.0, "le cube léger flotte près de la surface (y={y})");
        assert!(y < 11.0, "le cube léger ne s'envole pas (y={y})");
    }

    #[test]
    fn le_volume_de_fluide_est_localise() {
        // R-642 : le fluide est un volume, pas un plan infini. Deux cubes légers
        // identiques : celui dans l'eau (x=2, boîte x∈[0,4]) flotte ; celui hors de
        // l'eau (x=10) tombe et repose sur le sol (y≈1.5).
        let dans_l_eau = altitude_apres_chute(500.0, true, 2.0);
        let hors_de_l_eau = altitude_apres_chute(500.0, true, 10.0);
        assert!(
            dans_l_eau > hors_de_l_eau + 3.0,
            "le cube dans l'eau flotte bien au-dessus de celui hors de l'eau : {dans_l_eau} vs {hors_de_l_eau}"
        );
        assert!(
            hors_de_l_eau < 3.0,
            "hors de l'eau, le cube repose sur le sol (y={hors_de_l_eau})"
        );
    }

    #[test]
    fn un_corps_dense_coule_dans_un_volume_de_fluide() {
        // R-642 : un cube plus dense que l'eau (2000 > 1000) coule malgré la poussée et
        // repose sur le sol, tandis que le même cube léger flotte.
        let lourd = altitude_apres_chute(2000.0, true, 2.0);
        let leger = altitude_apres_chute(500.0, true, 2.0);
        assert!(lourd < 3.0, "le cube dense coule au fond (y={lourd})");
        assert!(
            leger > lourd + 3.0,
            "le cube léger flotte bien au-dessus du dense : {leger} vs {lourd}"
        );
    }

    #[test]
    fn t375_une_tuile_de_fluide_se_remplace_et_se_retire() {
        let mut driver = SimDriver::new();
        assert!(driver.set_world_fluid_tile(
            0,
            [1, 0, 2],
            &dense(&[[0.0, 0.0, 0.0, 4.0, 4.0, 4.0]], 1000.0)
        ));
        // Reposer la même section remplace le volume sans en cumuler un second.
        assert!(driver.set_world_fluid_tile(
            0,
            [1, 0, 2],
            &dense(&[[0.0, 0.0, 0.0, 8.0, 8.0, 8.0]], 1000.0)
        ));
        assert_eq!(driver.world_fluid_tile_count(), 1);
        // Une densité non positive retire le volume.
        assert!(!driver.set_world_fluid_tile(
            0,
            [1, 0, 2],
            &dense(&[[0.0, 0.0, 0.0, 4.0, 4.0, 4.0]], 0.0)
        ));
        assert_eq!(driver.world_fluid_tile_count(), 0);
        // Retirer une tuile de fluide absente est faux, sans paniquer.
        assert!(!driver.remove_world_fluid_tile(0, [9, 9, 9]));
    }

    #[test]
    fn t371_une_tuile_se_remplace_et_se_retire() {
        let mut driver = SimDriver::new();
        assert!(driver.set_world_tile(
            0,
            [1, 0, 2],
            &[[0.0, 0.0, 0.0, 1.0, 1.0, 1.0]],
            ContactMaterial::default()
        ));
        // Reposer la même section remplace la tuile sans en cumuler une seconde.
        assert!(driver.set_world_tile(
            0,
            [1, 0, 2],
            &[[0.0, 0.0, 0.0, 2.0, 2.0, 2.0]],
            ContactMaterial::default()
        ));
        assert_eq!(driver.world_tile_count(), 1);
        // Une liste vide retire la tuile.
        assert!(!driver.set_world_tile(0, [1, 0, 2], &[], ContactMaterial::default()));
        assert_eq!(driver.world_tile_count(), 0);
        // Retirer une tuile absente est faux, sans paniquer.
        assert!(!driver.remove_world_tile(0, [9, 9, 9]));
    }

    /// Les boîtes d'une section dont les `couches` couches du bas sont pleines : une par
    /// bloc, dans l'ordre où le pont Forge les lit (x, puis y, puis z).
    fn blocs_pleins(couches: u32) -> Vec<[f32; 6]> {
        let mut boites = Vec::new();
        for x in 0..16u8 {
            for y in 0..couches {
                for z in 0..16u8 {
                    let (x, y, z) = (f32::from(x), y as f32, f32::from(z));
                    boites.push([x, y, z, x + 1.0, y + 1.0, z + 1.0]);
                }
            }
        }
        boites
    }

    #[test]
    fn t371_une_tuile_porte_ses_boites_en_compounds_d_au_plus_64() {
        // Fiche 5.30, étape 3, et §10.3 : des compounds statiques d'au plus 64 boîtes, et
        // non un collider par boîte — rapier refait tout l'arbre de sa phase large à chaque
        // retrait de collider, en temps proportionnel à son nombre de feuilles.
        let mut driver = SimDriver::new();
        let pleine = blocs_pleins(16);
        assert!(driver.set_world_tile(0, [0, 0, 0], &pleine, ContactMaterial::default()));
        assert_eq!(driver.collider_count(), 4096 / MAX_COMPOUND_PARTS);

        // Une boîte de plus fait un paquet de plus ; une boîte seule reste une boîte.
        for (boites, colliders) in [(1, 1), (64, 1), (65, 2), (128, 2), (129, 3)] {
            let mut driver = SimDriver::new();
            assert!(driver.set_world_tile(
                0,
                [0, 0, 0],
                &pleine[..boites],
                ContactMaterial::default()
            ));
            assert_eq!(driver.collider_count(), colliders, "{boites} boîtes");
        }
    }

    #[test]
    fn t371_les_paquets_d_une_tuile_pleine_sont_des_cubes_de_4_blocs() {
        // Regroupées par voisinage (courbe de Morton), 64 boîtes d'une section pleine
        // forment un cube de 4³ blocs : l'emprise d'un paquet ne recouvre que ses voisins.
        let mut driver = SimDriver::new();
        assert!(driver.set_world_tile(0, [0, 0, 0], &blocs_pleins(16), ContactMaterial::default()));
        let emprises = driver.dimensions[&(0, 0)].world.collider_aabbs();
        assert_eq!(emprises.len(), 64);
        let mut coins = std::collections::BTreeSet::new();
        for (min, max) in emprises {
            assert!(
                (max - min - Vec3::splat(4.0)).abs().max_element() < 1.0e-4,
                "paquet de {min} à {max}, pas un cube de 4 blocs"
            );
            // Aligné sur la grille de 4 : chaque cube de la section est couvert une fois.
            coins.insert([min.x as i32, min.y as i32, min.z as i32]);
        }
        assert_eq!(
            coins.len(),
            64,
            "les 64 cubes de 4³ couvrent la section sans doublon"
        );
    }

    #[test]
    fn t371_un_corps_repose_sur_une_tuile_en_compounds() {
        // Une section dont les trois couches du bas sont pleines : 768 boîtes, douze
        // compounds. Un cube lâché au-dessus s'y pose sans la traverser.
        let mut driver = SimDriver::new();
        assert!(driver.set_world_tile(0, [0, 0, 0], &blocs_pleins(3), ContactMaterial::default()));
        assert_eq!(driver.collider_count(), 768 / MAX_COMPOUND_PARTS);
        driver.create_assembly(
            0,
            Handle::new(1, 1),
            WorldTransform {
                position: [7.3, 8.0, 8.6],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            BodyKind::Dynamic,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.5, 0.5],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        );
        for _ in 0..180 {
            driver.advance_all(1.0 / 60.0);
        }
        let y = driver.collect_states()[0].position[1];
        // Sommet du sol à y = 3, plus la demi-hauteur du cube : repos vers 3,5.
        assert!(
            (y - 3.5).abs() < 0.05,
            "le cube ne repose pas sur le sol (y={y})"
        );
    }

    #[test]
    fn t371_une_tuile_en_compounds_donne_le_meme_resultat_d_une_execution_a_l_autre() {
        // R-1020 : le regroupement ne dépend que de l'entrée.
        let run = || {
            let mut driver = SimDriver::new();
            driver.set_world_tile(0, [0, 0, 0], &blocs_pleins(3), ContactMaterial::default());
            driver.create_assembly(
                0,
                Handle::new(1, 1),
                WorldTransform {
                    position: [7.3, 8.0, 8.6],
                    // 0,2 rad autour de x : le cube touche le sol par une arête, sur
                    // plusieurs paquets à la fois.
                    rotation: [0.099_833_42, 0.0, 0.0, 0.995_004_2],
                },
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Cuboid {
                        half_extents: [0.5, 0.5, 0.5],
                    },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            );
            for _ in 0..120 {
                driver.advance_all(1.0 / 60.0);
            }
            driver.collect_states()
        };
        assert_eq!(run(), run());
    }

    /// ADR-243 D4 : les multiplicateurs d'une dimension se posent aux mondes déjà là et naissent avec ceux qui viendront ;
    /// trois fois 1 retire le réglage (T-1502).
    #[test]
    fn t1502_les_multiplicateurs_de_dimension_suivent_les_mondes_deja_la_et_ceux_qui_naissent() {
        let mut driver = SimDriver::new();
        // Avant tout monde : le réglage attend la naissance de la grappe.
        driver.set_damage_scales(3, [2.0, 3.0, 5.0]);
        let first = driver.new_cluster(3, DVec3::ZERO);
        assert_eq!(
            driver.cluster_world(first).unwrap().damage_scales(),
            [2.0, 3.0, 5.0]
        );
        // Une autre dimension n'en reçoit rien.
        let other = driver.new_cluster(4, DVec3::ZERO);
        assert_eq!(
            driver.cluster_world(other).unwrap().damage_scales(),
            [1.0; 3]
        );
        // Un monde déjà là suit un changement ; une seconde grappe de la dimension naît avec lui.
        driver.set_damage_scales(3, [0.5, 1.0, 7.0]);
        assert_eq!(
            driver.cluster_world(first).unwrap().damage_scales(),
            [0.5, 1.0, 7.0]
        );
        let second = driver.new_cluster(3, DVec3::ZERO);
        assert_eq!(
            driver.cluster_world(second).unwrap().damage_scales(),
            [0.5, 1.0, 7.0]
        );
        // Trois fois 1 : le réglage est retiré, aux mondes présents comme aux futurs.
        driver.set_damage_scales(3, [1.0; 3]);
        assert_eq!(
            driver.cluster_world(first).unwrap().damage_scales(),
            [1.0; 3]
        );
        let third = driver.new_cluster(3, DVec3::ZERO);
        assert_eq!(
            driver.cluster_world(third).unwrap().damage_scales(),
            [1.0; 3]
        );
    }
}
