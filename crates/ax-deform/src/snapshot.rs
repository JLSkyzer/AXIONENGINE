//! L'instantané compact d'un champ (22.3) : ce que la sauvegarde garde, ce que le serveur renvoie après une divergence,
//! et la forme d'un champ endormi.
//!
//! ```text
//! version  u8   2
//! portée   u8   0 : l'assembly entière, une région absente est nulle ; 1 : ces régions seules ;
//!               2 : une sauvegarde relue par nom (ADR-241 D2)
//! nombre   u16
//! région, rangs croissants :
//!   index u16 | res u8 x 3 | quant_step f32 | flags u8 | last_seq u32 | longueur u32
//!   | name_hash u64 : l'empreinte du nom de la région (ADR-241 D2)
//!   une trame zstd de niveau 3 : i8 x 3 par nœud, dans l'ordre des nœuds ;
//!     puis, sous le drapeau TORN, le masque des cellules déchirées, un bit par cellule ([`crate::tear::cell_index`])
//! ```
//!
//! Little-endian. Il peut venir du réseau ou d'un fichier abîmé : tout se juge avant que rien ne change (R-1691, R-1693).
//!
//! Les portées 0 et 1 sont **strictes** : une région dont la résolution, le pas, les drapeaux ou le nom ne sont pas ceux de la
//! definition fait refuser l'instantané en entier (R-1691). La portée 2 est celle d'une sauvegarde, que la definition a pu
//! changer depuis : chaque région est cherchée par son **nom** (CAP-38), une région que la definition n'a plus se laisse de
//! côté et se compte, une résolution ou un pas qui ont changé se ré-échantillonnent une fois et se disent (R-1701). Rien ne
//! se perd en silence : [`RestoreReport`] dit ce qui a été fait.

use crate::region::{DeformDefinition, RegionDef};
use crate::tear::{cell_count, mask_bytes};
use ax_asset::compression::{compress, decompress_bounded, NETWORK_LEVEL};
use ax_det::dent::{cell_nodes, cell_state};
use ax_det::{dequantize_i8, quantize_i8, Step3, QUANT_MAX};
use ax_model::dm::deform::field_flags;

/// Version du format. La première ne disait pas quelles cellules sont déchirées ; aucune sauvegarde ne l'a portée, et elle se
/// refuse (ADR-240 D8).
pub const VERSION: u8 = 2;

/// Portée : l'assembly entière.
pub const SCOPE_WHOLE: u8 = 0;
/// Portée : ces régions seules.
pub const SCOPE_PARTIAL: u8 = 1;
/// Portée : une sauvegarde relue par nom (ADR-241 D2).
pub const SCOPE_BY_NAME: u8 = 2;

const HEADER: usize = 4;
/// L'en-tête d'une région : l'empreinte du nom y est dans **toutes** les portées, pour qu'une sauvegarde ne soit qu'un
/// instantané dont la portée a changé (ADR-241 D2).
const REGION_HEADER: usize = 2 + 3 + 4 + 1 + 4 + 4 + 8;

/// Drapeaux admis dans un instantané : les résidus n'y sont pas (R-213).
const FLAGS: u8 = TORN | KEPT;
const TORN: u8 = field_flags::TORN as u8;
/// Ceux que le champ porte tels quels ; `TORN`, lui, se déduit du masque.
const KEPT: u8 = (field_flags::SATURATED | field_flags::RUPTURED) as u8;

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

/// Ce qu'une relecture par nom a fait (ADR-241 D2) : de quoi dire ce qui a changé entre la sauvegarde et la definition.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RestoreReport {
    /// Régions relues telles quelles.
    pub restored: u32,
    /// Régions ré-échantillonnées : leur résolution ou leur pas avaient changé.
    pub resampled: u32,
    /// Régions que la sauvegarde porte et que la definition n'a plus : laissées de côté, par empreinte de nom.
    pub unknown: Vec<u64>,
    /// Régions dont le ré-échantillonnage ou la trame n'a pas donné un champ possible : laissées nulles, par empreinte.
    pub rejected: Vec<u64>,
}

impl RestoreReport {
    /// Rien n'a été laissé de côté ni changé de forme : la sauvegarde et la definition concordent.
    #[must_use]
    pub fn exact(&self) -> bool {
        self.resampled == 0 && self.unknown.is_empty() && self.rejected.is_empty()
    }
}

