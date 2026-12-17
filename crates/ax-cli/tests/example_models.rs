//! T-630..T-635, moitié native — les modèles des dix definitions de démonstration (R-1790)
//! compilent par la chaîne d'assets du jeu, puis se chargent (ADR-134, option A).
//!
//! L'autre moitié, la definition elle-même (embarquée, filtrée par `content.examples`, schéma 1
//! sans faute), est `ExampleDefinitionsTest` côté Java. Celle-ci tourne ici parce que `cargo test`
//! tourne partout, alors qu'un test JUnit qui exigerait la bibliothèque native serait sauté là où
//! elle n'est pas encore construite.
//!
//! La compilation est celle du jeu (R-830) : `compile_source` appelle `ax_asset::compile::compile`,
//! `validate_container` relit le conteneur comme le chargement du jeu. Au-delà, chaque test vérifie
//! que le modèle est découpé et annoté pour les systèmes qu'il exercera (ADR-134) : rôles de node
//! (roues, siège, sockets, ancrages de tissu), colliders, et nodes de travail jamais rendus (R-910).

use ax_asset::a3d::{decode_nodes, A3dFile, A3dLimits, SectionTag};
use ax_asset::import::SourceFormat;
use ax_cli::{compile_source, max_compiled_bytes, options, validate_container};
use ax_model::dm::scene::node_flags;
use std::path::PathBuf;

/// Un node du conteneur compilé : son nom, ses drapeaux, sa position dans son parent.
struct Node {
    name: String,
    flags: u32,
    translation: [f32; 3],
}

/// Ce que la compilation d'un exemple a produit.
struct Compiled {
    colliders: usize,
    nodes: Vec<Node>,
}

impl Compiled {
    /// Les nodes qui portent un drapeau, par nom, dans l'ordre du conteneur.
    fn with(&self, flag: u32) -> Vec<&str> {
        self.nodes
            .iter()
            .filter(|node| node.flags & flag != 0)
            .map(|node| node.name.as_str())
            .collect()
    }

    /// Les drapeaux d'un node nommé.
    fn flags(&self, name: &str) -> u32 {
        self.nodes
            .iter()
            .find(|node| node.name == name)
            .unwrap_or_else(|| panic!("node « {name} » absent du modèle"))
            .flags
    }

    fn visible(&self, name: &str) -> bool {
        self.flags(name) & node_flags::VISIBLE != 0
    }

    /// La position d'un node nommé dans son parent.
    fn translation(&self, name: &str) -> [f32; 3] {
        self.nodes
            .iter()
            .find(|node| node.name == name)
            .unwrap_or_else(|| panic!("node « {name} » absent du modèle"))
            .translation
    }
}

/// Le modèle embarqué d'un exemple, tel que le JAR le porte.
fn model(name: &str) -> Vec<u8> {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../content/examples/axion/models/example")
        .join(format!("{name}.glb"));
    std::fs::read(&path).unwrap_or_else(|error| panic!("{} : {error}", path.display()))
}

/// Compile un exemple comme le jeu, recharge le conteneur, et en relit les nodes.
fn compile(name: &str) -> Compiled {
    let source = model(name);
    let options = options(&format!("{name}.glb"), &source, false);
    // Un GLB porte tout : aucun fichier voisin à résoudre.
    let compiled = compile_source(&source, SourceFormat::Glb, |_| None, &options)
        .unwrap_or_else(|error| panic!("{name} : compilation refusée — {error}"));
    assert!(
        compiled.warnings.is_empty(),
        "{name} : un exemple compile sans avertissement — {:?}",
        compiled.warnings
    );

    let limits = A3dLimits::new(max_compiled_bytes());
    validate_container(&compiled.bytes, limits)
        .unwrap_or_else(|error| panic!("{name} : le conteneur ne se chargerait pas — {error}"));

    let file = A3dFile::open(&compiled.bytes, limits).expect("conteneur");
    let section = file
        .section(SectionTag::NODE)
        .expect("section NODE lisible")
        .expect("section NODE présente");
    let table = decode_nodes(&section).expect("nodes");
    let nodes = table
        .nodes
        .iter()
        .zip(table.names)
        .map(|(node, name)| Node {
            name,
            flags: node.flags,
            translation: node.local.translation,
        })
        .collect();
    Compiled {
        colliders: compiled.collider_count,
        nodes,
    }
}

