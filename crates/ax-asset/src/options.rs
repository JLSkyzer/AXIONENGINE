//! Options de compilation : le `<modèle>.axion.json` de la PARTIE 6.4 (ADR-135).
//!
//! **Un seul lecteur**, celui-ci, pour le jeu et pour `axion-cli` : le jeu en
//! reçoit le texte par `options_cbor` (IF-06), la CLI le lit sur le disque, et
//! tous deux l'interprètent ici (R-830, R-860). Le tokeniseur est celui de
//! `serde_json`, que la table 32.2 écarte du runtime : écart borné à ce seul
//! lecteur par l'ADR-136 ; tout autre JSON du jeu reste lu côté Java.
//!
//! Le fichier est du JSON strict — clé en double, contenu après la racine, BOM
//! ou UTF-8 invalide refusés —, et chaque clé est connue : une clé inconnue est
//! une faute (`E-7001`), comme `schema` absent ou autre que 1 (`E-7003`). Toutes
//! les fautes sont rendues en un seul refus, chacune à son chemin JSON
//! (`$.lod.ratios[2]`), dans l'ordre du document.
//!
//! Toute option a un défaut (R-870) : sans fichier, la compilation est celle
//! d'aujourd'hui, au bit près. `collision.mode` vaut `none` par défaut (ADR-135
//! point 4). `deformation` et `structure` prennent effet avec C-28 (ADR-234) ; seul
//! `deformation.default_material`, que la definition porte, reste signalé sans effet.

use crate::collider::ColliderMode;
use crate::optimize::{LodOptions, MAX_LOD_LEVELS};
use ax_model::dm::integrity::LinkKind;
use core::fmt;
use serde::de::{self, Deserialize, Deserializer, MapAccess, SeqAccess, Visitor};

/// Version du format d'options que ce lecteur comprend.
pub const OPTIONS_SCHEMA: u64 = 1;

/// Code de l'ANNEXE A.1 d'une option invalide (comme une definition, R-580).
pub const E_INVALID_OPTION: i32 = -7001;

/// Code de l'ANNEXE A.1 d'un `schema` absent ou inconnu (comme R-1780).
pub const E_UNKNOWN_SCHEMA: i32 = -7003;

/// Plus grand nombre d'enveloppes d'une décomposition convexe (R-551).
pub const MAX_HULLS: u32 = crate::collider::DECOMP_MAX_HULLS;

/// Plus petite `collision.resolution`, en voxels de la grille de la décomposition
/// (ADR-147) : le minimum de V-HACD.
pub const MIN_RESOLUTION: u32 = 10_000;

/// Plus grande `collision.resolution`, en voxels (ADR-147) : au-delà, la mémoire et la
/// durée de la décomposition croissent sans gain de fidélité qui le justifie.
pub const MAX_RESOLUTION: u32 = 1_000_000;

/// `collision.resolution` par défaut, en voxels (ADR-147) : celle de V-HACD et de
/// l'exemple du cahier des charges.
pub const DEFAULT_RESOLUTION: u32 = 100_000;

/// Plus grande taille de texture admise (R-570).
pub const MAX_TEXTURE_SIZE: u32 = 4096;

/// La plus petite échelle qu'une definition ajoute à celle de l'asset (ADR-188 D6).
pub const DEFINITION_SCALE_MIN: f32 = 0.1;

/// La plus grande (ADR-188 D6).
pub const DEFINITION_SCALE_MAX: f32 = 10.0;

/// Axe vertical de la source (R-871).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum UpAxis {
    /// Y en haut, la convention du moteur (R-461).
    #[default]
    Y,
    /// Z en haut, celle des exports Blender : rotation de −90° autour de X.
    Z,
}

/// Génération des normales (C-23, étape 2).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum NormalsMode {
    /// Seules les normales absentes de la source sont générées.
    #[default]
    IfMissing,
    /// Toutes les normales sont recalculées, celles de l'auteur comprises.
    Always,
}

/// Bloc `collision`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CollisionOptions {
    /// Génération automatique de C-32, quand ni les extras ni la definition ne
    /// fournissent de collider ; `None` par défaut.
    pub mode: ColliderMode,
    /// Enveloppes au plus d'une décomposition convexe (R-551).
    pub max_hulls: u32,
    /// Voxels de la grille d'une décomposition convexe, de [`MIN_RESOLUTION`] à
    /// [`MAX_RESOLUTION`] (ADR-147).
    pub resolution: u32,
}

impl CollisionOptions {
    /// Un mode de génération automatique, aux bornes par défaut.
    #[must_use]
    pub const fn with_mode(mode: ColliderMode) -> Self {
        Self {
            mode,
            max_hulls: MAX_HULLS,
            resolution: DEFAULT_RESOLUTION,
        }
    }
}

/// Bloc `materials` : le matériau d'une source qui n'en porte aucun.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MaterialDefaults {
    /// Rugosité, dans `[0, 1]`.
    pub roughness: f32,
    /// Métal, dans `[0, 1]`.
    pub metallic: f32,
}

/// Bloc `deformation` (PARTIE 6.4, C-28, ADR-234).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformOptions {
    /// Compile-t-on la déformation ? Vrai par défaut : R-591 veut un asset brut déformable.
    pub enabled: bool,
    /// Génère-t-on des régions pour ce que l'auteur n'a pas déclaré ?
    pub auto_regions: bool,
    /// Maille cible d'un lattice, en mètres ; `None` : `max(4 × épaisseur, 0,10 m)` (5.21).
    pub target_cell_size: Option<f32>,
    /// Résolution maximale d'un lattice par axe, de 2 à 16.
    pub max_resolution: [u32; 3],
    /// Distance, en mètres, sur laquelle le poids de déformation monte de 0 à 1 depuis une face ancrée.
    pub rigid_margin: f32,
    /// Ancre-t-on les faces soudées à une part voisine ?
    pub anchor_borders: bool,
    /// Nombre maximal de régions d'un asset : R-190 (32) par défaut, 254 au plus (un octet par sommet, ADR-234 D8).
    pub max_regions: u32,
    /// Épaisseur d'une région volumique, en mètres.
    pub sheet_thickness: f32,
    /// Triangles que la découpe des pièces déformables à la maille du champ peut ajouter, tout l'asset confondu ; 0 : aucune
    /// découpe, un creux ne se voit que là où le modèle a des sommets (ADR-234 D11).
    pub max_added_triangles: u32,
}

impl DeformOptions {
    /// Les défauts : la compilation de déformation est active, et automatique.
    pub const DEFAULT: Self = Self {
        enabled: true,
        auto_regions: true,
        target_cell_size: None,
        max_resolution: [16, 16, 16],
        rigid_margin: 0.05,
        anchor_borders: true,
        max_regions: 32,
        sheet_thickness: 0.002,
        max_added_triangles: 40_000,
    };
}

