//! L'impact arrondi, seule entrée du noyau de déformation (R-292, R-1675, ADR-232).
//!
//! Le serveur résout un impact en `f32`, puis l'envoie sur quelques octets. S'il appliquait la valeur brute, le client,
//! qui n'a que la valeur arrondie, ferait les mêmes opérations sur d'autres nombres : deux champs, un choc sur deux.
//! La règle est donc de n'appliquer que ce qui s'envoie, et les types la tiennent :
//!
//! ```text
//! ImpactDesc --from_desc--> QuantizedImpact --kernel--> KernelImpact --> le noyau (C-42)
//!                               |   ^
//!                               v   |      ax_net::impact
//!                              réseau
//! ```
//!
//! [`KernelImpact`] ne se construit pas hors de ce crate : il n'existe pas de chemin d'un impact brut au noyau.
//!
//! # Les codes
//!
//! | Grandeur | Code | Pas ou erreur |
//! |---|---|---|
//! | point | entier, 1/1024 m, espace de part | exact à relire, 0,5 mm au plus |
//! | directions | octaèdre, 2 x `i16` | sous 0,01 degré |
//! | part tangentielle | `u8`, 1/255 | 0,2 % |
//! | `E_def`, `sigma`, `R_eff`, aire | les 24 bits hauts d'un `f32` | 0,002 % |
//!
//! Le demi-flottant du cahier des charges s'arrêtait à 65 504 : 1 000 kg à 12 m/s portent 72 000 J.

use crate::kernel::inv_sqrt;
use ax_model::dm::impact::{impact_flags, ImpactDesc, NO_INDEX};

/// Pas du point, en fractions de mètre : une puissance de deux, donc relu sans arrondi.
pub const POINT_STEPS_PER_METRE: f32 = 1024.0;

/// Plus grand code de point : 1 024 m moins un pas, le double de la plus grande boîte admise (C-22).
pub const POINT_MAX: i32 = (1 << 20) - 1;

/// Plus grand code d'une composante de direction ; `i16::MIN` n'a pas d'opposé et se refuse.
pub const DIRECTION_MAX: i16 = i16::MAX;

/// Plus grande énergie de déformation, en joules : la borne haute de `damage.max_impact_energy` (R-673).
pub const MAX_DEFORM_ENERGY: f32 = 1.0e9;

/// Plus petit rayon d'indenteur, en mètres (2⁻²⁰) : le noyau divise par lui.
pub const MIN_INDENTER_RADIUS: f32 = 1.0 / 1_048_576.0;

/// Plus grand rayon d'indenteur, en mètres.
pub const MAX_INDENTER_RADIUS: f32 = 1024.0;

/// Plus petite aire de contact, en mètres carrés : le carré du plus petit rayon.
pub const MIN_CONTACT_AREA: f32 = MIN_INDENTER_RADIUS * MIN_INDENTER_RADIUS;

/// Plus grande aire de contact, en mètres carrés : le carré du plus grand rayon.
pub const MAX_CONTACT_AREA: f32 = MAX_INDENTER_RADIUS * MAX_INDENTER_RADIUS;

/// Plus grand code d'un flottant compact : le dernier avant l'infini.
const COMPACT_MAX: u32 = 0x7F_7FFF;

/// Ce qui empêche un impact d'entrer dans le noyau (`E-8020`, R-1157, R-1693).
///
/// Aucun de ces cas ne se corrige ici : ramener en silence une énergie à sa borne cacherait une perte. C'est à C-41 de
/// borner, et de compter ce qu'il borne.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ImpactError {
    /// Le rang est nul : ils commencent à 1.
    Sequence,
    /// L'impact ne vise aucune région.
    Region,
    /// Un drapeau inconnu.
    Flags,
    /// Un point non fini ou hors de la plage.
    Point,
    /// Une normale nulle ou non finie.
    Normal,
    /// Une direction tangentielle nulle ou non finie, alors qu'une énergie tangentielle existe, ou l'inverse.
    Tangent,
    /// Une énergie négative, non finie ou au-delà de la borne.
    Energy,
    /// Une contrainte négative ou non finie.
    Stress,
    /// Un rayon d'indenteur hors bornes.
    IndenterRadius,
    /// Une aire de contact hors bornes.
    ContactArea,
}

