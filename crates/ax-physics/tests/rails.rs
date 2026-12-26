//! Les véhicules sur rails au natif (ADR-218, tranche 1) : une voie, des bogies dont les essieux sont tenus à la voie par
//! des joints de `rapier` replacés à chaque pas (D4, correctif P7), la rétention et le déraillement (D5), le bout de voie.
//!
//! Le wagon des essais : une caisse de 1 × 0,5 × 2 blocs, de densité 500 (500 kg), un bogie sur son centre, deux essieux
//! à ±0,6 bloc, le centre à 0,25 bloc au-dessus du rail. Sans frottement ni sol : seule la voie le porte.

use ax_math::{Quat, Vec3};
use ax_model::dm::vehicle::{
    AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc, RailDesc,
    SteeringDesc, TractionDesc, TransmissionDesc, VehicleDesc, VehicleInput,
};
use ax_physics::{
    AxisMode, BodyCollider, BodyId, BodyKind, BogieSpec, BreakThresholds, ContactMaterial, Handle,
    JointKind, JointSpec, PhysicsConfig, PhysicsWorld, RailGuideError, RailRetention, RailTrackId,
    Shape, TrackEndMode, MAX_AXLES,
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
        driven: false,
        traction: None,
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
        moving_surfaces: Vec::new(),
        exclusions: Vec::new(),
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

/// T-399 : le heurtoir arrête le wagon sans le renvoyer (ouvert de la tranche 2 : le film le voyait repartir à 1,7 m/s
/// après l'avoir touché à 5,8 m/s), à toute vitesse d'arrivée.
#[test]
fn t399_le_heurtoir_arrete_sans_renvoyer() {
    for arrivee in [2.0_f32, 6.0, 12.0] {
        let mut world = monde();
        let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 16, &[0; 4]);
        world
            .set_world_rail_track(Voie(1), origine, voie, genres)
            .unwrap();
        let corps = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), arrivee);
        world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
        let mut plus_loin: f32 = 0.0;
        let mut retour: f32 = 0.0;
        for _ in 0..160 {
            world.advance(TICK);
            let x = world.pose(corps).unwrap().translation.x;
            plus_loin = plus_loin.max(x);
            retour = retour.min(world.velocity(corps).unwrap().x);
        }
        let x = world.pose(corps).unwrap().translation.x;
        eprintln!("heurtoir à {arrivee} m/s : x au plus {plus_loin:.3}, à la fin {x:.3}, retour {retour:.3} m/s");
        assert!(
            (plus_loin - (16.0 - 0.6)).abs() < 0.02,
            "au bout : {plus_loin}"
        );
        assert!(retour > -0.05 * arrivee, "renvoyé à {retour} m/s");
        assert!(plus_loin - x < 0.02, "reparti de {}", plus_loin - x);
    }
}

// ---- Tranche 3 : raccords, aiguillages, sections, voies des modèles (ADR-218 D2, D6) ----

use ax_model::dm::commands::rail_section_kind;
use ax_physics::{RailControls, RailSection};

/// Une voie du monde d'un seul segment, de `a` à `b` (au monde), tangentes `ta` et `tb`.
fn troncon(world: &mut PhysicsWorld, id: u32, a: Vec3, ta: Vec3, b: Vec3, tb: Vec3) {
    let segment = RailSegment::new(bout(a, ta, Vec3::Y), bout(b, tb, Vec3::Y)).unwrap();
    world
        .set_world_rail_track(
            Voie(id),
            DVec3::ZERO,
            RailTrack::new(vec![segment], false).unwrap(),
            vec![0],
        )
        .unwrap();
}

/// La voie de chaque essieu du premier bogie, et son état.
fn voie_du_bogie(world: &PhysicsWorld) -> ax_physics::BogieState {
    let b = world.rail_bogies(ASSEMBLY)[0];
    world.bogie_state(b).unwrap()
}

/// T-494 : deux voies raccordées bout à bout (des modules) se parcourent comme une seule : le wagon passe de l'une à
/// l'autre sans dérailler ni perdre de vitesse, dans un sens puis dans l'autre.
#[test]
fn t494_deux_voies_raccordees_se_parcourent_comme_une() {
    for (depart, vitesse, arrivee) in [(3.0_f32, 4.0_f32, 2), (13.0, -4.0, 1)] {
        let mut world = monde();
        troncon(
            &mut world,
            1,
            Vec3::ZERO,
            Vec3::X,
            Vec3::new(8.0, 0.0, 0.0),
            Vec3::X,
        );
        troncon(
            &mut world,
            2,
            Vec3::new(8.0, 0.0, 0.0),
            Vec3::X,
            Vec3::new(24.0, 0.0, 0.0),
            Vec3::X,
        );
        let corps = wagon_monde(&mut world, Vec3::new(depart, HAUTEUR, 0.0), vitesse);
        world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
        for _ in 0..30 {
            world.advance(TICK);
        }
        let etat = voie_du_bogie(&world);
        let v = world.velocity(corps).unwrap().x;
        let x = world.pose(corps).unwrap().translation.x;
        eprintln!(
            "raccord {vitesse:+} : voie {:?}, x {x:.3}, v {v:.4}",
            etat.track
        );
        assert!(!etat.derailed && etat.track == Voie(arrivee), "{etat:?}");
        assert!((v - vitesse).abs() < 0.02, "vitesse {v}");
        assert!((x - (depart + vitesse * 1.5)).abs() < 0.05, "x {x}");
        assert!(
            (etat.travel.abs() - 6.0).abs() < 0.05,
            "parcours {}",
            etat.travel
        );
    }
}

/// Le tronc d'un aiguillage (0 → 8 le long de X) et ses deux branches : 2 tout droit, 3 en quart de cercle de rayon 4
/// vers +Z.
fn aiguillage(world: &mut PhysicsWorld) {
    troncon(
        world,
        1,
        Vec3::ZERO,
        Vec3::X,
        Vec3::new(8.0, 0.0, 0.0),
        Vec3::X,
    );
    troncon(
        world,
        2,
        Vec3::new(8.0, 0.0, 0.0),
        Vec3::X,
        Vec3::new(20.0, 0.0, 0.0),
        Vec3::X,
    );
    troncon(
        world,
        3,
        Vec3::new(8.0, 0.0, 0.0),
        Vec3::X,
        Vec3::new(12.0, 0.0, 4.0),
        Vec3::Z,
    );
}

/// T-495 : l'aiguillage du tronc choisit la branche ; sans préférence, la plus petite ; en talon, d'une branche vers le
/// tronc, il n'y a qu'un chemin.
#[test]
fn t495_l_aiguillage_choisit_la_branche() {
    for (preference, attendue) in [(None, 2), (Some(3), 3), (Some(2), 2)] {
        let mut world = monde();
        aiguillage(&mut world);
        world.set_rail_controls(
            Voie(1),
            RailControls {
                active: u32::MAX,
                next: [None, preference.map(Voie)],
            },
        );
        let corps = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), 3.0);
        world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
        for _ in 0..50 {
            world.advance(TICK);
        }
        let etat = voie_du_bogie(&world);
        let pose = world.pose(corps).unwrap().translation;
        eprintln!(
            "aiguillage {preference:?} : voie {:?}, {pose:?}",
            etat.track
        );
        assert!(!etat.derailed && etat.track == Voie(attendue), "{etat:?}");
        if attendue == 3 {
            assert!(pose.z > 1.0, "dans la courbe : {pose:?}");
            assert!((vitesse(&world, corps) - 3.0).abs() < 0.05);
        } else {
            assert!(pose.z.abs() < 2.0e-3, "tout droit : {pose:?}");
        }
    }
    // En talon : depuis la branche droite vers le tronc, l'aiguillage du tronc ne compte pas.
    let mut world = monde();
    aiguillage(&mut world);
    world.set_rail_controls(
        Voie(1),
        RailControls {
            active: u32::MAX,
            next: [None, Some(Voie(3))],
        },
    );
    let corps = wagon_monde(&mut world, Vec3::new(12.0, HAUTEUR, 0.0), -3.0);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    for _ in 0..40 {
        world.advance(TICK);
    }
    let etat = voie_du_bogie(&world);
    assert!(!etat.derailed && etat.track == Voie(1), "{etat:?}");
}

