//! C-35 dans un monde (T-836 à T-848, T-1372 à T-1375) : impacts extérieurs, santé, propagation, étapes, budget, explosion.

use super::*;
use crate::body::{BodyCollider, BodyId, ContactMaterial};
use crate::world::impacts::ImpactTarget;
use crate::{BodyKind, PhysicsConfig, Shape};
use ax_math::Quat;
use ax_model::dm::damage::part_stage;

const TICK: f32 = 1.0 / 20.0;
const VOITURE: Handle = Handle::new(5, 1);
const AUTRE: Handle = Handle::new(6, 1);

/// Un impact extérieur ne donne au dommage que la part que le matériau garde (`energy_absorption`, 0,5 par défaut, ADR-235) :
/// les essais la rétablissent pour parler de l'énergie que C-35 reçoit.
const ABSORPTION: f32 = 0.5;

fn monde() -> PhysicsWorld {
    let mut config = PhysicsConfig::new(1.0 / 60.0, 4).expect("configuration valide");
    config.gravity = Vec3::ZERO;
    PhysicsWorld::new(config)
}

fn boite(centre: [f32; 3], demi: [f32; 3], masse: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid { half_extents: demi },
        density: masse / (8.0 * demi[0] * demi[1] * demi[2]),
        material: ContactMaterial::default(),
        translation: Vec3::from_array(centre),
        rotation: Quat::IDENTITY,
    }
}

fn part(santé: f32, propagation: f32, parent: u16) -> PartProfile {
    PartProfile {
        desc: PartDamageDesc {
            max_health: santé,
            propagation,
            ..PartDamageDesc::NONE
        },
        parent,
        material: NONE_U16,
    }
}

/// Une assembly à trois colliders alignés sur x — la porte, le montant, le châssis — chacun sa part : 2, 1, 0.
fn voiture(world: &mut PhysicsWorld, handle: Handle, parts: Vec<PartProfile>) -> BodyId {
    let id = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[
                boite([0.0, 0.0, 0.0], [1.0, 0.5, 1.0], 1000.0),
                boite([3.0, 0.0, 0.0], [1.0, 0.5, 1.0], 100.0),
                boite([6.0, 0.0, 0.0], [1.0, 0.5, 1.0], 100.0),
            ],
        )
        .expect("corps valide");
    world.set_body_identity(id, handle, 0);
    let targets: Vec<ImpactTarget> = (0..3)
        .map(|part| ImpactTarget {
            part,
            ..ImpactTarget::default()
        })
        .collect();
    assert!(world.set_impact_targets(id, &targets));
    assert!(world.set_damage_profile(
        handle,
        DamageProfile {
            zones: Vec::new(),
            parts
        }
    ));
    id
}

fn coup(handle: Handle, x: f64, energy: f32) -> ExternalImpact {
    ExternalImpact {
        assembly: handle,
        point: [x, 0.5, 0.0],
        normal: [0.0, 1.0, 0.0],
        energy: energy / ABSORPTION,
        contact_area: 0.0,
        effective_mass: 0.0,
        source_id: u16::MAX,
        origin: ImpactOrigin::Api as u8,
        flags: impact_flags::BLUNT,
        author: 7,
    }
}

/// Joue un tick et rend ce que C-35 en a dit.
fn tick(world: &mut PhysicsWorld) -> (Vec<PartDamageReport>, DamageCounters) {
    world.advance(TICK);
    world.take_damage()
}

fn sante(world: &PhysicsWorld, handle: Handle, part: usize) -> f32 {
    world.part_health(handle).expect("assembly connue")[part].0
}

#[test]
fn t1372_un_impact_abime_la_sante_de_sa_part_et_change_son_etape() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    // 100 000 J sur une part de 100 points à 5 000 J le point : 20 points, il reste 0,8.
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    world.advance(TICK);
    // C-45 refait les colliders de la part qui change d'étape : la liste est lue sans vider les rapports.
    let stage = world.part_health(VOITURE).expect("assembly connue")[0].1;
    assert_eq!(world.stage_changes(), vec![(VOITURE, 0, stage)]);
    let (rapports, compte) = world.take_damage();
    assert_eq!((compte.processed, compte.deferred), (1, 0));
    assert_eq!(rapports.len(), 1);
    assert!(world.stage_changes().is_empty(), "rien après la lecture");
    let r = rapports[0];
    assert_eq!(
        (r.part, r.from, r.to, r.author),
        (0, 0, part_stage::SCRATCHED, 7)
    );
    assert!((r.health - 0.8).abs() < 1.0e-3, "{}", r.health);
    assert!((sante(&world, VOITURE, 0) - 0.8).abs() < 1.0e-3);
    // Les deux autres parts n'ont rien reçu.
    assert_eq!(sante(&world, VOITURE, 1), 1.0);
    // Un second coup de 200 000 J (40 points) : 0,4, endommagée ; le rapport garde l'étape d'avant le tick.
    world.queue_external_impact(coup(VOITURE, 0.0, 2.0e5));
    let (rapports, _) = tick(&mut world);
    assert_eq!(
        (rapports[0].from, rapports[0].to),
        (part_stage::SCRATCHED, part_stage::DAMAGED)
    );
    assert!(
        (rapports[0].health - 0.4).abs() < 1.0e-3,
        "{}",
        rapports[0].health
    );
    // Un coup qui dépasse tout : la santé s'arrête à zéro, jamais en dessous, et la part est détruite.
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e8));
    let (rapports, _) = tick(&mut world);
    assert_eq!(rapports[0].to, part_stage::DESTROYED);
    assert_eq!(rapports[0].health, 0.0);
    // Un tick sans impact ne rapporte rien.
    assert!(tick(&mut world).0.is_empty());
}

