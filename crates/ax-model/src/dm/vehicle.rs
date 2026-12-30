//! La section véhicule de `DEFN` (C-33, PARTIE 12, ADR-159).
//!
//! Java a tranché le JSON : valeurs par défaut, règles de forme, profil de chaque pneu recopié
//! dans sa roue. Le natif ne garde ici que ce qu'il simule, et vérifie la forme de ce qu'il
//! reçoit ; un défaut y est celui de l'auteur du `DEFN`, Java, jamais d'une definition.
//!
//! # Disposition
//!
//! Little-endian, sans remplissage, à la suite des parts quand le drapeau `VEHICLE` est posé :
//!
//! ```text
//! en-tête                 176 o : roues (0 à 32, ADR-204 D3), points de couple, rapports, surfaces en u16 ;
//!                                 drapeaux u16 ; transmission u8 ; différentiel u8 ;
//!                                 puis 28 f32 : moteur (5), transmission (5), différentiel (2),
//!                                 direction (5), freins (4), aéro (4), correcteurs (2) ;
//!                                 enfin l'énergie (ADR-176 D3, ADR-182) : points de consommation u16, réserve
//!                                 du moteur u8, réserve du démarreur u8 (255 : aucune), puis 6 f32 : la capacité
//!                                 de chacune des 4 réserves, tirage du démarreur, charge ; puis les moteurs
//!                                 électriques (ADR-182 D3) : leur nombre u16, 2 octets à zéro ; enfin le
//!                                 prolongateur d'autonomie (D4) : réserve u8 (255 : aucun), 3 octets à zéro, 4 f32 :
//!                                 puissance en kW, rendement, seuils de démarrage et d'arrêt ; puis les propulseurs
//!                                 (ADR-204 D3) : leur nombre u16, 2 octets à zéro
//! WheelDesc[roues]        100 o
//! [f32; 2][points]          8 o : régime, couple
//! f32[rapports]             4 o
//! AeroSurfaceDesc[surfaces] 16 o
//! [f32; 2][consommation]    8 o : charge du moteur, unités de la réserve par heure
//! (MotorDesc, [f32; 2][points])[moteurs] : 32 o — réserve u8, couplage u8, points de couple u16, roues (masque u32),
//!                                 6 f32 : régime maximal, rendement, rapport, récupération au lever de pied et au
//!                                 freinage en N·m, rendement de récupération — puis sa courbe, 8 o par point
//! (ThrusterDesc, [f32; 2][points])[propulseurs] : 48 o — node u32, entraînement u8, réserve u8, drapeaux u16,
//!                                 axe f32×3, poussée maximale, part inverse, réponse, couple maximal, régime d'arbre
//!                                 en f32, points de consommation u16, 2 + 4 octets à zéro — puis sa consommation
//! BalanceDesc              32 o, si l'en-tête le dit (ADR-215, `DEFN` 9)
//! rails                     4 o, toujours (ADR-218, `DEFN` 10) : bogies u8 (0 à 32), drapeaux u8 (bit 0 : rails
//!                                 motorisés), 2 octets à zéro ; puis, motorisés, 16 o : vitesse, force alimenté,
//!                                 force éteint en f32, 4 octets à zéro ; puis RailBogieDesc[bogies], 40 o
//! LegsDesc                  si l'en-tête le dit (ADR-219, `DEFN` 10)
//! profils                   4 o, toujours (ADR-214 D4, `DEFN` 11) : nombre u16 (0, ou celui des surfaces), 2 octets
//!                                 à zéro ; puis FoilDesc[nombre], 28 o — commande u8, points u8 (2 à 64), 2 octets à
//!                                 zéro, 6 f32 : gain, vitesse de braquage, braquage maximal, efficacité, décrochage
//!                                 bas et haut — puis sa table, 12 o par point : incidence, cl, cd
//! enveloppes                4 o, toujours (ADR-214 D7, `DEFN` 11 prolongé) : nombre u16 (0 à 16), 2 octets à zéro ;
//!                                 puis EnvelopeDesc[nombre], 28 o — node u32, genre u8 (0 gaz porteur, 1 air chaud),
//!                                 3 octets à zéro, 5 f32 : volume, densité du gaz, chauffe, refroidissement,
//!                                 température maximale
//! températures              4 o, toujours (ADR-214 D6, `DEFN` 13) : nombre u16 (0 à 17), 2 octets à zéro ; puis
//!                                 ThermalDesc[nombre], 160 o — cible u8 (0 moteur, 1 propulseur), rang u8, 2 octets à
//!                                 zéro, points de `heat`, `power` et `crank` en u8, 1 octet à zéro, refroidissement et
//!                                 refroidissement par l'air en f32, puis trois tables de six points (x, y) en f32
//! sillage                   4 o, toujours (ADR-214 D8, `DEFN` 14) : nombre u16 (0 ou 1), 2 octets à zéro ; puis, s'il
//!                                 y en a un, WakeDesc, 16 o : longueur, rayon, réduction, part de l'appui en f32
//! ```

use super::definition::DefnError;
use super::scene::NONE_U16;

/// Nombre maximal de roues d'une assembly (R-1052).
pub const MAX_WHEELS: usize = 32;

/// Nombre maximal de réserves d'énergie d'un véhicule (ADR-182 D1).
pub const MAX_STORES: usize = 4;

/// « Aucune réserve » : le moteur ou le démarreur n'en dépendent pas.
pub const NO_STORE: u8 = u8::MAX;

/// Nombre maximal de moteurs électriques d'un véhicule (ADR-182 D3).
pub const MAX_MOTORS: usize = 4;

/// Nombre maximal de propulseurs d'un véhicule (ADR-204 D2).
pub const MAX_THRUSTERS: usize = 16;

/// Drapeaux de [`WheelReport`], champ `flags`.
pub mod wheel_report_flags {
    /// Le rayon de la roue touche le sol.
    pub const ON_GROUND: u16 = 1 << 0;
    /// La roue est grippée : la tôle qui porte son ancrage s'est enfoncée au-delà de `vehicle.max_suspension_misalignment`
    /// (R-1053, CAP-124) ; elle ne tourne plus.
    pub const JAMMED: u16 = 1 << 1;
}

/// L'état d'une roue pour Java, à la fin d'un tick (ADR-159 D9), dans la section des roues de
/// `SIM_OUT` : leur nombre (`u32`), 4 octets réservés, puis un enregistrement par roue d'un véhicule
/// éveillé.
///
/// **Disposition figée** : 40 octets, alignement 4 : le handle, le rang, les drapeaux, la rotation, la compression, le
/// braquage, les deux glissements, l'usure, le matériau touché (ADR-181), l'escamotage (CAP-100).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WheelReport {
    /// L'assembly de la roue.
    pub handle: super::handle::Handle,
    /// Son rang dans `wheels` de la definition.
    pub index: u16,
    /// Voir [`wheel_report_flags`].
    pub flags: u16,
    /// Vitesse de rotation, en rad/s, positive en marche avant.
    pub spin_speed: f32,
    /// Compression relative à la pose du modèle, en fraction du débattement : 0 quand la roue est à
    /// sa position dans le modèle posé, positive quand elle monte vers la caisse.
    pub compression: f32,
    /// Angle de braquage, en radians.
    pub steer_angle: f32,
    /// Glissement longitudinal du pneu (12.4), sans unité : ce qu'en lisent les contrôleurs (ADR-167 D9).
    pub slip_long: f32,
    /// Glissement latéral du pneu, en radians.
    pub slip_lat: f32,
    /// Usure du pneu, dans [0, 1] (ADR-176 D4).
    pub wear: f32,
    /// Index, dans la table de la session (ADR-149), du matériau que touche la roue au dernier sous-pas ;
    /// [`NO_MATERIAL`](super::physics::NO_MATERIAL) en l'air ou sur un collider sans matériau (ADR-181 D1).
    pub material: u16,
    /// L'escamotage de la roue (CAP-100, ADR-228) : 0 sortie, 65535 rangée, voir [`WheelReport::quantize_retraction`].
    pub retraction: u16,
}

impl WheelReport {
    /// L'escamotage d'une roue, de `[0, 1]` au quantum d'un `u16` ; les deux bouts de la course sont exacts, et une roue
    /// qui n'y est pas ne s'y lit jamais.
    #[must_use]
    pub fn quantize_retraction(position: f32) -> u16 {
        if position >= 1.0 {
            u16::MAX
        } else if position > 0.0 {
            ((position * f32::from(u16::MAX)).round() as u16).clamp(1, u16::MAX - 1)
        } else {
            0
        }
    }

    /// Taille sur la frontière, en octets : 32 depuis les glissements (`SIM_OUT` schéma 5, ADR-167 D9), 40 depuis
    /// l'usure (ADR-176 D4) ; le matériau (ADR-181) puis l'escamotage (CAP-100) ont pris les 4 octets qui gardaient
    /// l'alignement sur 8.
    pub const BYTES: usize = 40;

    /// Taille de l'en-tête de la section des roues dans `SIM_OUT` : leur nombre et 4 octets réservés,
    /// pour garder les enregistrements alignés sur 8.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit la roue en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        for value in [
            self.spin_speed,
            self.compression,
            self.steer_angle,
            self.slip_long,
            self.slip_lat,
            self.wear,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.material.to_le_bytes());
        out.extend_from_slice(&self.retraction.to_le_bytes());
    }

    /// Lit une roue au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_bits(u32_at(at));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16::from_le_bytes([bytes[8], bytes[9]]),
            flags: u16::from_le_bytes([bytes[10], bytes[11]]),
            spin_speed: f32_at(12),
            compression: f32_at(16),
            steer_angle: f32_at(20),
            slip_long: f32_at(24),
            slip_lat: f32_at(28),
            wear: f32_at(32),
            material: u16::from_le_bytes([bytes[36], bytes[37]]),
            retraction: u16::from_le_bytes([bytes[38], bytes[39]]),
        })
    }

    /// Écrit la section des roues de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis
    /// chacune d'elles.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` roues.
    pub fn write_section(wheels: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(wheels.len()).expect("au plus u32::MAX roues");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for wheel in wheels {
            wheel.write_le(out);
        }
    }

    /// Lit la section des roues au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// Drapeaux de [`VehicleReport`].
pub mod vehicle_report_flags {
    /// Un changement de rapport est en cours.
    pub const SHIFTING: u8 = 1 << 0;
    /// Le moteur tourne : le véhicule a un motopropulseur et, s'il déclare un démarreur, son moteur a pris (ADR-176 D1) ;
    /// un moteur qui tourne ne cale pas (ADR-159 D6).
    pub const RUNNING: u8 = 1 << 1;
    /// Le siège `driver` est occupé (ADR-159 D8).
    pub const DRIVER: u8 = 1 << 2;
    /// L'équilibre a lâché : le véhicule est tombé (ADR-215 D5) ; jamais sans `balance` déclaré.
    pub const FALLEN: u8 = 1 << 3;
}

/// L'état du motopropulseur d'un véhicule pour Java, à la fin d'un tick (ADR-163 D1), dans la section des
/// véhicules de `SIM_OUT`, après celle des roues : leur nombre (`u32`), 4 octets réservés, puis un enregistrement
/// par véhicule éveillé.
///
/// **Disposition figée** : 72 octets, alignement 4, comme [`WheelReport`] : le handle, le régime, la charge, le
/// rapport, les drapeaux, l'inclinaison de consigne de l'équilibre (`i16`, ADR-215 D7), la direction, le contenu des 4 réserves (ADR-176 D3, ADR-182), puis le
/// régime et la puissance des 4 moteurs électriques (ADR-182 D5).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct VehicleReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Régime du moteur, en tr/min.
    pub rpm: f32,
    /// Charge du moteur dans [0, 1] : l'accélérateur qu'il reçoit, après l'antipatinage et la coupure d'un
    /// passage de rapport.
    pub load: f32,
    /// Rang du rapport engagé, relatif au rapport nul : négatif en marche arrière.
    pub gear: i8,
    /// Voir [`vehicle_report_flags`].
    pub flags: u8,
    /// L'inclinaison de consigne de l'équilibre (ADR-215 D7), au pas de [`VehicleReport::LEAN_STEP`] radian, positive à
    /// droite ; 0 sans `balance` déclaré, ou quand il lâche.
    pub lean_target: i16,
    /// Position de la direction dans [-1, 1], positive à droite : la consigne du conducteur après la vitesse de
    /// braquage (ADR-159 D7). C'est elle que le volant suit, pas la touche.
    pub steer: f32,
    /// Le contenu de chaque réserve, dans son unité ; 0 pour une réserve absente (ADR-182).
    pub stores: [f32; MAX_STORES],
    /// Le régime de chaque moteur électrique, en tr/min, positif dans le sens engagé ; 0 pour un moteur absent.
    pub motor_rpm: [f32; MAX_MOTORS],
    /// La puissance électrique de chaque moteur sur le dernier sous-pas, en kW : positive tirée de sa réserve,
    /// négative rendue par la récupération ; 0 pour un moteur absent.
    pub motor_power: [f32; MAX_MOTORS],
}

impl VehicleReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 72;

    /// Le pas de [`VehicleReport::lean_target`], en radians : ±3,27 rad au plus, bien au-delà d'une inclinaison.
    pub const LEAN_STEP: f32 = 1.0e-4;

    /// L'inclinaison `radians` au pas de [`VehicleReport::LEAN_STEP`], arrondie au plus proche, bornée ; 0 si elle n'est
    /// pas finie.
    #[must_use]
    pub fn quantize_lean(radians: f32) -> i16 {
        if !radians.is_finite() {
            return 0;
        }
        let steps = (radians / Self::LEAN_STEP).round();
        steps.clamp(f32::from(i16::MIN + 1), f32::from(i16::MAX)) as i16
    }

    /// Taille de l'en-tête de la section des véhicules dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit le véhicule en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.rpm.to_le_bytes());
        out.extend_from_slice(&self.load.to_le_bytes());
        out.extend_from_slice(&self.gear.to_le_bytes());
        out.push(self.flags);
        out.extend_from_slice(&self.lean_target.to_le_bytes());
        out.extend_from_slice(&self.steer.to_le_bytes());
        for value in self
            .stores
            .iter()
            .chain(&self.motor_rpm)
            .chain(&self.motor_power)
        {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }

    /// Lit un véhicule au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            rpm: f32::from_bits(u32_at(8)),
            load: f32::from_bits(u32_at(12)),
            gear: i8::from_le_bytes([bytes[16]]),
            flags: bytes[17],
            lean_target: i16::from_le_bytes([bytes[18], bytes[19]]),
            steer: f32::from_bits(u32_at(20)),
            stores: core::array::from_fn(|rank| f32::from_bits(u32_at(24 + 4 * rank))),
            motor_rpm: core::array::from_fn(|rank| f32::from_bits(u32_at(40 + 4 * rank))),
            motor_power: core::array::from_fn(|rank| f32::from_bits(u32_at(56 + 4 * rank))),
        })
    }

    /// Écrit la section des véhicules de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis
    /// chacun d'eux.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` véhicules.
    pub fn write_section(vehicles: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(vehicles.len()).expect("au plus u32::MAX véhicules");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for vehicle in vehicles {
            vehicle.write_le(out);
        }
    }

    /// Lit la section des véhicules au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// La pose d'une patte pour Java, à la fin d'un tick (ADR-219 D5, D8), dans la section des pattes de `SIM_OUT`, après
/// celle de l'environnement des corps : leur nombre (`u32`), 4 octets réservés, puis un enregistrement par patte d'un
/// véhicule éveillé, dans l'ordre de sa definition. Les points de la chaîne posée sont au repère du corps qui porte la
/// patte, de la hanche au pied, par la cinématique inverse du natif : le rendu en tire la rotation de chaque node.
///
/// **Disposition figée** : 144 octets, alignement 4 (128 avant la tranche 6) : le handle, le rang, les drapeaux (bit 0 en
/// appui, bit 1 au sol, bit 2 le marcheur est tombé, bit 3 il se tient au repos, bit 4 un pas imposé mène le pied), le
/// nombre de points (2 à 9), la phase de la patte (`f32`), 9 points `f32×3` (les absents à zéro), le rang de l'allure
/// (`u8`, 255 aucune), 1 octet à zéro, l'index du matériau sous le pied (`u16`, zéro avant la sauvegarde des pattes), la
/// cible du pied (`f32×3`, au repère du corps porteur), la force de soutien du
/// pied en newtons (`f32`).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LegReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Le rang de la patte dans `legs.list`.
    pub index: u16,
    /// Bit 0 : en appui ; bit 1 : au sol ; bit 2 : le marcheur est tombé ; bit 3 : il se tient au repos ; bit 4 : un pas
    /// imposé mène le pied.
    pub flags: u8,
    /// Le nombre de points de la chaîne.
    pub count: u8,
    /// La phase de la patte dans son cycle, dans [0, 1).
    pub phase: f32,
    /// L'allure en cours, à son rang dans la definition ; 255 : aucune.
    pub gait: u8,
    /// Index, dans la table de la session (ADR-149), du matériau sous le pied au sol ;
    /// [`NO_MATERIAL`](super::physics::NO_MATERIAL) en l'air ou sur un collider sans matériau.
    pub material: u16,
    /// Les points posés, au repère du corps porteur.
    pub joints: [[f32; 3]; MAX_LEG_SEGMENTS + 1],
    /// Le point où le pied se pose (en vol) ou s'est posé (en appui), au repère du corps porteur.
    pub target: [f32; 3],
    /// La force de soutien du pied, en newtons.
    pub load: f32,
}

impl LegReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 144;
    /// Taille de l'en-tête de la section dans `SIM_OUT`.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit la patte en little-endian, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.push(self.flags);
        out.push(self.count);
        out.extend_from_slice(&self.phase.to_le_bytes());
        for point in &self.joints {
            for value in point {
                out.extend_from_slice(&value.to_le_bytes());
            }
        }
        out.push(self.gait);
        out.push(0);
        out.extend_from_slice(&self.material.to_le_bytes());
        for value in self.target {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.load.to_le_bytes());
    }

    /// Lit une patte au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let mut joints = [[0.0f32; 3]; MAX_LEG_SEGMENTS + 1];
        for (rank, point) in joints.iter_mut().enumerate() {
            for (axis, value) in point.iter_mut().enumerate() {
                *value = f32::from_bits(u32_at(16 + rank * 12 + axis * 4));
            }
        }
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16::from_le_bytes([bytes[8], bytes[9]]),
            flags: bytes[10],
            count: bytes[11],
            phase: f32::from_bits(u32_at(12)),
            gait: bytes[124],
            material: u16::from_le_bytes([bytes[126], bytes[127]]),
            joints,
            target: std::array::from_fn(|axis| f32::from_bits(u32_at(128 + axis * 4))),
            load: f32::from_bits(u32_at(140)),
        })
    }

    /// Écrit la section des pattes : leur nombre, 4 octets réservés, puis chacune.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` pattes.
    pub fn write_section(legs: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(legs.len()).expect("au plus u32::MAX pattes");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for leg in legs {
            leg.write_le(out);
        }
    }
}

/// L'état d'un propulseur pour Java, à la fin d'un tick (ADR-204 D3), dans la section des propulseurs de `SIM_OUT`
/// (schéma 12), après celle des couplages : leur nombre (`u32`), 4 octets réservés, puis un enregistrement par propulseur
/// d'un véhicule éveillé, dans l'ordre de sa definition.
///
/// **Disposition figée** : 20 octets, alignement 4 : le handle, le rang, le régime de l'arbre en pas de
/// [`ThrusterReport::RPM_STEP`] (schéma 27 ; deux octets à zéro avant), la poussée, le niveau.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ThrusterReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Le rang du propulseur dans `propulsion.thrusters`.
    pub index: u16,
    /// Le régime de l'arbre qui le mène, en pas de [`Self::RPM_STEP`] tr/min, négatif à l'envers (A412) ; 0 pour un
    /// propulseur direct, qui n'a pas d'arbre. Une sortie du pas : rien ne le relit.
    pub rpm: i16,
    /// La poussée moyenne du dernier sous-pas, en newtons, le long de son axe : négative en poussée inverse.
    pub thrust: f32,
    /// Son niveau, `|poussée| / max_thrust`, dans [0, 1].
    pub level: f32,
}

impl ThrusterReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 20;

    /// Le pas du régime rapporté, en tr/min : celui du réseau, pour que le serveur et un client distant lisent la même
    /// valeur.
    pub const RPM_STEP: f32 = 2.0;

    /// Taille de l'en-tête de la section dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Le régime en pas de [`Self::RPM_STEP`], borné à ±32 767 pas ; 0 s'il n'est pas fini.
    #[must_use]
    pub fn quantize_rpm(rpm: f32) -> i16 {
        if !rpm.is_finite() {
            return 0;
        }
        let steps = (rpm / Self::RPM_STEP).round();
        steps.clamp(f32::from(i16::MIN + 1), f32::from(i16::MAX)) as i16
    }

    /// Écrit le propulseur en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.extend_from_slice(&self.rpm.to_le_bytes());
        out.extend_from_slice(&self.thrust.to_le_bytes());
        out.extend_from_slice(&self.level.to_le_bytes());
    }

    /// Lit un propulseur au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16::from_le_bytes([bytes[8], bytes[9]]),
            rpm: i16::from_le_bytes([bytes[10], bytes[11]]),
            thrust: f32::from_bits(u32_at(12)),
            level: f32::from_bits(u32_at(16)),
        })
    }

    /// Écrit la section des propulseurs de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis chacun.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` propulseurs.
    pub fn write_section(thrusters: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(thrusters.len()).expect("au plus u32::MAX propulseurs");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for thruster in thrusters {
            thruster.write_le(out);
        }
    }

    /// Lit la section des propulseurs au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// Une surface portante à incidence au dernier sous-pas (ADR-214 D4), dans la section des surfaces de `SIM_OUT` : une
/// par surface d'un véhicule éveillé qui en déclare, dans l'ordre de sa definition. Les sources `surface.<n>.deflection`,
/// `.alpha`, `.lift` et `.stalled`.
///
/// **Disposition figée** : 24 octets, alignement 4 : le handle, le rang, les drapeaux, le braquage, l'incidence, la
/// portance.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SurfaceReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Le rang de la surface dans `aero.surfaces`.
    pub index: u16,
    /// Bit 0 : la surface décroche.
    pub flags: u16,
    /// Son braquage, en rad.
    pub deflection: f32,
    /// Son incidence effective, braquage compris, en rad.
    pub alpha: f32,
    /// Sa portance, en newtons, signée selon sa normale.
    pub lift: f32,
}

/// Drapeaux de [`SurfaceReport`].
pub mod surface_report_flags {
    /// L'incidence est hors de la plage d'avant le décrochage.
    pub const STALLED: u16 = 1 << 0;
}

impl SurfaceReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;

    /// Taille de l'en-tête de la section dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit la surface en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.deflection.to_le_bytes());
        out.extend_from_slice(&self.alpha.to_le_bytes());
        out.extend_from_slice(&self.lift.to_le_bytes());
    }

    /// Lit une surface au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16::from_le_bytes([bytes[8], bytes[9]]),
            flags: u16::from_le_bytes([bytes[10], bytes[11]]),
            deflection: f32::from_bits(u32_at(12)),
            alpha: f32::from_bits(u32_at(16)),
            lift: f32::from_bits(u32_at(20)),
        })
    }

    /// Écrit la section des surfaces de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis chacune.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` surfaces.
    pub fn write_section(surfaces: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(surfaces.len()).expect("au plus u32::MAX surfaces");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for surface in surfaces {
            surface.write_le(out);
        }
    }

    /// Lit la section des surfaces au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// Drapeaux de [`BogieReport`], champ `flags` (ADR-218 D10).
pub mod bogie_report_flags {
    /// Le bogie est tenu à sa voie.
    pub const ON_TRACK: u16 = 1 << 0;
    /// Le bogie a déraillé : son corps est libre.
    pub const DERAILED: u16 = 1 << 1;
    /// Un essieu ne porte plus de charge (`gravity`).
    pub const LIFTED: u16 = 1 << 2;
    /// L'avant du bogie va dans le sens de la voie.
    pub const FORWARD: u16 = 1 << 3;
    /// Le bogie cherche sa voie.
    pub const SEEKING: u16 = 1 << 4;
    /// L'inverseur de la traction de son assembly est en marche arrière (un bogie moteur seulement ; ADR-218 D6).
    pub const REVERSE: u16 = 1 << 5;
    /// Le premier bit du genre de la section en marche sous son premier essieu (`rail_section_kind` des commandes) ; 0 :
    /// aucune (ADR-218 tranche 3).
    pub const SECTION_SHIFT: u16 = 8;
    /// Le masque de ce genre, sur quatre bits.
    pub const SECTION_MASK: u16 = 0xF << SECTION_SHIFT;
}

