//! La collision déformée de bout en bout (C-45, ADR-238) : un champ, un monde, et la forme qui suit. T-855 à T-858,
//! T-1410 à T-1415, T-1638.

use ax_deform::surface::Anchorage;
use ax_deform::{
    Clock, DeformDefinition, DeformMaterial, DeformSettings, DeformStore, RegionDef, Serial,
};
use ax_det::{DentMaterial, ImpactCodes, QuantizedImpact, Step3};
use ax_jobs::{CpuShare, JobBudgets, JobSystem, Side, WorkerPolicy};
use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::commands::RefitColliders;
use ax_model::dm::damage::part_stage;
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::DeformRegionDesc;
use ax_physics::{
    sweep_box, AssemblyBody, BodyCollider, BodyDesc, BodyKind, BodyPose, CollisionGroups,
    CompoundPart, ContactMaterial, DegradationLevel, PreparedBody, Shape, SimDriver,
};
use ax_refit::{
    RefitLimits, RefitReport, RefitStore, RestAssembly, RestCollider, RestPart, StageShape,
};
use std::sync::Arc;

const TICK: f32 = 0.05;
/// Le capot : 1,6 × 0,1 × 1,4.
const HALF: [f32; 3] = [0.8, 0.05, 0.7];
const CAR: Handle = Handle::new(1, 1);

/// Une tôle : la dureté apparente d'une carrosserie, pas celle de l'acier plein (guide « Les chocs »).
const SHEET: DeformMaterial = DeformMaterial {
    dent: DentMaterial {
        hardness_pressure: 3.0e6,
        deformation_resistance: 1.0,
        spread_factor: 1.0,
        thickness_spread: 1.0,
        yield_strength: 2.5e8,
        plasticity: 0.8,
    },
    damping: 0.1,
    elasticity: 1.0,
    fracture_strength: 4.0e8,
};

fn region(part: u16, res: [u8; 3], center: [f32; 3], half: [f32; 3]) -> RegionDef {
    let nodes: u32 = res.iter().map(|r| u32::from(*r)).product();
    let desc = DeformRegionDesc {
        name_hash: 1,
        root_node: 0,
        part,
        res,
        flags: 0,
        obb_center: center,
        obb_half: half,
        obb_rot: [0.0, 0.0, 0.0, 1.0],
        thickness: 0.002,
        max_disp: 0.3,
        anchor_mask_offset: 0,
        node_count: nodes,
        hull_binding_offset: 0,
        hull_binding_count: 0,
        material: 0,
        _pad: 0,
    };
    RegionDef::new(&desc, &SHEET, &vec![0; (nodes as usize).div_ceil(8)]).expect("région saine")
}

fn hood() -> Arc<DeformDefinition> {
    Arc::new(DeformDefinition::new(vec![region(0, [13, 2, 11], [0.0; 3], HALF)]).expect("capot"))
}

/// Un choc vertical, sur le dessus `y`, en `(x, z)` de la part.
fn hit(seq: u32, region: u16, [x, y, z]: [f32; 3], energy: f32) -> QuantizedImpact {
    let compact = |v: f32| v.to_bits() >> 8;
    QuantizedImpact::from_codes(ImpactCodes {
        seq,
        region,
        flags: 0,
        author: 0,
        point: [x, y, z].map(|c| (c * 1024.0) as i32),
        normal: [0, 32_767],
        shear: 0,
        tangent: [0, 0],
        deform_energy: compact(energy),
        stress: compact(4.0e9),
        indenter_radius: compact(0.15),
        contact_area: compact(0.4),
    })
    .expect("impact admis")
}

fn cuboid(half: [f32; 3]) -> Shape {
    Shape::Cuboid { half_extents: half }
}

fn placed(shape: Shape, translation: Vec3, rotation: Quat) -> BodyCollider {
    BodyCollider {
        shape,
        density: 200.0,
        material: ContactMaterial::default(),
        translation,
        rotation,
    }
}

const AT_BODY: RestPart = RestPart {
    index: 0,
    translation: Vec3::ZERO,
    rotation: Quat::IDENTITY,
    regions: None,
};

fn followed(collider: BodyCollider, part: RestPart) -> RestCollider {
    RestCollider {
        collider,
        part: Some(part),
        refittable: true,
        kept_children: Vec::new(),
        stages: Vec::new(),
    }
}

fn settings(enabled: bool) -> DeformSettings {
    DeformSettings {
        enabled,
        max_bytes: 64 << 20,
        max_assembly_bytes: 1 << 20,
        max_deformed: 256,
        max_residuals: 0,
        elastic_release_s: 5.0,
        shown: false,
        record: false,
        tear: false,
        tear_max_share: 1.0,
    }
}

struct Scene {
    fields: DeformStore,
    physics: SimDriver,
    refit: RefitStore,
    seq: u32,
    /// La hauteur du dessus frappé.
    skin: f32,
}

impl Scene {
    fn new(limits: RefitLimits) -> Self {
        Self {
            fields: DeformStore::new(settings(true)),
            physics: SimDriver::new(),
            refit: RefitStore::new(limits),
            seq: 0,
            skin: HALF[1],
        }
    }

    fn spawn(
        &mut self,
        handle: Handle,
        kind: BodyKind,
        at: [f64; 3],
        rest: Vec<RestCollider>,
        definition: &Arc<DeformDefinition>,
    ) {
        let body = AssemblyBody {
            node: 0,
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
            kind,
            colliders: rest.iter().map(|r| r.collider.clone()).collect(),
            desc: BodyDesc::undeclared(match kind {
                BodyKind::Static => 0,
                BodyKind::Kinematic => 1,
                BodyKind::Dynamic => 2,
            }),
        };
        let spawn = WorldTransform {
            position: at,
            rotation: [0.0, 0.0, 0.0, 1.0],
        };
        self.physics
            .create_assembly_bodies(
                0,
                handle,
                spawn,
                &[body],
                &[],
                CollisionGroups::from_masks(u32::MAX, u32::MAX),
                0.0,
                false,
            )
            .expect("assembly créée");
        let rest = RestAssembly::new(vec![rest]).expect("un collider suit");
        self.refit.attach(handle, Arc::new(rest));
        self.fields
            .declare(handle, Arc::clone(definition), Clock::Simulation);
    }

