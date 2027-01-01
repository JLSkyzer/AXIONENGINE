//! Les chenilles au natif (ADR-217 D2, D3, D4, tranche 2).
//!
//! Une chenille est une **bande** et des **échantillons de contact**. La bande a une vitesse et une inertie : c'est, pour
//! le groupe motopropulseur, une roue motrice de plus, de rayon celui du barbotin, que le moteur, le différentiel, la
//! pédale et le frein à main mènent comme une roue (D3). Elle touche le sol par ses échantillons :
//!
//! - **sous chaque galet** et **entre deux galets**, un rayon vers le bas du corps et sa suspension, la même fonction que
//!   celle d'une roue ; un échantillon intermédiaire prend le centre, le rayon et la suspension interpolés de ses deux
//!   voisins (D2) ;
//! - **sur les rampes** du barbotin et du tendeur, des rayons lancés selon la normale sortante du tracé, à faible
//!   débattement : c'est par eux que la chenille monte une marche. Une surface moins raide que le tracé en ce point — un
//!   sol, une pente — les porte selon sa propre normale, jamais selon le rayon ([`ramp_support`]).
//!
//! Chaque échantillon porte sa charge. La force longitudinale de la bande — celle que le pneu donne au glissement de la
//! bande contre le sol, moyenné par la charge — se répartit sur les échantillons au prorata de leur charge, le long de la
//! bande en ce point : sur une rampe, elle tire vers le haut. La force latérale se calcule à chaque échantillon, de son
//! propre glissement latéral, cercle de friction compris : la résistance à la rotation d'une longue chenille en naît,
//! sans terme inventé.

use super::{Push, Vehicle};
use crate::debug::ROUND_SUBDIVISIONS;
use crate::world::impacts::{Support, SupportGround};
use crate::world::{inverse_effective_mass_term, PhysicsWorld};
use ax_math::{Mat3, Quat, Vec3};
use ax_model::dm::debug::DebugSegment;
use ax_model::dm::scene::NONE_U16;
use ax_model::dm::tracks::{track_report_flags, TrackReport};
use ax_model::dm::vehicle::{
    vehicle_flags, wheel_flags, SuspensionDesc, VehicleDesc, VehicleInput, WheelDesc, MAX_WHEELS,
};
use ax_vehicle::powertrain::WheelDrive;
use ax_vehicle::{brakes, differential, suspension, tire};
use rapier3d::prelude::{
    Collider, ColliderHandle, QueryFilter as RapierQueryFilter, QueryFilterFlags, Ray,
    RigidBodyHandle,
};

/// Chenilles par véhicule, au plus (ADR-217 D1).
pub const MAX_TRACKS: usize = 8;
/// Galets par chenille, au plus (ADR-217 D1).
pub const MAX_ROAD_WHEELS: usize = 16;
/// Échantillons entre deux galets, au plus (D2) ; le défaut est 1.
pub const MAX_SAMPLES_PER_GAP: u8 = 4;
/// Les angles des échantillons de rampe, depuis le bas, vers l'extérieur du tracé, en radians : 30° et 60°.
const RAMP_ANGLES: [f32; 2] = [std::f32::consts::FRAC_PI_6, std::f32::consts::FRAC_PI_3];
/// Ce qu'un échantillon de rampe comprime au plus, en blocs, au-delà du rayon de sa roue : le faible débattement de D2.
const RAMP_TRAVEL: f32 = 0.1;
/// Le cosinus entre un rayon de rampe et la normale touchée, au moins, quand il divise une charge : celui du rayon le plus
/// incliné (60°) sur un sol parallèle au corps. En deçà, le rayon rase la surface et la division s'emballerait.
const RAMP_MIN_COSINE: f32 = 0.5;
/// Les rangs d'appui réservés à chaque chenille, après ceux des roues (ADR-235 D5).
const TRACK_SLOTS: u32 = 1 << 12;
/// Le frottement de roulement qu'une chenille garde sur tout sol, quel que soit le matériau qui le porte (A307) : la
/// résistance de la bande qui plie à chaque maillon, de ses axes et de ses galets, qu'aucun matériau de sol ne dit. Sans
/// elle, une bande libre sur un sol qui n'en déclare pas ne perd rien : l'engin lancé par le tassement de sa pose, ou par
/// le réveil de son conducteur, roule indéfiniment à sa vitesse résiduelle — le glissement de 0,7 mm par tick que
/// l'essai de prédiction (T-415) a vu sur le tombereau garé. Un matériau qui déclare plus l'emporte. Valeur de départ
/// d'ingénierie (quelques centièmes pour une chenille sur sol dur), non mesurée ici : `tests/tracks.rs` en mesure l'effet.
pub const TRACK_ROLLING_FRICTION: f32 = 0.03;
/// La constante de temps de la part intégrale du couple de transfert de la direction, en secondes (D4) : elle reprend en
/// régime établi ce que le sol oppose aux bandes.
const STEER_INTEGRAL_TIME: f32 = 0.2;
/// La direction se désengage d'un côté (`clutch_brake`) au-delà de cette commande.
const CLUTCH_THRESHOLD: f32 = 0.05;

/// Un barbotin ou un tendeur : son centre dans le repère du corps et son rayon.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Roller {
    /// Son centre, en blocs.
    pub center: Vec3,
    /// Son rayon, en blocs.
    pub radius: f32,
}

/// Un galet porteur : son centre au repos dans le repère du corps, son rayon et sa suspension.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RoadWheel {
    /// Son centre au repos, en blocs ; posé comme une roue (§6.5), ressort déjà comprimé de `g / raideur`.
    pub center: Vec3,
    /// Son rayon, en blocs.
    pub radius: f32,
    /// Sa suspension, comme celle d'une roue (12.3).
    pub suspension: SuspensionDesc,
}

/// Le mode de la direction d'un engin chenillé (ADR-217 D4).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TrackSteeringMode {
    /// `steer` commande un écart de vitesse entre les côtés ; un couple de transfert, borné, passe du côté intérieur à
    /// l'extérieur, de somme nulle.
    Differential,
    /// `steer` désengage puis freine le côté intérieur : l'engin tourne autour de la chenille arrêtée.
    ClutchBrake,
}

