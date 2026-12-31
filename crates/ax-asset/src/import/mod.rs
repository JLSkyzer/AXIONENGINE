//! Import de sources d'assets (C-21).
//!
//! Un fichier source vient d'un resource pack, donc de n'importe où. Les trois
//! règles qui encadrent sa lecture s'appliquent avant toute autre chose :
//!
//! - **R-533** : une source au-delà de `assets.max_source_bytes` est refusée
//!   *sans lecture complète*. Refuser après avoir lu 4 Gio ne protège de rien ;
//! - **R-531** : aucun chemin absolu, aucune sortie du répertoire de l'asset.
//!   Un `.mtl` ou une texture désignés par `../../../etc/passwd` ne sont pas une
//!   erreur de l'auteur, c'est une tentative ;
//! - **R-532** : les images sont extraites, **jamais décodées ici**. Un
//!   décodeur d'image est la surface d'attaque la plus large qu'un format
//!   d'asset puisse offrir ; celui de Minecraft est déjà là et déjà audité.
//!
//! # Ce que l'import produit
//!
//! Un [`ImportedAsset`] : les structures du modèle, plus les coordonnées de
//! texture **avant** normalisation. C-22 en a besoin — R-142 les borne à
//! `[-8, 9]` avant que l'optimizer ne les ramène dans `[0, 1]` — et une fois
//! quantifiées en `UNORM16` elles ne diraient plus rien.
//!
//! Ce que l'import **ne fait pas** : ni tangentes, ni décomposition convexe, ni
//! optimisation de cache de sommets. C'est C-23, et les mélanger rendrait
//! chacun invérifiable.

mod deform_notes;
mod gltf;
mod gltf_anim;
mod gltf_extras;
mod gltf_material;
mod gltf_refs;
mod gltf_scenes;
mod heal;
mod material;
mod obj;
mod obj_material;
mod stl;

pub use deform_notes::{
    face_mask, link_kind, DeclaredLink, DeclaredMode, DeclaredRegion, DeformNotes, FACE_NAMES,
};
pub use gltf::{import_gltf, GltfReport, ImageRef, SUPPORTED_EXTENSIONS};
pub use gltf_extras::{NodeAnnotations, NodeRole};
pub use heal::{heal_geometry, Healed};
pub use obj::import_obj;
pub use stl::import_stl;

/// Le matériau par défaut d'une source qui n'en porte aucun : la compilation y
/// applique le bloc `materials` des options, les tests des étapes suivantes s'en
/// servent.
pub(crate) use material::plain_default_material;
/// Rugosité et métal du matériau par défaut : les défauts du bloc `materials`
/// des options (PARTIE 6.4).
pub(crate) use material::{DEFAULT_METALLIC, DEFAULT_ROUGHNESS};

use crate::a3d::{AnimationTable, TextureTable};
use crate::collider::ColliderRequest;
use crate::morph::MorphPool;
use ax_model::dm::animation::BoneDesc;
use ax_model::dm::geometry::{MeshDesc, Vertex};
use ax_model::dm::material::{MaterialDesc, NO_TEXTURE};
use ax_model::dm::physics::ColliderDesc;
use ax_model::dm::scene::NodeDesc;
use core::fmt;
use std::path::{Component, Path};

/// Format d'une source d'asset (C-21).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceFormat {
    /// glTF 2.0 binaire — recommandé, complet.
    Glb,
    /// glTF 2.0 JSON — supporté, complet.
    Gltf,
    /// Wavefront OBJ — supporté, statique.
    Obj,
    /// STL — supporté, géométrie seule.
    Stl,
}

impl SourceFormat {
    /// Reconnaît le format à l'extension du fichier.
    ///
    /// La comparaison est insensible à la casse : un exportateur qui écrit
    /// `.GLB` produit le même fichier.
    #[must_use]
    pub fn from_extension(extension: &str) -> Option<Self> {
        match extension.to_ascii_lowercase().as_str() {
            "glb" => Some(SourceFormat::Glb),
            "gltf" => Some(SourceFormat::Gltf),
            "obj" => Some(SourceFormat::Obj),
            "stl" => Some(SourceFormat::Stl),
            _ => None,
        }
    }

