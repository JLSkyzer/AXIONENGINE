//! La sauvegarde du champ de déformation et de l'état de dommage à la frontière (ADR-241).
//!
//! L'écriture (`axion_deform_snapshot_write`) vide d'abord ce que les files de dommage et de déformation de l'assembly
//! attendent, puis écrit l'instantané des régions (22.3, version 2) et, **derrière lui**, l'état de dommage exact de chaque
//! part : points de santé, étape, énergies reçues. La lecture (`axion_deform_snapshot_apply`) sépare les deux. Un instantané
//! de portée 2 est une sauvegarde : les régions se relisent par nom, l'état de dommage est rendu tel quel, et le registre des
//! creux de C-41 est amorcé depuis le champ relu (ADR-235 D4). Les portées 0 et 1 sont celles du réseau : l'état de dommage
//! n'y est pas relu (INV-17 : le client ne tient pas la santé).
//!
//! ```text
//! section de parts, à la suite de l'instantané :
//!   nombre u16 | par part : rang u16 | étape u8 | 0 u8 | santé f32 | structure f64 | surface f64   (24 octets)
//!   longueur de la section u32 | « AXPD »
//! ```

use crate::context::Session;
use ax_deform::snapshot::{SCOPE_BY_NAME, VERSION};
use ax_deform::SnapshotError;
use ax_math::{Quat, Vec3};
use ax_model::dm::handle::Handle;
use ax_physics::{ImpactCells, ImpactTarget, PartDamageState, MAX_DENTS};

/// Les quatre derniers octets d'une section de parts.
const MAGIC: [u8; 4] = *b"AXPD";
/// Octets d'une part dans la section.
const RECORD: usize = 24;
/// Début du message de rapport d'une relecture par nom (`axion_last_error`).
pub(crate) const REPORT_PREFIX: &str = "E-7013 : restauration par nom";

/// Dit au champ quelles assemblies sont au repos physique : seules les actives comptent pour `budgets.max_deformed_assemblies`
/// (ADR-241 D8). Rien ne se compresse ni ne se réveille : un regard sur une épave n'a pas à payer à chaque tick.
pub(crate) fn mark_quiet(session: &mut Session) {
    let fields = session.deform().store.field_handles();
    let quiet: Vec<Handle> = fields
        .into_iter()
        .filter(|handle| session.physics().assembly_asleep(*handle) == Some(true))
        .collect();
    session.deform().store.set_quiet(&quiet);
}

/// L'instantané des régions, puis l'état de dommage : ce que `axion_deform_snapshot_write` rend (ADR-241 D4, D5).
///
/// Vide d'abord ce que les files attendent : une sauvegarde ne porte pas d'impact en vol. Rend `None` si l'assembly n'a ni
/// champ ni dommage déclaré.
pub(crate) fn write_saved(session: &mut Session, handle: Handle) -> Option<Vec<u8>> {
    let flushed = session.physics().flush_damage(handle);
    if flushed > 0 {
        let handed = session.physics().take_deform_impacts();
        session.deform().queue_damage(&handed);
    }
    let deform = session.deform();
    deform.persist.flushed += flushed as u64;
    deform.store.flush(handle);
    let mut bytes = Vec::new();
    let has_field = deform.store.write_snapshot(handle, None, &mut bytes);
    let parts = session.physics().export_part_damage(handle);
    if !has_field {
        // Une assembly qui a de la santé et pas de région garde sa santé : un instantané sans région la porte.
        parts.as_ref()?;
        bytes.extend_from_slice(&[VERSION, 0, 0, 0]);
    }
    if let Some(parts) = parts.filter(|parts| !parts.is_empty()) {
        append_parts(&parts, &mut bytes);
    }
    Some(bytes)
}

fn append_parts(parts: &[PartDamageState], out: &mut Vec<u8>) {
    let start = out.len();
    out.extend_from_slice(&(parts.len() as u16).to_le_bytes());
    for (rank, state) in parts.iter().enumerate() {
        out.extend_from_slice(&(rank as u16).to_le_bytes());
        out.push(state.stage);
        out.push(0);
        out.extend_from_slice(&state.health.to_le_bytes());
        out.extend_from_slice(&state.structure.to_le_bytes());
        out.extend_from_slice(&state.surface.to_le_bytes());
    }
    let length = (out.len() - start) as u32;
    out.extend_from_slice(&length.to_le_bytes());
    out.extend_from_slice(&MAGIC);
}

/// Les parts qu'une sauvegarde porte : leur rang et leur état.
type Saved = Vec<(u16, PartDamageState)>;