/// La direction d'un engin chenillé (ADR-217 D4).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TrackSteering {
    /// Le mode.
    pub mode: TrackSteeringMode,
    /// `differential` : le couple de transfert au plus, en N·m au barbotin ; `clutch_brake` : le couple du frein du côté
    /// intérieur à `steer` entier.
    pub max_torque: f32,
    /// `differential` : à l'arrêt, `steer` seul fait tourner les deux bandes en sens opposés.
    pub pivot: bool,
    /// L'écart de vitesse de bande entre les côtés que `steer` entier commande à l'arrêt, en m/s (avec `pivot`).
    pub pivot_speed: f32,
}

/// Une chenille (ADR-217 D1), dans le repère du corps qui la porte.
#[derive(Debug, Clone, PartialEq)]
pub struct TrackSpec {
    /// Le rang du corps qui la porte dans `bodies`.
    pub body: usize,
    /// Le barbotin, qui reçoit le couple.
    pub sprocket: Roller,
    /// Le tendeur.
    pub idler: Roller,
    /// Les galets, au moins deux.
    pub road_wheels: Vec<RoadWheel>,
    /// Les échantillons entre deux galets voisins, de 0 à [`MAX_SAMPLES_PER_GAP`].
    pub samples_per_gap: u8,
    /// Des échantillons de rampe au barbotin et au tendeur (D2) ; faux seulement pour un témoin.
    pub ramps: bool,
    /// L'inertie de la bande et de ce qu'elle entraîne, ramenée au barbotin, en kg·m².
    pub inertia: f32,
    /// Le pneu de la bande : ses coefficients, ses courbes, son mouillé ; ni sa suspension ni son rayon ne servent.
    pub tire: WheelDesc,
    /// Le barbotin reçoit le couple du groupe motopropulseur.
    pub driven: bool,
}

/// Ce qui empêche de poser des chenilles sur un véhicule (refus nommés).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TrackError {
    /// L'assembly n'est pas un véhicule.
    NotAVehicle,
    /// Plus de [`MAX_TRACKS`] chenilles, ou plus de [`MAX_WHEELS`] roues et chenilles ensemble.
    TooManyTracks,
    /// Une chenille a moins de deux galets ou plus de [`MAX_ROAD_WHEELS`].
    RoadWheels,
    /// Plus de [`MAX_SAMPLES_PER_GAP`] échantillons entre deux galets.
    Samples,
    /// Un rang de corps hors de l'assembly.
    Body,
    /// Une valeur non finie, un rayon, une inertie, un débattement ou un couple de direction qui n'est pas positif.
    Value,
}

/// Le genre d'un échantillon.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SampleKind {
    /// Sous un galet ou entre deux : un rayon vers le bas du corps, sa suspension.
    Ground,
    /// Sur la rampe d'un barbotin ou d'un tendeur, selon la normale sortante.
    Ramp,
}

/// Un échantillon de contact, dans le repère du corps.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Sample {
    kind: SampleKind,
    /// `Ground` : le centre au repos de sa roue ; `Ramp` : le centre du barbotin ou du tendeur.
    center: Vec3,
    /// Le rayon de sa roue.
    radius: f32,
    /// Sa suspension ; celle d'une rampe a `RAMP_TRAVEL` de débattement et aucune longueur de repos.
    suspension: SuspensionDesc,
    /// `Ramp` : la direction du rayon, unitaire, vers l'extérieur du tracé.
    direction: Vec3,
    /// `Ground` : la hauteur de l'ancrage au-dessus du centre au repos.
    anchor_height: f32,
    /// `Ground` : la compression à l'équilibre, en fraction du débattement : celle où le modèle est dessiné.
    settled: f32,
}

/// L'état d'un échantillon au sous-pas.
#[derive(Debug, Clone, Copy, Default)]
struct SampleContact {
    grounded: bool,
    /// Le point de contact.
    point: Vec3,
    /// La direction de la charge sur le corps.
    normal: Vec3,
    /// La direction de la bande en ce point, celle où elle pousse le corps quand elle tourne en marche avant.
    tangent: Vec3,
    /// La droite de la bande en ce point.
    right: Vec3,
    /// La charge, en newtons.
    load: f32,
    /// Le coefficient du matériau touché, usure et mouillé compris.
    surface: f32,
    /// La vitesse du contact sur le sol le long de `tangent`, gravité du sous-pas comprise.
    ground_speed: f32,
    /// Sa vitesse vers `right`.
    lateral_speed: f32,
    /// Le point de contact relatif au centre de masse du corps.
    offset: Vec3,
    /// Le corps dynamique touché.
    ground: Option<RigidBodyHandle>,
    /// La compression de la suspension de l'échantillon, en fraction du débattement.
    compression: f32,
}

impl SampleContact {
    /// La réaction `impulse` du frottement de la bande sur le corps `ground` : elle ne l'entraîne pas au-delà de la vitesse de
    /// la bande, `band` le long de `tangent` (ADR-248).
    fn friction_push(
        &self,
        carrier: RigidBodyHandle,
        ground: RigidBodyHandle,
        impulse: Vec3,
        band: f32,
    ) -> Push {
        let slip = self.tangent * (self.ground_speed - band) + self.right * self.lateral_speed;
        Push {
            carrier: (carrier, self.point),
            ground,
            impulse,
            point: self.point,
            gain: slip.dot(impulse.normalize_or_zero()),
        }
    }
}

/// Une chenille posée.
#[derive(Debug, Clone)]
struct Track {
    spec: TrackSpec,
    carrier: RigidBodyHandle,
    /// Le côté : `-1` à gauche du centre de masse, `1` à droite.
    side: f32,
    /// Le barbotin est devant le centre de masse : la pédale y prend `max_torque_front` (D7 d'ADR-159).
    front: bool,
    samples: Vec<Sample>,
    contacts: Vec<SampleContact>,
    /// Le couple qu'un contrôleur pose sur son barbotin, en N·m (ADR-217 D3) ; il vaut jusqu'au prochain appel.
    controller_torque: f32,
    /// Le chemin que la bande a parcouru, en mètres (D6) : la somme de sa vitesse sur chaque sous-pas.
    travel: f64,
}

/// Les chenilles d'un véhicule, la direction qui les mène, et la description que voit le groupe motopropulseur.
#[derive(Debug, Clone)]
pub(super) struct Tracks {
    tracks: Vec<Track>,
    steering: TrackSteering,
    /// La description du véhicule, une roue de plus par chenille : sa bande.
    drive_desc: VehicleDesc,
    /// La part de couple de l'arbre de chaque roue puis de chaque bande, celle du différentiel.
    shares: Vec<f32>,
    /// La part intégrale du couple de transfert de la direction, en N·m (D4) ; remise à zéro sans `steer`.
    steer_integral: f32,
}

