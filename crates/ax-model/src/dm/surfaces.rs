//! La section des surfaces mobiles de `DEFN` (C-34, CAP-78, ADR-216 D5, tranche 3).
//!
//! Java a tranché le JSON (`moving_surfaces`, schéma de definition 18) : le nom, la commande et sa source restent à
//! Java ; le natif reçoit le node, la vitesse pour une commande de 1 et l'angle des faces admises, nodes en rangs de
//! références, et en vérifie la forme.
//!
//! # Disposition
//!
//! Little-endian, sans remplissage, à la fin du `DEFN` quand le drapeau `MOVING_SURFACES` est posé :
//!
//! ```text
//! en-tête    4 o : surfaces u16 (1 à 16) ; 2 octets à zéro
//! surface   24 o : node (référence u32) ; vitesse f32×3, en blocs par seconde au repère du node ; angle maximal f32,
//!                  en radians, dans ]0 ; π/2] ; drapeaux u32 : bit 0 = `ground_free`, les autres à zéro
//! ```

use super::definition::DefnError;

/// Surfaces mobiles d'une definition, au plus (ADR-216 D5).
pub const MAX_MOVING_SURFACES: usize = 16;

/// La plus grande vitesse d'une surface pour une commande de 1, en blocs par seconde (ADR-216, précision de la
/// tranche 3) : bien au-delà de tout convoyeur ou escalator, de quoi servir au contact d'une chenille rapide
/// (chantier 10), et en deçà de ce qu'un sous-pas de 1/60 s laisse au solveur (2/3 de bloc).
pub const MAX_SURFACE_SPEED: f32 = 40.0;

/// Une surface mobile : le node dont elle entraîne les colliders, sa vitesse et ses faces.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MovingSurfaceDesc {
    /// Rang de la référence `NODE` du node.
    pub node: u32,
    /// La vitesse de la surface pour une commande de 1, en blocs par seconde, au repère du node.
    pub velocity: [f32; 3],
    /// Les faces dont la normale est à moins de cet angle du +Y du node entraînent, en radians.
    pub max_angle: f32,
    /// Les colliders de la surface ne tiennent pas le véhicule au sol (ADR-217 D5) : leurs points de contact avec le
    /// monde, dont la normale est près du bas du corps, sont retirés — le sol est tenu par les échantillons de la
    /// chenille. Drapeau 1 de la section.
    pub ground_free: bool,
}

/// Le bit des drapeaux d'une surface qui dit `ground_free`.
pub const FLAG_GROUND_FREE: u32 = 1;

/// Les surfaces mobiles d'une definition.
#[derive(Debug, Clone, PartialEq)]
pub struct MovingSurfacesDesc {
    /// Les surfaces, de 1 à [`MAX_MOVING_SURFACES`], dans l'ordre de la definition.
    pub surfaces: Vec<MovingSurfaceDesc>,
}

impl MovingSurfacesDesc {
    /// Taille de l'en-tête, en octets.
    pub const HEADER_BYTES: usize = 4;
    /// Taille d'une surface, en octets.
    pub const SURFACE_BYTES: usize = 24;

