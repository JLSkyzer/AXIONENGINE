//! La forme d'un collider remplacée en cours de partie (C-45, ADR-238) : ce que le refit de la collision déformée demande au
//! monde. Un changement de forme, jamais une impulsion (R-1270).

use super::{half_thinnest_extent, shared_shape_of, PhysicsWorld};
use crate::body::{BodyError, BodyId, CompoundPart, Shape};
use ax_math::{DMat3, DVec3, Vec3};
use rapier3d::parry::mass_properties::MassProperties;
use rapier3d::prelude::{ColliderHandle, Pose as RapierPose, SharedShape};

/// Une forme de collision construite, propre à un collider d'une assembly.
#[derive(Clone)]
pub struct RefitShape(SharedShape);

impl std::fmt::Debug for RefitShape {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("RefitShape")
            .field("pieces", &self.pieces())
            .finish()
    }
}

impl RefitShape {
    /// La forme de repos, telle que la création l'a posée.
    ///
    /// # Errors
    ///
    /// Celles de la création d'un corps.
    pub fn rest(shape: &Shape) -> Result<Self, BodyError> {
        shared_shape_of(shape).map(Self)
    }

    /// L'enveloppe de chaque nuage de `hulls`, dans le repère du collider, et les formes de `kept` telles quelles : une seule
    /// enveloppe si elle est seule, un composé sinon. Jamais un trimesh (INV-13).
    ///
    /// # Errors
    ///
    /// [`BodyError::DegenerateConvexHull`] : un nuage sans volume ; [`BodyError::EmptyCompound`] : rien ;
    /// [`BodyError::CompoundTooManyParts`] : plus de 64 formes.
    pub fn carved(hulls: &[Vec<Vec3>], kept: &[CompoundPart]) -> Result<Self, BodyError> {
        let count = hulls.len() + kept.len();
        if count == 0 {
            return Err(BodyError::EmptyCompound);
        }
        if count > crate::body::MAX_COMPOUND_PARTS {
            return Err(BodyError::CompoundTooManyParts);
        }
        let mut parts = Vec::with_capacity(count);
        for cloud in hulls {
            let hull = SharedShape::convex_hull(cloud).ok_or(BodyError::DegenerateConvexHull)?;
            let volume = hull.mass_properties(1.0).mass();
            if !(volume > 0.0 && volume.is_finite()) {
                return Err(BodyError::DegenerateConvexHull);
            }
            parts.push((RapierPose::IDENTITY, hull));
        }
        if let ([(_, only)], []) = (parts.as_slice(), kept) {
            return Ok(Self(only.clone()));
        }
        for part in kept {
            parts.push((
                RapierPose::from_parts(part.translation, part.rotation),
                shared_shape_of(&part.shape)?,
            ));
        }
        Ok(Self(SharedShape::compound(parts)))
    }

    /// Le nombre de convexes.
    #[must_use]
    pub fn pieces(&self) -> usize {
        self.0
            .as_compound()
            .map_or(1, |compound| compound.shapes().len())
    }

    pub(crate) fn shared(&self) -> &SharedShape {
        &self.0
    }
}

/// Ce que pèse un collider refait : ses propriétés de repos, celles qu'il porte, et le volume auquel elles ont été calculées.
#[derive(Debug, Clone, Copy)]
pub(crate) struct RefitMass {
    rest: MassProperties,
    rest_volume: f32,
    pub(super) held: MassProperties,
    volume: f32,
}

/// Masse, moment du premier ordre et inertie autour de l'origine du corps : des sommes, qui se retranchent sans perte.
#[derive(Debug, Clone, Copy)]
struct Moments {
    mass: f64,
    first: DVec3,
    second: DMat3,
}

fn spread(offset: DVec3, mass: f64) -> DMat3 {
    let outer = DMat3::from_cols(offset * offset.x, offset * offset.y, offset * offset.z);
    (DMat3::from_diagonal(DVec3::splat(offset.length_squared())) - outer) * mass
}

impl Moments {
    fn of(properties: &MassProperties) -> Self {
        let mass = f64::from(properties.mass());
        let centre = properties.local_com.as_dvec3();
        Self {
            mass,
            first: centre * mass,
            second: properties.reconstruct_inertia_matrix().as_dmat3() + spread(centre, mass),
        }
    }

    fn replace(self, old: Self, new: Self) -> Self {
        Self {
            mass: self.mass - old.mass + new.mass,
            first: self.first - old.first + new.first,
            second: self.second - old.second + new.second,
        }
    }

    fn properties(self) -> MassProperties {
        let centre = self.first / self.mass;
        MassProperties::with_inertia_matrix(
            centre.as_vec3(),
            self.mass as f32,
            (self.second - spread(centre, self.mass)).as_mat3(),
        )
    }
}

