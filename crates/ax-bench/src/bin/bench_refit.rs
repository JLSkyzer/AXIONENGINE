//! B-21 (PARTIE 30.2) : le coût d'un refit de collider selon la finesse du lattice et le nombre de chocs, donc de morceaux, puis un
//! tick au plafond de refits selon le nombre de threads (voir `ax_bench::cases::refit`). Archive un résultat par cas, sa variante
//! dans le nom.

use std::process::ExitCode;

use ax_bench::cases::refit::{measure_refits, parameters, CI};
use ax_bench::session::{finish, pool, threads, Session, WORKERS};

/// Lattices comparés : le nombre de points que la découpe échantillonne.
const LATTICES: [[u8; 3]; 4] = [[5, 2, 5], [9, 2, 9], [13, 2, 11], [16, 4, 16]];

/// Chocs par tôle : un creux, puis une tôle froissée.
const IMPACTS: [u32; 3] = [1, 4, 16];

fn main() -> ExitCode {
    let session = match Session::open("bench-refit", "B-21", "coût d'un refit de collider") {
        Ok(session) => session,
        Err(code) => return code,
    };
    let one = LATTICES
        .iter()
        .flat_map(|lattice| IMPACTS.map(|impacts| ((1, *lattice, impacts), 0)));
    finish(
        one.chain(WORKERS.map(|workers| (CI, workers)))
            .try_for_each(|(case, workers)| {
                let pool = pool(workers);
                let threads = threads(pool.as_ref());
                let (runs, pieces) = measure_refits(case, pool.as_ref(), session.config());
                let mut parameters = parameters(case, threads);
                parameters.insert("pieces".to_string(), pieces.into());
                let (colliders, [x, y, z], impacts) = case;
                let p50 = session.record(
                    &format!("{colliders:02}-{x:02}x{y:02}x{z:02}-{impacts:02}-t{threads}"),
                    parameters,
                    runs,
                    &format!("{colliders} refit(s), {pieces} convexes, {threads} thread(s)"),
                )?;
                println!("    {:.1} µs par refit", p50 / 1e3 / f64::from(colliders));
                Ok(())
            }),
    )
}
