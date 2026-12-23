//! La section chenilles de `DEFN` (C-33, ADR-217 D1 à D4, tranche 3).
//!
//! Java a tranché le JSON (`vehicle.tracks`, schéma de definition 17) ; le natif reçoit ici ce qu'il simule, nodes en
//! rangs de références, et en vérifie la forme.
//!
//! # Disposition
//!
//! Little-endian, sans remplissage, à la suite de la section véhicule quand le drapeau `TRACKS` est posé :
//!
//! ```text
//! en-tête        16 o : chenilles u16 (1 à 8) ; mode u8 (0 : differential, 1 : clutch_brake) ; pivot u8 (0 ou 1) ;
//!                       max_torque f32 ; pivot_speed f32 ; 4 octets à zéro
//! chenille       68 o : barbotin (référence u32, rayon f32) ; tendeur (référence u32, rayon f32) ; inertie f32 ;
//!                       galets u16 (2 à 16) ; échantillons entre deux galets u8 (0 à 4) ; drapeaux u8 ;
//!                       pneu 11 f32 : adhérence longitudinale et latérale, courbes longitudinale et latérale (4 f32
//!                       chacune), adhérence sous la pluie
//! galet          36 o : référence u32 ; rayon f32 ; suspension 7 f32 (repos, débattement, raideur, amortissements en
//!                       compression et en détente, force maximale, anti-roulis)
//! ```
//!
//! Chaque chenille est suivie de ses galets.

use super::definition::DefnError;
use super::vehicle::{SuspensionDesc, TireCurve};

/// Chenilles d'un véhicule, au plus (ADR-217 D1).
pub const MAX_TRACKS: usize = 8;
/// Galets d'une chenille, au plus (ADR-217 D1).
pub const MAX_ROAD_WHEELS: usize = 16;
/// Échantillons entre deux galets, au plus (ADR-217 D2).
pub const MAX_SAMPLES_PER_GAP: u8 = 4;

/// Les modes de la direction (ADR-217 D4).
pub mod track_steering {
    /// Un couple de transfert entre les côtés.
    pub const DIFFERENTIAL: u8 = 0;
    /// Le côté intérieur désengagé et freiné.
    pub const CLUTCH_BRAKE: u8 = 1;
}

/// Drapeaux d'une [`TrackDesc`].
pub mod track_flags {
    /// Le barbotin reçoit le couple du groupe motopropulseur.
    pub const DRIVEN: u8 = 1 << 0;
    /// Tous les drapeaux connus.
    pub const ALL: u8 = DRIVEN;
}

/// Le pneu d'une bande : ce que le modèle de pneu (12.4) lit.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TrackTire {
    /// Adhérence longitudinale.
    pub mu_long: f32,
    /// Adhérence latérale.
    pub mu_lat: f32,
    /// Courbe longitudinale.
    pub long: TireCurve,
    /// Courbe latérale.
    pub lat: TireCurve,
    /// Ce qui reste de l'adhérence sous la pluie, de 0,1 à 4 (ADR-176 D5).
    pub wet_grip: f32,
}

/// Un galet : son node, son rayon, sa suspension.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RoadWheelDesc {
    /// Rang de la référence `NODE` du galet.
    pub node: u32,
    /// Son rayon, en blocs.
    pub radius: f32,
    /// Sa suspension, comme celle d'une roue (12.3).
    pub suspension: SuspensionDesc,
}

/// Une chenille.
#[derive(Debug, Clone, PartialEq)]
pub struct TrackDesc {
    /// Rang de la référence `NODE` du barbotin, et son rayon.
    pub sprocket_node: u32,
    /// Rayon du barbotin, en blocs.
    pub sprocket_radius: f32,
    /// Rang de la référence `NODE` du tendeur.
    pub idler_node: u32,
    /// Rayon du tendeur, en blocs.
    pub idler_radius: f32,
    /// Inertie de la bande ramenée au barbotin, en kg·m².
    pub inertia: f32,
    /// Échantillons entre deux galets.
    pub samples_per_gap: u8,
    /// Voir [`track_flags`].
    pub flags: u8,
    /// Le pneu de la bande.
    pub tire: TrackTire,
    /// Les galets, de 2 à [`MAX_ROAD_WHEELS`].
    pub road_wheels: Vec<RoadWheelDesc>,
}

