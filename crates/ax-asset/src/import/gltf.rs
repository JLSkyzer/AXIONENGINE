//! Import glTF 2.0 et GLB (C-21) — le format recommandé.
//!
//! Le parsing est **strict** : aucune extension inconnue n'est interprétée,
//! aucun URI externe n'est suivi, aucun chemin ne remonte. La convention
//! d'orientation de glTF — Y vers le haut, main droite — est celle d'AXION
//! (R-461), et une unité glTF vaut un bloc : rien n'est converti, et c'est
//! délibéré. Une conversion silencieuse est ce qui fait qu'un modèle arrive à
//! l'envers sans que personne ne sache où.

use super::gltf_anim;
use super::gltf_extras::{NodeAnnotations, NodeRole};
use super::gltf_material::{self, GltfMaterials};
use super::gltf_refs;
use super::gltf_scenes;
use super::material::UvMapping;
use super::{check_relative_path, ImportError, ImportLimits, ImportedAsset, SourceFormat};
use crate::collider::{ColliderMode, ColliderRequest};
use crate::morph::{MorphDelta, MorphPool, REST_ROW};
use ax_model::dm::geometry::{
    encode_normal, encode_tangent, mesh_flags, MeshDesc, Transform, UvRange, Vertex, NO_REGION_U8,
};
use ax_model::dm::limits;
use ax_model::dm::material::{material_flags, NO_TEXTURE};
use ax_model::dm::scene::{
    name_hash, node_flags, NodeDesc, ALL_LODS, NONE_U16, NONE_U32, NO_PARENT,
};

/// Extensions glTF supportées (R-530).
///
/// La liste est **fermée**. Une extension citée dans `extensionsRequired` et
/// absente d'ici fait refuser l'asset : l'accepter reviendrait à rendre un
/// modèle dont l'auteur a dit qu'il ne s'affiche pas correctement sans elle.
pub const SUPPORTED_EXTENSIONS: [&str; 8] = [
    "KHR_materials_emissive_strength",
    "KHR_texture_transform",
    "KHR_materials_unlit",
    "KHR_materials_clearcoat",
    "KHR_materials_sheen",
    "KHR_materials_anisotropy",
    "KHR_materials_ior",
    "KHR_materials_specular",
];

/// Ce que l'import glTF rapporte en plus de l'asset.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct GltfReport {
    /// Extensions citées dans `extensionsUsed` et non supportées.
    ///
    /// R-530 les fait ignorer **avec avertissement** : l'auteur a dit qu'elles
    /// étaient facultatives, le modèle s'affiche sans.
    pub ignored_extensions: Vec<String>,
    /// Annotations mal formées, rôles inconnus (R-912).
    pub warnings: Vec<String>,
    /// Images désignées, jamais décodées (R-532).
    pub images: Vec<ImageRef>,
    /// Le texte des `extras` racine du document, s'il en porte : le bloc `axion`
    /// des options s'y lit (PARTIE 6.4, ADR-135).
    pub root_extras: Option<String>,
}

/// Une image que l'asset désigne.
///
/// R-532 : extraite, **jamais décodée ici**. Le `ResourceManager` de Minecraft
/// s'en charge, et n'accepte que du PNG.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ImageRef {
    /// Chemin relatif, pour une image externe.
    pub uri: Option<String>,
    /// Type MIME déclaré, pour une image embarquée.
    pub mime_type: Option<String>,
}

/// Importe une source glTF ou GLB.
///
/// `resolve` fournit le contenu d'une ressource externe — tampon ou image —
/// désignée par un URI. Le chemin lui parvient **déjà validé** (R-531). Rendre
/// `None` déclare la ressource absente.
///
/// # Errors
///
/// [`ImportError::SourceTooLarge`] au-delà du plafond (R-533),
/// [`ImportError::ExternalPath`] sur un URI absolu ou remontant (R-531),
/// [`ImportError::UnsupportedExtension`] sur une extension requise et non
/// supportée (R-530), [`ImportError::Malformed`] si le contenu est illisible.
/// Une image qui n'est pas du PNG (R-532) ou dépasse 4096 pixels de côté
/// (R-570) n'est pas une erreur : elle est refusée seule, dans
/// [`ImportedAsset::texture_refusals`], et ses slots restent vides.
pub fn import_gltf(
    bytes: &[u8],
    limits: &ImportLimits,
    mut resolve: impl FnMut(&str) -> Option<Vec<u8>>,
) -> Result<(ImportedAsset, GltfReport), ImportError> {
    let format = if bytes.starts_with(b"glTF") {
        SourceFormat::Glb
    } else {
        SourceFormat::Gltf
    };
    limits.check_size(format, bytes.len() as u64)?;

    // Le filet couvre l'analyse **et** la lecture des primitives : les deux
    // paniquent, et à des endroits différents — la validation de `gltf-json`
    // indexe `root.accessors[...]` sans borne, `gltf::read_indices` atteint un
    // `unreachable!()`. Les envelopper séparément laisserait à chaque ajout le
    // soin de se souvenir du filet.
    //
    // Notre propre code se retrouve dedans, et c'est assumé : une panique de
    // notre fait deviendrait `ParserPanicked` au lieu de remonter, mais les
    // cibles de fuzzing échouent sur cette variante — elle est donc constatée,
    // pas absorbée.
    super::catch_parser_panic(format, || import_gltf_inner(bytes, format, &mut resolve))
}

