//! L'instantané compact d'un champ (22.3) : ce que la sauvegarde garde, ce que le serveur renvoie après une divergence,
//! et la forme d'un champ endormi.
//!
//! ```text
//! version  u8   2
//! portée   u8   0 : l'assembly entière, une région absente est nulle ; 1 : ces régions seules
//! nombre   u16
//! région, rangs croissants :
//!   index u16 | res u8 x 3 | quant_step f32 | flags u8 | last_seq u32 | longueur u32
//!   une trame zstd de niveau 3 : i8 x 3 par nœud, dans l'ordre des nœuds ;
//!     puis, sous le drapeau TORN, le masque des cellules déchirées, un bit par cellule ([`crate::tear::cell_index`])
//! ```
//!
//! Little-endian. Il peut venir du réseau ou d'un fichier abîmé : tout se juge avant que rien ne change (R-1691, R-1693).

use crate::region::{DeformDefinition, RegionDef};
use crate::tear::{cell_count, mask_bytes};
use ax_asset::compression::{compress, decompress_bounded, NETWORK_LEVEL};
use ax_det::dent::{cell_nodes, cell_state};
use ax_det::{dequantize_i8, Step3, QUANT_MAX};
use ax_model::dm::deform::field_flags;

/// Version du format. La première ne disait pas quelles cellules sont déchirées ; aucune sauvegarde ne l'a portée, et elle se
/// refuse (ADR-240 D8).
pub const VERSION: u8 = 2;

const HEADER: usize = 4;
const REGION_HEADER: usize = 2 + 3 + 4 + 1 + 4 + 4;

/// Drapeaux admis dans un instantané : les résidus n'y sont pas (R-213).
const FLAGS: u8 = TORN | SATURATED;
const TORN: u8 = field_flags::TORN as u8;
const SATURATED: u8 = field_flags::SATURATED as u8;

/// Ce qui fait refuser un instantané.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SnapshotError {
    /// L'assembly n'est pas déclarée.
    Unknown,
    /// Tronqué, ou suivi d'octets en trop.
    Length,
    /// Version ou portée inconnue.
    Version,
    /// Région inconnue, répétée, ou hors d'ordre.
    Region,
    /// Résolution, pas ou drapeaux qui ne sont pas ceux de la région : la definition a changé.
    Shape,
    /// Trame zstd illisible, ou d'une autre taille que la région.
    Frame,
    /// Un masque de déchirure vide, qui déborde de la grille, ou sur une région qui ne se déchire pas.
    Torn,
    /// Un nœud au-delà de `max_disp`, un ancrage déplacé ou une cellule retournée : le noyau n'écrit rien de tel.
    Nodes,
    /// La mémoire manque (`E-8001`).
    Memory,
}

impl core::fmt::Display for SnapshotError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str(match self {
            SnapshotError::Unknown => "instantané d'une assembly inconnue",
            SnapshotError::Length => "instantané tronqué ou trop long",
            SnapshotError::Version => "version d'instantané inconnue",
            SnapshotError::Region => "région d'instantané inconnue ou hors d'ordre",
            SnapshotError::Shape => "la région de l'instantané n'est plus celle de la definition",
            SnapshotError::Frame => "trame d'instantané illisible",
            SnapshotError::Torn => "déchirure d'instantané impossible",
            SnapshotError::Nodes => "champ d'instantané impossible",
            SnapshotError::Memory => "mémoire de déformation épuisée (E-8001)",
        })
    }
}

impl core::error::Error for SnapshotError {}

/// Une région d'un instantané.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct RegionBlob {
    pub region: u16,
    pub flags: u8,
    pub last_seq: u32,
    pub nodes: Vec<Step3>,
    /// Le masque des cellules déchirées ; vide sans.
    pub torn: Vec<u8>,
}

/// Écrit un instantané à la fin de `out`. `blobs` est à rangs croissants.
pub(crate) fn write(
    whole: bool,
    definition: &DeformDefinition,
    blobs: &[RegionBlob],
    out: &mut Vec<u8>,
) {
    out.extend_from_slice(&[VERSION, u8::from(!whole)]);
    out.extend_from_slice(&(blobs.len() as u16).to_le_bytes());
    let mut raw = Vec::new();
    for blob in blobs {
        let region = &definition.regions()[usize::from(blob.region)];
        raw.clear();
        raw.extend(blob.nodes.as_flattened().iter().map(|c| *c as u8));
        raw.extend_from_slice(&blob.torn);
        let torn = if blob.torn.is_empty() { 0 } else { TORN };
        let frame = compress(&raw, NETWORK_LEVEL).expect("zstd compresse 12 Kio");
        out.extend_from_slice(&blob.region.to_le_bytes());
        out.extend_from_slice(&region.lattice.res());
        out.extend_from_slice(&region.law.step().to_le_bytes());
        out.push(blob.flags & SATURATED | torn);
        out.extend_from_slice(&blob.last_seq.to_le_bytes());
        out.extend_from_slice(&(frame.len() as u32).to_le_bytes());
        out.extend_from_slice(&frame);
    }
}

