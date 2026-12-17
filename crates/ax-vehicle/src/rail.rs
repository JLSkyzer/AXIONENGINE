//! La voie d'un véhicule sur rails (ADR-218 D1) : une suite de segments courbes, paramétrés par leur longueur.
//!
//! Un segment va d'un bout à un autre ; chaque bout donne une position, une tangente (le sens des abscisses
//! croissantes) et un haut. La courbe est une cubique d'Hermite dont les poignées font d'un virage plan symétrique un arc
//! de cercle à mieux qu'un millième de son rayon ; le haut est transporté sans rotation propre le long de la courbe
//! (repère à rotation minimale, double réflexion), puis tourné peu à peu vers le haut déclaré du bout d'arrivée : le
//! dévers, la boucle et la vrille en naissent.
//!
//! Le repère d'un point de la voie, dans les conventions du véhicule (§6.5) : `tangent` le sens de marche, `up` le haut,
//! `side` la droite (`tangent × up`).
//!
//! Le serveur et le monde prédit du client évaluent la même voie à l'identique (C-16) : aucune fonction de la `libm` n'y
//! entre ; seules `+ − × ÷`, `sqrt` et les comparaisons, sans `mul_add`. Le natif ne sait pas d'où vient une voie
//! (blocs de rails, courbes d'un modèle, fournisseur d'un mod) : il ne reçoit que ses segments.

use ax_math::Vec3;

/// Intervalles d'un segment pour sa table d'abscisses et son transport du haut.
pub const SEGMENT_SAMPLES: usize = 32;
/// Le plus petit cosinus de l'angle entre les tangentes des deux bouts d'un segment : un segment tourne de 135° au plus.
/// Un virage plus serré se découpe en plusieurs segments.
pub const MIN_TURN_COS: f32 = -std::f32::consts::FRAC_1_SQRT_2;
/// Le plus petit cosinus de la vrille d'un segment, l'angle dont son haut tourne autour de sa tangente : 120° au plus.
pub const MIN_TWIST_COS: f32 = -0.5;
/// La plus courte corde d'un segment, en blocs.
pub const MIN_SEGMENT_LENGTH: f32 = 1.0e-3;
/// Le plus de segments d'une voie (ADR-218, bornes).
pub const MAX_TRACK_SEGMENTS: usize = 4096;
/// L'écart de position, en blocs, sous lequel deux bouts se raccordent.
pub const JOIN_TOLERANCE: f32 = 1.0e-3;
/// Le plus petit cosinus entre deux tangentes ou deux hauts qui se raccordent.
pub const JOIN_COS: f32 = 0.999;
/// Les pas de la recherche du point le plus proche.
const CLOSEST_ITERATIONS: usize = 8;
/// Les points de chaque segment que [`RailTrack::nearest`] compare avant d'affiner.
pub const NEAREST_SAMPLES: usize = 8;

/// Un bout de segment : où il est, dans quel sens la voie s'y parcourt, et son haut.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RailEnd {
    /// La position, en blocs, au repère de la voie.
    pub position: Vec3,
    /// La tangente, le sens des abscisses croissantes ; normalisée à la construction.
    pub tangent: Vec3,
    /// Le haut ; sa part le long de la tangente est retirée à la construction.
    pub up: Vec3,
}

/// Le repère de la voie en un point.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RailFrame {
    /// Le point de la voie.
    pub position: Vec3,
    /// Le sens de marche, unitaire.
    pub tangent: Vec3,
    /// Le haut, unitaire, orthogonal à la tangente.
    pub up: Vec3,
    /// La droite, `tangent × up`.
    pub side: Vec3,
}

