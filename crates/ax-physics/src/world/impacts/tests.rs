use super::*;
use crate::body::{BodyCollider, BodyId, ContactMaterial};
use crate::damage::{distribute, DamageMaterial, DamageSettings, Share};
use crate::{BodyKind, PhysicsConfig, Shape};

const TICK: f32 = 1.0 / 20.0;

fn monde(gravite: f32) -> PhysicsWorld {
    let mut config = PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration valide");
    config.gravity = Vec3::new(0.0, gravite, 0.0);
    PhysicsWorld::new(config)
}

fn boite(half: [f32; 3], masse: f32, material: ContactMaterial) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid { half_extents: half },
        density: masse / (8.0 * half[0] * half[1] * half[2]),
        material,
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
    }
}

fn poser(
    world: &mut PhysicsWorld,
    assembly: Handle,
    kind: BodyKind,
    at: Vec3,
    turn: Quat,
    collider: &BodyCollider,
) -> BodyId {
    let id = world
        .add_assembly(kind, at, turn, core::slice::from_ref(collider))
        .expect("corps valide");
    if !assembly.is_absent() {
        world.set_body_identity(id, assembly, 0);
    }
    id
}

fn lancer(world: &mut PhysicsWorld, id: BodyId, vitesse: Vec3) {
    let body = world.inner.bodies.get_mut(id.handle()).expect("corps");
    body.set_linvel(vitesse, true);
}

fn cinetique(world: &PhysicsWorld) -> f64 {
    world
        .inner
        .bodies
        .iter()
        .filter(|(_, body)| body.is_dynamic())
        .map(|(_, body)| f64::from(body.kinetic_energy()))
        .sum()
}

const VOITURE: Handle = Handle::new(5, 1);
const AUTRE: Handle = Handle::new(6, 1);

/// L'énergie perdue et l'énergie dissipée que C-41 rapporte, sur `ticks` ticks sans gravité.
fn bilan(world: &mut PhysicsWorld, ticks: usize) -> (f64, f64) {
    let avant = cinetique(world);
    let mut rapportee = 0.0;
    for _ in 0..ticks {
        world.advance(TICK);
        rapportee += world.take_impacts().1.energy_sum;
    }
    (avant - cinetique(world), rapportee)
}

fn accord(nom: &str, perdue: f64, rapportee: f64, tolerance: f64) {
    let ecart = (rapportee - perdue).abs() / perdue;
    eprintln!(
        "{nom} : perdue {perdue:.1} J, rapportée {rapportee:.1} J, écart {:.3} %",
        ecart * 100.0
    );
    assert!(perdue > 0.0 && ecart <= tolerance, "{nom} : écart {ecart}");
}

// T-831 : l'énergie rapportée suit la variation d'énergie cinétique, à 5 % près.
#[test]
fn t1340_le_bilan_d_un_choc_frontal_sur_cinq_vitesses() {
    for vitesse in [2.0, 5.0, 10.0, 20.0, 40.0] {
        let mut world = monde(0.0);
        poser(
            &mut world,
            Handle::ABSENT,
            BodyKind::Static,
            Vec3::new(0.0, 0.0, -12.0),
            Quat::IDENTITY,
            &boite([10.0, 5.0, 1.0], 1.0, ContactMaterial::default()),
        );
        let voiture = poser(
            &mut world,
            VOITURE,
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            &boite([0.9, 0.7, 2.1], 1200.0, ContactMaterial::default()),
        );
        lancer(&mut world, voiture, Vec3::new(0.0, 0.0, -vitesse));
        let (perdue, rapportee) = bilan(&mut world, 200);
        assert!(
            perdue > 0.5 * 0.5 * 1200.0 * f64::from(vitesse * vitesse),
            "le choc a eu lieu"
        );
        accord(&format!("mur à {vitesse} m/s"), perdue, rapportee, 0.05);
    }
}

#[test]
fn t1340_le_bilan_tient_de_travers_avec_rebond_et_a_deux() {
    let rebond = ContactMaterial {
        restitution: 0.5,
        ..ContactMaterial::default()
    };
    for (nom, matiere, tour, vitesse) in [
        (
            "de travers",
            ContactMaterial::default(),
            0.5,
            Vec3::new(4.0, 0.0, -15.0),
        ),
        ("rebond", rebond, 0.0, Vec3::new(0.0, 0.0, -10.0)),
        ("rebond de travers", rebond, 0.3, Vec3::new(6.0, 1.0, -18.0)),
    ] {
        let mut world = monde(0.0);
        poser(
            &mut world,
            Handle::ABSENT,
            BodyKind::Static,
            Vec3::new(0.0, 0.0, -8.0),
            Quat::IDENTITY,
            &boite([40.0, 40.0, 1.0], 1.0, matiere),
        );
        let voiture = poser(
            &mut world,
            VOITURE,
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::from_rotation_y(tour),
            &boite([0.9, 0.7, 2.1], 1200.0, matiere),
        );
        lancer(&mut world, voiture, vitesse);
        let (perdue, rapportee) = bilan(&mut world, 60);
        accord(nom, perdue, rapportee, 0.1);
    }
    let mut world = monde(0.0);
    let a = poser(
        &mut world,
        VOITURE,
        BodyKind::Dynamic,
        Vec3::ZERO,
        Quat::IDENTITY,
        &boite([0.9, 0.7, 2.1], 1200.0, ContactMaterial::default()),
    );
    let b = poser(
        &mut world,
        AUTRE,
        BodyKind::Dynamic,
        Vec3::new(0.6, 0.1, -10.0),
        Quat::from_rotation_y(0.2),
        &boite([1.2, 1.4, 3.5], 9000.0, ContactMaterial::default()),
    );
    lancer(&mut world, a, Vec3::new(0.0, 0.0, -20.0));
    lancer(&mut world, b, Vec3::new(0.0, 0.0, 8.0));
    let (perdue, rapportee) = bilan(&mut world, 60);
    accord("deux voitures", perdue, rapportee, 0.1);
}

#[test]
fn t1340_un_corps_qui_glisse_rend_toute_son_energie_et_le_repos_n_en_a_pas() {
    let mut world = monde(-9.81);
    poser(
        &mut world,
        Handle::ABSENT,
        BodyKind::Static,
        Vec3::new(0.0, -1.0, 0.0),
        Quat::IDENTITY,
        &boite([80.0, 1.0, 80.0], 1.0, ContactMaterial::default()),
    );
    let caisse = poser(
        &mut world,
        VOITURE,
        BodyKind::Dynamic,
        Vec3::new(0.0, 0.5, 0.0),
        Quat::IDENTITY,
        &boite([1.0, 0.5, 1.0], 1000.0, ContactMaterial::default()),
    );
    for _ in 0..40 {
        world.advance(TICK);
    }
    let _ = world.take_impacts();
    // Au repos : 9 810 N tenus deux secondes, et pas un joule.
    world
        .inner
        .bodies
        .get_mut(caisse.handle())
        .expect("corps")
        .wake_up(true);
    let (_, repos) = bilan(&mut world, 40);
    assert!(repos < 1.0, "au repos : {repos} J");
    lancer(&mut world, caisse, Vec3::new(10.0, 0.0, 0.0));
    let (perdue, rapportee) = bilan(&mut world, 100);
    assert!((perdue - 50_000.0).abs() < 100.0);
    accord("glissade", perdue, rapportee, 0.1);
}

