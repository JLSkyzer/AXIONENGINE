//! Le réseau structurel : liaisons déclarées, liaisons générées, ordre (ADR-234 D6, 5.21 étapes 10 à 12, 15.1bis).

use super::frame::Vec3;
use crate::import::ImportedAsset;
use crate::options::StructureOptions;
use ax_model::dm::integrity::{link_flags, LinkKind, StructuralLinkDesc};
use ax_model::dm::scene::{name_hash, NONE_U32};

use super::parts::Parts;

/// Fraction d'énergie qu'une liaison générée transmet : la moitié. La definition, ou une liaison déclarée, en pose une autre.
pub(crate) const AUTO_PROPAGATION: f32 = 0.5;

/// Boîte englobante alignée sur les axes, en `f64`, dans l'espace de l'asset.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Box3 {
    pub min: Vec3,
    pub max: Vec3,
}

impl Box3 {
    /// La plus petite dimension.
    pub(crate) fn smallest_dimension(&self) -> f64 {
        (0..3)
            .map(|axis| self.max[axis] - self.min[axis])
            .fold(f64::INFINITY, f64::min)
    }
}

/// Ce que 15.1bis tire de deux boîtes.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Contact {
    /// Aire de liaison, en m², avant bornes.
    pub area: f64,
    /// Bras de levier, en m, avant bornes.
    pub lever: f64,
    /// Le centre de la zone de jonction, dans l'espace de l'asset.
    pub center: Vec3,
    /// Écart des boîtes le long de l'axe de jonction : négatif quand elles se recouvrent, jamais positif au-delà de `max_gap`.
    pub gap: f64,
}

/// La méthode normative de 15.1bis : l'aire et le bras de levier de la jonction de deux parts, ou `None` quand elles ne se
/// touchent pas.
pub(crate) fn contact(a: &Box3, b: &Box3, max_gap: f64) -> Option<Contact> {
    let mut overlap_lo = [0.0; 3];
    let mut overlap_hi = [0.0; 3];
    let mut half = [0.0; 3];
    for axis in 0..3 {
        overlap_lo[axis] = a.min[axis].max(b.min[axis]);
        overlap_hi[axis] = a.max[axis].min(b.max[axis]);
        half[axis] = (overlap_hi[axis] - overlap_lo[axis]) * 0.5;
    }
    let center = [0, 1, 2].map(|axis| (overlap_lo[axis] + overlap_hi[axis]) * 0.5);

    // Cas 1 : recouvrement non vide, la jonction est la section perpendiculaire à l'axe le plus mince.
    if half.iter().all(|e| *e > 0.0) {
        let mut sorted = half;
        sorted.sort_by(f64::total_cmp);
        return Some(Contact {
            area: (2.0 * sorted[1]) * (2.0 * sorted[2]),
            lever: (sorted[1] * sorted[1] + sorted[2] * sorted[2]).sqrt(),
            center,
            gap: -2.0 * sorted[0],
        });
    }

    // Cas 2 : des parts adjacentes. L'axe de jonction est celui du plus grand écart (le plus petit des écarts positifs).
    let mut gaps = [0.0; 3];
    for (axis, gap) in gaps.iter_mut().enumerate() {
        *gap = (b.min[axis] - a.max[axis]).max(a.min[axis] - b.max[axis]);
    }
    let mut n = 0;
    for axis in 1..3 {
        if gaps[axis] > gaps[n] {
            n = axis;
        }
    }
    if gaps[n] > max_gap {
        return None;
    }
    let (u, v) = match n {
        0 => (1, 2),
        1 => (0, 2),
        _ => (0, 1),
    };
    let side_u = overlap_hi[u] - overlap_lo[u];
    let side_v = overlap_hi[v] - overlap_lo[v];
    if side_u <= 0.0 || side_v <= 0.0 {
        return None;
    }
    let mut joint = center;
    joint[n] = if b.min[n] >= a.max[n] {
        (a.max[n] + b.min[n]) * 0.5
    } else {
        (b.max[n] + a.min[n]) * 0.5
    };
    Some(Contact {
        area: side_u * side_v,
        lever: 0.5 * (side_u * side_u + side_v * side_v).sqrt(),
        center: joint,
        gap: gaps[n],
    })
}

