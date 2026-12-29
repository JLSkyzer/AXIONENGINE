//! Ce qui suit la tôle, et l'animation qui mène un joint : les sections de `DEFN` 16 (CAP-124, R-932, R-1053, R-1100, ADR-242).
//!
//! # La section `FOLLOW`
//!
//! Java a tranché le JSON (`deformation.follow`, schéma de definition 21) : les nodes que la tôle emporte — sockets, sièges,
//! vues, capteurs, roues, propulseurs, surfaces portantes, enveloppes, et ceux que la definition ajoute —, ce que la
//! déformation change à la conduite, et la traînée. Le natif ne juge que la forme.
//!
//! ```text
//! en-tête   16 o : nodes u16 (0 à MAX_FOLLOW_NODES) ; drapeaux u16 ; gain de traînée f32 ; plafond de traînée f32 ;
//!                  4 octets à zéro
//! node       4 o : rang de la référence u32, de catégorie NODE ou SOCKET
//! ```
//!
//! # La section `JOINT_DRIVES`
//!
//! R-932 : l'animation qui mène le moteur d'un joint. Java nomme les joints menés ; le natif lit la pose du node de chacun
//! dans le clip qui joue et la pose comme cible du moteur.
//!
//! ```text
//! en-tête    4 o : entrées u16 (1 à MAX_JOINT_DRIVES) ; 2 octets à zéro
//! entrée     4 o : rang du joint dans la definition u16 ; 2 octets à zéro
//! ```

use super::definition::DefnError;

/// Nodes que la tôle emporte, au plus.
pub const MAX_FOLLOW_NODES: usize = 256;

/// Joints qu'une animation mène, au plus.
pub const MAX_JOINT_DRIVES: usize = 128;

/// Le plus grand gain de traînée : une fraction de `Cd·A` par mètre de déplacement plastique moyen. Un mètre d'enfoncement
/// moyen qui quintuple la traînée est déjà une carrosserie détruite.
pub const MAX_DRAG_GAIN: f32 = 5.0;

/// La plus grande hausse de traînée qu'une definition borne, en fraction de `Cd·A` : au-delà, le véhicule n'est plus un
/// véhicule.
pub const MAX_DRAG_RISE: f32 = 4.0;

/// Drapeaux de [`FollowDesc`].
pub mod follow_flags {
    /// L'ancrage de chaque roue suit sa tôle, et la roue se grippe au-delà du désalignement toléré (R-1053).
    pub const WHEELS: u16 = 1 << 0;
    /// Le point de poussée de chaque propulseur suit sa tôle.
    pub const THRUSTERS: u16 = 1 << 1;
    /// Le point de chaque surface portante suit sa tôle.
    pub const SURFACES: u16 = 1 << 2;
    /// La déformation augmente la traînée du véhicule (R-1100).
    pub const DRAG: u16 = 1 << 3;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = WHEELS | THRUSTERS | SURFACES | DRAG;
}

/// La section `FOLLOW` : les nodes qui suivent, et ce que leur déplacement change à la conduite.
#[derive(Debug, Clone, PartialEq)]
pub struct FollowDesc {
    /// Drapeaux, voir [`follow_flags`].
    pub flags: u16,
    /// Hausse de `Cd·A`, en fraction, par mètre de déplacement plastique moyen des tôles suivies ; ignoré sans `DRAG`.
    pub drag_gain: f32,
    /// Hausse de `Cd·A` au plus, en fraction ; ignoré sans `DRAG`.
    pub drag_max: f32,
    /// Rang de la référence de chaque node qui suit.
    pub nodes: Vec<u32>,
}

impl FollowDesc {
    /// Taille de l'en-tête, en octets.
    pub const HEADER_BYTES: usize = 16;

    /// Taille d'un node, en octets.
    pub const NODE_BYTES: usize = 4;

    /// Taille de la section, en octets.
    #[must_use]
    pub fn wire_bytes(&self) -> usize {
        Self::HEADER_BYTES + self.nodes.len() * Self::NODE_BYTES
    }