impl core::fmt::Display for ImpactError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str(match self {
            ImpactError::Sequence => "rang d'impact nul",
            ImpactError::Region => "aucune région visée",
            ImpactError::Flags => "drapeau d'impact inconnu",
            ImpactError::Point => "point non fini ou hors de la plage",
            ImpactError::Normal => "normale nulle ou non finie",
            ImpactError::Tangent => "direction tangentielle incohérente",
            ImpactError::Energy => "énergie hors bornes",
            ImpactError::Stress => "contrainte négative ou non finie",
            ImpactError::IndenterRadius => "rayon d'indenteur hors bornes",
            ImpactError::ContactArea => "aire de contact hors bornes",
        })
    }
}

impl core::error::Error for ImpactError {}

/// Les entiers d'un impact arrondi, tels que le réseau les écrit. Ils ne valent rien avant
/// [`QuantizedImpact::from_codes`], qui les juge.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ImpactCodes {
    /// Rang de l'impact dans la vie de l'assembly, à partir de 1.
    pub seq: u32,
    /// Région, rang dans la definition.
    pub region: u16,
    /// Nature, voir [`impact_flags`].
    pub flags: u8,
    /// Auteur du choc, identifiant d'entité, `0` sans. Il voyage, mais n'entre pas dans [`KernelImpact`] : le champ ne
    /// dépend pas de qui a frappé.
    pub author: u32,
    /// Point, en 1/1024 m, dans l'espace de la part.
    pub point: [i32; 3],
    /// Normale, en octaèdre.
    pub normal: [i16; 2],
    /// Part tangentielle de l'énergie, en 1/255.
    pub shear: u8,
    /// Direction tangentielle, en octaèdre ; nulle quand `shear` l'est.
    pub tangent: [i16; 2],
    /// `E_def`, flottant compact.
    pub deform_energy: u32,
    /// `sigma`, flottant compact.
    pub stress: u32,
    /// `R_eff`, flottant compact.
    pub indenter_radius: u32,
    /// Aire, flottant compact.
    pub contact_area: u32,
}

/// Un impact arrondi à la forme du réseau et jugé : ce qui s'envoie, et ce qui s'applique.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct QuantizedImpact(ImpactCodes);

/// Les entrées du noyau de déformation (14.4), relues d'un [`QuantizedImpact`] et de lui seul.
#[derive(Debug, Clone, Copy, PartialEq)]
#[non_exhaustive]
pub struct KernelImpact {
    /// Rang de l'impact.
    pub seq: u32,
    /// Région.
    pub region: u16,
    /// Nature.
    pub flags: u8,
    /// `P`, en mètres, espace de part.
    pub point: [f32; 3],
    /// `N`, unitaire.
    pub normal: [f32; 3],
    /// `T`, unitaire ; nulle quand [`shear_ratio`](Self::shear_ratio) l'est.
    pub tangent: [f32; 3],
    /// `E_shear / (E_normal + E_shear)`, dans `[0, 1]`.
    pub shear_ratio: f32,
    /// `E_def`, en joules.
    pub deform_energy: f32,
    /// `sigma`, en pascals.
    pub stress: f32,
    /// `R_eff`, en mètres, jamais nul.
    pub indenter_radius: f32,
    /// `A`, en mètres carrés, jamais nulle.
    pub contact_area: f32,
}

impl QuantizedImpact {
    /// Arrondit un impact résolu.
    ///
    /// # Erreurs
    ///
    /// [`ImpactError`] si une valeur ne peut pas entrer dans le noyau ; l'impact est alors à rejeter et à compter.
    pub fn from_desc(desc: &ImpactDesc) -> Result<Self, ImpactError> {
        let shear = quantize_shear(desc.normal_energy, desc.shear_energy)?;
        let tangent = if shear == 0 {
            [0, 0]
        } else {
            encode_direction(desc.tangent_local).ok_or(ImpactError::Tangent)?
        };
        let mut point = [0; 3];
        for (code, metres) in point.iter_mut().zip(desc.point_local) {
            *code = quantize_point(metres).ok_or(ImpactError::Point)?;
        }
        Self::from_codes(ImpactCodes {
            seq: desc.seq,
            region: desc.region,
            flags: desc.flags,
            author: desc.author,
            point,
            normal: encode_direction(desc.normal_local).ok_or(ImpactError::Normal)?,
            shear,
            tangent,
            deform_energy: compact(desc.deform_energy).ok_or(ImpactError::Energy)?,
            stress: compact(desc.stress).ok_or(ImpactError::Stress)?,
            indenter_radius: compact(desc.indenter_radius).ok_or(ImpactError::IndenterRadius)?,
            contact_area: compact(desc.contact_area).ok_or(ImpactError::ContactArea)?,
        })
    }

