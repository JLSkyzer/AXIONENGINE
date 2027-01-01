//! DM-12 et DM-14 — régions de déformation et graphe structurel.

/// Drapeaux d'une région de déformation (DM-12).
pub mod region_flags {
    /// La région est une coque : la déformation suit la surface.
    pub const SHELL: u8 = 1 << 0;
    /// La région est volumique.
    pub const VOLUME: u8 = 1 << 1;
    /// Les nœuds de bord sont ancrés, donc non déformables.
    pub const ANCHORED_BORDER: u8 = 1 << 2;
    /// La région peut se déchirer.
    pub const ALLOW_TEAR: u8 = 1 << 3;
    /// La région est l'une des tuiles d'un pavage (ADR-234, CAP-128) : une pièce trop grande pour un seul lattice se
    /// couvre de plusieurs régions voisines, qui partagent leurs nœuds de couture par la table [`SeamNodeDesc`].
    pub const TILED: u8 = 1 << 4;
}

/// Résolution minimale d'un axe de lattice (DM-12).
pub const LATTICE_MIN_RES: u8 = 2;

/// Résolution maximale d'un axe de lattice (DM-12).
pub const LATTICE_MAX_RES: u8 = 16;

/// Nombre maximal de nœuds d'un lattice (R-212).
pub const LATTICE_MAX_NODES: u32 = 16 * 16 * 16;

/// Nombre de régions que le format d'un asset peut désigner : l'index de région d'un sommet tient sur un octet, et
/// [`NO_REGION_U8`](super::geometry::NO_REGION_U8) en est la valeur « aucune ». C'est une borne du **format**, pas la règle
/// de R-190, qui plafonne par défaut à 32 et que la compilation sait relever jusqu'ici (ADR-234 D8).
pub const REGIONS_FORMAT_MAX: usize = 254;

