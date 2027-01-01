//! C-41, le solveur d'impacts (R-670 à R-673, R-1155 à R-1158, R-1180, ADR-235) : ce que la physique du serveur a
//! dissipé dans ses contacts devient des [`ImpactDesc`], côté par côté, en espace de part.
//!
//! ```text
//! sous-pas : collect_contact_work, collect_supports     tick : resolve_impacts
//!            contacts -> travail des impulsions                partage -> indentation -> charge tenue
//!            rayons   -> force d'appui                         -> tri -> agrégation -> bornes -> seq -> creux
//! ```
//!
//! L'énergie est le **travail des impulsions** du solveur, sommé sur les sous-pas (D1) : elle ne dépend ni de l'étalement du
//! choc, ni d'une formule de masse effective, et un contact au repos vaut zéro. La charge lente est une **profondeur
//! d'équilibre** (D4) : le registre des creux dit ce qui est déjà enfoncé, et rien ne ronge.

pub(crate) mod indentation;
mod spread;

use super::{effective_mass_at, solved_points, PhysicsWorld, PreStepMotion};
use crate::materials::{ImpactMaterial, MaterialTable};
use crate::proxies::ENTITY_IMPACT_MATERIAL;
use crate::scheduler::SimMode;
use crate::sim::handle_key;
use ax_det::QUANT_MAX;
use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{
    impact_flags, ExternalImpact, ImpactDesc, ImpactOrigin, NO_AUTHOR, NO_INDEX,
};
use ax_model::dm::physics::NO_MATERIAL;
use indentation::{Bounds, Nature};
use rapier3d::prelude::{
    Collider, ColliderHandle, ContactManifold, ContactPair, RigidBody, RigidBodyHandle,
};
use spread::Landing;
use std::collections::{BTreeMap, BTreeSet, HashMap};

/// Côté d'une cellule d'agrégation sans région, en mètres.
const DEFAULT_CELL: f32 = 0.25;
/// Épaisseur apparente sans région, en mètres.
const DEFAULT_THICKNESS: f32 = 0.002;
/// Échantillons au plus sur une empreinte longue.
const MAX_SAMPLES: usize = 8;
/// Points gardés d'une empreinte, les plus chargés.
const MAX_POINTS: usize = 8;
/// Une empreinte plus petite que ce côté, dans les deux sens, est une pointe, en mètres.
const POINT_FOOTPRINT: f32 = 0.02;
/// Deux points plus proches que cette distance sont confondus, en mètres.
const MERGED_POINTS: f32 = 1.0e-4;
/// Ticks qu'une charge de contact doit tenir avant d'écraser : un choc est plus bref (D4).
const PRESS_TICKS: usize = 3;
/// La charge d'appui qu'un train de roulement tient sans marquer son engin, en charges de repos (D5).
const RATED_LOADS: f32 = 3.0;
/// Creux retenus au plus par assembly ; au-delà, le moins profond part.
pub const MAX_DENTS: usize = 1024;

/// Jusqu'où, autour des colliders d'une assembly réparée, un corps endormi se réveille, en mètres.
const REACH: Vec3 = Vec3::splat(0.05);
/// Impacts gardés au plus en attendant leur lecture.
const MAX_WAITING: usize = 65_536;
/// Une normale plus verticale que ce cosinus, contre le terrain, est une chute (13.2).
const FALL_COSINE: f32 = core::f32::consts::FRAC_1_SQRT_2;

/// Les réglages du solveur d'impacts (`damage.*`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImpactSettings {
    /// `damage.enabled`.
    pub enabled: bool,
    /// `damage.max_impacts_per_tick` (R-671).
    pub max_per_tick: usize,
    /// `damage.min_impact_energy`, en joules (R-672).
    pub min_energy: f32,
    /// `damage.max_impact_energy`, en joules (R-673).
    pub max_energy: f32,
    /// `damage.default_sharp_factor` (R-1156).
    pub sharp_factor: f32,
    /// `damage.default_blunt_factor` (R-1156).
    pub blunt_factor: f32,
    /// `damage.crush_speed`, en m/s : la vitesse au plus d'un écrasement lent (ADR-235 D4).
    pub crush_speed: f32,
    /// `damage.author_memory_s` : ce que dure une poussée ou un conducteur descendu (ADR-235 D8).
    pub author_memory: f32,
}

impl Default for ImpactSettings {
    fn default() -> Self {
        Self {
            enabled: true,
            max_per_tick: 512,
            min_energy: 5.0,
            max_energy: 1.0e9,
            sharp_factor: 8.0,
            blunt_factor: 2.0,
            crush_speed: 0.5,
            author_memory: 10.0,
        }
    }
}

/// Les cellules d'une région de déformation, en espace de part.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImpactCells {
    /// Centre de la boîte de la région.
    pub center: Vec3,
    /// Sa rotation.
    pub rotation: Quat,
    /// Ses demi-dimensions.
    pub half: Vec3,
    /// Nœuds par axe, 2 au moins.
    pub resolution: [u8; 3],
    /// Épaisseur apparente, en mètres.
    pub thickness: f32,
    /// Le plus grand déplacement de sa tôle (`max_disp`), en mètres.
    pub max_disp: f32,
}

/// Ce qu'un choc frappe quand il touche un collider (13.1, C-41 étape 5).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImpactTarget {
    /// La part ; la racine, 0, par défaut (FM-32).
    pub part: u16,
    /// La zone de dommage, ou [`NO_INDEX`].
    pub zone: u16,
    /// La région de déformation, ou [`NO_INDEX`].
    pub region: u16,
    /// Le collider est celui de l'asset entier : `region` n'est que la première tôle de son corps, il les couvre toutes.
    pub whole: bool,
    /// L'origine de la part dans son corps.
    pub part_translation: Vec3,
    /// La rotation de la part dans son corps.
    pub part_rotation: Quat,
    /// Les cellules de la région, si elle est connue.
    pub cells: Option<ImpactCells>,
}

impl Default for ImpactTarget {
    fn default() -> Self {
        Self {
            part: 0,
            zone: NO_INDEX,
            region: NO_INDEX,
            whole: false,
            part_translation: Vec3::ZERO,
            part_rotation: Quat::IDENTITY,
            cells: None,
        }
    }
}

impl ImpactTarget {
    fn to_part(self, in_body: Vec3) -> Vec3 {
        self.part_rotation.conjugate() * (in_body - self.part_translation)
    }

    fn direction_to_part(self, in_body: Vec3) -> Vec3 {
        self.part_rotation.conjugate() * in_body
    }

    fn cell(&self, point: Vec3) -> [i16; 3] {
        let Some(cells) = &self.cells else {
            // Le transtypage sature.
            return (point / DEFAULT_CELL)
                .floor()
                .to_array()
                .map(|value| value as i16);
        };
        let local = (cells.rotation.conjugate() * (point - cells.center)).to_array();
        let half = cells.half.to_array();
        core::array::from_fn(|axis| {
            let count = f32::from(cells.resolution[axis].max(2) - 1);
            let along = (local[axis] / half[axis].max(f32::EPSILON) + 1.0) * 0.5 * count;
            along.floor().clamp(0.0, count - 1.0) as i16
        })
    }

    fn cell_size(&self) -> f32 {
        self.cells.map_or(DEFAULT_CELL, |cells| {
            let half = cells.half.to_array();
            (0..3)
                .map(|axis| 2.0 * half[axis] / f32::from(cells.resolution[axis].max(2) - 1))
                .fold(f32::INFINITY, f32::min)
                .max(0.01)
        })
    }

    /// Le plus petit creux que le champ retient : un demi-pas (14.4).
    fn least_dent(&self) -> f32 {
        self.cells
            .map_or(0.0, |cells| cells.max_disp / (2.0 * QUANT_MAX as f32))
    }

    fn thickness(&self) -> f32 {
        self.cells
            .map_or(DEFAULT_THICKNESS, |cells| cells.thickness)
    }

    /// Jusqu'où une charge tenue peut enfoncer (R-2287) : la borne de la tôle, ou la moitié du rayon de ce qui appuie si aucune
    /// région ne la dit.
    fn deepest(&self, radius: f32) -> f32 {
        self.cells
            .map_or(radius * 0.5, |cells| cells.max_disp.max(0.0))
    }
}

/// Un impact résolu, et ce que son rapport dit en plus.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ResolvedImpact {
    /// L'impact, en espace de part ; `deform_energy` et `stress` à zéro, que C-35 calcule.
    pub desc: ImpactDesc,
    /// Le point, dans le monde.
    pub point: DVec3,
    /// La normale sortante, dans le monde.
    pub normal: Vec3,
    /// L'enfoncement, en mètres (13.3bis).
    pub depth: f32,
    /// L'entité heurtée, `0` sans.
    pub other_entity: u32,
    /// L'épaisseur apparente de la région touchée, en mètres : ce que C-35 lit pour la contrainte (13.3, étape 2).
    pub thickness: f32,
    /// L'énergie de **tout** le creux d'une charge tenue, ce pas compris, en joules ; `0` pour un choc (R-2287). C'est elle, sur
    /// l'aire de tout le creux, qui donne la contrainte : jugé seul, chaque petit pas resterait élastique et s'effacerait.
    pub reached: f32,
    /// Ce que son énergie de déformation vaut dans une matière sans bord, où le noyau creuse : 1, ou plus si le creux d'un choc fort
    /// déborde de la pièce (R-2296), moins si un petit choc tombe au fond d'un creux (R-2298). Ni la santé ni la structure ne le
    /// comptent.
    pub gain: f32,
}