/// Une région d'un instantané.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct RegionBlob {
    pub region: u16,
    pub flags: u8,
    pub last_seq: u32,
    pub nodes: Vec<Step3>,
    /// Le masque des cellules déchirées, un bit par cellule ; vide sans.
    pub torn: Vec<u8>,
}

/// Écrit un instantané à la fin de `out`. `blobs` est à rangs croissants.
pub(crate) fn write(
    whole: bool,
    definition: &DeformDefinition,
    blobs: &[RegionBlob],
    out: &mut Vec<u8>,
) {
    let scope = if whole { SCOPE_WHOLE } else { SCOPE_PARTIAL };
    out.extend_from_slice(&[VERSION, scope]);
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
        out.push(blob.flags & KEPT | torn);
        out.extend_from_slice(&blob.last_seq.to_le_bytes());
        out.extend_from_slice(&(frame.len() as u32).to_le_bytes());
        out.extend_from_slice(&region.name_hash().to_le_bytes());
        out.extend_from_slice(&frame);
    }
}

/// L'en-tête d'une région, tel que l'octet le porte.
struct RegionHeader {
    rank: u16,
    res: [u8; 3],
    step_bits: u32,
    flags: u8,
    last_seq: u32,
    frame_len: usize,
    name_hash: u64,
}

impl RegionHeader {
    fn parse(h: &[u8]) -> Self {
        let u32_at = |at: usize| u32::from_le_bytes(h[at..at + 4].try_into().expect("borne"));
        Self {
            rank: u16::from_le_bytes([h[0], h[1]]),
            res: [h[2], h[3], h[4]],
            step_bits: u32_at(5),
            flags: h[9],
            last_seq: u32_at(10),
            frame_len: u32_at(14) as usize,
            name_hash: u64::from_le_bytes(h[18..26].try_into().expect("borne")),
        }
    }
}

/// Une région découpée : son en-tête et sa trame.
type Piece<'a> = (RegionHeader, &'a [u8]);

/// Découpe un instantané : sa portée, et pour chaque région son en-tête et sa trame.
fn split(bytes: &[u8], at_most: usize) -> Result<(u8, Vec<Piece<'_>>), SnapshotError> {
    let header = bytes.get(..HEADER).ok_or(SnapshotError::Length)?;
    if header[0] != VERSION || header[1] > SCOPE_BY_NAME {
        return Err(SnapshotError::Version);
    }
    let count = usize::from(u16::from_le_bytes([header[2], header[3]]));
    if count > at_most {
        return Err(SnapshotError::Region);
    }
    let mut rest = &bytes[HEADER..];
    let mut regions = Vec::with_capacity(count.min(1024));
    for _ in 0..count {
        let h = rest.get(..REGION_HEADER).ok_or(SnapshotError::Length)?;
        let parsed = RegionHeader::parse(h);
        let end = REGION_HEADER
            .checked_add(parsed.frame_len)
            .ok_or(SnapshotError::Length)?;
        let frame = rest.get(REGION_HEADER..end).ok_or(SnapshotError::Length)?;
        regions.push((parsed, frame));
        rest = &rest[end..];
    }
    if rest.is_empty() {
        Ok((header[1], regions))
    } else {
        Err(SnapshotError::Length)
    }
}

/// Un masque que la déchirure sait écrire : une cellule au moins, aucune hors de la grille.
fn mask_sound(res: [u8; 3], mask: &[u8]) -> bool {
    let cells = cell_count(res);
    let spill = mask
        .last()
        .is_some_and(|b| !cells.is_multiple_of(8) && b >> (cells % 8) != 0);
    !spill && mask.iter().any(|b| *b != 0)
}

/// Ce qu'une trame porte : les nœuds, puis le masque des cellules déchirées si le drapeau `TORN` y est. `None` si elle ne
/// se lit pas ou n'a pas la taille de la grille de `res`.
fn unpack(res: [u8; 3], flags: u8, frame: &[u8]) -> Option<(Vec<Step3>, Vec<u8>)> {
    let field = res.iter().map(|r| usize::from(*r)).product::<usize>() * 3;
    let mask = if flags & TORN == 0 {
        0
    } else {
        mask_bytes(res)
    };
    let raw = decompress_bounded(frame, field + mask).filter(|raw| raw.len() == field + mask)?;
    let nodes = raw[..field]
        .chunks_exact(3)
        .map(|c| [c[0] as i8, c[1] as i8, c[2] as i8])
        .collect();
    Some((nodes, raw[field..].to_vec()))
}

