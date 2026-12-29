//! DM-11 — le dommage d'une definition, et ce que C-35 en rend (ADR-236).
//!
//! Trois choses traversent la frontière :
//!
//! - [`DamageDesc`] : la section de dommage du `DEFN` 15 (ses zones, la santé et les seuils de chaque part) ;
//! - [`PartDamageReport`] et son en-tête : la section de dommage de `SIM_OUT` 26, une entrée par part dont la santé a changé ;
//! - [`SetPartHealth`] et [`QueueExplosion`] : les payloads des opcodes 145 et 146.

use super::handle::Handle;
use super::scene::{NONE_U16, NONE_U32};

/// Les étapes d'une part, dans l'ordre de gravité (DM-11, 13.3 étape 7).
pub mod part_stage {
    /// Intacte.
    pub const INTACT: u8 = 0;
    /// Éraflée.
    pub const SCRATCHED: u8 = 1;
    /// Endommagée.
    pub const DAMAGED: u8 = 2;
    /// Gravement endommagée.
    pub const HEAVY: u8 = 3;
    /// Détruite : la santé est nulle.
    pub const DESTROYED: u8 = 4;
    /// Détachée (C-44, M7) ; aucune règle de M6 n'y mène.
    pub const DETACHED: u8 = 5;
    /// La dernière étape connue.
    pub const LAST: u8 = DETACHED;

    /// Les noms que la definition donne aux étapes, dans l'ordre de leur valeur.
    pub const NAMES: [&str; 6] = [
        "INTACT",
        "SCRATCHED",
        "DAMAGED",
        "HEAVY",
        "DESTROYED",
        "DETACHED",
    ];
}

/// Les zones qu'une definition déclare au plus : au-delà, le rang ne tiendrait plus dans un `u16` avec sa valeur « aucune ».
pub const MAX_ZONES: usize = 1024;

/// Niveaux de parents qu'un multiplicateur de zone suit au plus.
pub const MAX_ZONE_DEPTH: usize = 8;

/// Une zone de dommage : un multiplicateur qui s'applique aux colliders qu'elle couvre (DM-11).
///
/// ```text
/// offset  taille  champ
///      0       4  node               u32, rang de la référence NODE de la definition, NONE_U32 sans
///      4       2  part               u16, rang de la part dans le DEFN, NONE_U16 sans
///      6       2  parent             u16, rang de la zone parente, NONE_U16 sans
///      8       4  multiplier         f32, [0, 100]
///     12       4  deform_multiplier  f32, [0, 100]
///     16       8  region_hash        u64, empreinte du nom de la région, 0 sans
///     24       8  réservé, à zéro
/// ```
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DamageZoneDesc {
    /// Rang de la référence du node qu'elle couvre, ou [`NONE_U32`].
    pub node: u32,
    /// Rang de la part qu'elle couvre, ou [`NONE_U16`].
    pub part: u16,
    /// Rang de la zone parente, ou [`NONE_U16`].
    pub parent: u16,
    /// `multiplier` : ce que l'énergie reçue vaut dans cette zone.
    pub multiplier: f32,
    /// `deform_multiplier` : ce que la part de l'énergie qui déforme y vaut.
    pub deform_multiplier: f32,
    /// Empreinte FNV-1a 64 du nom de la région qu'elle couvre, `0` sans.
    pub region_hash: u64,
}

impl DamageZoneDesc {
    /// Taille d'une zone sur la frontière, en octets.
    pub const BYTES: usize = 32;
    /// Le plus grand multiplicateur admis.
    pub const MAX_MULTIPLIER: f32 = 100.0;

