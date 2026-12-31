//! Commande `deform` : une suite d'impacts sur un asset, sans lancer le jeu (R-830).
//!
//! Le champ est celui du jeu : même magasin, même noyau, même arrondi de l'impact au format du réseau. L'empreinte affichée se
//! compare à celle qu'`axion_deform_digest` rend.
//!
//! Les régions sont celles que le compilateur a écrites (`DEFM`), leurs ancrages et le poids de chaque sommet compris. Sans elles, ou
//! si une dimension est demandée, une région unique couvre la boîte de l'asset au repos, et tous les sommets la suivent.

use crate::CliError;
use ax_asset::a3d::{
    decode_deform, decode_structure, A3dFile, A3dLimits, DecodedGeometry, DeformSection,
    SectionMask, SectionTag,
};
use ax_asset::deform::Affine;
use ax_asset::load::decode_sections;
use ax_deform::surface::{move_vertex, plastic_displacement};
use ax_deform::{
    tear, Clock, CompiledRegions, DeformDefinition, DeformMaterial, DeformSettings, DeformStore,
    RegionDef, RuptureCause, Serial,
};
use ax_det::impact::MIN_CONTACT_AREA;
use ax_det::{DentMaterial, QuantizedImpact, Step3};
use ax_model::config::{self, ConfigScope, ConfigValue};
use ax_model::dm::geometry::{Vertex, NO_REGION_U8};
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{ImpactDesc, NO_AUTHOR, NO_INDEX};
use ax_model::dm::integrity::{region_flags, DeformRegionDesc};
use ax_model::dm::material::{torn_variant, MaterialDesc, TORN_SUFFIX};
use ax_model::dm::scene::NodeDesc;
use ax_scene::rest_draws;
use core::fmt::Write as _;
use std::collections::BTreeSet;
use std::sync::Arc;

/// Plus petite demi-épaisseur de la boîte, en mètres : une tôle plate a aussi une région.
const MIN_HALF: f32 = 0.005;

/// Un impact demandé, dans l'espace de l'asset.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ImpactArgs {
    /// Le point, en mètres.
    pub point: [f32; 3],
    /// La normale sortante de la pièce ; sa longueur ne compte pas.
    pub normal: [f32; 3],
    /// L'énergie qui va à la déformation (`E_def`), en joules.
    pub energy: f32,
    /// Le rayon de l'indenteur, en mètres.
    pub radius: f32,
    /// La contrainte au centre, en pascals ; sans elle, la pression d'indentation du matériau.
    pub stress: Option<f32>,
}

/// Ce que `deform` demande.
#[derive(Debug, Clone, PartialEq)]
pub struct DeformArgs {
    /// Le conteneur.
    pub file: String,
    /// L'OBJ écrit.
    pub output: String,
    /// Les impacts, dans leur ordre.
    pub impacts: Vec<ImpactArgs>,
    /// Nœuds par axe de la région unique ; `None` : [`DEFAULT_RESOLUTION`] s'il en faut une.
    ///
    /// Une seule de ces trois dimensions données remplace les régions compilées par la région unique.
    pub resolution: Option<[u8; 3]>,
    /// Son épaisseur de tôle, en mètres ; `None` : [`DEFAULT_THICKNESS`].
    pub thickness: Option<f32>,
    /// Son déplacement au plus, en mètres ; `None` : la moitié de la plus petite dimension (R-1211).
    pub max_disp: Option<f32>,
    /// Toutes les régions peuvent se déchirer (R-1280).
    pub tear: bool,
}

/// Nœuds par axe de la région unique, sans réglage.
pub const DEFAULT_RESOLUTION: [u8; 3] = [12, 8, 12];

/// Épaisseur de la région unique, sans réglage, en mètres.
pub const DEFAULT_THICKNESS: f32 = 0.001;

/// L'acier générique du moteur (R-1032), sa pression d'indentation par la relation de Tabor (R-1038).
pub const GENERIC_STEEL: DeformMaterial = DeformMaterial {
    dent: DentMaterial {
        hardness_pressure: 7.5e8,
        deformation_resistance: 1.0,
        spread_factor: 1.0,
        thickness_spread: 1.0,
        yield_strength: 2.5e8,
        plasticity: 0.8,
    },
    damping: 0.1,
    elasticity: 0.2,
    fracture_strength: 4.0e8,
};

/// Un asset déformé : ce qu'il y a à dire, et l'OBJ.
#[derive(Debug, Clone, PartialEq)]
pub struct Deformed {
    /// Le compte rendu.
    pub lines: Vec<String>,
    /// Le modèle, au niveau de détail 0 et au repos, déformé.
    pub obj: String,
    /// L'empreinte de chaque région marquée, rangs croissants ; vide si le champ est intact.
    pub digests: Vec<(u16, u64)>,
}

/// Un sommet au repos, dans l'espace de l'asset.
#[derive(Debug, Clone, Copy)]
struct Corner {
    position: [f32; 3],
    normal: [f32; 3],
    /// Sa région, et la part du champ qu'il suit.
    region: Option<usize>,
    weight: f32,
}

/// Les régions de l'asset, et où elles sont.
struct Regions {
    definition: Arc<DeformDefinition>,
    /// Le nom de chaque région ; vide pour la région unique.
    names: Vec<String>,
    /// De l'asset à l'espace de chaque région, et retour.
    places: Vec<(Affine, Affine)>,
}