    /// Reconnaît le format au chemin du fichier.
    #[must_use]
    pub fn from_path(path: &Path) -> Option<Self> {
        path.extension()
            .and_then(|extension| extension.to_str())
            .and_then(Self::from_extension)
    }

    /// Nom du format, pour les messages.
    #[must_use]
    pub const fn name(self) -> &'static str {
        match self {
            SourceFormat::Glb => "glb",
            SourceFormat::Gltf => "gltf",
            SourceFormat::Obj => "obj",
            SourceFormat::Stl => "stl",
        }
    }
}

/// Plafonds appliqués à l'import.
///
/// Donnés, jamais codés en dur : la valeur vient de
/// `assets.max_source_bytes`, dont le registre de configuration est la source
/// unique.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ImportLimits {
    max_source_bytes: u64,
    max_deform_bytes: u64,
}

/// Taille maximale des données de déformation compilées d'un asset, en octets : le défaut de `assets.max_deform_bytes`
/// (5.21 étape 13, ADR-234 D8).
pub const DEFAULT_MAX_DEFORM_BYTES: u64 = 4_194_304;

impl ImportLimits {
    /// Fixe la taille maximale d'une source, en octets ; celle des données de déformation est le défaut de la
    /// configuration, que [`ImportLimits::with_max_deform_bytes`] remplace.
    #[must_use]
    pub const fn new(max_source_bytes: u64) -> Self {
        Self {
            max_source_bytes,
            max_deform_bytes: DEFAULT_MAX_DEFORM_BYTES,
        }
    }

    /// Fixe la taille maximale des données de déformation compilées (`assets.max_deform_bytes`).
    #[must_use]
    pub const fn with_max_deform_bytes(mut self, max_deform_bytes: u64) -> Self {
        self.max_deform_bytes = max_deform_bytes;
        self
    }

    /// Taille maximale des données de déformation compilées d'un asset, en octets.
    #[must_use]
    pub const fn max_deform_bytes(&self) -> u64 {
        self.max_deform_bytes
    }

    /// Taille maximale en vigueur.
    #[must_use]
    pub const fn max_source_bytes(&self) -> u64 {
        self.max_source_bytes
    }

    /// Vérifie une taille annoncée **avant** de lire quoi que ce soit (R-533).
    ///
    /// # Errors
    ///
    /// [`ImportError::SourceTooLarge`] si la source dépasse le plafond.
    pub fn check_size(&self, format: SourceFormat, len: u64) -> Result<(), ImportError> {
        if len > self.max_source_bytes {
            return Err(ImportError::SourceTooLarge {
                format,
                len,
                limit: self.max_source_bytes,
            });
        }
        Ok(())
    }
}

/// Ce qui empêche d'importer une source.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ImportError {
    /// Extension inconnue.
    UnsupportedFormat(String),
    /// Source au-delà du plafond (R-533, `E-3005`).
    SourceTooLarge {
        /// Format concerné.
        format: SourceFormat,
        /// Taille annoncée.
        len: u64,
        /// Plafond en vigueur.
        limit: u64,
    },
    /// Chemin absolu ou sortant du répertoire de l'asset (R-531, `E-3002`).
    ExternalPath(String),
    /// Extension glTF requise et non supportée (R-530, `E-3003`).
    UnsupportedExtension(String),
    /// Source illisible ou mal formée.
    Malformed {
        /// Format concerné.
        format: SourceFormat,
        /// Ce qui cloche.
        detail: String,
    },
    /// Une taille annoncée par l'en-tête ne correspond pas au fichier.
    ///
    /// Séparée de [`ImportError::Malformed`] parce qu'elle est le vecteur
    /// d'attaque le plus simple d'un format binaire : annoncer quatre
    /// milliards de triangles dans un fichier de cent octets.
    DeclaredSizeMismatch {
        /// Format concerné.
        format: SourceFormat,
        /// Ce qui est dénombré.
        what: &'static str,
        /// Nombre annoncé.
        declared: u64,
        /// Nombre que la taille du fichier permet.
        possible: u64,
    },
    /// L'analyseur tiers a **paniqué** sur cette source.
    ///
    /// Séparée de [`ImportError::Malformed`] alors qu'elle porte le même code
    /// `E-3050`, et la distinction n'est pas cosmétique : une source refusée est
    /// un comportement attendu, un analyseur qui panique est un **défaut** —
    /// chez lui ou dans ce qu'on lui a laissé passer. Les deux ne se traitent
    /// pas pareil.
    ///
    /// Ce que la distinction permet :
    ///
    /// - en production, l'asset est refusé proprement et le journal dit
    ///   pourquoi, au lieu de remonter une panique opaque ;
    /// - **en fuzzing, les cibles échouent dessus.** Sans cette variante,
    ///   attraper les paniques les rendrait invisibles au fuzzer, et R-903 — qui
    ///   veut la tolérance zéro — cesserait d'avoir un moyen de la constater.
    ///   Le filet protège le joueur sans aveugler l'outil.
    ParserPanicked {
        /// Format concerné.
        format: SourceFormat,
        /// Le message de la panique, tel quel.
        detail: String,
    },
}

