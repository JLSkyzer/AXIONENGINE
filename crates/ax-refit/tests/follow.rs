//! Ce qui est monté sur la tôle la suit (CAP-124, ADR-242) : un champ, des nodes, et ce que leur décalage change. T-1485,
//! T-1487 à T-1489.

use ax_deform::surface::Anchorage;
use ax_deform::{
    Clock, DeformDefinition, DeformMaterial, DeformSettings, DeformStore, RegionDef, RuptureCause,
    Serial,
};
use ax_det::{DentMaterial, ImpactCodes, QuantizedImpact};
use ax_math::{Quat, Vec3};
use ax_model::dm::follow::follow_flags;
use ax_model::dm::handle::Handle;
use ax_model::dm::integrity::{region_flags, DeformRegionDesc};
use ax_physics::{FollowShift, SimDriver};
use ax_refit::{
    FollowEffects, FollowLimits, FollowNode, FollowRest, FollowSink, FollowStore, RefitLimits,
    RefitStore,
};
use std::sync::Arc;

const TICK: f32 = 0.05;
/// Le capot : 1,6 × 0,1 × 1,4.
const HALF: [f32; 3] = [0.8, 0.05, 0.7];
const CAR: Handle = Handle::new(1, 1);

/// Une tôle : la dureté apparente d'une carrosserie, pas celle de l'acier plein.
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

fn region(flags: u8) -> RegionDef {
    let res = [13u8, 2, 11];
    let nodes: u32 = res.iter().map(|r| u32::from(*r)).product();
    let desc = DeformRegionDesc {
        name_hash: 1,
        root_node: 0,
        part: 2,
        res,
        flags,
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
    RegionDef::new(&desc, &SHEET, &vec![0; (nodes as usize).div_ceil(8)]).expect("région saine")
}

fn hit(seq: u32, region: u16, [x, y, z]: [f32; 3], energy: f32, stress: f32) -> QuantizedImpact {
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
        stress: compact(stress),
        indenter_radius: compact(0.15),
        contact_area: compact(0.4),
    })
    .expect("impact admis")
}

fn node(rest: [f32; 3], regions: Vec<u16>) -> FollowNode {
    FollowNode {
        node: 7,
        rest: Vec3::from_array(rest),
        part_translation: Vec3::ZERO,
        part_rotation: Quat::IDENTITY,
        regions,
    }
}

/// Un monde qui note ce qu'on lui pose.
#[derive(Default)]
struct Recorder {
    calls: Vec<(Handle, FollowShift)>,
}

impl FollowSink for Recorder {
    fn apply_vehicle_follow(&mut self, handle: Handle, shift: &FollowShift) -> Option<bool> {
        self.calls.push((handle, shift.clone()));
        Some(true)
    }
}

struct Scene {
    fields: DeformStore,
    physics: SimDriver,
    refit: RefitStore,
    follow: FollowStore,
    seq: u32,
    /// La contrainte de pointe des chocs : au-dessus de la rupture de la tôle (4e8 Pa) ils la rompent, en dessous ils la creusent seulement.
    stress: f32,
}

impl Scene {
    fn new(flags: u8, tear: bool, limits: FollowLimits, rest: FollowRest) -> Self {
        Self::regions(1, flags, tear, limits, rest)
    }

    /// `count` régions identiques, à la même place : le rang seul les distingue.
    fn regions(
        count: usize,
        flags: u8,
        tear: bool,
        limits: FollowLimits,
        rest: FollowRest,
    ) -> Self {
        let mut fields = DeformStore::new(DeformSettings {
            enabled: true,
            max_bytes: 64 << 20,
            max_assembly_bytes: 64 << 20,
            max_deformed: 256,
            max_residuals: 0,
            elastic_release_s: 5.0,
            shown: false,
            record: false,
            tear,
            tear_max_share: 0.0,
        });
        let definition =
            DeformDefinition::new((0..count).map(|_| region(flags)).collect()).expect("capot");
        fields.declare(CAR, Arc::new(definition), Clock::Simulation);
        let mut follow = FollowStore::new(limits);
        follow.attach(CAR, Arc::new(rest));
        Self {
            fields,
            physics: SimDriver::new(),
            refit: RefitStore::new(RefitLimits::default()),
            follow,
            seq: 0,
            stress: 4.0e9,
        }
    }