/// Bloc `structure` (PARTIE 6.4, C-28, ADR-234).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct StructureOptions {
    /// Génère-t-on les liaisons non déclarées ?
    pub auto_links: bool,
    /// Nature des liaisons générées.
    pub default_link: LinkKind,
    /// Écart maximal, en mètres, entre deux parts pour qu'elles se rejoignent (`struct.max_gap`, 15.1bis).
    pub max_gap: f32,
    /// Aire de liaison maximale, en m² (`struct.max_link_area`, 15.1bis).
    pub max_link_area: f32,
    /// Énergie de rupture surfacique du matériau des liaisons générées, en J/m².
    pub fracture_energy: f32,
    /// Contrainte de rupture du matériau des liaisons générées, en Pa.
    pub fracture_strength: f32,
    /// Rapport du cisaillement à la traction (5.21, étape 11).
    pub shear_ratio: f32,
}

impl StructureOptions {
    /// Les défauts : l'acier générique de MATERIALS.md, sans nom de mod ni de véhicule.
    pub const DEFAULT: Self = Self {
        auto_links: true,
        default_link: LinkKind::Weld,
        max_gap: 0.05,
        max_link_area: 4.0,
        fracture_energy: 9.3e4,
        fracture_strength: 4.0e8,
        shear_ratio: 0.6,
    };
}

/// D'où viennent les options d'un asset (ADR-135, point 5).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum OptionsOrigin {
    /// Aucune source : les défauts de R-870.
    #[default]
    Defaults,
    /// Le `<modèle>.axion.json` voisin de la source, ou celui que la CLI désigne.
    File,
    /// Le bloc `axion` des `extras` racine d'un glTF.
    GltfExtras,
}

/// Les options de compilation d'un asset (PARTIE 6.4) : celles que la
/// compilation applique, `deformation` et `structure` comprises (C-28, ADR-234).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AssetOptions {
    /// Échelle uniforme de l'asset entier.
    pub scale: f32,
    /// L'échelle qu'une definition ajoute à celle de l'asset (ADR-188 D6) : un facteur de plus, de 0,1 à 10, que le moteur
    /// pose lui-même dans le texte des options — jamais l'auteur de l'asset — et qui se compose avec `scale` par produit.
    /// Il suit l'asset d'où qu'il tire ses options : un bloc `axion` des `extras` glTF ne l'écarte pas.
    pub definition_scale: f32,
    /// Axe vertical de la source.
    pub up_axis: UpAxis,
    /// Génération des tangentes (C-23, étape 3).
    pub generate_tangents: bool,
    /// Génération des normales.
    pub generate_normals: NormalsMode,
    /// Niveaux de détail.
    pub lod: LodOptions,
    /// Génération automatique de colliders.
    pub collision: CollisionOptions,
    /// Matériau par défaut.
    pub materials: MaterialDefaults,
    /// Déformation : régions, poids, ancrages (C-28).
    pub deformation: DeformOptions,
    /// Structure : liaisons générées (C-28, 15.1bis).
    pub structure: StructureOptions,
    /// Sections compressées.
    pub compress: bool,
    /// Taille de texture au-delà de laquelle une texture embarquée est signalée.
    pub max_texture_size: u32,
    /// D'où elles viennent : un fichier l'emporte sur le bloc des extras d'un glTF.
    pub origin: OptionsOrigin,
}

impl Default for AssetOptions {
    fn default() -> Self {
        Self::DEFAULT
    }
}

impl AssetOptions {
    /// Les défauts de R-870 : ceux de la compilation d'aujourd'hui.
    pub const DEFAULT: Self = Self {
        scale: 1.0,
        definition_scale: 1.0,
        up_axis: UpAxis::Y,
        generate_tangents: true,
        generate_normals: NormalsMode::IfMissing,
        lod: LodOptions::DEFAULT,
        collision: CollisionOptions::with_mode(ColliderMode::None),
        materials: MaterialDefaults {
            roughness: crate::import::DEFAULT_ROUGHNESS,
            metallic: crate::import::DEFAULT_METALLIC,
        },
        deformation: DeformOptions::DEFAULT,
        structure: StructureOptions::DEFAULT,
        compress: true,
        max_texture_size: 2048,
        origin: OptionsOrigin::Defaults,
    };

    /// Les défauts, avec un mode de génération automatique de colliders.
    #[must_use]
    pub const fn with_collider_mode(mode: ColliderMode) -> Self {
        let mut options = Self::DEFAULT;
        options.collision.mode = mode;
        options
    }
}

/// Un fichier d'options lu : ses valeurs, et ce qu'il faut en dire à l'auteur.
#[derive(Debug, Clone, PartialEq)]
pub struct ParsedOptions {
    /// Les options, défauts compris pour ce que le fichier ne dit pas.
    pub options: AssetOptions,
    /// Avertissements : options validées mais sans effet aujourd'hui.
    pub warnings: Vec<String>,
}

/// Une faute d'un fichier d'options, à son chemin JSON.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OptionFault {
    /// Code de l'ANNEXE A.1 ([`E_INVALID_OPTION`] ou [`E_UNKNOWN_SCHEMA`]).
    pub code: i32,
    /// Chemin JSON, `$` pour la racine.
    pub path: String,
    /// Ce qui ne va pas.
    pub message: String,
}

/// Un fichier d'options refusé : toutes ses fautes, dans l'ordre du document.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OptionsError {
    /// Les fautes ; jamais vide.
    pub faults: Vec<OptionFault>,
}

impl OptionsError {
    fn single(code: i32, path: &str, message: impl Into<String>) -> Self {
        Self {
            faults: vec![OptionFault {
                code,
                path: path.to_owned(),
                message: message.into(),
            }],
        }
    }

    /// Code de l'ANNEXE A.1 : celui de la première faute.
    #[must_use]
    pub fn code(&self) -> i32 {
        self.faults
            .first()
            .map_or(E_INVALID_OPTION, |fault| fault.code)
    }
}

impl fmt::Display for OptionsError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        for (rank, fault) in self.faults.iter().enumerate() {
            if rank > 0 {
                formatter.write_str(" ; ")?;
            }
            write!(
                formatter,
                "E-{} {} : {}",
                -fault.code, fault.path, fault.message
            )?;
        }
        Ok(())
    }
}

impl std::error::Error for OptionsError {}