impl ImportError {
    /// Code de l'ANNEXE A.1 correspondant.
    #[must_use]
    pub const fn code(&self) -> i32 {
        match self {
            // `E-3002` : URI externe ou chemin sortant.
            ImportError::ExternalPath(_) => -3002,
            // `E-3003` : extension glTF requise non supportée.
            ImportError::UnsupportedExtension(_) => -3003,
            // `E-3005` : source trop volumineuse.
            ImportError::SourceTooLarge { .. } => -3005,
            // Le reste refuse une source qu'on ne sait pas lire, panique
            // d'analyseur comprise : l'ANNEXE A.1 range les violations de
            // contenu dans la plage de validation, et aucun code n'est inventé
            // (voir ADR-102). La variante `ParserPanicked` se distingue par son
            // type, pas par son numero.
            _ => -3050,
        }
    }
}

impl fmt::Display for ImportError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ImportError::UnsupportedFormat(extension) => {
                write!(formatter, "extension « {extension} » non supportée")
            }
            ImportError::SourceTooLarge { format, len, limit } => write!(
                formatter,
                "source {format:?} de {len} octets, plafond {limit}",
                format = format.name()
            ),
            ImportError::ExternalPath(path) => write!(
                formatter,
                "chemin « {path} » : absolu ou sortant du répertoire de l'asset"
            ),
            ImportError::UnsupportedExtension(extension) => write!(
                formatter,
                "extension glTF « {extension} » requise et non supportée"
            ),
            ImportError::Malformed { format, detail } => {
                write!(formatter, "source {} mal formée : {detail}", format.name())
            }
            ImportError::DeclaredSizeMismatch {
                format,
                what,
                declared,
                possible,
            } => write!(
                formatter,
                "source {} : {declared} {what} annoncés, {possible} possibles \
                 au vu de la taille du fichier",
                format.name()
            ),
            ImportError::ParserPanicked { format, detail } => write!(
                formatter,
                "source {} : l'analyseur a paniqué — {detail}",
                format.name()
            ),
        }
    }
}

impl std::error::Error for ImportError {}

/// Ce qui fait refuser une texture — la texture seule, pas l'asset (C-26,
/// ADR-122 §2).
///
/// L'ANNEXE A.1 donne pour conséquence de ces deux codes « texture refusée » :
/// les slots qui la désignaient restent vides, la texture neutre s'applique, et
/// la compilation le dit une fois. Refuser tout l'asset pour une image ferait
/// disparaître un modèle entier là où une surface blanche suffit à signaler le
/// problème.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TextureRefusal {
    /// Image dans un format autre que PNG (R-532, `E-3004`).
    NotPng {
        /// Image concernée : son nom, son chemin, ou son rang.
        designation: String,
        /// Ce qui l'a trahie : un type déclaré, ou des octets qui ne sont pas un
        /// PNG.
        detail: String,
    },
    /// Image de plus de 4096 pixels de côté (R-570, `E-3006`).
    TooLarge {
        /// Image concernée.
        designation: String,
        /// Largeur lue dans son `IHDR`.
        width: u32,
        /// Hauteur lue dans son `IHDR`.
        height: u32,
    },
}

