//! La déformation dans la session (C-42, IF-04, ADR-237) : ce que les commandes, les tampons et le pool de jobs disent au
//! magasin de champs.

use ax_deform::{
    Clock, DeformDefinition, DeformLevel, DeformMaterial, DeformSettings, DeformStats, DeformStore,
    Pool, RegionDef, RegionError, Sample,
};
use ax_det::DentMaterial;
use ax_jobs::JobSystem;
use ax_model::dm::commands::{
    deform_regions_flags, DeformSample, ObserveDeform, SetDeformLevel, SetDeformRegions,
    SetPhysicsMaterials,
};
use ax_model::dm::deform::DeformBlock;
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::DeformRegionDesc;
use ax_model::dm::physics::PhysicsMaterial;
use ax_telemetry::{MetricId, Telemetry, TelemetryBuilder};
use std::sync::Arc;
use std::time::Duration;

/// Impacts d'un bloc au plus : ceux d'une assembly sur un tick. Le même plafond que sa file.
const MAX_BLOCK_IMPACTS: usize = ax_deform::store::MAX_QUEUE;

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

/// La déformation d'une session.
#[derive(Debug)]
pub(crate) struct Deformation {
    pub(crate) store: DeformStore,
    materials: Vec<DeformMaterial>,
    /// `render.max_deform_pages_per_frame` : pages écrites par appel au plus. Le reste attend le suivant.
    max_pages: usize,
    /// Commandes de régions refusées.
    refused_regions: u64,
    /// Blocs d'impacts refusés (R-1693).
    refused_blocks: u64,
}

impl Deformation {
    pub(crate) fn new(settings: DeformSettings, max_pages: usize) -> Self {
        Self {
            store: DeformStore::new(settings),
            materials: Vec::new(),
            max_pages,
            refused_regions: 0,
            refused_blocks: 0,
        }
    }

    /// Retient la table des matériaux de la session. Les régions déjà données gardent leur loi : la changer sous un champ
    /// ferait diverger deux côtés qui ne la reçoivent pas au même tick.
    pub(crate) fn set_materials(&mut self, payload: &[u8]) {
        self.materials = payload
            .get(SetPhysicsMaterials::BYTES..)
            .unwrap_or(&[])
            .chunks_exact(PhysicsMaterial::BYTES)
            .filter_map(PhysicsMaterial::read_le)
            .map(|entry| material(&entry))
            .collect();
    }

    /// Applique un `SET_DEFORM_REGIONS`.
    pub(crate) fn set_regions(&mut self, payload: &[u8]) -> Result<(), RegionsError> {
        let parsed = self.parse_regions(payload);
        if parsed.is_err() {
            self.refused_regions += 1;
        }
        let (handle, definition, clock) = parsed?;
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
        if payload.len() as u64 != expected || flags & !deform_regions_flags::ALL != 0 {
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
            let start = desc.anchor_mask_offset as usize;
            let mask = start
                .checked_add(desc.node_count.div_ceil(8) as usize)
                .and_then(|end| anchors.get(start..end))
                .ok_or(RegionsError::Region(rank, RegionError::Anchors))?;
            built.push(
                RegionDef::new(&desc, material, mask)
                    .and_then(|region| region.with_samples(core::mem::take(&mut by_region[rank])))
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
    totals: [MetricId; 12],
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
            "refused_regions",
            "refused_blocks",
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
            deform.refused_regions,
            deform.refused_blocks,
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