/// L'état d'une chenille que rendent les essais et, plus tard, les sources (D6) : la vitesse de sa bande et la charge
/// de chaque échantillon.
#[derive(Debug, Clone, PartialEq)]
pub struct TrackState {
    /// La vitesse de la bande, en m/s, positive en marche avant.
    pub speed: f32,
    /// La charge de chaque échantillon au dernier sous-pas, en newtons ; ceux des galets et entre eux d'abord, puis les
    /// rampes.
    pub loads: Vec<f32>,
    /// Le nombre d'échantillons de sol, ceux d'avant les rampes dans `loads`.
    pub ground_samples: usize,
}

fn finite_positive(value: f32) -> bool {
    value.is_finite() && value > 0.0
}

impl TrackSpec {
    fn check(&self, bodies: usize) -> Result<(), TrackError> {
        if self.road_wheels.len() < 2 || self.road_wheels.len() > MAX_ROAD_WHEELS {
            return Err(TrackError::RoadWheels);
        }
        if self.samples_per_gap > MAX_SAMPLES_PER_GAP {
            return Err(TrackError::Samples);
        }
        if self.body >= bodies {
            return Err(TrackError::Body);
        }
        let rollers = [self.sprocket, self.idler];
        let ok = rollers
            .iter()
            .all(|r| r.center.is_finite() && finite_positive(r.radius))
            && self.road_wheels.iter().all(|w| {
                w.center.is_finite()
                    && finite_positive(w.radius)
                    && finite_positive(w.suspension.max_travel)
                    && w.suspension.stiffness >= 0.0
                    && w.suspension.rest_length >= 0.0
            })
            && finite_positive(self.inertia);
        if ok {
            Ok(())
        } else {
            Err(TrackError::Value)
        }
    }

    /// Les échantillons : chaque galet, puis `samples_per_gap` entre lui et le suivant, dans l'ordre des galets ; puis
    /// les rampes du barbotin et du tendeur.
    fn samples(&self, gravity: f32) -> Vec<Sample> {
        let ground = |center: Vec3, radius: f32, suspension: SuspensionDesc| {
            let settled = if suspension.stiffness > 0.0 {
                (gravity / suspension.stiffness).min(1.0)
            } else {
                0.0
            };
            Sample {
                kind: SampleKind::Ground,
                center,
                radius,
                suspension,
                direction: Vec3::NEG_Y,
                anchor_height: suspension.rest_length - settled * suspension.max_travel,
                settled,
            }
        };
        let mut samples = Vec::new();
        let wheels = &self.road_wheels;
        for (rank, wheel) in wheels.iter().enumerate() {
            samples.push(ground(wheel.center, wheel.radius, wheel.suspension));
            let Some(next) = wheels.get(rank + 1) else {
                continue;
            };
            let gaps = f32::from(self.samples_per_gap) + 1.0;
            for step in 1..=self.samples_per_gap {
                let t = f32::from(step) / gaps;
                let lerp = |a: f32, b: f32| a + (b - a) * t;
                let s = wheel.suspension;
                let n = next.suspension;
                samples.push(ground(
                    wheel.center.lerp(next.center, t),
                    lerp(wheel.radius, next.radius),
                    SuspensionDesc {
                        rest_length: lerp(s.rest_length, n.rest_length),
                        max_travel: lerp(s.max_travel, n.max_travel),
                        stiffness: lerp(s.stiffness, n.stiffness),
                        damping_compression: lerp(s.damping_compression, n.damping_compression),
                        damping_rebound: lerp(s.damping_rebound, n.damping_rebound),
                        max_force: lerp(s.max_force, n.max_force),
                        anti_roll: 0.0,
                    },
                ));
            }
        }
        if self.ramps {
            let reference = wheels[0].suspension;
            for roller in [self.sprocket, self.idler] {
                // Vers l'extérieur du tracé : vers l'avant (-Z) pour le rouleau de devant, vers l'arrière sinon.
                let outward = if roller.center.z < self.middle_z() {
                    -1.0
                } else {
                    1.0
                };
                for angle in RAMP_ANGLES {
                    samples.push(Sample {
                        kind: SampleKind::Ramp,
                        center: roller.center,
                        radius: roller.radius,
                        suspension: SuspensionDesc {
                            rest_length: 0.0,
                            max_travel: RAMP_TRAVEL,
                            anti_roll: 0.0,
                            ..reference
                        },
                        direction: Vec3::new(0.0, -angle.cos(), outward * angle.sin()),
                        anchor_height: 0.0,
                        settled: 0.0,
                    });
                }
            }
        }
        samples
    }

    fn middle_z(&self) -> f32 {
        self.road_wheels.iter().map(|w| w.center.z).sum::<f32>() / self.road_wheels.len() as f32
    }

    /// La roue que le groupe motopropulseur voit pour la bande : le rayon du barbotin, une masse dont le disque plein a
    /// l'inertie de la bande, le pneu de la bande.
    fn band_wheel(&self) -> WheelDesc {
        let radius = self.sprocket.radius;
        WheelDesc {
            node: 0,
            flags: if self.driven { wheel_flags::DRIVEN } else { 0 },
            axle: NONE_U16,
            radius,
            mass: 2.0 * self.inertia / (radius * radius),
            ..self.tire
        }
    }
}

impl TrackSteering {
    fn check(&self) -> bool {
        self.max_torque.is_finite()
            && self.max_torque >= 0.0
            && self.pivot_speed.is_finite()
            && self.pivot_speed >= 0.0
    }
}

impl Tracks {
    /// La description que voit le groupe motopropulseur : celle du véhicule et une roue par bande.
    pub(super) fn drive_desc(&self) -> &VehicleDesc {
        &self.drive_desc
    }

    /// Refait la description du groupe motopropulseur après un réglage (ADR-167 D6).
    pub(super) fn retune(&mut self, desc: &VehicleDesc) {
        self.drive_desc = with_bands(desc, &self.tracks);
    }

    /// Passe les chenilles aux corps d'un autre monde (ADR-207 D1, migration), comme leur véhicule.
    pub(super) fn remap(&mut self, map: &dyn Fn(RigidBodyHandle) -> Option<RigidBodyHandle>) {
        for track in &mut self.tracks {
            if let Some(mapped) = map(track.carrier) {
                track.carrier = mapped;
            }
            for contact in &mut track.contacts {
                contact.ground = contact.ground.and_then(map);
            }
        }
    }
}

