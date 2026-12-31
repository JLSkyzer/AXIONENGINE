//! La déformation dans la session (C-42, IF-04, ADR-237) : ce que les commandes, les tampons et le pool de jobs disent au
//! magasin de champs.

use ax_deform::{
    Clock, CompiledRegions, DeformDefinition, DeformLevel, DeformMaterial, DeformSettings,
    DeformStats, DeformStore, Pool, RegionDef, RegionError, Sample,
};
use ax_det::{DentMaterial, QuantizedImpact};
use ax_jobs::JobSystem;
use ax_model::dm::commands::{
    deform_regions_flags, DeformSample, ObserveDeform, SetDeformLevel, SetDeformRegions,
    SetPhysicsMaterials,
};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::DeformRegionDesc;
use ax_model::dm::physics::PhysicsMaterial;
use ax_model::dm::scene::NONE_U32;
use ax_telemetry::{MetricId, Telemetry, TelemetryBuilder};
use std::collections::BTreeMap;
use std::sync::Arc;
use std::time::Duration;

/// Impacts d'un bloc au plus : ceux d'une assembly sur un tick. Le même plafond que sa file.
const MAX_BLOCK_IMPACTS: usize = ax_deform::store::MAX_QUEUE;

/// Impacts d'un bloc de `DEFORM_NET` au plus : le plus grand `net.max_impacts_per_packet`, un paquet ne coupe pas un bloc.
const MAX_SENT_BLOCK: usize = 64;

/// Ce qui fait refuser des régions de déformation.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum RegionsError {
    /// La commande est tronquée, trop longue, ou porte un drapeau inconnu.
    Layout,
    /// Une région : son rang, et ce qui ne va pas.
    Region(usize, RegionError),
    /// Le matériau d'une région n'est pas dans la table reçue.
    Material(usize),
}

impl core::fmt::Display for RegionsError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            RegionsError::Layout => f.write_str("E-8010 : commande de régions illisible"),
            RegionsError::Region(rank, error) => write!(f, "E-8010 : région {rank} : {error}"),
            RegionsError::Material(rank) => {
                write!(f, "E-8010 : région {rank} : matériau absent de la table")
            }
        }
    }
}

/// Ce que le champ lit d'un matériau de la table.
fn material(entry: &PhysicsMaterial) -> DeformMaterial {
    DeformMaterial {
        dent: DentMaterial {
            hardness_pressure: entry.hardness_pressure,
            deformation_resistance: entry.deformation_resistance,
            spread_factor: entry.spread_factor,
            thickness_spread: entry.thickness_spread,
            yield_strength: entry.yield_strength,
            plasticity: entry.plasticity,
        },
        damping: entry.damping,
        fracture_strength: entry.fracture_strength,
    }
}

fn word(bytes: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_le_bytes(
        bytes.get(at..at.checked_add(4)?)?.try_into().ok()?,
    ))
}

fn handle(bytes: &[u8]) -> Option<Handle> {
    Some(Handle::new(word(bytes, 0)?, word(bytes, 4)?))
}

/// Les régions qu'une definition donne à ses assemblies (ADR-245 D6).
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct DefinitionRegions {
    /// Celles de l'asset.
    pub compiled: Arc<CompiledRegions>,
    /// Par région : la part de la definition qui la porte, et son matériau dans la table de la session.
    pub owners: Vec<(u16, u16)>,
    /// Par région : le corps qui porte le node racine de sa part ; `NONE_U32` si aucun.
    pub bodies: Vec<u32>,
    /// Par région : sa part est rigide (`no_deform`, R-595).
    pub rigid: Vec<bool>,
}

/// Les régions d'une definition, construites avec une table de matériaux.
#[derive(Debug)]
struct Built {
    revision: u64,
    source: Arc<DefinitionRegions>,
    definition: Arc<DeformDefinition>,
}