/// Les chenilles d'un véhicule et leur direction.
#[derive(Debug, Clone, PartialEq)]
pub struct TracksDesc {
    /// Voir [`track_steering`].
    pub mode: u8,
    /// `differential` : à l'arrêt, `steer` seul fait tourner les bandes en sens opposés.
    pub pivot: bool,
    /// Le couple de transfert, ou de frein du côté intérieur, au plus, en N·m au barbotin.
    pub max_torque: f32,
    /// L'écart de vitesse de bande que `steer` entier commande à l'arrêt, en m/s.
    pub pivot_speed: f32,
    /// Les chenilles, de 1 à [`MAX_TRACKS`].
    pub tracks: Vec<TrackDesc>,
}

impl TracksDesc {
    /// Taille de l'en-tête, en octets.
    pub const HEADER_BYTES: usize = 16;
    /// Taille d'une chenille sans ses galets, en octets.
    pub const TRACK_BYTES: usize = 68;
    /// Taille d'un galet, en octets.
    pub const ROAD_WHEEL_BYTES: usize = 36;

    /// Écrit la section à la fin de `out`.
    ///
    /// # Panics
    ///
    /// Si une liste dépasse ce que son champ peut dire.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        let count = |len: usize| u16::try_from(len).expect("au plus 65 535 entrées");
        out.extend_from_slice(&count(self.tracks.len()).to_le_bytes());
        out.push(self.mode);
        out.push(u8::from(self.pivot));
        put(out, &[self.max_torque, self.pivot_speed]);
        out.extend_from_slice(&[0; 4]);
        for track in &self.tracks {
            out.extend_from_slice(&track.sprocket_node.to_le_bytes());
            put(out, &[track.sprocket_radius]);
            out.extend_from_slice(&track.idler_node.to_le_bytes());
            put(out, &[track.idler_radius, track.inertia]);
            out.extend_from_slice(&count(track.road_wheels.len()).to_le_bytes());
            out.push(track.samples_per_gap);
            out.push(track.flags);
            let t = &track.tire;
            put(out, &[t.mu_long, t.mu_lat]);
            for curve in [&t.long, &t.lat] {
                put(
                    out,
                    &[
                        curve.peak_slip,
                        curve.peak_value,
                        curve.tail_slip,
                        curve.tail_value,
                    ],
                );
            }
            put(out, &[t.wet_grip]);
            for wheel in &track.road_wheels {
                out.extend_from_slice(&wheel.node.to_le_bytes());
                let s = &wheel.suspension;
                put(
                    out,
                    &[
                        wheel.radius,
                        s.rest_length,
                        s.max_travel,
                        s.stiffness,
                        s.damping_compression,
                        s.damping_rebound,
                        s.max_force,
                        s.anti_roll,
                    ],
                );
            }
        }
    }

    /// Lit la section au début de `bytes` ; rend la section et sa taille. `is_node` dit si un rang est une référence
    /// `NODE`.
    ///
    /// # Errors
    ///
    /// [`DefnError`] au premier écart : nombre de chenilles hors de 1 à 8, de galets hors de 2 à 16, d'échantillons
    /// au-delà de 4, mode, pivot ou drapeau inconnu, octet réservé non nul, référence qui n'est pas un node, valeur non
    /// finie, rayon, inertie, débattement ou force maximale non strictement positifs, couple de direction, vitesse de
    /// pivot, raideur ou amortissement négatifs, adhérence non strictement positive, adhérence sous la pluie hors de
    /// [0,1 ; 4].
    pub fn read_le(
        bytes: &[u8],
        is_node: impl Fn(u32) -> bool,
    ) -> Result<(Self, usize), DefnError> {
        let mut c = Cursor { bytes, at: 0 };
        let count = usize::from(c.u16()?);
        if count == 0 || count > MAX_TRACKS {
            return Err(DefnError::Field("tracks"));
        }
        let mode = c.u8()?;
        let pivot = c.u8()?;
        if mode > track_steering::CLUTCH_BRAKE || pivot > 1 {
            return Err(DefnError::Field("tracks.steering"));
        }
        let max_torque = c.f32("tracks.steering")?;
        let pivot_speed = c.f32("tracks.steering")?;
        if c.u32()? != 0 || max_torque < 0.0 || pivot_speed < 0.0 {
            return Err(DefnError::Field("tracks.steering"));
        }
        let mut tracks = Vec::with_capacity(count);
        for _ in 0..count {
            let sprocket_node = c.u32()?;
            let sprocket_radius = c.f32("tracks.sprocket")?;
            let idler_node = c.u32()?;
            let idler_radius = c.f32("tracks.idler")?;
            let inertia = c.f32("tracks.inertia")?;
            let wheels = usize::from(c.u16()?);
            let samples_per_gap = c.u8()?;
            let flags = c.u8()?;
            if !(is_node(sprocket_node) && is_node(idler_node)) {
                return Err(DefnError::Field("tracks.node"));
            }
            if !(sprocket_radius > 0.0 && idler_radius > 0.0 && inertia > 0.0) {
                return Err(DefnError::Field("tracks.radius"));
            }
            if !(2..=MAX_ROAD_WHEELS).contains(&wheels) {
                return Err(DefnError::Field("tracks.road_wheels"));
            }
            if samples_per_gap > MAX_SAMPLES_PER_GAP {
                return Err(DefnError::Field("tracks.samples_per_gap"));
            }
            if flags & !track_flags::ALL != 0 {
                return Err(DefnError::Field("tracks.flags"));
            }
            let mu_long = c.f32("tracks.tire")?;
            let mu_lat = c.f32("tracks.tire")?;
            let long = c.curve()?;
            let lat = c.curve()?;
            let wet_grip = c.f32("tracks.tire")?;
            if !(mu_long > 0.0 && mu_lat > 0.0 && (0.1..=4.0).contains(&wet_grip)) {
                return Err(DefnError::Field("tracks.tire"));
            }
            let mut road_wheels = Vec::with_capacity(wheels);
            for _ in 0..wheels {
                let node = c.u32()?;
                if !is_node(node) {
                    return Err(DefnError::Field("tracks.road_wheels.node"));
                }
                const FIELD: &str = "tracks.road_wheels.suspension";
                let radius = c.f32(FIELD)?;
                let suspension = SuspensionDesc {
                    rest_length: c.f32(FIELD)?,
                    max_travel: c.f32(FIELD)?,
                    stiffness: c.f32(FIELD)?,
                    damping_compression: c.f32(FIELD)?,
                    damping_rebound: c.f32(FIELD)?,
                    max_force: c.f32(FIELD)?,
                    anti_roll: c.f32(FIELD)?,
                };
                let s = &suspension;
                let sound = radius > 0.0
                    && s.rest_length >= 0.0
                    && s.max_travel > 0.0
                    && s.stiffness >= 0.0
                    && s.damping_compression >= 0.0
                    && s.damping_rebound >= 0.0
                    && s.max_force > 0.0
                    && s.anti_roll >= 0.0;
                if !sound {
                    return Err(DefnError::Field(FIELD));
                }
                road_wheels.push(RoadWheelDesc {
                    node,
                    radius,
                    suspension,
                });
            }
            tracks.push(TrackDesc {
                sprocket_node,
                sprocket_radius,
                idler_node,
                idler_radius,
                inertia,
                samples_per_gap,
                flags,
                tire: TrackTire {
                    mu_long,
                    mu_lat,
                    long,
                    lat,
                    wet_grip,
                },
                road_wheels,
            });
        }
        Ok((
            Self {
                mode,
                pivot: pivot == 1,
                max_torque,
                pivot_speed,
                tracks,
            },
            c.at,
        ))
    }
}