/// La vitesse le long de X d'un wagon lancé à `depart` sur une droite de 32 blocs (huit segments de 4) qui porte une
/// section du bout 1 au bout 7 (x de 4 à 28) ; `en_marche` : ses commandes.
fn sous_section(kind: u8, speed: f32, depart: f32, en_marche: bool) -> f32 {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 32, &[0; 8]);
    let section = RailSection::between(&voie, 1, 7, kind, speed, 4000.0).unwrap();
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    world.set_rail_sections(Voie(1), vec![section]).unwrap();
    world.set_rail_controls(
        Voie(1),
        RailControls {
            active: u32::from(en_marche),
            next: [None, None],
        },
    );
    let corps = wagon_monde(&mut world, Vec3::new(8.0, HAUTEUR, 0.0), depart);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    for _ in 0..40 {
        world.advance(TICK);
    }
    assert_eq!(
        voie_du_bogie(&world).section,
        if en_marche { kind } else { 0 }
    );
    world.velocity(corps).unwrap().x
}

/// T-496 : les sections commandées (D6) : la chaîne amène à sa vitesse, le frein ramène sans pousser, la gare tient à
/// l'arrêt, le lanceur pousse sans retenir ; arrêtées, elles laissent passer. Une section à rebours mène vers −X.
#[test]
fn t496_les_sections_menent_le_wagon() {
    let chaine = sous_section(rail_section_kind::LIFT, 2.0, 0.0, true);
    let frein = sous_section(rail_section_kind::BRAKE, 2.0, 6.0, true);
    let frein_lent = sous_section(rail_section_kind::BRAKE, 2.0, 1.0, true);
    let gare = sous_section(rail_section_kind::STATION, 0.0, 3.0, true);
    let lanceur = sous_section(rail_section_kind::BOOST, 5.0, 1.0, true);
    let lanceur_vite = sous_section(rail_section_kind::BOOST, 5.0, 7.0, true);
    let arretee = sous_section(rail_section_kind::LIFT, 2.0, 0.5, false);
    eprintln!(
        "chaîne {chaine:.3}, frein {frein:.3} / {frein_lent:.3}, gare {gare:.3}, lanceur {lanceur:.3} / {lanceur_vite:.3}, arrêtée {arretee:.3}"
    );
    assert!((chaine - 2.0).abs() < 0.02);
    assert!((frein - 2.0).abs() < 0.02);
    assert!((frein_lent - 1.0).abs() < 0.02);
    assert!(gare.abs() < 0.02);
    assert!((lanceur - 5.0).abs() < 0.02);
    assert!((lanceur_vite - 7.0).abs() < 0.02);
    assert!((arretee - 0.5).abs() < 0.02);

    // À rebours : du bout 7 au bout 1, la chaîne mène vers −X.
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 32, &[0; 8]);
    let section = RailSection::between(&voie, 7, 1, rail_section_kind::LIFT, 2.0, 4000.0).unwrap();
    assert_eq!(section.sense, -1.0);
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    world.set_rail_sections(Voie(1), vec![section]).unwrap();
    let corps = wagon_monde(&mut world, Vec3::new(16.0, HAUTEUR, 0.0), 0.0);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    for _ in 0..40 {
        world.advance(TICK);
    }
    assert!((world.velocity(corps).unwrap().x + 2.0).abs() < 0.02);
}

/// T-399 : de même au bout de la voie d'un modèle fixe, à deux voies raccordées (le film de la tranche 3 voyait le wagon
/// repartir à 0,5 m/s).
#[test]
fn t399_le_heurtoir_d_une_voie_de_modele_arrete_sans_renvoyer() {
    for arrivee in [2.0_f32, 6.0] {
        let mut world = monde();
        let socle = world
            .add_assembly(
                BodyKind::Static,
                Vec3::new(8.0, -1.0, 0.0),
                Quat::IDENTITY,
                &[BodyCollider {
                    shape: Shape::Cuboid {
                        half_extents: [8.0, 0.1, 1.0],
                    },
                    density: 1000.0,
                    material: ContactMaterial::default(),
                    translation: Vec3::ZERO,
                    rotation: Quat::IDENTITY,
                }],
            )
            .unwrap();
        let droite = |a: f32, b: f32| {
            RailTrack::new(
                vec![RailSegment::new(
                    bout(Vec3::new(a, 1.0, 0.0), Vec3::X, Vec3::Y),
                    bout(Vec3::new(b, 1.0, 0.0), Vec3::X, Vec3::Y),
                )
                .unwrap()],
                false,
            )
            .unwrap()
        };
        world
            .set_owned_rail_track(Voie(1), socle, droite(-8.0, 0.0), vec![0])
            .unwrap();
        world
            .set_owned_rail_track(Voie(2), socle, droite(0.0, 8.0), vec![0])
            .unwrap();
        let corps = wagon_monde(&mut world, Vec3::new(2.0, HAUTEUR, 0.0), arrivee);
        world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
        let mut plus_loin: f32 = 0.0;
        let mut retour: f32 = 0.0;
        for _ in 0..160 {
            world.advance(TICK);
            let x = world.pose(corps).unwrap().translation.x;
            plus_loin = plus_loin.max(x);
            retour = retour.min(world.velocity(corps).unwrap().x);
        }
        let x = world.pose(corps).unwrap().translation.x;
        eprintln!("heurtoir de modèle à {arrivee} m/s : x au plus {plus_loin:.3}, à la fin {x:.3}, retour {retour:.3}");
        assert!(
            (plus_loin - (16.0 - 0.6)).abs() < 0.02,
            "au bout : {plus_loin}"
        );
        assert!(retour > -0.05 * arrivee, "renvoyé à {retour} m/s");
    }
}

/// T-496 : un wagon endormi sur une section arrêtée part quand on la met en marche (le film de la tranche 3 le voyait
/// rester sur place : un moteur de joint ne réveille pas un corps endormi).
#[test]
fn t496_une_section_mise_en_marche_reveille_le_wagon() {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 32, &[0; 8]);
    let section = RailSection::between(&voie, 1, 7, rail_section_kind::LIFT, 2.0, 4000.0).unwrap();
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    world.set_rail_sections(Voie(1), vec![section]).unwrap();
    let arretee = RailControls {
        active: 0,
        next: [None, None],
    };
    world.set_rail_controls(Voie(1), arretee);
    let corps = wagon_monde(&mut world, Vec3::new(8.0, HAUTEUR, 0.0), 0.0);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    for _ in 0..200 {
        world.advance(TICK);
    }
    assert_eq!(
        world.is_sleeping(corps),
        Some(true),
        "le wagon à l'arrêt s'endort"
    );
    world.set_rail_controls(
        Voie(1),
        RailControls {
            active: 1,
            ..arretee
        },
    );
    for _ in 0..20 {
        world.advance(TICK);
    }
    let v = world.velocity(corps).unwrap().x;
    assert!((v - 2.0).abs() < 0.02, "parti à {v}");
}

/// Les refus d'une section : des bouts hors de la voie ou confondus, un genre inconnu, un effort nul ; plus de
/// `MAX_SECTIONS`.
#[test]
fn t496_une_section_refusee_se_nomme() {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 32, &[0; 8]);
    assert!(RailSection::between(&voie, 1, 9, rail_section_kind::LIFT, 1.0, 1.0).is_none());
    assert!(RailSection::between(&voie, 3, 3, rail_section_kind::LIFT, 1.0, 1.0).is_none());
    assert!(RailSection::between(&voie, 1, 2, 0, 1.0, 1.0).is_none());
    assert!(RailSection::between(&voie, 1, 2, rail_section_kind::LAST + 1, 1.0, 1.0).is_none());
    assert!(RailSection::between(&voie, 1, 2, rail_section_kind::LIFT, 1.0, 0.0).is_none());
    assert!(RailSection::between(&voie, 1, 2, rail_section_kind::LIFT, -1.0, 1.0).is_none());
    let une = RailSection::between(&voie, 1, 2, rail_section_kind::LIFT, 1.0, 1.0).unwrap();
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    assert_eq!(
        world.set_rail_sections(Voie(1), vec![une; ax_physics::MAX_SECTIONS + 1]),
        Err(RailGuideError::InvalidSetting)
    );
    assert_eq!(
        world.set_rail_sections(Voie(9), vec![une]),
        Err(RailGuideError::MissingTrack)
    );
    assert!(world.set_rail_sections(Voie(1), vec![une; 3]).is_ok());
}