// R-2299 : une boîte coincée entre un plancher et un plafond trop proches. Le solveur la serre des deux côtés à des forces immenses ;
// ce que l'un lui rend, l'autre le reprend, et rien ne se dissipe là que ce qu'elle a vraiment perdu.
#[test]
fn t1781_un_engin_coince_ne_paie_que_ce_qu_il_perd() {
    let lisse = ContactMaterial {
        friction: 0.0,
        ..ContactMaterial::default()
    };
    let (mut tout, mut secousses) = (0.0f64, 0);
    for rang in 0..12u8 {
        let rang = f32::from(rang);
        let mut world = monde(0.0);
        // Entre les deux faces, de 84 à 95 cm pour un mètre de boîte, penchée un peu plus à chaque fois.
        let libre = 0.42 + 0.005 * rang;
        for cote in [-1.0f32, 1.0] {
            poser(
                &mut world,
                Handle::ABSENT,
                BodyKind::Static,
                Vec3::new(0.0, cote * (libre + 1.0), 0.0),
                Quat::IDENTITY,
                &boite([20.0, 1.0, 20.0], 1.0, lisse),
            );
        }
        let voiture = poser(
            &mut world,
            VOITURE,
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::from_rotation_z(0.02 * rang),
            &boite([1.1, 0.5, 0.6], 340.0, lisse),
        );
        lancer(&mut world, voiture, Vec3::new(0.0, 0.6, 0.0));
        let mut avant = cinetique(&world);
        for tick in 0..60 {
            world.advance(TICK);
            let apres = cinetique(&world);
            let (recus, comptes) = world.take_impacts();
            let perdue = (avant - apres).max(0.0);
            avant = apres;
            assert!(
                (comptes.energy_sum - perdue).abs() <= 1.0 + 0.05 * perdue,
                "boîte {rang}, tick {tick} : {:.1} J comptés, {perdue:.1} J perdus",
                comptes.energy_sum
            );
            let choc: f64 = recus
                .iter()
                .filter(|impact| impact.desc.flags & impact_flags::CONTINUOUS == 0)
                .map(|impact| f64::from(impact.desc.energy))
                .sum();
            assert!(
                choc <= 1.0 + 1.05 * perdue,
                "boîte {rang}, tick {tick} : {choc:.1} J"
            );
            tout += perdue;
            secousses += usize::from(perdue > 1.0);
        }
    }
    assert!(
        tout > 100.0 && secousses > 20,
        "{tout} J en {secousses} secousses : la scène ne serre rien"
    );
}

#[test]
fn t1341_la_masse_effective_compte_le_bras_de_levier() {
    let mut world = monde(0.0);
    let voiture = poser(
        &mut world,
        VOITURE,
        BodyKind::Dynamic,
        Vec3::ZERO,
        Quat::IDENTITY,
        &boite([1.0, 1.0, 1.0], 600.0, ContactMaterial::default()),
    );
    let mur = poser(
        &mut world,
        Handle::ABSENT,
        BodyKind::Static,
        Vec3::new(9.0, 0.0, 0.0),
        Quat::IDENTITY,
        &boite([1.0, 1.0, 1.0], 1.0, ContactMaterial::default()),
    );
    world.advance(TICK);
    let body = |id: BodyId| world.inner.bodies.get(id.handle());
    // Cube de 2 m : I = m/6·(2² + 2²)/2 = 400 kg·m². Au centre, la masse ; au bord, 1/(1/600 + 1/400) = 240 kg.
    let centre = effective_mass_at(Vec3::new(1.0, 0.0, 0.0), Vec3::X, body(voiture), body(mur));
    let bord = effective_mass_at(Vec3::new(1.0, 1.0, 0.0), Vec3::X, body(voiture), body(mur));
    assert!((centre - 600.0).abs() < 0.5, "{centre}");
    assert!((bord - 240.0).abs() < 0.5, "{bord}");
    // Deux masses mobiles : la réduite. Deux masses infinies : rien (FM-30).
    let paire = effective_mass_at(
        Vec3::new(1.0, 0.0, 0.0),
        Vec3::X,
        body(voiture),
        body(voiture),
    );
    assert!((paire - 300.0).abs() < 0.5);
    assert_eq!(
        effective_mass_at(Vec3::X, Vec3::X, body(mur), body(mur)),
        0.0
    );
}

/// Trois matériaux de même rebond nul : dur, mou, très mou, qui gardent toute l'énergie.
fn matieres(world: &mut PhysicsWorld) {
    world.impacts.materials = [1.0e9, 1.0e7, 1.0e6]
        .into_iter()
        .map(|hardness| ImpactMaterial {
            hardness,
            absorption: 1.0,
            indenter_radius: 0.05,
        })
        .collect();
}

const DUR: u16 = 0;
const MOU: u16 = 1;
const TRES_MOU: u16 = 2;

fn en(index: u16) -> ContactMaterial {
    ContactMaterial::unresolved(index)
}

fn cube(world: &mut PhysicsWorld, assembly: Handle, x: f32, index: u16) -> BodyId {
    poser(
        world,
        assembly,
        BodyKind::Dynamic,
        Vec3::new(x, 0.0, 0.0),
        Quat::IDENTITY,
        &boite([0.5; 3], 1000.0, en(index)),
    )
}

fn impacts(world: &mut PhysicsWorld, ticks: usize) -> (Vec<ResolvedImpact>, ImpactCounters) {
    let mut all = Vec::new();
    let mut counters = ImpactCounters::default();
    for _ in 0..ticks {
        world.advance(TICK);
        let (resolved, counted) = world.take_impacts();
        all.extend(resolved);
        counters.add(&counted);
    }
    (all, counters)
}

fn exterieur(assembly: Handle, point: [f64; 3], energy: f32) -> ExternalImpact {
    ExternalImpact {
        assembly,
        point,
        normal: [0.0, 1.0, 0.0],
        energy,
        contact_area: 0.0,
        effective_mass: 0.0,
        source_id: u16::MAX,
        origin: ImpactOrigin::Api as u8,
        flags: 0,
        author: 0,
    }
}

#[test]
fn t1345_les_deux_cotes_se_partagent_l_energie_et_le_plus_mou_en_prend_plus() {
    let mut world = monde(0.0);
    matieres(&mut world);
    let dur = cube(&mut world, VOITURE, 0.0, DUR);
    cube(&mut world, AUTRE, 2.0, MOU);
    lancer(&mut world, dur, Vec3::new(12.0, 0.0, 0.0));
    let (tous, compte) = impacts(&mut world, 20);
    let somme = |assembly| {
        tous.iter()
            .filter(|i| i.desc.assembly == assembly)
            .map(|i| f64::from(i.desc.energy))
            .sum::<f64>()
    };
    let (dure, molle) = (somme(VOITURE), somme(AUTRE));
    // 1 000 kg contre 1 000 kg à 12 m/s, sans rebond : la moitié de 72 kJ.
    assert!(
        (compte.energy_sum - 36_000.0).abs() < 1_800.0,
        "{}",
        compte.energy_sum
    );
    assert!(
        (dure + molle - compte.energy_sum).abs() < 0.02 * compte.energy_sum,
        "{dure} + {molle}"
    );
    let part = f64::from(indentation::shares(1.0e9, 1.0e7).1);
    assert!(
        (molle / (dure + molle) - part).abs() < 0.02 && part > 0.5,
        "{molle} de {part}"
    );
    // Chacun nomme l'autre, et sa normale sort de lui.
    for impact in &tous {
        let (autre, sens) = if impact.desc.assembly == VOITURE {
            (AUTRE, 1.0)
        } else {
            (VOITURE, -1.0)
        };
        assert_eq!(impact.desc.other, autre);
        assert!(
            (impact.normal - Vec3::X * sens).length() < 1.0e-3,
            "{impact:?}"
        );
        assert_eq!(impact.desc.source, ImpactOrigin::Contact as u8);
    }
}

// T-832, T-834 : agrégation par cellule et plafond, sans perte d'énergie.
#[test]
fn t1346_l_agregation_et_le_plafond_ne_perdent_pas_d_energie() {
    let mut world = monde(0.0);
    matieres(&mut world);
    world.impacts.settings.max_per_tick = 3;
    poser(
        &mut world,
        VOITURE,
        BodyKind::Dynamic,
        Vec3::ZERO,
        Quat::IDENTITY,
        &boite([2.0, 0.5, 2.0], 1000.0, en(MOU)),
    );
    // Vingt points d'une cellule chacun, puis deux dans la même : fondus avant même le plafond.
    for i in 0..20 {
        let at = [
            -1.8 + 0.8 * f64::from(i % 5),
            0.5,
            -1.5 + 0.9 * f64::from(i / 5),
        ];
        world.queue_external_impact(exterieur(VOITURE, at, 100.0 + i as f32));
    }
    world.queue_external_impact(exterieur(VOITURE, [-1.8, 0.5, -1.5], 1000.0));
    let (tous, compte) = impacts(&mut world, 1);
    assert_eq!((tous.len(), compte.count, compte.aggregated), (3, 3, 18));
    let somme: f32 = tous.iter().map(|i| i.desc.energy).sum();
    assert!((somme - (2000.0 + 190.0 + 1000.0)).abs() < 0.1, "{somme}");
    // Le plus fort est resté le plus fort, là où il était, au poids des énergies près.
    assert!(tous.iter().any(|i| i.desc.energy > 1000.0));
}

