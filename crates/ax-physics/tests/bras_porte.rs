//! ADR-178 D6, seconde précision du 2026-12-13 : le bras de `axion:test/bras_tenu`, corps secondaire tenu par le régulateur
//! de `axion:test/maintien`, se pose sous un joueur porté — quand le proxy du joueur va à la vitesse du point où sa boîte
//! s'appuie.
//!
//! Le banc reprend la géométrie de la definition (cube `b` de 20 kg à deux blocs du cube `a`, la charnière d'axe Z à
//! mi-chemin, **au bas** des cubes : le dessus du bras est à un bloc au-dessus de l'axe) et le chemin du serveur : à chaque
//! tick, le régulateur lit le joint, puis le proxy du joueur (une boîte de 80 kg) est posé sur le dessus du bras à la pose de
//! fin du pas d'avant (`ServerCarry`), avec la vitesse que `CarriedMotion` tire des deux dernières poses.

use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::geometry::WorldTransform;
use ax_model::dm::physics::BodyDesc;
use ax_physics::{
    AssemblyBody, AssemblyJoint, AxisMode, BodyCollider, BodyId, BodyKind, BreakThresholds,
    CollisionGroups, ContactMaterial, EntityProxy, Handle, JointKind, JointSpec, Pose, ProxyShape,
    Shape, SimDriver, SimSettings,
};

const ASSEMBLY: Handle = Handle {
    index: 7,
    generation: 1,
};

/// La masse du proxy d'un joueur (`physics.player_proxy_mass`), en kg.
const JOUEUR: f32 = 80.0;

/// La raideur du régulateur de `test/maintien`, en N·m/rad.
const RAIDEUR: f32 = 3000.0;

/// Le tick où le joueur monte sur le bras.
const MONTEE: usize = 20;

/// Comment le joueur pèse sur le bras.
#[derive(Clone, Copy, PartialEq, Debug)]
enum Charge {
    /// Son poids en force continue, à l'arête où sa boîte s'appuie : la référence.
    Continue,
    /// Son proxy, à la vitesse de ses pieds entre les deux dernières poses : le serveur avant la précision.
    PiedsEnDifference,
    /// Son proxy, à la vitesse exacte de ses pieds à la fin du pas : le retard d'un demi-tick n'y est pour rien.
    PiedsInstantanes,
    /// Son proxy, à la vitesse de son point d'appui entre les deux dernières poses : le serveur après la précision.
    AppuiEnDifference,
}

/// Un cube d'un bloc au-dessus de l'origine de son corps, comme `auto_box` le fait du maillage de `deux_corps.gltf`.
fn cube(density: f32) -> BodyCollider {
    BodyCollider {
        shape: Shape::Cuboid {
            half_extents: [0.5; 3],
        },
        density,
        material: ContactMaterial::default(),
        translation: Vec3::new(0.0, 0.5, 0.0),
        rotation: Quat::IDENTITY,
    }
}

fn bras_tenu(driver: &mut SimDriver) -> Vec<BodyId> {
    let socle = AssemblyBody {
        node: 0,
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
        kind: BodyKind::Static,
        colliders: vec![cube(500.0)],
        desc: BodyDesc::undeclared(0),
    };
    let bras = AssemblyBody {
        node: 1,
        translation: Vec3::new(2.0, 0.0, 0.0),
        rotation: Quat::IDENTITY,
        kind: BodyKind::Dynamic,
        colliders: vec![cube(20.0)],
        desc: BodyDesc::undeclared(2),
    };
    let axe = Quat::from_rotation_arc(Vec3::X, Vec3::Z);
    let gond = AssemblyJoint {
        index: 0,
        body_a: 0,
        body_b: 1,
        spec: JointSpec {
            kind: JointKind::Revolute,
            frame_a: (Vec3::new(1.0, 0.0, 0.0), axe),
            frame_b: (Vec3::new(-1.0, 0.0, 0.0), axe),
            limits: None,
            motor: None,
            friction: None,
            breaking: BreakThresholds::NONE,
            axes: [AxisMode::Locked; 6],
            max_length: 0.0,
            rest_length: 0.0,
            stiffness: 0.0,
            damping: 0.0,
            collide: false,
            jam: None,
        },
    };
    driver
        .create_assembly_bodies(
            0,
            ASSEMBLY,
            WorldTransform {
                position: [0.0, 64.0, 0.0],
                rotation: Quat::IDENTITY.to_array(),
            },
            &[socle, bras],
            &[gond],
            CollisionGroups::ALL,
            0.0,
            false,
        )
        .expect("assembly valide")
}

