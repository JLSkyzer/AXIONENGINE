//! Le travail d'une assembly sur un tick : ses impacts, puis son retour élastique.
//!
//! Une tâche a sa copie des champs qu'elle touche : elle ne partage rien, et son résultat ne dépend pas du thread qui la
//! prend (R-1292, T-822). Le magasin recopie avant et après, dans l'ordre. Les tampons servent d'un tick à l'autre
//! (R-1290).

use crate::region::{DeformDefinition, RegionDef};
use crate::tear::{mark, Excess};
use ax_det::dent::{cell_nodes, cell_state, settle};
use ax_det::{dequantize_i8, quantize_i8, Dent, KernelImpact, Lattice, Step3};
use ax_model::dm::deform::ResidualEntry;
use std::sync::Arc;

/// Pulsation propre d'un nœud au niveau `Q-4`, en radians par seconde : 5 Hz. De conception, sans mesure.
const SPRING_PULSE: f32 = 31.4;

/// Amortissement réduit d'un nœud au niveau `Q-4` : l'oscillation se voit deux ou trois fois. De conception.
const SPRING_DAMPING: f32 = 0.12;

/// Pas d'intégration des ressorts au plus, en secondes : le schéma est stable jusqu'à quatre fois cette durée.
const SPRING_STEP: f32 = 0.0125;

/// Un résidu s'arrête au quart du déplacement maximal de sa région (14.5, « résidu borné »).
pub(crate) const RESIDUAL_SHARE: f32 = 0.25;

/// Exécute des tâches indépendantes.
pub trait Runner {
    /// Tâches qui avancent ensemble.
    fn width(&self) -> usize;

    /// Exécute chaque tâche une fois et les rend toutes, dans leur ordre.
    fn run(&self, tasks: &mut Vec<Task>);
}

/// Les couches transitoires qu'une tâche tient à jour.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub(crate) struct Transients {
    pub elastic: bool,
    pub springs: bool,
    pub residual: bool,
}

/// Le travail d'une région.
#[derive(Debug, Default)]
pub(crate) struct RegionWork {
    pub region: usize,
    pub impacts: Vec<KernelImpact>,
    /// Dernier rang que le champ comptait avant cette tâche.
    pub base_seq: u32,
    pub transients: Transients,
    pub plastic: Vec<Step3>,
    pub elastic: Vec<[f32; 3]>,
    pub velocity: Vec<[f32; 3]>,
    pub residual: Vec<ResidualEntry>,
    pub residual_cap: usize,
    /// Durée du retour élastique ; `0` : aucun.
    pub dt: f32,
    /// Ce qui reste avant que l'élastique soit nul ([`crate::DeformSettings::elastic_release_s`]).
    pub remaining: f32,
    /// Cellules déchirées ; vide si la région ne peut pas se déchirer.
    pub torn: Vec<u8>,
    before: Vec<Step3>,
    merged: Vec<ResidualEntry>,
    // Résultats.
    pub dirty_slabs: u32,
    pub energy: f32,
    pub strain: f32,
    pub plastic_changes: u32,
    pub saturated: bool,
    pub inverted: u32,
    pub elastic_inverted: u32,
    pub elastic_live: bool,
    /// Cellules déchirées, énergie au-delà de la rupture et contrainte de pointe, tous impacts confondus.
    pub excess: Excess,
}

/// Le travail d'une assembly.
#[derive(Debug, Default)]
pub struct Task {
    pub(crate) definition: Option<Arc<DeformDefinition>>,
    pub(crate) work: Vec<RegionWork>,
    /// Les premières entrées de `work` servent ce tick ; les autres gardent leurs tampons.
    pub(crate) used: usize,
    /// Durée du tick pour cette assembly, retards compris.
    pub(crate) dt: f32,
}

impl Task {
    /// Applique les impacts, puis le retour élastique. Rien ici ne lit l'heure, un thread ou une autre tâche.
    pub fn execute(&mut self) {
        let definition = self.definition.as_ref().expect("tâche préparée");
        for work in &mut self.work[..self.used] {
            work.execute(&definition.regions()[work.region]);
        }
    }

