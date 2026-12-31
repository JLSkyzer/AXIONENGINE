//! Ce qui est monté sur la tôle la suit (CAP-124, R-941, R-1053, R-1100, ADR-242).
//!
//! Le champ plastique déplace les points de la tôle ; ce qu'on y a monté — un socket, un siège, une vue, un capteur, une roue,
//! un propulseur, une surface portante — doit aller avec elle, sans règle propre à aucun d'eux. Pour chaque node qui suit, ce
//! module échantillonne le déplacement plastique de la tôle qui le porte, **comme un sommet** : le point de repos du node, ramené
//! au repère de la part, tombe dans la grille de la région la plus proche (un point hors de sa boîte prend le bord), et ses
//! huit nœuds donnent le déplacement. Le résultat est un décalage, dans le repère du corps du node.
//!
//! Trois choix, qu'ADR-242 motive :
//!
//! - **le plastique seul** : le rebond élastique d'un choc n'emporte pas un siège ; un node suit la tôle telle qu'elle est restée ;
//! - **la position seule** : la rotation d'une tôle voilée n'est pas rendue au node, qui garde la sienne (D1) ;
//! - **le décalage ne change rien tout seul** : à l'image par défaut, il se lit (Java) ; l'effet sur la conduite — roue,
//!   poussée, portance, traînée — ne s'applique que si la definition le déclare (`deformation.follow`).
//!
//! Les ruptures (`DeformStore::take_ruptures`, R-1282) sont lues ici une fois par pas et gardées, une par région : elles sont
//! la lecture que la PARTIE 15 attendait (ADR-245 D4).

use ax_deform::surface::{distance2, Anchorage};
use ax_deform::{DeformDefinition, DeformStore, Rupture, RuptureCause};
use ax_det::Step3;
use ax_math::{Quat, Vec3};
use ax_model::dm::follow::follow_flags;
use ax_model::dm::handle::Handle;
use ax_physics::{FollowShift, SimDriver};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;

/// Où le pas de ce qui suit pose ce que le décalage change à la conduite : le monde physique ([`SimDriver`]) ; un essai y met un
/// enregistreur et lit ce qui a été posé, sans véhicule à construire.
pub trait FollowSink {
    /// Pose `shift` au véhicule `handle` ; `None` s'il n'est pas un véhicule, vrai si quelque chose a changé.
    fn apply_vehicle_follow(&mut self, handle: Handle, shift: &FollowShift) -> Option<bool>;
}

impl FollowSink for SimDriver {
    fn apply_vehicle_follow(&mut self, handle: Handle, shift: &FollowShift) -> Option<bool> {
        Self::apply_vehicle_follow(self, handle, shift)
    }
}

/// Régions rompues qu'une assembly garde au plus : une par région, et une assembly en porte 64 au plus.
const MAX_RUPTURES: usize = 64;

/// Un node qui suit la tôle, tel que la definition compilée le décrit.
#[derive(Debug, Clone, PartialEq)]
pub struct FollowNode {
    /// Le rang du node dans l'asset ; Java en tire la pose.
    pub node: u32,
    /// Sa position de repos, dans le repère du corps qui le porte.
    pub rest: Vec3,
    /// L'origine de sa part, dans le repère de ce corps.
    pub part_translation: Vec3,
    /// L'orientation de sa part, dans ce repère.
    pub part_rotation: Quat,
    /// Les rangs des régions de sa part ; vide : rien ne le porte, il ne bouge pas.
    pub regions: Vec<u16>,
}

/// Ce que le décalage change à la conduite, au rang des nodes qui suivent.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct FollowEffects {
    /// Voir [`follow_flags`].
    pub flags: u16,
    /// Hausse de `Cd·A`, en fraction, par mètre de déplacement plastique moyen.
    pub drag_gain: f32,
    /// Hausse de `Cd·A` au plus, en fraction.
    pub drag_max: f32,
    /// Le node qui porte chaque roue, au rang de la roue.
    pub wheels: Vec<Option<usize>>,
    /// Le node qui porte chaque propulseur.
    pub thrusters: Vec<Option<usize>>,
    /// Le node qui porte chaque surface portante.
    pub surfaces: Vec<Option<usize>>,
}

/// Ce que toutes les assemblies d'une definition partagent de ce qui suit la tôle.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct FollowRest {
    /// Les nodes qui suivent, dans l'ordre de la section `FOLLOW`.
    pub nodes: Vec<FollowNode>,
    /// Ce que leur décalage change à la conduite.
    pub effects: FollowEffects,
}

/// Les réglages de ce qui suit : `vehicle.max_suspension_misalignment`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FollowLimits {
    /// Le désalignement qu'une roue tolère avant d'être grippée, en mètres (R-1053).
    pub max_misalignment: f32,
}