/// L'état d'un bogie pour Java, à la fin d'un tick (ADR-218 D10), dans la section des bogies de `SIM_OUT` (schéma 17),
/// après celle des environnements de corps : leur nombre (`u32`), 4 octets réservés, puis un enregistrement par bogie,
/// dans l'ordre des assemblies puis de leur definition.
///
/// **Disposition figée** : 40 octets, alignement 4 : le handle, le rang, les drapeaux, la voie, le segment, puis
/// l'abscisse, la vitesse, le parcours, la pente et la courbure en `f32`.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BogieReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Le rang du bogie dans `vehicle.rail.bogies`.
    pub bogie: u16,
    /// Voir [`bogie_report_flags`].
    pub flags: u16,
    /// L'identifiant de sa voie ; `u32::MAX` sans voie.
    pub track: u32,
    /// Le segment de la voie sous son nœud.
    pub segment: u32,
    /// L'abscisse de son nœud sur la voie, en blocs.
    pub abscissa: f32,
    /// Sa vitesse le long de la voie, en m/s, positive vers son avant.
    pub speed: f32,
    /// Le chemin parcouru le long de la voie, en blocs, positif vers son avant.
    pub travel: f32,
    /// La pente vers son avant, le sinus de l'angle avec l'horizontale.
    pub grade: f32,
    /// La courbure de la voie sous lui, en 1/bloc.
    pub curvature: f32,
}

impl BogieReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 40;

    /// Taille de l'en-tête de la section dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit le bogie en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.bogie.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.track.to_le_bytes());
        out.extend_from_slice(&self.segment.to_le_bytes());
        for value in [
            self.abscissa,
            self.speed,
            self.travel,
            self.grade,
            self.curvature,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }

    /// Lit un bogie au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            bogie: u16::from_le_bytes([bytes[8], bytes[9]]),
            flags: u16::from_le_bytes([bytes[10], bytes[11]]),
            track: u32_at(12),
            segment: u32_at(16),
            abscissa: f32::from_bits(u32_at(20)),
            speed: f32::from_bits(u32_at(24)),
            travel: f32::from_bits(u32_at(28)),
            grade: f32::from_bits(u32_at(32)),
            curvature: f32::from_bits(u32_at(36)),
        })
    }

    /// Écrit la section des bogies de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis chacun.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` bogies.
    pub fn write_section(bogies: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(bogies.len()).expect("au plus u32::MAX bogies");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for bogie in bogies {
            bogie.write_le(out);
        }
    }

    /// Lit la section des bogies au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// Drapeaux de [`WheelDesc`].
pub mod wheel_flags {
    /// La roue braque.
    pub const STEERED: u16 = 1 << 0;
    /// La roue reçoit le couple du moteur.
    pub const DRIVEN: u16 = 1 << 1;
    /// Le frein à main la serre.
    pub const HANDBRAKE: u16 = 1 << 2;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = STEERED | DRIVEN | HANDBRAKE;
}

/// Drapeaux de [`VehicleDesc`].
pub mod vehicle_flags {
    /// La definition déclare un groupe motopropulseur ; sans lui, le couple vient de l'API (R-1082).
    pub const POWERTRAIN: u16 = 1 << 0;
    /// L'ABS est actif (R-1090).
    pub const ABS: u16 = 1 << 1;
    /// L'antipatinage est actif (R-1090, ADR-159 tranche 3).
    pub const TRACTION_CONTROL: u16 = 1 << 2;
    /// Le contrôle de stabilité est actif (R-1090, ADR-159 tranche 3).
    pub const STABILITY_CONTROL: u16 = 1 << 3;
    /// Le groupe motopropulseur n'a pas de moteur à combustion : ses moteurs électriques le meuvent seuls
    /// (ADR-182 D3). Rien ne tourne, rien ne brûle, et la courbe de couple peut manquer.
    pub const NO_ENGINE: u16 = 1 << 4;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = POWERTRAIN | ABS | TRACTION_CONTROL | STABILITY_CONTROL | NO_ENGINE;
}

/// Les entrées d'un conducteur (12.8), telles que la commande `SET_VEHICLE_INPUT` les porte.
///
/// **Disposition figée** : 36 octets, alignement 4 (ABI 58, ADR-208 D3) : les huit valeurs `f32`, le rapport, les
/// drapeaux natifs, puis les seize commandes génériques.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct VehicleInput {
    /// Accélérateur, dans [0, 1].
    pub throttle: f32,
    /// Frein, dans [0, 1].
    pub brake: f32,
    /// Direction, dans [-1, 1], positive à droite.
    pub steer: f32,
    /// Embrayage, dans [0, 1] : 1 débraye.
    pub clutch: f32,
    /// Frein à main, dans [0, 1].
    pub handbrake: f32,
    /// Tangage, dans [-1, 1] (ADR-208 D3). Le natif ne l'exécute pas de lui-même : il réveille le véhicule, et un
    /// propulseur s'y branche par sa commande.
    pub pitch: f32,
    /// Roulis, dans [-1, 1] (ADR-208 D3).
    pub roll: f32,
    /// Lacet, dans [-1, 1] (ADR-208 D3).
    pub yaw: f32,
    /// Rapport demandé, relatif au rapport nul de `gears` : 0 point mort, négatif en marche arrière.
    pub gear: i8,
    /// Drapeaux que le natif lit, voir [`native_input_flags`] (ADR-176 D1).
    pub native_flags: u8,
    /// Les seize commandes génériques (ADR-163 D2, ADR-208 D3), un bit chacune : le natif les ignore, la Java les
    /// consomme.
    pub flags: u16,
}

impl VehicleInput {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 36;

    /// Aucune entrée.
    pub const NONE: Self = Self {
        throttle: 0.0,
        brake: 0.0,
        steer: 0.0,
        clutch: 0.0,
        handbrake: 0.0,
        pitch: 0.0,
        roll: 0.0,
        yaw: 0.0,
        gear: 0,
        native_flags: 0,
        flags: 0,
    };

    /// L'entrée bornée (R-1110, INV-02) : une valeur non finie vaut zéro, chacune est ramenée dans
    /// ses bornes, et aucun drapeau inconnu ne passe. Le booléen dit si une valeur n'était pas finie.
    #[must_use]
    pub fn sanitized(&self) -> (Self, bool) {
        let values = [
            self.throttle,
            self.brake,
            self.steer,
            self.clutch,
            self.handbrake,
            self.pitch,
            self.roll,
            self.yaw,
        ];
        let bound = |value: f32, min: f32| {
            if value.is_finite() {
                value.clamp(min, 1.0)
            } else {
                0.0
            }
        };
        (
            Self {
                throttle: bound(self.throttle, 0.0),
                brake: bound(self.brake, 0.0),
                steer: bound(self.steer, -1.0),
                clutch: bound(self.clutch, 0.0),
                handbrake: bound(self.handbrake, 0.0),
                pitch: bound(self.pitch, -1.0),
                roll: bound(self.roll, -1.0),
                yaw: bound(self.yaw, -1.0),
                gear: self.gear,
                native_flags: self.native_flags & native_input_flags::ALL,
                flags: 0,
            },
            !values.iter().all(|value| value.is_finite()),
        )
    }

    /// Vrai si le conducteur commande ce qui fait bouger le véhicule : accélérateur, frein, direction, ou tangage,
    /// roulis, lacet (ADR-208 D3). Le frein à main, l'embrayage ou le rapport seuls ne le réveillent pas.
    #[must_use]
    pub fn moves(&self) -> bool {
        self.throttle > 0.0
            || self.brake > 0.0
            || self.steer != 0.0
            || self.pitch != 0.0
            || self.roll != 0.0
            || self.yaw != 0.0
    }

    /// Écrit l'entrée en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        for value in [
            self.throttle,
            self.brake,
            self.steer,
            self.clutch,
            self.handbrake,
            self.pitch,
            self.roll,
            self.yaw,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.gear.to_le_bytes());
        out.push(self.native_flags);
        out.extend_from_slice(&self.flags.to_le_bytes());
    }

    /// Lit une entrée au début de `bytes` ; `None` si elle est tronquée. Ses valeurs restent à borner.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            throttle: f32_at(0),
            brake: f32_at(4),
            steer: f32_at(8),
            clutch: f32_at(12),
            handbrake: f32_at(16),
            pitch: f32_at(20),
            roll: f32_at(24),
            yaw: f32_at(28),
            gear: i8::from_le_bytes([bytes[32]]),
            native_flags: bytes[33],
            flags: u16::from_le_bytes([bytes[34], bytes[35]]),
        })
    }
}

/// Les drapeaux de l'entrée du conducteur que le natif lit (`VehicleInput::native_flags`, ADR-176 D1).
///
/// Les bits de `VehicleInput::flags` sont pris par les seize commandes génériques d'ADR-163 D2 et d'ADR-208 D3, que le natif ignore ;
/// ceux-ci sont à part, jamais confondus avec elles.
pub mod native_input_flags {
    /// Le contact est mis : le démarreur d'un moteur qui en a un tourne, le moteur tourne ensuite tant qu'il l'est.
    pub const IGNITION: u8 = 1 << 0;
    /// Tous les drapeaux connus.
    pub const ALL: u8 = IGNITION | MOTORS;
    /// Les moteurs électriques autorisés, un bit chacun (ADR-182 D3) : voir [`motor`].
    pub const MOTORS: u8 = 0b1111 << 1;

    /// Le moteur électrique de rang `rank` est autorisé à donner et à récupérer.
    #[must_use]
    pub const fn motor(rank: usize) -> u8 {
        if rank < super::MAX_MOTORS {
            1 << (1 + rank)
        } else {
            0
        }
    }
}

/// Le couplage d'un moteur électrique (ADR-182 D3).
pub mod motor_coupling {
    /// Son couple s'ajoute à l'entrée de la boîte : rapports et différentiel s'y appliquent.
    pub const TRANSMISSION: u8 = 0;
    /// Il entraîne les roues de son masque, à parts égales, par son rapport.
    pub const WHEELS: u8 = 1;
    /// Le dernier couplage connu.
    pub const LAST: u8 = WHEELS;
}

/// Un moteur électrique (ADR-182 D3).
#[derive(Debug, Clone, PartialEq)]
pub struct MotorDesc {
    /// Le rang de la réserve qu'il tire et à qui il rend, en kWh.
    pub store: u8,
    /// Voir [`motor_coupling`].
    pub coupling: u8,
    /// Les roues qu'il entraîne, une par bit au rang de `wheels` ; 0 s'il est couplé à la boîte.
    pub wheels: u32,
    /// Régime au-delà duquel il ne donne plus de couple, en tr/min.
    pub max_rpm: f32,
    /// Rendement en traction, dans ]0, 1] : l'énergie tirée est la puissance mécanique divisée par lui.
    pub efficiency: f32,
    /// Son rapport de réduction vers ses roues ; 0 s'il est couplé à la boîte.
    pub ratio: f32,
    /// Couple de récupération au lever de pied, en N·m au moteur.
    pub regen_lift_off: f32,
    /// Couple de récupération à pleine pédale de frein, en N·m au moteur, en plus du lever de pied.
    pub regen_brake: f32,
    /// Part de la puissance mécanique récupérée que la réserve reçoit, dans [0, 1].
    pub regen_efficiency: f32,
    /// La courbe de couple à pleine pédale : régime, couple. Strictement croissante en régime.
    pub torque_curve: Vec<[f32; 2]>,
}

impl MotorDesc {
    /// Taille de l'enregistrement d'un moteur, sa courbe non comprise.
    pub const BYTES: usize = 32;
    /// Au plus ce nombre de points de couple.
    pub const MAX_POINTS: usize = 64;
}

/// Types de transmission (12.5, ADR-159 D6).
pub mod transmission_kind {
    /// Le rapport vient de l'entrée.
    pub const MANUAL: u8 = 0;
    /// Le rapport suit `auto_shift_*`.
    pub const AUTOMATIC: u8 = 1;
    /// Court-circuite la boîte (R-1080).
    pub const DIRECT: u8 = 2;
    /// Le dernier type connu.
    pub const LAST: u8 = DIRECT;
}

/// Types de différentiel (R-1081).
pub mod differential_kind {
    /// Différentiel libre.
    pub const OPEN: u8 = 0;
    /// Différentiel bloqué.
    pub const LOCKED: u8 = 1;
    /// Différentiel à glissement limité.
    pub const LIMITED_SLIP: u8 = 2;
    /// Le dernier type connu.
    pub const LAST: u8 = LIMITED_SLIP;
}

/// Une courbe de glissement normalisée, à quatre points (12.4).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TireCurve {
    /// Glissement où l'adhérence culmine.
    pub peak_slip: f32,
    /// Adhérence normalisée à ce pic.
    pub peak_value: f32,
    /// Glissement à partir duquel l'adhérence reste à `tail_value`.
    pub tail_slip: f32,
    /// Adhérence normalisée au-delà.
    pub tail_value: f32,
}

/// La suspension d'une roue (12.3), relative à la masse (R-1060).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SuspensionDesc {
    /// Longueur au repos, en mètres.
    pub rest_length: f32,
    /// Débattement, en mètres.
    pub max_travel: f32,
    /// Raideur relative à la masse.
    pub stiffness: f32,
    /// Amortissement en compression, relatif à la masse.
    pub damping_compression: f32,
    /// Amortissement en détente, relatif à la masse.
    pub damping_rebound: f32,
    /// Force maximale, en newtons.
    pub max_force: f32,
    /// Anti-roulis ; non nul seulement sur un essieu déclaré (R-1061).
    pub anti_roll: f32,
}

/// Une roue.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WheelDesc {
    /// Rang de la référence `NODE` de la roue.
    pub node: u32,
    /// Drapeaux, voir [`wheel_flags`].
    pub flags: u16,
    /// Rang de son essieu, [`NONE_U16`] sans essieu.
    pub axle: u16,
    /// Rayon, en mètres.
    pub radius: f32,
    /// Largeur, en mètres.
    pub width: f32,
    /// Masse, en kg : elle donne l'inertie de la roue.
    pub mass: f32,
    /// Suspension.
    pub suspension: SuspensionDesc,
    /// Coefficient longitudinal du pneu.
    pub mu_long: f32,
    /// Coefficient latéral du pneu.
    pub mu_lat: f32,
    /// Courbe longitudinale.
    pub long: TireCurve,
    /// Courbe latérale.
    pub lat: TireCurve,
    /// Usure du pneu par kilojoule de travail de frottement ; 0 : le pneu ne s'use pas (ADR-176 D4).
    pub wear_rate: f32,
    /// Part de l'adhérence que perd un pneu usé à fond, dans [0, 1] (ADR-176 D4).
    pub wear_grip_loss: f32,
    /// Adhérence de ce pneu sous la pluie, dans [0,1 ; 4] : 1 n'a aucun effet, plus de 1 est un pneu pluie (ADR-176 D5).
    pub wet_grip: f32,
}

impl WheelDesc {
    /// Taille d'une roue, en octets : 88, puis l'usure du pneu (ADR-176 D4), puis son adhérence sous la pluie (D5).
    pub const BYTES: usize = 100;
}

/// Le moteur (12.5).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EngineDesc {
    /// Régime de ralenti, en tr/min.
    pub idle_rpm: f32,
    /// Régime maximal, en tr/min.
    pub max_rpm: f32,
    /// Inertie, en kg·m².
    pub inertia: f32,
    /// Couple de frein moteur, en N·m.
    pub braking_torque: f32,
    /// Durée du démarreur, en secondes ; 0 : pas de démarreur, le moteur tourne toujours (ADR-176 D1).
    pub starter_time: f32,
}

/// L'énergie du véhicule : jusqu'à [`MAX_STORES`] réserves, dont une que le moteur brûle et une que tire le
/// démarreur (12.5, ADR-176 D3, ADR-182 D1). Une réserve qu'aucun des deux ne vise est une cargaison : le natif la
/// garde et la rapporte, sans la toucher. Sans réserve du moteur, il n'en dépend pas, comme avant ADR-176.
#[derive(Debug, Clone, PartialEq)]
pub struct EnergyDesc {
    /// Capacité de chaque réserve, dans l'unité de son contenu ; 0 : pas de réserve à ce rang.
    pub capacities: [f32; MAX_STORES],
    /// Rang de la réserve que le moteur brûle, ou [`NO_STORE`].
    pub fuel_store: u8,
    /// Rang de la réserve que tire le démarreur et que rend le moteur qui tourne, ou [`NO_STORE`].
    pub battery_store: u8,
    /// Ce que le démarreur tire par seconde, dans l'unité de sa réserve.
    pub starter_draw: f32,
    /// Ce que le moteur qui tourne rend par seconde à la réserve du démarreur.
    pub charge_rate: f32,
    /// La consommation : charge du moteur dans [0, 1], unités par heure, à régime maximal. Strictement croissante en
    /// charge ; vide sans réserve du moteur.
    pub consumption: Vec<[f32; 2]>,
}

impl EnergyDesc {
    /// Aucune énergie : ce qu'une definition sans `energy` déclare.
    pub const NONE: Self = Self {
        capacities: [0.0; MAX_STORES],
        fuel_store: NO_STORE,
        battery_store: NO_STORE,
        starter_draw: 0.0,
        charge_rate: 0.0,
        consumption: Vec::new(),
    };

    /// Au plus ce nombre de points de consommation.
    pub const MAX_POINTS: usize = 64;

    /// La capacité de la réserve au rang `store` ; 0 pour [`NO_STORE`] ou un rang hors table.
    #[must_use]
    pub fn capacity(&self, store: u8) -> f32 {
        self.capacities
            .get(usize::from(store))
            .copied()
            .unwrap_or(0.0)
    }
}

/// La transmission (12.5).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TransmissionDesc {
    /// Type, voir [`transmission_kind`].
    pub kind: u8,
    /// Rapport de pont.
    pub final_drive: f32,
    /// Durée d'un changement de rapport, en secondes.
    pub shift_time: f32,
    /// Régime de passage au rapport supérieur.
    pub auto_shift_up_rpm: f32,
    /// Régime de passage au rapport inférieur.
    pub auto_shift_down_rpm: f32,
    /// Rendement, dans ]0, 1].
    pub efficiency: f32,
}

/// Le différentiel (R-1081).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DifferentialDesc {
    /// Type, voir [`differential_kind`].
    pub kind: u8,
    /// Part du couple vers l'avant, dans [0, 1] ; `0` sans différentiel central.
    pub front_rear_split: f32,
    /// Taux de blocage, dans [0, 1].
    pub lock: f32,
}

/// La direction (12.6, ADR-159 D7).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SteeringDesc {
    /// Angle maximal, en radians.
    pub max_angle: f32,
    /// Vitesse de braquage, en fraction par seconde.
    pub speed: f32,
    /// Vitesse de retour, en fraction par seconde.
    pub return_speed: f32,
    /// Réduction du braquage avec la vitesse, dans [0, 1].
    pub speed_sensitivity: f32,
    /// Géométrie d'Ackermann, dans [0, 1].
    pub ackermann: f32,
}

/// Les freins (12.6).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BrakesDesc {
    /// Couple maximal à l'avant, en N·m.
    pub max_torque_front: f32,
    /// Couple maximal à l'arrière, en N·m.
    pub max_torque_rear: f32,
    /// Couple du frein à main, en N·m.
    pub handbrake_torque: f32,
    /// Glissement où l'ABS relâche.
    pub abs_slip_threshold: f32,
}

/// Les correcteurs déclaratifs autres que l'ABS (R-1090), actifs selon [`vehicle_flags`].
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AssistDesc {
    /// Glissement d'une roue motrice au-delà duquel l'antipatinage réduit le couple du moteur.
    pub traction_slip_threshold: f32,
    /// Écart au lacet visé, en rad/s, au-delà duquel le contrôle de stabilité freine une roue.
    pub stability_yaw_tolerance: f32,
}

/// L'aérodynamique (12.7).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AeroDesc {
    /// Coefficient de traînée.
    pub drag_coefficient: f32,
    /// Surface frontale, en m².
    pub frontal_area: f32,
    /// Appui à l'avant.
    pub downforce_front: f32,
    /// Appui à l'arrière.
    pub downforce_rear: f32,
}

/// Une surface portante.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AeroSurfaceDesc {
    /// Rang de la référence `NODE` de la surface.
    pub node: u32,
    /// Aire, en m².
    pub area: f32,
    /// Coefficient de portance.
    pub cl: f32,
    /// Coefficient de traînée.
    pub cd: f32,
}

impl AeroSurfaceDesc {
    /// Taille d'une surface, en octets.
    pub const BYTES: usize = 16;
}

/// Nombre maximal de surfaces à incidence d'un véhicule (ADR-214 D4) : ce que le bloc d'état et `SET_SURFACES` portent.
pub const MAX_FOILS: usize = 32;

/// Nombre maximal de points de la table d'un profil (ADR-214 D4).
pub const MAX_FOIL_POINTS: usize = 64;

/// Ce qui braque une surface à incidence (ADR-214 D4), champ `control` de [`FoilDesc`].
pub mod foil_control {
    /// Aucune gouverne : la surface ne se braque pas.
    pub const NONE: u8 = 0;
    /// Le tangage de l'entrée du véhicule (ADR-208), fois le gain.
    pub const PITCH: u8 = 1;
    /// Le roulis de l'entrée du véhicule, fois le gain.
    pub const ROLL: u8 = 2;
    /// Le lacet de l'entrée du véhicule, fois le gain.
    pub const YAW: u8 = 3;
    /// Une source, que Java lit au début du tick et pose par `SET_SURFACES`.
    pub const COMMANDED: u8 = 4;
    /// La plus grande valeur admise.
    pub const LAST: u8 = COMMANDED;
}

/// Le profil et la gouverne d'une surface portante à incidence (ADR-214 D4, `DEFN` 11), au rang de sa surface.
#[derive(Debug, Clone, PartialEq)]
pub struct FoilDesc {
    /// Ce qui la braque, voir [`foil_control`].
    pub control: u8,
    /// Le gain signé de la commande, dans [−1 ; 1] : l'aileron gauche et le droit ont des gains opposés.
    pub gain: f32,
    /// La vitesse de braquage, en rad/s, strictement positive avec une gouverne.
    pub rate: f32,
    /// Le braquage maximal, en rad, dans [0 ; π/2].
    pub max_deflection: f32,
    /// La part du braquage qui décale l'incidence, dans [0 ; 1].
    pub effectiveness: f32,
    /// L'incidence en deçà de laquelle la surface décroche, en rad.
    pub stall_low: f32,
    /// L'incidence au-delà de laquelle elle décroche, en rad.
    pub stall_high: f32,
    /// La table : incidence (rad, strictement croissante dans [−π ; π]), `cl`, `cd` (positif ou nul).
    pub table: Vec<[f32; 3]>,
}

impl FoilDesc {
    /// Taille d'un profil avant sa table, en octets.
    pub const BYTES: usize = 28;

    /// Taille de l'en-tête des profils, en fin de section : leur nombre `u16` et deux octets à zéro.
    pub const HEADER_BYTES: usize = 4;

    /// Vrai si le profil est de forme saine (ADR-214 D4).
    #[must_use]
    pub fn is_sound(&self) -> bool {
        use std::f32::consts::{FRAC_PI_2, PI};
        let controlled = self.control != foil_control::NONE;
        self.control <= foil_control::LAST
            && (2..=MAX_FOIL_POINTS).contains(&self.table.len())
            && self.table.iter().all(|p| {
                p.iter().all(|v| v.is_finite()) && (-PI..=PI).contains(&p[0]) && p[2] >= 0.0
            })
            && self.table.windows(2).all(|p| p[1][0] > p[0][0])
            && self.gain.is_finite()
            && (-1.0..=1.0).contains(&self.gain)
            && self.rate.is_finite()
            && (if controlled {
                self.rate > 0.0
            } else {
                self.rate >= 0.0
            })
            && (0.0..=FRAC_PI_2).contains(&self.max_deflection)
            && (0.0..=1.0).contains(&self.effectiveness)
            && self.stall_low.is_finite()
            && self.stall_high.is_finite()
            && self.stall_low <= self.stall_high
    }
}

/// Nombre maximal d'enveloppes plus légères que l'air d'un véhicule (ADR-214 D7) : ce que le bloc d'état et
/// `SET_ENVELOPES` portent.
pub const MAX_ENVELOPES: usize = 16;

/// Le plus grand volume d'une enveloppe, en m³ (ADR-214 D7, « Bornes ») : au-delà des plus grands dirigeables bâtis.
pub const MAX_ENVELOPE_VOLUME: f32 = 1.0e6;

/// La plus grande densité d'un gaz porteur, en kg/m³, la chauffe la plus forte en K/s, le refroidissement le plus lent
/// en s et la température la plus haute d'une enveloppe en K (ADR-214 D7, comme les bornes de l'air de D3).
pub const MAX_ENVELOPE_VALUE: f32 = 1.0e4;

/// Le gaz d'une enveloppe (ADR-214 D7), champ `kind` de [`EnvelopeDesc`].
pub mod envelope_kind {
    /// Un gaz porteur, de densité fixe (`gas_density`).
    pub const GAS: u8 = 0;
    /// De l'air chaud : `ρ_gaz = ρ_air · T_air / T`, la température suivant la commande du brûleur.
    pub const HOT_AIR: u8 = 1;
}