    /// Un capot seul, à l'origine.
    fn hood(limits: RefitLimits, kind: BodyKind) -> Self {
        let mut scene = Self::new(limits);
        let rest = placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY);
        scene.spawn(CAR, kind, [0.0; 3], vec![followed(rest, AT_BODY)], &hood());
        scene
    }

    fn strike(&mut self, handle: Handle, region: u16, x: f32, z: f32, energy: f32) {
        self.seq += 1;
        assert!(self
            .fields
            .queue(handle, hit(self.seq, region, [x, self.skin, z], energy)));
        self.fields.step(Clock::Simulation, TICK, None, &Serial);
    }

    fn step(&mut self) -> RefitReport {
        self.refit.step(&mut self.fields, &mut self.physics, None)
    }

    /// Un pas dont les découpes se partagent entre les workers d'un pool.
    fn step_on(&mut self, jobs: &JobSystem) -> RefitReport {
        self.refit
            .step(&mut self.fields, &mut self.physics, Some(jobs))
    }

    fn plastic(&self, handle: Handle, region: u16) -> Vec<Step3> {
        self.fields.plastic(handle, region).expect("région")
    }

    /// Où un rayon vertical touche l'assembly, à l'aplomb de `(x, z)`.
    fn top(&self, handle: Handle, x: f64, z: f64) -> f64 {
        self.physics
            .assembly_raycast(handle, DVec3::new(x, 3.0, z), Vec3::NEG_Y, 6.0)
            .expect("touchée")
            .1
            .y
    }

    /// Le dessus que le champ donne au capot, à l'aplomb de `(x, z)` : l'image.
    fn wanted(&self, x: f32, z: f32) -> f32 {
        let definition = self.fields.definition(CAR).expect("régions");
        let region = &definition.regions()[0];
        let plastic = self.plastic(CAR, 0);
        let mut from = [x, HALF[1], z];
        // Le point du dessus qui arrive à cet aplomb : le champ pousse aussi de côté.
        for _ in 0..8 {
            let moved = Anchorage::find(region.lattice(), from).plastic(region, &plastic);
            from = [x - moved[0], HALF[1], z - moved[2]];
        }
        HALF[1] + Anchorage::find(region.lattice(), from).plastic(region, &plastic)[1]
    }
}

fn limits(per_tick: usize) -> RefitLimits {
    RefitLimits {
        per_tick,
        ..RefitLimits::default()
    }
}

/// La boîte d'un joueur qui descend sur l'assembly à l'origine : la hauteur de ses pieds au contact.
fn feet(shapes: &[PreparedBody], x: f64, z: f64) -> f64 {
    let pose = [BodyPose {
        position: DVec3::ZERO,
        rotation: Quat::IDENTITY,
    }];
    let (low, high) = (
        DVec3::new(x - 0.3, 1.0, z - 0.3),
        DVec3::new(x + 0.3, 2.8, z + 0.3),
    );
    let hit = sweep_box(shapes, &pose, low, high, Vec3::new(0.0, -2.0, 0.0)).expect("un sol");
    1.0 - 2.0 * f64::from(hit.fraction)
}

/// T-856 — la collision suit la tôle : l'écart au champ reste sous le seuil, là où l'enveloppe d'avant la recouvrait.
#[test]
fn t856_la_collision_suit_la_tole_au_seuil() {
    let mut scene = Scene::hood(RefitLimits::default(), BodyKind::Dynamic);
    scene.strike(CAR, 0, 0.1, -0.05, 60_000.0);
    scene.strike(CAR, 0, -0.35, 0.3, 30_000.0);
    let deepest = scene.wanted(0.1, -0.05);
    assert!(deepest < HALF[1] - 0.12, "le choc creuse : {deepest}");
    assert!((scene.top(CAR, 0.1, -0.05) - 0.05).abs() < 1.0e-5, "avant");
    let report = scene.step();
    assert_eq!((report.applied, report.failed, report.pending), (1, 0, 0));

    let mut worst = (0.0f64, 0.0, 0.0);
    for i in 0..61 {
        for j in 0..53 {
            let (x, z) = (-0.72 + 0.024 * f64::from(i), -0.624 + 0.024 * f64::from(j));
            let gap = (scene.top(CAR, x, z) - f64::from(scene.wanted(x as f32, z as f32))).abs();
            if gap > worst.0 {
                worst = (gap, x, z);
            }
        }
    }
    println!(
        "T-856 : pire écart {:.4} m en ({:.2}, {:.2})",
        worst.0, worst.1, worst.2
    );
    assert!(worst.0 <= 0.04, "{worst:?}");

    // Un joueur est plus large que ce creux : il se pose sur ses bords.
    let own = scene.refit.shapes(CAR).expect("formes de l'instance");
    assert!((feet(own, 0.1, -0.05) - 0.05).abs() < 0.04);
}

