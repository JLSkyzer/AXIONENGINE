//! Qui se refait, dans quel ordre, et dans quel budget (R-1271, R-1273).

use crate::binding::Binding;
use crate::rest::RestAssembly;
use ax_deform::{DeformDefinition, DeformStore};
use ax_det::Step3;
use ax_model::dm::commands::RefitColliders;
use ax_model::dm::handle::Handle;
use ax_physics::{DegradationLevel, PreparedBody, RefitShape, SimDriver};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;

/// Un joueur voit une assembly à moins de tant de blocs : le serveur ne connaît pas son regard.
const VISIBLE_RADIUS: f64 = 64.0;

/// Un collider en attente depuis plus de ticks que cela passe devant tous les autres.
const PATIENCE: u64 = 40;

/// Refits par tick au plus dès `DEGRADED_3` (25.6).
const DEGRADED_BUDGET: usize = 2;

/// Les réglages du refit.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RefitLimits {
    /// `deformation.collider_refit_threshold`, en blocs.
    pub threshold: f32,
    /// `deformation.mass_update_threshold`, une fraction du volume.
    pub mass_threshold: f32,
    /// `budgets.max_collider_refits_per_tick`, en colliders ; `0`, sans plafond.
    pub per_tick: usize,
}

impl Default for RefitLimits {
    fn default() -> Self {
        Self {
            threshold: 0.04,
            mass_threshold: 0.05,
            per_tick: 8,
        }
    }
}

impl RefitLimits {
    /// Ce qu'il en reste à un palier de dégradation (25.6) : le seuil double au premier, deux refits par tick au troisième.
    #[must_use]
    pub fn degraded(self, level: DegradationLevel) -> Self {
        let mut out = self;
        if level.rank() >= DegradationLevel::Degraded1.rank() {
            out.threshold *= 2.0;
        }
        if level.rank() >= DegradationLevel::Degraded3.rank() {
            out.per_tick = match self.per_tick {
                0 => DEGRADED_BUDGET,
                some => some.min(DEGRADED_BUDGET),
            };
        }
        out
    }
}

/// Le bilan d'un pas.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct RefitReport {
    /// Colliders taillés à leur champ.
    pub applied: u32,
    /// Colliders rendus à leur forme de repos, leur champ étant redevenu nul.
    pub restored: u32,
    /// Refits abandonnés, la forme d'avant gardée (R-1271).
    pub failed: u32,
    /// Colliders qui attendent encore.
    pub pending: u32,
    /// Le plus grand retard d'un collider qui attend, en blocs.
    pub lag: f32,
}

/// Un collider suivi.
#[derive(Debug, Default)]
struct Tracked {
    binding: Option<Binding>,
    /// Les pas des nœuds au dernier refit ; vide pour un champ nul.
    then: Vec<Step3>,
    /// Sa forme n'est plus celle de repos.
    reshaped: bool,
    /// Sa forme date d'anciennes régions : elle se refait quoi qu'il en soit.
    stale: bool,
    /// On l'a demandé sans attendre le seuil.
    asked: bool,
    /// Le tick depuis lequel il attend.
    since: Option<u64>,
    lag: f32,
    /// L'énergie du champ au dernier refit.
    energy: f32,
}

/// Une assembly dont le champ a bougé au moins une fois.
#[derive(Debug)]
struct Live {
    definition: Arc<DeformDefinition>,
    bodies: Vec<Vec<Tracked>>,
    /// Les formes de l'instance ; vide tant qu'elle n'en a aucune.
    prepared: Vec<PreparedBody>,
    energy: f32,
}

#[derive(Debug)]
struct Attached {
    rest: Arc<RestAssembly>,
    live: Option<Box<Live>>,
    /// Son champ est tenu sans que la physique la connaisse forcément : ses formes se refont quand même (ADR-240 D2).
    held: bool,
    /// La physique avait ses corps au dernier pas : un corps neuf naît droit et reprend les formes déjà refaites.
    embodied: bool,
    /// Parts demandées avant que le champ existe, ou depuis le dernier regard.
    asked: Vec<u16>,
}

type Key = (u32, u32);

fn key(handle: Handle) -> Key {
    (handle.index, handle.generation)
}

/// Les colliders à refaire des assemblies d'une session.
#[derive(Debug, Default)]
pub struct RefitStore {
    limits: RefitLimits,
    assemblies: BTreeMap<Key, Attached>,
    /// Les assemblies à regarder au prochain pas, champ bougé ou non.
    fresh: BTreeSet<Key>,
    /// Les colliders qui attendent : assembly, corps, rang.
    waiting: BTreeSet<(Key, usize, usize)>,
    tick: u64,
    moved: Vec<Handle>,
    plastic: Vec<Vec<Step3>>,
    steps: Vec<Step3>,
}

