//! T-842 — chaque comportement du tableau de 11.3 reproduit par un scénario, avec les matériaux de base réels de
//! `content/examples/axion/physics_materials` complétés comme Java les complète (acier générique, loi de Tabor).
//!
//! Trois mesures, aucune impression : le creux permanent et sa largeur lus dans le champ du serveur après un choc de même
//! énergie au même point d'un buggy tout entier fait de la matière (vraie frontière, `IMPACT_IN`) ; la part du creux qui
//! revient, lue dans le champ d'un côté qui regarde (`DeformStore`, le serveur ne tenant pas d'élastique, R-1229) ; la part
//! d'énergie qui passe à la structure, lue dans la répartition de C-35.
//!
//! Ce qui n'appartient pas à M6 n'est pas jugé : la rupture nette du verre, du bois et de la pierre est à M7 ; le tissu
//! relève du solveur de particules, à M8.
//!
//! Son propre binaire : la session native est globale au processus.

// On exerce des points d'entrée `unsafe extern "C"` : c'est l'objet du test.
#![allow(unsafe_code)]

#[path = "common/choc.rs"]
mod choc;
mod common;

use ax_asset::a3d::{decode_deform, A3dFile, A3dLimits, SectionTag};
use ax_deform::{
    Clock, DeformDefinition, DeformMaterial, DeformSettings, DeformStore, RegionDef, Serial,
};
use ax_det::{ImpactCodes, Lattice, QuantizedImpact};
use ax_model::buffer::{BufferHeader, BufferKind, HEADER_BYTES};
use ax_model::dm::commands::{opcode, CommandStreamHeader};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::impact::{impact_flags, ExternalImpact, ImpactOrigin};
use ax_model::dm::integrity::DeformRegionDesc;
use ax_model::dm::physics::{material_flags, PhysicsMaterial};
use ax_physics::damage::{distribute, DamageMaterial, DamageSettings, Share};
use axion_native::abi::{
    axion_buffer_acquire, axion_init, axion_sim_collect, axion_sim_submit, AxionBufferInfo,
    AxionCollectResult, AXION_OK, AXION_SIDE_SERVER,
};
use std::sync::{Arc, OnceLock};

const ASSET: u64 = 0x0A51_0000_0000_0842;
const MATIERES: [&str; 8] = [
    "steel",
    "aluminium",
    "plastic",
    "glass",
    "rubber",
    "wood",
    "stone",
    "flesh",
];
/// L'énergie du choc : une collision de route (voir T-1499) ; la moitié est absorbée (`energy_absorption` générique).
const ENERGIE: f32 = 3.0e5;
/// L'énergie déformante du choc qui mesure le retour : assez faible pour qu'aucune matière n'enfonce un nœud de plus d'une
/// demi-maille (7 cm) — au-delà, la garde contre les cellules retournées (R-1201) rogne l'élastique et fausserait la mesure.
const ENERGIE_DU_RETOUR: f32 = 1.0e4;
/// Celle de la chair, deux mille cinq cents fois moins dure que l'acier.
const ENERGIE_SUR_LA_CHAIR: f32 = 200.0;
/// Le point frappé, au-dessus du toit.
const POINT: [f64; 3] = [0.0, 101.25, -0.53];

// --- Les matériaux réels -------------------------------------------------------------------------------------------------

fn lire(relatif: &str) -> String {
    let path = format!("{}/../../{relatif}", env!("CARGO_MANIFEST_DIR"));
    std::fs::read_to_string(&path).unwrap_or_else(|error| panic!("{path} : {error}"))
}

/// La valeur d'une clé d'un matériau d'exemple, s'il la déclare.
fn declaree(nom: &str, cle: &str) -> Option<f32> {
    let text = lire(&format!(
        "content/examples/axion/physics_materials/{nom}.json"
    ));
    assert!(
        !text.contains("\"parent\""),
        "{nom} : un parent n'est pas lu ici"
    );
    let (_, after) = text.split_once(&format!("\"{cle}\":"))?;
    let value = after.split([',', '}', '\n']).next()?.trim();
    Some(
        value
            .parse()
            .unwrap_or_else(|_| panic!("{nom}.{cle} : {value}")),
    )
}

