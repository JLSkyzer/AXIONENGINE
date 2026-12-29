//! Le balayage d'une boîte contre les colliders posés d'une definition (ADR-178 D1, CAP-14).
//!
//! La collision d'un joueur, ou de toute entité de Minecraft, avec une assembly : sa boîte — alignée sur
//! le monde, comme celle de vanilla — se déplace d'un vecteur, et la première chose qu'elle heurte
//! l'arrête. Sans état : les colliders sont ceux de la definition compilée, **posés** par l'appelant —
//! le serveur à la pose de son dernier tick, le client à celle qu'il dessine —, si bien qu'aucun monde
//! physique n'est consulté et que les deux côtés posent la même question.
//!
//! La requête ne mute rien et ne dépend d'aucun monde (R-650). Les coordonnées du monde sont en
//! double ; le calcul se fait en simple précision **autour du centre de la boîte**, où tout est petit.

use crate::body::{BodyCollider, BodyError, Shape};
use crate::world::RefitShape;
use ax_math::{DVec3, Quat, Vec3};
use rapier3d::parry::query::{self, ShapeCastOptions, ShapeCastStatus};
use rapier3d::parry::shape::{FeatureId, Shape as ParryShape};
use rapier3d::prelude::{Pose as RapierPose, SharedShape};

/// Un collider prêt à servir : sa forme construite, son rang parmi ceux de son corps dans la
/// definition, et sa pose dans le repère de ce corps.
#[derive(Debug, Clone)]
struct PreparedCollider {
    rank: usize,
    shape: SharedShape,
    translation: Vec3,
    rotation: Quat,
}

/// Les colliders d'un corps, prêts à servir.
#[derive(Debug, Clone, Default)]
pub struct PreparedBody {
    colliders: Vec<PreparedCollider>,
}

impl PreparedBody {
    /// Construit les formes des colliders d'un corps, dans son repère. Un collider dont la forme est
    /// invalide (une enveloppe dégénérée) est écarté : la compilation de la definition l'a déjà refusé.
    ///
    /// # Errors
    ///
    /// Aucune : les formes invalides sont écartées, la liste peut en être vide.
    #[must_use]
    pub fn new(colliders: &[BodyCollider]) -> Self {
        let colliders = colliders
            .iter()
            .enumerate()
            .filter_map(|(rank, collider)| {
                let shape = prepared_shape(&collider.shape).ok()?;
                Some(PreparedCollider {
                    rank,
                    shape,
                    translation: collider.translation,
                    rotation: collider.rotation,
                })
            })
            .collect();
        Self { colliders }
    }

    /// Le nombre de colliders utilisables.
    #[must_use]
    pub fn len(&self) -> usize {
        self.colliders.len()
    }

    /// Vrai si aucune de ses formes n'est concave : ni trimesh, ni champ de hauteurs, ni composé qui en porte (INV-13).
    #[must_use]
    pub fn all_convex(&self) -> bool {
        fn convex(shape: &dyn ParryShape) -> bool {
            match shape.as_compound() {
                Some(compound) => compound.shapes().iter().all(|(_, piece)| convex(&**piece)),
                None => shape.is_convex(),
            }
        }
        self.colliders.iter().all(|c| convex(&*c.shape))
    }

    /// Vrai si le corps n'a aucun collider utilisable.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.colliders.is_empty()
    }

    /// Le point le plus bas de ses colliders, en Y, le corps tourné de `rotation` autour de `pivot` (son repère) : la
    /// borne basse de leurs boîtes englobantes. `None` sans collider utilisable. Sert à dire au créateur qu'un véhicule
    /// penché touche le sol de son cadre (ADR-215).
    #[must_use]
    pub fn lowest_point(&self, pivot: Vec3, rotation: Quat) -> Option<f32> {
        self.colliders
            .iter()
            .map(|collider| {
                let translation = pivot + rotation * (collider.translation - pivot);
                let pose = RapierPose::from_parts(translation, rotation * collider.rotation);
                collider.shape.compute_aabb(&pose).mins.y
            })
            .filter(|y| y.is_finite())
            .reduce(f32::min)
    }
}