    /// Prend l'entrée de travail suivante, vide de résultats, tampons gardés.
    pub(crate) fn next(&mut self) -> &mut RegionWork {
        if self.used == self.work.len() {
            self.work.push(RegionWork::default());
        }
        self.used += 1;
        let work = &mut self.work[self.used - 1];
        work.impacts.clear();
        work.residual.clear();
        work.dirty_slabs = 0;
        work.energy = 0.0;
        work.strain = 0.0;
        work.plastic_changes = 0;
        work.saturated = false;
        work.inverted = 0;
        work.elastic_inverted = 0;
        work.elastic_live = false;
        work.excess = Excess::default();
        work
    }
}

impl RegionWork {
    /// Garde de la place pour un résidu par sommet, dans les deux listes qui s'échangent.
    pub(crate) fn reserve_residuals(&mut self, samples: usize) {
        for list in [&mut self.residual, &mut self.merged] {
            list.reserve(samples.saturating_sub(list.len()));
        }
    }

    fn execute(&mut self, def: &RegionDef) {
        for index in 0..self.impacts.len() {
            let impact = self.impacts[index];
            self.strike(def, &impact);
        }
        if self.transients.elastic {
            if self.dt > 0.0 {
                self.relax(def);
            }
            let floor = def.law.step() * 0.5;
            self.elastic_live = self
                .elastic
                .iter()
                .chain(&self.velocity)
                .any(|v| length2(*v) > floor * floor);
            if !self.elastic_live {
                self.elastic.fill([0.0; 3]);
                self.velocity.fill([0.0; 3]);
            }
        }
        self.saturated = self
            .plastic
            .iter()
            .any(|q| q.iter().map(|c| i32::from(*c).pow(2)).sum::<i32>() >= 126 * 126);
    }

    /// Étapes 4 à 7 de 14.4 sur toute la région.
    fn strike(&mut self, def: &RegionDef, impact: &KernelImpact) {
        let dent = Dent::new(impact, &def.law);
        let res = def.lattice.res().map(usize::from);
        let along = def.lattice.axes()[0];
        self.before.clone_from(&self.plastic);
        for z in 0..res[2] {
            for y in 0..res[1] {
                let row = def.lattice.row(y, z);
                let start = res[0] * (y + res[1] * z);
                for first in (0..res[0]).step_by(8) {
                    let weights = dent.weights(row, along, first);
                    for (lane, weight) in weights.iter().enumerate().take(res[0] - first) {
                        let node = start + first + lane;
                        if *weight <= 0.0 || def.anchored(node) {
                            continue;
                        }
                        let x = (first + lane) as f32;
                        let at = core::array::from_fn(|c| row[c] + along[c] * x);
                        let strike = dent.strike(
                            &def.law,
                            *weight,
                            dent.fold(&def.law, at),
                            self.plastic[node],
                        );
                        self.plastic[node] = strike.plastic;
                        if self.transients.elastic {
                            let e = &mut self.elastic[node];
                            for (total, part) in e.iter_mut().zip(strike.elastic) {
                                *total += part * def.elasticity;
                            }
                        }
                    }
                }
            }
        }
        let settled = settle(
            &def.lattice,
            def.law.step(),
            &self.before,
            &mut self.plastic,
            |node| def.anchored(node),
        );
        self.inverted += settled.inverted;
        self.energy += impact.deform_energy;
        self.strain = self.strain.max(settled.strain);
        let slab = res[0] * res[1];
        let mut changed = 0u32;
        for z in 0..res[2] {
            let nodes = z * slab..(z + 1) * slab;
            changed |= u32::from(self.before[nodes.clone()] != self.plastic[nodes]) << z;
        }
        self.dirty_slabs |= changed;
        self.plastic_changes += u32::from(changed != 0);
        if self.transients.elastic {
            self.bound_elastic(def);
        }
        if self.transients.residual && changed != 0 && settled.inverted == 0 {
            self.update_residuals(def, &dent);
        }
        let torn = (!self.torn.is_empty()).then_some(&mut self.torn);
        let excess = mark(def, &dent, impact.deform_energy, torn);
        self.excess.cells += excess.cells;
        self.excess.energy += excess.energy;
        self.excess.stress = self.excess.stress.max(excess.stress);
    }

