//! Modèle de données (DM-01..DM-19).
//!
//! Les structures traversent la frontière et sont lues **en place** dans les
//! sections A3D : elles sont toutes `repr(C)`, R-262 interdisant qu'une
//! disposition `repr(Rust)` — que rien ne garantit — traverse quoi que ce soit.
//!
//! Chaque module porte un test de disposition. Ce n'est pas une formalité : le
//! format de sommet est **figé en V1.0** (R-140), et un champ déplacé ou élargi
//! rendrait illisible tout asset déjà compilé, sans qu'aucune erreur ne le
//! dise.
//!
//! # Ce qui est transcrit
//!
//! DM-02 et DM-04 (transformations, meshes, sommets), DM-03 et DM-11 (nodes,
//! parts), DM-06 (colliders), DM-12 à DM-14 (régions et champ de déformation, impact,
//! graphe structurel), et les plafonds de [`limits`]. Ce sont ceux que le validateur
//! C-22 examine. DM-05 (matériaux) et le descripteur de texture d'ADR-122 sont
//! venus avec C-26, DM-10 (squelette, animations) avec C-37 (ADR-155), DM-18 (profil de qualité) avec
//! C-77.
//!
//! Les autres viendront avec les composants qui les emploient. Les transcrire
//! en avance figerait des dispositions mémoire avant que la première fonction
//! ne s'en serve, ce qui est exactement la décision qu'on ne peut plus défaire.

pub mod animation;
pub mod attachments;
pub mod commands;
pub mod damage;
pub mod debug;
pub mod definition;
pub mod deform;
pub mod follow;
pub mod geometry;
pub mod handle;
pub mod impact;
pub mod impact_report;
pub mod integrity;
pub mod joints;
pub mod limits;
pub mod material;
pub mod physics;
pub mod quality;
pub mod render;
pub mod scene;
pub mod state;
pub mod surfaces;
pub mod tracks;
pub mod variants;
pub mod vehicle;