impl PreparedBody {
    /// Remplace la forme d'un collider par celle de l'instance (ADR-238 D6), à la même pose et sous le même rang. Un composé
    /// compte ses convexes un à un : chacun rend ses faces, qu'un composé tairait. Sans effet pour un rang absent.
    pub fn reshape(&mut self, rank: usize, shape: &RefitShape) {
        let Some(first) = self.colliders.iter().position(|c| c.rank == rank) else {
            return;
        };
        let PreparedCollider {
            translation,
            rotation,
            ..
        } = self.colliders[first];
        self.colliders.retain(|c| c.rank != rank);
        let shared = shape.shared();
        let pieces: Vec<PreparedCollider> = match shared.as_compound() {
            Some(compound) => compound
                .shapes()
                .iter()
                .map(|(pose, piece)| PreparedCollider {
                    rank,
                    shape: piece.clone(),
                    translation: translation + rotation * pose.translation,
                    rotation: rotation * pose.rotation,
                })
                .collect(),
            None => vec![PreparedCollider {
                rank,
                shape: shared.clone(),
                translation,
                rotation,
            }],
        };
        self.colliders.splice(first..first, pieces);
    }
}

fn prepared_shape(shape: &Shape) -> Result<SharedShape, BodyError> {
    crate::world::shared_shape_of(shape)
}

/// La pose monde d'un corps : sa position, en double, et sa rotation.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BodyPose {
    /// Position monde du repère du corps, en blocs.
    pub position: DVec3,
    /// Rotation du repère du corps.
    pub rotation: Quat,
}

/// Ce que heurte un balayage : le corps, son collider, la part du déplacement parcourue, la normale.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BoxHit {
    /// Le rang du corps heurté, parmi ceux qu'on a posés.
    pub body: usize,
    /// Le rang du collider heurté parmi ceux de ce corps, dans la definition (ADR-191 D5).
    pub collider: usize,
    /// La part du déplacement que la boîte parcourt avant le contact : `0` si elle touche déjà, `1`
    /// au plus.
    pub fraction: f32,
    /// La normale de la surface heurtée, unitaire, qui part du collider vers la boîte.
    pub normal: Vec3,
}

/// Ce qui empêche la boîte d'être là où elle est : le corps, son collider, la direction et la
/// profondeur de la sortie.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BoxPenetration {
    /// Le rang du corps où la boîte s'enfonce le plus.
    pub body: usize,
    /// Le rang du collider où elle s'enfonce le plus parmi ceux de ce corps, dans la definition.
    pub collider: usize,
    /// La direction de la plus courte sortie, unitaire, du collider vers la boîte.
    pub normal: Vec3,
    /// La profondeur, en blocs, strictement positive.
    pub depth: f32,
}

/// La pose d'un collider autour de `origin` : la position relative en simple précision, la rotation.
fn placed(pose: &BodyPose, collider: &PreparedCollider, origin: DVec3) -> RapierPose {
    let world = pose.position + DVec3::from(pose.rotation * collider.translation);
    let relative = world - origin;
    #[allow(clippy::cast_possible_truncation)]
    let relative = Vec3::new(relative.x as f32, relative.y as f32, relative.z as f32);
    RapierPose::from_parts(relative, pose.rotation * collider.rotation)
}

/// La boîte demi-dimensions, centrée sur l'origine du calcul ; `None` si elle est vide ou infinie.
fn box_shape(min: DVec3, max: DVec3) -> Option<(SharedShape, DVec3)> {
    if !min.is_finite() || !max.is_finite() || !min.cmplt(max).all() {
        return None;
    }
    let center = (min + max) * 0.5;
    let half = (max - min) * 0.5;
    #[allow(clippy::cast_possible_truncation)]
    let shape = SharedShape::cuboid(half.x as f32, half.y as f32, half.z as f32);
    Some((shape, center))
}

