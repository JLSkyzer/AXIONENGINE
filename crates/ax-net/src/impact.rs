//! Le bloc d'impacts d'une assembly (21.6, R-1675, R-1676, ADR-232).
//!
//! ```text
//! bloc     : count varint | impact x count
//! impact   : seq       varint      écart avec l'impact précédent du bloc, le premier avec 0 ; jamais nul
//!            region    varint
//!            flags     u8
//!            author    varint      identifiant d'entité, 0 sans
//!            point     3 x varint zigzag, 1/1024 m, espace de part
//!            normal    2 x i16     octaèdre
//!            shear     u8          part tangentielle de l'énergie, 1/255
//!            tangent   2 x i16     octaèdre ; absent quand shear vaut 0
//!            e_def     u24         flottant compact, J
//!            sigma     u24         flottant compact, Pa
//!            r_eff     u24         flottant compact, m
//!            area      u24         flottant compact, m²
//! ```
//!
//! Tout est en little-endian. L'assembly n'y est pas : le paquet la nomme devant le bloc. Le rang de région est un
//! varint : le nombre de régions d'une definition peut croître sans que le format change.
//!
//! La lecture juge chaque valeur avant de la rendre (R-1693).

use crate::wire::{unzigzag, write_varint, zigzag, BlockError, Input};
use ax_det::impact::{ImpactCodes, QuantizedImpact};

/// Octets d'un impact au plus.
pub const MAX_IMPACT_BYTES: usize = 5 + 3 + 1 + 5 + 3 * 3 + 4 + 1 + 4 + 4 * 3;

/// Octets d'un impact au moins.
pub const MIN_IMPACT_BYTES: usize = 1 + 1 + 1 + 1 + 3 + 4 + 1 + 4 * 3;

/// Écrit un bloc à la fin de `out`, qui ne change pas si le bloc est refusé.
///
/// # Erreurs
///
/// [`BlockError::Count`] sans impact, [`BlockError::Sequence`] si leurs rangs ne croissent pas strictement.
pub fn write_block(impacts: &[QuantizedImpact], out: &mut Vec<u8>) -> Result<(), BlockError> {
    let count = u32::try_from(impacts.len()).map_err(|_| BlockError::Count)?;
    if count == 0 {
        return Err(BlockError::Count);
    }
    if impacts
        .windows(2)
        .any(|pair| pair[0].codes().seq >= pair[1].codes().seq)
    {
        return Err(BlockError::Sequence);
    }
    write_varint(count, out);
    let mut previous = 0;
    for impact in impacts {
        let codes = impact.codes();
        write_varint(codes.seq - previous, out);
        previous = codes.seq;
        write_varint(u32::from(codes.region), out);
        out.push(codes.flags);
        write_varint(codes.author, out);
        for coordinate in codes.point {
            write_varint(zigzag(coordinate), out);
        }
        write_direction(codes.normal, out);
        out.push(codes.shear);
        if codes.shear != 0 {
            write_direction(codes.tangent, out);
        }
        for value in [
            codes.deform_energy,
            codes.stress,
            codes.indenter_radius,
            codes.contact_area,
        ] {
            out.extend_from_slice(&value.to_le_bytes()[..3]);
        }
    }
    Ok(())
}

/// Lit un bloc entier : `bytes` ne contient que lui.
///
/// `max_impacts` est le plafond de l'appelant, `region_count` le nombre de régions de la definition visée.
///
/// # Erreurs
///
/// [`BlockError`] ; rien n'est alors rendu, même des impacts lus avant le défaut.
pub fn read_block(
    bytes: &[u8],
    max_impacts: usize,
    region_count: u16,
) -> Result<Vec<QuantizedImpact>, BlockError> {
    let mut input = Input::new(bytes);
    let count = input.count(max_impacts, MIN_IMPACT_BYTES)?;
    let mut impacts = Vec::with_capacity(count);
    let mut seq = 0u32;
    for _ in 0..count {
        let step = input.varint()?;
        if step == 0 {
            return Err(BlockError::Sequence);
        }
        seq = seq.checked_add(step).ok_or(BlockError::Sequence)?;
        let region = input.region(region_count)?;
        let flags = input.u8()?;
        let author = input.varint()?;
        let point = [
            unzigzag(input.varint()?),
            unzigzag(input.varint()?),
            unzigzag(input.varint()?),
        ];
        let normal = read_direction(&mut input)?;
        let shear = input.u8()?;
        let tangent = if shear == 0 {
            [0, 0]
        } else {
            read_direction(&mut input)?
        };
        let codes = ImpactCodes {
            seq,
            region,
            flags,
            author,
            point,
            normal,
            shear,
            tangent,
            deform_energy: input.u24()?,
            stress: input.u24()?,
            indenter_radius: input.u24()?,
            contact_area: input.u24()?,
        };
        impacts.push(QuantizedImpact::from_codes(codes).map_err(BlockError::Impact)?);
    }
    input.finish()?;
    Ok(impacts)
}

fn write_direction(code: [i16; 2], out: &mut Vec<u8>) {
    out.extend_from_slice(&code[0].to_le_bytes());
    out.extend_from_slice(&code[1].to_le_bytes());
}

fn read_direction(input: &mut Input<'_>) -> Result<[i16; 2], BlockError> {
    let [a, b, c, d] = input.take()?;
    Ok([i16::from_le_bytes([a, b]), i16::from_le_bytes([c, d])])
}
