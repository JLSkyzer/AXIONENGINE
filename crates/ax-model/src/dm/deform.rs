//! DM-12, IF-02 — l'en-tête d'un champ de déformation et la charge des tampons qui le portent (ADR-232).
//!
//! - [`DeformFieldHeader`] et [`ResidualEntry`] : l'état d'un champ dans l'arène `DEFORM` ; ils restent au natif ;
//! - [`DeformPage`] : un élément de `DEFORM_OUT`, une page de champ à téléverser au GPU ;
//! - [`DeformBlock`] : un élément de `DEFORM_NET` (serveur) et de `DEFORM_IN` (client), les impacts d'une assembly tels
//!   que le réseau les porte. Java n'en lit que l'en-tête : le contenu est à `ax_net::impact`.

use super::handle::Handle;

/// Nœuds d'une page de champ (14.6) : une tranche d'un lattice de 16 par 16.
pub const PAGE_NODES: usize = 256;

/// Rang d'un nœud dans son lattice : x d'abord, puis y, puis z.
///
/// Cet ordre est celui du champ, des ancrages, des pages, de l'empreinte et de l'itération du noyau (R-1220). Une
/// tranche, au sens de [`DeformFieldHeader::dirty_slabs`], est l'ensemble des nœuds de même z.
#[must_use]
pub const fn node_index(res: [u8; 3], node: [u8; 3]) -> usize {
    node[0] as usize + res[0] as usize * (node[1] as usize + res[1] as usize * node[2] as usize)
}

/// Drapeaux d'un champ (DM-12).
pub mod field_flags {
    /// Le champ porte des résidus par sommet.
    pub const HAS_RESIDUAL: u32 = 1 << 0;
    /// Une cellule au moins est déchirée.
    pub const TORN: u32 = 1 << 1;
    /// Un nœud au moins est à son déplacement maximal.
    pub const SATURATED: u32 = 1 << 2;
    /// La région a cédé : trop de ses cellules sont déchirées (R-1282), ou la rupture est dépassée là où rien ne se déchire
    /// (R-1283). Reste jusqu'à ce qu'elle soit réparée ; passe dans les instantanés.
    pub const RUPTURED: u32 = 1 << 3;
}

/// L'état d'un champ de déformation (DM-12). Les positions comptent en octets depuis le début du champ, dans l'arène.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformFieldHeader {
    /// La région.
    pub region: Handle,
    /// Nœuds du lattice.
    pub node_count: u32,
    /// Pas de quantification du champ plastique, `max_disp / 127`, en mètres.
    pub quant_step: f32,
    /// Champ plastique, `i8[node_count * 3]`.
    pub plastic_offset: u32,
    /// Champ élastique, `f16[node_count * 3]` ; `0` sans.
    pub elastic_offset: u32,
    /// Vitesse des nœuds, `f16[node_count * 3]` ; `0` sans.
    pub velocity_offset: u32,
    /// Tranches modifiées depuis la dernière page écrite, un bit par z.
    pub dirty_slabs: u32,
    /// Incrémentée à chaque modification plastique.
    pub version: u32,
    /// Énergie reçue par la région, en joules.
    pub energy: f32,
    /// Déformation relative maximale atteinte.
    pub max_strain: f32,
    /// Voir [`field_flags`].
    pub flags: u32,
    /// Résidus, [`ResidualEntry`]`[residual_count]`.
    pub residual_offset: u32,
    /// Nombre de résidus.
    pub residual_count: u32,
    /// `seq` du dernier impact appliqué à la région, `0` avant le premier. Un impact qui ne le dépasse pas est déjà dans
    /// le champ, reçu par un instantané : le rejouer le compterait deux fois (R-1676).
    pub last_seq: u32,
}

/// Le résidu d'un sommet (DM-12) : ce que le lattice ne sait pas rendre, niveaux `Q-3` et `Q-4`.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ResidualEntry {
    /// Rang du sommet.
    pub vertex_index: u32,
    /// Déplacement, au pas du champ.
    pub disp: [i8; 3],
    /// Voir [`residual_flags`] ; à zéro tant qu'aucun drapeau ne s'applique (schéma 1 : réservé, à zéro).
    pub flags: u8,
}