/// La valeur de l'acier générique, lue dans `GenericSteel.java`, qui fait foi.
fn generique(champ: &str) -> f32 {
    let text = lire("java/axion-mod/src/main/java/dev/axion/definition/GenericSteel.java");
    let (_, after) = text
        .split_once(&format!("values.put(Field.{champ}, "))
        .unwrap_or_else(|| panic!("GenericSteel : pas de {champ}"));
    let value = after.split(')').next().expect("valeur").trim();
    value
        .parse()
        .unwrap_or_else(|_| panic!("{champ} : {value}"))
}

fn drapeaux(nom: &str) -> u32 {
    let text = lire(&format!(
        "content/examples/axion/physics_materials/{nom}.json"
    ));
    let list = text
        .split_once("\"flags\":")
        .map_or("", |(_, after)| after.split(']').next().expect("liste"));
    [
        ("\"brittle\"", material_flags::BRITTLE),
        ("\"ductile\"", material_flags::DUCTILE),
        ("\"soft\"", material_flags::SOFT),
        ("\"rigid\"", material_flags::RIGID),
        ("\"flammable\"", material_flags::FLAMMABLE),
        ("\"non_deformable\"", material_flags::NON_DEFORMABLE),
    ]
    .iter()
    .filter(|(word, _)| list.contains(word))
    .fold(0, |flags, (_, bit)| flags | bit)
}

/// Le matériau tel que la table le reçoit : ce que le fichier déclare, le reste de l'acier générique, la dureté dynamique
/// absente déduite de la limite d'élasticité (Tabor, bornée).
fn matiere(nom: &str, rang: u64) -> PhysicsMaterial {
    let champ = |cle: &str, generic: &str| declaree(nom, cle).unwrap_or_else(|| generique(generic));
    let yield_strength = champ("yield_strength", "YIELD_STRENGTH");
    PhysicsMaterial {
        name_hash: rang,
        friction: champ("friction", "FRICTION"),
        density: champ("density", "DENSITY"),
        hardness: champ("hardness", "HARDNESS"),
        stiffness: champ("stiffness", "STIFFNESS"),
        elasticity: champ("elasticity", "ELASTICITY"),
        plasticity: champ("plasticity", "PLASTICITY"),
        yield_strength,
        fracture_strength: champ("fracture_strength", "FRACTURE_STRENGTH"),
        deformation_resistance: champ("deformation_resistance", "DEFORMATION_RESISTANCE"),
        max_strain: champ("max_strain", "MAX_STRAIN"),
        damping: champ("damping", "DAMPING"),
        fracture_energy: champ("fracture_energy", "FRACTURE_ENERGY"),
        hardness_pressure: declaree(nom, "hardness_pressure")
            .unwrap_or_else(|| (3.0 * yield_strength).clamp(1.0e5, 1.0e11)),
        indenter_radius_ref: champ("indenter_radius_ref", "INDENTER_RADIUS_REF"),
        spread_factor: champ("spread_factor", "SPREAD_FACTOR"),
        thickness_spread: champ("thickness_spread", "THICKNESS_SPREAD"),
        damage_multiplier: champ("damage_multiplier", "DAMAGE_MULTIPLIER"),
        energy_absorption: champ("energy_absorption", "ENERGY_ABSORPTION"),
        scratch_resistance: champ("scratch_resistance", "SCRATCH_RESISTANCE"),
        burn_threshold: champ("burn_threshold", "BURN_THRESHOLD"),
        soil_rate: champ("soil_rate", "SOIL_RATE"),
        flags: drapeaux(nom),
        ..PhysicsMaterial::read_le(&[0; PhysicsMaterial::BYTES]).expect("matériau")
    }
}

// --- Le choc par la vraie frontière --------------------------------------------------------------------------------------

/// Ce que le champ du serveur garde d'un choc : le plus grand creux, la distance du nœud le plus creusé au plus lointain
/// nœud déplacé de sa région, et le nombre de nœuds déplacés.
#[derive(Debug, Clone, Copy)]
struct Creux {
    profondeur: f32,
    rayon: f32,
    noeuds: usize,
}

