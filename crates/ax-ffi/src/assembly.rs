//! Les corps et les joints d'une assembly (ADR-151 D2, D7), tels que sa definition compilée les
//! tient (ADR-156 D2).
//!
//! [`prepare`] range chaque collider de l'asset dans le corps de son node, posé dans le repère de ce
//! corps : la chaîne des transformations des nodes est composée depuis la racine de l'asset, échelle
//! uniforme comprise (R-120). Chaque joint reçoit ses repères dans ses deux corps, pris à la pose de
//! repos de l'asset. Rien n'est créé ici : la compilation d'une definition en garde le résultat, et
//! `CREATE_ASSEMBLY` le reprend tel quel, avec l'état restauré que [`read_restored`] lit.

use ax_anim::{AnimError, Animator, ClipLibrary, TICKS_PER_SECOND};
use ax_asset::a3d::decode_animations;
use ax_asset::validate::validate_animations;
use ax_math::{Quat, Vec3};
use ax_model::dm::animation::AnimCommand;
use ax_model::dm::commands::{
    AssemblyBodyEntry, CreateAssembly, RestoredBody, RestoredJoint, MAX_ASSEMBLY_BODIES,
};
use ax_model::dm::definition::SummaryNode;
use ax_model::dm::geometry::Transform;
use ax_model::dm::joints::{joint_axis_mode, joint_flags, joint_kind, JointDesc};
use ax_model::dm::physics::ColliderDesc;
use ax_model::dm::scene::{NodeDesc, NONE_U32};
use ax_physics::{
    AssemblyBody, AssemblyJoint, AxisMode, BodyCollider, BodyKind, BreakThresholds,
    CollisionGroups, ContactMaterial, Jam, JointKind, JointMotor, JointSpec, Shape,
};

/// L'état restauré d'une assembly (ADR-153 D3), lu après l'en-tête de `CREATE_ASSEMBLY` : un état
/// par corps de sa definition compilée, puis un par joint, et rien après. `None` au premier écart —
/// payload tronqué ou prolongé, valeur non finie, rotation nulle, désalignement négatif : l'assembly
/// est abandonnée entière, jamais formée à moitié.
pub(crate) fn read_restored(payload: &[u8], bodies: usize, joints: usize) -> Option<Restored> {
    let at = CreateAssembly::RESTORED_OFFSET;
    let joints_at = at + bodies * RestoredBody::BYTES;
    if payload.len() != joints_at + joints * RestoredJoint::BYTES {
        return None;
    }
    let bodies = (0..bodies)
        .map(|index| RestoredBody::read_le(&payload[at + index * RestoredBody::BYTES..]))
        .collect::<Option<Vec<_>>>()?;
    let joints = (0..joints)
        .map(|index| RestoredJoint::read_le(&payload[joints_at + index * RestoredJoint::BYTES..]))
        .collect::<Option<Vec<_>>>()?;
    Some(Restored { bodies, joints })
}

/// Ce qu'une assembly tire de ses corps, de ses joints et de son asset, avant toute pose monde.
/// `CREATE_ASSEMBLY` le calcule à chaque apparition ; la compilation d'une definition, une fois
/// (ADR-156 D2).
#[derive(Debug)]
pub(crate) struct Prepared {
    /// Les corps, le corps racine d'abord, chacun avec ses colliders dans son repère.
    pub bodies: Vec<AssemblyBody>,
    /// Les joints, dans l'ordre de la definition, leurs repères dans ceux de leurs corps.
    pub joints: Vec<AssemblyJoint>,
    /// Les groupes de collision communs à tous les colliders (R-980).
    pub groups: CollisionGroups,
    /// Ce que le serveur fait de l'animation de l'asset.
    pub animation: AnimationVerdict,
    /// Chaque node de l'asset : son parent, son corps, sa pose de repos dans ce corps (ADR-158 D3).
    pub anatomy: Vec<SummaryNode>,
    /// Pour chaque corps, le node porteur de chacun de ses colliders, dans son ordre (ADR-158 D2).
    pub carriers: Vec<Vec<u32>>,
}

/// Range les colliders de l'asset en corps, pose les joints et juge l'animation serveur.
///
/// # Errors
///
/// Ce qui empêche l'assembly de se former : groupes discordants, hiérarchie fautive, corps sans
/// collider, collider porté par deux nodes, échelle non uniforme, joint incohérent. Une section
/// `ANIM` illisible ou refusée n'en est pas : l'assembly n'est simplement pas animée côté serveur,
/// comme le rendu garde un asset au repos.
#[allow(clippy::too_many_arguments)]
#[cfg(test)]
pub(crate) fn prepare(
    entries: &[AssemblyBodyEntry],
    descs: &[JointDesc],
    jam_points: &[[f32; 2]],
    nodes: &[NodeDesc],
    colliders: &[ColliderDesc],
    points: &[[f32; 3]],
    children: &[ColliderDesc],
    anim: Option<&[u8]>,
) -> Result<Prepared, &'static str> {
    prepare_driven(
        entries,
        descs,
        jam_points,
        nodes,
        colliders,
        points,
        children,
        anim,
        &[],
    )
}

/// [`prepare`], et les joints dont une animation mène le moteur (R-932, ADR-242 D8) : le serveur joue alors l'animation même
/// si aucun collider ne dépend d'un node animé, et un node de ces joints peut être animé sans que la physique perde la main.
///
/// # Errors
///
/// Voir [`prepare`].
#[allow(clippy::too_many_arguments)]
pub(crate) fn prepare_driven(
    entries: &[AssemblyBodyEntry],
    descs: &[JointDesc],
    jam_points: &[[f32; 2]],
    nodes: &[NodeDesc],
    colliders: &[ColliderDesc],
    points: &[[f32; 3]],
    children: &[ColliderDesc],
    anim: Option<&[u8]>,
    drives: &[JointDrive],
) -> Result<Prepared, &'static str> {
    if entries.is_empty() || entries.len() > MAX_ASSEMBLY_BODIES {
        return Err("de 1 à 64 corps (R-190)");
    }
    let groups = body_groups(colliders).ok_or(
        "aucun collider, ou des groupes de collision qui diffèrent d'un collider à l'autre",
    )?;
    let skeleton = Skeleton::new(entries, nodes).ok_or(
        "hiérarchie de l'asset : un parent suit son enfant, ou une racine de corps hors de la \
         table ou sur une chaîne d'échelle non uniforme",
    )?;
    let (bodies, placement) = layout(&skeleton, entries, nodes, colliders, points, children)
        .ok_or(
            "un corps sans collider, un collider porté par deux nodes, une forme illisible ou une \
             échelle non uniforme sur la chaîne d'un collider",
        )?;
    let animation = anim.map_or(AnimationVerdict::Still, |bytes| {
        ServerAnimation::judge(
            bytes, nodes, &skeleton, entries, colliders, &placement, drives,
        )
    });
    let joints = descs
        .iter()
        .enumerate()
        .map(|(index, desc)| assembly_joint(&skeleton, entries, jam_points, index, desc))
        .collect::<Option<Vec<_>>>()
        .ok_or("un joint incohérent avec son type ou avec les corps de l'assembly")?;
    let anatomy = skeleton.anatomy(nodes);
    let mut carriers: Vec<Vec<u32>> = bodies
        .iter()
        .map(|body| vec![NONE_U32; body.colliders.len()])
        .collect();
    for place in &placement {
        if let Some(node) = place.node {
            carriers[place.body][place.index] = u32::try_from(node).unwrap_or(NONE_U32);
        }
    }
    Ok(Prepared {
        bodies,
        joints,
        groups,
        animation,
        anatomy,
        carriers,
    })
}

