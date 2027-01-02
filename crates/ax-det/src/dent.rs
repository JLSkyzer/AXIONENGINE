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

/// Plus petite pression d'indentation admise, en pascals (13.3bis) : sous celle d'un toit de voiture, au-dessus de celle d'un
/// marcheur sur ses deux pieds.
pub const MIN_HARDNESS: f32 = 1.0e4;

/// Plus grande pression d'indentation admise, en pascals (13.3bis).
pub const MAX_HARDNESS: f32 = 1.0e11;

/// Le module apparent, en pascals, dont le rayon d'influence est celui de l'empreinte : l'acier générique (R-1032).
pub const REFERENCE_STIFFNESS: f32 = 2.0e11;

/// Un matériau n'élargit pas l'enfoncement de plus de ce facteur, ni ne le resserre de plus de son inverse.
pub const MAX_STIFFNESS_SPREAD: f32 = 4.0;

/// La pente d'un creux au plus, sa profondeur sur son rayon (R-2294) : celle d'une calotte que sa sphère a enfoncée de la moitié de
/// son rayon, où l'aire de 13.3bis s'arrête. Plus raide, la tôle ne se perce pas en aiguille, elle entraîne ce qui l'entoure.
pub const MAX_SLOPE: f32 = 0.5;

/// La longueur d'onde des plis, en cellules (R-2297) : la plus courte que les nœuds disent encore. Une tôle se plie court, et un choc deux
/// fois plus large fait plus de plis, pas des plis plus longs.
const PLEAT: f32 = 5.0;

/// La plus longue onde, en rayons du creux, dont un pli prend toute l'ampleur : plus étroit, le creux n'en contient pas un entier.
const PLEAT_ROOM: f32 = 2.0 / 3.0;

/// L'écart de travers d'un pli, sur son onde, là où la tôle est le plus serrée (R-2297). Un pli en triangle dont la tôle garde sa longueur
/// s'écarte d'un quart d'onde fois `√(2ε)` : le quart d'onde entier, serrée de moitié.
const CREASE: f32 = 0.25;

/// La distance à l'axe où un pli prend la moitié et plus de son ampleur, en rayons : sur l'axe même, la tôle n'a pas de côté où aller.
const HINGE: f32 = 0.25;

/// L'inverse du plus grand `r · (1 - r²)` : le serrage de la tôle sous le profil de 14.4, ramené à 1.
const SQUEEZE: f32 = 2.598_076;

/// Passes de [`settle`] où une cellule trop pleine pousse ses voisines sans que rien recule : la face frappée reste contre ce qui la
/// frappe, et c'est la tôle derrière elle qui se serre (14.4, étape 5).
const PUSHES: u32 = 16;

/// Passes de [`settle`], ensuite, où une cellule partage ce qu'elle n'a pas la place de prendre : un nœud ancré ne recule pas, lui.
const SPREADS: u32 = 40;

/// Passes de [`settle`], ensuite, qui réduisent de moitié avant de rendre un nœud à son état d'avant l'impact.
const HALVINGS: u32 = 4;

