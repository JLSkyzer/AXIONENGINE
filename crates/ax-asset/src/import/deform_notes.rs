//! Ce que les `extras` d'un node déclarent de la déformation et de la structure (PARTIE 8.2, C-28).
//!
//! L'import lit ces déclarations sans les interpréter : résoudre des noms de parts, calculer des OBB et construire un graphe
//! est le travail de la compilation de déformation (`crate::deform`), qui les reçoit ici, node par node.

use ax_model::dm::integrity::LinkKind;

/// Les six faces d'une région, dans l'ordre des bits d'un masque : `-x`, `+x`, `-y`, `+y`, `-z`, `+z`.
pub const FACE_NAMES: [&str; 6] = ["-x", "+x", "-y", "+y", "-z", "+z"];

/// Mode d'une région déclarée.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DeclaredMode {
    /// Une tôle : le champ ne vit que dans son plan.
    Shell,
    /// Un volume plein.
    Volume,
}

/// Une région que l'auteur déclare sur un node (`axion.deform_region`). Chaque champ absent reste automatique.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct DeclaredRegion {
    /// Nom de la région.
    pub name: Option<String>,
    /// Résolution du lattice, par axe de l'OBB.
    pub resolution: Option<[u8; 3]>,
    /// Épaisseur, en mètres.
    pub thickness: Option<f32>,
    /// Déplacement maximal, en mètres.
    pub max_disp: Option<f32>,
    /// Faces ancrées, un bit par face de [`FACE_NAMES`].
    pub anchor_faces: u8,
    /// Mode, ou l'automatique.
    pub mode: Option<DeclaredMode>,
    /// La région peut se déchirer (R-1280).
    pub allow_tear: bool,
}

/// Une liaison structurelle que l'auteur déclare (`axion.structural_links[]`). Une valeur absente est estimée (15.1bis).
#[derive(Debug, Clone, PartialEq)]
pub struct DeclaredLink {
    /// Nom de la part rejointe.
    pub to: String,
    /// Nature, ou la liaison par défaut.
    pub kind: Option<LinkKind>,
    /// Énergie absorbable avant rupture, en joules.
    pub capacity: Option<f32>,
    /// Force de traction avant rupture, en newtons.
    pub tensile: Option<f32>,
    /// Force de cisaillement avant rupture, en newtons.
    pub shear: Option<f32>,
    /// Couple avant rupture, en newton-mètres.
    pub torque: Option<f32>,
    /// Fraction d'énergie transmise, dans `[0, 1]`.
    pub propagation: Option<f32>,
}

/// Les déclarations de déformation d'un node.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct DeformNotes {
    /// Part déclarée (`axion.part`).
    pub part: Option<String>,
    /// Le node est la racine d'une part (rôle `part_root`).
    pub part_root: bool,
    /// Région déclarée.
    pub region: Option<DeclaredRegion>,
    /// Groupe de sommets portant le poids de déformation.
    pub weight_group: Option<String>,
    /// Le node ne se déforme pas (`axion.no_deform`).
    pub no_deform: bool,
    /// Liaisons déclarées, du côté de ce node.
    pub links: Vec<DeclaredLink>,
}

impl DeformNotes {
    /// Vrai si le node ne déclare rien : la compilation lui applique les défauts.
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self == &Self::default()
    }
}

/// Nature d'une liaison d'après son nom d'extras.
#[must_use]
pub fn link_kind(name: &str) -> Option<LinkKind> {
    LinkKind::ALL
        .into_iter()
        .find(|kind| kind.name().eq_ignore_ascii_case(name))
}

/// Masque de faces d'après les noms de `anchor_faces`, et les noms refusés.
#[must_use]
pub fn face_mask(names: &[String]) -> (u8, Vec<String>) {
    let mut mask = 0u8;
    let mut refused = Vec::new();
    for name in names {
        match FACE_NAMES.iter().position(|face| *face == name) {
            Some(bit) => mask |= 1 << bit,
            None => refused.push(name.clone()),
        }
    }
    (mask, refused)
}