#[test]
fn t1372_une_part_sans_sante_n_a_ni_etape_ni_rapport_mais_garde_son_energie() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(0.0, 0.0, NONE_U16); 3]);
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    let (rapports, compte) = tick(&mut world);
    assert!(rapports.is_empty());
    assert_eq!(compte.processed, 1);
    let (structure, surface) = world.part_energies(VOITURE, 0).expect("part connue");
    assert!(
        structure + surface > 0.0,
        "l'énergie de structure et d'usure se compte quand même"
    );
}

// T-843 : le dommage se propage à la part parente, à une profondeur plafonnée.
#[test]
fn t1373_la_propagation_suit_les_parents_et_s_arrete_a_la_profondeur_maximale() {
    // 2 → 1 → 0, chacune transmet la moitié.
    let chaine = vec![
        part(100.0, 0.5, NONE_U16),
        part(100.0, 0.5, 0),
        part(100.0, 0.5, 1),
    ];
    let mut world = monde();
    voiture(&mut world, VOITURE, chaine.clone());
    world.queue_external_impact(coup(VOITURE, 6.0, 1.0e5));
    let (rapports, compte) = tick(&mut world);
    // La part frappée (2) perd 20 points ; sa parente (1) 10 ; l'aïeule (0) 5.
    let pertes: Vec<f32> = (0..3).map(|p| 1.0 - sante_de(&world, p)).collect();
    assert!((pertes[2] - 0.2).abs() < 1.0e-3, "{pertes:?}");
    assert!((pertes[1] - 0.1).abs() < 1.0e-3, "{pertes:?}");
    assert!((pertes[0] - 0.05).abs() < 1.0e-3, "{pertes:?}");
    assert_eq!(compte.propagated, 2);
    assert_eq!(rapports.len(), 3);

    // Profondeur 1 : l'aïeule n'est pas atteinte (R-1150).
    let mut world = monde();
    voiture(&mut world, VOITURE, chaine);
    world.set_damage_settings(DamageSettings {
        max_depth: 1,
        ..DamageSettings::default()
    });
    world.queue_external_impact(coup(VOITURE, 6.0, 1.0e5));
    let (rapports, compte) = tick(&mut world);
    assert_eq!(compte.propagated, 1);
    assert_eq!(rapports.len(), 2);
    assert_eq!(sante_de(&world, 0), 1.0);

    fn sante_de(world: &PhysicsWorld, part: usize) -> f32 {
        sante(world, VOITURE, part)
    }
}

#[test]
fn t1373_une_part_sans_propagation_ne_transmet_rien() {
    let mut world = monde();
    voiture(
        &mut world,
        VOITURE,
        vec![
            part(100.0, 0.0, NONE_U16),
            part(100.0, 0.0, 0),
            part(100.0, 0.0, 1),
        ],
    );
    world.queue_external_impact(coup(VOITURE, 6.0, 1.0e5));
    let (rapports, compte) = tick(&mut world);
    assert_eq!((rapports.len(), compte.propagated), (1, 0));
}

#[test]
fn t1374_la_sante_rendue_remonte_l_etape_avec_hysteresis_et_set_part_health_la_pose() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    // 0,6 de santé : 40 points = 200 000 J → endommagée (seuil 0,65).
    world.queue_external_impact(coup(VOITURE, 0.0, 2.0e5));
    tick(&mut world);
    assert_eq!(
        world.part_health(VOITURE).unwrap()[0].1,
        part_stage::DAMAGED
    );
    // 0,66 : au-dessus du seuil, pas assez pour l'hystérésis (0,02) : l'étape ne remonte pas.
    assert!(world.set_part_health(VOITURE, Some(0), 0.66));
    assert_eq!(
        world.part_health(VOITURE).unwrap()[0].1,
        part_stage::DAMAGED
    );
    // 0,68 dépasse seuil + hystérésis : elle remonte d'une étape.
    assert!(world.set_part_health(VOITURE, Some(0), 0.68));
    assert_eq!(
        world.part_health(VOITURE).unwrap()[0].1,
        part_stage::SCRATCHED
    );
    // Toutes à la fois, pleine santé : intactes.
    assert!(world.set_part_health(VOITURE, None, 1.0));
    assert!(world
        .part_health(VOITURE)
        .unwrap()
        .iter()
        .all(|&(fraction, stage)| fraction == 1.0 && stage == part_stage::INTACT));
    // Refus : une fraction hors de [0, 1], une part hors table, une assembly inconnue.
    assert!(!world.set_part_health(VOITURE, Some(0), 1.5));
    assert!(!world.set_part_health(VOITURE, Some(9), 0.5));
    assert!(!world.set_part_health(AUTRE, None, 0.5));
}

#[test]
fn t1374_une_part_qui_saute_des_etapes_rapporte_l_etape_d_avant_et_celle_d_apres() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    // 90 points d'un coup : de intacte à gravement endommagée (reste 0,1 < 0,30), sans passer par un tick de chaque étape.
    world.queue_external_impact(coup(VOITURE, 0.0, 4.5e5));
    let (rapports, _) = tick(&mut world);
    assert_eq!(
        (rapports[0].from, rapports[0].to),
        (part_stage::INTACT, part_stage::HEAVY)
    );
}

