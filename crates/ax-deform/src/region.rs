//! Une région de déformation prête à servir : sa grille, sa loi, ses ancrages.

use crate::compiled::anchor_mask;
use crate::task::units;
use crate::tear::{cell_count, reach};
use ax_asset::deform::Affine;
use ax_det::dent::stiffness_spread;
use ax_det::{Dent, DentLaw, DentMaterial, ImpactCodes, KernelImpact, Lattice, QuantizedImpact};
use ax_model::dm::integrity::{region_flags, DeformRegionDesc};
use ax_model::dm::physics::PhysicsMaterial;

/// Régions d'une definition au plus : le rang voyage en `u16`, dont la dernière valeur dit « aucune ».
pub const MAX_REGIONS: usize = u16::MAX as usize;

/// Ce que le champ lit d'un matériau (DM-07).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformMaterial {
    /// Les grandeurs du noyau.
    pub dent: DentMaterial,
    /// Retour élastique, en fraction par seconde.
    pub damping: f32,
    /// Part du déplacement élastique qui se voit et revient, dans `[0, 1]` ; le reste se perd dans la matière (11.3). Elle ne touche
    /// pas au champ plastique.
    pub elasticity: f32,
    /// Contrainte de rupture, en pascals (R-1281).
    pub fracture_strength: f32,
}

impl From<&PhysicsMaterial> for DeformMaterial {
    /// Ce que le champ lit d'une entrée de la table (11.3). Le module apparent élargit ou resserre l'étalement déclaré.
    fn from(entry: &PhysicsMaterial) -> Self {
        Self {
            dent: DentMaterial {
                hardness_pressure: entry.hardness_pressure,
                deformation_resistance: entry.deformation_resistance,
                spread_factor: entry.spread_factor * stiffness_spread(entry.stiffness),
                thickness_spread: entry.thickness_spread,
                yield_strength: entry.yield_strength,
                plasticity: entry.plasticity,
            },
            damping: entry.damping,
            elasticity: entry.elasticity,
            fracture_strength: entry.fracture_strength,
        }
    }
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
    name_hash: u64,
    pub(crate) lattice: Lattice,
    pub(crate) law: DentLaw,
    pub(crate) damping: f32,
    pub(crate) elasticity: f32,
    pub(crate) fracture: f32,
    flags: u8,
    root_node: u32,
    anchors: Vec<u64>,
    held: bool,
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
        let fracture = material.fracture_strength;
        if !((0.0..=f32::MAX).contains(&material.damping)
            && (0.0..=1.0).contains(&material.elasticity)
            && fracture > 0.0
            && fracture.is_finite())
        {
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
            name_hash: desc.name_hash,
            lattice,
            law,
            damping: material.damping,
            elasticity: material.elasticity,
            fracture,
            flags: desc.flags,
            root_node: desc.root_node,
            anchors: words,
            held: false,
            samples: Vec::new(),
        })
    }

    /// Juge une région dont les ancrages sont dans une table commune, à `desc.anchor_mask_offset`, et lui donne ses sommets : ce
    /// que portent une section `DEFM` et une commande `SET_DEFORM_REGIONS`.
    ///
    /// # Erreurs
    ///
    /// [`RegionError`].
    pub fn from_table(
        desc: &DeformRegionDesc,
        material: &DeformMaterial,
        anchors: &[u8],
        samples: Vec<Sample>,
    ) -> Result<Self, RegionError> {
        let mask = anchor_mask(desc, anchors).ok_or(RegionError::Anchors)?;
        Self::new(desc, material, mask)?.with_samples(samples)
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

    /// L'empreinte de son nom (CAP-38) : ce que la sauvegarde retient pour la retrouver si la definition change.
    #[must_use]
    pub const fn name_hash(&self) -> u64 {
        self.name_hash
    }

    /// Sa grille.
    #[must_use]
    pub const fn lattice(&self) -> &Lattice {
        &self.lattice
    }

    /// Sa pièce est rigide (`no_deform`, R-595) : tous ses nœuds sont tenus, aucun choc ne s'y met en attente.
    #[must_use]
    pub const fn held(&self) -> bool {
        self.held
    }

    /// Tient la région de partout. Un nœud ancré ne bouge jamais (T-818) : le champ, le rejeu et la sauvegarde n'ont rien d'autre à
    /// savoir.
    fn hold(&mut self) {
        self.held = true;
        self.anchors.fill(u64::MAX);
        self.samples.clear();
    }

    /// Sa loi.
    #[must_use]
    pub const fn law(&self) -> &DentLaw {
        &self.law
    }

    /// Ses sommets, rangs croissants.
    #[must_use]
    pub fn samples(&self) -> &[Sample] {
        &self.samples
    }

    /// La région peut se déchirer (`ALLOW_TEAR`, R-1280).
    #[must_use]
    pub const fn tearable(&self) -> bool {
        self.flags & region_flags::ALLOW_TEAR != 0
    }

    /// Carré de la distance d'un point à la boîte, nul dedans.
    #[must_use]
    pub fn distance2(&self, point: [f32; 3]) -> f32 {
        let at = units(&self.lattice, point);
        (0..3)
            .map(|axis| {
                let end = f32::from(self.lattice.res()[axis] - 1);
                let beyond = (at[axis] - at[axis].max(0.0).min(end)) * self.lattice.cell()[axis];
                beyond * beyond
            })
            .sum()
    }

    /// Ses cellules.
    #[must_use]
    pub fn cell_count(&self) -> usize {
        cell_count(self.lattice.res())
    }

    /// Un nœud ancré ne bouge jamais (T-818).
    #[must_use]
    pub fn anchored(&self, node: usize) -> bool {
        self.anchors[node / 64] >> (node % 64) & 1 == 1
    }
}