    /// Écrit la zone à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.node.to_le_bytes());
        out.extend_from_slice(&self.part.to_le_bytes());
        out.extend_from_slice(&self.parent.to_le_bytes());
        out.extend_from_slice(&self.multiplier.to_le_bytes());
        out.extend_from_slice(&self.deform_multiplier.to_le_bytes());
        out.extend_from_slice(&self.region_hash.to_le_bytes());
        out.extend_from_slice(&[0u8; 8]);
    }

    fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u16_at = |at: usize| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            node: u32::from_le_bytes(bytes[0..4].try_into().expect("borne")),
            part: u16_at(4),
            parent: u16_at(6),
            multiplier: f32_at(8),
            deform_multiplier: f32_at(12),
            region_hash: u64::from_le_bytes(bytes[16..24].try_into().expect("borne")),
        })
    }
}

/// Le dommage d'une part (DM-11) : sa santé, ce qu'elle transmet à sa parente, les seuils de ses étapes.
///
/// ```text
/// offset  taille  champ
///      0       4  max_health   f32, points de vie ; 0 : la part n'a ni santé ni étape
///      4       4  propagation  f32, [0, 1]
///      8       4  scratched    f32, ]0, 1] : fraction de santé sous laquelle elle est éraflée
///     12       4  damaged      f32
///     16       4  heavy        f32
/// ```
///
/// Les seuils décroissent : `scratched ≥ damaged ≥ heavy`. La part est détruite à santé nulle.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PartDamageDesc {
    /// Points de vie ; `0` : la part n'en a pas.
    pub max_health: f32,
    /// Fraction de l'énergie transmise à la part parente.
    pub propagation: f32,
    /// Seuil de `SCRATCHED`, en fraction de la santé.
    pub scratched: f32,
    /// Seuil de `DAMAGED`.
    pub damaged: f32,
    /// Seuil de `HEAVY`.
    pub heavy: f32,
}

impl PartDamageDesc {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 20;
    /// Seuil de `SCRATCHED` quand la definition n'en dit rien.
    pub const DEFAULT_SCRATCHED: f32 = 0.95;
    /// Seuil de `DAMAGED` quand la definition n'en dit rien.
    pub const DEFAULT_DAMAGED: f32 = 0.65;
    /// Seuil de `HEAVY` quand la definition n'en dit rien.
    pub const DEFAULT_HEAVY: f32 = 0.30;

    /// Une part sans santé : aucun dommage fonctionnel.
    pub const NONE: Self = Self {
        max_health: 0.0,
        propagation: 0.0,
        scratched: Self::DEFAULT_SCRATCHED,
        damaged: Self::DEFAULT_DAMAGED,
        heavy: Self::DEFAULT_HEAVY,
    };

    /// Écrit la part à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        for value in [
            self.max_health,
            self.propagation,
            self.scratched,
            self.damaged,
            self.heavy,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }

    fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            max_health: f32_at(0),
            propagation: f32_at(4),
            scratched: f32_at(8),
            damaged: f32_at(12),
            heavy: f32_at(16),
        })
    }

    /// Ce que la part dit est-il dans son domaine ?
    fn valid(&self) -> bool {
        let fraction = |value: f32| value.is_finite() && (0.0..=1.0).contains(&value);
        self.max_health.is_finite()
            && self.max_health >= 0.0
            && fraction(self.propagation)
            && fraction(self.scratched)
            && fraction(self.damaged)
            && fraction(self.heavy)
            && self.scratched >= self.damaged
            && self.damaged >= self.heavy
    }
}

/// Ce qui empêche de lire une section de dommage : le champ fautif.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DamageError {
    /// Les octets s'arrêtent avant la fin annoncée.
    Truncated,
    /// Un champ hors de son domaine : son nom.
    Field(&'static str),
}

/// La section de dommage du `DEFN` 15 : les zones, puis une entrée par part de la definition.
///
/// ```text
/// zones  u16, parts u16, DamageZoneDesc[zones], PartDamageDesc[parts]
/// ```
#[derive(Debug, Clone, PartialEq)]
pub struct DamageDesc {
    /// Les zones, dans l'ordre de la definition : le rang d'une zone est celui que porte `ImpactDesc.zone`.
    pub zones: Vec<DamageZoneDesc>,
    /// Une entrée par part du `DEFN`, dans son ordre.
    pub parts: Vec<PartDamageDesc>,
}