impl RefitStore {
    /// Un magasin vide.
    #[must_use]
    pub fn new(limits: RefitLimits) -> Self {
        Self {
            limits,
            ..Self::default()
        }
    }

    /// Suit une assembly qu'on vient de créer. Elle ne coûte rien tant que son champ est nul.
    pub fn attach(&mut self, handle: Handle, rest: Arc<RestAssembly>) {
        self.detach(handle);
        self.assemblies.insert(
            key(handle),
            Attached {
                rest,
                live: None,
                held: false,
                embodied: true,
                asked: Vec::new(),
            },
        );
        self.fresh.insert(key(handle));
    }

    /// Suit une assembly dont le champ est tenu (ADR-240 D1), avec ou sans corps physique. Déjà suivie avec les mêmes formes de
    /// repos, elle garde les siennes jusqu'au prochain pas.
    pub fn hold(&mut self, handle: Handle, rest: Arc<RestAssembly>) {
        let known = self.assemblies.get(&key(handle));
        if !known.is_some_and(|a| Arc::ptr_eq(&a.rest, &rest)) {
            self.attach(handle, rest);
        }
        let attached = self.assemblies.get_mut(&key(handle));
        let attached = attached.expect("suivie à l'instant");
        attached.held = true;
        attached.embodied = false;
        self.fresh.insert(key(handle));
    }

    /// La physique vient de refaire les corps d'une assembly tenue : ils sont droits.
    pub fn reembody(&mut self, handle: Handle) {
        if let Some(attached) = self.assemblies.get_mut(&key(handle)) {
            attached.embodied = false;
        }
    }

    /// Oublie une assembly.
    pub fn detach(&mut self, handle: Handle) {
        let key = key(handle);
        if self.assemblies.remove(&key).is_some() {
            self.fresh.remove(&key);
            self.waiting.retain(|(of, ..)| *of != key);
        }
    }

    /// Demande le refit des colliders d'une part, ou de toutes ([`RefitColliders::ALL`]), sans attendre le seuil : une étape de
    /// dommage, une déchirure. Un collider que son champ n'a pas bougé reste tel quel. Faux pour une assembly inconnue.
    pub fn request(&mut self, handle: Handle, part: u16) -> bool {
        let key = key(handle);
        let Some(attached) = self.assemblies.get_mut(&key) else {
            return false;
        };
        if !attached.asked.contains(&part) {
            attached.asked.push(part);
        }
        self.fresh.insert(key);
        true
    }

    /// Les formes d'une assembly dont un collider au moins n'a plus la forme de sa definition ; `None` pour une intacte.
    #[must_use]
    pub fn shapes(&self, handle: Handle) -> Option<&[PreparedBody]> {
        let live = self.assemblies.get(&key(handle))?.live.as_ref()?;
        (!live.prepared.is_empty()).then_some(live.prepared.as_slice())
    }

    /// Les assemblies qui ont des formes à elles.
    #[must_use]
    pub fn deformed(&self) -> usize {
        self.assemblies
            .values()
            .filter(|a| a.live.as_ref().is_some_and(|l| !l.prepared.is_empty()))
            .count()
    }

    /// Les assemblies dont le champ a bougé depuis le pas précédent, telles que le dernier [`RefitStore::step`] les a prises : ce
    /// que `ce qui suit la tôle` regarde ensuite (CAP-124), le champ ne les rendant qu'une fois.
    #[must_use]
    pub fn moved(&self) -> &[Handle] {
        &self.moved
    }

    /// Vrai si le prochain pas peut avoir à faire ; un champ qui bouge en donne aussi.
    #[must_use]
    pub fn busy(&self) -> bool {
        !self.waiting.is_empty() || !self.fresh.is_empty()
    }

