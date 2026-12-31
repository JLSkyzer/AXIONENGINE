//! Cas de benchmark cables sur les composants existants.
//!
//! Chaque cas definit *ce que* mesure un B-xx (PARTIE 30.2) : sa construction
//! d'entree et la routine mesuree. Les benches criterion (R-2240) reutilisent
//! les memes constructions d'entree, et le coureur de non-regression appelle
//! [`scene::ci_case`], [`asset::ci_case`] et [`impacts::ci_case`] : la definition d'un benchmark
//! n'existe ainsi qu'a un seul endroit.
//!
//! Seuls les benchmarks dont le composant existe figurent ici. Les autres
//! (physique, rendu, deformation...) rejoindront a mesure de leurs jalons ; le
//! harnais ne mesure pas ce qui n'existe pas encore (R-001).

use std::collections::BTreeMap;

use serde_json::Value;

use crate::result::Run;

/// Un cas pret pour le coureur de non-regression : son identifiant, ses
/// parametres (pour la provenance, R-2231) et ses executions mesurees.
pub struct CiCase {
    /// Identifiant du benchmark (PARTIE 30.2), p. ex. `B-02`.
    pub benchmark: &'static str,
    /// Parametres du cas, verses dans le resultat.
    pub parameters: BTreeMap<String, Value>,
    /// Executions mesurees.
    pub runs: Vec<Run>,
}

/// B-02 — propagation du graphe de scene.
pub mod scene {
    use super::{BTreeMap, CiCase, Value};
    use crate::measure::{measure, MeasureConfig};
    use crate::result::Run;
    use ax_model::dm::geometry::Transform;
    use ax_model::dm::scene::{
        node_flags, node_state, NodeDesc, ALL_LODS, NONE_U16, NONE_U32, NO_PARENT,
    };
    use ax_scene::SceneGraph;

    /// Tailles de graphe tracees par le bench criterion (B-02).
    pub const NODE_COUNTS: [u32; 4] = [64, 256, 1024, 4096];

    /// Taille representative du cas de non-regression CI.
    pub const CI_NODES: u32 = 1024;

    /// Construit une chaine de `count` nodes : chaque node a pour parent le
    /// precedent. L'ordre est topologique (un parent precede toujours son
    /// enfant), et tous les nodes sont STATIC.
    #[must_use]
    pub fn chain(count: u32) -> Vec<NodeDesc> {
        (0..count)
            .map(|i| NodeDesc {
                name_hash: 0,
                parent: if i == 0 { NO_PARENT } else { i - 1 },
                local: Transform {
                    translation: [0.01, 0.0, 0.0],
                    ..Transform::identity()
                },
                flags: node_flags::VISIBLE,
                mesh: NONE_U32,
                collider: NONE_U32,
                bone: NONE_U32,
                part: NONE_U16,
                region: NONE_U16,
                lod_mask: ALL_LODS,
                state: node_state::STATIC,
                mesh_count: 0,
            })
            .collect()
    }

    /// Mesure la construction puis la propagation d'un graphe de `count` nodes.
    ///
    /// Contrairement au bench criterion — qui isole `propagate` d'un graphe deja
    /// construit —, le cas CI mesure `from_nodes` **et** `propagate` : c'est un
    /// cycle complet, stable et representatif du sous-systeme, qui evite d'avoir
    /// a re-salir un graphe entre deux iterations.
    #[must_use]
    pub fn measure_propagation(count: u32, config: &MeasureConfig) -> Vec<Run> {
        let nodes = chain(count);
        measure(config, || {
            let mut graph = SceneGraph::from_nodes(&nodes).expect("graphe valide");
            std::hint::black_box(graph.propagate());
        })
    }

    /// Cas de non-regression B-02 : construction + propagation d'un graphe de
    /// [`CI_NODES`] nodes.
    #[must_use]
    pub fn ci_case(config: &MeasureConfig) -> CiCase {
        let mut parameters = BTreeMap::new();
        parameters.insert("nodes".to_string(), Value::from(CI_NODES));
        parameters.insert("shape".to_string(), Value::from("chain"));
        CiCase {
            benchmark: "B-02",
            parameters,
            runs: measure_propagation(CI_NODES, config),
        }
    }
}

/// B-18 — solveur d'impacts.
pub mod impacts {
    use super::{BTreeMap, CiCase, Value};
    use crate::measure::{measure, MeasureConfig};
    use crate::result::Run;
    use ax_math::{Quat, Vec3};
    use ax_model::dm::damage::PartDamageDesc;
    use ax_model::dm::impact::{ExternalImpact, ImpactOrigin};
    use ax_model::dm::scene::NONE_U16;
    use ax_physics::damage::DamageSettings;
    use ax_physics::{
        BodyCollider, BodyId, BodyKind, ContactMaterial, DamageProfile, Handle, ImpactSettings,
        ImpactTarget, PartProfile, PhysicsConfig, PhysicsWorld, Shape,
    };
    use std::hint::black_box;

    /// Le tick de Minecraft, en secondes.
    pub const TICK: f32 = 1.0 / 20.0;

    /// Impacts d'un tick : un choc ordinaire, le plafond par défaut, quatre fois le plafond.
    pub const IMPACTS: [u32; 3] = [64, 512, 2048];

    /// Caisses au contact du sol.
    pub const CAISSES: [u32; 3] = [16, 64, 256];

    /// Impacts du cas de non-régression CI : le plafond par défaut d'un tick.
    pub const CI_IMPACTS: u32 = 512;

    fn collider(half_extents: [f32; 3]) -> BodyCollider {
        BodyCollider {
            shape: Shape::Cuboid { half_extents },
            density: 500.0,
            material: ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }
    }

    /// Un sol et `caisses` caisses posées, solveur allumé ou éteint, plafond hors de cause.
    #[must_use]
    pub fn monde(caisses: u32, gravite: f32, enabled: bool) -> (PhysicsWorld, Vec<BodyId>) {
        let mut config = PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration valide");
        config.gravity = Vec3::new(0.0, gravite, 0.0);
        let mut world = PhysicsWorld::new(config);
        world.set_impact_settings(ImpactSettings {
            enabled,
            max_per_tick: 8192,
            ..ImpactSettings::default()
        });
        world
            .add_assembly(
                BodyKind::Static,
                Vec3::new(0.0, -1.0, 0.0),
                Quat::IDENTITY,
                &[collider([400.0, 1.0, 400.0])],
            )
            .expect("sol");
        let mut ids = Vec::new();
        for rang in 0..caisses {
            let at = Vec3::new(
                (rang % 16) as f32 * 4.0 - 32.0,
                0.5,
                (rang / 16) as f32 * 4.0 - 32.0,
            );
            let id = world
                .add_assembly(
                    BodyKind::Dynamic,
                    at,
                    Quat::IDENTITY,
                    &[collider([1.0, 0.5, 1.0])],
                )
                .expect("caisse");
            world.set_body_identity(id, Handle::new(rang + 1, 1), 0);
            ids.push(id);
        }
        (world, ids)
    }