/// Sépare un instantané de sa section de parts. Rend les octets de l'instantané et, s'il y en a une, les parts.
fn split_parts(bytes: &[u8]) -> (&[u8], Option<Saved>) {
    let Some(tail) = bytes.len().checked_sub(8) else {
        return (bytes, None);
    };
    if bytes[tail + 4..] != MAGIC {
        return (bytes, None);
    }
    let length = u32::from_le_bytes(bytes[tail..tail + 4].try_into().expect("borne")) as usize;
    let Some(start) = tail.checked_sub(length).filter(|start| *start >= 4) else {
        return (bytes, None);
    };
    let section = &bytes[start..tail];
    let count = usize::from(u16::from_le_bytes([section[0], section[1]]));
    if section.len() != 2 + count * RECORD {
        return (bytes, None);
    }
    let parts = section[2..]
        .chunks_exact(RECORD)
        .map(|r| {
            let f32_at = |at: usize| f32::from_le_bytes(r[at..at + 4].try_into().expect("borne"));
            let f64_at = |at: usize| f64::from_le_bytes(r[at..at + 8].try_into().expect("borne"));
            (
                u16::from_le_bytes([r[0], r[1]]),
                PartDamageState {
                    stage: r[2],
                    health: f32_at(4),
                    structure: f64_at(8),
                    surface: f64_at(16),
                },
            )
        })
        .collect();
    (&bytes[..start], Some(parts))
}

/// Ce que `axion_deform_snapshot_apply` fait d'un instantané (ADR-241 D2, D4, D6).
///
/// # Erreurs
///
/// [`SnapshotError`] ; le champ n'a alors pas changé.
pub(crate) fn apply_saved(
    session: &mut Session,
    handle: Handle,
    bytes: &[u8],
) -> Result<(), SnapshotError> {
    let (snapshot, parts) = split_parts(bytes);
    if snapshot.get(1) != Some(&SCOPE_BY_NAME) {
        // Le réseau : le champ seul, strict ; la santé reste au serveur.
        return session.deform().store.apply_snapshot(handle, snapshot);
    }
    let regionless = session.deform().store.region_count(handle).is_none();
    if regionless && session.physics().export_part_damage(handle).is_none() {
        // Ni région ni dommage déclaré : l'assembly est inconnue de ce côté, il n'y a rien à lui rendre.
        return Err(SnapshotError::Unknown);
    }
    let mut message = Vec::new();
    if regionless {
        // Une assembly sans région garde sa santé : l'instantané vide qui la porte n'a rien à relire.
        if snapshot != [VERSION, SCOPE_BY_NAME, 0, 0] {
            return Err(SnapshotError::Unknown);
        }
    } else {
        let report = session.deform().store.restore_snapshot(handle, snapshot)?;
        let stats = &mut session.deform().persist;
        stats.restored += u64::from(report.restored);
        stats.resampled += u64::from(report.resampled);
        stats.unknown += report.unknown.len() as u64;
        stats.rejected += report.rejected.len() as u64;
        message.push(format!(
            "{} régions relues, {} ré-échantillonnées",
            report.restored, report.resampled
        ));
        let named = |label: &str, hashes: &[u64]| {
            (!hashes.is_empty()).then(|| {
                let list: Vec<String> = hashes.iter().map(|h| format!("{h:016x}")).collect();
                format!("{label} [{}]", list.join(", "))
            })
        };
        message.extend(named(
            "laissées de côté (absentes de la definition)",
            &report.unknown,
        ));
        message.extend(named("rejetées (champ impossible)", &report.rejected));
        if report.exact() {
            message.clear();
        }
    }
    if let Some(parts) = parts {
        let (_, ignored) = session.physics().restore_part_damage(handle, &parts);
        session.deform().persist.parts_ignored += u64::from(ignored);
        if ignored > 0 {
            message.push(format!(
                "{ignored} parts d'état impossible laissées de côté"
            ));
        }
    }
    if !regionless {
        let seeded = seed_dents(session, handle);
        session.deform().persist.dents_seeded += u64::from(seeded);
    }
    if message.is_empty() {
        session.clear_last_error_with(REPORT_PREFIX);
    } else {
        session.set_last_error(format!("{REPORT_PREFIX} : {}", message.join(" ; ")));
    }
    Ok(())
}

/// Un nœud déplacé d'un champ relu, candidat à un creux du registre.
struct Candidate {
    depth: f32,
    region: u16,
    node: usize,
    point: Vec3,
    radius: f32,
}

/// Les plus profonds d'abord ; à profondeur égale, par région puis par nœud : l'ordre ne dépend de rien d'autre, et ce que
/// `MAX_DENTS` retient est toujours le même.
fn deepest_first(candidates: &mut [Candidate]) {
    candidates.sort_by(|a, b| {
        b.depth
            .total_cmp(&a.depth)
            .then(a.region.cmp(&b.region))
            .then(a.node.cmp(&b.node))
    });
}

/// Le champ vient d'être réparé : le registre des creux redit ce qu'il en reste, et une charge posée enfonce de nouveau ce qui a été
/// redressé (ADR-235 D4).
pub(crate) fn redent(session: &mut Session, handle: Handle, part: Option<u16>) {
    session.physics().clear_dents(handle, part);
    seed_dents(session, handle);
}