/// Ce que le serveur fait de l'animation d'une assembly (R-1430, ADR-155 ; ADR-156 D2).
#[derive(Debug)]
pub(crate) enum AnimationVerdict {
    /// Un collider dépend d'un node animé : le serveur joue l'animation.
    Played(Box<ServerAnimation>),
    /// Rien à jouer : section illisible ou refusée par C-22 (R-540), ou aucun collider qui
    /// dépende d'un node animé (T-360).
    Still,
    /// La racine du corps de ce rang est elle-même animée : la physique l'emporte, et le serveur
    /// ne joue rien (R-930).
    RootAnimated(usize),
    /// Un ancêtre de la racine du corps de ce rang est animé : un node physique sous un node animé
    /// (R-931, `E-7002`).
    UnderAnimated(usize),
}

/// L'état restauré d'une assembly (ADR-153 D3) : un état par corps, dans l'ordre des corps, puis
/// un par joint, dans l'ordre de la definition.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Restored {
    /// Pose et vitesses de chaque corps.
    pub bodies: Vec<RestoredBody>,
    /// État de chaque joint.
    pub joints: Vec<RestoredJoint>,
}

/// Pose d'un node dans le repère de l'asset : translation, rotation et échelle uniforme.
#[derive(Debug, Clone, Copy, PartialEq)]
struct NodePose {
    translation: Vec3,
    rotation: Quat,
    scale: f32,
}

impl NodePose {
    const ROOT: Self = Self {
        translation: Vec3::ZERO,
        rotation: Quat::IDENTITY,
        scale: 1.0,
    };

    /// Cette pose suivie d'une transformation locale ; `None` si l'échelle locale n'est pas
    /// uniforme et positive (R-120), ou si le résultat n'est pas fini.
    fn then(self, local: &Transform) -> Option<Self> {
        let scale = uniform_scale(local)?;
        let pose = Self {
            translation: self.translation
                + self.rotation * (Vec3::from_array(local.translation) * self.scale),
            rotation: (self.rotation * Quat::from_array(local.rotation)).normalize(),
            scale: self.scale * scale,
        };
        (pose.translation.is_finite() && pose.rotation.is_finite() && pose.scale.is_finite())
            .then_some(pose)
    }

    /// Un point et une rotation de l'asset, exprimés dans ce repère, sans son échelle.
    fn local(&self, point: Vec3, rotation: Quat) -> (Vec3, Quat) {
        let inverse = self.rotation.inverse();
        (
            inverse * (point - self.translation),
            (inverse * rotation).normalize(),
        )
    }
}

/// L'échelle d'une transformation si elle est uniforme et positive.
fn uniform_scale(local: &Transform) -> Option<f32> {
    let scale = local.scale[0];
    (local.has_uniform_scale() && scale > 0.0).then_some(scale)
}

/// Les nodes d'une assembly à la pose de repos, et ses corps (ADR-151 D2).
///
/// Chaque node appartient au corps dont la racine est son plus proche ancêtre, ou lui-même ;
/// un node qu'aucune racine ne réclame appartient au corps racine. Le repère du corps racine
/// est celui de l'asset ; celui d'un autre corps est la pose de son node racine, sans son
/// échelle.
struct Skeleton {
    /// Poses dans l'asset, parent avant enfant (C-22) ; `None` pour une chaîne qu'une échelle
    /// non uniforme rompt — elle ne peut porter ni collider, ni racine de corps, ni joint.
    poses: Vec<Option<NodePose>>,
    /// Le rang du corps de chaque node.
    owner: Vec<usize>,
    /// Le repère de chaque corps dans l'asset.
    frames: Vec<NodePose>,
}

impl Skeleton {
    /// Chaque node, son parent, son corps et sa pose de repos dans le repère de ce corps, sans son
    /// échelle : ce que Java compose avec la pose du corps pour poser un siège (ADR-158 D3). Un node
    /// sur une chaîne rompue n'a ni corps ni pose.
    fn anatomy(&self, nodes: &[NodeDesc]) -> Vec<SummaryNode> {
        nodes
            .iter()
            .zip(&self.poses)
            .zip(&self.owner)
            .map(|((node, pose), owner)| {
                let parent = if node.is_root() {
                    NONE_U32
                } else {
                    node.parent
                };
                match pose {
                    Some(pose) => {
                        let (translation, rotation) =
                            self.frames[*owner].local(pose.translation, pose.rotation);
                        SummaryNode {
                            parent,
                            body: u32::try_from(*owner).unwrap_or(NONE_U32),
                            translation: translation.to_array(),
                            rotation: rotation.to_array(),
                        }
                    }
                    None => SummaryNode {
                        parent,
                        body: NONE_U32,
                        translation: [0.0; 3],
                        rotation: [0.0, 0.0, 0.0, 1.0],
                    },
                }
            })
            .collect()
    }

    /// Pose un collider dans le repère de son corps par la pose de son node composée avec la sienne, sa forme mise à l'échelle de
    /// cette chaîne ; sans node, il va au corps racine tel quel. `None` sur une chaîne rompue, ou pour une forme qu'un corps
    /// dynamique ne porte pas (INV-13).
    fn place(
        &self,
        node: Option<usize>,
        collider: &ColliderDesc,
        points: &[[f32; 3]],
        children: &[ColliderDesc],
    ) -> Option<PlacedShape> {
        let shape = Shape::from_collider_shape(&collider.shape, points, children).ok()?;
        let local_scale = uniform_scale(&collider.local)?;
        let local_translation = Vec3::from_array(collider.local.translation);
        let local_rotation = Quat::from_array(collider.local.rotation);
        let (body, translation, rotation, scale) = match node {
            None => (0, local_translation, local_rotation, local_scale),
            Some(node) => {
                let pose = (*self.poses.get(node)?)?;
                let in_asset = pose.translation + pose.rotation * (local_translation * pose.scale);
                let body = self.owner[node];
                let (translation, rotation) =
                    self.frames[body].local(in_asset, pose.rotation * local_rotation);
                (body, translation, rotation, pose.scale * local_scale)
            }
        };
        #[allow(clippy::float_cmp)] // une échelle exactement unitaire laisse la forme telle quelle
        let shape = if scale == 1.0 {
            shape
        } else {
            shape.scaled(scale)
        };
        Some(PlacedShape {
            body,
            translation,
            rotation,
            shape,
        })
    }

    /// `None` si un parent suit son enfant, ou si une racine de corps est hors de la table ou
    /// sur une chaîne rompue.
    fn new(entries: &[AssemblyBodyEntry], nodes: &[NodeDesc]) -> Option<Self> {
        let mut poses: Vec<Option<NodePose>> = Vec::with_capacity(nodes.len());
        for (index, node) in nodes.iter().enumerate() {
            let parent = if node.is_root() {
                Some(NodePose::ROOT)
            } else {
                let parent = node.parent as usize;
                if parent >= index {
                    return None;
                }
                poses[parent]
            };
            poses.push(parent.and_then(|pose| pose.then(&node.local)));
        }

        // Deux corps au même node racine : le second n'aurait aucun collider, et `layout` le
        // refuse.
        let roots: Vec<u32> = entries.iter().map(|entry| entry.root_node).collect();
        if roots[1..].iter().any(|root| *root as usize >= nodes.len()) {
            return None;
        }
        let mut owner = vec![0usize; nodes.len()];
        for (index, node) in nodes.iter().enumerate() {
            owner[index] = match roots.iter().position(|root| *root as usize == index) {
                Some(rank) => rank,
                None if node.is_root() => 0,
                None => owner[node.parent as usize],
            };
        }
        let mut frames = vec![NodePose::ROOT; roots.len()];
        for (rank, root) in roots.iter().enumerate().skip(1) {
            frames[rank] = poses[*root as usize]?;
        }
        Some(Self {
            poses,
            owner,
            frames,
        })
    }
}