fn put(out: &mut Vec<u8>, values: &[f32]) {
    for value in values {
        out.extend_from_slice(&value.to_le_bytes());
    }
}

struct Cursor<'a> {
    bytes: &'a [u8],
    at: usize,
}

impl Cursor<'_> {
    fn take<const N: usize>(&mut self) -> Result<[u8; N], DefnError> {
        let end = self.at.checked_add(N).ok_or(DefnError::Truncated)?;
        let slice = self.bytes.get(self.at..end).ok_or(DefnError::Truncated)?;
        self.at = end;
        Ok(slice.try_into().expect("borne"))
    }

    fn u8(&mut self) -> Result<u8, DefnError> {
        Ok(self.take::<1>()?[0])
    }

    fn u16(&mut self) -> Result<u16, DefnError> {
        Ok(u16::from_le_bytes(self.take()?))
    }

    fn u32(&mut self) -> Result<u32, DefnError> {
        Ok(u32::from_le_bytes(self.take()?))
    }

    fn f32(&mut self, field: &'static str) -> Result<f32, DefnError> {
        let value = f32::from_le_bytes(self.take()?);
        if value.is_finite() {
            Ok(value)
        } else {
            Err(DefnError::Field(field))
        }
    }

    fn curve(&mut self) -> Result<TireCurve, DefnError> {
        const FIELD: &str = "tracks.tire";
        let curve = TireCurve {
            peak_slip: self.f32(FIELD)?,
            peak_value: self.f32(FIELD)?,
            tail_slip: self.f32(FIELD)?,
            tail_value: self.f32(FIELD)?,
        };
        let sound = curve.peak_slip > 0.0
            && curve.tail_slip > curve.peak_slip
            && curve.peak_value > 0.0
            && curve.tail_value >= 0.0;
        if sound {
            Ok(curve)
        } else {
            Err(DefnError::Field(FIELD))
        }
    }
}

