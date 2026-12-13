//! Les jointures du sol (C-38, ADR-202) : un corps posé ou glissant contre la face commune de deux colliders du monde —
//! deux tuiles voisines, quatre autour d'une arête, deux boîtes d'une même tuile — ne touche que la surface libre. La face
//! enfouie de l'un sous l'autre ne donne aucun contact, quel que soit l'ordre de pose des tuiles ou des boîtes.
//!
//! Le défaut d'origine (2026-12-11, `adr187_UnChocEstDitSelonLImpulsionMinimale`) : une caisse qui tombe à 0,1 mm de la
//! jointure de deux tuiles recevait, en plus du sol, un contact de côté sur la face enfouie de la tuile voisine, selon
//! l'ordre de pose. Ces essais le jugent sur les trois axes, en faisant tourner la scène : la gravité suit l'axe « haut ».

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::physics::{event_kind, BodyState, PhysicsEvent};
use ax_physics::{BodyCollider, BodyKind, ContactMaterial, Handle, Shape, SimDriver, SimSettings};

const DIM: u64 = 0;
const CAISSE: Handle = Handle {
    index: 1,
    generation: 1,
};
/// L'écart entre la face de la caisse et la jointure : celui de la sonde du 2026-12-11.
const ECART: f64 = 1.0e-4;
const DT: f32 = 1.0 / 60.0;

/// Un repère de scène : `jointure` est l'axe qui traverse la face commune des tuiles, `haut` la normale du sol ; le
/// troisième axe complète. Une scène s'écrit en `[jointure, haut, travers]`.
#[derive(Clone, Copy, Debug)]
struct Repere {
    jointure: usize,
    haut: usize,
}

impl Repere {
    fn travers(self) -> usize {
        3 - self.jointure - self.haut
    }

    fn monde<T: Copy + Default>(self, scene: [T; 3]) -> [T; 3] {
        let mut v = [T::default(); 3];
        v[self.jointure] = scene[0];
        v[self.haut] = scene[1];
        v[self.travers()] = scene[2];
        v
    }

    /// Une boîte de scène `[min, max]` en boîte monde `[x0, y0, z0, x1, y1, z1]`.
    fn boite(self, min: [f32; 3], max: [f32; 3]) -> [f32; 6] {
        let (a, b) = (self.monde(min), self.monde(max));
        [a[0], a[1], a[2], b[0], b[1], b[2]]
    }
}

/// Les six repères : trois axes de jointure, deux sols chacun.
fn reperes() -> Vec<Repere> {
    let mut tous = Vec::new();
    for jointure in 0..3 {
        for haut in 0..3 {
            if haut != jointure {
                tous.push(Repere { jointure, haut });
            }
        }
    }
    tous
}

/// Une tuile à poser : sa section et ses boîtes, avec un matériau par boîte.
#[derive(Clone)]
struct Tuile {
    section: [i32; 3],
    boites: Vec<[f32; 6]>,
    rangs: Vec<u8>,
}

fn dalle(repere: Repere, section_le_long: i32) -> Tuile {
    Tuile {
        section: repere.monde([section_le_long, 0, 0]),
        boites: vec![repere.boite([0.0, 0.0, 0.0], [16.0, 1.0, 16.0])],
        rangs: vec![0],
    }
}

fn materiaux() -> [ContactMaterial; 2] {
    let pierre = ContactMaterial {
        index: 1,
        ..ContactMaterial::default()
    };
    let terre = ContactMaterial {
        index: 2,
        friction: 0.8,
        ..ContactMaterial::default()
    };
    [pierre, terre]
}

/// Le départ d'un corps : centre (scène), vitesse initiale (scène), forme.
#[derive(Clone, Copy)]
struct Depart {
    centre: [f64; 3],
    vitesse: [f32; 3],
    forme: Forme,
}

#[derive(Clone, Copy)]
enum Forme {
    Caisse,
    Bille,
}

/// Ce qu'un essai rend : les événements de contact avec le monde, leur suite tick par tick (genre, normale, impulsion
/// au bit près, triés dans un tick : l'ordre des paires d'un tick suit leurs handles), et l'état final du corps.
struct Issue {
    contacts: Vec<PhysicsEvent>,
    suite: Vec<(usize, u32, [u32; 3], u32)>,
    fin: BodyState,
}

