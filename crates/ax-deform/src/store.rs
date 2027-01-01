//! Les champs de toutes les assemblies d'un côté : leurs impacts en attente, leurs budgets, leurs pages à montrer.
//!
//! ```text
//! queue() ──> file par assembly ──step()──> tâches (parallèles par assembly) ──> pages de l'arène DEFORM
//!                                                                                  │
//!                          write_pages() : DEFORM_OUT <── vue du niveau courant <───┘
//! ```
//!
//! Une assembly intacte n'est ici qu'une définition partagée et un rang : aucune page, aucun pas (INV-16).

use crate::level::{bucket, effective_res, DeformLevel, View};
use crate::pages::{
    residual_bytes, vector_bytes, PlasticLayer, TornLayer, WideLayer, PLASTIC_PER_PAGE,
    WIDE_PER_PAGE,
};
use crate::region::{DeformDefinition, RegionDef};
use crate::snapshot::{self, RegionBlob, RestoreReport, SnapshotError};
use crate::task::{keep_strongest, Runner, Task, Transients};
use crate::tear::{mask_bytes, mend, separation, torn_count};
use ax_det::dent::{cell_nodes, cell_state, settle};
use ax_det::{dequantize_i8, digest_field, quantize_i8, QuantizedImpact, Step3};
use ax_mem::{ArenaClass, ArenaCounter, PageArena, DEFORM_PAGE_BYTES};
use ax_model::dm::deform::{
    field_flags, residual_flags, DeformFieldHeader, DeformLayer, DeformPage, ResidualEntry,
    PAGE_NODES,
};
use ax_model::dm::handle::Handle;
use ax_net::digest::RegionDigest;
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::sync::Arc;
use std::time::{Duration, Instant};

/// Ticks qu'un impact attend au plus quand le budget de temps manque ; au-delà il passe devant le budget (14.11).
pub const MAX_WAIT: u64 = 4;

/// Impacts en attente d'une assembly au plus. Au-delà ils se refusent et se comptent.
pub const MAX_QUEUE: usize = 4096;

/// Tours qu'un vidage de file fait au plus : un tour prend toute la file, la borne ne sert qu'à ne jamais boucler.
const MAX_FLUSH_ROUNDS: usize = 64;

/// Pages plastiques d'une région au plus.
const PLASTIC_PAGES: usize = 16;

/// Ce que la configuration impose au champ.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformSettings {
    /// `deformation.enabled`.
    pub enabled: bool,
    /// `budgets.deform_mem_bytes`.
    pub max_bytes: usize,
    /// `deformation.max_field_bytes_per_assembly`.
    pub max_assembly_bytes: usize,
    /// `budgets.max_deformed_assemblies`.
    pub max_deformed: usize,
    /// `deformation.max_residual_vertices`.
    pub max_residuals: usize,
    /// `deformation.elastic_release_s`.
    pub elastic_release_s: f32,
    /// `deformation.tear_enabled` (R-1280). Éteint, un dépassement de la rupture devient un signal (R-1283).
    pub tear: bool,
    /// `deformation.tear_max_cells_per_region` : part des cellules au-delà de laquelle une région est rompue (R-1282).
    pub tear_max_share: f32,
    /// Ce côté affiche : il tient l'élastique et les résidus, et prépare des pages. Faux au serveur, que personne ne
    /// regarde.
    pub shown: bool,
    /// Retient les impacts que le pas de simulation applique, pour les envoyer ([`DeformStore::take_applied`]). Un rejeu, qui les a
    /// reçus, n'en retient jamais.
    pub record: bool,
}

/// Qui fait avancer le temps d'une assembly.
///
/// Un client distant tient deux mondes : celui qu'il prédit et celui que le serveur lui raconte. Sans cette marque, un même
/// tick ferait avancer deux fois le retour élastique d'un champ.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Clock {
    /// Le pas de simulation : le serveur, et la partie en solo.
    #[default]
    Simulation,
    /// Le rejeu des impacts reçus : le client d'un serveur distant.
    Replay,
}

/// L'exécution sur le thread de l'appelant.
#[derive(Debug, Clone, Copy, Default)]
pub struct Serial;

impl Runner for Serial {
    fn width(&self) -> usize {
        1
    }

    fn run(&self, tasks: &mut Vec<Task>) {
        for task in tasks {
            task.execute();
        }
    }
}

/// Ce que le rendu tient d'un champ depuis la dernière écriture : ce qui n'est plus au champ doit s'effacer là-bas aussi, à
/// tout niveau et même s'il a dormi entre-temps.
#[derive(Debug, Default, Clone, Copy)]
struct Shown {
    /// La résolution de la dernière vue écrite.
    res: Option<[u8; 3]>,
    /// Une bosse y est.
    plastic: bool,
    /// Un rebond y est.
    elastic: bool,
    /// Ses résidus : s'il en reste moins, les places libérées s'effacent.
    residuals: usize,
}

impl Shown {
    const fn any(self) -> bool {
        self.plastic || self.elastic || self.residuals > 0
    }
}

/// Un champ alloué.
#[derive(Debug, Default)]
struct Field {
    plastic: PlasticLayer,
    elastic: WideLayer,
    velocity: WideLayer,
    residual: WideLayer,
    /// Cellules déchirées, hors du plastique et de son empreinte.
    torn: TornLayer,
    /// Énergie au-delà de la rupture que rien n'a encore signalée, et sa contrainte de pointe.
    excess: f32,
    peak: f32,
    residual_count: usize,
    shown: Shown,
    dirty_slabs: u32,
    version: u32,
    energy: f32,
    max_strain: f32,
    flags: u32,
    last_seq: u32,
    /// Secondes depuis le dernier impact.
    quiet: f32,
    elastic_live: bool,
    /// Pages de la vue à écrire, une par bit, par couche.
    pending: [u16; 3],
}

impl Field {
    fn transient_pages(&self) -> usize {
        self.elastic.held() + self.velocity.held() + self.residual.held()
    }

    fn release_transients(&mut self, arena: &mut PageArena) {
        // Ce qui était montré doit s'effacer à l'écran aussi, même si le champ l'a déjà perdu en dormant.
        if self.elastic.held() > 0 {
            self.pending[DeformLayer::Elastic as usize] = u16::MAX;
        }
        if self.residual_count > 0 || self.shown.residuals > 0 {
            self.pending[DeformLayer::Residual as usize] = u16::MAX;
        }
        self.elastic.release(arena);
        self.velocity.release(arena);
        self.residual.release(arena);
        self.residual_count = 0;
        self.elastic_live = false;
        self.flags &= !field_flags::HAS_RESIDUAL;
    }

    fn set_flag(&mut self, flag: u32, on: bool) {
        self.flags = if on {
            self.flags | flag
        } else {
            self.flags & !flag
        };
    }

    /// Marque les pages de la vue qui couvrent des tranches modifiées (R-1293).
    fn mark_plastic(&mut self, region: &RegionDef, level: DeformLevel, slabs: u32) {
        let from = region.lattice.res();
        let Some(to) = effective_res(from, level) else {
            return;
        };
        let slab = usize::from(to[0]) * usize::from(to[1]);
        for z in (0..usize::from(from[2])).filter(|z| slabs >> z & 1 == 1) {
            let first = bucket(z, from[2], to[2]) * slab;
            for page in first / PAGE_NODES..=(first + slab - 1) / PAGE_NODES {
                self.pending[DeformLayer::Plastic as usize] |= 1 << page;
            }
        }
    }

    /// Un écart de fente se montre par la couche des résidus : ce qui le change la réécrit.
    fn mark_gaps(&mut self) {
        self.pending[DeformLayer::Residual as usize] = u16::MAX;
    }

    fn pages(&self) -> usize {
        self.plastic.held() + self.torn.held() + self.transient_pages()
    }

    fn release(&mut self, arena: &mut PageArena) {
        self.release_transients(arena);
        self.plastic.release(arena);
        self.torn.release(arena);
    }
}

/// Ce qu'un champ endormi garde hors de l'arène, à côté de son instantané.
#[derive(Debug)]
struct Kept {
    region: u16,
    excess: f32,
    peak: f32,
    energy: f32,
    max_strain: f32,
    version: u32,
    last_seq: u32,
    pending: [u16; 3],
    shown: Shown,
}

#[derive(Debug)]
struct Dormant {
    blob: Vec<u8>,
    kept: Vec<Kept>,
}

#[derive(Debug)]
struct Assembly {
    definition: Arc<DeformDefinition>,
    clock: Clock,
    /// Se déchire-t-elle, quand ce n'est pas le réglage d'ici qui le dit.
    tears: Option<bool>,
    level: Option<DeformLevel>,
    /// Dernier tick où elle a été vue ou frappée, et sa distance d'alors.
    seen: u64,
    distance: f32,
    queue: VecDeque<QuantizedImpact>,
    waiting_since: u64,
    /// Temps que son retour élastique n'a pas encore reçu.
    owed: f32,
    fields: Vec<Option<Box<Field>>>,
    dormant: Option<Dormant>,
    /// Déjà inscrite dans [`DeformStore::take_moved`].
    moved: bool,
}

impl Assembly {
    fn deformed(&self) -> bool {
        self.dormant.is_some() || self.fields.iter().any(Option::is_some)
    }

    fn field(&self, region: usize) -> Option<&Field> {
        self.fields.get(region)?.as_deref()
    }

    fn field_mut(&mut self, region: usize) -> Option<&mut Field> {
        self.fields.get_mut(region)?.as_deref_mut()
    }

    fn pages(&self) -> usize {
        self.fields.iter().flatten().map(|f| f.pages()).sum()
    }
}

/// Compteurs depuis l'ouverture.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct DeformStats {
    /// Impacts appliqués.
    pub applied: u64,
    /// Impacts déjà dans le champ, reçus par un instantané (R-1676).
    pub stale: u64,
    /// Refusés : aucune région ne leur répond, déformation coupée ou file pleine.
    pub refused: u64,
    /// Refusés faute de mémoire (`E-8001`).
    pub refused_memory: u64,
    /// Refusés parce que trop d'assemblies portent déjà un champ.
    pub refused_count: u64,
    /// Cellules retournées puis corrigées, plastiques et élastiques.
    pub inverted_cells: u64,
    /// Fois où une assembly a attendu le tick suivant, budget de temps épuisé.
    pub deferred: u64,
    /// Champs dont l'élastique, les vitesses ou les résidus ont été rendus faute de place.
    pub compacted: u64,
    /// Champs endormis faute de place.
    pub evicted: u64,
    /// Champs réveillés.
    pub woken: u64,
    /// Cellules déchirées.
    pub torn_cells: u64,
    /// Ruptures signalées ([`Rupture`]).
    pub ruptures: u64,
}

