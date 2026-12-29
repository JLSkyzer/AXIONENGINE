//! Ce que le validateur examine.

use ax_model::dm::animation::{AnimationDesc, BoneDesc, TrackDesc};
use ax_model::dm::geometry::{MeshDesc, Vertex};
use ax_model::dm::integrity::{
    DeformRegionDesc, HullBindingDesc, SeamNodeDesc, StructuralLinkDesc,
};
use ax_model::dm::material::MaterialDesc;
use ax_model::dm::physics::ColliderDesc;
use ax_model::dm::scene::{NodeDesc, PartDesc};

/// Asset compilé, tel qu'il se présente à la validation.
///
/// Ce sont des **vues** : le validateur ne possède rien et ne copie rien. Il
/// est appelé deux fois sur la même donnée — à la compilation puis au
/// chargement (R-540) — et la seconde fois sur des tranches lues en place dans
/// un fichier A3D, qu'il serait absurde de dupliquer pour les relire.
#[derive(Debug, Default, Clone, Copy)]
pub struct AssetView<'a> {
    /// Hiérarchie de nodes, en ordre topologique.
    pub nodes: &'a [NodeDesc],
    /// Meshes.
    pub meshes: &'a [MeshDesc],
    /// Sommets de l'asset, tous meshes confondus.
    pub vertices: &'a [Vertex],
    /// Indices de l'asset, tous meshes confondus.
    pub indices: &'a [u32],
    /// Colliders.
    pub colliders: &'a [ColliderDesc],
    /// Parts.
    pub parts: &'a [PartDesc],
    /// Régions de déformation.
    pub regions: &'a [DeformRegionDesc],
    /// Liaisons structurelles.
    pub links: &'a [StructuralLinkDesc],
    /// Bitsets d'ancrage des régions, concaténés.
    pub anchor_masks: &'a [u8],
    /// Ordre topologique du réseau structurel, une entrée par part ; vide si l'asset n'en porte pas (C-28).
    pub part_order: &'a [u16],
    /// Liaisons des points d'enveloppe aux lattices, groupées par région (C-28).
    pub hull_bindings: &'a [HullBindingDesc],
    /// Nœuds de couture des régions d'un pavage, triés (C-28).
    pub seams: &'a [SeamNodeDesc],
    /// Plafond de régions de cet asset : celui que la compilation a pris (`deformation.max_regions`, R-190) ; `None` : le défaut
    /// de [`ax_model::dm::limits::MAX_REGIONS`]. Une règle de compilation, que ni `DEFM` ni aucun format ne fige (ADR-234 D8).
    pub max_regions: Option<usize>,
    /// Les régions de cette vue sont celles de la compilation de déformation : le rang de région de chaque sommet se juge
    /// contre elles. Faux quand la vue ne porte pas `DEFM` (un chargement qui ne l'a pas décodé).
    pub deformation_compiled: bool,
    /// Os du squelette (DM-10), vide si l'asset n'en porte pas.
    pub bones: &'a [BoneDesc],
    /// Matériaux (DM-05) ; `None` si l'asset n'en porte pas de table.
    ///
    /// L'absence n'est pas une table vide : c'est un asset antérieur à
    /// ADR-122, ou chargé sans `MATL`, dont chaque mesh reçoit le matériau par
    /// défaut. Ses index de matériau ne désignent alors rien, et ne sont pas
    /// contrôlés. Une table, même vide, les fait contrôler tous.
    pub materials: Option<&'a [MaterialDesc]>,
    /// Nombre de textures, entrées de `TEXR`.
    pub texture_count: usize,
    /// Animations (DM-10).
    pub animations: &'a [AnimationDesc],
    /// Pistes de toutes les animations.
    pub tracks: &'a [TrackDesc],
    /// Clés de toutes les pistes, `f32` (ADR-155 D2).
    pub keys: &'a [f32],
    /// Noms de l'asset, par catégorie, pour la vérification d'unicité.
    pub names: &'a [NamedEntry<'a>],
    /// Les colliders sont portés par un body dynamique.
    ///
    /// R-160 n'interdit `TriMesh` et `Heightfield` que là ; sur un body
    /// statique — la géométrie du monde — ce sont les formes normales.
    pub dynamic_body: bool,
    /// Sommets dont la normale est absente de la source, dans l'ordre des
    /// sommets ; vide si aucun.
    ///
    /// N'existe qu'à la compilation, entre C-21 et C-23 : une normale absente y
    /// est attendue, et C-23 la génère. Au chargement, la vue est vide et toute
    /// normale nulle est une violation.
    pub missing_normals: &'a [bool],
}

/// Un nom déclaré par l'asset, avec sa catégorie.
///
/// Les noms sont uniques **par catégorie** : un node et une part peuvent
/// s'appeler pareil, deux parts non.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NamedEntry<'a> {
    /// Catégorie : `"node"`, `"part"`, `"région"`, `"socket"`…
    pub category: &'static str,
    /// Nom, tel que l'auteur l'a écrit.
    pub name: &'a str,
}

impl<'a> NamedEntry<'a> {
    /// Compose une entrée nommée.
    #[must_use]
    pub const fn new(category: &'static str, name: &'a str) -> Self {
        Self { category, name }
    }
}
