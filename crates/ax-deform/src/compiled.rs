//! Les régions qu'un asset porte (`DEFM`, ADR-234), mises dans le repère où les chocs arrivent (ADR-245 D6).
//!
//! Le compilateur écrit une région dans l'espace du node racine de sa part, échelle comprise. Un choc s'exprime en mètres, dans le
//! repère rigide de ce node. L'échelle passe donc ici de l'espace aux régions : boîtes, épaisseurs, déplacements, sommets.

use crate::region::{
    DeformDefinition, DeformMaterial, RegionDef, RegionError, RegionPlace, Sample,
};
use ax_asset::a3d::{DecodedGeometry, DeformSection};
use ax_asset::deform::{world_transforms, Affine};
use ax_det::Lattice;
use ax_model::dm::integrity::{region_flags, DeformRegionDesc, SeamNodeDesc, StructuralPartDesc};
use ax_model::dm::scene::NodeDesc;

/// Écart relatif sous lequel les trois axes d'une transformation ont la même échelle.
const UNIFORM: f64 = 1.0e-4;

/// Écart à 1 sous lequel une échelle est 1 : les boîtes gardent alors leurs bits.
const UNIT: f64 = 1.0e-6;

/// Ce qui empêche de lire les régions d'un asset.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CompiledError {
    /// Une région nomme une part que `STRC` n'a pas, ou dont la racine n'est pas un node.
    Part(usize),
    /// Les ancrages d'une région sortent de la table.
    Anchors(usize),
}

impl core::fmt::Display for CompiledError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            CompiledError::Part(rank) => write!(f, "région {rank} : sa part est absente de STRC"),
            CompiledError::Anchors(rank) => write!(f, "région {rank} : ancrages hors de la table"),
        }
    }
}

impl core::error::Error for CompiledError {}

/// Où une région est dans l'asset au repos.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Placement {
    /// Le node racine de sa part.
    pub root: u32,
    /// De l'espace de la région à celui de l'asset.
    pub to_asset: Affine,
    /// Et retour.
    pub to_region: Affine,
    /// L'espace de la région est en mètres et rigide. Faux sous une échelle inégale : aucun collider ne peut y être non plus, et la
    /// région reste telle que le compilateur l'a écrite.
    pub rigid: bool,
}

/// Une boîte et sa maille, dans l'espace d'une région.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Cells {
    /// Le centre.
    pub center: [f32; 3],
    /// Les demi-dimensions.
    pub half: [f32; 3],
    /// La rotation, `x, y, z, w`.
    pub rotation: [f32; 4],
    /// Nœuds par axe, 255 au plus.
    pub resolution: [u8; 3],
    /// L'épaisseur, en mètres.
    pub thickness: f32,
    /// Le plus grand déplacement de la tôle, en mètres.
    pub max_disp: f32,
}

/// Les régions d'un asset, prêtes à recevoir un matériau.
#[derive(Debug, Clone, PartialEq)]
pub struct CompiledRegions {
    descs: Vec<DeformRegionDesc>,
    names: Vec<String>,
    anchors: Vec<u8>,
    samples: Vec<Vec<Sample>>,
    placements: Vec<Placement>,
    seams: Vec<SeamNodeDesc>,
}

impl CompiledRegions {
    /// Lit les régions d'un asset. `geometry` donne leurs sommets ; sans elle, aucun ne porte de résidu.
    ///
    /// # Erreurs
    ///
    /// [`CompiledError`]. La grille et la loi de chaque région se jugent à [`build`](Self::build).
    pub fn new(
        section: DeformSection,
        parts: &[StructuralPartDesc],
        nodes: &[NodeDesc],
        geometry: Option<&DecodedGeometry>,
    ) -> Result<Self, CompiledError> {
        let world = world_transforms(nodes);
        let mut descs = section.regions;
        let mut placements = Vec::with_capacity(descs.len());
        for (rank, desc) in descs.iter_mut().enumerate() {
            let root = parts
                .get(usize::from(desc.part))
                .map(|part| part.root_node)
                .filter(|root| (*root as usize) < nodes.len())
                .ok_or(CompiledError::Part(rank))?;
            if anchor_mask(desc, &section.anchor_masks).is_none() {
                return Err(CompiledError::Anchors(rank));
            }
            let (placement, scale) = place(root, &world[root as usize]);
            for value in desc.obb_center.iter_mut().chain(&mut desc.obb_half) {
                *value *= scale;
            }
            desc.thickness *= scale;
            desc.max_disp *= scale;
            placements.push(placement);
        }
        let mut samples = vec![Vec::new(); descs.len()];
        if let Some(geometry) = geometry {
            collect(nodes, &world, geometry, &placements, &mut samples);
        }
        Ok(Self {
            descs,
            names: section.names,
            anchors: section.anchor_masks,
            samples,
            placements,
            seams: section.seams,
        })
    }