/// Région de déformation (DM-12).
///
/// Un lattice de contrôle attaché à un sous-arbre de nodes. Les liaisons
/// sommet vers lattice **ne sont pas stockées** : R-883 les rend implicites,
/// les coordonnées d'un sommet dans l'OBB de sa région suffisant à les
/// retrouver.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformRegionDesc {
    /// Empreinte du nom.
    pub name_hash: u64,
    /// Node racine du sous-arbre couvert.
    pub root_node: u32,
    /// Part d'appartenance.
    pub part: u16,
    /// Résolution du lattice par axe, chacune dans
    /// `[LATTICE_MIN_RES, LATTICE_MAX_RES]`.
    pub res: [u8; 3],
    /// Drapeaux, voir [`region_flags`].
    pub flags: u8,
    /// Centre de l'OBB, en espace de part.
    pub obb_center: [f32; 3],
    /// Demi-dimensions de l'OBB.
    pub obb_half: [f32; 3],
    /// Rotation de l'OBB, quaternion `(x, y, z, w)`.
    pub obb_rot: [f32; 4],
    /// Épaisseur de tôle apparente, en mètres ; strictement positive.
    pub thickness: f32,
    /// Déplacement maximal admissible par nœud, en mètres.
    pub max_disp: f32,
    /// Position du bitset des nœuds ancrés.
    pub anchor_mask_offset: u32,
    /// Nombre de nœuds, égal au produit des trois résolutions.
    pub node_count: u32,
    /// Première liaison vers les points d'enveloppe de collider.
    pub hull_binding_offset: u32,
    /// Nombre de liaisons.
    pub hull_binding_count: u32,
    /// Matériau physique de la région.
    pub material: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl DeformRegionDesc {
    /// Taille sur la frontière, en octets : celle de la structure.
    pub const BYTES: usize = 88;

    /// Écrit la région à la fin de `out`, en little-endian, dans la disposition figée.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.name_hash.to_le_bytes());
        out.extend_from_slice(&self.root_node.to_le_bytes());
        out.extend_from_slice(&self.part.to_le_bytes());
        out.extend_from_slice(&self.res);
        out.extend_from_slice(&[self.flags, 0, 0]);
        for value in self
            .obb_center
            .iter()
            .chain(&self.obb_half)
            .chain(&self.obb_rot)
            .chain([&self.thickness, &self.max_disp])
        {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in [
            self.anchor_mask_offset,
            self.node_count,
            self.hull_binding_offset,
            self.hull_binding_count,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.material.to_le_bytes());
        out.extend_from_slice(&self._pad.to_le_bytes());
    }

    /// Relit une région écrite par [`Self::write_le`], ou `None` si `bytes` est trop court. Les valeurs ne sont pas jugées :
    /// c'est à qui s'en sert.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let word = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let real = |at: usize| f32::from_bits(word(at));
        Some(Self {
            name_hash: u64::from_le_bytes(bytes[..8].try_into().expect("borne")),
            root_node: word(8),
            part: u16::from_le_bytes([bytes[12], bytes[13]]),
            res: [bytes[14], bytes[15], bytes[16]],
            flags: bytes[17],
            obb_center: [real(20), real(24), real(28)],
            obb_half: [real(32), real(36), real(40)],
            obb_rot: [real(44), real(48), real(52), real(56)],
            thickness: real(60),
            max_disp: real(64),
            anchor_mask_offset: word(68),
            node_count: word(72),
            hull_binding_offset: word(76),
            hull_binding_count: word(80),
            material: u16::from_le_bytes([bytes[84], bytes[85]]),
            _pad: u16::from_le_bytes([bytes[86], bytes[87]]),
        })
    }

    /// Indique si la région porte ce drapeau.
    #[must_use]
    pub const fn has(&self, flag: u8) -> bool {
        self.flags & flag != 0
    }

    /// Nombre de nœuds qu'implique la résolution.
    #[must_use]
    pub const fn expected_node_count(&self) -> u32 {
        (self.res[0] as u32) * (self.res[1] as u32) * (self.res[2] as u32)
    }

    /// Plus petite demi-dimension de l'OBB.
    ///
    /// C'est elle qui plafonne `max_disp` d'une région volumique : un déplacement supérieur à la moitié de la plus petite
    /// dimension retournerait le volume sur lui-même (R-1211).
    #[must_use]
    pub fn smallest_half_extent(&self) -> f32 {
        self.obb_half.iter().copied().fold(f32::INFINITY, f32::min)
    }

    /// Deuxième plus petite demi-dimension de l'OBB : la plus petite de celles du **plan** d'un panneau mince.
    #[must_use]
    pub fn middle_half_extent(&self) -> f32 {
        let mut sorted = self.obb_half;
        sorted.sort_by(f32::total_cmp);
        sorted[1]
    }

    /// Plafond de `max_disp` (R-1211, amendement A397) : la moitié de la plus petite dimension de l'OBB. Pour une coque
    /// ([`region_flags::SHELL`]), le volume ne se retourne pas quand la tôle plie plus que son épaisseur, et la moitié de la plus
    /// petite dimension du panneau lui-même — la deuxième de l'OBB — borne le pli : un capot de 3 cm d'épaisseur peut
    /// s'enfoncer de plusieurs décimètres.
    #[must_use]
    pub fn max_disp_limit(&self) -> f32 {
        if self.has(region_flags::SHELL) {
            self.middle_half_extent()
        } else {
            self.smallest_half_extent()
        }
    }

    /// Plafond de `max_disp` d'une tuile d'une pièce de demi-dimensions `piece` (R-1211, amendement A445) : celui de la **pièce**, parce que
    /// la découpe en tuiles ne change rien à ce qu'une coque de trois mètres peut céder. Il s'arrête à la plus grande demi-dimension de la
    /// tuile : le rayon d'un creux y est borné par son plus grand côté (R-1219), et garde ainsi une pente que les cellules tiennent
    /// (R-2294).
    #[must_use]
    pub fn max_disp_limit_in(&self, piece: [f32; 3]) -> f32 {
        let widest = self.obb_half.iter().copied().fold(0.0, f32::max);
        let whole = Self {
            obb_half: piece,
            ..*self
        };
        whole.max_disp_limit().min(widest)
    }

    /// Les demi-dimensions de la pièce dont la région de rang `rank` est une tuile ; les siennes si elle n'en est pas une.
    #[must_use]
    pub fn piece_half(regions: &[Self], rank: usize) -> [f32; 3] {
        let Some(own) = regions.get(rank) else {
            return [0.0; 3];
        };
        if !own.has(region_flags::TILED) {
            return own.obb_half;
        }
        let axes = [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]]
            .map(|axis| rotate(own.obb_rot, axis));
        let mut low = own.obb_half.map(|half| -half);
        let mut high = own.obb_half;
        for tile in regions.iter().filter(|tile| {
            tile.has(region_flags::TILED)
                && (tile.part, tile.root_node, tile.obb_rot)
                    == (own.part, own.root_node, own.obb_rot)
        }) {
            for (axis, direction) in axes.iter().enumerate() {
                let at: f32 = (0..3)
                    .map(|c| (tile.obb_center[c] - own.obb_center[c]) * direction[c])
                    .sum();
                low[axis] = low[axis].min(at - tile.obb_half[axis]);
                high[axis] = high[axis].max(at + tile.obb_half[axis]);
            }
        }
        core::array::from_fn(|axis| 0.5 * (high[axis] - low[axis]))
    }

    /// Rang d'un nœud du lattice depuis ses trois coordonnées entières, x d'abord (R-1220).
    #[must_use]
    pub const fn node_index(&self, node: [u8; 3]) -> usize {
        super::deform::node_index(self.res, node)
    }

    /// Coordonnées entières d'un nœud depuis son rang.
    ///
    /// # Panics
    ///
    /// Si une résolution est nulle : l'appelant a validé la région.
    #[must_use]
    pub fn node_coordinates(&self, index: usize) -> [u8; 3] {
        let [rx, ry, _] = self.res.map(usize::from);
        [
            (index % rx) as u8,
            ((index / rx) % ry) as u8,
            (index / (rx * ry)) as u8,
        ]
    }

    /// Position d'un nœud dans l'espace de la part, par la formule que tout lecteur du lattice emploie (14.2) :
    /// `centre + R · (−demi + 2 · demi · k / (res − 1))` sur chaque axe.
    ///
    /// Que des opérations élémentaires du `f32` (aucune fonction transcendante, aucun FMA) : deux régions qui doivent
    /// partager un nœud le placent aux mêmes bits (ADR-234 D3). Avec la rotation neutre — celle de tout pavage —, aucune
    /// multiplication par une matrice n'intervient ; et quand le centre et les demi-dimensions sont des multiples d'une
    /// même puissance de deux, chaque opération est **exacte** : `2 · demi · k` l'est, et la division par `res − 1` d'un
    /// nombre qui en est un multiple exact l'est aussi, puisqu'elle est arrondie au plus proche.
    #[must_use]
    pub fn node_position(&self, node: [u8; 3]) -> [f32; 3] {
        let mut local = [0.0f32; 3];
        for axis in 0..3 {
            let steps = f32::from(self.res[axis].max(2) - 1);
            let half = self.obb_half[axis];
            local[axis] = -half + (2.0 * half * f32::from(node[axis])) / steps;
        }
        let rotated = if self.obb_rot == [0.0, 0.0, 0.0, 1.0] {
            local
        } else {
            rotate(self.obb_rot, local)
        };
        [
            self.obb_center[0] + rotated[0],
            self.obb_center[1] + rotated[1],
            self.obb_center[2] + rotated[2],
        ]
    }

    /// Indique si l'OBB a un volume.
    #[must_use]
    pub fn has_volume(&self) -> bool {
        self.obb_half
            .iter()
            .all(|half| half.is_finite() && *half > 0.0)
    }
}

