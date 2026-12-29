//! La table de coutures d'un pavage (ADR-234 D3) : les nœuds de deux régions qui n'en font qu'un.

use ax_model::dm::integrity::SeamNodeDesc;
use std::collections::BTreeMap;

/// Ce que la couture d'une région demande de savoir d'elle.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct SeamInfo {
    /// Rang du groupe : deux régions de groupes différents ne se touchent jamais.
    pub group: usize,
    /// Coordonnées de la tuile.
    pub tile: [u32; 3],
    /// Résolution du lattice.
    pub res: [u8; 3],
    /// Axes pavés.
    pub tiled: [bool; 3],
}

/// Les 13 directions de voisinage « positives » : chaque voisin est examiné une fois, depuis la région de plus petit rang.
fn directions() -> Vec<[i32; 3]> {
    let mut out = Vec::with_capacity(13);
    for dx in -1..=1 {
        for dy in -1..=1 {
            for dz in -1..=1 {
                let d = [dx, dy, dz];
                if d > [0, 0, 0] {
                    out.push(d);
                }
            }
        }
    }
    out
}

fn neighbor(info: &SeamInfo, direction: [i32; 3]) -> Option<[u32; 3]> {
    let mut tile = [0u32; 3];
    for axis in 0..3 {
        if direction[axis] != 0 && !info.tiled[axis] {
            return None;
        }
        let shifted = i64::from(info.tile[axis]) + i64::from(direction[axis]);
        if shifted < 0 {
            return None;
        }
        tile[axis] = u32::try_from(shifted).ok()?;
    }
    Some(tile)
}

type RegionNode = (u16, u16);

fn find(parent: &mut BTreeMap<RegionNode, RegionNode>, key: RegionNode) -> RegionNode {
    let mut root = key;
    while let Some(next) = parent.get(&root) {
        if *next == root {
            break;
        }
        root = *next;
    }
    // Compression du chemin : chaque nœud rencontré pointe sur la racine.
    let mut current = key;
    while current != root {
        let next = parent[&current];
        parent.insert(current, root);
        current = next;
    }
    root
}

/// La table de coutures des régions `infos`, dans l'ordre de leur rang.
///
/// Chaque nœud qui en recouvre un autre y figure une fois, sous son propriétaire : la région de plus petit rang, puis son
/// nœud de plus petit rang. Un nœud d'arête ou de coin, partagé par quatre ou huit tuiles, n'a qu'un propriétaire. La table est
/// triée par `(region, node)`.
pub(crate) fn build_seams(infos: &[SeamInfo]) -> Vec<SeamNodeDesc> {
    let index: BTreeMap<(usize, [u32; 3]), usize> = infos
        .iter()
        .enumerate()
        .map(|(rank, info)| ((info.group, info.tile), rank))
        .collect();
    let mut parent: BTreeMap<RegionNode, RegionNode> = BTreeMap::new();
    for (rank, info) in infos.iter().enumerate() {
        for direction in directions() {
            let Some(tile) = neighbor(info, direction) else {
                continue;
            };
            let Some(&other) = index.get(&(info.group, tile)) else {
                continue;
            };
            let other_info = &infos[other];
            // Les axes sans décalage portent les mêmes nœuds des deux côtés : même résolution, ou pas de couture.
            if (0..3).any(|axis| direction[axis] == 0 && info.res[axis] != other_info.res[axis]) {
                continue;
            }
            // Les nœuds de la face partagée, dans le lattice de la région courante : tout l'axe sans décalage, la dernière
            // couche d'un décalage positif, la première d'un décalage négatif.
            let span = |axis: usize| -> (u8, u8) {
                match direction[axis] {
                    0 => (0, info.res[axis] - 1),
                    1 => (info.res[axis] - 1, info.res[axis] - 1),
                    _ => (0, 0),
                }
            };
            let (x0, x1) = span(0);
            let (y0, y1) = span(1);
            let (z0, z1) = span(2);
            for x in x0..=x1 {
                for y in y0..=y1 {
                    for z in z0..=z1 {
                        let mine = [x, y, z];
                        // Le même nœud, dans le lattice du voisin : sa première couche (ou la dernière, à l'opposé).
                        let mut theirs = mine;
                        for axis in 0..3 {
                            match direction[axis] {
                                1 => theirs[axis] = 0,
                                -1 => theirs[axis] = other_info.res[axis] - 1,
                                _ => {}
                            }
                        }
                        let a = (rank as u16, node_index(info.res, mine));
                        let b = (other as u16, node_index(other_info.res, theirs));
                        parent.entry(a).or_insert(a);
                        parent.entry(b).or_insert(b);
                        let ra = find(&mut parent, a);
                        let rb = find(&mut parent, b);
                        if ra != rb {
                            let (low, high) = if ra < rb { (ra, rb) } else { (rb, ra) };
                            parent.insert(high, low);
                        }
                    }
                }
            }
        }
    }
    let keys: Vec<RegionNode> = parent.keys().copied().collect();
    let mut seams = Vec::new();
    for key in keys {
        let owner = find(&mut parent, key);
        if owner != key {
            seams.push(SeamNodeDesc {
                region: key.0,
                node: key.1,
                owner_region: owner.0,
                owner_node: owner.1,
            });
        }
    }
    seams
}