    /// Permet à toutes les régions de se déchirer, que l'auteur l'ait dit ou non : pour essayer un asset sans le recompiler.
    pub fn allow_tear(&mut self) {
        for desc in &mut self.descs {
            desc.flags |= region_flags::ALLOW_TEAR;
        }
    }

    /// Les régions, en mètres, dans l'espace de leur part.
    #[must_use]
    pub fn descs(&self) -> &[DeformRegionDesc] {
        &self.descs
    }

    /// Le nom de chaque région.
    #[must_use]
    pub fn names(&self) -> &[String] {
        &self.names
    }

    /// Où est chaque région.
    #[must_use]
    pub fn placements(&self) -> &[Placement] {
        &self.placements
    }

    /// Les sommets de chaque région.
    #[must_use]
    pub fn samples(&self) -> &[Vec<Sample>] {
        &self.samples
    }

    /// Octets tenus.
    #[must_use]
    pub fn resident_bytes(&self) -> usize {
        self.descs.len() * (DeformRegionDesc::BYTES + size_of::<Placement>())
            + self.names.iter().map(String::len).sum::<usize>()
            + self.anchors.len()
            + self.samples.iter().map(Vec::len).sum::<usize>() * size_of::<Sample>()
    }

    /// La maille que voit un choc qui frappe la région `rank` : la sienne, ou la réunion des tuiles de sa pièce, alignées par
    /// construction. `None` hors de la table, ou si la région n'est pas en mètres.
    #[must_use]
    pub fn cells(&self, rank: usize) -> Option<Cells> {
        let desc = self.descs.get(rank)?;
        if !self.placements[rank].rigid {
            return None;
        }
        // La table vient d'un fichier : une boîte dégénérée ne va pas à la physique.
        let sound = |desc: &DeformRegionDesc| {
            Lattice::new(desc.res, desc.obb_center, desc.obb_half, desc.obb_rot)
        };
        sound(desc)?;
        if desc.flags & region_flags::TILED == 0 {
            return Some(Cells {
                center: desc.obb_center,
                half: desc.obb_half,
                rotation: desc.obb_rot,
                resolution: desc.res,
                thickness: desc.thickness,
                max_disp: desc.max_disp,
            });
        }
        let (mut low, mut high) = ([f32::MAX; 3], [f32::MIN; 3]);
        for tile in self.descs.iter().filter(|other| same_piece(desc, other)) {
            sound(tile)?;
            for c in 0..3 {
                low[c] = low[c].min(tile.obb_center[c] - tile.obb_half[c]);
                high[c] = high[c].max(tile.obb_center[c] + tile.obb_half[c]);
            }
        }
        Some(Cells {
            center: core::array::from_fn(|c| (low[c] + high[c]) * 0.5),
            half: core::array::from_fn(|c| (high[c] - low[c]) * 0.5),
            rotation: desc.obb_rot,
            resolution: core::array::from_fn(|c| {
                let cell = 2.0 * desc.obb_half[c] / f32::from(desc.res[c] - 1);
                // Au-delà de 255 nœuds, la conversion plafonne : la cellule d'agrégation grandit, rien ne se perd.
                ((high[c] - low[c]) / cell + 1.5) as u8
            }),
            thickness: desc.thickness,
            max_disp: desc.max_disp,
        })
    }

    /// Donne à chaque région sa part, son matériau et le corps qui la porte, et les juge. `None` d'un matériau le refuse ; `None`
    /// d'un corps laisse la région sans voisine (A415), comme un espace qui n'est pas rigide.
    ///
    /// # Erreurs
    ///
    /// Le rang de la première région refusée, et sa cause ; `None` : son matériau est inconnu.
    pub fn build(
        &self,
        part: impl Fn(usize) -> u16,
        material: impl Fn(usize) -> Option<DeformMaterial>,
        body: impl Fn(usize) -> Option<u32>,
    ) -> Result<DeformDefinition, (usize, Option<RegionError>)> {
        let mut regions = Vec::with_capacity(self.descs.len());
        for (rank, desc) in self.descs.iter().enumerate() {
            let desc = DeformRegionDesc {
                part: part(rank),
                ..*desc
            };
            let material = material(rank).ok_or((rank, None))?;
            regions.push(
                RegionDef::from_table(&desc, &material, &self.anchors, self.samples[rank].clone())
                    .map_err(|error| (rank, Some(error)))?,
            );
        }
        let places = self
            .placements
            .iter()
            .enumerate()
            .map(|(rank, place)| {
                body(rank).filter(|_| place.rigid).map(|body| RegionPlace {
                    to_asset: place.to_asset,
                    to_region: place.to_region,
                    body,
                })
            })
            .collect();
        DeformDefinition::new(regions)
            .and_then(|definition| definition.with_places(places))
            .and_then(|definition| definition.with_seams(&self.seams))
            .map_err(|error| (0, Some(error)))
    }
}

