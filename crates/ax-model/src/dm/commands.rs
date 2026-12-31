//! Protocole de commande de `SimIn` (IF-03, ADR-114).
//!
//! Java écrit dans `SimIn` un flux ordonné : un [`CommandStreamHeader`], puis
//! `command_count` commandes (chacune un [`SimCommandHeader`] suivi d'un payload
//! propre à l'opcode), puis les impacts. Les payloads sont `repr(C)`, lus en
//! place ; leur disposition est figée et testée. Un opcode inconnu est ignoré
//! (le lecteur saute son payload) — compatibilité avant.
//!
//! `CREATE_ASSEMBLY` porte l'en-tête [`CreateAssembly`] — l'empreinte de la definition compilée
//! que le registre de la session tient (ADR-156 D4) — puis, s'il y en a un, l'état restauré
//! (ADR-153 D3). Corps, joints et colliders viennent de la definition compilée.

use super::geometry::WorldTransform;
use super::handle::Handle;
use super::physics::BodyDesc;
use super::vehicle::MAX_STORES;

/// Valeurs d'opcode (ADR-114), champ `opcode` de [`SimCommandHeader`].
pub mod opcode {
    /// Créer une assembly depuis un asset (payload `AssemblyDesc`, DM-09). C-32.
    pub const CREATE_ASSEMBLY: u32 = 0;
    /// Retirer une assembly (payload [`super::RemoveAssembly`]).
    pub const REMOVE_ASSEMBLY: u32 = 1;
    /// Imposer la pose d'un corps cinématique (payload [`super::SetKinematic`]).
    pub const SET_KINEMATIC: u32 = 2;
    /// Appliquer une force pendant le prochain pas du monde, à chacun de ses sous-pas (payload [`super::ApplyForce`],
    /// ADR-183 D1).
    pub const APPLY_FORCE: u32 = 3;
    /// Appliquer une impulsion (même payload [`super::ApplyForce`]).
    pub const APPLY_IMPULSE: u32 = 4;
    /// Régler l'environnement d'une dimension (payload [`super::SetDimensionEnv`]).
    pub const SET_DIMENSION_ENV: u32 = 5;
    /// Poser une tuile de collision solide du monde (C-38, R-640 ; en-tête
    /// [`super::SetWorldCollision`] + `box_count × [f32;6]`). ADR-117.
    pub const SET_WORLD_COLLISION: u32 = 6;
    /// Poser une tuile de collision en champ de hauteurs (C-38, R-641 ; en-tête
    /// [`super::SetWorldHeightfield`] + `rows × cols × f32`). ADR-117.
    pub const SET_WORLD_HEIGHTFIELD: u32 = 7;
    /// Poser des volumes de fluide du monde (C-38, R-642 ; en-tête
    /// [`super::SetWorldFluid`] + `box_count × [f32;7]`, la masse volumique en septième). ADR-117,
    /// ADR-213 D3.
    pub const SET_WORLD_FLUID: u32 = 8;
    /// Retirer la tuile de collision d'une section (payload [`super::RemoveWorldTile`]).
    /// ADR-117.
    pub const REMOVE_WORLD_COLLISION: u32 = 9;
    /// Retirer les volumes de fluide d'une section (payload [`super::RemoveWorldTile`]).
    /// ADR-117.
    pub const REMOVE_WORLD_FLUID: u32 = 10;
    /// Déclarer les observateurs d'une dimension pour le tick — les positions de ses
    /// joueurs (en-tête [`super::SetObservers`] + `count × [f64; 3]`). ADR-123 §2.
    pub const SET_OBSERVERS: u32 = 11;
    /// Déclarer les proxies des entités vanilla d'une dimension pour le tick (en-tête
    /// [`super::SetEntityProxies`] + `count ×` [`super::EntityProxyDesc`]). ADR-123 §5.
    pub const SET_ENTITY_PROXIES: u32 = 12;
    /// Remplacer la table des matériaux physiques de la session (en-tête
    /// [`super::SetPhysicsMaterials`] + `count ×` [`super::super::physics::PhysicsMaterial`]).
    /// ADR-149.
    pub const SET_PHYSICS_MATERIALS: u32 = 13;
    /// Gripper un joint d'une assembly à un désalignement d'ancrage ([`super::JamJoint`]).
    /// ADR-151 D6, D7.
    pub const JAM_JOINT: u32 = 14;
    /// Rompre un joint d'une assembly ([`super::BreakJoint`]). ADR-151 D5, D7.
    pub const BREAK_JOINT: u32 = 15;
    /// Une commande d'animation pour une assembly ([`super::AnimateAssembly`], puis les nodes de
    /// son masque). ADR-155, tranche 3.
    pub const ANIMATE_ASSEMBLY: u32 = 16;
    /// Les entrées du conducteur d'un véhicule ([`super::SetVehicleInput`]). ADR-159, tranche 3.
    pub const SET_VEHICLE_INPUT: u32 = 17;
    /// Les paramètres réglés d'une instance ([`super::SetParameters`], puis `gear_count × f32`). ADR-167 D6.
    pub const SET_PARAMETERS: u32 = 18;
    /// Le couple posé sur chaque roue d'un véhicule ([`super::SetWheelTorques`], puis `count × f32`). R-1082,
    /// ADR-167 D9.
    pub const SET_WHEEL_TORQUES: u32 = 19;
    /// Le rôle de tous les mondes de la simulation ([`super::SetSimMode`]). ADR-168 D1.
    pub const SET_SIM_MODE: u32 = 20;
    /// L'export, à chaque collecte, de l'état complet d'une assembly ([`super::SetStateExport`]). ADR-168 D1.
    pub const SET_STATE_EXPORT: u32 = 21;
    /// La restauration de l'état complet d'une assembly vivante ([`super::SetAssemblyState`], puis `length` octets).
    /// ADR-168 D1, R-1682.
    pub const SET_ASSEMBLY_STATE: u32 = 22;
    /// La pose de chaque corps cinématique d'une assembly pour le pas suivant ([`super::SetAssemblyPose`], puis
    /// `count` [`super::AssemblyBodyPose`]). ADR-168, précision 6c-C2.
    pub const SET_ASSEMBLY_POSE: u32 = 23;
    /// Créer une attache entre deux assemblies, ou d'une assembly au monde
    /// ([`super::super::attachments::Attach`]). ADR-171 D6.
    pub const ATTACH: u32 = 24;
    /// Défaire une attache ([`super::super::attachments::Detach`]). ADR-171 D6.
    pub const DETACH: u32 = 25;
    /// La longueur cible d'un treuil ([`super::super::attachments::SetAttachmentLength`]). ADR-171 D5.
    pub const SET_ATTACHMENT_LENGTH: u32 = 26;
    /// Poser un capteur déclaré sur un corps d'une assembly ([`super::SetSensor`]). ADR-174 D5.
    pub const SET_SENSOR: u32 = 27;
    /// Poser les réserves d'un véhicule ([`super::SetEnergy`]). ADR-176 D3, ADR-182.
    pub const SET_ENERGY: u32 = 28;
    /// Poser l'usure d'un pneu ([`super::SetWear`]). ADR-176 D4.
    pub const SET_WEAR: u32 = 29;
    /// Poser le mouillé de la route sous un véhicule ([`super::SetWet`]). ADR-176 D5.
    pub const SET_WET: u32 = 30;
    /// Appliquer un couple pendant le prochain pas du monde, à chacun de ses sous-pas (payload [`super::ApplyForce`] :
    /// le vecteur est le couple en repère monde, le point est ignoré). ADR-183 D1.
    pub const APPLY_TORQUE: u32 = 31;
    /// Déplacer d'un même mouvement rigide une assembly et celles qui lui sont attachées
    /// ([`super::MoveAssembly`]). ADR-183 D2.
    pub const MOVE_ASSEMBLY: u32 = 32;
    /// Figer une assembly, ou la rendre au moteur ([`super::SetFrozen`]). ADR-183 D3.
    pub const SET_FROZEN: u32 = 33;
    /// Un joueur aux commandes d'une assembly, ou plus ([`super::SetPiloted`]). ADR-192 D5.
    pub const SET_PILOTED: u32 = 34;
    /// La commande de chaque propulseur d'un véhicule ([`super::SetThrusters`], puis `count × f32`, et autant de niveaux
    /// avec [`super::set_thrusters_flags::LEVELS`]). ADR-204 D3, D8.
    pub const SET_THRUSTERS: u32 = 35;
    /// Les forces et les couples que les contrôleurs d'une assembly posent sur ses corps pour le prochain pas
    /// ([`super::SetBodyForces`], puis `count` [`super::BodyForce`]). ADR-204 D7.
    pub const SET_BODY_FORCES: u32 = 36;
    /// L'échelle des distances d'une dimension ([`super::SetDistanceScale`]). ADR-207 D5, CAP-113.
    pub const SET_DISTANCE_SCALE: u32 = 37;
    /// La consigne des moteurs de joints d'une assembly ([`super::SetJointMotors`], puis `count`
    /// [`super::JointMotorOrder`]). CAP-77, ADR-216 D3.
    pub const SET_JOINT_MOTORS: u32 = 38;
    /// La vitesse linéaire maximale de chaque corps d'une assembly ([`super::SetSpeedLimit`]). ADR-211 D6, CAP-107.
    pub const SET_SPEED_LIMIT: u32 = 39;
    /// Imposer la vitesse linéaire, angulaire ou les deux d'une assembly ([`super::SetAssemblyVelocity`]). ADR-211 D10,
    /// CAP-114.
    pub const SET_ASSEMBLY_VELOCITY: u32 = 40;
    /// L'horloge des rafales d'une dimension, le tick du serveur ([`super::SetEnvClock`]). ADR-214 D2, CAP-89.
    pub const SET_ENV_CLOCK: u32 = 41;
    /// Les zones d'environnement d'une dimension ([`super::SetEnvZones`], puis `count` [`super::EnvZoneDesc`]). ADR-214 D3,
    /// CAP-95.
    pub const SET_ENV_ZONES: u32 = 42;
    /// Les charges portées d'une assembly ([`super::SetLoads`], puis `count` [`super::LoadEntry`]). CAP-34,
    /// ADR-217 D7.
    pub const SET_LOADS: u32 = 43;
    /// Pose ou remplace une voie d'une dimension ([`super::SetRailTrack`], puis, selon ses drapeaux, un
    /// [`super::RailTrackExtra`] ou un [`super::RailTrackControls`], `count` [`super::RailTrackEnd`] et les
    /// [`super::RailSectionDesc`]) ; ou n'en change que les commandes. ADR-218 D2, D6, CAP-19.
    pub const SET_RAIL_TRACK: u32 = 47;
    /// Retire une voie du monde ([`super::RemoveRailTrack`]). ADR-218 D2.
    pub const REMOVE_RAIL_TRACK: u32 = 48;
    /// Pose sur la voie les bogies d'une assembly ([`super::PlaceOnRail`]). ADR-218 D5, D10.
    pub const PLACE_ON_RAIL: u32 = 49;
    /// Fait dérailler les bogies d'une assembly ([`super::Derail`]). ADR-218 D5, D10.
    pub const DERAIL: u32 = 50;
    /// Pose l'inverseur de la traction d'une assembly sur rails ([`super::SetRailReverse`]) : ce qu'un état sauvegardé a
    /// gardé. ADR-218 D6, A290 (tranche 8).
    pub const SET_RAIL_REVERSE: u32 = 115;
    /// Pose ou retire des colonnes du relief d'une dimension ([`super::SetTerrainColumns`], puis `count`
    /// [`super::TerrainColumnEntry`]) : ce que l'échelle des distances juge proche sans tuile posée. ADR-207 D5, A178.
    pub const SET_TERRAIN_COLUMNS: u32 = 71;
    /// Pose ou retire l'échelle des distances propre à une assembly ([`super::SetAssemblyDistanceScale`]) : elle
    /// remplace pour elle celle de sa dimension. ADR-207, précision du 2026-12-17 (A181), CAP-117.
    pub const SET_ASSEMBLY_DISTANCE_SCALE: u32 = 72;

    /// Ce que le bloc `water` d'une definition dit d'une assembly : ses flotteurs, sa traînée et son amortissement dans
    /// l'eau ([`super::SetWater`], puis `count` [`super::FloatEntry`]). ADR-213 D2, CAP-18.
    pub const SET_WATER: u32 = 55;
    /// Ce que les propulseurs d'un véhicule ont d'une hélice : milieu, diamètre, avance, couple de réaction, inertie
    /// ([`super::SetPropellers`], puis `count` [`super::PropellerEntry`]). ADR-213 D4, CAP-17.
    pub const SET_PROPELLERS: u32 = 56;
    /// La poussée vectorielle de chaque propulseur orientable d'un véhicule : l'entrée qui le braque, son axe de rotation,
    /// son gain et son angle maximal ([`super::SetGimbals`], puis `count` [`super::GimbalEntry`]). ADR-213 D5, A247.
    pub const SET_GIMBALS: u32 = 97;
    /// La commande et les facteurs d'instance de chaque surface à incidence d'un véhicule ([`super::SetSurfaces`], puis
    /// `count` fois trois `f32`). ADR-214 D4, CAP-17, CAP-96.
    pub const SET_SURFACES: u32 = 59;
    /// La commande du brûleur et le volume de chaque enveloppe plus légère que l'air d'un véhicule
    /// ([`super::SetEnvelopes`], puis `count` fois deux `f32`). ADR-214 D7, CAP-63.
    pub const SET_ENVELOPES: u32 = 60;
    /// Ce que les propulseurs d'un véhicule ont d'un rotor ou d'une courbe d'air : cyclique, effet de sol, autorotation,
    /// courbe d'entrée ([`super::SetRotors`], puis `count` [`super::RotorEntry`]). ADR-214 D5, CAP-17, CAP-91.
    pub const SET_ROTORS: u32 = 73;
    /// Les températures qu'une sauvegarde a gardées : celle de chaque enveloppe, puis celle du moteur et de chaque
    /// propulseur déclarés ([`super::SetTemperatures`], puis les `f32`). ADR-214 D6, D7.
    pub const SET_TEMPERATURES: u32 = 74;
    /// Écarte la collision entre deux assemblies jusqu'à ce que leurs boîtes soient dégagées ([`super::SetPairExclusion`]).
    /// ADR-214 D10, CAP-98.
    pub const SET_PAIR_EXCLUSION: u32 = 75;
    /// Ce qui coule d'une extrémité d'une attache à l'autre ([`super::super::attachments::SetAttachmentFeeds`]).
    /// ADR-229, CAP-102.
    pub const SET_ATTACHMENT_FEEDS: u32 = 136;
    /// La commande de chaque surface mobile d'une assembly ([`super::SetMovingSurfaces`], puis `count × f32`). CAP-78,
    /// ADR-216 D6.
    pub const SET_MOVING_SURFACES: u32 = 63;
    /// Le couple posé sur le barbotin de chaque chenille d'un véhicule ([`super::SetTrackTorques`], puis `count × f32`).
    /// ADR-217 D3, CAP-61.
    pub const SET_TRACK_TORQUES: u32 = 79;
    /// Donne ses régions de déformation à une assembly ([`super::SetDeformRegions`]). ADR-237.
    pub const SET_DEFORM_REGIONS: u32 = 153;
    /// Le niveau de déformation propre à une assembly ([`super::SetDeformLevel`]). ADR-237, R-1230.
    pub const SET_DEFORM_LEVEL: u32 = 154;
    /// Dit qu'une assembly est vue, et à quelle distance ([`super::ObserveDeform`]). ADR-237, R-481.
    pub const OBSERVE_DEFORM: u32 = 155;
    /// Demande le refit des colliders d'une assembly, sans attendre le seuil ([`super::RefitColliders`]). ADR-238, C-45.
    pub const REFIT_COLLIDERS: u32 = 161;

    /// La commande d'un marcheur : avance et virage, pas de côté, hauteur du corps, allure imposée et pied imposé de chaque patte
    /// ([`super::SetLegCommand`], puis `count` [`super::LegFootOrder`]). ADR-219 D3, D9, CAP-64.
    pub const SET_LEG_COMMAND: u32 = 91;
    /// La marche qu'une sauvegarde gardait, rendue à un marcheur tout juste né ([`super::ResumeLegs`], puis `length`
    /// octets). ADR-219 D8, CAP-64.
    pub const RESUME_LEGS: u32 = 133;
    /// L'escamotage de chaque roue escamotable d'un véhicule : sa charnière, son axe, son angle, son glissement et sa durée
    /// ([`super::SetWheelRetracts`], puis `count` [`super::WheelRetractEntry`]). ADR-228, CAP-100.
    pub const SET_WHEEL_RETRACTS: u32 = 134;
    /// La commande de l'escamotage de chaque roue d'un véhicule, et sa position au retour d'une sauvegarde
    /// ([`super::SetRetractions`], puis `count` fois deux `f32`). ADR-228, CAP-100.
    pub const SET_RETRACTIONS: u32 = 135;
    /// L'entité qui mène une assembly, auteur des chocs qu'elle porte ([`super::SetImpactAuthor`]). ADR-235 D8.
    pub const SET_IMPACT_AUTHOR: u32 = 137;
    /// Rend à une part, ou à toutes, une fraction de sa santé ([`super::SetPartHealth`]). ADR-236 D8.
    pub const SET_PART_HEALTH: u32 = 145;
    /// Convertit une explosion en impacts échantillonnés sur les assemblies qu'elle atteint
    /// ([`crate::dm::damage::QueueExplosion`]). ADR-236 D8, D10. 146 à 152 sont réservés, aucun ne sert.
    pub const QUEUE_EXPLOSION: u32 = 146;
    /// Le jugement d'un écouteur de dégâts sur une assembly, pour le tick qui vient : un facteur de 0 à 1 qui s'applique à
    /// l'énergie de chaque impact que C-35 répartit sur elle à ce tick ([`crate::dm::damage::SetDamageGate`]). ADR-243 D3.
    pub const SET_DAMAGE_GATE: u32 = 169;
    /// Les trois multiplicateurs de dégâts d'une dimension : bosses, santé des parts, arrachement
    /// ([`crate::dm::damage::SetDamageScales`]). ADR-243 D4. 171 à 176 sont réservés, aucun ne sert.
    pub const SET_DAMAGE_SCALES: u32 = 170;
}

/// En-tête de `RESUME_LEGS` (ADR-219 D8) : 12 octets, puis `length` octets, l'état d'un marcheur que `SIM_OUT` a rendu
/// (56 octets, puis 88 par patte, la disposition du bloc d'état natif). Le bit 7 de l'octet d'étape d'une patte la dit
/// nouvelle : la definition l'a, la sauvegarde ne l'avait pas, elle garde son repos. La commande que l'état porte (avance,
/// virage, pas de côté, hauteur, allure et pieds imposés) n'est pas reprise : Java renvoie la sienne. Un état illisible, ou
/// qui ne convient pas à l'assembly, ne change rien : le marcheur part du repos.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ResumeLegs {
    /// L'assembly.
    pub handle: Handle,
    /// Octets de l'état qui suit.
    pub length: u32,
}

