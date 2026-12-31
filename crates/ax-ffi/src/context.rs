//! Contexte natif et registre de session (C-10, C-14).
//!
//! L'ABI désigne le contexte par un `u64` et jamais par un pointeur : R-264
//! interdit de renvoyer un pointeur brut, et un entier ne permet pas à un
//! appelant fautif de déréférencer quoi que ce soit. Le jeton porte un motif
//! reconnaissable et un numéro de session, si bien qu'un jeton forgé, ou celui
//! d'une session déjà fermée, est rejeté au lieu de désigner le contexte
//! courant.

use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

use crate::asset_store::{AssetStore, DefinitionSections, LoadedAsset};
use crate::cpu_clock;
use crate::definition::CompiledDefinition;
use crate::deform::{DeformMetrics, Deformation};
use ax_asset::a3d::A3dLimits;
use ax_asset::compile::{CompileError, CompiledAsset};
use ax_asset::import::ImportLimits;
use ax_core::{BufferPool, ContextGuard, RuntimeState};
use ax_deform::{Clock, DeformSettings};
use ax_jobs::{JobBudgets, JobKind, JobSystem, Side, WorkerPolicy};
use ax_jobs::{JobHandle, JobOutcome};
use ax_mem::{ArenaClass, ArenaCounter, MemoryError};
use ax_model::budgets::Budget;
use ax_model::buffer::BufferKind;
use ax_model::dm::handle::Handle;
use ax_physics::{ActivityReport, SimDriver, SimSettings, Stage, StageLog, WINDOW_TICKS};
use ax_scene::SceneMetrics;
use ax_telemetry::{BudgetMetrics, MetricId, Telemetry};
use std::collections::HashMap;
use std::time::Instant;

/// Motif porté par les bits de poids fort d'un jeton de contexte.
///
/// « AXIO » en ASCII : un jeton nul, un pointeur recyclé ou un entier arbitraire
/// ne le portent pas, et sont rejetés avant toute autre vérification.
const TOKEN_TAG: u64 = 0x4158_494F_0000_0000;

/// Numéro de la prochaine session.
///
/// Il avance à chaque initialisation, y compris après un arrêt propre : le
/// jeton d'une session fermée ne peut donc jamais désigner la suivante.
static NEXT_SESSION: AtomicU64 = AtomicU64::new(1);

/// La session vivante, s'il y en a une.
static SESSION: Mutex<Option<Session>> = Mutex::new(None);

/// Motif du dernier refus survenu **avant** l'ouverture d'une session.
///
/// Une configuration refusée n'ouvre pas de session, et il n'y a donc nulle
/// part où ranger la cause. Sans cet emplacement, Java recevrait un code sans
/// message là où il en a le plus besoin — au démarrage, quand rien ne
/// fonctionne encore.
static INIT_ERROR: Mutex<Option<String>> = Mutex::new(None);

/// Retient le motif d'un refus survenu avant l'ouverture d'une session.
pub fn set_init_error(message: &str) {
    *recover(INIT_ERROR.lock()) = Some(message.to_owned());
}

/// Rend le motif du dernier refus survenu avant l'ouverture d'une session.
#[must_use]
pub fn init_error() -> Option<String> {
    recover(INIT_ERROR.lock()).clone()
}

/// Ce que la session mesure d'elle-même (C-15).
///
/// Les identifiants sont conservés à la déclaration : mesurer ne doit pas
/// coûter une recherche par nom (R-501).
#[derive(Debug)]
struct SessionMetrics {
    /// Partagé avec le contexte de rendu, qui y publie sans le verrou de session (ADR-154 D2).
    registry: Arc<Telemetry>,
    budgets: BudgetMetrics,
    /// `axion.scene.propagate_ns` (C-30), que le rendu mesure à chaque graphe propagé.
    scene: SceneMetrics,
    panics: MetricId,
    workers: MetricId,
    sim_unbalanced: MetricId,
    sim_worlds: MetricId,
    sim_cluster_reach: MetricId,
    sim_colliders: MetricId,
    sim_degradation_level: MetricId,
    sim_p95: MetricId,
    sim_step: MetricId,
    sim_step_cpu: MetricId,
    sim_last_step_cpu: MetricId,
    sim_last_step_integration: MetricId,
    sim_last_step_joints: MetricId,
    sim_last_step_contacts: MetricId,
    sim_last_step_commands: MetricId,
    sim_last_step_serialization: MetricId,
    sim_slept_radius: MetricId,
    sim_slept_cap: MetricId,
    sim_slept_budget: MetricId,
    sim_woken: MetricId,
    sim_safe_held: MetricId,
    sim_events_dropped: MetricId,
    sim_events_aggregated: MetricId,
    sim_velocity_clamps: MetricId,
    sim_invalid_states: MetricId,
    sim_bounds_unavailable: MetricId,
    deform: DeformMetrics,
    refit: crate::refit::RefitMetrics,
    follow: crate::refit::FollowMetrics,
    /// Octets vivants de chaque arène, dans l'ordre d'[`ArenaClass::ALL`] (§31.1, INV-08).
    memory: [MetricId; ArenaClass::ALL.len()],
    /// La chaîne d'assets, par étape (§31.1, R-500).
    assets: AssetMetrics,
}

/// Métriques de la chaîne d'assets : ses compilations, ce qu'elles produisent, et la durée de
/// chaque étape — import (C-21), validation (C-22), optimisation (C-23), colliders (C-32),
/// écriture (C-24). La mémoire de travail des compilations est celle de l'arène `SCRATCH`.
#[derive(Debug, Clone, Copy)]
struct AssetMetrics {
    compiled: MetricId,
    failed: MetricId,
    /// Avertissements des compilations finies (ADR-148).
    warnings: MetricId,
    vertices: MetricId,
    output_bytes: MetricId,
    import: MetricId,
    validate: MetricId,
    optimize: MetricId,
    colliders: MetricId,
    write: MetricId,
    /// Compilation de déformation (C-28) : régions, nœuds de lattice et liaisons produits, durée cumulée en ms (5.21).
    deform_regions: MetricId,
    deform_lattice_nodes: MetricId,
    deform_compile_ms: MetricId,
    struct_links: MetricId,
}

/// État interne d'une session native.
#[derive(Debug)]
pub struct Session {
    token: u64,
    state: RuntimeState,
    last_error: Option<String>,
    panics: u64,
    buffers: BufferPool,
    /// Côté sur lequel tourne le runtime : il ne change pas la nature des
    /// travaux, seulement le plafond de workers par défaut (R-471).
    side: Side,
    /// Pool de jobs de la session (C-12). Ses threads vivent aussi longtemps
    /// qu'elle : les créer par travail coûterait plus cher que le travail.
    ///
    /// Partagé avec le contexte de rendu (ADR-154 D2), qui y lance ses lots de culling sans
    /// prendre le verrou de session ; il s'arrête avec la session, le rendu fermé avant elle.
    jobs: Option<Arc<JobSystem>>,
    metrics: SessionMetrics,
    /// Compilations d'assets en vol, par identifiant de travail (IF-06).
    ///
    /// Les résultats y restent jusqu'à ce que Java vienne les chercher : R-472
    /// veut qu'un travail en dépassement soit repris au cycle suivant, et
    /// INV-07 interdit à Rust de rappeler Java pour le prévenir.
    asset_jobs: HashMap<u32, AssetJob>,
    /// Identifiant du prochain travail d'asset.
    next_asset_job: u32,
    /// Cycle de simulation (C-31, IF-03) : un monde physique par dimension.
    physics: SimDriver,
    /// Un `axion_sim_submit` est en cours, en attente de son `collect` (R-282).
    sim_pending: bool,
    /// Étapes du cycle en cours, dans leur ordre (C-40, T-390, T-391) : les commandes (1), au
    /// `submit` puis au début du `collect` ; celles des mondes ; la sérialisation (15).
    cycle_stages: StageLog,
    /// Cycles `submit` clos implicitement faute de `collect` (R-282).
    sim_unbalanced: u64,
    /// Pas restant à mesurer en temps CPU : un pas au-delà du budget de simulation ouvre, ou
    /// prolonge, une fenêtre de surveillance du gouverneur (voir
    /// [`step_simulation`](Self::step_simulation)).
    cpu_watch: usize,
    /// Assets chargés (IF-06, ADR-119) : Rust les possède, Java n'en tient que
    /// des handles (§4.10).
    assets: AssetStore,
    /// Comptage de l'arène `PERSISTENT`, où s'imputent les assets chargés
    /// (C-13, R-480) ; plafonnée par `budgets.native_mem_bytes`.
    persistent: ArenaCounter,
    /// Plafonds de lecture des conteneurs A3D (`assets.max_compiled_bytes`,
    /// R-901).
    a3d_limits: A3dLimits,
    /// Plafond d'une source à compiler (`assets.max_source_bytes`, R-533).
    import_limits: ImportLimits,
    /// Budgets de durée en vigueur, pour juger chaque tick (R-500).
    budgets: JobBudgets,
    /// `budgets.native_mem_bytes` : plafond de la mémoire native, jugé sur ce que
    /// l'allocateur compte (INV-08).
    native_budget_bytes: usize,
    /// Le dernier export dont la capacité n'a pas suffi : l'appel suivant, avec la
    /// capacité annoncée, écrit ce document-là (voir [`Session::metrics_export`]).
    pending_export: Option<String>,
    /// Temps cumulé des travaux de chaque budget au dernier tick : la consommation du
    /// tick est l'écart, pas le cumul (INV-19).
    job_elapsed_seen: [u64; Budget::ALL.len()],
    /// L'animation que le serveur joue pour chaque assembly dont un collider dépend d'un node
    /// animé (R-1430, ADR-155), par handle d'assembly.
    animations: HashMap<Handle, crate::assembly::ServerAnimation>,
    /// Le tick de jeu du cycle ouvert, tel que `submit` l'a reçu : l'horloge de l'animation.
    sim_tick: u64,
    /// Le bilan de l'animation serveur.
    animation_stats: AnimationStats,
    /// Les definitions compilées, par empreinte (étape 5 de C-27, ADR-156 D5) : une compilation
    /// remplace la précédente, un refus la retire.
    definitions: HashMap<u64, CompiledDefinition>,
    /// Les champs de déformation (C-42, ADR-237).
    deform: Deformation,
    /// Les colliders qui suivent ces champs (C-45, ADR-238).
    refit: ax_refit::RefitStore,
    /// Ce qui est monté sur la tôle et la suit, et les ruptures que les champs signalent (CAP-124, ADR-242).
    follow: ax_refit::FollowStore,
    /// Détenu pour la durée de la session : c'est lui qui garantit l'unicité du
    /// contexte dans le processus (R-450).
    _guard: ContextGuard,
}

