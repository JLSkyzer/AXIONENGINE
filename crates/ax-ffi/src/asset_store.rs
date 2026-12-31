//! Assets chargés par le natif (IF-06, ADR-119).
//!
//! §4.10 : Rust possède les assets compilés ; Java n'en détient qu'un handle
//! (DM-01) et les vues que lui prêtent les tampons. Chaque asset chargé occupe un
//! slot dont la génération avance à la libération (R-110) : un handle rendu ne
//! désigne plus rien — jamais l'asset qui a pris sa place.
//!
//! Le décodage ([`decode_render_asset`]) est une fonction pure : la frontière
//! l'appelle **hors** du verrou de session, sur une copie du conteneur, pour
//! qu'un gros asset ne fige pas le cycle de simulation.

use core::fmt;
use core::mem::size_of;

use crate::animation::AnimatedAsset;
use crate::definition::AssetView;
use ax_asset::a3d::{
    decode_animations, decode_bones, decode_colliders, decode_deform, decode_geometry,
    decode_structure, A3dError, A3dFile, A3dLimits, AnimationTable, DecodedGeometry, SectionMask,
    SectionTag, TextureTable,
};
use ax_asset::load::{decode_sections, render_sections};
use ax_asset::optimize::{LodTable, MAX_LOD_LEVELS};
use ax_deform::CompiledRegions;
use ax_model::dm::animation::BoneDesc;
use ax_model::dm::handle::Handle;
use ax_model::dm::material::{texture_source, TextureDesc};
use ax_model::dm::physics::ColliderDesc;
use ax_model::dm::render::{encode_geometry_transfer, encode_material_transfer};
use ax_model::dm::scene::NodeDesc;
use ax_render_prep::{bounds_of, LocalBounds};
use ax_scene::{rest_draws, SceneError};
use std::sync::Arc;

/// Sections que `axion_asset_load` sait charger : celles du rendu, `NODE` et
/// `GEOM` (ADR-119), `MATL` et `TEXR` (ADR-122) — le décodage est celui
/// d'`ax_asset::load`, que `axion-cli validate` emploie aussi (R-830) —, et
/// celles qu'une definition compile, `PHYS`, `SKEL` et `ANIM` (ADR-156 D3).
#[must_use]
pub fn supported_sections() -> SectionMask {
    render_sections()
        .with(SectionTag::PHYS)
        .with(SectionTag::SKEL)
        .with(SectionTag::ANIM)
}

/// Masque de sections qu'accepte `axion_asset_load`, ou `None`.
///
/// Sont refusés le masque vide — un chargement qui « réussirait » sans rien
/// charger ferait croire le contraire —, un bit hors de [`supported_sections`],
/// et l'une de `MATL` et `TEXR` sans l'autre : les slots des matériaux
/// désignent les entrées de la table des textures, si bien qu'aucune des deux
/// ne se contrôle seule, et des textures que rien ne désigne ne servent à rien.
/// De même, `PHYS` sans `NODE`, et `SKEL` ou `ANIM` sans `PHYS` : une definition
/// se compile contre la hiérarchie de l'asset, et ses os et ses clips ne servent
/// qu'à elle — le rendu lit les siens avec sa géométrie.
#[must_use]
pub fn requested_sections(bits: u32) -> Option<SectionMask> {
    if bits == 0 || bits & !supported_sections().bits() != 0 {
        return None;
    }
    let sections = SectionMask::from_bits(bits);
    let physical = sections.contains(SectionTag::PHYS);
    let coherent = sections.contains(SectionTag::MATL) == sections.contains(SectionTag::TEXR)
        && (!physical || sections.contains(SectionTag::NODE))
        && (physical
            || !(sections.contains(SectionTag::SKEL) || sections.contains(SectionTag::ANIM)));
    coherent.then_some(sections)
}

/// Ce qu'une definition compile d'un asset (ADR-156 D3) : sa hiérarchie, ses colliders, ses os et
/// sa section `ANIM` telle qu'il la porte. Partagé : la compilation le lit hors du verrou de
/// session.
#[derive(Debug, Clone, PartialEq)]
pub struct DefinitionSections {
    nodes: Vec<NodeDesc>,
    colliders: Vec<ColliderDesc>,
    points: Vec<[f32; 3]>,
    children: Vec<ColliderDesc>,
    anim: Option<Vec<u8>>,
    bones: Vec<BoneDesc>,
    /// Les régions de déformation (`DEFM`), en mètres.
    regions: Option<Arc<CompiledRegions>>,
}

impl DefinitionSections {
    /// La vue que la compilation lit.
    pub(crate) fn view(&self) -> AssetView<'_> {
        AssetView {
            nodes: &self.nodes,
            colliders: &self.colliders,
            points: &self.points,
            children: &self.children,
            anim: self.anim.as_deref(),
            bones: &self.bones,
            regions: self.regions.as_ref(),
        }
    }

    fn resident_bytes(&self) -> usize {
        self.nodes.len() * size_of::<NodeDesc>()
            + (self.colliders.len() + self.children.len()) * size_of::<ColliderDesc>()
            + self.points.len() * size_of::<[f32; 3]>()
            + self.anim.as_ref().map_or(0, Vec::len)
            + self.bones.len() * size_of::<BoneDesc>()
            + self.regions.as_ref().map_or(0, |r| r.resident_bytes())
    }
}

/// Ce qui empêche de charger un asset.
#[derive(Debug, Clone, PartialEq)]
pub enum LoadError {
    /// Le conteneur ou l'une de ses sections est invalide.
    Container(A3dError),
    /// La hiérarchie de l'asset ne se laisse pas propager, ou désigne un mesh
    /// absent.
    Scene(SceneError),
    /// Les octets ne sont pas ceux de l'asset annoncé.
    WrongAsset {
        /// Identifiant demandé par l'appelant.
        expected: u64,
        /// Identifiant porté par l'en-tête du conteneur.
        found: u64,
    },
    /// Un transfert ne se décrit pas sur des dénombrements `u32` — ce que les
    /// plafonds de R-143 et de C-22 rendent impossible pour des sections
    /// décodées.
    TooLarge,
}

impl LoadError {
    /// Code de l'ANNEXE A.1.
    ///
    /// Un conteneur ou une section invalide garde le code de sa cause (`E-3007`,
    /// `E-3008`…), une hiérarchie le sien (`E-3021`, `E-3050`). Des octets qui ne
    /// sont pas ceux de l'asset annoncé sont une faute d'appelant sur la donnée
    /// d'un tampon : `E-2002`.
    #[must_use]
    pub fn code(&self) -> i32 {
        match self {
            LoadError::Container(error) => error.code(),
            LoadError::Scene(error) => error.code(),
            LoadError::WrongAsset { .. } => -2002,
            LoadError::TooLarge => -3007,
        }
    }
}