#[test]
fn t1346_le_plafond_garde_un_impact_par_assembly() {
    let mut world = monde(0.0);
    matieres(&mut world);
    world.impacts.settings.max_per_tick = 1;
    cube(&mut world, VOITURE, 0.0, MOU);
    cube(&mut world, AUTRE, 5.0, MOU);
    world.queue_external_impact(exterieur(VOITURE, [0.0, 0.5, 0.0], 50.0));
    world.queue_external_impact(exterieur(AUTRE, [5.0, 0.5, 0.0], 5000.0));
    let (tous, _) = impacts(&mut world, 1);
    assert_eq!(
        tous.iter().map(|i| i.desc.assembly).collect::<Vec<_>>(),
        [VOITURE, AUTRE]
    );
}

// T-835 : l'ordre et les rangs des impacts ne dépendent pas de leur arrivée.
#[test]
fn t1347_l_ordre_et_les_rangs_ne_dependent_pas_de_l_arrivee() {
    let jouer = |ordre: &[usize]| {
        let mut world = monde(0.0);
        matieres(&mut world);
        cube(&mut world, AUTRE, 5.0, MOU);
        cube(&mut world, VOITURE, 0.0, MOU);
        let points = [
            exterieur(VOITURE, [0.4, 0.5, 0.4], 100.0),
            exterieur(AUTRE, [4.6, 0.5, 0.4], 200.0),
            exterieur(VOITURE, [-0.4, 0.5, -0.4], 300.0),
            exterieur(AUTRE, [5.4, 0.5, -0.4], 400.0),
        ];
        for &i in ordre {
            world.queue_external_impact(points[i]);
        }
        let mut tous = impacts(&mut world, 1).0;
        world.queue_external_impact(points[0]);
        tous.extend(impacts(&mut world, 1).0);
        tous
    };
    let droit = jouer(&[0, 1, 2, 3]);
    assert_eq!(droit, jouer(&[3, 2, 1, 0]));
    assert_eq!(
        droit
            .iter()
            .map(|i| (i.desc.assembly, i.desc.seq))
            .collect::<Vec<_>>(),
        [
            (VOITURE, 1),
            (VOITURE, 2),
            (AUTRE, 1),
            (AUTRE, 2),
            (VOITURE, 3)
        ]
    );
}

#[test]
fn t1348_les_bornes_se_comptent_et_le_malforme_se_rejette() {
    let mut world = monde(0.0);
    matieres(&mut world);
    cube(&mut world, VOITURE, 0.0, MOU);
    let un = |world: &mut PhysicsWorld, impact| {
        world.queue_external_impact(impact);
        impacts(world, 1)
    };
    let juste = exterieur(VOITURE, [0.0, 0.5, 0.0], 0.9e9);
    let (tous, compte) = un(&mut world, juste);
    assert_eq!((tous[0].desc.energy, compte.clipped), (0.9e9, 0));
    let (tous, compte) = un(
        &mut world,
        ExternalImpact {
            energy: 2.0e9,
            ..juste
        },
    );
    assert_eq!(
        (tous[0].desc.energy, compte.clipped, compte.deep_clamped),
        (1.0e9, 1, 1)
    );
    assert!(tous[0].depth <= tous[0].desc.indenter_radius * 0.5 + 1.0e-6);
    // Sous l'énergie minimale : ni impact, ni rejet.
    let (tous, compte) = un(
        &mut world,
        ExternalImpact {
            energy: 4.9,
            ..juste
        },
    );
    assert_eq!((tous.len(), compte.rejected), (0, 0));
    assert_eq!(
        un(
            &mut world,
            ExternalImpact {
                energy: 5.1,
                ..juste
            }
        )
        .0
        .len(),
        1
    );
    for faux in [
        ExternalImpact {
            energy: f32::NAN,
            ..juste
        },
        ExternalImpact {
            energy: -10.0,
            ..juste
        },
        ExternalImpact {
            normal: [0.0; 3],
            ..juste
        },
        ExternalImpact {
            point: [f64::INFINITY, 0.0, 0.0],
            ..juste
        },
        ExternalImpact {
            origin: 200,
            ..juste
        },
        ExternalImpact {
            flags: 0x80,
            ..juste
        },
        ExternalImpact {
            effective_mass: f32::NAN,
            ..juste
        },
        ExternalImpact {
            assembly: Handle::new(77, 1),
            ..juste
        },
    ] {
        let (tous, compte) = un(&mut world, faux);
        assert_eq!((tous.len(), compte.rejected), (0, 1), "{faux:?}");
    }
}

/// Une caisse très molle au sol et un poids au pied étroit posé dessus ; rend les impacts de la caisse, tick par tick.
fn presse(masse: f32, ticks: usize, deja: f32, vitesse: f32) -> Vec<Vec<ResolvedImpact>> {
    presses(&[(0.0, 0.0, masse)], ticks, deja, vitesse)
}

/// La même caisse sous plusieurs poids au pied étroit : la place de chacun sur elle, et sa masse.
fn presses(
    poids: &[(f32, f32, f32)],
    ticks: usize,
    deja: f32,
    vitesse: f32,
) -> Vec<Vec<ResolvedImpact>> {
    sous_presse(&mut chargee(poids, deja, vitesse), ticks)
}

/// La scène de [`presses`], avant son premier tick.
fn chargee(poids: &[(f32, f32, f32)], deja: f32, vitesse: f32) -> PhysicsWorld {
    let mut world = monde(-10.0);
    matieres(&mut world);
    world.impacts.settings.crush_speed = vitesse;
    poser(
        &mut world,
        Handle::ABSENT,
        BodyKind::Static,
        Vec3::new(0.0, -1.0, 0.0),
        Quat::IDENTITY,
        &boite([10.0, 1.0, 10.0], 1.0, en(DUR)),
    );
    poser(
        &mut world,
        VOITURE,
        BodyKind::Dynamic,
        Vec3::new(0.0, 0.5, 0.0),
        Quat::IDENTITY,
        &boite([1.0, 0.5, 1.0], 4000.0, en(TRES_MOU)),
    );
    for (rang, (x, z, masse)) in poids.iter().enumerate() {
        poser(
            &mut world,
            Handle::new(AUTRE.index + rang as u32, 1),
            BodyKind::Dynamic,
            Vec3::new(*x, 1.5, *z),
            Quat::IDENTITY,
            &boite([0.05, 0.5, 0.05], *masse, en(DUR)),
        );
    }
    if deja > 0.0 {
        world.seed_dent(
            VOITURE,
            &ImpactTarget::default(),
            Vec3::new(0.0, 0.5, 0.0),
            10.0,
            deja,
        );
    }
    world
}

/// Ce que chaque tick enfonce sur le dessus de la caisse.
fn sous_presse(world: &mut PhysicsWorld, ticks: usize) -> Vec<Vec<ResolvedImpact>> {
    (0..ticks)
        .map(|_| {
            impacts(world, 1)
                .0
                .into_iter()
                .filter(|i| i.desc.assembly == VOITURE && i.point.y > 0.5)
                .collect()
        })
        .collect()
}