/// Ce qu'un déplacement peut enfoncer une boîte déjà au contact sans en être arrêté, en blocs : le jeu que la glissade
/// laisse au contact (`BoxSlide.SKIN` côté Java). Une boîte posée sur une face qui bouge d'un rien d'un tick à l'autre
/// (le corps d'un tapis sous son item, ADR-216 D7) s'y enfonce et la voit pencher de quelques dix-millièmes : un pas le
/// long de la face y entre alors d'un rien, et n'en est pas moins une glissade.
const CONTACT_SLACK: f32 = 1.0e-4;

/// De combien on écarte le point de contact de la forme, le long de la normale du balayage, pour lire la face qu'il touche
/// (`face_normal`), en blocs : bien plus que l'erreur du point (de l'ordre du millionième), bien moins qu'une face.
const FEATURE_PROBE: f32 = 1.0e-3;

/// La normale exacte de la face qu'un contact touche, dans le repère de la forme, ou `None` : la forme n'est pas un
/// convexe qui dit ses faces (un `Compound`), ou le contact est sur une arête ou un sommet.
///
/// Le balayage en simple précision rend, pour une boîte qui touche une face plate, une normale qui en penche de quelques
/// millièmes de radian, et jusqu'à 7° pour une boîte qui la longe exactement au contact (relevé sur la bande du convoyeur
/// de T-975, ADR-216 point ouvert 10) : le calcul de la normale entre deux faces presque confondues est mal conditionné.
/// Le point de contact, lui, est juste à l'erreur près ; écarté de la forme le long de cette normale, il tombe dans la
/// région de la face qu'il touche — ou de l'arête, du sommet, pour un vrai contact d'arête —, dont la normale est exacte.
fn face_normal(shape: &dyn ParryShape, witness: Vec3, normal: Vec3) -> Option<Vec3> {
    let probe = witness + normal.normalize_or_zero() * FEATURE_PROBE;
    let (projection, feature) = shape.project_local_point_and_get_feature(probe);
    if !matches!(feature, FeatureId::Face(_)) || projection.is_inside {
        return None;
    }
    shape
        .feature_normal_at_point(feature, projection.point)
        .and_then(Vec3::try_normalize)
}

/// Balaie la boîte `[min, max]` du vecteur `motion` contre les colliders des corps posés, et rend le
/// premier contact.
///
/// Un contact **qui s'éloigne** déjà au départ n'en est pas un : une boîte posée sur un sol qui s'y
/// enfonce d'un rien, et qui glisse, n'est pas arrêtée. Un contact déjà là que le déplacement n'enfonce pas de plus de
/// `CONTACT_SLACK` non plus : une boîte qui glisse le long d'une face à peine penchée vers elle. La normale d'un contact
/// sur la face d'un convexe est celle de la face (`face_normal`), et un tel contact que le déplacement longe sans y
/// entrer au-delà du jeu ne l'arrête pas non plus, au contact ou à un rien de lui : longer la face d'un convexe ne mène
/// pas dans ce convexe. `None` sans contact, si le déplacement est nul, ou si la boîte est vide.
///
/// # Panics
///
/// Jamais : `bodies` et `poses` de longueurs différentes ne se lisent que jusqu'au plus court.
#[must_use]
pub fn sweep_box(
    bodies: &[PreparedBody],
    poses: &[BodyPose],
    min: DVec3,
    max: DVec3,
    motion: Vec3,
) -> Option<BoxHit> {
    if !motion.is_finite() || motion.length_squared() == 0.0 {
        return None;
    }
    let (cuboid, center) = box_shape(min, max)?;
    let box_pose = RapierPose::IDENTITY;
    let mut best: Option<BoxHit> = None;
    for (rank, (body, pose)) in bodies.iter().zip(poses).enumerate() {
        for collider in &body.colliders {
            let at = placed(pose, collider, center);
            let options = ShapeCastOptions {
                max_time_of_impact: 1.0,
                target_distance: 0.0,
                stop_at_penetration: false,
                compute_impact_geometry_on_penetration: true,
            };
            let Ok(Some(hit)) = query::cast_shapes(
                &at,
                Vec3::ZERO,
                collider.shape.as_ref(),
                &box_pose,
                motion,
                cuboid.as_ref(),
                options,
            ) else {
                continue;
            };
            // La normale vient dans le repère du collider : le monde la voit tournée comme lui. Sur la face d'un convexe,
            // celle de la face ; sinon, celle du balayage.
            let face = face_normal(collider.shape.as_ref(), hit.witness1, hit.normal1);
            let normal = (at.rotation * face.unwrap_or(hit.normal1)).normalize_or_zero();
            if (face.is_some() || hit.status == ShapeCastStatus::PenetratingOrWithinTargetDist)
                && -motion.dot(normal) <= CONTACT_SLACK
            {
                // Le pas longe la face, ou ne l'enfonce pas au-delà du jeu : il glisse.
                continue;
            }
            if best.is_none_or(|current| hit.time_of_impact < current.fraction) {
                best = Some(BoxHit {
                    body: rank,
                    collider: collider.rank,
                    fraction: hit.time_of_impact.clamp(0.0, 1.0),
                    normal,
                });
            }
        }
    }
    best
}