fn with_bands(desc: &VehicleDesc, tracks: &[Track]) -> VehicleDesc {
    let mut drive = desc.clone();
    drive
        .wheels
        .extend(tracks.iter().map(|track| track.spec.band_wheel()));
    drive
}

impl PhysicsWorld {
    /// Pose des chenilles sur un véhicule (ADR-217 D1 à D4) : chacune ajoute au groupe motopropulseur une roue, sa bande,
    /// que le différentiel partage avec les roues motrices. Un véhicule peut mêler roues et chenilles. Remplace des
    /// chenilles déjà posées.
    ///
    /// # Errors
    ///
    /// [`TrackError`], sans rien changer.
    pub fn attach_tracks(
        &mut self,
        assembly: ax_model::dm::handle::Handle,
        specs: Vec<TrackSpec>,
        steering: TrackSteering,
    ) -> Result<(), TrackError> {
        let gravity = self.config.gravity.length();
        let key = crate::sim::handle_key(assembly);
        let index = self
            .vehicles
            .iter()
            .position(|vehicle| crate::sim::handle_key(vehicle.assembly) == key)
            .ok_or(TrackError::NotAVehicle)?;
        let vehicle = &self.vehicles[index];
        let wheels = vehicle.wheels.len();
        if specs.len() > MAX_TRACKS || wheels + specs.len() > MAX_WHEELS {
            return Err(TrackError::TooManyTracks);
        }
        if !steering.check() {
            return Err(TrackError::Value);
        }
        for spec in &specs {
            spec.check(vehicle.bodies.len())?;
        }
        let tracks: Vec<Track> = specs
            .into_iter()
            .map(|spec| {
                let carrier = vehicle.bodies[spec.body];
                let com = self.inner.bodies.get(carrier).map_or(Vec3::ZERO, |body| {
                    body.mass_properties().local_mprops.local_com
                });
                let middle_x = spec.road_wheels.iter().map(|w| w.center.x).sum::<f32>()
                    / spec.road_wheels.len() as f32;
                let samples = spec.samples(gravity);
                Track {
                    side: if middle_x < com.x { -1.0 } else { 1.0 },
                    front: spec.sprocket.center.z < com.z,
                    carrier,
                    contacts: vec![SampleContact::default(); samples.len()],
                    samples,
                    spec,
                    controller_torque: 0.0,
                    travel: 0.0,
                }
            })
            .collect();
        let vehicle = &mut self.vehicles[index];
        let drive_desc = with_bands(&vehicle.desc, &tracks);
        // Le différentiel partage l'arbre entre les roues motrices et les bandes motrices.
        let powered = vehicle.desc.flags & vehicle_flags::POWERTRAIN != 0;
        let driven: Vec<bool> = drive_desc
            .wheels
            .iter()
            .map(|wheel| powered && wheel.flags & wheel_flags::DRIVEN != 0)
            .collect();
        let front: Vec<bool> = vehicle
            .front
            .iter()
            .copied()
            .chain(tracks.iter().map(|track| track.front))
            .collect();
        let mut shares = vec![0.0; drive_desc.wheels.len()];
        differential::shares(&drive_desc.differential, &driven, &front, &mut shares);
        vehicle.drives.truncate(wheels);
        for (drive, share) in vehicle.drives.iter_mut().zip(&shares) {
            drive.share = *share;
        }
        for (rank, track) in tracks.iter().enumerate() {
            let carrier = vehicle
                .carriers
                .iter()
                .position(|c| *c == track.carrier)
                .unwrap_or(wheels + rank);
            vehicle.drives.push(WheelDrive {
                share: shares[wheels + rank],
                group: NONE_U16,
                carrier: u16::try_from(carrier).unwrap_or(0),
                ..WheelDrive::default()
            });
        }
        vehicle.tracks = Some(Box::new(Tracks {
            tracks,
            steering,
            drive_desc,
            shares,
            steer_integral: 0.0,
        }));
        Ok(())
    }

    /// Ce que les plages `raycasts`, `wheels` et `suspension` tracent d'une chenille (ADR-217 D6, A305) : le rayon de chaque
    /// échantillon, du sol à son ancrage jusqu'au sol touché ou au bout de sa course ; le cercle de sa roue, au sol ou à
    /// fond de détente, dans le plan du corps (le barbotin et le tendeur y sont tracés à leur centre) ; le ressort d'un
    /// échantillon de sol, de son ancrage au centre de sa roue. Les mêmes plages que celles des roues : une chenille se
    /// lit comme un véhicule à roues, un cercle par appui.
    pub(super) fn track_segments(
        &self,
        vehicle: &Vehicle,
        relative: &dyn Fn(Vec3) -> [f32; 3],
        rays: &mut Vec<DebugSegment>,
        circles: &mut Vec<DebugSegment>,
        springs: &mut Vec<DebugSegment>,
    ) {
        let Some(tracks) = vehicle.tracks.as_ref() else {
            return;
        };
        for track in &tracks.tracks {
            let Some(body) = self.inner.bodies.get(track.carrier) else {
                continue;
            };
            let pose = body.position();
            let rotation: Quat = pose.rotation;
            let up = rotation * Vec3::Y;
            let forward = rotation * Vec3::NEG_Z;
            for (sample, contact) in track.samples.iter().zip(track.contacts.iter()) {
                let center = pose.translation + rotation * sample.center;
                let (origin, direction, length) = match sample.kind {
                    SampleKind::Ground => (
                        center + up * sample.anchor_height,
                        -up,
                        suspension::ray_length(&sample.suspension, sample.radius),
                    ),
                    SampleKind::Ramp => (
                        center,
                        rotation * sample.direction,
                        sample.radius + RAMP_TRAVEL,
                    ),
                };
                let reach = if contact.grounded {
                    contact.point
                } else {
                    origin + direction * length
                };
                rays.push(DebugSegment {
                    a: relative(origin),
                    b: relative(reach),
                });
                let wheel = match sample.kind {
                    SampleKind::Ground => {
                        let wheel = if contact.grounded {
                            contact.point + up * sample.radius
                        } else {
                            origin + direction * (length - sample.radius)
                        };
                        springs.push(DebugSegment {
                            a: relative(origin),
                            b: relative(wheel),
                        });
                        wheel
                    }
                    SampleKind::Ramp => center,
                };
                let point = |step: u32| {
                    let angle = std::f32::consts::TAU * step as f32 / ROUND_SUBDIVISIONS as f32;
                    wheel + (forward * angle.cos() + up * angle.sin()) * sample.radius
                };
                for step in 0..ROUND_SUBDIVISIONS {
                    circles.push(DebugSegment {
                        a: relative(point(step)),
                        b: relative(point(step + 1)),
                    });
                }
            }
        }
    }

