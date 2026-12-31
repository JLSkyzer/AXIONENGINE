//! `DEFN` : une definition validée, telle que Java la remet au natif pour qu'il la compile
//! (étape 4 de C-27, ADR-156 D2).
//!
//! Java connaît le JSON et les registres de données ; le natif connaît l'asset. `DEFN` porte donc
//! ce que Java a déjà tranché — descriptions DM-08 des corps, réglages des joints, matériau de
//! chaque part, groupes de collision résolus en bits — et laisse au natif tout ce qui désigne
//! l'asset : chaque nom de node, de clip ou d'os y est une [`DefinitionRef`], l'empreinte du nom
//! (`name_hash` de DM-03) et sa catégorie. Le texte des noms ne passe pas : un refus rend le rang
//! de la référence fautive, et Java en tire le chemin JSON et le nom de son message.
//!
//! Les noms de mesh et de collider ne s'y trouvent pas : ni `MeshDesc` (DM-04) ni `ColliderDesc`
//! (DM-06) n'en portent dans l'A3D, une part les désigne par leur node. Une région se désigne par
//! l'empreinte de son nom, dans la section de dommage ([`super::damage`]).
//!
//! # Disposition
//!
//! Little-endian, sans remplissage entre les blocs :
//!
//! ```text
//! DefinitionHeader                         144 o
//! DefinitionRef[ref_count]                  16 o chacune
//! AssemblyBodyEntry[body_count]             64 o — root_node : rang d'une référence NODE,
//!                                                  NONE_U32 pour la racine de l'asset (corps 0)
//! JointDesc[joint_count]                   160 o — b_node : rang d'une référence NODE ;
//!                                                  body_b : NONE_U16, tranché par le natif
//! [f32; 2][jam_points]                       8 o chacun
//! CouplingDesc[coupling_count]              16 o chacun — rangs de deux joints (ADR-188 D3)
//! DefinitionPart[part_count]                 8 o chacune
//! VehicleDesc                                 si `VEHICLE` : voir [`super::vehicle`] (ADR-159)
//! TracksDesc                                  si `TRACKS` : voir [`super::tracks`] (ADR-217)
//! MovingSurfacesDesc                          si `MOVING_SURFACES` : voir [`super::surfaces`] (ADR-216 D5)
//! DamageDesc                                  si `DAMAGE` : voir [`super::damage`] (ADR-236 D6)
//! FollowDesc                                  si `FOLLOW` : voir [`super::follow`] (ADR-242 D3)
//! JointDrivesDesc                             si `JOINT_DRIVES` : voir [`super::follow`] (ADR-242 D8)
//! VariantsDesc                                si `VARIANTS` : voir [`super::variants`] (R-1275)
//! ```

use super::commands::{AssemblyBodyEntry, MAX_ASSEMBLY_BODIES};
use super::damage::{DamageDesc, DamageError};
use super::follow::{FollowDesc, JointDrivesDesc};
use super::joints::{CouplingDesc, JointDesc, MAX_COUPLINGS};
use super::physics::BodyDesc;
use super::scene::{NONE_U16, NONE_U32};
use super::surfaces::MovingSurfacesDesc;
use super::tracks::TracksDesc;
use super::variants::VariantsDesc;
use super::vehicle::VehicleDesc;

/// Signature d'un `DEFN`.
pub const DEFN_MAGIC: [u8; 4] = *b"DEFN";

/// Version du format : 17 depuis la section des colliders de rechange, à la fin (R-1275), la definition qui ne se déforme pas (drapeau `NO_DEFORMATION`) et la part rigide (`part_flags::RIGID`, R-595) ; 16 depuis les sections « ce qui suit la tôle » et « joints menés », à la fin (ADR-242 D3, D8) ; 15 depuis la section de dommage, après les surfaces mobiles (ADR-236 D6, drapeau `DAMAGE`) ; 14 depuis la section du sillage, après celle des températures (ADR-214 D8) ; 13 depuis la section des températures du moteur et des propulseurs, après les enveloppes de la section véhicule (ADR-214 D6) ; 12 depuis l'en-tête des pattes à 48 octets, l'attitude, la hauteur, la force et la réserve d'un marcheur (ADR-219, tranche 6) ; 11 depuis le profil des surfaces portantes à incidence en fin de section véhicule (ADR-214 D4) et la section des surfaces mobiles, à la fin (ADR-216 D5, drapeau `MOVING_SURFACES`) ; 10 depuis la section chenilles, après la section véhicule (ADR-217, drapeau `TRACKS`), les rails puis les pattes d'un véhicule en fin de section véhicule (ADR-218, ADR-219) ; 9 depuis l'équilibre d'un deux-roues en fin de section véhicule (ADR-215), 8 depuis le véhicule sans roue et ses propulseurs (ADR-204 D3), 7 depuis les couplages de joints
/// (ADR-188 D3), 6 depuis le prolongateur d'autonomie (ADR-182 D4), 5 depuis les moteurs électriques (D3), 4 depuis les 4 réserves d'énergie (D1), 3 depuis
/// l'antipatinage et le contrôle de stabilité de la section véhicule (ADR-159, tranche 3), 2 depuis la section
/// véhicule (tranche 1).
pub const DEFN_VERSION: u16 = 17;

/// Drapeaux de [`DefinitionHeader`], champ `flags`.
pub mod definition_flags {
    /// Les corps de l'assembly se touchent entre eux (`physics.self_collision`, §10.4).
    pub const SELF_COLLISION: u16 = 1 << 0;
    /// Une section véhicule suit les parts (ADR-159).
    pub const VEHICLE: u16 = 1 << 1;
    /// Une section chenilles suit la section véhicule (ADR-217) ; elle exige `VEHICLE`.
    pub const TRACKS: u16 = 1 << 2;
    /// Une section des surfaces mobiles termine le `DEFN` (ADR-216 D5) ; elle n'exige pas de véhicule.
    pub const MOVING_SURFACES: u16 = 1 << 3;
    /// Une section de dommage termine le `DEFN`, après les surfaces mobiles (ADR-236 D6) : les zones, la santé et les seuils de chaque part.
    pub const DAMAGE: u16 = 1 << 4;
    /// Une section « ce qui suit la tôle » suit celle du dommage (ADR-242 D3) : les nodes que la déformation emporte, et ce
    /// qu'elle change à la conduite.
    pub const FOLLOW: u16 = 1 << 5;
    /// Une section des joints menés par une animation termine le `DEFN`, après `FOLLOW` (R-932, ADR-242 D8).
    pub const JOINT_DRIVES: u16 = 1 << 6;
    /// L'assembly ne se déforme pas, quelles que soient les régions de son asset (`deformation.enabled: false`, R-595).
    pub const NO_DEFORMATION: u16 = 1 << 7;
    /// Une section des colliders de rechange termine le `DEFN`, après `JOINT_DRIVES` (R-1275).
    pub const VARIANTS: u16 = 1 << 8;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = SELF_COLLISION
        | VEHICLE
        | TRACKS
        | MOVING_SURFACES
        | DAMAGE
        | FOLLOW
        | JOINT_DRIVES
        | NO_DEFORMATION
        | VARIANTS;
}

/// Catégorie d'une [`DefinitionRef`] : la table de l'asset où son nom se résout.
pub mod reference_category {
    /// Un node (DM-03), par `NodeDesc::name_hash`.
    pub const NODE: u8 = 0;
    /// Un clip d'animation (DM-10), par `AnimationDesc::name_hash`.
    pub const CLIP: u8 = 1;
    /// Un os du squelette (DM-10), par `BoneDesc::name_hash`.
    pub const BONE: u8 = 2;
    /// Un node de rôle `socket` (DM-03, `node_flags::SOCKET`), par `NodeDesc::name_hash` : le node d'un socket
    /// d'attache (ADR-171 D2). Un node du même nom sans ce rôle est refusé.
    pub const SOCKET: u8 = 3;
    /// La dernière catégorie connue.
    pub const LAST: u8 = SOCKET;
}

