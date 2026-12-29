//! Section `STRC` : le réseau structurel des parts d'un asset (C-28, DM-14, ADR-234).
//!
//! Disposition, en petit-boutiste :
//!
//! ```text
//! offset  taille  champ
//!      0       4  layout        1
//!      4       4  part_count
//!      8       4  link_count
//!     12       4  réservé, à zéro
//!     16     …  StructuralPartDesc[part_count]   24 octets chacune
//!      …     …  StructuralLinkDesc[link_count]   56 octets chacune
//!      …     …  order : u16[part_count], complété de zéros jusqu'à un multiple de 4
//! ```
//!
//! `order` est l'ordre topologique du réseau : un parcours en largeur depuis la part racine, voisins pris dans l'ordre des
//! liaisons, puis les parts que rien ne rejoint, par rang. Une part n'y précède que celles qui sont plus loin d'elle du
//! châssis. Le réseau n'est pas un arbre : une liaison peut fermer une boucle, et une part tient tant qu'un chemin la
//! relie au châssis (ADR-234 D6). Le calcul de la chute est celui de C-43.

use super::{A3dError, SectionTag};
use ax_model::dm::integrity::{StructuralLinkDesc, StructuralPartDesc};
use ax_model::dm::limits;

/// Disposition de la section que ce code écrit et lit.
pub const STRC_LAYOUT: u32 = 1;

/// Octets de l'en-tête.
const HEADER_BYTES: usize = 16;

/// Octets d'une liaison écrite : ceux de `StructuralLinkDesc`.
pub const LINK_BYTES: usize = 56;

/// Ce que contient une section `STRC`.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct StructureSection {
    /// Les parts du réseau, dans l'ordre de leur rang.
    pub parts: Vec<StructuralPartDesc>,
    /// Les liaisons.
    pub links: Vec<StructuralLinkDesc>,
    /// L'ordre topologique des parts : chacune y figure une fois.
    pub order: Vec<u16>,
}

/// Encode une section `STRC`.
///
/// # Errors
///
/// [`A3dError::SectionUnwritable`] si un dénombrement dépasse ce qu'un `u32` décrit, ou si `order` ne compte pas les parts.
pub fn encode_structure(section: &StructureSection) -> Result<Vec<u8>, A3dError> {
    let unwritable = || A3dError::SectionUnwritable(SectionTag::STRC);
    if section.order.len() != section.parts.len() {
        return Err(unwritable());
    }
    let part_count = u32::try_from(section.parts.len()).map_err(|_| unwritable())?;
    let link_count = u32::try_from(section.links.len()).map_err(|_| unwritable())?;
    let mut out = Vec::with_capacity(
        HEADER_BYTES
            + section.parts.len() * StructuralPartDesc::BYTES
            + section.links.len() * LINK_BYTES
            + section.order.len() * 2
            + 2,
    );
    for value in [STRC_LAYOUT, part_count, link_count, 0] {
        out.extend_from_slice(&value.to_le_bytes());
    }
    for part in &section.parts {
        out.extend_from_slice(&part.name_hash.to_le_bytes());
        out.extend_from_slice(&part.root_node.to_le_bytes());
        for value in [part.parent_part, part.region_first, part.region_count, 0] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&0u32.to_le_bytes());
    }
    for link in &section.links {
        write_link(&mut out, link);
    }
    for rank in &section.order {
        out.extend_from_slice(&rank.to_le_bytes());
    }
    while out.len() % 4 != 0 {
        out.push(0);
    }
    Ok(out)
}