fn essai(repere: Repere, tuiles: &[Tuile], depart: Depart, pas: usize) -> Issue {
    let mut driver = SimDriver::with_settings(SimSettings {
        contact_event_threshold: 1.0e-3,
        ..SimSettings::default()
    });
    let mut gravite = [0.0f32; 3];
    gravite[repere.haut] = -9.81;
    driver.apply_dimension_env(DIM, Vec3::from(gravite), Vec3::ZERO, None);
    let palette = materiaux();
    for tuile in tuiles {
        assert!(driver.set_world_tile_palette(
            DIM,
            tuile.section,
            &tuile.boites,
            &palette,
            &tuile.rangs
        ));
    }
    let (forme, masse) = match depart.forme {
        Forme::Caisse => (
            Shape::Cuboid {
                half_extents: [0.5; 3],
            },
            500.0,
        ),
        Forme::Bille => (
            Shape::Ball { radius: 0.5 },
            500.0 * core::f32::consts::PI / 6.0,
        ),
    };
    driver.create_assembly(
        DIM,
        CAISSE,
        WorldTransform {
            position: repere.monde(depart.centre),
            rotation: [0.0, 0.0, 0.0, 1.0],
        },
        BodyKind::Dynamic,
        &[BodyCollider {
            shape: forme,
            density: 500.0,
            material: ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }],
    );
    let vitesse = Vec3::from(repere.monde(depart.vitesse));
    if vitesse != Vec3::ZERO {
        let centre = DVec3::from(repere.monde(depart.centre)).as_vec3();
        driver.apply_impulse(
            CAISSE,
            ax_model::dm::commands::ROOT_BODY,
            vitesse * masse,
            centre,
            false,
        );
    }
    let mut contacts = Vec::new();
    let mut suite = Vec::new();
    for tick in 0..pas {
        driver.advance_all(DT);
        let du_tick: Vec<PhysicsEvent> = driver
            .drain_events()
            .into_iter()
            .filter(|e| {
                (e.kind == event_kind::CONTACT_START || e.kind == event_kind::CONTACT_IMPULSE)
                    && (e.assembly_a.is_absent() || e.assembly_b.is_absent())
            })
            .collect();
        let mut cles: Vec<_> = du_tick
            .iter()
            .map(|e| {
                (
                    tick,
                    e.kind,
                    e.normal.map(f32::to_bits),
                    e.impulse.to_bits(),
                )
            })
            .collect();
        cles.sort_unstable();
        suite.extend(cles);
        contacts.extend(du_tick);
    }
    let fin = driver
        .collect_states()
        .into_iter()
        .next()
        .expect("le corps est simulé");
    Issue {
        contacts,
        suite,
        fin,
    }
}

/// Aucun contact avec le monde ne pousse ailleurs que selon la normale du sol.
fn sans_contact_de_cote(repere: Repere, issue: &Issue, cas: &str) {
    for contact in &issue.contacts {
        let le_long = contact.normal[repere.haut].abs();
        assert!(
            le_long > 0.999,
            "{cas} ({repere:?}) : contact de côté, normale {:?}, {} N·s au point {:?}",
            contact.normal,
            contact.impulse,
            contact.point
        );
    }
    assert!(
        !issue.contacts.is_empty(),
        "{cas} ({repere:?}) : le corps n'a jamais touché le sol"
    );
}

/// Deux issues au bit près : position, rotation, vitesses, et la suite des contacts.
fn identiques(a: &Issue, b: &Issue, cas: &str) {
    let bits = |s: &BodyState| {
        (
            s.position.map(f64::to_bits),
            s.rotation.map(f32::to_bits),
            s.lin_vel.map(f32::to_bits),
            s.ang_vel.map(f32::to_bits),
        )
    };
    assert_eq!(
        bits(&a.fin),
        bits(&b.fin),
        "{cas} : l'état final dépend de l'ordre de pose"
    );
    assert_eq!(
        a.suite, b.suite,
        "{cas} : les contacts dépendent de l'ordre de pose"
    );
}

/// Deux issues à `ecart` près, en blocs, sur la position.
fn proches(a: &Issue, b: &Issue, ecart: f64, cas: &str) {
    for k in 0..3 {
        let d = (a.fin.position[k] - b.fin.position[k]).abs();
        assert!(
            d <= ecart,
            "{cas} : {d} bloc d'écart sur l'axe {k} ({:?} contre {:?})",
            a.fin.position,
            b.fin.position
        );
    }
}

/// Toutes les permutations d'une liste (Heap).
fn permutations<T: Clone>(items: &[T]) -> Vec<Vec<T>> {
    fn heap<T: Clone>(k: usize, items: &mut Vec<T>, out: &mut Vec<Vec<T>>) {
        if k <= 1 {
            out.push(items.clone());
            return;
        }
        for i in 0..k {
            heap(k - 1, items, out);
            let j = if k.is_multiple_of(2) { i } else { 0 };
            items.swap(j, k - 1);
        }
    }
    let mut items = items.to_vec();
    let mut out = Vec::new();
    heap(items.len(), &mut items, &mut out);
    out
}

