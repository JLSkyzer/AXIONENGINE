//! Les zones d'environnement qu'un mod déclare (ADR-214 D3, CAP-95) : une boîte, une sphère ou toute la dimension, avec
//! un fondu en bord, qui change le vent, les rafales, la densité et la température de l'air, la gravité (ADR-220 D1) et
//! l'adhérence du sol. Le natif les échantillonne au point de chaque force ; Java en tire la pluie et le mouillé.
//!
//! Les zones s'appliquent dans l'ordre où Java les envoie — par priorité, puis par identifiant — chacune selon son
//! opération : remplacer, ajouter, multiplier, pondérée par son poids au point (0 hors de la zone, 1 au-delà du fondu).
//! Aucune table de hachage parcourue, aucune fonction transcendante (R-510, R-1020).

use ax_math::{DVec3, Vec3};

use crate::forces::Gusts;

/// La forme d'une zone.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum ZoneShape {
    /// Une boîte alignée sur les axes du monde, en blocs du monde, `min ≤ max` sur chaque axe.
    Box {
        /// Le coin bas.
        min: DVec3,
        /// Le coin haut.
        max: DVec3,
    },
    /// Une sphère, en blocs du monde.
    Sphere {
        /// Son centre.
        center: DVec3,
        /// Son rayon, strictement positif.
        radius: f64,
    },
    /// Toute la dimension : le poids vaut 1 partout.
    Dimension,
}

/// Comment une zone change une valeur.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ZoneOp {
    /// La valeur devient celle de la zone.
    Replace,
    /// La valeur de la zone s'ajoute.
    Add,
    /// La valeur est multipliée par celle de la zone (composante par composante pour un vecteur).
    Multiply,
}

impl ZoneOp {
    /// L'opération d'un code de la frontière : 0 remplacer, 1 ajouter, 2 multiplier.
    #[must_use]
    pub fn from_code(code: u32) -> Option<Self> {
        match code {
            0 => Some(Self::Replace),
            1 => Some(Self::Add),
            2 => Some(Self::Multiply),
            _ => None,
        }
    }

    /// Applique l'opération à un scalaire, au poids `weight` de la zone : 0 laisse `value`, 1 applique tout.
    #[must_use]
    pub fn scalar(self, value: f32, zone: f32, weight: f32) -> f32 {
        match self {
            // Au poids plein, la valeur même de la zone, sans l'arrondi d'une interpolation.
            Self::Replace if weight >= 1.0 => zone,
            Self::Replace => value + (zone - value) * weight,
            Self::Add => value + zone * weight,
            Self::Multiply => value * (1.0 + (zone - 1.0) * weight),
        }
    }

    /// Applique l'opération à un vecteur, composante par composante.
    #[must_use]
    pub fn vector(self, value: Vec3, zone: Vec3, weight: f32) -> Vec3 {
        Vec3::new(
            self.scalar(value.x, zone.x, weight),
            self.scalar(value.y, zone.y, weight),
            self.scalar(value.z, zone.z, weight),
        )
    }
}

/// Une zone d'environnement, telle que le natif la reçoit (`SET_ENV_ZONES`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EnvironmentZone {
    /// Sa forme.
    pub shape: ZoneShape,
    /// La largeur du fondu en bord, en blocs, positive ou nulle : le poids monte de 0 au bord à 1 à `fade` à l'intérieur.
    pub fade: f32,
    /// Le vent, en m/s.
    pub wind: Option<(Vec3, ZoneOp)>,
    /// La gravité, en m/s² (ADR-220 D1).
    pub gravity: Option<(Vec3, ZoneOp)>,
    /// La masse volumique de l'air, en kg/m³.
    pub air_density: Option<(f32, ZoneOp)>,
    /// La température de l'air, en K.
    pub air_temperature: Option<(f32, ZoneOp)>,
    /// Le facteur d'adhérence du sol, de 0 à 4.
    pub grip: Option<(f32, ZoneOp)>,
    /// Des rafales qui remplacent, au poids de la zone, celles de la dimension.
    pub gusts: Option<Gusts>,
}