fn node_index(res: [u8; 3], node: [u8; 3]) -> u16 {
    let [rx, ry, _] = res.map(u16::from);
    u16::from(node[0]) + rx * (u16::from(node[1]) + ry * u16::from(node[2]))
}

/// Les faces de chaque région qu'une région voisine partage (une couture, donc ni un bord, ni un ancrage possible) : un bit
/// par face, `-x +x -y +y -z +z`.
pub(crate) fn seam_faces(infos: &[SeamInfo]) -> Vec<u8> {
    let index: BTreeMap<(usize, [u32; 3]), usize> = infos
        .iter()
        .enumerate()
        .map(|(rank, info)| ((info.group, info.tile), rank))
        .collect();
    infos
        .iter()
        .map(|info| {
            let mut mask = 0u8;
            for axis in 0..3 {
                if !info.tiled[axis] {
                    continue;
                }
                for (side, delta) in [(0u8, -1i32), (1u8, 1i32)] {
                    let neighbor_tile = {
                        let shifted = i64::from(info.tile[axis]) + i64::from(delta);
                        let mut tile = info.tile;
                        match u32::try_from(shifted) {
                            Ok(value) => tile[axis] = value,
                            Err(_) => continue,
                        }
                        tile
                    };
                    if index.contains_key(&(info.group, neighbor_tile)) {
                        mask |= 1 << (axis as u8 * 2 + side);
                    }
                }
            }
            mask
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn info(tile: [u32; 3], res: [u8; 3]) -> SeamInfo {
        SeamInfo {
            group: 0,
            tile,
            res,
            tiled: [true, true, false],
        }
    }

    #[test]
    fn deux_tuiles_voisines_partagent_leur_face() {
        let seams = build_seams(&[info([0, 0, 0], [3, 2, 2]), info([1, 0, 0], [3, 2, 2])]);
        // La face x : 2 × 2 nœuds, tous non propriétaires dans la seconde région.
        assert_eq!(seams.len(), 4);
        assert!(seams
            .iter()
            .all(|seam| seam.region == 1 && seam.owner_region == 0));
        // Le nœud (0,0,0) de la tuile 1 est le nœud (2,0,0) de la tuile 0 : rang 2.
        assert_eq!(
            seams[0],
            SeamNodeDesc {
                region: 1,
                node: 0,
                owner_region: 0,
                owner_node: 2
            }
        );
    }

    #[test]
    fn un_coin_partage_par_quatre_tuiles_n_a_qu_un_proprietaire() {
        let res = [2, 2, 2];
        let infos = [
            info([0, 0, 0], res),
            info([1, 0, 0], res),
            info([0, 1, 0], res),
            info([1, 1, 0], res),
        ];
        let seams = build_seams(&infos);
        // Aucune chaîne : un propriétaire n'est jamais lui-même un nœud de couture.
        for seam in &seams {
            assert!(!seams
                .iter()
                .any(|other| (other.region, other.node) == (seam.owner_region, seam.owner_node)));
        }
        // Le nœud commun aux quatre (en z = 0 et z = 1) : trois non-propriétaires chacun.
        let corner: Vec<_> = seams
            .iter()
            .filter(|seam| (seam.owner_region, seam.owner_node) == (0, 3))
            .collect();
        assert_eq!(corner.len(), 3, "{seams:?}");
    }

    #[test]
    fn deux_tuiles_en_diagonale_se_rejoignent_par_leur_arete() {
        // La tuile intermédiaire est absente : les deux tuiles ne se touchent que par une arête.
        let res = [2, 2, 2];
        let seams = build_seams(&[info([0, 0, 0], res), info([1, 1, 0], res)]);
        assert_eq!(seams.len(), 2, "{seams:?}");
    }

    #[test]
    fn des_tuiles_non_voisines_n_ont_pas_de_couture() {
        let res = [2, 2, 2];
        assert!(build_seams(&[info([0, 0, 0], res), info([2, 0, 0], res)]).is_empty());
    }

    #[test]
    fn les_faces_de_couture_sont_celles_qui_ont_un_voisin() {
        let res = [2, 2, 2];
        let mask = seam_faces(&[info([0, 0, 0], res), info([1, 0, 0], res)]);
        assert_eq!(mask, vec![0b10, 0b01]);
    }
}