#[test]
fn t1375_le_budget_reporte_sans_rien_perdre_et_la_file_pleine_fond_sans_perdre_d_energie() {
    // Une assembly servie par tick : les autres attendent leur tour, dans l'ordre.
    let mut world = monde();
    let reglages = DamageSettings {
        max_assemblies: 1,
        ..DamageSettings::default()
    };
    world.set_damage_settings(reglages);
    let handles: Vec<Handle> = (0..3).map(|rang| Handle::new(10 + rang, 1)).collect();
    for (rang, handle) in handles.iter().enumerate() {
        let id = world
            .add_assembly(
                BodyKind::Dynamic,
                Vec3::new(0.0, 50.0 * rang as f32, 0.0),
                Quat::IDENTITY,
                &[boite([0.0; 3], [1.0, 0.5, 1.0], 1000.0)],
            )
            .unwrap();
        world.set_body_identity(id, *handle, 0);
        assert!(world.set_impact_targets(id, &[ImpactTarget::default()]));
        assert!(world.set_damage_profile(
            *handle,
            DamageProfile {
                zones: Vec::new(),
                parts: vec![part(100.0, 0.0, NONE_U16)]
            }
        ));
        world.queue_external_impact(ExternalImpact {
            point: [0.0, 50.0 * rang as f64 + 0.5, 0.0],
            ..coup(*handle, 0.0, 1.0e5)
        });
    }
    let (premier, compte) = tick(&mut world);
    assert_eq!(
        (premier.len(), compte.processed, compte.deferred),
        (1, 1, 2)
    );
    let (second, compte) = tick(&mut world);
    assert_eq!((second.len(), compte.processed, compte.deferred), (1, 1, 1));
    let (troisieme, compte) = tick(&mut world);
    assert_eq!(
        (troisieme.len(), compte.processed, compte.deferred),
        (1, 1, 0)
    );
    // Chacune a été servie une fois, aucune deux : la rotation est équitable.
    let mut servies: Vec<u32> = [premier[0], second[0], troisieme[0]]
        .iter()
        .map(|r| r.assembly.index)
        .collect();
    servies.sort_unstable();
    assert_eq!(servies, vec![10, 11, 12]);
    for handle in &handles {
        assert!((sante(&world, *handle, 0) - 0.8).abs() < 1.0e-3);
    }

    // File pleine : le troisième impact se fond dans le plus fort, énergie sommée, compté.
    let mut world = monde();
    world.set_damage_settings(DamageSettings {
        queue_max: 2,
        max_assemblies: 0,
        ..DamageSettings::default()
    });
    voiture(&mut world, VOITURE, vec![part(1000.0, 0.0, NONE_U16); 3]);
    // Trois parts, donc trois impacts que C-41 ne fond pas en un : il en vient trois à la file de deux.
    for (x, energie) in [(0.0, 1.0e5), (3.0, 3.0e5), (6.0, 2.0e5)] {
        world.queue_external_impact(coup(VOITURE, x, energie));
    }
    let (_, compte) = tick(&mut world);
    assert_eq!(compte.forced_merges, 1, "un impact fondu, aucun perdu");
    assert_eq!(world.damage_queued(), 2);
    // Rien n'a été servi : le tick suivant sert les deux impacts restants, dont celui qui a reçu l'énergie fondue. Les 600 000 J
    // des trois coups sont tous là : 120 points de vie sur 3 000.
    world.set_damage_settings(DamageSettings {
        queue_max: 2,
        ..DamageSettings::default()
    });
    let (rapports, compte) = tick(&mut world);
    assert_eq!(
        (rapports.len(), compte.processed, world.damage_queued()),
        (2, 2, 0)
    );
    let perdu: f32 = (0..3).map(|part| 1.0 - sante(&world, VOITURE, part)).sum();
    assert!((perdu - 0.12).abs() < 1.0e-3, "{perdu}");
}

#[test]
fn t1375_un_budget_de_temps_epuise_reporte_le_reste_et_n_en_perd_rien() {
    let mut world = monde();
    world.set_damage_settings(DamageSettings {
        budget_ns: 1,
        ..DamageSettings::default()
    });
    voiture(&mut world, VOITURE, vec![part(1000.0, 0.0, NONE_U16); 3]);
    for x in [0.0, 3.0, 6.0] {
        world.queue_external_impact(coup(VOITURE, x, 1.0e5));
    }
    // Un impact passe toujours ; le budget d'une nanoseconde coupe là, le reste attend.
    let (rapports, compte) = tick(&mut world);
    assert_eq!(
        (rapports.len(), compte.processed, compte.deferred),
        (1, 1, 2)
    );
    // Sans budget (0), les deux autres passent au tick suivant : 20 points sur 1 000 chacun.
    world.set_damage_settings(DamageSettings {
        budget_ns: 0,
        ..DamageSettings::default()
    });
    let (rapports, compte) = tick(&mut world);
    assert_eq!(
        (rapports.len(), compte.processed, compte.deferred),
        (2, 2, 0)
    );
    for part in 0..3 {
        assert!((sante(&world, VOITURE, part) - 0.98).abs() < 1.0e-3);
    }
}

/// Une assembly à une part, posée à `hauteur` pour que ses coups ne touchent qu'elle.
fn solo(world: &mut PhysicsWorld, handle: Handle, hauteur: f32) {
    let id = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur, 0.0),
            Quat::IDENTITY,
            &[boite([0.0; 3], [1.0, 0.5, 1.0], 1000.0)],
        )
        .unwrap();
    world.set_body_identity(id, handle, 0);
    assert!(world.set_impact_targets(id, &[ImpactTarget::default()]));
    assert!(world.set_damage_profile(
        handle,
        DamageProfile {
            zones: Vec::new(),
            parts: vec![part(100.0, 0.0, NONE_U16)]
        }
    ));
}

fn coup_solo(handle: Handle, hauteur: f64) -> ExternalImpact {
    ExternalImpact {
        point: [0.0, hauteur + 0.5, 0.0],
        ..coup(handle, 0.0, 1.0e5)
    }
}

