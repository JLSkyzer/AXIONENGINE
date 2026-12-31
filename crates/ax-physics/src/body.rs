//! Corps rigides et formes de collision (§10.2, §10.3).

use ax_math::{Quat, Vec3};
use ax_model::dm::physics::{combine, ColliderDesc, ColliderShape, PhysicsMaterial, NO_MATERIAL};
use core::fmt;
use rapier3d::prelude::RigidBodyHandle;

/// Nombre minimal de points d'une enveloppe convexe (§10.3).
pub(crate) const MIN_CONVEX_HULL_POINTS: usize = 4;
/// Nombre maximal de points d'une enveloppe convexe (§10.3).
pub(crate) const MAX_CONVEX_HULL_POINTS: usize = 256;
/// Nombre maximal de formes filles d'un composé (§10.3).
pub(crate) const MAX_COMPOUND_PARTS: usize = 64;

/// Type de corps (§10.2).
///
/// - [`Static`](Self::Static) : non intégré, non déplaçable — décor, collision
///   du monde ;
/// - [`Kinematic`](Self::Kinematic) : déplacé par une transform imposée —
///   plateformes, proxies d'entités vanilla, objets scriptés ;
/// - [`Dynamic`](Self::Dynamic) : intégré, mû par les forces — objets, pièces
///   détachées, débris, véhicules.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BodyKind {
    /// Masse infinie, immobile.
    Static,
    /// Masse infinie, déplacé par transform imposée.
    Kinematic,
    /// Masse finie, mû par les forces.
    Dynamic,
}

/// Forme de collision d'un corps (§10.3).
///
/// Ce sont les formes **portables par un corps dynamique** : primitives,
/// `ConvexHull` (seule forme refitable, R-970) et `Compound`. Les formes
/// concaves du monde — `TriMesh` (statique et kinematic) et `Heightfield`
/// (statique) — arrivent avec le fournisseur de collision du monde (C-38), leur
/// source de données ; c'est là que R-970 (INV-13) en restreindra l'usage aux
/// corps non dynamiques, sur du vrai terrain.
///
/// `Cylinder` et `Cone` sont supportés mais plus coûteux et moins stables
/// (R-971) : le générateur automatique ne les produit pas, et le refit les
/// convertit en `ConvexHull`.
#[derive(Debug, Clone, PartialEq)]
pub enum Shape {
    /// Boîte, demi-dimensions par axe, en blocs.
    Cuboid {
        /// Demi-dimensions `[x, y, z]`.
        half_extents: [f32; 3],
    },
    /// Sphère, rayon en blocs.
    Ball {
        /// Rayon.
        radius: f32,
    },
    /// Capsule d'axe Y.
    Capsule {
        /// Demi-hauteur du segment central.
        half_height: f32,
        /// Rayon.
        radius: f32,
    },
    /// Cylindre d'axe Y (R-971).
    Cylinder {
        /// Demi-hauteur.
        half_height: f32,
        /// Rayon.
        radius: f32,
    },
    /// Cône d'axe Y (R-971).
    Cone {
        /// Demi-hauteur.
        half_height: f32,
        /// Rayon de la base.
        radius: f32,
    },
    /// Enveloppe convexe de 4 à 256 points — la seule forme refitable (R-970).
    ConvexHull {
        /// Nuage de points `[x, y, z]`.
        points: Vec<[f32; 3]>,
    },
    /// Assemblage d'au plus 64 formes filles placées.
    Compound {
        /// Formes filles, chacune avec sa pose relative.
        parts: Vec<CompoundPart>,
    },
    /// Champ de hauteurs sur le plan x-z, centré sur l'origine du collider — la
    /// forme du terrain du fournisseur de collision du monde (C-38, R-641), le
    /// repli d'une section trop découpée pour des boîtes. **Interdite sur un corps
    /// dynamique** (INV-13, R-970) : elle n'existe que sur du décor statique.
    Heightfield {
        /// Nombre de lignes (axe z), ≥ 2.
        rows: u32,
        /// Nombre de colonnes (axe x), ≥ 2.
        cols: u32,
        /// Hauteurs normalisées, en disposition **ligne-major** :
        /// `heights[row * cols + col]`, `row` sur z et `col` sur x. Longueur exacte
        /// `rows * cols`. La hauteur monde d'un sommet vaut `height * scale.y`.
        heights: Vec<f32>,
        /// Échelle `[x, y, z]` : étendue en blocs sur x et z (le champ couvre
        /// `[-x/2, x/2] × [-z/2, z/2]`), facteur de hauteur sur y. `x` et `z`
        /// strictement positifs, tous finis.
        scale: [f32; 3],
    },
}

