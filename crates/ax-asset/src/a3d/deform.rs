//! Section `DEFM` : les régions de déformation d'un asset (C-28, DM-12, ADR-234).
//!
//! Disposition, en petit-boutiste. Chaque tableau annonce sa taille dans l'en-tête, avant toute lecture (R-901) :
//!
//! ```text
//! offset  taille  champ
//!      0       4  layout          2
//!      4       4  region_count
//!      8       4  anchor_bytes    octets des bitsets d'ancrage, tous régions confondues
//!     12       4  binding_count   liaisons de points d'enveloppe
//!     16       4  seam_count      nœuds de couture non propriétaires
//!     20       4  names_bytes     octets de la table des noms
//!     24       4  refined_count   meshes découpés à la maille du champ
//!     28       4  réservé, à zéro
//!     32     …  DeformRegionDesc[region_count]   88 octets chacune
//!      …     …  bitsets d'ancrage                complétés de zéros jusqu'à un multiple de 4
//!      …     …  HullBindingDesc[binding_count]   20 octets chacune
//!      …     …  SeamNodeDesc[seam_count]         8 octets chacune
//!      …     …  RefinedMeshDesc[refined_count]   8 octets chacune, par `source` croissant
//!      …     …  noms : par région, un octet de longueur puis les octets du nom
//! ```
//!
//! Les liaisons d'un sommet au lattice **ne sont pas stockées** (R-883) : le rang de région et le poids de déformation
//! sont dans `Vertex`. Un bitset d'ancrage compte un bit par nœud, le nœud de rang `i` étant le bit `i % 8` de l'octet
//! `i / 8`, de la position `anchor_mask_offset` de sa région. Les noms sont ceux que les definitions et les sauvegardes
//! emploient (CAP-38) : l'empreinte de `DeformRegionDesc` ne les rend pas.

use super::{A3dError, SectionTag};
use ax_model::dm::geometry::MeshDesc;
use ax_model::dm::integrity::{
    DeformRegionDesc, HullBindingDesc, RefinedMeshDesc, SeamNodeDesc, REGIONS_FORMAT_MAX,
};
use ax_model::dm::limits;

/// Disposition de la section que ce code écrit et lit : 2 depuis la tôle découpée (A416).
pub const DEFM_LAYOUT: u32 = 2;

/// Octets de l'en-tête.
const HEADER_BYTES: usize = 32;

/// Octets d'une région écrite : ceux de `DeformRegionDesc`.
pub const REGION_BYTES: usize = 88;

/// Plus grand bitset d'ancrage d'une région, en octets : 4 096 nœuds.
const MAX_ANCHOR_BYTES_PER_REGION: usize = 512;

/// Plafond des liaisons de points d'enveloppe d'un asset, avant toute allocation (R-901) : au plus `MAX_COLLIDERS`
/// colliders, chacun d'au plus 256 points, qu'une région d'un pavage peut se partager.
pub const MAX_HULL_BINDINGS: usize = limits::MAX_COLLIDERS * 256;

/// Plafond des nœuds de couture d'un asset, avant toute allocation (R-901) : chaque nœud d'une région en est un au plus.
pub const MAX_SEAM_NODES: usize = REGIONS_FORMAT_MAX * 4096;

/// Plafond des meshes découpés d'un asset, avant toute allocation (R-901) : un mesh a trois indices au moins.
pub const MAX_REFINED_MESHES: usize = limits::MAX_INDICES / 3;

/// Ce que contient une section `DEFM`.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct DeformSection {
    /// Les régions, dans l'ordre de leur rang. Celles d'une même part se suivent.
    pub regions: Vec<DeformRegionDesc>,
    /// Le nom de chaque région, dans le même ordre.
    pub names: Vec<String>,
    /// Les bitsets d'ancrage, concaténés.
    pub anchor_masks: Vec<u8>,
    /// Les liaisons de points d'enveloppe, groupées par région.
    pub bindings: Vec<HullBindingDesc>,
    /// Les nœuds de couture, triés par `(region, node)`.
    pub seams: Vec<SeamNodeDesc>,
    /// Les meshes qui ont une version découpée à la maille du champ, par `source` croissant (ADR-234 D11).
    pub refined: Vec<RefinedMeshDesc>,
}