/// Le bilan de l'animation côté serveur (ADR-155, tranche 3b).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct AnimationStats {
    /// Assemblies que le serveur anime : un collider au moins dépend d'un node animé.
    pub animated: u32,
    /// Échantillonnages faits, une assembly par tick où elle bouge (T-360 : aucun si rien ne
    /// dépend de l'animation).
    pub samples: u64,
    /// Commandes appliquées.
    pub commands: u64,
    /// Commandes sans effet : assembly que le serveur n'anime pas, commande refusée.
    pub ignored: u64,
}

/// Plafonds des assets, connus dès l'ouverture d'une session (ADR-119).
#[derive(Debug, Clone, Copy)]
pub struct AssetLimits {
    /// Plafond d'un conteneur A3D comme d'une section (`assets.max_compiled_bytes`).
    pub container: A3dLimits,
    /// Plafond d'une source à compiler (`assets.max_source_bytes`, R-533).
    pub source: ImportLimits,
    /// Plafond de l'arène `PERSISTENT`, en octets (`budgets.native_mem_bytes`).
    pub persistent_bytes: usize,
}

/// Ce que la configuration dit de la déformation (ADR-237).
#[derive(Debug, Clone, Copy)]
pub struct DeformLimits {
    /// Les réglages du magasin.
    pub settings: DeformSettings,
    /// `render.max_deform_pages_per_frame`.
    pub max_pages: usize,
    /// Le refit des colliders (C-45).
    pub refit: ax_refit::RefitLimits,
    /// Ce qui suit la tôle (CAP-124) : `vehicle.max_suspension_misalignment`.
    pub follow: ax_refit::FollowLimits,
}

/// Ce que rend le travail d'une compilation (ADR-139).
#[derive(Debug)]
pub enum CompileOutcome {
    /// L'asset est compilé.
    Compiled(CompiledAsset),
    /// La source référence des fichiers voisins que la table ne portait pas : leurs noms
    /// normalisés, triés, sans doublon. Le résultat du passage est jeté.
    NeedsFiles(Vec<String>),
}

/// Une compilation d'asset, en vol ou terminée.
#[derive(Debug)]
pub enum AssetJob {
    /// Le travail est soumis ; son résultat n'a pas encore été repris.
    Running(JobHandle<Result<CompileOutcome, CompileError>>),
    /// Le travail a abouti ; l'asset attend d'être lu.
    Done(CompiledAsset),
    /// Le travail demande des fichiers voisins ; leurs noms attendent d'être lus.
    NeedsFiles(Vec<String>),
    /// Le travail a échoué ; son code et son message attendent d'être lus.
    Failed {
        /// Code de l'ANNEXE A.1.
        code: i32,
        /// Ce qui a empêché la compilation, en une ligne (ADR-148 D3).
        message: String,
    },
    /// Le sondage a repris le résultat ; les lignes du travail — ses avertissements, ou le
    /// message de son échec — attendent `axion_asset_diagnostics` (ADR-148).
    Diagnostics(Vec<String>),
}

impl Session {
    /// État courant du runtime.
    #[must_use]
    pub fn state(&self) -> RuntimeState {
        self.state
    }

    /// Nombre de panics capturées depuis le démarrage.
    ///
    /// Alimente la métrique `axion.native.panics` (R-310).
    #[must_use]
    pub fn panics(&self) -> u64 {
        self.panics
    }

    /// Dernier message d'erreur, s'il y en a un.
    #[must_use]
    pub fn last_error(&self) -> Option<&str> {
        self.last_error.as_deref()
    }

    /// Efface le dernier message s'il commence par `prefix` : un rapport que l'appel suivant, exact, ne répète pas.
    pub fn clear_last_error_with(&mut self, prefix: &str) {
        if self
            .last_error
            .as_deref()
            .is_some_and(|m| m.starts_with(prefix))
        {
            self.last_error = None;
        }
    }

    /// Enregistre un message d'erreur, qui remplace le précédent.
    pub fn set_last_error(&mut self, message: impl Into<String>) {
        self.last_error = Some(message.into());
    }

    /// Tampons de transfert de la session (IF-02).
    #[must_use]
    pub fn buffers(&mut self) -> &mut BufferPool {
        &mut self.buffers
    }

    /// Côté sur lequel tourne le runtime.
    #[must_use]
    pub fn side(&self) -> Side {
        self.side
    }

    /// La déformation de la session (C-42).
    pub(crate) fn deform(&mut self) -> &mut Deformation {
        &mut self.deform
    }

    /// Les colliders qui suivent les champs (C-45).
    pub(crate) fn refit(&mut self) -> &mut ax_refit::RefitStore {
        &mut self.refit
    }

    /// Ce qui suit les champs de déformation : nodes emportés par la tôle, et ruptures (CAP-124).
    pub(crate) fn follow(&mut self) -> &mut ax_refit::FollowStore {
        &mut self.follow
    }

    /// Les formes qu'une assembly balaie : les siennes si son champ les a refaites, sinon celles de sa definition (ADR-238 D6).
    /// `None` pour une definition inconnue.
    pub(crate) fn collision_shapes(
        &self,
        assembly: Handle,
        definition: u64,
    ) -> Option<&[ax_physics::PreparedBody]> {
        match self.refit.shapes(assembly) {
            Some(own) => Some(own),
            None => self
                .definition(definition)
                .map(CompiledDefinition::prepared_bodies),
        }
    }

    /// Étape 12 (R-660, R-1273) : les colliders dont le champ s'est écarté se refont dans leur budget, qui n'est pas celui de la
    /// déformation. Rend le nombre de colliders refaits.
    pub(crate) fn step_refit(&mut self) -> u32 {
        let started = Instant::now();
        let report = self.refit.step(
            &mut self.deform.store,
            &mut self.physics,
            self.jobs.as_deref(),
        );
        let nanos = u64::try_from(started.elapsed().as_nanos()).unwrap_or(u64::MAX);
        let metrics = &self.metrics;
        metrics
            .refit
            .record(&metrics.registry, &report, self.refit.deformed(), nanos);
        self.cycle_stages.record(Stage::ColliderRefit, nanos);
        // CAP-124 : ce qui est monté sur la tôle la suit, avec les mêmes champs, une fois le refit fait.
        let started = Instant::now();
        let followed = self.follow.step(
            &mut self.deform.store,
            self.refit.moved(),
            &mut self.physics,
        );
        let nanos = u64::try_from(started.elapsed().as_nanos()).unwrap_or(u64::MAX);
        metrics
            .follow
            .record(&metrics.registry, &followed, self.follow.len(), nanos);
        report.applied + report.restored
    }

    /// La déformation et les tampons, ensemble : les pages et les instantanés vont de l'une aux autres.
    pub(crate) fn deform_and_buffers(&mut self) -> (&mut Deformation, &mut BufferPool) {
        (&mut self.deform, &mut self.buffers)
    }

    /// Fait avancer les champs de `clock` de `dt` secondes sur le pool, et juge `budgets.deformation_ns_per_tick` sur le temps
    /// mural : c'est lui que le thread appelant paie, ses attentes comprises (INV-19).
    pub(crate) fn step_deformation(&mut self, clock: Clock, dt: f32) {
        if !self.deform.store.busy() {
            return;
        }
        let limit = self.budgets.get(Budget::DeformationNsPerTick);
        let started = Instant::now();
        let report = self.deform.step(clock, dt, limit, self.jobs.as_deref());
        if report.assemblies == 0 {
            return;
        }
        let nanos = u64::try_from(started.elapsed().as_nanos()).unwrap_or(u64::MAX);
        let metrics = &self.metrics;
        metrics.deform.record_step(&metrics.registry, nanos);
        metrics.budgets.report(
            &metrics.registry,
            Budget::DeformationNsPerTick,
            nanos,
            limit,
        );
        // Le pas de simulation suit l'ordre de R-660 ; le rejeu n'en fait pas partie.
        if clock == Clock::Simulation && self.sim_pending {
            self.cycle_stages.record(Stage::Deformation, nanos);
        }
    }