/// Une plate-forme de 2000 kg, sans gravité, qui porte une voie de modèle de 24 blocs le long de son X, une gare (vitesse
/// 0) de son bout 2 à son bout 3 (x de 12 à 18) ; le wagon y est lancé à 2 m/s.
fn plate_forme(world: &mut PhysicsWorld) -> (BodyId, BodyId) {
    world.set_gravity(Vec3::ZERO);
    let plate = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(12.0, -1.0, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [12.0, 0.5, 1.0],
                },
                density: 2000.0 / (24.0 * 1.0 * 2.0),
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    let segments = (0..4)
        .map(|i| {
            let x = -12.0 + 6.0 * i as f32;
            RailSegment::new(
                bout(Vec3::new(x, 1.0, 0.0), Vec3::X, Vec3::Y),
                bout(Vec3::new(x + 6.0, 1.0, 0.0), Vec3::X, Vec3::Y),
            )
            .unwrap()
        })
        .collect();
    let voie = RailTrack::new(segments, false).unwrap();
    let gare = RailSection::between(&voie, 2, 3, rail_section_kind::STATION, 0.0, 1.0e5).unwrap();
    world
        .set_owned_rail_track(Voie(1), plate, voie, vec![0; 4])
        .unwrap();
    world.set_rail_sections(Voie(1), vec![gare]).unwrap();
    let wagon = wagon_monde(world, Vec3::new(4.0, HAUTEUR, 0.0), 2.0);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(wagon)]);
    (plate, wagon)
}

/// T-497 : une voie de modèle bouge avec son corps et lui rend la réaction : la gare qui arrête le wagon sur la
/// plate-forme libre la met en mouvement, la quantité de mouvement gardée (500 kg à 2 m/s).
#[test]
fn t497_une_voie_de_modele_rend_la_reaction() {
    let mut world = monde();
    let (plate, wagon) = plate_forme(&mut world);
    for _ in 0..80 {
        world.advance(TICK);
    }
    let v_plate = world.velocity(plate).unwrap().x;
    let v_wagon = world.velocity(wagon).unwrap().x;
    let etat = voie_du_bogie(&world);
    eprintln!("plate-forme {v_plate:.4} m/s, wagon {v_wagon:.4} m/s, {etat:?}");
    assert!(!etat.derailed && etat.track == Voie(1));
    assert_eq!(etat.section, rail_section_kind::STATION);
    // La réaction passe par la voie, au-dessus du centre de la plate-forme : elle la fait aussi tourner, et le centre de
    // chaque corps n'a pas la même vitesse ; la quantité de mouvement, elle, se garde.
    let quantite = 500.0 * v_wagon + 2000.0 * v_plate;
    assert!(
        (quantite - 1000.0).abs() < 5.0,
        "quantité de mouvement {quantite}"
    );
    assert!(v_plate > 0.3, "la plate-forme part : {v_plate}");
    assert!(
        etat.speed.abs() < 0.01,
        "à l'arrêt sur la plate-forme : {}",
        etat.speed
    );
}

/// T-498 : la voie d'un modèle part avec son corps : retiré, le wagon cherche une voie, n'en trouve pas et déraille ;
/// migré d'une grappe à l'autre avec le wagon, elle le porte encore.
#[test]
fn t498_la_voie_de_modele_suit_son_corps() {
    let mut world = monde();
    let (plate, _) = plate_forme(&mut world);
    world.advance(TICK);
    assert!(world.remove_body(plate));
    world.advance(TICK);
    assert_eq!(world.rail_track_count(), 0);
    for _ in 0..30 {
        world.advance(TICK);
    }
    assert!(voie_du_bogie(&world).derailed);

    let mut depart = monde();
    let mut arrivee = monde();
    arrivee.set_gravity(Vec3::ZERO);
    let (plate, _) = plate_forme(&mut depart);
    const PLATE: Handle = Handle {
        index: 8,
        generation: 1,
    };
    depart.set_body_identity(plate, PLATE, 0);
    for _ in 0..5 {
        depart.advance(TICK);
    }
    depart
        .transfer_assemblies(&mut arrivee, &[ASSEMBLY, PLATE])
        .unwrap();
    assert_eq!(depart.rail_track_count(), 0);
    assert_eq!(arrivee.rail_track_count(), 1);
    for _ in 0..80 {
        arrivee.advance(TICK);
    }
    let etat = voie_du_bogie(&arrivee);
    assert!(!etat.derailed && etat.track == Voie(1), "{etat:?}");
    assert_eq!(etat.section, rail_section_kind::STATION);
}

/// Le module d'essai et le wagonnet de mine tels que le jeu les pose (`content/test/.../rails`) : un socle fixe, le
/// tronc de z = 0 à −6 avec son lanceur, la branche droite jusqu'à −14 ; un wagon de 300 kg, son bogie à 0,15 sous un
/// nœud, essieux à ±0,38. Le wagon lancé arrive au heurtoir et y reste.
#[test]
fn t499_le_module_d_essai_arrete_le_wagonnet_au_heurtoir() {
    let mut world = monde();
    let socle = world
        .add_assembly(
            BodyKind::Static,
            Vec3::ZERO,
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [5.5, 0.012, 7.5],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::new(-4.5, 0.012, -7.0),
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    let point = |z: f32| bout(Vec3::new(0.0, 0.125, z), -Vec3::Z, Vec3::Y);
    let tronc = RailTrack::new(
        vec![
            RailSegment::new(point(0.0), point(-3.0)).unwrap(),
            RailSegment::new(point(-3.0), point(-6.0)).unwrap(),
        ],
        false,
    )
    .unwrap();
    let lanceur =
        RailSection::between(&tronc, 0, 1, rail_section_kind::BOOST, 6.0, 3000.0).unwrap();
    world
        .set_owned_rail_track(Voie(1 << 30), socle, tronc, vec![0, 0])
        .unwrap();
    world
        .set_rail_sections(Voie(1 << 30), vec![lanceur])
        .unwrap();
    let droite = RailTrack::new(
        vec![RailSegment::new(point(-6.0), point(-14.0)).unwrap()],
        false,
    )
    .unwrap();
    world
        .set_owned_rail_track(Voie((1 << 30) + 1), socle, droite, vec![0])
        .unwrap();
    let wagon = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(0.0, 0.125, -1.2),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [0.45, 0.27, 0.64],
                },
                density: 300.0 / (0.9 * 0.54 * 1.28),
                material: ContactMaterial::default(),
                translation: Vec3::new(0.0, 0.58, 0.0),
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    world.set_body_identity(wagon, ASSEMBLY, 0);
    let spec = BogieSpec {
        body: wagon,
        frame: (Vec3::new(0.0, 0.15, 0.0), Quat::IDENTITY),
        axles: vec![0.38, -0.38],
        height: 0.15,
        retention: RailRetention::Captive { break_force: 0.0 },
        end: TrackEndMode::Buffer,
        powered: None,
        driven: false,
        traction: None,
    };
    world.attach_rail_bogies(ASSEMBLY, &[spec]);
    let mut plus_loin: f32 = 0.0;
    let mut retour: f32 = 0.0;
    for _ in 0..120 {
        world.advance(TICK);
        let z = world.pose(wagon).unwrap().translation.z;
        plus_loin = plus_loin.min(z);
        retour = retour.max(world.velocity(wagon).unwrap().z);
    }
    let z = world.pose(wagon).unwrap().translation.z;
    eprintln!(
        "module d'essai : z au plus {plus_loin:.3}, à la fin {z:.3}, retour {retour:.3} m/s, {:?}",
        voie_du_bogie(&world)
    );
    assert!((plus_loin + 13.62).abs() < 0.02, "au bout : {plus_loin}");
    assert!(retour < 0.05, "renvoyé à {retour} m/s");
    assert!((z - plus_loin).abs() < 0.01, "reparti de {}", z - plus_loin);
}

/// Un véhicule sans roue ni groupe motopropulseur : ce qu'une rame sur rails déclare au natif.
fn vehicule_sur_rails() -> VehicleDesc {
    VehicleDesc {
        flags: 0,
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
            max_rpm: 9000.0,
            inertia: 0.3,
            braking_torque: 25.0,
            starter_time: 0.0,
        },
        transmission: TransmissionDesc {
            kind: ax_model::dm::vehicle::transmission_kind::DIRECT,
            final_drive: 10.0,
            shift_time: 0.0,
            auto_shift_up_rpm: 6200.0,
            auto_shift_down_rpm: 2200.0,
            efficiency: 0.95,
        },
        differential: DifferentialDesc {
            kind: 0,
            front_rear_split: 0.0,
            lock: 0.0,
        },
        steering: SteeringDesc {
            max_angle: 0.0,
            speed: 3.0,
            return_speed: 4.0,
            speed_sensitivity: 0.0,
            ackermann: 0.0,
        },
        brakes: BrakesDesc {
            max_torque_front: 0.0,
            max_torque_rear: 0.0,
            handbrake_torque: 0.0,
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
        wheels: Vec::new(),
        torque_curve: vec![[0.0, 600.0], [3000.0, 600.0], [9000.0, 200.0]],
        gears: Vec::new(),
        surfaces: Vec::new(),
    }
}

