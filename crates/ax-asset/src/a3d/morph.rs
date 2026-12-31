//! Section `MORF` : les cibles de forme d'un asset (PARTIE 7.3, 14.8, R-1261, ADR-247).
//!
//! Écrite seulement si la source en porte. Disposition, en petit-boutiste :
//!
//! ```text
//! u32 disposition (MORF_LAYOUT)
//! u32 target_count
//! u32 entry_count
//! u32 names_bytes
//! cible[target_count]    16 octets : u32 première entrée, u32 entrées, u32 début du nom, u32 octets du nom
//! entrée[entry_count]    28 octets : u32 sommet, f32×3 déplacement, f32×3 déplacement de la normale
//! octets des noms        UTF-8, l'un après l'autre
//! ```
//!
//! Une cible ne liste que les sommets qu'elle bouge, par rang **croissant** dans la table des sommets de `GEOM`. Section du client
//! seul (R-041) : rien de ce que le serveur calcule n'en dépend.

use super::{A3dError, SectionTag};
use crate::morph::{MorphDelta, MorphPool};

/// Disposition de la section, en tête de son contenu.
pub const MORF_LAYOUT: u32 = 1;

/// En-tête de la section : quatre mots.
const HEADER_BYTES: usize = 16;

/// Une cible dans la table.
const TARGET_BYTES: usize = 16;

/// Un sommet bougé.
const ENTRY_BYTES: usize = 28;

/// Une cible de forme décodée.
#[derive(Debug, Clone, PartialEq)]
pub struct MorphTarget {
    /// Son nom dans le modèle.
    pub name: String,
    /// Les sommets qu'elle bouge, par rang croissant, et ce qu'elle leur fait à plein poids.
    pub entries: Vec<(u32, MorphDelta)>,
}

/// Les octets de la section, ou `None` : l'asset n'a pas de cible.
///
/// # Errors
///
/// [`A3dError::SectionUnwritable`] si un dénombrement ne tient pas dans un `u32`.
pub fn encode_morphs(pool: &MorphPool, rows: &[u32]) -> Result<Option<Vec<u8>>, A3dError> {
    if pool.names().is_empty() {
        return Ok(None);
    }
    let word = |value: usize| {
        u32::try_from(value).map_err(|_| A3dError::SectionUnwritable(SectionTag::MORF))
    };
    let (mut targets, mut entries, mut names) = (Vec::new(), Vec::new(), Vec::new());
    for (rank, name) in pool.names().iter().enumerate() {
        let first = entries.len() / ENTRY_BYTES;
        for (vertex, row) in rows.iter().enumerate() {
            let delta = pool.row(*row)[rank];
            if delta.is_zero() {
                continue;
            }
            entries.extend_from_slice(&word(vertex)?.to_le_bytes());
            for value in delta.position.iter().chain(&delta.normal) {
                entries.extend_from_slice(&value.to_le_bytes());
            }
        }
        let count = entries.len() / ENTRY_BYTES - first;
        for value in [first, count, names.len(), name.len()] {
            targets.extend_from_slice(&word(value)?.to_le_bytes());
        }
        names.extend_from_slice(name.as_bytes());
    }
    let mut out = Vec::with_capacity(HEADER_BYTES + targets.len() + entries.len() + names.len());
    out.extend_from_slice(&MORF_LAYOUT.to_le_bytes());
    for value in [pool.names().len(), entries.len() / ENTRY_BYTES, names.len()] {
        out.extend_from_slice(&word(value)?.to_le_bytes());
    }
    out.extend_from_slice(&targets);
    out.extend_from_slice(&entries);
    out.extend_from_slice(&names);
    Ok(Some(out))
}

