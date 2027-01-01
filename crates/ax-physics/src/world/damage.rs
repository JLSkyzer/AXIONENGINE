//! C-35, la chaîne de dommage d'un monde (13.3 à 13.6, R-1130 à R-1190, ADR-236) : ce que chaque impact de C-41 abîme.
//!
//! ```text
//! tick, étape 7 : resolve_impacts  ->  fresh (les impacts du tick, dans l'ordre de seq)
//! tick, étape 8 : resolve_damage   ->  file par assembly -> budget -> répartition -> santé -> propagation -> étapes
//!                                      take_damage()          : rapports de parts (SIM_OUT 26)
//!                                      take_deform_impacts()  : impacts arrondis, pour C-42
//! ```
//!
//! La file d'une assembly est **FIFO** : le rang `seq` que C-41 a donné reste croissant, ce que le réseau et le champ
//! attendent (ADR-232 D3). Un impact n'est jamais perdu : il attend le tick suivant, ou se fond dans le plus fort de sa
//! file quand elle est pleine, et les deux se comptent.

use super::{PhysicsWorld, ResolvedImpact};
use crate::damage::{
    attenuation, distribute, fibonacci_directions, projected_area, sample_count, stage_for,
    zone_chain, DamageMaterial, DamageSettings, Share, Split,
};
use crate::materials::MaterialTable;
use crate::scheduler::SimMode;
use crate::sim::handle_key;
use ax_det::impact::{QuantizedImpact, MAX_DEFORM_ENERGY};
use ax_math::{DVec3, Vec3};
use ax_model::dm::damage::{
    part_stage, DamageCounters, DamageZoneDesc, PartDamageDesc, PartDamageReport, QueueExplosion,
};
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{impact_flags, ExternalImpact, ImpactOrigin, NO_AUTHOR, NO_INDEX};
use ax_model::dm::scene::NONE_U16;
use std::collections::{BTreeMap, VecDeque};
use std::time::Instant;

/// Une part d'une definition, vue par C-35.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PartProfile {
    /// Sa santé, sa propagation, ses seuils.
    pub desc: PartDamageDesc,
    /// La part où son dommage se propage, [`NONE_U16`] pour une racine.
    pub parent: u16,
    /// Son matériau, [`NONE_U16`] sans : celui d'un impact en tient lieu.
    pub material: u16,
}

/// Ce qu'une definition déclare du dommage de ses parts.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct DamageProfile {
    /// Les zones, dans l'ordre de la definition.
    pub zones: Vec<DamageZoneDesc>,
    /// Une entrée par part, dans l'ordre des parts de la definition.
    pub parts: Vec<PartProfile>,
}

impl DamageProfile {
    /// Coupe ce qui ne tiendrait pas : un parent hors table ou qui est la part elle-même, une chaîne qui reboucle.
    fn sanitized(mut self) -> Self {
        let count = self.parts.len();
        for index in 0..count {
            let parent = self.parts[index].parent;
            if usize::from(parent) >= count || usize::from(parent) == index {
                self.parts[index].parent = NONE_U16;
            }
        }
        for index in 0..count {
            let mut at = index;
            for _ in 0..=count {
                let parent = self.parts[at].parent;
                if parent == NONE_U16 {
                    break;
                }
                at = usize::from(parent);
                if at == index {
                    self.parts[index].parent = NONE_U16;
                    break;
                }
            }
        }
        self
    }
}

/// Un impact que C-35 a réparti, rendu à C-42 sous la forme où le réseau le portera (ADR-236 D5).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DeformImpact {
    /// L'assembly.
    pub assembly: Handle,
    /// La part touchée.
    pub part: u16,
    /// L'impact, arrondi une fois : ce qui s'applique est ce qui s'enverra.
    pub impact: QuantizedImpact,
}

/// L'état de dommage d'une assembly.
#[derive(Debug)]
pub(super) struct AssemblyDamage {
    handle: Handle,
    zones: Vec<DamageZoneDesc>,
    parts: Vec<PartProfile>,
    health: Vec<f32>,
    stage: Vec<u8>,
    structure: Vec<f64>,
    surface: Vec<f64>,
    queue: VecDeque<ResolvedImpact>,
}

impl AssemblyDamage {
    fn new(handle: Handle) -> Self {
        Self {
            handle,
            zones: Vec::new(),
            parts: Vec::new(),
            health: Vec::new(),
            stage: Vec::new(),
            structure: Vec::new(),
            surface: Vec::new(),
            queue: VecDeque::new(),
        }
    }