const TRACTION: TractionDesc = TractionDesc {
    force: 3000.0,
    max_speed: 8.0,
    reverse_speed: 3.0,
    brake_force: 6000.0,
    hold_force: 0.0,
};

/// Le wagon moteur d'une traction : sur une voie du monde, avec son véhicule déclaré au natif, son conducteur et son
/// entrée posés à chaque pas par `entree`.
fn wagon_moteur(traction: TractionDesc, vitesse: f32) -> (PhysicsWorld, BodyId) {
    wagon_moteur_en(traction, 4.0, vitesse)
}

/// Le même, posé à `x` sur la voie.
fn wagon_moteur_en(traction: TractionDesc, x: f32, vitesse: f32) -> (PhysicsWorld, BodyId) {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 400, &[0; 100]);
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    let corps = wagon_monde(&mut world, Vec3::new(x, HAUTEUR, 0.0), vitesse);
    let mut spec = retenu(corps);
    spec.driven = true;
    spec.traction = Some(traction);
    let mut desc = vehicule_sur_rails();
    desc.rail = Some(RailDesc {
        bogies: Vec::new(),
        powered: None,
        traction: Some(traction),
    });
    world.attach_vehicle(
        ASSEMBLY,
        &[corps],
        desc,
        &[],
        &[],
        &[],
        ax_physics::CollisionGroups::ALL,
    );
    assert_eq!(world.attach_rail_bogies(ASSEMBLY, &[spec]), 1);
    (world, corps)
}

fn entree(throttle: f32, brake: f32, handbrake: f32) -> VehicleInput {
    VehicleInput {
        throttle,
        brake,
        handbrake,
        ..VehicleInput::NONE
    }
}

fn vitesse_du_bogie(world: &PhysicsWorld) -> f32 {
    world
        .bogie_state(world.rail_bogies(ASSEMBLY)[0])
        .unwrap()
        .speed
}

fn rouler(world: &mut PhysicsWorld, secondes: f32, input: &VehicleInput, conducteur: bool) {
    // Le client renvoie son entrée à chaque tick : elle réveille aussi la rame que son frein a endormie.
    for _ in 0..(secondes / TICK).round() as u32 {
        world
            .set_vehicle_input(ASSEMBLY, input, conducteur)
            .unwrap();
        world.advance(TICK);
    }
}

/// T-515 (ADR-218 D6, tranche 4) : un bogie moteur tire sa rame. L'accélérateur pousse jusqu'à la vitesse maximale et la tient,
/// une demi-pédale vise la moitié, le frein ramène à l'arrêt sans jamais faire repartir en arrière.
#[test]
fn t4_un_bogie_moteur_tire_la_rame_et_le_frein_l_arrete() {
    let (mut world, _) = wagon_moteur(TRACTION, 0.0);
    rouler(&mut world, 0.3, &entree(1.0, 0.0, 0.0), true);
    let au_depart = vitesse_du_bogie(&world);
    rouler(&mut world, 5.0, &entree(1.0, 0.0, 0.0), true);
    let plein = vitesse_du_bogie(&world);
    eprintln!("après 0,3 s : {au_depart:.3} ; plein : {plein:.3}");
    // 3000 N par essieu, deux essieux, 500 kg : 12 m/s² ; après 0,3 s, 3,6 m/s.
    assert!((au_depart - 3.6).abs() < 0.3, "départ : {au_depart}");
    assert!((plein - 8.0).abs() < 0.05, "plein : {plein}");
    // Une demi-pédale vise la moitié de la vitesse maximale.
    let (mut doux, _) = wagon_moteur(TRACTION, 0.0);
    rouler(&mut doux, 6.0, &entree(0.5, 0.0, 0.0), true);
    assert!(
        (vitesse_du_bogie(&doux) - 4.0).abs() < 0.05,
        "demi : {}",
        vitesse_du_bogie(&doux)
    );
    // L'accélérateur relâché ne retient pas : la rame roule libre.
    rouler(&mut world, 2.0, &entree(0.0, 0.0, 0.0), true);
    assert!((vitesse_du_bogie(&world) - 8.0).abs() < 0.05);
    // 12 000 N pour 500 kg : de 8 m/s à l'arrêt en 0,33 s. Le frein tenu 0,3 s de plus à l'arrêt changerait le sens :
    // on le lâche à 0,5 s.
    let mut plus_bas = f32::INFINITY;
    for _ in 0..10 {
        world
            .set_vehicle_input(ASSEMBLY, &entree(0.0, 1.0, 0.0), true)
            .unwrap();
        world.advance(TICK);
        plus_bas = plus_bas.min(vitesse_du_bogie(&world));
    }
    rouler(&mut world, 2.0, &entree(0.0, 0.0, 0.0), true);
    plus_bas = plus_bas.min(vitesse_du_bogie(&world));
    eprintln!("freinée : plus bas {plus_bas:.4}");
    assert!(plus_bas > -0.05, "le frein a renversé la rame : {plus_bas}");
    assert!(vitesse_du_bogie(&world).abs() < 0.05);
}

/// T-515 : le frein tenu à l'arrêt change le sens (comme la boîte d'une voiture) : accélérateur et frein s'échangent, et la rame
/// recule jusqu'à la vitesse de marche arrière.
#[test]
fn t4_le_frein_tenu_a_l_arret_inverse_la_marche() {
    let (mut world, _) = wagon_moteur_en(TRACTION, 100.0, 0.0);
    rouler(&mut world, 0.5, &entree(0.0, 1.0, 0.0), true);
    rouler(&mut world, 5.0, &entree(0.0, 1.0, 0.0), true);
    let arriere = vitesse_du_bogie(&world);
    eprintln!("marche arrière : {arriere:.3}");
    assert!((arriere + 3.0).abs() < 0.05, "marche arrière : {arriere}");
    // Le frein devenu accélérateur : relâché, la rame garde sa vitesse ; l'accélérateur devenu frein l'arrête.
    rouler(&mut world, 0.3, &entree(1.0, 0.0, 0.0), true);
    assert!(vitesse_du_bogie(&world).abs() < 0.1);
}

/// T-515 : sans conducteur, la rame roule libre ; avec une force de tenue, elle s'arrête à l'arrêt et y reste.
#[test]
fn t4_sans_conducteur_la_rame_roule_libre_ou_tient_son_arret() {
    let (mut libre, _) = wagon_moteur(TRACTION, 5.0);
    rouler(&mut libre, 3.0, &VehicleInput::NONE, false);
    assert!((vitesse_du_bogie(&libre) - 5.0).abs() < 0.05);
    let (mut tenu, _) = wagon_moteur(
        TractionDesc {
            hold_force: 3000.0,
            ..TRACTION
        },
        0.3,
    );
    rouler(&mut tenu, 3.0, &VehicleInput::NONE, false);
    assert!(
        vitesse_du_bogie(&tenu).abs() < 0.02,
        "tenue : {}",
        vitesse_du_bogie(&tenu)
    );
}

/// T-515 : un bogie moteur sans traction déclarée est refusé ; sans conducteur ni moteur, rien ne le pousse.
#[test]
fn t4_un_bogie_moteur_demande_la_traction() {
    let mut world = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 64, &[0; 16]);
    world
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    let corps = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), 0.0);
    let mut spec = retenu(corps);
    spec.driven = true;
    assert_eq!(world.attach_rail_bogies(ASSEMBLY, &[spec]), 0);
}

const REMORQUE: Handle = Handle {
    index: 8,
    generation: 1,
};

