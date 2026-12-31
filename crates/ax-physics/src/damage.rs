//! C-35, la répartition de l'énergie d'un impact (13.3, R-1130, R-1140, R-1160, ADR-236 D2, D3) : des fonctions pures,
//! en arithmétique scalaire, sans FMA ni ordre dépendant d'une table de hachage (R-510).
//!
//! L'état — la santé des parts, leur file d'attente, les rapports — vit dans `world/damage.rs` ; ici, ce qui se calcule
//! d'un impact et d'un matériau, et qu'un test peut juger seul.

use ax_math::Vec3;
use ax_model::dm::damage::{part_stage, DamageZoneDesc, PartDamageDesc, MAX_ZONE_DEPTH};
use ax_model::dm::impact::{impact_flags, ImpactOrigin};
use ax_model::dm::physics::{material_flags, PhysicsMaterial};
use ax_model::dm::scene::NONE_U16;

/// Les réglages de la chaîne de dommage (`damage.*`, `budgets.damage_ns_per_tick`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DamageSettings {
    /// `damage.enabled`.
    pub enabled: bool,
    /// `damage.max_assemblies_per_tick` : assemblies servies par tick (13.6).
    pub max_assemblies: usize,
    /// `damage.pending_queue_max` : impacts en attente, au plus (R-1190).
    pub queue_max: usize,
    /// `budgets.damage_ns_per_tick` : temps de la chaîne, en nanosecondes ; `0` le désactive.
    pub budget_ns: u64,
    /// `damage.max_propagation_depth` (R-1150).
    pub max_depth: u32,
    /// `damage.energy_per_health_point` : joules qui valent un point de vie (ADR-236 D2).
    pub energy_per_health: f32,
    /// `damage.stage_hysteresis` : ce dont la santé doit dépasser un seuil pour que l'étape s'allège (13.3, étape 7).
    pub hysteresis: f32,
    /// `damage.default_shear_ratio` : le rapport de cisaillement qu'un matériau ne déclare pas.
    pub shear_ratio: f32,
    /// `damage.explosion_sample_area` : l'aire qu'un point d'échantillonnage d'explosion représente, en m².
    pub explosion_sample_area: f32,
    /// `damage.explosion_internal_occlusion` : la part d'énergie qui passe une autre pièce de la même assembly.
    pub explosion_occlusion: f32,
}

impl Default for DamageSettings {
    fn default() -> Self {
        Self {
            enabled: true,
            max_assemblies: 64,
            queue_max: 4096,
            budget_ns: 1_000_000,
            max_depth: 4,
            energy_per_health: 5000.0,
            hysteresis: 0.02,
            shear_ratio: 0.6,
            explosion_sample_area: 0.5,
            explosion_occlusion: 0.5,
        }
    }
}

/// Ce que C-35 lit d'un matériau (13.3) : sans table, ou sans matériau, l'acier générique du moteur.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DamageMaterial {
    /// `hardness`, `[0, 1]` : la résistance à la rayure.
    pub hardness: f32,
    /// La ductilité : `plasticity`, `[0, 1]`.
    pub ductility: f32,
    /// `yield_strength`, Pa.
    pub yield_strength: f32,
    /// `fracture_strength`, Pa.
    pub fracture_strength: f32,
    /// `damage_multiplier`.
    pub multiplier: f32,
    /// `burn_threshold`, J : l'énergie thermique avant que le feu ne ronge la structure d'un matériau inflammable.
    pub burn_threshold: f32,
    /// `flags`, voir [`material_flags`].
    pub flags: u32,
}

impl Default for DamageMaterial {
    fn default() -> Self {
        Self {
            hardness: 0.7,
            ductility: 0.6,
            yield_strength: 2.5e8,
            fracture_strength: 4.0e8,
            multiplier: 1.0,
            burn_threshold: 0.0,
            flags: 0,
        }
    }
}

impl DamageMaterial {
    /// Ce que dit une entrée de la table de la session. Une résistance nulle ou non finie est gardée : la répartition la lit
    /// comme « dépassée » (une valeur absente ne protège pas) ; un multiplicateur non fini ou négatif prend la valeur
    /// générique, un champ `[0, 1]` hors de son intervalle y est ramené.
    #[must_use]
    pub fn from_table(material: &PhysicsMaterial) -> Self {
        let unit = |value: f32, fallback: f32| {
            if value.is_finite() {
                value.clamp(0.0, 1.0)
            } else {
                fallback
            }
        };
        let generic = Self::default();
        Self {
            hardness: unit(material.hardness, generic.hardness),
            ductility: unit(material.plasticity, generic.ductility),
            yield_strength: material.yield_strength,
            fracture_strength: material.fracture_strength,
            multiplier: if material.damage_multiplier.is_finite()
                && material.damage_multiplier >= 0.0
            {
                material.damage_multiplier
            } else {
                generic.multiplier
            },
            burn_threshold: if material.burn_threshold.is_finite() {
                material.burn_threshold.max(0.0)
            } else {
                0.0
            },
            flags: material.flags,
        }
    }
}