#[test]
fn t1349_une_charge_tenue_enfonce_jusqu_a_l_equilibre_puis_plus_rien() {
    let lourd = presse(3000.0, 200, 0.0, 0.5);
    // Une force n'est tenue qu'au bout de trois ticks : avant, c'est un choc.
    assert!(lourd[..PRESS_TICKS - 1].iter().all(Vec::is_empty));
    let tous: Vec<_> = lourd.iter().flatten().collect();
    assert!(!tous.is_empty());
    for impact in &tous {
        assert_eq!(impact.desc.source, ImpactOrigin::Crush as u8);
        assert_ne!(impact.desc.flags & impact_flags::CONTINUOUS, 0);
        assert_eq!(impact.desc.rel_speed, 0.0);
        assert!((impact.normal - Vec3::Y).length() < 0.05);
    }
    let dernier = lourd
        .iter()
        .rposition(|tick| !tick.is_empty())
        .expect("écrasé");
    assert!(dernier < 40, "encore au tick {dernier}");
    // F = 30 kN sur 1 MPa : 0,03 m² demandés, 0,01 m² portés par le pied, le reste par l'enfoncement.
    let fond: f32 = tous.iter().map(|i| i.depth).sum();
    let rayon = tous[0].desc.indenter_radius;
    let attendu = ((0.03 - 0.01) / (core::f32::consts::TAU * rayon)).min(rayon * 0.5);
    assert!(
        (fond - attendu).abs() < 0.15 * attendu,
        "{fond} m, attendu {attendu} m"
    );
    // Une charge que le pied porte déjà n'enfonce rien ; un creux déjà là non plus.
    assert!(presse(500.0, 60, 0.0, 0.5).iter().all(Vec::is_empty));
    assert!(presse(3000.0, 60, 0.2, 0.5).iter().all(Vec::is_empty));
}

/// La tôle redressée sous sa charge plie de nouveau, au même fond ; celle d'une autre part n'y change rien.
#[test]
fn t1736_une_tole_reparee_sous_sa_charge_plie_de_nouveau() {
    let mut world = chargee(&[(0.0, 0.0, 3000.0)], 0.0, 0.5);
    let fond =
        |ticks: &[Vec<ResolvedImpact>]| -> f32 { ticks.iter().flatten().map(|i| i.depth).sum() };
    let premier = fond(&sous_presse(&mut world, 100));
    assert!(premier > 0.0 && world.dents(VOITURE) > 0);
    assert_eq!(fond(&sous_presse(&mut world, 40)), 0.0, "l'équilibre tient");
    world.clear_dents(VOITURE, Some(7));
    assert_eq!(fond(&sous_presse(&mut world, 40)), 0.0, "une autre part");
    world.clear_dents(VOITURE, None);
    assert_eq!(world.dents(VOITURE), 0);
    let second = fond(&sous_presse(&mut world, 100));
    assert!(
        (second - premier).abs() < 0.1 * premier,
        "{premier} m, puis {second} m une fois réparée"
    );
}

/// Deux pieds dans la même maille : chacun a son creux, et le moins chargé s'arrête aussi. Le registre n'en gardait qu'un par maille, le
/// plus profond : l'autre charge se croyait toujours sur une tôle neuve et la recreusait à chaque tick.
#[test]
fn t1710_deux_charges_dans_la_meme_maille_s_arretent_toutes_les_deux() {
    for masses in [[3000.0, 1500.0], [1500.0, 3000.0], [3000.0, 3000.0]] {
        let places = [0.06, 0.19];
        let ticks = presses(
            &[(places[0], 0.1, masses[0]), (places[1], 0.1, masses[1])],
            200,
            0.0,
            0.5,
        );
        let dernier = ticks
            .iter()
            .rposition(|tick| !tick.is_empty())
            .expect("écrasé");
        assert!(dernier < 40, "{masses:?} kg : encore au tick {dernier}");
        // Ce que les deux charges ont donné est ce que chacune, seule, aurait donné.
        let energie = |ticks: &[Vec<ResolvedImpact>]| -> f32 {
            ticks.iter().flatten().map(|i| i.desc.energy).sum()
        };
        let seules: f32 = masses
            .iter()
            .map(|masse| energie(&presse(*masse, 200, 0.0, 0.5)))
            .sum();
        let ensemble = energie(&ticks);
        assert!(
            (ensemble - seules).abs() < 0.25 * seules,
            "{masses:?} kg : {ensemble} J ensemble, {seules} J séparément"
        );
    }
}

/// Le registre ne perd aucun creux qu'un autre ne couvre pas, d'où que vienne le plus profond, et reste borné.
#[test]
fn t1710_le_registre_garde_chaque_creux_qu_un_autre_ne_couvre_pas() {
    let maille = (0, NO_INDEX, [0; 3]);
    let creux = |x: f32, depth: f32| Dent {
        point: Vec3::new(x, 0.0, 0.0),
        radius: 0.05,
        depth,
    };
    for ordre in [[(0.0, 0.1), (0.15, 0.02)], [(0.15, 0.02), (0.0, 0.1)]] {
        let mut state = AssemblyImpacts::default();
        for (x, depth) in ordre {
            state.keep_dent(maille, creux(x, depth));
        }
        for (x, depth) in ordre {
            assert_eq!(state.dent_at(maille, Vec3::new(x, 0.0, 0.0)), depth);
        }
        // Un creux plus large les couvre tous deux : il reste seul.
        state.keep_dent(
            maille,
            Dent {
                radius: 100.0,
                ..creux(0.05, 0.2)
            },
        );
        assert_eq!((state.dents[&maille].len(), state.held), (1, 1));
        // Un creux déjà couvert n'ajoute rien.
        state.keep_dent(maille, creux(0.1, 0.1));
        assert_eq!((state.dents[&maille].len(), state.held), (1, 1));
    }
    let mut state = AssemblyImpacts::default();
    for rang in 0..MAX_DENTS + 10 {
        state.keep_dent(maille, creux(rang as f32, 0.01 + rang as f32 * 1.0e-5));
    }
    assert_eq!(
        (state.dents[&maille].len(), state.held),
        (MAX_DENTS, MAX_DENTS)
    );
    assert_eq!(
        state.dent_at(maille, Vec3::ZERO),
        0.0,
        "le moins profond est parti"
    );
}

#[test]
fn t1349_un_ecrasement_lent_avance_a_la_vitesse_dite_et_s_arrete_au_meme_fond() {
    // 0,2 m/s : 10 mm par tick au plus, pour un demi-rayon à creuser.
    let lent = presse(3000.0, 200, 0.0, 0.2);
    let pas: Vec<f32> = lent.iter().flatten().map(|i| i.depth).collect();
    assert!(pas.len() >= 2, "{pas:?}");
    assert!(pas.iter().all(|pas| *pas <= 0.2 * TICK * 1.001), "{pas:?}");
    // Le reste sous l'énergie minimale ne se creuse pas ; ce qui est creusé ne se recreuse pas.
    let fond: f32 = pas.iter().sum();
    let rayon = lent
        .iter()
        .flatten()
        .next()
        .expect("écrasé")
        .desc
        .indenter_radius;
    let least = indentation::depth_for_energy(5.0, 1.0e6, rayon);
    assert!(
        fond <= rayon * 0.5 * 1.001 && fond > rayon * 0.5 - least,
        "{fond} m : {pas:?}"
    );
}

#[test]
fn t1352_l_auteur_est_celui_qui_mene_puis_celui_qui_a_pousse() {
    let troisieme = Handle::new(9, 1);
    let jouer = |memoire: f32| {
        let mut world = monde(0.0);
        matieres(&mut world);
        world.impacts.settings.author_memory = memoire;
        let a = cube(&mut world, VOITURE, 0.0, MOU);
        cube(&mut world, AUTRE, 2.0, MOU);
        cube(&mut world, troisieme, 6.0, MOU);
        assert!(world.set_impact_author(VOITURE, 42));
        assert!(!world.set_impact_author(Handle::new(77, 1), 42));
        lancer(&mut world, a, Vec3::new(12.0, 0.0, 0.0));
        impacts(&mut world, 40).0
    };
    let auteurs = |tous: &[ResolvedImpact], assembly, other| {
        tous.iter()
            .filter(|i| i.desc.assembly == assembly && i.desc.other == other)
            .map(|i| i.desc.author)
            .collect::<BTreeSet<_>>()
    };
    let tous = jouer(10.0);
    assert_eq!(auteurs(&tous, AUTRE, VOITURE), BTreeSet::from([42]));
    assert_eq!(auteurs(&tous, VOITURE, AUTRE), BTreeSet::from([42]));
    // La voiture poussée en heurte une troisième : c'est encore lui, des deux côtés.
    assert_eq!(auteurs(&tous, troisieme, AUTRE), BTreeSet::from([42]));
    assert_eq!(auteurs(&tous, AUTRE, troisieme), BTreeSet::from([42]));
    // Sans mémoire, personne.
    let tous = jouer(0.0);
    assert_eq!(auteurs(&tous, AUTRE, VOITURE), BTreeSet::from([42]));
    assert_eq!(auteurs(&tous, troisieme, AUTRE), BTreeSet::from([0]));
}

