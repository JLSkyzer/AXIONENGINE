//! C-74 — `axion-cli`, l'outil en ligne de commande d'AXION.
//!
//! La CLI **partage exactement** le code du jeu (R-830) : `compile` appelle
//! [`ax_asset::compile::compile`], `inspect` relit un conteneur par
//! [`ax_asset::a3d::A3dFile`]. Aucun chemin parallèle, aucune divergence
//! possible entre ce que produit l'outil et ce que produit le moteur.
//!
//! # Ce que porte cette bibliothèque
//!
//! Tout ce qui se teste sans toucher au disque : l'analyse des arguments, la
//! compilation d'octets en octets, la description d'un conteneur. Le binaire
//! ([`crate::main`]) n'ajoute que la lecture et l'écriture des fichiers, et la
//! résolution des références voisines d'une source.
//!
//! # Sous-commandes
//!
//! `compile`, `inspect`, `diff`, `validate`, `lod` et `bench-asset` sont celles
//! que la chaîne d'assets (C-21..C-24) permet ; `deform` applique des impacts par le champ du jeu (C-42).
//! `replay` rejouerait un incident que le jeu aurait enregistré (`debug.record_incidents`) : rien ne
//! l'enregistre encore, et elle n'est pas déclarée, plutôt que reconnue et refusée.

mod args;
mod bench_cmd;
mod compile_cmd;
mod deform_cmd;
mod diff_cmd;
mod inspect_cmd;
mod lod_cmd;
mod mannequin_cmd;
mod options_cmd;
mod paths;
mod validate_cmd;

pub use args::{parse, Command, SourceArgs};
pub use bench_cmd::bench_asset;
pub use compile_cmd::{
    asset_id_of, compile_source, max_source_bytes, options, source_hash, summary, CompiledOutput,
};
pub use deform_cmd::{deform, DeformArgs, Deformed, ImpactArgs};
pub use diff_cmd::diff;
pub use inspect_cmd::{inspect, max_compiled_bytes};
pub use lod_cmd::lod;
pub use mannequin_cmd::{mannequin_files, mannequin_report};
pub use options_cmd::{
    describe_options, is_options_file, read_options, sibling_options_path, validate_options,
    OPTIONS_SUFFIX,
};
pub use paths::sibling_path;
pub use validate_cmd::{validate_container, validate_source};

use ax_asset::a3d::A3dError;
use ax_asset::compile::CompileError;
use ax_asset::options::OptionsError;
use ax_scene::SceneError;
use core::fmt;

/// Nom du programme, tel qu'il apparaît dans l'aide.
pub const PROGRAM: &str = "axion-cli";

/// Texte d'aide, listant les sous-commandes disponibles.
pub const USAGE: &str = "\
axion-cli — outil de la chaîne d'assets AXION (C-74)

USAGE :
    axion-cli compile <source> -o <sortie.a3d> [--static-body] [--options <fichier>]
    axion-cli inspect <fichier.a3d>
    axion-cli diff <a.a3d> <b.a3d>
    axion-cli validate <fichier.a3d | source | fichier.axion.json>
                       [--static-body] [--options <fichier>]
    axion-cli lod <fichier.a3d> --ratios 1,0.5,0.25
    axion-cli bench-asset <source> [--static-body] [--options <fichier>]
    axion-cli deform <fichier.a3d> --impact x,y,z --energy J --normal x,y,z
                     [--radius m] [--stress Pa] [--impact …]… [--res nx,ny,nz]
                     [--thickness m] [--max-disp m] [--tear] -o <sortie.obj>
    axion-cli mannequin [<dossier>] [--force]
    axion-cli help