    /// Des chocs qui creusent sans rompre.
    fn soft(mut self) -> Self {
        self.stress = 3.5e8;
        self
    }

    fn plain(rest: FollowRest) -> Self {
        Self::new(0, false, FollowLimits::default(), rest)
    }

    fn strike(&mut self, x: f32, z: f32, energy: f32) {
        self.strike_in(0, x, z, energy);
    }

    /// Un choc sur la région de rang `region`.
    fn strike_in(&mut self, region: u16, x: f32, z: f32, energy: f32) {
        self.seq += 1;
        let impact = hit(self.seq, region, [x, HALF[1], z], energy, self.stress);
        assert!(self.fields.queue(CAR, impact));
        self.fields.step(Clock::Simulation, TICK, None, &Serial);
    }

    /// Un pas du refit, puis celui de ce qui suit, que `sink` reçoit à la place du monde physique.
    fn step_into(&mut self, sink: &mut Recorder) -> ax_refit::FollowReport {
        self.refit.step(&mut self.fields, &mut self.physics, None);
        self.follow.step(&mut self.fields, self.refit.moved(), sink)
    }

    /// Un pas du refit, puis celui de ce qui suit : l'ordre de l'étape 12.
    fn step(&mut self) -> ax_refit::FollowReport {
        self.refit.step(&mut self.fields, &mut self.physics, None);
        self.follow
            .step(&mut self.fields, self.refit.moved(), &mut self.physics)
    }

    /// Le déplacement plastique que le champ donne au point `p`, lu sans passer par ce qui suit.
    fn field_at(&self, p: [f32; 3]) -> [f32; 3] {
        let definition = self.fields.definition(CAR).expect("régions");
        let region = &definition.regions()[0];
        let plastic = self.fields.plastic(CAR, 0).expect("région");
        Anchorage::find(region.lattice(), p).plastic(region, &plastic)
    }
}

fn one(rest: [f32; 3], effects: FollowEffects) -> FollowRest {
    FollowRest {
        nodes: vec![node(rest, vec![0])],
        effects,
    }
}

fn wheel(flags: u16) -> FollowEffects {
    FollowEffects {
        flags,
        wheels: vec![Some(0)],
        ..FollowEffects::default()
    }
}

/// T-1485 — un node qui suit la tôle se décale de ce que le champ plastique donne à son point de repos : ni plus, ni moins ; et
/// rien ne bouge avant le premier choc.
#[test]
fn t1485_le_decalage_est_le_deplacement_du_champ() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::plain(one(rest, FollowEffects::default()));
    let first = scene.step();
    assert_eq!(first.changed, 0, "un champ nul ne change rien");
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_eq!((reading.version, reading.offsets[0]), (0, Vec3::ZERO));
    assert_eq!(reading.nodes[0].node, 7);

    scene.strike(0.2, 0.1, 60_000.0);
    assert_eq!(scene.step().changed, 1);
    let expected = scene.field_at(rest);
    assert!(expected[1] < -0.03, "le choc creuse : {expected:?}");
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_eq!(reading.offsets[0].to_array(), expected);
    assert_eq!(reading.version, 1);
    assert_eq!(reading.drag_scale, 1.0, "sans drapeau, aucune traînée");

    // Un pas de plus sans rien de nouveau : la version ne bouge pas, Java n'a rien à relire.
    assert_eq!(scene.step().changed, 0);
    assert_eq!(scene.follow.reading(CAR).expect("suivi").version, 1);
}

