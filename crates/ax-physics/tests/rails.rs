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