    /// Écrit la section en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&(self.nodes.len() as u16).to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.drag_gain.to_le_bytes());
        out.extend_from_slice(&self.drag_max.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for node in &self.nodes {
            out.extend_from_slice(&node.to_le_bytes());
        }
    }

    /// Lit la section au début de `bytes` ; rend aussi sa taille. `is_node` dit si un rang de référence est un node, ou un
    /// socket.
    ///
    /// # Errors
    ///
    /// [`DefnError`], au premier écart : octets trop courts, drapeau inconnu, gain ou plafond hors de leur domaine, rang qui
    /// n'est pas un node, même node deux fois.
    pub fn read_le(
        bytes: &[u8],
        is_node: impl Fn(u32) -> bool,
    ) -> Result<(Self, usize), DefnError> {
        let head = bytes
            .get(..Self::HEADER_BYTES)
            .ok_or(DefnError::Truncated)?;
        let count = usize::from(u16::from_le_bytes([head[0], head[1]]));
        let flags = u16::from_le_bytes([head[2], head[3]]);
        let f32_at = |at: usize| f32::from_le_bytes(head[at..at + 4].try_into().expect("borne"));
        let (drag_gain, drag_max) = (f32_at(4), f32_at(8));
        if head[12..16] != [0; 4] {
            return Err(DefnError::Field("follow.reserved"));
        }
        if count > MAX_FOLLOW_NODES {
            return Err(DefnError::Field("follow.nodes"));
        }
        if flags & !follow_flags::ALL != 0 {
            return Err(DefnError::Field("follow.flags"));
        }
        if !(0.0..=MAX_DRAG_GAIN).contains(&drag_gain) {
            return Err(DefnError::Field("follow.drag_gain"));
        }
        if !(0.0..=MAX_DRAG_RISE).contains(&drag_max) {
            return Err(DefnError::Field("follow.drag_max"));
        }
        let size = Self::HEADER_BYTES + count * Self::NODE_BYTES;
        let body = bytes
            .get(Self::HEADER_BYTES..size)
            .ok_or(DefnError::Truncated)?;
        let mut nodes: Vec<u32> = Vec::with_capacity(count);
        for chunk in body.chunks_exact(Self::NODE_BYTES) {
            let node = u32::from_le_bytes(chunk.try_into().expect("borne"));
            if !is_node(node) {
                return Err(DefnError::Field("follow.nodes"));
            }
            if nodes.contains(&node) {
                return Err(DefnError::Field("follow.nodes"));
            }
            nodes.push(node);
        }
        Ok((
            Self {
                flags,
                drag_gain,
                drag_max,
                nodes,
            },
            size,
        ))
    }
}

/// La section `JOINT_DRIVES` : les joints dont le moteur suit l'animation (R-932).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct JointDrivesDesc {
    /// Rang, dans la definition, de chaque joint mené.
    pub joints: Vec<u16>,
}

impl JointDrivesDesc {
    /// Taille de l'en-tête, en octets.
    pub const HEADER_BYTES: usize = 4;

    /// Taille d'une entrée, en octets.
    pub const ENTRY_BYTES: usize = 4;

    /// Taille de la section, en octets.
    #[must_use]
    pub fn wire_bytes(&self) -> usize {
        Self::HEADER_BYTES + self.joints.len() * Self::ENTRY_BYTES
    }