impl ResumeLegs {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// En-tête de `SET_LEG_COMMAND` (ADR-219 D3, D9) : 32 octets, puis `count` [`LegFootOrder`].
///
/// Ce que les sources `legs.command` et un contrôleur disent d'un marcheur, en plus de l'accélérateur et de la direction
/// du conducteur : `strafe` et `height` dans [-1, 1] (une valeur non finie compte pour zéro, une valeur hors bornes y est
/// ramenée), `forward` et `turn` qui remplacent `throttle − brake` et `steer` du conducteur quand `flags` les porte (un
/// marcheur se mène alors sans siège), `gait` le rang d'une allure à tenir ou -1 pour que le moteur la choisisse, et un point d'appui imposé à
/// chaque patte nommée. La commande **remplace** celle d'avant : une patte qu'aucune entrée ne nomme est libre. Elle vaut
/// jusqu'à la suivante ; Java ne l'envoie que lorsqu'elle change, et après la création d'un corps. `count` ne dépasse
/// pas [`MAX_LEG_FOOT_ORDERS`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetLegCommand {
    /// L'assembly.
    pub handle: Handle,
    /// Le pas de côté voulu, dans [-1, 1] ; positif vers la droite du marcheur.
    pub strafe: f32,
    /// La hauteur du corps voulue, dans [-1, 1], de `-height_range` à `+height_range`.
    pub height: f32,
    /// L'avance voulue, dans [-1, 1], quand [`leg_command_flags::FORWARD`] est levé ; sinon sans effet.
    pub forward: f32,
    /// Le virage voulu, dans [-1, 1], positif à droite, quand [`leg_command_flags::TURN`] est levé ; sinon sans effet.
    pub turn: f32,
    /// Le rang de l'allure à tenir, ou -1 : le moteur la choisit à la vitesse demandée.
    pub gait: i16,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Drapeaux de [`leg_command_flags`].
    pub flags: u32,
}

impl SetLegCommand {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 32;
}

/// Ce que porte l'en-tête de [`SetLegCommand`], champ `flags`.
pub mod leg_command_flags {
    /// `forward` remplace l'accélérateur et le frein du conducteur.
    pub const FORWARD: u32 = 1 << 0;
    /// `turn` remplace la direction du conducteur.
    pub const TURN: u32 = 1 << 1;
    /// Les drapeaux connus.
    pub const ALL: u32 = FORWARD | TURN;
}

/// Le plus d'entrées d'un `SET_LEG_COMMAND` : les trente-deux pattes d'un marcheur (ADR-219 D1). Un flux qui en annonce
/// plus est refusé, avant toute allocation (R-901).
pub const MAX_LEG_FOOT_ORDERS: u16 = 32;

/// Ce que dit une entrée de [`SetLegCommand`], champ `flags`.
pub mod leg_foot_flags {
    /// Le prochain appui de la patte est `point`.
    pub const TARGET: u16 = 1 << 0;
    /// Les drapeaux connus.
    pub const ALL: u16 = TARGET;
}

/// Le pied imposé d'une patte (ADR-219 D9) : 32 octets, alignement 8. `point` est en coordonnées du monde, en blocs
/// (`f64`, comme toute position de commande : le natif le ramène à son repère local, qu'un rebasage déplace) ; le natif en
/// cherche le sol d'un rayon (un point en l'air est visé tel quel), et le refuse s'il n'est pas fini. Le pied s'y rend dès
/// qu'il est posé, hors du cycle de l'allure, puis y reste tant que la commande y est.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LegFootOrder {
    /// Rang de la patte dans `legs.list`.
    pub leg: u16,
    /// Voir [`leg_foot_flags`] ; un bit inconnu est ignoré.
    pub flags: u16,
    /// Quatre octets réservés, à zéro.
    pub reserved: u32,
    /// Le point d'appui voulu, en coordonnées du monde.
    pub point: [f64; 3],
}

impl LegFootOrder {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 32;
}

/// En-tête de `SET_TRACK_TORQUES` (ADR-217 D3) : 12 octets, puis `count` couples en `f32`.
///
/// Le couple que les contrôleurs d'un véhicule posent sur le barbotin de chacune de ses chenilles, dans l'ordre de la
/// definition, en N·m, positif vers l'avant. Il s'ajoute à celui du motopropulseur et de la direction. `count` vaut le
/// nombre de chenilles du véhicule, ou 0 pour n'en poser aucun ; un autre nombre est ignoré. La commande vaut jusqu'à la
/// suivante.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetTrackTorques {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// Nombre de couples qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl SetTrackTorques {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Le plus de couples d'un `SET_TRACK_TORQUES` : les huit chenilles d'un véhicule (ADR-217 D1).
pub const MAX_SET_TRACK_TORQUES: u16 = 8;

/// En-tête de `SET_MOVING_SURFACES` (ADR-216 D6) : 12 octets, puis `count` commandes en `f32`.
///
/// La commande de chaque surface mobile d'une assembly, dans l'ordre de la definition, dans [-1, 1] : la vitesse de la
/// surface est sa `velocity` déclarée multipliée par elle. Une valeur non finie compte pour zéro, une valeur hors bornes
/// y est ramenée. `count` vaut le nombre de surfaces de l'assembly ; un autre nombre est ignoré. La commande vaut
/// jusqu'à la suivante ; une commande qui change réveille les corps qui touchent la surface.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetMovingSurfaces {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre de commandes qui suivent.
    pub count: u16,
    /// Réservé, à zéro ; ignoré.
    pub reserved: u16,
}

impl SetMovingSurfaces {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Le plus de commandes d'un `SET_MOVING_SURFACES` : les seize surfaces d'une definition (ADR-216 D5). Un flux qui en annonce
/// plus est refusé (donnée hostile bornée avant allocation, R-901).
pub const MAX_SET_MOVING_SURFACES: u16 = 16;

/// En-tête de `SET_LOADS` (ADR-217 D7) : 12 octets, puis `count` [`LoadEntry`].
///
/// La liste remplace celle d'avant : un corps de l'assembly qu'aucune entrée ne nomme n'a plus de charge. Java ne
/// l'envoie que lorsqu'elle change, et après la création d'un corps. `count` ne dépasse pas [`MAX_LOAD_ENTRIES`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetLoads {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
}

impl SetLoads {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Le plus d'entrées d'un `SET_LOADS` : seize charges et seize ballasts par assembly (ADR-217 D7, ADR-213 D6). Un flux
/// qui en annonce plus est refusé, avant toute allocation (R-901).
pub const MAX_LOAD_ENTRIES: u16 = 32;

/// La plus grande masse d'une charge, en kg : la borne de la masse d'une assembly (`physics.mass`, 23.4).
pub const MAX_LOAD_MASS: f32 = 1.0e6;

/// Une charge portée (ADR-217 D7) : 48 octets, alignement 4.
///
/// Un pavé plein de masse `mass`, de côtés `size`, centré en `center` et tourné de `rotation` dans le repère du corps
/// qui le porte. Java a déjà placé le centre (node, puis `niveau × shift`) ; le natif refuse un rang de corps inconnu,
/// une masse négative, non finie ou au-delà de [`MAX_LOAD_MASS`], un côté non strictement positif, une valeur non
/// finie, un quaternion non unitaire, et compte le refus (R-1110). Une masse nulle ne pèse rien.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LoadEntry {
    /// Le rang du corps dans `bodies` de la definition ; [`ROOT_BODY`] pour le corps racine.
    pub body: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
    /// La masse, en kg.
    pub mass: f32,
    /// Le centre du pavé, dans le repère du corps, en blocs.
    pub center: [f32; 3],
    /// Sa rotation dans le repère du corps, `(x, y, z, w)`.
    pub rotation: [f32; 4],
    /// Ses côtés, en blocs.
    pub size: [f32; 3],
}

impl LoadEntry {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 48;
}

/// En-tête de `SET_WATER` (ADR-213 D2) : 28 octets, puis `count` [`FloatEntry`].
///
/// La description remplace celle d'avant, pour chaque corps de l'assembly : un corps qu'aucun flotteur ne nomme garde
/// ses huit octants. La traînée déclarée (`drag`, drapeau [`set_water_flags::DRAG`]) est celle de l'assembly : le natif
/// la partage entre ses corps selon le volume de leurs cellules. L'amortissement ([`set_water_flags::DAMPING`]) vaut
/// pour chacun. Sans drapeau ni flotteur, l'assembly revient aux valeurs par défaut. Java ne l'envoie que lorsqu'elle
/// change, et après la création d'un corps. `count` ne dépasse pas [`MAX_FLOAT_ENTRIES`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWater {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre de flotteurs qui suivent.
    pub count: u16,
    /// Drapeaux, voir [`set_water_flags`].
    pub flags: u16,
    /// Les surfaces `Cd·A` de la traînée dans l'eau, en m², sur les axes x (de côté), y (vertical) et z (en avant).
    pub drag: [f32; 3],
    /// L'amortissement linéaire dans l'eau, en s⁻¹.
    pub damping: f32,
}

impl SetWater {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 28;
}

/// Drapeaux de [`SetWater`], champ `flags`.
pub mod set_water_flags {
    /// `drag` est déclarée.
    pub const DRAG: u16 = 1 << 0;
    /// `damping` est déclaré.
    pub const DAMPING: u16 = 1 << 1;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = DRAG | DAMPING;
}

/// Le plus de flotteurs d'un `SET_WATER` : 64 par assembly (ADR-213 D2). Un flux qui en annonce plus est refusé, avant
/// toute allocation (R-901).
pub const MAX_FLOAT_ENTRIES: u16 = 64;

/// Le plus grand volume d'un flotteur, en m³ : un million, un cube de cent blocs de côté.
pub const MAX_FLOAT_VOLUME: f32 = 1.0e6;

/// La plus grande surface `Cd·A` de la traînée dans l'eau, sur un axe, en m².
pub const MAX_WATER_DRAG: f32 = 1.0e4;

/// Le plus grand amortissement linéaire dans l'eau, en s⁻¹.
pub const MAX_WATER_DAMPING: f32 = 100.0;

/// Un flotteur (ADR-213 D2) : 48 octets, alignement 4.
///
/// Une boîte de côtés `size`, centrée en `center` et tournée de `rotation` dans le repère du corps qui la porte, de
/// volume `volume`. Java a déjà placé le node ; le natif refuse un rang de corps inconnu, un volume non strictement
/// positif, non fini ou au-delà de [`MAX_FLOAT_VOLUME`], un côté non strictement positif, une valeur non finie, un
/// quaternion non unitaire, et compte le refus (R-1110).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FloatEntry {
    /// Le rang du corps dans `bodies` de la definition ; [`ROOT_BODY`] pour le corps racine.
    pub body: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
    /// Le volume, en m³.
    pub volume: f32,
    /// Le centre de la boîte, dans le repère du corps, en blocs.
    pub center: [f32; 3],
    /// Sa rotation dans le repère du corps, `(x, y, z, w)`.
    pub rotation: [f32; 4],
    /// Ses côtés, en blocs.
    pub size: [f32; 3],
}

impl FloatEntry {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 48;
}

/// En-tête de `SET_PROPELLERS` (ADR-213 D4) : 12 octets, puis `count` [`PropellerEntry`].
///
/// La liste remplace la précédente : un propulseur qu'elle ne nomme pas revient au comportement d'ADR-204. Java ne
/// l'envoie qu'à la création d'un corps et quand elle change. `count` ne dépasse pas
/// [`super::vehicle::MAX_THRUSTERS`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetPropellers {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
}

impl SetPropellers {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// En-tête de `SET_GIMBALS` (ADR-213 D5, A247) : 12 octets, puis `count` [`GimbalEntry`].
///
/// La liste remplace la précédente : un propulseur qu'elle ne nomme pas garde son axe. Java ne l'envoie qu'à la création
/// d'un corps et quand elle change. `count` ne dépasse pas [`super::vehicle::MAX_THRUSTERS`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetGimbals {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
}

impl SetGimbals {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// La poussée vectorielle d'un propulseur (ADR-213 D5, A247) : 24 octets, alignement 4. Le natif refuse un rang hors des
/// propulseurs, une entrée inconnue, un axe nul, une valeur non finie ou hors de ses bornes, et compte le refus (R-1110).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct GimbalEntry {
    /// Le rang du propulseur dans `propulsion.thrusters` de la definition.
    pub thruster: u16,
    /// L'entrée qui le braque : 0 aucune, 1 direction, 2 lacet, 3 tangage, 4 roulis.
    pub input: u8,
    /// Réservé, à zéro.
    pub reserved: u8,
    /// L'axe de rotation de sa poussée, dans le repère du corps qui le porte.
    pub axis: [f32; 3],
    /// Le gain signé de l'entrée, dans [−1 ; 1].
    pub gain: f32,
    /// L'angle à pleine entrée, en rad, dans [0 ; π/2].
    pub max_angle: f32,
}

impl GimbalEntry {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;
}

/// En-tête de `SET_WHEEL_RETRACTS` (ADR-228, CAP-100) : 12 octets, puis `count` [`WheelRetractEntry`].
///
/// La liste remplace la précédente : une roue qu'elle ne nomme pas ne s'escamote pas. Java ne l'envoie qu'à la création
/// d'un corps et quand elle change. `count` ne dépasse pas [`super::vehicle::MAX_WHEELS`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWheelRetracts {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
}

impl SetWheelRetracts {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Drapeaux de [`WheelRetractEntry`].
pub mod wheel_retract_flags {
    /// La roue se range même quand le véhicule porte sur ses roues.
    pub const UNDER_LOAD: u16 = 1;
}

/// L'escamotage d'une roue (ADR-228, CAP-100) : 48 octets, alignement 4, dans le repère du corps qui la porte. Le natif
/// refuse un rang hors des roues, un drapeau inconnu, un axe nul, une course sans mouvement, une valeur non finie ou hors
/// de ses bornes, et compte le refus (R-1110).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WheelRetractEntry {
    /// Le rang de la roue dans `wheels` de la definition.
    pub wheel: u16,
    /// Voir [`wheel_retract_flags`].
    pub flags: u16,
    /// La charnière de la jambe, en blocs.
    pub pivot: [f32; 3],
    /// L'axe de rotation.
    pub axis: [f32; 3],
    /// L'angle de la course entière, en rad, dans [−π ; π].
    pub angle: f32,
    /// Le glissement de la course entière, en blocs.
    pub offset: [f32; 3],
    /// La durée de la course entière, en s.
    pub time: f32,
}

impl WheelRetractEntry {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 48;
}

/// En-tête de `SET_RETRACTIONS` (ADR-228, CAP-100) : 12 octets, puis `count` fois la commande puis la position d'une roue
/// (`f32`), dans l'ordre de la definition.
///
/// `count` est le nombre de roues du véhicule. Une position NaN garde celle que le natif tient : Java n'en pose une qu'au
/// retour d'une sauvegarde ou d'un corps recréé.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetRetractions {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// Nombre de roues qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
}

impl SetRetractions {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;

    /// Taille d'une roue, en octets.
    pub const ENTRY_BYTES: usize = 8;
}

/// L'hélice d'un propulseur (ADR-213 D4) : 20 octets, alignement 4. Le natif refuse un rang hors des propulseurs, un
/// milieu inconnu, une valeur non finie ou hors de ses bornes, et compte le refus (R-1110).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PropellerEntry {
    /// Le rang du propulseur dans `propulsion.thrusters` de la definition.
    pub thruster: u16,
    /// Son milieu : 0 tout milieu, 1 l'eau, 2 l'air.
    pub medium: u8,
    /// Réservé, à zéro.
    pub reserved: u8,
    /// Le diamètre de son disque, en blocs.
    pub diameter: f32,
    /// La vitesse d'avance où sa poussée tombe à zéro, en m/s ; 0 : aucune perte.
    pub advance_speed: f32,
    /// Son couple de réaction à pleine poussée, en N·m, signé.
    pub reaction_torque: f32,
    /// L'inertie de son arbre, en kg·m² ; 0 : non déclarée.
    pub inertia: f32,
}

impl PropellerEntry {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 20;
}

/// Le genre d'un segment de voie, champ `kind` de [`RailTrackEnd`] (ADR-218 D6, Q2).
pub mod rail_segment_kind {
    /// Un rail simple.
    pub const PLAIN: u8 = 0;
    /// Un rail motorisé alimenté : il pousse le bogie qui le déclare.
    pub const POWERED_ON: u8 = 1;
    /// Un rail motorisé éteint : il freine le bogie qui le déclare.
    pub const POWERED_OFF: u8 = 2;
    /// La dernière valeur connue.
    pub const LAST: u8 = POWERED_OFF;
}

/// Drapeaux de [`SetRailTrack`].
pub mod rail_track_flags {
    /// La voie se referme : son dernier segment revient à son premier bout.
    pub const CLOSED: u16 = 1 << 0;
    /// Un [`super::RailTrackExtra`] suit l'en-tête : le corps qui porte la voie, et ses sections (ADR-218 tranche 3).
    pub const EXTRA: u16 = 1 << 1;
    /// La voie existe : seul un [`super::RailTrackControls`] suit, et `count` vaut 0. Ses sections et ses aiguillages
    /// changent sans que la voie soit remplacée.
    pub const CONTROLS: u16 = 1 << 2;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = CLOSED | EXTRA | CONTROLS;
}

/// Le genre d'une section commandée d'une voie, champ `kind` de [`RailSectionDesc`] (ADR-218 D6).
pub mod rail_section_kind {
    /// La chaîne : elle amène à `speed`, dans son sens, sous `force`, et retient du recul.
    pub const LIFT: u8 = 1;
    /// Le frein : au-delà de `speed`, il ramène à `speed` sous `force` ; en deçà, rien.
    pub const BRAKE: u8 = 2;
    /// La gare : elle ramène à `speed` dans son sens, sous `force` ; 0, l'arrêt tenu.
    pub const STATION: u8 = 3;
    /// Le lanceur : en deçà de `speed` dans son sens, il pousse sous `force` ; au-delà, rien.
    pub const BOOST: u8 = 4;
    /// La dernière valeur connue.
    pub const LAST: u8 = BOOST;
}

/// Aucune voie : le champ `next_start` ou `next_end` de [`RailTrackControls`] sans préférence.
pub const NO_RAIL_TRACK: u32 = u32::MAX;

/// Ce qui suit l'en-tête de `SET_RAIL_TRACK` avec [`rail_track_flags::EXTRA`] : 16 octets (ADR-218 tranche 3).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RailTrackExtra {
    /// L'assembly dont un corps porte la voie : ses bouts sont alors au repère de ce corps, et la voie bouge avec lui et
    /// lui rend la réaction. [`Handle::ABSENT`] : une voie du monde.
    pub owner: Handle,
    /// Le rang de ce corps dans l'assembly.
    pub body: u16,
    /// Le nombre de [`RailSectionDesc`] qui suivent les bouts, au plus [`RailTrackExtra::MAX_SECTIONS`].
    pub section_count: u16,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl RailTrackExtra {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
    /// Le plus de sections d'une voie : un bit chacune dans [`RailTrackControls::active`].
    pub const MAX_SECTIONS: u16 = 32;
}