/// Ce que C-35 répartit d'un impact.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Share {
    /// L'énergie apportée par l'impact.
    pub energy: f32,
    /// Celle de **tout** le creux d'une charge tenue, ce pas compris ; `0` pour un choc (R-2287).
    pub reached: f32,
    /// La part du frottement dans l'énergie, dans `[0, 1]`.
    pub shear: f32,
    /// Son aire de contact, en m².
    pub area: f32,
    /// L'épaisseur apparente de la région touchée, en m.
    pub thickness: f32,
    /// Le produit des `multiplier` de la zone et de ses parents.
    pub zone_multiplier: f32,
    /// Le produit de leurs `deform_multiplier`.
    pub deform_multiplier: f32,
    /// Les drapeaux de l'impact.
    pub flags: u8,
    /// Son origine.
    pub origin: u8,
}

/// La répartition d'un impact (13.3, étapes 1 à 3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Split {
    /// `E_eff`, après les multiplicateurs.
    pub effective: f32,
    /// La contrainte apparente, en Pa.
    pub sigma: f32,
    /// `E_def` : l'énergie que C-42 recevra.
    pub deform: f32,
    /// L'énergie du dommage structurel (C-43).
    pub structure: f32,
    /// L'énergie d'usure (C-47).
    pub surface: f32,
    /// Ce qui se dissipe : son, chaleur, mouvement.
    pub lost: f32,
}

/// La contrainte apparente `sigma = E_eff / (A · épaisseur)` (13.3, étape 2), bornée aux `f32` finis.
#[must_use]
pub fn stress(effective: f32, area: f32, thickness: f32) -> f32 {
    let volume = (area * thickness).max(f32::MIN_POSITIVE);
    let sigma = effective / volume;
    if sigma.is_finite() {
        sigma
    } else {
        f32::MAX
    }
}

/// Le rapport d'une contrainte à une résistance, dans `[0, 1]` ; une résistance nulle ou non finie est dépassée.
fn ratio(sigma: f32, strength: f32) -> f32 {
    if strength.is_finite() && strength > 0.0 {
        (sigma / strength).clamp(0.0, 1.0)
    } else {
        1.0
    }
}

/// La part d'une énergie qui creuse quand `shear` en est du frottement : le frottement n'y compte que jusqu'à hauteur de ce qui
/// appuie (R-2288).
///
/// Une énergie est une force fois un chemin, et une coque qui racle glisse de mètres pour quelques millimètres enfoncés : son
/// frottement porte presque toute l'énergie sans creuser davantage. Compté en entier, il poussait la tôle le long d'elle-même
/// jusqu'à sa borne.
#[must_use]
pub fn pressing_share(shear: f32) -> f32 {
    if shear > 0.5 {
        (2.0 * (1.0 - shear)).clamp(0.0, 1.0)
    } else {
        1.0
    }
}

/// Répartit l'énergie d'un impact entre déformation, structure, surface et perte (13.3).
///
/// - **Frottement** (R-2288) : au-delà de ce qui appuie, il use la surface et ne creuse pas ([`pressing_share`]).
/// - `BRITTLE` (R-1130) : la part de déformation passe à la structure ; `NON_DEFORMABLE` (R-1140) : elle disparaît sans
///   transfert. Un matériau qui est les deux se casse (le transfert a lieu d'abord).
/// - **Charge tenue** (`CRUSH` et `CONTINUOUS`, ADR-236 D2) : l'énergie est celle qui creuse exactement l'écart (ADR-235
///   D4), elle va **entière** à la déformation, sans multiplicateur, et rien d'autre ne la compte (R-1160) ; seule la
///   santé lit `E_eff`. Sa contrainte est celle de tout le creux ([`Share::reached`], R-2287).
/// - **Chaleur** (`THERMAL`, R-1181) : rien ne se déforme ; la chaleur use la surface, et ronge la structure d'un matériau
///   `FLAMMABLE` au-delà de son `burn_threshold`.
#[must_use]
pub fn distribute(share: &Share, law: &DamageMaterial, settings: &DamageSettings) -> Split {
    let effective = share.energy * share.zone_multiplier * law.multiplier;
    let thermal = share.flags & impact_flags::THERMAL != 0;
    let held = share.flags & impact_flags::CONTINUOUS != 0
        && share.origin == ImpactOrigin::Crush as u8
        && !thermal;
    let bearing = if held && share.reached > effective {
        share.reached
    } else {
        effective
    };
    let sigma = stress(bearing, share.area, share.thickness);
    let mut deform = ratio(sigma, law.yield_strength) * law.ductility;
    let mut structure = ratio(sigma, law.fracture_strength);
    let mut surface = (1.0 - law.hardness).clamp(0.0, 1.0) * settings.shear_ratio.clamp(0.0, 1.0);
    let sum = deform + structure + surface;
    if sum > 1.0 {
        deform /= sum;
        structure /= sum;
        surface /= sum;
    }
    let non_deformable = law.flags & material_flags::NON_DEFORMABLE != 0;
    if !non_deformable {
        let pressed = deform * pressing_share(share.shear);
        surface += deform - pressed;
        deform = pressed;
    }
    if thermal {
        // La chaleur ne cabosse pas : la part de déformation s'en va en usure, la structure ne cède que si la matière brûle.
        surface += deform;
        deform = 0.0;
        let burns = law.flags & material_flags::FLAMMABLE != 0 && effective >= law.burn_threshold;
        if !burns {
            structure = 0.0;
        }
    }
    if law.flags & material_flags::BRITTLE != 0 {
        structure += deform;
        deform = 0.0;
    }
    if non_deformable {
        deform = 0.0;
    }
    let lost_fraction = (1.0 - (deform + structure + surface)).max(0.0);
    let mut out = Split {
        effective,
        sigma,
        deform: effective * deform * share.deform_multiplier,
        structure: effective * structure,
        surface: effective * surface,
        lost: effective * lost_fraction,
    };
    if held {
        // L'énergie entière creuse l'écart ; un matériau fragile la rend à sa structure, un non déformable la perd.
        if law.flags & material_flags::BRITTLE != 0 {
            out.structure = effective;
            out.deform = 0.0;
            out.surface = 0.0;
            out.lost = 0.0;
        } else if non_deformable {
            out.deform = 0.0;
            out.structure = 0.0;
            out.surface = 0.0;
            out.lost = effective;
        } else {
            // L'écart que l'énergie creuse est tout son effet : la compter aussi en structure ou en usure la verserait deux fois.
            out.deform = share.energy;
            out.structure = 0.0;
            out.surface = 0.0;
            out.lost = 0.0;
        }
    }
    out
}