    pub(super) fn queue_len(&self) -> usize {
        self.queue.len()
    }

    fn fraction(&self, part: usize) -> f32 {
        let max = self.parts[part].desc.max_health;
        if max > 0.0 {
            (self.health[part] / max).clamp(0.0, 1.0)
        } else {
            1.0
        }
    }
}

/// L'état de dommage d'une part tel qu'une sauvegarde le garde (ADR-241 D4) : exact, sans passer par la fraction.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PartDamageState {
    /// Points de santé restants, entre `0` et le maximum de la part.
    pub health: f32,
    /// Étape de dommage (`part_stage`).
    pub stage: u8,
    /// Énergie de structure reçue depuis la dernière pleine santé, en joules.
    pub structure: f64,
    /// Énergie de surface reçue depuis la dernière pleine santé, en joules.
    pub surface: f64,
}

/// Ce que le tick a fait à une part : de quoi bâtir son rapport.
#[derive(Debug, Clone, Copy)]
struct Touched {
    from: u8,
    energy: f32,
    seq: u32,
    author: u32,
    source: u8,
    flags: u8,
}

/// L'état de C-35 dans un monde.
#[derive(Debug, Default)]
pub(super) struct DamageState {
    settings: DamageSettings,
    pub(super) laws: Vec<DamageMaterial>,
    pub(super) assemblies: BTreeMap<u64, AssemblyDamage>,
    /// La dernière assembly servie en entier : la rotation reprend après elle (13.6).
    cursor: u64,
    pub(super) queued: usize,
    reports: Vec<PartDamageReport>,
    deform: Vec<DeformImpact>,
    /// Un consommateur (C-42) retient-il les impacts arrondis ? Sans lui, ils se comptent et ne s'amassent pas.
    keep_deform: bool,
    counters: DamageCounters,
    /// Bosses, santé et arrachement de la dimension (ADR-243 D4) ; `[1, 1, 1]` sans réglage.
    scales: Option<[f32; 3]>,
    /// Le jugement des écouteurs pour ce tick, par assembly (ADR-243 D3) ; vidé à la fin de l'étape 8.
    gates: BTreeMap<u64, f32>,
}

impl DamageState {
    pub(super) fn law(&self, material: u16) -> DamageMaterial {
        self.laws
            .get(usize::from(material))
            .copied()
            .unwrap_or_default()
    }
}

/// Fond `impact` dans `into` : énergies sommées, le reste au plus fort — le rang `seq` de `into` reste celui de la file.
fn merge(into: &mut ResolvedImpact, impact: &ResolvedImpact) {
    let total = (into.desc.energy + impact.desc.energy).max(f32::MIN_POSITIVE);
    into.gain = (into.gain * into.desc.energy + impact.gain * impact.desc.energy) / total;
    let (a, b) = (&mut into.desc, &impact.desc);
    a.energy += b.energy;
    a.normal_energy += b.normal_energy;
    a.shear_energy += b.shear_energy;
    a.contact_area = a.contact_area.max(b.contact_area);
    into.depth = into.depth.max(impact.depth);
    into.reached = into.reached.max(impact.reached);
}

impl PhysicsWorld {
    /// Règle la chaîne de dommage.
    pub fn set_damage_settings(&mut self, settings: DamageSettings) {
        self.damage.settings = settings;
    }

    /// Règle les trois multiplicateurs de dégâts de la dimension (ADR-243 D4) : bosses, santé des parts, arrachement.
    pub fn set_damage_scales(&mut self, scales: [f32; 3]) {
        self.damage.scales = (scales != [1.0, 1.0, 1.0]).then_some(scales);
    }

    /// Les trois multiplicateurs de dégâts de la dimension (ADR-243 D4) : bosses, santé des parts, arrachement ; `[1, 1, 1]`
    /// sans réglage.
    #[must_use]
    pub fn damage_scales(&self) -> [f32; 3] {
        self.damage.scales.unwrap_or([1.0; 3])
    }

    /// Pose le jugement d'un écouteur sur une assembly pour le tick qui vient (ADR-243 D3) : l'énergie de ses impacts
    /// répartis à ce tick est multipliée par `factor`. Faux si elle n'est pas de ce monde.
    pub fn set_damage_gate(&mut self, assembly: Handle, factor: f32) -> bool {
        let key = handle_key(assembly);
        if !self.members.contains_key(&key) {
            return false;
        }
        if factor >= 1.0 {
            self.damage.gates.remove(&key);
        } else {
            self.damage.gates.insert(key, factor);
        }
        true
    }