/// Les compteurs du solveur (`axion.impact.*`), depuis la dernière lecture.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct ImpactCounters {
    /// Impacts produits.
    pub count: u32,
    /// Impacts fondus dans un autre (R-671).
    pub aggregated: u32,
    /// Impacts rejetés (`E-8020`), non finis ou malformés.
    pub rejected: u32,
    /// Impacts dont l'énergie a été ramenée à `damage.max_impact_energy` (R-673).
    pub clipped: u32,
    /// Enfoncements ramenés à la moitié du rayon.
    pub deep_clamped: u32,
    /// Énergie dissipée par les contacts, en joules, avant tout partage.
    pub energy_sum: f64,
}

impl ImpactCounters {
    /// Ajoute ceux d'un autre monde.
    pub fn add(&mut self, other: &Self) {
        self.count = self.count.saturating_add(other.count);
        self.aggregated = self.aggregated.saturating_add(other.aggregated);
        self.rejected = self.rejected.saturating_add(other.rejected);
        self.clipped = self.clipped.saturating_add(other.clipped);
        self.deep_clamped = self.deep_clamped.saturating_add(other.deep_clamped);
        self.energy_sum += other.energy_sum;
    }
}

/// Un creux déjà enfoncé.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Dent {
    point: Vec3,
    radius: f32,
    depth: f32,
}

impl Dent {
    /// La profondeur de la calotte sous `point`.
    fn depth_at(&self, point: Vec3) -> f32 {
        (self.depth - (point - self.point).length_squared() / (2.0 * self.radius)).max(0.0)
    }
}

/// `(part, région, cellule)`.
type DentKey = (u16, u16, [i16; 3]);

/// Un responsable et le temps qu'on s'en souvient encore, en secondes.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
struct Remembered {
    entity: u32,
    left: f32,
}

impl Remembered {
    fn age(&mut self, dt: f32) {
        self.left -= dt;
        if self.left <= 0.0 {
            *self = Self::default();
        }
    }
}

/// Ce que le solveur garde d'une assembly d'un tick à l'autre.
#[derive(Debug, Clone, Default)]
pub(super) struct AssemblyImpacts {
    seq: u32,
    driver: u32,
    past_driver: Remembered,
    pusher: Remembered,
    /// Par maille, les creux qu'aucun autre ne couvre.
    dents: BTreeMap<DentKey, Vec<Dent>>,
    /// Leur nombre, toutes mailles : le recompter à chaque choc coûterait autant que le registre est plein.
    held: usize,
}

impl AssemblyImpacts {
    /// Ce qui est déjà enfoncé sous `point` : le plus profond des creux de sa cellule et de ses voisines.
    fn dent_at(&self, (part, region, cell): DentKey, point: Vec3) -> f32 {
        let mut held = 0.0f32;
        for x in -1..=1i16 {
            for y in -1..=1i16 {
                for z in -1..=1i16 {
                    let near = [
                        cell[0].saturating_add(x),
                        cell[1].saturating_add(y),
                        cell[2].saturating_add(z),
                    ];
                    for dent in self.dents.get(&(part, region, near)).into_iter().flatten() {
                        held = held.max(dent.depth_at(point));
                    }
                }
            }
        }
        held
    }

    /// Retient un creux, à moins qu'un autre de sa maille ne le couvre ; ceux qu'il couvre partent. Deux charges dans une maille
    /// gardent chacune le leur : en perdre un ferait recreuser sa charge à chaque tick (T-1710).
    fn keep_dent(&mut self, key: DentKey, dent: Dent) {
        let cell = self.dents.entry(key).or_default();
        if cell
            .iter()
            .any(|kept| kept.depth_at(dent.point) >= dent.depth)
        {
            return;
        }
        let before = cell.len();
        cell.retain(|kept| dent.depth_at(kept.point) < kept.depth);
        self.held -= before - cell.len();
        if self.held >= MAX_DENTS {
            self.forget_shallowest();
        }
        self.dents.entry(key).or_default().push(dent);
        self.held += 1;
    }

    /// Oublie les creux d'une part, ou tous.
    fn forget_dents(&mut self, part: Option<u16>) {
        self.dents
            .retain(|(of, _, _), _| part.is_some_and(|part| part != *of));
        self.held = self.dents.values().map(Vec::len).sum();
    }

    /// Oublie le moins profond des creux.
    fn forget_shallowest(&mut self) {
        let shallowest = self
            .dents
            .iter()
            .flat_map(|(key, cell)| {
                cell.iter()
                    .enumerate()
                    .map(move |(rank, d)| (*key, rank, d))
            })
            .min_by(|(_, _, a), (_, _, b)| a.depth.total_cmp(&b.depth))
            .map(|(key, rank, _)| (key, rank));
        if let Some((key, rank)) = shallowest {
            let cell = self.dents.get_mut(&key).expect("maille lue à l'instant");
            cell.remove(rank);
            self.held -= 1;
            if cell.is_empty() {
                self.dents.remove(&key);
            }
        }
    }
}

/// Ce que les contacts d'une assembly lui prennent et lui rendent en un tick, en joules.
#[derive(Debug, Clone, Copy, Default)]
struct Balance {
    taken: f64,
    /// Par les normales seules : un frottement qui pousse est un tapis ou une bande, dont le moteur paie l'énergie.
    given: f64,
}

impl Balance {
    /// La part de ce qu'ils prennent qui se perd vraiment.
    fn lost(&self) -> f64 {
        if self.taken > 0.0 {
            (1.0 - self.given / self.taken).max(0.0)
        } else {
            0.0
        }
    }
}

/// Une paire au contact pendant le tick, une par sens de normale : ce que ses sous-pas ont dissipé, et la géométrie du
/// plus fort.
#[derive(Debug, Clone)]
struct Touch {
    colliders: [ColliderHandle; 2],
    normal_work: f64,
    shear_work: f64,
    impulse: f32,
    strongest: f32,
    /// Les points porteurs, dans le repère du corps de chaque côté, et leur impulsion.
    points: [([Vec3; 2], f32); MAX_POINTS],
    count: usize,
    /// Du premier collider vers le second, dans le repère du corps de chaque côté.
    normal: [Vec3; 2],
    /// La normale dans le monde.
    world_normal: Vec3,
    slip: Vec3,
    speed: f32,
}

impl Touch {
    /// Le centre des forces, dans le repère du corps du côté `side`.
    fn center(&self, side: usize) -> Vec3 {
        let points = &self.points[..self.count];
        let total: f32 = points.iter().map(|(_, weight)| weight).sum();
        points
            .iter()
            .fold(Vec3::ZERO, |sum, (at, weight)| sum + at[side] * *weight)
            / total.max(f32::MIN_POSITIVE)
    }

    /// Ce que la normale puis le frottement ont pris au mouvement, en joules ; un contact qui a rendu n'a rien pris.
    fn taken(&self) -> [f64; 2] {
        [self.normal_work.max(0.0), self.shear_work.max(0.0)]
    }
}

/// Paire de colliders, sens de la normale.
type TouchKey = (u64, u64, u8);

/// L'appui d'un rayon — roue, échantillon de chenille, pied — pendant un sous-pas (ADR-235 D5).
#[derive(Debug, Clone, Copy)]
pub(super) struct Support {
    /// Le corps de l'engin qui s'appuie.
    pub carrier: RigidBodyHandle,
    /// Le rang de l'appui dans l'engin.
    pub slot: u32,
    /// Ce que le rayon touche.
    pub touched: SupportGround,
    /// Le point d'appui, au repère de la physique.
    pub point: Vec3,
    /// La normale de la surface, vers l'engin.
    pub normal: Vec3,
    /// Le rayon de l'appui, en mètres.
    pub radius: f32,
    /// La force d'appui, en newtons.
    pub load: f32,
    /// La charge de repos, en newtons.
    pub rest: f32,
}

/// Ce qu'un appui touche : le collider quand le rayon vient de le dire, son corps quand le pied y est resté posé.
#[derive(Debug, Clone, Copy)]
pub(super) enum SupportGround {
    /// Le collider touché.
    Collider(ColliderHandle),
    /// Le corps sous le pied.
    Body(RigidBodyHandle),
    /// Le terrain.
    World,
}

/// L'appui d'un rayon sur le tick.
#[derive(Debug, Clone, Copy)]
struct Press {
    last: Support,
    load: f32,
}