fn mesurer(modele: &[u8], champs: &[choc::Champ]) -> Creux {
    let file = A3dFile::open(modele, A3dLimits::new(1 << 26)).expect("conteneur");
    let section = file
        .section(SectionTag::DEFM)
        .expect("lisible")
        .expect("DEFM");
    let regions = decode_deform(&section).expect("régions").regions;
    let mut creux = Creux {
        profondeur: 0.0,
        rayon: 0.0,
        noeuds: 0,
    };
    for (name, moves) in champs {
        let region = regions
            .iter()
            .find(|r| r.name_hash == *name)
            .expect("région connue");
        let lattice = Lattice::new(
            region.res,
            region.obb_center,
            region.obb_half,
            region.obb_rot,
        )
        .expect("grille");
        let res = region.res.map(usize::from);
        let place = |n: usize| lattice.node(n % res[0], n / res[0] % res[1], n / (res[0] * res[1]));
        let moved: Vec<(usize, f32)> = moves
            .iter()
            .map(|m| choc::longueur(*m))
            .enumerate()
            .filter(|(_, l)| *l > 0.0)
            .collect();
        let Some(&(deepest, depth)) = moved.iter().max_by(|a, b| a.1.total_cmp(&b.1)) else {
            continue;
        };
        creux.noeuds += moved.len();
        if depth > creux.profondeur {
            creux.profondeur = depth;
            let at = place(deepest);
            creux.rayon = moved
                .iter()
                .map(|(n, _)| choc::longueur([0, 1, 2].map(|c| place(*n)[c] - at[c])))
                .fold(0.0, f32::max);
        }
    }
    creux
}

fn put_impacts(ctx: u64, impacts: &[ExternalImpact]) {
    let mut bytes = Vec::new();
    for impact in impacts {
        impact.write_le(&mut bytes);
    }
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
            BufferKind::ImpactIn.as_u32(),
            bytes.len() as u64,
            &raw mut info,
        );
        assert_eq!(code, AXION_OK);
        std::slice::from_raw_parts_mut(info.ptr, usize::try_from(info.capacity).unwrap())
    };
    BufferHeader {
        kind: BufferKind::ImpactIn,
        generation: info.generation,
        schema_version: 1,
        payload_len: bytes.len() as u64,
        element_count: impacts.len() as u32,
        crc32c: 0,
    }
    .write(view);
    view[HEADER_BYTES..HEADER_BYTES + bytes.len()].copy_from_slice(&bytes);
}

fn frapper(ctx: u64, impacts: &[ExternalImpact]) {
    let mut stream = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    stream.extend_from_slice(&0u32.to_le_bytes());
    choc::put(ctx, &stream, 0);
    put_impacts(ctx, impacts);
    let mut result = AxionCollectResult::default();
    // SAFETY: `result` est une variable locale.
    unsafe {
        assert_eq!(axion_sim_submit(ctx, 1, 0, impacts.len() as u32), AXION_OK);
        assert_eq!(axion_sim_collect(ctx, u64::MAX, &raw mut result), AXION_OK);
    }
}

