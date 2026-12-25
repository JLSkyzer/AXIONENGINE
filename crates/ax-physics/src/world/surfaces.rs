//! Les surfaces mobiles d'une assembly (C-34, CAP-78, ADR-216 D5, D6) : un tapis, un convoyeur, un escalator.
//!
//! Une surface est déclarée sur un node : elle vaut pour les colliders que ce node porte, et pour leurs faces dont la
//! normale est à moins de `max_angle` du +Y du node. Sa vitesse, au repère du node, est celle qu'une commande de 1 lui
//! donne ; Java pose la commande (`SET_MOVING_SURFACES`), le natif la garde, la suit au changement de grappe et l'inscrit au bloc
//! d'état.
//!
//! Le corps qui porte la surface ne bouge pas pour convoyer : le crochet de contact du monde écrit la vitesse de la
//! surface, projetée sur le plan de contact, dans `SolverContact::tangent_velocity` — la vitesse tangentielle relative
//! que le frottement doit tenir. Les impulsions vont aux deux corps : un convoyeur libre et léger recule sous sa charge.
//! Une surface qui se déclare `ground_free` (ADR-217 D5, la bande d'une chenille) ne tient pas son corps au sol : le
//! crochet retire les points de contact de ses colliders avec le **monde** — un corps fixe ou aucun — par le bas du corps
//! (normale sortante à moins de 60°) et par ses bouts, devant et derrière (à moins de 60° de l'axe du corps, jamais le
//! dessus). Le sol est tenu par les échantillons sous les galets, la marche par ceux des rampes, et un collider qui les
//! tiendrait aussi porterait l'engin deux fois, ou l'arrêterait devant la marche que sa rampe monte ; les flancs, le
//! dessus et un engin couché ou retourné heurtent toujours.
//! Un rayon de roue qui touche une face entraînante y ajoute la vitesse de la surface à celle du corps touché. Le proxy
//! d'une entité n'est pas entraîné par le solveur : c'est le portage Java qui l'entraîne (ADR-216 D7).
//!
//! Le signe : `rapier` résout `(v₁ − v₂)·t + tangent_velocity·t = 0` pour chaque tangente `t` d'un contact, soit
//! `v₂ − v₁ = tangent_velocity` dans le plan. Le second collider doit glisser sur le premier à la vitesse de la surface
//! du premier : `tangent_velocity = s₁ − s₂`, `sᵢ` la vitesse de la surface que porte le collider `i` (zéro s'il n'en
//! porte pas). L'essai `t968_une_caisse_suit_le_tapis_dans_le_sens_de_sa_vitesse` le fixe, et rougit sous le signe
//! inverse (vu le 2026-12-17).

use std::collections::{BTreeMap, BTreeSet, HashMap};

use ax_math::{Quat, Vec3};
use rapier3d::prelude::{ActiveHooks, ColliderHandle, ContactModificationContext, RigidBodyHandle};

use super::PhysicsWorld;
use crate::body::BodyId;
use crate::sim::handle_key;
use ax_model::dm::handle::Handle;

/// Une surface mobile à poser sur une assembly, telle que la compilation de sa definition la monte.
#[derive(Debug, Clone, PartialEq)]
pub struct MovingSurfaceSpec {
    /// Rang, parmi les corps de l'assembly, du corps qui porte le node de la surface.
    pub body: usize,
    /// Rangs, parmi les colliders de ce corps, de ceux que la surface entraîne.
    pub colliders: Vec<usize>,
    /// Rotation du node dans le repère de son corps.
    pub rotation: Quat,
    /// Vitesse de la surface pour une commande de 1, en blocs par seconde, au repère du node.
    pub velocity: Vec3,
    /// Angle maximal entre la normale d'une face entraînante et le +Y du node, en radians, dans ]0 ; π/2].
    pub max_angle: f32,
    /// Les colliders ne tiennent pas le corps au sol : leurs contacts avec le monde, par le bas et par les bouts du
    /// corps, sont retirés (ADR-217 D5).
    pub ground_free: bool,
}

/// Le cosinus de l'angle, au bas du corps ou à son axe avant-arrière, en deçà duquel une normale sortante d'un collider
/// `ground_free` est un contact que les échantillons des galets et des rampes tiennent déjà : 60° (ADR-217 D5).
const GROUND_FREE_COS: f32 = 0.5;