/// Applique les impacts à l'asset d'un conteneur.
///
/// # Errors
///
/// [`CliError::Container`] et [`CliError::Scene`] si le conteneur est invalide ; [`CliError::Usage`] si l'asset n'a rien à
/// déformer, ou si une région ou un impact sont hors bornes.
pub fn deform(bytes: &[u8], limits: A3dLimits, args: &DeformArgs) -> Result<Deformed, CliError> {
    let usage = |text: String| CliError::Usage(text);
    let file = A3dFile::open(bytes, limits).map_err(CliError::Container)?;
    let sections = SectionMask::of(&[
        SectionTag::NODE,
        SectionTag::GEOM,
        SectionTag::MATL,
        SectionTag::TEXR,
    ]);
    let decoded = decode_sections(&file, sections).map_err(CliError::Container)?;
    let geometry = &decoded.geometry;
    let draws = rest_draws(&decoded.nodes, geometry.meshes.len()).map_err(CliError::Scene)?;

    // Ce que le jeu dessine d'une pièce abîmée : la version découpée d'un mesh, quand le compilateur en a écrit une.
    let mut drawn: Vec<usize> = (0..geometry.meshes.len()).collect();
    if let Some(section) = read_section(&file)? {
        section
            .check_refined(&geometry.meshes)
            .map_err(CliError::Container)?;
        for entry in &section.refined {
            drawn[entry.source as usize] = entry.refined as usize;
        }
    }

    // Le modèle au repos, dans l'espace de l'asset. Une face garde le matériau de son mesh.
    let mut corners: Vec<Corner> = Vec::new();
    let mut faces: Vec<([usize; 3], u16)> = Vec::new();
    for draw in &draws {
        let mesh = &geometry.meshes[drawn[draw.mesh as usize]];
        let base = corners.len();
        let first = mesh.vertex_offset as usize;
        corners.extend(
            geometry.vertices[first..first + mesh.vertex_count as usize]
                .iter()
                .map(|vertex| placed(vertex, &draw.model)),
        );
        let first = mesh.index_offset as usize;
        faces.extend(
            geometry.indices[first..first + mesh.index_count as usize]
                .chunks_exact(3)
                .map(|t| ([t[0], t[1], t[2]].map(|i| base + i as usize), mesh.material)),
        );
    }
    if corners.is_empty() {
        return Err(usage("l'asset n'a aucun mesh à déformer".to_owned()));
    }

    let compiled =
        if args.resolution.is_some() || args.thickness.is_some() || args.max_disp.is_some() {
            None
        } else {
            read_regions(&file, &decoded.nodes, geometry, args.tear)?
        };
    let regions = match compiled {
        Some(regions) => regions,
        None => {
            for corner in &mut corners {
                (corner.region, corner.weight) = (Some(0), 1.0);
            }
            let region = region_around(&corners, args)?;
            Regions {
                definition: Arc::new(
                    DeformDefinition::new(vec![region])
                        .map_err(|error| usage(format!("région : {error}")))?,
                ),
                names: Vec::new(),
                places: vec![(Affine::IDENTITY, Affine::IDENTITY)],
            }
        }
    };
    let definition = &regions.definition;
    let mut store = DeformStore::new(settings(args.tear));
    let handle = Handle::new(0, 1);
    store.declare(handle, Arc::clone(definition), Clock::Simulation);
    for (rank, impact) in args.impacts.iter().enumerate() {
        let refused = |error: ax_det::ImpactError| usage(format!("impact {} : {error}", rank + 1));
        // La région la plus proche du choc le reçoit ; la première à égalité.
        let distance = |region: usize| {
            let at = to_region(&regions.places[region], impact.point);
            definition.regions()[region].distance2(at)
        };
        let nearest = (0..definition.regions().len())
            .min_by(|a, b| distance(*a).total_cmp(&distance(*b)))
            .expect("une région au moins");
        let mut local = *impact;
        let (to_asset, to_region_) = &regions.places[nearest];
        local.point = apply(to_region_, impact.point);
        // Une normale suit la transposée de l'inverse.
        local.normal = transposed(to_asset, impact.normal);
        let mut wanted = desc(&local, 0);
        wanted.region = nearest as u16;
        // Le même chemin que le serveur : la région, ses tuiles et les pièces d'à côté (ADR-245 D7, A415).
        wanted.seq = rank as u32 + 1;
        store.queue_tiled(
            handle,
            QuantizedImpact::from_desc(&wanted).map_err(refused)?,
        );
        // Un impact à la fois : la file est bornée, la suite ne l'est pas.
        store.step(Clock::Simulation, 0.0, None, &Serial);
    }

    let fields = shown_fields(&store, handle, definition);

    // Une face est déchirée si ses trois sommets sont d'une même région et que la cellule de son milieu l'est.
    let materials = &decoded.materials;
    let torn_faces: Vec<bool> = faces
        .iter()
        .map(|(face, _)| {
            let [a, b, c] = face.map(|i| corners[i]);
            let Some(region) = a
                .region
                .filter(|_| a.region == b.region && b.region == c.region)
            else {
                return false;
            };
            let middle =
                core::array::from_fn(|i| (a.position[i] + b.position[i] + c.position[i]) / 3.0);
            let at = to_region(&regions.places[region], middle);
            let cell = tear::cell_of(&definition.regions()[region], at);
            tear::is_torn(&fields[region].1, cell)
        })
        .collect();

    let mut moves = vec![(0.0f32, 0usize, 0usize); fields.len()];
    let mut inverted = 0usize;
    for corner in &mut corners {
        let Some(region) = corner.region else {
            continue;
        };
        let (nodes, torn) = &fields[region];
        let def = &definition.regions()[region];
        let (to_asset, to_region_) = &regions.places[region];
        let at = apply(to_region_, corner.position);
        let moved = move_vertex(
            def.lattice(),
            |node| plastic_displacement(def, nodes, node),
            at,
            unit(transposed(to_asset, corner.normal)),
            corner.weight,
        );
        let gap = tear::separation(def, nodes, torn, at).unwrap_or_default();
        let shift: [f32; 3] =
            core::array::from_fn(|c| moved.position[c] - at[c] + gap[c] * corner.weight);
        let distance = length(shift);
        let count = &mut moves[region];
        count.0 = count.0.max(distance);
        count.1 += usize::from(distance > 0.0);
        count.2 += 1;
        inverted += usize::from(moved.inverted);
        if distance > 0.0 {
            corner.position = apply(to_asset, core::array::from_fn(|c| at[c] + shift[c]));
            corner.normal = unit(transposed(to_region_, moved.normal));
        }
    }

    let digests: Vec<(u16, u64)> = store
        .digest(handle)
        .unwrap_or_default()
        .iter()
        .map(|region| (region.region, region.digest))
        .collect();
    let mut ruptures = Vec::new();
    store.take_ruptures(&mut ruptures);
    let mut lines = report(args, &regions, &moves, &digests, &fields);
    for rupture in &ruptures {
        let cause = match rupture.cause {
            RuptureCause::Torn => "région rompue, trop de cellules déchirées (R-1282)",
            RuptureCause::Overload => "rupture dépassée sans déchirure (R-1283)",
        };
        lines.push(format!(
            "  région {} : {cause} ; {:.0} J au-delà, {:.3e} Pa au plus",
            rupture.region, rupture.energy, rupture.stress
        ));
    }
    if torn_faces.contains(&true) {
        lines.extend(edge_notes(&faces, &torn_faces, materials));
    }
    if inverted > 0 {
        lines.push(format!(
            "  avertissement : {inverted} sommet(s) dans une cellule retournée, normale de repos gardée (R-1201)"
        ));
    }
    Ok(Deformed {
        lines,
        obj: write_obj(&corners, &faces, &torn_faces, materials),
        digests,
    })
}