/// La déformation d'une session.
#[derive(Debug)]
pub(crate) struct Deformation {
    pub(crate) store: DeformStore,
    materials: Vec<DeformMaterial>,
    /// Avance à chaque table reçue.
    revision: u64,
    /// Une construction par definition et par table : ses assemblies la partagent (INV-16).
    built: BTreeMap<u64, Built>,
    /// `render.max_deform_pages_per_frame` : pages écrites par appel au plus. Le reste attend le suivant.
    max_pages: usize,
    /// Commandes de régions refusées.
    refused_regions: u64,
    /// Blocs d'impacts refusés (R-1693).
    refused_blocks: u64,
    /// Les assemblies dont un client tient le champ, et leur definition (ADR-240 D1) : ni `CREATE_ASSEMBLY` ni
    /// `REMOVE_ASSEMBLY` n'y touchent.
    held: BTreeMap<(u32, u32), u64>,
    applied: Vec<(Handle, QuantizedImpact)>,
    /// Les régions de l'asset dont chaque assembly tient les siennes : la maille qu'un choc voit, pour amorcer le registre des
    /// creux au chargement (ADR-241 D6). Absentes d'une assembly dont les régions sont venues d'une commande.
    sources: BTreeMap<(u32, u32), Arc<DefinitionRegions>>,
    /// Ce que les sauvegardes relues et écrites ont fait (ADR-241).
    pub(crate) persist: PersistStats,
}

/// Compteurs des sauvegardes (`axion.deform.restore_*`, `axion.deform.save_*`) : rien ne se perd en silence (R-1701).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub(crate) struct PersistStats {
    /// Régions relues telles quelles.
    pub restored: u64,
    /// Régions ré-échantillonnées : leur résolution ou leur pas avait changé.
    pub resampled: u64,
    /// Régions de la sauvegarde que la definition n'a plus.
    pub unknown: u64,
    /// Régions de la sauvegarde dont le champ n'a pas été possible.
    pub rejected: u64,
    /// Parts dont l'état de dommage n'a pas été possible.
    pub parts_ignored: u64,
    /// Creux amorcés dans le registre des chocs.
    pub dents_seeded: u64,
    /// Impacts de dommage traités avant d'écrire une sauvegarde.
    pub flushed: u64,
}

impl Deformation {
    pub(crate) fn new(settings: DeformSettings, max_pages: usize) -> Self {
        Self {
            store: DeformStore::new(settings),
            materials: Vec::new(),
            revision: 0,
            built: BTreeMap::new(),
            max_pages,
            refused_regions: 0,
            refused_blocks: 0,
            held: BTreeMap::new(),
            applied: Vec::new(),
            sources: BTreeMap::new(),
            persist: PersistStats::default(),
        }
    }

    /// Rend tout, comme à la fermeture d'une session.
    pub(crate) fn clear(&mut self) {
        self.sources.clear();
        self.store.clear();
    }

    /// Les régions de l'asset que `handle` a reçues avec sa definition, si c'est par là qu'elles sont venues.
    pub(crate) fn source(&self, handle: Handle) -> Option<&Arc<DefinitionRegions>> {
        self.sources.get(&(handle.index, handle.generation))
    }

    /// Le champ de cette assembly est tenu, avec les régions de `definition`.
    pub(crate) fn holds(&self, handle: Handle, definition: u64) -> bool {
        self.held.get(&(handle.index, handle.generation)) == Some(&definition)
    }

    /// Un champ au moins est tenu : le refit suit le rejeu, pas la simulation (ADR-240 D2).
    pub(crate) fn holds_any(&self) -> bool {
        !self.held.is_empty()
    }

    /// Tient le champ d'une assembly : neuf, avec les régions de `definition`.
    pub(crate) fn hold(
        &mut self,
        handle: Handle,
        definition: u64,
        regions: &Arc<DefinitionRegions>,
        tears: bool,
    ) -> Result<(), RegionsError> {
        self.declare_definition(handle, definition, regions, Clock::Replay)?;
        self.store.set_tears(handle, tears);
        self.held
            .insert((handle.index, handle.generation), definition);
        Ok(())
    }

    /// Rend un champ tenu. Faux s'il ne l'était pas.
    pub(crate) fn release(&mut self, handle: Handle) -> bool {
        let held = self
            .held
            .remove(&(handle.index, handle.generation))
            .is_some();
        if held {
            self.sources.remove(&(handle.index, handle.generation));
            self.store.forget(handle);
        }
        held
    }

