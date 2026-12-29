//! Lecture du flux de commandes `SimIn` (IF-03, ADR-114) et application au
//! [`SimDriver`].
//!
//! `ax-physics` interdit `unsafe` : le flux est lu **champ à champ** en
//! little-endian, jamais par transtypage en place. C'est la couche FFI qui, elle,
//! lit les structures DM en place ; ici on décode, on valide, on applique.

use crate::body::ContactMaterial;
use crate::distance_scale::{DistanceScale, ScaleAxes};
use crate::forces::{AirEnvironment, FluidEnvironment, Gusts};
use crate::joint::{JointOrder, MAX_COUPLINGS};
use crate::proxies::{EntityProxy, ProxyShape};
use crate::scheduler::SimMode;
use crate::sim::SimDriver;
use crate::terrain::TerrainColumn;
use crate::world::{BodyFloat, BodyLoad};
use crate::zones::{EnvironmentZone, ZoneOp, ZoneShape};
use ax_math::{DVec3, Quat, Vec3};
use ax_model::dm::attachments::{
    Attach, AttachmentFeed, Detach, SetAttachmentFeeds, SetAttachmentLength,
};
use ax_model::dm::commands::{
    assembly_distance_scale_flags, assembly_velocity_flags, body_force_flags, body_force_frame,
    dimension_env_flags, distance_scale_axes, entity_proxy_shape, env_zone_mask, env_zone_shape,
    joint_motor_flags, leg_command_flags, leg_foot_flags, move_flags, opcode, rail_track_flags,
    set_thrusters_flags, set_water_flags, sim_mode, terrain_columns_flags, vehicle_input_flags,
    wheel_retract_flags, ApplyForce, AssemblyBodyPose, BodyForce, BreakJoint, CommandStreamHeader,
    Derail, EntityProxyDesc, EnvZoneDesc, FloatEntry, GimbalEntry, JamJoint, JointMotorOrder,
    LegFootOrder, LoadEntry, MoveAssembly, PlaceOnRail, PropellerEntry, RailSectionDesc,
    RailTrackControls, RailTrackEnd, RailTrackExtra, RemoveAssembly, RemoveRailTrack,
    RemoveWorldTile, ResumeLegs, RotorEntry, SetAssemblyDistanceScale, SetAssemblyPose,
    SetAssemblyState, SetAssemblyVelocity, SetBodyForces, SetDimensionEnv, SetDistanceScale,
    SetEnergy, SetEntityProxies, SetEnvClock, SetEnvZones, SetEnvelopes, SetFrozen, SetGimbals,
    SetImpactAuthor, SetJointMotors, SetKinematic, SetLegCommand, SetLoads, SetMovingSurfaces,
    SetObservers, SetPairExclusion, SetParameters, SetPhysicsMaterials, SetPiloted, SetPropellers,
    SetRailReverse, SetRailTrack, SetRetractions, SetRotors, SetSensor, SetSimMode, SetSpeedLimit,
    SetStateExport, SetSurfaces, SetTemperatures, SetTerrainColumns, SetThrusters, SetTrackTorques,
    SetVehicleInput, SetWater, SetWear, SetWet, SetWheelRetracts, SetWheelTorques,
    SetWorldCollision, SetWorldFluid, SetWorldHeightfield, SimCommandHeader, TerrainColumnEntry,
    WheelRetractEntry, MAX_BODY_FORCES, MAX_FLOAT_ENTRIES, MAX_JOINT_MOTOR_ORDERS,
    MAX_LEG_FOOT_ORDERS, MAX_LOAD_ENTRIES, MAX_SET_MOVING_SURFACES, MAX_SET_TRACK_TORQUES,
    MAX_TERRAIN_CHUNK, MAX_TERRAIN_COLUMNS, MAX_TERRAIN_HEIGHT, MAX_TILE_PALETTE, NO_RAIL_TRACK,
};
use ax_model::dm::damage::{
    set_part_health_flags, QueueExplosion, SetDamageGate, SetDamageScales, SetPartHealth,
};
use ax_model::dm::handle::Handle;
use ax_model::dm::physics::PhysicsMaterial;
use ax_model::dm::vehicle::VehicleInput;
use ax_model::dm::vehicle::{MAX_ENVELOPES, MAX_FOILS, MAX_THERMALS, MAX_THRUSTERS, MAX_WHEELS};
use ax_vehicle::tuning::Tuning;

/// Plafond de boîtes d'une tuile (collision ou fluide), donnée hostile bornée avant
/// allocation (R-901, ADR-117). C'est le seuil de R-641 : au-delà, la collision passe en
/// champ de hauteurs, jamais en boîtes.
const MAX_WORLD_TILE_BOXES: u32 = 4096;
/// Plafond des dimensions d'un champ de hauteurs de tuile (R-901, ADR-117) : au plus
/// `MAX_WORLD_HEIGHTFIELD_DIM²` hauteurs, borne large pour une section 16³.
const MAX_WORLD_HEIGHTFIELD_DIM: u32 = 64;
/// Plafond d'observateurs d'une dimension pour un tick (ADR-123 §2) : une limite de
/// validation, donnée hostile bornée avant allocation (R-901), pas une disposition.
const MAX_OBSERVERS: u32 = 1024;
/// Plafond de proxies d'entités d'une dimension pour un tick (ADR-123 §5) : limite de
/// validation, donnée hostile bornée avant allocation (R-901).
const MAX_ENTITY_PROXIES: u32 = 4096;

/// Bilan de l'application d'un flux de commandes.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct CommandOutcome {
    /// Commandes appliquées.
    pub applied: u32,
    /// Opcodes connus mais pas encore pris en charge (CREATE_ASSEMBLY — C-32 ;
    /// APPLY_FORCE — à intégrer à la boucle de forces).
    pub deferred: u32,
    /// Opcodes inconnus, ignorés (compatibilité avant).
    pub ignored: u32,
    /// Entrées de véhicule dont une valeur non finie a été ramenée à zéro, consignes de moteur et charges refusées
    /// (R-1110).
    pub sanitized: u32,
}

/// Ce qui empêche de lire le flux (donnée externe fautive, interdiction 3.13).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CommandError {
    /// Le flux se termine au milieu d'un en-tête ou d'un payload.
    Truncated,
    /// Version de protocole inconnue.
    UnsupportedSchema,
    /// `payload_len` ne correspond pas à la taille attendue de l'opcode connu.
    BadPayloadLength,
    /// Un champ porte une valeur hors de son domaine — une forme de proxy inconnue.
    InvalidField,
}

/// Lit `command_count` commandes du flux `bytes` et les applique au pilote.
///
/// # Errors
/// [`CommandError`] si le flux est tronqué, d'une version inconnue, ou porte un
/// payload de mauvaise taille pour un opcode connu.
pub fn apply_command_stream(
    driver: &mut SimDriver,
    bytes: &[u8],
    command_count: u32,
) -> Result<CommandOutcome, CommandError> {
    let mut outcome = CommandOutcome::default();
    for_each_command(bytes, command_count, |op, payload| {
        apply_one(driver, op, payload, &mut outcome)
    })?;
    Ok(outcome)
}

/// Extrait les payloads des commandes `CREATE_ASSEMBLY` d'un flux, pour la
/// frontière (ax-ffi) — seule à savoir décoder les colliders (dépendance
/// ax-asset). Le reste du flux est ensuite appliqué par [`apply_command_stream`],
/// qui reporte `CREATE_ASSEMBLY`.
///
/// Les payloads sont **copiés** (possédés) : une signature de fermeture à
/// lifetime universel ne peut pas rendre de tranches empruntées au flux.
///
/// # Errors
/// [`CommandError::Truncated`] / [`CommandError::UnsupportedSchema`] comme
/// [`apply_command_stream`].
pub fn create_assembly_payloads(
    bytes: &[u8],
    command_count: u32,
) -> Result<Vec<Vec<u8>>, CommandError> {
    payloads_of(bytes, command_count, opcode::CREATE_ASSEMBLY)
}

/// Les payloads des commandes d'un opcode, dans l'ordre du flux : ceux que la frontière applique
/// elle-même — `CREATE_ASSEMBLY`, `ANIMATE_ASSEMBLY` (ADR-155) — et ceux dont elle suit l'effet,
/// comme `REMOVE_ASSEMBLY`. Valide l'en-tête et les bornes du flux.
///
/// # Errors
///
/// Celles de la lecture du flux.
pub fn payloads_of(
    bytes: &[u8],
    command_count: u32,
    wanted: u32,
) -> Result<Vec<Vec<u8>>, CommandError> {
    let mut payloads = Vec::new();
    for_each_command(bytes, command_count, |op, payload| {
        if op == wanted {
            payloads.push(payload.to_vec());
        }
        Ok(())
    })?;
    Ok(payloads)
}

/// Les commandes des opcodes `wanted`, dans l'ordre du flux, en un seul parcours : `(opcode, payload)`. Valide l'en-tête et les
/// bornes du flux, comme [`payloads_of`].
///
/// # Errors
///
/// Celles de la lecture du flux.
pub fn commands_of(
    bytes: &[u8],
    command_count: u32,
    wanted: &[u32],
) -> Result<Vec<(u32, Vec<u8>)>, CommandError> {
    let mut commands = Vec::new();
    for_each_command(bytes, command_count, |op, payload| {
        if wanted.contains(&op) {
            commands.push((op, payload.to_vec()));
        }
        Ok(())
    })?;
    Ok(commands)
}

/// Itère les `command_count` commandes du flux et appelle `visit(op, payload)`
/// sur chacune. Valide l'en-tête et les bornes (donnée externe, interdiction
/// 3.13).
fn for_each_command<F>(bytes: &[u8], command_count: u32, mut visit: F) -> Result<(), CommandError>
where
    F: FnMut(u32, &[u8]) -> Result<(), CommandError>,
{
    if bytes.len() < CommandStreamHeader::BYTES {
        return Err(CommandError::Truncated);
    }
    if read_u32(bytes, 0) != CommandStreamHeader::CURRENT_SCHEMA {
        return Err(CommandError::UnsupportedSchema);
    }

    let mut offset = CommandStreamHeader::BYTES;
    for _ in 0..command_count {
        if offset + SimCommandHeader::BYTES > bytes.len() {
            return Err(CommandError::Truncated);
        }
        let op = read_u32(bytes, offset);
        let payload_len = read_u32(bytes, offset + 4) as usize;
        let payload_offset = offset + SimCommandHeader::BYTES;
        if payload_offset + payload_len > bytes.len() {
            return Err(CommandError::Truncated);
        }
        visit(op, &bytes[payload_offset..payload_offset + payload_len])?;
        offset = payload_offset + align_up(payload_len, 8);
    }
    Ok(())
}

