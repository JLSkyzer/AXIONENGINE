//! Les pattes d'un marcheur (ADR-219, tranche 1, R-1107) : la cinématique inverse (D5) et le cycle de marche (D2, D3),
//! en fonctions pures.
//!
//! Le natif s'en servira pour poser le soutien au pied et les colliders des segments (tranche 2), le client pour la pose
//! des nodes et la prédiction (tranche 3) : une seule mise en œuvre, des deux côtés. Repère du véhicule (§6.5) : -Z
//! avant, +X droite, +Y haut ; les fonctions prennent leurs points et leur « haut » dans le repère que l'appelant choisit.
//!
//! **Voie déterministe (C-16, R-510).** Seules `+ - * /` et `sqrt` y entrent, en `f32`, sur les vecteurs scalaires
//! `Vec3` (jamais `Vec3A` ni les quaternions de `glam`, dont le produit scalaire SIMD n'additionne pas dans le même ordre
//! selon l'architecture), et la partie entière, exacte par définition. Aucune fonction de la libm, aucun `mul_add`.
//! Les itérations sont en nombre fixe : la même entrée rend les mêmes bits sur toute la matrice de validation (5.12bis),
//! ce que l'empreinte d'or de T-371 constate.

use ax_math::{Quat, Vec3};

pub use ax_model::dm::vehicle::{MAX_GAITS, MAX_LEGS};

/// Le plus de segments d'une chaîne, de la hanche au pied (ADR-219 D1) : neuf nodes.
pub const MAX_SEGMENTS: usize = ax_model::dm::vehicle::MAX_LEG_SEGMENTS;

/// Le nombre de tours de la résolution d'une chaîne de plus de deux segments (ADR-219 D5) : fixe, pour que le coût et le
/// résultat ne dépendent pas de la cible. Choix de la tranche 1 : à 16 tours, une chaîne de huit segments atteint une
/// cible à portée au millimètre (T-371).
pub const CHAIN_ITERATIONS: u32 = 16;

/// L'écart, en mètres, sous lequel une chaîne de plus de deux segments est dite avoir atteint sa cible.
pub const REACH_TOLERANCE: f32 = 1.0e-3;

/// La bande d'hystérésis du choix d'allure (ADR-219 D3), en fraction de la vitesse de bascule : on passe à l'allure
/// supérieure au-delà de la vitesse maximale de l'allure courante, et on n'en redescend que sous 90 % de celle de
/// l'allure inférieure. Sans elle, une vitesse qui hésite à la bascule changerait d'allure à chaque pas.
pub const GAIT_HYSTERESIS: f32 = 0.1;

/// Une longueur sous laquelle une direction n'est pas définie.
const DEGENERATE: f32 = 1.0e-6;

/// La direction d'une patte dont la cible est sur la hanche : vers le bas du repère.
const FALLBACK_AXIS: Vec3 = Vec3::NEG_Y;

// ---------------------------------------------------------------------------------------------------------------------
// Cinématique inverse (D5)
// ---------------------------------------------------------------------------------------------------------------------

/// Une chaîne refusée, et pourquoi.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChainError {
    /// Moins de deux nodes : aucun segment.
    TooShort,
    /// Plus de [`MAX_SEGMENTS`] segments.
    TooManySegments,
    /// Deux nodes consécutifs confondus (ou une coordonnée qui n'est pas un nombre) : un segment sans longueur.
    ZeroLength,
    /// Autant de longueurs que de nodes, ou moins d'une : la chaîne et ses longueurs ne vont pas ensemble.
    LengthMismatch,
}

/// La solution d'une patte à deux segments.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TwoBone {
    /// Le genou.
    pub knee: Vec3,
    /// Le pied : la cible quand elle est à portée.
    pub foot: Vec3,
    /// La cible est à portée : entre `|haut − bas|` et `haut + bas` de la hanche.
    pub reached: bool,
}

