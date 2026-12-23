//! La flottaison continue (ADR-213 D1, D2 par défaut, D3) : tirant d'eau égal à la densité relative, densité propre à
//! chaque fluide, traînée relative à l'eau et amortissement jusqu'au sommeil, réveil quand l'eau change.

use ax_math::{DVec3, FloatingOrigin, Quat, Vec3};
use ax_physics::{
    BodyCollider, BodyId, BodyKind, ContactMaterial, FluidEnvironment, FluidVolume, Handle,
    PhysicsConfig, PhysicsWorld, Shape,
};

const TICK: f32 = 1.0 / 60.0;

fn monde() -> PhysicsWorld {
    PhysicsWorld::new(PhysicsConfig::new(TICK, 4).expect("configuration valide"))
}

fn boite(
    world: &mut PhysicsWorld,
    centre: Vec3,
    rotation: Quat,
    demi: [f32; 3],
    densite: f32,
) -> BodyId {
    world
        .add_assembly(
            BodyKind::Dynamic,
            centre,
            rotation,
            &[BodyCollider {
                shape: Shape::Cuboid { half_extents: demi },
                density: densite,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
        )
        .expect("une boîte est valide")
}

/// Un bassin de fluide en volumes localisés : `[-8, 8]` en x et z, du fond `-8` à la surface `0`.
fn bassin(densite: f32) -> Vec<FluidVolume> {
    vec![FluidVolume {
        min: Vec3::new(-8.0, -8.0, -8.0),
        max: Vec3::new(8.0, 0.0, 8.0),
        density: densite,
    }]
}

fn avancer(world: &mut PhysicsWorld, secondes: f32) {
    for _ in 0..(secondes / TICK).round() as u32 {
        world.advance(TICK);
    }
}

/// Le tirant d'eau d'une boîte de 2 × 1 × 2 posée à plat, laissée flotter : la profondeur de sa face basse sous la
/// surface (y = 0).
fn tirant_d_eau(densite_corps: f32, densite_fluide: f32, volumes: bool) -> f32 {
    let mut world = monde();
    if volumes {
        world.set_fluid_volumes([0, 0, 0], bassin(densite_fluide));
    } else {
        world.set_fluid(Some(FluidEnvironment {
            surface_y: 0.0,
            density: densite_fluide,
        }));
    }
    let corps = boite(
        &mut world,
        Vec3::new(0.0, 0.3, 0.0),
        Quat::IDENTITY,
        [1.0, 0.5, 1.0],
        densite_corps,
    );
    avancer(&mut world, 30.0);
    let y = world.pose(corps).expect("le corps existe").translation.y;
    -(y - 0.5)
}

#[test]
fn t378_le_tirant_d_eau_d_une_boite_vaut_sa_densite_relative() {
    // Avec les huit coins d'avant, deux caisses de densités 0,3 et 0,45 se tenaient au même niveau.
    for (densite, volumes) in [(300.0, false), (450.0, false), (700.0, true), (300.0, true)] {
        let tirant = tirant_d_eau(densite, 1000.0, volumes);
        let attendu = densite / 1000.0;
        assert!(
            (tirant - attendu).abs() < 0.02,
            "densité {densite} ({}) : tirant {tirant}, attendu {attendu}",
            if volumes { "volumes" } else { "surface plate" }
        );
    }
}

/// Ce que fait une boîte lâchée à plat, sa face basse sur la surface (y = 0) d'un bassin en volumes, au pas et aux
/// itérations du solveur donnés : sur ses cinq dernières secondes de `duree`, son tirant d'eau moyen, l'écart entre ses
/// tirants extrêmes, et sa plus forte vitesse verticale.
fn repos(demi: [f32; 3], densite: f32, pas: f32, iterations: u32, duree: f32) -> (f32, f32, f32) {
    let mut config = PhysicsConfig::new(pas, 4).expect("pas autorisé");
    config.velocity_iterations = iterations;
    let mut world = PhysicsWorld::new(config);
    world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
    let corps = boite(
        &mut world,
        Vec3::new(0.0, demi[1], 0.0),
        Quat::IDENTITY,
        demi,
        densite,
    );
    let ticks = (duree / pas).round() as u32;
    let mesure = ticks - (5.0 / pas).round() as u32;
    let (mut somme, mut bas, mut haut, mut vitesse) =
        (0.0f64, f32::INFINITY, f32::NEG_INFINITY, 0.0f32);
    for tick in 0..ticks {
        world.advance(pas);
        if tick >= mesure {
            let tirant = demi[1] - world.pose(corps).unwrap().translation.y;
            somme += f64::from(tirant);
            bas = bas.min(tirant);
            haut = haut.max(tirant);
            vitesse = vitesse.max(world.velocity(corps).unwrap().y.abs());
        }
    }
    (
        (somme / f64::from(ticks - mesure)) as f32,
        haut - bas,
        vitesse,
    )
}

#[test]
fn t378_une_caisse_lachee_se_pose_a_toute_densite_taille_et_pas() {
    // La caisse plate de 2 × 0,5 × 2 m à 300 kg/m³ pilonnait sans fin (±3,8 cm, 0,30 m/s à 4 itérations) : la poussée,
    // jugée au début du pas, était tenue pendant les sous-pas internes de `rapier`, et le retard faisait entrer de
    // l'énergie, d'autant plus qu'il y a de sous-pas. Balayé : des densités très faibles, des caisses épaisses, plates et
    // minces, les trois pas admis (R-990) et les itérations du solveur de 1 à 16 (A.3 : 2..16 ; le monde accepte 1).
    //
    // Le domaine : les cas où le pas résout le pilonnement, `ω·dt ≤ 1` avec `ω = √(g/tirant)`, soit un tirant d'au moins
    // `g·dt²` (10,9 mm à 1/30 s, 2,7 mm à 1/60 s, 0,7 mm à 1/120 s). En deçà, une plaque très légère saute hors de l'eau
    // d'un pas à l'autre, à une seule itération aussi : une autre limite, consignée dans ADR-213 (précision de la
    // tranche 1 bis), que la poussée tenue sur un pas ne peut pas lever seule.
    //
    // Au repos : vitesse verticale sous le seuil du sommeil (fiche 5.23) sur les cinq dernières secondes, et tirant moyen
    // à la densité relative près de ce que le sommeil peut figer. `rapier` endort un corps dont la dérive par pas reste
    // sous `2·0,05 m/s·dt` une demi-seconde : un pilonnement d'amplitude `2·0,05/ω` peut s'y figer à toute phase.
    let tailles: [[f32; 3]; 4] = [
        [1.0, 0.25, 1.0],
        [1.5, 0.05, 1.5],
        [0.25, 0.1, 0.25],
        [2.0, 0.5, 1.0],
    ];
    let mut echecs = Vec::new();
    let mut cas = 0;
    for demi in tailles {
        for densite in [20.0f32, 50.0, 100.0, 200.0, 300.0, 450.0, 700.0] {
            for pas in [1.0f32 / 30.0, 1.0 / 60.0, 1.0 / 120.0] {
                let attendu = 2.0 * demi[1] * densite / 1000.0;
                let omega = (9.81 / attendu).sqrt();
                if omega * pas > 1.0 {
                    continue;
                }
                for iterations in [1u32, 2, 4, 8, 16] {
                    cas += 1;
                    let (tirant, ecart, vitesse) = repos(demi, densite, pas, iterations, 60.0);
                    let fige = 2.0 * 0.05 / omega + 0.001;
                    let ok = vitesse < 0.05 && (tirant - attendu).abs() < fige;
                    if !ok {
                        echecs.push(format!(
                            "demi {demi:?}, {densite} kg/m³, pas 1/{:.0}, {iterations} it. : tirant {tirant:.4} \
                             ({attendu:.4} attendu), écart {ecart:.4}, vitesse {vitesse:.3}",
                            1.0 / pas
                        ));
                    }
                }
            }
        }
    }
    // 4 tailles × 7 densités × 3 pas, moins les 7 hors du domaine, × 5 itérations.
    assert_eq!(cas, 385, "le balayage a perdu des cas");
    assert!(
        echecs.is_empty(),
        "{} cas sans repos :\n{}",
        echecs.len(),
        echecs.join("\n")
    );
}

#[test]
fn t378_une_plaque_legere_se_pose_quand_le_pas_ne_resout_pas_son_tirant() {
    // Le domaine laissé ouvert par le balayage ci-dessus : une plaque dont la raideur de flottaison, `ρ·g·A`, est trop
    // forte pour sa masse et le pas (`ω·dt > 1`, un tirant sous `g·dt²`). Elle sautait hors de l'eau d'un pas à l'autre
    // (0,37 m/s entretenus, 3 × 0,1 × 3 m à 50 kg/m³ à 1/30 s) et divergeait plus léger : un tirant qu'aucun pas ne résout
    // se pose, à un tirant que le pas résout — la surface est tenue à l'épaisseur que le pas peut voir, `g·dt²/κ`.
    //
    // Au repos : aucune vitesse au-dessus du seuil du sommeil sur les cinq dernières secondes, tirant moyen entre la
    // densité relative (ce que le corps vaut) et cette épaisseur de plus, à ce que le sommeil fige près.
    let tailles: [[f32; 3]; 3] = [[1.5, 0.05, 1.5], [0.25, 0.1, 0.25], [1.0, 0.02, 2.0]];
    let mut echecs = Vec::new();
    let mut cas = 0;
    for demi in tailles {
        for densite in [20.0f32, 50.0, 100.0, 200.0] {
            for pas in [1.0f32 / 30.0, 1.0 / 60.0, 1.0 / 120.0] {
                let attendu = 2.0 * demi[1] * densite / 1000.0;
                let omega = (9.81 / attendu).sqrt();
                if omega * pas <= 1.0 {
                    continue;
                }
                for iterations in [1u32, 4, 16] {
                    cas += 1;
                    let (tirant, ecart, vitesse) = repos(demi, densite, pas, iterations, 40.0);
                    let fige = 2.0 * 0.05 / omega + 0.001;
                    let resolu = 9.81 * pas * pas;
                    let ok = tirant.is_finite()
                        && vitesse < 0.05
                        && tirant > attendu - fige
                        && tirant < attendu + resolu + fige;
                    if !ok {
                        echecs.push(format!(
                            "demi {demi:?}, {densite} kg/m³, pas 1/{:.0}, {iterations} it. : tirant {tirant:.4} \
                             ({attendu:.4} attendu, au plus {:.4}), écart {ecart:.4}, vitesse {vitesse:.3}",
                            1.0 / pas,
                            attendu + resolu
                        ));
                    }
                }
            }
        }
    }
    assert!(cas >= 30, "le balayage a perdu des cas : {cas}");
    assert!(
        echecs.is_empty(),
        "{} cas sur {cas} sans repos :\n{}",
        echecs.len(),
        echecs.join("\n")
    );
}

#[test]
fn t385_une_plaque_legere_inclinee_se_redresse_a_1_30() {
    // La même plaque, inclinée de 15° : son roulis, dont la raideur est celle de sa flottaison, ne s'entretient pas.
    for densite in [50.0f32, 100.0] {
        let mut config = PhysicsConfig::new(1.0 / 30.0, 4).expect("pas autorisé");
        config.velocity_iterations = 4;
        let mut world = PhysicsWorld::new(config);
        world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
        let corps = boite(
            &mut world,
            Vec3::new(0.0, 0.0, 0.0),
            Quat::from_rotation_x(15.0f32.to_radians()),
            [1.5, 0.05, 1.5],
            densite,
        );
        let mut inclinaison = 0.0f32;
        let mut roulis = 0.0f32;
        for tick in 0..1200 {
            world.advance(1.0 / 30.0);
            if tick >= 1200 - 150 {
                let haut = world.pose(corps).unwrap().rotation * Vec3::Y;
                inclinaison =
                    inclinaison.max(haut.dot(Vec3::Y).clamp(-1.0, 1.0).acos().to_degrees());
                roulis = roulis.max(world.angular_velocity(corps).unwrap().length());
            }
        }
        assert!(
            inclinaison < 2.0 && roulis < 0.2,
            "{densite} kg/m³ : après 40 s, inclinaison {inclinaison}°, roulis {roulis} rad/s"
        );
    }
}

#[test]
fn t379_chaque_fluide_porte_de_sa_densite() {
    // Dans une lave de 3 000 kg/m³, une boîte de 1 500 s'enfonce de moitié ; dans l'eau, elle coule.
    let tirant = tirant_d_eau(1500.0, 3000.0, true);
    assert!(
        (tirant - 0.5).abs() < 0.02,
        "dans la lave : tirant {tirant}"
    );
    let mut world = monde();
    world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
    let corps = boite(
        &mut world,
        Vec3::new(0.0, -2.0, 0.0),
        Quat::IDENTITY,
        [1.0, 0.5, 1.0],
        1500.0,
    );
    avancer(&mut world, 1.0);
    assert!(
        world.pose(corps).unwrap().translation.y < -2.5,
        "dans l'eau, elle coule"
    );
}

#[test]
fn t378_l_immersion_rapportee_est_continue() {
    // `body.immersion` et `IN_FLUID` sortent de la même fonction que la poussée : une boîte à mi-hauteur dans l'eau vaut
    // la moitié, au quart, le quart.
    for (centre, attendu) in [(0.0f32, 0.5f32), (0.25, 0.25), (-0.4, 0.9), (2.0, 0.0)] {
        let mut world = monde();
        world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
        let corps = boite(
            &mut world,
            Vec3::new(0.0, centre, 0.0),
            Quat::IDENTITY,
            [1.0, 0.5, 1.0],
            500.0,
        );
        world.set_body_identity(corps, Handle::new(1, 1), 0);
        let rapports = world.body_reports(&FloatingOrigin::new(DVec3::ZERO));
        let immersion = rapports.environments[0].immersion;
        assert!(
            (immersion - attendu).abs() < 1.0e-4,
            "centre {centre} : immersion {immersion}, attendue {attendu}"
        );
    }
}

#[test]
fn t385_une_boite_inclinee_se_redresse_et_s_amortit() {
    // Une boîte large et plate, inclinée de 20°, revient à plat, et l'eau amortit son roulis. Il s'amortit lentement : le
    // roulis d'une caisse ne perd rien aux vagues, que le modèle n'a pas (le sommeil d'une caisse droite : T-386).
    let mut world = monde();
    world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
    let corps = boite(
        &mut world,
        Vec3::new(0.0, 0.0, 0.0),
        Quat::from_rotation_x(20.0f32.to_radians()),
        [1.5, 0.25, 1.5],
        500.0,
    );
    // Le plus fort roulis et la plus forte inclinaison de chaque fenêtre de dix secondes.
    let mut fenetres = Vec::new();
    for _ in 0..6 {
        let (mut roulis, mut inclinaison) = (0.0f32, 0.0f32);
        for _ in 0..600 {
            world.advance(TICK);
            let haut = world.pose(corps).unwrap().rotation * Vec3::Y;
            inclinaison = inclinaison.max(haut.dot(Vec3::Y).clamp(-1.0, 1.0).acos().to_degrees());
            roulis = roulis.max(world.angular_velocity(corps).unwrap().length());
        }
        fenetres.push((roulis, inclinaison));
    }
    let (premier, dernier) = (fenetres[0], fenetres[5]);
    assert!(
        dernier.1 < 1.5,
        "inclinaison encore {}° de 50 à 60 s ({fenetres:?})",
        dernier.1
    );
    assert!(
        dernier.0 < 0.3 * premier.0,
        "roulis de {} rad/s de 50 à 60 s, {} au départ ({fenetres:?})",
        dernier.0,
        premier.0
    );
}

#[test]
fn t385_le_vent_ne_pousse_pas_la_part_immergee() {
    // Un corps de la densité de l'eau, tout immergé, avec une traînée d'air déclarée : un vent de 20 m/s ne le déplace
    // pas. Avant, la traînée de l'eau suivait le vent et l'emportait.
    let mut world = monde();
    world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
    world.set_wind(Vec3::new(20.0, 0.0, 0.0));
    let corps = boite(
        &mut world,
        Vec3::new(0.0, -4.0, 0.0),
        Quat::IDENTITY,
        [0.5, 0.5, 0.5],
        1000.0,
    );
    world.set_drag(corps, 1.0, 1.0);
    avancer(&mut world, 5.0);
    let x = world.pose(corps).unwrap().translation.x;
    assert!(x.abs() < 0.01, "le vent l'a déplacé de {x}");
}

#[test]
fn t385_la_trainee_suit_les_faces_de_l_emprise() {
    // Sans déclaration, la traînée est celle des faces de l'emprise : une poutre de 4 × 1 × 1 freine plus de côté (face
    // de 4 m²) qu'en long (1 m²).
    let vitesse_apres = |direction: Vec3| {
        let mut world = monde();
        world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
        let corps = boite(
            &mut world,
            Vec3::new(0.0, -4.0, 0.0),
            Quat::IDENTITY,
            [2.0, 0.5, 0.5],
            1000.0,
        );
        world.apply_impulse(corps, direction * (4000.0 * 2.0), Vec3::ZERO, false);
        avancer(&mut world, 1.0);
        world.velocity(corps).unwrap().dot(direction)
    };
    let en_long = vitesse_apres(Vec3::X);
    let de_cote = vitesse_apres(Vec3::Z);
    assert!(
        en_long > 0.0 && de_cote > 0.0,
        "jamais inversée : {en_long}, {de_cote}"
    );
    assert!(
        de_cote < 0.8 * en_long,
        "de côté {de_cote}, en long {en_long}"
    );
}

#[test]
fn t386_l_eau_qui_change_reveille_un_corps_endormi() {
    let mut world = monde();
    world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
    let corps = boite(
        &mut world,
        Vec3::new(0.0, 0.0, 0.0),
        Quat::IDENTITY,
        [1.0, 0.5, 1.0],
        500.0,
    );
    avancer(&mut world, 30.0);
    assert_eq!(world.is_sleeping(corps), Some(true));
    let avant = world.pose(corps).unwrap().translation.y;
    // La même eau reposée ne réveille personne.
    world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
    assert_eq!(world.is_sleeping(corps), Some(true));
    // L'eau retirée : il se réveille et tombe.
    assert!(world.remove_fluid_volumes([0, 0, 0]));
    assert_eq!(world.is_sleeping(corps), Some(false));
    avancer(&mut world, 0.5);
    assert!(world.pose(corps).unwrap().translation.y < avant - 0.5);
}

/// Les bits de la pose d'un corps lâché dans l'eau en tournant, après trois secondes.
fn trajectoire(eau: bool, aero: bool, x: f32) -> [u32; 7] {
    let mut world = monde();
    if eau {
        world.set_fluid_volumes([0, 0, 0], bassin(1000.0));
    }
    let corps = boite(
        &mut world,
        Vec3::new(x, 3.0, 0.0),
        Quat::from_rotation_z(0.3),
        [0.6, 0.4, 0.5],
        600.0,
    );
    if aero {
        world.set_drag(corps, 1.2, 0.8);
    }
    world.apply_impulse(
        corps,
        Vec3::new(30.0, 0.0, 80.0),
        Vec3::new(0.0, 0.4, 0.0),
        true,
    );
    avancer(&mut world, 3.0);
    let pose = world.pose(corps).unwrap();
    let t = pose.translation;
    let r = pose.rotation;
    [t.x, t.y, t.z, r.x, r.y, r.z, r.w].map(f32::to_bits)
}

#[test]
fn t387_deux_executions_aux_memes_bits() {
    assert_eq!(trajectoire(true, true, 0.0), trajectoire(true, true, 0.0));
}

#[test]
fn t387_un_corps_hors_de_l_eau_garde_ses_bits() {
    // Loin de l'eau (x = 100), un corps qui traîne dans l'air suit la même trajectoire au bit près qu'un monde sans eau.
    assert_eq!(
        trajectoire(true, true, 100.0),
        trajectoire(false, true, 100.0)
    );
    assert_eq!(
        trajectoire(true, false, 100.0),
        trajectoire(false, false, 100.0)
    );
}