/// Les capacités d'une liaison d'après sa jonction (5.21 étape 11), bornes de 15.1bis comprises.
///
/// Rend `(capacity, tensile, shear, torque, area, lever)`. Chaque produit est dimensionnellement ce que le cahier annonce :
/// des J/m² ou des Pa multipliés par une **aire**, jamais par un volume (T-806b).
pub(crate) fn capacities(
    contact: &Contact,
    thickness_a: f64,
    thickness_b: f64,
    options: &StructureOptions,
) -> (f32, f32, f32, f32, f64, f64) {
    let minimum = {
        let t = thickness_a.min(thickness_b);
        t * t
    };
    let maximum = f64::from(options.max_link_area);
    let area = contact.area.clamp(minimum.min(maximum), maximum);
    let lever = contact.lever.clamp(0.01, 4.0);
    let capacity = f64::from(options.fracture_energy) * area;
    let tensile = f64::from(options.fracture_strength) * area;
    let shear = tensile * f64::from(options.shear_ratio);
    let torque = shear * lever;
    (
        capacity as f32,
        tensile as f32,
        shear as f32,
        torque as f32,
        area,
        lever,
    )
}

/// Une liaison, avec ce que son calcul a su de sa jonction.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct LinkOut {
    /// La liaison.
    pub desc: StructuralLinkDesc,
    /// Le centre de la jonction, dans l'espace de l'asset.
    pub center: Vec3,
    /// Les valeurs ont-elles été estimées, en tout ou en partie (R-1316) ?
    pub estimated: bool,
    /// Aire et bras de levier retenus (après bornes), ou `None` si rien n'a été estimé.
    pub joint: Option<(f64, f64)>,
}

/// Ce que le réseau a besoin de connaître des parts.
pub(crate) struct GraphInput<'a> {
    /// Les parts.
    pub parts: &'a Parts,
    /// La boîte de chaque part dans l'espace de l'asset, `None` sans géométrie.
    pub boxes: &'a [Option<Box3>],
    /// L'épaisseur de chaque part, en mètres.
    pub thickness: &'a [f64],
    /// Les options de structure.
    pub options: &'a StructureOptions,
}

