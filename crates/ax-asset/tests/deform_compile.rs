//! T-1330 à T-1339 — C-28, le compilateur de déformation (ADR-234).
//!
//! Chaque essai construit un `.gltf` autonome par code — des boîtes, leurs poids, leurs annotations —, le compile par la
//! chaîne entière, puis relit les sections `DEFM` et `STRC` du conteneur produit : ce que le jeu lirait.
//!
//! | Essai | Ce qu'il tient |
//! |---|---|
//! | T-1330 | régions automatiques sur une carrosserie de référence (T-800) |
//! | T-1331 | les LOD gardent région et poids de chaque sommet (T-801) |
//! | T-1332 | poids de déformation cohérents avec les groupes de sommets (T-802) |
//! | T-1333 | ancrages générés sur les bords soudés (T-803) |
//! | T-1334 | liaisons de points d'enveloppe complètes (T-804) |
//! | T-1335 | réseau structurel : hiérarchie acyclique, boucles admises (T-805) |
//! | T-1336 | réduction automatique sous la limite de taille (T-806) |
//! | T-1337 | déterminisme de compilation (T-807) |
//! | T-1338 | capacités des liaisons dimensionnellement exactes (T-806b) |
//! | T-1339 | grandes pièces : pavage, coutures égales au bit près (CAP-128) |

use ax_asset::a3d::{
    decode_colliders, decode_deform, decode_geometry, decode_nodes, decode_structure, A3dFile,
    A3dLimits, DeformSection, SectionTag, StructureSection,
};
use ax_asset::collider::ColliderMode;
use ax_asset::compile::{compile, source_hash, CompileOptions, CompiledAsset};
use ax_asset::import::{ImportLimits, SourceFormat};
use ax_asset::options::{AssetOptions, CollisionOptions, StructureOptions};
use ax_model::dm::integrity::{region_flags, DeformRegionDesc, LinkKind};
use ax_model::dm::scene::NONE_U16;
use std::collections::BTreeSet;

// ---------------------------------------------------------------------------------------------------------------
// Le décor : des boîtes, écrites en glTF.
// ---------------------------------------------------------------------------------------------------------------

/// Une boîte de la scène.
/// Le poids d'un sommet, d'après sa position locale et la demi-taille de la pièce.
type FnPoids = fn(&[f32; 3], &[f32; 3]) -> f32;

#[derive(Clone)]
struct Piece {
    nom: &'static str,
    centre: [f32; 3],
    demi: [f32; 3],
    /// Chaque face est découpée en `n × n` carrés : la densité des sommets.
    decoupe: u32,
    /// Contenu de `axion` dans les extras du node, sans les accolades.
    axion: String,
    /// Poids de déformation d'un sommet, d'après sa position locale : le groupe `deform`.
    poids: Option<FnPoids>,
    /// Index de la pièce parente.
    parent: Option<usize>,
}

fn piece(nom: &'static str, centre: [f32; 3], demi: [f32; 3]) -> Piece {
    Piece {
        nom,
        centre,
        demi,
        decoupe: 1,
        axion: String::new(),
        poids: None,
        parent: None,
    }
}

impl Piece {
    fn axion(mut self, texte: &str) -> Self {
        self.axion = texte.to_owned();
        self
    }

    fn decoupe(mut self, n: u32) -> Self {
        self.decoupe = n;
        self
    }

    fn enfant_de(mut self, parent: usize) -> Self {
        self.parent = Some(parent);
        self
    }

    fn poids(mut self, poids: FnPoids) -> Self {
        self.poids = Some(poids);
        self
    }
}

/// Sommets et indices d'une boîte centrée à l'origine, chaque face découpée en `n × n` carrés, triangles vers l'extérieur.
fn boite(demi: &[f32; 3], n: u32) -> (Vec<[f32; 3]>, Vec<u16>) {
    let mut sommets = Vec::new();
    let mut indices = Vec::new();
    for axe in 0..3usize {
        for signe in [-1.0f32, 1.0] {
            let (u, v) = ((axe + 1) % 3, (axe + 2) % 3);
            let base = sommets.len() as u16;
            for j in 0..=n {
                for i in 0..=n {
                    let mut p = [0.0f32; 3];
                    p[axe] = signe * demi[axe];
                    p[u] = -demi[u] + 2.0 * demi[u] * i as f32 / n as f32;
                    p[v] = -demi[v] + 2.0 * demi[v] * j as f32 / n as f32;
                    sommets.push(p);
                }
            }
            for j in 0..n {
                for i in 0..n {
                    let a = base + (j * (n + 1) + i) as u16;
                    let (b, c, d) = (a + 1, a + n as u16 + 2, a + n as u16 + 1);
                    if signe > 0.0 {
                        indices.extend([a, b, c, a, c, d]);
                    } else {
                        indices.extend([a, c, b, a, d, c]);
                    }
                }
            }
        }
    }
    (sommets, indices)
}

fn base64(octets: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut sortie = String::with_capacity(octets.len().div_ceil(3) * 4);
    for morceau in octets.chunks(3) {
        let b = [
            morceau[0],
            *morceau.get(1).unwrap_or(&0),
            *morceau.get(2).unwrap_or(&0),
        ];
        let n = (u32::from(b[0]) << 16) | (u32::from(b[1]) << 8) | u32::from(b[2]);
        for (k, decalage) in [18u32, 12, 6, 0].into_iter().enumerate() {
            if k <= morceau.len() {
                sortie.push(ALPHABET[((n >> decalage) & 63) as usize] as char);
            } else {
                sortie.push('=');
            }
        }
    }
    sortie
}