COMMANDES :
    compile   Compile une source (.glb .gltf .obj .stl) en conteneur A3D,
              par le même pipeline que le jeu (R-830).
    inspect   Décrit un conteneur A3D : en-tête, sections, table des nodes.
    diff      Compare deux conteneurs A3D : en-tête, puis chaque section,
              décompressée et décodée.
    validate  Juge un fichier comme le jeu : un .a3d par son chargement, une
              source par sa compilation puis le chargement du résultat, un
              .axion.json par le lecteur d'options. Rien n'est écrit.
    lod       Montre les LOD que porte un conteneur, puis ceux que la
              compilation produirait aux ratios donnés (LOD 0 compris).
    bench-asset
              Mesure la compilation d'une source par le harnais (B-09) :
              centiles sur plusieurs exécutions. Mesure locale, non publiable.
    deform    Applique une suite d'impacts à un asset par le champ de déformation du
              jeu, l'exporte en OBJ et donne l'empreinte du champ (R-830).
              Chaque --impact ouvre un choc, au point donné dans l'espace de
              l'asset ; --energy (joules qui vont à la déformation), --normal
              (sortante), --radius (indenteur, 0.05 m) et --stress (pression
              d'indentation du matériau) le règlent, et valent pour les suivants.
              Les régions sont celles que la compilation a écrites, en acier
              générique. --res (12,8,12 nœuds), --thickness (0.001 m) ou --max-disp
              (moitié de la plus petite dimension) les remplacent par une seule
              région sur l'asset entier. --tear laisse la tôle se déchirer.
    mannequin Écrit le mannequin du joueur de Minecraft, aux vraies cotes, en GLB :
              joueur_large.glb et joueur_fin.glb, avec leurs poses debout,
              accroupi et assis (ADR-177 D2). Dans <dossier> (« mannequin » par
              défaut) ; refuse d'écraser sans --force.
    help      Affiche cette aide.

OPTIONS DE COMPILATION (PARTIE 6.4) :
    Comme le jeu, compile, validate et bench-asset lisent le <source>.axion.json
    voisin de la source s'il existe ; --options en désigne un autre.

La commande replay viendra avec l'enregistrement des incidents dans le jeu.";

/// Ce qui empêche une commande d'aboutir.
#[derive(Debug, Clone, PartialEq)]
pub enum CliError {
    /// Les arguments ne forment pas une commande valide.
    Usage(String),
    /// Une source d'extension inconnue.
    UnsupportedFormat(String),
    /// La compilation a refusé la source (C-21..C-24).
    Compile(CompileError),
    /// La lecture d'un conteneur a échoué (C-24).
    Container(A3dError),
    /// La hiérarchie d'un conteneur ne se pose pas au repos (C-30).
    Scene(SceneError),
    /// Un fichier d'options est refusé (PARTIE 6.4, ADR-135).
    Options(OptionsError),
    /// Une entrée-sortie a échoué, avec le chemin en cause.
    Io {
        /// Fichier concerné.
        path: String,
        /// Message du système.
        detail: String,
    },
}

impl CliError {
    /// Code de sortie du processus : `0` en succès, `2` pour un mésusage,
    /// `1` pour tout échec de traitement.
    ///
    /// Un mésusage se distingue d'une erreur de traitement : le premier se
    /// corrige en relisant la ligne de commande, le second en corrigeant la
    /// source ou le fichier.
    #[must_use]
    pub fn exit_code(&self) -> i32 {
        match self {
            CliError::Usage(_) => 2,
            _ => 1,
        }
    }
}

impl fmt::Display for CliError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CliError::Usage(message) => write!(formatter, "{message}"),
            CliError::UnsupportedFormat(extension) => write!(
                formatter,
                "extension « {extension} » inconnue : .glb, .gltf, .obj ou .stl attendus"
            ),
            CliError::Compile(error) => write!(formatter, "compilation : {error}"),
            CliError::Container(error) => write!(formatter, "conteneur : {error}"),
            CliError::Scene(error) => write!(formatter, "hiérarchie : {error}"),
            CliError::Options(error) => write!(formatter, "options : {error}"),
            CliError::Io { path, detail } => write!(formatter, "{path} : {detail}"),
        }
    }
}

impl std::error::Error for CliError {}