impl TextureRefusal {
    /// Code de l'ANNEXE A.1 correspondant.
    #[must_use]
    pub const fn code(&self) -> i32 {
        match self {
            TextureRefusal::NotPng { .. } => -3004,
            TextureRefusal::TooLarge { .. } => -3006,
        }
    }
}

impl fmt::Display for TextureRefusal {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            TextureRefusal::NotPng {
                designation,
                detail,
            } => write!(
                formatter,
                "texture « {designation} » refusée (E-3004) : {detail}, seul le PNG est lu"
            ),
            TextureRefusal::TooLarge {
                designation,
                width,
                height,
            } => write!(
                formatter,
                "texture « {designation} » refusée (E-3006) : {width}×{height}, plus de \
                 4096 pixels de côté"
            ),
        }
    }
}

/// Exécute une analyse tierce en retenant une éventuelle panique.
///
/// # Pourquoi un filet et pas seulement des vérifications préalables
///
/// Les deux analyseurs retenus par la table 32.2 paniquent sur des sources
/// qu'un pack de contenu peut porter. Le fuzzing (R-903) en a trouvé quatre en
/// vingt minutes, à quatre endroits différents : un `unreachable!()` dans
/// `gltf`, un débordement d'entier dans `tobj`, une indexation sans borne dans
/// `gltf-json`, un `unwrap()` sur un `Vec` trop court dans `tobj` encore. Chaque
/// correctif en a découvert un suivant.
///
/// Les vérifications préalables restent — elles sont conformes au format, elles
/// donnent un diagnostic précis, et elles évitent d'avoir à compter sur ce
/// filet. Mais reproduire chez nous l'ensemble des invariants internes de deux
/// analyseurs reviendrait à les réécrire, et cette réécriture dériverait à la
/// première mise à jour.
///
/// Le filet est **au point de délégation**, là où du contenu non fiable entre
/// dans du code qu'AXION ne contrôle pas. C'est le même raisonnement qui met un
/// `catch_unwind` à la frontière FFI et dans le pool de jobs.
///
/// # Ce que le filet suppose
///
/// Que l'analyseur est une fonction des octets vers un résultat, sans état
/// partagé qu'une panique laisserait incohérent. C'est le cas des deux :
/// `tobj::load_obj_buf` et `gltf::Gltf::from_slice` lisent un tampon et
/// construisent une valeur. `AssertUnwindSafe` dit cela, et le dit ici plutôt
/// qu'au petit bonheur sur chaque appel.
pub(crate) fn catch_parser_panic<T>(
    format: SourceFormat,
    action: impl FnOnce() -> Result<T, ImportError>,
) -> Result<T, ImportError> {
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(action)) {
        Ok(resultat) => resultat,
        Err(charge) => {
            // Le message est repris tel quel : c'est lui qui nomme la
            // bibliothèque et la ligne, donc ce qui permet de rapporter le
            // défaut en amont.
            let detail = charge
                .downcast_ref::<&str>()
                .map(|message| (*message).to_string())
                .or_else(|| charge.downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "panique sans message".to_owned());
            Err(ImportError::ParserPanicked { format, detail })
        }
    }
}

/// Vérifie qu'un chemin relatif reste sous le répertoire de l'asset (R-531).
///
/// Un `.mtl` ou une texture désignés par `../../../etc/passwd` ne sont pas une
/// erreur de l'auteur : c'est une tentative, et la refuser vaut mieux que la
/// normaliser.
///
/// # Errors
///
/// [`ImportError::ExternalPath`] si le chemin est absolu, remonte, ou désigne
/// une racine.
pub fn check_relative_path(path: &str) -> Result<(), ImportError> {
    let external = || ImportError::ExternalPath(path.to_owned());

    if path.is_empty() {
        return Err(external());
    }
    // Un antislash est un séparateur sur l'une des plateformes supportées :
    // le laisser passer rendrait le contrôle inopérant là-bas.
    if path.contains('\\') {
        return Err(external());
    }
    // Une lettre de lecteur — « C: » — est une racine sans être un `/`.
    if path.len() >= 2 && path.as_bytes()[1] == b':' {
        return Err(external());
    }

    let candidate = Path::new(path);
    for component in candidate.components() {
        match component {
            Component::Normal(_) | Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(external())
            }
        }
    }
    Ok(())
}

