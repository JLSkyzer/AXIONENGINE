//! Le banc des chocs de référence, par la vraie frontière et sans jeu : un modèle d'exemple compilé par la chaîne d'assets, lancé contre
//! un obstacle, et ce que son champ garde. Un essai l'inclut par `#[path]`, à côté de `common`.

#![allow(dead_code, unsafe_code)]

use super::common::{acquerir, ecrire, relacher, Modele};
use ax_asset::a3d::{decode_deform, decode_geometry, A3dFile, A3dLimits, SectionTag};
use ax_asset::compile::{compile, CompileOptions};
use ax_asset::compression::decompress_bounded;
use ax_asset::import::{ImportLimits, SourceFormat};
use ax_asset::options::AssetOptions;
use ax_deform::surface::move_vertex;
use ax_det::Lattice;
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::damage::{DamageDesc, PartDamageDesc};
use ax_model::dm::definition::{part_flags, Definition, DefinitionPart};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::{BodyDesc, BodyState, PhysicsMaterial};
use axion_native::abi::{
    axion_asset_load, axion_asset_unload, axion_buffer_acquire, axion_definition_compile,
    axion_deform_snapshot_write, axion_sim_collect, axion_sim_submit, AxionBufferInfo,
    AxionCollectResult, AXION_OK, AXION_SECTION_NODE, AXION_SECTION_PHYS,
};
use std::collections::{BTreeMap, BTreeSet};

pub const ASSET: u64 = 0x0A51_0000_0000_1414;
pub const DEFINITION: u64 = 0x0DEF_0000_0000_1414;
/// La face de l'obstacle, et la demi-longueur du châssis devant l'origine du buggy.
pub const MUR_Z: f64 = 2.0;
pub const NEZ: f64 = 1.36;

pub const ACIER: u16 = 0;
pub const TOLE: u16 = 1;
pub const PIERRE: u16 = 2;
/// Ce qu'un sommet dessiné doit bouger pour compter : un centimètre se remarque de près.
pub const REMARQUE: f32 = 0.01;

/// La valeur numérique d'une clé d'un matériau du contenu d'exemple.
pub fn contenu(materiau: &str, cle: &str) -> f32 {
    let path = format!(
        "{}/../../content/examples/axion/physics_materials/{materiau}.json",
        env!("CARGO_MANIFEST_DIR")
    );
    let text = std::fs::read_to_string(&path).unwrap_or_else(|error| panic!("{path} : {error}"));
    let (_, after) = text
        .split_once(&format!("\"{cle}\":"))
        .unwrap_or_else(|| panic!("{path} : pas de {cle}"));
    after
        .split([',', '}', '\n'])
        .next()
        .and_then(|value| value.trim().parse().ok())
        .unwrap_or_else(|| panic!("{path} : {cle} illisible"))
}

/// Un modèle d'exemple, compilé par la chaîne d'assets sous cet identifiant.
pub fn modele(nom: &str, asset_id: u64) -> Vec<u8> {
    let path = format!(
        "{}/../../content/examples/axion/models/example/{nom}.glb",
        env!("CARGO_MANIFEST_DIR")
    );
    let source = std::fs::read(&path).unwrap_or_else(|error| panic!("{path} : {error}"));
    let options = CompileOptions {
        asset_id,
        source_hash: 1,
        limits: ImportLimits::new(1 << 26),
        dynamic_body: true,
        authored: AssetOptions::DEFAULT,
    };
    compile(&source, SourceFormat::Glb, &options, |_| None)
        .expect("compilation")
        .bytes
}

/// Le `DEFN` du buggy d'exemple, sans ses roues : 340 kg, ses trois parts, chacune son matériau.
pub fn defn_buggy(materiaux: [u16; 3]) -> Vec<u8> {
    defn_buggy_de(340.0, materiaux)
}

/// Le même, d'une autre masse : c'est l'énergie du choc qui change, pas ce qu'il frappe.
pub fn defn_buggy_de(masse: f32, materiaux: [u16; 3]) -> Vec<u8> {
    // 2 : un corps simulé.
    let mut body = BodyDesc::undeclared(2);
    body.mass = masse;
    body.center_of_mass = [0.0, 0.45, 0.0];
    body.ccd = 1;
    // Sans pesanteur : le châssis n'a pas de roues ici, il irait frotter au sol avant le mur.
    body.gravity_scale = 0.0;
    let parts = [
        ("chassis", materiaux[0], 600.0),
        ("carrosserie", materiaux[1], 250.0),
        ("capot", materiaux[2], 80.0),
    ];
    defn(body, &parts)
}