#[test]
fn t1375_la_rotation_reprend_apres_la_derniere_assembly_servie() {
    let mut world = monde();
    world.set_damage_settings(DamageSettings {
        max_assemblies: 1,
        ..DamageSettings::default()
    });
    let (a, b) = (Handle::new(10, 1), Handle::new(11, 1));
    solo(&mut world, a, 0.0);
    solo(&mut world, b, 50.0);
    world.queue_external_impact(coup_solo(a, 0.0));
    world.queue_external_impact(coup_solo(b, 50.0));
    let premier = tick(&mut world).0;
    assert_eq!(premier[0].assembly.index, 10);
    // `a` a de nouveau un impact, `b` attend le sien depuis un tick : c'est le tour de `b`, pas celui de `a`.
    world.queue_external_impact(coup_solo(a, 0.0));
    let second = tick(&mut world).0;
    assert_eq!(second[0].assembly.index, 11);
    let troisieme = tick(&mut world).0;
    assert_eq!(troisieme[0].assembly.index, 10);
}

#[test]
fn t1372_les_energies_de_structure_et_d_usure_se_cumulent_d_un_tick_a_l_autre() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    tick(&mut world);
    let (structure, usure) = world.part_energies(VOITURE, 0).expect("part connue");
    assert!(structure > 0.0 && usure > 0.0, "{structure} {usure}");
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    tick(&mut world);
    let (structure_2, usure_2) = world.part_energies(VOITURE, 0).expect("part connue");
    assert!(
        structure_2 > structure * 1.5,
        "{structure} puis {structure_2}"
    );
    assert!(usure_2 > usure * 1.5, "{usure} puis {usure_2}");
}

#[test]
fn t1372_deux_coups_du_meme_tick_sur_une_part_font_un_rapport_a_l_energie_sommee() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    // Deux points éloignés de la même part : C-41 ne les fond pas.
    world.queue_external_impact(coup(VOITURE, -0.9, 1.0e5));
    world.queue_external_impact(ExternalImpact {
        author: 9,
        ..coup(VOITURE, 0.9, 2.0e5)
    });
    let (rapports, compte) = tick(&mut world);
    assert_eq!((rapports.len(), compte.processed), (1, 2));
    let r = rapports[0];
    assert!((r.energy - 3.0e5).abs() < 3.0e2, "{}", r.energy);
    // Le rapport garde l'auteur et la source du dernier impact servi.
    assert_eq!(r.author, 9);
}

#[test]
fn t1372_la_sante_ne_descend_pas_sous_zero_et_la_poser_a_zero_ne_dit_rien() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e8));
    assert_eq!(tick(&mut world).0[0].health, 0.0);
    // Détruite, à zéro : la reposer à zéro ne change rien, donc ne rapporte rien (une santé négative le ferait).
    assert!(world.set_part_health(VOITURE, Some(0), 0.0));
    assert!(world.take_damage().0.is_empty());
}

#[test]
fn t1372_le_dommage_rend_au_champ_ce_qu_il_a_arrondi_et_compte_ce_qui_n_a_pas_de_region() {
    let mut world = monde();
    let id = voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    world.set_deform_handoff(true);
    // Sans région : jugé, compté, pas rendu.
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    let (_, compte) = tick(&mut world);
    assert_eq!(compte.no_region, 1);
    assert!(world.take_deform_impacts().is_empty());
    // Avec une région : rendu une fois, sa région dans les entiers.
    let cibles: Vec<ImpactTarget> = (0..3)
        .map(|part| ImpactTarget {
            part,
            region: 2,
            ..ImpactTarget::default()
        })
        .collect();
    assert!(world.set_impact_targets(id, &cibles));
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    let (_, compte) = tick(&mut world);
    assert_eq!(compte.no_region, 0);
    let rendus = world.take_deform_impacts();
    assert_eq!(rendus.len(), 1);
    assert_eq!(
        (
            rendus[0].assembly,
            rendus[0].part,
            rendus[0].impact.codes().region
        ),
        (VOITURE, 0, 2)
    );
    // La chaleur ne cabosse pas : aucune énergie de déformation, rien à rendre ni à compter.
    world.queue_external_impact(ExternalImpact {
        flags: impact_flags::THERMAL,
        origin: ImpactOrigin::Fire as u8,
        ..coup(VOITURE, 0.0, 1.0e5)
    });
    let (rapports, compte) = tick(&mut world);
    assert_eq!((rapports.len(), compte.no_region), (1, 0));
    assert!(world.take_deform_impacts().is_empty());
    // Personne ne les retient : ils sont arrondis, comptés, et rien ne s'amasse.
    world.set_deform_handoff(false);
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    tick(&mut world);
    assert!(world.take_deform_impacts().is_empty());
}

#[test]
fn t1376_une_explosion_echantillonne_l_enveloppe_et_un_abri_interne_reduit_l_energie() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(1.0e6, 0.0, NONE_U16); 3]);
    let centre = [0.0, 3.0, 0.0];
    let explosion = QueueExplosion {
        dimension: 0,
        center: centre,
        energy: 1.0e6,
        diameter: 30.0,
        author: 3,
        source: u16::MAX,
    };
    let echantillons = world.explode(&explosion);
    // K = clamp(surface apparente / damage.explosion_sample_area, 4, 64) : plus d'un point, jamais plus de 64 par assembly.
    assert!((4..=64).contains(&echantillons), "{echantillons}");
    let (rapports, compte) = tick(&mut world);
    assert!(compte.processed >= 1 && !rapports.is_empty());
    assert!(rapports.iter().all(|r| r.author == 3));
    let recu: f32 = rapports.iter().map(|r| r.energy).sum();
    assert!(recu > 0.0 && recu <= explosion.energy * 1.0001, "{recu}");

    // L'énergie ne dépasse jamais celle du centre, et une explosion hors de portée n'émet rien.
    let mut loin = monde();
    voiture(&mut loin, VOITURE, vec![part(1.0e6, 0.0, NONE_U16); 3]);
    assert_eq!(
        loin.explode(&QueueExplosion {
            center: [0.0, 500.0, 0.0],
            ..explosion
        }),
        0
    );
    // Une explosion sans énergie ou sans portée n'émet rien non plus.
    assert_eq!(
        loin.explode(&QueueExplosion {
            energy: 0.0,
            ..explosion
        }),
        0
    );
    assert_eq!(
        loin.explode(&QueueExplosion {
            diameter: f32::NAN,
            ..explosion
        }),
        0
    );

    // L'abri : sans occlusion interne (0), la part cachée derrière une autre reçoit moins qu'avec 1.
    let recu_avec = |abri: f32| {
        let mut world = monde();
        world.set_damage_settings(DamageSettings {
            explosion_occlusion: abri,
            ..DamageSettings::default()
        });
        voiture(&mut world, VOITURE, vec![part(1.0e6, 0.0, NONE_U16); 3]);
        // Centre dans l'axe des colliders, côté châssis : la porte est cachée derrière le montant.
        world.explode(&QueueExplosion {
            center: [-8.0, 0.0, 0.0],
            ..explosion
        });
        tick(&mut world).0.iter().map(|r| r.energy).sum::<f32>()
    };
    let (couvert, ouvert) = (recu_avec(0.0), recu_avec(1.0));
    assert!(
        couvert > 0.0 && couvert < ouvert,
        "couvert {couvert} < ouvert {ouvert}"
    );
}

