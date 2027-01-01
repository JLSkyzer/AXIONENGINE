//! Commande `inspect` : ce qu'un conteneur A3D contient.
//!
//! La lecture est celle du jeu : [`ax_asset::a3d::A3dFile`] valide l'en-tête et
//! la table des sections sans rien croire sur parole, puis ce module met en
//! forme ce qu'il trouve. La table des nodes est décodée pour montrer les noms
//! (ADR-110) ; `DEFM` et `STRC`, que le compilateur 17 écrit (C-28, ADR-234), sont
//! décrites par leurs régions et leur réseau, `MORF` (ADR-247) par ses cibles : `inspect` liste ce qui est présent.

use crate::CliError;
use ax_asset::a3d::{
    decode_deform, decode_morphs, decode_nodes, decode_structure, A3dFile, A3dLimits, SectionTag,
};
use ax_model::config::{find, ConfigScope, ConfigValue};

/// Combien de noms de nodes `inspect` détaille avant de s'en tenir au compte.
const NODE_NAMES_SHOWN: usize = 16;

/// Plafond de taille d'un conteneur, lu dans le registre
/// (`assets.max_compiled_bytes`).
///
/// Source unique de la valeur (R-901) : la coder en dur en créerait une
/// seconde.
#[must_use]
pub fn max_compiled_bytes() -> u64 {
    match find(ConfigScope::Common, "assets.max_compiled_bytes").map(|option| option.default) {
        Some(ConfigValue::Int(value)) if value >= 0 => value as u64,
        _ => unreachable!("assets.max_compiled_bytes doit être un entier positif du registre"),
    }
}

/// Décrit un conteneur A3D, une ligne par fait.
///
/// # Errors
///
/// [`CliError::Container`] si l'en-tête ou la table des sections sont invalides,
/// ou si une section relue est corrompue.
pub fn inspect(bytes: &[u8], limits: A3dLimits) -> Result<Vec<String>, CliError> {
    let file = A3dFile::open(bytes, limits).map_err(CliError::Container)?;
    let header = file.header();

    let mut lines = vec![
        format!("A3D v{}.{}", header.version_major, header.version_minor),
        format!("  asset_id     : {:#018x}", header.asset_id),
        format!("  source_hash  : {:#018x}", header.source_hash),
        format!("  compilateur  : {}", header.compiler_version),
        format!("  taille       : {} octet(s)", header.total_size),
        format!("  sections     : {}", header.section_count),
    ];

    for entry in file.entries() {
        let compression = if entry.is_compressed() {
            format!(
                "zstd {} → {} octet(s)",
                entry.size_compressed, entry.size_uncompressed
            )
        } else {
            format!("{} octet(s)", entry.size_uncompressed)
        };
        lines.push(format!("  [{}] {compression}", entry.tag));

        if entry.tag == SectionTag::NODE {
            describe_nodes(&file, &mut lines)?;
        } else if entry.tag == SectionTag::DEFM {
            describe_deform(&file, &mut lines)?;
        } else if entry.tag == SectionTag::STRC {
            describe_structure(&file, &mut lines)?;
        } else if entry.tag == SectionTag::MORF {
            describe_morphs(&file, &mut lines)?;
        }
    }
    Ok(lines)
}

/// Détaille la table des nodes : combien, et leurs premiers noms.
fn describe_nodes(file: &A3dFile<'_>, lines: &mut Vec<String>) -> Result<(), CliError> {
    let Some(section) = file
        .section(SectionTag::NODE)
        .map_err(CliError::Container)?
    else {
        return Ok(());
    };
    let table = decode_nodes(&section).map_err(CliError::Container)?;
    lines.push(format!("        {} node(s)", table.nodes.len()));
    for name in table.names.iter().take(NODE_NAMES_SHOWN) {
        // Un node sans nom se voit tout de même : « (sans nom) » distingue un
        // node anonyme d'une ligne oubliée.
        let shown = if name.is_empty() { "(sans nom)" } else { name };
        lines.push(format!("        - {shown}"));
    }
    if table.names.len() > NODE_NAMES_SHOWN {
        lines.push(format!(
            "        … et {} de plus",
            table.names.len() - NODE_NAMES_SHOWN
        ));
    }
    Ok(())
}

/// Détaille `DEFM` : chaque région, avec les valeurs que le lecteur en dérive (R-1316) — épaisseur, déplacement maximal,
/// plafond de R-1211 — et ce que la table de coutures et les liaisons d'enveloppe contiennent.
fn describe_deform(file: &A3dFile<'_>, lines: &mut Vec<String>) -> Result<(), CliError> {
    let Some(section) = file
        .section(SectionTag::DEFM)
        .map_err(CliError::Container)?
    else {
        return Ok(());
    };
    let deform = decode_deform(&section).map_err(CliError::Container)?;
    lines.push(format!(
        "        {} région(s), {} liaison(s) d'enveloppe, {} nœud(s) de couture",
        deform.regions.len(),
        deform.bindings.len(),
        deform.seams.len()
    ));
    for (rank, (region, name)) in deform
        .regions
        .iter()
        .zip(&deform.names)
        .enumerate()
        .take(NODE_NAMES_SHOWN)
    {
        // Le plafond d'une tuile est celui de sa pièce entière (R-1211).
        let piece = ax_model::dm::integrity::DeformRegionDesc::piece_half(&deform.regions, rank);
        // Un nœud ancré ne bouge jamais (T-818) : une région qui n'en a pas d'autre ne se déformera pas.
        let first = region.anchor_mask_offset as usize;
        let bytes = region.node_count.div_ceil(8) as usize;
        let anchored: u32 = deform
            .anchor_masks
            .get(first..first + bytes)
            .map_or(0, |mask| mask.iter().map(|byte| byte.count_ones()).sum());
        lines.push(format!(
            "        - {name} : lattice {}×{}×{}, {anchored} nœud(s) ancré(s) sur {}, épaisseur {:.4} m, \
             max_disp {:.4} m (plafond {:.4} m){}",
            region.res[0],
            region.res[1],
            region.res[2],
            region.node_count,
            region.thickness,
            region.max_disp,
            region.max_disp_limit_in(piece),
            if region.has(ax_model::dm::integrity::region_flags::TILED) {
                ", pavée"
            } else {
                ""
            }
        ));
    }
    if deform.regions.len() > NODE_NAMES_SHOWN {
        lines.push(format!(
            "        … et {} de plus",
            deform.regions.len() - NODE_NAMES_SHOWN
        ));
    }
    Ok(())
}

