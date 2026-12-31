//! Compilation d'une definition contre son asset (étapes 3 et 4 de C-27, ADR-156 D2).
//!
//! Java remet un [`Definition`] (`DEFN`) : ce que la definition déclare, les noms d'asset en
//! empreintes. La compilation les résout contre l'asset, forme la liste des corps — les déclarés,
//! puis ceux que créent les `b_node` des joints (ADR-151 D2) —, marque les colliders de l'asset —
//! groupes de collision (R-980), matériau de leur part (ADR-149 D2), `REFITTABLE` (R-623) —, puis
//! les range en corps et pose les joints par le pipeline de `CREATE_ASSEMBLY`
//! ([`crate::assembly::prepare_driven`]). Le résultat se calcule une fois, pas à chaque apparition.
//!
//! Une definition qui ne se compile pas est refusée seule (R-580) : `E-7001` pour un nom
//! introuvable ou une assembly qui ne se forme pas, `E-3050` au-delà de 64 corps (R-190), `E-7002`
//! pour une racine de corps sous un node animé (R-931). Une racine elle-même animée n'est qu'un
//! avertissement : la physique l'emporte (R-930).

use ax_asset::a3d::decode_animations;
use ax_math::{Quat, Vec3};
use ax_model::dm::animation::{animation_flags, BoneDesc};
use ax_model::dm::commands::{AssemblyBodyEntry, MAX_ASSEMBLY_BODIES};
use ax_model::dm::definition::{
    definition_flags, part_flags, reference_category, Definition, DefinitionRef, SummaryClip,
    SummaryNode,
};
use ax_model::dm::joints::{joint_flags, joint_kind, JointDesc};
use ax_model::dm::physics::{collider_flags, ColliderDesc, ColliderShape};
use ax_model::dm::scene::{node_flags, NodeDesc, NONE_U16, NONE_U32, NO_PARENT};
use ax_model::dm::variants::ColliderVariant;
use ax_model::dm::vehicle::VehicleDesc;
use ax_physics::{
    AssemblyBody, AssemblyJoint, CollisionGroups, EnvelopeMount, SurfaceMount, ThrusterMount,
    WheelMount,
};

use crate::assembly::{prepare_driven, AnimationVerdict, ServerAnimation};

/// `E-7001` : definition invalide (R-580).
pub(crate) const E_DEFINITION_INVALID: i32 = -7001;

/// `E-3050` : plafond d'assembly dépassé (R-190).
pub(crate) const E_ASSEMBLY_LIMIT: i32 = -3050;

/// `E-7002` : node physique sous un parent animé (R-931).
pub(crate) const E_PHYSICS_UNDER_ANIMATED: i32 = -7002;

/// Index de l'acier générique dans la table des matériaux de la session : celui d'un collider
/// dont la part ne nomme pas de matériau, ou qui n'est d'aucune part (R-1032, ADR-149 D2).
pub(crate) const GENERIC_STEEL: u16 = 0;

/// Ce que la compilation lit de l'asset : ses nodes, ses colliders et leurs annexes, sa section
/// `ANIM` s'il en a une, et ses os.
#[derive(Debug, Clone, Copy)]
pub(crate) struct AssetView<'a> {
    /// Les nodes (DM-03), parent avant enfant.
    pub nodes: &'a [NodeDesc],
    /// Les colliders de la section `PHYS` (DM-06).
    pub colliders: &'a [ColliderDesc],
    /// L'annexe des points d'enveloppe.
    pub points: &'a [[f32; 3]],
    /// L'annexe des enfants de composés.
    pub children: &'a [ColliderDesc],
    /// La section `ANIM`, telle que l'asset la porte.
    pub anim: Option<&'a [u8]>,
    /// Les os de la section `SKEL` (DM-10).
    pub bones: &'a [BoneDesc],
    /// Les régions de déformation de l'asset (ADR-245 D6).
    pub regions: Option<&'a std::sync::Arc<ax_deform::CompiledRegions>>,
}

/// Une definition compilée : ce que `CREATE_ASSEMBLY` reprend tel quel (ADR-156 D4), et ce que le
/// résumé de l'ABI rend à Java.
#[derive(Debug)]
pub(crate) struct CompiledDefinition {
    /// Les corps de l'assembly se touchent entre eux (§10.4).
    pub self_collision: bool,
    /// Masse déclarée de l'assembly (`physics.mass`), en kg ; `0` sans elle. Elle se répartit entre les corps sans
    /// masse déclarée, et elle est la base de la masse réglée par instance, quel que soit leur nombre (ADR-167 D6).
    pub assembly_mass: f32,
    /// Node racine de chaque corps, le corps racine d'abord.
    pub roots: Vec<u32>,
    /// Les corps, chacun avec ses colliders dans son repère.
    pub bodies: Vec<AssemblyBody>,
    /// Les joints, dans l'ordre de la definition.
    pub joints: Vec<AssemblyJoint>,
    /// Les couplages entre joints, dans l'ordre de la definition (ADR-188).
    pub couplings: Vec<ax_physics::AssemblyCoupling>,
    /// Les groupes de collision de l'assembly (R-980).
    pub groups: CollisionGroups,
    /// L'animation que le serveur joue, si un collider dépend d'un node animé (R-1430).
    pub animation: Option<ServerAnimation>,
    /// Les colliders de l'asset, marqués : groupes, matériau, `REFITTABLE`. Les corps en portent déjà les formes.
    #[allow(dead_code)]
    pub colliders: Vec<ColliderDesc>,
    /// Les enfants de composés, marqués comme leur composé.
    #[allow(dead_code)]
    pub children: Vec<ColliderDesc>,
    /// Les avertissements de la compilation (R-930).
    pub warnings: Vec<String>,
    /// Les clips de l'asset, dans l'ordre de sa section `ANIM` : ce que Java joue par leur nom.
    pub clips: Vec<SummaryClip>,
    /// Le node que désigne chaque référence, dans l'ordre de `DEFN` ; [`NONE_U32`] pour un clip ou
    /// un os. Java en tire le node de ses sièges et de ses interactions (ADR-158 D1).
    pub nodes: Vec<u32>,
    /// Chaque node de l'asset : son parent, son corps, sa pose de repos dans ce corps (ADR-158 D3).
    pub anatomy: Vec<SummaryNode>,
    /// Pour chaque corps, le node porteur de chacun de ses colliders (ADR-158 D2).
    pub carriers: Vec<Vec<u32>>,
    /// Le véhicule qu'elle déclare (ADR-159).
    pub vehicle: Option<CompiledVehicle>,
    /// Ses surfaces mobiles, montées sur leurs corps (ADR-216 D5, D6) ; vide sans elles.
    pub moving_surfaces: Vec<ax_physics::MovingSurfaceSpec>,
    /// Ce qu'un choc frappe sur chaque collider de chaque corps (ADR-235 D6).
    pub impact_targets: Vec<Vec<ax_physics::ImpactTarget>>,
    /// Ses régions de déformation, chacune avec sa part et son matériau.
    pub regions: Option<std::sync::Arc<crate::deform::DefinitionRegions>>,
    /// Ses colliders au repos, que la déformation suit (C-45, ADR-238) ; `None` si aucun ne se refait.
    pub rest: Option<std::sync::Arc<ax_refit::RestAssembly>>,
    /// Le dommage que la definition déclare : zones, santé et seuils de chaque part (ADR-236 D6) ; `None` sans lui.
    pub damage: Option<ax_physics::DamageProfile>,
    /// Ce que la tôle emporte, et ce que son déplacement change à la conduite (CAP-124, ADR-242) ; `None` sans la section.
    pub follow: Option<std::sync::Arc<ax_refit::FollowRest>>,
    /// Les colliders de chaque corps, formes construites, pour le balayage d'une boîte (ADR-178 D1) :
    /// bâtis au premier appel, puis gardés avec la definition.
    pub prepared: std::sync::OnceLock<Vec<ax_physics::PreparedBody>>,
}

impl CompiledDefinition {
    /// Les colliders de chaque corps, prêts à servir, dans l'ordre des corps.
    pub(crate) fn prepared_bodies(&self) -> &[ax_physics::PreparedBody] {
        self.prepared.get_or_init(|| {
            self.bodies
                .iter()
                .map(|body| ax_physics::PreparedBody::new(&body.colliders))
                .collect()
        })
    }
}

/// Un véhicule compilé : sa description, et où chaque roue est montée.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct CompiledVehicle {
    /// La section véhicule du `DEFN`.
    pub desc: VehicleDesc,
    /// Le montage de chaque roue, dans l'ordre de `desc.wheels`.
    pub mounts: Vec<WheelMount>,
    /// Le montage de chaque surface portante, dans l'ordre de `desc.surfaces` (12.7).
    pub surfaces: Vec<SurfaceMount>,
    /// Le montage de chaque propulseur, dans l'ordre de `desc.thrusters` (ADR-204 D3).
    pub thrusters: Vec<ThrusterMount>,
    /// Le montage de chaque enveloppe, dans l'ordre de `desc.envelopes` (ADR-214 D7).
    pub envelopes: Vec<EnvelopeMount>,
    /// Ses chenilles, montées sur leur corps, et leur direction (ADR-217, tranche 3).
    pub tracks: Option<(Vec<ax_physics::TrackSpec>, ax_physics::TrackSteering)>,
    /// Le montage de chaque bogie, dans l'ordre de `desc.rail` (ADR-218 D3) : le rang de son corps, la position et la
    /// rotation de son node dans ce corps.
    pub bogies: Vec<(usize, Vec3, Quat)>,
    /// Le montage de chaque patte, dans l'ordre de `desc.legs` (ADR-219 D1, D6) ; vide sans pattes.
    pub legs: Vec<ax_physics::LegMount>,
}

/// Le refus d'une definition.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Refusal {
    /// [`E_DEFINITION_INVALID`], [`E_ASSEMBLY_LIMIT`] ou [`E_PHYSICS_UNDER_ANIMATED`].
    pub code: i32,
    /// Rang de la référence fautive dans `DEFN`, si le refus en désigne une : Java en tire le
    /// chemin JSON et le nom.
    pub reference: Option<u32>,
    /// Ce qui ne va pas.
    pub message: String,
}

impl Refusal {
    fn invalid(reference: Option<u32>, message: impl Into<String>) -> Self {
        Self {
            code: E_DEFINITION_INVALID,
            reference,
            message: message.into(),
        }
    }
}