/// Une section commandée d'une voie : 16 octets. Elle va du bout `from` au bout `to` ; son sens est celui de la voie si
/// `from < to`, l'inverse sinon ; sur une voie fermée, elle va toujours dans le sens de la voie, quitte à passer le
/// premier bout.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RailSectionDesc {
    /// Le rang du bout où elle commence.
    pub from: u16,
    /// Le rang du bout où elle finit.
    pub to: u16,
    /// Voir [`rail_section_kind`].
    pub kind: u8,
    /// Réservé, à zéro.
    pub _pad: [u8; 3],
    /// La vitesse qu'elle vise, en blocs/s, positive ou nulle.
    pub speed: f32,
    /// L'effort qu'elle donne à chaque essieu, en newtons, strictement positif.
    pub force: f32,
}

impl RailSectionDesc {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Les commandes d'une voie, `SET_RAIL_TRACK` avec [`rail_track_flags::CONTROLS`] : 16 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RailTrackControls {
    /// Bit `i` : la section `i` est en marche ; arrêtée, elle laisse passer.
    pub active: u32,
    /// L'aiguillage au premier bout : la voie où un essieu qui en sort continue quand plusieurs s'y raccordent ;
    /// [`NO_RAIL_TRACK`] : aucune préférence.
    pub next_start: u32,
    /// L'aiguillage au dernier bout, de même.
    pub next_end: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl RailTrackControls {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// En-tête de `SET_RAIL_TRACK` (ADR-218 D2) : 16 octets, puis `count` [`RailTrackEnd`] dans l'ordre de parcours. Une
/// voie ouverte de `n` segments a `n + 1` bouts, une voie fermée `n`. La voie remplace celle de même identifiant dans la
/// dimension ; les bogies qui y roulaient cherchent leur voie de nouveau. Une voie que le natif ne sait pas construire
/// (un segment trop serré, trop vrillé, trop court) est refusée entière.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetRailTrack {
    /// Dimension visée.
    pub dimension: u64,
    /// L'identifiant de la voie, sous `2³¹` (le natif numérote les siennes au-delà).
    pub id: u32,
    /// Le nombre de bouts qui suivent, de 2 à [`SetRailTrack::MAX_ENDS`].
    pub count: u16,
    /// Voir [`rail_track_flags`].
    pub flags: u16,
}

impl SetRailTrack {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 16;
    /// Le plus de bouts d'une voie : 4096 segments ouverts.
    pub const MAX_ENDS: u16 = 4097;
}

/// Un bout de segment de `SET_RAIL_TRACK` : 56 octets, alignement 8.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RailTrackEnd {
    /// Sa position, en coordonnées du monde.
    pub position: [f64; 3],
    /// Sa tangente, le sens de parcours.
    pub tangent: [f32; 3],
    /// Son haut.
    pub up: [f32; 3],
    /// Le genre du segment qui part de ce bout, voir [`rail_segment_kind`] ; ignoré au dernier bout d'une voie ouverte.
    pub kind: u8,
    /// Réservé, à zéro.
    pub _pad: [u8; 7],
}

impl RailTrackEnd {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 56;
}

/// Payload de `REMOVE_RAIL_TRACK` : 16 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RemoveRailTrack {
    /// Dimension visée.
    pub dimension: u64,
    /// L'identifiant de la voie.
    pub id: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl RemoveRailTrack {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Payload de `PLACE_ON_RAIL` : 8 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PlaceOnRail {
    /// L'assembly dont les bogies cherchent leur voie.
    pub handle: Handle,
}

impl PlaceOnRail {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 8;
}

/// Payload de `DERAIL` : 8 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Derail {
    /// L'assembly dont les bogies déraillent.
    pub handle: Handle,
}

impl Derail {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 8;
}

/// Payload de `SET_RAIL_REVERSE` : 16 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetRailReverse {
    /// L'assembly dont la traction est à poser.
    pub handle: Handle,
    /// 1 : marche arrière (accélérateur et frein échangés) ; 0 : marche avant. Toute autre valeur est refusée.
    pub reverse: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetRailReverse {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Drapeaux d'un [`JointMotorOrder`].
pub mod joint_motor_flags {
    /// `position` porte la rampe, ou la position tenue, qu'une sauvegarde a gardée : le moteur la reprend au lieu de
    /// partir de là où se trouve le joint.
    pub const POSITION: u16 = 1 << 0;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = POSITION;
}

/// En-tête de `SET_JOINT_MOTORS` (ADR-216 D3) : 12 octets, puis `count` [`JointMotorOrder`].
///
/// La consigne vaut jusqu'à la suivante ; Java ne l'envoie que lorsqu'elle change, et après la création d'un corps.
/// `count` ne dépasse pas [`MAX_JOINT_MOTOR_ORDERS`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetJointMotors {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre de consignes qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
}

impl SetJointMotors {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Le plus de consignes d'un `SET_JOINT_MOTORS` : les 128 joints d'une assembly (R-190). Un flux qui en annonce plus est
/// refusé, avant toute allocation (R-901).
pub const MAX_JOINT_MOTOR_ORDERS: u16 = 128;

/// La consigne d'un moteur (ADR-216 D1, D3) : 20 octets, alignement 4.
///
/// Le mode reste celui de la definition : un servo vise `target`, sa rampe avançant à `speed` ; un moteur en vitesse
/// tourne à `speed`, et ignore `target`. `max_force` plafonne les deux. Java les a bornées à ce que la definition
/// déclare ; le natif refuse une valeur non finie, une force négative, une vitesse de rampe négative, un rang sans
/// moteur ou rompu, et compte le refus (R-1110).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JointMotorOrder {
    /// Rang du joint dans la definition.
    pub joint: u16,
    /// Voir [`joint_motor_flags`] ; un bit inconnu est ignoré.
    pub flags: u16,
    /// Cible d'un servo, en radians ou en blocs.
    pub target: f32,
    /// Vitesse d'un moteur en vitesse, ou de la rampe d'un servo, en rad/s ou en blocs/s.
    pub speed: f32,
    /// Force ou couple maximal, en newtons ou en newtons-mètres.
    pub max_force: f32,
    /// Position reprise d'une sauvegarde, avec [`joint_motor_flags::POSITION`].
    pub position: f32,
}

impl JointMotorOrder {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 20;
}

/// Ce que [`SetAssemblyVelocity`] impose, champ `flags`.
pub mod assembly_velocity_flags {
    /// La vitesse linéaire du corps racine.
    pub const LINEAR: u32 = 1 << 0;
    /// La vitesse angulaire.
    pub const ANGULAR: u32 = 1 << 1;
    /// Les drapeaux connus.
    pub const ALL: u32 = LINEAR | ANGULAR;
}

/// Les formes d'un capteur déclaré, champ `shape` de [`SetSensor`] (ADR-174 D5).
pub mod sensor_shape {
    /// Une boîte : `size` est sa taille entière sur chaque axe, en blocs.
    pub const BOX: u32 = 0;
    /// Une sphère : `size[0]` est son rayon, en blocs.
    pub const SPHERE: u32 = 1;
}

/// Payload de `SET_SENSOR` (ADR-174 D5) : 60 octets. Un capteur déclaré par la definition, posé sur le corps de node
/// racine `body_node`, au repère `frame` (position `x, y, z` puis rotation `x, y, z, w`) dans ce corps. Il ne résout
/// aucun contact et n'a pas de masse ; il émet `SENSOR_ENTER` et `SENSOR_EXIT` quand une autre assembly ou le proxy
/// d'une entité y entre ou en sort, `data` portant [`super::physics::event_data::SENSOR_DECLARED`] et son rang. Un
/// capteur de même rang déjà posé est remplacé ; une assembly, un corps ou une forme inconnus ne changent rien.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetSensor {
    /// L'assembly.
    pub handle: Handle,
    /// Le rang du capteur dans la definition.
    pub index: u32,
    /// Le node racine du corps qui le porte.
    pub body_node: u32,
    /// Son repère dans ce corps : position puis rotation.
    pub frame: [f32; 7],
    /// Sa forme ([`sensor_shape`]).
    pub shape: u32,
    /// Sa taille, en blocs : la boîte entière, ou le rayon de la sphère en premier.
    pub size: [f32; 3],
}

impl SetSensor {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 60;
}

/// Payload de `SET_ENERGY` (ADR-176 D3, ADR-182) : 24 octets. Le contenu des 4 réserves d'un véhicule, chacune dans
/// son unité ; **NaN** garde la valeur. Une valeur hors de `[0, capacité]` y est ramenée. Ne réveille pas le véhicule.
/// Posée à la création d'une assembly relue d'une sauvegarde, avant son premier pas, et à un plein.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetEnergy {
    /// L'assembly.
    pub handle: Handle,
    /// Le contenu de chaque réserve.
    pub stores: [f32; MAX_STORES],
}

impl SetEnergy {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;
}

/// Payload de `SET_WEAR` (ADR-176 D4) : 16 octets. L'usure d'une roue d'un véhicule, dans [0, 1] ; **NaN** garde la
/// valeur. Une valeur hors de [0, 1] y est ramenée. Ne réveille pas le véhicule. Posée à la création d'une assembly relue
/// d'une sauvegarde, avant son premier pas, et quand on change un pneu.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWear {
    /// L'assembly.
    pub handle: Handle,
    /// Le rang de la roue dans `wheels` de la definition.
    pub wheel: u32,
    /// L'usure.
    pub wear: f32,
}

impl SetWear {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Payload de `SET_WET` (ADR-176 D5) : 16 octets. Le mouillé de la route sous un véhicule, dans [0, 1] ; **NaN** garde la
/// valeur. Une valeur hors de [0, 1] y est ramenée. Ne réveille pas le véhicule. Java le pose à chaque changement qu'il lit
/// de la pluie, ou le rend après un rechargement.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWet {
    /// L'assembly.
    pub handle: Handle,
    /// Le mouillé.
    pub wet: f32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetWet {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Les valeurs de [`SetSimMode`], champ `mode`.
pub mod sim_mode {
    /// Le serveur : il fait foi.
    pub const SERVER: u32 = 0;
    /// Un client qui interpole : aucun sous-pas.
    pub const CLIENT: u32 = 1;
    /// Un client qui prédit le véhicule qu'il pilote (R-1680) : le monde avance, rien n'y fait foi.
    pub const CLIENT_PREDICTED: u32 = 2;
}

/// Payload de `SET_SIM_MODE` (ADR-168 D1) : 4 octets. Le rôle vaut pour tous les mondes, présents et à venir ; une
/// valeur inconnue est ignorée.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetSimMode {
    /// Le rôle ([`sim_mode`]).
    pub mode: u32,
}

impl SetSimMode {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 4;
}

/// Payload de `SET_STATE_EXPORT` (ADR-168 D1) : 12 octets. Tant qu'elle est demandée, chaque collecte écrit l'état
/// complet de l'assembly dans la section des états de `SIM_OUT` ; le retrait de l'assembly l'arrête.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetStateExport {
    /// L'assembly.
    pub handle: Handle,
    /// 1 pour exporter, 0 pour cesser.
    pub enabled: u32,
}

impl SetStateExport {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// En-tête de `SET_ASSEMBLY_STATE` (ADR-168 D1, R-1682) : 12 octets, puis `length` octets, le bloc d'état qu'une
/// collecte a exporté. Un bloc illisible, ou qui ne convient pas à l'assembly vivante, ne change rien ; le statut de
/// l'export suivant le dit.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetAssemblyState {
    /// L'assembly.
    pub handle: Handle,
    /// Octets du bloc qui suit.
    pub length: u32,
}

impl SetAssemblyState {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// En-tête de `SET_ASSEMBLY_POSE` (ADR-168, précision 6c-C2) : 16 octets, puis `count` [`AssemblyBodyPose`]. Les
/// proxies du monde prédit d'un client — les autres assemblies, nées [`create_assembly_flags::KINEMATIC`] — y
/// reçoivent à chaque pas leur pose extrapolée. Un corps qui n'est pas cinématique n'est pas déplacé ; un node que
/// l'assembly n'a pas est ignoré.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetAssemblyPose {
    /// L'assembly.
    pub handle: Handle,
    /// Corps posés à la suite, au plus [`MAX_ASSEMBLY_BODIES`].
    pub count: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetAssemblyPose {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// La pose d'un corps dans `SET_ASSEMBLY_POSE` : 48 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AssemblyBodyPose {
    /// Node racine du corps dans l'asset, celui que ses `BodyState` rapportent.
    pub node: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
    /// Pose monde du corps, en coordonnées absolues.
    pub transform: WorldTransform,
}

impl AssemblyBodyPose {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 48;
}

/// Drapeaux de [`SetVehicleInput`], champ `flags`.
pub mod vehicle_input_flags {
    /// Le siège `driver` est occupé (ADR-159 D8) : sans lui, le frein de stationnement est serré (Q3).
    pub const DRIVER: u32 = 1 << 0;
    /// Le pas qui suit rejoue une entrée déjà jouée (ADR-168 D5, ADR-207 D4) : le monde prédit ne se rebase pas à la fin
    /// de ce tick. Sans effet au serveur, dont aucun pas n'est un rejeu.
    pub const REPLAY: u32 = 1 << 1;
    /// Tous les drapeaux connus.
    pub const ALL: u32 = DRIVER | REPLAY;
}

/// Payload de `SET_VEHICLE_INPUT` (ADR-159, tranche 3) : 48 octets depuis l'ABI 58 (ADR-208 D3). L'entrée vaut jusqu'à la suivante ;
/// le natif la borne de nouveau (R-1110).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetVehicleInput {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// L'entrée du siège `driver` (12.8), nulle s'il est vide ou muet.
    pub input: super::vehicle::VehicleInput,
    /// Drapeaux, voir [`vehicle_input_flags`].
    pub flags: u32,
}

impl SetVehicleInput {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 48;
}

/// En-tête de `SET_PARAMETERS` (ADR-167 D6) : 248 octets, puis `gear_count` rapports en `f32`.
///
/// Chaque champ porte la **valeur effective** d'un paramètre, dans l'unité de la definition, ou **NaN** pour garder
/// la base : une assembly sans masse déclarée, un véhicule sans moteur, une assembly qui n'est pas un véhicule. Les
/// facteurs (`grip`, `stiffness`, `damping`) valent 1 à la base. Les rapports, s'il y en a, sont la table entière de
/// la definition, point mort compris ; `gear_count` vaut 0 pour garder la sienne. Le natif garde la description de
/// base et en dérive l'effective à chaque réception ; la commande vaut jusqu'à la suivante.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetParameters {
    /// L'assembly.
    pub handle: Handle,
    /// `mass`, en kg : chaque corps est mis à l'échelle, centre de masse gardé.
    pub mass: f32,
    /// `engine.torque`, le pic de la courbe en N·m : la courbe est mise à l'échelle.
    pub torque: f32,
    /// `engine.max_rpm`, en tr/min ; les seuils de la boîte automatique suivent.
    pub max_rpm: f32,
    /// `transmission.final_drive`.
    pub final_drive: f32,
    /// `transmission.shift_time`, en secondes.
    pub shift_time: f32,
    /// `brakes.front`, en N·m.
    pub brake_front: f32,
    /// `brakes.rear`, en N·m.
    pub brake_rear: f32,
    /// `brakes.handbrake`, en N·m.
    pub handbrake: f32,
    /// `tires.grip`, facteur de `mu_long` et `mu_lat` de chaque roue.
    pub grip: f32,
    /// `suspension.stiffness`, facteur de la raideur de chaque roue.
    pub stiffness: f32,
    /// `suspension.damping`, facteur des amortissements de chaque roue.
    pub damping: f32,
    /// `steering.max_angle`, en radians.
    pub max_angle: f32,
    /// `aero.drag`, le coefficient de traînée.
    pub drag: f32,
    /// `aero.downforce_front`.
    pub downforce_front: f32,
    /// `aero.downforce_rear`.
    pub downforce_rear: f32,
    /// `motor.<nom>.torque` de chaque moteur électrique, à son rang : le pic de sa courbe en N·m (ADR-182 D4).
    pub motor_torque: [f32; 4],
    /// `motor.<nom>.regen` de chaque moteur électrique, à son rang : le facteur de sa récupération (ADR-182, F).
    pub motor_regen: [f32; 4],
    /// `coupling.<nom>.ratio` de chaque couplage, à son rang dans la definition : la **valeur absolue** de son rapport,
    /// que le natif remet au signe de celui de la fiche (ADR-188 D5). NaN garde la fiche.
    pub coupling_ratio: [f32; super::joints::MAX_COUPLINGS],
    /// `thruster.<nom>.max_thrust` de chaque propulseur, à son rang dans la definition, en newtons (ADR-204 D2). NaN
    /// garde la fiche.
    pub thruster_max_thrust: [f32; super::vehicle::MAX_THRUSTERS],
    /// `balance.assist`, le facteur du couple de l'équilibre dans [0, 1] (ADR-215 D7). NaN garde la fiche, 1.
    pub balance_assist: f32,
    /// `balance.max_torque`, le couple le plus fort de l'équilibre, en N·m (ADR-215 D7). NaN garde la fiche.
    pub balance_max_torque: f32,
    /// `legs.max_force`, la plus forte force qu'un pied exerce, soutien et poussée, en newtons (ADR-219 D9). NaN garde la
    /// fiche : aucune borne.
    pub legs_max_force: f32,
    /// `legs.speed_scale`, le facteur de la vitesse voulue d'un marcheur (ADR-219 D9). NaN garde la fiche, 1.
    pub legs_speed_scale: f32,
    /// Nombre de rapports qui suivent : celui de la table de la definition, ou 0.
    pub gear_count: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl SetParameters {
    /// Taille de l'en-tête sur la frontière, en octets : 168, puis la poussée de 16 propulseurs (ADR-204 D2), puis
    /// l'équilibre (ADR-215 D7), puis la force et l'échelle de vitesse des pattes (ADR-219 D9).
    pub const BYTES: usize = 248;

    /// Rang, dans l'en-tête, du nombre de rapports (`u16`).
    pub const GEAR_COUNT_OFFSET: usize = 244;
}

/// En-tête de `SET_WHEEL_TORQUES` (R-1082, ADR-167 D9) : 12 octets, puis `count` couples en `f32`.
///
/// Le couple que les contrôleurs d'un véhicule posent sur chacune de ses roues, dans l'ordre de la definition, en N·m,
/// positif vers l'avant. Il s'ajoute à celui du motopropulseur ; sans `powertrain`, c'est tout le couple de la roue.
/// `count` vaut le nombre de roues du véhicule, ou 0 pour n'en poser aucun ; un autre nombre est ignoré. La commande
/// vaut jusqu'à la suivante.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWheelTorques {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// Nombre de couples qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl SetWheelTorques {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Drapeaux de [`SetThrusters`].
pub mod set_thrusters_flags {
    /// `count` niveaux suivent les commandes : chaque propulseur y est posé avant le pas suivant, sans réponse à
    /// parcourir — la restauration d'une sauvegarde (ADR-204 D8).
    pub const LEVELS: u16 = 1 << 0;
    /// Tous les drapeaux connus.
    pub const ALL: u16 = LEVELS;
}

