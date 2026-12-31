//! Le noyau d'impact du champ de déformation (14.4, C-42, ADR-237).
//!
//! Comme [`crate::kernel`], ce module est un **contrat sur des bits** : `+ - * /`, `sqrt`, des comparaisons, des entiers,
//! dans l'ordre écrit ici. Il ne lit qu'un [`KernelImpact`] (donc un impact déjà arrondi, R-292), la loi de la région et
//! le champ plastique **quantifié**. Rien de transitoire n'y entre : un champ élastique, un niveau de qualité ou un nombre
//! de workers ne peuvent donc pas changer un nœud.
//!
//! ```text
//! KernelImpact + DentLaw --Dent::new--> profondeur, rayon, direction
//!   chaque nœud non ancré, par index croissant --Dent::strike--> plastique + part élastique
//!   le champ entier --settle--> aucune cellule retournée
//! ```

use crate::impact::KernelImpact;
use crate::kernel::{clamp, dequantize_i8, falloff, inv_sqrt, quantize_i8, QUANT_MAX};

/// Un déplacement plastique, en pas de quantification.
pub type Step3 = [i8; 3];

/// Plus petite pression d'indentation admise, en pascals (13.3bis).
pub const MIN_HARDNESS: f32 = 1.0e5;

/// Plus grande pression d'indentation admise, en pascals (13.3bis).
pub const MAX_HARDNESS: f32 = 1.0e11;

/// Le module apparent, en pascals, dont le rayon d'influence est celui de l'empreinte : l'acier générique (R-1032).
pub const REFERENCE_STIFFNESS: f32 = 2.0e11;

/// Un matériau n'élargit pas l'enfoncement de plus de ce facteur, ni ne le resserre de plus de son inverse.
pub const MAX_STIFFNESS_SPREAD: f32 = 4.0;

/// Passes de [`settle`] qui réduisent de moitié avant de rendre un nœud à son état d'avant l'impact (14.4, étape 5).
const HALVINGS: u32 = 4;

/// Passes de [`settle`] en tout. Au-delà, l'impact entier est rendu : le champ d'avant était sain.
const MAX_SWEEPS: u32 = 16;

/// Somme des carrés des déformations sous laquelle une cellule ne peut pas être retournée : `‖F − I‖ < 1` suffit, et la
/// marge couvre les arrondis.
const SAFE_STRAIN: f32 = 0.95;

fn sqrt(x: f32) -> f32 {
    x.sqrt()
}

fn dot(a: [f32; 3], b: [f32; 3]) -> f32 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

fn positive(x: f32) -> bool {
    x > 0.0 && x <= f32::MAX
}

/// La grille de nœuds d'une région, dans l'espace de sa part.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Lattice {
    res: [u8; 3],
    origin: [f32; 3],
    /// Le vecteur d'une cellule le long de chaque axe de la boîte.
    axes: [[f32; 3]; 3],
    /// La longueur d'une cellule le long de chaque axe.
    cell: [f32; 3],
    extent: f32,
}

impl Lattice {
    /// Pose la grille sur une boîte orientée. `rotation` est un quaternion `x, y, z, w`, normalisé ici.
    ///
    /// `None` si une résolution sort de `[2, 16]`, si la boîte n'a pas de volume, ou si une valeur n'est pas finie.
    #[must_use]
    pub fn new(res: [u8; 3], center: [f32; 3], half: [f32; 3], rotation: [f32; 4]) -> Option<Self> {
        if res.iter().any(|r| !(2..=16).contains(r))
            || !half.iter().all(|h| positive(*h))
            || !center.iter().all(|c| *c >= f32::MIN && *c <= f32::MAX)
        {
            return None;
        }
        let [x, y, z, w] = rotation;
        let norm = inv_sqrt(x * x + y * y + z * z + w * w);
        if norm == 0.0 {
            return None;
        }
        let (x, y, z, w) = (x * norm, y * norm, z * norm, w * norm);
        let columns = [
            [
                1.0 - 2.0 * (y * y + z * z),
                2.0 * (x * y + w * z),
                2.0 * (x * z - w * y),
            ],
            [
                2.0 * (x * y - w * z),
                1.0 - 2.0 * (x * x + z * z),
                2.0 * (y * z + w * x),
            ],
            [
                2.0 * (x * z + w * y),
                2.0 * (y * z - w * x),
                1.0 - 2.0 * (x * x + y * y),
            ],
        ];
        let mut origin = center;
        let mut axes = [[0.0; 3]; 3];
        let mut cell = [0.0; 3];
        let mut extent = 0.0;
        for axis in 0..3 {
            let length = 2.0 * half[axis];
            cell[axis] = length / f32::from(res[axis] - 1);
            for c in 0..3 {
                origin[c] -= columns[axis][c] * half[axis];
                axes[axis][c] = columns[axis][c] * cell[axis];
            }
            if length > extent {
                extent = length;
            }
        }
        (positive(extent) && cell.iter().all(|c| positive(*c * *c))).then_some(Self {
            res,
            origin,
            axes,
            cell,
            extent,
        })
    }