/// T-1743 — les découpes partagées entre des workers donnent les formes d'un seul thread, au bit près, dans le même ordre et sous le
/// même budget ; une découpe qui échoue n'entraîne pas les autres.
#[test]
fn t1743_les_formes_ne_dependent_pas_du_nombre_de_threads() {
    const HOODS: u32 = 6;
    let handle = |n: u32| Handle::new(n, 1);
    let play = |jobs: Option<&JobSystem>, per_tick: usize| {
        let mut scene = Scene::new(limits(per_tick));
        let definition = hood();
        for n in 0..HOODS {
            let rest = placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY);
            let at = [f64::from(n) * 5.0, 0.0, 0.0];
            let rest = vec![followed(rest, AT_BODY)];
            scene.spawn(handle(n), BodyKind::Dynamic, at, rest, &definition);
        }
        let mut told = Vec::new();
        for round in 0..3u32 {
            for n in 0..HOODS {
                let x = 0.1 * n as f32 - 0.3 + 0.05 * round as f32;
                scene.strike(handle(n), 0, x, 0.2 - x, 20_000.0 + 4_000.0 * n as f32);
            }
            let report = match jobs {
                Some(jobs) => scene.step_on(jobs),
                None => scene.step(),
            };
            told.push((report.applied, report.failed, report.pending));
            // La forme exacte de chaque instance, et ce que le monde physique en lit.
            told.extend((0..HOODS).map(|n| {
                let own = scene.refit.shapes(handle(n));
                (own.map_or(0, |own| own[0].len() as u32), n, round)
            }));
        }
        let shapes: Vec<String> = (0..HOODS)
            .map(|n| format!("{:?}", scene.refit.shapes(handle(n))))
            .collect();
        (told, shapes)
    };
    for per_tick in [0, 4] {
        let alone = play(None, per_tick);
        assert!(alone.0[0].0 >= 4, "{:?}", alone.0[0]);
        for workers in [1, 3, 7] {
            let policy = WorkerPolicy {
                cores: 8,
                side: Side::Server,
                max_workers: workers,
                cpu_share: CpuShare::Fixed(workers),
                third_party_present: false,
            };
            let jobs = JobSystem::new(&policy, JobBudgets::default()).expect("pool");
            let shared = play(Some(&jobs), per_tick);
            assert!(shared == alone, "{workers} workers, budget {per_tick}");
        }
    }
}

/// T-856 — un joueur de 0,6 bloc descend dans un creux à sa taille, jusqu'à la tôle que l'image montre.
#[test]
fn t856_un_joueur_descend_dans_un_creux_a_sa_taille() {
    let mut scene = Scene::hood(RefitLimits::default(), BodyKind::Static);
    for x in [-0.3, 0.0, 0.3] {
        for z in [-0.3, 0.0, 0.3] {
            scene.strike(CAR, 0, x, z, 20_000.0);
        }
    }
    assert_eq!(scene.step().applied, 1);
    // Ce qui le tient est le point le plus haut sous ses pieds.
    let under = (0..=20).flat_map(|i| (0..=20).map(move |j| (i, j)));
    let floor = under
        .map(|(i, j)| scene.wanted(-0.3 + 0.03 * i as f32, -0.3 + 0.03 * j as f32))
        .fold(f32::NEG_INFINITY, f32::max);
    assert!(floor < -0.03, "{floor}");
    let own = scene.refit.shapes(CAR).expect("formes de l'instance");
    let there = feet(own, 0.0, 0.0);
    println!("T-856 : pieds à {there:.4}, tôle à {floor:.4}");
    assert!(
        (there - f64::from(floor)).abs() <= 0.04,
        "{there} contre {floor}"
    );
}

/// T-856 — un toit d'habitacle, un seul collider épais au milieu d'une région bien plus grande que lui : ses pieds y descendent
/// jusqu'à la tôle que l'image montre, comme sur un capot (relevé au film de la casse, recette de M6).
#[test]
fn t856_un_joueur_descend_dans_un_toit_d_un_seul_collider() {
    const TOP: f32 = 1.48;
    let mut scene = Scene::new(RefitLimits::default());
    let cage = region(0, [9, 5, 9], [0.0, 1.02, 0.15], [0.9, 0.48, 1.0]);
    let cage = Arc::new(DeformDefinition::new(vec![cage]).expect("habitacle"));
    let roof = placed(
        cuboid([0.74, 0.24, 0.65]),
        Vec3::new(0.0, 1.24, 0.25),
        Quat::IDENTITY,
    );
    scene.skin = TOP;
    let kind = BodyKind::Static;
    scene.spawn(CAR, kind, [0.0; 3], vec![followed(roof, AT_BODY)], &cage);
    for x in [-0.4, 0.0, 0.4] {
        for z in [-0.05, 0.3, 0.65] {
            scene.strike(CAR, 0, x, z, 60_000.0);
        }
    }
    assert_eq!(scene.step().applied, 1);
    let plastic = scene.plastic(CAR, 0);
    let region = &cage.regions()[0];
    let sheet = |x: f32, z: f32| {
        TOP + Anchorage::find(region.lattice(), [x, TOP, z]).plastic(region, &plastic)[1]
    };
    let floor = (0..=20)
        .flat_map(|i| (0..=20).map(move |j| (i, j)))
        .map(|(i, j)| sheet(-0.3 + 0.03 * i as f32, 0.03 * j as f32))
        .fold(f32::NEG_INFINITY, f32::max);
    let own = scene.refit.shapes(CAR).expect("formes de l'instance");
    let pose = [BodyPose {
        position: DVec3::ZERO,
        rotation: Quat::IDENTITY,
    }];
    let (low, high) = (DVec3::new(-0.3, 2.0, 0.0), DVec3::new(0.3, 3.8, 0.6));
    let hit = sweep_box(own, &pose, low, high, Vec3::new(0.0, -2.0, 0.0)).expect("un toit");
    let there = 2.0 - 2.0 * hit.fraction;
    println!("T-856 : pieds à {there:.4}, tôle à {floor:.4}, toit intact à {TOP}");
    assert!(floor < TOP - 0.05, "le toit s'enfonce : {floor}");
    assert!((there - floor).abs() <= 0.04, "{there} contre {floor}");
}