    /// Tient une assembly dont la definition n'a pas de région : ses colliders suivent quand même l'étape de ses parts (R-1275).
    pub(crate) fn hold_bare(&mut self, handle: Handle, definition: u64) {
        self.release(handle);
        self.held
            .insert((handle.index, handle.generation), definition);
    }

    /// Oublie le champ d'une assembly retirée, sauf s'il est tenu.
    pub(crate) fn forget(&mut self, handle: Handle) -> bool {
        let held = self.held.contains_key(&(handle.index, handle.generation));
        if !held {
            self.sources.remove(&(handle.index, handle.generation));
            self.store.forget(handle);
        }
        !held
    }

    /// Écrit à la fin de `out` les impacts que les champs ont appliqués depuis le dernier appel (R-292) : un bloc par assembly et
    /// par région, car un même choc porte le même rang dans chaque tuile qu'il touche ; l'ordre d'une région est gardé.
    pub(crate) fn write_net(&mut self, out: &mut Vec<u8>) {
        self.store.take_applied(&mut self.applied);
        // Le tri est stable : dans une région, l'ordre d'application reste.
        self.applied.sort_by_key(|(assembly, impact)| {
            (assembly.index, assembly.generation, impact.codes().region)
        });
        let mut impacts = Vec::new();
        let mut bytes = Vec::new();
        for same in self
            .applied
            .chunk_by(|(a, i), (b, j)| a == b && i.codes().region == j.codes().region)
        {
            impacts.clear();
            for (_, impact) in same {
                // Un rang déjà vu : le champ l'a écarté, le réseau aussi.
                if impacts
                    .last()
                    .is_none_or(|last: &QuantizedImpact| last.codes().seq < impact.codes().seq)
                {
                    impacts.push(*impact);
                }
            }
            for part in impacts.chunks(MAX_SENT_BLOCK) {
                bytes.clear();
                ax_net::impact::write_block(part, &mut bytes).expect("rangs croissants");
                DeformBlock {
                    assembly: same[0].0,
                    impact_count: part.len() as u32,
                    bytes: &bytes,
                }
                .write_le(out);
            }
        }
        self.applied.clear();
    }

    /// Retient la table des matériaux de la session. Les régions déjà données gardent leur loi : la changer sous un champ
    /// ferait diverger deux côtés qui ne la reçoivent pas au même tick.
    pub(crate) fn set_materials(&mut self, payload: &[u8]) {
        self.revision += 1;
        self.materials = payload
            .get(SetPhysicsMaterials::BYTES..)
            .unwrap_or(&[])
            .chunks_exact(PhysicsMaterial::BYTES)
            .filter_map(PhysicsMaterial::read_le)
            .map(|entry| material(&entry))
            .collect();
    }

    /// Donne à une assembly neuve les régions de sa definition.
    pub(crate) fn declare_definition(
        &mut self,
        handle: Handle,
        definition: u64,
        regions: &Arc<DefinitionRegions>,
        clock: Clock,
    ) -> Result<(), RegionsError> {
        let known = self
            .built
            .get(&definition)
            .filter(|b| b.revision == self.revision && Arc::ptr_eq(&b.source, regions))
            .map(|b| Arc::clone(&b.definition));
        let shared = match known {
            Some(shared) => shared,
            None => {
                let built = regions
                    .compiled
                    .build(
                        |rank| regions.owners[rank].0,
                        |rank| {
                            let material = usize::from(regions.owners[rank].1);
                            self.materials.get(material).copied()
                        },
                        |rank| Some(regions.bodies[rank]).filter(|body| *body != NONE_U32),
                    )
                    .map_err(|(rank, error)| {
                        self.refused_regions += 1;
                        error.map_or(RegionsError::Material(rank), |error| {
                            RegionsError::Region(rank, error)
                        })
                    })?;
                let shared = Arc::new(built.with_rigid(|rank| regions.rigid[rank]));
                self.built.insert(
                    definition,
                    Built {
                        revision: self.revision,
                        source: Arc::clone(regions),
                        definition: Arc::clone(&shared),
                    },
                );
                shared
            }
        };
        self.store.declare(handle, shared, clock);
        self.sources
            .insert((handle.index, handle.generation), Arc::clone(regions));
        Ok(())
    }

