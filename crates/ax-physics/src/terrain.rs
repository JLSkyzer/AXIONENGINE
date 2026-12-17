//! Le relief des chunks chargés, pour l'échelle des distances (ADR-207 D5, précision du 2026-12-17, A178).
//!
//! L'échelle d'un ensemble vaut 1 dès qu'un voisin est à moins de `near` blocs. Les tuiles de collision ne couvrent que
//! `world.tile_radius` sections autour d'une assembly (trois, 48 blocs par défaut) : un sol à 500 blocs sous un engin,
//! avec `near` = 2 000, n'est posé nulle part. Java donne donc, pour chaque chunk chargé d'une dimension où une échelle
//! est réglée, une **colonne** : la boîte du chunk, de son bas (`bottom`, le bas du monde) au-dessus de son plus haut
//! bloc qui arrête le mouvement, fluides exclus (`top`). La colonne est **prudente** : elle contient tout le sol du
//! chunk, si bien que la distance à elle ne dépasse jamais la distance au sol réel ; un engin la juge plus tôt proche,
//! jamais plus tard. Un chunk qui n'est pas chargé n'a pas de colonne : on ne sait rien de lui, ni de son vide.
//!
//! Le relief ne touche pas la physique : il ne sert qu'au jugement de `s_eff`, en coordonnées du monde, `f64`.

use ax_math::DVec3;
use std::collections::BTreeMap;

/// La colonne d'un chunk chargé (`SET_TERRAIN_COLUMNS`, ADR-207 D5) : de `bottom` à `top` (exclu), en blocs du monde,
/// sur les 16 × 16 blocs du chunk. `top <= bottom` retire la colonne : le chunk est vide ou n'est plus chargé.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TerrainColumn {
    /// L'abscisse du chunk (bloc `x >> 4`).
    pub chunk_x: i32,
    /// L'ordonnée du chunk (bloc `z >> 4`).
    pub chunk_z: i32,
    /// Le bas de la colonne, en blocs.
    pub bottom: i32,
    /// Le dessus de la colonne, exclu : un de plus que le plus haut bloc qui arrête le mouvement.
    pub top: i32,
}

impl TerrainColumn {
    /// Vrai si la colonne retire celle de son chunk.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.top <= self.bottom
    }
}

/// Côté d'une région, en chunks : le relief se range par régions de 16 × 16 chunks (256 blocs), chacune avec la boîte
/// qui englobe ses colonnes, pour ne visiter que celles qui peuvent être plus près que le meilleur voisin déjà trouvé.
const REGION_CHUNKS: i32 = 16;

/// Les colonnes d'une région, et leurs bornes verticales.
#[derive(Debug, Clone, Default)]
struct Region {
    columns: BTreeMap<(i32, i32), (i32, i32)>,
    bottom: i32,
    top: i32,
}

impl Region {
    /// Recalcule les bornes verticales après un changement.
    fn refresh(&mut self) {
        self.bottom = self.columns.values().map(|c| c.0).min().unwrap_or(0);
        self.top = self.columns.values().map(|c| c.1).max().unwrap_or(0);
    }
}

/// Le relief d'une dimension : ses colonnes, rangées par régions.
#[derive(Debug, Clone, Default)]
pub(crate) struct TerrainRelief {
    regions: BTreeMap<(i32, i32), Region>,
}

/// La distance entre deux boîtes alignées sur les axes, nulle si elles se touchent.
fn box_gap(min_a: DVec3, max_a: DVec3, min_b: DVec3, max_b: DVec3) -> f64 {
    let gap = (min_b - max_a).max(min_a - max_b).max(DVec3::ZERO);
    gap.length()
}

impl TerrainRelief {
    /// Pose ou retire des colonnes ; une colonne vide retire celle de son chunk.
    pub(crate) fn apply(&mut self, columns: &[TerrainColumn]) {
        let mut touched = Vec::new();
        for column in columns {
            let key = (
                column.chunk_x.div_euclid(REGION_CHUNKS),
                column.chunk_z.div_euclid(REGION_CHUNKS),
            );
            let region = self.regions.entry(key).or_default();
            if column.is_empty() {
                region.columns.remove(&(column.chunk_x, column.chunk_z));
            } else {
                region.columns.insert(
                    (column.chunk_x, column.chunk_z),
                    (column.bottom, column.top),
                );
            }
            touched.push(key);
        }
        touched.sort_unstable();
        touched.dedup();
        for key in touched {
            let empty = self.regions.get_mut(&key).is_none_or(|region| {
                region.refresh();
                region.columns.is_empty()
            });
            if empty {
                self.regions.remove(&key);
            }
        }
    }

    /// Le nombre de colonnes tenues.
    pub(crate) fn len(&self) -> usize {
        self.regions.values().map(|r| r.columns.len()).sum()
    }

    /// Vrai sans colonne.
    pub(crate) fn is_empty(&self) -> bool {
        self.regions.is_empty()
    }