/// Un collider posé dans le repère de son corps.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct PlacedShape {
    /// Le rang de son corps.
    pub body: usize,
    /// Sa position dans ce corps.
    pub translation: Vec3,
    /// Son orientation dans ce corps.
    pub rotation: Quat,
    /// Sa forme, à l'échelle.
    pub shape: Shape,
}

/// Pose des colliders de rechange (R-1275) comme [`layout`] pose les autres, sans les donner à un corps : `spares` dit, pour chacun,
/// son node et son rang dans `colliders`. `None` pour un collider qui ne se pose pas.
pub(crate) fn place_spares(
    entries: &[AssemblyBodyEntry],
    nodes: &[NodeDesc],
    colliders: &[ColliderDesc],
    points: &[[f32; 3]],
    children: &[ColliderDesc],
    spares: impl Iterator<Item = (u32, u32)>,
) -> Vec<Option<PlacedShape>> {
    let skeleton = Skeleton::new(entries, nodes);
    spares
        .map(|(node, collider)| {
            let desc = colliders.get(collider as usize)?;
            skeleton
                .as_ref()?
                .place(Some(node as usize), desc, points, children)
        })
        .collect()
}

/// Range les colliders en corps (ADR-151 D2). Un collider de node est posé dans le repère de
/// son corps par la pose de son node composée avec la sienne, sa forme mise à l'échelle de
/// cette chaîne ; un collider qu'aucun node ne porte (le collider de l'asset entier) va au
/// corps racine tel quel.
///
/// Rend aussi, pour chaque collider, son corps, son rang dans ce corps et son node porteur : ce
/// qu'il faut pour le reposer quand ce node s'anime (ADR-155).
fn layout(
    skeleton: &Skeleton,
    entries: &[AssemblyBodyEntry],
    nodes: &[NodeDesc],
    colliders: &[ColliderDesc],
    points: &[[f32; 3]],
    children: &[ColliderDesc],
) -> Option<(Vec<AssemblyBody>, Vec<Placement>)> {
    // Le node porteur de chaque collider, au plus un.
    let mut carrier: Vec<Option<usize>> = vec![None; colliders.len()];
    for (index, node) in nodes.iter().enumerate() {
        if node.collider == NONE_U32 {
            continue;
        }
        let slot = carrier.get_mut(node.collider as usize)?;
        if slot.replace(index).is_some() {
            return None;
        }
    }

    let mut placed: Vec<Vec<BodyCollider>> = vec![Vec::new(); entries.len()];
    let mut placement = Vec::with_capacity(colliders.len());
    for (index, collider) in colliders.iter().enumerate() {
        let PlacedShape {
            body: rank,
            translation,
            rotation,
            shape,
        } = skeleton.place(carrier[index], collider, points, children)?;
        placement.push(Placement {
            body: rank,
            index: placed[rank].len(),
            node: carrier[index],
        });
        placed[rank].push(BodyCollider {
            shape,
            density: collider.density,
            // L'index `collider.material` (DM-06), que le pilote résout par la table DM-07 de
            // la session (ADR-149) — à la création, puis à chaque table reçue.
            material: ContactMaterial::unresolved(collider.material),
            translation,
            rotation,
        });
    }
    if placed.iter().any(Vec::is_empty) {
        return None;
    }

    Some((
        entries
            .iter()
            .zip(&skeleton.frames)
            .zip(placed)
            .map(|((entry, frame), colliders)| AssemblyBody {
                node: entry.root_node,
                translation: frame.translation,
                rotation: frame.rotation,
                kind: match entry.desc.body_type {
                    0 => BodyKind::Static,
                    1 => BodyKind::Kinematic,
                    _ => BodyKind::Dynamic,
                },
                colliders,
                desc: entry.desc,
            })
            .collect(),
        placement,
    ))
}

/// Où un collider a été rangé : son corps, son rang dans ce corps, son node porteur.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Placement {
    body: usize,
    index: usize,
    node: Option<usize>,
}

/// Un collider porté par un node animé : il suit sa pose dans son corps.
#[derive(Debug, Clone, PartialEq)]
struct Dependent {
    body: usize,
    index: usize,
    node: usize,
    /// Sa pose dans son node, celle de `ColliderDesc.local` sans l'échelle, que la forme a
    /// déjà reçue à la création.
    translation: Vec3,
    rotation: Quat,
}

/// Un joint dont une animation mène le moteur (R-932) : le node du second corps, dont la pose animée donne la cible du servo.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct JointDrive {
    /// Le rang du joint dans la definition.
    pub joint: u16,
    /// Le node racine du corps que le joint mène.
    pub node: usize,
    /// Le joint est prismatique : sa coordonnée est un glissement, en blocs ; sinon un angle, en radians.
    pub prismatic: bool,
    /// Son axe, dans le repère du node.
    pub axis: Vec3,
    /// La force maximale du servo, que la definition déclare.
    pub max_force: f32,
}

impl JointDrive {
    /// La coordonnée du joint que la pose animée du node demande, par rapport à sa pose de repos : l'angle de torsion autour de
    /// l'axe, ramené à ]−π, π], ou le glissement le long de l'axe.
    pub(crate) fn target(&self, rest: &Transform, pose: &Transform) -> f32 {
        let turn = Quat::from_array(rest.rotation).normalize();
        if self.prismatic {
            let slide = Vec3::from_array(pose.translation) - Vec3::from_array(rest.translation);
            return slide.dot(turn * self.axis);
        }
        let relative = (turn.inverse() * Quat::from_array(pose.rotation).normalize()).normalize();
        let about = Vec3::new(relative.x, relative.y, relative.z).dot(self.axis);
        let angle = 2.0 * about.atan2(relative.w);
        let tau = std::f32::consts::TAU;
        if angle > std::f32::consts::PI {
            angle - tau
        } else if angle <= -std::f32::consts::PI {
            angle + tau
        } else {
            angle
        }
    }
}

/// L'animation qu'un serveur joue pour une assembly (R-1430, ADR-155) : seulement quand un collider
/// dépend d'un node animé. Elle tient ses couches, la pose de repos de ses nodes et ses colliders
/// dépendants ; à chaque échantillonnage (étape 2), elle rend la pose de chacun dans son corps.
///
/// L'échelle d'un node animé ne change pas la forme d'un collider, posée une fois à la création ;
/// une échelle animée non uniforme laisse le collider à sa pose précédente (R-120).
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct ServerAnimation {
    clips: ClipLibrary,
    animator: Animator,
    rest: Vec<Transform>,
    parents: Vec<Option<usize>>,
    pose: Vec<Transform>,
    poses: Vec<Option<NodePose>>,
    dependents: Vec<Dependent>,
    frames: Vec<NodePose>,
    /// Les colliders sont à la pose que l'animateur au repos leur donne : rien à refaire tant
    /// qu'il le reste.
    settled: bool,
    /// Les joints dont l'animation mène le moteur (R-932).
    drives: Vec<JointDrive>,
}