#[test]
fn t1376_le_dommage_ne_tourne_ni_au_client_ni_desactive() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    world.set_damage_settings(DamageSettings {
        enabled: false,
        ..DamageSettings::default()
    });
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    let (rapports, compte) = tick(&mut world);
    assert!(rapports.is_empty());
    assert_eq!(compte.processed, 0);
    assert_eq!(sante(&world, VOITURE, 0), 1.0);
}

/// Une assembly longue de trois pièces alignées sur x (1 m de côté, à -2, 0 et 2) : les deux premières sont la part 0, la
/// dernière la part 1. C'est la caisse d'essai du GameTest d'explosion.
fn rangee(world: &mut PhysicsWorld) {
    let id = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[
                boite([0.0, 0.0, 0.0], [0.5, 0.5, 0.5], 1000.0),
                boite([-2.0, 0.0, 0.0], [0.5, 0.5, 0.5], 100.0),
                boite([2.0, 0.0, 0.0], [0.5, 0.5, 0.5], 100.0),
            ],
        )
        .expect("corps valide");
    world.set_body_identity(id, VOITURE, 0);
    let cibles = [0u16, 0, 1].map(|part| ImpactTarget {
        part,
        ..ImpactTarget::default()
    });
    assert!(world.set_impact_targets(id, &cibles));
    assert!(world.set_damage_profile(
        VOITURE,
        DamageProfile {
            zones: Vec::new(),
            parts: vec![part(2.0, 0.5, NONE_U16), part(1.0, 0.5, NONE_U16)]
        }
    ));
}

/// Une assembly d'un seul collider, à `hauteur` : ce qu'il faut pour que deux assemblies ne se touchent pas.
fn seule(world: &mut PhysicsWorld, handle: Handle, hauteur: f32, vie: f32) {
    let id = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, hauteur, 0.0),
            Quat::IDENTITY,
            &[boite([0.0; 3], [1.0, 0.5, 1.0], 1000.0)],
        )
        .unwrap();
    world.set_body_identity(id, handle, 0);
    assert!(world.set_impact_targets(id, &[ImpactTarget::default()]));
    assert!(world.set_damage_profile(
        handle,
        DamageProfile {
            zones: Vec::new(),
            parts: vec![part(vie, 0.0, NONE_U16)]
        }
    ));
}

#[test]
fn t1376_une_explosion_voisine_abime_une_assembly_longue_et_sa_portee_doit_atteindre_ses_pieces() {
    // Ce que Java envoie pour une explosion de rayon 3 qui a infligé 10 points à une assembly vue à moitié, à 2,06 bloc de sa
    // position, dont le centre est celui que l'événement de Minecraft a annoncé : portée 5,93, 160 kJ au centre.
    let mut world = monde();
    rangee(&mut world);
    let annoncee = QueueExplosion {
        dimension: 0,
        center: [0.0, 0.5, 2.0],
        energy: 160_000.0,
        diameter: 5.93,
        author: 0,
        source: u16::MAX,
    };
    assert!(world.explode(&annoncee) > 0);
    let (rapports, _) = tick(&mut world);
    let pire = rapports.iter().map(|r| r.to).max().unwrap_or(0);
    assert!(
        pire >= part_stage::SCRATCHED,
        "l'explosion abîme une part : étape {pire}"
    );

    // Le centre de la boîte, distance nulle, et les mêmes 10 points sans leur exposition : portée 1,29, plus courte que la
    // demi-longueur de l'assembly. Aucune pièce n'est atteinte, l'explosion ne produit pas un impact : c'est ce que Java
    // envoyait quand la source n'avait pas de position, et ce que le GameTest d'explosion a vu à 0 étape.
    let mut world = monde();
    rangee(&mut world);
    let au_centre = QueueExplosion {
        center: [0.0, 0.0, 0.0],
        energy: 50_000.0,
        diameter: 1.286,
        ..annoncee
    };
    assert_eq!(world.explode(&au_centre), 0);
    assert!(tick(&mut world).0.is_empty());
}

/// L'énergie de déformation que C-42 recevra, relue de ses entiers (`E_def`, 24 bits hauts d'un `f32`).
fn energie_au_champ(world: &mut PhysicsWorld) -> Vec<f32> {
    world
        .take_deform_impacts()
        .iter()
        .map(|rendu| f32::from_bits(rendu.impact.codes().deform_energy << 8))
        .collect()
}

/// Une voiture dont chaque collider vise une région, avec le champ qui retient les impacts arrondis.
fn voiture_a_region(world: &mut PhysicsWorld) {
    let id = voiture(world, VOITURE, vec![part(100.0, 1.0, NONE_U16); 3]);
    let cibles: Vec<ImpactTarget> = (0..3)
        .map(|part| ImpactTarget {
            part,
            region: 0,
            ..ImpactTarget::default()
        })
        .collect();
    assert!(world.set_impact_targets(id, &cibles));
    world.set_deform_handoff(true);
}