/// Les longueurs des segments d'une chaîne, lues de ses nodes au repos, de la hanche au pied.
///
/// # Errors
///
/// [`ChainError::TooShort`], [`ChainError::TooManySegments`] ou [`ChainError::ZeroLength`].
pub fn chain_lengths(rest: &[Vec3]) -> Result<Vec<f32>, ChainError> {
    if rest.len() < 2 {
        return Err(ChainError::TooShort);
    }
    if rest.len() - 1 > MAX_SEGMENTS {
        return Err(ChainError::TooManySegments);
    }
    let lengths: Vec<f32> = rest.windows(2).map(|w| (w[1] - w[0]).length()).collect();
    if lengths.iter().any(|l| !l.is_finite() || *l <= DEGENERATE) {
        return Err(ChainError::ZeroLength);
    }
    Ok(lengths)
}

/// La direction unitaire de `delta`, ou [`FALLBACK_AXIS`] s'il est nul.
fn direction(delta: Vec3) -> (Vec3, f32) {
    let length = delta.length();
    if length > DEGENERATE {
        (delta / length, length)
    } else {
        (FALLBACK_AXIS, length)
    }
}

/// La direction du pli : `bend` privé de sa part le long de `axis` (unitaire), unitaire. Quand `bend` est parallèle à
/// la patte, une perpendiculaire fixe, pour que la réponse reste définie et la même partout.
fn bend_direction(axis: Vec3, bend: Vec3) -> Vec3 {
    let perpendicular = bend - axis * bend.dot(axis);
    let length = perpendicular.length();
    if length > DEGENERATE && length.is_finite() {
        return perpendicular / length;
    }
    let candidate = axis.cross(Vec3::X);
    let candidate = if candidate.length() > 0.1 {
        candidate
    } else {
        axis.cross(Vec3::Z)
    };
    candidate / candidate.length()
}

/// La patte à deux segments, par la solution analytique : le genou est dans le plan de la hanche, de la cible et de
/// `bend`, du côté de `bend`. Hors de portée, la patte se tend vers la cible (trop loin) ou s'arrête sur la droite à sa
/// portée minimale (trop près).
#[must_use]
pub fn solve_two_bone(hip: Vec3, target: Vec3, upper: f32, lower: f32, bend: Vec3) -> TwoBone {
    let (axis, distance) = direction(target - hip);
    let shortest = (upper - lower).abs();
    let longest = upper + lower;
    let (reach, reached) = if distance > longest {
        (longest, false)
    } else if distance < shortest {
        (shortest, false)
    } else {
        (distance, true)
    };
    let side = bend_direction(axis, bend);
    if reach <= DEGENERATE {
        // Deux segments égaux repliés sur la hanche : le genou part du côté du pli.
        return TwoBone {
            knee: hip + side * upper,
            foot: if reached { target } else { hip },
            reached,
        };
    }
    // Loi des cosinus sans cosinus : `along` est la projection du genou sur l'axe, `out` son écart à l'axe.
    let along = (upper * upper - lower * lower + reach * reach) / (2.0 * reach);
    // Hors de portée, la patte est droite : l'écart arrondi de `upper² − along²` (de l'ordre de 10⁻⁷) en donnerait un
    // de 3·10⁻⁴ par la racine.
    let out = if reached {
        (upper * upper - along * along).max(0.0).sqrt()
    } else {
        0.0
    };
    TwoBone {
        knee: hip + axis * along + side * out,
        foot: if reached { target } else { hip + axis * reach },
        reached,
    }
}

