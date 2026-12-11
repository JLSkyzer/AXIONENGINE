//! B-04 (PARTIE 30.2) : le temps d'un tick de simulation selon le nombre de véhicules qui roulent (voir
//! `ax_bench::cases::vehicles`). Archive un résultat par nombre de véhicules, sa variante dans le nom.

use std::process::ExitCode;

use ax_bench::cases::vehicles::{measure_count, COUNTS, TICKS_PER_SAMPLE};
use ax_bench::{archive, cli, BenchmarkResult, MeasureConfig, Platform};

fn main() -> ExitCode {
    let help = format!(
        "bench-vehicles — B-04, temps par véhicule et passage à l'échelle\n\n\
         Usage : bench-vehicles [OPTIONS]\n\n{}",
        cli::OPTIONS_HELP
    );
    let args = match cli::parse(&help) {
        Ok(args) => args,
        Err(message) => {
            eprintln!("bench-vehicles : {message}");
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
    println!("bench-vehicles : B-04, configuration {mode}");
    if !can_archive {
        println!("  archivage ignore : provenance incomplete (--commit, --date et --cpu requis)");
    }
    for count in COUNTS {
        let runs = measure_count(count, &config);
        let parameters = [
            ("vehicles", count.into()),
            ("variant", format!("vehicles-{count:03}").into()),
            ("ticks_per_sample", TICKS_PER_SAMPLE.into()),
            ("tick_hz", 20.into()),
        ]
        .into_iter()
        .map(|(name, value): (&str, serde_json::Value)| (name.to_string(), value))
        .collect();
        let Some(result) = BenchmarkResult::new(
            "B-04",
            args.commit.clone().unwrap_or_default(),
            args.date.clone().unwrap_or_default(),
            platform.clone(),
            {
                // Le poste de développement n'est pas le matériel de référence : R-2252 ne laisse pas publier
                // ces chiffres comme tels (ADR-131, ADR-133 D2).
                let mut described = config.describe(mode);
                described.insert("reference_hardware".to_string(), false.into());
                described
            },
            parameters,
            runs,
        ) else {
            eprintln!("  {count} véhicules : aucun echantillon");
            return ExitCode::FAILURE;
        };
        let s = &result.stats;
        let tick = |ns: u64| ns as f64 / f64::from(TICKS_PER_SAMPLE) / 1e6;
        println!(
            "  {count} véhicules : tick p50={:.3} p95={:.3} p99={:.3} ms ; p50 par véhicule {:.1} µs ; {} échantillons",
            tick(s.p50_ns),
            tick(s.p95_ns),
            tick(s.p99_ns),
            tick(s.p50_ns) * 1e3 / f64::from(count),
            result.runs.iter().map(|run| run.samples_ns.len()).sum::<usize>()
        );
        if can_archive {
            match archive(&result, &args.out) {
                Ok(path) => println!("    archive : {}", path.display()),
                Err(error) => {
                    eprintln!("    archivage echoue : {error}");
                    return ExitCode::FAILURE;
                }
            }
        }
    }
    ExitCode::SUCCESS
}