/// Pourquoi des surfaces ne se posent pas.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SurfaceError {
    /// Plus de seize surfaces.
    TooMany,
    /// Un rang de corps hors de l'assembly, ou un corps absent du monde.
    UnknownBody,
    /// Un rang de collider hors de son corps.
    UnknownCollider,
    /// Une vitesse ou un angle hors de leur domaine.
    Invalid,
}

/// Une surface posée.
#[derive(Debug, Clone)]
pub(super) struct SurfaceEntry {
    /// Le corps qui porte le node.
    body: BodyId,
    /// Les colliders entraînants.
    colliders: Vec<ColliderHandle>,
    /// Vitesse pour une commande de 1, au repère du corps.
    velocity: Vec3,
    /// Le +Y du node, au repère du corps.
    up: Vec3,
    /// Cosinus de l'angle maximal des faces.
    cos_max: f32,
    /// La commande posée, dans [-1, 1].
    command: f32,
    /// Les colliders ne tiennent pas le corps au sol (ADR-217 D5).
    ground_free: bool,
}

/// Ce que le crochet lit d'un collider `ground_free` : son corps, dont le bas se juge dans le repère du monde.
#[derive(Debug, Clone, Copy)]
pub(super) struct GroundFreeHook {
    /// Le corps qui porte le collider.
    pub body: RigidBodyHandle,
}

/// Ce que le crochet lit d'un collider entraînant, sa commande appliquée : sa surface ne figure à l'index que si sa
/// commande n'est pas nulle.
#[derive(Debug, Clone, Copy)]
pub(super) struct SurfaceHook {
    /// Le corps qui porte la surface.
    pub body: RigidBodyHandle,
    /// Vitesse de la surface au repère du corps, commande appliquée.
    pub velocity: Vec3,
    /// Le +Y du node, au repère du corps.
    pub up: Vec3,
    /// Cosinus de l'angle maximal des faces.
    pub cos_max: f32,
}

/// Les surfaces mobiles d'un monde.
#[derive(Debug, Clone, Default)]
pub(super) struct MovingSurfaces {
    /// Par `handle_key` d'assembly, dans l'ordre de la definition. Ordonnée (R-1020).
    entries: BTreeMap<u64, Vec<SurfaceEntry>>,
    /// L'index du crochet : chaque collider d'une surface de commande non nulle. Consulté par clé, jamais itéré
    /// (R-1020) ; refait à chaque changement.
    pub index: HashMap<ColliderHandle, SurfaceHook>,
    /// Les colliders `ground_free`, quelle que soit la commande de leur surface. Consulté par clé, jamais itéré
    /// (R-1020) ; refait avec l'index.
    pub ground_free: HashMap<ColliderHandle, GroundFreeHook>,
}

impl MovingSurfaces {
    fn rebuild(&mut self) {
        self.index.clear();
        self.ground_free.clear();
        for surfaces in self.entries.values() {
            for surface in surfaces {
                if surface.ground_free {
                    for collider in &surface.colliders {
                        self.ground_free.insert(
                            *collider,
                            GroundFreeHook {
                                body: surface.body.handle(),
                            },
                        );
                    }
                }
                if surface.command == 0.0 {
                    continue;
                }
                let hook = SurfaceHook {
                    body: surface.body.handle(),
                    velocity: surface.velocity * surface.command,
                    up: surface.up,
                    cos_max: surface.cos_max,
                };
                for collider in &surface.colliders {
                    self.index.insert(*collider, hook);
                }
            }
        }
    }

    /// La vitesse de la surface que porte un collider, au monde, si sa face de normale sortante `outward` entraîne ;
    /// `None` sinon. `rotation` est celle du corps qui porte la surface.
    fn velocity_of(hook: &SurfaceHook, rotation: Quat, outward: Vec3) -> Option<Vec3> {
        ((rotation * hook.up).dot(outward) >= hook.cos_max).then(|| rotation * hook.velocity)
    }
}