    /// `count` impacts répartis sur les caisses de [`monde`], seize par caisse, trop loin les uns des autres pour se
    /// fondre.
    #[must_use]
    pub fn exterieurs(count: u32) -> Vec<ExternalImpact> {
        (0..count)
            .map(|rang| {
                let caisse = rang / 16;
                let dans = rang % 16;
                ExternalImpact {
                    assembly: Handle::new(caisse + 1, 1),
                    point: [
                        f64::from(caisse % 16) * 4.0 - 32.75 + 0.5 * f64::from(dans % 4),
                        1.0,
                        f64::from(caisse / 16) * 4.0 - 32.75 + 0.5 * f64::from(dans / 4),
                    ],
                    normal: [0.0, 1.0, 0.0],
                    energy: 500.0,
                    contact_area: 0.0,
                    effective_mass: 0.0,
                    source_id: u16::MAX,
                    origin: ImpactOrigin::Explosion as u8,
                    flags: 0,
                    author: 0,
                }
            })
            .collect()
    }

    /// Les caisses de [`monde`] dotées d'un profil de dommage d'une seule part, assez de santé pour qu'aucune étape ne change
    /// (le coût mesuré est celui de la répartition, pas celui des rapports), et la chaîne de C-35 sans plafond ni budget :
    /// ce que coûte, en entier, la répartition de tous les impacts d'un tick (ADR-236 D4).
    #[must_use]
    pub fn monde_dommage(caisses: u32) -> PhysicsWorld {
        let (mut world, ids) = monde(caisses, 0.0, true);
        world.set_damage_settings(DamageSettings {
            max_assemblies: usize::MAX,
            budget_ns: 0,
            ..DamageSettings::default()
        });
        for (rang, id) in (0u32..).zip(ids) {
            assert!(world.set_impact_targets(id, &[ImpactTarget::default()]));
            assert!(world.set_damage_profile(
                Handle::new(rang + 1, 1),
                DamageProfile {
                    zones: Vec::new(),
                    parts: vec![PartProfile {
                        desc: PartDamageDesc {
                            max_health: 1.0e9,
                            ..PartDamageDesc::NONE
                        },
                        parent: NONE_U16,
                        material: NONE_U16,
                    }],
                }
            ));
        }
        world
    }

    /// Un tick qui résout `count` impacts extérieurs, sans gravité ni contact ; avec `damage`, la chaîne de C-35 les répartit
    /// aussi.
    #[must_use]
    pub fn measure_external(count: u32, damage: bool, config: &MeasureConfig) -> Vec<Run> {
        let mut world = if damage {
            monde_dommage(count.div_ceil(16))
        } else {
            monde(count.div_ceil(16), 0.0, true).0
        };
        let impacts = exterieurs(count);
        measure(config, || {
            for impact in &impacts {
                world.queue_external_impact(*impact);
            }
            world.advance(TICK);
            assert_eq!(black_box(world.take_impacts()).0.len(), count as usize);
            if damage {
                assert_eq!(black_box(world.take_damage()).1.processed, count);
            }
        })
    }

    /// Les paramètres d'un cas de [`measure_external`], pour la provenance.
    #[must_use]
    pub fn external_parameters(count: u32, damage: bool) -> BTreeMap<String, Value> {
        [
            ("impacts", Value::from(count)),
            ("dommage", Value::from(damage)),
        ]
        .into_iter()
        .map(|(name, value)| (name.to_string(), value))
        .collect()
    }

    /// Le coup alterné qui garde chaque caisse éveillée et en glissement.
    pub fn pousser(world: &mut PhysicsWorld, ids: &[BodyId], sens: f32) {
        for id in ids {
            world.apply_impulse(*id, Vec3::new(sens * 2000.0, 0.0, 0.0), Vec3::ZERO, true);
        }
    }

    /// Un tick de `boxes` caisses qui glissent sur le sol, solveur éteint ou allumé.
    #[must_use]
    pub fn measure_contacts(boxes: u32, enabled: bool, config: &MeasureConfig) -> Vec<Run> {
        let (mut world, ids) = monde(boxes, -9.81, enabled);
        let mut sens = 1.0f32;
        measure(config, || {
            sens = -sens;
            pousser(&mut world, &ids, sens);
            world.advance(TICK);
            black_box(world.take_impacts());
        })
    }

    /// Les paramètres d'un cas de [`measure_contacts`], pour la provenance.
    #[must_use]
    pub fn contact_parameters(boxes: u32, enabled: bool) -> BTreeMap<String, Value> {
        [
            ("caisses", Value::from(boxes)),
            ("solveur", Value::from(enabled)),
        ]
        .into_iter()
        .map(|(name, value)| (name.to_string(), value))
        .collect()
    }

    /// Cas de non-régression B-18 : un tick qui résout [`CI_IMPACTS`] impacts, sans gravité ni contact.
    #[must_use]
    pub fn ci_case(config: &MeasureConfig) -> CiCase {
        let mut parameters = BTreeMap::new();
        parameters.insert("impacts".to_string(), Value::from(CI_IMPACTS));
        CiCase {
            benchmark: "B-18",
            parameters,
            runs: measure_external(CI_IMPACTS, false, config),
        }
    }
}

/// B-09 — compilation d'asset.
pub mod asset {
    use super::{BTreeMap, CiCase, Value};
    use crate::measure::{measure, MeasureConfig};
    use crate::result::Run;
    use ax_asset::compile::{compile, CompileOptions};
    use ax_asset::import::{ImportLimits, SourceFormat};
    use ax_asset::options::AssetOptions;

    /// Petit cube OBJ valide (4 sommets, 2 triangles).
    pub const CUBE_OBJ: &str = "\
o cube
v -1.0 -1.0 -1.0
v  1.0 -1.0 -1.0
v  1.0  1.0 -1.0
v -1.0  1.0 -1.0
vt 0.0 0.0
vt 1.0 0.0
vt 1.0 1.0
vt 0.0 1.0
vn 0.0 0.0 -1.0
f 1/1/1 2/2/1 3/3/1
f 1/1/1 3/3/1 4/4/1
";

    /// Cote de grille du cas de non-regression CI.
    pub const CI_GRID_SIDE: usize = 16;

    /// Genere un OBJ : une grille `side` x `side` de sommets dans le plan XY,
    /// deux triangles par cellule, chaque sommet portant sa propre UV et une
    /// normale commune `+Z`. Positions et UV distinctes, enroulement
    /// anti-horaire vu de `+Z` : un maillage valide qui grandit avec `side`.
    #[must_use]
    pub fn grid_obj(side: usize) -> String {
        assert!(side >= 2, "une grille a au moins deux sommets par cote");
        let mut s = String::new();
        s.push_str("o grid\n");
        let last = (side - 1) as f32;
        for iy in 0..side {
            for ix in 0..side {
                s.push_str(&format!("v {} {} 0.0\n", ix as f32, iy as f32));
            }
        }
        for iy in 0..side {
            for ix in 0..side {
                s.push_str(&format!("vt {} {}\n", ix as f32 / last, iy as f32 / last));
            }
        }
        s.push_str("vn 0.0 0.0 1.0\n");
        let vid = |ix: usize, iy: usize| iy * side + ix + 1;
        for iy in 0..side - 1 {
            for ix in 0..side - 1 {
                let a = vid(ix, iy);
                let b = vid(ix + 1, iy);
                let c = vid(ix + 1, iy + 1);
                let d = vid(ix, iy + 1);
                s.push_str(&format!("f {a}/{a}/1 {b}/{b}/1 {c}/{c}/1\n"));
                s.push_str(&format!("f {a}/{a}/1 {c}/{c}/1 {d}/{d}/1\n"));
            }
        }
        s
    }

