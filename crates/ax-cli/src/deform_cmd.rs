//! Commande `deform` : une suite d'impacts sur un asset, sans lancer le jeu (R-830).
//!
//! Le champ est celui du jeu : même magasin, même noyau, même arrondi de l'impact au format du réseau. L'empreinte affichée se
//! compare à celle qu'`axion_deform_digest` rend.
//!
//! La région est **une**, posée sur la boîte de l'asset au repos : la table `DEFM` que le compilateur écrit
//! n'est pas encore lue ici. Tous les sommets la suivent.

use crate::CliError;
use ax_asset::a3d::{A3dFile, A3dLimits, SectionMask, SectionTag};
use ax_asset::load::decode_sections;
use ax_deform::surface::{move_vertex, plastic_displacement};
use ax_deform::{
    Clock, DeformDefinition, DeformMaterial, DeformSettings, DeformStore, RegionDef, Serial,
};
use ax_det::impact::MIN_CONTACT_AREA;
use ax_det::{DentMaterial, QuantizedImpact};
use ax_model::dm::geometry::Vertex;
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{ImpactDesc, NO_AUTHOR, NO_INDEX};
use ax_model::dm::integrity::DeformRegionDesc;
use ax_scene::rest_draws;
use core::fmt::Write as _;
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
    /// Nœuds par axe.
    pub resolution: [u8; 3],
    /// Épaisseur de tôle, en mètres.
    pub thickness: f32,
    /// Déplacement au plus d'un nœud, en mètres ; sans lui, la moitié de la plus petite dimension (R-1211).
    pub max_disp: Option<f32>,
}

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
};

/// Un asset déformé : ce qu'il y a à dire, et l'OBJ.
#[derive(Debug, Clone, PartialEq)]
pub struct Deformed {
    /// Le compte rendu.
    pub lines: Vec<String>,
    /// Le modèle, au niveau de détail 0 et au repos, déformé.
    pub obj: String,
    /// L'empreinte du champ, `None` s'il est intact.
    pub digest: Option<u64>,
}

/// Applique les impacts à l'asset d'un conteneur.
///
/// # Errors
///
/// [`CliError::Container`] et [`CliError::Scene`] si le conteneur est invalide ; [`CliError::Usage`] si l'asset n'a rien à
/// déformer, ou si la région ou un impact sont hors bornes.
pub fn deform(bytes: &[u8], limits: A3dLimits, args: &DeformArgs) -> Result<Deformed, CliError> {
    let usage = |text: String| CliError::Usage(text);
    let file = A3dFile::open(bytes, limits).map_err(CliError::Container)?;
    let sections = SectionMask::of(&[SectionTag::NODE, SectionTag::GEOM]);
    let decoded = decode_sections(&file, sections).map_err(CliError::Container)?;
    let geometry = &decoded.geometry;
    let draws = rest_draws(&decoded.nodes, geometry.meshes.len()).map_err(CliError::Scene)?;

    // Le modèle au repos, dans l'espace de l'asset.
    let mut vertices: Vec<([f32; 3], [f32; 3])> = Vec::new();
    let mut faces: Vec<[usize; 3]> = Vec::new();
    for draw in &draws {
        let mesh = &geometry.meshes[draw.mesh as usize];
        let base = vertices.len();
        let first = mesh.vertex_offset as usize;
        vertices.extend(
            geometry.vertices[first..first + mesh.vertex_count as usize]
                .iter()
                .map(|vertex| placed(vertex, &draw.model)),
        );
        let first = mesh.index_offset as usize;
        faces.extend(
            geometry.indices[first..first + mesh.index_count as usize]
                .chunks_exact(3)
                .map(|t| [t[0], t[1], t[2]].map(|i| base + i as usize)),
        );
    }
    if vertices.is_empty() {
        return Err(usage("l'asset n'a aucun mesh à déformer".to_owned()));
    }

    let region = region_around(&vertices, args)?;
    let definition = Arc::new(
        DeformDefinition::new(vec![region]).map_err(|error| usage(format!("région : {error}")))?,
    );
    let mut store = DeformStore::new(DeformSettings {
        enabled: true,
        max_bytes: usize::MAX,
        max_assembly_bytes: usize::MAX,
        max_deformed: usize::MAX,
        max_residuals: 0,
        elastic_release_s: 0.0,
        shown: false,
        record: false,
    });
    let handle = Handle::new(0, 1);
    store.declare(handle, Arc::clone(&definition), Clock::Simulation);
    for (rank, impact) in args.impacts.iter().enumerate() {
        let rounded = QuantizedImpact::from_desc(&desc(impact, rank))
            .map_err(|error| usage(format!("impact {} : {error}", rank + 1)))?;
        // Un impact à la fois : la file est bornée, la suite ne l'est pas.
        store.queue(handle, rounded);
        store.step(Clock::Simulation, 0.0, None, &Serial);
    }

    let region = &definition.regions()[0];
    let nodes = store.plastic(handle, 0).unwrap_or_default();
    let at = |node: usize| {
        if nodes.is_empty() {
            [0.0; 3]
        } else {
            plastic_displacement(region, &nodes, node)
        }
    };
    let (mut deepest, mut moved_count, mut inverted) = (0.0f32, 0usize, 0usize);
    for (position, normal) in &mut vertices {
        let moved = move_vertex(region.lattice(), at, *position, *normal, 1.0);
        let shift = length(core::array::from_fn(|c| moved.position[c] - position[c]));
        deepest = deepest.max(shift);
        moved_count += usize::from(shift > 0.0);
        inverted += usize::from(moved.inverted);
        *position = moved.position;
        *normal = moved.normal;
    }

    let digest = store
        .digest(handle)
        .and_then(|digests| digests.first().map(|region| region.digest));
    let res = region.lattice().res();
    let mut lines = vec![
        format!(
            "{} impact(s) sur une région de {} × {} × {} nœuds, acier générique",
            args.impacts.len(),
            res[0],
            res[1],
            res[2]
        ),
        format!(
            "  déplacement : {deepest:.4} m au plus (borne {:.4} m), {moved_count} sommet(s) sur {}",
            region.law().max_disp(),
            vertices.len()
        ),
        match digest {
            Some(digest) => format!("  empreinte du champ : {digest:016x}"),
            None => "  champ intact : aucun impact n'a laissé de trace".to_owned(),
        },
    ];
    if inverted > 0 {
        lines.push(format!(
            "  avertissement : {inverted} sommet(s) dans une cellule retournée, normale de repos gardée (R-1201)"
        ));
    }
    Ok(Deformed {
        lines,
        obj: write_obj(&vertices, &faces),
        digest,
    })
}