/// Le même choc sur un buggy de chacune des [`MATIERES`] : le creux que le serveur garde, dans leur ordre.
fn chocs() -> Vec<Creux> {
    let mut ctx = 0u64;
    // SAFETY: configuration absente, `ctx` local.
    let code = unsafe { axion_init(std::ptr::null(), 0, AXION_SIDE_SERVER, &raw mut ctx) };
    assert_eq!(code, AXION_OK);
    let modele = choc::modele("buggy", ASSET);
    let definitions: Vec<(u64, Vec<u8>)> = (0..MATIERES.len() as u16)
        .map(|m| {
            (
                0x0DEF_0000_0842_0000 + u64::from(m),
                choc::defn_buggy([m; 3]),
            )
        })
        .collect();
    choc::inscrire(ctx, ASSET, &modele, &definitions);

    let mut table = [(MATIERES.len() as u32).to_le_bytes(), 0u32.to_le_bytes()].concat();
    for (rang, nom) in MATIERES.iter().enumerate() {
        matiere(nom, rang as u64).write_le(&mut table);
    }
    let mut commands = vec![(opcode::SET_PHYSICS_MATERIALS, table)];
    let handles: Vec<Handle> = (0..MATIERES.len())
        .map(|rang| Handle::new(rang as u32 + 1, 1))
        .collect();
    for (rang, handle) in handles.iter().enumerate() {
        let spawn = WorldTransform {
            position: [rang as f64 * 16.0, 100.0, 0.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        commands.push((
            opcode::CREATE_ASSEMBLY,
            common::creation(*handle, 0, spawn, definitions[rang].0, 0, None),
        ));
    }
    commands.push(choc::joueurs(MATIERES.len()));
    choc::tick(ctx, &commands);
    choc::tick(ctx, &[]);

    let impacts: Vec<ExternalImpact> = handles
        .iter()
        .enumerate()
        .map(|(rang, handle)| ExternalImpact {
            assembly: *handle,
            point: [rang as f64 * 16.0 + POINT[0], POINT[1], POINT[2]],
            normal: [0.0, 1.0, 0.0],
            energy: ENERGIE,
            contact_area: 0.0,
            effective_mass: 0.0,
            source_id: u16::MAX,
            origin: ImpactOrigin::Api as u8,
            flags: impact_flags::BLUNT,
            author: 0,
        })
        .collect();
    frapper(ctx, &impacts);
    for _ in 0..3 {
        choc::tick(ctx, &[]);
    }
    handles
        .iter()
        .map(|handle| mesurer(&modele, &choc::champs(ctx, *handle)))
        .collect()
}

// --- Le retour, chez un côté qui regarde ---------------------------------------------------------------------------------

/// Sur un bloc de 1 m, le choc de C-41 (13.3bis) pour cette matière : le plus grand déplacement élastique juste après le
/// coup, le creux permanent, et ce qui reste d'élastique une fois le retour fini.
#[derive(Debug, Clone, Copy)]
struct Retour {
    elastique: f32,
    garde: f32,
    reste_elastique: f32,
    /// Les nœuds que le coup met en mouvement : la largeur de ce qui s'enfonce.
    noeuds: usize,
}

impl Retour {
    /// La part de l'enfoncement qui est revenue.
    fn part_revenue(self) -> f32 {
        self.elastique / (self.elastique + self.garde)
    }
}

fn retour(nom: &str) -> Retour {
    retour_sur(nom, 0.5, ENERGIE_DU_RETOUR)
}

/// [`retour`] sur un bloc de demi-côté `half`, pour l'énergie déformante `energy`.
fn retour_sur(nom: &str, half: f32, energy: f32) -> Retour {
    let law = matiere(nom, 1);
    let material = DeformMaterial::from(&law);
    // Quinze nœuds par axe : il y en a un au milieu de la face frappée.
    let res = [15u8; 3];
    let desc = DeformRegionDesc {
        name_hash: 1,
        root_node: 0,
        part: 0,
        res,
        flags: 0,
        obb_center: [0.0; 3],
        obb_half: [half; 3],
        obb_rot: [0.0, 0.0, 0.0, 1.0],
        thickness: 0.002,
        max_disp: 0.2,
        anchor_mask_offset: 0,
        node_count: 15 * 15 * 15,
        hull_binding_offset: 0,
        hull_binding_count: 0,
        material: 0,
        _pad: 0,
    };
    let region = RegionDef::new(&desc, &material, &[0; (15 * 15 * 15_usize).div_ceil(8)])
        .expect("région saine");
    let definition = Arc::new(DeformDefinition::new(vec![region]).expect("definition"));
    let mut store = DeformStore::new(DeformSettings {
        enabled: true,
        max_bytes: 64 << 20,
        max_assembly_bytes: 256 << 10,
        max_deformed: 256,
        max_residuals: 4096,
        elastic_release_s: 5.0,
        tear: true,
        tear_max_share: 0.08,
        shown: true,
        record: false,
    });
    let handle = Handle::new(1, 1);
    store.declare(handle, definition, Clock::Simulation);
    // 13.3bis : l'aire de l'empreinte que C-41 rapporte pour cette matière, bornée à `d = R/2`.
    let radius = law.indenter_radius_ref;
    let depth = (energy / law.hardness_pressure / (std::f32::consts::PI * radius)).sqrt();
    let area = if depth > radius / 2.0 {
        std::f32::consts::PI * radius * radius
    } else {
        2.0 * std::f32::consts::PI * radius * depth
    };
    let code = |v: f32| v.to_bits() >> 8;
    let impact = QuantizedImpact::from_codes(ImpactCodes {
        seq: 1,
        region: 0,
        flags: 0,
        author: 0,
        point: [0, 0, (half * 1024.0) as i32],
        normal: [0, 0],
        shear: 0,
        tangent: [0, 0],
        deform_energy: code(energy),
        stress: code(energy / (area * desc.thickness)),
        indenter_radius: code(radius),
        contact_area: code(area),
    })
    .expect("impact admis");
    assert!(store.queue(handle, impact));
    store.step(Clock::Simulation, 0.05, None, &Serial);
    let peak = |store: &DeformStore| {
        store
            .elastic(handle, 0)
            .iter()
            .map(|e| choc::longueur(*e))
            .fold(0.0, f32::max)
    };
    let kept = |store: &DeformStore| store.info(handle, 0).map_or(0.0, |i| i.max_plastic);
    let elastique = peak(&store);
    let noeuds = store
        .elastic(handle, 0)
        .iter()
        .filter(|e| choc::longueur(**e) > 0.0)
        .count();
    for _ in 0..220 {
        store.step(Clock::Simulation, 0.05, None, &Serial);
        store.write_pages(usize::MAX, &mut Vec::new());
    }
    Retour {
        elastique,
        garde: kept(&store),
        reste_elastique: peak(&store),
        noeuds,
    }
}

/// La répartition de C-35 pour cette matière, avec ses drapeaux puis sans eux : le même choc, la même contrainte.
fn structure_avec_et_sans_drapeaux(nom: &str) -> (f32, f32, f32) {
    let law = DamageMaterial::from_table(&matiere(nom, 1));
    let share = Share {
        energy: ENERGIE,
        reached: 0.0,
        shear: 0.0,
        area: 0.008,
        thickness: 0.002,
        zone_multiplier: 1.0,
        deform_multiplier: 1.0,
        flags: impact_flags::BLUNT,
        origin: ImpactOrigin::Api as u8,
    };
    let settings = DamageSettings::default();
    let with = distribute(&share, &law, &settings);
    let without = distribute(&share, &DamageMaterial { flags: 0, ..law }, &settings);
    (with.deform, with.structure, without.structure)
}

// --- Les comportements du tableau ----------------------------------------------------------------------------------------

/// Le creux que le serveur garde pour cette matière. La session native est globale : le choc ne se joue qu'une fois.
fn creux(nom: &str) -> Creux {
    static MESURES: OnceLock<Vec<Creux>> = OnceLock::new();
    let mesures = MESURES.get_or_init(chocs);
    let creux = mesures[MATIERES.iter().position(|m| *m == nom).expect("matière")];
    println!("T-842 {nom} : champ du serveur {creux:?}");
    creux
}

#[test]
fn t842_les_comportements_du_tableau_de_11_3() {
    // Acier : se cabosse et garde.
    let acier = retour("steel");
    println!("T-842 steel : {acier:?}");
    assert!(creux("steel").noeuds > 0, "l'acier se cabosse");
    assert!(acier.garde > 0.0, "et le garde après le retour : {acier:?}");

    // Plastique : absorbe et revient, marque peu (moins que l'acier à énergie égale).
    let plastique = retour("plastic");
    println!(
        "T-842 plastic : {plastique:?}, revenu {}",
        plastique.part_revenue()
    );
    println!(
        "T-842 plastic : champ {:?} ; acier : champ {:?}",
        creux("plastic"),
        creux("steel")
    );
    assert_eq!(plastique.reste_elastique, 0.0, "le retour finit");
    assert!(
        plastique.part_revenue() > 0.5,
        "l'essentiel revient : {plastique:?}"
    );
    assert!(
        creux("plastic").profondeur <= creux("steel").profondeur,
        "il ne marque pas plus que l'acier : {:?} contre {:?}",
        creux("plastic"),
        creux("steel")
    );
    // Sur le buggy, les deux tiennent en un pas de quantification : la différence se juge sur le bloc, à la même énergie reçue.
    for energie in [ENERGIE, 1.0e6] {
        let [plastique, acier] = ["plastic", "steel"].map(|nom| {
            let law = matiere(nom, 1);
            retour_sur(nom, 0.5, energie * law.energy_absorption * law.plasticity)
        });
        println!("T-842 à {energie} J reçus : plastique {plastique:?}, acier {acier:?}");
        assert!(
            plastique.garde < 0.6 * acier.garde,
            "il marque moins que l'acier, à {energie} J : {plastique:?} contre {acier:?}"
        );
    }

    // Caoutchouc : rebondit et ne garde rien.
    let caoutchouc = retour("rubber");
    println!("T-842 rubber : {caoutchouc:?}");
    assert_eq!(creux("rubber").noeuds, 0, "rien au champ du serveur");
    assert!(caoutchouc.elastique > 0.0, "il s'enfonce : {caoutchouc:?}");
    assert_eq!(caoutchouc.garde, 0.0, "il ne garde rien");
    assert_eq!(caoutchouc.reste_elastique, 0.0, "et revient tout entier");

    // Verre, bois, pierre : ne se déforment pas. La rupture nette est à M7 ; M6 n'en juge que le transfert.
    for nom in ["glass", "wood", "stone"] {
        assert_eq!(
            creux(nom).noeuds,
            0,
            "{nom} ne se déforme pas : {:?}",
            creux(nom)
        );
    }
    // Verre et bois sont fragiles : leur part de déformation passe à la structure.
    for nom in ["glass", "wood"] {
        let (deform, structure, sans) = structure_avec_et_sans_drapeaux(nom);
        println!("T-842 {nom} : structure {structure} J, {sans} J sans drapeaux");
        assert_eq!(deform, 0.0, "{nom}");
        if nom == "wood" {
            assert!(structure > sans, "{nom} : {structure} contre {sans}");
        }
    }
    // Le verre a une plasticité nulle : il n'a pas de part à transférer, sa structure ne reçoit que la sienne.
    let (_, verre, _) = structure_avec_et_sans_drapeaux("glass");
    assert!(verre > 0.0, "le choc atteint la structure du verre");
    // La pierre, rigide et non déformable, ne transfère rien : sa structure reçoit ce qu'elle recevrait sans drapeaux.
    let (_, structure, sans) = structure_avec_et_sans_drapeaux("stone");
    assert_eq!(structure, sans, "la pierre ne transfère pas");

    // Chair : s'enfonce et revient.
    let chair = retour_sur("flesh", 0.5, ENERGIE_SUR_LA_CHAIR);
    println!("T-842 flesh : {chair:?}, revenu {}", chair.part_revenue());
    assert!(chair.elastique > 0.0, "elle s'enfonce : {chair:?}");
    assert_eq!(chair.reste_elastique, 0.0, "le retour finit");
    assert!(
        chair.part_revenue() > 0.5,
        "l'essentiel revient : {chair:?}"
    );
}

/// Isolé : c'est la seule ligne du tableau qui porte sur la largeur.
#[test]
fn t842_l_aluminium_s_enfonce_plus_largement_que_l_acier() {
    // Aluminium : « idem acier, stiffness plus faible » : il se cabosse, garde, et s'enfonce plus largement.
    let aluminium = retour("aluminium");
    println!("T-842 aluminium : {aluminium:?}");
    assert!(creux("aluminium").noeuds > 0, "l'aluminium se cabosse");
    assert!(aluminium.garde > 0.0, "et le garde : {aluminium:?}");
    let (alu, ac) = (creux("aluminium"), creux("steel"));
    // La largeur se juge aussi sur un bloc à maille fine (3,6 cm, plus petite que l'empreinte), pour que la grille du buggy
    // ne puisse pas cacher une différence : mêmes énergies qu'au choc de route.
    let absorbee = ENERGIE * matiere("steel", 1).energy_absorption;
    let (fin_alu, fin_acier) = (
        retour_sur("aluminium", 0.25, absorbee),
        retour_sur("steel", 0.25, absorbee),
    );
    println!("T-842 largeur, maille fine : aluminium {fin_alu:?}, acier {fin_acier:?}");
    assert!(
        fin_alu.noeuds > fin_acier.noeuds || alu.noeuds > ac.noeuds,
        "11.3 : l'aluminium, moins raide, s'enfonce plus largement que l'acier à énergie égale : au champ du buggy, \
         aluminium {alu:?}, acier {ac:?} ; à maille fine, {} nœuds contre {}",
        fin_alu.noeuds,
        fin_acier.noeuds
    );
}