/// Une voie du monde : 30 blocs droits vers +X, puis un quart de cercle de rayon 40 vers +Z (quatre segments), puis 60
/// blocs droits vers +Z.
fn voie_en_courbe() -> RailTrack {
    let mut segments = vec![RailSegment::new(
        bout(Vec3::ZERO, Vec3::X, Vec3::Y),
        bout(Vec3::new(30.0, 0.0, 0.0), Vec3::X, Vec3::Y),
    )
    .unwrap()];
    let point = |degres: f32| {
        let phi = degres.to_radians();
        bout(
            Vec3::new(30.0 + 40.0 * phi.sin(), 0.0, 40.0 - 40.0 * phi.cos()),
            Vec3::new(phi.cos(), 0.0, phi.sin()),
            Vec3::Y,
        )
    };
    for i in 0..4 {
        let (a, b) = (i as f32 * 22.5, (i + 1) as f32 * 22.5);
        segments.push(RailSegment::new(point(a), point(b)).unwrap());
    }
    segments.push(
        RailSegment::new(
            bout(Vec3::new(70.0, 0.0, 40.0), Vec3::Z, Vec3::Y),
            bout(Vec3::new(70.0, 0.0, 100.0), Vec3::Z, Vec3::Y),
        )
        .unwrap(),
    );
    RailTrack::new(segments, false).unwrap()
}

fn etat_de(world: &PhysicsWorld, assembly: Handle) -> ax_physics::BogieState {
    world.bogie_state(world.rail_bogies(assembly)[0]).unwrap()
}

/// Un attelage rigide : les trois axes de translation bloqués, les rotations libres, d'une ancre à l'arrière du premier
/// corps à une ancre à l'avant du second (leur repère local : l'avant est −Z).
fn attelage(arriere: Vec3, avant: Vec3) -> JointSpec {
    JointSpec {
        kind: JointKind::Generic,
        frame_a: (arriere, Quat::IDENTITY),
        frame_b: (avant, Quat::IDENTITY),
        limits: None,
        motor: None,
        friction: None,
        breaking: BreakThresholds::NONE,
        axes: [
            AxisMode::Locked,
            AxisMode::Locked,
            AxisMode::Locked,
            AxisMode::Free,
            AxisMode::Free,
            AxisMode::Free,
        ],
        max_length: 0.0,
        rest_length: 0.0,
        stiffness: 0.0,
        damping: 0.0,
        collide: false,
        jam: None,
    }
}

/// T-516 (ADR-218 D7, tranche 4) : une rame de deux assemblies attachées, chacune avec son bogie. Le bogie moteur de la motrice
/// tire la remorque à travers un quart de cercle, sans que l'une ou l'autre quitte la voie ni que l'attelage se détende ;
/// le frein les arrête ensemble, sans choc entre elles.
#[test]
fn t4_une_rame_attelee_suit_son_bogie_moteur_dans_la_courbe() {
    let mut world = monde();
    world
        .set_world_rail_track(Voie(1), DVec3::ZERO, voie_en_courbe(), vec![0; 6])
        .unwrap();
    // La motrice à x = 6, la remorque 2,4 blocs derrière elle (leurs centres), 0,4 bloc d'écart entre les caisses.
    let motrice = wagon_monde(&mut world, Vec3::new(6.0, HAUTEUR, 0.0), 0.0);
    let remorque = wagon_monde(&mut world, Vec3::new(3.6, HAUTEUR, 0.0), 0.0);
    world.set_body_identity(remorque, REMORQUE, 0);
    world
        .add_joint(
            ASSEMBLY,
            0,
            motrice,
            remorque,
            &attelage(Vec3::new(0.0, 0.0, 1.2), Vec3::new(0.0, 0.0, -1.2)),
        )
        .unwrap();
    let mut desc = vehicule_sur_rails();
    desc.rail = Some(RailDesc {
        bogies: Vec::new(),
        powered: None,
        traction: Some(TRACTION),
    });
    world.attach_vehicle(
        ASSEMBLY,
        &[motrice],
        desc,
        &[],
        &[],
        &[],
        ax_physics::CollisionGroups::ALL,
    );
    let mut moteur = retenu(motrice);
    moteur.driven = true;
    moteur.traction = Some(TRACTION);
    assert_eq!(world.attach_rail_bogies(ASSEMBLY, &[moteur]), 1);
    assert_eq!(world.attach_rail_bogies(REMORQUE, &[retenu(remorque)]), 1);
    let mut ecart_max = 0.0_f32;
    let mut plus_loin_en_z = 0.0_f32;
    for _ in 0..(14.0 / TICK) as u32 {
        world
            .set_vehicle_input(ASSEMBLY, &entree(1.0, 0.0, 0.0), true)
            .unwrap();
        world.advance(TICK);
        let (a, b) = (
            world.pose(motrice).unwrap().translation,
            world.pose(remorque).unwrap().translation,
        );
        ecart_max = ecart_max.max(((a - b).length() - 2.4).abs());
        plus_loin_en_z = plus_loin_en_z.max(b.z);
    }
    let (m, r) = (etat_de(&world, ASSEMBLY), etat_de(&world, REMORQUE));
    eprintln!(
        "rame : motrice {:.2} m/s s={:.1} ; remorque {:.2} m/s s={:.1} ; écart d'attelage max {ecart_max:.3} ; z max {plus_loin_en_z:.1}",
        m.speed, m.travel, r.speed, r.travel
    );
    assert!(!m.derailed && !r.derailed, "déraillé : {m:?} {r:?}");
    assert!(m.track == Voie(1) && r.track == Voie(1));
    assert!(
        plus_loin_en_z > 20.0,
        "la remorque a passé la courbe : {plus_loin_en_z}"
    );
    assert!(
        (m.speed - 8.0).abs() < 0.1 && (r.speed - m.speed).abs() < 0.1,
        "vitesses {m:?} {r:?}"
    );
    assert!(
        ecart_max < 0.15,
        "l'attelage s'est détendu ou comprimé de {ecart_max}"
    );
    // Le frein les arrête ensemble.
    let mut plus_bas = f32::INFINITY;
    for _ in 0..(3.0 / TICK) as u32 {
        world
            .set_vehicle_input(ASSEMBLY, &entree(0.0, 1.0, 0.0), true)
            .unwrap();
        world.advance(TICK);
        plus_bas = plus_bas.min(etat_de(&world, ASSEMBLY).speed);
        if etat_de(&world, ASSEMBLY).speed.abs() < 0.05 {
            break;
        }
    }
    rouler(&mut world, 1.0, &entree(0.0, 0.0, 0.0), true);
    let (m, r) = (etat_de(&world, ASSEMBLY), etat_de(&world, REMORQUE));
    assert!(
        m.speed.abs() < 0.1 && r.speed.abs() < 0.1,
        "à l'arrêt : {m:?} {r:?}"
    );
    assert!(plus_bas > -0.1, "la rame a reculé : {plus_bas}");
}

// --- Suite du chantier 11 : la voie d'un corps mené, le dévers, la courbe d'un rail de Minecraft, le coût ---

/// Un socle porteur d'une voie droite de 30 blocs vers +X, d'un genre de corps donné, et un wagon lancé dessus.
fn socle_a_voie(kind: BodyKind, vitesse: f32) -> (PhysicsWorld, BodyId, BodyId) {
    let mut world = monde();
    let socle = world
        .add_assembly(
            kind,
            Vec3::new(0.0, -1.0, 0.0),
            Quat::IDENTITY,
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [30.0, 0.5, 1.0],
                },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    world
        .set_owned_rail_track(
            Voie(1 << 30),
            socle,
            droite(Vec3::new(0.0, 1.0, 0.0), Vec3::X, 30.0),
            vec![0],
        )
        .unwrap();
    let wagon = wagon_monde(&mut world, Vec3::new(4.0, HAUTEUR, 0.0), vitesse);
    world.attach_rail_bogies(ASSEMBLY, &[retenu(wagon)]);
    (world, socle, wagon)
}