/// Un impact avant tri : un côté, une cellule.
#[derive(Debug, Clone, Copy)]
struct Raw {
    key: RawKey,
    desc: ImpactDesc,
    point: Vec3,
    normal: Vec3,
    other_entity: u32,
    hardness: f32,
    bounds: Bounds,
    thickness: f32,
    /// La profondeur qu'une charge tenue aura atteinte là où elle appuie ; `None` pour un choc.
    sunk: Option<f32>,
    /// [`ResolvedImpact::gain`].
    gain: f32,
    /// Un choc qui tient dans une maille : le plus petit creux que sa tôle garde, en mètres. Il ne creuse que ce qu'il ajoute au creux
    /// déjà là (R-2298). `None` pour un choc plus fort, ou une charge tenue.
    slight: Option<f32>,
}

/// L'ordre de R-670 : assembly, part, région, cellule, continu.
type RawKey = (u64, u16, u16, [i16; 3], bool);

/// L'état du solveur dans un monde.
#[derive(Debug, Default)]
pub(super) struct ImpactState {
    settings: ImpactSettings,
    materials: Vec<ImpactMaterial>,
    pub(super) targets: HashMap<ColliderHandle, ImpactTarget>,
    pub(super) assemblies: BTreeMap<u64, AssemblyImpacts>,
    touches: BTreeMap<TouchKey, Touch>,
    presses: BTreeMap<(u64, u32, u64), Press>,
    /// Les forces des derniers ticks de chaque paire, la plus récente d'abord.
    held: BTreeMap<TouchKey, [f32; PRESS_TICKS - 1]>,
    pub(super) external: Vec<ExternalImpact>,
    waiting: Vec<ResolvedImpact>,
    /// Les impacts du tick, que C-35 répartit à l'étape suivante (ADR-236 D1).
    pub(super) fresh: Vec<ResolvedImpact>,
    counters: ImpactCounters,
}

impl ImpactState {
    fn material(&self, index: u16) -> ImpactMaterial {
        self.materials
            .get(usize::from(index))
            .copied()
            .unwrap_or_default()
    }
}

/// Un côté d'un contact au moment de le résoudre.
#[derive(Debug, Clone, Copy)]
struct Side {
    collider: ColliderHandle,
    body: RigidBodyHandle,
    assembly: Handle,
    entity: u32,
    material: u16,
    law: ImpactMaterial,
}

/// Une empreinte sur un côté : ses échantillons, leur poids, leur aire.
struct Footprint {
    samples: [(Vec3, f32); MAX_SAMPLES],
    count: usize,
    area: f32,
    sharp: bool,
    long: bool,
}

/// Ce qui pousse sur un côté.
#[derive(Debug, Clone, Copy)]
struct Load {
    /// Dans le repère du corps.
    point: Vec3,
    /// Sortante du côté frappé, dans le repère du corps.
    normal: Vec3,
    /// La force tenue, en newtons.
    force: f32,
    footprint: f32,
    radius: f32,
}

fn collider_key(handle: ColliderHandle) -> u64 {
    let (index, generation) = handle.into_raw_parts();
    (u64::from(generation) << 32) | u64::from(index)
}

/// Le sens dominant d'une direction : 0 à 5.
fn facing(direction: Vec3) -> u8 {
    let size = direction.abs();
    let axis = if size.x >= size.y && size.x >= size.z {
        0
    } else if size.y >= size.z {
        1
    } else {
        2
    };
    let value = direction.to_array()[usize::from(axis)];
    axis * 2 + u8::from(value < 0.0)
}

/// Le rayon d'une forme ronde, qui touche par un point sans être une pointe.
fn round_radius(collider: &Collider) -> Option<f32> {
    let shape = collider.shape();
    shape
        .as_ball()
        .map(|ball| ball.radius)
        .or_else(|| shape.as_capsule().map(|capsule| capsule.radius))
        .or_else(|| shape.as_cylinder().map(|cylinder| cylinder.radius))
}

/// Les bornes de l'empreinte sur un collider, `normal` dans le repère de son corps.
fn bounds_of(collider: &Collider, target: &ImpactTarget, normal: Vec3) -> Bounds {
    let (half, along) = match &target.cells {
        Some(cells) => (
            cells.half,
            cells.rotation.conjugate() * target.direction_to_part(normal),
        ),
        None => {
            let turn = collider
                .position_wrt_parent()
                .map_or(Quat::IDENTITY, |pose| pose.rotation);
            (
                collider.shape().compute_local_aabb().half_extents(),
                turn.conjugate() * normal,
            )
        }
    };
    let along = along.abs();
    Bounds {
        thickness: target.thickness(),
        smallest_half: half.min_element(),
        projected_area: 4.0
            * (along.x * half.y * half.z + along.y * half.x * half.z + along.z * half.x * half.y),
    }
}

/// L'empreinte d'une paire sur un de ses côtés : le rectangle de ses points porteurs, découpé, chaque échantillon pesé par
/// la pression linéaire qui a le même centre.
fn footprint(touch: &Touch, side: usize, cell: f32) -> Footprint {
    let points = &touch.points[..touch.count];
    let normal = touch.normal[side];
    let center = touch.center(side);
    let flat = |v: Vec3| v - normal * v.dot(normal);
    let range = |axis: Vec3| {
        points
            .iter()
            .map(|(at, _)| (at[side] - center).dot(axis))
            .fold((f32::INFINITY, f32::NEG_INFINITY), |(low, high), x| {
                (low.min(x), high.max(x))
            })
    };
    // Le rectangle d'aire minimale a un côté le long d'un bord de l'enveloppe, donc d'une paire de points ; à aire égale, la
    // première paire l'emporte. Un point seul, ou des points confondus, n'ont pas d'étendue.
    let mut best = (f32::INFINITY, Vec3::ZERO, Vec3::ZERO);
    for (index, (from, _)) in points.iter().enumerate() {
        for (to, _) in &points[index + 1..] {
            let chord = flat(to[side] - from[side]);
            if chord.length_squared() < MERGED_POINTS * MERGED_POINTS {
                continue;
            }
            let u = chord.normalize();
            let v = normal.cross(u);
            let ((u0, u1), (v0, v1)) = (range(u), range(v));
            let area = (u1 - u0) * (v1 - v0);
            if area < best.0 {
                best = if u1 - u0 >= v1 - v0 {
                    (area, u, v)
                } else {
                    (area, v, -u)
                };
            }
        }
    }
    let (_, u, v) = best;
    let ((u0, u1), (v0, v1)) = (range(u), range(v));
    let (length, width) = ((u1 - u0).max(0.0), (v1 - v0).max(0.0));
    let slices = |extent: f32| ((extent / cell).ceil() as usize).clamp(1, MAX_SAMPLES);
    let (mut across, mut along) = (slices(length), slices(width));
    while across * along > MAX_SAMPLES {
        if across >= along {
            across -= 1;
        } else {
            along -= 1;
        }
    }
    // Le poids d'une tranche : `1 + c·s / moyenne(s²)`, `s` sa place depuis le milieu, `c` celle du centre des forces.
    let weigh = |count: usize, extent: f32, low: f32, index: usize| {
        let place = |i: usize| ((i as f32 + 0.5) / count as f32 - 0.5) * extent;
        let spread = (0..count).map(|i| place(i) * place(i)).sum::<f32>() / count as f32;
        let middle = low + extent * 0.5;
        let weight = if spread > 0.0 {
            (1.0 - middle * place(index) / spread).max(0.0)
        } else {
            1.0
        };
        (middle + place(index), weight)
    };
    let mut samples = [(center, 0.0); MAX_SAMPLES];
    let count = across * along;
    let mut sum = 0.0;
    for (index, sample) in samples[..count].iter_mut().enumerate() {
        let (x, wx) = weigh(across, length, u0, index % across);
        let (y, wy) = weigh(along, width, v0, index / across);
        *sample = (center + u * x + v * y, wx * wy);
        sum += wx * wy;
    }
    for sample in &mut samples[..count] {
        sample.1 = if sum > 0.0 {
            sample.1 / sum
        } else {
            1.0 / count as f32
        };
    }
    Footprint {
        samples,
        count,
        area: length * width,
        sharp: length < POINT_FOOTPRINT && width < POINT_FOOTPRINT,
        long: length > cell,
    }
}

impl PhysicsWorld {
    /// Règle le solveur d'impacts.
    pub fn set_impact_settings(&mut self, settings: ImpactSettings) {
        self.impacts.settings = settings;
    }

    /// Prend de la table de la session ce que l'indentation en lit.
    pub(crate) fn set_impact_materials(&mut self, table: &MaterialTable) {
        self.impacts.materials = table.impact_entries().to_vec();
        self.set_damage_materials(table);
    }