/// Le plus grand vent qu'une zone porte, en m/s (ADR-214 D3, « Bornes »).
pub const MAX_ZONE_WIND: f32 = 1.0e4;
/// La plus grande gravité qu'une zone porte, en m/s² : la borne de `physics.gravity`.
pub const MAX_ZONE_GRAVITY: f32 = 50.0;
/// La plus grande densité, température ou adhérence qu'une zone porte (ADR-214 D3).
pub const MAX_ZONE_VALUE: f32 = 1.0e4;
/// Le plus grand facteur d'adhérence (ADR-214 D3).
pub const MAX_ZONE_GRIP: f32 = 4.0;

impl EnvironmentZone {
    /// Vrai si la zone est dans ses bornes (ADR-214 D3) : forme finie et non vide, fondu positif, vent ≤ 10⁴ m/s,
    /// gravité ≤ 50 m/s², densité dans [0 ; 10⁴], température dans ]0 ; 10⁴] (remplacée) ou finie, adhérence dans
    /// [0 ; 4], rafales valides. Une valeur ajoutée ou multipliée est bornée de même. Le natif refuse la commande entière
    /// (compte `sanitized`) ; Java a déjà refusé et nommé la zone avec son mod.
    #[must_use]
    pub fn is_valid(&self) -> bool {
        let shape = match self.shape {
            ZoneShape::Box { min, max } => {
                min.is_finite() && max.is_finite() && min.cmple(max).all()
            }
            ZoneShape::Sphere { center, radius } => {
                center.is_finite() && radius.is_finite() && radius > 0.0
            }
            ZoneShape::Dimension => true,
        };
        let vector = |effect: Option<(Vec3, ZoneOp)>, max: f32| {
            effect.is_none_or(|(value, _)| value.is_finite() && value.length() <= max)
        };
        let scalar = |effect: Option<(f32, ZoneOp)>, min: f32, max: f32| {
            effect.is_none_or(|(value, _)| value.is_finite() && value >= min && value <= max)
        };
        shape
            && self.fade.is_finite()
            && self.fade >= 0.0
            && vector(self.wind, MAX_ZONE_WIND)
            && vector(self.gravity, MAX_ZONE_GRAVITY)
            && scalar(self.air_density, 0.0, MAX_ZONE_VALUE)
            && scalar(self.air_temperature, -MAX_ZONE_VALUE, MAX_ZONE_VALUE)
            && self
                .air_temperature
                .is_none_or(|(value, op)| op != ZoneOp::Replace || value > 0.0)
            && scalar(self.grip, 0.0, MAX_ZONE_GRIP)
            && self.gusts.is_none_or(|gusts| gusts.is_valid())
    }

    /// Le poids de la zone au point `world` (blocs du monde) : 0 dehors, 1 au-delà du fondu, linéaire entre les deux.
    #[must_use]
    pub fn weight(&self, world: DVec3) -> f32 {
        let inside = match self.shape {
            ZoneShape::Dimension => return 1.0,
            ZoneShape::Box { min, max } => {
                let below = world - min;
                let above = max - world;
                below.min(above).min_element()
            }
            ZoneShape::Sphere { center, radius } => radius - world.distance(center),
        };
        if inside < 0.0 {
            0.0
        } else if self.fade <= 0.0 || inside >= f64::from(self.fade) {
            1.0
        } else {
            (inside / f64::from(self.fade)) as f32
        }
    }
}

/// Ce que l'environnement est en un point, zones comprises (ADR-214 D3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ZoneSample {
    /// Le vent, rafales comprises, en m/s.
    pub wind: Vec3,
    /// La gravité, en m/s².
    pub gravity: Vec3,
    /// La masse volumique de l'air, en kg/m³.
    pub air_density: f32,
    /// La température de l'air, en K.
    pub air_temperature: f32,
    /// Le facteur d'adhérence du sol.
    pub grip: f32,
}