/// Pourquoi un segment ou une voie est refusé ; chaque refus se nomme (ADR-218, bornes).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RailError {
    /// Une valeur n'est pas finie.
    NotFinite,
    /// Une tangente nulle, ou un haut nul ou parallèle à sa tangente.
    Degenerate,
    /// Les deux bouts sont à moins de [`MIN_SEGMENT_LENGTH`] l'un de l'autre.
    TooShort,
    /// Les tangentes des bouts font plus de 135° ([`MIN_TURN_COS`]).
    TooSharp,
    /// Le haut tourne de plus de 120° autour de la tangente ([`MIN_TWIST_COS`]).
    TooTwisted,
    /// Une voie sans segment.
    Empty,
    /// Plus de [`MAX_TRACK_SEGMENTS`] segments.
    TooManySegments,
    /// Le segment `segment` ne part pas d'où finit le précédent (position, tangente ou haut) ; pour une voie fermée, le
    /// rang 0 dit que le dernier ne revient pas au premier.
    Disjoint {
        /// Le rang du segment qui ne se raccorde pas.
        segment: usize,
    },
}

/// Un segment de voie, prêt à être évalué.
#[derive(Clone, Debug, PartialEq)]
pub struct RailSegment {
    start: RailEnd,
    end: RailEnd,
    /// Les poignées d'Hermite des deux bouts.
    handle0: Vec3,
    handle1: Vec3,
    /// L'abscisse curviligne à chaque échantillon `k / SEGMENT_SAMPLES` du paramètre.
    lengths: [f32; SEGMENT_SAMPLES + 1],
    /// Le haut du départ transporté sans rotation propre jusqu'à chaque échantillon.
    transported: [Vec3; SEGMENT_SAMPLES + 1],
    /// La vrille à rattraper le long du segment, du haut transporté au haut déclaré du bout d'arrivée.
    twist_cos: f32,
    twist_sin: f32,
}

fn finite(v: Vec3) -> bool {
    v.x.is_finite() && v.y.is_finite() && v.z.is_finite()
}

/// Le vecteur unitaire de `v`, ou `None` s'il est trop court pour en avoir un.
fn unit(v: Vec3) -> Option<Vec3> {
    let length = v.dot(v).sqrt();
    if length > 1.0e-6 {
        Some(v / length)
    } else {
        None
    }
}

/// `up` privé de sa part le long de `tangent`, normalisé.
fn orthogonal(up: Vec3, tangent: Vec3) -> Option<Vec3> {
    unit(up - tangent * up.dot(tangent))
}

impl RailEnd {
    fn normalized(self) -> Result<Self, RailError> {
        if !finite(self.position) || !finite(self.tangent) || !finite(self.up) {
            return Err(RailError::NotFinite);
        }
        let tangent = unit(self.tangent).ok_or(RailError::Degenerate)?;
        let up = orthogonal(self.up, tangent).ok_or(RailError::Degenerate)?;
        Ok(Self {
            position: self.position,
            tangent,
            up,
        })
    }
}

impl RailSegment {
    /// Le segment de `start` à `end`.
    ///
    /// # Errors
    ///
    /// [`RailError`] : une valeur non finie, une tangente ou un haut dégénéré, des bouts trop proches, un virage de plus
    /// de 135°, une vrille de plus de 120°.
    pub fn new(start: RailEnd, end: RailEnd) -> Result<Self, RailError> {
        let start = start.normalized()?;
        let end = end.normalized()?;
        let chord = (end.position - start.position)
            .dot(end.position - start.position)
            .sqrt();
        if chord < MIN_SEGMENT_LENGTH {
            return Err(RailError::TooShort);
        }
        let turn_cos = start.tangent.dot(end.tangent);
        if turn_cos < MIN_TURN_COS {
            return Err(RailError::TooSharp);
        }
        // Les poignées d'un arc de cercle d'angle α et de corde c : 4·R·tan(α/4), soit 2c / (1 + cos(α/2)), écrit sans
        // fonction trigonométrique. Elles valent la corde sur une droite.
        let half_cos = ((1.0 + turn_cos.min(1.0)) * 0.5).sqrt();
        let handle = 2.0 * chord / (1.0 + half_cos);
        let mut segment = Self {
            start,
            end,
            handle0: start.tangent * handle,
            handle1: end.tangent * handle,
            lengths: [0.0; SEGMENT_SAMPLES + 1],
            transported: [start.up; SEGMENT_SAMPLES + 1],
            twist_cos: 1.0,
            twist_sin: 0.0,
        };
        segment.tabulate()?;
        Ok(segment)
    }