/// Une région sur la boîte des sommets, sans ancrage.
fn region_around(
    vertices: &[([f32; 3], [f32; 3])],
    args: &DeformArgs,
) -> Result<RegionDef, CliError> {
    let (mut low, mut high) = ([f32::MAX; 3], [f32::MIN; 3]);
    for (position, _) in vertices {
        for c in 0..3 {
            low[c] = low[c].min(position[c]);
            high[c] = high[c].max(position[c]);
        }
    }
    let half: [f32; 3] = core::array::from_fn(|c| ((high[c] - low[c]) * 0.5).max(MIN_HALF));
    let node_count: u32 = args.resolution.iter().map(|r| u32::from(*r)).product();
    let desc = DeformRegionDesc {
        name_hash: 0,
        root_node: 0,
        part: 0,
        res: args.resolution,
        flags: 0,
        obb_center: core::array::from_fn(|c| (low[c] + high[c]) * 0.5),
        obb_half: half,
        obb_rot: [0.0, 0.0, 0.0, 1.0],
        thickness: args.thickness,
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
fn placed(vertex: &Vertex, model: &[f32; 12]) -> ([f32; 3], [f32; 3]) {
    let axis = |column: usize| -> [f32; 3] { core::array::from_fn(|c| model[column * 3 + c]) };
    let (x, y, z, origin) = (axis(0), axis(1), axis(2), axis(3));
    let p = vertex.position;
    let position = core::array::from_fn(|c| x[c] * p[0] + y[c] * p[1] + z[c] * p[2] + origin[c]);
    // La normale suit la matrice des cofacteurs : juste sous une échelle inégale.
    let n = [0, 1, 2].map(|c| f32::from(vertex.normal[c]));
    let (a, b, c) = (cross(y, z), cross(z, x), cross(x, y));
    let turned: [f32; 3] = core::array::from_fn(|i| a[i] * n[0] + b[i] * n[1] + c[i] * n[2]);
    let norm = length(turned);
    (
        position,
        if norm > 0.0 {
            turned.map(|v| v / norm)
        } else {
            [0.0, 1.0, 0.0]
        },
    )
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

fn write_obj(vertices: &[([f32; 3], [f32; 3])], faces: &[[usize; 3]]) -> String {
    let mut obj = String::from("# axion-cli deform\no deformed\n");
    for (p, _) in vertices {
        let _ = writeln!(obj, "v {} {} {}", p[0], p[1], p[2]);
    }
    for (_, n) in vertices {
        let _ = writeln!(obj, "vn {} {} {}", n[0], n[1], n[2]);
    }
    for face in faces {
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
            resolution: [9, 9, 2],
            thickness: 0.002,
            max_disp: Some(0.2),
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
        assert!(hit.digest.is_some());
        assert_eq!(hit.obj.matches("\nf ").count(), 200);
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
            shown: true,
            record: false,
        });
        let corners = [([0.0; 3], [0.0; 3]), ([1.0, 1.0, 0.0], [0.0; 3])];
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
        assert_eq!(Some(store.digest(handle).unwrap()[0].digest), cli.digest);
        // Et l'ordre compte dans l'empreinte : un seul des trois impacts n'en donne pas la même.
        assert_ne!(run(&request(&[20_000.0])).digest, cli.digest);
    }

    /// T-1391 — sans trace, le modèle ressort tel quel ; ce qui est hors bornes est refusé en le nommant.
    #[test]
    fn t1391_un_choc_nul_ne_change_rien_et_l_impossible_se_refuse() {
        let still = run(&request(&[0.0]));
        assert_eq!(still.digest, None);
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
        assert!(refused(&|a| a.resolution = [1, 9, 2]).starts_with("région"));
    }
}