/// Une caisse tombe d'un bloc, une face à 0,1 mm de la jointure, d'un côté puis de l'autre, ou à cheval : sur les six
/// repères et dans les deux ordres de pose, elle ne touche que le sol ; posée d'un seul côté, l'issue est la même au bit
/// près dans les deux ordres.
#[test]
fn t376_une_caisse_tombee_contre_la_jointure_de_deux_tuiles_ne_touche_que_le_sol() {
    for repere in reperes() {
        let (a, b) = (dalle(repere, 0), dalle(repere, 1));
        for (cas, le_long, d_un_cote) in [
            ("avant la jointure", 15.5 - ECART, true),
            ("après la jointure", 16.5 + ECART, true),
            ("à cheval", 16.0, false),
        ] {
            let depart = Depart {
                centre: [le_long, 2.5, 8.0],
                vitesse: [0.0; 3],
                forme: Forme::Caisse,
            };
            let ab = essai(repere, &[a.clone(), b.clone()], depart, 90);
            let ba = essai(repere, &[b.clone(), a.clone()], depart, 90);
            sans_contact_de_cote(repere, &ab, cas);
            sans_contact_de_cote(repere, &ba, cas);
            if d_un_cote {
                identiques(&ab, &ba, &format!("{cas} ({repere:?})"));
            }
        }
    }
}

/// Quatre tuiles autour d'une arête : la caisse tombe dans chaque quart, à 0,1 mm des deux jointures ; dans les 24
/// ordres de pose, elle ne touche que le sol. Le choc la fait glisser de 2 à 3 mm : elle déborde alors, à plat, sur le
/// dessus des tuiles voisines, contacts réels que le solveur (Gauss-Seidel) résout dans l'ordre de leurs paires, donc de
/// la pose. L'issue reste la même à moins d'un millimètre près (ADR-202, D3).
#[test]
fn t376_une_caisse_tombee_au_coin_de_quatre_tuiles_ne_touche_que_le_sol_dans_tous_les_ordres() {
    for repere in reperes() {
        let tuiles: Vec<Tuile> = [[0, 0], [1, 0], [0, 1], [1, 1]]
            .iter()
            .map(|&[s, t]| Tuile {
                section: repere.monde([s, 0, t]),
                boites: vec![repere.boite([0.0, 0.0, 0.0], [16.0, 1.0, 16.0])],
                rangs: vec![0],
            })
            .collect();
        for (le_long, travers) in [
            (15.5 - ECART, 15.5 - ECART),
            (16.5 + ECART, 15.5 - ECART),
            (15.5 - ECART, 16.5 + ECART),
            (16.5 + ECART, 16.5 + ECART),
        ] {
            let depart = Depart {
                centre: [le_long, 2.5, travers],
                vitesse: [0.0; 3],
                forme: Forme::Caisse,
            };
            let ordres = permutations(&tuiles);
            assert_eq!(ordres.len(), 24);
            let reference = essai(repere, &ordres[0], depart, 90);
            sans_contact_de_cote(repere, &reference, "coin");
            for ordre in &ordres[1..] {
                let issue = essai(repere, ordre, depart, 90);
                sans_contact_de_cote(repere, &issue, "coin");
                proches(
                    &reference,
                    &issue,
                    1.0e-3,
                    &format!("coin {le_long} {travers} ({repere:?})"),
                );
            }
        }
    }
}

/// Une caisse qui glisse et une bille qui roule traversent la jointure, dans les deux sens et les deux ordres de pose :
/// rien ne les heurte de côté, et elles vont comme sur un sol d'une seule boîte, sans jointure (le témoin) : même
/// chemin à 2 cm près, même vitesse à 5 cm/s près. Avant le correctif, la caisse butait à la jointure (1 134 N·s de côté).
#[test]
fn t376_un_corps_qui_traverse_la_jointure_n_y_bute_pas() {
    for repere in reperes() {
        let (a, b) = (dalle(repere, 0), dalle(repere, 1));
        for (forme, nom) in [(Forme::Caisse, "caisse"), (Forme::Bille, "bille")] {
            for (depart_le_long, vitesse) in [(13.0, 6.0f32), (19.0, -6.0)] {
                let depart = Depart {
                    centre: [depart_le_long, 1.5, 8.0],
                    vitesse: [vitesse, 0.0, 0.0],
                    forme,
                };
                let sans_jointure = Tuile {
                    section: [0, 0, 0],
                    boites: vec![repere.boite([0.0, 0.0, 0.0], [32.0, 1.0, 16.0])],
                    rangs: vec![0],
                };
                let temoin = essai(repere, &[sans_jointure], depart, 60);
                for tuiles in [[a.clone(), b.clone()], [b.clone(), a.clone()]] {
                    let issue = essai(repere, &tuiles, depart, 60);
                    let cas = format!("{nom} à {vitesse} m/s ({repere:?})");
                    sans_contact_de_cote(repere, &issue, &cas);
                    let passe =
                        (issue.fin.position[repere.jointure] - 16.0) * f64::from(vitesse.signum());
                    assert!(
                        passe > 0.5,
                        "{cas} : arrêtée avant la jointure, {:?}",
                        issue.fin.position
                    );
                    proches(&temoin, &issue, 0.02, &cas);
                    for k in 0..3 {
                        let d = (temoin.fin.lin_vel[k] - issue.fin.lin_vel[k]).abs();
                        assert!(
                            d < 0.05,
                            "{cas} : vitesse {:?} contre {:?} sans jointure",
                            issue.fin.lin_vel,
                            temoin.fin.lin_vel
                        );
                    }
                }
            }
        }
    }
}