impl DamageDesc {
    /// Taille de l'en-tête de la section.
    pub const HEADER_BYTES: usize = 4;

    /// Octets que la section occupe.
    #[must_use]
    pub fn byte_len(&self) -> usize {
        Self::HEADER_BYTES
            + self.zones.len() * DamageZoneDesc::BYTES
            + self.parts.len() * PartDamageDesc::BYTES
    }

    /// Écrit la section à la fin de `out`.
    ///
    /// # Panics
    /// Au-delà de [`MAX_ZONES`] zones ou de `u16::MAX` parts.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        let zones = u16::try_from(self.zones.len()).expect("au plus 65 535 zones");
        let parts = u16::try_from(self.parts.len()).expect("au plus 65 535 parts");
        out.extend_from_slice(&zones.to_le_bytes());
        out.extend_from_slice(&parts.to_le_bytes());
        for zone in &self.zones {
            zone.write_le(out);
        }
        for part in &self.parts {
            part.write_le(out);
        }
    }

    /// Lit une section au début de `bytes` ; rend aussi sa taille.
    ///
    /// `node_ref` dit si un rang est celui d'une référence `NODE` de la definition, `part_count` combien de parts elle a : la section
    /// en porte exactement autant.
    ///
    /// # Errors
    /// [`DamageError`], au premier écart.
    pub fn read_le(
        bytes: &[u8],
        part_count: usize,
        node_ref: impl Fn(u32) -> bool,
    ) -> Result<(Self, usize), DamageError> {
        let head = bytes
            .get(..Self::HEADER_BYTES)
            .ok_or(DamageError::Truncated)?;
        let zone_count = usize::from(u16::from_le_bytes([head[0], head[1]]));
        let parts_declared = usize::from(u16::from_le_bytes([head[2], head[3]]));
        if zone_count > MAX_ZONES {
            return Err(DamageError::Field("zones"));
        }
        if parts_declared != part_count {
            return Err(DamageError::Field("parts"));
        }
        let size = Self::HEADER_BYTES
            + zone_count * DamageZoneDesc::BYTES
            + parts_declared * PartDamageDesc::BYTES;
        let body = bytes
            .get(Self::HEADER_BYTES..size)
            .ok_or(DamageError::Truncated)?;
        let (zone_bytes, part_bytes) = body.split_at(zone_count * DamageZoneDesc::BYTES);
        let mut zones = Vec::with_capacity(zone_count);
        for chunk in zone_bytes.chunks_exact(DamageZoneDesc::BYTES) {
            let zone = DamageZoneDesc::read_le(chunk).ok_or(DamageError::Truncated)?;
            let multiplier = |value: f32| {
                value.is_finite() && (0.0..=DamageZoneDesc::MAX_MULTIPLIER).contains(&value)
            };
            if !multiplier(zone.multiplier) || !multiplier(zone.deform_multiplier) {
                return Err(DamageError::Field("zones.multiplier"));
            }
            if zone.node != NONE_U32 && !node_ref(zone.node) {
                return Err(DamageError::Field("zones.node"));
            }
            if zone.part != NONE_U16 && usize::from(zone.part) >= part_count {
                return Err(DamageError::Field("zones.part"));
            }
            if zone.parent != NONE_U16 && usize::from(zone.parent) >= zone_count {
                return Err(DamageError::Field("zones.parent"));
            }
            zones.push(zone);
        }
        // Un parent qui revient sur lui-même ne finirait jamais : au plus `zone_count` pas pour atteindre une racine.
        for start in 0..zone_count {
            let mut at = start;
            let mut steps = 0;
            while zones[at].parent != NONE_U16 {
                at = usize::from(zones[at].parent);
                steps += 1;
                if steps > zone_count {
                    return Err(DamageError::Field("zones.parent"));
                }
            }
        }
        let mut parts = Vec::with_capacity(parts_declared);
        for chunk in part_bytes.chunks_exact(PartDamageDesc::BYTES) {
            let part = PartDamageDesc::read_le(chunk).ok_or(DamageError::Truncated)?;
            if !part.valid() {
                return Err(DamageError::Field("parts"));
            }
            parts.push(part);
        }
        Ok((Self { zones, parts }, size))
    }
}