#[test]
fn t630_crate_compile_et_se_charge() {
    let crate_ = compile("crate");
    assert_eq!(crate_.colliders, 1);
    assert!(crate_.visible("caisse") && crate_.visible("couvercle"));
    assert!(
        !crate_.visible("caisse_collider"),
        "R-910 : un collider n'est pas rendu"
    );
}

#[test]
fn t631_buggy_compile_et_se_charge() {
    let buggy = compile("buggy");
    // Le châssis, et le capot : sa charnière en fait un second corps, qui a besoin du sien.
    assert_eq!(buggy.colliders, 2);
    assert!(
        !buggy.visible("capot_collider"),
        "R-910 : un collider n'est pas rendu"
    );
    assert_eq!(
        buggy.with(node_flags::WHEEL),
        [
            "roue_arriere_droite",
            "roue_arriere_gauche",
            "roue_avant_droite",
            "roue_avant_gauche"
        ]
    );
    assert_eq!(buggy.with(node_flags::SEAT), ["siege_conducteur"]);
    // §6.5 : -Z avant, +X droite (ADR-159, tranche 3).
    for (roue, x, z) in [
        ("roue_avant_gauche", -1.0, -1.0),
        ("roue_avant_droite", 1.0, -1.0),
        ("roue_arriere_gauche", -1.0, 1.0),
        ("roue_arriere_droite", 1.0, 1.0),
    ] {
        let [px, _, pz] = buggy.translation(roue);
        assert!(px * x > 0.0 && pz * z > 0.0, "{roue} en ({px}, {pz})");
    }
    assert!(buggy.translation("capot")[2] < 0.0, "le capot devant");
    assert!(
        buggy.translation("phares")[2] < 0.0,
        "les phares devant (ADR-163 D3)"
    );
    assert!(
        buggy.translation("attelage")[2] > 0.0,
        "l'attelage derrière"
    );
    assert_eq!(buggy.with(node_flags::SOCKET), ["attelage"]);
    for part in ["chassis", "carrosserie", "capot", "volant", "phares"] {
        assert!(buggy.visible(part), "{part} est rendu");
    }
    assert!(
        !buggy.visible("attelage"),
        "R-910 : un socket n'est pas rendu"
    );
    assert!(!buggy.visible("chassis_collider"));
}

#[test]
fn t632_flag_compile_et_se_charge() {
    let flag = compile("flag");
    assert_eq!(flag.colliders, 2);
    assert_eq!(
        flag.with(node_flags::CLOTH_ANCHOR),
        ["ancrage_bas", "ancrage_haut"]
    );
    for anchor in ["ancrage_bas", "ancrage_haut"] {
        assert!(!flag.visible(anchor), "R-910 : un ancrage n'est pas rendu");
    }
    assert!(flag.visible("drapeau") && flag.visible("mat") && flag.visible("socle_beton"));
}

#[test]
fn t633_barrier_compile_et_se_charge() {
    let barrier = compile("barrier");
    assert_eq!(barrier.colliders, 3, "un collider par part");
    for part in ["glissiere", "poteau_gauche", "poteau_droit"] {
        assert!(barrier.visible(part), "{part} est rendu");
        assert!(!barrier.visible(&format!("{part}_collider")));
    }
}

#[test]
fn t634_winch_rope_compile_et_se_charge() {
    let winch = compile("winch_rope");
    assert_eq!(winch.colliders, 1);
    assert_eq!(winch.with(node_flags::SOCKET), ["sortie_cable"]);
    assert!(
        !winch.visible("sortie_cable"),
        "R-910 : un socket n'est pas rendu"
    );
    for part in ["socle", "tambour", "cable_enroule", "manivelle", "crochet"] {
        assert!(winch.visible(part), "{part} est rendu");
    }
}

/// T-635 (ADR-201, A67) : le réducteur — un socle et trois roues, chacune un corps à son collider (le moyeu), ses
/// vues et un repère qui montre qu'elle tourne.
#[test]
fn t635_gearbox_compile_et_se_charge() {
    let gearbox = compile("gearbox");
    assert_eq!(gearbox.colliders, 4, "un collider par corps");
    for body in [
        "socle",
        "pignon_moteur",
        "roue_intermediaire",
        "roue_sortie",
    ] {
        assert!(!gearbox.visible(&format!("{body}_collider")));
        assert!(gearbox.visible(&format!("{body}_vue")), "{body} est rendu");
    }
    for wheel in ["pignon_moteur", "roue_intermediaire", "roue_sortie"] {
        assert!(gearbox.visible(&format!("{wheel}_repere")));
    }
    assert!(gearbox.visible("roue_intermediaire_pignon"));
}