    /// Oublie ce qui a été construit pour une definition retirée. Ses assemblies gardent leurs régions.
    pub(crate) fn forget_definition(&mut self, definition: u64) {
        self.built.remove(&definition);
    }

    /// Applique un `SET_DEFORM_REGIONS`.
    pub(crate) fn set_regions(&mut self, payload: &[u8]) -> Result<(), RegionsError> {
        let parsed = self.parse_regions(payload);
        if parsed.is_err() {
            self.refused_regions += 1;
        }
        let (handle, definition, clock) = parsed?;
        self.sources.remove(&(handle.index, handle.generation));
        self.store.declare(handle, Arc::new(definition), clock);
        Ok(())
    }

    fn parse_regions(
        &self,
        payload: &[u8],
    ) -> Result<(Handle, DeformDefinition, Clock), RegionsError> {
        let field = |at| word(payload, at).ok_or(RegionsError::Layout);
        let handle = handle(payload).ok_or(RegionsError::Layout)?;
        let (regions, samples) = (field(8)? as usize, field(12)? as usize);
        let (anchor_bytes, flags) = (field(16)? as usize, field(20)?);
        // Les tailles se comparent en `u64` : trois comptes de `u32` n'y débordent pas.
        let expected = SetDeformRegions::BYTES as u64
            + regions as u64 * DeformRegionDesc::BYTES as u64
            + samples as u64 * DeformSample::BYTES as u64
            + anchor_bytes as u64;
        if payload.len() as u64 != expected || flags & !deform_regions_flags::REPLAYED != 0 {
            return Err(RegionsError::Layout);
        }
        let body = &payload[SetDeformRegions::BYTES..];
        let (descs, body) = body.split_at(regions * DeformRegionDesc::BYTES);
        let (sample_bytes, anchors) = body.split_at(samples * DeformSample::BYTES);
        let mut by_region: Vec<Vec<Sample>> = vec![Vec::new(); regions];
        let mut last = 0;
        for bytes in sample_bytes.chunks_exact(DeformSample::BYTES) {
            let at = |at| word(bytes, at).expect("borne");
            let region = at(0) as usize;
            if region < last || region >= regions {
                return Err(RegionsError::Layout);
            }
            last = region;
            by_region[region].push(Sample {
                vertex: at(4),
                position: [8, 12, 16].map(|o| f32::from_bits(at(o))),
            });
        }
        let mut built = Vec::with_capacity(regions);
        for (rank, bytes) in descs.chunks_exact(DeformRegionDesc::BYTES).enumerate() {
            let desc = DeformRegionDesc::read_le(bytes).expect("borne");
            let material = self
                .materials
                .get(usize::from(desc.material))
                .ok_or(RegionsError::Material(rank))?;
            let samples = core::mem::take(&mut by_region[rank]);
            built.push(
                RegionDef::from_table(&desc, material, anchors, samples)
                    .map_err(|error| RegionsError::Region(rank, error))?,
            );
        }
        let definition =
            DeformDefinition::new(built).map_err(|error| RegionsError::Region(0, error))?;
        let clock = if flags & deform_regions_flags::REPLAYED == 0 {
            Clock::Simulation
        } else {
            Clock::Replay
        };
        Ok((handle, definition, clock))
    }

    /// Lit la forme « par definition » d'un `SET_DEFORM_REGIONS` : l'assembly, l'empreinte, et si le serveur déchire ; `None` si
    /// c'est l'autre forme.
    #[allow(clippy::type_complexity)]
    pub(crate) fn parse_held(
        &mut self,
        payload: &[u8],
    ) -> Option<Result<(Handle, u64, bool), RegionsError>> {
        let flags = word(payload, 20)?;
        if flags & deform_regions_flags::FROM_DEFINITION == 0 {
            return None;
        }
        let id = payload
            .get(SetDeformRegions::BYTES..)
            .and_then(|body| Some(u64::from_le_bytes(body.try_into().ok()?)));
        let counts = [8, 12, 16].map(|at| word(payload, at));
        let tears = flags & deform_regions_flags::TEARS != 0;
        let clean = counts == [Some(0), Some(0), Some(8)]
            && flags | deform_regions_flags::TEARS == deform_regions_flags::ALL;
        Some(match (handle(payload), id.filter(|_| clean)) {
            (Some(handle), Some(id)) => Ok((handle, id, tears)),
            _ => {
                self.refused_regions += 1;
                Err(RegionsError::Layout)
            }
        })
    }