/// Lit un fichier d'options à partir de ses octets.
///
/// # Errors
///
/// [`OptionsError`] si les octets ne sont pas de l'UTF-8, si le texte n'est pas
/// du JSON strict, ou si une option est inconnue ou invalide.
pub fn parse_bytes(bytes: &[u8]) -> Result<ParsedOptions, OptionsError> {
    let text = core::str::from_utf8(bytes).map_err(|_| {
        OptionsError::single(E_INVALID_OPTION, "$", "texte qui n'est pas de l'UTF-8")
    })?;
    parse(text)
}

/// Lit un fichier d'options.
///
/// # Errors
///
/// [`OptionsError`] si le texte n'est pas du JSON strict, ou si une option est
/// inconnue ou invalide.
pub fn parse(text: &str) -> Result<ParsedOptions, OptionsError> {
    parse_from(text, OptionsOrigin::File, "$")
}

/// Lit le bloc `axion` des `extras` racine d'un glTF, tel que [`gltf_root_block`]
/// l'a extrait : les mêmes règles qu'un fichier, ses fautes situées sous
/// `$.extras.axion`.
///
/// # Errors
///
/// [`OptionsError`] comme [`parse`].
pub fn parse_gltf_block(text: &str) -> Result<ParsedOptions, OptionsError> {
    parse_from(text, OptionsOrigin::GltfExtras, "$.extras.axion")
}

/// Vrai si le texte ne porte que `schema` et `definition_scale`, et le second.
fn carries_only_definition_scale(value: &Json) -> bool {
    let Json::Object(entries) = value else {
        return false;
    };
    entries.iter().any(|(key, _)| key == "definition_scale")
        && entries
            .iter()
            .all(|(key, _)| key == "schema" || key == "definition_scale")
}

fn parse_from(
    text: &str,
    origin: OptionsOrigin,
    root: &str,
) -> Result<ParsedOptions, OptionsError> {
    if text.starts_with('\u{feff}') {
        return Err(OptionsError::single(
            E_INVALID_OPTION,
            root,
            "marque d'ordre des octets (BOM) en tête : JSON strict attendu",
        ));
    }
    let value: Json = serde_json::from_str(text).map_err(|error| {
        OptionsError::single(E_INVALID_OPTION, root, format!("JSON invalide : {error}"))
    })?;
    let mut reader = Reader::default();
    let mut options = reader.root(&value);
    options.origin = origin;
    // Un texte qui ne porte que la version et l'échelle d'une definition ne dit rien de l'asset : les `extras` d'un glTF
    // gardent la parole (ADR-188 D6).
    if origin == OptionsOrigin::File && carries_only_definition_scale(&value) {
        options.origin = OptionsOrigin::Defaults;
    }
    if reader.faults.is_empty() {
        Ok(ParsedOptions {
            options,
            warnings: reader.warnings,
        })
    } else {
        let mut faults = reader.faults;
        if root != "$" {
            for fault in &mut faults {
                fault.path = fault.path.replacen('$', root, 1);
            }
        }
        Err(OptionsError { faults })
    }
}

/// Le texte du bloc `axion` des `extras` racine d'un glTF, s'il y en a un
/// (PARTIE 6.4).
///
/// Les `extras` servent aussi à d'autres outils : seul le membre `axion` est lu,
/// le reste n'est pas jugé (R-911). Des extras qui ne sont pas un objet n'en
/// portent pas ; un membre `axion` en double est refusé.
///
/// # Errors
///
/// [`OptionsError`] si les extras ne sont pas du JSON, ou portent deux membres
/// `axion`.
pub fn gltf_root_block(extras: &str) -> Result<Option<String>, OptionsError> {
    serde_json::from_str::<RootExtras>(extras)
        .map(|extras| extras.0)
        .map_err(|error| {
            OptionsError::single(
                E_INVALID_OPTION,
                "$.extras",
                format!("extras illisibles : {error}"),
            )
        })
}

/// Le membre `axion` d'extras glTF, brut.
struct RootExtras(Option<String>);

impl<'de> Deserialize<'de> for RootExtras {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        deserializer.deserialize_any(RootExtrasVisitor)
    }
}

struct RootExtrasVisitor;

impl<'de> Visitor<'de> for RootExtrasVisitor {
    type Value = RootExtras;

    fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str("les extras d'un glTF")
    }

    fn visit_unit<E>(self) -> Result<RootExtras, E> {
        Ok(RootExtras(None))
    }

    fn visit_bool<E>(self, _: bool) -> Result<RootExtras, E> {
        Ok(RootExtras(None))
    }

    fn visit_i64<E>(self, _: i64) -> Result<RootExtras, E> {
        Ok(RootExtras(None))
    }

    fn visit_u64<E>(self, _: u64) -> Result<RootExtras, E> {
        Ok(RootExtras(None))
    }

    fn visit_f64<E>(self, _: f64) -> Result<RootExtras, E> {
        Ok(RootExtras(None))
    }

    fn visit_str<E>(self, _: &str) -> Result<RootExtras, E> {
        Ok(RootExtras(None))
    }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<RootExtras, A::Error> {
        while seq.next_element::<de::IgnoredAny>()?.is_some() {}
        Ok(RootExtras(None))
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<RootExtras, A::Error> {
        let mut block = None;
        while let Some(key) = map.next_key::<String>()? {
            if key == "axion" {
                let raw = map.next_value::<Box<serde_json::value::RawValue>>()?;
                if block.replace(raw.get().to_owned()).is_some() {
                    return Err(de::Error::custom("membre « axion » en double"));
                }
            } else {
                map.next_value::<de::IgnoredAny>()?;
            }
        }
        Ok(RootExtras(block))
    }
}

/// Une valeur JSON lue strictement : une clé en double est refusée, ce que
/// `serde_json::Value` laisserait passer en gardant la dernière.
#[derive(Debug, Clone, PartialEq)]
enum Json {
    Null,
    Bool(bool),
    Number(f64),
    String(String),
    Array(Vec<Json>),
    Object(Vec<(String, Json)>),
}

impl Json {
    fn kind(&self) -> &'static str {
        match self {
            Json::Null => "null",
            Json::Bool(_) => "un booléen",
            Json::Number(_) => "un nombre",
            Json::String(_) => "une chaîne",
            Json::Array(_) => "un tableau",
            Json::Object(_) => "un objet",
        }
    }
}

impl<'de> Deserialize<'de> for Json {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        deserializer.deserialize_any(JsonVisitor)
    }
}

struct JsonVisitor;

impl<'de> Visitor<'de> for JsonVisitor {
    type Value = Json;

    fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str("une valeur JSON")
    }

    fn visit_unit<E>(self) -> Result<Json, E> {
        Ok(Json::Null)
    }

    fn visit_bool<E>(self, value: bool) -> Result<Json, E> {
        Ok(Json::Bool(value))
    }

    fn visit_i64<E>(self, value: i64) -> Result<Json, E> {
        Ok(Json::Number(value as f64))
    }

    fn visit_u64<E>(self, value: u64) -> Result<Json, E> {
        Ok(Json::Number(value as f64))
    }

    fn visit_f64<E>(self, value: f64) -> Result<Json, E> {
        Ok(Json::Number(value))
    }

    fn visit_str<E>(self, value: &str) -> Result<Json, E> {
        Ok(Json::String(value.to_owned()))
    }

    fn visit_string<E>(self, value: String) -> Result<Json, E> {
        Ok(Json::String(value))
    }

    fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Json, A::Error> {
        let mut items = Vec::new();
        while let Some(item) = seq.next_element::<Json>()? {
            items.push(item);
        }
        Ok(Json::Array(items))
    }

    fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Json, A::Error> {
        let mut entries: Vec<(String, Json)> = Vec::new();
        while let Some(key) = map.next_key::<String>()? {
            if entries.iter().any(|(seen, _)| *seen == key) {
                return Err(de::Error::custom(format!("clé « {key} » en double")));
            }
            let value = map.next_value::<Json>()?;
            entries.push((key, value));
        }
        Ok(Json::Object(entries))
    }
}

/// Parcours du document : valeurs lues, fautes et avertissements recueillis.
#[derive(Default)]
struct Reader {
    faults: Vec<OptionFault>,
    warnings: Vec<String>,
}

impl Reader {
    fn fault(&mut self, path: &str, message: impl Into<String>) {
        self.faults.push(OptionFault {
            code: E_INVALID_OPTION,
            path: path.to_owned(),
            message: message.into(),
        });
    }

    fn unknown(&mut self, path: &str, admitted: &[&str]) {
        self.fault(
            path,
            format!("clé inconnue ; admises : {}", admitted.join(", ")),
        );
    }