/// Pose une chaîne de la hanche (`joints[0]`, qui ne bouge pas) vers `target`, en gardant ses longueurs ; rend si le
/// pied atteint la cible. Les autres points de `joints` sont réécrits : la réponse ne dépend pas de la pose précédente.
///
/// - un segment : pointé vers la cible ;
/// - deux : [`solve_two_bone`] ;
/// - plus : une première pose pliée en arc dans le plan de la cible et de `bend`, puis `iterations` tours de FABRIK
///   (aller du pied, retour de la hanche), qui gardent la chaîne dans ce plan. Hors de portée : tendue vers la cible.
///
/// # Errors
///
/// [`ChainError::LengthMismatch`] si `lengths` n'a pas un élément de moins que `joints`, [`ChainError::TooShort`],
/// [`ChainError::TooManySegments`], [`ChainError::ZeroLength`].
pub fn solve_chain(
    joints: &mut [Vec3],
    lengths: &[f32],
    target: Vec3,
    bend: Vec3,
    iterations: u32,
) -> Result<bool, ChainError> {
    if lengths.is_empty() || joints.len() != lengths.len() + 1 {
        return Err(if joints.len() < 2 {
            ChainError::TooShort
        } else {
            ChainError::LengthMismatch
        });
    }
    if lengths.len() > MAX_SEGMENTS {
        return Err(ChainError::TooManySegments);
    }
    if lengths.iter().any(|l| !l.is_finite() || *l <= DEGENERATE) {
        return Err(ChainError::ZeroLength);
    }
    let hip = joints[0];
    let segments = lengths.len();
    let (axis, distance) = direction(target - hip);
    if segments == 1 {
        joints[1] = hip + axis * lengths[0];
        return Ok((distance - lengths[0]).abs() <= REACH_TOLERANCE);
    }
    if segments == 2 {
        let solution = solve_two_bone(hip, target, lengths[0], lengths[1], bend);
        joints[1] = solution.knee;
        joints[2] = solution.foot;
        return Ok(solution.reached);
    }
    let total: f32 = lengths.iter().sum();
    if distance >= total {
        for i in 1..=segments {
            joints[i] = joints[i - 1] + axis * lengths[i - 1];
        }
        return Ok(distance - total <= REACH_TOLERANCE);
    }
    // Première pose : un arc de parabole dans le plan (axe, pli), de la hanche à la cible, d'autant plus bombé que la
    // cible est proche ; ses points sont répartis selon les longueurs cumulées.
    let side = bend_direction(axis, bend);
    let bulge = 0.5 * (total * total - distance * distance).max(0.0).sqrt();
    let mut covered = 0.0;
    for i in 1..segments {
        covered += lengths[i - 1];
        let t = covered / total;
        joints[i] = hip + axis * (distance * t) + side * (4.0 * bulge * t * (1.0 - t));
    }
    joints[segments] = target;
    for _ in 0..iterations {
        joints[segments] = target;
        for i in (0..segments).rev() {
            let (dir, _) = direction(joints[i] - joints[i + 1]);
            joints[i] = joints[i + 1] + dir * lengths[i];
        }
        joints[0] = hip;
        for i in 1..=segments {
            let (dir, _) = direction(joints[i] - joints[i - 1]);
            joints[i] = joints[i - 1] + dir * lengths[i - 1];
        }
    }
    Ok((joints[segments] - target).length() <= REACH_TOLERANCE)
}

/// La plus petite rotation qui porte la direction `from` sur la direction `to`, sans trigonométrie : pour orienter un
/// segment de sa direction au repos vers sa direction posée. Identité si l'une est nulle ; un demi-tour autour d'une
/// perpendiculaire fixe si elles sont opposées.
#[must_use]
pub fn rotation_between(from: Vec3, to: Vec3) -> Quat {
    let (a, b) = (from.length(), to.length());
    if !a.is_finite() || !b.is_finite() || a <= DEGENERATE || b <= DEGENERATE {
        return Quat::IDENTITY;
    }
    let (u, v) = (from / a, to / b);
    let cos = u.dot(v);
    let (x, y, z, w) = if cos < -1.0 + 1.0e-6 {
        let axis = bend_direction(u, Vec3::ZERO);
        (axis.x, axis.y, axis.z, 0.0)
    } else {
        // q = (u × v, 1 + u·v), normalisé : le demi-angle sans le calculer.
        let c = u.cross(v);
        (c.x, c.y, c.z, 1.0 + cos)
    };
    // Normalisé composante par composante, dans un ordre fixe (non par le produit scalaire SIMD de `Quat`).
    let norm = (x * x + y * y + z * z + w * w).sqrt();
    Quat::from_xyzw(x / norm, y / norm, z / norm, w / norm)
}