    /// Dit ce qu'un choc frappe quand il touche les colliders d'un corps, dans leur ordre de création. Faux si le corps
    /// est inconnu ou n'a pas ce nombre de colliders.
    pub fn set_impact_targets(
        &mut self,
        body: crate::body::BodyId,
        targets: &[ImpactTarget],
    ) -> bool {
        let Some(colliders) = self
            .inner
            .bodies
            .get(body.handle())
            .map(|body| body.colliders().to_vec())
        else {
            return false;
        };
        if colliders.len() != targets.len() {
            return false;
        }
        self.impacts
            .targets
            .extend(colliders.into_iter().zip(targets.iter().copied()));
        true
    }

    /// Dit qui mène une assembly, `0` : personne (`SET_IMPACT_AUTHOR`, ADR-235 D8). Faux si elle n'est pas de ce monde.
    pub fn set_impact_author(&mut self, assembly: Handle, entity: u32) -> bool {
        let key = handle_key(assembly);
        if !self.members.contains_key(&key) {
            return false;
        }
        let memory = self.impacts.settings.author_memory;
        let state = self.impacts.assemblies.entry(key).or_default();
        if state.driver != entity && state.driver != NO_AUTHOR && memory > 0.0 {
            state.past_driver = Remembered {
                entity: state.driver,
                left: memory,
            };
        }
        state.driver = entity;
        true
    }

    /// Met en attente un impact d'origine extérieure, résolu avec ceux du prochain tick. Il est jugé là (`E-8020`).
    pub fn queue_external_impact(&mut self, impact: ExternalImpact) {
        self.impacts.external.push(impact);
    }

    /// Dit qu'un creux existe déjà, en espace de part : au chargement d'un champ sauvé, une charge posée ne le refait pas
    /// (ADR-235 D4). Une valeur non finie ou nulle est ignorée.
    pub fn seed_dent(
        &mut self,
        assembly: Handle,
        target: &ImpactTarget,
        point: Vec3,
        radius: f32,
        depth: f32,
    ) {
        if self.members.contains_key(&handle_key(assembly))
            && point.is_finite()
            && radius.is_finite()
            && radius > 0.0
            && depth.is_finite()
            && depth > 0.0
        {
            self.impacts
                .assemblies
                .entry(handle_key(assembly))
                .or_default()
                .keep_dent(
                    (target.part, target.region, target.cell(point)),
                    Dent {
                        point,
                        radius,
                        depth,
                    },
                );
        }
    }

    /// Oublie les creux d'une part, ou de toute l'assembly : sa tôle vient d'être réparée, et une charge posée dessus l'enfonce de
    /// nouveau (ADR-235 D4). L'assembly et ce qui la touche se réveillent : endormie sur l'ancienne forme, une charge ne se
    /// résoudrait plus jamais contre la nouvelle.
    pub fn clear_dents(&mut self, assembly: Handle, part: Option<u16>) {
        if let Some(state) = self.impacts.assemblies.get_mut(&handle_key(assembly)) {
            state.forget_dents(part);
        }
        let boxes: Vec<_> = self
            .members
            .get(&handle_key(assembly))
            .into_iter()
            .flatten()
            .filter_map(|id| self.inner.bodies.get(id.handle()))
            .flat_map(|body| body.colliders())
            .filter_map(|collider| self.inner.colliders.get(*collider))
            .map(|collider| collider.compute_aabb())
            .collect();
        for aabb in boxes {
            self.wake_bodies_in(aabb.mins - REACH, aabb.maxs + REACH);
        }
    }

    /// Le nombre de creux que le solveur retient d'une assembly.
    #[must_use]
    pub fn dents(&self, assembly: Handle) -> usize {
        self.impacts
            .assemblies
            .get(&handle_key(assembly))
            .map_or(0, |state| state.held)
    }

    /// Les impacts résolus depuis la dernière lecture, dans l'ordre de R-670 de chaque tick, et leurs compteurs.
    pub fn take_impacts(&mut self) -> (Vec<ResolvedImpact>, ImpactCounters) {
        (
            core::mem::take(&mut self.impacts.waiting),
            core::mem::take(&mut self.impacts.counters),
        )
    }

    /// Oublie ce que le solveur gardait des colliders d'un corps retiré, et de son assembly si elle n'en a plus.
    pub(super) fn forget_impact_body(&mut self, colliders: &[ColliderHandle]) {
        for collider in colliders {
            self.impacts.targets.remove(collider);
        }
        let members = &self.members;
        self.impacts
            .assemblies
            .retain(|key, _| members.contains_key(key));
        self.forget_damage_assemblies();
    }

    fn impacts_run(&self) -> bool {
        self.impacts.settings.enabled && self.mode == SimMode::Server
    }

    /// Relève, après la résolution d'un sous-pas et avant tout garde-fou, le travail des impulsions de chaque contact
    /// d'une assembly (D1).
    pub(super) fn collect_contact_work(&mut self) {
        if !self.impacts_run() {
            return;
        }
        let mut touches = core::mem::take(&mut self.impacts.touches);
        for pair in self.inner.contact_pairs() {
            self.collect_pair(pair, &mut touches);
        }
        self.impacts.touches = touches;
    }

    fn collect_pair(&self, pair: &ContactPair, touches: &mut BTreeMap<TouchKey, Touch>) {
        let colliders = [pair.collider1, pair.collider2];
        let sides = colliders.map(|handle| {
            let collider = self.inner.colliders.get(handle)?;
            let body = collider.parent()?;
            Some((collider, body, self.inner.bodies.get(body)?))
        });
        let [Some(first), Some(second)] = sides else {
            return;
        };
        let struck = |body: RigidBodyHandle| {
            self.identity
                .get(&crate::body::BodyId::from_handle(body))
                .is_some_and(|identity| !identity.assembly.is_absent())
        };
        if !struck(first.1) && !struck(second.1) {
            return;
        }
        // Entre deux corps endormis, rien ne se résout : la paire garde l'impulsion de son dernier pas, et la relire referait le
        // même choc à chaque tick (T-1711).
        let solved = |body: &RigidBody| !body.is_fixed() && !body.is_sleeping();
        if !solved(first.2) && !solved(second.2) {
            return;
        }
        for manifold in pair.solver_manifolds() {
            self.collect_manifold(colliders, [first, second], manifold, touches);
        }
    }

    fn collect_manifold(
        &self,
        colliders: [ColliderHandle; 2],
        sides: [(&Collider, RigidBodyHandle, &RigidBody); 2],
        manifold: &ContactManifold,
        touches: &mut BTreeMap<TouchKey, Touch>,
    ) {
        let normal = manifold.data.normal;
        let motion = sides.map(|(_, handle, body)| {
            let after = PreStepMotion {
                linvel: body.linvel(),
                angvel: body.angvel(),
                center_of_mass: body.mass_properties().world_com,
            };
            (body, self.pre_step.get(&handle), after)
        });
        let mut points = [([Vec3::ZERO; 2], 0.0f32); MAX_POINTS];
        let mut count = 0;
        let (mut impulse, mut normal_work, mut shear_work) = (0.0f32, 0.0f64, 0.0f64);
        let (mut slip, mut speed) = (Vec3::ZERO, 0.0f32);
        for contact in solved_points(manifold) {
            let data = &contact.data;
            if data.impulse <= 0.0 {
                continue;
            }
            // Les bras de levier du solveur, d'où l'identité exacte de D1.
            let levers = [data.solver_dp1, data.solver_dp2];
            let place = |rank: usize| {
                let (body, before, after) = &motion[rank];
                let center = before.map_or(after.center_of_mass, |motion| motion.center_of_mass);
                (body.is_dynamic(), center + levers[rank])
            };
            let (first, second) = (place(0), place(1));
            let world = if first.0 { first.1 } else { second.1 };
            let velocities = |rank: usize| {
                let (body, before, after) = &motion[rank];
                if body.is_dynamic() {
                    let lever = levers[rank];
                    (
                        before.map_or(Vec3::ZERO, |m| m.linvel + m.angvel.cross(lever)),
                        after.linvel + after.angvel.cross(lever),
                    )
                } else {
                    // Mené ou fixe : aucune impulsion ne change sa vitesse.
                    let velocity = if body.is_fixed() {
                        Vec3::ZERO
                    } else {
                        after.velocity_at(world)
                    };
                    (velocity, velocity)
                }
            };
            let ((a0, a1), (b0, b1)) = (velocities(0), velocities(1));
            let (before, after) = (a0 - b0, a1 - b1);
            let mean = (before + after) * 0.5;
            normal_work += f64::from(data.impulse) * f64::from(mean.dot(normal));
            let friction = data.tangent_impulse.norm();
            if friction > 0.0 {
                let along = data.warmstart_tangent_world.normalize_or_zero();
                let direction = if along == Vec3::ZERO {
                    -(before - normal * before.dot(normal)).normalize_or_zero()
                } else {
                    along
                };
                shear_work -= f64::from(friction) * f64::from(mean.dot(direction));
                slip -= direction * friction;
            }
            speed = speed.max(before.length());
            impulse += data.impulse;
            let locals = [
                manifold.subshape_pos1().map_or(contact.local_p1, |pose| {
                    pose.transform_point(contact.local_p1)
                }),
                manifold.subshape_pos2().map_or(contact.local_p2, |pose| {
                    pose.transform_point(contact.local_p2)
                }),
            ];
            let at = core::array::from_fn(|rank| {
                sides[rank]
                    .0
                    .position_wrt_parent()
                    .map_or(locals[rank], |pose| pose.transform_point(locals[rank]))
            });
            if count < MAX_POINTS {
                points[count] = (at, data.impulse);
                count += 1;
            } else if let Some(weakest) = points
                .iter_mut()
                .min_by(|a, b| a.1.total_cmp(&b.1))
                .filter(|weakest| weakest.1 < data.impulse)
            {
                *weakest = (at, data.impulse);
            }
        }
        if count == 0 {
            return;
        }
        let key = (
            collider_key(colliders[0]),
            collider_key(colliders[1]),
            facing(normal),
        );
        let touch = touches.entry(key).or_insert(Touch {
            colliders,
            normal_work: 0.0,
            shear_work: 0.0,
            impulse: 0.0,
            strongest: 0.0,
            points,
            count,
            normal: [normal; 2],
            world_normal: normal,
            slip,
            speed: 0.0,
        });
        touch.normal_work += normal_work;
        touch.shear_work += shear_work;
        touch.impulse += impulse;
        touch.speed = touch.speed.max(speed);
        if impulse > touch.strongest {
            touch.strongest = impulse;
            touch.points = points;
            touch.count = count;
            touch.normal = sides.map(|(_, _, body)| body.position().rotation.conjugate() * normal);
            touch.world_normal = normal;
            touch.slip = slip;
        }
    }