/// T-855 — jamais un trimesh, au plus 64 convexes, quel que soit le corps ou l'acharnement ; et un corps fixe ou mené se refait.
#[test]
fn t855_que_des_convexes_sur_tout_corps() {
    for kind in [BodyKind::Dynamic, BodyKind::Static, BodyKind::Kinematic] {
        let mut scene = Scene::hood(RefitLimits::default(), kind);
        for n in 0..40u32 {
            let (x, z) = (
                (n * 7 % 13) as f32 / 8.0 - 0.75,
                (n * 5 % 11) as f32 / 8.0 - 0.65,
            );
            scene.strike(CAR, 0, x, z, 20_000.0);
            scene.step();
        }
        let own = scene.refit.shapes(CAR).expect("formes de l'instance");
        assert!((2..=64).contains(&own[0].len()), "{} pièces", own[0].len());
        assert!(own[0].all_convex(), "{kind:?}");
        assert!(scene.top(CAR, 0.0, 0.0) < 0.0, "{kind:?} : creusé");
    }
}

/// T-857 — au plus N colliders par tick ; d'abord ce qu'un joueur voit, puis ce qui a reçu le plus d'énergie.
#[test]
fn t857_le_budget_et_l_ordre() {
    let mut scene = Scene::new(limits(2));
    let definition = hood();
    let cars: Vec<Handle> = (0..6).map(|n| Handle::new(10 + n, 1)).collect();
    for (n, car) in cars.iter().enumerate() {
        // Les deux dernières près du joueur ; les autres à plus de 64 blocs.
        let x = if n >= 4 {
            10.0 * n as f64
        } else {
            200.0 + 10.0 * n as f64
        };
        let rest = placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY);
        scene.spawn(
            *car,
            BodyKind::Static,
            [x, 0.0, 0.0],
            vec![followed(rest, AT_BODY)],
            &definition,
        );
    }
    scene.physics.set_observers(0, &[DVec3::ZERO]);
    let energies = [30_000.0, 60_000.0, 45_000.0, 90_000.0, 30_000.0, 40_000.0];
    for (car, energy) in cars.iter().zip(energies) {
        scene.strike(*car, 0, 0.0, 0.0, energy);
    }
    let mut order: Vec<usize> = Vec::new();
    for left in [4, 2, 0] {
        let report = scene.step();
        assert_eq!((report.applied, report.pending), (2, left));
        assert_eq!(report.lag > 0.04, left > 0, "{report:?}");
        for (n, car) in cars.iter().enumerate() {
            if scene.refit.shapes(*car).is_some() && !order.contains(&n) {
                order.push(n);
            }
        }
    }
    let mut groups: Vec<[usize; 2]> = order.chunks(2).map(|c| [c[0], c[1]]).collect();
    groups.iter_mut().for_each(|g| g.sort_unstable());
    assert_eq!(groups, [[4, 5], [1, 3], [0, 2]]);
    assert_eq!(scene.step(), RefitReport::default(), "plus rien à faire");
    assert!(!scene.refit.busy());
}

/// T-1413 — un collider que tout devance finit par passer : la patience l'emporte au-delà de 40 ticks.
#[test]
fn t1413_aucun_collider_n_est_affame() {
    for nudged in [false, true] {
        assert_eq!(served_after(nudged), Some(41), "remué : {nudged}");
    }
}

/// Le tick où passe un collider que nul ne voit, derrière un autre toujours vu et toujours en retard ; `nudged`, son champ bouge
/// un peu à chaque tick.
fn served_after(nudged: bool) -> Option<u32> {
    let mut scene = Scene::new(limits(1));
    let definition = hood();
    let (far, near) = (Handle::new(1, 1), Handle::new(2, 1));
    for (car, x) in [(far, 500.0), (near, 0.0)] {
        let rest = placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY);
        scene.spawn(
            car,
            BodyKind::Static,
            [x, 0.0, 0.0],
            vec![followed(rest, AT_BODY)],
            &definition,
        );
    }
    scene.physics.set_observers(0, &[DVec3::ZERO]);
    scene.strike(far, 0, 0.0, 0.0, 40_000.0);
    for tick in 0..60 {
        if nudged {
            scene.strike(far, 0, 0.3, 0.3, 500.0);
        }
        // Le capot vu bouge à chaque tick : un coup ailleurs, une réparation entière.
        let x = if tick % 2 == 0 { -0.4 } else { 0.4 };
        scene.strike(near, 0, x, 0.0, 40_000.0);
        scene.step();
        scene.fields.repair(near, None, 1.0).expect("réparation");
        if scene.refit.shapes(far).is_some() {
            return Some(tick);
        }
    }
    None
}

/// T-1410 — une assembly intacte partage les formes de sa definition ; réparée, elle les reprend au bit près.
#[test]
fn t1410_intacte_ou_reparee_elle_partage_les_formes_de_repos() {
    let mut scene = Scene::hood(RefitLimits::default(), BodyKind::Dynamic);
    assert!(scene.refit.busy(), "à regarder une fois");
    assert_eq!(scene.step(), RefitReport::default());
    assert!(!scene.refit.busy());
    assert!(scene.refit.shapes(CAR).is_none());
    let world = scene.physics.assembly_world_ref(CAR).expect("monde");
    let root = scene.physics.assembly_body(CAR).expect("corps").1;
    let (mass, inertia) = (world.body_mass(root), world.body_inertia(root));
    let before: Vec<f64> = (0..20)
        .map(|n| scene.top(CAR, -0.7 + 0.07 * f64::from(n), 0.0))
        .collect();

    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    assert_eq!(scene.refit.deformed(), 1);
    assert!(scene.refit.shapes(CAR).is_some());

    // À moitié réparée, elle suit ; entière, elle est neuve, même si le dernier pas est plus petit que le seuil.
    scene.fields.repair(CAR, None, 0.5).expect("réparation");
    assert_eq!(scene.step().applied, 1);
    for _ in 0..200 {
        scene.fields.repair(CAR, None, 0.2).expect("réparation");
        scene.step();
    }
    assert!(scene.refit.shapes(CAR).is_none(), "plus de forme à elle");
    assert_eq!(scene.refit.deformed(), 0);
    let after: Vec<f64> = (0..20)
        .map(|n| scene.top(CAR, -0.7 + 0.07 * f64::from(n), 0.0))
        .collect();
    assert_eq!(after, before);
    let world = scene.physics.assembly_world_ref(CAR).expect("monde");
    assert_eq!(
        (world.body_mass(root), world.body_inertia(root)),
        (mass, inertia)
    );
}

