//! Les joints d'une assembly (C-34, ADR-151 D3, D7).
//!
//! Un [`JointDesc`] par joint suit les corps dans le payload de `CREATE_ASSEMBLY` : Java le
//! transcrit de la definition (schéma 2), le natif en fait un joint de rapier. Les points des
//! courbes de grippage suivent les joints, en annexe, `[f32; 2]` par point.
//!
//! Unités de R-102 : blocs = mètres, radians, newtons, newtons-mètres, joules. `anchor` et `axis`
//! sont dans le repère du node `b_node`, à la pose de repos de l'asset.

/// Types de joint de la fiche 5.26, champ `kind` de [`JointDesc`].
pub mod joint_kind {
    /// Aucun degré de liberté.
    pub const FIXED: u8 = 0;
    /// Une rotation autour de `axis`.
    pub const REVOLUTE: u8 = 1;
    /// Une translation le long de `axis`.
    pub const PRISMATIC: u8 = 2;
    /// Trois rotations autour de l'ancrage.
    pub const SPHERICAL: u8 = 3;
    /// Six axes réglés un à un (`axes`, `axis_limits`).
    pub const GENERIC: u8 = 4;
    /// Une distance maximale entre les ancrages (`max_length`).
    pub const ROPE: u8 = 5;
    /// Un ressort amorti vers une longueur de repos (`rest_length`, `stiffness`, `damping`).
    pub const SPRING: u8 = 6;
}

/// Types de couplage (ADR-188 D1), champ `kind` de [`CouplingDesc`].
pub mod coupling_kind {
    /// Deux rotations : `ω_b = −rapport × ω_a`.
    pub const GEAR: u8 = 0;
    /// Une rotation puis une translation : `v_b = rapport × ω_a`.
    pub const RACK: u8 = 1;
}

/// Le plus de couplages qu'une assembly déclare (ADR-188 D2).
pub const MAX_COUPLINGS: usize = 16;

/// Le rapport d'un couplage, en valeur absolue : au plus et au moins (ADR-188 D4).
pub const COUPLING_RATIO_MIN: f32 = 1.0e-3;
/// Voir [`COUPLING_RATIO_MIN`].
pub const COUPLING_RATIO_MAX: f32 = 1.0e3;

/// Un couplage entre deux joints de la definition (ADR-188 D1, D3).
///
/// **Disposition figée** : 16 octets, alignement 4 — `kind` `u8`, `flags` `u8`, rang du joint `a` `u16`, rang du joint
/// `b` `u16`, un réservé `u16`, `ratio` `f32`, un réservé `u32`. Les réservés valent zéro, `flags` aussi (aucun drapeau
/// n'est défini). Le test de disposition la verrouille.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CouplingDesc {
    /// Type, voir [`coupling_kind`].
    pub kind: u8,
    /// Drapeaux : aucun n'est défini.
    pub flags: u8,
    /// Rang, parmi les joints de la definition, du premier joint : une rotation.
    pub joint_a: u16,
    /// Rang du second : une rotation (`GEAR`) ou une translation (`RACK`).
    pub joint_b: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
    /// Le rapport ; son signe dit le sens.
    pub ratio: f32,
    /// Réservé, à zéro.
    pub reserved_tail: u32,
}

impl CouplingDesc {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;