    /// Options d'une compilation de bench : identifiants fixes (simple
    /// metadonnee d'en-tete), plafond de source genereux, `dynamic_body` comme
    /// la CLI.
    #[must_use]
    pub fn options() -> CompileOptions {
        CompileOptions {
            asset_id: 1,
            source_hash: 2,
            limits: ImportLimits::new(128 * 1024 * 1024),
            dynamic_body: true,
            // Un bench de compilation ne réclame pas d'auto-collider (C-32).
            authored: AssetOptions::DEFAULT,
        }
    }

    /// Mesure la compilation d'une source OBJ de bout en bout (B-09).
    #[must_use]
    pub fn measure_compilation(source: &str, config: &MeasureConfig) -> Vec<Run> {
        let bytes = source.as_bytes();
        let opts = options();
        measure(config, || {
            let out = compile(bytes, SourceFormat::Obj, &opts, |_| None)
                .expect("la source de bench compile");
            std::hint::black_box(out.bytes.len());
        })
    }

    /// Cas de non-regression B-09 : compilation d'une grille
    /// [`CI_GRID_SIDE`] x [`CI_GRID_SIDE`].
    #[must_use]
    pub fn ci_case(config: &MeasureConfig) -> CiCase {
        let source = grid_obj(CI_GRID_SIDE);
        let mut parameters = BTreeMap::new();
        parameters.insert("format".to_string(), Value::from("obj"));
        parameters.insert("grid_side".to_string(), Value::from(CI_GRID_SIDE));
        parameters.insert("source_bytes".to_string(), Value::from(source.len()));
        CiCase {
            benchmark: "B-09",
            parameters,
            runs: measure_compilation(&source, config),
        }
    }
}

/// B-19 — déformation : le coût d'un impact, par niveau de qualité et par worker.
pub mod deformation {
    use super::{BTreeMap, CiCase, Value};
    use crate::measure::{measure, MeasureConfig};
    use crate::result::Run;
    use ax_deform::{
        Clock, DeformDefinition, DeformLevel, DeformMaterial, DeformSettings, DeformStore,
        RegionDef, Runner, Sample, Serial, StepReport,
    };
    use ax_det::{DentMaterial, DetRng, ImpactCodes, QuantizedImpact};
    use ax_model::dm::handle::Handle;
    use ax_model::dm::integrity::DeformRegionDesc;
    use std::hint::black_box;
    use std::sync::Arc;

    /// Noeuds par axe de la region mesuree (PARTIE 30.4).
    pub const RESOLUTION: [u8; 3] = [10, 8, 10];
    /// Sommets de residu de la region.
    pub const SAMPLES: u32 = 500;
    /// Impacts du cas de non-regression CI.
    pub const CI_IMPACTS: u32 = 16;

    /// Des assemblies intactes, et les memes chocs a chaque tick.
    ///
    /// Chaque tick part de champs vierges : un champ deja sature ne couterait pas la meme chose.
    pub struct Crash {
        store: DeformStore,
        definition: Arc<DeformDefinition>,
        impacts: Vec<QuantizedImpact>,
        assemblies: u32,
        pages: Vec<u8>,
    }

    impl Crash {
        /// `assemblies` assemblies d'une region, `impacts` chocs chacune par tick.
        #[must_use]
        pub fn new(assemblies: u32, impacts: u32, level: DeformLevel) -> Self {
            let mut store = DeformStore::new(DeformSettings {
                enabled: true,
                max_bytes: usize::MAX,
                max_assembly_bytes: usize::MAX,
                max_deformed: usize::MAX,
                max_residuals: 4096,
                elastic_release_s: 5.0,
                tear: false,
                tear_max_share: 0.08,
                shown: true,
                record: false,
            });
            store.set_level(level);
            let mut rng = DetRng::from_state(0x0B19);
            let impacts = (1..=impacts).map(|seq| impact(seq, &mut rng)).collect();
            Self {
                store,
                definition: Arc::new(DeformDefinition::new(vec![region()]).expect("definition")),
                impacts,
                assemblies,
                pages: Vec::new(),
            }
        }

        /// Un tick : les champs remis a neuf, les chocs en file, le pas, puis les pages a montrer.
        pub fn tick(&mut self, runner: &dyn Runner) -> StepReport {
            for index in 0..self.assemblies {
                let handle = Handle::new(index, 1);
                self.store
                    .declare(handle, Arc::clone(&self.definition), Clock::Simulation);
                for impact in &self.impacts {
                    self.store.queue(handle, *impact);
                }
            }
            let report = self.store.step(Clock::Simulation, 0.05, None, runner);
            self.pages.clear();
            self.store.write_pages(usize::MAX, &mut self.pages);
            black_box(&self.pages);
            report
        }

        /// Assemblies que le dernier tick a marquees.
        #[must_use]
        pub fn marked(&self) -> usize {
            self.store.deformed()
        }
    }