/// Applique une commande décodée, ou compte son report / son rejet.
fn apply_one(
    driver: &mut SimDriver,
    op: u32,
    payload: &[u8],
    outcome: &mut CommandOutcome,
) -> Result<(), CommandError> {
    match op {
        opcode::REMOVE_ASSEMBLY => {
            expect_len(payload, RemoveAssembly::BYTES)?;
            driver.apply_remove_assembly(read_handle(payload, 0));
            outcome.applied += 1;
        }
        opcode::SET_KINEMATIC => {
            expect_len(payload, SetKinematic::BYTES)?;
            let handle = read_handle(payload, 0);
            // WorldTransform : position [f64;3] à 8, rotation [f32;4] à 32.
            let position = DVec3::new(
                read_f64(payload, 8),
                read_f64(payload, 16),
                read_f64(payload, 24),
            );
            let rotation = Quat::from_xyzw(
                read_f32(payload, 32),
                read_f32(payload, 36),
                read_f32(payload, 40),
                read_f32(payload, 44),
            );
            driver.apply_set_kinematic(handle, read_u16(payload, 48), position, rotation);
            outcome.applied += 1;
        }
        // ADR-183 D2 : une assembly et celles qui lui sont attachées, déplacées d'un même mouvement.
        opcode::MOVE_ASSEMBLY => {
            expect_len(payload, MoveAssembly::BYTES)?;
            let position = DVec3::new(
                read_f64(payload, 8),
                read_f64(payload, 16),
                read_f64(payload, 24),
            );
            let rotation = Quat::from_xyzw(
                read_f32(payload, 32),
                read_f32(payload, 36),
                read_f32(payload, 40),
                read_f32(payload, 44),
            );
            let reset = read_u32(payload, 48) & move_flags::RESET != 0;
            driver.move_assembly(read_handle(payload, 0), position, rotation, reset);
            outcome.applied += 1;
        }
        // ADR-192 D5 : un joueur aux commandes, ou plus.
        opcode::SET_PILOTED => {
            expect_len(payload, SetPiloted::BYTES)?;
            driver.set_piloted(read_handle(payload, 0), read_u32(payload, 8) != 0);
            outcome.applied += 1;
        }
        // ADR-235 D8 : qui mène l'assembly, pour l'auteur des impacts.
        opcode::SET_IMPACT_AUTHOR => {
            expect_len(payload, SetImpactAuthor::BYTES)?;
            driver.set_impact_author(read_handle(payload, 0), read_u32(payload, 8));
            outcome.applied += 1;
        }
        // ADR-236 D8 : rendre de la santé à une part, ou à toutes ; une fraction hors de [0, 1], des drapeaux inconnus ou
        // une part hors table sont refusés et comptés.
        opcode::SET_PART_HEALTH => {
            expect_len(payload, SetPartHealth::BYTES)?;
            let flags = read_u16(payload, 10);
            let part = read_u16(payload, 8);
            let fraction = read_f32(payload, 12);
            let all = flags & set_part_health_flags::ALL != 0;
            let known = flags & !set_part_health_flags::KNOWN == 0;
            if known
                && driver.set_part_health(read_handle(payload, 0), (!all).then_some(part), fraction)
            {
                outcome.applied += 1;
            } else {
                outcome.sanitized += 1;
            }
        }
        // ADR-236 D8, D10 : une explosion devient des impacts sur les assemblies qu'elle atteint.
        opcode::QUEUE_EXPLOSION => {
            expect_len(payload, QueueExplosion::BYTES)?;
            match QueueExplosion::read_le(payload) {
                Some(explosion) => {
                    driver.queue_explosion(&explosion);
                    outcome.applied += 1;
                }
                None => outcome.sanitized += 1,
            }
        }
        // ADR-243 D3 : le jugement d'un écouteur de dégâts sur une assembly, pour ce tick ; un facteur hors de [0, 1] ou une
        // assembly inconnue sont refusés et comptés.
        opcode::SET_DAMAGE_GATE => {
            expect_len(payload, SetDamageGate::BYTES)?;
            let factor = read_f32(payload, 8);
            if SetDamageGate::valid(factor)
                && driver.set_damage_gate(read_handle(payload, 0), factor)
            {
                outcome.applied += 1;
            } else {
                outcome.sanitized += 1;
            }
        }
        // ADR-243 D4 : les trois multiplicateurs de dégâts d'une dimension ; hors de [0, 16], ils sont refusés et comptés.
        opcode::SET_DAMAGE_SCALES => {
            expect_len(payload, SetDamageScales::BYTES)?;
            let scales = SetDamageScales {
                dimension: read_u64(payload, 0),
                deform: read_f32(payload, 8),
                health: read_f32(payload, 12),
                tear: read_f32(payload, 16),
                reserved: 0,
            };
            if scales.valid() {
                driver.set_damage_scales(
                    scales.dimension,
                    [scales.deform, scales.health, scales.tear],
                );
                outcome.applied += 1;
            } else {
                outcome.sanitized += 1;
            }
        }
        // ADR-183 D3 : figer une assembly, ou la rendre au moteur.
        opcode::SET_FROZEN => {
            expect_len(payload, SetFrozen::BYTES)?;
            driver.set_frozen(read_handle(payload, 0), read_u32(payload, 8) != 0);
            outcome.applied += 1;
        }
        // ADR-211 D10 : imposer la vitesse d'une assembly ; des drapeaux nuls ou inconnus, une valeur non finie, refusés.
        opcode::SET_ASSEMBLY_VELOCITY => {
            expect_len(payload, SetAssemblyVelocity::BYTES)?;
            let flags = read_u32(payload, 8);
            let linear = read_vec3(payload, 12);
            let angular = read_vec3(payload, 24);
            let valid = flags != 0
                && flags & !assembly_velocity_flags::ALL == 0
                && linear.is_finite()
                && angular.is_finite();
            if valid {
                driver.set_assembly_velocity(
                    read_handle(payload, 0),
                    (flags & assembly_velocity_flags::LINEAR != 0).then_some(linear),
                    (flags & assembly_velocity_flags::ANGULAR != 0).then_some(angular),
                );
                outcome.applied += 1;
            } else {
                outcome.sanitized += 1;
            }
        }
        // ADR-211 D6 : la vitesse maximale de chaque corps d'une assembly ; une valeur hors domaine est refusée.
        opcode::SET_SPEED_LIMIT => {
            expect_len(payload, SetSpeedLimit::BYTES)?;
            let max_linear = read_f32(payload, 8);
            if max_linear.is_finite() && max_linear > 0.0 {
                driver.set_speed_limit(read_handle(payload, 0), max_linear);
                outcome.applied += 1;
            } else {
                outcome.sanitized += 1;
            }
        }
        opcode::APPLY_IMPULSE => {
            expect_len(payload, ApplyForce::BYTES)?;
            let handle = read_handle(payload, 0);
            let vector = read_vec3(payload, 8);
            let point = read_vec3(payload, 20);
            let at_point = read_u32(payload, 32) != 0;
            driver.apply_impulse(handle, read_u16(payload, 36), vector, point, at_point);
            outcome.applied += 1;
        }
        // ADR-183 D1 : une force ou un couple valent le prochain pas.
        opcode::APPLY_FORCE | opcode::APPLY_TORQUE => {
            expect_len(payload, ApplyForce::BYTES)?;
            let handle = read_handle(payload, 0);
            let vector = read_vec3(payload, 8);
            let body = read_u16(payload, 36);
            if op == opcode::APPLY_TORQUE {
                driver.apply_torque(handle, body, vector);
            } else {
                let point = read_vec3(payload, 20);
                driver.apply_force(handle, body, vector, point, read_u32(payload, 32) != 0);
            }
            outcome.applied += 1;
        }
        // ADR-204 D7 : les forces et les couples des contrôleurs sur les corps d'une assembly, pour le prochain pas.
        opcode::SET_BODY_FORCES => {
            let forces = read_body_forces(payload)?;
            driver.apply_set_body_forces(read_handle(payload, 0), &forces);
            outcome.applied += 1;
        }
        opcode::SET_DIMENSION_ENV => {
            expect_len(payload, SetDimensionEnv::BYTES)?;
            let dimension = read_u64(payload, 0);
            let gravity = read_vec3(payload, 8);
            let wind = read_vec3(payload, 20);
            let flags = read_u32(payload, 40);
            let fluid =
                (flags & dimension_env_flags::FLUID_PRESENT != 0).then(|| FluidEnvironment {
                    surface_y: read_f32(payload, 32),
                    density: read_f32(payload, 36),
                });
            // ADR-214 D1 : l'air déclaré ; un air hors bornes est refusé entier (compte `sanitized`), l'environnement
            // d'avant reste.
            let air = (flags & dimension_env_flags::AIR_PRESENT != 0).then(|| AirEnvironment {
                density: read_f32(payload, 44),
                reference_y: read_f32(payload, 48),
                scale_height: read_f32(payload, 52),
                temperature: read_f32(payload, 56),
            });
            // ADR-214 D2 : les rafales, refusées entières de même.
            let gusts = (flags & dimension_env_flags::GUSTS_PRESENT != 0).then(|| Gusts {
                amplitude: read_f32(payload, 60),
                length: read_f32(payload, 64),
                period: read_f32(payload, 68),
                vertical: read_f32(payload, 72),
                seed: read_u32(payload, 76),
            });
            if air.is_some_and(|air| !air.is_valid())
                || gusts.is_some_and(|gusts| !gusts.is_valid())
            {
                outcome.sanitized += 1;
            } else {
                driver.apply_dimension_env_with_air(dimension, gravity, wind, fluid, air);
                driver.set_dimension_gusts(dimension, gusts);
                outcome.applied += 1;
            }
        }
        // ADR-214 D3 : les zones d'environnement d'une dimension, refusées entières si l'une est hors bornes.
        opcode::SET_ENV_ZONES => {
            if payload.len() < SetEnvZones::BYTES {
                return Err(CommandError::Truncated);
            }
            let count = read_u32(payload, 8);
            if count > SetEnvZones::MAX_ZONES {
                outcome.sanitized += 1;
            } else {
                expect_len(
                    payload,
                    SetEnvZones::BYTES + count as usize * EnvZoneDesc::BYTES,
                )?;
                let zones: Option<Vec<EnvironmentZone>> = (0..count as usize)
                    .map(|rank| {
                        read_env_zone(payload, SetEnvZones::BYTES + rank * EnvZoneDesc::BYTES)
                    })
                    .collect();
                match zones.filter(|zones| zones.iter().all(EnvironmentZone::is_valid)) {
                    Some(zones) => {
                        driver.set_env_zones(read_u64(payload, 0), zones);
                        outcome.applied += 1;
                    }
                    None => outcome.sanitized += 1,
                }
            }
        }
        // ADR-218 D2 : une voie du monde ou d'un modèle, refusée entière si un bout n'est pas fini ou qu'elle ne se
        // construit pas ; ou les seules commandes d'une voie (D6, tranche 3).
        opcode::SET_RAIL_TRACK => {
            if payload.len() < SetRailTrack::BYTES {
                return Err(CommandError::Truncated);
            }
            let dimension = read_u64(payload, 0);
            let id = read_u32(payload, 8);
            let count = read_u16(payload, 12);
            let flags = read_u16(payload, 14);
            if count > SetRailTrack::MAX_ENDS || flags & !rail_track_flags::ALL != 0 {
                return Err(CommandError::BadPayloadLength);
            }
            if flags & rail_track_flags::CONTROLS != 0 {
                if count != 0 || flags != rail_track_flags::CONTROLS {
                    return Err(CommandError::BadPayloadLength);
                }
                expect_len(payload, SetRailTrack::BYTES + RailTrackControls::BYTES)?;
                let at = SetRailTrack::BYTES;
                let next =
                    |raw: u32| (raw != NO_RAIL_TRACK).then_some(crate::world::RailTrackId(raw));
                let controls = crate::world::RailControls {
                    active: read_u32(payload, at),
                    next: [
                        next(read_u32(payload, at + 4)),
                        next(read_u32(payload, at + 8)),
                    ],
                };
                if driver.set_rail_controls(dimension, id, controls) {
                    outcome.applied += 1;
                } else {
                    outcome.sanitized += 1;
                }
                return Ok(());
            }
            let extra = flags & rail_track_flags::EXTRA != 0;
            let head = SetRailTrack::BYTES + if extra { RailTrackExtra::BYTES } else { 0 };
            if payload.len() < head {
                return Err(CommandError::Truncated);
            }
            let (owner, section_count) = if extra {
                let at = SetRailTrack::BYTES;
                let handle = read_handle(payload, at);
                let owner = (!handle.is_absent()).then_some((handle, read_u16(payload, at + 8)));
                (owner, read_u16(payload, at + 10))
            } else {
                (None, 0)
            };
            if section_count > RailTrackExtra::MAX_SECTIONS {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            let sections_at = head + count * RailTrackEnd::BYTES;
            expect_len(
                payload,
                sections_at + usize::from(section_count) * RailSectionDesc::BYTES,
            )?;
            let ends: Vec<crate::sim::WorldRailEnd> = (0..count)
                .map(|rank| {
                    let at = head + rank * RailTrackEnd::BYTES;
                    (
                        DVec3::new(
                            read_f64(payload, at),
                            read_f64(payload, at + 8),
                            read_f64(payload, at + 16),
                        ),
                        Vec3::new(
                            read_f32(payload, at + 24),
                            read_f32(payload, at + 28),
                            read_f32(payload, at + 32),
                        ),
                        Vec3::new(
                            read_f32(payload, at + 36),
                            read_f32(payload, at + 40),
                            read_f32(payload, at + 44),
                        ),
                        payload[at + 48],
                    )
                })
                .collect();
            let sections: Vec<RailSectionDesc> = (0..usize::from(section_count))
                .map(|rank| {
                    let at = sections_at + rank * RailSectionDesc::BYTES;
                    RailSectionDesc {
                        from: read_u16(payload, at),
                        to: read_u16(payload, at + 2),
                        kind: payload[at + 4],
                        _pad: [0; 3],
                        speed: read_f32(payload, at + 8),
                        force: read_f32(payload, at + 12),
                    }
                })
                .collect();
            let closed = flags & rail_track_flags::CLOSED != 0;
            if driver.set_rail_track(dimension, id, &ends, closed, owner, &sections) {
                outcome.applied += 1;
            } else {
                outcome.sanitized += 1;
            }
        }
        opcode::REMOVE_RAIL_TRACK => {
            expect_len(payload, RemoveRailTrack::BYTES)?;
            driver.remove_rail_track(read_u64(payload, 0), read_u32(payload, 8));
            outcome.applied += 1;
        }
        // ADR-218 D5, D10 : poser une assembly sur la voie, ou la faire dérailler.
        opcode::PLACE_ON_RAIL => {
            expect_len(payload, PlaceOnRail::BYTES)?;
            driver.place_on_rail(read_handle(payload, 0));
            outcome.applied += 1;
        }
        opcode::DERAIL => {
            expect_len(payload, Derail::BYTES)?;
            driver.derail(read_handle(payload, 0));
            outcome.applied += 1;
        }
        // ADR-218 D6 : l'inverseur de la traction, repris d'un état sauvegardé.
        opcode::SET_RAIL_REVERSE => {
            expect_len(payload, SetRailReverse::BYTES)?;
            let reverse = match read_u32(payload, 8) {
                0 => false,
                1 => true,
                _ => return Err(CommandError::InvalidField),
            };
            if read_u32(payload, 12) != 0 {
                return Err(CommandError::InvalidField);
            }
            driver.set_rail_reverse(read_handle(payload, 0), reverse);
            outcome.applied += 1;
        }
        // ADR-214 D2 : l'horloge des rafales d'une dimension.
        opcode::SET_ENV_CLOCK => {
            expect_len(payload, SetEnvClock::BYTES)?;
            driver.set_env_clock(read_u64(payload, 0), read_u64(payload, 8));
            outcome.applied += 1;
        }
        // ADR-207 D5 : l'échelle des distances d'une dimension. Une échelle de 1 retire le réglage.
        opcode::SET_DISTANCE_SCALE => {
            expect_len(payload, SetDistanceScale::BYTES)?;
            let axes = if read_u32(payload, 20) == distance_scale_axes::ALL {
                ScaleAxes::All
            } else {
                ScaleAxes::Horizontal
            };
            match DistanceScale::new(
                read_f32(payload, 8),
                axes,
                read_f32(payload, 12),
                read_f32(payload, 16),
            ) {
                Ok(scale) => {
                    driver.set_distance_scale(read_u64(payload, 0), scale);
                    outcome.applied += 1;
                }
                Err(_) => outcome.sanitized += 1,
            }
        }
        // A181 : l'échelle des distances propre à une assembly, qui remplace pour elle celle de sa dimension.
        opcode::SET_ASSEMBLY_DISTANCE_SCALE => {
            expect_len(payload, SetAssemblyDistanceScale::BYTES)?;
            let handle = read_handle(payload, 0);
            let flags = read_u32(payload, 20);
            let known =
                assembly_distance_scale_flags::ALL_AXES | assembly_distance_scale_flags::CLEAR;
            let setting = if flags & !known != 0 {
                Err(())
            } else if flags & assembly_distance_scale_flags::CLEAR != 0 {
                Ok(None)
            } else {
                let axes = if flags & assembly_distance_scale_flags::ALL_AXES != 0 {
                    ScaleAxes::All
                } else {
                    ScaleAxes::Horizontal
                };
                DistanceScale::new(
                    read_f32(payload, 8),
                    axes,
                    read_f32(payload, 12),
                    read_f32(payload, 16),
                )
                .map(Some)
                .map_err(|_| ())
            };
            match setting {
                Ok(setting) if driver.set_assembly_distance_scale(handle, setting) => {
                    outcome.applied += 1;
                }
                _ => outcome.sanitized += 1,
            }
        }
        // ADR-207 D5, A178 : le relief des chunks chargés, pour l'échelle des distances.
        opcode::SET_TERRAIN_COLUMNS => {
            if payload.len() < SetTerrainColumns::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if count > MAX_TERRAIN_COLUMNS {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(
                payload,
                SetTerrainColumns::BYTES + count * TerrainColumnEntry::BYTES,
            )?;
            let flags = read_u16(payload, 10);
            if flags & !terrain_columns_flags::CLEAR != 0 {
                outcome.sanitized += 1;
            } else {
                let dimension = read_u64(payload, 0);
                if flags & terrain_columns_flags::CLEAR != 0 {
                    driver.clear_terrain_columns(dimension);
                }
                let mut columns = Vec::with_capacity(count);
                for rank in 0..count {
                    let at = SetTerrainColumns::BYTES + rank * TerrainColumnEntry::BYTES;
                    let column = TerrainColumn {
                        chunk_x: read_i32(payload, at),
                        chunk_z: read_i32(payload, at + 4),
                        bottom: read_i32(payload, at + 8),
                        top: read_i32(payload, at + 12),
                    };
                    let within = column.chunk_x.abs() <= MAX_TERRAIN_CHUNK
                        && column.chunk_z.abs() <= MAX_TERRAIN_CHUNK
                        && column.bottom.abs() <= MAX_TERRAIN_HEIGHT
                        && column.top.abs() <= MAX_TERRAIN_HEIGHT;
                    if within {
                        columns.push(column);
                    } else {
                        outcome.sanitized += 1;
                    }
                }
                driver.set_terrain_columns(dimension, &columns);
                outcome.applied += 1;
            }
        }
        // Tuiles de collision du monde (C-38, ADR-117) : payloads à corps variable,
        // décodés en place ici (aucune dépendance ax-asset, contrairement à
        // CREATE_ASSEMBLY). Les boîtes/hauteurs sont des f32 bruts ; le natif assainit.
        opcode::SET_WORLD_COLLISION => {
            apply_set_world_collision(driver, payload)?;
            outcome.applied += 1;
        }
        opcode::SET_WORLD_HEIGHTFIELD => {
            apply_set_world_heightfield(driver, payload)?;
            outcome.applied += 1;
        }
        opcode::SET_WORLD_FLUID => {
            apply_set_world_fluid(driver, payload)?;
            outcome.applied += 1;
        }
        opcode::REMOVE_WORLD_COLLISION => {
            let (dimension, section) = read_remove_world_tile(payload)?;
            driver.remove_world_tile(dimension, section);
            outcome.applied += 1;
        }
        opcode::REMOVE_WORLD_FLUID => {
            let (dimension, section) = read_remove_world_tile(payload)?;
            driver.remove_world_fluid_tile(dimension, section);
            outcome.applied += 1;
        }
        opcode::SET_OBSERVERS => {
            apply_set_observers(driver, payload)?;
            outcome.applied += 1;
        }
        opcode::SET_ENTITY_PROXIES => {
            apply_set_entity_proxies(driver, payload)?;
            outcome.applied += 1;
        }
        opcode::SET_PHYSICS_MATERIALS => {
            let materials = read_physics_materials(payload)?;
            driver.set_physics_materials(&materials);
            outcome.applied += 1;
        }
        // ADR-151 D7 : le grippage et la rupture d'un joint, par son rang dans la definition.
        opcode::JAM_JOINT => {
            expect_len(payload, JamJoint::BYTES)?;
            let joint = u16::from_le_bytes([payload[8], payload[9]]);
            driver.apply_jam_joint(read_handle(payload, 0), joint, read_f32(payload, 12));
            outcome.applied += 1;
        }
        opcode::BREAK_JOINT => {
            expect_len(payload, BreakJoint::BYTES)?;
            let joint = u16::from_le_bytes([payload[8], payload[9]]);
            driver.apply_break_joint(read_handle(payload, 0), joint);
            outcome.applied += 1;
        }
        // CAP-34, ADR-217 D7 : les charges portées, jugées de nouveau au natif (R-1110).
        opcode::SET_LOADS => {
            if payload.len() < SetLoads::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if count > MAX_LOAD_ENTRIES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(payload, SetLoads::BYTES + count * LoadEntry::BYTES)?;
            let loads: Vec<(u16, BodyLoad)> = (0..count)
                .map(|rank| {
                    let at = SetLoads::BYTES + rank * LoadEntry::BYTES;
                    let load = BodyLoad {
                        mass: read_f32(payload, at + 4),
                        center: read_vec3(payload, at + 8),
                        rotation: Quat::from_xyzw(
                            read_f32(payload, at + 20),
                            read_f32(payload, at + 24),
                            read_f32(payload, at + 28),
                            read_f32(payload, at + 32),
                        ),
                        size: read_vec3(payload, at + 36),
                    };
                    (read_u16(payload, at), load)
                })
                .collect();
            if let Some(refused) = driver.apply_set_loads(read_handle(payload, 0), &loads) {
                outcome.sanitized += refused;
            }
            outcome.applied += 1;
        }
        // ADR-213 D2 : les flotteurs, la traînée et l'amortissement dans l'eau, jugés de nouveau au natif (R-1110).
        opcode::SET_WATER => {
            if payload.len() < SetWater::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if count > MAX_FLOAT_ENTRIES {
                return Err(CommandError::BadPayloadLength);
            }
            let flags = read_u16(payload, 10);
            let count = usize::from(count);
            expect_len(payload, SetWater::BYTES + count * FloatEntry::BYTES)?;
            let floats: Vec<(u16, BodyFloat)> = (0..count)
                .map(|rank| {
                    let at = SetWater::BYTES + rank * FloatEntry::BYTES;
                    let float = BodyFloat {
                        volume: read_f32(payload, at + 4),
                        center: read_vec3(payload, at + 8),
                        rotation: Quat::from_xyzw(
                            read_f32(payload, at + 20),
                            read_f32(payload, at + 24),
                            read_f32(payload, at + 28),
                            read_f32(payload, at + 32),
                        ),
                        size: read_vec3(payload, at + 36),
                    };
                    (read_u16(payload, at), float)
                })
                .collect();
            let drag = (flags & set_water_flags::DRAG != 0).then(|| read_vec3(payload, 12));
            let damping = (flags & set_water_flags::DAMPING != 0).then(|| read_f32(payload, 24));
            let unknown = u32::from(flags & !set_water_flags::ALL != 0);
            if let Some(refused) =
                driver.apply_set_water(read_handle(payload, 0), &floats, drag, damping)
            {
                outcome.sanitized += refused + unknown;
            }
            outcome.applied += 1;
        }
        // ADR-213 D4 : l'hélice de chaque propulseur, jugée de nouveau au natif (R-1110).
        opcode::SET_PROPELLERS => {
            if payload.len() < SetPropellers::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if usize::from(count) > MAX_THRUSTERS {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(
                payload,
                SetPropellers::BYTES + count * PropellerEntry::BYTES,
            )?;
            let propellers: Vec<(u16, ax_vehicle::thruster::Propeller)> = (0..count)
                .map(|rank| {
                    let at = SetPropellers::BYTES + rank * PropellerEntry::BYTES;
                    (
                        read_u16(payload, at),
                        ax_vehicle::thruster::Propeller {
                            medium: payload[at + 2],
                            diameter: read_f32(payload, at + 4),
                            advance_speed: read_f32(payload, at + 8),
                            reaction_torque: read_f32(payload, at + 12),
                            inertia: read_f32(payload, at + 16),
                        },
                    )
                })
                .collect();
            if let Some(refused) = driver.apply_set_propellers(read_handle(payload, 0), &propellers)
            {
                outcome.sanitized += refused;
            }
            outcome.applied += 1;
        }
        // ADR-213 D5, A247 : la poussée vectorielle de chaque propulseur, jugée de nouveau au natif (R-1110).
        opcode::SET_GIMBALS => {
            if payload.len() < SetGimbals::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if usize::from(count) > MAX_THRUSTERS {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(payload, SetGimbals::BYTES + count * GimbalEntry::BYTES)?;
            let gimbals: Vec<(u16, ax_vehicle::thruster::Gimbal)> = (0..count)
                .map(|rank| {
                    let at = SetGimbals::BYTES + rank * GimbalEntry::BYTES;
                    (
                        read_u16(payload, at),
                        ax_vehicle::thruster::Gimbal {
                            input: payload[at + 2],
                            axis: [
                                read_f32(payload, at + 4),
                                read_f32(payload, at + 8),
                                read_f32(payload, at + 12),
                            ],
                            gain: read_f32(payload, at + 16),
                            max_angle: read_f32(payload, at + 20),
                        },
                    )
                })
                .collect();
            if let Some(refused) = driver.apply_set_gimbals(read_handle(payload, 0), &gimbals) {
                outcome.sanitized += refused;
            }
            outcome.applied += 1;
        }
        // CAP-100 : l'escamotage de chaque roue, jugé de nouveau au natif (R-1110).
        opcode::SET_WHEEL_RETRACTS => {
            if payload.len() < SetWheelRetracts::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(read_u16(payload, 8));
            if count > MAX_WHEELS {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(
                payload,
                SetWheelRetracts::BYTES + count * WheelRetractEntry::BYTES,
            )?;
            let mut unknown = 0;
            let mut retracts: Vec<(u16, ax_vehicle::retract::Retract)> = Vec::with_capacity(count);
            for rank in 0..count {
                let at = SetWheelRetracts::BYTES + rank * WheelRetractEntry::BYTES;
                let flags = read_u16(payload, at + 2);
                if flags & !wheel_retract_flags::UNDER_LOAD != 0 {
                    unknown += 1;
                    continue;
                }
                let vector = |at: usize| {
                    [
                        read_f32(payload, at),
                        read_f32(payload, at + 4),
                        read_f32(payload, at + 8),
                    ]
                };
                retracts.push((
                    read_u16(payload, at),
                    ax_vehicle::retract::Retract {
                        pivot: vector(at + 4),
                        axis: vector(at + 16),
                        angle: read_f32(payload, at + 28),
                        offset: vector(at + 32),
                        time: read_f32(payload, at + 44),
                        under_load: flags & wheel_retract_flags::UNDER_LOAD != 0,
                    },
                ));
            }
            if let Some(refused) =
                driver.apply_set_wheel_retracts(read_handle(payload, 0), &retracts)
            {
                outcome.sanitized += refused + unknown;
            }
            outcome.applied += 1;
        }
        // CAP-100 : la commande de l'escamotage de chaque roue, et sa position au retour d'une sauvegarde.
        opcode::SET_RETRACTIONS => {
            if payload.len() < SetRetractions::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(read_u16(payload, 8));
            if count > MAX_WHEELS {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(
                payload,
                SetRetractions::BYTES + count * SetRetractions::ENTRY_BYTES,
            )?;
            let entries: Vec<crate::Retraction> = (0..count)
                .map(|rank| {
                    let at = SetRetractions::BYTES + SetRetractions::ENTRY_BYTES * rank;
                    crate::Retraction {
                        command: read_f32(payload, at),
                        position: read_f32(payload, at + 4),
                    }
                })
                .collect();
            driver.apply_set_retractions(read_handle(payload, 0), &entries);
            outcome.applied += 1;
        }
        // ADR-214 D5 : le rotor de chaque propulseur, jugé de nouveau au natif (R-1110).
        opcode::SET_ROTORS => {
            if payload.len() < SetRotors::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(read_u16(payload, 8));
            if count > MAX_THRUSTERS {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(payload, SetRotors::BYTES + count * RotorEntry::BYTES)?;
            let curve = |at: usize, count: u8| {
                let mut curve = ax_vehicle::thruster::Curve {
                    count,
                    ..ax_vehicle::thruster::Curve::default()
                };
                for (index, point) in curve.points.iter_mut().enumerate() {
                    *point = [
                        read_f32(payload, at + index * 8),
                        read_f32(payload, at + index * 8 + 4),
                    ];
                }
                curve
            };
            let rotors: Vec<(u16, ax_vehicle::thruster::Rotor)> = (0..count)
                .map(|rank| {
                    let at = SetRotors::BYTES + rank * RotorEntry::BYTES;
                    (
                        read_u16(payload, at),
                        ax_vehicle::thruster::Rotor {
                            tilt_slope: read_f32(payload, at + 8),
                            autorotation: read_f32(payload, at + 12),
                            pitch_gain: read_f32(payload, at + 16),
                            roll_gain: read_f32(payload, at + 20),
                            pitch_command: read_f32(payload, at + 24),
                            roll_command: read_f32(payload, at + 28),
                            flags: read_u32(payload, at + 4),
                            ground: curve(at + 32, payload[at + 2]),
                            inlet: curve(at + 80, payload[at + 3]),
                        },
                    )
                })
                .collect();
            if let Some(refused) = driver.apply_set_rotors(read_handle(payload, 0), &rotors) {
                outcome.sanitized += refused;
            }
            outcome.applied += 1;
        }
        // CAP-77, ADR-216 D3 : la consigne des moteurs de joints, bornée de nouveau ici (R-1110).
        opcode::SET_JOINT_MOTORS => {
            if payload.len() < SetJointMotors::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if count > MAX_JOINT_MOTOR_ORDERS {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(
                payload,
                SetJointMotors::BYTES + count * JointMotorOrder::BYTES,
            )?;
            let orders: Vec<(u16, JointOrder)> = (0..count)
                .map(|rank| {
                    let at = SetJointMotors::BYTES + rank * JointMotorOrder::BYTES;
                    let flags = read_u16(payload, at + 2);
                    let order = JointOrder {
                        target: read_f32(payload, at + 4),
                        speed: read_f32(payload, at + 8),
                        max_force: read_f32(payload, at + 12),
                        position: (flags & joint_motor_flags::POSITION != 0)
                            .then(|| read_f32(payload, at + 16)),
                    };
                    (read_u16(payload, at), order)
                })
                .collect();
            if let Some(refused) = driver.apply_set_joint_motors(read_handle(payload, 0), &orders) {
                outcome.sanitized += refused;
            }
            outcome.applied += 1;
        }
        // ADR-159, tranche 3 : l'entrée du conducteur, bornée de nouveau ici (R-1110). Un drapeau
        // inconnu est ignoré, comme un opcode inconnu.
        opcode::SET_VEHICLE_INPUT => {
            expect_len(payload, SetVehicleInput::BYTES)?;
            let input = VehicleInput::read_le(&payload[8..]).ok_or(CommandError::Truncated)?;
            let flags = read_u32(payload, 8 + VehicleInput::BYTES);
            let driving = flags & vehicle_input_flags::DRIVER != 0;
            // ADR-207 D4 : un pas de rejeu de la prédiction ne rebase pas le monde à la fin du tick.
            if flags & vehicle_input_flags::REPLAY != 0 {
                driver.mark_replay();
            }
            if driver.apply_set_vehicle_input(read_handle(payload, 0), &input, driving)
                == Some(true)
            {
                outcome.sanitized += 1;
            }
            outcome.applied += 1;
        }
        // ADR-167 D6 : les paramètres réglés d'une instance, NaN pour garder la base.
        opcode::SET_PARAMETERS => {
            apply_set_parameters(driver, payload)?;
            outcome.applied += 1;
        }
        // R-1082, ADR-167 D9 : le couple que les contrôleurs posent sur chaque roue.
        opcode::SET_WHEEL_TORQUES => {
            if payload.len() < SetWheelTorques::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(read_u16(payload, 8));
            expect_len(payload, SetWheelTorques::BYTES + count * 4)?;
            let torques: Vec<f32> = (0..count)
                .map(|rank| read_f32(payload, SetWheelTorques::BYTES + 4 * rank))
                .collect();
            driver.apply_set_wheel_torques(read_handle(payload, 0), &torques);
            outcome.applied += 1;
        }
        // ADR-217 D3 : le couple que les contrôleurs posent sur le barbotin de chaque chenille.
        opcode::SET_TRACK_TORQUES => {
            if payload.len() < SetTrackTorques::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if count > MAX_SET_TRACK_TORQUES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(payload, SetTrackTorques::BYTES + count * 4)?;
            let torques: Vec<f32> = (0..count)
                .map(|rank| read_f32(payload, SetTrackTorques::BYTES + 4 * rank))
                .collect();
            driver.apply_set_track_torques(read_handle(payload, 0), &torques);
            outcome.applied += 1;
        }
        // ADR-216 D6 : la commande de chaque surface mobile.
        opcode::SET_MOVING_SURFACES => {
            if payload.len() < SetMovingSurfaces::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 8);
            if count > MAX_SET_MOVING_SURFACES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(payload, SetMovingSurfaces::BYTES + count * 4)?;
            let commands: Vec<f32> = (0..count)
                .map(|rank| read_f32(payload, SetMovingSurfaces::BYTES + 4 * rank))
                .collect();
            driver.apply_set_moving_surfaces(read_handle(payload, 0), &commands);
            outcome.applied += 1;
        }
        // ADR-219 D3, D9 : la commande d'un marcheur : pas de côté, hauteur, allure, pieds imposés.
        opcode::SET_LEG_COMMAND => {
            if payload.len() < SetLegCommand::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u16(payload, 26);
            let flags = read_u32(payload, 28);
            if count > MAX_LEG_FOOT_ORDERS || flags & !leg_command_flags::ALL != 0 {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(count);
            expect_len(payload, SetLegCommand::BYTES + count * LegFootOrder::BYTES)?;
            let gait = i16::from_le_bytes([payload[24], payload[25]]);
            let orders: Vec<(usize, ax_math::DVec3)> = (0..count)
                .filter_map(|rank| {
                    let at = SetLegCommand::BYTES + rank * LegFootOrder::BYTES;
                    (read_u16(payload, at + 2) & leg_foot_flags::TARGET != 0).then(|| {
                        (
                            usize::from(read_u16(payload, at)),
                            ax_math::DVec3::new(
                                read_f64(payload, at + 8),
                                read_f64(payload, at + 16),
                                read_f64(payload, at + 24),
                            ),
                        )
                    })
                })
                .collect();
            driver.apply_set_leg_command(
                read_handle(payload, 0),
                crate::sim::LegAxes {
                    strafe: read_f32(payload, 8),
                    height: read_f32(payload, 12),
                    forward: (flags & leg_command_flags::FORWARD != 0)
                        .then(|| read_f32(payload, 16)),
                    turn: (flags & leg_command_flags::TURN != 0).then(|| read_f32(payload, 20)),
                },
                usize::try_from(gait).ok(),
                &orders,
            );
            outcome.applied += 1;
        }
        // ADR-219 D8 : la marche qu'une sauvegarde gardait, rendue à un marcheur tout juste né.
        opcode::RESUME_LEGS => {
            if payload.len() < ResumeLegs::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let length = read_u32(payload, 8) as usize;
            if length > crate::world::state::MAX_STATE_BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(payload, ResumeLegs::BYTES + length)?;
            driver.apply_resume_legs(read_handle(payload, 0), &payload[ResumeLegs::BYTES..]);
            outcome.applied += 1;
        }
        // ADR-204 D3, D8 : la commande de chaque propulseur, et son niveau à la restauration.
        opcode::SET_THRUSTERS => {
            if payload.len() < SetThrusters::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(read_u16(payload, 8));
            let levelled = read_u16(payload, 10) & set_thrusters_flags::LEVELS != 0;
            let values = if levelled { 2 * count } else { count };
            expect_len(payload, SetThrusters::BYTES + values * 4)?;
            let read = |rank: usize| read_f32(payload, SetThrusters::BYTES + 4 * rank);
            let commands: Vec<f32> = (0..count).map(read).collect();
            let levels: Option<Vec<f32>> = levelled.then(|| (count..2 * count).map(read).collect());
            driver.apply_set_thrusters(read_handle(payload, 0), &commands, levels.as_deref());
            outcome.applied += 1;
        }
        // ADR-214 D4 : la commande et les facteurs d'instance de chaque surface à incidence.
        opcode::SET_SURFACES => {
            if payload.len() < SetSurfaces::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(read_u16(payload, 8));
            if count > MAX_FOILS {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(
                payload,
                SetSurfaces::BYTES + count * SetSurfaces::ENTRY_BYTES,
            )?;
            let entries: Vec<[f32; 3]> = (0..count)
                .map(|rank| {
                    let at = SetSurfaces::BYTES + SetSurfaces::ENTRY_BYTES * rank;
                    [
                        read_f32(payload, at),
                        read_f32(payload, at + 4),
                        read_f32(payload, at + 8),
                    ]
                })
                .collect();
            driver.apply_set_surfaces(read_handle(payload, 0), &entries);
            outcome.applied += 1;
        }
        // ADR-214 D7 : la commande du brûleur et le volume de chaque enveloppe plus légère que l'air.
        opcode::SET_ENVELOPES => {
            if payload.len() < SetEnvelopes::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = usize::from(read_u16(payload, 8));
            if count > MAX_ENVELOPES {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(
                payload,
                SetEnvelopes::BYTES + count * SetEnvelopes::ENTRY_BYTES,
            )?;
            let entries: Vec<[f32; 2]> = (0..count)
                .map(|rank| {
                    let at = SetEnvelopes::BYTES + SetEnvelopes::ENTRY_BYTES * rank;
                    [read_f32(payload, at), read_f32(payload, at + 4)]
                })
                .collect();
            driver.apply_set_envelopes(read_handle(payload, 0), &entries);
            outcome.applied += 1;
        }
        // ADR-214 D6, D7 : les températures qu'une sauvegarde a gardées.
        opcode::SET_TEMPERATURES => {
            if payload.len() < SetTemperatures::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let envelopes = usize::from(read_u16(payload, 8));
            let thermals = usize::from(read_u16(payload, 10));
            if envelopes > MAX_ENVELOPES || thermals > MAX_THERMALS {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(payload, SetTemperatures::BYTES + 4 * (envelopes + thermals))?;
            let values: Vec<f32> = (0..envelopes + thermals)
                .map(|rank| read_f32(payload, SetTemperatures::BYTES + 4 * rank))
                .collect();
            driver.apply_set_temperatures(
                read_handle(payload, 0),
                &values[..envelopes],
                &values[envelopes..],
            );
            outcome.applied += 1;
        }
        // ADR-214 D10 : deux assemblies ne se touchent plus jusqu'à ce qu'elles soient dégagées.
        opcode::SET_PAIR_EXCLUSION => {
            expect_len(payload, SetPairExclusion::BYTES)?;
            let margin = read_f32(payload, 16);
            if margin.is_finite() {
                driver.apply_set_pair_exclusion(
                    read_handle(payload, 0),
                    read_handle(payload, 8),
                    margin,
                    read_u16(payload, 20),
                    read_u16(payload, 22),
                );
                outcome.applied += 1;
            } else {
                // Une marge qui n'est pas un nombre : la commande est refusée, comme toute valeur hostile (R-1110).
                outcome.sanitized += 1;
            }
        }
        // ADR-168 D1 : le rôle des mondes, l'export de l'état complet d'une assembly, sa restauration.
        opcode::SET_SIM_MODE => {
            expect_len(payload, SetSimMode::BYTES)?;
            let mode = match read_u32(payload, 0) {
                sim_mode::SERVER => Some(SimMode::Server),
                sim_mode::CLIENT => Some(SimMode::Client),
                sim_mode::CLIENT_PREDICTED => Some(SimMode::ClientPredicted),
                _ => None,
            };
            match mode {
                Some(mode) => {
                    driver.set_mode(mode);
                    outcome.applied += 1;
                }
                None => outcome.ignored += 1,
            }
        }
        opcode::SET_STATE_EXPORT => {
            expect_len(payload, SetStateExport::BYTES)?;
            driver.apply_set_state_export(read_handle(payload, 0), read_u32(payload, 8) != 0);
            outcome.applied += 1;
        }
        opcode::SET_ASSEMBLY_STATE => {
            if payload.len() < SetAssemblyState::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let length = read_u32(payload, 8) as usize;
            if length > crate::world::state::MAX_STATE_BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(payload, SetAssemblyState::BYTES + length)?;
            driver.apply_set_assembly_state(
                read_handle(payload, 0),
                &payload[SetAssemblyState::BYTES..],
            );
            outcome.applied += 1;
        }
        opcode::SET_ASSEMBLY_POSE => {
            if payload.len() < SetAssemblyPose::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u32(payload, 8) as usize;
            if count > ax_model::dm::commands::MAX_ASSEMBLY_BODIES {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(
                payload,
                SetAssemblyPose::BYTES + count * AssemblyBodyPose::BYTES,
            )?;
            let poses: Vec<(u32, DVec3, Quat)> = (0..count)
                .map(|rank| {
                    let at = SetAssemblyPose::BYTES + rank * AssemblyBodyPose::BYTES;
                    (
                        read_u32(payload, at),
                        DVec3::new(
                            read_f64(payload, at + 8),
                            read_f64(payload, at + 16),
                            read_f64(payload, at + 24),
                        ),
                        Quat::from_xyzw(
                            read_f32(payload, at + 32),
                            read_f32(payload, at + 36),
                            read_f32(payload, at + 40),
                            read_f32(payload, at + 44),
                        ),
                    )
                })
                .collect();
            driver.apply_assembly_pose(read_handle(payload, 0), &poses);
            outcome.applied += 1;
        }
        // ADR-171 D6 : les attaches entre assemblies, et vers le monde.
        opcode::ATTACH => {
            expect_len(payload, Attach::BYTES)?;
            driver.apply_attach(&read_attach(payload));
            outcome.applied += 1;
        }
        opcode::DETACH => {
            expect_len(payload, Detach::BYTES)?;
            driver.apply_detach(read_u32(payload, 0));
            outcome.applied += 1;
        }
        opcode::SET_ATTACHMENT_LENGTH => {
            expect_len(payload, SetAttachmentLength::BYTES)?;
            driver.apply_set_attachment_length(read_u32(payload, 0), read_f32(payload, 4));
            outcome.applied += 1;
        }
        // ADR-229, CAP-102 : ce qui coule d'une extrémité d'une attache à l'autre, jugé de nouveau au natif (R-1110).
        opcode::SET_ATTACHMENT_FEEDS => {
            if payload.len() < SetAttachmentFeeds::BYTES {
                return Err(CommandError::BadPayloadLength);
            }
            let count = read_u32(payload, 4) as usize;
            if count > SetAttachmentFeeds::MAX_FEEDS {
                return Err(CommandError::BadPayloadLength);
            }
            expect_len(
                payload,
                SetAttachmentFeeds::BYTES + count * AttachmentFeed::BYTES,
            )?;
            let limits =
                [8, 24].map(|at| core::array::from_fn(|slot| read_f32(payload, at + 4 * slot)));
            let feeds: Vec<AttachmentFeed> = (0..count)
                .map(|rank| {
                    let at = SetAttachmentFeeds::BYTES + rank * AttachmentFeed::BYTES;
                    AttachmentFeed {
                        from: payload[at],
                        store: payload[at + 1],
                        targets: payload[at + 2],
                        _pad: 0,
                        rate: read_f32(payload, at + 4),
                    }
                })
                .collect();
            outcome.sanitized +=
                driver.apply_set_attachment_feeds(read_u32(payload, 0), limits, &feeds);
            outcome.applied += 1;
        }
        // ADR-176 D4 : l'usure d'une roue ; NaN garde la valeur, rien ne réveille.
        opcode::SET_WEAR => {
            expect_len(payload, SetWear::BYTES)?;
            driver.apply_set_wear(
                read_handle(payload, 0),
                read_u32(payload, 8) as usize,
                read_f32(payload, 12),
            );
            outcome.applied += 1;
        }
        // ADR-176 D5 : le mouillé de la route sous un véhicule ; NaN garde la valeur, rien ne réveille.
        opcode::SET_WET => {
            expect_len(payload, SetWet::BYTES)?;
            driver.apply_set_wet(read_handle(payload, 0), read_f32(payload, 8));
            outcome.applied += 1;
        }
        // ADR-176 D3, ADR-182 : les réserves d'un véhicule ; NaN garde la valeur, rien ne réveille.
        opcode::SET_ENERGY => {
            expect_len(payload, SetEnergy::BYTES)?;
            driver.apply_set_energy(
                read_handle(payload, 0),
                core::array::from_fn(|rank| read_f32(payload, 8 + 4 * rank)),
            );
            outcome.applied += 1;
        }
        // ADR-174 D5 : un capteur déclaré, posé sur un corps de l'assembly.
        opcode::SET_SENSOR => {
            expect_len(payload, SetSensor::BYTES)?;
            let frame: [f32; 7] = core::array::from_fn(|rank| read_f32(payload, 16 + 4 * rank));
            let size: [f32; 3] = core::array::from_fn(|rank| read_f32(payload, 48 + 4 * rank));
            driver.apply_set_sensor(&SetSensor {
                handle: read_handle(payload, 0),
                index: read_u32(payload, 8),
                body_node: read_u32(payload, 12),
                frame,
                shape: read_u32(payload, 44),
                size,
            });
            outcome.applied += 1;
        }
        // Connus mais non traités *ici* : CREATE_ASSEMBLY est extrait et appliqué
        // par la frontière (ax-ffi, `create_assembly_payloads`), qui seule décode
        // les colliders, compté « reporté » du point de vue d'ax-physics.
        // ANIMATE_ASSEMBLY (ADR-155) : l'animation vit dans la session, que la frontière tient.
        // Déformation (ADR-237) : la session tient les champs.
        opcode::CREATE_ASSEMBLY
        | opcode::ANIMATE_ASSEMBLY
        | opcode::SET_DEFORM_REGIONS
        | opcode::SET_DEFORM_LEVEL
        | opcode::OBSERVE_DEFORM
        | opcode::REFIT_COLLIDERS => {
            outcome.deferred += 1;
        }
        // Inconnu : ignoré, comme les genres d'événements (ADR-113/114).
        _ => outcome.ignored += 1,
    }
    Ok(())
}

/// Décode `SET_PARAMETERS` (ADR-167 D6) : l'en-tête, puis `gear_count` rapports.
fn apply_set_parameters(driver: &mut SimDriver, payload: &[u8]) -> Result<(), CommandError> {
    if payload.len() < SetParameters::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let gears = usize::from(read_u16(payload, SetParameters::GEAR_COUNT_OFFSET));
    expect_len(payload, SetParameters::BYTES + gears * 4)?;
    let value = |rank: usize| read_f32(payload, 8 + 4 * rank);
    let tuning = Tuning {
        torque: value(1),
        max_rpm: value(2),
        final_drive: value(3),
        shift_time: value(4),
        brake_front: value(5),
        brake_rear: value(6),
        handbrake: value(7),
        grip: value(8),
        stiffness: value(9),
        damping: value(10),
        max_angle: value(11),
        drag: value(12),
        downforce_front: value(13),
        downforce_rear: value(14),
        motors: std::array::from_fn(|rank| value(15 + rank)),
        regen: std::array::from_fn(|rank| value(19 + rank)),
        // ADR-204 D2 : la poussée de chaque propulseur, après les couplages.
        thrusters: std::array::from_fn(|rank| value(23 + MAX_COUPLINGS + rank)),
        // ADR-215 D7 : l'équilibre, après les propulseurs.
        balance_assist: value(23 + MAX_COUPLINGS + MAX_THRUSTERS),
        balance_max_torque: value(24 + MAX_COUPLINGS + MAX_THRUSTERS),
        // ADR-219 D9 : la force et l'échelle de vitesse des pattes, après l'équilibre.
        legs_max_force: value(25 + MAX_COUPLINGS + MAX_THRUSTERS),
        legs_speed_scale: value(26 + MAX_COUPLINGS + MAX_THRUSTERS),
        gears: (0..gears)
            .map(|rank| read_f32(payload, SetParameters::BYTES + 4 * rank))
            .collect(),
    };
    let handle = read_handle(payload, 0);
    driver.apply_set_parameters(handle, value(0), &tuning);
    // ADR-188 D5 : le rapport de chaque couplage de l'assembly.
    let ratios: [f32; MAX_COUPLINGS] = std::array::from_fn(|rank| value(23 + rank));
    driver.apply_set_coupling_ratios(handle, &ratios);
    Ok(())
}

/// Décode `SET_WORLD_COLLISION` (ADR-117) et pose la tuile de collision.
fn apply_set_world_collision(driver: &mut SimDriver, payload: &[u8]) -> Result<(), CommandError> {
    if payload.len() < SetWorldCollision::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let dimension = read_u64(payload, 0);
    let section = read_section(payload, 8);
    let box_count = read_u32(payload, 20);
    let material = read_u16(payload, 24);
    let palette_count = read_u16(payload, 26);
    if box_count > MAX_WORLD_TILE_BOXES {
        return Err(CommandError::BadPayloadLength);
    }
    let after = SetWorldCollision::BYTES + box_count as usize * 24;
    // Les boîtes d'abord : un corps trop court est une longueur fausse, quelle que soit la palette.
    if payload.len() < after {
        return Err(CommandError::BadPayloadLength);
    }
    let (palette, ranks) = read_palette(driver, payload, after, palette_count, box_count as usize)?;
    let boxes = read_boxes(&payload[..after], SetWorldCollision::BYTES, box_count)?;
    if palette.is_empty() {
        let contact = driver.material(material);
        driver.set_world_tile(dimension, section, &boxes, contact);
    } else {
        driver.set_world_tile_palette(dimension, section, &boxes, &palette, &ranks);
    }
    Ok(())
}

/// La palette d'une tuile (ADR-180 D1), à partir de `at` : `count` index de matériaux, puis
/// `entries` rangs ; vides sans palette. Le payload finit exactement après eux.
fn read_palette(
    driver: &SimDriver,
    payload: &[u8],
    at: usize,
    count: u16,
    entries: usize,
) -> Result<(Vec<ContactMaterial>, Vec<u8>), CommandError> {
    if count > MAX_TILE_PALETTE {
        return Err(CommandError::InvalidField);
    }
    let expected = if count == 0 {
        at
    } else {
        at + usize::from(count) * 2 + entries
    };
    if payload.len() != expected {
        return Err(CommandError::BadPayloadLength);
    }
    if count == 0 {
        return Ok((Vec::new(), Vec::new()));
    }
    let palette = (0..usize::from(count))
        .map(|rank| driver.material(read_u16(payload, at + rank * 2)))
        .collect();
    let ranks = payload[at + usize::from(count) * 2..].to_vec();
    if ranks.iter().any(|&rank| u16::from(rank) >= count) {
        return Err(CommandError::InvalidField);
    }
    Ok((palette, ranks))
}

/// Décode `SET_WORLD_HEIGHTFIELD` (ADR-117) et pose la tuile champ de hauteurs.
fn apply_set_world_heightfield(driver: &mut SimDriver, payload: &[u8]) -> Result<(), CommandError> {
    if payload.len() < SetWorldHeightfield::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let dimension = read_u64(payload, 0);
    let section = read_section(payload, 8);
    let rows = read_u32(payload, 20);
    let cols = read_u32(payload, 24);
    let material = read_u16(payload, 28);
    let palette_count = read_u16(payload, 30);
    let scale = [
        read_f32(payload, 36),
        read_f32(payload, 40),
        read_f32(payload, 44),
    ];
    // Bornes avant allocation (R-901) : 2 ≤ rows, cols ≤ plafond.
    if !(2..=MAX_WORLD_HEIGHTFIELD_DIM).contains(&rows)
        || !(2..=MAX_WORLD_HEIGHTFIELD_DIM).contains(&cols)
    {
        return Err(CommandError::BadPayloadLength);
    }
    let count = rows as usize * cols as usize;
    let body = SetWorldHeightfield::BYTES;
    let cells = (rows as usize - 1) * (cols as usize - 1);
    if payload.len() < body + count * 4 {
        return Err(CommandError::BadPayloadLength);
    }
    let (palette, ranks) = read_palette(driver, payload, body + count * 4, palette_count, cells)?;
    let mut heights = Vec::with_capacity(count);
    for i in 0..count {
        heights.push(read_f32(payload, body + i * 4));
    }
    let posed = driver.set_world_tile_heightfield(
        dimension,
        section,
        rows,
        cols,
        heights,
        scale,
        driver.material(material),
    );
    if posed && !palette.is_empty() {
        let cells = ranks
            .iter()
            .map(|&rank| palette[usize::from(rank)])
            .collect();
        driver.set_world_tile_cells(dimension, section, rows, cols, scale, cells);
    }
    Ok(())
}

/// Décode `SET_PHYSICS_MATERIALS` (ADR-149) : l'en-tête, puis exactement `count` matériaux
/// DM-07. Le nombre est borné avant allocation (R-901).
fn read_physics_materials(payload: &[u8]) -> Result<Vec<PhysicsMaterial>, CommandError> {
    if payload.len() < SetPhysicsMaterials::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let count = read_u32(payload, 0);
    if count > SetPhysicsMaterials::MAX_COUNT
        || payload.len() != SetPhysicsMaterials::BYTES + count as usize * PhysicsMaterial::BYTES
    {
        return Err(CommandError::BadPayloadLength);
    }
    Ok(payload[SetPhysicsMaterials::BYTES..]
        .chunks_exact(PhysicsMaterial::BYTES)
        .filter_map(PhysicsMaterial::read_le)
        .collect())
}

/// Décode `SET_BODY_FORCES` (ADR-204 D7) : l'en-tête, puis exactement `count` entrées, au plus [`MAX_BODY_FORCES`]
/// (R-901). Une entrée d'un repère inconnu est écartée, comme un opcode inconnu ; un drapeau inconnu est ignoré.
fn read_body_forces(payload: &[u8]) -> Result<Vec<crate::sim::BodyPush>, CommandError> {
    if payload.len() < SetBodyForces::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let count = read_u16(payload, 8);
    if count > MAX_BODY_FORCES {
        return Err(CommandError::InvalidField);
    }
    expect_len(
        payload,
        SetBodyForces::BYTES + usize::from(count) * BodyForce::BYTES,
    )?;
    Ok(payload[SetBodyForces::BYTES..]
        .chunks_exact(BodyForce::BYTES)
        .filter_map(|entry| {
            let local = match entry[2] {
                body_force_frame::WORLD => false,
                body_force_frame::LOCAL => true,
                _ => return None,
            };
            Some(crate::sim::BodyPush {
                body: read_u16(entry, 0),
                local,
                force: read_vec3(entry, 4),
                point: (entry[3] & body_force_flags::AT_POINT != 0).then(|| read_vec3(entry, 16)),
                torque: read_vec3(entry, 28),
            })
        })
        .collect())
}

/// Décode `SET_WORLD_FLUID` (ADR-117, ADR-213 D3) et pose les volumes de fluide, chacun avec sa densité.
fn apply_set_world_fluid(driver: &mut SimDriver, payload: &[u8]) -> Result<(), CommandError> {
    if payload.len() < SetWorldFluid::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let dimension = read_u64(payload, 0);
    let section = read_section(payload, 8);
    let box_count = read_u32(payload, 20);
    if box_count > MAX_WORLD_TILE_BOXES {
        return Err(CommandError::BadPayloadLength);
    }
    let count = box_count as usize;
    if payload.len() != SetWorldFluid::BYTES + count * SetWorldFluid::BOX_BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let boxes: Vec<[f32; 7]> = (0..count)
        .map(|i| {
            let at = SetWorldFluid::BYTES + i * SetWorldFluid::BOX_BYTES;
            std::array::from_fn(|k| read_f32(payload, at + 4 * k))
        })
        .collect();
    driver.set_world_fluid_tile(dimension, section, &boxes);
    Ok(())
}

/// Décode `SET_OBSERVERS` (ADR-123 §2) : les positions monde des joueurs d'une dimension
/// pour ce tick. Borne le compte avant allocation (R-901) et exige la longueur exacte.
fn apply_set_observers(driver: &mut SimDriver, payload: &[u8]) -> Result<(), CommandError> {
    if payload.len() < SetObservers::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let dimension = read_u64(payload, 0);
    let count = read_u32(payload, 8);
    if count > MAX_OBSERVERS {
        return Err(CommandError::BadPayloadLength);
    }
    let count = count as usize;
    if payload.len() != SetObservers::BYTES + count * SetObservers::POSITION_BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let positions: Vec<DVec3> = (0..count)
        .map(|i| {
            let at = SetObservers::BYTES + i * SetObservers::POSITION_BYTES;
            DVec3::new(
                read_f64(payload, at),
                read_f64(payload, at + 8),
                read_f64(payload, at + 16),
            )
        })
        .collect();
    driver.set_observers(dimension, &positions);
    Ok(())
}

/// Décode `SET_ENTITY_PROXIES` (ADR-123 §5) : les proxies des entités vanilla d'une
/// dimension pour ce tick. Borne le compte avant allocation (R-901), exige la longueur
/// exacte et une forme connue ; un proxy aux valeurs inutilisables passe ici et sera
/// ignoré par le monde.
fn apply_set_entity_proxies(driver: &mut SimDriver, payload: &[u8]) -> Result<(), CommandError> {
    if payload.len() < SetEntityProxies::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let dimension = read_u64(payload, 0);
    let count = read_u32(payload, 8);
    if count > MAX_ENTITY_PROXIES {
        return Err(CommandError::BadPayloadLength);
    }
    let count = count as usize;
    if payload.len() != SetEntityProxies::BYTES + count * EntityProxyDesc::BYTES {
        return Err(CommandError::BadPayloadLength);
    }
    let mut proxies = Vec::with_capacity(count);
    for i in 0..count {
        let at = SetEntityProxies::BYTES + i * EntityProxyDesc::BYTES;
        let shape = match payload[at + 52] {
            entity_proxy_shape::BOX => ProxyShape::Box,
            entity_proxy_shape::CAPSULE => ProxyShape::Capsule,
            _ => return Err(CommandError::InvalidField),
        };
        let mass = f32::from(u16::from_le_bytes([payload[at + 54], payload[at + 55]])) / 10.0;
        proxies.push(EntityProxy {
            mass,
            entity: read_u32(payload, at + 48),
            center: DVec3::new(
                read_f64(payload, at),
                read_f64(payload, at + 8),
                read_f64(payload, at + 16),
            ),
            half_extents: [
                read_f32(payload, at + 24),
                read_f32(payload, at + 28),
                read_f32(payload, at + 32),
            ],
            velocity: read_vec3(payload, at + 36),
            shape,
        });
    }
    driver.set_entity_proxies(dimension, proxies);
    Ok(())
}

/// Décode le payload partagé des retraits (`RemoveWorldTile`, ADR-117).
fn read_remove_world_tile(payload: &[u8]) -> Result<(u64, [i32; 3]), CommandError> {
    expect_len(payload, RemoveWorldTile::BYTES)?;
    Ok((read_u64(payload, 0), read_section(payload, 8)))
}

/// Lit `box_count` boîtes `[f32;6]` après l'en-tête, en vérifiant la borne (R-901) et la
/// longueur **exacte** du corps (ADR-117). Un compte nul rend une liste vide — le natif
/// y retire alors la tuile.
fn read_boxes(
    payload: &[u8],
    header: usize,
    box_count: u32,
) -> Result<Vec<[f32; 6]>, CommandError> {
    if box_count > MAX_WORLD_TILE_BOXES {
        return Err(CommandError::BadPayloadLength);
    }
    let count = box_count as usize;
    if payload.len() != header + count * 24 {
        return Err(CommandError::BadPayloadLength);
    }
    let mut boxes = Vec::with_capacity(count);
    for i in 0..count {
        let at = header + i * 24;
        boxes.push([
            read_f32(payload, at),
            read_f32(payload, at + 4),
            read_f32(payload, at + 8),
            read_f32(payload, at + 12),
            read_f32(payload, at + 16),
            read_f32(payload, at + 20),
        ]);
    }
    Ok(boxes)
}

/// Lit le payload d'`ATTACH` (ADR-171 D6), champ à champ, dans sa disposition figée.
fn read_attach(payload: &[u8]) -> Attach {
    let frame = |at: usize| {
        let mut values = [0.0f32; 7];
        for (rank, value) in values.iter_mut().enumerate() {
            *value = read_f32(payload, at + 4 * rank);
        }
        values
    };
    Attach {
        id: read_u32(payload, 0),
        kind: payload[4],
        _pad0: [0; 3],
        a: read_handle(payload, 8),
        a_node: read_u32(payload, 16),
        b_node: read_u32(payload, 20),
        b: read_handle(payload, 24),
        a_frame: frame(32),
        _pad1: 0,
        b_frame: frame(64),
        _pad2: 0,
        world: [
            read_f64(payload, 96),
            read_f64(payload, 104),
            read_f64(payload, 112),
        ],
        max_force: read_f32(payload, 120),
        max_torque: read_f32(payload, 124),
        cone: read_f32(payload, 128),
        length: read_f32(payload, 132),
        min_length: read_f32(payload, 136),
        max_length: read_f32(payload, 140),
        speed: read_f32(payload, 144),
        _pad3: 0,
    }
}

fn expect_len(payload: &[u8], expected: usize) -> Result<(), CommandError> {
    if payload.len() == expected {
        Ok(())
    } else {
        Err(CommandError::BadPayloadLength)
    }
}

fn align_up(value: usize, alignment: usize) -> usize {
    (value + alignment - 1) & !(alignment - 1)
}

fn read_u16(bytes: &[u8], offset: usize) -> u16 {
    u16::from_le_bytes(
        bytes[offset..offset + 2]
            .try_into()
            .expect("borne vérifiée"),
    )
}

/// Une zone de `SET_ENV_ZONES` à `at` (ADR-214 D3) ; `None` pour une forme ou une opération inconnue.
fn read_env_zone(payload: &[u8], at: usize) -> Option<EnvironmentZone> {
    let mask = read_u32(payload, at + 4);
    let ops = read_u32(payload, at + 8);
    let op = |bit: u32| ZoneOp::from_code((ops >> (2 * bit)) & 3);
    let point = |offset: usize| {
        DVec3::new(
            read_f64(payload, at + offset),
            read_f64(payload, at + offset + 8),
            read_f64(payload, at + offset + 16),
        )
    };
    let shape = match read_u32(payload, at) {
        env_zone_shape::BOX => ZoneShape::Box {
            min: point(16),
            max: point(40),
        },
        env_zone_shape::SPHERE => ZoneShape::Sphere {
            center: point(16),
            radius: read_f64(payload, at + 40),
        },
        env_zone_shape::DIMENSION => ZoneShape::Dimension,
        _ => return None,
    };
    let present = |flag: u32| mask & flag != 0;
    let vector = |flag: u32, bit: u32, offset: usize| -> Option<Option<(Vec3, ZoneOp)>> {
        if present(flag) {
            Some(Some((read_vec3(payload, at + offset), op(bit)?)))
        } else {
            Some(None)
        }
    };
    let scalar = |flag: u32, bit: u32, offset: usize| -> Option<Option<(f32, ZoneOp)>> {
        if present(flag) {
            Some(Some((read_f32(payload, at + offset), op(bit)?)))
        } else {
            Some(None)
        }
    };
    Some(EnvironmentZone {
        shape,
        fade: read_f32(payload, at + 12),
        wind: vector(env_zone_mask::WIND, 0, 64)?,
        gravity: vector(env_zone_mask::GRAVITY, 1, 76)?,
        air_density: scalar(env_zone_mask::AIR_DENSITY, 2, 88)?,
        air_temperature: scalar(env_zone_mask::AIR_TEMPERATURE, 3, 92)?,
        grip: scalar(env_zone_mask::GRIP, 4, 96)?,
        gusts: present(env_zone_mask::GUSTS).then(|| Gusts {
            amplitude: read_f32(payload, at + 100),
            length: read_f32(payload, at + 104),
            period: read_f32(payload, at + 108),
            vertical: read_f32(payload, at + 112),
            seed: read_u32(payload, at + 116),
        }),
    })
}

fn read_i32(bytes: &[u8], offset: usize) -> i32 {
    i32::from_le_bytes(
        bytes[offset..offset + 4]
            .try_into()
            .expect("borne vérifiée"),
    )
}

fn read_u32(bytes: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes(
        bytes[offset..offset + 4]
            .try_into()
            .expect("borne vérifiée"),
    )
}

fn read_u64(bytes: &[u8], offset: usize) -> u64 {
    u64::from_le_bytes(
        bytes[offset..offset + 8]
            .try_into()
            .expect("borne vérifiée"),
    )
}

fn read_f32(bytes: &[u8], offset: usize) -> f32 {
    f32::from_le_bytes(
        bytes[offset..offset + 4]
            .try_into()
            .expect("borne vérifiée"),
    )
}

fn read_f64(bytes: &[u8], offset: usize) -> f64 {
    f64::from_le_bytes(
        bytes[offset..offset + 8]
            .try_into()
            .expect("borne vérifiée"),
    )
}

fn read_vec3(bytes: &[u8], offset: usize) -> Vec3 {
    Vec3::new(
        read_f32(bytes, offset),
        read_f32(bytes, offset + 4),
        read_f32(bytes, offset + 8),
    )
}

fn read_handle(bytes: &[u8], offset: usize) -> Handle {
    Handle::new(read_u32(bytes, offset), read_u32(bytes, offset + 4))
}

/// Lit un index de section `[i32; 3]` (petit-boutiste) à `offset`.
fn read_section(bytes: &[u8], offset: usize) -> [i32; 3] {
    [
        read_u32(bytes, offset) as i32,
        read_u32(bytes, offset + 4) as i32,
        read_u32(bytes, offset + 8) as i32,
    ]
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::body::ContactMaterial;
    use crate::body::{BodyId, BodyKind, Shape};
    use crate::config::PhysicsConfig;
    use crate::sim::SimDriver;
    use ax_math::{FloatingOrigin, Vec3};
    use ax_model::dm::commands::{rail_section_kind, ROOT_BODY};
    use ax_model::dm::physics::{combine, NO_MATERIAL};

    fn config() -> PhysicsConfig {
        PhysicsConfig::new(1.0 / 60.0, 4).unwrap()
    }

    /// ADR-243 D4 : les trois multiplicateurs se lisent chacun à sa place, et un payload hors de [0, 16] est refusé et compté
    /// sans rien changer (T-1502). Trois valeurs distinctes : une lecture croisée se verrait.
    #[test]
    fn t1502_les_multiplicateurs_se_lisent_chacun_a_sa_place_et_un_refus_ne_change_rien() {
        let scales = |dimension: u64, deform: f32, health: f32, tear: f32| {
            let mut payload = dimension.to_le_bytes().to_vec();
            payload.extend(f32s(&[deform, health, tear, 0.0]));
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_DAMAGE_SCALES, &payload);
            bytes
        };
        let mut driver = SimDriver::new();
        let outcome = apply_command_stream(&mut driver, &scales(6, 2.0, 3.0, 5.0), 1).unwrap();
        assert_eq!((outcome.applied, outcome.sanitized), (1, 0));
        let key = driver.new_cluster(6, DVec3::ZERO);
        assert_eq!(
            driver.cluster_world(key).unwrap().damage_scales(),
            [2.0, 3.0, 5.0]
        );
        // La dimension se lit à ses huit octets : une autre n'est pas touchée.
        let other = driver.new_cluster(5, DVec3::ZERO);
        assert_eq!(
            driver.cluster_world(other).unwrap().damage_scales(),
            [1.0; 3]
        );
        // Hors bornes : refusé, compté, les mondes gardent leur réglage.
        for bad in [
            (6, 17.0, 1.0, 1.0),
            (6, 1.0, -1.0, 1.0),
            (6, 1.0, 1.0, f32::NAN),
        ] {
            let outcome =
                apply_command_stream(&mut driver, &scales(bad.0, bad.1, bad.2, bad.3), 1).unwrap();
            assert_eq!((outcome.applied, outcome.sanitized), (0, 1), "{bad:?}");
        }
        assert_eq!(
            driver.cluster_world(key).unwrap().damage_scales(),
            [2.0, 3.0, 5.0]
        );
    }

    /// Amorce un flux : l'en-tête de version courante.
    fn stream() -> Vec<u8> {
        let mut bytes = CommandStreamHeader::CURRENT_SCHEMA.to_le_bytes().to_vec();
        bytes.extend_from_slice(&0u32.to_le_bytes());
        bytes
    }

    /// Ajoute une commande, payload rembourré à 8 octets.
    fn push(bytes: &mut Vec<u8>, op: u32, payload: &[u8]) {
        bytes.extend_from_slice(&op.to_le_bytes());
        bytes.extend_from_slice(&(payload.len() as u32).to_le_bytes());
        bytes.extend_from_slice(payload);
        while !bytes.len().is_multiple_of(8) {
            bytes.push(0);
        }
    }

    fn f32s(values: &[f32]) -> Vec<u8> {
        values.iter().flat_map(|v| v.to_le_bytes()).collect()
    }

    /// Crée une dimension et y pose un corps dynamique routable ; rend son id.
    fn body_in(driver: &mut SimDriver, dimension: u64, handle: Handle) -> BodyId {
        let body = driver
            .world_or_create(dimension, config(), FloatingOrigin::new(DVec3::ZERO))
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(0.0, 5.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        driver.register_body(dimension, handle, body, 0);
        body
    }

    /// Un bout de `SET_RAIL_TRACK` : position (f64), tangente, haut, genre.
    fn bout_de_voie(position: [f64; 3], tangent: [f32; 3]) -> Vec<u8> {
        let mut bytes: Vec<u8> = position.iter().flat_map(|v| v.to_le_bytes()).collect();
        bytes.extend(f32s(&tangent));
        bytes.extend(f32s(&[0.0, 1.0, 0.0]));
        bytes.extend_from_slice(&[0; 8]);
        bytes
    }

    /// ADR-218 tranche 3 : une voie de modèle portée par un corps d'une assembly, avec une section ; puis ses seules
    /// commandes. Une commande pour une voie inconnue est écartée ; des drapeaux inconnus ou des commandes avec des bouts
    /// rompent le flux.
    #[test]
    fn adr218_t3_une_voie_de_modele_et_ses_commandes() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        let body = body_in(&mut driver, 0, handle);
        let voie = |flags: u16, count: u16, extra: &[u8], rest: &[u8]| {
            let mut payload = 0u64.to_le_bytes().to_vec();
            payload.extend_from_slice(&7u32.to_le_bytes());
            payload.extend_from_slice(&count.to_le_bytes());
            payload.extend_from_slice(&flags.to_le_bytes());
            payload.extend_from_slice(extra);
            payload.extend_from_slice(rest);
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_RAIL_TRACK, &payload);
            bytes
        };
        let mut extra = handle.index.to_le_bytes().to_vec();
        extra.extend_from_slice(&handle.generation.to_le_bytes());
        extra.extend_from_slice(&0u16.to_le_bytes());
        extra.extend_from_slice(&1u16.to_le_bytes());
        extra.extend_from_slice(&0u32.to_le_bytes());
        let mut ends = bout_de_voie([0.0, -1.0, 0.0], [1.0, 0.0, 0.0]);
        ends.extend(bout_de_voie([8.0, -1.0, 0.0], [1.0, 0.0, 0.0]));
        let mut section = 0u16.to_le_bytes().to_vec();
        section.extend_from_slice(&1u16.to_le_bytes());
        section.extend_from_slice(&[rail_section_kind::BRAKE, 0, 0, 0]);
        section.extend(f32s(&[2.0, 500.0]));
        ends.extend(section);
        let outcome = apply_command_stream(
            &mut driver,
            &voie(rail_track_flags::EXTRA, 2, &extra, &ends),
            1,
        )
        .unwrap();
        assert_eq!(outcome.applied, 1);
        let world = driver.world_or_create(0, config(), FloatingOrigin::new(DVec3::ZERO));
        let id = crate::world::RailTrackId(7);
        assert_eq!(world.rail_sections(id).map(<[_]>::len), Some(1));
        assert!(world.rail_track(id).is_some());
        let _ = body;

        let mut controles = 1u32.to_le_bytes().to_vec();
        controles.extend_from_slice(&NO_RAIL_TRACK.to_le_bytes());
        controles.extend_from_slice(&9u32.to_le_bytes());
        controles.extend_from_slice(&0u32.to_le_bytes());
        let outcome = apply_command_stream(
            &mut driver,
            &voie(rail_track_flags::CONTROLS, 0, &controles, &[]),
            1,
        )
        .unwrap();
        assert_eq!(outcome.applied, 1);
        let world = driver.world_or_create(0, config(), FloatingOrigin::new(DVec3::ZERO));
        assert_eq!(
            world.rail_controls(id),
            Some(crate::world::RailControls {
                active: 1,
                next: [None, Some(crate::world::RailTrackId(9))],
            })
        );
        assert!(apply_command_stream(&mut driver, &voie(1 << 7, 0, &controles, &[]), 1).is_err());
        assert!(apply_command_stream(
            &mut driver,
            &voie(rail_track_flags::CONTROLS, 2, &controles, &[]),
            1
        )
        .is_err());
        let mut inconnue = stream();
        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend_from_slice(&8u32.to_le_bytes());
        payload.extend_from_slice(&0u16.to_le_bytes());
        payload.extend_from_slice(&rail_track_flags::CONTROLS.to_le_bytes());
        payload.extend_from_slice(&controles);
        push(&mut inconnue, opcode::SET_RAIL_TRACK, &payload);
        assert_eq!(
            apply_command_stream(&mut driver, &inconnue, 1)
                .unwrap()
                .sanitized,
            1
        );
    }

    #[test]
    fn adr211_d10_set_assembly_velocity_impose_et_refuse_l_absurde() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        let body = body_in(&mut driver, 0, handle);
        let imposer = |flags: u32, lin: [f32; 3], ang: [f32; 3]| {
            let mut payload = handle.index.to_le_bytes().to_vec();
            payload.extend_from_slice(&handle.generation.to_le_bytes());
            payload.extend_from_slice(&flags.to_le_bytes());
            payload.extend(f32s(&lin));
            payload.extend(f32s(&ang));
            payload.extend_from_slice(&0u32.to_le_bytes());
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_ASSEMBLY_VELOCITY, &payload);
            bytes
        };
        let sortie = apply_command_stream(
            &mut driver,
            &imposer(
                assembly_velocity_flags::ALL,
                [3.0, 0.0, 0.0],
                [0.0, 1.0, 0.0],
            ),
            1,
        )
        .unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (1, 0));
        let world = driver.world_mut(0).unwrap();
        assert_eq!(world.velocity(body), Some(Vec3::new(3.0, 0.0, 0.0)));
        assert_eq!(world.angular_velocity(body), Some(Vec3::new(0.0, 1.0, 0.0)));
        for (flags, lin) in [
            (0, [1.0, 0.0, 0.0]),
            (4, [1.0, 0.0, 0.0]),
            (assembly_velocity_flags::LINEAR, [f32::NAN, 0.0, 0.0]),
        ] {
            let sortie =
                apply_command_stream(&mut driver, &imposer(flags, lin, [0.0; 3]), 1).unwrap();
            assert_eq!((sortie.applied, sortie.sanitized), (0, 1), "{flags}");
        }
    }

    #[test]
    fn adr211_d6_set_speed_limit_regle_chaque_corps_et_refuse_l_absurde() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        let body = body_in(&mut driver, 0, handle);
        let limite = |valeur: f32| {
            let mut payload = handle.index.to_le_bytes().to_vec();
            payload.extend_from_slice(&handle.generation.to_le_bytes());
            payload.extend_from_slice(&valeur.to_le_bytes());
            payload.extend_from_slice(&0u32.to_le_bytes());
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_SPEED_LIMIT, &payload);
            bytes
        };
        let sortie = apply_command_stream(&mut driver, &limite(3400.0), 1).unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (1, 0));
        let bornes = driver.world_mut(0).unwrap().velocity_limits(body);
        assert_eq!(
            bornes,
            (3400.0, 100.0),
            "la linéaire suit, l'angulaire de R-180 reste"
        );
        for absurde in [f32::NAN, 0.0, -5.0, f32::INFINITY] {
            let sortie = apply_command_stream(&mut driver, &limite(absurde), 1).unwrap();
            assert_eq!((sortie.applied, sortie.sanitized), (0, 1), "{absurde}");
        }
        assert_eq!(driver.world_mut(0).unwrap().velocity_limits(body).0, 3400.0);
        let mut court = stream();
        push(&mut court, opcode::SET_SPEED_LIMIT, &[0u8; 8]);
        assert!(
            apply_command_stream(&mut driver, &court, 1).is_err(),
            "taille fausse"
        );
    }

    #[test]
    fn set_dimension_env_cree_et_regle() {
        let mut driver = SimDriver::new();
        let mut payload = 0u64.to_le_bytes().to_vec(); // dimension 0
        payload.extend(f32s(&[0.0, -5.0, 0.0])); // gravity
        payload.extend(f32s(&[3.0, 0.0, 0.0])); // wind
        payload.extend(f32s(&[10.0, 2.0])); // fluid_surface, fluid_density
        payload.extend_from_slice(&dimension_env_flags::FLUID_PRESENT.to_le_bytes()); // flags
        payload.resize(SetDimensionEnv::BYTES, 0); // remplissage final
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_DIMENSION_ENV, &payload);

        let outcome = apply_command_stream(&mut driver, &bytes, 1).unwrap();
        assert_eq!(
            outcome,
            CommandOutcome {
                applied: 1,
                deferred: 0,
                ignored: 0,
                sanitized: 0,
            }
        );
        assert_eq!(driver.dimension_count(), 1);
        let world = driver.world_mut(0).unwrap();
        assert_eq!(world.wind(), Vec3::new(3.0, 0.0, 0.0));
        assert!(world
            .fluid()
            .is_some_and(|f| f.surface_y == 10.0 && f.density == 2.0));
    }

    /// Une zone de `SET_ENV_ZONES` : une boîte de (0, 0, 0) à (10, 10, 10), un vent ajouté et une gravité remplacée.
    fn zone_octets(shape: u32, ops: u32, gravity_y: f32) -> Vec<u8> {
        let mut zone = shape.to_le_bytes().to_vec();
        zone.extend_from_slice(&(env_zone_mask::WIND | env_zone_mask::GRAVITY).to_le_bytes());
        zone.extend_from_slice(&ops.to_le_bytes());
        zone.extend(f32s(&[2.0])); // fondu
        for v in [0.0f64, 0.0, 0.0, 10.0, 10.0, 10.0] {
            zone.extend_from_slice(&v.to_le_bytes());
        }
        zone.extend(f32s(&[4.0, 0.0, 0.0])); // vent
        zone.extend(f32s(&[0.0, gravity_y, 0.0])); // gravité
        zone.resize(EnvZoneDesc::BYTES, 0);
        zone
    }

    #[test]
    fn adr214_set_env_zones_pose_les_zones_et_refuse_une_zone_hors_bornes() {
        let commande = |zones: &[Vec<u8>]| {
            let mut payload = 3u64.to_le_bytes().to_vec();
            payload.extend_from_slice(&(zones.len() as u32).to_le_bytes());
            payload.extend_from_slice(&0u32.to_le_bytes());
            for zone in zones {
                payload.extend_from_slice(zone);
            }
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_ENV_ZONES, &payload);
            bytes
        };
        let mut driver = SimDriver::new();
        driver.apply_dimension_env(3, Vec3::new(0.0, -9.81, 0.0), Vec3::ZERO, None);
        // Le vent ajouté (op 1), la gravité remplacée (op 0, deux bits plus haut).
        let outcome = apply_command_stream(
            &mut driver,
            &commande(&[zone_octets(env_zone_shape::BOX, 1, -1.62)]),
            1,
        )
        .unwrap();
        assert_eq!(outcome.applied, 1);
        let world = driver.world_mut(3).unwrap();
        assert_eq!(world.zones().len(), 1);
        let zone = world.zones()[0];
        assert_eq!(zone.wind, Some((Vec3::new(4.0, 0.0, 0.0), ZoneOp::Add)));
        assert_eq!(
            zone.gravity,
            Some((Vec3::new(0.0, -1.62, 0.0), ZoneOp::Replace))
        );
        assert_eq!(zone.air_density, None);
        let lu = world.environment_at(Vec3::new(5.0, 5.0, 5.0));
        assert_eq!(lu.wind, Vec3::new(4.0, 0.0, 0.0));
        assert_eq!(lu.gravity, Vec3::new(0.0, -1.62, 0.0));
        assert_eq!(
            world.environment_at(Vec3::new(50.0, 5.0, 5.0)).gravity,
            Vec3::new(0.0, -9.81, 0.0)
        );

        // Une gravité hors bornes refuse toute la commande ; les zones d'avant restent.
        let outcome = apply_command_stream(
            &mut driver,
            &commande(&[
                zone_octets(env_zone_shape::BOX, 1, -1.62),
                zone_octets(env_zone_shape::BOX, 1, -80.0),
            ]),
            1,
        )
        .unwrap();
        assert_eq!((outcome.applied, outcome.sanitized), (0, 1));
        assert_eq!(driver.world_mut(3).unwrap().zones().len(), 1);
        // Une forme ou une opération inconnue aussi.
        let outcome =
            apply_command_stream(&mut driver, &commande(&[zone_octets(9, 1, -1.62)]), 1).unwrap();
        assert_eq!(outcome.sanitized, 1);
        let outcome = apply_command_stream(
            &mut driver,
            &commande(&[zone_octets(env_zone_shape::BOX, 3, -1.62)]),
            1,
        )
        .unwrap();
        assert_eq!(outcome.sanitized, 1);
        // Un compte qui ne dit pas la longueur est une faute de flux.
        let mut faux = 3u64.to_le_bytes().to_vec();
        faux.extend_from_slice(&2u32.to_le_bytes());
        faux.extend_from_slice(&0u32.to_le_bytes());
        faux.extend_from_slice(&zone_octets(env_zone_shape::BOX, 1, -1.62));
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_ENV_ZONES, &faux);
        assert!(apply_command_stream(&mut driver, &bytes, 1).is_err());
        // Zéro zone les retire, et les grappes à naître ne les ont plus.
        assert_eq!(
            apply_command_stream(&mut driver, &commande(&[]), 1)
                .unwrap()
                .applied,
            1
        );
        assert!(driver.world_mut(3).unwrap().zones().is_empty());
    }

    #[test]
    fn adr214_set_dimension_env_porte_les_rafales_et_set_env_clock_recale_leur_horloge() {
        let commande = |amplitude: f32, drapeaux: u32| {
            let mut payload = 2u64.to_le_bytes().to_vec(); // dimension 2
            payload.extend(f32s(&[0.0, -9.81, 0.0])); // gravity
            payload.extend(f32s(&[1.0, 0.0, 0.0])); // wind
            payload.extend(f32s(&[0.0, 0.0])); // fluide absent
            payload.extend_from_slice(&drapeaux.to_le_bytes());
            payload.extend(f32s(&[0.0, 0.0, 0.0, 0.0])); // air absent
            payload.extend(f32s(&[amplitude, 48.0, 6.0, 0.3])); // rafales
            payload.extend_from_slice(&7u32.to_le_bytes()); // graine
            assert_eq!(payload.len(), SetDimensionEnv::BYTES);
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_DIMENSION_ENV, &payload);
            bytes
        };
        let mut driver = SimDriver::new();
        let outcome = apply_command_stream(
            &mut driver,
            &commande(4.0, dimension_env_flags::GUSTS_PRESENT),
            1,
        )
        .unwrap();
        assert_eq!(outcome.applied, 1);
        let attendu = Gusts {
            amplitude: 4.0,
            length: 48.0,
            period: 6.0,
            vertical: 0.3,
            seed: 7,
        };
        assert_eq!(driver.world_mut(2).unwrap().gusts(), Some(attendu));

        // Hors bornes : refusé entier, les rafales d'avant restent.
        let outcome = apply_command_stream(
            &mut driver,
            &commande(-1.0, dimension_env_flags::GUSTS_PRESENT),
            1,
        )
        .unwrap();
        assert_eq!((outcome.applied, outcome.sanitized), (0, 1));
        assert_eq!(driver.world_mut(2).unwrap().gusts(), Some(attendu));

        // L'horloge : le tick du serveur, en secondes de 1/20.
        let mut horloge = 2u64.to_le_bytes().to_vec();
        horloge.extend_from_slice(&4_000u64.to_le_bytes());
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_ENV_CLOCK, &horloge);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_mut(2).unwrap().gust_time(), 200.0);
        let mut court = stream();
        push(&mut court, opcode::SET_ENV_CLOCK, &[0u8; 8]);
        assert!(
            apply_command_stream(&mut driver, &court, 1).is_err(),
            "longueur fausse refusée"
        );

        // Sans le drapeau, plus de rafales.
        assert_eq!(
            apply_command_stream(&mut driver, &commande(4.0, 0), 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_mut(2).unwrap().gusts(), None);
    }

    #[test]
    fn adr214_set_dimension_env_porte_l_air_et_refuse_un_air_hors_bornes() {
        let commande = |densite: f32, hauteur: f32, drapeaux: u32| {
            let mut payload = 2u64.to_le_bytes().to_vec(); // dimension 2
            payload.extend(f32s(&[0.0, -3.7, 0.0])); // gravity
            payload.extend(f32s(&[1.0, 0.0, 2.0])); // wind
            payload.extend(f32s(&[0.0, 0.0])); // fluide absent
            payload.extend_from_slice(&drapeaux.to_le_bytes());
            payload.extend(f32s(&[densite, 63.0, hauteur, 250.0])); // air
            payload.resize(SetDimensionEnv::BYTES, 0);
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_DIMENSION_ENV, &payload);
            bytes
        };
        let mut driver = SimDriver::new();
        let outcome = apply_command_stream(
            &mut driver,
            &commande(0.02, 11_100.0, dimension_env_flags::AIR_PRESENT),
            1,
        )
        .unwrap();
        assert_eq!(outcome.applied, 1);
        let world = driver.world_mut(2).unwrap();
        assert_eq!(
            world.air(),
            Some(AirEnvironment {
                density: 0.02,
                reference_y: 63.0,
                scale_height: 11_100.0,
                temperature: 250.0,
            })
        );
        assert_eq!(world.air_density_at(Vec3::new(0.0, 63.0, 0.0)), 0.02);

        // Hors bornes : refusé entier, l'air d'avant reste.
        let outcome = apply_command_stream(
            &mut driver,
            &commande(0.02, 0.0, dimension_env_flags::AIR_PRESENT),
            1,
        )
        .unwrap();
        assert_eq!((outcome.applied, outcome.sanitized), (0, 1));
        assert_eq!(
            driver.world_mut(2).unwrap().air().map(|air| air.density),
            Some(0.02)
        );

        // Sans le drapeau, l'air standard revient, quels que soient les octets.
        let outcome = apply_command_stream(&mut driver, &commande(-5.0, 0.0, 0), 1).unwrap();
        assert_eq!(outcome.applied, 1);
        let world = driver.world_mut(2).unwrap();
        assert_eq!(world.air(), None);
        assert_eq!(world.air_density_at(Vec3::new(0.0, 900.0, 0.0)), 1.225);
    }

    #[test]
    fn adr207_set_distance_scale_regle_la_dimension_et_refuse_ce_qui_est_hors_bornes() {
        let mut driver = SimDriver::new();
        let commande = |echelle: f32, near: f32, far: f32, axes: u32| {
            let mut payload = 3u64.to_le_bytes().to_vec();
            payload.extend(f32s(&[echelle, near, far]));
            payload.extend(axes.to_le_bytes());
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_DISTANCE_SCALE, &payload);
            bytes
        };
        let sortie = apply_command_stream(&mut driver, &commande(10.0, 16.0, 64.0, 0), 1).unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (1, 0));
        let regle = driver.distance_scale(3);
        assert_eq!(
            (regle.scale(), regle.axes(), regle.near(), regle.far()),
            (10.0, ScaleAxes::Horizontal, 16.0, 64.0)
        );
        // Les trois axes.
        apply_command_stream(&mut driver, &commande(100.0, 8.0, 32.0, 1), 1).unwrap();
        assert_eq!(driver.distance_scale(3).axes(), ScaleAxes::All);
        // Hors bornes : refusé, le réglage reste.
        for refus in [
            commande(0.5, 16.0, 64.0, 0),
            commande(20_000.0, 16.0, 64.0, 0),
            commande(10.0, 64.0, 16.0, 0),
        ] {
            let sortie = apply_command_stream(&mut driver, &refus, 1).unwrap();
            assert_eq!((sortie.applied, sortie.sanitized), (0, 1));
        }
        assert_eq!(driver.distance_scale(3).scale(), 100.0);
        // Une échelle de 1 retire le réglage.
        apply_command_stream(&mut driver, &commande(1.0, 16.0, 64.0, 0), 1).unwrap();
        assert!(driver.distance_scale(3).is_none());
        // Un payload de la mauvaise taille est refusé.
        let mut court = stream();
        push(&mut court, opcode::SET_DISTANCE_SCALE, &[0u8; 8]);
        assert!(apply_command_stream(&mut driver, &court, 1).is_err());
    }

    #[test]
    fn a181_set_assembly_distance_scale_regle_retire_et_refuse() {
        use ax_model::dm::commands::assembly_distance_scale_flags as drapeaux;
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        let _ = body_in(&mut driver, 0, handle);
        let commande = |cible: Handle, echelle: f32, near: f32, far: f32, flags: u32| {
            let mut payload = cible.index.to_le_bytes().to_vec();
            payload.extend_from_slice(&cible.generation.to_le_bytes());
            payload.extend(f32s(&[echelle, near, far]));
            payload.extend(flags.to_le_bytes());
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_ASSEMBLY_DISTANCE_SCALE, &payload);
            bytes
        };
        let sortie =
            apply_command_stream(&mut driver, &commande(handle, 10.0, 16.0, 64.0, 0), 1).unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (1, 0));
        let regle = driver.assembly_own_distance_scale(handle).expect("réglée");
        assert_eq!(
            (regle.scale(), regle.axes(), regle.near(), regle.far()),
            (10.0, ScaleAxes::Horizontal, 16.0, 64.0)
        );
        // Les trois axes ; une échelle de 1 est un réglage (l'exemption), pas un retrait.
        apply_command_stream(
            &mut driver,
            &commande(handle, 1.0, 8.0, 32.0, drapeaux::ALL_AXES),
            1,
        )
        .unwrap();
        let regle = driver.assembly_own_distance_scale(handle).expect("réglée");
        assert_eq!((regle.scale(), regle.axes()), (1.0, ScaleAxes::All));
        // Hors bornes, drapeau inconnu, assembly inconnue : refusés, le réglage reste.
        for refus in [
            commande(handle, 0.5, 16.0, 64.0, 0),
            commande(handle, 20_000.0, 16.0, 64.0, 0),
            commande(handle, 10.0, 64.0, 16.0, 0),
            commande(handle, 10.0, 16.0, 64.0, 8),
            commande(Handle::new(9, 1), 10.0, 16.0, 64.0, 0),
        ] {
            let sortie = apply_command_stream(&mut driver, &refus, 1).unwrap();
            assert_eq!((sortie.applied, sortie.sanitized), (0, 1));
        }
        assert_eq!(
            driver
                .assembly_own_distance_scale(handle)
                .map(|r| r.scale()),
            Some(1.0)
        );
        // Le retrait : les autres champs ne sont pas lus.
        let sortie = apply_command_stream(
            &mut driver,
            &commande(handle, 0.0, 0.0, 0.0, drapeaux::CLEAR),
            1,
        )
        .unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (1, 0));
        assert_eq!(driver.assembly_own_distance_scale(handle), None);
        let mut court = stream();
        push(&mut court, opcode::SET_ASSEMBLY_DISTANCE_SCALE, &[0u8; 8]);
        assert!(apply_command_stream(&mut driver, &court, 1).is_err());
    }

    #[test]
    fn adr207_set_terrain_columns_pose_retire_et_refuse() {
        let mut driver = SimDriver::new();
        let commande = |flags: u16, colonnes: &[[i32; 4]]| {
            let mut payload = 3u64.to_le_bytes().to_vec();
            payload.extend(u16::try_from(colonnes.len()).unwrap().to_le_bytes());
            payload.extend(flags.to_le_bytes());
            payload.extend(0u32.to_le_bytes());
            for colonne in colonnes {
                for valeur in colonne {
                    payload.extend(valeur.to_le_bytes());
                }
            }
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_TERRAIN_COLUMNS, &payload);
            bytes
        };
        let sortie = apply_command_stream(
            &mut driver,
            &commande(0, &[[0, 0, -64, 70], [1, -2, -64, 90]]),
            1,
        )
        .unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (1, 0));
        assert_eq!(driver.terrain_columns(3), 2);
        // Une colonne vide retire celle de son chunk ; une hors bornes est refusée seule.
        let sortie = apply_command_stream(
            &mut driver,
            &commande(0, &[[1, -2, 0, 0], [2_000_000, 0, 0, 10]]),
            1,
        )
        .unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (1, 1));
        assert_eq!(driver.terrain_columns(3), 1);
        // CLEAR retire tout avant de poser.
        apply_command_stream(
            &mut driver,
            &commande(terrain_columns_flags::CLEAR, &[[5, 5, 0, 10]]),
            1,
        )
        .unwrap();
        assert_eq!(driver.terrain_columns(3), 1);
        apply_command_stream(&mut driver, &commande(terrain_columns_flags::CLEAR, &[]), 1).unwrap();
        assert_eq!(driver.terrain_columns(3), 0);
        // Un drapeau inconnu refuse la commande entière.
        let sortie = apply_command_stream(&mut driver, &commande(2, &[[0, 0, 0, 10]]), 1).unwrap();
        assert_eq!((sortie.applied, sortie.sanitized), (0, 1));
        assert_eq!(driver.terrain_columns(3), 0);
        // Une longueur qui ne dit pas le compte, ou un compte au-delà de la borne, est refusée.
        let mut court = commande(0, &[[0, 0, 0, 10]]);
        court.truncate(court.len() - 4);
        assert!(apply_command_stream(&mut driver, &court, 1).is_err());
        let mut trop = 3u64.to_le_bytes().to_vec();
        trop.extend((MAX_TERRAIN_COLUMNS + 1).to_le_bytes());
        trop.extend([0u8; 6]);
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_TERRAIN_COLUMNS, &trop);
        assert!(apply_command_stream(&mut driver, &bytes, 1).is_err());
    }

    #[test]
    fn apply_impulse_change_la_vitesse() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        let ball = body_in(&mut driver, 0, handle);
        let mut payload = handle.index.to_le_bytes().to_vec();
        payload.extend_from_slice(&handle.generation.to_le_bytes());
        payload.extend(f32s(&[0.0, 10.0, 0.0])); // vector (vers le haut)
        payload.extend(f32s(&[0.0, 0.0, 0.0])); // point
        payload.extend_from_slice(&0u32.to_le_bytes()); // at_point = faux
        payload.extend_from_slice(&ROOT_BODY.to_le_bytes()); // le corps racine (ADR-204 D7)
        payload.extend_from_slice(&0u16.to_le_bytes());
        assert_eq!(payload.len(), ApplyForce::BYTES);
        let mut bytes = stream();
        push(&mut bytes, opcode::APPLY_IMPULSE, &payload);

        apply_command_stream(&mut driver, &bytes, 1).unwrap();
        let velocity = driver.world_mut(0).unwrap().velocity(ball).unwrap();
        assert!(
            velocity.y > 5.0,
            "l'impulsion accélère vers le haut : {}",
            velocity.y
        );
    }

    #[test]
    fn adr183_apply_force_et_apply_torque_sont_tenues_au_prochain_pas() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        let ball = body_in(&mut driver, 0, handle);
        let payload = |vecteur: [f32; 3]| {
            let mut octets = handle.index.to_le_bytes().to_vec();
            octets.extend_from_slice(&handle.generation.to_le_bytes());
            octets.extend(f32s(&vecteur));
            octets.extend(f32s(&[0.0, 0.0, 0.0]));
            octets.extend_from_slice(&0u32.to_le_bytes());
            octets.extend_from_slice(&ROOT_BODY.to_le_bytes());
            octets.extend_from_slice(&0u16.to_le_bytes());
            octets
        };
        let mut bytes = stream();
        push(
            &mut bytes,
            opcode::APPLY_FORCE,
            &payload([0.0, 100_000.0, 0.0]),
        );
        push(
            &mut bytes,
            opcode::APPLY_TORQUE,
            &payload([0.0, 1_000.0, 0.0]),
        );
        let outcome = apply_command_stream(&mut driver, &bytes, 2).unwrap();
        assert_eq!(
            (outcome.applied, outcome.deferred, outcome.ignored),
            (2, 0, 0)
        );
        driver.advance_all(0.05);
        let world = driver.world_mut(0).unwrap();
        assert!(
            world.velocity(ball).unwrap().y > 1.0,
            "la force pousse vers le haut"
        );
        assert!(
            world.angular_velocity(ball).unwrap().y > 0.1,
            "le couple fait tourner"
        );
    }

    #[test]
    fn adr192_d5_set_piloted_se_lit_et_tient_la_pilotee_en_safe() {
        let mut driver = SimDriver::with_settings(crate::sim::SimSettings {
            sim_budget_ns: 1_000,
            ..crate::sim::SimSettings::default()
        });
        let handle = Handle::new(5, 1);
        body_in(&mut driver, 0, handle);
        // Douze fenêtres en dépassement : le palier `SAFE`.
        for _ in 0..12 * crate::governor::WINDOW_TICKS {
            driver.record_tick_duration(2_000);
        }
        let mut figees = |pilote: u32| {
            let mut payload = handle.index.to_le_bytes().to_vec();
            payload.extend_from_slice(&handle.generation.to_le_bytes());
            payload.extend_from_slice(&pilote.to_le_bytes());
            payload.extend_from_slice(&0u32.to_le_bytes());
            assert_eq!(payload.len(), SetPiloted::BYTES);
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_PILOTED, &payload);
            driver.begin_tick();
            assert_eq!(
                apply_command_stream(&mut driver, &bytes, 1)
                    .unwrap()
                    .applied,
                1
            );
            driver.set_observers(0, &[ax_math::DVec3::ZERO]);
            driver.manage_activity().safe_held
        };
        assert_eq!(figees(1), 0, "conduite, elle reste simulée");
        assert_eq!(figees(0), 1, "quittée, elle se fige");
    }

    #[test]
    fn adr183_d3_set_frozen_se_lit_et_fige() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        body_in(&mut driver, 0, handle);
        let figer = |figee: u32| {
            let mut payload = handle.index.to_le_bytes().to_vec();
            payload.extend_from_slice(&handle.generation.to_le_bytes());
            payload.extend_from_slice(&figee.to_le_bytes());
            payload.extend_from_slice(&0u32.to_le_bytes());
            assert_eq!(payload.len(), SetFrozen::BYTES);
            let mut bytes = stream();
            push(&mut bytes, opcode::SET_FROZEN, &payload);
            bytes
        };
        let outcome = apply_command_stream(&mut driver, &figer(1), 1).unwrap();
        assert_eq!(outcome.applied, 1);
        let place = driver.collect_states()[0].position;
        driver.advance_all(0.5);
        assert_eq!(driver.collect_states()[0].position, place, "figé");
        apply_command_stream(&mut driver, &figer(0), 1).unwrap();
        driver.advance_all(0.5);
        assert!(
            driver.collect_states()[0].position[1] < place[1],
            "il tombe"
        );
    }

    #[test]
    fn adr183_d2_move_assembly_se_lit_et_deplace() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(5, 1);
        body_in(&mut driver, 0, handle);
        let mut payload = handle.index.to_le_bytes().to_vec();
        payload.extend_from_slice(&handle.generation.to_le_bytes());
        for coordonnee in [30.0f64, 12.0, -4.0] {
            payload.extend_from_slice(&coordonnee.to_le_bytes());
        }
        payload.extend(f32s(&[0.0, 0.0, 0.0, 1.0]));
        payload.extend_from_slice(&1u32.to_le_bytes());
        payload.extend_from_slice(&0u32.to_le_bytes());
        assert_eq!(payload.len(), MoveAssembly::BYTES);
        let mut bytes = stream();
        push(&mut bytes, opcode::MOVE_ASSEMBLY, &payload);
        let outcome = apply_command_stream(&mut driver, &bytes, 1).unwrap();
        assert_eq!(outcome.applied, 1);
        let etat = driver.collect_states()[0];
        assert!(
            (etat.position[0] - 30.0).abs() < 1.0e-3 && (etat.position[2] + 4.0).abs() < 1.0e-3
        );
    }

    #[test]
    fn remove_assembly_retire_le_corps() {
        let mut driver = SimDriver::new();
        let handle = Handle::new(9, 1);
        body_in(&mut driver, 0, handle);
        assert_eq!(driver.world_mut(0).unwrap().body_count(), 1);
        let mut payload = handle.index.to_le_bytes().to_vec();
        payload.extend_from_slice(&handle.generation.to_le_bytes());
        let mut bytes = stream();
        push(&mut bytes, opcode::REMOVE_ASSEMBLY, &payload);

        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_mut(0).unwrap().body_count(), 0);
    }

    #[test]
    fn opcodes_inconnu_et_differe_sont_comptes() {
        let mut driver = SimDriver::new();
        let mut bytes = stream();
        push(&mut bytes, opcode::CREATE_ASSEMBLY, &[0u8; 8]); // différé (C-32)
        push(&mut bytes, 9999, &[0u8; 8]); // inconnu
        let outcome = apply_command_stream(&mut driver, &bytes, 2).unwrap();
        assert_eq!(
            outcome,
            CommandOutcome {
                applied: 0,
                deferred: 1,
                ignored: 1,
                sanitized: 0,
            }
        );
    }

    #[test]
    fn un_flux_fautif_est_refuse() {
        let mut driver = SimDriver::new();
        // Mauvaise version.
        let mut bad_schema = 99u32.to_le_bytes().to_vec();
        bad_schema.extend_from_slice(&0u32.to_le_bytes());
        assert_eq!(
            apply_command_stream(&mut driver, &bad_schema, 0),
            Err(CommandError::UnsupportedSchema)
        );
        // Tronqué : annonce une commande, mais pas de contenu.
        assert_eq!(
            apply_command_stream(&mut driver, &stream(), 1),
            Err(CommandError::Truncated)
        );
        // Mauvaise taille de payload pour un opcode connu.
        let mut bytes = stream();
        push(&mut bytes, opcode::REMOVE_ASSEMBLY, &[0u8; 4]); // 4 au lieu de 8
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1),
            Err(CommandError::BadPayloadLength)
        );
    }

    /// Sérialise un index de section `[i32; 3]`.
    fn section_bytes(section: [i32; 3]) -> Vec<u8> {
        section.iter().flat_map(|v| v.to_le_bytes()).collect()
    }

    /// Les 8 octets de matériau d'un en-tête de tuile (ADR-149) : index, puis réservés.
    fn material_fields(index: u16) -> Vec<u8> {
        let mut out = index.to_le_bytes().to_vec();
        out.extend([0u8; 6]);
        out
    }

    /// Un matériau DM-07 dont tout est à zéro, sauf le frottement.
    fn materiau(friction: f32) -> PhysicsMaterial {
        PhysicsMaterial {
            friction,
            ..PhysicsMaterial::read_le(&[0; PhysicsMaterial::BYTES]).expect("120 octets")
        }
    }

    /// Le payload de `SET_PHYSICS_MATERIALS` (ADR-149) : en-tête, puis les matériaux.
    fn materials_payload(materials: &[PhysicsMaterial]) -> Vec<u8> {
        let mut payload = (materials.len() as u32).to_le_bytes().to_vec();
        payload.extend(0u32.to_le_bytes());
        for material in materials {
            material.write_le(&mut payload);
        }
        payload
    }

    fn appliquer(
        driver: &mut SimDriver,
        op: u32,
        payload: &[u8],
    ) -> Result<CommandOutcome, CommandError> {
        let mut bytes = stream();
        push(&mut bytes, op, payload);
        apply_command_stream(driver, &bytes, 1)
    }

    #[test]
    fn adr149_set_physics_materials_remplace_la_table() {
        let mut driver = SimDriver::new();
        let premier = materiau(0.3);
        let second = PhysicsMaterial {
            friction_combine: combine::MAX,
            ..materiau(1.2)
        };
        let payload = materials_payload(&[premier, second]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_PHYSICS_MATERIALS, &payload)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.material(0), ContactMaterial::from_table(&premier, 0));
        assert_eq!(driver.material(1), ContactMaterial::from_table(&second, 1));
        assert_eq!(
            driver.material(2),
            ContactMaterial::unresolved(2),
            "hors table"
        );

        // Un octet de moins : refusé, et la table reste celle d'avant.
        let mut court = payload.clone();
        court.truncate(court.len() - 1);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_PHYSICS_MATERIALS, &court),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(driver.material(1), ContactMaterial::from_table(&second, 1));
    }

    #[test]
    fn adr149_une_table_au_dela_de_u16_est_refusee() {
        // 0xFFFF dit « aucun matériau » : 65 535 entrées au plus, d'index 0 à 0xFFFE.
        let materials = vec![materiau(0.5); 0x1_0000];
        assert_eq!(
            appliquer(
                &mut SimDriver::new(),
                opcode::SET_PHYSICS_MATERIALS,
                &materials_payload(&materials)
            ),
            Err(CommandError::BadPayloadLength)
        );
        let mut driver = SimDriver::new();
        let payload = materials_payload(&materials[..0xFFFF]);
        assert!(appliquer(&mut driver, opcode::SET_PHYSICS_MATERIALS, &payload).is_ok());
        assert_eq!(driver.material(0xFFFE).index, 0xFFFE);
        assert_eq!(driver.material(0xFFFE).friction, 0.5);
    }

    #[test]
    fn adr149_une_tuile_prend_le_materiau_de_son_index() {
        let mut driver = SimDriver::new();
        let sol = materiau(0.9);
        driver.set_physics_materials(&[materiau(0.1), sol]);

        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend(section_bytes([0, 0, 0]));
        payload.extend(1u32.to_le_bytes());
        payload.extend(material_fields(1));
        payload.extend(f32s(&[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]));
        appliquer(&mut driver, opcode::SET_WORLD_COLLISION, &payload).unwrap();
        let tuile = driver.world_tile_body(0, [0, 0, 0]).expect("tuile");
        assert_eq!(
            driver.world_mut(0).unwrap().body_materials(tuile),
            vec![ContactMaterial::from_table(&sol, 1)]
        );

        let mut champ = 0u64.to_le_bytes().to_vec();
        champ.extend(section_bytes([1, 0, 0]));
        champ.extend(2u32.to_le_bytes());
        champ.extend(2u32.to_le_bytes());
        champ.extend(material_fields(1));
        champ.extend(f32s(&[16.0, 1.0, 16.0]));
        champ.extend(f32s(&[1.0, 1.0, 1.0, 1.0]));
        appliquer(&mut driver, opcode::SET_WORLD_HEIGHTFIELD, &champ).unwrap();
        let tuile = driver.world_tile_body(0, [1, 0, 0]).expect("champ");
        assert_eq!(
            driver.world_mut(0).unwrap().body_materials(tuile),
            vec![ContactMaterial::from_table(&sol, 1)]
        );
    }

    /// Le payload d'une tuile en boîtes à palette (ADR-180) : trois boîtes, la palette, les rangs.
    fn tuile_a_palette(count: u16, palette: &[u16], ranks: &[u8]) -> Vec<u8> {
        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend(section_bytes([0, 0, 0]));
        payload.extend(3u32.to_le_bytes());
        payload.extend(NO_MATERIAL.to_le_bytes());
        payload.extend(count.to_le_bytes());
        payload.extend(0u32.to_le_bytes());
        for x in [0.0, 4.0, 8.0] {
            payload.extend(f32s(&[x, 0.0, 0.0, x + 4.0, 1.0, 16.0]));
        }
        for index in palette {
            payload.extend(index.to_le_bytes());
        }
        payload.extend(ranks);
        payload
    }

    #[test]
    fn adr180_chaque_boite_prend_le_materiau_de_son_rang() {
        let mut driver = SimDriver::new();
        let sols = [materiau(0.1), materiau(0.9), materiau(0.4)];
        driver.set_physics_materials(&sols);
        let payload = tuile_a_palette(2, &[1, 2], &[1, 0, 1]);
        appliquer(&mut driver, opcode::SET_WORLD_COLLISION, &payload).unwrap();
        let tuile = driver.world_tile_body(0, [0, 0, 0]).expect("tuile");
        // Un collider par matériau, dans l'ordre de la palette.
        assert_eq!(
            driver.world_mut(0).unwrap().body_materials(tuile),
            vec![
                ContactMaterial::from_table(&sols[1], 1),
                ContactMaterial::from_table(&sols[2], 2),
            ]
        );
    }

    #[test]
    fn adr180_une_palette_hostile_est_refusee() {
        let mut driver = SimDriver::new();
        let rang_hors = tuile_a_palette(2, &[0, 1], &[0, 2, 0]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_WORLD_COLLISION, &rang_hors),
            Err(CommandError::InvalidField)
        );
        let trop = tuile_a_palette(17, &[0; 17], &[0, 0, 0]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_WORLD_COLLISION, &trop),
            Err(CommandError::InvalidField)
        );
        let tronquee = tuile_a_palette(2, &[0, 1], &[0, 1]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_WORLD_COLLISION, &tronquee),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(driver.world_tile_count(), 0);
    }

    #[test]
    fn set_world_collision_pose_et_retire() {
        let mut driver = SimDriver::new();
        // En-tête (32) : dim 0, section [0,0,0], box_count 1, sans matériau (ADR-149).
        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend(section_bytes([0, 0, 0]));
        payload.extend(1u32.to_le_bytes());
        payload.extend(material_fields(NO_MATERIAL));
        // Corps : une dalle 16×1×16.
        payload.extend(f32s(&[0.0, 0.0, 0.0, 16.0, 1.0, 16.0]));
        assert_eq!(payload.len(), SetWorldCollision::BYTES + 24);
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_WORLD_COLLISION, &payload);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_tile_count(), 1);

        // Retrait explicite.
        let mut rm = 0u64.to_le_bytes().to_vec();
        rm.extend(section_bytes([0, 0, 0]));
        rm.extend(0u32.to_le_bytes()); // _pad
        assert_eq!(rm.len(), RemoveWorldTile::BYTES);
        let mut bytes = stream();
        push(&mut bytes, opcode::REMOVE_WORLD_COLLISION, &rm);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_tile_count(), 0);
    }

    #[test]
    fn set_world_heightfield_pose() {
        let mut driver = SimDriver::new();
        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend(section_bytes([0, 0, 0]));
        payload.extend(2u32.to_le_bytes()); // rows
        payload.extend(2u32.to_le_bytes()); // cols
        payload.extend(material_fields(NO_MATERIAL));
        payload.extend(f32s(&[16.0, 1.0, 16.0])); // scale
        assert_eq!(payload.len(), SetWorldHeightfield::BYTES);
        payload.extend(f32s(&[1.0, 1.0, 1.0, 1.0])); // 2×2 hauteurs
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_WORLD_HEIGHTFIELD, &payload);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_tile_count(), 1);
    }

    #[test]
    fn set_world_fluid_pose_et_retire() {
        let mut driver = SimDriver::new();
        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend(section_bytes([0, 0, 0]));
        payload.extend(2u32.to_le_bytes()); // box_count
        payload.extend([0u8; 8]); // _pad
                                  // Eau dessous, lave dessus : deux densités dans une section (ADR-213 D3).
        payload.extend(f32s(&[0.0, 1.0, 0.0, 16.0, 9.0, 16.0, 1000.0]));
        payload.extend(f32s(&[0.0, 9.0, 0.0, 16.0, 10.0, 16.0, 3000.0]));
        assert_eq!(
            payload.len(),
            SetWorldFluid::BYTES + 2 * SetWorldFluid::BOX_BYTES
        );
        // Une longueur qui ne tombe pas sur la boîte est refusée.
        let mut bytes = stream();
        push(
            &mut bytes,
            opcode::SET_WORLD_FLUID,
            &payload[..payload.len() - 4],
        );
        assert!(apply_command_stream(&mut driver, &bytes, 1).is_err());
        assert_eq!(driver.world_fluid_tile_count(), 0);
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_WORLD_FLUID, &payload);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_fluid_tile_count(), 1);

        let mut rm = 0u64.to_le_bytes().to_vec();
        rm.extend(section_bytes([0, 0, 0]));
        rm.extend(0u32.to_le_bytes());
        let mut bytes = stream();
        push(&mut bytes, opcode::REMOVE_WORLD_FLUID, &rm);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(driver.world_fluid_tile_count(), 0);
    }

    #[test]
    fn une_tuile_a_corps_incoherent_est_refusee() {
        let mut driver = SimDriver::new();
        // box_count = 2, mais une seule boîte fournie : longueur du corps incohérente.
        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend(section_bytes([0, 0, 0]));
        payload.extend(2u32.to_le_bytes());
        payload.extend(f32s(&[0.5, 0.0]));
        payload.extend(f32s(&[0.0, 0.0, 0.0, 1.0, 1.0, 1.0])); // 1 boîte
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_WORLD_COLLISION, &payload);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(driver.world_tile_count(), 0);
    }

    #[test]
    fn une_tuile_au_dela_du_plafond_est_refusee() {
        let mut driver = SimDriver::new();
        // box_count annoncé au-delà du plafond : refus avant toute allocation.
        let mut payload = 0u64.to_le_bytes().to_vec();
        payload.extend(section_bytes([0, 0, 0]));
        payload.extend((MAX_WORLD_TILE_BOXES + 1).to_le_bytes());
        payload.extend(f32s(&[0.5, 0.0]));
        let mut bytes = stream();
        push(&mut bytes, opcode::SET_WORLD_COLLISION, &payload);
        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(driver.world_tile_count(), 0);
    }

    fn positions_vec(count: usize) -> Vec<[f64; 3]> {
        vec![[0.0; 3]; count]
    }

    /// Payload `SET_OBSERVERS` : en-tête puis positions.
    fn observers_payload(dimension: u64, count: u32, positions: &[[f64; 3]]) -> Vec<u8> {
        let mut payload = dimension.to_le_bytes().to_vec();
        payload.extend_from_slice(&count.to_le_bytes());
        payload.extend_from_slice(&0u32.to_le_bytes());
        for position in positions {
            payload.extend(position.iter().flat_map(|v| v.to_le_bytes()));
        }
        payload
    }

    #[test]
    fn set_observers_declare_les_joueurs_de_la_dimension() {
        // ADR-123 §2 : les positions monde, dans l'ordre, pour la dimension visée seule.
        let mut driver = SimDriver::new();
        let mut bytes = stream();
        let positions = [[1.5, 64.0, -3.25], [1.0e6, 70.0, 2.0e5]];
        push(
            &mut bytes,
            opcode::SET_OBSERVERS,
            &observers_payload(7, 2, &positions),
        );

        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        let declared: Vec<[f64; 3]> = driver
            .observers(7)
            .iter()
            .map(|position| position.to_array())
            .collect();
        assert_eq!(declared, positions);
        assert!(driver.observers(0).is_empty());
        assert_eq!(
            driver.dimension_count(),
            0,
            "un joueur seul n'ouvre pas de monde"
        );
    }

    #[test]
    fn set_observers_borne_le_compte_et_exige_la_longueur_exacte() {
        let mut driver = SimDriver::new();
        // Au plafond, accepté ; une position de plus, refusé — même de longueur exacte.
        let positions = vec![[0.0; 3]; MAX_OBSERVERS as usize + 1];
        let mut plein = stream();
        push(
            &mut plein,
            opcode::SET_OBSERVERS,
            &observers_payload(0, MAX_OBSERVERS, &positions[1..]),
        );
        assert!(apply_command_stream(&mut driver, &plein, 1).is_ok());
        assert_eq!(driver.observers(0).len(), MAX_OBSERVERS as usize);
        driver.begin_tick();
        let mut trop = stream();
        push(
            &mut trop,
            opcode::SET_OBSERVERS,
            &observers_payload(0, MAX_OBSERVERS + 1, &positions),
        );
        assert_eq!(
            apply_command_stream(&mut driver, &trop, 1),
            Err(CommandError::BadPayloadLength)
        );
        // Un compte qui ne dit pas la longueur réelle, en moins comme en trop : refusé.
        for (count, positions) in [(2, 1), (1, 2)] {
            let mut menteur = stream();
            push(
                &mut menteur,
                opcode::SET_OBSERVERS,
                &observers_payload(0, count, &positions_vec(positions)),
            );
            assert_eq!(
                apply_command_stream(&mut driver, &menteur, 1),
                Err(CommandError::BadPayloadLength),
                "compte {count}, {positions} position(s)"
            );
        }
        assert!(driver.observers(0).is_empty());
    }

    /// Un `EntityProxyDesc` sur la frontière (56 octets).
    fn proxy_desc(
        entity: u32,
        center: [f64; 3],
        half: [f32; 3],
        speed: [f32; 3],
        shape: u8,
    ) -> Vec<u8> {
        let mut bytes: Vec<u8> = center.iter().flat_map(|v| v.to_le_bytes()).collect();
        bytes.extend(f32s(&half));
        bytes.extend(f32s(&speed));
        bytes.extend_from_slice(&entity.to_le_bytes());
        bytes.push(shape);
        // Réservé, puis la masse en hectogrammes : l'entité 42 pèse 80 kg, les autres sont de masse infinie.
        bytes.push(0);
        bytes.extend_from_slice(&(if entity == 42 { 800u16 } else { 0 }).to_le_bytes());
        assert_eq!(bytes.len(), EntityProxyDesc::BYTES);
        bytes
    }

    /// Payload `SET_ENTITY_PROXIES` : en-tête puis descripteurs.
    fn proxies_payload(dimension: u64, count: u32, descs: &[Vec<u8>]) -> Vec<u8> {
        let mut payload = dimension.to_le_bytes().to_vec();
        payload.extend_from_slice(&count.to_le_bytes());
        payload.extend_from_slice(&0u32.to_le_bytes());
        for desc in descs {
            payload.extend_from_slice(desc);
        }
        payload
    }

    fn un_proxy(entity: u32) -> Vec<u8> {
        proxy_desc(
            entity,
            [0.0; 3],
            [0.5; 3],
            [0.0; 3],
            entity_proxy_shape::BOX,
        )
    }

    #[test]
    fn set_entity_proxies_declare_les_entites_de_la_dimension() {
        // ADR-123 §5 : chaque champ du descripteur, à sa place.
        let mut driver = SimDriver::new();
        let mut bytes = stream();
        let descs = [
            proxy_desc(
                42,
                [10.5, 64.9, -3.5],
                [0.3, 0.9, 0.3],
                [1.0, -2.0, 0.5],
                entity_proxy_shape::CAPSULE,
            ),
            proxy_desc(
                7,
                [1.0e6, 70.0, 2.0e5],
                [0.45, 0.25, 0.7],
                [0.0; 3],
                entity_proxy_shape::BOX,
            ),
        ];
        push(
            &mut bytes,
            opcode::SET_ENTITY_PROXIES,
            &proxies_payload(3, 2, &descs),
        );

        assert_eq!(
            apply_command_stream(&mut driver, &bytes, 1)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(
            driver.entity_proxies(3),
            [
                EntityProxy {
                    entity: 42,
                    center: DVec3::new(10.5, 64.9, -3.5),
                    half_extents: [0.3, 0.9, 0.3],
                    velocity: Vec3::new(1.0, -2.0, 0.5),
                    shape: ProxyShape::Capsule,
                    mass: 80.0,
                },
                EntityProxy {
                    entity: 7,
                    center: DVec3::new(1.0e6, 70.0, 2.0e5),
                    half_extents: [0.45, 0.25, 0.7],
                    velocity: Vec3::ZERO,
                    shape: ProxyShape::Box,
                    mass: 0.0,
                },
            ]
        );
        assert!(driver.entity_proxies(0).is_empty());
    }

    #[test]
    fn set_entity_proxies_borne_le_compte_la_longueur_et_la_forme() {
        let mut driver = SimDriver::new();
        // Au plafond, accepté ; un de plus, refusé — même de longueur exacte.
        let descs: Vec<Vec<u8>> = (0..=MAX_ENTITY_PROXIES).map(un_proxy).collect();
        let mut plein = stream();
        push(
            &mut plein,
            opcode::SET_ENTITY_PROXIES,
            &proxies_payload(0, MAX_ENTITY_PROXIES, &descs[1..]),
        );
        assert!(apply_command_stream(&mut driver, &plein, 1).is_ok());
        assert_eq!(driver.entity_proxies(0).len(), MAX_ENTITY_PROXIES as usize);
        let mut trop = stream();
        push(
            &mut trop,
            opcode::SET_ENTITY_PROXIES,
            &proxies_payload(0, MAX_ENTITY_PROXIES + 1, &descs),
        );
        assert_eq!(
            apply_command_stream(&mut driver, &trop, 1),
            Err(CommandError::BadPayloadLength)
        );
        // Un compte qui ne dit pas la longueur réelle, en moins comme en trop.
        for (count, given) in [(2u32, 1usize), (1, 2)] {
            let mut menteur = stream();
            push(
                &mut menteur,
                opcode::SET_ENTITY_PROXIES,
                &proxies_payload(0, count, &descs[..given]),
            );
            assert_eq!(
                apply_command_stream(&mut driver, &menteur, 1),
                Err(CommandError::BadPayloadLength),
                "compte {count}, {given} descripteur(s)"
            );
        }
        // Une forme inconnue.
        let mut informe = stream();
        push(
            &mut informe,
            opcode::SET_ENTITY_PROXIES,
            &proxies_payload(0, 1, &[proxy_desc(1, [0.0; 3], [0.5; 3], [0.0; 3], 2)]),
        );
        assert_eq!(
            apply_command_stream(&mut driver, &informe, 1),
            Err(CommandError::InvalidField)
        );
    }

    #[test]
    fn adr151_jam_joint_et_break_joint_se_decodent_par_rang() {
        use crate::joint::{AxisMode, BreakThresholds, Jam, JointKind, JointSpec};
        use crate::sim::{AssemblyBody, AssemblyJoint};
        use ax_math::Quat;
        use ax_model::dm::geometry::WorldTransform;
        use ax_model::dm::joints::joint_state_flags;
        use ax_model::dm::physics::BodyDesc;

        let mut driver = SimDriver::new();
        let handle = Handle::new(3, 1);
        let corps = |node, x: f32| AssemblyBody {
            node,
            translation: Vec3::new(x, 0.0, 0.0),
            rotation: Quat::IDENTITY,
            kind: BodyKind::Dynamic,
            colliders: vec![crate::body::BodyCollider {
                shape: Shape::Ball { radius: 0.25 },
                density: 1000.0,
                material: ContactMaterial::default(),
                translation: Vec3::ZERO,
                rotation: Quat::IDENTITY,
            }],
            desc: BodyDesc::undeclared(2),
        };
        let joint = AssemblyJoint {
            index: 6,
            body_a: 0,
            body_b: 1,
            spec: JointSpec {
                kind: JointKind::Revolute,
                frame_a: (Vec3::ZERO, Quat::IDENTITY),
                frame_b: (Vec3::new(-1.0, 0.0, 0.0), Quat::IDENTITY),
                limits: Some([-1.0, 1.0]),
                motor: None,
                friction: None,
                breaking: BreakThresholds::NONE,
                axes: [AxisMode::Locked; 6],
                max_length: 0.0,
                rest_length: 0.0,
                stiffness: 0.0,
                damping: 0.0,
                collide: false,
                jam: Some(Jam {
                    curve: vec![[0.1, 0.5]],
                    friction: 0.0,
                }),
            },
        };
        driver
            .create_assembly_bodies(
                0,
                handle,
                WorldTransform {
                    position: [0.0, 64.0, 0.0],
                    rotation: [0.0, 0.0, 0.0, 1.0],
                },
                &[corps(0, 0.0), corps(1, 1.0)],
                &[joint],
                crate::groups::CollisionGroups::ALL,
                0.0,
                false,
            )
            .unwrap();

        let mut jam = Vec::new();
        jam.extend_from_slice(&handle.index.to_le_bytes());
        jam.extend_from_slice(&handle.generation.to_le_bytes());
        jam.extend_from_slice(&6u16.to_le_bytes());
        jam.extend_from_slice(&0u16.to_le_bytes());
        jam.extend_from_slice(&0.1f32.to_le_bytes());
        assert_eq!(
            appliquer(&mut driver, opcode::JAM_JOINT, &jam)
                .unwrap()
                .applied,
            1
        );
        let etat = driver.collect_reports().joints[0];
        assert_eq!(etat.flags, joint_state_flags::JAMMED);
        assert!((etat.fraction - 0.5).abs() < 1e-6);
        assert_eq!(
            appliquer(&mut driver, opcode::JAM_JOINT, &jam[..12]),
            Err(CommandError::BadPayloadLength)
        );

        let rupture = &jam[..12];
        assert_eq!(
            appliquer(&mut driver, opcode::BREAK_JOINT, rupture)
                .unwrap()
                .applied,
            1
        );
        assert_ne!(
            driver.collect_reports().joints[0].flags & joint_state_flags::BROKEN,
            0
        );
        assert_eq!(
            appliquer(&mut driver, opcode::BREAK_JOINT, &jam),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr159_set_vehicle_input_se_lit_et_ignore_ce_qui_n_est_pas_un_vehicule() {
        // ADR-159, tranche 3 : le handle, l'entrée de 12.8, puis les drapeaux ; l'assembly inconnue
        // ne change rien, une longueur fausse refuse le flux.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        VehicleInput {
            throttle: f32::NAN,
            ..VehicleInput::NONE
        }
        .write_le(&mut payload);
        payload.extend_from_slice(&(vehicle_input_flags::DRIVER | 1 << 9).to_le_bytes());
        assert_eq!(payload.len(), SetVehicleInput::BYTES);
        let outcome = appliquer(&mut driver, opcode::SET_VEHICLE_INPUT, &payload).unwrap();
        assert_eq!((outcome.applied, outcome.sanitized), (1, 0));
        assert!(!driver.is_replay(), "sans le drapeau, le pas est en direct");
        // ADR-207 D4 : le drapeau de rejeu marque le tick ; `begin_tick` l'efface.
        payload[44..48].copy_from_slice(
            &(vehicle_input_flags::DRIVER | vehicle_input_flags::REPLAY).to_le_bytes(),
        );
        appliquer(&mut driver, opcode::SET_VEHICLE_INPUT, &payload).unwrap();
        assert!(driver.is_replay());
        driver.begin_tick();
        assert!(!driver.is_replay());
        assert_eq!(
            appliquer(&mut driver, opcode::SET_VEHICLE_INPUT, &payload[..44]),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr168_set_sim_mode_pose_le_role_de_tous_les_mondes() {
        // ADR-168 D1 : le rôle vaut pour le pilote entier ; une valeur inconnue est ignorée, une longueur fausse
        // refuse le flux.
        let mut driver = SimDriver::new();
        let outcome = appliquer(
            &mut driver,
            opcode::SET_SIM_MODE,
            &sim_mode::CLIENT_PREDICTED.to_le_bytes(),
        )
        .unwrap();
        assert_eq!(outcome.applied, 1);
        assert_eq!(driver.mode(), SimMode::ClientPredicted);
        let outcome = appliquer(&mut driver, opcode::SET_SIM_MODE, &9u32.to_le_bytes()).unwrap();
        assert_eq!((outcome.applied, outcome.ignored), (0, 1));
        assert_eq!(
            driver.mode(),
            SimMode::ClientPredicted,
            "une valeur inconnue ne change rien"
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_SIM_MODE, &[0, 0]),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr168_set_assembly_pose_se_lit_et_se_borne() {
        // ADR-168, précision 6c-C2 : l'en-tête, puis `count` poses de 48 octets ; un compte au-delà du plafond de
        // corps ou une longueur fausse refusent le flux ; une assembly inconnue ne change rien.
        let mut driver = SimDriver::new();
        let pose = |count: u32, bodies: usize| {
            let mut payload = Vec::new();
            payload.extend_from_slice(&7u32.to_le_bytes());
            payload.extend_from_slice(&1u32.to_le_bytes());
            payload.extend_from_slice(&count.to_le_bytes());
            payload.extend_from_slice(&0u32.to_le_bytes());
            for _ in 0..bodies {
                payload.extend_from_slice(&3u32.to_le_bytes());
                payload.extend_from_slice(&0u32.to_le_bytes());
                for coordinate in [1.0f64, 2.0, 3.0] {
                    payload.extend_from_slice(&coordinate.to_le_bytes());
                }
                for component in [0.0f32, 0.0, 0.0, 1.0] {
                    payload.extend_from_slice(&component.to_le_bytes());
                }
            }
            payload
        };
        assert_eq!(
            pose(1, 1).len(),
            SetAssemblyPose::BYTES + AssemblyBodyPose::BYTES
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_ASSEMBLY_POSE, &pose(1, 1))
                .unwrap()
                .applied,
            1
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_ASSEMBLY_POSE, &pose(2, 1)),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_ASSEMBLY_POSE, &pose(65, 0)),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_ASSEMBLY_POSE, &pose(0, 0)[..12]),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr168_set_state_export_et_set_assembly_state_se_lisent() {
        // ADR-168 D1 : l'export se demande par handle ; la restauration porte sa longueur, bornée, et un bloc
        // illisible ne change rien — son refus se lit au statut de l'export suivant.
        let mut driver = SimDriver::new();
        let mut export = Vec::new();
        export.extend_from_slice(&7u32.to_le_bytes());
        export.extend_from_slice(&1u32.to_le_bytes());
        export.extend_from_slice(&1u32.to_le_bytes());
        assert_eq!(export.len(), SetStateExport::BYTES);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_STATE_EXPORT, &export)
                .unwrap()
                .applied,
            1
        );
        assert!(
            driver.exported_states().is_empty(),
            "une assembly qui n'existe pas n'est pas exportée"
        );

        let mut etat = Vec::new();
        etat.extend_from_slice(&7u32.to_le_bytes());
        etat.extend_from_slice(&1u32.to_le_bytes());
        etat.extend_from_slice(&8u32.to_le_bytes());
        etat.extend_from_slice(&[0; 8]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_ASSEMBLY_STATE, &etat)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_ASSEMBLY_STATE, &etat[..16]),
            Err(CommandError::BadPayloadLength),
            "plus court que sa longueur"
        );
        let mut demesure = etat[..12].to_vec();
        demesure[8..12].copy_from_slice(&u32::MAX.to_le_bytes());
        assert_eq!(
            appliquer(&mut driver, opcode::SET_ASSEMBLY_STATE, &demesure),
            Err(CommandError::BadPayloadLength),
            "une longueur au-delà du plus grand état"
        );
    }

    #[test]
    fn adr167_set_parameters_se_lit_avec_ses_rapports_et_refuse_une_table_tronquee() {
        // ADR-167 D6, ADR-188 D5, ADR-204 D2, ADR-215 D7 : le handle, cinquante-sept f32, le nombre de rapports, puis les
        // rapports ;
        // l'assembly inconnue ne change rien, une table plus courte que son nombre refuse le flux.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        for _ in 0..59 {
            payload.extend_from_slice(&f32::NAN.to_le_bytes());
        }
        payload.extend_from_slice(&2u16.to_le_bytes());
        payload.extend_from_slice(&0u16.to_le_bytes());
        assert_eq!(payload.len(), SetParameters::BYTES);
        payload.extend_from_slice(&(-3.2f32).to_le_bytes());
        payload.extend_from_slice(&0f32.to_le_bytes());
        let outcome = appliquer(&mut driver, opcode::SET_PARAMETERS, &payload).unwrap();
        assert_eq!(outcome.applied, 1);
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_PARAMETERS,
                &payload[..SetParameters::BYTES + 4]
            ),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_PARAMETERS, &payload[..40]),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr219_resume_legs_se_lit_et_refuse_un_flux_tronque_ou_trop_long() {
        // ADR-219 D8 : 12 octets, puis `length` octets ; l'assembly inconnue ne change rien.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        payload.extend_from_slice(&56u32.to_le_bytes());
        payload.resize(ResumeLegs::BYTES + 56, 0);
        let outcome = appliquer(&mut driver, opcode::RESUME_LEGS, &payload).unwrap();
        assert_eq!(outcome.applied, 1);
        for coupe in [4, ResumeLegs::BYTES, payload.len() - 8] {
            assert_eq!(
                appliquer(&mut driver, opcode::RESUME_LEGS, &payload[..coupe]),
                Err(CommandError::BadPayloadLength),
                "{coupe} octets"
            );
        }
        payload[8..12].copy_from_slice(&u32::MAX.to_le_bytes());
        assert_eq!(
            appliquer(&mut driver, opcode::RESUME_LEGS, &payload),
            Err(CommandError::BadPayloadLength),
            "une longueur démesurée"
        );
    }

    #[test]
    fn adr219_set_leg_command_se_lit_et_refuse_un_flux_tronque_ou_trop_long() {
        // ADR-219 D9 : l'en-tête de 20 octets, puis `count` pieds de 32 ; l'assembly inconnue ne change rien, un nombre
        // qui dépasse les trente-deux pattes ou une liste plus courte que lui refuse le flux, avant toute allocation.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        payload.extend_from_slice(&0.5f32.to_le_bytes());
        payload.extend_from_slice(&(-0.5f32).to_le_bytes());
        payload.extend_from_slice(&0.25f32.to_le_bytes());
        payload.extend_from_slice(&0.75f32.to_le_bytes());
        payload.extend_from_slice(&(-1i16).to_le_bytes());
        payload.extend_from_slice(&1u16.to_le_bytes());
        payload.extend_from_slice(&leg_command_flags::ALL.to_le_bytes());
        assert_eq!(payload.len(), SetLegCommand::BYTES);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_LEG_COMMAND, &payload),
            Err(CommandError::BadPayloadLength),
            "un pied annoncé, aucun présent"
        );
        payload.extend_from_slice(&2u16.to_le_bytes());
        payload.extend_from_slice(&leg_foot_flags::TARGET.to_le_bytes());
        payload.extend_from_slice(&0u32.to_le_bytes());
        for value in [10.5f64, 64.0, -3.25] {
            payload.extend_from_slice(&value.to_le_bytes());
        }
        assert_eq!(payload.len(), SetLegCommand::BYTES + LegFootOrder::BYTES);
        let outcome = appliquer(&mut driver, opcode::SET_LEG_COMMAND, &payload).unwrap();
        assert_eq!(
            outcome.applied, 1,
            "une assembly inconnue ne change rien, le flux est lu"
        );
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_LEG_COMMAND,
                &payload[..SetLegCommand::BYTES + 8]
            ),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_LEG_COMMAND, &payload[..12]),
            Err(CommandError::BadPayloadLength)
        );
        let mut trop = payload[..SetLegCommand::BYTES].to_vec();
        trop[26..28].copy_from_slice(&(MAX_LEG_FOOT_ORDERS + 1).to_le_bytes());
        trop.resize(SetLegCommand::BYTES + 33 * LegFootOrder::BYTES, 0);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_LEG_COMMAND, &trop),
            Err(CommandError::BadPayloadLength),
            "plus de pieds que de pattes"
        );
        let mut inconnu = payload.clone();
        inconnu[28..32].copy_from_slice(&0x80u32.to_le_bytes());
        assert_eq!(
            appliquer(&mut driver, opcode::SET_LEG_COMMAND, &inconnu),
            Err(CommandError::BadPayloadLength),
            "un drapeau inconnu"
        );
    }

    #[test]
    fn r1082_set_wheel_torques_se_lit_et_refuse_une_liste_tronquee() {
        // ADR-167 D9 : le handle, le nombre de couples, puis les couples ; l'assembly inconnue ne change rien, une
        // liste plus courte que son nombre refuse le flux.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        payload.extend_from_slice(&2u16.to_le_bytes());
        payload.extend_from_slice(&0u16.to_le_bytes());
        assert_eq!(payload.len(), SetWheelTorques::BYTES);
        payload.extend_from_slice(&150f32.to_le_bytes());
        payload.extend_from_slice(&(-150f32).to_le_bytes());
        let outcome = appliquer(&mut driver, opcode::SET_WHEEL_TORQUES, &payload).unwrap();
        assert_eq!(outcome.applied, 1);
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_WHEEL_TORQUES,
                &payload[..SetWheelTorques::BYTES + 4]
            ),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_WHEEL_TORQUES, &payload[..6]),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr217_d3_set_track_torques_se_lit_et_refuse_une_liste_tronquee_ou_trop_longue() {
        // ADR-217 D3 : le handle, le nombre de couples, puis les couples ; l'assembly inconnue ne change rien, une liste
        // plus courte que son nombre ou de plus de huit couples refuse le flux.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        payload.extend_from_slice(&2u16.to_le_bytes());
        payload.extend_from_slice(&0u16.to_le_bytes());
        assert_eq!(payload.len(), SetTrackTorques::BYTES);
        payload.extend_from_slice(&150f32.to_le_bytes());
        payload.extend_from_slice(&(-150f32).to_le_bytes());
        let outcome = appliquer(&mut driver, opcode::SET_TRACK_TORQUES, &payload).unwrap();
        assert_eq!(outcome.applied, 1);
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_TRACK_TORQUES,
                &payload[..SetTrackTorques::BYTES + 4]
            ),
            Err(CommandError::BadPayloadLength)
        );
        let mut trop = payload[..8].to_vec();
        trop.extend_from_slice(&9u16.to_le_bytes());
        trop.extend_from_slice(&0u16.to_le_bytes());
        trop.extend_from_slice(&[0u8; 36]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_TRACK_TORQUES, &trop),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr204_set_thrusters_se_lit_avec_ses_niveaux_et_refuse_une_liste_tronquee() {
        // ADR-204 D3, D8 : le handle, le nombre de commandes, les drapeaux, les commandes, puis autant de niveaux avec
        // LEVELS ; l'assembly inconnue ne change rien, une liste plus courte que son nombre refuse le flux.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        payload.extend_from_slice(&2u16.to_le_bytes());
        payload.extend_from_slice(&0u16.to_le_bytes());
        assert_eq!(payload.len(), SetThrusters::BYTES);
        payload.extend_from_slice(&0.5f32.to_le_bytes());
        payload.extend_from_slice(&(-1f32).to_le_bytes());
        let outcome = appliquer(&mut driver, opcode::SET_THRUSTERS, &payload).unwrap();
        assert_eq!(outcome.applied, 1);
        // Avec les niveaux : deux valeurs de plus attendues.
        let mut niveaux = payload.clone();
        niveaux[10..12].copy_from_slice(&set_thrusters_flags::LEVELS.to_le_bytes());
        assert_eq!(
            appliquer(&mut driver, opcode::SET_THRUSTERS, &niveaux),
            Err(CommandError::BadPayloadLength)
        );
        niveaux.extend_from_slice(&0.25f32.to_le_bytes());
        niveaux.extend_from_slice(&0f32.to_le_bytes());
        assert_eq!(
            appliquer(&mut driver, opcode::SET_THRUSTERS, &niveaux)
                .unwrap()
                .applied,
            1
        );
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_THRUSTERS,
                &payload[..SetThrusters::BYTES + 4]
            ),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_THRUSTERS, &payload[..6]),
            Err(CommandError::BadPayloadLength)
        );
    }

    #[test]
    fn adr216_set_joint_motors_se_lit_et_refuse_une_liste_tronquee_ou_trop_longue() {
        // T-966, ADR-216 D3 : le handle, le nombre de consignes, puis 20 octets chacune ; l'assembly inconnue ne change rien,
        // une liste plus courte que son nombre ou de plus de 128 consignes refuse le flux.
        let mut driver = SimDriver::new();
        let mut payload = Vec::new();
        payload.extend_from_slice(&7u32.to_le_bytes());
        payload.extend_from_slice(&1u32.to_le_bytes());
        payload.extend_from_slice(&2u16.to_le_bytes());
        payload.extend_from_slice(&0u16.to_le_bytes());
        assert_eq!(payload.len(), SetJointMotors::BYTES);
        for (joint, flags) in [(0u16, 0u16), (1, joint_motor_flags::POSITION)] {
            payload.extend_from_slice(&joint.to_le_bytes());
            payload.extend_from_slice(&flags.to_le_bytes());
            payload.extend_from_slice(&f32s(&[0.5, 1.0, 200.0, 0.25]));
        }
        let outcome = appliquer(&mut driver, opcode::SET_JOINT_MOTORS, &payload).unwrap();
        assert_eq!(outcome.applied, 1);
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_JOINT_MOTORS,
                &payload[..payload.len() - 4]
            ),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_JOINT_MOTORS, &payload[..6]),
            Err(CommandError::BadPayloadLength)
        );
        let trop = usize::from(MAX_JOINT_MOTOR_ORDERS) + 1;
        let mut longue = payload[..SetJointMotors::BYTES].to_vec();
        longue[8..10].copy_from_slice(&(trop as u16).to_le_bytes());
        longue.resize(SetJointMotors::BYTES + trop * JointMotorOrder::BYTES, 0);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_JOINT_MOTORS, &longue),
            Err(CommandError::BadPayloadLength)
        );
    }

    /// Une entrée de `SET_LOADS` : rang du corps, masse, centre, rotation, côtés.
    fn charge(body: u16, mass: f32, center: [f32; 3]) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&body.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&f32s(&[mass]));
        out.extend_from_slice(&f32s(&center));
        out.extend_from_slice(&f32s(&[0.0, 0.0, 0.0, 1.0]));
        out.extend_from_slice(&f32s(&[0.8, 0.5, 0.6]));
        assert_eq!(out.len(), LoadEntry::BYTES);
        out
    }

    fn charges(handle: Handle, entries: &[Vec<u8>]) -> Vec<u8> {
        let mut payload = Vec::new();
        payload.extend_from_slice(&handle.index.to_le_bytes());
        payload.extend_from_slice(&handle.generation.to_le_bytes());
        payload.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        payload.extend_from_slice(&0u16.to_le_bytes());
        assert_eq!(payload.len(), SetLoads::BYTES);
        for entry in entries {
            payload.extend_from_slice(entry);
        }
        payload
    }

    #[test]
    fn adr217_set_loads_pese_sur_le_corps_refuse_l_invalide_et_se_retire() {
        // CAP-34, ADR-217 D7 : la charge acceptée s'ajoute à la masse du corps et déplace son centre ; une masse
        // négative ou un rang inconnu se refusent et se comptent ; la liste vide rend la masse au bit près.
        let mut driver = SimDriver::new();
        let handle = Handle {
            index: 3,
            generation: 1,
        };
        let body = body_in(&mut driver, 0, handle);
        fn world(driver: &SimDriver) -> &crate::world::PhysicsWorld {
            driver
                .assembly_world_ref(Handle {
                    index: 3,
                    generation: 1,
                })
                .expect("assembly")
        }
        let masse = world(&driver).body_mass(body).expect("corps");
        let centre = world(&driver).body_center_of_mass(body).expect("corps");
        let payload = charges(
            handle,
            &[
                charge(0, 100.0, [0.0, 0.5, 0.0]),
                charge(0, -1.0, [0.0, 0.0, 0.0]),
                charge(4, 10.0, [0.0, 0.0, 0.0]),
            ],
        );
        let outcome = appliquer(&mut driver, opcode::SET_LOADS, &payload).unwrap();
        assert_eq!((outcome.applied, outcome.sanitized), (1, 2));
        let chargee = world(&driver).body_mass(body).expect("corps");
        assert!((chargee - (masse + 100.0)).abs() < 1e-3, "{chargee}");
        let monte = world(&driver).body_center_of_mass(body).expect("corps").y - centre.y;
        assert!(
            (monte - 50.0 / (masse + 100.0)).abs() < 1e-4,
            "centre monté de {monte}"
        );
        assert!(
            (world(&driver).body_unloaded_mass(body).expect("corps") - masse).abs() < 1e-3,
            "la masse de référence est celle du corps à vide"
        );
        appliquer(&mut driver, opcode::SET_LOADS, &charges(handle, &[])).unwrap();
        assert_eq!(
            world(&driver).body_mass(body).map(f32::to_bits),
            Some(masse.to_bits()),
            "sans charge, la masse revient au bit près"
        );
        assert_eq!(world(&driver).body_center_of_mass(body), Some(centre));
    }

    #[test]
    fn adr217_set_loads_refuse_une_liste_tronquee_ou_trop_longue() {
        let mut driver = SimDriver::new();
        let handle = Handle {
            index: 7,
            generation: 1,
        };
        let payload = charges(handle, &[charge(0, 10.0, [0.0; 3])]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_LOADS, &payload)
                .unwrap()
                .applied,
            1,
            "une assembly inconnue ne change rien"
        );
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_LOADS,
                &payload[..payload.len() - 4]
            ),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_LOADS, &payload[..6]),
            Err(CommandError::BadPayloadLength)
        );
        let trop: Vec<Vec<u8>> = (0..=MAX_LOAD_ENTRIES)
            .map(|_| charge(0, 1.0, [0.0; 3]))
            .collect();
        assert_eq!(
            appliquer(&mut driver, opcode::SET_LOADS, &charges(handle, &trop)),
            Err(CommandError::BadPayloadLength)
        );
    }

    /// Un flotteur de `SET_WATER` : rang du corps, volume, centre, rotation, côtés.
    fn flotteur(body: u16, volume: f32) -> Vec<u8> {
        let mut out = Vec::new();
        out.extend_from_slice(&body.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&f32s(&[volume]));
        out.extend_from_slice(&f32s(&[0.5, 0.0, 0.0]));
        out.extend_from_slice(&f32s(&[0.0, 0.0, 0.0, 1.0]));
        out.extend_from_slice(&f32s(&[1.0, 1.0, 1.0]));
        assert_eq!(out.len(), FloatEntry::BYTES);
        out
    }

    fn eau(
        handle: Handle,
        flags: u16,
        drag: [f32; 3],
        damping: f32,
        entries: &[Vec<u8>],
    ) -> Vec<u8> {
        let mut payload = Vec::new();
        payload.extend_from_slice(&handle.index.to_le_bytes());
        payload.extend_from_slice(&handle.generation.to_le_bytes());
        payload.extend_from_slice(&(entries.len() as u16).to_le_bytes());
        payload.extend_from_slice(&flags.to_le_bytes());
        payload.extend_from_slice(&f32s(&drag));
        payload.extend_from_slice(&f32s(&[damping]));
        assert_eq!(payload.len(), SetWater::BYTES);
        for entry in entries {
            payload.extend_from_slice(entry);
        }
        payload
    }

    #[test]
    fn adr213_set_water_pose_les_flotteurs_partage_la_trainee_et_refuse_l_invalide() {
        // ADR-213 D2 : un flotteur va au corps de son rang ; un rang inconnu, un volume négatif se refusent et se
        // comptent ; la traînée déclarée se partage selon le volume des cellules de chaque corps (le flotteur de 1 m³ du
        // corps 0, la boule de rayon 0,5 du corps 1), l'amortissement vaut pour les deux.
        let mut driver = SimDriver::new();
        let handle = Handle {
            index: 3,
            generation: 1,
        };
        let premier = body_in(&mut driver, 0, handle);
        let second = driver
            .world_or_create(0, config(), FloatingOrigin::new(DVec3::ZERO))
            .add_body(
                BodyKind::Dynamic,
                Vec3::new(2.0, 5.0, 0.0),
                Quat::IDENTITY,
                Shape::Ball { radius: 0.5 },
            )
            .unwrap();
        driver.register_body(0, handle, second, 1);
        let payload = eau(
            handle,
            set_water_flags::DRAG | set_water_flags::DAMPING,
            [3.0, 1.0, 0.5],
            0.25,
            &[flotteur(0, 1.0), flotteur(4, 1.0), flotteur(1, -1.0)],
        );
        let outcome = appliquer(&mut driver, opcode::SET_WATER, &payload).unwrap();
        assert_eq!((outcome.applied, outcome.sanitized), (1, 2));
        let world = driver.assembly_world_ref(handle).expect("assembly");
        let a = world
            .body_water(premier)
            .expect("le premier corps a son eau");
        let b = world
            .body_water(second)
            .expect("le second aussi : traînée et amortissement");
        assert_eq!(a.floats.len(), 1);
        assert!(b.floats.is_empty(), "le second garde ses octants");
        let boule = 4.0 / 3.0 * std::f32::consts::PI * 0.125;
        let part = 1.0 / (1.0 + boule);
        let drag = a.drag.expect("traînée");
        assert!((drag.x - 3.0 * part).abs() < 1e-4, "{drag}");
        let somme = drag + b.drag.expect("traînée");
        assert!(
            (somme - Vec3::new(3.0, 1.0, 0.5)).length() < 1e-4,
            "{somme}"
        );
        assert_eq!((a.damping, b.damping), (Some(0.25), Some(0.25)));
        // Une traînée négative et un amortissement au-delà de la borne : refusés, et la description vide rend les
        // corps aux valeurs par défaut.
        let payload = eau(
            handle,
            set_water_flags::DRAG | set_water_flags::DAMPING,
            [-1.0, 0.0, 0.0],
            1.0e3,
            &[],
        );
        let outcome = appliquer(&mut driver, opcode::SET_WATER, &payload).unwrap();
        assert_eq!(outcome.sanitized, 2);
        let world = driver.assembly_world_ref(handle).expect("assembly");
        assert_eq!(world.body_water(premier), None);
        assert_eq!(world.body_water(second), None);
    }

    #[test]
    fn adr213_set_water_refuse_une_liste_tronquee_ou_trop_longue() {
        let mut driver = SimDriver::new();
        let handle = Handle {
            index: 7,
            generation: 1,
        };
        let payload = eau(handle, 0, [0.0; 3], 0.0, &[flotteur(0, 1.0)]);
        assert_eq!(
            appliquer(&mut driver, opcode::SET_WATER, &payload)
                .unwrap()
                .applied,
            1,
            "une assembly inconnue ne change rien"
        );
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_WATER,
                &payload[..payload.len() - 4]
            ),
            Err(CommandError::BadPayloadLength)
        );
        assert_eq!(
            appliquer(&mut driver, opcode::SET_WATER, &payload[..20]),
            Err(CommandError::BadPayloadLength)
        );
        let trop: Vec<Vec<u8>> = (0..=MAX_FLOAT_ENTRIES).map(|_| flotteur(0, 1.0)).collect();
        assert_eq!(
            appliquer(
                &mut driver,
                opcode::SET_WATER,
                &eau(handle, 0, [0.0; 3], 0.0, &trop)
            ),
            Err(CommandError::BadPayloadLength)
        );
    }
}