    /// Écrit le couplage en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.push(self.kind);
        out.push(self.flags);
        out.extend_from_slice(&self.joint_a.to_le_bytes());
        out.extend_from_slice(&self.joint_b.to_le_bytes());
        out.extend_from_slice(&self.reserved.to_le_bytes());
        out.extend_from_slice(&self.ratio.to_le_bytes());
        out.extend_from_slice(&self.reserved_tail.to_le_bytes());
    }

    /// Lit un couplage au début de `bytes` ; `None` s'il est tronqué.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u16_at = |at: usize| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
        Some(Self {
            kind: bytes[0],
            flags: bytes[1],
            joint_a: u16_at(2),
            joint_b: u16_at(4),
            reserved: u16_at(6),
            ratio: f32::from_le_bytes(bytes[8..12].try_into().expect("borne")),
            reserved_tail: u32::from_le_bytes(bytes[12..16].try_into().expect("borne")),
        })
    }

    /// Vérifie ce qu'un couplage venu de Java doit tenir, contre les joints de la definition ; rend le nom du premier
    /// champ fautif.
    ///
    /// # Errors
    ///
    /// Le nom du champ : type ou drapeau inconnu, réservé non nul, rang de joint hors de la table, les deux bouts au
    /// même joint, types de joints qui ne vont pas avec celui du couplage (`GEAR` : deux rotations ; `RACK` : une
    /// rotation puis une translation), rapport nul, non fini ou hors de 0,001 à 1000 en valeur absolue.
    pub fn validate(&self, joints: &[JointDesc]) -> Result<(), &'static str> {
        if self.flags != 0 {
            return Err("couplings.flags");
        }
        if self.reserved != 0 || self.reserved_tail != 0 {
            return Err("couplings.reserved");
        }
        let (Some(a), Some(b)) = (
            joints.get(usize::from(self.joint_a)),
            joints.get(usize::from(self.joint_b)),
        ) else {
            return Err("couplings.joint");
        };
        if self.joint_a == self.joint_b {
            return Err("couplings.joint");
        }
        let compatible = match self.kind {
            coupling_kind::GEAR => a.kind == joint_kind::REVOLUTE && b.kind == joint_kind::REVOLUTE,
            coupling_kind::RACK => {
                a.kind == joint_kind::REVOLUTE && b.kind == joint_kind::PRISMATIC
            }
            _ => return Err("couplings.kind"),
        };
        if !compatible {
            return Err("couplings.joint");
        }
        if !self.ratio.is_finite()
            || !(COUPLING_RATIO_MIN..=COUPLING_RATIO_MAX).contains(&self.ratio.abs())
        {
            return Err("couplings.ratio");
        }
        Ok(())
    }
}

/// Drapeaux de [`JointDesc`], champ `flags` : ce que la definition déclare.
pub mod joint_flags {
    /// `limits` porte la plage de l'axe libre (`revolute`, `prismatic`).
    pub const LIMITS: u8 = 1 << 0;
    /// Un moteur en vitesse : `motor_speed`, plafonné par `motor_max_force`.
    pub const MOTOR_VELOCITY: u8 = 1 << 1;
    /// Un servo en position : `motor_target`, `motor_stiffness`, `motor_damping`, plafonné par
    /// `motor_max_force`.
    pub const MOTOR_POSITION: u8 = 1 << 2;
    /// Une friction interne, `friction`.
    pub const FRICTION: u8 = 1 << 3;
    /// Un grippage : sa courbe (`jam_first`, `jam_count`) et `jam_friction`.
    pub const JAM: u8 = 1 << 4;
    /// Les deux corps du joint se touchent (`collide`).
    pub const COLLIDE: u8 = 1 << 5;
    /// Tous les drapeaux connus.
    pub const ALL: u8 = LIMITS | MOTOR_VELOCITY | MOTOR_POSITION | FRICTION | JAM | COLLIDE;
}

/// Modes d'un axe de `generic`, champ `axes` de [`JointDesc`].
pub mod joint_axis_mode {
    /// L'axe est bloqué.
    pub const LOCKED: u8 = 0;
    /// L'axe est libre.
    pub const FREE: u8 = 1;
    /// L'axe est libre dans la plage de `axis_limits`.
    pub const LIMITED: u8 = 2;
}