/// Deux boîtes voisines d'une même tuile, de deux matériaux, donc deux colliders : la jointure intérieure à une tuile ne
/// donne pas plus de contact de côté que celle de deux tuiles, dans les deux ordres des boîtes.
#[test]
fn t376_la_jointure_de_deux_materiaux_d_une_tuile_ne_donne_aucun_contact_de_cote() {
    for repere in reperes() {
        let gauche = repere.boite([0.0, 0.0, 0.0], [8.0, 1.0, 16.0]);
        let droite = repere.boite([8.0, 0.0, 0.0], [16.0, 1.0, 16.0]);
        for le_long in [7.5 - ECART, 8.5 + ECART] {
            let depart = Depart {
                centre: [le_long, 2.5, 8.0],
                vitesse: [0.0; 3],
                forme: Forme::Caisse,
            };
            let mut issues = Vec::new();
            for (boites, rangs) in [
                (vec![gauche, droite], vec![0, 1]),
                (vec![droite, gauche], vec![1, 0]),
            ] {
                let tuile = Tuile {
                    section: [0, 0, 0],
                    boites,
                    rangs,
                };
                let issue = essai(repere, &[tuile], depart, 90);
                sans_contact_de_cote(repere, &issue, "deux matériaux");
                issues.push(issue);
            }
            identiques(
                &issues[0],
                &issues[1],
                &format!("deux matériaux {le_long} ({repere:?})"),
            );
        }
    }
}

/// Une tuile retirée ne cache plus rien : la face de sa voisine redevient le flanc d'une marche, et une caisse lancée
/// contre lui, sous le dessus de la dalle, y bute au lieu de la traverser.
#[test]
fn t376_la_face_que_cachait_une_tuile_retiree_redevient_un_mur() {
    let repere = Repere {
        jointure: 0,
        haut: 1,
    };
    let mut driver = SimDriver::new();
    let materiau = ContactMaterial::default();
    let haute = [[0.0, 0.0, 0.0, 16.0, 4.0, 16.0]];
    assert!(driver.set_world_tile(DIM, [0, 0, 0], &haute, materiau));
    assert!(driver.set_world_tile(DIM, [1, 0, 0], &haute, materiau));
    // Un sol plus bas sous la tuile retirée, pour porter la caisse.
    assert!(driver.set_world_tile(
        DIM,
        [1, -1, 0],
        &[[0.0, 15.0, 0.0, 16.0, 16.0, 16.0]],
        materiau
    ));
    assert!(driver.remove_world_tile(DIM, [1, 0, 0]));
    driver.create_assembly(
        DIM,
        CAISSE,
        WorldTransform {
            position: [18.0, 0.5, 8.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
        },
        BodyKind::Dynamic,
        &[BodyCollider {
            shape: Shape::Cuboid {
                half_extents: [0.5; 3],
            },
            density: 500.0,
            material: ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }],
    );
    driver.apply_impulse(
        CAISSE,
        ax_model::dm::commands::ROOT_BODY,
        Vec3::new(-8.0 * 500.0, 0.0, 0.0),
        Vec3::new(18.0, 0.5, 8.0),
        false,
    );
    let mut de_cote = false;
    for _ in 0..60 {
        driver.advance_all(DT);
        de_cote |= driver.drain_events().iter().any(|e| {
            e.kind == event_kind::CONTACT_IMPULSE
                && e.normal[repere.jointure].abs() > 0.99
                && e.impulse > 100.0
        });
    }
    let fin = driver
        .collect_states()
        .into_iter()
        .next()
        .expect("la caisse est simulée");
    assert!(de_cote, "la caisse n'a pas heurté le flanc de la marche");
    assert!(
        fin.position[0] > 16.4,
        "la caisse est entrée dans la marche : {:?}",
        fin.position
    );
}
