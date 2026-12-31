//! C-42 — le champ de déformation continue (PARTIE 14, ADR-237).
//!
//! Une région est une grille de nœuds posée sur une boîte. Un impact déplace ses nœuds ; un sommet suit les huit nœuds de
//! sa cellule. Le champ **plastique**, en entiers, est la seule vérité : il se sauvegarde, se compare, se reconstruit chez
//! le client. Tout le reste — élastique, vitesses, résidus, résolution affichée — en dérive ou s'y ajoute sans y
//! revenir. C'est ce qui rend le champ identique au bit près à tout niveau de qualité et à tout nombre de workers.
//!
//! - [`region`] : une région et son matériau, jugés une fois ;
//! - [`Pool`] : ses tâches sur le pool de jobs ;
//! - [`store`] : les champs de toutes les assemblies, leur file d'impacts, leurs budgets ;
//! - [`level`] : les cinq niveaux, et la vue réduite d'un champ ;
//! - [`snapshot`] : l'instantané compact (22.3) ;
//! - [`tear`] : les cellules déchirées, et l'écart de leurs sommets ;
//! - [`compiled`] : les régions qu'un asset porte, en mètres dans le repère de leur part ;
//! - [`reading`] : ce qu'une tôle montre à un mod, en mètres ;
//! - [`debug`] : les traits des overlays `deform_lattice`, `deform_heat` et `strain` ;
//! - [`surface`] : un sommet et sa normale sous le champ.
//!
//! Le noyau est dans `ax_det::dent`. Rien ici ne modifie un nœud plastique autrement que par lui, la réparation comprise.
//!
//! Exigences : R-210..R-213, R-481, R-1200..R-1233, R-1280..R-1283, R-1290..R-1299. Invariants : INV-14, INV-16, INV-18.

pub mod compiled;
pub mod debug;
pub mod level;
mod pages;
mod pool;
pub mod reading;
pub mod region;
pub mod snapshot;
pub mod store;
pub mod surface;
mod task;
pub mod tear;

pub use compiled::{CompiledError, CompiledRegions};
pub use level::{DeformLevel, View};
pub use pool::Pool;
pub use reading::{AssemblyReading, RegionReading};
pub use region::{
    DeformDefinition, DeformMaterial, RegionDef, RegionError, RegionPlace, Sample, MAX_NEIGHBOURS,
};
pub use snapshot::{RestoreReport, SnapshotError};
pub use store::{
    Clock, DeformSettings, DeformStats, DeformStore, RegionInfo, RepairError, Rupture,
    RuptureCause, Serial, StepReport,
};
pub use task::{Runner, Task};