/// La section `DEFM` du conteneur ; `None` s'il n'en porte pas.
pub(crate) fn read_section(file: &A3dFile<'_>) -> Result<Option<DeformSection>, CliError> {
    file.section(SectionTag::DEFM)
        .map_err(CliError::Container)?
        .map(|bytes| decode_deform(&bytes).map_err(CliError::Container))
        .transpose()
}

/// Les régions que le compilateur a écrites ; `None` si l'asset n'en porte pas.
fn read_regions(
    file: &A3dFile<'_>,
    nodes: &[NodeDesc],
    geometry: &DecodedGeometry,
    tear: bool,
) -> Result<Option<Regions>, CliError> {
    let Some(section) = read_section(file)?.filter(|section| !section.regions.is_empty()) else {
        return Ok(None);
    };
    let parts = match file
        .section(SectionTag::STRC)
        .map_err(CliError::Container)?
    {
        Some(bytes) => decode_structure(&bytes).map_err(CliError::Container)?.parts,
        None => Vec::new(),
    };
    let mut compiled = CompiledRegions::new(section, &parts, nodes, Some(geometry))
        .map_err(|error| CliError::Usage(error.to_string()))?;
    if tear {
        compiled.allow_tear();
    }
    let definition = compiled
        .build(
            |rank| compiled.descs()[rank].part,
            |_| Some(GENERIC_STEEL),
            // L'asset au repos est d'un seul tenant : la commande ne connaît pas les joints d'une definition.
            |_| Some(0),
        )
        .map_err(|(rank, error)| {
            CliError::Usage(format!(
                "région {rank} : {}",
                error.map_or_else(|| "matériau inconnu".to_owned(), |error| error.to_string())
            ))
        })?;
    Ok(Some(Regions {
        definition: Arc::new(definition),
        names: compiled.names().to_vec(),
        places: compiled
            .placements()
            .iter()
            .map(|place| (place.to_asset, place.to_region))
            .collect(),
    }))
}

/// Ce qu'il y a à dire de chaque région qui a bougé.
fn report(
    args: &DeformArgs,
    regions: &Regions,
    moves: &[(f32, usize, usize)],
    digests: &[(u16, u64)],
    fields: &[(Vec<Step3>, Vec<u8>)],
) -> Vec<String> {
    let definitions = regions.definition.regions();
    let shape = |rank: usize| {
        let [x, y, z] = definitions[rank].lattice().res();
        format!("{x} × {y} × {z} nœuds")
    };
    let impacts = args.impacts.len();
    let mut lines = vec![if regions.names.is_empty() {
        format!(
            "{impacts} impact(s) sur une région de {}, acier générique",
            shape(0)
        )
    } else {
        format!(
            "{impacts} impact(s) sur {} région(s) compilée(s), acier générique",
            definitions.len()
        )
    }];
    if digests.is_empty() {
        lines.push("  champ intact : aucun impact n'a laissé de trace".to_owned());
    }
    let limit = GENERIC_STEEL.dent.yield_strength;
    for (rank, impact) in args.impacts.iter().enumerate() {
        if let Some(stress) = impact.stress.filter(|stress| *stress <= limit) {
            lines.push(format!(
                "  impact {} : {stress:.3e} Pa, sous la limite d'élasticité ({limit:.3e} Pa) : il ne plie rien",
                rank + 1
            ));
        }
    }
    for (rank, digest) in digests {
        let rank = usize::from(*rank);
        if let Some(name) = regions.names.get(rank) {
            lines.push(format!("  région {rank} « {name} », {}", shape(rank)));
        }
        let (deepest, moved, all) = moves[rank];
        lines.push(format!(
            "  déplacement : {deepest:.4} m au plus (borne {:.4} m), {moved} sommet(s) sur {all}",
            definitions[rank].law().max_disp(),
        ));
        lines.push(format!("  empreinte du champ : {digest:016x}"));
    }
    for (rank, (_, torn)) in fields.iter().enumerate() {
        let count = tear::torn_count(torn);
        if count > 0 {
            lines.push(format!(
                "  région {rank} : {count} cellule(s) déchirée(s) sur {}",
                definitions[rank].cell_count()
            ));
        }
    }
    lines
}