    /// Juge des entiers reçus (R-1693).
    ///
    /// # Erreurs
    ///
    /// [`ImpactError`] si l'un d'eux sort de ce que [`from_desc`](Self::from_desc) sait produire.
    pub fn from_codes(codes: ImpactCodes) -> Result<Self, ImpactError> {
        if codes.seq == 0 {
            return Err(ImpactError::Sequence);
        }
        if codes.region == NO_INDEX {
            return Err(ImpactError::Region);
        }
        if codes.flags & !impact_flags::ALL != 0 {
            return Err(ImpactError::Flags);
        }
        if codes
            .point
            .iter()
            .any(|code| !(-POINT_MAX..=POINT_MAX).contains(code))
        {
            return Err(ImpactError::Point);
        }
        if codes.normal.contains(&i16::MIN) {
            return Err(ImpactError::Normal);
        }
        if codes.tangent.contains(&i16::MIN) || (codes.shear == 0 && codes.tangent != [0, 0]) {
            return Err(ImpactError::Tangent);
        }
        within(codes.deform_energy, 0.0, MAX_DEFORM_ENERGY).ok_or(ImpactError::Energy)?;
        within(codes.stress, 0.0, f32::MAX).ok_or(ImpactError::Stress)?;
        within(
            codes.indenter_radius,
            MIN_INDENTER_RADIUS,
            MAX_INDENTER_RADIUS,
        )
        .ok_or(ImpactError::IndenterRadius)?;
        within(codes.contact_area, MIN_CONTACT_AREA, MAX_CONTACT_AREA)
            .ok_or(ImpactError::ContactArea)?;
        Ok(Self(codes))
    }

    /// Les entiers à écrire.
    #[must_use]
    pub const fn codes(&self) -> &ImpactCodes {
        &self.0
    }

    /// Le même choc, vu du repère d'une autre région : le point passe par `point`, les directions par `direction`, une rotation.
    /// Tout le reste garde ses entiers. Le résultat s'arrondit et se juge comme un impact neuf : il s'envoie et se rejoue de même.
    ///
    /// # Erreurs
    ///
    /// [`ImpactError`] si le point ou une direction sort de la plage.
    pub fn seen_from(
        &self,
        region: u16,
        point: impl Fn([f32; 3]) -> [f32; 3],
        direction: impl Fn([f32; 3]) -> [f32; 3],
    ) -> Result<Self, ImpactError> {
        let kernel = self.kernel();
        let mut codes = ImpactCodes { region, ..self.0 };
        for (code, metres) in codes.point.iter_mut().zip(point(kernel.point)) {
            *code = quantize_point(metres).ok_or(ImpactError::Point)?;
        }
        codes.normal = encode_direction(direction(kernel.normal)).ok_or(ImpactError::Normal)?;
        if codes.shear != 0 {
            codes.tangent =
                encode_direction(direction(kernel.tangent)).ok_or(ImpactError::Tangent)?;
        }
        Self::from_codes(codes)
    }

    /// Les entrées du noyau : les mêmes bits des deux côtés du réseau.
    #[must_use]
    pub fn kernel(&self) -> KernelImpact {
        let codes = &self.0;
        KernelImpact {
            seq: codes.seq,
            region: codes.region,
            flags: codes.flags,
            point: codes.point.map(|code| code as f32 / POINT_STEPS_PER_METRE),
            normal: decode_direction(codes.normal),
            tangent: if codes.shear == 0 {
                [0.0; 3]
            } else {
                decode_direction(codes.tangent)
            },
            shear_ratio: f32::from(codes.shear) / 255.0,
            deform_energy: expand(codes.deform_energy),
            stress: expand(codes.stress),
            indenter_radius: expand(codes.indenter_radius),
            contact_area: expand(codes.contact_area),
        }
    }
}