impl fmt::Display for LoadError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            LoadError::Container(error) => write!(formatter, "conteneur A3D : {error}"),
            LoadError::Scene(error) => write!(formatter, "hiérarchie de l'asset : {error}"),
            LoadError::WrongAsset { expected, found } => write!(
                formatter,
                "le tampon porte l'asset {found:#018x}, pas l'asset {expected:#018x} annoncé"
            ),
            LoadError::TooLarge => formatter.write_str("transfert trop grand pour être décrit"),
        }
    }
}

impl From<A3dError> for LoadError {
    fn from(error: A3dError) -> Self {
        LoadError::Container(error)
    }
}

impl From<SceneError> for LoadError {
    fn from(error: SceneError) -> Self {
        LoadError::Scene(error)
    }
}

/// Un asset chargé, résident dans la session.
///
/// La géométrie est conservée **sous sa forme de transfert** (ADR-119 §3) : les
/// `MeshDesc`, `Vertex` et indices de DM-04 s'y lisent en place, et la remettre à
/// Java ne coûte qu'une copie — sous verrou, c'est ce qui compte. La garder aussi
/// décodée en doublerait la mémoire pour rien. Les matériaux de même (ADR-122
/// §6) ; la table des textures reste celle de `TEXR`, d'où les PNG embarqués
/// partent un par un.
#[derive(Debug, Clone, PartialEq)]
pub struct LoadedAsset {
    asset_id: u64,
    sections: SectionMask,
    transfer: Vec<u8>,
    nodes: Vec<NodeDesc>,
    /// Transfert des matériaux ; vide sans `MATL | TEXR`.
    materials: Vec<u8>,
    /// Table de `TEXR` ; vide sans `MATL | TEXR`.
    textures: TextureTable,
    /// Sphère qui contient l'asset au repos, pour le culling (ADR-154) ; `None` s'il ne
    /// dessine rien.
    bounds: Option<LocalBounds>,
    /// Sphère que le culling teste (ADR-157 D1) : celle du repos, ou, pour un asset animé, celle que
    /// balaient ses clips, pose de repos comprise.
    cull_bounds: Option<LocalBounds>,
    /// Triangles dessinés au repos, au LOD 0.
    triangles: u32,
    /// Niveaux de détail de l'asset (`LODM`, ADR-107) ; 1 sans table, ou si sa table est refusée.
    lod_levels: u8,
    /// Pour chaque dessin au repos, dans l'ordre de la liste au repos, le mesh à dessiner à chaque
    /// niveau (ADR-154, décision de Killian : `RENDER_OUT` porte le mesh de chaque dessin).
    draw_meshes: Vec<[u32; MAX_LOD_LEVELS]>,
    /// Pourquoi la table `LODM` a été refusée, si elle l'a été : l'asset se rend alors au LOD 0.
    lod_refused: Option<String>,
    /// Les clips de l'asset et de quoi en tirer les matrices de ses dessins (ADR-155) ; `None` sans
    /// `ANIM`, ou si sa table est refusée.
    animation: Option<Arc<AnimatedAsset>>,
    /// Pourquoi la table `ANIM` a été refusée, si elle l'a été : l'asset se rend alors au repos.
    anim_refused: Option<String>,
    /// Ce qu'il y a à dire des régions de déformation : table refusée, ou région qu'aucun choc n'atteindra.
    deform_notes: Vec<String>,
    /// Ce qu'une definition compile, si `PHYS` a été chargée (ADR-156 D3).
    definition: Option<Arc<DefinitionSections>>,
}

impl LoadedAsset {
    /// Identifiant de l'asset (DM-01).
    #[must_use]
    pub fn asset_id(&self) -> u64 {
        self.asset_id
    }

    /// Sections demandées au chargement.
    #[must_use]
    pub fn sections(&self) -> SectionMask {
        self.sections
    }

    /// Transfert de géométrie (ADR-119), si `NODE` et `GEOM` ont été chargés.
    ///
    /// Sans les nodes, la géométrie n'a pas de pose : la rendre ferait dessiner
    /// chaque pièce à l'origine.
    #[must_use]
    pub fn geometry_transfer(&self) -> Option<&[u8]> {
        let both =
            self.sections.contains(SectionTag::NODE) && self.sections.contains(SectionTag::GEOM);
        both.then_some(self.transfer.as_slice())
    }

    /// Transfert des matériaux et des textures (ADR-122 §6), si `MATL` et `TEXR`
    /// ont été chargés.
    #[must_use]
    pub fn material_transfer(&self) -> Option<&[u8]> {
        let both =
            self.sections.contains(SectionTag::MATL) && self.sections.contains(SectionTag::TEXR);
        both.then_some(self.materials.as_slice())
    }

    /// Octets PNG de la texture de rang `texture` (ADR-122 §6) ; `None` si le
    /// rang est hors de la table — vide sans `TEXR` — ou si la texture n'est pas
    /// embarquée.
    #[must_use]
    pub fn embedded_texture(&self, texture: u32) -> Option<&[u8]> {
        let index = usize::try_from(texture).ok()?;
        if self.textures.entries.get(index)?.source != texture_source::EMBEDDED {
            return None;
        }
        self.textures.data(index)
    }

    /// Sphère qui contient l'asset au repos ; `None` s'il ne dessine rien (ADR-154).
    #[must_use]
    pub fn render_bounds(&self) -> Option<LocalBounds> {
        self.bounds
    }

    /// Sphère que le culling teste (ADR-157 D1) : la sphère balayée d'un asset animé, la sphère de
    /// repos sinon.
    #[must_use]
    pub fn cull_bounds(&self) -> Option<LocalBounds> {
        self.cull_bounds
    }

    /// Triangles dessinés au repos, au LOD 0.
    #[must_use]
    pub fn triangles(&self) -> u32 {
        self.triangles
    }

    /// Niveaux de détail de l'asset ; 1 sans table utilisable.
    #[must_use]
    pub fn lod_levels(&self) -> u8 {
        self.lod_levels
    }

    /// Le mesh de chaque dessin au repos, à chaque niveau.
    #[must_use]
    pub fn draw_meshes(&self) -> &[[u32; MAX_LOD_LEVELS]] {
        &self.draw_meshes
    }

    /// Pourquoi la table `LODM` a été refusée, si elle l'a été.
    #[must_use]
    pub fn lod_refused(&self) -> Option<&str> {
        self.lod_refused.as_deref()
    }

    /// Les clips de l'asset, s'il en a d'exploitables.
    #[must_use]
    pub fn animation(&self) -> Option<&Arc<AnimatedAsset>> {
        self.animation.as_ref()
    }