/// T-1040 (ADR-218 D9) : au monde prédit d'un client, la voie d'une autre assembly est portée par un proxy, un corps
/// cinématique reposé à chaque pas. Le wagon y roule comme sur le module fixe du serveur ; et si le porteur avance, il
/// avance avec lui.
#[test]
fn t1040_la_voie_d_un_corps_mene_porte_comme_celle_d_un_corps_fixe() {
    let (mut fixe, _, a) = socle_a_voie(BodyKind::Static, 6.0);
    let (mut mene, socle, b) = socle_a_voie(BodyKind::Kinematic, 6.0);
    let mut pire: f32 = 0.0;
    for _ in 0..60 {
        fixe.advance(TICK);
        mene.set_kinematic_pose(socle, Vec3::new(0.0, -1.0, 0.0), Quat::IDENTITY);
        mene.advance(TICK);
        let (p, q) = (fixe.pose(a).unwrap(), mene.pose(b).unwrap());
        pire = pire.max((p.translation - q.translation).length());
    }
    eprintln!("T-1040 : écart {pire:.6} bloc sur 3 s à 6 m/s");
    assert!(fixe.pose(a).unwrap().translation.x > 20.0);
    assert!(pire < 1.0e-3, "écart {pire}");
    assert_eq!(voie_du_bogie(&mene).track, Voie(1 << 30));

    // Un navire qui avance à 3 m/s : le wagon à l'arrêt sur lui avance avec lui, sans glisser le long de sa voie.
    let (mut mene, socle, b) = socle_a_voie(BodyKind::Kinematic, 3.0);
    let depart = mene.pose(b).unwrap().translation.x;
    for tick in 1..=60 {
        mene.set_kinematic_pose(
            socle,
            Vec3::new(3.0 * TICK * tick as f32, -1.0, 0.0),
            Quat::IDENTITY,
        );
        mene.advance(TICK);
    }
    let glisse = mene.pose(b).unwrap().translation.x - depart - 9.0;
    eprintln!("T-1040 : glissement sur un porteur à 3 m/s : {glisse:.4} bloc en 9 blocs");
    assert!(glisse.abs() < 0.1, "glissement {glisse}");
}

/// L'angle, en degrés, entre le haut du wagon et celui de la voie sous un point de lui.
fn devers(world: &PhysicsWorld, corps: BodyId, voie: &RailTrack, sous: Vec3) -> f32 {
    let pose = world.pose(corps).unwrap();
    let (s, _) = voie.nearest(sous);
    let haut = pose.rotation * Vec3::Y;
    haut.angle_between(voie.frame(s).up).to_degrees()
}

/// T-1041 : une voie qui se vrille — un tour entier de dévers en 24 blocs — tient le roulis du wagon à toute vitesse : sous
/// l'essieu qui le tient, le haut du wagon est celui de la voie.
#[test]
fn t1041_une_voie_vrillee_tient_le_roulis_a_grande_vitesse() {
    let haut = |i: usize| {
        let phi = (i as f32 * 30.0).to_radians();
        Vec3::new(0.0, phi.cos(), phi.sin())
    };
    let segments = (0..12)
        .map(|i| {
            RailSegment::new(
                bout(Vec3::new(2.0 * i as f32, 0.0, 0.0), Vec3::X, haut(i)),
                bout(
                    Vec3::new(2.0 * (i + 1) as f32, 0.0, 0.0),
                    Vec3::X,
                    haut(i + 1),
                ),
            )
            .unwrap()
        })
        .collect();
    let voie = RailTrack::new(segments, false).unwrap();
    for vise in [5.0_f32, 10.0, 20.0] {
        let mut world = monde();
        let id = world.add_rail_track(None, voie.clone()).unwrap();
        let corps = wagon(&mut world, &voie, 1.5, vise);
        world.add_bogie(ASSEMBLY, id, &retenu(corps)).unwrap();
        let mut pire: f32 = 0.0;
        let mut lache: f32 = 0.0;
        for _ in 0..(20.0 / vise / TICK) as usize {
            world.advance(TICK);
            let pose = world.pose(corps).unwrap();
            // L'essieu avant tient seul le roulis d'un corps rigide : deux essieux n'ont pas le même sur une voie vrillée.
            let avant = pose.translation + pose.rotation * Vec3::new(0.0, -HAUTEUR, -0.6);
            pire = pire.max(devers(&world, corps, &voie, avant));
            lache = lache.max(ecart(&world, corps, &voie));
        }
        eprintln!(
            "T-1041 : à {vise} m/s, dévers en écart de {pire:.2}°, essieu à {lache:.4} bloc de la voie, {:.2} m/s à la fin",
            vitesse(&world, corps)
        );
        assert!(!voie_du_bogie(&world).derailed);
        assert!(pire < 0.5, "à {vise} m/s : dévers en écart de {pire}°");
        assert!(
            lache < 0.05,
            "à {vise} m/s : essieu à {lache} bloc de la voie"
        );
    }
}

/// T-1042 : la courbe d'un rail de Minecraft (un quart de cercle de rayon 0,5) selon l'empattement et la vitesse.
#[test]
fn t1042_un_bogie_passe_la_courbe_d_un_rail_de_minecraft() {
    let voie = RailTrack::new(
        vec![
            RailSegment::new(
                bout(Vec3::ZERO, Vec3::X, Vec3::Y),
                bout(Vec3::new(6.0, 0.0, 0.0), Vec3::X, Vec3::Y),
            )
            .unwrap(),
            RailSegment::new(
                bout(Vec3::new(6.0, 0.0, 0.0), Vec3::X, Vec3::Y),
                bout(Vec3::new(6.5, 0.0, 0.5), Vec3::Z, Vec3::Y),
            )
            .unwrap(),
            RailSegment::new(
                bout(Vec3::new(6.5, 0.0, 0.5), Vec3::Z, Vec3::Y),
                bout(Vec3::new(6.5, 0.0, 14.5), Vec3::Z, Vec3::Y),
            )
            .unwrap(),
        ],
        false,
    )
    .unwrap();
    for empattement in [0.4_f32, 0.76, 1.2] {
        for vise in [2.0_f32, 4.0, 8.0] {
            let mut world = monde();
            let id = world.add_rail_track(None, voie.clone()).unwrap();
            let corps = wagon(&mut world, &voie, 3.0, vise);
            let mut spec = retenu(corps);
            spec.axles = vec![empattement / 2.0, -empattement / 2.0];
            world.add_bogie(ASSEMBLY, id, &spec).unwrap();
            let mut pire: f32 = 0.0;
            for _ in 0..(8.0 / vise / DT) as usize {
                world.advance(DT);
                let pose = world.pose(corps).unwrap();
                for a in [empattement / 2.0, -empattement / 2.0] {
                    let point = pose.translation + pose.rotation * Vec3::new(0.0, -HAUTEUR, -a);
                    pire = pire.max(voie.nearest(point).1);
                }
            }
            let (etat, fin) = (voie_du_bogie(&world), world.pose(corps).unwrap());
            eprintln!(
                "T-1042 : empattement {empattement}, {vise} m/s : écart {pire:.4} bloc, sortie à {:.2} m/s, z {:.2}, déraillé {}",
                vitesse(&world, corps),
                fin.translation.z,
                etat.derailed
            );
            assert!(!etat.derailed, "empattement {empattement} à {vise} m/s");
            assert!(
                fin.translation.z > 1.0,
                "il est sorti de la courbe : {fin:?}"
            );
            assert!(
                pire < 0.1,
                "empattement {empattement} à {vise} m/s : {pire}"
            );
        }
    }
}

/// La mesure de coût des rails (ADR-218, B-xx) : à lancer seule, machine calme, `--release -- --ignored --nocapture`.
/// Des wagons de deux essieux sur une voie du monde, selon leur nombre et celui des segments.
#[test]
#[ignore = "mesure de coût, machine calme"]
fn mesure_du_cout_des_rails() {
    // La construction : un cercle de quatre quarts, refait assez de fois pour 4 096 segments.
    let mut durees: Vec<f64> = (0..50)
        .map(|_| {
            let debut = std::time::Instant::now();
            for _ in 0..1024 {
                std::hint::black_box(cercle(Vec3::ZERO, 8.0, Vec3::X, Vec3::Z, false));
            }
            debut.elapsed().as_secs_f64() * 1.0e6
        })
        .collect();
    durees.sort_by(f64::total_cmp);
    eprintln!(
        "coût : construire 4096 segments courbes : médiane {:.0} µs, p95 {:.0} µs",
        durees[25], durees[47]
    );
    for segments in [16_usize, 256, 4096] {
        for wagons in [0_u32, 1, 8, 32] {
            let mut world = monde();
            for rang in 0..wagons.max(1) {
                let (origine, voie, genres) = droite_du_monde(
                    DVec3::new(0.0, 0.0, 4.0 * f64::from(rang)),
                    segments * 4,
                    &vec![0; segments],
                );
                world
                    .set_world_rail_track(Voie(rang + 1), origine, voie, genres)
                    .unwrap();
                if rang < wagons {
                    let corps = wagon_monde(
                        &mut world,
                        Vec3::new(segments as f32 * 2.0, HAUTEUR, 4.0 * rang as f32),
                        0.5,
                    );
                    let assembly = Handle {
                        index: 100 + rang,
                        generation: 1,
                    };
                    world.set_body_identity(corps, assembly, 0);
                    world.attach_rail_bogies(assembly, &[retenu(corps)]);
                }
            }
            for _ in 0..20 {
                world.advance(TICK);
            }
            let mut durees: Vec<f64> = (0..200)
                .map(|_| {
                    let debut = std::time::Instant::now();
                    world.advance(TICK);
                    debut.elapsed().as_secs_f64() * 1.0e6
                })
                .collect();
            durees.sort_by(f64::total_cmp);
            eprintln!(
                "coût : {segments} segments par voie, {wagons} wagons : médiane {:.1} µs par tick, p95 {:.1} µs",
                durees[100], durees[190]
            );
        }
    }
}