/// Valeur absolue, sans `f32::abs`, que le noyau s'interdit (voir [`crate::kernel`]).
fn magnitude(x: f32) -> f32 {
    if x < 0.0 {
        -x
    } else {
        x
    }
}

/// `1` ou `-1`, zéro compté positif, celui de signe négatif compris.
fn sign(x: f32) -> f32 {
    if x < 0.0 {
        -1.0
    } else {
        1.0
    }
}

/// Arrondi demi-loin-de-zéro, comme [`crate::quantize_i8`]. `x` tient dans un `i32`.
fn round(x: f32) -> i32 {
    let truncated = x as i32;
    let fraction = x - truncated as f32;
    if fraction >= 0.5 {
        truncated + 1
    } else if fraction <= -0.5 {
        truncated - 1
    } else {
        truncated
    }
}

fn quantize_point(metres: f32) -> Option<i32> {
    let scaled = metres * POINT_STEPS_PER_METRE;
    // Écrit pour qu'un NaN échoue : toute comparaison avec lui est fausse.
    if magnitude(scaled) <= POINT_MAX as f32 {
        Some(round(scaled))
    } else {
        None
    }
}

fn quantize_shear(normal_energy: f32, shear_energy: f32) -> Result<u8, ImpactError> {
    let total = normal_energy + shear_energy;
    if !(normal_energy >= 0.0 && shear_energy >= 0.0 && total <= f32::MAX) {
        return Err(ImpactError::Energy);
    }
    if total == 0.0 {
        return Ok(0);
    }
    Ok(round(shear_energy / total * 255.0) as u8)
}

/// Les 24 bits hauts d'un `f32` positif, arrondis au plus proche sur les entiers : signe nul, 8 bits d'exposant, 15 de
/// mantisse. Croissant, et relu sans arrondi.
fn compact(value: f32) -> Option<u32> {
    if value == 0.0 {
        return Some(0);
    }
    if !(value > 0.0 && value <= f32::MAX) {
        return None;
    }
    Some(((value.to_bits() + 0x80) >> 8).min(COMPACT_MAX))
}

/// Relit un flottant compact ; le code est au plus [`COMPACT_MAX`].
fn expand(code: u32) -> f32 {
    f32::from_bits(code << 8)
}

fn within(code: u32, low: f32, high: f32) -> Option<()> {
    (code <= COMPACT_MAX && (low..=high).contains(&expand(code))).then_some(())
}

/// Projette une direction sur l'octaèdre, puis arrondit. `None` si elle est nulle ou non finie.
fn encode_direction(v: [f32; 3]) -> Option<[i16; 2]> {
    let sum = magnitude(v[0]) + magnitude(v[1]) + magnitude(v[2]);
    if !(f32::MIN_POSITIVE..=f32::MAX).contains(&sum) {
        return None;
    }
    let (x, y) = (v[0] / sum, v[1] / sum);
    let (x, y) = if v[2] < 0.0 {
        (
            (1.0 - magnitude(y)) * sign(x),
            (1.0 - magnitude(x)) * sign(y),
        )
    } else {
        (x, y)
    };
    let limit = i32::from(DIRECTION_MAX);
    let code = |c: f32| round(c * f32::from(DIRECTION_MAX)).clamp(-limit, limit) as i16;
    Some([code(x), code(y)])
}

/// Relit une direction unitaire. Une division par composante, trois sommes dans l'ordre x, y, z, une racine inverse : la
/// suite est figée, les deux extrémités la jouent.
fn decode_direction(code: [i16; 2]) -> [f32; 3] {
    let limit = f32::from(DIRECTION_MAX);
    let x = f32::from(code[0]) / limit;
    let y = f32::from(code[1]) / limit;
    let z = 1.0 - magnitude(x) - magnitude(y);
    let (x, y) = if z < 0.0 {
        (
            (1.0 - magnitude(y)) * sign(x),
            (1.0 - magnitude(x)) * sign(y),
        )
    } else {
        (x, y)
    };
    // Jamais nul : sur l'octaèdre, la somme des magnitudes vaut 1, donc celle des carrés au moins un tiers.
    let scale = inv_sqrt(x * x + y * y + z * z);
    [x * scale, y * scale, z * scale]
}