/// Fait tourner `v` par le quaternion `q` = `(x, y, z, w)`, d'après `v + 2w(u × v) + 2 u × (u × v)` avec `u = (x, y, z)`.
///
/// Opérations élémentaires du `f32`, dans un ordre fixe : le résultat est le même sur toute plateforme.
fn rotate(q: [f32; 4], v: [f32; 3]) -> [f32; 3] {
    let u = [q[0], q[1], q[2]];
    let w = q[3];
    let cross = |a: [f32; 3], b: [f32; 3]| {
        [
            a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0],
        ]
    };
    let uv = cross(u, v);
    let uuv = cross(u, uv);
    [
        v[0] + 2.0 * (w * uv[0] + uuv[0]),
        v[1] + 2.0 * (w * uv[1] + uuv[1]),
        v[2] + 2.0 * (w * uv[2] + uuv[2]),
    ]
}

/// Nature d'une liaison structurelle (DM-14).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum LinkKind {
    /// Soudure.
    Weld = 0,
    /// Boulonnage.
    Bolt = 1,
    /// Charnière.
    Hinge = 2,
    /// Collage.
    Glue = 3,
    /// Liaison organique.
    Organic = 4,
    /// Encliquetage.
    Snap = 5,
}

impl LinkKind {
    /// Toutes les natures de liaison.
    pub const ALL: [LinkKind; 6] = [
        LinkKind::Weld,
        LinkKind::Bolt,
        LinkKind::Hinge,
        LinkKind::Glue,
        LinkKind::Organic,
        LinkKind::Snap,
    ];

