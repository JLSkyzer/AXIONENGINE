//! Le rapport des impacts d'un tick, la dernière section de `SIM_OUT` depuis le schéma 25 (C-41, ADR-235 D9).
//!
//! [`ImpactDesc`](super::impact::ImpactDesc) ne quitte pas le natif ; ce que Java en lit (dégâts, API, journal, métriques)
//! est ici, au point du monde.

use super::handle::Handle;

/// Les compteurs du solveur d'impacts sur le tick : l'en-tête de la section, 32 octets, little-endian.
///
/// ```text
/// offset  taille  champ
///      0       4  count          u32, le nombre de rapports qui suivent
///      4       4  aggregated     u32, impacts fondus dans un autre
///      8       4  rejected       u32, impacts rejetés (E-8020)
///     12       4  clipped        u32, énergies ramenées à damage.max_impact_energy
///     16       4  deep_clamped   u32, enfoncements ramenés à la moitié du rayon
///     20       4  réservé, à zéro
///     24       8  energy_sum     f64, joules dissipés par les contacts, avant partage
/// ```
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct ImpactSectionHeader {
    /// Impacts fondus dans un autre.
    pub aggregated: u32,
    /// Impacts rejetés.
    pub rejected: u32,
    /// Énergies ramenées à `damage.max_impact_energy`.
    pub clipped: u32,
    /// Enfoncements ramenés à la moitié du rayon.
    pub deep_clamped: u32,
    /// Énergie dissipée par les contacts, en joules, avant partage.
    pub energy_sum: f64,
}

/// Un impact pour Java : 112 octets, little-endian.
///
/// ```text
/// offset  taille  champ
///      0       8  assembly         handle
///      8       8  other            handle, absent pour le monde ou une entité
///     16      24  point            f64 x 3, monde
///     40      12  normal           f32 x 3, monde, sortante de la pièce frappée
///     52      32  energy, normal_energy, shear_energy, rel_speed, effective_mass, indenter_radius,
///                 contact_area, depth      f32 chacun
///     84       4  seq              u32
///     88       4  author           u32, entité, 0 sans
///     92       4  other_entity     u32, l'entité heurtée, 0 sans
///     96       6  part, zone, region       u16 chacun, 65 535 sans
///    102       4  material_self, material_other    u16 chacun
///    106       2  source, flags    u8 chacun
///    108       4  réservé, à zéro
/// ```
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImpactReport {
    /// L'assembly frappée.
    pub assembly: Handle,
    /// L'autre assembly.
    pub other: Handle,
    /// Le point, dans le monde.
    pub point: [f64; 3],
    /// La normale sortante, dans le monde.
    pub normal: [f32; 3],
    /// Énergie absorbée par ce côté, en joules.
    pub energy: f32,
    /// Sa part normale.
    pub normal_energy: f32,
    /// Sa part tangentielle.
    pub shear_energy: f32,
    /// Vitesse relative, en m/s ; nulle pour une charge tenue.
    pub rel_speed: f32,
    /// Masse effective, en kg.
    pub effective_mass: f32,
    /// Rayon effectif de l'indenteur, en mètres.
    pub indenter_radius: f32,
    /// Aire de contact, en m².
    pub contact_area: f32,
    /// Enfoncement, en mètres.
    pub depth: f32,
    /// Rang de l'impact dans la vie de l'assembly.
    pub seq: u32,
    /// Auteur du choc, entité, `0` sans.
    pub author: u32,
    /// L'entité heurtée, `0` sans.
    pub other_entity: u32,
    /// La part.
    pub part: u16,
    /// La zone.
    pub zone: u16,
    /// La région.
    pub region: u16,
    /// Matériau de la pièce frappée.
    pub material_self: u16,
    /// Matériau de l'autre côté.
    pub material_other: u16,
    /// Origine, voir [`ImpactOrigin`](super::impact::ImpactOrigin).
    pub source: u8,
    /// Nature, voir [`impact_flags`](super::impact::impact_flags).
    pub flags: u8,
}