/// Drapeaux de [`TrackReport`], champ `flags` (ADR-217 D6).
pub mod track_report_flags {
    /// Un échantillon de la chenille au moins porte sur le sol.
    pub const ON_GROUND: u16 = 1 << 0;
}

/// L'état d'une chenille pour Java, à la fin d'un tick (ADR-217 D6), dans la section des chenilles de `SIM_OUT`
/// (schéma 20), après celle des enveloppes : leur nombre (`u32`), 4 octets réservés, puis un enregistrement par chenille,
/// dans l'ordre des assemblies puis de leur definition.
///
/// **Disposition figée** : 104 octets, alignement 8 : le handle, le rang, les drapeaux, puis la vitesse de la bande, ses
/// glissements longitudinal et latéral, la charge totale et la part des échantillons de sol qui portent en `f32`, le
/// chemin parcouru par la bande en `f64`, et la compression de chacun des seize galets en `f32`.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TrackReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Le rang de la chenille dans `vehicle.tracks.list`.
    pub track: u16,
    /// Voir [`track_report_flags`].
    pub flags: u16,
    /// La vitesse de la bande, en m/s, positive en marche avant.
    pub speed: f32,
    /// Le glissement longitudinal de la bande contre le sol, celui que le pneu lit.
    pub slip_long: f32,
    /// Le glissement latéral moyen des échantillons, pondéré par leur charge.
    pub slip_lat: f32,
    /// La charge que le sol porte sur la chenille, en newtons.
    pub load: f32,
    /// La part des échantillons de sol qui portent, de 0 à 1.
    pub grounded: f32,
    /// Le chemin que la bande a parcouru depuis la pose de la chenille, en mètres, positif en marche avant : la somme de
    /// sa vitesse sur chaque sous-pas, en double. Il n'est pas dans le bloc d'état : une assembly restaurée repart de 0.
    pub travel: f64,
    /// La compression de chaque galet, relative à la pose du modèle, en fraction de son débattement ; `0` au-delà des
    /// galets que la chenille a.
    pub compression: [f32; MAX_ROAD_WHEELS],
}

