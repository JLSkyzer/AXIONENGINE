//! Lecture et écriture des entiers, communes aux blocs.

use ax_det::impact::ImpactError;

/// Ce qui rend un bloc illisible (`E-5001`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BlockError {
    /// Le bloc s'arrête avant sa fin.
    Truncated,
    /// Des octets suivent le dernier élément.
    Trailing,
    /// Un varint trop long, ou plus grand que son champ.
    Varint,
    /// Aucun élément, ou plus que la limite.
    Count,
    /// Des rangs d'impact qui ne croissent pas, ou qui débordent.
    Sequence,
    /// Une région que la definition n'a pas, ou des régions qui ne croissent pas.
    Region,
    /// Une valeur que le noyau refuse.
    Impact(ImpactError),
}

impl core::fmt::Display for BlockError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            BlockError::Truncated => f.write_str("bloc tronqué"),
            BlockError::Trailing => f.write_str("octets après le dernier élément"),
            BlockError::Varint => f.write_str("varint mal formé"),
            BlockError::Count => f.write_str("nombre d'éléments hors limite"),
            BlockError::Sequence => f.write_str("rangs d'impact non croissants"),
            BlockError::Region => f.write_str("région inconnue ou mal rangée"),
            BlockError::Impact(error) => write!(f, "impact refusé : {error}"),
        }
    }
}

impl core::error::Error for BlockError {}

pub(crate) const fn zigzag(value: i32) -> u32 {
    ((value << 1) ^ (value >> 31)) as u32
}

pub(crate) const fn unzigzag(value: u32) -> i32 {
    (value >> 1) as i32 ^ -((value & 1) as i32)
}

pub(crate) fn write_varint(mut value: u32, out: &mut Vec<u8>) {
    while value >= 0x80 {
        out.push(value as u8 | 0x80);
        value >>= 7;
    }
    out.push(value as u8);
}

/// Les octets qui restent à lire.
pub(crate) struct Input<'a> {
    rest: &'a [u8],
}

impl<'a> Input<'a> {
    pub(crate) const fn new(bytes: &'a [u8]) -> Self {
        Self { rest: bytes }
    }

    /// Lit le nombre d'éléments, chacun d'au moins `min_bytes` octets : un compte que les octets reçus ne peuvent pas
    /// porter est refusé avant toute allocation (R-1691).
    pub(crate) fn count(&mut self, max: usize, min_bytes: usize) -> Result<usize, BlockError> {
        let count = self.varint()? as usize;
        if count == 0 || count > max {
            return Err(BlockError::Count);
        }
        if count > self.rest.len() / min_bytes {
            return Err(BlockError::Truncated);
        }
        Ok(count)
    }

    pub(crate) fn region(&mut self, region_count: u16) -> Result<u16, BlockError> {
        u16::try_from(self.varint()?)
            .ok()
            .filter(|region| *region < region_count)
            .ok_or(BlockError::Region)
    }

    pub(crate) fn finish(&self) -> Result<(), BlockError> {
        if self.rest.is_empty() {
            Ok(())
        } else {
            Err(BlockError::Trailing)
        }
    }

    pub(crate) fn take<const N: usize>(&mut self) -> Result<[u8; N], BlockError> {
        let (head, rest) = self
            .rest
            .split_first_chunk::<N>()
            .ok_or(BlockError::Truncated)?;
        self.rest = rest;
        Ok(*head)
    }

    pub(crate) fn u8(&mut self) -> Result<u8, BlockError> {
        Ok(self.take::<1>()?[0])
    }

    pub(crate) fn u24(&mut self) -> Result<u32, BlockError> {
        let [a, b, c] = self.take()?;
        Ok(u32::from_le_bytes([a, b, c, 0]))
    }

    pub(crate) fn varint(&mut self) -> Result<u32, BlockError> {
        let mut value = 0u32;
        for shift in [0, 7, 14, 21, 28] {
            let byte = self.u8()?;
            // Le cinquième octet n'a que quatre bits à donner.
            if shift == 28 && byte > 0x0F {
                return Err(BlockError::Varint);
            }
            value |= u32::from(byte & 0x7F) << shift;
            if byte & 0x80 == 0 {
                // Un dernier octet nul est un varint écrit trop long.
                return if byte == 0 && shift > 0 {
                    Err(BlockError::Varint)
                } else {
                    Ok(value)
                };
            }
        }
        Err(BlockError::Varint)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn t1327_un_varint_n_a_qu_une_ecriture() {
        for value in [0, 1, 127, 128, 16_383, 16_384, 1 << 28, u32::MAX] {
            let mut out = Vec::new();
            write_varint(value, &mut out);
            let mut input = Input::new(&out);
            assert_eq!(input.varint(), Ok(value));
            assert_eq!(input.finish(), Ok(()));
        }
        for bytes in [
            &[0x80, 0x00][..],
            &[0xFF, 0xFF, 0xFF, 0xFF, 0x10],
            &[0xFF, 0xFF, 0xFF, 0xFF, 0x80, 0x01],
        ] {
            assert_eq!(Input::new(bytes).varint(), Err(BlockError::Varint));
        }
        assert_eq!(Input::new(&[0x80]).varint(), Err(BlockError::Truncated));
    }

    #[test]
    fn t1327_le_zigzag_est_une_bijection() {
        for value in [0, 1, -1, 2, -2, i32::MAX, i32::MIN] {
            assert_eq!(unzigzag(zigzag(value)), value);
        }
        assert_eq!([0, -1, 1, -2].map(zigzag), [0, 1, 2, 3]);
    }
}
