//! DM-13 — l'impact, unique entrée du système de dommage (R-220), et la charge d'`IMPACT_IN` (ADR-232).
//!
//! Deux structures, deux moments :
//!
//! - [`ExternalImpact`] : ce qu'un impact d'origine Minecraft ou d'un mod dit de lui-même, en espace monde, avant que
//!   le solveur (C-41) ne l'ait rapporté à une pièce ; Java les écrit dans `IMPACT_IN` ;
//! - [`ImpactDesc`] : l'impact résolu, en espace de part, qui ne quitte pas le natif.
//!
//! Ni l'une ni l'autre n'entre dans le noyau de déformation : il ne reçoit que la forme arrondie d'un [`ImpactDesc`],
//! celle du réseau (`ax_det::impact`, R-292).

use super::handle::Handle;

/// Nature d'un impact (DM-13), dans l'ordre d'`ImpactFlag` de l'API.
pub mod impact_flags {
    /// Contact tranchant.
    pub const SHARP: u8 = 1 << 0;
    /// Contact contondant.
    pub const BLUNT: u8 = 1 << 1;
    /// Apport thermique.
    pub const THERMAL: u8 = 1 << 2;
    /// Sollicitation continue plutôt qu'un choc unique.
    pub const CONTINUOUS: u8 = 1 << 3;
    /// Tous les bits que le format connaît ; les autres sont refusés à la lecture.
    pub const ALL: u8 = SHARP | BLUNT | THERMAL | CONTINUOUS;
}

/// Origine d'un impact (DM-13, 13.2).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum ImpactOrigin {
    /// Contact du monde physique.
    Contact = 0,
    /// Explosion.
    Explosion = 1,
    /// Projectile.
    Projectile = 2,
    /// Feu ou lave.
    Fire = 3,
    /// Appel de l'API.
    Api = 4,
    /// Chute.
    Fall = 5,
    /// Écrasement sous une charge tenue.
    Crush = 6,
}

impl ImpactOrigin {
    /// Toutes les origines, dans l'ordre de leur valeur.
    pub const ALL: [ImpactOrigin; 7] = [
        ImpactOrigin::Contact,
        ImpactOrigin::Explosion,
        ImpactOrigin::Projectile,
        ImpactOrigin::Fire,
        ImpactOrigin::Api,
        ImpactOrigin::Fall,
        ImpactOrigin::Crush,
    ];

    /// Traduit la forme stockée ; `None` sur une valeur inconnue, qui ne se devine pas.
    #[must_use]
    pub const fn from_u8(raw: u8) -> Option<Self> {
        Some(match raw {
            0 => ImpactOrigin::Contact,
            1 => ImpactOrigin::Explosion,
            2 => ImpactOrigin::Projectile,
            3 => ImpactOrigin::Fire,
            4 => ImpactOrigin::Api,
            5 => ImpactOrigin::Fall,
            6 => ImpactOrigin::Crush,
            _ => return None,
        })
    }
}

/// L'auteur « personne » : les identifiants d'entité de Minecraft commencent à 1.
pub const NO_AUTHOR: u32 = 0;

/// L'indice « aucun » d'une zone, d'une région ou d'une source.
pub const NO_INDEX: u16 = u16::MAX;

/// Un impact résolu (DM-13), en espace de part.
///
/// C-41 en écrit tout sauf [`deform_energy`](Self::deform_energy) et [`stress`](Self::stress), que la répartition de
/// C-35 calcule (13.3) et que C-42 lit. Ils voyagent avec l'impact parce que le client, qui n'exécute pas C-35
/// (T-827), ne saurait pas les retrouver.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImpactDesc {
    /// L'assembly frappée.
    pub assembly: Handle,
    /// L'autre assembly ; absente pour le monde ou une entité.
    pub other: Handle,
    /// La part frappée.
    pub part: u16,
    /// La zone de dommage, ou [`NO_INDEX`].
    pub zone: u16,
    /// La région de déformation, rang dans la table de la definition, ou [`NO_INDEX`].
    pub region: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
    /// Le point, en mètres, dans l'espace de la part.
    pub point_local: [f32; 3],
    /// La normale, unitaire, sortante de la pièce frappée.
    pub normal_local: [f32; 3],
    /// La direction du glissement, unitaire ; nulle sans énergie tangentielle.
    pub tangent_local: [f32; 3],
    /// Énergie absorbée par ce côté du choc, en joules.
    pub energy: f32,
    /// Sa composante normale, en joules.
    pub normal_energy: f32,
    /// Sa composante tangentielle, en joules.
    pub shear_energy: f32,
    /// `E_def` : la part de l'énergie qui va à la déformation, en joules (13.3, étape 4).
    pub deform_energy: f32,
    /// `sigma` : la contrainte apparente, en pascals (13.3, étape 2).
    pub stress: f32,
    /// `R_eff` : le rayon effectif de l'indenteur, en mètres (13.3bis).
    pub indenter_radius: f32,
    /// Masse effective, en kilogrammes.
    pub effective_mass: f32,
    /// Aire de contact, en mètres carrés.
    pub contact_area: f32,
    /// Vitesse relative, en mètres par seconde.
    pub rel_speed: f32,
    /// Matériau de la pièce frappée.
    pub material_self: u16,
    /// Matériau de l'autre côté.
    pub material_other: u16,
    /// Origine, voir [`ImpactOrigin`].
    pub source: u8,
    /// Nature, voir [`impact_flags`].
    pub flags: u8,
    /// Réservé, à zéro.
    pub _pad2: u16,
    /// Rang de l'impact dans la vie de l'assembly, à partir de 1, dans l'ordre où le noyau l'applique (R-221).
    pub seq: u32,
    /// Auteur du choc, identifiant d'entité de Minecraft, ou [`NO_AUTHOR`] : qui conduisait, tirait ou a poussé en
    /// dernier. Sans effet sur la physique ni sur le champ ; les dégâts, l'API et le journal le lisent.
    pub author: u32,
}