/// En-tête de `SET_THRUSTERS` (ADR-204 D3) : 12 octets, puis `count` commandes en `f32`, puis, avec
/// [`set_thrusters_flags::LEVELS`], `count` niveaux en `f32`.
///
/// La commande de chaque propulseur d'un véhicule, dans l'ordre de la definition, dans [-1, 1] : celle d'un propulseur
/// direct, ou le pas, dans [0, 1], d'un propulseur mené par l'arbre. Seuls les propulseurs que la definition lie à une
/// source (`command`) la lisent ; les autres suivent l'entrée du conducteur. Une valeur non finie compte pour zéro, une
/// valeur hors bornes y est ramenée. `count` vaut le nombre de propulseurs du véhicule ; un autre nombre est ignoré. La
/// commande vaut jusqu'à la suivante. Un niveau, signé comme sa commande, est la part de `max_thrust` que le propulseur
/// direct donne à cet instant ; celui d'un propulseur mené par l'arbre est ignoré.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetThrusters {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// Nombre de commandes qui suivent.
    pub count: u16,
    /// Voir [`set_thrusters_flags`] ; un bit inconnu est ignoré.
    pub flags: u16,
}

impl SetThrusters {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// En-tête de `SET_SURFACES` (ADR-214 D4) : 12 octets, puis, pour chaque surface à incidence du véhicule dans l'ordre de
/// la definition, trois `f32` : sa commande, dans [−1, 1], que seules les surfaces liées à une source lisent ; puis ses
/// facteurs d'instance `surface.<n>.lift` et `surface.<n>.drag`, dans [0, 4] (CAP-96). Une commande non finie compte pour
/// zéro, un facteur non fini pour 1, une valeur hors bornes y est ramenée. `count` vaut le nombre de surfaces à incidence
/// du véhicule, au plus [`super::vehicle::MAX_FOILS`] ; un autre nombre est ignoré. Le tout vaut jusqu'au suivant.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetSurfaces {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// Nombre de surfaces qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl SetSurfaces {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;

    /// Taille d'une surface, en octets.
    pub const ENTRY_BYTES: usize = 12;
}

/// En-tête de `SET_ROTORS` (ADR-214 D5) : 12 octets, puis `count` [`RotorEntry`].
///
/// La liste remplace la précédente : un propulseur qu'elle ne nomme pas n'a ni cyclique, ni effet de sol, ni autorotation,
/// ni courbe d'entrée. Java l'envoie à la création d'un corps et quand elle change, y compris quand une commande de
/// cyclique lue à une source change. `count` ne dépasse pas [`super::vehicle::MAX_THRUSTERS`].
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetRotors {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub reserved: u16,
}

impl SetRotors {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Le rotor d'un propulseur (ADR-214 D5) : 128 octets, alignement 4. Le natif refuse un rang hors des propulseurs, un
/// nombre de points hors de [`ROTOR_CURVE_POINTS`], une valeur non finie ou hors de ses bornes, un drapeau inconnu, et
/// compte le refus (R-1110).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RotorEntry {
    /// Le rang du propulseur dans `propulsion.thrusters` de la definition.
    pub thruster: u16,
    /// Le nombre de points de l'effet de sol, au plus [`ROTOR_CURVE_POINTS`].
    pub ground_count: u8,
    /// Le nombre de points de la courbe d'entrée, au plus [`ROTOR_CURVE_POINTS`].
    pub inlet_count: u8,
    /// Bit 0 : cyclique de tangage à une source ; bit 1 : cyclique de roulis à une source.
    pub flags: u32,
    /// La tangente de l'inclinaison maximale de l'axe de poussée ; 0 : pas de cyclique.
    pub tilt_slope: f32,
    /// Le couple d'autorotation, en N·m par m/s de descente ; 0 : aucune.
    pub autorotation: f32,
    /// Le gain du cyclique de tangage sur l'entrée `pitch`.
    pub pitch_gain: f32,
    /// Le gain du cyclique de roulis sur l'entrée `roll`.
    pub roll_gain: f32,
    /// La commande de tangage lue à sa source, dans [−1, 1].
    pub pitch_command: f32,
    /// La commande de roulis lue à sa source, dans [−1, 1].
    pub roll_command: f32,
    /// L'effet de sol : `ground_count` couples (hauteur en blocs, facteur) ; le reste à zéro.
    pub ground: [[f32; 2]; ROTOR_CURVE_POINTS],
    /// La courbe d'entrée : `inlet_count` couples (vitesse de l'air en m/s, facteur) ; le reste à zéro.
    pub inlet: [[f32; 2]; ROTOR_CURVE_POINTS],
}

impl RotorEntry {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 128;
}

/// Le nombre de points d'une courbe de [`RotorEntry`] ; le miroir de `ax_vehicle::thruster::CURVE_POINTS`.
pub const ROTOR_CURVE_POINTS: usize = 6;

/// En-tête de `SET_ENVELOPES` (ADR-214 D7) : 12 octets, puis, pour chaque enveloppe du véhicule dans l'ordre de la
/// definition, deux `f32` : la commande de son brûleur, dans [0, 1], que seules les enveloppes à air chaud lisent ; puis
/// son volume effectif en m³, le paramètre d'instance `envelope.<n>.volume`, dans [0, 10⁶] (CAP-03, CAP-39). Une
/// commande non finie compte pour zéro, un volume non fini pour celui de la definition, une valeur hors bornes y est
/// ramenée. `count` vaut le nombre d'enveloppes du véhicule, au plus [`super::vehicle::MAX_ENVELOPES`] ; un autre nombre
/// est ignoré. Le tout vaut jusqu'au suivant.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetEnvelopes {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// Nombre d'enveloppes qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl SetEnvelopes {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;

    /// Taille d'une enveloppe, en octets.
    pub const ENTRY_BYTES: usize = 8;
}

/// En-tête de `SET_TEMPERATURES` (ADR-214 D6, D7) : 12 octets, puis `envelopes` `f32` (la température de chaque enveloppe,
/// dans l'ordre de la definition), puis `thermals` `f32` (celle du moteur et de chaque propulseur déclarés, dans l'ordre
/// de la definition). Java l'envoie une fois, à la création d'un corps relu d'une sauvegarde. Une valeur non finie ou
/// nulle est ignorée (l'air la remplace) ; un compte qui n'est pas celui du véhicule refuse tout.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetTemperatures {
    /// L'assembly du véhicule.
    pub handle: Handle,
    /// Nombre de températures d'enveloppe qui suivent.
    pub envelopes: u16,
    /// Nombre de températures de moteur et de propulseurs qui suivent.
    pub thermals: u16,
}

impl SetTemperatures {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// `SET_PAIR_EXCLUSION` (ADR-214 D10, CAP-98) : 24 octets. Écarte la collision entre deux assemblies — la charge qu'on
/// largue et son porteur, l'engin qu'on lance et le sien — jusqu'à ce que leurs boîtes englobantes, la première élargie de
/// `margin` blocs, soient disjointes pendant `clear_ticks` ticks consécutifs, ou au plus `max_ticks` ticks depuis la
/// commande : le natif la lève lui-même. Refusée, sans effet, si les deux assemblies ne sont pas de la même dimension ou si
/// l'une est inconnue ; une paire déjà exclue est remplacée. Le serveur seul l'envoie.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetPairExclusion {
    /// La première assembly.
    pub a: Handle,
    /// La seconde.
    pub b: Handle,
    /// La marge de dégagement, en blocs, dans [0 ; 64].
    pub margin: f32,
    /// Les ticks consécutifs dégagés qui lèvent l'exclusion, au moins 1.
    pub clear_ticks: u16,
    /// Le plus de ticks qu'elle dure, au moins 1.
    pub max_ticks: u16,
}

impl SetPairExclusion {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;
    /// La plus grande marge, en blocs.
    pub const MAX_MARGIN: f32 = 64.0;
}

/// Le rang de corps qui désigne le corps racine d'une assembly, dans [`ApplyForce`], [`SetKinematic`] et
/// [`BodyForce`] (ADR-204 D7). Le rang 0, celui du premier corps de `bodies`, le désigne aussi.
pub const ROOT_BODY: u16 = 0xFFFF;

/// Plafond des entrées d'un `SET_BODY_FORCES` (ADR-204 D7) : 64 forces et couples par assembly et par tick. Un flux qui
/// en annonce plus est refusé (donnée hostile bornée avant allocation, R-901) ; Java écarte le surplus avant, et le dit.
pub const MAX_BODY_FORCES: u16 = 64;

/// Le repère d'une entrée de `SET_BODY_FORCES`, champ `frame` de [`BodyForce`] (ADR-204 D7).
pub mod body_force_frame {
    /// La force et le couple sont fixes dans le monde pendant le tick.
    pub const WORLD: u8 = 0;
    /// La force et le couple sont dans le repère du corps (celui de son node racine), et tournent avec lui à chaque
    /// sous-pas.
    pub const LOCAL: u8 = 1;
}

/// Drapeaux d'une entrée de `SET_BODY_FORCES`, champ `flags` de [`BodyForce`].
pub mod body_force_flags {
    /// La force s'applique au point `point` (repère du corps) : elle fait aussi tourner le corps. Sans : au centre de
    /// masse.
    pub const AT_POINT: u8 = 1 << 0;
    /// Tous les drapeaux connus.
    pub const ALL: u8 = AT_POINT;
}

/// En-tête de `SET_BODY_FORCES` (ADR-204 D7) : 16 octets, puis `count` [`BodyForce`].
///
/// Les forces et les couples que les contrôleurs d'une assembly posent pour le prochain pas : tenus à chacun de ses
/// sous-pas, puis oubliés. Plusieurs sur un même corps s'additionnent. Une entrée qui nomme un corps inconnu, ou dont
/// une valeur n'est pas finie, est ignorée ; un repère inconnu aussi. Au plus [`MAX_BODY_FORCES`] entrées.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetBodyForces {
    /// L'assembly.
    pub handle: Handle,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
    /// Réservé, à zéro.
    pub _reserved: u32,
}

impl SetBodyForces {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Une entrée de `SET_BODY_FORCES` (ADR-204 D7) : 40 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BodyForce {
    /// Le rang du corps dans `bodies` de la definition ; [`ROOT_BODY`] pour le corps racine.
    pub body: u16,
    /// Voir [`body_force_frame`].
    pub frame: u8,
    /// Voir [`body_force_flags`] ; un bit inconnu est ignoré.
    pub flags: u8,
    /// La force, en N, dans le repère `frame`.
    pub force: [f32; 3],
    /// Son point d'application, dans le repère du corps, en blocs (avec [`body_force_flags::AT_POINT`]).
    pub point: [f32; 3],
    /// Le couple, en N·m, dans le repère `frame`.
    pub torque: [f32; 3],
}

impl BodyForce {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 40;
}

/// Payload de `JAM_JOINT` (ADR-151 D6, D7) : 16 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JamJoint {
    /// L'assembly du joint.
    pub handle: Handle,
    /// Son rang dans la definition.
    pub joint: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
    /// Désalignement d'ancrage, en blocs ; 0 rend les réglages d'origine.
    pub misalignment: f32,
}

impl JamJoint {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Payload de `BREAK_JOINT` (ADR-151 D5, D7) : 12 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BreakJoint {
    /// L'assembly du joint.
    pub handle: Handle,
    /// Son rang dans la definition.
    pub joint: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl BreakJoint {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Payload d'`ANIMATE_ASSEMBLY` (ADR-155, tranche 3) : 48 octets, puis `command.mask_count`
/// index de nodes `u32`. L'instant de la commande est un tick du serveur, celui que `submit` porte.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct AnimateAssembly {
    /// L'assembly.
    pub handle: Handle,
    /// La commande.
    pub command: super::animation::AnimCommand,
}

impl AnimateAssembly {
    /// Taille sur la frontière, en octets, sans les nodes du masque.
    pub const BYTES: usize = 48;
}

/// Forme d'un proxy d'entité vanilla, champ `shape` de [`EntityProxyDesc`] (R-614).
pub mod entity_proxy_shape {
    /// Boîte : l'AABB de l'entité.
    pub const BOX: u8 = 0;
    /// Capsule verticale inscrite dans l'AABB : un être vivant.
    pub const CAPSULE: u8 = 1;
}

/// Drapeaux de [`SetDimensionEnv`], champ `flags`.
pub mod dimension_env_flags {
    /// Un fluide est présent : `fluid_surface`/`fluid_density` sont significatifs.
    pub const FLUID_PRESENT: u32 = 1 << 0;
    /// L'air est déclaré (ADR-214 D1) : `air_*` sont significatifs. Sans, l'air standard (1,225 kg/m³) partout.
    pub const AIR_PRESENT: u32 = 1 << 1;
    /// Les rafales sont déclarées (ADR-214 D2) : `gust_*` sont significatifs. Sans, aucune rafale.
    pub const GUSTS_PRESENT: u32 = 1 << 2;
}

/// En-tête de `SET_TERRAIN_COLUMNS` (ADR-207 D5, précision du 2026-12-17, A178) : 16 octets, alignement 8, puis `count`
/// [`TerrainColumnEntry`].
///
/// Le relief d'une dimension : pour chaque chunk chargé, la boîte de ses 16 × 16 blocs, de `bottom` au-dessus de son plus
/// haut bloc qui arrête le mouvement, fluides exclus. Il ne sert qu'au jugement de l'échelle des distances, jamais à la
/// physique. [`terrain_columns_flags::CLEAR`] retire d'abord tout le relief de la dimension. `count` ne dépasse pas
/// [`MAX_TERRAIN_COLUMNS`] ; un drapeau inconnu fait refuser la commande entière, une entrée hors bornes elle seule
/// (compte `sanitized`).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetTerrainColumns {
    /// Dimension visée.
    pub dimension: u64,
    /// Nombre d'entrées qui suivent.
    pub count: u16,
    /// Voir [`terrain_columns_flags`].
    pub flags: u16,
    /// Réservé, à zéro.
    pub reserved: u32,
}

impl SetTerrainColumns {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Les drapeaux de [`SetTerrainColumns`].
pub mod terrain_columns_flags {
    /// Retirer tout le relief de la dimension avant de poser les entrées.
    pub const CLEAR: u16 = 1;
}

/// Le plus d'entrées d'un `SET_TERRAIN_COLUMNS` ; Java découpe au-delà. Un flux qui en annonce plus est refusé, avant
/// toute allocation (R-901).
pub const MAX_TERRAIN_COLUMNS: u16 = 4096;

/// La plus grande valeur absolue d'une coordonnée de chunk d'une colonne : le bord du monde de Minecraft, 3·10⁷ blocs.
pub const MAX_TERRAIN_CHUNK: i32 = 1_875_000;

/// La plus grande valeur absolue d'une hauteur de colonne, en blocs : `Level.MAX_ENTITY_SPAWN_Y`, 2·10⁷.
pub const MAX_TERRAIN_HEIGHT: i32 = 20_000_000;

/// Une colonne du relief (ADR-207 D5, A178) : 16 octets, alignement 4. `top <= bottom` retire la colonne du chunk.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TerrainColumnEntry {
    /// L'abscisse du chunk (bloc `x >> 4`).
    pub chunk_x: i32,
    /// L'ordonnée du chunk (bloc `z >> 4`).
    pub chunk_z: i32,
    /// Le bas de la colonne, en blocs.
    pub bottom: i32,
    /// Le dessus de la colonne, exclu, en blocs.
    pub top: i32,
}

impl TerrainColumnEntry {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Les drapeaux de [`SetAssemblyDistanceScale`] (A181). Un drapeau inconnu fait refuser la commande.
pub mod assembly_distance_scale_flags {
    /// Les trois axes ; sans lui, le plan horizontal (x et z).
    pub const ALL_AXES: u32 = 1;
    /// Retire le réglage de l'assembly, qui retrouve celui de sa dimension ; les autres champs ne sont pas lus.
    pub const CLEAR: u32 = 2;
}

/// Payload de `SET_ASSEMBLY_DISTANCE_SCALE` (ADR-207, précision du 2026-12-17, A181, CAP-117) : 24 octets. L'échelle
/// des distances propre à une assembly, qui **remplace** pour elle celle de sa dimension ; une échelle de 1 est un
/// réglage (l'assembly en est exemptée), le retrait passe par [`assembly_distance_scale_flags::CLEAR`]. Mêmes bornes que
/// [`SetDistanceScale`] ; hors bornes, drapeau inconnu ou assembly inconnue : refusée (compte `sanitized`).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetAssemblyDistanceScale {
    /// L'assembly.
    pub handle: Handle,
    /// L'échelle au large, de 1 à 10 000.
    pub scale: f32,
    /// Distance en deçà de laquelle l'échelle vaut 1, en blocs.
    pub near: f32,
    /// Distance au-delà de laquelle l'échelle vaut `scale`, en blocs.
    pub far: f32,
    /// Voir [`assembly_distance_scale_flags`].
    pub flags: u32,
}

impl SetAssemblyDistanceScale {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;
}

/// Les axes de l'échelle des distances, champ `axes` de [`SetDistanceScale`] (ADR-207 D5).
pub mod distance_scale_axes {
    /// Le plan horizontal, x et z : l'altitude garde ses blocs.
    pub const HORIZONTAL: u32 = 0;
    /// Les trois axes (une dimension spatiale).
    pub const ALL: u32 = 1;
}

/// En-tête du flux de commandes (ADR-114).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CommandStreamHeader {
    /// Version du protocole ; incrémentée à tout changement de payload.
    pub schema_version: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl CommandStreamHeader {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 8;
    /// Version courante du protocole : 4 depuis `CREATE_ASSEMBLY` par empreinte de definition
    /// compilée (ADR-156 D4), après les assemblies à plusieurs corps (3, ADR-151 D7) et l'index de
    /// matériau des tuiles (2, ADR-149).
    pub const CURRENT_SCHEMA: u32 = 4;
}

/// En-tête d'une commande : opcode et longueur de son payload (ADR-114).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SimCommandHeader {
    /// Opcode, voir [`opcode`].
    pub opcode: u32,
    /// Nombre d'octets de payload qui suivent.
    pub payload_len: u32,
}

impl SimCommandHeader {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 8;
}

/// Payload de `REMOVE_ASSEMBLY`.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RemoveAssembly {
    /// Assembly à retirer.
    pub handle: Handle,
}

impl RemoveAssembly {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 8;
}