    /// Pourquoi la table `ANIM` a été refusée, si elle l'a été.
    #[must_use]
    pub fn anim_refused(&self) -> Option<&str> {
        self.anim_refused.as_deref()
    }

    /// Les avertissements de l'asset (ADR-156 D4) : une ligne par table refusée sans que l'asset le
    /// soit — `LODM`, `ANIM`, puis `DEFM` —, son motif compris. Java ne peut pas les nommer lui-même : il ne
    /// lit pas ces tables. Vide si rien n'a été refusé.
    #[must_use]
    pub fn warnings(&self) -> Vec<String> {
        let mut lines = Vec::new();
        if let Some(reason) = &self.lod_refused {
            lines.push(format!("table LODM refusée, rendu au LOD 0 : {reason}"));
        }
        if let Some(reason) = &self.anim_refused {
            lines.push(format!("table ANIM refusée, asset au repos : {reason}"));
        }
        lines.extend_from_slice(&self.deform_notes);
        lines
    }

    /// Ce qu'une definition compile de l'asset, s'il a été chargé avec `PHYS`.
    #[must_use]
    pub fn definition_sections(&self) -> Option<&Arc<DefinitionSections>> {
        self.definition.as_ref()
    }

    /// Octets résidents, tels qu'imputés à l'arène `PERSISTENT` (R-480).
    #[must_use]
    pub fn resident_bytes(&self) -> usize {
        self.transfer.len()
            + self.nodes.len() * size_of::<NodeDesc>()
            + self.materials.len()
            + self.textures.entries.len() * size_of::<TextureDesc>()
            + self.textures.blob.len()
            + self.draw_meshes.len() * size_of::<[u32; MAX_LOD_LEVELS]>()
            + self
                .animation
                .as_ref()
                .map_or(0, |animation| animation.resident_bytes())
            + self
                .definition
                .as_ref()
                .map_or(0, |sections| sections.resident_bytes())
    }
}

/// Charge un asset depuis son conteneur A3D : validation du conteneur, contrôle
/// de l'identité, décodage des sections demandées, liste de dessin au repos,
/// table des matériaux et des textures.
///
/// `sections` doit avoir été admis par [`requested_sections`] — c'est à
/// l'appelant de l'avoir vérifié ; `MATL` et `TEXR` ne se décodent qu'ensemble.
/// Une section demandée mais absente du fichier n'est pas une faute (R-880) :
/// elle est simplement vide.
///
/// # Errors
///
/// [`LoadError::Container`] si le conteneur ou une section est invalide (R-882,
/// R-890, R-900..R-902, `E-3007`), ou si un matériau désigne une texture hors
/// de la table ; [`LoadError::WrongAsset`] si l'en-tête porte un autre
/// identifiant ; [`LoadError::Scene`] si la hiérarchie est invalide ou désigne
/// un mesh absent.
pub fn decode_render_asset(
    container: &[u8],
    asset_id: u64,
    sections: SectionMask,
    limits: A3dLimits,
) -> Result<LoadedAsset, LoadError> {
    let file = A3dFile::open(container, limits)?;
    let found = file.header().asset_id;
    if found != asset_id {
        return Err(LoadError::WrongAsset {
            expected: asset_id,
            found,
        });
    }

    let decoded = decode_sections(&file, sections)?;
    let nodes = decoded.nodes;
    let geometry = decoded.geometry;

    // La pose n'existe qu'avec les deux : des nodes sans géométrie ne désignent
    // rien à dessiner, une géométrie sans nodes rien qui la place.
    let draws = if sections.contains(SectionTag::NODE) && sections.contains(SectionTag::GEOM) {
        rest_draws(&nodes, geometry.meshes.len())?
    } else {
        Vec::new()
    };

    // `LODM` (ADR-107) se lit avec la géométrie qu'elle désigne. Une table refusée (R-540) ne refuse
    // pas l'asset : il se rend au LOD 0 (ADR-154 D4).
    let mut lod_refused = None;
    let lods = if sections.contains(SectionTag::GEOM) {
        match file
            .section(SectionTag::LODM)
            .and_then(|payload| match payload {
                Some(bytes) => LodTable::from_bytes(&bytes, geometry.meshes.len()).map(Some),
                None => Ok(None),
            }) {
            Ok(table) => table,
            Err(error) => {
                lod_refused = Some(error.to_string());
                None
            }
        }
    } else {
        None
    };
    let lod_levels = lods.as_ref().map_or(1, |table| table.levels);
    let draw_meshes = draws
        .iter()
        .map(|draw| {
            lods.as_ref()
                .and_then(|table| table.rows.get(draw.mesh as usize).copied())
                .unwrap_or([draw.mesh; MAX_LOD_LEVELS])
        })
        .collect();

    // `ANIM` (ADR-155) se lit avec les dessins qu'elle anime, et `SKEL` avec elle : la palette d'un asset
    // skinné suit ses os. Comme `LODM`, une table refusée — par la lecture ou par la seconde passe de C-22
    // (R-540) — ne refuse pas l'asset : il se rend au repos.
    let mut anim_refused = None;
    let animation = if draws.is_empty() {
        None
    } else {
        let draw_nodes = draws.iter().map(|draw| draw.node).collect();
        match file
            .section(SectionTag::ANIM)
            .map_err(|error| error.to_string())
            .and_then(|payload| match payload {
                Some(bytes) => decode_animations(&bytes)
                    .map_err(|error| error.to_string())
                    .and_then(|table| {
                        let skeleton = match file.section(SectionTag::SKEL) {
                            Ok(Some(skel)) => {
                                decode_bones(&skel).map_err(|error| error.to_string())?
                            }
                            Ok(None) => Vec::new(),
                            Err(error) => return Err(error.to_string()),
                        };
                        AnimatedAsset::new(&nodes, table, draw_nodes, &skeleton)
                    }),
                // ADR-159 D9 : sans clip, des pistes procédurales peuvent encore poser ses nodes.
                None => AnimatedAsset::new(&nodes, AnimationTable::default(), draw_nodes, &[]),
            }) {
            Ok(animation) => Some(Arc::new(animation)),
            Err(error) => {
                anim_refused = Some(error);
                None
            }
        }
    };

    // ADR-156 D3 : ce qu'une definition compile. `PHYS` invalide refuse l'asset, comme toute section
    // demandée ; `ANIM` est gardée telle quelle, la compilation la juge, et `SKEL` illisible ne laisse
    // aucun os, son motif dit avec celui de `ANIM`.
    let mut deform_notes = Vec::new();
    let definition = if sections.contains(SectionTag::PHYS) {
        let (colliders, points, children) = match file.section(SectionTag::PHYS)? {
            Some(bytes) => decode_colliders(&bytes)?,
            None => (Vec::new(), Vec::new(), Vec::new()),
        };
        let anim = if sections.contains(SectionTag::ANIM) {
            match file.section(SectionTag::ANIM) {
                Ok(bytes) => bytes,
                Err(error) => {
                    anim_refused.get_or_insert_with(|| error.to_string());
                    None
                }
            }
        } else {
            None
        };
        let bones = if sections.contains(SectionTag::SKEL) {
            match file
                .section(SectionTag::SKEL)
                .and_then(|payload| payload.map_or(Ok(Vec::new()), |bytes| decode_bones(&bytes)))
            {
                Ok(bones) => bones,
                Err(error) => {
                    anim_refused.get_or_insert_with(|| format!("SKEL : {error}"));
                    Vec::new()
                }
            }
        } else {
            Vec::new()
        };
        // ADR-245 D6 : les régions viennent avec les colliders, sans être demandées, comme `LODM` avec `GEOM`.
        let geometry = sections.contains(SectionTag::GEOM).then_some(&geometry);
        let regions = match read_regions(&file, &nodes, geometry) {
            Ok(regions) => regions,
            Err(reason) => {
                deform_notes.push(format!("table DEFM refusée, asset sans région : {reason}"));
                None
            }
        };
        if let Some(regions) = &regions {
            for (placement, name) in regions.placements().iter().zip(regions.names()) {
                if !placement.rigid {
                    deform_notes.push(format!(
                        "région « {name} » : sa part a une échelle inégale ou un miroir, aucun choc ne l'atteindra"
                    ));
                }
            }
        }
        Some(Arc::new(DefinitionSections {
            regions: regions.map(Arc::new),
            nodes: nodes.clone(),
            colliders,
            points,
            children,
            anim,
            bones,
        }))
    } else {
        None
    };

    let bounds = bounds_of(&geometry.meshes, &draws);
    // ADR-157 D1 : un asset animé se culle par la sphère que balaient ses clips, calculée une fois ici.
    let cull_bounds = animation
        .as_ref()
        .filter(|animated| !animated.clips().is_empty())
        .map_or(bounds, |animated| {
            animated.swept_bounds(&geometry.meshes, &draws).or(bounds)
        });
    let triangles = draws
        .iter()
        .filter_map(|draw| geometry.meshes.get(draw.mesh as usize))
        .fold(0u32, |total, mesh| {
            total.saturating_add(mesh.index_count / 3)
        });

    let transfer = encode_geometry_transfer(
        &geometry.meshes,
        &geometry.vertices,
        &geometry.indices,
        &draws,
    )
    .ok_or(LoadError::TooLarge)?;

    let (materials, textures) =
        if sections.contains(SectionTag::MATL) && sections.contains(SectionTag::TEXR) {
            let transfer = encode_material_transfer(
                &decoded.materials,
                &decoded.textures.entries,
                &decoded.textures.blob,
            )
            .ok_or(LoadError::TooLarge)?;
            (transfer, decoded.textures)
        } else {
            (Vec::new(), TextureTable::default())
        };

    Ok(LoadedAsset {
        asset_id,
        sections,
        transfer,
        nodes,
        materials,
        textures,
        bounds,
        cull_bounds,
        triangles,
        lod_levels,
        draw_meshes,
        lod_refused,
        animation,
        anim_refused,
        deform_notes,
        definition,
    })
}