fn import_gltf_inner(
    bytes: &[u8],
    format: SourceFormat,
    resolve: &mut impl FnMut(&str) -> Option<Vec<u8>>,
) -> Result<(ImportedAsset, GltfReport), ImportError> {
    // La politique d'extensions est celle de R-530, pas celle de la
    // bibliothèque : elle s'applique donc **avant** l'analyse. La déléguer
    // ferait dépendre ce qu'AXION accepte de ce que la bibliothèque implémente,
    // et un asset refusé le serait alors pour la mauvaise raison.
    let mut report = GltfReport::default();
    let json = json_text(bytes, format)?;
    check_extensions(json, &mut report)?;

    // `from_slice_without_validation` et non `from_slice` : le validateur de
    // `gltf-json` indexe `root.accessors[…]` sans verifier la borne, donc il
    // panique sur le document meme qu'il est cense juger. Trouve par fuzzing
    // (R-903).
    //
    // S'en passer ne suffit pas : les accesseurs du crate deréférencent par
    // `.nth(index).unwrap()`, ce qui deplacerait simplement la panique. C'est
    // pourquoi les references sont verifiees ici, **avant** d'en deréférencer
    // une seule.
    let document = read_document(bytes, json, format)?;
    gltf_refs::check_references(document.document.as_json(), format)?;
    report.root_extras = document
        .document
        .as_json()
        .extras
        .as_ref()
        .map(|raw| raw.get().to_owned());

    let buffers = load_buffers(&document, format, resolve)?;
    collect_images(&document, &mut report)?;

    let mut asset = ImportedAsset::default();
    let mut annotations = Vec::new();

    let placement = import_hierarchy(&document, &mut asset, &mut annotations, &mut report);
    // Ce que les nodes déclarent de la déformation (C-28) ; rien si aucun n'annote.
    if annotations
        .iter()
        .any(|annotation| !annotation.deform.is_empty())
    {
        asset.deform_notes = annotations
            .iter()
            .map(|annotation| annotation.deform.clone())
            .collect();
    }
    let mesh_groups = weight_groups(&document, &placement, &annotations);
    asset.morphs = MorphPool::new(morph_names(&document, &mut report));
    // Les matériaux avant les meshes : chaque primitive y lit la projection de
    // ses coordonnées de texture et les drapeaux qu'elle recopie, et y trouve
    // le matériau par défaut si elle n'en désigne aucun (ADR-122 §3).
    let materials = gltf_material::import_materials(&document, &buffers, format, &mut asset)?;
    import_meshes(
        &document,
        &buffers,
        &materials,
        &mesh_groups,
        &mut asset,
        format,
    )?;
    check_skins(&document, format)?;

    // Les nodes ont été créés avant que les meshes n'existent : leur index de
    // mesh est posé maintenant, une fois que chacun connaît sa place.
    bind_meshes(&document, &placement, &mut asset, format)?;
    // Une fois les meshes liés : les indices d'os de leurs sommets suivent le skin de leur node.
    gltf_anim::import_skins(
        &document,
        &buffers,
        &placement,
        &mut asset,
        &mut report,
        format,
    )?;
    gltf_anim::import_animations(
        &document,
        &buffers,
        &placement,
        &mut asset,
        &mut report,
        format,
    )?;

    // Les requêtes de collider se lisent une fois les nodes connus ; C-32 les
    // consomme après l'optimisation, quand les boîtes de mesh existent.
    build_collider_requests(&annotations, &mut asset, &mut report);

    Ok((asset, report))
}

/// Construit les requêtes de collider depuis les extras des nodes (R-620).
///
/// Un node `role=collider` réclame une forme via l'extra `shape` ; à défaut, le
/// défaut du CDC est `auto_convex`. Une forme non prise en charge — dont
/// `auto_convex` tant que la décomposition convexe de C-23 n'existe pas — est
/// avertie et le node ignoré (R-912), jamais remplacée par une autre forme que
/// l'auteur n'a pas décrite.
///
/// `annotations` est parallèle à `asset.nodes` : le rang y est l'index du node.
fn build_collider_requests(
    annotations: &[NodeAnnotations],
    asset: &mut ImportedAsset,
    report: &mut GltfReport,
) {
    for (index, annotation) in annotations.iter().enumerate() {
        if annotation.role != NodeRole::Collider {
            continue;
        }
        let shape = annotation
            .collider_shape
            .as_deref()
            .unwrap_or("auto_convex");
        match ColliderMode::parse(shape) {
            Some(mode) => asset.collider_requests.push(ColliderRequest {
                node: index as u32,
                mode,
                density: annotation.collider_density,
                no_refit: annotation.collider_no_refit,
            }),
            None => {
                let name = asset.node_names.get(index).map_or("", String::as_str);
                report.warnings.push(format!(
                    "node collider « {name} » : forme « {shape} » pas encore prise en charge, ignoré"
                ));
            }
        }
    }
}

/// Lit le document, scènes sans `nodes` comprises (`gltf_scenes`).
///
/// La lecture de la bibliothèque passe d'abord, telle quelle : un document
/// qu'elle accepte est lu comme avant, au bit près (R-562). Seul un document
/// qu'elle refuse est relu, ses scènes sans `nodes` complétées ; s'il l'est
/// encore, c'est pour une autre faute, que dit la seconde lecture — la première
/// pouvait ne parler que de ces scènes. Les positions de cette faute sont celles
/// du texte complété : sur la ligne d'une scène complétée, une colonne qui suit
/// est décalée des caractères insérés.
fn read_document(
    bytes: &[u8],
    json: &str,
    format: SourceFormat,
) -> Result<gltf::Gltf, ImportError> {
    let malformed = |detail: String| ImportError::Malformed { format, detail };
    let refusal = match gltf::Gltf::from_slice_without_validation(bytes) {
        Ok(document) => return Ok(document),
        Err(refusal) => refusal,
    };
    let Some(filled) = gltf_scenes::fill_missing_nodes(json) else {
        return Err(malformed(refusal.to_string()));
    };
    // Le morceau binaire d'un GLB est repris tel quel ; le conteneur se relit
    // dans le même ordre que la première fois, avant son JSON.
    let blob = if format == SourceFormat::Glb {
        gltf::Glb::from_slice(bytes)
            .map_err(|error| malformed(error.to_string()))?
            .bin
            .map(std::borrow::Cow::into_owned)
    } else {
        None
    };
    let root = gltf::json::Root::from_str(&filled).map_err(|error| malformed(error.to_string()))?;
    Ok(gltf::Gltf {
        document: gltf::Document::from_json_without_validation(root),
        blob,
    })
}