/// Le réseau d'un asset : ses liaisons, et ses avertissements.
pub(crate) fn build(
    asset: &ImportedAsset,
    input: &GraphInput<'_>,
    warnings: &mut Vec<String>,
) -> Vec<LinkOut> {
    let parts = &input.parts.list;
    let mut links: Vec<LinkOut> = Vec::new();
    let name_of = |rank: usize| parts[rank].name.as_str();

    // 1. Les liaisons déclarées : jamais recalculées (R-1315), ce qui manque prend l'estimation.
    for (node, notes) in asset.deform_notes.iter().enumerate() {
        let Some(from) = input.parts.node_part.get(node).copied().flatten() else {
            if !notes.links.is_empty() {
                warnings.push(format!(
                    "node « {} » : structural_links ignorées, le node n'appartient à aucune part",
                    asset.node_names.get(node).map_or("", String::as_str)
                ));
            }
            continue;
        };
        for declared in &notes.links {
            let Some(to) = parts.iter().position(|part| part.name == declared.to) else {
                warnings.push(format!(
                    "part « {} » : liaison vers « {} », qui n'existe pas, ignorée",
                    name_of(from),
                    declared.to
                ));
                continue;
            };
            if to == from {
                warnings.push(format!(
                    "part « {} » : liaison vers elle-même ignorée",
                    name_of(from)
                ));
                continue;
            }
            // Une liaison déclarée des deux côtés compte une fois : la première.
            if linked(&links, from, to) {
                continue;
            }
            let measured = measure(input, from, to);
            let kind = declared.kind.unwrap_or(input.options.default_link);
            let mut positive = |value: Option<f32>, label: &str| -> Option<f32> {
                match value {
                    Some(v) if v.is_finite() && v > 0.0 => Some(v),
                    Some(v) => {
                        warnings.push(format!(
                            "liaison « {} » → « {} » : {label} {v} hors de ]0, ∞[, estimée à la place",
                            name_of(from),
                            name_of(to)
                        ));
                        None
                    }
                    None => None,
                }
            };
            let capacity = positive(declared.capacity, "capacity");
            let tensile = positive(declared.tensile, "tensile");
            let shear = positive(declared.shear, "shear");
            let torque = positive(declared.torque, "torque");
            let propagation = declared
                .propagation
                .filter(|p| p.is_finite() && (0.0..=1.0).contains(p));
            let complete = [capacity, tensile, shear, torque]
                .iter()
                .all(Option::is_some);
            let estimate = measured.map(|(c, ta, tb)| {
                let (cap, ten, she, tor, area, lever) = capacities(&c, ta, tb, input.options);
                (cap, ten, she, tor, area, lever, c.center)
            });
            // Sans jonction mesurable (parts sans géométrie, ou éloignées), l'estimation tient au plus petit plan que 15.1bis admet.
            let fallback = || {
                let thickness = input.thickness[from].min(input.thickness[to]);
                let c = Contact {
                    area: thickness * thickness,
                    lever: 0.01,
                    center: [0.0; 3],
                    gap: 0.0,
                };
                let (cap, ten, she, tor, area, lever) =
                    capacities(&c, thickness, thickness, input.options);
                (cap, ten, she, tor, area, lever, c.center)
            };
            let (e_cap, e_ten, e_she, e_tor, area, lever, center) =
                estimate.unwrap_or_else(fallback);
            links.push(LinkOut {
                desc: StructuralLinkDesc {
                    name_hash: link_name(name_of(from), name_of(to)),
                    part_a: from as u16,
                    part_b: to as u16,
                    kind: kind as u8,
                    flags: link_flags::LOAD_BEARING | link_flags::SEVERABLE,
                    _pad: 0,
                    capacity: capacity.unwrap_or(e_cap),
                    tensile: tensile.unwrap_or(e_ten),
                    shear: shear.unwrap_or(e_she),
                    torque: torque.unwrap_or(e_tor),
                    anchor_local: [0.0; 3],
                    joint: NONE_U32,
                    propagation: propagation.unwrap_or(AUTO_PROPAGATION),
                },
                center,
                estimated: !complete,
                joint: (!complete).then_some((area, lever)),
            });
        }
    }

    if input.options.auto_links {
        // 2. Chaque part est liée à sa part parente, la plus proche qui a de la géométrie.
        for (rank, part) in parts.iter().enumerate() {
            let mut parent = part.parent;
            while let Some(candidate) = parent {
                if input.boxes[candidate].is_some() {
                    break;
                }
                parent = parts[candidate].parent;
            }
            let (Some(parent), Some(_)) = (parent, input.boxes[rank]) else {
                continue;
            };
            if linked(&links, parent, rank) {
                continue;
            }
            if !push_auto(input, parent, rank, &mut links) {
                warnings.push(format!(
                    "part « {} » : aucune jonction avec sa part parente « {} » à moins de {} m, rejointe à la plus proche",
                    name_of(rank),
                    name_of(parent),
                    input.options.max_gap
                ));
            }
        }
        // 3. Une part sans aucune liaison se rejoint à la plus proche qui la touche.
        for rank in 0..parts.len() {
            if input.boxes[rank].is_none() || links.iter().any(|l| touches(&l.desc, rank)) {
                continue;
            }
            let mut best: Option<(f64, usize)> = None;
            for other in 0..parts.len() {
                if other == rank || input.boxes[other].is_none() {
                    continue;
                }
                if let Some((c, _, _)) = measure(input, rank, other) {
                    let better = best.is_none_or(|(gap, _)| c.gap < gap);
                    if better {
                        best = Some((c.gap, other));
                    }
                }
            }
            if let Some((_, other)) = best {
                push_auto(input, other, rank, &mut links);
            }
        }
    }

    // 4. Les parts qui ne tiennent à aucune autre : dites, pas inventées — quand l'auteur a pris le réseau en main en y
    // déclarant une liaison. Sans cela, le réseau est celui de la géométrie, et des organes qui ne se touchent pas (roues,
    // aiguilles, manivelles, étendard et mât) sont ordinaires, pas un défaut.
    let declared_anything = asset
        .deform_notes
        .iter()
        .any(|notes| !notes.links.is_empty());
    let first = (0..parts.len()).find(|rank| input.boxes[*rank].is_some());
    if let (true, Some(first)) = (declared_anything, first) {
        let reached = reachable(parts.len(), &links, first);
        for (rank, is_reached) in reached.iter().enumerate() {
            if input.boxes[rank].is_some() && !is_reached {
                warnings.push(format!(
                    "part « {} » : aucun chemin ne la relie à la part « {} »",
                    name_of(rank),
                    name_of(first)
                ));
            }
        }
    }
    links
}