impl ServerAnimation {
    /// Le verdict de l'animation serveur : [`AnimationVerdict::Still`] si la section est illisible ou
    /// refusée par C-22 (R-540), ou si aucun collider ne dépend d'un node animé — le serveur
    /// n'échantillonne alors rien (R-1430, T-360) ; [`AnimationVerdict::UnderAnimated`] si un ancêtre de la
    /// racine d'un corps secondaire est animé (R-931) ; [`AnimationVerdict::RootAnimated`] si cette racine
    /// l'est elle-même, la physique l'emportant (R-930).
    fn judge(
        bytes: &[u8],
        nodes: &[NodeDesc],
        skeleton: &Skeleton,
        entries: &[AssemblyBodyEntry],
        colliders: &[ColliderDesc],
        placement: &[Placement],
        drives: &[JointDrive],
    ) -> AnimationVerdict {
        let Ok(table) = decode_animations(bytes) else {
            return AnimationVerdict::Still;
        };
        if !validate_animations(nodes, &table.animations, &table.tracks, &table.keys).is_valid() {
            return AnimationVerdict::Still;
        }
        let Ok(clips) = ClipLibrary::new(
            table.animations,
            table.names,
            table.tracks,
            table.keys,
            nodes.len(),
        ) else {
            return AnimationVerdict::Still;
        };
        let animated = clips.animated_nodes(nodes.len());
        let parents: Vec<Option<usize>> = nodes
            .iter()
            .map(|node| (!node.is_root()).then_some(node.parent as usize))
            .collect();
        // Un ancêtre animé l'emporte sur une racine animée : c'est un refus, l'autre un
        // avertissement.
        let mut root_animated = None;
        for (rank, entry) in entries.iter().enumerate().skip(1) {
            let root = entry.root_node as usize;
            let mut node = parents[root];
            while let Some(index) = node {
                if animated[index] {
                    return AnimationVerdict::UnderAnimated(rank);
                }
                node = parents[index];
            }
            // R-932 : la racine qu'un joint mène est animée pour de bon ; son moteur, et non sa transform, suit le clip.
            let driven = drives.iter().any(|drive| drive.node == root);
            if animated[root] && root_animated.is_none() && !driven {
                root_animated = Some(rank);
            }
        }
        if let Some(rank) = root_animated {
            return AnimationVerdict::RootAnimated(rank);
        }
        let mut dependents = Vec::new();
        for (collider, place) in colliders.iter().zip(placement) {
            let Some(carrier) = place.node else {
                continue;
            };
            let stop = (place.body > 0).then(|| entries[place.body].root_node as usize);
            let mut node = Some(carrier);
            let mut moves = false;
            while let Some(index) = node {
                if Some(index) == stop {
                    break;
                }
                if animated[index] {
                    moves = true;
                    break;
                }
                node = parents[index];
            }
            if moves {
                dependents.push(Dependent {
                    body: place.body,
                    index: place.index,
                    node: carrier,
                    translation: Vec3::from_array(collider.local.translation),
                    rotation: Quat::from_array(collider.local.rotation),
                });
            }
        }
        if dependents.is_empty() && drives.is_empty() {
            return AnimationVerdict::Still;
        }
        let rest: Vec<Transform> = nodes.iter().map(|node| node.local).collect();
        AnimationVerdict::Played(Box::new(Self {
            clips,
            animator: Animator::new(nodes.len()),
            pose: rest.clone(),
            poses: vec![None; nodes.len()],
            rest,
            parents,
            dependents,
            frames: skeleton.frames.clone(),
            settled: true,
            drives: drives.to_vec(),
        }))
    }

    /// Applique une commande ; une commande refusée ne change rien.
    pub(crate) fn apply(&mut self, command: &AnimCommand, mask: &[u32]) -> Result<(), AnimError> {
        self.animator.apply(&self.clips, command, mask)
    }

    /// Échantillonne au tick `tick` et ajoute à `out` la pose de chaque collider dépendant dans
    /// son corps : `(corps, rang, translation, rotation)`. Faux, sans rien ajouter, si l'animateur
    /// est au repos et que les colliders y sont déjà.
    pub(crate) fn sample(
        &mut self,
        tick: f64,
        out: &mut Vec<(usize, usize, Vec3, Quat)>,
        targets: &mut Vec<(u16, f32, f32)>,
    ) -> bool {
        let idle = self.animator.is_idle();
        if idle && self.settled {
            return false;
        }
        self.settled = idle;
        self.animator.evaluate(
            &self.clips,
            &self.rest,
            tick / TICKS_PER_SECOND,
            &mut self.pose,
        );
        for index in 0..self.pose.len() {
            let parent = match self.parents[index] {
                None => Some(NodePose::ROOT),
                Some(parent) => self.poses[parent],
            };
            self.poses[index] = parent.and_then(|pose| pose.then(&self.pose[index]));
        }
        // R-932 : tant qu'une animation joue, le moteur de chaque joint mené vise sa pose. Elle finie, il garde la dernière : la
        // physique reprend la main (18.5).
        if !idle {
            for drive in &self.drives {
                targets.push((
                    drive.joint,
                    drive.target(&self.rest[drive.node], &self.pose[drive.node]),
                    drive.max_force,
                ));
            }
        }
        for dependent in &self.dependents {
            let Some(pose) = self.poses[dependent.node] else {
                continue;
            };
            let in_asset = pose.translation + pose.rotation * (dependent.translation * pose.scale);
            let (translation, rotation) =
                self.frames[dependent.body].local(in_asset, pose.rotation * dependent.rotation);
            out.push((dependent.body, dependent.index, translation, rotation));
        }
        true
    }
}

/// Le joint de rang `index` (ADR-151 D3, D4) : cohérent avec son type et avec les corps de
/// l'assembly, ses repères dans ses deux corps pris à la pose de repos. `anchor` et `axis` sont
/// dans le repère de `b_node` ; l'axe X des deux repères est `axis`, ou celui de `b_node` sans
/// axe. `None` pour un joint incohérent.
fn assembly_joint(
    skeleton: &Skeleton,
    entries: &[AssemblyBodyEntry],
    jam_points: &[[f32; 2]],
    index: usize,
    desc: &JointDesc,
) -> Option<AssemblyJoint> {
    if !coherent(desc, entries, jam_points) {
        return None;
    }
    let (body_a, body_b) = (usize::from(desc.body_a), usize::from(desc.body_b));
    let node = (*skeleton.poses.get(desc.b_node as usize)?)?;
    let anchor = node.translation + node.rotation * (Vec3::from_array(desc.anchor) * node.scale);
    let axis = Vec3::from_array(desc.axis);
    let turn = if axis.length_squared() > f32::EPSILON {
        Quat::from_rotation_arc(Vec3::X, axis.normalize())
    } else {
        Quat::IDENTITY
    };
    let rotation = (node.rotation * turn).normalize();
    let frame_a = skeleton.frames[body_a].local(anchor, rotation);
    let frame_b = skeleton.frames[body_b].local(anchor, rotation);
    Some(AssemblyJoint {
        index: u16::try_from(index).ok()?,
        body_a,
        body_b,
        spec: spec(desc, frame_a, frame_b, jam_points),
    })
}