/// Lit et juge un instantané entier ; vrai avec lui s'il couvre toute l'assembly.
pub(crate) fn read(
    bytes: &[u8],
    definition: &DeformDefinition,
) -> Result<(bool, Vec<RegionBlob>), SnapshotError> {
    let header = bytes.get(..HEADER).ok_or(SnapshotError::Length)?;
    if header[0] != VERSION || header[1] > 1 {
        return Err(SnapshotError::Version);
    }
    let count = u16::from_le_bytes([header[2], header[3]]);
    if count > definition.region_count() {
        return Err(SnapshotError::Region);
    }
    let mut rest = &bytes[HEADER..];
    let mut blobs: Vec<RegionBlob> = Vec::with_capacity(usize::from(count));
    for _ in 0..count {
        let h = rest.get(..REGION_HEADER).ok_or(SnapshotError::Length)?;
        let u32_at = |at: usize| u32::from_le_bytes(h[at..at + 4].try_into().expect("borne"));
        let rank = u16::from_le_bytes([h[0], h[1]]);
        let region = definition
            .regions()
            .get(usize::from(rank))
            .filter(|_| blobs.last().is_none_or(|b| b.region < rank))
            .ok_or(SnapshotError::Region)?;
        let flags = h[9];
        if h[2..5] != region.lattice.res()
            || u32_at(5) != region.law.step().to_bits()
            || flags & !FLAGS != 0
        {
            return Err(SnapshotError::Shape);
        }
        let end = REGION_HEADER
            .checked_add(u32_at(14) as usize)
            .ok_or(SnapshotError::Length)?;
        let frame = rest.get(REGION_HEADER..end).ok_or(SnapshotError::Length)?;
        let field = region.lattice.node_count() * 3;
        let mask = if flags & TORN == 0 {
            0
        } else {
            mask_bytes(region.lattice.res())
        };
        let size = field + mask;
        let raw = decompress_bounded(frame, size)
            .filter(|raw| raw.len() == size)
            .ok_or(SnapshotError::Frame)?;
        let nodes: Vec<Step3> = raw[..field]
            .chunks_exact(3)
            .map(|c| [c[0] as i8, c[1] as i8, c[2] as i8])
            .collect();
        if !sound(region, &nodes) {
            return Err(SnapshotError::Nodes);
        }
        let torn = raw[field..].to_vec();
        if mask > 0 && !tearable(region, &torn) {
            return Err(SnapshotError::Torn);
        }
        blobs.push(RegionBlob {
            region: rank,
            flags,
            last_seq: u32_at(10),
            nodes,
            torn,
        });
        rest = &rest[end..];
    }
    if rest.is_empty() {
        Ok((header[1] == 0, blobs))
    } else {
        Err(SnapshotError::Length)
    }
}

/// Un masque que la déchirure sait écrire : une cellule au moins, aucune hors de la grille.
fn tearable(region: &RegionDef, mask: &[u8]) -> bool {
    let cells = cell_count(region.lattice.res());
    let spill = mask
        .last()
        .is_some_and(|b| !cells.is_multiple_of(8) && b >> (cells % 8) != 0);
    region.tearable() && !spill && mask.iter().any(|b| *b != 0)
}

/// Ce que le noyau garantit de tout champ qu'il écrit.
fn sound(region: &RegionDef, nodes: &[Step3]) -> bool {
    let bounded = nodes.iter().enumerate().all(|(n, q)| {
        let squared: i32 = q.iter().map(|c| i32::from(*c).pow(2)).sum();
        squared <= QUANT_MAX * QUANT_MAX && (squared == 0 || !region.anchored(n))
    });
    let res = region.lattice.res().map(usize::from);
    let step = region.law.step();
    bounded
        && (0..res[2] - 1).all(|z| {
            (0..res[1] - 1).all(|y| {
                (0..res[0] - 1).all(|x| {
                    let corners = cell_nodes(region.lattice.res(), x, y, z)
                        .map(|n| nodes[n].map(|c| dequantize_i8(c, step)));
                    !cell_state(&region.lattice, &corners).inverted
                })
            })
        })
}