/// Un joint d'une assembly (C-34, ADR-151 D7).
///
/// **Disposition figée** : 160 octets, alignement 4. Le test de disposition la verrouille. Un
/// réglage que la definition ne déclare pas n'agit pas : son drapeau est absent, ou, pour les
/// seuils de rupture, il vaut `+inf`.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JointDesc {
    /// Type, voir [`joint_kind`].
    pub kind: u8,
    /// Drapeaux, voir [`joint_flags`].
    pub flags: u8,
    /// Rang du corps `a` parmi les corps de `CREATE_ASSEMBLY`.
    pub body_a: u16,
    /// Rang du corps `b`, celui dont `b_node` est la racine.
    pub body_b: u16,
    /// Modes des six axes de `generic` (x, y, z linéaires, puis x, y, z angulaires), voir
    /// [`joint_axis_mode`] ; nuls pour un autre type.
    pub axes: [u8; 6],
    /// Node `b_node` : son repère porte `anchor` et `axis`.
    pub b_node: u32,
    /// Ancrage, dans le repère de `b_node`, en blocs.
    pub anchor: [f32; 3],
    /// Axe, dans le repère de `b_node`, normalisé (`revolute`, `prismatic`).
    pub axis: [f32; 3],
    /// Plage de l'axe libre, en radians ou en blocs, si [`joint_flags::LIMITS`].
    pub limits: [f32; 2],
    /// Vitesse cible du moteur, en rad/s ou en blocs/s.
    pub motor_speed: f32,
    /// Position cible du servo, en radians ou en blocs.
    pub motor_target: f32,
    /// Raideur du servo.
    pub motor_stiffness: f32,
    /// Amortissement du servo.
    pub motor_damping: f32,
    /// Force ou couple maximal du moteur ; `+inf` s'il n'est pas déclaré.
    pub motor_max_force: f32,
    /// Friction interne, en newtons ou en newtons-mètres, si [`joint_flags::FRICTION`].
    pub friction: f32,
    /// Force de rupture, en newtons ; `+inf` : aucune.
    pub break_force: f32,
    /// Couple de rupture, en newtons-mètres ; `+inf` : aucun.
    pub break_torque: f32,
    /// Énergie de rupture, en joules, absorbée sur un tick (D5) ; `+inf` : aucune.
    pub break_energy: f32,
    /// Friction interne atteinte quand la plage restante du grippage tombe à 0 (D6).
    pub jam_friction: f32,
    /// Premier point de la courbe de grippage dans l'annexe, si [`joint_flags::JAM`].
    pub jam_first: u32,
    /// Nombre de points de la courbe de grippage.
    pub jam_count: u32,
    /// Plages des six axes de `generic`, pour ceux en [`joint_axis_mode::LIMITED`].
    pub axis_limits: [[f32; 2]; 6],
    /// Distance maximale entre les ancrages (`rope`), en blocs.
    pub max_length: f32,
    /// Longueur de repos (`spring`), en blocs.
    pub rest_length: f32,
    /// Raideur du ressort (`spring`), en N/bloc.
    pub stiffness: f32,
    /// Amortissement du ressort (`spring`), en N·s/bloc.
    pub damping: f32,
}

impl JointDesc {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 160;

    /// Taille d'un point de courbe de grippage dans l'annexe, en octets.
    pub const JAM_POINT_BYTES: usize = 8;

    /// Écrit le joint en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.push(self.kind);
        out.push(self.flags);
        out.extend_from_slice(&self.body_a.to_le_bytes());
        out.extend_from_slice(&self.body_b.to_le_bytes());
        out.extend_from_slice(&self.axes);
        out.extend_from_slice(&self.b_node.to_le_bytes());
        let settings = [
            self.motor_speed,
            self.motor_target,
            self.motor_stiffness,
            self.motor_damping,
            self.motor_max_force,
            self.friction,
            self.break_force,
            self.break_torque,
            self.break_energy,
            self.jam_friction,
        ];
        let floats = self
            .anchor
            .iter()
            .chain(&self.axis)
            .chain(&self.limits)
            .chain(&settings);
        for value in floats {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.jam_first.to_le_bytes());
        out.extend_from_slice(&self.jam_count.to_le_bytes());
        let lengths = [
            self.max_length,
            self.rest_length,
            self.stiffness,
            self.damping,
        ];
        for value in self.axis_limits.iter().flatten().chain(&lengths) {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }

    /// Lit un joint au début de `bytes` ; `None` s'il est tronqué.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u16_at = |at: usize| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let mut axis_limits = [[0.0; 2]; 6];
        for (rank, limits) in axis_limits.iter_mut().enumerate() {
            *limits = [f32_at(96 + rank * 8), f32_at(100 + rank * 8)];
        }
        Some(Self {
            kind: bytes[0],
            flags: bytes[1],
            body_a: u16_at(2),
            body_b: u16_at(4),
            axes: bytes[6..12].try_into().expect("borne"),
            b_node: u32_at(12),
            anchor: [f32_at(16), f32_at(20), f32_at(24)],
            axis: [f32_at(28), f32_at(32), f32_at(36)],
            limits: [f32_at(40), f32_at(44)],
            motor_speed: f32_at(48),
            motor_target: f32_at(52),
            motor_stiffness: f32_at(56),
            motor_damping: f32_at(60),
            motor_max_force: f32_at(64),
            friction: f32_at(68),
            break_force: f32_at(72),
            break_torque: f32_at(76),
            break_energy: f32_at(80),
            jam_friction: f32_at(84),
            jam_first: u32_at(88),
            jam_count: u32_at(92),
            axis_limits,
            max_length: f32_at(144),
            rest_length: f32_at(148),
            stiffness: f32_at(152),
            damping: f32_at(156),
        })
    }

    /// Vérifie ce qu'un joint venu de Java doit tenir ; rend le nom du premier champ fautif.
    ///
    /// # Errors
    ///
    /// Le nom du champ : type ou drapeau inconnu, mode d'axe inconnu, valeur non finie, limites
    /// croisées, axe nul, deux moteurs, longueur ou réglage négatif, seuil nul ou négatif.
    pub fn validate(&self) -> Result<(), &'static str> {
        if self.kind > joint_kind::SPRING {
            return Err("kind");
        }
        if self.flags & !joint_flags::ALL != 0 {
            return Err("flags");
        }
        if self
            .axes
            .iter()
            .any(|mode| *mode > joint_axis_mode::LIMITED)
        {
            return Err("axes");
        }
        let finite = |values: &[f32]| values.iter().all(|value| value.is_finite());
        if !finite(&self.anchor) {
            return Err("anchor");
        }
        if !finite(&self.axis) {
            return Err("axis");
        }
        if matches!(self.kind, joint_kind::REVOLUTE | joint_kind::PRISMATIC)
            && self.axis.iter().map(|c| c * c).sum::<f32>() <= f32::EPSILON
        {
            return Err("axis");
        }
        if self.flags & joint_flags::LIMITS != 0
            && !(finite(&self.limits) && self.limits[0] <= self.limits[1])
        {
            return Err("limits");
        }
        let non_negative = |value: f32| value.is_finite() && value >= 0.0;
        if !(self.motor_speed.is_finite()
            && self.motor_target.is_finite()
            && non_negative(self.motor_stiffness)
            && non_negative(self.motor_damping)
            && !self.motor_max_force.is_nan()
            && self.motor_max_force >= 0.0)
        {
            return Err("motor");
        }
        // Un moteur est en vitesse ou en position, pas les deux (D3).
        let motors = joint_flags::MOTOR_VELOCITY | joint_flags::MOTOR_POSITION;
        if self.flags & motors == motors {
            return Err("motor");
        }
        if !non_negative(self.friction) || !non_negative(self.jam_friction) {
            return Err("friction");
        }
        let threshold = |value: f32| !value.is_nan() && value > 0.0;
        if !(threshold(self.break_force)
            && threshold(self.break_torque)
            && threshold(self.break_energy))
        {
            return Err("break");
        }
        if self
            .axis_limits
            .iter()
            .zip(&self.axes)
            .any(|(limits, mode)| {
                *mode == joint_axis_mode::LIMITED && !(finite(limits) && limits[0] <= limits[1])
            })
        {
            return Err("axis_limits");
        }
        if !(non_negative(self.max_length)
            && non_negative(self.rest_length)
            && non_negative(self.stiffness)
            && non_negative(self.damping))
        {
            return Err("length");
        }
        Ok(())
    }
}

/// Drapeaux de [`JointState`], champ `flags`.
pub mod joint_state_flags {
    /// Le joint est rompu (D5).
    pub const BROKEN: u16 = 1 << 0;
    /// Le joint est grippé : il lui reste moins que toute sa plage (D6).
    pub const JAMMED: u16 = 1 << 1;
    /// Son moteur suit une consigne (ADR-216) : [`super::JointState::motor_position`] dit où elle en est.
    pub const DRIVEN: u16 = 1 << 2;
}