impl PhysicsWorld {
    /// Remplace la forme du collider `index` d'un corps. Sa pose, sa vitesse, son sommeil et celui de ses voisins ne
    /// changent pas (R-1270) ; les requêtes voient la forme aussitôt (R-652).
    ///
    /// La masse du collider se garde. Quand son volume a varié de plus de `mass_threshold` (une fraction) depuis le dernier
    /// calcul, son centre et son inertie se recalculent sur la forme nouvelle à masse égale, et ceux du corps avec. `rest` dit
    /// que la forme est celle de repos : ses propriétés de repos reviennent telles quelles. Un corps dont l'auteur a déclaré la
    /// masse garde la sienne (R-622).
    ///
    /// Faux si le corps ou le collider n'existent pas.
    pub fn refit_collider(
        &mut self,
        id: BodyId,
        index: usize,
        shape: &RefitShape,
        rest: bool,
        mass_threshold: f32,
    ) -> bool {
        let Some(body) = self.inner.bodies.get(id.handle()) else {
            return false;
        };
        let Some(handle) = body.colliders().get(index).copied() else {
            return false;
        };
        let dynamic = body.is_dynamic();
        if self.inner.colliders.get(handle).is_none() {
            return false;
        }
        let before = self.refit_mass_of(handle);
        let volume = shape.shared().mass_properties(1.0).mass();
        let after = if rest {
            RefitMass {
                held: before.rest,
                volume: before.rest_volume,
                ..before
            }
        } else if volume > 0.0
            && (volume - before.volume).abs() > mass_threshold * before.volume
            && before.held.mass() > 0.0
        {
            RefitMass {
                held: shape.shared().mass_properties(before.held.mass() / volume),
                volume,
                ..before
            }
        } else {
            before
        };
        let composed = self.mass_origins.contains_key(&id);
        if rest && !composed {
            self.refit_masses.remove(&handle);
        } else {
            self.refit_masses.insert(handle, after);
        }

        let collider = &mut self.inner.colliders[handle];
        collider.axion_set_shape(shape.shared().clone());
        let local = collider
            .position_wrt_parent()
            .copied()
            .unwrap_or(RapierPose::IDENTITY);
        // Réunie dans l'origine du corps, la masse n'est plus portée par le collider.
        if !composed {
            collider.set_mass_properties(after.held);
        }
        let aabb = collider.compute_aabb();
        self.inner
            .broad_phase
            .set_aabb(&self.inner.integration_parameters, handle, aabb);
        // Taillé en plusieurs morceaux, le collider a des jointures.
        self.judge_seams(id.handle());

        if dynamic {
            if before.held != after.held {
                if composed {
                    let origin = Moments::of(&self.mass_origins[&id]).replace(
                        Moments::of(&before.held.transform_by(&local)),
                        Moments::of(&after.held.transform_by(&local)),
                    );
                    self.mass_origins.insert(id, origin.properties());
                    let colliders = self.inner.bodies[id.handle()].colliders().to_vec();
                    self.compose_body_mass(id, &colliders, false);
                } else {
                    self.inner.bodies[id.handle()]
                        .recompute_mass_properties_from_colliders(&self.inner.colliders);
                }
            }
            self.refresh_ccd_threshold(id);
        }
        true
    }

    /// Ce que pèse un collider, d'après ce qu'on en a retenu ou, la première fois, d'après sa forme de repos.
    fn refit_mass_of(&self, handle: ColliderHandle) -> RefitMass {
        if let Some(known) = self.refit_masses.get(&handle) {
            return *known;
        }
        let collider = &self.inner.colliders[handle];
        let held = collider.mass_properties();
        let volume = collider.volume();
        RefitMass {
            rest: held,
            rest_volume: volume,
            held,
            volume,
        }
    }

    /// Retient ce que pèsent les colliders d'un corps avant que leur masse passe dans son origine : un refit la corrigera.
    pub(super) fn keep_collider_masses(&mut self, colliders: &[ColliderHandle]) {
        for handle in colliders {
            if self.inner.colliders.get(*handle).is_some() {
                let kept = self.refit_mass_of(*handle);
                self.refit_masses.insert(*handle, kept);
            }
        }
    }

    /// Le seuil de CCD d'un corps suit la plus fine de ses formes (5.23).
    fn refresh_ccd_threshold(&mut self, id: BodyId) {
        let threshold = self.inner.bodies[id.handle()]
            .colliders()
            .iter()
            .filter_map(|handle| self.inner.colliders.get(*handle))
            .map(|collider| half_thinnest_extent(collider.shape()))
            .fold(f32::INFINITY, f32::min);
        if threshold.is_finite() {
            self.ccd_threshold.insert(id, threshold);
        }
    }
}