/// Les compteurs de C-35 sur le tick : l'en-tête de la section de dommage, 32 octets, little-endian.
///
/// ```text
/// offset  taille  champ
///      0       4  count              u32, le nombre de rapports qui suivent
///      4       4  processed          u32, impacts répartis ce tick
///      8       4  deferred           u32, impacts qui attendent le tick suivant, budget épuisé
///     12       4  forced_merges      u32, impacts fondus parce que la file était pleine
///     16       4  propagated         u32, transmissions à une part parente
///     20       4  rounding_rejected  u32, impacts que l'arrondi du réseau a refusés (E-8020)
///     24       4  no_region          u32, impacts sans région : rien à déformer
///     28       4  réservé, à zéro
/// ```
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct DamageCounters {
    /// Impacts répartis ce tick.
    pub processed: u32,
    /// Impacts en attente du tick suivant.
    pub deferred: u32,
    /// Impacts fondus parce que la file était pleine.
    pub forced_merges: u32,
    /// Transmissions à une part parente.
    pub propagated: u32,
    /// Impacts refusés à l'arrondi du réseau.
    pub rounding_rejected: u32,
    /// Impacts sans région.
    pub no_region: u32,
}

impl DamageCounters {
    /// Ajoute ceux d'un autre monde ; l'attente, elle, se somme aussi : chaque monde garde sa file.
    pub fn add(&mut self, other: &Self) {
        self.processed = self.processed.saturating_add(other.processed);
        self.deferred = self.deferred.saturating_add(other.deferred);
        self.forced_merges = self.forced_merges.saturating_add(other.forced_merges);
        self.propagated = self.propagated.saturating_add(other.propagated);
        self.rounding_rejected = self
            .rounding_rejected
            .saturating_add(other.rounding_rejected);
        self.no_region = self.no_region.saturating_add(other.no_region);
    }
}

/// Une part dont la santé a changé ce tick : 40 octets, little-endian.
///
/// ```text
/// offset  taille  champ
///      0       8  assembly         handle
///      8       2  part             u16
///     10       1  from             u8, l'étape avant le tick
///     11       1  to               u8, l'étape après
///     12       4  health           f32, fraction de la santé, [0, 1]
///     16       4  structure_energy f32, joules cumulés que C-43 lira
///     20       4  surface_energy   f32, joules cumulés que C-47 lira
///     24       4  energy           f32, joules reçus ce tick, multiplicateurs compris
///     28       4  seq              u32, dernier impact compté
///     32       4  author           u32, auteur du dernier impact
///     36       1  source           u8, origine du dernier impact
///     37       1  flags            u8, nature du dernier impact
///     38       2  réservé, à zéro
/// ```
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PartDamageReport {
    /// L'assembly.
    pub assembly: Handle,
    /// La part.
    pub part: u16,
    /// L'étape avant le tick.
    pub from: u8,
    /// L'étape après.
    pub to: u8,
    /// Santé restante, en fraction.
    pub health: f32,
    /// Énergie de structure cumulée, en joules.
    pub structure_energy: f32,
    /// Énergie de surface cumulée, en joules.
    pub surface_energy: f32,
    /// Énergie reçue ce tick, en joules.
    pub energy: f32,
    /// Rang du dernier impact compté.
    pub seq: u32,
    /// Auteur du dernier impact.
    pub author: u32,
    /// Origine du dernier impact.
    pub source: u8,
    /// Nature du dernier impact.
    pub flags: u8,
}