impl TrackReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 104;

    /// Taille de l'en-tête de la section dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit la chenille en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.track.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        for value in [
            self.speed,
            self.slip_long,
            self.slip_lat,
            self.load,
            self.grounded,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.travel.to_le_bytes());
        for value in self.compression {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }

    /// Lit une chenille au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let mut compression = [0.0; MAX_ROAD_WHEELS];
        for (rank, slot) in compression.iter_mut().enumerate() {
            *slot = f32::from_bits(u32_at(40 + 4 * rank));
        }
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            track: u16::from_le_bytes([bytes[8], bytes[9]]),
            flags: u16::from_le_bytes([bytes[10], bytes[11]]),
            speed: f32::from_bits(u32_at(12)),
            slip_long: f32::from_bits(u32_at(16)),
            slip_lat: f32::from_bits(u32_at(20)),
            load: f32::from_bits(u32_at(24)),
            grounded: f32::from_bits(u32_at(28)),
            travel: f64::from_le_bytes(bytes[32..40].try_into().expect("borne")),
            compression,
        })
    }

    /// Écrit la section des chenilles de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis chacune.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` chenilles.
    pub fn write_section(tracks: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(tracks.len()).expect("au plus u32::MAX chenilles");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for track in tracks {
            track.write_le(out);
        }
    }

    /// Lit la section des chenilles au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn courbe() -> TireCurve {
        TireCurve {
            peak_slip: 0.12,
            peak_value: 1.0,
            tail_slip: 0.5,
            tail_value: 0.75,
        }
    }

    fn chenilles() -> TracksDesc {
        let galet = |node| RoadWheelDesc {
            node,
            radius: 0.25,
            suspension: SuspensionDesc {
                rest_length: 0.3,
                max_travel: 0.25,
                stiffness: 30.0,
                damping_compression: 2.3,
                damping_rebound: 2.8,
                max_force: 60_000.0,
                anti_roll: 0.0,
            },
        };
        TracksDesc {
            mode: track_steering::DIFFERENTIAL,
            pivot: true,
            max_torque: 6000.0,
            pivot_speed: 1.0,
            tracks: vec![TrackDesc {
                sprocket_node: 0,
                sprocket_radius: 0.3,
                idler_node: 1,
                idler_radius: 0.3,
                inertia: 20.0,
                samples_per_gap: 1,
                flags: track_flags::DRIVEN,
                tire: TrackTire {
                    mu_long: 1.0,
                    mu_lat: 0.6,
                    long: courbe(),
                    lat: courbe(),
                    wet_grip: 1.0,
                },
                road_wheels: vec![galet(2), galet(3), galet(4)],
            }],
        }
    }

    #[test]
    fn adr217_la_section_chenilles_fait_le_tour_et_a_sa_taille() {
        let desc = chenilles();
        let mut out = Vec::new();
        desc.write_le(&mut out);
        assert_eq!(
            out.len(),
            TracksDesc::HEADER_BYTES + TracksDesc::TRACK_BYTES + 3 * TracksDesc::ROAD_WHEEL_BYTES
        );
        let (lu, taille) = TracksDesc::read_le(&out, |_| true).expect("lu");
        assert_eq!(taille, out.len());
        assert_eq!(lu, desc);
    }

    #[test]
    fn adr217_la_section_chenilles_refuse_ce_qui_sort_de_sa_forme() {
        let refus = |change: &dyn Fn(&mut TracksDesc)| {
            let mut desc = chenilles();
            change(&mut desc);
            let mut out = Vec::new();
            desc.write_le(&mut out);
            TracksDesc::read_le(&out, |_| true).expect_err("refusé")
        };
        assert_eq!(
            refus(&|d| d.tracks[0].road_wheels.truncate(1)),
            DefnError::Field("tracks.road_wheels")
        );
        assert_eq!(
            refus(&|d| d.tracks[0].samples_per_gap = 5),
            DefnError::Field("tracks.samples_per_gap")
        );
        assert_eq!(refus(&|d| d.mode = 2), DefnError::Field("tracks.steering"));
        assert_eq!(
            refus(&|d| d.tracks[0].sprocket_radius = 0.0),
            DefnError::Field("tracks.radius")
        );
        assert_eq!(
            refus(&|d| d.tracks[0].tire.wet_grip = 9.0),
            DefnError::Field("tracks.tire")
        );
        assert_eq!(
            refus(&|d| d.tracks = vec![d.tracks[0].clone(); 9]),
            DefnError::Field("tracks")
        );
        let mut out = Vec::new();
        chenilles().write_le(&mut out);
        assert_eq!(
            TracksDesc::read_le(&out, |n| n != 3).expect_err("node"),
            DefnError::Field("tracks.road_wheels.node")
        );
        assert_eq!(
            TracksDesc::read_le(&out[..out.len() - 1], |_| true).expect_err("tronqué"),
            DefnError::Truncated
        );
    }
    #[test]
    fn adr217_d6_le_rapport_d_une_chenille_fait_l_aller_retour_sur_104_octets() {
        use super::{track_report_flags, TrackReport};
        use crate::dm::handle::Handle;
        assert_eq!(std::mem::size_of::<TrackReport>(), TrackReport::BYTES);
        let mut compression = [0.0; MAX_ROAD_WHEELS];
        compression[0] = 0.25;
        compression[15] = -0.5;
        let rapport = TrackReport {
            handle: Handle::new(7, 3),
            track: 2,
            flags: track_report_flags::ON_GROUND,
            speed: 4.5,
            slip_long: 0.1,
            slip_lat: -0.2,
            load: 12_000.0,
            grounded: 0.75,
            travel: 123_456.789_012,
            compression,
        };
        let mut out = Vec::new();
        TrackReport::write_section(&[rapport, rapport], &mut out);
        assert_eq!(
            out.len(),
            TrackReport::SECTION_HEADER_BYTES + 2 * TrackReport::BYTES
        );
        assert_eq!(
            TrackReport::read_section(&out),
            Some(vec![rapport, rapport])
        );
        assert_eq!(TrackReport::read_section(&out[..out.len() - 1]), None);
    }
}