/// Un impact d'origine extérieure à la physique, un élément d'`IMPACT_IN` au schéma 1 : 64 octets, little-endian.
///
/// ```text
/// offset  taille  champ
///      0       8  assembly        handle (index u32, génération u32)
///      8      24  point           f64 x 3, monde, mètres
///     32      12  normal          f32 x 3, monde, unitaire, sortante de la pièce frappée
///     44       4  energy          f32, joules
///     48       4  contact_area    f32, m² ; 0 : au solveur de la déduire
///     52       4  effective_mass  f32, kg ; 0 : inconnue
///     56       2  source_id       u16, rang au registre des sources, 65 535 sans
///     58       1  origin          ImpactOrigin
///     59       1  flags           impact_flags
///     60       4  author          u32, identifiant d'entité ; 0 : personne
/// ```
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ExternalImpact {
    /// L'assembly visée.
    pub assembly: Handle,
    /// Le point d'impact, en mètres, dans le monde.
    pub point: [f64; 3],
    /// La normale, unitaire, dans le monde.
    pub normal: [f32; 3],
    /// Énergie, en joules.
    pub energy: f32,
    /// Aire de contact, en mètres carrés ; `0` laisse le solveur la déduire (13.3bis).
    pub contact_area: f32,
    /// Masse effective, en kilogrammes ; `0` si elle est inconnue.
    pub effective_mass: f32,
    /// Rang au registre des sources de dégâts, ou [`NO_INDEX`].
    pub source_id: u16,
    /// Origine brute, voir [`ImpactOrigin::from_u8`].
    pub origin: u8,
    /// Nature, voir [`impact_flags`].
    pub flags: u8,
    /// Auteur, identifiant d'entité, ou [`NO_AUTHOR`].
    pub author: u32,
}

impl ExternalImpact {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 64;

    /// Écrit l'impact à la fin de `out`, dans sa disposition figée.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.assembly.index.to_le_bytes());
        out.extend_from_slice(&self.assembly.generation.to_le_bytes());
        for value in self.point {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in self.normal {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in [self.energy, self.contact_area, self.effective_mass] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.source_id.to_le_bytes());
        out.extend_from_slice(&[self.origin, self.flags]);
        out.extend_from_slice(&self.author.to_le_bytes());
    }