impl PartDamageReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 40;
    /// Taille de l'en-tête de la section.
    pub const SECTION_HEADER_BYTES: usize = 32;

    /// Écrit le rapport à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.assembly.index.to_le_bytes());
        out.extend_from_slice(&self.assembly.generation.to_le_bytes());
        out.extend_from_slice(&self.part.to_le_bytes());
        out.extend_from_slice(&[self.from, self.to]);
        for value in [
            self.health,
            self.structure_energy,
            self.surface_energy,
            self.energy,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.seq.to_le_bytes());
        out.extend_from_slice(&self.author.to_le_bytes());
        out.extend_from_slice(&[self.source, self.flags, 0, 0]);
    }

    /// Écrit la section : ses compteurs, puis ses rapports.
    ///
    /// # Panics
    /// Au-delà de `u32::MAX` rapports.
    pub fn write_section(counters: &DamageCounters, reports: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(reports.len()).expect("au plus u32::MAX rapports");
        for value in [
            count,
            counters.processed,
            counters.deferred,
            counters.forced_merges,
            counters.propagated,
            counters.rounding_rejected,
            counters.no_region,
            0,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for report in reports {
            report.write_le(out);
        }
    }
}

/// Payload de `SET_PART_HEALTH` (ADR-236 D8) : 16 octets. Remet la santé d'une part, ou de toutes, à une fraction de son maximum ;
/// l'étape se réévalue avec l'hystérésis. Une fraction non finie ou hors de `[0, 1]`, ou des drapeaux inconnus, sont refusés.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetPartHealth {
    /// L'assembly.
    pub handle: Handle,
    /// La part, quand [`set_part_health_flags::ALL`] est baissé.
    pub part: u16,
    /// Voir [`set_part_health_flags`].
    pub flags: u16,
    /// La fraction de santé, dans `[0, 1]`.
    pub health: f32,
}

impl SetPartHealth {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Ce que porte [`SetPartHealth::flags`].
pub mod set_part_health_flags {
    /// Toutes les parts de l'assembly ; `part` est ignorée.
    pub const ALL: u16 = 1 << 0;
    /// Tous les bits connus.
    pub const KNOWN: u16 = ALL;
}

/// Payload de `QUEUE_EXPLOSION` (ADR-236 D8, D10) : 48 octets, little-endian.
///
/// ```text
/// offset  taille  champ
///      0       8  dimension  u64
///      8      24  center     f64 x 3, monde
///     32       4  energy     f32, joules au centre
///     36       4  diameter   f32, mètres : la portée où l'énergie tombe à zéro
///     40       4  author     u32, entité, 0 sans
///     44       2  source     u16, rang au registre des sources, NONE_U16 sans
///     46       2  réservé, à zéro
/// ```
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct QueueExplosion {
    /// La dimension où elle éclate.
    pub dimension: u64,
    /// Le centre, dans le monde.
    pub center: [f64; 3],
    /// L'énergie au centre, en joules.
    pub energy: f32,
    /// Le diamètre, en mètres.
    pub diameter: f32,
    /// L'auteur.
    pub author: u32,
    /// Le rang de la source.
    pub source: u16,
}

impl QueueExplosion {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 48;

    /// Lit un payload ; `None` s'il n'a pas la bonne taille.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        if bytes.len() != Self::BYTES {
            return None;
        }
        let f64_at = |at: usize| f64::from_le_bytes(bytes[at..at + 8].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            dimension: u64::from_le_bytes(bytes[0..8].try_into().expect("borne")),
            center: [f64_at(8), f64_at(16), f64_at(24)],
            energy: f32_at(32),
            diameter: f32_at(36),
            author: u32::from_le_bytes(bytes[40..44].try_into().expect("borne")),
            source: u16::from_le_bytes([bytes[44], bytes[45]]),
        })
    }

    /// Écrit le payload à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.dimension.to_le_bytes());
        for value in self.center {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.energy.to_le_bytes());
        out.extend_from_slice(&self.diameter.to_le_bytes());
        out.extend_from_slice(&self.author.to_le_bytes());
        out.extend_from_slice(&self.source.to_le_bytes());
        out.extend_from_slice(&[0, 0]);
    }
}

