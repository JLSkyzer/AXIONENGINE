//! B-24 (PARTIE 30.2) : les octets, le temps d'écriture et le temps de relecture de la persistance du champ de déformation, pour
//! 1, 8 et 32 régions pleines de 16 nœuds par axe (voir `ax_bench::cases::persistence`). Archive un résultat par cas, sa
//! variante dans le nom.

use std::process::ExitCode;

use ax_bench::cases::persistence::{measure_restore, measure_write, parameters, REGIONS};
use ax_bench::session::{finish, Session};

fn main() -> ExitCode {
    let session = match Session::open(
        "bench-persist",
        "B-24",
        "persistance du champ de déformation",
    ) {
        Ok(session) => session,
        Err(code) => return code,
    };
    finish(
        REGIONS
            .iter()
            .flat_map(|regions| ["write", "restore"].map(|operation| (*regions, operation)))
            .try_for_each(|(regions, operation)| {
                let (runs, bytes) = if operation == "write" {
                    measure_write(regions, session.config())
                } else {
                    measure_restore(regions, session.config())
                };
                session
                    .record(
                        &format!("{regions:02}-{operation}"),
                        parameters(regions, operation, bytes),
                        runs,
                        &format!("{bytes} octets"),
                    )
                    .map(|_| ())
            }),
    )
}
