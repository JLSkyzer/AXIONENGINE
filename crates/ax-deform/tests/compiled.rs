//! T-1546 — les régions qu'un asset compilé porte, telles que le champ les prend (ADR-245 D6).

mod support;

use ax_asset::a3d::{DecodedGeometry, DeformSection};
use ax_deform::{CompiledError, CompiledRegions, RegionError};
use ax_model::dm::geometry::{MeshDesc, Transform, Vertex};
use ax_model::dm::integrity::{region_flags, DeformRegionDesc, StructuralPartDesc};
use ax_model::dm::scene::{NodeDesc, NONE_U16, NONE_U32};
use support::*;

/// Un quart de tour autour de z.
const QUARTER: [f32; 4] = [
    0.0,
    0.0,
    core::f32::consts::FRAC_1_SQRT_2,
    core::f32::consts::FRAC_1_SQRT_2,
];

fn node(parent: u32, translation: [f32; 3], rotation: [f32; 4], scale: [f32; 3]) -> NodeDesc {
    NodeDesc {
        name_hash: 0,
        parent,
        local: Transform {
            translation,
            rotation,
            scale,
        },
        flags: 0,
        mesh: NONE_U32,
        collider: NONE_U32,
        bone: NONE_U32,
        part: NONE_U16,
        region: NONE_U16,
        lod_mask: u8::MAX,
        state: 0,
        mesh_count: 0,
    }
}

fn part(root_node: u32) -> StructuralPartDesc {
    StructuralPartDesc {
        name_hash: 0,
        root_node,
        parent_part: NONE_U16,
        region_first: 0,
        region_count: 1,
        _pad: 0,
        _pad2: 0,
    }
}

fn section(regions: Vec<DeformRegionDesc>) -> DeformSection {
    let mut masks = Vec::new();
    let regions: Vec<_> = regions
        .into_iter()
        .map(|mut desc| {
            desc.anchor_mask_offset = masks.len() as u32;
            masks.extend(welded(desc.res));
            desc
        })
        .collect();
    DeformSection {
        names: regions
            .iter()
            .map(|r| format!("r{}", r.name_hash))
            .collect(),
        regions,
        anchor_masks: masks,
        bindings: Vec::new(),
        seams: Vec::new(),
        refined: Vec::new(),
    }
}

/// Un mesh de trois sommets : deux de la région 0, un de nulle part.
fn geometry() -> DecodedGeometry {
    let vertex = |position: [f32; 3], region: u8| {
        let mut vertex = Vertex::read_le(&[0; Vertex::BYTES]);
        vertex.position = position;
        vertex.region = region;
        vertex
    };
    let mut mesh = MeshDesc::read_le(&[0; MeshDesc::BYTES]);
    mesh.vertex_count = 3;
    DecodedGeometry {
        vertices: vec![
            vertex([1.0, 0.0, 0.0], 0),
            vertex([0.0, 2.0, 0.0], u8::MAX),
            vertex([0.0, 1.0, 0.0], 0),
        ],
        indices: Vec::new(),
        meshes: vec![mesh],
    }
}

fn near(a: [f32; 3], b: [f32; 3]) {
    assert!(
        a.iter().zip(b).all(|(a, b)| (a - b).abs() < 1.0e-5),
        "{a:?} {b:?}"
    );
}

/// L'échelle uniforme de la part passe dans la région, qui reste en mètres ; le repère qui reste est rigide.
#[test]
fn t1546_une_part_a_l_echelle_donne_une_region_en_metres() {
    let mut nodes = [
        node(NONE_U32, [10.0, 0.0, 0.0], QUARTER, [2.0; 3]),
        node(0, [1.0, 0.0, 0.0], [0.0, 0.0, 0.0, 1.0], [1.0; 3]),
    ];
    (nodes[1].mesh, nodes[1].mesh_count) = (0, 1);
    let table = section(vec![desc([5, 4, 3], [0.5, 0.0, 0.0], [1.0, 0.5, 0.25])]);
    let regions =
        CompiledRegions::new(table, &[part(0)], &nodes, Some(&geometry())).expect("régions");
    let place = &regions.placements()[0];
    assert!(place.rigid && place.root == 0);
    let desc = &regions.descs()[0];
    near(desc.obb_center, [1.0, 0.0, 0.0]);
    near(desc.obb_half, [2.0, 1.0, 0.5]);
    assert!((desc.thickness - 0.004).abs() < 1.0e-7 && (desc.max_disp - 0.4).abs() < 1.0e-6);
    // Un point de la région, à l'asset et retour : un quart de tour, puis la translation, sans échelle.
    let at = place.to_asset.apply([1.0, 0.0, 0.0]).map(|c| c as f32);
    near(at, [10.0, 1.0, 0.0]);
    near(
        place.to_region.apply(at.map(f64::from)).map(|c| c as f32),
        [1.0, 0.0, 0.0],
    );
    // Les sommets, au repos : (1,0,0) du mesh est à (2,0,0) de la racine, donc 4 m.
    let samples = &regions.samples()[0];
    assert_eq!(samples.iter().map(|s| s.vertex).collect::<Vec<_>>(), [0, 2]);
    near(samples[0].position, [4.0, 0.0, 0.0]);
    near(samples[1].position, [2.0, 2.0, 0.0]);
    let cells = regions.cells(0).expect("maille");
    assert_eq!((cells.center, cells.half), (desc.obb_center, desc.obb_half));
    assert_eq!(
        (cells.resolution, cells.thickness, cells.max_disp),
        ([5, 4, 3], desc.thickness, desc.max_disp)
    );
    assert_eq!(regions.cells(1), None);
    assert!(regions.resident_bytes() > 2 * 16);

    // Sans géométrie, les mêmes régions, sans sommet.
    let table = section(vec![support::desc(
        [5, 4, 3],
        [0.5, 0.0, 0.0],
        [1.0, 0.5, 0.25],
    )]);
    let bare = CompiledRegions::new(table, &[part(0)], &nodes, None).expect("régions");
    assert_eq!(bare.descs(), regions.descs());
    assert!(bare.samples()[0].is_empty());

    // La definition : la part et les ancrages demandés, et un matériau absent nommé.
    let built = regions
        .build(|_| 7, |_| Some(STEEL), |_| Some(0))
        .expect("definition");
    assert_eq!(built.regions()[0].part(), 7);
    assert!(built.regions()[0].anchored(0) && !built.regions()[0].anchored(1));
    assert_eq!(built.regions()[0].samples().len(), 2);
    assert_eq!(
        regions.build(|_| 0, |_| None, |_| None).err(),
        Some((0, None))
    );
}