    /// Nœuds par axe.
    #[must_use]
    pub const fn res(&self) -> [u8; 3] {
        self.res
    }

    /// Nœuds de la grille.
    #[must_use]
    pub const fn node_count(&self) -> usize {
        self.res[0] as usize * self.res[1] as usize * self.res[2] as usize
    }

    /// Vecteur d'une cellule le long de chaque axe de la boîte.
    #[must_use]
    pub const fn axes(&self) -> [[f32; 3]; 3] {
        self.axes
    }

    /// Le coin de nœud `(0, 0, 0)`.
    #[must_use]
    pub const fn origin(&self) -> [f32; 3] {
        self.origin
    }

    /// Longueur d'une cellule le long de chaque axe.
    #[must_use]
    pub const fn cell(&self) -> [f32; 3] {
        self.cell
    }

    /// Le plus grand côté d'une cellule, plancher du rayon d'influence : un impact au centre d'une cellule en est
    /// au plus à 0,87 fois, il touche donc toujours un nœud.
    #[must_use]
    pub fn cell_size(&self) -> f32 {
        let [a, b, c] = self.cell;
        let ab = if a > b { a } else { b };
        if ab > c {
            ab
        } else {
            c
        }
    }

    /// Le plus grand côté de la boîte, plafond du rayon d'influence.
    #[must_use]
    pub const fn extent(&self) -> f32 {
        self.extent
    }

    /// Le premier nœud d'une rangée le long de x.
    #[must_use]
    pub fn row(&self, y: usize, z: usize) -> [f32; 3] {
        let (y, z) = (y as f32, z as f32);
        core::array::from_fn(|c| (self.origin[c] + self.axes[2][c] * z) + self.axes[1][c] * y)
    }

    /// La position d'un nœud : la rangée, puis le pas le long de x.
    #[must_use]
    pub fn node(&self, x: usize, y: usize, z: usize) -> [f32; 3] {
        let row = self.row(y, z);
        core::array::from_fn(|c| row[c] + self.axes[0][c] * x as f32)
    }
}

/// Ce que le matériau et la région imposent au noyau (14.4).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DentLaw {
    hardness: f32,
    resistance: f32,
    spread: f32,
    padding: f32,
    yield_strength: f32,
    plasticity: f32,
    max_disp: f32,
    step: f32,
    min_radius: f32,
    max_radius: f32,
}

/// Les grandeurs du matériau que le noyau lit (DM-07).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DentMaterial {
    /// Pression d'indentation, en pascals.
    pub hardness_pressure: f32,
    /// Diviseur de la profondeur, sans dimension.
    pub deformation_resistance: f32,
    /// Facteur d'étalement du rayon.
    pub spread_factor: f32,
    /// Part de l'épaisseur ajoutée au rayon.
    pub thickness_spread: f32,
    /// Limite d'élasticité, en pascals.
    pub yield_strength: f32,
    /// Part de l'excès qui reste, dans `[0, 1]`.
    pub plasticity: f32,
}

impl DentLaw {
    /// Réunit un matériau et une région. `None` si une grandeur sort de son domaine ; rien n'est ramené en silence.
    #[must_use]
    pub fn new(
        material: &DentMaterial,
        thickness: f32,
        max_disp: f32,
        lattice: &Lattice,
    ) -> Option<Self> {
        let step = max_disp / QUANT_MAX as f32;
        let padding = thickness * material.thickness_spread;
        let sound = (MIN_HARDNESS..=MAX_HARDNESS).contains(&material.hardness_pressure)
            && positive(material.deformation_resistance)
            && positive(material.spread_factor)
            && (0.0..=f32::MAX).contains(&padding)
            && positive(material.yield_strength)
            && (0.0..=1.0).contains(&material.plasticity)
            && positive(max_disp)
            && positive(step);
        sound.then_some(Self {
            hardness: material.hardness_pressure,
            resistance: material.deformation_resistance,
            spread: material.spread_factor,
            padding,
            yield_strength: material.yield_strength,
            plasticity: material.plasticity,
            max_disp,
            step,
            min_radius: lattice.cell_size(),
            max_radius: lattice.extent(),
        })
    }