/// Une forme fille d'un [`Shape::Compound`], avec sa pose relative au corps.
#[derive(Debug, Clone, PartialEq)]
pub struct CompoundPart {
    /// Translation relative, en blocs.
    pub translation: Vec3,
    /// Rotation relative, quaternion `(x, y, z, w)` (R-461).
    pub rotation: Quat,
    /// Forme fille.
    pub shape: Shape,
}

/// Mode de combinaison d'un coefficient de contact entre deux colliders (DM-07, ADR-149 D3) :
/// ceux du solveur. À modes différents, **le plus fort l'emporte**, dans l'ordre des variantes :
/// `Max` > `Multiply` > `Min` > `Average`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Default)]
pub enum CombineRule {
    /// Moyenne des deux coefficients.
    #[default]
    Average,
    /// Le plus petit des deux.
    Min,
    /// Leur produit.
    Multiply,
    /// Le plus grand des deux.
    Max,
}

impl CombineRule {
    /// Le mode d'une valeur DM-07 ([`combine`]) ; une valeur inconnue, venue de données, vaut
    /// la moyenne — jamais crue sur parole.
    #[must_use]
    pub fn from_dm(value: u8) -> Self {
        match value {
            combine::MIN => Self::Min,
            combine::MULTIPLY => Self::Multiply,
            combine::MAX => Self::Max,
            _ => Self::Average,
        }
    }

    /// Le coefficient d'une paire : chaque côté donne sa valeur et son mode, et le plus fort
    /// des deux modes s'applique (ADR-149 D3), comme le fait le solveur pour le frottement
    /// et la restitution.
    #[must_use]
    pub fn combine(a: (f32, Self), b: (f32, Self)) -> f32 {
        match a.1.max(b.1) {
            Self::Average => (a.0 + b.0) * 0.5,
            Self::Min => a.0.min(b.0),
            Self::Multiply => a.0 * b.0,
            Self::Max => a.0.max(b.0),
        }
    }
}

/// Propriétés de **contact** d'un collider : le groupe CONTACT de DM-07 (§11.2), ce que le
/// solveur combine à chaque contact pour le frottement et le rebond, et le frottement de
/// roulement qu'AXION applique lui-même (ADR-149 D6).
///
/// `index` est le rang du matériau dans la table de la session (ADR-149) : c'est lui que
/// portent les événements, et par lui qu'une table nouvelle se propage aux colliders déjà
/// créés. Le reste de DM-07 sert ailleurs : dureté et limites à la chaîne de dommage
/// (C-41, C-35) et au champ de déformation (C-42), rupture et usure à leurs composants (M7, M9).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ContactMaterial {
    /// Coefficient de frottement, plage DM-07 `[0, 2]`.
    pub friction: f32,
    /// Coefficient de restitution (rebond), plage DM-07 `[0, 1]`.
    pub restitution: f32,
    /// Coefficient de frottement de roulement, positif ou nul, sans dimension (ADR-149 D6).
    pub rolling_friction: f32,
    /// Mode de combinaison du frottement (et du roulement).
    pub friction_combine: CombineRule,
    /// Mode de combinaison de la restitution.
    pub restitution_combine: CombineRule,
    /// Index du matériau dans la table de la session, ou [`NO_MATERIAL`].
    pub index: u16,
    /// Facteur du frottement d'une roue sur ce matériau mouillé, dans [0,05 ; 1] : 1 n'a aucun effet (ADR-176 D5).
    pub wet: f32,
}

impl ContactMaterial {
    /// Plage du facteur de mouillé, en millièmes (DM-07 `wet`) : ni nul, ni plus qu'entier.
    const WET_MIN_MILLI: u16 = 50;
    const WET_MAX_MILLI: u16 = 1000;

    /// Frottement par défaut — celui de rapier, un contact neutre.
    pub const DEFAULT_FRICTION: f32 = 0.5;
    /// Restitution par défaut — celle de rapier : aucun rebond ajouté.
    pub const DEFAULT_RESTITUTION: f32 = 0.0;