/// Forme normale d'une référence à un fichier voisin : ses segments séparés par `/`, sans `.`
/// ni segment vide — `./tex//cube.mtl` → `tex/cube.mtl` (R-830, ADR-139 §3).
///
/// C'est **la** règle de nom des voisins : `axion-cli` la joint au répertoire de la source, le
/// jeu la cherche dans la table de fichiers que Java lui passe. Le même nom désigne ainsi le même
/// fichier des deux côtés. `None` pour ce que [`check_relative_path`] refuse (R-531), ou pour une
/// référence qui ne désigne aucun fichier (`.`).
#[must_use]
pub fn normalize_reference(path: &str) -> Option<String> {
    check_relative_path(path).ok()?;
    let segments: Vec<&str> = path
        .split('/')
        .filter(|segment| !segment.is_empty() && *segment != ".")
        .collect();
    (!segments.is_empty()).then(|| segments.join("/"))
}

/// Matériau tel que la source le décrit, traduit en DM-05 (ADR-122 §3).
///
/// Les images sont **désignées**, jamais décodées (R-532) : un slot de `desc`
/// est l'index d'une entrée de [`ImportedAsset::textures`], où l'image est
/// embarquée telle quelle ou référencée par son chemin.
#[derive(Debug, Clone, PartialEq)]
pub struct ImportedMaterial {
    /// Nom donné par l'auteur ; vide s'il n'en a pas.
    pub name: String,
    /// Le matériau, tel que la section `MATL` le portera.
    pub desc: MaterialDesc,
}

impl ImportedMaterial {
    /// Le matériau porte une normal map utilisable.
    ///
    /// C'est elle qui décide si C-23 génère des tangentes (étape 3). Une carte
    /// refusée n'est pas utilisable : elle n'en demande pas.
    #[must_use]
    pub const fn has_normal_map(&self) -> bool {
        self.desc.normal_tex != NO_TEXTURE
    }
}