    /// Les chenilles de chaque véhicule éveillé, pour Java (ADR-217 D6) : la vitesse de la bande, ses glissements, ce que le
    /// sol porte, et la compression de chaque galet relative à la pose du modèle, comme celle d'une roue.
    #[must_use]
    pub fn track_reports(&self) -> Vec<TrackReport> {
        let mut reports = Vec::new();
        for vehicle in self.vehicles.iter().filter(|v| !self.vehicle_asleep(v)) {
            let Some(tracks) = vehicle.tracks.as_ref() else {
                continue;
            };
            let wheels = vehicle.wheels.len();
            let still = self.is_stilled(vehicle.assembly);
            for (rank, track) in tracks.tracks.iter().enumerate() {
                let drive = vehicle.drives[wheels + rank];
                let band = if still {
                    0.0
                } else {
                    drive.spin * track.spec.sprocket.radius
                };
                let grounded: Vec<&SampleContact> = track
                    .samples
                    .iter()
                    .zip(&track.contacts)
                    .filter(|(sample, contact)| {
                        sample.kind == SampleKind::Ground && contact.grounded
                    })
                    .map(|(_, contact)| contact)
                    .collect();
                let ground_samples = track
                    .samples
                    .iter()
                    .filter(|s| s.kind == SampleKind::Ground)
                    .count();
                let load: f32 = track.contacts.iter().map(|c| c.load).sum();
                let slip_lat = if load > 0.0 {
                    track
                        .contacts
                        .iter()
                        .filter(|c| c.grounded)
                        .map(|c| c.load * tire::slip_lat(c.lateral_speed, c.ground_speed))
                        .sum::<f32>()
                        / load
                } else {
                    0.0
                };
                let mut compression = [0.0; MAX_ROAD_WHEELS];
                let stride = 1 + usize::from(track.spec.samples_per_gap);
                for (wheel, slot) in compression
                    .iter_mut()
                    .enumerate()
                    .take(track.spec.road_wheels.len())
                {
                    let at = wheel * stride;
                    if let (Some(sample), Some(contact)) =
                        (track.samples.get(at), track.contacts.get(at))
                    {
                        let value = if contact.grounded {
                            contact.compression
                        } else {
                            0.0
                        };
                        *slot = value.clamp(-1.0, 1.0) - sample.settled;
                    }
                }
                reports.push(TrackReport {
                    handle: vehicle.assembly,
                    track: u16::try_from(rank).unwrap_or(u16::MAX),
                    flags: if grounded.is_empty() {
                        0
                    } else {
                        track_report_flags::ON_GROUND
                    },
                    speed: band,
                    slip_long: if drive.grounded {
                        tire::slip_long(band, drive.ground_speed)
                    } else {
                        0.0
                    },
                    slip_lat,
                    load,
                    travel: track.travel,
                    grounded: if ground_samples == 0 {
                        0.0
                    } else {
                        grounded.len() as f32 / ground_samples as f32
                    },
                    compression,
                });
            }
        }
        reports
    }

    /// Pose le couple du barbotin de chaque chenille d'un véhicule (ADR-217 D3), dans l'ordre de sa definition : il
    /// s'ajoute à celui du motopropulseur et de la direction au sous-pas suivant, et vaut jusqu'au prochain appel. Une
    /// liste vide n'en pose aucun ; un couple non fini compte pour zéro. Un couple non nul réveille le véhicule. Rend
    /// `None` si l'assembly n'est pas un véhicule chenillé, ou si la liste n'a pas autant de couples que de chenilles.
    pub fn set_track_torques(
        &mut self,
        assembly: ax_model::dm::handle::Handle,
        torques: &[f32],
    ) -> Option<()> {
        let vehicle = self.vehicles.iter_mut().find(|vehicle| {
            crate::sim::handle_key(vehicle.assembly) == crate::sim::handle_key(assembly)
        })?;
        let tracks = vehicle.tracks.as_mut()?;
        if !torques.is_empty() && torques.len() != tracks.tracks.len() {
            return None;
        }
        for (rank, track) in tracks.tracks.iter_mut().enumerate() {
            let torque = torques.get(rank).copied().unwrap_or(0.0);
            track.controller_torque = if torque.is_finite() { torque } else { 0.0 };
        }
        if tracks.tracks.iter().any(|t| t.controller_torque != 0.0) {
            let woken = vehicle.bodies.clone();
            self.wake_vehicle_bodies(&woken);
        }
        Some(())
    }

    /// L'état des chenilles d'un véhicule, dans l'ordre de leur pose ; `None` sans chenille.
    #[must_use]
    pub fn vehicle_tracks(
        &self,
        assembly: ax_model::dm::handle::Handle,
    ) -> Option<Vec<TrackState>> {
        let vehicle = self.vehicle(assembly)?;
        let tracks = vehicle.tracks.as_ref()?;
        let wheels = vehicle.wheels.len();
        Some(
            tracks
                .tracks
                .iter()
                .enumerate()
                .map(|(rank, track)| TrackState {
                    speed: vehicle.drives[wheels + rank].spin * track.spec.sprocket.radius,
                    loads: track.contacts.iter().map(|c| c.load).collect(),
                    ground_samples: track
                        .samples
                        .iter()
                        .filter(|s| s.kind == SampleKind::Ground)
                        .count(),
                })
                .collect(),
        )
    }