    /// Matériau **assaini** depuis des valeurs venues de données (R-643 : jamais
    /// crues sur parole). Une composante non finie retombe sur son défaut, puis
    /// friction et restitution sont bornées aux plages DM-07 (`[0, 2]`, `[0, 1]`).
    /// Une valeur hors plage est ramenée, pas rejetée : un sol n'a pas de collision
    /// « invalide », seulement un matériau borné. Sans index, sans roulement, en moyenne.
    #[must_use]
    pub fn sanitized(friction: f32, restitution: f32) -> Self {
        let friction = if friction.is_finite() {
            friction
        } else {
            Self::DEFAULT_FRICTION
        };
        let restitution = if restitution.is_finite() {
            restitution
        } else {
            Self::DEFAULT_RESTITUTION
        };
        Self {
            friction: friction.clamp(0.0, 2.0),
            restitution: restitution.clamp(0.0, 1.0),
            ..Self::default()
        }
    }

    /// Le contact neutre d'un collider qui porte l'index `index`, en attendant que la table
    /// le résolve (ADR-149) : un collider créé avant la table qui le décrit prend ses valeurs
    /// à l'arrivée de celle-ci.
    #[must_use]
    pub fn unresolved(index: u16) -> Self {
        Self {
            index,
            ..Self::default()
        }
    }

    /// Le contact d'une entrée de la table (DM-07, ADR-149), assaini comme une donnée
    /// externe : plages de [`Self::sanitized`], roulement non fini ou négatif ramené à 0,
    /// mode inconnu ramené à la moyenne.
    #[must_use]
    pub fn from_table(material: &PhysicsMaterial, index: u16) -> Self {
        let rolling = material.rolling_friction;
        Self {
            rolling_friction: if rolling.is_finite() {
                rolling.max(0.0)
            } else {
                0.0
            },
            friction_combine: CombineRule::from_dm(material.friction_combine),
            restitution_combine: CombineRule::from_dm(material.restitution_combine),
            index,
            // 0 : non déclaré, donc sans effet ; sinon borné à [0,05 ; 1].
            wet: if material.wet == 0 {
                1.0
            } else {
                f32::from(material.wet.clamp(Self::WET_MIN_MILLI, Self::WET_MAX_MILLI)) / 1000.0
            },
            ..Self::sanitized(material.friction, material.restitution)
        }
    }
}

impl Default for ContactMaterial {
    fn default() -> Self {
        Self {
            friction: Self::DEFAULT_FRICTION,
            restitution: Self::DEFAULT_RESTITUTION,
            rolling_friction: 0.0,
            friction_combine: CombineRule::Average,
            restitution_combine: CombineRule::Average,
            index: NO_MATERIAL,
            wet: 1.0,
        }
    }
}

/// Un collider d'un corps : sa forme, sa densité, son matériau de contact et sa pose
/// relative au corps.
///
/// C'est l'unité d'assemblage d'un corps multi-colliders
/// ([`add_assembly`](crate::PhysicsWorld::add_assembly)) : chaque collider porte
/// **sa** densité, si bien que la masse, le centre de masse et l'inertie du corps
/// sont ceux des matériaux déclarés (R-622, moitié « calculée depuis les densités »),
/// et non d'une densité unique. Une carrosserie d'acier et des pneus de caoutchouc
/// donnent ainsi la bonne masse et le bon centre de masse.
#[derive(Debug, Clone, PartialEq)]
pub struct BodyCollider {
    /// Forme de collision.
    pub shape: Shape,
    /// Masse volumique, en kg/m³ (DM-06, R-622). Strictement positive.
    pub density: f32,
    /// Matériau de contact (friction, restitution). [`ContactMaterial::default`] pour
    /// un contact neutre.
    pub material: ContactMaterial,
    /// Translation relative au corps, en blocs.
    pub translation: Vec3,
    /// Rotation relative au corps, quaternion `(x, y, z, w)` (R-461).
    pub rotation: Quat,
}