    /// Écrit la section en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&(self.joints.len() as u16).to_le_bytes());
        out.extend_from_slice(&[0u8; 2]);
        for joint in &self.joints {
            out.extend_from_slice(&joint.to_le_bytes());
            out.extend_from_slice(&[0u8; 2]);
        }
    }

    /// Lit la section au début de `bytes` ; rend aussi sa taille. `joint_count` est le nombre de joints de la definition.
    ///
    /// # Errors
    ///
    /// [`DefnError`], au premier écart : octets trop courts, aucun joint ou trop, rang hors de la definition, même joint deux
    /// fois, octets réservés non nuls.
    pub fn read_le(bytes: &[u8], joint_count: usize) -> Result<(Self, usize), DefnError> {
        let head = bytes
            .get(..Self::HEADER_BYTES)
            .ok_or(DefnError::Truncated)?;
        let count = usize::from(u16::from_le_bytes([head[0], head[1]]));
        if head[2..4] != [0, 0] {
            return Err(DefnError::Field("joint_drives.reserved"));
        }
        if count == 0 || count > MAX_JOINT_DRIVES {
            return Err(DefnError::Field("joint_drives"));
        }
        let size = Self::HEADER_BYTES + count * Self::ENTRY_BYTES;
        let body = bytes
            .get(Self::HEADER_BYTES..size)
            .ok_or(DefnError::Truncated)?;
        let mut joints: Vec<u16> = Vec::with_capacity(count);
        for chunk in body.chunks_exact(Self::ENTRY_BYTES) {
            if chunk[2..4] != [0, 0] {
                return Err(DefnError::Field("joint_drives.reserved"));
            }
            let joint = u16::from_le_bytes([chunk[0], chunk[1]]);
            if usize::from(joint) >= joint_count || joints.contains(&joint) {
                return Err(DefnError::Field("joint_drives.joint"));
            }
            joints.push(joint);
        }
        Ok((Self { joints }, size))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn follow() -> FollowDesc {
        FollowDesc {
            flags: follow_flags::WHEELS | follow_flags::DRAG,
            drag_gain: 0.5,
            drag_max: 1.0,
            nodes: vec![3, 1, 7],
        }
    }

    fn encoded(desc: &FollowDesc) -> Vec<u8> {
        let mut out = Vec::new();
        desc.write_le(&mut out);
        out
    }

    /// T-1480 — la section `FOLLOW` fait l'aller-retour, à l'octet près, et dit sa taille.
    #[test]
    fn t1480_la_section_follow_fait_l_aller_retour() {
        let desc = follow();
        let bytes = encoded(&desc);
        assert_eq!(bytes.len(), desc.wire_bytes());
        assert_eq!(
            bytes.len(),
            FollowDesc::HEADER_BYTES + 3 * FollowDesc::NODE_BYTES
        );
        let mut padded = bytes.clone();
        padded.extend_from_slice(&[9, 9]);
        let (back, size) = FollowDesc::read_le(&padded, |_| true).expect("lue");
        assert_eq!(back, desc);
        assert_eq!(size, bytes.len());
    }

    /// T-1481 — chaque écart de forme de `FOLLOW` est refusé, et nommé.
    #[test]
    fn t1481_la_section_follow_refuse_ce_qui_est_hors_de_son_domaine() {
        let good = encoded(&follow());
        let bad = |edit: &dyn Fn(&mut Vec<u8>)| {
            let mut bytes = good.clone();
            edit(&mut bytes);
            FollowDesc::read_le(&bytes, |node| node < 8).expect_err("refusée")
        };
        assert_eq!(
            bad(&|b| b[2] = 0x10),
            DefnError::Field("follow.flags"),
            "drapeau inconnu"
        );
        assert_eq!(
            bad(&|b| b[4..8].copy_from_slice(&f32::NAN.to_le_bytes())),
            DefnError::Field("follow.drag_gain")
        );
        assert_eq!(
            bad(&|b| b[4..8].copy_from_slice(&(MAX_DRAG_GAIN + 0.5).to_le_bytes())),
            DefnError::Field("follow.drag_gain")
        );
        assert_eq!(
            bad(&|b| b[8..12].copy_from_slice(&(-0.1f32).to_le_bytes())),
            DefnError::Field("follow.drag_max")
        );
        assert_eq!(
            bad(&|b| b[8..12].copy_from_slice(&(MAX_DRAG_RISE + 0.5).to_le_bytes())),
            DefnError::Field("follow.drag_max")
        );
        assert_eq!(bad(&|b| b[12] = 1), DefnError::Field("follow.reserved"));
        assert_eq!(
            bad(&|b| b[16..20].copy_from_slice(&9u32.to_le_bytes())),
            DefnError::Field("follow.nodes"),
            "une référence qui n'est pas un node"
        );
        assert_eq!(
            bad(&|b| b[20..24].copy_from_slice(&3u32.to_le_bytes())),
            DefnError::Field("follow.nodes"),
            "le même node deux fois"
        );
        assert_eq!(bad(&|b| b.truncate(b.len() - 1)), DefnError::Truncated);
        assert_eq!(bad(&|b| b.truncate(3)), DefnError::Truncated);
        let many = FollowDesc {
            nodes: (0..=MAX_FOLLOW_NODES as u32).collect(),
            ..follow()
        };
        assert_eq!(
            FollowDesc::read_le(&encoded(&many), |_| true).expect_err("trop"),
            DefnError::Field("follow.nodes")
        );
    }

    /// T-1482 — `FOLLOW` accepte ses bornes, et une section sans node.
    #[test]
    fn t1482_la_section_follow_accepte_ses_bornes() {
        let edge = FollowDesc {
            flags: follow_flags::ALL,
            drag_gain: MAX_DRAG_GAIN,
            drag_max: MAX_DRAG_RISE,
            nodes: (0..MAX_FOLLOW_NODES as u32).collect(),
        };
        let (back, _) = FollowDesc::read_le(&encoded(&edge), |_| true).expect("aux bornes");
        assert_eq!(back, edge);
        let none = FollowDesc {
            flags: 0,
            drag_gain: 0.0,
            drag_max: 0.0,
            nodes: Vec::new(),
        };
        let (back, size) = FollowDesc::read_le(&encoded(&none), |_| false).expect("sans node");
        assert_eq!((back, size), (none, FollowDesc::HEADER_BYTES));
    }

    /// T-1483 — la section `JOINT_DRIVES` fait l'aller-retour et refuse ce qui n'est pas un joint de la definition.
    #[test]
    fn t1483_la_section_joint_drives_fait_l_aller_retour_et_refuse_l_etranger() {
        let desc = JointDrivesDesc { joints: vec![2, 0] };
        let mut bytes = Vec::new();
        desc.write_le(&mut bytes);
        assert_eq!(bytes.len(), desc.wire_bytes());
        let (back, size) = JointDrivesDesc::read_le(&bytes, 3).expect("lue");
        assert_eq!((back, size), (desc, bytes.len()));
        let refuse = |edit: &dyn Fn(&mut Vec<u8>), joints| {
            let mut changed = bytes.clone();
            edit(&mut changed);
            JointDrivesDesc::read_le(&changed, joints).expect_err("refusée")
        };
        assert_eq!(refuse(&|_| {}, 2), DefnError::Field("joint_drives.joint"));
        assert_eq!(
            refuse(&|b| b[4..6].copy_from_slice(&0u16.to_le_bytes()), 3),
            DefnError::Field("joint_drives.joint"),
            "le même joint deux fois"
        );
        assert_eq!(
            refuse(&|b| b[0..2].copy_from_slice(&0u16.to_le_bytes()), 3),
            DefnError::Field("joint_drives")
        );
        assert_eq!(
            refuse(&|b| b[2] = 1, 3),
            DefnError::Field("joint_drives.reserved")
        );
        assert_eq!(
            refuse(&|b| b[6] = 1, 3),
            DefnError::Field("joint_drives.reserved")
        );
        assert_eq!(refuse(&|b| b.truncate(7), 3), DefnError::Truncated);
        let mut huge = vec![0u8; JointDrivesDesc::HEADER_BYTES];
        huge[..2].copy_from_slice(&((MAX_JOINT_DRIVES + 1) as u16).to_le_bytes());
        assert_eq!(
            JointDrivesDesc::read_le(&huge, 1000).expect_err("trop"),
            DefnError::Field("joint_drives")
        );
    }
}