/// Pourquoi une région a cédé.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RuptureCause {
    /// Trop de ses cellules sont déchirées (R-1282).
    Torn,
    /// La rupture est dépassée et la région ne se déchire pas (R-1283).
    Overload,
}

/// Une région qui a cédé : ce que la PARTIE 15 lit pour rompre une liaison ou user une part.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Rupture {
    /// L'assembly.
    pub assembly: Handle,
    /// La région.
    pub region: u16,
    /// Sa part.
    pub part: u16,
    /// Pourquoi.
    pub cause: RuptureCause,
    /// Ses cellules déchirées.
    pub torn: u32,
    /// Ses cellules.
    pub cells: u32,
    /// Énergie au-delà de la rupture depuis le signal précédent, en joules.
    pub energy: f32,
    /// La plus haute contrainte depuis le signal précédent, en pascals.
    pub stress: f32,
}

/// Ce qu'un pas a fait.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct StepReport {
    /// Assemblies traitées.
    pub assemblies: u32,
    /// Impacts appliqués.
    pub impacts: u32,
    /// Nœuds que les tâches ont parcourus.
    pub nodes: u64,
    /// Assemblies reportées.
    pub deferred: u32,
}

/// L'état d'une région, tel que les métriques et les outils le lisent.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RegionInfo {
    /// L'en-tête de DM-12 ; ses positions sont celles d'un champ sans page manquante.
    pub header: DeformFieldHeader,
    /// Pages de l'arène tenues.
    pub pages: usize,
    /// Plus grand déplacement plastique, en mètres.
    pub max_plastic: f32,
    /// Cellules déchirées.
    pub torn: u32,
    /// Elles dépassent la part admise (R-1282).
    pub ruptured: bool,
}

/// Ce qui empêche une réparation.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RepairError {
    /// Assembly inconnue.
    Unknown,
    /// Une part hors de `]0, 1]`.
    Amount,
    /// La mémoire manque pour réveiller le champ (`E-8001`).
    Memory,
}

/// Les champs d'un côté.
#[derive(Debug)]
pub struct DeformStore {
    settings: DeformSettings,
    level: DeformLevel,
    arena: PageArena,
    assemblies: Roster,
    /// Celles qui ont du travail : un impact en attente, un élastique vivant, un champ nul à rendre.
    active: BTreeSet<(u32, u32)>,
    /// Celles qui ont des pages à écrire.
    showing: BTreeSet<(u32, u32)>,
    /// Où l'écriture des pages reprend.
    cursor: Option<(u32, u32)>,
    deformed: usize,
    tick: u64,
    idle: Vec<Task>,
    round: Vec<Task>,
    members: Vec<(u32, u32)>,
    order: Vec<(bool, u64, (u32, u32))>,
    scratch: Scratch,
    applied: Vec<(Handle, QuantizedImpact)>,
    /// Ruptures que personne n'a encore lues, une par région au plus, par assembly puis région.
    ruptures: Vec<Rupture>,
    /// Celles dont le plastique a changé depuis la dernière lecture.
    moved: Vec<Handle>,
    stats: DeformStats,
    dormant_bytes: usize,
    /// Assemblies dont tout le champ dort dans un instantané : elles ne comptent pas pour `max_deformed` (ADR-241 D8).
    dormant_assemblies: usize,
    /// Assemblies au repos physique : elles ne comptent pas non plus (ADR-241 D8).
    quiet: Vec<(u32, u32)>,
}

#[derive(Debug, Default)]
struct Scratch {
    plastic: Vec<Step3>,
    before: Vec<Step3>,
    elastic: Vec<[f32; 3]>,
    residual: Vec<ResidualEntry>,
    merged: Vec<ResidualEntry>,
    torn: Vec<u8>,
    view: View,
    page: Vec<u8>,
}

impl Scratch {
    /// Ajoute aux résidus l'écart des sommets dont la cellule est déchirée (R-1281).
    fn add_gaps(&mut self, region: &RegionDef, cap: usize) {
        let step = region.law.step();
        self.merged.clear();
        // Un sommet de plus par page ferait sinon grandir la liste en pleine boucle (R-1290).
        self.merged.reserve(region.samples.len());
        let mut old = self.residual.iter().peekable();
        for sample in &region.samples {
            let mut entry = ResidualEntry {
                vertex_index: sample.vertex,
                disp: [0; 3],
                flags: 0,
            };
            if let Some(found) = old.next_if(|e| e.vertex_index == sample.vertex) {
                entry = *found;
            }
            if let Some(gap) = separation(region, &self.plastic, &self.torn, sample.position) {
                for (d, g) in entry.disp.iter_mut().zip(gap) {
                    *d = quantize_i8(dequantize_i8(*d, step) + g, step);
                }
                // Le sommet d'une cellule déchirée le dit, même quand l'écart arrondi s'annule : le bord garde son matériau.
                entry.flags |= residual_flags::TORN;
            }
            if entry.is_real() {
                self.merged.push(entry);
            }
        }
        keep_strongest(&mut self.merged, cap);
        core::mem::swap(&mut self.residual, &mut self.merged);
    }
}

/// Recoud les champs de toutes les tuiles. Un propriétaire a un rang plus petit et n'emprunte pas le nœud qu'il prête : l'ordre des
/// rangs suffit.
fn stitch_all(definition: &DeformDefinition, fields: &mut [Vec<Step3>]) {
    for rank in 1..fields.len() {
        let (owners, rest) = fields.split_at_mut(rank);
        let owner = |r: usize, n: usize| owners[r].get(n).copied().unwrap_or_default();
        let nodes = &mut rest[0];
        if nodes.is_empty() {
            if !definition.borrows(rank, owner) {
                continue;
            }
            nodes.resize(definition.regions()[rank].lattice.node_count(), [0; 3]);
        }
        definition.stitch(rank, nodes, owner);
    }
}

/// Pages qu'une région d'instantané peut prendre.
fn blob_pages(blob: &RegionBlob) -> usize {
    blob.nodes.len().div_ceil(PLASTIC_PER_PAGE) + usize::from(!blob.torn.is_empty())
}

fn key(handle: Handle) -> (u32, u32) {
    (handle.index, handle.generation)
}

/// Le pas plastique d'un nœud, zéro sans champ.
fn step_of(fields: &[Option<Box<Field>>], arena: &PageArena, region: usize, node: usize) -> Step3 {
    let field = fields.get(region).and_then(Option::as_deref);
    field.map_or([0; 3], |field| field.plastic.step_at(arena, node))
}

impl DeformStore {
    /// Ouvre un magasin vide : aucune page n'est prise.
    #[must_use]
    pub fn new(settings: DeformSettings) -> Self {
        Self {
            settings,
            level: DeformLevel::default(),
            arena: PageArena::new(ArenaClass::Deform, DEFORM_PAGE_BYTES, settings.max_bytes),
            assemblies: Roster::default(),
            active: BTreeSet::new(),
            showing: BTreeSet::new(),
            cursor: None,
            deformed: 0,
            tick: 0,
            idle: Vec::new(),
            round: Vec::new(),
            members: Vec::new(),
            order: Vec::new(),
            scratch: Scratch::default(),
            applied: Vec::new(),
            ruptures: Vec::new(),
            moved: Vec::new(),
            stats: DeformStats::default(),
            dormant_bytes: 0,
            dormant_assemblies: 0,
            quiet: Vec::new(),
        }
    }

    /// Déclare une assembly et ses régions. La redéclarer remplace tout, champ compris.
    pub fn declare(&mut self, handle: Handle, definition: Arc<DeformDefinition>, clock: Clock) {
        self.forget(handle);
        let assembly = Assembly {
            definition,
            clock,
            tears: None,
            level: None,
            seen: self.tick,
            distance: 0.0,
            queue: VecDeque::new(),
            waiting_since: 0,
            owed: 0.0,
            fields: Vec::new(),
            dormant: None,
            // Redéclarée, elle a peut-être perdu un champ que sa collision suit.
            moved: true,
        };
        self.moved.push(handle);
        self.assemblies.insert(key(handle), assembly);
    }

    /// Dit si une assembly se déchire, à la place du réglage de ce côté : un client suit celui de son serveur. Faux si elle est
    /// inconnue.
    pub fn set_tears(&mut self, handle: Handle, tears: bool) -> bool {
        let assembly = self.assemblies.get_mut(key(handle));
        assembly.map(|a| a.tears = Some(tears)).is_some()
    }

    /// Oublie une assembly et rend toutes ses pages. Faux si elle n'était pas déclarée.
    pub fn forget(&mut self, handle: Handle) -> bool {
        let key = key(handle);
        let Some(mut assembly) = self.assemblies.remove(key) else {
            return false;
        };
        if assembly.deformed() {
            self.deformed -= 1;
        }
        for field in assembly.fields.iter_mut().flatten() {
            field.release(&mut self.arena);
        }
        if let Some(dormant) = assembly.dormant {
            self.dormant_bytes -= dormant.blob.len();
            self.dormant_assemblies -= 1;
        }
        self.active.remove(&key);
        self.showing.remove(&key);
        self.ruptures.retain(|r| r.assembly != handle);
        true
    }

    /// Régions d'une assembly ; `None` si elle est inconnue.
    #[must_use]
    pub fn region_count(&self, handle: Handle) -> Option<u16> {
        Some(self.assemblies.get(key(handle))?.definition.region_count())
    }

    /// Assemblies déclarées.
    #[must_use]
    pub fn declared(&self) -> usize {
        self.assemblies.0.len()
    }

    /// Règle le niveau de toutes les assemblies qui n'ont pas le leur.
    pub fn set_level(&mut self, level: DeformLevel) {
        if self.level == level {
            return;
        }
        let keys: Vec<_> = self
            .assemblies
            .iter()
            .filter(|(_, a)| a.level.is_none())
            .map(|(k, _)| k)
            .collect();
        for key in keys {
            self.relevel(key, self.level, level);
        }
        self.level = level;
    }

