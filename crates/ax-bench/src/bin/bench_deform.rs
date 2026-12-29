//! B-19 (PARTIE 30.2) : le temps de la déformation par impact et par nœud, à chaque niveau de qualité, puis selon le nombre de
//! threads (voir `ax_bench::cases::deformation`). Archive un résultat par cas, sa variante dans le nom.

use std::process::ExitCode;

use ax_bench::cases::deformation::{measure_tick, parameters, RESOLUTION};
use ax_bench::{archive, cli, BenchmarkResult, MeasureConfig, Platform};
use ax_deform::{DeformLevel, Pool, Serial};
use ax_jobs::{CpuShare, JobBudgets, JobSystem, Side, WorkerPolicy};

/// Chocs par tick des cas à une assembly : la pente entre les deux est le coût d'un impact.
const IMPACTS: [u32; 2] = [1, 65];

/// Assemblies du passage à l'échelle, et leurs chocs.
const CRASH: (u32, u32) = (100, 8);

/// Workers du pool, en plus du thread appelant.
const WORKERS: [u32; 4] = [0, 1, 3, 7];

fn main() -> ExitCode {
    let help = format!(
        "bench-deform — B-19, coût d'un impact par niveau de qualité, et passage à l'échelle\n\n\
         Usage : bench-deform [OPTIONS]\n\n{}",
        cli::OPTIONS_HELP
    );
    let args = match cli::parse(&help) {
        Ok(args) => args,
        Err(message) => {
            eprintln!("bench-deform : {message}");
            return ExitCode::from(2);
        }
    };
    let (config, mode) = if args.normative {
        (MeasureConfig::NORMATIVE, "normative")
    } else {
        (MeasureConfig::QUICK, "rapide")
    };
    let mut platform = Platform::detect();
    if let Some(cpu) = &args.cpu {
        platform.cpu = cpu.clone();
    }
    let can_archive =
        args.commit.is_some() && args.date.is_some() && !platform.cpu.trim().is_empty();
    println!("bench-deform : B-19, configuration {mode}");
    if !can_archive {
        println!("  archivage ignore : provenance incomplete (--commit, --date et --cpu requis)");
    }

    // Mesure un cas, l'archive et rend son p50, en nanosecondes par tick.
    let case = |variant: String, (assemblies, impacts), level, workers: u32| {
        let pool = (workers > 0).then(|| {
            let policy = WorkerPolicy {
                cores: WorkerPolicy::available_cores(),
                side: Side::Server,
                max_workers: workers,
                cpu_share: CpuShare::Fixed(workers),
                third_party_present: false,
            };
            JobSystem::new(&policy, JobBudgets::default()).expect("pool")
        });
        let runs = match &pool {
            Some(jobs) => measure_tick(assemblies, impacts, level, &Pool(jobs), &config),
            None => measure_tick(assemblies, impacts, level, &Serial, &config),
        };
        let mut described = config.describe(mode);
        // Le poste de développement n'est pas le matériel de référence (R-2252).
        described.insert("reference_hardware".to_string(), false.into());
        let threads = pool.as_ref().map_or(1, |jobs| jobs.workers() + 1);
        let mut parameters = parameters(assemblies, impacts, level, threads);
        parameters.insert("variant".to_string(), variant.clone().into());
        let result = BenchmarkResult::new(
            "B-19",
            args.commit.clone().unwrap_or_default(),
            args.date.clone().unwrap_or_default(),
            platform.clone(),
            described,
            parameters,
            runs,
        )
        .ok_or_else(|| format!("{variant} : aucun echantillon"))?;
        let us = |ns: u64| ns as f64 / 1e3;
        let s = &result.stats;
        println!(
            "  {variant} : p50={:.1} p95={:.1} p99={:.1} µs par tick, {threads} thread(s)",
            us(s.p50_ns),
            us(s.p95_ns),
            us(s.p99_ns)
        );
        if can_archive {
            let path = archive(&result, &args.out)
                .map_err(|error| format!("{variant} : archivage echoue : {error}"))?;
            println!("    archive : {}", path.display());
        }
        Ok::<f64, String>(s.p50_ns as f64)
    };

    let outcome = (|| {
        let nodes: u32 = RESOLUTION.iter().map(|r| u32::from(*r)).product();
        for level in DeformLevel::ALL {
            let rank = level as u8;
            let [few, many] = [
                case(
                    format!("q{rank}-{:03}", IMPACTS[0]),
                    (1, IMPACTS[0]),
                    level,
                    0,
                )?,
                case(
                    format!("q{rank}-{:03}", IMPACTS[1]),
                    (1, IMPACTS[1]),
                    level,
                    0,
                )?,
            ];
            let slope = (many - few) / f64::from(IMPACTS[1] - IMPACTS[0]);
            println!(
                "    Q-{rank} : {:.2} µs par impact de plus, {:.2} ns par nœud de la grille",
                slope / 1e3,
                slope / f64::from(nodes)
            );
        }
        for workers in WORKERS {
            case(
                format!("crash-{:02}", workers + 1),
                CRASH,
                DeformLevel::default(),
                workers,
            )?;
        }
        Ok::<(), String>(())
    })();
    match outcome {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("  {message}");
            ExitCode::FAILURE
        }
    }
}