    /// Pas de quantification, `max_disp / 127`, en mètres.
    #[must_use]
    pub const fn step(&self) -> f32 {
        self.step
    }

    /// Déplacement maximal, en mètres.
    #[must_use]
    pub const fn max_disp(&self) -> f32 {
        self.max_disp
    }
}

/// L'empreinte d'un impact dans une région : étapes 1 à 3 de 14.4.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Dent {
    /// Le point d'impact.
    pub point: [f32; 3],
    /// Profondeur au centre, en mètres.
    pub depth: f32,
    /// Rayon d'influence, en mètres.
    pub radius: f32,
    /// Direction de l'enfoncement, unitaire.
    pub direction: [f32; 3],
    /// Contrainte au centre, en pascals.
    pub stress: f32,
}

/// Ce qu'un impact fait à un nœud.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Strike {
    /// Le nouveau déplacement plastique.
    pub plastic: Step3,
    /// La part élastique, en mètres, à ajouter au champ transitoire.
    pub elastic: [f32; 3],
}

impl Dent {
    /// Étapes 1 à 3 : profondeur, rayon d'influence, direction.
    #[must_use]
    pub fn new(impact: &KernelImpact, law: &DentLaw) -> Self {
        let depth = indentation_depth(impact.deform_energy, law.hardness, impact.indenter_radius)
            / law.resistance;
        let radius = sqrt(impact.contact_area / core::f32::consts::PI) * law.spread + law.padding;
        let keep = 1.0 - impact.shear_ratio;
        let push: [f32; 3] = core::array::from_fn(|c| {
            impact.tangent[c] * impact.shear_ratio - impact.normal[c] * keep
        });
        let norm = inv_sqrt(dot(push, push));
        Self {
            point: impact.point,
            depth: clamp(depth, 0.0, law.max_disp),
            radius: clamp(radius, law.min_radius, law.max_radius),
            direction: push.map(|c| c * norm),
            stress: impact.stress,
        }
    }

    /// Poids de l'impact en un point : `falloff(|x − P| / radius)`, nul au-delà du rayon.
    #[must_use]
    pub fn weight(&self, at: [f32; 3]) -> f32 {
        let d = [
            at[0] - self.point[0],
            at[1] - self.point[1],
            at[2] - self.point[2],
        ];
        falloff(sqrt(dot(d, d)) / self.radius)
    }

    /// Les poids de huit nœuds de suite d'une rangée, au bit près ceux de [`weight`](Self::weight) (R-1291).
    ///
    /// `row` est [`Lattice::row`], `along` le vecteur d'une cellule le long de x, `first` le rang du premier.
    #[must_use]
    pub fn weights(&self, row: [f32; 3], along: [f32; 3], first: usize) -> [f32; 8] {
        let mut squared = [0.0f32; 8];
        for (lane, out) in squared.iter_mut().enumerate() {
            let x = (first + lane) as f32;
            let dx = (row[0] + along[0] * x) - self.point[0];
            let dy = (row[1] + along[1] * x) - self.point[1];
            let dz = (row[2] + along[2] * x) - self.point[2];
            *out = dx * dx + dy * dy + dz * dz;
        }
        let mut out = [0.0f32; 8];
        for lane in 0..8 {
            // `falloff` borne son entrée à [0, 1] : la distance relative est positive et finie, seule la borne haute joue.
            let r = sqrt(squared[lane]) / self.radius;
            let r = if r > 1.0 { 1.0 } else { r };
            let t = 1.0 - r * r;
            out[lane] = t * t;
        }
        out
    }

    /// Étape 4 pour un nœud non ancré de poids `weight`.
    #[must_use]
    pub fn strike(&self, law: &DentLaw, weight: f32, plastic: Step3) -> Strike {
        let amount = self.depth * weight;
        let stress = self.stress * weight;
        let share = if stress > law.yield_strength {
            (stress - law.yield_strength) / stress * law.plasticity
        } else {
            0.0
        };
        let delta = self.direction.map(|c| c * amount);
        let kept = delta.map(|c| c * share);
        let target = core::array::from_fn(|c| dequantize_i8(plastic[c], law.step) + kept[c]);
        Strike {
            // Sans part plastique, le nœud garde ses entiers : les relire puis les arrondir est exact, mais inutile.
            plastic: if share > 0.0 {
                quantize_bounded(target, law)
            } else {
                plastic
            },
            elastic: core::array::from_fn(|c| delta[c] - kept[c]),
        }
    }
}