    /// Règle le niveau d'une assembly (R-1230) ; `None` : celui de toutes. Faux si elle est inconnue.
    pub fn set_assembly_level(&mut self, handle: Handle, level: Option<DeformLevel>) -> bool {
        let key = key(handle);
        let Some(assembly) = self.assemblies.get_mut(key) else {
            return false;
        };
        let from = assembly.level.unwrap_or(self.level);
        assembly.level = level;
        self.relevel(key, from, level.unwrap_or(self.level));
        true
    }

    /// Le niveau auquel une assembly se tient, le sien ou celui de toutes ; `None` si elle est inconnue.
    #[must_use]
    pub fn level_of(&self, handle: Handle) -> Option<DeformLevel> {
        let assembly = self.assemblies.get(key(handle))?;
        Some(assembly.level.unwrap_or(self.level))
    }

    /// Passe une assembly d'un niveau à l'autre : les couches que le nouveau n'a pas se rendent, la vue se refait. Le
    /// plastique ne bouge pas (R-1231).
    fn relevel(&mut self, key: (u32, u32), from: DeformLevel, to: DeformLevel) {
        if from == to || !self.settings.shown {
            return;
        }
        let assembly = self.assemblies.get_mut(key).expect("assembly connue");
        for field in assembly.fields.iter_mut().flatten() {
            if !to.elastic() {
                field.elastic.release(&mut self.arena);
                field.elastic_live = false;
            }
            if !to.springs() {
                field.velocity.release(&mut self.arena);
            }
            if !to.residual() {
                field.residual.release(&mut self.arena);
                field.residual_count = 0;
                field.flags &= !field_flags::HAS_RESIDUAL;
            }
            field.pending = [u16::MAX; 3];
        }
        if let Some(dormant) = &mut assembly.dormant {
            for kept in &mut dormant.kept {
                kept.pending = [u16::MAX; 3];
            }
        }
        if assembly.deformed() {
            self.showing.insert(key);
        }
    }

    /// Dit qu'une assembly est vue, et à quelle distance : c'est l'ordre dans lequel les champs se rendent quand la place
    /// manque (R-481). Faux si elle est inconnue.
    pub fn observe(&mut self, handle: Handle, distance: f32) -> bool {
        let tick = self.tick;
        self.assemblies.get_mut(key(handle)).is_some_and(|a| {
            a.seen = tick;
            a.distance = if distance >= 0.0 { distance } else { f32::MAX };
            true
        })
    }

    /// `deformation.enabled` : ce côté creuse ses champs.
    #[must_use]
    pub const fn enabled(&self) -> bool {
        self.settings.enabled
    }

    /// Met un impact arrondi en attente. Faux s'il est refusé : assembly ou région inconnue, déformation coupée, file
    /// pleine ; le refus se compte. Faux aussi, sans être compté, pour une région rigide ([`RegionDef::held`]) : rien à y creuser.
    ///
    /// [`RegionDef::held`]: crate::RegionDef::held
    pub fn queue(&mut self, handle: Handle, impact: QuantizedImpact) -> bool {
        let key = key(handle);
        let rigid = self.assemblies.get(key).is_some_and(|assembly| {
            let struck = usize::from(impact.codes().region);
            assembly
                .definition
                .regions()
                .get(struck)
                .is_some_and(|r| r.held())
        });
        if rigid {
            return false;
        }
        let tick = self.tick;
        let enabled = self.settings.enabled;
        let queued = self.assemblies.get_mut(key).is_some_and(|assembly| {
            if !enabled
                || impact.codes().region >= assembly.definition.region_count()
                || assembly.queue.len() >= MAX_QUEUE
            {
                return false;
            }
            if assembly.queue.is_empty() {
                assembly.waiting_since = tick;
            }
            assembly.queue.push_back(impact);
            true
        });
        if queued {
            self.active.insert(key);
        } else {
            self.stats.refused += 1;
        }
        queued
    }

    /// Met un impact en attente sur sa région, sur les tuiles de sa pièce **et sur les pièces d'à côté** que sa portée atteint
    /// ([`DeformDefinition::copies`], ADR-245 D7, A415). Chaque copie garde le rang `seq` de l'impact : c'est celui de
    /// l'impact, car chaque champ compte les siens (`seq` plus grand que le dernier du champ), et deux copies ne sont jamais
    /// dans le même. Rend le nombre de copies mises en attente ; `0` pour une assembly inconnue ou un impact refusé.
    pub fn queue_tiled(&mut self, handle: Handle, impact: QuantizedImpact) -> usize {
        let Some(definition) = self
            .assemblies
            .get(key(handle))
            .map(|assembly| Arc::clone(&assembly.definition))
        else {
            return 0;
        };
        let copies = definition.copies(&impact);
        if copies.is_empty() {
            // Une région hors de la table : le refus se compte, comme pour tout impact. Une pièce rigide n'en compte pas.
            return usize::from(self.queue(handle, impact));
        }
        copies
            .into_iter()
            .filter(|copy| self.queue(handle, *copy))
            .count()
    }

    /// Un pas des assemblies de `clock` : applique les impacts en attente, puis avance le retour élastique de `dt` secondes.
    ///
    /// `budget` borne le temps : une fois épuisé, les assemblies restantes attendent, [`MAX_WAIT`] pas au plus. Ce qui
    /// attend ne change pas le résultat : chaque assembly applique ses impacts dans leur ordre. `dt` nul n'avance que les
    /// impacts.
    pub fn step(
        &mut self,
        clock: Clock,
        dt: f32,
        budget: Option<Duration>,
        runner: &dyn Runner,
    ) -> StepReport {
        let mut report = StepReport::default();
        self.tick += 1;
        if self.active.is_empty() {
            return report;
        }
        let start = Instant::now();
        self.order.clear();
        for key in &self.active {
            let assembly = self
                .assemblies
                .get_mut(*key)
                .expect("assembly active connue");
            if assembly.clock != clock {
                continue;
            }
            assembly.owed += dt;
            let idle = assembly.queue.is_empty();
            if idle && assembly.owed <= 0.0 {
                continue;
            }
            // Les impacts d'abord, le plus ancien en tête ; puis les retours élastiques, le plus en retard en tête.
            let rank = if idle {
                u64::MAX - u64::from(assembly.owed.to_bits())
            } else {
                assembly.waiting_since
            };
            self.order.push((idle, rank, *key));
        }
        self.order.sort_unstable();
        let width = runner.width().max(1);
        let mut at = 0;
        while at < self.order.len() {
            let late = budget.is_some_and(|b| at > 0 && start.elapsed() >= b);
            if late {
                let (idle, since, _) = self.order[at];
                if idle || self.tick.saturating_sub(since) <= MAX_WAIT {
                    report.deferred = (self.order.len() - at) as u32;
                    self.stats.deferred += u64::from(report.deferred);
                    break;
                }
            }
            let end = (at + width).min(self.order.len());
            self.members.clear();
            self.members
                .extend(self.order[at..end].iter().map(|(_, _, key)| *key));
            at = end;
            self.run_round(runner, &mut report);
        }
        report
    }

    fn run_round(&mut self, runner: &dyn Runner, report: &mut StepReport) {
        let members = core::mem::take(&mut self.members);
        let mut round = core::mem::take(&mut self.round);
        let mut reserved = 0;
        for key in &members {
            let mut task = self.idle.pop().unwrap_or_default();
            let mut assembly = self.lift(*key).expect("assembly active connue");
            reserved += self.prepare(*key, &mut assembly, &members, reserved, &mut task);
            self.assemblies.insert_back(*key, assembly);
            for work in &task.work[..task.used] {
                report.impacts += work.impacts.len() as u32;
                report.nodes += work.plastic.len() as u64;
            }
            round.push(task);
        }
        runner.run(&mut round);
        assert_eq!(round.len(), members.len(), "une tâche a été perdue");
        for (key, mut task) in members.iter().zip(round.drain(..)) {
            let mut assembly = self.lift(*key).expect("assembly active connue");
            self.absorb(*key, &mut assembly, &mut task);
            self.assemblies.insert_back(*key, assembly);
            report.assemblies += 1;
            self.idle.push(task);
        }
        self.round = round;
        self.members = members;
    }

    fn lift(&mut self, key: (u32, u32)) -> Option<Box<Assembly>> {
        self.assemblies.lift(key)
    }