/// Amorce le registre des creux de C-41 depuis le champ (ADR-235 D4, ADR-241 D6) : une charge posée sur un champ
/// relu ne le recreuse pas. Un creux par nœud déplacé : son point est le nœud au repos, sa profondeur le déplacement
/// plastique, son rayon la maille de la région. Les plus profonds d'abord, au plus `MAX_DENTS`. Rend le nombre amorcé.
fn seed_dents(session: &mut Session, handle: Handle) -> u32 {
    let Some(definition) = session.deform().store.definition(handle).cloned() else {
        return 0;
    };
    let Some(source) = session.deform().source(handle).cloned() else {
        // Les régions sont venues d'une commande : la maille que les chocs voient n'est pas connue, rien n'est amorcé.
        return 0;
    };
    let mut candidates = Vec::new();
    let mut targets = Vec::new();
    for (rank, region) in definition.regions().iter().enumerate() {
        let Some(plastic) = session.deform().store.plastic(handle, rank as u16) else {
            continue;
        };
        targets.push(source.compiled.cells(rank).map(|cells| ImpactTarget {
            part: region.part(),
            region: rank as u16,
            cells: Some(ImpactCells {
                center: Vec3::from_array(cells.center),
                rotation: Quat::from_array(cells.rotation),
                half: Vec3::from_array(cells.half),
                resolution: cells.resolution,
                thickness: cells.thickness,
                max_disp: cells.max_disp,
            }),
            ..ImpactTarget::default()
        }));
        let lattice = region.lattice();
        let [rx, ry, _] = lattice.res().map(usize::from);
        let step = region.law().step();
        for (node, q) in plastic.iter().enumerate().filter(|(_, q)| **q != [0; 3]) {
            let v = q.map(|c| ax_det::dequantize_i8(c, step));
            let depth = (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt();
            let (x, y, z) = (node % rx, node / rx % ry, node / (rx * ry));
            candidates.push(Candidate {
                depth,
                region: rank as u16,
                node,
                point: Vec3::from_array(lattice.node(x, y, z)),
                radius: lattice.cell_size(),
            });
        }
    }
    deepest_first(&mut candidates);
    let mut seeded = 0;
    for candidate in candidates.iter().take(MAX_DENTS) {
        let Some(target) = &targets[usize::from(candidate.region)] else {
            continue;
        };
        if session.physics().seed_dent(
            handle,
            target,
            candidate.point,
            candidate.radius,
            candidate.depth,
        ) {
            seeded += 1;
        }
    }
    seeded
}

#[cfg(test)]
mod tests {
    use super::*;

    fn states() -> Vec<PartDamageState> {
        vec![
            PartDamageState {
                health: 12.5,
                stage: 2,
                structure: 1.0e9,
                surface: 3.5,
            },
            PartDamageState {
                health: 0.0,
                stage: 4,
                structure: 70_000.25,
                surface: 0.0,
            },
        ]
    }

    #[test]
    fn la_section_de_parts_se_relit_a_l_identique_et_laisse_l_instantane_intact() {
        let snapshot = [VERSION, SCOPE_BY_NAME, 0, 0];
        let mut bytes = snapshot.to_vec();
        append_parts(&states(), &mut bytes);
        let (rest, parts) = split_parts(&bytes);
        assert_eq!(rest, snapshot);
        let parts = parts.expect("section");
        assert_eq!(parts.len(), 2);
        assert_eq!(parts[0], (0, states()[0]));
        assert_eq!(parts[1], (1, states()[1]));
        // Plus de 65 504 J : l'énergie ne plafonne pas (ADR-241 D4).
        assert!(parts[0].1.structure > 65_504.0);
    }

    #[test]
    fn les_creux_se_retiennent_du_plus_profond_au_moins_profond_puis_par_region_et_par_noeud() {
        let candidate = |depth: f32, region: u16, node: usize| Candidate {
            depth,
            region,
            node,
            point: Vec3::ZERO,
            radius: 0.1,
        };
        let mut candidates = vec![
            candidate(0.1, 0, 0),
            candidate(0.3, 1, 2),
            candidate(0.3, 0, 7),
            candidate(0.3, 1, 1),
            candidate(0.2, 0, 3),
        ];
        deepest_first(&mut candidates);
        let order: Vec<(u16, usize)> = candidates.iter().map(|c| (c.region, c.node)).collect();
        assert_eq!(order, vec![(0, 7), (1, 1), (1, 2), (0, 3), (0, 0)]);
    }

    #[test]
    fn un_instantane_sans_section_ou_a_la_section_abimee_n_en_a_pas() {
        let snapshot = [VERSION, SCOPE_BY_NAME, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9];
        assert_eq!(split_parts(&snapshot), (&snapshot[..], None));
        let mut bytes = snapshot[..4].to_vec();
        append_parts(&states(), &mut bytes);
        // Longueur démentie, magie absente, section tronquée : rien n'est pris pour une section.
        let mut wrong = bytes.clone();
        let at = wrong.len() - 8;
        wrong[at] ^= 1;
        assert!(split_parts(&wrong).1.is_none());
        let mut magic = bytes.clone();
        *magic.last_mut().expect("octet") = b'X';
        assert!(split_parts(&magic).1.is_none());
        assert!(split_parts(&bytes[..bytes.len() - 1]).1.is_none());
        assert!(split_parts(&[]).1.is_none());
    }
}