/// T-1411 — sous le seuil, rien ne se refait, sauf demande ; une demande sur une tôle droite ne fait rien.
#[test]
fn t1411_le_seuil_et_la_demande() {
    let mut scene = Scene::hood(RefitLimits::default(), BodyKind::Static);
    assert!(scene.refit.request(CAR, RefitColliders::ALL));
    assert_eq!(
        scene.step(),
        RefitReport::default(),
        "droite : rien à refaire"
    );
    assert!(!scene.refit.request(Handle::new(9, 1), 0), "inconnue");

    scene.strike(CAR, 0, 0.0, 0.0, 1_500.0);
    let depth = HALF[1] - scene.wanted(0.0, 0.0);
    assert!((0.004..0.03).contains(&depth), "{depth}");
    assert_eq!(scene.step(), RefitReport::default(), "sous le seuil");
    assert!(scene.refit.request(CAR, 3));
    assert_eq!(scene.step().applied, 0, "une autre part");
    assert!(scene.refit.request(CAR, 0));
    assert_eq!(scene.step().applied, 1);
    assert!(scene.top(CAR, 0.0, 0.0) < 0.05 - f64::from(depth) * 0.5);
    assert!(scene.refit.request(CAR, 0));
    assert_eq!(scene.step().applied, 0, "déjà à jour");

    // Petit choc après petit choc : le refit vient au seuil, ni avant ni bien après.
    let mut scene = Scene::hood(RefitLimits::default(), BodyKind::Static);
    let mut last = 0.0;
    for _ in 0..200 {
        scene.strike(CAR, 0, 0.0, 0.0, 300.0);
        let depth = HALF[1] - scene.wanted(0.0, 0.0);
        if scene.step().applied == 1 {
            assert!((0.036..0.05).contains(&depth), "{depth}");
            return;
        }
        assert!(depth <= 0.0401 && depth > last, "{depth}");
        last = depth;
    }
    panic!("jamais refait : {last}");
}

/// Deux capots d'un même corps, à 4 blocs l'un de l'autre ; le second à la part `part`.
fn two_hoods(limits: RefitLimits, part: u16, refittable: bool, regions: Vec<RegionDef>) -> Scene {
    let away = Vec3::new(4.0, 0.0, 0.0);
    let second = RestPart {
        index: part,
        translation: away,
        ..AT_BODY
    };
    let mut other = followed(placed(cuboid(HALF), away, Quat::IDENTITY), second);
    other.refittable = refittable;
    let first = followed(placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY), AT_BODY);
    let mut scene = Scene::new(limits);
    let definition = Arc::new(DeformDefinition::new(regions).expect("régions"));
    scene.spawn(
        CAR,
        BodyKind::Static,
        [0.0; 3],
        vec![first, other],
        &definition,
    );
    scene
}

/// T-1411 — un collider ne suit que les régions de sa part, et pas s'il porte `NO_REFIT`.
#[test]
fn t1411_chacun_suit_sa_part() {
    let both = || {
        vec![
            region(0, [13, 2, 11], [0.0; 3], HALF),
            region(1, [13, 2, 11], [0.0; 3], HALF),
        ]
    };
    let mut scene = two_hoods(RefitLimits::default(), 1, true, both());
    scene.strike(CAR, 1, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    assert!((scene.top(CAR, 0.0, 0.0) - 0.05).abs() < 1.0e-5);
    assert!(scene.top(CAR, 4.0, 0.0) < 0.0);

    // Un asset qui porte ses régions dit lesquelles : le numéro de part ne compte plus.
    let named = |ranks: &[u16]| RestPart {
        regions: Some(ranks.to_vec()),
        ..AT_BODY
    };
    let mut scene = Scene::new(RefitLimits::default());
    let hood_at = placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY);
    let definition = Arc::new(DeformDefinition::new(both()).expect("régions"));
    scene.spawn(
        CAR,
        BodyKind::Static,
        [0.0; 3],
        vec![followed(hood_at, named(&[1]))],
        &definition,
    );
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 0, "la région d'une autre pièce");
    scene.strike(CAR, 1, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);

    let mut scene = two_hoods(RefitLimits::default(), 0, false, both());
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    assert!(scene.top(CAR, 0.0, 0.0) < 0.0);
    assert!((scene.top(CAR, 4.0, 0.0) - 0.05).abs() < 1.0e-5, "figé");
}

/// T-857 — l'énergie qui compte est celle reçue depuis le dernier refit : une épave ne passe pas devant un choc neuf.
#[test]
fn t857_l_energie_compte_depuis_le_dernier_refit() {
    let mut scene = Scene::new(limits(1));
    let (old, new) = (Handle::new(1, 1), Handle::new(2, 1));
    for (car, x) in [(old, 0.0), (new, 10.0)] {
        let rest = followed(placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY), AT_BODY);
        scene.spawn(car, BodyKind::Static, [x, 0.0, 0.0], vec![rest], &hood());
    }
    scene.strike(old, 0, -0.4, 0.0, 90_000.0);
    assert_eq!(scene.step().applied, 1);
    scene.strike(old, 0, 0.4, 0.0, 30_000.0);
    scene.strike(new, 0, 0.0, 0.0, 45_000.0);
    let report = scene.step();
    assert_eq!((report.applied, report.pending), (1, 1));
    assert!(scene.refit.shapes(new).is_some());
}