/// Les régions d'un conteneur, avec les sommets du niveau de détail 0 ; `None` s'il n'en porte pas. La géométrie se lit ici
/// quand personne ne l'a demandée.
fn read_regions(
    file: &A3dFile<'_>,
    nodes: &[NodeDesc],
    geometry: Option<&DecodedGeometry>,
) -> Result<Option<CompiledRegions>, String> {
    let text = |error: A3dError| error.to_string();
    let Some(bytes) = file.section(SectionTag::DEFM).map_err(text)? else {
        return Ok(None);
    };
    let section = decode_deform(&bytes).map_err(text)?;
    if section.regions.is_empty() {
        return Ok(None);
    }
    let parts = match file.section(SectionTag::STRC).map_err(text)? {
        Some(bytes) => decode_structure(&bytes).map_err(text)?.parts,
        None => Vec::new(),
    };
    let own = match geometry {
        Some(_) => None,
        None => match file.section(SectionTag::GEOM).map_err(text)? {
            Some(bytes) => Some(decode_geometry(&bytes).map_err(text)?),
            None => None,
        },
    };
    let geometry = geometry.or(own.as_ref());
    // Le rendu échange un mesh contre sa version découpée sur la foi de cette table : elle se vérifie avec le reste.
    section
        .check_refined(geometry.map_or(&[], |geometry| geometry.meshes.as_slice()))
        .map_err(text)?;
    CompiledRegions::new(section, &parts, nodes, geometry)
        .map(Some)
        .map_err(|error| error.to_string())
}

/// Un slot du magasin : sa génération, et l'asset qu'il porte s'il est occupé.
#[derive(Debug)]
struct Slot {
    generation: u32,
    asset: Option<LoadedAsset>,
}

/// Assets chargés, adressés par handle générationnel (DM-01).
#[derive(Debug, Default)]
pub struct AssetStore {
    slots: Vec<Slot>,
    free: Vec<u32>,
    live: usize,
}

impl AssetStore {
    /// Magasin vide.
    #[must_use]
    pub fn new() -> Self {
        Self::default()
    }

    /// Range un asset et rend son handle.
    ///
    /// Un slot libéré est réemployé, sous une génération nouvelle : le handle
    /// qui le désignait reste périmé.
    pub fn insert(&mut self, asset: LoadedAsset) -> Handle {
        self.live += 1;
        if let Some(index) = self.free.pop() {
            let slot = &mut self.slots[index as usize];
            slot.asset = Some(asset);
            return Handle::new(index, slot.generation);
        }
        let index = u32::try_from(self.slots.len()).expect("plus de 2³² assets chargés");
        // Génération 1 : 0 est réservée à « absent » (R-111).
        self.slots.push(Slot {
            generation: 1,
            asset: Some(asset),
        });
        Handle::new(index, 1)
    }

    /// Asset désigné par le handle, s'il est encore chargé.
    #[must_use]
    pub fn get(&self, handle: Handle) -> Option<&LoadedAsset> {
        let slot = self.slots.get(handle.index as usize)?;
        if handle.generation == 0 || slot.generation != handle.generation {
            return None;
        }
        slot.asset.as_ref()
    }