    /// Traduit la forme stockée.
    ///
    /// Rend `None` sur une valeur inconnue : la deviner reviendrait à traiter
    /// une soudure comme une charnière.
    #[must_use]
    pub const fn from_u8(raw: u8) -> Option<Self> {
        match raw {
            0 => Some(LinkKind::Weld),
            1 => Some(LinkKind::Bolt),
            2 => Some(LinkKind::Hinge),
            3 => Some(LinkKind::Glue),
            4 => Some(LinkKind::Organic),
            5 => Some(LinkKind::Snap),
            _ => None,
        }
    }

    /// Nom de la nature, pour les messages d'erreur.
    #[must_use]
    pub const fn name(self) -> &'static str {
        match self {
            LinkKind::Weld => "WELD",
            LinkKind::Bolt => "BOLT",
            LinkKind::Hinge => "HINGE",
            LinkKind::Glue => "GLUE",
            LinkKind::Organic => "ORGANIC",
            LinkKind::Snap => "SNAP",
        }
    }
}

/// Drapeaux d'une liaison structurelle (DM-14).
pub mod link_flags {
    /// La liaison porte une charge.
    pub const LOAD_BEARING: u8 = 1 << 0;
    /// La liaison peut être rompue.
    pub const SEVERABLE: u8 = 1 << 1;
    /// La liaison peut être reformée par réparation.
    pub const REFORMABLE: u8 = 1 << 2;
}

/// Liaison du graphe structurel (DM-14).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct StructuralLinkDesc {
    /// Empreinte du nom.
    pub name_hash: u64,
    /// Première part liée.
    pub part_a: u16,
    /// Seconde part liée.
    pub part_b: u16,
    /// Nature, voir [`LinkKind`].
    pub kind: u8,
    /// Drapeaux, voir [`link_flags`].
    pub flags: u8,
    /// Réservé, à zéro.
    pub _pad: u16,
    /// Énergie absorbable avant rupture, en joules.
    pub capacity: f32,
    /// Force de traction avant rupture, en newtons.
    pub tensile: f32,
    /// Force de cisaillement avant rupture, en newtons.
    pub shear: f32,
    /// Couple avant rupture, en newton-mètres.
    pub torque: f32,
    /// Point d'application, en espace local.
    pub anchor_local: [f32; 3],
    /// Joint physique associé, `u32::MAX` si aucun.
    pub joint: u32,
    /// Fraction d'énergie transmise à travers la liaison, dans `[0, 1]`.
    pub propagation: f32,
}

impl StructuralLinkDesc {
    /// Nature de la liaison, ou `None` si la valeur stockée est inconnue.
    #[must_use]
    pub const fn kind(&self) -> Option<LinkKind> {
        LinkKind::from_u8(self.kind)
    }

    /// Indique si la liaison porte ce drapeau.
    #[must_use]
    pub const fn has(&self, flag: u8) -> bool {
        self.flags & flag != 0
    }

    /// Indique si toutes les capacités sont finies et strictement positives.
    #[must_use]
    pub fn has_positive_capacities(&self) -> bool {
        [self.capacity, self.tensile, self.shear, self.torque]
            .iter()
            .all(|value| value.is_finite() && *value > 0.0)
    }
}