    /// Applique un `SET_DEFORM_LEVEL` ; un niveau inconnu ou un payload tronqué est ignoré.
    pub(crate) fn set_level(&mut self, payload: &[u8]) {
        let (Some(handle), Some(raw)) = (handle(payload), word(payload, 8)) else {
            return;
        };
        let level = u8::try_from(raw).ok().and_then(DeformLevel::from_u8);
        if level.is_some() || raw == SetDeformLevel::SESSION {
            self.store.set_assembly_level(handle, level);
        }
    }

    /// Applique un `OBSERVE_DEFORM`.
    pub(crate) fn observe(&mut self, payload: &[u8]) {
        if payload.len() == ObserveDeform::BYTES {
            if let (Some(handle), Some(raw)) = (handle(payload), word(payload, 8)) {
                self.store.observe(handle, f32::from_bits(raw));
            }
        }
    }

    /// Met en attente les `impact_count` impacts des blocs de `bytes`, la charge de `DEFORM_IN`.
    ///
    /// Un bloc illisible est écarté tout entier (R-1693), et les autres servent. `Ok` rend le premier refus, s'il y en a eu
    /// un ; `Err` : la suite des blocs elle-même ne se lit pas.
    pub(crate) fn queue_blocks(
        &mut self,
        mut bytes: &[u8],
        impact_count: u32,
    ) -> Result<Option<String>, String> {
        let mut read = 0u32;
        let mut first = None;
        while read < impact_count {
            let (block, used) = DeformBlock::read_le(bytes)
                .filter(|(block, _)| {
                    block.impact_count > 0 && block.impact_count <= impact_count - read
                })
                .ok_or_else(|| "E-8020 : blocs d'impacts illisibles".to_owned())?;
            read += block.impact_count;
            bytes = &bytes[used..];
            if let Err(cause) = self.queue_block(&block) {
                self.refused_blocks += 1;
                first.get_or_insert(format!(
                    "E-8020 : bloc de l'assembly {}/{} refusé : {cause}",
                    block.assembly.index, block.assembly.generation
                ));
            }
        }
        Ok(first)
    }

    fn queue_block(&mut self, block: &DeformBlock<'_>) -> Result<(), String> {
        let regions = self
            .store
            .region_count(block.assembly)
            .ok_or_else(|| "assembly sans région".to_owned())?;
        let impacts = ax_net::impact::read_block(block.bytes, MAX_BLOCK_IMPACTS, regions)
            .map_err(|error| error.to_string())?;
        if impacts.len() != block.impact_count as usize {
            return Err("nombre d'impacts démenti par le bloc".to_owned());
        }
        for impact in impacts {
            self.store.queue(block.assembly, impact);
        }
        Ok(())
    }

    /// Met en attente ce que C-35 rend à la déformation (ADR-236 D5) : chaque impact arrondi atteint sa région et les tuiles de
    /// sa pièce que sa portée touche (ADR-245 D7). Une assembly sans champ déclaré n'en reçoit pas, sans bruit : elle ne se
    /// déforme pas. Rend le nombre de copies mises en attente.
    pub(crate) fn queue_damage(&mut self, impacts: &[ax_physics::DeformImpact]) -> usize {
        impacts
            .iter()
            .map(|handed| self.store.queue_tiled(handed.assembly, handed.impact))
            .sum()
    }

