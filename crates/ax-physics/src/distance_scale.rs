//! L'échelle des distances d'une dimension (CAP-113, ADR-207 D5, R-102).
//!
//! Une vitesse réelle ne doit pas valoir autant de blocs sur une carte de taille limitée : à l'échelle `s`, un ensemble
//! éloigné de tout parcourt en blocs `1/s` de ce que sa vitesse réelle lui ferait parcourir. La physique ne change pas :
//! vitesses, traînée, portance et badin restent réels. Seul le déplacement en blocs se divise, sur les axes réglés, loin
//! de tout collider ; près d'un collider, 1 bloc vaut 1 mètre.

use std::fmt;

/// La plus grande échelle permise ; la borne haute se revoit avec CAP-71 (ADR-207 D5).
pub const MAX_DISTANCE_SCALE: f32 = 10_000.0;

/// Les axes sur lesquels l'échelle divise le déplacement.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum ScaleAxes {
    /// Le plan horizontal, x et z : l'altitude garde ses blocs (une dimension à terrain, où l'air dépend de l'altitude).
    #[default]
    Horizontal,
    /// Les trois axes (une dimension spatiale, M13).
    All,
}

/// Pourquoi un réglage d'échelle est refusé. Le message nomme le champ.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum DistanceScaleError {
    /// `scale` n'est pas un nombre de 1 à [`MAX_DISTANCE_SCALE`] : sous 1, l'ensemble parcourrait plus de blocs que sa
    /// vitesse réelle, contre ce que supposent R-640 et le chargement des chunks.
    Scale(f32),
    /// La bande de fondu n'est pas `0 ≤ near < far`, finis.
    Band {
        /// Distance en deçà de laquelle l'échelle vaut 1.
        near: f32,
        /// Distance au-delà de laquelle l'échelle vaut `scale`.
        far: f32,
    },
}

impl fmt::Display for DistanceScaleError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Scale(scale) => write!(
                f,
                "scale : {scale} n'est pas une échelle de 1 à {MAX_DISTANCE_SCALE}"
            ),
            Self::Band { near, far } => write!(
                f,
                "near, far : la bande de fondu ({near}, {far}) doit vérifier 0 ≤ near < far"
            ),
        }
    }
}

impl std::error::Error for DistanceScaleError {}

/// Le réglage d'une dimension : l'échelle, ses axes, et la bande de fondu entre `near` et `far`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DistanceScale {
    scale: f32,
    axes: ScaleAxes,
    near: f32,
    far: f32,
}

impl DistanceScale {
    /// Pas d'échelle : 1 bloc = 1 mètre partout.
    pub const NONE: Self = Self {
        scale: 1.0,
        axes: ScaleAxes::Horizontal,
        near: 16.0,
        far: 64.0,
    };

    /// Distance par défaut en deçà de laquelle l'échelle vaut 1, en blocs (non mesurée, ADR-207 D5).
    pub const DEFAULT_NEAR: f32 = 16.0;

    /// Distance par défaut au-delà de laquelle l'échelle vaut `scale`, en blocs (non mesurée, ADR-207 D5).
    pub const DEFAULT_FAR: f32 = 64.0;

    /// Valide un réglage.
    ///
    /// # Errors
    ///
    /// [`DistanceScaleError::Scale`] hors de 1 à [`MAX_DISTANCE_SCALE`], [`DistanceScaleError::Band`] si la bande n'est
    /// pas `0 ≤ near < far`.
    pub fn new(
        scale: f32,
        axes: ScaleAxes,
        near: f32,
        far: f32,
    ) -> Result<Self, DistanceScaleError> {
        if !(1.0..=MAX_DISTANCE_SCALE).contains(&scale) {
            return Err(DistanceScaleError::Scale(scale));
        }
        if !(near.is_finite() && far.is_finite() && near >= 0.0 && near < far) {
            return Err(DistanceScaleError::Band { near, far });
        }
        Ok(Self {
            scale,
            axes,
            near,
            far,
        })
    }

    /// L'échelle au large.
    #[must_use]
    pub fn scale(&self) -> f32 {
        self.scale
    }

    /// Les axes mis à l'échelle.
    #[must_use]
    pub fn axes(&self) -> ScaleAxes {
        self.axes
    }

    /// Distance en deçà de laquelle l'échelle vaut 1.
    #[must_use]
    pub fn near(&self) -> f32 {
        self.near
    }

    /// Distance au-delà de laquelle l'échelle vaut [`scale`](Self::scale).
    #[must_use]
    pub fn far(&self) -> f32 {
        self.far
    }

    /// Vrai si l'échelle ne change rien : rien à calculer.
    #[must_use]
    pub fn is_none(&self) -> bool {
        self.scale <= 1.0
    }

    /// L'échelle effective d'un ensemble à `distance` blocs du plus proche collider qui n'est pas à lui (D5) : 1 en
    /// deçà de `near`, l'échelle au-delà de `far`, et entre les deux un fondu lisse **en logarithme**, monotone — la
    /// vitesse apparente ne saute jamais, et un doublement de l'altitude ne change pas la façon dont elle varie.
    #[must_use]
    pub fn effective(&self, distance: f32) -> f32 {
        if self.is_none() || distance <= self.near {
            return 1.0;
        }
        if distance >= self.far {
            return self.scale;
        }
        let t = (distance - self.near) / (self.far - self.near);
        let smooth = t * t * (3.0 - 2.0 * t);
        (self.scale.ln() * smooth).exp()
    }
}

impl Default for DistanceScale {
    fn default() -> Self {
        Self::NONE
    }
}