/// Le `.gltf` d'une scène de boîtes.
fn gltf(pieces: &[Piece]) -> String {
    let mut bin: Vec<u8> = Vec::new();
    let mut vues = Vec::new();
    let mut accesseurs = Vec::new();
    let mut meshes = Vec::new();
    let mut nodes = Vec::new();
    let mut racines = Vec::new();
    for (rang, p) in pieces.iter().enumerate() {
        let (sommets, indices) = boite(&p.demi, p.decoupe);
        let mut ajoute = |octets: &[u8],
                          composant: u32,
                          genre: &str,
                          nombre: usize,
                          bornes: &str| {
            let debut = bin.len();
            bin.extend_from_slice(octets);
            while !bin.len().is_multiple_of(4) {
                bin.push(0);
            }
            vues.push(format!(
                r#"{{"buffer":0,"byteOffset":{debut},"byteLength":{}}}"#,
                octets.len()
            ));
            accesseurs.push(format!(
                r#"{{"bufferView":{},"componentType":{composant},"count":{nombre},"type":"{genre}"{bornes}}}"#,
                vues.len() - 1
            ));
            accesseurs.len() - 1
        };
        let mut positions = Vec::new();
        for s in &sommets {
            for c in s {
                positions.extend_from_slice(&c.to_le_bytes());
            }
        }
        let bornes = format!(
            r#","min":[{},{},{}],"max":[{},{},{}]"#,
            -p.demi[0], -p.demi[1], -p.demi[2], p.demi[0], p.demi[1], p.demi[2]
        );
        let a_positions = ajoute(&positions, 5126, "VEC3", sommets.len(), &bornes);
        let mut octets_indices = Vec::new();
        for i in &indices {
            octets_indices.extend_from_slice(&i.to_le_bytes());
        }
        let a_indices = ajoute(&octets_indices, 5123, "SCALAR", indices.len(), "");
        let mut attributs = format!(r#""POSITION":{a_positions}"#);
        if let Some(poids) = p.poids {
            let mut octets = Vec::new();
            for s in &sommets {
                octets.extend_from_slice(&poids(s, &p.demi).to_le_bytes());
            }
            let a_poids = ajoute(&octets, 5126, "SCALAR", sommets.len(), "");
            attributs.push_str(&format!(r#","_DEFORM":{a_poids}"#));
        }
        meshes.push(format!(
            r#"{{"primitives":[{{"attributes":{{{attributs}}},"indices":{a_indices}}}]}}"#
        ));
        let extras = if p.axion.is_empty() {
            String::new()
        } else {
            format!(r#","extras":{{"axion":{{{}}}}}"#, p.axion)
        };
        let enfants: Vec<String> = pieces
            .iter()
            .enumerate()
            .filter(|(_, autre)| autre.parent == Some(rang))
            .map(|(k, _)| k.to_string())
            .collect();
        let enfants = if enfants.is_empty() {
            String::new()
        } else {
            format!(r#","children":[{}]"#, enfants.join(","))
        };
        nodes.push(format!(
            r#"{{"name":"{}","mesh":{rang},"translation":[{},{},{}]{enfants}{extras}}}"#,
            p.nom, p.centre[0], p.centre[1], p.centre[2]
        ));
        if p.parent.is_none() {
            racines.push(rang.to_string());
        }
    }
    format!(
        r#"{{"asset":{{"version":"2.0"}},"scene":0,"scenes":[{{"nodes":[{}]}}],"nodes":[{}],"meshes":[{}],"accessors":[{}],"bufferViews":[{}],"buffers":[{{"byteLength":{},"uri":"data:application/octet-stream;base64,{}"}}]}}"#,
        racines.join(","),
        nodes.join(","),
        meshes.join(","),
        accesseurs.join(","),
        vues.join(","),
        bin.len(),
        base64(&bin)
    )
}

fn options(authored: AssetOptions) -> CompileOptions {
    CompileOptions {
        asset_id: 1,
        source_hash: 2,
        limits: ImportLimits::new(1 << 26),
        dynamic_body: true,
        authored,
    }
}

fn compile_avec(
    pieces: &[Piece],
    authored: AssetOptions,
    limits: ImportLimits,
) -> (CompiledAsset, String) {
    let source = gltf(pieces);
    let mut opts = options(authored);
    opts.limits = limits;
    opts.source_hash = source_hash(source.as_bytes());
    let compiled = compile(source.as_bytes(), SourceFormat::Gltf, &opts, |_| None)
        .unwrap_or_else(|erreur| panic!("compilation refusée : {erreur}"));
    (compiled, source)
}

fn compile_scene(pieces: &[Piece], authored: AssetOptions) -> CompiledAsset {
    compile_avec(pieces, authored, ImportLimits::new(1 << 26)).0
}

/// Ce que le jeu relit d'un conteneur.
struct Relu {
    deform: DeformSection,
    structure: StructureSection,
}

fn relis(compiled: &CompiledAsset) -> Relu {
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let defm = fichier
        .section(SectionTag::DEFM)
        .expect("lecture de DEFM")
        .expect("DEFM présente");
    let strc = fichier
        .section(SectionTag::STRC)
        .expect("lecture de STRC")
        .expect("STRC présente");
    Relu {
        deform: decode_deform(&defm).expect("DEFM décodable"),
        structure: decode_structure(&strc).expect("STRC décodable"),
    }
}

fn octets_de(compiled: &CompiledAsset, tag: SectionTag) -> usize {
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    fichier
        .entries()
        .iter()
        .filter(|entry| entry.tag == tag)
        .map(|entry| entry.size_uncompressed as usize)
        .sum()
}

/// La carrosserie de référence : un châssis plein, un capot et un toit minces posés dessus à moins de `max_gap`.
fn carrosserie() -> Vec<Piece> {
    vec![
        piece("chassis", [0.0, 0.0, 0.0], [2.0, 0.25, 0.9]),
        piece("capot", [1.2, 0.28, 0.0], [0.6, 0.005, 0.45]),
        piece("toit", [-0.5, 0.28, 0.0], [0.7, 0.005, 0.8]),
    ]
}

fn rang_de(deform: &DeformSection, nom: &str) -> usize {
    deform
        .names
        .iter()
        .position(|n| n == nom)
        .unwrap_or_else(|| panic!("région « {nom} » absente de {:?}", deform.names))
}

fn position_monde(region: &DeformRegionDesc, noeud: usize) -> [f32; 3] {
    region.node_position(region.node_coordinates(noeud))
}

// ---------------------------------------------------------------------------------------------------------------
// T-1330 — T-800.
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t1330_une_carrosserie_recoit_ses_regions_automatiques() {
    let compiled = compile_scene(&carrosserie(), AssetOptions::DEFAULT);
    let relu = relis(&compiled);
    let regions = &relu.deform.regions;

    // Le capot et le toit tiennent chacun en une région ; le châssis, de 4 m sur 1,8 m à la maille de 10 cm, est pavé de
    // trois tuiles sur sa longueur et deux sur sa largeur (CAP-128). La section STRC compte trois parts.
    assert_eq!(regions.len(), 8, "{:?}", relu.deform.names);
    assert_eq!(relu.structure.parts.len(), 3);
    let tuiles: Vec<_> = relu
        .deform
        .names
        .iter()
        .enumerate()
        .filter(|(_, nom)| nom.starts_with("chassis."))
        .map(|(rang, _)| &regions[rang])
        .collect();
    assert_eq!(tuiles.len(), 6, "{:?}", relu.deform.names);
    let chassis = tuiles[0];
    assert!(tuiles
        .iter()
        .all(|t| t.has(region_flags::TILED) && !t.has(region_flags::SHELL)));
    let capot = &regions[rang_de(&relu.deform, "capot")];
    let toit = &regions[rang_de(&relu.deform, "toit")];

    // Le châssis est un volume ; le capot et le toit, des coques dont l'épaisseur est celle du panneau (D2).
    assert!(
        !chassis.has(region_flags::SHELL),
        "le châssis est un volume"
    );
    assert!(capot.has(region_flags::SHELL) && toit.has(region_flags::SHELL));
    assert!((capot.thickness - 0.01).abs() < 1e-4, "{}", capot.thickness);

    for region in regions {
        for axe in 0..3 {
            assert!((2..=16).contains(&region.res[axe]), "{:?}", region.res);
        }
        let attendu: u32 = region.res.iter().map(|r| u32::from(*r)).product();
        assert_eq!(region.node_count, attendu, "nombre de nœuds d'un lattice");
        // R-1211 : le déplacement maximal ne dépasse jamais le plafond.
        assert!(region.max_disp > 0.0 && region.max_disp <= region.max_disp_limit());
    }
    assert!(!capot.has(region_flags::TILED) && !toit.has(region_flags::TILED));
    // Les noms sont uniques, et chaque région connaît sa part (DM-11).
    let noms: BTreeSet<_> = relu.deform.names.iter().collect();
    assert_eq!(noms.len(), regions.len());
    let parts: BTreeSet<_> = regions.iter().map(|r| r.part).collect();
    assert_eq!(parts.len(), 3);

    // Les métriques de la compilation disent la même chose que les sections.
    let resume = compiled.deform.as_ref().expect("résumé de déformation");
    assert_eq!(resume.regions, 8);
    assert_eq!(
        resume.lattice_nodes,
        regions.iter().map(|r| r.node_count as usize).sum::<usize>()
    );
    assert_eq!(resume.links, relu.structure.links.len());
}

#[test]
fn t1330_la_resolution_suit_la_maille_et_s_arrondit_au_plus_proche() {
    // Un cube de 0,96 m, une maille de 10 cm : 9,6 mailles, donc dix nœuds par axe — pas neuf (troncature), pas onze.
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.target_cell_size = Some(0.1);
    let cube = vec![piece("cube", [0.0; 3], [0.48, 0.48, 0.48])];
    let relu = relis(&compile_scene(&cube, authored));
    assert_eq!(relu.deform.regions.len(), 1);
    assert_eq!(relu.deform.regions[0].res, [10, 10, 10]);
    assert_eq!(relu.deform.regions[0].node_count, 1000);
    assert!(relu.deform.regions[0].has(region_flags::VOLUME));
    // 0,94 m donne 9,4 mailles : neuf nœuds.
    let cube = vec![piece("cube", [0.0; 3], [0.47, 0.47, 0.47])];
    let relu = relis(&compile_scene(&cube, authored));
    assert_eq!(relu.deform.regions[0].res, [9, 9, 9]);
}

#[test]
fn t1330_une_region_declaree_l_emporte_sur_l_automatique() {
    let mut pieces = carrosserie();
    pieces[0] = piece("chassis", [0.0, 0.0, 0.0], [2.0, 0.25, 0.9]).axion(
        r#""deform_region":{"name":"coque_av","resolution":[9,4,5],"max_disp":0.05,"mode":"volume"}"#,
    );
    let relu = relis(&compile_scene(&pieces, AssetOptions::DEFAULT));
    let region = &relu.deform.regions[rang_de(&relu.deform, "coque_av")];
    assert_eq!(region.res, [9, 4, 5]);
    assert!((region.max_disp - 0.05).abs() < 1e-6);
    assert!(
        !region.has(region_flags::TILED),
        "une résolution déclarée n'est jamais pavée"
    );
}

#[test]
fn t1330_un_panneau_mince_peut_se_plier_plus_que_son_epaisseur() {
    // Le choix de Killian : le plafond d'un panneau est la moitié de sa largeur, pas de son épaisseur (R-1211, D7).
    let relu = relis(&compile_scene(&carrosserie(), AssetOptions::DEFAULT));
    let capot = &relu.deform.regions[rang_de(&relu.deform, "capot")];
    assert!(
        capot.max_disp_limit() > 10.0 * capot.thickness,
        "plafond {} pour une épaisseur de {}",
        capot.max_disp_limit(),
        capot.thickness
    );
    assert!(capot.max_disp > capot.thickness);
}

#[test]
fn t1330_une_compilation_sans_deformation_ecrit_ni_defm_ni_strc() {
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.enabled = false;
    let compiled = compile_scene(&carrosserie(), authored);
    assert!(compiled.deform.is_none());
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    assert!(fichier.section(SectionTag::DEFM).unwrap().is_none());
    assert!(fichier.section(SectionTag::STRC).unwrap().is_none());
    // Aucun sommet ne porte de poids : rien ne le déforme.
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    assert!(geometrie
        .vertices
        .iter()
        .all(|v| v.def_w == 0 && v.region == u8::MAX));
}

// ---------------------------------------------------------------------------------------------------------------
// T-1331 — T-801.
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t1331_les_lod_gardent_region_et_poids_de_chaque_sommet() {
    let mut pieces = carrosserie();
    // Un capot dense : assez de triangles pour que les LOD aient quelque chose à retirer.
    pieces[1] = piece("capot", [1.2, 0.28, 0.0], [0.6, 0.005, 0.45]).decoupe(24);
    let compiled = compile_scene(&pieces, AssetOptions::DEFAULT);
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    let niveaux = geometrie.meshes.iter().map(|m| m.lod).max().unwrap_or(0);
    assert!(niveaux >= 1, "des LOD ont été générés");

    let defm = relis(&compiled).deform;
    // Pour chaque mesh, y compris ses LOD : les sommets qu'il désigne portent région et poids ; ceux de ses LOD sont les mêmes
    // sommets que ceux du LOD 0 (ils partagent la plage, R-550), donc la même région et le même poids.
    let mut vus = 0;
    for mesh in &geometrie.meshes {
        assert!(
            mesh.flags & ax_model::dm::geometry::mesh_flags::DEFORMABLE != 0,
            "un mesh couvert par une région est déformable"
        );
        assert!(
            usize::from(mesh.region) < defm.regions.len(),
            "région {} du mesh",
            mesh.region
        );
        for local in 0..mesh.index_count as usize {
            let indice = geometrie.indices[mesh.index_offset as usize + local];
            let sommet = &geometrie.vertices[(mesh.vertex_offset + indice) as usize];
            assert!(usize::from(sommet.region) < defm.regions.len());
            vus += 1;
        }
    }
    assert!(vus > 0);
    // Les meshes d'un même node se répondent : même plage de sommets, mêmes régions, mêmes poids.
    for niveau in 1..=niveaux {
        for mesh in geometrie.meshes.iter().filter(|m| m.lod == niveau) {
            let source = geometrie
                .meshes
                .iter()
                .find(|m| m.lod == 0 && m.vertex_offset == mesh.vertex_offset)
                .expect("le LOD 0 du même mesh");
            assert_eq!(source.region, mesh.region);
            assert_eq!(source.vertex_count, mesh.vertex_count);
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// T-1332 — T-802.
// ---------------------------------------------------------------------------------------------------------------

/// Poids qui croît de 0 à 1 le long de x.
fn poids_en_x(p: &[f32; 3], demi: &[f32; 3]) -> f32 {
    (p[0] + demi[0]) / (2.0 * demi[0])
}

#[test]
fn t1332_les_poids_suivent_le_groupe_de_sommets_et_s_annulent_aux_bords_tenus() {
    let mut pieces = carrosserie();
    pieces[1] = piece("capot", [1.2, 0.28, 0.0], [0.6, 0.005, 0.45])
        .decoupe(12)
        .axion(r#""deform_weight_group":"deform""#)
        .poids(poids_en_x);
    let compiled = compile_scene(&pieces, AssetOptions::DEFAULT);
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    let nodes = decode_nodes(&fichier.section(SectionTag::NODE).unwrap().unwrap()).unwrap();
    let noeud = nodes
        .names
        .iter()
        .position(|n| n == "capot")
        .expect("node capot");
    let mesh = geometrie.meshes[nodes.nodes[noeud].meshes().start as usize];
    let demi = [0.6f32, 0.005, 0.45];

    let mut au_coeur = 0;
    let mut au_bord = 0;
    for k in 0..mesh.vertex_count as usize {
        let sommet = &geometrie.vertices[mesh.vertex_offset as usize + k];
        let p = sommet.position;
        let attendu = (poids_en_x(&p, &demi) * 255.0).round() as i32;
        let distance_bord = (demi[0] - p[0].abs()).min(demi[2] - p[2].abs());
        if distance_bord > 0.15 {
            // Loin des bords tenus : le poids du groupe, tel quel (à un barreau de quantification près).
            assert!(
                (i32::from(sommet.def_w) - attendu).abs() <= 1,
                "poids {} attendu {attendu} en {p:?}",
                sommet.def_w
            );
            au_coeur += 1;
        } else if distance_bord < 1e-6 {
            // Sur un bord soudé au châssis : rigide.
            assert_eq!(sommet.def_w, 0, "bord tenu en {p:?}");
            au_bord += 1;
        }
    }
    assert!(
        au_coeur > 20 && au_bord > 20,
        "{au_coeur} au cœur, {au_bord} au bord"
    );
}

#[test]
fn t1332_la_rigidite_monte_en_smoothstep_depuis_le_bord_tenu_jusqu_a_la_marge() {
    // A397 : le poids vaut `smoothstep(distance au bord ancré / marge)` — 0 au bord, 1 à la marge, et 0,156 au quart de la marge
    // (la formule `1 − smoothstep` du cahier d'avant rendait les bords plus souples que le cœur).
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.rigid_margin = 0.1;
    let mut pieces = carrosserie();
    pieces[1] = piece("capot", [1.2, 0.28, 0.0], [0.6, 0.005, 0.45]).decoupe(48);
    let compiled = compile_scene(&pieces, authored);
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    let nodes = decode_nodes(&fichier.section(SectionTag::NODE).unwrap().unwrap()).unwrap();
    let noeud = nodes.names.iter().position(|n| n == "capot").unwrap();
    let mesh = geometrie.meshes[nodes.nodes[noeud].meshes().start as usize];
    let mut vus = [0usize; 3];
    for k in 0..mesh.vertex_count as usize {
        let sommet = &geometrie.vertices[mesh.vertex_offset as usize + k];
        let p = sommet.position;
        // Loin des bords en z : seul le bord x compte.
        if p[2].abs() > 0.3 {
            continue;
        }
        let d = 0.6 - p[0].abs();
        let attendu = |x: f64| (x * x * (3.0 - 2.0 * x) * 255.0).round() as i32;
        for (rang, (distance, fraction)) in [(0.025f32, 0.25f64), (0.05, 0.5), (0.075, 0.75)]
            .into_iter()
            .enumerate()
        {
            if (d - distance).abs() < 1e-4 {
                assert!(
                    (i32::from(sommet.def_w) - attendu(fraction)).abs() <= 1,
                    "à {distance} m du bord : {} au lieu de {}",
                    sommet.def_w,
                    attendu(fraction)
                );
                vus[rang] += 1;
            }
        }
    }
    assert!(vus.iter().all(|n| *n > 10), "{vus:?}");
}

#[test]
fn t1332_sans_groupe_de_sommets_tout_est_pleinement_deformable_hors_des_bords() {
    let compiled = compile_scene(&carrosserie(), AssetOptions::DEFAULT);
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    let nodes = decode_nodes(&fichier.section(SectionTag::NODE).unwrap().unwrap()).unwrap();
    let noeud = nodes.names.iter().position(|n| n == "chassis").unwrap();
    let mesh = geometrie.meshes[nodes.nodes[noeud].meshes().start as usize];
    for k in 0..mesh.vertex_count as usize {
        let sommet = &geometrie.vertices[mesh.vertex_offset as usize + k];
        // Le dessous du châssis est loin de tout ce qui le tient : poids plein. Sa face supérieure porte le capot.
        if sommet.position[1] < -0.2 {
            assert_eq!(
                sommet.def_w, 255,
                "dessous du châssis en {:?}",
                sommet.position
            );
        }
        if sommet.position[1] > 0.2 && sommet.position[0] > 0.7 && sommet.position[0] < 1.7 {
            assert!(sommet.def_w < 255, "sous le capot en {:?}", sommet.position);
        }
    }
}

#[test]
fn t1332_no_deform_garde_la_piece_rigide() {
    let mut pieces = carrosserie();
    pieces[2] = piece("toit", [-0.5, 0.28, 0.0], [0.7, 0.005, 0.8]).axion(r#""no_deform":true"#);
    let compiled = compile_scene(&pieces, AssetOptions::DEFAULT);
    let relu = relis(&compiled);
    assert!(
        relu.deform.names.iter().all(|n| n != "toit"),
        "une pièce rigide n'a pas de région : {:?}",
        relu.deform.names
    );
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    let nodes = decode_nodes(&fichier.section(SectionTag::NODE).unwrap().unwrap()).unwrap();
    let noeud = nodes.names.iter().position(|n| n == "toit").unwrap();
    let mesh = geometrie.meshes[nodes.nodes[noeud].meshes().start as usize];
    for k in 0..mesh.vertex_count as usize {
        let sommet = &geometrie.vertices[mesh.vertex_offset as usize + k];
        assert_eq!(sommet.def_w, 0);
        assert_eq!(sommet.region, u8::MAX);
    }
}

// ---------------------------------------------------------------------------------------------------------------
// T-1333 — T-803.
// ---------------------------------------------------------------------------------------------------------------

/// Le bit d'ancrage d'un nœud, d'après le bitset de la région.
fn ancre(deform: &DeformSection, region: usize, noeud: usize) -> bool {
    let debut = deform.regions[region].anchor_mask_offset as usize;
    deform.anchor_masks[debut + noeud / 8] & (1 << (noeud % 8)) != 0
}

#[test]
fn t1333_les_bords_soudes_du_capot_sont_ancres_et_le_coeur_est_libre() {
    let relu = relis(&compile_scene(&carrosserie(), AssetOptions::DEFAULT));
    let rang = rang_de(&relu.deform, "capot");
    let capot = &relu.deform.regions[rang];
    assert!(
        capot.has(region_flags::ANCHORED_BORDER),
        "le capot est soudé au châssis"
    );

    let (mut ancres, mut libres) = (0, 0);
    for noeud in 0..capot.node_count as usize {
        let p = position_monde(capot, noeud);
        // Le capot est centré en (1,2 ; 0,5 ; 0), demi-étendues (0,6 ; ·, 0,45), dans le repère de sa part.
        let (dx, dz) = ((p[0] - 0.0).abs(), (p[2] - 0.0).abs());
        let sur_un_bord = (dx - 0.6).abs() < 1e-3 || (dz - 0.45).abs() < 1e-3;
        let au_coeur = dx < 0.55 && dz < 0.4;
        if sur_un_bord {
            assert!(
                ancre(&relu.deform, rang, noeud),
                "nœud de bord libre en {p:?}"
            );
            ancres += 1;
        } else if au_coeur {
            assert!(
                !ancre(&relu.deform, rang, noeud),
                "nœud du cœur ancré en {p:?}"
            );
            libres += 1;
        }
    }
    assert!(ancres > 0 && libres > 0, "{ancres} ancrés, {libres} libres");
}

#[test]
fn t1333_une_piece_sans_voisine_n_a_aucun_ancrage() {
    let pieces = vec![piece("isole", [0.0, 0.0, 0.0], [1.0, 0.5, 0.5])];
    let relu = relis(&compile_scene(&pieces, AssetOptions::DEFAULT));
    let region = &relu.deform.regions[0];
    assert!(!region.has(region_flags::ANCHORED_BORDER));
    assert!(relu.deform.anchor_masks.iter().all(|b| *b == 0));
}

#[test]
fn t1333_des_faces_declarees_sont_ancrees() {
    let pieces = vec![piece("barre", [0.0, 0.0, 0.0], [1.0, 0.1, 0.1])
        .axion(r#""deform_region":{"resolution":[6,3,3],"anchor_faces":["-x"]}"#)];
    let relu = relis(&compile_scene(&pieces, AssetOptions::DEFAULT));
    let region = &relu.deform.regions[0];
    assert!(region.has(region_flags::ANCHORED_BORDER));
    let mut ancres = 0;
    for noeud in 0..region.node_count as usize {
        let p = position_monde(region, noeud);
        let attendu = (p[0] + 1.0).abs() < 1e-3;
        assert_eq!(ancre(&relu.deform, 0, noeud), attendu, "nœud en {p:?}");
        ancres += usize::from(attendu);
    }
    assert_eq!(ancres, 9, "une face de 3 × 3 nœuds");
}

// ---------------------------------------------------------------------------------------------------------------
// T-1334 — T-804.
// ---------------------------------------------------------------------------------------------------------------

/// Le châssis et le capot, chacun avec son collider convexe : un node `role=collider` enfant du node visible.
fn avec_colliders() -> Vec<Piece> {
    vec![
        piece("chassis", [0.0, 0.0, 0.0], [2.0, 0.25, 0.9]),
        piece("chassis_coque", [0.0, 0.0, 0.0], [2.0, 0.25, 0.9])
            .axion(r#""role":"collider","shape":"convex""#)
            .enfant_de(0),
        piece("capot", [1.2, 0.28, 0.0], [0.6, 0.005, 0.45]),
        piece("capot_coque", [0.0, 0.0, 0.0], [0.6, 0.005, 0.45])
            .axion(r#""role":"collider","shape":"convex""#)
            .enfant_de(2),
    ]
}

#[test]
fn t1334_chaque_point_d_enveloppe_est_lie_a_un_lattice_qui_le_contient() {
    let compiled = compile_scene(&avec_colliders(), AssetOptions::DEFAULT);
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let (colliders, points, _) =
        decode_colliders(&fichier.section(SectionTag::PHYS).unwrap().unwrap()).expect("PHYS");
    assert_eq!(colliders.len(), 2, "un collider par node collider");
    let relu = relis(&compiled);

    // Complétude : chaque point de chaque enveloppe a exactement une liaison.
    let mut attendus = BTreeSet::new();
    for (rang, collider) in colliders.iter().enumerate() {
        if let ax_model::dm::physics::ColliderShape::ConvexHull {
            points_count,
            points_offset,
        } = collider.shape
        {
            assert!(points_count >= 4);
            assert!(points_offset as usize + points_count as usize <= points.len());
            for k in 0..points_count {
                attendus.insert((rang as u16, k as u16));
            }
        }
    }
    assert!(!attendus.is_empty());
    let obtenus: BTreeSet<_> = relu
        .deform
        .bindings
        .iter()
        .map(|b| (b.collider, b.point))
        .collect();
    assert_eq!(
        obtenus, attendus,
        "les liaisons couvrent exactement les points"
    );
    assert_eq!(relu.deform.bindings.len(), attendus.len(), "pas de doublon");

    // Chaque liaison tient dans les nœuds de sa région, et se retrouve : la position du lattice, interpolée, est le point.
    for (rang, region) in relu.deform.regions.iter().enumerate() {
        let debut = region.hull_binding_offset as usize;
        let liaisons = &relu.deform.bindings[debut..debut + region.hull_binding_count as usize];
        for liaison in liaisons {
            let collider = &colliders[usize::from(liaison.collider)];
            let ax_model::dm::physics::ColliderShape::ConvexHull { points_offset, .. } =
                collider.shape
            else {
                panic!("enveloppe attendue");
            };
            let point = points[points_offset as usize + usize::from(liaison.point)];
            let mut interpole = [0.0f64; 3];
            for coin in 0..8usize {
                let c = [coin & 1, (coin >> 1) & 1, (coin >> 2) & 1];
                let mut poids = 1.0f64;
                let mut noeud = [0u8; 3];
                for axe in 0..3 {
                    let f = f64::from(liaison.frac[axe]);
                    poids *= if c[axe] == 1 { f } else { 1.0 - f };
                    noeud[axe] = liaison.cell[axe] + c[axe] as u8;
                    assert!(
                        noeud[axe] < region.res[axe],
                        "cellule hors du lattice de {rang}"
                    );
                }
                let p = region.node_position(noeud);
                for axe in 0..3 {
                    interpole[axe] += poids * f64::from(p[axe]);
                }
            }
            // Les colliders sont enfants de nodes à l'origine : le repère de la part est celui de l'enveloppe.
            for axe in 0..3 {
                assert!(
                    (interpole[axe] - f64::from(point[axe])).abs() < 1e-3,
                    "point {point:?}, retrouvé en {interpole:?}"
                );
            }
        }
    }
}

#[test]
fn t1334_un_collider_no_refit_n_est_pas_lie() {
    let mut pieces = avec_colliders();
    pieces[1] = piece("chassis_coque", [0.0, 0.0, 0.0], [2.0, 0.25, 0.9])
        .axion(r#""role":"collider","shape":"convex","no_refit":true"#)
        .enfant_de(0);
    let relu = relis(&compile_scene(&pieces, AssetOptions::DEFAULT));
    assert!(
        relu.deform.bindings.iter().all(|b| b.collider == 1),
        "seul le collider du capot est lié"
    );
    assert!(!relu.deform.bindings.is_empty());
}

#[test]
fn t1334_un_collider_automatique_d_asset_n_est_pas_une_enveloppe_de_part() {
    let mut authored = AssetOptions::DEFAULT;
    authored.collision = CollisionOptions::with_mode(ColliderMode::Convex);
    let relu = relis(&compile_scene(&carrosserie(), authored));
    // Le collider de l'asset entier n'appartient à aucun node de part : rien à lier, et rien ne casse.
    assert!(relu.deform.bindings.is_empty());
}

// ---------------------------------------------------------------------------------------------------------------
// T-1335 — T-805.
// ---------------------------------------------------------------------------------------------------------------

/// Une porte tenue par deux montants : charnière d'un côté, loquet de l'autre — une boucle de liaisons.
fn porte() -> Vec<Piece> {
    vec![
        piece("chassis", [0.0, 0.0, 0.0], [1.0, 0.25, 0.25]),
        piece("montant_a", [-0.8, 0.5, 0.0], [0.05, 0.25, 0.05]),
        piece("montant_b", [0.8, 0.5, 0.0], [0.05, 0.25, 0.05]),
        piece("porte", [0.0, 0.5, 0.0], [0.74, 0.24, 0.01]).axion(
            r#""structural_links":[{"to":"montant_a","kind":"hinge"},{"to":"montant_b","kind":"snap"}]"#,
        ),
    ]
    .into_iter()
    .map(|p| match p.nom {
        // Les montants tiennent au châssis par une liaison déclarée : le réseau se referme sur la porte.
        "montant_a" | "montant_b" => p.axion(r#""structural_links":[{"to":"chassis","kind":"bolt"}]"#),
        _ => p,
    })
    .collect()
}

/// Indique si le graphe non orienté des liaisons contient un cycle.
fn a_une_boucle(structure: &StructureSection) -> bool {
    let mut racine: Vec<usize> = (0..structure.parts.len()).collect();
    fn trouve(racine: &mut Vec<usize>, x: usize) -> usize {
        if racine[x] != x {
            let r = trouve(racine, racine[x]);
            racine[x] = r;
        }
        racine[x]
    }
    for liaison in &structure.links {
        let (a, b) = (
            trouve(&mut racine, usize::from(liaison.part_a)),
            trouve(&mut racine, usize::from(liaison.part_b)),
        );
        if a == b {
            return true;
        }
        racine[a] = b;
    }
    false
}

#[test]
fn t1335_une_boucle_de_liaisons_est_un_reseau_valide() {
    // CDC 15.3 : « acyclique » dit la hiérarchie de parts ; une porte tenue par charnière et loquet reste tenue quand l'un
    // des deux cède (A397). La compilation l'accepte, et la validation du conteneur aussi.
    let relu = relis(&compile_scene(&porte(), AssetOptions::DEFAULT));
    assert!(a_une_boucle(&relu.structure), "le réseau a une boucle");

    let noms = ["chassis", "montant_a", "montant_b", "porte"];
    let rang = |nom: &str| noms.iter().position(|n| *n == nom).unwrap() as u16;
    let entre = |a: &str, b: &str| {
        relu.structure.links.iter().find(|l| {
            (l.part_a, l.part_b) == (rang(a), rang(b)) || (l.part_a, l.part_b) == (rang(b), rang(a))
        })
    };
    let charniere = entre("porte", "montant_a").expect("liaison déclarée vers montant_a");
    assert_eq!(charniere.kind(), Some(LinkKind::Hinge));
    let loquet = entre("porte", "montant_b").expect("liaison déclarée vers montant_b");
    assert_eq!(loquet.kind(), Some(LinkKind::Snap));
    assert!(charniere.has_positive_capacities() && loquet.has_positive_capacities());
}

#[test]
fn t1335_la_hierarchie_de_parts_est_acyclique_et_l_ordre_les_range_toutes() {
    let mut pieces = porte();
    // La porte est portée par le châssis dans la hiérarchie de nodes, et se déclare une part : celle-ci en descend.
    pieces[3] = pieces[3].clone().enfant_de(0);
    pieces[3].axion = format!(r#""part":"porte",{}"#, pieces[3].axion);
    pieces[3].centre = [0.0, 0.5, 0.0];
    let relu = relis(&compile_scene(&pieces, AssetOptions::DEFAULT));
    let n = relu.structure.parts.len();
    assert!(
        relu.structure
            .parts
            .iter()
            .any(|p| p.parent_part != NONE_U16),
        "la part de la porte descend de celle du châssis"
    );
    for depart in 0..n {
        let mut courant = depart;
        for _ in 0..=n {
            let parent = relu.structure.parts[courant].parent_part;
            if parent == NONE_U16 {
                break;
            }
            courant = usize::from(parent);
        }
        assert_eq!(
            relu.structure.parts[courant].parent_part, NONE_U16,
            "la part {depart} remonte à une racine"
        );
    }
    let mut ordre = relu.structure.order.clone();
    ordre.sort_unstable();
    assert_eq!(
        ordre,
        (0..n as u16).collect::<Vec<_>>(),
        "l'ordre est une permutation"
    );
}

#[test]
fn t1335_une_liaison_vers_une_part_inconnue_est_dite_et_ignoree() {
    let mut pieces = porte();
    pieces[3] = piece("porte", [0.0, 0.5, 0.0], [0.74, 0.24, 0.01])
        .axion(r#""structural_links":[{"to":"fantome","kind":"weld"}]"#);
    let compiled = compile_scene(&pieces, AssetOptions::DEFAULT);
    let relu = relis(&compiled);
    assert!(relu.structure.links.iter().all(|l| l.part_a != l.part_b));
    // Elle ne se tait pas (R-912) : la compilation a rendu un avertissement qui nomme la part.
    assert!(
        compiled.warnings.iter().any(|w| w.contains("fantome")),
        "{:?}",
        compiled.warnings
    );
}

// ---------------------------------------------------------------------------------------------------------------
// T-1336 — T-806.
// ---------------------------------------------------------------------------------------------------------------

/// Six pièces à lattice fin : de quoi remplir la limite de taille.
fn atelier() -> Vec<Piece> {
    (0..6)
        .map(|k| {
            piece(
                ["a", "b", "c", "d", "e", "f"][k],
                [3.0 * k as f32, 0.0, 0.0],
                [1.0, 0.8, 0.9],
            )
        })
        .collect()
}

fn maille_fine() -> AssetOptions {
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.target_cell_size = Some(0.14);
    authored
}

#[test]
fn t1336_la_maille_grandit_sous_la_limite_de_taille_et_l_avertissement_le_dit() {
    let libre = compile_scene(&atelier(), maille_fine());
    let libre_octets = octets_de(&libre, SectionTag::DEFM) + octets_de(&libre, SectionTag::STRC);
    assert!(libre.deform.as_ref().unwrap().cell_growth <= 1.0 + 1e-12);

    let limite = (libre_octets * 2 / 3) as u64;
    let (compiled, _) = compile_avec(
        &atelier(),
        maille_fine(),
        ImportLimits::new(1 << 26).with_max_deform_bytes(limite),
    );
    let resume = compiled.deform.as_ref().unwrap();
    let octets = octets_de(&compiled, SectionTag::DEFM) + octets_de(&compiled, SectionTag::STRC);
    assert!(
        octets as u64 <= limite,
        "{octets} octets pour une limite de {limite} (sans limite : {libre_octets})"
    );
    assert_eq!(
        resume.section_bytes, octets,
        "le résumé mesure les sections écrites"
    );
    assert!(resume.cell_growth > 1.0, "la maille a grandi");
    assert!(
        resume.regions == 6,
        "aucune région n'a été sacrifiée : la maille a suffi"
    );
    assert!(
        compiled
            .warnings
            .iter()
            .any(|w| w.contains("maille agrandie")),
        "FM-11 : l'avertissement le dit {:?}",
        compiled.warnings
    );
}

#[test]
fn t1336_au_pire_les_pieces_les_moins_prioritaires_restent_rigides_avec_avertissement() {
    let (compiled, _) = compile_avec(
        &atelier(),
        maille_fine(),
        ImportLimits::new(1 << 26).with_max_deform_bytes(600),
    );
    let relu = relis(&compiled);
    assert!(
        relu.deform.regions.len() < 6,
        "des régions ont été retirées"
    );
    assert!(
        compiled.warnings.iter().any(|w| w.contains("non compilée")),
        "{:?}",
        compiled.warnings
    );
    // Les sommets des pièces sans région sont rigides : ni région, ni poids.
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    for sommet in &geometrie.vertices {
        if sommet.region == u8::MAX {
            assert_eq!(sommet.def_w, 0);
        }
    }
}

#[test]
fn t1336_le_plafond_de_regions_est_une_regle_de_compilation() {
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.max_regions = 3;
    // Une maille qui tient chaque pièce en une région : le plafond se tient en retirant des pièces, pas en grossissant.
    authored.deformation.target_cell_size = Some(0.2);
    let compiled = compile_scene(&atelier(), authored);
    let relu = relis(&compiled);
    assert_eq!(relu.deform.regions.len(), 3);
    assert!(compiled.warnings.iter().any(|w| w.contains("non compilée")));
    // À volume égal, les premières pièces gardent leur région, les dernières restent rigides.
    assert_eq!(relu.deform.names, vec!["a", "b", "c"]);
    // Aucun plafond n'est dépassé, et la maille n'a pas grandi pour rien : une pièce par région ne se réduit pas.
    assert!(compiled.deform.as_ref().unwrap().cell_growth <= 1.0 + 1e-12);
}

#[test]
fn t1336_une_region_declaree_est_gardee_avant_les_autres() {
    let mut pieces = atelier();
    pieces[5] = piece("f", [15.0, 0.0, 0.0], [1.0, 0.8, 0.9])
        .axion(r#""deform_region":{"name":"la_declaree","resolution":[4,4,4]}"#);
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.max_regions = 3;
    let relu = relis(&compile_scene(&pieces, authored));
    assert_eq!(relu.deform.regions.len(), 3);
    assert!(
        relu.deform.names.iter().any(|n| n == "la_declaree"),
        "{:?}",
        relu.deform.names
    );
}

#[test]
fn t1336_un_plus_gros_volume_est_garde_avant_un_plus_petit() {
    let mut pieces = atelier();
    pieces[4] = piece("e", [12.0, 0.0, 0.0], [1.5, 1.2, 1.4]);
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.max_regions = 3;
    let relu = relis(&compile_scene(&pieces, authored));
    assert_eq!(
        relu.deform.names,
        vec!["a", "b", "e"],
        "le plus gros d'abord, puis l'ordre"
    );
}

// ---------------------------------------------------------------------------------------------------------------
// T-1337 — T-807.
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t1337_le_meme_asset_donne_les_memes_octets_sur_plusieurs_fils() {
    let mut pieces = avec_colliders();
    pieces.extend(porte().into_iter().skip(1).map(|mut p| {
        p.centre[2] += 3.0;
        p
    }));
    let source = gltf(&pieces);
    let reference = {
        let mut opts = options(AssetOptions::DEFAULT);
        opts.source_hash = source_hash(source.as_bytes());
        compile(source.as_bytes(), SourceFormat::Gltf, &opts, |_| None)
            .expect("compilation")
            .bytes
    };
    let fils: Vec<_> = (0..4)
        .map(|_| {
            let source = source.clone();
            std::thread::spawn(move || {
                let mut opts = options(AssetOptions::DEFAULT);
                opts.source_hash = source_hash(source.as_bytes());
                (0..3)
                    .map(|_| {
                        compile(source.as_bytes(), SourceFormat::Gltf, &opts, |_| None)
                            .expect("compilation")
                            .bytes
                    })
                    .collect::<Vec<_>>()
            })
        })
        .collect();
    for fil in fils {
        for octets in fil.join().expect("fil") {
            assert_eq!(octets, reference, "même asset, mêmes octets");
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// T-1338 — T-806b.
// ---------------------------------------------------------------------------------------------------------------

/// Deux cubes d'arête `arete` mis face contre face.
fn deux_cubes(arete: f32) -> Vec<Piece> {
    let h = arete / 2.0;
    vec![
        piece("gauche", [0.0, 0.0, 0.0], [h, h, h]),
        piece("droite", [arete, 0.0, 0.0], [h, h, h]),
    ]
}

fn la_liaison(
    pieces: &[Piece],
    authored: AssetOptions,
) -> ax_model::dm::integrity::StructuralLinkDesc {
    let relu = relis(&compile_scene(pieces, authored));
    assert_eq!(relu.structure.links.len(), 1, "{:?}", relu.structure.links);
    relu.structure.links[0]
}

fn proche(a: f32, b: f64) -> bool {
    (f64::from(a) - b).abs() <= 1e-5 * b.abs()
}

#[test]
fn t1338_les_capacites_sont_des_energies_et_des_forces_par_aire_pas_par_volume() {
    let structure = StructureOptions::DEFAULT;
    let l = la_liaison(&deux_cubes(1.0), AssetOptions::DEFAULT);
    // Deux faces de 1 m × 1 m en contact : A_link = 1 m².
    let aire = 1.0f64;
    assert!(
        proche(l.capacity, f64::from(structure.fracture_energy) * aire),
        "{}",
        l.capacity
    );
    assert!(
        proche(l.tensile, f64::from(structure.fracture_strength) * aire),
        "{}",
        l.tensile
    );
    assert!(
        proche(l.shear, f64::from(structure.fracture_strength) * aire * 0.6),
        "{}",
        l.shear
    );
    // Le bras de levier est la demi-diagonale de la face.
    let bras = 0.5 * (2.0f64).sqrt();
    assert!(proche(l.torque, f64::from(l.shear) * bras), "{}", l.torque);

    // Une arête double : l'aire est quadruplée, le volume octuplé — la capacité suit l'aire.
    let double = la_liaison(&deux_cubes(2.0), AssetOptions::DEFAULT);
    assert!(
        proche(double.capacity, 4.0 * f64::from(l.capacity)),
        "{}",
        double.capacity
    );
    assert!(
        proche(double.tensile, 4.0 * f64::from(l.tensile)),
        "{}",
        double.tensile
    );
}

#[test]
fn t1338_les_options_de_structure_changent_les_capacites_et_les_bornes_les_encadrent() {
    let mut authored = AssetOptions::DEFAULT;
    authored.structure.fracture_energy = 2.0e5;
    let l = la_liaison(&deux_cubes(1.0), authored);
    assert!(proche(l.capacity, 2.0e5));

    // L'aire est bornée par `max_link_area` (4 m²) : un cube de 3 m n'en fait pas plus.
    let grand = la_liaison(&deux_cubes(3.0), AssetOptions::DEFAULT);
    assert!(proche(grand.capacity, 9.3e4 * 4.0), "{}", grand.capacity);
}

#[test]
fn t1338_une_liaison_declaree_n_est_jamais_recalculee() {
    let mut pieces = deux_cubes(1.0);
    pieces[0] = piece("gauche", [0.0, 0.0, 0.0], [0.5, 0.5, 0.5]).axion(
        r#""structural_links":[{"to":"droite","kind":"bolt","capacity":1234.5,"tensile":2.0e6}]"#,
    );
    let l = la_liaison(&pieces, AssetOptions::DEFAULT);
    assert_eq!(l.kind(), Some(LinkKind::Bolt));
    assert!(proche(l.capacity, 1234.5));
    assert!(proche(l.tensile, 2.0e6));
    // Ce que l'auteur ne donne pas s'estime (R-1315, R-1316).
    assert!(l.shear > 0.0 && l.torque > 0.0);
    assert_eq!(
        l.flags & ax_model::dm::integrity::link_flags::SEVERABLE,
        ax_model::dm::integrity::link_flags::SEVERABLE
    );
}

// ---------------------------------------------------------------------------------------------------------------
// T-1339 — CAP-128, les grandes pièces.
// ---------------------------------------------------------------------------------------------------------------

fn coque_de_60_metres() -> Vec<Piece> {
    vec![piece("coque", [0.0, 0.0, 0.0], [30.0, 3.0, 6.0]).decoupe(30)]
}

fn maille_d_un_metre() -> AssetOptions {
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.target_cell_size = Some(1.0);
    authored
}

#[test]
fn t1339_une_coque_de_60_metres_est_pavee_sans_trou_et_les_coutures_sont_egales_au_bit() {
    let compiled = compile_scene(&coque_de_60_metres(), maille_d_un_metre());
    let relu = relis(&compiled);
    let regions = &relu.deform.regions;
    assert!(
        regions.len() >= 4,
        "60 m à 15 mailles par tuile : {} région(s)",
        regions.len()
    );
    assert!(regions.iter().all(|r| r.has(region_flags::TILED)));
    assert!(
        regions.iter().all(|r| r.part == regions[0].part),
        "toutes les tuiles sont de la même part"
    );

    // R-1211 sur chaque tuile, et le plafond est celui de la tuile, pas de la pièce.
    for region in regions {
        assert!(
            region.res.iter().all(|r| (2..=16).contains(r)),
            "{:?}",
            region.res
        );
        assert!(region.max_disp > 0.0 && region.max_disp <= region.max_disp_limit());
    }

    // Pas de trou : les tuiles se suivent le long de x et se touchent exactement (f32 égaux au bit).
    let mut par_x: Vec<&DeformRegionDesc> = regions.iter().collect();
    par_x.sort_by(|a, b| a.obb_center[0].total_cmp(&b.obb_center[0]));
    let borne = |r: &DeformRegionDesc, cote: f32| r.obb_center[0] + cote * r.obb_half[0];
    for paire in par_x.windows(2) {
        assert_eq!(
            borne(paire[0], 1.0).to_bits(),
            borne(paire[1], -1.0).to_bits(),
            "trou ou recouvrement entre deux tuiles"
        );
    }
    // L'ensemble couvre la pièce, de bord à bord.
    assert!(borne(par_x[0], -1.0) <= -30.0 && borne(par_x[par_x.len() - 1], 1.0) >= 30.0);

    // Les coutures : chaque nœud partagé désigne un propriétaire de rang inférieur, à la même position, au bit près.
    assert!(!relu.deform.seams.is_empty());
    for couture in &relu.deform.seams {
        let a = &regions[usize::from(couture.region)];
        let b = &regions[usize::from(couture.owner_region)];
        assert!((couture.owner_region, couture.owner_node) < (couture.region, couture.node));
        let pa = position_monde(a, usize::from(couture.node));
        let pb = position_monde(b, usize::from(couture.owner_node));
        assert_eq!(
            pa.map(f32::to_bits),
            pb.map(f32::to_bits),
            "nœud {}/{} et {}/{}",
            couture.region,
            couture.node,
            couture.owner_region,
            couture.owner_node
        );
    }
    // Une face partagée entre deux tuiles voisines : tous ses nœuds sont des coutures.
    let face = u64::from(regions[0].res[1]) * u64::from(regions[0].res[2]);
    assert_eq!(
        relu.deform.seams.len() as u64,
        face * (regions.len() as u64 - 1),
        "autant de coutures que de nœuds des faces partagées"
    );
}

/// Chaque couture désigne un nœud de propriétaire à la même position, au bit près.
fn verifie_les_coutures(relu: &Relu) {
    let regions = &relu.deform.regions;
    assert!(!relu.deform.seams.is_empty());
    for couture in &relu.deform.seams {
        let a = &regions[usize::from(couture.region)];
        let b = &regions[usize::from(couture.owner_region)];
        let pa = position_monde(a, usize::from(couture.node));
        let pb = position_monde(b, usize::from(couture.owner_node));
        assert_eq!(
            pa.map(f32::to_bits),
            pb.map(f32::to_bits),
            "nœud {}/{} et {}/{}",
            couture.region,
            couture.node,
            couture.owner_region,
            couture.owner_node
        );
    }
}

#[test]
fn t1339_une_maille_qui_n_est_pas_dyadique_ne_casse_pas_les_coutures() {
    // Une maille de 0,37 m n'est pas une puissance de deux : c'est la grille globale, calée sur 2⁻¹⁰ m, qui rend les bords
    // des tuiles représentables sans arrondi (ADR-234 D3). Tuilée en x et en z.
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.target_cell_size = Some(0.37);
    let compiled = compile_scene(&coque_de_60_metres(), authored);
    let relu = relis(&compiled);
    assert!(
        relu.deform.regions.len() > 8,
        "{}",
        relu.deform.regions.len()
    );
    for region in &relu.deform.regions {
        assert!(
            region.res.iter().all(|r| (2..=16).contains(r)),
            "{:?}",
            region.res
        );
        assert!(region.has(region_flags::TILED));
    }
    verifie_les_coutures(&relu);
    // Les bords des tuiles, sur l'axe pavé, sont des multiples de 2⁻¹⁰ m : le pas de la grille globale.
    for region in &relu.deform.regions {
        let bas = f64::from(region.obb_center[0]) - f64::from(region.obb_half[0]);
        let haut = f64::from(region.obb_center[0]) + f64::from(region.obb_half[0]);
        assert_eq!(bas * 1024.0, (bas * 1024.0).round(), "bord bas {bas}");
        assert_eq!(haut * 1024.0, (haut * 1024.0).round(), "bord haut {haut}");
    }
}

#[test]
fn t1339_les_tuiles_sans_sommet_existent_quand_meme() {
    // Une part de deux boîtes lointaines : les tuiles du milieu n'ont aucun sommet, mais un impact qui y tombe doit trouver un
    // lattice, et aucune fente ne doit séparer les deux bouts.
    let pieces = vec![
        piece("gauche", [-25.0, 0.0, 0.0], [2.0, 0.5, 0.5]).axion(r#""part":"flotte""#),
        piece("droite", [25.0, 0.0, 0.0], [2.0, 0.5, 0.5]).axion(r#""part":"flotte""#),
    ];
    let compiled = compile_scene(&pieces, maille_d_un_metre());
    let relu = relis(&compiled);
    let regions = &relu.deform.regions;
    assert_eq!(regions.len(), 4, "{:?}", relu.deform.names);
    let mut par_x: Vec<&DeformRegionDesc> = regions.iter().collect();
    par_x.sort_by(|a, b| a.obb_center[0].total_cmp(&b.obb_center[0]));
    for paire in par_x.windows(2) {
        assert_eq!(
            (paire[0].obb_center[0] + paire[0].obb_half[0]).to_bits(),
            (paire[1].obb_center[0] - paire[1].obb_half[0]).to_bits(),
            "une fente entre deux tuiles"
        );
    }
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    let mut sommets_par_region = vec![0usize; regions.len()];
    for sommet in &geometrie.vertices {
        sommets_par_region[usize::from(sommet.region)] += 1;
    }
    assert_eq!(
        sommets_par_region.iter().filter(|n| **n == 0).count(),
        2,
        "{sommets_par_region:?}"
    );
    verifie_les_coutures(&relu);
}

#[test]
fn t1339_les_faces_declarees_ne_s_ancrent_qu_aux_bords_de_la_piece() {
    // `anchor_faces` désigne des faces de la pièce, non de chaque tuile : les tuiles du milieu n'en ont aucune.
    let pieces = vec![piece("coque", [0.0, 0.0, 0.0], [30.0, 3.0, 6.0])
        .decoupe(30)
        .axion(r#""deform_region":{"anchor_faces":["-x","+x"]}"#)];
    let relu = relis(&compile_scene(&pieces, maille_d_un_metre()));
    let regions = &relu.deform.regions;
    assert!(regions.len() >= 4);
    let dernier = regions.len() - 1;
    for (rang, region) in regions.iter().enumerate() {
        let [rx, _, _] = region.res.map(usize::from);
        assert_eq!(
            region.has(region_flags::ANCHORED_BORDER),
            rang == 0 || rang == dernier,
            "région {rang}"
        );
        for noeud in 0..region.node_count as usize {
            let x = noeud % rx;
            let attendu = (rang == 0 && x == 0) || (rang == dernier && x == rx - 1);
            assert_eq!(
                ancre(&relu.deform, rang, noeud),
                attendu,
                "région {rang}, nœud {noeud}"
            );
        }
    }
}

#[test]
fn t1339_une_piece_courte_n_est_ni_pavee_ni_cousue() {
    // Une coque courte tient dans un lattice : ni pavage, ni couture.
    let petite = vec![piece("coque", [0.0, 0.0, 0.0], [5.0, 1.0, 2.0])];
    let relu = relis(&compile_scene(&petite, maille_d_un_metre()));
    assert_eq!(relu.deform.regions.len(), 1);
    assert!(relu.deform.seams.is_empty());
    assert!(!relu.deform.regions[0].has(region_flags::TILED));
}

#[test]
fn t1339_les_sommets_de_la_coque_appartiennent_chacun_a_une_tuile_qui_les_contient() {
    let compiled = compile_scene(&coque_de_60_metres(), maille_d_un_metre());
    let relu = relis(&compiled);
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    for sommet in &geometrie.vertices {
        let region = &relu.deform.regions[usize::from(sommet.region)];
        let p = sommet.position;
        // Dans l'OBB de sa tuile (les tuiles sont alignées sur les axes, rotation identité).
        for axe in 0..3 {
            let ecart = (p[axe] - region.obb_center[axe]).abs() - region.obb_half[axe];
            assert!(
                ecart <= 1e-4,
                "sommet {p:?} hors de sa tuile (axe {axe}, écart {ecart})"
            );
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// La validation voit les mêmes fautes que la compilation évite.
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t1339_la_validation_refuse_une_couture_dont_les_noeuds_ne_se_placent_pas_aux_memes_bits() {
    use ax_asset::validate::{validate, AssetView, Violation};
    let compiled = compile_scene(&coque_de_60_metres(), maille_d_un_metre());
    let mut relu = relis(&compiled);
    let vue = |deform: &DeformSection, structure: &StructureSection| {
        let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
        let geometrie =
            decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
        let nodes = decode_nodes(&fichier.section(SectionTag::NODE).unwrap().unwrap()).unwrap();
        let parts: Vec<_> = structure
            .parts
            .iter()
            .map(|p| ax_model::dm::scene::PartDesc {
                name_hash: p.name_hash,
                root_node: p.root_node,
                parent_part: p.parent_part,
                _pad: 0,
                flags: 0,
                max_health: 0.0,
                structural_capacity: 0.0,
                detach_threshold: 0.0,
                propagation: 0.0,
                mass: 0.0,
                material: NONE_U16,
                region_first: p.region_first,
                region_count: p.region_count,
                _pad2: 0,
                mesh_intact: u32::MAX,
                mesh_damaged: u32::MAX,
                mesh_destroyed: u32::MAX,
                debris_definition: 0,
            })
            .collect();
        let rapport = validate(
            &AssetView {
                nodes: &nodes.nodes,
                meshes: &geometrie.meshes,
                vertices: &geometrie.vertices,
                indices: &geometrie.indices,
                parts: &parts,
                regions: &deform.regions,
                links: &structure.links,
                anchor_masks: &deform.anchor_masks,
                part_order: &structure.order,
                hull_bindings: &deform.bindings,
                seams: &deform.seams,
                max_regions: Some(254),
                deformation_compiled: true,
                ..AssetView::default()
            },
            &[],
        );
        rapport.errors
    };
    let fautes = vue(&relu.deform, &relu.structure);
    assert!(
        fautes.is_empty(),
        "la sortie du compilateur est valide : {fautes:?}"
    );

    // Déplacer d'un ulp le centre d'une tuile décale ses nœuds : la couture n'est plus égale au bit.
    relu.deform.regions[1].obb_center[0] =
        f32::from_bits(relu.deform.regions[1].obb_center[0].to_bits() + 1);
    let fautes = vue(&relu.deform, &relu.structure);
    assert!(
        fautes
            .iter()
            .any(|e| matches!(e.violation, Violation::SeamInvalid { .. })),
        "{fautes:?}"
    );
}

// ---------------------------------------------------------------------------------------------------------------
// Les mutations de C-28 : ce que les essais précédents laissaient passer.
// ---------------------------------------------------------------------------------------------------------------

/// L'écart entre deux nœuds voisins d'une région sur un axe, en mètres.
fn pas_des_noeuds(region: &DeformRegionDesc, axe: usize) -> f64 {
    2.0 * f64::from(region.obb_half[axe]) / f64::from(region.res[axe] - 1)
}

#[test]
fn t1339_les_noeuds_d_un_axe_pave_tombent_sur_le_pas_de_la_grille() {
    // Une maille d'un mètre : sur l'axe pavé, un nœud par mètre, donc une résolution de « cellules + 1 », jamais « cellules ».
    let relu = relis(&compile_scene(&coque_de_60_metres(), maille_d_un_metre()));
    for region in &relu.deform.regions {
        assert!(
            (pas_des_noeuds(region, 0) - 1.0).abs() < 1e-6,
            "pas {} sur x, résolution {:?}",
            pas_des_noeuds(region, 0),
            region.res
        );
    }
    // Une maille qui n'est pas une puissance de deux : le pas est celui de la grille globale, la maille arrondie au 2⁻¹⁰ m le
    // plus proche — après le grossissement que la limite de régions a pu demander —, sur x et sur z.
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.target_cell_size = Some(0.37);
    let compiled = compile_scene(&coque_de_60_metres(), authored);
    let relu = relis(&compiled);
    let maille = f64::from(0.37f32) * compiled.deform.as_ref().unwrap().cell_growth;
    let pas = (maille * 1024.0).round() / 1024.0;
    for region in &relu.deform.regions {
        for axe in [0, 2] {
            assert!(
                (pas_des_noeuds(region, axe) - pas).abs() < 1e-6,
                "pas {} sur l'axe {axe}",
                pas_des_noeuds(region, axe)
            );
        }
    }
}

#[test]
fn t1339_un_axe_qui_tient_au_plafond_n_est_pas_pave() {
    // Huit mètres de long à la maille de 10 cm : x est pavé. Un mètre soixante de large : seize mailles, la résolution maximale,
    // donc un seul lattice sur y — le pavage ne commence qu'au-delà du plafond.
    let pieces = vec![piece("poutre", [0.0; 3], [4.0, 0.8, 0.4]).decoupe(8)];
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.target_cell_size = Some(0.1);
    let relu = relis(&compile_scene(&pieces, authored));
    let regions = &relu.deform.regions;
    assert!(regions.len() > 1, "{:?}", relu.deform.names);
    for region in regions {
        assert_eq!(
            region.res[1], 16,
            "y tient en un lattice : {:?}",
            region.res
        );
    }
    let sur_y: BTreeSet<_> = relu
        .deform
        .names
        .iter()
        .map(|nom| nom.rsplit('_').nth(1).unwrap().to_owned())
        .collect();
    assert_eq!(
        sur_y.len(),
        1,
        "une seule tuile sur y : {:?}",
        relu.deform.names
    );
}

#[test]
fn t1339_un_sommet_sur_le_bord_de_deux_tuiles_va_a_la_suivante() {
    // Trente mètres à la maille d'un mètre : deux tuiles de quinze mailles, qui se rejoignent en x = 0. Un sommet posé sur ce
    // bord est dans la cellule qui commence là : celle de la tuile suivante (ADR-234 D3).
    let pieces = vec![piece("barre", [0.0; 3], [15.0, 0.5, 0.5]).decoupe(30)];
    let compiled = compile_scene(&pieces, maille_d_un_metre());
    let relu = relis(&compiled);
    assert_eq!(relu.deform.regions.len(), 2, "{:?}", relu.deform.names);
    let fichier = A3dFile::open(&compiled.bytes, A3dLimits::new(1 << 28)).expect("conteneur");
    let geometrie = decode_geometry(&fichier.section(SectionTag::GEOM).unwrap().unwrap()).unwrap();
    let mut sur_le_bord = 0;
    for sommet in geometrie.vertices.iter().filter(|v| v.position[0] == 0.0) {
        let region = &relu.deform.regions[usize::from(sommet.region)];
        assert!(
            region.obb_center[0] > 0.0,
            "un sommet en x = 0 appartient à la tuile qui commence en x = 0, pas à celle qui y finit"
        );
        sur_le_bord += 1;
    }
    assert!(sur_le_bord > 0, "la barre a des sommets en x = 0");
}

#[test]
fn t1336_le_plafond_de_regions_atteint_pile_ne_grossit_pas_la_maille() {
    // Une poutre pavée en six tuiles : avec six régions permises, la maille reste ; avec cinq, elle grossit pour y tenir.
    let pieces = vec![piece("poutre", [0.0; 3], [4.0, 0.25, 0.25])];
    let mut authored = AssetOptions::DEFAULT;
    authored.deformation.max_regions = 6;
    let compiled = compile_scene(&pieces, authored);
    let relu = relis(&compiled);
    assert_eq!(relu.deform.regions.len(), 6, "{:?}", relu.deform.names);
    assert!(compiled.deform.as_ref().unwrap().cell_growth <= 1.0 + 1e-12);
    assert!(!compiled
        .warnings
        .iter()
        .any(|w| w.contains("maille agrandie")));

    authored.deformation.max_regions = 5;
    let compiled = compile_scene(&pieces, authored);
    let relu = relis(&compiled);
    assert!(relu.deform.regions.len() <= 5, "{:?}", relu.deform.names);
    assert!(compiled.deform.as_ref().unwrap().cell_growth > 1.0);
    assert!(compiled
        .warnings
        .iter()
        .any(|w| w.contains("maille agrandie")));
}

#[test]
fn t1330_un_max_disp_declare_au_dela_du_plafond_est_ramene_au_plafond() {
    let cube = |max_disp: f32| {
        vec![piece("cube", [0.0; 3], [0.5, 0.5, 0.5]).axion(&format!(
            r#""deform_region":{{"name":"c","resolution":[4,4,4],"max_disp":{max_disp}}}"#
        ))]
    };
    // Sous le plafond (R-1211 : la plus petite demi-dimension, 0,5 m), la valeur de l'auteur est gardée.
    let relu = relis(&compile_scene(&cube(0.4), AssetOptions::DEFAULT));
    assert!((relu.deform.regions[0].max_disp - 0.4).abs() < 1e-6);
    // Au-delà, même de peu, elle est ramenée au plafond, et dite.
    let compiled = compile_scene(&cube(0.6), AssetOptions::DEFAULT);
    let region = relis(&compiled).deform.regions[0];
    assert!(
        (region.max_disp - region.max_disp_limit()).abs() < 1e-6,
        "{}",
        region.max_disp
    );
    assert!(
        compiled.warnings.iter().any(|w| w.contains("max_disp")),
        "{:?}",
        compiled.warnings
    );
}

// ---------------------------------------------------------------------------------------------------------------
// T-1545 — la déchirure se déclare (ADR-245 D3).
// ---------------------------------------------------------------------------------------------------------------

#[test]
fn t1545_l_auteur_dit_quelle_region_se_dechire_tuiles_comprises() {
    let mut pieces = carrosserie();
    // Le châssis, que l'automatique pave, le capot, et un toit qui dit non.
    pieces[0] = pieces[0]
        .clone()
        .axion(r#""deform_region":{"allow_tear":true}"#);
    pieces[1] = pieces[1]
        .clone()
        .axion(r#""deform_region":{"allow_tear": true,"resolution":[6,2,5]}"#);
    pieces[2] = pieces[2]
        .clone()
        .axion(r#""deform_region":{"allow_tear":false}"#);
    let compiled = compile_scene(&pieces, AssetOptions::DEFAULT);
    let relu = relis(&compiled);
    let mut tuiles = 0;
    for (region, nom) in relu.deform.regions.iter().zip(&relu.deform.names) {
        assert_eq!(
            region.has(region_flags::ALLOW_TEAR),
            !nom.starts_with("toit"),
            "{nom}"
        );
        tuiles += u32::from(region.has(region_flags::TILED | region_flags::ALLOW_TEAR));
    }
    assert!(
        tuiles > 1,
        "le châssis est pavé, et chaque tuile se déchire"
    );
    assert!(!compiled.warnings.iter().any(|w| w.contains("allow_tear")));

    // Rien de dit : rien ne se déchire. Une valeur illisible se signale, et ne déchire rien.
    let relu = relis(&compile_scene(&carrosserie(), AssetOptions::DEFAULT));
    assert!(!relu
        .deform
        .regions
        .iter()
        .any(|r| r.has(region_flags::ALLOW_TEAR)));
    pieces[0] = piece("chassis", [0.0, 0.0, 0.0], [2.0, 0.25, 0.9])
        .axion(r#""deform_region":{"allow_tear":"oui"}"#);
    let compiled = compile_scene(&pieces[..1], AssetOptions::DEFAULT);
    assert!(compiled.warnings.iter().any(|w| w.contains("allow_tear")));
    assert!(!relis(&compiled).deform.regions[0].has(region_flags::ALLOW_TEAR));
}
