//! Les joints entre les corps d'une assembly (C-34, ADR-151 D4, D5).
//!
//! Un joint relie deux corps par un repère dans chacun : à la pose de repos de l'asset, les deux
//! repères coïncident, et l'axe libre d'un joint `Revolute` ou `Prismatic` est leur axe X. Rapier
//! le résout avec les contacts dans l'étape 4, à chaque sous-pas ; l'étape 5 lit ensuite ses
//! efforts et le rompt au-delà de ses seuils. Aucun type de rapier ne sort d'ici (ADR-002 du CDC).

use ax_math::{Quat, Vec3};

/// Le type d'un joint (fiche 5.26).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum JointKind {
    /// Aucun degré de liberté.
    Fixed,
    /// Une rotation autour de l'axe X des repères.
    Revolute,
    /// Une translation le long de l'axe X des repères.
    Prismatic,
    /// Trois rotations autour de l'ancrage.
    Spherical,
    /// Six axes réglés un à un.
    Generic,
    /// Une distance maximale entre les ancrages.
    Rope,
    /// Un ressort amorti vers une longueur de repos.
    Spring,
}

/// Le mode d'un axe d'un joint `Generic`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum AxisMode {
    /// L'axe est bloqué.
    Locked,
    /// L'axe est libre.
    Free,
    /// L'axe est libre dans cette plage, en blocs ou en radians.
    Limited([f32; 2]),
}

/// La consigne d'un moteur commandé (CAP-77, ADR-216 D1, D3) : ce que Java a résolu de ses sources, borné à ce que la
/// definition déclare. Le mode reste celui du [`JointMotor`].
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JointOrder {
    /// Cible d'un servo, en radians ou en blocs ; ignorée d'un moteur en vitesse.
    pub target: f32,
    /// Vitesse d'un moteur en vitesse, signée, ou de la rampe d'un servo, positive ou nulle.
    pub speed: f32,
    /// Force ou couple maximal, fini, positif ou nul.
    pub max_force: f32,
    /// La rampe, ou la position tenue, qu'une sauvegarde a gardée ; `None` : celle qu'il a, ou là où le joint se trouve.
    pub position: Option<f32>,
}

/// Ce que tient un moteur commandé, d'un pas au suivant.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JointDrive {
    /// La cible commandée.
    pub target: f32,
    /// La vitesse commandée.
    pub speed: f32,
    /// La force ou le couple commandé.
    pub max_force: f32,
    /// La rampe d'un servo ; la position qu'un moteur en vitesse arrêté tient, ou sa position courante tant qu'il ne
    /// tient pas.
    pub position: f32,
    /// Un moteur en vitesse arrêté a saisi la position qu'il tient.
    pub holding: bool,
}

/// Le moteur d'un joint, sur son axe libre (`Revolute`, `Prismatic`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum JointMotor {
    /// Une vitesse cible, atteinte aussi vite que `max_force` le permet.
    Velocity {
        /// Vitesse cible, en rad/s ou en blocs/s.
        speed: f32,
        /// Force ou couple maximal ; `INFINITY` : sans plafond.
        max_force: f32,
    },
    /// Un servo en position : une force `stiffness·(target − x) + damping·(speed − v)`.
    Position {
        /// Position cible, en radians ou en blocs.
        target: f32,
        /// Vitesse cible, en rad/s ou en blocs/s.
        speed: f32,
        /// Raideur, en N/bloc ou en N·m/rad.
        stiffness: f32,
        /// Amortissement.
        damping: f32,
        /// Force ou couple maximal ; `INFINITY` : sans plafond.
        max_force: f32,
    },
}

/// Les seuils de rupture d'un joint (D5) ; `INFINITY` : aucun.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BreakThresholds {
    /// Force que le joint transmet, en newtons.
    pub force: f32,
    /// Couple qu'il transmet autour de son ancrage, en newtons-mètres.
    pub torque: f32,
    /// Énergie absorbée sur un tick, en joules : par sous-pas, ½·λ·c, c la vitesse relative de ses
    /// corps sur ses axes contraints avant le sous-pas et λ l'impulsion qui l'annule.
    pub energy: f32,
}