fn push_auto(input: &GraphInput<'_>, a: usize, b: usize, links: &mut Vec<LinkOut>) -> bool {
    let Some((c, ta, tb)) = measure(input, a, b) else {
        return false;
    };
    let (capacity, tensile, shear, torque, area, lever) = capacities(&c, ta, tb, input.options);
    links.push(LinkOut {
        desc: StructuralLinkDesc {
            name_hash: link_name(&input.parts.list[a].name, &input.parts.list[b].name),
            part_a: a as u16,
            part_b: b as u16,
            kind: input.options.default_link as u8,
            flags: link_flags::LOAD_BEARING | link_flags::SEVERABLE,
            _pad: 0,
            capacity,
            tensile,
            shear,
            torque,
            anchor_local: [0.0; 3],
            joint: NONE_U32,
            propagation: AUTO_PROPAGATION,
        },
        center: c.center,
        estimated: true,
        joint: Some((area, lever)),
    });
    true
}

/// La jonction de deux parts, et l'épaisseur de chacune.
fn measure(input: &GraphInput<'_>, a: usize, b: usize) -> Option<(Contact, f64, f64)> {
    let (box_a, box_b) = (input.boxes[a]?, input.boxes[b]?);
    let c = contact(&box_a, &box_b, f64::from(input.options.max_gap))?;
    Some((c, input.thickness[a], input.thickness[b]))
}

fn same_pair(link: &StructuralLinkDesc, a: usize, b: usize) -> bool {
    (usize::from(link.part_a), usize::from(link.part_b)) == (a, b)
        || (usize::from(link.part_a), usize::from(link.part_b)) == (b, a)
}

fn linked(links: &[LinkOut], a: usize, b: usize) -> bool {
    links.iter().any(|l| same_pair(&l.desc, a, b))
}

fn touches(link: &StructuralLinkDesc, part: usize) -> bool {
    usize::from(link.part_a) == part || usize::from(link.part_b) == part
}

fn link_name(a: &str, b: &str) -> u64 {
    name_hash(&format!("{a}->{b}"))
}

/// Les parts qu'un chemin de liaisons relie à `start`.
fn reachable(count: usize, links: &[LinkOut], start: usize) -> Vec<bool> {
    let mut seen = vec![false; count];
    let mut queue = vec![start];
    seen[start] = true;
    let mut cursor = 0;
    while cursor < queue.len() {
        let part = queue[cursor];
        cursor += 1;
        for link in links {
            let other = if usize::from(link.desc.part_a) == part {
                usize::from(link.desc.part_b)
            } else if usize::from(link.desc.part_b) == part {
                usize::from(link.desc.part_a)
            } else {
                continue;
            };
            if !seen[other] {
                seen[other] = true;
                queue.push(other);
            }
        }
    }
    seen
}

/// L'ordre topologique du réseau : un parcours en largeur depuis la première part, voisins pris dans l'ordre des liaisons,
/// puis chaque part qu'aucun chemin ne rejoint, par rang.
pub(crate) fn topological_order(count: usize, links: &[StructuralLinkDesc]) -> Vec<u16> {
    let as_out: Vec<LinkOut> = links
        .iter()
        .map(|desc| LinkOut {
            desc: *desc,
            center: [0.0; 3],
            estimated: false,
            joint: None,
        })
        .collect();
    let mut order: Vec<u16> = Vec::with_capacity(count);
    let mut placed = vec![false; count];
    for start in 0..count {
        if placed[start] {
            continue;
        }
        let mut queue = vec![start];
        placed[start] = true;
        let mut cursor = 0;
        while cursor < queue.len() {
            let part = queue[cursor];
            cursor += 1;
            order.push(part as u16);
            for link in &as_out {
                let other = if usize::from(link.desc.part_a) == part {
                    usize::from(link.desc.part_b)
                } else if usize::from(link.desc.part_b) == part {
                    usize::from(link.desc.part_a)
                } else {
                    continue;
                };
                if other < count && !placed[other] {
                    placed[other] = true;
                    queue.push(other);
                }
            }
        }
    }
    order
}