impl Default for FollowLimits {
    fn default() -> Self {
        Self {
            max_misalignment: 0.15,
        }
    }
}

/// Une région que sa tôle a perdue : ce que la PARTIE 15 lit pour rompre une liaison ou user une part (R-1282, R-1283).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RuptureNote {
    /// La région.
    pub region: u16,
    /// Sa part.
    pub part: u16,
    /// Pourquoi elle a cédé en dernier.
    pub cause: RuptureCause,
    /// Ses cellules déchirées, au dernier signal.
    pub torn: u32,
    /// L'énergie au-delà de la rupture, en joules, depuis la première.
    pub energy: f32,
}

/// Ce qu'une assembly publie de ce qui suit : Java le relit quand `version` change.
#[derive(Debug, Clone, PartialEq)]
pub struct FollowReading<'a> {
    /// Change dès que l'un des décalages, une roue grippée, la traînée ou une rupture change ; 0 : rien n'a jamais bougé.
    pub version: u32,
    /// Les nodes qui suivent, dans l'ordre de la section `FOLLOW`.
    pub nodes: &'a [FollowNode],
    /// Le décalage de chaque node qui suit, dans le repère de son corps, en mètres.
    pub offsets: &'a [Vec3],
    /// Les régions rompues.
    pub ruptures: &'a [RuptureNote],
    /// Le facteur de `Cd·A`, au moins 1.
    pub drag_scale: f32,
}

#[derive(Debug)]
struct Tracked {
    rest: Arc<FollowRest>,
    offsets: Vec<Vec3>,
    jammed: Vec<bool>,
    ruptures: Vec<RuptureNote>,
    /// Les ruptures de la version publiée : une rupture de plus ou de moins change la version.
    published: Vec<RuptureNote>,
    drag_scale: f32,
    version: u32,
    /// Le monde physique ne tient pas ce qui est publié : ses corps sont neufs, ou il garde le décalage d'avant.
    stale: bool,
}

type Key = (u32, u32);

fn key(handle: Handle) -> Key {
    (handle.index, handle.generation)
}

/// Les assemblies dont des nodes suivent la tôle.
#[derive(Debug, Default)]
pub struct FollowStore {
    limits: FollowLimits,
    assemblies: BTreeMap<Key, Tracked>,
    /// Le dernier numéro de version donné, toutes assemblies : aucun ne sert deux fois.
    versions: u32,
    /// À regarder au prochain pas, champ bougé ou non : une assembly qu'on vient d'attacher.
    fresh: BTreeSet<Key>,
    plastic: Vec<Vec<Step3>>,
    taken: Vec<Rupture>,
}

/// Le bilan d'un pas.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct FollowReport {
    /// Assemblies dont quelque chose a changé.
    pub changed: u32,
    /// Ruptures lues.
    pub ruptures: u32,
    /// Roues grippées, toutes assemblies.
    pub jammed: u32,
}

/// La région d'une part la plus proche d'un point, la première à égalité : celle qu'un sommet suivrait.
fn nearest(definition: &DeformDefinition, among: &[u16], point: [f32; 3]) -> u16 {
    let mut best = (f32::INFINITY, among[0]);
    for rank in among {
        let far = distance2(definition.regions()[usize::from(*rank)].lattice(), point);
        if far < best.0 {
            best = (far, *rank);
            if far == 0.0 {
                break;
            }
        }
    }
    best.1
}

/// Le décalage plastique d'un node, dans le repère de son corps : ce que son point de repos devient sous le champ, moins
/// lui-même. `plastic` est le champ de chaque région, au rang de la région.
#[must_use]
pub fn sample(node: &FollowNode, definition: &DeformDefinition, plastic: &[Vec<Step3>]) -> Vec3 {
    let regions: Vec<u16> = node
        .regions
        .iter()
        .copied()
        .filter(|rank| usize::from(*rank) < definition.regions().len())
        .collect();
    if regions.is_empty() {
        return Vec3::ZERO;
    }
    let point = node.part_rotation.inverse() * (node.rest - node.part_translation);
    let rank = nearest(definition, &regions, point.to_array());
    let region = &definition.regions()[usize::from(rank)];
    let steps = plastic
        .get(usize::from(rank))
        .map_or(&[][..], Vec::as_slice);
    let moved = Anchorage::find(region.lattice(), point.to_array()).plastic(region, steps);
    node.part_rotation * Vec3::from_array(moved)
}