/// T-1412 — la part a son repère, le collider le sien, un composé garde ses filles `NO_REFIT`, une forme courbe
/// se taille comme une autre.
#[test]
fn t1412_les_reperes_et_les_formes() {
    // Une part tournée d'un quart de tour autour de Y et décalée ; le collider est tourné autrement.
    let part = RestPart {
        index: 0,
        translation: Vec3::new(3.0, 1.0, -2.0),
        rotation: Quat::from_rotation_y(std::f32::consts::FRAC_PI_2),
        regions: None,
    };
    let turn = Quat::from_rotation_x(std::f32::consts::PI) * part.rotation;
    // Dans la part, le capot est à l'origine : dans le corps, à celle de la part.
    let turned = placed(cuboid(HALF), part.translation, turn);
    let mut scene = Scene::new(RefitLimits::default());
    scene.spawn(
        CAR,
        BodyKind::Static,
        [0.0; 3],
        vec![followed(turned, part)],
        &hood(),
    );
    scene.strike(CAR, 0, 0.3, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    // Le point (0,3 ; 0) de la part, tourné : (0, -0,3) autour de l'origine de la part.
    let hollow = f64::from(scene.wanted(0.3, 0.0)) + 1.0;
    let there = scene.top(CAR, 3.0, -2.3);
    assert!((there - hollow).abs() < 0.04, "{there} contre {hollow}");
    assert!(
        (scene.top(CAR, 3.0, -1.4) - 1.05).abs() < 0.02,
        "l'autre bord"
    );

    // Un composé : une dalle qui suit, une bille qui reste.
    let compound = Shape::Compound {
        parts: vec![
            CompoundPart {
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
                shape: cuboid(HALF),
            },
            CompoundPart {
                translation: Vec3::new(0.0, 0.0, 0.0),
                rotation: Quat::IDENTITY,
                shape: Shape::Ball { radius: 0.05 },
            },
        ],
    };
    let mut rest = followed(placed(compound, Vec3::ZERO, Quat::IDENTITY), AT_BODY);
    rest.kept_children = vec![1];
    let mut scene = Scene::new(RefitLimits::default());
    scene.spawn(CAR, BodyKind::Static, [0.0; 3], vec![rest], &hood());
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    assert!(
        (scene.top(CAR, 0.0, 0.0) - 0.05).abs() < 1.0e-4,
        "la bille n'a pas bougé"
    );
    assert!(scene.top(CAR, 0.12, 0.0) < 0.0, "la dalle, si");
    // Froissée partout, la dalle laisse à la bille sa place parmi les 64.
    for n in 0..40u32 {
        let (x, z) = (
            (n * 7 % 13) as f32 / 8.0 - 0.75,
            (n * 5 % 11) as f32 / 8.0 - 0.65,
        );
        scene.strike(CAR, 0, x, z, 20_000.0);
        assert_eq!(scene.step().failed, 0);
    }
    assert_eq!(scene.refit.shapes(CAR).expect("formes")[0].len(), 64);

    for shape in [
        Shape::Ball { radius: 0.6 },
        Shape::Capsule {
            half_height: 0.2,
            radius: 0.4,
        },
        Shape::Cylinder {
            half_height: 0.5,
            radius: 0.6,
        },
        Shape::Cone {
            half_height: 0.5,
            radius: 0.6,
        },
    ] {
        let mut scene = Scene::new(RefitLimits::default());
        let rest = placed(shape.clone(), Vec3::ZERO, Quat::IDENTITY);
        scene.skin = 0.6;
        let block = DeformDefinition::new(vec![region(0, [9, 9, 9], [0.0; 3], [0.6; 3])]);
        scene.spawn(
            CAR,
            BodyKind::Dynamic,
            [0.0; 3],
            vec![followed(rest, AT_BODY)],
            &Arc::new(block.expect("bloc")),
        );
        let rest_top = scene.top(CAR, 0.0, 0.0);
        assert!(rest_top <= 0.6 + 1.0e-4);
        for _ in 0..3 {
            scene.strike(CAR, 0, 0.0, 0.0, 400_000.0);
        }
        assert_eq!(scene.step().applied, 1, "{shape:?}");
        assert!(scene.top(CAR, 0.0, 0.0) < rest_top - 0.04, "{shape:?}");
    }
}

/// T-1414 — oubliée, redéclarée ou retirée, une assembly ne garde pas une forme d'un champ qui n'est plus.
#[test]
fn t1414_un_champ_perdu_rend_la_forme_de_repos() {
    let mut scene = Scene::hood(RefitLimits::default(), BodyKind::Static);
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    // Les régions redonnées repartent d'un champ nul.
    scene.fields.declare(CAR, hood(), Clock::Simulation);
    let report = scene.step();
    assert_eq!((report.applied, report.restored), (0, 1));
    assert!(scene.refit.shapes(CAR).is_none());
    assert!((scene.top(CAR, 0.0, 0.0) - 0.05).abs() < 1.0e-6);

    // Des régions d'une autre part : plus rien à suivre, la forme se redresse aussi.
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    let elsewhere = DeformDefinition::new(vec![region(7, [5, 2, 5], [0.0; 3], HALF)]);
    scene
        .fields
        .declare(CAR, Arc::new(elsewhere.expect("région")), Clock::Simulation);
    assert_eq!(scene.step().restored, 1);

    // Une autre grille et un choc plus petit que le seuil : la forme d'avant ne reste pas.
    scene.fields.declare(CAR, hood(), Clock::Simulation);
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    let coarse = DeformDefinition::new(vec![region(0, [5, 2, 5], [0.0; 3], HALF)]);
    scene
        .fields
        .declare(CAR, Arc::new(coarse.expect("région")), Clock::Simulation);
    scene.strike(CAR, 0, 0.0, 0.0, 1_500.0);
    let wanted = f64::from(scene.wanted(0.0, 0.0));
    assert!((0.01..0.05).contains(&wanted), "{wanted}");
    assert_eq!(scene.step().applied, 1);
    let there = scene.top(CAR, 0.0, 0.0);
    assert!((there - wanted).abs() < 0.012, "{there} contre {wanted}");

    // Deux colliders, un refit par tick : tant que l'un attend de se redresser, l'assembly garde ses formes.
    let mut scene = two_hoods(
        limits(1),
        0,
        true,
        vec![region(0, [13, 2, 11], [0.0; 3], HALF)],
    );
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!((scene.step().applied, scene.step().applied), (1, 1));
    scene.fields.declare(CAR, hood(), Clock::Simulation);
    let report = scene.step();
    assert_eq!((report.restored, report.pending), (1, 1));
    assert!(scene.refit.shapes(CAR).is_some());
    assert_eq!(scene.step().restored, 1);
    assert!(scene.refit.shapes(CAR).is_none());

    // Retirée avant qu'on la regarde, ou pendant qu'elle attend : personne ne la cherche.
    let mut scene = two_hoods(
        limits(1),
        0,
        true,
        vec![region(0, [13, 2, 11], [0.0; 3], HALF)],
    );
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert!(scene.refit.busy());
    assert_eq!(scene.step().pending, 1);
    scene.refit.detach(CAR);
    assert!(!scene.refit.busy());
    assert_eq!(scene.step(), RefitReport::default());
    let mut scene = Scene::hood(limits(1), BodyKind::Static);
    scene.refit.detach(CAR);
    assert!(!scene.refit.busy());
}

/// Le capot de [`hood`], avec deux formes de rechange : à moitié écrasé dès `DAMAGED`, à plat dès `DESTROYED`.
fn staged_hood(refittable: bool) -> RestCollider {
    let flat = |half| cuboid([HALF[0], half, HALF[2]]);
    RestCollider {
        refittable,
        stages: vec![
            StageShape {
                stage: part_stage::DAMAGED,
                shape: flat(0.03),
            },
            StageShape {
                stage: part_stage::DESTROYED,
                shape: flat(0.01),
            },
        ],
        ..followed(placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY), AT_BODY)
    }
}

