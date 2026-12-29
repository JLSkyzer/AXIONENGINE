//! L'empreinte datée de chaque région déformée (21.6, R-291, R-1677, ADR-232).
//!
//! Une empreinte par assembly dirait qu'un champ a divergé sans dire lequel, et deux empreintes prises de part et
//! d'autre d'un choc encore en route différeraient sans que rien n'ait divergé. Chaque région a donc la sienne, avec le
//! rang du dernier impact qu'elle compte : deux empreintes ne se comparent qu'au même rang.
//!
//! ```text
//! bloc     : count varint | région x count, par rang croissant
//! région   : region    varint
//!            last_seq  varint      rang du dernier impact appliqué à la région
//!            digest    u64         XXH64 du champ plastique, dans l'ordre des nœuds
//! ```

use crate::wire::{write_varint, BlockError, Input};

/// Octets d'une empreinte au plus.
pub const MAX_DIGEST_BYTES: usize = 3 + 5 + 8;

/// Octets d'une empreinte au moins.
pub const MIN_DIGEST_BYTES: usize = 1 + 1 + 8;

/// L'empreinte d'une région, et le dernier impact qu'elle compte.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RegionDigest {
    /// La région, rang dans la definition.
    pub region: u16,
    /// `DeformFieldHeader::last_seq` au moment de l'empreinte ; `0` si aucun impact ne l'a touchée.
    pub last_seq: u32,
    /// `ax_det::digest_field` du champ plastique, à la résolution compilée.
    pub digest: u64,
}

/// Ce que deux empreintes d'une même région disent l'une de l'autre.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DigestVerdict {
    /// Le même champ.
    Same,
    /// Au même impact, deux champs : la région est à renvoyer.
    Diverged,
    /// Pas les mêmes impacts comptés, ou pas la même région : rien ne se conclut.
    NotComparable,
}

impl RegionDigest {
    /// Compare l'empreinte de deux extrémités.
    #[must_use]
    pub fn compare(&self, other: &Self) -> DigestVerdict {
        if self.region != other.region || self.last_seq != other.last_seq {
            DigestVerdict::NotComparable
        } else if self.digest == other.digest {
            DigestVerdict::Same
        } else {
            DigestVerdict::Diverged
        }
    }
}

/// Écrit un bloc à la fin de `out`, qui ne change pas si le bloc est refusé.
///
/// # Erreurs
///
/// [`BlockError::Count`] sans empreinte, [`BlockError::Region`] si les régions ne croissent pas strictement.
pub fn write_block(digests: &[RegionDigest], out: &mut Vec<u8>) -> Result<(), BlockError> {
    let count = u32::try_from(digests.len()).map_err(|_| BlockError::Count)?;
    if count == 0 {
        return Err(BlockError::Count);
    }
    if digests
        .windows(2)
        .any(|pair| pair[0].region >= pair[1].region)
    {
        return Err(BlockError::Region);
    }
    write_varint(count, out);
    for digest in digests {
        write_varint(u32::from(digest.region), out);
        write_varint(digest.last_seq, out);
        out.extend_from_slice(&digest.digest.to_le_bytes());
    }
    Ok(())
}

/// Lit un bloc entier : `bytes` ne contient que lui. `region_count` est le nombre de régions de la definition visée, et
/// borne donc aussi celui des empreintes.
///
/// # Erreurs
///
/// [`BlockError`] ; rien n'est alors rendu.
pub fn read_block(bytes: &[u8], region_count: u16) -> Result<Vec<RegionDigest>, BlockError> {
    let mut input = Input::new(bytes);
    let count = input.count(usize::from(region_count), MIN_DIGEST_BYTES)?;
    let mut digests: Vec<RegionDigest> = Vec::with_capacity(count);
    for _ in 0..count {
        let region = input.region(region_count)?;
        if digests.last().is_some_and(|last| last.region >= region) {
            return Err(BlockError::Region);
        }
        digests.push(RegionDigest {
            region,
            last_seq: input.varint()?,
            digest: u64::from_le_bytes(input.take()?),
        });
    }
    input.finish()?;
    Ok(digests)
}