/// Le déplacement plastique moyen d'une région, en mètres ; nul pour une région dont aucun nœud n'a bougé.
fn mean_displacement(region: &ax_deform::RegionDef, steps: &[Step3]) -> f32 {
    if steps.is_empty() {
        return 0.0;
    }
    let total: f32 = (0..steps.len())
        .map(|node| {
            let d = ax_deform::surface::plastic_displacement(region, steps, node);
            (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt()
        })
        .sum();
    total / steps.len() as f32
}

impl FollowStore {
    /// Un magasin vide.
    #[must_use]
    pub fn new(limits: FollowLimits) -> Self {
        Self {
            limits,
            ..Self::default()
        }
    }

    /// Suit une assembly qu'on vient de créer. Elle ne coûte rien tant que son champ est nul.
    pub fn attach(&mut self, handle: Handle, rest: Arc<FollowRest>) {
        let nodes = rest.nodes.len();
        let wheels = rest.effects.wheels.len();
        let before = self.assemblies.remove(&key(handle));
        self.assemblies.insert(
            key(handle),
            Tracked {
                rest,
                offsets: vec![Vec3::ZERO; nodes],
                jammed: vec![false; wheels],
                ruptures: Vec::new(),
                published: Vec::new(),
                drag_scale: 1.0,
                version: 0,
                stale: before.is_some_and(|tracked| tracked.version != 0),
            },
        );
        self.fresh.insert(key(handle));
    }

    /// La physique vient de refaire les corps d'une assembly dont le champ est tenu (ADR-240 D1) : ils sont neufs, et ce que la
    /// tôle change à la conduite s'y repose au prochain pas.
    pub fn reembody(&mut self, handle: Handle) {
        if let Some(tracked) = self.assemblies.get_mut(&key(handle)) {
            tracked.stale = true;
            self.fresh.insert(key(handle));
        }
    }

    /// Oublie une assembly.
    pub fn detach(&mut self, handle: Handle) {
        let key = key(handle);
        self.assemblies.remove(&key);
        self.fresh.remove(&key);
    }

    /// Ce que l'assembly publie ; `None` si rien n'y suit la tôle.
    #[must_use]
    pub fn reading(&self, handle: Handle) -> Option<FollowReading<'_>> {
        let tracked = self.assemblies.get(&key(handle))?;
        Some(FollowReading {
            version: tracked.version,
            nodes: &tracked.rest.nodes,
            offsets: &tracked.offsets,
            ruptures: &tracked.ruptures,
            drag_scale: tracked.drag_scale,
        })
    }

    /// Les roues grippées d'une assembly, au rang des roues.
    #[must_use]
    pub fn jammed(&self, handle: Handle) -> &[bool] {
        self.assemblies
            .get(&key(handle))
            .map_or(&[][..], |tracked| tracked.jammed.as_slice())
    }

    /// Les assemblies suivies.
    #[must_use]
    pub fn len(&self) -> usize {
        self.assemblies.len()
    }

    /// Aucune assembly n'est suivie.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.assemblies.is_empty()
    }

    /// Vrai si le prochain pas peut avoir à faire.
    #[must_use]
    pub fn busy(&self) -> bool {
        !self.fresh.is_empty()
    }

    /// Le pas qui suit l'étape 12 du refit (R-660) : lit les ruptures que le champ a signalées, regarde les assemblies dont le
    /// champ a bougé (`moved`, ce que le refit vient de prendre), et pose ce que leur décalage change à la conduite.
    pub fn step(
        &mut self,
        fields: &mut DeformStore,
        moved: &[Handle],
        physics: &mut impl FollowSink,
    ) -> FollowReport {
        let mut report = FollowReport::default();
        let mut dirty: BTreeSet<Key> = std::mem::take(&mut self.fresh);
        dirty.extend(moved.iter().map(|handle| key(*handle)));

        self.taken.clear();
        fields.take_ruptures(&mut self.taken);
        for rupture in &self.taken {
            report.ruptures += 1;
            let at = key(rupture.assembly);
            let Some(tracked) = self.assemblies.get_mut(&at) else {
                continue;
            };
            dirty.insert(at);
            let note = RuptureNote {
                region: rupture.region,
                part: rupture.part,
                cause: rupture.cause,
                torn: rupture.torn,
                energy: rupture.energy,
            };
            match tracked
                .ruptures
                .binary_search_by_key(&note.region, |n| n.region)
            {
                Ok(at) => {
                    let known = &mut tracked.ruptures[at];
                    known.energy += note.energy;
                    known.torn = note.torn;
                    known.cause = note.cause;
                }
                Err(at) if tracked.ruptures.len() < MAX_RUPTURES => {
                    tracked.ruptures.insert(at, note);
                }
                Err(_) => {}
            }
        }

        for at in dirty {
            if self.look(at, fields, physics) {
                report.changed += 1;
            }
        }
        report.jammed = self
            .assemblies
            .values()
            .map(|tracked| tracked.jammed.iter().filter(|jam| **jam).count() as u32)
            .sum();
        report
    }

    /// Recalcule les décalages d'une assembly ; vrai si quelque chose a changé.
    fn look(&mut self, at: Key, fields: &DeformStore, physics: &mut impl FollowSink) -> bool {
        let Some(tracked) = self.assemblies.get_mut(&at) else {
            return false;
        };
        let handle = Handle::new(at.0, at.1);
        let definition = fields.definition(handle).cloned();
        let read = fields.read_plastic(handle, &mut self.plastic);
        if read.is_none() || definition.is_none() {
            self.plastic.clear();
        }
        let rest = Arc::clone(&tracked.rest);

        let offsets: Vec<Vec3> = match &definition {
            Some(definition) if read.is_some() => rest
                .nodes
                .iter()
                .map(|node| sample(node, definition, &self.plastic))
                .collect(),
            _ => vec![Vec3::ZERO; rest.nodes.len()],
        };

        // Le champ dit quelles régions sont rompues : une note dont la région s'est réparée s'efface, et une région rompue sans
        // signal — relue d'une sauvegarde, reçue d'un serveur — a la sienne.
        let broken = fields.ruptured(handle);
        let place = |region: u16| broken.binary_search_by_key(&region, |(rank, _)| *rank);
        tracked.ruptures.retain(|note| place(note.region).is_ok());
        if let Some(definition) = &definition {
            for (region, torn) in &broken {
                let known = tracked
                    .ruptures
                    .binary_search_by_key(region, |note| note.region);
                if let (Err(at), true) = (known, tracked.ruptures.len() < MAX_RUPTURES) {
                    tracked.ruptures.insert(
                        at,
                        RuptureNote {
                            region: *region,
                            part: definition.regions()[usize::from(*region)].part(),
                            cause: if *torn > 0 {
                                RuptureCause::Torn
                            } else {
                                RuptureCause::Overload
                            },
                            torn: *torn,
                            energy: 0.0,
                        },
                    );
                }
            }
        }

        let effects = &rest.effects;
        let jammed: Vec<bool> = effects
            .wheels
            .iter()
            .map(|node| {
                effects.flags & follow_flags::WHEELS != 0
                    && node.is_some_and(|rank| {
                        let hurt = offsets[rank].length() > self.limits.max_misalignment;
                        let broken = tracked
                            .ruptures
                            .iter()
                            .any(|note| rest.nodes[rank].regions.contains(&note.region));
                        hurt || broken
                    })
            })
            .collect();

        let drag_scale = match &definition {
            Some(definition) if effects.flags & follow_flags::DRAG != 0 && read.is_some() => {
                let sum: f32 = definition
                    .regions()
                    .iter()
                    .zip(&self.plastic)
                    .map(|(region, steps)| mean_displacement(region, steps))
                    .sum();
                1.0 + (effects.drag_gain * sum).clamp(0.0, effects.drag_max)
            }
            _ => 1.0,
        };

        let changed = offsets != tracked.offsets
            || jammed != tracked.jammed
            || drag_scale != tracked.drag_scale
            || tracked.ruptures != tracked.published;
        if !changed && !tracked.stale {
            return false;
        }
        tracked.stale = false;
        if changed {
            tracked.offsets = offsets;
            tracked.jammed = jammed;
            tracked.drag_scale = drag_scale;
            self.versions = self.versions.wrapping_add(1).max(1);
            tracked.version = self.versions;
            tracked.published = tracked.ruptures.clone();
        }

        if effects.flags
            & (follow_flags::WHEELS
                | follow_flags::THRUSTERS
                | follow_flags::SURFACES
                | follow_flags::DRAG)
            != 0
        {
            let pick = |nodes: &[Option<usize>], on: bool| -> Vec<Vec3> {
                nodes
                    .iter()
                    .map(|node| match node {
                        Some(rank) if on => tracked.offsets[*rank],
                        _ => Vec3::ZERO,
                    })
                    .collect()
            };
            let shift = FollowShift {
                wheels: pick(&effects.wheels, effects.flags & follow_flags::WHEELS != 0),
                jammed: tracked.jammed.clone(),
                thrusters: pick(
                    &effects.thrusters,
                    effects.flags & follow_flags::THRUSTERS != 0,
                ),
                surfaces: pick(
                    &effects.surfaces,
                    effects.flags & follow_flags::SURFACES != 0,
                ),
                drag_scale: tracked.drag_scale,
            };
            physics.apply_vehicle_follow(handle, &shift);
        }
        changed
    }

    /// Oublie tout.
    pub fn clear(&mut self) {
        *self = Self::new(self.limits);
    }
}