/// Un joint cohérent (ADR-151 D3, D7) : deux corps distincts de l'assembly, `b_node` racine du
/// second ; limites et moteur sur un axe libre seulement (`revolute`, `prismatic`), friction
/// sur un type qui laisse bouger, modes d'axes sur `generic` seulement, une longueur pour
/// `rope` ; un grippage sur des limites déclarées, sa courbe dans l'annexe, d'abscisses
/// positives strictement croissantes et de fractions dans [0, 1].
fn coherent(desc: &JointDesc, entries: &[AssemblyBodyEntry], jam_points: &[[f32; 2]]) -> bool {
    let (a, b) = (usize::from(desc.body_a), usize::from(desc.body_b));
    if a == b || a >= entries.len() || b >= entries.len() || entries[b].root_node != desc.b_node {
        return false;
    }
    let free_axis = matches!(desc.kind, joint_kind::REVOLUTE | joint_kind::PRISMATIC);
    let moving = free_axis || matches!(desc.kind, joint_kind::SPHERICAL | joint_kind::GENERIC);
    let on_free_axis =
        joint_flags::LIMITS | joint_flags::MOTOR_VELOCITY | joint_flags::MOTOR_POSITION;
    if (!free_axis && desc.flags & on_free_axis != 0)
        || (!moving && desc.flags & joint_flags::FRICTION != 0)
        || (desc.kind != joint_kind::GENERIC
            && desc
                .axes
                .iter()
                .any(|mode| *mode != joint_axis_mode::LOCKED))
        || (desc.kind == joint_kind::ROPE && desc.max_length <= 0.0)
    {
        return false;
    }
    if desc.flags & joint_flags::JAM == 0 {
        return desc.jam_count == 0;
    }
    let first = desc.jam_first as usize;
    let Some(curve) = first
        .checked_add(desc.jam_count as usize)
        .and_then(|end| jam_points.get(first..end))
    else {
        return false;
    };
    desc.flags & joint_flags::LIMITS != 0
        && !curve.is_empty()
        && curve
            .iter()
            .all(|[x, f]| x.is_finite() && *x >= 0.0 && (0.0..=1.0).contains(f))
        && curve.windows(2).all(|pair| pair[0][0] < pair[1][0])
}

/// Le joint de rapier d'un `JointDesc` cohérent : ses repères, ses réglages déclarés — son
/// grippage pris dans l'annexe `jam_points` —, et rien de ce qu'il ne déclare pas (ADR-109).
fn spec(
    desc: &JointDesc,
    frame_a: (Vec3, Quat),
    frame_b: (Vec3, Quat),
    jam_points: &[[f32; 2]],
) -> JointSpec {
    let declared = |flag: u8| desc.flags & flag != 0;
    let motor = if declared(joint_flags::MOTOR_VELOCITY) {
        Some(JointMotor::Velocity {
            speed: desc.motor_speed,
            max_force: desc.motor_max_force,
        })
    } else if declared(joint_flags::MOTOR_POSITION) {
        Some(JointMotor::Position {
            target: desc.motor_target,
            speed: desc.motor_speed,
            stiffness: desc.motor_stiffness,
            damping: desc.motor_damping,
            max_force: desc.motor_max_force,
        })
    } else {
        None
    };
    let mut axes = [AxisMode::Locked; 6];
    for ((mode, axis), limits) in axes.iter_mut().zip(desc.axes).zip(desc.axis_limits) {
        *mode = match axis {
            joint_axis_mode::FREE => AxisMode::Free,
            joint_axis_mode::LIMITED => AxisMode::Limited(limits),
            _ => AxisMode::Locked,
        };
    }
    JointSpec {
        kind: match desc.kind {
            joint_kind::FIXED => JointKind::Fixed,
            joint_kind::REVOLUTE => JointKind::Revolute,
            joint_kind::PRISMATIC => JointKind::Prismatic,
            joint_kind::SPHERICAL => JointKind::Spherical,
            joint_kind::GENERIC => JointKind::Generic,
            joint_kind::ROPE => JointKind::Rope,
            _ => JointKind::Spring,
        },
        frame_a,
        frame_b,
        limits: declared(joint_flags::LIMITS).then_some(desc.limits),
        motor,
        friction: declared(joint_flags::FRICTION).then_some(desc.friction),
        breaking: BreakThresholds {
            force: desc.break_force,
            torque: desc.break_torque,
            energy: desc.break_energy,
        },
        axes,
        max_length: desc.max_length,
        rest_length: desc.rest_length,
        stiffness: desc.stiffness,
        damping: desc.damping,
        collide: declared(joint_flags::COLLIDE),
        jam: declared(joint_flags::JAM).then(|| {
            let first = desc.jam_first as usize;
            Jam {
                curve: jam_points[first..first + desc.jam_count as usize].to_vec(),
                friction: desc.jam_friction,
            }
        }),
    }
}