/// Les multiplicateurs de la chaîne de zones qui part de `zone` : `(multiplier, deform_multiplier)`, produits sur
/// [`MAX_ZONE_DEPTH`] niveaux au plus. Une zone inconnue vaut `(1, 1)`.
#[must_use]
pub fn zone_chain(zones: &[DamageZoneDesc], zone: u16) -> (f32, f32) {
    let mut multiplier = 1.0;
    let mut deform = 1.0;
    let mut at = zone;
    for _ in 0..MAX_ZONE_DEPTH {
        let Some(entry) = zones.get(usize::from(at)) else {
            break;
        };
        multiplier *= entry.multiplier;
        deform *= entry.deform_multiplier;
        if entry.parent == NONE_U16 {
            break;
        }
        at = entry.parent;
    }
    (multiplier, deform)
}

/// L'étape qu'impose la santé seule : le nombre de seuils franchis, `DESTROYED` à santé nulle.
fn level(fraction: f32, scratched: f32, damaged: f32, heavy: f32) -> u8 {
    if fraction <= 0.0 {
        part_stage::DESTROYED
    } else if fraction < heavy {
        part_stage::HEAVY
    } else if fraction < damaged {
        part_stage::DAMAGED
    } else if fraction < scratched {
        part_stage::SCRATCHED
    } else {
        part_stage::INTACT
    }
}

/// L'étape d'une part (13.3, étape 7) : `current` est celle d'avant, `fraction` la santé restante dans `[0, 1]`.
///
/// Un dommage aggrave l'étape dès que la santé franchit un seuil. L'étape ne s'allège (une réparation, une santé rendue)
/// que lorsque la santé dépasse le seuil de `hysteresis` : une santé qui oscille de part et d'autre d'un seuil ne fait pas
/// osciller l'étape. `DETACHED` (M7) est gardée telle quelle : la santé ne la défait pas.
#[must_use]
pub fn stage_for(fraction: f32, current: u8, part: &PartDamageDesc, hysteresis: f32) -> u8 {
    if current == part_stage::DETACHED {
        return current;
    }
    let fraction = if fraction.is_finite() {
        fraction.clamp(0.0, 1.0)
    } else {
        0.0
    };
    let raw = level(fraction, part.scratched, part.damaged, part.heavy);
    if raw >= current {
        return raw;
    }
    let lift = hysteresis.clamp(0.0, 1.0);
    let held = level(
        fraction,
        (part.scratched + lift).min(1.0),
        (part.damaged + lift).min(1.0),
        (part.heavy + lift).min(1.0),
    );
    current.min(raw.max(held))
}

/// Le nombre de points d'échantillonnage d'une explosion (13.2, normatif) : `K = clamp(surface apparente / aire par point, 4, 64)`.
/// Une aire non finie ou une aire par point nulle donnent le plancher.
#[must_use]
pub fn sample_count(apparent_area: f32, sample_area: f32) -> usize {
    if !(apparent_area.is_finite() && sample_area.is_finite() && sample_area > 0.0) {
        return MIN_SAMPLES;
    }
    // Le transtypage sature : une énorme aire donne le plafond.
    ((apparent_area / sample_area).ceil() as usize).clamp(MIN_SAMPLES, MAX_SAMPLES)
}

/// Le moins de points qu'une explosion échantillonne sur une assembly.
pub const MIN_SAMPLES: usize = 4;
/// Le plus de points qu'une explosion échantillonne sur une assembly.
pub const MAX_SAMPLES: usize = 64;

/// `count` directions réparties à peu près également sur la sphère (spirale de Fibonacci) : les directions où l'on prend
/// les points de l'enveloppe convexe. L'ordre est fixe.
#[must_use]
pub fn fibonacci_directions(count: usize) -> Vec<Vec3> {
    let golden = core::f32::consts::PI * (3.0 - 5.0f32.sqrt());
    let total = count.max(1) as f32;
    (0..count)
        .map(|index| {
            let y = 1.0 - 2.0 * (index as f32 + 0.5) / total;
            let ring = (1.0 - y * y).max(0.0).sqrt();
            let angle = golden * index as f32;
            Vec3::new(ring * angle.cos(), y, ring * angle.sin())
        })
        .collect()
}