/// Le nom d'un type de liaison, pour les rapports.
pub(crate) fn kind_name(raw: u8) -> &'static str {
    LinkKind::from_u8(raw).map_or("?", LinkKind::name)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cube(min: Vec3, max: Vec3) -> Box3 {
        Box3 { min, max }
    }

    #[test]
    fn t1338_une_jonction_par_recouvrement_est_une_section() {
        // Deux boîtes de 1 m qui se recouvrent sur 0,2 m en x : e = (0,1 ; 0,5 ; 0,5), la section est le plan y-z.
        let a = cube([0.0; 3], [1.0, 1.0, 1.0]);
        let b = cube([0.8, 0.0, 0.0], [1.8, 1.0, 1.0]);
        let c = contact(&a, &b, 0.05).expect("jonction");
        assert!((c.area - 1.0).abs() < 1e-12, "{c:?}");
        assert!((c.lever - 0.5f64.hypot(0.5)).abs() < 1e-12);
        assert!((c.center[0] - 0.9).abs() < 1e-12);
    }

    #[test]
    fn t1338_des_parts_adjacentes_se_joignent_par_leur_projection() {
        // 1 m d'écart nul : adjacentes en x, projections 1 m × 0,5 m sur y-z.
        let a = cube([0.0; 3], [1.0, 1.0, 1.0]);
        let b = cube([1.0, 0.0, 0.25], [2.0, 1.0, 0.75]);
        let c = contact(&a, &b, 0.05).expect("jonction");
        assert!((c.area - 0.5).abs() < 1e-12, "{c:?}");
        assert!((c.lever - 0.5 * (1.0f64 + 0.25).sqrt()).abs() < 1e-12);
        assert_eq!(c.center[0], 1.0);
    }

    #[test]
    fn t1338_au_dela_de_l_ecart_maximal_aucune_liaison() {
        let a = cube([0.0; 3], [1.0, 1.0, 1.0]);
        let b = cube([1.06, 0.0, 0.0], [2.0, 1.0, 1.0]);
        assert!(contact(&a, &b, 0.05).is_none());
        assert!(contact(&a, &b, 0.07).is_some());
    }

    #[test]
    fn t1338_des_parts_qui_ne_se_projettent_pas_l_une_sur_l_autre_ne_se_touchent_pas() {
        let a = cube([0.0; 3], [1.0, 1.0, 1.0]);
        let b = cube([1.0, 2.0, 0.0], [2.0, 3.0, 1.0]);
        assert!(contact(&a, &b, 0.05).is_none());
    }

    #[test]
    fn t1338_les_capacites_sont_des_densites_surfaciques_fois_une_aire() {
        let options = StructureOptions::DEFAULT;
        let c = Contact {
            area: 0.25,
            lever: 0.4,
            center: [0.0; 3],
            gap: 0.0,
        };
        let (capacity, tensile, shear, torque, area, lever) =
            capacities(&c, 0.002, 0.002, &options);
        // J/m² × m² = J ; Pa × m² = N ; N × m = N·m.
        assert!((f64::from(capacity) - 9.3e4 * 0.25).abs() < 1.0);
        assert!((f64::from(tensile) - 4.0e8 * 0.25).abs() < 100.0);
        assert!((f64::from(shear) - f64::from(tensile) * 0.6).abs() < 100.0);
        assert!((f64::from(torque) - f64::from(shear) * 0.4).abs() < 100.0);
        assert_eq!((area, lever), (0.25, 0.4));
    }

    #[test]
    fn t1338_les_bornes_de_15_1bis_encadrent_l_aire_et_le_levier() {
        let options = StructureOptions::DEFAULT;
        // Une aire démesurée est plafonnée à `max_link_area`, un bras nul relevé à 1 cm.
        let grande = Contact {
            area: 100.0,
            lever: 0.0,
            center: [0.0; 3],
            gap: 0.0,
        };
        let (_, _, _, _, area, lever) = capacities(&grande, 0.1, 0.1, &options);
        assert_eq!(area, 4.0);
        assert_eq!(lever, 0.01);
        // Une aire trop petite est relevée au carré de la plus mince des épaisseurs.
        let petite = Contact {
            area: 1e-9,
            ..grande
        };
        let (_, _, _, _, area, _) = capacities(&petite, 0.1, 0.3, &options);
        assert!((area - 0.01).abs() < 1e-12);
    }

    #[test]
    fn l_ordre_topologique_va_du_chassis_vers_les_feuilles() {
        let link = |a: u16, b: u16| StructuralLinkDesc {
            name_hash: 0,
            part_a: a,
            part_b: b,
            kind: 0,
            flags: 0,
            _pad: 0,
            capacity: 1.0,
            tensile: 1.0,
            shear: 1.0,
            torque: 1.0,
            anchor_local: [0.0; 3],
            joint: NONE_U32,
            propagation: 0.5,
        };
        // 0 — 1, 0 — 2, 1 — 3, 2 — 3 (une boucle) ; 4 est seule.
        let order = topological_order(5, &[link(0, 1), link(0, 2), link(1, 3), link(2, 3)]);
        assert_eq!(order, vec![0, 1, 2, 3, 4]);
    }
}