/// Payload de `SET_KINEMATIC` : 56 octets. Sur une assembly figée, le corps de rang `body` arrive à la pose donnée au
/// prochain pas ; le corps racine y mène les autres du même mouvement, un autre corps y va seul (ADR-183 D4, ADR-204 D7).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetKinematic {
    /// L'assembly visée.
    pub handle: Handle,
    /// Pose monde imposée pour le prochain pas.
    pub transform: WorldTransform,
    /// Le rang du corps dans `bodies` de la definition ; [`ROOT_BODY`] pour le corps racine (ADR-204 D7).
    pub body: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
    /// Réservé, à zéro.
    pub _reserved: u32,
}

impl SetKinematic {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 56;
}

/// Drapeaux de [`MoveAssembly`], champ `flags`.
pub mod move_flags {
    /// Les vitesses sont mises à zéro au lieu de tourner avec l'assembly.
    pub const RESET: u32 = 1 << 0;
}

/// Payload de `MOVE_ASSEMBLY` (ADR-183 D2) : 56 octets. La pose monde où le corps racine arrive ; tous les corps de
/// l'assembly et de celles que des attaches lui relient le suivent d'un même mouvement rigide.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct MoveAssembly {
    /// L'assembly déplacée.
    pub handle: Handle,
    /// La pose monde demandée de son corps racine.
    pub transform: WorldTransform,
    /// Voir [`move_flags`].
    pub flags: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl MoveAssembly {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 56;
}

/// Payload de `SET_PILOTED` (ADR-192 D5) : 16 octets. Dit si un joueur est aux commandes de l'assembly ; au palier
/// `SAFE` de la simulation, seuls les ensembles attachés dont une assembly l'est sont simulés. Vaut jusqu'à la
/// commande suivante.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetPiloted {
    /// L'assembly.
    pub handle: Handle,
    /// 1 quand un joueur est aux commandes, 0 sinon.
    pub piloted: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetPiloted {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Payload de `SET_IMPACT_AUTHOR` (ADR-235 D8) : 16 octets. Dit quelle entité mène l'assembly ; vaut jusqu'à la commande
/// suivante, et la précédente reste l'ancien conducteur pendant `damage.author_memory_s`.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetImpactAuthor {
    /// L'assembly.
    pub handle: Handle,
    /// L'identifiant de l'entité, `0` pour personne.
    pub entity: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetImpactAuthor {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Payload de `SET_SPEED_LIMIT` (ADR-211 D6, CAP-107) : 16 octets. La vitesse linéaire maximale, en m/s, de chaque corps
/// de l'assembly ; leur borne angulaire (R-180) est gardée. Rien ne se réveille. Une valeur non finie, nulle ou négative
/// est refusée (compte `sanitized`) : Java l'a déjà refusée et nommée.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetSpeedLimit {
    /// L'assembly.
    pub handle: Handle,
    /// La vitesse linéaire maximale, en m/s.
    pub max_linear: f32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetSpeedLimit {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Payload de `SET_ASSEMBLY_VELOCITY` (ADR-211 D10, CAP-114) : 40 octets. Impose, en repère monde, la vitesse linéaire du
/// corps racine (m/s) et la vitesse angulaire (rad/s) de l'assembly, selon `flags` ; ce qui n'est pas imposé garde sa
/// valeur. Chaque corps dynamique de l'assembly reçoit le mouvement rigide qui en découle, `v + ω × r`, borné par ses
/// limites de R-180 (la vitesse maximale effective d'ADR-211 comprise), et se réveille. Une valeur non finie, ou des
/// drapeaux inconnus ou nuls, sont refusés (compte `sanitized`).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetAssemblyVelocity {
    /// L'assembly.
    pub handle: Handle,
    /// Ce qui est imposé, voir [`assembly_velocity_flags`].
    pub flags: u32,
    /// La vitesse linéaire du corps racine, en m/s.
    pub linear: [f32; 3],
    /// La vitesse angulaire, en rad/s.
    pub angular: [f32; 3],
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetAssemblyVelocity {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 40;
}

/// Payload de `SET_FROZEN` (ADR-183 D3) : 16 octets. Une assembly figée est cinématique : rien ne la pousse, elle
/// porte et bloque ; ses roues et ses moteurs ne tournent pas. Rendue au moteur, elle repart à l'arrêt.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetFrozen {
    /// L'assembly.
    pub handle: Handle,
    /// 1 pour la figer, 0 pour la rendre au moteur.
    pub frozen: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetFrozen {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// Payload de `APPLY_FORCE`, `APPLY_IMPULSE` et `APPLY_TORQUE` : 40 octets.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ApplyForce {
    /// L'assembly visée.
    pub handle: Handle,
    /// Vecteur force ou impulsion, en repère monde.
    pub vector: [f32; 3],
    /// Point d'application, en coordonnées locales du corps (si `at_point`).
    pub point: [f32; 3],
    /// Non nul : appliquer au `point` ; nul : force centrale.
    pub at_point: u32,
    /// Le rang du corps dans `bodies` de la definition ; [`ROOT_BODY`] pour le corps racine (ADR-204 D7).
    pub body: u16,
    /// Réservé, à zéro.
    pub _pad: u16,
}

impl ApplyForce {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 40;
}

/// Payload de `SET_DIMENSION_ENV` (§10.6).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetDimensionEnv {
    /// Dimension visée.
    pub dimension: u64,
    /// Gravité, en m/s².
    pub gravity: [f32; 3],
    /// Vent, en m/s.
    pub wind: [f32; 3],
    /// Altitude de la surface du fluide (si `FLUID_PRESENT`).
    pub fluid_surface: f32,
    /// Masse volumique du fluide (si `FLUID_PRESENT`).
    pub fluid_density: f32,
    /// Drapeaux, voir [`dimension_env_flags`].
    pub flags: u32,
    /// Masse volumique de l'air au niveau de référence, en kg/m³ (si `AIR_PRESENT`, ADR-214 D1).
    pub air_density: f32,
    /// Altitude de référence de l'air, en blocs du monde (si `AIR_PRESENT`).
    pub air_reference_y: f32,
    /// Hauteur d'échelle de l'air, en blocs (si `AIR_PRESENT`).
    pub air_scale_height: f32,
    /// Température de l'air au niveau de référence, en K (si `AIR_PRESENT`).
    pub air_temperature: f32,
    /// La plus grande vitesse d'une rafale, en m/s (si `GUSTS_PRESENT`, ADR-214 D2).
    pub gust_amplitude: f32,
    /// Le pas du réseau des rafales dans l'espace, en blocs (si `GUSTS_PRESENT`).
    pub gust_length: f32,
    /// Le pas du réseau des rafales dans le temps, en s (si `GUSTS_PRESENT`).
    pub gust_period: f32,
    /// La part verticale des rafales, de 0 à 1 (si `GUSTS_PRESENT`).
    pub gust_vertical: f32,
    /// La graine des rafales (si `GUSTS_PRESENT`).
    pub gust_seed: u32,
}

impl SetDimensionEnv {
    /// Taille sur la frontière, en octets : 80 depuis les rafales d'ADR-214 D2, 64 depuis l'air de D1, 48 avant.
    pub const BYTES: usize = 80;
}

/// Payload de `SET_ENV_CLOCK` (ADR-214 D2) : 16 octets, alignement 8. Le tick du serveur auquel le prochain pas de la
/// dimension correspond ; le monde prédit d'un client y envoie celui de chaque pas qu'il rejoue.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetEnvClock {
    /// Dimension visée.
    pub dimension: u64,
    /// Le tick du serveur.
    pub tick: u64,
}

impl SetEnvClock {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 16;
}

/// En-tête de `SET_ENV_ZONES` (ADR-214 D3) : 16 octets, suivis de `count` [`EnvZoneDesc`]. La liste remplace les zones de
/// la dimension, dans l'ordre où elles se composent ; `count` nul les retire.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetEnvZones {
    /// Dimension visée.
    pub dimension: u64,
    /// Le nombre de zones qui suivent, au plus [`SetEnvZones::MAX_ZONES`].
    pub count: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetEnvZones {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 16;
    /// Le plus de zones qu'une commande porte : la borne de la frontière, au-delà de laquelle la commande est refusée.
    /// Le plafond de jeu, plus bas, est `physics.environment_max_zones`, que Java applique.
    pub const MAX_ZONES: u32 = 4096;
}

/// Les formes d'une zone, champ `shape` de [`EnvZoneDesc`].
pub mod env_zone_shape {
    /// Une boîte : `a` son coin bas, `b` son coin haut.
    pub const BOX: u32 = 0;
    /// Une sphère : `a` son centre, `b[0]` son rayon.
    pub const SPHERE: u32 = 1;
    /// Toute la dimension.
    pub const DIMENSION: u32 = 2;
}

/// Les effets qu'une zone porte, champ `mask` de [`EnvZoneDesc`] ; leur opération (0 remplacer, 1 ajouter, 2 multiplier)
/// est dans `ops`, deux bits par effet, au rang de son bit.
pub mod env_zone_mask {
    /// Le vent.
    pub const WIND: u32 = 1 << 0;
    /// La gravité (ADR-220 D1).
    pub const GRAVITY: u32 = 1 << 1;
    /// La masse volumique de l'air.
    pub const AIR_DENSITY: u32 = 1 << 2;
    /// La température de l'air.
    pub const AIR_TEMPERATURE: u32 = 1 << 3;
    /// L'adhérence du sol.
    pub const GRIP: u32 = 1 << 4;
    /// Des rafales, qui remplacent celles de la dimension (sans opération).
    pub const GUSTS: u32 = 1 << 5;
}

/// Une zone d'environnement de `SET_ENV_ZONES` (ADR-214 D3) : 128 octets, alignement 8.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EnvZoneDesc {
    /// La forme, voir [`env_zone_shape`].
    pub shape: u32,
    /// Les effets portés, voir [`env_zone_mask`].
    pub mask: u32,
    /// L'opération de chaque effet, deux bits au rang de son bit dans `mask`.
    pub ops: u32,
    /// La largeur du fondu en bord, en blocs.
    pub fade: f32,
    /// Le coin bas d'une boîte, ou le centre d'une sphère, en blocs du monde.
    pub a: [f64; 3],
    /// Le coin haut d'une boîte, ou le rayon d'une sphère en `b[0]`.
    pub b: [f64; 3],
    /// Le vent, en m/s.
    pub wind: [f32; 3],
    /// La gravité, en m/s².
    pub gravity: [f32; 3],
    /// La masse volumique de l'air, en kg/m³.
    pub air_density: f32,
    /// La température de l'air, en K.
    pub air_temperature: f32,
    /// Le facteur d'adhérence du sol.
    pub grip: f32,
    /// Les rafales : amplitude (m/s), pas d'espace (blocs), pas de temps (s), part verticale.
    pub gusts: [f32; 4],
    /// La graine des rafales.
    pub gust_seed: u32,
    /// Réservé, à zéro.
    pub _pad: [u32; 2],
}

impl EnvZoneDesc {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 128;
}

/// Payload de `SET_DISTANCE_SCALE` (ADR-207 D5, CAP-113) : 24 octets, alignement 8. Une échelle de 1 retire le réglage ;
/// une échelle hors de 1 à 10 000, ou une bande qui n'est pas `0 ≤ near < far`, est refusée par le natif (compte
/// `sanitized`) : Java les a déjà refusées et nommées.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetDistanceScale {
    /// Dimension visée.
    pub dimension: u64,
    /// L'échelle au large, de 1 à 10 000.
    pub scale: f32,
    /// Distance en deçà de laquelle l'échelle vaut 1, en blocs.
    pub near: f32,
    /// Distance au-delà de laquelle l'échelle vaut `scale`, en blocs.
    pub far: f32,
    /// Les axes mis à l'échelle, voir [`distance_scale_axes`].
    pub axes: u32,
}

impl SetDistanceScale {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;
}

/// En-tête de `CREATE_ASSEMBLY` (IF-03, ADR-114 ; definition compilée, ADR-156 D4).
///
/// L'assembly prend ce que sa definition déclare — corps, joints, colliders, groupes, animation
/// serveur — de la definition compilée que le registre de la session tient sous `definition`
/// (DM-09, `AssemblyDesc.definition`) ; l'en-tête ne porte que ce qui est propre à cette apparition.
/// Suivi, si [`create_assembly_flags::RESTORED`], de l'état restauré (ADR-153 D3) : un
/// [`RestoredBody`] par corps de la definition compilée, puis un [`RestoredJoint`] par joint.
/// [`create_assembly_payload`] assemble ce payload.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CreateAssembly {
    /// Handle d'assembly attribué par Java, pour le routage de ses corps.
    pub handle: Handle,
    /// Dimension d'accueil (R-610).
    pub dimension: u64,
    /// Pose monde de spawn : celle du repère de l'assembly, que suit le corps racine.
    pub spawn: WorldTransform,
    /// Empreinte de la definition compilée : FNV-1a 64 de son identifiant, celle que porte le NBT.
    pub definition: u64,
    /// Drapeaux, voir [`create_assembly_flags`].
    pub flags: u8,
    /// Réservé, à zéro.
    pub _pad: [u8; 7],
}

/// Drapeaux de [`CreateAssembly`], champ `flags`.
pub mod create_assembly_flags {
    /// L'état restauré suit l'en-tête (ADR-153 D3) : un [`super::RestoredBody`] par corps, puis
    /// un [`super::RestoredJoint`] par joint.
    pub const RESTORED: u8 = 1 << 1;
    /// L'assembly naît endormie, comme la gestion d'activité endort : ses vitesses gelées,
    /// rendues au réveil (22.4, ADR-153 D4).
    pub const ASLEEP: u8 = 1 << 2;
    /// L'assembly est un proxy du monde prédit d'un client (ADR-168, précision 6c-C2) : ses corps naissent
    /// cinématiques, sans joint, sans véhicule, sans animation, et se posent par `SET_ASSEMBLY_POSE`.
    pub const KINEMATIC: u8 = 1 << 4;
    /// Le moteur du véhicule naît tournant, contact tenu pour mis : celui du corps précédent tournait (ADR-198 D2).
    /// Sans effet sur une assembly qui n'est pas un véhicule, ni sur un proxy.
    pub const ENGINE_RUNNING: u8 = 1 << 5;
    /// Tous les drapeaux connus. Le bit 0 (autocollision) et le bit 3 (section `ANIM`) d'avant
    /// ADR-156 viennent désormais de la definition compilée ; ils ne reprennent pas de sens.
    pub const ALL: u8 = RESTORED | ASLEEP | KINEMATIC | ENGINE_RUNNING;
}

/// Plafond de corps par assembly (R-190, `E-3050`).
pub const MAX_ASSEMBLY_BODIES: usize = 64;

impl CreateAssembly {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 72;

    /// Décalage de l'état restauré dans le payload.
    pub const RESTORED_OFFSET: usize = Self::BYTES;

    /// Écrit l'en-tête en little-endian, dans sa disposition figée, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.extend_from_slice(&self.handle.index.to_le_bytes());
        out.extend_from_slice(&self.handle.generation.to_le_bytes());
        out.extend_from_slice(&self.dimension.to_le_bytes());
        for value in self.spawn.position {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in self.spawn.rotation {
            out.extend_from_slice(&value.to_le_bytes());
        }
        out.extend_from_slice(&self.definition.to_le_bytes());
        out.push(self.flags);
        out.extend_from_slice(&[0u8; 7]);
    }

    /// Lit un en-tête au début de `bytes` ; `None` s'il est tronqué ou porte un drapeau inconnu.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let u32_at = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let u64_at = |at: usize| u64::from_le_bytes(bytes[at..at + 8].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let f64_at = |at: usize| f64::from_le_bytes(bytes[at..at + 8].try_into().expect("borne"));
        let flags = bytes[64];
        if flags & !create_assembly_flags::ALL != 0 {
            return None;
        }
        Some(Self {
            handle: Handle::new(u32_at(0), u32_at(4)),
            dimension: u64_at(8),
            spawn: WorldTransform {
                position: [f64_at(16), f64_at(24), f64_at(32)],
                rotation: [f32_at(40), f32_at(44), f32_at(48), f32_at(52)],
            },
            definition: u64_at(56),
            flags,
            _pad: [0; 7],
        })
    }
}

/// Un corps de `CREATE_ASSEMBLY` (ADR-151 D2, D7) : sa description DM-08 et son node racine.
///
/// Sur la frontière : la description ([`BodyDesc::WIRE_BYTES`] octets), le node racine
/// (`u32`), puis 4 octets réservés, à zéro — 64 octets, alignés sur 8.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct AssemblyBodyEntry {
    /// Description DM-08 du corps (ADR-130).
    pub desc: BodyDesc,
    /// Node racine du corps dans l'asset. Ses descendants lui appartiennent, sauf ceux d'un
    /// autre corps plus proche ; le corps racine prend aussi les nodes qu'aucun ne réclame.
    pub root_node: u32,
}

impl AssemblyBodyEntry {
    /// Taille d'une entrée sur la frontière, en octets.
    pub const WIRE_BYTES: usize = 64;

    /// Écrit l'entrée en little-endian, réservé compris, à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        self.desc.write_le(out);
        out.extend_from_slice(&self.root_node.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
    }

    /// Lit une entrée au début de `bytes` ; `None` si elle est tronquée ou si sa description
    /// ne se lit pas.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::WIRE_BYTES)?;
        let desc = BodyDesc::read_le(bytes)?;
        let at = BodyDesc::WIRE_BYTES;
        let root_node = u32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        Some(Self { desc, root_node })
    }
}

/// L'état restauré d'un corps (ADR-153 D3) : sa pose monde et ses vitesses monde, telles que la
/// sauvegarde les a gardées.
///
/// Sur la frontière, 64 octets little-endian : position `f64[3]`, rotation `f32[4]`
/// `(x, y, z, w)`, vitesse linéaire `f32[3]` (m/s), vitesse angulaire `f32[3]` (rad/s).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RestoredBody {
    /// Position monde, en blocs.
    pub position: [f64; 3],
    /// Rotation, quaternion `(x, y, z, w)`.
    pub rotation: [f32; 4],
    /// Vitesse linéaire monde, en m/s.
    pub lin_vel: [f32; 3],
    /// Vitesse angulaire monde, en rad/s.
    pub ang_vel: [f32; 3],
}

impl RestoredBody {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 64;

    /// Écrit l'état en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        for value in self.position {
            out.extend_from_slice(&value.to_le_bytes());
        }
        for value in self
            .rotation
            .iter()
            .chain(&self.lin_vel)
            .chain(&self.ang_vel)
        {
            out.extend_from_slice(&value.to_le_bytes());
        }
    }

    /// Lit un état au début de `bytes` ; `None` s'il est tronqué, si une valeur n'est pas finie
    /// ou si la rotation est nulle.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let f64_at = |at: usize| f64::from_le_bytes(bytes[at..at + 8].try_into().expect("borne"));
        let f32_at = |at: usize| f32::from_le_bytes(bytes[at..at + 4].try_into().expect("borne"));
        let body = Self {
            position: [f64_at(0), f64_at(8), f64_at(16)],
            rotation: [f32_at(24), f32_at(28), f32_at(32), f32_at(36)],
            lin_vel: [f32_at(40), f32_at(44), f32_at(48)],
            ang_vel: [f32_at(52), f32_at(56), f32_at(60)],
        };
        let finite = body.position.iter().all(|value| value.is_finite())
            && body
                .rotation
                .iter()
                .chain(&body.lin_vel)
                .chain(&body.ang_vel)
                .all(|value| value.is_finite());
        let norm: f32 = body.rotation.iter().map(|value| value * value).sum();
        (finite && norm > 1e-6).then_some(body)
    }
}