    /// Prend de la table de la session ce que C-35 en lit.
    pub(crate) fn set_damage_materials(&mut self, table: &MaterialTable) {
        self.damage.laws = table.damage_entries().to_vec();
    }

    /// Pose le dommage d'une definition sur une assembly tout juste créée : zones, santé et seuils de chaque part. Faux si
    /// l'assembly n'est pas de ce monde.
    pub fn set_damage_profile(&mut self, assembly: Handle, profile: DamageProfile) -> bool {
        let key = handle_key(assembly);
        if !self.members.contains_key(&key) {
            return false;
        }
        let profile = profile.sanitized();
        let own = self
            .damage
            .assemblies
            .entry(key)
            .or_insert_with(|| AssemblyDamage::new(assembly));
        own.health = profile
            .parts
            .iter()
            .map(|part| part.desc.max_health)
            .collect();
        own.stage = vec![0; profile.parts.len()];
        own.structure = vec![0.0; profile.parts.len()];
        own.surface = vec![0.0; profile.parts.len()];
        own.zones = profile.zones;
        own.parts = profile.parts;
        true
    }

    /// Rend à une part, ou à toutes, une fraction de sa santé (`SET_PART_HEALTH`, ADR-236 D8) : une réparation, une sauvegarde
    /// relue, l'API. L'étape se réévalue avec l'hystérésis ; une part qui revient à la pleine santé oublie son usure
    /// accumulée. Faux si l'assembly est inconnue, la part hors table, ou la fraction hors de `[0, 1]`.
    pub fn set_part_health(&mut self, assembly: Handle, part: Option<u16>, fraction: f32) -> bool {
        let key = handle_key(assembly);
        if !(fraction.is_finite()
            && (0.0..=1.0).contains(&fraction)
            && self.members.contains_key(&key))
        {
            return false;
        }
        let Some(own) = self.damage.assemblies.get_mut(&key) else {
            // Aucune santé déclarée : il n'y a rien à rendre, sauf une part nommée, qui n'existe pas.
            return part.is_none();
        };
        let range = match part {
            Some(part) if usize::from(part) < own.parts.len() => {
                usize::from(part)..usize::from(part) + 1
            }
            Some(_) => return false,
            None => 0..own.parts.len(),
        };
        let hysteresis = self.damage.settings.hysteresis;
        for index in range {
            let desc = own.parts[index].desc;
            if desc.max_health <= 0.0 {
                continue;
            }
            let (from, before) = (own.stage[index], own.health[index]);
            own.health[index] = fraction * desc.max_health;
            own.stage[index] = stage_for(fraction, from, &desc, hysteresis);
            if fraction >= 1.0 {
                own.structure[index] = 0.0;
                own.surface[index] = 0.0;
            }
            if own.stage[index] != from || own.health[index] != before {
                let report = PartDamageReport {
                    assembly,
                    part: index as u16,
                    from,
                    to: own.stage[index],
                    health: fraction,
                    structure_energy: own.structure[index] as f32,
                    surface_energy: own.surface[index] as f32,
                    energy: 0.0,
                    seq: 0,
                    author: NO_AUTHOR,
                    source: ImpactOrigin::Api as u8,
                    flags: 0,
                };
                self.damage.reports.push(report);
            }
        }
        true
    }

    /// Répartit tout ce que la file de l'assembly attend, **sans budget de temps** ni limite d'assemblies, dans l'ordre de
    /// `seq` : ce qu'une sauvegarde doit avoir fait avant de lire la santé et le champ (ADR-241 D5). Ce que le report change
    /// est « quand », pas « quoi » (ADR-236 D3). Rend le nombre d'impacts traités ; les rapports de parts et les impacts à
    /// relayer au champ s'ajoutent à ceux du tick, comme pour une répartition ordinaire.
    pub fn flush_damage(&mut self, assembly: Handle) -> usize {
        if !self.damage_runs() {
            return 0;
        }
        let key = handle_key(assembly);
        let mut touched: BTreeMap<(u64, u16), Touched> = BTreeMap::new();
        let mut done = 0;
        while let Some(impact) = self
            .damage
            .assemblies
            .get_mut(&key)
            .and_then(|own| own.queue.pop_front())
        {
            self.damage.queued = self.damage.queued.saturating_sub(1);
            self.damage_one(key, &impact, &mut touched);
            self.damage.counters.processed += 1;
            done += 1;
        }
        self.push_part_reports(touched);
        done
    }