/// Dit, pour chaque matériau déchiré, sa variante « bord déchiré », ou qu'il n'en a pas (R-1281).
fn edge_notes(
    faces: &[([usize; 3], u16)],
    torn: &[bool],
    materials: &[MaterialDesc],
) -> Vec<String> {
    let used: BTreeSet<u16> = faces
        .iter()
        .zip(torn)
        .filter(|(_, torn)| **torn)
        .map(|((_, material), _)| *material)
        .collect();
    used.into_iter()
        .map(|material| match torn_variant(materials, usize::from(material)) {
            Some(edge) => format!("  matériau {material} : bord déchiré, matériau {edge}"),
            None => format!(
                "  matériau {material} : aucun bord déchiré déclaré (« <nom>{TORN_SUFFIX} »), il reste le même"
            ),
        })
        .collect()
}

/// La part admise de cellules déchirées, au défaut du registre (R-430).
fn tear_max_share() -> f32 {
    let option = ConfigScope::ALL
        .into_iter()
        .find_map(|scope| config::find(scope, "deformation.tear_max_cells_per_region"));
    match option.map(|option| &option.default) {
        Some(ConfigValue::Float(share)) => *share as f32,
        other => unreachable!("option absente du registre : {other:?}"),
    }
}

/// Un point, d'un repère à l'autre.
fn apply(affine: &Affine, point: [f32; 3]) -> [f32; 3] {
    if *affine == Affine::IDENTITY {
        return point;
    }
    affine.apply(point.map(f64::from)).map(|c| c as f32)
}

/// Un point de l'asset, dans l'espace d'une région.
fn to_region(place: &(Affine, Affine), point: [f32; 3]) -> [f32; 3] {
    apply(&place.1, point)
}

/// Une normale passe d'un repère à l'autre par la transposée de l'inverse ; `inverse` est la transformation de retour.
fn transposed(inverse: &Affine, normal: [f32; 3]) -> [f32; 3] {
    core::array::from_fn(|c| {
        (0..3)
            .map(|r| inverse.linear[r][c] * f64::from(normal[r]))
            .sum::<f64>() as f32
    })
}

/// Une direction de longueur 1 ; celle qui n'en a pas reste nulle.
fn unit(v: [f32; 3]) -> [f32; 3] {
    let norm = length(v);
    if norm > 0.0 {
        v.map(|c| c / norm)
    } else {
        v
    }
}

/// Un magasin sans plafond, qui ne garde que le plastique.
fn settings(tear: bool) -> DeformSettings {
    DeformSettings {
        enabled: true,
        max_bytes: usize::MAX,
        max_assembly_bytes: usize::MAX,
        max_deformed: usize::MAX,
        max_residuals: 0,
        elastic_release_s: 0.0,
        tear,
        tear_max_share: tear_max_share(),
        shown: false,
        record: false,
    }
}

/// Le champ de chaque région et ses cellules déchirées, tels que le jeu les dessine : un nœud de couture sous son propriétaire
/// (R-2282). L'empreinte, elle, reste celle du champ autoritatif.
fn shown_fields(
    store: &DeformStore,
    handle: Handle,
    definition: &DeformDefinition,
) -> Vec<(Vec<Step3>, Vec<u8>)> {
    let mut plastic = Vec::new();
    store.read_plastic(handle, &mut plastic);
    plastic.resize_with(definition.regions().len(), Vec::new);
    plastic
        .into_iter()
        .zip(definition.regions())
        .enumerate()
        .map(|(rank, (mut nodes, region))| {
            nodes.resize(region.lattice().node_count(), [0; 3]);
            (nodes, store.torn(handle, rank as u16))
        })
        .collect()
}

/// Une région sur la boîte des sommets, sans ancrage.
fn region_around(corners: &[Corner], args: &DeformArgs) -> Result<RegionDef, CliError> {
    let (mut low, mut high) = ([f32::MAX; 3], [f32::MIN; 3]);
    for corner in corners {
        for c in 0..3 {
            low[c] = low[c].min(corner.position[c]);
            high[c] = high[c].max(corner.position[c]);
        }
    }
    let half: [f32; 3] = core::array::from_fn(|c| ((high[c] - low[c]) * 0.5).max(MIN_HALF));
    let resolution = args.resolution.unwrap_or(DEFAULT_RESOLUTION);
    let node_count: u32 = resolution.iter().map(|r| u32::from(*r)).product();
    let desc = DeformRegionDesc {
        name_hash: 0,
        root_node: 0,
        part: 0,
        res: resolution,
        flags: if args.tear {
            region_flags::ALLOW_TEAR
        } else {
            0
        },
        obb_center: core::array::from_fn(|c| (low[c] + high[c]) * 0.5),
        obb_half: half,
        obb_rot: [0.0, 0.0, 0.0, 1.0],
        thickness: args.thickness.unwrap_or(DEFAULT_THICKNESS),
        max_disp: args
            .max_disp
            .unwrap_or_else(|| half[0].min(half[1]).min(half[2])),
        anchor_mask_offset: 0,
        node_count,
        hull_binding_offset: 0,
        hull_binding_count: 0,
        material: 0,
        _pad: 0,
    };
    let anchors = vec![0u8; (node_count as usize).div_ceil(8)];
    RegionDef::new(&desc, &GENERIC_STEEL, &anchors)
        .map_err(|error| CliError::Usage(format!("région : {error}")))
}