    /// Relève les appuis des rayons d'un sous-pas (D5).
    pub(super) fn collect_supports(&mut self, supports: &mut Vec<Support>) {
        if !self.impacts_run() {
            supports.clear();
            return;
        }
        for support in supports.drain(..) {
            let (index, generation) = support.carrier.into_raw_parts();
            let carrier = (u64::from(generation) << 32) | u64::from(index);
            let touched = match support.touched {
                SupportGround::Collider(handle) => collider_key(handle),
                SupportGround::Body(handle) => {
                    let (index, generation) = handle.into_raw_parts();
                    (u64::from(generation) << 32) | u64::from(index)
                }
                SupportGround::World => u64::MAX,
            };
            let press = self
                .impacts
                .presses
                .entry((carrier, support.slot, touched))
                .or_insert(Press {
                    last: support,
                    load: 0.0,
                });
            press.load += support.load;
            press.last = support;
        }
    }

    /// L'étape 7 (R-660) : une fois par tick, après le dernier sous-pas.
    pub(super) fn resolve_impacts(&mut self, substeps: u32) {
        if substeps == 0 {
            return;
        }
        if !self.impacts_run() {
            self.impacts.external.clear();
            return;
        }
        let elapsed = self.config.fixed_dt() * substeps as f32;
        for state in self.impacts.assemblies.values_mut() {
            state.past_driver.age(elapsed);
            state.pusher.age(elapsed);
        }
        let mut raws = Vec::new();
        let mut pushes = BTreeSet::new();
        self.resolve_touches(elapsed, &mut raws, &mut pushes);
        self.resolve_presses(elapsed, substeps, &mut raws, &mut pushes);
        self.resolve_external(&mut raws);
        self.finish_impacts(raws);
        self.remember_pushes(&pushes);
    }

    fn side(&self, handle: ColliderHandle, at: Vec3) -> Option<Side> {
        let collider = self.inner.colliders.get(handle)?;
        let body = collider.parent()?;
        let assembly = self
            .identity
            .get(&crate::body::BodyId::from_handle(body))
            .map_or(Handle::ABSENT, |identity| identity.assembly);
        let entity = self.proxy_entity(handle);
        let material = self.material_at(handle, at).index;
        Some(Side {
            collider: handle,
            body,
            assembly,
            entity: entity.unwrap_or(0),
            material: if entity.is_some() {
                NO_MATERIAL
            } else {
                material
            },
            law: if entity.is_some() {
                ENTITY_IMPACT_MATERIAL
            } else {
                self.impacts.material(material)
            },
        })
    }

    fn target(&self, collider: ColliderHandle) -> ImpactTarget {
        self.impacts
            .targets
            .get(&collider)
            .copied()
            .unwrap_or_default()
    }