    /// L'étape 12 du pas (R-660) : regarde les assemblies dont le champ a bougé, puis refait les colliders les plus pressés
    /// dans le budget.
    pub fn step(&mut self, fields: &mut DeformStore, physics: &mut SimDriver) -> RefitReport {
        self.tick += 1;
        let limits = self.limits.degraded(physics.degradation_level());
        fields.take_moved(&mut self.moved);
        self.fresh.extend(self.moved.iter().map(|h| key(*h)));
        for (key, attached) in self.assemblies.iter_mut().filter(|(_, a)| a.held) {
            let embodied = physics.has_assembly(Handle::new(key.0, key.1));
            if embodied && !attached.embodied {
                if let Some(live) = attached.live.as_deref_mut() {
                    for tracked in live.bodies.iter_mut().flatten() {
                        tracked.stale |= tracked.reshaped;
                    }
                    self.fresh.insert(*key);
                }
            }
            attached.embodied = embodied;
        }
        while let Some(key) = self.fresh.pop_first() {
            self.look(key, fields, limits.threshold);
        }
        let mut report = RefitReport::default();
        if self.waiting.is_empty() {
            return report;
        }
        let order = self.order(physics);
        let budget = match limits.per_tick {
            0 => usize::MAX,
            some => some,
        };
        for place in order.into_iter().take(budget) {
            self.refit(place, fields, physics, limits, &mut report);
        }
        report.pending = u32::try_from(self.waiting.len()).unwrap_or(u32::MAX);
        report.lag = self
            .waiting
            .iter()
            .map(|(key, body, rank)| self.tracked(*key, *body, *rank).lag)
            .fold(0.0, f32::max);
        report
    }

    fn tracked(&self, key: Key, body: usize, rank: usize) -> &Tracked {
        let live = self.assemblies[&key].live.as_ref();
        &live.expect("un collider qui attend est suivi").bodies[body][rank]
    }

    /// Mesure le retard de chaque collider d'une assembly, et inscrit ceux qui doivent se refaire.
    fn look(&mut self, key: Key, fields: &DeformStore, threshold: f32) {
        let Some(attached) = self.assemblies.get_mut(&key) else {
            return;
        };
        let handle = Handle::new(key.0, key.1);
        let (energy, definition) = match (
            fields.read_plastic(handle, &mut self.plastic),
            fields.definition(handle),
        ) {
            (Some(energy), Some(definition)) => (energy, Some(definition)),
            _ => {
                self.plastic.clear();
                (0.0, None)
            }
        };
        if attached.live.is_none() && self.plastic.iter().all(Vec::is_empty) {
            // Intacte : rien à lier (INV-16). Ce qu'on a demandé n'a rien à refaire.
            attached.asked.clear();
            return;
        }
        let same = |live: &Live| definition.is_some_and(|d| Arc::ptr_eq(d, &live.definition));
        if !attached.live.as_deref().is_some_and(same) {
            let Some(definition) = definition.cloned().or_else(|| {
                // Oubliée par le magasin de champs : elle se redresse.
                attached.live.as_ref().map(|l| Arc::clone(&l.definition))
            }) else {
                return;
            };
            bind(attached, definition);
        }
        let live = attached.live.as_deref_mut().expect("liée à l'instant");
        live.energy = energy;
        for (body, colliders) in live.bodies.iter_mut().enumerate() {
            for (rank, tracked) in colliders.iter_mut().enumerate() {
                let place = (key, body, rank);
                let part = attached.rest.bodies()[body][rank].part.as_ref();
                tracked.asked |= part.is_some_and(|part| {
                    attached
                        .asked
                        .iter()
                        .any(|of| *of == part.index || *of == RefitColliders::ALL)
                });
                let mut straight = true;
                if let Some(binding) = &tracked.binding {
                    binding.read(&self.plastic, &mut self.steps);
                    straight = self.steps.iter().all(|step| *step == [0; 3]);
                    tracked.lag = binding.lag(&live.definition, &tracked.then, &self.steps);
                }
                let due = tracked.stale
                    || tracked.lag > threshold
                    || (tracked.asked && tracked.lag > 0.0)
                    || (straight && tracked.reshaped);
                if due {
                    tracked.since.get_or_insert(self.tick);
                    self.waiting.insert(place);
                } else {
                    tracked.asked = false;
                    tracked.since = None;
                    self.waiting.remove(&place);
                }
            }
        }
        attached.asked.clear();
    }