/// Drapeaux de [`DefinitionPart`], champ `flags`.
pub mod part_flags {
    /// La part porte au moins une région de déformation : ses colliders sont `REFITTABLE` sur un
    /// corps dynamique (R-623).
    pub const DEFORMABLE: u16 = 1 << 0;
    /// La part est rigide (`no_deform`, R-595) : les régions que l'asset lui donne ne se creusent pas.
    pub const RIGID: u16 = 1 << 1;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = DEFORMABLE | RIGID;
}

/// En-tête d'un `DEFN`.
///
/// **Disposition figée** : signature (4 o), version `u16`, drapeaux `u16`, appartenance `u32`,
/// filtre `u32`, masse `f32`, `ref_count` `u32`, `body_count`, `joint_count`, `jam_points` et
/// `part_count` en `u16` — 32 octets —, `coupling_count` `u16` et un réservé `u16` (ADR-188 D3, version 7) — 36 octets —,
/// puis les deux [`BodyDesc`] de 56 octets.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DefinitionHeader {
    /// Drapeaux, voir [`definition_flags`].
    pub flags: u16,
    /// Groupes dont l'assembly est membre, en masque (R-980, `physics.collision_group`).
    pub group: u32,
    /// Groupes qu'elle heurte (`physics.collides_with`).
    pub mask: u32,
    /// Masse de l'assembly à répartir entre ses corps quand elle en a plusieurs, en kg
    /// (`physics.mass`, ADR-151 D2) ; `0` sans masse déclarée.
    pub assembly_mass: f32,
    /// Nombre de références à l'asset.
    pub ref_count: u32,
    /// Nombre de corps déclarés (`bodies[]`) ; `0` : un seul corps, à la racine de l'asset.
    pub body_count: u16,
    /// Nombre de joints ; `0` si `modules.joints` est désactivé.
    pub joint_count: u16,
    /// Nombre de points des courbes de grippage.
    pub jam_points: u16,
    /// Nombre de parts.
    pub part_count: u16,
    /// Nombre de couplages entre joints (ADR-188) ; 0 sans joint.
    pub coupling_count: u16,
    /// Description de l'assembly entière, quand elle n'a qu'un corps : le bloc `physics`.
    pub physics: BodyDesc,
    /// Description d'un corps que le `b_node` d'un joint crée sans qu'il soit déclaré : dynamique,
    /// sans masse propre.
    pub implicit: BodyDesc,
}

impl DefinitionHeader {
    /// Taille de l'en-tête, en octets.
    pub const BYTES: usize = 36 + 2 * BodyDesc::WIRE_BYTES;

    /// Écrit l'en-tête en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&DEFN_MAGIC);
        out.extend_from_slice(&DEFN_VERSION.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.group.to_le_bytes());
        out.extend_from_slice(&self.mask.to_le_bytes());
        out.extend_from_slice(&self.assembly_mass.to_le_bytes());
        out.extend_from_slice(&self.ref_count.to_le_bytes());
        for count in [
            self.body_count,
            self.joint_count,
            self.jam_points,
            self.part_count,
            self.coupling_count,
            0,
        ] {
            out.extend_from_slice(&count.to_le_bytes());
        }
        self.physics.write_le(out);
        self.implicit.write_le(out);
    }

    fn read_le(bytes: &[u8]) -> Result<Self, DefnError> {
        let bytes = bytes.get(..Self::BYTES).ok_or(DefnError::Truncated)?;
        if bytes[..4] != DEFN_MAGIC {
            return Err(DefnError::Magic);
        }
        let u16_at = |at: usize| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        if u16_at(4) != DEFN_VERSION {
            return Err(DefnError::Version(u16_at(4)));
        }
        if u16_at(34) != 0 {
            return Err(DefnError::Field("reserved"));
        }
        let physics = BodyDesc::read_le(&bytes[36..]).ok_or(DefnError::Truncated)?;
        let implicit =
            BodyDesc::read_le(&bytes[36 + BodyDesc::WIRE_BYTES..]).ok_or(DefnError::Truncated)?;
        Ok(Self {
            flags: u16_at(6),
            group: u32_at(8),
            mask: u32_at(12),
            assembly_mass: f32::from_bits(u32_at(16)),
            ref_count: u32_at(20),
            body_count: u16_at(24),
            joint_count: u16_at(26),
            jam_points: u16_at(28),
            part_count: u16_at(30),
            coupling_count: u16_at(32),
            physics,
            implicit,
        })
    }
}

/// Un nom de la definition qui désigne l'asset.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DefinitionRef {
    /// Empreinte FNV-1a 64 du nom (`name_hash` de DM-03).
    pub name_hash: u64,
    /// Catégorie, voir [`reference_category`].
    pub category: u8,
}

impl DefinitionRef {
    /// Taille d'une référence, en octets : l'empreinte, la catégorie, 7 octets réservés à zéro.
    pub const BYTES: usize = 16;

    /// Écrit la référence en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.name_hash.to_le_bytes());
        out.push(self.category);
        out.extend_from_slice(&[0u8; 7]);
    }

    fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        Some(Self {
            name_hash: u64::from_le_bytes(bytes[..8].try_into().expect("borne")),
            category: bytes[8],
        })
    }
}

/// Une part : son node racine, son matériau, sa déformabilité (ADR-149 D2, R-623).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DefinitionPart {
    /// Rang de la référence `NODE` de son `root_node`.
    pub root: u32,
    /// Index de son matériau dans la table de la session, [`NONE_U16`] si elle n'en nomme pas.
    pub material: u16,
    /// Drapeaux, voir [`part_flags`].
    pub flags: u16,
}

impl DefinitionPart {
    /// Taille d'une part, en octets.
    pub const BYTES: usize = 8;

    /// Écrit la part en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.root.to_le_bytes());
        out.extend_from_slice(&self.material.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
    }

    fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        Some(Self {
            root: u32::from_le_bytes(bytes[..4].try_into().expect("borne")),
            material: u16::from_le_bytes([bytes[4], bytes[5]]),
            flags: u16::from_le_bytes([bytes[6], bytes[7]]),
        })
    }
}

/// Ce qui empêche de lire un `DEFN`. C'est un défaut de son auteur, Java, jamais d'une definition :
/// Java ne remet que des definitions acceptées aux étapes 1 à 3.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DefnError {
    /// Les octets s'arrêtent avant la fin annoncée.
    Truncated,
    /// Des octets suivent la fin annoncée.
    Trailing,
    /// La signature n'est pas `DEFN`.
    Magic,
    /// Une version que ce code ne lit pas.
    Version(u16),
    /// Un champ hors de son domaine : son nom.
    Field(&'static str),
}

/// Un `DEFN` lu et vérifié dans sa forme.
#[derive(Debug, Clone, PartialEq)]
pub struct Definition {
    /// L'en-tête ; ses dénombrements sont ceux des tables qui suivent.
    pub header: DefinitionHeader,
    /// Les références à l'asset.
    pub refs: Vec<DefinitionRef>,
    /// Les corps déclarés, le corps racine d'abord.
    pub bodies: Vec<AssemblyBodyEntry>,
    /// Les joints, dans l'ordre de la definition.
    pub joints: Vec<JointDesc>,
    /// Les points des courbes de grippage.
    pub jam_points: Vec<[f32; 2]>,
    /// Les couplages entre joints (ADR-188), dans l'ordre de la definition.
    pub couplings: Vec<CouplingDesc>,
    /// Les parts.
    pub parts: Vec<DefinitionPart>,
    /// Le véhicule qu'elle déclare, s'il en est un (ADR-159).
    pub vehicle: Option<VehicleDesc>,
    /// Ses chenilles, s'il en a (ADR-217) ; seulement avec un véhicule.
    pub tracks: Option<TracksDesc>,
    /// Ses surfaces mobiles, s'il en a (ADR-216 D5).
    pub moving_surfaces: Option<MovingSurfacesDesc>,
    /// Son dommage, s'il en déclare (ADR-236 D6) : une entrée par part, au rang des `parts`.
    pub damage: Option<DamageDesc>,
    /// Ce que la tôle emporte, s'il le déclare (CAP-124, ADR-242 D3).
    pub follow: Option<FollowDesc>,
    /// Les joints dont une animation mène le moteur, s'il en déclare (R-932, ADR-242 D8).
    pub joint_drives: Option<JointDrivesDesc>,
    /// Les colliders de rechange de ses parts, si elle en déclare (R-1275).
    pub variants: Option<VariantsDesc>,
}