/// Décode une section `MORF` venue d'un fichier qu'on ne croit pas sur parole.
///
/// # Errors
///
/// [`A3dError::MalformedSection`] au premier écart : disposition inconnue, taille qui ne suit pas les dénombrements, entrées d'une
/// cible hors de la table ou pas dans l'ordre des sommets, sommet au-delà de `vertex_count`, déplacement non fini, nom hors de la
/// table ou pas en UTF-8.
pub fn decode_morphs(bytes: &[u8], vertex_count: usize) -> Result<Vec<MorphTarget>, A3dError> {
    if bytes.len() < HEADER_BYTES {
        return Err(malformed("en-tête tronqué"));
    }
    if word_at(bytes, 0) != MORF_LAYOUT as usize {
        return Err(malformed("disposition inconnue"));
    }
    let [target_count, entry_count, names_bytes] = [4, 8, 12].map(|at| word_at(bytes, at));
    // Vérifié avant toute allocation (R-901).
    let entries_start = target_count
        .checked_mul(TARGET_BYTES)
        .and_then(|targets| targets.checked_add(HEADER_BYTES));
    let names_start = entries_start.and_then(|start| {
        entry_count
            .checked_mul(ENTRY_BYTES)
            .and_then(|entries| entries.checked_add(start))
    });
    let end = names_start.and_then(|start| start.checked_add(names_bytes));
    let (Some(entries_start), Some(names_start), Some(end)) = (entries_start, names_start, end)
    else {
        return Err(malformed("dénombrements démesurés"));
    };
    if end != bytes.len() {
        return Err(malformed("taille incohérente avec les dénombrements"));
    }
    (0..target_count)
        .map(|rank| {
            let at = HEADER_BYTES + rank * TARGET_BYTES;
            let [first, count, name, name_bytes] =
                [0, 4, 8, 12].map(|field| word_at(bytes, at + field));
            if first
                .checked_add(count)
                .is_none_or(|last| last > entry_count)
            {
                return Err(malformed("entrées d'une cible hors de la table"));
            }
            let name = names_start
                .checked_add(name)
                .and_then(|from| Some(from..from.checked_add(name_bytes)?))
                .and_then(|range| bytes.get(range))
                .and_then(|raw| core::str::from_utf8(raw).ok())
                .ok_or_else(|| malformed("nom d'une cible illisible"))?;
            let mut entries = Vec::with_capacity(count);
            let mut previous = None;
            for entry in first..first + count {
                let at = entries_start + entry * ENTRY_BYTES;
                let vertex = word_at(bytes, at);
                if vertex >= vertex_count || previous.is_some_and(|last| vertex <= last) {
                    return Err(malformed(
                        "sommet d'une cible hors de l'asset, ou pas à son rang",
                    ));
                }
                previous = Some(vertex);
                let [px, py, pz, nx, ny, nz] = [4, 8, 12, 16, 20, 24]
                    .map(|field| f32::from_bits(word_at(bytes, at + field) as u32));
                let delta = MorphDelta {
                    position: [px, py, pz],
                    normal: [nx, ny, nz],
                };
                if !delta
                    .position
                    .iter()
                    .chain(&delta.normal)
                    .all(|value| value.is_finite())
                {
                    return Err(malformed("déplacement non fini"));
                }
                entries.push((vertex as u32, delta));
            }
            Ok(MorphTarget {
                name: name.to_owned(),
                entries,
            })
        })
        .collect()
}

fn malformed(detail: &'static str) -> A3dError {
    A3dError::MalformedSection {
        tag: SectionTag::MORF,
        detail,
    }
}

/// Le mot de quatre octets à cette place, que l'appelant a vérifiée.
fn word_at(bytes: &[u8], at: usize) -> usize {
    u32::from_le_bytes([bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]]) as usize
}

#[cfg(test)]
mod tests {
    use super::*;

    fn delta(x: f32) -> MorphDelta {
        MorphDelta {
            position: [x, 0.0, 0.0],
            normal: [0.0, x / 2.0, 0.0],
        }
    }

    /// Deux cibles sur quatre sommets : la première bouge les sommets 1 et 3, la seconde le 3.
    fn table() -> Vec<u8> {
        let mut pool = MorphPool::new(vec!["creux".into(), "pli é".into()]);
        let one = pool.intern(&[delta(1.0), delta(0.0)]);
        let both = pool.intern(&[delta(2.0), delta(3.0)]);
        encode_morphs(&pool, &[0, one, 0, both])
            .expect("écrite")
            .expect("deux cibles")
    }

    #[test]
    fn t1701_la_section_se_relit_sans_ce_que_rien_ne_bouge() {
        let targets = decode_morphs(&table(), 4).expect("relue");
        assert_eq!(targets.len(), 2);
        assert_eq!(targets[0].name, "creux");
        assert_eq!(targets[0].entries, [(1, delta(1.0)), (3, delta(2.0))]);
        assert_eq!(targets[1].name, "pli é");
        assert_eq!(targets[1].entries, [(3, delta(3.0))]);
    }

    #[test]
    fn t1701_sans_cible_la_section_ne_s_ecrit_pas() {
        assert_eq!(encode_morphs(&MorphPool::default(), &[]), Ok(None));
    }

    #[test]
    fn t1701_une_section_corrompue_se_refuse() {
        let bonne = table();
        assert!(
            decode_morphs(&bonne[..bonne.len() - 1], 4).is_err(),
            "tronquée"
        );
        assert!(decode_morphs(&bonne[..8], 4).is_err(), "sans en-tête");
        assert!(
            decode_morphs(&bonne, 3).is_err(),
            "un sommet que l'asset n'a pas"
        );
        let change = |at: usize, value: u32| {
            let mut bytes = bonne.clone();
            bytes[at..at + 4].copy_from_slice(&value.to_le_bytes());
            decode_morphs(&bytes, 4)
        };
        assert!(change(0, MORF_LAYOUT + 1).is_err(), "disposition");
        assert!(change(4, u32::MAX).is_err(), "cibles démesurées");
        assert!(
            change(HEADER_BYTES + 4, 9).is_err(),
            "entrées hors de la table"
        );
        assert!(
            change(HEADER_BYTES + 12, 999).is_err(),
            "nom hors de la table"
        );
        let entries = HEADER_BYTES + 2 * TARGET_BYTES;
        assert!(
            change(entries + ENTRY_BYTES, 0).is_err(),
            "sommets pas dans l'ordre"
        );
        assert!(
            change(entries + 4, f32::NAN.to_bits()).is_err(),
            "déplacement non fini"
        );
    }
}