/// T-1485 — un node à l'écart du choc bouge moins qu'un node dessous ; un point hors de la boîte prend le bord comme un sommet ;
/// un node qu'aucune région ne porte reste où il est.
#[test]
fn t1485_le_voisinage_et_le_bord() {
    let mut scene = Scene::plain(FollowRest {
        nodes: vec![
            node([0.2, HALF[1], 0.1], vec![0]),
            node([-0.6, HALF[1], -0.5], vec![0]),
            node([0.2, HALF[1] + 1.0, 0.1], vec![0]),
            node([0.2, HALF[1], 0.1], Vec::new()),
            node([0.2, HALF[1], 0.1], vec![1, 9]),
        ],
        effects: FollowEffects::default(),
    });
    scene.strike(0.2, 0.1, 60_000.0);
    scene.step();
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert!(reading.offsets[0].length() > reading.offsets[1].length() * 2.0);
    assert_eq!(
        reading.offsets[2].to_array(),
        scene.field_at([0.2, HALF[1] + 1.0, 0.1]),
        "hors de la boîte, le bord"
    );
    assert_eq!(
        reading.offsets[3],
        Vec3::ZERO,
        "sans région, il ne bouge pas"
    );
    assert_eq!(
        reading.offsets[4],
        Vec3::ZERO,
        "une région que la definition n'a pas ne le porte pas"
    );
}

/// T-1485 — deux régions à égale distance : la première l'emporte, la lecture ne dépend d'aucun autre ordre.
#[test]
fn t1485_a_egalite_la_premiere_region_l_emporte() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::regions(
        2,
        0,
        false,
        FollowLimits::default(),
        FollowRest {
            nodes: vec![node(rest, vec![0, 1]), node(rest, vec![1, 0])],
            effects: FollowEffects::default(),
        },
    );
    scene.strike_in(1, 0.2, 0.1, 60_000.0);
    scene.step();
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_eq!(
        reading.offsets[0],
        Vec3::ZERO,
        "la région 0, intacte, passe la première"
    );
    assert!(
        reading.offsets[1].length() > 0.03,
        "{:?}",
        reading.offsets[1]
    );
}

/// T-1485 — la rotation de la pièce porte le décalage dans le repère du corps : une tôle tournée d'un quart de tour autour de z
/// rend le déplacement de sa grille tourné d'autant ; son origine, ôtée au point de repos, le laisse où il est.
#[test]
fn t1485_le_decalage_est_dans_le_repere_du_corps() {
    let turn = Quat::from_rotation_z(std::f32::consts::FRAC_PI_2);
    let mut flat = Scene::plain(one([0.2, HALF[1], 0.1], FollowEffects::default()));
    let mut turned = Scene::plain(FollowRest {
        nodes: vec![FollowNode {
            node: 7,
            // Le point du corps qui tombe, dans la part, en (0,2, 0,05, 0,1) : la rotation inverse de la part l'y ramène.
            rest: turn * Vec3::new(0.2, HALF[1], 0.1),
            part_translation: Vec3::ZERO,
            part_rotation: turn,
            regions: vec![0],
        }],
        effects: FollowEffects::default(),
    });
    // La même tôle, dont l'origine est à (1, 0,5, −0,4) dans le corps : le point de repos du corps y est décalé d'autant.
    let origin = Vec3::new(1.0, 0.5, -0.4);
    let mut shifted = Scene::plain(FollowRest {
        nodes: vec![FollowNode {
            node: 7,
            rest: origin + Vec3::new(0.2, HALF[1], 0.1),
            part_translation: origin,
            part_rotation: Quat::IDENTITY,
            regions: vec![0],
        }],
        effects: FollowEffects::default(),
    });
    for scene in [&mut flat, &mut turned, &mut shifted] {
        scene.strike(0.2, 0.1, 60_000.0);
        scene.step();
    }
    let a = flat.follow.reading(CAR).expect("suivi").offsets[0];
    let b = turned.follow.reading(CAR).expect("suivi").offsets[0];
    let c = shifted.follow.reading(CAR).expect("suivi").offsets[0];
    assert!(a.length() > 0.03, "{a:?}");
    assert!((turn * a - b).length() < 1.0e-5, "{a:?} tourné ≠ {b:?}");
    assert!((a - c).length() < 1.0e-6, "{a:?} déplacé ≠ {c:?}");
}