/// Liaison d'un point d'enveloppe de collider au lattice d'une région (14.9, ADR-234 D6).
///
/// Le refit déplace chaque point `p` de `D(p)`, l'interpolation trilinéaire des huit nœuds de la cellule `cell` : les
/// poids sont ceux de `frac`, et ne se recalculent jamais au runtime (R-590). La région est celle dont la plage
/// `[hull_binding_offset, hull_binding_offset + hull_binding_count[` contient la liaison.
///
/// Le point se désigne par son collider et son rang parmi les points que ce collider garde pour son refit : pour une
/// enveloppe convexe, le rang depuis `points_offset` ; pour un compound, la suite des points de ses filles dans l'ordre ;
/// pour une boîte, ses huit coins, `x` variant le plus lentement et `z` le plus vite, du négatif au positif.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct HullBindingDesc {
    /// Rang du collider dans la section `PHYS`.
    pub collider: u16,
    /// Rang du point parmi ceux du collider.
    pub point: u16,
    /// Cellule du lattice qui contient le point : son nœud de plus petits indices, chaque coordonnée dans `[0, res - 2]`.
    pub cell: [u8; 3],
    /// Réservé, à zéro.
    pub _pad: u8,
    /// Position du point dans la cellule, chaque coordonnée dans `[0, 1]`.
    pub frac: [f32; 3],
}

impl HullBindingDesc {
    /// Taille d'une liaison écrite, en octets.
    pub const BYTES: usize = 20;
}

/// Un nœud de couture : il est le même que celui d'une autre région (ADR-234 D4).
///
/// Quand deux régions d'un pavage se touchent, leurs nœuds de la face commune coïncident un à un. Ils ne forment qu'**un**
/// nœud pour le champ : le calcul le lit et l'écrit sous son propriétaire, et toute donnée du nœud de couture est celle de
/// son propriétaire. Un nœud partagé par quatre ou huit régions (arête, coin) a un seul propriétaire : la région de plus
/// petit rang, puis son nœud de plus petit rang.
///
/// La table liste chaque nœud **non propriétaire**, triée par `(region, node)`, et n'a aucune chaîne : un propriétaire n'est
/// jamais lui-même un non-propriétaire.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SeamNodeDesc {
    /// Région du nœud.
    pub region: u16,
    /// Rang du nœud dans le lattice de sa région.
    pub node: u16,
    /// Région propriétaire.
    pub owner_region: u16,
    /// Rang du nœud dans le lattice de la région propriétaire.
    pub owner_node: u16,
}

impl SeamNodeDesc {
    /// Taille d'une entrée écrite, en octets.
    pub const BYTES: usize = 8;
}

/// Un mesh et sa version découpée à la maille du champ (ADR-234 D11), deux rangs de la table des meshes.
///
/// Les deux partagent leur plage de sommets et leur matériau : seuls les triangles changent, et ils couvrent la même surface
/// au repos. Le rendu dessine `refined` à la place de `source` quand une région du mesh montre un champ.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RefinedMeshDesc {
    /// Le mesh de l'auteur, ou son niveau de détail.
    pub source: u32,
    /// Sa version découpée.
    pub refined: u32,
}

impl RefinedMeshDesc {
    /// Taille d'une entrée écrite, en octets.
    pub const BYTES: usize = 8;
}

/// Une part du graphe structurel (ADR-234 D5), telle que la section `STRC` la porte.
///
/// Les liaisons ne désignent les parts que par leur rang, et la section `PART` n'est écrite que par la compilation des
/// dommages : le graphe emporte donc la table dont il a besoin, sans en recopier les valeurs de jeu (santé, masse).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StructuralPartDesc {
    /// Empreinte du nom.
    pub name_hash: u64,
    /// Node racine du sous-arbre de la part.
    pub root_node: u32,
    /// Part parente, `NONE_U16` pour une racine.
    pub parent_part: u16,
    /// Première région de la part, `NONE_U16` sans région.
    pub region_first: u16,
    /// Nombre de régions de la part ; ses régions se suivent.
    pub region_count: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
    /// Réservé, à zéro.
    pub _pad2: u32,
}

impl StructuralPartDesc {
    /// Taille d'une part écrite, en octets.
    pub const BYTES: usize = 24;
}