    fn object<'a>(&mut self, value: &'a Json, path: &str) -> Option<&'a [(String, Json)]> {
        match value {
            Json::Object(entries) => Some(entries),
            other => {
                self.fault(path, format!("un objet attendu, {} trouvé", other.kind()));
                None
            }
        }
    }

    fn boolean(&mut self, value: &Json, path: &str) -> Option<bool> {
        match value {
            Json::Bool(value) => Some(*value),
            other => {
                self.fault(path, format!("un booléen attendu, {} trouvé", other.kind()));
                None
            }
        }
    }

    fn text<'a>(&mut self, value: &'a Json, path: &str) -> Option<&'a str> {
        match value {
            Json::String(value) => Some(value),
            other => {
                self.fault(
                    path,
                    format!("une chaîne attendue, {} trouvé", other.kind()),
                );
                None
            }
        }
    }

    /// Un nombre fini dans `[min, max]`, rendu en `f32`.
    fn number(&mut self, value: &Json, path: &str, min: f64, max: f64) -> Option<f32> {
        match value {
            Json::Number(number) if number.is_finite() && *number >= min && *number <= max => {
                Some(*number as f32)
            }
            Json::Number(number) => {
                self.fault(path, format!("{number} hors de [{min}, {max}]"));
                None
            }
            other => {
                self.fault(path, format!("un nombre attendu, {} trouvé", other.kind()));
                None
            }
        }
    }

    /// Un nombre strictement positif qui reste positif et fini en `f32`.
    fn positive(&mut self, value: &Json, path: &str) -> Option<f32> {
        match value {
            Json::Number(number) if *number > 0.0 && *number <= f64::from(f32::MAX) => {
                let narrowed = *number as f32;
                if narrowed > 0.0 {
                    Some(narrowed)
                } else {
                    self.fault(path, format!("{number} : trop petit pour un f32"));
                    None
                }
            }
            Json::Number(number) => {
                self.fault(path, format!("{number} : strictement positif attendu"));
                None
            }
            other => {
                self.fault(path, format!("un nombre attendu, {} trouvé", other.kind()));
                None
            }
        }
    }

    /// Un entier dans `[min, max]`.
    fn integer(&mut self, value: &Json, path: &str, min: u32, max: u32) -> Option<u32> {
        match value {
            Json::Number(number)
                if number.fract() == 0.0
                    && *number >= f64::from(min)
                    && *number <= f64::from(max) =>
            {
                Some(*number as u32)
            }
            Json::Number(number) => {
                self.fault(path, format!("{number} : entier de {min} à {max} attendu"));
                None
            }
            other => {
                self.fault(path, format!("un entier attendu, {} trouvé", other.kind()));
                None
            }
        }
    }

    fn root(&mut self, value: &Json) -> AssetOptions {
        let mut options = AssetOptions::default();
        let Some(entries) = self.object(value, "$") else {
            return options;
        };
        const KEYS: [&str; 13] = [
            "schema",
            "scale",
            "definition_scale",
            "up_axis",
            "generate_tangents",
            "generate_normals",
            "lod",
            "collision",
            "deformation",
            "structure",
            "materials",
            "compress",
            "max_texture_size",
        ];
        if !entries.iter().any(|(key, _)| key == "schema") {
            self.faults.push(OptionFault {
                code: E_UNKNOWN_SCHEMA,
                path: "$.schema".to_owned(),
                message: format!("absent ; la version {OPTIONS_SCHEMA} est attendue"),
            });
        }
        for (key, value) in entries {
            let path = format!("$.{key}");
            match key.as_str() {
                "schema" => self.schema(value, &path),
                "scale" => {
                    if let Some(scale) = self.positive(value, &path) {
                        options.scale = scale;
                    }
                }
                "definition_scale" => {
                    if let Some(scale) = self.positive(value, &path) {
                        if (DEFINITION_SCALE_MIN..=DEFINITION_SCALE_MAX).contains(&scale) {
                            options.definition_scale = scale;
                        } else {
                            self.fault(
                                &path,
                                format!(
                                    "{scale} : de {DEFINITION_SCALE_MIN} à {DEFINITION_SCALE_MAX} attendu"
                                ),
                            );
                        }
                    }
                }
                "up_axis" => match self.text(value, &path) {
                    Some("y") => options.up_axis = UpAxis::Y,
                    Some("z") => options.up_axis = UpAxis::Z,
                    Some(other) => self.fault(&path, format!("« {other} » ; admis : y, z")),
                    None => {}
                },
                "generate_tangents" => {
                    if let Some(flag) = self.boolean(value, &path) {
                        options.generate_tangents = flag;
                    }
                }
                "generate_normals" => match self.text(value, &path) {
                    Some("if_missing") => options.generate_normals = NormalsMode::IfMissing,
                    Some("always") => options.generate_normals = NormalsMode::Always,
                    Some(other) => {
                        self.fault(&path, format!("« {other} » ; admis : if_missing, always"));
                    }
                    None => {}
                },
                "lod" => self.lod(value, &path, &mut options.lod),
                "collision" => self.collision(value, &path, &mut options.collision),
                "deformation" => self.deformation(value, &path, &mut options.deformation),
                "structure" => self.structure(value, &path, &mut options.structure),
                "materials" => self.materials(value, &path, &mut options.materials),
                "compress" => {
                    if let Some(flag) = self.boolean(value, &path) {
                        options.compress = flag;
                    }
                }
                "max_texture_size" => {
                    if let Some(size) = self.integer(value, &path, 1, MAX_TEXTURE_SIZE) {
                        options.max_texture_size = size;
                    }
                }
                _ => self.unknown(&path, &KEYS),
            }
        }
        options
    }

    fn schema(&mut self, value: &Json, path: &str) {
        let found = match value {
            Json::Number(number) if *number == OPTIONS_SCHEMA as f64 => return,
            Json::Number(number) => number.to_string(),
            other => other.kind().to_owned(),
        };
        self.faults.push(OptionFault {
            code: E_UNKNOWN_SCHEMA,
            path: path.to_owned(),
            message: format!(
                "version inconnue ({found}) ; seule la version {OPTIONS_SCHEMA} est lue"
            ),
        });
    }

    fn lod(&mut self, value: &Json, path: &str, lod: &mut LodOptions) {
        const KEYS: [&str; 3] = ["enabled", "ratios", "error_target"];
        let Some(entries) = self.object(value, path) else {
            return;
        };
        for (key, value) in entries {
            let path = format!("{path}.{key}");
            match key.as_str() {
                "enabled" => {
                    if let Some(flag) = self.boolean(value, &path) {
                        lod.enabled = flag;
                    }
                }
                "ratios" => self.ratios(value, &path, lod),
                "error_target" => {
                    if let Some(target) = self.number(value, &path, 0.0, f64::from(f32::MAX)) {
                        lod.error_target = target;
                    }
                }
                _ => self.unknown(&path, &KEYS),
            }
        }
    }

    /// De 1 à [`MAX_LOD_LEVELS`] ratios dans `]0, 1]`, non croissants, le premier
    /// à 1 : le LOD 0 est la source.
    fn ratios(&mut self, value: &Json, path: &str, lod: &mut LodOptions) {
        let Json::Array(items) = value else {
            self.fault(path, format!("un tableau attendu, {} trouvé", value.kind()));
            return;
        };
        if items.is_empty() || items.len() > MAX_LOD_LEVELS {
            self.fault(
                path,
                format!(
                    "de 1 à {MAX_LOD_LEVELS} ratios attendus, {} trouvés",
                    items.len()
                ),
            );
            return;
        }
        let faults = self.faults.len();
        let mut ratios = [0.0f32; MAX_LOD_LEVELS];
        for (index, item) in items.iter().enumerate() {
            let item_path = format!("{path}[{index}]");
            if let Some(ratio) = self.positive(item, &item_path) {
                if ratio > 1.0 {
                    self.fault(&item_path, format!("{ratio} hors de ]0, 1]"));
                } else if index == 0 && ratio != 1.0 {
                    self.fault(&item_path, "le premier ratio est celui du LOD 0 : 1");
                } else if index > 0 && ratio > ratios[index - 1] {
                    self.fault(
                        &item_path,
                        "les ratios ne croissent pas d'un niveau au suivant",
                    );
                }
                ratios[index] = ratio;
            }
        }
        if self.faults.len() == faults {
            lod.levels = items.len() as u8;
            lod.ratios = ratios;
        }
    }

    fn collision(&mut self, value: &Json, path: &str, collision: &mut CollisionOptions) {
        const KEYS: [&str; 3] = ["mode", "max_hulls", "resolution"];
        let Some(entries) = self.object(value, path) else {
            return;
        };
        for (key, value) in entries {
            let path = format!("{path}.{key}");
            match key.as_str() {
                "mode" => {
                    if let Some(mode) = self.text(value, &path) {
                        match collider_mode(mode) {
                            Some(parsed) => collision.mode = parsed,
                            None => self.fault(
                                &path,
                                format!(
                                    "« {mode} » ; admis : none, auto_box, auto_sphere, \
                                     auto_capsule, auto_convex, auto_compound"
                                ),
                            ),
                        }
                    }
                }
                "max_hulls" => {
                    if let Some(hulls) = self.integer(value, &path, 1, MAX_HULLS) {
                        collision.max_hulls = hulls;
                    }
                }
                "resolution" => {
                    if let Some(resolution) =
                        self.integer(value, &path, MIN_RESOLUTION, MAX_RESOLUTION)
                    {
                        collision.resolution = resolution;
                    }
                }
                _ => self.unknown(&path, &KEYS),
            }
        }
    }

    fn materials(&mut self, value: &Json, path: &str, materials: &mut MaterialDefaults) {
        const KEYS: [&str; 2] = ["default_roughness", "default_metallic"];
        let Some(entries) = self.object(value, path) else {
            return;
        };
        for (key, value) in entries {
            let path = format!("{path}.{key}");
            match key.as_str() {
                "default_roughness" => {
                    if let Some(roughness) = self.number(value, &path, 0.0, 1.0) {
                        materials.roughness = roughness;
                    }
                }
                "default_metallic" => {
                    if let Some(metallic) = self.number(value, &path, 0.0, 1.0) {
                        materials.metallic = metallic;
                    }
                }
                _ => self.unknown(&path, &KEYS),
            }
        }
    }

    fn deformation(&mut self, value: &Json, path: &str, options: &mut DeformOptions) {
        const KEYS: [&str; 10] = [
            "enabled",
            "auto_regions",
            "target_cell_size",
            "max_resolution",
            "default_material",
            "rigid_margin",
            "anchor_borders",
            "max_regions",
            "sheet_thickness",
            "max_added_triangles",
        ];
        let Some(entries) = self.object(value, path) else {
            return;
        };
        for (key, value) in entries {
            let path = format!("{path}.{key}");
            match key.as_str() {
                "enabled" => {
                    if let Some(flag) = self.boolean(value, &path) {
                        options.enabled = flag;
                    }
                }
                "auto_regions" => {
                    if let Some(flag) = self.boolean(value, &path) {
                        options.auto_regions = flag;
                    }
                }
                "anchor_borders" => {
                    if let Some(flag) = self.boolean(value, &path) {
                        options.anchor_borders = flag;
                    }
                }
                "target_cell_size" => {
                    if let Some(size) = self.positive(value, &path) {
                        options.target_cell_size = Some(size);
                    }
                }
                "rigid_margin" => {
                    if let Some(margin) = self.number(value, &path, 0.0, f64::from(f32::MAX)) {
                        options.rigid_margin = margin;
                    }
                }
                "sheet_thickness" => {
                    if let Some(thickness) = self.positive(value, &path) {
                        options.sheet_thickness = thickness;
                    }
                }
                "max_regions" => {
                    if let Some(count) = self.integer(
                        value,
                        &path,
                        1,
                        ax_model::dm::integrity::REGIONS_FORMAT_MAX as u32,
                    ) {
                        options.max_regions = count;
                    }
                }
                "max_added_triangles" => {
                    if let Some(count) = self.integer(
                        value,
                        &path,
                        0,
                        (ax_model::dm::limits::MAX_INDICES / 3) as u32,
                    ) {
                        options.max_added_triangles = count;
                    }
                }
                "max_resolution" => self.max_resolution(value, &path, &mut options.max_resolution),
                "default_material" => {
                    if let Some(material) = self.text(value, &path) {
                        if is_resource_id(material) {
                            // Le matériau physique d'une région est celui de la part dans la definition (ADR-234 D5) :
                            // l'asset compilé ne voit pas le registre.
                            self.warnings.push(format!(
                                "{path} : validée, sans effet à la compilation ; la definition porte le \
                                 matériau physique des parts"
                            ));
                        } else {
                            self.fault(
                                &path,
                                format!("« {material} » : identifiant espace:chemin attendu"),
                            );
                        }
                    }
                }
                _ => self.unknown(&path, &KEYS),
            }
        }
    }

    fn max_resolution(&mut self, value: &Json, path: &str, resolution: &mut [u32; 3]) {
        let Json::Array(items) = value else {
            self.fault(
                path,
                format!(
                    "un tableau de trois entiers attendu, {} trouvé",
                    value.kind()
                ),
            );
            return;
        };
        if items.len() != 3 {
            self.fault(
                path,
                format!("trois entiers attendus, {} trouvés", items.len()),
            );
            return;
        }
        let faults = self.faults.len();
        let mut parsed = [0u32; 3];
        for (index, item) in items.iter().enumerate() {
            if let Some(value) = self.integer(item, &format!("{path}[{index}]"), 1, u32::MAX) {
                parsed[index] = value;
            }
        }
        if self.faults.len() == faults {
            *resolution = parsed;
        }
    }

    fn structure(&mut self, value: &Json, path: &str, options: &mut StructureOptions) {
        const KEYS: [&str; 4] = ["auto_links", "default_link", "max_gap", "max_link_area"];
        let Some(entries) = self.object(value, path) else {
            return;
        };
        for (key, value) in entries {
            let path = format!("{path}.{key}");
            match key.as_str() {
                "auto_links" => {
                    if let Some(flag) = self.boolean(value, &path) {
                        options.auto_links = flag;
                    }
                }
                "default_link" => {
                    if let Some(link) = self.text(value, &path) {
                        match crate::import::link_kind(link) {
                            Some(kind) if is_snake_case(link) => options.default_link = kind,
                            _ => self.fault(
                                &path,
                                format!(
                                    "« {link} » ; admis : weld, bolt, hinge, glue, organic, snap"
                                ),
                            ),
                        }
                    }
                }
                "max_gap" => {
                    if let Some(gap) = self.number(value, &path, 0.0, 512.0) {
                        options.max_gap = gap;
                    }
                }
                "max_link_area" => {
                    if let Some(area) = self.positive(value, &path) {
                        options.max_link_area = area;
                    }
                }
                _ => self.unknown(&path, &KEYS),
            }
        }
    }
}