/// T-1487 — une roue dont l'ancrage a bougé de plus que `vehicle.max_suspension_misalignment` se grippe ; en deçà, elle roule ;
/// sans le drapeau `WHEELS`, jamais (R-1053, T-961).
#[test]
fn t1487_la_roue_se_grippe_au_dela_du_desalignement_tolere() {
    let rest = [0.2, HALF[1], 0.1];
    // Un choc qui creuse la tôle sans la rompre : la rupture grippe aussi, et brouillerait ce que ce test mesure.
    let energy = 300_000.0;
    let mut probe = Scene::plain(one(rest, FollowEffects::default())).soft();
    probe.strike(0.2, 0.1, energy);
    probe.step();
    let reading = probe.follow.reading(CAR).expect("suivi");
    assert!(reading.ruptures.is_empty(), "{:?}", reading.ruptures);
    let shift = reading.offsets[0].length();
    assert!(shift > 0.02, "{shift}");

    let play = |flags: u16, max: f32| {
        let mut scene = Scene::new(
            0,
            false,
            FollowLimits {
                max_misalignment: max,
            },
            one(rest, wheel(flags)),
        )
        .soft();
        scene.strike(0.2, 0.1, energy);
        let report = scene.step();
        (scene.follow.jammed(CAR).to_vec(), report.jammed)
    };
    assert_eq!(
        play(follow_flags::WHEELS, shift * 0.5),
        (vec![true], 1),
        "au-delà"
    );
    assert_eq!(
        play(follow_flags::WHEELS, shift * 2.0),
        (vec![false], 0),
        "en deçà"
    );
    assert_eq!(
        play(follow_flags::WHEELS, shift),
        (vec![false], 0),
        "à la limite exacte, elle roule encore"
    );
    assert_eq!(play(0, shift * 0.5), (vec![false], 0), "sans le drapeau");
    // Une roue qu'aucun node ne porte ne se grippe jamais.
    let mut orphan = Scene::plain(FollowRest {
        nodes: vec![node(rest, vec![0])],
        effects: FollowEffects {
            flags: follow_flags::WHEELS,
            wheels: vec![None],
            ..FollowEffects::default()
        },
    })
    .soft();
    orphan.strike(0.2, 0.1, energy);
    orphan.step();
    assert_eq!(orphan.follow.jammed(CAR), &[false]);
}

/// T-1487 — la rupture d'une région ne grippe que la roue que cette région porte, pas celle d'une autre.
#[test]
fn t1487_la_rupture_d_une_region_ne_grippe_que_sa_roue() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::regions(
        2,
        0,
        false,
        FollowLimits {
            max_misalignment: 100.0,
        },
        FollowRest {
            nodes: vec![node(rest, vec![0]), node(rest, vec![1])],
            effects: FollowEffects {
                flags: follow_flags::WHEELS,
                wheels: vec![Some(0), Some(1)],
                ..FollowEffects::default()
            },
        },
    );
    scene.strike_in(0, 0.2, 0.1, 60_000.0);
    let report = scene.step();
    assert_eq!(report.ruptures, 1, "{report:?}");
    assert_eq!(scene.follow.jammed(CAR), &[true, false]);
    assert_eq!(report.jammed, 1);
}

/// T-1488 — une région que la tôle a perdue est lue au pas, gardée une fois, sa version change ; la réparer l'efface ; une roue
/// qu'elle porte se grippe tant qu'elle est rompue (R-1282).
#[test]
fn t1488_les_ruptures_sont_lues_gardees_et_elaguees() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::new(
        region_flags::ALLOW_TEAR,
        true,
        FollowLimits {
            max_misalignment: 100.0,
        },
        one(rest, wheel(follow_flags::WHEELS)),
    );
    scene.strike(0.2, 0.1, 400_000.0);
    scene.strike(0.2, 0.1, 400_000.0);
    let report = scene.step();
    assert_eq!(report.ruptures, 1, "{report:?}");
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_eq!(
        reading.ruptures.len(),
        1,
        "une par région, quel que soit le nombre de signaux"
    );
    let note = reading.ruptures[0];
    assert_eq!((note.region, note.part), (0, 2));
    assert_eq!(note.cause, RuptureCause::Torn);
    assert!(note.torn > 0 && note.energy > 0.0, "{note:?}");
    let version = reading.version;
    assert!(version > 0);
    assert_eq!(
        scene.follow.jammed(CAR),
        &[true],
        "la roue de la région rompue est grippée, même sans décalage : le désalignement toléré est de 100 m"
    );

    // Rien de nouveau : ni version, ni changement.
    assert_eq!(scene.step().changed, 0);
    assert_eq!(scene.follow.reading(CAR).expect("suivi").version, version);

    // Réparée, la région ne l'est plus : la rupture s'efface, la roue roule, Java relit.
    scene.fields.repair(CAR, None, 1.0).expect("réparation");
    assert_eq!(scene.step().changed, 1);
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert!(reading.ruptures.is_empty());
    assert_ne!(reading.version, version);
    assert_eq!(scene.follow.jammed(CAR), &[false]);
}