    /// Borne le déplacement total d'un nœud à `max_disp`, élastique compris (INV-18), et retire de l'élastique ce qui
    /// retourne une cellule (R-1201).
    fn bound_elastic(&mut self, def: &RegionDef) {
        let step = def.law.step();
        let max = def.law.max_disp();
        for (e, q) in self.elastic.iter_mut().zip(&self.plastic) {
            if *e == [0.0; 3] {
                continue;
            }
            let base = q.map(|c| dequantize_i8(c, step));
            let total: [f32; 3] = core::array::from_fn(|c| base[c] + e[c]);
            let squared = length2(total);
            if squared > max * max {
                let scale = max / squared.sqrt();
                *e = core::array::from_fn(|c| total[c] * scale - base[c]);
            }
        }
        let res = def.lattice.res().map(usize::from);
        for z in 0..res[2] - 1 {
            for y in 0..res[1] - 1 {
                for x in 0..res[0] - 1 {
                    let nodes = cell_nodes(def.lattice.res(), x, y, z);
                    if nodes.iter().all(|n| self.elastic[*n] == [0.0; 3]) {
                        continue;
                    }
                    let corners = nodes.map(|n| {
                        let q = self.plastic[n];
                        let e = self.elastic[n];
                        core::array::from_fn(|c| dequantize_i8(q[c], step) + e[c])
                    });
                    if cell_state(&def.lattice, &corners).inverted {
                        self.elastic_inverted += 1;
                        for n in nodes {
                            self.elastic[n] = self.elastic[n].map(|c| c * 0.5);
                        }
                    }
                }
            }
        }
    }

    /// Un tick de retour élastique (R-1221), ou de ressorts à `Q-4`. L'amplitude finit nulle quand `remaining`
    /// l'est : rien ne saute quand la mémoire se rend (R-1295).
    fn relax(&mut self, def: &RegionDef) {
        let fade = if self.remaining > self.dt {
            (self.remaining - self.dt) / self.remaining
        } else {
            0.0
        };
        if self.transients.springs {
            self.oscillate(def);
            for v in self.elastic.iter_mut().chain(&mut self.velocity) {
                *v = v.map(|c| c * fade);
            }
        } else {
            let keep = (1.0 - def.damping * self.dt).clamp(0.0, 1.0) * fade;
            for v in &mut self.elastic {
                *v = v.map(|c| c * keep);
            }
        }
        self.bound_elastic(def);
    }

    /// Ressorts amortis entre nœuds voisins, Euler semi-implicite à pas borné.
    fn oscillate(&mut self, def: &RegionDef) {
        let steps = (self.dt / SPRING_STEP).ceil().clamp(1.0, 32.0);
        let h = self.dt.min(steps * SPRING_STEP) / steps;
        let stiffness = SPRING_PULSE * SPRING_PULSE;
        let damp = 1.0 - 2.0 * SPRING_DAMPING * SPRING_PULSE * h;
        let res = def.lattice.res().map(usize::from);
        let strides = [1, res[0], res[0] * res[1]];
        for _ in 0..steps as u32 {
            let mut n = 0;
            for z in 0..res[2] {
                for y in 0..res[1] {
                    for x in 0..res[0] {
                        if !def.anchored(n) {
                            let mut sum = [0.0f32; 3];
                            let mut count = 0.0;
                            for (axis, at) in [x, y, z].into_iter().enumerate() {
                                let mut add = |m: usize| {
                                    for (s, e) in sum.iter_mut().zip(self.elastic[m]) {
                                        *s += e;
                                    }
                                    count += 1.0;
                                };
                                if at > 0 {
                                    add(n - strides[axis]);
                                }
                                if at + 1 < res[axis] {
                                    add(n + strides[axis]);
                                }
                            }
                            let own = self.elastic[n];
                            let v = &mut self.velocity[n];
                            for c in 0..3 {
                                let pull = sum[c] / count - own[c] - own[c];
                                v[c] = (v[c] + pull * stiffness * h) * damp;
                            }
                        }
                        n += 1;
                    }
                }
            }
            for (e, v) in self.elastic.iter_mut().zip(&self.velocity) {
                for c in 0..3 {
                    e[c] += v[c] * h;
                }
            }
        }
    }

