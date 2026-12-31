//! Ce que partagent les coureurs d'un banc à plusieurs cas : les options, la provenance et la configuration, lues une fois, puis
//! un résultat par cas, affiché et archivé avec sa variante dans le nom.

use std::collections::BTreeMap;
use std::process::ExitCode;

use serde_json::Value;

use ax_jobs::{CpuShare, JobBudgets, JobSystem, Side, WorkerPolicy};

use crate::{archive, cli, measure::thin, BenchmarkResult, MeasureConfig, Platform, Run};

/// Échantillons gardés par exécution : un relevé normatif en a jusqu'à un million, soit des dizaines de mégaoctets par cas.
pub const KEPT_SAMPLES: usize = 5_000;

/// Workers des cas de passage à l'échelle, en plus du thread qui mesure : 1, 2, 4 et 8 threads.
pub const WORKERS: [u32; 4] = [0, 1, 3, 7];

/// Le pool d'un cas, celui d'un serveur ; aucun pour zéro worker.
///
/// # Panics
///
/// Si le système refuse de créer les threads.
#[must_use]
pub fn pool(workers: u32) -> Option<JobSystem> {
    (workers > 0).then(|| {
        let policy = WorkerPolicy {
            cores: WorkerPolicy::available_cores(),
            side: Side::Server,
            max_workers: workers,
            cpu_share: CpuShare::Fixed(workers),
            third_party_present: false,
        };
        JobSystem::new(&policy, JobBudgets::default()).expect("pool")
    })
}

/// Les threads d'un cas : ses workers et celui qui mesure.
#[must_use]
pub fn threads(pool: Option<&JobSystem>) -> usize {
    pool.map_or(1, |jobs| jobs.workers() + 1)
}

/// Un banc ouvert : ce que chacun de ses cas a en commun.
#[derive(Debug, Clone)]
pub struct Session {
    benchmark: &'static str,
    args: cli::Args,
    platform: Platform,
    config: MeasureConfig,
    mode: &'static str,
}

impl Session {
    /// Lit la ligne de commande de `binary` et annonce la mesure ; `about` la décrit dans l'aide.
    ///
    /// # Errors
    ///
    /// Le code de sortie d'une option fautive, déjà nommée sur la sortie d'erreur.
    pub fn open(binary: &str, benchmark: &'static str, about: &str) -> Result<Self, ExitCode> {
        let help = format!(
            "{binary} — {benchmark}, {about}\n\nUsage : {binary} [OPTIONS]\n\n{}",
            cli::OPTIONS_HELP
        );
        let args = cli::parse(&help).map_err(|message| {
            eprintln!("{binary} : {message}");
            ExitCode::from(2)
        })?;
        let session = Self::new(benchmark, args);
        println!("{binary} : {benchmark}, configuration {}", session.mode);
        if !session.archives() {
            println!(
                "  archivage ignore : provenance incomplete (--commit, --date et --cpu requis)"
            );
        }
        Ok(session)
    }

    fn new(benchmark: &'static str, args: cli::Args) -> Self {
        let (config, mode) = if args.normative {
            (MeasureConfig::NORMATIVE, "normative")
        } else {
            (MeasureConfig::QUICK, "rapide")
        };
        let mut platform = Platform::detect();
        if let Some(cpu) = &args.cpu {
            platform.cpu.clone_from(cpu);
        }
        Self {
            benchmark,
            args,
            platform,
            config,
            mode,
        }
    }

    /// Vrai si la provenance est complète (R-2231) : sans elle, la mesure a lieu et rien ne s'archive.
    fn archives(&self) -> bool {
        self.args.commit.is_some()
            && self.args.date.is_some()
            && !self.platform.cpu.trim().is_empty()
    }

    /// Comment mesurer un cas.
    #[must_use]
    pub const fn config(&self) -> &MeasureConfig {
        &self.config
    }

