//! Les parts d'un asset : déclarées par `axion.part`, ou déduites de la hiérarchie (ADR-234 D1).

use crate::import::{DeformNotes, ImportedAsset};
use ax_model::dm::limits::{MAX_NAME_BYTES, MAX_PARTS};
use ax_model::dm::scene::{node_flags, NodeDesc, NO_PARENT};

/// Une part.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Part {
    /// Nom, unique dans l'asset.
    pub name: String,
    /// Node racine : le premier, dans l'ordre des nodes, de ceux qui la composent.
    pub root_node: usize,
    /// Part parente : celle du plus proche ancêtre de la racine qui en a une.
    pub parent: Option<usize>,
    /// Nodes qui la composent, dans l'ordre des nodes.
    pub nodes: Vec<usize>,
}

/// Les parts d'un asset, dans l'ordre de leur node racine.
#[derive(Debug, Clone, Default, PartialEq)]
pub(crate) struct Parts {
    /// Les parts.
    pub list: Vec<Part>,
    /// La part de chaque node, dans l'ordre des nodes.
    pub node_part: Vec<Option<usize>>,
}

fn notes(asset: &ImportedAsset, node: usize) -> Option<&DeformNotes> {
    asset.deform_notes.get(node)
}

/// Un node qui se rend et porte de la géométrie.
pub(crate) fn has_geometry(asset: &ImportedAsset, node: usize) -> bool {
    let desc = &asset.nodes[node];
    desc.has(node_flags::VISIBLE) && !desc.meshes().is_empty()
}

fn node_name(asset: &ImportedAsset, node: usize) -> String {
    let name = asset.node_names.get(node).map_or("", String::as_str);
    if name.is_empty() {
        format!("node_{node}")
    } else {
        name.to_owned()
    }
}

/// Un nom borné à ce que les noms de l'asset admettent, sans couper un caractère.
pub(crate) fn bounded(name: &str) -> String {
    let mut end = name.len().min(MAX_NAME_BYTES);
    while !name.is_char_boundary(end) {
        end -= 1;
    }
    name[..end].to_owned()
}

/// Rend `base`, ou `base.k` si une part l'a déjà pris.
pub(crate) fn unique(base: &str, taken: &[String]) -> String {
    let base = bounded(base);
    if !taken.contains(&base) {
        return base;
    }
    for k in 1u32.. {
        let suffix = format!(".{k}");
        let mut stem = base.clone();
        while stem.len() + suffix.len() > MAX_NAME_BYTES {
            stem.pop();
        }
        let candidate = format!("{stem}{suffix}");
        if !taken.contains(&candidate) {
            return candidate;
        }
    }
    unreachable!("une suite infinie de suffixes ne s'épuise pas")
}

