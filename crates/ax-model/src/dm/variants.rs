//! Les colliders de rechange des parts, un par étape de dommage : la section `VARIANTS` de `DEFN` 17 (14.9, R-1275, ADR-238).
//!
//! Java a lu `parts[].collider_variants` : pour chaque étape nommée, le node dont le collider prend la place de celui de la part
//! quand la déformation ne montre rien. Le natif ne juge que la forme ; le node se résout à la compilation.
//!
//! ```text
//! en-tête    4 o : entrées u16 (1 à MAX_VARIANTS) ; 2 octets à zéro
//! entrée     8 o : rang de la référence u32, de catégorie NODE ; rang de la part u16 ; étape u8 (SCRATCHED à DESTROYED) ;
//!                  1 octet à zéro
//! ```

use super::damage::part_stage;
use super::definition::DefnError;

/// Colliders de rechange d'une definition, au plus.
pub const MAX_VARIANTS: usize = 1024;

/// Un collider de rechange.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ColliderVariant {
    /// Rang de la référence qui nomme le node dont le collider sert.
    pub node: u32,
    /// Rang de la part.
    pub part: u16,
    /// L'étape à partir de laquelle il sert, voir [`part_stage`].
    pub stage: u8,
}

/// La section `VARIANTS`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VariantsDesc {
    /// Les colliders de rechange, dans l'ordre de la definition.
    pub entries: Vec<ColliderVariant>,
}

impl VariantsDesc {
    /// Taille de l'en-tête, en octets.
    pub const HEADER_BYTES: usize = 4;

    /// Taille d'une entrée, en octets.
    pub const ENTRY_BYTES: usize = 8;

    /// Taille de la section, en octets.
    #[must_use]
    pub fn wire_bytes(&self) -> usize {
        Self::HEADER_BYTES + self.entries.len() * Self::ENTRY_BYTES
    }

    /// Écrit la section en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&(self.entries.len() as u16).to_le_bytes());
        out.extend_from_slice(&[0u8; 2]);
        for entry in &self.entries {
            out.extend_from_slice(&entry.node.to_le_bytes());
            out.extend_from_slice(&entry.part.to_le_bytes());
            out.extend_from_slice(&[entry.stage, 0]);
        }
    }

    /// Lit la section au début de `bytes` ; rend aussi sa taille. `part_count` est le nombre de parts de la definition, `node_ref`
    /// dit si une référence est de catégorie `NODE`.
    ///
    /// # Errors
    ///
    /// [`DefnError`], au premier écart : octets trop courts, aucune entrée ou trop, référence d'une autre catégorie, part hors de
    /// la definition, étape qui n'est pas de `SCRATCHED` à `DESTROYED`, même étape deux fois pour une part, octets réservés non nuls.
    pub fn read_le(
        bytes: &[u8],
        part_count: usize,
        node_ref: impl Fn(u32) -> bool,
    ) -> Result<(Self, usize), DefnError> {
        let head = bytes
            .get(..Self::HEADER_BYTES)
            .ok_or(DefnError::Truncated)?;
        let count = usize::from(u16::from_le_bytes([head[0], head[1]]));
        if head[2..4] != [0, 0] {
            return Err(DefnError::Field("variants.reserved"));
        }
        if count == 0 || count > MAX_VARIANTS {
            return Err(DefnError::Field("variants"));
        }
        let size = Self::HEADER_BYTES + count * Self::ENTRY_BYTES;
        let body = bytes
            .get(Self::HEADER_BYTES..size)
            .ok_or(DefnError::Truncated)?;
        let mut entries: Vec<ColliderVariant> = Vec::with_capacity(count);
        for chunk in body.chunks_exact(Self::ENTRY_BYTES) {
            let entry = ColliderVariant {
                node: u32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]),
                part: u16::from_le_bytes([chunk[4], chunk[5]]),
                stage: chunk[6],
            };
            if chunk[7] != 0 {
                return Err(DefnError::Field("variants.reserved"));
            }
            if !node_ref(entry.node) {
                return Err(DefnError::Field("variants.node"));
            }
            if usize::from(entry.part) >= part_count {
                return Err(DefnError::Field("variants.part"));
            }
            let known = (part_stage::SCRATCHED..=part_stage::DESTROYED).contains(&entry.stage);
            let twice = entries
                .iter()
                .any(|e| (e.part, e.stage) == (entry.part, entry.stage));
            if !known || twice {
                return Err(DefnError::Field("variants.stage"));
            }
            entries.push(entry);
        }
        Ok((Self { entries }, size))
    }
}