/// Rend le texte JSON du document.
///
/// Pour un `.gltf`, c'est le fichier entier. Pour un GLB, c'est le premier
/// morceau : douze octets d'en-tête, puis `[longueur][type][données]`, le type
/// `JSON` valant `0x4E4F534A`.
fn json_text(bytes: &[u8], format: SourceFormat) -> Result<&str, ImportError> {
    let malformed = |detail: &str| ImportError::Malformed {
        format,
        detail: detail.to_owned(),
    };

    let slice = if format == SourceFormat::Glb {
        const GLB_HEADER: usize = 12;
        const CHUNK_HEADER: usize = 8;
        const JSON_CHUNK: u32 = 0x4E4F_534A;
        /// Seule version du conteneur GLB que définit glTF 2.0.
        const GLB_VERSION: u32 = 2;

        if bytes.len() < GLB_HEADER + CHUNK_HEADER {
            return Err(malformed("GLB tronqué"));
        }
        // L'en-tête : `glTF`, la version, puis la longueur **totale** du fichier. Le crate
        // `gltf` ne vérifie que le nombre magique et laisse version et longueur à l'appelant —
        // puis calcule `longueur - 12` sans garde, ce qui déborde sur une longueur annoncée
        // plus courte que son propre en-tête. Trouvé par fuzzing (R-903), le 2026-10-04.
        let version = u32::from_le_bytes(bytes[4..8].try_into().expect("quatre octets"));
        if version != GLB_VERSION {
            return Err(malformed(&format!(
                "version de conteneur GLB {version}, seule la {GLB_VERSION} existe"
            )));
        }
        let total =
            u32::from_le_bytes(bytes[8..GLB_HEADER].try_into().expect("quatre octets")) as usize;
        if total < GLB_HEADER + CHUNK_HEADER || total > bytes.len() {
            return Err(malformed(&format!(
                "longueur GLB annoncée de {total} octets, hors de [{}, {}]",
                GLB_HEADER + CHUNK_HEADER,
                bytes.len()
            )));
        }
        // Le reste du fichier, au-delà de la longueur annoncée, n'appartient pas au GLB.
        let bytes = &bytes[..total];
        let length = u32::from_le_bytes(
            bytes[GLB_HEADER..GLB_HEADER + 4]
                .try_into()
                .expect("quatre octets"),
        ) as usize;
        let kind = u32::from_le_bytes(
            bytes[GLB_HEADER + 4..GLB_HEADER + 8]
                .try_into()
                .expect("quatre octets"),
        );
        if kind != JSON_CHUNK {
            return Err(malformed("premier morceau GLB non JSON"));
        }
        let start = GLB_HEADER + CHUNK_HEADER;
        bytes
            .get(start..start + length)
            .ok_or_else(|| malformed("morceau JSON hors des bornes du GLB"))?
    } else {
        bytes
    };

    core::str::from_utf8(slice).map_err(|_| malformed("JSON non UTF-8"))
}

/// R-530 — les extensions requises doivent être supportées.
fn check_extensions(json: &str, report: &mut GltfReport) -> Result<(), ImportError> {
    for extension in string_array(json, "extensionsRequired") {
        if !SUPPORTED_EXTENSIONS.contains(&extension.as_str()) {
            return Err(ImportError::UnsupportedExtension(extension));
        }
    }
    for extension in string_array(json, "extensionsUsed") {
        if !SUPPORTED_EXTENSIONS.contains(&extension.as_str()) {
            // Citée dans `extensionsUsed` seulement : l'auteur a dit qu'elle
            // était facultative. Le modèle s'affiche sans, et l'avertissement
            // dit ce qui manque.
            report.ignored_extensions.push(extension);
        }
    }
    Ok(())
}

/// Lit un tableau de chaînes JSON, au premier niveau.
///
/// Un analyseur minimal, comme ailleurs dans ce crate : la table 32.2 écarte un
/// analyseur JSON du runtime, et ce qui est cherché ici tient en une forme.
fn string_array(json: &str, key: &str) -> Vec<String> {
    let needle = format!("\"{key}\"");
    let Some(at) = json.find(&needle) else {
        return Vec::new();
    };
    let after = &json[at + needle.len()..];
    let Some(open) = after.find('[') else {
        return Vec::new();
    };
    let Some(close) = after[open..].find(']') else {
        return Vec::new();
    };

    after[open + 1..open + close]
        .split(',')
        .filter_map(|item| {
            let trimmed = item.trim();
            let inner = trimmed.strip_prefix('"')?.strip_suffix('"')?;
            Some(inner.to_owned())
        })
        .collect()
}

/// Charge les tampons, en refusant tout ce qui sort du répertoire de l'asset.
fn load_buffers(
    document: &gltf::Gltf,
    format: SourceFormat,
    resolve: &mut impl FnMut(&str) -> Option<Vec<u8>>,
) -> Result<Vec<Vec<u8>>, ImportError> {
    let mut buffers = Vec::with_capacity(document.buffers().len());

    for buffer in document.buffers() {
        let data = match buffer.source() {
            gltf::buffer::Source::Bin => document.blob.clone().unwrap_or_default(),
            gltf::buffer::Source::Uri(uri) => {
                if let Some(payload) = decode_data_uri(uri) {
                    payload?
                } else {
                    check_relative_path(uri)?;
                    resolve(uri).ok_or_else(|| ImportError::Malformed {
                        format,
                        detail: format!("tampon « {uri} » introuvable"),
                    })?
                }
            }
        };
        buffers.push(data);
    }
    Ok(buffers)
}