/// L'enfoncement le plus profond de la boîte `[min, max]` dans les colliders des corps posés, ou
/// `None` si elle n'en touche aucun. Ce qui la ramène dehors : `normal × depth`.
#[must_use]
pub fn penetration(
    bodies: &[PreparedBody],
    poses: &[BodyPose],
    min: DVec3,
    max: DVec3,
) -> Option<BoxPenetration> {
    let (cuboid, center) = box_shape(min, max)?;
    let box_pose = RapierPose::IDENTITY;
    let mut deepest: Option<BoxPenetration> = None;
    for (rank, (body, pose)) in bodies.iter().zip(poses).enumerate() {
        for collider in &body.colliders {
            let at = placed(pose, collider, center);
            let Ok(Some(contact)) = query::contact(
                &at,
                collider.shape.as_ref(),
                &box_pose,
                cuboid.as_ref(),
                0.0,
            ) else {
                continue;
            };
            let depth = -contact.dist;
            if depth > 0.0 && deepest.is_none_or(|current| depth > current.depth) {
                deepest = Some(BoxPenetration {
                    body: rank,
                    collider: collider.rank,
                    normal: contact.normal1.normalize_or_zero(),
                    depth,
                });
            }
        }
    }
    deepest
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cuboid(half: [f32; 3]) -> BodyCollider {
        BodyCollider {
            shape: Shape::Cuboid { half_extents: half },
            density: 1000.0,
            material: crate::body::ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }
    }

    fn body(colliders: &[BodyCollider]) -> PreparedBody {
        PreparedBody::new(colliders)
    }

    fn at(x: f64, y: f64, z: f64) -> BodyPose {
        BodyPose {
            position: DVec3::new(x, y, z),
            rotation: Quat::IDENTITY,
        }
    }

    /// Un joueur : 0,6 de large, 1,8 de haut, les pieds en `(x, y, z)`.
    fn player(x: f64, y: f64, z: f64) -> (DVec3, DVec3) {
        (
            DVec3::new(x - 0.3, y, z - 0.3),
            DVec3::new(x + 0.3, y + 1.8, z + 0.3),
        )
    }

    #[test]
    fn t_adr178_une_boite_qui_tombe_sur_un_plateau_s_arrete_sur_sa_face() {
        // Un plateau de 4 × 0,5 × 4, dessus à y = 10 ; le joueur, pieds à 12, tombe de 3.
        let platform = [body(&[cuboid([2.0, 0.25, 2.0])])];
        let poses = [at(0.0, 9.75, 0.0)];
        let (min, max) = player(0.0, 12.0, 0.0);
        let hit =
            sweep_box(&platform, &poses, min, max, Vec3::new(0.0, -3.0, 0.0)).expect("contact");
        assert_eq!(hit.body, 0);
        assert!(
            (hit.fraction - 2.0 / 3.0).abs() < 1e-4,
            "fraction {}",
            hit.fraction
        );
        assert!(
            (hit.normal - Vec3::Y).length() < 1e-4,
            "normale {:?}",
            hit.normal
        );
    }

    #[test]
    fn t_adr178_un_mur_arrete_la_marche_et_sa_normale_dit_de_quel_cote() {
        let wall = [body(&[cuboid([0.25, 1.0, 2.0])])];
        let poses = [at(5.0, 1.0, 0.0)];
        let (min, max) = player(3.0, 0.0, 0.0);
        let hit = sweep_box(&wall, &poses, min, max, Vec3::new(2.0, 0.0, 0.0)).expect("mur");
        // Le joueur touche le mur quand son bord est à x = 4,75, soit un centre à 4,45 : 1,45 sur 2.
        assert!(
            (hit.fraction - 0.725).abs() < 1e-3,
            "fraction {}",
            hit.fraction
        );
        assert!((hit.normal - Vec3::NEG_X).length() < 1e-4);
    }

    #[test]
    fn t_adr178_rien_n_est_heurte_hors_du_chemin_ou_sans_deplacement() {
        let platform = [body(&[cuboid([2.0, 0.25, 2.0])])];
        let poses = [at(0.0, 0.0, 0.0)];
        let (min, max) = player(10.0, 5.0, 0.0);
        assert!(sweep_box(&platform, &poses, min, max, Vec3::new(0.0, -10.0, 0.0)).is_none());
        let (min, max) = player(0.0, 5.0, 0.0);
        assert!(sweep_box(&platform, &poses, min, max, Vec3::ZERO).is_none());
        assert!(
            sweep_box(&platform, &poses, max, min, Vec3::NEG_Y).is_none(),
            "boîte vide"
        );
    }

    #[test]
    fn t_adr178_une_boite_posee_sur_le_sol_qui_glisse_n_est_pas_arretee() {
        // Dessus du plateau à y = 0 ; les pieds à -0,001 : un enfoncement d'un millième. Elle avance de côté.
        let platform = [body(&[cuboid([5.0, 0.25, 5.0])])];
        let poses = [at(0.0, -0.25, 0.0)];
        let (min, max) = player(0.0, -0.001, 0.0);
        let glisse = sweep_box(&platform, &poses, min, max, Vec3::new(0.2, 0.0, 0.0));
        assert!(glisse.is_none(), "{glisse:?}");
        // Mais une boîte qui s'enfonce davantage est arrêtée tout de suite.
        let enfonce =
            sweep_box(&platform, &poses, min, max, Vec3::new(0.0, -0.5, 0.0)).expect("sol");
        assert!(enfonce.fraction < 0.01, "{}", enfonce.fraction);
        assert!((enfonce.normal - Vec3::Y).length() < 1e-3);
    }

    #[test]
    fn t_adr216_une_boite_qui_frole_un_sol_a_peine_penche_glisse_sans_s_arreter() {
        // ADR-216 D7, précision de la tranche 4 : un item posé sur un tapis glisse de 0,1 bloc par tick le long de sa
        // face. Le corps du tapis bouge d'un rien d'un tick à l'autre : la boîte s'y enfonce d'un centième de millième,
        // et la face penche de quelques dix-millièmes vers le déplacement. Ce pas ne l'enfonce que de 5·10⁻⁵ bloc, moins
        // que le jeu laissé au contact : il n'est pas arrêté (vu en jeu le 2026-12-18 : un pas nul sur cinq à dix).
        let platform = [body(&[cuboid([5.0, 0.25, 5.0])])];
        let tilt = Quat::from_rotation_x(5.0e-4);
        let poses = [BodyPose {
            position: DVec3::new(0.0, -0.25, 0.0),
            rotation: tilt,
        }];
        let (min, max) = player(0.0, -1.0e-5, 0.0);
        let glisse = sweep_box(&platform, &poses, min, max, Vec3::new(0.0, 0.0, -0.1));
        assert!(glisse.is_none(), "{glisse:?}");
        // Un pas qui l'enfonce au-delà du jeu reste arrêté au contact : le même sol, penché de deux centièmes.
        let poses = [BodyPose {
            position: DVec3::new(0.0, -0.25, 0.0),
            rotation: Quat::from_rotation_x(0.02),
        }];
        let enfonce = sweep_box(&platform, &poses, min, max, Vec3::new(0.0, 0.0, -0.1))
            .expect("le pas entre dans la face");
        assert!(enfonce.fraction < 1.0e-3, "{}", enfonce.fraction);
    }

    #[test]
    fn t_adr216_une_boite_qui_touche_un_mur_ne_le_traverse_pas() {
        // Le mur de t_adr178 : le joueur y entre d'un centième de millième, et avance encore vers lui.
        let wall = [body(&[cuboid([0.25, 1.0, 2.0])])];
        let poses = [at(5.0, 1.0, 0.0)];
        let (min, max) = player(4.45 + 1.0e-5, 0.0, 0.0);
        let hit = sweep_box(&wall, &poses, min, max, Vec3::new(0.2, 0.0, 0.0)).expect("mur");
        assert!(hit.fraction < 1.0e-3, "{}", hit.fraction);
        assert!((hit.normal - Vec3::NEG_X).length() < 1e-3);
    }

    #[test]
    fn t_adr216_un_item_sur_la_bande_du_convoyeur_voit_la_face_plate() {
        // ADR-216, point ouvert 10 : la scène de T-975, relevée tick par tick en jeu le 2026-12-18. La bande du convoyeur
        // d'exemple (une boîte de 2 × 0,5 × 8, son centre à 0,25 au-dessus du corps) est posée à plat — sa pose penche de
        // quelques millionièmes de radian —, et l'item (une boîte de 0,25) y repose, enfoncé ou au-dessus d'un rien. La
        // normale que rendait le balayage au contact penchait pourtant de 0,1 à 2,4 mrad selon la place de l'item : le bruit
        // du calcul en simple précision d'un contact face contre face. Un pas de 0,1 bloc le long de la bande l'y enfonçait
        // de plus que le jeu (`CONTACT_SLACK`), et l'arrêtait net ; le portage projetait aussi le pas de la bande sur cette
        // normale, et l'item descendait ou montait d'un dixième de millième par tick.
        let belt = [body(&[BodyCollider {
            translation: Vec3::new(0.0, 0.25, 0.0),
            ..cuboid([1.0, 0.25, 4.0])
        }])];
        let rotation =
            Quat::from_xyzw(-7.303_462e-7, -5.865_933e-8, -2.382_779e-6, 1.0).normalize();
        let poses = [BodyPose {
            position: DVec3::new(352.5, -58.000_015_258_789_06, 8.5),
            rotation,
        }];
        let up = rotation * Vec3::Y;
        let top = -58.000_015_258_789_06 + 0.5;
        // Le pas exact d'une passe rouge (PC fixe, 2026-12-18, tick 65 de l'essai) : la bande renversée mène l'item vers
        // +z, le long de la face ; sa boîte est à 2·10⁻⁶ bloc au-dessus. Le balayage rendait un contact à la fraction 0,
        // de normale plate, quatre fois de suite : la glissade ne pouvait rien en retrancher, et l'item ne bougeait plus.
        let arret = sweep_box(
            &belt,
            &poses,
            DVec3::new(
                352.373_834_996_846_14,
                -57.500_013_192_902_89,
                9.077_756_413_620_524,
            ),
            DVec3::new(
                352.623_834_996_846_14,
                -57.250_013_192_902_89,
                9.327_756_413_620_524,
            ),
            Vec3::new(-4.573_326e-9, 1.139_284_6e-7, 0.1),
        );
        assert!(arret.is_none(), "le pas de la passe rouge : {arret:?}");
        let mut worst: f32 = 0.0;
        let mut stopped = Vec::new();
        for step in 0..=160 {
            let z = 7.0 + f64::from(step) * 0.0173;
            for gap in [-3.0e-5, -1.2e-5, -2.0e-6, 0.0, 2.0e-6, 1.0e-5, 6.0e-5] {
                let y = top + gap;
                let min = DVec3::new(352.374_992_2, y, z - 0.125);
                let max = DVec3::new(352.624_992_2, y + 0.25, z + 0.125);
                // Posé ou retombant : le contact sous l'item a la normale de la face, à plat.
                if let Some(hit) = sweep_box(&belt, &poses, min, max, Vec3::new(0.0, -0.16, 0.0)) {
                    worst = worst.max(hit.normal.angle_between(up));
                }
                if let Some(inside) = penetration(&belt, &poses, min, max) {
                    worst = worst.max(inside.normal.angle_between(up));
                }
                // Mené le long de la bande, dans un sens puis dans l'autre : rien ne l'arrête.
                for along in [0.1_f32, -0.1] {
                    if let Some(hit) =
                        sweep_box(&belt, &poses, min, max, Vec3::new(0.0, 0.0, along))
                    {
                        stopped.push((z, gap, along, hit.fraction, hit.normal));
                    }
                }
            }
        }
        assert!(
            worst < 1.0e-5 && stopped.is_empty(),
            "la normale de la face plate penche jusqu'à {worst} rad ; {} pas arrêtés, dont {:?}",
            stopped.len(),
            stopped.first()
        );
    }

    #[test]
    fn t_adr178_une_rampe_tournee_a_une_normale_inclinee() {
        // Un plateau tourné de 30° autour de z : sa face du dessus penche, la normale avec elle.
        let platform = [body(&[cuboid([3.0, 0.25, 2.0])])];
        let tilt = Quat::from_rotation_z(30f32.to_radians());
        let poses = [BodyPose {
            position: DVec3::new(0.0, 0.0, 0.0),
            rotation: tilt,
        }];
        let (min, max) = player(0.0, 3.0, 0.0);
        let hit = sweep_box(&platform, &poses, min, max, Vec3::new(0.0, -4.0, 0.0)).expect("rampe");
        let attendu = tilt * Vec3::Y;
        assert!(
            (hit.normal - attendu).length() < 1e-3,
            "{:?} / {:?}",
            hit.normal,
            attendu
        );
        assert!(hit.fraction > 0.0 && hit.fraction < 1.0);
    }

    #[test]
    fn t_adr178_loin_de_l_origine_la_precision_tient() {
        // À 2 000 000 blocs de l'origine, un plateau et un joueur posés au millimètre : le contact y est
        // où il serait près de l'origine (le calcul est fait autour de la boîte).
        let platform = [body(&[cuboid([2.0, 0.25, 2.0])])];
        let x = 2_000_000.0;
        let poses = [at(x, 9.75, -x)];
        let (min, max) = player(x, 12.0, -x);
        let hit =
            sweep_box(&platform, &poses, min, max, Vec3::new(0.0, -3.0, 0.0)).expect("contact");
        assert!((hit.fraction - 2.0 / 3.0).abs() < 1e-4, "{}", hit.fraction);
    }

    #[test]
    fn t_adr178_un_collider_decale_dans_son_corps_est_pose_avec_lui() {
        let mut shifted = cuboid([0.5, 0.5, 0.5]);
        shifted.translation = Vec3::new(3.0, 0.0, 0.0);
        let platform = [body(&[shifted])];
        // Le corps est à l'origine ; son collider est à x = 3.
        let poses = [at(0.0, 0.0, 0.0)];
        let (min, max) = player(3.0, 4.0, 0.0);
        let hit = sweep_box(&platform, &poses, min, max, Vec3::new(0.0, -6.0, 0.0))
            .expect("collider décalé");
        assert!(
            (hit.fraction - (4.0 - 0.5) / 6.0).abs() < 1e-3,
            "{}",
            hit.fraction
        );
        // Un corps tourné d'un demi-tour autour de y porte son collider à x = -3.
        let tourne = [BodyPose {
            position: DVec3::ZERO,
            rotation: Quat::from_rotation_y(std::f32::consts::PI),
        }];
        assert!(sweep_box(&platform, &tourne, min, max, Vec3::new(0.0, -6.0, 0.0)).is_none());
        let (min, max) = player(-3.0, 4.0, 0.0);
        assert!(sweep_box(&platform, &tourne, min, max, Vec3::new(0.0, -6.0, 0.0)).is_some());
    }

    #[test]
    fn t_adr178_une_enveloppe_convexe_et_un_compose_se_balaient() {
        let hull = BodyCollider {
            shape: Shape::ConvexHull {
                points: vec![
                    [-1.0, 0.0, -1.0],
                    [1.0, 0.0, -1.0],
                    [1.0, 0.0, 1.0],
                    [-1.0, 0.0, 1.0],
                    [0.0, 1.0, 0.0],
                ],
            },
            density: 1000.0,
            material: crate::body::ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        };
        let prepared = [body(&[hull])];
        assert_eq!(prepared[0].len(), 1);
        let poses = [at(0.0, 0.0, 0.0)];
        let (min, max) = player(0.0, 4.0, 0.0);
        let hit =
            sweep_box(&prepared, &poses, min, max, Vec3::new(0.0, -5.0, 0.0)).expect("pyramide");
        // La pointe est à y = 1.
        assert!(
            hit.fraction > 0.55 && hit.fraction < 0.65,
            "{}",
            hit.fraction
        );
    }

    #[test]
    fn t_adr178_la_penetration_dit_par_ou_sortir_et_de_combien() {
        let platform = [body(&[cuboid([2.0, 0.25, 2.0])])];
        let poses = [at(0.0, 0.0, 0.0)];
        // Dessus du plateau à y = 0,25 ; les pieds à 0,05 : enfoncé de 0,2.
        let (min, max) = player(0.0, 0.05, 0.0);
        let inside = penetration(&platform, &poses, min, max).expect("enfoncée");
        assert!((inside.depth - 0.2).abs() < 1e-3, "{}", inside.depth);
        assert!(
            (inside.normal - Vec3::Y).length() < 1e-3,
            "{:?}",
            inside.normal
        );
        let (min, max) = player(0.0, 1.0, 0.0);
        assert!(penetration(&platform, &poses, min, max).is_none());
    }

    #[test]
    fn t_adr178_un_corps_sans_collider_valide_ne_heurte_rien() {
        let degenerate = BodyCollider {
            shape: Shape::ConvexHull {
                points: vec![[0.0; 3]; 4],
            },
            density: 1000.0,
            material: crate::body::ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        };
        let prepared = [body(&[degenerate])];
        assert!(prepared[0].is_empty());
        let poses = [at(0.0, 0.0, 0.0)];
        let (min, max) = player(0.0, 5.0, 0.0);
        assert!(sweep_box(&prepared, &poses, min, max, Vec3::new(0.0, -9.0, 0.0)).is_none());
    }

    #[test]
    fn t_adr191_le_contact_dit_le_collider_du_corps_par_son_rang_d_origine() {
        // Un collider invalide en tête, écarté : les rangs restent ceux de la definition, ceux qui
        // nomment le node porteur (ADR-158 D2).
        let degenerate = BodyCollider {
            shape: Shape::ConvexHull {
                points: vec![[0.0; 3]; 4],
            },
            density: 1000.0,
            material: crate::body::ContactMaterial::default(),
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        };
        let mut far = cuboid([0.5, 0.5, 0.5]);
        far.translation = Vec3::new(5.0, 0.0, 0.0);
        let bodies = [
            body(&[cuboid([0.1, 0.1, 0.1])]),
            body(&[degenerate, cuboid([0.5, 0.5, 0.5]), far]),
        ];
        let poses = [at(-20.0, 0.0, 0.0), at(0.0, 0.0, 0.0)];
        let (min, max) = player(5.0, 4.0, 0.0);
        let hit = sweep_box(&bodies, &poses, min, max, Vec3::new(0.0, -6.0, 0.0)).expect("loin");
        assert_eq!((hit.body, hit.collider), (1, 2));
        let (min, max) = player(0.0, 0.2, 0.0);
        let inside = penetration(&bodies, &poses, min, max).expect("dedans");
        assert_eq!((inside.body, inside.collider), (1, 1));
    }
}