/// Une entrée de `SET_BODY_FORCES` : rang du corps, repère, drapeaux, force, point, couple.
type Entree = (u16, u8, u8, [f32; 3], [f32; 3], [f32; 3]);

/// Un `SET_BODY_FORCES` de l'assembly.
fn forces(entrees: &[Entree]) -> Vec<u8> {
    use ax_model::dm::commands::{opcode, CommandStreamHeader};
    let mut payload = ASSEMBLY.index.to_le_bytes().to_vec();
    payload.extend_from_slice(&ASSEMBLY.generation.to_le_bytes());
    payload.extend_from_slice(&u16::try_from(entrees.len()).unwrap().to_le_bytes());
    payload.extend_from_slice(&[0u8; 6]);
    for (corps, repere, drapeaux, force, point, couple) in entrees {
        payload.extend_from_slice(&corps.to_le_bytes());
        payload.push(*repere);
        payload.push(*drapeaux);
        for valeur in force.iter().chain(point).chain(couple) {
            payload.extend_from_slice(&valeur.to_le_bytes());
        }
    }
    let mut bytes = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
    bytes.extend_from_slice(&0u32.to_le_bytes());
    bytes.extend_from_slice(&opcode::SET_BODY_FORCES.to_le_bytes());
    bytes.extend_from_slice(&u32::try_from(payload.len()).unwrap().to_le_bytes());
    bytes.extend_from_slice(&payload);
    while !bytes.len().is_multiple_of(8) {
        bytes.push(0);
    }
    bytes
}

fn au_monde(pose: &Pose, local: Vec3) -> Vec3 {
    pose.translation + pose.rotation * local
}