/// Payload de `SET_DAMAGE_GATE` (ADR-243 D3) : 16 octets. Le jugement d'un écouteur de dégâts sur une assembly pour **le tick qui
/// vient** : l'énergie de chaque impact que C-35 répartit sur elle à ce tick est multipliée par `factor`, qui se rend à 1
/// ensuite. Un facteur non fini, négatif ou supérieur à 1 est refusé : un écouteur refuse ou réduit, il n'aggrave pas.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetDamageGate {
    /// L'assembly.
    pub handle: Handle,
    /// Le facteur, dans `[0, 1]` : 0 refuse tout, 1 ne change rien.
    pub factor: f32,
    /// Réservé, à zéro.
    pub reserved: u32,
}

impl SetDamageGate {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;

    /// Vrai si le facteur est un jugement valide.
    #[must_use]
    pub fn valid(factor: f32) -> bool {
        (0.0..=1.0).contains(&factor)
    }
}

/// Payload de `SET_DAMAGE_SCALES` (ADR-243 D4) : 24 octets. Les trois multiplicateurs de dégâts d'une dimension (B-006) : le
/// réglage d'un serveur qui veut des voitures plus solides, des bosses sans pièces perdues, ou des dégâts complets dans une
/// seule dimension. Chacun multiplie ce que C-35 applique **avant** qu'il parte au champ et au réseau, de sorte que le client
/// rejoue ce que le serveur a appliqué. `1` ne change rien, `0` supprime l'effet ; chacun est fini et dans `[0, MAX]`.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetDamageScales {
    /// La dimension.
    pub dimension: u64,
    /// Les bosses : l'énergie qui part au champ de déformation.
    pub deform: f32,
    /// La santé des parts : les points de vie qu'un impact retire.
    pub health: f32,
    /// L'arrachement : l'énergie de structure qu'une part accumule, celle que C-43 lira pour détacher une pièce.
    pub tear: f32,
    /// Réservé, à zéro.
    pub reserved: u32,
}

impl SetDamageScales {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;

    /// Le plus grand multiplicateur admis.
    pub const MAX: f32 = 16.0;

    /// Les trois multiplicateurs de départ : rien ne change.
    pub const NEUTRAL: [f32; 3] = [1.0, 1.0, 1.0];