/// ADR-216 D6 : écrit la vitesse tangentielle relative d'une paire dont un collider au moins porte une surface de
/// commande non nulle. Rien sinon : une paire sans surface ne paie qu'une recherche dans un index vide ou court.
///
/// Rien non plus contre le proxy d'une entité (`proxies`, ADR-216 D7) : les entités ne passent pas par le solveur, leur
/// entraînement est le portage Java, qui donne au proxy la vitesse de la bande. Écrite au contact d'un proxy que Java
/// redéclare à chaque tick à la vitesse de l'entité, la vitesse de la surface y faisait un glissement, donc une impulsion
/// tangentielle à chaque sous-pas : les dégâts de collision d'une entité que le portage n'entraîne pas (`carry: false`,
/// limite, palier), jusqu'à la tuer (vu le 2026-12-18).
pub(super) fn drive_contacts(
    index: &HashMap<ColliderHandle, SurfaceHook>,
    proxies: &HashMap<ColliderHandle, u32>,
    context: &mut ContactModificationContext,
) {
    if index.is_empty() {
        return;
    }
    let (first, second) = (index.get(&context.collider1), index.get(&context.collider2));
    if first.is_none() && second.is_none() {
        return;
    }
    if proxies.contains_key(&context.collider1) || proxies.contains_key(&context.collider2) {
        return;
    }
    // La normale sort du premier collider.
    let normal = *context.normal;
    let side = |hook: Option<&SurfaceHook>, outward: Vec3| -> Vec3 {
        hook.and_then(|hook| {
            let rotation = context.bodies.get(hook.body)?.position().rotation;
            MovingSurfaces::velocity_of(hook, rotation, outward)
        })
        .unwrap_or(Vec3::ZERO)
    };
    let relative = side(first, normal) - side(second, -normal);
    let tangent = relative - normal * relative.dot(normal);
    if tangent == Vec3::ZERO {
        return;
    }
    for contact in context.solver_contacts.iter_mut() {
        contact.tangent_velocity = tangent;
    }
}

/// ADR-217 D5 : retire les points de contact d'un collider `ground_free` avec le monde, par le bas et par les bouts de son
/// corps.
///
/// Les bouts sont ceux du tracé : la bande y tourne autour du barbotin et du tendeur, dont les échantillons de rampe
/// abordent l'obstacle et le montent. La face avant du collider, elle, arrêtait l'engin devant la marche, quelle que soit
/// la force de son moteur (T-1207). Un mur reste tenu par les rampes, puis par le châssis.
///
/// « Le monde » est un collider sans corps ou d'un corps fixe : terrain, tuiles, sols. Un autre corps — une caisse sur le
/// dessus de la bande, un engin que l'on chevauche — garde son contact. La normale sortante du collider se juge dans le
/// repère du monde, contre le bas du corps qui le porte : un engin couché sur le flanc ou retourné la voit tourner, et ses
/// colliders le portent alors.
pub(super) fn drop_ground_contacts(
    ground_free: &HashMap<ColliderHandle, GroundFreeHook>,
    context: &mut ContactModificationContext,
) {
    if ground_free.is_empty() {
        return;
    }
    let (hook, other, outward) = match (
        ground_free.get(&context.collider1),
        ground_free.get(&context.collider2),
    ) {
        (Some(hook), _) => (*hook, context.collider2, *context.normal),
        (None, Some(hook)) => (*hook, context.collider1, -*context.normal),
        (None, None) => return,
    };
    // Un collider sans corps, ou d'un corps fixe ou disparu, est le monde.
    let parent = context
        .colliders
        .get(other)
        .and_then(|collider| collider.parent());
    if let Some(body) = parent.and_then(|parent| context.bodies.get(parent)) {
        if !body.is_fixed() {
            return;
        }
    }
    let Some(body) = context.bodies.get(hook.body) else {
        return;
    };
    let rotation = body.position().rotation;
    let down = outward.dot(rotation * -Vec3::Y);
    let along = outward.dot(rotation * Vec3::Z).abs();
    if down >= GROUND_FREE_COS || (along >= GROUND_FREE_COS && down > -GROUND_FREE_COS) {
        context.solver_contacts.clear();
    }
}

