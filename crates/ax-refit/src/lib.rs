//! C-45 — la collision déformée (14.9, ADR-238).
//!
//! Le champ plastique creuse l'image ; ce crate creuse la collision avec elle. Un collider dont le champ a bougé de plus du
//! seuil est **taillé** en convexes le long de la grille de sa région, là où le champ plie, et chaque morceau suit le champ :
//! une enveloppe convexe seule recouvrirait le creux. Le résultat est un convexe ou un composé de convexes, jamais un trimesh
//! (INV-13).
//!
//! - [`rest`] : la collision au repos d'une definition, partagée par ses assemblies ;
//! - `binding` : un collider dans le repère de ses régions ;
//! - `carve` : la découpe ;
//! - [`store`] : qui se refait, dans quel ordre, dans quel budget (R-1273), et les formes de chaque instance (CAP-123) ;
//! - [`follow`] : ce qui est monté sur la tôle la suit — sockets, sièges, vues, roues, propulseurs, surfaces —, et les
//!   ruptures que le champ signale (CAP-124, ADR-242).
//!
//! Là où rien ne se déforme, et quand une découpe échoue, l'étape de dommage d'une part choisit la forme de rechange que sa
//! definition déclare (R-1275).
//!
//! Une assembly intacte n'a ni forme propre ni calcul : elle partage celles de sa definition (INV-16). Une assembly redevenue
//! droite les reprend.
//!
//! Exigences : R-1270..R-1275, R-652, R-970. Essais : T-855..T-858, T-1400..T-1419.

mod binding;
mod carve;
pub mod follow;
pub mod rest;
pub mod store;

pub use follow::{
    FollowEffects, FollowLimits, FollowNode, FollowReading, FollowReport, FollowRest, FollowSink,
    FollowStore, RuptureNote,
};
pub use rest::{RestAssembly, RestCollider, RestPart, StageShape};
pub use store::{RefitLimits, RefitReport, RefitStore};