impl Shape {
    /// La forme à l'échelle uniforme `factor` : celle que son node a dans l'asset (R-120,
    /// ADR-151 D2). Longueurs, points et positions des formes filles sont multipliés ; à
    /// `1.0`, la forme est rendue telle quelle.
    #[must_use]
    pub fn scaled(&self, factor: f32) -> Self {
        let length = |value: f32| value * factor;
        match self {
            Shape::Cuboid { half_extents } => Shape::Cuboid {
                half_extents: half_extents.map(length),
            },
            Shape::Ball { radius } => Shape::Ball {
                radius: length(*radius),
            },
            Shape::Capsule {
                half_height,
                radius,
            } => Shape::Capsule {
                half_height: length(*half_height),
                radius: length(*radius),
            },
            Shape::Cylinder {
                half_height,
                radius,
            } => Shape::Cylinder {
                half_height: length(*half_height),
                radius: length(*radius),
            },
            Shape::Cone {
                half_height,
                radius,
            } => Shape::Cone {
                half_height: length(*half_height),
                radius: length(*radius),
            },
            Shape::ConvexHull { points } => Shape::ConvexHull {
                points: points.iter().map(|point| point.map(length)).collect(),
            },
            Shape::Compound { parts } => Shape::Compound {
                parts: parts
                    .iter()
                    .map(|part| CompoundPart {
                        translation: part.translation * factor,
                        rotation: part.rotation,
                        shape: part.shape.scaled(factor),
                    })
                    .collect(),
            },
            Shape::Heightfield {
                rows,
                cols,
                heights,
                scale,
            } => Shape::Heightfield {
                rows: *rows,
                cols: *cols,
                heights: heights.clone(),
                scale: scale.map(length),
            },
        }
    }

    /// Convertit une forme de collider compilée ([`ColliderShape`], DM-06) en
    /// forme runtime (C-32, pont d'ADR-115).
    ///
    /// Les primitives (`Sphere`, `Box`, `Capsule`, `Cylinder`, `Cone`) passent
    /// directement. `ConvexHull` lit ses points dans `points` (l'annexe de la
    /// section `PHYS`) via `points_offset`/`points_count`, en indices de points :
    /// le nombre de points admissible (4..256, R-161) et la non-dégénérescence sont
    /// ensuite vérifiés par [`PhysicsWorld::add_assembly`](crate::PhysicsWorld::add_assembly).
    /// `Compound` lit ses formes filles dans `children` (l'annexe des enfants) via
    /// `children_offset`/`children_count`, chacune placée par son `local` ; une fille
    /// ne peut pas être elle-même un `Compound` (pas d'imbrication). `TriMesh` et
    /// `Heightfield` restent **interdits sur un corps dynamique** (R-160, INV-13)
    /// ([`ShapeConversionError::ForbiddenOnDynamicBody`]).
    ///
    /// # Errors
    ///
    /// [`ShapeConversionError`] selon la forme refusée, ou lorsqu'une forme indexée
    /// (`ConvexHull`, `Compound`) déborde de son annexe, ou qu'un `Compound` en
    /// imbrique un autre.
    pub fn from_collider_shape(
        shape: &ColliderShape,
        points: &[[f32; 3]],
        children: &[ColliderDesc],
    ) -> Result<Self, ShapeConversionError> {
        Ok(match *shape {
            ColliderShape::Sphere { radius } => Shape::Ball { radius },
            ColliderShape::Box { half_extents } => Shape::Cuboid { half_extents },
            ColliderShape::Capsule {
                half_height,
                radius,
            } => Shape::Capsule {
                half_height,
                radius,
            },
            ColliderShape::Cylinder {
                half_height,
                radius,
            } => Shape::Cylinder {
                half_height,
                radius,
            },
            ColliderShape::Cone {
                half_height,
                radius,
            } => Shape::Cone {
                half_height,
                radius,
            },
            ColliderShape::ConvexHull {
                points_offset,
                points_count,
            } => {
                let start = points_offset as usize;
                let end = start
                    .checked_add(points_count as usize)
                    .filter(|end| *end <= points.len())
                    .ok_or(ShapeConversionError::HullPointsOutOfRange)?;
                Shape::ConvexHull {
                    points: points[start..end].to_vec(),
                }
            }
            ColliderShape::Compound {
                children_offset,
                children_count,
            } => {
                let start = children_offset as usize;
                let end = start
                    .checked_add(children_count as usize)
                    .filter(|end| *end <= children.len())
                    .ok_or(ShapeConversionError::CompoundChildrenOutOfRange)?;
                let mut parts = Vec::with_capacity(children_count as usize);
                for child in &children[start..end] {
                    if matches!(child.shape, ColliderShape::Compound { .. }) {
                        return Err(ShapeConversionError::NestedCompound);
                    }
                    // Une fille ne référence pas d'autres filles : `&[]`.
                    let shape = Shape::from_collider_shape(&child.shape, points, &[])?;
                    parts.push(CompoundPart {
                        translation: Vec3::from_array(child.local.translation),
                        rotation: Quat::from_array(child.local.rotation),
                        shape,
                    });
                }
                Shape::Compound { parts }
            }
            ColliderShape::TriMesh { .. } | ColliderShape::Heightfield { .. } => {
                return Err(ShapeConversionError::ForbiddenOnDynamicBody);
            }
        })
    }
}

