//! B-19 (PARTIE 30.2) : le temps de la déformation par impact et par nœud, à chaque niveau de qualité, puis selon le nombre de
//! threads (voir `ax_bench::cases::deformation`). Archive un résultat par cas, sa variante dans le nom.

use std::process::ExitCode;

use ax_bench::cases::deformation::{measure_tick, parameters, RESOLUTION};
use ax_bench::session::{finish, pool, threads, Session, WORKERS};
use ax_deform::{DeformLevel, Pool, Serial};

/// Chocs par tick des cas à une assembly : la pente entre les deux est le coût d'un impact.
const IMPACTS: [u32; 2] = [1, 65];

/// Assemblies du passage à l'échelle, et leurs chocs.
const CRASH: (u32, u32) = (100, 8);

fn main() -> ExitCode {
    let session = match Session::open(
        "bench-deform",
        "B-19",
        "coût d'un impact par niveau de qualité, et passage à l'échelle",
    ) {
        Ok(session) => session,
        Err(code) => return code,
    };

    // Mesure un cas, l'archive et rend son p50, en nanosecondes par tick.
    let case = |variant: String, (assemblies, impacts), level, workers: u32| {
        let pool = pool(workers);
        let runs = match &pool {
            Some(jobs) => measure_tick(assemblies, impacts, level, &Pool(jobs), session.config()),
            None => measure_tick(assemblies, impacts, level, &Serial, session.config()),
        };
        let threads = threads(pool.as_ref());
        session.record(
            &variant,
            parameters(assemblies, impacts, level, threads),
            runs,
            &format!("{threads} thread(s)"),
        )
    };

    finish((|| {
        let nodes: u32 = RESOLUTION.iter().map(|r| u32::from(*r)).product();
        for level in DeformLevel::ALL {
            let rank = level as u8;
            let measured =
                |impacts: u32| case(format!("q{rank}-{impacts:03}"), (1, impacts), level, 0);
            let (few, many) = (measured(IMPACTS[0])?, measured(IMPACTS[1])?);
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
        Ok(())
    })())
}
