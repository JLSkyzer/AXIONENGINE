//! Les véhicules sur rails au natif (ADR-218, tranche 1) : une voie, des bogies dont les essieux sont tenus à la voie par
//! des joints de `rapier` replacés à chaque pas (D4, correctif P7), la rétention et le déraillement (D5), le bout de voie.
//!
//! Le wagon des essais : une caisse de 1 × 0,5 × 2 blocs, de densité 500 (500 kg), un bogie sur son centre, deux essieux
//! à ±0,6 bloc, le centre à 0,25 bloc au-dessus du rail. Sans frottement ni sol : seule la voie le porte.

use ax_math::{Quat, Vec3};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, BogieSpec, ContactMaterial, Handle, PhysicsConfig,
    PhysicsWorld, RailGuideError, RailRetention, RailTrackId, Shape, TrackEndMode, MAX_AXLES,
};
use ax_vehicle::rail::{RailEnd, RailSegment, RailTrack};

const DT: f32 = 1.0 / 60.0;
const TICK: f32 = 1.0 / 20.0;
const G: f32 = 9.81;
const HAUTEUR: f32 = 0.25;
const ASSEMBLY: Handle = Handle {
    index: 7,
    generation: 1,
};

fn monde() -> PhysicsWorld {
    let mut world = PhysicsWorld::new(PhysicsConfig::new(DT, 4).expect("configuration"));
    world.set_gravity(Vec3::new(0.0, -G, 0.0));
    world
}

fn bout(position: Vec3, tangent: Vec3, up: Vec3) -> RailEnd {
    RailEnd {
        position,
        tangent,
        up,
    }
}

/// Une droite ouverte de `depart` sur `longueur` blocs selon `sens`, haut +Y retiré de sa part le long de la voie.
fn droite(depart: Vec3, sens: Vec3, longueur: f32) -> RailTrack {
    let sens = sens.normalize();
    let segment = RailSegment::new(
        bout(depart, sens, Vec3::Y),
        bout(depart + sens * longueur, sens, Vec3::Y),
    )
    .unwrap();
    RailTrack::new(vec![segment], false).unwrap()
}

/// Un cercle fermé de quatre quarts, de centre `centre` et de rayon `r`, dans le plan de `a` (premier point, depuis le
/// centre) et `b` (le sens de départ) ; `haut` donne le haut du premier point.
fn cercle(centre: Vec3, r: f32, a: Vec3, b: Vec3, haut_vers_centre: bool) -> RailTrack {
    let points = [
        (centre + a * r, b),
        (centre + b * r, -a),
        (centre - a * r, -b),
        (centre - b * r, a),
    ];
    let segments = (0..4)
        .map(|i| {
            let (p0, t0) = points[i];
            let (p1, t1) = points[(i + 1) % 4];
            let haut = |p: Vec3| {
                if haut_vers_centre {
                    (centre - p).normalize()
                } else {
                    Vec3::Y
                }
            };
            RailSegment::new(bout(p0, t0, haut(p0)), bout(p1, t1, haut(p1))).unwrap()
        })
        .collect();
    RailTrack::new(segments, true).unwrap()
}

fn bogie(corps: BodyId, retention: RailRetention, end: TrackEndMode) -> BogieSpec {
    BogieSpec {
        body: corps,
        frame: (Vec3::ZERO, Quat::IDENTITY),
        axles: vec![0.6, -0.6],
        height: HAUTEUR,
        retention,
        end,
        powered: None,
    }
}

