//! C-51 — les formats denses du réseau, écrits et relus en natif.
//!
//! Java transporte les paquets ; ce crate en écrit les charges que le natif seul sait lire (ADR-232) :
//!
//! - [`impact`] : les impacts d'une assembly, que le client rejoue pour retrouver le champ du serveur (R-1675) ;
//! - [`digest`] : l'empreinte datée de chaque région, qui dit laquelle a divergé (R-1677).
//!
//! Une valeur n'a qu'une écriture, un varint trop long est refusé, et rien ne s'alloue au-delà de ce que les octets
//! reçus peuvent porter (R-1691).

pub mod digest;
pub mod impact;
mod wire;

pub use wire::BlockError;