    /// Un pas des assemblies de `clock`, sur le pool s'il y en a un.
    pub(crate) fn step(
        &mut self,
        clock: Clock,
        dt: f32,
        budget_ns: u64,
        jobs: Option<&JobSystem>,
    ) -> ax_deform::StepReport {
        // Un budget nul veut dire sans limite, comme partout (ADR-192 D9).
        let budget = (budget_ns > 0).then(|| Duration::from_nanos(budget_ns));
        match jobs {
            Some(jobs) => self.store.step(clock, dt, budget, &Pool(jobs)),
            None => self.store.step(clock, dt, budget, &ax_deform::Serial),
        }
    }

    /// Écrit des pages en attente à la fin de `out` et rend leur nombre.
    pub(crate) fn write_pages(&mut self, out: &mut Vec<u8>) -> u32 {
        self.store.write_pages(self.max_pages, out) as u32
    }
}

/// Ce que la déformation publie (R-500).
#[derive(Debug, Clone, Copy)]
pub(crate) struct DeformMetrics {
    totals: [MetricId; 21],
    assemblies: MetricId,
    dormant_bytes: MetricId,
    step: MetricId,
}

impl DeformMetrics {
    pub(crate) fn register(builder: &mut TelemetryBuilder) -> Self {
        let names = [
            "applied",
            "stale",
            "refused",
            "refused_memory",
            "refused_count",
            "inverted_cells",
            "deferred",
            "compacted",
            "evicted",
            "woken",
            "torn_cells",
            "ruptures",
            "refused_regions",
            "refused_blocks",
            "restored",
            "restore_resampled",
            "restore_unknown",
            "restore_rejected",
            "restore_parts_ignored",
            "restore_dents_seeded",
            "save_flushed",
        ];
        Self {
            totals: names.map(|name| {
                builder
                    .counter(&format!("axion.deform.{name}"), "count")
                    .expect("métrique de déformation")
            }),
            assemblies: builder
                .gauge("axion.deform.assemblies", "count")
                .expect("métrique d'assemblies déformées"),
            dormant_bytes: builder
                .gauge("axion.deform.dormant_bytes", "bytes")
                .expect("métrique de champs endormis"),
            step: builder
                .duration("axion.deform.step_ns")
                .expect("métrique du pas de déformation"),
        }
    }

    pub(crate) fn publish(&self, registry: &Telemetry, deform: &Deformation) {
        let DeformStats {
            applied,
            stale,
            refused,
            refused_memory,
            refused_count,
            inverted_cells,
            deferred,
            compacted,
            evicted,
            woken,
            torn_cells,
            ruptures,
        } = *deform.store.stats();
        let values = [
            applied,
            stale,
            refused,
            refused_memory,
            refused_count,
            inverted_cells,
            deferred,
            compacted,
            evicted,
            woken,
            torn_cells,
            ruptures,
            deform.refused_regions,
            deform.refused_blocks,
            deform.persist.restored,
            deform.persist.resampled,
            deform.persist.unknown,
            deform.persist.rejected,
            deform.persist.parts_ignored,
            deform.persist.dents_seeded,
            deform.persist.flushed,
        ];
        for (id, value) in self.totals.iter().zip(values) {
            registry.set(*id, value);
        }
        registry.set(self.assemblies, deform.store.deformed() as u64);
        registry.set(self.dormant_bytes, deform.store.dormant_bytes() as u64);
    }