/// L'aire que `points` couvrent vue le long de `axis` : l'aire de l'enveloppe convexe de leur projection (13.2, étape 2).
#[must_use]
pub fn projected_area(points: &[Vec3], axis: Vec3) -> f32 {
    let axis = axis.try_normalize().unwrap_or(Vec3::Y);
    let helper = if axis.y.abs() < 0.9 { Vec3::Y } else { Vec3::X };
    let u = axis.cross(helper).normalize();
    let v = axis.cross(u);
    let mut flat: Vec<[f32; 2]> = points.iter().map(|p| [p.dot(u), p.dot(v)]).collect();
    flat.sort_by(|a, b| a[0].total_cmp(&b[0]).then(a[1].total_cmp(&b[1])));
    flat.dedup();
    if flat.len() < 3 {
        return 0.0;
    }
    let cross = |o: [f32; 2], a: [f32; 2], b: [f32; 2]| {
        (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    };
    let mut hull: Vec<[f32; 2]> = Vec::with_capacity(flat.len() * 2);
    for &p in &flat {
        while hull.len() >= 2 && cross(hull[hull.len() - 2], hull[hull.len() - 1], p) <= 0.0 {
            hull.pop();
        }
        hull.push(p);
    }
    let lower = hull.len() + 1;
    for &p in flat.iter().rev().skip(1) {
        while hull.len() >= lower && cross(hull[hull.len() - 2], hull[hull.len() - 1], p) <= 0.0 {
            hull.pop();
        }
        hull.push(p);
    }
    hull.pop();
    let mut twice = 0.0;
    for (index, a) in hull.iter().enumerate() {
        let b = hull[(index + 1) % hull.len()];
        twice += a[0] * b[1] - b[0] * a[1];
    }
    (twice * 0.5).abs()
}

/// L'atténuation d'une explosion à `distance` de son centre, pour une portée `diameter` : `(v² + v) / 2` avec
/// `v = 1 − distance / diameter`, nulle au-delà de la portée (13.2, étape 4).
#[must_use]
pub fn attenuation(distance: f32, diameter: f32) -> f32 {
    if !(distance.is_finite() && diameter.is_finite() && diameter > 0.0) {
        return 0.0;
    }
    let v = (1.0 - distance / diameter).clamp(0.0, 1.0);
    (v * v + v) * 0.5
}

/// Les noms que la definition donne aux étapes : voir [`part_stage::NAMES`].
#[must_use]
pub fn stage_name(stage: u8) -> &'static str {
    part_stage::NAMES
        .get(usize::from(stage))
        .copied()
        .unwrap_or("?")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn steel() -> DamageMaterial {
        DamageMaterial {
            hardness: 0.5,
            ductility: 0.5,
            yield_strength: 1.0e6,
            fracture_strength: 4.0e6,
            multiplier: 1.0,
            burn_threshold: 0.0,
            flags: 0,
        }
    }

    fn share(energy: f32, area: f32) -> Share {
        Share {
            energy,
            reached: 0.0,
            shear: 0.0,
            area,
            thickness: 0.01,
            zone_multiplier: 1.0,
            deform_multiplier: 1.0,
            flags: impact_flags::BLUNT,
            origin: ImpactOrigin::Contact as u8,
        }
    }

    fn settings() -> DamageSettings {
        DamageSettings::default()
    }

    fn total(split: &Split) -> f32 {
        split.deform + split.structure + split.surface + split.lost
    }

    #[test]
    fn t1362_la_repartition_suit_les_formules_de_13_3_a_la_main() {
        // E = 1000 J, A = 0,1 m², e = 1 cm : sigma = 1000 / (0,1 · 0,01) = 1e6 Pa.
        let split = distribute(&share(1000.0, 0.1), &steel(), &settings());
        assert_eq!(split.effective, 1000.0);
        assert!((split.sigma - 1.0e6).abs() < 1.0);
        // f_def = clamp(1e6/1e6) · 0,5 = 0,5 ; f_str = 1e6/4e6 = 0,25 ; f_surf = 0,5 · 0,6 = 0,3.
        // Somme 1,05 > 1 : normalisée, rien ne se perd.
        let sum = 0.5 + 0.25 + 0.3;
        assert!(
            (split.deform - 1000.0 * 0.5 / sum).abs() < 1e-2,
            "{split:?}"
        );
        assert!(
            (split.structure - 1000.0 * 0.25 / sum).abs() < 1e-2,
            "{split:?}"
        );
        assert!(
            (split.surface - 1000.0 * 0.3 / sum).abs() < 1e-2,
            "{split:?}"
        );
        assert_eq!(split.lost, 0.0);
        // Une contrainte faible laisse une part dissipée : f_lost = 1 − somme.
        let soft = distribute(&share(10.0, 0.1), &steel(), &settings());
        let sigma = 10.0 / (0.1 * 0.01);
        let (d, s, f) = (sigma / 1.0e6 * 0.5, sigma / 4.0e6, 0.3);
        assert!((soft.deform - 10.0 * d).abs() < 1e-4);
        assert!((soft.structure - 10.0 * s).abs() < 1e-4);
        assert!((soft.surface - 10.0 * f).abs() < 1e-4);
        assert!((soft.lost - 10.0 * (1.0 - d - s - f)).abs() < 1e-4);
    }

    #[test]
    fn t1362_les_multiplicateurs_de_zone_et_de_materiau_s_appliquent_a_l_energie() {
        let law = DamageMaterial {
            multiplier: 2.0,
            ..steel()
        };
        let mut hit = share(100.0, 0.1);
        hit.zone_multiplier = 1.5;
        hit.deform_multiplier = 1.3;
        let split = distribute(&hit, &law, &settings());
        assert_eq!(split.effective, 300.0);
        let plain = distribute(
            &Share {
                deform_multiplier: 1.0,
                ..hit
            },
            &law,
            &settings(),
        );
        // Le multiplicateur de déformation ne touche que la déformation.
        assert!((split.deform - plain.deform * 1.3).abs() < 1e-3);
        assert_eq!(split.structure, plain.structure);
        assert_eq!(split.surface, plain.surface);
    }

    #[test]
    fn t1363_la_conservation_tient_sur_cent_mille_tirages() {
        // T-837 : la somme des effets ne dépasse jamais l'énergie effective, ni celle de l'impact tant que les
        // multiplicateurs sont au plus 1 ; aucune valeur n'est négative, aucune n'est non finie.
        let mut seed = 0x9E37_79B9_7F4A_7C15u64;
        let mut next = move || {
            seed ^= seed << 13;
            seed ^= seed >> 7;
            seed ^= seed << 17;
            (seed >> 40) as f32 / (1u64 << 24) as f32
        };
        for _ in 0..100_000 {
            let law = DamageMaterial {
                hardness: next(),
                ductility: next(),
                yield_strength: 10.0f32.powf(next() * 9.0),
                fracture_strength: 10.0f32.powf(next() * 9.0),
                multiplier: next() * 1.0,
                burn_threshold: next() * 100.0,
                flags: [0, 1, 1 << 4, 1 << 5, 3 << 4][(next() * 5.0) as usize % 5],
            };
            let hit = Share {
                energy: 10.0f32.powf(next() * 9.0 - 1.0),
                reached: 10.0f32.powf(next() * 9.0 - 1.0),
                shear: next(),
                area: 10.0f32.powf(next() * 4.0 - 4.0),
                thickness: 10.0f32.powf(next() * 3.0 - 4.0),
                zone_multiplier: next(),
                deform_multiplier: 1.0,
                flags: [
                    impact_flags::BLUNT,
                    impact_flags::SHARP,
                    impact_flags::THERMAL,
                    impact_flags::BLUNT | impact_flags::CONTINUOUS,
                ][(next() * 4.0) as usize % 4],
                origin: [0, 1, 3, 6][(next() * 4.0) as usize % 4],
            };
            let split = distribute(&hit, &law, &settings());
            let held = hit.flags & impact_flags::CONTINUOUS != 0 && hit.origin == 6;
            for value in [split.deform, split.structure, split.surface, split.lost] {
                assert!(
                    value.is_finite() && value >= 0.0,
                    "{hit:?} {law:?} {split:?}"
                );
            }
            // Une charge tenue creuse de toute l'énergie reçue : son bilan se juge à la plus grande des deux.
            let bound = if held {
                split.effective.max(hit.energy)
            } else {
                split.effective
            };
            assert!(
                split.deform + split.structure + split.surface <= bound * 1.0001 + 1e-3,
                "{hit:?} {law:?} {split:?}"
            );
            assert!(
                split.effective <= hit.energy * 1.0001,
                "multiplicateurs au plus 1 : {split:?}"
            );
        }
    }

    #[test]
    fn t1364_un_materiau_fragile_ne_se_deforme_pas_et_casse() {
        // T-838 : R-1130, la part de déformation passe à la structure ; le total ne change pas.
        let plain = distribute(&share(1000.0, 0.1), &steel(), &settings());
        let glass = DamageMaterial {
            flags: material_flags::BRITTLE,
            ..steel()
        };
        let broken = distribute(&share(1000.0, 0.1), &glass, &settings());
        assert_eq!(broken.deform, 0.0);
        assert!((broken.structure - (plain.structure + plain.deform)).abs() < 1e-2);
        assert_eq!(broken.surface, plain.surface);
        assert!((total(&broken) - total(&plain)).abs() < 1e-2);
    }

    #[test]
    fn t1364_un_materiau_non_deformable_absorbe_sans_se_marquer_ni_transferer() {
        // T-839 : R-1140, la part de déformation disparaît ; la structure ne gagne rien.
        let plain = distribute(&share(1000.0, 0.1), &steel(), &settings());
        let stone = DamageMaterial {
            flags: material_flags::NON_DEFORMABLE,
            ..steel()
        };
        let split = distribute(&share(1000.0, 0.1), &stone, &settings());
        assert_eq!(split.deform, 0.0);
        assert_eq!(split.structure, plain.structure);
        assert_eq!(split.surface, plain.surface);
        assert!((split.lost - (plain.lost + plain.deform)).abs() < 1e-2);
        // Les deux ensemble : le transfert a lieu, il se casse.
        let both = DamageMaterial {
            flags: material_flags::BRITTLE | material_flags::NON_DEFORMABLE,
            ..steel()
        };
        let split = distribute(&share(1000.0, 0.1), &both, &settings());
        assert_eq!(split.deform, 0.0);
        assert!((split.structure - (plain.structure + plain.deform)).abs() < 1e-2);
    }

    // T-846 : le dommage continu d'un écrasement.
    #[test]
    fn t1365_une_charge_tenue_donne_toute_son_energie_a_la_deformation() {
        let mut hit = share(40.0, 0.1);
        hit.flags = impact_flags::CONTINUOUS;
        hit.origin = ImpactOrigin::Crush as u8;
        hit.zone_multiplier = 0.5;
        let split = distribute(&hit, &steel(), &settings());
        // `E_def = E`, entière, et rien d'autre ne la compte ; la santé lit `E_eff`.
        assert_eq!(split.deform, 40.0);
        assert_eq!(
            (split.structure, split.surface, split.lost),
            (0.0, 0.0, 0.0)
        );
        assert_eq!(split.effective, 20.0);
        // Un matériau fragile la rend à sa structure ; un non déformable la perd.
        let glass = DamageMaterial {
            flags: material_flags::BRITTLE,
            ..steel()
        };
        let split = distribute(&hit, &glass, &settings());
        assert_eq!((split.deform, split.structure), (0.0, 20.0));
        let stone = DamageMaterial {
            flags: material_flags::NON_DEFORMABLE,
            ..steel()
        };
        let split = distribute(&hit, &stone, &settings());
        assert_eq!(
            (split.deform, split.structure, split.lost),
            (0.0, 0.0, 20.0)
        );
        // Un choc ordinaire n'a pas cette règle.
        hit.flags = impact_flags::BLUNT;
        hit.origin = ImpactOrigin::Contact as u8;
        assert!(distribute(&hit, &steel(), &settings()).deform < 40.0);
    }

    // T-1761 : la contrainte d'une charge tenue est celle de tout son creux.
    #[test]
    fn t1761_la_contrainte_d_une_charge_tenue_lit_tout_son_creux() {
        let mut hit = share(40.0, 0.1);
        hit.flags = impact_flags::CONTINUOUS;
        hit.origin = ImpactOrigin::Crush as u8;
        let seul = distribute(&hit, &steel(), &settings());
        hit.reached = 4_000.0;
        let ensemble = distribute(&hit, &steel(), &settings());
        assert_eq!(ensemble.sigma, 4_000.0 / (0.1 * 0.01));
        assert_eq!(seul.sigma, 40.0 / (0.1 * 0.01));
        // Seule la contrainte change : l'énergie reste celle du pas, comptée une fois.
        assert_eq!(ensemble.deform, 40.0);
        assert_eq!(ensemble.effective, seul.effective);
        // Un choc n'a pas de creux tenu.
        hit.origin = ImpactOrigin::Contact as u8;
        assert_eq!(distribute(&hit, &steel(), &settings()).sigma, seul.sigma);
    }

    // T-1763 : le frottement au-delà de ce qui appuie use la surface et ne creuse pas ; rien ne se perd.
    #[test]
    fn t1763_le_frottement_ne_creuse_que_jusqu_a_hauteur_de_ce_qui_appuie() {
        let total = |s: &Split| s.deform + s.structure + s.surface + s.lost;
        let droit = distribute(&share(1000.0, 0.1), &steel(), &settings());
        assert!(droit.deform > 0.0);
        for (part, garde) in [(0.0, 1.0), (0.5, 1.0), (0.75, 0.5), (0.9, 0.2), (1.0, 0.0)] {
            let hit = Share {
                shear: part,
                ..share(1000.0, 0.1)
            };
            let split = distribute(&hit, &steel(), &settings());
            assert!(
                (split.deform - droit.deform * garde).abs() < 1.0e-2,
                "{part} : {} J, attendu {}",
                split.deform,
                droit.deform * garde
            );
            assert!((split.deform + split.surface - droit.deform - droit.surface).abs() < 1.0e-2);
            assert_eq!(split.structure, droit.structure);
            assert!((total(&split) - total(&droit)).abs() < 1.0e-2);
            // La pierre ne garde rien d'un raclage non plus (R-1140).
            let pierre = DamageMaterial {
                flags: material_flags::NON_DEFORMABLE,
                ..steel()
            };
            let split = distribute(&hit, &pierre, &settings());
            assert_eq!((split.deform, split.surface), (0.0, droit.surface));
        }
    }

    // T-847 : le dommage thermique ; le feu de Minecraft de bout en bout est le GameTest `t847_…`.
    #[test]
    fn t1366_la_chaleur_use_la_surface_et_ne_ronge_que_la_matiere_qui_brule() {
        let mut fire = share(300.0, 0.1);
        fire.flags = impact_flags::THERMAL;
        fire.origin = ImpactOrigin::Fire as u8;
        let steel_burn = distribute(&fire, &steel(), &settings());
        assert_eq!(steel_burn.deform, 0.0);
        assert_eq!(steel_burn.structure, 0.0, "l'acier ne brûle pas");
        assert!(steel_burn.surface > 0.0);
        // Ce que le choc ordinaire aurait déformé passe en usure : la chaleur ne cabosse pas, elle ne perd rien.
        let mut blunt = fire;
        blunt.flags = impact_flags::BLUNT;
        blunt.origin = ImpactOrigin::Contact as u8;
        let plain = distribute(&blunt, &steel(), &settings());
        assert!(plain.deform > 0.0, "{plain:?}");
        assert!(
            (steel_burn.surface - (plain.surface + plain.deform)).abs() < 1.0e-3,
            "{steel_burn:?} contre {plain:?}"
        );
        let wood = DamageMaterial {
            flags: material_flags::FLAMMABLE,
            burn_threshold: 200.0,
            ..steel()
        };
        let burning = distribute(&fire, &wood, &settings());
        assert!(burning.structure > 0.0, "{burning:?}");
        fire.energy = 100.0;
        assert_eq!(
            distribute(&fire, &wood, &settings()).structure,
            0.0,
            "sous le seuil, le bois ne cède pas"
        );
    }

    #[test]
    fn t1367_une_resistance_absente_ou_nulle_est_depassee_et_rien_ne_devient_non_fini() {
        let bare = DamageMaterial {
            yield_strength: 0.0,
            fracture_strength: f32::NAN,
            ..steel()
        };
        let split = distribute(&share(100.0, 0.1), &bare, &settings());
        for value in [split.deform, split.structure, split.surface, split.lost] {
            assert!(value.is_finite() && value >= 0.0);
        }
        assert!(split.structure > 0.0);
        // Une aire ou une épaisseur nulle ne divise pas par zéro.
        let hit = Share {
            area: 0.0,
            thickness: 0.0,
            ..share(100.0, 0.0)
        };
        let split = distribute(&hit, &steel(), &settings());
        assert!(split.sigma.is_finite());
        assert!(split.deform.is_finite() && split.structure.is_finite());
    }

    #[test]
    fn t1362_un_materiau_de_la_table_est_lu_et_assaini() {
        let mut material =
            PhysicsMaterial::read_le(&[0; PhysicsMaterial::BYTES]).expect("120 octets");
        material.hardness = 0.2;
        material.plasticity = 0.9;
        material.yield_strength = 3.0;
        material.fracture_strength = 5.0;
        material.damage_multiplier = 1.5;
        material.burn_threshold = 40.0;
        material.flags = material_flags::FLAMMABLE;
        let law = DamageMaterial::from_table(&material);
        assert_eq!(
            law,
            DamageMaterial {
                hardness: 0.2,
                ductility: 0.9,
                yield_strength: 3.0,
                fracture_strength: 5.0,
                multiplier: 1.5,
                burn_threshold: 40.0,
                flags: material_flags::FLAMMABLE,
            }
        );
        material.hardness = f32::NAN;
        material.damage_multiplier = -1.0;
        material.burn_threshold = f32::INFINITY;
        material.plasticity = 3.0;
        let law = DamageMaterial::from_table(&material);
        assert_eq!(law.hardness, DamageMaterial::default().hardness);
        assert_eq!(law.multiplier, 1.0);
        assert_eq!(law.burn_threshold, 0.0);
        assert_eq!(law.ductility, 1.0);
    }

    #[test]
    fn t1370_l_echantillonnage_d_une_explosion_est_borne_et_repartit_ses_directions() {
        // 13.2 : K = clamp(surface apparente / aire par point, 4, 64).
        assert_eq!(sample_count(0.1, 0.5), 4, "plancher");
        assert_eq!(sample_count(10.0, 0.5), 20);
        assert_eq!(sample_count(10.1, 0.5), 21, "arrondi au-dessus");
        assert_eq!(sample_count(1000.0, 0.5), 64, "plafond");
        assert_eq!(sample_count(f32::NAN, 0.5), 4);
        assert_eq!(sample_count(5.0, 0.0), 4);
        assert_eq!(sample_count(f32::INFINITY, 0.5), 4);
        // Des directions unitaires, distinctes, réparties sur les deux hémisphères.
        let directions = fibonacci_directions(32);
        assert_eq!(directions.len(), 32);
        for (index, d) in directions.iter().enumerate() {
            assert!((d.length() - 1.0).abs() < 1e-5);
            for other in &directions[..index] {
                assert!((*d - *other).length() > 0.1, "{d:?} {other:?}");
            }
        }
        let up = directions.iter().filter(|d| d.y > 0.0).count();
        assert_eq!(up, 16);
        let mean: Vec3 = directions.iter().copied().sum::<Vec3>() / 32.0;
        assert!(mean.length() < 0.25, "centrées : {mean:?}");
        assert_eq!(fibonacci_directions(0).len(), 0);
    }

    #[test]
    fn t1370_l_aire_apparente_est_celle_de_l_enveloppe_de_la_projection() {
        // Une boîte 2 × 1 × 3 vue le long de Z : 2 × 1 ; le long de Y : 2 × 3.
        let corners: Vec<Vec3> = (0..8)
            .map(|bits| {
                Vec3::new(
                    if bits & 1 == 0 { -1.0 } else { 1.0 },
                    if bits & 2 == 0 { -0.5 } else { 0.5 },
                    if bits & 4 == 0 { -1.5 } else { 1.5 },
                )
            })
            .collect();
        assert!((projected_area(&corners, Vec3::Z) - 2.0).abs() < 1e-4);
        assert!((projected_area(&corners, Vec3::Y) - 6.0).abs() < 1e-4);
        assert!((projected_area(&corners, Vec3::X) - 3.0).abs() < 1e-4);
        assert_eq!(
            projected_area(&corners[..2], Vec3::Y),
            0.0,
            "deux points : pas d'aire"
        );
        assert_eq!(projected_area(&[], Vec3::Y), 0.0);
        // Un axe nul ne produit pas de NaN.
        assert!(projected_area(&corners, Vec3::ZERO).is_finite());
    }

    #[test]
    fn t1370_l_attenuation_decroit_de_un_a_zero_a_la_portee() {
        assert_eq!(attenuation(0.0, 8.0), 1.0);
        assert_eq!(attenuation(8.0, 8.0), 0.0);
        assert_eq!(attenuation(20.0, 8.0), 0.0);
        // v = 0,5 : (0,25 + 0,5) / 2.
        assert!((attenuation(4.0, 8.0) - 0.375).abs() < 1e-6);
        let mut last = 1.0;
        for step in 1..=80 {
            let value = attenuation(step as f32 * 0.1, 8.0);
            assert!(value <= last);
            last = value;
        }
        assert_eq!(attenuation(f32::NAN, 8.0), 0.0);
        assert_eq!(attenuation(1.0, 0.0), 0.0);
    }

    fn zones() -> Vec<DamageZoneDesc> {
        let zone = |parent: u16, multiplier: f32, deform: f32| DamageZoneDesc {
            node: u32::MAX,
            part: NONE_U16,
            parent,
            multiplier,
            deform_multiplier: deform,
            region_hash: 0,
        };
        vec![
            zone(NONE_U16, 2.0, 1.0),
            zone(0, 0.5, 1.4),
            zone(1, 3.0, 1.0),
        ]
    }

    #[test]
    fn t1368_la_chaine_des_zones_multiplie_et_s_arrete_a_la_racine() {
        assert_eq!(zone_chain(&zones(), 0), (2.0, 1.0));
        assert_eq!(zone_chain(&zones(), 1), (1.0, 1.4));
        assert_eq!(zone_chain(&zones(), 2), (3.0, 1.4));
        assert_eq!(zone_chain(&zones(), 7), (1.0, 1.0), "zone inconnue");
        assert_eq!(zone_chain(&zones(), NONE_U16), (1.0, 1.0));
        // Un cycle que la lecture refuse ne boucle pas ici non plus : huit niveaux au plus.
        let mut looped = zones();
        looped[0].parent = 2;
        let (multiplier, _) = zone_chain(&looped, 2);
        assert!(multiplier.is_finite());
    }

    fn part() -> PartDamageDesc {
        PartDamageDesc {
            max_health: 100.0,
            propagation: 0.0,
            scratched: 0.9,
            damaged: 0.6,
            heavy: 0.3,
        }
    }

    #[test]
    fn t1369_les_etapes_suivent_la_sante_et_s_aggravent_d_un_trait() {
        let part = part();
        let at = |fraction: f32| stage_for(fraction, part_stage::INTACT, &part, 0.02);
        assert_eq!(at(1.0), part_stage::INTACT);
        assert_eq!(at(0.9), part_stage::INTACT, "le seuil n'est pas franchi");
        assert_eq!(at(0.89), part_stage::SCRATCHED);
        assert_eq!(at(0.59), part_stage::DAMAGED);
        assert_eq!(at(0.29), part_stage::HEAVY);
        assert_eq!(at(0.0), part_stage::DESTROYED);
        // Un grand choc saute des étapes ; l'étape d'arrivée est la bonne.
        assert_eq!(
            stage_for(0.1, part_stage::SCRATCHED, &part, 0.02),
            part_stage::HEAVY
        );
    }

    #[test]
    fn t1369_l_hysteresis_empeche_l_oscillation_autour_d_un_seuil() {
        // T-844 : la santé oscille de part et d'autre de 0,6 ; l'étape DAMAGED ne revient pas à SCRATCHED tant que la
        // santé ne dépasse pas 0,62.
        let part = part();
        let mut stage = part_stage::SCRATCHED;
        let mut changes = 0;
        let mut previous = stage;
        for fraction in [0.61, 0.59, 0.61, 0.60, 0.615, 0.59, 0.605, 0.61, 0.58] {
            stage = stage_for(fraction, stage, &part, 0.02);
            changes += u32::from(stage != previous);
            previous = stage;
        }
        assert_eq!(stage, part_stage::DAMAGED);
        assert_eq!(changes, 1, "une seule transition, pas d'oscillation");
        // Au-dessus du seuil de l'hystérésis, l'étape s'allège.
        assert_eq!(
            stage_for(0.63, part_stage::DAMAGED, &part, 0.02),
            part_stage::SCRATCHED
        );
        // Sans hystérésis, elle suit la santé dès le seuil.
        assert_eq!(
            stage_for(0.61, part_stage::DAMAGED, &part, 0.0),
            part_stage::SCRATCHED
        );
        // Une part détruite se relève quand sa santé revient ; une part détachée, jamais.
        assert_eq!(
            stage_for(0.5, part_stage::DESTROYED, &part, 0.02),
            part_stage::DAMAGED
        );
        assert_eq!(
            stage_for(1.0, part_stage::DETACHED, &part, 0.02),
            part_stage::DETACHED
        );
        // Un seuil à 1 + hystérésis ne demande pas plus que la santé pleine.
        let fragile = PartDamageDesc {
            scratched: 1.0,
            ..part
        };
        assert_eq!(
            stage_for(1.0, part_stage::SCRATCHED, &fragile, 0.05),
            part_stage::INTACT
        );
    }

    #[test]
    fn t1369_une_sante_non_finie_ne_se_lit_pas_comme_intacte() {
        assert_eq!(
            stage_for(f32::NAN, part_stage::INTACT, &part(), 0.02),
            part_stage::DESTROYED
        );
        assert_eq!(stage_name(part_stage::HEAVY), "HEAVY");
        assert_eq!(stage_name(99), "?");
    }
}