/// L'état restauré d'un joint (ADR-153 D3) : rompu ou non, et le désalignement de son ancrage.
///
/// Sur la frontière, 8 octets : drapeaux `u8` ([`restored_joint_flags`]), 3 octets réservés à
/// zéro, désalignement `f32` (blocs).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RestoredJoint {
    /// Drapeaux, voir [`restored_joint_flags`].
    pub flags: u8,
    /// Désalignement de son ancrage, en blocs ; `0` ne grippe pas.
    pub misalignment: f32,
}

/// Drapeaux de [`RestoredJoint`].
pub mod restored_joint_flags {
    /// Le joint est rompu.
    pub const BROKEN: u8 = 1 << 0;
}

impl RestoredJoint {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 8;

    /// Écrit l'état en little-endian à la fin de `out`.
    pub fn write_le(&self, out: &mut Vec<u8>) {
        out.push(self.flags);
        out.extend_from_slice(&[0u8; 3]);
        out.extend_from_slice(&self.misalignment.to_le_bytes());
    }

    /// Lit un état au début de `bytes` ; `None` s'il est tronqué ou si son désalignement est
    /// négatif ou non fini.
    #[must_use]
    pub fn read_le(bytes: &[u8]) -> Option<Self> {
        let bytes = bytes.get(..Self::BYTES)?;
        let misalignment = f32::from_le_bytes(bytes[4..8].try_into().expect("borne"));
        (misalignment.is_finite() && misalignment >= 0.0).then_some(Self {
            flags: bytes[0],
            misalignment,
        })
    }
}

/// Le payload de `CREATE_ASSEMBLY` : l'en-tête, puis l'état restauré s'il y en a un ; le drapeau
/// [`create_assembly_flags::RESTORED`] de l'en-tête suit `restored`.
#[must_use]
pub fn create_assembly_payload(
    header: &CreateAssembly,
    restored: Option<(&[RestoredBody], &[RestoredJoint])>,
) -> Vec<u8> {
    let flags = if restored.is_some() {
        header.flags | create_assembly_flags::RESTORED
    } else {
        header.flags & !create_assembly_flags::RESTORED
    };
    let mut out = Vec::new();
    CreateAssembly { flags, ..*header }.write_le(&mut out);
    if let Some((bodies, joints)) = restored {
        for body in bodies {
            body.write_le(&mut out);
        }
        for joint in joints {
            joint.write_le(&mut out);
        }
    }
    out
}

/// En-tête de `SET_WORLD_COLLISION` (C-38, R-640 ; ADR-117).
///
/// Suivi **dans le même payload** de `box_count` boîtes `[f32; 6]`
/// (`[minx, miny, minz, maxx, maxy, maxz]`), **relatives à l'origine de la section**
/// (`section × 16`), en blocs quantifiés en 1/16. Avec `palette_count == 0`, toutes portent
/// le matériau dominant de la section (R-643). Sinon (ADR-180 D1) suivent, après les boîtes,
/// `palette_count` index de matériaux `u16` puis un rang `u8` par boîte dans cette palette.
/// `box_count == 0` retire la tuile de collision.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWorldCollision {
    /// Dimension visée (R-610).
    pub dimension: u64,
    /// Index de la section 16³ (`coord_bloc >> 4`).
    pub section: [i32; 3],
    /// Nombre de boîtes qui suivent.
    pub box_count: u32,
    /// Index du matériau dominant (R-643) dans la table de la session (ADR-149), ou
    /// [`super::physics::NO_MATERIAL`].
    pub material: u16,
    /// Matériaux de la palette qui suit les boîtes (ADR-180), au plus
    /// [`MAX_TILE_PALETTE`] ; 0 sans palette.
    pub palette_count: u16,
    /// Réservé, à zéro.
    pub _reserved: u32,
}

impl SetWorldCollision {
    /// Taille de l'en-tête sur la frontière, en octets (hors boîtes).
    pub const BYTES: usize = 32;
}

/// Matériaux au plus dans la palette d'une tuile (ADR-180 D1).
pub const MAX_TILE_PALETTE: u16 = 16;

/// En-tête de `SET_WORLD_HEIGHTFIELD` (C-38, R-641 ; ADR-117).
///
/// Suivi **dans le même payload** de `rows × cols` hauteurs `f32`, en disposition
/// ligne-major (`row` sur z, `col` sur x). Le champ couvre la section, centré sur le
/// plan x-z ; la hauteur monde d'un sommet vaut `height × scale.y`. Avec
/// `palette_count > 0` (ADR-180 D1) suivent `palette_count` index de matériaux `u16`, puis
/// un rang `u8` par cellule, `(rows − 1) × (cols − 1)`, dans la même disposition.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWorldHeightfield {
    /// Dimension visée (R-610).
    pub dimension: u64,
    /// Index de la section 16³.
    pub section: [i32; 3],
    /// Nombre de lignes (axe z), ≥ 2.
    pub rows: u32,
    /// Nombre de colonnes (axe x), ≥ 2.
    pub cols: u32,
    /// Index du matériau dominant (R-643) dans la table de la session (ADR-149), ou
    /// [`super::physics::NO_MATERIAL`].
    pub material: u16,
    /// Matériaux de la palette qui suit les hauteurs (ADR-180), au plus
    /// [`MAX_TILE_PALETTE`] ; 0 sans palette.
    pub palette_count: u16,
    /// Réservé, à zéro.
    pub _reserved: u32,
    /// Échelle `[x, y, z]` : étendue en blocs sur x et z, facteur de hauteur sur y.
    pub scale: [f32; 3],
}

impl SetWorldHeightfield {
    /// Taille de l'en-tête sur la frontière, en octets (hors hauteurs).
    pub const BYTES: usize = 48;
}

/// En-tête de `SET_WORLD_FLUID` (C-38, R-642 ; ADR-117).
///
/// Suivi **dans le même payload** de `box_count` boîtes `[f32; 7]` : `[minx, miny, minz,
/// maxx, maxy, maxz, densité]`, relatives à la section, quantifiées 1/16, chacune avec la
/// masse volumique de son fluide en kg/m³ (ADR-213 D3 : une section peut mêler eau et lave,
/// que la fusion des boîtes ne mêle pas). Une boîte de densité non positive est ignorée ;
/// `box_count == 0`, ou aucune boîte gardée, retire les volumes de fluide.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SetWorldFluid {
    /// Dimension visée (R-610).
    pub dimension: u64,
    /// Index de la section 16³.
    pub section: [i32; 3],
    /// Nombre de boîtes de fluide qui suivent.
    pub box_count: u32,
    /// Réservé, à zéro (la densité d'une section, avant ADR-213, est passée à chaque boîte).
    pub _pad: [u32; 2],
}

impl SetWorldFluid {
    /// Taille de l'en-tête sur la frontière, en octets (hors boîtes).
    pub const BYTES: usize = 32;
    /// Taille d'une boîte qui suit l'en-tête, en octets : sept `f32`.
    pub const BOX_BYTES: usize = 28;
}

/// Payload de `REMOVE_WORLD_COLLISION` et `REMOVE_WORLD_FLUID` (C-38 ; ADR-117).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RemoveWorldTile {
    /// Dimension visée (R-610).
    pub dimension: u64,
    /// Index de la section 16³ à retirer.
    pub section: [i32; 3],
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl RemoveWorldTile {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 24;
}

/// En-tête de `SET_OBSERVERS` (ADR-123 §2).
///
/// Suivi **dans le même payload** de `count` positions monde `[f64; 3]`, en blocs : les
/// joueurs de la dimension, spectateurs exclus. État **par tick** : une dimension sans
/// `SET_OBSERVERS` dans le flux d'un tick n'a aucun observateur pour ce tick.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetObservers {
    /// Dimension visée (R-610).
    pub dimension: u64,
    /// Nombre de positions qui suivent.
    pub count: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetObservers {
    /// Taille de l'en-tête sur la frontière, en octets (hors positions).
    pub const BYTES: usize = 16;
    /// Taille d'une position qui suit l'en-tête, en octets.
    pub const POSITION_BYTES: usize = 24;
}

/// En-tête de `SET_ENTITY_PROXIES` (ADR-123 §5).
///
/// Suivi **dans le même payload** de `count` [`EntityProxyDesc`]. L'ensemble des proxies
/// d'une dimension est **remplacé à chaque tick** : une entité absente du flux perd son
/// proxy, une dimension sans `SET_ENTITY_PROXIES` n'en a plus aucun.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetEntityProxies {
    /// Dimension visée (R-610).
    pub dimension: u64,
    /// Nombre de proxies qui suivent.
    pub count: u32,
    /// Réservé, à zéro.
    pub _pad: u32,
}

impl SetEntityProxies {
    /// Taille de l'en-tête sur la frontière, en octets (hors proxies).
    pub const BYTES: usize = 16;
}

/// En-tête de `SET_DEFORM_REGIONS` (ADR-237) : 24 octets, puis `region_count`
/// [`DeformRegionDesc`](super::integrity::DeformRegionDesc) de 88 octets, puis `sample_count` [`DeformSample`], puis
/// `anchor_bytes` octets de masques d'ancrages.
///
/// Le masque d'une région commence à son `anchor_mask_offset`, compté dans ces derniers octets : un bit par nœud, le nœud 0 au
/// bit de poids faible du premier octet. Le `material` d'une région est son rang dans la table de `SET_PHYSICS_MATERIALS`.
/// Une région refusée fait refuser toute la commande (`E-8010`) : l'assembly reste sans déformation. La redonner remplace
/// tout, champ compris. `REMOVE_ASSEMBLY` rend le champ.
///
/// Avec [`deform_regions_flags::FROM_DEFINITION`], ni région ni sommet : le corps est l'empreinte `u64` d'une definition
/// compilée, dont les régions sont reprises (ADR-240 D1). Le champ est alors **tenu** : `CREATE_ASSEMBLY` le garde,
/// `REMOVE_ASSEMBLY` ne l'oublie pas. L'empreinte `0` le rend.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetDeformRegions {
    /// L'assembly.
    pub handle: Handle,
    /// Régions, dans l'ordre de leurs rangs.
    pub region_count: u32,
    /// Sommets de résidu.
    pub sample_count: u32,
    /// Octets des masques.
    pub anchor_bytes: u32,
    /// Voir [`deform_regions_flags`].
    pub flags: u32,
}

impl SetDeformRegions {
    /// Taille de l'en-tête sur la frontière, en octets.
    pub const BYTES: usize = 24;
}

/// Drapeaux de [`SetDeformRegions`].
pub mod deform_regions_flags {
    /// Les impacts de cette assembly arrivent d'un serveur : `axion_deform_replay` fait avancer son temps, pas le pas de
    /// simulation.
    pub const REPLAYED: u32 = 1 << 0;
    /// Le corps est l'empreinte d'une definition : un client tient le champ d'un engin que son monde physique n'a pas toujours.
    /// Seulement avec [`REPLAYED`].
    pub const FROM_DEFINITION: u32 = 1 << 1;
    /// Le serveur déchire (`deformation.tear_enabled`, lu chez lui) : le champ tenu déchire les mêmes cellules, quoi que dise le
    /// réglage d'ici. Seulement avec [`FROM_DEFINITION`].
    pub const TEARS: u32 = 1 << 2;
    /// Tous les drapeaux connus.
    pub const ALL: u32 = REPLAYED | FROM_DEFINITION | TEARS;
}

/// Un sommet qui peut porter un résidu aux niveaux `Q-3` et `Q-4` (ADR-237) : régions croissantes, puis sommets croissants.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct DeformSample {
    /// La région.
    pub region: u32,
    /// Rang du sommet dans l'asset.
    pub vertex: u32,
    /// Sa position au repos, dans l'espace de la part.
    pub position: [f32; 3],
}

impl DeformSample {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 20;
}

/// Payload de `SET_DEFORM_LEVEL` (ADR-237).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetDeformLevel {
    /// L'assembly.
    pub handle: Handle,
    /// De 0 (`Q-0`) à 4 (`Q-4`), ou [`SetDeformLevel::SESSION`].
    pub level: u32,
}

impl SetDeformLevel {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 12;
    /// Rend l'assembly au niveau de la session, celui d'`axion_set_quality`.
    pub const SESSION: u32 = u32::MAX;
}

/// Payload de `OBSERVE_DEFORM` (ADR-237) : quand la place manque, le champ vu il y a le plus longtemps cède le premier, et à
/// égalité le plus lointain.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ObserveDeform {
    /// L'assembly.
    pub handle: Handle,
    /// Distance à l'observateur le plus proche, en mètres.
    pub distance: f32,
}

impl ObserveDeform {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 12;
}

/// Payload de `REFIT_COLLIDERS` (ADR-238) : les colliders de la part se refont au plus tôt, dans le budget, dès que leur
/// champ a bougé, même sous le seuil. Une part qui change d'étape ou une déchirure l'envoient (14.9).
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RefitColliders {
    /// L'assembly.
    pub handle: Handle,
    /// La part ; [`RefitColliders::ALL`], toutes.
    pub part: u16,
    /// L'étape de dommage de la part ([`super::damage::part_stage`]), chez un client qui la tient du serveur (R-1275) ; `0` sans.
    pub stage: u8,
    /// Voir [`refit_flags`].
    pub flags: u8,
}

/// Drapeaux de [`RefitColliders`].
pub mod refit_flags {
    /// `stage` est donnée ; sans lui, elle ne change pas.
    pub const STAGED: u8 = 1 << 0;
    /// Le serveur ne déforme rien (`deformation.enabled`, lu chez lui) : un champ à plat laisse la place aux colliders de rechange.
    pub const FLAT: u8 = 1 << 1;
    /// Tous les drapeaux connus.
    pub const ALL: u8 = STAGED | FLAT;
}

impl RefitColliders {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 12;

    /// Toutes les parts.
    pub const ALL: u16 = u16::MAX;
}

/// En-tête de `SET_PHYSICS_MATERIALS` (ADR-149) : la table des matériaux de la session.
///
/// Suivi **dans le même payload** de `count` [`super::physics::PhysicsMaterial`] de
/// [`PhysicsMaterial::BYTES`](super::physics::PhysicsMaterial::BYTES) octets. L'index d'un
/// matériau est son rang ; Java le garde stable pour la session, et le natif résout de
/// nouveau les colliders et tuiles existants à chaque table reçue.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SetPhysicsMaterials {
    /// Nombre de matériaux qui suivent, au plus [`SetPhysicsMaterials::MAX_COUNT`].
    pub count: u32,
    /// Réservé, à zéro.
    pub _reserved: u32,
}

impl SetPhysicsMaterials {
    /// Taille de l'en-tête sur la frontière, en octets (hors matériaux).
    pub const BYTES: usize = 8;
    /// Matériaux au plus : un index tient dans un `u16`, et `0xFFFF` dit « aucun ».
    pub const MAX_COUNT: u32 = 0xFFFF;
}

/// Une entité vanilla vue par la physique pour un tick (R-614, ADR-123 §5) : le natif en
/// fait un corps cinématique temporaire, à la vitesse de l'entité.
#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EntityProxyDesc {
    /// Centre de l'AABB de l'entité, monde, en blocs.
    pub center: [f64; 3],
    /// Demi-dimensions de l'AABB, en blocs.
    pub half_extents: [f32; 3],
    /// Vitesse de l'entité, en m/s.
    pub velocity: [f32; 3],
    /// Identifiant réseau de l'entité.
    pub entity: u32,
    /// Forme, voir [`entity_proxy_shape`].
    pub shape: u8,
    /// Réservé, à zéro.
    pub _pad: u8,
    /// Masse du proxy en hectogrammes (dixièmes de kilogramme) ; `0` : masse infinie, un corps cinématique (ADR-178 D6).
    pub mass_hg: u16,
}

impl EntityProxyDesc {
    /// Taille sur la frontière, en octets.
    pub const BYTES: usize = 56;
}

#[cfg(test)]
mod tests {
    use super::*;
    use core::mem::{align_of, offset_of, size_of};

    #[test]
    fn dm_command_headers_disposition_figee() {
        assert_eq!(size_of::<CommandStreamHeader>(), CommandStreamHeader::BYTES);
        assert_eq!(size_of::<SimCommandHeader>(), SimCommandHeader::BYTES);
        assert_eq!(offset_of!(SimCommandHeader, opcode), 0);
        assert_eq!(offset_of!(SimCommandHeader, payload_len), 4);
    }