/// Compile une definition contre son asset.
///
/// # Errors
///
/// [`Refusal`] : un nom introuvable, deux corps au même node, un joint dont les deux bouts tombent
/// sur le même corps, plus de 64 corps, une assembly qui ne se forme pas, une racine de corps sous
/// un node animé.
pub(crate) fn compile(
    definition: &Definition,
    asset: &AssetView<'_>,
) -> Result<CompiledDefinition, Refusal> {
    let clips = clip_table(asset.anim);
    let hashes: Vec<u64> = clips.iter().map(|(hash, _)| *hash).collect();
    let clips: Vec<SummaryClip> = clips.into_iter().map(|(_, clip)| clip).collect();
    let resolved = resolve(&definition.refs, asset, &hashes)?;
    let nodes: Vec<u32> = resolved
        .iter()
        .map(|node| node.unwrap_or(NONE_U32))
        .collect();
    let node_of = |reference: u32| resolved[reference as usize].expect("référence NODE résolue");
    let header = &definition.header;

    // ADR-159 D3 : une roue n'est pas un corps, et ses colliders ne touchent pas le sol.
    check_wheel_roots(definition, &resolved)?;
    // R-1275 : un collider de rechange n'est pas un collider de l'assembly tant que sa part n'a pas l'étape qui l'appelle.
    let spares = spare_colliders(definition, asset, &resolved)?;
    let whole = asset;
    let pruned = prune_colliders(definition, asset, &resolved, &spares);
    let pruned_view = pruned.as_ref().map(|(nodes, colliders, _)| AssetView {
        nodes,
        colliders,
        ..*asset
    });
    let asset = pruned_view.as_ref().unwrap_or(asset);
    let removed = pruned.as_ref().map_or(0, |(_, _, removed)| *removed);

    // ADR-151 D2 : les corps déclarés, chacun à son node racine — la racine de l'asset pour le
    // corps racine qui n'en nomme pas —, puis un corps par `b_node` qui n'est la racine d'aucun.
    // Sans `bodies`, un seul corps à la racine de l'asset ; `DEFN` n'a alors aucun joint.
    if definition.bodies.is_empty() {
        let (colliders, children) = mark(definition, asset, &resolved);
        let entry = AssemblyBodyEntry {
            desc: header.physics,
            root_node: 0,
        };
        return finish(
            definition,
            asset,
            vec![entry],
            &[None],
            &[],
            header.assembly_mass,
            (colliders, children),
            (clips, nodes),
            (whole, &spares),
        )
        .and_then(|compiled| with_vehicle(definition, compiled, &resolved, removed))
        .and_then(|compiled| with_moving_surfaces(definition, compiled, &resolved))
        .map(|compiled| with_follow(definition, compiled, &resolved, asset));
    }
    let mut roots: Vec<u32> = Vec::with_capacity(definition.bodies.len());
    // La référence qui nomme le node racine de chaque corps, pour désigner un refus.
    let mut origins: Vec<Option<u32>> = Vec::with_capacity(definition.bodies.len());
    for (rank, body) in definition.bodies.iter().enumerate() {
        let node = if body.root_node == NONE_U32 {
            0
        } else {
            node_of(body.root_node)
        };
        if roots.contains(&node) {
            return Err(Refusal::invalid(
                (body.root_node != NONE_U32).then_some(body.root_node),
                format!("le corps {rank} a le node racine d'un corps déjà déclaré"),
            ));
        }
        roots.push(node);
        origins.push((body.root_node != NONE_U32).then_some(body.root_node));
    }
    let mut joints: Vec<JointDesc> = Vec::with_capacity(definition.joints.len());
    for joint in &definition.joints {
        let b_node = node_of(joint.b_node);
        let body_b = match roots.iter().position(|root| *root == b_node) {
            Some(rank) => rank,
            None => {
                roots.push(b_node);
                origins.push(Some(joint.b_node));
                roots.len() - 1
            }
        };
        if body_b == usize::from(joint.body_a) {
            return Err(Refusal::invalid(
                Some(joint.b_node),
                "les deux bouts du joint tombent sur le même corps",
            ));
        }
        joints.push(JointDesc {
            b_node,
            body_b: u16::try_from(body_b).unwrap_or(NONE_U16),
            ..*joint
        });
    }
    if roots.len() > MAX_ASSEMBLY_BODIES {
        return Err(Refusal {
            code: E_ASSEMBLY_LIMIT,
            reference: None,
            message: format!(
                "{} corps avec ceux que créent les joints, au plus {MAX_ASSEMBLY_BODIES} (R-190)",
                roots.len()
            ),
        });
    }

    // Un seul corps porte la description entière de l'assembly ; plusieurs se la partagent.
    let entries = if roots.len() == 1 {
        vec![AssemblyBodyEntry {
            desc: header.physics,
            root_node: roots[0],
        }]
    } else {
        roots
            .iter()
            .enumerate()
            .map(|(rank, root)| AssemblyBodyEntry {
                desc: definition
                    .bodies
                    .get(rank)
                    .map_or(header.implicit, |body| body.desc),
                root_node: *root,
            })
            .collect()
    };

    let (colliders, children) = mark(definition, asset, &resolved);
    finish(
        definition,
        asset,
        entries,
        &origins,
        &joints,
        header.assembly_mass,
        (colliders, children),
        (clips, nodes),
        (whole, &spares),
    )
    .and_then(|compiled| with_vehicle(definition, compiled, &resolved, removed))
    .and_then(|compiled| with_moving_surfaces(definition, compiled, &resolved))
    .map(|compiled| with_follow(definition, compiled, &resolved, asset))
}

/// CAP-124, ADR-242 D2 : ce que la tôle emporte. Sans régions dans l'asset, rien ne porte les nodes déclarés : la definition se
/// charge, et la compilation le dit.
fn with_follow(
    definition: &Definition,
    mut compiled: CompiledDefinition,
    resolved: &[Option<u32>],
    asset: &AssetView<'_>,
) -> CompiledDefinition {
    let Some(follow) = &definition.follow else {
        return compiled;
    };
    if follow.nodes.is_empty() {
        return compiled;
    }
    let deforms = definition.header.flags & definition_flags::NO_DEFORMATION == 0;
    let regions = asset.regions.filter(|_| deforms).map(|regions| &**regions);
    if !deforms {
        compiled.warnings.push(
            "deformation.follow : la definition ne se déforme pas (deformation.enabled), rien ne suit la tôle (R-595)".to_string(),
        );
    } else if regions.is_none() {
        compiled.warnings.push(
            "deformation.follow : l'asset ne porte aucune région de déformation, rien ne suit la tôle (CAP-124)".to_string(),
        );
    }
    compiled.follow = Some(crate::refit::follow_rest(
        follow,
        definition.vehicle.as_ref(),
        resolved,
        asset.nodes,
        &compiled.anatomy,
        &compiled.roots,
        regions,
    ));
    compiled
}

/// R-932 : les joints dont une animation mène le moteur. Ils sont revolute ou prismatiques, et le moteur est un servo en
/// position : c'est lui que la cible de l'animation commande.
fn joint_drives(
    definition: &Definition,
    joints: &[JointDesc],
) -> Result<Vec<crate::assembly::JointDrive>, Refusal> {
    let Some(declared) = &definition.joint_drives else {
        return Ok(Vec::new());
    };
    let mut drives = Vec::with_capacity(declared.joints.len());
    for rank in &declared.joints {
        let joint = joints.get(usize::from(*rank)).ok_or_else(|| {
            Refusal::invalid(
                None,
                "un joint mené par une animation n'est pas déclaré (R-932)",
            )
        })?;
        let free = matches!(joint.kind, joint_kind::REVOLUTE | joint_kind::PRISMATIC);
        if !free || joint.flags & joint_flags::MOTOR_POSITION == 0 {
            return Err(Refusal::invalid(
                Some(joint.b_node),
                "un joint mené par une animation est revolute ou prismatique, à moteur servo en position (R-932)",
            ));
        }
        let axis = Vec3::from_array(joint.axis);
        drives.push(crate::assembly::JointDrive {
            joint: *rank,
            node: joint.b_node as usize,
            prismatic: joint.kind == joint_kind::PRISMATIC,
            axis: if axis.length_squared() > f32::EPSILON {
                axis.normalize()
            } else {
                Vec3::X
            },
            max_force: joint.motor_max_force,
        });
    }
    Ok(drives)
}

/// ADR-216 D5 : chaque surface mobile montée sur le corps qui porte son node. Elle entraîne les colliders que ce node
/// porte, lui ou un de ses descendants sur le même corps ; sa vitesse et ses faces sont au repère du node, que la pose de
/// repos tourne dans celui du corps. Un node qu'une échelle non uniforme sépare de son corps, ou qui ne porte aucun
/// collider, est refusé.
fn with_moving_surfaces(
    definition: &Definition,
    mut compiled: CompiledDefinition,
    resolved: &[Option<u32>],
) -> Result<CompiledDefinition, Refusal> {
    let Some(declared) = &definition.moving_surfaces else {
        return Ok(compiled);
    };
    let mut specs = Vec::with_capacity(declared.surfaces.len());
    for surface in &declared.surfaces {
        let node = resolved[surface.node as usize].expect("référence NODE résolue");
        let anatomy = compiled.anatomy[node as usize];
        if anatomy.body == NONE_U32 {
            return Err(Refusal::invalid(
                Some(surface.node),
                "une échelle non uniforme sépare cette surface mobile de son corps",
            ));
        }
        // Le node lui-même, ou un descendant : les parents précèdent leurs enfants dans l'anatomie.
        let descends = |mut at: u32| loop {
            if at == node {
                break true;
            }
            match compiled.anatomy.get(at as usize) {
                Some(entry) if entry.parent != NONE_U32 => at = entry.parent,
                _ => break false,
            }
        };
        let colliders: Vec<usize> = compiled
            .carriers
            .get(anatomy.body as usize)
            .map(|carriers| {
                carriers
                    .iter()
                    .enumerate()
                    .filter(|(_, carrier)| **carrier != NONE_U32 && descends(**carrier))
                    .map(|(rank, _)| rank)
                    .collect()
            })
            .unwrap_or_default();
        if colliders.is_empty() {
            return Err(Refusal::invalid(
                Some(surface.node),
                "ce node de surface mobile ne porte aucun collider de son corps (ADR-216 D5)",
            ));
        }
        specs.push(ax_physics::MovingSurfaceSpec {
            body: anatomy.body as usize,
            colliders,
            rotation: Quat::from_array(anatomy.rotation).normalize(),
            velocity: Vec3::from_array(surface.velocity),
            max_angle: surface.max_angle,
            ground_free: surface.ground_free,
        });
    }
    compiled.moving_surfaces = specs;
    Ok(compiled)
}

/// ADR-159 D3 : le node d'une roue ne peut pas être la racine d'un corps, ni celle de l'asset.
fn check_wheel_roots(definition: &Definition, resolved: &[Option<u32>]) -> Result<(), Refusal> {
    let Some(vehicle) = &definition.vehicle else {
        return Ok(());
    };
    let node_of = |reference: u32| resolved[reference as usize];
    let first_root = definition
        .bodies
        .first()
        .and_then(|body| (body.root_node != NONE_U32).then_some(body.root_node))
        .map_or(Some(0), node_of);
    for wheel in &vehicle.wheels {
        let node = node_of(wheel.node);
        let is_root = node == first_root
            || node == Some(0)
            || definition
                .bodies
                .iter()
                .filter(|body| body.root_node != NONE_U32)
                .any(|body| node_of(body.root_node) == node)
            || definition
                .joints
                .iter()
                .any(|joint| node_of(joint.b_node) == node);
        if is_root {
            return Err(Refusal::invalid(
                Some(wheel.node),
                "une roue est portée par un corps, elle n'en est pas la racine (ADR-159 D3)",
            ));
        }
    }
    Ok(())
}

/// Un collider de rechange de la definition, trouvé dans l'asset (R-1275).
#[derive(Debug, Clone, Copy)]
struct SpareCollider {
    /// La déclaration.
    declared: ColliderVariant,
    /// Le node qu'elle nomme.
    node: u32,
    /// Le collider de ce node.
    collider: u32,
}