impl ResidualEntry {
    /// L'entrée dit quelque chose du sommet : un déplacement, ou un drapeau. Une page de résidus s'arrête à la première
    /// entrée qui ne dit rien (la page est à zéro au-delà de ses entrées).
    #[must_use]
    pub const fn is_real(&self) -> bool {
        self.flags & residual_flags::KNOWN != 0
            || self.disp[0] != 0
            || self.disp[1] != 0
            || self.disp[2] != 0
    }

    /// Le sommet est dans une cellule déchirée (R-1281).
    #[must_use]
    pub const fn is_torn(&self) -> bool {
        self.flags & residual_flags::TORN != 0
    }
}

/// Drapeaux d'un résidu, l'octet 7 de [`ResidualEntry`] dans `DEFORM_OUT` au schéma 2 (ADR-246).
///
/// Le masque de déchirure d'un sommet n'a pas de couche à lui : le sommet déchiré a un résidu (l'écart de la fente), et le
/// drapeau le dit. Le rendu lit déjà l'entrée pour déplacer le sommet ; il lit le drapeau au même texel, sans lecture de plus.
pub mod residual_flags {
    /// Le sommet appartient à une cellule déchirée : il prend le matériau du bord déchiré (R-1281).
    pub const TORN: u8 = 1 << 0;
    /// Tous les drapeaux connus : les autres bits sont réservés, à zéro, et le rendu les ignore.
    pub const KNOWN: u8 = TORN;
}

/// Ce que porte une page de `DEFORM_OUT`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum DeformLayer {
    /// Champ plastique : `i8 x 3` et un octet nul par nœud (`RGBA8I` côté GPU).
    Plastic = 0,
    /// Champ élastique : `f16 x 3` et deux octets nuls par nœud (`RGBA16F`).
    Elastic = 1,
    /// Résidus : un [`ResidualEntry`] par sommet, son drapeau [`residual_flags::TORN`] au schéma 2.
    Residual = 2,
}

impl DeformLayer {
    /// Toutes les couches, dans l'ordre de leur valeur.
    pub const ALL: [DeformLayer; 3] = [
        DeformLayer::Plastic,
        DeformLayer::Elastic,
        DeformLayer::Residual,
    ];

    /// Traduit la forme stockée ; `None` sur une valeur inconnue.
    #[must_use]
    pub const fn from_u8(raw: u8) -> Option<Self> {
        Some(match raw {
            0 => DeformLayer::Plastic,
            1 => DeformLayer::Elastic,
            2 => DeformLayer::Residual,
            _ => return None,
        })
    }

    /// Octets d'un élément de la couche.
    #[must_use]
    pub const fn element_bytes(self) -> usize {
        match self {
            DeformLayer::Plastic => 4,
            DeformLayer::Elastic | DeformLayer::Residual => 8,
        }
    }

    /// Octets d'une page entière de la couche.
    #[must_use]
    pub const fn page_bytes(self) -> usize {
        self.element_bytes() * PAGE_NODES
    }
}

/// Une page de champ, un élément de `DEFORM_OUT` aux schémas 1 et 2 : un en-tête de 32 octets, puis la page entière. Le schéma 2
/// (ADR-246) ne change que l'octet 7 d'une entrée de résidu, qui porte [`residual_flags`].
///
/// ```text
/// offset  taille  champ
///      0       8  assembly     handle
///      8       2  region       rang dans la definition
///     10       2  page         rang dans la région : les éléments [256 page ; 256 page + 256[
///     12       2  count        éléments utiles de la page, de 1 à 256
///     14       1  layer        DeformLayer
///     15       1  réservé, 0
///     16       4  quant_step   f32, mètres
///     20       4  version      celle du champ
///     24       3  res          résolution effective du lattice, au niveau de qualité courant
///     27       5  réservé, 0
///     32       …  la page : 1 024 octets (plastique) ou 2 048 (élastique, résidus)
/// ```
///
/// La page est toujours entière, ses éléments inutilisés à zéro : elle se téléverse telle quelle à une place fixe.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformPage<'a> {
    /// L'assembly.
    pub assembly: Handle,
    /// La région, rang dans la definition.
    pub region: u16,
    /// Rang de la page dans la région.
    pub page: u16,
    /// Éléments utiles, de 1 à [`PAGE_NODES`].
    pub count: u16,
    /// Ce que la page porte.
    pub layer: DeformLayer,
    /// Pas de quantification, en mètres.
    pub quant_step: f32,
    /// Version du champ.
    pub version: u32,
    /// Résolution effective : la région sous-échantillonnée n'a plus celle de sa definition (R-1231).
    pub res: [u8; 3],
    /// Les octets de la page, [`DeformLayer::page_bytes`].
    pub data: &'a [u8],
}