impl Definition {
    /// Écrit le `DEFN` à la fin de `out` ; les dénombrements de l'en-tête sont pris des tables.
    ///
    /// # Panics
    ///
    /// Si une table dépasse ce que son champ d'en-tête peut dire.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        let count = |len: usize| u16::try_from(len).expect("au plus 65 535 entrées");
        DefinitionHeader {
            ref_count: u32::try_from(self.refs.len()).expect("au plus 2^32 références"),
            body_count: count(self.bodies.len()),
            joint_count: count(self.joints.len()),
            jam_points: count(self.jam_points.len()),
            part_count: count(self.parts.len()),
            coupling_count: count(self.couplings.len()),
            flags: {
                let mut flags = self.header.flags
                    & !(definition_flags::VEHICLE
                        | definition_flags::TRACKS
                        | definition_flags::MOVING_SURFACES
                        | definition_flags::DAMAGE
                        | definition_flags::FOLLOW
                        | definition_flags::JOINT_DRIVES
                        | definition_flags::VARIANTS);
                if self.vehicle.is_some() {
                    flags |= definition_flags::VEHICLE;
                }
                if self.tracks.is_some() {
                    flags |= definition_flags::TRACKS;
                }
                if self.moving_surfaces.is_some() {
                    flags |= definition_flags::MOVING_SURFACES;
                }
                if self.damage.is_some() {
                    flags |= definition_flags::DAMAGE;
                }
                if self.follow.is_some() {
                    flags |= definition_flags::FOLLOW;
                }
                if self.joint_drives.is_some() {
                    flags |= definition_flags::JOINT_DRIVES;
                }
                if self.variants.is_some() {
                    flags |= definition_flags::VARIANTS;
                }
                flags
            },
            ..self.header
        }
        .write_le(out);
        for reference in &self.refs {
            reference.write_le(out);
        }
        for body in &self.bodies {
            body.write_le(out);
        }
        for joint in &self.joints {
            joint.write_le(out);
        }
        for [x, y] in &self.jam_points {
            out.extend_from_slice(&x.to_le_bytes());
            out.extend_from_slice(&y.to_le_bytes());
        }
        for coupling in &self.couplings {
            coupling.write_le(out);
        }
        for part in &self.parts {
            part.write_le(out);
        }
        if let Some(vehicle) = &self.vehicle {
            vehicle.write_le(out);
        }
        if let Some(tracks) = &self.tracks {
            tracks.write_le(out);
        }
        if let Some(surfaces) = &self.moving_surfaces {
            surfaces.write_le(out);
        }
        if let Some(damage) = &self.damage {
            damage.write_le(out);
        }
        if let Some(follow) = &self.follow {
            follow.write_le(out);
        }
        if let Some(drives) = &self.joint_drives {
            drives.write_le(out);
        }
        if let Some(variants) = &self.variants {
            variants.write_le(out);
        }
    }

    /// Lit un `DEFN` qui occupe exactement `bytes`, et vérifie sa forme : descriptions valides,
    /// catégories connues, chaque rang de référence dans sa table et de la catégorie `NODE` là où
    /// un node est attendu, au plus [`MAX_ASSEMBLY_BODIES`] corps déclarés, seul le corps racine à
    /// la racine de l'asset. Ce qui dépend de l'asset — un nom introuvable, les corps qu'ajoutent
    /// les joints — se juge à la compilation.
    ///
    /// # Errors
    ///
    /// [`DefnError`], au premier écart.
    pub fn read_le(bytes: &[u8]) -> Result<Self, DefnError> {
        let header = DefinitionHeader::read_le(bytes)?;
        if header.flags & !definition_flags::ALL != 0 {
            return Err(DefnError::Field("flags"));
        }
        let validate =
            |desc: &BodyDesc, field| desc.validate().map_err(|_| DefnError::Field(field));
        validate(&header.physics, "physics")?;
        validate(&header.implicit, "implicit")?;
        if header.implicit.body_type != 2 {
            return Err(DefnError::Field("implicit"));
        }
        if !(header.assembly_mass.is_finite() && header.assembly_mass >= 0.0) {
            return Err(DefnError::Field("assembly_mass"));
        }
        if usize::from(header.body_count) > MAX_ASSEMBLY_BODIES {
            return Err(DefnError::Field("body_count"));
        }

        let mut at = DefinitionHeader::BYTES;
        let mut take = |len: usize| -> Result<&[u8], DefnError> {
            let end = at.checked_add(len).ok_or(DefnError::Truncated)?;
            let slice = bytes.get(at..end).ok_or(DefnError::Truncated)?;
            at = end;
            Ok(slice)
        };

        let ref_count = usize::try_from(header.ref_count).map_err(|_| DefnError::Truncated)?;
        let mut refs = Vec::with_capacity(ref_count.min(bytes.len() / DefinitionRef::BYTES));
        for _ in 0..ref_count {
            let reference =
                DefinitionRef::read_le(take(DefinitionRef::BYTES)?).ok_or(DefnError::Truncated)?;
            if reference.category > reference_category::LAST {
                return Err(DefnError::Field("category"));
            }
            refs.push(reference);
        }
        let node_ref = |index: u32| {
            refs.get(index as usize)
                .is_some_and(|reference| reference.category == reference_category::NODE)
        };

        let mut bodies = Vec::with_capacity(usize::from(header.body_count));
        for rank in 0..usize::from(header.body_count) {
            let entry = AssemblyBodyEntry::read_le(take(AssemblyBodyEntry::WIRE_BYTES)?)
                .ok_or(DefnError::Truncated)?;
            validate(&entry.desc, "bodies.desc")?;
            // Le corps racine a le type de l'assembly ; les autres sont dynamiques.
            let body_type = if rank == 0 {
                header.physics.body_type
            } else {
                2
            };
            if entry.desc.body_type != body_type {
                return Err(DefnError::Field("bodies.desc"));
            }
            let at_asset_root = rank == 0 && entry.root_node == NONE_U32;
            if !(at_asset_root || node_ref(entry.root_node)) {
                return Err(DefnError::Field("bodies.root_node"));
            }
            bodies.push(entry);
        }

        let mut joints = Vec::with_capacity(usize::from(header.joint_count));
        for _ in 0..header.joint_count {
            let joint = JointDesc::read_le(take(JointDesc::BYTES)?).ok_or(DefnError::Truncated)?;
            joint.validate().map_err(DefnError::Field)?;
            if !node_ref(joint.b_node) {
                return Err(DefnError::Field("joints.b_node"));
            }
            if usize::from(joint.body_a) >= bodies.len() || joint.body_b != NONE_U16 {
                return Err(DefnError::Field("joints.body"));
            }
            joints.push(joint);
        }

        let mut jam_points = Vec::with_capacity(usize::from(header.jam_points));
        for _ in 0..header.jam_points {
            let point = take(JointDesc::JAM_POINT_BYTES)?;
            let f32_at =
                |at: usize| f32::from_le_bytes(point[at..at + 4].try_into().expect("borne"));
            jam_points.push([f32_at(0), f32_at(4)]);
        }

        if usize::from(header.coupling_count) > MAX_COUPLINGS {
            return Err(DefnError::Field("couplings"));
        }
        let mut couplings = Vec::with_capacity(usize::from(header.coupling_count));
        for _ in 0..header.coupling_count {
            let coupling =
                CouplingDesc::read_le(take(CouplingDesc::BYTES)?).ok_or(DefnError::Truncated)?;
            coupling.validate(&joints).map_err(DefnError::Field)?;
            couplings.push(coupling);
        }

        let mut parts = Vec::with_capacity(usize::from(header.part_count));
        for _ in 0..header.part_count {
            let part = DefinitionPart::read_le(take(DefinitionPart::BYTES)?)
                .ok_or(DefnError::Truncated)?;
            if !node_ref(part.root) {
                return Err(DefnError::Field("parts.root_node"));
            }
            if part.flags & !part_flags::ALL != 0 {
                return Err(DefnError::Field("parts.flags"));
            }
            parts.push(part);
        }

        let vehicle = if header.flags & definition_flags::VEHICLE != 0 {
            let (vehicle, size) = VehicleDesc::read_le(&bytes[at..], node_ref)?;
            at += size;
            Some(vehicle)
        } else {
            None
        };
        // ADR-217 : les chenilles d'un véhicule, après lui.
        let tracks = if header.flags & definition_flags::TRACKS != 0 {
            if vehicle.is_none() {
                return Err(DefnError::Field("tracks"));
            }
            let (tracks, size) = TracksDesc::read_le(&bytes[at..], node_ref)?;
            at += size;
            Some(tracks)
        } else {
            None
        };
        // ADR-216 D5 : les surfaces mobiles, à la fin.
        let moving_surfaces = if header.flags & definition_flags::MOVING_SURFACES != 0 {
            let (surfaces, size) = MovingSurfacesDesc::read_le(&bytes[at..], node_ref)?;
            at += size;
            Some(surfaces)
        } else {
            None
        };
        // ADR-236 D6 : le dommage, à la toute fin ; une entrée par part.
        let damage =
            if header.flags & definition_flags::DAMAGE != 0 {
                let (damage, size) = DamageDesc::read_le(&bytes[at..], parts.len(), node_ref)
                    .map_err(|error| match error {
                        DamageError::Truncated => DefnError::Truncated,
                        DamageError::Field(field) => DefnError::Field(field),
                    })?;
                at += size;
                Some(damage)
            } else {
                None
            };
        // ADR-242 D3 : ce que la tôle emporte ; un node, ou un socket, par rang.
        let follow = if header.flags & definition_flags::FOLLOW != 0 {
            let is_node = |index: u32| {
                refs.get(index as usize).is_some_and(|reference| {
                    matches!(
                        reference.category,
                        reference_category::NODE | reference_category::SOCKET
                    )
                })
            };
            let (follow, size) = FollowDesc::read_le(&bytes[at..], is_node)?;
            at += size;
            Some(follow)
        } else {
            None
        };
        // R-932 : les joints qu'une animation mène ; ils sont ceux de la definition.
        let joint_drives = if header.flags & definition_flags::JOINT_DRIVES != 0 {
            let (drives, size) = JointDrivesDesc::read_le(&bytes[at..], joints.len())?;
            at += size;
            Some(drives)
        } else {
            None
        };
        // R-1275 : les colliders de rechange, à la toute fin ; un node par étape et par part.
        let variants = if header.flags & definition_flags::VARIANTS != 0 {
            let (variants, size) = VariantsDesc::read_le(&bytes[at..], parts.len(), node_ref)?;
            at += size;
            Some(variants)
        } else {
            None
        };

        if at != bytes.len() {
            return Err(DefnError::Trailing);
        }
        Ok(Self {
            header,
            refs,
            bodies,
            joints,
            jam_points,
            couplings,
            parts,
            vehicle,
            tracks,
            moving_surfaces,
            damage,
            follow,
            joint_drives,
            variants,
        })
    }
}