    /// Pilote du cycle de simulation (C-31, IF-03).
    #[must_use]
    pub fn physics(&mut self) -> &mut SimDriver {
        &mut self.physics
    }

    /// Le tick de jeu du cycle à ouvrir : l'horloge de l'animation serveur (ADR-155).
    pub fn set_sim_tick(&mut self, tick: u64) {
        self.sim_tick = tick;
    }

    /// Garde l'animation d'une assembly que le serveur doit jouer (R-1430).
    pub(crate) fn adopt_animation(
        &mut self,
        handle: Handle,
        animation: crate::assembly::ServerAnimation,
    ) {
        self.animations.insert(handle, animation);
        self.animation_stats.animated = u32::try_from(self.animations.len()).unwrap_or(u32::MAX);
    }

    /// Oublie l'animation d'une assembly retirée.
    pub fn forget_animation(&mut self, handle: Handle) {
        self.animations.remove(&handle);
        self.animation_stats.animated = u32::try_from(self.animations.len()).unwrap_or(u32::MAX);
    }

    /// Applique une commande d'animation à une assembly ; sans effet, et comptée, si le serveur
    /// ne l'anime pas ou que la commande est refusée.
    pub fn animate(
        &mut self,
        handle: Handle,
        command: &ax_model::dm::animation::AnimCommand,
        mask: &[u32],
    ) {
        let applied = self
            .animations
            .get_mut(&handle)
            .is_some_and(|animation| animation.apply(command, mask).is_ok());
        if applied {
            self.animation_stats.commands += 1;
        } else {
            self.animation_stats.ignored += 1;
        }
    }

    /// Étape 2 (R-660) : échantillonne chaque assembly animée qui bouge au tick du cycle et repose
    /// ses colliders dépendants dans leurs corps (R-1430). N'agit sur aucune autre.
    pub fn sample_animations(&mut self) {
        if self.animations.is_empty() {
            return;
        }
        let tick = self.sim_tick as f64;
        let mut poses = Vec::new();
        let mut targets = Vec::new();
        for (handle, animation) in &mut self.animations {
            poses.clear();
            targets.clear();
            if !animation.sample(tick, &mut poses, &mut targets) {
                continue;
            }
            self.animation_stats.samples += 1;
            for &(body, index, translation, rotation) in &poses {
                self.physics
                    .set_assembly_collider(*handle, body, index, translation, rotation);
            }
            // R-932 : l'animation mène le moteur des joints qu'elle nomme ; la force du servo borne ce qu'elle impose.
            if !targets.is_empty() {
                let orders: Vec<(u16, ax_physics::JointOrder)> = targets
                    .iter()
                    .map(|&(joint, target, max_force)| {
                        (
                            joint,
                            ax_physics::JointOrder {
                                target,
                                speed: 0.0,
                                max_force,
                                position: Some(target),
                            },
                        )
                    })
                    .collect();
                self.physics.apply_set_joint_motors(*handle, &orders);
            }
        }
    }

    /// Le bilan de l'animation serveur.
    #[must_use]
    pub fn animation_stats(&self) -> AnimationStats {
        self.animation_stats
    }

    /// Indique si un `submit` attend son `collect`.
    #[must_use]
    pub fn sim_pending(&self) -> bool {
        self.sim_pending
    }

    /// Ouvre un cycle de simulation. Si un cycle était déjà ouvert sans avoir été
    /// collecté, il est clos implicitement et compté (R-282).
    pub fn open_sim_cycle(&mut self) {
        if self.sim_pending {
            self.sim_unbalanced += 1;
        }
        self.sim_pending = true;
        self.cycle_stages.reset();
    }

    /// Ferme le cycle de simulation courant.
    pub fn close_sim_cycle(&mut self) {
        self.sim_pending = false;
    }

    /// Vide la simulation, à la fin d'un serveur dont le contexte survit (R-2286, ADR-251) : le serveur suivant n'y retrouve ni
    /// corps, ni terrain, ni champ, ni animation. Assets, definitions, matériaux, réglages et compteurs restent.
    pub fn reset_simulation(&mut self) {
        self.close_sim_cycle();
        self.cycle_stages.reset();
        self.cpu_watch = 0;
        self.physics.reset();
        self.deform.clear();
        self.refit.clear();
        self.follow.clear();
        self.animations.clear();
        self.animation_stats.animated = 0;
    }

    /// Nombre de cycles clos implicitement faute de `collect` (R-282).
    #[must_use]
    pub fn sim_unbalanced(&self) -> u64 {
        self.sim_unbalanced
    }

    /// Ajoute aux métriques ce que la gestion d'activité a fait ce tick (R-613, ADR-123 §3),
    /// et le budget `budgets.max_active_bodies` : les corps laissés actifs, et un dépassement
    /// quand plus de corps sont à portée que le plafond nominal n'en admet (INV-19).
    pub fn record_activity(&self, report: ActivityReport) {
        let metrics = &self.metrics;
        let add = |id, count: usize| metrics.registry.add(id, count as u64);
        add(metrics.sim_slept_radius, report.slept_by_radius);
        add(metrics.sim_slept_cap, report.slept_by_cap);
        add(metrics.sim_slept_budget, report.slept_by_budget);
        add(metrics.sim_woken, report.woken);
        metrics
            .registry
            .set(metrics.sim_safe_held, report.safe_held as u64);
        metrics.budgets.report_consumed(
            &metrics.registry,
            Budget::MaxActiveBodies,
            report.active as u64,
        );
        if report.over_cap {
            metrics
                .budgets
                .report_overrun(&metrics.registry, Budget::MaxActiveBodies);
        }
    }

    /// Publie la mémoire native que l'allocateur compte (INV-08, ADR-133 D2) : chaque arène, et
    /// leur total comme consommation de `budgets.native_mem_bytes`. Au tick (`judge`), un total
    /// au-delà du plafond compte un dépassement ; à l'export, la mesure seule.
    fn record_memory(&self, judge: bool) {
        let metrics = &self.metrics;
        for (id, class) in metrics.memory.iter().zip(ArenaClass::ALL) {
            metrics
                .registry
                .set(*id, crate::ALLOCATOR.live_bytes_in(class) as u64);
        }
        let total = crate::ALLOCATOR.live_bytes() as u64;
        if judge {
            metrics.budgets.report(
                &metrics.registry,
                Budget::NativeMemBytes,
                total,
                self.native_budget_bytes as u64,
            );
        } else {
            metrics
                .budgets
                .report_consumed(&metrics.registry, Budget::NativeMemBytes, total);
        }
    }

    /// Mesure un `axion_sim_submit` contre `budgets.submit_ns` (R-280, INV-19). Le `submit`
    /// applique les commandes du tick : il est la première part de l'étape 1 (C-40, R-661).
    pub fn record_submit(&mut self, nanos: u64) {
        let metrics = &self.metrics;
        let limit = self.budgets.get(Budget::SubmitNs);
        metrics
            .budgets
            .report(&metrics.registry, Budget::SubmitNs, nanos, limit);
        self.cycle_stages.record(Stage::Commands, nanos);
    }

    /// Inscrit une étape du cycle exécutée hors du pas des mondes (C-40, R-661) : la part de
    /// l'étape 1 qui précède le pas, au début du `collect`.
    pub fn record_stage(&mut self, stage: Stage, nanos: u64) {
        self.cycle_stages.record(stage, nanos);
    }

    /// Clôt le journal du cycle sur la sérialisation (étape 15) et publie les durées des
    /// étapes que la session mesure — commandes et sérialisation ; intégration et contacts
    /// viennent des mondes (`record_step`). Vérifie en debug que l'ordre suivi est celui de
    /// R-660 : un pas qui le quitterait échoue dans tous les tests, plutôt que de passer.
    pub fn finish_sim_stages(&mut self, serialization_nanos: u64) {
        self.cycle_stages
            .record(Stage::Serialization, serialization_nanos);
        debug_assert_eq!(
            ax_physics::check_order(self.cycle_stages.executed()),
            Ok(()),
            "ordre du pas (R-660)"
        );
        let metrics = &self.metrics;
        metrics.registry.set(
            metrics.sim_last_step_commands,
            self.cycle_stages.duration(Stage::Commands),
        );
        metrics.registry.set(
            metrics.sim_last_step_serialization,
            self.cycle_stages.duration(Stage::Serialization),
        );
        self.cycle_stages.reset();
    }

    /// Étapes du cycle inscrites jusqu'ici, dans leur ordre (T-390).
    #[must_use]
    pub fn cycle_stages(&self) -> &[Stage] {
        self.cycle_stages.executed()
    }

