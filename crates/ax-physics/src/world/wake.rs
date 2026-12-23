//! Le sillage des corps qui traînent (ADR-214 D8, CAP-90).
//!
//! Un corps qui traîne laisse derrière lui, le long de sa vitesse relative à l'air, un cylindre — longueur, rayon — où la
//! traînée d'un autre corps est réduite : de [`Wake::reduction`] à son départ à zéro au bout, linéairement avec la
//! distance. Les sillages se cherchent par une grille spatiale ; au-delà du plafond `physics.wake_max_per_body` pour un
//! corps, les plus proches comptent. Le calcul lit les états du début du sous-pas et suit l'ordre des corps de `rapier` :
//! il ne dépend ni de l'ordre des véhicules ni de celui des tables de hachage, qu'on ne parcourt jamais (R-1020).

use ax_math::Vec3;
use std::collections::HashMap;

use ax_model::dm::vehicle::WakeDesc;

/// Sous cette vitesse relative à l'air, en m/s, un corps ne laisse pas de sillage : sa direction n'est plus définie.
pub(super) const MIN_SPEED: f32 = 1.0;

/// Le plafond de sillages par corps, sans réglage (`physics.wake_max_per_body`).
pub(super) const DEFAULT_MAX_PER_BODY: usize = 4;

/// Côté d'une cellule de la grille, en blocs : plus que le rayon d'un sillage, moins que sa longueur.
const CELL: f32 = 16.0;

/// La longueur d'un sillage sans valeur déclarée, en longueurs de l'emprise du corps : une valeur de départ, non mesurée en
/// vol.
const LENGTH_PER_EXTENT: f32 = 3.0;

/// Plancher des valeurs tirées de l'emprise, en blocs : un corps minuscule laisse tout de même un sillage qui existe.
const MIN_RADIUS: f32 = 0.25;
const MIN_LENGTH: f32 = 1.0;

/// Le sillage d'un corps, résolu : aucune valeur nulle à lire (ADR-214 D8).
#[derive(Debug, Clone, Copy, PartialEq)]
pub(super) struct Wake {
    /// Longueur, en blocs.
    pub length: f32,
    /// Rayon, en blocs.
    pub radius: f32,
    /// Réduction de traînée à son départ, de 0 à 1.
    pub reduction: f32,
    /// Part de cette réduction que subit l'appui d'un corps qui s'y trouve.
    pub downforce: f32,
}

impl Wake {
    /// Résout un sillage déclaré (ou, sans, celui des valeurs par défaut) sur l'emprise du corps, dont `extents` donne les
    /// trois étendues entières, dans n'importe quel ordre. Une longueur ou un rayon à zéro se tire de l'emprise : le rayon
    /// est celui du disque de l'aire des deux plus petites étendues, la longueur [`LENGTH_PER_EXTENT`] fois la plus grande.
    pub(super) fn resolve(desc: Option<&WakeDesc>, extents: Vec3) -> Self {
        let mut sorted = [extents.x.abs(), extents.y.abs(), extents.z.abs()];
        sorted.sort_by(f32::total_cmp);
        let [smallest, middle, largest] = sorted;
        let disc = ((smallest * middle) / std::f32::consts::PI).sqrt();
        let from_footprint = |declared: f32, derived: f32, floor: f32, max: f32| {
            if declared > 0.0 {
                declared.min(max)
            } else {
                derived.max(floor).min(max)
            }
        };
        let desc = desc.copied().unwrap_or(WakeDesc {
            length: 0.0,
            radius: 0.0,
            reduction: WakeDesc::DEFAULT_REDUCTION,
            downforce: 0.0,
        });
        Self {
            length: from_footprint(
                desc.length,
                largest * LENGTH_PER_EXTENT,
                MIN_LENGTH,
                WakeDesc::MAX_LENGTH,
            ),
            radius: from_footprint(desc.radius, disc, MIN_RADIUS, WakeDesc::MAX_RADIUS),
            reduction: desc.reduction.clamp(0.0, 1.0),
            downforce: desc.downforce.clamp(0.0, 1.0),
        }
    }
}

impl Wake {
    /// Le facteur que la réduction subie `reading` impose à l'appui d'un corps de ce sillage : `1 − downforce · reading`, de
    /// 0 à 1. Sans `downforce` déclaré, l'appui ne dépend pas du sillage.
    pub(super) fn downforce_scale(&self, reading: f32) -> f32 {
        (1.0 - self.downforce * reading).clamp(0.0, 1.0)
    }
}