/// L'impact, tel que C-41 et C-35 le donneraient au champ.
fn desc(impact: &ImpactArgs, rank: usize) -> ImpactDesc {
    let length = length(impact.normal);
    ImpactDesc {
        assembly: Handle::new(0, 1),
        other: Handle::new(0, 0),
        part: 0,
        zone: NO_INDEX,
        region: 0,
        _pad: 0,
        point_local: impact.point,
        // Une normale nulle le reste : l'arrondi la refuse.
        normal_local: impact.normal.map(|c| c / length.max(f32::MIN_POSITIVE)),
        tangent_local: [0.0; 3],
        energy: impact.energy,
        normal_energy: impact.energy,
        shear_energy: 0.0,
        deform_energy: impact.energy,
        stress: impact
            .stress
            .unwrap_or(GENERIC_STEEL.dent.hardness_pressure),
        indenter_radius: impact.radius,
        effective_mass: 0.0,
        contact_area: contact_area(impact),
        rel_speed: 0.0,
        material_self: 0,
        material_other: 0,
        author: NO_AUTHOR,
        seq: u32::try_from(rank + 1).unwrap_or(u32::MAX),
        source: 0,
        flags: 0,
        _pad2: 0,
    }
}

/// L'aire d'un contact par l'indentation (13.3bis) : `A = 2·√(π·R·V)`, `V = E / H`.
fn contact_area(impact: &ImpactArgs) -> f32 {
    let volume = impact.energy / GENERIC_STEEL.dent.hardness_pressure;
    let area = 2.0 * (core::f32::consts::PI * impact.radius * volume).sqrt();
    // Un choc nul a un point pour contact ; une énergie négative reste refusée par l'arrondi.
    if area > MIN_CONTACT_AREA {
        area
    } else {
        MIN_CONTACT_AREA
    }
}

/// Un sommet et sa normale, posés par la transformation de repos de leur node.
fn placed(vertex: &Vertex, model: &[f32; 12]) -> Corner {
    let axis = |column: usize| -> [f32; 3] { core::array::from_fn(|c| model[column * 3 + c]) };
    let (x, y, z, origin) = (axis(0), axis(1), axis(2), axis(3));
    let p = vertex.position;
    let position = core::array::from_fn(|c| x[c] * p[0] + y[c] * p[1] + z[c] * p[2] + origin[c]);
    // La normale suit la matrice des cofacteurs : juste sous une échelle inégale.
    let n = [0, 1, 2].map(|c| f32::from(vertex.normal[c]));
    let (a, b, c) = (cross(y, z), cross(z, x), cross(x, y));
    let turned: [f32; 3] = core::array::from_fn(|i| a[i] * n[0] + b[i] * n[1] + c[i] * n[2]);
    let norm = length(turned);
    Corner {
        position,
        normal: if norm > 0.0 {
            turned.map(|v| v / norm)
        } else {
            [0.0, 1.0, 0.0]
        },
        region: (vertex.region != NO_REGION_U8).then_some(usize::from(vertex.region)),
        weight: f32::from(vertex.def_w) / 255.0,
    }
}

fn cross(a: [f32; 3], b: [f32; 3]) -> [f32; 3] {
    [
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    ]
}