    /// Lance les échantillons de chaque chenille, pousse leurs impulsions de suspension, et pose sur la roue de chaque
    /// bande ce que le groupe motopropulseur lit : sa charge, son sol, ses freins, sa part et son couple de direction.
    pub(super) fn cast_tracks(
        &self,
        vehicle: &mut Vehicle,
        input: &VehicleInput,
        brake: f32,
        running: bool,
        dt: f32,
    ) {
        let Some(mut tracks) = vehicle.tracks.take() else {
            return;
        };
        let own = vehicle.bodies.clone();
        let predicate = |_: ColliderHandle, collider: &Collider| {
            !collider
                .parent()
                .is_some_and(|parent| own.contains(&parent))
        };
        let filter = RapierQueryFilter {
            flags: QueryFilterFlags::EXCLUDE_SENSORS,
            groups: Some(vehicle.groups.without_entity_proxies().to_rapier()),
            exclude_collider: None,
            exclude_rigid_body: None,
            predicate: Some(&predicate),
        };
        let pipeline = self.query_pipeline(filter);
        let iterations = self
            .inner
            .integration_parameters
            .num_solver_iterations
            .max(1) as f32;
        let gravity = self.inner.gravity * ((iterations + 1.0) / (2.0 * iterations));
        let wheels = vehicle.wheels.len();
        let desc = &vehicle.desc;
        // Les échantillons de sol se partagent la masse de leur corps avec ses roues (R-1060) : à l'équilibre, chacun est
        // à la compression `g / raideur`, comme une roue. Les rampes n'y comptent pas : elles ne portent qu'en franchissant.
        let ground_count = |carrier: RigidBodyHandle| {
            let rays: usize = tracks
                .tracks
                .iter()
                .filter(|t| t.carrier == carrier)
                .map(|t| {
                    t.samples
                        .iter()
                        .filter(|s| s.kind == SampleKind::Ground)
                        .count()
                })
                .sum();
            (rays + vehicle.carriers.iter().filter(|c| **c == carrier).count()) as f32
        };
        let sharing: Vec<f32> = tracks
            .tracks
            .iter()
            .map(|t| ground_count(t.carrier).max(1.0))
            .collect();
        for (rank, track) in tracks.tracks.iter_mut().enumerate() {
            let drive = &mut vehicle.drives[wheels + rank];
            track.travel += f64::from(drive.spin * track.spec.sprocket.radius) * f64::from(dt);
            drive.grounded = false;
            drive.load = 0.0;
            drive.ground_speed = 0.0;
            drive.lateral_speed = 0.0;
            drive.slip_lat = 0.0;
            drive.brake = brakes::pedal_torque(&desc.brakes, track.front, brake);
            drive.hold = brakes::handbrake_torque(&desc.brakes, input.handbrake);
            drive.share = tracks.shares[wheels + rank];
            drive.torque = track.controller_torque;
            let Some(body) = self.inner.bodies.get(track.carrier) else {
                track.contacts.fill(SampleContact::default());
                continue;
            };
            let props = body.mass_properties();
            let inverse = props.effective_world_inv_inertia;
            drive.carrier_mass = body.mass();
            drive.carrier_inv_inertia = Mat3::from_cols(
                Vec3::new(inverse.m11, inverse.m12, inverse.m13),
                Vec3::new(inverse.m12, inverse.m22, inverse.m23),
                Vec3::new(inverse.m13, inverse.m23, inverse.m33),
            );
            let unloaded = self
                .body_unloaded_mass(crate::body::BodyId::from_handle(track.carrier))
                .unwrap_or_else(|| body.mass());
            let mass_ref = unloaded / sharing[rank];
            let pose = body.position();
            let rotation: Quat = pose.rotation;
            let up = rotation * Vec3::Y;
            let axle = rotation * Vec3::X;
            let forward = rotation * Vec3::NEG_Z;
            let mut weighted = (0.0f32, 0.0f32, Vec3::ZERO, 0.0f32);
            for (index, (sample, contact)) in track
                .samples
                .iter()
                .zip(track.contacts.iter_mut())
                .enumerate()
            {
                *contact = SampleContact::default();
                let center = pose.translation + rotation * sample.center;
                let (origin, direction, length) = match sample.kind {
                    SampleKind::Ground => (
                        center + up * sample.anchor_height,
                        -up,
                        suspension::ray_length(&sample.suspension, sample.radius),
                    ),
                    SampleKind::Ramp => (
                        center,
                        rotation * sample.direction,
                        sample.radius + RAMP_TRAVEL,
                    ),
                };
                let Some((collider, hit)) =
                    pipeline.cast_ray_and_get_normal(&Ray::new(origin, direction), length, true)
                else {
                    continue;
                };
                let point = origin + direction * hit.time_of_impact;
                let (normal, tangent) = match sample.kind {
                    SampleKind::Ground => {
                        let normal = if hit.normal.length_squared() > 0.5 {
                            hit.normal
                        } else {
                            up
                        };
                        let tangent = (forward - normal * forward.dot(normal)).normalize_or_zero();
                        (normal, tangent)
                    }
                    SampleKind::Ramp => {
                        let normal = ramp_support(direction, hit.normal, up);
                        (normal, axle.cross(-normal).normalize_or_zero())
                    }
                };
                let compression = match sample.kind {
                    SampleKind::Ground => suspension::compression(
                        &sample.suspension,
                        sample.radius,
                        hit.time_of_impact,
                    ),
                    SampleKind::Ramp => {
                        (sample.radius + RAMP_TRAVEL - hit.time_of_impact) / RAMP_TRAVEL
                    }
                };
                let ground = self
                    .inner
                    .colliders
                    .get(collider)
                    .and_then(Collider::parent)
                    .and_then(|parent| self.inner.bodies.get(parent).map(|g| (parent, g)));
                let ground_at =
                    |at: Vec3| ground.map_or(Vec3::ZERO, |(_, g)| g.velocity_at_point(at));
                let approach = (body.velocity_at_point(point) - ground_at(point)).dot(direction);
                let rate = suspension::compression_rate(&sample.suspension, approach);
                let spring = suspension::force(&sample.suspension, mass_ref, compression, rate);
                let load = match sample.kind {
                    SampleKind::Ground => spring,
                    // Le ressort est le long du rayon, l'appui le long de la normale : le travail virtuel divise par leur
                    // cosinus, 1 quand la rampe porte selon son tracé.
                    SampleKind::Ramp => (spring / normal.dot(-direction).max(RAMP_MIN_COSINE))
                        .min(sample.suspension.max_force),
                };
                let relative = body.velocity_at_point(point) - ground_at(point)
                    + gravity * body.gravity_scale() * dt;
                let right = tangent.cross(normal).normalize_or_zero();
                let material = self
                    .cell_materials
                    .get(&collider)
                    .zip(self.inner.colliders.get(collider))
                    .map(|(cells, field)| cells.at(point - field.translation()))
                    .or_else(|| self.collider_materials.get(&collider).copied());
                let tire = &track.spec.tire;
                let damp = 1.0
                    - vehicle.wet as f32
                        * (1.0 - (material.map_or(1.0, |m| m.wet) * tire.wet_grip).min(1.0));
                *contact = SampleContact {
                    grounded: load > 0.0,
                    point,
                    normal,
                    tangent,
                    right,
                    load,
                    surface: material.map_or(1.0, |m| m.friction) * damp,
                    ground_speed: relative.dot(tangent),
                    lateral_speed: relative.dot(right),
                    offset: point - props.world_com,
                    ground: ground.filter(|(_, g)| g.is_dynamic()).map(|(p, _)| p),
                    compression,
                };
                if load > 0.0 {
                    drive.hold += brakes::rolling_torque(
                        material
                            .map_or(0.0, |m| m.rolling_friction)
                            .max(TRACK_ROLLING_FRICTION),
                        load,
                        track.spec.sprocket.radius,
                    );
                    let impulse = normal * load * dt;
                    vehicle.impulses.push((track.carrier, impulse, point));
                    if let Some((g, held)) = ground.filter(|_| contact.ground.is_some()) {
                        let release = suspension::release_speed(
                            &sample.suspension,
                            mass_ref,
                            compression,
                            inverse_effective_mass_term(Some(held), point, normal),
                        );
                        vehicle.pushes.push(Push {
                            carrier: (track.carrier, point),
                            ground: g,
                            impulse: -impulse,
                            point,
                            gain: (ground_at(point) - body.velocity_at_point(point)).dot(normal)
                                + release,
                        });
                    }
                    vehicle.supports.push(Support {
                        carrier: track.carrier,
                        slot: TRACK_SLOTS * (rank as u32 + 1) + index as u32,
                        touched: SupportGround::Collider(collider),
                        point,
                        normal,
                        radius: sample.radius,
                        load,
                        rest: mass_ref * self.inner.gravity.length(),
                    });
                    weighted.0 += load;
                    weighted.1 += load * contact.surface;
                    weighted.2 += contact.offset * load;
                    weighted.3 += load * contact.ground_speed;
                }
            }
            // La bande voit un contact : la charge de ses échantillons, leur matériau et leur vitesse moyennés par la
            // charge, au centre des charges ; ni glissement ni force latérale, que chaque échantillon tient.
            let (load, surface, offset, speed) = weighted;
            if load > 0.0 {
                drive.grounded = true;
                drive.load = load;
                drive.surface = surface / load;
                drive.offset = offset / load;
                drive.ground_speed = speed / load;
                drive.tangent = forward;
                drive.right = axle;
            }
        }
        Self::count_track_suspension(vehicle, &mut tracks, dt);
        steer_tracks(vehicle, &mut tracks, running, dt);
        vehicle.tracks = Some(tracks);
    }