/// Résout les parts d'un asset.
///
/// Une part **déclarée** se nomme par `axion.part` (ou `part_root`, sous le nom du node) : le node qui la porte en est la
/// racine, et ses descendants la portent aussi tant qu'aucune autre ne s'y déclare. Sans aucune annotation (R-591), chaque
/// node qui porte de la géométrie, le plus haut de sa branche, est une part.
///
/// Au-delà de `MAX_PARTS` parts (R-190), une part par racine de la scène, et l'avertissement le dit.
pub(crate) fn resolve(asset: &ImportedAsset, warnings: &mut Vec<String>) -> Parts {
    let nodes = &asset.nodes;
    let declared_name = |node: usize| -> Option<String> {
        let note = notes(asset, node)?;
        match (&note.part, note.part_root) {
            (Some(name), _) => Some(name.clone()),
            (None, true) => Some(node_name(asset, node)),
            (None, false) => None,
        }
    };

    // Le nom de part effectif de chaque node : le sien, ou celui de son parent.
    let mut effective: Vec<Option<String>> = Vec::with_capacity(nodes.len());
    for (index, node) in nodes.iter().enumerate() {
        let inherited = if node.parent == NO_PARENT {
            None
        } else {
            effective.get(node.parent as usize).cloned().flatten()
        };
        effective.push(declared_name(index).or(inherited));
    }

    let mut list: Vec<Part> = Vec::new();
    let mut node_part: Vec<Option<usize>> = vec![None; nodes.len()];
    for (index, name) in effective.iter().enumerate() {
        let Some(name) = name else { continue };
        let rank = match list.iter().position(|part| &part.name == name) {
            Some(rank) => rank,
            None => {
                list.push(Part {
                    name: bounded(name),
                    root_node: index,
                    parent: None,
                    nodes: Vec::new(),
                });
                list.len() - 1
            }
        };
        list[rank].nodes.push(index);
        node_part[index] = Some(rank);
    }

    // Les nodes qu'aucune annotation ne couvre : chacun qui porte de la géométrie, sous aucun autre qui en porte, fonde
    // une part implicite avec ses descendants non couverts.
    let mut implicit_root: Vec<Option<usize>> = vec![None; nodes.len()];
    for index in 0..nodes.len() {
        if node_part[index].is_some() {
            continue;
        }
        let parent = nodes[index].parent;
        let from_parent = if parent == NO_PARENT {
            None
        } else {
            implicit_root[parent as usize]
        };
        implicit_root[index] = from_parent.or_else(|| has_geometry(asset, index).then_some(index));
    }
    let mut implicit: Vec<(usize, Vec<usize>)> = Vec::new();
    for (index, root) in implicit_root.iter().enumerate() {
        let Some(root) = root else { continue };
        if node_part[index].is_some() {
            continue;
        }
        match implicit.iter_mut().find(|(first, _)| first == root) {
            Some((_, members)) => members.push(index),
            None => implicit.push((*root, vec![index])),
        }
    }
    let mut taken: Vec<String> = list.iter().map(|part| part.name.clone()).collect();
    for (root, members) in implicit {
        let name = unique(&node_name(asset, root), &taken);
        taken.push(name.clone());
        list.push(Part {
            name,
            root_node: root,
            parent: None,
            nodes: members,
        });
    }

    if list.len() > MAX_PARTS {
        warnings.push(format!(
            "{} parts pour au plus {MAX_PARTS} (R-190) : une part par racine de la scène",
            list.len()
        ));
        return by_scene_root(asset);
    }
    finish(asset, list)
}

/// Une part par racine de la scène : le repli quand la hiérarchie en compterait plus que R-190 n'en admet.
fn by_scene_root(asset: &ImportedAsset) -> Parts {
    let nodes = &asset.nodes;
    let mut root_of: Vec<usize> = Vec::with_capacity(nodes.len());
    for (index, node) in nodes.iter().enumerate() {
        root_of.push(if node.parent == NO_PARENT {
            index
        } else {
            root_of[node.parent as usize]
        });
    }
    let mut root_has_geometry = vec![false; nodes.len()];
    for (index, root) in root_of.iter().enumerate() {
        if has_geometry(asset, index) {
            root_has_geometry[*root] = true;
        }
    }
    let mut list: Vec<Part> = Vec::new();
    let mut taken: Vec<String> = Vec::new();
    for (index, root) in root_of.iter().enumerate() {
        if !root_has_geometry[*root] {
            continue;
        }
        match list.iter_mut().find(|part| part.root_node == *root) {
            Some(part) => part.nodes.push(index),
            None => {
                let name = unique(&node_name(asset, *root), &taken);
                taken.push(name.clone());
                list.push(Part {
                    name,
                    root_node: *root,
                    parent: None,
                    nodes: vec![index],
                });
            }
        }
    }
    list.truncate(MAX_PARTS);
    finish(asset, list)
}

/// Ordonne les parts par node racine, résout leur parent et la part de chaque node.
fn finish(asset: &ImportedAsset, mut list: Vec<Part>) -> Parts {
    list.sort_by_key(|part| part.root_node);
    let mut node_part: Vec<Option<usize>> = vec![None; asset.nodes.len()];
    for (rank, part) in list.iter().enumerate() {
        for node in &part.nodes {
            node_part[*node] = Some(rank);
        }
    }
    for (rank, part) in list.iter_mut().enumerate() {
        let mut ancestor = asset.nodes[part.root_node].parent;
        while ancestor != NO_PARENT {
            if let Some(parent) = node_part[ancestor as usize] {
                if parent != rank {
                    part.parent = Some(parent);
                    break;
                }
            }
            ancestor = asset.nodes[ancestor as usize].parent;
        }
    }
    Parts { list, node_part }
}

/// Le plus proche node, de `node` à la racine, qui satisfait `predicate`.
pub(crate) fn nearest_ancestor_or_self(
    nodes: &[NodeDesc],
    node: usize,
    mut predicate: impl FnMut(usize) -> bool,
) -> Option<usize> {
    let mut current = node;
    loop {
        if predicate(current) {
            return Some(current);
        }
        let parent = nodes[current].parent;
        if parent == NO_PARENT {
            return None;
        }
        current = parent as usize;
    }
}