#[test]
fn t1352_la_poussee_s_oublie_passe_le_temps_de_la_memoire() {
    let troisieme = Handle::new(9, 1);
    let auteur = |memoire: f32| {
        let mut world = monde(0.0);
        matieres(&mut world);
        world.impacts.settings.author_memory = memoire;
        let a = cube(&mut world, VOITURE, 0.0, MOU);
        cube(&mut world, AUTRE, 2.0, MOU);
        cube(&mut world, troisieme, 8.0, MOU);
        world.set_impact_author(VOITURE, 42);
        lancer(&mut world, a, Vec3::new(12.0, 0.0, 0.0));
        let (debut, _) = impacts(&mut world, 4);
        assert!(debut
            .iter()
            .any(|i| i.desc.assembly == AUTRE && i.desc.author == 42));
        // Celui qui a poussé s'arrête là : l'autre file seul, plus d'une demi-seconde.
        lancer(&mut world, a, Vec3::ZERO);
        impacts(&mut world, 40)
            .0
            .iter()
            .find(|i| i.desc.assembly == troisieme)
            .expect("le troisième est touché")
            .desc
            .author
    };
    assert_eq!(auteur(10.0), 42);
    assert_eq!(auteur(0.3), 0);
}

#[test]
fn t1352_un_conducteur_descendu_reste_l_auteur_le_temps_de_la_memoire() {
    let mut world = monde(0.0);
    matieres(&mut world);
    world.impacts.settings.author_memory = 0.5;
    cube(&mut world, VOITURE, 0.0, MOU);
    let mur = Side {
        collider: ColliderHandle::invalid(),
        body: RigidBodyHandle::invalid(),
        assembly: Handle::ABSENT,
        entity: 0,
        material: NO_MATERIAL,
        law: ImpactMaterial::default(),
    };
    world.set_impact_author(VOITURE, 42);
    world.set_impact_author(VOITURE, 0);
    impacts(&mut world, 5);
    assert_eq!(world.author_of(VOITURE, &mur), 42);
    // Contre une entité, l'ancien conducteur l'emporte ; sans lui, c'est l'entité.
    let entite = Side { entity: 7, ..mur };
    assert_eq!(world.author_of(VOITURE, &entite), 42);
    impacts(&mut world, 10);
    assert_eq!(world.author_of(VOITURE, &mur), 0);
    assert_eq!(world.author_of(VOITURE, &entite), 7);
}

#[test]
fn t1353_un_client_et_un_solveur_eteint_ne_produisent_rien() {
    for (mode, enabled) in [(SimMode::ClientPredicted, true), (SimMode::Server, false)] {
        let mut world = monde(0.0);
        matieres(&mut world);
        world.mode = mode;
        world.impacts.settings.enabled = enabled;
        let a = cube(&mut world, VOITURE, 0.0, MOU);
        cube(&mut world, AUTRE, 2.0, MOU);
        lancer(&mut world, a, Vec3::new(12.0, 0.0, 0.0));
        world.queue_external_impact(exterieur(VOITURE, [0.0, 0.5, 0.0], 500.0));
        let (tous, compte) = impacts(&mut world, 20);
        assert!(tous.is_empty());
        assert_eq!(compte, ImpactCounters::default());
        assert!(world.impacts.external.is_empty() && world.impacts.touches.is_empty());
    }
}

#[test]
fn t1354_changer_de_grappe_garde_le_rang_les_cibles_et_les_creux() {
    let mut world = monde(0.0);
    matieres(&mut world);
    let a = cube(&mut world, VOITURE, 0.0, MOU);
    let cible = ImpactTarget {
        part: 3,
        zone: 4,
        region: 5,
        ..ImpactTarget::default()
    };
    assert!(world.set_impact_targets(a, &[cible]));
    assert!(!world.set_impact_targets(a, &[cible, cible]));
    world.set_impact_author(VOITURE, 42);
    let coup = exterieur(VOITURE, [0.0, 0.5, 0.0], 500.0);
    world.queue_external_impact(coup);
    let avant = impacts(&mut world, 1).0;
    assert_eq!(
        (avant[0].desc.part, avant[0].desc.zone, avant[0].desc.region),
        (3, 4, 5)
    );
    let mut arrivee = monde(0.0);
    matieres(&mut arrivee);
    world
        .transfer_assemblies(&mut arrivee, &[VOITURE])
        .expect("transfert");
    assert!(world.impacts.targets.is_empty() && world.impacts.assemblies.is_empty());
    let etat = &arrivee.impacts.assemblies[&handle_key(VOITURE)];
    assert_eq!((etat.seq, etat.driver, etat.dents.len()), (1, 42, 1));
    arrivee.queue_external_impact(coup);
    let apres = impacts(&mut arrivee, 1).0;
    assert_eq!(
        (
            apres[0].desc.part,
            apres[0].desc.zone,
            apres[0].desc.region,
            apres[0].desc.seq
        ),
        (3, 4, 5, 2)
    );
    // Une réparation rend la part neuve, et elle seule.
    arrivee.clear_dents(VOITURE, Some(1));
    assert_eq!(
        arrivee.impacts.assemblies[&handle_key(VOITURE)].dents.len(),
        1
    );
    arrivee.clear_dents(VOITURE, Some(3));
    assert!(arrivee.impacts.assemblies[&handle_key(VOITURE)]
        .dents
        .is_empty());
    assert_eq!(arrivee.dents(VOITURE), 0);
}

#[test]
fn t1355_une_chute_se_dit_et_un_mur_non() {
    for (sol, at, vitesse, source) in [
        (
            Vec3::new(0.0, -2.0, 0.0),
            Vec3::ZERO,
            Vec3::new(0.0, -9.0, 0.0),
            ImpactOrigin::Fall,
        ),
        (
            Vec3::new(-2.0, 0.0, 0.0),
            Vec3::ZERO,
            Vec3::new(-9.0, 0.0, 0.0),
            ImpactOrigin::Contact,
        ),
    ] {
        let mut world = monde(0.0);
        matieres(&mut world);
        poser(
            &mut world,
            Handle::ABSENT,
            BodyKind::Static,
            sol,
            Quat::IDENTITY,
            &boite([1.0; 3], 1.0, en(DUR)),
        );
        let a = poser(
            &mut world,
            VOITURE,
            BodyKind::Dynamic,
            at,
            Quat::IDENTITY,
            &boite([0.5; 3], 1000.0, en(MOU)),
        );
        lancer(&mut world, a, vitesse);
        let tous = impacts(&mut world, 20).0;
        assert!(!tous.is_empty());
        assert!(tous
            .iter()
            .filter(|i| i.desc.source != ImpactOrigin::Crush as u8)
            .all(|i| i.desc.source == source as u8));
        assert!(tous.iter().any(|i| i.desc.source == source as u8));
        assert!(tous.iter().all(|i| i.desc.other.is_absent()));
    }
}

