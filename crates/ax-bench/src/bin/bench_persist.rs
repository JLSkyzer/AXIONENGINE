//! B-24 (PARTIE 30.2) : les octets, le temps d'écriture et le temps de relecture de la persistance du champ de déformation, pour
//! 1, 8 et 32 régions pleines de 16 nœuds par axe (voir `ax_bench::cases::persistence`). Archive un résultat par cas, sa
//! variante dans le nom.

use std::process::ExitCode;

use ax_bench::cases::persistence::{measure_restore, measure_write, parameters, REGIONS};
use ax_bench::{archive, cli, BenchmarkResult, MeasureConfig, Platform};

fn main() -> ExitCode {
    let help = format!(
        "bench-persist — B-24, persistance du champ de déformation\n\nUsage : bench-persist [OPTIONS]\n\n{}",
        cli::OPTIONS_HELP
    );
    let args = match cli::parse(&help) {
        Ok(args) => args,
        Err(message) => {
            eprintln!("bench-persist : {message}");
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
    println!("bench-persist : B-24, configuration {mode}");
    if !can_archive {
        println!("  archivage ignore : provenance incomplete (--commit, --date et --cpu requis)");
    }

    let case = |(regions, operation): (u16, &str)| {
        let variant = format!("{regions:02}-{operation}");
        let (runs, bytes) = if operation == "write" {
            measure_write(regions, &config)
        } else {
            measure_restore(regions, &config)
        };
        let mut described = config.describe(mode);
        // Le poste de développement n'est pas le matériel de référence (R-2252).
        described.insert("reference_hardware".to_string(), false.into());
        let mut parameters = parameters(regions, operation, bytes);
        parameters.insert("variant".to_string(), variant.clone().into());
        let result = BenchmarkResult::new(
            "B-24",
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
            "  {variant} : {bytes} octets, p50={:.1} p95={:.1} p99={:.1} µs",
            us(s.p50_ns),
            us(s.p95_ns),
            us(s.p99_ns)
        );
        if can_archive {
            let path = archive(&result, &args.out)
                .map_err(|error| format!("{variant} : archivage echoue : {error}"))?;
            println!("    archive : {}", path.display());
        }
        Ok::<(), String>(())
    };

    let outcome = REGIONS
        .iter()
        .flat_map(|regions| ["write", "restore"].map(|operation| (*regions, operation)))
        .try_for_each(case);
    match outcome {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("  {message}");
            ExitCode::FAILURE
        }
    }
}