#[cfg(test)]
mod tests {
    use super::*;
    use core::mem::{offset_of, size_of};

    fn region() -> DeformRegionDesc {
        DeformRegionDesc {
            name_hash: 1,
            root_node: 0,
            part: 0,
            res: [4, 4, 4],
            flags: region_flags::SHELL,
            obb_center: [0.0; 3],
            obb_half: [1.0, 0.5, 2.0],
            obb_rot: [0.0, 0.0, 0.0, 1.0],
            thickness: 0.002,
            max_disp: 0.1,
            anchor_mask_offset: 0,
            node_count: 64,
            hull_binding_offset: 0,
            hull_binding_count: 0,
            material: 0,
            _pad: 0,
        }
    }

    #[test]
    fn t230_le_nombre_de_noeuds_decoule_de_la_resolution() {
        let mut region = region();
        assert_eq!(region.expected_node_count(), 64);

        region.res = [16, 16, 16];
        assert_eq!(region.expected_node_count(), LATTICE_MAX_NODES);
    }

    #[test]
    fn t230_la_plus_petite_demi_dimension_borne_le_deplacement() {
        let region = region();
        // Un déplacement supérieur à la moitié de la plus petite dimension
        // retournerait le volume sur lui-même.
        assert!((region.smallest_half_extent() - 0.5).abs() < 1e-6);
        assert!(region.has_volume());
    }

    #[test]
    fn t230_une_obb_degeneree_se_reconnait() {
        let mut region = region();
        region.obb_half = [1.0, 0.0, 1.0];
        assert!(!region.has_volume());

        region.obb_half = [1.0, f32::NAN, 1.0];
        assert!(!region.has_volume());
    }

    #[test]
    fn t230_une_nature_de_liaison_inconnue_n_est_pas_devinee() {
        for (index, kind) in LinkKind::ALL.iter().enumerate() {
            assert_eq!(LinkKind::from_u8(index as u8), Some(*kind));
            assert!(!kind.name().is_empty());
        }
        // La deviner reviendrait à traiter une soudure comme une charnière.
        assert_eq!(LinkKind::from_u8(6), None);
        assert_eq!(LinkKind::from_u8(255), None);
    }

    #[test]
    fn t230_une_capacite_nulle_se_reconnait() {
        let mut link = StructuralLinkDesc {
            name_hash: 1,
            part_a: 0,
            part_b: 1,
            kind: LinkKind::Weld as u8,
            flags: link_flags::LOAD_BEARING,
            _pad: 0,
            capacity: 1000.0,
            tensile: 5000.0,
            shear: 3000.0,
            torque: 200.0,
            anchor_local: [0.0; 3],
            joint: u32::MAX,
            propagation: 0.5,
        };
        assert!(link.has_positive_capacities());
        assert_eq!(link.kind(), Some(LinkKind::Weld));

        link.shear = 0.0;
        assert!(!link.has_positive_capacities());
        link.shear = f32::INFINITY;
        assert!(!link.has_positive_capacities());
    }

    #[test]
    fn t1397_une_region_traverse_la_frontiere_a_la_disposition_de_la_structure() {
        let desc = DeformRegionDesc {
            name_hash: 0x0102_0304_0506_0708,
            root_node: 9,
            part: 10,
            res: [4, 5, 6],
            flags: 3,
            obb_center: [1.0, 2.0, 3.0],
            obb_half: [4.0, 5.0, 6.0],
            obb_rot: [0.1, 0.2, 0.3, 0.4],
            thickness: 0.002,
            max_disp: 0.2,
            anchor_mask_offset: 11,
            node_count: 120,
            hull_binding_offset: 12,
            hull_binding_count: 13,
            material: 14,
            _pad: 0,
        };
        let mut bytes = Vec::new();
        desc.write_le(&mut bytes);
        assert_eq!(bytes.len(), DeformRegionDesc::BYTES);
        assert_eq!(DeformRegionDesc::read_le(&bytes), Some(desc));
        assert_eq!(DeformRegionDesc::read_le(&bytes[1..]), None);
        // Chaque champ à la place que lui donne `repr(C)`.
        assert_eq!(bytes[offset_of!(DeformRegionDesc, res)], 4);
        assert_eq!(bytes[offset_of!(DeformRegionDesc, flags)], 3);
        let at = offset_of!(DeformRegionDesc, obb_center);
        assert_eq!(bytes[at..at + 4], 1.0f32.to_le_bytes());
        let at = offset_of!(DeformRegionDesc, thickness);
        assert_eq!(bytes[at..at + 4], 0.002f32.to_le_bytes());
        assert_eq!(bytes[offset_of!(DeformRegionDesc, node_count)], 120);
        assert_eq!(bytes[offset_of!(DeformRegionDesc, material)], 14);
    }