/// R-532 — les images sont désignées, jamais décodées.
///
/// Toutes les images du document, y compris celles qu'aucun matériau ne
/// désigne : un URI sortant n'est pas une erreur de l'auteur mais une
/// tentative (R-531), et il se refuse qu'on le suive ou non. Le type d'une
/// image n'est pas jugé ici : une image qui n'est pas du PNG est refusée seule,
/// au moment où un slot la désigne (`gltf_material`).
fn collect_images(document: &gltf::Gltf, report: &mut GltfReport) -> Result<(), ImportError> {
    for image in document.images() {
        match image.source() {
            gltf::image::Source::Uri { uri, mime_type } => {
                if decode_data_uri(uri).is_none() {
                    check_relative_path(uri)?;
                }
                report.images.push(ImageRef {
                    uri: Some(uri.to_owned()),
                    mime_type: mime_type.map(ToOwned::to_owned),
                });
            }
            gltf::image::Source::View { mime_type, .. } => {
                report.images.push(ImageRef {
                    uri: None,
                    mime_type: Some(mime_type.to_owned()),
                });
            }
        }
    }
    Ok(())
}

/// Décode un URI `data:` en base64.
///
/// Rend `None` si l'URI n'en est pas un. Le décodage est écrit ici plutôt
/// qu'importé : trente lignes ne justifient pas une dépendance de plus
/// (R-2300), et celle-ci se placerait sur un chemin qui lit des données
/// hostiles.
pub(super) fn decode_data_uri(uri: &str) -> Option<Result<Vec<u8>, ImportError>> {
    let rest = uri.strip_prefix("data:")?;
    let payload = rest.split_once(";base64,").map(|(_, payload)| payload)?;
    Some(
        decode_base64(payload).ok_or_else(|| ImportError::Malformed {
            format: SourceFormat::Gltf,
            detail: "URI data: mal encodé".to_owned(),
        }),
    )
}

/// Décode du base64 standard, avec ou sans remplissage.
fn decode_base64(input: &str) -> Option<Vec<u8>> {
    let value = |byte: u8| -> Option<u32> {
        Some(match byte {
            b'A'..=b'Z' => u32::from(byte - b'A'),
            b'a'..=b'z' => u32::from(byte - b'a') + 26,
            b'0'..=b'9' => u32::from(byte - b'0') + 52,
            b'+' => 62,
            b'/' => 63,
            _ => return None,
        })
    };

    let trimmed = input.trim_end_matches('=');
    let mut out = Vec::with_capacity(trimmed.len() * 3 / 4);
    let mut accumulator = 0u32;
    let mut bits = 0u32;

    for byte in trimmed.bytes() {
        if byte.is_ascii_whitespace() {
            continue;
        }
        accumulator = (accumulator << 6) | value(byte)?;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(u8::try_from((accumulator >> bits) & 0xFF).ok()?);
        }
    }
    Some(out)
}

/// Construit la hiérarchie **en ordre topologique** (R-130).
///
/// glTF n'impose aucun ordre à ses nodes : un parent peut y être déclaré après
/// son enfant. AXION l'exige, et le validateur le vérifie — le parcours en
/// largeur depuis les racines donne cet ordre, sans qu'il faille trier après
/// coup.
fn import_hierarchy(
    document: &gltf::Gltf,
    asset: &mut ImportedAsset,
    annotations: &mut Vec<NodeAnnotations>,
    report: &mut GltfReport,
) -> Vec<Option<u32>> {
    // Position de chaque node glTF dans l'asset, une fois placé.
    let mut placement = vec![None; document.nodes().len()];
    let mut queue: Vec<(gltf::Node, u32)> = Vec::new();

    for scene in document.scenes() {
        for node in scene.nodes() {
            queue.push((node, NO_PARENT));
        }
    }

    let mut cursor = 0;
    while cursor < queue.len() {
        let (node, parent) = queue[cursor].clone();
        cursor += 1;

        let annotation = node
            .extras()
            .as_ref()
            .map_or_else(NodeAnnotations::default, |extras| {
                NodeAnnotations::parse(extras.get())
            });
        for warning in &annotation.warnings {
            report.warnings.push(format!(
                "node « {} » : {warning}",
                node.name().unwrap_or("<sans nom>")
            ));
        }

        let index = asset.nodes.len() as u32;
        placement[node.index()] = Some(index);
        asset.nodes.push(node_desc(&node, parent, &annotation));
        // Un node sans nom n'entre pas dans la règle d'unicité de C-22. Il y
        // entrait sous le nom « node », si bien que deux nodes sans nom — un
        // cas courant — faisaient refuser un glTF valide pour doublon.
        let name = node.name().unwrap_or("").to_owned();
        if !name.is_empty() {
            asset.names.push(("node", name.clone()));
        }
        asset.node_names.push(name);
        annotations.push(annotation);

        for child in node.children() {
            queue.push((child, index));
        }
    }

    placement
}

fn node_desc(node: &gltf::Node, parent: u32, annotation: &NodeAnnotations) -> NodeDesc {
    let (translation, rotation, scale) = node.transform().decomposed();

    let mut flags = 0;
    // R-910 : un collider, un socket, une zone de dommage, une région ou un
    // ancrage n'est jamais rendu.
    if annotation.role.is_rendered() {
        flags |= node_flags::VISIBLE;
    }
    match annotation.role {
        NodeRole::Wheel => flags |= node_flags::WHEEL,
        NodeRole::Seat => flags |= node_flags::SEAT,
        NodeRole::Socket => flags |= node_flags::SOCKET,
        NodeRole::Light => flags |= node_flags::LIGHT,
        NodeRole::ClothAnchor => flags |= node_flags::CLOTH_ANCHOR,
        NodeRole::Internal => flags |= node_flags::INTERNAL,
        _ => {}
    }

    let lod_mask = annotation
        .lod
        .iter()
        .filter(|level| **level < 8)
        .fold(0u8, |mask, level| mask | (1 << level));

    NodeDesc {
        name_hash: name_hash(node.name().unwrap_or("")),
        parent,
        local: Transform {
            translation,
            rotation,
            scale,
        },
        flags,
        // Posé par `bind_meshes`, une fois les meshes construits.
        mesh: NONE_U32,
        collider: NONE_U32,
        bone: NONE_U32,
        part: NONE_U16,
        region: NONE_U16,
        // Un node sans annotation de LOD apparaît à tous les niveaux : l'absence
        // d'annotation ne doit rendre le node invisible à aucune distance
        // (R-913). La première version le limitait au niveau zéro, ce qui l'eût
        // fait disparaître dès le premier LOD généré par C-23.
        lod_mask: if lod_mask == 0 { ALL_LODS } else { lod_mask },
        state: 0,
        mesh_count: 0,
    }
}