    /// Avance la simulation d'un tick et mesure le pas (R-500, R-661, INV-19) ; le gouverneur
    /// FM-21 décide sur sa durée (§25.5).
    ///
    /// Le temps mural est celui du budget `budgets.sim_ns_per_tick` et du gouverneur. Le temps
    /// CPU du thread dit si un pas trop long a calculé ou attendu — préempté par le reste du
    /// jeu. Deux appels système par pas coûteraient toutefois 1 à 2 % d'un pas léger, plus que
    /// R-501 n'en accorde à la télémétrie : il ne se mesure qu'après un pas au-delà du budget,
    /// pendant une fenêtre du gouverneur que chaque nouveau dépassement prolonge. Des
    /// dépassements assez fréquents pour faire descendre le palier — au moins six par
    /// fenêtre — sont ainsi tous mesurés, hormis le premier.
    pub fn step_simulation(&mut self, frame_dt: f32) {
        let cpu_start = if self.cpu_watch > 0 {
            cpu_clock::thread_cpu_ns()
        } else {
            None
        };
        let started = Instant::now();
        self.physics.advance_all(frame_dt);
        let wall = u64::try_from(started.elapsed().as_nanos()).unwrap_or(u64::MAX);
        debug_assert_eq!(
            self.physics.check_world_orders(),
            Ok(()),
            "ordre du pas de chaque monde (R-660)"
        );
        // L'ordre des étapes des mondes ; leurs durées restent celles des mondes.
        for stage in self.physics.executed_stages() {
            self.cycle_stages.record(stage, 0);
        }
        let cpu =
            cpu_start.and_then(|start| Some(cpu_clock::thread_cpu_ns()?.saturating_sub(start)));
        // Java lit le palier au drapeau du collect et aux jauges, et journalise ses transitions.
        self.physics.record_tick_duration(wall);
        self.record_step(wall, cpu);
        self.record_job_budgets();
        self.record_memory(true);
    }

    /// Publie la mesure d'un pas, et ouvre ou referme la surveillance du temps CPU.
    fn record_step(&mut self, wall: u64, cpu: Option<u64>) {
        let metrics = &self.metrics;
        let registry = &metrics.registry;
        // INV-19 : la consommation du budget de simulation est le temps mural du dernier pas,
        // et son dépassement se compte comme le gouverneur le voit — un pas plus long que le
        // budget, un budget nul voulant dire sans limite (ADR-192 D9) —, pour que les métriques
        // ne contredisent pas FM-21.
        let over = metrics.budgets.report(
            registry,
            Budget::SimNsPerTick,
            wall,
            self.physics.settings().sim_budget_ns,
        );
        registry.record(metrics.sim_step, wall);
        if let Some(cpu) = cpu {
            registry.record(metrics.sim_step_cpu, cpu);
        }
        // Le dernier pas décomposé, ce que Java lit pour expliquer un tick lent. Zéro pour le
        // temps CPU d'un pas qui n'a pas été mesuré.
        registry.set(metrics.sim_last_step_cpu, cpu.unwrap_or(0));
        registry.set(
            metrics.sim_last_step_integration,
            self.physics.stage_duration(Stage::Integration),
        );
        registry.set(
            metrics.sim_last_step_joints,
            self.physics.stage_duration(Stage::Joints),
        );
        registry.set(
            metrics.sim_last_step_contacts,
            self.physics.stage_duration(Stage::Contacts),
        );
        self.cpu_watch = if over {
            WINDOW_TICKS
        } else {
            self.cpu_watch.saturating_sub(1)
        };
    }

    /// Pool de jobs de la session, s'il a pu être créé.
    ///
    /// Son absence n'est pas une panne : R-2062 veut qu'un parallélisme
    /// indisponible allonge le calcul, pas qu'il retire une fonctionnalité. Le
    /// travail se fera alors sur le thread appelant.
    #[must_use]
    pub fn jobs(&self) -> Option<&JobSystem> {
        self.jobs.as_deref()
    }

    /// Produit l'export JSON des métriques (R-502).
    ///
    /// Les compteurs du système de jobs y sont reportés juste avant : ils
    /// vivent dans le pool, et les recopier en continu coûterait un travail
    /// permanent pour une lecture occasionnelle.
    #[must_use]
    pub fn metrics_json(&self) -> String {
        self.publish_metrics();
        ax_telemetry::to_json(&self.metrics.registry)
    }

    /// Le document qu'un export de capacité `cap` doit écrire (R-502), ou sa seule
    /// longueur s'il ne tient pas.
    ///
    /// L'export se fait en deux temps : l'appelant apprend la longueur, puis rappelle avec
    /// un tampon à sa mesure. Or le document décrit la mémoire vivante (INV-08) : le
    /// rendre de nouveau au second appel en changerait les chiffres, et peut-être la
    /// longueur. Celui qui n'a pas tenu est donc gardé, et le second appel écrit
    /// **celui-là** — une seconde tentative suffit toujours. Tant qu'il ne tient pas,
    /// il reste gardé et c'est sa longueur qui est annoncée : en calculer un autre
    /// annoncerait une longueur que le document gardé n'a pas. Une demande de longueur
    /// pure (`cap == 0`) rend toujours un document frais.
    pub fn metrics_export(&mut self, cap: usize) -> MetricsExport {
        if cap > 0 {
            if let Some(pending) = self.pending_export.take() {
                if pending.len() <= cap {
                    return MetricsExport::Write(pending);
                }
                let len = pending.len();
                self.pending_export = Some(pending);
                return MetricsExport::TooSmall(len);
            }
        }
        let json = self.metrics_json();
        if !json.is_empty() && json.len() <= cap {
            MetricsExport::Write(json)
        } else {
            let len = json.len();
            self.pending_export = Some(json);
            MetricsExport::TooSmall(len)
        }
    }

    /// Reporte dans le registre ce que les autres composants ont mesuré.
    fn publish_metrics(&self) {
        let metrics = &self.metrics;
        metrics.registry.set(metrics.panics, self.panics);
        metrics
            .registry
            .set(metrics.sim_unbalanced, self.sim_unbalanced);
        metrics
            .registry
            .set(metrics.sim_worlds, self.physics.cluster_count() as u64);
        // ADR-207 D1 : la plus grande distance d'un corps d'assembly à l'origine de sa grappe, en blocs entiers par
        // excès. R-462 rebase sur le centre de la zone : elle vaut au plus 1 024 plus la demi-étendue de la zone.
        #[allow(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
        // une distance finie, positive
        let reach = self
            .physics
            .clusters()
            .iter()
            .map(|cluster| cluster.reach.ceil() as u64)
            .max()
            .unwrap_or(0);
        metrics.registry.set(metrics.sim_cluster_reach, reach);
        metrics
            .registry
            .set(metrics.sim_colliders, self.physics.collider_count() as u64);
        metrics.registry.set(
            metrics.sim_degradation_level,
            u64::from(self.physics.degradation_level().rank()),
        );
        metrics.registry.set(
            metrics.sim_p95,
            self.physics.last_p95_ns().unwrap_or_default(),
        );
        let counters = self.physics.counters();
        metrics
            .registry
            .set(metrics.sim_events_dropped, counters.dropped_events);
        metrics
            .registry
            .set(metrics.sim_events_aggregated, counters.aggregated_events);
        metrics
            .registry
            .set(metrics.sim_velocity_clamps, counters.clamp_journal);
        metrics
            .registry
            .set(metrics.sim_invalid_states, counters.invalid_states);
        metrics
            .registry
            .set(metrics.sim_bounds_unavailable, counters.bounds_unavailable);

        self.record_memory(false);
        metrics.deform.publish(&metrics.registry, &self.deform);
        let memory = self.deform.store.memory();
        metrics.budgets.report_consumed(
            &metrics.registry,
            Budget::DeformMemBytes,
            memory.used_bytes() as u64,
        );
        metrics.budgets.report_consumed(
            &metrics.registry,
            Budget::MaxDeformedAssemblies,
            self.deform.store.deformed() as u64,
        );

        let Some(jobs) = self.jobs.as_ref() else {
            return;
        };
        metrics.registry.set(metrics.workers, jobs.workers() as u64);
        // Les budgets de durée se jugent à chaque tick (`record_job_budgets`) : leur jauge est
        // celle du dernier tick, leur compteur celui des ticks qui les ont dépassés.
    }

    /// Juge les budgets de durée que paient les travaux du pool, sur ce qu'ils y ont passé
    /// depuis le tick précédent (INV-19). La simulation et la déformation, mesurées sur le thread
    /// appelant, le sont par `record_step` et `step_deformation`.
    fn record_job_budgets(&mut self) {
        let Some(jobs) = self.jobs.as_ref() else {
            return;
        };
        for budget in Budget::ALL {
            if matches!(budget, Budget::SimNsPerTick | Budget::DeformationNsPerTick)
                || !JobKind::ALL.iter().any(|kind| kind.budget() == budget)
            {
                continue;
            }
            let total = jobs.metrics().budget_elapsed_nanos(budget);
            let seen = &mut self.job_elapsed_seen[budget.index()];
            let tick = total.saturating_sub(*seen);
            *seen = total;
            self.metrics.budgets.report(
                &self.metrics.registry,
                budget,
                tick,
                self.budgets.get(budget),
            );
        }
    }

    /// Retient une compilation d'asset et rend son identifiant (IF-06).
    ///
    /// L'identifiant repart à un pour chaque session et ne se réutilise jamais
    /// en son sein : un jeton périmé désigne alors « rien », plutôt que la
    /// compilation d'un autre asset.
    pub fn register_asset_job(
        &mut self,
        handle: JobHandle<Result<CompileOutcome, CompileError>>,
    ) -> u32 {
        let id = self.next_asset_job;
        self.next_asset_job = self.next_asset_job.wrapping_add(1).max(1);
        self.asset_jobs.insert(id, AssetJob::Running(handle));
        id
    }