impl PhysicsWorld {
    /// Pose les surfaces mobiles d'une assembly (ADR-216 D6), dans l'ordre de sa definition, toutes à la commande 0 ;
    /// remplace celles qu'elle avait. `bodies` sont ses corps, dans l'ordre de l'assembly. Chaque collider entraînant
    /// active le crochet de contact du monde.
    ///
    /// # Errors
    ///
    /// [`SurfaceError`] ; rien n'est alors posé.
    pub fn attach_moving_surfaces(
        &mut self,
        assembly: Handle,
        bodies: &[BodyId],
        specs: &[MovingSurfaceSpec],
    ) -> Result<(), SurfaceError> {
        if specs.len() > ax_model::dm::surfaces::MAX_MOVING_SURFACES {
            return Err(SurfaceError::TooMany);
        }
        let mut entries = Vec::with_capacity(specs.len());
        for spec in specs {
            let speed_ok = spec.velocity.is_finite()
                && spec.velocity.length() <= ax_model::dm::surfaces::MAX_SURFACE_SPEED;
            let angle_ok = spec.max_angle > 0.0 && spec.max_angle <= core::f32::consts::FRAC_PI_2;
            if !(speed_ok && angle_ok && spec.rotation.is_finite()) {
                return Err(SurfaceError::Invalid);
            }
            let body = *bodies.get(spec.body).ok_or(SurfaceError::UnknownBody)?;
            let rigid = self
                .inner
                .bodies
                .get(body.handle())
                .ok_or(SurfaceError::UnknownBody)?;
            let mut colliders = Vec::with_capacity(spec.colliders.len());
            for rank in &spec.colliders {
                colliders.push(
                    *rigid
                        .colliders()
                        .get(*rank)
                        .ok_or(SurfaceError::UnknownCollider)?,
                );
            }
            let rotation = spec.rotation.normalize();
            entries.push(SurfaceEntry {
                body,
                colliders,
                velocity: rotation * spec.velocity,
                up: rotation * Vec3::Y,
                cos_max: spec.max_angle.cos(),
                command: 0.0,
                ground_free: spec.ground_free,
            });
        }
        for collider in entries.iter().flat_map(|entry| &entry.colliders) {
            if let Some(collider) = self.inner.colliders.get_mut(*collider) {
                collider.set_active_hooks(
                    collider.active_hooks() | ActiveHooks::MODIFY_SOLVER_CONTACTS,
                );
            }
        }
        let key = handle_key(assembly);
        if entries.is_empty() {
            self.moving_surfaces.entries.remove(&key);
        } else {
            self.moving_surfaces.entries.insert(key, entries);
        }
        self.moving_surfaces.rebuild();
        Ok(())
    }

    /// Pose la commande de chaque surface mobile d'une assembly (`SET_MOVING_SURFACES`, ADR-216 D6), dans l'ordre de sa
    /// definition : une valeur non finie compte pour zéro, une valeur hors de [-1, 1] y est ramenée. Une commande qui
    /// change réveille les corps qui touchent la surface — et celui qui la porte —, sans quoi une caisse endormie sur un
    /// tapis arrêté n'en repartirait pas. `None` pour une assembly sans surface ou un autre nombre de commandes.
    pub fn set_surface_commands(&mut self, assembly: Handle, commands: &[f32]) -> Option<()> {
        let surfaces = self
            .moving_surfaces
            .entries
            .get_mut(&handle_key(assembly))?;
        if surfaces.len() != commands.len() {
            return None;
        }
        let mut changed: Vec<ColliderHandle> = Vec::new();
        for (surface, command) in surfaces.iter_mut().zip(commands) {
            let command = if command.is_finite() {
                command.clamp(-1.0, 1.0)
            } else {
                0.0
            };
            if surface.command.to_bits() != command.to_bits() {
                surface.command = command;
                changed.extend_from_slice(&surface.colliders);
            }
        }
        if changed.is_empty() {
            return Some(());
        }
        self.moving_surfaces.rebuild();
        // Les corps au contact, dans l'ordre des colliders puis des paires (R-1020).
        let mut woken: Vec<RigidBodyHandle> = Vec::new();
        let changed_colliders = changed.clone();
        let mut wake = |parent: RigidBodyHandle| {
            if !woken.contains(&parent) {
                woken.push(parent);
            }
        };
        for collider in changed_colliders {
            if let Some(parent) = self.inner.colliders.get(collider).and_then(|c| c.parent()) {
                wake(parent);
            }
            for pair in self.inner.narrow_phase.contact_pairs_with(collider) {
                if !pair.has_any_active_contact() {
                    continue;
                }
                for other in [pair.collider1, pair.collider2] {
                    if let Some(parent) = self.inner.colliders.get(other).and_then(|c| c.parent()) {
                        wake(parent);
                    }
                }
            }
        }
        // Les véhicules : leurs roues sont des rayons, sans contact que la boucle ci-dessus verrait (ADR-159 D3).
        let mut bounds: Option<(Vec3, Vec3)> = None;
        for collider in &changed {
            if let Some(collider) = self.inner.colliders.get(*collider) {
                let aabb = collider.compute_aabb();
                bounds = Some(bounds.map_or((aabb.mins, aabb.maxs), |(min, max)| {
                    (min.min(aabb.mins), max.max(aabb.maxs))
                }));
            }
        }
        for handle in woken {
            if let Some(body) = self.inner.bodies.get_mut(handle) {
                if !body.is_fixed() {
                    body.wake_up(true);
                }
            }
        }
        if let Some((min, max)) = bounds {
            self.wake_vehicles_near(min, max);
        }
        Some(())
    }

