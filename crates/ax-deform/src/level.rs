//! Les cinq niveaux de qualité (14.5) et la vue réduite d'un champ (R-1231).

use crate::region::RegionDef;
use ax_det::Step3;

/// Un niveau de déformation. Il ne décide que de ce qui se voit : le champ plastique est le même à tous (R-1233).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Default)]
#[repr(u8)]
pub enum DeformLevel {
    /// `Q-0` : le champ se tient à jour et ne s'affiche pas ; les variantes de mesh prennent le relais (R-1232).
    Off = 0,
    /// `Q-1` : plastique, vu sur 6 nœuds par axe au plus.
    Low = 1,
    /// `Q-2` : et élastique, 10 nœuds par axe.
    #[default]
    Medium = 2,
    /// `Q-3` : et résidus par sommet, 14 nœuds par axe.
    High = 3,
    /// `Q-4` : et ressorts entre nœuds, résolution entière.
    Ultra = 4,
}

impl DeformLevel {
    /// Tous les niveaux, du plus bas au plus haut.
    pub const ALL: [DeformLevel; 5] = [
        DeformLevel::Off,
        DeformLevel::Low,
        DeformLevel::Medium,
        DeformLevel::High,
        DeformLevel::Ultra,
    ];

    /// Traduit un rang ; `None` au-delà de 4.
    #[must_use]
    pub fn from_u8(raw: u8) -> Option<Self> {
        Self::ALL.get(usize::from(raw)).copied()
    }

    /// Nœuds par axe au plus dans la vue ; `None` quand rien ne s'affiche.
    #[must_use]
    pub const fn max_res(self) -> Option<u8> {
        match self {
            DeformLevel::Off => None,
            DeformLevel::Low => Some(6),
            DeformLevel::Medium => Some(10),
            DeformLevel::High => Some(14),
            DeformLevel::Ultra => Some(16),
        }
    }

    /// Le champ élastique existe.
    #[must_use]
    pub fn elastic(self) -> bool {
        self >= DeformLevel::Medium
    }

    /// Les résidus par sommet existent.
    #[must_use]
    pub fn residual(self) -> bool {
        self >= DeformLevel::High
    }

    /// Les nœuds sont liés par des ressorts.
    #[must_use]
    pub fn springs(self) -> bool {
        self == DeformLevel::Ultra
    }
}

/// La résolution affichée d'une région à un niveau ; `None` à `Q-0`.
#[must_use]
pub fn effective_res(res: [u8; 3], level: DeformLevel) -> Option<[u8; 3]> {
    level.max_res().map(|max| res.map(|r| r.min(max)))
}

/// Le nœud de la vue qui moyenne le nœud `at`, le long d'un axe de `from` nœuds vu sur `to` : le plus proche, les deux
/// bouts sur eux-mêmes.
#[must_use]
pub(crate) fn bucket(at: usize, from: u8, to: u8) -> usize {
    let (from, to) = (usize::from(from) - 1, usize::from(to) - 1);
    (2 * at * to + from) / (2 * from)
}

/// Un champ tel qu'un niveau le montre.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct View {
    /// Nœuds par axe.
    pub res: [u8; 3],
    /// Plastique, en pas.
    pub plastic: Vec<Step3>,
    /// Élastique, en mètres ; vide sans.
    pub elastic: Vec<[f32; 3]>,
    sums: Vec<[i32; 4]>,
    moving: Vec<[f32; 3]>,
}

impl View {
    /// Réduit un champ entier à la résolution d'un niveau, par moyenne des nœuds.
    ///
    /// Un nœud de la vue qui couvre un ancrage ne bouge pas : la moyenne décollerait un bord soudé.
    pub fn fill(
        &mut self,
        region: &RegionDef,
        res: [u8; 3],
        plastic: &[Step3],
        elastic: Option<&[[f32; 3]]>,
    ) {
        let from = region.lattice.res();
        let count = res.iter().map(|r| usize::from(*r)).product();
        self.res = res;
        self.sums.clear();
        self.sums.resize(count, [0; 4]);
        self.moving.clear();
        self.moving
            .resize(if elastic.is_some() { count } else { 0 }, [0.0; 3]);
        let mut n = 0;
        for z in 0..usize::from(from[2]) {
            let bz = bucket(z, from[2], res[2]) * usize::from(res[1]);
            for y in 0..usize::from(from[1]) {
                let by = (bz + bucket(y, from[1], res[1])) * usize::from(res[0]);
                for x in 0..usize::from(from[0]) {
                    let to = by + bucket(x, from[0], res[0]);
                    let sum = &mut self.sums[to];
                    if region.anchored(n) {
                        sum[3] = i32::MIN;
                    } else if sum[3] >= 0 {
                        for (s, q) in sum.iter_mut().zip(plastic[n]) {
                            *s += i32::from(q);
                        }
                        sum[3] += 1;
                        if let Some(elastic) = elastic {
                            for (s, e) in self.moving[to].iter_mut().zip(elastic[n]) {
                                *s += e;
                            }
                        }
                    }
                    n += 1;
                }
            }
        }
        self.plastic.clear();
        self.plastic.extend(self.sums.iter().map(|sum| {
            let [x, y, z, count] = *sum;
            if count <= 0 {
                [0; 3]
            } else {
                [x, y, z].map(|s| mean(s, count))
            }
        }));
        self.elastic.clear();
        self.elastic
            .extend(self.moving.iter().zip(&self.sums).map(|(moving, sum)| {
                if sum[3] <= 0 {
                    [0.0; 3]
                } else {
                    moving.map(|m| m / sum[3] as f32)
                }
            }));
    }
}

/// Moyenne entière, demi-loin-de-zéro. Une moyenne ne dépasse pas ses termes : elle tient dans un `i8`.
fn mean(sum: i32, count: i32) -> i8 {
    let half = if sum < 0 { -count } else { count };
    ((2 * sum + half) / (2 * count)) as i8
}