/// T-1489 — la traînée monte avec le plastique moyen des tôles, au gain de la definition, et jamais au-delà de son plafond ;
/// sans drapeau `DRAG`, elle reste à 1 (R-1100, T-963).
#[test]
fn t1489_la_trainee_monte_avec_le_plastique_et_se_borne() {
    let rest = [0.2, HALF[1], 0.1];
    let drag = |flags: u16, gain: f32, max: f32| {
        let mut scene = Scene::plain(one(
            rest,
            FollowEffects {
                flags,
                drag_gain: gain,
                drag_max: max,
                ..FollowEffects::default()
            },
        ));
        // Intacte, regardée une fois : la traînée vaut 1, quel que soit le gain.
        scene.step();
        let mut scales = vec![scene.follow.reading(CAR).expect("suivi").drag_scale];
        for n in 0..3 {
            scene.strike(0.2 + 0.05 * n as f32, 0.1, 40_000.0);
            scene.step();
            scales.push(scene.follow.reading(CAR).expect("suivi").drag_scale);
        }
        scales
    };
    let rising = drag(follow_flags::DRAG, 2.0, 4.0);
    assert_eq!(rising[0], 1.0);
    assert!(rising.windows(2).all(|w| w[1] >= w[0]), "{rising:?}");
    assert!(rising[3] > 1.0, "{rising:?}");
    assert!(rising[3] < 1.0 + 4.0, "{rising:?}");
    let capped = drag(follow_flags::DRAG, 2.0, 0.001);
    assert_eq!(capped[3], 1.001, "le plafond borne la hausse : {capped:?}");
    let double = drag(follow_flags::DRAG, 4.0, 4.0);
    assert!(
        double[3] > rising[3],
        "le gain double la hausse : {double:?} contre {rising:?}"
    );
    assert_eq!(
        drag(0, 2.0, 4.0),
        vec![1.0; 4],
        "sans le drapeau, aucune traînée"
    );
    assert_eq!(
        drag(follow_flags::DRAG, 0.0, 4.0),
        vec![1.0; 4],
        "sans gain, aucune traînée"
    );
}

/// T-1485 — oublier une assembly ne laisse rien ; une assembly neuve est regardée une fois, champ nul ou non.
#[test]
fn t1485_attacher_et_oublier() {
    let mut scene = Scene::plain(one([0.0, HALF[1], 0.0], FollowEffects::default()));
    assert_eq!(
        (
            scene.follow.len(),
            scene.follow.is_empty(),
            scene.follow.busy()
        ),
        (1, false, true)
    );
    scene.step();
    assert!(
        !scene.follow.busy(),
        "regardée, elle ne demande plus rien tant que son champ est nul"
    );
    scene.follow.detach(CAR);
    assert!(scene.follow.is_empty());
    assert!(scene.follow.reading(CAR).is_none());
    assert_eq!(scene.follow.jammed(CAR), &[] as &[bool]);
    let none = Scene::plain(FollowRest::default());
    assert_eq!(none.follow.reading(CAR).expect("suivi").offsets.len(), 0);
}