/// Un `DEFN` d'un seul corps : ses parts déformables, chacune son node, son matériau et sa santé.
pub fn defn(body: BodyDesc, parts: &[(&str, u16, f32)]) -> Vec<u8> {
    let mut model = Modele::seul(Vec::new(), body);
    model.names = parts
        .iter()
        .map(|(name, _, _)| (*name).to_owned())
        .collect();
    model.parts = parts
        .iter()
        .enumerate()
        .map(|(root, (_, material, _))| DefinitionPart {
            root: root as u32,
            material: *material,
            flags: part_flags::DEFORMABLE,
        })
        .collect();
    let mut definition = Definition::read_le(&model.defn()).expect("DEFN lisible");
    definition.damage = Some(DamageDesc {
        zones: Vec::new(),
        parts: parts
            .iter()
            .map(|(_, _, health)| PartDamageDesc {
                max_health: *health,
                propagation: 0.0,
                scratched: 0.95,
                damaged: 0.65,
                heavy: 0.30,
            })
            .collect(),
    });
    let mut bytes = Vec::new();
    definition.write_le(&mut bytes);
    bytes
}

/// Charge un asset et compile dessus ses definitions, chacune sous son identifiant.
pub fn inscrire(ctx: u64, asset_id: u64, modele: &[u8], definitions: &[(u64, Vec<u8>)]) {
    let input = ecrire(ctx, modele);
    let mut asset = Handle::ABSENT;
    let code = unsafe {
        axion_asset_load(
            ctx,
            asset_id,
            AXION_SECTION_NODE | AXION_SECTION_PHYS,
            &raw mut asset,
        )
    };
    relacher(ctx, input);
    assert_eq!(code, AXION_OK);
    for (id, bytes) in definitions {
        let input = ecrire(ctx, bytes);
        let mut size = u64::MAX;
        let code =
            unsafe { axion_definition_compile(ctx, *id, asset, bytes.len() as u64, &raw mut size) };
        relacher(ctx, input);
        assert_eq!(code, AXION_OK);
    }
    assert_eq!(unsafe { axion_asset_unload(ctx, asset) }, AXION_OK);
}

