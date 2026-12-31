//! Ce qu'une tôle montre à un mod ou à un outil (23.2, ADR-243 D16) : où chaque région est partie, en mètres.
//!
//! Lecture seule, coutures comprises, champs endormis compris. Le déplacement d'un nœud est la somme du plastique et de
//! l'élastique, comme les sources `region.*` et `deform.*` d'une definition la lisent : un mod et une aiguille voient le même
//! chiffre.

use crate::level::DeformLevel;
use crate::region::RegionDef;
use crate::store::DeformStore;
use crate::tear::torn_count;
use ax_det::{dequantize_i8, Step3};
use ax_model::dm::handle::Handle;

/// Ce qu'une région montre.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RegionReading {
    /// La part qui la porte.
    pub part: u16,
    /// Ses nœuds par axe.
    pub res: [u8; 3],
    /// Le déplacement moyen de ses nœuds, en mètres.
    pub mean: f32,
    /// Le plus grand, en mètres.
    pub max: f32,
    /// La plus grande déformation relative le long d'une arête de la grille : `|Δd|` sur la longueur de l'arête.
    pub strain: f32,
    /// Ses cellules déchirées.
    pub torn: u32,
    /// Elle a cédé et n'est pas réparée (R-1282).
    pub ruptured: bool,
}

/// Ce qu'une assembly montre.
#[derive(Debug, Clone, PartialEq)]
pub struct AssemblyReading {
    /// Le niveau de qualité auquel elle se tient.
    pub level: DeformLevel,
    /// Ses régions, dans l'ordre de leur rang ; celles que rien n'a touchées sont à zéro.
    pub regions: Vec<RegionReading>,
}

impl DeformStore {
    /// Lit une assembly ; `None` si elle est inconnue.
    #[must_use]
    pub fn reading(&self, handle: Handle) -> Option<AssemblyReading> {
        let level = self.level_of(handle)?;
        let definition = self.definition(handle)?;
        let mut plastic = Vec::new();
        self.read_plastic(handle, &mut plastic)?;
        let ruptured = self.ruptured(handle);
        let regions = (0u16..)
            .zip(definition.regions())
            .map(|(rank, region)| {
                let moved = displacement(
                    region,
                    &plastic[usize::from(rank)],
                    &self.elastic(handle, rank),
                );
                let (mean, max, strain) = measure(region, &moved);
                RegionReading {
                    part: region.part(),
                    res: region.lattice().res(),
                    mean,
                    max,
                    strain,
                    torn: torn_count(&self.torn(handle, rank)),
                    ruptured: ruptured.iter().any(|(at, _)| *at == rank),
                }
            })
            .collect();
        Some(AssemblyReading { level, regions })
    }

    /// Le déplacement de chaque nœud d'une région, en mètres dans le repère de sa part, dans l'ordre de la grille (x d'abord,
    /// puis y, puis z) ; des zéros si rien n'y a bougé, `None` si l'assembly ou la région est inconnue.
    #[must_use]
    pub fn displacement(&self, handle: Handle, region: u16) -> Option<Vec<[f32; 3]>> {
        let def = self
            .definition(handle)?
            .regions()
            .get(usize::from(region))?;
        let mut plastic = Vec::new();
        self.read_plastic(handle, &mut plastic)?;
        let mut moved = displacement(
            def,
            &plastic[usize::from(region)],
            &self.elastic(handle, region),
        );
        moved.resize(def.lattice().node_count(), [0.0; 3]);
        Some(moved)
    }
}

/// Plastique et élastique ensemble ; vide si aucun des deux n'est tenu.
fn displacement(region: &RegionDef, plastic: &[Step3], elastic: &[[f32; 3]]) -> Vec<[f32; 3]> {
    let step = region.law().step();
    (0..plastic.len().max(elastic.len()))
        .map(|node| {
            let kept = plastic
                .get(node)
                .map_or([0.0; 3], |q| q.map(|c| dequantize_i8(c, step)));
            let sprung = elastic.get(node).copied().unwrap_or_default();
            core::array::from_fn(|c| kept[c] + sprung[c])
        })
        .collect()
}

/// Le déplacement moyen, le plus grand, et la plus grande déformation relative d'une arête.
fn measure(region: &RegionDef, moved: &[[f32; 3]]) -> (f32, f32, f32) {
    if moved.is_empty() {
        return (0.0, 0.0, 0.0);
    }
    let norm = |v: [f32; 3]| (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt();
    let (mut sum, mut max, mut strain) = (0.0f64, 0.0f32, 0.0f32);
    let res = region.lattice().res().map(usize::from);
    let cell = region.lattice().cell();
    let stride = [1, res[0], res[0] * res[1]];
    for (node, d) in moved.iter().enumerate() {
        let length = norm(*d);
        sum += f64::from(length);
        max = max.max(length);
        let at = [node % res[0], node / stride[1] % res[1], node / stride[2]];
        for axis in 0..3 {
            if at[axis] + 1 < res[axis] {
                let next = moved[node + stride[axis]];
                strain = strain.max(norm(core::array::from_fn(|c| next[c] - d[c])) / cell[axis]);
            }
        }
    }
    ((sum / moved.len() as f64) as f32, max, strain)
}