/// Le wagon posé sur `voie` à l'abscisse `s`, son avant (−Z du corps) dans le sens de la voie, lancé à `vitesse`.
fn wagon(world: &mut PhysicsWorld, voie: &RailTrack, s: f32, vitesse: f32) -> BodyId {
    let repere = voie.frame(s);
    let rotation = ax_math::Quat::from_mat3(&ax_math::Mat3::from_cols(
        repere.side,
        repere.up,
        -repere.tangent,
    ));
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            repere.position + repere.up * HAUTEUR,
            rotation,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.25, 1.0],
                },
                density: 500.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    // Lancée comme elle roulerait déjà : la vitesse le long de la voie, et la rotation que la courbure lui donne
    // (`v·κ` autour de `t × n`). Une impulsion `m·v·t` au point `−n·I·κ/m` du centre de masse donne les deux ; `I`, le
    // moment d'inertie de la caisse autour de cet axe.
    let masse = world.body_mass(corps).unwrap();
    let courbure = voie.curvature(s);
    let mut point = Vec3::ZERO;
    if courbure > 1.0e-6 {
        let d = 1.0e-3;
        let n = (voie.frame(s + d).tangent - voie.frame(s - d).tangent).normalize();
        let axe = repere.tangent.cross(n);
        // Boîte de demi-côtés (0,5 ; 0,25 ; 1) : I = m·(b² + c²)/3 autour de chaque axe du corps.
        let (x, y, z) = (repere.side, repere.up, -repere.tangent);
        let inertie = |b: f32, c: f32| masse * (b * b + c * c) / 3.0;
        let i = inertie(0.25, 1.0) * axe.dot(x).powi(2)
            + inertie(0.5, 1.0) * axe.dot(y).powi(2)
            + inertie(0.5, 0.25) * axe.dot(z).powi(2);
        let monde = -n * (i * courbure / masse);
        point = rotation.inverse() * monde;
    }
    world.apply_impulse(
        corps,
        repere.tangent * (vitesse * masse),
        point,
        courbure > 1.0e-6,
    );
    corps
}

/// Le plus grand écart, en blocs, d'un essieu du wagon à la voie.
fn ecart(world: &PhysicsWorld, corps: BodyId, voie: &RailTrack) -> f32 {
    let pose = world.pose(corps).unwrap();
    [0.6_f32, -0.6]
        .iter()
        .map(|a| {
            let point = pose.translation + pose.rotation * Vec3::new(0.0, -HAUTEUR, -a);
            let (_, distance) = voie.nearest(point);
            distance
        })
        .fold(0.0, f32::max)
}

fn vitesse(world: &PhysicsWorld, corps: BodyId) -> f32 {
    world.velocity(corps).unwrap().length()
}

/// La caisse tenue sur une droite garde sa vitesse et sa voie.
#[test]
fn une_droite_se_parcourt_sans_perte() {
    let mut world = monde();
    let voie = droite(Vec3::ZERO, Vec3::X, 200.0);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let corps = wagon(&mut world, &voie, 1.0, 5.0);
    let b = world
        .add_bogie(
            ASSEMBLY,
            id,
            &bogie(
                corps,
                RailRetention::Captive { break_force: 0.0 },
                TrackEndMode::Buffer,
            ),
        )
        .unwrap();
    let mut pire: f32 = 0.0;
    for _ in 0..40 {
        world.advance(TICK);
        pire = pire.max(ecart(&world, corps, &voie));
    }
    let etat = world.bogie_state(b).unwrap();
    eprintln!(
        "droite : vitesse {:.4}, écart {pire:.5}, abscisse {:.3}",
        vitesse(&world, corps),
        etat.abscissa
    );
    assert!((vitesse(&world, corps) - 5.0).abs() < 0.02);
    assert!(pire < 2.0e-3, "écart {pire}");
    // 2 s à 5 blocs/s depuis l'abscisse 1.
    assert!(
        (etat.abscissa - 11.0).abs() < 0.05,
        "abscisse {}",
        etat.abscissa
    );
    assert!(
        (etat.travel - 10.0).abs() < 0.05,
        "parcours {}",
        etat.travel
    );
    assert!((etat.speed - 5.0).abs() < 0.02);
    assert!(!etat.derailed);
}

/// Un cercle horizontal parcouru à 10 blocs/s : la voie porte et tourne la caisse, sans perte (ADR-218, preuves).
#[test]
fn une_courbe_se_parcourt_sans_perte() {
    let mut world = monde();
    let voie = cercle(Vec3::ZERO, 5.0, Vec3::X, Vec3::Z, false);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let corps = wagon(&mut world, &voie, 0.0, 10.0);
    world
        .add_bogie(
            ASSEMBLY,
            id,
            &bogie(
                corps,
                RailRetention::Captive { break_force: 0.0 },
                TrackEndMode::Buffer,
            ),
        )
        .unwrap();
    let mut pire: f32 = 0.0;
    for _ in 0..100 {
        world.advance(TICK);
        pire = pire.max(ecart(&world, corps, &voie));
    }
    let v = vitesse(&world, corps);
    eprintln!("courbe r = 5 à 10 blocs/s, 5 s : vitesse {v:.4}, écart {pire:.5}");
    assert!((v - 10.0).abs() < 0.1, "vitesse {v}");
    assert!(pire < 5.0e-3, "écart {pire}");
}