    /// Écrit la section à la fin de `out`.
    ///
    /// # Panics
    ///
    /// Si la liste dépasse ce que son champ peut dire.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        let count = u16::try_from(self.surfaces.len()).expect("au plus 65 535 surfaces");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0; 2]);
        for surface in &self.surfaces {
            out.extend_from_slice(&surface.node.to_le_bytes());
            for value in surface.velocity {
                out.extend_from_slice(&value.to_le_bytes());
            }
            out.extend_from_slice(&surface.max_angle.to_le_bytes());
            let flags = if surface.ground_free {
                FLAG_GROUND_FREE
            } else {
                0
            };
            out.extend_from_slice(&flags.to_le_bytes());
        }
    }

    /// Lit la section au début de `bytes` ; rend la section et sa taille. `is_node` dit si un rang est une référence
    /// `NODE`.
    ///
    /// # Errors
    ///
    /// [`DefnError`] au premier écart : nombre de surfaces hors de 1 à 16, octet réservé non nul, référence qui n'est pas
    /// un node, vitesse non finie ou de norme au-delà de [`MAX_SURFACE_SPEED`], angle hors de ]0 ; π/2], drapeau
    /// inconnu.
    pub fn read_le(
        bytes: &[u8],
        is_node: impl Fn(u32) -> bool,
    ) -> Result<(Self, usize), DefnError> {
        let mut at = 0usize;
        let mut take = |len: usize| -> Result<&[u8], DefnError> {
            let end = at.checked_add(len).ok_or(DefnError::Truncated)?;
            let slice = bytes.get(at..end).ok_or(DefnError::Truncated)?;
            at = end;
            Ok(slice)
        };
        let header = take(Self::HEADER_BYTES)?;
        let count = usize::from(u16::from_le_bytes([header[0], header[1]]));
        if header[2..4] != [0, 0] {
            return Err(DefnError::Field("moving_surfaces.reserved"));
        }
        if count == 0 || count > MAX_MOVING_SURFACES {
            return Err(DefnError::Field("moving_surfaces"));
        }
        let mut surfaces = Vec::with_capacity(count);
        for _ in 0..count {
            let entry = take(Self::SURFACE_BYTES)?;
            let f32_at =
                |at: usize| f32::from_le_bytes(entry[at..at + 4].try_into().expect("borne"));
            let node = u32::from_le_bytes(entry[..4].try_into().expect("borne"));
            if !is_node(node) {
                return Err(DefnError::Field("moving_surfaces.node"));
            }
            let velocity = [f32_at(4), f32_at(8), f32_at(12)];
            let speed = velocity
                .iter()
                .map(|value| value * value)
                .sum::<f32>()
                .sqrt();
            if !(velocity.iter().all(|value| value.is_finite()) && speed <= MAX_SURFACE_SPEED) {
                return Err(DefnError::Field("moving_surfaces.velocity"));
            }
            let max_angle = f32_at(16);
            if !(max_angle > 0.0 && max_angle <= core::f32::consts::FRAC_PI_2) {
                return Err(DefnError::Field("moving_surfaces.max_angle"));
            }
            let flags = u32::from_le_bytes(entry[20..24].try_into().expect("borne"));
            if flags & !FLAG_GROUND_FREE != 0 {
                return Err(DefnError::Field("moving_surfaces.flags"));
            }
            surfaces.push(MovingSurfaceDesc {
                node,
                velocity,
                max_angle,
                ground_free: flags & FLAG_GROUND_FREE != 0,
            });
        }
        Ok((Self { surfaces }, at))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tapis() -> MovingSurfacesDesc {
        MovingSurfacesDesc {
            surfaces: vec![
                MovingSurfaceDesc {
                    node: 0,
                    velocity: [0.0, 0.0, -2.0],
                    max_angle: 0.79,
                    ground_free: false,
                },
                MovingSurfaceDesc {
                    node: 1,
                    velocity: [1.5, 0.0, 0.0],
                    max_angle: core::f32::consts::FRAC_PI_2,
                    ground_free: true,
                },
            ],
        }
    }

    #[test]
    fn t968_la_section_se_relit_a_l_identique_et_a_sa_taille() {
        let declared = tapis();
        let mut out = Vec::new();
        declared.write_le(&mut out);
        assert_eq!(
            out.len(),
            MovingSurfacesDesc::HEADER_BYTES + 2 * MovingSurfacesDesc::SURFACE_BYTES
        );
        let (relu, taille) = MovingSurfacesDesc::read_le(&out, |_| true).unwrap();
        assert_eq!(relu, declared);
        assert_eq!(taille, out.len());
    }

    #[test]
    fn t968_les_refus_nomment_leur_champ() {
        let refus = |change: &dyn Fn(&mut MovingSurfacesDesc)| {
            let mut declared = tapis();
            change(&mut declared);
            let mut out = Vec::new();
            declared.write_le(&mut out);
            MovingSurfacesDesc::read_le(&out, |rank| rank < 2).unwrap_err()
        };
        assert_eq!(
            refus(&|d| d.surfaces.clear()),
            DefnError::Field("moving_surfaces")
        );
        assert_eq!(
            refus(&|d| d.surfaces = vec![d.surfaces[0]; MAX_MOVING_SURFACES + 1]),
            DefnError::Field("moving_surfaces")
        );
        assert_eq!(
            refus(&|d| d.surfaces[0].node = 7),
            DefnError::Field("moving_surfaces.node")
        );
        assert_eq!(
            refus(&|d| d.surfaces[0].velocity[1] = f32::NAN),
            DefnError::Field("moving_surfaces.velocity")
        );
        assert_eq!(
            refus(&|d| d.surfaces[0].velocity = [0.0, 0.0, MAX_SURFACE_SPEED + 0.01]),
            DefnError::Field("moving_surfaces.velocity")
        );
        assert_eq!(
            refus(&|d| d.surfaces[0].max_angle = 0.0),
            DefnError::Field("moving_surfaces.max_angle")
        );
        assert_eq!(
            refus(&|d| d.surfaces[0].max_angle = core::f32::consts::FRAC_PI_2 + 1.0e-3),
            DefnError::Field("moving_surfaces.max_angle")
        );
        // La vitesse à la borne est admise.
        let mut borne = tapis();
        borne.surfaces[0].velocity = [0.0, 0.0, MAX_SURFACE_SPEED];
        let mut out = Vec::new();
        borne.write_le(&mut out);
        assert!(MovingSurfacesDesc::read_le(&out, |_| true).is_ok());
        // Un octet réservé non nul.
        let mut out = Vec::new();
        tapis().write_le(&mut out);
        out[2] = 1;
        assert_eq!(
            MovingSurfacesDesc::read_le(&out, |_| true).unwrap_err(),
            DefnError::Field("moving_surfaces.reserved")
        );
        // Un drapeau inconnu : le bit 1 de la seconde surface (octets 4 + 24 + 20).
        let mut out = Vec::new();
        tapis().write_le(&mut out);
        out[4 + 24 + 20] |= 2;
        assert_eq!(
            MovingSurfacesDesc::read_le(&out, |_| true).unwrap_err(),
            DefnError::Field("moving_surfaces.flags")
        );
        // Tronquée.
        let mut out = Vec::new();
        tapis().write_le(&mut out);
        out[2] = 0;
        assert_eq!(
            MovingSurfacesDesc::read_le(&out[..10], |_| true).unwrap_err(),
            DefnError::Truncated
        );
    }
}
