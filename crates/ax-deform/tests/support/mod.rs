//! Des régions écrites à la main et des suites d'impacts, communes aux essais du champ.
#![allow(dead_code)]

use ax_deform::{
    Clock, DeformDefinition, DeformMaterial, DeformSettings, DeformStore, RegionDef, Runner,
    Sample, Task,
};
use ax_det::{DentMaterial, DetRng, ImpactCodes, QuantizedImpact};
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::DeformRegionDesc;
use std::sync::Arc;

pub const STEEL: DeformMaterial = DeformMaterial {
    dent: DentMaterial {
        hardness_pressure: 7.5e8,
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

pub fn desc(res: [u8; 3], center: [f32; 3], half: [f32; 3]) -> DeformRegionDesc {
    DeformRegionDesc {
        name_hash: 1,
        root_node: 0,
        part: 0,
        res,
        flags: 0,
        obb_center: center,
        obb_half: half,
        obb_rot: [0.0, 0.0, 0.0, 1.0],
        thickness: 0.002,
        max_disp: 0.2,
        anchor_mask_offset: 0,
        node_count: res.iter().map(|r| u32::from(*r)).product(),
        hull_binding_offset: 0,
        hull_binding_count: 0,
        material: 0,
        _pad: 0,
    }
}

/// Les empreintes de nom des trois régions de [`car`] : capot, aile, caisse.
pub fn names() -> [u64; 3] {
    [0x00ca_b0f0, 0x00a1_1e00, 0x00ca_1558]
}

/// La face x = 0 ancrée, comme un bord soudé.
pub fn welded(res: [u8; 3]) -> Vec<u8> {
    let nodes = res.iter().map(|r| usize::from(*r)).product::<usize>();
    let mut mask = vec![0u8; nodes.div_ceil(8)];
    for n in (0..nodes).step_by(usize::from(res[0])) {
        mask[n / 8] |= 1 << (n % 8);
    }
    mask
}

/// Un capot de 12 × 9 × 4 nœuds, une aile de 8 × 6 × 8 et une caisse de 16³, chacun sur sa part, un bord soudé.
pub fn car() -> Arc<DeformDefinition> {
    let mut regions = Vec::new();
    for (part, (res, center, half)) in [
        ([12, 9, 4], [0.0, 0.8, 1.6], [0.8, 0.15, 0.7]),
        ([8, 6, 8], [0.9, 0.5, 1.4], [0.2, 0.4, 0.6]),
        ([16, 16, 16], [0.0, 0.7, -0.6], [0.9, 0.7, 1.4]),
    ]
    .into_iter()
    .enumerate()
    {
        let mut desc = desc(res, center, half);
        desc.part = part as u16;
        // Un nom par région : la sauvegarde les retrouve par lui (CAP-38).
        desc.name_hash = names()[part];
        let samples = (0..600u32)
            .map(|v| Sample {
                vertex: v * 2,
                position: std::array::from_fn(|c| {
                    let u = (v as f32 * [0.618, 0.414, 0.259][c]).fract() * 2.0 - 1.0;
                    center[c] + half[c] * u
                }),
            })
            .collect();
        let region = RegionDef::new(&desc, &STEEL, &welded(res)).expect("région saine");
        regions.push(region.with_samples(samples).expect("sommets sains"));
    }
    Arc::new(DeformDefinition::new(regions).expect("definition"))
}

/// Une région seule, sans ancrage.
pub fn block(res: [u8; 3], half: [f32; 3], max_disp: f32) -> Arc<DeformDefinition> {
    let mut desc = desc(res, [0.0; 3], half);
    desc.max_disp = max_disp;
    let anchors = vec![0; (desc.node_count as usize).div_ceil(8)];
    let region = RegionDef::new(&desc, &STEEL, &anchors).expect("région saine");
    Arc::new(DeformDefinition::new(vec![region]).expect("definition"))
}

pub fn settings(shown: bool) -> DeformSettings {
    DeformSettings {
        enabled: true,
        max_bytes: 64 << 20,
        max_assembly_bytes: 256 << 10,
        max_deformed: 256,
        max_residuals: 4096,
        elastic_release_s: 5.0,
        tear: true,
        tear_max_share: 0.08,
        shown,
        record: !shown,
    }
}

pub fn handle(index: u32) -> Handle {
    Handle::new(index, 1)
}

pub fn store_of(settings: DeformSettings, cars: u32) -> DeformStore {
    let mut store = DeformStore::new(settings);
    let definition = car();
    for index in 0..cars {
        store.declare(handle(index), Arc::clone(&definition), Clock::Simulation);
    }
    store
}

fn compact(v: f32) -> u32 {
    v.to_bits() >> 8
}

pub struct Hit {
    pub seq: u32,
    pub region: u16,
    pub point: [f32; 3],
    pub normal: [i16; 2],
    pub energy: f32,
    pub stress: f32,
    pub area: f32,
}

/// Un choc de face contre `+z`, sur le nœud du milieu.
pub fn hit(seq: u32, energy: f32, stress: f32) -> Hit {
    Hit {
        seq,
        region: 0,
        point: [0.0, 0.0, 0.5],
        normal: [0, 0],
        energy,
        stress,
        area: 0.05,
    }
}

impl Hit {
    pub fn round(&self) -> QuantizedImpact {
        QuantizedImpact::from_codes(ImpactCodes {
            seq: self.seq,
            region: self.region,
            flags: 0,
            author: 0,
            point: self.point.map(|c| (c * 1024.0) as i32),
            normal: self.normal,
            shear: 0,
            tangent: [0, 0],
            deform_energy: compact(self.energy),
            stress: compact(self.stress),
            indenter_radius: compact(0.05),
            contact_area: compact(self.area),
        })
        .expect("impact admis")
    }
}

/// Une suite d'impacts sur une voiture, la même à graine égale.
pub fn crash(seed: u64, count: u32) -> Vec<QuantizedImpact> {
    let mut rng = DetRng::from_state(seed);
    let definition = car();
    (1..=count)
        .map(|seq| {
            let region = rng.next_bounded(3) as u16;
            let lattice = definition.regions()[usize::from(region)].lattice();
            let at = lattice
                .res()
                .map(|r| rng.next_bounded(u32::from(r)) as usize);
            let near = lattice.node(at[0], at[1], at[2]);
            Hit {
                seq,
                region,
                point: near.map(|c| c + rng.next_f32() * 0.1 - 0.05),
                normal: [0, 0].map(|_: i32| (rng.next_bounded(65_535) as i32 - 32_767) as i16),
                energy: 200.0 + rng.next_f32() * 1.0e6,
                stress: rng.next_f32() * 1.0e9,
                area: 0.001 + rng.next_f32() * 0.1,
            }
            .round()
        })
        .collect()
}

pub fn queue_all(store: &mut DeformStore, car: u32, impacts: &[QuantizedImpact]) {
    for impact in impacts {
        assert!(store.queue(handle(car), *impact));
    }
}

/// Des threads, un par tâche, lancés à rebours : si l'ordre comptait, il se verrait.
pub struct Threads(pub usize);

impl Runner for Threads {
    fn width(&self) -> usize {
        self.0
    }

    fn run(&self, tasks: &mut Vec<Task>) {
        std::thread::scope(|scope| {
            for task in tasks.iter_mut().rev() {
                scope.spawn(|| task.execute());
            }
        });
    }
}