/// Une pente sans frottement : la caisse lâchée à l'arrêt prend `g·sin α·t`.
#[test]
fn une_pente_accelere_comme_la_gravite_le_dit() {
    let mut world = monde();
    let sens = Vec3::new(4.0, -1.0, 0.0).normalize();
    let voie = droite(Vec3::new(0.0, 50.0, 0.0), sens, 100.0);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let corps = wagon(&mut world, &voie, 2.0, 0.0);
    let b = world
        .add_bogie(
            ASSEMBLY,
            id,
            &bogie(
                corps,
                RailRetention::Captive { break_force: 0.0 },
                TrackEndMode::Buffer,
            ),
        )
        .unwrap();
    for _ in 0..40 {
        world.advance(TICK);
    }
    let attendu = G * (-sens.y) * 2.0;
    let etat = world.bogie_state(b).unwrap();
    eprintln!(
        "pente : vitesse {:.4} pour {attendu:.4}, pente {:.4}",
        etat.speed, etat.grade
    );
    assert!(
        (etat.speed - attendu).abs() < 0.02 * attendu,
        "vitesse {}",
        etat.speed
    );
    assert!((etat.grade - sens.y).abs() < 1.0e-3, "pente {}", etat.grade);
}

/// Une boucle verticale complète, tenue (`captive`) : en haut, la caisse passe tête en bas à une vitesse où la gravité
/// seule la ferait tomber (v²/r < g), et revient en bas à sa vitesse de départ.
#[test]
fn une_boucle_se_parcourt_tete_en_bas() {
    let mut world = monde();
    let r = 5.0;
    // Bas en (0, 0, 0), centre en (0, 5, 0), départ vers +X ; le haut de la voie pointe vers le centre.
    let voie = cercle(Vec3::new(0.0, r, 0.0), r, -Vec3::Y, Vec3::X, true);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let v0 = 14.5;
    let corps = wagon(&mut world, &voie, 0.0, v0);
    let b = world
        .add_bogie(
            ASSEMBLY,
            id,
            &bogie(
                corps,
                RailRetention::Captive { break_force: 0.0 },
                TrackEndMode::Buffer,
            ),
        )
        .unwrap();
    let mut pire: f32 = 0.0;
    let mut sommet = false;
    let mut vitesse_sommet = 0.0;
    let mut tours = 0;
    let mut precedente = 0.0;
    for _ in 0..400 {
        world.advance(DT);
        pire = pire.max(ecart(&world, corps, &voie));
        let etat = world.bogie_state(b).unwrap();
        assert!(!etat.derailed);
        let y = world.pose(corps).unwrap().translation.y;
        if y > 2.0 * r - 0.5 && !sommet {
            sommet = true;
            vitesse_sommet = vitesse(&world, corps);
        }
        if etat.abscissa < precedente - voie.length() * 0.5 {
            tours += 1;
            if tours == 1 {
                break;
            }
        }
        precedente = etat.abscissa;
    }
    let v = vitesse(&world, corps);
    eprintln!(
        "boucle r = 5 : sommet à {vitesse_sommet:.3}, retour à {v:.3} pour {v0}, écart {pire:.5}"
    );
    assert!(sommet, "la caisse devait passer le sommet");
    assert!(
        vitesse_sommet * vitesse_sommet / r < G,
        "le sommet doit exiger la retenue"
    );
    assert_eq!(tours, 1, "un tour complet");
    assert!((v - v0).abs() < 0.02 * v0, "vitesse au retour {v}");
    assert!(pire < 5.0e-3, "écart {pire}");
}

/// La même boucle sur une voie qui porte sans tirer (`gravity`) : en haut, la charge s'annule, la caisse décolle et
/// déraille ; son témoin `captive` passe (essai précédent).
#[test]
fn une_boucle_fait_decoller_ce_qui_n_est_pas_retenu() {
    let mut world = monde();
    let r = 5.0;
    let voie = cercle(Vec3::new(0.0, r, 0.0), r, -Vec3::Y, Vec3::X, true);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let corps = wagon(&mut world, &voie, 0.0, 14.5);
    let b = world
        .add_bogie(
            ASSEMBLY,
            id,
            &bogie(
                corps,
                RailRetention::Gravity {
                    derail_ratio: 1.0,
                    flange: 0.05,
                },
                TrackEndMode::Open,
            ),
        )
        .unwrap();
    let mut deraille_a = None;
    for pas in 0..200 {
        world.advance(DT);
        if world.bogie_state(b).unwrap().derailed {
            deraille_a = Some((pas, world.pose(corps).unwrap().translation.y));
            break;
        }
    }
    let (pas, y) = deraille_a.expect("la caisse devait dérailler");
    eprintln!("boucle sans retenue : déraillée au pas {pas}, à {y:.2} blocs de haut");
    assert!(y > r, "elle décolle dans la moitié haute : {y}");
}