/// Détaille `MORF` : chaque cible de forme, sous le nom qu'une definition lui donne, et les sommets qu'elle bouge.
fn describe_morphs(file: &A3dFile<'_>, lines: &mut Vec<String>) -> Result<(), CliError> {
    let Some(section) = file
        .section(SectionTag::MORF)
        .map_err(CliError::Container)?
    else {
        return Ok(());
    };
    // Aucun sommet n'est jugé ici : `validate` confronte les cibles à la géométrie.
    let targets = decode_morphs(&section, usize::MAX).map_err(CliError::Container)?;
    lines.push(format!("        {} cible(s) de forme", targets.len()));
    for target in targets.iter().take(NODE_NAMES_SHOWN) {
        lines.push(format!(
            "        - {} : {} sommet(s) bougé(s)",
            target.name,
            target.entries.len()
        ));
    }
    if targets.len() > NODE_NAMES_SHOWN {
        lines.push(format!(
            "        … et {} de plus",
            targets.len() - NODE_NAMES_SHOWN
        ));
    }
    Ok(())
}

/// Détaille `STRC` : les parts, et chaque liaison avec sa capacité.
fn describe_structure(file: &A3dFile<'_>, lines: &mut Vec<String>) -> Result<(), CliError> {
    let Some(section) = file
        .section(SectionTag::STRC)
        .map_err(CliError::Container)?
    else {
        return Ok(());
    };
    let structure = decode_structure(&section).map_err(CliError::Container)?;
    lines.push(format!(
        "        {} part(s), {} liaison(s)",
        structure.parts.len(),
        structure.links.len()
    ));
    for link in structure.links.iter().take(NODE_NAMES_SHOWN) {
        lines.push(format!(
            "        - part {} — part {} : capacity {:.1} J, tensile {:.1} N, shear {:.1} N, torque {:.1} N·m",
            link.part_a, link.part_b, link.capacity, link.tensile, link.shear, link.torque
        ));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::compile_cmd::{compile_source, options};
    use ax_asset::a3d::{encode_morphs, A3dWriter};
    use ax_asset::import::SourceFormat;
    use ax_asset::morph::{MorphDelta, MorphPool, REST_ROW};

    const TRIANGLE_OBJ: &str = "\
o triangle
v 0.0 0.0 0.0
v 1.0 0.0 0.0
v 0.0 1.0 0.0
vn 0.0 0.0 1.0
f 1//1 2//1 3//1
";

    fn conteneur() -> Vec<u8> {
        let opts = options("triangle.obj", TRIANGLE_OBJ.as_bytes(), false);
        compile_source(TRIANGLE_OBJ.as_bytes(), SourceFormat::Obj, |_| None, &opts)
            .unwrap()
            .bytes
    }

    #[test]
    fn t580_le_plafond_de_conteneur_vient_du_registre() {
        assert_eq!(max_compiled_bytes(), 268_435_456);
    }

    #[test]
    fn t580_inspect_decrit_en_tete_sections_et_nodes() {
        let bytes = conteneur();
        let lignes = inspect(&bytes, A3dLimits::new(max_compiled_bytes())).unwrap();
        let texte = lignes.join("\n");

        assert!(texte.starts_with("A3D v1.3"), "{texte}");
        assert!(texte.contains("[NODE]"), "{texte}");
        assert!(texte.contains("[GEOM]"), "{texte}");
        // Le nom du node de l'OBJ, décodé depuis la table (ADR-110).
        assert!(texte.contains("- triangle"), "{texte}");
        assert!(texte.contains("1 node(s)"), "{texte}");
    }

    /// T-1701 : les cibles de forme se lisent dans la sortie, sous le nom qu'une definition leur donne.
    #[test]
    fn t1701_inspect_nomme_les_cibles_de_forme() {
        let mut pool = MorphPool::new(vec!["capot_creve".to_owned()]);
        let moved = pool.intern(&[MorphDelta {
            position: [0.0, -0.1, 0.0],
            normal: [0.0; 3],
        }]);
        let section = encode_morphs(&pool, &[REST_ROW, moved, moved])
            .expect("écriture")
            .expect("une section");
        let mut writer = A3dWriter::new(1, 2, 3);
        writer.section(SectionTag::MORF, &section).expect("MORF");
        let lignes = inspect(
            &writer.finish().expect("conteneur"),
            A3dLimits::new(1 << 20),
        )
        .expect("décrit")
        .join("\n");
        assert!(lignes.contains("1 cible(s) de forme"), "{lignes}");
        assert!(
            lignes.contains("capot_creve : 2 sommet(s) bougé(s)"),
            "{lignes}"
        );
    }

    #[test]
    fn t580_un_fichier_qui_n_est_pas_un_a3d_est_refuse() {
        let refus = inspect(b"ce n'est pas un A3D", A3dLimits::new(1 << 20)).unwrap_err();
        assert!(matches!(refus, CliError::Container(_)));
        assert_eq!(refus.exit_code(), 1);
    }
}