/// Drapeaux de [`DefinitionSummary`], champ `flags`.
pub mod summary_flags {
    /// Le serveur joue l'animation de l'asset : un collider dépend d'un node animé (R-1430).
    pub const SERVER_ANIMATED: u32 = 1 << 0;
}

/// Ce que `axion_definition_compile` dépose dans `ASSET_OUT` quand la definition se compile
/// (ADR-156 D4) : Java s'en sert pour la persistance et pour le rendu.
///
/// **Disposition** : `body_count`, `joint_count`, `flags` et un réservé en `u32` ; le node racine
/// de chaque corps en `u32`, le corps racine d'abord ; puis les avertissements, au format des
/// lignes de `NEEDS_FILES` (ADR-139) — `u32` du nombre, puis par ligne `u32` de sa longueur et ses
/// octets UTF-8 ; puis les clips de l'asset — `u32` du nombre, puis par clip `u32` de son nombre de
/// pistes, sa durée en `f32`, `1` s'il boucle et son nom, vide s'il n'en a pas, en une ligne comme le motif de [`DefinitionRefusal`] :
/// le nombre de lignes, 1, puis la ligne. Java joue les clips par leur nom
/// (`AnimationControl`) et compte leurs pistes (R-200) sans lire la section `ANIM` (décision de
/// Killian, tranche 4). Enfin le node de chaque référence de `DEFN` — `u32` du nombre, celui des
/// références, puis par référence l'index du node qu'elle désigne, [`NONE_U32`] pour un clip ou un
/// os : Java en tire le node de chaque siège et de chaque interaction (ADR-158 D1). Puis les nodes de
/// l'asset — `u32` du nombre, puis par node [`SummaryNode::BYTES`] octets : son parent, son corps, sa
/// pose de repos dans le repère de ce corps — et, pour chaque corps dans l'ordre de `roots`, le node
/// porteur de chacun de ses colliders — `u32` du nombre, puis un `u32` par collider : Java pose un
/// siège et retrouve le node qu'un rayon a touché (ADR-158 D2, D3). Enfin, pour chaque corps dans le même ordre, l'emprise de
/// ses colliders dans son repère — six `f32`, coin minimal puis coin maximal, nulles si elle ne se calcule pas : la place dont
/// il faut le sol avant de le créer (R-644).
#[derive(Debug, Clone, PartialEq)]
pub struct DefinitionSummary {
    /// Node racine de chaque corps, le corps racine d'abord.
    pub roots: Vec<u32>,
    /// Nombre de joints.
    pub joint_count: u32,
    /// Drapeaux, voir [`summary_flags`].
    pub flags: u32,
    /// Avertissements de la compilation (R-930).
    pub warnings: Vec<String>,
    /// Les clips de l'asset, dans l'ordre de sa section `ANIM` : leur nom et leur nombre de pistes.
    pub clips: Vec<SummaryClip>,
    /// Le node que désigne chaque référence de `DEFN`, dans leur ordre ; [`NONE_U32`] pour une
    /// référence qui n'est pas un node.
    pub nodes: Vec<u32>,
    /// Les nodes de l'asset, dans son ordre.
    pub anatomy: Vec<SummaryNode>,
    /// Pour chaque corps, le node porteur de chacun de ses colliders, dans l'ordre où le corps les
    /// tient ; [`NONE_U32`] pour le collider de l'asset entier, qu'aucun node ne porte.
    pub carriers: Vec<Vec<u32>>,
    /// Pour chaque corps, l'emprise de ses colliders dans son repère : coin minimal, coin maximal.
    pub extents: Vec<[f32; 6]>,
}

/// Un node de l'asset, tel que le résumé le donne à Java (ADR-158 D3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SummaryNode {
    /// Son parent, [`NONE_U32`] pour une racine.
    pub parent: u32,
    /// Le rang du corps qui le porte, [`NONE_U32`] sur une chaîne qu'une échelle non uniforme
    /// rompt : il n'a pas de pose.
    pub body: u32,
    /// Sa position de repos dans le repère de son corps, en blocs.
    pub translation: [f32; 3],
    /// Sa rotation de repos dans le repère de son corps, `(x, y, z, w)`.
    pub rotation: [f32; 4],
}

impl SummaryNode {
    /// Taille d'un node dans le résumé, en octets.
    pub const BYTES: usize = 36;
}

/// Un clip de l'asset, tel que le résumé le donne à Java.
#[derive(Debug, Clone, PartialEq)]
pub struct SummaryClip {
    /// Son nom, vide s'il n'en a pas.
    pub name: String,
    /// Son nombre de pistes.
    pub tracks: u32,
    /// Sa durée, en secondes.
    pub duration: f32,
    /// Il boucle : passé sa durée, il reprend à zéro.
    pub loops: bool,
}