/// Deux régions couvrent la même pièce : la même, ou deux tuiles d'un même pavage.
fn same_piece(a: &DeformRegionDesc, b: &DeformRegionDesc) -> bool {
    a.name_hash == b.name_hash
        || (a.flags & b.flags & region_flags::TILED != 0
            && (a.part, a.root_node) == (b.part, b.root_node))
}

/// Le masque d'ancrages d'une région dans la table commune ; `None` s'il en sort.
pub(crate) fn anchor_mask<'a>(desc: &DeformRegionDesc, table: &'a [u8]) -> Option<&'a [u8]> {
    let start = desc.anchor_mask_offset as usize;
    let end = start.checked_add(desc.node_count.div_ceil(8) as usize)?;
    table.get(start..end)
}

/// Sépare la transformation d'un node racine en un repère rigide et son échelle.
fn place(root: u32, world: &Affine) -> (Placement, f32) {
    let column = |c: usize| [0, 1, 2].map(|r| world.linear[r][c]);
    let dot = |a: [f64; 3], b: [f64; 3]| a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    let (x, y, z) = (column(0), column(1), column(2));
    let scale = dot(x, x).sqrt();
    let slack = UNIFORM * scale * scale;
    let even = [y, z]
        .iter()
        .all(|v| (dot(*v, *v) - scale * scale).abs() <= 2.0 * slack);
    let square = [(x, y), (y, z), (z, x)]
        .iter()
        .all(|(a, b)| dot(*a, *b).abs() <= slack);
    let volume = x[0] * (y[1] * z[2] - y[2] * z[1])
        + x[1] * (y[2] * z[0] - y[0] * z[2])
        + x[2] * (y[0] * z[1] - y[1] * z[0]);
    let rigid = even && square && volume > 0.0;
    let factor = if rigid && (scale - 1.0).abs() > UNIT {
        scale
    } else {
        1.0
    };
    let to_asset = Affine {
        linear: world.linear.map(|row| row.map(|v| v / factor)),
        translation: world.translation,
    };
    let (to_asset, to_region) = match to_asset.inverse() {
        Some(inverse) => (to_asset, inverse),
        // Le compilateur a retenu l'espace de l'asset (ADR-234) : ici de même.
        None => (Affine::IDENTITY, Affine::IDENTITY),
    };
    (
        Placement {
            root,
            to_asset,
            to_region,
            rigid,
        },
        factor as f32,
    )
}

/// Range chaque sommet du niveau de détail 0 dans sa région, à sa position de repos, rangs croissants. Un sommet que
/// plusieurs nodes posent garde la place du premier.
fn collect(
    nodes: &[NodeDesc],
    world: &[Affine],
    geometry: &DecodedGeometry,
    placements: &[Placement],
    samples: &mut [Vec<Sample>],
) {
    let mut seen = vec![false; geometry.vertices.len()];
    for (node, world) in nodes.iter().zip(world) {
        if node.lod_mask & 1 == 0 {
            continue;
        }
        for mesh in node.meshes() {
            let Some(mesh) = geometry.meshes.get(mesh as usize) else {
                continue;
            };
            let first = mesh.vertex_offset as usize;
            let range = first..first.saturating_add(mesh.vertex_count as usize);
            let Some(vertices) = geometry.vertices.get(range) else {
                continue;
            };
            for (rank, vertex) in (first..).zip(vertices) {
                let region = usize::from(vertex.region);
                if region >= samples.len() || seen[rank] {
                    continue;
                }
                seen[rank] = true;
                let at = world.apply(vertex.position.map(f64::from));
                samples[region].push(Sample {
                    vertex: rank as u32,
                    position: placements[region].to_region.apply(at).map(|c| c as f32),
                });
            }
        }
    }
    for list in samples {
        list.sort_unstable_by_key(|sample| sample.vertex);
    }
}