// ---------------------------------------------------------------------------------------------------------------------
// Le cycle (D2, D3)
// ---------------------------------------------------------------------------------------------------------------------

/// Ramène une phase dans [0, 1).
fn wrap(phase: f32) -> f32 {
    let wrapped = phase - phase.floor();
    if wrapped >= 1.0 {
        0.0
    } else {
        wrapped
    }
}

/// La phase du cycle après `dt` secondes, pour une allure de période `period` : dans [0, 1). À reculons si `dt` est
/// négatif ; figée si la période n'est pas positive ou si un argument n'est pas un nombre fini.
#[must_use]
pub fn advance_phase(phase: f32, dt: f32, period: f32) -> f32 {
    if !period.is_finite() || period <= 0.0 || !dt.is_finite() || !phase.is_finite() {
        return phase;
    }
    wrap(phase + dt / period)
}

/// La phase d'une patte, décalée de `offset` (le `phase` de son allure) sur celle du cycle : dans [0, 1).
#[must_use]
pub fn leg_phase(cycle: f32, offset: f32) -> f32 {
    wrap(cycle + offset)
}

/// Où en est une patte de son cycle.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum LegStage {
    /// Au sol, de 0 (posée) à 1 (levée) : elle porte et pousse.
    Stance {
        /// L'avancement de l'appui, dans [0, 1).
        progress: f32,
    },
    /// En l'air, de 0 (levée) à 1 (posée) : elle ne porte rien.
    Swing {
        /// L'avancement du vol, dans [0, 1).
        progress: f32,
    },
}

/// L'étape d'une patte à sa phase : l'appui occupe la fraction `duty` du cycle, depuis 0, le vol le reste. `duty` est
/// borné à [0, 1] ; sous 0,5, des instants peuvent n'avoir aucun pied au sol (une course).
#[must_use]
pub fn stage(leg_phase: f32, duty: f32) -> LegStage {
    let duty = if duty > 0.0 { duty.min(1.0) } else { 0.0 };
    if leg_phase < duty {
        LegStage::Stance {
            progress: leg_phase / duty,
        }
    } else {
        LegStage::Swing {
            progress: (leg_phase - duty) / (1.0 - duty),
        }
    }
}

/// Le point d'un pied en vol : de `from` (où il s'est levé) à `to` (où il se pose), en ligne droite, levé d'un arc de
/// parabole de hauteur `lift` au milieu, le long de `up`. L'avancement est borné à [0, 1] ; une hauteur négative compte
/// pour nulle : le pied ne passe jamais sous la corde.
#[must_use]
pub fn swing_point(from: Vec3, to: Vec3, progress: f32, lift: f32, up: Vec3) -> Vec3 {
    let s = if progress > 0.0 {
        progress.min(1.0)
    } else {
        0.0
    };
    let lift = if lift > 0.0 { lift } else { 0.0 };
    from + (to - from) * s + up * (lift * 4.0 * s * (1.0 - s))
}

/// L'allure à prendre à la vitesse `speed` (en valeur absolue), parmi des allures de vitesses maximales `max_speeds`,
/// dans l'ordre déclaré ; `current` est l'allure en cours (aucune au départ).
///
/// Les allures se rangent par vitesse maximale croissante, à égalité dans l'ordre déclaré. Sans allure en cours, ou d'un
/// rang inconnu : la première dont la vitesse maximale atteint `speed`, sinon la plus rapide. Sinon on monte tant que
/// `speed` dépasse la vitesse maximale de l'allure courante, et on ne redescend que sous `1 − GAIT_HYSTERESIS` fois celle
/// de l'allure inférieure. Seules les [`MAX_GAITS`] premières allures comptent ; sans allure, 0.
#[must_use]
pub fn select_gait(max_speeds: &[f32], current: Option<usize>, speed: f32) -> usize {
    let count = max_speeds.len().min(MAX_GAITS);
    if count == 0 {
        return 0;
    }
    // Tri par insertion, stable : les rangs déclarés, par vitesse maximale croissante.
    let mut order = [0usize; MAX_GAITS];
    for i in 0..count {
        let mut j = i;
        while j > 0 && max_speeds[order[j - 1]].total_cmp(&max_speeds[i]).is_gt() {
            order[j] = order[j - 1];
            j -= 1;
        }
        order[j] = i;
    }
    let order = &order[..count];
    let speed = speed.abs();
    let Some(mut position) = current.and_then(|c| order.iter().position(|&o| o == c)) else {
        return order
            .iter()
            .copied()
            .find(|&o| max_speeds[o] >= speed)
            .unwrap_or(order[count - 1]);
    };
    while position + 1 < count && speed > max_speeds[order[position]] {
        position += 1;
    }
    while position > 0 && speed < (1.0 - GAIT_HYSTERESIS) * max_speeds[order[position - 1]] {
        position -= 1;
    }
    order[position]
}