impl DefinitionSummary {
    /// Écrit le résumé à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        let body_count = u32::try_from(self.roots.len()).unwrap_or(u32::MAX);
        for value in [body_count, self.joint_count, self.flags, 0] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for root in &self.roots {
            out.extend_from_slice(&root.to_le_bytes());
        }
        write_lines(&self.warnings, out);
        out.extend_from_slice(
            &u32::try_from(self.clips.len())
                .unwrap_or(u32::MAX)
                .to_le_bytes(),
        );
        for clip in &self.clips {
            out.extend_from_slice(&clip.tracks.to_le_bytes());
            out.extend_from_slice(&clip.duration.to_le_bytes());
            out.extend_from_slice(&u32::from(clip.loops).to_le_bytes());
            write_lines(std::slice::from_ref(&clip.name), out);
        }
        out.extend_from_slice(
            &u32::try_from(self.nodes.len())
                .unwrap_or(u32::MAX)
                .to_le_bytes(),
        );
        for node in &self.nodes {
            out.extend_from_slice(&node.to_le_bytes());
        }
        out.extend_from_slice(
            &u32::try_from(self.anatomy.len())
                .unwrap_or(u32::MAX)
                .to_le_bytes(),
        );
        for node in &self.anatomy {
            out.extend_from_slice(&node.parent.to_le_bytes());
            out.extend_from_slice(&node.body.to_le_bytes());
            for value in node.translation.iter().chain(&node.rotation) {
                out.extend_from_slice(&value.to_le_bytes());
            }
        }
        for carriers in &self.carriers {
            out.extend_from_slice(
                &u32::try_from(carriers.len())
                    .unwrap_or(u32::MAX)
                    .to_le_bytes(),
            );
            for node in carriers {
                out.extend_from_slice(&node.to_le_bytes());
            }
        }
        for value in self.extents.iter().flatten() {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }

    /// Relit un résumé qui occupe exactement `bytes` ; `None` s'il est tronqué ou prolongé.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let mut rest = bytes;
        let body_count = take_u32(&mut rest)?;
        let joint_count = take_u32(&mut rest)?;
        let flags = take_u32(&mut rest)?;
        take_u32(&mut rest)?;
        let roots = (0..body_count)
            .map(|_| take_u32(&mut rest))
            .collect::<Option<Vec<_>>>()?;
        let warnings = read_lines(&mut rest)?;
        let clip_count = take_u32(&mut rest)?;
        let mut clips = Vec::new();
        for _ in 0..clip_count {
            let tracks = take_u32(&mut rest)?;
            let duration = f32::from_bits(take_u32(&mut rest)?);
            let loops = take_u32(&mut rest)? != 0;
            let mut name = read_lines(&mut rest)?;
            if name.len() != 1 {
                return None;
            }
            clips.push(SummaryClip {
                name: name.remove(0),
                tracks,
                duration,
                loops,
            });
        }
        let node_count = take_u32(&mut rest)?;
        if node_count as usize > rest.len() / 4 {
            return None;
        }
        let nodes = (0..node_count)
            .map(|_| take_u32(&mut rest))
            .collect::<Option<Vec<_>>>()?;
        let anatomy_count = take_u32(&mut rest)?;
        if anatomy_count as usize > rest.len() / SummaryNode::BYTES {
            return None;
        }
        let mut anatomy = Vec::with_capacity(anatomy_count as usize);
        for _ in 0..anatomy_count {
            let parent = take_u32(&mut rest)?;
            let body = take_u32(&mut rest)?;
            let mut values = [0.0f32; 7];
            for value in &mut values {
                *value = f32::from_bits(take_u32(&mut rest)?);
            }
            anatomy.push(SummaryNode {
                parent,
                body,
                translation: [values[0], values[1], values[2]],
                rotation: [values[3], values[4], values[5], values[6]],
            });
        }
        let mut carriers = Vec::with_capacity(roots.len());
        for _ in 0..roots.len() {
            let count = take_u32(&mut rest)?;
            if count as usize > rest.len() / 4 {
                return None;
            }
            carriers.push(
                (0..count)
                    .map(|_| take_u32(&mut rest))
                    .collect::<Option<Vec<_>>>()?,
            );
        }
        let mut extents = Vec::with_capacity(roots.len());
        for _ in 0..roots.len() {
            let mut extent = [0.0f32; 6];
            for value in &mut extent {
                *value = f32::from_bits(take_u32(&mut rest)?);
            }
            extents.push(extent);
        }
        rest.is_empty().then_some(Self {
            roots,
            joint_count,
            flags,
            warnings,
            clips,
            nodes,
            anatomy,
            carriers,
            extents,
        })
    }
}

/// Ce que `axion_definition_compile` dépose dans `ASSET_OUT` quand il refuse la definition
/// (ADR-156 D4).
///
/// **Disposition** : le code (`i32`, celui que l'appel rend), le rang de la référence fautive
/// (`u32`, [`NONE_U32`] si le refus n'en désigne pas), puis le motif, une ligne au format de
/// [`DefinitionSummary`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DefinitionRefusal {
    /// `E-7001`, `E-3050` ou `E-7002`.
    pub code: i32,
    /// Rang de la référence fautive dans `DEFN`, [`NONE_U32`] si aucune.
    pub reference: u32,
    /// Ce qui ne va pas.
    pub message: String,
}

impl DefinitionRefusal {
    /// Écrit le refus à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.code.to_le_bytes());
        out.extend_from_slice(&self.reference.to_le_bytes());
        write_lines(std::slice::from_ref(&self.message), out);
    }

    /// Relit un refus qui occupe exactement `bytes` ; `None` s'il est tronqué, prolongé, ou s'il
    /// n'a pas exactement une ligne.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let mut rest = bytes;
        let code = i32::from_le_bytes(take_u32(&mut rest)?.to_le_bytes());
        let reference = take_u32(&mut rest)?;
        let mut lines = read_lines(&mut rest)?;
        (rest.is_empty() && lines.len() == 1).then(|| Self {
            code,
            reference,
            message: lines.remove(0),
        })
    }
}

fn write_lines(lines: &[String], out: &mut Vec<u8>) {
    out.extend_from_slice(&u32::try_from(lines.len()).unwrap_or(u32::MAX).to_le_bytes());
    for line in lines {
        out.extend_from_slice(&u32::try_from(line.len()).unwrap_or(u32::MAX).to_le_bytes());
        out.extend_from_slice(line.as_bytes());
    }
}

fn read_lines(rest: &mut &[u8]) -> Option<Vec<String>> {
    let count = take_u32(rest)?;
    let mut lines = Vec::new();
    for _ in 0..count {
        let len = usize::try_from(take_u32(rest)?).ok()?;
        let bytes = rest.get(..len)?;
        lines.push(String::from_utf8(bytes.to_vec()).ok()?);
        *rest = &rest[len..];
    }
    Some(lines)
}