/// Associe à chaque node les meshes de toutes ses primitives (ADR-122 §5).
///
/// « Une primitive = un mesh » : un mesh glTF à plusieurs primitives en produit
/// plusieurs, consécutifs, et le node les porte tous — `mesh` désigne le
/// premier, `mesh_count` les compte. glTF découpe un mesh par matériau : ne
/// porter que le premier n'affichait qu'une partie de tout modèle
/// multi-matériau.
///
/// L'association passe par la table de placement, pas par le nom : deux nodes
/// peuvent porter le même nom — glTF ne l'interdit pas — et les retrouver par
/// là ferait désigner le mauvais mesh à l'un des deux.
///
/// # Errors
///
/// [`ImportError::Malformed`] sur un mesh sans primitive — glTF en exige au
/// moins une, et son node désignerait les meshes d'un autre — ou à plus de
/// 65 535 primitives, que `mesh_count` ne compte pas.
fn bind_meshes(
    document: &gltf::Gltf,
    placement: &[Option<u32>],
    asset: &mut ImportedAsset,
    format: SourceFormat,
) -> Result<(), ImportError> {
    let mut ranges = Vec::with_capacity(document.meshes().len());
    let mut cursor = 0u32;
    for mesh in document.meshes() {
        let primitives = mesh.primitives().len();
        let count = u16::try_from(primitives)
            .ok()
            .filter(|count| *count > 0)
            .ok_or_else(|| ImportError::Malformed {
                format,
                detail: format!(
                    "meshes[{}] : {primitives} primitive(s), de 1 à 65 535 attendues",
                    mesh.index()
                ),
            })?;
        ranges.push((cursor, count));
        cursor = cursor.saturating_add(u32::from(count));
    }

    for node in document.nodes() {
        let (Some(mesh), Some(Some(placed))) = (node.mesh(), placement.get(node.index())) else {
            continue;
        };
        if let (Some(desc), Some((first, count))) = (
            asset.nodes.get_mut(*placed as usize),
            ranges.get(mesh.index()),
        ) {
            desc.mesh = *first;
            desc.mesh_count = *count;
        }
    }
    Ok(())
}