/// Décode une section `STRC` venue d'un fichier qu'on ne croit pas sur parole (R-540, R-901).
///
/// Le contenu n'est **pas** validé (rangs des parts, capacités, ordre) : C-22 s'en charge sur la sortie.
///
/// # Errors
///
/// [`A3dError::MalformedSection`] au premier écart : en-tête tronqué, disposition inconnue, dénombrement au-delà de ce que
/// C-22 admet — vérifié avant toute allocation —, taille incohérente.
pub fn decode_structure(bytes: &[u8]) -> Result<StructureSection, A3dError> {
    if bytes.len() < HEADER_BYTES {
        return Err(malformed("en-tête tronqué"));
    }
    if read_u32(bytes, 0) != STRC_LAYOUT {
        return Err(malformed("disposition inconnue"));
    }
    let part_count = read_u32(bytes, 4) as usize;
    let link_count = read_u32(bytes, 8) as usize;
    if part_count > limits::MAX_PARTS {
        return Err(malformed("plus de parts que C-22 n'en admet"));
    }
    if link_count > limits::MAX_STRUCTURAL_LINKS {
        return Err(malformed("plus de liaisons que C-22 n'en admet"));
    }
    let order_bytes = (part_count * 2).next_multiple_of(4);
    let expected = HEADER_BYTES
        + part_count * StructuralPartDesc::BYTES
        + link_count * LINK_BYTES
        + order_bytes;
    if bytes.len() != expected {
        return Err(malformed("taille incohérente avec les dénombrements"));
    }

    let mut cursor = HEADER_BYTES;
    let mut parts = Vec::with_capacity(part_count);
    for _ in 0..part_count {
        let entry = &bytes[cursor..cursor + StructuralPartDesc::BYTES];
        parts.push(StructuralPartDesc {
            name_hash: u64::from_le_bytes(entry[0..8].try_into().expect("borne")),
            root_node: read_u32(entry, 8),
            parent_part: read_u16(entry, 12),
            region_first: read_u16(entry, 14),
            region_count: read_u16(entry, 16),
            _pad: 0,
            _pad2: 0,
        });
        cursor += StructuralPartDesc::BYTES;
    }
    let mut links = Vec::with_capacity(link_count);
    for _ in 0..link_count {
        links.push(read_link(&bytes[cursor..cursor + LINK_BYTES]));
        cursor += LINK_BYTES;
    }
    let order = (0..part_count)
        .map(|index| read_u16(bytes, cursor + index * 2))
        .collect();
    Ok(StructureSection {
        parts,
        links,
        order,
    })
}

fn write_link(out: &mut Vec<u8>, link: &StructuralLinkDesc) {
    out.extend_from_slice(&link.name_hash.to_le_bytes());
    out.extend_from_slice(&link.part_a.to_le_bytes());
    out.extend_from_slice(&link.part_b.to_le_bytes());
    out.push(link.kind);
    out.push(link.flags);
    out.extend_from_slice(&0u16.to_le_bytes());
    for value in [link.capacity, link.tensile, link.shear, link.torque] {
        out.extend_from_slice(&value.to_le_bytes());
    }
    for value in link.anchor_local {
        out.extend_from_slice(&value.to_le_bytes());
    }
    out.extend_from_slice(&link.joint.to_le_bytes());
    out.extend_from_slice(&link.propagation.to_le_bytes());
    // Remplissage de fin de `repr(C)`, écrit à zéro.
    out.extend_from_slice(&0u32.to_le_bytes());
}

fn read_link(entry: &[u8]) -> StructuralLinkDesc {
    StructuralLinkDesc {
        name_hash: u64::from_le_bytes(entry[0..8].try_into().expect("borne")),
        part_a: read_u16(entry, 8),
        part_b: read_u16(entry, 10),
        kind: entry[12],
        flags: entry[13],
        _pad: 0,
        capacity: read_f32(entry, 16),
        tensile: read_f32(entry, 20),
        shear: read_f32(entry, 24),
        torque: read_f32(entry, 28),
        anchor_local: [
            read_f32(entry, 32),
            read_f32(entry, 36),
            read_f32(entry, 40),
        ],
        joint: read_u32(entry, 44),
        propagation: read_f32(entry, 48),
    }
}

fn read_u16(bytes: &[u8], at: usize) -> u16 {
    u16::from_le_bytes([bytes[at], bytes[at + 1]])
}