#[test]
fn t1501_un_jugement_refuse_ou_reduit_l_energie_et_le_champ_recoit_la_valeur_reduite() {
    let mut world = monde();
    voiture_a_region(&mut world);
    // Sans jugement : la référence.
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    let (rapports, _) = tick(&mut world);
    let reference = (rapports[0].energy, energie_au_champ(&mut world)[0]);
    assert!(reference.0 > 0.0 && reference.1 > 0.0);
    // Refusé : ni santé, ni rapport, ni creux, et l'impact est tout de même compté comme traité.
    let avant = sante(&world, VOITURE, 0);
    assert!(world.set_damage_gate(VOITURE, 0.0));
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    let (rapports, compte) = tick(&mut world);
    assert!(rapports.is_empty());
    assert_eq!(compte.processed, 1);
    assert_eq!(sante(&world, VOITURE, 0), avant);
    assert!(energie_au_champ(&mut world).is_empty());
    // Réduit de moitié : l'énergie du rapport et celle du champ suivent, à l'arrondi du réseau près.
    assert!(world.set_damage_gate(VOITURE, 0.5));
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    let (rapports, _) = tick(&mut world);
    assert!((rapports[0].energy - reference.0 * 0.5).abs() < reference.0 * 1.0e-3);
    let champ = energie_au_champ(&mut world)[0];
    assert!(
        (champ - reference.1 * 0.5).abs() < reference.1 * 1.0e-3,
        "{champ} contre {}",
        reference.1 * 0.5
    );
}

#[test]
fn t1501_un_jugement_ne_vaut_que_pour_son_tick_et_un_facteur_de_un_le_retire() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    assert!(world.set_damage_gate(VOITURE, 0.0));
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    assert!(tick(&mut world).0.is_empty());
    // Le tick d'après n'a plus de jugement : le même coup abîme.
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    assert_eq!(tick(&mut world).0.len(), 1);
    // Un jugement rendu puis annulé par 1 avant le pas ne change rien.
    assert!(world.set_damage_gate(VOITURE, 0.0));
    assert!(world.set_damage_gate(VOITURE, 1.0));
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    assert_eq!(tick(&mut world).0.len(), 1);
    // Une assembly inconnue n'a pas de jugement à recevoir.
    assert!(!world.set_damage_gate(AUTRE, 0.5));
}

#[test]
fn t1501_un_jugement_pose_pendant_que_le_dommage_est_coupe_ne_survit_pas_a_sa_reactivation() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    world.set_damage_settings(DamageSettings {
        enabled: false,
        ..DamageSettings::default()
    });
    assert!(world.set_damage_gate(VOITURE, 0.0));
    tick(&mut world);
    // Le dommage revient : le refus d'hier ne vaut plus, le coup abîme.
    world.set_damage_settings(DamageSettings::default());
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    assert_eq!(tick(&mut world).0.len(), 1);
}

#[test]
fn t1501_le_jugement_d_une_assembly_ne_touche_pas_ses_voisines() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    let autre = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.0, 20.0),
            Quat::IDENTITY,
            &[boite([0.0, 0.0, 0.0], [1.0, 0.5, 1.0], 1000.0)],
        )
        .expect("corps valide");
    world.set_body_identity(autre, AUTRE, 0);
    assert!(world.set_impact_targets(
        autre,
        &[ImpactTarget {
            part: 0,
            ..ImpactTarget::default()
        }]
    ));
    assert!(world.set_damage_profile(
        AUTRE,
        DamageProfile {
            zones: Vec::new(),
            parts: vec![part(100.0, 0.0, NONE_U16)]
        }
    ));
    assert!(world.set_damage_gate(VOITURE, 0.0));
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    world.queue_external_impact(ExternalImpact {
        point: [0.0, 0.5, 20.0],
        ..coup(AUTRE, 0.0, 1.0e5)
    });
    let (rapports, _) = tick(&mut world);
    assert_eq!(rapports.len(), 1);
    assert_eq!(rapports[0].assembly, AUTRE);
}

#[test]
fn t1502_les_multiplicateurs_de_la_dimension_reglent_bosses_sante_et_arrachement_chacun_a_part() {
    let mesure = |scales: Option<[f32; 3]>| {
        let mut world = monde();
        voiture_a_region(&mut world);
        if let Some(scales) = scales {
            world.set_damage_scales(scales);
        }
        world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
        let (rapports, _) = tick(&mut world);
        let champ = energie_au_champ(&mut world);
        let (structure, _) = world.part_energies(VOITURE, 0).expect("part connue");
        // La propagation de 1 envoie à la parente : ici sans parent, donc rien de plus.
        (
            sante(&world, VOITURE, 0),
            champ.first().copied().unwrap_or(0.0),
            structure,
            rapports[0].energy,
        )
    };
    let base = mesure(None);
    assert!(base.0 < 1.0 && base.1 > 0.0 && base.2 > 0.0);
    // Les bosses : seul le champ bouge, la santé et la structure restent.
    let bosses = mesure(Some([0.5, 1.0, 1.0]));
    assert!((bosses.1 - base.1 * 0.5).abs() < base.1 * 1.0e-3);
    assert_eq!((bosses.0, bosses.2, bosses.3), (base.0, base.2, base.3));
    // La santé : deux fois plus solide, la moitié des points perdus ; le champ et la structure restent.
    let solide = mesure(Some([1.0, 0.5, 1.0]));
    assert!(((1.0 - solide.0) - (1.0 - base.0) * 0.5).abs() < 1.0e-4);
    assert_eq!((solide.1, solide.2, solide.3), (base.1, base.2, base.3));
    // L'arrachement : l'énergie de structure seule.
    let arrachement = mesure(Some([1.0, 1.0, 0.25]));
    assert!((arrachement.2 - base.2 * 0.25).abs() < base.2 * 1.0e-6);
    assert_eq!(
        (arrachement.0, arrachement.1, arrachement.3),
        (base.0, base.1, base.3)
    );
    // Zéro : plus de bosse du tout, plus de santé perdue ; la structure se tait.
    let rien = mesure(Some([0.0, 0.0, 0.0]));
    assert_eq!((rien.0, rien.1, rien.2), (1.0, 0.0, 0.0));
    // Plus fort que 1 : l'effet est multiplié ; un retour à 1 rend la référence.
    let fragile = mesure(Some([2.0, 4.0, 3.0]));
    assert!((fragile.1 - base.1 * 2.0).abs() < base.1 * 1.0e-3);
    assert!(((1.0 - fragile.0) - (1.0 - base.0) * 4.0).abs() < 1.0e-3);
    assert!((fragile.2 - base.2 * 3.0).abs() < base.2 * 1.0e-6);
    assert_eq!(mesure(Some([1.0, 1.0, 1.0])), base);
}