/// Une enveloppe plus légère que l'air (ADR-214 D7, CAP-63, `DEFN` 11) : poussée `(ρ_air − ρ_gaz) · V · |g|` opposée à
/// la gravité, au node qui la porte.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EnvelopeDesc {
    /// Rang de la référence `NODE` où la poussée s'applique.
    pub node: u32,
    /// Son gaz, voir [`envelope_kind`].
    pub kind: u8,
    /// Son volume, en m³, dans ]0 ; [`MAX_ENVELOPE_VOLUME`]].
    pub volume: f32,
    /// La densité du gaz porteur, en kg/m³, dans [0 ; [`MAX_ENVELOPE_VALUE`]] ; 0 pour l'air chaud.
    pub gas_density: f32,
    /// Air chaud : la chauffe du brûleur à pleine commande, en K/s, dans ]0 ; 10⁴] ; 0 pour un gaz porteur.
    pub heat: f32,
    /// Air chaud : le temps de retour vers la température de l'air, en s, dans ]0 ; 10⁴] ; 0 pour un gaz porteur.
    pub cooling: f32,
    /// Air chaud : la température que le brûleur ne dépasse pas, en K, dans ]0 ; 10⁴] ; 0 pour un gaz porteur.
    pub max_temperature: f32,
}

impl EnvelopeDesc {
    /// Taille d'une enveloppe, en octets.
    pub const BYTES: usize = 28;

    /// Taille de l'en-tête des enveloppes, en fin de section : leur nombre `u16` et deux octets à zéro.
    pub const HEADER_BYTES: usize = 4;

    /// Vrai si l'enveloppe est de forme saine (ADR-214 D7) : chaque grandeur finie et dans ses bornes, celles de l'air
    /// chaud nulles pour un gaz porteur et strictement positives pour l'air chaud, une densité nulle pour l'air chaud.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        let within = |value: f32, max: f32| value.is_finite() && value > 0.0 && value <= max;
        within(self.volume, MAX_ENVELOPE_VOLUME)
            && match self.kind {
                envelope_kind::GAS => {
                    self.gas_density.is_finite()
                        && (0.0..=MAX_ENVELOPE_VALUE).contains(&self.gas_density)
                        && self.heat == 0.0
                        && self.cooling == 0.0
                        && self.max_temperature == 0.0
                }
                envelope_kind::HOT_AIR => {
                    self.gas_density == 0.0
                        && within(self.heat, MAX_ENVELOPE_VALUE)
                        && within(self.cooling, MAX_ENVELOPE_VALUE)
                        && within(self.max_temperature, MAX_ENVELOPE_VALUE)
                }
                _ => false,
            }
    }
}

/// Une enveloppe au dernier sous-pas (ADR-214 D7), dans la section des enveloppes de `SIM_OUT` : une par enveloppe d'un
/// véhicule éveillé qui en déclare, dans l'ordre de sa definition. Les sources `envelope.<n>.temperature` et `.lift`.
///
/// **Disposition figée** : 20 octets, alignement 4 : le handle, le rang, les drapeaux, la température, la poussée.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EnvelopeReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Le rang de l'enveloppe dans `envelopes`.
    pub index: u16,
    /// Voir [`envelope_report_flags`].
    pub flags: u16,
    /// La température de son gaz, en K : celle de l'air chaud, ou celle de l'air autour d'un gaz porteur.
    pub temperature: f32,
    /// Sa poussée, en newtons, positive vers le haut, négative si elle pèse ; nulle dans un fluide.
    pub lift: f32,
}

/// Drapeaux de [`EnvelopeReport`].
pub mod envelope_report_flags {
    /// Son node est dans un fluide : elle ne porte pas dans l'air (la flottaison des cellules s'en charge).
    pub const IN_FLUID: u16 = 1 << 0;
}

impl EnvelopeReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 20;

    /// Taille de l'en-tête de la section dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit l'enveloppe en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.temperature.to_le_bytes());
        out.extend_from_slice(&self.lift.to_le_bytes());
    }

    /// Lit une enveloppe au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16::from_le_bytes([bytes[8], bytes[9]]),
            flags: u16::from_le_bytes([bytes[10], bytes[11]]),
            temperature: f32::from_bits(u32_at(12)),
            lift: f32::from_bits(u32_at(16)),
        })
    }

    /// Écrit la section des enveloppes de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis chacune.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` enveloppes.
    pub fn write_section(envelopes: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(envelopes.len()).expect("au plus u32::MAX enveloppes");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for envelope in envelopes {
            envelope.write_le(out);
        }
    }

    /// Lit la section des enveloppes au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// Le plus de températures d'un véhicule : celle du moteur et celle de chaque propulseur (ADR-214 D6).
pub const MAX_THERMALS: usize = 1 + MAX_THRUSTERS;

/// Le plus de points d'une table thermique (ADR-214 D6).
pub const THERMAL_POINTS: usize = 6;

/// La température qu'une table ou une valeur thermique ne passe pas, en K, et le plus long refroidissement, en s.
pub const MAX_THERMAL_VALUE: f32 = 1.0e4;

/// Ce que porte une température : le moteur du groupe motopropulseur ou un propulseur (ADR-214 D6).
pub mod thermal_target {
    /// `powertrain.engine`.
    pub const ENGINE: u8 = 0;
    /// Un propulseur, au rang de sa definition.
    pub const THRUSTER: u8 = 1;
}

/// Une table de six points au plus `(x, y)`, `x` strictement croissant (ADR-214 D6) : linéaire entre les points, la
/// valeur de l'extrémité au-delà. Sans point, elle ne dit rien.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ThermalTable {
    /// Le nombre de points, au plus [`THERMAL_POINTS`].
    pub count: u8,
    /// Les points, les `count` premiers.
    pub points: [[f32; 2]; THERMAL_POINTS],
}

impl Default for ThermalTable {
    fn default() -> Self {
        Self {
            count: 0,
            points: [[0.0; 2]; THERMAL_POINTS],
        }
    }
}

impl ThermalTable {
    /// Taille d'une table sur la frontière, en octets.
    pub const BYTES: usize = THERMAL_POINTS * 8;

    /// Vrai si la table est saine : au plus six points, finis, `x` dans `[0 ; max_x]` strictement croissant, `y` dans
    /// `[0 ; max_y]`.
    #[must_use]
    pub fn is_sound(&self, max_x: f32, max_y: f32) -> bool {
        let count = usize::from(self.count);
        if count > THERMAL_POINTS {
            return false;
        }
        let points = &self.points[..count];
        points.iter().all(|[x, y]| {
            x.is_finite() && y.is_finite() && (0.0..=max_x).contains(x) && (0.0..=max_y).contains(y)
        }) && points.windows(2).all(|pair| pair[0][0] < pair[1][0])
            && self.points[count..].iter().all(|point| *point == [0.0; 2])
    }

    /// La valeur en `x` : `None` sans point, celle de l'extrémité hors de la table, l'interpolation linéaire entre
    /// deux points. `NaN` rend `None`.
    #[must_use]
    pub fn at(&self, x: f32) -> Option<f32> {
        let count = usize::from(self.count).min(THERMAL_POINTS);
        if count == 0 || x.is_nan() {
            return None;
        }
        let points = &self.points[..count];
        if x <= points[0][0] {
            return Some(points[0][1]);
        }
        for pair in points.windows(2) {
            if x <= pair[1][0] {
                let span = pair[1][0] - pair[0][0];
                return Some(pair[0][1] + (pair[1][1] - pair[0][1]) * ((x - pair[0][0]) / span));
            }
        }
        Some(points[count - 1][1])
    }
}

/// La température d'un moteur ou d'un propulseur (ADR-214 D6, CAP-93, `DEFN` 13) : elle monte avec la charge, revient
/// vers l'air, et module la puissance et le démarrage.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ThermalDesc {
    /// Voir [`thermal_target`].
    pub target: u8,
    /// Le rang du propulseur ; 0 pour le moteur.
    pub rank: u8,
    /// Le temps de retour vers la température de l'air, en s, dans ]0 ; [`MAX_THERMAL_VALUE`]].
    pub cooling: f32,
    /// Ce que chaque m/s de vitesse de l'air ajoute au refroidissement (`cooling` est divisé par `1 + airflow · v`), dans
    /// [0 ; 10].
    pub airflow_cooling: f32,
    /// La chauffe selon la charge (de 0 à 1), en K/s, dans [0 ; 10³] ; sans point, rien ne chauffe.
    pub heat: ThermalTable,
    /// Le facteur de couple ou de poussée selon la température, dans [0 ; 4] ; sans point, 1.
    pub power: ThermalTable,
    /// Le temps du démarreur selon la température, en s, dans [0 ; 120] ; sans point, celui du moteur. Le moteur seul.
    pub crank: ThermalTable,
}

impl ThermalDesc {
    /// Taille d'une température, en octets.
    pub const BYTES: usize = 16 + 3 * ThermalTable::BYTES;

    /// Taille de l'en-tête de la section : leur nombre `u16` et deux octets à zéro.
    pub const HEADER_BYTES: usize = 4;

    /// La plus forte chauffe, en K/s.
    pub const MAX_HEAT: f32 = 1.0e3;

    /// Le plus fort refroidissement par l'air, par m/s.
    pub const MAX_AIRFLOW: f32 = 10.0;

    /// Le plus long démarreur, en s.
    pub const MAX_CRANK: f32 = 120.0;

    /// Vrai si la température est de forme saine.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        (self.target == thermal_target::ENGINE && self.rank == 0
            || self.target == thermal_target::THRUSTER && usize::from(self.rank) < MAX_THRUSTERS)
            && self.cooling.is_finite()
            && self.cooling > 0.0
            && self.cooling <= MAX_THERMAL_VALUE
            && self.airflow_cooling.is_finite()
            && (0.0..=Self::MAX_AIRFLOW).contains(&self.airflow_cooling)
            && self.heat.is_sound(1.0, Self::MAX_HEAT)
            && self.power.is_sound(MAX_THERMAL_VALUE, 4.0)
            && self.crank.is_sound(MAX_THERMAL_VALUE, Self::MAX_CRANK)
            && (self.target == thermal_target::ENGINE || self.crank.count == 0)
    }

    /// Le rang de la température dans les `MAX_THERMALS` du véhicule : 0 le moteur, `1 + rang` un propulseur.
    #[must_use]
    pub fn slot(&self) -> usize {
        if self.target == thermal_target::ENGINE {
            0
        } else {
            1 + usize::from(self.rank)
        }
    }
}

/// Une température au dernier sous-pas (ADR-214 D6), dans la section des températures de `SIM_OUT` : une par
/// température déclarée d'un véhicule éveillé, dans l'ordre de sa definition. Les sources `engine.temperature` et
/// `thruster.<n>.temperature`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ThermalReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// Le rang de la température (0 le moteur, `1 + rang` un propulseur), voir [`ThermalDesc::slot`].
    pub index: u16,
    /// Réservé, à zéro.
    pub flags: u16,
    /// Sa température, en K.
    pub temperature: f32,
    /// Le facteur de puissance que la table `power` donne à cette température ; 1 sans table.
    pub power: f32,
}

impl ThermalReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 20;

    /// Taille de l'en-tête de la section dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit la température en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.index.to_le_bytes());
        out.extend_from_slice(&self.flags.to_le_bytes());
        out.extend_from_slice(&self.temperature.to_le_bytes());
        out.extend_from_slice(&self.power.to_le_bytes());
    }

    /// Lit une température au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            index: u16::from_le_bytes([bytes[8], bytes[9]]),
            flags: u16::from_le_bytes([bytes[10], bytes[11]]),
            temperature: f32::from_bits(u32_at(12)),
            power: f32::from_bits(u32_at(16)),
        })
    }

    /// Écrit la section des températures de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis chacune.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` températures.
    pub fn write_section(reports: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(reports.len()).expect("au plus u32::MAX températures");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for report in reports {
            report.write_le(out);
        }
    }

    /// Lit la section des températures au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// Le sillage qu'une assembly qui traîne laisse derrière son corps racine (ADR-214 D8, CAP-90) : un cylindre le long de sa
/// vitesse relative à l'air, dont la réduction décroît avec la distance, et qui réduit la traînée d'un corps qui s'y trouve.
///
/// Une longueur ou un rayon à zéro se tire de l'emprise du corps racine, au natif ([`WakeDesc::DEFAULT_REDUCTION`] pour la
/// réduction quand la definition n'en dit rien). Sans sillage déclaré, un véhicule qui traîne en laisse un, de ces valeurs.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WakeDesc {
    /// La longueur du sillage, en blocs, dans [0 ; [`WakeDesc::MAX_LENGTH`]] ; 0 : tirée de l'emprise.
    pub length: f32,
    /// Son rayon, en blocs, dans [0 ; [`WakeDesc::MAX_RADIUS`]] ; 0 : tiré de l'emprise.
    pub radius: f32,
    /// La réduction de traînée qu'il impose à son départ, dans [0 ; 1] ; 0 le coupe.
    pub reduction: f32,
    /// La part de cette réduction que subit l'appui d'un corps qui s'y trouve, dans [0 ; 1] ; 0 : l'appui n'en dépend pas.
    pub downforce: f32,
}

impl WakeDesc {
    /// Taille d'un sillage dans la section véhicule, en octets.
    pub const BYTES: usize = 16;

    /// Taille de l'en-tête de la section : leur nombre `u16` et deux octets à zéro.
    pub const HEADER_BYTES: usize = 4;

    /// La plus longue portée d'un sillage, en blocs.
    pub const MAX_LENGTH: f32 = 64.0;

    /// Son plus grand rayon, en blocs.
    pub const MAX_RADIUS: f32 = 16.0;

    /// La réduction d'un sillage dont la definition ne dit rien : une valeur de départ, non mesurée en vol.
    pub const DEFAULT_REDUCTION: f32 = 0.3;

    /// Vrai si chaque nombre est fini et dans ses bornes.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        let within = |value: f32, max: f32| value.is_finite() && (0.0..=max).contains(&value);
        within(self.length, Self::MAX_LENGTH)
            && within(self.radius, Self::MAX_RADIUS)
            && within(self.reduction, 1.0)
            && within(self.downforce, 1.0)
    }
}

/// La réduction de traînée qu'un corps subit dans le sillage d'autres (ADR-214 D8) : la source `body.wake`.
///
/// 16 octets dans `SIM_OUT` (schéma 22) : l'assembly, la réduction de 0 à 1, 4 octets à zéro ; un rapport par véhicule
/// éveillé dont la réduction a changé depuis le dernier rapporté.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WakeReport {
    /// L'assembly du véhicule.
    pub handle: super::handle::Handle,
    /// La réduction subie, de 0 (hors de tout sillage) à 1.
    pub reduction: f32,
}

impl WakeReport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;

    /// Taille de l'en-tête de la section dans `SIM_OUT` : leur nombre et 4 octets réservés.
    pub const SECTION_HEADER_BYTES: usize = 8;

    /// Écrit le rapport en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.reduction.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
    }

    /// Lit un rapport au début de `bytes` ; `None` s'il en manque.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self {
            handle: super::handle::Handle::new(u32_at(0), u32_at(4)),
            reduction: f32::from_bits(u32_at(8)),
        })
    }

    /// Écrit la section de `SIM_OUT` à la fin de `out` : leur nombre, 4 octets réservés, puis chacun.
    ///
    /// # Panics
    ///
    /// Au-delà de `u32::MAX` rapports.
    pub fn write_section(reports: &[Self], out: &mut Vec<u8>) {
        let count = u32::try_from(reports.len()).expect("au plus u32::MAX rapports");
        out.extend_from_slice(&count.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        for report in reports {
            report.write_le(out);
        }
    }

    /// Lit la section au début de `bytes` ; `None` si elle est tronquée.
    #[must_use]
    pub fn read_section(bytes: &[u8]) -> Option<Vec<Self>> {
        let count = u32::from_le_bytes(bytes.get(..4)?.try_into().expect("borne")) as usize;
        let records = bytes.get(Self::SECTION_HEADER_BYTES..)?;
        (0..count)
            .map(|rank| Self::read_le(records.get(rank.checked_mul(Self::BYTES)?..)?))
            .collect()
    }
}

/// Le prolongateur d'autonomie (ADR-182 D4) : le moteur à combustion, découplé des roues, charge une réserve entre deux
/// seuils.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct GeneratorDesc {
    /// La réserve qu'il charge, en kWh.
    pub store: u8,
    /// Sa puissance électrique, en kW, au plus ce que le moteur donne.
    pub power_kw: f32,
    /// Part de la puissance mécanique rendue en électricité, dans ]0, 1].
    pub efficiency: f32,
    /// Il démarre quand la réserve passe sous cette part de sa capacité…
    pub start_below: f32,
    /// … et s'arrête quand elle atteint celle-ci.
    pub stop_above: f32,
}

/// Ce qui mène un propulseur (ADR-204 D2), champ `drive` de [`ThrusterDesc`].
pub mod thruster_drive {
    /// Une tuyère, un propulseur sans arbre : sa poussée suit sa commande.
    pub const DIRECT: u8 = 0;
    /// Un ventilateur, une hélice à pas fixe : une charge sur l'arbre de sortie du groupe motopropulseur.
    pub const SHAFT: u8 = 1;
    /// Le dernier entraînement connu.
    pub const LAST: u8 = SHAFT;
}

/// Drapeaux de [`ThrusterDesc`].
pub mod thruster_flags {
    /// Sa commande vient de Java, par `SET_THRUSTERS` : la definition la lie à une source (`command`). Sans lui, le natif
    /// la tire de l'entrée du conducteur : `throttle − brake` pour un propulseur direct, un pas de 1 pour un propulseur
    /// mené par l'arbre (ADR-204 D2).
    pub const COMMANDED: u16 = 1 << 0;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = COMMANDED;
}

/// Un propulseur (ADR-204 D2, D3) : une poussée au node qui le porte, le long de son axe.
#[derive(Debug, Clone, PartialEq)]
pub struct ThrusterDesc {
    /// Rang de la référence `NODE` du node où il pousse.
    pub node: u32,
    /// Voir [`thruster_drive`].
    pub drive: u8,
    /// Le rang de la réserve qu'il brûle, ou [`NO_STORE`] ; seulement pour un propulseur direct.
    pub store: u8,
    /// Voir [`thruster_flags`].
    pub flags: u16,
    /// Le sens de sa poussée, dans le repère de son node ; de norme au moins [`ThrusterDesc::MIN_AXIS`]. Le natif le
    /// norme au montage.
    pub axis: [f32; 3],
    /// Sa poussée à pleine commande, en newtons, dans ]0, [`ThrusterDesc::MAX_THRUST`]].
    pub max_thrust: f32,
    /// La part de `max_thrust` qu'il donne en poussée inverse, dans [0, 1].
    pub reverse: f32,
    /// La constante de temps de sa réponse, en secondes, dans [0, [`ThrusterDesc::MAX_RESPONSE`]] ; 0 : immédiate.
    pub response: f32,
    /// Le couple qu'il prend à l'arbre à son régime d'arbre, en N·m ; 0 pour un propulseur direct.
    pub max_torque: f32,
    /// Le régime de l'arbre de sortie où il donne `max_thrust` et prend `max_torque`, en tr/min ; 0 pour un direct.
    pub shaft_rpm: f32,
    /// Sa consommation : charge dans [0, 1] strictement croissante, unités de sa réserve par heure. Vide sans réserve.
    pub consumption: Vec<[f32; 2]>,
}

impl ThrusterDesc {
    /// Taille de l'enregistrement, sa consommation non comprise.
    pub const BYTES: usize = 48;
    /// Au plus ce nombre de points de consommation.
    pub const MAX_POINTS: usize = 64;
    /// La plus grande poussée, en newtons.
    pub const MAX_THRUST: f32 = 1.0e7;
    /// La plus longue réponse, en secondes.
    pub const MAX_RESPONSE: f32 = 10.0;
    /// Le plus grand couple d'arbre, en N·m.
    pub const MAX_TORQUE: f32 = 1.0e6;
    /// Le plus haut régime d'arbre, en tr/min.
    pub const MAX_SHAFT_RPM: f32 = 1.0e5;
    /// La plus petite norme d'axe admise.
    pub const MIN_AXIS: f32 = 1.0e-3;
}

/// Ce que fait l'équilibre d'un véhicule sans conducteur, à l'arrêt (ADR-215 D5), champ `parked` de [`BalanceDesc`].
pub mod balance_parked {
    /// Sur sa béquille : tenu droit sous `rest_speed`. Le défaut.
    pub const UPRIGHT: u8 = 0;
    /// Lâché : sans conducteur, aucun couple.
    pub const FREE: u8 = 1;
    /// La dernière valeur connue.
    pub const LAST: u8 = FREE;
}

/// L'équilibre déclaré d'un véhicule (ADR-215 D1) : un couple borné en roulis sur le corps racine, qui tient le véhicule à
/// l'inclinaison que son virage demande. Sans lui, rien ne tient un véhicule debout.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BalanceDesc {
    /// L'inclinaison de consigne la plus forte, en radians.
    pub max_lean: f32,
    /// Au-delà de cette inclinaison, en radians, l'équilibre lâche : le véhicule est tombé. Plus grande que `max_lean`.
    pub fall_angle: f32,
    /// La pulsation de la correction, en rad/s.
    pub response: f32,
    /// Son taux d'amortissement.
    pub damping: f32,
    /// Le couple le plus fort, en N·m.
    pub max_torque: f32,
    /// En dessous de cette vitesse, en m/s, le véhicule est à l'arrêt.
    pub rest_speed: f32,
    /// Sans conducteur à l'arrêt, voir [`balance_parked`].
    pub parked: u8,
    /// Le couple du poids du pilote mené par l'entrée `pitch`, en N·m, positif nez levé (D6).
    pub rider_pitch_torque: f32,
    /// Le facteur du couple, dans [0, 1] : 1 depuis la definition, un paramètre de l'instance le règle (D7). À 0, un
    /// contrôleur remplace l'équilibre.
    pub assist: f32,
}

impl BalanceDesc {
    /// Taille de l'enregistrement en fin de section (ADR-215, `DEFN` 9) : sept `f32`, `parked`, 3 octets à zéro.
    pub const BYTES: usize = 32;
    /// La plus forte inclinaison de consigne, en radians.
    pub const MAX_LEAN: f32 = 1.4;
    /// Le plus grand angle de chute, en radians : π/2, couché.
    pub const MAX_FALL_ANGLE: f32 = std::f32::consts::FRAC_PI_2;
    /// La plus haute pulsation, en rad/s.
    pub const MAX_RESPONSE: f32 = 100.0;
    /// Le plus fort taux d'amortissement.
    pub const MAX_DAMPING: f32 = 10.0;
    /// Le plus fort couple, en N·m, de la correction comme du pilote.
    pub const MAX_TORQUE: f32 = 1.0e6;
    /// La plus haute vitesse « à l'arrêt », en m/s.
    pub const MAX_REST_SPEED: f32 = 50.0;

    /// La description est cohérente : chaque champ fini, dans ses bornes, `fall_angle` au-delà de `max_lean`.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        let within =
            |value: f32, low: f32, high: f32| value.is_finite() && value >= low && value <= high;
        within(self.max_lean, 0.0, Self::MAX_LEAN)
            && self.max_lean > 0.0
            && within(self.fall_angle, 0.0, Self::MAX_FALL_ANGLE)
            && self.fall_angle > self.max_lean
            && within(self.response, 0.0, Self::MAX_RESPONSE)
            && self.response > 0.0
            && within(self.damping, 0.0, Self::MAX_DAMPING)
            && within(self.max_torque, 0.0, Self::MAX_TORQUE)
            && within(self.rest_speed, 0.0, Self::MAX_REST_SPEED)
            && self.parked <= balance_parked::LAST
            && within(self.rider_pitch_torque, 0.0, Self::MAX_TORQUE)
            && within(self.assist, 0.0, 1.0)
    }
}

/// La retenue d'un bogie (ADR-218 D5), champ `retention` de [`RailBogieDesc`].
pub mod rail_retention {
    /// Roues dessus, dessous et de côté : le grand huit et ses inversions.
    pub const CAPTIVE: u8 = 0;
    /// La voie porte mais ne tire pas : le train, qui décolle et déraille.
    pub const GRAVITY: u8 = 1;
    /// La dernière valeur connue.
    pub const LAST: u8 = GRAVITY;
}

/// Ce qu'un bout de voie ouverte fait d'un essieu (ADR-218 D5), champ `end` de [`RailBogieDesc`].
pub mod rail_end {
    /// Un heurtoir : l'essieu s'arrête au bout.
    pub const BUFFER: u8 = 0;
    /// L'essieu sort, le bogie déraille.
    pub const OPEN: u8 = 1;
    /// La dernière valeur connue.
    pub const LAST: u8 = OPEN;
}

/// Un bogie déclaré (ADR-218 D3) : son node, ses essieux sur l'avant du node, sa hauteur au-dessus du rail, sa retenue.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RailBogieDesc {
    /// Le node du bogie, rang d'une référence `NODE`.
    pub node: u32,
    /// Le nombre d'essieux, de 1 à [`RailDesc::MAX_AXLES`].
    pub axle_count: u8,
    /// La retenue, voir [`rail_retention`].
    pub retention: u8,
    /// Le bout de voie ouverte, voir [`rail_end`].
    pub end: u8,
    /// Il est moteur : la traction du véhicule ([`TractionDesc`]) pousse chacun de ses essieux (ADR-218 D6, tranche 4).
    pub driven: bool,
    /// La position de chaque essieu sur l'avant (−Z) du node, en blocs ; au-delà de `axle_count`, zéro.
    pub axles: [f32; 4],
    /// La hauteur du node au-dessus du rail, en blocs.
    pub height: f32,
    /// `captive` : l'effort d'un essieu, en newtons, qui arrache le bogie ; 0 : jamais.
    pub break_force: f32,
    /// `gravity` : le rapport de l'effort latéral à la charge au-delà duquel il déraille.
    pub derail_ratio: f32,
    /// `gravity` : la hauteur, en blocs, dont un essieu se soulève avant de dérailler.
    pub flange: f32,
}