/// Ce que le module apparent fait au rayon d'influence (11.3, amendement A423) : un matériau rigide concentre l'enfoncement, un
/// matériau souple le répartit. `(E_ref / E)^(1/4)`, borné : cinq décades de raideur, du caoutchouc à l'acier, ne valent pas un
/// facteur vingt sur une tôle. Une raideur nulle ou non finie ne dit rien : `1`.
#[must_use]
pub fn stiffness_spread(stiffness: f32) -> f32 {
    if !(stiffness > 0.0 && stiffness.is_finite()) {
        return 1.0;
    }
    clamp(
        sqrt(sqrt(REFERENCE_STIFFNESS / stiffness)),
        1.0 / MAX_STIFFNESS_SPREAD,
        MAX_STIFFNESS_SPREAD,
    )
}

/// Profondeur d'indentation d'une énergie sous une pression, `√(E / H / (π R))` (13.3bis), sans le diviseur du matériau.
#[must_use]
pub fn indentation_depth(energy: f32, hardness: f32, indenter_radius: f32) -> f32 {
    let volume = energy / hardness;
    sqrt(volume / (core::f32::consts::PI * indenter_radius))
}

/// Borne un vecteur à une longueur, puis l'arrondit au pas du champ.
///
/// La borne porte sur la longueur, pas sur chaque composante : `max_disp` par composante laisserait un nœud partir
/// à 1,7 fois sa limite en diagonale (INV-18). Elle tient en entiers : `x² + y² + z² ≤ 127²`.
fn quantize_bounded(v: [f32; 3], law: &DentLaw) -> Step3 {
    let squared = dot(v, v);
    let v = if squared > law.max_disp * law.max_disp {
        let scale = law.max_disp * inv_sqrt(squared);
        v.map(|c| c * scale)
    } else {
        v
    };
    let mut q = v.map(|c| quantize_i8(c, law.step));
    while q.iter().map(|c| i32::from(*c) * i32::from(*c)).sum::<i32>() > QUANT_MAX * QUANT_MAX {
        // L'arrondi a dépassé la sphère : la plus grande composante, la première à égalité, recule d'un pas.
        let mut largest = 0;
        for c in 1..3 {
            if i32::from(q[c]).pow(2) > i32::from(q[largest]).pow(2) {
                largest = c;
            }
        }
        q[largest] -= if q[largest] > 0 { 1 } else { -1 };
    }
    q
}

/// Ce que [`settle`] a trouvé.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct Settled {
    /// Cellules retournées par l'impact, comptées à la première passe.
    pub inverted: u32,
    /// L'impact a été rendu en entier.
    pub reverted: bool,
    /// Majorant de `‖F − I‖` sur les cellules que l'impact a changées.
    pub strain: f32,
}

/// Étape 5 : ramène vers `before` les nœuds de toute cellule que `after` retourne (T-819).
///
/// La règle ne lit que le plastique quantifié. `before` est sain — nul, ou sorti d'ici — et une cellule retournée a donc
/// au moins un nœud changé : chaque passe réduit de moitié l'écart de ses huit nœuds, en entiers, et à partir de la
/// cinquième les rend à `before`. Le champ rendu n'a **aucune** cellule retournée, ou est `before`.
pub fn settle(lattice: &Lattice, step: f32, before: &[Step3], after: &mut [Step3]) -> Settled {
    let mut settled = Settled::default();
    let Some(cells) = changed_cells(lattice, before, after) else {
        return settled;
    };
    for sweep in 0..MAX_SWEEPS {
        let mut inverted = 0;
        let mut strain = 0.0;
        for z in cells[2].clone() {
            for y in cells[1].clone() {
                for x in cells[0].clone() {
                    let nodes = cell_nodes(lattice.res, x, y, z);
                    if nodes.iter().all(|n| before[*n] == after[*n]) {
                        continue;
                    }
                    let corners = nodes.map(|n| after[n].map(|c| dequantize_i8(c, step)));
                    let state = cell_state(lattice, &corners);
                    if state.inverted {
                        inverted += 1;
                        for n in nodes {
                            after[n] = back(before[n], after[n], sweep < HALVINGS);
                        }
                    } else if state.strain > strain {
                        strain = state.strain;
                    }
                }
            }
        }
        if sweep == 0 {
            settled.inverted = inverted;
        }
        if inverted == 0 {
            settled.strain = strain;
            return settled;
        }
    }
    after.copy_from_slice(before);
    settled.reverted = true;
    settled
}