/// L'état d'un joint, dans `SIM_OUT` après les emprises des corps (ADR-151 D7).
///
/// **Disposition figée** : 40 octets, alignement 4 (24 jusqu'au schéma 12 de `SIM_OUT` ; ADR-204 D5 y ajoute la
/// position et la vitesse du joint, 32 octets jusqu'au schéma 15 ; ADR-216 y ajoute la position du moteur commandé). Un enregistrement par joint d'une assembly
/// dont un corps est éveillé, rompu compris. Dans `SIM_OUT`, ils suivent les emprises des corps,
/// précédés de leur nombre (`u32`) et de 4 octets réservés ([`JointState::write_section`]).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JointState {
    /// L'assembly du joint.
    pub handle: super::handle::Handle,
    /// Son rang dans la definition.
    pub index: u16,
    /// Voir [`joint_state_flags`].
    pub flags: u16,
    /// Fraction de sa plage qui lui reste : 1 libre, 0 bloqué.
    pub fraction: f32,
    /// Force qu'il transmet, en newtons, au dernier sous-pas.
    pub force: f32,
    /// Couple qu'il transmet autour de son ancrage, en newtons-mètres, au dernier sous-pas.
    pub torque: f32,
    /// Sa position (ADR-204 D5) : `revolute`, angle de son second repère autour de l'axe X du premier, depuis la pose
    /// de la definition, en radians dans ]−π ; π] ; `prismatic`, déplacement le long de cet axe, en blocs ; `rope` et
    /// `spring`, distance des ancrages, en blocs ; `spherical` et `generic`, angle de la rotation relative, dans [0 ; π] ;
    /// `fixed`, 0.
    pub position: f32,
    /// Sa dérivée (ADR-204 D5) : signée pour `revolute`, `prismatic`, `rope` et `spring`, en rad/s ou blocs/s ; norme de
    /// la vitesse angulaire relative pour `spherical` et `generic` ; 0 pour `fixed`.
    pub velocity: f32,
    /// Avec [`joint_state_flags::DRIVEN`] (ADR-216 D4), la rampe d'un servo ou la position qu'un moteur à vitesse nulle
    /// tient, en radians ou en blocs : ce que la sauvegarde garde. 0 sinon.
    pub motor_position: f32,
    /// Réservé, à zéro : les enregistrements restent alignés sur 8.
    pub reserved: u32,
}

impl JointState {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 40;

    /// Taille de l'en-tête de la section des joints dans `SIM_OUT` : leur nombre et 4 octets
    /// réservés, pour garder les enregistrements alignés sur 8.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit la section des joints de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets
    /// réservés, puis chacun d'eux.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` joints.
    pub fn write_section(joints: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(joints.len()).expect("au plus u32::MAX joints");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for joint in joints {
            joint.write_le(out);
        }
    }

    /// Lit la section des joints au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }

    /// Écrit l'état en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.fraction.to_le_bytes());
        out.extend_from_slice(&self.force.to_le_bytes());
        out.extend_from_slice(&self.torque.to_le_bytes());
        out.extend_from_slice(&self.position.to_le_bytes());
        out.extend_from_slice(&self.velocity.to_le_bytes());
        out.extend_from_slice(&self.motor_position.to_le_bytes());
        out.extend_from_slice(&self.reserved.to_le_bytes());
    }

    /// Lit un état au début de `bytes` ; `None` s'il est tronqué.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u16_at = |at: usize| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16_at(8),
            flags: u16_at(10),
            fraction: f32_at(12),
            force: f32_at(16),
            torque: f32_at(20),
            position: f32_at(24),
            velocity: f32_at(28),
            motor_position: f32_at(32),
            reserved: u32_at(36),
        })
    }
}

/// Drapeaux de [`CouplingState`], champ `flags`.
pub mod coupling_state_flags {
    /// Le couplage est rompu : l'un de ses joints l'est, ou a disparu (ADR-188 D2).
    pub const BROKEN: u16 = 1 << 0;
}