/// Ce que font les rails motorisés de Minecraft à un véhicule qui le déclare (ADR-218 D6, Q2).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PoweredRailDesc {
    /// Alimenté : la vitesse, en m/s, vers laquelle il pousse le bogie dans son sens de marche.
    pub on_speed: f32,
    /// Alimenté : la force la plus forte, en newtons, par essieu.
    pub on_force: f32,
    /// Éteint : la force de freinage la plus forte, en newtons, par essieu.
    pub off_force: f32,
}

/// La traction d'un véhicule sur rails (ADR-218 D6, tranche 4) : ce que ses bogies `driven` donnent à chacun de leurs
/// essieux, sous l'accélérateur et le frein du conducteur.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TractionDesc {
    /// La force la plus forte d'un essieu moteur, en newtons, accélérateur à fond.
    pub force: f32,
    /// La vitesse, en m/s, que l'accélérateur à fond vise en marche avant ; l'accélérateur en vise la fraction.
    pub max_speed: f32,
    /// La vitesse, en m/s, que l'accélérateur à fond vise en marche arrière.
    pub reverse_speed: f32,
    /// La force de freinage d'un essieu moteur, en newtons, pédale ou frein à main à fond.
    pub brake_force: f32,
    /// La force qui tient un essieu moteur à l'arrêt quand personne ne conduit, en newtons ; 0 : la rame roule libre.
    pub hold_force: f32,
}

/// Les rails d'un véhicule (ADR-218 D3, D6) : ses bogies, et ce que lui font les rails motorisés.
#[derive(Debug, Clone, PartialEq)]
pub struct RailDesc {
    /// Les bogies, dans l'ordre de la definition, au plus [`RailDesc::MAX_BOGIES`].
    pub bogies: Vec<RailBogieDesc>,
    /// Les rails motorisés, s'il les déclare ; sans, ils sont sans effet sur lui.
    pub powered: Option<PoweredRailDesc>,
    /// La traction de ses bogies `driven` ; sans, aucun n'est moteur.
    pub traction: Option<TractionDesc>,
}

impl RailDesc {
    /// Le plus de bogies d'un véhicule (ADR-218 D3).
    pub const MAX_BOGIES: usize = 32;
    /// Le plus d'essieux d'un bogie.
    pub const MAX_AXLES: usize = 4;
    /// La plus grande distance d'un essieu au node, et la plus grande hauteur, en blocs.
    pub const MAX_REACH: f32 = 64.0;
    /// La plus forte force, en newtons, d'un essieu.
    pub const MAX_FORCE: f32 = 1.0e7;
    /// La plus haute vitesse des rails motorisés, en m/s.
    pub const MAX_SPEED: f32 = 100.0;
    /// Le plus grand rapport de déraillement.
    pub const MAX_DERAIL_RATIO: f32 = 10.0;
    /// L'en-tête de l'enregistrement, en fin de section (`DEFN` 10) : bogies u8, drapeaux u8, 2 octets à zéro.
    pub const HEADER_BYTES: usize = 4;
    /// Les rails motorisés : trois `f32`, 4 octets à zéro.
    pub const POWERED_BYTES: usize = 16;
    /// La traction : cinq `f32`, 4 octets à zéro.
    pub const TRACTION_BYTES: usize = 24;
    /// Un bogie : node u32, essieux u8, retenue u8, bout u8, drapeaux u8 (bit 0 : moteur), quatre positions, hauteur,
    /// effort de rupture, rapport de déraillement, boudin en `f32`.
    pub const BOGIE_BYTES: usize = 40;
    /// Drapeau de l'en-tête : les rails motorisés suivent.
    pub const POWERED: u8 = 1;
    /// Drapeau de l'en-tête : la traction suit les rails motorisés.
    pub const TRACTION: u8 = 2;
    /// Drapeau d'un bogie : il est moteur.
    pub const DRIVEN: u8 = 1;
}

impl RailBogieDesc {
    /// La description est cohérente : essieux en nombre, finis et dans leur portée, codes connus, réglages dans leurs
    /// bornes.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        let within =
            |value: f32, low: f32, high: f32| value.is_finite() && value >= low && value <= high;
        let count = usize::from(self.axle_count);
        (1..=RailDesc::MAX_AXLES).contains(&count)
            && self.axles[..count]
                .iter()
                .all(|a| within(*a, -RailDesc::MAX_REACH, RailDesc::MAX_REACH))
            && self.axles[count..].iter().all(|a| *a == 0.0)
            && self.retention <= rail_retention::LAST
            && self.end <= rail_end::LAST
            && within(self.height, 0.0, RailDesc::MAX_REACH)
            && within(self.break_force, 0.0, RailDesc::MAX_FORCE)
            && within(self.derail_ratio, 0.0, RailDesc::MAX_DERAIL_RATIO)
            && within(self.flange, 0.0, RailDesc::MAX_REACH)
            && (self.retention == rail_retention::CAPTIVE
                || (self.derail_ratio > 0.0 && self.flange > 0.0))
    }
}

impl TractionDesc {
    /// Les cinq valeurs sont finies et dans leurs bornes ; la force et la vitesse avant sont strictement positives.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        let within =
            |value: f32, low: f32, high: f32| value.is_finite() && value >= low && value <= high;
        within(self.force, f32::MIN_POSITIVE, RailDesc::MAX_FORCE)
            && within(self.max_speed, f32::MIN_POSITIVE, RailDesc::MAX_SPEED)
            && within(self.reverse_speed, 0.0, RailDesc::MAX_SPEED)
            && within(self.brake_force, 0.0, RailDesc::MAX_FORCE)
            && within(self.hold_force, 0.0, RailDesc::MAX_FORCE)
    }
}

impl PoweredRailDesc {
    /// Les trois valeurs sont finies et dans leurs bornes.
    #[must_use]
    pub fn is_sound(&self) -> bool {
        let within =
            |value: f32, low: f32, high: f32| value.is_finite() && value >= low && value <= high;
        within(self.on_speed, 0.0, RailDesc::MAX_SPEED)
            && within(self.on_force, 0.0, RailDesc::MAX_FORCE)
            && within(self.off_force, 0.0, RailDesc::MAX_FORCE)
    }
}

/// Le plus de pattes d'un véhicule (ADR-219 D1).
pub const MAX_LEGS: usize = 32;
/// Le plus de segments d'une patte, de la hanche au pied (ADR-219 D1).
pub const MAX_LEG_SEGMENTS: usize = 8;
/// Le plus d'allures d'un véhicule (ADR-219 D1).
pub const MAX_GAITS: usize = 8;

/// Une patte déclarée (ADR-219 D1).
#[derive(Debug, Clone, PartialEq)]
pub struct LegDesc {
    /// Sa chaîne de nodes, de la hanche au pied : des rangs de références `NODE` (2 à 9). Vide pour une patte montée
    /// directement (`ax-physics`, essais).
    pub nodes: Vec<u32>,
    /// Le côté où plie le genou, au repère du corps qui la porte.
    pub bend: [f32; 3],
    /// Le point neutre du pied relatif au sol sous la hanche, `[x, z]` au repère du véhicule (−Z avant).
    pub stance: [f32; 2],
    /// La plus grande hauteur, en mètres, qu'un pas monte ou descend.
    pub step_height: f32,
}

/// Une allure (ADR-219 D1, D3).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct GaitDesc {
    /// La vitesse la plus forte de l'allure, en m/s : au-delà, l'allure suivante.
    pub max_speed: f32,
    /// La durée d'un cycle, en secondes.
    pub period: f32,
    /// La fraction du cycle où une patte est en appui, dans [0, 1].
    pub duty: f32,
    /// La hauteur de l'arc d'un pied en vol, en mètres.
    pub lift: f32,
    /// Le décalage de phase de chaque patte, à son rang, dans [0, 1).
    pub phase: [f32; MAX_LEGS],
}

/// Les pattes d'un véhicule (ADR-219 D1 à D3) : un soutien au pied, relatif à la masse (R-1060).
#[derive(Debug, Clone, PartialEq)]
pub struct LegsDesc {
    /// Les pattes, au plus [`MAX_LEGS`].
    pub legs: Vec<LegDesc>,
    /// Les allures, au plus [`MAX_GAITS`].
    pub gaits: Vec<GaitDesc>,
    /// La raideur du soutien, par kilogramme porté, en 1/s².
    pub support_stiffness: f32,
    /// Son amortissement, par kilogramme porté, en 1/s.
    pub support_damping: f32,
    /// Le lacet le plus rapide que la direction commande, en rad/s.
    pub max_turn_rate: f32,
    /// `edge: walk` (Q3) : un pas au-dessus du vide est fait au lieu d'être refusé.
    pub edge_walk: bool,
    /// L'équilibre d'appui (D4), s'il est déclaré.
    pub balance: Option<LegsBalance>,
    /// `legs.attitude: "slope"` (D4) : le haut du corps suit le plan que ses pieds posés dessinent, au lieu de rester à
    /// la verticale (`level`, par défaut).
    pub slope_attitude: bool,
    /// `legs.get_up` (D4) : un marcheur tombé se relève de lui-même, sous la bride du couple de son équilibre.
    pub get_up: bool,
    /// La course de `legs.command.height` en mètres : à 1, la hanche se tient `height_range` plus haut que son repos ; à
    /// −1, d'autant plus bas. Zéro : le corps garde sa hauteur.
    pub height_range: f32,
    /// Le rang de la réserve que la marche vide (D9), ou [`NO_STORE`] : un marcheur sans réserve n'en dépend pas.
    pub store: u8,
    /// La plus forte force qu'un pied exerce, soutien et poussée, en newtons ; 0 : aucune borne (`legs.max_force`).
    pub max_force: f32,
    /// Le facteur de la vitesse voulue, 1 à la fiche (`legs.speed_scale`).
    pub speed_scale: f32,
    /// La consommation de la marche : charge de l'effort dans [0, 1] strictement croissante, unités de la réserve par
    /// heure ; vide sans réserve.
    pub consumption: Vec<[f32; 2]>,
}

/// L'équilibre d'un marcheur (ADR-219 D4) : un couple borné qui ramène son haut vers la verticale.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LegsBalance {
    /// La pulsation, en rad/s.
    pub response: f32,
    /// Le taux d'amortissement.
    pub damping: f32,
    /// Le plus fort couple, en N·m.
    pub max_torque: f32,
    /// Au-delà de cette inclinaison, en radians, il est tombé.
    pub fall_angle: f32,
    /// Le facteur du couple, dans [0, 1] : 1 depuis la definition.
    pub assist: f32,
}

impl LegsDesc {
    /// Octets de l'en-tête de l'enregistrement en fin de section (`DEFN` 10, 48 depuis la tranche 6).
    pub const HEADER_BYTES: usize = 48;

    /// Au plus ce nombre de points de consommation.
    pub const MAX_CONSUMPTION_POINTS: usize = 64;

    fn write_le(&self, out: &mut Vec<u8>) {
        let count = |n: usize| u16::try_from(n).unwrap_or(u16::MAX);
        out.extend_from_slice(&count(self.legs.len()).to_le_bytes());
        out.extend_from_slice(&count(self.gaits.len()).to_le_bytes());
        let flags = u16::from(self.edge_walk)
            | u16::from(self.balance.is_some()) << 1
            | u16::from(self.slope_attitude) << 2
            | u16::from(self.get_up) << 3
            | u16::from(self.store != NO_STORE) << 4;
        out.extend_from_slice(&flags.to_le_bytes());
        out.push(self.store);
        out.push(u8::try_from(self.consumption.len()).unwrap_or(u8::MAX));
        let b = self.balance.unwrap_or(LegsBalance {
            response: 0.0,
            damping: 0.0,
            max_torque: 0.0,
            fall_angle: 0.0,
            assist: 1.0,
        });
        for value in [
            self.support_stiffness,
            self.support_damping,
            self.max_turn_rate,
            b.response,
            b.damping,
            b.max_torque,
            b.fall_angle,
            self.height_range,
            self.max_force,
            self.speed_scale,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for point in &self.consumption {
            out.extend_from_slice(&point[0].to_le_bytes());
            out.extend_from_slice(&point[1].to_le_bytes());
        }
        for leg in &self.legs {
            out.extend_from_slice(&count(leg.nodes.len()).to_le_bytes());
            out.extend_from_slice(&[0u8; 2]);
            for value in [
                leg.bend[0],
                leg.bend[1],
                leg.bend[2],
                leg.stance[0],
                leg.stance[1],
                leg.step_height,
            ] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            for node in &leg.nodes {
                out.extend_from_slice(&node.to_le_bytes());
            }
        }
        for gait in &self.gaits {
            for value in [gait.max_speed, gait.period, gait.duty, gait.lift] {
                out.extend_from_slice(&value.to_le_bytes());
            }
            for phase in &gait.phase[..self.legs.len().min(MAX_LEGS)] {
                out.extend_from_slice(&phase.to_le_bytes());
            }
        }
    }

    /// Lit l'enregistrement et le juge (ADR-219 D1) : bornes de R-1107, nombres finis, nodes du modèle.
    fn read_le(c: &mut Cursor<'_>, is_node: &impl Fn(u32) -> bool) -> Result<Self, DefnError> {
        let field = DefnError::Field("legs");
        let legs = usize::from(c.u16()?);
        let gaits = usize::from(c.u16()?);
        let flags = c.u16()?;
        let store = c.u8()?;
        let points = usize::from(c.u8()?);
        if legs == 0 || legs > MAX_LEGS || gaits > MAX_GAITS || flags > 31 {
            return Err(field);
        }
        // Une réserve, ou aucune : le drapeau et le rang disent la même chose, et la consommation va avec.
        if (flags & 16 != 0) != (store != NO_STORE)
            || (store == NO_STORE) != (points == 0)
            || points > Self::MAX_CONSUMPTION_POINTS
        {
            return Err(DefnError::Field("legs.energy"));
        }
        let mut f = [0.0f32; 10];
        for value in &mut f {
            *value = c.f32("legs")?;
        }
        let within = |v: f32, low: f32, high: f32| v.is_finite() && v >= low && v <= high;
        if !(within(f[0], 0.0, 1000.0)
            && f[0] > 0.0
            && within(f[1], 0.0, 1000.0)
            && within(f[2], 0.0, 20.0))
        {
            return Err(DefnError::Field("legs.support"));
        }
        if !within(f[7], 0.0, 10.0) {
            return Err(DefnError::Field("legs.height_range"));
        }
        if !(within(f[8], 0.0, 1.0e9) && within(f[9], 0.0, 100.0) && f[9] > 0.0) {
            return Err(DefnError::Field("legs.parameters"));
        }
        let mut consumption: Vec<[f32; 2]> = Vec::with_capacity(points);
        for _ in 0..points {
            let point = [c.f32("legs.energy")?, c.f32("legs.energy")?];
            if !(within(point[0], 0.0, 1.0)
                && within(point[1], 0.0, 1.0e6)
                && consumption.last().is_none_or(|last| point[0] > last[0]))
            {
                return Err(DefnError::Field("legs.energy"));
            }
            consumption.push(point);
        }
        let balance = if flags & 2 != 0 {
            if !(within(f[3], 0.0, 100.0)
                && f[3] > 0.0
                && within(f[4], 0.0, 10.0)
                && within(f[5], 0.0, 1.0e6)
                && within(f[6], 0.0, std::f32::consts::FRAC_PI_2)
                && f[6] > 0.0)
            {
                return Err(DefnError::Field("legs.balance"));
            }
            Some(LegsBalance {
                response: f[3],
                damping: f[4],
                max_torque: f[5],
                fall_angle: f[6],
                assist: 1.0,
            })
        } else {
            None
        };
        let mut list = Vec::with_capacity(legs);
        for _ in 0..legs {
            let nodes = usize::from(c.u16()?);
            if c.u16()? != 0 || !(2..=MAX_LEG_SEGMENTS + 1).contains(&nodes) {
                return Err(DefnError::Field("legs.list.chain"));
            }
            let mut v = [0.0f32; 6];
            for value in &mut v {
                *value = c.f32("legs.list")?;
            }
            if !(within(v[5], 0.0, 1.0e3) && v[5] > 0.0 && v[..5].iter().all(|x| x.is_finite()))
                || v[..3].iter().all(|x| *x == 0.0)
            {
                return Err(DefnError::Field("legs.list"));
            }
            let mut chain = Vec::with_capacity(nodes);
            for _ in 0..nodes {
                let node = c.u32()?;
                if !is_node(node) {
                    return Err(DefnError::Field("legs.list.chain"));
                }
                chain.push(node);
            }
            list.push(LegDesc {
                nodes: chain,
                bend: [v[0], v[1], v[2]],
                stance: [v[3], v[4]],
                step_height: v[5],
            });
        }
        let mut gait_list = Vec::with_capacity(gaits);
        for _ in 0..gaits {
            let mut g = [0.0f32; 4];
            for value in &mut g {
                *value = c.f32("legs.gaits")?;
            }
            let mut phase = [0.0f32; MAX_LEGS];
            for value in phase.iter_mut().take(legs) {
                *value = c.f32("legs.gaits.phase")?;
                if !(value.is_finite() && *value >= 0.0 && *value < 1.0) {
                    return Err(DefnError::Field("legs.gaits.phase"));
                }
            }
            if !(within(g[0], 0.0, 100.0)
                && within(g[1], 0.0, 60.0)
                && g[1] > 0.0
                && within(g[2], 0.0, 1.0)
                && within(g[3], 0.0, 1.0e3))
            {
                return Err(DefnError::Field("legs.gaits"));
            }
            gait_list.push(GaitDesc {
                max_speed: g[0],
                period: g[1],
                duty: g[2],
                lift: g[3],
                phase,
            });
        }
        Ok(Self {
            legs: list,
            gaits: gait_list,
            support_stiffness: f[0],
            support_damping: f[1],
            max_turn_rate: f[2],
            edge_walk: flags & 1 != 0,
            balance,
            slope_attitude: flags & 4 != 0,
            get_up: flags & 8 != 0,
            height_range: f[7],
            max_force: f[8],
            speed_scale: f[9],
            store,
            consumption,
        })
    }
}

/// La section véhicule d'un `DEFN`.
#[derive(Debug, Clone, PartialEq)]
pub struct VehicleDesc {
    /// Drapeaux, voir [`vehicle_flags`].
    pub flags: u16,
    /// Moteur.
    pub engine: EngineDesc,
    /// Transmission.
    pub transmission: TransmissionDesc,
    /// Différentiel.
    pub differential: DifferentialDesc,
    /// Direction.
    pub steering: SteeringDesc,
    /// Freins.
    pub brakes: BrakesDesc,
    /// Aérodynamique.
    pub aero: AeroDesc,
    /// Antipatinage et contrôle de stabilité.
    pub assists: AssistDesc,
    /// Les roues, dans l'ordre de la definition.
    pub wheels: Vec<WheelDesc>,
    /// La courbe de couple : régime, couple.
    pub torque_curve: Vec<[f32; 2]>,
    /// Les rapports, dans l'ordre de la definition.
    pub gears: Vec<f32>,
    /// Les surfaces portantes.
    pub surfaces: Vec<AeroSurfaceDesc>,
    /// L'énergie (ADR-176 D3).
    pub energy: EnergyDesc,
    /// Les moteurs électriques, au plus [`MAX_MOTORS`] (ADR-182 D3).
    pub motors: Vec<MotorDesc>,
    /// Le prolongateur d'autonomie, s'il y en a un (ADR-182 D4).
    pub generator: Option<GeneratorDesc>,
    /// Les propulseurs, au plus [`MAX_THRUSTERS`], dans l'ordre de la definition (ADR-204 D2).
    pub thrusters: Vec<ThrusterDesc>,
    /// L'équilibre, s'il est déclaré (ADR-215 D1).
    pub balance: Option<BalanceDesc>,
    /// Les rails, s'il en déclare (ADR-218 D3) : ses bogies et les rails motorisés.
    pub rail: Option<RailDesc>,
    /// Les pattes, si elles sont déclarées (ADR-219 D1).
    pub legs: Option<LegsDesc>,
    /// Le profil de chaque surface portante, au rang de sa surface (ADR-214 D4, schéma 18) : vide, toutes suivent la
    /// loi des schémas 1 à 17 ; sinon une par surface, au plus [`MAX_FOILS`].
    pub foils: Vec<FoilDesc>,
    /// Les enveloppes plus légères que l'air, au plus [`MAX_ENVELOPES`], dans l'ordre de la definition (ADR-214 D7).
    pub envelopes: Vec<EnvelopeDesc>,
    /// Les températures du moteur et des propulseurs, au plus [`MAX_THERMALS`], le moteur d'abord puis les propulseurs
    /// par rang, chacune une fois (ADR-214 D6).
    pub thermals: Vec<ThermalDesc>,
    /// Le sillage que le véhicule laisse (ADR-214 D8) ; `None` : celui de ses valeurs par défaut.
    pub wake: Option<WakeDesc>,
}

impl VehicleDesc {
    /// La température du moteur (rang 0) ou d'un propulseur (rang `1 + n`), si la definition la déclare (ADR-214 D6).
    #[must_use]
    pub fn thermal_of(&self, slot: usize) -> Option<&ThermalDesc> {
        self.thermals.iter().find(|desc| desc.slot() == slot)
    }
}

/// Lecteur séquentiel, little-endian.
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

    /// Un `f32` fini : aucun champ de la section n'admet autre chose.
    fn f32(&mut self, field: &'static str) -> Result<f32, DefnError> {
        let value = f32::from_le_bytes(self.take()?);
        if value.is_finite() {
            Ok(value)
        } else {
            Err(DefnError::Field(field))
        }
    }

    fn curve(&mut self) -> Result<TireCurve, DefnError> {
        const FIELD: &str = "wheels.tire";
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
        sound.then_some(curve).ok_or(DefnError::Field(FIELD))
    }

    /// Un moteur électrique et sa courbe, jugés : sa réserve existe et n'est pas celle du moteur à combustion, ses
    /// roues sont des roues du véhicule.
    fn motor(&mut self, wheels: usize, energy: &EnergyDesc) -> Result<MotorDesc, DefnError> {
        const FIELD: &str = "motors";
        let store = self.u8()?;
        let coupling = self.u8()?;
        let points = usize::from(self.u16()?);
        let mask = self.u32()?;
        let max_rpm = self.f32(FIELD)?;
        let efficiency = self.f32(FIELD)?;
        let ratio = self.f32(FIELD)?;
        let regen_lift_off = self.f32(FIELD)?;
        let regen_brake = self.f32(FIELD)?;
        let regen_efficiency = self.f32(FIELD)?;
        let all = if wheels >= 32 {
            u32::MAX
        } else {
            (1u32 << wheels) - 1
        };
        let coupled = match coupling {
            motor_coupling::TRANSMISSION => mask == 0 && ratio == 0.0,
            motor_coupling::WHEELS => mask != 0 && mask & !all == 0 && ratio > 0.0,
            _ => false,
        };
        let sound = coupled
            && energy.capacity(store) > 0.0
            && store != energy.fuel_store
            && max_rpm > 0.0
            && efficiency > 0.0
            && efficiency <= 1.0
            && regen_lift_off >= 0.0
            && regen_brake >= 0.0
            && (0.0..=1.0).contains(&regen_efficiency)
            && (1..=MotorDesc::MAX_POINTS).contains(&points);
        if !sound {
            return Err(DefnError::Field(FIELD));
        }
        let mut torque_curve = Vec::with_capacity(points);
        for _ in 0..points {
            torque_curve.push([self.f32(FIELD)?, self.f32(FIELD)?]);
        }
        if torque_curve.iter().any(|p| p[1] < 0.0)
            || torque_curve.windows(2).any(|p| p[1][0] <= p[0][0])
        {
            return Err(DefnError::Field("motors.torque_curve"));
        }
        Ok(MotorDesc {
            store,
            coupling,
            wheels: mask,
            max_rpm,
            efficiency,
            ratio,
            regen_lift_off,
            regen_brake,
            regen_efficiency,
            torque_curve,
        })
    }