/// Construit les meshes : une primitive glTF donne un mesh AXION.
///
/// Chaque primitive lit ses coordonnées de texture dans le jeu que l'albedo de
/// son matériau désigne, transformation cuite, et recopie de ce matériau les
/// drapeaux `TRANSPARENT` et `DOUBLE_SIDED` (ADR-122 §3). Ses couleurs de
/// sommet `COLOR_0`, linéaires comme glTF les définit, posent le drapeau
/// `VERTEX_COLOR` de son matériau ; les primitives sans couleur gardent le
/// blanc, neutre pour le produit que le rendu en fait.
fn import_meshes(
    document: &gltf::Gltf,
    buffers: &[Vec<u8>],
    materials: &GltfMaterials,
    mesh_groups: &[Option<String>],
    asset: &mut ImportedAsset,
    format: SourceFormat,
) -> Result<(), ImportError> {
    for mesh in document.meshes() {
        for primitive in mesh.primitives() {
            let (material, mapping) = match primitive.material().index() {
                Some(index) => (
                    u16::try_from(index).unwrap_or(u16::MAX),
                    materials
                        .mappings
                        .get(index)
                        .copied()
                        .unwrap_or(UvMapping::IDENTITY),
                ),
                // Ajouté par `import_materials`, qui a vu cette primitive.
                None => (materials.default.unwrap_or(u16::MAX), UvMapping::IDENTITY),
            };
            let desc = asset
                .materials
                .get(usize::from(material))
                .map(|entry| entry.desc);

            if primitive.mode() != gltf::mesh::Mode::Triangles {
                // Le moteur ne connaît que des triangles. Convertir un
                // `TriangleStrip` serait possible, mais silencieux : mieux vaut
                // que l'auteur triangule à l'export et sache ce qu'il envoie.
                return Err(ImportError::Malformed {
                    format,
                    detail: format!(
                        "primitive en mode {:?} : seuls les triangles sont lus",
                        primitive.mode()
                    ),
                });
            }

            // La forme de chaque accesseur lu ici — indices compris : un
            // `SCALAR` d'entiers non signés — a été vérifiée par `gltf_refs`
            // avant toute lecture. Sans cela, les lecteurs du crate `gltf`
            // paniquent (`unreachable!()` sur des indices `SHORT` signés,
            // `debug_assert_eq!` sur des indices `VEC4`) ou lisent faux en
            // silence. Trouvés par fuzzing (R-903).
            let reader = primitive.reader(|buffer| buffers.get(buffer.index()).map(Vec::as_slice));
            let vertex_offset = asset.vertices.len() as u32;
            let index_offset = asset.indices.len() as u32;

            let Some(positions) = reader.read_positions() else {
                return Err(ImportError::Malformed {
                    format,
                    detail: "primitive sans position".to_owned(),
                });
            };
            let positions: Vec<[f32; 3]> = positions.collect();

            let normals: Vec<[f32; 3]> = reader
                .read_normals()
                .map(Iterator::collect)
                .unwrap_or_default();
            // glTF 2.0 : sans `NORMAL`, les tangentes fournies doivent être
            // ignorées. Elles se rapportaient à des normales que la source ne
            // porte pas, et que C-23 génère.
            let tangents: Vec<[f32; 4]> = if normals.is_empty() {
                Vec::new()
            } else {
                reader
                    .read_tangents()
                    .map(Iterator::collect)
                    .unwrap_or_default()
            };
            // La projection de l'albedo, cuite : DM-05 n'a que `uv0`.
            let uvs: Vec<[f32; 2]> = reader
                .read_tex_coords(mapping.set)
                .map(|coords| coords.into_f32().map(|uv| mapping.apply(uv)).collect())
                .unwrap_or_default();
            let textured = desc
                .is_some_and(|desc| desc.texture_slots().iter().any(|slot| *slot != NO_TEXTURE));
            if uvs.is_empty() && textured {
                asset.material_warnings.push(format!(
                    "meshes[{}].primitives[{}] : TEXCOORD_{} absent alors que son \
                     matériau est texturé — coordonnées nulles",
                    mesh.index(),
                    primitive.index(),
                    mapping.set
                ));
            }
            let colors: Vec<[u8; 4]> = reader
                .read_colors(0)
                .map(|colors| colors.into_rgba_f32().map(quantize_color).collect())
                .unwrap_or_default();
            if !colors.is_empty() {
                if let Some(entry) = asset.materials.get_mut(usize::from(material)) {
                    entry.desc.flags |= material_flags::VERTEX_COLOR;
                }
            }
            let joints: Vec<[u16; 4]> = reader
                .read_joints(0)
                .map(|joints| joints.into_u16().collect())
                .unwrap_or_default();
            let weights: Vec<[f32; 4]> = reader
                .read_weights(0)
                .map(|weights| weights.into_f32().collect())
                .unwrap_or_default();

            read_morphs(&mesh, &primitive, buffers, positions.len(), asset, format)?;

            let deform_weights = read_deform_weights(
                &primitive,
                mesh_groups.get(mesh.index()).and_then(Option::as_deref),
                positions.len(),
                buffers,
                asset,
            );

            for (index, position) in positions.iter().enumerate() {
                let uv = uvs.get(index).copied().unwrap_or([0.0, 0.0]);
                // Une normale absente est marquée, pas inventée : C-23 la
                // génère depuis la géométrie. Une normale présente mais nulle
                // reste nulle, et C-22 la refuse — glTF 2.0 exige des normales
                // unitaires, et l'auteur doit l'apprendre.
                let (normal, missing) = match normals.get(index) {
                    Some(normal) => (encode_normal(*normal), false),
                    None => ([0; 4], true),
                };
                // Écrite par la source, ou générée par C-23 (MikkTSpace) si le
                // matériau porte une normal map.
                let tangent = tangents
                    .get(index)
                    .map_or([0; 4], |tangent| encode_tangent(*tangent));
                asset.vertices.push(Vertex {
                    position: *position,
                    normal,
                    tangent,
                    // Dans `[0, 1]`, saturé : l'optimizer requantifie dans
                    // la plage du mesh, depuis les valeurs brutes (R-142).
                    uv0: uv.map(|value| UvRange::UNIT.quantize(value)),
                    uv1: [0; 2],
                    color: colors.get(index).copied().unwrap_or([255; 4]),
                    bones: joints.get(index).map_or([0; 4], |joint| {
                        [
                            u8::try_from(joint[0]).unwrap_or(0),
                            u8::try_from(joint[1]).unwrap_or(0),
                            u8::try_from(joint[2]).unwrap_or(0),
                            u8::try_from(joint[3]).unwrap_or(0),
                        ]
                    }),
                    weights: weights
                        .get(index)
                        .map_or([255, 0, 0, 0], |weight| quantize_weights(*weight)),
                    region: NO_REGION_U8,
                    // Le poids que l'auteur a peint, ou pleinement déformable : C-28 y compose le facteur de bord.
                    def_w: deform_weights.as_ref().map_or(u8::MAX, |weights| {
                        weights.get(index).copied().unwrap_or(u8::MAX)
                    }),
                    _pad: [0; 6],
                });
                // R-142 porte sur les valeurs avant normalisation.
                asset.raw_uvs.push(uv);
                asset.missing_normals.push(missing);
                // Une tangente inexploitable n'est pas une tangente écrite :
                // C-23 la génère comme si la source n'en portait pas.
                asset.authored_tangents.push(tangent != [0; 4]);
            }

            match reader.read_indices() {
                Some(indices) => asset.indices.extend(indices.into_u32()),
                // Une primitive sans indices est une liste de triangles
                // implicite : glTF l'autorise, et l'expliciter ici évite un cas
                // particulier partout ailleurs.
                None => asset
                    .indices
                    .extend(0..u32::try_from(positions.len()).unwrap_or(0)),
            }

            let vertex_count = asset.vertices.len() as u32 - vertex_offset;
            let index_count = asset.indices.len() as u32 - index_offset;
            let (aabb_min, aabb_max) = bounds(&asset.vertices[vertex_offset as usize..]);

            asset.meshes.push(MeshDesc {
                vertex_offset,
                vertex_count,
                index_offset,
                index_count,
                material,
                lod: 0,
                flags: desc.map_or(0, |desc| desc.mesh_flags())
                    | if joints.is_empty() {
                        0
                    } else {
                        mesh_flags::SKINNED
                    },
                aabb_min,
                aabb_max,
                region: NONE_U16,
                uv0_range: 0,
            });
        }
    }
    Ok(())
}

/// Les cibles de forme du document (R-1261, ADR-247), dans l'ordre où les meshes les donnent. Une cible de même nom sur deux
/// meshes est la même : la bosse d'une aile et celle de son feu bougent ensemble.
///
/// Au-delà de [`limits::MAX_MORPH_TARGETS`], les premières restent.
fn morph_names(document: &gltf::Gltf, report: &mut GltfReport) -> Vec<String> {
    let mut names: Vec<String> = Vec::new();
    let mut dropped = 0usize;
    for name in document.meshes().flat_map(|mesh| mesh_morph_names(&mesh)) {
        if names.contains(&name) {
            continue;
        }
        if names.len() < limits::MAX_MORPH_TARGETS {
            names.push(name);
        } else {
            dropped += 1;
        }
    }
    if dropped > 0 {
        report.warnings.push(format!(
            "{dropped} cible(s) de forme au-delà des {} qu'un asset garde : ignorée(s), les premières du document restent (R-1261)",
            limits::MAX_MORPH_TARGETS
        ));
    }
    names
}