    /// La table des abscisses (Simpson sur chaque intervalle) et le transport du haut (double réflexion).
    fn tabulate(&mut self) -> Result<(), RailError> {
        let step = 1.0 / SEGMENT_SAMPLES as f32;
        let mut previous_point = self.start.position;
        let mut previous_tangent = self.start.tangent;
        let mut up = self.start.up;
        for k in 0..SEGMENT_SAMPLES {
            let a = k as f32 * step;
            let b = (k + 1) as f32 * step;
            let mid = (a + b) * 0.5;
            let speeds = self.speed(a) + 4.0 * self.speed(mid) + self.speed(b);
            self.lengths[k + 1] = self.lengths[k] + step / 6.0 * speeds;

            let point = if k + 1 == SEGMENT_SAMPLES {
                self.end.position
            } else {
                self.point(b)
            };
            let tangent = if k + 1 == SEGMENT_SAMPLES {
                self.end.tangent
            } else {
                unit(self.derivative(b)).ok_or(RailError::Degenerate)?
            };
            let v1 = point - previous_point;
            let c1 = v1.dot(v1);
            let (reflected_up, reflected_tangent) = if c1 > 0.0 {
                (
                    up - v1 * (2.0 / c1 * v1.dot(up)),
                    previous_tangent - v1 * (2.0 / c1 * v1.dot(previous_tangent)),
                )
            } else {
                (up, previous_tangent)
            };
            let v2 = tangent - reflected_tangent;
            let c2 = v2.dot(v2);
            let next = if c2 > 0.0 {
                reflected_up - v2 * (2.0 / c2 * v2.dot(reflected_up))
            } else {
                reflected_up
            };
            up = orthogonal(next, tangent).ok_or(RailError::Degenerate)?;
            self.transported[k + 1] = up;
            previous_point = point;
            previous_tangent = tangent;
        }
        // La vrille : l'angle, autour de la tangente d'arrivée, du haut transporté au haut déclaré.
        let arrived = self.transported[SEGMENT_SAMPLES];
        self.twist_cos = arrived.dot(self.end.up);
        self.twist_sin = self.end.tangent.cross(arrived).dot(self.end.up);
        if self.twist_cos < MIN_TWIST_COS {
            return Err(RailError::TooTwisted);
        }
        if !self.lengths[SEGMENT_SAMPLES].is_finite() {
            return Err(RailError::NotFinite);
        }
        Ok(())
    }

    /// Le bout de départ.
    #[must_use]
    pub fn start(&self) -> RailEnd {
        self.start
    }

    /// Le bout d'arrivée.
    #[must_use]
    pub fn end(&self) -> RailEnd {
        self.end
    }

    /// La longueur du segment, en blocs.
    #[must_use]
    pub fn length(&self) -> f32 {
        self.lengths[SEGMENT_SAMPLES]
    }

    fn point(&self, u: f32) -> Vec3 {
        let u2 = u * u;
        let u3 = u2 * u;
        let h00 = 2.0 * u3 - 3.0 * u2 + 1.0;
        let h10 = u3 - 2.0 * u2 + u;
        let h01 = -2.0 * u3 + 3.0 * u2;
        let h11 = u3 - u2;
        self.start.position * h00
            + self.handle0 * h10
            + self.end.position * h01
            + self.handle1 * h11
    }

    fn derivative(&self, u: f32) -> Vec3 {
        let u2 = u * u;
        let d00 = 6.0 * u2 - 6.0 * u;
        let d10 = 3.0 * u2 - 4.0 * u + 1.0;
        let d01 = -6.0 * u2 + 6.0 * u;
        let d11 = 3.0 * u2 - 2.0 * u;
        self.start.position * d00
            + self.handle0 * d10
            + self.end.position * d01
            + self.handle1 * d11
    }

    fn second_derivative(&self, u: f32) -> Vec3 {
        let s00 = 12.0 * u - 6.0;
        let s10 = 6.0 * u - 4.0;
        let s01 = -12.0 * u + 6.0;
        let s11 = 6.0 * u - 2.0;
        self.start.position * s00
            + self.handle0 * s10
            + self.end.position * s01
            + self.handle1 * s11
    }