/// T-636 (ADR-204, tranche 2) : la luge à réaction — un seul corps, un collider pour la coque et les patins ; la tuyère,
/// sa flamme et le propulseur de lacet se rendent, le collider non.
#[test]
fn t636_jet_sled_compile_et_se_charge() {
    let luge = compile("jet_sled");
    assert_eq!(luge.colliders, 1, "la coque et les patins, une boîte");
    assert!(!luge.visible("chassis_collider"));
    for vue in [
        "chassis_coque",
        "chassis_patins",
        "tuyere_vue",
        "flamme",
        "lacet_vue",
    ] {
        assert!(luge.visible(vue), "{vue} est rendu");
    }
}

/// T-388 (ADR-215, tranche 3) : la moto — un seul corps, un collider pour le cadre (les roues ne sont que des rayons) ;
/// la roue avant est dans la fourche, qui braque avec elle, à l'aplomb de son centre ; l'empattement est de 1,4.
#[test]
fn t388_moto_compile_et_se_charge() {
    let moto = compile("moto");
    assert_eq!(moto.colliders, 1, "le cadre, une boîte");
    assert!(!moto.visible("chassis_collider"));
    for vue in [
        "chassis_peinture",
        "chassis_acier",
        "chassis_selle",
        "fourche_vue",
        "phare",
        "roue_avant_pneu",
        "roue_avant_repere",
        "roue_arriere_pneu",
        "roue_arriere_repere",
    ] {
        assert!(moto.visible(vue), "{vue} est rendu");
    }
    assert_eq!(
        moto.translation("roue_avant"),
        [0.0, 0.0, 0.0],
        "au pivot de la fourche"
    );
    let (fourche, arriere) = (
        moto.translation("fourche"),
        moto.translation("roue_arriere"),
    );
    assert!((arriere[2] - fourche[2] - 1.4).abs() < 1e-6, "empattement");
    assert_eq!(
        fourche[1], arriere[1],
        "deux roues de même rayon, à la même hauteur"
    );
}

/// T-383 (ADR-219, tranche 4) : les marcheurs d'exemple — chaque patte est une chaîne de nodes rendus, de la hanche au
/// pied, chacun enfant du précédent ; le collider d'un segment est un enfant du node où il commence, et ne se rend pas.
#[test]
fn t383_les_marcheurs_compilent_et_se_chargent() {
    for (nom, pattes) in [
        ("quadruped", vec!["av_g", "av_d", "ar_g", "ar_d"]),
        ("biped", vec!["g", "d"]),
    ] {
        let marcheur = compile(nom);
        for patte in pattes {
            for node in ["hanche", "genou", "pied"] {
                let nom_node = format!("{node}_{patte}");
                assert!(
                    marcheur.nodes.iter().any(|n| n.name == nom_node),
                    "{nom} : {nom_node} absent"
                );
            }
        }
        assert!(marcheur.colliders > 0, "{nom} : des colliders");
    }
}

/// ADR-177 D2 : le mannequin du joueur compile par la chaîne d'assets du jeu et se charge, comme n'importe quel modèle ;
/// ses douze parties sont des nodes, aux noms que le jeu leur donne.
#[test]
fn t_mannequin_compile_et_se_charge() {
    for (name, bytes) in ax_cli::mannequin_files() {
        let options = options(name, bytes, false);
        let compiled = compile_source(bytes, SourceFormat::Glb, |_| None, &options)
            .unwrap_or_else(|error| panic!("{name} : compilation refusée — {error}"));
        let limits = A3dLimits::new(max_compiled_bytes());
        validate_container(&compiled.bytes, limits)
            .unwrap_or_else(|error| panic!("{name} : le conteneur ne se chargerait pas — {error}"));
        let file = A3dFile::open(&compiled.bytes, limits).expect("conteneur");
        let section = file
            .section(SectionTag::NODE)
            .expect("section NODE lisible")
            .expect("section NODE présente");
        let table = decode_nodes(&section).expect("nodes");
        for part in [
            "head",
            "hat",
            "body",
            "jacket",
            "right_arm",
            "right_sleeve",
            "left_arm",
            "left_sleeve",
            "right_leg",
            "right_pants",
            "left_leg",
            "left_pants",
        ] {
            assert!(
                table.names.iter().any(|node| node == part),
                "{name} : la partie « {part} » manque aux nodes {:?}",
                table.names
            );
        }
    }
}