/// `gravity` : la voie tient de côté tant que l'effort latéral reste sous `derail_ratio` fois la charge. Sur un cercle de
/// 5 blocs, v²/(r·g) vaut 0,51 à 5 blocs/s, 2,04 à 10.
#[test]
fn l_effort_lateral_fait_derailler_au_dela_du_rapport() {
    for (v, deraille) in [(5.0, false), (10.0, true)] {
        let mut world = monde();
        let voie = cercle(Vec3::ZERO, 5.0, Vec3::X, Vec3::Z, false);
        let id = world.add_rail_track(None, voie.clone()).unwrap();
        let corps = wagon(&mut world, &voie, 0.0, v);
        let b = world
            .add_bogie(
                ASSEMBLY,
                id,
                &bogie(
                    corps,
                    RailRetention::Gravity {
                        derail_ratio: 1.0,
                        flange: 0.05,
                    },
                    TrackEndMode::Open,
                ),
            )
            .unwrap();
        for _ in 0..40 {
            world.advance(TICK);
        }
        let etat = world.bogie_state(b).unwrap();
        assert_eq!(etat.derailed, deraille, "{v} blocs/s");
        if !deraille {
            assert!(ecart(&world, corps, &voie) < 5.0e-3);
        }
    }
}

/// En bout de voie : `buffer` arrête la caisse sur la voie, `open` la laisse sortir, déraillée.
#[test]
fn le_bout_de_voie_arrete_ou_laisse_sortir() {
    for (end, sort) in [(TrackEndMode::Buffer, false), (TrackEndMode::Open, true)] {
        let mut world = monde();
        let voie = droite(Vec3::ZERO, Vec3::X, 10.0);
        let id = world.add_rail_track(None, voie.clone()).unwrap();
        let corps = wagon(&mut world, &voie, 5.0, 4.0);
        let b = world
            .add_bogie(
                ASSEMBLY,
                id,
                &bogie(corps, RailRetention::Captive { break_force: 0.0 }, end),
            )
            .unwrap();
        for _ in 0..60 {
            world.advance(TICK);
        }
        let etat = world.bogie_state(b).unwrap();
        let x = world.pose(corps).unwrap().translation.x;
        eprintln!("{end:?} : x = {x:.3}, déraillé {}", etat.derailed);
        assert_eq!(etat.derailed, sort, "{end:?}");
        if sort {
            assert!(x > 10.5, "sortie : {x}");
        } else {
            // L'essieu avant (0,6 bloc devant le centre) bute au bout.
            assert!(x < 10.0 - 0.6 + 0.01 && x > 9.0, "arrêtée au bout : {x}");
            assert!(vitesse(&world, corps) < 0.05);
        }
    }
}

/// Le déraillement commandé rend la caisse libre ; l'état restauré la remet sur la voie, à la même abscisse.
#[test]
fn l_etat_se_restaure_a_l_identique() {
    let mut world = monde();
    let voie = droite(Vec3::ZERO, Vec3::X, 100.0);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let corps = wagon(&mut world, &voie, 3.0, 2.0);
    let b = world
        .add_bogie(
            ASSEMBLY,
            id,
            &bogie(
                corps,
                RailRetention::Captive { break_force: 0.0 },
                TrackEndMode::Buffer,
            ),
        )
        .unwrap();
    for _ in 0..10 {
        world.advance(TICK);
    }
    let sauve = world.bogie_state(b).unwrap();
    assert!(world.derail_bogie(b));
    assert!(world.bogie_state(b).unwrap().derailed);
    world.restore_bogie(b, &sauve).unwrap();
    assert_eq!(world.bogie_state(b).unwrap(), sauve);
    for _ in 0..10 {
        world.advance(TICK);
    }
    let etat = world.bogie_state(b).unwrap();
    assert!(!etat.derailed);
    assert!(ecart(&world, corps, &voie) < 2.0e-3);
}