    fn speed(&self, u: f32) -> f32 {
        let d = self.derivative(u);
        d.dot(d).sqrt()
    }

    /// Le paramètre `u` de l'abscisse `s`, bornée au segment, et l'échantillon sous lui.
    fn parameter(&self, s: f32) -> (f32, usize) {
        let s = s.clamp(0.0, self.length());
        // Recherche dichotomique de l'intervalle : `lengths[k] <= s < lengths[k + 1]`.
        let (mut low, mut high) = (0usize, SEGMENT_SAMPLES);
        while high - low > 1 {
            let mid = (low + high) / 2;
            if self.lengths[mid] <= s {
                low = mid;
            } else {
                high = mid;
            }
        }
        let k = low;
        let step = 1.0 / SEGMENT_SAMPLES as f32;
        let span = self.lengths[k + 1] - self.lengths[k];
        let fraction = if span > 0.0 {
            (s - self.lengths[k]) / span
        } else {
            0.0
        };
        let u_k = k as f32 * step;
        let guess = u_k + fraction * step;
        // Un pas de Newton sur l'abscisse, l'arc de `u_k` à `guess` mesuré par Simpson.
        let arc = self.lengths[k]
            + (guess - u_k) / 6.0
                * (self.speed(u_k) + 4.0 * self.speed((u_k + guess) * 0.5) + self.speed(guess));
        let speed = self.speed(guess);
        let u = if speed > 0.0 {
            (guess + (s - arc) / speed).clamp(u_k, u_k + step)
        } else {
            guess
        };
        (u, k)
    }

    /// Le repère du segment à l'abscisse `s`, bornée au segment.
    #[must_use]
    pub fn frame(&self, s: f32) -> RailFrame {
        let length = self.length();
        let (u, k) = self.parameter(s);
        let position = self.point(u);
        let tangent = unit(self.derivative(u)).unwrap_or(self.start.tangent);
        let transported = orthogonal(self.transported[k], tangent).unwrap_or(self.start.up);
        let fraction = if length > 0.0 {
            s.clamp(0.0, length) / length
        } else {
            0.0
        };
        let twisted = transported * self.twist_cos + tangent.cross(transported) * self.twist_sin;
        let up = orthogonal(transported * (1.0 - fraction) + twisted * fraction, tangent)
            .unwrap_or(transported);
        RailFrame {
            position,
            tangent,
            up,
            side: tangent.cross(up),
        }
    }

    /// La courbure à l'abscisse `s`, en 1/bloc : nulle sur une droite, l'inverse du rayon sur un arc.
    #[must_use]
    pub fn curvature(&self, s: f32) -> f32 {
        let (u, _) = self.parameter(s);
        let d1 = self.derivative(u);
        let d2 = self.second_derivative(u);
        let speed = d1.dot(d1).sqrt();
        if speed <= 0.0 {
            return 0.0;
        }
        let cross = d1.cross(d2);
        cross.dot(cross).sqrt() / (speed * speed * speed)
    }
}

/// Deux bouts se raccordent-ils : même position, même tangente, même haut, aux tolérances dites.
fn joins(a: RailEnd, b: RailEnd) -> bool {
    let gap = a.position - b.position;
    gap.dot(gap).sqrt() <= JOIN_TOLERANCE
        && a.tangent.dot(b.tangent) >= JOIN_COS
        && a.up.dot(b.up) >= JOIN_COS
}

/// Une voie : des segments raccordés bout à bout, ouverte ou fermée.
#[derive(Clone, Debug, PartialEq)]
pub struct RailTrack {
    segments: Vec<RailSegment>,
    /// L'abscisse du départ de chaque segment.
    starts: Vec<f32>,
    length: f32,
    closed: bool,
}

