//! La collision continue aux jointures du sol (C-31, C-38, ADR-202) : un corps rapide qui frôle le sol franchit la face
//! commune de deux colliders du monde sans y perdre une part de pas, et reste arrêté par tout ce qui est une vraie surface.
//!
//! Le défaut d'origine (recette de M5b, 2026-12-25) : au-delà d'une dizaine de m/s, le balayage de Rapier voyait la face
//! enfouie de la tuile suivante et ramenait la pose du corps juste avant elle, vitesse intacte — un pas de 0,069 bloc au
//! lieu de 0,417 à 25 m/s. Les scènes s'écrivent en `[jointure, haut, travers]` et se jouent sur les six repères.

use ax_math::{Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_physics::{BodyCollider, BodyKind, ContactMaterial, Handle, Shape, SimDriver, SimSettings};

const DIM: u64 = 0;
const CORPS: Handle = Handle {
    index: 1,
    generation: 1,
};
const DT: f32 = 1.0 / 60.0;

/// `jointure` est l'axe qui traverse les faces communes, `haut` la normale du sol.
#[derive(Clone, Copy, Debug)]
struct Repere {
    jointure: usize,
    haut: usize,
}

const DEBOUT: Repere = Repere {
    jointure: 0,
    haut: 1,
};

impl Repere {
    fn monde<T: Copy + Default>(self, scene: [T; 3]) -> [T; 3] {
        let mut v = [T::default(); 3];
        v[self.jointure] = scene[0];
        v[self.haut] = scene[1];
        v[3 - self.jointure - self.haut] = scene[2];
        v
    }

    /// Une boîte de scène `[x0, y0, z0, x1, y1, z1]` en boîte monde.
    fn boite(self, b: [f32; 6]) -> [f32; 6] {
        let (min, max) = (
            self.monde([b[0], b[1], b[2]]),
            self.monde([b[3], b[4], b[5]]),
        );
        [min[0], min[1], min[2], max[0], max[1], max[2]]
    }

    fn tous() -> Vec<Self> {
        (0..3)
            .flat_map(|jointure| (0..3).map(move |haut| Self { jointure, haut }))
            .filter(|r| r.jointure != r.haut)
            .collect()
    }
}

/// Une tuile en repère de scène : sa section, ses boîtes, et le rang de matériau de chacune.
#[derive(Clone)]
struct Tuile {
    section: [i32; 3],
    boites: Vec<[f32; 6]>,
    rangs: Vec<u8>,
}

fn tuile(section: [i32; 3], boites: &[[f32; 6]]) -> Tuile {
    Tuile {
        section,
        boites: boites.to_vec(),
        rangs: vec![0; boites.len()],
    }
}

const DALLE: [f32; 6] = [0.0, 0.0, 0.0, 16.0, 1.0, 16.0];

/// Un sol plat de `n` sections, une dalle chacune.
fn sol(n: i32) -> Vec<Tuile> {
    (0..n).map(|s| tuile([s, 0, 0], &[DALLE])).collect()
}

/// Le même sol, chaque section en seize bandes d'un bloc, de deux rangs de matériau alternés : deux colliders composés.
fn sol_en_bandes(n: i32) -> Vec<Tuile> {
    let boites: Vec<[f32; 6]> = (0..16u8)
        .map(|i| [f32::from(i), 0.0, 0.0, f32::from(i) + 1.0, 1.0, 16.0])
        .collect();
    (0..n)
        .map(|s| Tuile {
            section: [s, 0, 0],
            boites: boites.clone(),
            rangs: (0..16).map(|i| i % 2).collect(),
        })
        .collect()
}

struct Depart {
    centre: [f64; 3],
    vitesse: [f32; 3],
    forme: Shape,
}

fn monde(repere: Repere, tuiles: &[Tuile], depart: &Depart) -> SimDriver {
    let mut driver = SimDriver::with_settings(SimSettings::default());
    let gravite = Vec3::from(repere.monde([0.0f32, -9.81, 0.0]));
    driver.apply_dimension_env(DIM, gravite, Vec3::ZERO, None);
    // Sans frottement : le long du sol, seul l'air ralentit le corps, de bien moins d'un pour cent par pas.
    let glace = ContactMaterial {
        friction: 0.0,
        ..ContactMaterial::default()
    };
    for t in tuiles {
        let boites: Vec<_> = t.boites.iter().map(|b| repere.boite(*b)).collect();
        assert!(driver.set_world_tile_palette(
            DIM,
            repere.monde(t.section),
            &boites,
            &[glace, glace],
            &t.rangs
        ));
    }
    driver.create_assembly(
        DIM,
        CORPS,
        WorldTransform {
            position: repere.monde(depart.centre),
            rotation: [0.0, 0.0, 0.0, 1.0],
        },
        BodyKind::Dynamic,
        &[BodyCollider {
            shape: depart.forme.clone(),
            density: 500.0,
            material: glace,
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }],
    );
    driver
}

fn lancer(driver: &mut SimDriver, repere: Repere, vitesse: [f32; 3]) {
    assert!(driver.set_assembly_velocity(CORPS, Some(Vec3::from(repere.monde(vitesse))), None));
}

/// Position et vitesse du corps, en repère de scène.
fn etat(driver: &SimDriver, repere: Repere) -> ([f64; 3], [f32; 3]) {
    let corps = driver
        .collect_states()
        .into_iter()
        .find(|b| b.handle == CORPS)
        .expect("le corps est simulé");
    let travers = 3 - repere.jointure - repere.haut;
    let scene = [repere.jointure, repere.haut, travers];
    (
        scene.map(|k| corps.position[k]),
        scene.map(|k| corps.lin_vel[k]),
    )
}

/// Une coque : une quille plate de 0,8 bloc, les deux bouts du dessous relevés de `pente` radians, longue de 4 blocs et
/// tournée de `lacet` autour de la verticale. Posée, elle frôle le sol loin devant son appui.
fn coque(repere: Repere, pente: f32, lacet: f32) -> Shape {
    let releve = 1.6 * pente.tan();
    let mut points = Vec::new();
    for z in [-0.6f32, 0.6] {
        for (x, y) in [
            (-2.0, -0.5 + releve),
            (-0.4, -0.5),
            (0.4, -0.5),
            (2.0, -0.5 + releve),
            (-2.0, 0.5),
            (2.0, 0.5),
        ] {
            let (s, c) = lacet.sin_cos();
            points.push(repere.monde([c * x - s * z, y, s * x + c * z]));
        }
    }
    Shape::ConvexHull { points }
}

fn caisse() -> Shape {
    Shape::Cuboid {
        half_extents: [0.5; 3],
    }
}

fn longue_caisse(repere: Repere) -> Shape {
    Shape::Cuboid {
        half_extents: repere.monde([2.0, 0.5, 0.6]),
    }
}

/// Ce qu'une traversée relève : le plus petit rapport entre l'avance d'un pas et celle que dit la vitesse, où, le nombre de
/// pas jugés, et le plus grand changement de vitesse d'un pas.
struct Releve {
    pire: f64,
    ou: f64,
    juges: usize,
    secousse: f32,
    /// Position et vitesse finales, au bit près.
    fin: ([u64; 3], [u32; 3]),
}

/// La hauteur du point le plus bas d'une coque, d'un cylindre ou d'un cône, en repère de scène ; `None` pour les autres
/// formes, qui restent posées d'un bout à l'autre.
fn point_bas(driver: &SimDriver, repere: Repere, forme: &Shape) -> Option<f64> {
    let points = match forme {
        Shape::ConvexHull { points } => points.clone(),
        Shape::Cylinder {
            half_height,
            radius,
        }
        | Shape::Cone {
            half_height,
            radius,
        } => (0..64u8)
            .map(|i| {
                let (s, c) = (f32::from(i) * core::f32::consts::TAU / 64.0).sin_cos();
                [radius * c, -half_height, radius * s]
            })
            .collect(),
        _ => return None,
    };
    let corps = driver.collect_states().into_iter().next()?;
    let rotation = Quat::from_array(corps.rotation);
    points
        .iter()
        .map(|p| corps.position[repere.haut] + f64::from((rotation * Vec3::from(*p))[repere.haut]))
        .min_by(f64::total_cmp)
}

/// Un corps se pose sur un sol de huit sections, puis le traverse à `vitesse`.
fn traversee(repere: Repere, tuiles: &[Tuile], forme: Shape, vitesse: f32) -> Releve {
    let depart = Depart {
        centre: [4.0, 1.5, 8.0],
        vitesse: [vitesse, 0.0, 0.0],
        forme,
    };
    let mut driver = monde(repere, tuiles, &depart);
    for _ in 0..30 {
        driver.advance_all(DT);
    }
    lancer(&mut driver, repere, depart.vitesse);
    let (mut avant, mut v_avant) = etat(&driver, repere);
    let mut releve = Releve {
        pire: f64::INFINITY,
        ou: 0.0,
        juges: 0,
        secousse: 0.0,
        fin: ([0; 3], [0; 3]),
    };
    // Une coque rebondit parfois de quelques millimètres : le balayage l'arrête alors au sol qu'elle retrouve, à raison,
    // sur n'importe quel sol. Seuls comptent les pas qu'elle commence posée : à moins de 6,25 mm, la portée du balayage
    // des formes à points ; au contact, pour un cylindre et un cône, dont le balayage n'a pas de portée.
    let portee = match depart.forme {
        Shape::ConvexHull { .. } => 0.006,
        _ => 0.0,
    };
    let pose = |driver: &SimDriver| {
        point_bas(driver, repere, &depart.forme).is_none_or(|bas| bas <= 1.0 + portee)
    };
    let mut posee = pose(&driver);
    for _ in 0..(110.0 / (vitesse * DT)) as usize {
        driver.advance_all(DT);
        let (ici, v) = etat(&driver, repere);
        let rapport = (ici[0] - avant[0]) / (f64::from(v[0]) * f64::from(DT));
        let change = (Vec3::from(v) - Vec3::from(v_avant)).length();
        releve.secousse = releve.secousse.max(change);
        // Une coque sans frottement finit parfois par culbuter, sur le témoin aussi : un pas où le solveur change sa
        // vitesse d'un mètre par seconde est un choc, et à plus de 4 m/s vers le sol elle tombe. Le sol l'arrête à raison.
        let glisse = posee && change < 1.0 && v[1] > -4.0;
        releve.juges += usize::from(glisse);
        if glisse && rapport < releve.pire {
            (releve.pire, releve.ou) = (rapport, ici[0]);
        }
        (avant, v_avant, posee) = (ici, v, pose(&driver));
    }
    releve.fin = (avant.map(f64::to_bits), v_avant.map(f32::to_bits));
    releve
}

/// Le même sol d'une seule boîte : le témoin, sans jointure.
fn sol_d_un_bloc() -> Vec<Tuile> {
    vec![tuile([0, 0, 0], &[[0.0, 0.0, 0.0, 128.0, 1.0, 16.0]])]
}

fn inverse(tuiles: Vec<Tuile>) -> Vec<Tuile> {
    tuiles.into_iter().rev().collect()
}

/// Les traversées d'un essai, relevées toutes avant de juger : aucun pas bridé que le témoin n'ait pas.
#[derive(Default)]
struct Bilan {
    /// La secousse admise au-delà de celle du témoin, en m/s.
    secousse: f32,
    cas: usize,
    fautes: Vec<String>,
}

impl Bilan {
    fn joue(
        &mut self,
        repere: Repere,
        sols: &[(&str, Vec<Tuile>)],
        nom: &str,
        forme: &Shape,
        v: f32,
    ) {
        let temoin = traversee(repere, &sol_d_un_bloc(), forme.clone(), v);
        for (sol, tuiles) in sols {
            self.cas += 1;
            let r = traversee(repere, tuiles, forme.clone(), v);
            let assez = r.juges * 2 > temoin.juges;
            if !assez
                || r.pire < temoin.pire.min(1.0) - 0.02
                || r.secousse > temoin.secousse + self.secousse
            {
                self.fautes.push(format!(
                    "{nom}, {sol}, {v} m/s, {repere:?} : {:.0} % d'un pas vers {:.2}, secousse {:.2} m/s (témoin : {:.0} %, \
                     {:.2} m/s)",
                    r.pire * 100.0,
                    r.ou,
                    r.secousse,
                    temoin.pire * 100.0,
                    temoin.secousse
                ));
            }
        }
    }

    fn verifie(&mut self, tenu: bool, sinon: impl FnOnce() -> String) {
        self.cas += 1;
        if !tenu {
            self.fautes.push(sinon());
        }
    }

    fn juge(self) {
        assert!(
            self.fautes.is_empty(),
            "{} cas sur {} :\n{}",
            self.fautes.len(),
            self.cas,
            self.fautes.join("\n")
        );
    }
}

fn dalles() -> Vec<(&'static str, Vec<Tuile>)> {
    vec![
        ("dalles", sol(8)),
        ("dalles posées à rebours", inverse(sol(8))),
    ]
}

fn bandes() -> Vec<(&'static str, Vec<Tuile>)> {
    vec![("bandes", sol_en_bandes(8))]
}

#[test]
fn t1208_une_caisse_rapide_ne_perd_aucun_pas_aux_jointures_des_tuiles() {
    let mut bilan = Bilan {
        secousse: 0.5,
        ..Bilan::default()
    };
    for repere in Repere::tous() {
        for v in [10.0, 25.0, 43.0, 90.0] {
            bilan.joue(repere, &dalles(), "caisse", &caisse(), v);
        }
    }
    bilan.juge();
}

/// L'ordre de pose des tuiles ne change pas un bit du trajet : le jugement d'un impact ne dépend que des boîtes posées.
#[test]
fn t1208_l_ordre_de_pose_ne_change_pas_un_bit_du_trajet() {
    for repere in Repere::tous() {
        for v in [25.0, 43.0, 90.0] {
            for forme in [
                caisse(),
                coque(repere, 0.005, 0.0),
                coque(repere, 0.05, 0.4),
            ] {
                let pose = traversee(repere, &sol(8), forme.clone(), v);
                let rebours = traversee(repere, &inverse(sol(8)), forme, v);
                assert_eq!(pose.fin, rebours.fin, "{v} m/s, {repere:?}");
            }
        }
    }
}

/// Le dessous relevé de moins d'un degré touche l'arête suivante d'une normale presque verticale ; de quelques degrés, d'une
/// normale penchée ; tournée, par un coin.
#[test]
fn t1208_une_coque_au_dessous_releve_ne_perd_aucun_pas_aux_jointures() {
    let mut bilan = Bilan {
        secousse: f32::INFINITY,
        ..Bilan::default()
    };
    for repere in Repere::tous() {
        for pente in [0.1f32, 0.3, 0.5, 1.0, 3.0, 8.0] {
            for lacet in [0.0f32, 27.0] {
                for v in [25.0, 43.0] {
                    let nom = format!("coque relevée de {pente}°, tournée de {lacet}°");
                    let forme = coque(repere, pente.to_radians(), lacet.to_radians());
                    bilan.joue(repere, &dalles(), &nom, &forme, v);
                }
            }
        }
    }
    bilan.juge();
}

/// Une section découpée en deux matériaux est faite de colliders composés : leurs jointures intérieures sont autant de
/// faces enfouies.
#[test]
fn t1208_les_jointures_interieures_d_une_tuile_ne_brident_aucun_pas() {
    let mut bilan = Bilan {
        secousse: f32::INFINITY,
        ..Bilan::default()
    };
    for repere in Repere::tous() {
        for v in [25.0, 43.0] {
            bilan.joue(repere, &bandes(), "caisse", &caisse(), v);
            bilan.joue(repere, &bandes(), "coque", &coque(repere, 0.005, 0.0), v);
            bilan.joue(
                repere,
                &bandes(),
                "coque tournée",
                &coque(repere, 0.05, 0.4),
                v,
            );
        }
    }
    bilan.juge();
}

/// Les autres formes du moteur : à rayon (bille, capsule), et celles que Rapier balaie par une autre voie (cylindre, cône).
#[test]
fn t1208_les_autres_formes_ne_perdent_aucun_pas_aux_jointures() {
    let (half_height, radius) = (0.5, 0.8);
    let formes = [
        ("bille", Shape::Ball { radius: 0.5 }),
        (
            "capsule",
            Shape::Capsule {
                half_height: 0.2,
                radius: 0.3,
            },
        ),
        (
            "cylindre",
            Shape::Cylinder {
                half_height,
                radius,
            },
        ),
        (
            "cône",
            Shape::Cone {
                half_height,
                radius,
            },
        ),
    ];
    let mut bilan = Bilan {
        secousse: f32::INFINITY,
        ..Bilan::default()
    };
    for (nom, forme) in &formes {
        for v in [25.0, 43.0] {
            bilan.joue(DEBOUT, &dalles(), nom, forme, v);
            bilan.joue(DEBOUT, &bandes(), nom, forme, v);
        }
    }
    bilan.juge();
}

/// Le plus loin que soit allé, et où finit, un corps posé puis lancé vers `x` croissant.
fn course(repere: Repere, tuiles: &[Tuile], depart: &Depart) -> (f64, f64) {
    let mut driver = monde(repere, tuiles, depart);
    for _ in 0..30 {
        driver.advance_all(DT);
    }
    lancer(&mut driver, repere, depart.vitesse);
    let (mut loin, mut fin) = (f64::NEG_INFINITY, 0.0);
    for _ in 0..60 {
        driver.advance_all(DT);
        fin = etat(&driver, repere).0[0];
        loin = loin.max(fin);
    }
    (loin, fin)
}

/// Un mur posé juste derrière une jointure, dont le bas est enfoui par le sol et le haut libre : la même face est les deux à
/// la fois, et le corps posé sur le sol la touche d'abord par sa partie enfouie.
#[test]
fn t1208_un_mur_derriere_une_jointure_reste_infranchissable() {
    let mut fautes = Bilan::default();
    for repere in Repere::tous() {
        for (nom, mur) in [
            ("mur d'une boîte", vec![[0.0, 0.0, 0.0, 1.0, 3.0, 16.0]]),
            (
                "plaque d'un seizième de bloc",
                vec![[0.0, 0.0, 0.0, 0.0625, 3.0, 16.0]],
            ),
            (
                "plaque posée sur le sol",
                vec![DALLE, [0.0, 1.0, 0.0, 0.0625, 3.0, 16.0]],
            ),
            (
                "mur au bout d'une boîte plus large que lui",
                vec![
                    [0.0, 0.0, 0.0, 16.0, 1.0, 7.8],
                    [0.0, 0.0, 7.8, 0.25, 3.0, 16.0],
                ],
            ),
        ] {
            let mut tuiles = sol(1);
            tuiles.push(tuile([1, 0, 0], &mur));
            tuiles.push(tuile([2, 0, 0], &[DALLE]));
            for (forme_nom, forme, demi) in [
                ("caisse", caisse(), 0.5),
                ("longue caisse", longue_caisse(repere), 2.0),
            ] {
                for vitesse in [25.0, 43.0, 200.0] {
                    for ordre in [tuiles.clone(), inverse(tuiles.clone())] {
                        // Deux départs : le pas franchit la jointure à deux phases différentes.
                        for x in [6.0, 7.3] {
                            let depart = Depart {
                                centre: [x, 1.5, 8.0],
                                vitesse: [vitesse, 0.0, 0.0],
                                forme: forme.clone(),
                            };
                            // À 200 m/s, Rapier laisse l'avant d'un corps entrer dans une plaque ; son
                            // centre, lui, n'atteint jamais le mur.
                            let (loin, fin) = course(repere, &ordre, &depart);
                            let tenu = loin < 15.95 && (vitesse > 100.0 || fin + demi < 16.05);
                            fautes.verifie(tenu, || format!("{nom}, {forme_nom} à {vitesse} m/s ({repere:?}) : centre jusqu'à {loin:.3}, avant à {:.3} \
                                 à la fin", fin + demi));
                        }
                    }
                }
            }
        }
    }
    fautes.juge();
}

/// Une chute très rapide sur une jointure, un coin de quatre tuiles, ou à leur bord : les deux côtés d'une jointure ne se
/// renvoient pas l'impact, et le sol tient : un seizième de bloc sous une bille ou une caisse à 200 m/s, un bloc sous une
/// coque à 25 m/s — plus vite, ses coins vifs percent parfois le sol, avec ou sans jointure.
#[test]
fn t1208_un_sol_mince_arrete_une_chute_sur_ses_jointures() {
    let mut fautes = Bilan::default();
    for repere in Repere::tous() {
        for (nom, forme, bas_du_sol, chute) in [
            ("bille", Shape::Ball { radius: 0.3 }, 0.9375, 200.0f32),
            ("caisse", caisse(), 0.9375, 200.0),
            ("coque", coque(repere, 0.005, 0.0), 0.0, 25.0),
            ("coque tournée", coque(repere, 0.05, 0.4), 0.0, 25.0),
        ] {
            let tuiles: Vec<Tuile> = [[0, 0], [1, 0], [0, 1], [1, 1]]
                .iter()
                .map(|&[s, t]| tuile([s, 0, t], &[[0.0, bas_du_sol, 0.0, 16.0, 1.0, 16.0]]))
                .collect();
            for x in [16.0, 15.9995, 16.0005, 15.5, 16.5, 14.0, 18.0] {
                for z in [16.0, 15.4, 8.0] {
                    for biais in [0.0, 1.0, -1.0, 8.0] {
                        for ordre in [tuiles.clone(), inverse(tuiles.clone())] {
                            let depart = Depart {
                                centre: [x, 6.0, z],
                                vitesse: [biais, -chute, biais * 0.5],
                                forme: forme.clone(),
                            };
                            let mut driver = monde(repere, &ordre, &depart);
                            lancer(&mut driver, repere, depart.vitesse);
                            // Son centre ne descend jamais jusqu'au sol.
                            let (mut bas, mut fin) = (f64::INFINITY, 0.0);
                            for _ in 0..12 {
                                driver.advance_all(DT);
                                fin = etat(&driver, repere).0[1];
                                bas = bas.min(fin);
                            }
                            fautes.verifie(bas > 1.0, || format!("{nom} en ({x} ; {z}) biais {biais} ({repere:?}) : descendue à {bas:.3}, finit à {fin:.3}"));
                        }
                    }
                }
            }
        }
    }
    fautes.juge();
}

/// Un corps qui tombe vite contre un mur, au pied duquel le sol commence à la jointure : le mur enfouit le bout de la dalle,
/// mais l'arête de celle-ci est un creux, pas un sol plat ; elle arrête la chute.
#[test]
fn t1208_le_creux_entre_un_mur_et_un_sol_mince_arrete_une_chute() {
    let mut fautes = Bilan::default();
    for repere in Repere::tous() {
        let tuiles = vec![
            tuile([0, 0, 0], &[[0.0, 0.0, 0.0, 16.0, 16.0, 16.0]]),
            tuile([1, 0, 0], &[[0.0, 0.9375, 0.0, 16.0, 1.0, 16.0]]),
        ];
        for (nom, forme, demi) in [
            ("caisse", caisse(), 0.5),
            ("coque", coque(repere, 0.005, 0.0), 2.0),
            ("coque inclinée", coque(repere, 0.03, 0.0), 2.0),
        ] {
            for jeu in [0.0, 1.0e-4, 0.004, 0.02] {
                for ordre in [tuiles.clone(), inverse(tuiles.clone())] {
                    let depart = Depart {
                        centre: [16.0 + demi + jeu, 6.0, 8.0],
                        vitesse: [0.0, -200.0, 0.0],
                        forme: forme.clone(),
                    };
                    let mut driver = monde(repere, &ordre, &depart);
                    lancer(&mut driver, repere, depart.vitesse);
                    for _ in 0..12 {
                        driver.advance_all(DT);
                        let (p, _) = etat(&driver, repere);
                        fautes.verifie(p[1] > 1.0, || {
                            format!("{nom} à {jeu} du mur ({repere:?}) : à {:.3} de haut", p[1])
                        });
                    }
                }
            }
        }
    }
    fautes.juge();
}

/// Un crochet qui retire tous les contacts du solveur et refuse les impacts du balayage avec la pièce mince `refusee` : il
/// ne reste que la collision continue pour arrêter un corps.
struct SeulLeBalayage {
    refusee: f32,
}

impl rapier3d::pipeline::PhysicsHooks for SeulLeBalayage {
    fn modify_solver_contacts(
        &self,
        context: &mut rapier3d::pipeline::ContactModificationContext<'_>,
    ) {
        context.solver_contacts.clear();
    }

    fn axion_keep_sweep_hit(&self, hit: &rapier3d::pipeline::AxionSweepHit<'_>) -> bool {
        hit.target_shape
            .as_cuboid()
            .is_none_or(|c| c.half_extents.x != self.refusee)
    }
}

/// Dans le Rapier embarqué (P8) : le refus d'une pièce ne dit rien des autres. Une plaque que le corps touche déjà l'arrête
/// au même endroit, au bit près, que la même plaque sans la pièce refusée, quel que soit le rang des deux pièces.
#[test]
fn t1208_une_piece_refusee_ne_libere_pas_celle_que_le_corps_touche_deja() {
    use rapier3d::prelude::{
        ActiveHooks, ColliderBuilder, PhysicsWorld, Pose, RigidBodyBuilder, SharedShape, Vector,
    };
    let refusee = 0.07;
    let plaque = (
        Pose::translation(1.05, 0.0, 0.0),
        SharedShape::cuboid(0.05, 5.0, 5.0),
    );
    let piece = (
        Pose::translation(1.13, 0.0, 0.0),
        SharedShape::cuboid(refusee, 5.0, 5.0),
    );
    let arrivee = |pieces: Vec<(Pose, SharedShape)>| {
        let mut monde = PhysicsWorld::new();
        monde.gravity = Vector::ZERO;
        let sol = monde.bodies.insert(RigidBodyBuilder::fixed());
        monde.colliders.insert_with_parent(
            ColliderBuilder::compound(pieces).active_hooks(ActiveHooks::MODIFY_SOLVER_CONTACTS),
            sol,
            &mut monde.bodies,
        );
        // Sa face avant à 3 mm de la plaque : pour le balayage, il la touche déjà.
        let corps = monde.bodies.insert(
            RigidBodyBuilder::dynamic()
                .translation(Vector::new(0.497, 0.0, 0.0))
                .linvel(Vector::new(120.0, 0.0, 0.0)),
        );
        monde.colliders.insert_with_parent(
            ColliderBuilder::cuboid(0.5, 0.5, 0.5),
            corps,
            &mut monde.bodies,
        );
        monde.step_with_events(&SeulLeBalayage { refusee }, &());
        monde.bodies[corps].translation().x
    };
    let seule = arrivee(vec![plaque.clone()]);
    assert!((0.5..1.0).contains(&seule), "la plaque seule : {seule}");
    for pieces in [
        vec![plaque.clone(), piece.clone()],
        vec![piece.clone(), plaque.clone()],
    ] {
        assert_eq!(arrivee(pieces).to_bits(), seule.to_bits());
    }
    // Et la pièce refusée, seule, n'arrête rien.
    assert!(arrivee(vec![piece]) > 2.0);
}
