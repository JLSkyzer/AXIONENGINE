//! Le rebasage de l'origine flottante d'un monde (R-462, ADR-207 D2).
//!
//! Rebaser, c'est translater **tout** l'état local du monde d'un même vecteur, celui qui sépare l'ancienne origine de
//! la nouvelle, sans rien réveiller ni endormir et sans toucher aux vitesses. L'inventaire de cet état, relevé au code
//! le 2026-12-13 (ADR-207, précision de la tranche 1) :
//!
//! - dans `rapier` : la pose de chaque corps (assemblies, tuiles fixes, ancrages au monde des attaches, proxies
//!   d'entités, capteurs), sa pose suivante (cible d'un corps cinématique), son centre de masse au monde, la pose de
//!   chaque collider et sa feuille dans la phase large — le correctif P6 de `rapier`
//!   ([`axion_translate`](rapier3d::prelude::PhysicsWorld::axion_translate)), parce que `set_position` réveillerait
//!   tout ce qui touche un collider déplacé ;
//! - chez AXION : la dernière pose valide de chaque corps (R-181), la fenêtre FM-22 (départ et dernière position), les
//!   poses où mener les corps figés qui attendent leur sous-pas (ADR-183 D4), les volumes de fluide localisés et leurs
//!   boîtes englobantes, et l'ancrage et le bout du rayon de chaque roue, que rapportent `vehicle_wheels` et l'overlay.
//!
//! N'ont pas à suivre : ce qui est relatif à un corps (repères des joints, colliders, sockets, boîtes des tuiles
//! relatives à leur section, points d'application des forces), les vitesses, ce qui se refait à chaque sous-pas avant
//! d'être lu (mouvement d'avant sous-pas de R-615, contacts des roues, impulsions de roue en attente, proxies
//! d'entités redéclarés à chaque tick), et ce qui est déjà en coordonnées du monde — l'altitude de la surface du
//! fluide de dimension, comparée en `f64` au monde, et le point des événements, recomposé à leur création.

use super::PhysicsWorld;
use ax_math::{DVec3, FloatingOrigin, Vec3};

/// Pourquoi un rebasage a été refusé. Rien n'a changé.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RebaseError {
    /// La nouvelle origine n'est pas finie.
    NotFinite,
    /// L'écart entre les deux origines n'est pas un `f32` exact : la translation arrondirait chaque position d'une
    /// quantité qui dépendrait de l'écart. Deux origines multiples de 16 à moins de 2²⁸ blocs l'une de l'autre — deux
    /// fois la taille d'un monde Minecraft — le sont toujours.
    Inexact,
    /// Le monde `rapier` porte des multicorps, que le correctif P6 ne translate pas ; AXION n'en crée aucun.
    Multibodies,
}

impl PhysicsWorld {
    /// L'origine flottante du monde : `monde = origine + local` (R-462).
    #[must_use]
    pub fn origin(&self) -> FloatingOrigin {
        self.origin
    }

    /// La position locale du corps racine de chaque assembly dont un corps dynamique est éveillé, dans l'ordre des
    /// assemblies (R-1020) : avec les observateurs, ce qui fait la zone d'une grappe (ADR-207 D1).
    ///
    /// La racine, et non chaque corps : une pièce arrachée qui tombe dans le vide appartient encore à son assembly, et son
    /// poids dans la zone emportait l'origine à des kilomètres de tout ce qui se joue (T-1714).
    #[must_use]
    pub fn awake_assembly_positions(&self) -> Vec<Vec3> {
        let body = |id: &crate::body::BodyId| self.inner.bodies.get(id.handle());
        self.members
            .values()
            .filter(|members| {
                members
                    .iter()
                    .filter_map(body)
                    .any(|body| body.is_dynamic() && !body.is_sleeping())
            })
            .filter_map(|members| members.first().and_then(body))
            .map(|body| body.translation())
            .collect()
    }

    /// Déplace l'origine flottante sur `origin` et translate tout l'état local du monde de l'écart (ADR-207 D2) :
    /// chaque position du monde reste où elle était, à l'arrondi `f32` près de sa nouvelle coordonnée locale ;
    /// vitesses, sommeils, contacts et joints sont gardés. À appeler entre deux pas, jamais pendant un.
    ///
    /// # Errors
    /// [`RebaseError`] si l'origine n'est pas finie, si l'écart n'est pas un `f32` exact, ou si le monde porte des
    /// multicorps ; rien n'a alors changé.
    pub fn rebase(&mut self, origin: DVec3) -> Result<(), RebaseError> {
        if !origin.is_finite() {
            return Err(RebaseError::NotFinite);
        }
        let exact = self.origin.origin() - origin;
        let shift = exact.as_vec3();
        if shift.as_dvec3() != exact {
            return Err(RebaseError::Inexact);
        }
        if shift == Vec3::ZERO {
            return Ok(());
        }
        self.inner
            .axion_translate(shift)
            .map_err(|_| RebaseError::Multibodies)?;
        self.origin = FloatingOrigin::new(origin);

        for pose in self.last_valid.values_mut() {
            pose.translation += shift;
        }
        for watch in self.stack_watch.values_mut() {
            watch.start += shift;
            watch.last += shift;
        }
        for target in self.frozen_targets.values_mut().flatten() {
            target.from.translation += shift;
            target.to.translation += shift;
        }
        for section in self.fluid_volumes.values_mut() {
            section.min += shift;
            section.max += shift;
            for volume in &mut section.volumes {
                volume.min += shift;
                volume.max += shift;
            }
        }
        for vehicle in &mut self.vehicles {
            vehicle.shift(shift);
        }
        Ok(())
    }
}