    /// L'état de dommage de chaque part, exact : points de santé, étape, énergies reçues (ADR-241 D4) ; `None` si
    /// l'assembly n'a pas de dommage déclaré. C'est ce que la sauvegarde écrit.
    #[must_use]
    pub fn export_part_damage(&self, assembly: Handle) -> Option<Vec<PartDamageState>> {
        let own = self.damage.assemblies.get(&handle_key(assembly))?;
        Some(
            (0..own.parts.len())
                .map(|part| PartDamageState {
                    health: own.health[part],
                    stage: own.stage[part],
                    structure: own.structure[part],
                    surface: own.surface[part],
                })
                .collect(),
        )
    }

    /// Rend à des parts l'état que [`export_part_damage`](Self::export_part_damage) avait lu : santé, étape et énergies
    /// **telles quelles**, sans repasser par l'hystérésis (ADR-241 D4). Une part dont l'état est impossible (rang hors table,
    /// santé hors de `[0, max]`, étape inconnue, énergie négative ou non finie) est laissée de côté. Rend le nombre de parts
    /// restaurées et le nombre laissées de côté ; une étape qui change fait un rapport (source API), comme `SET_PART_HEALTH`.
    pub fn restore_part_damage(
        &mut self,
        assembly: Handle,
        states: &[(u16, PartDamageState)],
    ) -> (u32, u32) {
        let key = handle_key(assembly);
        let Some(own) = self.damage.assemblies.get_mut(&key) else {
            return (0, states.len() as u32);
        };
        let (mut restored, mut ignored) = (0, 0);
        for (part, state) in states {
            let index = usize::from(*part);
            let possible = index < own.parts.len()
                && state.health.is_finite()
                && state.health >= 0.0
                && state.health <= own.parts[index].desc.max_health.max(0.0)
                && state.stage <= part_stage::DETACHED
                && state.structure.is_finite()
                && state.structure >= 0.0
                && state.surface.is_finite()
                && state.surface >= 0.0;
            if !possible {
                ignored += 1;
                continue;
            }
            let (from, before) = (own.stage[index], own.health[index]);
            own.health[index] = state.health;
            own.stage[index] = state.stage;
            own.structure[index] = state.structure;
            own.surface[index] = state.surface;
            restored += 1;
            if state.stage != from || state.health != before {
                let report = PartDamageReport {
                    assembly,
                    part: *part,
                    from,
                    to: state.stage,
                    health: own.fraction(index),
                    structure_energy: state.structure as f32,
                    surface_energy: state.surface as f32,
                    energy: 0.0,
                    seq: 0,
                    author: NO_AUTHOR,
                    source: ImpactOrigin::Api as u8,
                    flags: 0,
                };
                self.damage.reports.push(report);
            }
        }
        (restored, ignored)
    }

    /// La santé de chaque part d'une assembly, en fraction, et son étape ; `None` si elle n'a pas de dommage déclaré.
    #[must_use]
    pub fn part_health(&self, assembly: Handle) -> Option<Vec<(f32, u8)>> {
        let own = self.damage.assemblies.get(&handle_key(assembly))?;
        Some(
            (0..own.parts.len())
                .map(|part| (own.fraction(part), own.stage[part]))
                .collect(),
        )
    }

    /// Vrai si une part de l'assembly n'a plus toute sa santé.
    #[must_use]
    pub fn is_damaged(&self, assembly: Handle) -> bool {
        self.damage
            .assemblies
            .get(&handle_key(assembly))
            .is_some_and(|own| (0..own.parts.len()).any(|part| own.fraction(part) < 1.0))
    }

    /// L'énergie de structure et d'usure qu'une part a reçue depuis sa dernière pleine santé, en joules (ce que C-43 et
    /// C-47 liront).
    #[must_use]
    pub fn part_energies(&self, assembly: Handle, part: u16) -> Option<(f64, f64)> {
        let own = self.damage.assemblies.get(&handle_key(assembly))?;
        let part = usize::from(part);
        Some((*own.structure.get(part)?, *own.surface.get(part)?))
    }