    #[test]
    fn dm_command_payloads_disposition_figee() {
        assert_eq!(size_of::<RemoveAssembly>(), RemoveAssembly::BYTES);

        assert_eq!(size_of::<SetAssemblyPose>(), SetAssemblyPose::BYTES);
        assert_eq!(offset_of!(SetAssemblyPose, handle), 0);
        assert_eq!(offset_of!(SetAssemblyPose, count), 8);
        assert_eq!(size_of::<AssemblyBodyPose>(), AssemblyBodyPose::BYTES);
        assert_eq!(align_of::<AssemblyBodyPose>(), 8);
        assert_eq!(offset_of!(AssemblyBodyPose, node), 0);
        assert_eq!(offset_of!(AssemblyBodyPose, transform), 8);

        assert_eq!(size_of::<SetKinematic>(), SetKinematic::BYTES);
        assert_eq!(align_of::<SetKinematic>(), 8);
        assert_eq!(offset_of!(SetKinematic, handle), 0);
        assert_eq!(offset_of!(SetKinematic, transform), 8);
        assert_eq!(offset_of!(SetKinematic, body), 48);

        assert_eq!(size_of::<ApplyForce>(), ApplyForce::BYTES);
        assert_eq!(align_of::<ApplyForce>(), 4);
        assert_eq!(offset_of!(ApplyForce, handle), 0);
        assert_eq!(offset_of!(ApplyForce, vector), 8);
        assert_eq!(offset_of!(ApplyForce, point), 20);
        assert_eq!(offset_of!(ApplyForce, at_point), 32);
        assert_eq!(offset_of!(ApplyForce, body), 36);

        assert_eq!(size_of::<SetDimensionEnv>(), SetDimensionEnv::BYTES);
        assert_eq!(align_of::<SetDimensionEnv>(), 8);
        assert_eq!(offset_of!(SetDimensionEnv, dimension), 0);
        assert_eq!(offset_of!(SetDimensionEnv, gravity), 8);
        assert_eq!(offset_of!(SetDimensionEnv, wind), 20);
        assert_eq!(offset_of!(SetDimensionEnv, fluid_surface), 32);
        assert_eq!(offset_of!(SetDimensionEnv, fluid_density), 36);
        assert_eq!(offset_of!(SetDimensionEnv, flags), 40);
        assert_eq!(offset_of!(SetDimensionEnv, air_density), 44);
        assert_eq!(offset_of!(SetDimensionEnv, air_reference_y), 48);
        assert_eq!(offset_of!(SetDimensionEnv, air_scale_height), 52);
        assert_eq!(offset_of!(SetDimensionEnv, air_temperature), 56);
        assert_eq!(offset_of!(SetDimensionEnv, gust_amplitude), 60);
        assert_eq!(offset_of!(SetDimensionEnv, gust_length), 64);
        assert_eq!(offset_of!(SetDimensionEnv, gust_period), 68);
        assert_eq!(offset_of!(SetDimensionEnv, gust_vertical), 72);
        assert_eq!(offset_of!(SetDimensionEnv, gust_seed), 76);

        // ADR-214 D2 : SET_ENV_CLOCK, 16 octets.
        assert_eq!(opcode::SET_ENV_CLOCK, 41);
        assert_eq!(size_of::<SetEnvClock>(), SetEnvClock::BYTES);
        assert_eq!(align_of::<SetEnvClock>(), 8);
        assert_eq!(offset_of!(SetEnvClock, tick), 8);

        // ADR-218 D2 : les voies du monde et la pose des bogies.
        assert_eq!(opcode::SET_RAIL_TRACK, 47);
        assert_eq!(opcode::REMOVE_RAIL_TRACK, 48);
        assert_eq!(opcode::PLACE_ON_RAIL, 49);
        assert_eq!(opcode::DERAIL, 50);
        assert_eq!(size_of::<SetRailTrack>(), SetRailTrack::BYTES);
        assert_eq!(offset_of!(SetRailTrack, id), 8);
        assert_eq!(offset_of!(SetRailTrack, count), 12);
        assert_eq!(offset_of!(SetRailTrack, flags), 14);
        assert_eq!(size_of::<RailTrackEnd>(), RailTrackEnd::BYTES);
        assert_eq!(align_of::<RailTrackEnd>(), 8);
        assert_eq!(offset_of!(RailTrackEnd, tangent), 24);
        assert_eq!(offset_of!(RailTrackEnd, up), 36);
        assert_eq!(offset_of!(RailTrackEnd, kind), 48);
        assert_eq!(size_of::<RemoveRailTrack>(), RemoveRailTrack::BYTES);
        // ADR-218 tranche 3 : les voies des modèles, leurs sections et leurs commandes.
        assert_eq!(size_of::<RailTrackExtra>(), RailTrackExtra::BYTES);
        assert_eq!(offset_of!(RailTrackExtra, body), 8);
        assert_eq!(offset_of!(RailTrackExtra, section_count), 10);
        assert_eq!(size_of::<RailSectionDesc>(), RailSectionDesc::BYTES);
        assert_eq!(offset_of!(RailSectionDesc, kind), 4);
        assert_eq!(offset_of!(RailSectionDesc, speed), 8);
        assert_eq!(offset_of!(RailSectionDesc, force), 12);
        assert_eq!(size_of::<RailTrackControls>(), RailTrackControls::BYTES);
        assert_eq!(offset_of!(RailTrackControls, next_start), 4);
        assert_eq!(offset_of!(RailTrackControls, next_end), 8);
        assert_eq!(size_of::<PlaceOnRail>(), PlaceOnRail::BYTES);
        assert_eq!(size_of::<Derail>(), Derail::BYTES);
        // ADR-218 D6, tranche 8 : l'inverseur de la traction, repris d'un état sauvegardé.
        assert_eq!(opcode::SET_RAIL_REVERSE, 115);
        assert_eq!(size_of::<SetRailReverse>(), SetRailReverse::BYTES);
        assert_eq!(offset_of!(SetRailReverse, reverse), 8);

        // ADR-214 D3 : SET_ENV_ZONES, 16 octets d'en-tête et 128 par zone.
        assert_eq!(opcode::SET_ENV_ZONES, 42);
        assert_eq!(size_of::<SetEnvZones>(), SetEnvZones::BYTES);
        assert_eq!(size_of::<EnvZoneDesc>(), EnvZoneDesc::BYTES);
        assert_eq!(align_of::<EnvZoneDesc>(), 8);
        assert_eq!(offset_of!(EnvZoneDesc, fade), 12);
        assert_eq!(offset_of!(EnvZoneDesc, a), 16);
        assert_eq!(offset_of!(EnvZoneDesc, b), 40);
        assert_eq!(offset_of!(EnvZoneDesc, wind), 64);
        assert_eq!(offset_of!(EnvZoneDesc, gravity), 76);
        assert_eq!(offset_of!(EnvZoneDesc, air_density), 88);
        assert_eq!(offset_of!(EnvZoneDesc, air_temperature), 92);
        assert_eq!(offset_of!(EnvZoneDesc, grip), 96);
        assert_eq!(offset_of!(EnvZoneDesc, gusts), 100);
        assert_eq!(offset_of!(EnvZoneDesc, gust_seed), 116);

        // ADR-207 D5 : SET_DISTANCE_SCALE, 24 octets.
        assert_eq!(opcode::SET_DISTANCE_SCALE, 37);
        assert_eq!(size_of::<SetDistanceScale>(), SetDistanceScale::BYTES);
        assert_eq!(align_of::<SetDistanceScale>(), 8);
        assert_eq!(offset_of!(SetDistanceScale, dimension), 0);
        assert_eq!(offset_of!(SetDistanceScale, scale), 8);
        assert_eq!(offset_of!(SetDistanceScale, near), 12);
        assert_eq!(offset_of!(SetDistanceScale, far), 16);
        assert_eq!(offset_of!(SetDistanceScale, axes), 20);

        // A181 : SET_ASSEMBLY_DISTANCE_SCALE, 24 octets.
        assert_eq!(opcode::SET_ASSEMBLY_DISTANCE_SCALE, 72);
        assert_eq!(
            size_of::<SetAssemblyDistanceScale>(),
            SetAssemblyDistanceScale::BYTES
        );
        assert_eq!(offset_of!(SetAssemblyDistanceScale, scale), 8);
        assert_eq!(offset_of!(SetAssemblyDistanceScale, near), 12);
        assert_eq!(offset_of!(SetAssemblyDistanceScale, far), 16);
        assert_eq!(offset_of!(SetAssemblyDistanceScale, flags), 20);
        assert_eq!(assembly_distance_scale_flags::ALL_AXES, 1);
        assert_eq!(assembly_distance_scale_flags::CLEAR, 2);
        // ADR-207 D5, A178 : SET_TERRAIN_COLUMNS, en-tête de 16 octets, entrées de 16.
        assert_eq!(opcode::SET_TERRAIN_COLUMNS, 71);
        assert_eq!(size_of::<SetTerrainColumns>(), SetTerrainColumns::BYTES);
        assert_eq!(align_of::<SetTerrainColumns>(), 8);
        assert_eq!(offset_of!(SetTerrainColumns, dimension), 0);
        assert_eq!(offset_of!(SetTerrainColumns, count), 8);
        assert_eq!(offset_of!(SetTerrainColumns, flags), 10);
        assert_eq!(offset_of!(SetTerrainColumns, reserved), 12);
        assert_eq!(size_of::<TerrainColumnEntry>(), TerrainColumnEntry::BYTES);
        assert_eq!(align_of::<TerrainColumnEntry>(), 4);
        assert_eq!(offset_of!(TerrainColumnEntry, chunk_x), 0);
        assert_eq!(offset_of!(TerrainColumnEntry, chunk_z), 4);
        assert_eq!(offset_of!(TerrainColumnEntry, bottom), 8);
        assert_eq!(offset_of!(TerrainColumnEntry, top), 12);

        assert_eq!(size_of::<CreateAssembly>(), CreateAssembly::BYTES);
        assert_eq!(align_of::<CreateAssembly>(), 8);
        assert_eq!(offset_of!(CreateAssembly, handle), 0);
        assert_eq!(offset_of!(CreateAssembly, dimension), 8);
        assert_eq!(offset_of!(CreateAssembly, spawn), 16);
        assert_eq!(offset_of!(CreateAssembly, definition), 56);
        assert_eq!(offset_of!(CreateAssembly, flags), 64);
        assert_eq!(offset_of!(CreateAssembly, _pad), 65);
        // ADR-153 D3 : l'état restauré suit l'en-tête, aligné sur 8.
        assert_eq!(CreateAssembly::RESTORED_OFFSET % 8, 0);
        assert_eq!(AssemblyBodyEntry::WIRE_BYTES, BodyDesc::WIRE_BYTES + 8);
    }

    fn en_tete() -> CreateAssembly {
        CreateAssembly {
            handle: Handle::new(7, 1),
            dimension: 3,
            spawn: WorldTransform {
                position: [1.0, 2.0, 3.0],
                rotation: [0.0, 0.0, 0.0, 1.0],
            },
            definition: 0x0123_4567_89AB_CDEF,
            flags: create_assembly_flags::ASLEEP,
            _pad: [0; 7],
        }
    }

    #[test]
    fn create_assembly_porte_l_empreinte_puis_l_etat_restaure() {
        // ADR-156 D4 : l'en-tête et son empreinte, puis, s'il y en a un, l'état restauré.
        let seul = create_assembly_payload(&en_tete(), None);
        assert_eq!(seul.len(), CreateAssembly::BYTES);
        assert_eq!(CreateAssembly::read_le(&seul), Some(en_tete()));

        let corps = RestoredBody {
            position: [1.0, 2.0, 3.0],
            rotation: [0.0, 0.0, 0.0, 1.0],
            lin_vel: [0.0; 3],
            ang_vel: [0.0; 3],
        };
        let joint = RestoredJoint {
            flags: restored_joint_flags::BROKEN,
            misalignment: 0.0,
        };
        let restaure = create_assembly_payload(&en_tete(), Some((&[corps, corps], &[joint])));
        assert_eq!(
            restaure.len(),
            CreateAssembly::BYTES + 2 * RestoredBody::BYTES + RestoredJoint::BYTES
        );
        let relu = CreateAssembly::read_le(&restaure).expect("en-tête");
        assert_eq!(
            relu.flags,
            create_assembly_flags::ASLEEP | create_assembly_flags::RESTORED
        );
        assert_eq!(
            RestoredBody::read_le(&restaure[CreateAssembly::RESTORED_OFFSET..]),
            Some(corps)
        );
    }

    #[test]
    fn adr198_le_moteur_tournant_se_lit_dans_l_en_tete() {
        let mut tete = en_tete();
        tete.flags |= create_assembly_flags::ENGINE_RUNNING;
        let octets = create_assembly_payload(&tete, None);
        assert_eq!(octets[64], (1 << 2) | (1 << 5), "le bit 5");
        assert_eq!(CreateAssembly::read_le(&octets), Some(tete));
    }

    #[test]
    fn un_drapeau_inconnu_fait_refuser_l_en_tete() {
        // Les bits de l'autocollision et de la section ANIM d'avant ADR-156 sont refusés.
        for bit in [1u8 << 0, 1 << 3, 1 << 7] {
            let mut octets = create_assembly_payload(&en_tete(), None);
            octets[64] |= bit;
            assert_eq!(CreateAssembly::read_le(&octets), None, "{bit:#b}");
        }
        assert_eq!(
            CreateAssembly::read_le(&[0; CreateAssembly::BYTES - 1]),
            None
        );
    }

    #[test]
    fn dm_world_tile_payloads_disposition_figee() {
        // ADR-117 : dispositions figées des opcodes de tuiles du monde (6–10).
        assert_eq!(size_of::<SetWorldCollision>(), SetWorldCollision::BYTES);
        assert_eq!(align_of::<SetWorldCollision>(), 8);
        assert_eq!(offset_of!(SetWorldCollision, dimension), 0);
        assert_eq!(offset_of!(SetWorldCollision, section), 8);
        assert_eq!(offset_of!(SetWorldCollision, box_count), 20);
        assert_eq!(offset_of!(SetWorldCollision, material), 24);
        assert_eq!(offset_of!(SetWorldCollision, palette_count), 26);
        assert_eq!(offset_of!(SetWorldCollision, _reserved), 28);

        assert_eq!(size_of::<SetWorldHeightfield>(), SetWorldHeightfield::BYTES);
        assert_eq!(align_of::<SetWorldHeightfield>(), 8);
        assert_eq!(offset_of!(SetWorldHeightfield, dimension), 0);
        assert_eq!(offset_of!(SetWorldHeightfield, section), 8);
        assert_eq!(offset_of!(SetWorldHeightfield, rows), 20);
        assert_eq!(offset_of!(SetWorldHeightfield, cols), 24);
        assert_eq!(offset_of!(SetWorldHeightfield, material), 28);
        assert_eq!(offset_of!(SetWorldHeightfield, palette_count), 30);
        assert_eq!(offset_of!(SetWorldHeightfield, _reserved), 32);
        assert_eq!(offset_of!(SetWorldHeightfield, scale), 36);

        assert_eq!(size_of::<SetWorldFluid>(), SetWorldFluid::BYTES);
        assert_eq!(align_of::<SetWorldFluid>(), 8);
        assert_eq!(offset_of!(SetWorldFluid, dimension), 0);
        assert_eq!(offset_of!(SetWorldFluid, section), 8);
        assert_eq!(offset_of!(SetWorldFluid, box_count), 20);
        assert_eq!(offset_of!(SetWorldFluid, _pad), 24);

        assert_eq!(size_of::<RemoveWorldTile>(), RemoveWorldTile::BYTES);
        assert_eq!(align_of::<RemoveWorldTile>(), 8);
        assert_eq!(offset_of!(RemoveWorldTile, dimension), 0);
        assert_eq!(offset_of!(RemoveWorldTile, section), 8);
    }

    #[test]
    fn dm_table_des_materiaux_disposition_figee() {
        // ADR-149 : opcode 13, en-tête de 8 octets ; le flux est au schéma 4 depuis ADR-156.
        assert_eq!(opcode::SET_PHYSICS_MATERIALS, 13);
        assert_eq!(opcode::JAM_JOINT, 14);
        assert_eq!(opcode::BREAK_JOINT, 15);
        assert_eq!(CommandStreamHeader::CURRENT_SCHEMA, 4);
        assert_eq!(size_of::<SetPhysicsMaterials>(), SetPhysicsMaterials::BYTES);
        assert_eq!(align_of::<SetPhysicsMaterials>(), 4);
        assert_eq!(offset_of!(SetPhysicsMaterials, count), 0);
        assert_eq!(offset_of!(SetPhysicsMaterials, _reserved), 4);
        assert_eq!(SetPhysicsMaterials::MAX_COUNT, u32::from(u16::MAX));
    }

    #[test]
    fn dm_observateurs_et_proxies_disposition_figee() {
        // ADR-123 §2 et §5 : dispositions ratifiées des opcodes 11 et 12.
        assert_eq!(opcode::SET_OBSERVERS, 11);
        assert_eq!(opcode::SET_ENTITY_PROXIES, 12);

        assert_eq!(size_of::<SetObservers>(), SetObservers::BYTES);
        assert_eq!(align_of::<SetObservers>(), 8);
        assert_eq!(offset_of!(SetObservers, dimension), 0);
        assert_eq!(offset_of!(SetObservers, count), 8);
        assert_eq!(size_of::<[f64; 3]>(), SetObservers::POSITION_BYTES);

        assert_eq!(size_of::<SetEntityProxies>(), SetEntityProxies::BYTES);
        assert_eq!(align_of::<SetEntityProxies>(), 8);
        assert_eq!(offset_of!(SetEntityProxies, dimension), 0);
        assert_eq!(offset_of!(SetEntityProxies, count), 8);

        assert_eq!(size_of::<EntityProxyDesc>(), EntityProxyDesc::BYTES);
        assert_eq!(align_of::<EntityProxyDesc>(), 8);
        assert_eq!(offset_of!(EntityProxyDesc, center), 0);
        assert_eq!(offset_of!(EntityProxyDesc, half_extents), 24);
        assert_eq!(offset_of!(EntityProxyDesc, velocity), 36);
        assert_eq!(offset_of!(EntityProxyDesc, entity), 48);
        assert_eq!(offset_of!(EntityProxyDesc, shape), 52);
        assert_eq!(offset_of!(EntityProxyDesc, _pad), 53);
        assert_eq!(offset_of!(EntityProxyDesc, mass_hg), 54);
    }

    #[test]
    fn adr174_capteur_disposition_figee() {
        assert_eq!(opcode::SET_SENSOR, 27);
        assert_eq!(opcode::SET_ENERGY, 28);
        assert_eq!(opcode::SET_WEAR, 29);
        assert_eq!(opcode::SET_WET, 30);
        assert_eq!(opcode::APPLY_TORQUE, 31);
        assert_eq!(opcode::MOVE_ASSEMBLY, 32);
        assert_eq!(opcode::SET_FROZEN, 33);
        assert_eq!(size_of::<SetFrozen>(), SetFrozen::BYTES);
        assert_eq!(offset_of!(SetFrozen, frozen), 8);
        // ADR-211 D6 : SET_SPEED_LIMIT, 16 octets.
        assert_eq!(opcode::SET_SPEED_LIMIT, 39);
        assert_eq!(size_of::<SetSpeedLimit>(), SetSpeedLimit::BYTES);
        assert_eq!(offset_of!(SetSpeedLimit, max_linear), 8);
        // ADR-211 D10 : SET_ASSEMBLY_VELOCITY, 40 octets.
        assert_eq!(opcode::SET_ASSEMBLY_VELOCITY, 40);
        assert_eq!(size_of::<SetAssemblyVelocity>(), SetAssemblyVelocity::BYTES);
        assert_eq!(offset_of!(SetAssemblyVelocity, flags), 8);
        assert_eq!(offset_of!(SetAssemblyVelocity, linear), 12);
        assert_eq!(offset_of!(SetAssemblyVelocity, angular), 24);
        assert_eq!(opcode::SET_PILOTED, 34);
        assert_eq!(opcode::SET_IMPACT_AUTHOR, 137);
        assert_eq!(opcode::SET_PART_HEALTH, 145);
        assert_eq!(opcode::QUEUE_EXPLOSION, 146);
        assert_eq!(opcode::SET_DAMAGE_GATE, 169);
        assert_eq!(opcode::SET_DAMAGE_SCALES, 170);
        assert_eq!(size_of::<SetImpactAuthor>(), SetImpactAuthor::BYTES);
        assert_eq!(offset_of!(SetImpactAuthor, entity), 8);
        assert_eq!(size_of::<SetPiloted>(), SetPiloted::BYTES);
        assert_eq!(offset_of!(SetPiloted, piloted), 8);
        assert_eq!(size_of::<MoveAssembly>(), MoveAssembly::BYTES);
        assert_eq!(offset_of!(MoveAssembly, transform), 8);
        assert_eq!(offset_of!(MoveAssembly, flags), 48);
        assert_eq!(size_of::<SetWet>(), SetWet::BYTES);
        assert_eq!(align_of::<SetWet>(), 4);
        assert_eq!(offset_of!(SetWet, wet), 8);
        assert_eq!(offset_of!(SetWet, _pad), 12);
        assert_eq!(size_of::<SetWear>(), SetWear::BYTES);
        assert_eq!(align_of::<SetWear>(), 4);
        assert_eq!(offset_of!(SetWear, wheel), 8);
        assert_eq!(offset_of!(SetWear, wear), 12);
        assert_eq!(size_of::<SetEnergy>(), SetEnergy::BYTES);
        assert_eq!(align_of::<SetEnergy>(), 4);
        assert_eq!(offset_of!(SetEnergy, stores), 8);
        assert_eq!(size_of::<SetSensor>(), SetSensor::BYTES);
        assert_eq!(align_of::<SetSensor>(), 4);
        assert_eq!(offset_of!(SetSensor, index), 8);
        assert_eq!(offset_of!(SetSensor, body_node), 12);
        assert_eq!(offset_of!(SetSensor, frame), 16);
        assert_eq!(offset_of!(SetSensor, shape), 44);
        assert_eq!(offset_of!(SetSensor, size), 48);
        assert_eq!(sensor_shape::BOX, 0);
        assert_eq!(sensor_shape::SPHERE, 1);
    }

