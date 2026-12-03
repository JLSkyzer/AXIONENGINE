//! DM-18 : le profil de qualité que C-77 remet au natif par `axion_set_quality` (IF-01, ADR-192 D6).

/// Le plus haut niveau de la table 24.2 (Q-4, `QualityLevel::Ultra`).
pub const QUALITY_LEVEL_MAX: u8 = 4;

/// Les instances en palettes GPU de chaque niveau de skinning, de Q-1 à Q-4 (table 24.2). Q-0 skinne au
/// CPU : voir [`QualityProfile::skinned_cap`].
const SKINNED_INSTANCES: [u32; 4] = [16, 32, 64, 128];

/// Le niveau de chaque sous-système (DM-18), un octet chacun, de Q-0 à Q-4.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct QualityProfile {
    /// Déformation (M6).
    pub deformation: u8,
    /// Particules (M8).
    pub particles: u8,
    /// Ombres (M9).
    pub shadows: u8,
    /// Décalques (M9).
    pub decals: u8,
    /// Occlusion culling (M9).
    pub occlusion: u8,
    /// Éclairage : celui du backend.
    pub lighting: u8,
    /// Skinning.
    pub skinning: u8,
    /// Refit des colliders (M6).
    pub collider_refit: u8,
    /// Réflexions (M9).
    pub reflections: u8,
    /// Parallax mapping (M9).
    pub parallax: u8,
    /// Réservé : nul.
    pub pad: [u8; 6],
}

impl QualityProfile {
    /// Octets de la structure, telle qu'elle traverse la frontière.
    pub const BYTES: usize = 16;

    /// Le profil lu des octets de DM-18, ou `None` : un niveau au-delà de Q-4, ou un octet réservé non
    /// nul.
    #[must_use]
    pub fn from_bytes(bytes: [u8; Self::BYTES]) -> Option<Self> {
        let [deformation, particles, shadows, decals, occlusion, lighting, skinning, collider_refit, reflections, parallax, pad @ ..] =
            bytes;
        let levels = &bytes[..Self::BYTES - pad.len()];
        if levels.iter().any(|&level| level > QUALITY_LEVEL_MAX) || pad != [0; 6] {
            return None;
        }
        Some(Self {
            deformation,
            particles,
            shadows,
            decals,
            occlusion,
            lighting,
            skinning,
            collider_refit,
            reflections,
            parallax,
            pad,
        })
    }

    /// Les retenus skinnés qu'une frame dote d'une palette d'os, sous `ceiling`
    /// (`render.max_skinned_instances`) : le nombre de la table 24.2 au plus ; au skinning CPU (Q-0), le
    /// seul plafond — le backend borne alors les sommets.
    #[must_use]
    pub fn skinned_cap(&self, ceiling: u32) -> u32 {
        match usize::from(self.skinning).checked_sub(1) {
            None => ceiling,
            Some(rank) => SKINNED_INSTANCES[rank.min(SKINNED_INSTANCES.len() - 1)].min(ceiling),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::mem::{align_of, offset_of, size_of};

    #[test]
    fn la_disposition_de_dm_18_est_figee() {
        assert_eq!(size_of::<QualityProfile>(), QualityProfile::BYTES);
        assert_eq!(align_of::<QualityProfile>(), 1);
        assert_eq!(offset_of!(QualityProfile, lighting), 5);
        assert_eq!(offset_of!(QualityProfile, skinning), 6);
        assert_eq!(offset_of!(QualityProfile, parallax), 9);
        assert_eq!(offset_of!(QualityProfile, pad), 10);
    }

    #[test]
    fn un_niveau_hors_de_la_table_ou_un_octet_reserve_se_refuse() {
        let mut bytes = [0u8; QualityProfile::BYTES];
        bytes[6] = 4;
        assert_eq!(
            QualityProfile::from_bytes(bytes).map(|p| p.skinning),
            Some(4)
        );
        bytes[6] = 5;
        assert_eq!(QualityProfile::from_bytes(bytes), None);
        bytes[6] = 0;
        bytes[15] = 1;
        assert_eq!(QualityProfile::from_bytes(bytes), None);
    }

    #[test]
    fn le_plafond_du_skinning_suit_la_table_24_2() {
        let at = |skinning| QualityProfile {
            skinning,
            ..QualityProfile::default()
        };
        assert_eq!(
            [0, 1, 2, 3, 4].map(|l| at(l).skinned_cap(200)),
            [200, 16, 32, 64, 128]
        );
        assert_eq!(
            [0, 1, 2, 3, 4].map(|l| at(l).skinned_cap(20)),
            [20, 16, 20, 20, 20]
        );
    }
}