/// Le mode de génération automatique de C-32 d'un nom, `none` compris. `convex`
/// n'en est pas : c'est une forme que l'auteur déclare sur un node.
fn collider_mode(name: &str) -> Option<ColliderMode> {
    match name {
        "none" => Some(ColliderMode::None),
        "auto_box" => Some(ColliderMode::AutoBox),
        "auto_sphere" => Some(ColliderMode::AutoSphere),
        "auto_capsule" => Some(ColliderMode::AutoCapsule),
        "auto_convex" => Some(ColliderMode::AutoConvex),
        "auto_compound" => Some(ColliderMode::Compound),
        _ => None,
    }
}

/// `[a-z0-9_]+`, sans tiret bas en tête ni en fin.
fn is_snake_case(text: &str) -> bool {
    !text.is_empty()
        && !text.starts_with('_')
        && !text.ends_with('_')
        && text
            .bytes()
            .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b'_')
}

/// `espace:chemin`, aux caractères d'un `ResourceLocation` de Minecraft.
fn is_resource_id(text: &str) -> bool {
    let Some((namespace, path)) = text.split_once(':') else {
        return false;
    };
    let allowed = |byte: u8, extra: &[u8]| {
        byte.is_ascii_lowercase()
            || byte.is_ascii_digit()
            || b"_.-".contains(&byte)
            || extra.contains(&byte)
    };
    !namespace.is_empty()
        && !path.is_empty()
        && namespace.bytes().all(|byte| allowed(byte, b""))
        && path.bytes().all(|byte| allowed(byte, b"/"))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// L'exemple de la PARTIE 6.4, tel quel.
    const EXEMPLE_6_4: &str = r#"{
  "schema": 1,
  "scale": 1.0, "up_axis": "y",
  "generate_tangents": true, "generate_normals": "if_missing",
  "lod": { "enabled": true, "ratios": [1.0, 0.5, 0.25, 0.1], "error_target": 0.02 },
  "collision": { "mode": "auto_convex", "max_hulls": 24, "resolution": 100000 },
  "deformation": {
    "enabled": true,
    "auto_regions": true,
    "target_cell_size": 0.12,
    "max_resolution": [12, 8, 12],
    "default_material": "axion:steel",
    "rigid_margin": 0.05,
    "anchor_borders": true
  },
  "structure": { "auto_links": true, "default_link": "weld" },
  "materials": { "default_roughness": 0.6, "default_metallic": 0.0 },
  "compress": true, "max_texture_size": 2048
}"#;

    fn fautes(text: &str) -> Vec<(i32, String)> {
        parse(text)
            .expect_err("refus attendu")
            .faults
            .into_iter()
            .map(|fault| (fault.code, fault.path))
            .collect()
    }

    #[test]
    fn options_les_defauts_sont_ceux_de_la_compilation_d_aujourd_hui() {
        let options = AssetOptions::default();
        assert_eq!(options.lod, LodOptions::DEFAULT);
        assert_eq!(
            options.collision.mode,
            ColliderMode::None,
            "ADR-135 point 4"
        );
        assert_eq!(options.collision.max_hulls, MAX_HULLS);
        assert_eq!(options.scale, 1.0);
        assert_eq!(options.up_axis, UpAxis::Y);
        assert!(options.compress && options.generate_tangents);
        // Un fichier qui ne dit que sa version rend exactement les défauts.
        let lu = parse(r#"{ "schema": 1 }"#).unwrap();
        assert_eq!(
            lu.options,
            AssetOptions {
                origin: OptionsOrigin::File,
                ..options
            }
        );
        assert!(lu.warnings.is_empty());
    }

    #[test]
    fn options_l_exemple_de_la_partie_6_4_se_lit() {
        let lu = parse(EXEMPLE_6_4).expect("l'exemple du cahier des charges est valide");
        assert_eq!(lu.options.collision.mode, ColliderMode::AutoConvex);
        assert_eq!(lu.options.collision.max_hulls, 24);
        assert_eq!(lu.options.collision.resolution, 100_000);
        assert_eq!(lu.options.lod, LodOptions::DEFAULT);
        // Les blocs `deformation` et `structure` sont effectifs (C-28) ; seul `default_material`, que la definition porte,
        // est signalé sans effet.
        assert_eq!(lu.warnings.len(), 1, "{:?}", lu.warnings);
        assert!(
            lu.warnings[0].contains("default_material"),
            "{:?}",
            lu.warnings
        );
        assert_eq!(lu.options.deformation.target_cell_size, Some(0.12));
        assert_eq!(lu.options.deformation.max_resolution, [12, 8, 12]);
        assert_eq!(lu.options.structure.default_link, LinkKind::Weld);
    }

    #[test]
    fn options_les_options_de_deformation_et_de_structure_se_lisent() {
        let lu = parse(
            r#"{ "schema": 1,
                 "deformation": { "enabled": false, "auto_regions": false, "anchor_borders": false,
                                  "target_cell_size": 0.5, "rigid_margin": 0.1, "sheet_thickness": 0.004,
                                  "max_regions": 100, "max_resolution": [8, 8, 4],
                                  "max_added_triangles": 0 },
                 "structure": { "auto_links": false, "default_link": "bolt",
                                "max_gap": 0.2, "max_link_area": 2.5 } }"#,
        )
        .unwrap();
        let d = lu.options.deformation;
        assert!(!d.enabled && !d.auto_regions && !d.anchor_borders);
        assert_eq!(d.target_cell_size, Some(0.5));
        assert_eq!(d.rigid_margin, 0.1);
        assert_eq!(d.sheet_thickness, 0.004);
        assert_eq!(d.max_regions, 100);
        assert_eq!(d.max_resolution, [8, 8, 4]);
        assert_eq!(d.max_added_triangles, 0);
        let st = lu.options.structure;
        assert!(!st.auto_links);
        assert_eq!(st.default_link, LinkKind::Bolt);
        assert_eq!(st.max_gap, 0.2);
        assert_eq!(st.max_link_area, 2.5);
        assert!(lu.warnings.is_empty(), "{:?}", lu.warnings);
    }

    #[test]
    fn options_max_regions_se_tient_entre_1_et_la_borne_du_format() {
        // R-190 est un défaut (32), la borne du format est 254 : `Vertex.region` tient sur un octet, 255 = aucune.
        assert_eq!(AssetOptions::DEFAULT.deformation.max_regions, 32);
        for bon in [1, 32, 254] {
            let lu = parse(&format!(
                r#"{{ "schema": 1, "deformation": {{ "max_regions": {bon} }} }}"#
            ))
            .expect("dans la plage");
            assert_eq!(lu.options.deformation.max_regions, bon);
        }
        for mauvais in [0, 255, 1000] {
            let refus = parse(&format!(
                r#"{{ "schema": 1, "deformation": {{ "max_regions": {mauvais} }} }}"#
            ))
            .expect_err("hors de la plage");
            assert_eq!(refus.faults[0].path, "$.deformation.max_regions");
        }
    }

    #[test]
    fn options_la_resolution_se_tient_dans_sa_plage() {
        // ADR-147 : un nombre de voxels, de 10 000 à 1 000 000 ; hors de la plage, une faute.
        let lue = |voxels: u64| {
            parse(&format!(
                r#"{{ "schema": 1, "collision": {{ "mode": "auto_convex", "resolution": {voxels} }} }}"#
            ))
        };
        for voxels in [MIN_RESOLUTION, DEFAULT_RESOLUTION, MAX_RESOLUTION] {
            let lu = lue(u64::from(voxels)).expect("dans la plage");
            assert_eq!(lu.options.collision.resolution, voxels);
            assert!(lu.warnings.is_empty(), "{:?}", lu.warnings);
        }
        for voxels in [u64::from(MIN_RESOLUTION) - 1, u64::from(MAX_RESOLUTION) + 1] {
            let refus = lue(voxels).expect_err("hors de la plage");
            assert_eq!(refus.code(), E_INVALID_OPTION);
            assert_eq!(refus.faults[0].path, "$.collision.resolution", "{refus}");
        }
        let defaut = parse(r#"{ "schema": 1, "collision": { "mode": "auto_convex" } }"#).unwrap();
        assert_eq!(defaut.options.collision.resolution, DEFAULT_RESOLUTION);
    }

    #[test]
    fn options_les_valeurs_donnees_remplacent_les_defauts() {
        let lu = parse(
            r#"{ "schema": 1, "scale": 0.5, "up_axis": "z", "generate_normals": "always",
                 "generate_tangents": false, "compress": false, "max_texture_size": 512,
                 "lod": { "ratios": [1, 0.3] },
                 "materials": { "default_roughness": 0.2, "default_metallic": 1 } }"#,
        )
        .unwrap();
        let options = lu.options;
        assert_eq!(options.scale, 0.5);
        assert_eq!(options.up_axis, UpAxis::Z);
        assert_eq!(options.generate_normals, NormalsMode::Always);
        assert!(!options.generate_tangents && !options.compress);
        assert_eq!(options.max_texture_size, 512);
        assert_eq!(options.lod.levels, 2);
        assert_eq!(&options.lod.ratios[..2], &[1.0, 0.3]);
        assert_eq!(options.materials.roughness, 0.2);
        assert_eq!(options.materials.metallic, 1.0);
    }

    #[test]
    fn options_schema_absent_ou_inconnu_est_refuse() {
        assert_eq!(
            fautes("{}"),
            vec![(E_UNKNOWN_SCHEMA, "$.schema".to_owned())]
        );
        assert_eq!(
            fautes(r#"{ "schema": 2 }"#),
            vec![(E_UNKNOWN_SCHEMA, "$.schema".to_owned())]
        );
        assert_eq!(
            fautes(r#"{ "schema": "1" }"#),
            vec![(E_UNKNOWN_SCHEMA, "$.schema".to_owned())]
        );
    }

    #[test]
    fn options_une_cle_inconnue_est_refusee_a_son_chemin() {
        assert_eq!(
            fautes(r#"{ "schema": 1, "scal": 2 }"#),
            vec![(E_INVALID_OPTION, "$.scal".to_owned())]
        );
        assert_eq!(
            fautes(r#"{ "schema": 1, "lod": { "ratio": [1] } }"#),
            vec![(E_INVALID_OPTION, "$.lod.ratio".to_owned())]
        );
    }

    #[test]
    fn options_toutes_les_fautes_sont_rendues_dans_l_ordre_du_document() {
        assert_eq!(
            fautes(
                r#"{ "schema": 1, "scale": -1, "up_axis": "x",
                     "lod": { "ratios": [1, 0.5, 0.75] },
                     "collision": { "mode": "auto_cube", "max_hulls": 33 },
                     "materials": { "default_roughness": 1.5 },
                     "max_texture_size": 8192 }"#
            ),
            vec![
                (E_INVALID_OPTION, "$.scale".to_owned()),
                (E_INVALID_OPTION, "$.up_axis".to_owned()),
                (E_INVALID_OPTION, "$.lod.ratios[2]".to_owned()),
                (E_INVALID_OPTION, "$.collision.mode".to_owned()),
                (E_INVALID_OPTION, "$.collision.max_hulls".to_owned()),
                (E_INVALID_OPTION, "$.materials.default_roughness".to_owned()),
                (E_INVALID_OPTION, "$.max_texture_size".to_owned()),
            ]
        );
    }

    #[test]
    fn options_le_json_est_lu_strictement() {
        for (texte, cas) in [
            (
                r#"{ "schema": 1, "scale": 1, "scale": 2 }"#,
                "clé en double",
            ),
            (r#"{ "schema": 1 } { }"#, "contenu après la racine"),
            ("\u{feff}{ \"schema\": 1 }", "BOM"),
            (r#"{ "schema": 1, }"#, "virgule finale"),
            (r#"{ schema: 1 }"#, "clé sans guillemets"),
            ("[1, 2]", "racine qui n'est pas un objet"),
        ] {
            assert!(parse(texte).is_err(), "{cas} accepté");
        }
        assert!(
            parse_bytes(&[b'{', 0xff, b'}']).is_err(),
            "UTF-8 invalide accepté"
        );
    }

    #[test]
    fn options_les_options_des_systemes_a_venir_sont_validees() {
        assert_eq!(
            fautes(
                r#"{ "schema": 1,
                     "deformation": { "default_material": "acier", "max_resolution": [12, 0, 12] },
                     "structure": { "default_link": "Soudure" } }"#
            ),
            vec![
                (
                    E_INVALID_OPTION,
                    "$.deformation.default_material".to_owned()
                ),
                (
                    E_INVALID_OPTION,
                    "$.deformation.max_resolution[1]".to_owned()
                ),
                (E_INVALID_OPTION, "$.structure.default_link".to_owned()),
            ]
        );
    }

    #[test]
    fn adr188_definition_scale_se_lit_et_laisse_la_parole_aux_extras() {
        // Le moteur ne pose que la version et le facteur : l'asset garde ses extras.
        let seule = parse(r#"{ "schema": 1, "definition_scale": 0.5 }"#).unwrap();
        assert_eq!(seule.options.definition_scale, 0.5);
        assert_eq!(seule.options.scale, 1.0);
        assert_eq!(seule.options.origin, OptionsOrigin::Defaults);
        // Avec une option d'auteur, c'est un fichier, qui l'emporte comme avant.
        let fichier = parse(r#"{ "schema": 1, "scale": 2, "definition_scale": 0.5 }"#).unwrap();
        assert_eq!(fichier.options.scale, 2.0);
        assert_eq!(fichier.options.definition_scale, 0.5);
        assert_eq!(fichier.options.origin, OptionsOrigin::File);
        // Sans le facteur, un fichier qui ne dit que sa version reste un fichier.
        assert_eq!(
            parse(r#"{ "schema": 1 }"#).unwrap().options.origin,
            OptionsOrigin::File
        );
    }

    #[test]
    fn adr188_definition_scale_refuse_ce_qui_sort_de_0_1_a_10() {
        for texte in [
            r#"{ "schema": 1, "definition_scale": 0.05 }"#,
            r#"{ "schema": 1, "definition_scale": 11 }"#,
            r#"{ "schema": 1, "definition_scale": 0 }"#,
            r#"{ "schema": 1, "definition_scale": "1" }"#,
        ] {
            let refus = parse(texte).unwrap_err();
            assert_eq!(refus.faults[0].path, "$.definition_scale", "{texte}");
        }
        assert!(parse(r#"{ "schema": 1, "definition_scale": 0.1 }"#).is_ok());
        assert!(parse(r#"{ "schema": 1, "definition_scale": 10 }"#).is_ok());
    }

    #[test]
    fn options_le_bloc_axion_des_extras_gltf_se_lit_comme_un_fichier() {
        let bloc = gltf_root_block(
            r#"{ "blender": { "version": 4 }, "axion": { "schema": 1, "scale": 2 } }"#,
        )
        .unwrap()
        .expect("bloc présent");
        let lu = parse_gltf_block(&bloc).unwrap();
        assert_eq!(lu.options.scale, 2.0);
        assert_eq!(lu.options.origin, OptionsOrigin::GltfExtras);
        // Ses fautes se situent dans les extras.
        let refus = parse_gltf_block(r#"{ "schema": 1, "scal": 2 }"#).unwrap_err();
        assert_eq!(refus.faults[0].path, "$.extras.axion.scal");
    }

    #[test]
    fn options_des_extras_sans_bloc_axion_n_en_donnent_pas() {
        for extras in [r#"{ "blender": 1 }"#, "[1, 2]", r#""texte""#, "3", "null"] {
            assert_eq!(gltf_root_block(extras).unwrap(), None, "{extras}");
        }
        assert!(gltf_root_block(r#"{ "axion": {}, "axion": {} }"#).is_err());
    }

    #[test]
    fn options_le_refus_se_lit_avec_ses_codes() {
        let refus = parse(r#"{ "schema": 1, "scal": 2 }"#).unwrap_err();
        assert_eq!(refus.code(), E_INVALID_OPTION);
        assert!(
            refus
                .to_string()
                .starts_with("E-7001 $.scal : clé inconnue"),
            "{refus}"
        );
    }
}
