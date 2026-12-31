//! B-18 (PARTIE 30.2) : le solveur d'impacts. Un tick qui résout 64, 512 et 2 048 impacts extérieurs, le même avec la répartition
//! du dommage, et un tick de 16, 64 et 256 caisses qui glissent, solveur éteint puis allumé (voir `ax_bench::cases::impacts`).
//! Archive un résultat par cas, sa variante dans le nom.

use std::process::ExitCode;

use ax_bench::cases::impacts::{
    contact_parameters, external_parameters, measure_contacts, measure_external, CAISSES, IMPACTS,
};
use ax_bench::session::{finish, Session};

fn main() -> ExitCode {
    let session = match Session::open("bench-impacts", "B-18", "solveur d'impacts") {
        Ok(session) => session,
        Err(code) => return code,
    };
    let external = |damage: bool| {
        let name = if damage { "dommage" } else { "impacts" };
        let mut first = None;
        for count in IMPACTS {
            let p50 = session.record(
                &format!("{name}-{count:04}"),
                external_parameters(count, damage),
                measure_external(count, damage, session.config()),
                "",
            )?;
            let (from, base) = *first.get_or_insert((count, p50));
            if count > from {
                let slope = (p50 - base) / f64::from(count - from) / 1e3;
                println!("    {slope:.2} µs par impact de plus qu'à {from}");
            }
        }
        Ok::<(), String>(())
    };
    finish((|| {
        external(false)?;
        external(true)?;
        for boxes in CAISSES {
            for enabled in [false, true] {
                let state = if enabled { "allume" } else { "eteint" };
                session.record(
                    &format!("caisses-{boxes:03}-{state}"),
                    contact_parameters(boxes, enabled),
                    measure_contacts(boxes, enabled, session.config()),
                    "",
                )?;
            }
        }
        Ok(())
    })())
}