/// L'empreinte de points de même poids, vue du premier côté, normale +Y.
fn empreinte(points: &[(f32, f32, f32)], cell: f32) -> Footprint {
    let mut kept = [([Vec3::ZERO; 2], 0.0); MAX_POINTS];
    for (slot, (x, z, weight)) in kept.iter_mut().zip(points) {
        *slot = ([Vec3::new(*x, 0.0, *z); 2], *weight);
    }
    footprint(
        &Touch {
            colliders: [ColliderHandle::invalid(); 2],
            normal_work: 0.0,
            shear_work: 0.0,
            impulse: 0.0,
            strongest: 0.0,
            points: kept,
            count: points.len(),
            normal: [Vec3::Y; 2],
            world_normal: Vec3::Y,
            slip: Vec3::ZERO,
            speed: 0.0,
        },
        0,
        cell,
    )
}

/// Une tôle mince : tout choc qui compte la fait plier.
const TOLE: DamageMaterial = DamageMaterial {
    hardness: 0.7,
    ductility: 0.6,
    yield_strength: 1.0e6,
    fracture_strength: 4.0e8,
    multiplier: 1.0,
    burn_threshold: 0.0,
    flags: 0,
};

/// Le nez d'une voiture de deux tonnes, lancé contre `mur` (demi-dimensions) : un pare-chocs (part 1) large de deux mètres et haut de
/// quarante centimètres, et un capot (part 2) au-dessus, trente centimètres en retrait. Rend les impacts du premier tick qui en a.
fn nez_contre(mur: [f32; 3], vitesse: f32) -> Vec<ResolvedImpact> {
    let mut world = monde(0.0);
    world.impacts.materials = vec![ImpactMaterial {
        hardness: 3.0e5,
        absorption: 1.0,
        indenter_radius: 0.1,
    }];
    world.damage.laws = vec![TOLE];
    let obstacle = boite(mur, 1.0, ContactMaterial::default());
    let place = Vec3::new(1.15 + mur[0], 0.0, 0.0);
    poser(
        &mut world,
        Handle::ABSENT,
        BodyKind::Static,
        place,
        Quat::IDENTITY,
        &obstacle,
    );
    let pieces = [
        ([0.1, 0.2, 1.0], Vec3::new(1.0, -0.2, 0.0)),
        ([0.5, 0.2, 0.9], Vec3::new(0.3, 0.2, 0.0)),
    ];
    let colliders = pieces.map(|(half, translation)| BodyCollider {
        translation,
        ..boite(half, 1_000.0, en(0))
    });
    let engin = world
        .add_assembly(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, &colliders)
        .expect("corps valide");
    world.set_body_identity(engin, VOITURE, 0);
    let mut part = 0;
    let cibles = pieces.map(|(half, center)| {
        part += 1;
        ImpactTarget {
            part,
            region: part - 1,
            cells: Some(ImpactCells {
                center,
                rotation: Quat::IDENTITY,
                half: Vec3::from_array(half),
                resolution: [3, 5, 17],
                thickness: 0.002,
                max_disp: 0.5,
            }),
            ..ImpactTarget::default()
        }
    });
    assert!(world.set_impact_targets(engin, &cibles));
    lancer(&mut world, engin, Vec3::new(vitesse, 0.0, 0.0));
    for _ in 0..40 {
        let recus = impacts(&mut world, 1).0;
        if !recus.is_empty() {
            return recus;
        }
    }
    panic!("aucun choc à {vitesse} m/s");
}

fn etendue(recus: &[ResolvedImpact], axe: usize) -> (f32, f32) {
    recus
        .iter()
        .map(|impact| impact.desc.point_local[axe])
        .fold((f32::INFINITY, f32::NEG_INFINITY), |(bas, haut), x| {
            (bas.min(x), haut.max(x))
        })
}

/// Ce que ces chocs enfoncent, le long de leur normale, en un point du corps (profil de 14.4).
fn enfonce(recus: &[ResolvedImpact], at: [f32; 3]) -> f32 {
    recus
        .iter()
        .map(|impact| {
            let share = Share {
                energy: impact.desc.energy,
                reached: 0.0,
                shear: 0.0,
                area: impact.desc.contact_area,
                thickness: impact.thickness,
                zone_multiplier: 1.0,
                deform_multiplier: 1.0,
                flags: 0,
                origin: impact.desc.source,
            };
            let plie = distribute(&share, &TOLE, &DamageSettings::default());
            let volume = plie.deform * impact.gain / 3.0e5;
            let rayon = (4.0 * volume / std::f32::consts::PI).cbrt();
            let loin =
                Vec3::from_array(impact.desc.point_local).distance_squared(Vec3::from_array(at));
            0.5 * rayon * (1.0 - loin / (rayon * rayon)).max(0.0).powi(2)
        })
        .sum::<f32>()
        .min(0.5)
}

// T-1775, R-2296 : un mur enfonce tout le pare-chocs, et le capot quand le choc va jusqu'à lui. Le solveur n'en rend qu'une arête ou qu'un
// coin : y mettre tout le choc pliait l'avant en deux, comme contre un poteau.
#[test]
fn t1775_un_mur_enfonce_tout_ce_qu_il_rencontre() {
    let mut avant = 0.0;
    for vitesse in [4.0f32, 8.0, 12.0, 16.0, 20.0] {
        let recus = nez_contre([0.5, 3.0, 3.0], vitesse);
        let energie: f32 = recus.iter().map(|impact| impact.desc.energy).sum();
        let attendue = 1_000.0 * vitesse * vitesse;
        assert!(
            (0.9..1.01).contains(&(energie / attendue)),
            "à {vitesse} m/s : {energie} J"
        );
        let (bas, haut) = etendue(&recus, 2);
        assert!(
            (haut + bas).abs() < 0.1,
            "à {vitesse} m/s : de travers, de {bas} à {haut}"
        );
        // Le pare-chocs touche en `x = 1,1`, le capot en `x = 0,8`.
        for impact in &recus {
            let front = if impact.desc.part == 1 { 1.1 } else { 0.8 };
            assert!(
                (impact.desc.point_local[0] - front).abs() < 0.05,
                "{:?}",
                impact.desc
            );
        }
        let profil = |x: f32, y: f32| -> Vec<f32> {
            (-9..=9)
                .map(|z| enfonce(&recus, [x, y, z as f32 * 0.1]))
                .collect()
        };
        let face = profil(1.1, -0.2);
        let fond = face.iter().copied().fold(0.0, f32::max);
        let plie = face.iter().filter(|d| **d > 0.25 * fond).count();
        let capot = profil(0.8, 0.1).into_iter().fold(0.0, f32::max);
        println!(
            "{vitesse} m/s : {} creux, fond {fond:.3}, {plie} points sur 19, capot {capot:.3}",
            recus.len()
        );
        assert!(fond > avant, "à {vitesse} m/s : {fond} après {avant}");
        assert!(
            plie >= 12,
            "à {vitesse} m/s, {plie} points sur 19 : {face:?}"
        );
        avant = fond;
        if vitesse > 15.0 {
            assert!(capot > 0.02, "à {vitesse} m/s, le capot : {capot}");
        }
    }
}

// T-1776, R-2296 : un poteau n'enfonce que ce qu'il rencontre.
#[test]
fn t1776_un_poteau_n_enfonce_que_sa_largeur() {
    for vitesse in [4.0, 12.0, 20.0] {
        let recus = nez_contre([0.1, 3.0, 0.1], vitesse);
        let (bas, haut) = etendue(&recus, 2);
        assert!(
            bas > -0.11 && haut < 0.11,
            "à {vitesse} m/s : de {bas} à {haut}"
        );
    }
}