fn read_u32(bytes: &[u8], at: usize) -> u32 {
    u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"))
}

fn read_f32(bytes: &[u8], at: usize) -> f32 {
    f32::from_bits(read_u32(bytes, at))
}

fn malformed(detail: &'static str) -> A3dError {
    A3dError::MalformedSection {
        tag: SectionTag::STRC,
        detail,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_model::dm::integrity::{link_flags, LinkKind};
    use ax_model::dm::scene::NONE_U16;

    fn section() -> StructureSection {
        StructureSection {
            parts: vec![
                StructuralPartDesc {
                    name_hash: 11,
                    root_node: 0,
                    parent_part: NONE_U16,
                    region_first: 0,
                    region_count: 2,
                    _pad: 0,
                    _pad2: 0,
                },
                StructuralPartDesc {
                    name_hash: 22,
                    root_node: 3,
                    parent_part: 0,
                    region_first: NONE_U16,
                    region_count: 0,
                    _pad: 0,
                    _pad2: 0,
                },
                StructuralPartDesc {
                    name_hash: 33,
                    root_node: 5,
                    parent_part: 0,
                    region_first: 2,
                    region_count: 1,
                    _pad: 0,
                    _pad2: 0,
                },
            ],
            links: vec![StructuralLinkDesc {
                name_hash: 44,
                part_a: 0,
                part_b: 1,
                kind: LinkKind::Hinge as u8,
                flags: link_flags::LOAD_BEARING | link_flags::SEVERABLE,
                _pad: 0,
                capacity: 9000.0,
                tensile: 22000.0,
                shear: 13200.0,
                torque: 800.0,
                anchor_local: [0.5, -0.25, 1.0],
                joint: u32::MAX,
                propagation: 0.5,
            }],
            order: vec![0, 1, 2],
        }
    }

    #[test]
    fn strc_une_section_survit_a_son_aller_retour() {
        let original = section();
        let bytes = encode_structure(&original).expect("écriture");
        assert_eq!(decode_structure(&bytes).expect("lecture"), original);
        // Trois rangs de deux octets, complétés à huit.
        assert_eq!(
            bytes.len(),
            16 + 3 * StructuralPartDesc::BYTES + LINK_BYTES + 8
        );
    }

    #[test]
    fn strc_le_remplissage_de_fin_de_liaison_est_ecrit_a_zero() {
        let bytes = encode_structure(&section()).expect("écriture");
        let liaison = 16 + 3 * StructuralPartDesc::BYTES;
        assert_eq!(&bytes[liaison + 52..liaison + 56], &[0, 0, 0, 0]);
        assert_eq!(read_u32(&bytes[liaison..], 44), u32::MAX, "joint");
    }

    #[test]
    fn strc_une_section_tronquee_ou_demesuree_est_refusee() {
        let bytes = encode_structure(&section()).expect("écriture");
        for coupe in [0, 15, 16, 40, bytes.len() - 1] {
            assert!(decode_structure(&bytes[..coupe]).is_err(), "coupe {coupe}");
        }
        let mut gros = bytes.clone();
        gros[4..8].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(decode_structure(&gros).is_err());
        let mut gros = bytes;
        gros[8..12].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(decode_structure(&gros).is_err());
    }

    #[test]
    fn strc_une_disposition_inconnue_est_refusee() {
        let mut bytes = encode_structure(&section()).expect("écriture");
        bytes[0] = 7;
        assert!(decode_structure(&bytes).is_err());
    }

    #[test]
    fn strc_un_ordre_qui_ne_compte_pas_les_parts_ne_s_ecrit_pas() {
        let mut section = section();
        section.order.pop();
        assert!(encode_structure(&section).is_err());
    }

    #[test]
    fn strc_une_section_vide_se_relit() {
        let bytes = encode_structure(&StructureSection::default()).expect("écriture");
        assert_eq!(bytes.len(), HEADER_BYTES);
        assert_eq!(
            decode_structure(&bytes).expect("lecture"),
            StructureSection::default()
        );
    }
}