/// Ce qui empêche de convertir un [`ColliderShape`] (DM-06) en [`Shape`] runtime.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ShapeConversionError {
    /// `TriMesh`/`Heightfield` : interdits sur un corps dynamique (R-160, INV-13).
    ForbiddenOnDynamicBody,
    /// `ConvexHull` dont `points_offset`/`points_count` sort de l'annexe des points
    /// fournie — cache altéré ou incohérent (R-901).
    HullPointsOutOfRange,
    /// `Compound` dont `children_offset`/`children_count` sort de l'annexe des
    /// enfants fournie — cache altéré ou incohérent (R-901).
    CompoundChildrenOutOfRange,
    /// Une forme fille d'un `Compound` est elle-même un `Compound` : rapier ne les
    /// imbrique pas.
    NestedCompound,
}

impl fmt::Display for ShapeConversionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let message = match self {
            Self::ForbiddenOnDynamicBody => {
                "TriMesh et Heightfield sont interdits sur un corps dynamique"
            }
            Self::HullPointsOutOfRange => {
                "les points d'une enveloppe convexe sortent de l'annexe fournie"
            }
            Self::CompoundChildrenOutOfRange => {
                "les enfants d'un compound sortent de l'annexe fournie"
            }
            Self::NestedCompound => "un compound ne peut pas en imbriquer un autre",
        };
        f.write_str(message)
    }
}

impl std::error::Error for ShapeConversionError {}

/// Ce qui empêche d'ajouter un corps (§10.3).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BodyError {
    /// `ConvexHull` avec moins de 4 points.
    ConvexHullTooFewPoints,
    /// `ConvexHull` avec plus de 256 points.
    ConvexHullTooManyPoints,
    /// `ConvexHull` dont les points sont dégénérés (coplanaires ou colinéaires) :
    /// ils ne forment aucun volume.
    DegenerateConvexHull,
    /// `Compound` sans aucune forme fille.
    EmptyCompound,
    /// `Compound` avec plus de 64 formes filles.
    CompoundTooManyParts,
    /// `Heightfield` de moins de 2 lignes ou 2 colonnes : aucune cellule.
    HeightfieldTooSmall,
    /// `Heightfield` dont `heights.len()` ne vaut pas `rows * cols`.
    HeightfieldSizeMismatch,
    /// `Heightfield` dont l'échelle x/z n'est pas strictement positive, ou dont une
    /// composante d'échelle n'est pas finie.
    HeightfieldInvalidScale,
    /// `Heightfield` dont une hauteur n'est pas finie (NaN ou infinie).
    HeightfieldNonFiniteHeight,
    /// `Heightfield` portée par un corps dynamique : interdit (INV-13, R-970). Les
    /// formes concaves ne vivent que sur du décor statique ou kinematic.
    HeightfieldOnDynamicBody,
}

impl fmt::Display for BodyError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let message = match self {
            Self::ConvexHullTooFewPoints => "une enveloppe convexe exige au moins 4 points",
            Self::ConvexHullTooManyPoints => "une enveloppe convexe admet au plus 256 points",
            Self::DegenerateConvexHull => {
                "les points de l'enveloppe convexe ne forment aucun volume"
            }
            Self::EmptyCompound => "un composé doit avoir au moins une forme fille",
            Self::CompoundTooManyParts => "un composé admet au plus 64 formes filles",
            Self::HeightfieldTooSmall => {
                "un champ de hauteurs exige au moins 2 lignes et 2 colonnes"
            }
            Self::HeightfieldSizeMismatch => {
                "le nombre de hauteurs doit valoir exactement lignes × colonnes"
            }
            Self::HeightfieldInvalidScale => {
                "l'échelle x et z d'un champ de hauteurs doit être finie et strictement positive"
            }
            Self::HeightfieldNonFiniteHeight => {
                "un champ de hauteurs n'admet aucune hauteur non finie"
            }
            Self::HeightfieldOnDynamicBody => {
                "un champ de hauteurs ne peut pas être porté par un corps dynamique (INV-13)"
            }
        };
        f.write_str(message)
    }
}