    /// La commande de chaque surface mobile d'une assembly, dans l'ordre de sa definition ; vide sans surface.
    #[must_use]
    pub fn surface_commands(&self, assembly: Handle) -> Vec<f32> {
        self.moving_surfaces
            .entries
            .get(&handle_key(assembly))
            .map_or_else(Vec::new, |surfaces| {
                surfaces.iter().map(|surface| surface.command).collect()
            })
    }

    /// Le nombre de surfaces mobiles d'une assembly.
    #[must_use]
    pub fn surface_count(&self, assembly: Handle) -> usize {
        self.moving_surfaces
            .entries
            .get(&handle_key(assembly))
            .map_or(0, Vec::len)
    }

    /// La vitesse de la surface mobile de ce rang, au monde, commande appliquée et sans projection ; `None` pour une
    /// surface inconnue. Ce qu'un portage (ADR-216 D7) ou un marcheur (ADR-219) ajoute à ce qu'il porte, une fois la face
    /// jugée par [`Self::surface_velocity_at`].
    #[must_use]
    pub fn moving_surface_velocity(&self, assembly: Handle, index: usize) -> Option<Vec3> {
        let surface = self
            .moving_surfaces
            .entries
            .get(&handle_key(assembly))?
            .get(index)?;
        let rotation = self
            .inner
            .bodies
            .get(surface.body.handle())?
            .position()
            .rotation;
        Some(rotation * surface.velocity * surface.command)
    }

    /// La vitesse qu'une surface mobile donne à ce qui touche `collider` sur sa face de normale sortante `outward`, au
    /// monde, projetée sur le plan de cette face ; `None` si le collider ne porte aucune surface de commande non nulle,
    /// ou si la face n'entraîne pas (ADR-216 D5). Le rayon d'une roue la lit au point qu'il touche (D6) ; un marcheur
    /// (ADR-219) la lira de même sous son pied.
    #[must_use]
    pub fn surface_velocity_at(&self, collider: ColliderHandle, outward: Vec3) -> Option<Vec3> {
        let hook = self.moving_surfaces.index.get(&collider)?;
        let rotation = self.inner.bodies.get(hook.body)?.position().rotation;
        let velocity = MovingSurfaces::velocity_of(hook, rotation, outward)?;
        Some(velocity - outward * velocity.dot(outward))
    }

    /// Oublie les surfaces que porte un corps retiré (le corps de l'assembly qui les porte part).
    pub(super) fn forget_surface_body(&mut self, id: BodyId) {
        let mut touched = false;
        self.moving_surfaces.entries.retain(|_, surfaces| {
            let count = surfaces.len();
            surfaces.retain(|surface| surface.body != id);
            touched |= surfaces.len() != count;
            !surfaces.is_empty()
        });
        if touched {
            self.moving_surfaces.rebuild();
        }
    }

    /// ADR-207 : les surfaces des assemblies `keys` passent au monde `dest`, leurs corps et leurs colliders retraduits.
    pub(super) fn transfer_surfaces(
        &mut self,
        dest: &mut PhysicsWorld,
        keys: &BTreeSet<u64>,
        bodies: &HashMap<BodyId, BodyId>,
        colliders: &HashMap<ColliderHandle, ColliderHandle>,
    ) {
        let mut moved = false;
        for key in keys {
            let Some(mut surfaces) = self.moving_surfaces.entries.remove(key) else {
                continue;
            };
            for surface in &mut surfaces {
                if let Some(mapped) = bodies.get(&surface.body) {
                    surface.body = *mapped;
                }
                for collider in &mut surface.colliders {
                    if let Some(mapped) = colliders.get(collider) {
                        *collider = *mapped;
                    }
                }
            }
            dest.moving_surfaces.entries.insert(*key, surfaces);
            moved = true;
        }
        if moved {
            self.moving_surfaces.rebuild();
            dest.moving_surfaces.rebuild();
        }
    }
}