    /// Prépare la tâche d'une assembly et rend les pages qu'elle pourra prendre. Un impact sans place se refuse ici, avant
    /// d'avoir rien changé.
    fn prepare(
        &mut self,
        key: (u32, u32),
        assembly: &mut Assembly,
        pinned: &[(u32, u32)],
        reserved: usize,
        task: &mut Task,
    ) -> usize {
        task.used = 0;
        task.definition = Some(Arc::clone(&assembly.definition));
        task.dt = core::mem::take(&mut assembly.owed);
        let level = assembly.level.unwrap_or(self.level);
        if !assembly.queue.is_empty() {
            assembly.seen = self.tick;
            let count = assembly.queue.len() as u64;
            if !assembly.deformed() && self.awake() >= self.settings.max_deformed {
                self.stats.refused_count += count;
                assembly.queue.clear();
            } else if !self.wake(assembly, pinned, reserved) {
                self.stats.refused_memory += count;
                assembly.queue.clear();
            }
        }
        let definition = Arc::clone(&assembly.definition);
        let share = residual_share(&self.settings, &definition);
        let mut taken = 0;
        for (rank, region) in definition.regions().iter().enumerate() {
            let hit = assembly
                .queue
                .iter()
                .any(|i| usize::from(i.codes().region) == rank);
            let live = assembly
                .field(rank)
                .is_some_and(|f| task.dt > 0.0 && f.elastic_live);
            if !hit && !live {
                continue;
            }
            let mut transients = if self.settings.shown {
                Transients {
                    elastic: level.elastic(),
                    springs: level.springs(),
                    residual: level.residual() && !region.samples.is_empty(),
                }
            } else {
                Transients::default()
            };
            let cap = residual_cap(share, region);
            let tears = assembly.tears.unwrap_or(self.settings.tear) && region.tearable();
            let base_seq = assembly.field(rank).map_or(0, |f| f.last_seq);
            let work = task.next();
            work.region = rank;
            work.base_seq = base_seq;
            let mut last = base_seq;
            for impact in &assembly.queue {
                if usize::from(impact.codes().region) == rank {
                    if impact.codes().seq > last {
                        last = impact.codes().seq;
                        work.impacts.push(impact.kernel());
                    } else {
                        self.stats.stale += 1;
                    }
                }
            }
            if work.impacts.is_empty() && !live {
                task.used -= 1;
                continue;
            }
            let count = work.impacts.len() as u64;
            let mut wanted = missing_pages(assembly.field(rank), region, transients, cap, tears);
            if !self.fit_assembly(assembly, rank, wanted, task)
                || !self.make_room(pinned, reserved + taken + wanted)
            {
                // Sans place pour le transitoire, la bosse compte plus que son rebond.
                if let Some(field) = assembly.field_mut(rank) {
                    field.release_transients(&mut self.arena);
                }
                self.stats.compacted += 1;
                transients = Transients::default();
                wanted = missing_pages(assembly.field(rank), region, transients, cap, tears);
                if count == 0 || !self.make_room(pinned, reserved + taken + wanted) {
                    self.stats.refused_memory += count;
                    task.used -= 1;
                    continue;
                }
            }
            taken += wanted;
            self.stats.applied += count;
            if assembly.field(rank).is_none() {
                self.deformed += usize::from(!assembly.deformed());
                assembly
                    .fields
                    .resize_with(definition.regions().len(), || None);
                assembly.fields[rank] = Some(Box::default());
            }
            let field = assembly.field_mut(rank).expect("champ créé");
            if count > 0 {
                field.quiet = 0.0;
                field.last_seq = last;
            }
            let nodes = region.lattice.node_count();
            let work = task.work[..task.used].last_mut().expect("travail préparé");
            work.transients = transients;
            work.residual_cap = cap;
            work.dt = task.dt;
            work.remaining = self.settings.elastic_release_s - field.quiet;
            work.plastic.resize(nodes, [0; 3]);
            field.plastic.load_steps(&self.arena, &mut work.plastic);
            work.elastic
                .resize(if transients.elastic { nodes } else { 0 }, [0.0; 3]);
            field.elastic.load_vectors(&self.arena, &mut work.elastic);
            work.velocity
                .resize(if transients.springs { nodes } else { 0 }, [0.0; 3]);
            field.velocity.load_vectors(&self.arena, &mut work.velocity);
            let mask = if tears {
                mask_bytes(region.lattice.res())
            } else {
                0
            };
            work.torn.resize(mask, 0);
            field.torn.load_mask(&self.arena, &mut work.torn);
            if transients.residual {
                // Un sommet de plus touché chaque tick ferait sinon grandir la liste en pleine boucle (R-1290).
                work.reserve_residuals(region.samples.len());
                field.residual.load_residuals(
                    &self.arena,
                    field.residual_count,
                    &mut work.residual,
                );
            }
        }
        if self.settings.record && assembly.clock == Clock::Simulation {
            let handle = Handle::new(key.0, key.1);
            for impact in &assembly.queue {
                let codes = impact.codes();
                let kept = task.work[..task.used].iter().any(|w| {
                    w.region == usize::from(codes.region)
                        && !w.impacts.is_empty()
                        && codes.seq > w.base_seq
                });
                if kept {
                    self.applied.push((handle, *impact));
                }
            }
        }
        assembly.queue.clear();
        taken
    }

    /// Range le résultat d'une tâche, puis décide de ce que l'assembly garde.
    fn absorb(&mut self, key: (u32, u32), assembly: &mut Assembly, task: &mut Task) {
        let level = assembly.level.unwrap_or(self.level);
        let definition = Arc::clone(&assembly.definition);
        let mut moved = false;
        for work in &mut task.work[..task.used] {
            let region = &definition.regions()[work.region];
            let rank = work.region;
            let field = assembly.field_mut(rank).expect("champ préparé");
            const RESERVED: &str = "place réservée avant la tâche";
            if work.dirty_slabs != 0 {
                field
                    .plastic
                    .store_steps(&mut self.arena, &work.plastic)
                    .expect(RESERVED);
                field.dirty_slabs |= work.dirty_slabs;
                field.version = field.version.wrapping_add(work.plastic_changes);
                field.mark_plastic(region, level, work.dirty_slabs);
                moved = true;
            }
            field.energy += work.energy;
            field.max_strain = field.max_strain.max(work.strain);
            field.set_flag(field_flags::SATURATED, work.saturated);
            if work.transients.elastic {
                field
                    .elastic
                    .store_vectors(&mut self.arena, &work.elastic)
                    .expect(RESERVED);
                field
                    .velocity
                    .store_vectors(&mut self.arena, &work.velocity)
                    .expect(RESERVED);
                if field.elastic_live || work.elastic_live {
                    field.pending[DeformLayer::Elastic as usize] = u16::MAX;
                }
                field.elastic_live = work.elastic_live;
            }
            if work.excess.cells > 0 {
                field
                    .torn
                    .store_mask(&mut self.arena, &work.torn)
                    .expect(RESERVED);
                field.set_flag(field_flags::TORN, true);
                self.stats.torn_cells += u64::from(work.excess.cells);
            }
            if field.torn.held() > 0 && !work.impacts.is_empty() {
                field.mark_gaps();
            }
            if work.excess.energy > 0.0 {
                field.excess += work.excess.energy;
                field.peak = field.peak.max(work.excess.stress);
                let torn = torn_count(&work.torn);
                let cells = region.cell_count() as u32;
                let tears = !work.torn.is_empty();
                if !tears || torn as f32 > self.settings.tear_max_share * cells as f32 {
                    let rupture = Rupture {
                        assembly: Handle::new(key.0, key.1),
                        region: rank as u16,
                        part: region.part,
                        cause: if tears {
                            RuptureCause::Torn
                        } else {
                            RuptureCause::Overload
                        },
                        torn,
                        cells,
                        energy: core::mem::take(&mut field.excess),
                        stress: core::mem::take(&mut field.peak),
                    };
                    self.stats.ruptures += 1;
                    // Un choc plus petit que la maille peut dépasser la rupture sans rien laisser au champ : signalé, il ne
                    // rend pas rompue une région intacte (ADR-245).
                    if torn > 0 || work.plastic.iter().any(|q| *q != [0; 3]) {
                        field.set_flag(field_flags::RUPTURED, true);
                    }
                    let place = |r: &Rupture| (r.assembly.index, r.assembly.generation, r.region);
                    match self.ruptures.binary_search_by_key(&place(&rupture), place) {
                        Ok(at) => {
                            let known = &mut self.ruptures[at];
                            *known = Rupture {
                                energy: known.energy + rupture.energy,
                                stress: known.stress.max(rupture.stress),
                                ..rupture
                            };
                        }
                        Err(at) => self.ruptures.insert(at, rupture),
                    }
                }
            }
            if work.transients.residual && !work.impacts.is_empty() {
                field
                    .residual
                    .store_residuals(&mut self.arena, &work.residual)
                    .expect(RESERVED);
                field.residual_count = work.residual.len();
                field.set_flag(field_flags::HAS_RESIDUAL, field.residual_count > 0);
                field.pending[DeformLayer::Residual as usize] = u16::MAX;
            }
            self.stats.inverted_cells += u64::from(work.inverted + work.elastic_inverted);
        }
        if moved {
            for work in &task.work[..task.used] {
                if work.dirty_slabs != 0 {
                    self.mark_borrowers(assembly, work.region);
                }
            }
            self.mark_moved(key, assembly);
        }
        self.settle_assembly(key, assembly, task.dt);
    }

    /// Fait vieillir les champs, rend ceux qui sont nuls depuis assez longtemps (R-1295, R-1299), et range l'assembly
    /// parmi celles qui ont du travail ou des pages à montrer.
    fn settle_assembly(&mut self, key: (u32, u32), assembly: &mut Assembly, dt: f32) {
        let was = assembly.deformed();
        let definition = Arc::clone(&assembly.definition);
        let shown = self.settings.shown;
        let release = self.settings.elastic_release_s;
        let mut working = !assembly.queue.is_empty();
        let mut showing = false;
        for rank in 0..assembly.fields.len() {
            let (owners, rest) = assembly.fields.split_at_mut(rank);
            let slot = &mut rest[0];
            let Some(field) = slot else { continue };
            field.quiet += dt;
            // Une tuile plate qui montre la couture de sa voisine garde son champ.
            let empty = field.plastic.held() == 0
                && field.torn.held() == 0
                && !field.elastic_live
                && !(shown && definition.borrows(rank, |r, n| step_of(owners, &self.arena, r, n)));
            if empty && field.quiet >= release && field.shown.any() {
                // Vidée quand rien ne se montrait (`Q-0`) : ses zéros partent avant qu'elle soit rendue.
                field.release_transients(&mut self.arena);
                field.pending = [u16::MAX; 3];
            }
            let written = !shown || field.pending == [0; 3];
            if empty && field.quiet >= release && written {
                field.release(&mut self.arena);
                *slot = None;
                continue;
            }
            working |= field.elastic_live || empty;
            showing |= field.pending != [0; 3];
        }
        if assembly.dormant.is_none() && assembly.fields.iter().all(Option::is_none) {
            assembly.fields.clear();
        }
        if was && !assembly.deformed() {
            self.deformed -= 1;
        }
        if working {
            self.active.insert(key);
        } else {
            self.active.remove(&key);
        }
        if showing && shown {
            self.showing.insert(key);
        }
    }

    /// Tient le plafond d'une assembly (`deformation.max_field_bytes_per_assembly`) : ses plus grandes régions rendent leurs
    /// couches transitoires. Faux si cela ne suffit pas ; le plastique seul n'est jamais refusé pour ce plafond.
    fn fit_assembly(
        &mut self,
        assembly: &mut Assembly,
        rank: usize,
        wanted: usize,
        task: &Task,
    ) -> bool {
        let limit = self.settings.max_assembly_bytes / DEFORM_PAGE_BYTES;
        while assembly.pages() + wanted > limit {
            let busy = |r: usize| r == rank || task.work[..task.used].iter().any(|w| w.region == r);
            let largest = assembly
                .fields
                .iter_mut()
                .enumerate()
                .filter(|(r, _)| !busy(*r))
                .filter_map(|(r, f)| f.as_mut().map(|f| (f.transient_pages(), r, f)))
                .filter(|(pages, _, _)| *pages > 0)
                .max_by_key(|(pages, r, _)| (*pages, core::cmp::Reverse(*r)));
            let Some((_, _, field)) = largest else {
                return false;
            };
            field.release_transients(&mut self.arena);
            self.stats.compacted += 1;
        }
        true
    }

    fn free_pages(&self) -> usize {
        let counter = self.arena.counter();
        (counter.limit_bytes() - counter.used_bytes()) / DEFORM_PAGE_BYTES
    }

