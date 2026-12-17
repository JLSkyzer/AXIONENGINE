//! Le prototype du guidage sur rails d'ADR-218 D4, mesuré avant de construire les bogies : un corps tenu sur un cercle
//! par un joint de `rapier` dont le repère est replacé à chaque pas au point le plus proche de la voie.
//!
//! Replacé tel quel, le repère est une droite le temps d'un pas : au pas suivant, le solveur **projette** la vitesse sur
//! la nouvelle tangente, et chaque pas en ôte la part `1 − cos θ` (θ, l'angle dont la tangente tourne en un pas). Le
//! correctif P7 du `rapier` vendorisé fait avancer le repère pendant le pas, d'un mouvement de vis constant dans ses
//! propres axes : son origine suit l'arc, ses axes tournent avec la voie, et chaque ligne vise la vitesse du repère. La
//! vitesse tourne au lieu d'être rognée.
//!
//! Sans gravité ni frottement, un corps tenu sur un cercle garde sa vitesse : c'est le juge. Mesures du 2026-12-17
//! (`--nocapture`), 120 pas de 1/60 s, 4 sous-pas :
//!
//! | rayon, vitesse | θ par pas | repère immobile | P7 |
//! |---|---|---|---|
//! | 0,5 bloc, 8 blocs/s | 0,27 rad | ×0,325 | ×0,962, écart 0,25 mm |
//! | 5, 20 | 0,067 | | ×0,99987 |
//! | 5, 40 | 0,13 | | ×0,9975 |
//! | 20, 60 | 0,05 | | ×0,99997 |
//! | 0,5, 20 (hors domaine) | 0,67 | | ×0,60 |
//!
//! Le domaine du guidage est donc un tournant de 0,3 rad par pas au plus : 9 blocs/s dans un virage de rail de
//! Minecraft, 90 dans un rayon de 5 blocs (ADR-218, précision de la tranche 1).

use ax_math::{Mat3, Quat, Vec3};
use rapier3d::prelude::{
    ColliderBuilder, GenericJointBuilder, ImpulseJointHandle, JointAxesMask, PhysicsWorld, Pose,
    RigidBodyBuilder, RigidBodyHandle,
};

/// Le pas d'AXION.
const DT: f32 = 1.0 / 60.0;
/// Deux secondes.
const STEPS: usize = 120;

struct Mesure {
    /// Vitesse finale sur vitesse initiale.
    vitesse: f32,
    /// Le plus grand écart au cercle, en blocs.
    ecart: f32,
}

/// Le repère de la voie à l'angle `phi` d'un cercle de rayon `r` centré à l'origine, parcouru dans le sens des angles
/// croissants : X la tangente, Y le haut, Z vers le centre.
fn repere(r: f32, phi: f32) -> (Vec3, Vec3, Vec3, Vec3) {
    let point = Vec3::new(r * phi.cos(), 0.0, r * phi.sin());
    let tangente = Vec3::new(-phi.sin(), 0.0, phi.cos());
    let haut = Vec3::Y;
    let cote = tangente.cross(haut);
    (point, tangente, haut, cote)
}

/// Un corps tenu sur un cercle de rayon `r`, lancé à `vitesse` ; `glisse` : le repère avance avec la voie (P7).
fn tourner(r: f32, vitesse: f32, glisse: bool) -> Mesure {
    let mut world = PhysicsWorld::new();
    world.gravity = Vec3::ZERO;
    world.integration_parameters.dt = DT;
    world.integration_parameters.num_solver_iterations = 4;
    world.integration_parameters.num_internal_pgs_iterations = 1;

    let fixe: RigidBodyHandle = world.bodies.insert(RigidBodyBuilder::fixed());
    let corps = world.bodies.insert(
        RigidBodyBuilder::dynamic()
            .translation(Vec3::new(r, 0.0, 0.0))
            .linvel(Vec3::new(0.0, 0.0, vitesse)),
    );
    world.colliders.insert_with_parent(
        ColliderBuilder::ball(0.25).density(1000.0),
        corps,
        &mut world.bodies,
    );
    let verrous = JointAxesMask::LIN_Y | JointAxesMask::LIN_Z;
    let joint: ImpulseJointHandle =
        world
            .impulse_joints
            .insert(fixe, corps, GenericJointBuilder::new(verrous).build(), true);

    let mut ecart: f32 = 0.0;
    for _ in 0..STEPS {
        let position = world.bodies[corps].translation();
        let v = world.bodies[corps].linvel();
        let phi = position.z.atan2(position.x);
        let (point, tangente, haut, cote) = repere(r, phi);
        let rotation = Quat::from_mat3(&Mat3::from_cols(tangente, haut, cote));
        let u = v.dot(tangente);
        // Le repère avance de u le long de X et tourne avec la voie : autour de Y (son haut), d'un angle −Δφ quand φ
        // croît.
        let avance = if glisse {
            [u, 0.0, 0.0, 0.0, -u / r, 0.0]
        } else {
            [0.0; 6]
        };
        let data = &mut world.impulse_joints.get_mut(joint, false).unwrap().data;
        data.set_local_frame1(Pose::from_parts(point, rotation));
        data.set_axion_frame_velocity(avance);
        world.step();
        let apres = world.bodies[corps].translation();
        let rayon = Vec3::new(apres.x, 0.0, apres.z).length();
        ecart = ecart.max((rayon - r).abs().max(apres.y.abs()));
    }
    Mesure {
        vitesse: world.bodies[corps].linvel().length() / vitesse,
        ecart,
    }
}

/// Le témoin : un repère immobile pendant le pas fait perdre la vitesse dans une courbe serrée. Un virage de rail de
/// Minecraft (un quart de cercle de 0,5 bloc de rayon) à 8 blocs/s, la vitesse du minecart : la tangente tourne de
/// 0,27 rad par pas.
#[test]
fn un_repere_immobile_perd_la_vitesse_en_courbe() {
    let mesure = tourner(0.5, 8.0, false);
    eprintln!(
        "repère immobile, r = 0,5, 8 blocs/s : vitesse ×{:.4}, écart {:.4}",
        mesure.vitesse, mesure.ecart
    );
    assert!(
        mesure.vitesse < 0.5,
        "le témoin devait perdre la vitesse : ×{}",
        mesure.vitesse
    );
}

/// P7 : le repère avance avec la voie, et la vitesse se garde, dans un virage serré comme dans une grande boucle, sur
/// tout le domaine du guidage (0,3 rad par pas au plus).
#[test]
fn un_repere_qui_avance_garde_la_vitesse() {
    // (rayon, vitesse, perte tolérée sur deux secondes).
    for (r, v, perte) in [
        (0.5, 8.0, 0.05),
        (5.0, 20.0, 0.005),
        (5.0, 40.0, 0.005),
        (20.0, 60.0, 0.005),
    ] {
        let mesure = tourner(r, v, true);
        eprintln!(
            "P7, r = {r}, {v} blocs/s : vitesse ×{:.5}, écart {:.5}",
            mesure.vitesse, mesure.ecart
        );
        assert!(
            (mesure.vitesse - 1.0).abs() < perte,
            "r = {r}, {v} blocs/s : vitesse ×{}",
            mesure.vitesse
        );
        assert!(
            mesure.ecart < 1.0e-3,
            "r = {r}, {v} blocs/s : écart {}",
            mesure.ecart
        );
    }
}