impl<'a> DeformPage<'a> {
    /// Octets de l'en-tête.
    pub const HEADER_BYTES: usize = 32;

    /// Écrit la page à la fin de `out`.
    ///
    /// # Panics
    ///
    /// Si `data` n'est pas une page entière ou si `count` sort de `[1, 256]` : l'appelant est le moteur.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        assert_eq!(self.data.len(), self.layer.page_bytes(), "page incomplète");
        assert!((1..=PAGE_NODES).contains(&usize::from(self.count)));
        out.extend_from_slice(&self.assembly.index.to_le_bytes());
        out.extend_from_slice(&self.assembly.generation.to_le_bytes());
        out.extend_from_slice(&self.region.to_le_bytes());
        out.extend_from_slice(&self.page.to_le_bytes());
        out.extend_from_slice(&self.count.to_le_bytes());
        out.extend_from_slice(&[self.layer as u8, 0]);
        out.extend_from_slice(&self.quant_step.to_le_bytes());
        out.extend_from_slice(&self.version.to_le_bytes());
        out.extend_from_slice(&self.res);
        out.extend_from_slice(&[0u8; 5]);
        out.extend_from_slice(self.data);
    }

    /// Lit une page au début de `bytes`, et rend ce qu'elle y occupe ; `None` si elle est tronquée, d'une couche
    /// inconnue ou d'un compte impossible.
    #[must_use]
    pub fn read_le(bytes: &'a [u8]) -> Option<(Self, usize)> {
        let header = bytes.get(..Self::HEADER_BYTES)?;
        let u16_at = |at: usize| u16::from_le_bytes([header[at], header[at + 1]]);
        let u32_at = |at: usize| u32::from_le_bytes(header[at..at + 4].try_into().expect("borne"));
        let layer = DeformLayer::from_u8(header[14])?;
        let count = u16_at(12);
        if !(1..=PAGE_NODES).contains(&usize::from(count)) {
            return None;
        }
        let end = Self::HEADER_BYTES + layer.page_bytes();
        let page = Self {
            assembly: Handle::new(u32_at(0), u32_at(4)),
            region: u16_at(8),
            page: u16_at(10),
            count,
            layer,
            quant_step: f32::from_bits(u32_at(16)),
            version: u32_at(20),
            res: [header[24], header[25], header[26]],
            data: bytes.get(Self::HEADER_BYTES..end)?,
        };
        Some((page, end))
    }
}

/// Les impacts d'une assembly, un élément de `DEFORM_NET` et de `DEFORM_IN` au schéma 1 : un en-tête de 16 octets, puis
/// le bloc du réseau, complété de zéros jusqu'à un multiple de 8.
///
/// ```text
/// offset  taille  champ
///      0       8  assembly       handle, propre au monde natif qui l'écrit ou le lit
///      8       4  impact_count   impacts du bloc
///     12       4  length         octets du bloc, sans le complément
///     16       …  le bloc (`ax_net::impact`)
/// ```
///
/// Le handle ne voyage pas : Java le remplace par l'identifiant réseau à l'envoi, et l'inverse à l'arrivée.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DeformBlock<'a> {
    /// L'assembly, dans le monde natif local.
    pub assembly: Handle,
    /// Impacts du bloc.
    pub impact_count: u32,
    /// Le bloc du réseau, opaque pour Java.
    pub bytes: &'a [u8],
}