/// Le nom de chaque cible d'un mesh glTF : `extras.targetNames`, l'usage de tous les outils — glTF 2.0 n'a pas de champ pour lui —,
/// sinon `morph_<rang>`.
fn mesh_morph_names(mesh: &gltf::Mesh<'_>) -> Vec<String> {
    let count = mesh
        .primitives()
        .map(|primitive| primitive.morph_targets().len())
        .max()
        .unwrap_or(0);
    if count == 0 {
        return Vec::new();
    }
    #[derive(serde::Deserialize)]
    struct Extras {
        #[serde(rename = "targetNames", default)]
        target_names: Vec<serde_json::Value>,
    }
    let given = mesh
        .extras()
        .as_ref()
        .and_then(|raw| serde_json::from_str::<Extras>(raw.get()).ok())
        .map(|extras| extras.target_names)
        .unwrap_or_default();
    (0..count)
        .map(|rank| {
            given
                .get(rank)
                .and_then(serde_json::Value::as_str)
                .filter(|name| !name.is_empty())
                .map_or_else(|| format!("morph_{rank}"), str::to_owned)
        })
        .collect()
}

/// Le rang d'une cible, puis ce qu'elle ajoute à la position et à la normale de chaque sommet d'une primitive.
type TargetMoves = (usize, Vec<[f32; 3]>, Vec<[f32; 3]>);

/// Donne à chaque sommet d'une primitive la ligne de ses déplacements. Un asset sans cible n'a pas de ligne.
fn read_morphs(
    mesh: &gltf::Mesh<'_>,
    primitive: &gltf::Primitive<'_>,
    buffers: &[Vec<u8>],
    vertices: usize,
    asset: &mut ImportedAsset,
    format: SourceFormat,
) -> Result<(), ImportError> {
    let known = asset.morphs.names().len();
    if known == 0 {
        return Ok(());
    }
    let reader = primitive.reader(|buffer| buffers.get(buffer.index()).map(Vec::as_slice));
    let mut moves: Vec<TargetMoves> = Vec::new();
    for (name, (positions, normals, _)) in mesh_morph_names(mesh)
        .iter()
        .zip(reader.read_morph_targets())
    {
        // Une cible au-delà du plafond n'a pas de rang : `morph_names` l'a dit. Un nom répété dans un mesh garde sa première cible.
        let rank = asset.morphs.names().iter().position(|kept| kept == name);
        let Some(rank) = rank.filter(|rank| moves.iter().all(|(seen, ..)| seen != rank)) else {
            continue;
        };
        let positions: Vec<[f32; 3]> = positions.map(Iterator::collect).unwrap_or_default();
        let normals: Vec<[f32; 3]> = normals.map(Iterator::collect).unwrap_or_default();
        if !positions
            .iter()
            .chain(&normals)
            .flatten()
            .all(|value| value.is_finite())
        {
            return Err(ImportError::Malformed {
                format,
                detail: format!(
                    "meshes[{}] : la cible de forme « {name} » porte un déplacement non fini",
                    mesh.index()
                ),
            });
        }
        moves.push((rank, positions, normals));
    }
    let mut row = vec![MorphDelta::default(); known];
    for vertex in 0..vertices {
        if moves.is_empty() {
            asset.morph_rows.push(REST_ROW);
            continue;
        }
        for (rank, positions, normals) in &moves {
            row[*rank] = MorphDelta {
                position: positions.get(vertex).copied().unwrap_or_default(),
                normal: normals.get(vertex).copied().unwrap_or_default(),
            };
        }
        asset.morph_rows.push(asset.morphs.intern(&row));
    }
    Ok(())
}

/// Le groupe de poids de déformation de chaque mesh glTF : celui du premier node, dans l'ordre du document, qui le porte
/// et en déclare un.
fn weight_groups(
    document: &gltf::Gltf,
    placement: &[Option<u32>],
    annotations: &[NodeAnnotations],
) -> Vec<Option<String>> {
    let mut groups: Vec<Option<String>> = vec![None; document.meshes().len()];
    for node in document.nodes() {
        let Some(mesh) = node.mesh() else { continue };
        let Some(Some(index)) = placement.get(node.index()) else {
            continue;
        };
        if groups[mesh.index()].is_none() {
            groups[mesh.index()] = annotations
                .get(*index as usize)
                .and_then(|annotation| annotation.deform.weight_group.clone());
        }
    }
    groups
}

/// Lit l'attribut de sommet qui porte le groupe de poids de déformation : un `SCALAR` de flottants, nommé comme le groupe, en
/// majuscules et précédé d'un tiret bas (`axion_deform` : `_AXION_DEFORM`), tel que l'exporteur de Blender écrit un attribut.
///
/// Rend les poids quantifiés sur un octet, ou `None` — sans groupe, sans l'attribut, ou d'une forme que glTF n'impose pas
/// à un attribut personnalisé : ce dernier cas est dit, jamais lu de travers.
fn read_deform_weights(
    primitive: &gltf::Primitive,
    group: Option<&str>,
    vertex_count: usize,
    buffers: &[Vec<u8>],
    asset: &mut ImportedAsset,
) -> Option<Vec<u8>> {
    let group = group?;
    // `Semantic::Extras` porte le nom sans son tiret bas.
    let accessor = primitive.get(&gltf::Semantic::Extras(group.to_ascii_uppercase()))?;
    let attribute = format!("_{}", group.to_ascii_uppercase());
    if accessor.data_type() != gltf::accessor::DataType::F32
        || accessor.dimensions() != gltf::accessor::Dimensions::Scalar
        || accessor.count() != vertex_count
    {
        asset.material_warnings.push(format!(
            "attribut {attribute} (groupe de poids « {group} ») : un SCALAR de flottants par sommet attendu, ignoré"
        ));
        return None;
    }
    let weights = gltf::accessor::Iter::<f32>::new(accessor, |buffer| {
        buffers.get(buffer.index()).map(Vec::as_slice)
    })?;
    Some(
        weights
            .map(|weight| {
                if weight.is_finite() {
                    (weight.clamp(0.0, 1.0) * 255.0).round() as u8
                } else {
                    0
                }
            })
            .collect(),
    )
}

