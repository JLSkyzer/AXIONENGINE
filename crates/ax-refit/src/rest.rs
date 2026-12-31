//! La collision au repos d'une definition : ce que toutes ses assemblies partagent.

use ax_math::{Quat, Vec3};
use ax_physics::{BodyCollider, PreparedBody, Shape};
use std::sync::OnceLock;

/// La part d'un collider : c'est dans son repère, rigide et en mètres, que ses régions sont écrites (ADR-245 D6).
#[derive(Debug, Clone, PartialEq)]
pub struct RestPart {
    /// Le rang que `DeformRegionDesc.part` nomme.
    pub index: u16,
    /// Les rangs des régions qu'il suit, quand l'asset les porte ; sans elles, toutes celles de la part `index`.
    pub regions: Option<Vec<u16>>,
    /// L'origine de la part dans le repère du corps.
    pub translation: Vec3,
    /// Son orientation dans ce repère.
    pub rotation: Quat,
}

/// La forme de rechange d'un collider, à partir d'une étape de dommage (R-1275).
#[derive(Debug, Clone, PartialEq)]
pub struct StageShape {
    /// L'étape, voir [`ax_model::dm::damage::part_stage`].
    pub stage: u8,
    /// La forme, dans le repère du collider qu'elle remplace.
    pub shape: Shape,
}

/// Un collider au repos.
#[derive(Debug, Clone, PartialEq)]
pub struct RestCollider {
    /// Sa forme, sa pose et son matériau, tels que la création les pose.
    pub collider: BodyCollider,
    /// Sa part ; sans elle, il ne se refait pas.
    pub part: Option<RestPart>,
    /// `REFITTABLE`, sans `NO_REFIT` (R-1272).
    pub refittable: bool,
    /// Les rangs des formes filles d'un composé qui portent `NO_REFIT` : elles restent telles quelles.
    pub kept_children: Vec<usize>,
    /// Ses formes de rechange, étapes croissantes (R-1275) ; sa part dit l'étape.
    pub stages: Vec<StageShape>,
}

impl RestCollider {
    /// Le rang de la forme de rechange que l'étape `stage` appelle : la dernière qu'elle atteint. `None` : la forme de repos.
    #[must_use]
    pub fn stage_shape(&self, stage: u8) -> Option<usize> {
        self.stages.iter().rposition(|own| own.stage <= stage)
    }
}

/// Les colliders de chaque corps d'une definition, au repos.
#[derive(Debug)]
pub struct RestAssembly {
    bodies: Vec<Vec<RestCollider>>,
    prepared: OnceLock<Vec<PreparedBody>>,
}

impl RestAssembly {
    /// Réunit les corps, dans l'ordre de la definition. `None` si aucun collider ne se refait ni n'a de forme de rechange : l'assembly
    /// n'a rien à suivre.
    #[must_use]
    pub fn new(bodies: Vec<Vec<RestCollider>>) -> Option<Self> {
        bodies
            .iter()
            .flatten()
            .any(|c| c.part.is_some() && (c.refittable || !c.stages.is_empty()))
            .then_some(Self {
                bodies,
                prepared: OnceLock::new(),
            })
    }

    /// Un collider au moins a une forme de rechange (R-1275).
    #[must_use]
    pub fn staged(&self) -> bool {
        let mut all = self.bodies.iter().flatten();
        all.any(|rest| !rest.stages.is_empty())
    }

    /// Les colliders de chaque corps.
    #[must_use]
    pub fn bodies(&self) -> &[Vec<RestCollider>] {
        &self.bodies
    }

    /// Les formes de repos, prêtes pour le balayage d'une boîte.
    pub(crate) fn prepared(&self) -> &[PreparedBody] {
        self.prepared.get_or_init(|| {
            self.bodies
                .iter()
                .map(|colliders| {
                    let colliders: Vec<BodyCollider> =
                        colliders.iter().map(|c| c.collider.clone()).collect();
                    PreparedBody::new(&colliders)
                })
                .collect()
        })
    }
}