    fn wheel(&mut self) -> Result<WheelDesc, DefnError> {
        const FIELD: &str = "wheels.suspension";
        let node = self.u32()?;
        let flags = self.u16()?;
        let axle = self.u16()?;
        let radius = self.f32("wheels.radius")?;
        let width = self.f32("wheels.width")?;
        let mass = self.f32("wheels.mass")?;
        let suspension = SuspensionDesc {
            rest_length: self.f32(FIELD)?,
            max_travel: self.f32(FIELD)?,
            stiffness: self.f32(FIELD)?,
            damping_compression: self.f32(FIELD)?,
            damping_rebound: self.f32(FIELD)?,
            max_force: self.f32(FIELD)?,
            anti_roll: self.f32(FIELD)?,
        };
        let mu_long = self.f32("wheels.tire")?;
        let mu_lat = self.f32("wheels.tire")?;
        let long = self.curve()?;
        let lat = self.curve()?;
        let wear_rate = self.f32("wheels.wear")?;
        let wear_grip_loss = self.f32("wheels.wear")?;
        if !(wear_rate.is_finite()
            && wear_rate >= 0.0
            && wear_grip_loss.is_finite()
            && (0.0..=1.0).contains(&wear_grip_loss))
        {
            return Err(DefnError::Field("wheels.wear"));
        }
        let wet_grip = self.f32("wheels.wet_grip")?;
        if !(wet_grip.is_finite() && (0.1..=4.0).contains(&wet_grip)) {
            return Err(DefnError::Field("wheels.wet_grip"));
        }
        if flags & !wheel_flags::ALL != 0 {
            return Err(DefnError::Field("wheels.flags"));
        }
        if !(radius > 0.0 && width >= 0.0 && mass > 0.0) {
            return Err(DefnError::Field("wheels.radius"));
        }
        let s = &suspension;
        let sound = s.rest_length >= 0.0
            && s.max_travel > 0.0
            && s.stiffness >= 0.0
            && s.damping_compression >= 0.0
            && s.damping_rebound >= 0.0
            && s.max_force > 0.0
            && s.anti_roll >= 0.0;
        if !sound {
            return Err(DefnError::Field(FIELD));
        }
        if !(mu_long > 0.0 && mu_lat > 0.0) {
            return Err(DefnError::Field("wheels.tire"));
        }
        Ok(WheelDesc {
            node,
            flags,
            axle,
            radius,
            width,
            mass,
            suspension,
            mu_long,
            mu_lat,
            long,
            lat,
            wear_rate,
            wear_grip_loss,
            wet_grip,
        })
    }

    /// Un propulseur et sa consommation, jugés (ADR-204 D2, D3) : une valeur hors bornes est refusée, jamais corrigée.
    /// L'enregistrement des rails en fin de section (ADR-218, `DEFN` 10) ; `None` sans bogie.
    /// Une enveloppe plus légère que l'air (ADR-214 D7), vérifiée : son node est une référence `NODE`.
    fn envelope(&mut self, is_node: &impl Fn(u32) -> bool) -> Result<EnvelopeDesc, DefnError> {
        const FIELD: &str = "envelopes";
        let node = self.u32()?;
        let kind = self.u8()?;
        if self.u8()? != 0 || self.u16()? != 0 || !is_node(node) {
            return Err(DefnError::Field(FIELD));
        }
        let mut field = [0.0f32; 5];
        for value in &mut field {
            *value = self.f32(FIELD)?;
        }
        let envelope = EnvelopeDesc {
            node,
            kind,
            volume: field[0],
            gas_density: field[1],
            heat: field[2],
            cooling: field[3],
            max_temperature: field[4],
        };
        if !envelope.is_sound() {
            return Err(DefnError::Field(FIELD));
        }
        Ok(envelope)
    }

    /// Une table thermique de six points (ADR-214 D6), `count` points déclarés.
    fn thermal_table(&mut self, count: u8) -> Result<ThermalTable, DefnError> {
        const FIELD: &str = "thermals";
        let mut table = ThermalTable {
            count,
            ..ThermalTable::default()
        };
        for point in &mut table.points {
            point[0] = self.f32(FIELD)?;
            point[1] = self.f32(FIELD)?;
        }
        Ok(table)
    }

    /// Une température du moteur ou d'un propulseur (ADR-214 D6), vérifiée.
    fn thermal(&mut self) -> Result<ThermalDesc, DefnError> {
        const FIELD: &str = "thermals";
        let target = self.u8()?;
        let rank = self.u8()?;
        if self.u16()? != 0 {
            return Err(DefnError::Field(FIELD));
        }
        let heat = self.u8()?;
        let power = self.u8()?;
        let crank = self.u8()?;
        if self.u8()? != 0 {
            return Err(DefnError::Field(FIELD));
        }
        let cooling = self.f32(FIELD)?;
        let airflow_cooling = self.f32(FIELD)?;
        let thermal = ThermalDesc {
            target,
            rank,
            cooling,
            airflow_cooling,
            heat: self.thermal_table(heat)?,
            power: self.thermal_table(power)?,
            crank: self.thermal_table(crank)?,
        };
        if !thermal.is_sound() {
            return Err(DefnError::Field(FIELD));
        }
        Ok(thermal)
    }

    /// Le profil d'une surface à incidence (ADR-214 D4), vérifié.
    fn foil(&mut self) -> Result<FoilDesc, DefnError> {
        const FIELD: &str = "aero.surfaces.foil";
        let control = self.u8()?;
        let points = usize::from(self.u8()?);
        if self.u16()? != 0 || points > MAX_FOIL_POINTS {
            return Err(DefnError::Field(FIELD));
        }
        let mut field = [0.0f32; 6];
        for value in &mut field {
            *value = self.f32(FIELD)?;
        }
        let mut table = Vec::with_capacity(points);
        for _ in 0..points {
            table.push([self.f32(FIELD)?, self.f32(FIELD)?, self.f32(FIELD)?]);
        }
        let foil = FoilDesc {
            control,
            gain: field[0],
            rate: field[1],
            max_deflection: field[2],
            effectiveness: field[3],
            stall_low: field[4],
            stall_high: field[5],
            table,
        };
        if !foil.is_sound() {
            return Err(DefnError::Field(FIELD));
        }
        Ok(foil)
    }

    fn rail(&mut self, is_node: &impl Fn(u32) -> bool) -> Result<Option<RailDesc>, DefnError> {
        const FIELD: &str = "rail";
        let bogies = usize::from(self.u8()?);
        let flags = self.u8()?;
        if bogies > RailDesc::MAX_BOGIES
            || flags & !(RailDesc::POWERED | RailDesc::TRACTION) != 0
            || [self.u8()?, self.u8()?] != [0; 2]
        {
            return Err(DefnError::Field(FIELD));
        }
        let powered = if flags & RailDesc::POWERED != 0 {
            let powered = PoweredRailDesc {
                on_speed: self.f32("rail.powered_rail")?,
                on_force: self.f32("rail.powered_rail")?,
                off_force: self.f32("rail.powered_rail")?,
            };
            if self.u32()? != 0 || !powered.is_sound() {
                return Err(DefnError::Field("rail.powered_rail"));
            }
            Some(powered)
        } else {
            None
        };
        let traction = if flags & RailDesc::TRACTION != 0 {
            const TRACTION: &str = "rail.traction";
            let traction = TractionDesc {
                force: self.f32(TRACTION)?,
                max_speed: self.f32(TRACTION)?,
                reverse_speed: self.f32(TRACTION)?,
                brake_force: self.f32(TRACTION)?,
                hold_force: self.f32(TRACTION)?,
            };
            if self.u32()? != 0 || !traction.is_sound() {
                return Err(DefnError::Field(TRACTION));
            }
            Some(traction)
        } else {
            None
        };
        if bogies == 0 {
            return if powered.is_some() || traction.is_some() {
                Err(DefnError::Field(FIELD))
            } else {
                Ok(None)
            };
        }
        let mut table = Vec::with_capacity(bogies);
        for _ in 0..bogies {
            let node = self.u32()?;
            let axle_count = self.u8()?;
            let retention = self.u8()?;
            let end = self.u8()?;
            let bogie_flags = self.u8()?;
            if bogie_flags & !RailDesc::DRIVEN != 0 {
                return Err(DefnError::Field("rail.bogies"));
            }
            let mut axles = [0.0f32; 4];
            for axle in &mut axles {
                *axle = self.f32("rail.bogies.axles")?;
            }
            let bogie = RailBogieDesc {
                node,
                axle_count,
                retention,
                end,
                driven: bogie_flags & RailDesc::DRIVEN != 0,
                axles,
                height: self.f32("rail.bogies")?,
                break_force: self.f32("rail.bogies")?,
                derail_ratio: self.f32("rail.bogies")?,
                flange: self.f32("rail.bogies")?,
            };
            if !is_node(node) {
                return Err(DefnError::Field("rail.bogies.node"));
            }
            if !bogie.is_sound() {
                return Err(DefnError::Field("rail.bogies"));
            }
            table.push(bogie);
        }
        // Un bogie moteur demande la traction, et la traction un bogie moteur.
        if table.iter().any(|b| b.driven) != traction.is_some() {
            return Err(DefnError::Field("rail.traction"));
        }
        Ok(Some(RailDesc {
            bogies: table,
            powered,
            traction,
        }))
    }

    fn thruster(&mut self, powered: bool, energy: &EnergyDesc) -> Result<ThrusterDesc, DefnError> {
        const FIELD: &str = "propulsion.thrusters";
        let node = self.u32()?;
        let drive = self.u8()?;
        let store = self.u8()?;
        let flags = self.u16()?;
        let axis = [self.f32(FIELD)?, self.f32(FIELD)?, self.f32(FIELD)?];
        let max_thrust = self.f32("propulsion.thrusters.max_thrust")?;
        let reverse = self.f32("propulsion.thrusters.reverse")?;
        let response = self.f32("propulsion.thrusters.response")?;
        let max_torque = self.f32("propulsion.thrusters.max_torque")?;
        let shaft_rpm = self.f32("propulsion.thrusters.shaft_rpm")?;
        let points = usize::from(self.u16()?);
        let reserved = self.u16()?;
        let reserved_tail = self.u32()?;
        if drive > thruster_drive::LAST
            || flags & !thruster_flags::ALL != 0
            || reserved != 0
            || reserved_tail != 0
        {
            return Err(DefnError::Field(FIELD));
        }
        let norm2 = axis[0] * axis[0] + axis[1] * axis[1] + axis[2] * axis[2];
        // Les trois composantes sont finies : `f32` les a jugées.
        if norm2 < ThrusterDesc::MIN_AXIS * ThrusterDesc::MIN_AXIS {
            return Err(DefnError::Field("propulsion.thrusters.axis"));
        }
        if !(max_thrust > 0.0 && max_thrust <= ThrusterDesc::MAX_THRUST) {
            return Err(DefnError::Field("propulsion.thrusters.max_thrust"));
        }
        if !(0.0..=1.0).contains(&reverse) {
            return Err(DefnError::Field("propulsion.thrusters.reverse"));
        }
        if !(0.0..=ThrusterDesc::MAX_RESPONSE).contains(&response) {
            return Err(DefnError::Field("propulsion.thrusters.response"));
        }
        if drive == thruster_drive::SHAFT {
            // Mené par l'arbre : un groupe motopropulseur le mène, et il ne brûle rien lui-même.
            if !(max_torque > 0.0 && max_torque <= ThrusterDesc::MAX_TORQUE) {
                return Err(DefnError::Field("propulsion.thrusters.max_torque"));
            }
            if !(shaft_rpm > 0.0 && shaft_rpm <= ThrusterDesc::MAX_SHAFT_RPM) {
                return Err(DefnError::Field("propulsion.thrusters.shaft_rpm"));
            }
            if !powered {
                return Err(DefnError::Field("propulsion.thrusters.drive"));
            }
            if store != NO_STORE || points != 0 {
                return Err(DefnError::Field("propulsion.thrusters.store"));
            }
        } else {
            if max_torque != 0.0 || shaft_rpm != 0.0 {
                return Err(DefnError::Field("propulsion.thrusters.max_torque"));
            }
            if (store != NO_STORE && energy.capacity(store) <= 0.0)
                || (store != NO_STORE) == (points == 0)
                || points > ThrusterDesc::MAX_POINTS
            {
                return Err(DefnError::Field("propulsion.thrusters.store"));
            }
        }
        let mut consumption = Vec::with_capacity(points);
        for _ in 0..points {
            consumption.push([
                self.f32("propulsion.thrusters.consumption")?,
                self.f32("propulsion.thrusters.consumption")?,
            ]);
        }
        if consumption
            .iter()
            .any(|p| !((0.0..=1.0).contains(&p[0]) && p[1] >= 0.0))
            || consumption.windows(2).any(|p| p[1][0] <= p[0][0])
        {
            return Err(DefnError::Field("propulsion.thrusters.consumption"));
        }
        Ok(ThrusterDesc {
            node,
            drive,
            store,
            flags,
            axis,
            max_thrust,
            reverse,
            response,
            max_torque,
            shaft_rpm,
            consumption,
        })
    }
}

fn put(out: &mut Vec<u8>, values: &[f32]) {
    for value in values {
        out.extend_from_slice(&value.to_le_bytes());
    }
}