/// Les colliders de rechange, chacun au node que la definition nomme. Un node qui n'en porte pas est refusé.
fn spare_colliders(
    definition: &Definition,
    asset: &AssetView<'_>,
    resolved: &[Option<u32>],
) -> Result<Vec<SpareCollider>, Refusal> {
    let entries = definition.variants.iter().flat_map(|own| &own.entries);
    entries
        .map(|declared| {
            let node = resolved[declared.node as usize].expect("référence NODE résolue");
            let collider = asset.nodes[node as usize].collider;
            if collider == NONE_U32 {
                return Err(Refusal::invalid(
                    Some(declared.node),
                    "ce node ne porte pas de collider à prendre en rechange (R-1275)",
                ));
            }
            Ok(SpareCollider {
                declared: *declared,
                node,
                collider,
            })
        })
        .collect()
}

/// Retire les colliders qui ne sont pas à l'assembly : ceux du sous-arbre des roues (ADR-159 D3), qui toucheraient le sol avant
/// l'équilibre du rayon, et ceux de rechange (R-1275). Rend les nodes réindexés, les colliders restants et le nombre de ceux que
/// les roues ont fait retirer ; `None` si rien n'est à retirer.
fn prune_colliders(
    definition: &Definition,
    asset: &AssetView<'_>,
    resolved: &[Option<u32>],
    spares: &[SpareCollider],
) -> Option<(Vec<NodeDesc>, Vec<ColliderDesc>, usize)> {
    // Les parents précèdent leurs enfants : une passe suffit. ADR-217 D2 : les échantillons d'un galet tiennent lieu de
    // ses colliders, comme le rayon d'une roue.
    let mut in_wheel = vec![false; asset.nodes.len()];
    let road_wheels = definition
        .tracks
        .iter()
        .flat_map(|tracks| tracks.tracks.iter())
        .flat_map(|track| track.road_wheels.iter().map(|wheel| wheel.node));
    let wheels = definition.vehicle.iter().flat_map(|own| &own.wheels);
    for reference in wheels.map(|wheel| wheel.node).chain(road_wheels) {
        if let Some(node) = resolved[reference as usize] {
            in_wheel[node as usize] = true;
        }
    }
    for (index, node) in asset.nodes.iter().enumerate() {
        if node.parent != NO_PARENT && in_wheel.get(node.parent as usize) == Some(&true) {
            in_wheel[index] = true;
        }
    }
    let mut dropped = vec![false; asset.colliders.len()];
    for (index, node) in asset.nodes.iter().enumerate() {
        if in_wheel[index] && node.collider != NONE_U32 {
            if let Some(slot) = dropped.get_mut(node.collider as usize) {
                *slot = true;
            }
        }
    }
    let removed = dropped.iter().filter(|gone| **gone).count();
    for spare in spares {
        if let Some(slot) = dropped.get_mut(spare.collider as usize) {
            *slot = true;
        }
    }
    if !dropped.contains(&true) {
        return None;
    }
    // Un collider retiré doit quitter la table : sans node, il irait au corps racine.
    let mut remap = vec![NONE_U32; dropped.len()];
    let mut colliders = Vec::with_capacity(dropped.len());
    for (index, collider) in asset.colliders.iter().enumerate() {
        if !dropped[index] {
            remap[index] = u32::try_from(colliders.len()).unwrap_or(NONE_U32);
            colliders.push(*collider);
        }
    }
    let nodes = asset
        .nodes
        .iter()
        .map(|node| NodeDesc {
            collider: remap
                .get(node.collider as usize)
                .copied()
                .unwrap_or(NONE_U32),
            ..*node
        })
        .collect();
    Some((nodes, colliders, removed))
}

/// Attache à une definition compilée son véhicule : le corps et la position de chaque roue.
fn with_vehicle(
    definition: &Definition,
    mut compiled: CompiledDefinition,
    resolved: &[Option<u32>],
    removed: usize,
) -> Result<CompiledDefinition, Refusal> {
    let Some(desc) = &definition.vehicle else {
        return Ok(compiled);
    };
    let mut mounts = Vec::with_capacity(desc.wheels.len());
    for wheel in &desc.wheels {
        let node = resolved[wheel.node as usize].expect("référence NODE résolue");
        let anatomy = compiled.anatomy[node as usize];
        if anatomy.body == NONE_U32 {
            return Err(Refusal::invalid(
                Some(wheel.node),
                "une échelle non uniforme sépare cette roue de son corps",
            ));
        }
        mounts.push(WheelMount {
            body: anatomy.body as usize,
            center: Vec3::from_array(anatomy.translation),
        });
    }
    // 12.7 : une surface portante s'applique au node qui la porte, de normale son +Y.
    let mut surfaces = Vec::with_capacity(desc.surfaces.len());
    for surface in &desc.surfaces {
        let node = resolved[surface.node as usize].expect("référence NODE résolue");
        let anatomy = compiled.anatomy[node as usize];
        if anatomy.body == NONE_U32 {
            return Err(Refusal::invalid(
                Some(surface.node),
                "une échelle non uniforme sépare cette surface portante de son corps",
            ));
        }
        surfaces.push(SurfaceMount {
            body: anatomy.body as usize,
            point: Vec3::from_array(anatomy.translation),
            normal: Quat::from_array(anatomy.rotation) * Vec3::Y,
            chord: Quat::from_array(anatomy.rotation) * Vec3::NEG_Z,
        });
    }
    // ADR-204 D3 : un propulseur pousse au node qui le porte, le long de son axe dans le repère de ce node, normé.
    let mut thrusters = Vec::with_capacity(desc.thrusters.len());
    for thruster in &desc.thrusters {
        let node = resolved[thruster.node as usize].expect("référence NODE résolue");
        let anatomy = compiled.anatomy[node as usize];
        if anatomy.body == NONE_U32 {
            return Err(Refusal::invalid(
                Some(thruster.node),
                "une échelle non uniforme sépare ce propulseur de son corps",
            ));
        }
        let axis = Quat::from_array(anatomy.rotation) * Vec3::from_array(thruster.axis);
        thrusters.push(ThrusterMount {
            body: anatomy.body as usize,
            point: Vec3::from_array(anatomy.translation),
            axis: axis.normalize(),
        });
    }
    // ADR-214 D7 : une enveloppe porte au node qui la porte.
    let mut envelopes = Vec::with_capacity(desc.envelopes.len());
    for envelope in &desc.envelopes {
        let node = resolved[envelope.node as usize].expect("référence NODE résolue");
        let anatomy = compiled.anatomy[node as usize];
        if anatomy.body == NONE_U32 {
            return Err(Refusal::invalid(
                Some(envelope.node),
                "une échelle non uniforme sépare cette enveloppe de son corps",
            ));
        }
        envelopes.push(EnvelopeMount {
            body: anatomy.body as usize,
            point: Vec3::from_array(anatomy.translation),
        });
    }
    let tracks = match &definition.tracks {
        Some(declared) => Some(track_mounts(declared, &compiled, resolved)?),
        None => None,
    };
    // ADR-218 D3 : un bogie est au node qui le porte, dans le repère de son corps.
    let mut bogies = Vec::new();
    for bogie in desc.rail.iter().flat_map(|rail| &rail.bogies) {
        let node = resolved[bogie.node as usize].expect("référence NODE résolue");
        let anatomy = compiled.anatomy[node as usize];
        if anatomy.body == NONE_U32 {
            return Err(Refusal::invalid(
                Some(bogie.node),
                "une échelle non uniforme sépare ce bogie de son corps",
            ));
        }
        bogies.push((
            anatomy.body as usize,
            Vec3::from_array(anatomy.translation),
            Quat::from_array(anatomy.rotation).normalize(),
        ));
    }
    let legs = leg_mounts(&compiled, desc, resolved)?;
    if removed > 0 {
        compiled.warnings.push(format!(
            "{removed} collider(s) du sous-arbre des roues retiré(s) : le rayon de la roue en tient \
             lieu (ADR-159 D3)"
        ));
    }
    if let Some(warning) = lean_clearance(&compiled, desc, &mounts) {
        compiled.warnings.push(warning);
    }
    compiled.vehicle = Some(CompiledVehicle {
        desc: desc.clone(),
        mounts,
        surfaces,
        thrusters,
        envelopes,
        tracks,
        bogies,
        legs,
    });
    Ok(compiled)
}

/// ADR-217 D1 : chaque chenille montée sur le corps qui porte ses nodes, chacun à sa pose de repos dans ce corps. Une
/// chenille tient sur un seul corps ; un node qu'une échelle non uniforme sépare de son corps est refusé.
fn track_mounts(
    declared: &ax_model::dm::tracks::TracksDesc,
    compiled: &CompiledDefinition,
    resolved: &[Option<u32>],
) -> Result<(Vec<ax_physics::TrackSpec>, ax_physics::TrackSteering), Refusal> {
    use ax_model::dm::tracks::{track_flags, track_steering};
    let mut specs = Vec::with_capacity(declared.tracks.len());
    for track in &declared.tracks {
        let mut body = None;
        let mut place = |reference: u32| -> Result<Vec3, Refusal> {
            let node = resolved[reference as usize].expect("référence NODE résolue");
            let anatomy = compiled.anatomy[node as usize];
            if anatomy.body == NONE_U32 {
                return Err(Refusal::invalid(
                    Some(reference),
                    "une échelle non uniforme sépare ce node de chenille de son corps",
                ));
            }
            match body {
                Some(rank) if rank != anatomy.body => Err(Refusal::invalid(
                    Some(reference),
                    "une chenille tient sur un seul corps : ce node est sur un autre (ADR-217 D1)",
                )),
                _ => {
                    body = Some(anatomy.body);
                    Ok(Vec3::from_array(anatomy.translation))
                }
            }
        };
        let sprocket = place(track.sprocket_node)?;
        let idler = place(track.idler_node)?;
        let mut road_wheels = Vec::with_capacity(track.road_wheels.len());
        for wheel in &track.road_wheels {
            road_wheels.push(ax_physics::RoadWheel {
                center: place(wheel.node)?,
                radius: wheel.radius,
                suspension: wheel.suspension,
            });
        }
        let t = &track.tire;
        specs.push(ax_physics::TrackSpec {
            body: body.unwrap_or(0) as usize,
            sprocket: ax_physics::Roller {
                center: sprocket,
                radius: track.sprocket_radius,
            },
            idler: ax_physics::Roller {
                center: idler,
                radius: track.idler_radius,
            },
            road_wheels,
            samples_per_gap: track.samples_per_gap,
            ramps: true,
            inertia: track.inertia,
            tire: ax_model::dm::vehicle::WheelDesc {
                node: 0,
                flags: 0,
                axle: NONE_U16,
                radius: track.sprocket_radius,
                width: 0.0,
                mass: 1.0,
                suspension: track.road_wheels[0].suspension,
                mu_long: t.mu_long,
                mu_lat: t.mu_lat,
                long: t.long,
                lat: t.lat,
                wear_rate: 0.0,
                wear_grip_loss: 0.0,
                wet_grip: t.wet_grip,
            },
            driven: track.flags & track_flags::DRIVEN != 0,
        });
    }
    let steering = ax_physics::TrackSteering {
        mode: if declared.mode == track_steering::CLUTCH_BRAKE {
            ax_physics::TrackSteeringMode::ClutchBrake
        } else {
            ax_physics::TrackSteeringMode::Differential
        },
        max_torque: declared.max_torque,
        pivot: declared.pivot,
        pivot_speed: declared.pivot_speed,
    };
    Ok((specs, steering))
}