    fn region() -> RegionDef {
        let half = [0.8, 0.3, 0.8];
        let nodes: u32 = RESOLUTION.iter().map(|r| u32::from(*r)).product();
        let desc = DeformRegionDesc {
            name_hash: 0,
            root_node: 0,
            part: 0,
            res: RESOLUTION,
            flags: 0,
            obb_center: [0.0; 3],
            obb_half: half,
            obb_rot: [0.0, 0.0, 0.0, 1.0],
            thickness: 0.001,
            max_disp: 0.3,
            anchor_mask_offset: 0,
            node_count: nodes,
            hull_binding_offset: 0,
            hull_binding_count: 0,
            material: 0,
            _pad: 0,
        };
        let steel = DeformMaterial {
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
        let samples = (0..SAMPLES)
            .map(|vertex| Sample {
                vertex,
                position: core::array::from_fn(|c| {
                    let u = (vertex as f32 * [0.618, 0.414, 0.259][c]).fract();
                    half[c] * (u * 2.0 - 1.0)
                }),
            })
            .collect();
        RegionDef::new(&desc, &steel, &vec![0; (nodes as usize).div_ceil(8)])
            .and_then(|region| region.with_samples(samples))
            .expect("region saine")
    }

    fn impact(seq: u32, rng: &mut DetRng) -> QuantizedImpact {
        let compact = |v: f32| v.to_bits() >> 8;
        let mut within = |half: f32| ((rng.next_f32() * 2.0 - 1.0) * half * 1024.0) as i32;
        QuantizedImpact::from_codes(ImpactCodes {
            seq,
            region: 0,
            flags: 0,
            author: 0,
            point: [within(0.8), 307, within(0.8)],
            // L'octaedre de +Y.
            normal: [0, 32_767],
            shear: 0,
            tangent: [0, 0],
            deform_energy: compact(8_000.0),
            stress: compact(7.5e8),
            indenter_radius: compact(0.05),
            contact_area: compact(0.03),
        })
        .expect("impact admis")
    }

    /// Mesure un tick d'`assemblies` assemblies recevant `impacts` chocs chacune.
    #[must_use]
    pub fn measure_tick(
        assemblies: u32,
        impacts: u32,
        level: DeformLevel,
        runner: &dyn Runner,
        config: &MeasureConfig,
    ) -> Vec<Run> {
        let mut crash = Crash::new(assemblies, impacts, level);
        measure(config, || {
            black_box(crash.tick(runner));
        })
    }

    /// Les parametres d'un cas, pour la provenance.
    #[must_use]
    pub fn parameters(
        assemblies: u32,
        impacts: u32,
        level: DeformLevel,
        threads: usize,
    ) -> BTreeMap<String, Value> {
        let [x, y, z] = RESOLUTION;
        [
            ("assemblies", Value::from(assemblies)),
            ("impacts_per_tick", Value::from(impacts)),
            ("lattice", Value::from(format!("{x}x{y}x{z}"))),
            ("level", Value::from(level as u8)),
            ("threads", Value::from(threads)),
        ]
        .into_iter()
        .map(|(name, value)| (name.to_string(), value))
        .collect()
    }

    /// Cas de non-regression B-19 : [`CI_IMPACTS`] chocs sur une assembly, au niveau par defaut.
    #[must_use]
    pub fn ci_case(config: &MeasureConfig) -> CiCase {
        let level = DeformLevel::default();
        CiCase {
            benchmark: "B-19",
            parameters: parameters(1, CI_IMPACTS, level, 1),
            runs: measure_tick(1, CI_IMPACTS, level, &Serial, config),
        }
    }
}

/// B-21 — refit de collider : le coût d'une forme refaite, selon la finesse du lattice et le nombre de creux.
pub mod refit {
    use super::{BTreeMap, CiCase, Value};
    use crate::measure::{measure, MeasureConfig};
    use crate::result::Run;
    use ax_deform::{
        Clock, DeformDefinition, DeformMaterial, DeformSettings, DeformStore, RegionDef, Serial,
    };
    use ax_det::{DentMaterial, DetRng, ImpactCodes, QuantizedImpact};
    use ax_jobs::JobSystem;
    use ax_math::{Quat, Vec3};
    use ax_model::dm::commands::RefitColliders;
    use ax_model::dm::geometry::WorldTransform;
    use ax_model::dm::handle::Handle;
    use ax_model::dm::integrity::DeformRegionDesc;
    use ax_physics::{
        AssemblyBody, BodyCollider, BodyDesc, BodyKind, CollisionGroups, ContactMaterial, Shape,
        SimDriver,
    };
    use ax_refit::{RefitLimits, RefitReport, RefitStore, RestAssembly, RestCollider, RestPart};
    use std::hint::black_box;
    use std::sync::Arc;

    /// Demi-cotes de la tole mesuree : un capot.
    const HALF: [f32; 3] = [0.8, 0.05, 0.7];
    /// Le cas de non-regression CI : colliders, lattice et chocs.
    pub const CI: (u32, [u8; 3], u32) = (8, [13, 2, 11], 4);

    /// Des toles qui passent d'un champ a un autre : chaque tick les refait toutes.
    pub struct Sheets {
        fields: [DeformStore; 2],
        turn: usize,
        physics: SimDriver,
        refit: RefitStore,
        colliders: u32,
    }

    impl Sheets {
        /// `colliders` assemblies d'une tole, `impacts` chocs sur chacune.
        #[must_use]
        pub fn new(colliders: u32, lattice: [u8; 3], impacts: u32) -> Self {
            // Une seule definition : le collider reste lie a ses regions d'un champ a l'autre.
            let definition = Arc::new(DeformDefinition::new(vec![region(lattice)]).expect("tole"));
            let mut physics = SimDriver::new();
            let mut refit = RefitStore::new(RefitLimits {
                per_tick: 0,
                ..RefitLimits::default()
            });
            let collider = BodyCollider {
                shape: Shape::Cuboid { half_extents: HALF },
                density: 200.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            };
            let rest = RestAssembly::new(vec![vec![RestCollider {
                collider: collider.clone(),
                part: Some(RestPart {
                    index: 0,
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                    regions: None,
                }),
                refittable: true,
                kept_children: Vec::new(),
                stages: Vec::new(),
            }]]);
            let rest = Arc::new(rest.expect("un collider suit"));
            for index in 0..colliders {
                let handle = Handle::new(index, 1);
                physics
                    .create_assembly_bodies(
                        0,
                        handle,
                        WorldTransform {
                            position: [f64::from(index) * 4.0, 0.0, 0.0],
                            rotation: [0.0, 0.0, 0.0, 1.0],
                        },
                        &[AssemblyBody {
                            node: 0,
                            translation: Vec3::ZERO,
                            rotation: Quat::IDENTITY,
                            kind: BodyKind::Dynamic,
                            colliders: vec![collider.clone()],
                            desc: BodyDesc::undeclared(2),
                        }],
                        &[],
                        CollisionGroups::from_masks(u32::MAX, u32::MAX),
                        0.0,
                        false,
                    )
                    .expect("assembly");
                refit.attach(handle, Arc::clone(&rest));
            }
            let fields = [0x0B21, 0x1B21].map(|seed| {
                let mut store = DeformStore::new(DeformSettings {
                    enabled: true,
                    max_bytes: usize::MAX,
                    max_assembly_bytes: usize::MAX,
                    max_deformed: usize::MAX,
                    max_residuals: 0,
                    elastic_release_s: 5.0,
                    shown: false,
                    record: false,
                    tear: false,
                    tear_max_share: 1.0,
                });
                let mut rng = DetRng::from_state(seed);
                for index in 0..colliders {
                    let handle = Handle::new(index, 1);
                    store.declare(handle, Arc::clone(&definition), Clock::Simulation);
                    for seq in 1..=impacts {
                        store.queue(handle, impact(seq, &mut rng));
                    }
                }
                store.step(Clock::Simulation, 0.05, None, &Serial);
                store
            });
            let mut sheets = Self {
                fields,
                turn: 0,
                physics,
                refit,
                colliders,
            };
            sheets.tick(None);
            sheets
        }

        /// Un tick : l'autre champ, et toutes les formes a refaire, decoupees sur les workers de `jobs`.
        pub fn tick(&mut self, jobs: Option<&JobSystem>) -> RefitReport {
            self.turn ^= 1;
            for index in 0..self.colliders {
                self.refit
                    .request(Handle::new(index, 1), RefitColliders::ALL);
            }
            self.refit
                .step(&mut self.fields[self.turn], &mut self.physics, jobs)
        }