impl ImpactReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 112;
    /// Taille de l'en-tête de la section.
    pub const SECTION_HEADER_BYTES: usize = 32;

    /// Écrit le rapport à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        for handle in [self.assembly, self.other] {
            out.extend_from_slice(&handle.index.to_le_bytes());
            out.extend_from_slice(&handle.generation.to_le_bytes());
        }
        for value in self.point {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in self.normal.into_iter().chain([
            self.energy,
            self.normal_energy,
            self.shear_energy,
            self.rel_speed,
            self.effective_mass,
            self.indenter_radius,
            self.contact_area,
            self.depth,
        ]) {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in [self.seq, self.author, self.other_entity] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in [
            self.part,
            self.zone,
            self.region,
            self.material_self,
            self.material_other,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&[self.source, self.flags, 0, 0, 0, 0]);
    }

    /// Écrit la section : ses compteurs, puis ses rapports.
    ///
    /// # Panics
    /// Au-delà de `u32::MAX` rapports.
    pub fn write_section(header: &ImpactSectionHeader, reports: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(reports.len()).expect("au plus u32::MAX impacts");
        for value in [
            count,
            header.aggregated,
            header.rejected,
            header.clipped,
            header.deep_clamped,
            0,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&header.energy_sum.to_le_bytes());
        for report in reports {
            report.write_le(out);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn t1356_la_section_des_impacts_a_sa_disposition() {
        let report = ImpactReport {
            assembly: Handle::new(7, 1),
            other: Handle::new(9, 2),
            point: [1.5, -64.0, 30_000_000.25],
            normal: [0.0, 1.0, -0.5],
            energy: 52.0,
            normal_energy: 56.0,
            shear_energy: 60.0,
            rel_speed: 64.0,
            effective_mass: 68.0,
            indenter_radius: 72.0,
            contact_area: 76.0,
            depth: 80.0,
            seq: 84,
            author: 88,
            other_entity: 92,
            part: 96,
            zone: 98,
            region: 100,
            material_self: 102,
            material_other: 104,
            source: 6,
            flags: 9,
        };
        let header = ImpactSectionHeader {
            aggregated: 4,
            rejected: 8,
            clipped: 12,
            deep_clamped: 16,
            energy_sum: 24.5,
        };
        let mut bytes = Vec::new();
        ImpactReport::write_section(&header, &[report, report], &mut bytes);
        assert_eq!(
            bytes.len(),
            ImpactReport::SECTION_HEADER_BYTES + 2 * ImpactReport::BYTES
        );
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
        assert_eq!([u32_at(0), u32_at(4), u32_at(8), u32_at(12)], [2, 4, 8, 12]);
        assert_eq!([u32_at(16), u32_at(20)], [16, 0]);
        assert_eq!(&bytes[24..32], &24.5f64.to_le_bytes());
        for base in [32, 144] {
            assert_eq!([u32_at(base), u32_at(base + 4)], [7, 1]);
            assert_eq!([u32_at(base + 8), u32_at(base + 12)], [9, 2]);
            assert_eq!(
                &bytes[base + 32..base + 40],
                &30_000_000.25f64.to_le_bytes()
            );
            assert_eq!(f32::from_bits(u32_at(base + 44)), 1.0);
            // Chaque champ porte son propre offset.
            for at in (52..84).step_by(4) {
                assert_eq!(f32::from_bits(u32_at(base + at)), at as f32);
            }
            for at in [84, 88, 92] {
                assert_eq!(u32_at(base + at) as usize, at);
            }
            for at in (96..106).step_by(2) {
                assert_eq!(
                    u16::from_le_bytes([bytes[base + at], bytes[base + at + 1]]) as usize,
                    at
                );
            }
            assert_eq!(&bytes[base + 106..base + 112], &[6, 9, 0, 0, 0, 0]);
        }
    }
}