/// Ce qui ne dépend pas des zones en un point : la base sur laquelle elles agissent.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ZoneBase {
    /// Le vent uniforme de la dimension.
    pub wind: Vec3,
    /// La rafale de la dimension en ce point, à cet instant.
    pub gust: Vec3,
    /// La gravité de la dimension.
    pub gravity: Vec3,
    /// La densité de l'air de la dimension à l'altitude du point.
    pub air_density: f32,
    /// La température de l'air de la dimension.
    pub air_temperature: f32,
}

/// Compose les zones, dans leur ordre, sur la base d'un point (ADR-214 D3).
#[must_use]
pub fn sample_zones(
    zones: &[EnvironmentZone],
    world: DVec3,
    time: f64,
    base: ZoneBase,
) -> ZoneSample {
    let mut wind = base.wind;
    let mut gust = base.gust;
    let mut gravity = base.gravity;
    let mut air_density = base.air_density;
    let mut air_temperature = base.air_temperature;
    let mut grip = 1.0;
    for zone in zones {
        let weight = zone.weight(world);
        if weight <= 0.0 {
            continue;
        }
        if let Some((value, op)) = zone.wind {
            wind = op.vector(wind, value, weight);
        }
        if let Some(gusts) = &zone.gusts {
            gust = ZoneOp::Replace.vector(gust, gusts.sample(world, time), weight);
        }
        if let Some((value, op)) = zone.gravity {
            gravity = op.vector(gravity, value, weight);
        }
        if let Some((value, op)) = zone.air_density {
            air_density = op.scalar(air_density, value, weight).max(0.0);
        }
        if let Some((value, op)) = zone.air_temperature {
            air_temperature = op.scalar(air_temperature, value, weight);
        }
        if let Some((value, op)) = zone.grip {
            grip = op.scalar(grip, value, weight).clamp(0.0, MAX_ZONE_GRIP);
        }
    }
    ZoneSample {
        wind: wind + gust,
        gravity,
        air_density,
        air_temperature,
        grip,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn boite() -> EnvironmentZone {
        EnvironmentZone {
            shape: ZoneShape::Box {
                min: DVec3::new(0.0, 0.0, 0.0),
                max: DVec3::new(100.0, 100.0, 100.0),
            },
            fade: 10.0,
            wind: Some((Vec3::new(5.0, 0.0, 0.0), ZoneOp::Add)),
            gravity: None,
            air_density: Some((0.5, ZoneOp::Multiply)),
            air_temperature: Some((260.0, ZoneOp::Replace)),
            grip: Some((0.8, ZoneOp::Multiply)),
            gusts: None,
        }
    }

    fn base() -> ZoneBase {
        ZoneBase {
            wind: Vec3::new(1.0, 0.0, 0.0),
            gust: Vec3::ZERO,
            gravity: Vec3::new(0.0, -9.81, 0.0),
            air_density: 1.2,
            air_temperature: 288.0,
        }
    }

    #[test]
    fn adr214_le_poids_d_une_zone_et_son_fondu() {
        let zone = boite();
        assert_eq!(zone.weight(DVec3::new(-1.0, 50.0, 50.0)), 0.0, "dehors");
        assert_eq!(zone.weight(DVec3::new(50.0, 50.0, 50.0)), 1.0, "au cœur");
        assert_eq!(zone.weight(DVec3::new(5.0, 50.0, 50.0)), 0.5, "à mi-fondu");
        assert_eq!(zone.weight(DVec3::new(0.0, 50.0, 50.0)), 0.0, "au bord");
        let sphere = EnvironmentZone {
            shape: ZoneShape::Sphere {
                center: DVec3::ZERO,
                radius: 20.0,
            },
            ..zone
        };
        assert_eq!(sphere.weight(DVec3::new(15.0, 0.0, 0.0)), 0.5);
        assert_eq!(sphere.weight(DVec3::new(25.0, 0.0, 0.0)), 0.0);
        let partout = EnvironmentZone {
            shape: ZoneShape::Dimension,
            ..zone
        };
        assert_eq!(partout.weight(DVec3::splat(1.0e9)), 1.0);
    }

    #[test]
    fn adr214_les_zones_se_composent_dans_leur_ordre() {
        let au_coeur = DVec3::new(50.0, 50.0, 50.0);
        let lu = sample_zones(&[boite()], au_coeur, 0.0, base());
        assert_eq!(lu.wind, Vec3::new(6.0, 0.0, 0.0), "ajouté");
        assert_eq!(lu.air_density, 0.6, "multiplié");
        assert_eq!(lu.air_temperature, 260.0, "remplacé");
        assert_eq!(lu.grip, 0.8);
        assert_eq!(
            lu.gravity,
            base().gravity,
            "sans gravité déclarée, celle de la dimension"
        );
        // Hors de toute zone, la base.
        let dehors = sample_zones(&[boite()], DVec3::splat(-5.0), 0.0, base());
        assert_eq!(dehors.wind, base().wind);
        assert_eq!(dehors.grip, 1.0);
        // L'ordre compte : remplacer puis ajouter n'est pas ajouter puis remplacer.
        let remplace = EnvironmentZone {
            wind: Some((Vec3::new(0.0, 0.0, 2.0), ZoneOp::Replace)),
            ..boite()
        };
        let a = sample_zones(&[remplace, boite()], au_coeur, 0.0, base());
        let b = sample_zones(&[boite(), remplace], au_coeur, 0.0, base());
        assert_eq!(a.wind, Vec3::new(5.0, 0.0, 2.0));
        assert_eq!(b.wind, Vec3::new(0.0, 0.0, 2.0));
        // ADR-220 D1 : la gravité d'une zone, au fondu près.
        let lune = EnvironmentZone {
            gravity: Some((Vec3::new(0.0, -1.62, 0.0), ZoneOp::Replace)),
            ..boite()
        };
        assert_eq!(
            sample_zones(&[lune], au_coeur, 0.0, base()).gravity,
            Vec3::new(0.0, -1.62, 0.0)
        );
        let mi = sample_zones(&[lune], DVec3::new(5.0, 50.0, 50.0), 0.0, base()).gravity;
        assert!((mi.y - (-9.81 + (-1.62 + 9.81) * 0.5)).abs() < 1e-5, "{mi}");
    }

    #[test]
    fn adr214_une_zone_hors_bornes_est_refusee() {
        assert!(boite().is_valid());
        for faux in [
            EnvironmentZone {
                fade: -1.0,
                ..boite()
            },
            EnvironmentZone {
                wind: Some((Vec3::new(2.0e4, 0.0, 0.0), ZoneOp::Add)),
                ..boite()
            },
            EnvironmentZone {
                gravity: Some((Vec3::new(0.0, -60.0, 0.0), ZoneOp::Replace)),
                ..boite()
            },
            EnvironmentZone {
                air_density: Some((-0.1, ZoneOp::Replace)),
                ..boite()
            },
            EnvironmentZone {
                air_temperature: Some((0.0, ZoneOp::Replace)),
                ..boite()
            },
            EnvironmentZone {
                grip: Some((5.0, ZoneOp::Multiply)),
                ..boite()
            },
            EnvironmentZone {
                shape: ZoneShape::Box {
                    min: DVec3::splat(10.0),
                    max: DVec3::splat(0.0),
                },
                ..boite()
            },
            EnvironmentZone {
                shape: ZoneShape::Sphere {
                    center: DVec3::ZERO,
                    radius: 0.0,
                },
                ..boite()
            },
        ] {
            assert!(!faux.is_valid(), "{faux:?}");
        }
        // Une température ajoutée peut être négative : un refroidissement.
        assert!(EnvironmentZone {
            air_temperature: Some((-20.0, ZoneOp::Add)),
            ..boite()
        }
        .is_valid());
    }
}