    /// Garantit `needed` pages libres (R-481) : d'abord les couches transitoires des assemblies vues il y a le plus
    /// longtemps, les plus lointaines d'abord ; puis leurs champs entiers, endormis dans un instantané compressé et exact.
    /// Celles de `pinned` et celle qu'on sert ne cèdent rien. Faux : il n'y a plus rien à rendre (`E-8001`).
    fn make_room(&mut self, pinned: &[(u32, u32)], needed: usize) -> bool {
        for evict in [false, true] {
            while self.free_pages() < needed {
                let victim = self
                    .assemblies
                    .iter()
                    .filter(|(key, a)| {
                        !pinned.contains(key)
                            && if evict {
                                a.pages() > 0
                            } else {
                                a.fields.iter().flatten().any(|f| f.transient_pages() > 0)
                            }
                    })
                    .min_by(|(ka, a), (kb, b)| {
                        (a.seen.cmp(&b.seen))
                            .then(b.distance.total_cmp(&a.distance))
                            .then(ka.cmp(kb))
                    })
                    .map(|(key, _)| key);
                let Some(key) = victim else { break };
                let mut assembly = self.lift(key).expect("victime connue");
                if evict {
                    self.sleep(key, &mut assembly);
                } else {
                    for field in assembly.fields.iter_mut().flatten() {
                        if field.transient_pages() > 0 {
                            field.release_transients(&mut self.arena);
                            self.stats.compacted += 1;
                        }
                    }
                    if self.settings.shown {
                        self.showing.insert(key);
                    }
                }
                self.assemblies.insert_back(key, assembly);
            }
        }
        self.free_pages() >= needed
    }

    /// Endort une assembly : ses champs plastiques, compressés sans perte, sortent de l'arène.
    fn sleep(&mut self, key: (u32, u32), assembly: &mut Assembly) {
        let mut blob = Vec::new();
        let blobs = self.blobs(assembly);
        snapshot::write(true, &assembly.definition, &blobs, &mut blob);
        let mut kept = Vec::new();
        for (rank, slot) in assembly.fields.iter_mut().enumerate() {
            if let Some(mut field) = slot.take() {
                if field.shown.elastic {
                    // Le rebond ne survit pas au sommeil. Les résidus montrés restent à l'écran : la bosse n'a pas changé.
                    field.pending[DeformLayer::Elastic as usize] = u16::MAX;
                }
                kept.push(Kept {
                    region: rank as u16,
                    excess: field.excess,
                    peak: field.peak,
                    energy: field.energy,
                    max_strain: field.max_strain,
                    version: field.version,
                    last_seq: field.last_seq,
                    pending: field.pending,
                    shown: field.shown,
                });
                field.release(&mut self.arena);
            }
        }
        assembly.fields.clear();
        self.dormant_bytes += blob.len();
        self.dormant_assemblies += 1;
        if self.settings.shown && kept.iter().any(|kept| kept.pending != [0; 3]) {
            self.showing.insert(key);
        }
        assembly.dormant = Some(Dormant { blob, kept });
        self.stats.evicted += 1;
    }

    /// Réveille une assembly endormie, au bit près. Faux, et rien n'a changé, si la place manque.
    fn wake(&mut self, assembly: &mut Assembly, pinned: &[(u32, u32)], reserved: usize) -> bool {
        let Some(dormant) = &assembly.dormant else {
            return true;
        };
        let (_, blobs) =
            snapshot::read(&dormant.blob, &assembly.definition).expect("instantané écrit ici");
        let needed: usize = blobs.iter().map(blob_pages).sum();
        if !self.make_room(pinned, reserved + needed) {
            return false;
        }
        let dormant = assembly.dormant.take().expect("endormie");
        self.dormant_bytes -= dormant.blob.len();
        self.dormant_assemblies -= 1;
        assembly
            .fields
            .resize_with(assembly.definition.regions().len(), || None);
        for kept in dormant.kept {
            let mut field = Box::new(Field {
                energy: kept.energy,
                max_strain: kept.max_strain,
                version: kept.version,
                last_seq: kept.last_seq,
                pending: kept.pending,
                shown: kept.shown,
                excess: kept.excess,
                peak: kept.peak,
                ..Field::default()
            });
            if let Some(blob) = blobs.iter().find(|b| b.region == kept.region) {
                field.flags = u32::from(blob.flags);
                field
                    .plastic
                    .store_steps(&mut self.arena, &blob.nodes)
                    .expect("place faite");
                field
                    .torn
                    .store_mask(&mut self.arena, &blob.torn)
                    .expect("place faite");
            }
            assembly.fields[usize::from(kept.region)] = Some(field);
        }
        self.stats.woken += 1;
        true
    }

    /// Les régions dont un nœud au moins a bougé ou une cellule cédé, champs endormis compris.
    fn blobs(&self, assembly: &Assembly) -> Vec<RegionBlob> {
        if let Some(dormant) = &assembly.dormant {
            // L'instantané endormi porte déjà les masques : `sleep` l'a écrit avec eux.
            return snapshot::read(&dormant.blob, &assembly.definition)
                .expect("instantané écrit ici")
                .1;
        }
        let mut blobs = Vec::new();
        for (rank, field) in assembly.fields.iter().enumerate() {
            if let Some(field) = field
                .as_ref()
                .filter(|f| f.plastic.held() + f.torn.held() > 0)
            {
                let region = &assembly.definition.regions()[rank];
                let mut nodes = vec![[0; 3]; region.lattice.node_count()];
                field.plastic.load_steps(&self.arena, &mut nodes);
                let mut torn = Vec::new();
                if field.torn.held() > 0 {
                    torn.resize(mask_bytes(region.lattice.res()), 0);
                    field.torn.load_mask(&self.arena, &mut torn);
                }
                blobs.push(RegionBlob {
                    region: rank as u16,
                    flags: (field.flags & !field_flags::HAS_RESIDUAL) as u8,
                    last_seq: field.last_seq,
                    nodes,
                    torn,
                });
            }
        }
        blobs
    }

    /// Les empreintes datées des régions déformées, rangs croissants (R-291) ; `None` si l'assembly est inconnue. Une
    /// région absente est une région dont aucun nœud n'a bougé.
    #[must_use]
    pub fn digest(&self, handle: Handle) -> Option<Vec<RegionDigest>> {
        let assembly = self.assemblies.get(key(handle))?;
        Some(
            self.blobs(assembly)
                .iter()
                // Une fente sans bosse n'est pas dans l'empreinte : elle ne dit que le plastique.
                .filter(|blob| blob.nodes.iter().any(|q| *q != [0; 3]))
                .map(|blob| RegionDigest {
                    region: blob.region,
                    last_seq: blob.last_seq,
                    digest: digest_field(blob.nodes.as_flattened()),
                })
                .collect(),
        )
    }

    /// Le champ plastique d'une région, en pas ; `None` si l'assembly ou la région est inconnue, des zéros si rien n'y a
    /// bougé.
    #[must_use]
    pub fn plastic(&self, handle: Handle, region: u16) -> Option<Vec<Step3>> {
        let assembly = self.assemblies.get(key(handle))?;
        let nodes = assembly
            .definition
            .regions()
            .get(usize::from(region))?
            .lattice
            .node_count();
        let found = self
            .blobs(assembly)
            .into_iter()
            .find(|b| b.region == region);
        Some(found.map_or_else(|| vec![[0; 3]; nodes], |b| b.nodes))
    }

    /// Le masque des cellules déchirées d'une région, un bit par cellule ([`crate::tear::cell_index`]), champs endormis compris ;
    /// vide si aucune ne l'est.
    #[must_use]
    pub fn torn(&self, handle: Handle, region: u16) -> Vec<u8> {
        let Some(assembly) = self.assemblies.get(key(handle)) else {
            return Vec::new();
        };
        if assembly.dormant.is_some() {
            let mut blobs = self.blobs(assembly).into_iter();
            let found = blobs.find(|b| b.region == region);
            return found.map_or_else(Vec::new, |b| b.torn);
        }
        let mut mask = Vec::new();
        if let Some(field) = assembly
            .field(usize::from(region))
            .filter(|f| f.torn.held() > 0)
        {
            let region = &assembly.definition.regions()[usize::from(region)];
            mask.resize(mask_bytes(region.lattice.res()), 0);
            field.torn.load_mask(&self.arena, &mut mask);
        }
        mask
    }

    /// Les assemblies dont le champ plastique a changé depuis le dernier appel, chacune une fois : un impact appliqué, un
    /// instantané, une réparation, des régions redonnées. Une assembly oubliée entre-temps peut y rester. `out` est vidé
    /// d'abord. C'est ce que lit le refit des colliders (C-45), qui ne parcourt donc jamais celles que rien n'a touchées.
    pub fn take_moved(&mut self, out: &mut Vec<Handle>) {
        out.clear();
        for handle in self.moved.drain(..) {
            if let Some(assembly) = self.assemblies.get_mut(key(handle)) {
                if core::mem::take(&mut assembly.moved) {
                    out.push(handle);
                }
            }
        }
    }

    /// Fait réécrire la couture des tuiles qui lisent des nœuds chez `owner`, dont le champ vient de changer (R-2282).
    fn mark_borrowers(&self, assembly: &mut Assembly, owner: usize) {
        if !self.settings.shown {
            return;
        }
        let level = assembly.level.unwrap_or(self.level);
        let definition = Arc::clone(&assembly.definition);
        for (tile, slabs) in definition.borrowers(owner) {
            let rank = usize::from(*tile);
            let borrows =
                definition.borrows(rank, |r, n| step_of(&assembly.fields, &self.arena, r, n));
            let Some(slot) = assembly.fields.get_mut(rank) else {
                continue;
            };
            // Sans bosse à elle, une tuile n'a pas de champ : elle en prend un, vide, pour montrer la couture.
            if slot.is_some() || borrows {
                let field = slot.get_or_insert_with(Box::default);
                field.mark_plastic(&definition.regions()[rank], level, *slabs);
            }
        }
    }

    fn mark_moved(&mut self, key: (u32, u32), assembly: &mut Assembly) {
        if !core::mem::replace(&mut assembly.moved, true) {
            self.moved.push(Handle::new(key.0, key.1));
        }
    }

    /// Les régions d'une assembly ; `None` si elle est inconnue.
    #[must_use]
    pub fn definition(&self, handle: Handle) -> Option<&Arc<DeformDefinition>> {
        Some(&self.assemblies.get(key(handle))?.definition)
    }