/// Où une région est dans l'asset au repos, et le corps qui la porte : ce qu'il faut pour qu'un choc trouve les pièces d'à côté
/// (amendement A415).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RegionPlace {
    /// De l'espace de la région à celui de l'asset, un repère rigide.
    pub to_asset: Affine,
    /// Et retour.
    pub to_region: Affine,
    /// Le corps rigide qui la porte : deux régions du même corps gardent leurs places l'une par rapport à l'autre.
    pub body: u32,
}

/// Les pièces d'à côté qu'un choc creuse au plus, en plus de celle qu'il frappe et de ses tuiles : les plus touchées.
pub const MAX_NEIGHBOURS: usize = 32;

/// Les régions d'une definition, dans l'ordre de leurs rangs. Partagée par toutes ses assemblies.
#[derive(Debug, Clone, PartialEq)]
pub struct DeformDefinition {
    regions: Vec<RegionDef>,
    /// La place de chaque région ; vide quand personne ne les a dites. Une région sans place n'a pas de voisine.
    places: Vec<Option<RegionPlace>>,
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
        Ok(Self {
            regions,
            places: Vec::new(),
        })
    }

    /// Dit où sont les régions, une place par région : un choc creuse alors aussi les pièces d'à côté ([`copies`](Self::copies)).
    ///
    /// # Erreurs
    ///
    /// [`RegionError::Count`] si les places ne vont pas aux régions.
    pub fn with_places(mut self, places: Vec<Option<RegionPlace>>) -> Result<Self, RegionError> {
        if places.len() != self.regions.len() {
            return Err(RegionError::Count);
        }
        self.places = places;
        Ok(self)
    }

    /// Rend rigides les régions que `rigid` désigne par leur rang (R-595) : elles gardent leur rang, que les deux côtés et le rendu
    /// partagent, et ne se creusent plus.
    #[must_use]
    pub fn with_rigid(mut self, rigid: impl Fn(usize) -> bool) -> Self {
        for (rank, region) in self.regions.iter_mut().enumerate() {
            if rigid(rank) {
                region.hold();
            }
        }
        self
    }

    /// Ce qu'un choc creuse (ADR-245 D7, amendement A415) : une copie pour sa région, une pour chaque tuile de la même pièce qu'il
    /// atteint, puis une pour chaque autre pièce du **même corps** à sa portée, vue de son repère, [`MAX_NEIGHBOURS`] au plus.
    ///
    /// Un pare-chocs percuté ne s'enfonce pas seul dans une carrosserie intacte. Chaque pièce cède selon son propre matériau. Ce
    /// qu'un joint détache (une porte, une benne) n'est pas creusé : sa place au repos n'est pas forcément la sienne.
    ///
    /// Une pièce rigide n'en reçoit pas ; ce qui la touche se creuse quand même. Vide si la région est hors de la table, ou si rien de
    /// ce qu'il atteint ne se déforme.
    #[must_use]
    pub fn copies(&self, impact: &QuantizedImpact) -> Vec<QuantizedImpact> {
        let struck = impact.codes().region;
        let mut tiles = Vec::new();
        self.touched(struck, &impact.kernel(), &mut tiles);
        // Les mêmes entiers, une autre région : le jugement d'un impact n'y change rien.
        let mut out: Vec<QuantizedImpact> = tiles
            .into_iter()
            .filter(|region| !self.regions[usize::from(*region)].held)
            .filter_map(|region| {
                let codes = ImpactCodes {
                    region,
                    ..*impact.codes()
                };
                QuantizedImpact::from_codes(codes).ok()
            })
            .collect();
        let Some(Some(from)) = self.places.get(usize::from(struck)) else {
            return out;
        };
        let hit = &self.regions[usize::from(struck)];
        let mut beside: Vec<(f32, QuantizedImpact)> = Vec::new();
        for (rank, (region, place)) in self.regions.iter().zip(&self.places).enumerate() {
            let tile_of_hit = region.flags & hit.flags & region_flags::TILED != 0
                && (region.part, region.root_node) == (hit.part, hit.root_node);
            let Some(to) = place.filter(|place| place.body == from.body) else {
                continue;
            };
            if rank == usize::from(struck) || tile_of_hit || region.held {
                continue;
            }
            let seen = impact.seen_from(
                rank as u16,
                |p| through(&to.to_region, through(&from.to_asset, p)),
                |d| turned(&to.to_region, turned(&from.to_asset, d)),
            );
            // Un point que le format ne sait plus écrire est à des kilomètres : la pièce n'est pas à portée.
            let Ok(seen) = seen else { continue };
            let weight = reach(region, &Dent::new(&seen.kernel(), &region.law));
            if weight > 0.0 {
                beside.push((weight, seen));
            }
        }
        // Les plus touchées d'abord, le plus petit rang à égalité.
        beside.sort_by(|a, b| b.0.total_cmp(&a.0));
        out.extend(
            beside
                .into_iter()
                .take(MAX_NEIGHBOURS)
                .map(|(_, seen)| seen),
        );
        out
    }

    /// Les régions.
    #[must_use]
    pub fn regions(&self) -> &[RegionDef] {
        &self.regions
    }

    /// Les régions qu'un choc sur `region` atteint, rangs croissants, à la fin de `out` : elle, et les tuiles de la même pièce que son
    /// rayon touche. Un choc près d'une couture creuse les deux côtés ; chaque copie prend son propre `seq`.
    ///
    /// Un choc hors de toute boîte reste à `region`. Rien ne s'ajoute si elle est hors de la table.
    pub fn touched(&self, region: u16, impact: &KernelImpact, out: &mut Vec<u16>) {
        let Some(hit) = self.regions.get(usize::from(region)) else {
            return;
        };
        let first = out.len();
        if hit.flags & region_flags::TILED != 0 {
            for (rank, tile) in self.regions.iter().enumerate() {
                if tile.flags & region_flags::TILED != 0
                    && (tile.part, tile.root_node) == (hit.part, hit.root_node)
                    && reach(tile, &Dent::new(impact, &tile.law)) > 0.0
                {
                    out.push(rank as u16);
                }
            }
        }
        if out.len() == first {
            out.push(region);
        }
    }

    /// Leur nombre.
    #[must_use]
    pub fn region_count(&self) -> u16 {
        self.regions.len() as u16
    }
}

/// Un point, d'un repère à l'autre.
fn through(frame: &Affine, p: [f32; 3]) -> [f32; 3] {
    frame.apply(p.map(f64::from)).map(|c| c as f32)
}

/// Une direction, d'un repère rigide à l'autre.
fn turned(frame: &Affine, d: [f32; 3]) -> [f32; 3] {
    let rotation = Affine {
        translation: [0.0; 3],
        ..*frame
    };
    through(&rotation, d)
}