fn take_u32(rest: &mut &[u8]) -> Option<u32> {
    let bytes = rest.get(..4)?;
    *rest = &rest[4..];
    Some(u32::from_le_bytes(bytes.try_into().expect("borne")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dm::joints::{coupling_kind, joint_axis_mode, joint_kind};

    fn charniere(b_node: u32) -> JointDesc {
        JointDesc {
            kind: joint_kind::REVOLUTE,
            flags: 0,
            body_a: 0,
            body_b: NONE_U16,
            axes: [joint_axis_mode::LOCKED; 6],
            b_node,
            anchor: [0.0; 3],
            axis: [1.0, 0.0, 0.0],
            limits: [0.0; 2],
            motor_speed: 0.0,
            motor_target: 0.0,
            motor_stiffness: 0.0,
            motor_damping: 0.0,
            motor_max_force: f32::INFINITY,
            friction: 0.0,
            break_force: f32::INFINITY,
            break_torque: f32::INFINITY,
            break_energy: f32::INFINITY,
            jam_friction: 0.0,
            jam_first: 0,
            jam_count: 0,
            axis_limits: [[0.0; 2]; 6],
            max_length: 0.0,
            rest_length: 0.0,
            stiffness: 0.0,
            damping: 0.0,
        }
    }

    fn porte() -> Definition {
        Definition {
            header: DefinitionHeader {
                flags: definition_flags::SELF_COLLISION,
                group: 0b10,
                mask: u32::MAX,
                assembly_mass: 40.0,
                ref_count: 0,
                body_count: 0,
                joint_count: 0,
                jam_points: 0,
                part_count: 0,
                coupling_count: 0,
                physics: BodyDesc::undeclared(2),
                implicit: BodyDesc::undeclared(2),
            },
            refs: vec![
                DefinitionRef {
                    name_hash: 11,
                    category: reference_category::NODE,
                },
                DefinitionRef {
                    name_hash: 22,
                    category: reference_category::CLIP,
                },
            ],
            bodies: vec![
                AssemblyBodyEntry {
                    desc: BodyDesc::undeclared(2),
                    root_node: NONE_U32,
                },
                AssemblyBodyEntry {
                    desc: BodyDesc::undeclared(2),
                    root_node: 0,
                },
            ],
            joints: vec![charniere(0)],
            jam_points: vec![[0.1, 0.5]],
            couplings: Vec::new(),
            parts: vec![DefinitionPart {
                root: 0,
                material: 3,
                flags: part_flags::DEFORMABLE,
            }],
            vehicle: None,
            tracks: None,
            moving_surfaces: None,
            damage: None,
            follow: None,
            joint_drives: None,
            variants: None,
        }
    }

    fn octets(definition: &Definition) -> Vec<u8> {
        let mut out = Vec::new();
        definition.write_le(&mut out);
        out
    }

    #[test]
    fn la_disposition_est_figee() {
        assert_eq!(DefinitionHeader::BYTES, 148);
        assert_eq!(DefinitionRef::BYTES, 16);
        assert_eq!(DefinitionPart::BYTES, 8);
        let bytes = octets(&porte());
        assert_eq!(&bytes[..4], b"DEFN");
        assert_eq!(
            bytes.len(),
            148 + 2 * 16 + 2 * 64 + JointDesc::BYTES + 8 + 8,
            "en-tête, références, corps, joint, point, part, sans remplissage"
        );
    }

    #[test]
    fn un_defn_ecrit_se_relit_a_l_identique() {
        let definition = porte();
        let relu = Definition::read_le(&octets(&definition)).expect("lisible");
        // Un centre de masse non déclaré vaut NaN, que `==` ne reconnaît pas : l'aller-retour se
        // juge sur les octets.
        assert_eq!(octets(&relu), octets(&definition));
        assert_eq!(relu.refs, definition.refs);
        assert_eq!(relu.joints, definition.joints);
        assert_eq!(relu.jam_points, definition.jam_points);
        assert_eq!(relu.parts, definition.parts);
        assert_eq!(relu.header.group, 0b10);
        assert_eq!(relu.header.body_count, 2);
        assert_eq!(relu.header.flags, definition_flags::SELF_COLLISION);
    }

    /// T-1484 — ce que la tôle emporte et les joints qu'une animation mène s'écrivent après les dégâts, dans cet ordre, et se
    /// relisent ; sans section, le drapeau reste levé nulle part et rien ne traîne (ADR-242 D3).
    #[test]
    fn t1484_les_sections_follow_et_joint_drives_se_relisent() {
        let nue = octets(&porte());
        let mut definition = porte();
        definition.follow = Some(FollowDesc {
            flags: crate::dm::follow::follow_flags::WHEELS | crate::dm::follow::follow_flags::DRAG,
            drag_gain: 1.5,
            drag_max: 2.0,
            nodes: vec![0],
        });
        definition.joint_drives = Some(JointDrivesDesc { joints: vec![0] });
        let bytes = octets(&definition);
        let suivi = definition.follow.as_ref().expect("section").wire_bytes();
        let menes = definition
            .joint_drives
            .as_ref()
            .expect("section")
            .wire_bytes();
        assert_eq!(
            bytes.len(),
            nue.len() + suivi + menes,
            "deux sections, rien d'autre"
        );
        assert_eq!(
            Definition::read_le(&bytes).expect("lisible").follow,
            definition.follow
        );
        let relue = Definition::read_le(&bytes).expect("lisible");
        assert_eq!(relue.joint_drives, definition.joint_drives);
        assert_eq!(
            relue.header.flags,
            definition_flags::SELF_COLLISION
                | definition_flags::FOLLOW
                | definition_flags::JOINT_DRIVES
        );
        assert_eq!(
            octets(&relue),
            bytes,
            "l'aller-retour se juge sur les octets"
        );
        // Sans section, la definition n'en porte pas : la relecture rend `None`, et l'en-tête n'en parle pas.
        let sans = Definition::read_le(&nue).expect("lisible");
        assert!(sans.follow.is_none() && sans.joint_drives.is_none());
        assert_eq!(sans.header.flags, definition_flags::SELF_COLLISION);
        // Une seule des deux : l'autre ne s'invente pas.
        definition.joint_drives = None;
        let seule = Definition::read_le(&octets(&definition)).expect("lisible");
        assert!(seule.follow.is_some() && seule.joint_drives.is_none());
        assert_eq!(
            seule.header.flags,
            definition_flags::SELF_COLLISION | definition_flags::FOLLOW
        );
    }

    /// T-1637 — les colliders de rechange s'écrivent en dernier et se relisent ; une entrée fautive se nomme (R-1275).
    #[test]
    fn t1637_la_section_des_colliders_de_rechange_se_relit() {
        use crate::dm::damage::part_stage;
        use crate::dm::variants::{ColliderVariant, VariantsDesc};
        let entree = |node, part, stage| ColliderVariant { node, part, stage };
        let avec = |entries: Vec<ColliderVariant>| {
            let mut definition = porte();
            definition.joint_drives = Some(JointDrivesDesc { joints: vec![0] });
            definition.variants = Some(VariantsDesc { entries });
            octets(&definition)
        };
        let justes = vec![
            entree(0, 0, part_stage::DAMAGED),
            entree(0, 0, part_stage::DESTROYED),
        ];
        let bytes = avec(justes.clone());
        let relue = Definition::read_le(&bytes).expect("lisible");
        assert_eq!(relue.variants.as_ref().expect("section").entries, justes);
        assert_eq!(
            octets(&relue),
            bytes,
            "l'aller-retour se juge sur les octets"
        );
        assert_eq!(
            relue.header.flags,
            definition_flags::SELF_COLLISION
                | definition_flags::JOINT_DRIVES
                | definition_flags::VARIANTS
        );
        for (entries, field) in [
            (vec![], "variants"),
            (vec![entree(1, 0, part_stage::HEAVY)], "variants.node"),
            (vec![entree(0, 1, part_stage::HEAVY)], "variants.part"),
            (vec![entree(0, 0, part_stage::INTACT)], "variants.stage"),
            (vec![entree(0, 0, part_stage::DETACHED)], "variants.stage"),
            (vec![entree(0, 0, part_stage::HEAVY); 2], "variants.stage"),
        ] {
            assert_eq!(
                Definition::read_le(&avec(entries)).err(),
                Some(DefnError::Field(field))
            );
        }
        let mut sale = bytes.clone();
        *sale.last_mut().expect("octets") = 1;
        assert_eq!(
            Definition::read_le(&sale).err(),
            Some(DefnError::Field("variants.reserved"))
        );
        assert_eq!(
            Definition::read_le(&bytes[..bytes.len() - 1]).err(),
            Some(DefnError::Truncated)
        );
    }

    /// T-1484 — Java ne remet que des sections justes ; un défaut de la sienne se nomme au lieu de se taire.
    #[test]
    fn t1484_une_section_follow_ou_joint_drives_fautive_est_refusee() {
        let avec = |follow: Option<FollowDesc>, drives: Option<JointDrivesDesc>| {
            let mut definition = porte();
            definition.follow = follow;
            definition.joint_drives = drives;
            octets(&definition)
        };
        let suit = |nodes: Vec<u32>| FollowDesc {
            flags: 0,
            drag_gain: 0.0,
            drag_max: 1.0,
            nodes,
        };
        // La référence 0 est un node ; la 1, un clip ; la 2 n'existe pas.
        assert!(Definition::read_le(&avec(Some(suit(vec![0])), None)).is_ok());
        assert_eq!(
            Definition::read_le(&avec(Some(suit(vec![1])), None)),
            Err(DefnError::Field("follow.nodes")),
            "un clip n'est pas un node"
        );
        assert_eq!(
            Definition::read_le(&avec(Some(suit(vec![2])), None)),
            Err(DefnError::Field("follow.nodes")),
            "une référence absente"
        );
        assert_eq!(
            Definition::read_le(&avec(Some(suit(vec![0, 0])), None)),
            Err(DefnError::Field("follow.nodes")),
            "deux fois le même node"
        );
        // Un joint, le 0 : le rang 1 n'est pas dans la definition.
        let mene = |joints: Vec<u16>| JointDrivesDesc { joints };
        assert!(Definition::read_le(&avec(None, Some(mene(vec![0])))).is_ok());
        assert_eq!(
            Definition::read_le(&avec(None, Some(mene(vec![1])))),
            Err(DefnError::Field("joint_drives.joint"))
        );
        assert_eq!(
            Definition::read_le(&avec(None, Some(mene(Vec::new())))),
            Err(DefnError::Field("joint_drives"))
        );
        // Des octets de trop, ou en moins, après les sections.
        let mut long = avec(Some(suit(vec![0])), Some(mene(vec![0])));
        long.push(0);
        assert_eq!(Definition::read_le(&long), Err(DefnError::Trailing));
        let court = avec(Some(suit(vec![0])), Some(mene(vec![0])));
        assert!(Definition::read_le(&court[..court.len() - 1]).is_err());
    }

    /// Une definition à deux charnières et un prismatique, couplées (ADR-188).
    fn mecanisme(couplings: Vec<CouplingDesc>) -> Definition {
        let mut definition = porte();
        let mut coulisse = charniere(0);
        coulisse.kind = joint_kind::PRISMATIC;
        definition.joints = vec![charniere(0), charniere(0), coulisse];
        definition.jam_points = Vec::new();
        definition.couplings = couplings;
        definition
    }

    fn couplage(kind: u8, a: u16, b: u16, ratio: f32) -> CouplingDesc {
        CouplingDesc {
            kind,
            flags: 0,
            joint_a: a,
            joint_b: b,
            reserved: 0,
            ratio,
            reserved_tail: 0,
        }
    }

    #[test]
    fn des_couplages_s_ecrivent_dans_leur_disposition_et_se_relisent() {
        let definition = mecanisme(vec![
            couplage(coupling_kind::GEAR, 0, 1, -2.0),
            couplage(coupling_kind::RACK, 1, 2, 0.25),
        ]);
        let octets = octets(&definition);
        assert_eq!(
            octets.len(),
            148 + 2 * 16 + 2 * 64 + 3 * JointDesc::BYTES + 2 * CouplingDesc::BYTES + 8,
            "les couplages suivent les points de grippage, avant les parts"
        );
        let relu = Definition::read_le(&octets).expect("lisible");
        assert_eq!(relu.couplings, definition.couplings);
        assert_eq!(relu.header.coupling_count, 2);
    }

    #[test]
    fn un_couplage_mal_forme_est_refuse_et_nomme() {
        let refus = |couplings: Vec<CouplingDesc>| {
            let octets = octets(&mecanisme(couplings));
            match Definition::read_le(&octets) {
                Err(DefnError::Field(champ)) => champ,
                autre => panic!("un refus attendu : {autre:?}"),
            }
        };
        assert_eq!(
            refus(vec![couplage(coupling_kind::GEAR, 0, 0, 2.0)]),
            "couplings.joint"
        );
        assert_eq!(
            refus(vec![couplage(coupling_kind::GEAR, 0, 9, 2.0)]),
            "couplings.joint"
        );
        assert_eq!(
            refus(vec![couplage(coupling_kind::GEAR, 0, 2, 2.0)]),
            "couplings.joint",
            "un engrenage lie deux rotations"
        );
        assert_eq!(
            refus(vec![couplage(coupling_kind::RACK, 0, 1, 2.0)]),
            "couplings.joint",
            "une crémaillère lie une rotation et une translation"
        );
        assert_eq!(refus(vec![couplage(7, 0, 1, 2.0)]), "couplings.kind");
        for ratio in [0.0, f32::NAN, f32::INFINITY, 0.0005, 2000.0] {
            assert_eq!(
                refus(vec![couplage(coupling_kind::GEAR, 0, 1, ratio)]),
                "couplings.ratio",
                "rapport {ratio}"
            );
        }
        let mut drapeau = couplage(coupling_kind::GEAR, 0, 1, 2.0);
        drapeau.flags = 1;
        assert_eq!(refus(vec![drapeau]), "couplings.flags");
        let mut reserve = couplage(coupling_kind::GEAR, 0, 1, 2.0);
        reserve.reserved_tail = 1;
        assert_eq!(refus(vec![reserve]), "couplings.reserved");
        let beaucoup = vec![couplage(coupling_kind::GEAR, 0, 1, 2.0); MAX_COUPLINGS + 1];
        assert_eq!(refus(beaucoup), "couplings");
    }

    #[test]
    fn un_reserve_d_en_tete_non_nul_est_refuse() {
        let mut octets = octets(&porte());
        octets[34] = 1;
        assert_eq!(
            Definition::read_le(&octets),
            Err(DefnError::Field("reserved"))
        );
    }

    #[test]
    fn un_defn_tronque_ou_prolonge_est_refuse() {
        let bytes = octets(&porte());
        assert_eq!(
            Definition::read_le(&bytes[..bytes.len() - 1]),
            Err(DefnError::Truncated)
        );
        let mut long = bytes.clone();
        long.push(0);
        assert_eq!(Definition::read_le(&long), Err(DefnError::Trailing));
        let mut magic = bytes.clone();
        magic[0] = b'X';
        assert_eq!(Definition::read_le(&magic), Err(DefnError::Magic));
        let mut version = bytes;
        version[4] = 18;
        assert_eq!(Definition::read_le(&version), Err(DefnError::Version(18)));
    }

    #[test]
    fn un_rang_de_reference_hors_table_ou_d_une_autre_categorie_est_refuse() {
        let mut corps = porte();
        corps.bodies[1].root_node = 2;
        assert_eq!(
            Definition::read_le(&octets(&corps)),
            Err(DefnError::Field("bodies.root_node"))
        );
        let mut clip = porte();
        clip.joints[0].b_node = 1;
        assert_eq!(
            Definition::read_le(&octets(&clip)),
            Err(DefnError::Field("joints.b_node"))
        );
        let mut part = porte();
        part.parts[0].root = 1;
        assert_eq!(
            Definition::read_le(&octets(&part)),
            Err(DefnError::Field("parts.root_node"))
        );
        let mut categorie = porte();
        categorie.refs[1].category = reference_category::LAST + 1;
        assert_eq!(
            Definition::read_le(&octets(&categorie)),
            Err(DefnError::Field("category"))
        );
    }

    #[test]
    fn seul_le_corps_racine_peut_se_poser_a_la_racine_de_l_asset() {
        let mut second = porte();
        second.bodies[1].root_node = NONE_U32;
        assert_eq!(
            Definition::read_le(&octets(&second)),
            Err(DefnError::Field("bodies.root_node"))
        );
    }

    #[test]
    fn un_corps_secondaire_non_dynamique_ou_un_joint_hors_des_corps_est_refuse() {
        let mut statique = porte();
        statique.bodies[1].desc = BodyDesc::undeclared(0);
        assert_eq!(
            Definition::read_le(&octets(&statique)),
            Err(DefnError::Field("bodies.desc"))
        );
        let mut joint = porte();
        joint.joints[0].body_a = 2;
        assert_eq!(
            Definition::read_le(&octets(&joint)),
            Err(DefnError::Field("joints.body"))
        );
        let mut tranche = porte();
        tranche.joints[0].body_b = 1;
        assert_eq!(
            Definition::read_le(&octets(&tranche)),
            Err(DefnError::Field("joints.body")),
            "body_b se tranche à la compilation, pas dans DEFN"
        );
    }

    #[test]
    fn des_drapeaux_inconnus_sont_refuses() {
        let mut entete = porte();
        entete.header.flags = 1 << 9;
        assert_eq!(
            Definition::read_le(&octets(&entete)),
            Err(DefnError::Field("flags"))
        );
        let mut part = porte();
        part.parts[0].flags = 1 << 5;
        assert_eq!(
            Definition::read_le(&octets(&part)),
            Err(DefnError::Field("parts.flags"))
        );
    }

    #[test]
    fn le_resume_se_relit_a_l_identique_et_sa_disposition_est_figee() {
        let summary = DefinitionSummary {
            roots: vec![0, 4],
            joint_count: 1,
            flags: summary_flags::SERVER_ANIMATED,
            warnings: vec!["racine animée".to_owned()],
            clips: vec![SummaryClip {
                name: "ouvrir".to_owned(),
                tracks: 2,
                duration: 1.5,
                loops: true,
            }],
            nodes: vec![3, NONE_U32],
            anatomy: vec![
                SummaryNode {
                    parent: NONE_U32,
                    body: 0,
                    translation: [0.0; 3],
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                SummaryNode {
                    parent: 0,
                    body: 1,
                    translation: [0.5, -1.0, 2.0],
                    rotation: [0.0, 1.0, 0.0, 0.0],
                },
            ],
            carriers: vec![vec![NONE_U32, 0], vec![1]],
            extents: vec![[-1.0, 0.0, -2.0, 1.0, 1.5, 2.0], [0.0; 6]],
        };
        let mut bytes = Vec::new();
        summary.write_le(&mut bytes);
        let avertissements = 4 + 4 + "racine animée".len();
        let clips = 4 + 4 + 4 + 4 + 4 + 4 + "ouvrir".len();
        let nodes = 4 + 2 * 4;
        let anatomy = 4 + 2 * SummaryNode::BYTES;
        let carriers = (4 + 2 * 4) + (4 + 4);
        assert_eq!(
            bytes.len(),
            16 + 2 * 4 + avertissements + clips + nodes + anatomy + carriers + 2 * 24
        );
        let emprises = bytes.len() - 2 * 24;
        assert_eq!(
            &bytes[emprises + 8..emprises + 12],
            &(-2.0f32).to_le_bytes(),
            "le coin minimal du corps racine"
        );
        assert_eq!(
            &bytes[emprises + 12..emprises + 16],
            &1.0f32.to_le_bytes(),
            "puis son coin maximal"
        );
        let node = 16 + 2 * 4 + avertissements + clips;
        assert_eq!(
            &bytes[node..node + 4],
            &2u32.to_le_bytes(),
            "deux références"
        );
        assert_eq!(&bytes[node + 4..node + 8], &3u32.to_le_bytes(), "un node");
        assert_eq!(
            &bytes[node + 8..node + 12],
            &NONE_U32.to_le_bytes(),
            "un clip"
        );
        let second = node + nodes + 4 + SummaryNode::BYTES;
        assert_eq!(
            &bytes[second..second + 4],
            &0u32.to_le_bytes(),
            "son parent"
        );
        assert_eq!(
            &bytes[second + 4..second + 8],
            &1u32.to_le_bytes(),
            "son corps"
        );
        assert_eq!(
            &bytes[second + 8..second + 12],
            &0.5f32.to_le_bytes(),
            "puis sa pose"
        );
        let porteurs = node + nodes + anatomy;
        assert_eq!(
            &bytes[porteurs..porteurs + 4],
            &2u32.to_le_bytes(),
            "deux colliders au corps racine"
        );
        let clip = 16 + 2 * 4 + avertissements;
        assert_eq!(&bytes[clip..clip + 4], &1u32.to_le_bytes(), "un clip");
        assert_eq!(
            &bytes[clip + 4..clip + 8],
            &2u32.to_le_bytes(),
            "ses pistes, avant son nom"
        );
        assert_eq!(&bytes[..4], &2u32.to_le_bytes(), "body_count en tête");
        assert_eq!(
            &bytes[16..20],
            &0u32.to_le_bytes(),
            "le node du corps racine"
        );
        assert_eq!(DefinitionSummary::read_le(&bytes), Some(summary));
        assert_eq!(DefinitionSummary::read_le(&bytes[..bytes.len() - 1]), None);
        bytes.push(0);
        assert_eq!(DefinitionSummary::read_le(&bytes), None, "octet en trop");
    }

    #[test]
    fn t1361_le_dommage_termine_le_defn_et_ses_refus_sont_nommes() {
        use crate::dm::damage::{DamageZoneDesc, PartDamageDesc};
        let mut definition = porte();
        definition.damage = Some(DamageDesc {
            zones: vec![DamageZoneDesc {
                node: 0,
                part: 0,
                parent: NONE_U16,
                multiplier: 1.5,
                deform_multiplier: 1.0,
                region_hash: 0,
            }],
            parts: vec![PartDamageDesc {
                max_health: 100.0,
                propagation: 0.3,
                scratched: 0.9,
                damaged: 0.5,
                heavy: 0.2,
            }],
        });
        let bytes = octets(&definition);
        assert_eq!(
            u16::from_le_bytes([bytes[6], bytes[7]]) & definition_flags::DAMAGE,
            definition_flags::DAMAGE,
            "le drapeau est posé à l'écriture"
        );
        assert_eq!(bytes.len(), octets(&porte()).len() + 4 + 32 + 20);
        // L'en-tête relu porte les comptes et le drapeau que l'écriture a posés : le dommage se compare à part.
        let read = Definition::read_le(&bytes).unwrap();
        assert_eq!(
            read.damage, definition.damage,
            "la section se relit à l'identique"
        );
        assert_eq!(
            read.header.flags & definition_flags::DAMAGE,
            definition_flags::DAMAGE
        );
        // Une section par part : le compte doit être celui des parts.
        let mut other = definition.clone();
        other
            .damage
            .as_mut()
            .unwrap()
            .parts
            .push(PartDamageDesc::NONE);
        assert_eq!(
            Definition::read_le(&octets(&other)),
            Err(DefnError::Field("parts"))
        );
        // Le node d'une zone est une référence NODE : le rang 1 est un clip.
        let mut other = definition.clone();
        other.damage.as_mut().unwrap().zones[0].node = 1;
        assert_eq!(
            Definition::read_le(&octets(&other)),
            Err(DefnError::Field("zones.node"))
        );
        // Un octet de plus, ou de moins, après la section.
        let mut longer = bytes.clone();
        longer.push(0);
        assert_eq!(Definition::read_le(&longer), Err(DefnError::Trailing));
        assert_eq!(
            Definition::read_le(&bytes[..bytes.len() - 1]),
            Err(DefnError::Truncated)
        );
    }

    #[test]
    fn le_refus_se_relit_a_l_identique_et_sa_disposition_est_figee() {
        let refusal = DefinitionRefusal {
            code: -7001,
            reference: 3,
            message: "aucun node de ce nom dans l'asset".to_owned(),
        };
        let mut bytes = Vec::new();
        refusal.write_le(&mut bytes);
        assert_eq!(&bytes[..4], &(-7001i32).to_le_bytes());
        assert_eq!(&bytes[4..8], &3u32.to_le_bytes());
        assert_eq!(&bytes[8..12], &1u32.to_le_bytes(), "une ligne");
        assert_eq!(DefinitionRefusal::read_le(&bytes), Some(refusal));
        assert_eq!(DefinitionRefusal::read_le(&bytes[..bytes.len() - 1]), None);
    }
}