/// T-1488 — l'énergie des signaux d'une région s'additionne d'un pas à l'autre ; la région reste une seule note.
#[test]
fn t1488_l_energie_des_signaux_successifs_s_additionne() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::new(
        region_flags::ALLOW_TEAR,
        true,
        FollowLimits::default(),
        one(rest, FollowEffects::default()),
    );
    scene.strike(0.2, 0.1, 400_000.0);
    scene.step();
    let first = scene.follow.reading(CAR).expect("suivi").ruptures[0].energy;
    scene.strike(0.2, 0.1, 400_000.0);
    scene.step();
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_eq!(reading.ruptures.len(), 1);
    assert!(
        reading.ruptures[0].energy > first * 1.5,
        "{first} puis {}",
        reading.ruptures[0].energy
    );
}

/// T-1488 — une région qui cède sans se déchirer reste une rupture tant qu'elle est abîmée.
#[test]
fn t1488_une_surcharge_sans_dechirure_reste_une_rupture() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::plain(one(rest, FollowEffects::default()));
    scene.strike(0.2, 0.1, 60_000.0);
    scene.step();
    scene.step();
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_eq!(reading.ruptures.len(), 1, "{:?}", reading.ruptures);
    assert_eq!(reading.ruptures[0].cause, RuptureCause::Overload);
    assert_eq!(reading.ruptures[0].torn, 0);
}

/// T-1718 — une région rompue le reste après une sauvegarde, et chez un client arrivé plus tard : le champ relu la dit, sans que
/// le signal de l'instant ne revienne ; la roue qu'elle porte est encore grippée. Déchirée ou surchargée.
#[test]
fn t1718_une_rupture_survit_a_l_instantane() {
    let rest = [0.2, HALF[1], 0.1];
    for (flags, tear, energy, cause) in [
        (
            region_flags::ALLOW_TEAR,
            true,
            400_000.0,
            RuptureCause::Torn,
        ),
        (0, false, 60_000.0, RuptureCause::Overload),
    ] {
        let scene = || {
            Scene::new(
                flags,
                tear,
                FollowLimits {
                    max_misalignment: 100.0,
                },
                one(rest, wheel(follow_flags::WHEELS)),
            )
        };
        let mut before = scene();
        before.strike(0.2, 0.1, energy);
        before.step();
        let told = before.follow.reading(CAR).expect("suivi").ruptures[0];
        assert_eq!(told.cause, cause);
        let mut blob = Vec::new();
        assert!(before.fields.write_snapshot(CAR, None, &mut blob));

        let mut after = scene();
        after.step();
        assert_eq!(after.follow.jammed(CAR), &[false]);
        after.fields.apply_snapshot(CAR, &blob).expect("relu");
        let report = after.step();
        assert_eq!(
            report.ruptures, 0,
            "aucun signal : c'est le champ qui le dit"
        );
        let reading = after.follow.reading(CAR).expect("suivi");
        assert_eq!(reading.ruptures.len(), 1, "{cause:?}");
        let note = reading.ruptures[0];
        assert_eq!(
            (note.region, note.part, note.cause, note.torn),
            (told.region, told.part, told.cause, told.torn)
        );
        assert_eq!(after.follow.jammed(CAR), &[true], "{cause:?}");

        // Réparée, elle ne l'est plus, et l'instantané d'après ne le dit plus.
        after.fields.repair(CAR, None, 1.0).expect("réparation");
        after.step();
        assert_eq!(after.follow.jammed(CAR), &[false]);
        assert!(after
            .follow
            .reading(CAR)
            .expect("suivi")
            .ruptures
            .is_empty());
    }
}

/// T-1719 — les corps d'une assembly dont le champ reste tenu sont refaits : ce que la tôle change à la conduite se repose sur les
/// neufs, sans qu'aucun décalage n'ait changé ni que Java ait à relire.
#[test]
fn t1719_des_corps_refaits_reprennent_le_decalage() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::plain(one(rest, wheel(follow_flags::WHEELS))).soft();
    let mut sink = Recorder::default();
    scene.strike(0.2, 0.1, 60_000.0);
    scene.step_into(&mut sink);
    assert_eq!(sink.calls.len(), 1);
    let version = scene.follow.reading(CAR).expect("suivi").version;
    scene.step_into(&mut sink);
    assert_eq!(sink.calls.len(), 1, "rien n'a changé, rien ne se repose");

    scene.follow.reembody(CAR);
    let report = scene.step_into(&mut sink);
    assert_eq!(sink.calls.len(), 2);
    assert_eq!(sink.calls[1], sink.calls[0]);
    assert_eq!(report.changed, 0);
    assert_eq!(scene.follow.reading(CAR).expect("suivi").version, version);
}