/// Deux mondes identiques donnent les mêmes bits (C-16).
#[test]
fn deux_courses_identiques_donnent_les_memes_bits() {
    let course = || {
        let mut world = monde();
        let voie = cercle(Vec3::new(0.0, 5.0, 0.0), 5.0, -Vec3::Y, Vec3::X, true);
        let id = world.add_rail_track(None, voie.clone()).unwrap();
        let corps = wagon(&mut world, &voie, 0.0, 12.0);
        let b = world
            .add_bogie(
                ASSEMBLY,
                id,
                &bogie(
                    corps,
                    RailRetention::Captive { break_force: 0.0 },
                    TrackEndMode::Buffer,
                ),
            )
            .unwrap();
        for _ in 0..60 {
            world.advance(TICK);
        }
        let pose = world.pose(corps).unwrap();
        (
            pose.translation.to_array().map(f32::to_bits),
            world.bogie_state(b).unwrap().abscissa.to_bits(),
        )
    };
    assert_eq!(course(), course());
}

/// Une caisse longue à deux bogies sur un même corps passe une courbe : chaque essieu reste sur la voie.
#[test]
fn deux_bogies_sur_un_corps_passent_la_courbe() {
    let mut world = monde();
    let voie = cercle(Vec3::ZERO, 8.0, Vec3::X, Vec3::Z, false);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let corps = wagon(&mut world, &voie, 0.0, 6.0);
    // Un essieu par bogie : deux bogies à deux essieux chacun sur un même corps rigide feraient quatre points d'un corps
    // sur un même cercle, ce qu'aucun corps rigide ne tient (la flèche entre essieux, 7 cm ici) ; un bogie à deux
    // essieux se monte sur son propre corps, lié à la caisse par un pivot (ADR-218 D3).
    let mut avant = bogie(
        corps,
        RailRetention::Captive { break_force: 0.0 },
        TrackEndMode::Buffer,
    );
    avant.frame = (Vec3::new(0.0, 0.0, -0.9), Quat::IDENTITY);
    avant.axles = vec![0.0];
    let mut arriere = avant.clone();
    arriere.frame = (Vec3::new(0.0, 0.0, 0.9), Quat::IDENTITY);
    let a = world.add_bogie(ASSEMBLY, id, &avant).unwrap();
    let b = world.add_bogie(ASSEMBLY, id, &arriere).unwrap();
    for _ in 0..80 {
        world.advance(TICK);
    }
    let pose = world.pose(corps).unwrap();
    let mut pire: f32 = 0.0;
    for z in [-0.9_f32, 0.9] {
        let point = pose.translation + pose.rotation * Vec3::new(0.0, -HAUTEUR, z);
        pire = pire.max(voie.nearest(point).1);
    }
    eprintln!(
        "deux bogies, r = 8 à 6 blocs/s : écart {pire:.5}, vitesse {:.4}",
        vitesse(&world, corps)
    );
    assert!(!world.bogie_state(a).unwrap().derailed && !world.bogie_state(b).unwrap().derailed);
    // La corde d'un essieu à l'autre d'un même corps : chaque essieu reste sur la voie, au flanc du solveur près.
    assert!(pire < 5.0e-3, "écart {pire}");
    assert!((vitesse(&world, corps) - 6.0).abs() < 0.1);
}

/// Les refus se nomment (ADR-218, bornes).
#[test]
fn les_refus_se_nomment() {
    let mut world = monde();
    let voie = droite(Vec3::ZERO, Vec3::X, 20.0);
    let id = world.add_rail_track(None, voie.clone()).unwrap();
    let corps = wagon(&mut world, &voie, 5.0, 0.0);
    let captive = RailRetention::Captive { break_force: 0.0 };

    let mut sans = bogie(corps, captive, TrackEndMode::Buffer);
    sans.axles.clear();
    assert_eq!(
        world.add_bogie(ASSEMBLY, id, &sans),
        Err(RailGuideError::NoAxle)
    );

    let mut trop = bogie(corps, captive, TrackEndMode::Buffer);
    trop.axles = vec![0.1; MAX_AXLES + 1];
    assert_eq!(
        world.add_bogie(ASSEMBLY, id, &trop),
        Err(RailGuideError::TooManyAxles)
    );

    let mut nan = bogie(corps, captive, TrackEndMode::Buffer);
    nan.height = f32::NAN;
    assert_eq!(
        world.add_bogie(ASSEMBLY, id, &nan),
        Err(RailGuideError::InvalidSetting)
    );

    let negatif = bogie(
        corps,
        RailRetention::Gravity {
            derail_ratio: -1.0,
            flange: 0.05,
        },
        TrackEndMode::Open,
    );
    assert_eq!(
        world.add_bogie(ASSEMBLY, id, &negatif),
        Err(RailGuideError::InvalidSetting)
    );

    assert_eq!(
        world.add_bogie(
            ASSEMBLY,
            RailTrackId(999),
            &bogie(corps, captive, TrackEndMode::Buffer)
        ),
        Err(RailGuideError::MissingTrack)
    );

    let loin = droite(Vec3::new(0.0, 10.0, 0.0), Vec3::X, 20.0);
    let ailleurs = world.add_rail_track(None, loin).unwrap();
    assert_eq!(
        world.add_bogie(
            ASSEMBLY,
            ailleurs,
            &bogie(corps, captive, TrackEndMode::Buffer)
        ),
        Err(RailGuideError::OffTrack)
    );

    let mut monde_vide = monde();
    let autre = monde_vide.add_rail_track(None, voie).unwrap();
    assert_eq!(
        monde_vide.add_bogie(
            ASSEMBLY,
            autre,
            &bogie(corps, captive, TrackEndMode::Buffer)
        ),
        Err(RailGuideError::MissingBody)
    );
}