    /// Ajoute à chaque sommet touché ce que la grille n'a pas su rendre du choc (R-213).
    fn update_residuals(&mut self, def: &RegionDef, dent: &Dent) {
        let step = def.law.step();
        let bound = def.law.max_disp() * RESIDUAL_SHARE;
        self.merged.clear();
        let mut old = self.residual.iter().peekable();
        for sample in &def.samples {
            let mut entry = ResidualEntry {
                vertex_index: sample.vertex,
                disp: [0; 3],
                flags: 0,
            };
            if let Some(found) = old.next_if(|e| e.vertex_index == sample.vertex) {
                entry = *found;
            }
            let weight = dent.weight(sample.position);
            if weight > 0.0 {
                let cell = CellAt::find(&def.lattice, sample.position);
                if !cell.nodes.iter().any(|n| def.anchored(*n)) {
                    let wanted = dent
                        .strike(
                            &def.law,
                            weight,
                            dent.fold(&def.law, sample.position),
                            [0; 3],
                        )
                        .plastic;
                    let mut value = cell.blend(|n| {
                        let (a, b) = (self.plastic[n], self.before[n]);
                        core::array::from_fn(|c| {
                            dequantize_i8(b[c], step) - dequantize_i8(a[c], step)
                        })
                    });
                    for c in 0..3 {
                        value[c] +=
                            dequantize_i8(wanted[c], step) + dequantize_i8(entry.disp[c], step);
                    }
                    let squared = length2(value);
                    let scale = if squared > bound * bound {
                        bound / squared.sqrt()
                    } else {
                        1.0
                    };
                    entry.disp = value.map(|v| quantize_i8(v * scale, step));
                }
            }
            if entry.disp != [0; 3] {
                self.merged.push(entry);
            }
        }
        keep_strongest(&mut self.merged, self.residual_cap);
        core::mem::swap(&mut self.residual, &mut self.merged);
    }
}

/// Ramène une liste de résidus à `cap` : les plus faibles partent, ce sont ceux qui se voient le moins. Un sommet déchiré
/// part le dernier : sans son entrée, le bord déchiré perdrait son matériau (R-1281).
pub(crate) fn keep_strongest(list: &mut Vec<ResidualEntry>, cap: usize) {
    if list.len() > cap {
        let strength =
            |e: &ResidualEntry| -> i32 { e.disp.iter().map(|c| i32::from(*c).pow(2)).sum() };
        list.sort_unstable_by_key(|e| (!e.is_torn(), -strength(e), e.vertex_index));
        list.truncate(cap);
        list.sort_unstable_by_key(|e| e.vertex_index);
    }
}

/// La position d'un point le long des axes de la boîte, en cellules depuis le premier nœud.
pub(crate) fn units(lattice: &Lattice, point: [f32; 3]) -> [f32; 3] {
    let origin = lattice.origin();
    core::array::from_fn(|axis| {
        let along = lattice.axes()[axis];
        let length = lattice.cell()[axis];
        (0..3)
            .map(|c| (point[c] - origin[c]) * along[c])
            .sum::<f32>()
            / (length * length)
    })
}

/// Carré de la longueur d'un vecteur.
pub(crate) fn length2(v: [f32; 3]) -> f32 {
    v[0] * v[0] + v[1] * v[1] + v[2] * v[2]
}

/// La cellule d'un point et ses huit poids trilinéaires. Un point hors de la boîte prend la cellule la plus proche et se
/// ramène à son bord.
#[derive(Debug, Clone, Copy)]
pub(crate) struct CellAt {
    pub nodes: [usize; 8],
    /// Son rang par axe.
    pub cell: [usize; 3],
    /// Position dans la cellule, par axe.
    pub at: [f32; 3],
}

impl CellAt {
    pub fn find(lattice: &Lattice, point: [f32; 3]) -> Self {
        let mut cell = [0usize; 3];
        let mut at = [0.0f32; 3];
        let units = units(lattice, point);
        for axis in 0..3 {
            let last = usize::from(lattice.res()[axis]) - 2;
            let inside = units[axis].clamp(0.0, (last + 1) as f32);
            cell[axis] = (inside as usize).min(last);
            at[axis] = inside - cell[axis] as f32;
        }
        Self {
            nodes: cell_nodes(lattice.res(), cell[0], cell[1], cell[2]),
            cell,
            at,
        }
    }