    /// Les colliders qui attendent, du plus pressé au moins : la patience épuisée, puis ce qu'un joueur voit, puis l'énergie
    /// reçue depuis le dernier refit, puis l'ancienneté.
    fn order(&self, physics: &SimDriver) -> Vec<(Key, usize, usize)> {
        let mut seen: Option<(Key, bool)> = None;
        let mut out: Vec<_> = self
            .waiting
            .iter()
            .map(|place| {
                let (key, body, rank) = *place;
                let visible = match seen {
                    Some((of, visible)) if of == key => visible,
                    _ => {
                        let handle = Handle::new(key.0, key.1);
                        let visible = physics.assembly_near_observer(handle, VISIBLE_RADIUS);
                        seen = Some((key, visible));
                        visible
                    }
                };
                let tracked = self.tracked(key, body, rank);
                let since = tracked.since.unwrap_or(self.tick);
                let patient = self.tick - since <= PATIENCE;
                // Entre deux qui n'en peuvent plus, le plus ancien : ni la vue ni l'énergie ne l'affament encore.
                let energy = if patient {
                    let live = self.assemblies[&key].live.as_ref();
                    let total = live.expect("un collider qui attend est suivi").energy;
                    (total - tracked.energy).max(0.0)
                } else {
                    0.0
                };
                ((patient, !visible && patient), energy, since, *place)
            })
            .collect();
        out.sort_by(|a, b| {
            a.0.cmp(&b.0)
                .then(b.1.total_cmp(&a.1))
                .then(a.2.cmp(&b.2))
                .then(a.3.cmp(&b.3))
        });
        out.into_iter().map(|(.., place)| place).collect()
    }

    fn refit(
        &mut self,
        place: (Key, usize, usize),
        fields: &DeformStore,
        physics: &mut SimDriver,
        limits: RefitLimits,
        report: &mut RefitReport,
    ) {
        let (key, body, rank) = place;
        self.waiting.remove(&place);
        let handle = Handle::new(key.0, key.1);
        if fields.read_plastic(handle, &mut self.plastic).is_none() {
            self.plastic.clear();
        }
        let attached = self.assemblies.get_mut(&key).expect("assembly suivie");
        let live = attached.live.as_deref_mut().expect("assembly liée");
        let tracked = &mut live.bodies[body][rank];
        tracked.since = None;
        tracked.asked = false;
        self.steps.clear();
        if let Some(binding) = &tracked.binding {
            binding.read(&self.plastic, &mut self.steps);
        }
        let straight = self.steps.iter().all(|step| *step == [0; 3]);
        let rest = &attached.rest.bodies()[body][rank].collider.shape;
        let shape = match &tracked.binding {
            Some(binding) if !straight => {
                binding.shape(&live.definition, &self.plastic, limits.threshold)
            }
            _ => RefitShape::rest(rest),
        };
        let shapes_only = attached.held && !physics.has_assembly(handle);
        let applied = shape.ok().filter(|shape| {
            shapes_only
                || physics.refit_collider(
                    handle,
                    body,
                    rank,
                    shape,
                    straight,
                    limits.mass_threshold,
                )
        });
        let Some(shape) = applied else {
            // R-1271 : la forme d'avant reste ; le prochain mouvement du champ réessaiera.
            tracked.stale = false;
            report.failed += 1;
            return;
        };
        tracked.stale = false;
        tracked.lag = 0.0;
        tracked.energy = live.energy;
        tracked.reshaped = !straight;
        tracked.then.clear();
        if straight {
            report.restored += 1;
        } else {
            report.applied += 1;
            tracked.then.extend_from_slice(&self.steps);
        }
        if live.bodies.iter().flatten().any(|t| t.reshaped) {
            if live.prepared.is_empty() {
                live.prepared = attached.rest.prepared().to_vec();
            }
            live.prepared[body].reshape(rank, &shape);
        } else {
            // Redevenue droite : elle partage de nouveau les formes de sa definition.
            live.prepared = Vec::new();
        }
    }

    /// Oublie tout.
    pub fn clear(&mut self) {
        *self = Self::new(self.limits);
    }
}

/// Lie les colliders d'une assembly à ses régions, ou les lie de nouveau : une forme taillée sur les anciennes est à refaire.
fn bind(attached: &mut Attached, definition: Arc<DeformDefinition>) {
    let old = attached.live.take();
    let bodies = attached
        .rest
        .bodies()
        .iter()
        .enumerate()
        .map(|(body, colliders)| {
            colliders
                .iter()
                .enumerate()
                .map(|(rank, rest)| {
                    let reshaped = old.as_ref().is_some_and(|l| l.bodies[body][rank].reshaped);
                    Tracked {
                        binding: Binding::new(rest, &definition),
                        reshaped,
                        stale: reshaped,
                        ..Tracked::default()
                    }
                })
                .collect()
        })
        .collect();
    attached.live = Some(Box::new(Live {
        definition,
        bodies,
        prepared: old.map_or_else(Vec::new, |l| l.prepared),
        energy: 0.0,
    }));
}