/// ADR-219 D1, D6 : le montage de chaque patte. Sa chaîne de nodes est sur un seul corps, et ses points au repos, dans
/// ce corps, ne se confondent pas. Le collider d'un segment est le premier collider du corps que porte le node où le
/// segment commence : le pas le pose le long du segment, son axe Y du node au suivant.
fn leg_mounts(
    compiled: &CompiledDefinition,
    desc: &VehicleDesc,
    resolved: &[Option<u32>],
) -> Result<Vec<ax_physics::LegMount>, Refusal> {
    let Some(legs) = &desc.legs else {
        return Ok(Vec::new());
    };
    let mut mounts = Vec::with_capacity(legs.legs.len());
    for leg in &legs.legs {
        let first = leg.nodes[0];
        let nodes: Vec<u32> = leg
            .nodes
            .iter()
            .map(|reference| resolved[*reference as usize].expect("référence NODE résolue"))
            .collect();
        let body = compiled.anatomy[nodes[0] as usize].body;
        if body == NONE_U32
            || nodes
                .iter()
                .any(|node| compiled.anatomy[*node as usize].body != body)
        {
            return Err(Refusal::invalid(
                Some(first),
                "les nodes d'une patte doivent être sur un même corps, à l'échelle uniforme",
            ));
        }
        // D5 : le rendu tourne chaque node de la chaîne depuis son parent ; ils se suivent donc de parent en enfant.
        if nodes
            .windows(2)
            .any(|pair| compiled.anatomy[pair[1] as usize].parent != pair[0])
        {
            return Err(Refusal::invalid(
                Some(first),
                "les nodes d'une patte doivent se suivre de parent en enfant, de la hanche au pied",
            ));
        }
        let joints: Vec<Vec3> = nodes
            .iter()
            .map(|node| Vec3::from_array(compiled.anatomy[*node as usize].translation))
            .collect();
        if let Err(error) = ax_vehicle::legs::chain_lengths(&joints) {
            return Err(Refusal::invalid(
                Some(first),
                format!("chaîne de patte refusée : {error:?}"),
            ));
        }
        let carried = compiled.carriers.get(body as usize);
        let colliders: Vec<Option<usize>> = nodes[..nodes.len() - 1]
            .iter()
            .map(|node| {
                // Le collider du node lui-même, ou celui d'un enfant hors de la chaîne : un node de rôle `collider` ne
                // se dessine pas, et un segment se modèle volontiers par un enfant collider de son node.
                carried.and_then(|list| {
                    list.iter().position(|carrier| {
                        carrier == node
                            || (compiled.anatomy[*carrier as usize].parent == *node
                                && !nodes.contains(carrier))
                    })
                })
            })
            .collect();
        mounts.push(ax_physics::LegMount {
            body: body as usize,
            joints,
            colliders: if colliders.iter().any(Option::is_some) {
                colliders
            } else {
                Vec::new()
            },
        });
    }
    Ok(mounts)
}

/// ADR-215 : un véhicule à équilibre penché jusqu'à `max_lean` autour du contact de ses roues, posé comme le modèle le
/// montre (§6.5), touche-t-il le sol d'un collider de son corps racine ? Rend l'avertissement, avec l'angle où il le
/// touche, ou `None`. Seules les roues du corps racine comptent ; sans elles, rien à dire.
fn lean_clearance(
    compiled: &CompiledDefinition,
    desc: &VehicleDesc,
    mounts: &[WheelMount],
) -> Option<String> {
    let balance = desc.balance.as_ref()?;
    let root = compiled.prepared_bodies().first()?;
    let (sum, count) = mounts
        .iter()
        .zip(&desc.wheels)
        .filter(|(mount, _)| mount.body == 0)
        .fold((Vec3::ZERO, 0.0f32), |(sum, n), (mount, wheel)| {
            (sum + mount.center - Vec3::Y * wheel.radius, n + 1.0)
        });
    if count == 0.0 {
        return None;
    }
    let pivot = sum / count;
    // Une tolérance d'un millimètre : un collider posé au ras du sol ne le touche pas.
    let touches = |angle: f32| {
        root.lowest_point(pivot, Quat::from_axis_angle(Vec3::NEG_Z, angle))
            .is_some_and(|y| y < pivot.y - 1.0e-3)
    };
    for side in [1.0f32, -1.0] {
        if !touches(side * balance.max_lean) {
            continue;
        }
        // Le premier angle qui touche, par dichotomie : vingt coupes, sous le millième de radian.
        let (mut free, mut hit) = (0.0f32, balance.max_lean);
        for _ in 0..20 {
            let middle = 0.5 * (free + hit);
            if touches(side * middle) {
                hit = middle;
            } else {
                free = middle;
            }
        }
        return Some(format!(
            "penché {}, le corps racine touche le sol dès {hit:.3} rad, avant max_lean ({:.3} rad) : \
             l'inclinaison réelle s'arrêtera là (ADR-215)",
            if side > 0.0 { "à droite" } else { "à gauche" },
            balance.max_lean
        ));
    }
    None
}