// --- Tranche 2 (ADR-218) : voies du monde numérotées, recherche de voie, rails motorisés, rebasage, état, migration ---

use ax_math::DVec3;
use ax_model::dm::commands::rail_segment_kind;
use ax_model::dm::vehicle::{bogie_report_flags, PoweredRailDesc};
use ax_physics::{BogieSnapshot, RailTrackId as Voie, SEEK_SUBSTEPS};

/// Une droite du monde le long de +X depuis `depart`, de `longueur` blocs, d'un genre par segment de 4 blocs.
fn droite_du_monde(depart: DVec3, longueur: usize, genres: &[u8]) -> (DVec3, RailTrack, Vec<u8>) {
    let n = genres.len();
    let pas = longueur as f32 / n as f32;
    let segments = (0..n)
        .map(|i| {
            RailSegment::new(
                bout(Vec3::new(pas * i as f32, 0.0, 0.0), Vec3::X, Vec3::Y),
                bout(Vec3::new(pas * (i + 1) as f32, 0.0, 0.0), Vec3::X, Vec3::Y),
            )
            .unwrap()
        })
        .collect();
    (
        depart,
        RailTrack::new(segments, false).unwrap(),
        genres.to_vec(),
    )
}

fn wagon_monde(world: &mut PhysicsWorld, position: Vec3, vitesse: f32) -> BodyId {
    // L'avant (−Z du corps) vers +X.
    let rotation = Quat::from_rotation_y(-std::f32::consts::FRAC_PI_2);
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            position,
            rotation,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.5, 0.25, 1.0],
                },
                density: 500.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    world.set_body_identity(corps, ASSEMBLY, 0);
    let masse = world.body_mass(corps).unwrap();
    world.apply_impulse(corps, Vec3::X * (vitesse * masse), Vec3::ZERO, false);
    corps
}

fn retenu(corps: BodyId) -> BogieSpec {
    bogie(
        corps,
        RailRetention::Captive { break_force: 0.0 },
        TrackEndMode::Buffer,
    )
}

/// Un bogie né avec son véhicule cherche sa voie : il la trouve sous lui au premier sous-pas ; loin de toute voie, il
/// déraille au bout de la recherche.
#[test]
fn t395_un_bogie_cherche_sa_voie_et_deraille_faute_d_en_trouver() {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::new(0.0, 0.0, 0.0), 64, &[0; 16]);
    world
        .set_world_rail_track(Voie(3), origine, voie, genres)
        .unwrap();
    let corps = wagon_monde(&mut world, Vec3::new(8.0, HAUTEUR, 0.0), 2.0);
    assert_eq!(world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]), 1);
    let b = world.rail_bogies(ASSEMBLY)[0];
    assert!(world.bogie_state(b).unwrap().seeking);
    world.advance(DT);
    let etat = world.bogie_state(b).unwrap();
    assert!(!etat.seeking && !etat.derailed, "{etat:?}");
    assert_eq!(etat.track, Voie(3));
    let rapport = world.bogie_reports();
    assert_eq!(rapport.len(), 1);
    assert_eq!(
        rapport[0].flags & bogie_report_flags::ON_TRACK,
        bogie_report_flags::ON_TRACK
    );
    assert_eq!(rapport[0].track, 3);

    // Un second wagon, trois blocs au-dessus de la voie : rien sous lui.
    let mut loin = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 64, &[0; 16]);
    loin.set_world_rail_track(Voie(3), origine, voie, genres)
        .unwrap();
    loin.set_gravity(Vec3::ZERO);
    let corps = wagon_monde(&mut loin, Vec3::new(8.0, 3.0, 0.0), 0.0);
    loin.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    let b = loin.rail_bogies(ASSEMBLY)[0];
    for _ in 0..SEEK_SUBSTEPS - 1 {
        loin.advance(DT);
    }
    assert!(loin.bogie_state(b).unwrap().seeking);
    loin.advance(DT);
    let etat = loin.bogie_state(b).unwrap();
    assert!(etat.derailed && !etat.seeking);
    assert_eq!(
        loin.bogie_reports()[0].flags & bogie_report_flags::DERAILED,
        bogie_report_flags::DERAILED
    );
}