/// Passes de [`settle`] après la répartition. Au-delà, l'impact entier est rendu : le champ d'avant était sain.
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
    /// Rayon de l'empreinte, en mètres : ce que l'indenteur touche. Le même que `radius`, sauf d'un creux élargi (R-2294).
    pub print: f32,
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
        let touched = sqrt(impact.contact_area / core::f32::consts::PI) * law.spread + law.padding;
        let print = clamp(touched, law.min_radius, law.max_radius);
        // Ce que l'énergie écrase, `a² · d = 2 V / π`, ou l'empreinte si elle en contient déjà plus : un matériau qui répartit.
        let volume = 2.0 * (impact.deform_energy / law.hardness)
            / (core::f32::consts::PI * law.resistance * law.resistance);
        let spread = touched * touched * depth;
        let bulk = if spread > volume { spread } else { volume };
        let (depth, radius) = crater(bulk, depth, print, law);
        let keep = 1.0 - impact.shear_ratio;
        let push: [f32; 3] = core::array::from_fn(|c| {
            impact.tangent[c] * impact.shear_ratio - impact.normal[c] * keep
        });
        let norm = inv_sqrt(dot(push, push));
        Self {
            point: impact.point,
            depth,
            radius,
            print,
            direction: push.map(|c| c * norm),
            stress: impact.stress,
        }
    }

    /// Poids de l'impact en un point : `falloff(|x − P| / radius)`, nul au-delà du rayon.
    #[must_use]
    pub fn weight(&self, at: [f32; 3]) -> f32 {
        falloff(self.distance(at) / self.radius)
    }

    /// La contrainte que l'indenteur porte en un point, en pascals : elle s'arrête à son empreinte. Un creux élargi entraîne la
    /// tôle autour, il ne la déchire pas plus loin que ce qui la frappe.
    #[must_use]
    pub fn pressed(&self, at: [f32; 3]) -> f32 {
        self.stress * falloff(self.distance(at) / self.print)
    }

    fn distance(&self, at: [f32; 3]) -> f32 {
        let d: [f32; 3] = core::array::from_fn(|c| at[c] - self.point[c]);
        sqrt(dot(d, d))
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

    /// Le pli que le choc donne à la tôle en un point, en mètres, en travers de sa direction (14.4, étape 3 bis, R-2297).
    ///
    /// Une tôle serrée garde sa longueur : elle s'écarte de l'axe du choc, y revient une demi-onde plus loin, et ainsi de suite, en
    /// accordéon. L'ampleur suit le serrage, `r · (1 - r²)`, et non l'enfoncement : un capot se plie derrière un pare-chocs qui recule.
    /// Rien sur l'axe, rien au bord, rien pour un creux plat. L'onde est un triangle, sans transcendante.
    #[must_use]
    pub fn fold(&self, law: &DentLaw, at: [f32; 3]) -> [f32; 3] {
        let d: [f32; 3] = core::array::from_fn(|c| at[c] - self.point[c]);
        let squared = dot(d, d) / (self.radius * self.radius);
        if squared >= 1.0 || squared.is_nan() {
            return [0.0; 3];
        }
        let along = dot(d, self.direction);
        let length = law.min_radius * PLEAT;
        let path = (if along < 0.0 { -along } else { along }) / length;
        let near = path - ((path + 0.5) as i32) as f32;
        let wave = 1.0 - 4.0 * (if near < 0.0 { -near } else { near });
        let squeezed = SQUEEZE * sqrt(squared) * (1.0 - squared);
        // Une tôle flambe d'un coup : presque rien tant que la pente est faible, tout à la pente la plus forte.
        let slope = clamp(self.depth / (self.radius * MAX_SLOPE), 0.0, 1.0);
        let buckled = slope * slope * (3.0 - 2.0 * slope);
        let room = self.radius * PLEAT_ROOM;
        let tallest = CREASE * (if length < room { length } else { room });
        let across: [f32; 3] = core::array::from_fn(|c| d[c] - self.direction[c] * along);
        let hinge = self.radius * HINGE;
        let size =
            tallest * buckled * squeezed * wave * inv_sqrt(dot(across, across) + hinge * hinge);
        across.map(|c| c * size)
    }

    /// Étape 4 pour un nœud non ancré de poids `weight`, que [`fold`](Self::fold) écarte de `fold`.
    #[must_use]
    pub fn strike(&self, law: &DentLaw, weight: f32, fold: [f32; 3], plastic: Step3) -> Strike {
        let amount = self.depth * weight;
        let stress = self.stress * weight;
        let share = if stress > law.yield_strength {
            (stress - law.yield_strength) / stress * law.plasticity
        } else {
            0.0
        };
        let moved = |fold: [f32; 3]| {
            let delta: [f32; 3] = core::array::from_fn(|c| self.direction[c] * amount + fold[c]);
            let kept = delta.map(|c| c * share);
            let target: [f32; 3] =
                core::array::from_fn(|c| dequantize_i8(plastic[c], law.step) + kept[c]);
            (delta, kept, target)
        };
        let (mut delta, mut kept, mut target) = moved(fold);
        // Au bout de sa course, la tôle ne recule pas pour se plisser : la borne sert d'abord l'enfoncement.
        if dot(target, target) > law.max_disp * law.max_disp {
            (delta, kept, target) = moved([0.0; 3]);
        }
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

/// La profondeur et le rayon d'un creux de profondeur nominale `depth` et d'empreinte `print` (14.4, étape 2 bis, R-2294).
///
/// Une calotte peu profonde reste ce qu'elle est. Au-delà de [`MAX_SLOPE`] ou de `max_disp`, le creux garde son volume `bulk`
/// (`a² · d`) et s'élargit : `a³ = bulk / pente`, puis `a² = bulk / max_disp`.
fn crater(bulk: f32, depth: f32, print: f32, law: &DentLaw) -> (f32, f32) {
    let nominal = clamp(depth, 0.0, law.max_disp);
    if depth <= law.max_disp && depth <= print * MAX_SLOPE {
        return (nominal, print);
    }
    let mut wide = cube_root(bulk / MAX_SLOPE);
    if wide * MAX_SLOPE > law.max_disp {
        wide = sqrt(bulk / law.max_disp);
    }
    let radius = clamp(
        if wide > print { wide } else { print },
        print,
        law.max_radius,
    );
    let steepest = radius * MAX_SLOPE;
    (
        if nominal < steepest {
            nominal
        } else {
            steepest
        },
        radius,
    )
}

/// La racine cubique d'un nombre positif : `x⁴ = v · x`, dont chaque passe divise l'écart par quatre.
#[must_use]
pub fn cube_root(v: f32) -> f32 {
    let mut x = 1.0;
    for _ in 0..16 {
        x = sqrt(sqrt(v * x));
    }
    x
}

/// Vrai si un déplacement quantifié tient dans la sphère de `max_disp` (INV-18).
fn within_reach(q: Step3) -> bool {
    q.iter().map(|c| i32::from(*c).pow(2)).sum::<i32>() <= QUANT_MAX * QUANT_MAX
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
    while !within_reach(q) {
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

/// Étape 5 : aucune cellule ne reste retournée par `after` (T-819).
///
/// Une cellule que le choc retourne n'a pas la place de prendre son écart : ses nœuds vont à mi-chemin de leur moyenne (R-2294). Pendant
/// [`PUSHES`] passes, dans le sens du choc seulement : ce qui est devant reste où le choc l'a mis, et pousse. Puis, s'il y a derrière de
/// quoi l'arrêter, dans les deux sens, pendant [`SPREADS`] passes. `held` dit les nœuds ancrés, qui ne bougent pas, et aucun nœud ne
/// va à contresens de ce que le choc a fait à sa cellule, ni plus loin que le nœud de cette cellule que le choc a le plus déplacé : un
/// choc ne redresse pas les précédents. Quand cela n'a pas suffi — il ne reste plus rien à écraser —, l'écart du choc se réduit de
/// moitié, puis se rend.
///
/// La règle ne lit que le plastique quantifié. `before` est sain — nul, ou sorti d'ici — et une cellule retournée a donc
/// au moins un nœud changé. Le champ rendu n'a **aucune** cellule retournée, ou est `before`.
pub fn settle(
    lattice: &Lattice,
    step: f32,
    before: &[Step3],
    after: &mut [Step3],
    held: impl Fn(usize) -> bool,
) -> Settled {
    let mut settled = Settled::default();
    for sweep in 0..PUSHES + SPREADS + MAX_SWEEPS {
        // Répartir touche des nœuds de plus à chaque passe.
        let Some(cells) = changed_cells(lattice, before, after) else {
            return settled;
        };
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
                        if sweep < PUSHES + SPREADS {
                            let total = |field: &[Step3]| -> [i32; 3] {
                                core::array::from_fn(|c| {
                                    nodes.iter().map(|n| i32::from(field[*n][c])).sum()
                                })
                            };
                            let (sum, was) = (total(after), total(before));
                            let brought = brought(&nodes, before, after);
                            for n in nodes.into_iter().filter(|n| !held(*n)) {
                                let moved: Step3 = core::array::from_fn(|c| {
                                    let old = i32::from(before[n][c]);
                                    let now = i32::from(after[n][c]);
                                    // À mi-chemin de la moyenne, sans dépasser ce que le choc a apporté à la cellule.
                                    let (low, high) = brought[c];
                                    let shared =
                                        ((now * 8 + sum[c]) / 16).max(old + low).min(old + high);
                                    // Le sens du choc dans cette cellule ; nul, il n'y a rien à passer.
                                    let way = (sum[c] - was[c]).signum();
                                    // Ce que le nœud garde au moins : l'état d'avant, et, tant que l'on pousse, celui du choc.
                                    let kept = if sweep < PUSHES && (now - old) * way > 0 {
                                        now
                                    } else {
                                        old
                                    };
                                    (if (shared - kept) * way > 0 {
                                        shared
                                    } else {
                                        kept
                                    }) as i8
                                });
                                // Pris axe par axe, il peut dépasser la borne de la tôle : le nœud est alors au bout de sa course.
                                if within_reach(moved) {
                                    after[n] = moved;
                                }
                            }
                        } else {
                            for n in nodes {
                                after[n] =
                                    back(before[n], after[n], sweep < PUSHES + SPREADS + HALVINGS);
                            }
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

/// Ce qu'un choc a apporté aux nœuds d'une cellule, au moins et au plus, zéro compris, par axe.
///
/// Un nœud qui s'y tient en la partageant n'y ajoute rien : d'une passe à l'autre, ces bornes ne s'écartent jamais de celles du choc.
fn brought(nodes: &[usize; 8], before: &[Step3], after: &[Step3]) -> [(i32, i32); 3] {
    core::array::from_fn(|c| {
        nodes.iter().fold((0, 0), |(low, high), n| {
            let moved = i32::from(after[*n][c]) - i32::from(before[*n][c]);
            (
                if moved < low { moved } else { low },
                if moved > high { moved } else { high },
            )
        })
    })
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