/// Range les colliders marqués en corps, pose les joints et juge l'animation serveur. `origins`
/// donne, pour chaque corps, la référence qui nomme son node racine.
#[allow(clippy::too_many_arguments)]
fn finish(
    definition: &Definition,
    asset: &AssetView<'_>,
    entries: Vec<AssemblyBodyEntry>,
    origins: &[Option<u32>],
    joints: &[JointDesc],
    assembly_mass: f32,
    (colliders, children): (Vec<ColliderDesc>, Vec<ColliderDesc>),
    (clips, nodes): (Vec<SummaryClip>, Vec<u32>),
    (whole, spares): (&AssetView<'_>, &[SpareCollider]),
) -> Result<CompiledDefinition, Refusal> {
    let header = &definition.header;
    let drives = joint_drives(definition, joints)?;
    let mut prepared = prepare_driven(
        &entries,
        joints,
        &definition.jam_points,
        asset.nodes,
        &colliders,
        asset.points,
        &children,
        asset.anim,
        &drives,
    )
    .map_err(|message| Refusal::invalid(None, message))?;
    let verdict = std::mem::replace(&mut prepared.animation, AnimationVerdict::Still);

    let mut warnings = Vec::new();
    let animation = match verdict {
        AnimationVerdict::Played(animation) => Some(*animation),
        AnimationVerdict::Still => None,
        AnimationVerdict::RootAnimated(rank) => {
            warnings.push(format!(
                "la racine du corps {rank} est animée : la physique l'emporte, le serveur ne joue \
                 pas l'animation (R-930)"
            ));
            None
        }
        AnimationVerdict::UnderAnimated(rank) => {
            return Err(Refusal {
                code: E_PHYSICS_UNDER_ANIMATED,
                reference: origins.get(rank).copied().flatten(),
                message: format!("la racine du corps {rank} est sous un node animé (R-931)"),
            });
        }
    };

    let parts: Vec<u32> = definition
        .parts
        .iter()
        .map(|part| nodes.get(part.root as usize).copied().unwrap_or(NONE_U32))
        .collect();
    let roots: Vec<u32> = entries.iter().map(|entry| entry.root_node).collect();
    let (damage, zone_links) = match crate::impacts::damage_profile(
        definition,
        asset.nodes,
        &nodes,
        &parts,
        asset.regions.map(|regions| &**regions),
    )
    .map_err(|message| Refusal::invalid(None, message))?
    {
        Some((profile, links)) => (Some(profile), links),
        None => (None, Vec::new()),
    };
    let impact_targets = crate::impacts::targets(
        prepared.bodies.len(),
        &colliders,
        asset.nodes,
        &prepared.anatomy,
        &parts,
        asset.regions.map(|regions| (&**regions, &*roots)),
        &zone_links,
    );
    // R-595 : une definition qui ne se déforme pas n'a pas de région ; les zones et les chocs gardent celles de l'asset, qui les
    // nomment.
    let deforms = header.flags & definition_flags::NO_DEFORMATION == 0;
    let regions = asset.regions.filter(|_| deforms).map(|compiled| {
        let materials: Vec<u16> = definition.parts.iter().map(|part| part.material).collect();
        let owners: Vec<(u16, u16)> = compiled
            .placements()
            .iter()
            .map(|placement| {
                crate::impacts::owner(asset.nodes, &parts, &materials, placement.root as usize)
            })
            .collect();
        let rigid = |part: u16| {
            let part = definition.parts.get(usize::from(part));
            part.is_some_and(|part| part.flags & part_flags::RIGID != 0)
        };
        std::sync::Arc::new(crate::deform::DefinitionRegions {
            rigid: owners.iter().map(|(part, _)| rigid(*part)).collect(),
            owners,
            bodies: compiled
                .placements()
                .iter()
                .map(|placement| {
                    prepared
                        .anatomy
                        .get(placement.root as usize)
                        .map_or(NONE_U32, |node| node.body)
                })
                .collect(),
            compiled: std::sync::Arc::clone(compiled),
        })
    });

    let placed = crate::assembly::place_spares(
        &entries,
        whole.nodes,
        whole.colliders,
        whole.points,
        whole.children,
        spares.iter().map(|spare| (spare.node, spare.collider)),
    );
    let mut stages = Vec::with_capacity(spares.len());
    for (spare, placed) in spares.iter().zip(placed) {
        let placed = placed.ok_or_else(|| {
            Refusal::invalid(
                Some(spare.declared.node),
                "ce collider de rechange ne se pose pas : une échelle non uniforme le sépare de son corps, ou sa forme est un \
                 maillage, qu'un corps ne porte pas (R-1275, INV-13)",
            )
        })?;
        stages.push(crate::refit::Spare {
            part: spare.declared.part,
            stage: spare.declared.stage,
            root: parts
                .get(usize::from(spare.declared.part))
                .copied()
                .unwrap_or(NONE_U32),
            placed,
        });
    }
    let rest = crate::refit::rest(
        &prepared,
        asset.nodes,
        &colliders,
        &children,
        &impact_targets,
        deforms.then_some((regions.as_deref(), &*roots)),
        stages,
        &mut warnings,
    );

    Ok(CompiledDefinition {
        impact_targets,
        regions,
        rest,
        damage,
        follow: None,
        self_collision: header.flags & definition_flags::SELF_COLLISION != 0,
        assembly_mass,
        roots,
        bodies: prepared.bodies,
        joints: prepared.joints,
        couplings: definition
            .couplings
            .iter()
            .enumerate()
            .map(|(rank, coupling)| ax_physics::AssemblyCoupling {
                index: u16::try_from(rank).unwrap_or(u16::MAX),
                kind: if coupling.kind == ax_model::dm::joints::coupling_kind::RACK {
                    ax_physics::CouplingKind::Rack
                } else {
                    ax_physics::CouplingKind::Gear
                },
                joint_a: coupling.joint_a,
                joint_b: coupling.joint_b,
                ratio: coupling.ratio,
            })
            .collect(),
        groups: prepared.groups,
        animation,
        colliders,
        children,
        warnings,
        clips,
        nodes,
        anatomy: prepared.anatomy,
        carriers: prepared.carriers,
        vehicle: None,
        moving_surfaces: Vec::new(),
        prepared: std::sync::OnceLock::new(),
    })
}

/// Les clips de la section `ANIM`, dans son ordre : l'empreinte de leur nom, qui résout les
/// références `CLIP`, puis leur nom et leur nombre de pistes. Une section absente ou illisible n'en
/// a aucun ; la valider est l'affaire de l'animation serveur ([`crate::assembly::prepare_driven`]).
fn clip_table(anim: Option<&[u8]>) -> Vec<(u64, SummaryClip)> {
    anim.and_then(|bytes| decode_animations(bytes).ok())
        .map(|table| {
            table
                .animations
                .iter()
                .zip(table.names)
                .map(|(clip, name)| {
                    (
                        clip.name_hash,
                        SummaryClip {
                            name,
                            tracks: clip.track_count,
                            duration: clip.duration,
                            loops: clip.flags & animation_flags::LOOP != 0,
                        },
                    )
                })
                .collect()
        })
        .unwrap_or_default()
}

/// Résout chaque référence contre la table de sa catégorie : le node d'un `NODE`, le premier de ce
/// nom comme Java l'a toujours pris ; rien à garder d'un clip ou d'un os, dont seule l'existence
/// se juge.
fn resolve(
    refs: &[DefinitionRef],
    asset: &AssetView<'_>,
    clips: &[u64],
) -> Result<Vec<Option<u32>>, Refusal> {
    let mut resolved = Vec::with_capacity(refs.len());
    for (rank, reference) in refs.iter().enumerate() {
        let rank = u32::try_from(rank).unwrap_or(u32::MAX);
        let hash = reference.name_hash;
        let found = match reference.category {
            reference_category::NODE => asset
                .nodes
                .iter()
                .position(|node| node.name_hash == hash)
                .map(|index| Some(index as u32)),
            reference_category::CLIP => clips.contains(&hash).then_some(None),
            reference_category::SOCKET => {
                match asset.nodes.iter().position(|node| node.name_hash == hash) {
                    // ADR-171 D2 : le node d'un socket porte le rôle `socket` (R-912) ; un autre rôle se refuse en
                    // le disant, plutôt que de laisser croire à un nom absent.
                    Some(index) if asset.nodes[index].flags & node_flags::SOCKET == 0 => {
                        return Err(Refusal::invalid(
                            Some(rank),
                            "ce node n'a pas le rôle socket (annotation axion.role = \"socket\")",
                        ));
                    }
                    found => found.map(|index| Some(index as u32)),
                }
            }
            _ => asset
                .bones
                .iter()
                .any(|bone| bone.name_hash == hash)
                .then_some(None),
        };
        let Some(node) = found else {
            let table = match reference.category {
                reference_category::NODE | reference_category::SOCKET => "node",
                reference_category::CLIP => "clip d'animation",
                _ => "os",
            };
            return Err(Refusal::invalid(
                Some(rank),
                format!("aucun {table} de ce nom dans l'asset"),
            ));
        };
        resolved.push(node);
    }
    Ok(resolved)
}

/// Les colliders de l'asset et les enfants de leurs composés, marqués : chacun sous les groupes
/// de l'assembly (R-980) et au matériau de sa part la plus proche, l'acier générique sans
/// (ADR-149 D2) ; `REFITTABLE` sous une part déformable, sauf `NO_REFIT` (R-623) — quel que soit le type du
/// corps : une glissière plie comme une carrosserie (R-1272, CAP-127).
///
/// Une part se définit par son `root_node` : ses colliders sont ceux que porte ce node ou l'un de
/// ses descendants. La part se reconnaît au nom du node, comme Java le faisait : deux nodes du même
/// nom portent la même part. Un collider qu'aucun node ne porte — celui que la definition génère
/// pour l'asset entier — n'appartient à aucune part.
fn mark(
    definition: &Definition,
    asset: &AssetView<'_>,
    resolved: &[Option<u32>],
) -> (Vec<ColliderDesc>, Vec<ColliderDesc>) {
    let header = &definition.header;
    let mut colliders = asset.colliders.to_vec();
    let mut children = asset.children.to_vec();
    for collider in colliders.iter_mut().chain(children.iter_mut()) {
        collider.group = header.group;
        collider.mask = header.mask;
        collider.material = GENERIC_STEEL;
    }

    let root_hash = |part: u32| {
        let node = resolved[part as usize].expect("référence NODE résolue");
        asset.nodes[node as usize].name_hash
    };
    // Une part déclarée plus loin l'emporte sur une précédente de même racine.
    let mut materials: Vec<(u64, u16)> = Vec::new();
    let mut deformable: Vec<u64> = Vec::new();
    for part in &definition.parts {
        let hash = root_hash(part.root);
        if part.material != NONE_U16 {
            materials.retain(|(root, _)| *root != hash);
            materials.push((hash, part.material));
        }
        if part.flags & part_flags::DEFORMABLE != 0 {
            deformable.push(hash);
        }
    }

    for (index, node) in asset.nodes.iter().enumerate() {
        let collider = node.collider;
        if collider == NONE_U32 || collider as usize >= colliders.len() {
            continue;
        }
        let chain = Chain::new(asset.nodes, index);
        let material = chain
            .clone()
            .find_map(|hash| materials.iter().find(|(root, _)| *root == hash))
            .map(|(_, material)| *material);
        let refittable = chain.clone().any(|hash| deformable.contains(&hash));
        let target = &mut colliders[collider as usize];
        let compound = match target.shape {
            ColliderShape::Compound {
                children_offset,
                children_count,
            } => Some((children_offset as usize, children_count as usize)),
            _ => None,
        };
        let apply = |collider: &mut ColliderDesc| {
            if let Some(material) = material {
                collider.material = material;
            }
            if refittable && collider.flags & collider_flags::NO_REFIT == 0 {
                collider.flags |= collider_flags::REFITTABLE;
            }
        };
        apply(target);
        if let Some((first, count)) = compound {
            let end = first.saturating_add(count).min(children.len());
            for child in children.get_mut(first.min(end)..end).unwrap_or_default() {
                apply(child);
            }
        }
    }
    (colliders, children)
}

/// Les empreintes des noms d'un node et de ses ancêtres, du node vers la racine. Une chaîne plus
/// longue que la table est un cycle, que C-22 refuse : elle s'arrête là.
#[derive(Clone)]
struct Chain<'a> {
    nodes: &'a [NodeDesc],
    current: Option<usize>,
    steps: usize,
}

impl<'a> Chain<'a> {
    fn new(nodes: &'a [NodeDesc], node: usize) -> Self {
        Self {
            nodes,
            current: Some(node),
            steps: 0,
        }
    }
}