    /// Les parts dont l'étape a changé depuis la dernière lecture, sans la vider : l'assembly, la part et sa nouvelle étape, dans
    /// l'ordre des rapports. C'est ce que C-45 attend (ADR-238) pour refaire leurs colliders au plus tôt.
    #[must_use]
    pub fn stage_changes(&self) -> Vec<(Handle, u16, u8)> {
        self.damage
            .reports
            .iter()
            .filter(|report| report.from != report.to)
            .map(|report| (report.assembly, report.part, report.to))
            .collect()
    }

    /// Les rapports de parts et les compteurs depuis la dernière lecture.
    pub fn take_damage(&mut self) -> (Vec<PartDamageReport>, DamageCounters) {
        (
            core::mem::take(&mut self.damage.reports),
            core::mem::take(&mut self.damage.counters),
        )
    }

    /// Dit si les impacts arrondis sont retenus pour [`take_deform_impacts`](Self::take_deform_impacts) : C-42 le demande
    /// à sa naissance (ADR-236 D5). Sans lui, ils sont arrondis, jugés et comptés, mais rien ne s'amasse.
    pub fn set_deform_handoff(&mut self, keep: bool) {
        self.damage.keep_deform = keep;
        if !keep {
            self.damage.deform.clear();
        }
    }

    /// Les impacts répartis et arrondis depuis la dernière lecture, dans l'ordre de leur répartition : ce que C-42 applique.
    pub fn take_deform_impacts(&mut self) -> Vec<DeformImpact> {
        core::mem::take(&mut self.damage.deform)
    }

    /// Impacts qui attendent un tick, toutes assemblies : l'attente de 13.6.
    #[must_use]
    pub fn damage_queued(&self) -> usize {
        self.damage.queued
    }

    /// Oublie le dommage des assemblies qui n'ont plus de corps dans ce monde.
    pub(super) fn forget_damage_assemblies(&mut self) {
        let members = &self.members;
        let mut dropped = 0;
        self.damage.assemblies.retain(|key, own| {
            let keep = members.contains_key(key);
            if !keep {
                dropped += own.queue.len();
            }
            keep
        });
        self.damage.queued = self.damage.queued.saturating_sub(dropped);
    }

    fn damage_runs(&self) -> bool {
        self.damage.settings.enabled && self.mode == SimMode::Server
    }