fn put_curve(out: &mut Vec<u8>, curve: &TireCurve) {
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

impl VehicleDesc {
    /// Taille de l'en-tête de la section, en octets : 172, puis le nombre de propulseurs (ADR-204 D3), l'équilibre
    /// déclaré (`u8`, 0 ou 1, ADR-215) et un octet à zéro. L'enregistrement de l'équilibre, [`BalanceDesc::BYTES`],
    /// termine la section.
    pub const HEADER_BYTES: usize = 176;

    /// Écrit la section en little-endian à la fin de `out`.
    ///
    /// # Panics
    ///
    /// Si une table dépasse ce que son champ peut dire.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        let count = |len: usize| u16::try_from(len).expect("au plus 65 535 entrées");
        for value in [
            count(self.wheels.len()),
            count(self.torque_curve.len()),
            count(self.gears.len()),
            count(self.surfaces.len()),
            self.flags,
        ] {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.push(self.transmission.kind);
        out.push(self.differential.kind);
        let (e, t, d, s, b, a) = (
            &self.engine,
            &self.transmission,
            &self.differential,
            &self.steering,
            &self.brakes,
            &self.aero,
        );
        put(
            out,
            &[
                e.idle_rpm,
                e.max_rpm,
                e.inertia,
                e.braking_torque,
                e.starter_time,
                t.final_drive,
                t.shift_time,
                t.auto_shift_up_rpm,
                t.auto_shift_down_rpm,
                t.efficiency,
                d.front_rear_split,
                d.lock,
                s.max_angle,
                s.speed,
                s.return_speed,
                s.speed_sensitivity,
                s.ackermann,
                b.max_torque_front,
                b.max_torque_rear,
                b.handbrake_torque,
                b.abs_slip_threshold,
                a.drag_coefficient,
                a.frontal_area,
                a.downforce_front,
                a.downforce_rear,
                self.assists.traction_slip_threshold,
                self.assists.stability_yaw_tolerance,
            ],
        );
        let en = &self.energy;
        out.extend_from_slice(&count(en.consumption.len()).to_le_bytes());
        out.push(en.fuel_store);
        out.push(en.battery_store);
        put(out, &en.capacities);
        put(out, &[en.starter_draw, en.charge_rate]);
        out.extend_from_slice(&count(self.motors.len()).to_le_bytes());
        out.extend_from_slice(&[0u8; 2]);
        let g = self.generator.unwrap_or(GeneratorDesc {
            store: NO_STORE,
            power_kw: 0.0,
            efficiency: 0.0,
            start_below: 0.0,
            stop_above: 0.0,
        });
        out.push(g.store);
        out.extend_from_slice(&[0u8; 3]);
        put(
            out,
            &[g.power_kw, g.efficiency, g.start_below, g.stop_above],
        );
        out.extend_from_slice(&count(self.thrusters.len()).to_le_bytes());
        // ADR-215 : l'équilibre déclaré, son enregistrement en fin de section (`DEFN` 9).
        out.push(u8::from(self.balance.is_some()));
        // ADR-219 : les pattes, leur enregistrement après celui de l'équilibre (`DEFN` 10).
        out.push(u8::from(self.legs.is_some()));
        for wheel in &self.wheels {
            out.extend_from_slice(&wheel.node.to_le_bytes());
            out.extend_from_slice(&wheel.flags.to_le_bytes());
            out.extend_from_slice(&wheel.axle.to_le_bytes());
            let s = &wheel.suspension;
            put(
                out,
                &[
                    wheel.radius,
                    wheel.width,
                    wheel.mass,
                    s.rest_length,
                    s.max_travel,
                    s.stiffness,
                    s.damping_compression,
                    s.damping_rebound,
                    s.max_force,
                    s.anti_roll,
                    wheel.mu_long,
                    wheel.mu_lat,
                ],
            );
            put_curve(out, &wheel.long);
            put_curve(out, &wheel.lat);
            put(
                out,
                &[wheel.wear_rate, wheel.wear_grip_loss, wheel.wet_grip],
            );
        }
        for point in &self.torque_curve {
            put(out, point);
        }
        put(out, &self.gears);
        for surface in &self.surfaces {
            out.extend_from_slice(&surface.node.to_le_bytes());
            put(out, &[surface.area, surface.cl, surface.cd]);
        }
        for point in &self.energy.consumption {
            put(out, point);
        }
        for motor in &self.motors {
            out.push(motor.store);
            out.push(motor.coupling);
            out.extend_from_slice(&count(motor.torque_curve.len()).to_le_bytes());
            out.extend_from_slice(&motor.wheels.to_le_bytes());
            put(
                out,
                &[
                    motor.max_rpm,
                    motor.efficiency,
                    motor.ratio,
                    motor.regen_lift_off,
                    motor.regen_brake,
                    motor.regen_efficiency,
                ],
            );
            for point in &motor.torque_curve {
                put(out, point);
            }
        }
        for thruster in &self.thrusters {
            out.extend_from_slice(&thruster.node.to_le_bytes());
            out.push(thruster.drive);
            out.push(thruster.store);
            out.extend_from_slice(&thruster.flags.to_le_bytes());
            put(out, &thruster.axis);
            put(
                out,
                &[
                    thruster.max_thrust,
                    thruster.reverse,
                    thruster.response,
                    thruster.max_torque,
                    thruster.shaft_rpm,
                ],
            );
            out.extend_from_slice(&count(thruster.consumption.len()).to_le_bytes());
            out.extend_from_slice(&[0u8; 6]);
            for point in &thruster.consumption {
                put(out, point);
            }
        }
        if let Some(b) = &self.balance {
            put(
                out,
                &[
                    b.max_lean,
                    b.fall_angle,
                    b.response,
                    b.damping,
                    b.max_torque,
                    b.rest_speed,
                    b.rider_pitch_torque,
                ],
            );
            out.push(b.parked);
            out.extend_from_slice(&[0u8; 3]);
        }
        // ADR-218 : les rails, toujours présents en fin de section (`DEFN` 10) ; zéro bogie sans rails.
        let rail = self.rail.as_ref();
        let bogies = rail.map_or(0, |r| r.bogies.len());
        out.push(u8::try_from(bogies).unwrap_or(u8::MAX));
        let powered = rail.and_then(|r| r.powered);
        let traction = rail.and_then(|r| r.traction);
        out.push(
            if powered.is_some() {
                RailDesc::POWERED
            } else {
                0
            } | if traction.is_some() {
                RailDesc::TRACTION
            } else {
                0
            },
        );
        out.extend_from_slice(&[0u8; 2]);
        if let Some(p) = powered {
            put(out, &[p.on_speed, p.on_force, p.off_force]);
            out.extend_from_slice(&[0u8; 4]);
        }
        if let Some(t) = traction {
            put(
                out,
                &[
                    t.force,
                    t.max_speed,
                    t.reverse_speed,
                    t.brake_force,
                    t.hold_force,
                ],
            );
            out.extend_from_slice(&[0u8; 4]);
        }
        for bogie in rail.map_or(&[][..], |r| &r.bogies) {
            out.extend_from_slice(&bogie.node.to_le_bytes());
            out.push(bogie.axle_count);
            out.push(bogie.retention);
            out.push(bogie.end);
            out.push(if bogie.driven { RailDesc::DRIVEN } else { 0 });
            put(out, &bogie.axles);
            put(
                out,
                &[
                    bogie.height,
                    bogie.break_force,
                    bogie.derail_ratio,
                    bogie.flange,
                ],
            );
        }
        if let Some(legs) = &self.legs {
            legs.write_le(out);
        }
        out.extend_from_slice(&count(self.foils.len()).to_le_bytes());
        out.extend_from_slice(&[0, 0]);
        for foil in &self.foils {
            out.push(foil.control);
            out.push(u8::try_from(foil.table.len()).expect("au plus 255 points"));
            out.extend_from_slice(&[0, 0]);
            put(
                out,
                &[
                    foil.gain,
                    foil.rate,
                    foil.max_deflection,
                    foil.effectiveness,
                    foil.stall_low,
                    foil.stall_high,
                ],
            );
            for point in &foil.table {
                put(out, point);
            }
        }
        out.extend_from_slice(&count(self.envelopes.len()).to_le_bytes());
        out.extend_from_slice(&[0, 0]);
        for envelope in &self.envelopes {
            out.extend_from_slice(&envelope.node.to_le_bytes());
            out.push(envelope.kind);
            out.extend_from_slice(&[0, 0, 0]);
            put(
                out,
                &[
                    envelope.volume,
                    envelope.gas_density,
                    envelope.heat,
                    envelope.cooling,
                    envelope.max_temperature,
                ],
            );
        }
        out.extend_from_slice(&count(self.thermals.len()).to_le_bytes());
        out.extend_from_slice(&[0, 0]);
        for thermal in &self.thermals {
            out.push(thermal.target);
            out.push(thermal.rank);
            out.extend_from_slice(&[0, 0]);
            out.push(thermal.heat.count);
            out.push(thermal.power.count);
            out.push(thermal.crank.count);
            out.push(0);
            put(out, &[thermal.cooling, thermal.airflow_cooling]);
            for table in [&thermal.heat, &thermal.power, &thermal.crank] {
                for point in &table.points {
                    put(out, point);
                }
            }
        }
        out.extend_from_slice(&u16::from(self.wake.is_some()).to_le_bytes());
        out.extend_from_slice(&[0, 0]);
        if let Some(wake) = &self.wake {
            put(
                out,
                &[wake.length, wake.radius, wake.reduction, wake.downforce],
            );
        }
    }

    /// Lit la section au début de `bytes` et vérifie sa forme ; rend aussi sa taille.
    /// `is_node` dit si un rang désigne une référence `NODE`.
    ///
    /// # Errors
    ///
    /// [`DefnError`], au premier écart.
    pub fn read_le(
        bytes: &[u8],
        is_node: impl Fn(u32) -> bool,
    ) -> Result<(Self, usize), DefnError> {
        let mut c = Cursor { bytes, at: 0 };
        let wheels = usize::from(c.u16()?);
        let points = usize::from(c.u16()?);
        let gears = usize::from(c.u16()?);
        let surfaces = usize::from(c.u16()?);
        let flags = c.u16()?;
        let transmission_type = c.u8()?;
        let differential_type = c.u8()?;
        // R-1052, ADR-204 D3 : de 0 à 32 roues ; un véhicule sans roue se déclare par `kind`.
        if wheels > MAX_WHEELS {
            return Err(DefnError::Field("wheels"));
        }
        if flags & !vehicle_flags::ALL != 0 {
            return Err(DefnError::Field("vehicle.flags"));
        }
        if transmission_type > transmission_kind::LAST {
            return Err(DefnError::Field("transmission.type"));
        }
        if differential_type > differential_kind::LAST {
            return Err(DefnError::Field("differential.type"));
        }
        let engine = EngineDesc {
            idle_rpm: c.f32("engine")?,
            max_rpm: c.f32("engine")?,
            inertia: c.f32("engine")?,
            braking_torque: c.f32("engine")?,
            starter_time: c.f32("engine")?,
        };
        if !(engine.starter_time.is_finite() && engine.starter_time >= 0.0) {
            return Err(DefnError::Field("engine.starter_time"));
        }
        let transmission = TransmissionDesc {
            kind: transmission_type,
            final_drive: c.f32("transmission")?,
            shift_time: c.f32("transmission")?,
            auto_shift_up_rpm: c.f32("transmission")?,
            auto_shift_down_rpm: c.f32("transmission")?,
            efficiency: c.f32("transmission")?,
        };
        let differential = DifferentialDesc {
            kind: differential_type,
            front_rear_split: c.f32("differential")?,
            lock: c.f32("differential")?,
        };
        let steering = SteeringDesc {
            max_angle: c.f32("steering")?,
            speed: c.f32("steering")?,
            return_speed: c.f32("steering")?,
            speed_sensitivity: c.f32("steering")?,
            ackermann: c.f32("steering")?,
        };
        let brakes = BrakesDesc {
            max_torque_front: c.f32("brakes")?,
            max_torque_rear: c.f32("brakes")?,
            handbrake_torque: c.f32("brakes")?,
            abs_slip_threshold: c.f32("brakes")?,
        };
        let aero = AeroDesc {
            drag_coefficient: c.f32("aero")?,
            frontal_area: c.f32("aero")?,
            downforce_front: c.f32("aero")?,
            downforce_rear: c.f32("aero")?,
        };
        let assists = AssistDesc {
            traction_slip_threshold: c.f32("assists")?,
            stability_yaw_tolerance: c.f32("assists")?,
        };
        if !(assists.traction_slip_threshold > 0.0 && assists.stability_yaw_tolerance > 0.0) {
            return Err(DefnError::Field("assists"));
        }
        let consumption_points = usize::from(c.u16()?);
        let [fuel_store, battery_store] = c.take::<2>()?;
        let mut capacities = [0.0f32; MAX_STORES];
        for capacity in &mut capacities {
            *capacity = c.f32("energy")?;
        }
        let mut energy = EnergyDesc {
            capacities,
            fuel_store,
            battery_store,
            starter_draw: c.f32("energy")?,
            charge_rate: c.f32("energy")?,
            consumption: Vec::with_capacity(consumption_points),
        };
        let named = |store: u8| store == NO_STORE || energy.capacity(store) > 0.0;
        if !energy
            .capacities
            .iter()
            .chain([&energy.starter_draw, &energy.charge_rate])
            .all(|v| v.is_finite() && *v >= 0.0)
            || !named(fuel_store)
            || !named(battery_store)
            || (fuel_store != NO_STORE && fuel_store == battery_store)
            || consumption_points > EnergyDesc::MAX_POINTS
        {
            return Err(DefnError::Field("energy"));
        }
        let motor_count = usize::from(c.u16()?);
        let reserved = c.u16()?;
        if motor_count > MAX_MOTORS || reserved != 0 {
            return Err(DefnError::Field("motors"));
        }
        let no_engine = flags & vehicle_flags::NO_ENGINE != 0;
        if (no_engine && (motor_count == 0 || flags & vehicle_flags::POWERTRAIN == 0))
            || (motor_count > 0 && flags & vehicle_flags::POWERTRAIN == 0)
        {
            return Err(DefnError::Field("vehicle.flags"));
        }
        let [store, pad0, pad1, pad2] = c.take::<4>()?;
        let generator = GeneratorDesc {
            store,
            power_kw: c.f32("generator")?,
            efficiency: c.f32("generator")?,
            start_below: c.f32("generator")?,
            stop_above: c.f32("generator")?,
        };
        let generator = if store == NO_STORE {
            None
        } else {
            let sound = energy.capacity(store) > 0.0
                && store != energy.fuel_store
                && generator.power_kw > 0.0
                && generator.efficiency > 0.0
                && generator.efficiency <= 1.0
                && generator.start_below >= 0.0
                && generator.start_below < generator.stop_above
                && generator.stop_above <= 1.0
                && flags & vehicle_flags::POWERTRAIN != 0
                && !no_engine;
            if !sound {
                return Err(DefnError::Field("generator"));
            }
            Some(generator)
        };
        if [pad0, pad1, pad2] != [0; 3] {
            return Err(DefnError::Field("generator"));
        }
        let thruster_count = usize::from(c.u16()?);
        if thruster_count > MAX_THRUSTERS {
            return Err(DefnError::Field("propulsion.thrusters"));
        }
        let balanced = c.u8()?;
        let legged = c.u8()?;
        if balanced > 1 {
            return Err(DefnError::Field("balance"));
        }
        if legged > 1 {
            return Err(DefnError::Field("legs"));
        }

        let mut wheel_table = Vec::with_capacity(wheels);
        for _ in 0..wheels {
            let wheel = c.wheel()?;
            if !is_node(wheel.node) {
                return Err(DefnError::Field("wheels.node"));
            }
            if wheel.axle != NONE_U16 && usize::from(wheel.axle) >= wheels {
                return Err(DefnError::Field("wheels.axle"));
            }
            wheel_table.push(wheel);
        }
        let mut torque_curve = Vec::with_capacity(points);
        for _ in 0..points {
            torque_curve.push([c.f32("engine.torque_curve")?, c.f32("engine.torque_curve")?]);
        }
        if flags & vehicle_flags::POWERTRAIN != 0
            && !no_engine
            && (torque_curve.len() < 2 || torque_curve.windows(2).any(|p| p[1][0] <= p[0][0]))
        {
            return Err(DefnError::Field("engine.torque_curve"));
        }
        let mut gear_table = Vec::with_capacity(gears);
        for _ in 0..gears {
            gear_table.push(c.f32("transmission.gears")?);
        }
        let mut surface_table = Vec::with_capacity(surfaces);
        for _ in 0..surfaces {
            let surface = AeroSurfaceDesc {
                node: c.u32()?,
                area: c.f32("aero.surfaces")?,
                cl: c.f32("aero.surfaces")?,
                cd: c.f32("aero.surfaces")?,
            };
            if !is_node(surface.node) {
                return Err(DefnError::Field("aero.surfaces.node"));
            }
            surface_table.push(surface);
        }
        for _ in 0..consumption_points {
            energy
                .consumption
                .push([c.f32("energy.consumption")?, c.f32("energy.consumption")?]);
        }
        if energy.consumption.iter().any(|p| {
            !(p[0].is_finite() && (0.0..=1.0).contains(&p[0]) && p[1].is_finite() && p[1] >= 0.0)
        }) || energy.consumption.windows(2).any(|p| p[1][0] <= p[0][0])
            || (energy.fuel_store != NO_STORE) == energy.consumption.is_empty()
        {
            return Err(DefnError::Field("energy.consumption"));
        }
        let mut motors = Vec::with_capacity(motor_count);
        for _ in 0..motor_count {
            motors.push(c.motor(wheels, &energy)?);
        }
        let powered = flags & vehicle_flags::POWERTRAIN != 0;
        let mut thrusters = Vec::with_capacity(thruster_count);
        for _ in 0..thruster_count {
            let thruster = c.thruster(powered, &energy)?;
            if !is_node(thruster.node) {
                return Err(DefnError::Field("propulsion.thrusters.node"));
            }
            thrusters.push(thruster);
        }
        // ADR-215 D1 : l'équilibre demande au moins une roue, et ne regarde ni leur nombre ni leur disposition.
        let balance = if balanced == 1 {
            let mut field = [0.0f32; 7];
            for value in &mut field {
                *value = c.f32("balance")?;
            }
            let parked = c.u8()?;
            if [c.u8()?, c.u8()?, c.u8()?] != [0; 3] {
                return Err(DefnError::Field("balance"));
            }
            let balance = BalanceDesc {
                max_lean: field[0],
                fall_angle: field[1],
                response: field[2],
                damping: field[3],
                max_torque: field[4],
                rest_speed: field[5],
                rider_pitch_torque: field[6],
                parked,
                assist: 1.0,
            };
            if wheels == 0 || !balance.is_sound() {
                return Err(DefnError::Field("balance"));
            }
            Some(balance)
        } else {
            None
        };
        let rail = c.rail(&is_node)?;
        let legs = if legged == 1 {
            Some(LegsDesc::read_le(&mut c, &is_node)?)
        } else {
            None
        };
        // ADR-214 D4 : aucun profil, ou un par surface.
        let foil_count = usize::from(c.u16()?);
        if c.u16()? != 0 || (foil_count != 0 && foil_count != surfaces) || foil_count > MAX_FOILS {
            return Err(DefnError::Field("aero.surfaces.foil"));
        }
        let mut foils = Vec::with_capacity(foil_count);
        for _ in 0..foil_count {
            foils.push(c.foil()?);
        }
        // ADR-214 D7 : les enveloppes plus légères que l'air, au plus seize.
        let envelope_count = usize::from(c.u16()?);
        if c.u16()? != 0 || envelope_count > MAX_ENVELOPES {
            return Err(DefnError::Field("envelopes"));
        }
        let mut envelopes = Vec::with_capacity(envelope_count);
        for _ in 0..envelope_count {
            envelopes.push(c.envelope(&is_node)?);
        }
        // ADR-214 D6 : les températures, le moteur d'abord puis les propulseurs par rang, chacune une fois.
        let thermal_count = usize::from(c.u16()?);
        if c.u16()? != 0 || thermal_count > MAX_THERMALS {
            return Err(DefnError::Field("thermals"));
        }
        let mut thermals: Vec<ThermalDesc> = Vec::with_capacity(thermal_count);
        for _ in 0..thermal_count {
            let thermal = c.thermal()?;
            let ordered = thermals
                .last()
                .is_none_or(|before| before.slot() < thermal.slot());
            let known = thermal.target == thermal_target::ENGINE
                && flags & vehicle_flags::POWERTRAIN != 0
                || thermal.target == thermal_target::THRUSTER
                    && usize::from(thermal.rank) < thrusters.len();
            if !ordered || !known {
                return Err(DefnError::Field("thermals"));
            }
            thermals.push(thermal);
        }
        // ADR-214 D8 : le sillage, un au plus.
        let wake_count = c.u16()?;
        if c.u16()? != 0 || wake_count > 1 {
            return Err(DefnError::Field("wake"));
        }
        let wake = if wake_count == 1 {
            let wake = WakeDesc {
                length: c.f32("wake")?,
                radius: c.f32("wake")?,
                reduction: c.f32("wake")?,
                downforce: c.f32("wake")?,
            };
            if !wake.is_sound() {
                return Err(DefnError::Field("wake"));
            }
            Some(wake)
        } else {
            None
        };
        let at = c.at;
        Ok((
            Self {
                flags,
                engine,
                transmission,
                differential,
                steering,
                brakes,
                aero,
                assists,
                wheels: wheel_table,
                torque_curve,
                gears: gear_table,
                surfaces: surface_table,
                energy,
                motors,
                generator,
                thrusters,
                balance,
                rail,
                legs,
                foils,
                envelopes,
                thermals,
                wake,
            },
            at,
        ))
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn un_rapport_de_vehicule_fait_quarante_octets_et_se_relit() {
        let report = super::VehicleReport {
            handle: crate::dm::handle::Handle::new(7, 3),
            rpm: 3125.5,
            load: 0.75,
            gear: -1,
            flags: super::vehicle_report_flags::SHIFTING
                | super::vehicle_report_flags::DRIVER
                | super::vehicle_report_flags::FALLEN,
            lean_target: -4321,
            steer: -0.5,
            stores: [12.5, 0.75, 0.0, 3.0],
            motor_rpm: [4200.0, -12.5, 0.0, 0.0],
            motor_power: [18.25, -3.5, 0.0, 0.0],
        };
        let mut out = Vec::new();
        super::VehicleReport::write_section(&[report, report], &mut out);
        assert_eq!(
            out.len(),
            super::VehicleReport::SECTION_HEADER_BYTES + 2 * super::VehicleReport::BYTES
        );
        assert_eq!(
            super::VehicleReport::read_section(&out),
            Some(vec![report, report])
        );
        assert_eq!(
            super::VehicleReport::read_section(&out[..out.len() - 1]),
            None,
            "section tronquée"
        );
        assert_eq!(
            out[8 + 16],
            0xFF,
            "le rapport -1 en complément à deux, à l'octet 16"
        );
        assert_eq!(
            out[8 + 18..8 + 20],
            (-4321i16).to_le_bytes(),
            "l'inclinaison de consigne aux octets 18 et 19 (ADR-215 D7)"
        );
        assert_eq!(out[8 + 17], 0b1101, "tombé au bit 3");
        assert_eq!(super::VehicleReport::quantize_lean(0.4322), 4322);
        assert_eq!(super::VehicleReport::quantize_lean(-0.3), -3000);
        assert_eq!(super::VehicleReport::quantize_lean(f32::NAN), 0);
        assert_eq!(super::VehicleReport::quantize_lean(10.0), i16::MAX);
        assert_eq!(super::VehicleReport::quantize_lean(-10.0), -i16::MAX);
        assert_eq!(
            out[8 + 20..8 + 24],
            (-0.5f32).to_le_bytes(),
            "la direction à l'octet 20"
        );
        assert_eq!(
            out[8 + 36..8 + 40],
            3.0f32.to_le_bytes(),
            "la quatrième réserve à l'octet 36"
        );
    }

    #[test]
    fn adr159_d9_wheel_report_round_trip() {
        use super::{wheel_report_flags, WheelReport};
        use crate::dm::handle::Handle;
        use std::mem::{align_of, offset_of, size_of};

        // 38 octets de champs, 2 réservés pour garder les enregistrements alignés sur 8 (ADR-181 D1).
        assert_eq!(size_of::<WheelReport>(), WheelReport::BYTES);
        assert_eq!(align_of::<WheelReport>(), 4);
        assert_eq!(offset_of!(WheelReport, handle), 0);
        assert_eq!(offset_of!(WheelReport, index), 8);
        assert_eq!(offset_of!(WheelReport, flags), 10);
        assert_eq!(offset_of!(WheelReport, spin_speed), 12);
        assert_eq!(offset_of!(WheelReport, compression), 16);
        assert_eq!(offset_of!(WheelReport, steer_angle), 20);
        assert_eq!(offset_of!(WheelReport, slip_long), 24);
        assert_eq!(offset_of!(WheelReport, slip_lat), 28);
        assert_eq!(offset_of!(WheelReport, wear), 32);
        assert_eq!(offset_of!(WheelReport, material), 36);
        assert_eq!(offset_of!(WheelReport, retraction), 38);
        let roue = WheelReport {
            handle: Handle::new(7, 3),
            index: 2,
            flags: wheel_report_flags::ON_GROUND,
            spin_speed: -12.5,
            compression: 0.25,
            steer_angle: 0.5,
            slip_long: 0.125,
            slip_lat: -0.0625,
            wear: 0.375,
            material: 0x0102,
            retraction: 0x0304,
        };
        let mut octets = Vec::new();
        roue.write_le(&mut octets);
        assert_eq!(octets.len(), WheelReport::BYTES);
        assert_eq!(&octets[0..4], &7u32.to_le_bytes());
        assert_eq!(&octets[12..16], &(-12.5f32).to_le_bytes());
        assert_eq!(WheelReport::read_le(&octets), Some(roue));
        assert_eq!(&octets[24..28], &0.125f32.to_le_bytes());
        assert_eq!(&octets[32..36], &0.375f32.to_le_bytes());
        assert_eq!(&octets[36..40], &[0x02, 0x01, 0x04, 0x03]);
        // CAP-100 : les deux bouts de la course sont exacts, et seuls eux s'y lisent.
        assert_eq!(WheelReport::quantize_retraction(0.0), 0);
        assert_eq!(WheelReport::quantize_retraction(-1.0), 0);
        assert_eq!(WheelReport::quantize_retraction(f32::NAN), 0);
        assert_eq!(WheelReport::quantize_retraction(1.0e-7), 1);
        assert_eq!(WheelReport::quantize_retraction(0.5), 32768);
        assert_eq!(WheelReport::quantize_retraction(0.999_999_9), 65534);
        assert_eq!(WheelReport::quantize_retraction(1.0), 65535);
        assert_eq!(WheelReport::read_le(&octets[..39]), None);

        let mut section = Vec::new();
        WheelReport::write_section(&[roue, roue], &mut section);
        assert_eq!(
            section.len(),
            WheelReport::SECTION_HEADER_BYTES + 2 * WheelReport::BYTES
        );
        assert_eq!(WheelReport::read_section(&section), Some(vec![roue, roue]));
        assert_eq!(
            WheelReport::read_section(&section[..section.len() - 1]),
            None
        );
    }

    use super::*;

    fn courbe() -> TireCurve {
        TireCurve {
            peak_slip: 0.12,
            peak_value: 1.0,
            tail_slip: 0.5,
            tail_value: 0.75,
        }
    }

    fn roue(node: u32) -> WheelDesc {
        WheelDesc {
            node,
            flags: wheel_flags::STEERED | wheel_flags::HANDBRAKE,
            axle: 0,
            radius: 0.36,
            width: 0.24,
            mass: 20.0,
            suspension: SuspensionDesc {
                rest_length: 0.35,
                max_travel: 0.25,
                stiffness: 30.0,
                damping_compression: 2.3,
                damping_rebound: 2.8,
                max_force: 60_000.0,
                anti_roll: 0.5,
            },
            mu_long: 1.0,
            mu_lat: 0.9,
            long: courbe(),
            lat: courbe(),
            wear_rate: 0.0,
            wear_grip_loss: 0.4,
            wet_grip: 1.0,
        }
    }

    fn vehicule() -> VehicleDesc {
        VehicleDesc {
            flags: vehicle_flags::POWERTRAIN,
            energy: EnergyDesc::NONE,
            motors: Vec::new(),
            generator: None,
            engine: EngineDesc {
                idle_rpm: 800.0,
                max_rpm: 7000.0,
                inertia: 0.3,
                braking_torque: 25.0,
                starter_time: 0.8,
            },
            transmission: TransmissionDesc {
                kind: transmission_kind::AUTOMATIC,
                final_drive: 3.7,
                shift_time: 0.25,
                auto_shift_up_rpm: 6200.0,
                auto_shift_down_rpm: 2200.0,
                efficiency: 0.92,
            },
            differential: DifferentialDesc {
                kind: differential_kind::LIMITED_SLIP,
                front_rear_split: 0.4,
                lock: 0.3,
            },
            steering: SteeringDesc {
                max_angle: 0.61,
                speed: 3.0,
                return_speed: 4.0,
                speed_sensitivity: 0.6,
                ackermann: 1.0,
            },
            brakes: BrakesDesc {
                max_torque_front: 3000.0,
                max_torque_rear: 1800.0,
                handbrake_torque: 4000.0,
                abs_slip_threshold: 0.15,
            },
            aero: AeroDesc {
                drag_coefficient: 0.32,
                frontal_area: 2.2,
                downforce_front: 1.0,
                downforce_rear: 2.0,
            },
            assists: AssistDesc {
                traction_slip_threshold: 0.2,
                stability_yaw_tolerance: 0.15,
            },
            wheels: vec![roue(1), roue(2)],
            torque_curve: vec![[0.0, 0.0], [3000.0, 260.0]],
            gears: vec![-3.2, 0.0, 3.5],
            surfaces: vec![AeroSurfaceDesc {
                node: 3,
                area: 1.2,
                cl: 0.8,
                cd: 0.05,
            }],
            thrusters: Vec::new(),
            balance: None,
            rail: None,
            legs: None,
            foils: Vec::new(),
            envelopes: Vec::new(),
            thermals: Vec::new(),
            wake: None,
        }
    }

    fn octets(vehicule: &VehicleDesc) -> Vec<u8> {
        let mut out = Vec::new();
        vehicule.write_le(&mut out);
        out
    }

    fn lire(bytes: &[u8]) -> Result<(VehicleDesc, usize), DefnError> {
        VehicleDesc::read_le(bytes, |rang| rang < 8)
    }

    fn profil() -> FoilDesc {
        FoilDesc {
            control: foil_control::PITCH,
            gain: -0.5,
            rate: 1.0,
            max_deflection: 0.4,
            effectiveness: 0.6,
            stall_low: -0.26,
            stall_high: 0.26,
            table: vec![[-3.0, 0.0, 1.0], [0.0, 0.0, 0.02], [3.0, 0.0, 1.0]],
        }
    }

    #[test]
    fn adr214_le_profil_des_surfaces_se_relit_et_refuse_une_forme_fausse() {
        let sans = vehicule();
        let nu = octets(&sans);
        assert_eq!(lire(&nu), Ok((sans.clone(), nu.len())));
        let avec = VehicleDesc {
            foils: vec![profil()],
            ..sans
        };
        let bytes = octets(&avec);
        assert_eq!(
            bytes.len() - nu.len(),
            FoilDesc::BYTES + 3 * 12,
            "28 octets et 12 par point"
        );
        assert_eq!(lire(&bytes), Ok((avec.clone(), bytes.len())));
        let refuse = |foil: FoilDesc| {
            lire(&octets(&VehicleDesc {
                foils: vec![foil],
                ..avec.clone()
            }))
        };
        let faute = Err(DefnError::Field("aero.surfaces.foil"));
        let mut faux = profil();
        faux.table.swap(0, 1);
        assert_eq!(refuse(faux), faute, "incidence non croissante");
        let mut faux = profil();
        faux.table.truncate(1);
        assert_eq!(refuse(faux), faute, "un seul point");
        let mut faux = profil();
        faux.rate = 0.0;
        assert_eq!(refuse(faux), faute, "gouverne sans vitesse de braquage");
        let mut faux = profil();
        faux.control = foil_control::LAST + 1;
        assert_eq!(refuse(faux), faute, "commande inconnue");
        let mut faux = profil();
        faux.gain = 1.5;
        assert_eq!(refuse(faux), faute, "gain hors de [−1 ; 1]");
        let mut faux = profil();
        faux.table[1][2] = -0.01;
        assert_eq!(refuse(faux), faute, "traînée négative");
        // Un profil par surface, ou aucun.
        assert_eq!(
            lire(&octets(&VehicleDesc {
                foils: vec![profil(), profil()],
                ..avec
            })),
            faute
        );
    }

    fn ballon() -> EnvelopeDesc {
        EnvelopeDesc {
            node: 3,
            kind: envelope_kind::GAS,
            volume: 2200.0,
            gas_density: 0.164,
            heat: 0.0,
            cooling: 0.0,
            max_temperature: 0.0,
        }
    }

    fn montgolfiere() -> EnvelopeDesc {
        EnvelopeDesc {
            node: 4,
            kind: envelope_kind::HOT_AIR,
            volume: 2800.0,
            gas_density: 0.0,
            heat: 3.0,
            cooling: 600.0,
            max_temperature: 400.0,
        }
    }

    fn table_thermique(points: &[[f32; 2]]) -> ThermalTable {
        let mut table = ThermalTable {
            count: u8::try_from(points.len()).expect("six points au plus"),
            ..ThermalTable::default()
        };
        table.points[..points.len()].copy_from_slice(points);
        table
    }

    fn moteur_chaud() -> ThermalDesc {
        ThermalDesc {
            target: thermal_target::ENGINE,
            rank: 0,
            cooling: 40.0,
            airflow_cooling: 0.02,
            heat: table_thermique(&[[0.0, 0.2], [1.0, 2.5]]),
            power: table_thermique(&[[273.0, 0.7], [343.0, 1.0], [430.0, 0.6]]),
            crank: table_thermique(&[[253.0, 4.0], [293.0, 0.8]]),
        }
    }

    #[test]
    fn adr214_d6_les_temperatures_se_relisent_et_refusent_leurs_bornes() {
        let sans = a_propulseurs();
        let nu = octets(&sans);
        let helice_chaude = ThermalDesc {
            target: thermal_target::THRUSTER,
            rank: 0,
            crank: ThermalTable::default(),
            ..moteur_chaud()
        };
        let avec = VehicleDesc {
            thermals: vec![moteur_chaud(), helice_chaude],
            ..sans.clone()
        };
        let sans_t = VehicleDesc {
            thermals: Vec::new(),
            wake: None,
            ..avec.clone()
        };
        let bytes = octets(&avec);
        assert_eq!(
            bytes.len() - octets(&sans_t).len(),
            2 * ThermalDesc::BYTES,
            "160 octets par température après l'en-tête"
        );
        assert_eq!(ThermalDesc::BYTES, 160);
        // L'en-tête des températures précède celui du sillage (DEFN 14), qui ferme la section : leur nombre, puis deux octets
        // à zéro.
        let tete = nu.len() - ThermalDesc::HEADER_BYTES - WakeDesc::HEADER_BYTES;
        assert_eq!(&nu[tete..tete + ThermalDesc::HEADER_BYTES], &[0, 0, 0, 0]);
        let tete = octets(&sans_t).len() - ThermalDesc::HEADER_BYTES - WakeDesc::HEADER_BYTES;
        assert_eq!(u16::from_le_bytes([bytes[tete], bytes[tete + 1]]), 2);
        assert_eq!(lire(&bytes), Ok((avec.clone(), bytes.len())));
        let faute = Err(DefnError::Field("thermals"));
        let refuse = |thermals: Vec<ThermalDesc>| {
            lire(&octets(&VehicleDesc {
                thermals,
                ..avec.clone()
            }))
        };
        let moteur = moteur_chaud;
        for (pourquoi, faux) in [
            (
                "refroidissement nul",
                ThermalDesc {
                    cooling: 0.0,
                    ..moteur()
                },
            ),
            (
                "refroidissement non fini",
                ThermalDesc {
                    cooling: f32::NAN,
                    ..moteur()
                },
            ),
            (
                "refroidissement par l'air négatif",
                ThermalDesc {
                    airflow_cooling: -0.1,
                    ..moteur()
                },
            ),
            (
                "chauffe selon une charge au-delà de 1",
                ThermalDesc {
                    heat: table_thermique(&[[0.0, 0.2], [1.5, 2.5]]),
                    ..moteur()
                },
            ),
            (
                "chauffe négative",
                ThermalDesc {
                    heat: table_thermique(&[[0.0, -0.2]]),
                    ..moteur()
                },
            ),
            (
                "facteur de puissance au-delà de 4",
                ThermalDesc {
                    power: table_thermique(&[[273.0, 4.5]]),
                    ..moteur()
                },
            ),
            (
                "abscisses qui ne croissent pas",
                ThermalDesc {
                    power: table_thermique(&[[300.0, 1.0], [300.0, 0.5]]),
                    ..moteur()
                },
            ),
            (
                "démarreur au-delà de 120 s",
                ThermalDesc {
                    crank: table_thermique(&[[253.0, 130.0]]),
                    ..moteur()
                },
            ),
            (
                "démarreur d'un propulseur",
                ThermalDesc {
                    target: thermal_target::THRUSTER,
                    ..moteur()
                },
            ),
            (
                "propulseur qui n'existe pas",
                ThermalDesc {
                    target: thermal_target::THRUSTER,
                    rank: 5,
                    crank: ThermalTable::default(),
                    ..moteur()
                },
            ),
            (
                "cible inconnue",
                ThermalDesc {
                    target: 7,
                    ..moteur()
                },
            ),
        ] {
            assert_eq!(refuse(vec![faux]), faute, "{pourquoi}");
        }
        // Deux températures du même propulseur, ou dans le désordre : refusées.
        assert_eq!(refuse(vec![moteur(), moteur()]), faute, "deux moteurs");
        let helice0 = ThermalDesc {
            target: thermal_target::THRUSTER,
            rank: 1,
            crank: ThermalTable::default(),
            ..moteur()
        };
        let helice1 = ThermalDesc { rank: 0, ..helice0 };
        assert_eq!(refuse(vec![helice0, helice1]), faute, "dans le désordre");
        // Un moteur sans groupe motopropulseur n'a pas de température.
        let sans_groupe = VehicleDesc {
            flags: 0,
            thermals: vec![moteur()],
            ..vehicule()
        };
        assert_eq!(
            lire(&octets(&sans_groupe)),
            faute,
            "sans groupe motopropulseur"
        );
        // Les bornes elles-mêmes sont admises, et sans table, rien ne module.
        let bornes = ThermalDesc {
            cooling: MAX_THERMAL_VALUE,
            airflow_cooling: ThermalDesc::MAX_AIRFLOW,
            heat: table_thermique(&[[0.0, 0.0], [1.0, ThermalDesc::MAX_HEAT]]),
            power: table_thermique(&[[0.0, 0.0], [MAX_THERMAL_VALUE, 4.0]]),
            crank: table_thermique(&[[0.0, ThermalDesc::MAX_CRANK]]),
            ..moteur()
        };
        assert!(refuse(vec![bornes]).is_ok());
        let vide = ThermalDesc {
            heat: ThermalTable::default(),
            power: ThermalTable::default(),
            crank: ThermalTable::default(),
            ..moteur()
        };
        assert!(refuse(vec![vide]).is_ok());
        // Une table lue : l'interpolation est linéaire, l'extrémité tient au-delà.
        let table = table_thermique(&[[273.0, 0.7], [343.0, 1.0]]);
        assert_eq!(table.at(200.0), Some(0.7));
        assert_eq!(table.at(308.0), Some(0.85));
        assert_eq!(table.at(500.0), Some(1.0));
        assert_eq!(ThermalTable::default().at(300.0), None);
        assert_eq!(table.at(f32::NAN), None);
    }

    #[test]
    fn adr214_les_enveloppes_se_relisent_et_refusent_leurs_bornes() {
        let sans = vehicule();
        let nu = octets(&sans);
        let avec = VehicleDesc {
            envelopes: vec![ballon(), montgolfiere()],
            ..sans
        };
        let bytes = octets(&avec);
        assert_eq!(
            bytes.len() - nu.len(),
            2 * EnvelopeDesc::BYTES,
            "28 octets par enveloppe après l'en-tête"
        );
        // L'en-tête des enveloppes ferme la section : leur nombre, puis deux octets à zéro.
        let tete = nu.len()
            - WakeDesc::HEADER_BYTES
            - ThermalDesc::HEADER_BYTES
            - EnvelopeDesc::HEADER_BYTES;
        assert_eq!(
            &nu[tete..tete + EnvelopeDesc::HEADER_BYTES + ThermalDesc::HEADER_BYTES],
            &[0; 8],
            "les enveloppes puis les températures, vides"
        );
        assert_eq!(u16::from_le_bytes([bytes[tete], bytes[tete + 1]]), 2);
        assert_eq!(lire(&bytes), Ok((avec.clone(), bytes.len())));
        let faute = Err(DefnError::Field("envelopes"));
        let refuse = |envelope: EnvelopeDesc| {
            lire(&octets(&VehicleDesc {
                envelopes: vec![envelope],
                ..avec.clone()
            }))
        };
        for (pourquoi, faux) in [
            (
                "volume nul",
                EnvelopeDesc {
                    volume: 0.0,
                    ..ballon()
                },
            ),
            (
                "volume au-delà de 10⁶ m³",
                EnvelopeDesc {
                    volume: 1.1e6,
                    ..ballon()
                },
            ),
            (
                "densité négative",
                EnvelopeDesc {
                    gas_density: -0.1,
                    ..ballon()
                },
            ),
            (
                "densité non finie",
                EnvelopeDesc {
                    gas_density: f32::NAN,
                    ..ballon()
                },
            ),
            (
                "gaz porteur qui chauffe",
                EnvelopeDesc {
                    heat: 1.0,
                    ..ballon()
                },
            ),
            (
                "air chaud sans chauffe",
                EnvelopeDesc {
                    heat: 0.0,
                    ..montgolfiere()
                },
            ),
            (
                "air chaud sans refroidissement",
                EnvelopeDesc {
                    cooling: 0.0,
                    ..montgolfiere()
                },
            ),
            (
                "température maximale au-delà de 10⁴ K",
                EnvelopeDesc {
                    max_temperature: 2.0e4,
                    ..montgolfiere()
                },
            ),
            (
                "air chaud avec une densité de gaz",
                EnvelopeDesc {
                    gas_density: 0.2,
                    ..montgolfiere()
                },
            ),
            (
                "genre inconnu",
                EnvelopeDesc {
                    kind: 2,
                    ..ballon()
                },
            ),
            (
                "node qui n'est pas une référence NODE",
                EnvelopeDesc {
                    node: 9,
                    ..ballon()
                },
            ),
        ] {
            assert_eq!(refuse(faux), faute, "{pourquoi}");
        }
        // Les bornes elles-mêmes passent.
        assert!(refuse(EnvelopeDesc {
            volume: MAX_ENVELOPE_VOLUME,
            gas_density: 0.0,
            ..ballon()
        })
        .is_ok());
        // Seize au plus.
        assert_eq!(
            lire(&octets(&VehicleDesc {
                envelopes: vec![ballon(); MAX_ENVELOPES + 1],
                ..avec
            })),
            faute
        );
    }

    #[test]
    fn adr214_le_rapport_des_enveloppes_se_relit() {
        let rapport = EnvelopeReport {
            handle: super::super::handle::Handle::new(7, 2),
            index: 1,
            flags: envelope_report_flags::IN_FLUID,
            temperature: 351.5,
            lift: 4_200.0,
        };
        let mut out = Vec::new();
        EnvelopeReport::write_section(&[rapport, rapport], &mut out);
        assert_eq!(
            out.len(),
            EnvelopeReport::SECTION_HEADER_BYTES + 2 * EnvelopeReport::BYTES
        );
        assert_eq!(
            EnvelopeReport::read_section(&out),
            Some(vec![rapport, rapport])
        );
        assert_eq!(EnvelopeReport::read_section(&out[..out.len() - 1]), None);
    }

    fn pattes() -> LegsDesc {
        let mut phase = [0.0; MAX_LEGS];
        phase[1] = 0.5;
        LegsDesc {
            legs: vec![
                LegDesc {
                    nodes: vec![1, 2, 3],
                    bend: [0.0, 0.0, 1.0],
                    stance: [-0.1, 0.2],
                    step_height: 0.6,
                },
                LegDesc {
                    nodes: vec![4, 5],
                    bend: [0.0, 0.0, -1.0],
                    stance: [0.1, 0.0],
                    step_height: 0.5,
                },
            ],
            gaits: vec![GaitDesc {
                max_speed: 1.0,
                period: 1.0,
                duty: 0.75,
                lift: 0.15,
                phase,
            }],
            support_stiffness: 30.0,
            support_damping: 11.0,
            max_turn_rate: 0.5,
            edge_walk: true,
            balance: Some(LegsBalance {
                response: 10.0,
                damping: 1.0,
                max_torque: 2.0e4,
                fall_angle: 0.9,
                assist: 1.0,
            }),
            slope_attitude: true,
            get_up: true,
            height_range: 0.2,
            max_force: 0.0,
            speed_scale: 1.0,
            store: 0,
            consumption: vec![[0.0, 0.0], [1.0, 90.0]],
        }
    }

    #[test]
    fn adr219_les_pattes_se_relisent_a_l_identique_et_se_refusent_en_le_nommant() {
        let mut marcheur = vehicule();
        marcheur.wheels.clear();
        marcheur.legs = Some(pattes());
        let bytes = octets(&marcheur);
        let sans = octets(&VehicleDesc {
            legs: None,
            ..marcheur.clone()
        });
        // L'en-tête, deux pattes (4 + 24 + 4 × nodes), une allure (16 + 4 × 2).
        assert_eq!(
            bytes.len() - sans.len(),
            LegsDesc::HEADER_BYTES + 16 + (28 + 12) + (28 + 8) + (16 + 8)
        );
        let (relu, taille) = lire(&bytes).expect("relu");
        assert_eq!(taille, bytes.len());
        assert_eq!(relu, marcheur);
        // Un node hors des références NODE, une phase de 1, une raideur nulle : refusés, nommés.
        let mut faux = marcheur.clone();
        faux.legs.as_mut().expect("pattes").legs[0].nodes[1] = 9;
        assert_eq!(
            lire(&octets(&faux)),
            Err(DefnError::Field("legs.list.chain"))
        );
        let mut faux = marcheur.clone();
        faux.legs.as_mut().expect("pattes").gaits[0].phase[0] = 1.0;
        assert_eq!(
            lire(&octets(&faux)),
            Err(DefnError::Field("legs.gaits.phase"))
        );
        let mut faux = marcheur;
        faux.legs.as_mut().expect("pattes").support_stiffness = 0.0;
        assert_eq!(lire(&octets(&faux)), Err(DefnError::Field("legs.support")));
    }

    #[test]
    fn la_section_se_relit_a_l_identique_et_sa_taille_est_celle_annoncee() {
        let bytes = octets(&vehicule());
        assert_eq!(
            bytes.len(),
            VehicleDesc::HEADER_BYTES
                + 2 * WheelDesc::BYTES
                + 2 * 8
                + 3 * 4
                + AeroSurfaceDesc::BYTES
                + RailDesc::HEADER_BYTES
                + FoilDesc::HEADER_BYTES
                + EnvelopeDesc::HEADER_BYTES
                + ThermalDesc::HEADER_BYTES
                + WakeDesc::HEADER_BYTES
        );
        assert_eq!(lire(&bytes), Ok((vehicule(), bytes.len())));
    }

    #[test]
    fn r1110_l_entree_du_conducteur_se_relit_et_se_borne() {
        use std::mem::{align_of, offset_of, size_of};
        assert_eq!(size_of::<VehicleInput>(), VehicleInput::BYTES);
        assert_eq!(align_of::<VehicleInput>(), 4);
        assert_eq!(offset_of!(VehicleInput, handbrake), 16);
        // ADR-208 D3 : tangage, roulis et lacet suivent les cinq d'avant ; les commandes génériques passent à 16 bits.
        assert_eq!(offset_of!(VehicleInput, pitch), 20);
        assert_eq!(offset_of!(VehicleInput, roll), 24);
        assert_eq!(offset_of!(VehicleInput, yaw), 28);
        assert_eq!(offset_of!(VehicleInput, gear), 32);
        assert_eq!(offset_of!(VehicleInput, native_flags), 33);
        assert_eq!(offset_of!(VehicleInput, flags), 34);
        assert_eq!(VehicleInput::BYTES, 36);
        let entree = VehicleInput {
            throttle: 0.5,
            brake: 0.25,
            steer: -0.75,
            clutch: 0.125,
            handbrake: 1.0,
            pitch: -0.5,
            roll: 0.25,
            yaw: 1.0,
            gear: -1,
            native_flags: native_input_flags::IGNITION,
            flags: 0,
        };
        let mut octets = Vec::new();
        entree.write_le(&mut octets);
        assert_eq!(octets.len(), VehicleInput::BYTES);
        assert_eq!(
            &octets[20..24],
            &(-0.5f32).to_le_bytes(),
            "le tangage, à l'octet 20"
        );
        assert_eq!(
            &octets[28..32],
            &1.0f32.to_le_bytes(),
            "le lacet, à l'octet 28"
        );
        assert_eq!(VehicleInput::read_le(&octets), Some(entree));
        assert_eq!(VehicleInput::read_le(&octets[..35]), None);
        assert_eq!(entree.sanitized(), (entree, false));
        // Les commandes 9 à 16 se relisent : l'octet fort du mot de 16 bits.
        let haute = VehicleInput {
            flags: 0x8001,
            ..VehicleInput::NONE
        };
        let mut octets = Vec::new();
        haute.write_le(&mut octets);
        assert_eq!(&octets[34..36], &[0x01, 0x80]);
        assert_eq!(VehicleInput::read_le(&octets), Some(haute));

        let folle = VehicleInput {
            throttle: f32::NAN,
            brake: 7.0,
            steer: -9.0,
            clutch: f32::INFINITY,
            handbrake: -2.0,
            pitch: -3.0,
            roll: 2.5,
            yaw: f32::NAN,
            gear: 4,
            native_flags: 0xFF,
            flags: 0xFFFF,
        };
        let bornee = VehicleInput {
            throttle: 0.0,
            brake: 1.0,
            steer: -1.0,
            clutch: 0.0,
            handbrake: 0.0,
            pitch: -1.0,
            roll: 1.0,
            yaw: 0.0,
            gear: 4,
            native_flags: native_input_flags::ALL,
            flags: 0,
        };
        assert_eq!(folle.sanitized(), (bornee, true));
        // Un tangage, un roulis ou un lacet non fini se compte seul (R-1110).
        for axe in 0..3 {
            let mut seule = VehicleInput::NONE;
            *[&mut seule.pitch, &mut seule.roll, &mut seule.yaw][axe] = f32::INFINITY;
            assert_eq!(seule.sanitized(), (VehicleInput::NONE, true), "axe {axe}");
        }
        assert_eq!(
            native_input_flags::ALL,
            0b1_1111,
            "le contact et quatre moteurs"
        );
        assert_eq!(native_input_flags::motor(0), 0b10);
        assert_eq!(native_input_flags::motor(3), 0b1_0000);
        assert_eq!(native_input_flags::motor(4), 0, "pas de cinquième moteur");
        assert!(!VehicleInput::NONE.moves());
        let immobile = VehicleInput {
            handbrake: 1.0,
            clutch: 1.0,
            gear: 2,
            ..VehicleInput::NONE
        };
        assert!(!immobile.moves(), "frein à main, embrayage, rapport");
        let braque = VehicleInput {
            steer: -0.1,
            ..VehicleInput::NONE
        };
        assert!(braque.moves());
        // ADR-208 D3 : tangage, roulis et lacet font bouger le véhicule, chacun seul, dans les deux sens.
        for valeur in [-0.25f32, 0.25] {
            for axe in 0..3 {
                let mut tenu = VehicleInput::NONE;
                *[&mut tenu.pitch, &mut tenu.roll, &mut tenu.yaw][axe] = valeur;
                assert!(tenu.moves(), "axe {axe} à {valeur}");
            }
        }
    }

    #[test]
    fn une_section_coupee_est_tronquee() {
        let bytes = octets(&vehicule());
        assert_eq!(lire(&bytes[..bytes.len() - 1]), Err(DefnError::Truncated));
    }

    #[test]
    fn r1052_de_zero_a_trente_deux_roues() {
        let mut v = vehicule();
        v.wheels = vec![roue(1); 33];
        assert_eq!(lire(&octets(&v)), Err(DefnError::Field("wheels")));
        v.wheels = vec![roue(1); 32];
        assert!(lire(&octets(&v)).is_ok());
        // ADR-204 D3 : un véhicule sans roue.
        v.wheels = Vec::new();
        let bytes = octets(&v);
        assert_eq!(lire(&bytes), Ok((v, bytes.len())));
    }

    fn tuyere() -> ThrusterDesc {
        ThrusterDesc {
            node: 4,
            drive: thruster_drive::DIRECT,
            store: 0,
            flags: 0,
            axis: [0.0, 0.0, 1.0],
            max_thrust: 4000.0,
            reverse: 0.4,
            response: 0.3,
            max_torque: 0.0,
            shaft_rpm: 0.0,
            consumption: vec![[0.0, 0.0], [1.0, 120.0]],
        }
    }

    fn helice() -> ThrusterDesc {
        ThrusterDesc {
            node: 5,
            drive: thruster_drive::SHAFT,
            store: NO_STORE,
            flags: thruster_flags::COMMANDED,
            axis: [0.0, 0.0, -2.0],
            max_thrust: 2500.0,
            reverse: 0.5,
            response: 0.0,
            max_torque: 180.0,
            shaft_rpm: 2400.0,
            consumption: Vec::new(),
        }
    }

    fn a_propulseurs() -> VehicleDesc {
        let mut v = vehicule();
        v.wheels = Vec::new();
        v.energy.capacities[0] = 50.0;
        v.thrusters = vec![tuyere(), helice()];
        v
    }

    #[test]
    fn adr204_d3_les_propulseurs_se_relisent_et_leur_taille_est_celle_annoncee() {
        let v = a_propulseurs();
        let bytes = octets(&v);
        assert_eq!(
            bytes.len(),
            VehicleDesc::HEADER_BYTES
                + 2 * 8
                + 3 * 4
                + AeroSurfaceDesc::BYTES
                + 2 * ThrusterDesc::BYTES
                + 2 * 8
                + RailDesc::HEADER_BYTES
                + FoilDesc::HEADER_BYTES
                + EnvelopeDesc::HEADER_BYTES
                + ThermalDesc::HEADER_BYTES
                + WakeDesc::HEADER_BYTES,
            "deux propulseurs de 48 octets, la consommation de la tuyère, l'en-tête des rails (DEFN 10), celui des profils
             celui des enveloppes (DEFN 11), celui des températures (DEFN 13) et celui du sillage (DEFN 14)"
        );
        // L'en-tête porte leur nombre au rang 172, puis un réservé.
        assert_eq!(u16::from_le_bytes([bytes[172], bytes[173]]), 2);
        assert_eq!([bytes[174], bytes[175]], [0, 0]);
        assert_eq!(lire(&bytes), Ok((v, bytes.len())));
        assert_eq!(MAX_THRUSTERS, 16);
        let mut trop = a_propulseurs();
        trop.thrusters = vec![tuyere(); 17];
        assert_eq!(
            lire(&octets(&trop)),
            Err(DefnError::Field("propulsion.thrusters"))
        );
    }

    #[test]
    fn adr204_d3_un_propulseur_hors_bornes_est_refuse_par_son_champ() {
        type Faussaire = fn(&mut ThrusterDesc);
        let directs: [(Faussaire, &str); 14] = [
            (|t| t.node = 99, "propulsion.thrusters.node"),
            (|t| t.drive = 2, "propulsion.thrusters"),
            (|t| t.flags = 1 << 3, "propulsion.thrusters"),
            (|t| t.axis = [0.0, 0.0, 0.0009], "propulsion.thrusters.axis"),
            (|t| t.axis = [f32::NAN, 0.0, 1.0], "propulsion.thrusters"),
            (|t| t.max_thrust = 0.0, "propulsion.thrusters.max_thrust"),
            (
                |t| t.max_thrust = 1.0e7 * 1.001,
                "propulsion.thrusters.max_thrust",
            ),
            (|t| t.reverse = 1.01, "propulsion.thrusters.reverse"),
            (|t| t.reverse = -0.01, "propulsion.thrusters.reverse"),
            (|t| t.response = 10.01, "propulsion.thrusters.response"),
            (|t| t.max_torque = 5.0, "propulsion.thrusters.max_torque"),
            (|t| t.store = 2, "propulsion.thrusters.store"),
            (|t| t.consumption.clear(), "propulsion.thrusters.store"),
            (
                |t| t.consumption = vec![[0.5, 1.0], [0.5, 2.0]],
                "propulsion.thrusters.consumption",
            ),
        ];
        for (fausser, champ) in directs {
            let mut v = a_propulseurs();
            fausser(&mut v.thrusters[0]);
            assert_eq!(lire(&octets(&v)), Err(DefnError::Field(champ)), "{champ}");
        }
        let menes: [(Faussaire, &str); 5] = [
            (|t| t.max_torque = 0.0, "propulsion.thrusters.max_torque"),
            (
                |t| t.max_torque = 1.0e6 * 1.001,
                "propulsion.thrusters.max_torque",
            ),
            (|t| t.shaft_rpm = 0.0, "propulsion.thrusters.shaft_rpm"),
            (
                |t| t.shaft_rpm = 1.0e5 * 1.001,
                "propulsion.thrusters.shaft_rpm",
            ),
            (|t| t.store = 0, "propulsion.thrusters.store"),
        ];
        for (fausser, champ) in menes {
            let mut v = a_propulseurs();
            fausser(&mut v.thrusters[1]);
            assert_eq!(lire(&octets(&v)), Err(DefnError::Field(champ)), "{champ}");
        }
        // Mené par l'arbre sans groupe motopropulseur : rien ne le mène.
        let mut seul = a_propulseurs();
        seul.flags = 0;
        assert_eq!(
            lire(&octets(&seul)),
            Err(DefnError::Field("propulsion.thrusters.drive"))
        );
        // Les bornes elles-mêmes sont admises.
        let mut bornes = a_propulseurs();
        bornes.thrusters[0].max_thrust = ThrusterDesc::MAX_THRUST;
        bornes.thrusters[0].reverse = 1.0;
        bornes.thrusters[0].response = ThrusterDesc::MAX_RESPONSE;
        bornes.thrusters[0].axis = [0.0, 0.001, 0.0];
        bornes.thrusters[1].max_torque = ThrusterDesc::MAX_TORQUE;
        bornes.thrusters[1].shaft_rpm = ThrusterDesc::MAX_SHAFT_RPM;
        assert!(lire(&octets(&bornes)).is_ok());
    }

    #[test]
    fn adr218_un_rapport_de_bogie_fait_quarante_octets_et_se_relit() {
        let report = BogieReport {
            handle: crate::dm::handle::Handle::new(9, 2),
            bogie: 3,
            flags: bogie_report_flags::ON_TRACK | bogie_report_flags::FORWARD,
            track: 17,
            segment: 4,
            abscissa: 12.5,
            speed: -3.25,
            travel: 140.0,
            grade: 0.1,
            curvature: 2.0,
        };
        let mut out = Vec::new();
        BogieReport::write_section(&[report, report], &mut out);
        assert_eq!(
            out.len(),
            BogieReport::SECTION_HEADER_BYTES + 2 * BogieReport::BYTES
        );
        assert_eq!(std::mem::size_of::<BogieReport>(), BogieReport::BYTES);
        assert_eq!(BogieReport::read_section(&out), Some(vec![report, report]));
        assert_eq!(BogieReport::read_section(&out[..out.len() - 1]), None);
    }

    fn bogie() -> RailBogieDesc {
        RailBogieDesc {
            node: 4,
            axle_count: 2,
            retention: rail_retention::GRAVITY,
            end: rail_end::OPEN,
            driven: false,
            axles: [0.6, -0.6, 0.0, 0.0],
            height: 0.35,
            break_force: 0.0,
            derail_ratio: 1.0,
            flange: 0.0625,
        }
    }

    #[test]
    fn adr218_les_rails_se_relisent_en_fin_de_section_et_leur_taille_est_celle_annoncee() {
        let sans = vehicule();
        // Sans rails : l'en-tête seul, à zéro.
        let nus = octets(&sans);
        assert_eq!(&nus[nus.len() - RailDesc::HEADER_BYTES..], &[0, 0, 0, 0]);
        assert_eq!(lire(&nus), Ok((sans.clone(), nus.len())));
        let mut v = vehicule();
        v.rail = Some(RailDesc {
            bogies: vec![
                bogie(),
                RailBogieDesc {
                    node: 5,
                    axle_count: 1,
                    retention: rail_retention::CAPTIVE,
                    end: rail_end::BUFFER,
                    driven: false,
                    axles: [0.0; 4],
                    break_force: 5.0e4,
                    ..bogie()
                },
            ],
            powered: Some(PoweredRailDesc {
                on_speed: 8.0,
                on_force: 2000.0,
                off_force: 4000.0,
            }),
            traction: None,
        });
        let bytes = octets(&v);
        assert_eq!(
            bytes.len(),
            nus.len() + RailDesc::POWERED_BYTES + 2 * RailDesc::BOGIE_BYTES
        );
        assert_eq!(RailDesc::BOGIE_BYTES, 40);
        assert_eq!(lire(&bytes), Ok((v.clone(), bytes.len())));
        // Sans rails motorisés, seize octets de moins.
        let mut sans_moteur = v.clone();
        sans_moteur.rail.as_mut().unwrap().powered = None;
        let b = octets(&sans_moteur);
        assert_eq!(b.len(), bytes.len() - RailDesc::POWERED_BYTES);
        assert_eq!(lire(&b), Ok((sans_moteur, b.len())));
        // Un véhicule à rails peut n'avoir aucune roue (R-1096 amendée, ADR-218 D3).
        let mut wagon = v;
        wagon.wheels.clear();
        let b = octets(&wagon);
        assert_eq!(lire(&b), Ok((wagon, b.len())));
    }

    /// ADR-218 D6, tranche 4 : la traction et les bogies moteurs se relisent à l'identique, et chacun demande l'autre.
    #[test]
    fn t4_la_traction_et_les_bogies_moteurs_se_relisent_et_se_demandent() {
        let traction = TractionDesc {
            force: 40_000.0,
            max_speed: 25.0,
            reverse_speed: 5.0,
            brake_force: 60_000.0,
            hold_force: 20_000.0,
        };
        let mut v = vehicule();
        v.rail = Some(RailDesc {
            bogies: vec![
                RailBogieDesc {
                    driven: true,
                    ..bogie()
                },
                RailBogieDesc { node: 5, ..bogie() },
            ],
            powered: None,
            traction: Some(traction),
        });
        let bytes = octets(&v);
        assert_eq!(lire(&bytes), Ok((v.clone(), bytes.len())));
        let sans = {
            let mut s = v.clone();
            s.rail.as_mut().unwrap().traction = None;
            octets(&s).len()
        };
        assert_eq!(bytes.len() - sans, RailDesc::TRACTION_BYTES);
        // Un bogie moteur sans traction, une traction sans bogie moteur : refusés par leur champ.
        let mut sans_traction = v.clone();
        sans_traction.rail.as_mut().unwrap().traction = None;
        assert_eq!(
            lire(&octets(&sans_traction)),
            Err(DefnError::Field("rail.traction"))
        );
        let mut sans_moteur = v.clone();
        sans_moteur.rail.as_mut().unwrap().bogies[0].driven = false;
        assert_eq!(
            lire(&octets(&sans_moteur)),
            Err(DefnError::Field("rail.traction"))
        );
        // Des valeurs hors bornes.
        let faux: [fn(&mut TractionDesc); 5] = [
            |t| t.force = 0.0,
            |t| t.max_speed = RailDesc::MAX_SPEED * 1.01,
            |t| t.reverse_speed = -1.0,
            |t| t.brake_force = f32::NAN,
            |t| t.hold_force = RailDesc::MAX_FORCE * 2.0,
        ];
        for (rang, fausser) in faux.iter().enumerate() {
            let mut t = traction;
            fausser(&mut t);
            let mut mauvais = v.clone();
            mauvais.rail.as_mut().unwrap().traction = Some(t);
            assert_eq!(
                lire(&octets(&mauvais)),
                Err(DefnError::Field("rail.traction")),
                "faux n° {rang}"
            );
        }
    }

    /// T-347 (fusion des chantiers d'ADR-217 à ADR-219) : en fin de section, l'équilibre, puis les rails, puis les
    /// pattes. Un véhicule qui les déclare tous, roues comprises, se relit à l'identique, et sa taille est celle de la
    /// section nue plus ce que chacun ajoute seul ; sans roue ni équilibre, rails et pattes se relisent encore.
    #[test]
    fn t347_equilibre_rails_et_pattes_se_suivent_en_fin_de_section() {
        let nue = octets(&vehicule()).len();
        let seul = |v: VehicleDesc| octets(&v).len() - nue;
        let rail = RailDesc {
            bogies: vec![bogie()],
            powered: None,
            traction: None,
        };
        let tout = VehicleDesc {
            balance: Some(equilibre()),
            rail: Some(rail.clone()),
            legs: Some(pattes()),
            ..vehicule()
        };
        let bytes = octets(&tout);
        assert_eq!(
            bytes.len() - nue,
            seul(VehicleDesc {
                balance: Some(equilibre()),
                ..vehicule()
            }) + seul(VehicleDesc {
                rail: Some(rail.clone()),
                ..vehicule()
            }) + seul(VehicleDesc {
                legs: Some(pattes()),
                ..vehicule()
            })
        );
        assert_eq!(lire(&bytes), Ok((tout.clone(), bytes.len())));
        let mut sans_roue = tout;
        sans_roue.wheels.clear();
        sans_roue.balance = None;
        let b = octets(&sans_roue);
        assert_eq!(lire(&b), Ok((sans_roue, b.len())));
    }

    #[test]
    fn adr218_des_rails_hors_bornes_sont_refuses_par_leur_champ() {
        type Faussaire = fn(&mut RailBogieDesc);
        let faux: [Faussaire; 11] = [
            |b| b.axle_count = 0,
            |b| b.axle_count = 5,
            |b| b.axles[3] = 0.5,
            |b| b.axles[0] = RailDesc::MAX_REACH * 1.01,
            |b| b.retention = rail_retention::LAST + 1,
            |b| b.end = rail_end::LAST + 1,
            |b| b.height = -0.1,
            |b| b.break_force = -1.0,
            |b| b.derail_ratio = 0.0,
            |b| b.flange = 0.0,
            |b| b.derail_ratio = RailDesc::MAX_DERAIL_RATIO * 1.01,
        ];
        for (rang, fausser) in faux.iter().enumerate() {
            let mut b = bogie();
            fausser(&mut b);
            let mut v = vehicule();
            v.rail = Some(RailDesc {
                bogies: vec![b],
                powered: None,
                traction: None,
            });
            assert_eq!(
                lire(&octets(&v)),
                Err(DefnError::Field("rail.bogies")),
                "faux n° {rang}"
            );
        }
        // Retenu, il n'a besoin ni de rapport ni de boudin.
        let mut retenu = vehicule();
        retenu.rail = Some(RailDesc {
            bogies: vec![RailBogieDesc {
                retention: rail_retention::CAPTIVE,
                derail_ratio: 0.0,
                flange: 0.0,
                ..bogie()
            }],
            powered: None,
            traction: None,
        });
        assert!(lire(&octets(&retenu)).is_ok());
        // Un node qui n'en est pas un.
        let mut v = vehicule();
        v.rail = Some(RailDesc {
            bogies: vec![RailBogieDesc { node: 9, ..bogie() }],
            powered: None,
            traction: None,
        });
        assert_eq!(lire(&octets(&v)), Err(DefnError::Field("rail.bogies.node")));
        // Des rails motorisés hors bornes, ou sans bogie.
        let mut v = vehicule();
        v.rail = Some(RailDesc {
            bogies: vec![bogie()],
            powered: Some(PoweredRailDesc {
                on_speed: -1.0,
                on_force: 1.0,
                off_force: 1.0,
            }),
            traction: None,
        });
        assert_eq!(
            lire(&octets(&v)),
            Err(DefnError::Field("rail.powered_rail"))
        );
        // La fin des rails précède l'en-tête des profils et celui des enveloppes (`DEFN` 11).
        let mut bytes = octets(&vehicule());
        let fin = bytes.len()
            - FoilDesc::HEADER_BYTES
            - EnvelopeDesc::HEADER_BYTES
            - ThermalDesc::HEADER_BYTES
            - WakeDesc::HEADER_BYTES;
        bytes[fin - 3] = RailDesc::POWERED;
        bytes.splice(fin..fin, [0u8; 16]);
        assert_eq!(lire(&bytes), Err(DefnError::Field("rail")));
        // Un remplissage non nul, un drapeau inconnu, trop de bogies.
        for (rang, octet) in [(2usize, 4u8), (3, 1), (4, 1)] {
            let mut bytes = octets(&vehicule());
            let fin = bytes.len()
                - FoilDesc::HEADER_BYTES
                - EnvelopeDesc::HEADER_BYTES
                - ThermalDesc::HEADER_BYTES
                - WakeDesc::HEADER_BYTES;
            let at = fin - RailDesc::HEADER_BYTES + rang - 1;
            bytes[at] = octet;
            assert_eq!(lire(&bytes), Err(DefnError::Field("rail")), "octet {rang}");
        }
        let mut bytes = octets(&vehicule());
        let fin = bytes.len()
            - FoilDesc::HEADER_BYTES
            - EnvelopeDesc::HEADER_BYTES
            - ThermalDesc::HEADER_BYTES
            - WakeDesc::HEADER_BYTES;
        bytes[fin - RailDesc::HEADER_BYTES] = 33;
        assert_eq!(lire(&bytes), Err(DefnError::Field("rail")));
    }

    fn equilibre() -> BalanceDesc {
        BalanceDesc {
            max_lean: 0.8,
            fall_angle: 1.0,
            response: 8.0,
            damping: 1.0,
            max_torque: 3000.0,
            rest_speed: 1.0,
            parked: balance_parked::UPRIGHT,
            rider_pitch_torque: 400.0,
            assist: 1.0,
        }
    }

    #[test]
    fn adr215_l_equilibre_se_relit_en_fin_de_section_et_sa_taille_est_celle_annoncee() {
        let sans = vehicule();
        let mut v = vehicule();
        v.balance = Some(BalanceDesc {
            parked: balance_parked::FREE,
            ..equilibre()
        });
        let bytes = octets(&v);
        assert_eq!(bytes.len(), octets(&sans).len() + BalanceDesc::BYTES);
        assert_eq!(BalanceDesc::BYTES, 32);
        // L'en-tête le dit au rang 174, après le nombre de propulseurs ; l'octet suivant reste à zéro.
        assert_eq!([bytes[174], bytes[175]], [1, 0]);
        assert_eq!(lire(&bytes), Ok((v, bytes.len())));
        assert_eq!([octets(&sans)[174], octets(&sans)[175]], [0, 0]);
    }

    #[test]
    fn adr215_d1_un_equilibre_hors_bornes_ou_sans_roue_est_refuse_par_son_champ() {
        type Faussaire = fn(&mut BalanceDesc);
        let faux: [Faussaire; 15] = [
            |b| b.max_lean = 0.0,
            |b| b.max_lean = BalanceDesc::MAX_LEAN * 1.001,
            |b| b.fall_angle = b.max_lean,
            |b| b.fall_angle = BalanceDesc::MAX_FALL_ANGLE * 1.001,
            |b| b.response = 0.0,
            |b| b.response = BalanceDesc::MAX_RESPONSE * 1.001,
            |b| b.damping = -0.01,
            |b| b.damping = BalanceDesc::MAX_DAMPING * 1.001,
            |b| b.max_torque = -1.0,
            |b| b.max_torque = BalanceDesc::MAX_TORQUE * 1.001,
            |b| b.rest_speed = -0.01,
            |b| b.rest_speed = BalanceDesc::MAX_REST_SPEED * 1.001,
            |b| b.parked = balance_parked::LAST + 1,
            |b| b.rider_pitch_torque = -1.0,
            |b| b.rider_pitch_torque = BalanceDesc::MAX_TORQUE * 1.001,
        ];
        for (rang, fausser) in faux.iter().enumerate() {
            let mut v = vehicule();
            let mut b = equilibre();
            fausser(&mut b);
            v.balance = Some(b);
            assert_eq!(
                lire(&octets(&v)),
                Err(DefnError::Field("balance")),
                "faux n° {rang}"
            );
        }
        // Un NaN est refusé comme tout champ non fini.
        let mut nan = vehicule();
        nan.balance = Some(BalanceDesc {
            damping: f32::NAN,
            ..equilibre()
        });
        assert_eq!(lire(&octets(&nan)), Err(DefnError::Field("balance")));
        // Sans roue, rien à tenir.
        let mut sans_roue = vehicule();
        sans_roue.wheels.clear();
        sans_roue.balance = Some(equilibre());
        assert_eq!(lire(&octets(&sans_roue)), Err(DefnError::Field("balance")));
        // Un octet d'en-tête autre que 0 ou 1, ou un remplissage non nul, est refusé.
        let mut bytes = octets(&vehicule());
        bytes[174] = 2;
        assert_eq!(lire(&bytes), Err(DefnError::Field("balance")));
        let mut v = vehicule();
        v.balance = Some(equilibre());
        let mut bytes = octets(&v);
        // Le dernier octet de l'équilibre précède l'en-tête des rails (`DEFN` 10).
        let fin = bytes.len()
            - RailDesc::HEADER_BYTES
            - FoilDesc::HEADER_BYTES
            - EnvelopeDesc::HEADER_BYTES
            - ThermalDesc::HEADER_BYTES
            - WakeDesc::HEADER_BYTES;
        bytes[fin - 1] = 1;
        assert_eq!(lire(&bytes), Err(DefnError::Field("balance")));
        // Les bornes elles-mêmes sont admises.
        let mut bornes = vehicule();
        bornes.balance = Some(BalanceDesc {
            max_lean: BalanceDesc::MAX_LEAN,
            fall_angle: BalanceDesc::MAX_FALL_ANGLE,
            response: BalanceDesc::MAX_RESPONSE,
            damping: BalanceDesc::MAX_DAMPING,
            max_torque: BalanceDesc::MAX_TORQUE,
            rest_speed: BalanceDesc::MAX_REST_SPEED,
            rider_pitch_torque: BalanceDesc::MAX_TORQUE,
            ..equilibre()
        });
        assert!(lire(&octets(&bornes)).is_ok());
    }

    #[test]
    fn adr204_d3_le_rapport_d_un_propulseur_fait_vingt_octets_et_se_relit() {
        let report = ThrusterReport {
            handle: crate::dm::handle::Handle::new(9, 2),
            index: 3,
            rpm: -1200,
            thrust: -1600.0,
            level: 0.4,
        };
        let mut section = Vec::new();
        ThrusterReport::write_section(&[report, report], &mut section);
        assert_eq!(
            section.len(),
            ThrusterReport::SECTION_HEADER_BYTES + 2 * ThrusterReport::BYTES
        );
        assert_eq!(&section[8..12], &9u32.to_le_bytes());
        assert_eq!(&section[16..18], &3u16.to_le_bytes());
        assert_eq!(
            &section[18..20],
            &(-1200i16).to_le_bytes(),
            "le régime, sur les deux octets jusque-là réservés"
        );
        assert_eq!(&section[20..24], &(-1600.0f32).to_le_bytes());
        assert_eq!(
            ThrusterReport::read_section(&section),
            Some(vec![report, report])
        );
        assert_eq!(
            ThrusterReport::read_section(&section[..section.len() - 1]),
            None
        );
    }

    #[test]
    fn t1593_le_regime_d_un_arbre_se_quantifie_a_deux_tours_par_minute_borne_et_fini() {
        assert_eq!(ThrusterReport::quantize_rpm(2400.0), 1200);
        assert_eq!(ThrusterReport::quantize_rpm(2401.2), 1201, "au plus proche");
        assert_eq!(ThrusterReport::quantize_rpm(-3000.0), -1500);
        assert_eq!(ThrusterReport::quantize_rpm(1.0e9), i16::MAX);
        assert_eq!(
            ThrusterReport::quantize_rpm(-1.0e9),
            -i16::MAX,
            "jamais i16::MIN, que le réseau refuse"
        );
        assert_eq!(ThrusterReport::quantize_rpm(f32::NAN), 0);
        assert_eq!(ThrusterReport::quantize_rpm(f32::INFINITY), 0);
    }

    #[test]
    fn une_forme_fausse_est_refusee_par_son_champ() {
        type Faussaire = fn(&mut VehicleDesc);
        let cas: [(Faussaire, &str); 9] = [
            (|v| v.wheels[0].node = 99, "wheels.node"),
            (|v| v.wheels[0].axle = 2, "wheels.axle"),
            (|v| v.wheels[0].flags = 1 << 7, "wheels.flags"),
            (|v| v.wheels[0].radius = 0.0, "wheels.radius"),
            (
                |v| v.wheels[0].suspension.max_travel = 0.0,
                "wheels.suspension",
            ),
            (|v| v.wheels[0].long.tail_slip = 0.01, "wheels.tire"),
            (|v| v.engine.max_rpm = f32::NAN, "engine"),
            (|v| v.torque_curve[1][0] = 0.0, "engine.torque_curve"),
            (|v| v.assists.stability_yaw_tolerance = 0.0, "assists"),
        ];
        for (fausser, champ) in cas {
            let mut v = vehicule();
            fausser(&mut v);
            assert_eq!(lire(&octets(&v)), Err(DefnError::Field(champ)));
        }
    }

    #[test]
    fn adr182_les_reserves_d_une_definition_se_relisent_et_leurs_refus_sont_nommes() {
        let mut avec = vehicule();
        avec.energy = EnergyDesc {
            capacities: [40.0, 1.0, 0.0, 200.0],
            fuel_store: 0,
            battery_store: 1,
            starter_draw: 0.02,
            charge_rate: 0.002,
            consumption: vec![[0.0, 0.4], [1.0, 9.0]],
        };
        let octets_energie = octets(&avec);
        assert_eq!(octets_energie.len(), octets(&vehicule()).len() + 16);
        assert_eq!(
            lire(&octets_energie),
            Ok((avec.clone(), octets_energie.len()))
        );

        let refus = |mutation: &dyn Fn(&mut VehicleDesc)| {
            let mut d = avec.clone();
            mutation(&mut d);
            lire(&octets(&d)).err()
        };
        let energie = Some(DefnError::Field("energy"));
        assert_eq!(refus(&|d| d.energy.capacities[3] = -1.0), energie);
        assert_eq!(refus(&|d| d.energy.capacities[2] = f32::NAN), energie);
        assert_eq!(refus(&|d| d.energy.starter_draw = f32::INFINITY), energie);
        assert_eq!(
            refus(&|d| d.energy.fuel_store = 2),
            energie,
            "une réserve vide ne se brûle pas"
        );
        assert_eq!(
            refus(&|d| d.energy.battery_store = 4),
            energie,
            "un rang hors table"
        );
        assert_eq!(
            refus(&|d| d.energy.battery_store = 0),
            energie,
            "le moteur et le démarreur ont chacun la leur"
        );
        assert_eq!(
            refus(&|d| d.energy.consumption = vec![[0.5, 1.0], [0.5, 2.0]]),
            Some(DefnError::Field("energy.consumption")),
            "charges strictement croissantes"
        );
        assert_eq!(
            refus(&|d| d.energy.consumption = vec![[0.0, 1.0], [2.0, 2.0]]),
            Some(DefnError::Field("energy.consumption")),
            "charge dans [0, 1]"
        );
        assert_eq!(
            refus(&|d| d.energy.consumption.clear()),
            Some(DefnError::Field("energy.consumption")),
            "une réserve brûlée a une consommation"
        );
        assert_eq!(
            refus(&|d| d.energy = EnergyDesc {
                consumption: vec![[0.0, 1.0]],
                ..EnergyDesc::NONE
            }),
            Some(DefnError::Field("energy.consumption")),
            "pas de réserve brûlée, pas de consommation"
        );
        let mut citerne = avec.clone();
        citerne.energy.fuel_store = NO_STORE;
        citerne.energy.battery_store = NO_STORE;
        citerne.energy.consumption.clear();
        assert!(
            lire(&octets(&citerne)).is_ok(),
            "des réserves sans moteur : une citerne"
        );
    }

    /// Un moteur arrière sur la réserve de rang 2, par ses deux roues.
    fn moteur_arriere() -> MotorDesc {
        MotorDesc {
            store: 2,
            coupling: motor_coupling::WHEELS,
            wheels: 0b10,
            max_rpm: 9000.0,
            efficiency: 0.9,
            ratio: 9.0,
            regen_lift_off: 40.0,
            regen_brake: 120.0,
            regen_efficiency: 0.7,
            torque_curve: vec![[0.0, 250.0], [4000.0, 250.0], [9000.0, 110.0]],
        }
    }

    #[test]
    fn adr182_d3_les_moteurs_d_une_definition_se_relisent_et_leurs_refus_sont_nommes() {
        let mut avec = vehicule();
        avec.energy = EnergyDesc {
            capacities: [40.0, 0.0, 55.0, 0.0],
            fuel_store: 0,
            consumption: vec![[0.0, 1.0]],
            ..EnergyDesc::NONE
        };
        let sans = octets(&avec).len();
        avec.motors = vec![moteur_arriere()];
        let ecrits = octets(&avec);
        assert_eq!(ecrits.len(), sans + MotorDesc::BYTES + 3 * 8);
        assert_eq!(lire(&ecrits), Ok((avec.clone(), ecrits.len())));
        let mut par_la_boite = avec.clone();
        par_la_boite.motors[0].coupling = motor_coupling::TRANSMISSION;
        par_la_boite.motors[0].wheels = 0;
        par_la_boite.motors[0].ratio = 0.0;
        assert!(lire(&octets(&par_la_boite)).is_ok(), "couplé à la boîte");

        let refus = |mutation: &dyn Fn(&mut VehicleDesc)| {
            let mut d = avec.clone();
            mutation(&mut d);
            lire(&octets(&d)).err()
        };
        let moteurs = Some(DefnError::Field("motors"));
        assert_eq!(refus(&|d| d.motors[0].store = 1), moteurs, "réserve vide");
        assert_eq!(refus(&|d| d.motors[0].store = 0), moteurs, "le carburant");
        assert_eq!(refus(&|d| d.motors[0].wheels = 0), moteurs, "aucune roue");
        assert_eq!(
            refus(&|d| d.motors[0].wheels = 0b100),
            moteurs,
            "hors des roues"
        );
        assert_eq!(refus(&|d| d.motors[0].ratio = 0.0), moteurs);
        assert_eq!(refus(&|d| d.motors[0].coupling = 2), moteurs);
        assert_eq!(refus(&|d| d.motors[0].max_rpm = 0.0), moteurs);
        assert_eq!(refus(&|d| d.motors[0].efficiency = 1.5), moteurs);
        assert_eq!(refus(&|d| d.motors[0].regen_efficiency = -0.1), moteurs);
        assert_eq!(refus(&|d| d.motors[0].regen_brake = -1.0), moteurs);
        assert_eq!(refus(&|d| d.motors[0].torque_curve.clear()), moteurs);
        assert_eq!(refus(&|d| d.motors = vec![moteur_arriere(); 5]), moteurs);
        assert_eq!(
            refus(&|d| d.motors[0].torque_curve[1][0] = 0.0),
            Some(DefnError::Field("motors.torque_curve"))
        );
        assert_eq!(
            refus(&|d| d.flags &= !vehicle_flags::POWERTRAIN),
            Some(DefnError::Field("vehicle.flags")),
            "un moteur est un groupe motopropulseur"
        );

        // Sans moteur à combustion : la courbe de couple peut manquer, un moteur électrique non.
        let mut electrique = avec.clone();
        electrique.flags |= vehicle_flags::NO_ENGINE;
        electrique.torque_curve.clear();
        assert!(lire(&octets(&electrique)).is_ok());
        electrique.motors.clear();
        assert_eq!(
            lire(&octets(&electrique)).err(),
            Some(DefnError::Field("vehicle.flags"))
        );
    }

    #[test]
    fn adr182_d4_le_prolongateur_se_relit_et_ses_refus_sont_nommes() {
        let mut avec = vehicule();
        avec.energy = EnergyDesc {
            capacities: [40.0, 0.0, 12.0, 0.0],
            fuel_store: 0,
            consumption: vec![[0.0, 1.0]],
            ..EnergyDesc::NONE
        };
        avec.motors = vec![moteur_arriere()];
        avec.generator = Some(GeneratorDesc {
            store: 2,
            power_kw: 30.0,
            efficiency: 0.9,
            start_below: 0.2,
            stop_above: 0.8,
        });
        let ecrits = octets(&avec);
        assert_eq!(lire(&ecrits), Ok((avec.clone(), ecrits.len())));
        let refus = |mutation: &dyn Fn(&mut VehicleDesc)| {
            let mut d = avec.clone();
            mutation(&mut d);
            lire(&octets(&d)).err()
        };
        let refuse = Some(DefnError::Field("generator"));
        let g = |f: fn(&mut GeneratorDesc)| {
            move |d: &mut VehicleDesc| f(d.generator.as_mut().expect("prolongateur"))
        };
        assert_eq!(refus(&g(|g| g.store = 1)), refuse, "réserve vide");
        assert_eq!(refus(&g(|g| g.store = 0)), refuse, "le carburant");
        assert_eq!(refus(&g(|g| g.power_kw = 0.0)), refuse);
        assert_eq!(refus(&g(|g| g.efficiency = 1.5)), refuse);
        assert_eq!(refus(&g(|g| g.start_below = 0.8)), refuse, "seuils croisés");
        assert_eq!(refus(&g(|g| g.stop_above = 1.5)), refuse);
        assert_eq!(
            refus(&|d| d.flags |= vehicle_flags::NO_ENGINE),
            refuse,
            "sans moteur à combustion, rien à brûler"
        );
    }

    #[test]
    fn adr176_d4_l_usure_du_pneu_d_une_roue_se_relit_et_ses_refus_sont_nommes() {
        let mut avec = vehicule();
        avec.wheels[0].wear_rate = 0.02;
        avec.wheels[0].wear_grip_loss = 0.25;
        let octets_usure = octets(&avec);
        assert_eq!(octets_usure.len(), octets(&vehicule()).len());
        assert_eq!(lire(&octets_usure), Ok((avec.clone(), octets_usure.len())));

        let refus = |mutation: &dyn Fn(&mut VehicleDesc)| {
            let mut d = avec.clone();
            mutation(&mut d);
            lire(&octets(&d)).err()
        };
        assert_eq!(
            refus(&|d| d.wheels[0].wear_rate = -1.0),
            Some(DefnError::Field("wheels.wear"))
        );
        assert_eq!(
            refus(&|d| d.wheels[0].wear_rate = f32::NAN),
            Some(DefnError::Field("wheels.wear"))
        );
        assert_eq!(
            refus(&|d| d.wheels[0].wear_grip_loss = 1.5),
            Some(DefnError::Field("wheels.wear"))
        );
        assert_eq!(WheelDesc::BYTES, 100);
    }

    #[test]
    fn adr176_d5_l_adherence_sous_la_pluie_d_une_roue_se_relit_et_ses_refus_sont_nommes() {
        let mut avec = vehicule();
        avec.wheels[1].wet_grip = 1.4;
        let octets_pluie = octets(&avec);
        assert_eq!(lire(&octets_pluie), Ok((avec.clone(), octets_pluie.len())));

        let refus = |valeur: f32| {
            let mut d = avec.clone();
            d.wheels[0].wet_grip = valeur;
            lire(&octets(&d)).err()
        };
        for faux in [0.0, 0.05, 4.5, f32::NAN, f32::INFINITY] {
            assert_eq!(
                refus(faux),
                Some(DefnError::Field("wheels.wet_grip")),
                "{faux}"
            );
        }
    }
}
