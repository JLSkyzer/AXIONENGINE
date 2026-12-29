//! Une région de déformation prête à servir : sa grille, sa loi, ses ancrages.

use ax_det::{DentLaw, DentMaterial, Lattice};
use ax_model::dm::integrity::DeformRegionDesc;

/// Régions d'une definition au plus : le rang voyage en `u16`, dont la dernière valeur dit « aucune ».
pub const MAX_REGIONS: usize = u16::MAX as usize;

/// Ce que le champ lit d'un matériau (DM-07).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformMaterial {
    /// Les grandeurs du noyau.
    pub dent: DentMaterial,
    /// Retour élastique, en fraction par seconde.
    pub damping: f32,
}

/// Un sommet qui peut porter un résidu (`Q-3` et au-delà).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Sample {
    /// Rang du sommet dans l'asset.
    pub vertex: u32,
    /// Sa position au repos, dans l'espace de la part.
    pub position: [f32; 3],
}

/// Ce qui empêche une région de servir (`E-8010`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RegionError {
    /// Résolution, boîte ou orientation hors bornes.
    Lattice,
    /// `node_count` n'est pas le produit des résolutions.
    NodeCount,
    /// Le masque d'ancrages n'a pas un bit par nœud.
    Anchors,
    /// Épaisseur, déplacement maximal ou matériau hors bornes.
    Law,
    /// Trop de régions.
    Count,
    /// Des sommets de résidu dont les rangs ne croissent pas, ou une position non finie.
    Samples,
}

impl core::fmt::Display for RegionError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str(match self {
            RegionError::Lattice => "grille de région dégénérée",
            RegionError::NodeCount => "nombre de nœuds incohérent avec la résolution",
            RegionError::Anchors => "masque d'ancrages de mauvaise taille",
            RegionError::Law => "épaisseur, déplacement maximal ou matériau de région hors bornes",
            RegionError::Count => "trop de régions",
            RegionError::Samples => "sommets de résidu incohérents",
        })
    }
}

impl core::error::Error for RegionError {}

/// Une région jugée.
#[derive(Debug, Clone, PartialEq)]
pub struct RegionDef {
    pub(crate) part: u16,
    pub(crate) lattice: Lattice,
    pub(crate) law: DentLaw,
    pub(crate) damping: f32,
    anchors: Vec<u64>,
    pub(crate) samples: Vec<Sample>,
}

impl RegionDef {
    /// Juge une région, son matériau et ses ancrages : un bit par nœud, dans l'ordre des nœuds, le premier au bit de
    /// poids faible du premier octet.
    ///
    /// # Erreurs
    ///
    /// [`RegionError`] nomme ce qui ne va pas ; rien n'est ramené en silence.
    pub fn new(
        desc: &DeformRegionDesc,
        material: &DeformMaterial,
        anchors: &[u8],
    ) -> Result<Self, RegionError> {
        let lattice = Lattice::new(desc.res, desc.obb_center, desc.obb_half, desc.obb_rot)
            .ok_or(RegionError::Lattice)?;
        if desc.node_count != desc.expected_node_count() {
            return Err(RegionError::NodeCount);
        }
        let nodes = lattice.node_count();
        if anchors.len() != nodes.div_ceil(8) {
            return Err(RegionError::Anchors);
        }
        let law = DentLaw::new(&material.dent, desc.thickness, desc.max_disp, &lattice)
            .filter(|law| law.max_disp() <= lattice.extent())
            .ok_or(RegionError::Law)?;
        if !(0.0..=f32::MAX).contains(&material.damping) {
            return Err(RegionError::Law);
        }
        let mut words = vec![0u64; nodes.div_ceil(64)];
        for node in 0..nodes {
            if anchors[node / 8] >> (node % 8) & 1 == 1 {
                words[node / 64] |= 1 << (node % 64);
            }
        }
        Ok(Self {
            part: desc.part,
            lattice,
            law,
            damping: material.damping,
            anchors: words,
            samples: Vec::new(),
        })
    }

    /// Donne les sommets qui peuvent porter un résidu, rangs croissants.
    ///
    /// # Erreurs
    ///
    /// [`RegionError::Samples`].
    pub fn with_samples(mut self, samples: Vec<Sample>) -> Result<Self, RegionError> {
        let ordered = samples.windows(2).all(|p| p[0].vertex < p[1].vertex);
        let finite = samples
            .iter()
            .all(|s| s.position.iter().all(|c| c.is_finite()));
        if !ordered || !finite {
            return Err(RegionError::Samples);
        }
        self.samples = samples;
        Ok(self)
    }

    /// La part que la région couvre.
    #[must_use]
    pub const fn part(&self) -> u16 {
        self.part
    }

    /// Sa grille.
    #[must_use]
    pub const fn lattice(&self) -> &Lattice {
        &self.lattice
    }

    /// Sa loi.
    #[must_use]
    pub const fn law(&self) -> &DentLaw {
        &self.law
    }

    /// Un nœud ancré ne bouge jamais (T-818).
    #[must_use]
    pub fn anchored(&self, node: usize) -> bool {
        self.anchors[node / 64] >> (node % 64) & 1 == 1
    }
}

/// Les régions d'une definition, dans l'ordre de leurs rangs. Partagée par toutes ses assemblies.
#[derive(Debug, Clone, PartialEq)]
pub struct DeformDefinition {
    regions: Vec<RegionDef>,
}

impl DeformDefinition {
    /// Réunit des régions.
    ///
    /// # Erreurs
    ///
    /// [`RegionError::Count`] sans région, ou au-delà de [`MAX_REGIONS`].
    pub fn new(regions: Vec<RegionDef>) -> Result<Self, RegionError> {
        if regions.is_empty() || regions.len() > MAX_REGIONS {
            return Err(RegionError::Count);
        }
        Ok(Self { regions })
    }

    /// Les régions.
    #[must_use]
    pub fn regions(&self) -> &[RegionDef] {
        &self.regions
    }

    /// Leur nombre.
    #[must_use]
    pub fn region_count(&self) -> u16 {
        self.regions.len() as u16
    }
}