impl RailTrack {
    /// La voie de ces segments, dans l'ordre de parcours.
    ///
    /// # Errors
    ///
    /// [`RailError::Empty`], [`RailError::TooManySegments`], [`RailError::Disjoint`] pour un segment qui ne part pas
    /// d'où finit le précédent (pour une voie fermée, le rang 0 si le dernier ne revient pas au premier).
    pub fn new(segments: Vec<RailSegment>, closed: bool) -> Result<Self, RailError> {
        if segments.is_empty() {
            return Err(RailError::Empty);
        }
        if segments.len() > MAX_TRACK_SEGMENTS {
            return Err(RailError::TooManySegments);
        }
        for i in 1..segments.len() {
            if !joins(segments[i - 1].end, segments[i].start) {
                return Err(RailError::Disjoint { segment: i });
            }
        }
        if closed && !joins(segments[segments.len() - 1].end, segments[0].start) {
            return Err(RailError::Disjoint { segment: 0 });
        }
        let mut starts = Vec::with_capacity(segments.len());
        let mut length = 0.0;
        for segment in &segments {
            starts.push(length);
            length += segment.length();
        }
        Ok(Self {
            segments,
            starts,
            length,
            closed,
        })
    }

    /// La longueur de la voie, en blocs.
    #[must_use]
    pub fn length(&self) -> f32 {
        self.length
    }

    /// La voie se referme-t-elle sur elle-même.
    #[must_use]
    pub fn is_closed(&self) -> bool {
        self.closed
    }

    /// Ses segments, dans l'ordre de parcours.
    #[must_use]
    pub fn segments(&self) -> &[RailSegment] {
        &self.segments
    }

    /// L'abscisse ramenée dans `[0 ; longueur[` sur une voie fermée ; inchangée sur une voie ouverte. Par soustractions,
    /// sans `%` ni `floor`, qui passent par la `libm` (C-16) ; une abscisse venue d'un pas de simulation n'est jamais
    /// loin de la voie.
    #[must_use]
    pub fn wrap(&self, s: f32) -> f32 {
        if !self.closed || self.length <= 0.0 || !s.is_finite() {
            return s;
        }
        let mut s = s;
        let mut guard = 0;
        while s >= self.length && guard < 64 {
            s -= self.length;
            guard += 1;
        }
        while s < 0.0 && guard < 128 {
            s += self.length;
            guard += 1;
        }
        s.clamp(0.0, self.length)
    }

    /// Le segment qui porte l'abscisse `s` et l'abscisse dans ce segment. Sur une voie ouverte, une abscisse hors de la
    /// voie reste au premier ou au dernier segment, hors de ses bornes.
    #[must_use]
    pub fn locate(&self, s: f32) -> (usize, f32) {
        let s = self.wrap(s);
        let (mut low, mut high) = (0usize, self.segments.len());
        while high - low > 1 {
            let mid = (low + high) / 2;
            if self.starts[mid] <= s {
                low = mid;
            } else {
                high = mid;
            }
        }
        (low, s - self.starts[low])
    }

    /// Le repère de la voie à l'abscisse `s`. Sur une voie ouverte, au-delà d'un bout, la voie se prolonge en droite
    /// selon la tangente de ce bout : de quoi mesurer de combien un essieu l'a dépassé.
    #[must_use]
    pub fn frame(&self, s: f32) -> RailFrame {
        let (index, local) = self.locate(s);
        let segment = &self.segments[index];
        if local < 0.0 {
            let mut frame = segment.frame(0.0);
            frame.position += frame.tangent * local;
            return frame;
        }
        if local > segment.length() {
            let mut frame = segment.frame(segment.length());
            frame.position += frame.tangent * (local - segment.length());
            return frame;
        }
        segment.frame(local)
    }

    /// La courbure de la voie à l'abscisse `s`, en 1/bloc ; nulle sur le prolongement d'une voie ouverte.
    #[must_use]
    pub fn curvature(&self, s: f32) -> f32 {
        let (index, local) = self.locate(s);
        let segment = &self.segments[index];
        if local < 0.0 || local > segment.length() {
            return 0.0;
        }
        segment.curvature(local)
    }