#[test]
fn t1343_l_empreinte_est_le_plus_petit_rectangle_et_se_decoupe_au_centre_des_forces() {
    // Un carré, dans n'importe quel ordre : son aire, pas celle du rectangle posé sur sa diagonale.
    for ordre in [[0, 1, 2, 3], [0, 2, 1, 3], [2, 0, 3, 1]] {
        let coins = [
            (-0.05, -0.05, 1.0),
            (0.05, -0.05, 1.0),
            (0.05, 0.05, 1.0),
            (-0.05, 0.05, 1.0),
        ];
        let carre = empreinte(&ordre.map(|i| coins[i]), 0.25);
        assert!((carre.area - 0.01).abs() < 1.0e-6, "{}", carre.area);
        assert_eq!((carre.count, carre.sharp, carre.long), (1, false, false));
        assert!(carre.samples[0].0.length() < 1.0e-6);
    }
    let point = empreinte(&[(0.3, 0.2, 5.0)], 0.25);
    assert_eq!((point.area, point.count, point.sharp), (0.0, 1, true));
    assert_eq!(point.samples[0], (Vec3::new(0.3, 0.0, 0.2), 1.0));
    // Une arête d'un mètre, deux fois plus chargée à droite : quatre tranches, dont le centre est celui des forces.
    let arete = empreinte(&[(-0.5, 0.0, 1.0), (0.5, 0.0, 2.0)], 0.25);
    assert_eq!((arete.area, arete.count, arete.long), (0.0, 4, true));
    let somme: f32 = arete.samples[..4].iter().map(|s| s.1).sum();
    let centre: f32 = arete.samples[..4].iter().map(|s| s.0.x * s.1).sum();
    assert!(
        (somme - 1.0).abs() < 1.0e-5 && (centre - 1.0 / 6.0).abs() < 1.0e-4,
        "{centre}"
    );
    // Jamais plus de huit tranches.
    let grand = empreinte(
        &[
            (-4.0, -3.0, 1.0),
            (4.0, -3.0, 1.0),
            (4.0, 3.0, 1.0),
            (-4.0, 3.0, 1.0),
        ],
        0.25,
    );
    assert!(grand.count <= MAX_SAMPLES && (grand.area - 48.0).abs() < 1.0e-3);
}

/// Une coque de 12 m le long de `z`, faite des boîtes `pieces` (centre et demi-longueur), qui frôle une pile fixe : son flanc
/// droit y entre de 3 cm, et la pile dépasse d'un centimètre la jointure de `z = 0`.
fn coque_contre_une_pile(
    pieces: &[(f32, f32)],
    compose: bool,
    vitesse: f32,
) -> (Vec<ResolvedImpact>, Vec3) {
    let mut world = monde(0.0);
    let sens = vitesse.signum();
    poser(
        &mut world,
        Handle::ABSENT,
        BodyKind::Static,
        Vec3::new(4.0 - 0.03 + 1.5, 0.0, sens * (1.5 - 0.01)),
        Quat::IDENTITY,
        &boite([1.5, 6.0, 1.5], 1.0, ContactMaterial::default()),
    );
    let masse = 400_000.0;
    let morceau = |(centre, demi): (f32, f32)| BodyCollider {
        translation: Vec3::new(0.0, 0.0, centre),
        ..boite(
            [4.0, 2.0, demi],
            masse * demi / 6.0,
            ContactMaterial::default(),
        )
    };
    let colliders: Vec<BodyCollider> = if compose {
        vec![BodyCollider {
            shape: Shape::Compound {
                parts: pieces
                    .iter()
                    .map(|&(centre, demi)| crate::CompoundPart {
                        shape: Shape::Cuboid {
                            half_extents: [4.0, 2.0, demi],
                        },
                        translation: Vec3::new(0.0, 0.0, centre),
                        rotation: Quat::IDENTITY,
                    })
                    .collect(),
            },
            density: masse / (8.0 * 4.0 * 2.0 * 6.0),
            material: ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }]
    } else {
        pieces.iter().copied().map(morceau).collect()
    };
    let coque = world
        .add_assembly(BodyKind::Dynamic, Vec3::ZERO, Quat::IDENTITY, &colliders)
        .expect("corps valide");
    world.set_body_identity(coque, VOITURE, 0);
    lancer(&mut world, coque, Vec3::new(0.0, 0.0, vitesse));
    let (recus, _) = impacts(&mut world, 10);
    let apres = world
        .inner
        .bodies
        .get(coque.handle())
        .expect("corps")
        .linvel();
    (recus, apres)
}

// T-1755 : la jointure de deux colliders d'un engin n'est pas une surface (ADR-202, amendement A438). La pile frôlée ne l'arrête
// pas, et aucun choc ne pousse sa tôle le long d'elle-même.
#[test]
fn t1755_un_flanc_en_plusieurs_colliders_glisse_comme_un_seul() {
    for vitesse in [3.0f32, -3.0] {
        let (_, temoin) = coque_contre_une_pile(&[(0.0, 6.0)], false, vitesse);
        for (nom, pieces, compose) in [
            ("bout à bout", [(-3.0, 3.0), (3.0, 3.0)], false),
            (
                "à 4 cm l'un de l'autre",
                [(-3.01, 2.99), (3.01, 2.99)],
                false,
            ),
            ("deux morceaux d'une forme", [(-3.0, 3.0), (3.0, 3.0)], true),
        ] {
            let (recus, apres) = coque_contre_une_pile(&pieces, compose, vitesse);
            eprintln!(
                "{nom} à {vitesse} m/s : {apres}, témoin {temoin}, {} impacts",
                recus.len()
            );
            assert!(
                (apres.z - temoin.z).abs() < 0.05,
                "{nom} à {vitesse} m/s : la coque part à {apres}, d'un seul tenant à {temoin}"
            );
            for recu in &recus {
                let normale = recu.desc.normal_local;
                assert!(
                    normale[2].abs() < 0.5,
                    "{nom} à {vitesse} m/s : un choc de {} J pousse la tôle le long du flanc, {normale:?}",
                    recu.desc.energy
                );
            }
        }
    }
}

/// La tôle de T-1761 à T-1763 : 2 mm, qui plie jusqu'à 30 cm et cède à 10 MPa.
const LIMITE: f32 = 1.0e7;

/// Une caisse très molle dont la tôle est une région, posée sur un sol dur, et ce qu'on pose dessus.
fn caisse_a_region(poids: Option<f32>) -> (PhysicsWorld, BodyId) {
    let mut world = monde(-10.0);
    matieres(&mut world);
    poser(
        &mut world,
        Handle::ABSENT,
        BodyKind::Static,
        Vec3::new(0.0, -1.0, 0.0),
        Quat::IDENTITY,
        &boite([80.0, 1.0, 80.0], 1.0, en(DUR)),
    );
    let half = [1.0, 0.5, 1.0];
    let caisse = poser(
        &mut world,
        VOITURE,
        BodyKind::Dynamic,
        Vec3::new(0.0, 0.5, 0.0),
        Quat::IDENTITY,
        &boite(half, 4000.0, en(TRES_MOU)),
    );
    if let Some(masse) = poids {
        poser(
            &mut world,
            AUTRE,
            BodyKind::Dynamic,
            Vec3::new(0.0, 1.5, 0.0),
            Quat::IDENTITY,
            &boite([0.05, 0.5, 0.05], masse, en(DUR)),
        );
    }
    let cible = ImpactTarget {
        region: 0,
        cells: Some(ImpactCells {
            center: Vec3::ZERO,
            rotation: Quat::IDENTITY,
            half: Vec3::from_array(half),
            resolution: [9, 5, 9],
            thickness: 0.002,
            max_disp: 0.3,
        }),
        ..ImpactTarget::default()
    };
    assert!(world.set_impact_targets(caisse, &[cible]));
    world.set_deform_handoff(true);
    (world, caisse)
}

/// Joue `ticks` ticks et rend ce que le noyau garde de plastique au centre de ces coups-là, qui tombent tous au même endroit.
fn marque(world: &mut PhysicsWorld, ticks: usize) -> (Vec3, Vec<ax_det::impact::KernelImpact>) {
    use ax_det::dent::{Dent, DentLaw, DentMaterial, Lattice};
    let grille =
        Lattice::new([9, 5, 9], [0.0; 3], [1.0, 0.5, 1.0], [0.0, 0.0, 0.0, 1.0]).expect("grille");
    let matiere = DentMaterial {
        hardness_pressure: 1.0e6,
        deformation_resistance: 1.0,
        spread_factor: 1.5,
        thickness_spread: 1.0,
        yield_strength: LIMITE,
        plasticity: 1.0,
    };
    let loi = DentLaw::new(&matiere, 0.002, 0.3, &grille).expect("loi");
    let mut plastique = [0i8; 3];
    let mut recus = Vec::new();
    for _ in 0..ticks {
        world.advance(TICK);
        for rendu in world.take_deform_impacts() {
            if rendu.assembly != VOITURE {
                continue;
            }
            let coup = rendu.impact.kernel();
            let creux = Dent::new(&coup, &loi);
            plastique = creux.strike(&loi, 1.0, [0.0; 3], plastique).plastic;
            recus.push(coup);
        }
    }
    let pas = loi.step();
    (
        Vec3::from_array(plastique.map(|c| ax_det::dequantize_i8(c, pas))),
        recus,
    )
}