    /// Retire l'asset désigné et rend ce qu'il portait ; `None` si le handle est
    /// périmé, sans effet de bord (R-110).
    pub fn remove(&mut self, handle: Handle) -> Option<LoadedAsset> {
        let slot = self.slots.get_mut(handle.index as usize)?;
        if handle.generation == 0 || slot.generation != handle.generation {
            return None;
        }
        let asset = slot.asset.take()?;
        // La génération avance ; elle ne repasse jamais par 0 (R-111).
        slot.generation = slot.generation.wrapping_add(1).max(1);
        self.free.push(handle.index);
        self.live -= 1;
        Some(asset)
    }

    /// Nombre d'assets chargés.
    #[must_use]
    pub fn live(&self) -> usize {
        self.live
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_asset::a3d::{decode_materials, A3dWriter, DecodedMaterials, MATL_LAYOUT, TEXR_LAYOUT};
    use ax_asset::compile::{compile, CompileOptions};
    use ax_asset::import::{ImportLimits, SourceFormat};
    use ax_asset::load::without_textures;
    use ax_asset::options::AssetOptions;
    use ax_model::dm::material::{MaterialDesc, NO_TEXTURE};
    use ax_model::dm::render::{
        geometry_transfer_len, material_transfer_len, RestDraw, MATERIAL_TRANSFER_HEADER_BYTES,
        TRANSFER_HEADER_BYTES,
    };

    const LIMITS: A3dLimits = A3dLimits::new(1 << 24);

    /// Produit par le compilateur 7 (R-893) : `MATL` et `TEXR` d'ADR-122, deux
    /// matériaux dont « bois », texturé d'un PNG de 2×2 embarqué.
    const COMPILATEUR_7: &[u8] =
        include_bytes!("../../ax-asset/tests/fixtures/a3d/v1.1-compilateur-7.a3d");

    /// Produit par le compilateur 6, avant ADR-122 : `MATL` à la disposition
    /// provisoire, pas de `TEXR`.
    const MATL_PROVISOIRE: &[u8] =
        include_bytes!("../../ax-asset/tests/fixtures/a3d/v1.1-matl-provisoire.a3d");

    fn asset_id(container: &[u8]) -> u64 {
        A3dFile::open(container, LIMITS)
            .expect("conteneur")
            .header()
            .asset_id
    }

    fn section_of(container: &[u8], tag: SectionTag) -> Vec<u8> {
        A3dFile::open(container, LIMITS)
            .expect("conteneur")
            .section(tag)
            .expect("section lisible")
            .expect("section présente")
    }

    /// [`COMPILATEUR_7`] réécrit, ses sections `MATL` et `TEXR` remplacées par
    /// celles données ; `None` omet la section.
    fn recompose(matl: Option<&[u8]>, texr: Option<&[u8]>) -> Vec<u8> {
        let file = A3dFile::open(COMPILATEUR_7, LIMITS).expect("fixture");
        let header = file.header();
        let mut writer =
            A3dWriter::new(header.asset_id, header.source_hash, header.compiler_version);
        for tag in [SectionTag::NODE, SectionTag::GEOM] {
            writer
                .section(tag, &section_of(COMPILATEUR_7, tag))
                .expect("écriture");
        }
        for (tag, payload) in [(SectionTag::MATL, matl), (SectionTag::TEXR, texr)] {
            if let Some(payload) = payload {
                writer.section(tag, payload).expect("écriture");
            }
        }
        writer.finish().expect("écriture")
    }

    /// T-1546 — les régions viennent avec `PHYS`, sommets compris que `GEOM` soit demandée ou non ; abîmées, elles laissent
    /// l'asset se charger, et l'avertissement le dit.
    #[test]
    fn t1546_les_regions_viennent_avec_les_colliders() {
        let mut obj = String::from("o caisse\n");
        for corner in 0..8u32 {
            let c = |bit: u32| if corner >> bit & 1 == 1 { 0.5 } else { -0.5 };
            obj.push_str(&format!("v {} {} {}\n", c(0), c(1), c(2)));
        }
        obj.push_str("f 1 3 4 2\nf 5 6 8 7\nf 1 2 6 5\nf 3 7 8 4\nf 1 5 7 3\nf 2 4 8 6\n");
        let options = CompileOptions {
            asset_id: 9,
            source_hash: 1,
            limits: ImportLimits::new(1 << 24),
            dynamic_body: true,
            authored: AssetOptions::with_collider_mode(ax_asset::collider::ColliderMode::AutoBox),
        };
        let bytes = compile(obj.as_bytes(), SourceFormat::Obj, &options, |_| None)
            .expect("compilation")
            .bytes;
        let load = |bytes: &[u8], tags: &[SectionTag]| {
            decode_render_asset(bytes, 9, SectionMask::of(tags), LIMITS).expect("asset")
        };
        let bare = load(&bytes, &[SectionTag::NODE, SectionTag::PHYS]);
        assert_eq!(bare.warnings(), Vec::<String>::new());
        let regions = bare.definition_sections().expect("PHYS").regions.clone();
        let regions = regions.expect("régions");
        assert!(regions.samples()[0].len() >= 8);
        let full = load(
            &bytes,
            &[SectionTag::NODE, SectionTag::GEOM, SectionTag::PHYS],
        );
        assert_eq!(
            full.definition_sections().expect("PHYS").regions.as_ref(),
            Some(&regions)
        );
        let drawn = load(&bytes, &[SectionTag::NODE, SectionTag::GEOM]);
        assert!(drawn.definition_sections().is_none());

        let rewritten = |defm: Option<&[u8]>, structure: bool| {
            let file = A3dFile::open(&bytes, LIMITS).expect("conteneur");
            let header = file.header();
            let mut writer =
                A3dWriter::new(header.asset_id, header.source_hash, header.compiler_version);
            for tag in [SectionTag::NODE, SectionTag::GEOM, SectionTag::PHYS] {
                writer
                    .section(tag, &section_of(&bytes, tag))
                    .expect("écriture");
            }
            if let Some(defm) = defm {
                writer.section(SectionTag::DEFM, defm).expect("écriture");
            }
            if structure {
                let payload = section_of(&bytes, SectionTag::STRC);
                writer
                    .section(SectionTag::STRC, &payload)
                    .expect("écriture");
            }
            writer.finish().expect("écriture")
        };
        let defm = section_of(&bytes, SectionTag::DEFM);
        for (bytes, warned) in [
            (rewritten(None, true), false),
            (rewritten(Some(&defm[..defm.len() - 4]), true), true),
            (rewritten(Some(&defm), false), true),
        ] {
            let asset = load(&bytes, &[SectionTag::NODE, SectionTag::PHYS]);
            assert!(asset.definition_sections().expect("PHYS").regions.is_none());
            let said = asset.warnings().iter().any(|w| w.contains("DEFM refusée"));
            assert_eq!(said, warned);
        }
    }

    /// En-tête d'une section `MATL` ou `TEXR` sans entrée, de disposition donnée.
    fn empty_section(layout: u32) -> Vec<u8> {
        [0u32, layout, 0, 0]
            .iter()
            .flat_map(|word| word.to_le_bytes())
            .collect()
    }

    fn load_all(container: &[u8]) -> Result<LoadedAsset, LoadError> {
        decode_render_asset(container, asset_id(container), render_sections(), LIMITS)
    }

    /// Les quatre mots de l'en-tête d'un transfert de matériaux.
    fn counts(transfer: &[u8]) -> [u32; 4] {
        [0, 4, 8, 12].map(|at| u32_at(transfer, at))
    }

    fn material_at(transfer: &[u8], rank: usize) -> MaterialDesc {
        let at = MATERIAL_TRANSFER_HEADER_BYTES + rank * MaterialDesc::BYTES;
        MaterialDesc::read_le(
            transfer[at..at + MaterialDesc::BYTES]
                .try_into()
                .expect("96 octets"),
        )
    }

    fn texture_at(transfer: &[u8], materials: usize, rank: usize) -> TextureDesc {
        let at = MATERIAL_TRANSFER_HEADER_BYTES
            + materials * MaterialDesc::BYTES
            + rank * TextureDesc::BYTES;
        TextureDesc::read_le(
            transfer[at..at + TextureDesc::BYTES]
                .try_into()
                .expect("16 octets"),
        )
    }

    /// Un cube unité en OBJ, compilé de bout en bout par l'écrivain de production.
    fn cube(asset_id: u64) -> Vec<u8> {
        const CUBE_OBJ: &str = "\
v 0.0 0.0 0.0
v 1.0 0.0 0.0
v 1.0 1.0 0.0
v 0.0 1.0 0.0
v 0.0 0.0 1.0
v 1.0 0.0 1.0
v 1.0 1.0 1.0
v 0.0 1.0 1.0
f 1 2 3
f 1 3 4
f 5 7 6
f 5 8 7
f 1 5 6
f 1 6 2
f 4 3 7
f 4 7 8
f 1 4 8
f 1 8 5
f 2 6 7
f 2 7 3
";
        let options = CompileOptions {
            asset_id,
            source_hash: 0,
            limits: ImportLimits::new(1 << 20),
            dynamic_body: true,
            authored: AssetOptions::DEFAULT,
        };
        compile(CUBE_OBJ.as_bytes(), SourceFormat::Obj, &options, |_| None)
            .expect("compilation refusée")
            .bytes
    }

    fn u32_at(bytes: &[u8], at: usize) -> u32 {
        u32::from_le_bytes(bytes[at..at + 4].try_into().expect("quatre octets"))
    }

    #[test]
    fn un_node_a_deux_meshes_donne_deux_dessins() {
        // Un objet OBJ à deux matériaux : `tobj` le découpe en deux morceaux,
        // l'import les range sous un node qui porte les deux (ADR-122 §5), et la
        // liste de dessin en émet un par mesh — même node, même pose.
        const CAISSE_OBJ: &str = "\
mtllib caisse.mtl
o caisse
usemtl bois
v 0.0 0.0 0.0
v 1.0 0.0 0.0
v 0.0 1.0 0.0
v 1.0 1.0 0.0
f 1 2 3
usemtl metal
f 2 4 3
";
        let options = CompileOptions {
            asset_id: 7,
            source_hash: 0,
            limits: ImportLimits::new(1 << 20),
            dynamic_body: true,
            authored: AssetOptions::DEFAULT,
        };
        let bytes = compile(CAISSE_OBJ.as_bytes(), SourceFormat::Obj, &options, |_| {
            Some(b"newmtl bois\nKd 1 0 0\nnewmtl metal\nKd 0 0 1\n".to_vec())
        })
        .expect("compilation refusée")
        .bytes;
        let asset = decode_render_asset(&bytes, 7, render_sections(), LIMITS).expect("chargement");
        let transfer = asset.geometry_transfer().expect("NODE | GEOM chargés");

        let meshes = u32_at(transfer, 0) as usize;
        let draws = u32_at(transfer, 12) as usize;
        // Chacun a sa version découpée (R-593), qui ne se dessine pas d'elle-même.
        assert_eq!(meshes, 4);
        assert_eq!(draws, 2, "un dessin par mesh du node");
        let draws_start = transfer.len() - draws * RestDraw::BYTES;
        let dessin = |rank: usize| {
            let at = draws_start + rank * RestDraw::BYTES;
            RestDraw::read_le(
                transfer[at..at + RestDraw::BYTES]
                    .try_into()
                    .expect("64 octets"),
            )
        };
        let (premier, second) = (dessin(0), dessin(1));
        assert_eq!((premier.mesh, second.mesh), (0, 1));
        assert_eq!(premier.node, second.node);
        assert_eq!(premier.model, second.model);
    }

    #[test]
    fn un_cube_compile_se_charge_et_se_transfere() {
        let asset =
            decode_render_asset(&cube(42), 42, render_sections(), LIMITS).expect("chargement");
        let transfer = asset.geometry_transfer().expect("NODE | GEOM chargés");

        let meshes = u32_at(transfer, 0) as usize;
        let vertices = u32_at(transfer, 4) as usize;
        let indices = u32_at(transfer, 8) as usize;
        let draws = u32_at(transfer, 12) as usize;
        assert!(meshes >= 1 && vertices >= 8);
        assert!(draws >= 1, "un node affiche le cube");
        assert_eq!(
            Some(transfer.len()),
            geometry_transfer_len(meshes, vertices, indices, draws)
        );

        // Chaque entrée de dessin désigne un mesh existant (ADR-119 §3).
        let draws_start = transfer.len() - draws * RestDraw::BYTES;
        for rank in 0..draws {
            let at = draws_start + rank * RestDraw::BYTES;
            let draw = RestDraw::read_le(
                transfer[at..at + RestDraw::BYTES]
                    .try_into()
                    .expect("64 octets"),
            );
            assert!((draw.mesh as usize) < meshes);
        }
        assert!(asset.resident_bytes() >= transfer.len());
        assert!(transfer.len() > TRANSFER_HEADER_BYTES);
    }

    #[test]
    fn des_octets_d_un_autre_asset_sont_refuses_e2002() {
        let refus = decode_render_asset(&cube(42), 43, render_sections(), LIMITS).unwrap_err();
        assert_eq!(
            refus,
            LoadError::WrongAsset {
                expected: 43,
                found: 42
            }
        );
        assert_eq!(refus.code(), -2002);
    }

    #[test]
    fn une_section_geom_corrompue_est_refusee_e3007() {
        let original = cube(7);
        // On vise un octet de GEOM, section chargée : son CRC le voit avant toute
        // décompression (R-882). Viser « le dernier octet » toucherait peut-être
        // une section non demandée, et le test passerait pour une mauvaise raison.
        let file = A3dFile::open(&original, LIMITS).expect("relecture");
        let geom = *file
            .entries()
            .iter()
            .find(|entry| entry.tag == SectionTag::GEOM)
            .expect("GEOM présente");
        let mut corrompu = original.clone();
        corrompu[geom.offset as usize] ^= 0xFF;

        let refus = decode_render_asset(&corrompu, 7, render_sections(), LIMITS).unwrap_err();
        assert_eq!(
            refus,
            LoadError::Container(A3dError::SectionCorrupted(SectionTag::GEOM))
        );
        assert_eq!(refus.code(), -3007);
    }

    #[test]
    fn un_conteneur_tronque_ou_etranger_est_refuse() {
        let original = cube(7);
        let tronque = &original[..original.len() - 1];
        assert!(decode_render_asset(tronque, 7, render_sections(), LIMITS).is_err());
        assert!(decode_render_asset(b"pas un A3D", 7, render_sections(), LIMITS).is_err());
    }

    #[test]
    fn sans_les_nodes_la_geometrie_n_est_pas_remise() {
        let asset = decode_render_asset(&cube(1), 1, SectionMask::of(&[SectionTag::GEOM]), LIMITS)
            .expect("chargement");
        assert_eq!(asset.geometry_transfer(), None);
        // La géométrie reste résidente, sans liste de dessin.
        assert!(asset.resident_bytes() > TRANSFER_HEADER_BYTES);
    }

    #[test]
    fn un_handle_rendu_est_perime_et_son_slot_reemploye() {
        let asset =
            decode_render_asset(&cube(5), 5, render_sections(), LIMITS).expect("chargement");
        let mut store = AssetStore::new();

        let premier = store.insert(asset.clone());
        assert_eq!(premier, Handle::new(0, 1));
        assert_eq!(store.get(premier).map(LoadedAsset::asset_id), Some(5));
        assert_eq!(store.live(), 1);

        assert!(store.remove(premier).is_some());
        assert_eq!(store.live(), 0);
        // Périmé : ni lu, ni retiré une seconde fois, sans effet de bord.
        assert!(store.get(premier).is_none());
        assert!(store.remove(premier).is_none());
        assert_eq!(store.live(), 0);

        // Le slot sert de nouveau, sous une autre génération.
        let second = store.insert(asset);
        assert_eq!(second, Handle::new(0, 2));
        assert!(
            store.get(premier).is_none(),
            "l'ancien handle ne désigne pas le nouvel asset"
        );
        assert!(store.get(second).is_some());

        // « Absent » {0,0} et un index hors du magasin ne désignent rien.
        assert!(store.get(Handle::ABSENT).is_none());
        assert!(store.get(Handle::new(9, 1)).is_none());
    }

    #[test]
    fn matl_et_texr_se_demandent_ensemble() {
        let bit = |tag: SectionTag| SectionMask::of(&[tag]).bits();
        let [node, geom, matl, texr, phys, skel, anim, part] = [
            SectionTag::NODE,
            SectionTag::GEOM,
            SectionTag::MATL,
            SectionTag::TEXR,
            SectionTag::PHYS,
            SectionTag::SKEL,
            SectionTag::ANIM,
            SectionTag::PART,
        ]
        .map(bit);
        for admis in [
            node | geom,
            node | geom | matl | texr,
            matl | texr,
            node,
            geom,
            node | phys,
            node | phys | skel | anim,
            node | geom | matl | texr | phys | anim,
        ] {
            assert_eq!(
                requested_sections(admis).map(SectionMask::bits),
                Some(admis),
                "{admis:#b}"
            );
        }
        for refuse in [
            0,
            matl,
            texr,
            node | geom | matl,
            node | geom | texr,
            geom | phys,
            node | anim,
            node | geom | skel,
            node | geom | part,
            1 << 31,
        ] {
            assert_eq!(requested_sections(refuse), None, "{refuse:#b}");
        }
    }

    #[test]
    fn adr156_d4_une_table_refusee_sans_refuser_l_asset_devient_un_avertissement() {
        // Le cube, ses sections copiées, plus une table LODM et une table ANIM illisibles.
        let source = cube(42);
        let file = A3dFile::open(&source, LIMITS).expect("conteneur");
        let header = file.header();
        let mut writer =
            A3dWriter::new(header.asset_id, header.source_hash, header.compiler_version);
        for entry in file.entries() {
            writer
                .section(entry.tag, &section_of(&source, entry.tag))
                .expect("écriture");
        }
        writer.section(SectionTag::LODM, &[1, 2, 3]).expect("LODM");
        writer.section(SectionTag::ANIM, &[9; 4]).expect("ANIM");
        let fautif = writer.finish().expect("écriture");

        let asset = load_all(&fautif).expect("l'asset se charge malgré ses tables");
        let lignes = asset.warnings();
        assert_eq!(lignes.len(), 2, "{lignes:?}");
        assert!(
            lignes[0].starts_with("table LODM refusée, rendu au LOD 0 : "),
            "{}",
            lignes[0]
        );
        assert!(
            lignes[1].starts_with("table ANIM refusée, asset au repos : "),
            "{}",
            lignes[1]
        );
        assert!(
            load_all(&source).expect("chargement").warnings().is_empty(),
            "un asset sain n'avertit de rien"
        );
    }

    #[test]
    fn adr156_d3_phys_garde_ce_qu_une_definition_compile_et_le_compte() {
        let phys = render_sections().with(SectionTag::PHYS);
        let avec = decode_render_asset(&cube(42), 42, phys, LIMITS).expect("chargement");
        let sans =
            decode_render_asset(&cube(42), 42, render_sections(), LIMITS).expect("chargement");
        assert!(sans.definition_sections().is_none(), "sans PHYS, rien");
        let sections = avec.definition_sections().expect("PHYS chargée");
        // Le cube est compilé sans collider : `PHYS` absente vaut une table vide (R-880).
        let view = sections.view();
        assert!(view.colliders.is_empty() && view.children.is_empty());
        assert_eq!(view.nodes.len(), avec.nodes.len());
        assert!(view.anim.is_none(), "ANIM non demandée");
        assert_eq!(
            avec.resident_bytes(),
            sans.resident_bytes() + sections.resident_bytes(),
            "imputé à l'arène PERSISTENT"
        );
    }

    #[test]
    fn t270_les_materiaux_et_leur_png_se_chargent_et_se_transferent() {
        let asset = load_all(COMPILATEUR_7).expect("chargement");
        let transfer = asset.material_transfer().expect("MATL | TEXR chargés");
        assert_eq!(counts(transfer), [2, 1, 0, 0], "deux matériaux, un PNG");
        assert_eq!(Some(transfer.len()), material_transfer_len(2, 1, 0));
        assert_eq!(material_at(transfer, 0).albedo_tex, 0, "« bois » texturé");

        // L'entrée embarquée ne porte que la taille de son PNG : ses octets
        // partent seuls, par leur rang.
        let png = asset.embedded_texture(0).expect("PNG embarqué");
        let entry = texture_at(transfer, 2, 0);
        assert_eq!(entry.source, texture_source::EMBEDDED);
        assert_eq!(
            (entry.data_offset, entry.data_size as usize),
            (0, png.len())
        );
        assert_eq!(ax_asset::png::dimensions(png), Some((2, 2)));
        assert_eq!(asset.embedded_texture(1), None, "hors de la table");
        assert_eq!(asset.embedded_texture(u32::MAX), None);

        // Sans MATL | TEXR, rien de cela n'est chargé ni compté ; avec, la
        // table des textures l'est en plus du transfert.
        let node_geom = SectionMask::of(&[SectionTag::NODE, SectionTag::GEOM]);
        let without =
            decode_render_asset(COMPILATEUR_7, asset_id(COMPILATEUR_7), node_geom, LIMITS)
                .expect("chargement");
        assert_eq!(without.material_transfer(), None);
        assert_eq!(without.embedded_texture(0), None, "TEXR non chargée");
        assert_eq!(
            asset.resident_bytes(),
            without.resident_bytes() + transfer.len() + size_of::<TextureDesc>() + png.len()
        );
    }

    #[test]
    fn t270_un_matl_provisoire_donne_une_table_vide_sans_refuser_l_asset() {
        // ADR-122 §1 : la disposition provisoire est ignorée ; pas de TEXR.
        let asset = load_all(MATL_PROVISOIRE).expect("chargement");
        assert_eq!(asset.material_transfer(), Some(&[0u8; 16][..]));
        assert!(asset.geometry_transfer().is_some(), "le reste se charge");
    }

    #[test]
    fn t270_un_texr_illisible_laisse_les_materiaux_sans_texture() {
        let matl = section_of(COMPILATEUR_7, SectionTag::MATL);
        let DecodedMaterials::Materials(originals) = decode_materials(&matl).expect("MATL") else {
            panic!("MATL d'ADR-122 attendue");
        };
        let container = recompose(Some(&matl), Some(&empty_section(TEXR_LAYOUT + 1)));

        let asset = load_all(&container).expect("chargement");
        let transfer = asset.material_transfer().expect("MATL | TEXR chargés");
        assert_eq!(counts(transfer), [2, 0, 0, 0]);
        for (rank, original) in originals.iter().enumerate() {
            let material = material_at(transfer, rank);
            assert_eq!(material.texture_slots(), [NO_TEXTURE; 6], "texture neutre");
            assert_eq!(material, without_textures(*original), "le reste demeure");
        }
        assert_eq!(asset.embedded_texture(0), None);
    }

    #[test]
    fn t270_des_slots_sans_texr_sont_refuses_e3007() {
        let container = recompose(Some(&section_of(COMPILATEUR_7, SectionTag::MATL)), None);
        let refus = load_all(&container).unwrap_err();
        assert!(
            matches!(
                refus,
                LoadError::Container(A3dError::MalformedSection {
                    tag: SectionTag::MATL,
                    ..
                })
            ),
            "{refus:?}"
        );
        assert_eq!(refus.code(), -3007);

        // Sans MATL | TEXR demandés, la faute n'est pas lue : l'asset se charge.
        let node_geom = SectionMask::of(&[SectionTag::NODE, SectionTag::GEOM]);
        assert!(decode_render_asset(&container, asset_id(&container), node_geom, LIMITS).is_ok());
    }

    #[test]
    fn t270_des_textures_que_rien_ne_designe_ne_sont_pas_gardees() {
        // Un MATL d'une disposition inconnue ne donne aucun matériau : la table
        // des textures, que plus rien ne désigne, n'est pas gardée.
        let texr = section_of(COMPILATEUR_7, SectionTag::TEXR);
        let unknown_matl = empty_section(MATL_LAYOUT + 1);
        let asset = load_all(&recompose(Some(&unknown_matl), Some(&texr))).expect("chargement");
        assert_eq!(asset.material_transfer(), Some(&[0u8; 16][..]));
        assert_eq!(asset.embedded_texture(0), None);

        // Elle reste contrôlée : une réserve d'en-tête non nulle la refuse.
        let mut corrupted = texr;
        corrupted[12] = 1;
        let refus = load_all(&recompose(Some(&unknown_matl), Some(&corrupted))).unwrap_err();
        assert_eq!(refus.code(), -3007);
    }

    #[test]
    fn t270_une_texture_de_ressource_voyage_par_son_chemin() {
        const PANNEAU_OBJ: &str = "\
mtllib panneau.mtl
o panneau
usemtl peint
v 0.0 0.0 0.0
v 1.0 0.0 0.0
v 0.0 1.0 0.0
vt 0.0 0.0
vt 1.0 0.0
vt 0.0 1.0
f 1/1 2/2 3/3
";
        let options = CompileOptions {
            asset_id: 9,
            source_hash: 0,
            limits: ImportLimits::new(1 << 20),
            dynamic_body: true,
            authored: AssetOptions::DEFAULT,
        };
        let bytes = compile(PANNEAU_OBJ.as_bytes(), SourceFormat::Obj, &options, |_| {
            Some(b"newmtl peint\nKd 1 1 1\nmap_Kd tex/panneau.png\n".to_vec())
        })
        .expect("compilation refusée")
        .bytes;

        let asset = load_all(&bytes).expect("chargement");
        let transfer = asset.material_transfer().expect("MATL | TEXR chargés");
        let path = b"tex/panneau.png";
        assert_eq!(counts(transfer), [1, 1, path.len() as u32, 0]);
        assert_eq!(material_at(transfer, 0).albedo_tex, 0);
        let entry = texture_at(transfer, 1, 0);
        assert_eq!(entry.source, texture_source::RESOURCE);
        assert_eq!(
            (entry.data_offset, entry.data_size as usize),
            (0, path.len())
        );
        assert!(transfer.ends_with(path), "le chemin clôt le transfert");
        // Une ressource ne voyage pas par `axion_asset_texture` : Java la charge
        // des resource packs.
        assert_eq!(asset.embedded_texture(0), None);
    }
}