#[test]
fn t1502_l_arrachement_suit_aussi_la_propagation_a_la_part_parente() {
    let mesure = |tear: f32| {
        let mut world = monde();
        // La part 0 transmet tout à la part 1.
        voiture(
            &mut world,
            VOITURE,
            vec![
                part(100.0, 1.0, 1),
                part(100.0, 0.0, NONE_U16),
                part(100.0, 0.0, NONE_U16),
            ],
        );
        world.set_damage_scales([1.0, 1.0, tear]);
        world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
        tick(&mut world);
        world.part_energies(VOITURE, 1).expect("part connue").0
    };
    let (base, moitie) = (mesure(1.0), mesure(0.5));
    assert!(base > 0.0);
    assert!((moitie - base * 0.5).abs() < base * 1.0e-6);
}

#[test]
fn t1469_vider_la_file_repartit_tout_sans_budget_avant_de_sauver() {
    let mut world = monde();
    world.set_damage_settings(DamageSettings {
        max_assemblies: 1,
        ..DamageSettings::default()
    });
    seule(&mut world, VOITURE, 0.0, 100.0);
    seule(&mut world, AUTRE, 50.0, 100.0);
    for (handle, hauteur) in [(VOITURE, 0.5), (AUTRE, 50.5)] {
        world.queue_external_impact(ExternalImpact {
            point: [0.0, hauteur, 0.0],
            ..coup(handle, 0.0, 1.0e5)
        });
    }
    let (premier, compte) = tick(&mut world);
    assert_eq!(
        (premier.len(), compte.deferred),
        (1, 1),
        "une servie, une attend"
    );
    let attente = if premier[0].assembly == VOITURE {
        AUTRE
    } else {
        VOITURE
    };
    assert_eq!(sante(&world, attente, 0), 1.0, "rien n'est encore réparti");
    assert_eq!(world.damage_queued(), 1);
    // La sauvegarde vide la file de l'assembly qu'elle écrit, sans toucher à celle des autres.
    assert_eq!(world.flush_damage(attente), 1);
    assert_eq!(world.damage_queued(), 0);
    assert!((sante(&world, attente, 0) - 0.8).abs() < 1.0e-3);
    assert_eq!(world.flush_damage(attente), 0, "rien de plus à répartir");
    // Les rapports de la répartition sont ceux du tick suivant, comme pour toute répartition.
    let (rapports, compte) = world.take_damage();
    assert!(
        rapports.iter().any(|r| r.assembly == attente),
        "{rapports:?}"
    );
    assert_eq!(compte.processed, 1, "l'impact vidé est compté comme traité");
    // Une assembly inconnue ou sans dommage déclaré n'a rien à vider.
    assert_eq!(world.flush_damage(Handle::new(99, 1)), 0);
}

#[test]
fn t1469_l_etat_d_une_part_se_rend_tel_quel_sans_plafond_d_energie_et_sans_hysteresis() {
    let mut source = monde();
    voiture(&mut source, VOITURE, vec![part(1.0e6, 0.0, NONE_U16); 3]);
    // 3 · 10⁸ J : bien au-delà de 65 504 J, que la fraction ou un demi-flottant ne tiendrait pas.
    source.queue_external_impact(coup(VOITURE, 0.0, 3.0e8));
    tick(&mut source);
    let (structure, usure) = source.part_energies(VOITURE, 0).expect("part connue");
    assert!(structure.max(usure) > 65_504.0, "{structure} {usure}");
    let etat = source.export_part_damage(VOITURE).expect("dommage déclaré");
    assert_eq!(etat.len(), 3);
    assert!(
        etat[0].health < 1.0e6 && etat[0].stage > part_stage::INTACT,
        "{:?}",
        etat[0]
    );
    assert_eq!(etat[1].health, 1.0e6, "les autres parts n'ont rien reçu");

    let mut cible = monde();
    voiture(&mut cible, VOITURE, vec![part(1.0e6, 0.0, NONE_U16); 3]);
    let rendu: Vec<(u16, PartDamageState)> = etat
        .iter()
        .enumerate()
        .map(|(rang, s)| (rang as u16, *s))
        .collect();
    assert_eq!(cible.restore_part_damage(VOITURE, &rendu), (3, 0));
    assert_eq!(
        cible.export_part_damage(VOITURE).unwrap(),
        etat,
        "au bit près"
    );
    assert_eq!(cible.part_energies(VOITURE, 0), Some((structure, usure)));
    // Une étape qui change se dit une fois, source API, sans énergie : Java ne rejoue pas les actions pour elle.
    let (rapports, _) = cible.take_damage();
    assert_eq!(rapports.len(), 1, "{rapports:?}");
    assert_eq!(
        (
            rapports[0].part,
            rapports[0].from,
            rapports[0].to,
            rapports[0].energy,
            rapports[0].seq
        ),
        (0, part_stage::INTACT, etat[0].stage, 0.0, 0)
    );
    assert_eq!(rapports[0].source, ImpactOrigin::Api as u8);
    // Rendre deux fois le même état ne dit rien de plus.
    assert_eq!(cible.restore_part_damage(VOITURE, &rendu), (3, 0));
    assert!(cible.take_damage().0.is_empty());
}