    #[test]
    fn les_descripteurs_ne_portent_pas_de_remplissage_implicite() {
        assert_eq!(size_of::<DeformRegionDesc>(), DeformRegionDesc::BYTES);
        assert_eq!(size_of::<StructuralLinkDesc>(), 56);
        assert_eq!(size_of::<HullBindingDesc>(), HullBindingDesc::BYTES);
        assert_eq!(size_of::<SeamNodeDesc>(), SeamNodeDesc::BYTES);
        assert_eq!(size_of::<RefinedMeshDesc>(), RefinedMeshDesc::BYTES);
        assert_eq!(size_of::<StructuralPartDesc>(), StructuralPartDesc::BYTES);
    }

    #[test]
    fn r1211_le_plafond_du_deplacement_est_la_moitie_de_la_plus_petite_dimension() {
        let mut region = region();
        region.flags = region_flags::VOLUME;
        // La plus petite demi-dimension vaut 0,5 : la moitié de la plus petite dimension, 1 m.
        assert!((region.max_disp_limit() - 0.5).abs() < 1e-6);
    }

    #[test]
    fn r1211_une_coque_plie_plus_que_son_epaisseur() {
        // Un capot de 3 cm d'épaisseur, 1,2 m sur 0,8 m : demi-dimensions 0,015, 0,4 et 0,6.
        let mut region = region();
        region.flags = region_flags::SHELL;
        region.obb_half = [0.6, 0.015, 0.4];
        assert!((region.smallest_half_extent() - 0.015).abs() < 1e-6);
        assert!((region.max_disp_limit() - 0.4).abs() < 1e-6);
    }

    #[test]
    fn les_noeuds_se_comptent_x_d_abord_et_se_relisent() {
        let mut region = region();
        region.res = [3, 4, 5];
        region.node_count = 60;
        for index in 0..60usize {
            let coordinates = region.node_coordinates(index);
            assert_eq!(region.node_index(coordinates), index);
        }
        assert_eq!(region.node_coordinates(1), [1, 0, 0]);
        assert_eq!(region.node_coordinates(3), [0, 1, 0]);
        assert_eq!(region.node_coordinates(12), [0, 0, 1]);
    }

    #[test]
    fn la_position_des_noeuds_de_bord_est_exacte_sans_rotation() {
        let mut region = region();
        region.res = [5, 3, 2];
        region.obb_center = [10.5, -2.0, 0.25];
        region.obb_half = [4.0, 0.5, 0.125];
        let premier = region.node_position([0, 0, 0]);
        let dernier = region.node_position([4, 2, 1]);
        assert_eq!(
            premier.map(f32::to_bits),
            [6.5f32, -2.5, 0.125].map(f32::to_bits)
        );
        assert_eq!(
            dernier.map(f32::to_bits),
            [14.5f32, -1.5, 0.375].map(f32::to_bits)
        );
    }

    #[test]
    fn une_rotation_d_un_quart_de_tour_place_les_noeuds_sur_l_autre_axe() {
        let mut region = region();
        region.res = [2, 2, 2];
        region.obb_center = [0.0; 3];
        region.obb_half = [1.0, 1.0, 1.0];
        let c = core::f32::consts::FRAC_1_SQRT_2;
        // Un quart de tour autour de z : x devient y.
        region.obb_rot = [0.0, 0.0, c, c];
        let p = region.node_position([1, 0, 0]);
        assert!(
            (p[0] - 1.0).abs() < 1e-5 && (p[1] - 1.0).abs() < 1e-5 && (p[2] + 1.0).abs() < 1e-5
        );
    }
}