impl BreakThresholds {
    /// Aucun seuil.
    pub const NONE: Self = Self {
        force: f32::INFINITY,
        torque: f32::INFINITY,
        energy: f32::INFINITY,
    };
}

/// Un joint à créer.
#[derive(Debug, Clone, PartialEq)]
pub struct JointSpec {
    /// Son type.
    pub kind: JointKind,
    /// Son repère dans le corps `a` : ancrage et rotation.
    pub frame_a: (Vec3, Quat),
    /// Son repère dans le corps `b`.
    pub frame_b: (Vec3, Quat),
    /// La plage de l'axe libre (`Revolute`, `Prismatic`), en radians ou en blocs.
    pub limits: Option<[f32; 2]>,
    /// Le moteur de l'axe libre.
    pub motor: Option<JointMotor>,
    /// La friction interne, en newtons ou newtons-mètres : elle s'oppose au mouvement des axes
    /// libres sans le bloquer, et ne gêne pas le moteur.
    pub friction: Option<f32>,
    /// Les seuils de rupture.
    pub breaking: BreakThresholds,
    /// Les six axes d'un `Generic` : x, y, z linéaires, puis x, y, z angulaires.
    pub axes: [AxisMode; 6],
    /// Distance maximale d'un `Rope`, en blocs.
    pub max_length: f32,
    /// Longueur de repos d'un `Spring`, en blocs.
    pub rest_length: f32,
    /// Raideur d'un `Spring`, en N/bloc.
    pub stiffness: f32,
    /// Amortissement d'un `Spring`, en N·s/bloc.
    pub damping: f32,
    /// Vrai si ses deux corps se touchent.
    pub collide: bool,
    /// Son grippage, sur des limites déclarées (D6).
    pub jam: Option<Jam>,
}

/// Le grippage d'un joint (ADR-151 D6) : la fraction de plage qui lui reste selon le
/// désalignement de son ancrage, et la friction interne qu'il atteint quand elle tombe à 0.
#[derive(Debug, Clone, PartialEq)]
pub struct Jam {
    /// Points (désalignement en blocs, fraction de plage dans [0, 1]), d'abscisses positives
    /// strictement croissantes.
    pub curve: Vec<[f32; 2]>,
    /// Friction interne quand la fraction tombe à 0, en newtons ou newtons-mètres.
    pub friction: f32,
}

impl Jam {
    /// La fraction de plage qui reste à `misalignment`. Un désalignement nul ne grippe pas
    /// (R-632) ; au-delà, la courbe part de (0, 1), s'interpole entre ses points et garde sa
    /// dernière fraction après son dernier point.
    #[must_use]
    pub fn fraction(&self, misalignment: f32) -> f32 {
        if misalignment <= 0.0 {
            return 1.0;
        }
        let mut previous = [0.0, 1.0];
        for point in &self.curve {
            if misalignment <= point[0] {
                let span = point[0] - previous[0];
                return if span > 0.0 {
                    previous[1] + (point[1] - previous[1]) * (misalignment - previous[0]) / span
                } else {
                    point[1]
                };
            }
            previous = *point;
        }
        previous[1]
    }

    /// Une courbe non vide, d'abscisses positives strictement croissantes et de fractions dans
    /// [0, 1], et une friction positive ou nulle.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        !self.curve.is_empty()
            && self
                .curve
                .iter()
                .all(|[x, f]| x.is_finite() && *x >= 0.0 && (0.0..=1.0).contains(f))
            && self.curve.windows(2).all(|pair| pair[0][0] < pair[1][0])
            && self.friction.is_finite()
            && self.friction >= 0.0
    }
}

/// Référence d'un joint dans un [`PhysicsWorld`](crate::PhysicsWorld).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct JointId(pub(crate) u64);

/// Ce qu'un joint ne peut pas être.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum JointError {
    /// Un de ses corps n'existe pas.
    MissingBody,
    /// Ses deux bouts sont sur le même corps.
    SameBody,
    /// Un réglage n'est pas fini, ou une plage est croisée.
    InvalidSetting,
}