/// Où poser un pied, relativement au point du sol sous sa hanche (ADR-219 D2) : son point neutre `neutral` (le
/// `stance` de la patte), avancé de la vitesse de la hanche `velocity` pendant la moitié de l'appui (`stance_time` :
/// `duty · period`), pour que le pied passe sous la hanche au milieu de l'appui, puis corrigé de l'écart à la vitesse
/// voulue `desired` par le gain `√(h / g)` (`h` : hauteur de la hanche, `g` : gravité), qui pose le pied plus loin pour
/// freiner un corps trop rapide et plus près pour l'accélérer. Sans hauteur ou sans gravité, pas de correction.
#[must_use]
pub fn foot_target(
    neutral: Vec3,
    velocity: Vec3,
    desired: Vec3,
    stance_time: f32,
    hip_height: f32,
    gravity: f32,
) -> Vec3 {
    let mut target = neutral + velocity * (stance_time * 0.5);
    if hip_height > 0.0 && gravity > 0.0 {
        target += (velocity - desired) * (hip_height / gravity).sqrt();
    }
    target
}

/// Le nombre de phases que [`match_phase`] essaie, également réparties sur le cycle.
pub const PHASE_CANDIDATES: u32 = 64;

/// La plus grande part de vol qu'un changement d'allure peut couper (voir [`match_phase`]) : un pied en vol que la nouvelle
/// phase met en appui se pose aussitôt à sa cible, et saute de ce qui lui restait de vol. Au-delà, l'allure d'avant tient
/// encore, le temps que ses pattes arrivent au bout de leur étape. Choix de la tranche 5 d'ADR-219 : du pas au trot
/// d'exemple comme du trot au pas, une phase coupe moins de 5 % à chaque demi-cycle.
pub const GAIT_SWITCH_TOLERANCE: f32 = 0.05;

/// Ce que coûte à une patte de passer de l'étape `from` à l'étape `to`, en fraction d'étape : `(coupe, écart)`. La coupe
/// est la part de vol d'un pied qui se pose avant sa cible ; l'écart, un appui qui recule (son pied fera plus de chemin
/// derrière la hanche que son placement ne l'a prévu), ou un vol qui commence en cours ou saute en avant (le pied aura
/// moins de temps pour son pas, sans sauter : son point de levée suit).
fn stage_cost(from: LegStage, to: LegStage) -> (f32, f32) {
    match (from, to) {
        (LegStage::Stance { progress: a }, LegStage::Stance { progress: b }) => {
            (0.0, (a - b).max(0.0))
        }
        (LegStage::Swing { progress: a }, LegStage::Stance { .. }) => (1.0 - a, 0.0),
        (LegStage::Stance { .. }, LegStage::Swing { progress: b }) => (0.0, b),
        (LegStage::Swing { progress: a }, LegStage::Swing { progress: b }) => {
            (0.0, (b - a).max(0.0))
        }
    }
}

