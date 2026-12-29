//! Table des matériaux physiques de la session (DM-07, ADR-149).
//!
//! Java la pousse par `SET_PHYSICS_MATERIALS` ; un matériau y garde son rang pour la session,
//! et c'est ce rang que portent les colliders, les tuiles et les événements.

use crate::body::ContactMaterial;
use crate::damage::DamageMaterial;
use ax_model::dm::physics::PhysicsMaterial;

/// Ce que l'indentation lit d'un matériau (13.3bis) : sans table, ou sans matériau, l'acier générique du moteur.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct ImpactMaterial {
    /// `hardness_pressure`, en pascals.
    pub hardness: f32,
    /// `energy_absorption`, la part de l'énergie gardée en déformation et dommage, dans `[0, 1]`.
    pub absorption: f32,
    /// `indenter_radius_ref`, en mètres.
    pub indenter_radius: f32,
}

impl Default for ImpactMaterial {
    fn default() -> Self {
        Self {
            hardness: 7.5e8,
            absorption: 0.5,
            indenter_radius: 0.05,
        }
    }
}

impl ImpactMaterial {
    /// Une valeur absente, nulle ou non finie prend celle de l'acier générique ; l'absorption nulle, elle, se déclare.
    fn from_table(material: &PhysicsMaterial) -> Self {
        let generic = Self::default();
        let positive = |value: f32, fallback: f32| {
            if value.is_finite() && value > 0.0 {
                value
            } else {
                fallback
            }
        };
        Self {
            hardness: positive(material.hardness_pressure, generic.hardness),
            absorption: if material.energy_absorption.is_finite() {
                material.energy_absorption.clamp(0.0, 1.0)
            } else {
                generic.absorption
            },
            indenter_radius: positive(material.indenter_radius_ref, generic.indenter_radius),
        }
    }
}

/// La table des matériaux de la session, réduite à ce que la simulation consomme : le groupe
/// CONTACT de chaque entrée, assaini, et ce que l'indentation en lit.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct MaterialTable {
    entries: Vec<ContactMaterial>,
    impacts: Vec<ImpactMaterial>,
    damage: Vec<DamageMaterial>,
}

impl MaterialTable {
    /// La table des entrées DM-07 reçues, dans leur ordre : l'index d'un matériau est son rang.
    /// Au-delà de `u16::MAX` entrées, le reste est ignoré : `0xFFFF` dit « aucun matériau ».
    #[must_use]
    pub fn from_dm(materials: &[PhysicsMaterial]) -> Self {
        let entries = materials
            .iter()
            .zip(0..u16::MAX)
            .map(|(material, index)| ContactMaterial::from_table(material, index))
            .collect();
        let impacts = materials
            .iter()
            .take(usize::from(u16::MAX))
            .map(ImpactMaterial::from_table)
            .collect();
        let damage = materials
            .iter()
            .take(usize::from(u16::MAX))
            .map(DamageMaterial::from_table)
            .collect();
        Self {
            entries,
            impacts,
            damage,
        }
    }

    /// Le contact de l'index `index` ; un index hors de la table — aucun matériau, ou une table
    /// pas encore reçue — rend le contact neutre qui le garde, pour la table suivante.
    #[must_use]
    pub fn resolve(&self, index: u16) -> ContactMaterial {
        self.entries
            .get(usize::from(index))
            .copied()
            .unwrap_or_else(|| ContactMaterial::unresolved(index))
    }

    /// Ce que l'indentation lit de chaque entrée, dans leur ordre.
    pub(crate) fn impact_entries(&self) -> &[ImpactMaterial] {
        &self.impacts
    }

    /// Ce que C-35 lit de chaque entrée, dans leur ordre.
    pub(crate) fn damage_entries(&self) -> &[DamageMaterial] {
        &self.damage
    }

    /// Nombre d'entrées.
    #[must_use]
    pub fn len(&self) -> usize {
        self.entries.len()
    }

    /// Vrai si aucune table n'a été reçue.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }
}