impl core::fmt::Display for JointError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str(match self {
            JointError::MissingBody => "corps du joint absent",
            JointError::SameBody => "joint d'un corps à lui-même",
            JointError::InvalidSetting => "réglage de joint invalide",
        })
    }
}

impl std::error::Error for JointError {}

/// Le plus de couplages qu'une assembly tient (ADR-188 D2).
pub const MAX_COUPLINGS: usize = 16;

/// Le type d'un couplage (ADR-188 D1).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CouplingKind {
    /// Deux rotations : `ω_b = −rapport × ω_a`.
    Gear,
    /// Une rotation puis une translation : `v_b = rapport × ω_a`, le rapport étant le rayon du pignon, en blocs.
    Rack,
}

/// Un couplage entre deux joints déjà créés d'une même assembly (ADR-188 D1).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CouplingSpec {
    /// Son type.
    pub kind: CouplingKind,
    /// Le premier joint : une rotation.
    pub joint_a: JointId,
    /// Le second : une rotation (`Gear`) ou une translation (`Rack`).
    pub joint_b: JointId,
    /// Le rapport, de 0,001 à 1000 en valeur absolue ; son signe dit le sens.
    pub ratio: f32,
}

/// Référence d'un couplage dans un [`PhysicsWorld`](crate::PhysicsWorld).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct CouplingId(pub(crate) u64);

/// Ce qu'un couplage ne peut pas être.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CouplingError {
    /// Un de ses joints n'existe pas.
    MissingJoint,
    /// Les deux bouts sont le même joint.
    SameJoint,
    /// Un joint n'est pas celui de l'assembly du couplage.
    DifferentAssembly,
    /// Les types des joints ne vont pas avec celui du couplage.
    IncompatibleKinds,
    /// Un rapport nul, non fini, ou hors de 0,001 à 1000.
    InvalidRatio,
    /// L'assembly tient déjà [`MAX_COUPLINGS`] couplages.
    TooMany,
}

impl core::fmt::Display for CouplingError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str(match self {
            CouplingError::MissingJoint => "joint du couplage absent",
            CouplingError::SameJoint => "couplage d'un joint à lui-même",
            CouplingError::DifferentAssembly => "joint d'une autre assembly",
            CouplingError::IncompatibleKinds => "types de joints qui ne s'accordent pas",
            CouplingError::InvalidRatio => "rapport de couplage invalide",
            CouplingError::TooMany => "trop de couplages sur une assembly",
        })
    }
}

impl std::error::Error for CouplingError {}

/// Ce que le dernier sous-pas a vu d'un couplage.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct CouplingReport {
    /// L'écart de vitesse à son rapport que le pas a laissé, en rad/s ou en blocs/s : le solveur le tient avec les
    /// joints (ADR-203), il ne reste que ce que les contacts, résolus après, y ont mis.
    pub velocity_error: f32,
    /// L'écart de position à ce qu'il tenait à la première lecture, en radians ou en blocs.
    pub position_error: f32,
    /// Vrai si un de ses joints est rompu : il ne tient plus rien.
    pub broken: bool,
}

/// Ce que l'étape 5 a vu d'un joint au dernier sous-pas.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JointReport {
    /// Force qu'il transmet entre ses corps, friction et moteur compris, en newtons.
    pub force: f32,
    /// Couple qu'il transmet autour de son ancrage, en newtons-mètres.
    pub torque: f32,
    /// Énergie absorbée depuis le début du tick, en joules.
    pub energy: f32,
    /// Fraction de sa plage qui lui reste (D6) : 1 libre, moins grippé, 0 bloqué.
    pub fraction: f32,
    /// Vrai s'il est rompu.
    pub broken: bool,
}

/// Les comptes des joints d'un monde.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct JointCounts {
    /// Joints non rompus.
    pub active: usize,
    /// Joints résolus au dernier sous-pas : ceux dont un corps au moins est éveillé (R-631).
    pub solved: usize,
    /// Ruptures depuis la création du monde.
    pub broken: u64,
}