/// T-1638 — la forme de rechange d'une étape sert là où rien ne se déforme, et rend la forme de repos quand l'étape redescend.
#[test]
fn t1638_une_part_sans_champ_prend_le_collider_de_son_etape() {
    // Un collider qu'aucun champ ne creuse, dans une assembly qui en a un.
    let mut scene = Scene::new(RefitLimits::default());
    let rest = vec![staged_hood(false)];
    scene.spawn(CAR, BodyKind::Dynamic, [0.0; 3], rest, &hood());
    let root = scene.physics.assembly_bodies(CAR).expect("corps").1[0];
    let mass = |scene: &Scene| {
        let world = scene.physics.assembly_world_ref(CAR).expect("monde");
        (world.body_mass(root), world.body_inertia(root))
    };
    let before = mass(&scene);
    let enter = |scene: &mut Scene, stage: u8, top: f64, changed: u32| {
        assert!(scene.refit.stage(CAR, 0, stage));
        let report = scene.step();
        assert_eq!(
            (report.applied + report.restored, report.failed),
            (changed, 0),
            "étape {stage}"
        );
        assert!(
            (scene.top(CAR, 0.3, 0.2) - top).abs() < 1.0e-6,
            "étape {stage}"
        );
        // Rien ne se refait deux fois.
        assert_eq!(scene.step(), RefitReport::default(), "étape {stage}");
    };
    enter(&mut scene, part_stage::SCRATCHED, 0.05, 0);
    assert!(scene.refit.shapes(CAR).is_none(), "intacte (INV-16)");
    enter(&mut scene, part_stage::DAMAGED, 0.03, 1);
    assert_eq!(mass(&scene).0, before.0, "la masse se garde");
    enter(&mut scene, part_stage::HEAVY, 0.03, 0);
    // Une étape sautée : la dernière forme qu'elle atteint.
    enter(&mut scene, part_stage::DETACHED, 0.01, 1);
    enter(&mut scene, part_stage::INTACT, 0.05, 1);
    assert_eq!(mass(&scene), before, "réparée, elle reprend tout");
    assert!(scene.refit.shapes(CAR).is_none());

    assert!(
        !scene.refit.stage(Handle::new(9, 1), 0, part_stage::HEAVY),
        "inconnue"
    );
    assert!(scene.refit.stage(CAR, 5, part_stage::HEAVY));
    assert_eq!(scene.step(), RefitReport::default(), "une autre part");
}