    /// Les impulsions de suspension du sous-pas changent la vitesse de chaque échantillon, comme celle d'une roue
    /// ([`Self::count_suspension`]) : sans elles, un engin freiné glisserait le long d'une pente.
    fn count_track_suspension(vehicle: &mut Vehicle, tracks: &mut Tracks, dt: f32) {
        let wheels = vehicle.wheels.len();
        for rank in 0..tracks.tracks.len() {
            let carrier = tracks.tracks[rank].carrier;
            let drive = vehicle.drives[wheels + rank];
            if !drive.grounded {
                continue;
            }
            let com = |contact: &SampleContact| contact.point - contact.offset;
            let mut linear = Vec3::ZERO;
            let mut angular = Vec3::ZERO;
            let first = tracks.tracks[rank]
                .contacts
                .iter()
                .find(|c| c.grounded)
                .map(com);
            let Some(center) = first else {
                continue;
            };
            for other in tracks.tracks.iter().filter(|t| t.carrier == carrier) {
                for contact in other.contacts.iter().filter(|c| c.grounded) {
                    let impulse = contact.normal * contact.load * dt;
                    linear += impulse / drive.carrier_mass.max(f32::EPSILON);
                    angular += drive.carrier_inv_inertia * (contact.point - center).cross(impulse);
                }
            }
            let mut weighted = 0.0;
            for contact in tracks.tracks[rank]
                .contacts
                .iter_mut()
                .filter(|c| c.grounded)
            {
                let along = |direction: Vec3| {
                    direction.dot(linear) + contact.offset.cross(direction).dot(angular)
                };
                contact.ground_speed += along(contact.tangent);
                contact.lateral_speed += along(contact.right);
                weighted += contact.load * contact.ground_speed;
            }
            let drive = &mut vehicle.drives[wheels + rank];
            drive.ground_speed = weighted / drive.load;
        }
    }

    /// Répartit sur les échantillons la force longitudinale de chaque bande, au prorata de leur charge, et calcule leur
    /// force latérale, en deux demi-passes qui ne font franchir à aucun contact la vitesse latérale nulle. Pousse les
    /// impulsions, et leur réaction sur un sol dynamique.
    pub(super) fn push_track_forces(vehicle: &mut Vehicle, dt: f32) {
        let Some(tracks) = vehicle.tracks.as_ref() else {
            return;
        };
        let wheels = vehicle.wheels.len();
        // Ce dont le mouvement de chaque corps a changé dans la passe latérale.
        let mut carried: Vec<(RigidBodyHandle, Vec3, Vec3)> = Vec::new();
        let mut lateral: Vec<(usize, usize, f32)> = Vec::new();
        for (rank, track) in tracks.tracks.iter().enumerate() {
            let drive = vehicle.drives[wheels + rank];
            if !drive.grounded || drive.load <= 0.0 {
                continue;
            }
            let band = drive.spin * track.spec.sprocket.radius;
            let slip = tire::slip_long(band, drive.ground_speed);
            for (index, contact) in track.contacts.iter().enumerate() {
                if !contact.grounded {
                    continue;
                }
                let share = contact.load / drive.load;
                let impulse = contact.tangent * (drive.force_long * share * dt);
                vehicle
                    .impulses
                    .push((track.carrier, impulse, contact.point));
                if let Some(g) = contact.ground {
                    vehicle
                        .pushes
                        .push(contact.friction_push(track.carrier, g, -impulse, band));
                }
                let slip_lat = tire::slip_lat(contact.lateral_speed, contact.ground_speed);
                let force = tire::forces(
                    &track.spec.tire,
                    contact.surface,
                    contact.load,
                    slip,
                    slip_lat,
                );
                lateral.push((rank, index, 0.5 * force.lat * dt));
            }
        }
        let motion = |carried: &[(RigidBodyHandle, Vec3, Vec3)], carrier: RigidBodyHandle| {
            carried
                .iter()
                .find(|(c, _, _)| *c == carrier)
                .map_or((Vec3::ZERO, Vec3::ZERO), |(_, l, a)| (*l, *a))
        };
        for half in 0..2 {
            for step in 0..lateral.len() {
                let at = if half == 0 {
                    step
                } else {
                    lateral.len() - 1 - step
                };
                let (rank, index, wanted) = lateral[at];
                let track = &tracks.tracks[rank];
                let contact = &track.contacts[index];
                let drive = vehicle.drives[wheels + rank];
                let (linear, angular) = motion(&carried, track.carrier);
                let speed = contact.lateral_speed
                    + contact.right.dot(linear)
                    + contact.offset.cross(contact.right).dot(angular);
                let arm = contact.offset.cross(contact.right);
                let inverse = 1.0 / drive.carrier_mass.max(f32::EPSILON)
                    + arm.dot(drive.carrier_inv_inertia * arm);
                if wanted * speed >= 0.0 || inverse <= 0.0 {
                    continue;
                }
                let impulse = wanted.signum() * wanted.abs().min(speed.abs() / inverse);
                let push = contact.right * impulse;
                let entry = (
                    linear + push / drive.carrier_mass.max(f32::EPSILON),
                    angular + drive.carrier_inv_inertia * contact.offset.cross(push),
                );
                match carried.iter_mut().find(|(c, _, _)| *c == track.carrier) {
                    Some(slot) => {
                        slot.1 = entry.0;
                        slot.2 = entry.1;
                    }
                    None => carried.push((track.carrier, entry.0, entry.1)),
                }
                vehicle.impulses.push((track.carrier, push, contact.point));
                if let Some(g) = contact.ground {
                    let band = drive.spin * track.spec.sprocket.radius;
                    vehicle
                        .pushes
                        .push(contact.friction_push(track.carrier, g, -push, band));
                }
            }
        }
    }
}