fn length(v: [f32; 3]) -> f32 {
    (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt()
}

/// L'OBJ. Quand la tôle est déchirée, chaque face dit le matériau de l'asset qu'elle porte : le sien, ou son bord déchiré.
fn write_obj(
    corners: &[Corner],
    faces: &[([usize; 3], u16)],
    torn: &[bool],
    materials: &[MaterialDesc],
) -> String {
    let mut obj = String::from("# axion-cli deform\no deformed\n");
    for corner in corners {
        let p = corner.position;
        let _ = writeln!(obj, "v {} {} {}", p[0], p[1], p[2]);
    }
    for corner in corners {
        let n = corner.normal;
        let _ = writeln!(obj, "vn {} {} {}", n[0], n[1], n[2]);
    }
    let grouped = torn.contains(&true);
    let mut current = None;
    for ((face, material), torn) in faces.iter().zip(torn) {
        if grouped {
            let edge = torn_variant(materials, usize::from(*material));
            let name = match (torn, edge) {
                (false, _) => format!("material_{material}"),
                (true, Some(edge)) => format!("material_{edge}"),
                (true, None) => format!("material_{material}{TORN_SUFFIX}"),
            };
            if current.as_ref() != Some(&name) {
                let _ = writeln!(obj, "usemtl {name}");
                current = Some(name);
            }
        }
        let [a, b, c] = face.map(|i| i + 1);
        let _ = writeln!(obj, "f {a}//{a} {b}//{b} {c}//{c}");
    }
    obj
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::compile_cmd::{compile_source, options};
    use ax_asset::import::SourceFormat;
    use ax_model::dm::integrity::SeamNodeDesc;

    /// Une plaque de `side × side` carrés de 10 cm, dans le plan XY, face à +Z.
    fn plate(side: u32) -> Vec<u8> {
        let mut obj = String::from("o plaque\nvn 0 0 1\n");
        for y in 0..=side {
            for x in 0..=side {
                writeln!(obj, "v {} {} 0", x as f32 * 0.1, y as f32 * 0.1).unwrap();
            }
        }
        for y in 0..side {
            for x in 0..side {
                let a = y * (side + 1) + x + 1;
                let (b, c, d) = (a + 1, a + side + 2, a + side + 1);
                writeln!(obj, "f {a}//1 {b}//1 {c}//1\nf {a}//1 {c}//1 {d}//1").unwrap();
            }
        }
        let options = options("plaque.obj", obj.as_bytes(), false);
        compile_source(obj.as_bytes(), SourceFormat::Obj, |_| None, &options)
            .expect("compilation")
            .bytes
    }

    fn request(energies: &[f32]) -> DeformArgs {
        DeformArgs {
            file: String::new(),
            output: String::new(),
            impacts: energies
                .iter()
                .map(|energy| ImpactArgs {
                    point: [0.5, 0.5, 0.0],
                    normal: [0.0, 0.0, 2.0],
                    energy: *energy,
                    radius: 0.1,
                    stress: None,
                })
                .collect(),
            resolution: Some([9, 9, 2]),
            thickness: Some(0.002),
            max_disp: Some(0.2),
            tear: false,
        }
    }

    fn run(args: &DeformArgs) -> Deformed {
        deform(&plate(10), A3dLimits::new(1 << 22), args).expect("déformée")
    }

    /// Les sommets d'un OBJ.
    fn points(obj: &str) -> Vec<[f32; 3]> {
        obj.lines()
            .filter_map(|line| line.strip_prefix("v "))
            .map(|line| {
                let mut c = line.split(' ').map(|c| c.parse().unwrap());
                core::array::from_fn(|_| c.next().unwrap())
            })
            .collect()
    }

    /// T-1391 (T-817) — la CLI enfonce la plaque au point frappé, le long de la normale, et ailleurs la laisse.
    #[test]
    fn t1391_un_choc_creuse_la_plaque_ou_il_tombe() {
        let hit = run(&request(&[200_000.0]));
        let points = points(&hit.obj);
        let near = |x: f32, y: f32| {
            *points
                .iter()
                .min_by(|a, b| {
                    let d = |p: &[f32; 3]| (p[0] - x).powi(2) + (p[1] - y).powi(2);
                    d(a).total_cmp(&d(b))
                })
                .unwrap()
        };
        assert!(near(0.5, 0.5)[2] < -0.01, "{:?}", near(0.5, 0.5));
        assert_eq!(near(0.0, 0.0), [0.0; 3]);
        assert!(points.iter().all(|p| p[2] >= -0.2 && p[2] <= 0.0));
        assert_eq!(hit.digests.len(), 1);
        assert_eq!(hit.obj.matches("\nf ").count(), 200);
    }

    /// T-1391 — une contrainte sous la limite d'élasticité ne plie rien, et la CLI dit pourquoi : l'impact et les deux valeurs.
    #[test]
    fn t1391_un_impact_trop_faible_dit_pourquoi_il_ne_plie_rien() {
        let mut args = request(&[200_000.0, 200_000.0]);
        args.impacts[1].stress = Some(3.0e5);
        let forte = run(&args);
        let dit = |deformed: &Deformed| -> Vec<String> {
            let mut lines = deformed.lines.clone();
            lines.retain(|line| line.contains("limite d'élasticité"));
            lines
        };
        let attendu =
            "  impact 2 : 3.000e5 Pa, sous la limite d'élasticité (2.500e8 Pa) : il ne plie rien";
        assert_eq!(dit(&forte), [attendu]);
        assert_eq!(forte.digests.len(), 1);

        args.impacts.remove(0);
        let faible = run(&args);
        assert!(faible.digests.is_empty());
        assert_eq!(dit(&faible), [attendu.replace("impact 2", "impact 1")]);
        assert!(dit(&run(&request(&[200_000.0]))).is_empty());
    }

    /// T-1391 — la même suite donne le même champ que le magasin du jeu nourri des impacts arrondis, d'un coup.
    #[test]
    fn t1391_la_cli_et_le_magasin_donnent_la_meme_empreinte() {
        let args = request(&[20_000.0, 900.0, 5_000.0]);
        let cli = run(&args);
        let mut store = DeformStore::new(DeformSettings {
            enabled: true,
            max_bytes: 1 << 20,
            max_assembly_bytes: 1 << 18,
            max_deformed: 8,
            max_residuals: 16,
            elastic_release_s: 5.0,
            tear: true,
            tear_max_share: 0.08,
            shown: true,
            record: false,
        });
        let corners = [[0.0; 3], [1.0, 1.0, 0.0]].map(|position| Corner {
            position,
            normal: [0.0; 3],
            region: None,
            weight: 0.0,
        });
        let region = region_around(&corners, &args).unwrap();
        let handle = Handle::new(4, 2);
        store.declare(
            handle,
            Arc::new(DeformDefinition::new(vec![region]).unwrap()),
            Clock::Simulation,
        );
        for (rank, impact) in args.impacts.iter().enumerate() {
            assert!(store.queue(
                handle,
                QuantizedImpact::from_desc(&desc(impact, rank)).unwrap()
            ));
        }
        store.step(Clock::Simulation, 0.05, None, &Serial);
        assert_eq!(
            vec![(0, store.digest(handle).unwrap()[0].digest)],
            cli.digests
        );
        // Et l'ordre compte dans l'empreinte : un seul des trois impacts n'en donne pas la même.
        assert_ne!(run(&request(&[20_000.0])).digests, cli.digests);
    }

    /// T-1391 — sans trace, le modèle ressort tel quel ; ce qui est hors bornes est refusé en le nommant.
    #[test]
    fn t1391_un_choc_nul_ne_change_rien_et_l_impossible_se_refuse() {
        let still = run(&request(&[0.0]));
        assert_eq!(still.digests, []);
        assert!(points(&still.obj).iter().all(|p| p[2] == 0.0));

        let refused = |change: &dyn Fn(&mut DeformArgs)| {
            let mut args = request(&[10.0]);
            change(&mut args);
            match deform(&plate(2), A3dLimits::new(1 << 22), &args) {
                Err(CliError::Usage(text)) => text,
                other => panic!("{other:?}"),
            }
        };
        assert!(refused(&|a| a.impacts[0].normal = [0.0; 3]).starts_with("impact 1"));
        assert!(refused(&|a| a.impacts[0].energy = -1.0).starts_with("impact 1"));
        assert!(refused(&|a| a.max_disp = Some(0.0)).starts_with("région"));
        assert!(refused(&|a| a.resolution = Some([1, 9, 2])).starts_with("région"));
    }

    /// Deux plaques de 1 m, l'une à l'origine, l'autre à 3 m : deux régions compilées.
    fn pair() -> Vec<u8> {
        let mut obj = String::from("vn 0 0 1\n");
        let mut base = 1;
        for (name, x0) in [("gauche", 0.0f32), ("droite", 3.0)] {
            writeln!(obj, "o {name}").unwrap();
            for y in 0..=10 {
                for x in 0..=10 {
                    writeln!(obj, "v {} {} 0", x0 + x as f32 * 0.1, y as f32 * 0.1).unwrap();
                }
            }
            for y in 0..10 {
                for x in 0..10 {
                    let a = base + y * 11 + x;
                    let (b, c, d) = (a + 1, a + 12, a + 11);
                    writeln!(obj, "f {a}//1 {b}//1 {c}//1\nf {a}//1 {c}//1 {d}//1").unwrap();
                }
            }
            base += 121;
        }
        let options = options("paire.obj", obj.as_bytes(), true);
        compile_source(obj.as_bytes(), SourceFormat::Obj, |_| None, &options)
            .expect("compilation")
            .bytes
    }

    fn compiled(energy: f32, x: f32, tear: bool) -> DeformArgs {
        let mut args = request(&[energy]);
        (args.resolution, args.thickness, args.max_disp) = (None, None, None);
        args.impacts[0].point[0] = x;
        args.impacts[0].radius = 0.3;
        args.tear = tear;
        args
    }

    fn deformed(args: &DeformArgs) -> Deformed {
        deform(&pair(), A3dLimits::new(1 << 24), args).expect("déformée")
    }

    /// T-1745 (R-830, R-2282) — la commande montre ce que le jeu dessine : à la couture de deux tuiles, le nœud du propriétaire,
    /// et non ce que chaque tuile a gardé pour elle.
    #[test]
    fn t1745_la_cli_lit_les_coutures_recousues() {
        const RES: [u8; 3] = [9, 5, 9];
        let tile = |x: f32| {
            let nodes: u32 = RES.iter().map(|r| u32::from(*r)).product();
            let desc = DeformRegionDesc {
                name_hash: 1,
                root_node: 0,
                part: 0,
                res: RES,
                flags: region_flags::TILED,
                obb_center: [x, 0.0, 0.0],
                obb_half: [1.0, 0.5, 1.0],
                obb_rot: [0.0, 0.0, 0.0, 1.0],
                thickness: 0.002,
                max_disp: 0.4,
                anchor_mask_offset: 0,
                node_count: nodes,
                hull_binding_offset: 0,
                hull_binding_count: 0,
                material: 0,
                _pad: 0,
            };
            RegionDef::new(
                &desc,
                &GENERIC_STEEL,
                &vec![0; (nodes as usize).div_ceil(8)],
            )
            .expect("tuile")
        };
        // La face commune : x au bout de la première tuile, x = 0 chez la seconde.
        let row = usize::from(RES[0]);
        let shared: Vec<(usize, usize)> = (0..usize::from(RES[1]) * usize::from(RES[2]))
            .map(|line| (line * row + row - 1, line * row))
            .collect();
        let seams: Vec<SeamNodeDesc> = shared
            .iter()
            .map(|(owner, node)| SeamNodeDesc {
                region: 1,
                node: *node as u16,
                owner_region: 0,
                owner_node: *owner as u16,
            })
            .collect();
        let definition = DeformDefinition::new(vec![tile(0.0), tile(2.0)])
            .and_then(|definition| definition.with_seams(&seams))
            .expect("definition");
        let definition = Arc::new(definition);
        let mut store = DeformStore::new(settings(false));
        let handle = Handle::new(0, 1);
        store.declare(handle, Arc::clone(&definition), Clock::Simulation);
        let hit = ImpactArgs {
            point: [0.95, 0.5, 0.0],
            normal: [0.0, 1.0, 0.0],
            energy: 4.0e6,
            radius: 0.4,
            stress: None,
        };
        // Mis en attente sur la première tuile seulement, comme si la mémoire de la seconde avait manqué.
        let impact = QuantizedImpact::from_desc(&desc(&hit, 0)).expect("impact");
        assert!(store.queue(handle, impact));
        store.step(Clock::Simulation, 0.0, None, &Serial);

        let gap = |fields: [&[Step3]; 2]| {
            let regions = definition.regions();
            shared
                .iter()
                .map(|(owner, node)| {
                    let a = plastic_displacement(&regions[0], fields[0], *owner);
                    let b = plastic_displacement(&regions[1], fields[1], *node);
                    length(core::array::from_fn(|c| a[c] - b[c]))
                })
                .fold(0.0, f32::max)
        };
        let raw = [0, 1].map(|region| store.plastic(handle, region).expect("région"));
        let apart = gap([&raw[0], &raw[1]]);
        assert!(apart > 0.01, "le choc doit séparer les bords : {apart} m");
        let shown = shown_fields(&store, handle, &definition);
        assert_eq!(gap([&shown[0].0, &shown[1].0]), 0.0);
    }

    /// T-1549 — les régions compilées servent : un choc ne marque que la plus proche ; une dimension demandée revient à la
    /// région unique.
    #[test]
    fn t1549_la_cli_lit_les_regions_compilees() {
        let hit = deformed(&compiled(4.0e6, 3.5, false));
        assert_eq!(hit.digests.len(), 1, "{:?}", hit.lines);
        assert!(
            hit.lines[0].contains("2 région(s) compilée(s)"),
            "{:?}",
            hit.lines
        );
        for p in points(&hit.obj) {
            if p[0] < 2.0 {
                assert_eq!(p[2], 0.0, "{p:?}");
            }
        }
        let low = |deformed: &Deformed| {
            points(&deformed.obj)
                .iter()
                .map(|p| p[2])
                .fold(0.0, f32::min)
        };
        assert!(low(&hit) < -0.01, "{}", low(&hit));
        // Le même choc sur l'autre plaque : la même empreinte de champ, un autre rang.
        let other = deformed(&compiled(4.0e6, 0.5, false));
        assert_eq!(other.digests.len(), 1);
        assert_ne!(other.digests[0].0, hit.digests[0].0);
        let mut single = compiled(4.0e6, 3.5, false);
        single.resolution = Some([9, 9, 2]);
        assert!(deformed(&single).lines[0].contains("sur une région"));
    }

    /// T-1628 (A416) — une tôle d'un mètre en deux triangles n'a de sommet qu'à ses coins : sa version découpée montre le creux
    /// d'un choc en plein milieu, que le modèle de l'auteur ne peut pas montrer.
    #[test]
    fn t1628_une_tole_de_deux_triangles_montre_un_creux_en_son_milieu() {
        let obj = "o tole\nvn 0 0 1\nv 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nf 1//1 2//1 3//1\nf 1//1 3//1 4//1\n";
        let low = |added: u32| {
            let mut options = options("tole.obj", obj.as_bytes(), true);
            options.authored.deformation.max_added_triangles = added;
            let plate = compile_source(obj.as_bytes(), SourceFormat::Obj, |_| None, &options)
                .expect("compilation")
                .bytes;
            let hit = deform(
                &plate,
                A3dLimits::new(1 << 24),
                &compiled(4.0e6, 0.5, false),
            )
            .expect("déformée");
            assert_eq!(hit.digests.len(), 1, "le champ est marqué, découpe ou non");
            points(&hit.obj).iter().map(|p| p[2]).fold(0.0, f32::min)
        };
        assert_eq!(low(0), 0.0, "aucun sommet là où le choc tombe");
        assert!(low(20_000) < -0.01, "{}", low(20_000));
    }

    /// T-1549 — la déchirure se demande, se compte, ne change pas le champ, et se voit dans l'OBJ : ses faces changent de
    /// matériau, les autres gardent le leur.
    #[test]
    fn t1549_la_cli_montre_la_dechirure() {
        let whole = deformed(&compiled(4.0e6, 0.5, false));
        assert!(!whole.obj.contains("usemtl"));
        assert!(
            whole.lines.iter().any(|l| l.contains("R-1283")),
            "{:?}",
            whole.lines
        );
        let torn = deformed(&compiled(4.0e6, 0.5, true));
        assert_eq!(torn.digests, whole.digests);
        assert!(
            torn.lines.iter().any(|l| l.contains("déchirée(s) sur")),
            "{:?}",
            torn.lines
        );
        assert!(
            torn.lines.iter().any(|l| l.contains("aucun bord déchiré")),
            "{:?}",
            torn.lines
        );
        assert!(torn
            .obj
            .lines()
            .any(|l| l.starts_with("usemtl") && l.ends_with("_torn")));
        assert!(torn
            .obj
            .lines()
            .any(|l| l.starts_with("usemtl") && !l.ends_with("_torn")));
        assert_eq!(torn.obj.matches("\nf ").count(), 400);
        assert_ne!(points(&torn.obj), points(&whole.obj), "la fente s'ouvre");
    }

    /// T-1549 — le bord déchiré que l'asset déclare prend la place du sien.
    #[test]
    fn t1549_le_bord_declare_l_emporte() {
        let corner = Corner {
            position: [0.0; 3],
            normal: [0.0, 1.0, 0.0],
            region: Some(0),
            weight: 1.0,
        };
        let named = |name: &str| MaterialDesc {
            name_hash: ax_model::dm::scene::name_hash(name),
            ..MaterialDesc::read_le(&[0; MaterialDesc::BYTES])
        };
        let materials = [named("tôle"), named("vitre"), named("tôle_torn")];
        let faces = [
            ([0, 1, 2], 0),
            ([0, 1, 2], 0),
            ([0, 1, 2], 1),
            ([0, 1, 2], 1),
        ];
        let obj = write_obj(
            &[corner; 3],
            &faces,
            &[false, true, true, false],
            &materials,
        );
        let used: Vec<_> = obj.lines().filter(|l| l.starts_with("usemtl")).collect();
        assert_eq!(
            used,
            [
                "usemtl material_0",
                "usemtl material_2",
                "usemtl material_1_torn",
                "usemtl material_1"
            ]
        );
        let notes = edge_notes(&faces, &[false, true, true, false], &materials);
        assert_eq!(notes.len(), 2);
        assert!(notes[0].contains("matériau 2") && notes[1].contains("« <nom>_torn »"));
    }
}