/// Ce que le dernier sous-pas a vu d'un couplage (ADR-201 D2), dans `SIM_OUT` après les attaches (schéma 11) : ce que
/// `/axion couplings` montre.
///
/// **Disposition figée** : 24 octets, alignement 4. Un enregistrement par couplage d'une assembly dont un corps est éveillé,
/// dans l'ordre de leur création, précédés de leur nombre (`u32`) et de 4 octets réservés
/// ([`CouplingState::write_section`]).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CouplingState {
    /// L'assembly du couplage.
    pub handle: super::handle::Handle,
    /// Son rang dans la definition.
    pub index: u16,
    /// Voir [`coupling_state_flags`].
    pub flags: u16,
    /// Le rapport en vigueur, signé : celui de la fiche, ou celui qu'une instance a réglé (ADR-188 D5).
    pub ratio: f32,
    /// L'écart de vitesse des deux joints à leur rapport, en rad/s ou en blocs/s, à la fin du pas : le solveur le tient
    /// avec les joints (ADR-203), il n'y reste que ce que les contacts, résolus après, y ont mis.
    pub velocity_error: f32,
    /// L'écart de position que la correction de dérive ramène, en radians ou en blocs.
    pub position_error: f32,
}

impl CouplingState {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;

    /// Taille de l'en-tête de la section : le nombre de couplages et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit la section des couplages de `SIM_OUT` à la fin de `out`.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` couplages.
    pub fn write_section(couplings: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(couplings.len()).expect("au plus u32::MAX couplages");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for coupling in couplings {
            coupling.write_le(out);
        }
    }

    /// Lit la section des couplages au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }

    /// Écrit l'état en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.ratio.to_le_bytes());
        out.extend_from_slice(&self.velocity_error.to_le_bytes());
        out.extend_from_slice(&self.position_error.to_le_bytes());
    }

    /// Lit un état au début de `bytes` ; `None` s'il est tronqué.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u16_at = |at: usize| u16::from_le_bytes([bytes[at], bytes[at + 1]]);
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16_at(8),
            flags: u16_at(10),
            ratio: f32_at(12),
            velocity_error: f32_at(16),
            position_error: f32_at(20),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use core::mem::{align_of, offset_of, size_of};

    #[test]
    fn adr201_d2_la_disposition_de_l_etat_d_un_couplage_est_figee() {
        assert_eq!(size_of::<CouplingState>(), CouplingState::BYTES);
        assert_eq!(align_of::<CouplingState>(), 4);
        assert_eq!(offset_of!(CouplingState, index), 8);
        assert_eq!(offset_of!(CouplingState, flags), 10);
        assert_eq!(offset_of!(CouplingState, ratio), 12);
        assert_eq!(offset_of!(CouplingState, velocity_error), 16);
        assert_eq!(offset_of!(CouplingState, position_error), 20);
        let etat = CouplingState {
            handle: super::super::handle::Handle::new(7, 3),
            index: 2,
            flags: coupling_state_flags::BROKEN,
            ratio: -2.5,
            velocity_error: 0.125,
            position_error: -0.0625,
        };
        let mut octets = Vec::new();
        etat.write_le(&mut octets);
        assert_eq!(octets.len(), CouplingState::BYTES);
        assert_eq!(&octets[12..16], &(-2.5f32).to_le_bytes());
        assert_eq!(CouplingState::read_le(&octets), Some(etat));
        assert_eq!(CouplingState::read_le(&octets[..23]), None);
        let mut section = Vec::new();
        CouplingState::write_section(&[etat, etat], &mut section);
        assert_eq!(
            section.len(),
            CouplingState::SECTION_HEADER_BYTES + 2 * CouplingState::BYTES
        );
        assert_eq!(
            CouplingState::read_section(&section),
            Some(vec![etat, etat])
        );
        assert_eq!(
            CouplingState::read_section(&section[..section.len() - 1]),
            None
        );
    }

    #[test]
    fn la_disposition_d_un_couplage_est_figee() {
        assert_eq!(size_of::<CouplingDesc>(), CouplingDesc::BYTES);
        assert_eq!(CouplingDesc::BYTES, 16);
        assert_eq!(align_of::<CouplingDesc>(), 4);
        assert_eq!(offset_of!(CouplingDesc, kind), 0);
        assert_eq!(offset_of!(CouplingDesc, flags), 1);
        assert_eq!(offset_of!(CouplingDesc, joint_a), 2);
        assert_eq!(offset_of!(CouplingDesc, joint_b), 4);
        assert_eq!(offset_of!(CouplingDesc, reserved), 6);
        assert_eq!(offset_of!(CouplingDesc, ratio), 8);
        assert_eq!(offset_of!(CouplingDesc, reserved_tail), 12);
        let couplage = CouplingDesc {
            kind: coupling_kind::RACK,
            flags: 0,
            joint_a: 3,
            joint_b: 7,
            reserved: 0,
            ratio: 0.25,
            reserved_tail: 0,
        };
        let mut octets = Vec::new();
        couplage.write_le(&mut octets);
        assert_eq!(octets.len(), CouplingDesc::BYTES);
        assert_eq!(CouplingDesc::read_le(&octets), Some(couplage));
        assert_eq!(CouplingDesc::read_le(&octets[..15]), None, "tronqué");
    }

    /// Une charnière de porte : limites, servo, friction, seuils et grippage.
    fn charniere() -> JointDesc {
        JointDesc {
            kind: joint_kind::REVOLUTE,
            flags: joint_flags::LIMITS
                | joint_flags::MOTOR_POSITION
                | joint_flags::FRICTION
                | joint_flags::JAM,
            body_a: 0,
            body_b: 1,
            axes: [0; 6],
            b_node: 4,
            anchor: [0.0, 0.0, 0.5],
            axis: [0.0, 1.0, 0.0],
            limits: [0.0, 1.6],
            motor_speed: 0.0,
            motor_target: 1.2,
            motor_stiffness: 50.0,
            motor_damping: 5.0,
            motor_max_force: 200.0,
            friction: 4.0,
            break_force: 8000.0,
            break_torque: f32::INFINITY,
            break_energy: 400.0,
            jam_friction: 60.0,
            jam_first: 0,
            jam_count: 3,
            axis_limits: [[0.0; 2]; 6],
            max_length: 0.0,
            rest_length: 0.0,
            stiffness: 0.0,
            damping: 0.0,
        }
    }

    #[test]
    fn joint_desc_disposition_figee() {
        assert_eq!(size_of::<JointDesc>(), JointDesc::BYTES);
        assert_eq!(align_of::<JointDesc>(), 4);
        assert_eq!(offset_of!(JointDesc, body_a), 2);
        assert_eq!(offset_of!(JointDesc, axes), 6);
        assert_eq!(offset_of!(JointDesc, b_node), 12);
        assert_eq!(offset_of!(JointDesc, anchor), 16);
        assert_eq!(offset_of!(JointDesc, axis), 28);
        assert_eq!(offset_of!(JointDesc, limits), 40);
        assert_eq!(offset_of!(JointDesc, motor_speed), 48);
        assert_eq!(offset_of!(JointDesc, friction), 68);
        assert_eq!(offset_of!(JointDesc, break_force), 72);
        assert_eq!(offset_of!(JointDesc, jam_friction), 84);
        assert_eq!(offset_of!(JointDesc, jam_first), 88);
        assert_eq!(offset_of!(JointDesc, axis_limits), 96);
        assert_eq!(offset_of!(JointDesc, max_length), 144);
        assert_eq!(offset_of!(JointDesc, damping), 156);
    }

    #[test]
    fn joint_desc_aller_retour() {
        let mut joint = charniere();
        joint.kind = joint_kind::GENERIC;
        joint.axes = [0, 0, 1, 2, 0, 0];
        joint.axis_limits[3] = [-0.1, 0.1];
        let mut bytes = Vec::new();
        joint.write_le(&mut bytes);
        assert_eq!(bytes.len(), JointDesc::BYTES);
        assert_eq!(JointDesc::read_le(&bytes), Some(joint));
        assert_eq!(JointDesc::read_le(&bytes[..JointDesc::BYTES - 1]), None);
    }

    #[test]
    fn joint_desc_valide_ses_champs() {
        assert_eq!(charniere().validate(), Ok(()));
        let faute = |change: fn(&mut JointDesc)| {
            let mut joint = charniere();
            change(&mut joint);
            joint.validate().unwrap_err()
        };
        assert_eq!(faute(|j| j.kind = 7), "kind");
        assert_eq!(faute(|j| j.flags = 1 << 7), "flags");
        assert_eq!(faute(|j| j.axes[2] = 3), "axes");
        assert_eq!(faute(|j| j.anchor[0] = f32::NAN), "anchor");
        assert_eq!(faute(|j| j.axis = [0.0; 3]), "axis");
        assert_eq!(faute(|j| j.limits = [1.0, 0.0]), "limits");
        assert_eq!(faute(|j| j.motor_stiffness = -1.0), "motor");
        assert_eq!(faute(|j| j.flags |= joint_flags::MOTOR_VELOCITY), "motor");
        assert_eq!(faute(|j| j.friction = -1.0), "friction");
        assert_eq!(faute(|j| j.break_force = 0.0), "break");
        assert_eq!(
            faute(|j| {
                j.axes[3] = joint_axis_mode::LIMITED;
                j.axis_limits[3] = [0.2, -0.2];
            }),
            "axis_limits"
        );
        assert_eq!(faute(|j| j.max_length = -1.0), "length");
        // Un axe nul ne compte que pour un type à axe.
        let mut rotule = charniere();
        rotule.kind = joint_kind::SPHERICAL;
        rotule.axis = [0.0; 3];
        assert_eq!(rotule.validate(), Ok(()));
    }

    #[test]
    fn joint_state_disposition_figee() {
        // ADR-151 D7, ADR-204 D5, ADR-216 : 40 octets, alignement 4, champ à champ ; l'aller-retour garde tout.
        assert_eq!(size_of::<JointState>(), JointState::BYTES);
        assert_eq!(align_of::<JointState>(), 4);
        assert_eq!(offset_of!(JointState, handle), 0);
        assert_eq!(offset_of!(JointState, index), 8);
        assert_eq!(offset_of!(JointState, flags), 10);
        assert_eq!(offset_of!(JointState, fraction), 12);
        assert_eq!(offset_of!(JointState, force), 16);
        assert_eq!(offset_of!(JointState, torque), 20);
        assert_eq!(offset_of!(JointState, position), 24);
        assert_eq!(offset_of!(JointState, velocity), 28);
        assert_eq!(offset_of!(JointState, motor_position), 32);
        let state = JointState {
            handle: crate::dm::handle::Handle::new(7, 2),
            index: 3,
            flags: joint_state_flags::JAMMED,
            fraction: 0.25,
            force: 640.5,
            torque: 12.0,
            position: -0.75,
            velocity: 2.5,
            motor_position: 0.5,
            reserved: 0,
        };
        let mut bytes = Vec::new();
        state.write_le(&mut bytes);
        assert_eq!(bytes.len(), JointState::BYTES);
        assert_eq!(bytes[24..28], (-0.75f32).to_le_bytes());
        assert_eq!(bytes[28..32], 2.5f32.to_le_bytes());
        assert_eq!(bytes[32..36], 0.5f32.to_le_bytes());
        assert_eq!(bytes[8..10], 3u16.to_le_bytes());
        assert_eq!(bytes[10..12], joint_state_flags::JAMMED.to_le_bytes());
        assert_eq!(JointState::read_le(&bytes), Some(state));
        assert_eq!(JointState::read_le(&bytes[..39]), None);
        // La section de SIM_OUT : nombre, 4 octets réservés, puis les états.
        let mut section = Vec::new();
        JointState::write_section(&[state, state], &mut section);
        assert_eq!(
            section.len(),
            JointState::SECTION_HEADER_BYTES + 2 * JointState::BYTES
        );
        assert_eq!(section[..4], 2u32.to_le_bytes());
        assert_eq!(JointState::read_section(&section), Some(vec![state, state]));
        assert_eq!(
            JointState::read_section(&section[..section.len() - 1]),
            None
        );
        let mut vide = Vec::new();
        JointState::write_section(&[], &mut vide);
        assert_eq!(JointState::read_section(&vide), Some(Vec::new()));
    }
}