// T-1761 : la contrainte d'une charge tenue est celle de tout son creux (R-2287). Jugé seul, chaque pas restait sous la limite
// élastique, et une tôle enfoncée de treize centimètres se redressait toute seule.
#[test]
fn t1761_une_charge_tenue_laisse_sa_marque() {
    let (mut world, _) = caisse_a_region(Some(10_000.0));
    let (marque, coups) = marque(&mut world, 200);
    assert!(!coups.is_empty());
    eprintln!(
        "dix tonnes : {marque} m de plastique, {} coups",
        coups.len()
    );
    assert!(
        marque.y < -0.04 && marque.y.abs() > 10.0 * marque.x.hypot(marque.z),
        "la tôle garde {marque} m sous dix tonnes"
    );
    // Un poids qui ne passe pas la limite élastique ne laisse rien : 5 mm sous 1 200 kg, 5 MPa au plus.
    let (mut world, _) = caisse_a_region(Some(1_200.0));
    let (marque, _) = self::marque(&mut world, 100);
    assert_eq!(marque, Vec3::ZERO);
}

// T-1761 encore : l'aire de chaque pas est celle de tout le creux, 2·π·R·d, jusqu'au disque de l'empreinte. Celle du pas seul,
// quatre fois plus petite ici, quadruplerait la contrainte.
#[test]
fn t1761_l_aire_d_une_charge_tenue_est_celle_de_tout_son_creux() {
    let (mut world, _) = caisse_a_region(Some(1_700.0));
    world.impacts.settings.crush_speed = 0.1;
    let tous: Vec<ResolvedImpact> = (0..100)
        .flat_map(|_| impacts(&mut world, 1).0)
        .filter(|i| i.desc.assembly == VOITURE && i.point.y > 0.5)
        .collect();
    assert!(tous.len() >= 3, "{} pas", tous.len());
    let mut fond = 0.0;
    for (rang, pas) in tous.iter().enumerate() {
        fond += pas.depth;
        let rayon = pas.desc.indenter_radius;
        assert!(fond < rayon * 0.5, "{fond} m : le disque entier");
        let attendue = core::f32::consts::TAU * rayon * fond;
        let aire = pas.desc.contact_area;
        assert!(
            (aire - attendue).abs() < 0.05 * attendue,
            "pas {rang} : {aire} m² sous un creux de {attendue} m²"
        );
    }
}

// T-1762 : la profondeur d'une charge tenue continue au-delà de la moitié du rayon, comme celle d'un choc, jusqu'à la borne de la
// région (R-2287) ; puis plus rien.
#[test]
fn t1762_une_charge_tenue_s_enfonce_jusqu_a_ce_que_l_aire_la_porte_ou_la_borne_de_la_tole() {
    for (masse, borne) in [(10_000.0f32, false), (60_000.0, true)] {
        let (mut world, _) = caisse_a_region(Some(masse));
        let ticks: Vec<Vec<ResolvedImpact>> = (0..200)
            .map(|_| {
                impacts(&mut world, 1)
                    .0
                    .into_iter()
                    .filter(|i| i.desc.assembly == VOITURE && i.point.y > 0.5)
                    .collect()
            })
            .collect();
        let tous: Vec<&ResolvedImpact> = ticks.iter().flatten().collect();
        let fond: f32 = tous.iter().map(|i| i.depth).sum();
        let rayon = tous.first().expect("écrasé").desc.indenter_radius;
        // F / H demandés, 0,01 m² portés par le pied, le reste par l'enfoncement.
        let porte = (masse * 10.0 / 1.0e6 - 0.01) / (core::f32::consts::TAU * rayon);
        let attendu = if borne { 0.3 } else { porte };
        eprintln!("{masse} kg : {fond} m, attendu {attendu} m, rayon {rayon} m");
        assert!(porte > rayon * 0.5 && (porte > 0.3) == borne, "{porte} m");
        assert!(
            (fond - attendu).abs() < 0.15 * attendu,
            "{masse} kg : {fond} m, attendu {attendu} m"
        );
        let dernier = ticks.iter().rposition(|tick| !tick.is_empty());
        assert!(
            dernier < Some(60),
            "{masse} kg : encore au tick {dernier:?}"
        );
    }
}

// T-1779, R-2298 : un engin posé sur une tôle tremble, et chaque secousse compte comme un petit choc. Au fond d'un creux plus profond que
// le sien, elle n'y ajoute presque rien : l'énergie d'un creux croît avec le carré de sa profondeur. Un choc fort, lui, creuse toujours.
#[test]
fn t1779_un_petit_choc_repete_ne_creuse_pas_sans_fin() {
    let (mut world, _) = caisse_a_region(None);
    // Une boule, au milieu d'une maille : elle touche toujours au même point, là où un pied plat touche par un coin puis par l'autre.
    let pied = poser(
        &mut world,
        AUTRE,
        BodyKind::Dynamic,
        Vec3::new(0.125, 1.1, 0.125),
        Quat::IDENTITY,
        &BodyCollider {
            shape: Shape::Ball { radius: 0.1 },
            density: 40.0 / (4.0 / 3.0 * core::f32::consts::PI * 0.001),
            ..boite([0.1; 3], 40.0, en(DUR))
        },
    );
    impacts(&mut world, 20);
    let mut coups = Vec::new();
    for _ in 0..30 {
        lancer(&mut world, pied, Vec3::Y);
        coups.extend(
            impacts(&mut world, 12)
                .0
                .into_iter()
                .filter(|i| i.desc.assembly == VOITURE && i.point.y > 0.5),
        );
    }
    assert!(coups.len() >= 30, "{} coups", coups.len());
    let ajoute: Vec<f32> = coups.iter().map(|i| i.depth * i.gain.sqrt()).collect();
    assert_eq!(coups[0].gain, 1.0, "une tôle intacte prend tout");
    assert_eq!(ajoute[ajoute.len() - 1], 0.0, "encore au dernier coup");
    let fond: f32 = ajoute.iter().sum();
    let energie: f32 = coups.iter().map(|i| i.depth * i.depth).sum::<f32>().sqrt();
    assert!(
        fond > ajoute[0] && fond < 1.05 * energie,
        "{fond} m au fond, l'énergie de tous en creuse {energie}"
    );
    lancer(&mut world, pied, Vec3::new(0.0, -40.0, 0.0));
    let (forts, _) = impacts(&mut world, 3);
    let fort = forts
        .iter()
        .find(|i| i.desc.assembly == VOITURE && i.point.y > 0.5)
        .expect("un choc");
    assert!(
        fort.gain > 0.5,
        "un choc fort creuse toujours : {}",
        fort.gain
    );
}

// T-1763 : le frottement ne creuse pas plus que ce qui appuie (R-2288). Une caisse qui racle le sol à dix mètres par seconde ne
// pousse plus sa tôle le long d'elle-même.
#[test]
fn t1763_racler_ne_pousse_pas_la_tole_le_long_d_elle_meme() {
    let (mut world, caisse) = caisse_a_region(None);
    let _ = marque(&mut world, 20);
    lancer(&mut world, caisse, Vec3::new(10.0, 0.0, 0.0));
    let (marque, coups) = marque(&mut world, 100);
    eprintln!("raclage : {marque} m, {} coups", coups.len());
    for coup in &coups {
        assert!(
            coup.shear_ratio <= 0.51,
            "un coup pousse de côté pour {} de son énergie",
            coup.shear_ratio
        );
    }
    assert!(
        marque.x.hypot(marque.z) <= marque.y.abs() + 0.005,
        "la tôle raclée part de côté : {marque} m"
    );
}