    /// Les assemblies que ce contact touche.
    fn struck_by(&self, touch: &Touch) -> impl Iterator<Item = u64> + '_ {
        touch.colliders.into_iter().filter_map(|handle| {
            let body = self.inner.colliders.get(handle)?.parent()?;
            let assembly = self
                .identity
                .get(&crate::body::BodyId::from_handle(body))?
                .assembly;
            (!assembly.is_absent()).then(|| handle_key(assembly))
        })
    }

    /// Le bilan du tick de chaque assembly, sur tous ses contacts (R-2299). Un contact seul ne dit pas ce qui se perd : un engin
    /// coincé entre deux faces reçoit de l'une ce que l'autre lui prend, à des forces immenses, et n'y laisse presque rien.
    fn balances(&self, touches: &BTreeMap<TouchKey, Touch>) -> BTreeMap<u64, Balance> {
        let mut balances: BTreeMap<u64, Balance> = BTreeMap::new();
        for touch in touches.values() {
            let taken: f64 = touch.taken().iter().sum();
            let given = (-touch.normal_work).max(0.0);
            if !(taken + given).is_finite() {
                continue;
            }
            for assembly in self.struck_by(touch) {
                let balance = balances.entry(assembly).or_default();
                balance.taken += taken;
                balance.given += given;
            }
        }
        balances
    }

    fn resolve_touches(
        &mut self,
        elapsed: f32,
        raws: &mut Vec<Raw>,
        pushes: &mut BTreeSet<(u64, u64)>,
    ) {
        let touches = core::mem::take(&mut self.impacts.touches);
        let balances = self.balances(&touches);
        let mut held = BTreeMap::new();
        for (key, touch) in touches {
            let force = touch.impulse / elapsed;
            let before = self
                .impacts
                .held
                .get(&key)
                .copied()
                .unwrap_or([0.0; PRESS_TICKS - 1]);
            let steady = before.iter().copied().fold(force, f32::min);
            let mut now = before;
            now.rotate_right(1);
            now[0] = force;
            held.insert(key, now);

            let lost = self
                .struck_by(&touch)
                .filter_map(|assembly| balances.get(&assembly))
                .map(Balance::lost)
                .fold(1.0, f64::min);
            let [normal_work, shear_work] = touch.taken().map(|work| work * lost);
            if !(normal_work + shear_work).is_finite() || !force.is_finite() {
                self.impacts.counters.rejected += 1;
                continue;
            }
            self.impacts.counters.energy_sum += normal_work + shear_work;
            // Le solveur laisse à une pile lourde et immobile quelques centimètres par seconde, qu'une grande impulsion changerait en
            // un choc par tick (T-1711). D'où deux bornes : sous la vitesse de repos d'un corps, un contact ne choque ni ne racle ;
            // et la part tenue de l'impulsion n'est pas un choc, la charge lente la compte (D4).
            let work = if force > 0.0 && touch.speed >= self.config.sleep_linear_threshold {
                [
                    normal_work as f32 * (1.0 - steady / force),
                    shear_work as f32,
                ]
            } else {
                [0.0; 2]
            };
            self.resolve_touch(&touch, work, steady, elapsed, raws, pushes);
        }
        self.impacts.held = held;
    }

    fn resolve_touch(
        &self,
        touch: &Touch,
        work: [f32; 2],
        steady: f32,
        elapsed: f32,
        raws: &mut Vec<Raw>,
        pushes: &mut BTreeSet<(u64, u64)>,
    ) {
        let Some(at) = self.to_world_frame(touch.colliders[0], touch.points[0].0[0]) else {
            return;
        };
        let (Some(first), Some(second)) = (
            self.side(touch.colliders[0], at),
            self.side(touch.colliders[1], at),
        ) else {
            return;
        };
        let bodies = [first.body, second.body].map(|body| self.inner.bodies.get(body));
        let mass = effective_mass_at(at, touch.world_normal, bodies[0], bodies[1]);
        // FM-30 : deux masses infinies ne s'échangent rien.
        if mass <= 0.0 {
            return;
        }
        let shares = indentation::shares(first.law.hardness, second.law.hardness);
        let round = touch
            .colliders
            .iter()
            .filter_map(|handle| self.inner.colliders.get(*handle).and_then(round_radius))
            .fold(None, |least: Option<f32>, radius| {
                Some(least.map_or(radius, |least| least.min(radius)))
            });
        for (rank, own, other, share, sign) in [
            (0, &first, &second, shares.0, 1.0f32),
            (1, &second, &first, shares.1, -1.0),
        ] {
            if own.assembly.is_absent() || own.entity != 0 {
                continue;
            }
            let Some(collider) = self.inner.colliders.get(own.collider) else {
                continue;
            };
            let target = self.target(own.collider);
            let kept = share * own.law.absorption;
            let print = footprint(touch, rank, target.cell_size());
            let normal = touch.normal[rank] * sign;
            let bounds = bounds_of(collider, &target, normal);
            let world = other.assembly.is_absent() && other.entity == 0;
            let fall = world && touch.world_normal.y.abs() > FALL_COSINE;
            let settings = &self.impacts.settings;
            let (nature, flags) = if print.sharp && round.is_none() {
                (Nature::Sharp(settings.sharp_factor), impact_flags::SHARP)
            } else if print.long || fall {
                (Nature::Blunt(settings.blunt_factor), impact_flags::BLUNT)
            } else {
                (Nature::Plain, 0)
            };
            let reference = round.unwrap_or(own.law.indenter_radius);
            let slice = print.area / print.count as f32;
            let radius = indentation::effective_radius(reference, slice, nature, &bounds);
            let template = ImpactDesc {
                effective_mass: mass,
                rel_speed: touch.speed,
                source: if fall {
                    ImpactOrigin::Fall as u8
                } else {
                    ImpactOrigin::Contact as u8
                },
                flags,
                indenter_radius: radius,
                ..self.blank(own, other)
            };
            let turn = self.rotation(own.body);
            let slip = turn.conjugate() * (touch.slip * sign);
            let mut struck = false;
            // Le frottement ne creuse que jusqu'à hauteur de ce qui appuie (R-2288).
            let pressing = (work[0] + work[1].min(work[0])) * kept;
            let landings = self
                .spread(touch, rank, [own, other], &target, pressing)
                .unwrap_or_else(|| {
                    print.samples[..print.count]
                        .iter()
                        .map(|(point, weight)| Landing {
                            collider: own.collider,
                            point: *point,
                            weight: *weight,
                            gain: 1.0,
                            slight: true,
                        })
                        .collect()
                });
            for landing in &landings {
                let energies = work.map(|energy| energy * kept * landing.weight);
                if energies[0] + energies[1] >= settings.min_energy {
                    raws.push(self.land(
                        own,
                        landing,
                        normal,
                        slip,
                        energies,
                        template,
                        other.entity,
                    ));
                    struck = true;
                }
            }
            for (point, weight) in &print.samples[..print.count] {
                let load = Load {
                    point: *point,
                    normal,
                    force: steady * weight,
                    footprint: slice,
                    radius,
                };
                if let Some(raw) =
                    self.crush(own, &target, &bounds, load, template, other.entity, elapsed)
                {
                    raws.push(raw);
                    struck = true;
                }
            }
            if struck && !other.assembly.is_absent() && other.assembly != own.assembly {
                pushes.insert((handle_key(own.assembly), handle_key(other.assembly)));
            }
        }
    }

    /// Un impact vierge d'un côté contre l'autre, son auteur désigné.
    fn blank(&self, own: &Side, other: &Side) -> ImpactDesc {
        ImpactDesc {
            assembly: own.assembly,
            other: other.assembly,
            part: 0,
            zone: NO_INDEX,
            region: NO_INDEX,
            _pad: 0,
            point_local: [0.0; 3],
            normal_local: [0.0; 3],
            tangent_local: [0.0; 3],
            energy: 0.0,
            normal_energy: 0.0,
            shear_energy: 0.0,
            deform_energy: 0.0,
            stress: 0.0,
            indenter_radius: 0.0,
            effective_mass: 0.0,
            contact_area: 0.0,
            rel_speed: 0.0,
            material_self: own.material,
            material_other: other.material,
            source: ImpactOrigin::Contact as u8,
            flags: 0,
            _pad2: 0,
            seq: 0,
            author: self.author_of(own.assembly, other),
        }
    }

    /// L'auteur d'un impact que `struck` subit contre `other` (D8).
    fn author_of(&self, struck: Handle, other: &Side) -> u32 {
        let none = AssemblyImpacts::default();
        let of = |assembly: Handle| {
            self.impacts
                .assemblies
                .get(&handle_key(assembly))
                .unwrap_or(&none)
        };
        let own = of(struck);
        let foe = if other.assembly.is_absent() || other.assembly == struck {
            &none
        } else {
            of(other.assembly)
        };
        [
            foe.driver,
            foe.pusher.entity,
            own.pusher.entity,
            own.driver,
            foe.past_driver.entity,
            own.past_driver.entity,
            other.entity,
        ]
        .into_iter()
        .find(|entity| *entity != NO_AUTHOR)
        .unwrap_or(NO_AUTHOR)
    }

    /// Retient qui a poussé qui, d'après l'état d'avant ce tick : l'ordre des paires n'y change rien.
    fn remember_pushes(&mut self, pushes: &BTreeSet<(u64, u64)>) {
        let memory = self.impacts.settings.author_memory;
        if memory <= 0.0 {
            return;
        }
        let learned: Vec<(u64, Remembered)> = pushes
            .iter()
            .filter_map(|(pushed, by)| {
                let by = self.impacts.assemblies.get(by)?;
                let culprit = if by.driver != NO_AUTHOR {
                    Remembered {
                        entity: by.driver,
                        left: memory,
                    }
                } else if by.pusher.entity != NO_AUTHOR {
                    by.pusher
                } else {
                    by.past_driver
                };
                let own = self
                    .impacts
                    .assemblies
                    .get(pushed)
                    .map_or(NO_AUTHOR, |own| own.driver);
                (culprit.entity != NO_AUTHOR && culprit.entity != own).then_some((*pushed, culprit))
            })
            .collect();
        for (pushed, culprit) in learned {
            let state = self.impacts.assemblies.entry(pushed).or_default();
            if culprit.left >= state.pusher.left {
                state.pusher = culprit;
            }
        }
    }

    fn rotation(&self, body: RigidBodyHandle) -> Quat {
        self.inner
            .bodies
            .get(body)
            .map_or(Quat::IDENTITY, |body| body.position().rotation)
    }

    /// Un point du repère du corps d'un collider, au repère de la physique.
    fn to_world_frame(&self, collider: ColliderHandle, point: Vec3) -> Option<Vec3> {
        let body = self.inner.colliders.get(collider)?.parent()?;
        Some(
            self.inner
                .bodies
                .get(body)?
                .position()
                .transform_point(point),
        )
    }

    /// Un échantillon de choc, sur la pièce qui le prend : celle du contact, ou une autre du même corps (R-2296).
    #[allow(clippy::too_many_arguments)]
    fn land(
        &self,
        own: &Side,
        landing: &Landing,
        normal: Vec3,
        slip: Vec3,
        energies: [f32; 2],
        template: ImpactDesc,
        other_entity: u32,
    ) -> Raw {
        let beside = (landing.collider != own.collider)
            .then(|| self.to_world_frame(landing.collider, landing.point))
            .flatten()
            .and_then(|at| self.side(landing.collider, at));
        let hit = beside.as_ref().unwrap_or(own);
        let target = self.target(hit.collider);
        let bounds = self.inner.colliders.get(hit.collider).map_or(
            Bounds {
                thickness: target.thickness(),
                smallest_half: f32::INFINITY,
                projected_area: f32::INFINITY,
            },
            |collider| bounds_of(collider, &target, normal),
        );
        let template = ImpactDesc {
            material_self: hit.material,
            ..template
        };
        Raw {
            gain: landing.gain,
            slight: landing.slight.then(|| target.least_dent()),
            ..self.raw(
                hit,
                &target,
                &bounds,
                landing.point,
                normal,
                slip,
                energies,
                template,
                other_entity,
            )
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn raw(
        &self,
        own: &Side,
        target: &ImpactTarget,
        bounds: &Bounds,
        point: Vec3,
        normal: Vec3,
        slip: Vec3,
        energies: [f32; 2],
        template: ImpactDesc,
        other_entity: u32,
    ) -> Raw {
        let local = target.to_part(point);
        let pose = self.inner.bodies.get(own.body).map(|body| *body.position());
        let continuous = template.flags & impact_flags::CONTINUOUS != 0;
        Raw {
            key: (
                handle_key(own.assembly),
                target.part,
                target.region,
                target.cell(local),
                continuous,
            ),
            desc: ImpactDesc {
                part: target.part,
                zone: target.zone,
                region: target.region,
                point_local: local.to_array(),
                normal_local: target.direction_to_part(normal).to_array(),
                tangent_local: if energies[1] > 0.0 {
                    target
                        .direction_to_part(slip)
                        .normalize_or_zero()
                        .to_array()
                } else {
                    [0.0; 3]
                },
                energy: energies[0] + energies[1],
                normal_energy: energies[0],
                shear_energy: energies[1],
                ..template
            },
            point: pose.map_or(point, |pose| pose.transform_point(point)),
            normal: pose.map_or(normal, |pose| pose.rotation * normal),
            other_entity,
            hardness: indentation::bounded_hardness(own.law.hardness),
            bounds: *bounds,
            thickness: target.thickness(),
            sunk: None,
            gain: 1.0,
            slight: None,
        }
    }

    /// Ce qu'une charge tenue enfonce encore ce tick, ou rien : l'équilibre est atteint (D4).
    #[allow(clippy::too_many_arguments)]
    fn crush(
        &self,
        own: &Side,
        target: &ImpactTarget,
        bounds: &Bounds,
        load: Load,
        template: ImpactDesc,
        other_entity: u32,
        elapsed: f32,
    ) -> Option<Raw> {
        let hardness = indentation::bounded_hardness(own.law.hardness);
        let goal = indentation::equilibrium_depth(
            load.force,
            hardness,
            load.footprint,
            load.radius,
            target.deepest(load.radius),
        );
        if goal <= 0.0 {
            return None;
        }
        let settings = &self.impacts.settings;
        // Sous ce pas, l'incrément vaudrait moins que l'énergie minimale : l'équilibre est atteint.
        let least = indentation::depth_for_energy(settings.min_energy, hardness, load.radius);
        let held = self
            .impacts
            .assemblies
            .get(&handle_key(own.assembly))
            .map_or(0.0, |state| {
                let point = target.to_part(load.point);
                state.dent_at((target.part, target.region, target.cell(point)), point)
            });
        let missing = goal - held;
        if missing <= 0.0 || missing < least {
            return None;
        }
        let step = missing.min((settings.crush_speed * elapsed).max(least));
        let energy = indentation::energy_for_depth(step, hardness, load.radius);
        let template = ImpactDesc {
            source: ImpactOrigin::Crush as u8,
            flags: template.flags | impact_flags::CONTINUOUS,
            rel_speed: 0.0,
            indenter_radius: load.radius,
            ..template
        };
        let raw = self.raw(
            own,
            target,
            bounds,
            load.point,
            load.normal,
            Vec3::ZERO,
            [energy, 0.0],
            template,
            other_entity,
        );
        Some(Raw {
            sunk: Some(held + step),
            ..raw
        })
    }

    /// Le collider d'un corps le plus proche d'un point, et le point de sa surface, au repère de la physique.
    fn nearest_collider(
        &self,
        body: RigidBodyHandle,
        point: Vec3,
    ) -> Option<(ColliderHandle, Vec3)> {
        self.inner
            .bodies
            .get(body)?
            .colliders()
            .iter()
            .filter_map(|handle| {
                let collider = self.inner.colliders.get(*handle)?;
                if collider.is_sensor() {
                    return None;
                }
                let surface = collider
                    .shape()
                    .project_point(collider.position(), point, false)
                    .point;
                Some((*handle, surface))
            })
            .min_by(|(_, a), (_, b)| {
                (*a - point)
                    .length_squared()
                    .total_cmp(&(*b - point).length_squared())
            })
    }

    fn resolve_presses(
        &mut self,
        elapsed: f32,
        substeps: u32,
        raws: &mut Vec<Raw>,
        pushes: &mut BTreeSet<(u64, u64)>,
    ) {
        for press in core::mem::take(&mut self.impacts.presses).into_values() {
            let support = press.last;
            let load = press.load / substeps as f32;
            if !load.is_finite() {
                self.impacts.counters.rejected += 1;
                continue;
            }
            let touched = match support.touched {
                SupportGround::Collider(handle) => Some(handle),
                SupportGround::Body(body) => {
                    self.nearest_collider(body, support.point).map(|(c, _)| c)
                }
                SupportGround::World => None,
            }
            .and_then(|handle| self.side(handle, support.point));
            let ground = touched.unwrap_or(Side {
                collider: ColliderHandle::invalid(),
                body: RigidBodyHandle::invalid(),
                assembly: Handle::ABSENT,
                entity: 0,
                material: NO_MATERIAL,
                law: ImpactMaterial::default(),
            });
            let engine = self
                .nearest_collider(support.carrier, support.point)
                .and_then(|(handle, at)| Some((self.side(handle, at)?, at)));
            let Some((engine, mount)) = engine else {
                continue;
            };
            let excess = load - RATED_LOADS * support.rest;
            // Ce qui est sous l'appui prend toute la force ; l'engin, ce qui passe sa charge admise.
            for (own, other, at, normal, force) in [
                (&ground, &engine, support.point, support.normal, load),
                (&engine, &ground, mount, -support.normal, excess),
            ] {
                if own.assembly.is_absent() || own.entity != 0 || force <= 0.0 {
                    continue;
                }
                let (Some(collider), Some(body)) = (
                    self.inner.colliders.get(own.collider),
                    self.inner.bodies.get(own.body),
                ) else {
                    continue;
                };
                let pose = body.position();
                let normal = pose.rotation.conjugate() * normal;
                let target = self.target(own.collider);
                let bounds = bounds_of(collider, &target, normal);
                let template = ImpactDesc {
                    effective_mass: effective_mass_at(
                        at,
                        support.normal,
                        self.inner.bodies.get(engine.body),
                        self.inner.bodies.get(ground.body),
                    ),
                    flags: impact_flags::BLUNT,
                    ..self.blank(own, other)
                };
                let load = Load {
                    point: pose.inverse_transform_point(at),
                    normal,
                    force,
                    footprint: 0.0,
                    radius: indentation::effective_radius(
                        support.radius,
                        0.0,
                        Nature::Plain,
                        &bounds,
                    ),
                };
                if let Some(raw) =
                    self.crush(own, &target, &bounds, load, template, other.entity, elapsed)
                {
                    raws.push(raw);
                    if !other.assembly.is_absent() {
                        pushes.insert((handle_key(own.assembly), handle_key(other.assembly)));
                    }
                }
            }
        }
    }

    fn resolve_external(&mut self, raws: &mut Vec<Raw>) {
        for impact in core::mem::take(&mut self.impacts.external) {
            match self.external(&impact) {
                Some(raw) => {
                    self.impacts.counters.energy_sum += f64::from(impact.energy);
                    if raw.desc.energy >= self.impacts.settings.min_energy {
                        raws.push(raw);
                    }
                }
                None => self.impacts.counters.rejected += 1,
            }
        }
    }

    /// Rapporte un impact extérieur à la part du collider le plus proche ; `None` s'il est malformé ou sans cible.
    fn external(&self, impact: &ExternalImpact) -> Option<Raw> {
        let origin = ImpactOrigin::from_u8(impact.origin)?;
        let world = DVec3::from_array(impact.point);
        let normal = Vec3::from_array(impact.normal).try_normalize()?;
        if !impact.energy.is_finite()
            || impact.energy < 0.0
            || !world.is_finite()
            || impact.flags & !impact_flags::ALL != 0
        {
            return None;
        }
        let point = self.origin.to_local(world);
        let (handle, surface) = self
            .members
            .get(&handle_key(impact.assembly))?
            .iter()
            .filter_map(|id| self.nearest_collider(id.handle(), point))
            .min_by(|(_, a), (_, b)| {
                (*a - point)
                    .length_squared()
                    .total_cmp(&(*b - point).length_squared())
            })?;
        let own = self.side(handle, surface)?;
        let body = self.inner.bodies.get(own.body)?;
        let pose = body.position();
        let normal = pose.rotation.conjugate() * normal;
        let target = self.target(handle);
        let bounds = bounds_of(self.inner.colliders.get(handle)?, &target, normal);
        let settings = &self.impacts.settings;
        let nature = if impact.flags & impact_flags::SHARP != 0 {
            Nature::Sharp(settings.sharp_factor)
        } else if impact.flags & impact_flags::BLUNT != 0 {
            Nature::Blunt(settings.blunt_factor)
        } else {
            Nature::Plain
        };
        let template = ImpactDesc {
            assembly: own.assembly,
            effective_mass: if impact.effective_mass.is_finite() {
                impact.effective_mass.max(0.0)
            } else {
                return None;
            },
            indenter_radius: indentation::effective_radius(
                own.law.indenter_radius,
                impact.contact_area,
                nature,
                &bounds,
            ),
            source: origin as u8,
            flags: impact.flags,
            author: impact.author,
            ..self.blank(
                &own,
                &Side {
                    assembly: Handle::ABSENT,
                    entity: 0,
                    material: NO_MATERIAL,
                    ..own
                },
            )
        };
        Some(self.raw(
            &own,
            &target,
            &bounds,
            pose.inverse_transform_point(surface),
            normal,
            Vec3::ZERO,
            [impact.energy * own.law.absorption, 0.0],
            template,
            0,
        ))
    }

    /// Trie, agrège, plafonne, borne, numérote, retient les creux (D7).
    fn finish_impacts(&mut self, mut raws: Vec<Raw>) {
        // Le tri est stable : à clé égale, l'ordre de collecte départage (R-670).
        raws.sort_by_key(|raw| raw.key);
        // Une charge qui enfonce encore tient ce qu'elle écrase éveillé (R-2287) : deux corps immobiles s'endorment en une
        // demi-seconde, et leur contact avec eux, à vingt centimètres d'un creux qui en demande cinquante.
        let pressed: BTreeSet<u64> = raws
            .iter()
            .filter(|raw| raw.sunk.is_some())
            .map(|raw| raw.key.0)
            .collect();
        for id in pressed
            .iter()
            .filter_map(|key| self.members.get(key))
            .flatten()
        {
            if let Some(body) = self.inner.bodies.get_mut(id.handle()) {
                body.wake_up(true);
            }
        }
        // Le creux d'une charge tenue se retient là où elle appuie, avant que l'agrégation ne déplace son point : sinon elle ne le
        // retrouverait pas au tick suivant et le referait.
        for raw in &raws {
            let point = Vec3::from_array(raw.desc.point_local);
            if let Some(depth) = raw.sunk.filter(|_| point.is_finite()) {
                let (assembly, part, region, cell, _) = raw.key;
                let own = self.impacts.assemblies.entry(assembly).or_default();
                own.keep_dent(
                    (part, region, cell),
                    Dent {
                        point,
                        radius: raw.desc.indenter_radius,
                        depth,
                    },
                );
            }
        }
        let counters = &mut self.impacts.counters;
        let mut merged: Vec<Raw> = Vec::with_capacity(raws.len());
        for raw in raws {
            match merged.last_mut().filter(|last| last.key == raw.key) {
                Some(last) => {
                    merge(last, &raw);
                    counters.aggregated += 1;
                }
                None => merged.push(raw),
            }
        }
        counters.aggregated += cap_impacts(&mut merged, self.impacts.settings.max_per_tick);
        for raw in merged {
            self.publish(raw);
        }
    }

    fn publish(&mut self, mut raw: Raw) {
        let state = &mut self.impacts;
        let desc = &mut raw.desc;
        if desc.energy > state.settings.max_energy {
            let kept = state.settings.max_energy / desc.energy;
            desc.energy = state.settings.max_energy;
            desc.normal_energy *= kept;
            desc.shear_energy *= kept;
            state.counters.clipped += 1;
        }
        let print =
            indentation::indent(desc.energy, raw.hardness, desc.indenter_radius, &raw.bounds);
        let sound = desc
            .point_local
            .iter()
            .chain(&desc.normal_local)
            .chain(&desc.tangent_local)
            .chain(&[desc.effective_mass, desc.rel_speed])
            .all(|value| value.is_finite());
        let Some(print) = print.filter(|_| sound && state.waiting.len() < MAX_WAITING) else {
            state.counters.rejected += 1;
            return;
        };
        // Une charge tenue porte sur tout son creux, pas sur le dernier pas : son aire et sa contrainte sont celles de l'ensemble.
        let reached = raw.sunk.map_or(0.0, |depth| {
            indentation::energy_for_depth(depth, raw.hardness, desc.indenter_radius)
        });
        desc.contact_area =
            indentation::indent(reached, raw.hardness, desc.indenter_radius, &raw.bounds)
                .map_or(print.area, |whole| whole.area.max(print.area));
        state.counters.deep_clamped += u32::from(print.clamped);
        state.counters.count += 1;
        let (assembly, part, region, cell, _) = raw.key;
        let own = state.assemblies.entry(assembly).or_default();
        own.seq = own.seq.wrapping_add(1).max(1);
        desc.seq = own.seq;
        if raw.sunk.is_none() {
            let point = Vec3::from_array(desc.point_local);
            let below = own.dent_at((part, region, cell), point);
            let mut added = 1.0;
            if let Some(least) = raw.slight.filter(|_| below > 0.0) {
                // L'énergie d'un creux croît avec le carré de sa profondeur : un petit choc au fond d'un creux plus profond que le sien
                // n'y ajoute presque rien (R-2298), et rien du tout sous ce que la tôle retient. Un choc fort fait sa propre forme.
                let alone =
                    indentation::depth_for_energy(desc.energy, raw.hardness, desc.indenter_radius);
                added =
                    ((below * below + alone * alone).sqrt() - below) / alone.max(f32::MIN_POSITIVE);
                if print.depth * added < least {
                    added = 0.0;
                }
            }
            raw.gain *= added * added;
            if added > 0.0 {
                own.keep_dent(
                    (part, region, cell),
                    Dent {
                        point,
                        radius: desc.indenter_radius,
                        depth: below + print.depth * added,
                    },
                );
            }
        }
        let resolved = ResolvedImpact {
            desc: *desc,
            point: self.origin.to_world(raw.point),
            normal: raw.normal,
            depth: print.depth,
            other_entity: raw.other_entity,
            thickness: raw.thickness,
            reached,
            gain: raw.gain,
        };
        state.waiting.push(resolved);
        state.fresh.push(resolved);
    }
}

/// Fond `raw` dans `into` : énergies sommées, point et directions pondérés, le reste au plus fort des deux.
fn merge(into: &mut Raw, raw: &Raw) {
    let (a, b) = (into.desc.energy, raw.desc.energy);
    let total = (a + b).max(f32::MIN_POSITIVE);
    into.gain = (into.gain * a + raw.gain * b) / total;
    into.slight = into
        .slight
        .zip(raw.slight)
        .map(|(one, other)| one.min(other));
    let mix = |x: [f32; 3], y: [f32; 3], p: f32, q: f32| {
        (Vec3::from_array(x) * p + Vec3::from_array(y) * q) / (p + q).max(f32::MIN_POSITIVE)
    };
    let unit = |mixed: Vec3, strong: [f32; 3]| {
        mixed
            .try_normalize()
            .unwrap_or(Vec3::from_array(strong))
            .to_array()
    };
    let strong = if b > a { raw.desc } else { into.desc };
    let shear = into.desc.shear_energy + raw.desc.shear_energy;
    let tangent = mix(
        into.desc.tangent_local,
        raw.desc.tangent_local,
        into.desc.shear_energy,
        raw.desc.shear_energy,
    );
    let desc = ImpactDesc {
        point_local: mix(into.desc.point_local, raw.desc.point_local, a, b).to_array(),
        normal_local: unit(
            mix(into.desc.normal_local, raw.desc.normal_local, a, b),
            strong.normal_local,
        ),
        tangent_local: if shear > 0.0 {
            unit(
                tangent,
                if into.desc.shear_energy >= raw.desc.shear_energy {
                    into.desc.tangent_local
                } else {
                    raw.desc.tangent_local
                },
            )
        } else {
            [0.0; 3]
        },
        energy: a + b,
        normal_energy: into.desc.normal_energy + raw.desc.normal_energy,
        shear_energy: shear,
        ..strong
    };
    let normal = ((into.normal * a + raw.normal * b) / total)
        .try_normalize()
        .unwrap_or(if b > a { raw.normal } else { into.normal });
    let point = (into.point * a + raw.point * b) / total;
    if b > a {
        into.other_entity = raw.other_entity;
        into.hardness = raw.hardness;
        into.bounds = raw.bounds;
    }
    into.desc = desc;
    into.normal = normal;
    into.point = point;
}

/// Ramène la liste triée à `limit` impacts : les moins énergiques rejoignent le plus fort de leur région, sinon de leur
/// assembly (R-671). Jamais moins d'un par assembly. Rend le nombre d'impacts fondus.
fn cap_impacts(raws: &mut Vec<Raw>, limit: usize) -> u32 {
    if raws.len() <= limit {
        return 0;
    }
    let mut order: Vec<usize> = (0..raws.len()).collect();
    order.sort_by(|a, b| {
        raws[*b]
            .desc
            .energy
            .total_cmp(&raws[*a].desc.energy)
            .then(a.cmp(b))
    });
    // Le premier vu de chaque région et de chaque assembly est le plus fort.
    let mut by_region = BTreeMap::new();
    let mut by_assembly = BTreeMap::new();
    let mut kept = vec![false; raws.len()];
    let mut heads = BTreeSet::new();
    for &index in &order {
        if heads.insert(raws[index].key.0) {
            kept[index] = true;
        }
    }
    let mut room = limit.saturating_sub(heads.len());
    for &index in &order {
        if !kept[index] && room > 0 {
            kept[index] = true;
            room -= 1;
        }
        if kept[index] {
            let (assembly, part, region, ..) = raws[index].key;
            by_region.entry((assembly, part, region)).or_insert(index);
            by_assembly.entry(assembly).or_insert(index);
        }
    }
    let mut folded = 0;
    for &index in &order {
        if kept[index] {
            continue;
        }
        let (assembly, part, region, ..) = raws[index].key;
        let into = by_region
            .get(&(assembly, part, region))
            .or_else(|| by_assembly.get(&assembly))
            .copied();
        if let Some(into) = into {
            let raw = raws[index];
            if raws[into].key.1 == part && raws[into].key.2 == region {
                merge(&mut raws[into], &raw);
            } else {
                // Une autre part : son énergie compte, ni son point ni sa normale n'y ont de sens.
                let desc = &mut raws[into].desc;
                desc.energy += raw.desc.energy;
                desc.normal_energy += raw.desc.energy;
            }
            folded += 1;
        }
    }
    let mut keep = kept.into_iter();
    raws.retain(|_| keep.next().unwrap_or(true));
    folded
}

#[cfg(test)]
mod tests;