#[test]
fn t1469_les_bornes_de_l_etat_se_rendent_et_un_changement_de_sante_seule_se_dit() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 2]);
    // Les bornes : plus un point de vie, la dernière étape, aucune énergie — et la santé pleine à l'autre bout.
    let borne = PartDamageState {
        health: 0.0,
        stage: part_stage::DETACHED,
        structure: 0.0,
        surface: 0.0,
    };
    assert_eq!(world.restore_part_damage(VOITURE, &[(0, borne)]), (1, 0));
    assert_eq!(world.export_part_damage(VOITURE).unwrap()[0], borne);
    let pleine = PartDamageState {
        health: 100.0,
        stage: part_stage::INTACT,
        structure: 0.0,
        surface: 0.0,
    };
    assert_eq!(world.restore_part_damage(VOITURE, &[(1, pleine)]), (1, 0));
    let (rapports, _) = world.take_damage();
    assert_eq!(
        rapports.len(),
        1,
        "seule la part qui change d'étape le dit : {rapports:?}"
    );
    // La santé seule change, l'étape reste : la relecture le dit aussi.
    let entamee = PartDamageState {
        health: 90.0,
        ..pleine
    };
    assert_eq!(world.restore_part_damage(VOITURE, &[(1, entamee)]), (1, 0));
    let (rapports, _) = world.take_damage();
    assert_eq!(rapports.len(), 1, "{rapports:?}");
    assert_eq!(
        (rapports[0].part, rapports[0].from, rapports[0].to),
        (1, 0, 0)
    );
}

#[test]
fn t1469_un_etat_impossible_est_laisse_de_cote_et_compte_sans_toucher_aux_autres() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    let bon = PartDamageState {
        health: 40.0,
        stage: part_stage::DAMAGED,
        structure: 12.0,
        surface: 3.0,
    };
    let impossibles = [
        (
            0u16,
            PartDamageState {
                health: 101.0,
                ..bon
            },
        ),
        (
            0,
            PartDamageState {
                health: -1.0,
                ..bon
            },
        ),
        (
            0,
            PartDamageState {
                health: f32::NAN,
                ..bon
            },
        ),
        (
            0,
            PartDamageState {
                stage: part_stage::DETACHED + 1,
                ..bon
            },
        ),
        (
            0,
            PartDamageState {
                structure: -1.0,
                ..bon
            },
        ),
        (
            0,
            PartDamageState {
                surface: f64::INFINITY,
                ..bon
            },
        ),
        (3, bon),
    ];
    for (rang, etat) in impossibles {
        assert_eq!(
            world.restore_part_damage(VOITURE, &[(rang, etat)]),
            (0, 1),
            "{etat:?}"
        );
    }
    assert_eq!(sante(&world, VOITURE, 0), 1.0, "rien n'a changé");
    // Un lot mêlé : le possible passe, l'impossible reste dehors.
    let mixte = [
        (1u16, bon),
        (
            0,
            PartDamageState {
                health: 101.0,
                ..bon
            },
        ),
        (2, bon),
    ];
    assert_eq!(world.restore_part_damage(VOITURE, &mixte), (2, 1));
    assert!((sante(&world, VOITURE, 1) - 0.4).abs() < 1.0e-6);
    assert_eq!(sante(&world, VOITURE, 0), 1.0);
    // Une assembly inconnue : tout est laissé de côté.
    assert_eq!(
        world.restore_part_damage(Handle::new(77, 1), &mixte),
        (0, 3)
    );
    assert!(world.export_part_damage(Handle::new(77, 1)).is_none());
}

/// R-2287 : fondues parce que la file est pleine, deux charges tenues gardent le plus profond des deux creux, qui dit la contrainte.
#[test]
fn t1761_deux_charges_fondues_gardent_le_creux_le_plus_profond() {
    let mut world = monde();
    // Rien n'est servi : l'impact reste dans la file, où une fusion le prendrait.
    world.set_damage_settings(DamageSettings {
        max_assemblies: 0,
        ..DamageSettings::default()
    });
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    world.queue_external_impact(coup(VOITURE, 0.0, 1.0e5));
    world.advance(TICK);
    let en_file = world.damage.assemblies[&handle_key(VOITURE)].queue[0];
    for (premier, second) in [(200.0, 900.0), (900.0, 200.0)] {
        let mut garde = ResolvedImpact {
            reached: premier,
            ..en_file
        };
        merge(
            &mut garde,
            &ResolvedImpact {
                reached: second,
                ..en_file
            },
        );
        assert_eq!(garde.reached, 900.0, "{premier} puis {second}");
        assert_eq!(garde.desc.energy, 2.0 * en_file.desc.energy);
    }
}

#[test]
fn t1467_une_assembly_immobile_est_au_repos_et_une_inconnue_n_a_pas_de_reponse() {
    let mut world = monde();
    voiture(&mut world, VOITURE, vec![part(100.0, 0.0, NONE_U16); 3]);
    assert_eq!(
        world.assembly_asleep(VOITURE),
        Some(false),
        "un corps neuf veille"
    );
    assert_eq!(world.assembly_asleep(Handle::new(9, 1)), None);
    for _ in 0..200 {
        world.advance(TICK);
    }
    assert_eq!(
        world.assembly_asleep(VOITURE),
        Some(true),
        "immobile, elle s'endort"
    );
}