/// R-200 — 128 os au maximum par squelette (`E-3060`).
fn check_skins(document: &gltf::Gltf, format: SourceFormat) -> Result<(), ImportError> {
    for skin in document.skins() {
        let joints = skin.joints().len();
        if joints > limits::MAX_BONES {
            return Err(ImportError::Malformed {
                format,
                detail: format!("{joints} os, maximum {}", limits::MAX_BONES),
            });
        }
    }
    Ok(())
}

fn bounds(vertices: &[Vertex]) -> ([f32; 3], [f32; 3]) {
    if vertices.is_empty() {
        return ([0.0; 3], [0.0; 3]);
    }
    let mut min = [f32::INFINITY; 3];
    let mut max = [f32::NEG_INFINITY; 3];
    for vertex in vertices {
        for axis in 0..3 {
            min[axis] = min[axis].min(vertex.position[axis]);
            max[axis] = max[axis].max(vertex.position[axis]);
        }
    }
    (min, max)
}

/// Quantifie une couleur de sommet `COLOR_0` en `UNORM8`, sans changer
/// d'espace : glTF la définit linéaire, et c'est le rendu qui la convertit
/// (ADR-122 §7). Une composante non finie vaut zéro, comme une coordonnée de
/// texture.
fn quantize_color(rgba: [f32; 4]) -> [u8; 4] {
    rgba.map(|value| {
        if value.is_finite() {
            (value.clamp(0.0, 1.0) * 255.0).round() as u8
        } else {
            0
        }
    })
}

/// Quantifie les poids d'os, somme exactement 255 (DM-04).
fn quantize_weights(weights: [f32; 4]) -> [u8; 4] {
    let total: f32 = weights.iter().filter(|value| value.is_finite()).sum();
    if !total.is_finite() || total <= 0.0 {
        // Des poids inutilisables ne sont pas répartis au hasard : le
        // validateur le constatera, ce qui vaut mieux qu'un mouvement absurde.
        return [0; 4];
    }

    let mut scaled = [0u16; 4];
    for (index, weight) in weights.iter().enumerate() {
        let normalized = if weight.is_finite() {
            *weight / total
        } else {
            0.0
        };
        scaled[index] = (normalized * 255.0).round().clamp(0.0, 255.0) as u16;
    }

    // L'arrondi ne tombe pas juste : le reste va au poids dominant, faute de
    // quoi la somme s'écarterait de 255 et le validateur refuserait le sommet.
    let sum: u16 = scaled.iter().sum();
    let dominant = scaled
        .iter()
        .enumerate()
        .max_by_key(|(_, value)| **value)
        .map_or(0, |(index, _)| index);
    match sum.cmp(&255) {
        core::cmp::Ordering::Less => scaled[dominant] += 255 - sum,
        core::cmp::Ordering::Greater => scaled[dominant] -= sum - 255,
        core::cmp::Ordering::Equal => {}
    }

    let mut out = [0u8; 4];
    for (index, value) in scaled.iter().enumerate() {
        out[index] = u8::try_from(*value).unwrap_or(u8::MAX);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn t228_le_base64_se_decode() {
        assert_eq!(decode_base64("QUJD").expect("décodage"), b"ABC");
        assert_eq!(decode_base64("QUJDRA==").expect("décodage"), b"ABCD");
        assert_eq!(decode_base64("").expect("décodage"), b"");
        // Un caractère hors alphabet est refusé plutôt qu'ignoré : l'ignorer
        // décalerait tout ce qui suit.
        assert!(decode_base64("QU!D").is_none());
    }

    #[test]
    fn t228_un_uri_data_est_reconnu() {
        let decoded = decode_data_uri("data:application/octet-stream;base64,QUJD")
            .expect("URI data non reconnu")
            .expect("décodage");
        assert_eq!(decoded, b"ABC");

        // Un chemin relatif n'en est pas un.
        assert!(decode_data_uri("buffer.bin").is_none());
    }

    #[test]
    fn t228_les_poids_quantifies_somment_a_255() {
        assert_eq!(quantize_weights([1.0, 0.0, 0.0, 0.0]), [255, 0, 0, 0]);
        assert_eq!(
            quantize_weights([0.25, 0.25, 0.25, 0.25])
                .iter()
                .map(|weight| u16::from(*weight))
                .sum::<u16>(),
            255
        );
        // Un tiers chacun ne tombe pas juste : le reste va au dominant.
        let tiers = quantize_weights([1.0 / 3.0, 1.0 / 3.0, 1.0 / 3.0, 0.0]);
        assert_eq!(tiers.iter().map(|w| u16::from(*w)).sum::<u16>(), 255);
    }

    #[test]
    fn t228_des_poids_inutilisables_ne_sont_pas_repartis_au_hasard() {
        assert_eq!(quantize_weights([0.0; 4]), [0; 4]);
        assert_eq!(quantize_weights([f32::NAN, 0.0, 0.0, 0.0]), [0; 4]);
    }

    #[test]
    fn t228_les_extensions_supportees_sont_celles_de_r530() {
        assert_eq!(SUPPORTED_EXTENSIONS.len(), 8);
        assert!(SUPPORTED_EXTENSIONS.contains(&"KHR_texture_transform"));
        assert!(!SUPPORTED_EXTENSIONS.contains(&"KHR_draco_mesh_compression"));
    }

    #[test]
    fn t271_une_couleur_de_sommet_est_quantifiee_sans_changer_d_espace() {
        assert_eq!(quantize_color([0.0, 0.5, 1.0, 1.0]), [0, 128, 255, 255]);
        // Hors de [0, 1] : saturée, jamais repliée.
        assert_eq!(quantize_color([-1.0, 2.0, 0.25, 0.0]), [0, 255, 64, 0]);
        assert_eq!(
            quantize_color([f32::NAN, f32::INFINITY, 1.0, 1.0]),
            [0, 0, 255, 255]
        );
    }
}