/// Une échelle inégale, un miroir ou un cisaillement laisse la région telle quelle, sans maille : aucun choc ne la vise.
#[test]
fn t1546_une_part_etiree_n_a_pas_de_maille() {
    for scale in [[1.0, 2.0, 1.0], [-1.0, 1.0, 1.0], [2.0, 2.0, 2.01]] {
        let nodes = [node(NONE_U32, [0.0; 3], QUARTER, scale)];
        let table = section(vec![desc([5, 4, 3], [0.5, 0.0, 0.0], [1.0, 0.5, 0.25])]);
        let regions = CompiledRegions::new(table, &[part(0)], &nodes, None).expect("régions");
        assert!(!regions.placements()[0].rigid, "{scale:?}");
        assert_eq!(regions.descs()[0].obb_half, [1.0, 0.5, 0.25]);
        assert_eq!(regions.cells(0), None);
    }
    // Un parent étiré et un enfant tourné : trois axes de même longueur, mais plus droits.
    let nodes = [
        node(NONE_U32, [0.0; 3], [0.0, 0.0, 0.0, 1.0], [1.0, 3.0, 1.0]),
        node(
            0,
            [0.0; 3],
            [0.0, 0.0, 0.382_683_4, 0.923_879_5],
            [1.0, 1.0, 5.0f32.sqrt()],
        ),
    ];
    let table = section(vec![desc([5, 4, 3], [0.0; 3], [1.0; 3])]);
    let regions = CompiledRegions::new(table, &[part(1)], &nodes, None).expect("régions");
    assert!(!regions.placements()[0].rigid);
}

/// Les tuiles d'une pièce font une seule maille ; celles d'une autre part n'en sont pas.
#[test]
fn t1546_les_tuiles_d_une_piece_font_une_maille() {
    let tile = |name: u64, x: f32, part: u16| {
        let mut desc = desc([9, 5, 3], [x, 0.0, 0.0], [1.0, 0.5, 0.25]);
        (desc.name_hash, desc.part, desc.flags) = (name, part, region_flags::TILED);
        desc
    };
    let nodes = [node(NONE_U32, [0.0; 3], [0.0, 0.0, 0.0, 1.0], [1.0; 3])];
    let table = section(vec![tile(1, 0.0, 0), tile(2, 2.0, 0), tile(3, 4.0, 1)]);
    let regions = CompiledRegions::new(table, &[part(0), part(0)], &nodes, None).expect("régions");
    let whole = regions.cells(1).expect("maille");
    assert_eq!(whole, regions.cells(0).expect("maille"));
    assert_eq!(
        (whole.center, whole.half),
        ([1.0, 0.0, 0.0], [2.0, 0.5, 0.25])
    );
    assert_eq!(whole.resolution, [17, 5, 3]);
    assert_eq!(regions.cells(2).expect("maille").resolution, [9, 5, 3]);
}

/// Une table qui se contredit se refuse, en nommant la région.
#[test]
fn t1546_une_table_incoherente_se_refuse() {
    let nodes = [node(NONE_U32, [0.0; 3], [0.0, 0.0, 0.0, 1.0], [1.0; 3])];
    let sound = || section(vec![desc([5, 4, 3], [0.0; 3], [1.0; 3]); 2]);
    let refused = |table: DeformSection, parts: &[StructuralPartDesc]| {
        CompiledRegions::new(table, parts, &nodes, None).err()
    };
    assert_eq!(refused(sound(), &[part(0)]), None);
    let mut table = sound();
    table.regions[1].part = 1;
    assert_eq!(refused(table, &[part(0)]), Some(CompiledError::Part(1)));
    assert_eq!(refused(sound(), &[part(3)]), Some(CompiledError::Part(0)));
    let mut table = sound();
    table.anchor_masks.pop();
    assert_eq!(refused(table, &[part(0)]), Some(CompiledError::Anchors(1)));
    // Une boîte plate passe la table, pas la grille ; et n'a pas de maille.
    let mut table = sound();
    table.regions[1].obb_half[2] = 0.0;
    let regions = CompiledRegions::new(table, &[part(0)], &nodes, None).expect("table lue");
    assert_eq!(regions.cells(1), None);
    let (rank, error) = regions
        .build(|_| 0, |_| Some(STEEL), |_| None)
        .expect_err("refusée");
    assert_eq!(rank, 1);
    assert!(matches!(error, Some(RegionError::Lattice)), "{error:?}");
}