        /// Convexes de toutes les formes refaites.
        #[must_use]
        pub fn pieces(&self) -> usize {
            (0..self.colliders)
                .filter_map(|index| self.refit.shapes(Handle::new(index, 1)))
                .flatten()
                .map(ax_physics::PreparedBody::len)
                .sum()
        }
    }

    fn region(res: [u8; 3]) -> RegionDef {
        let nodes: u32 = res.iter().map(|r| u32::from(*r)).product();
        let desc = DeformRegionDesc {
            name_hash: 0,
            root_node: 0,
            part: 0,
            res,
            flags: 0,
            obb_center: [0.0; 3],
            obb_half: HALF,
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
        let sheet = DeformMaterial {
            dent: DentMaterial {
                hardness_pressure: 3.0e6,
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
        RegionDef::new(&desc, &sheet, &vec![0; (nodes as usize).div_ceil(8)]).expect("region")
    }

    fn impact(seq: u32, rng: &mut DetRng) -> QuantizedImpact {
        let compact = |v: f32| v.to_bits() >> 8;
        let mut within = |half: f32| ((rng.next_f32() * 2.0 - 1.0) * half * 1024.0) as i32;
        QuantizedImpact::from_codes(ImpactCodes {
            seq,
            region: 0,
            flags: 0,
            author: 0,
            point: [within(0.6), 51, within(0.5)],
            // L'octaedre de +Y.
            normal: [0, 32_767],
            shear: 0,
            tangent: [0, 0],
            deform_energy: compact(40_000.0),
            stress: compact(4.0e9),
            indenter_radius: compact(0.15),
            contact_area: compact(0.4),
        })
        .expect("impact admis")
    }

    /// Mesure un tick qui refait `colliders` toles, decoupees sur les workers de `jobs` ; rend aussi leurs convexes.
    #[must_use]
    pub fn measure_refits(
        (colliders, lattice, impacts): (u32, [u8; 3], u32),
        jobs: Option<&JobSystem>,
        config: &MeasureConfig,
    ) -> (Vec<Run>, usize) {
        let mut sheets = Sheets::new(colliders, lattice, impacts);
        let runs = measure(config, || {
            black_box(sheets.tick(jobs));
        });
        (runs, sheets.pieces())
    }

    /// Les parametres d'un cas, pour la provenance.
    #[must_use]
    pub fn parameters(
        (colliders, [x, y, z], impacts): (u32, [u8; 3], u32),
        threads: usize,
    ) -> BTreeMap<String, Value> {
        [
            ("colliders_per_tick", Value::from(colliders)),
            ("impacts", Value::from(impacts)),
            ("lattice", Value::from(format!("{x}x{y}x{z}"))),
            ("threads", Value::from(threads)),
        ]
        .into_iter()
        .map(|(name, value)| (name.to_string(), value))
        .collect()
    }

    /// Cas de non-regression B-21 : un tick au plafond par defaut de refits.
    #[must_use]
    pub fn ci_case(config: &MeasureConfig) -> CiCase {
        CiCase {
            benchmark: "B-21",
            parameters: parameters(CI, 1),
            runs: measure_refits(CI, None, config).0,
        }
    }
}

/// B-24 — la persistance du champ de déformation (PARTIE 30.2, R-1722) : les octets écrits, le temps d'écriture et le temps de
/// relecture par nom (ADR-241 D2), pour des régions pleines de 16 nœuds par axe.
pub mod persistence {
    use super::{BTreeMap, CiCase, Value};
    use crate::measure::{measure, MeasureConfig};
    use crate::result::Run;
    use ax_asset::compression::{compress, NETWORK_LEVEL};
    use ax_deform::{
        Clock, DeformDefinition, DeformMaterial, DeformSettings, DeformStore, RegionDef,
    };
    use ax_det::{DentMaterial, DetRng};
    use ax_model::dm::handle::Handle;
    use ax_model::dm::integrity::DeformRegionDesc;
    use std::hint::black_box;
    use std::sync::Arc;

    /// Nombres de régions pleines mesurés.
    pub const REGIONS: [u16; 3] = [1, 8, 32];
    /// Nœuds par axe d'une région, le plus qu'une région admette.
    pub const NODES: u8 = 16;
    /// Portée d'une sauvegarde relue par nom (ADR-241 D2).
    const BY_NAME: u8 = 2;
    /// Longueur de l'en-tête d'un instantané, puis de celui d'une région (22.3).
    const HEADER: usize = 4;
    const REGION_HEADER: usize = 26;

    /// Une assembly dont toutes les régions sont pleines, et sa sauvegarde.
    pub struct Field {
        store: DeformStore,
        handle: Handle,
        saved: Vec<u8>,
        written: Vec<u8>,
    }

    impl Field {
        /// Une assembly de `regions` régions, chaque nœud marqué d'un tirage au sort d'au plus six pas par axe (plus, les cellules
        /// se retourneraient et le champ serait refusé) : bien moins compressible qu'un choc réel, qui est lisse.
        ///
        /// # Panics
        ///
        /// Si le champ construit est refusé : le cas mesurerait alors le vide.
        #[must_use]
        pub fn new(regions: u16) -> Self {
            let mut store = DeformStore::new(DeformSettings {
                enabled: true,
                max_bytes: usize::MAX,
                max_assembly_bytes: usize::MAX,
                max_deformed: usize::MAX,
                max_residuals: 4096,
                elastic_release_s: 5.0,
                tear: false,
                tear_max_share: 0.08,
                shown: false,
                record: false,
            });
            let handle = Handle::new(1, 1);
            let definition =
                DeformDefinition::new((0..regions).map(region).collect()).expect("definition");
            store.declare(handle, Arc::new(definition), Clock::Simulation);

            // Les en-têtes (résolution, pas, empreinte du nom) sont ceux que le store écrit pour des régions nulles ; seules
            // les trames changent.
            let ranks: Vec<u16> = (0..regions).collect();
            let mut blank = Vec::new();
            assert!(store.write_snapshot(handle, Some(&ranks), &mut blank));
            let mut full = blank[..HEADER].to_vec();
            let mut rng = DetRng::from_state(0x0B24);
            let mut at = HEADER;
            for _ in 0..regions {
                let header = &blank[at..at + REGION_HEADER];
                let length =
                    u32::from_le_bytes(header[14..18].try_into().expect("longueur")) as usize;
                let nodes = usize::from(NODES).pow(3);
                let raw: Vec<u8> = (0..nodes * 3)
                    .map(|_| ((rng.next_f32() * 13.0) as i8 - 6) as u8)
                    .collect();
                let frame = compress(&raw, NETWORK_LEVEL).expect("zstd");
                full.extend_from_slice(&header[..14]);
                full.extend_from_slice(&(frame.len() as u32).to_le_bytes());
                full.extend_from_slice(&header[18..]);
                full.extend_from_slice(&frame);
                at += REGION_HEADER + length;
            }
            store.apply_snapshot(handle, &full).expect("champ plein");

            let mut field = Self {
                store,
                handle,
                saved: Vec::new(),
                written: Vec::new(),
            };
            field.write();
            field.saved.clone_from(&field.written);
            field.saved[1] = BY_NAME;
            field
        }

        /// Écrit la sauvegarde : la file d'abord (ADR-241 D5), le champ ensuite.
        pub fn write(&mut self) -> usize {
            self.written.clear();
            self.store.flush(self.handle);
            assert!(self
                .store
                .write_snapshot(self.handle, None, &mut self.written));
            black_box(&self.written).len()
        }

        /// Relit la sauvegarde par nom.
        ///
        /// # Panics
        ///
        /// Si elle ne se relit pas exactement.
        pub fn restore(&mut self) {
            let report = self
                .store
                .restore_snapshot(self.handle, &self.saved)
                .expect("sauvegarde lisible");
            assert!(report.exact(), "{report:?}");
        }

        /// Les octets de la sauvegarde.
        #[must_use]
        pub fn bytes(&self) -> usize {
            self.saved.len()
        }

        /// Les nœuds marqués de la région `rank`.
        #[must_use]
        pub fn marked_nodes(&self, rank: u16) -> usize {
            self.store
                .plastic(self.handle, rank)
                .map_or(0, |nodes| nodes.iter().filter(|n| **n != [0; 3]).count())
        }
    }

    fn region(rank: u16) -> RegionDef {
        let nodes = u32::from(NODES).pow(3);
        let desc = DeformRegionDesc {
            name_hash: u64::from(rank) + 1,
            root_node: 0,
            part: 0,
            res: [NODES; 3],
            flags: 0,
            obb_center: [0.0; 3],
            obb_half: [0.8; 3],
            obb_rot: [0.0, 0.0, 0.0, 1.0],
            thickness: 0.001,
            max_disp: 0.3,
            anchor_mask_offset: 0,
            node_count: nodes,
            hull_binding_offset: 0,
            hull_binding_count: 0,
            material: 0,
            _pad: 0,
        };
        let steel = DeformMaterial {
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
        RegionDef::new(&desc, &steel, &vec![0; (nodes as usize).div_ceil(8)]).expect("region saine")
    }

    /// Mesure l'écriture de la sauvegarde.
    #[must_use]
    pub fn measure_write(regions: u16, config: &MeasureConfig) -> (Vec<Run>, usize) {
        let mut field = Field::new(regions);
        let runs = measure(config, || {
            black_box(field.write());
        });
        (runs, field.bytes())
    }

    /// Mesure sa relecture par nom.
    #[must_use]
    pub fn measure_restore(regions: u16, config: &MeasureConfig) -> (Vec<Run>, usize) {
        let mut field = Field::new(regions);
        let runs = measure(config, || field.restore());
        (runs, field.bytes())
    }

    /// Les paramètres d'un cas, pour la provenance.
    #[must_use]
    pub fn parameters(regions: u16, operation: &str, bytes: usize) -> BTreeMap<String, Value> {
        [
            ("regions", Value::from(regions)),
            ("lattice", Value::from(format!("{NODES}x{NODES}x{NODES}"))),
            ("operation", Value::from(operation)),
            ("bytes", Value::from(bytes)),
        ]
        .into_iter()
        .map(|(name, value)| (name.to_string(), value))
        .collect()
    }

    /// Cas de non-régression B-24 : la relecture de huit régions pleines.
    #[must_use]
    pub fn ci_case(config: &MeasureConfig) -> CiCase {
        let (runs, bytes) = measure_restore(REGIONS[1], config);
        CiCase {
            benchmark: "B-24",
            parameters: parameters(REGIONS[1], "restore", bytes),
            runs,
        }
    }
}

#[cfg(test)]
mod tests {
    use crate::measure::MeasureConfig;

    // B-24 : les régions sont bien pleines, les octets croissent avec elles, et la relecture rend le champ — sinon le cas
    // chronométrerait un champ nul.
    #[test]
    fn b24_la_sauvegarde_porte_des_regions_pleines_et_se_relit() {
        let mut one = super::persistence::Field::new(1);
        let mut eight = super::persistence::Field::new(8);
        let nodes = usize::from(super::persistence::NODES).pow(3);
        for rank in 0..8 {
            let marked = eight.marked_nodes(rank);
            assert!(marked > nodes * 9 / 10, "région {rank} : {marked} nœuds");
        }
        assert!(eight.bytes() > 7 * one.bytes());
        one.restore();
        eight.restore();
        assert!(one.marked_nodes(0) > nodes * 9 / 10);
        assert_eq!(one.write(), one.bytes());
        assert_eq!(eight.write(), eight.bytes());
    }

    // Le cas mesure bien des refits, et tous : sinon B-21 chronometrerait le vide.
    #[test]
    fn b21_chaque_tick_refait_toutes_les_toles() {
        let mut sheets = super::refit::Sheets::new(3, [13, 2, 11], 4);
        for _ in 0..4 {
            let report = sheets.tick(None);
            assert_eq!((report.applied, report.failed, report.pending), (3, 0, 0));
        }
        assert!(sheets.pieces() > 6);
    }

    // Une configuration minuscule : juste de quoi verifier que les cas
    // s'executent et produisent des echantillons, sans tenir une seconde.
    fn tiny() -> MeasureConfig {
        MeasureConfig {
            warmup: std::time::Duration::ZERO,
            runs: 2,
            run_duration: std::time::Duration::ZERO,
            max_samples_per_run: 4,
        }
    }

    #[test]
    fn t_scene_ci_case_runs() {
        let case = super::scene::ci_case(&tiny());
        assert_eq!(case.benchmark, "B-02");
        assert!(case.runs.iter().all(|r| !r.samples_ns.is_empty()));
    }

    #[test]
    fn t_asset_ci_case_runs() {
        let case = super::asset::ci_case(&tiny());
        assert_eq!(case.benchmark, "B-09");
        assert!(case.runs.iter().all(|r| !r.samples_ns.is_empty()));
    }

    #[test]
    fn t_impacts_ci_case_runs() {
        let case = super::impacts::ci_case(&tiny());
        assert_eq!(case.benchmark, "B-18");
        assert!(case.runs.iter().all(|r| !r.samples_ns.is_empty()));
    }

    #[test]
    fn b19_les_impacts_mesures_marquent_le_champ() {
        let case = super::deformation::ci_case(&tiny());
        assert_eq!(case.benchmark, "B-19");
        assert!(case.runs.iter().all(|r| !r.samples_ns.is_empty()));
        let mut crash = super::deformation::Crash::new(3, 8, ax_deform::DeformLevel::Ultra);
        for _ in 0..2 {
            let report = crash.tick(&ax_deform::Serial);
            assert_eq!((report.assemblies, report.impacts), (3, 24));
        }
        assert_eq!(crash.marked(), 3);
    }

    #[test]
    fn b04_les_vehicules_mesures_roulent_et_restent_simules() {
        let mut fleet = super::vehicles::Fleet::new(14);
        let avant: Vec<[f64; 3]> = fleet.states().iter().map(|s| s.position).collect();
        for _ in 0..10 {
            fleet.tick();
        }
        assert_eq!(fleet.states().len(), 14);
        for (etat, avant) in fleet.states().iter().zip(avant) {
            assert_eq!(
                etat.flags & ax_model::dm::physics::body_state_flags::SLEEPING,
                0,
                "un véhicule mesuré dort : {etat:?}"
            );
            let chemin = (etat.position[0] - avant[0]).hypot(etat.position[2] - avant[2]);
            assert!(chemin > 0.5, "il ne roule pas : {chemin}");
            assert!(
                (1.4..2.5).contains(&etat.position[1]),
                "hors du sol : {etat:?}"
            );
        }
    }
}

/// B-08 — surcoût de l'instrumentation : l'allocateur compteur (R-501, ADR-133 D2).
///
/// Les mêmes charges tournent sous l'allocateur du système et sous
/// [`ax_mem::CountingAllocator`] installé comme allocateur global — deux binaires,
/// `bench-alloc-system` et `bench-alloc-counted` —, et R-501 juge l'écart sur la
/// charge représentative : un monde physique.
pub mod memory {
    use super::{BTreeMap, CiCase, Value};
    use crate::measure::{measure, MeasureConfig};
    use ax_math::{Quat, Vec3};
    use ax_model::dm::geometry::WorldTransform;
    use ax_physics::{BodyCollider, BodyKind, ContactMaterial, Handle, Shape, SimDriver};
    use std::hint::black_box;

    /// Petites allocations par échantillon : le coût par opération, au pire.
    pub const SMALL_ALLOCATIONS: usize = 10_000;

    /// Threads de la charge concurrente.
    pub const THREADS: usize = 4;
    /// Allocations par thread de la charge concurrente.
    pub const PER_THREAD: usize = 5_000;

    /// Corps de la charge physique.
    pub const BODIES: u32 = 200;
    /// Ticks de la charge physique, à 20 Hz.
    pub const TICKS: u32 = 20;

    /// Dix mille blocs de 64 octets, alloués puis rendus.
    pub fn small_allocations() {
        for _ in 0..SMALL_ALLOCATIONS {
            black_box(Box::new([0u8; 64]));
        }
    }

    /// Quatre threads qui allouent et rendent en même temps : la contention des compteurs.
    pub fn threaded_allocations() {
        std::thread::scope(|threads| {
            for _ in 0..THREADS {
                threads.spawn(|| {
                    for i in 0..PER_THREAD {
                        black_box(vec![0u8; 256 + i % 64]);
                    }
                });
            }
        });
    }

    /// Un monde physique : un plancher, deux cents boîtes qui tombent et s'entassent,
    /// vingt ticks — construction du monde comprise.
    pub fn physics_ticks() {
        let mut driver = physics_world();
        physics_steps(&mut driver);
        black_box(driver.collect_states());
    }

    /// Le monde de [`physics_ticks`] : le plancher et les deux cents boîtes, avant le premier pas.
    #[must_use]
    pub fn physics_world() -> SimDriver {
        let mut driver = SimDriver::new();
        driver.set_world_tile(
            0,
            [0, 0, 0],
            &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
            ContactMaterial::default(),
        );
        for index in 0..BODIES {
            let x = 1.0 + f64::from(index % 10) * 1.5;
            let z = 1.0 + f64::from((index / 10) % 10) * 1.5;
            let y = 2.0 + f64::from(index / 100) * 1.5;
            driver.create_assembly(
                0,
                Handle::new(index + 1, 1),
                WorldTransform {
                    position: [x, y, z],
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                BodyKind::Dynamic,
                &[BodyCollider {
                    shape: Shape::Cuboid {
                        half_extents: [0.5, 0.5, 0.5],
                    },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            );
        }
        driver
    }

    /// Les vingt ticks de [`physics_ticks`], à 20 Hz.
    pub fn physics_steps(driver: &mut SimDriver) {
        for _ in 0..TICKS {
            driver.advance_all(1.0 / 20.0);
        }
    }

    /// Les trois cas de B-08 sous l'allocateur `allocator` (`system` ou `counted`).
    #[must_use]
    pub fn ci_cases(config: &MeasureConfig, allocator: &str) -> Vec<CiCase> {
        let workloads: [(&str, fn()); 3] = [
            ("small_allocations", small_allocations),
            ("threaded_allocations", threaded_allocations),
            ("physics_ticks", physics_ticks),
        ];
        workloads
            .iter()
            .map(|(name, routine)| {
                let mut parameters = BTreeMap::new();
                parameters.insert("workload".to_string(), Value::from(*name));
                parameters.insert("allocator".to_string(), Value::from(allocator));
                parameters.insert(
                    "variant".to_string(),
                    Value::from(format!("{name}-{allocator}")),
                );
                CiCase {
                    benchmark: "B-08",
                    parameters,
                    runs: measure(config, routine),
                }
            })
            .collect()
    }
}

/// B-04 — véhicules : temps d'un tick de simulation selon le nombre de véhicules qui roulent (PARTIE 30.2).
///
/// Des berlines à moteur, boîte automatique et quatre roues sur un sol de tuiles, chacune conduite en rond à
/// 3 m/s par un conducteur : ce qu'un tick coûte, gestion d'activité et sortie des états comprises, sans le
/// pont JNI ni Minecraft (B-16 mesure ceux-là).
pub mod vehicles {
    use crate::measure::{measure, MeasureConfig};
    use crate::result::Run;
    use ax_math::{DVec3, Quat, Vec3};
    use ax_model::dm::geometry::WorldTransform;
    use ax_model::dm::physics::BodyState;
    use ax_model::dm::scene::NONE_U16;
    use ax_model::dm::vehicle::{
        transmission_kind, vehicle_flags, wheel_flags, AeroDesc, AssistDesc, BrakesDesc,
        DifferentialDesc, EnergyDesc, EngineDesc, SteeringDesc, SuspensionDesc, TireCurve,
        TransmissionDesc, VehicleDesc, VehicleInput, WheelDesc,
    };
    use ax_physics::{
        BodyCollider, BodyKind, CollisionGroups, ContactMaterial, Handle, Shape, SimDriver,
        WheelMount,
    };
    use std::hint::black_box;

    /// Les nombres de véhicules mesurés : le passage à l'échelle, jusqu'à deux au-delà de T-329.
    pub const COUNTS: [u32; 5] = [1, 8, 32, 100, 128];
    /// Ticks serveur par échantillon : 5 s de jeu.
    pub const TICKS_PER_SAMPLE: u32 = 100;
    /// Ticks joués avant la première mesure : les véhicules posent leurs roues et prennent leur allure.
    const SETTLE_TICKS: u32 = 200;
    const PER_ROW: u32 = 12;
    const SPACING: f64 = 16.0;
    const HALF: [f32; 3] = [0.9, 0.2, 2.0];
    const MASS: f32 = 1200.0;
    const RADIUS: f32 = 0.45;
    const REST: f32 = 0.5;

    fn wheel(flags: u16) -> WheelDesc {
        let curve = TireCurve {
            peak_slip: 0.12,
            peak_value: 1.0,
            tail_slip: 0.5,
            tail_value: 0.75,
        };
        WheelDesc {
            node: 0,
            flags,
            axle: NONE_U16,
            radius: RADIUS,
            width: 0.24,
            mass: 20.0,
            suspension: SuspensionDesc {
                rest_length: REST,
                max_travel: 0.3,
                stiffness: 30.0,
                damping_compression: 2.3,
                damping_rebound: 2.8,
                max_force: 60_000.0,
                anti_roll: 0.0,
            },
            mu_long: 1.0,
            mu_lat: 1.0,
            long: curve,
            lat: curve,
            wear_rate: 0.0,
            wear_grip_loss: 0.4,
            wet_grip: 1.0,
        }
    }

    fn sedan() -> VehicleDesc {
        let front = wheel_flags::STEERED;
        let rear = wheel_flags::DRIVEN | wheel_flags::HANDBRAKE;
        VehicleDesc {
            flags: vehicle_flags::POWERTRAIN,
            energy: EnergyDesc::NONE,
            motors: Vec::new(),
            generator: None,
            thrusters: Vec::new(),
            balance: None,
            rail: None,
            legs: None,
            foils: Vec::new(),
            envelopes: Vec::new(),
            thermals: Vec::new(),
            wake: None,
            engine: EngineDesc {
                idle_rpm: 800.0,
                max_rpm: 7000.0,
                inertia: 0.3,
                braking_torque: 25.0,
                starter_time: 0.0,
            },
            transmission: TransmissionDesc {
                kind: transmission_kind::AUTOMATIC,
                final_drive: 3.7,
                shift_time: 0.25,
                auto_shift_up_rpm: 6200.0,
                auto_shift_down_rpm: 2200.0,
                efficiency: 0.92,
            },
            differential: DifferentialDesc {
                kind: 0,
                front_rear_split: 0.0,
                lock: 0.0,
            },
            steering: SteeringDesc {
                max_angle: 0.61,
                speed: 3.0,
                return_speed: 4.0,
                speed_sensitivity: 0.6,
                ackermann: 1.0,
            },
            brakes: BrakesDesc {
                max_torque_front: 3000.0,
                max_torque_rear: 1800.0,
                handbrake_torque: 4000.0,
                abs_slip_threshold: 0.15,
            },
            aero: AeroDesc {
                drag_coefficient: 0.0,
                frontal_area: 0.0,
                downforce_front: 0.0,
                downforce_rear: 0.0,
            },
            assists: AssistDesc {
                traction_slip_threshold: 0.2,
                stability_yaw_tolerance: 0.15,
            },
            wheels: vec![wheel(front), wheel(front), wheel(rear), wheel(rear)],
            torque_curve: vec![
                [0.0, 0.0],
                [1000.0, 180.0],
                [3000.0, 260.0],
                [5500.0, 240.0],
                [7000.0, 180.0],
            ],
            gears: vec![-3.2, 0.0, 3.5, 2.1, 1.4, 1.0, 0.8],
            surfaces: Vec::new(),
        }
    }

    /// Une flotte qui roule.
    pub struct Fleet {
        driver: SimDriver,
        states: Vec<BodyState>,
    }

    impl Fleet {
        /// Pose `count` véhicules sur un sol de tuiles et les laisse prendre leur allure.
        #[must_use]
        pub fn new(count: u32) -> Self {
            let mut driver = SimDriver::new();
            // Un sol de 224 blocs de côté, une tuile par section comme au jeu.
            for x in -7..7 {
                for z in -7..7 {
                    driver.set_world_tile(
                        0,
                        [x, 0, z],
                        &[[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]],
                        ContactMaterial::default(),
                    );
                }
            }
            let [hx, hy, hz] = HALF;
            let mounts: Vec<WheelMount> = [(-0.8, -1.4), (0.8, -1.4), (-0.8, 1.4), (0.8, 1.4)]
                .iter()
                .map(|&(x, z)| WheelMount {
                    body: 0,
                    center: Vec3::new(x, -REST, z),
                })
                .collect();
            for rank in 0..count {
                let handle = Handle::new(rank + 1, 1);
                let x = (f64::from(rank % PER_ROW) - 5.5) * SPACING;
                let z = (f64::from(rank / PER_ROW) - 5.0) * SPACING;
                let chassis = driver
                    .create_assembly(
                        0,
                        handle,
                        WorldTransform {
                            position: [x, 1.95, z],
                            rotation: [0.0, 0.0, 0.0, 1.0],
                        },
                        BodyKind::Dynamic,
                        &[BodyCollider {
                            shape: Shape::Cuboid { half_extents: HALF },
                            density: MASS / (8.0 * hx * hy * hz),
                            material: ContactMaterial::default(),
                            translation: Vec3::ZERO,
                            rotation: Quat::IDENTITY,
                        }],
                    )
                    .expect("châssis");
                driver.attach_vehicle(
                    0,
                    handle,
                    &[chassis],
                    sedan(),
                    &mounts,
                    &[],
                    &[],
                    CollisionGroups::ALL,
                );
            }
            let mut fleet = Self {
                states: driver.collect_states(),
                driver,
            };
            for _ in 0..SETTLE_TICKS {
                fleet.tick();
            }
            fleet
        }

        /// Les états des véhicules après le dernier tick.
        #[must_use]
        pub fn states(&self) -> &[BodyState] {
            &self.states
        }

        /// Un tick du serveur : entrées des conducteurs, gestion d'activité, pas, états et événements.
        pub fn tick(&mut self) {
            for state in &self.states {
                let speed = Vec3::from_array(state.lin_vel).length();
                let input = VehicleInput {
                    throttle: if speed < 3.0 { 0.4 } else { 0.0 },
                    steer: 1.0,
                    ..VehicleInput::NONE
                };
                // ADR-207 D1 : chaque véhicule reçoit son entrée dans le monde de sa grappe.
                let cluster = self.driver.assembly_cluster(state.handle);
                if let Some(world) = cluster.and_then(|key| self.driver.cluster_world_mut(key)) {
                    world.set_vehicle_input(state.handle, &input, true);
                }
            }
            self.driver.begin_tick();
            self.driver.set_observers(0, &[DVec3::ZERO]);
            black_box(self.driver.manage_activity());
            self.driver.advance_all(1.0 / 20.0);
            self.states = self.driver.collect_states();
            black_box(self.driver.drain_events());
        }

        /// Un échantillon : [`TICKS_PER_SAMPLE`] ticks.
        pub fn sample(&mut self) {
            for _ in 0..TICKS_PER_SAMPLE {
                self.tick();
            }
        }
    }

    /// Mesure une flotte de `count` véhicules.
    #[must_use]
    pub fn measure_count(count: u32, config: &MeasureConfig) -> Vec<Run> {
        let mut fleet = Fleet::new(count);
        measure(config, || fleet.sample())
    }
}