/// Une voie remplacée (un rail posé au bout la prolonge) : le bogie qui y roulait retrouve la nouvelle sans dérailler.
#[test]
fn t395_une_voie_remplacee_garde_son_bogie() {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 32, &[0; 8]);
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    let corps = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), 3.0);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    let b = world.rail_bogies(ASSEMBLY)[0];
    for _ in 0..10 {
        world.advance(TICK);
    }
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 64, &[0; 16]);
    world.remove_rail_track(Voie(1));
    world
        .set_world_rail_track(Voie(2), origine, voie, genres)
        .unwrap();
    for _ in 0..40 {
        world.advance(TICK);
    }
    let etat = world.bogie_state(b).unwrap();
    assert!(!etat.derailed, "{etat:?}");
    assert_eq!(etat.track, Voie(2));
    let x = world.pose(corps).unwrap().translation.x;
    assert!((x - (4.0 + 3.0 * 2.5)).abs() < 0.1, "x = {x}");
}

/// D6, Q2 : un rail alimenté pousse vers `on_speed` le bogie qui le déclare, un rail éteint le freine ; sans
/// déclaration, ils sont sans effet.
#[test]
fn t395_les_rails_motorises_poussent_et_freinent_ce_qui_le_declare() {
    let moteur = PoweredRailDesc {
        on_speed: 8.0,
        on_force: 3000.0,
        off_force: 4000.0,
    };
    let course = |genre: u8, declare: bool, depart: f32| {
        let mut world = monde();
        let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 200, &[genre; 50]);
        world
            .set_world_rail_track(Voie(1), origine, voie, genres)
            .unwrap();
        let corps = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), depart);
        let mut spec = retenu(corps);
        spec.powered = declare.then_some(moteur);
        world.attach_rail_bogies(ASSEMBLY, &[spec]);
        for _ in 0..60 {
            world.advance(TICK);
        }
        let b = world.rail_bogies(ASSEMBLY)[0];
        world.bogie_state(b).unwrap().speed
    };
    let pousse = course(rail_segment_kind::POWERED_ON, true, 0.0);
    let libre = course(rail_segment_kind::POWERED_ON, false, 0.0);
    let freine = course(rail_segment_kind::POWERED_OFF, true, 5.0);
    let roule = course(rail_segment_kind::PLAIN, true, 5.0);
    eprintln!("rail alimenté : {pousse:.3} ; sans déclaration : {libre:.3} ; éteint : {freine:.3} ; simple : {roule:.3}");
    assert!((pousse - 8.0).abs() < 0.05, "poussé à {pousse}");
    assert!(libre.abs() < 1.0e-3);
    assert!(freine.abs() < 0.05, "freiné à {freine}");
    assert!((roule - 5.0).abs() < 0.02);
}

/// À vérifier d'ADR-218 : la voie après un rebasage de l'origine flottante. Le wagon roule, le monde se rebase de
/// 1 024 blocs, il reste sur sa voie.
#[test]
fn t395_la_voie_suit_le_rebasage() {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::new(0.0, 0.0, 0.0), 200, &[0; 50]);
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    let corps = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), 4.0);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    let b = world.rail_bogies(ASSEMBLY)[0];
    for _ in 0..10 {
        world.advance(TICK);
    }
    world.rebase(DVec3::new(1024.0, 0.0, 0.0)).unwrap();
    for _ in 0..10 {
        world.advance(TICK);
    }
    let etat = world.bogie_state(b).unwrap();
    assert!(!etat.derailed && !etat.seeking);
    let local = world.pose(corps).unwrap().translation;
    let monde_x = f64::from(local.x) + 1024.0;
    assert!((monde_x - (4.0 + 4.0 * 1.0)).abs() < 0.05, "x = {monde_x}");
    assert!(
        (local.y - HAUTEUR).abs() < 2.0e-3 && local.z.abs() < 2.0e-3,
        "{local:?}"
    );
}