/// Lit et juge un instantané de portée 0 ou 1 : strict. Vrai avec lui s'il couvre toute l'assembly.
pub(crate) fn read(
    bytes: &[u8],
    definition: &DeformDefinition,
) -> Result<(bool, Vec<RegionBlob>), SnapshotError> {
    let (scope, regions) = split(bytes, usize::from(definition.region_count()))?;
    if scope == SCOPE_BY_NAME {
        // Une sauvegarde ne se relit que par nom : `read_by_name`.
        return Err(SnapshotError::Version);
    }
    let mut blobs: Vec<RegionBlob> = Vec::with_capacity(regions.len());
    for (h, frame) in regions {
        let region = definition
            .regions()
            .get(usize::from(h.rank))
            .filter(|_| blobs.last().is_none_or(|b| b.region < h.rank))
            .ok_or(SnapshotError::Region)?;
        if h.res != region.lattice.res()
            || h.step_bits != region.law.step().to_bits()
            || h.flags & !FLAGS != 0
            || h.name_hash != region.name_hash()
        {
            return Err(SnapshotError::Shape);
        }
        let (nodes, torn) = unpack(h.res, h.flags, frame).ok_or(SnapshotError::Frame)?;
        if !sound(region, &nodes) {
            return Err(SnapshotError::Nodes);
        }
        if h.flags & TORN != 0 && !(region.tearable() && mask_sound(h.res, &torn)) {
            return Err(SnapshotError::Torn);
        }
        blobs.push(RegionBlob {
            region: h.rank,
            flags: h.flags,
            last_seq: h.last_seq,
            nodes,
            torn,
        });
    }
    Ok((scope == SCOPE_WHOLE, blobs))
}

/// Lit une sauvegarde par nom (portée 2) : chaque région du fichier est cherchée dans `definition` par son empreinte de
/// nom. Les blobs rendus sont aux rangs **de la definition**, croissants ; ce qui ne s'est pas laissé relire est dans le
/// rapport. Seule l'enveloppe peut faire refuser le fichier : une région abîmée est rejetée et comptée, les autres se
/// relisent.
pub(crate) fn read_by_name(
    bytes: &[u8],
    definition: &DeformDefinition,
) -> Result<(Vec<RegionBlob>, RestoreReport), SnapshotError> {
    let (scope, regions) = split(bytes, usize::from(u16::MAX))?;
    if scope != SCOPE_BY_NAME {
        return Err(SnapshotError::Version);
    }
    let mut report = RestoreReport::default();
    let mut blobs: Vec<RegionBlob> = Vec::new();
    for (h, frame) in regions {
        // La première région de la definition qui porte ce nom et que le fichier n'a pas déjà prise : deux régions de même
        // nom se relisent dans l'ordre de leurs rangs.
        let Some(rank) = definition
            .regions()
            .iter()
            .enumerate()
            .position(|(rank, r)| {
                r.name_hash() == h.name_hash && !blobs.iter().any(|b| usize::from(b.region) == rank)
            })
        else {
            report.unknown.push(h.name_hash);
            continue;
        };
        let region = &definition.regions()[rank];
        match relate(region, &h, frame) {
            Some((blob, resampled)) => {
                if resampled {
                    report.resampled += 1;
                } else {
                    report.restored += 1;
                }
                blobs.push(RegionBlob {
                    region: rank as u16,
                    ..blob
                });
            }
            None => report.rejected.push(h.name_hash),
        }
    }
    blobs.sort_unstable_by_key(|b| b.region);
    Ok((blobs, report))
}