/// Un corps qui laisse un sillage ce sous-pas.
#[derive(Debug, Clone, Copy)]
pub(super) struct Emitter {
    /// L'assembly qui le porte : un corps ne subit pas le sillage de sa propre assembly.
    pub group: u64,
    /// Son centre de masse, au repère local du monde.
    pub origin: Vec3,
    /// La direction du sillage : opposée à sa vitesse relative à l'air, unitaire.
    pub direction: Vec3,
    /// Le sillage résolu.
    pub wake: Wake,
}

/// Les sillages d'un sous-pas, et la grille qui les retrouve.
#[derive(Debug, Default)]
pub(super) struct Wakes {
    emitters: Vec<Emitter>,
    cells: HashMap<[i32; 3], Vec<u32>>,
}

fn cell_of(point: Vec3) -> [i32; 3] {
    [point.x, point.y, point.z].map(|coordinate| (coordinate / CELL).floor() as i32)
}

impl Wakes {
    /// Range les sillages dans la grille, dans l'ordre donné, qui est celui des corps de `rapier`. Un sillage qui n'est pas
    /// fini, ou d'une réduction nulle, n'entre pas.
    pub(super) fn new(emitters: impl IntoIterator<Item = Emitter>) -> Self {
        let mut wakes = Self::default();
        for emitter in emitters {
            let wake = emitter.wake;
            let sound = emitter.origin.is_finite()
                && emitter.direction.is_finite()
                && wake.reduction > 0.0
                && wake.length > 0.0
                && wake.radius > 0.0;
            if !sound {
                continue;
            }
            let end = emitter.origin + emitter.direction * wake.length;
            let margin = Vec3::splat(wake.radius);
            let low = cell_of(emitter.origin.min(end) - margin);
            let high = cell_of(emitter.origin.max(end) + margin);
            let rank = u32::try_from(wakes.emitters.len()).unwrap_or(u32::MAX);
            for x in low[0]..=high[0] {
                for y in low[1]..=high[1] {
                    for z in low[2]..=high[2] {
                        wakes.cells.entry([x, y, z]).or_default().push(rank);
                    }
                }
            }
            wakes.emitters.push(emitter);
        }
        wakes
    }

    /// Vrai sans aucun sillage ce sous-pas.
    pub(super) fn is_empty(&self) -> bool {
        self.emitters.is_empty()
    }