    #[test]
    fn dm_parametres_d_instance_disposition_figee() {
        // ADR-167 D6, ADR-182 D4 : opcode 18, le handle, dix-neuf f32, le nombre de rapports ; les rapports suivent.
        assert_eq!(opcode::SET_PARAMETERS, 18);
        assert_eq!(opcode::SET_WHEEL_TORQUES, 19);
        assert_eq!(size_of::<SetWheelTorques>(), SetWheelTorques::BYTES);
        assert_eq!(align_of::<SetWheelTorques>(), 4);
        assert_eq!(offset_of!(SetWheelTorques, count), 8);
        assert_eq!(size_of::<SetParameters>(), SetParameters::BYTES);
        assert_eq!(align_of::<SetParameters>(), 4);
        assert_eq!(offset_of!(SetParameters, handle), 0);
        assert_eq!(offset_of!(SetParameters, mass), 8);
        assert_eq!(offset_of!(SetParameters, torque), 12);
        assert_eq!(offset_of!(SetParameters, max_rpm), 16);
        assert_eq!(offset_of!(SetParameters, final_drive), 20);
        assert_eq!(offset_of!(SetParameters, shift_time), 24);
        assert_eq!(offset_of!(SetParameters, brake_front), 28);
        assert_eq!(offset_of!(SetParameters, brake_rear), 32);
        assert_eq!(offset_of!(SetParameters, handbrake), 36);
        assert_eq!(offset_of!(SetParameters, grip), 40);
        assert_eq!(offset_of!(SetParameters, stiffness), 44);
        assert_eq!(offset_of!(SetParameters, damping), 48);
        assert_eq!(offset_of!(SetParameters, max_angle), 52);
        assert_eq!(offset_of!(SetParameters, drag), 56);
        assert_eq!(offset_of!(SetParameters, downforce_front), 60);
        assert_eq!(offset_of!(SetParameters, downforce_rear), 64);
        assert_eq!(offset_of!(SetParameters, motor_torque), 68);
        assert_eq!(offset_of!(SetParameters, motor_regen), 84);
        assert_eq!(offset_of!(SetParameters, coupling_ratio), 100);
        assert_eq!(offset_of!(SetParameters, thruster_max_thrust), 164);
        assert_eq!(offset_of!(SetParameters, balance_assist), 228);
        assert_eq!(offset_of!(SetParameters, balance_max_torque), 232);
        assert_eq!(offset_of!(SetParameters, legs_max_force), 236);
        assert_eq!(offset_of!(SetParameters, legs_speed_scale), 240);
        assert_eq!(offset_of!(SetParameters, gear_count), 244);
        assert_eq!(opcode::SET_THRUSTERS, 35);
        assert_eq!(opcode::SET_SURFACES, 59);
        assert_eq!(size_of::<SetSurfaces>(), SetSurfaces::BYTES);
        assert_eq!(offset_of!(SetSurfaces, count), 8);
        assert_eq!(opcode::SET_ENVELOPES, 60);
        assert_eq!(size_of::<SetEnvelopes>(), SetEnvelopes::BYTES);
        assert_eq!(offset_of!(SetEnvelopes, count), 8);
        assert_eq!(size_of::<SetThrusters>(), SetThrusters::BYTES);
        assert_eq!(align_of::<SetThrusters>(), 4);
        assert_eq!(offset_of!(SetThrusters, count), 8);
        assert_eq!(offset_of!(SetThrusters, flags), 10);
    }

    #[test]
    fn dm_surfaces_mobiles_disposition_figee() {
        // ADR-216 D6 : SET_MOVING_SURFACES, opcode 63, en-tête de 12 octets puis une commande f32 par surface.
        assert_eq!(opcode::SET_MOVING_SURFACES, 63);
        assert_eq!(size_of::<SetMovingSurfaces>(), SetMovingSurfaces::BYTES);
        assert_eq!(align_of::<SetMovingSurfaces>(), 4);
        assert_eq!(offset_of!(SetMovingSurfaces, count), 8);
        assert_eq!(offset_of!(SetMovingSurfaces, reserved), 10);
        assert_eq!(MAX_SET_MOVING_SURFACES, 16);
        // ADR-217 D3 : SET_TRACK_TORQUES, opcode 79, en-tête de 12 octets puis un couple f32 par chenille.
        assert_eq!(opcode::SET_TRACK_TORQUES, 79);
        assert_eq!(size_of::<SetTrackTorques>(), SetTrackTorques::BYTES);
        assert_eq!(align_of::<SetTrackTorques>(), 4);
        assert_eq!(offset_of!(SetTrackTorques, count), 8);
        assert_eq!(MAX_SET_TRACK_TORQUES, 8);
    }

    #[test]
    fn dm_charges_portees_disposition_figee() {
        // ADR-217 D7 : SET_LOADS, en-tête de 12 octets puis des entrées de 48.
        assert_eq!(opcode::SET_LOADS, 43);
        assert_eq!(size_of::<SetLoads>(), SetLoads::BYTES);
        assert_eq!(align_of::<SetLoads>(), 4);
        assert_eq!(offset_of!(SetLoads, count), 8);
        assert_eq!(size_of::<LoadEntry>(), LoadEntry::BYTES);
        assert_eq!(align_of::<LoadEntry>(), 4);
        assert_eq!(offset_of!(LoadEntry, reserved), 2);
        assert_eq!(offset_of!(LoadEntry, mass), 4);
        assert_eq!(offset_of!(LoadEntry, center), 8);
        assert_eq!(offset_of!(LoadEntry, rotation), 20);
        assert_eq!(offset_of!(LoadEntry, size), 36);
    }

    #[test]
    fn dm_eau_disposition_figee() {
        // ADR-213 D2 : SET_WATER, en-tête de 28 octets puis des flotteurs de 48.
        assert_eq!(opcode::SET_WATER, 55);
        assert_eq!(size_of::<SetWater>(), SetWater::BYTES);
        assert_eq!(align_of::<SetWater>(), 4);
        assert_eq!(offset_of!(SetWater, count), 8);
        assert_eq!(offset_of!(SetWater, flags), 10);
        assert_eq!(offset_of!(SetWater, drag), 12);
        assert_eq!(offset_of!(SetWater, damping), 24);
        assert_eq!(size_of::<FloatEntry>(), FloatEntry::BYTES);
        assert_eq!(align_of::<FloatEntry>(), 4);
        assert_eq!(offset_of!(FloatEntry, volume), 4);
        assert_eq!(offset_of!(FloatEntry, center), 8);
        assert_eq!(offset_of!(FloatEntry, rotation), 20);
        assert_eq!(offset_of!(FloatEntry, size), 36);
    }

    #[test]
    fn dm_helices_disposition_figee() {
        // ADR-213 D4 : SET_PROPELLERS, en-tête de 12 octets puis des entrées de 20.
        assert_eq!(opcode::SET_PROPELLERS, 56);
        assert_eq!(size_of::<SetPropellers>(), SetPropellers::BYTES);
        assert_eq!(offset_of!(SetPropellers, count), 8);
        assert_eq!(size_of::<PropellerEntry>(), PropellerEntry::BYTES);
        assert_eq!(align_of::<PropellerEntry>(), 4);
        assert_eq!(offset_of!(PropellerEntry, medium), 2);
        assert_eq!(offset_of!(PropellerEntry, diameter), 4);
        assert_eq!(offset_of!(PropellerEntry, advance_speed), 8);
        assert_eq!(offset_of!(PropellerEntry, reaction_torque), 12);
        assert_eq!(offset_of!(PropellerEntry, inertia), 16);
    }

    #[test]
    fn dm_poussee_vectorielle_disposition_figee() {
        // ADR-213 D5 : SET_GIMBALS, en-tête de 12 octets puis des entrées de 24.
        assert_eq!(opcode::SET_GIMBALS, 97);
        assert_eq!(size_of::<SetGimbals>(), SetGimbals::BYTES);
        assert_eq!(offset_of!(SetGimbals, count), 8);
        assert_eq!(size_of::<GimbalEntry>(), GimbalEntry::BYTES);
        assert_eq!(align_of::<GimbalEntry>(), 4);
        assert_eq!(offset_of!(GimbalEntry, input), 2);
        assert_eq!(offset_of!(GimbalEntry, axis), 4);
        assert_eq!(offset_of!(GimbalEntry, gain), 16);
        assert_eq!(offset_of!(GimbalEntry, max_angle), 20);
    }

    #[test]
    fn dm_escamotage_disposition_figee() {
        // CAP-100 : en-têtes de 12 octets, puis 48 octets par roue escamotable, et 8 par roue.
        assert_eq!(opcode::SET_WHEEL_RETRACTS, 134);
        assert_eq!(size_of::<SetWheelRetracts>(), SetWheelRetracts::BYTES);
        assert_eq!(offset_of!(SetWheelRetracts, count), 8);
        assert_eq!(size_of::<WheelRetractEntry>(), WheelRetractEntry::BYTES);
        assert_eq!(align_of::<WheelRetractEntry>(), 4);
        assert_eq!(offset_of!(WheelRetractEntry, flags), 2);
        assert_eq!(offset_of!(WheelRetractEntry, pivot), 4);
        assert_eq!(offset_of!(WheelRetractEntry, axis), 16);
        assert_eq!(offset_of!(WheelRetractEntry, angle), 28);
        assert_eq!(offset_of!(WheelRetractEntry, offset), 32);
        assert_eq!(offset_of!(WheelRetractEntry, time), 44);
        assert_eq!(opcode::SET_RETRACTIONS, 135);
        assert_eq!(size_of::<SetRetractions>(), SetRetractions::BYTES);
        assert_eq!(offset_of!(SetRetractions, count), 8);
        assert_eq!(SetRetractions::ENTRY_BYTES, 8);
    }

    #[test]
    fn dm_rotors_disposition_figee() {
        // ADR-214 D5 : SET_ROTORS, en-tête de 12 octets puis des entrées de 128.
        assert_eq!(opcode::SET_ROTORS, 73);
        assert_eq!(size_of::<SetRotors>(), SetRotors::BYTES);
        assert_eq!(offset_of!(SetRotors, count), 8);
        assert_eq!(size_of::<RotorEntry>(), RotorEntry::BYTES);
        assert_eq!(align_of::<RotorEntry>(), 4);
        assert_eq!(offset_of!(RotorEntry, ground_count), 2);
        assert_eq!(offset_of!(RotorEntry, inlet_count), 3);
        assert_eq!(offset_of!(RotorEntry, flags), 4);
        assert_eq!(offset_of!(RotorEntry, tilt_slope), 8);
        assert_eq!(offset_of!(RotorEntry, autorotation), 12);
        assert_eq!(offset_of!(RotorEntry, pitch_gain), 16);
        assert_eq!(offset_of!(RotorEntry, roll_gain), 20);
        assert_eq!(offset_of!(RotorEntry, pitch_command), 24);
        assert_eq!(offset_of!(RotorEntry, roll_command), 28);
        assert_eq!(offset_of!(RotorEntry, ground), 32);
        assert_eq!(offset_of!(RotorEntry, inlet), 80);
    }

    #[test]
    fn dm_consignes_des_joints_disposition_figee() {
        // ADR-216 D3 : SET_JOINT_MOTORS, en-tête de 12 octets puis des consignes de 20.
        assert_eq!(opcode::SET_JOINT_MOTORS, 38);
        assert_eq!(size_of::<SetJointMotors>(), SetJointMotors::BYTES);
        assert_eq!(align_of::<SetJointMotors>(), 4);
        assert_eq!(offset_of!(SetJointMotors, count), 8);
        assert_eq!(size_of::<JointMotorOrder>(), JointMotorOrder::BYTES);
        assert_eq!(align_of::<JointMotorOrder>(), 4);
        assert_eq!(offset_of!(JointMotorOrder, flags), 2);
        assert_eq!(offset_of!(JointMotorOrder, target), 4);
        assert_eq!(offset_of!(JointMotorOrder, speed), 8);
        assert_eq!(offset_of!(JointMotorOrder, max_force), 12);
        assert_eq!(offset_of!(JointMotorOrder, position), 16);
    }

    #[test]
    fn dm_forces_des_corps_disposition_figee() {
        // ADR-204 D7 : SET_BODY_FORCES, en-tête de 16 octets puis des entrées de 40.
        assert_eq!(opcode::SET_BODY_FORCES, 36);
        assert_eq!(size_of::<SetBodyForces>(), SetBodyForces::BYTES);
        assert_eq!(align_of::<SetBodyForces>(), 4);
        assert_eq!(offset_of!(SetBodyForces, count), 8);
        assert_eq!(size_of::<BodyForce>(), BodyForce::BYTES);
        assert_eq!(align_of::<BodyForce>(), 4);
        assert_eq!(offset_of!(BodyForce, body), 0);
        assert_eq!(offset_of!(BodyForce, frame), 2);
        assert_eq!(offset_of!(BodyForce, flags), 3);
        assert_eq!(offset_of!(BodyForce, force), 4);
        assert_eq!(offset_of!(BodyForce, point), 16);
        assert_eq!(offset_of!(BodyForce, torque), 28);
        assert_eq!(ROOT_BODY, u16::MAX);
        assert_eq!(MAX_BODY_FORCES, 64);
    }

    #[test]
    fn adr219_set_leg_command_disposition_figee() {
        assert_eq!(opcode::SET_LEG_COMMAND, 91);
        assert_eq!(size_of::<SetLegCommand>(), SetLegCommand::BYTES);
        assert_eq!(align_of::<SetLegCommand>(), 4);
        assert_eq!(offset_of!(SetLegCommand, strafe), 8);
        assert_eq!(offset_of!(SetLegCommand, height), 12);
        assert_eq!(offset_of!(SetLegCommand, forward), 16);
        assert_eq!(offset_of!(SetLegCommand, turn), 20);
        assert_eq!(offset_of!(SetLegCommand, gait), 24);
        assert_eq!(offset_of!(SetLegCommand, count), 26);
        assert_eq!(offset_of!(SetLegCommand, flags), 28);
        assert_eq!(size_of::<LegFootOrder>(), LegFootOrder::BYTES);
        assert_eq!(offset_of!(LegFootOrder, point), 8);
        assert_eq!(align_of::<LegFootOrder>(), 8);
        assert_eq!(leg_foot_flags::ALL, 1);
        assert_eq!(MAX_LEG_FOOT_ORDERS, 32);
    }

    #[test]
    fn adr219_resume_legs_disposition_figee() {
        assert_eq!(opcode::RESUME_LEGS, 133);
        assert_eq!(size_of::<ResumeLegs>(), ResumeLegs::BYTES);
        assert_eq!(offset_of!(ResumeLegs, length), 8);
    }

    #[test]
    fn t1397_les_commandes_de_deformation_ont_une_disposition_figee() {
        assert_eq!(opcode::SET_DEFORM_REGIONS, 153);
        assert_eq!(opcode::SET_DEFORM_LEVEL, 154);
        assert_eq!(opcode::OBSERVE_DEFORM, 155);
        assert_eq!(opcode::REFIT_COLLIDERS, 161);
        assert_eq!(size_of::<SetDeformRegions>(), SetDeformRegions::BYTES);
        assert_eq!(offset_of!(SetDeformRegions, region_count), 8);
        assert_eq!(offset_of!(SetDeformRegions, sample_count), 12);
        assert_eq!(offset_of!(SetDeformRegions, anchor_bytes), 16);
        assert_eq!(offset_of!(SetDeformRegions, flags), 20);
        assert_eq!(size_of::<DeformSample>(), DeformSample::BYTES);
        assert_eq!(offset_of!(DeformSample, position), 8);
        assert_eq!(size_of::<SetDeformLevel>(), SetDeformLevel::BYTES);
        assert_eq!(size_of::<ObserveDeform>(), ObserveDeform::BYTES);
        assert_eq!(offset_of!(ObserveDeform, distance), 8);
        assert_eq!(size_of::<RefitColliders>(), RefitColliders::BYTES);
        assert_eq!(offset_of!(RefitColliders, part), 8);
        assert_eq!(size_of::<crate::dm::integrity::DeformRegionDesc>(), 88);
    }

    #[test]
    fn dm_commandes_de_joint_disposition_figee() {
        // ADR-151 D7 : JAM_JOINT sur 16 octets, BREAK_JOINT sur 12.
        assert_eq!(size_of::<JamJoint>(), JamJoint::BYTES);
        assert_eq!(offset_of!(JamJoint, handle), 0);
        assert_eq!(offset_of!(JamJoint, joint), 8);
        assert_eq!(offset_of!(JamJoint, misalignment), 12);
        assert_eq!(size_of::<BreakJoint>(), BreakJoint::BYTES);
        assert_eq!(offset_of!(BreakJoint, joint), 8);
    }

    #[test]
    fn dm_entree_de_vehicule_disposition_figee() {
        // ADR-159, tranche 3 : opcode 17, le handle, l'entrée de 12.8, les drapeaux.
        assert_eq!(opcode::SET_VEHICLE_INPUT, 17);
        assert_eq!(size_of::<SetVehicleInput>(), SetVehicleInput::BYTES);
        assert_eq!(align_of::<SetVehicleInput>(), 4);
        assert_eq!(offset_of!(SetVehicleInput, handle), 0);
        assert_eq!(offset_of!(SetVehicleInput, input), 8);
        // ADR-208 D3 : l'entrée de 36 octets, tangage, roulis, lacet et seize commandes.
        assert_eq!(SetVehicleInput::BYTES, 48);
        assert_eq!(offset_of!(SetVehicleInput, flags), 44);
    }

    #[test]
    fn dm_commande_d_animation_disposition_figee() {
        // ADR-155 : ANIMATE_ASSEMBLY sur 48 octets, la commande après le handle.
        assert_eq!(size_of::<AnimateAssembly>(), AnimateAssembly::BYTES);
        assert_eq!(offset_of!(AnimateAssembly, command), 8);
    }
}