impl<'a> DeformBlock<'a> {
    /// Octets de l'en-tête.
    pub const HEADER_BYTES: usize = 16;

    /// Écrit le bloc à la fin de `out`, aligné sur 8.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` octets.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        let length = u32::try_from(self.bytes.len()).expect("au plus u32::MAX octets");
        out.extend_from_slice(&self.assembly.index.to_le_bytes());
        out.extend_from_slice(&self.assembly.generation.to_le_bytes());
        out.extend_from_slice(&self.impact_count.to_le_bytes());
        out.extend_from_slice(&length.to_le_bytes());
        out.extend_from_slice(self.bytes);
        out.extend_from_slice(&[0u8; 8][..self.bytes.len().next_multiple_of(8) - self.bytes.len()]);
    }

    /// Lit un bloc au début de `bytes`, et rend ce qu'il y occupe, complément compris ; `None` s'il est tronqué.
    #[must_use]
    pub fn read_le(bytes: &'a [u8]) -> Option<(Self, usize)> {
        let header = bytes.get(..Self::HEADER_BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(header[at..at + 4].try_into().expect("borne"));
        let length = usize::try_from(u32_at(12)).ok()?;
        let end = Self::HEADER_BYTES.checked_add(length)?;
        let next = end.checked_next_multiple_of(8)?;
        bytes.get(..next)?;
        let block = Self {
            assembly: Handle::new(u32_at(0), u32_at(4)),
            impact_count: u32_at(8),
            bytes: &bytes[Self::HEADER_BYTES..end],
        };
        Some((block, next))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dm::integrity::LATTICE_MAX_NODES;
    use core::mem::{align_of, offset_of, size_of};

    #[test]
    fn t1320_la_disposition_d_un_champ_est_figee() {
        assert_eq!(size_of::<DeformFieldHeader>(), 60);
        assert_eq!(align_of::<DeformFieldHeader>(), 4);
        assert_eq!(offset_of!(DeformFieldHeader, region), 0);
        assert_eq!(offset_of!(DeformFieldHeader, node_count), 8);
        assert_eq!(offset_of!(DeformFieldHeader, quant_step), 12);
        assert_eq!(offset_of!(DeformFieldHeader, plastic_offset), 16);
        assert_eq!(offset_of!(DeformFieldHeader, elastic_offset), 20);
        assert_eq!(offset_of!(DeformFieldHeader, velocity_offset), 24);
        assert_eq!(offset_of!(DeformFieldHeader, dirty_slabs), 28);
        assert_eq!(offset_of!(DeformFieldHeader, version), 32);
        assert_eq!(offset_of!(DeformFieldHeader, energy), 36);
        assert_eq!(offset_of!(DeformFieldHeader, max_strain), 40);
        assert_eq!(offset_of!(DeformFieldHeader, flags), 44);
        assert_eq!(offset_of!(DeformFieldHeader, residual_offset), 48);
        assert_eq!(offset_of!(DeformFieldHeader, residual_count), 52);
        assert_eq!(offset_of!(DeformFieldHeader, last_seq), 56);

        assert_eq!(size_of::<ResidualEntry>(), 8);
        assert_eq!(offset_of!(ResidualEntry, disp), 4);
        assert_eq!(offset_of!(ResidualEntry, flags), 7);
        assert_eq!(
            size_of::<ResidualEntry>(),
            DeformLayer::Residual.element_bytes()
        );
    }

    /// T-1550 (ADR-246) — l'octet 7 d'un résidu porte les drapeaux ; une entrée dit quelque chose d'un sommet par son
    /// déplacement ou par son drapeau, et `TORN` est le bit 0 seul.
    #[test]
    fn t1550_le_drapeau_d_un_residu_est_l_octet_sept() {
        let entry = |disp: [i8; 3], flags: u8| ResidualEntry {
            vertex_index: 9,
            disp,
            flags,
        };
        assert_eq!(residual_flags::TORN, 1);
        assert_eq!(residual_flags::KNOWN, residual_flags::TORN);
        assert!(!entry([0; 3], 0).is_real());
        assert!(entry([0, 0, -1], 0).is_real());
        assert!(entry([1, 0, 0], 0).is_real());
        assert!(entry([0, 1, 0], 0).is_real());
        assert!(entry([0; 3], residual_flags::TORN).is_real());
        assert!(entry([0; 3], residual_flags::TORN).is_torn());
        assert!(!entry([5; 3], 0).is_torn());
        assert!(!entry([5; 3], 2).is_torn());
        // Un bit réservé seul ne dit rien : l'entrée reste vide.
        assert!(!entry([0; 3], 2).is_real());
    }

    #[test]
    fn t1320_le_rang_d_un_noeud_suit_x_puis_y_puis_z() {
        let res = [3u8, 4, 5];
        let mut attendu = 0;
        for z in 0..res[2] {
            for y in 0..res[1] {
                for x in 0..res[0] {
                    assert_eq!(node_index(res, [x, y, z]), attendu);
                    attendu += 1;
                }
            }
        }
        // Le plus grand lattice tient en seize pages, et une page y est une tranche.
        assert_eq!(LATTICE_MAX_NODES as usize, 16 * PAGE_NODES);
        assert_eq!(node_index([16, 16, 16], [0, 0, 1]), PAGE_NODES);
    }

    #[test]
    fn t1321_les_pages_font_l_aller_retour_au_bit_pres() {
        let mut out = Vec::new();
        let datas: Vec<Vec<u8>> = DeformLayer::ALL
            .iter()
            .map(|layer| {
                (0..layer.page_bytes())
                    .map(|i| (i * 7 % 251) as u8)
                    .collect()
            })
            .collect();
        let pages: Vec<DeformPage> = DeformLayer::ALL
            .iter()
            .zip(&datas)
            .map(|(layer, data)| DeformPage {
                assembly: Handle::new(9, 2),
                region: 31,
                page: 15,
                count: 256,
                layer: *layer,
                quant_step: f32::from_bits(0x3B1A_F1B3),
                version: 0x0102_0304,
                res: [16, 15, 14],
                data,
            })
            .collect();
        for page in &pages {
            page.write_le(&mut out);
        }
        assert_eq!(out.len(), 3 * 32 + 1024 + 2048 + 2048);
        assert_eq!(&out[8..16], &[31, 0, 15, 0, 0, 1, 0, 0]);
        assert_eq!(&out[20..32], &[4, 3, 2, 1, 16, 15, 14, 0, 0, 0, 0, 0]);

        let mut at = 0;
        for page in &pages {
            let (read, used) = DeformPage::read_le(&out[at..]).expect("complète");
            assert_eq!(&read, page);
            at += used;
        }
        assert_eq!(at, out.len());

        for length in [0, 31, 32, 1055] {
            assert!(DeformPage::read_le(&out[..length]).is_none(), "{length}");
        }
        for (at, value) in [(14, 3u8), (13, 2), (13, 0)] {
            let mut faux = out.clone();
            faux[at] = value;
            assert!(DeformPage::read_le(&faux).is_none(), "octet {at}");
        }
    }

    #[test]
    fn t1321_les_blocs_font_l_aller_retour_alignes_sur_8() {
        for length in 0..=17usize {
            let contenu: Vec<u8> = (1..=length as u8).collect();
            let block = DeformBlock {
                assembly: Handle::new(5, 6),
                impact_count: 3,
                bytes: &contenu,
            };
            let mut out = Vec::new();
            block.write_le(&mut out);
            block.write_le(&mut out);
            assert_eq!(out.len(), 2 * (16 + length.div_ceil(8) * 8));
            assert_eq!(&out[8..12], &[3, 0, 0, 0]);

            let (read, used) = DeformBlock::read_le(&out).expect("complet");
            assert_eq!(read, block);
            assert_eq!(DeformBlock::read_le(&out[used..]), Some((block, used)));
            for cut in 0..used {
                assert_eq!(DeformBlock::read_le(&out[..cut]), None);
            }
        }
        // Une longueur annoncée qui déborde ne lit rien hors du tampon.
        let mut faux = vec![0u8; 32];
        faux[12..16].copy_from_slice(&u32::MAX.to_le_bytes());
        assert_eq!(DeformBlock::read_le(&faux), None);
    }
}