    /// Vrai si chacun des trois est fini et dans `[0, MAX]`.
    #[must_use]
    pub fn valid(&self) -> bool {
        [self.deform, self.health, self.tear]
            .iter()
            .all(|value| (0.0..=Self::MAX).contains(value))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn t1500_les_payloads_du_jugement_et_des_multiplicateurs_ont_leur_taille() {
        assert_eq!(SetDamageGate::BYTES, 16);
        assert_eq!(core::mem::size_of::<SetDamageGate>(), 16);
        assert_eq!(SetDamageScales::BYTES, 24);
        assert_eq!(core::mem::size_of::<SetDamageScales>(), 24);
        assert!(
            SetDamageGate::valid(0.0) && SetDamageGate::valid(1.0) && SetDamageGate::valid(0.5)
        );
        assert!(!SetDamageGate::valid(-0.1) && !SetDamageGate::valid(1.1));
        assert!(!SetDamageGate::valid(f32::NAN) && !SetDamageGate::valid(f32::INFINITY));
        let ok = SetDamageScales {
            dimension: 3,
            deform: 0.0,
            health: 16.0,
            tear: 1.0,
            reserved: 0,
        };
        assert!(ok.valid());
        for bad in [-0.5, 16.5, f32::NAN, f32::INFINITY] {
            assert!(!SetDamageScales { deform: bad, ..ok }.valid());
            assert!(!SetDamageScales { health: bad, ..ok }.valid());
            assert!(!SetDamageScales { tear: bad, ..ok }.valid());
        }
    }

    fn desc() -> DamageDesc {
        DamageDesc {
            zones: vec![
                DamageZoneDesc {
                    node: 3,
                    part: NONE_U16,
                    parent: NONE_U16,
                    multiplier: 2.0,
                    deform_multiplier: 1.3,
                    region_hash: 0,
                },
                DamageZoneDesc {
                    node: NONE_U32,
                    part: 1,
                    parent: 0,
                    multiplier: 0.5,
                    deform_multiplier: 1.0,
                    region_hash: 0x1122_3344_5566_7788,
                },
            ],
            parts: vec![
                PartDamageDesc::NONE,
                PartDamageDesc {
                    max_health: 400.0,
                    propagation: 0.4,
                    scratched: 0.9,
                    damaged: 0.6,
                    heavy: 0.2,
                },
            ],
        }
    }

    #[test]
    fn t1360_la_section_de_dommage_du_defn_a_sa_disposition_et_se_relit() {
        let mut bytes = Vec::new();
        desc().write_le(&mut bytes);
        assert_eq!(bytes.len(), desc().byte_len());
        assert_eq!(bytes.len(), 4 + 2 * 32 + 2 * 20);
        assert_eq!(&bytes[..4], &[2, 0, 2, 0]);
        // Zone 1 : node, part, parent, multiplicateurs, région.
        assert_eq!(&bytes[4 + 32..4 + 32 + 4], &NONE_U32.to_le_bytes());
        assert_eq!(&bytes[4 + 32 + 4..4 + 32 + 6], &1u16.to_le_bytes());
        assert_eq!(&bytes[4 + 32 + 6..4 + 32 + 8], &0u16.to_le_bytes());
        assert_eq!(
            &bytes[4 + 32 + 16..4 + 32 + 24],
            &0x1122_3344_5566_7788u64.to_le_bytes()
        );
        assert_eq!(&bytes[4 + 32 + 24..4 + 64], &[0u8; 8]);
        // Part 1 : santé, propagation, trois seuils.
        let part = 4 + 64 + 20;
        for (rank, expected) in [400.0f32, 0.4, 0.9, 0.6, 0.2].into_iter().enumerate() {
            let at = part + 4 * rank;
            assert_eq!(
                f32::from_le_bytes(bytes[at..at + 4].try_into().unwrap()),
                expected
            );
        }
        let (read, size) = DamageDesc::read_le(&bytes, 2, |rank| rank == 3).unwrap();
        assert_eq!(size, bytes.len());
        assert_eq!(read, desc());
    }

    #[test]
    fn t1360_les_rapports_de_dommage_ont_leur_disposition() {
        assert_eq!(PartDamageReport::BYTES, 40);
        assert_eq!(PartDamageReport::SECTION_HEADER_BYTES, 32);
        let report = PartDamageReport {
            assembly: Handle::new(7, 1),
            part: 9,
            from: part_stage::INTACT,
            to: part_stage::HEAVY,
            health: 0.25,
            structure_energy: 11.0,
            surface_energy: 12.0,
            energy: 13.0,
            seq: 14,
            author: 15,
            source: 3,
            flags: 8,
        };
        let counters = DamageCounters {
            processed: 21,
            deferred: 22,
            forced_merges: 23,
            propagated: 24,
            rounding_rejected: 25,
            no_region: 26,
        };
        let mut bytes = Vec::new();
        PartDamageReport::write_section(&counters, &[report, report], &mut bytes);
        assert_eq!(bytes.len(), 32 + 2 * 40);
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
        assert_eq!(
            (0..8).map(|rank| u32_at(4 * rank)).collect::<Vec<_>>(),
            [2, 21, 22, 23, 24, 25, 26, 0]
        );
        for base in [32, 72] {
            assert_eq!([u32_at(base), u32_at(base + 4)], [7, 1]);
            assert_eq!(&bytes[base + 8..base + 12], &[9, 0, 0, 3]);
            assert_eq!(f32::from_bits(u32_at(base + 12)), 0.25);
            assert_eq!(f32::from_bits(u32_at(base + 16)), 11.0);
            assert_eq!(f32::from_bits(u32_at(base + 20)), 12.0);
            assert_eq!(f32::from_bits(u32_at(base + 24)), 13.0);
            assert_eq!([u32_at(base + 28), u32_at(base + 32)], [14, 15]);
            assert_eq!(&bytes[base + 36..base + 40], &[3, 8, 0, 0]);
        }
    }

    #[test]
    fn t1360_les_payloads_des_commandes_ont_leur_taille() {
        assert_eq!(SetPartHealth::BYTES, 16);
        assert_eq!(core::mem::size_of::<SetPartHealth>(), 16);
        let explosion = QueueExplosion {
            dimension: 0x0102_0304_0506_0708,
            center: [1.5, -64.0, 30_000_000.25],
            energy: 285_000.0,
            diameter: 8.0,
            author: 77,
            source: 5,
        };
        let mut bytes = Vec::new();
        explosion.write_le(&mut bytes);
        assert_eq!(bytes.len(), QueueExplosion::BYTES);
        assert_eq!(QueueExplosion::read_le(&bytes), Some(explosion));
        assert_eq!(QueueExplosion::read_le(&bytes[..47]), None);
    }

    #[test]
    fn t1361_une_section_hors_de_son_domaine_est_refusee_et_nommee() {
        let read = |desc: &DamageDesc, parts: usize| {
            let mut bytes = Vec::new();
            desc.write_le(&mut bytes);
            DamageDesc::read_le(&bytes, parts, |rank| rank == 3).map(|(read, _)| read)
        };
        assert_eq!(read(&desc(), 2), Ok(desc()));
        assert_eq!(read(&desc(), 3), Err(DamageError::Field("parts")));
        let mut one = desc();
        one.zones[0].multiplier = -1.0;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.multiplier")));
        one = desc();
        one.zones[1].deform_multiplier = f32::NAN;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.multiplier")));
        one = desc();
        one.zones[0].multiplier = 101.0;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.multiplier")));
        one = desc();
        one.zones[0].node = 4;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.node")));
        one = desc();
        one.zones[0].part = 2;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.part")));
        one = desc();
        one.zones[0].parent = 2;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.parent")));
        // Une zone qui est son propre parent, et deux zones qui se tiennent.
        one = desc();
        one.zones[0].parent = 0;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.parent")));
        one = desc();
        one.zones[0].parent = 1;
        assert_eq!(read(&one, 2), Err(DamageError::Field("zones.parent")));
        for broken in [
            |part: &mut PartDamageDesc| part.max_health = -1.0,
            |part: &mut PartDamageDesc| part.max_health = f32::INFINITY,
            |part: &mut PartDamageDesc| part.propagation = 1.5,
            |part: &mut PartDamageDesc| part.scratched = 0.1,
            |part: &mut PartDamageDesc| part.heavy = 0.7,
            |part: &mut PartDamageDesc| part.damaged = f32::NAN,
        ] {
            one = desc();
            broken(&mut one.parts[1]);
            assert_eq!(read(&one, 2), Err(DamageError::Field("parts")));
        }
        let mut bytes = Vec::new();
        desc().write_le(&mut bytes);
        assert_eq!(
            DamageDesc::read_le(&bytes[..bytes.len() - 1], 2, |_| true),
            Err(DamageError::Truncated)
        );
        assert_eq!(
            DamageDesc::read_le(&[], 0, |_| true),
            Err(DamageError::Truncated)
        );
    }
}