    /// L'abscisse du point de toute la voie le plus proche de `point`, et sa distance : un balayage de chaque segment à
    /// [`NEAREST_SAMPLES`] points, affiné par [`Self::closest`]. Pour poser un bogie ; un bogie posé suit ensuite la voie
    /// depuis son abscisse.
    #[must_use]
    pub fn nearest(&self, point: Vec3) -> (f32, f32) {
        let mut best = (0.0, f32::INFINITY);
        for (index, segment) in self.segments.iter().enumerate() {
            for k in 0..=NEAREST_SAMPLES {
                let local = segment.length() * k as f32 / NEAREST_SAMPLES as f32;
                let gap = point - segment.frame(local).position;
                let distance = gap.dot(gap).sqrt();
                if distance < best.1 {
                    best = (self.starts[index] + local, distance);
                }
            }
        }
        let s = self.closest(point, best.0);
        let gap = point - self.frame(s).position;
        (s, gap.dot(gap).sqrt())
    }

    /// L'abscisse du point de la voie le plus proche de `point`, cherchée depuis `from` : la recherche suit la voie pas à
    /// pas et ne saute jamais d'une branche à une autre là où une boucle se recroise (ADR-218 D4). Sur une voie ouverte,
    /// le résultat sort de `[0 ; longueur]` quand le point a dépassé un bout.
    #[must_use]
    pub fn closest(&self, point: Vec3, from: f32) -> f32 {
        let mut s = self.wrap(from);
        for _ in 0..CLOSEST_ITERATIONS {
            let frame = self.frame(s);
            let step = (point - frame.position).dot(frame.tangent);
            s = self.wrap(s + step);
        }
        s
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn bout(position: Vec3, tangent: Vec3, up: Vec3) -> RailEnd {
        RailEnd {
            position,
            tangent,
            up,
        }
    }

    /// Un quart de cercle de rayon `r` dans le plan horizontal, centré à l'origine, de +X vers +Z.
    fn quart(r: f32) -> RailSegment {
        RailSegment::new(
            bout(Vec3::new(r, 0.0, 0.0), Vec3::Z, Vec3::Y),
            bout(Vec3::new(0.0, 0.0, r), -Vec3::X, Vec3::Y),
        )
        .unwrap()
    }

    #[test]
    fn une_droite_a_la_longueur_de_sa_corde_et_un_repere_constant() {
        let segment = RailSegment::new(
            bout(Vec3::ZERO, -Vec3::Z, Vec3::Y),
            bout(Vec3::new(0.0, 0.0, -4.0), -Vec3::Z, Vec3::Y),
        )
        .unwrap();
        assert!((segment.length() - 4.0).abs() < 1.0e-5);
        let frame = segment.frame(1.5);
        assert!((frame.position - Vec3::new(0.0, 0.0, -1.5)).length() < 1.0e-5);
        assert!((frame.tangent + Vec3::Z).length() < 1.0e-6);
        assert!((frame.up - Vec3::Y).length() < 1.0e-6);
        // La droite du sens de marche −Z est +X (§6.5).
        assert!((frame.side - Vec3::X).length() < 1.0e-6);
        assert_eq!(segment.curvature(2.0), 0.0);
    }

    #[test]
    fn un_quart_de_cercle_reste_sur_son_cercle() {
        for r in [0.5_f32, 5.0, 40.0] {
            let segment = quart(r);
            let attendu = std::f32::consts::FRAC_PI_2 * r;
            assert!(
                (segment.length() - attendu).abs() < 1.0e-3 * r,
                "r = {r} : longueur {} pour {attendu}",
                segment.length()
            );
            for k in 0..=20 {
                let s = segment.length() * k as f32 / 20.0;
                let frame = segment.frame(s);
                let rayon = frame.position.length();
                assert!(
                    (rayon - r).abs() < 1.0e-3 * r,
                    "r = {r}, s = {s} : rayon {rayon}"
                );
                assert!(frame.tangent.dot(frame.position).abs() < 2.0e-3 * r);
                assert!((frame.up - Vec3::Y).length() < 1.0e-5);
                let courbure = segment.curvature(s);
                assert!(
                    (courbure * r - 1.0).abs() < 0.03,
                    "r = {r}, s = {s} : courbure {courbure}"
                );
            }
        }
    }

    #[test]
    fn l_abscisse_se_parcourt_a_vitesse_unite() {
        let segment = quart(5.0);
        let n = 200;
        let ds = segment.length() / n as f32;
        for k in 0..n {
            let a = segment.frame(ds * k as f32).position;
            let b = segment.frame(ds * (k + 1) as f32).position;
            assert!(((b - a).length() - ds).abs() < 1.0e-3 * ds, "pas {k}");
        }
    }

    #[test]
    fn une_boucle_retourne_le_haut() {
        // Un quart de boucle verticale : on part vers +X, on finit vers +Y, le haut passe de +Y à −X.
        let segment = RailSegment::new(
            bout(Vec3::ZERO, Vec3::X, Vec3::Y),
            bout(Vec3::new(5.0, 5.0, 0.0), Vec3::Y, -Vec3::X),
        )
        .unwrap();
        let milieu = segment.frame(segment.length() * 0.5);
        // Au milieu, le haut pointe vers le centre de la boucle (0, 5, 0) : ni vrille ni dévers.
        let vers_centre = (Vec3::new(0.0, 5.0, 0.0) - milieu.position).normalize();
        assert!(milieu.up.dot(vers_centre) > 0.9999, "haut {:?}", milieu.up);
        assert!(
            (milieu.side - Vec3::Z).length() < 1.0e-4 || (milieu.side + Vec3::Z).length() < 1.0e-4
        );
        let fin = segment.frame(segment.length());
        assert!((fin.up + Vec3::X).length() < 1.0e-5);
        assert!(segment.twist_sin.abs() < 1.0e-4, "aucune vrille déclarée");
    }

    #[test]
    fn la_vrille_declaree_tourne_le_haut_peu_a_peu() {
        // Une droite dont le haut tourne de 90° : à mi-chemin, 45°.
        let segment = RailSegment::new(
            bout(Vec3::ZERO, -Vec3::Z, Vec3::Y),
            bout(Vec3::new(0.0, 0.0, -8.0), -Vec3::Z, Vec3::X),
        )
        .unwrap();
        let milieu = segment.frame(4.0);
        let attendu = (Vec3::Y + Vec3::X).normalize();
        assert!(milieu.up.dot(attendu) > 0.9999, "haut {:?}", milieu.up);
        assert!((segment.frame(8.0).up - Vec3::X).length() < 1.0e-5);
    }

    #[test]
    fn les_refus_se_nomment() {
        let a = bout(Vec3::ZERO, Vec3::X, Vec3::Y);
        assert_eq!(
            RailSegment::new(a, bout(Vec3::new(0.0, 0.0, 1.0e-4), Vec3::X, Vec3::Y)),
            Err(RailError::TooShort)
        );
        assert_eq!(
            RailSegment::new(a, bout(Vec3::new(1.0, 0.0, 0.0), -Vec3::X, Vec3::Y)),
            Err(RailError::TooSharp)
        );
        assert_eq!(
            RailSegment::new(a, bout(Vec3::new(4.0, 0.0, 0.0), Vec3::X, -Vec3::Y)),
            Err(RailError::TooTwisted)
        );
        assert_eq!(
            RailSegment::new(bout(Vec3::ZERO, Vec3::X, Vec3::X), a),
            Err(RailError::Degenerate)
        );
        assert_eq!(
            RailSegment::new(bout(Vec3::new(f32::NAN, 0.0, 0.0), Vec3::X, Vec3::Y), a),
            Err(RailError::NotFinite)
        );
        assert_eq!(RailTrack::new(Vec::new(), false), Err(RailError::Empty));
        let premier =
            RailSegment::new(a, bout(Vec3::new(2.0, 0.0, 0.0), Vec3::X, Vec3::Y)).unwrap();
        let ecarte = RailSegment::new(
            bout(Vec3::new(2.5, 0.0, 0.0), Vec3::X, Vec3::Y),
            bout(Vec3::new(4.0, 0.0, 0.0), Vec3::X, Vec3::Y),
        )
        .unwrap();
        assert_eq!(
            RailTrack::new(vec![premier.clone(), ecarte], false),
            Err(RailError::Disjoint { segment: 1 })
        );
        assert_eq!(
            RailTrack::new(vec![premier], true),
            Err(RailError::Disjoint { segment: 0 })
        );
    }

    /// Un cercle fermé de quatre quarts.
    fn cercle(r: f32) -> RailTrack {
        let points = [
            (Vec3::new(r, 0.0, 0.0), Vec3::Z),
            (Vec3::new(0.0, 0.0, r), -Vec3::X),
            (Vec3::new(-r, 0.0, 0.0), -Vec3::Z),
            (Vec3::new(0.0, 0.0, -r), Vec3::X),
        ];
        let segments = (0..4)
            .map(|i| {
                let (p0, t0) = points[i];
                let (p1, t1) = points[(i + 1) % 4];
                RailSegment::new(bout(p0, t0, Vec3::Y), bout(p1, t1, Vec3::Y)).unwrap()
            })
            .collect();
        RailTrack::new(segments, true).unwrap()
    }

    #[test]
    fn une_voie_fermee_boucle_son_abscisse() {
        let voie = cercle(5.0);
        let l = voie.length();
        assert!((l - std::f32::consts::TAU * 5.0).abs() < 0.02);
        assert_eq!(voie.locate(0.0).0, 0);
        assert_eq!(voie.locate(l * 0.6).0, 2);
        assert!((voie.wrap(l + 1.0) - 1.0).abs() < 1.0e-4);
        assert!((voie.wrap(-1.0) - (l - 1.0)).abs() < 1.0e-4);
        let a = voie.frame(l - 0.01).position;
        let b = voie.frame(0.01).position;
        assert!((a - b).length() < 0.021, "la boucle se referme sans saut");
    }

    #[test]
    fn le_point_le_plus_proche_suit_la_voie() {
        let voie = cercle(5.0);
        for k in 0..40 {
            let s = voie.length() * k as f32 / 40.0;
            let frame = voie.frame(s);
            // Un point décalé de 3 cm vers l'extérieur et de 2 cm en hauteur.
            let point = frame.position + frame.side * 0.03 + frame.up * 0.02;
            let trouve = voie.closest(point, s - 0.3);
            let ecart = voie.wrap(trouve - s);
            let ecart = ecart.min(voie.length() - ecart);
            assert!(ecart < 1.0e-3, "s = {s} : trouvé {trouve}");
        }
    }

    #[test]
    fn le_point_le_plus_proche_de_toute_la_voie() {
        let voie = cercle(5.0);
        // Un point près du quart de −X vers −Z (le troisième segment).
        let point = Vec3::new(-3.6, 0.1, -3.6);
        let (s, distance) = voie.nearest(point);
        assert_eq!(voie.locate(s).0, 2);
        let attendu = (Vec3::new(-3.6, 0.0, -3.6).length() - 5.0).abs();
        assert!(
            (distance - (attendu * attendu + 0.01).sqrt()).abs() < 1.0e-3,
            "distance {distance}"
        );
    }

    #[test]
    fn une_voie_ouverte_se_prolonge_en_droite() {
        let segment = RailSegment::new(
            bout(Vec3::ZERO, Vec3::X, Vec3::Y),
            bout(Vec3::new(3.0, 0.0, 0.0), Vec3::X, Vec3::Y),
        )
        .unwrap();
        let voie = RailTrack::new(vec![segment], false).unwrap();
        let trouve = voie.closest(Vec3::new(3.5, 0.1, 0.0), 2.9);
        assert!(
            (trouve - 3.5).abs() < 1.0e-4,
            "dépassé d'un demi-bloc : {trouve}"
        );
        assert!((voie.frame(-1.0).position - Vec3::new(-1.0, 0.0, 0.0)).length() < 1.0e-5);
    }

    #[test]
    fn la_meme_voie_donne_les_memes_bits() {
        let a = cercle(7.3);
        let b = cercle(7.3);
        for k in 0..50 {
            let s = a.length() * k as f32 / 50.0 + 0.123;
            let fa = a.frame(s);
            let fb = b.frame(s);
            assert_eq!(
                fa.position.to_array().map(f32::to_bits),
                fb.position.to_array().map(f32::to_bits)
            );
            assert_eq!(
                fa.up.to_array().map(f32::to_bits),
                fb.up.to_array().map(f32::to_bits)
            );
        }
    }
}
