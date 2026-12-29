//! B-21 (PARTIE 30.2) : le coût d'un refit de collider selon la finesse du lattice et le nombre de chocs, donc de morceaux, puis un
//! tick au plafond de refits (voir `ax_bench::cases::refit`). Archive un résultat par cas, sa variante dans le nom.

use std::process::ExitCode;

use ax_bench::cases::refit::{measure_refits, parameters, CI};
use ax_bench::{archive, cli, BenchmarkResult, MeasureConfig, Platform};

/// Lattices comparés : le nombre de points que la découpe échantillonne.
const LATTICES: [[u8; 3]; 4] = [[5, 2, 5], [9, 2, 9], [13, 2, 11], [16, 4, 16]];

/// Chocs par tôle : un creux, puis une tôle froissée.
const IMPACTS: [u32; 3] = [1, 4, 16];

fn main() -> ExitCode {
    let help = format!(
        "bench-refit — B-21, coût d'un refit de collider\n\nUsage : bench-refit [OPTIONS]\n\n{}",
        cli::OPTIONS_HELP
    );
    let args = match cli::parse(&help) {
        Ok(args) => args,
        Err(message) => {
            eprintln!("bench-refit : {message}");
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
    println!("bench-refit : B-21, configuration {mode}");
    if !can_archive {
        println!("  archivage ignore : provenance incomplete (--commit, --date et --cpu requis)");
    }

    let case = |(colliders, lattice, impacts): (u32, [u8; 3], u32)| {
        let [x, y, z] = lattice;
        let variant = format!("{colliders:02}-{x:02}x{y:02}x{z:02}-{impacts:02}");
        let (runs, pieces) = measure_refits(colliders, lattice, impacts, &config);
        let mut described = config.describe(mode);
        // Le poste de développement n'est pas le matériel de référence (R-2252).
        described.insert("reference_hardware".to_string(), false.into());
        let mut parameters = parameters(colliders, lattice, impacts);
        parameters.insert("variant".to_string(), variant.clone().into());
        parameters.insert("pieces".to_string(), pieces.into());
        let result = BenchmarkResult::new(
            "B-21",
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
            "  {variant} : {colliders} refit(s), {pieces} convexes, p50={:.1} p95={:.1} p99={:.1} µs par tick, {:.1} µs par refit",
            us(s.p50_ns),
            us(s.p95_ns),
            us(s.p99_ns),
            us(s.p50_ns) / f64::from(colliders)
        );
        if can_archive {
            let path = archive(&result, &args.out)
                .map_err(|error| format!("{variant} : archivage echoue : {error}"))?;
            println!("    archive : {}", path.display());
        }
        Ok::<(), String>(())
    };

    let outcome = LATTICES
        .iter()
        .flat_map(|lattice| IMPACTS.map(|impacts| (1, *lattice, impacts)))
        .chain([CI])
        .try_for_each(case);
    match outcome {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("  {message}");
            ExitCode::FAILURE
        }
    }
}