/// T-1719 — une assembly suivie de nouveau sous le même handle ne reprend jamais un numéro déjà donné : un lecteur qui tient
/// l'ancien relit. Son champ remis à plat, le décalage posé aux corps s'efface avec lui.
#[test]
fn t1719_un_numero_de_version_ne_sert_qu_une_fois() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::plain(one(rest, wheel(follow_flags::WHEELS))).soft();
    let mut sink = Recorder::default();
    scene.strike(0.2, 0.1, 60_000.0);
    scene.step_into(&mut sink);
    let version = scene.follow.reading(CAR).expect("suivi").version;
    scene
        .follow
        .attach(CAR, Arc::new(one(rest, wheel(follow_flags::WHEELS))));
    scene.step_into(&mut sink);
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_ne!(reading.version, version);
    assert_ne!(reading.offsets[0], Vec3::ZERO);

    scene.fields.repair(CAR, None, 1.0).expect("réparation");
    scene
        .follow
        .attach(CAR, Arc::new(one(rest, wheel(follow_flags::WHEELS))));
    scene.step_into(&mut sink);
    let last = sink.calls.last().expect("posé");
    assert_eq!(last.1.wheels, vec![Vec3::ZERO]);
}

/// T-1488 — une assembly garde 64 régions rompues au plus, pas une de plus.
#[test]
fn t1488_une_assembly_garde_soixante_quatre_ruptures_au_plus() {
    let rest = [0.2, HALF[1], 0.1];
    let mut scene = Scene::regions(
        70,
        0,
        false,
        FollowLimits::default(),
        one(rest, FollowEffects::default()),
    );
    for region in 0..70 {
        scene.strike_in(region, 0.2, 0.1, 60_000.0);
    }
    let report = scene.step();
    assert_eq!(report.ruptures, 70, "{report:?}");
    assert_eq!(scene.follow.reading(CAR).expect("suivi").ruptures.len(), 64);
}

/// T-1488 — une rupture change la lecture même quand aucun node n'a bougé : la version monte, Java relit.
#[test]
fn t1488_une_rupture_seule_change_la_version() {
    let mut orphan = Scene::plain(FollowRest {
        nodes: vec![node([0.2, HALF[1], 0.1], Vec::new())],
        effects: FollowEffects::default(),
    });
    orphan.step();
    orphan.strike(0.2, 0.1, 60_000.0);
    let report = orphan.step();
    assert_eq!(report.changed, 1, "{report:?}");
    let reading = orphan.follow.reading(CAR).expect("suivi");
    assert_eq!((reading.version, reading.offsets[0]), (1, Vec3::ZERO));
    assert_eq!(reading.ruptures.len(), 1);
    assert_eq!(reading.drag_scale, 1.0);
}

/// T-1489 — la traînée change la lecture même quand aucun node n'a bougé : la version monte, le monde est prévenu.
#[test]
fn t1489_la_trainee_seule_change_la_version() {
    let mut scene = Scene::plain(FollowRest {
        nodes: vec![node([0.2, HALF[1], 0.1], Vec::new())],
        effects: FollowEffects {
            flags: follow_flags::DRAG,
            drag_gain: 2.0,
            drag_max: 4.0,
            ..FollowEffects::default()
        },
    })
    .soft();
    scene.step();
    scene.strike(0.2, 0.1, 300_000.0);
    let report = scene.step();
    assert_eq!(report.changed, 1, "{report:?}");
    let reading = scene.follow.reading(CAR).expect("suivi");
    assert_eq!((reading.version, reading.offsets[0]), (1, Vec3::ZERO));
    assert!(reading.ruptures.is_empty());
    assert!(reading.drag_scale > 1.0, "{}", reading.drag_scale);
}