    /// Poids d'un coin.
    pub fn weight(&self, corner: usize) -> f32 {
        (0..3)
            .map(|axis| {
                if corner >> axis & 1 == 1 {
                    self.at[axis]
                } else {
                    1.0 - self.at[axis]
                }
            })
            .product()
    }

    /// Moyenne pondérée d'une valeur de nœud.
    pub fn blend(&self, value: impl Fn(usize) -> [f32; 3]) -> [f32; 3] {
        let mut out = [0.0; 3];
        for (corner, node) in self.nodes.iter().enumerate() {
            let w = self.weight(corner);
            for (o, v) in out.iter_mut().zip(value(*node)) {
                *o += v * w;
            }
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::region::DeformMaterial;
    use ax_det::DentMaterial;
    use ax_model::dm::deform::residual_flags;
    use ax_model::dm::integrity::DeformRegionDesc;

    /// T-1551 (ADR-246) — au plafond, un sommet déchiré part le dernier, quelle que soit la force de son déplacement : sans son
    /// entrée, le bord déchiré perdrait son matériau ; les autres partent du plus faible au plus fort, puis la liste reprend
    /// l'ordre des sommets.
    #[test]
    fn t1551_le_plafond_garde_les_sommets_dechires_d_abord() {
        let entry = |vertex_index: u32, strength: i8, flags: u8| ResidualEntry {
            vertex_index,
            disp: [strength, 0, 0],
            flags,
        };
        let mut list = vec![
            entry(1, 100, 0),
            entry(2, 0, residual_flags::TORN),
            entry(3, 50, 0),
            entry(4, 1, residual_flags::TORN),
            entry(5, 90, 0),
        ];
        keep_strongest(&mut list, 3);
        let kept: Vec<u32> = list.iter().map(|e| e.vertex_index).collect();
        assert_eq!(kept, [1, 2, 4]);
        // Sous le plafond, rien ne bouge.
        let mut few = vec![entry(7, 3, 0), entry(8, 0, residual_flags::TORN)];
        keep_strongest(&mut few, 2);
        assert_eq!(few.len(), 2);
        // Plus de sommets déchirés que de place : les plus forts d'entre eux restent, à égalité le plus petit rang.
        let mut torn = vec![
            entry(1, 5, residual_flags::TORN),
            entry(2, 9, residual_flags::TORN),
            entry(3, 9, residual_flags::TORN),
        ];
        keep_strongest(&mut torn, 2);
        let kept: Vec<u32> = torn.iter().map(|e| e.vertex_index).collect();
        assert_eq!(kept, [2, 3]);
    }

    /// T-1398 — un déplacement d'ensemble oscille à 5 Hz, amorti : à une demi-période il est de l'autre côté, réduit des
    /// deux tiers environ.
    #[test]
    fn t1398_un_noeud_oscille_a_cinq_hertz_et_s_amortit() {
        let desc = DeformRegionDesc {
            name_hash: 1,
            root_node: 0,
            part: 0,
            res: [4; 3],
            flags: 0,
            obb_center: [0.0; 3],
            obb_half: [1.0; 3],
            obb_rot: [0.0, 0.0, 0.0, 1.0],
            thickness: 0.002,
            max_disp: 0.2,
            anchor_mask_offset: 0,
            node_count: 64,
            hull_binding_offset: 0,
            hull_binding_count: 0,
            material: 0,
            _pad: 0,
        };
        let steel = DeformMaterial {
            dent: DentMaterial {
                hardness_pressure: 7.5e8,
                deformation_resistance: 1.0,
                spread_factor: 1.0,
                thickness_spread: 1.0,
                yield_strength: 2.5e8,
                plasticity: 0.8,
            },
            damping: 0.1,
            elasticity: 1.0,
            fracture_strength: 4.0e8,
        };
        let def = RegionDef::new(&desc, &steel, &[0; 8]).expect("région");
        let mut work = RegionWork {
            elastic: vec![[0.0, 0.0, 0.01]; 64],
            velocity: vec![[0.0; 3]; 64],
            dt: 0.1,
            ..RegionWork::default()
        };
        work.oscillate(&def);
        for e in &work.elastic {
            assert!((-0.0085..-0.005).contains(&e[2]), "{e:?}");
        }
    }
}