    /// L'étape 8 du tick (R-660) : répartit les impacts que l'étape 7 vient de résoudre.
    pub(super) fn resolve_damage(&mut self) {
        let fresh = core::mem::take(&mut self.impacts.fresh);
        if !self.damage_runs() {
            self.damage.gates.clear();
            return;
        }
        self.ingest_damage(fresh);
        let settings = self.damage.settings;
        let start = Instant::now();
        let mut touched: BTreeMap<(u64, u16), Touched> = BTreeMap::new();
        let waiting: Vec<u64> = {
            let after = self.damage.cursor;
            let busy =
                |(key, own): (&u64, &AssemblyDamage)| (!own.queue.is_empty()).then_some(*key);
            let later = self
                .damage
                .assemblies
                .range(after.saturating_add(1)..)
                .filter_map(busy);
            let earlier = self.damage.assemblies.range(..=after).filter_map(busy);
            later.chain(earlier).collect()
        };
        'rotation: for (served, key) in waiting.into_iter().enumerate() {
            if served >= settings.max_assemblies {
                break;
            }
            loop {
                let Some(impact) = self
                    .damage
                    .assemblies
                    .get_mut(&key)
                    .and_then(|own| own.queue.pop_front())
                else {
                    break;
                };
                self.damage.queued = self.damage.queued.saturating_sub(1);
                self.damage_one(key, &impact, &mut touched);
                self.damage.counters.processed += 1;
                // Au moins un impact par tick : le budget ne fait jamais reculer la file (13.6).
                let late = settings.budget_ns > 0
                    && start.elapsed().as_nanos() >= u128::from(settings.budget_ns);
                if late {
                    // Le reste attend le tick suivant ; l'assembly en cours garde sa tête de file.
                    if self
                        .damage
                        .assemblies
                        .get(&key)
                        .is_some_and(|own| own.queue.is_empty())
                    {
                        self.damage.cursor = key;
                    }
                    break 'rotation;
                }
            }
            self.damage.cursor = key;
        }
        self.damage.counters.deferred = u32::try_from(self.damage.queued).unwrap_or(u32::MAX);
        // Un jugement ne vaut que pour le tick où l'écouteur l'a rendu (ADR-243 D3).
        self.damage.gates.clear();
        self.push_part_reports(touched);
    }

    /// Le rapport de chaque part qu'un impact a touchée, dans l'ordre de leur assembly et de leur rang.
    fn push_part_reports(&mut self, touched: BTreeMap<(u64, u16), Touched>) {
        for ((key, part), seen) in touched {
            let Some(own) = self.damage.assemblies.get(&key) else {
                continue;
            };
            let index = usize::from(part);
            self.damage.reports.push(PartDamageReport {
                assembly: own.handle,
                part,
                from: seen.from,
                to: own.stage[index],
                health: own.fraction(index),
                structure_energy: own.structure[index] as f32,
                surface_energy: own.surface[index] as f32,
                energy: seen.energy,
                seq: seen.seq,
                author: seen.author,
                source: seen.source,
                flags: seen.flags,
            });
        }
    }

    /// Met les impacts du tick en file, chacun dans celle de son assembly, et fond ce qui dépasse la file (R-1190).
    fn ingest_damage(&mut self, fresh: Vec<ResolvedImpact>) {
        let queue_max = self.damage.settings.queue_max.max(1);
        for impact in fresh {
            let key = handle_key(impact.desc.assembly);
            if self.damage.queued >= queue_max {
                // Le plus fort de la file de l'assembly, sinon de toutes : l'énergie ne se perd pas.
                let own_strongest = self.damage.assemblies.get(&key).and_then(|own| {
                    own.queue
                        .iter()
                        .enumerate()
                        .max_by(|(_, a), (_, b)| a.desc.energy.total_cmp(&b.desc.energy))
                        .map(|(rank, _)| (key, rank))
                });
                let target = own_strongest.or_else(|| {
                    self.damage
                        .assemblies
                        .iter()
                        .flat_map(|(key, own)| {
                            own.queue
                                .iter()
                                .enumerate()
                                .map(move |(rank, queued)| (*key, rank, queued.desc.energy))
                        })
                        .max_by(|a, b| a.2.total_cmp(&b.2))
                        .map(|(key, rank, _)| (key, rank))
                });
                if let Some((into, rank)) = target {
                    if let Some(slot) = self
                        .damage
                        .assemblies
                        .get_mut(&into)
                        .and_then(|own| own.queue.get_mut(rank))
                    {
                        merge(slot, &impact);
                        self.damage.counters.forced_merges += 1;
                        continue;
                    }
                }
            }
            let handle = impact.desc.assembly;
            let own = self
                .damage
                .assemblies
                .entry(key)
                .or_insert_with(|| AssemblyDamage::new(handle));
            own.queue.push_back(impact);
            self.damage.queued += 1;
        }
    }

    /// Ce que la répartition laissera à la tôle d'un choc de `energy` joules sur `volume` mètres cubes de matière (aire · épaisseur) :
    /// l'étalement d'un choc se règle sur ce qui pliera (R-2296).
    pub(super) fn deform_share(
        &self,
        assembly: Handle,
        zone: u16,
        material: u16,
        energy: f32,
        volume: f32,
    ) -> f32 {
        let state = &self.damage;
        let (zone_multiplier, deform_multiplier) = state
            .assemblies
            .get(&handle_key(assembly))
            .map_or((1.0, 1.0), |own| zone_chain(&own.zones, zone));
        let share = Share {
            energy,
            reached: 0.0,
            shear: 0.0,
            area: volume,
            thickness: 1.0,
            zone_multiplier,
            deform_multiplier,
            flags: 0,
            origin: ImpactOrigin::Contact as u8,
        };
        let split = distribute(&share, &state.law(material), &state.settings);
        split.deform * state.scales.map_or(1.0, |scales| scales[0])
    }

    /// Répartit un impact : la déformation que C-42 recevra, la structure et la surface, la santé de sa part, sa
    /// propagation (13.3).
    fn damage_one(
        &mut self,
        key: u64,
        impact: &ResolvedImpact,
        touched: &mut BTreeMap<(u64, u16), Touched>,
    ) {
        let state = &mut self.damage;
        // ADR-243 D3 : un écouteur qui refuse (0) fait perdre l'impact au dommage, qui ne l'a jamais vu ; qui réduit, le
        // fait arriver plus faible, et c'est cette valeur-là que le champ et le réseau recevront.
        let gate = state.gates.get(&key).copied().unwrap_or(1.0);
        if gate <= 0.0 {
            return;
        }
        // ADR-243 D4 : bosses, santé des parts, arrachement de la dimension.
        let [deform_scale, health_scale, tear_scale] = state.scales.unwrap_or([1.0; 3]);
        let mut settings = state.settings;
        settings.energy_per_health = if health_scale > 0.0 {
            settings.energy_per_health / health_scale
        } else {
            f32::INFINITY
        };
        let mut desc = impact.desc;
        desc.energy *= gate;
        let law = state.law(desc.material_self);
        let Some(own) = state.assemblies.get_mut(&key) else {
            return;
        };
        let (zone, deform) = zone_chain(&own.zones, desc.zone);
        let split = distribute(
            &Share {
                energy: desc.energy,
                reached: impact.reached,
                shear: if desc.shear_energy > 0.0 {
                    desc.shear_energy / (desc.normal_energy + desc.shear_energy)
                } else {
                    0.0
                },
                area: desc.contact_area,
                thickness: impact.thickness,
                zone_multiplier: zone,
                deform_multiplier: deform,
                flags: desc.flags,
                origin: desc.source,
            },
            &law,
            &settings,
        );
        let split = Split {
            deform: split.deform * deform_scale,
            structure: split.structure * tear_scale,
            ..split
        };
        let meta = Touched {
            from: 0,
            energy: split.effective,
            seq: desc.seq,
            author: desc.author,
            source: desc.source,
            flags: desc.flags,
        };
        let part = usize::from(desc.part);
        if part < own.parts.len() {
            hurt(
                own,
                &settings,
                key,
                part,
                (split.effective, split.structure, split.surface),
                meta,
                touched,
            );
            // La propagation (13.3, étape 6) : une part transmet à sa parente, sans point, donc sans creux ni usure.
            let mut at = part;
            let mut energy = split.effective;
            for _ in 0..settings.max_depth {
                let from = own.parts[at];
                let parent = usize::from(from.parent);
                if from.desc.propagation <= 0.0 || parent >= own.parts.len() {
                    break;
                }
                let multiplier = match own.parts[parent].material {
                    NONE_U16 => 1.0,
                    material => state
                        .laws
                        .get(usize::from(material))
                        .map_or(1.0, |law| law.multiplier),
                };
                energy *= from.desc.propagation * multiplier;
                if !(energy > 0.0 && energy.is_finite()) {
                    break;
                }
                hurt(
                    own,
                    &settings,
                    key,
                    parent,
                    (energy, energy * tear_scale, 0.0),
                    meta,
                    touched,
                );
                state.counters.propagated += 1;
                at = parent;
            }
        }
        // Ce que le champ recevra : arrondi une fois, ici (ADR-236 D5). Une énergie nulle ne creuse rien.
        if split.deform * impact.gain > 0.0 {
            let mut rounded = desc;
            rounded.deform_energy = (split.deform * impact.gain).min(MAX_DEFORM_ENERGY);
            rounded.stress = split.sigma;
            // La tôle n'est jamais poussée plus de côté que vers l'intérieur (R-2288) : le noyau tire sa direction de ces deux énergies.
            rounded.shear_energy = rounded.shear_energy.min(rounded.normal_energy);
            if rounded.region == NO_INDEX {
                state.counters.no_region += 1;
            } else {
                match QuantizedImpact::from_desc(&rounded) {
                    Ok(impact) if state.keep_deform => state.deform.push(DeformImpact {
                        assembly: desc.assembly,
                        part: desc.part,
                        impact,
                    }),
                    Ok(_) => {}
                    Err(_) => state.counters.rounding_rejected += 1,
                }
            }
        }
    }

    /// Convertit une explosion en impacts échantillonnés sur l'enveloppe exposée de chaque assembly du monde (13.2,
    /// normatif) ; ils sont jugés par C-41 à l'étape 7 du prochain tick. Rend leur nombre.
    pub fn explode(&mut self, explosion: &QueueExplosion) -> u32 {
        let settings = self.damage.settings;
        if !(explosion.energy.is_finite()
            && explosion.energy > 0.0
            && explosion.diameter.is_finite()
            && explosion.diameter > 0.0)
        {
            return 0;
        }
        let center = self.origin.to_local(DVec3::from_array(explosion.center));
        if !center.is_finite() {
            return 0;
        }
        let mut samples: Vec<ExternalImpact> = Vec::new();
        for (key, bodies) in &self.members {
            let colliders: Vec<_> = bodies
                .iter()
                .filter_map(|id| self.inner.bodies.get(id.handle()))
                .flat_map(|body| body.colliders().iter())
                .filter_map(|handle| self.inner.colliders.get(*handle))
                .filter(|collider| !collider.is_sensor())
                .collect();
            if colliders.is_empty() {
                continue;
            }
            let (mut low, mut high) = (Vec3::splat(f32::MAX), Vec3::splat(f32::MIN));
            for collider in &colliders {
                let aabb = collider.compute_aabb();
                low = low.min(aabb.mins);
                high = high.max(aabb.maxs);
            }
            let middle = (low + high) * 0.5;
            let radius = (high - low).length() * 0.5;
            if (middle - center).length() - radius >= explosion.diameter {
                continue;
            }
            let hull_at = |direction: Vec3| -> Vec3 {
                colliders
                    .iter()
                    .map(|collider| {
                        let pose = collider.position();
                        collider.shape().as_support_map().map_or_else(
                            || {
                                let aabb = collider.compute_aabb();
                                Vec3::select(direction.cmpge(Vec3::ZERO), aabb.maxs, aabb.mins)
                            },
                            |support| support.support_point(pose, direction),
                        )
                    })
                    .max_by(|a, b| a.dot(direction).total_cmp(&b.dot(direction)))
                    .unwrap_or(middle)
            };
            // Étape 2 : K points de l'enveloppe convexe, K selon la surface que l'explosion voit.
            let probe: Vec<Vec3> = fibonacci_directions(crate::damage::MAX_SAMPLES)
                .into_iter()
                .map(hull_at)
                .collect();
            let apparent = projected_area(&probe, middle - center);
            let count = sample_count(apparent, settings.explosion_sample_area);
            let share = apparent / count as f32;
            let handle = Handle::new((*key & 0xFFFF_FFFF) as u32, (*key >> 32) as u32);
            for direction in fibonacci_directions(count) {
                let point = hull_at(direction);
                let offset = point - center;
                let distance = offset.length();
                let Some(normal) = offset.try_normalize() else {
                    continue;
                };
                let reach = attenuation(distance, explosion.diameter);
                if reach <= 0.0 {
                    continue;
                }
                // Étape 3 : un rayon du centre au point ; une autre pièce de la même assembly le coupe -> énergie réduite.
                let tolerance = (distance * 0.02).max(0.02);
                let hidden = self
                    .raycast_bodies(bodies, center, normal, distance)
                    .is_some_and(|hit| hit.distance < distance - tolerance);
                let exposure = if hidden {
                    settings.explosion_occlusion.clamp(0.0, 1.0)
                } else {
                    1.0
                };
                let energy = explosion.energy * exposure * reach / count as f32;
                if energy <= 0.0 {
                    continue;
                }
                samples.push(ExternalImpact {
                    assembly: handle,
                    point: self.origin.to_world(point).to_array(),
                    normal: normal.to_array(),
                    energy,
                    contact_area: share,
                    effective_mass: 0.0,
                    source_id: explosion.source,
                    origin: ImpactOrigin::Explosion as u8,
                    flags: impact_flags::BLUNT,
                    author: explosion.author,
                });
            }
        }
        let count = u32::try_from(samples.len()).unwrap_or(u32::MAX);
        self.impacts.external.extend(samples);
        count
    }
}

/// Applique à une part ce que C-35 en a décidé : ses énergies de structure et d'usure, sa santé, son étape (13.3, étapes 5 et 7).
fn hurt(
    own: &mut AssemblyDamage,
    settings: &DamageSettings,
    key: u64,
    part: usize,
    (energy, structure, surface): (f32, f32, f32),
    meta: Touched,
    touched: &mut BTreeMap<(u64, u16), Touched>,
) {
    let desc = own.parts[part].desc;
    own.structure[part] += f64::from(structure);
    own.surface[part] += f64::from(surface);
    if desc.max_health <= 0.0 {
        return;
    }
    let seen = touched.entry((key, part as u16)).or_insert(Touched {
        from: own.stage[part],
        energy: 0.0,
        ..meta
    });
    seen.energy += energy;
    seen.seq = meta.seq;
    seen.author = meta.author;
    seen.source = meta.source;
    seen.flags = meta.flags;
    let points = energy / settings.energy_per_health.max(f32::MIN_POSITIVE);
    own.health[part] = (own.health[part] - points).max(0.0);
    own.stage[part] = stage_for(
        own.fraction(part),
        own.stage[part],
        &desc,
        settings.hysteresis,
    );
}

#[cfg(test)]
mod tests;