/// T-1638 — le champ l'emporte sur la forme de rechange tant qu'il se montre ; elle prend sa place si la déformation est coupée,
/// ici ou chez le serveur qu'on suit.
#[test]
fn t1638_le_champ_l_emporte_sur_la_forme_de_rechange() {
    let spawn = |enabled: bool| {
        let mut scene = Scene::new(RefitLimits::default());
        scene.fields = DeformStore::new(settings(enabled));
        let rest = vec![staged_hood(true)];
        scene.spawn(CAR, BodyKind::Static, [0.0; 3], rest, &hood());
        scene
    };
    let mut scene = spawn(true);
    assert!(scene.refit.stage(CAR, 0, part_stage::HEAVY));
    assert_eq!(
        scene.step(),
        RefitReport::default(),
        "le champ, à plat, est la vérité"
    );
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    let hollow = scene.top(CAR, 0.0, 0.0);
    assert!(hollow < 0.0, "taillé au champ : {hollow}");
    assert!(
        (scene.top(CAR, -0.75, -0.65) - 0.05).abs() < 0.01,
        "le bord, non"
    );

    let mut scene = spawn(false);
    assert!(scene.refit.stage(CAR, 0, part_stage::HEAVY));
    assert_eq!(scene.step().applied, 1);
    assert!((scene.top(CAR, 0.0, 0.0) - 0.03).abs() < 1.0e-6);

    // Un client qui déforme, derrière un serveur qui ne déforme rien.
    let mut scene = spawn(true);
    let rest = RestAssembly::new(vec![vec![staged_hood(true)]]).expect("un collider suit");
    scene.refit.hold(CAR, Arc::new(rest));
    assert!(scene.refit.stage(CAR, 0, part_stage::HEAVY));
    assert_eq!(scene.step(), RefitReport::default());
    scene.refit.flatten(CAR, true);
    assert_eq!(scene.step().applied, 1);
    assert!(scene.refit.shapes(CAR).is_some());
    scene.refit.flatten(CAR, false);
    assert_eq!(scene.step().restored, 1);
}

/// T-1638 — une découpe qui échoue ne laisse pas la forme intacte : la forme de rechange sert de secours, et le champ reprend la main
/// dès qu'elle réussit (R-1271, R-1275).
#[test]
fn t1638_la_forme_de_rechange_secourt_une_decoupe_qui_echoue() {
    // 64 billes gardées et une dalle : aucun composé ne les tient ensemble, ni taillées ni au repos. Elle est donc tenue sans corps,
    // comme chez un client, et la seule forme que le refit puisse poser est celle de rechange.
    let mut kept: Vec<CompoundPart> = (0..64)
        .map(|n| CompoundPart {
            translation: Vec3::new(-0.7 + 0.02 * n as f32, -2.0, 0.0),
            rotation: Quat::IDENTITY,
            shape: Shape::Ball { radius: 0.005 },
        })
        .collect();
    kept.push(CompoundPart {
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
        shape: cuboid(HALF),
    });
    let mut rest = staged_hood(true);
    rest.collider.shape = Shape::Compound { parts: kept };
    rest.kept_children = (0..64).collect();
    let mut scene = Scene::new(RefitLimits::default());
    scene.fields.declare(CAR, hood(), Clock::Simulation);
    let rest = RestAssembly::new(vec![vec![rest]]).expect("un collider suit");
    scene.refit.hold(CAR, Arc::new(rest));
    scene.strike(CAR, 0, 0.0, 0.0, 60_000.0);
    let report = scene.step();
    assert_eq!((report.applied, report.failed), (0, 1));
    assert!(scene.refit.shapes(CAR).is_none(), "la forme d'avant reste");

    assert!(scene.refit.stage(CAR, 0, part_stage::HEAVY));
    let report = scene.step();
    assert_eq!((report.applied, report.failed), (1, 1));
    assert!(scene.refit.shapes(CAR).is_some(), "le secours");
}

/// T-1415 — la dégradation relève le seuil, puis borne les refits (25.6).
#[test]
fn t1415_la_degradation_espace_les_refits() {
    let base = RefitLimits::default();
    let at = |level| base.degraded(level);
    assert_eq!(at(DegradationLevel::Normal), base);
    for level in [DegradationLevel::Degraded1, DegradationLevel::Degraded2] {
        assert_eq!((at(level).threshold, at(level).per_tick), (0.08, 8));
    }
    for level in [DegradationLevel::Degraded3, DegradationLevel::Safe] {
        assert_eq!((at(level).threshold, at(level).per_tick), (0.08, 2));
        assert_eq!(limits(0).degraded(level).per_tick, 2, "sans plafond, deux");
        assert_eq!(limits(1).degraded(level).per_tick, 1);
    }
    // Sans plafond, tout passe au même tick.
    let mut scene = Scene::new(limits(0));
    for n in 0..12 {
        let rest = placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY);
        let car = Handle::new(n, 1);
        let at = [f64::from(n) * 5.0, 0.0, 0.0];
        scene.spawn(
            car,
            BodyKind::Static,
            at,
            vec![followed(rest, AT_BODY)],
            &hood(),
        );
        scene.strike(car, 0, 0.0, 0.0, 60_000.0);
    }
    assert_eq!(scene.step().applied, 12);
}

/// T-1418 — deux régions en tuiles sur une même tôle : la forme suit chacune, sans fente à leur jointure.
#[test]
fn t1418_une_tole_pavee_de_deux_regions() {
    let tiles = DeformDefinition::new(vec![
        region(0, [7, 2, 11], [-0.4, 0.0, 0.0], [0.4, 0.05, 0.7]),
        region(0, [7, 2, 11], [0.4, 0.0, 0.0], [0.4, 0.05, 0.7]),
    ]);
    let mut scene = Scene::new(RefitLimits::default());
    let rest = placed(cuboid(HALF), Vec3::ZERO, Quat::IDENTITY);
    scene.spawn(
        CAR,
        BodyKind::Static,
        [0.0; 3],
        vec![followed(rest, AT_BODY)],
        &Arc::new(tiles.expect("tuiles")),
    );
    scene.strike(CAR, 1, 0.45, 0.0, 60_000.0);
    assert_eq!(scene.step().applied, 1);
    assert!(scene.top(CAR, 0.45, 0.0) < -0.05);
    assert!(
        (scene.top(CAR, -0.5, 0.0) - 0.05).abs() < 1.0e-3,
        "l'autre tuile est droite"
    );
    for n in 0..60 {
        let x = -0.75 + 0.025 * f64::from(n);
        scene.top(CAR, x, 0.013);
    }
}