/// Les groupes de collision d'une assembly (R-980) : appartenance et filtre communs à tous
/// ses colliders, `None` s'ils diffèrent d'un collider à l'autre ou s'il n'y en a aucun.
fn body_groups(colliders: &[ColliderDesc]) -> Option<CollisionGroups> {
    let first = colliders.first()?;
    colliders
        .iter()
        .all(|c| c.group == first.group && c.mask == first.mask)
        .then(|| CollisionGroups::from_masks(first.group, first.mask))
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_model::dm::commands::{create_assembly_payload, restored_joint_flags};
    use ax_model::dm::geometry::WorldTransform;
    use ax_model::dm::handle::Handle;
    use ax_model::dm::physics::{BodyDesc, ColliderShape};
    use ax_model::dm::scene::{name_hash, NONE_U16, NO_PARENT};

    fn node(name: &str, parent: u32, local: Transform, collider: u32) -> NodeDesc {
        NodeDesc {
            name_hash: name_hash(name),
            parent,
            local,
            flags: 0,
            mesh: NONE_U32,
            collider,
            bone: NONE_U32,
            part: NONE_U16,
            region: NONE_U16,
            lod_mask: u8::MAX,
            state: 0,
            mesh_count: 0,
        }
    }

    fn boite(translation: [f32; 3]) -> ColliderDesc {
        ColliderDesc {
            shape: ColliderShape::Box {
                half_extents: [0.5; 3],
            },
            local: Transform {
                translation,
                ..Transform::identity()
            },
            material: NONE_U16,
            _pad: 0,
            group: u32::MAX,
            mask: u32::MAX,
            flags: 0,
            density: 1000.0,
            damage_zone: NONE_U16,
            part: NONE_U16,
            region: NONE_U16,
            _pad2: 0,
            hull_points_offset: 0,
            hull_points_count: 0,
        }
    }

    fn entree(root_node: u32) -> AssemblyBodyEntry {
        AssemblyBodyEntry {
            desc: BodyDesc::undeclared(2),
            root_node,
        }
    }

    /// Une racine, et un enfant décalé de (2, 0, 0), tourné d'un quart de tour autour de Y et
    /// d'échelle 2, qui porte une boîte décalée de (0, 0, 1) dans son repère.
    fn racine_et_porte() -> (Vec<NodeDesc>, Vec<ColliderDesc>) {
        let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
        let porte = Transform {
            translation: [2.0, 0.0, 0.0],
            rotation: quart.to_array(),
            scale: [2.0; 3],
        };
        (
            vec![
                node("racine", NO_PARENT, Transform::identity(), NONE_U32),
                node("porte", 0, porte, 0),
            ],
            vec![boite([0.0, 0.0, 1.0])],
        )
    }

    /// Les corps de `entries`, rangés sans section `PHYS` annexe.
    fn ranger(
        entries: &[AssemblyBodyEntry],
        nodes: &[NodeDesc],
        colliders: &[ColliderDesc],
    ) -> Option<Vec<AssemblyBody>> {
        let skeleton = Skeleton::new(entries, nodes)?;
        layout(&skeleton, entries, nodes, colliders, &[], &[]).map(|(bodies, _)| bodies)
    }

    fn proche(a: Vec3, b: Vec3) -> bool {
        (a - b).length() < 1e-5
    }

    #[test]
    fn un_collider_de_node_est_pose_par_la_chaine_de_son_node() {
        // Un seul corps : la boîte, à (0, 0, 1) dans la porte, est en (2, 0, 0) + quart de
        // tour de (0, 0, 2) = (4, 0, 0) dans l'asset, deux fois plus grande.
        let (nodes, colliders) = racine_et_porte();
        let bodies = ranger(&[entree(0)], &nodes, &colliders).unwrap();
        let collider = &bodies[0].colliders[0];
        assert!(
            proche(collider.translation, Vec3::new(4.0, 0.0, 0.0)),
            "{collider:?}"
        );
        assert_eq!(
            collider.shape,
            Shape::Cuboid {
                half_extents: [1.0; 3]
            }
        );
    }

    #[test]
    fn un_corps_a_son_node_racine_y_pose_ses_colliders_dans_son_repere() {
        // La porte devient un corps : son repère est sa pose sans échelle ; la boîte y est à
        // (0, 0, 2), sans rotation, toujours deux fois plus grande.
        let (mut nodes, mut colliders) = racine_et_porte();
        nodes[0].collider = 1;
        colliders.push(boite([0.0; 3]));
        let bodies = ranger(&[entree(0), entree(1)], &nodes, &colliders).unwrap();

        assert_eq!(bodies[0].colliders.len(), 1, "la racine garde le sien");
        assert!(proche(bodies[1].translation, Vec3::new(2.0, 0.0, 0.0)));
        let collider = &bodies[1].colliders[0];
        assert!(
            proche(collider.translation, Vec3::new(0.0, 0.0, 2.0)),
            "{collider:?}"
        );
        assert!(collider.rotation.angle_between(Quat::IDENTITY) < 1e-5);
        assert_eq!(bodies[1].node, 1);
    }

    #[test]
    fn l_echelle_d_un_parent_s_applique_a_la_position_de_son_enfant() {
        // La racine est d'échelle 3 : l'enfant, décalé de (1, 0, 0), est en (3, 0, 0), et sa
        // boîte trois fois plus grande.
        let mut racine = Transform::identity();
        racine.scale = [3.0; 3];
        let mut enfant = Transform::identity();
        enfant.translation = [1.0, 0.0, 0.0];
        let nodes = vec![
            node("racine", NO_PARENT, racine, NONE_U32),
            node("enfant", 0, enfant, 0),
        ];
        let bodies = ranger(&[entree(0)], &nodes, &[boite([0.0; 3])]).unwrap();
        let collider = &bodies[0].colliders[0];
        assert!(
            proche(collider.translation, Vec3::new(3.0, 0.0, 0.0)),
            "{collider:?}"
        );
        assert_eq!(
            collider.shape,
            Shape::Cuboid {
                half_extents: [1.5; 3]
            }
        );
    }

    #[test]
    fn un_collider_qu_aucun_node_ne_porte_va_au_corps_racine_tel_quel() {
        let nodes = vec![node("racine", NO_PARENT, Transform::identity(), NONE_U32)];
        let bodies = ranger(&[entree(0)], &nodes, &[boite([3.0, 0.0, 0.0])]).unwrap();
        assert_eq!(bodies[0].colliders[0].translation, Vec3::new(3.0, 0.0, 0.0));
    }

    #[test]
    fn un_collider_qu_aucun_node_ne_porte_va_au_corps_racine_meme_a_plusieurs_corps() {
        let (mut nodes, mut colliders) = racine_et_porte();
        nodes[0].collider = 1;
        colliders.push(boite([0.0; 3]));
        colliders.push(boite([5.0, 0.0, 0.0]));
        let bodies = ranger(&[entree(0), entree(1)], &nodes, &colliders).unwrap();
        assert_eq!(
            bodies[0].colliders.len(),
            2,
            "le sien et celui de l'asset entier"
        );
        assert_eq!(bodies[0].colliders[1].translation, Vec3::new(5.0, 0.0, 0.0));
        assert_eq!(bodies[1].colliders.len(), 1);
    }

    #[test]
    fn un_collider_porte_par_deux_nodes_est_refuse() {
        let (mut nodes, colliders) = racine_et_porte();
        nodes[0].collider = 0;
        assert!(ranger(&[entree(0)], &nodes, &colliders).is_none());
    }

    #[test]
    fn une_echelle_non_uniforme_sur_la_chaine_d_un_collider_est_refusee() {
        // R-120 : le parent est étiré, l'enfant porteur ne l'est pas — la chaîne l'est.
        let (mut nodes, colliders) = racine_et_porte();
        nodes[0].local.scale = [1.0, 2.0, 1.0];
        assert!(ranger(&[entree(0)], &nodes, &colliders).is_none());
    }

    #[test]
    fn un_corps_sans_collider_est_refuse() {
        let (nodes, colliders) = racine_et_porte();
        assert!(ranger(&[entree(0), entree(1)], &nodes, &colliders).is_none());
    }

    #[test]
    fn prepare_refuse_une_assembly_sans_corps_ou_de_plus_de_64_sans_paniquer() {
        let (nodes, colliders) = racine_et_porte();
        let preparer = |entries: &[AssemblyBodyEntry]| {
            prepare(entries, &[], &[], &nodes, &colliders, &[], &[], None).map(|_| ())
        };
        assert!(preparer(&[]).is_err());
        assert!(preparer(&vec![entree(0); MAX_ASSEMBLY_BODIES + 1]).is_err());
        assert!(preparer(&[entree(0)]).is_ok());
    }

    #[test]
    fn un_parent_apres_son_enfant_est_refuse() {
        let (mut nodes, colliders) = racine_et_porte();
        nodes.swap(0, 1);
        nodes[0].parent = 1;
        nodes[1].parent = NO_PARENT;
        assert!(ranger(&[entree(1)], &nodes, &colliders).is_none());
    }

    #[test]
    fn deux_corps_au_meme_node_racine_sont_refuses() {
        let (mut nodes, mut colliders) = racine_et_porte();
        nodes[0].collider = 1;
        colliders.push(boite([0.0; 3]));
        let entries = [entree(0), entree(1), entree(1)];
        assert!(ranger(&entries, &nodes, &colliders).is_none());
    }

    /// La racine et la porte, la racine portant aussi une boîte : de quoi former deux corps.
    fn racine_et_porte_pleines() -> (Vec<NodeDesc>, Vec<ColliderDesc>) {
        let (mut nodes, mut colliders) = racine_et_porte();
        nodes[0].collider = 1;
        colliders.push(boite([0.0; 3]));
        (nodes, colliders)
    }

    /// Les corps `entries` de la racine et de la porte, avec `joints` et les points de grippage `jam`.
    fn preparer(
        entries: &[AssemblyBodyEntry],
        joints: &[JointDesc],
        jam: &[[f32; 2]],
    ) -> Option<Prepared> {
        let (nodes, colliders) = racine_et_porte_pleines();
        prepare(entries, joints, jam, &nodes, &colliders, &[], &[], None).ok()
    }

    /// Une charnière entre la racine et la porte : ancrée en (0, 0, 1) dans la porte, autour de
    /// son axe X, avec limites et friction, sans grippage.
    fn charniere() -> JointDesc {
        JointDesc {
            kind: joint_kind::REVOLUTE,
            flags: joint_flags::LIMITS | joint_flags::FRICTION,
            body_a: 0,
            body_b: 1,
            axes: [joint_axis_mode::LOCKED; 6],
            b_node: 1,
            anchor: [0.0, 0.0, 1.0],
            axis: [1.0, 0.0, 0.0],
            limits: [-0.5, 1.5],
            motor_speed: 0.0,
            motor_target: 0.0,
            motor_stiffness: 0.0,
            motor_damping: 0.0,
            motor_max_force: f32::INFINITY,
            friction: 4.0,
            break_force: 8000.0,
            break_torque: f32::INFINITY,
            break_energy: f32::INFINITY,
            jam_friction: 0.0,
            jam_first: 0,
            jam_count: 0,
            axis_limits: [[0.0; 2]; 6],
            max_length: 0.0,
            rest_length: 0.0,
            stiffness: 0.0,
            damping: 0.0,
        }
    }

    fn proche_q(a: Quat, b: Quat) -> bool {
        a.angle_between(b) < 1e-5
    }

    #[test]
    fn un_joint_recoit_ses_reperes_dans_ses_deux_corps_a_la_pose_de_repos() {
        // La porte est en (2, 0, 0), d'un quart de tour autour de Y, d'échelle 2 : l'ancrage
        // (0, 0, 1) de son repère est en (2, 0, 0) + (2, 0, 0) = (4, 0, 0) dans l'asset, donc
        // dans le corps racine ; dans le corps de la porte, sans son échelle, en (0, 0, 2).
        let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
        let corps = [entree(0), entree(1)];
        let request = preparer(&corps, &[charniere()], &[]).unwrap();
        let joint = &request.joints[0];
        assert_eq!((joint.index, joint.body_a, joint.body_b), (0, 0, 1));
        let (anchor_a, rotation_a) = joint.spec.frame_a;
        let (anchor_b, rotation_b) = joint.spec.frame_b;
        assert!(proche(anchor_a, Vec3::new(4.0, 0.0, 0.0)), "{anchor_a}");
        assert!(proche_q(rotation_a, quart), "{rotation_a}");
        assert!(proche(anchor_b, Vec3::new(0.0, 0.0, 2.0)), "{anchor_b}");
        assert!(proche_q(rotation_b, Quat::IDENTITY), "{rotation_b}");
        assert_eq!(joint.spec.kind, JointKind::Revolute);
        assert_eq!(joint.spec.limits, Some([-0.5, 1.5]));
        assert_eq!(joint.spec.friction, Some(4.0));
        assert_eq!(joint.spec.motor, None);
        assert_eq!(joint.spec.breaking.force, 8000.0);
    }

    #[test]
    fn l_axe_d_un_joint_devient_l_axe_x_de_ses_reperes() {
        // Un axe Y dans la porte : le repère du joint tourne X vers Y, puis suit la porte.
        let mut joint = charniere();
        joint.axis = [0.0, 1.0, 0.0];
        let corps = [entree(0), entree(1)];
        let request = preparer(&corps, &[joint], &[]).unwrap();
        let (_, rotation_b) = request.joints[0].spec.frame_b;
        assert!(proche(rotation_b * Vec3::X, Vec3::Y), "{rotation_b}");
        let (_, rotation_a) = request.joints[0].spec.frame_a;
        let quart = Quat::from_rotation_y(core::f32::consts::FRAC_PI_2);
        assert!(
            proche(rotation_a * Vec3::X, quart * Vec3::Y),
            "{rotation_a}"
        );
    }

    #[test]
    fn un_moteur_declare_devient_celui_du_joint() {
        let mut vitesse = charniere();
        vitesse.flags |= joint_flags::MOTOR_VELOCITY;
        vitesse.motor_speed = 2.0;
        vitesse.motor_max_force = 300.0;
        let mut servo = charniere();
        servo.flags |= joint_flags::MOTOR_POSITION;
        servo.motor_target = 1.2;
        servo.motor_stiffness = 50.0;
        servo.motor_damping = 5.0;
        let corps = [entree(0), entree(1)];
        let lu = |joint: JointDesc| {
            preparer(&corps, &[joint], &[]).unwrap().joints[0]
                .spec
                .motor
        };
        assert_eq!(
            lu(vitesse),
            Some(JointMotor::Velocity {
                speed: 2.0,
                max_force: 300.0
            })
        );
        assert_eq!(
            lu(servo),
            Some(JointMotor::Position {
                target: 1.2,
                speed: 0.0,
                stiffness: 50.0,
                damping: 5.0,
                max_force: f32::INFINITY
            })
        );
    }

    #[test]
    fn un_joint_incoherent_abandonne_l_assembly() {
        let corps = [entree(0), entree(1)];
        let refuse = |change: fn(&mut JointDesc), jam: &[[f32; 2]]| {
            let mut joint = charniere();
            change(&mut joint);
            preparer(&corps, &[joint], jam).is_none()
        };
        assert!(!refuse(|_| {}, &[]), "la charnière est cohérente");
        assert!(
            refuse(|j| j.body_a = 1, &[]),
            "deux bouts sur un même corps"
        );
        assert!(refuse(|j| j.body_b = 2, &[]), "un corps hors de l'assembly");
        assert!(
            refuse(|j| j.b_node = 0, &[]),
            "b_node n'est pas la racine du second corps"
        );
        assert!(
            refuse(|j| j.kind = joint_kind::FIXED, &[]),
            "limites sur un fixed"
        );
        assert!(
            refuse(
                |j| {
                    j.kind = joint_kind::SPHERICAL;
                    j.flags = joint_flags::MOTOR_VELOCITY;
                },
                &[]
            ),
            "moteur sur un spherical"
        );
        assert!(
            refuse(
                |j| {
                    j.kind = joint_kind::FIXED;
                    j.flags = joint_flags::FRICTION;
                },
                &[]
            ),
            "friction sur un fixed"
        );
        assert!(
            refuse(|j| j.axes[0] = joint_axis_mode::FREE, &[]),
            "modes d'axes hors generic"
        );
        assert!(
            refuse(
                |j| {
                    j.kind = joint_kind::ROPE;
                    j.flags = 0;
                },
                &[]
            ),
            "corde sans longueur"
        );
        assert!(
            refuse(|j| j.jam_count = 1, &[[0.0, 1.0]]),
            "courbe sans grippage"
        );
        assert!(refuse(|j| j.b_node = 9, &[]), "b_node hors de la table");
    }

    #[test]
    fn la_courbe_de_grippage_est_lue_et_jugee_dans_l_annexe() {
        let corps = [entree(0), entree(1)];
        let avec = |flags: u8, first: u32, count: u32, jam: &[[f32; 2]]| {
            let mut joint = charniere();
            joint.flags = flags | joint_flags::JAM;
            joint.jam_first = first;
            joint.jam_count = count;
            preparer(&corps, &[joint], jam).is_some()
        };
        let courbe = [[9.0, 9.0], [0.0, 1.0], [0.05, 0.5], [0.12, 0.0]];
        assert!(
            avec(joint_flags::LIMITS, 1, 3, &courbe),
            "une courbe dans l'annexe"
        );
        assert!(!avec(0, 1, 3, &courbe), "un grippage sans limites");
        assert!(
            !avec(joint_flags::LIMITS, 2, 3, &courbe),
            "hors de l'annexe"
        );
        assert!(!avec(joint_flags::LIMITS, 1, 0, &courbe), "une courbe vide");
        let decroissante = [[0.1, 1.0], [0.05, 0.0]];
        assert!(
            !avec(joint_flags::LIMITS, 0, 2, &decroissante),
            "abscisses décroissantes"
        );
        let egales = [[0.1, 1.0], [0.1, 0.0]];
        assert!(
            !avec(joint_flags::LIMITS, 0, 2, &egales),
            "abscisses égales"
        );
        let fraction = [[0.0, 1.5]];
        assert!(
            !avec(joint_flags::LIMITS, 0, 1, &fraction),
            "fraction au-delà de 1"
        );
        let negative = [[-0.1, 1.0]];
        assert!(
            !avec(joint_flags::LIMITS, 0, 1, &negative),
            "abscisse négative"
        );
    }

    #[test]
    fn deux_corps_se_forment_sur_la_racine_et_la_porte() {
        let prepared = preparer(&[entree(0), entree(1)], &[], &[]).unwrap();
        assert_eq!(prepared.bodies.len(), 2);
        assert_eq!(prepared.bodies[1].node, 1);
    }

    #[test]
    fn plusieurs_corps_exigent_la_hierarchie_un_seul_s_en_passe() {
        let (_, colliders) = racine_et_porte_pleines();
        let sans_nodes = |entries: &[AssemblyBodyEntry]| {
            prepare(entries, &[], &[], &[], &colliders, &[], &[], None).is_ok()
        };
        assert!(
            !sans_nodes(&[entree(0), entree(1)]),
            "un second corps sans node racine"
        );
        assert!(
            sans_nodes(&[entree(0)]),
            "un seul corps : ses colliders tels quels"
        );
    }

    #[test]
    fn le_grippage_declare_part_avec_le_joint() {
        let mut joint = charniere();
        joint.flags |= joint_flags::JAM;
        joint.jam_first = 1;
        joint.jam_count = 2;
        joint.jam_friction = 60.0;
        let annexe = [[9.0, 0.0], [0.05, 0.5], [0.12, 0.0]];
        let corps = [entree(0), entree(1)];
        let request = preparer(&corps, &[joint], &annexe).unwrap();
        assert_eq!(
            request.joints[0].spec.jam,
            Some(Jam {
                curve: vec![[0.05, 0.5], [0.12, 0.0]],
                friction: 60.0
            })
        );
        let sans = preparer(&corps, &[charniere()], &[]).unwrap();
        assert_eq!(sans.joints[0].spec.jam, None);
    }

    fn en_tete() -> CreateAssembly {
        CreateAssembly {
            handle: Handle::new(7, 1),
            dimension: 0,
            spawn: WorldTransform {
                position: [0.0, 64.0, 0.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            definition: 42,
            flags: 0,
            _pad: [0; 7],
        }
    }

    /// Le payload d'une création de la racine et de la porte, et l'état restauré `restored`.
    fn payload_restaure(restored: &[RestoredBody], joints: &[RestoredJoint]) -> Vec<u8> {
        create_assembly_payload(&en_tete(), Some((restored, joints)))
    }

    fn etats() -> (Vec<RestoredBody>, Vec<RestoredJoint>) {
        (
            vec![
                RestoredBody {
                    position: [10.25, 70.5, -3.125],
                    rotation: [0.0, 0.247_403_96, 0.0, 0.968_912_4],
                    lin_vel: [3.0, 0.0, 0.0],
                    ang_vel: [0.0, 0.25, 0.0],
                },
                RestoredBody {
                    position: [12.0, 70.5, -4.0],
                    rotation: [0.0, 0.0, 0.0, 1.0],
                    lin_vel: [3.0, 0.5, 0.0],
                    ang_vel: [0.0, 0.0, 0.0],
                },
            ],
            vec![RestoredJoint {
                flags: restored_joint_flags::BROKEN,
                misalignment: 0.0,
            }],
        )
    }

    #[test]
    fn adr153_d3_l_etat_restaure_suit_l_en_tete() {
        let (corps, joints) = etats();
        let payload = payload_restaure(&corps, &joints);
        assert_eq!(
            read_restored(&payload, 2, 1),
            Some(Restored {
                bodies: corps,
                joints
            })
        );
        // Un état par corps et par joint de la definition compilée, ni plus ni moins.
        assert_eq!(read_restored(&payload, 1, 1), None, "un corps de moins");
        assert_eq!(read_restored(&payload, 2, 2), None, "un joint de plus");
    }

    #[test]
    fn adr153_d3_un_etat_restaure_fautif_fait_refuser_l_assembly() {
        let (mut corps, joints) = etats();
        corps[1].lin_vel[0] = f32::NAN;
        assert!(
            read_restored(&payload_restaure(&corps, &joints), 2, 1).is_none(),
            "vitesse non finie"
        );
        let (mut corps, joints) = etats();
        corps[0].rotation = [0.0; 4];
        assert!(
            read_restored(&payload_restaure(&corps, &joints), 2, 1).is_none(),
            "rotation nulle"
        );
        let (corps, mut joints) = etats();
        joints[0].misalignment = -0.5;
        assert!(
            read_restored(&payload_restaure(&corps, &joints), 2, 1).is_none(),
            "désalignement négatif"
        );
        // Le drapeau sans la section : rien à lire.
        let seul = create_assembly_payload(&en_tete(), None);
        assert!(read_restored(&seul, 2, 1).is_none(), "drapeau sans section");
    }

    /// T-1492 — la cible qu'une animation donne au servo d'un joint est la coordonnée du joint : l'angle de torsion de son node
    /// autour de l'axe, ramené à ]−π, π], ou le glissement le long de l'axe, l'un et l'autre dans le repère de repos (R-932).
    #[test]
    fn t1492_la_cible_du_servo_est_la_coordonnee_du_joint() {
        let drive = |prismatic, axis: Vec3| JointDrive {
            joint: 3,
            node: 1,
            prismatic,
            axis,
            max_force: 50.0,
        };
        let rest = Transform::identity();
        let turned = |q: Quat| Transform {
            rotation: q.to_array(),
            ..Transform::identity()
        };
        let hinge = drive(false, Vec3::Y);
        assert!((hinge.target(&rest, &turned(Quat::from_rotation_y(0.7))) - 0.7).abs() < 1e-5);
        assert!((hinge.target(&rest, &turned(Quat::from_rotation_y(-1.2))) + 1.2).abs() < 1e-5);
        let wrapped = hinge.target(&rest, &turned(Quat::from_rotation_y(3.5)));
        assert!(
            (wrapped - (3.5 - std::f32::consts::TAU)).abs() < 1e-4,
            "{wrapped}"
        );
        let below = hinge.target(&rest, &turned(Quat::from_rotation_y(-3.5)));
        assert!(
            (below - (std::f32::consts::TAU - 3.5)).abs() < 1e-4,
            "{below}"
        );
        assert!(
            hinge
                .target(&rest, &turned(Quat::from_rotation_x(0.9)))
                .abs()
                < 1e-5,
            "une torsion autour d'un autre axe n'est pas celle du joint"
        );
        assert_eq!(
            hinge.target(&rest, &rest),
            0.0,
            "au repos, la cible est zéro"
        );
        // Un repos tourné : la coordonnée se compte depuis lui.
        let tilted = turned(Quat::from_rotation_z(0.5));
        let pose = turned(Quat::from_rotation_z(0.5) * Quat::from_rotation_y(0.7));
        assert!((hinge.target(&tilted, &pose) - 0.7).abs() < 1e-5);
        // Un repos tourné autour de l'axe même : la coordonnée est l'écart au repos, non l'angle de la pose.
        let spun = turned(Quat::from_rotation_y(0.5));
        let after = turned(Quat::from_rotation_y(1.2));
        assert!((hinge.target(&spun, &after) - 0.7).abs() < 1e-5);

        let slide = drive(true, Vec3::Z);
        let moved = |t: [f32; 3]| Transform {
            translation: t,
            ..Transform::identity()
        };
        let base = moved([0.0, 1.0, 0.0]);
        assert!((slide.target(&base, &moved([0.0, 1.0, 0.8])) - 0.8).abs() < 1e-6);
        assert!(
            slide.target(&base, &moved([0.5, 1.5, 0.0])).abs() < 1e-6,
            "hors de l'axe, rien"
        );
        let sideways = Transform {
            rotation: Quat::from_rotation_y(std::f32::consts::FRAC_PI_2).to_array(),
            translation: [0.0, 1.0, 0.0],
            ..Transform::identity()
        };
        assert!(
            (slide.target(&sideways, &moved([0.8, 1.0, 0.0])) - 0.8).abs() < 1e-5,
            "l'axe est celui du repère de repos"
        );
    }
}