/// La phase d'une allure où reprendre le cycle (ADR-219 D3, tranche 5), et la plus grande part de vol qu'elle coupe : au
/// départ d'un marcheur qui se tenait, et au changement d'allure. `current` dit où en est chaque patte. Parmi
/// [`PHASE_CANDIDATES`] phases, celle dont la plus grande coupe est la plus petite, puis le plus grand écart, puis la
/// somme des écarts, puis la première (voir `stage_cost`). Au départ, un pied posé sous sa hanche est au milieu de son
/// appui (0,5) : reprendre là où une patte commence son appui lui ferait faire tout l'appui derrière la hanche (au pas
/// d'exemple, 0,7 m de foulée pour 0,57 m de portée). Au changement d'allure, garder la phase d'avant allonge un appui en
/// cours ou coupe un vol sans que le pied ait été posé ou levé pour cela. `offsets` : le décalage de chaque patte.
#[must_use]
pub fn match_phase(offsets: &[f32], duty: f32, current: &[LegStage]) -> (f32, f32) {
    let mut best = (f32::INFINITY, f32::INFINITY, f32::INFINITY, 0.0f32);
    for step in 0..PHASE_CANDIDATES {
        let phase = step as f32 / PHASE_CANDIDATES as f32;
        let (mut cut, mut worst, mut total) = (0.0f32, 0.0f32, 0.0f32);
        for (&offset, &now) in offsets.iter().zip(current) {
            let (c, gap) = stage_cost(now, stage(leg_phase(phase, offset), duty));
            cut = cut.max(c);
            worst = worst.max(gap);
            total += gap;
        }
        if (cut, worst, total) < (best.0, best.1, best.2) {
            best = (cut, worst, total, phase);
        }
    }
    (best.3, best.0)
}

/// Le point de levée d'où l'arc de [`swing_point`] passe par `foot` à l'avancement `progress` vers `to` : un vol qui
/// commence en cours (reprise du cycle) ou dont la cible change (placement refait) garde le pied où il est, sans saut. À
/// l'avancement 1 ou au-delà, le pied lui-même.
#[must_use]
pub fn swing_origin(foot: Vec3, to: Vec3, progress: f32, lift: f32, up: Vec3) -> Vec3 {
    if progress.is_nan() || progress >= 1.0 {
        return foot;
    }
    let s = if progress > 0.0 { progress } else { 0.0 };
    let lift = if lift > 0.0 { lift } else { 0.0 };
    let arc = up * (lift * 4.0 * s * (1.0 - s));
    (foot - to * s - arc) / (1.0 - s)
}

/// Le chemin de la hanche pendant `time` secondes (ADR-219 D2, tranche 5) : partie à la vitesse `velocity`, elle va vers
/// la vitesse voulue `desired` à l'accélération `max_accel` au plus (le soutien la pousse, borné par le frottement du sol),
/// puis la tient. Rend son déplacement et sa vitesse à la fin. Sans accélération possible, ou sans temps, elle garde sa
/// vitesse. Le placement s'en sert deux fois : pour la hanche au moment où le pied se pose (le vol), et pour le chemin
/// qu'elle fera au-dessus du pied posé (l'appui).
#[must_use]
pub fn hip_travel(velocity: Vec3, desired: Vec3, max_accel: f32, time: f32) -> (Vec3, Vec3) {
    if time.is_nan() || time <= 0.0 {
        return (Vec3::ZERO, velocity);
    }
    let gap = desired - velocity;
    let size = gap.length();
    if max_accel.is_nan() || max_accel <= 0.0 || size == 0.0 {
        return (velocity * time, velocity);
    }
    let reach = size / max_accel;
    if reach >= time {
        let end = velocity + gap * (max_accel * time / size);
        return ((velocity + end) * (0.5 * time), end);
    }
    (
        (velocity + desired) * (0.5 * reach) + desired * (time - reach),
        desired,
    )
}