    pub(crate) fn record_step(&self, registry: &Telemetry, nanos: u64) {
        registry.record(self.step, nanos);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::impacts::tests::{node, regions};

    fn table(yield_strength: f32) -> Vec<u8> {
        let mut out = [1u32.to_le_bytes(), 0u32.to_le_bytes()].concat();
        PhysicsMaterial {
            yield_strength,
            fracture_strength: 4.0e8,
            hardness_pressure: 7.5e8,
            deformation_resistance: 1.0,
            spread_factor: 1.0,
            ..PhysicsMaterial::read_le(&[0; PhysicsMaterial::BYTES]).expect("matériau")
        }
        .write_le(&mut out);
        out
    }

    /// T-1548 (INV-16) — les assemblies d'une definition partagent une construction, refaite pour une autre table de matériaux ou
    /// une autre version de la definition, et rendue avec elle.
    #[test]
    fn t1548_les_assemblies_partagent_leurs_regions() {
        let compiled = || {
            Arc::new(DefinitionRegions {
                compiled: Arc::new(regions(&[node(NONE_U32, 0, 0), node(0, 1, 1)])),
                owners: vec![(0, 0), (1, 0)],
                bodies: vec![NONE_U32; 2],
                rigid: vec![false; 2],
            })
        };
        let source = compiled();
        let settings = DeformSettings {
            enabled: true,
            max_bytes: 1 << 20,
            max_assembly_bytes: 1 << 18,
            max_deformed: 8,
            max_residuals: 16,
            elastic_release_s: 5.0,
            tear: false,
            tear_max_share: 0.08,
            shown: false,
            record: false,
        };
        let mut deform = Deformation::new(settings, 16);
        let declare = |deform: &mut Deformation, index: u32, source: &Arc<DefinitionRegions>| {
            deform.declare_definition(Handle::new(index, 1), 77, source, Clock::Simulation)
        };
        // Un matériau hors de la table : la région est nommée, le refus compté.
        assert!(matches!(
            declare(&mut deform, 0, &source),
            Err(RegionsError::Material(0))
        ));
        assert_eq!((deform.refused_regions, deform.built.len()), (1, 0));
        deform.set_materials(&table(2.5e8));
        declare(&mut deform, 0, &source).expect("régions");
        declare(&mut deform, 1, &source).expect("régions");
        let shared = Arc::clone(&deform.built[&77].definition);
        assert_eq!(
            Arc::strong_count(&shared),
            4,
            "deux assemblies, le registre et l'essai"
        );
        assert_eq!(shared.regions()[1].part(), 1);
        declare(&mut deform, 2, &compiled()).expect("régions");
        assert!(!Arc::ptr_eq(&shared, &deform.built[&77].definition));
        let second = Arc::clone(&deform.built[&77].definition);
        deform.set_materials(&table(3.0e8));
        let again = Arc::clone(&deform.built[&77].source);
        declare(&mut deform, 3, &again).expect("régions");
        assert!(!Arc::ptr_eq(&second, &deform.built[&77].definition));
        deform.forget_definition(77);
        assert!(deform.built.is_empty());
        // Une table refusée compte aussi.
        deform.set_materials(&table(0.0));
        assert!(matches!(
            declare(&mut deform, 4, &source),
            Err(RegionsError::Region(0, RegionError::Law))
        ));
        assert_eq!(deform.refused_regions, 2);
    }

    /// T-1441 — un bloc par région, car un choc porte le même rang dans chaque tuile ; dans une région, un rang ne part qu'une fois.
    #[test]
    fn t1441_un_bloc_par_region_et_chaque_rang_une_fois() {
        use ax_det::ImpactCodes;
        let settings = DeformSettings {
            enabled: true,
            max_bytes: 1 << 20,
            max_assembly_bytes: 1 << 18,
            max_deformed: 8,
            max_residuals: 16,
            elastic_release_s: 5.0,
            tear: false,
            tear_max_share: 0.08,
            shown: false,
            record: true,
        };
        let mut deform = Deformation::new(settings, 16);
        deform.set_materials(&table(2.5e8));
        let source = Arc::new(DefinitionRegions {
            compiled: Arc::new(regions(&[node(NONE_U32, 0, 0), node(0, 1, 1)])),
            owners: vec![(0, 0), (1, 0)],
            bodies: vec![NONE_U32; 2],
            rigid: vec![false; 2],
        });
        let assembly = Handle::new(0, 1);
        deform
            .declare_definition(assembly, 77, &source, Clock::Simulation)
            .expect("régions");
        let compact = |value: f32| value.to_bits() >> 8;
        for (seq, region) in [(1, 0), (1, 1), (1, 1), (2, 0), (2, 1)] {
            let impact = QuantizedImpact::from_codes(ImpactCodes {
                seq,
                region,
                flags: 0,
                author: 0,
                point: [102, 205, 307],
                normal: [0, 0],
                shear: 0,
                tangent: [0, 0],
                deform_energy: compact(1.0e4),
                stress: compact(1.0e9),
                indenter_radius: compact(0.05),
                contact_area: compact(0.01),
            })
            .expect("impact sain");
            assert!(deform.store.queue(assembly, impact));
        }
        deform
            .store
            .step(Clock::Simulation, 0.05, None, &ax_deform::Serial);
        let mut out = Vec::new();
        deform.write_net(&mut out);
        let mut rest = &out[..];
        let mut sent = Vec::new();
        while !rest.is_empty() {
            let (block, used) = DeformBlock::read_le(rest).expect("bloc entier");
            let impacts = ax_net::impact::read_block(block.bytes, 64, 2).expect("bloc du réseau");
            let codes = impacts.iter().map(|i| (i.codes().region, i.codes().seq));
            sent.push(codes.collect::<Vec<_>>());
            rest = &rest[used..];
        }
        assert_eq!(sent, [[(0, 1), (0, 2)], [(1, 1), (1, 2)]]);
    }

    /// T-1442 — la déchirure d'un engin tenu se lit dans sa commande.
    #[test]
    fn t1442_la_commande_dit_si_l_engin_se_dechire() {
        let settings = DeformSettings {
            enabled: true,
            max_bytes: 1 << 20,
            max_assembly_bytes: 1 << 18,
            max_deformed: 8,
            max_residuals: 16,
            elastic_release_s: 5.0,
            tear: false,
            tear_max_share: 0.08,
            shown: false,
            record: false,
        };
        let mut deform = Deformation::new(settings, 16);
        for (flags, tears) in [
            (deform_regions_flags::ALL, true),
            (
                deform_regions_flags::ALL & !deform_regions_flags::TEARS,
                false,
            ),
        ] {
            let mut payload: Vec<u8> = [3, 1, 0, 0, 8, flags]
                .iter()
                .flat_map(|word: &u32| word.to_le_bytes())
                .collect();
            payload.extend_from_slice(&77u64.to_le_bytes());
            let parsed = deform.parse_held(&payload).expect("la forme courte");
            assert_eq!(parsed.expect("saine"), (Handle::new(3, 1), 77, tears));
        }
    }

    /// T-1372 (ADR-236 D5) — ce que C-35 rend au champ y entre : une assembly qui a ses régions reçoit l'impact, une autre, rien
    /// et sans bruit.
    #[test]
    fn t1372_les_impacts_du_dommage_entrent_au_champ() {
        use ax_det::{ImpactCodes, QuantizedImpact};
        let settings = DeformSettings {
            enabled: true,
            max_bytes: 1 << 20,
            max_assembly_bytes: 1 << 18,
            max_deformed: 8,
            max_residuals: 16,
            elastic_release_s: 5.0,
            tear: false,
            tear_max_share: 0.08,
            shown: false,
            record: false,
        };
        let mut deform = Deformation::new(settings, 16);
        deform.set_materials(&table(2.5e8));
        let source = Arc::new(DefinitionRegions {
            compiled: Arc::new(regions(&[node(NONE_U32, 0, 0), node(0, 1, 1)])),
            owners: vec![(0, 0), (1, 0)],
            bodies: vec![NONE_U32; 2],
            rigid: vec![false; 2],
        });
        deform
            .declare_definition(Handle::new(0, 1), 77, &source, Clock::Simulation)
            .expect("régions");
        // Un flottant compact est les 24 bits hauts d'un `f32` positif.
        let compact = |value: f32| value.to_bits() >> 8;
        let impact = QuantizedImpact::from_codes(ImpactCodes {
            seq: 1,
            region: 0,
            flags: 0,
            author: 0,
            point: [0, 0, 512],
            normal: [0, 0],
            shear: 0,
            tangent: [0, 0],
            deform_energy: compact(1.0e4),
            stress: compact(1.0e8),
            indenter_radius: compact(0.05),
            contact_area: compact(0.01),
        })
        .expect("impact sain");
        let handed = |index: u32| ax_physics::DeformImpact {
            assembly: Handle::new(index, 1),
            part: 0,
            impact,
        };
        assert_eq!(deform.queue_damage(&[handed(0)]), 1);
        assert_eq!(deform.queue_damage(&[handed(5)]), 0, "sans champ, rien");
        assert_eq!(
            deform.store.stats().refused,
            0,
            "et rien n'est compté refusé"
        );
    }
}