pub fn put(ctx: u64, bytes: &[u8], count: usize) {
    let mut info = AxionBufferInfo {
        ptr: std::ptr::null_mut(),
        capacity: 0,
        kind: 0,
        generation: 0,
    };
    // SAFETY: `info` est local ; le tampon vit autant que la session, et la vue meurt avec cette fonction.
    let view = unsafe {
        let code = axion_buffer_acquire(
            ctx,
            BufferKind::SimIn.as_u32(),
            bytes.len() as u64,
            &raw mut info,
        );
        assert_eq!(code, AXION_OK);
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    BufferHeader {
        kind: BufferKind::SimIn,
        generation: info.generation,
        schema_version: 1,
        payload_len: bytes.len() as u64,
        element_count: count as u32,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(bytes);
}

/// Joue un tick ; rend la place de chaque corps qu'il rapporte.
pub fn tick(ctx: u64, commands: &[(u32, Vec<u8>)]) -> Vec<Place> {
    let count = jouer(ctx, commands);
    places(ctx, count)
}

/// Joue un tick ; rend le nombre de corps qu'il rapporte, à lire une fois dans `SIM_OUT`.
pub fn jouer(ctx: u64, commands: &[(u32, Vec<u8>)]) -> usize {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    for (op, payload) in commands {
        stream.extend_from_slice(&op.to_le_bytes());
        stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        stream.extend_from_slice(payload);
        stream.resize(stream.len().next_multiple_of(8), 0);
    }
    put(ctx, &stream, commands.len());
    let mut result = AxionCollectResult::default();
    // SAFETY: `result` est une variable locale.
    unsafe {
        assert_eq!(axion_sim_submit(ctx, 1, commands.len() as u32, 0), AXION_OK);
        assert_eq!(axion_sim_collect(ctx, u64::MAX, &raw mut result), AXION_OK);
    }
    result.state_count as usize
}

/// L'acier générique du moteur, la tôle creuse du contenu d'exemple, la pierre du mur.
pub fn materiaux() -> (u32, Vec<u8>) {
    let acier = PhysicsMaterial {
        friction: 0.6,
        density: 7850.0,
        hardness: 0.5,
        stiffness: 2.0e11,
        elasticity: 0.2,
        plasticity: 0.8,
        yield_strength: contenu("steel", "yield_strength"),
        fracture_strength: contenu("steel", "fracture_strength"),
        deformation_resistance: 1.0,
        max_strain: 0.2,
        damping: 0.1,
        fracture_energy: 9.3e4,
        hardness_pressure: 7.5e8,
        indenter_radius_ref: 0.05,
        spread_factor: 1.0,
        thickness_spread: 1.0,
        damage_multiplier: 1.0,
        energy_absorption: 0.5,
        scratch_resistance: 0.5,
        burn_threshold: 1.0e4,
        ..PhysicsMaterial::read_le(&[0; PhysicsMaterial::BYTES]).expect("matériau")
    };
    let tole = PhysicsMaterial {
        name_hash: 1,
        hardness_pressure: contenu("sheet_metal", "hardness_pressure"),
        yield_strength: contenu("sheet_metal", "yield_strength"),
        plasticity: contenu("sheet_metal", "plasticity"),
        energy_absorption: contenu("sheet_metal", "energy_absorption"),
        ..acier
    };
    let pierre = PhysicsMaterial {
        name_hash: 2,
        density: 2600.0,
        stiffness: 6.6e10,
        yield_strength: 1.7e8,
        fracture_strength: 1.7e8,
        hardness_pressure: 5.1e8,
        plasticity: 0.0,
        ..acier
    };
    let table = [acier, tole, pierre];
    let mut payload = [(table.len() as u32).to_le_bytes(), 0u32.to_le_bytes()].concat();
    for material in table {
        material.write_le(&mut payload);
    }
    (opcode::SET_PHYSICS_MATERIALS, payload)
}

/// Un mur de pierre de 2 blocs d'épaisseur dans la section `(x, 6, 0)`.
pub fn mur(x: i32) -> (u32, Vec<u8>) {
    let mut payload = 0u64.to_le_bytes().to_vec();
    for value in [x, 6, 0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload.extend_from_slice(&1u32.to_le_bytes());
    payload.extend_from_slice(&PIERRE.to_le_bytes());
    payload.extend_from_slice(&[0u8; 6]);
    for value in [0.0f32, 0.0, 0.0, 16.0, 16.0, MUR_Z as f32] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    (opcode::SET_WORLD_COLLISION, payload)
}

pub fn vitesse(handle: Handle, z: f32) -> (u32, Vec<u8>) {
    // Linéaire et angulaire imposées.
    imposer(handle, 3, z)
}

/// Ne laisse pas un corps tourner, sans rien changer à sa vitesse : des roues au sol tiennent ainsi une voiture droite.
pub fn tenir_droit(handle: Handle) -> (u32, Vec<u8>) {
    imposer(handle, 2, 0.0)
}

fn imposer(handle: Handle, lesquelles: u32, z: f32) -> (u32, Vec<u8>) {
    let mut payload = handle.index.to_le_bytes().to_vec();
    payload.extend_from_slice(&handle.generation.to_le_bytes());
    payload.extend_from_slice(&lesquelles.to_le_bytes());
    for value in [0.0f32, 0.0, z, 0.0, 0.0, 0.0] {
        payload.extend_from_slice(&value.to_le_bytes());
    }
    payload.extend_from_slice(&0u32.to_le_bytes());
    (opcode::SET_ASSEMBLY_VELOCITY, payload)
}

/// Un joueur près de chaque voie : sans observateur, un corps ne bouge pas (R-612).
pub fn joueurs(voies: usize) -> (u32, Vec<u8>) {
    let mut payload = 0u64.to_le_bytes().to_vec();
    payload.extend_from_slice(&(voies as u32).to_le_bytes());
    payload.extend_from_slice(&0u32.to_le_bytes());
    for voie in 0..voies {
        for value in [voie as f64 * 16.0 + 8.0, 104.0, 10.0] {
            payload.extend_from_slice(&value.to_le_bytes());
        }
    }
    (opcode::SET_OBSERVERS, payload)
}

/// Un corps au dernier pas, lu dans `SIM_OUT` : le rang de son handle, sa place sur z, ses drapeaux.
pub type Place = (u32, f64, u32);

pub fn places(ctx: u64, count: usize) -> Vec<Place> {
    places_et_caps(ctx, count)
        .into_iter()
        .map(|(place, _)| place)
        .collect()
}

/// La place de chaque corps, et le cosinus de l'angle entre son axe z et celui du monde : 1 s'il fait face au mur, 0 s'il est de côté.
pub fn places_et_caps(ctx: u64, count: usize) -> Vec<(Place, f32)> {
    let output = acquerir(ctx, BufferKind::SimOut, 0);
    // SAFETY: le tampon est acquis, et la lecture finit avant qu'il ne soit rendu.
    let bytes = unsafe {
        std::slice::from_raw_parts(output.ptr, usize::try_from(output.capacity).unwrap())
    };
    let places = (0..count)
        .map(|rang| {
            let at = HEADER_BYTES + rang * BodyState::BYTES;
            let index = u32::from_le_bytes(bytes[at..at + 4].try_into().expect("rang"));
            let z = f64::from_le_bytes(bytes[at + 24..at + 32].try_into().expect("z"));
            let flags = u32::from_le_bytes(bytes[at + 72..at + 76].try_into().expect("drapeaux"));
            let turn = |c: usize| {
                let at = at + 32 + c * 4;
                f32::from_le_bytes(bytes[at..at + 4].try_into().expect("rotation"))
            };
            (
                (index, z, flags),
                1.0 - 2.0 * (turn(0).powi(2) + turn(1).powi(2)),
            )
        })
        .collect();
    relacher(ctx, output);
    places
}

/// Le creux d'une région : son nom, son plus grand déplacement en mètres, ses nœuds déplacés.
pub type Creux = (u64, f32, usize);

/// Le nom de chaque région que le compilateur écrit et son plus grand déplacement admis, par l'empreinte du nom.
pub fn noms(modele: &[u8]) -> BTreeMap<u64, (String, f32)> {
    let file = A3dFile::open(modele, A3dLimits::new(1 << 26)).expect("conteneur");
    let section = file
        .section(SectionTag::DEFM)
        .expect("lisible")
        .expect("DEFM");
    let section = decode_deform(&section).expect("régions");
    section
        .regions
        .iter()
        .zip(section.names)
        .map(|(region, name)| (region.name_hash, (name, region.max_disp)))
        .collect()
}

/// Le champ d'une région : l'empreinte de son nom, et le déplacement de chaque nœud en mètres.
pub type Champ = (u64, Vec<[f32; 3]>);

/// Ce que le champ garde de l'assembly, lu dans son instantané (22.3).
pub fn champs(ctx: u64, handle: Handle) -> Vec<Champ> {
    let raw = u64::from(handle.index) | u64::from(handle.generation) << 32;
    let mut size = 0u32;
    // SAFETY: `size` est local.
    let code = unsafe { axion_deform_snapshot_write(ctx, raw, &raw mut size) };
    assert_eq!(code, AXION_OK);
    let output = acquerir(ctx, BufferKind::NetOut, 0);
    // SAFETY: le tampon est acquis, et la copie se fait avant qu'il ne soit rendu.
    let bytes =
        unsafe { std::slice::from_raw_parts(output.ptr.add(HEADER_BYTES), size as usize) }.to_vec();
    relacher(ctx, output);
    let word = |at: usize| <[u8; 4]>::try_from(&bytes[at..at + 4]).expect("mot");
    let count = u16::from_le_bytes([bytes[2], bytes[3]]);
    let mut at = 4;
    (0..count)
        .map(|_| {
            let nodes: usize = bytes[at + 2..at + 5]
                .iter()
                .map(|n| usize::from(*n))
                .product();
            let step = f32::from_le_bytes(word(at + 5));
            let length = u32::from_le_bytes(word(at + 14)) as usize;
            let name = u64::from_le_bytes(bytes[at + 18..at + 26].try_into().expect("nom"));
            let frame = &bytes[at + 26..at + 26 + length];
            at += 26 + length;
            let field = decompress_bounded(frame, 1 << 20).expect("trame");
            let moves = field[..nodes * 3]
                .chunks_exact(3)
                .map(|n| [0, 1, 2].map(|c| f32::from(n[c] as i8) * step))
                .collect();
            (name, moves)
        })
        .collect()
}

/// Ce qu'une assembly a plié en tout : la somme des déplacements de ses nœuds, en mètres.
pub fn plie(champs: &[Champ]) -> f32 {
    champs
        .iter()
        .flat_map(|(_, nodes)| nodes)
        .map(|n| longueur(*n))
        .sum()
}

pub fn longueur(v: [f32; 3]) -> f32 {
    v.iter().map(|c| c * c).sum::<f32>().sqrt()
}

/// Le creux de chaque région du champ.
pub fn creux(champs: &[Champ]) -> Vec<Creux> {
    champs
        .iter()
        .map(|(name, nodes)| {
            let moves = nodes.iter().map(|n| longueur(*n));
            (
                *name,
                moves.clone().fold(0.0, f32::max),
                moves.filter(|m| *m > 0.0).count(),
            )
        })
        .collect()
}

/// Ce qu'une façon de dessiner montre d'un champ : le sommet le plus déplacé en mètres, et combien le sont d'un centimètre.
#[derive(Debug, Default, Clone, Copy)]
pub struct Dessin {
    pub plus: f32,
    pub remarques: usize,
}

/// Le dessin d'un champ par les triangles de l'auteur, puis par ce que le jeu dessine d'une pièce abîmée : la version découpée de
/// chaque mesh, ou lui-même quand il est déjà assez fin pour n'en avoir aucune. Au plus fin niveau.
pub fn dessins(modele: &[u8], champs: &[Champ]) -> [Dessin; 2] {
    let file = A3dFile::open(modele, A3dLimits::new(1 << 26)).expect("conteneur");
    let section = |tag| file.section(tag).expect("lisible").expect("présente");
    let deform = decode_deform(&section(SectionTag::DEFM)).expect("régions");
    let geometry = decode_geometry(&section(SectionTag::GEOM)).expect("géométrie");
    let mut out = [Dessin::default(); 2];
    for source in 0..geometry.meshes.len() as u32 {
        if geometry.meshes[source as usize].lod != 0
            || deform.refined.iter().any(|entry| entry.refined == source)
        {
            continue;
        }
        let drawn = deform
            .refined
            .iter()
            .find(|entry| entry.source == source)
            .map_or(source, |entry| entry.refined);
        for (dessin, mesh) in out.iter_mut().zip([source, drawn]) {
            let mesh = &geometry.meshes[mesh as usize];
            let indices =
                &geometry.indices[mesh.index_offset as usize..][..mesh.index_count as usize];
            for index in indices.iter().copied().collect::<BTreeSet<u32>>() {
                let vertex = &geometry.vertices[(mesh.vertex_offset + index) as usize];
                let Some(region) = deform.regions.get(usize::from(vertex.region)) else {
                    continue;
                };
                let Some((_, nodes)) = champs.iter().find(|(name, _)| *name == region.name_hash)
                else {
                    continue;
                };
                let lattice = Lattice::new(
                    region.res,
                    region.obb_center,
                    region.obb_half,
                    region.obb_rot,
                )
                .expect("grille");
                let moved = move_vertex(
                    &lattice,
                    |node| nodes[node],
                    vertex.position,
                    [0.0, 1.0, 0.0],
                    f32::from(vertex.def_w) / 255.0,
                );
                let ecart = longueur([0, 1, 2].map(|c| moved.position[c] - vertex.position[c]));
                dessin.plus = dessin.plus.max(ecart);
                dessin.remarques += usize::from(ecart >= REMARQUE);
            }
        }
    }
    out
}

/// Le creux le plus profond des régions dont le nom commence par `piece`, en mètres.
pub fn profondeur(noms: &BTreeMap<u64, (String, f32)>, creux: &[Creux], piece: &str) -> f32 {
    creux
        .iter()
        .filter(|(hash, _, _)| noms[hash].0.starts_with(piece))
        .map(|(_, depth, _)| *depth)
        .fold(0.0, f32::max)
}