/// T-1496 — ce que le pas pose au monde physique : le décalage de chaque roue, propulseur et surface que la definition dit
/// suivre, les roues grippées, le facteur de traînée ; rien pour ce qu'elle ne demande pas, rien quand rien ne change
/// (R-1053, R-1100).
#[test]
fn t1496_le_pas_pose_ce_que_la_definition_demande() {
    let build = |flags: u16| {
        Scene::new(
            0,
            false,
            FollowLimits {
                max_misalignment: 0.001,
            },
            FollowRest {
                nodes: vec![
                    node([0.2, HALF[1], 0.1], vec![0]),
                    node([0.25, HALF[1], 0.1], vec![0]),
                    node([0.3, HALF[1], 0.1], vec![0]),
                ],
                effects: FollowEffects {
                    flags,
                    drag_gain: 1.0,
                    drag_max: 2.0,
                    wheels: vec![Some(0)],
                    thrusters: vec![Some(1)],
                    surfaces: vec![Some(2)],
                },
            },
        )
        .soft()
    };
    let all = follow_flags::WHEELS
        | follow_flags::THRUSTERS
        | follow_flags::SURFACES
        | follow_flags::DRAG;

    let mut scene = build(all);
    let mut sink = Recorder::default();
    scene.step_into(&mut sink);
    assert!(sink.calls.is_empty(), "rien n'a bougé, rien n'est posé");
    scene.strike(0.2, 0.1, 300_000.0);
    scene.step_into(&mut sink);
    let reading = scene.follow.reading(CAR).expect("suivi");
    let offsets = reading.offsets.to_vec();
    assert!(
        offsets.iter().all(|offset| *offset != Vec3::ZERO),
        "{offsets:?}"
    );
    assert_eq!(sink.calls.len(), 1);
    let (handle, shift) = &sink.calls[0];
    assert_eq!(*handle, CAR);
    assert_eq!(shift.wheels, vec![offsets[0]]);
    assert_eq!(shift.thrusters, vec![offsets[1]]);
    assert_eq!(shift.surfaces, vec![offsets[2]]);
    assert_eq!(shift.jammed, vec![true], "le désalignement dépasse 1 mm");
    assert_eq!(shift.drag_scale, reading.drag_scale);
    assert!(shift.drag_scale > 1.0, "{}", shift.drag_scale);
    scene.step_into(&mut sink);
    assert_eq!(sink.calls.len(), 1, "rien ne change, rien n'est reposé");

    // Les roues et la traînée seulement : ni propulseur, ni surface ne bougent.
    let mut scene = build(follow_flags::WHEELS | follow_flags::DRAG);
    let mut sink = Recorder::default();
    scene.strike(0.2, 0.1, 300_000.0);
    scene.step_into(&mut sink);
    let (_, shift) = &sink.calls[0];
    assert_ne!(shift.wheels[0], Vec3::ZERO);
    assert_eq!(shift.thrusters, vec![Vec3::ZERO]);
    assert_eq!(shift.surfaces, vec![Vec3::ZERO]);

    // Les propulseurs et les surfaces seulement : la roue reste où elle est, et libre, la traînée à 1.
    let mut scene = build(follow_flags::THRUSTERS | follow_flags::SURFACES);
    let mut sink = Recorder::default();
    scene.strike(0.2, 0.1, 300_000.0);
    scene.step_into(&mut sink);
    let (_, shift) = &sink.calls[0];
    assert_eq!(shift.wheels, vec![Vec3::ZERO]);
    assert_ne!(shift.thrusters[0], Vec3::ZERO);
    assert_ne!(shift.surfaces[0], Vec3::ZERO);
    assert_eq!(
        shift.jammed,
        vec![false],
        "sans le drapeau des roues, rien ne se grippe"
    );
    assert_eq!(shift.drag_scale, 1.0);

    // Aucun drapeau : le décalage se lit, il ne change rien à la conduite.
    let mut scene = build(0);
    let mut sink = Recorder::default();
    scene.strike(0.2, 0.1, 300_000.0);
    scene.step_into(&mut sink);
    assert!(sink.calls.is_empty());
    assert!(scene.follow.reading(CAR).expect("suivi").offsets[0].length() > 0.0);
}