    /// Affiche et archive un cas ; rend son p50, en nanosecondes. `note` complète la ligne affichée.
    ///
    /// Les échantillons gardés sont pris à intervalle régulier ([`KEPT_SAMPLES`] par exécution au plus), et `kept_one_in` dit
    /// combien chacun en représente.
    ///
    /// # Errors
    ///
    /// Un cas sans échantillon, ou un archivage refusé.
    pub fn record(
        &self,
        variant: &str,
        mut parameters: BTreeMap<String, Value>,
        mut runs: Vec<Run>,
        note: &str,
    ) -> Result<f64, String> {
        let mut config = self.config.describe(self.mode);
        // Le poste de développement n'est pas le matériel de référence (R-2252).
        config.insert("reference_hardware".to_string(), false.into());
        config.insert(
            "kept_one_in".to_string(),
            thin(&mut runs, KEPT_SAMPLES).into(),
        );
        parameters.insert("variant".to_string(), variant.into());
        let result = BenchmarkResult::new(
            self.benchmark,
            self.args.commit.clone().unwrap_or_default(),
            self.args.date.clone().unwrap_or_default(),
            self.platform.clone(),
            config,
            parameters,
            runs,
        )
        .ok_or_else(|| format!("{variant} : aucun echantillon"))?;
        let us = |ns: u64| ns as f64 / 1e3;
        let stats = &result.stats;
        println!(
            "  {variant} : p50={:.1} p95={:.1} p99={:.1} µs{}{note}",
            us(stats.p50_ns),
            us(stats.p95_ns),
            us(stats.p99_ns),
            if note.is_empty() { "" } else { ", " }
        );
        if self.archives() {
            let path = archive(&result, &self.args.out)
                .map_err(|error| format!("{variant} : archivage echoue : {error}"))?;
            println!("    archive : {}", path.display());
        }
        Ok(result.stats.p50_ns as f64)
    }
}

/// Le code de sortie d'un banc : un cas en échec se nomme et l'emporte.
#[must_use]
pub fn finish(outcome: Result<(), String>) -> ExitCode {
    match outcome {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("  {message}");
            ExitCode::FAILURE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn args(out: std::path::PathBuf, commit: Option<&str>) -> cli::Args {
        cli::Args {
            out,
            commit: commit.map(str::to_owned),
            date: Some("2026-12-31T00:00:00Z".to_owned()),
            cpu: Some("processeur d'essai".to_owned()),
            normative: false,
        }
    }

    fn runs() -> Vec<Run> {
        let samples = KEPT_SAMPLES as u64 * 3;
        vec![
            Run {
                samples_ns: (0..samples).collect(),
            },
            Run {
                samples_ns: vec![7],
            },
        ]
    }

    #[test]
    fn t_a_case_is_archived_thinned_and_says_so() {
        let dir = std::env::temp_dir().join(format!("axion-session-{}", std::process::id()));
        let session = Session::new("B-19", args(dir.clone(), Some("abcdef")));
        let p50 = session
            .record("q3-001", BTreeMap::new(), runs(), "")
            .expect("archive");
        let file = walk(&dir).pop().expect("un fichier");
        let written: Value =
            serde_json::from_str(&std::fs::read_to_string(&file).expect("lecture")).expect("json");
        std::fs::remove_dir_all(&dir).expect("ménage");
        assert!(file.to_string_lossy().contains("q3-001"), "{file:?}");
        assert_eq!(written["config"]["kept_one_in"], 3);
        assert_eq!(written["config"]["reference_hardware"], false);
        assert_eq!(written["parameters"]["variant"], "q3-001");
        let kept = written["runs"][0]["samples_ns"].as_array().expect("liste");
        assert_eq!(kept.len(), KEPT_SAMPLES);
        assert_eq!((&kept[0], &kept[1]), (&Value::from(0), &Value::from(3)));
        assert_eq!(written["runs"][1]["samples_ns"][0], 7);
        assert_eq!(p50, written["stats"]["p50_ns"].as_f64().expect("p50"));
    }

    #[test]
    fn t_nothing_is_archived_without_a_commit() {
        let dir = std::env::temp_dir().join(format!("axion-session-vide-{}", std::process::id()));
        let session = Session::new("B-19", args(dir.clone(), None));
        session
            .record("q3-001", BTreeMap::new(), runs(), "")
            .expect("mesure");
        assert!(!dir.exists());
        assert!(session
            .record("vide", BTreeMap::new(), Vec::new(), "")
            .is_err());
    }

    fn walk(dir: &std::path::Path) -> Vec<std::path::PathBuf> {
        let mut files = Vec::new();
        for entry in std::fs::read_dir(dir).expect("dossier") {
            let path = entry.expect("entrée").path();
            if path.is_dir() {
                files.extend(walk(&path));
            } else {
                files.push(path);
            }
        }
        files
    }
}