    /// Fait avancer une compilation et rend son état.
    ///
    /// Reprendre le résultat du travail au plus tôt libère le worker ; le
    /// garder ici jusqu'à ce que Java vienne le chercher respecte INV-07, qui
    /// interdit à Rust de rappeler Java.
    pub fn poll_asset_job(&mut self, id: u32) -> Option<&AssetJob> {
        let metrics = &self.metrics;
        let entry = self.asset_jobs.get_mut(&id)?;
        if let AssetJob::Running(handle) = entry {
            if let Some(result) = handle.poll() {
                record_asset_outcome(metrics, &result.outcome);
                *entry = match result.outcome {
                    JobOutcome::Done(Ok(CompileOutcome::Compiled(asset))) => AssetJob::Done(asset),
                    JobOutcome::Done(Ok(CompileOutcome::NeedsFiles(names))) => {
                        AssetJob::NeedsFiles(names)
                    }
                    JobOutcome::Done(Err(error)) => AssetJob::Failed {
                        code: error.code(),
                        message: error.to_string(),
                    },
                    // Un travail annulé ou paniqué ne rend pas d'asset : il est
                    // rapporté comme un échec, ce qu'il est du point de vue de
                    // l'appelant.
                    JobOutcome::Cancelled => AssetJob::Failed {
                        code: crate::abi::AXION_E_PANIC,
                        message: String::from("compilation annulée avant son terme"),
                    },
                    JobOutcome::Panicked => AssetJob::Failed {
                        code: crate::abi::AXION_E_PANIC,
                        message: String::from("la compilation a paniqué"),
                    },
                };
            }
        }
        self.asset_jobs.get(&id)
    }

    /// Oublie une compilation dont le résultat a été lu.
    pub fn forget_asset_job(&mut self, id: u32) {
        self.asset_jobs.remove(&id);
    }

    /// Garde les lignes d'une compilation dont le sondage vient de reprendre le résultat,
    /// jusqu'à leur lecture (ADR-148) : le travail n'est plus sondable, ses lignes attendent.
    pub fn keep_asset_diagnostics(&mut self, id: u32, lines: Vec<String>) {
        self.asset_jobs.insert(id, AssetJob::Diagnostics(lines));
    }

    /// Les avertissements de l'asset `handle` (ADR-156 D4) ; `None` si le handle est périmé.
    #[must_use]
    pub fn asset_warnings(&self, handle: Handle) -> Option<Vec<String>> {
        self.assets.get(handle).map(LoadedAsset::warnings)
    }

    /// Rend, et oublie, les lignes d'une compilation que le sondage a terminée (ADR-148) ;
    /// `None` si l'identifiant n'en retient pas — jamais sondé, en cours, déjà lu ou abandonné.
    pub fn take_asset_diagnostics(&mut self, id: u32) -> Option<Vec<String>> {
        if !matches!(self.asset_jobs.get(&id), Some(AssetJob::Diagnostics(_))) {
            return None;
        }
        match self.asset_jobs.remove(&id) {
            Some(AssetJob::Diagnostics(lines)) => Some(lines),
            _ => None,
        }
    }

    /// Abandonne une compilation que Java n'attend plus (ADR-140) : elle quitte la table,
    /// quel que soit son état. En file, son jeton d'annulation lui évite tout calcul ; en
    /// cours, son résultat est libéré à la fin du calcul, avec l'emplacement que le worker
    /// tient ; finie, tout de suite.
    ///
    /// Rend `false` si l'identifiant ne désigne aucun travail retenu.
    pub fn cancel_asset_job(&mut self, id: u32) -> bool {
        match self.asset_jobs.remove(&id) {
            Some(AssetJob::Running(handle)) => {
                handle.cancel();
                true
            }
            Some(_) => true,
            None => false,
        }
    }

    /// Nombre de compilations que la session retient : en vol, ou finies sans avoir été lues.
    #[must_use]
    pub fn asset_jobs_held(&self) -> usize {
        self.asset_jobs.len()
    }

    /// Plafonds de lecture des conteneurs A3D (R-901).
    #[must_use]
    pub fn a3d_limits(&self) -> A3dLimits {
        self.a3d_limits
    }

    /// Plafond d'une source à compiler (R-533) : celui que la CLI applique aussi
    /// (R-830).
    #[must_use]
    pub fn import_limits(&self) -> ImportLimits {
        self.import_limits
    }

    /// Range un asset chargé et rend son handle, en imputant ses octets à
    /// l'arène `PERSISTENT` (R-480).
    ///
    /// # Errors
    ///
    /// [`MemoryError::BudgetExceeded`] (`E-2004`) si l'arène est pleine ; rien
    /// n'est alors rangé, ni compté.
    pub fn insert_asset(&mut self, asset: LoadedAsset) -> Result<Handle, MemoryError> {
        if let Err(full) = self.persistent.acquire(asset.resident_bytes()) {
            // INV-19 : un refus de l'arène est un dépassement de `budgets.native_mem_bytes`.
            self.metrics
                .budgets
                .report_overrun(&self.metrics.registry, Budget::NativeMemBytes);
            return Err(full);
        }
        let handle = self.assets.insert(asset);
        if let Some(asset) = self.assets.get(handle) {
            crate::render::publish(
                self.token,
                handle,
                crate::render::Published {
                    bounds: asset.render_bounds(),
                    cull_bounds: asset.cull_bounds(),
                    triangles: asset.triangles(),
                    levels: asset.lod_levels(),
                    draw_meshes: asset.draw_meshes(),
                    lod_refused: asset.lod_refused().is_some(),
                    animation: asset.animation().cloned(),
                    anim_refused: asset.anim_refused().is_some(),
                },
            );
        }
        Ok(handle)
    }

    /// Dépose dans `ASSET_OUT` le transfert de géométrie d'un asset chargé
    /// (ADR-119 §3) et rend la taille de la charge utile.
    ///
    /// # Errors
    ///
    /// `E-2001` si le handle est périmé ; `E-2002` si l'asset n'a pas été chargé
    /// avec `NODE | GEOM`, ou si le tampon ne peut être écrit.
    pub fn write_geometry_transfer(&mut self, handle: Handle) -> Result<u64, i32> {
        let asset = self
            .assets
            .get(handle)
            .ok_or(crate::abi::AXION_E_INVALID_HANDLE)?;
        let transfer = asset
            .geometry_transfer()
            .ok_or(crate::abi::AXION_E_INVALID_BUFFER)?;
        self.buffers
            .write_payload(BufferKind::AssetOut, transfer)
            .ok_or(crate::abi::AXION_E_INVALID_BUFFER)
    }

    /// Dépose dans `ASSET_OUT` la table des matériaux et des textures d'un asset
    /// chargé (ADR-122 §6) et rend la taille de la charge utile.
    ///
    /// # Errors
    ///
    /// `E-2001` si le handle est périmé ; `E-2002` si l'asset n'a pas été chargé
    /// avec `MATL | TEXR`, ou si le tampon ne peut être écrit.
    pub fn write_material_transfer(&mut self, handle: Handle) -> Result<u64, i32> {
        let asset = self
            .assets
            .get(handle)
            .ok_or(crate::abi::AXION_E_INVALID_HANDLE)?;
        let transfer = asset
            .material_transfer()
            .ok_or(crate::abi::AXION_E_INVALID_BUFFER)?;
        self.buffers
            .write_payload(BufferKind::AssetOut, transfer)
            .ok_or(crate::abi::AXION_E_INVALID_BUFFER)
    }

    /// Dépose dans `ASSET_OUT` les octets PNG de la texture embarquée de rang
    /// `texture` d'un asset chargé (ADR-122 §6) et rend leur nombre.
    ///
    /// # Errors
    ///
    /// `E-2001` si le handle est périmé ; `E-2002` si la texture est hors de la
    /// table — `TEXR` non chargée comprise —, si elle n'est pas embarquée, ou si
    /// le tampon ne peut être écrit.
    pub fn write_embedded_texture(&mut self, handle: Handle, texture: u32) -> Result<u64, i32> {
        let asset = self
            .assets
            .get(handle)
            .ok_or(crate::abi::AXION_E_INVALID_HANDLE)?;
        let png = asset
            .embedded_texture(texture)
            .ok_or(crate::abi::AXION_E_INVALID_BUFFER)?;
        self.buffers
            .write_payload(BufferKind::AssetOut, png)
            .ok_or(crate::abi::AXION_E_INVALID_BUFFER)
    }

    /// Rend un asset chargé et libère ses octets ; faux si le handle est périmé,
    /// sans effet de bord (R-110).
    pub fn remove_asset(&mut self, handle: Handle) -> bool {
        match self.assets.remove(handle) {
            Some(asset) => {
                self.persistent.release(asset.resident_bytes());
                crate::render::withdraw(self.token, handle);
                true
            }
            None => false,
        }
    }

    /// Ce qu'une definition compile de l'asset `handle` (ADR-156 D3), partagé pour être lu hors
    /// du verrou.
    ///
    /// # Errors
    ///
    /// `E-2001` si le handle est périmé ; `E-2002` si l'asset n'a pas été chargé avec `PHYS`.
    pub fn definition_sections(&self, handle: Handle) -> Result<Arc<DefinitionSections>, i32> {
        self.assets
            .get(handle)
            .ok_or(crate::abi::AXION_E_INVALID_HANDLE)?
            .definition_sections()
            .cloned()
            .ok_or(crate::abi::AXION_E_INVALID_BUFFER)
    }

    /// Inscrit une definition compilée sous son empreinte, à la place de la précédente.
    pub(crate) fn register_definition(&mut self, definition: u64, compiled: CompiledDefinition) {
        self.definitions.insert(definition, compiled);
    }

    /// La definition compilée que le registre tient sous cette empreinte (ADR-156 D4).
    pub(crate) fn definition(&self, definition: u64) -> Option<&CompiledDefinition> {
        self.definitions.get(&definition)
    }