    /// Lit le champ plastique de chaque région dans `out`, au rang de la région : un vecteur vide pour celle dont aucun nœud
    /// n'a bougé, coutures recousues (R-2282). Rend l'énergie absorbée depuis l'origine, toutes régions réunies ; `None` si l'assembly est inconnue. Les
    /// vecteurs de `out` resservent d'un appel à l'autre.
    pub fn read_plastic(&self, handle: Handle, out: &mut Vec<Vec<Step3>>) -> Option<f32> {
        let assembly = self.assemblies.get(key(handle))?;
        out.resize_with(assembly.definition.regions().len(), Vec::new);
        out.iter_mut().for_each(Vec::clear);
        if let Some(dormant) = &assembly.dormant {
            for blob in self.blobs(assembly) {
                if blob.nodes.iter().any(|q| *q != [0; 3]) {
                    out[usize::from(blob.region)] = blob.nodes;
                }
            }
            stitch_all(&assembly.definition, out);
            return Some(dormant.kept.iter().map(|kept| kept.energy).sum());
        }
        let mut energy = 0.0;
        for (rank, field) in assembly.fields.iter().enumerate() {
            let Some(field) = field else { continue };
            energy += field.energy;
            if field.plastic.held() > 0 {
                let nodes = assembly.definition.regions()[rank].lattice.node_count();
                out[rank].resize(nodes, [0; 3]);
                field.plastic.load_steps(&self.arena, &mut out[rank]);
            }
        }
        stitch_all(&assembly.definition, out);
        Some(energy)
    }

    /// Le champ élastique d'une région, en mètres ; vide sans.
    #[must_use]
    pub fn elastic(&self, handle: Handle, region: u16) -> Vec<[f32; 3]> {
        let Some(assembly) = self.assemblies.get(key(handle)) else {
            return Vec::new();
        };
        let Some(field) = assembly
            .field(usize::from(region))
            .filter(|f| f.elastic.held() > 0)
        else {
            return Vec::new();
        };
        let nodes = assembly.definition.regions()[usize::from(region)]
            .lattice
            .node_count();
        let mut out = vec![[0.0; 3]; nodes];
        field.elastic.load_vectors(&self.arena, &mut out);
        out
    }

    /// Les résidus d'une région, rangs de sommet croissants ; vide sans.
    #[must_use]
    pub fn residuals(&self, handle: Handle, region: u16) -> Vec<ResidualEntry> {
        let mut out = Vec::new();
        if let Some(field) = self
            .assemblies
            .get(key(handle))
            .and_then(|a| a.field(usize::from(region)))
        {
            field
                .residual
                .load_residuals(&self.arena, field.residual_count, &mut out);
        }
        out
    }

    /// L'état d'une région ; `None` si elle n'a pas de champ, ou s'il est endormi.
    #[must_use]
    pub fn info(&self, handle: Handle, region: u16) -> Option<RegionInfo> {
        let assembly = self.assemblies.get(key(handle))?;
        let field = assembly.field(usize::from(region))?;
        let def = &assembly.definition.regions()[usize::from(region)];
        let count = def.lattice.node_count() as u32;
        let elastic = u32::from(field.elastic.held() > 0);
        let velocity = u32::from(field.velocity.held() > 0);
        let wide = count * 6;
        let plastic_end = count * 3;
        let mut nodes = vec![[0; 3]; count as usize];
        field.plastic.load_steps(&self.arena, &mut nodes);
        let torn = torn_count(&self.torn(handle, region));
        let largest: i32 = nodes
            .iter()
            .map(|q| q.iter().map(|c| i32::from(*c).pow(2)).sum())
            .max()
            .unwrap_or(0);
        Some(RegionInfo {
            header: DeformFieldHeader {
                region: Handle::new(u32::from(region), 0),
                node_count: count,
                quant_step: def.law.step(),
                plastic_offset: 0,
                elastic_offset: elastic * plastic_end,
                velocity_offset: velocity * (plastic_end + wide),
                dirty_slabs: field.dirty_slabs,
                version: field.version,
                energy: field.energy,
                max_strain: field.max_strain,
                flags: field.flags,
                residual_offset: u32::from(field.residual_count > 0)
                    * (plastic_end + (elastic + velocity) * wide),
                residual_count: field.residual_count as u32,
                last_seq: field.last_seq,
            },
            pages: field.pages(),
            max_plastic: (largest as f32).sqrt() * def.law.step(),
            torn,
            ruptured: torn as f32 > self.settings.tear_max_share * def.cell_count() as f32,
        })
    }

    /// Écrit l'instantané d'une assembly à la fin de `out` (22.3) : toutes ses régions, ou celles de `only`. Faux si elle
    /// est inconnue.
    pub fn write_snapshot(&self, handle: Handle, only: Option<&[u16]>, out: &mut Vec<u8>) -> bool {
        let Some(assembly) = self.assemblies.get(key(handle)) else {
            return false;
        };
        let mut blobs = self.blobs(assembly);
        if let Some(only) = only {
            blobs.retain(|b| only.contains(&b.region));
            for rank in only {
                // Une région demandée et nulle s'écrit : partiel, son absence voudrait dire « non traitée ».
                let known = assembly.definition.regions().get(usize::from(*rank));
                if let Some(region) = known.filter(|_| !blobs.iter().any(|b| b.region == *rank)) {
                    blobs.push(RegionBlob {
                        region: *rank,
                        flags: 0,
                        last_seq: assembly.field(usize::from(*rank)).map_or(0, |f| f.last_seq),
                        nodes: vec![[0; 3]; region.lattice.node_count()],
                        torn: Vec::new(),
                    });
                }
            }
            blobs.sort_unstable_by_key(|b| b.region);
        }
        snapshot::write(only.is_none(), &assembly.definition, &blobs, out);
        true
    }

    /// Applique ce que la file de l'assembly attend, sans budget de temps, dans l'ordre de `seq` : ce qu'une sauvegarde doit
    /// avoir avant d'écrire le champ (ADR-241 D5). Le report ne change que « quand », pas « quoi » (ADR-237 D6). Faux si
    /// l'assembly est inconnue.
    pub fn flush(&mut self, handle: Handle) -> bool {
        let key = key(handle);
        if self.assemblies.get(key).is_none() {
            return false;
        }
        // Un tour prend ce qui attend ; la borne n'est qu'un garde-fou contre une file qui ne baisserait pas.
        for _ in 0..MAX_FLUSH_ROUNDS {
            if self.assemblies.get(key).is_none_or(|a| a.queue.is_empty()) {
                break;
            }
            self.members.clear();
            self.members.push(key);
            self.run_round(&Serial, &mut StepReport::default());
        }
        true
    }

    /// Endort le champ d'une assembly, exactement : il sort de l'arène et ne compte plus pour `max_deformed` (ADR-241 D8).
    /// Le réveil, au prochain impact ou à la prochaine lecture, le rend au bit près. Faux si l'assembly est inconnue ou n'a
    /// pas de champ éveillé.
    pub fn rest(&mut self, handle: Handle) -> bool {
        let key = key(handle);
        let Some(mut assembly) = self.lift(key) else {
            return false;
        };
        let sleeps = assembly.dormant.is_none() && assembly.deformed();
        if sleeps {
            self.sleep(key, &mut assembly);
        }
        self.assemblies.insert_back(key, assembly);
        sleeps
    }

    /// Assemblies dont le champ est actif : celles qui comptent pour `max_deformed` (ADR-241 D8). Ne comptent pas : un champ
    /// qui dort dans un instantané, ni celui d'une assembly au repos (`set_quiet`) — un parc d'épaves immobiles ne ferme pas
    /// la porte aux véhicules qui roulent.
    #[must_use]
    pub fn awake(&self) -> usize {
        let quiet = self
            .quiet
            .iter()
            .filter(|key| {
                self.assemblies
                    .get(**key)
                    .is_some_and(|a| a.dormant.is_none() && a.deformed())
            })
            .count();
        self.deformed
            .saturating_sub(self.dormant_assemblies)
            .saturating_sub(quiet)
    }

    /// Les assemblies dont le champ est marqué et éveillé (celles qui peuvent se mettre au repos), par rang.
    #[must_use]
    pub fn field_handles(&self) -> Vec<Handle> {
        self.assemblies
            .iter()
            .filter(|(_, a)| a.dormant.is_none() && a.deformed())
            .map(|((index, generation), _)| Handle::new(index, generation))
            .collect()
    }

    /// Toutes les assemblies déclarées, champ ou non, dans l'ordre de leurs handles : ce que les overlays de debug parcourent.
    #[must_use]
    pub fn declared_handles(&self) -> Vec<Handle> {
        self.assemblies
            .iter()
            .map(|((index, generation), _)| Handle::new(index, generation))
            .collect()
    }

    /// Dit quelles assemblies sont au repos physique : elles ne comptent plus pour `max_deformed`, leur champ reste en place
    /// (aucune compression à chaque regard). Remplace la liste d'avant ; à rappeler à chaque tick.
    pub fn set_quiet(&mut self, handles: &[Handle]) {
        self.quiet.clear();
        self.quiet.extend(handles.iter().map(|h| key(*h)));
    }

    /// Remplace un champ par un instantané autoritatif, tel quel, sans rejeu (R-1721). Les impacts en attente qu'il compte
    /// déjà seront écartés par leur rang.
    ///
    /// Le masque des cellules déchirées en vient aussi : une région intacte dans l'instantané n'a plus de fente.
    ///
    /// # Erreurs
    ///
    /// [`SnapshotError`] ; le champ n'a alors pas changé.
    pub fn apply_snapshot(&mut self, handle: Handle, bytes: &[u8]) -> Result<(), SnapshotError> {
        let key = key(handle);
        let mut assembly = self.lift(key).ok_or(SnapshotError::Unknown)?;
        let result = self.apply_lifted(key, &mut assembly, bytes);
        self.assemblies.insert_back(key, assembly);
        result
    }

    fn apply_lifted(
        &mut self,
        key: (u32, u32),
        assembly: &mut Assembly,
        bytes: &[u8],
    ) -> Result<(), SnapshotError> {
        let (whole, blobs) = snapshot::read(bytes, &assembly.definition)?;
        self.install(key, assembly, whole, blobs)
    }