/// T-1044 : un wagon `gravity` posé dans la pente d'une voie ne déraille pas sur le bruit du solveur : au premier sous-pas
/// ses essieux ne portent encore rien, et un effort de côté de 0,01 N y dépassait toute charge. Il descend la rampe, passe
/// la courbe et parcourt la voie. Le choc du heurtoir n'est pas jugé ici : à 4 m/s, il soulève l'essieu arrière d'un wagon
/// si court (empattement 1,2) de plus que son boudin.
#[test]
fn t1044_un_essieu_qui_ne_porte_pas_encore_ne_deraille_pas() {
    let mut world = monde();
    let pente = Vec3::new(0.0, -1.0 / 6.0, 1.0).normalize();
    let bouts = [
        bout(Vec3::new(4.0, 1.1, 1.0), pente, Vec3::Y),
        bout(Vec3::new(4.0, 0.1, 7.0), Vec3::Z, Vec3::Y),
        bout(Vec3::new(8.0, 0.1, 11.0), Vec3::X, Vec3::Y),
        bout(Vec3::new(14.0, 0.1, 11.0), Vec3::X, Vec3::Y),
    ]
    .map(|b| {
        let haut = (Vec3::Y - b.tangent * b.tangent.dot(Vec3::Y)).normalize();
        bout(b.position, b.tangent, haut)
    });
    let segments = bouts
        .windows(2)
        .map(|paire| RailSegment::new(paire[0], paire[1]).unwrap())
        .collect();
    let voie = RailTrack::new(segments, false).unwrap();
    let longueur = voie.length();
    world
        .set_world_rail_track(Voie(1), DVec3::ZERO, voie, vec![0; 3])
        .unwrap();
    let corps = world
        .add_assembly(
            BodyKind::Dynamic,
            Vec3::new(4.0, 1.01, 2.0),
            Quat::from_rotation_y(std::f32::consts::PI) * Quat::from_rotation_x(-0.205_f32.asin()),
            &[BodyCollider {
                shape: Shape::Cuboid {
                    half_extents: [1.0, 0.25, 1.0],
                },
                density: 250.0,
                material: ContactMaterial::default(),
                translation: Vec3::new(0.0, 0.25, 0.0),
                rotation: Quat::IDENTITY,
            }],
        )
        .unwrap();
    world.set_body_identity(corps, ASSEMBLY, 0);
    let mut porte = bogie(
        corps,
        RailRetention::Gravity {
            derail_ratio: 1.0,
            flange: 0.0625,
        },
        TrackEndMode::Buffer,
    );
    porte.height = 0.1;
    world.attach_rail_bogies(ASSEMBLY, &[porte]);
    let b = world.rail_bogies(ASSEMBLY)[0];
    let mut pointe = 0.0_f32;
    let mut abscisse = 0.0;
    for pas in 0..160 {
        world.advance(TICK);
        let etat = world.bogie_state(b).unwrap();
        assert!(!etat.derailed && !etat.seeking, "tick {pas} : {etat:?}");
        pointe = pointe.max(etat.speed.abs());
        abscisse = etat.abscissa;
        if abscisse > longueur - 1.5 {
            break;
        }
    }
    assert!(pointe > 3.0, "il a descendu la rampe : pointe {pointe} m/s");
    assert!(
        abscisse > longueur - 1.5,
        "au bout : {abscisse} sur {longueur}"
    );
}

// ---- Tranche 8 (copie `rails4`) : la pose redresse le wagon, le heurtoir ne le soulève pas ----

/// Un wagon `gravity` : la caisse de 1 × 0,5 × 2 blocs de `wagon_monde`, son nœud et son centre de masse à `hauteur` du
/// rail, deux essieux à ± `empattement / 2`.
fn wagon_gravity(corps: BodyId, hauteur: f32, empattement: f32) -> BogieSpec {
    let mut porte = bogie(
        corps,
        RailRetention::Gravity {
            derail_ratio: 1.0,
            flange: 0.0625,
        },
        TrackEndMode::Buffer,
    );
    porte.height = hauteur;
    porte.axles = vec![empattement / 2.0, -empattement / 2.0];
    porte
}

/// Une voie du monde droite, de `depart` selon `sens` (−Y vers le bas, le haut perpendiculaire en restant dans le plan
/// vertical de la voie), sur `longueur` blocs.
fn voie_en_pente(depart: Vec3, sens: Vec3, longueur: f32) -> RailTrack {
    let sens = sens.normalize();
    let haut = (Vec3::Y - sens * sens.dot(Vec3::Y)).normalize();
    RailTrack::new(
        vec![RailSegment::new(
            bout(depart, sens, haut),
            bout(depart + sens * longueur, sens, haut),
        )
        .unwrap()],
        false,
    )
    .unwrap()
}

/// Le plus grand écart au rail des essieux d'un wagon, selon sa pose.
fn ecart_au_rail(
    world: &PhysicsWorld,
    corps: BodyId,
    voie: &RailTrack,
    hauteur: f32,
    demi: f32,
) -> f32 {
    let pose = world.pose(corps).unwrap();
    [demi, -demi]
        .iter()
        .map(|a| {
            voie.nearest(pose.translation + pose.rotation * Vec3::new(0.0, -hauteur, -a))
                .1
        })
        .fold(0.0, f32::max)
}