    /// Retire une definition du registre ; faux si elle n'y était pas.
    pub fn remove_definition(&mut self, definition: u64) -> bool {
        self.deform.forget_definition(definition);
        self.definitions.remove(&definition).is_some()
    }

    /// Nombre de definitions compilées que le registre tient.
    #[must_use]
    pub fn definitions_held(&self) -> usize {
        self.definitions.len()
    }

    /// Enregistre une panic capturée et empoisonne le contexte.
    ///
    /// R-310 : la panic est comptée, et le contexte passe en `POISONED` dès
    /// lors que l'invariant interne n'est pas restaurable. Une panic traversant
    /// un point d'entrée signifie précisément qu'on ne sait pas dans quel état
    /// le travail s'est interrompu : le cas restaurable est l'exception, pas la
    /// règle, et le supposer serait le contraire de l'option conservatrice.
    pub fn record_panic(&mut self, message: impl Into<String>) {
        self.panics += 1;
        self.state = RuntimeState::Poisoned;
        crate::render::poison(self.token);
        self.last_error = Some(message.into());
    }
}

/// Empoisonnement du verrou de session.
///
/// Un `Mutex` empoisonné signale qu'un thread a paniqué en le tenant. On
/// récupère l'accès plutôt que de propager : la session porte déjà son propre
/// état `POISONED`, et refuser l'accès ici empêcherait `axion_shutdown` de
/// libérer quoi que ce soit — alors que R-311 exige qu'il reste possible.
fn recover<T>(result: Result<T, PoisonError<T>>) -> T {
    match result {
        Ok(value) => value,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn sessions() -> MutexGuard<'static, Option<Session>> {
    recover(SESSION.lock())
}

/// Ouvre une session et renvoie son jeton.
///
/// # Erreurs
///
/// Renvoie le code `E-1004` si une session est déjà ouverte dans ce processus
/// (R-450).
pub fn open(
    side: Side,
    workers: WorkerPolicy,
    budgets: JobBudgets,
    assets: AssetLimits,
    physics: SimSettings,
    render: crate::render::RenderLimits,
    deform: DeformLimits,
) -> Result<u64, i32> {
    let mut slot = sessions();
    if slot.is_some() {
        return Err(ax_core::CoreError::AlreadyInitialized.code());
    }
    // Le jeton d'unicité est pris avant toute autre chose : si un autre
    // composant détient déjà le contexte, l'ouverture échoue ici.
    let guard = ContextGuard::acquire().map_err(|error| error.code())?;

    let metrics = build_metrics();
    // L'horloge CPU de thread se calibre à son premier appel (Windows, quelques millisecondes
    // d'attente active) : ici, plutôt qu'au premier pas surveillé, dont elle allongerait le tick.
    let _ = cpu_clock::thread_cpu_ns();

    // Un pool qui refuse de naître ne fait pas échouer l'ouverture : R-2062
    // veut que le calcul soit plus long, pas absent. La cause est consignée.
    let job_budgets = budgets;
    let (jobs, jobs_error) = match JobSystem::new(&workers, budgets) {
        Ok(system) => (Some(Arc::new(system)), None),
        Err(error) => (None, Some(error.to_string())),
    };

    let session = NEXT_SESSION.fetch_add(1, Ordering::Relaxed);
    let token = TOKEN_TAG | session;
    // Ordre des verrous : la session, puis le rendu (ADR-154 D2).
    crate::render::open(
        token,
        jobs.clone(),
        render,
        crate::render::RenderTelemetry {
            registry: Arc::clone(&metrics.registry),
            scene: metrics.scene,
        },
    );
    *slot = Some(Session {
        token,
        state: RuntimeState::Ready,
        last_error: jobs_error,
        panics: 0,
        buffers: BufferPool::new(),
        side,
        jobs,
        metrics,
        asset_jobs: HashMap::new(),
        next_asset_job: 1,
        physics: SimDriver::with_settings(physics),
        sim_pending: false,
        cycle_stages: StageLog::default(),
        sim_unbalanced: 0,
        cpu_watch: 0,
        assets: AssetStore::new(),
        persistent: ArenaCounter::new(ArenaClass::Persistent, assets.persistent_bytes),
        a3d_limits: assets.container,
        import_limits: assets.source,
        budgets: job_budgets,
        native_budget_bytes: assets.persistent_bytes,
        pending_export: None,
        job_elapsed_seen: [0; Budget::ALL.len()],
        animations: HashMap::new(),
        sim_tick: 0,
        animation_stats: AnimationStats::default(),
        definitions: HashMap::new(),
        deform: Deformation::new(deform.settings, deform.max_pages),
        refit: ax_refit::RefitStore::new(deform.refit),
        follow: ax_refit::FollowStore::new(deform.follow),
        _guard: guard,
    });
    Ok(token)
}

/// Déclare les métriques de la session (C-15).
///
/// Les métriques de budget sont déclarées d'un bloc, pour tous les budgets du
/// registre : c'est ce qu'exige INV-19, et les déclarer une par une laisserait
/// la porte ouverte à l'oubli.
///
/// La déclaration ne peut échouer qu'en cas de nom invalide ou de doublon, deux
/// fautes de programmation que les tests attrapent ; l'échec est donc fatal ici
/// plutôt que propagé jusqu'à un appelant qui n'en pourrait rien faire.
fn build_metrics() -> SessionMetrics {
    let mut builder = Telemetry::builder();
    let budgets = BudgetMetrics::register(&mut builder).expect("métriques de budget");
    let scene = SceneMetrics::register(&mut builder).expect("métriques du graphe de scène");
    // R-310 : chaque panic capturée incrémente `axion.native.panics`.
    let panics = builder
        .gauge("axion.native.panics", "count")
        .expect("métrique de panics");
    // R-2060 : le nombre de workers retenu est visible, pas seulement décidé.
    let workers = builder
        .gauge("axion.jobs.workers", "count")
        .expect("métrique de workers");
    // R-282 : un `submit` sans `collect` clôt le cycle et se compte ici.
    let sim_unbalanced = builder
        .counter("axion.sim.unbalanced", "count")
        .expect("métrique de cycles déséquilibrés");
    // R-610 : les mondes physiques naissent au besoin et meurent sans objet ; leur
    // nombre se voit.
    let sim_worlds = builder
        .gauge("axion.sim.worlds", "count")
        .expect("métrique de mondes physiques");
    // ADR-207 D1, R-462 : la plus grande distance d'un corps d'assembly à l'origine de sa grappe.
    let sim_cluster_reach = builder
        .gauge("axion.sim.cluster_reach", "block")
        .expect("métrique d'étendue des grappes");
    // C-38 T4 : les colliders de tous les mondes, feuilles de la phase large de rapier, qui
    // refait tout son arbre à chaque retrait — un compte qui dérive coûte à chaque tick.
    let sim_colliders = builder
        .gauge("axion.sim.colliders", "count")
        .expect("métrique de colliders");
    // FM-21 (ADR-123 §9) : le palier de dégradation de la simulation, de 0 à 4 (`SAFE`), et le p95
    // de la dernière fenêtre qui l'a décidé.
    let sim_degradation_level = builder
        .gauge("axion.sim.degradation_level", "level")
        .expect("métrique de palier de dégradation");
    let sim_p95 = builder
        .gauge("axion.sim.p95_ns", "ns")
        .expect("métrique de p95 de la simulation");
    // R-500, R-661 : la durée du pas — temps mural, celui du budget et de FM-21 — et son temps
    // CPU, mesuré sous surveillance seulement (`Session::step_simulation`).
    let sim_step = builder
        .duration("axion.sim.step_ns")
        .expect("métrique du pas de simulation");
    let sim_step_cpu = builder
        .duration("axion.sim.step_cpu_ns")
        .expect("métrique du temps CPU du pas");
    // Le dernier pas décomposé ; son temps mural est `axion.budget.sim_ns_per_tick.consumed`.
    let mut last_step = |name: &str| builder.gauge(name, "ns").expect("métrique du dernier pas");
    let sim_last_step_cpu = last_step("axion.sim.last_step_cpu_ns");
    let sim_last_step_integration = last_step("axion.sim.last_step_integration_ns");
    // ADR-151 D5 : l'étape 5, les joints.
    let sim_last_step_joints = last_step("axion.sim.last_step_joints_ns");
    let sim_last_step_contacts = last_step("axion.sim.last_step_contacts_ns");
    // C-40, R-661 : les étapes 1 et 15, que la session mesure autour du pas.
    let sim_last_step_commands = last_step("axion.sim.last_step_commands_ns");
    let sim_last_step_serialization = last_step("axion.sim.last_step_serialization_ns");
    // R-613 « journalisé » (ADR-123 §3) : ce que la gestion d'activité endort et réveille.
    let mut counter = |name: &str| builder.counter(name, "count").expect("métrique d'activité");
    let sim_slept_radius = counter("axion.sim.slept_radius");
    let sim_slept_cap = counter("axion.sim.slept_cap");
    let sim_slept_budget = counter("axion.sim.slept_budget");
    let sim_woken = counter("axion.sim.woken");
    // Ce que la simulation n'a pas pu faire ou a dû corriger, jamais tu (R-1011, R-180,
    // R-181, ADR-120) : les totaux du pilote, mondes détruits compris.
    let sim_events_dropped = counter("axion.sim.events_dropped");
    let sim_events_aggregated = counter("axion.sim.events_aggregated");
    let sim_velocity_clamps = counter("axion.sim.velocity_clamps");
    let sim_invalid_states = counter("axion.sim.invalid_states");
    let sim_bounds_unavailable = counter("axion.sim.bounds_unavailable");
    let deform = DeformMetrics::register(&mut builder);
    let refit = crate::refit::RefitMetrics::register(&mut builder);
    let follow = crate::refit::FollowMetrics::register(&mut builder);
    // ADR-192 D5 : les assemblies que le palier `SAFE` tient figées.
    let sim_safe_held = builder
        .gauge("axion.sim.safe_held", "count")
        .expect("métrique d'assemblies figées par SAFE");
    // §31.1, INV-08 (ADR-133 D2) : la mémoire native par arène, comptée par l'allocateur.
    let memory = ArenaClass::ALL.map(|class| {
        builder
            .gauge(
                &format!("axion.mem.{}.bytes", class.name().to_lowercase()),
                "bytes",
            )
            .expect("métrique de mémoire native")
    });

    // §31.1, R-500 : la chaîne d'assets, par étape, et ce qu'elle produit.
    let mut asset_counter = |name: &str, unit| {
        builder
            .counter(name, unit)
            .expect("métrique de la chaîne d'assets")
    };
    let compiled = asset_counter("axion.asset.compiled", "count");
    let failed = asset_counter("axion.asset.failed", "count");
    let warnings = asset_counter("axion.asset.warnings", "count");
    let vertices = asset_counter("axion.asset.vertices", "count");
    let output_bytes = asset_counter("axion.asset.output_bytes", "bytes");
    let deform_regions = asset_counter("axion.deform.regions_compiled", "count");
    let deform_lattice_nodes = asset_counter("axion.deform.lattice_nodes", "count");
    let deform_compile_ms = asset_counter("axion.deform.compile_ms", "ms");
    let struct_links = asset_counter("axion.struct.links_generated", "count");
    let mut stage = |name: &str| {
        builder
            .duration(name)
            .expect("métrique d'étape de la chaîne d'assets")
    };
    let assets = AssetMetrics {
        compiled,
        failed,
        warnings,
        vertices,
        output_bytes,
        import: stage("axion.asset.import_ns"),
        validate: stage("axion.asset.validate_ns"),
        optimize: stage("axion.asset.optimize_ns"),
        colliders: stage("axion.asset.colliders_ns"),
        write: stage("axion.asset.write_ns"),
        deform_regions,
        deform_lattice_nodes,
        deform_compile_ms,
        struct_links,
    };

    SessionMetrics {
        registry: Arc::new(builder.build()),
        budgets,
        scene,
        panics,
        workers,
        sim_unbalanced,
        sim_worlds,
        sim_cluster_reach,
        sim_colliders,
        sim_degradation_level,
        sim_p95,
        sim_step,
        sim_step_cpu,
        sim_last_step_cpu,
        sim_last_step_integration,
        sim_last_step_joints,
        sim_last_step_contacts,
        sim_last_step_commands,
        sim_last_step_serialization,
        sim_slept_radius,
        sim_slept_cap,
        sim_slept_budget,
        sim_woken,
        sim_safe_held,
        sim_events_dropped,
        sim_events_aggregated,
        sim_velocity_clamps,
        sim_invalid_states,
        sim_bounds_unavailable,
        deform,
        refit,
        follow,
        memory,
        assets,
    }
}

/// Compte une compilation terminée (§31.1, R-500). Une demande de fichiers voisins n'est pas une
/// fin : le passage suivant comptera. Un travail abandonné n'est jamais repris, donc jamais compté.
fn record_asset_outcome(
    metrics: &SessionMetrics,
    outcome: &JobOutcome<Result<CompileOutcome, CompileError>>,
) {
    let registry = &metrics.registry;
    let assets = &metrics.assets;
    match outcome {
        JobOutcome::Done(Ok(CompileOutcome::Compiled(asset))) => {
            registry.increment(assets.compiled);
            registry.add(assets.warnings, asset.warnings.len() as u64);
            registry.add(assets.vertices, asset.vertex_count as u64);
            registry.add(assets.output_bytes, asset.bytes.len() as u64);
            let timings = asset.timings;
            registry.record(assets.import, timings.import_ns);
            registry.record(assets.validate, timings.validate_ns);
            registry.record(assets.optimize, timings.optimize_ns);
            registry.record(assets.colliders, timings.colliders_ns);
            registry.record(assets.write, timings.write_ns);
            if let Some(deform) = &asset.deform {
                registry.add(assets.deform_regions, deform.regions as u64);
                registry.add(assets.deform_lattice_nodes, deform.lattice_nodes as u64);
                registry.add(assets.struct_links, deform.links as u64);
                registry.add(assets.deform_compile_ms, timings.deform_ns / 1_000_000);
            }
        }
        JobOutcome::Done(Ok(CompileOutcome::NeedsFiles(_))) => {}
        JobOutcome::Done(Err(_)) | JobOutcome::Cancelled | JobOutcome::Panicked => {
            registry.increment(assets.failed);
        }
    }
}

/// Ce qu'un export de métriques écrit (voir [`Session::metrics_export`]).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MetricsExport {
    /// Le document, qui tient dans la capacité.
    Write(String),
    /// La capacité ne suffit pas : la longueur du document gardé pour l'appel suivant.
    TooSmall(usize),
}