/// D9 : le bloc d'état porte ses bogies, et un état restauré les rend : déraillé il le reste, sur la voie il y revient.
#[test]
fn t395_l_etat_des_bogies_passe_le_bloc_d_etat() {
    let etat = ax_physics::state::AssemblyState {
        bodies: Vec::new(),
        joints: Vec::new(),
        couplings: Vec::new(),
        vehicle: None,
        bogies: vec![
            BogieSnapshot {
                derailed: true,
                travel: 12.5,
            },
            BogieSnapshot {
                derailed: false,
                travel: -3.0,
            },
        ],
    };
    let bloc = etat.encode();
    assert_eq!(
        bloc.len(),
        ax_physics::state::HEADER_BYTES + 2 * ax_physics::state::BOGIE_BYTES
    );
    assert_eq!(ax_physics::state::AssemblyState::decode(&bloc), Ok(etat));

    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 64, &[0; 16]);
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    let corps = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), 1.0);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    for _ in 0..5 {
        world.advance(TICK);
    }
    let garde = world.rail_snapshot(ASSEMBLY);
    assert_eq!(garde.len(), 1);
    assert!(!garde[0].derailed && garde[0].travel > 0.0);
    world.derail_assembly(ASSEMBLY);
    assert!(world.rail_snapshot(ASSEMBLY)[0].derailed);
    assert!(world.restore_rail(ASSEMBLY, &garde));
    world.advance(DT);
    let b = world.rail_bogies(ASSEMBLY)[0];
    let etat = world.bogie_state(b).unwrap();
    assert!(!etat.derailed && !etat.seeking, "{etat:?}");
    assert!(!world.restore_rail(ASSEMBLY, &[]));
}

/// ADR-207 D1 : une assembly qui change de grappe emporte ses bogies ; dans l'autre monde, ils retrouvent la voie que le
/// pilote y a posée.
#[test]
fn t395_les_bogies_suivent_une_migration() {
    let mut depart = monde();
    let mut arrivee = monde();
    for world in [&mut depart, &mut arrivee] {
        let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 64, &[0; 16]);
        world
            .set_world_rail_track(Voie(1), origine, voie, genres)
            .unwrap();
    }
    let corps = wagon_monde(&mut depart, Vec3::new(4.0, HAUTEUR, 0.0), 2.0);
    depart.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    for _ in 0..5 {
        depart.advance(TICK);
    }
    let migres = depart
        .transfer_assemblies(&mut arrivee, &[ASSEMBLY])
        .unwrap();
    assert_eq!(depart.rail_bogie_count(ASSEMBLY), 0);
    assert_eq!(arrivee.rail_bogie_count(ASSEMBLY), 1);
    let corps = migres[0].1[0];
    for _ in 0..10 {
        arrivee.advance(TICK);
    }
    let b = arrivee.rail_bogies(ASSEMBLY)[0];
    let etat = arrivee.bogie_state(b).unwrap();
    assert!(!etat.derailed && !etat.seeking, "{etat:?}");
    assert!(arrivee.pose(corps).unwrap().translation.z.abs() < 2.0e-3);
}

/// Les refus d'une voie du monde : un identifiant du monde, un genre inconnu, un genre manquant.
#[test]
fn t395_une_voie_du_monde_refusee_se_nomme() {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 8, &[0; 2]);
    assert_eq!(
        world.set_world_rail_track(
            Voie(ax_physics::AUTO_TRACK_BASE),
            origine,
            voie.clone(),
            genres.clone()
        ),
        Err(RailGuideError::InvalidSetting)
    );
    assert_eq!(
        world.set_world_rail_track(Voie(1), origine, voie.clone(), vec![0]),
        Err(RailGuideError::InvalidSetting)
    );
    assert_eq!(
        world.set_world_rail_track(Voie(1), origine, voie, vec![0, rail_segment_kind::LAST + 1]),
        Err(RailGuideError::InvalidSetting)
    );
    assert_eq!(world.rail_track_count(), 0);
}