impl Iterator for Chain<'_> {
    type Item = u64;

    fn next(&mut self) -> Option<u64> {
        let index = self.current?;
        let node = self.nodes.get(index)?;
        self.steps += 1;
        self.current = if node.is_root() || self.steps >= self.nodes.len() {
            None
        } else {
            Some(node.parent as usize)
        };
        Some(node.name_hash)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_asset::a3d::{encode_animations, AnimationTable};
    use ax_model::dm::animation::{channel, interp, AnimationDesc, TrackDesc};
    use ax_model::dm::definition::{DefinitionHeader, DefinitionPart};
    use ax_model::dm::geometry::Transform;
    use ax_model::dm::joints::{joint_axis_mode, joint_kind};
    use ax_model::dm::physics::BodyDesc;
    use ax_model::dm::scene::{name_hash, NO_PARENT};

    const DEMI_RACINE: f32 = core::f32::consts::FRAC_1_SQRT_2;

    fn node(name: &str, parent: u32, x: f32, collider: u32) -> NodeDesc {
        NodeDesc {
            name_hash: name_hash(name),
            parent,
            local: Transform {
                translation: [x, 0.0, 0.0],
                ..Transform::identity()
            },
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

    fn boite() -> ColliderDesc {
        ColliderDesc {
            shape: ColliderShape::Box {
                half_extents: [0.25; 3],
            },
            local: Transform::identity(),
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

    /// Une base à la racine, une caisse à 2 blocs en x, une porte à 2 blocs de plus : chacune
    /// porte une boîte.
    fn chaine() -> Vec<NodeDesc> {
        vec![
            node("base", NO_PARENT, 0.0, 0),
            node("caisse", 0, 2.0, 1),
            node("porte", 1, 2.0, 2),
        ]
    }

    fn asset<'a>(nodes: &'a [NodeDesc], colliders: &'a [ColliderDesc]) -> AssetView<'a> {
        AssetView {
            nodes,
            colliders,
            points: &[],
            children: &[],
            anim: None,
            bones: &[],
            regions: None,
        }
    }

    fn nommer(name: &str) -> DefinitionRef {
        DefinitionRef {
            name_hash: name_hash(name),
            category: reference_category::NODE,
        }
    }

    fn definition(refs: Vec<DefinitionRef>) -> Definition {
        let mut physics = BodyDesc::undeclared(2);
        physics.mass = 30.0;
        Definition {
            header: DefinitionHeader {
                flags: 0,
                group: 0b10,
                mask: 0b111,
                assembly_mass: 30.0,
                ref_count: 0,
                body_count: 0,
                joint_count: 0,
                jam_points: 0,
                part_count: 0,
                coupling_count: 0,
                physics,
                implicit: BodyDesc::undeclared(2),
            },
            refs,
            bodies: Vec::new(),
            joints: Vec::new(),
            jam_points: Vec::new(),
            couplings: Vec::new(),
            parts: Vec::new(),
            vehicle: None,
            tracks: None,
            moving_surfaces: None,
            damage: None,
            follow: None,
            joint_drives: None,
            variants: None,
        }
    }

    /// Un véhicule d'une roue à la référence `node`.
    fn vehicule(node: u32) -> VehicleDesc {
        use ax_model::dm::vehicle::{
            AeroDesc, AssistDesc, BrakesDesc, DifferentialDesc, EnergyDesc, EngineDesc,
            SteeringDesc, SuspensionDesc, TireCurve, TransmissionDesc, WheelDesc,
        };
        let courbe = TireCurve {
            peak_slip: 0.12,
            peak_value: 1.0,
            tail_slip: 0.5,
            tail_value: 0.75,
        };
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
                max_rpm: 7000.0,
                inertia: 0.3,
                braking_torque: 25.0,
                starter_time: 0.0,
            },
            transmission: TransmissionDesc {
                kind: 2,
                final_drive: 1.0,
                shift_time: 0.0,
                auto_shift_up_rpm: 6200.0,
                auto_shift_down_rpm: 2200.0,
                efficiency: 1.0,
            },
            differential: DifferentialDesc {
                kind: 0,
                front_rear_split: 0.0,
                lock: 0.0,
            },
            steering: SteeringDesc {
                max_angle: 0.61,
                speed: 3.0,
                return_speed: 4.0,
                speed_sensitivity: 0.6,
                ackermann: 1.0,
            },
            brakes: BrakesDesc {
                max_torque_front: 3000.0,
                max_torque_rear: 1800.0,
                handbrake_torque: 4000.0,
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
            wheels: vec![WheelDesc {
                node,
                flags: 0,
                axle: NONE_U16,
                radius: 0.36,
                width: 0.24,
                mass: 20.0,
                suspension: SuspensionDesc {
                    rest_length: 0.35,
                    max_travel: 0.25,
                    stiffness: 30.0,
                    damping_compression: 2.3,
                    damping_rebound: 2.8,
                    max_force: 60_000.0,
                    anti_roll: 0.0,
                },
                mu_long: 1.0,
                mu_lat: 1.0,
                long: courbe,
                lat: courbe,
                wear_rate: 0.0,
                wear_grip_loss: 0.4,
                wet_grip: 1.0,
            }],
            torque_curve: Vec::new(),
            gears: Vec::new(),
            surfaces: Vec::new(),
        }
    }

    #[test]
    fn adr159_d3_la_roue_est_montee_sur_son_corps_a_sa_place() {
        let nodes = vec![
            node("base", NO_PARENT, 0.0, 0),
            node("roue", 0, 2.0, NONE_U32),
        ];
        let colliders = vec![boite()];
        let mut d = definition(vec![nommer("roue")]);
        d.vehicle = Some(vehicule(0));
        let compilee = compile(&d, &asset(&nodes, &colliders)).expect("compilée");
        let v = compilee.vehicle.expect("véhicule");
        assert_eq!(
            v.mounts,
            vec![WheelMount {
                body: 0,
                center: Vec3::new(2.0, 0.0, 0.0),
            }]
        );
        assert!(compilee.warnings.is_empty(), "rien de retiré");
    }

    #[test]
    fn adr215_un_cadre_qui_touche_le_sol_avant_max_lean_est_dit_au_createur() {
        // Une base large de 2 m, haute de 0,5, et une roue de 0,36 m 0,5 m sous elle : le contact est 0,86 m sous la
        // base. Penchée autour de lui, son coin inférieur (1 m de côté, 0,61 m au-dessus du sol) touche à atan(0,61).
        let compile_avec = |max_lean: f32| {
            let mut roue = node("roue", 0, 0.0, NONE_U32);
            roue.local.translation = [0.0, -0.5, 0.0];
            let nodes = vec![node("base", NO_PARENT, 0.0, 0), roue];
            let mut large = boite();
            large.shape = ColliderShape::Box {
                half_extents: [1.0, 0.25, 0.25],
            };
            let mut d = definition(vec![nommer("roue")]);
            let mut v = vehicule(0);
            v.balance = Some(ax_model::dm::vehicle::BalanceDesc {
                max_lean,
                fall_angle: 1.2,
                response: 8.0,
                damping: 1.0,
                max_torque: 3000.0,
                rest_speed: 1.0,
                parked: ax_model::dm::vehicle::balance_parked::UPRIGHT,
                rider_pitch_torque: 0.0,
                assist: 1.0,
            });
            d.vehicle = Some(v);
            compile(&d, &asset(&nodes, &[large])).expect("compilée")
        };
        let touche = compile_avec(0.8);
        assert_eq!(touche.warnings.len(), 1, "{:?}", touche.warnings);
        // L'angle dit, à la tolérance d'un millimètre près : 0,548 rad.
        let dit: f32 = touche.warnings[0]
            .split("dès ")
            .nth(1)
            .and_then(|reste| reste.split(' ').next())
            .and_then(|angle| angle.parse().ok())
            .expect("un angle");
        assert!(
            (dit - 0.61f32.atan()).abs() < 2.0e-3 && touche.warnings[0].contains("ADR-215"),
            "{:?}",
            touche.warnings
        );
        assert!(
            compile_avec(0.5).warnings.is_empty(),
            "sous l'angle où il touche, rien à dire"
        );
        // Sans équilibre, rien à juger.
        let mut roue = node("roue", 0, 0.0, NONE_U32);
        roue.local.translation = [0.0, -0.5, 0.0];
        let mut d = definition(vec![nommer("roue")]);
        d.vehicle = Some(vehicule(0));
        let sans = compile(
            &d,
            &asset(&[node("base", NO_PARENT, 0.0, 0), roue], &[boite()]),
        )
        .expect("compilée");
        assert!(sans.warnings.is_empty());
    }

    /// Une chenille dont le barbotin, le tendeur et deux galets sont les références 0 à 3.
    fn chenilles() -> ax_model::dm::tracks::TracksDesc {
        use ax_model::dm::tracks::{RoadWheelDesc, TrackDesc, TrackTire, TracksDesc};
        use ax_model::dm::vehicle::{SuspensionDesc, TireCurve};
        let courbe = TireCurve {
            peak_slip: 0.12,
            peak_value: 1.0,
            tail_slip: 0.5,
            tail_value: 0.75,
        };
        let galet = |node| RoadWheelDesc {
            node,
            radius: 0.25,
            suspension: SuspensionDesc {
                rest_length: 0.3,
                max_travel: 0.25,
                stiffness: 30.0,
                damping_compression: 2.3,
                damping_rebound: 2.8,
                max_force: 60_000.0,
                anti_roll: 0.0,
            },
        };
        TracksDesc {
            mode: 0,
            pivot: true,
            max_torque: 6000.0,
            pivot_speed: 1.0,
            tracks: vec![TrackDesc {
                sprocket_node: 0,
                sprocket_radius: 0.3,
                idler_node: 1,
                idler_radius: 0.3,
                inertia: 20.0,
                samples_per_gap: 1,
                flags: 1,
                tire: TrackTire {
                    mu_long: 1.0,
                    mu_lat: 0.6,
                    long: courbe,
                    lat: courbe,
                    wet_grip: 1.0,
                },
                road_wheels: vec![galet(2), galet(3)],
            }],
        }
    }

    #[test]
    fn adr217_la_chenille_est_montee_sur_son_corps_et_ses_galets_perdent_leurs_colliders() {
        // Le barbotin et le tendeur gardent leur collider ; celui d'un galet part, ses échantillons en tiennent lieu.
        let nodes = vec![
            node("base", NO_PARENT, 0.0, 0),
            node("barbotin", 0, 2.0, NONE_U32),
            node("tendeur", 0, -2.0, NONE_U32),
            node("galet_1", 0, 1.0, 1),
            node("galet_2", 0, -1.0, NONE_U32),
        ];
        let colliders = vec![boite(), boite()];
        let mut d = definition(vec![
            nommer("barbotin"),
            nommer("tendeur"),
            nommer("galet_1"),
            nommer("galet_2"),
        ]);
        let mut sans_roue = vehicule(0);
        sans_roue.wheels.clear();
        d.vehicle = Some(sans_roue);
        d.tracks = Some(chenilles());
        let compilee = compile(&d, &asset(&nodes, &colliders)).expect("compilée");
        assert_eq!(
            compilee.bodies[0].colliders.len(),
            1,
            "le collider du galet est parti"
        );
        let (specs, direction) = compilee
            .vehicle
            .expect("véhicule")
            .tracks
            .expect("chenilles");
        assert_eq!(specs.len(), 1);
        assert_eq!(specs[0].body, 0);
        assert_eq!(specs[0].sprocket.center, Vec3::new(2.0, 0.0, 0.0));
        assert_eq!(specs[0].idler.center, Vec3::new(-2.0, 0.0, 0.0));
        assert_eq!(
            specs[0]
                .road_wheels
                .iter()
                .map(|w| w.center.x)
                .collect::<Vec<_>>(),
            vec![1.0, -1.0]
        );
        assert!(specs[0].driven && specs[0].ramps);
        assert_eq!(direction.mode, ax_physics::TrackSteeringMode::Differential);
        assert!(direction.pivot);
    }

    #[test]
    fn adr159_d3_les_colliders_sous_une_roue_quittent_l_assembly() {
        // La jante, sous la roue, porte le collider 1 ; le suivant reste à sa place.
        let nodes = vec![
            node("base", NO_PARENT, 0.0, 0),
            node("roue", 0, 2.0, NONE_U32),
            node("jante", 1, 1.0, 1),
            node("aile", 0, 5.0, 2),
        ];
        let colliders = vec![boite(), boite(), boite()];
        let mut d = definition(vec![nommer("roue")]);
        d.vehicle = Some(vehicule(0));
        let compilee = compile(&d, &asset(&nodes, &colliders)).expect("compilée");
        assert_eq!(compilee.bodies.len(), 1);
        assert_eq!(compilee.bodies[0].colliders.len(), 2, "la jante est partie");
        assert_eq!(
            compilee.bodies[0].colliders[1].translation.x, 5.0,
            "l'aile garde sa place, sans glisser au corps racine"
        );
        assert_eq!(compilee.carriers[0], vec![0, 3], "le porteur de chacun");
        assert_eq!(compilee.warnings.len(), 1, "{:?}", compilee.warnings);
        assert!(compilee.warnings[0].contains("ADR-159 D3"));
    }

    #[test]
    fn adr159_d3_une_roue_n_est_pas_la_racine_d_un_corps() {
        let nodes = chaine();
        let colliders = vec![boite(), boite(), boite()];
        let mut d = definition(vec![nommer("base")]);
        d.vehicle = Some(vehicule(0));
        let refus = refus(&d, &asset(&nodes, &colliders));
        assert_eq!(refus.code, E_DEFINITION_INVALID);
        assert_eq!(refus.reference, Some(0), "la référence de la roue");
    }

    fn corps(root_node: u32, mass: f32) -> AssemblyBodyEntry {
        let mut desc = BodyDesc::undeclared(2);
        desc.mass = mass;
        AssemblyBodyEntry { desc, root_node }
    }

    fn charniere(b_node: u32) -> JointDesc {
        JointDesc {
            kind: joint_kind::REVOLUTE,
            flags: 0,
            body_a: 0,
            body_b: NONE_U16,
            axes: [joint_axis_mode::LOCKED; 6],
            b_node,
            anchor: [0.0; 3],
            axis: [0.0, 1.0, 0.0],
            limits: [0.0; 2],
            motor_speed: 0.0,
            motor_target: 0.0,
            motor_stiffness: 0.0,
            motor_damping: 0.0,
            motor_max_force: f32::INFINITY,
            friction: 0.0,
            break_force: f32::INFINITY,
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

    fn refus(definition: &Definition, asset: &AssetView<'_>) -> Refusal {
        compile(definition, asset).expect_err("refusée")
    }

    #[test]
    fn sans_corps_declare_un_seul_corps_a_la_racine_porte_la_description_entiere() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let compiled = compile(&definition(Vec::new()), &asset(&nodes, &colliders)).unwrap();
        assert_eq!(compiled.roots, [0]);
        assert_eq!(compiled.bodies.len(), 1);
        assert_eq!(
            compiled.bodies[0].colliders.len(),
            3,
            "toute la chaîne au corps racine"
        );
        assert!((compiled.bodies[0].desc.mass - 30.0).abs() < f32::EPSILON);
        assert!(
            (compiled.assembly_mass - 30.0).abs() < f32::EPSILON,
            "un seul corps a lui aussi la masse de l'assembly pour base de `mass` (ADR-167 D6)"
        );
    }

    #[test]
    fn un_corps_declare_prend_son_root_node_par_son_nom() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let mut definition = definition(vec![nommer("caisse")]);
        definition.bodies = vec![corps(0, 5.0)];
        let compiled = compile(&definition, &asset(&nodes, &colliders)).unwrap();
        assert_eq!(compiled.roots, [1]);
        assert!(
            (compiled.bodies[0].desc.mass - 30.0).abs() < f32::EPSILON,
            "un seul corps porte la description de l'assembly, comme en Java"
        );
    }

    #[test]
    fn plusieurs_corps_se_partagent_la_masse_de_l_assembly() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let mut definition = definition(vec![nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 10.0), corps(0, 0.0)];
        let compiled = compile(&definition, &asset(&nodes, &colliders)).unwrap();
        assert_eq!(compiled.roots, [0, 2]);
        assert!((compiled.bodies[0].desc.mass - 10.0).abs() < f32::EPSILON);
        assert!((compiled.assembly_mass - 30.0).abs() < f32::EPSILON);
        assert_eq!(compiled.bodies[0].colliders.len(), 2, "base et caisse");
        assert_eq!(compiled.bodies[1].colliders.len(), 1, "la porte");
    }

    #[test]
    fn r580_un_nom_introuvable_refuse_la_definition_et_designe_sa_reference() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let mut inconnu = definition(vec![nommer("porte"), nommer("capot")]);
        inconnu.bodies = vec![corps(1, 0.0)];
        let refusal = refus(&inconnu, &asset(&nodes, &colliders));
        assert_eq!(refusal.code, E_DEFINITION_INVALID);
        assert_eq!(refusal.reference, Some(1));

        let clip = definition(vec![DefinitionRef {
            name_hash: name_hash("ouvrir"),
            category: reference_category::CLIP,
        }]);
        let refusal = refus(&clip, &asset(&nodes, &colliders));
        assert_eq!(
            (refusal.code, refusal.reference),
            (E_DEFINITION_INVALID, Some(0))
        );
        assert!(refusal.message.contains("clip"), "{}", refusal.message);

        let os = definition(vec![DefinitionRef {
            name_hash: name_hash("porte"),
            category: reference_category::BONE,
        }]);
        let refusal = refus(&os, &asset(&nodes, &colliders));
        assert_eq!(
            (refusal.code, refusal.reference),
            (E_DEFINITION_INVALID, Some(0))
        );
        assert!(refusal.message.contains("os"), "{}", refusal.message);
    }

    #[test]
    fn un_os_et_un_clip_de_l_asset_se_resolvent() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let anim = clips(2);
        let bones = [BoneDesc {
            name_hash: name_hash("porte"),
            parent: NONE_U16,
            _pad: 0,
            node: 2,
            inverse_bind: [0.0; 16],
        }];
        let view = AssetView {
            anim: Some(&anim),
            bones: &bones,
            ..asset(&nodes, &colliders)
        };
        let definition = definition(vec![
            DefinitionRef {
                name_hash: name_hash("tourner"),
                category: reference_category::CLIP,
            },
            DefinitionRef {
                name_hash: name_hash("porte"),
                category: reference_category::BONE,
            },
        ]);
        assert!(compile(&definition, &view).is_ok());
    }

    #[test]
    fn adr171_d2_le_node_d_un_socket_porte_le_role_socket() {
        let mut nodes = chaine();
        nodes[2].flags |= node_flags::SOCKET;
        let colliders = [boite(), boite(), boite()];
        let socket = |name: &str| DefinitionRef {
            name_hash: name_hash(name),
            category: reference_category::SOCKET,
        };
        let view = asset(&nodes, &colliders);
        assert_eq!(
            resolve(&[socket("porte")], &view, &[]).unwrap(),
            [Some(2)],
            "le socket se résout en son node"
        );
        let sans_role = resolve(&[nommer("base"), socket("caisse")], &view, &[]).unwrap_err();
        assert_eq!(
            (sans_role.code, sans_role.reference),
            (E_DEFINITION_INVALID, Some(1))
        );
        assert!(
            sans_role.message.contains("rôle socket"),
            "{}",
            sans_role.message
        );
        let absent = resolve(&[socket("attelage")], &view, &[]).unwrap_err();
        assert!(absent.message.contains("aucun node"), "{}", absent.message);
    }

    #[test]
    fn le_b_node_d_un_joint_cree_un_corps_et_le_joint_relie_les_deux() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let mut definition = definition(vec![nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 0.0)];
        definition.joints = vec![charniere(0)];
        let compiled = compile(&definition, &asset(&nodes, &colliders)).unwrap();
        assert_eq!(compiled.roots, [0, 2]);
        assert_eq!(compiled.joints.len(), 1);
        assert_eq!(
            (compiled.joints[0].body_a, compiled.joints[0].body_b),
            (0, 1)
        );
        assert!(
            compiled.bodies[1].desc.mass.abs() < f32::EPSILON,
            "le corps implicite prend la description `implicit`, sans masse"
        );
    }

    #[test]
    fn adr158_chaque_node_rend_son_parent_son_corps_et_sa_pose_dans_ce_corps() {
        let mut nodes = chaine();
        // La porte tournée d'un quart de tour autour de y : sa pose dans son propre corps reste
        // l'identité, celle d'un enfant s'exprime dans son repère.
        nodes[2].local.rotation = [0.0, DEMI_RACINE, 0.0, DEMI_RACINE];
        nodes.push(node("poignee", 2, 0.5, NONE_U32));
        let colliders = [boite(), boite(), boite()];
        let mut definition = definition(vec![nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 0.0)];
        definition.joints = vec![charniere(0)];
        let compiled = compile(&definition, &asset(&nodes, &colliders)).unwrap();

        let parents: Vec<u32> = compiled.anatomy.iter().map(|node| node.parent).collect();
        assert_eq!(parents, [NONE_U32, 0, 1, 2]);
        let corps: Vec<u32> = compiled.anatomy.iter().map(|node| node.body).collect();
        assert_eq!(
            corps,
            [0, 0, 1, 1],
            "la porte et sa poignée au corps de la porte"
        );
        assert_eq!(compiled.anatomy[1].translation, [2.0, 0.0, 0.0]);
        let porte = compiled.anatomy[2];
        assert!(porte.translation.iter().all(|value| value.abs() < 1.0e-6));
        assert!(
            (porte.rotation[3] - 1.0).abs() < 1.0e-6,
            "{:?}",
            porte.rotation
        );
        let poignee = compiled.anatomy[3];
        assert!(
            (poignee.translation[0] - 0.5).abs() < 1.0e-6
                && poignee.translation[1].abs() < 1.0e-6
                && poignee.translation[2].abs() < 1.0e-6,
            "dans le repère de la porte, sans sa rotation : {:?}",
            poignee.translation
        );

        // Le node porteur de chaque collider, corps par corps, dans leur ordre.
        assert_eq!(compiled.carriers, [vec![0, 1], vec![2]]);
    }

    #[test]
    fn adr158_un_collider_qu_aucun_node_ne_porte_n_a_pas_de_porteur() {
        let nodes = [node("base", NO_PARENT, 0.0, NONE_U32)];
        let colliders = [boite()];
        let compiled = compile(&definition(Vec::new()), &asset(&nodes, &colliders)).unwrap();
        assert_eq!(compiled.carriers, [vec![NONE_U32]]);
        assert_eq!(compiled.anatomy.len(), 1);
        assert_eq!(compiled.anatomy[0].body, 0);
    }

    #[test]
    fn un_b_node_deja_racine_d_un_corps_declare_ne_cree_pas_de_second_corps() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let mut definition = definition(vec![nommer("porte"), nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 0.0), corps(0, 0.0)];
        definition.joints = vec![charniere(1)];
        let compiled = compile(&definition, &asset(&nodes, &colliders)).unwrap();
        assert_eq!(compiled.roots, [0, 2]);
        assert_eq!(compiled.joints[0].body_b, 1);
    }

    #[test]
    fn un_joint_dont_les_deux_bouts_tombent_sur_le_meme_corps_est_refuse() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let mut definition = definition(vec![nommer("base")]);
        definition.bodies = vec![corps(NONE_U32, 0.0)];
        definition.joints = vec![charniere(0)];
        let refusal = refus(&definition, &asset(&nodes, &colliders));
        assert_eq!(
            (refusal.code, refusal.reference),
            (E_DEFINITION_INVALID, Some(0))
        );
    }

    #[test]
    fn deux_corps_declares_au_meme_node_sont_refuses() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let mut definition = definition(vec![nommer("porte"), nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 0.0), corps(0, 0.0), corps(1, 0.0)];
        let refusal = refus(&definition, &asset(&nodes, &colliders));
        assert_eq!(
            (refusal.code, refusal.reference),
            (E_DEFINITION_INVALID, Some(1))
        );
    }

    #[test]
    fn r190_plus_de_64_corps_avec_ceux_des_joints_refuse_e3050() {
        // Une racine et 64 nodes enfants, chacun avec sa boîte : 64 joints en font 65 corps.
        let mut nodes = vec![node("base", NO_PARENT, 0.0, 0)];
        let mut colliders = vec![boite()];
        let mut definition = definition(Vec::new());
        definition.bodies = vec![corps(NONE_U32, 0.0)];
        for index in 1..=64u32 {
            let name = format!("n{index}");
            nodes.push(node(&name, 0, index as f32, index));
            colliders.push(boite());
            definition.refs.push(nommer(&name));
            definition.joints.push(charniere(index - 1));
        }
        let refusal = refus(&definition, &asset(&nodes, &colliders));
        assert_eq!(refusal.code, E_ASSEMBLY_LIMIT);
        // À 64 corps, la même definition se compile.
        definition.joints.pop();
        assert!(compile(&definition, &asset(&nodes, &colliders)).is_ok());
    }

    #[test]
    fn un_corps_sans_collider_rend_l_assembly_informe_et_la_definition_refusee() {
        let nodes = vec![
            node("base", NO_PARENT, 0.0, 0),
            node("vide", 0, 2.0, NONE_U32),
        ];
        let colliders = [boite()];
        let mut definition = definition(vec![nommer("vide")]);
        definition.bodies = vec![corps(NONE_U32, 0.0)];
        definition.joints = vec![charniere(0)];
        let refusal = refus(&definition, &asset(&nodes, &colliders));
        assert_eq!(
            (refusal.code, refusal.reference),
            (E_DEFINITION_INVALID, None)
        );
        assert!(
            refusal.message.contains("sans collider"),
            "{}",
            refusal.message
        );
    }

    /// Base, caisse et porte ; la caisse porte un composé de deux enfants.
    fn caisse_composee() -> (Vec<NodeDesc>, Vec<ColliderDesc>, Vec<ColliderDesc>) {
        let mut compose = boite();
        compose.shape = ColliderShape::Compound {
            children_offset: 0,
            children_count: 2,
        };
        (
            chaine(),
            vec![boite(), compose, boite()],
            vec![boite(), boite()],
        )
    }

    fn pieces(definition: &mut Definition) {
        definition.refs = vec![nommer("caisse"), nommer("porte")];
        definition.parts = vec![
            DefinitionPart {
                root: 0,
                material: 3,
                flags: 0,
            },
            DefinitionPart {
                root: 1,
                material: 5,
                flags: part_flags::DEFORMABLE,
            },
        ];
    }

    #[test]
    fn r980_chaque_collider_enfants_compris_porte_les_groupes_de_l_assembly() {
        let (nodes, colliders, children) = caisse_composee();
        let view = AssetView {
            children: &children,
            ..asset(&nodes, &colliders)
        };
        let compiled = compile(&definition(Vec::new()), &view).unwrap();
        for collider in compiled.colliders.iter().chain(&compiled.children) {
            assert_eq!((collider.group, collider.mask), (0b10, 0b111));
        }
        assert_eq!(compiled.groups, CollisionGroups::from_masks(0b10, 0b111));
    }

    #[test]
    fn adr149_d2_chaque_collider_prend_le_materiau_de_sa_part_la_plus_proche() {
        let (nodes, colliders, children) = caisse_composee();
        let view = AssetView {
            children: &children,
            ..asset(&nodes, &colliders)
        };
        let mut definition = definition(Vec::new());
        pieces(&mut definition);
        let compiled = compile(&definition, &view).unwrap();
        let materials: Vec<u16> = compiled.colliders.iter().map(|c| c.material).collect();
        assert_eq!(
            materials,
            [GENERIC_STEEL, 3, 5],
            "base sans part, caisse, porte"
        );
        assert!(
            compiled.children.iter().all(|child| child.material == 3),
            "le composé"
        );

        // Une part déclarée plus loin, sur la même racine, l'emporte.
        definition.parts.push(DefinitionPart {
            root: 0,
            material: 7,
            flags: 0,
        });
        let compiled = compile(&definition, &view).unwrap();
        assert_eq!(compiled.colliders[1].material, 7);
    }

    #[test]
    fn r623_refittable_sous_une_part_deformable_d_un_corps_dynamique_no_refit_l_emporte() {
        let (nodes, mut colliders, children) = caisse_composee();
        let mut definition = definition(Vec::new());
        pieces(&mut definition);
        let marked = |colliders: &[ColliderDesc]| {
            let view = AssetView {
                children: &children,
                ..asset(&nodes, colliders)
            };
            compile(&definition, &view)
                .unwrap()
                .colliders
                .iter()
                .map(|c| c.flags & collider_flags::REFITTABLE != 0)
                .collect::<Vec<_>>()
        };
        assert_eq!(
            marked(&colliders),
            [false, false, true],
            "seule la porte est déformable"
        );
        colliders[2].flags = collider_flags::NO_REFIT;
        assert_eq!(
            marked(&colliders),
            [false, false, false],
            "NO_REFIT l'emporte"
        );
    }

    /// T-1417 — la part d'un collider au repos : celle de la definition, au repère où ses chocs arrivent ; si l'asset porte ses
    /// régions, celles de sa pièce, et elles seules.
    #[test]
    fn t1417_un_collider_au_repos_connait_sa_part_et_son_repere() {
        let (mut nodes, mut colliders, mut children) = caisse_composee();
        // Un asset peut porter les deux drapeaux : le refus l'emporte.
        colliders[2].flags = collider_flags::NO_REFIT | collider_flags::REFITTABLE;
        children[1].flags = collider_flags::NO_REFIT;
        let mut whole = definition(Vec::new());
        pieces(&mut whole);
        whole.parts[0].flags = part_flags::DEFORMABLE;
        let rest =
            |definition: &Definition,
             nodes: &[NodeDesc],
             regions: Option<&std::sync::Arc<ax_deform::CompiledRegions>>| {
                let view = AssetView {
                    children: &children,
                    regions,
                    ..asset(nodes, &colliders)
                };
                let compiled = compile(definition, &view).unwrap();
                compiled.rest.expect("un collider se refait")
            };
        let of = |collider: &ax_refit::RestCollider| {
            let part = collider.part.as_ref()?;
            Some((part.index, part.regions.clone(), part.translation.x))
        };
        let own = rest(&whole, &nodes, None);
        let own = &own.bodies()[0];
        assert_eq!(of(&own[1]), Some((0, None, 2.0)));
        assert_eq!(of(&own[2]), Some((1, None, 4.0)));
        assert_eq!(
            own.iter().map(|c| c.refittable).collect::<Vec<_>>(),
            [false, true, false],
            "la base n'a pas de part, la porte est figée"
        );
        assert_eq!(own[1].kept_children, [1]);

        // L'asset porte deux régions : la pièce 0 a la base pour racine, la pièce 1 la caisse, qui porte la porte.
        let regions = std::sync::Arc::new(crate::impacts::tests::regions(&nodes));
        for (node, part) in nodes.iter_mut().zip([0, 1, 1]) {
            node.part = part;
        }
        let tied = rest(&whole, &nodes, Some(&regions));
        let tied = &tied.bodies()[0];
        assert_eq!(of(&tied[0]), Some((0, Some(vec![0]), 0.0)));
        assert_eq!(of(&tied[1]), Some((0, Some(vec![1]), 2.0)));
        assert_eq!(of(&tied[2]), Some((1, Some(vec![1]), 2.0)));
        assert_eq!(
            tied.iter().map(|c| c.refittable).collect::<Vec<_>>(),
            [true, true, false],
            "une région suffit (R-623), NO_REFIT l'emporte"
        );
        // Le collider nomme sa région : elle l'emporte sur la pièce du node.
        nodes[1].region = 0;
        let named = rest(&whole, &nodes, Some(&regions));
        assert_eq!(of(&named.bodies()[0][1]), Some((0, Some(vec![0]), 0.0)));
        nodes[1].region = NONE_U16;
        // Une pièce sans région ne suit pas celle d'une autre.
        nodes[1].part = 7;
        let bare = rest(&whole, &nodes, Some(&regions));
        assert_eq!(of(&bare.bodies()[0][1]), None);
        nodes[1].part = 1;

        // La porte sur son propre corps : la région de la caisse, vue de ce corps au repos (ADR-245 D7).
        whole.bodies = vec![corps(NONE_U32, 0.0)];
        whole.joints = vec![charniere(1)];
        let split = rest(&whole, &nodes, Some(&regions));
        assert_eq!(split.bodies()[1].len(), 1);
        assert_eq!(of(&split.bodies()[1][0]), Some((1, Some(vec![1]), -2.0)));
    }

    #[test]
    fn t1417_une_piece_deformable_est_refittable_sur_un_corps_fixe_ou_mene() {
        let (nodes, colliders, children) = caisse_composee();
        let view = AssetView {
            children: &children,
            ..asset(&nodes, &colliders)
        };
        let mut definition = definition(Vec::new());
        pieces(&mut definition);
        let marked = |body_type: u8, definition: &mut Definition| {
            definition.header.physics = BodyDesc::undeclared(body_type);
            let compiled = compile(definition, &view).unwrap();
            assert!(compiled.rest.is_some(), "type {body_type}");
            compiled
                .colliders
                .iter()
                .chain(&compiled.children)
                .map(|c| c.flags & collider_flags::REFITTABLE != 0)
                .collect::<Vec<_>>()
        };
        let dynamic = marked(2, &mut definition);
        assert!(dynamic.contains(&true));
        // ADR-238 D7 : R-1272 le refusait à une glissière ; CAP-127 le demande.
        assert_eq!(marked(0, &mut definition), dynamic, "fixe");
        assert_eq!(marked(1, &mut definition), dynamic, "mené");
        // Une part que rien ne déforme ne se refait pas, et l'assembly n'a rien à suivre.
        for part in &mut definition.parts {
            part.flags &= !part_flags::DEFORMABLE;
        }
        assert!(compile(&definition, &view).unwrap().rest.is_none());
    }

    /// Une section `ANIM` d'un clip, `tourner`, qui tourne le node `target`.
    fn clips(target: u32) -> Vec<u8> {
        encode_animations(&AnimationTable {
            animations: vec![AnimationDesc {
                name_hash: name_hash("tourner"),
                duration: 1.0,
                track_offset: 0,
                track_count: 1,
                flags: 0,
            }],
            names: vec!["tourner".to_owned()],
            tracks: vec![TrackDesc {
                target_node: target,
                channel: channel::ROTATION,
                interp: interp::LINEAR,
                _pad: [0; 2],
                key_offset: 0,
                key_count: 2,
            }],
            keys: vec![
                0.0,
                0.0,
                0.0,
                0.0,
                1.0,
                1.0,
                0.0,
                0.0,
                DEMI_RACINE,
                DEMI_RACINE,
            ],
        })
        .expect("ANIM")
    }

    #[test]
    fn r931_une_racine_de_corps_sous_un_node_anime_refuse_e7002() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let anim = clips(1);
        let view = AssetView {
            anim: Some(&anim),
            ..asset(&nodes, &colliders)
        };
        let mut definition = definition(vec![nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 0.0), corps(0, 0.0)];
        let refusal = refus(&definition, &view);
        assert_eq!(
            (refusal.code, refusal.reference),
            (E_PHYSICS_UNDER_ANIMATED, Some(0))
        );
    }

    #[test]
    fn r930_une_racine_de_corps_animee_n_est_qu_un_avertissement() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let anim = clips(2);
        let view = AssetView {
            anim: Some(&anim),
            ..asset(&nodes, &colliders)
        };
        let mut definition = definition(vec![nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 0.0), corps(0, 0.0)];
        let compiled = compile(&definition, &view).unwrap();
        assert!(compiled.animation.is_none(), "la physique l'emporte");
        assert_eq!(compiled.warnings.len(), 1);
        assert!(compiled.warnings[0].contains("R-930"));
    }

    #[test]
    fn r1430_un_collider_sous_un_node_anime_fait_jouer_le_serveur() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let anim = clips(1);
        let view = AssetView {
            anim: Some(&anim),
            ..asset(&nodes, &colliders)
        };
        let compiled = compile(&definition(Vec::new()), &view).unwrap();
        assert!(compiled.animation.is_some());
        assert!(compiled.warnings.is_empty());
    }

    #[test]
    fn les_clips_de_l_asset_partent_avec_la_definition_compilee() {
        // Décision de Killian (tranche 4) : Java joue les clips par leur nom sans lire ANIM.
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let anim = clips(1);
        let view = AssetView {
            anim: Some(&anim),
            ..asset(&nodes, &colliders)
        };
        let compiled = compile(&definition(Vec::new()), &view).unwrap();
        assert_eq!(
            compiled.clips,
            [SummaryClip {
                name: "tourner".to_owned(),
                tracks: 1,
                duration: compiled.clips[0].duration,
                loops: false
            }]
        );
        let sans = compile(&definition(Vec::new()), &asset(&nodes, &colliders)).unwrap();
        assert!(sans.clips.is_empty(), "sans section ANIM, aucun clip");
    }

    #[test]
    fn r931_un_corps_implicite_sous_un_node_anime_designe_le_b_node_de_son_joint() {
        let nodes = chaine();
        let colliders = [boite(), boite(), boite()];
        let anim = clips(1);
        let view = AssetView {
            anim: Some(&anim),
            ..asset(&nodes, &colliders)
        };
        let mut definition = definition(vec![nommer("base"), nommer("porte")]);
        definition.bodies = vec![corps(NONE_U32, 0.0)];
        definition.joints = vec![charniere(1)];
        let refusal = refus(&definition, &view);
        assert_eq!(
            (refusal.code, refusal.reference),
            (E_PHYSICS_UNDER_ANIMATED, Some(1))
        );
    }
}