/// Ce qu'une source produit, avant optimisation.
#[derive(Debug, Default, Clone, PartialEq)]
pub struct ImportedAsset {
    /// Hiérarchie, en ordre topologique.
    pub nodes: Vec<NodeDesc>,
    /// Nom de chaque node, dans l'ordre des nodes ; vide s'il n'en a pas.
    ///
    /// C'est le nom dont `name_hash` est l'empreinte, et celui qu'écrit la
    /// section `NODE` (ADR-110). Il se distingue de `names`, qui sert à la
    /// règle d'unicité de C-22 : un node sans nom n'y figure pas, puisqu'il n'a
    /// rien à rendre unique.
    pub node_names: Vec<String>,
    /// Meshes.
    pub meshes: Vec<MeshDesc>,
    /// Sommets, au format canonique.
    pub vertices: Vec<Vertex>,
    /// Indices.
    pub indices: Vec<u32>,
    /// Coordonnées de texture **avant** normalisation, dans l'ordre des
    /// sommets. C'est sur elles que porte R-142.
    pub raw_uvs: Vec<[f32; 2]>,
    /// Normales **absentes de la source**, dans l'ordre des sommets.
    ///
    /// Un sommet marqué porte la normale `[0; 4]` ; C-22 ne la lui reproche pas
    /// et C-23 la génère depuis la géométrie (étape 2). Le marqueur est ce qui
    /// sépare « l'auteur n'a rien dit », que l'optimizer comble, de « l'auteur a
    /// écrit une normale nulle », que le validateur refuse : sans lui, les deux
    /// se confondent dans la même valeur.
    pub missing_normals: Vec<bool>,
    /// Tangentes **écrites par la source**, dans l'ordre des sommets ; vide si
    /// aucune.
    ///
    /// C-23 ne génère des tangentes que là où la source n'en porte pas : une
    /// tangente écrite l'a été pour la normal map qui l'accompagne, et la
    /// recalculer pourrait la contredire.
    pub authored_tangents: Vec<bool>,
    /// Les cibles de forme de la source (R-1261, ADR-247) ; vide si elle n'en a pas.
    pub morphs: MorphPool,
    /// La ligne de chaque sommet dans `morphs`, dans l'ordre des sommets ; vide sans cible.
    pub morph_rows: Vec<u32>,
    /// Matériaux. Chaque mesh en désigne un par son index : un mesh sans
    /// matériau dans la source reçoit le matériau par défaut, ajouté ici.
    pub materials: Vec<ImportedMaterial>,
    /// Textures désignées par les matériaux : une entrée par couple (image,
    /// échantillonneur), écrite telle quelle dans la section `TEXR`.
    pub textures: TextureTable,
    /// Textures refusées, dans l'ordre où elles ont été rencontrées ; leurs
    /// slots sont restés vides.
    pub texture_refusals: Vec<TextureRefusal>,
    /// Ce que DM-05 ne peut pas porter, et que l'import a donc laissé de côté :
    /// extension sans champ, projection de texture différente de celle de
    /// l'albedo, répétition en miroir, bibliothèque de matériaux illisible…
    /// À journaliser une fois (ADR-122 §3) : rien n'est perdu en silence.
    pub material_warnings: Vec<String>,
    /// Colliders (DM-06), produits par C-32 après l'optimisation.
    ///
    /// Vide à la sortie d'import : les colliders sont générés une fois les
    /// bornes de mesh connues (`crate::collider`). Un node les référence par
    /// l'index de son champ `collider`.
    pub colliders: Vec<ColliderDesc>,
    /// Requêtes de collider issues des extras des nodes `role=collider` (R-620,
    /// priorité 1), lues à l'import et consommées par C-32 après l'optimisation.
    pub collider_requests: Vec<ColliderRequest>,
    /// Pool des points d'enveloppe convexe, référencé par les formes `ConvexHull`
    /// (`points_offset`/`points_count`). Rempli avec les colliders (`crate::collider`),
    /// sérialisé dans la section `PHYS` à la suite des colliders.
    pub hull_points: Vec<[f32; 3]>,
    /// Pool des formes filles de compound, référencé par les formes `Compound`
    /// (`children_offset`/`children_count`). Rempli avec les colliders, sérialisé
    /// dans `PHYS` après les points d'enveloppe.
    pub compound_children: Vec<ColliderDesc>,
    /// Noms déclarés par la source, par catégorie.
    pub names: Vec<(&'static str, String)>,
    /// Squelette (DM-10) : les skins glTF fusionnés par node, vide sans skin.
    pub bones: Vec<BoneDesc>,
    /// Animations, pistes et clés (DM-10), telles que la section `ANIM` les porte.
    pub animations: AnimationTable,
    /// Ce que chaque node déclare de la déformation (PARTIE 8.2), dans l'ordre des nodes ; vide si la source
    /// n'annote rien (OBJ, STL), ce qui vaut « rien de déclaré » pour chacun. Consommé par C-28.
    pub deform_notes: Vec<DeformNotes>,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn t680_le_filet_retient_une_panique_et_en_garde_le_message() {
        // Le filet est éprouvé par son mécanisme et non par une entrée connue,
        // et c'est délibéré : chaque panique d'analyseur qu'on découvre finit
        // par recevoir un contrôle préalable, si bien qu'aucune entrée ne reste
        // longtemps un déclencheur. Un test qui dépendrait de l'une d'elles
        // cesserait de vérifier le filet le jour où elle serait corrigée —
        // exactement le jour où il faudrait qu'il tienne encore.
        let retenu = catch_parser_panic(SourceFormat::Gltf, || -> Result<(), ImportError> {
            panic!("analyseur tiers hors de lui")
        })
        .unwrap_err();

        match &retenu {
            ImportError::ParserPanicked { format, detail } => {
                assert_eq!(*format, SourceFormat::Gltf);
                // Le message est repris tel quel : c'est lui qui nomme la
                // bibliothèque et la ligne, donc ce qui permet de rapporter le
                // défaut en amont.
                assert!(detail.contains("hors de lui"), "{detail}");
            }
            autre => panic!("panique non retenue : {autre:?}"),
        }
        assert_eq!(retenu.code(), -3050, "code de l'ANNEXE A.1");
    }

    #[test]
    fn t680_le_filet_laisse_passer_ce_qui_ne_panique_pas() {
        // La réciproque : un filet qui transformerait aussi les retours
        // ordinaires ne serait plus un filet mais un tamis.
        assert_eq!(
            catch_parser_panic(SourceFormat::Obj, || Ok(42)).expect("succès attendu"),
            42
        );
        let refus = catch_parser_panic(SourceFormat::Obj, || -> Result<(), ImportError> {
            Err(ImportError::ExternalPath("../ailleurs".to_owned()))
        })
        .unwrap_err();
        assert!(matches!(refus, ImportError::ExternalPath(_)), "{refus:?}");
    }

    #[test]
    fn t220_les_extensions_sont_reconnues_quelle_que_soit_la_casse() {
        assert_eq!(SourceFormat::from_extension("glb"), Some(SourceFormat::Glb));
        assert_eq!(SourceFormat::from_extension("GLB"), Some(SourceFormat::Glb));
        assert_eq!(
            SourceFormat::from_extension("gltf"),
            Some(SourceFormat::Gltf)
        );
        assert_eq!(SourceFormat::from_extension("Obj"), Some(SourceFormat::Obj));
        assert_eq!(SourceFormat::from_extension("stl"), Some(SourceFormat::Stl));
        assert_eq!(SourceFormat::from_extension("fbx"), None);
        assert_eq!(SourceFormat::from_extension(""), None);

        assert_eq!(
            SourceFormat::from_path(Path::new("models/voiture.GLB")),
            Some(SourceFormat::Glb)
        );
        assert_eq!(SourceFormat::from_path(Path::new("sans_extension")), None);
    }

    #[test]
    fn t221_une_source_trop_volumineuse_est_refusee_avant_lecture() {
        // R-533 : refuser après avoir lu quatre gigaoctets ne protège de rien.
        let limits = ImportLimits::new(1024);
        assert!(limits.check_size(SourceFormat::Stl, 1024).is_ok());

        let refus = limits.check_size(SourceFormat::Stl, 1025).unwrap_err();
        assert_eq!(refus.code(), -3005);
        assert!(matches!(refus, ImportError::SourceTooLarge { .. }));
    }

    #[test]
    fn t222_un_chemin_sortant_est_refuse() {
        // R-531 : ce n'est pas une erreur de l'auteur, c'est une tentative.
        for chemin in [
            "../secret.png",
            "textures/../../secret.png",
            "/etc/passwd",
            "C:/Windows/system32/config",
            "textures\\..\\secret.png",
            "",
        ] {
            let refus =
                check_relative_path(chemin).unwrap_err_or_else(|| panic!("{chemin} accepté"));
            assert_eq!(refus.code(), -3002, "{chemin}");
        }
    }

    #[test]
    fn t222_un_chemin_relatif_normal_est_admis() {
        for chemin in [
            "texture.png",
            "textures/carrosserie.png",
            "./textures/carrosserie.png",
        ] {
            assert!(check_relative_path(chemin).is_ok(), "{chemin} refusé");
        }
    }

    #[test]
    fn r830_une_reference_voisine_a_une_seule_forme_normale() {
        for (reference, normale) in [
            ("cube.mtl", "cube.mtl"),
            ("./cube.mtl", "cube.mtl"),
            ("tex//cube.bin", "tex/cube.bin"),
            ("./tex/./cube.bin", "tex/cube.bin"),
            ("tex/", "tex"),
        ] {
            assert_eq!(
                normalize_reference(reference).as_deref(),
                Some(normale),
                "{reference}"
            );
        }
        // Ce que R-531 refuse, et une référence qui ne désigne aucun fichier.
        for refusee in [
            "../secret.bin",
            "/etc/passwd",
            "C:/x.bin",
            "a\\b.bin",
            "",
            ".",
            "./",
        ] {
            assert_eq!(normalize_reference(refusee), None, "{refusee}");
        }
    }

    /// Petit confort de lecture pour les tests ci-dessus.
    trait UnwrapErrOr {
        fn unwrap_err_or_else(self, fallback: impl FnOnce() -> ImportError) -> ImportError;
    }

    impl UnwrapErrOr for Result<(), ImportError> {
        fn unwrap_err_or_else(self, fallback: impl FnOnce() -> ImportError) -> ImportError {
            match self {
                Ok(()) => fallback(),
                Err(error) => error,
            }
        }
    }
}