/// Un champ de la sauvegarde amené à la forme de `region` : tel quel, ou ré-échantillonné. `None` si le champ n'est pas
/// possible. Vrai avec lui s'il a été ré-échantillonné.
fn relate(region: &RegionDef, h: &RegionHeader, frame: &[u8]) -> Option<(RegionBlob, bool)> {
    let step = f32::from_bits(h.step_bits);
    let in_range = |r: u8| (2..=16).contains(&r);
    if !(h.res.iter().all(|r| in_range(*r)) && step.is_finite() && step > 0.0)
        || h.flags & !FLAGS != 0
    {
        return None;
    }
    let (from, mask) = unpack(h.res, h.flags, frame)?;
    if h.flags & TORN != 0 && !mask_sound(h.res, &mask) {
        return None;
    }
    let same = h.res == region.lattice.res() && h.step_bits == region.law.step().to_bits();
    // Une région que la definition ne laisse plus se déchirer perd sa fente : c'est un changement de forme, et il se dit.
    let keeps = region.tearable() && h.flags & TORN != 0;
    if same && (keeps || h.flags & TORN == 0) {
        sound(region, &from).then_some((
            RegionBlob {
                region: 0,
                flags: h.flags,
                last_seq: h.last_seq,
                nodes: from,
                torn: mask,
            },
            false,
        ))
    } else {
        let nodes = resample(h.res, step, &from, region);
        let torn = if keeps {
            resample_mask(h.res, &mask, region.lattice.res())
        } else {
            Vec::new()
        };
        let torn = if torn.iter().any(|b| *b != 0) {
            torn
        } else {
            Vec::new()
        };
        let flags = if torn.is_empty() {
            h.flags & !TORN
        } else {
            h.flags | TORN
        };
        sound(region, &nodes).then_some((
            RegionBlob {
                region: 0,
                flags,
                last_seq: h.last_seq,
                nodes,
                torn,
            },
            true,
        ))
    }
}

/// Le déplacement d'une grille source rendu sur la grille de `region`, par interpolation trilinéaire du déplacement en
/// mètres, requantifié au pas de la région. Les deux grilles couvrent la même boîte : seule leur résolution change. Les
/// nœuds ancrés repartent de zéro (le noyau n'en déplace aucun).
fn resample(from_res: [u8; 3], from_step: f32, from: &[Step3], region: &RegionDef) -> Vec<Step3> {
    let to_res = region.lattice.res();
    let step = region.law.step();
    let (sx, sy) = (usize::from(from_res[0]), usize::from(from_res[1]));
    let at = |x: usize, y: usize, z: usize| from[x + sx * (y + sy * z)];
    let mut out = Vec::with_capacity(region.lattice.node_count());
    let axis = |i: usize, to: u8, source: u8| -> (usize, f32) {
        let pos = i as f32 * f32::from(source - 1) / f32::from(to - 1);
        let low = (pos as usize).min(usize::from(source) - 2);
        (low, pos - low as f32)
    };
    for z in 0..usize::from(to_res[2]) {
        let (z0, fz) = axis(z, to_res[2], from_res[2]);
        for y in 0..usize::from(to_res[1]) {
            let (y0, fy) = axis(y, to_res[1], from_res[1]);
            for x in 0..usize::from(to_res[0]) {
                let (x0, fx) = axis(x, to_res[0], from_res[0]);
                let mut value = [0.0f32; 3];
                for corner in 0..8usize {
                    let (dx, dy, dz) = (corner & 1, corner >> 1 & 1, corner >> 2 & 1);
                    let weight = (if dx == 1 { fx } else { 1.0 - fx })
                        * (if dy == 1 { fy } else { 1.0 - fy })
                        * (if dz == 1 { fz } else { 1.0 - fz });
                    let q = at(x0 + dx, y0 + dy, z0 + dz);
                    for c in 0..3 {
                        value[c] += weight * dequantize_i8(q[c], from_step);
                    }
                }
                let node = out.len();
                out.push(if region.anchored(node) {
                    [0; 3]
                } else {
                    value.map(|v| quantize_i8(v, step))
                });
            }
        }
    }
    out
}

/// Le masque des cellules déchirées d'une grille rendu sur une autre : une cellule est déchirée si la cellule de la source
/// qui contient son centre l'est.
fn resample_mask(from_res: [u8; 3], mask: &[u8], to_res: [u8; 3]) -> Vec<u8> {
    let mut out = vec![0u8; mask_bytes(to_res)];
    if mask.is_empty() {
        return out;
    }
    let from_cells = from_res.map(|r| usize::from(r) - 1);
    let to_cells = to_res.map(|r| usize::from(r) - 1);
    let mut index = 0;
    for z in 0..to_cells[2] {
        for y in 0..to_cells[1] {
            for x in 0..to_cells[0] {
                let source: [usize; 3] = core::array::from_fn(|axis| {
                    let at = [x, y, z][axis];
                    ((2 * at + 1) * from_cells[axis] / (2 * to_cells[axis]))
                        .min(from_cells[axis] - 1)
                });
                let from = source[0] + from_cells[0] * (source[1] + from_cells[1] * source[2]);
                if mask[from / 8] >> (from % 8) & 1 == 1 {
                    out[index / 8] |= 1 << (index % 8);
                }
                index += 1;
            }
        }
    }
    out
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