/// Le point où poser un pied pour qu'il reste à portée tout l'appui (ADR-219 D2, tranche 5) : `offset` est le point voulu,
/// horizontal, relatif au sol sous la hanche au moment de la pose ; `stride` le chemin horizontal de la hanche pendant
/// l'appui ; `radius` la portée horizontale de la patte. Le pied posé en `p` se retrouve, à la levée, en `p − stride`
/// sous la hanche : les deux doivent tenir dans `radius`. Rend `offset` s'il tient, sinon le point admis le plus proche
/// en gardant d'abord l'écart latéral ; si la foulée dépasse deux fois la portée, le milieu de la foulée, le moins
/// mauvais. Un rayon qui n'est pas positif rend `offset`.
#[must_use]
pub fn fit_stride(offset: Vec3, stride: Vec3, radius: f32) -> Vec3 {
    if radius.is_nan() || radius <= 0.0 {
        return offset;
    }
    let length = stride.length();
    if length == 0.0 {
        let size = offset.length();
        return if size > radius {
            offset * (radius / size)
        } else {
            offset
        };
    }
    let along_axis = stride / length;
    if length >= 2.0 * radius {
        return stride * 0.5;
    }
    let along = offset.dot(along_axis);
    let mut side = offset - along_axis * along;
    // Le plus grand écart latéral qui laisse encore place à la foulée : `√(r² − (L/2)²)`.
    let half = 0.5 * length;
    let side_room = (radius * radius - half * half).sqrt();
    let side_size = side.length();
    if side_size > side_room {
        side *= side_room / side_size;
    }
    let room = (radius * radius - side.length_squared()).max(0.0).sqrt();
    // Sans `clamp` : arrondi, `length − room` peut dépasser `room` d'un ulp.
    let along = along.max(length - room).min(room);
    along_axis * along + side
}

/// Pourquoi un point d'appui est refusé (ADR-219 D2, Q3).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FootholdRefusal {
    /// Le rayon n'a rien trouvé : du vide.
    NoGround,
    /// Plus haut que `step_height` au-dessus de l'appui de référence.
    TooHigh,
    /// Plus bas que `step_height` sous l'appui de référence.
    TooLow,
    /// Une pente que le frottement ne tient pas : `tan θ > µ`.
    TooSteep,
}

/// Juge un point d'appui trouvé par un rayon : `hit` est le point touché et la normale du sol (aucun : du vide),
/// `support` le point de référence de l'appui (le sol sous la hanche), `up` le haut unitaire. Admis si sa hauteur est à
/// `step_height` près de la référence et si sa pente tient par le frottement `friction` (`cos θ ≥ 1 / √(1 + µ²)`) : sur
/// la glace, une pente douce se refuse.
///
/// # Errors
///
/// La raison du refus.
pub fn accept_foothold(
    support: Vec3,
    hit: Option<(Vec3, Vec3)>,
    up: Vec3,
    step_height: f32,
    friction: f32,
) -> Result<(), FootholdRefusal> {
    let Some((point, normal)) = hit else {
        return Err(FootholdRefusal::NoGround);
    };
    let rise = (point - support).dot(up);
    if rise > step_height {
        return Err(FootholdRefusal::TooHigh);
    }
    if rise < -step_height {
        return Err(FootholdRefusal::TooLow);
    }
    let length = normal.length();
    let cos = if length > DEGENERATE {
        normal.dot(up) / length
    } else {
        0.0
    };
    let friction = if friction > 0.0 { friction } else { 0.0 };
    if cos.is_nan() || cos < 1.0 / (1.0 + friction * friction).sqrt() {
        return Err(FootholdRefusal::TooSteep);
    }
    Ok(())
}