    /// Lit un impact au début de `bytes` ; `None` s'il en manque.
    ///
    /// Rien n'est jugé ici : les valeurs viennent de Java et se valident là où elles se consomment (R-491).
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes: &[u8; Self::BYTES] = bytes.get(..Self::BYTES)?.try_into().ok()?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_bits(u32_at(at));
        let f64_at = |at: usize| f64::from_le_bytes(bytes[at..at + 8].try_into().expect("borne"));
        Some(Self {
            assembly: Handle::new(u32_at(0), u32_at(4)),
            point: [f64_at(8), f64_at(16), f64_at(24)],
            normal: [f32_at(32), f32_at(36), f32_at(40)],
            energy: f32_at(44),
            contact_area: f32_at(48),
            effective_mass: f32_at(52),
            source_id: u16::from_le_bytes([bytes[56], bytes[57]]),
            origin: bytes[58],
            flags: bytes[59],
            author: u32_at(60),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use core::mem::{align_of, offset_of, size_of};

    #[test]
    fn t1320_la_disposition_d_un_impact_est_figee() {
        assert_eq!(size_of::<ImpactDesc>(), 112);
        assert_eq!(align_of::<ImpactDesc>(), 4);
        assert_eq!(offset_of!(ImpactDesc, assembly), 0);
        assert_eq!(offset_of!(ImpactDesc, other), 8);
        assert_eq!(offset_of!(ImpactDesc, part), 16);
        assert_eq!(offset_of!(ImpactDesc, zone), 18);
        assert_eq!(offset_of!(ImpactDesc, region), 20);
        assert_eq!(offset_of!(ImpactDesc, point_local), 24);
        assert_eq!(offset_of!(ImpactDesc, normal_local), 36);
        assert_eq!(offset_of!(ImpactDesc, tangent_local), 48);
        assert_eq!(offset_of!(ImpactDesc, energy), 60);
        assert_eq!(offset_of!(ImpactDesc, normal_energy), 64);
        assert_eq!(offset_of!(ImpactDesc, shear_energy), 68);
        assert_eq!(offset_of!(ImpactDesc, deform_energy), 72);
        assert_eq!(offset_of!(ImpactDesc, stress), 76);
        assert_eq!(offset_of!(ImpactDesc, indenter_radius), 80);
        assert_eq!(offset_of!(ImpactDesc, effective_mass), 84);
        assert_eq!(offset_of!(ImpactDesc, contact_area), 88);
        assert_eq!(offset_of!(ImpactDesc, rel_speed), 92);
        assert_eq!(offset_of!(ImpactDesc, material_self), 96);
        assert_eq!(offset_of!(ImpactDesc, material_other), 98);
        assert_eq!(offset_of!(ImpactDesc, source), 100);
        assert_eq!(offset_of!(ImpactDesc, flags), 101);
        assert_eq!(offset_of!(ImpactDesc, seq), 104);
        assert_eq!(offset_of!(ImpactDesc, author), 108);
    }

    #[test]
    fn t1320_la_disposition_d_un_impact_externe_est_figee() {
        assert_eq!(size_of::<ExternalImpact>(), ExternalImpact::BYTES);
        assert_eq!(align_of::<ExternalImpact>(), 8);
        assert_eq!(offset_of!(ExternalImpact, point), 8);
        assert_eq!(offset_of!(ExternalImpact, normal), 32);
        assert_eq!(offset_of!(ExternalImpact, energy), 44);
        assert_eq!(offset_of!(ExternalImpact, contact_area), 48);
        assert_eq!(offset_of!(ExternalImpact, effective_mass), 52);
        assert_eq!(offset_of!(ExternalImpact, source_id), 56);
        assert_eq!(offset_of!(ExternalImpact, origin), 58);
        assert_eq!(offset_of!(ExternalImpact, flags), 59);
        assert_eq!(offset_of!(ExternalImpact, author), 60);
    }

    #[test]
    fn t1321_un_impact_externe_fait_l_aller_retour_au_bit_pres() {
        let impact = ExternalImpact {
            assembly: Handle::new(7, 3),
            point: [30_000_000.125, -63.5, 0.1],
            normal: [0.0, -1.0, f32::from_bits(0x3EAA_AAAB)],
            energy: 72_000.5,
            contact_area: 0.012,
            effective_mass: 1_500.0,
            source_id: 0x1234,
            origin: ImpactOrigin::Projectile as u8,
            flags: impact_flags::SHARP | impact_flags::THERMAL,
            author: 0x0A0B_0C0D,
        };
        let mut bytes = Vec::new();
        impact.write_le(&mut bytes);
        assert_eq!(bytes.len(), ExternalImpact::BYTES);
        // Les octets sont ceux de la disposition, pas seulement ceux que le lecteur attend.
        assert_eq!(&bytes[..8], &[7, 0, 0, 0, 3, 0, 0, 0]);
        assert_eq!(&bytes[8..16], &30_000_000.125f64.to_le_bytes());
        assert_eq!(&bytes[44..48], &72_000.5f32.to_le_bytes());
        assert_eq!(&bytes[56..60], &[0x34, 0x12, 2, 0b101]);
        assert_eq!(&bytes[60..64], &[0x0D, 0x0C, 0x0B, 0x0A]);

        let read = ExternalImpact::read_le(&bytes).expect("complet");
        assert_eq!(read, impact);
        let mut again = Vec::new();
        read.write_le(&mut again);
        assert_eq!(again, bytes);

        for length in 0..ExternalImpact::BYTES {
            assert!(ExternalImpact::read_le(&bytes[..length]).is_none());
        }
    }

    #[test]
    fn t1320_une_origine_inconnue_n_est_pas_devinee() {
        for (index, origin) in ImpactOrigin::ALL.iter().enumerate() {
            assert_eq!(ImpactOrigin::from_u8(index as u8), Some(*origin));
        }
        assert_eq!(ImpactOrigin::from_u8(7), None);
        assert_eq!(ImpactOrigin::from_u8(u8::MAX), None);
    }
}