/// T-1160 : `place_on_rail` redresse un wagon `gravity` posé à plat sur une pente de 20 % (l'ouvert de la tranche 7 :
/// il trouvait sa voie à un demi-bloc près, puis déraillait, un essieu soulevé de plus que son boudin). Le wagon
/// prend l'assiette et le lacet de la voie sous son nœud, puis descend la rampe sans dérailler.
#[test]
fn t1160_un_wagon_pose_a_plat_sur_une_pente_est_redresse_par_la_pose() {
    for pente in [0.05_f32, 0.2, 0.5] {
        let mut world = monde();
        let voie = voie_en_pente(Vec3::new(4.0, 6.0, 0.0), Vec3::new(0.0, -pente, 1.0), 30.0);
        world
            .set_world_rail_track(Voie(1), DVec3::ZERO, voie.clone(), vec![0])
            .unwrap();
        // À plat : son avant (−Z) vers +Z, le nœud au-dessus du rail à 4 blocs de son début, ni tangage ni roulis.
        let rail = voie.frame(4.0).position;
        let corps = world
            .add_assembly(
                BodyKind::Dynamic,
                rail + Vec3::Y * HAUTEUR,
                Quat::from_rotation_y(std::f32::consts::PI),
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
        assert_eq!(
            world.attach_rail_bogies(ASSEMBLY, &[wagon_gravity(corps, HAUTEUR, 1.2)]),
            1
        );
        // Posé à la main, comme `Assembly.rail().place()`, avant le premier pas.
        assert!(world.place_on_rail(ASSEMBLY));
        let b = world.rail_bogies(ASSEMBLY)[0];
        let mut abscisse = 0.0_f32;
        for pas in 0..120 {
            world.advance(TICK);
            let etat = world.bogie_state(b).unwrap();
            assert!(
                !etat.derailed,
                "pente {pente}, tick {pas} : {etat:?}, écart {:.4}",
                ecart_au_rail(&world, corps, &voie, HAUTEUR, 0.6)
            );
            if pas == 0 {
                let ecart = ecart_au_rail(&world, corps, &voie, HAUTEUR, 0.6);
                assert!(
                    ecart < 0.01,
                    "pente {pente} : posé à {ecart:.4} bloc du rail"
                );
            }
            abscisse = etat.abscissa;
            // Au bout de la voie, le heurtoir (T-1161) prend le relais : ici on ne juge que la pose.
            if abscisse > voie.length() - 4.0 {
                break;
            }
        }
        assert!(
            abscisse > 8.0,
            "pente {pente} : il a descendu la rampe, abscisse {abscisse}"
        );
    }
}

/// T-1161 : le heurtoir arrête un wagon `gravity` court sans soulever un essieu ni le faire dérailler, à toute vitesse
/// d'arrivée et à toute hauteur de centre de masse (l'ouvert de la tranche 7 : empattement 1,2, centre de masse à
/// 0,35 bloc du rail, déraillé dès 4 m/s ; la décélération du heurtoir reste 20 m/s²). **Cause** : l'effort qui
/// arrête le wagon s'appliquait au rail, à `h` sous son centre de masse ; il bascule le wagon vers l'avant dès que
/// `a·h > g·L/2` (`L` l'empattement), soit 7 contre 5,9 ici, et le tangage soulevait l'essieu arrière de plus que son
/// boudin (mesuré : 0,025 bloc à 2 m/s, 0,066 à 4 m/s). Le heurtoir pousse maintenant à hauteur du centre de masse.
#[test]
fn t1161_le_heurtoir_ne_souleve_pas_l_essieu_d_un_wagon_court() {
    for hauteur in [0.25_f32, 0.35, 0.6] {
        for arrivee in [1.0_f32, 2.0, 4.0, 6.0, 8.0] {
            let mut world = monde();
            let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 16, &[0; 4]);
            world
                .set_world_rail_track(Voie(1), origine, voie.clone(), genres)
                .unwrap();
            // Parti assez près du bout pour y arriver à sa vitesse en moins de deux secondes.
            let depart = (15.4 - arrivee * 1.5).max(1.0);
            let corps = wagon_monde(&mut world, Vec3::new(depart, hauteur, 0.0), arrivee);
            world.attach_rail_bogies(ASSEMBLY, &[wagon_gravity(corps, hauteur, 1.2)]);
            let b = world.rail_bogies(ASSEMBLY)[0];
            let mut plus_loin: f32 = 0.0;
            let mut pire_ecart: f32 = 0.0;
            let mut tangage: f32 = 0.0;
            let mut deraille = None;
            for pas in 0..400 {
                world.advance(DT);
                let pose = world.pose(corps).unwrap();
                plus_loin = plus_loin.max(pose.translation.x);
                pire_ecart = pire_ecart.max(ecart_au_rail(&world, corps, &voie, hauteur, 0.6));
                tangage = tangage.max((pose.rotation * Vec3::Y).x.abs());
                if world.bogie_state(b).unwrap().derailed && deraille.is_none() {
                    deraille = Some(pas);
                }
            }
            eprintln!(
                "T-1161 : centre de masse à {hauteur}, heurtoir à {arrivee} m/s : x au plus {plus_loin:.3}, écart au rail {pire_ecart:.4}, tangage {tangage:.4}, déraillé au pas {deraille:?}"
            );
            assert!(
                deraille.is_none(),
                "hauteur {hauteur}, {arrivee} m/s : déraillé au pas {deraille:?}"
            );
            assert!(
                (plus_loin - (16.0 - 0.6)).abs() < 0.05,
                "hauteur {hauteur}, {arrivee} m/s : au bout {plus_loin}"
            );
            assert!(
                pire_ecart < 0.005,
                "hauteur {hauteur}, {arrivee} m/s : un essieu soulevé de {pire_ecart}"
            );
        }
    }
}

/// T-1162 (ADR-218 D6, tranche 8) : l'inverseur de la traction se dit au rapport (`REVERSE`) et se reprend d'un état
/// sauvegardé (`set_rail_reverse`) : la rame relue repart dans le même sens, accélérateur et frein échangés. Sans bogie
/// moteur, il n'y a rien à poser.
#[test]
fn t1162_l_inverseur_de_la_traction_se_dit_et_se_reprend() {
    use ax_model::dm::vehicle::bogie_report_flags::REVERSE;
    // La rame a marché à reculons : son rapport le dit.
    let (mut avant, _) = wagon_moteur_en(TRACTION, 100.0, 0.0);
    assert!(!avant.rail_reverse(ASSEMBLY));
    assert_eq!(avant.bogie_reports()[0].flags & REVERSE, 0);
    rouler(&mut avant, 0.5, &entree(0.0, 1.0, 0.0), true);
    rouler(&mut avant, 5.0, &entree(0.0, 1.0, 0.0), true);
    assert!(avant.rail_reverse(ASSEMBLY));
    assert_eq!(avant.bogie_reports()[0].flags & REVERSE, REVERSE);

    // Une rame neuve, à qui l'on rend l'inverseur : l'accélérateur, 0,2 s (moins que la tenue qui change le sens), ne la
    // pousse pas, car il est devenu son frein ; la même sans l'inverseur part en avant. Puis le frein, devenu son
    // accélérateur, la fait reculer.
    let (mut relue, _) = wagon_moteur_en(TRACTION, 100.0, 0.0);
    assert!(relue.set_rail_reverse(ASSEMBLY, true));
    assert!(relue.rail_reverse(ASSEMBLY));
    rouler(&mut relue, 0.2, &entree(1.0, 0.0, 0.0), true);
    assert!(
        vitesse_du_bogie(&relue).abs() < 0.05,
        "l'accélérateur d'une rame en marche arrière ne la pousse pas : {}",
        vitesse_du_bogie(&relue)
    );
    assert_eq!(relue.bogie_reports()[0].flags & REVERSE, REVERSE);
    rouler(&mut relue, 3.0, &entree(0.0, 1.0, 0.0), true);
    let arriere = vitesse_du_bogie(&relue);
    eprintln!("rame relue en marche arrière, frein tenu 3 s : {arriere:.3}");
    assert!((arriere + 3.0).abs() < 0.05, "marche arrière : {arriere}");
    let (mut neuve, _) = wagon_moteur_en(TRACTION, 100.0, 0.0);
    rouler(&mut neuve, 0.2, &entree(1.0, 0.0, 0.0), true);
    assert!(
        vitesse_du_bogie(&neuve) > 1.0,
        "marche avant : {}",
        vitesse_du_bogie(&neuve)
    );
    assert_eq!(neuve.bogie_reports()[0].flags & REVERSE, 0);

    // On la remet en marche avant ; un bogie qui n'est pas moteur ne porte pas d'inverseur.
    assert!(relue.set_rail_reverse(ASSEMBLY, false));
    assert!(!relue.rail_reverse(ASSEMBLY));
    let mut simple = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 16, &[0; 4]);
    simple
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    let corps = wagon_monde(&mut simple, Vec3::new(4.0, HAUTEUR, 0.0), 0.0);
    simple.attach_rail_bogies(ASSEMBLY, &[retenu(corps)]);
    assert!(!simple.set_rail_reverse(ASSEMBLY, true));
    assert!(!simple.rail_reverse(ASSEMBLY));
}

/// T-1213 (ADR-207 D1, ADR-218 D6) : une rame en marche arrière qui passe d'une grappe à l'autre de sa dimension garde son
/// inverseur. Avant, la traction restait dans le monde de départ : la rame arrivait en marche avant, et le frein qui la
/// faisait reculer l'arrêtait.
#[test]
fn t1213_l_inverseur_suit_la_rame_dans_un_autre_monde() {
    let (mut depart, _) = wagon_moteur_en(TRACTION, 100.0, 0.0);
    rouler(&mut depart, 5.0, &entree(0.0, 1.0, 0.0), true);
    let avant = vitesse_du_bogie(&depart);
    assert!((avant + 3.0).abs() < 0.05, "elle recule : {avant}");

    let mut arrivee = monde();
    let (origine, voie, genres) = droite_du_monde(DVec3::ZERO, 400, &[0; 100]);
    arrivee
        .set_world_rail_track(Voie(1), origine, voie, genres)
        .unwrap();
    depart
        .transfer_assemblies(&mut arrivee, &[ASSEMBLY])
        .expect("même origine");
    assert!(arrivee.rail_reverse(ASSEMBLY), "l'inverseur l'a suivie");
    assert!(!depart.rail_reverse(ASSEMBLY), "il n'en reste rien");

    // Le frein est toujours son accélérateur : elle continue de reculer, sans ralentir.
    rouler(&mut arrivee, 0.2, &entree(0.0, 1.0, 0.0), true);
    let apres = vitesse_du_bogie(&arrivee);
    eprintln!("rame transférée en marche arrière : {avant:.3} puis {apres:.3} m/s");
    assert!((apres + 3.0).abs() < 0.1, "elle recule encore : {apres}");
}