    /// Relit une sauvegarde par nom (ADR-241 D2) : chaque région est cherchée par son nom, une région que la definition n'a
    /// plus se laisse de côté, une résolution qui a changé se ré-échantillonne une fois. Les régions que la sauvegarde ne
    /// porte pas deviennent nulles. Le rapport dit tout ce qui n'est pas exact : rien ne se perd en silence (R-1701).
    ///
    /// # Erreurs
    ///
    /// [`SnapshotError`] si l'enveloppe est illisible ou la mémoire manque ; le champ n'a alors pas changé.
    pub fn restore_snapshot(
        &mut self,
        handle: Handle,
        bytes: &[u8],
    ) -> Result<RestoreReport, SnapshotError> {
        let key = key(handle);
        let mut assembly = self.lift(key).ok_or(SnapshotError::Unknown)?;
        let result =
            snapshot::read_by_name(bytes, &assembly.definition).and_then(|(blobs, report)| {
                self.install(key, &mut assembly, true, blobs)?;
                Ok(report)
            });
        self.assemblies.insert_back(key, assembly);
        result
    }

    fn install(
        &mut self,
        key: (u32, u32),
        assembly: &mut Assembly,
        whole: bool,
        blobs: Vec<RegionBlob>,
    ) -> Result<(), SnapshotError> {
        let needed: usize = blobs.iter().map(blob_pages).sum();
        if !self.wake(assembly, &[], 0) || !self.make_room(&[], needed) {
            return Err(SnapshotError::Memory);
        }
        let was = assembly.deformed();
        let definition = Arc::clone(&assembly.definition);
        assembly
            .fields
            .resize_with(definition.regions().len(), || None);
        for (rank, slot) in assembly.fields.iter_mut().enumerate() {
            let blob = blobs.iter().find(|b| usize::from(b.region) == rank);
            if blob.is_none() && !(whole && slot.is_some()) {
                continue;
            }
            let field = slot.get_or_insert_with(Box::default);
            field.release_transients(&mut self.arena);
            field.plastic.release(&mut self.arena);
            field.torn.release(&mut self.arena);
            field.excess = 0.0;
            field.peak = 0.0;
            field.energy = 0.0;
            field.max_strain = 0.0;
            field.flags = 0;
            field.quiet = 0.0;
            field.version = field.version.wrapping_add(1);
            field.dirty_slabs = u32::MAX;
            field.pending = [u16::MAX; 3];
            if let Some(blob) = blob {
                field.flags = u32::from(blob.flags);
                field.last_seq = blob.last_seq;
                field.max_strain = strain(&definition.regions()[rank], &blob.nodes);
                field
                    .plastic
                    .store_steps(&mut self.arena, &blob.nodes)
                    .expect("place faite");
                field
                    .torn
                    .store_mask(&mut self.arena, &blob.torn)
                    .expect("place faite");
            }
        }
        self.deformed += usize::from(!was && assembly.deformed());
        for rank in 0..assembly.fields.len() {
            self.mark_borrowers(assembly, rank);
        }
        self.mark_moved(key, assembly);
        self.settle_assembly(key, assembly, 0.0);
        Ok(())
    }

    /// Ramène un champ vers zéro de la fraction `amount`, sur les régions d'une part ou sur toutes (R-1299). `1` l'efface.
    ///
    /// Chaque nœud perd au moins un pas par composante : une réparation avance toujours. Les impacts en attente
    /// s'appliquent d'abord : le résultat ne dépend pas du report. Rend le nombre de régions changées.
    ///
    /// # Erreurs
    ///
    /// [`RepairError`].
    pub fn repair(
        &mut self,
        handle: Handle,
        part: Option<u16>,
        amount: f32,
    ) -> Result<u32, RepairError> {
        if !(amount > 0.0 && amount <= 1.0) {
            return Err(RepairError::Amount);
        }
        let key = key(handle);
        if self.assemblies.get(key).is_none() {
            return Err(RepairError::Unknown);
        }
        if self
            .assemblies
            .get(key)
            .is_some_and(|a| !a.queue.is_empty())
        {
            self.members.clear();
            self.members.push(key);
            self.run_round(&Serial, &mut StepReport::default());
        }
        let mut assembly = self.lift(key).expect("assembly connue");
        let awake = self.wake(&mut assembly, &[], 0);
        let changed = if awake {
            Ok(self.repair_lifted(&mut assembly, part, amount))
        } else {
            Err(RepairError::Memory)
        };
        if changed.is_ok_and(|regions| regions > 0) {
            self.mark_moved(key, &mut assembly);
        }
        self.settle_assembly(key, &mut assembly, 0.0);
        self.assemblies.insert_back(key, assembly);
        changed
    }

    fn repair_lifted(&mut self, assembly: &mut Assembly, part: Option<u16>, amount: f32) -> u32 {
        let definition = Arc::clone(&assembly.definition);
        let level = assembly.level.unwrap_or(self.level);
        let mut changed = 0;
        for (rank, slot) in assembly.fields.iter_mut().enumerate() {
            let region = &definition.regions()[rank];
            let Some(field) = slot else { continue };
            if part.is_some_and(|p| p != region.part) {
                continue;
            }
            let scratch = &mut self.scratch;
            scratch.before.resize(region.lattice.node_count(), [0; 3]);
            field.plastic.load_steps(&self.arena, &mut scratch.before);
            scratch.plastic.clear();
            scratch
                .plastic
                .extend(scratch.before.iter().map(|q| q.map(|c| heal(c, amount))));
            settle(
                &region.lattice,
                region.law.step(),
                &scratch.before,
                &mut scratch.plastic,
                |node| region.anchored(node),
            );
            field.release_transients(&mut self.arena);
            let mut mended = false;
            if field.torn.held() > 0 {
                scratch.torn.resize(mask_bytes(region.lattice.res()), 0);
                field.torn.load_mask(&self.arena, &mut scratch.torn);
                mended = mend(region, &scratch.plastic, &mut scratch.torn);
                field
                    .torn
                    .store_mask(&mut self.arena, &scratch.torn)
                    .expect("un masque réparé ne prend pas de page");
                field.set_flag(field_flags::TORN, field.torn.held() > 0);
                field.mark_gaps();
            }
            if field.torn.held() == 0 && scratch.plastic.iter().all(|q| *q == [0; 3]) {
                // Un instantané a pu la dire déchirée sans dire où : à plat, elle ne l'est plus. Ni rompue.
                field.set_flag(field_flags::TORN | field_flags::RUPTURED, false);
            }
            if scratch.plastic == scratch.before && !mended {
                continue;
            }
            field
                .plastic
                .store_steps(&mut self.arena, &scratch.plastic)
                .expect("un champ réparé ne prend pas de page");
            field.version = field.version.wrapping_add(1);
            field.quiet = 0.0;
            field.dirty_slabs = u32::MAX;
            field.mark_plastic(region, level, u32::MAX);
            field.max_strain = strain(region, &scratch.plastic);
            field.energy *= 1.0 - amount;
            field.excess *= 1.0 - amount;
            field.flags &= !field_flags::SATURATED;
            changed += 1;
        }
        if changed > 0 {
            for rank in 0..assembly.fields.len() {
                self.mark_borrowers(assembly, rank);
            }
        }
        changed
    }

    /// Les régions qui ont cédé et ne sont pas réparées, avec leurs cellules déchirées, rangs croissants : ce que le champ en
    /// garde, endormi, relu ou reçu d'un serveur compris, quand [`Self::take_ruptures`] ne dit que l'instant.
    #[must_use]
    pub fn ruptured(&self, handle: Handle) -> Vec<(u16, u32)> {
        let Some(assembly) = self.assemblies.get(key(handle)) else {
            return Vec::new();
        };
        if assembly.dormant.is_some() {
            return self
                .blobs(assembly)
                .iter()
                .filter(|blob| u32::from(blob.flags) & field_flags::RUPTURED != 0)
                .map(|blob| (blob.region, torn_count(&blob.torn)))
                .collect();
        }
        (0u16..)
            .zip(&assembly.fields)
            .filter(|(_, field)| {
                field
                    .as_ref()
                    .is_some_and(|f| f.flags & field_flags::RUPTURED != 0)
            })
            .map(|(rank, _)| (rank, torn_count(&self.torn(handle, rank))))
            .collect()
    }

    /// Écrit au plus `max` pages de champ à la fin de `out`, au format de `DEFORM_OUT`, et rend leur nombre. Ce qui reste
    /// attend l'appel suivant, qui reprend à l'assembly d'après (14.6).
    pub fn write_pages(&mut self, max: usize, out: &mut Vec<u8>) -> usize {
        let mut written = 0;
        let mut left = self.showing.len();
        while written < max && left > 0 {
            left -= 1;
            let next = match self.cursor {
                Some(after) => self
                    .showing
                    .range((
                        core::ops::Bound::Excluded(after),
                        core::ops::Bound::Unbounded,
                    ))
                    .next()
                    .or_else(|| self.showing.first()),
                None => self.showing.first(),
            };
            let Some(key) = next.copied() else { break };
            self.cursor = Some(key);
            let mut assembly = self.lift(key).expect("assembly à montrer connue");
            // Endormie, elle garde ses pages en attente tant que la place manque ; rien d'autre ne cède pour elle.
            if assembly.dormant.is_none()
                || (self.free_pages() >= assembly.definition.regions().len() * PLASTIC_PAGES
                    && self.wake(&mut assembly, &[], 0))
            {
                written += self.write_assembly(key, &mut assembly, max - written, out);
                if assembly
                    .fields
                    .iter()
                    .flatten()
                    .all(|f| f.pending == [0; 3])
                {
                    self.showing.remove(&key);
                }
            }
            self.assemblies.insert_back(key, assembly);
        }
        written
    }