/// La direction dans laquelle un sol porte un échantillon de rampe (ADR-225 D1).
///
/// La compression d'un rayon incliné ne dépend que de la distance du corps à la surface, le long de la normale de celle-ci :
/// la force qui dérive de ce ressort est selon cette normale. Une force selon le rayon garderait une part le long de la
/// surface, que rien n'équilibre : l'engin garé, chargé sur sa rampe, avançait seul. Une surface plus raide que le tracé en
/// ce point est un obstacle, que la bande aborde par son arête : la rampe y porte selon son tracé, et le monte. Les deux
/// directions sont la même quand la surface a l'inclinaison du tracé.
fn ramp_support(direction: Vec3, surface: Vec3, up: Vec3) -> Vec3 {
    if surface.dot(up) > -direction.dot(up) {
        surface
    } else {
        -direction
    }
}

/// La direction des chenilles au sous-pas (D4) : un couple de transfert de somme nulle entre les côtés, ou le côté
/// intérieur désengagé et freiné. Sans moteur qui tourne, rien ne transfère.
fn steer_tracks(vehicle: &mut Vehicle, tracks: &mut Tracks, running: bool, dt: f32) {
    let steer = if vehicle.driver {
        vehicle.input.steer.clamp(-1.0, 1.0)
    } else {
        0.0
    };
    let wheels = vehicle.wheels.len();
    let steering = tracks.steering;
    // Chaque sous-pas repart des parts du différentiel : `clutch_brake` ne les change que pour lui.
    for (rank, drive) in vehicle.drives.iter_mut().enumerate() {
        drive.share = tracks.shares[rank];
    }
    let speed =
        |rank: usize| vehicle.drives[wheels + rank].spin * tracks.tracks[rank].spec.sprocket.radius;
    let side_mean = |side: f32| {
        let (sum, count) = tracks
            .tracks
            .iter()
            .enumerate()
            .filter(|(_, t)| t.side == side)
            .fold((0.0, 0.0), |(s, n), (rank, _)| (s + speed(rank), n + 1.0));
        (count > 0.0).then(|| sum / count)
    };
    let (Some(left), Some(right)) = (side_mean(-1.0), side_mean(1.0)) else {
        return;
    };
    let count = |side: f32| tracks.tracks.iter().filter(|t| t.side == side).count() as f32;
    match steering.mode {
        TrackSteeringMode::Differential => {
            if !running || steer == 0.0 || dt <= 0.0 {
                tracks.steer_integral = 0.0;
                return;
            }
            // `steer` positif tourne à droite : le côté gauche, extérieur, va plus vite.
            let mean = 0.5 * (left + right);
            let base = mean.abs()
                + if steering.pivot {
                    steering.pivot_speed
                } else {
                    0.0
                };
            let wanted = steer * base;
            let error = wanted - (left - right);
            let (left_count, right_count) = (count(-1.0), count(1.0));
            // Le couple se calcule une fois par sous-pas : son gain proportionnel ne fait pas changer l'écart, bande
            // libre, de plus de la moitié de l'erreur en un sous-pas — au-delà, il oscille d'un côté à l'autre. La part
            // intégrale reprend ce que le sol oppose, bornée comme le couple.
            let band = tracks
                .tracks
                .iter()
                .map(|t| t.spec.inertia / t.spec.sprocket.radius)
                .fold(f32::INFINITY, f32::min);
            let gain = 0.25 * left_count.min(right_count) * band / dt;
            let max = steering.max_torque;
            tracks.steer_integral =
                (tracks.steer_integral + gain * error * dt / STEER_INTEGRAL_TIME).clamp(-max, max);
            let transfer = (gain * error + tracks.steer_integral).clamp(-max, max);
            for (rank, track) in tracks.tracks.iter().enumerate() {
                let share = if track.side < 0.0 {
                    transfer / left_count
                } else {
                    -transfer / right_count
                };
                vehicle.drives[wheels + rank].torque += share;
            }
        }
        TrackSteeringMode::ClutchBrake => {
            tracks.steer_integral = 0.0;
            if steer.abs() <= CLUTCH_THRESHOLD {
                return;
            }
            let inner = steer.signum();
            // Le côté intérieur ne reçoit plus rien ; sa part va aux autres roues motrices.
            let freed: f32 = tracks
                .tracks
                .iter()
                .enumerate()
                .filter(|(_, t)| t.side == inner)
                .map(|(rank, _)| tracks.shares[wheels + rank])
                .sum();
            let kept = 1.0 - freed;
            for (rank, drive) in vehicle.drives.iter_mut().enumerate() {
                let inner_band = rank >= wheels && tracks.tracks[rank - wheels].side == inner;
                if inner_band {
                    drive.share = 0.0;
                    drive.brake += steer.abs() * steering.max_torque;
                } else if kept > 0.0 {
                    drive.share = tracks.shares[rank] / kept;
                }
            }
        }
    }
}