/// Bilan des allocations au moment de l'arrêt (R-322).
///
/// Un bilan non nul ne signale pas une fuite mémoire — la session possède ses
/// tampons et les relâche en se fermant — mais un déséquilibre entre
/// acquisitions et libérations, c'est-à-dire un défaut d'usage de l'ABI. Le
/// taire reviendrait à laisser ce défaut grandir jusqu'à devenir une vraie
/// fuite quand les durées de vie se compliqueront.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AllocationBalance {
    /// Tampons encore détenus à la fermeture.
    pub live_buffers: usize,
    /// Octets correspondants.
    pub live_bytes: usize,
    /// Assets encore chargés à la fermeture : un handle que Java n'a pas rendu
    /// (R-321).
    pub live_assets: usize,
    /// Octets encore comptés dans l'arène `PERSISTENT` (INV-08).
    pub persistent_bytes: usize,
    /// Octets encore comptés dans l'arène `DEFORM` une fois tous les champs rendus.
    pub deform_bytes: usize,
}

impl AllocationBalance {
    /// Indique si tout ce qui a été acquis a été relâché.
    #[must_use]
    pub const fn is_balanced(&self) -> bool {
        self.live_buffers == 0
            && self.live_bytes == 0
            && self.live_assets == 0
            && self.persistent_bytes == 0
            && self.deform_bytes == 0
    }
}

/// Ferme la session désignée et rend son bilan d'allocations.
///
/// La session est fermée dans tous les cas : un bilan non nul se signale, il
/// n'empêche pas l'arrêt.
///
/// # Erreurs
///
/// `E-2001` si le jeton ne désigne pas la session vivante.
pub fn close(token: u64) -> Result<AllocationBalance, i32> {
    let mut slot = sessions();
    match slot.as_mut() {
        Some(session) if session.token == token => {
            // Le rendu se ferme d'abord : il tient une part du pool de jobs, qui ne s'arrête
            // qu'avec sa dernière référence (R-482).
            let (render_buffers, render_bytes) = crate::render::close(token);
            // Une assembly encore déclarée n'est pas une fuite : la fermeture rend son champ, et le compte doit tomber juste.
            session.deform.clear();
            session.refit.clear();
            session.follow.clear();
            let balance = AllocationBalance {
                live_buffers: session.buffers.live_buffers() + render_buffers,
                live_bytes: session.buffers.total_bytes() + render_bytes,
                live_assets: session.assets.live(),
                persistent_bytes: session.persistent.used_bytes(),
                deform_bytes: session.deform.store.memory().used_bytes(),
            };
            *slot = None;
            Ok(balance)
        }
        _ => Err(ax_core::CoreError::InvalidHandle.code()),
    }
}

/// Indique si une session est ouverte.
#[must_use]
pub fn is_open() -> bool {
    sessions().is_some()
}

/// Exécute `action` sur la session désignée, si le jeton est valide.
///
/// `allow_poisoned` autorise l'accès à un contexte `POISONED`, que R-311
/// réserve à `axion_shutdown` et `axion_last_error`.
///
/// # Erreurs
///
/// `E-2001` si le jeton est inconnu, ou si le contexte est empoisonné et que
/// l'appel n'en fait pas partie.
pub fn with<R>(
    token: u64,
    allow_poisoned: bool,
    action: impl FnOnce(&mut Session) -> R,
) -> Result<R, i32> {
    let mut slot = sessions();
    let session = match slot.as_mut() {
        Some(session) if session.token == token => session,
        _ => return Err(ax_core::CoreError::InvalidHandle.code()),
    };
    if !allow_poisoned && !session.state.accepts_calls() {
        return Err(ax_core::CoreError::InvalidHandle.code());
    }
    Ok(action(session))
}

/// Réinitialise l'état global.
///
/// Réservé aux tests : les points d'entrée d'une même bibliothèque partagent le
/// registre, et un test qui ouvre une session doit pouvoir la refermer même
/// après un échec.
#[cfg(test)]
pub(crate) fn reset_for_tests() {
    *sessions() = None;
}