/// L'assiette selon la pente (ADR-219 D4, tranche 6) : la normale du plan que dessinent des pieds posés, vue du haut
/// `up`, au sens des moindres carrés. Le plan est la hauteur `h = a·x + b·z` des pieds au-dessus du plus bas centroïde,
/// `x` le long de `right`, `z` le long de `forward` ; sa normale est `up − a·right − b·forward`, de norme 1, du côté de
/// `up`. Rien que `+ - * /` et `sqrt` (C-16). `None` sous trois pieds, ou quand ils sont alignés (le plan n'est pas
/// défini : la normale de la verticale s'impose à l'appelant).
#[must_use]
pub fn slope_normal(feet: &[Vec3], right: Vec3, forward: Vec3, up: Vec3) -> Option<Vec3> {
    if feet.len() < 3 {
        return None;
    }
    let count = feet.len() as f32;
    let mut centre = Vec3::ZERO;
    for foot in feet {
        centre += *foot;
    }
    centre /= count;
    let (mut sxx, mut sxz, mut szz, mut sxh, mut szh) = (0.0f32, 0.0f32, 0.0f32, 0.0f32, 0.0f32);
    for foot in feet {
        let d = *foot - centre;
        let (x, z, h) = (d.dot(right), d.dot(forward), d.dot(up));
        sxx += x * x;
        sxz += x * z;
        szz += z * z;
        sxh += x * h;
        szh += z * h;
    }
    let det = sxx * szz - sxz * sxz;
    let scale = sxx + szz;
    if scale <= DEGENERATE || det <= 1.0e-4 * scale * scale {
        return None;
    }
    let a = (sxh * szz - szh * sxz) / det;
    let b = (szh * sxx - sxh * sxz) / det;
    let normal = up - right * a - forward * b;
    let length = normal.length();
    (length > DEGENERATE).then(|| normal / length)
}

#[cfg(test)]
mod slope_tests {
    use super::*;

    #[test]
    fn la_normale_du_plan_de_quatre_pieds_suit_la_pente() {
        // Un plan qui monte de 0,2 par bloc vers l'avant (-Z) : h = -0,2·z.
        let feet: Vec<Vec3> = [(-0.35, -0.5), (0.35, -0.5), (-0.35, 0.5), (0.35, 0.5)]
            .iter()
            .map(|&(x, z)| Vec3::new(x, -0.2 * z, z))
            .collect();
        // `forward` est -Z : un pas vers l'avant monte.
        let normal = slope_normal(&feet, Vec3::X, Vec3::NEG_Z, Vec3::Y).expect("plan");
        let attendu = Vec3::new(0.0, 1.0, 0.2).normalize();
        assert!((normal - attendu).length() < 1e-5, "{normal:?}");
        // La même entrée donne les mêmes bits.
        assert_eq!(
            normal,
            slope_normal(&feet, Vec3::X, Vec3::NEG_Z, Vec3::Y).expect("plan")
        );
    }

    #[test]
    fn deux_pieds_ou_trois_pieds_alignes_ne_dessinent_pas_de_plan() {
        let deux = [Vec3::ZERO, Vec3::X];
        assert_eq!(slope_normal(&deux, Vec3::X, Vec3::NEG_Z, Vec3::Y), None);
        let alignes = [Vec3::ZERO, Vec3::X, Vec3::X * 2.0];
        assert_eq!(slope_normal(&alignes, Vec3::X, Vec3::NEG_Z, Vec3::Y), None);
    }
}

/// Ce que reste une réserve après un sous-pas de marche (ADR-219 D9) : `content` moins la consommation de la courbe à
/// l'effort `effort` (dans [0, 1]), en unités par heure, sur `dt` secondes ; jamais sous zéro. Une courbe vide ne vide
/// rien. La même loi que celle d'un propulseur direct (R-1093).
#[must_use]
pub fn drain(curve: &[[f32; 2]], effort: f32, content: f64, dt: f32) -> f64 {
    let per_hour = f64::from(crate::energy::consumption(curve, effort));
    (content - per_hour / 3600.0 * f64::from(dt)).max(0.0)
}

#[cfg(test)]
mod drain_tests {
    use super::drain;

    #[test]
    fn la_marche_vide_la_reserve_a_la_courbe_et_jamais_sous_zero() {
        let courbe = [[0.0, 0.0], [1.0, 3600.0]];
        // Pleine charge : 3600 unités par heure, une par seconde.
        assert!((drain(&courbe, 1.0, 10.0, 0.5) - 9.5).abs() < 1e-9);
        assert_eq!(drain(&courbe, 0.0, 10.0, 0.5), 10.0);
        assert_eq!(drain(&courbe, 1.0, 0.2, 0.5), 0.0);
        assert_eq!(drain(&[], 1.0, 10.0, 0.5), 10.0);
    }
}