    /// La distance, en blocs, de la boîte `min..max` à la plus proche colonne, si elle est à moins de `reach` ; l'infini
    /// sinon. S'arrête dès `enough` atteint.
    pub(crate) fn nearest(&self, min: DVec3, max: DVec3, reach: f64, enough: f64) -> f64 {
        let side = f64::from(REGION_CHUNKS * 16);
        let mut candidates: Vec<(f64, &Region)> = self
            .regions
            .iter()
            .filter_map(|(&(rx, rz), region)| {
                let low = DVec3::new(
                    f64::from(rx) * side,
                    f64::from(region.bottom),
                    f64::from(rz) * side,
                );
                let high = DVec3::new(low.x + side, f64::from(region.top), low.z + side);
                let bound = box_gap(min, max, low, high);
                (bound < reach).then_some((bound, region))
            })
            .collect();
        candidates.sort_by(|a, b| a.0.total_cmp(&b.0));
        let mut nearest = f64::INFINITY;
        for (bound, region) in candidates {
            if bound >= nearest {
                break;
            }
            for (&(cx, cz), &(bottom, top)) in &region.columns {
                let low = DVec3::new(
                    f64::from(cx) * 16.0,
                    f64::from(bottom),
                    f64::from(cz) * 16.0,
                );
                let high = DVec3::new(low.x + 16.0, f64::from(top), low.z + 16.0);
                nearest = nearest.min(box_gap(min, max, low, high));
            }
            if nearest <= enough {
                break;
            }
        }
        if nearest < reach {
            nearest
        } else {
            f64::INFINITY
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn colonne(chunk_x: i32, chunk_z: i32, bottom: i32, top: i32) -> TerrainColumn {
        TerrainColumn {
            chunk_x,
            chunk_z,
            bottom,
            top,
        }
    }

    #[test]
    fn la_distance_est_celle_de_la_colonne_la_plus_proche() {
        let mut relief = TerrainRelief::default();
        relief.apply(&[colonne(0, 0, -64, 64), colonne(40, 0, -64, 300)]);
        assert_eq!(relief.len(), 2);
        // Au-dessus du chunk 0 : la verticale.
        let d = relief.nearest(
            DVec3::new(4.0, 100.0, 4.0),
            DVec3::new(5.0, 101.0, 5.0),
            1e9,
            0.0,
        );
        assert_eq!(d, 36.0);
        // À côté du chunk 40 (x 640..656), à sa hauteur : l'horizontale, d'une autre région.
        let d = relief.nearest(
            DVec3::new(600.0, 200.0, 4.0),
            DVec3::new(601.0, 201.0, 5.0),
            1e9,
            0.0,
        );
        assert_eq!(d, 39.0);
        // Hors de portée : l'infini.
        let d = relief.nearest(
            DVec3::new(4.0, 100.0, 4.0),
            DVec3::new(5.0, 101.0, 5.0),
            30.0,
            0.0,
        );
        assert!(d.is_infinite());
        // Dedans : zéro.
        let d = relief.nearest(
            DVec3::new(4.0, 10.0, 4.0),
            DVec3::new(5.0, 11.0, 5.0),
            1e9,
            0.0,
        );
        assert_eq!(d, 0.0);
    }

    #[test]
    fn une_colonne_vide_se_retire_et_sa_region_avec() {
        let mut relief = TerrainRelief::default();
        relief.apply(&[colonne(-1, -1, -64, 64), colonne(-2, -1, -64, 200)]);
        relief.apply(&[colonne(-2, -1, 0, 0)]);
        assert_eq!(relief.len(), 1);
        // La borne de la région suit le retrait : le dessus redescend à 64.
        let d = relief.nearest(
            DVec3::new(-30.0, 100.0, -10.0),
            DVec3::new(-29.0, 101.0, -9.0),
            1e9,
            0.0,
        );
        assert!(
            (d - (36.0f64.powi(2) + 13.0f64.powi(2)).sqrt()).abs() < 1e-9,
            "{d}"
        );
        relief.apply(&[colonne(-1, -1, 5, 5)]);
        assert!(relief.is_empty());
    }

    #[test]
    fn la_region_la_plus_proche_suffit() {
        // Une région proche et beaucoup de lointaines : la plus proche fixe la distance, et l'arrêt anticipé la rend.
        let mut relief = TerrainRelief::default();
        let mut loin = Vec::new();
        for i in 0..64 {
            loin.push(colonne(1_000 + i, 0, -64, 64));
        }
        relief.apply(&loin);
        relief.apply(&[colonne(0, 0, -64, 64)]);
        let d = relief.nearest(
            DVec3::new(4.0, 70.0, 4.0),
            DVec3::new(5.0, 71.0, 5.0),
            1e9,
            0.0,
        );
        assert_eq!(d, 6.0);
        let assez = relief.nearest(
            DVec3::new(4.0, 70.0, 4.0),
            DVec3::new(5.0, 71.0, 5.0),
            1e9,
            10.0,
        );
        assert_eq!(assez, 6.0);
    }
}