impl std::error::Error for BodyError {}

/// Référence opaque d'un corps dans un [`PhysicsWorld`](crate::PhysicsWorld).
///
/// Elle enveloppe un handle `rapier` sans jamais l'exposer (R-1753) : aucun code
/// hors de ce crate ne peut lire ni fabriquer le handle sous-jacent.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct BodyId(RigidBodyHandle);

impl BodyId {
    /// Enveloppe un handle rapier.
    pub(crate) fn from_handle(handle: RigidBodyHandle) -> Self {
        Self(handle)
    }

    /// Handle rapier sous-jacent, réservé au crate.
    pub(crate) fn handle(self) -> RigidBodyHandle {
        self.0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Un `ColliderDesc` d'enfant de compound : forme + pose locale, le reste
    /// neutre (la masse et le matériau d'un compound vivent au niveau du parent).
    fn child(shape: ColliderShape, translation: [f32; 3]) -> ColliderDesc {
        ColliderDesc {
            shape,
            local: ax_model::dm::geometry::Transform {
                translation,
                ..ax_model::dm::geometry::Transform::identity()
            },
            material: u16::MAX,
            _pad: 0,
            group: u32::MAX,
            mask: u32::MAX,
            flags: 0,
            density: 1000.0,
            damage_zone: u16::MAX,
            part: u16::MAX,
            region: u16::MAX,
            _pad2: 0,
            hull_points_offset: 0,
            hull_points_count: 0,
        }
    }

    #[test]
    fn conversion_des_primitives() {
        assert_eq!(
            Shape::from_collider_shape(&ColliderShape::Sphere { radius: 2.0 }, &[], &[]).unwrap(),
            Shape::Ball { radius: 2.0 }
        );
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::Box {
                    half_extents: [1.0, 2.0, 3.0]
                },
                &[],
                &[]
            )
            .unwrap(),
            Shape::Cuboid {
                half_extents: [1.0, 2.0, 3.0]
            }
        );
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::Capsule {
                    half_height: 1.0,
                    radius: 0.5
                },
                &[],
                &[]
            )
            .unwrap(),
            Shape::Capsule {
                half_height: 1.0,
                radius: 0.5
            }
        );
    }

    #[test]
    fn conversion_de_l_enveloppe_convexe() {
        // Les points viennent de l'annexe, tranchés par offset/count.
        let cloud = [
            [0.0, 0.0, 0.0],
            [1.0, 0.0, 0.0],
            [0.0, 1.0, 0.0],
            [0.0, 0.0, 1.0],
        ];
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::ConvexHull {
                    points_offset: 0,
                    points_count: 4
                },
                &cloud,
                &[]
            )
            .unwrap(),
            Shape::ConvexHull {
                points: cloud.to_vec()
            }
        );
        // Des points hors de l'annexe : refusé, jamais de panique.
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::ConvexHull {
                    points_offset: 2,
                    points_count: 4
                },
                &cloud,
                &[]
            ),
            Err(ShapeConversionError::HullPointsOutOfRange)
        );
    }

    #[test]
    fn conversion_du_compound() {
        // Deux filles placées par leur `local` : un compound de deux formes.
        let children = [
            child(
                ColliderShape::Box {
                    half_extents: [0.5, 0.5, 0.5],
                },
                [1.0, 0.0, 0.0],
            ),
            child(ColliderShape::Sphere { radius: 0.25 }, [-1.0, 0.0, 0.0]),
        ];
        let shape = Shape::from_collider_shape(
            &ColliderShape::Compound {
                children_offset: 0,
                children_count: 2,
            },
            &[],
            &children,
        )
        .unwrap();
        let Shape::Compound { parts } = shape else {
            panic!("attendu un compound, obtenu {shape:?}");
        };
        assert_eq!(parts.len(), 2);
        assert_eq!(parts[0].translation, Vec3::new(1.0, 0.0, 0.0));
        assert_eq!(
            parts[0].shape,
            Shape::Cuboid {
                half_extents: [0.5, 0.5, 0.5]
            }
        );
        assert_eq!(parts[1].translation, Vec3::new(-1.0, 0.0, 0.0));
        assert_eq!(parts[1].shape, Shape::Ball { radius: 0.25 });
    }

    #[test]
    fn conversion_refuse_compound_hors_annexe_et_imbrique() {
        // Enfants hors de l'annexe fournie.
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::Compound {
                    children_offset: 0,
                    children_count: 2
                },
                &[],
                &[child(ColliderShape::Sphere { radius: 1.0 }, [0.0; 3])]
            ),
            Err(ShapeConversionError::CompoundChildrenOutOfRange)
        );
        // Une fille qui est elle-même un compound : refusée (pas d'imbrication).
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::Compound {
                    children_offset: 0,
                    children_count: 1
                },
                &[],
                &[child(
                    ColliderShape::Compound {
                        children_offset: 0,
                        children_count: 0
                    },
                    [0.0; 3]
                )]
            ),
            Err(ShapeConversionError::NestedCompound)
        );
    }

    #[test]
    fn conversion_refuse_les_formes_interdites() {
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::TriMesh {
                    vertices_offset: 0,
                    vertices_count: 3,
                    indices_offset: 0,
                    indices_count: 3
                },
                &[],
                &[]
            ),
            Err(ShapeConversionError::ForbiddenOnDynamicBody)
        );
        assert_eq!(
            Shape::from_collider_shape(
                &ColliderShape::Heightfield {
                    rows: 2,
                    cols: 2,
                    data_offset: 0,
                    scale: [1.0, 1.0, 1.0]
                },
                &[],
                &[]
            ),
            Err(ShapeConversionError::ForbiddenOnDynamicBody)
        );
    }

    #[test]
    fn le_materiau_de_contact_par_defaut_est_neutre() {
        // Le défaut reprend celui de rapier : aucun changement de comportement là où
        // aucun matériau n'est déclaré.
        let m = ContactMaterial::default();
        assert_eq!(m.friction, ContactMaterial::DEFAULT_FRICTION);
        assert_eq!(m.restitution, ContactMaterial::DEFAULT_RESTITUTION);
    }

    #[test]
    fn le_materiau_assaini_borne_et_neutralise() {
        // Hors plage → ramené aux bornes DM-07 ; non fini → défaut. Jamais rejeté :
        // un sol garde sa collision, seulement un matériau borné.
        let bas = ContactMaterial::sanitized(-1.0, -0.5);
        assert_eq!(bas.friction, 0.0);
        assert_eq!(bas.restitution, 0.0);

        let haut = ContactMaterial::sanitized(9.0, 9.0);
        assert_eq!(haut.friction, 2.0); // plage [0, 2]
        assert_eq!(haut.restitution, 1.0); // plage [0, 1]

        let non_fini = ContactMaterial::sanitized(f32::NAN, f32::INFINITY);
        assert_eq!(non_fini.friction, ContactMaterial::DEFAULT_FRICTION);
        assert_eq!(non_fini.restitution, ContactMaterial::DEFAULT_RESTITUTION);

        // Une valeur déjà dans la plage passe inchangée.
        let ok = ContactMaterial::sanitized(1.2, 0.3);
        assert_eq!(ok.friction, 1.2);
        assert_eq!(ok.restitution, 0.3);
    }

    #[test]
    fn adr149_le_materiau_d_une_table_est_assaini() {
        let mut entree = PhysicsMaterial {
            name_hash: 1,
            friction: 9.0,
            restitution: -1.0,
            rolling_friction: f32::NAN,
            friction_combine: combine::MIN,
            restitution_combine: 77,
            wet: 0,
            density: 1.0,
            hardness: 0.0,
            stiffness: 1.0,
            elasticity: 0.0,
            plasticity: 0.0,
            yield_strength: 1.0,
            fracture_strength: 1.0,
            deformation_resistance: 1.0,
            max_strain: 0.0,
            damping: 0.0,
            fracture_energy: 1.0,
            hardness_pressure: 1.0e5,
            indenter_radius_ref: 1.0,
            spread_factor: 1.0,
            thickness_spread: 0.0,
            damage_multiplier: 1.0,
            energy_absorption: 0.0,
            scratch_resistance: 0.0,
            burn_threshold: 0.0,
            soil_rate: 0.0,
            sound_group: 0,
            particle_group: 0,
            flags: 0,
        };
        let m = ContactMaterial::from_table(&entree, 4);
        assert_eq!(
            (m.friction, m.restitution, m.rolling_friction),
            (2.0, 0.0, 0.0)
        );
        assert_eq!(m.friction_combine, CombineRule::Min);
        assert_eq!(m.restitution_combine, CombineRule::Average, "mode inconnu");
        assert_eq!(m.index, 4);

        entree.rolling_friction = -3.0;
        assert_eq!(
            ContactMaterial::from_table(&entree, 4).rolling_friction,
            0.0
        );
        entree.rolling_friction = 0.25;
        entree.restitution_combine = combine::MULTIPLY;
        let m = ContactMaterial::from_table(&entree, 4);
        assert_eq!(m.rolling_friction, 0.25);
        assert_eq!(m.restitution_combine, CombineRule::Multiply);
    }

    #[test]
    fn adr149_a_modes_differents_le_plus_fort_l_emporte() {
        use CombineRule::{Average, Max, Min, Multiply};
        assert_eq!(CombineRule::combine((0.2, Average), (0.8, Average)), 0.5);
        assert_eq!(CombineRule::combine((0.2, Min), (0.8, Average)), 0.2);
        assert_eq!(CombineRule::combine((0.2, Min), (0.8, Multiply)), 0.2 * 0.8);
        assert_eq!(CombineRule::combine((0.2, Multiply), (0.8, Max)), 0.8);
        // Symétrique : l'ordre de la paire ne compte pas.
        assert_eq!(
            CombineRule::combine((0.8, Max), (0.2, Min)),
            CombineRule::combine((0.2, Min), (0.8, Max))
        );
        assert_eq!(
            [Average, Min, Multiply, Max].map(|rule| CombineRule::from_dm(rule as u8)),
            [Average, Min, Multiply, Max],
            "valeurs DM-07 de combine"
        );
    }

    #[test]
    fn adr176_d5_le_facteur_mouille_d_une_table_est_borne_et_zero_veut_dire_sans_effet() {
        let table = |wet: u16| {
            let entree = PhysicsMaterial {
                name_hash: 1,
                friction: 1.0,
                restitution: 0.0,
                rolling_friction: 0.0,
                friction_combine: combine::AVERAGE,
                restitution_combine: combine::AVERAGE,
                wet,
                density: 1.0,
                hardness: 0.0,
                stiffness: 1.0,
                elasticity: 0.0,
                plasticity: 0.0,
                yield_strength: 1.0,
                fracture_strength: 1.0,
                deformation_resistance: 1.0,
                max_strain: 0.0,
                damping: 0.0,
                fracture_energy: 1.0,
                hardness_pressure: 1.0e5,
                indenter_radius_ref: 1.0,
                spread_factor: 1.0,
                thickness_spread: 0.0,
                damage_multiplier: 1.0,
                energy_absorption: 0.0,
                scratch_resistance: 0.0,
                burn_threshold: 0.0,
                soil_rate: 0.0,
                sound_group: 0,
                particle_group: 0,
                flags: 0,
            };
            ContactMaterial::from_table(&entree, 3).wet
        };
        assert_eq!(table(0), 1.0, "non déclaré : aucun effet");
        assert_eq!(table(750), 0.75);
        assert_eq!(table(1000), 1.0);
        assert_eq!(table(10), 0.05, "borné par le bas");
        assert_eq!(table(5000), 1.0, "borné par le haut");
        assert_eq!(ContactMaterial::default().wet, 1.0);
    }

    #[test]
    fn adr149_un_collider_en_attente_de_sa_table_est_neutre() {
        let m = ContactMaterial::unresolved(7);
        assert_eq!(m.index, 7);
        assert_eq!(
            ContactMaterial {
                index: NO_MATERIAL,
                ..m
            },
            ContactMaterial::default()
        );
        assert_eq!(ContactMaterial::default().index, NO_MATERIAL);
    }
}