/// L'angle du gond à chaque tick, et le couple `m·g·r` que demande le poids du joueur au dernier : un joueur monte à
/// [`MONTEE`], debout à 0,85 bloc de la charnière.
fn trajectoire(charge: Charge, ticks: usize) -> (Vec<f32>, f32) {
    use ax_model::dm::commands::{body_force_flags, body_force_frame};
    let mut driver = SimDriver::with_settings(SimSettings {
        simulation_radius: 128.0,
        max_active_bodies: 2048,
        ..SimSettings::default()
    });
    driver.apply_dimension_env(0, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
    let ids = bras_tenu(&mut driver);
    let pose_du_bras = |driver: &mut SimDriver| driver.world_mut(0).unwrap().pose(ids[1]).unwrap();
    let charniere = Vec3::new(1.0, 64.0, 0.0);
    let mut avant = pose_du_bras(&mut driver);
    // Les pieds dans le repère du bras : à 0,85 bloc de la charnière, sur le dessus.
    let mut pieds = Vec3::new(-0.15, 1.0, 0.0);
    let mut angles = Vec::with_capacity(ticks);
    let mut poids = 0.0;
    for tick in 0..ticks {
        let (angle, vitesse) = driver
            .collect_reports()
            .joints
            .first()
            .map_or((0.0, 0.0), |e| (e.position, e.velocity));
        angles.push(angle);
        // `ControleursDeTest.MAINTIEN`.
        let couple = 20.0 * 9.81 * angle.cos() - RAIDEUR * angle - 370.0 * vitesse;
        let mut entrees = vec![(
            1u16,
            body_force_frame::LOCAL,
            0u8,
            [0.0; 3],
            [0.0; 3],
            [0.0, 0.0, couple],
        )];
        driver.begin_tick();
        let maintenant = pose_du_bras(&mut driver);
        if tick >= MONTEE {
            // `CarrySupports.settled` : la boîte droite, de 0,6 de large, posée sur le dessus penché, par son coin le plus
            // haut.
            let p = au_monde(&maintenant, pieds);
            let milieu = au_monde(&maintenant, Vec3::new(0.0, 1.0, 0.0));
            let long = maintenant.rotation * Vec3::X;
            let dessus = |x: f32| milieu.y + (x - milieu.x) * long.y / long.x;
            let x_appui = if dessus(p.x - 0.3) >= dessus(p.x + 0.3) {
                p.x - 0.3
            } else {
                p.x + 0.3
            };
            let sol = dessus(x_appui);
            let posee = Vec3::new(p.x, sol, p.z);
            let appui = Vec3::new(x_appui, sol, p.z);
            let inverse = maintenant.rotation.inverse();
            pieds = inverse * (posee - maintenant.translation);
            let appui_local = inverse * (appui - maintenant.translation);
            poids = JOUEUR * 9.81 * (appui.x - charniere.x);
            let vitesse_du_point = |driver: &mut SimDriver, point: Vec3| {
                let world = driver.world_mut(0).unwrap();
                let centre = au_monde(&maintenant, Vec3::new(0.0, 0.5, 0.0));
                world.velocity(ids[1]).unwrap()
                    + world
                        .angular_velocity(ids[1])
                        .unwrap()
                        .cross(point - centre)
            };
            let vitesse_du_proxy = match charge {
                Charge::Continue => None,
                Charge::PiedsEnDifference => Some((posee - au_monde(&avant, pieds)) * 20.0),
                Charge::PiedsInstantanes => Some(vitesse_du_point(&mut driver, posee)),
                Charge::AppuiEnDifference => Some((appui - au_monde(&avant, appui_local)) * 20.0),
            };
            match vitesse_du_proxy {
                None => entrees.push((
                    1,
                    body_force_frame::LOCAL,
                    body_force_flags::AT_POINT,
                    (inverse * Vec3::new(0.0, -JOUEUR * 9.81, 0.0)).to_array(),
                    appui_local.to_array(),
                    [0.0; 3],
                )),
                Some(velocity) => driver.set_entity_proxies(
                    0,
                    vec![EntityProxy {
                        entity: 1,
                        center: DVec3::new(
                            f64::from(posee.x),
                            f64::from(posee.y) + 0.9,
                            f64::from(posee.z),
                        ),
                        half_extents: [0.3, 0.9, 0.3],
                        velocity,
                        shape: ProxyShape::Box,
                        mass: JOUEUR,
                    }],
                ),
            }
        }
        ax_physics::apply_command_stream(&mut driver, &forces(&entrees), 1).unwrap();
        driver.sync_entity_proxies();
        driver.advance_all(0.05);
        avant = maintenant;
    }
    (angles, poids)
}

/// Le plus petit et le plus grand angle de la fenêtre.
fn bornes(angles: &[f32]) -> (f32, f32) {
    angles.iter().fold((f32::MAX, f32::MIN), |(min, max), a| {
        (min.min(*a), max.max(*a))
    })
}

#[test]
fn adr178_d6_le_bras_tenu_se_pose_sous_un_joueur_qui_va_a_la_vitesse_de_son_appui() {
    // La référence : le poids en force continue. Le régulateur d'essai (k = 3000, c = 370) pose le bras, le ressort y
    // porte le poids à l'arête d'appui.
    let (continue_, poids) = trajectoire(Charge::Continue, 260);
    let (min, max) = bornes(&continue_[180..]);
    assert!(
        max - min < 1e-3,
        "la charge continue se pose : {min} à {max}"
    );
    let ressort = RAIDEUR * -max;
    assert!(
        (ressort - poids).abs() < 0.1 * poids,
        "k·Δθ = {ressort} N·m pour m·g·r = {poids} N·m"
    );
    // Le proxy à la vitesse de son point d'appui, comme le serveur le pose : le bras se pose au même angle.
    let (appui, _) = trajectoire(Charge::AppuiEnDifference, 260);
    let (bas, haut) = bornes(&appui[180..]);
    assert!(
        haut - bas < 0.01,
        "à la vitesse de son appui, le bras se pose : {bas} à {haut}"
    );
    assert!(
        (bas - min).abs() < 0.01,
        "au même angle que sous la charge continue : {bas} pour {min}"
    );
}

#[test]
fn adr178_d6_a_la_vitesse_de_ses_pieds_le_proxy_entretient_l_oscillation_du_bras() {
    // Le défaut, gardé en témoin : le proxy à la vitesse de ses pieds, que le bras tourne fait descendre plus vite que le
    // coin où la boîte s'appuie, frappe le bras qui s'abaisse et le quitte quand il remonte. Le bras oscille sans se poser,
    // de l'horizontale à près de deux fois son abaissement — en différence comme en vitesse exacte : le retard n'y est pour
    // rien.
    for charge in [Charge::PiedsEnDifference, Charge::PiedsInstantanes] {
        let (angles, _) = trajectoire(charge, 260);
        let (bas, haut) = bornes(&angles[180..]);
        assert!(
            haut - bas > 0.25,
            "{charge:?} : le bras oscille encore, de {bas} à {haut}"
        );
    }
}