/// Un nœud à mi-chemin de son état d'avant, tronqué vers lui ; ou cet état même.
fn back(before: Step3, after: Step3, halve: bool) -> Step3 {
    if !halve {
        return before;
    }
    core::array::from_fn(|c| {
        let old = i32::from(before[c]);
        (old + (i32::from(after[c]) - old) / 2) as i8
    })
}

/// Les cellules qui touchent un nœud changé, une plage par axe ; `None` si rien n'a changé.
fn changed_cells(
    lattice: &Lattice,
    before: &[Step3],
    after: &[Step3],
) -> Option<[core::ops::Range<usize>; 3]> {
    let res = lattice.res.map(usize::from);
    let mut low = res;
    let mut high = [0usize; 3];
    let mut n = 0;
    for z in 0..res[2] {
        for y in 0..res[1] {
            for x in 0..res[0] {
                if before[n] != after[n] {
                    for (axis, at) in [x, y, z].into_iter().enumerate() {
                        low[axis] = low[axis].min(at);
                        high[axis] = high[axis].max(at);
                    }
                }
                n += 1;
            }
        }
    }
    (low[0] < res[0]).then(|| {
        core::array::from_fn(|axis| {
            low[axis].saturating_sub(1)..(high[axis] + 1).min(res[axis] - 1)
        })
    })
}

/// Les huit nœuds d'une cellule : le bit 0 du rang est x, le bit 1 y, le bit 2 z.
#[must_use]
pub fn cell_nodes(res: [u8; 3], x: usize, y: usize, z: usize) -> [usize; 8] {
    let [rx, ry, _] = res.map(usize::from);
    let first = x + rx * (y + ry * z);
    core::array::from_fn(|corner| {
        first + (corner & 1) + rx * ((corner >> 1 & 1) + ry * (corner >> 2))
    })
}

/// L'état d'une cellule déplacée.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CellState {
    /// Le jacobien n'est pas strictement positif en l'un des huit coins.
    pub inverted: bool,
    /// Majorant de `‖F − I‖` dans la cellule.
    pub strain: f32,
}

/// Juge une cellule aux déplacements de ses huit coins, rangés comme [`cell_nodes`].
#[must_use]
pub fn cell_state(lattice: &Lattice, corners: &[[f32; 3]; 8]) -> CellState {
    // L'écart de déplacement le long de chaque arête, et sa plus grande déformation par axe.
    let mut edges = [[[0.0f32; 3]; 4]; 3];
    let mut strain = 0.0;
    for (axis, slots) in edges.iter_mut().enumerate() {
        let bit = 1 << axis;
        let mut largest = 0.0;
        let mut slot = 0;
        for corner in 0..8 {
            if corner & bit == 0 {
                let edge: [f32; 3] =
                    core::array::from_fn(|c| corners[corner | bit][c] - corners[corner][c]);
                let squared = dot(edge, edge);
                if squared > largest {
                    largest = squared;
                }
                slots[slot] = edge;
                slot += 1;
            }
        }
        strain += largest / (lattice.cell[axis] * lattice.cell[axis]);
    }
    let inverted = strain >= SAFE_STRAIN && {
        (0..8).any(|corner: usize| {
            let (x, y, z) = (corner & 1, corner >> 1 & 1, corner >> 2);
            let edge = |axis: usize, slot: usize| -> [f32; 3] {
                core::array::from_fn(|c| lattice.axes[axis][c] + edges[axis][slot][c])
            };
            let (a, b, c) = (edge(0, y + 2 * z), edge(1, x + 2 * z), edge(2, x + 2 * y));
            let cross = [
                b[1] * c[2] - b[2] * c[1],
                b[2] * c[0] - b[0] * c[2],
                b[0] * c[1] - b[1] * c[0],
            ];
            // `!(d > 0)` : un jacobien nul ou non fini est un retournement.
            !matches!(
                dot(a, cross).partial_cmp(&0.0),
                Some(core::cmp::Ordering::Greater)
            )
        })
    };
    CellState {
        inverted,
        strain: sqrt(strain),
    }
}