    fn write_assembly(
        &mut self,
        key: (u32, u32),
        assembly: &mut Assembly,
        max: usize,
        out: &mut Vec<u8>,
    ) -> usize {
        let level = assembly.level.unwrap_or(self.level);
        let definition = Arc::clone(&assembly.definition);
        let share = residual_share(&self.settings, &definition);
        let scratch = &mut self.scratch;
        let mut written = 0;
        for rank in 0..assembly.fields.len() {
            let (owners, rest) = assembly.fields.split_at_mut(rank);
            let Some(field) = rest[0].as_mut().filter(|f| f.pending != [0; 3]) else {
                continue;
            };
            let owner = |r: usize, n: usize| step_of(owners, &self.arena, r, n);
            let region = &definition.regions()[rank];
            // `Q-0` n'écrit rien : le rendu garde ce qu'il avait, qu'il ne montre pas. Sauf une tôle redevenue droite : son
            // champ va être rendu, et plus rien ne dirait au rendu d'effacer la bosse qu'il remontrerait de retour.
            let straight = field.plastic.held() == 0 && !definition.borrows(rank, owner);
            let Some(res) =
                effective_res(region.lattice.res(), level).or(field.shown.res.filter(|_| straight))
            else {
                field.pending = [0; 3];
                continue;
            };
            let nodes = region.lattice.node_count();
            scratch.plastic.resize(nodes, [0; 3]);
            field.plastic.load_steps(&self.arena, &mut scratch.plastic);
            definition.stitch(rank, &mut scratch.plastic, owner);
            scratch
                .elastic
                .resize(if level.elastic() { nodes } else { 0 }, [0.0; 3]);
            field
                .elastic
                .load_vectors(&self.arena, &mut scratch.elastic);
            scratch.view.fill(
                region,
                res,
                &scratch.plastic,
                level.elastic().then_some(&scratch.elastic),
            );
            field
                .residual
                .load_residuals(&self.arena, field.residual_count, &mut scratch.residual);
            if level.residual() && field.torn.held() > 0 {
                scratch.torn.resize(mask_bytes(region.lattice.res()), 0);
                field.torn.load_mask(&self.arena, &mut scratch.torn);
                scratch.add_gaps(region, residual_cap(share, region));
            }
            // Tenu à jour avant d'écrire : `max` peut couper cette écriture au milieu.
            let bouncing = level.elastic() && field.elastic.held() > 0;
            let shown = &mut field.shown;
            shown.plastic |= !straight;
            shown.elastic |= bouncing;
            shown.residuals = shown.residuals.max(scratch.residual.len());
            shown.res = Some(res);
            let shown = *shown;
            let asked = field.pending;
            let view_nodes = scratch.view.plastic.len();
            let counts = [
                view_nodes,
                if shown.elastic { view_nodes } else { 0 },
                shown.residuals,
            ];
            for layer in DeformLayer::ALL {
                let rank_of = layer as usize;
                let pages = counts[rank_of].div_ceil(PAGE_NODES);
                // Seize pages au plus par couche : un masque de seize bits les tient toutes.
                field.pending[rank_of] &= ((1u32 << pages) - 1) as u16;
                for page in 0..pages {
                    if field.pending[rank_of] >> page & 1 == 0 {
                        continue;
                    }
                    if written == max {
                        return written;
                    }
                    let first = page * PAGE_NODES;
                    let count = (counts[rank_of] - first).min(PAGE_NODES);
                    scratch.page.clear();
                    match layer {
                        DeformLayer::Plastic => {
                            for q in &scratch.view.plastic[first..first + count] {
                                scratch.page.extend(q.map(|c| c as u8));
                                scratch.page.push(0);
                            }
                        }
                        DeformLayer::Elastic => {
                            // Vide sous `Q-2` : la page se complète de zéros.
                            for v in scratch.view.elastic.iter().skip(first).take(count) {
                                scratch.page.extend(vector_bytes(*v));
                            }
                        }
                        DeformLayer::Residual => {
                            for entry in scratch.residual.iter().skip(first).take(count) {
                                scratch.page.extend(residual_bytes(*entry));
                            }
                        }
                    }
                    scratch.page.resize(layer.page_bytes(), 0);
                    DeformPage {
                        assembly: Handle::new(key.0, key.1),
                        region: rank as u16,
                        page: page as u16,
                        count: count as u16,
                        layer,
                        quant_step: region.law.step(),
                        version: field.version,
                        res,
                        data: &scratch.page,
                    }
                    .write_le(out);
                    field.pending[rank_of] &= !(1 << page);
                    written += 1;
                }
            }
            // Une couche qui n'avait rien à écrire est restée à l'écran telle quelle.
            let asked = |layer: DeformLayer| asked[layer as usize] != 0;
            if asked(DeformLayer::Plastic) {
                field.shown.plastic = !straight;
            }
            if asked(DeformLayer::Elastic) {
                field.shown.elastic = bouncing;
            }
            if asked(DeformLayer::Residual) {
                field.shown.residuals = scratch.residual.len();
            }
            field.dirty_slabs = 0;
        }
        written
    }

    /// Rend les impacts appliqués depuis le dernier appel, dans l'ordre où chaque assembly les a reçus : ceux que le
    /// réseau envoie, et eux seuls (R-292).
    pub fn take_applied(&mut self, out: &mut Vec<(Handle, QuantizedImpact)>) {
        out.append(&mut self.applied);
    }

    /// Rend les régions qui ont cédé depuis le dernier appel, par assembly puis région (R-1282, R-1283). Une région qui a cédé
    /// plusieurs fois n'y est qu'une fois, ses énergies sommées.
    pub fn take_ruptures(&mut self, out: &mut Vec<Rupture>) {
        out.append(&mut self.ruptures);
    }

    /// Compteurs depuis l'ouverture.
    #[must_use]
    pub const fn stats(&self) -> &DeformStats {
        &self.stats
    }

    /// Le compteur de l'arène `DEFORM`.
    #[must_use]
    pub const fn memory(&self) -> &ArenaCounter {
        self.arena.counter()
    }

    /// Octets des champs endormis, hors de l'arène.
    #[must_use]
    pub const fn dormant_bytes(&self) -> usize {
        self.dormant_bytes
    }

    /// Vrai si cette assembly garde une bosse, endormie ou non. Une tôle qui ne fait que fléchir n'en a pas.
    #[must_use]
    pub fn is_deformed(&self, handle: Handle) -> bool {
        self.deformed > 0
            && self.assemblies.get(key(handle)).is_some_and(|assembly| {
                assembly.dormant.is_some()
                    || assembly
                        .fields
                        .iter()
                        .flatten()
                        .any(|field| field.plastic.held() > 0 || field.torn.held() > 0)
            })
    }

    /// Assemblies qui portent un champ, endormies comprises.
    #[must_use]
    pub const fn deformed(&self) -> usize {
        self.deformed
    }

    /// Du travail attend : un impact, un élastique vivant ou un champ nul à rendre.
    #[must_use]
    pub fn busy(&self) -> bool {
        !self.active.is_empty()
    }

    /// Rend tout, comme à la fermeture d'une session.
    pub fn clear(&mut self) {
        let handles: Vec<_> = self.assemblies.iter().map(|(key, _)| key).collect();
        for (index, generation) in handles {
            self.forget(Handle::new(index, generation));
        }
    }
}

/// Une composante réparée d'une fraction : un pas au moins, jamais au-delà de zéro.
fn heal(q: i8, amount: f32) -> i8 {
    let magnitude = i32::from(q).abs();
    let loss = ((magnitude as f32 * amount) as i32).max(1);
    let left = if amount >= 1.0 {
        0
    } else {
        (magnitude - loss).max(0)
    };
    (left * i32::from(q).signum()) as i8
}

/// Majorant de `‖F − I‖` d'un champ entier.
fn strain(region: &RegionDef, nodes: &[Step3]) -> f32 {
    let res = region.lattice.res().map(usize::from);
    let step = region.law.step();
    let mut largest = 0.0f32;
    for z in 0..res[2] - 1 {
        for y in 0..res[1] - 1 {
            for x in 0..res[0] - 1 {
                let corners = cell_nodes(region.lattice.res(), x, y, z)
                    .map(|n| nodes[n].map(|c| dequantize_i8(c, step)));
                largest = largest.max(cell_state(&region.lattice, &corners).strain);
            }
        }
    }
    largest
}

/// Résidus que chaque région à sommets peut porter.
fn residual_share(settings: &DeformSettings, definition: &DeformDefinition) -> usize {
    let sampled = definition
        .regions()
        .iter()
        .filter(|r| !r.samples.is_empty())
        .count();
    settings.max_residuals / sampled.max(1)
}

/// Ce que `region` en prend : un par sommet au plus, et ce que ses pages tiennent.
fn residual_cap(share: usize, region: &RegionDef) -> usize {
    share.min(region.samples.len()).min(32 * WIDE_PER_PAGE)
}

/// Pages qu'une région pourrait encore prendre.
fn missing_pages(
    field: Option<&Field>,
    region: &RegionDef,
    transients: Transients,
    residuals: usize,
    tears: bool,
) -> usize {
    let nodes = region.lattice.node_count();
    let (plastic, elastic, velocity, residual) = field.map_or((0, 0, 0, 0), |f| {
        (
            f.plastic.held(),
            f.elastic.held(),
            f.velocity.held(),
            f.residual.held(),
        )
    });
    let wide = |on: bool, count: usize, held: usize| {
        if on {
            count.div_ceil(WIDE_PER_PAGE).saturating_sub(held)
        } else {
            0
        }
    };
    nodes.div_ceil(PLASTIC_PER_PAGE).saturating_sub(plastic)
        + wide(transients.elastic, nodes, elastic)
        + wide(transients.springs, nodes, velocity)
        + wide(transients.residual, residuals, residual)
        + usize::from(tears && field.is_none_or(|f| f.torn.held() == 0))
}

/// Les assemblies par rang. Une assembly se sort le temps de la servir, puis se remet : le reste du magasin reste libre,
/// et la carte ne bouge pas (R-1290).
#[derive(Debug, Default)]
struct Roster(BTreeMap<(u32, u32), Option<Box<Assembly>>>);

impl Roster {
    fn get(&self, key: (u32, u32)) -> Option<&Assembly> {
        self.0.get(&key)?.as_deref()
    }

    fn get_mut(&mut self, key: (u32, u32)) -> Option<&mut Assembly> {
        self.0.get_mut(&key)?.as_deref_mut()
    }

    fn insert(&mut self, key: (u32, u32), assembly: Assembly) {
        self.0.insert(key, Some(Box::new(assembly)));
    }

    fn remove(&mut self, key: (u32, u32)) -> Option<Box<Assembly>> {
        self.0.remove(&key)?
    }

    fn lift(&mut self, key: (u32, u32)) -> Option<Box<Assembly>> {
        self.0.get_mut(&key)?.take()
    }

    fn insert_back(&mut self, key: (u32, u32), assembly: Box<Assembly>) {
        *self.0.get_mut(&key).expect("place gardée") = Some(assembly);
    }

    fn iter(&self) -> impl Iterator<Item = ((u32, u32), &Assembly)> {
        self.0
            .iter()
            .filter_map(|(key, a)| a.as_deref().map(|a| (*key, a)))
    }
}