impl DeformSection {
    /// Vérifie les meshes découpés contre la table des meshes : deux rangs qui existent, une version découpée par mesh au
    /// plus, et la même plage de sommets — c'est elle que le rendu suppose en échangeant l'un pour l'autre.
    ///
    /// # Errors
    ///
    /// [`A3dError::MalformedSection`] au premier écart.
    pub fn check_refined(&self, meshes: &[MeshDesc]) -> Result<(), A3dError> {
        if self.refined.windows(2).any(|p| p[0].source >= p[1].source) {
            return Err(malformed("meshes découpés dans le désordre"));
        }
        for entry in &self.refined {
            let (Some(source), Some(refined)) = (
                meshes.get(entry.source as usize),
                meshes.get(entry.refined as usize),
            ) else {
                return Err(malformed("mesh découpé hors de la table des meshes"));
            };
            if entry.source == entry.refined
                || source.vertex_offset != refined.vertex_offset
                || source.vertex_count != refined.vertex_count
                || source.material != refined.material
            {
                return Err(malformed(
                    "mesh découpé d'une autre géométrie que sa source",
                ));
            }
        }
        Ok(())
    }
}

/// Encode une section `DEFM`.
///
/// # Errors
///
/// [`A3dError::SectionUnwritable`] si un dénombrement dépasse ce qu'un `u32` décrit, ou si les noms ne suivent pas les
/// régions.
pub fn encode_deform(section: &DeformSection) -> Result<Vec<u8>, A3dError> {
    let unwritable = || A3dError::SectionUnwritable(SectionTag::DEFM);
    if section.names.len() != section.regions.len() {
        return Err(unwritable());
    }
    let region_count = u32::try_from(section.regions.len()).map_err(|_| unwritable())?;
    let anchor_bytes = u32::try_from(section.anchor_masks.len()).map_err(|_| unwritable())?;
    let binding_count = u32::try_from(section.bindings.len()).map_err(|_| unwritable())?;
    let seam_count = u32::try_from(section.seams.len()).map_err(|_| unwritable())?;
    let refined_count = u32::try_from(section.refined.len()).map_err(|_| unwritable())?;
    let names_bytes: usize = section.names.iter().map(|name| 1 + name.len()).sum();
    if section
        .names
        .iter()
        .any(|name| name.len() > limits::MAX_NAME_BYTES)
    {
        return Err(unwritable());
    }
    let names_bytes = u32::try_from(names_bytes).map_err(|_| unwritable())?;

    let mut out = Vec::with_capacity(
        HEADER_BYTES
            + section.regions.len() * REGION_BYTES
            + section.anchor_masks.len()
            + section.bindings.len() * HullBindingDesc::BYTES
            + section.seams.len() * SeamNodeDesc::BYTES
            + section.refined.len() * RefinedMeshDesc::BYTES
            + names_bytes as usize,
    );
    for value in [
        DEFM_LAYOUT,
        region_count,
        anchor_bytes,
        binding_count,
        seam_count,
        names_bytes,
        refined_count,
        0,
    ] {
        out.extend_from_slice(&value.to_le_bytes());
    }
    for region in &section.regions {
        write_region(&mut out, region);
    }
    out.extend_from_slice(&section.anchor_masks);
    pad4(&mut out);
    for binding in &section.bindings {
        out.extend_from_slice(&binding.collider.to_le_bytes());
        out.extend_from_slice(&binding.point.to_le_bytes());
        out.extend_from_slice(&binding.cell);
        out.push(0);
        for value in binding.frac {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }
    for seam in &section.seams {
        for value in [seam.region, seam.node, seam.owner_region, seam.owner_node] {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }
    for entry in &section.refined {
        out.extend_from_slice(&entry.source.to_le_bytes());
        out.extend_from_slice(&entry.refined.to_le_bytes());
    }
    for name in &section.names {
        // Un nom fait au plus 64 octets : l'octet de longueur le dit.
        out.push(name.len() as u8);
        out.extend_from_slice(name.as_bytes());
    }
    Ok(out)
}

/// Décode une section `DEFM` venue d'un fichier qu'on ne croit pas sur parole (R-540, R-901).
///
/// Une disposition que ce code ne connaît pas est un refus : `Ok(None)` n'existe pas ici, la section est lue ou refusée,
/// comme `PHYS`. Le contenu n'est **pas** validé (rangs, volumes, ancrages) : c'est le travail de C-22, que l'appelant
/// repasse sur la sortie.
///
/// # Errors
///
/// [`A3dError::MalformedSection`] au premier écart : en-tête tronqué, disposition inconnue, dénombrement au-delà de ce que
/// C-22 admet — vérifié avant toute allocation —, taille incohérente, nom illisible.
pub fn decode_deform(bytes: &[u8]) -> Result<DeformSection, A3dError> {
    if bytes.len() < HEADER_BYTES {
        return Err(malformed("en-tête tronqué"));
    }
    if read_u32(bytes, 0) != DEFM_LAYOUT {
        return Err(malformed("disposition inconnue"));
    }
    let region_count = read_u32(bytes, 4) as usize;
    let anchor_bytes = read_u32(bytes, 8) as usize;
    let binding_count = read_u32(bytes, 12) as usize;
    let seam_count = read_u32(bytes, 16) as usize;
    let names_bytes = read_u32(bytes, 20) as usize;
    let refined_count = read_u32(bytes, 24) as usize;
    if region_count > REGIONS_FORMAT_MAX {
        return Err(malformed("plus de régions que le format n'en désigne"));
    }
    if anchor_bytes > region_count * MAX_ANCHOR_BYTES_PER_REGION {
        return Err(malformed("bitsets d'ancrage démesurés"));
    }
    if binding_count > MAX_HULL_BINDINGS {
        return Err(malformed("plus de liaisons d'enveloppe qu'admis"));
    }
    if seam_count > MAX_SEAM_NODES {
        return Err(malformed("plus de nœuds de couture qu'admis"));
    }
    if names_bytes > region_count * (1 + limits::MAX_NAME_BYTES) {
        return Err(malformed("table des noms démesurée"));
    }
    if refined_count > MAX_REFINED_MESHES {
        return Err(malformed("plus de meshes découpés qu'admis"));
    }
    let anchors_padded = anchor_bytes.next_multiple_of(4);
    let expected = HEADER_BYTES
        + region_count * REGION_BYTES
        + anchors_padded
        + binding_count * HullBindingDesc::BYTES
        + seam_count * SeamNodeDesc::BYTES
        + refined_count * RefinedMeshDesc::BYTES
        + names_bytes;
    if bytes.len() != expected {
        return Err(malformed("taille incohérente avec les dénombrements"));
    }

    let mut cursor = HEADER_BYTES;
    let mut regions = Vec::with_capacity(region_count);
    for _ in 0..region_count {
        regions.push(read_region(&bytes[cursor..cursor + REGION_BYTES]));
        cursor += REGION_BYTES;
    }
    let anchor_masks = bytes[cursor..cursor + anchor_bytes].to_vec();
    cursor += anchors_padded;
    let mut bindings = Vec::with_capacity(binding_count);
    for _ in 0..binding_count {
        let entry = &bytes[cursor..cursor + HullBindingDesc::BYTES];
        bindings.push(HullBindingDesc {
            collider: read_u16(entry, 0),
            point: read_u16(entry, 2),
            cell: [entry[4], entry[5], entry[6]],
            _pad: 0,
            frac: [read_f32(entry, 8), read_f32(entry, 12), read_f32(entry, 16)],
        });
        cursor += HullBindingDesc::BYTES;
    }
    let mut seams = Vec::with_capacity(seam_count);
    for _ in 0..seam_count {
        let entry = &bytes[cursor..cursor + SeamNodeDesc::BYTES];
        seams.push(SeamNodeDesc {
            region: read_u16(entry, 0),
            node: read_u16(entry, 2),
            owner_region: read_u16(entry, 4),
            owner_node: read_u16(entry, 6),
        });
        cursor += SeamNodeDesc::BYTES;
    }
    let mut refined = Vec::with_capacity(refined_count);
    for _ in 0..refined_count {
        refined.push(RefinedMeshDesc {
            source: read_u32(bytes, cursor),
            refined: read_u32(bytes, cursor + 4),
        });
        cursor += RefinedMeshDesc::BYTES;
    }
    let names = read_names(&bytes[cursor..], region_count)?;
    Ok(DeformSection {
        regions,
        names,
        anchor_masks,
        bindings,
        seams,
        refined,
    })
}

fn read_names(mut bytes: &[u8], count: usize) -> Result<Vec<String>, A3dError> {
    let mut names = Vec::with_capacity(count);
    for _ in 0..count {
        let Some((&length, rest)) = bytes.split_first() else {
            return Err(malformed("table des noms tronquée"));
        };
        let length = usize::from(length);
        if length > limits::MAX_NAME_BYTES || rest.len() < length {
            return Err(malformed("nom de région illisible"));
        }
        let (name, rest) = rest.split_at(length);
        let text = core::str::from_utf8(name).map_err(|_| malformed("nom de région illisible"))?;
        names.push(text.to_owned());
        bytes = rest;
    }
    if bytes.is_empty() {
        Ok(names)
    } else {
        Err(malformed("octets en trop après les noms"))
    }
}

fn write_region(out: &mut Vec<u8>, region: &DeformRegionDesc) {
    out.extend_from_slice(&region.name_hash.to_le_bytes());
    out.extend_from_slice(&region.root_node.to_le_bytes());
    out.extend_from_slice(&region.part.to_le_bytes());
    out.extend_from_slice(&region.res);
    out.push(region.flags);
    // Remplissage de `repr(C)` entre `flags` et `obb_center` : écrit à zéro, jamais la mémoire.
    out.extend_from_slice(&[0, 0]);
    for value in region
        .obb_center
        .into_iter()
        .chain(region.obb_half)
        .chain(region.obb_rot)
    {
        out.extend_from_slice(&value.to_le_bytes());
    }
    out.extend_from_slice(&region.thickness.to_le_bytes());
    out.extend_from_slice(&region.max_disp.to_le_bytes());
    out.extend_from_slice(&region.anchor_mask_offset.to_le_bytes());
    out.extend_from_slice(&region.node_count.to_le_bytes());
    out.extend_from_slice(&region.hull_binding_offset.to_le_bytes());
    out.extend_from_slice(&region.hull_binding_count.to_le_bytes());
    out.extend_from_slice(&region.material.to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes());
}

fn read_region(entry: &[u8]) -> DeformRegionDesc {
    let triple = |at: usize| {
        [
            read_f32(entry, at),
            read_f32(entry, at + 4),
            read_f32(entry, at + 8),
        ]
    };
    DeformRegionDesc {
        name_hash: u64::from_le_bytes(entry[0..8].try_into().expect("borne")),
        root_node: read_u32(entry, 8),
        part: read_u16(entry, 12),
        res: [entry[14], entry[15], entry[16]],
        flags: entry[17],
        obb_center: triple(20),
        obb_half: triple(32),
        obb_rot: [
            read_f32(entry, 44),
            read_f32(entry, 48),
            read_f32(entry, 52),
            read_f32(entry, 56),
        ],
        thickness: read_f32(entry, 60),
        max_disp: read_f32(entry, 64),
        anchor_mask_offset: read_u32(entry, 68),
        node_count: read_u32(entry, 72),
        hull_binding_offset: read_u32(entry, 76),
        hull_binding_count: read_u32(entry, 80),
        material: read_u16(entry, 84),
        _pad: 0,
    }
}

fn pad4(out: &mut Vec<u8>) {
    while !out.len().is_multiple_of(4) {
        out.push(0);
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
        tag: SectionTag::DEFM,
        detail,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_model::dm::integrity::region_flags;

    fn region(seed: u32) -> DeformRegionDesc {
        DeformRegionDesc {
            name_hash: 0x0123_4567_89AB_CDEF ^ u64::from(seed),
            root_node: seed,
            part: 3,
            res: [4, 5, 2],
            flags: region_flags::SHELL | region_flags::TILED,
            obb_center: [1.0, 2.0, 3.0],
            obb_half: [0.5, 0.25, 0.125],
            obb_rot: [0.0, 0.0, 0.0, 1.0],
            thickness: 0.002,
            max_disp: 0.1,
            anchor_mask_offset: 0,
            node_count: 40,
            hull_binding_offset: 0,
            hull_binding_count: 1,
            material: 0,
            _pad: 0,
        }
    }

    fn section() -> DeformSection {
        DeformSection {
            regions: vec![region(1), region(2)],
            names: vec!["capot".to_owned(), "capot.1".to_owned()],
            anchor_masks: vec![0b1010_0101, 0xFF, 0x01, 0, 0, 0, 0x80, 0, 0, 0],
            bindings: vec![HullBindingDesc {
                collider: 7,
                point: 11,
                cell: [1, 2, 0],
                _pad: 0,
                frac: [0.25, 0.5, 1.0],
            }],
            seams: vec![SeamNodeDesc {
                region: 1,
                node: 0,
                owner_region: 0,
                owner_node: 3,
            }],
            refined: vec![
                RefinedMeshDesc {
                    source: 0,
                    refined: 4,
                },
                RefinedMeshDesc {
                    source: 2,
                    refined: 5,
                },
            ],
        }
    }

    #[test]
    fn defm_une_section_survit_a_son_aller_retour() {
        let original = section();
        let bytes = encode_deform(&original).expect("écriture");
        assert_eq!(decode_deform(&bytes).expect("lecture"), original);
    }

    #[test]
    fn defm_l_ecriture_est_celle_de_la_disposition() {
        let bytes = encode_deform(&section()).expect("écriture");
        assert_eq!(read_u32(&bytes, 0), DEFM_LAYOUT);
        assert_eq!(read_u32(&bytes, 4), 2, "region_count");
        assert_eq!(read_u32(&bytes, 8), 10, "anchor_bytes");
        assert_eq!(read_u32(&bytes, 12), 1, "binding_count");
        assert_eq!(read_u32(&bytes, 16), 1, "seam_count");
        // 5 + 7 octets de noms, chacun précédé de sa longueur.
        assert_eq!(read_u32(&bytes, 20), 14, "names_bytes");
        // Les bitsets, complétés à un multiple de 4 : 10 octets deviennent 12.
        assert_eq!(read_u32(&bytes, 24), 2, "refined_count");
        assert_eq!(read_u32(&bytes, 28), 0, "réservé");
        let attendu = 32 + 2 * REGION_BYTES + 12 + 20 + 8 + 16 + 14;
        assert_eq!(bytes.len(), attendu);
        // La première région : son empreinte, puis son nœud racine.
        assert_eq!(
            u64::from_le_bytes(bytes[32..40].try_into().unwrap()),
            0x0123_4567_89AB_CDEF ^ 1
        );
        assert_eq!(read_u32(&bytes, 40), 1);
    }

    #[test]
    fn defm_le_remplissage_de_repr_c_est_ecrit_a_zero() {
        let bytes = encode_deform(&section()).expect("écriture");
        assert_eq!(&bytes[32 + 18..32 + 20], &[0, 0]);
    }

    #[test]
    fn defm_une_section_tronquee_est_refusee() {
        let bytes = encode_deform(&section()).expect("écriture");
        for coupe in [0, 8, 31, 32, 40, bytes.len() - 1] {
            assert!(decode_deform(&bytes[..coupe]).is_err(), "coupe {coupe}");
        }
    }

    #[test]
    fn defm_une_disposition_inconnue_est_refusee() {
        let mut bytes = encode_deform(&section()).expect("écriture");
        bytes[0] = 9;
        assert!(decode_deform(&bytes).is_err());
    }

    #[test]
    fn defm_un_denombrement_demesure_est_refuse_avant_toute_allocation() {
        let mut bytes = encode_deform(&section()).expect("écriture");
        bytes[4..8].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(decode_deform(&bytes).is_err());
        let mut bytes = encode_deform(&section()).expect("écriture");
        bytes[12..16].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(decode_deform(&bytes).is_err());
        let mut bytes = encode_deform(&section()).expect("écriture");
        bytes[16..20].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(decode_deform(&bytes).is_err());
        let mut bytes = encode_deform(&section()).expect("écriture");
        bytes[24..28].copy_from_slice(&u32::MAX.to_le_bytes());
        assert!(decode_deform(&bytes).is_err());
    }

    #[test]
    fn t1624_un_mesh_decoupe_partage_la_plage_de_sommets_de_sa_source() {
        let mesh = |vertex_offset, vertex_count, material| MeshDesc {
            vertex_offset,
            vertex_count,
            index_offset: 0,
            index_count: 3,
            material,
            lod: 0,
            flags: 0,
            aabb_min: [0.0; 3],
            aabb_max: [1.0; 3],
            region: 0,
            uv0_range: 0,
        };
        let table = |entries: &[(u32, u32)]| DeformSection {
            refined: entries
                .iter()
                .map(|(source, refined)| RefinedMeshDesc {
                    source: *source,
                    refined: *refined,
                })
                .collect(),
            ..DeformSection::default()
        };
        let meshes = [mesh(0, 8, 0), mesh(8, 4, 0), mesh(0, 8, 0), mesh(8, 4, 1)];
        assert!(table(&[]).check_refined(&meshes).is_ok());
        assert!(table(&[(0, 2)]).check_refined(&meshes).is_ok());
        for (raison, entries) in [
            ("un rang absent", vec![(0, 4)]),
            ("une source absente", vec![(4, 0)]),
            ("lui-même", vec![(0, 0)]),
            ("une autre plage", vec![(0, 1)]),
            ("un autre matériau", vec![(1, 3)]),
            ("deux fois la même source", vec![(0, 2), (0, 2)]),
            ("dans le désordre", vec![(2, 0), (0, 2)]),
        ] {
            assert!(table(&entries).check_refined(&meshes).is_err(), "{raison}");
        }
    }

    #[test]
    fn defm_un_nom_illisible_est_refuse() {
        let mut bytes = encode_deform(&section()).expect("écriture");
        let dernier = bytes.len() - 1;
        bytes[dernier] = 0xFF;
        assert!(decode_deform(&bytes).is_err());
    }

    #[test]
    fn defm_des_noms_qui_ne_suivent_pas_les_regions_ne_s_ecrivent_pas() {
        let mut section = section();
        section.names.pop();
        assert!(encode_deform(&section).is_err());
    }

    #[test]
    fn defm_une_section_vide_se_relit() {
        let bytes = encode_deform(&DeformSection::default()).expect("écriture");
        assert_eq!(bytes.len(), HEADER_BYTES);
        assert_eq!(
            decode_deform(&bytes).expect("lecture"),
            DeformSection::default()
        );
    }
}