    /// La réduction de traînée qu'un corps subit en `point`, de 0 à 1 : celle des sillages où il se trouve, les `max` plus
    /// proches de leur départ, composées en `1 − Π(1 − rᵢ)` dans l'ordre de leur éloignement. Le corps lui-même, et les
    /// corps de son assembly, n'en subissent pas.
    pub(super) fn reduction_at(&self, group: u64, point: Vec3, max: usize) -> f32 {
        let Some(candidates) = self.cells.get(&cell_of(point)) else {
            return 0.0;
        };
        // (distance le long du sillage, rang de l'émetteur, réduction) : l'ordre est total, donc le résultat aussi.
        let mut inside: Vec<(f32, u32, f32)> = Vec::new();
        for &rank in candidates {
            let emitter = &self.emitters[rank as usize];
            if emitter.group == group {
                continue;
            }
            let relative = point - emitter.origin;
            let along = relative.dot(emitter.direction);
            if along <= 0.0 || along > emitter.wake.length {
                continue;
            }
            let across = (relative - emitter.direction * along).length();
            if across > emitter.wake.radius {
                continue;
            }
            let reduction = emitter.wake.reduction * (1.0 - along / emitter.wake.length);
            inside.push((along, rank, reduction));
        }
        inside.sort_by(|a, b| a.0.total_cmp(&b.0).then(a.1.cmp(&b.1)));
        // Des multiplications et des soustractions simples, sans `mul_add` (INV-14).
        let kept = inside
            .iter()
            .take(max.max(1))
            .fold(1.0_f32, |kept, (_, _, reduction)| kept * (1.0 - reduction));
        (1.0 - kept).clamp(0.0, 1.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn emitter(group: u64, origin: Vec3, wake: Wake) -> Emitter {
        Emitter {
            group,
            origin,
            direction: Vec3::Z,
            wake,
        }
    }

    fn wake(length: f32, radius: f32, reduction: f32) -> Wake {
        Wake {
            length,
            radius,
            reduction,
            downforce: 0.0,
        }
    }

    #[test]
    fn la_reduction_decroit_avec_la_distance_et_s_arrete_au_bout() {
        let wakes = Wakes::new([emitter(1, Vec3::ZERO, wake(10.0, 1.0, 0.4))]);
        let at = |z: f32| wakes.reduction_at(2, Vec3::new(0.0, 0.0, z), 4);
        assert!(
            (at(0.0) - 0.0).abs() < 1.0e-6,
            "au départ même, derrière rien"
        );
        assert!((at(1.0) - 0.4 * 0.9).abs() < 1.0e-6);
        assert!((at(5.0) - 0.2).abs() < 1.0e-6);
        assert!(at(10.5) == 0.0, "au-delà de la longueur");
        assert!(at(-1.0) == 0.0, "devant l'émetteur, pas de sillage");
    }

    #[test]
    fn hors_du_rayon_ou_dans_son_assembly_rien() {
        let wakes = Wakes::new([emitter(1, Vec3::ZERO, wake(10.0, 1.0, 0.4))]);
        assert!(wakes.reduction_at(2, Vec3::new(1.5, 0.0, 3.0), 4) == 0.0);
        assert!(wakes.reduction_at(2, Vec3::new(0.9, 0.0, 3.0), 4) > 0.0);
        assert!(
            wakes.reduction_at(1, Vec3::new(0.0, 0.0, 3.0), 4) == 0.0,
            "sa propre assembly"
        );
    }

    #[test]
    fn le_plafond_garde_les_plus_proches_et_l_ordre_ne_change_rien() {
        let near = emitter(1, Vec3::new(0.0, 0.0, -2.0), wake(10.0, 1.0, 0.5));
        let mid = emitter(3, Vec3::new(0.0, 0.0, -4.0), wake(10.0, 1.0, 0.5));
        let far = emitter(4, Vec3::new(0.0, 0.0, -6.0), wake(10.0, 1.0, 0.5));
        let point = Vec3::ZERO;
        let all = Wakes::new([near, mid, far]).reduction_at(9, point, 3);
        let two = Wakes::new([near, mid, far]).reduction_at(9, point, 2);
        assert!(
            all > two,
            "un sillage de plus réduit davantage : {all} contre {two}"
        );
        let wanted = 1.0 - (1.0 - 0.5 * 0.8) * (1.0 - 0.5 * 0.6);
        assert!(
            (two - wanted).abs() < 1.0e-6,
            "les deux plus proches : {two} contre {wanted}"
        );
        let permuted = Wakes::new([far, near, mid]).reduction_at(9, point, 2);
        assert!(
            (permuted - two).abs() < 1.0e-6,
            "l'ordre des émetteurs ne change que le rang, pas les distances"
        );
    }

    #[test]
    fn l_appui_baisse_de_la_part_declaree_de_la_reduction() {
        let sans = wake(10.0, 1.0, 0.4);
        assert!(
            sans.downforce_scale(0.3) == 1.0,
            "sans part déclarée, rien ne change"
        );
        let avec = Wake {
            downforce: 0.5,
            ..sans
        };
        assert!((avec.downforce_scale(0.3) - 0.85).abs() < 1.0e-6);
        assert!(avec.downforce_scale(0.0) == 1.0 && avec.downforce_scale(1.0) == 0.5);
    }

    #[test]
    fn un_sillage_resolu_tire_ses_valeurs_de_l_emprise() {
        let resolved = Wake::resolve(None, Vec3::new(1.8, 1.4, 4.5));
        assert!(
            (resolved.length - 13.5).abs() < 1.0e-5,
            "3 fois la plus grande étendue"
        );
        let disc = (1.8_f32 * 1.4 / std::f32::consts::PI).sqrt();
        assert!((resolved.radius - disc).abs() < 1.0e-5);
        assert!((resolved.reduction - WakeDesc::DEFAULT_REDUCTION).abs() < 1.0e-9);
        let declared = Wake::resolve(
            Some(&WakeDesc {
                length: 20.0,
                radius: 0.0,
                reduction: 0.0,
                downforce: 0.5,
            }),
            Vec3::new(1.8, 1.4, 4.5),
        );
        assert!(
            (declared.length - 20.0).abs() < 1.0e-6,
            "une longueur déclarée prime"
        );
        assert!(
            (declared.radius - disc).abs() < 1.0e-5,
            "un rayon nul est tiré de l'emprise"
        );
        assert!(
            declared.reduction == 0.0,
            "une réduction nulle coupe le sillage"
        );
        assert!(Wakes::new([emitter(1, Vec3::ZERO, declared)]).is_empty());
        let tiny = Wake::resolve(None, Vec3::ZERO);
        assert!(
            tiny.radius >= MIN_RADIUS && tiny.length >= MIN_LENGTH,
            "un corps sans emprise laisse un sillage"
        );
    }
}