#[cfg(test)]
mod tests {
    /// Ouvre une session de test : un seul worker, aucun budget.
    ///
    /// Les tests de ce module portent sur le cycle de vie du contexte, pas sur
    /// le dimensionnement du pool ; un pool minimal suffit et reste rapide.
    fn open_for_test() -> Result<u64, i32> {
        let policy = WorkerPolicy {
            cores: 4,
            side: Side::Server,
            max_workers: 1,
            cpu_share: ax_jobs::CpuShare::Fixed(1),
            third_party_present: false,
        };
        let assets = AssetLimits {
            container: A3dLimits::new(1 << 24),
            source: ImportLimits::new(1 << 24),
            persistent_bytes: 1 << 26,
        };
        open(
            Side::Server,
            policy,
            JobBudgets::new(),
            assets,
            SimSettings::default(),
            crate::render::RenderLimits {
                max_skinned_instances: 64,
            },
            DeformLimits {
                settings: DeformSettings {
                    enabled: true,
                    max_bytes: 1 << 20,
                    max_assembly_bytes: 1 << 18,
                    max_deformed: 16,
                    max_residuals: 0,
                    elastic_release_s: 5.0,
                    tear: false,
                    tear_max_share: 0.08,
                    shown: false,
                    record: false,
                },
                max_pages: 16,
                refit: ax_refit::RefitLimits::default(),
                follow: ax_refit::FollowLimits::default(),
            },
        )
    }

    use super::*;

    /// Le registre est un état global au processus : les tests qui l'ouvrent
    /// et le ferment ne peuvent pas s'exécuter en parallèle sans se marcher
    /// dessus. Un seul test les enchaîne donc, dans un ordre maîtrisé.
    #[test]
    fn cycle_de_vie_d_une_session() {
        reset_for_tests();
        assert!(!is_open());

        let token = open_for_test().expect("première ouverture refusée");
        assert!(is_open());
        // Le jeton porte le motif : ni zéro, ni un petit entier.
        assert_eq!(token & 0xFFFF_FFFF_0000_0000, TOKEN_TAG);
        assert_ne!(token, 0);

        // R-450 : une seconde ouverture est refusée avec E-1004.
        assert_eq!(open_for_test().unwrap_err(), -1004);

        // Un jeton forgé ne désigne rien.
        for forge in [0, 1, token ^ 1, TOKEN_TAG] {
            assert_eq!(
                with(forge, false, |_| ()).unwrap_err(),
                -2001,
                "jeton {forge:#x} accepté à tort"
            );
        }

        with(token, false, |session| {
            assert_eq!(session.state(), RuntimeState::Ready);
            session.set_last_error("essai");
        })
        .unwrap();
        with(token, false, |session| {
            assert_eq!(session.last_error(), Some("essai"));
        })
        .unwrap();

        // R-502 : l'export en deux temps écrit le document dont il a annoncé la
        // longueur, même si les métriques changent entre les appels — ici un
        // compteur qui gagne neuf chiffres.
        with(token, false, |session| {
            let MetricsExport::TooSmall(annonce) = session.metrics_export(0) else {
                panic!("une capacité nulle n'écrit rien");
            };
            session.panics = 1_000_000_000;
            assert_eq!(
                session.metrics_export(annonce - 1),
                MetricsExport::TooSmall(annonce),
                "trop petit : la longueur annoncée reste celle du document gardé"
            );
            let MetricsExport::Write(document) = session.metrics_export(annonce) else {
                panic!("la capacité annoncée suffit");
            };
            assert_eq!(document.len(), annonce, "le document gardé est écrit");
            let MetricsExport::TooSmall(frais) = session.metrics_export(0) else {
                panic!("une capacité nulle n'écrit rien");
            };
            assert!(
                frais > annonce,
                "une demande de longueur rend un document frais"
            );
            session.panics = 0;
        })
        .unwrap();

        // R-1011 : ce que la simulation fond au-delà du plafond se lit dans les métriques, à
        // côté de ce qu'elle perd. Le monde avance sans que son lot soit vidé : l'impulsion de
        // la paire bille-sol revient à chaque tick et se fond dans la première au lot.
        with(token, false, |session| {
            use ax_math::{DVec3, FloatingOrigin, Quat, Vec3};
            use ax_physics::{BodyKind, PhysicsConfig, Shape};
            let world = session.physics.world_or_create(
                9,
                PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration valide"),
                FloatingOrigin::new(DVec3::ZERO),
            );
            world.set_max_events_per_tick(2);
            world.set_contact_event_threshold(0.01);
            world
                .add_body(
                    BodyKind::Static,
                    Vec3::new(0.0, -0.5, 0.0),
                    Quat::IDENTITY,
                    Shape::Cuboid {
                        half_extents: [5.0, 0.5, 5.0],
                    },
                )
                .expect("un sol est valide");
            world
                .add_body(
                    BodyKind::Dynamic,
                    Vec3::new(0.0, 0.5, 0.0),
                    Quat::IDENTITY,
                    Shape::Ball { radius: 0.5 },
                )
                .expect("une bille est valide");
            for _ in 0..10 {
                world.advance(1.0 / 60.0);
            }
            let counters = world.counters();
            assert!(counters.aggregated_events > 0, "{counters:?}");
            assert_ne!(counters.aggregated_events, counters.dropped_events);

            session.publish_metrics();
            let registry = &session.metrics.registry;
            let value = |name: &str| {
                registry
                    .snapshot(registry.id(name).expect("métrique enregistrée"))
                    .value
            };
            assert_eq!(
                value("axion.sim.events_aggregated"),
                counters.aggregated_events
            );
            assert_eq!(value("axion.sim.events_dropped"), counters.dropped_events);
        })
        .unwrap();

        // ADR-140 : abandonner une compilation la retire de la table, quel que soit son état.
        // Le seul worker du pool de test est retenu par un premier travail : le second reste
        // en file, de façon certaine, et son abandon lui évite de tourner.
        with(token, false, |session| {
            let (started_tx, started) = std::sync::mpsc::channel::<()>();
            let (release, gate) = std::sync::mpsc::channel::<()>();
            let (ran_tx, ran) = std::sync::mpsc::channel::<()>();
            let (blocker, queued) = {
                let jobs = session.jobs().expect("pool de test");
                let blocker = jobs.submit(JobKind::Asset, move |_| {
                    let _ = started_tx.send(());
                    let _ = gate.recv();
                    Ok::<_, CompileError>(CompileOutcome::NeedsFiles(Vec::new()))
                });
                started.recv().expect("le premier travail démarre");
                let queued = jobs.submit(JobKind::Asset, move |_| {
                    let _ = ran_tx.send(());
                    Ok::<_, CompileError>(CompileOutcome::NeedsFiles(Vec::new()))
                });
                (blocker, queued)
            };
            let running = session.register_asset_job(blocker);
            let waiting = session.register_asset_job(queued);
            assert_eq!(session.asset_jobs_held(), 2);

            assert!(session.cancel_asset_job(waiting), "travail en file");
            assert!(session.cancel_asset_job(running), "travail en cours");
            assert_eq!(session.asset_jobs_held(), 0);
            assert!(!session.cancel_asset_job(running), "déjà abandonné");
            assert!(!session.cancel_asset_job(0), "jamais émis");
            release.send(()).expect("le premier travail attend");
            // Le travail en file est pris puis lâché sans tourner : son émetteur tombe sans
            // avoir rien envoyé.
            assert!(ran.recv().is_err(), "un travail abandonné en file a tourné");
            let asset = session
                .jobs()
                .expect("pool de test")
                .metrics()
                .kind(JobKind::Asset);
            assert_eq!(asset.cancelled, 1, "l'annulation est comptée");

            // Fini, son résultat attend d'être lu : l'abandon le libère.
            let done = session
                .jobs()
                .expect("pool de test")
                .submit(JobKind::Asset, |_| {
                    Ok::<_, CompileError>(CompileOutcome::NeedsFiles(vec![String::from("a.bin")]))
                });
            let finished = session.register_asset_job(done);
            let deadline = Instant::now() + std::time::Duration::from_secs(30);
            while matches!(session.poll_asset_job(finished), Some(AssetJob::Running(_))) {
                assert!(Instant::now() < deadline, "le travail ne finit pas");
                std::thread::yield_now();
            }
            assert!(session.cancel_asset_job(finished), "travail fini");
            assert_eq!(session.asset_jobs_held(), 0);
        })
        .unwrap();

        // R-311 : un contexte empoisonné refuse les appels ordinaires, mais
        // reste joignable pour l'arrêt et la lecture d'erreur.
        with(token, false, |session| {
            session.record_panic("panic simulée")
        })
        .unwrap();
        assert_eq!(with(token, false, |_| ()).unwrap_err(), -2001);
        with(token, true, |session| {
            assert_eq!(session.state(), RuntimeState::Poisoned);
            assert_eq!(session.panics(), 1);
            assert_eq!(session.last_error(), Some("panic simulée"));
        })
        .unwrap();

        // La fermeture n'accepte que le bon jeton.
        assert_eq!(close(token ^ 0xFF).unwrap_err(), -2001);
        close(token).expect("fermeture refusée");
        assert!(!is_open());

        // Le jeton d'une session fermée ne désigne plus rien, et la session
        // suivante en reçoit un différent.
        assert_eq!(with(token, true, |_| ()).unwrap_err(), -2001);
        let next = open_for_test().expect("réouverture refusée");
        assert_ne!(next, token, "jeton réutilisé d'une session à l'autre");
        close(next).unwrap();
    }
}
