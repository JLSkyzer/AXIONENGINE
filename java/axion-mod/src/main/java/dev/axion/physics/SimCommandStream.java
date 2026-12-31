package dev.axion.physics;

import dev.axion.api.assembly.Parameters;
import dev.axion.entity.AssemblyParameters;
import dev.axion.seat.VehicleInput;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Encodeur du flux de commandes de {@code SIM_IN} (IF-03, ADR-114).
 *
 * <p>Java écrit dans {@code SIM_IN} un {@code CommandStreamHeader} puis une suite
 * de commandes (chacune un {@code SimCommandHeader} — opcode + longueur de
 * payload — suivi de son payload {@code repr(C)}). La disposition est figée côté
 * natif ({@code crates/ax-model/src/dm/commands.rs}) et little-endian (R-271) ;
 * le test {@code SimCommandStreamTest} l'épingle ici.
 *
 * <p>{@code SET_DIMENSION_ENV} règle l'environnement d'une dimension (aucun corps
 * requis) ; {@code CREATE_ASSEMBLY} fait naître une assembly de sa definition
 * compilée, que le natif tient sous son empreinte (ADR-156 D4) : corps, joints,
 * colliders et animation viennent de là, la commande ne porte que ce qui est propre
 * à cette apparition. Les commandes qui ciblent un handle existant
 * (retrait, cinématique, impulsion) arriveront avec leur consommateur.
 */
public final class SimCommandStream {

    /**
     * Version courante du protocole ({@code CommandStreamHeader::CURRENT_SCHEMA}) : 4 depuis
     * {@code CREATE_ASSEMBLY} par empreinte de definition compilée (ADR-156 D4), après les
     * assemblies à plusieurs corps (3, ADR-151 D7) et l'index de matériau des tuiles (2, ADR-149).
     */
    public static final int CURRENT_SCHEMA = 4;

    /** Taille du {@code CommandStreamHeader}, en octets. */
    public static final int STREAM_HEADER_BYTES = 8;

    /** Taille d'un {@code SimCommandHeader} (opcode + payload_len), en octets. */
    public static final int COMMAND_HEADER_BYTES = 8;

    /** Opcode {@code SET_DIMENSION_ENV} (ADR-114). */
    public static final int OP_SET_DIMENSION_ENV = 5;

    /** Taille du payload {@code SetDimensionEnv}, en octets (remplissage compris) : 64 depuis l'air (ADR-214 D1, ABI 59). */
    public static final int SET_DIMENSION_ENV_BYTES = 80;

    /** Opcode {@code SET_ENV_CLOCK} (ADR-214 D2). */
    public static final int OP_SET_ENV_CLOCK = 41;

    /** Taille du payload {@code SetEnvClock}, en octets. */
    public static final int SET_ENV_CLOCK_BYTES = 16;

    /** Opcode {@code SET_ENV_ZONES} (ADR-214 D3). */
    public static final int OP_SET_ENV_ZONES = 42;

    /** Taille de l'en-tête de {@code SET_ENV_ZONES}, en octets. */
    public static final int SET_ENV_ZONES_BYTES = 16;

    /** Taille d'une zone de {@code SET_ENV_ZONES} ({@code EnvZoneDesc}), en octets. */
    public static final int ENV_ZONE_BYTES = 128;

    /** Opcode {@code SET_RAIL_TRACK} (ADR-218 D2). */
    public static final int OP_SET_RAIL_TRACK = 47;

    /** Taille de l'en-tête de {@code SET_RAIL_TRACK}, en octets. */
    public static final int SET_RAIL_TRACK_BYTES = 16;

    /** Taille d'un bout de {@code SET_RAIL_TRACK} ({@code RailTrackEnd}), en octets. */
    public static final int RAIL_TRACK_END_BYTES = 56;

    /** Le plus de bouts d'une voie ({@code SetRailTrack::MAX_ENDS}). */
    public static final int MAX_RAIL_TRACK_ENDS = 4097;

    /** Drapeau {@code CLOSED} de {@code SET_RAIL_TRACK} : la voie se referme. */
    public static final int RAIL_TRACK_CLOSED = 1;

    /** Drapeau {@code EXTRA} de {@code SET_RAIL_TRACK} : le corps porteur et les sections suivent l'en-tête (tranche 3). */
    public static final int RAIL_TRACK_EXTRA = 1 << 1;

    /** Drapeau {@code CONTROLS} de {@code SET_RAIL_TRACK} : seules les commandes d'une voie existante suivent. */
    public static final int RAIL_TRACK_CONTROLS = 1 << 2;

    /** Taille de {@code RailTrackExtra}, de {@code RailSectionDesc} et de {@code RailTrackControls}, en octets. */
    public static final int RAIL_TRACK_EXTRA_BYTES = 16;

    /** Aucune voie : un aiguillage sans préférence ({@code NO_RAIL_TRACK}). */
    public static final int NO_RAIL_TRACK = -1;

    /** Opcode {@code REMOVE_RAIL_TRACK} (ADR-218 D2), 16 octets. */
    public static final int OP_REMOVE_RAIL_TRACK = 48;

    /** Opcode {@code PLACE_ON_RAIL} (ADR-218 D5), 8 octets. */
    public static final int OP_PLACE_ON_RAIL = 49;

    /** Opcode {@code DERAIL} (ADR-218 D5), 8 octets. */
    public static final int OP_DERAIL = 50;

    /** Opcode {@code SET_RAIL_REVERSE} (ADR-218 D6, tranche 8) : l'inverseur de la traction, 16 octets. */
    public static final int OP_SET_RAIL_REVERSE = 115;

    /** Taille de {@code SET_RAIL_REVERSE} : le handle, la marche (0 avant, 1 arrière) et 4 octets réservés. */
    public static final int SET_RAIL_REVERSE_BYTES = 16;

    /** Drapeau {@code GUSTS_PRESENT} de {@code SetDimensionEnv} : les rafales sont déclarées (ADR-214 D2). */
    public static final int GUSTS_PRESENT = 1 << 2;

    /** Drapeau {@code FLUID_PRESENT} de {@code SetDimensionEnv}. */
    public static final int FLUID_PRESENT = 1;

    /** Drapeau {@code AIR_PRESENT} de {@code SetDimensionEnv} : l'air est déclaré (ADR-214 D1). */
    public static final int AIR_PRESENT = 1 << 1;

    /** Opcode {@code CREATE_ASSEMBLY} (ADR-114). */
    public static final int OP_CREATE_ASSEMBLY = 0;

    /** Opcode {@code REMOVE_ASSEMBLY} (ADR-114). */
    public static final int OP_REMOVE_ASSEMBLY = 1;
    /** Opcode {@code SET_KINEMATIC} : où mener une assembly figée au prochain pas (ADR-183 D4). */
    public static final int OP_SET_KINEMATIC = 2;
    /** Taille du payload de {@code SET_KINEMATIC}, en octets : le rang du corps suit la pose (ADR-204 D7). */
    public static final int SET_KINEMATIC_BYTES = 56;
    /** Le rang de corps qui désigne le corps racine (ADR-204 D7) ; le rang 0, celui du premier de {@code bodies}, aussi. */
    public static final int ROOT_BODY = 0xFFFF;
    /** Opcode {@code SET_BODY_FORCES} (ADR-204 D7) : les forces et les couples des contrôleurs pour le prochain pas. */
    public static final int OP_SET_BODY_FORCES = 36;
    /** Taille de l'en-tête de {@code SET_BODY_FORCES}, en octets. */
    public static final int SET_BODY_FORCES_BYTES = 16;
    /** Taille d'une entrée de {@code SET_BODY_FORCES}, en octets. */
    public static final int BODY_FORCE_BYTES = 40;
    /** Au plus ce nombre d'entrées par {@code SET_BODY_FORCES} : 64 par assembly et par tick (ADR-204 D7). */
    public static final int MAX_BODY_FORCES = 64;
    /** Opcode {@code SET_DISTANCE_SCALE} (ADR-207 D5, CAP-113) : l'échelle des distances d'une dimension. */
    public static final int OP_SET_DISTANCE_SCALE = 37;
    /** Taille du payload de {@code SET_DISTANCE_SCALE}, en octets. */
    public static final int SET_DISTANCE_SCALE_BYTES = 24;
    /** Axes de {@code SET_DISTANCE_SCALE} : le plan horizontal. */
    public static final int DISTANCE_AXES_HORIZONTAL = 0;
    /** Axes de {@code SET_DISTANCE_SCALE} : les trois axes. */
    public static final int DISTANCE_AXES_ALL = 1;
    /**
     * Opcode {@code SET_TERRAIN_COLUMNS} (ADR-207 D5, A178) : le relief des chunks chargés d'une dimension, que l'échelle
     * des distances juge proche sans tuile posée.
     */
    public static final int OP_SET_TERRAIN_COLUMNS = 71;
    /**
     * Opcode {@code SET_ASSEMBLY_DISTANCE_SCALE} (ADR-207, A181, CAP-117) : l'échelle des distances propre à une assembly,
     * qui remplace pour elle celle de sa dimension.
     */
    public static final int OP_SET_ASSEMBLY_DISTANCE_SCALE = 72;
    /** Taille du payload de {@code SET_ASSEMBLY_DISTANCE_SCALE}, en octets. */
    public static final int SET_ASSEMBLY_DISTANCE_SCALE_BYTES = 24;
    /** Drapeau de {@code SET_ASSEMBLY_DISTANCE_SCALE} : les trois axes. */
    public static final int ASSEMBLY_DISTANCE_SCALE_ALL_AXES = 1;
    /** Drapeau de {@code SET_ASSEMBLY_DISTANCE_SCALE} : le réglage se retire. */
    public static final int ASSEMBLY_DISTANCE_SCALE_CLEAR = 2;
    /** Taille de l'en-tête de {@code SET_TERRAIN_COLUMNS}, en octets. */
    public static final int SET_TERRAIN_COLUMNS_BYTES = 16;
    /** Taille d'une colonne de {@code SET_TERRAIN_COLUMNS}, en octets. */
    public static final int TERRAIN_COLUMN_BYTES = 16;
    /** Colonnes d'une commande {@code SET_TERRAIN_COLUMNS}, au plus ({@code MAX_TERRAIN_COLUMNS} du natif). */
    public static final int MAX_TERRAIN_COLUMNS = 4096;
    /** Drapeau de {@code SET_TERRAIN_COLUMNS} : retirer d'abord tout le relief de la dimension. */
    public static final int TERRAIN_COLUMNS_CLEAR = 1;
    /** Opcode {@code SET_SPEED_LIMIT} (ADR-211 D6, CAP-107) : la vitesse maximale de chaque corps d'une assembly. */
    public static final int OP_SET_SPEED_LIMIT = 39;
    /** Taille du payload de {@code SET_SPEED_LIMIT}, en octets. */
    public static final int SET_SPEED_LIMIT_BYTES = 16;
    /** Opcode {@code SET_ASSEMBLY_VELOCITY} (ADR-211 D10, CAP-114) : imposer la vitesse d'une assembly. */
    public static final int OP_SET_ASSEMBLY_VELOCITY = 40;
    /** Taille du payload de {@code SET_ASSEMBLY_VELOCITY}, en octets. */
    public static final int SET_ASSEMBLY_VELOCITY_BYTES = 40;
    /** Drapeau de {@code SET_ASSEMBLY_VELOCITY} : la vitesse linéaire est imposée. */
    public static final int ASSEMBLY_VELOCITY_LINEAR = 1;
    /** Drapeau de {@code SET_ASSEMBLY_VELOCITY} : la vitesse angulaire est imposée. */
    public static final int ASSEMBLY_VELOCITY_ANGULAR = 2;
    /** Opcode {@code SET_FROZEN} (ADR-183 D3). */
    public static final int OP_SET_FROZEN = 33;
    /** Taille du payload de {@code SET_FROZEN}, en octets. */
    public static final int SET_FROZEN_BYTES = 16;
    /** Opcode {@code SET_IMPACT_AUTHOR} (ADR-235 D8). */
    public static final int OP_SET_IMPACT_AUTHOR = 137;
    /** Octets de la charge de {@code SET_IMPACT_AUTHOR}. */
    public static final int SET_IMPACT_AUTHOR_BYTES = 16;

    /** Opcode {@code REFIT_COLLIDERS} (ADR-238, R-1275). */
    public static final int OP_REFIT_COLLIDERS = 161;
    /** Octets de la charge de {@code REFIT_COLLIDERS}. */
    public static final int REFIT_COLLIDERS_BYTES = 12;
    /** Drapeau de {@code REFIT_COLLIDERS} : l'étape de la part est donnée. */
    public static final int REFIT_STAGED = 1;
    /** Drapeau de {@code REFIT_COLLIDERS} : le serveur ne déforme rien, un champ à plat laisse la place aux colliders de rechange. */
    public static final int REFIT_FLAT = 2;

    /** Opcode {@code SET_PART_HEALTH} (ADR-236 D8). */
    public static final int OP_SET_PART_HEALTH = 145;
    /** Octets de la charge de {@code SET_PART_HEALTH}. */
    public static final int SET_PART_HEALTH_BYTES = 16;
    /** Drapeau de {@code SET_PART_HEALTH} : toutes les parts de l'assembly. */
    public static final int PART_HEALTH_ALL = 1;
    /** Opcode {@code SET_DAMAGE_GATE} (ADR-243 D3). */
    public static final int OP_SET_DAMAGE_GATE = 169;
    /** Octets de la charge de {@code SET_DAMAGE_GATE}. */
    public static final int SET_DAMAGE_GATE_BYTES = 16;
    /** Opcode {@code SET_DAMAGE_SCALES} (ADR-243 D4). */
    public static final int OP_SET_DAMAGE_SCALES = 170;
    /** Octets de la charge de {@code SET_DAMAGE_SCALES}. */
    public static final int SET_DAMAGE_SCALES_BYTES = 24;
    /** Opcode {@code QUEUE_EXPLOSION} (ADR-236 D8, D10). */
    public static final int OP_QUEUE_EXPLOSION = 146;
    /** Octets de la charge de {@code QUEUE_EXPLOSION}. */
    public static final int QUEUE_EXPLOSION_BYTES = 48;
    /** Octets d'un impact d'{@code IMPACT_IN}, schéma 1 (ADR-232). */
    public static final int EXTERNAL_IMPACT_BYTES = 64;
    /** Un rang de source absent : l'impact ne vient d'aucune entrée du registre. */
    public static final int NO_SOURCE = 0xFFFF;

    /** Opcode {@code SET_PILOTED} (ADR-192 D5). */
    public static final int OP_SET_PILOTED = 34;
    /** Octets de la charge de {@code SET_PILOTED}. */
    public static final int SET_PILOTED_BYTES = 16;

    /** Opcode de {@code APPLY_IMPULSE}. */
    public static final int OP_APPLY_IMPULSE = 4;
    /** Opcode {@code APPLY_FORCE} (ADR-183 D1) : même payload qu'{@code APPLY_IMPULSE}. */
    public static final int OP_APPLY_FORCE = 3;
    /** Opcode {@code APPLY_TORQUE} (ADR-183 D1) : même payload, le vecteur est un couple. */
    public static final int OP_APPLY_TORQUE = 31;
    /** Opcode {@code MOVE_ASSEMBLY} (ADR-183 D2). */
    public static final int OP_MOVE_ASSEMBLY = 32;
    /** Taille du payload de {@code MOVE_ASSEMBLY}, en octets. */
    public static final int MOVE_ASSEMBLY_BYTES = 56;

    /** Taille du payload de {@code APPLY_IMPULSE}, en octets : le rang du corps suit le drapeau du point (ADR-204 D7). */
    public static final int APPLY_IMPULSE_BYTES = 40;

    /** Taille du payload {@code RemoveAssembly} (un {@code Handle}), en octets. */
    public static final int REMOVE_ASSEMBLY_BYTES = 8;

    /**
     * Taille de l'en-tête {@code CreateAssembly}, en octets (hors état restauré). Figé côté natif :
     * {@code CreateAssembly::BYTES}.
     */
    public static final int CREATE_ASSEMBLY_HEADER_BYTES = 72;

    /** Drapeau {@code RESTORED} de {@code CreateAssembly} : l'état restauré suit l'en-tête. */
    public static final int CREATE_ASSEMBLY_RESTORED = 2;

    /** Drapeau {@code ASLEEP} de {@code CreateAssembly} : l'assembly naît endormie (22.4, ADR-153 D4). */
    public static final int CREATE_ASSEMBLY_ASLEEP = 4;

    /**
     * Drapeau {@code KINEMATIC} de {@code CreateAssembly} (ADR-168, précision 6c-C2) : un proxy du monde prédit, ses corps
     * cinématiques, sans joint, sans véhicule, sans animation, posés par {@link #setAssemblyPose}.
     */
    public static final int CREATE_ASSEMBLY_KINEMATIC = 16;

    /**
     * Drapeau {@code ENGINE_RUNNING} de {@code CreateAssembly} (ADR-198 D2) : le moteur du véhicule naît tournant, contact
     * tenu pour mis ; celui du corps précédent tournait.
     */
    public static final int CREATE_ASSEMBLY_ENGINE_RUNNING = 32;

    /** Opcode {@code SET_ASSEMBLY_POSE} (ADR-168, précision 6c-C2). */
    public static final int OP_SET_ASSEMBLY_POSE = 23;

    /** Taille de l'en-tête {@code SetAssemblyPose}, en octets. */
    public static final int SET_ASSEMBLY_POSE_BYTES = 16;

    /** Taille d'un {@code AssemblyBodyPose}, en octets. */
    public static final int ASSEMBLY_BODY_POSE_BYTES = 48;

    /** Opcode {@code ATTACH} (ADR-171 D6) : une attache entre deux assemblies, ou d'une assembly au monde. */
    public static final int OP_ATTACH = 24;

    /** Taille du payload {@code Attach}, en octets. */
    public static final int ATTACH_BYTES = 152;

    /** Opcode {@code DETACH} (ADR-171 D6). */
    public static final int OP_DETACH = 25;

    /** Opcode {@code SET_ATTACHMENT_LENGTH} (ADR-171 D5) : la longueur cible d'un treuil. */
    public static final int OP_SET_ATTACHMENT_LENGTH = 26;

    /** Opcode {@code SET_SENSOR} (ADR-174 D5) : un capteur déclaré, posé sur un corps d'une assembly. */
    public static final int OP_SET_SENSOR = 27;

    /** Opcode {@code SET_ENERGY} (ADR-176 D3) : le carburant et la batterie d'un véhicule. */
    public static final int OP_SET_ENERGY = 28;

    /** Taille du payload {@code SetEnergy}, en octets. */
    public static final int SET_ENERGY_BYTES = 24;

    /** Opcode {@code SET_WEAR} (ADR-176 D4) : l'usure d'un pneu. */
    public static final int OP_SET_WEAR = 29;

    /** Taille du payload {@code SetWear}, en octets. */
    public static final int SET_WEAR_BYTES = 16;

    /** Opcode {@code SET_WET} (ADR-176 D5) : le mouillé de la route sous un véhicule. */
    public static final int OP_SET_WET = 30;

    /** Taille du payload {@code SetWet}, en octets. */
    public static final int SET_WET_BYTES = 16;

    /** Taille du payload {@code SetSensor}, en octets. */
    public static final int SET_SENSOR_BYTES = 60;

    /** Forme d'un capteur : une boîte, sa taille entière sur chaque axe. */
    public static final int SENSOR_BOX = 0;

    /** Forme d'un capteur : une sphère, son rayon en premier. */
    public static final int SENSOR_SPHERE = 1;

    /** Taille des payloads {@code Detach} et {@code SetAttachmentLength}, en octets. */
    public static final int ATTACHMENT_ID_BYTES = 8;

    /** Les types d'attache ({@code attachment_kind}, ADR-171 D1), dans l'ordre de leur rang. */
    public static final java.util.List<String> ATTACHMENT_KINDS = java.util.List.of("rigid", "hitch", "rope", "winch",
            "magnet");

    /**
     * Une attache à créer (ADR-171 D6) : chaque extrémité par le node racine de son corps et le repère de son socket
     * dans ce corps, ou un point du monde pour un ancrage ; le type, les seuils et les longueurs.
     *
     * @param id l'identifiant de l'attache, unique dans la session
     * @param kind son rang dans {@link #ATTACHMENT_KINDS}
     * @param aIndex rang du handle de l'assembly {@code a}
     * @param aGeneration génération du handle de {@code a}
     * @param aNode node racine du corps de {@code a} qui porte le socket
     * @param aFrame repère du socket dans ce corps : {@code x, y, z} puis la rotation {@code x, y, z, w}
     * @param bIndex rang du handle de {@code b} ; 0 avec une génération 0 pour un ancrage au monde
     * @param bGeneration génération du handle de {@code b}
     * @param bNode node racine du corps de {@code b}
     * @param bFrame repère du socket de {@code b} dans son corps
     * @param world point d'ancrage au monde, en coordonnées absolues ; ignoré entre deux assemblies
     * @param maxForce force de rupture, en newtons ; l'infini pour jamais
     * @param maxTorque couple de rupture, en newtons-mètres
     * @param cone {@code hitch} : le balancement permis sur chaque axe, en radians
     * @param length {@code rope}, {@code winch} : la longueur au départ, en blocs
     * @param minLength {@code winch} : la plus courte
     * @param maxLength {@code winch} : la plus longue
     * @param speed {@code winch} : la vitesse d'enroulement, en blocs par seconde
     */
    public record AttachRequest(int id, int kind, int aIndex, int aGeneration, int aNode, float[] aFrame, int bIndex,
            int bGeneration, int bNode, float[] bFrame, double[] world, float maxForce, float maxTorque, float cone,
            float length, float minLength, float maxLength, float speed) {

        /** Vérifie les tailles et le type. */
        public AttachRequest {
            if (aFrame.length != 7 || bFrame.length != 7 || world.length != 3) {
                throw new IllegalArgumentException("un repère a 7 valeurs, un point du monde 3");
            }
            if (kind < 0 || kind >= ATTACHMENT_KINDS.size()) {
                throw new IllegalArgumentException("type d'attache inconnu : " + kind);
            }
        }
    }

    /** Plafond de corps par assembly ({@code MAX_ASSEMBLY_BODIES}, R-190) : celui des poses d'un {@code SET_ASSEMBLY_POSE}. */
    public static final int MAX_ASSEMBLY_BODIES = 64;

    /**
     * La pose monde d'un corps d'un proxy, pour le pas suivant.
     *
     * @param node node racine du corps dans l'asset
     * @param position position monde absolue, en blocs
     * @param rotation quaternion {@code (x, y, z, w)}
     */
    public record KinematicPose(int node, double[] position, float[] rotation) {

        /** Vérifie les tailles. */
        public KinematicPose {
            if (position.length != 3 || rotation.length != 4) {
                throw new IllegalArgumentException("une pose : position à 3 composantes, quaternion à 4");
            }
        }
    }

    /** Taille de l'état restauré d'un corps ({@code RestoredBody}), en octets. */
    public static final int RESTORED_BODY_BYTES = 64;

    /** Taille de l'état restauré d'un joint ({@code RestoredJoint}), en octets. */
    public static final int RESTORED_JOINT_BYTES = 8;

    /** Drapeau d'un {@code RestoredJoint} : le joint est rompu. */
    public static final int RESTORED_JOINT_BROKEN = 1;

    /**
     * L'état qu'une sauvegarde a gardé d'une assembly (ADR-153 D3), rendu à sa création par le natif,
     * sans événement : un corps par corps de sa definition compilée, dans le même ordre, puis un joint
     * par joint. Le natif abandonne l'assembly si les nombres ne sont pas ceux de la definition.
     *
     * @param bodies pose et vitesses de chaque corps
     * @param joints état de chaque joint, dans l'ordre de la definition
     */
    public record Restored(List<RestoredBody> bodies, List<RestoredJoint> joints) {}

    /**
     * La pose monde et les vitesses monde d'un corps restauré.
     *
     * @param position position monde {@code [x, y, z]}, en blocs
     * @param rotation quaternion {@code [x, y, z, w]}
     * @param linear vitesse linéaire {@code [x, y, z]}, en m/s
     * @param angular vitesse angulaire {@code [x, y, z]}, en rad/s
     */
    public record RestoredBody(double[] position, float[] rotation, float[] linear, float[] angular) {}

    /**
     * L'état d'un joint restauré.
     *
     * @param broken le joint est rompu
     * @param misalignment désalignement de son ancrage, en blocs ; 0 ne grippe pas
     * @param motorPosition rampe ou position tenue par son moteur commandé (ADR-216 D4) ; {@code NaN} : aucune. Elle
     *     ne part pas avec {@code CREATE_ASSEMBLY} : la première consigne la porte.
     */
    public record RestoredJoint(boolean broken, float misalignment, float motorPosition) {

        /**
         * Un joint sans moteur commandé à reprendre.
         *
         * @param broken le joint est rompu
         * @param misalignment désalignement de son ancrage, en blocs
         */
        public RestoredJoint(boolean broken, float misalignment) {
            this(broken, misalignment, Float.NaN);
        }
    }

    /** {@code body_kind} : corps statique (miroir de {@code BodyKind::Static}). */
    public static final int BODY_STATIC = 0;

    /** {@code body_kind} : corps cinématique ({@code BodyKind::Kinematic}). */
    public static final int BODY_KINEMATIC = 1;

    /** {@code body_kind} : corps dynamique ({@code BodyKind::Dynamic}). */
    public static final int BODY_DYNAMIC = 2;

    /** Opcode {@code SET_WORLD_COLLISION} (C-38, ADR-117). */
    public static final int OP_SET_WORLD_COLLISION = 6;

    /** Opcode {@code SET_WORLD_HEIGHTFIELD} (C-38, ADR-117). */
    public static final int OP_SET_WORLD_HEIGHTFIELD = 7;

    /** Opcode {@code SET_WORLD_FLUID} (C-38, ADR-117). */
    public static final int OP_SET_WORLD_FLUID = 8;

    /** Opcode {@code REMOVE_WORLD_COLLISION} (C-38, ADR-117). */
    public static final int OP_REMOVE_WORLD_COLLISION = 9;

    /** Opcode {@code REMOVE_WORLD_FLUID} (C-38, ADR-117). */
    public static final int OP_REMOVE_WORLD_FLUID = 10;

    /** Taille de l'en-tête {@code SetWorldCollision}, en octets (hors boîtes). */
    public static final int SET_WORLD_COLLISION_HEADER_BYTES = 32;

    /** Taille de l'en-tête {@code SetWorldHeightfield}, en octets (hors hauteurs). */
    public static final int SET_WORLD_HEIGHTFIELD_HEADER_BYTES = 48;

    /** Taille de l'en-tête {@code SetWorldFluid}, en octets (hors boîtes). */
    public static final int SET_WORLD_FLUID_HEADER_BYTES = 32;

    /** Taille d'une boîte de fluide, en octets : sept {@code float}, la masse volumique en septième (ADR-213 D3). */
    public static final int FLUID_BOX_BYTES = 28;

    /** Taille du payload {@code RemoveWorldTile}, en octets. */
    public static final int REMOVE_WORLD_TILE_BYTES = 24;

    /** Octets d'une boîte {@code [f32;6]} sur la frontière. */
    public static final int BOX_BYTES = 24;

    /**
     * Plafond de boîtes d'une tuile (le natif refuse au-delà, ADR-117 / R-641) : au-delà,
     * la collision doit passer en champ de hauteurs.
     */
    public static final int MAX_WORLD_TILE_BOXES = 4096;

    /** Matériaux au plus dans la palette d'une tuile (ADR-180), miroir de {@code MAX_TILE_PALETTE} au natif. */
    public static final int MAX_TILE_PALETTE = 16;

    /** Plafond des dimensions d'un champ de hauteurs de tuile (ADR-117). */
    public static final int MAX_WORLD_HEIGHTFIELD_DIM = 64;

    /** Opcode {@code SET_OBSERVERS} (ADR-123 §2). */
    public static final int OP_SET_OBSERVERS = 11;

    /** Opcode {@code SET_ENTITY_PROXIES} (ADR-123 §5). */
    public static final int OP_SET_ENTITY_PROXIES = 12;

    /** Opcode {@code SET_PHYSICS_MATERIALS} (ADR-149). */
    public static final int OP_SET_PHYSICS_MATERIALS = 13;

    /** Taille de l'en-tête {@code SetPhysicsMaterials}, en octets (hors matériaux). */
    public static final int SET_PHYSICS_MATERIALS_HEADER_BYTES = 8;

    /** Taille d'une entrée DM-07, alignement compris. */
    public static final int PHYSICS_MATERIAL_BYTES = 120;

    /** Index « aucun matériau » d'une tuile ({@code NO_MATERIAL}, ADR-149). */
    public static final int NO_MATERIAL = 0xFFFF;

    /** Opcode {@code JAM_JOINT} (ADR-151 D6, D7). */
    public static final int OP_JAM_JOINT = 14;

    /** Taille du payload {@code JamJoint}, en octets. */
    public static final int JAM_JOINT_BYTES = 16;

    /** Opcode {@code BREAK_JOINT} (ADR-151 D5, D7). */
    public static final int OP_BREAK_JOINT = 15;

    /** Taille du payload {@code BreakJoint}, en octets. */
    public static final int BREAK_JOINT_BYTES = 12;

    /** Opcode {@code SET_VEHICLE_INPUT} (ADR-159, tranche 3). */
    public static final int OP_SET_VEHICLE_INPUT = 17;

    /** Opcode {@code SET_PARAMETERS} (ADR-167 D6). */
    public static final int OP_SET_PARAMETERS = 18;

    /**
     * Taille de l'en-tête {@code SetParameters}, en octets : le handle, cinquante-neuf valeurs, le nombre de rapports.
     * 168 depuis le rapport de chaque couplage (ADR-188 D5), 232 depuis la poussée de chaque propulseur (ADR-204 D2), 240
     * depuis l'équilibre (ADR-215 D7), 248 depuis la force et l'échelle de vitesse des pattes (ADR-219 D9).
     */
    public static final int SET_PARAMETERS_BYTES = 248;

    /**
     * Les paramètres que porte l'en-tête de {@code SET_PARAMETERS}, dans son ordre (ADR-167 D6) ; les rapports
     * suivent, en table.
     */
    public static final List<String> PARAMETER_FIELDS = List.of(Parameters.MASS, Parameters.ENGINE_TORQUE,
            Parameters.ENGINE_MAX_RPM, Parameters.FINAL_DRIVE, Parameters.SHIFT_TIME, Parameters.BRAKES_FRONT,
            Parameters.BRAKES_REAR, Parameters.BRAKES_HANDBRAKE, Parameters.TIRES_GRIP, Parameters.SUSPENSION_STIFFNESS,
            Parameters.SUSPENSION_DAMPING, Parameters.STEERING_MAX_ANGLE, Parameters.AERO_DRAG,
            Parameters.AERO_DOWNFORCE_FRONT, Parameters.AERO_DOWNFORCE_REAR,
            // ADR-182 D4 : le couple de chaque moteur électrique, à son rang (AssemblyParameters.fields).
            AssemblyParameters.MOTOR_SLOT + 0, AssemblyParameters.MOTOR_SLOT + 1, AssemblyParameters.MOTOR_SLOT + 2,
            AssemblyParameters.MOTOR_SLOT + 3,
            // ADR-182, F : le facteur de la récupération de chacun.
            AssemblyParameters.REGEN_SLOT + 0, AssemblyParameters.REGEN_SLOT + 1, AssemblyParameters.REGEN_SLOT + 2,
            AssemblyParameters.REGEN_SLOT + 3,
            // ADR-188 D5 : le rapport de chaque couplage, en valeur absolue, à son rang dans la definition.
            AssemblyParameters.COUPLING_SLOT + 0, AssemblyParameters.COUPLING_SLOT + 1,
            AssemblyParameters.COUPLING_SLOT + 2, AssemblyParameters.COUPLING_SLOT + 3,
            AssemblyParameters.COUPLING_SLOT + 4, AssemblyParameters.COUPLING_SLOT + 5,
            AssemblyParameters.COUPLING_SLOT + 6, AssemblyParameters.COUPLING_SLOT + 7,
            AssemblyParameters.COUPLING_SLOT + 8, AssemblyParameters.COUPLING_SLOT + 9,
            AssemblyParameters.COUPLING_SLOT + 10, AssemblyParameters.COUPLING_SLOT + 11,
            AssemblyParameters.COUPLING_SLOT + 12, AssemblyParameters.COUPLING_SLOT + 13,
            AssemblyParameters.COUPLING_SLOT + 14, AssemblyParameters.COUPLING_SLOT + 15,
            // ADR-204 D2 : la poussée maximale de chaque propulseur, à son rang dans la definition.
            AssemblyParameters.THRUSTER_SLOT + 0, AssemblyParameters.THRUSTER_SLOT + 1,
            AssemblyParameters.THRUSTER_SLOT + 2, AssemblyParameters.THRUSTER_SLOT + 3,
            AssemblyParameters.THRUSTER_SLOT + 4, AssemblyParameters.THRUSTER_SLOT + 5,
            AssemblyParameters.THRUSTER_SLOT + 6, AssemblyParameters.THRUSTER_SLOT + 7,
            AssemblyParameters.THRUSTER_SLOT + 8, AssemblyParameters.THRUSTER_SLOT + 9,
            AssemblyParameters.THRUSTER_SLOT + 10, AssemblyParameters.THRUSTER_SLOT + 11,
            AssemblyParameters.THRUSTER_SLOT + 12, AssemblyParameters.THRUSTER_SLOT + 13,
            AssemblyParameters.THRUSTER_SLOT + 14, AssemblyParameters.THRUSTER_SLOT + 15,
            // ADR-215 D7 : le facteur et le couple de l'équilibre (ADR-219 D4 : aussi celui d'un marcheur).
            Parameters.BALANCE_ASSIST, Parameters.BALANCE_MAX_TORQUE,
            // ADR-219 D9 : la force la plus forte d'un pied, et le facteur de la vitesse voulue d'un marcheur.
            Parameters.LEGS_MAX_FORCE, Parameters.LEGS_SPEED_SCALE);

    /** Opcode {@code SET_THRUSTERS} : la commande de chaque propulseur d'un véhicule (ADR-204 D3, D8). */
    public static final int OP_SET_THRUSTERS = 35;

    /** Taille de l'en-tête {@code SetThrusters}, en octets : le handle, le nombre de commandes, les drapeaux. */
    public static final int SET_THRUSTERS_BYTES = 12;

    /** Drapeau de {@code SET_THRUSTERS} : un niveau par propulseur suit les commandes (ADR-204 D8). */
    public static final int THRUSTERS_LEVELS = 1;

    /** Au plus ce nombre de propulseurs par véhicule ({@code MAX_THRUSTERS} du natif, ADR-204 D2). */
    public static final int MAX_THRUSTERS = 16;

    /**
     * Opcode {@code SET_SURFACES} : la commande et les facteurs d'instance de chaque surface à incidence d'un véhicule
     * (ADR-214 D4, CAP-96).
     */
    public static final int OP_SET_SURFACES = 59;

    /** Taille de l'en-tête {@code SetSurfaces}, en octets : le handle, le nombre de surfaces, 2 octets à 0. */
    public static final int SET_SURFACES_BYTES = 12;

    /** Taille d'une surface de {@code SET_SURFACES}, en octets : commande, portance, traînée en {@code f32}. */
    public static final int SURFACE_ENTRY_BYTES = 12;

    /** Au plus ce nombre de surfaces à incidence par véhicule ({@code MAX_FOILS} du natif, ADR-214 D4). */
    public static final int MAX_SURFACES = 32;

    /**
     * Opcode {@code SET_ENVELOPES} : la commande du brûleur et le volume de chaque enveloppe plus légère que l'air d'un
     * véhicule (ADR-214 D7, CAP-63).
     */
    public static final int OP_SET_ENVELOPES = 60;

    /** Taille de l'en-tête {@code SetEnvelopes}, en octets : le handle, le nombre d'enveloppes, 2 octets à 0. */
    public static final int SET_ENVELOPES_BYTES = 12;

    /** Taille d'une enveloppe de {@code SET_ENVELOPES}, en octets : commande du brûleur, volume en {@code f32}. */
    public static final int ENVELOPE_ENTRY_BYTES = 8;

    /** Au plus ce nombre d'enveloppes par véhicule ({@code MAX_ENVELOPES} du natif, ADR-214 D7). */
    public static final int MAX_ENVELOPES = 16;

    /** Opcode {@code SET_JOINT_MOTORS} : la consigne des moteurs de joints d'une assembly (CAP-77, ADR-216 D3). */
    public static final int OP_SET_JOINT_MOTORS = 38;

    /** Taille de l'en-tête {@code SetJointMotors}, en octets : le handle, le nombre de consignes, 2 octets à 0. */
    public static final int SET_JOINT_MOTORS_BYTES = 12;

    /** Taille d'une consigne de moteur, en octets ({@code JointMotorOrder}). */
    public static final int JOINT_MOTOR_BYTES = 20;

    /** Drapeau d'une consigne : sa position est celle qu'une sauvegarde a gardée. */
    public static final int JOINT_MOTOR_POSITION = 1;

    /** Consignes d'une commande, au plus : un joint par consigne (R-190). */
    public static final int MAX_JOINT_MOTORS = 128;

    /** Opcode {@code SET_MOVING_SURFACES} : la commande de chaque surface mobile d'une assembly (CAP-78, ADR-216 D6). */
    public static final int OP_SET_MOVING_SURFACES = 63;

    /** Taille de l'en-tête {@code SetMovingSurfaces}, en octets : le handle, le nombre de commandes, 2 octets à 0. */
    public static final int SET_MOVING_SURFACES_BYTES = 12;

    /** Au plus ce nombre de surfaces mobiles par assembly ({@code MAX_SET_MOVING_SURFACES} du natif, ADR-216 D5). */
    public static final int MAX_MOVING_SURFACES = 16;

    /** Opcode {@code SET_LOADS} : les charges portées d'une assembly (CAP-34, ADR-217 D7). */
    public static final int OP_SET_LOADS = 43;

    /** Taille de l'en-tête {@code SetLoads}, en octets : le handle, le nombre d'entrées, 2 octets à 0. */
    public static final int SET_LOADS_BYTES = 12;

    /** Taille d'une charge, en octets ({@code LoadEntry}). */
    public static final int LOAD_BYTES = 48;

    /**
     * Charges d'une commande, au plus ({@code MAX_LOAD_ENTRIES} du natif) : seize charges portées (ADR-217 D7) et seize
     * ballasts (ADR-213 D6), qui pèsent par le même chemin.
     */
    public static final int MAX_LOADS = 32;

    /**
     * Opcode {@code SET_WATER} : les flotteurs, la traînée et l'amortissement dans l'eau d'une assembly (CAP-18,
     * ADR-213 D2).
     */
    public static final int OP_SET_WATER = 55;

    /** Taille de l'en-tête {@code SetWater}, en octets : le handle, le nombre, les drapeaux, la traînée, l'amortissement. */
    public static final int SET_WATER_BYTES = 28;

    /** Taille d'un flotteur ({@code FloatEntry} du natif), en octets. */
    public static final int FLOAT_BYTES = 48;

    /** Flotteurs d'une commande, au plus ({@code MAX_FLOAT_ENTRIES} du natif, ADR-213 D2). */
    public static final int MAX_FLOATS = 64;

    /** Opcode {@code SET_PROPELLERS} : l'hélice des propulseurs d'un véhicule (CAP-17, ADR-213 D4). */
    public static final int OP_SET_PROPELLERS = 56;

    /** Taille de l'en-tête {@code SetPropellers}, en octets : le handle, le nombre. */
    public static final int SET_PROPELLERS_BYTES = 12;

    /** Taille d'une hélice ({@code PropellerEntry} du natif), en octets. */
    public static final int PROPELLER_BYTES = 20;

    /** Hélices d'une commande, au plus : une par propulseur ({@code MAX_THRUSTERS} du natif). */
    public static final int MAX_PROPELLERS = 16;

    /** Opcode {@code SET_GIMBALS} : la poussée vectorielle des propulseurs d'un véhicule (ADR-213 D5, A247). */
    public static final int OP_SET_GIMBALS = 97;

    /** Taille de l'en-tête {@code SetGimbals}, en octets : le handle, le nombre. */
    public static final int SET_GIMBALS_BYTES = 12;

    /** Taille d'une poussée vectorielle ({@code GimbalEntry} du natif), en octets. */
    public static final int GIMBAL_BYTES = 24;

    /** Opcode {@code SET_ROTORS} : le rotor et la courbe d'entrée des propulseurs d'un véhicule (CAP-17, ADR-214 D5). */
    public static final int OP_SET_ROTORS = 73;

    /** Taille de l'en-tête {@code SetRotors}, en octets : le handle, le nombre. */
    public static final int SET_ROTORS_BYTES = 12;

    /** Taille d'un rotor ({@code RotorEntry} du natif), en octets. */
    public static final int ROTOR_BYTES = 128;

    /** Opcode {@code SET_ATTACHMENT_FEEDS} : ce qui coule d'une extrémité d'une attache à l'autre (ADR-229, CAP-102). */
    public static final int OP_SET_ATTACHMENT_FEEDS = 136;

    /** Taille de l'en-tête de {@code SET_ATTACHMENT_FEEDS}, en octets. */
    public static final int SET_ATTACHMENT_FEEDS_BYTES = 40;

    /** Taille d'un versement de {@code SET_ATTACHMENT_FEEDS}, en octets. */
    public static final int ATTACHMENT_FEED_BYTES = 8;

    /** Opcode {@code SET_PAIR_EXCLUSION} : écarter la collision de deux assemblies jusqu'à leur dégagement (ADR-214 D10). */
    public static final int OP_SET_PAIR_EXCLUSION = 75;

    /** Taille de {@code SetPairExclusion}, en octets : deux handles, la marge, les deux nombres de ticks. */
    public static final int SET_PAIR_EXCLUSION_BYTES = 24;

    /** Opcode {@code SET_TEMPERATURES} : les températures qu'une sauvegarde a gardées (ADR-214 D6, D7). */
    public static final int OP_SET_TEMPERATURES = 74;

    /** Taille de l'en-tête {@code SetTemperatures}, en octets : le handle, les deux nombres. */
    public static final int SET_TEMPERATURES_BYTES = 12;

    /** Opcode {@code SET_WHEEL_TORQUES} : le couple posé sur chaque roue d'un véhicule (R-1082, ADR-167 D9). */
    public static final int OP_SET_WHEEL_TORQUES = 19;

    /** Taille de l'en-tête {@code SetWheelTorques}, en octets : le handle, le nombre de couples. */
    public static final int SET_WHEEL_TORQUES_BYTES = 12;

    /** Couples d'un véhicule, au plus : un par roue (R-1052). */
    public static final int MAX_WHEEL_TORQUES = 32;

    /** Opcode {@code SET_TRACK_TORQUES} : le couple posé sur le barbotin de chaque chenille (ADR-217 D3, CAP-61). */
    public static final int OP_SET_TRACK_TORQUES = 79;

    /** Taille de l'en-tête {@code SetTrackTorques}, en octets : le handle, le nombre de couples. */
    public static final int SET_TRACK_TORQUES_BYTES = 12;

    /** Couples d'un véhicule, au plus : un par chenille ({@code MAX} des chenilles d'ADR-217 D1). */
    public static final int MAX_TRACK_TORQUES = 8;

    /** Opcode {@code SET_SIM_MODE} : le rôle de tous les mondes de la simulation (ADR-168 D1). */
    public static final int OP_SET_SIM_MODE = 20;

    /** Opcode {@code SET_STATE_EXPORT} : l'export de l'état complet d'une assembly à chaque collecte (ADR-168 D1). */
    public static final int OP_SET_STATE_EXPORT = 21;

    /** Opcode {@code SET_ASSEMBLY_STATE} : la restauration de l'état complet d'une assembly vivante (ADR-168 D1). */
    public static final int OP_SET_ASSEMBLY_STATE = 22;

    /** Le serveur : il fait foi. */
    public static final int SIM_MODE_SERVER = 0;

    /** Un client qui interpole : aucun sous-pas. */
    public static final int SIM_MODE_CLIENT = 1;

    /** Un client qui prédit le véhicule qu'il pilote (R-1680) : le monde avance, rien n'y fait foi. */
    public static final int SIM_MODE_CLIENT_PREDICTED = 2;

    /** Taille de l'en-tête {@code SetAssemblyState}, en octets : le handle, la longueur du bloc. */
    public static final int SET_ASSEMBLY_STATE_BYTES = 12;

    /**
     * Le plus grand bloc d'état, en octets (miroir de {@code world::state::MAX_STATE_BYTES}) : 64 corps, 128 joints,
     * 16 couplages (ADR-201 D1), un véhicule de 32 roues (120 octets depuis le bloc 9, ADR-208 D3) et de 16
     * propulseurs de 8 octets (ADR-204 D3) ; 24 octets par joint depuis le bloc 10, le moteur commandé avec lui
     * (ADR-216 D4) ; depuis le bloc 11, un en-tête de 24 octets, 8 chenilles de 8 octets (ADR-217 D3), un marcheur de
     * 24 octets et 32 pattes de 48 (ADR-219 D8 ; 56 et 88 depuis le bloc 13, sa commande et ses pas imposés), 32 bogies de 8 octets (ADR-218 D9) ; depuis le bloc 12, 32 surfaces à
     * incidence de 8 octets (ADR-214 D4), et 16 enveloppes de 8 octets (ADR-214 D7, le bloc 12 prolongé) : 4 octets de
     * valeur et 4 à zéro, pour que le bloc reste un multiple de 8 ; puis, le bloc 12 réuni, un en-tête de 32 octets et
     * 16 surfaces mobiles de 8 octets (ADR-216 D6).
     */
    public static final int MAX_ASSEMBLY_STATE_BYTES = 32 + 64 * 64 + 128 * 24 + 16 * 8 + 120 + 32 * 40 + 16 * 8 + 8 * 8
            + 56 + 32 * 88 + 32 * 8 + 16 * 8 + 32 * 8 + 16 * 8;

    /**
     * Taille du payload {@code SetVehicleInput}, en octets : le handle, l'entrée de 12.8 avec tangage, roulis, lacet et
     * seize commandes (36 octets, ADR-208 D3), les drapeaux.
     */
    public static final int SET_VEHICLE_INPUT_BYTES = 48;

    /** Drapeau {@code DRIVER} de {@code SetVehicleInput} : le siège {@code driver} est occupé (ADR-159 D8). */
    public static final int VEHICLE_INPUT_DRIVER = 1;

    /**
     * Drapeau {@code REPLAY} de {@code SetVehicleInput} : le pas qui suit rejoue une entrée déjà jouée, le monde prédit ne
     * se rebase pas à la fin de ce tick (ADR-207 D4).
     */
    public static final int VEHICLE_INPUT_REPLAY = 2;

    /** Le contact mis, dans {@code VehicleInput::native_flags} du natif (ADR-176 D1) : {@code vehicle_input_flags::IGNITION}. */
    public static final int VEHICLE_INPUT_IGNITION = 1;

    /** Le premier bit des moteurs électriques dans {@code native_flags} : {@code native_input_flags::motor(0)}. */
    public static final int VEHICLE_INPUT_MOTORS_SHIFT = 1;

    /** Opcode {@code ANIMATE_ASSEMBLY} (ADR-155) : une commande d'animation pour une assembly. */
    public static final int OP_ANIMATE_ASSEMBLY = 16;

    /** Taille du payload {@code AnimateAssembly}, en octets, sans les nodes du masque. */
    public static final int ANIMATE_ASSEMBLY_BYTES = 48;

    /** Plus grand rang de joint : il tient sur un {@code u16}. */
    public static final int MAX_JOINT_INDEX = 0xFFFF;

    /** Taille de l'en-tête {@code SetObservers}, en octets (hors positions). */
    public static final int SET_OBSERVERS_HEADER_BYTES = 16;

    /** Octets d'une position d'observateur {@code [f64;3]} sur la frontière. */
    public static final int OBSERVER_BYTES = 24;

    /** Taille de l'en-tête {@code SetEntityProxies}, en octets (hors proxies). */
    public static final int SET_ENTITY_PROXIES_HEADER_BYTES = 16;

    /** Taille d'un {@code EntityProxyDesc} sur la frontière, en octets. */
    public static final int ENTITY_PROXY_BYTES = 56;

    /** Plafond d'observateurs d'une dimension pour un tick (le natif refuse au-delà, ADR-123 §2). */
    public static final int MAX_OBSERVERS = 1024;

    /** Plafond de proxies d'une dimension pour un tick (le natif refuse au-delà, ADR-123 §5). */
    public static final int MAX_ENTITY_PROXIES = 4096;

    /** Forme de proxy : l'AABB de l'entité ({@code entity_proxy_shape::BOX}). */
    public static final int PROXY_BOX = 0;

    /** Forme de proxy : capsule verticale, un être vivant ({@code entity_proxy_shape::CAPSULE}). */
    public static final int PROXY_CAPSULE = 1;

    /**
     * Une entité vanilla vue par la physique pour un tick (R-614, ADR-123 §5) : le natif en fait
     * un corps cinématique temporaire, à sa vitesse, que les assemblies heurtent.
     *
     * @param entity identifiant réseau de l'entité, qui la nomme aussi dans les événements de
     *     contact
     * @param center centre de l'AABB, monde, en blocs {@code [x, y, z]}
     * @param halfExtents demi-dimensions de l'AABB {@code [x, y, z]}
     * @param velocity vitesse de l'entité {@code [x, y, z]}, en m/s
     * @param shape {@link #PROXY_BOX} ou {@link #PROXY_CAPSULE}
     * @param mass masse en kg, {@code 0} : infinie (ADR-178 D6)
     */
    public record EntityProxy(int entity, double[] center, float[] halfExtents, float[] velocity, int shape, double mass) {

        /**
         * Un proxy de masse infinie.
         *
         * @param entity son identifiant
         * @param center son centre
         * @param halfExtents ses demi-dimensions
         * @param velocity sa vitesse
         * @param shape sa forme
         */
        public EntityProxy(int entity, double[] center, float[] halfExtents, float[] velocity, int shape) {
            this(entity, center, halfExtents, velocity, shape, 0.0);
        }

        /** Valide la forme du descripteur ; les valeurs inutilisables, le natif les ignore. */
        public EntityProxy {
            if (center.length != 3 || halfExtents.length != 3 || velocity.length != 3) {
                throw new IllegalArgumentException("centre, demi-dimensions et vitesse ont 3 composantes");
            }
            if (shape != PROXY_BOX && shape != PROXY_CAPSULE) {
                throw new IllegalArgumentException("forme de proxy inconnue : " + shape);
            }
            if (!(mass >= 0.0 && mass <= 6553.5)) {
                throw new IllegalArgumentException("masse de proxy hors de [0, 6553,5] kg : " + mass);
            }
        }
    }

    private final List<byte[]> commands = new ArrayList<>();
    /** Les impacts d'origine Minecraft du tick, à écrire dans {@code IMPACT_IN} (ADR-236 D9), 64 octets chacun. */
    private final List<byte[]> impacts = new ArrayList<>();
    /** Vrai le temps d'écrire la création d'un proxy cinématique ({@link #createKinematicAssembly}). */
    private boolean kinematicNext;

    /**
     * Ajoute une commande {@code SET_DIMENSION_ENV} (§10.6).
     *
     * @param dimension identifiant de la dimension visée
     * @param gravity gravité {@code [x, y, z]}, en m/s²
     * @param wind vent {@code [x, y, z]}, en m/s
     * @param fluidSurface altitude de la surface du fluide (ignorée si {@code !fluid})
     * @param fluidDensity masse volumique du fluide (ignorée si {@code !fluid})
     * @param fluid vrai si un fluide est présent ({@link #FLUID_PRESENT})
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setDimensionEnv(
            long dimension,
            float[] gravity,
            float[] wind,
            float fluidSurface,
            float fluidDensity,
            boolean fluid) {
        return setDimensionEnv(dimension, gravity, wind, fluidSurface, fluidDensity, fluid, null, null, 0);
    }

    /**
     * Ajoute une commande {@code SET_DIMENSION_ENV} sans fluide, avec l'air et les rafales de la dimension, chacun facultatif
     * (ADR-214 D1, D2).
     *
     * @param dimension identifiant de la dimension visée
     * @param gravity gravité {@code [x, y, z]}, en m/s²
     * @param wind vent {@code [x, y, z]}, en m/s
     * @param air {@code [density, reference_y, scale_height, temperature]}, ou {@code null} : l'air standard
     * @param gusts {@code [amplitude, length, period, vertical]}, ou {@code null} : aucune rafale
     * @param seed la graine des rafales
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setDimensionEnv(long dimension, float[] gravity, float[] wind, float[] air, float[] gusts,
            int seed) {
        return setDimensionEnv(dimension, gravity, wind, 0f, 0f, false, air, gusts, seed);
    }

    /**
     * Ajoute une commande {@code SET_ENV_ZONES} (ADR-214 D3) : les zones d'environnement d'une dimension, dans l'ordre où
     * elles s'appliquent ; elles remplacent les précédentes, une liste vide les retire.
     *
     * @param dimension identifiant de la dimension visée
     * @param zones les zones, dans leur ordre
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setEnvZones(long dimension, java.util.List<dev.axion.api.physics.EnvironmentZone> zones) {
        int payload = SET_ENV_ZONES_BYTES + zones.size() * ENV_ZONE_BYTES;
        ByteBuffer command = ByteBuffer.allocate(COMMAND_HEADER_BYTES + payload).order(ByteOrder.LITTLE_ENDIAN);
        command.putInt(OP_SET_ENV_ZONES);
        command.putInt(payload);
        command.putLong(dimension);
        command.putInt(zones.size());
        command.putInt(0);
        for (dev.axion.api.physics.EnvironmentZone zone : zones) {
            int start = command.position();
            command.putInt(zone.shape().ordinal());
            int mask = 0;
            int ops = 0;
            if (zone.wind() != null) {
                mask |= 1;
                ops |= zone.wind().operation().ordinal();
            }
            if (zone.gravity() != null) {
                mask |= 1 << 1;
                ops |= zone.gravity().operation().ordinal() << 2;
            }
            if (zone.airDensity() != null) {
                mask |= 1 << 2;
                ops |= zone.airDensity().operation().ordinal() << 4;
            }
            if (zone.airTemperature() != null) {
                mask |= 1 << 3;
                ops |= zone.airTemperature().operation().ordinal() << 6;
            }
            if (zone.grip() != null) {
                mask |= 1 << 4;
                ops |= zone.grip().operation().ordinal() << 8;
            }
            if (zone.gusts() != null) {
                mask |= 1 << 5;
            }
            command.putInt(mask);
            command.putInt(ops);
            command.putFloat((float) zone.fade());
            for (dev.axion.api.physics.DimensionEnvironment.Vector point : new dev.axion.api.physics.DimensionEnvironment
                    .Vector[] {zone.min(), zone.max()}) {
                command.putDouble(point.x());
                command.putDouble(point.y());
                command.putDouble(point.z());
            }
            putVector(command, zone.wind() == null ? null : zone.wind().value());
            putVector(command, zone.gravity() == null ? null : zone.gravity().value());
            command.putFloat(zone.airDensity() == null ? 0f : (float) zone.airDensity().value());
            command.putFloat(zone.airTemperature() == null ? 0f : (float) zone.airTemperature().value());
            command.putFloat(zone.grip() == null ? 0f : (float) zone.grip().value());
            dev.axion.api.physics.DimensionEnvironment.Gusts gusts = zone.gusts();
            command.putFloat(gusts == null ? 0f : (float) gusts.amplitude());
            command.putFloat(gusts == null ? 0f : (float) gusts.length());
            command.putFloat(gusts == null ? 0f : (float) gusts.period());
            command.putFloat(gusts == null ? 0f : (float) gusts.vertical());
            command.putInt(gusts == null ? 0 : gusts.seed());
            // Les huit derniers octets d'une zone sont réservés, laissés à zéro.
            command.position(start + ENV_ZONE_BYTES);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_RAIL_TRACK} (ADR-218 D2) : la voie du monde {@code id} d'une dimension, ses bouts
     * dans l'ordre de parcours ; elle remplace celle du même identifiant.
     *
     * @param dimension identifiant de la dimension visée
     * @param id l'identifiant de la voie, positif
     * @param path la voie : ses bouts, ouverte ou fermée
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException moins de deux bouts, plus de {@link #MAX_RAIL_TRACK_ENDS}, ou un identifiant
     *     négatif
     */
    public SimCommandStream setRailTrack(long dimension, int id, dev.axion.world.RailBlockPaths.Path path) {
        java.util.List<dev.axion.world.RailBlockPaths.End> ends = path.ends();
        if (id < 0 || ends.size() < 2 || ends.size() > MAX_RAIL_TRACK_ENDS) {
            throw new IllegalArgumentException("voie " + id + " de " + ends.size() + " bouts");
        }
        int payload = SET_RAIL_TRACK_BYTES + ends.size() * RAIL_TRACK_END_BYTES;
        ByteBuffer command = beginCommand(OP_SET_RAIL_TRACK, payload);
        command.putLong(dimension);
        command.putInt(id);
        command.putShort((short) ends.size());
        command.putShort((short) (path.closed() ? 1 : 0));
        for (dev.axion.world.RailBlockPaths.End end : ends) {
            command.putDouble(end.x());
            command.putDouble(end.y());
            command.putDouble(end.z());
            command.putFloat((float) end.tx());
            command.putFloat((float) end.ty());
            command.putFloat((float) end.tz());
            command.putFloat((float) end.ux());
            command.putFloat((float) end.uy());
            command.putFloat((float) end.uz());
            command.put((byte) end.kind());
            command.put(new byte[7]);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Une section d'une voie de modèle, pour {@link #setModelRailTrack} : du bout {@code from} au bout {@code to}.
     *
     * @param from le rang du bout où elle commence
     * @param to le rang du bout où elle finit
     * @param kind son genre, de 1 (chaîne) à 4 (lanceur)
     * @param speed la vitesse visée, en m/s
     * @param force l'effort par essieu, en newtons
     */
    public record RailSection(int from, int to, int kind, float speed, float force) {}

    /**
     * Ajoute une commande {@code SET_RAIL_TRACK} avec {@code EXTRA} (ADR-218 D2, tranche 3) : la voie {@code id} portée
     * par le corps de rang {@code body} d'une assembly, ses bouts au repère de ce corps, et ses sections.
     *
     * @param dimension identifiant de la dimension de l'assembly
     * @param id l'identifiant de la voie, positif
     * @param handleIndex rang du handle de l'assembly
     * @param handleGeneration génération du handle
     * @param body le rang du corps porteur dans l'assembly
     * @param ends les bouts, neuf {@code float} chacun : la position au repère du corps, la tangente, le haut,
     *     {@code [x, y, z, tx, ty, tz, ux, uy, uz]}
     * @param closed la voie se referme
     * @param sections ses sections, au plus 32
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException moins de deux bouts, trop de bouts ou de sections, un identifiant négatif
     */
    public SimCommandStream setModelRailTrack(long dimension, int id, int handleIndex, int handleGeneration, int body,
            java.util.List<float[]> ends, boolean closed, java.util.List<RailSection> sections) {
        if (id < 0 || ends.size() < 2 || ends.size() > MAX_RAIL_TRACK_ENDS || sections.size() > 32
                || body < 0 || body > 0xFFFF) {
            throw new IllegalArgumentException("voie de modèle " + id + " de " + ends.size() + " bouts et "
                    + sections.size() + " sections");
        }
        int payload = SET_RAIL_TRACK_BYTES + RAIL_TRACK_EXTRA_BYTES + ends.size() * RAIL_TRACK_END_BYTES
                + sections.size() * RAIL_TRACK_EXTRA_BYTES;
        ByteBuffer command = beginCommand(OP_SET_RAIL_TRACK, payload);
        command.putLong(dimension);
        command.putInt(id);
        command.putShort((short) ends.size());
        command.putShort((short) (RAIL_TRACK_EXTRA | (closed ? RAIL_TRACK_CLOSED : 0)));
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putShort((short) body);
        command.putShort((short) sections.size());
        command.putInt(0);
        for (float[] end : ends) {
            command.putDouble(end[0]);
            command.putDouble(end[1]);
            command.putDouble(end[2]);
            for (int k = 3; k < 9; k++) {
                command.putFloat(end[k]);
            }
            command.put(new byte[8]);
        }
        for (RailSection section : sections) {
            command.putShort((short) section.from());
            command.putShort((short) section.to());
            command.put((byte) section.kind());
            command.put(new byte[3]);
            command.putFloat(section.speed());
            command.putFloat(section.force());
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_RAIL_TRACK} avec {@code CONTROLS} (ADR-218 D6) : les sections en marche et les
     * aiguillages d'une voie existante.
     *
     * @param dimension identifiant de la dimension
     * @param id l'identifiant de la voie
     * @param active bit {@code i} : la section {@code i} est en marche
     * @param nextStart la voie où continuer au premier bout, {@link #NO_RAIL_TRACK} : aucune préférence
     * @param nextEnd de même au dernier bout
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setRailControls(long dimension, int id, int active, int nextStart, int nextEnd) {
        ByteBuffer command = beginCommand(OP_SET_RAIL_TRACK, SET_RAIL_TRACK_BYTES + RAIL_TRACK_EXTRA_BYTES);
        command.putLong(dimension);
        command.putInt(id);
        command.putShort((short) 0);
        command.putShort((short) RAIL_TRACK_CONTROLS);
        command.putInt(active);
        command.putInt(nextStart);
        command.putInt(nextEnd);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code REMOVE_RAIL_TRACK} (ADR-218 D2).
     *
     * @param dimension identifiant de la dimension visée
     * @param id l'identifiant de la voie
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream removeRailTrack(long dimension, int id) {
        ByteBuffer command = beginCommand(OP_REMOVE_RAIL_TRACK, 16);
        command.putLong(dimension);
        command.putInt(id);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code PLACE_ON_RAIL} (ADR-218 D5) : les bogies de l'assembly cherchent leur voie.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream placeOnRail(int handleIndex, int handleGeneration) {
        return handleOnly(OP_PLACE_ON_RAIL, handleIndex, handleGeneration);
    }

    /**
     * Ajoute une commande {@code DERAIL} (ADR-218 D5) : les bogies de l'assembly déraillent.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream derail(int handleIndex, int handleGeneration) {
        return handleOnly(OP_DERAIL, handleIndex, handleGeneration);
    }

    /**
     * Ajoute une commande {@code SET_RAIL_REVERSE} (ADR-218 D6) : l'inverseur de la traction de l'assembly, tel qu'un
     * état sauvegardé l'a gardé.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param reverse vrai : marche arrière, accélérateur et frein échangés
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setRailReverse(int handleIndex, int handleGeneration, boolean reverse) {
        ByteBuffer command = beginCommand(OP_SET_RAIL_REVERSE, SET_RAIL_REVERSE_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putInt(reverse ? 1 : 0);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    private SimCommandStream handleOnly(int opcode, int handleIndex, int handleGeneration) {
        ByteBuffer command = beginCommand(opcode, 8);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        commands.add(command.array());
        return this;
    }

    private static void putVector(ByteBuffer command, dev.axion.api.physics.DimensionEnvironment.Vector vector) {
        command.putFloat(vector == null ? 0f : (float) vector.x());
        command.putFloat(vector == null ? 0f : (float) vector.y());
        command.putFloat(vector == null ? 0f : (float) vector.z());
    }

    /**
     * Ajoute une commande {@code SET_ENV_CLOCK} (ADR-214 D2) : le tick du serveur auquel le prochain pas de la dimension
     * correspond, l'horloge de ses rafales.
     *
     * @param dimension identifiant de la dimension visée
     * @param tick le tick du serveur, positif ou nul
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setEnvClock(long dimension, long tick) {
        ByteBuffer command = ByteBuffer.allocate(COMMAND_HEADER_BYTES + SET_ENV_CLOCK_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        command.putInt(OP_SET_ENV_CLOCK);
        command.putInt(SET_ENV_CLOCK_BYTES);
        command.putLong(dimension);
        command.putLong(tick);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_DIMENSION_ENV} avec l'air déclaré de la dimension (ADR-214 D1, {@link #AIR_PRESENT}).
     *
     * @param dimension identifiant de la dimension visée
     * @param gravity gravité {@code [x, y, z]}, en m/s²
     * @param wind vent {@code [x, y, z]}, en m/s
     * @param fluidSurface altitude de la surface du fluide (ignorée si {@code !fluid})
     * @param fluidDensity masse volumique du fluide (ignorée si {@code !fluid})
     * @param fluid vrai si un fluide est présent ({@link #FLUID_PRESENT})
     * @param airDensity masse volumique de l'air au niveau de référence, en kg/m³
     * @param airReferenceY altitude de référence, en blocs du monde
     * @param airScaleHeight hauteur d'échelle, en blocs
     * @param airTemperature température de l'air, en K
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setDimensionEnv(long dimension, float[] gravity, float[] wind, float fluidSurface,
            float fluidDensity, boolean fluid, float airDensity, float airReferenceY, float airScaleHeight,
            float airTemperature) {
        return setDimensionEnv(dimension, gravity, wind, fluidSurface, fluidDensity, fluid,
                new float[] {airDensity, airReferenceY, airScaleHeight, airTemperature}, null, 0);
    }

    private SimCommandStream setDimensionEnv(long dimension, float[] gravity, float[] wind, float fluidSurface,
            float fluidDensity, boolean fluid, float[] air, float[] gusts, int seed) {
        if ((air != null && air.length != 4) || (gusts != null && gusts.length != 4)) {
            throw new IllegalArgumentException("l'air et les rafales sont des tableaux de 4 valeurs");
        }
        if (gravity.length != 3 || wind.length != 3) {
            throw new IllegalArgumentException("gravité et vent sont des vecteurs à 3 composantes");
        }
        ByteBuffer command = ByteBuffer.allocate(COMMAND_HEADER_BYTES + SET_DIMENSION_ENV_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        command.putInt(OP_SET_DIMENSION_ENV);
        command.putInt(SET_DIMENSION_ENV_BYTES);
        command.putLong(dimension);
        command.putFloat(gravity[0]);
        command.putFloat(gravity[1]);
        command.putFloat(gravity[2]);
        command.putFloat(wind[0]);
        command.putFloat(wind[1]);
        command.putFloat(wind[2]);
        command.putFloat(fluidSurface);
        command.putFloat(fluidDensity);
        command.putInt((fluid ? FLUID_PRESENT : 0) | (air != null ? AIR_PRESENT : 0)
                | (gusts != null ? GUSTS_PRESENT : 0));
        for (int i = 0; i < 4; i++) {
            command.putFloat(air == null ? 0f : air[i]);
        }
        for (int i = 0; i < 4; i++) {
            command.putFloat(gusts == null ? 0f : gusts[i]);
        }
        command.putInt(gusts == null ? 0 : seed);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code CREATE_ASSEMBLY} sans état restauré (ADR-156 D4).
     *
     * @param handleIndex rang du handle d'assembly (routage des corps)
     * @param handleGeneration génération du handle ({@code 0} est invalide)
     * @param dimension dimension d'accueil (R-610)
     * @param position position monde de spawn {@code [x, y, z]}, en blocs
     * @param rotation quaternion de spawn {@code [x, y, z, w]}
     * @param definition empreinte de la definition compilée, celle que porte le NBT
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream createAssembly(
            int handleIndex, int handleGeneration, long dimension, double[] position, float[] rotation,
            long definition) {
        return createAssembly(handleIndex, handleGeneration, dimension, position, rotation, definition, null, false);
    }

    /**
     * Ajoute une commande {@code CREATE_ASSEMBLY} (§4.5, ADR-114 ; ADR-156 D4).
     *
     * <p>Le payload est l'en-tête {@code CreateAssembly} (72 o) — handle, dimension, pose de spawn,
     * empreinte de la definition, drapeaux —, suivi de l'état restauré s'il y en a un. L'assembly prend
     * ses corps, ses joints, ses colliders et son animation serveur de la definition compilée que le
     * natif tient sous {@code definition} ; il l'abandonne, inerte, si l'empreinte lui est inconnue ou
     * si l'état restauré ne correspond pas à ses corps et à ses joints (R-704).
     *
     * @param handleIndex rang du handle d'assembly (routage des corps)
     * @param handleGeneration génération du handle ({@code 0} est invalide)
     * @param dimension dimension d'accueil (R-610)
     * @param position position monde de spawn {@code [x, y, z]}, en blocs
     * @param rotation quaternion de spawn {@code [x, y, z, w]}
     * @param definition empreinte de la definition compilée, celle que porte le NBT
     * @param restored l'état restauré, un par corps et par joint de la definition ; {@code null} : aucun
     * @param asleep vrai si l'assembly naît endormie, ses vitesses gelées
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream createAssembly(
            int handleIndex,
            int handleGeneration,
            long dimension,
            double[] position,
            float[] rotation,
            long definition,
            Restored restored,
            boolean asleep) {
        return createAssembly(handleIndex, handleGeneration, dimension, position, rotation, definition, restored, asleep,
                false);
    }

    /**
     * Comme {@link #createAssembly(int, int, long, double[], float[], long, Restored, boolean)}, le moteur du véhicule
     * rendu tournant si {@code engineRunning} (ADR-198 D2) : celui du corps précédent tournait, le démarreur ne repart
     * pas. Sans effet natif sur une assembly qui n'est pas un véhicule.
     *
     * @param handleIndex rang du handle d'assembly (routage des corps)
     * @param handleGeneration génération du handle ({@code 0} est invalide)
     * @param dimension dimension d'accueil (R-610)
     * @param position position monde de spawn {@code [x, y, z]}, en blocs
     * @param rotation quaternion de spawn {@code [x, y, z, w]}
     * @param definition empreinte de la definition compilée, celle que porte le NBT
     * @param restored l'état restauré, un par corps et par joint de la definition ; {@code null} : aucun
     * @param asleep vrai si l'assembly naît endormie, ses vitesses gelées
     * @param engineRunning vrai si son moteur naît tournant
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream createAssembly(
            int handleIndex,
            int handleGeneration,
            long dimension,
            double[] position,
            float[] rotation,
            long definition,
            Restored restored,
            boolean asleep,
            boolean engineRunning) {
        if (position.length != 3) {
            throw new IllegalArgumentException("la position est un vecteur à 3 composantes");
        }
        if (rotation.length != 4) {
            throw new IllegalArgumentException("la rotation est un quaternion à 4 composantes");
        }
        if (restored != null) {
            checkRestored(restored);
        }
        int restoredBytes = restored == null
                ? 0
                : restored.bodies().size() * RESTORED_BODY_BYTES + restored.joints().size() * RESTORED_JOINT_BYTES;
        // Le payload est aligné sur 8 octets : le lecteur natif avance d'un multiple de 8 après
        // chaque commande, pour lire la suivante en place (R-271, R-881).
        int payloadLen = CREATE_ASSEMBLY_HEADER_BYTES + restoredBytes;
        ByteBuffer command = ByteBuffer.allocate(COMMAND_HEADER_BYTES + alignUp8(payloadLen))
                .order(ByteOrder.LITTLE_ENDIAN);
        command.putInt(OP_CREATE_ASSEMBLY);
        command.putInt(payloadLen);
        // En-tête CreateAssembly (disposition figée, ax-model/dm/commands.rs).
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putLong(dimension);
        command.putDouble(position[0]);
        command.putDouble(position[1]);
        command.putDouble(position[2]);
        command.putFloat(rotation[0]);
        command.putFloat(rotation[1]);
        command.putFloat(rotation[2]);
        command.putFloat(rotation[3]);
        command.putLong(definition);
        command.put((byte) ((restored != null ? CREATE_ASSEMBLY_RESTORED : 0)
                | (asleep ? CREATE_ASSEMBLY_ASLEEP : 0) | (kinematicNext ? CREATE_ASSEMBLY_KINEMATIC : 0)
                | (engineRunning ? CREATE_ASSEMBLY_ENGINE_RUNNING : 0)));
        kinematicNext = false;
        command.position(COMMAND_HEADER_BYTES + CREATE_ASSEMBLY_HEADER_BYTES);
        if (restored != null) {
            for (RestoredBody body : restored.bodies()) {
                for (double value : body.position()) {
                    command.putDouble(value);
                }
                for (float[] values : new float[][] {body.rotation(), body.linear(), body.angular()}) {
                    for (float value : values) {
                        command.putFloat(value);
                    }
                }
            }
            for (RestoredJoint joint : restored.joints()) {
                command.put((byte) (joint.broken() ? RESTORED_JOINT_BROKEN : 0)).put((byte) 0).put((byte) 0)
                        .put((byte) 0);
                command.putFloat(joint.misalignment());
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Un état restauré a au moins le corps racine, des vecteurs de bonne taille, des valeurs finies, une
     * rotation non nulle et un désalignement positif ou nul : ce que le natif exige pour ne pas
     * abandonner la création. Le nombre de corps et de joints, lui, se juge contre la definition
     * compilée, que le natif tient.
     */
    private static void checkRestored(Restored restored) {
        if (restored.bodies().isEmpty()) {
            throw new IllegalArgumentException("un état restauré a au moins le corps racine");
        }
        for (RestoredBody body : restored.bodies()) {
            if (body.position().length != 3 || body.rotation().length != 4 || body.linear().length != 3
                    || body.angular().length != 3) {
                throw new IllegalArgumentException("un corps restauré : position, quaternion, deux vitesses");
            }
            float norm = 0f;
            for (float c : body.rotation()) {
                norm += c * c;
            }
            boolean finite = Double.isFinite(body.position()[0]) && Double.isFinite(body.position()[1])
                    && Double.isFinite(body.position()[2]) && Float.isFinite(norm);
            for (float[] values : new float[][] {body.linear(), body.angular()}) {
                for (float value : values) {
                    finite &= Float.isFinite(value);
                }
            }
            if (!finite || norm <= 1e-6f) {
                throw new IllegalArgumentException("un corps restauré a des valeurs finies et une rotation");
            }
        }
        for (RestoredJoint joint : restored.joints()) {
            if (!(Float.isFinite(joint.misalignment()) && joint.misalignment() >= 0f)) {
                throw new IllegalArgumentException("un désalignement restauré est fini et positif ou nul");
            }
        }
    }

    /**
     * Ajoute une commande {@code SET_WORLD_COLLISION} (C-38, R-640 ; ADR-117).
     *
     * <p>Pose une tuile de collision solide : {@code boxes} boîtes {@code [minx, miny,
     * minz, maxx, maxy, maxz]}, en blocs **relatives à l'origine de la section**
     * ({@code section × 16}), quantifiées en 1/16. Toutes portent le matériau dominant
     * (R-643). Une liste vide retire la tuile de collision.
     *
     * @param dimension dimension visée (R-610)
     * @param section index de section 16³ {@code [x, y, z]} ({@code coord_bloc >> 4})
     * @param boxes boîtes de collision, section-relatives ; chacune de longueur 6
     * @param material index du matériau dominant dans la table de la session (ADR-149), ou
     *     {@link #NO_MATERIAL}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setWorldCollision(
            long dimension, int[] section, float[][] boxes, int material) {
        return setWorldCollision(dimension, section, boxes, material, new int[0], new byte[0]);
    }

    /**
     * {@link #setWorldCollision(long, int[], float[][], int)} avec une palette (ADR-180 D1) : après les boîtes, les
     * index de la palette puis le rang de chaque boîte.
     *
     * @param dimension dimension visée
     * @param section index de section
     * @param boxes boîtes de collision
     * @param material matériau de la tuile sans palette
     * @param palette au plus {@link #MAX_TILE_PALETTE} index, vide sans palette
     * @param ranks le rang de chaque boîte dans la palette, vide sans palette
     * @return {@code this}
     */
    public SimCommandStream setWorldCollision(
            long dimension, int[] section, float[][] boxes, int material, int[] palette, byte[] ranks) {
        checkSection(section);
        checkBoxes(boxes);
        checkPalette(palette, ranks, boxes.length);
        int payloadLen = SET_WORLD_COLLISION_HEADER_BYTES + boxes.length * BOX_BYTES
                + palette.length * 2 + ranks.length;
        ByteBuffer command = beginCommand(OP_SET_WORLD_COLLISION, payloadLen);
        command.putLong(dimension);
        putSection(command, section);
        command.putInt(boxes.length);
        putMaterial(command, material, palette.length);
        putBoxes(command, boxes);
        putPalette(command, palette, ranks);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_WORLD_HEIGHTFIELD} (C-38, R-641 ; ADR-117).
     *
     * <p>Pose une tuile de collision en champ de hauteurs (repli quand la section dépasse
     * {@link #MAX_WORLD_TILE_BOXES} boîtes). {@code heights} est ligne-major
     * ({@code height[row * cols + col]}, {@code row} sur z) ; la hauteur monde d'un sommet
     * vaut {@code height × scale[1]}.
     *
     * @param dimension dimension visée (R-610)
     * @param section index de section 16³
     * @param rows nombre de lignes (axe z), {@code 2..=}{@link #MAX_WORLD_HEIGHTFIELD_DIM}
     * @param cols nombre de colonnes (axe x), même plage
     * @param heights hauteurs ligne-major, de longueur {@code rows × cols}
     * @param scale échelle {@code [x, y, z]}
     * @param material index du matériau dominant (ADR-149), ou {@link #NO_MATERIAL}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setWorldHeightfield(
            long dimension,
            int[] section,
            int rows,
            int cols,
            float[] heights,
            float[] scale,
            int material) {
        return setWorldHeightfield(dimension, section, rows, cols, heights, scale, material, new int[0], new byte[0]);
    }

    /**
     * {@link #setWorldHeightfield(long, int[], int, int, float[], float[], int)} avec une palette (ADR-180 D1) : après
     * les hauteurs, les index de la palette puis le rang de chaque cellule {@code (rows − 1) × (cols − 1)}.
     *
     * @param dimension dimension visée
     * @param section index de section
     * @param rows lignes
     * @param cols colonnes
     * @param heights hauteurs
     * @param scale échelle
     * @param material matériau de la tuile sans palette
     * @param palette au plus {@link #MAX_TILE_PALETTE} index, vide sans palette
     * @param ranks le rang de chaque cellule, vide sans palette
     * @return {@code this}
     */
    public SimCommandStream setWorldHeightfield(
            long dimension,
            int[] section,
            int rows,
            int cols,
            float[] heights,
            float[] scale,
            int material,
            int[] palette,
            byte[] ranks) {
        checkSection(section);
        if (scale.length != 3) {
            throw new IllegalArgumentException("l'échelle est un vecteur à 3 composantes");
        }
        if (rows < 2 || cols < 2 || rows > MAX_WORLD_HEIGHTFIELD_DIM || cols > MAX_WORLD_HEIGHTFIELD_DIM) {
            throw new IllegalArgumentException("rows et cols sont dans 2.." + MAX_WORLD_HEIGHTFIELD_DIM);
        }
        if (heights.length != rows * cols) {
            throw new IllegalArgumentException("heights doit contenir rows × cols valeurs");
        }
        checkPalette(palette, ranks, (rows - 1) * (cols - 1));
        int payloadLen = SET_WORLD_HEIGHTFIELD_HEADER_BYTES + heights.length * 4 + palette.length * 2 + ranks.length;
        ByteBuffer command = beginCommand(OP_SET_WORLD_HEIGHTFIELD, payloadLen);
        command.putLong(dimension);
        putSection(command, section);
        command.putInt(rows);
        command.putInt(cols);
        putMaterial(command, material, palette.length);
        command.putFloat(scale[0]);
        command.putFloat(scale[1]);
        command.putFloat(scale[2]);
        for (float height : heights) {
            command.putFloat(height);
        }
        putPalette(command, palette, ranks);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_PHYSICS_MATERIALS} (ADR-149) : la table des matériaux de la
     * session, {@code count} entrées DM-07 déjà encodées. Le natif résout de nouveau les colliders et
     * les tuiles déjà posés à chaque table reçue.
     *
     * @param entries {@code count × }{@link #PHYSICS_MATERIAL_BYTES} octets
     * @param count nombre d'entrées, au plus {@code 0xFFFF}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setPhysicsMaterials(byte[] entries, int count) {
        if (count < 0 || count > NO_MATERIAL || entries.length != count * PHYSICS_MATERIAL_BYTES) {
            throw new IllegalArgumentException("table de matériaux incohérente : " + count + " entrée(s), "
                    + entries.length + " octet(s)");
        }
        ByteBuffer command = beginCommand(OP_SET_PHYSICS_MATERIALS, SET_PHYSICS_MATERIALS_HEADER_BYTES + entries.length);
        command.putInt(count);
        command.putInt(0); // réservé
        command.put(entries);
        commands.add(command.array());
        return this;
    }

    /** Opcode {@code SET_DEFORM_REGIONS} (ADR-237), miroir de {@code opcode::SET_DEFORM_REGIONS}. */
    public static final int OP_SET_DEFORM_REGIONS = 153;

    /** Drapeau : le champ ne se nourrit que de ce qui est rejoué ({@code deform_regions_flags::REPLAYED}). */
    private static final int DEFORM_REPLAYED = 1;

    /** Drapeau : les régions sont celles d'une definition compilée ({@code deform_regions_flags::FROM_DEFINITION}). */
    private static final int DEFORM_FROM_DEFINITION = 1 << 1;

    /** Drapeau : ses cellules se déchirent ({@code deform_regions_flags::TEARS}). */
    private static final int DEFORM_TEARS = 1 << 2;

    /** L'en-tête de la commande, puis l'empreinte de la definition. */
    private static final int HOLD_DEFORMATION_BYTES = 32;

    /**
     * Tient chez un client le champ d'une assembly d'un serveur distant, avec les régions de sa definition (ADR-240 D1) : il
     * naît à plat, se nourrit des seuls impacts reçus, et survit au corps que le monde prédit lui crée ou lui retire.
     *
     * @param handleIndex index du handle de l'assembly
     * @param handleGeneration génération du handle
     * @param definition l'empreinte de sa definition compilée ; {@code 0} rend le champ
     * @param tears vrai si le serveur laisse les cellules se déchirer
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream holdDeformation(int handleIndex, int handleGeneration, long definition, boolean tears) {
        ByteBuffer command = beginCommand(OP_SET_DEFORM_REGIONS, HOLD_DEFORMATION_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putInt(0); // aucune région : la definition les porte
        command.putInt(0); // aucun sommet de résidu
        command.putInt(Long.BYTES); // le corps : l'empreinte
        command.putInt(DEFORM_REPLAYED | DEFORM_FROM_DEFINITION | (tears ? DEFORM_TEARS : 0));
        command.putLong(definition);
        commands.add(command.array());
        return this;
    }

    /** Index de matériau d'un en-tête de tuile : {@code u16}, puis 6 octets réservés (ADR-149). */
    private static void putMaterial(ByteBuffer command, int material) {
        putMaterial(command, material, 0);
    }

    /** Le matériau d'une tuile, le nombre de matériaux de sa palette (ADR-180), le réservé. */
    private static void putMaterial(ByteBuffer command, int material, int paletteCount) {
        if (material < 0 || material > NO_MATERIAL) {
            throw new IllegalArgumentException("index de matériau hors d'un u16 : " + material);
        }
        command.putShort((short) material);
        command.putShort((short) paletteCount);
        command.putInt(0);
    }

    private static void checkPalette(int[] palette, byte[] ranks, int entries) {
        if (palette.length > MAX_TILE_PALETTE || ranks.length != (palette.length == 0 ? 0 : entries)) {
            throw new IllegalArgumentException("palette d'au plus " + MAX_TILE_PALETTE
                    + " matériaux, un rang par entrée : " + palette.length + " et " + ranks.length + " pour " + entries);
        }
        for (int material : palette) {
            if (material < 0 || material > NO_MATERIAL) {
                throw new IllegalArgumentException("index de matériau hors d'un u16 : " + material);
            }
        }
        for (byte rank : ranks) {
            if (rank < 0 || rank >= palette.length) {
                throw new IllegalArgumentException("rang hors de la palette : " + rank);
            }
        }
    }

    private static void putPalette(ByteBuffer command, int[] palette, byte[] ranks) {
        for (int material : palette) {
            command.putShort((short) material);
        }
        command.put(ranks);
    }

    /**
     * Ajoute une commande {@code SET_WORLD_FLUID} (C-38, R-642 ; ADR-117).
     *
     * <p>Pose des volumes de fluide (« capteurs » de flottabilité) : {@code boxes} boîtes
     * section-relatives, chacune avec la masse volumique de son fluide (ADR-213 D3). Une
     * liste vide retire les volumes de fluide ; le natif ignore une boîte de densité
     * {@code ≤ 0}.
     *
     * @param dimension dimension visée (R-610)
     * @param section index de section 16³
     * @param boxes boîtes de fluide, section-relatives ;
     *     {@code [minx, miny, minz, maxx, maxy, maxz, densité]}, la densité en kg/m³
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException pour une boîte qui n'a pas sept valeurs, ou plus de
     *     {@code MAX_WORLD_TILE_BOXES} boîtes
     */
    public SimCommandStream setWorldFluid(long dimension, int[] section, float[][] boxes) {
        checkSection(section);
        if (boxes.length > MAX_WORLD_TILE_BOXES) {
            throw new IllegalArgumentException(
                    "au plus " + MAX_WORLD_TILE_BOXES + " boîtes par tuile (R-641)");
        }
        for (float[] box : boxes) {
            if (box.length != 7) {
                throw new IllegalArgumentException(
                        "une boîte de fluide est [minx,miny,minz,maxx,maxy,maxz,densité]");
            }
        }
        int payloadLen = SET_WORLD_FLUID_HEADER_BYTES + boxes.length * FLUID_BOX_BYTES;
        ByteBuffer command = beginCommand(OP_SET_WORLD_FLUID, payloadLen);
        command.putLong(dimension);
        putSection(command, section);
        command.putInt(boxes.length);
        command.putLong(0L); // _pad
        for (float[] box : boxes) {
            for (float value : box) {
                command.putFloat(value);
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code REMOVE_WORLD_COLLISION} (C-38 ; ADR-117) : retire la
     * tuile de collision d'une section.
     *
     * @param dimension dimension visée
     * @param section index de section 16³ à retirer
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream removeWorldCollision(long dimension, int[] section) {
        return removeWorldTile(OP_REMOVE_WORLD_COLLISION, dimension, section);
    }

    /**
     * Ajoute une commande {@code REMOVE_WORLD_FLUID} (C-38 ; ADR-117) : retire les volumes
     * de fluide d'une section.
     *
     * @param dimension dimension visée
     * @param section index de section 16³ à retirer
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream removeWorldFluid(long dimension, int[] section) {
        return removeWorldTile(OP_REMOVE_WORLD_FLUID, dimension, section);
    }

    /**
     * Ajoute une commande {@code SET_OBSERVERS} (ADR-123 §2) : les positions monde des joueurs
     * d'une dimension, spectateurs exclus. La déclaration ne vaut que pour ce tick : une
     * dimension qui ne la répète pas au tick suivant n'a plus d'observateur.
     *
     * @param dimension dimension visée (R-610)
     * @param positions positions monde {@code [x, y, z]}, en blocs ; au plus
     *     {@link #MAX_OBSERVERS}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setObservers(long dimension, double[][] positions) {
        if (positions.length > MAX_OBSERVERS) {
            throw new IllegalArgumentException(
                    "au plus " + MAX_OBSERVERS + " observateurs par dimension (ADR-123)");
        }
        for (double[] position : positions) {
            if (position.length != 3) {
                throw new IllegalArgumentException("une position est un vecteur à 3 composantes");
            }
        }
        int payloadLen = SET_OBSERVERS_HEADER_BYTES + positions.length * OBSERVER_BYTES;
        ByteBuffer command = beginCommand(OP_SET_OBSERVERS, payloadLen);
        command.putLong(dimension);
        command.putInt(positions.length);
        command.putInt(0); // _pad
        for (double[] position : positions) {
            command.putDouble(position[0]);
            command.putDouble(position[1]);
            command.putDouble(position[2]);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ENTITY_PROXIES} (R-614, ADR-123 §5) : les entités d'une
     * dimension que la physique doit voir ce tick. L'ensemble est remplacé à chaque tick : une
     * entité absente du flux perd son proxy.
     *
     * @param dimension dimension visée (R-610)
     * @param proxies entités, au plus {@link #MAX_ENTITY_PROXIES}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setEntityProxies(long dimension, List<EntityProxy> proxies) {
        if (proxies.size() > MAX_ENTITY_PROXIES) {
            throw new IllegalArgumentException(
                    "au plus " + MAX_ENTITY_PROXIES + " proxies par dimension (ADR-123)");
        }
        int payloadLen = SET_ENTITY_PROXIES_HEADER_BYTES + proxies.size() * ENTITY_PROXY_BYTES;
        ByteBuffer command = beginCommand(OP_SET_ENTITY_PROXIES, payloadLen);
        command.putLong(dimension);
        command.putInt(proxies.size());
        command.putInt(0); // _pad
        for (EntityProxy proxy : proxies) {
            command.putDouble(proxy.center()[0]);
            command.putDouble(proxy.center()[1]);
            command.putDouble(proxy.center()[2]);
            command.putFloat(proxy.halfExtents()[0]);
            command.putFloat(proxy.halfExtents()[1]);
            command.putFloat(proxy.halfExtents()[2]);
            command.putFloat(proxy.velocity()[0]);
            command.putFloat(proxy.velocity()[1]);
            command.putFloat(proxy.velocity()[2]);
            command.putInt(proxy.entity());
            command.put((byte) proxy.shape());
            command.put((byte) 0); // _pad
            command.putShort((short) Math.round(proxy.mass() * 10.0)); // mass_hg
        }
        commands.add(command.array());
        return this;
    }

    private SimCommandStream removeWorldTile(int opcode, long dimension, int[] section) {
        checkSection(section);
        ByteBuffer command = beginCommand(opcode, REMOVE_WORLD_TILE_BYTES);
        command.putLong(dimension);
        putSection(command, section);
        command.putInt(0); // _pad
        commands.add(command.array());
        return this;
    }

    /**
     * Alloue le tampon d'une commande (en-tête + payload rembourré à 8 octets) et écrit
     * son {@code SimCommandHeader}. Le lecteur natif avance d'un multiple de 8 après
     * chaque commande (R-271, R-881) ; {@code payload_len} reste la longueur utile.
     */
    private static ByteBuffer beginCommand(int opcode, int payloadLen) {
        ByteBuffer command = ByteBuffer.allocate(COMMAND_HEADER_BYTES + alignUp8(payloadLen))
                .order(ByteOrder.LITTLE_ENDIAN);
        command.putInt(opcode);
        command.putInt(payloadLen);
        return command;
    }

    private static void putSection(ByteBuffer buffer, int[] section) {
        buffer.putInt(section[0]);
        buffer.putInt(section[1]);
        buffer.putInt(section[2]);
    }

    private static void putBoxes(ByteBuffer buffer, float[][] boxes) {
        for (float[] box : boxes) {
            for (int i = 0; i < 6; i++) {
                buffer.putFloat(box[i]);
            }
        }
    }

    private static void checkSection(int[] section) {
        if (section.length != 3) {
            throw new IllegalArgumentException("la section est un index à 3 composantes");
        }
    }

    private static void checkBoxes(float[][] boxes) {
        if (boxes.length > MAX_WORLD_TILE_BOXES) {
            throw new IllegalArgumentException(
                    "au plus " + MAX_WORLD_TILE_BOXES + " boîtes par tuile (R-641)");
        }
        for (float[] box : boxes) {
            if (box.length != 6) {
                throw new IllegalArgumentException("une boîte est [minx,miny,minz,maxx,maxy,maxz]");
            }
        }
    }

    /**
     * Ajoute une commande {@code REMOVE_ASSEMBLY} (ADR-114) : retire l'assembly (et ses
     * corps) désignée par son handle.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream removeAssembly(int handleIndex, int handleGeneration) {
        ByteBuffer command = beginCommand(OP_REMOVE_ASSEMBLY, REMOVE_ASSEMBLY_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code APPLY_IMPULSE} : une impulsion au centre de masse du corps racine
     * d'une assembly, en repère monde.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param x composante x, en N·s
     * @param y composante y, en N·s
     * @param z composante z, en N·s
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream applyImpulse(int handleIndex, int handleGeneration, float x, float y, float z) {
        return impulse(handleIndex, handleGeneration, new float[] {x, y, z}, null);
    }

    /**
     * Comme {@link #applyImpulse}, en un point du corps racine, qui le fait aussi tourner.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param impulse impulsion {@code x, y, z} en N·s, repère monde
     * @param localPoint point {@code x, y, z} dans le repère du corps racine, ou {@code null} : au centre de masse
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream impulse(int handleIndex, int handleGeneration, float[] impulse, float[] localPoint) {
        return impulse(handleIndex, handleGeneration, ROOT_BODY, impulse, localPoint);
    }

    /**
     * Comme {@link #impulse(int, int, float[], float[])}, sur le corps de rang {@code body} (ADR-204 D7).
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param body le rang du corps dans {@code bodies} de la definition, {@link #ROOT_BODY} pour le corps racine
     * @param impulse impulsion {@code x, y, z} en N·s, repère monde
     * @param localPoint point {@code x, y, z} dans le repère de ce corps, ou {@code null} : au centre de masse
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream impulse(int handleIndex, int handleGeneration, int body, float[] impulse,
            float[] localPoint) {
        return vectorAt(OP_APPLY_IMPULSE, handleIndex, handleGeneration, body, impulse, localPoint);
    }

    /**
     * Ajoute une commande {@code APPLY_FORCE} (ADR-183 D1) : une force sur le corps racine pendant le prochain pas.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param force force {@code x, y, z} en N, repère monde
     * @param localPoint point {@code x, y, z} dans le repère du corps racine, ou {@code null} : au centre de masse
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream force(int handleIndex, int handleGeneration, float[] force, float[] localPoint) {
        return force(handleIndex, handleGeneration, ROOT_BODY, force, localPoint);
    }

    /**
     * Comme {@link #force(int, int, float[], float[])}, sur le corps de rang {@code body} (ADR-204 D7).
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param body le rang du corps dans {@code bodies} de la definition, {@link #ROOT_BODY} pour le corps racine
     * @param force force {@code x, y, z} en N, repère monde
     * @param localPoint point {@code x, y, z} dans le repère de ce corps, ou {@code null} : au centre de masse
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream force(int handleIndex, int handleGeneration, int body, float[] force, float[] localPoint) {
        return vectorAt(OP_APPLY_FORCE, handleIndex, handleGeneration, body, force, localPoint);
    }

    /**
     * Ajoute une commande {@code APPLY_TORQUE} (ADR-183 D1) : un couple sur le corps racine pendant le prochain pas.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param torque couple {@code x, y, z} en N·m, repère monde
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream torque(int handleIndex, int handleGeneration, float[] torque) {
        return torque(handleIndex, handleGeneration, ROOT_BODY, torque);
    }

    /**
     * Comme {@link #torque(int, int, float[])}, sur le corps de rang {@code body} (ADR-204 D7).
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param body le rang du corps dans {@code bodies} de la definition, {@link #ROOT_BODY} pour le corps racine
     * @param torque couple {@code x, y, z} en N·m, repère monde
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream torque(int handleIndex, int handleGeneration, int body, float[] torque) {
        return vectorAt(OP_APPLY_TORQUE, handleIndex, handleGeneration, body, torque, null);
    }

    /**
     * Une entrée de {@code SET_BODY_FORCES} (ADR-204 D7) : la force et le couple qu'un contrôleur pose sur un corps.
     *
     * @param body le rang du corps dans {@code bodies} de la definition, {@link #ROOT_BODY} pour le corps racine
     * @param local vrai : force et couple au repère du corps, qui tournent avec lui à chaque sous-pas ; faux : au monde
     * @param force la force {@code x, y, z}, en N
     * @param point son point d'application dans le repère du corps, ou {@code null} : au centre de masse
     * @param torque le couple {@code x, y, z}, en N·m
     */
    public record BodyForce(int body, boolean local, float[] force, float[] point, float[] torque) {
        /** Refuse un rang hors d'un {@code u16}, et un vecteur qui n'a pas trois composantes. */
        public BodyForce {
            if (body < 0 || body > ROOT_BODY) {
                throw new IllegalArgumentException("le rang d'un corps tient sur un u16 : " + body);
            }
            if (force.length != 3 || torque.length != 3 || (point != null && point.length != 3)) {
                throw new IllegalArgumentException("trois composantes attendues");
            }
            force = force.clone();
            torque = torque.clone();
            point = point == null ? null : point.clone();
        }

        /**
         * {@return les entrées des forces que des contrôleurs ont posées, dans leur ordre}
         *
         * @param forces les sorties des contrôleurs d'un tick (ADR-204 D7)
         */
        public static List<BodyForce> of(List<dev.axion.entity.ControllerRunner.Force> forces) {
            List<BodyForce> entries = new ArrayList<>(forces.size());
            for (dev.axion.entity.ControllerRunner.Force force : forces) {
                entries.add(new BodyForce(force.body(), force.local(), force.force(), force.point(), force.torque()));
            }
            return entries;
        }
    }

    /**
     * Ajoute une commande {@code SET_BODY_FORCES} (ADR-204 D7) : les forces et les couples des contrôleurs d'une
     * assembly, tenus pendant les sous-pas du prochain pas, puis oubliés.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param forces les entrées, au plus {@link #MAX_BODY_FORCES}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_BODY_FORCES} entrées
     */
    public SimCommandStream setBodyForces(int handleIndex, int handleGeneration, List<BodyForce> forces) {
        if (forces.size() > MAX_BODY_FORCES) {
            throw new IllegalArgumentException(forces.size() + " forces, au-delà de " + MAX_BODY_FORCES);
        }
        ByteBuffer command = beginCommand(OP_SET_BODY_FORCES, SET_BODY_FORCES_BYTES + forces.size() * BODY_FORCE_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) forces.size()).putShort((short) 0)
                .putInt(0);
        for (BodyForce entry : forces) {
            command.putShort((short) entry.body()).put((byte) (entry.local() ? 1 : 0))
                    .put((byte) (entry.point() == null ? 0 : 1));
            for (int axis = 0; axis < 3; axis++) {
                command.putFloat(entry.force()[axis]);
            }
            for (int axis = 0; axis < 3; axis++) {
                command.putFloat(entry.point() == null ? 0f : entry.point()[axis]);
            }
            for (int axis = 0; axis < 3; axis++) {
                command.putFloat(entry.torque()[axis]);
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code MOVE_ASSEMBLY} (ADR-183 D2) : l'ensemble de l'assembly arrive d'un même mouvement, son
     * corps racine à la pose donnée.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param position position monde {@code x, y, z} du corps racine
     * @param rotation orientation {@code x, y, z, w}
     * @param reset vrai pour mettre les vitesses à zéro
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream moveAssembly(int handleIndex, int handleGeneration, double[] position, float[] rotation,
            boolean reset) {
        ByteBuffer command = beginCommand(OP_MOVE_ASSEMBLY, MOVE_ASSEMBLY_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        for (int axis = 0; axis < 3; axis++) {
            command.putDouble(position[axis]);
        }
        for (int axis = 0; axis < 4; axis++) {
            command.putFloat(rotation[axis]);
        }
        command.putInt(reset ? 1 : 0);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_DISTANCE_SCALE} (ADR-207 D5, CAP-113) : régler l'échelle des distances d'une
     * dimension. Une échelle de 1 retire le réglage ; le natif refuse sans l'appliquer une échelle hors de 1 à 10 000 ou
     * une bande qui n'est pas {@code 0 ≤ near < far}, Java les ayant déjà refusées et nommées.
     *
     * @param dimension identifiant de la dimension visée
     * @param scale l'échelle au large
     * @param near distance en deçà de laquelle l'échelle vaut 1, en blocs
     * @param far distance au-delà de laquelle l'échelle vaut {@code scale}, en blocs
     * @param allAxes vrai pour les trois axes, faux pour le plan horizontal
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setDistanceScale(long dimension, float scale, float near, float far, boolean allAxes) {
        ByteBuffer command = beginCommand(OP_SET_DISTANCE_SCALE, SET_DISTANCE_SCALE_BYTES);
        command.putLong(dimension);
        command.putFloat(scale);
        command.putFloat(near);
        command.putFloat(far);
        command.putInt(allAxes ? DISTANCE_AXES_ALL : DISTANCE_AXES_HORIZONTAL);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ASSEMBLY_DISTANCE_SCALE} (ADR-207, A181, CAP-117) : l'échelle des distances propre à
     * une assembly, qui remplace pour elle celle de sa dimension ({@link dev.axion.api.physics.DistanceScale#NONE}
     * l'exempte), ou son retrait. Le natif refuse sans l'appliquer un réglage hors bornes ou une assembly sans corps.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param scale le réglage, ou {@code null} pour le retirer
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setAssemblyDistanceScale(int handleIndex, int handleGeneration,
            dev.axion.api.physics.DistanceScale scale) {
        ByteBuffer command = beginCommand(OP_SET_ASSEMBLY_DISTANCE_SCALE, SET_ASSEMBLY_DISTANCE_SCALE_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        if (scale == null) {
            command.putFloat(1f).putFloat(0f).putFloat(1f).putInt(ASSEMBLY_DISTANCE_SCALE_CLEAR);
        } else {
            command.putFloat((float) scale.scale()).putFloat((float) scale.near()).putFloat((float) scale.far())
                    .putInt(scale.axes() == dev.axion.api.physics.DistanceScale.Axes.ALL
                            ? ASSEMBLY_DISTANCE_SCALE_ALL_AXES : 0);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute des commandes {@code SET_TERRAIN_COLUMNS} (ADR-207 D5, A178) : des colonnes du relief d'une dimension, par
     * paquets d'au plus {@link #MAX_TERRAIN_COLUMNS}. Une colonne est {@code chunkX, chunkZ, bas, dessus} (dessus exclu,
     * en blocs) ; un dessus qui ne dépasse pas le bas retire celle du chunk.
     *
     * @param dimension la dimension
     * @param clear vrai pour retirer d'abord tout le relief de la dimension (porté par la première commande)
     * @param columns les colonnes, quatre entiers chacune
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si {@code columns} n'est pas fait de quadruplets
     */
    public SimCommandStream setTerrainColumns(long dimension, boolean clear, int[] columns) {
        if (columns.length % 4 != 0) {
            throw new IllegalArgumentException("des colonnes de quatre entiers, " + columns.length + " reçus");
        }
        int total = columns.length / 4;
        int from = 0;
        boolean first = true;
        do {
            int count = Math.min(MAX_TERRAIN_COLUMNS, total - from);
            ByteBuffer command = beginCommand(OP_SET_TERRAIN_COLUMNS,
                    SET_TERRAIN_COLUMNS_BYTES + count * TERRAIN_COLUMN_BYTES);
            command.putLong(dimension).putShort((short) count)
                    .putShort((short) (first && clear ? TERRAIN_COLUMNS_CLEAR : 0)).putInt(0);
            for (int i = (from) * 4; i < (from + count) * 4; i++) {
                command.putInt(columns[i]);
            }
            commands.add(command.array());
            from += count;
            first = false;
        } while (from < total);
        return this;
    }

    /**
     * Ajoute une commande {@code SET_SPEED_LIMIT} (ADR-211 D6, CAP-107) : la vitesse linéaire maximale de chaque corps
     * d'une assembly, la borne angulaire de R-180 gardée. Elle ne réveille rien ; le natif refuse sans l'appliquer une
     * valeur non finie ou qui n'est pas positive, Java l'ayant déjà refusée.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param metresPerSecond la vitesse maximale effective, en m/s
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setSpeedLimit(int handleIndex, int handleGeneration, float metresPerSecond) {
        ByteBuffer command = beginCommand(OP_SET_SPEED_LIMIT, SET_SPEED_LIMIT_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putFloat(metresPerSecond);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ASSEMBLY_VELOCITY} (ADR-211 D10, CAP-114) : imposer la vitesse linéaire du corps
     * racine, la vitesse angulaire, ou les deux, en repère monde ; ce qui est {@code null} garde sa valeur. Le natif borne
     * le résultat par les limites de chaque corps (R-180, la vitesse maximale effective comprise).
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param linear la vitesse linéaire, en m/s, ou {@code null}
     * @param angular la vitesse angulaire, en rad/s, ou {@code null}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si les deux sont {@code null}
     */
    public SimCommandStream setAssemblyVelocity(int handleIndex, int handleGeneration, float[] linear, float[] angular) {
        if (linear == null && angular == null) {
            throw new IllegalArgumentException("setAssemblyVelocity : rien à imposer");
        }
        ByteBuffer command = beginCommand(OP_SET_ASSEMBLY_VELOCITY, SET_ASSEMBLY_VELOCITY_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putInt((linear != null ? ASSEMBLY_VELOCITY_LINEAR : 0) | (angular != null ? ASSEMBLY_VELOCITY_ANGULAR : 0));
        for (float[] vector : new float[][] {linear, angular}) {
            for (int axis = 0; axis < 3; axis++) {
                command.putFloat(vector == null ? 0f : vector[axis]);
            }
        }
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_FROZEN} (ADR-183 D3) : figer une assembly, ou la rendre au moteur.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param frozen vrai pour la figer
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setFrozen(int handleIndex, int handleGeneration, boolean frozen) {
        ByteBuffer command = beginCommand(OP_SET_FROZEN, SET_FROZEN_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putInt(frozen ? 1 : 0);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_PILOTED} (ADR-192 D5) : dire si un joueur est aux commandes d'une assembly.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param piloted vrai quand un joueur tient les commandes
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setPiloted(int handleIndex, int handleGeneration, boolean piloted) {
        ByteBuffer command = beginCommand(OP_SET_PILOTED, SET_PILOTED_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putInt(piloted ? 1 : 0);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_IMPACT_AUTHOR} (ADR-235 D8) : dire quelle entité mène une assembly, pour l'auteur
     * des impacts qu'elle cause.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param entity identifiant de l'entité, 0 pour personne
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setImpactAuthor(int handleIndex, int handleGeneration, int entity) {
        ByteBuffer command = beginCommand(OP_SET_IMPACT_AUTHOR, SET_IMPACT_AUTHOR_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putInt(entity);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_PART_HEALTH} (ADR-236 D8) : la santé d'une part, ou de toutes, revient à une fraction
     * de son maximum ; l'étape se réévalue avec l'hystérésis.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param part la part, dans l'ordre de la definition ; ignorée si {@code all}
     * @param all vrai pour toutes les parts
     * @param health la fraction de santé, dans {@code [0, 1]}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si la fraction n'est pas dans {@code [0, 1]} ou la part ne tient pas sur un u16
     */
    public SimCommandStream setPartHealth(int handleIndex, int handleGeneration, int part, boolean all, float health) {
        if (!(health >= 0f && health <= 1f)) {
            throw new IllegalArgumentException("fraction de santé hors de [0, 1] : " + health);
        }
        if (part < 0 || part > 0xFFFF) {
            throw new IllegalArgumentException("le rang d'une part tient sur un u16 : " + part);
        }
        ByteBuffer command = beginCommand(OP_SET_PART_HEALTH, SET_PART_HEALTH_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putShort((short) part);
        command.putShort((short) (all ? PART_HEALTH_ALL : 0));
        command.putFloat(health);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code REFIT_COLLIDERS} (R-1275) : l'étape qu'un serveur distant donne à une part, dont ce client choisit le
     * collider de rechange comme lui. Le serveur, lui, la lit de son propre dommage.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param part le rang de la part dans le {@code DEFN}
     * @param stage son étape, au rang de {@code Damage.STAGES}
     * @param flat vrai si le serveur ne déforme rien
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream refitColliders(int handleIndex, int handleGeneration, int part, int stage, boolean flat) {
        if (part < 0 || part >= 0xFFFF || stage < 0 || stage > 0xFF) {
            throw new IllegalArgumentException("part ou étape hors bornes : " + part + ", " + stage);
        }
        ByteBuffer command = beginCommand(OP_REFIT_COLLIDERS, REFIT_COLLIDERS_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putShort((short) part);
        command.put((byte) stage);
        command.put((byte) (REFIT_STAGED | (flat ? REFIT_FLAT : 0)));
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_DAMAGE_GATE} (ADR-243 D3) : le jugement d'un écouteur sur une assembly pour ce tick, un
     * facteur de 0 à 1 que le natif applique à l'énergie de chaque impact qu'il lui répartit, et qui se rend à 1 ensuite.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param factor le facteur, de 0 (tout refusé) à 1 (rien ne change)
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si le facteur n'est pas dans [0, 1]
     */
    public SimCommandStream setDamageGate(int handleIndex, int handleGeneration, float factor) {
        if (!(factor >= 0f && factor <= 1f)) {
            throw new IllegalArgumentException("facteur du jugement hors de [0, 1] : " + factor);
        }
        ByteBuffer command = beginCommand(OP_SET_DAMAGE_GATE, SET_DAMAGE_GATE_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putFloat(factor);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_DAMAGE_SCALES} (ADR-243 D4) : les multiplicateurs de dégâts d'une dimension — les bosses,
     * la santé des parts, l'arrachement — chacun dans [0, 16]. Trois fois 1 retire le réglage.
     *
     * @param dimension l'identifiant natif de la dimension
     * @param deform le multiplicateur des bosses
     * @param health le multiplicateur de la santé perdue
     * @param tear le multiplicateur de l'arrachement
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si l'un n'est pas dans [0, 16]
     */
    public SimCommandStream setDamageScales(long dimension, float deform, float health, float tear) {
        for (float scale : new float[] {deform, health, tear}) {
            if (!(scale >= 0f && scale <= 16f)) {
                throw new IllegalArgumentException("multiplicateur de dégâts hors de [0, 16] : " + scale);
            }
        }
        ByteBuffer command = beginCommand(OP_SET_DAMAGE_SCALES, SET_DAMAGE_SCALES_BYTES);
        command.putLong(dimension);
        command.putFloat(deform);
        command.putFloat(health);
        command.putFloat(tear);
        command.putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code QUEUE_EXPLOSION} (ADR-236 D8, D10) : une explosion que le natif convertit en impacts
     * ponctuels sur chaque assembly à sa portée (13.2).
     *
     * @param dimension la dimension où elle éclate
     * @param center le centre, dans le monde
     * @param energy l'énergie au centre, en joules
     * @param diameter la portée où l'énergie tombe à zéro, en mètres
     * @param author l'entité qui en est l'auteur, 0 sans
     * @param source le rang au registre des sources, {@link #NO_SOURCE} sans
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream queueExplosion(long dimension, double[] center, float energy, float diameter, int author,
            int source) {
        ByteBuffer command = beginCommand(OP_QUEUE_EXPLOSION, QUEUE_EXPLOSION_BYTES);
        command.putLong(dimension);
        command.putDouble(center[0]);
        command.putDouble(center[1]);
        command.putDouble(center[2]);
        command.putFloat(energy);
        command.putFloat(diameter);
        command.putInt(author);
        command.putShort((short) source);
        command.putShort((short) 0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute un impact d'origine Minecraft pour {@code IMPACT_IN} (ADR-236 D9, R-705) : jugé à l'étape 7 du tick, avant
     * le dommage.
     *
     * @param handleIndex rang du handle d'assembly frappée
     * @param handleGeneration génération du handle
     * @param point le point, en coordonnées du monde
     * @param normal la normale sortante de la pièce frappée, unitaire
     * @param energy l'énergie, en joules
     * @param contactArea l'aire de contact en m², 0 au solveur de la déduire
     * @param effectiveMass la masse effective en kg, 0 si inconnue
     * @param sourceId le rang au registre des sources, {@link #NO_SOURCE} sans
     * @param origin l'origine, dans l'ordre d'{@code ImpactOrigin}
     * @param flags la nature, bit à bit ({@code SHARP} 1, {@code BLUNT} 2, {@code THERMAL} 4, {@code CONTINUOUS} 8)
     * @param author l'entité qui en est l'auteur, 0 sans
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream externalImpact(int handleIndex, int handleGeneration, double[] point, float[] normal,
            float energy, float contactArea, float effectiveMass, int sourceId, int origin, int flags, int author) {
        ByteBuffer impact = ByteBuffer.allocate(EXTERNAL_IMPACT_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        impact.putInt(handleIndex);
        impact.putInt(handleGeneration);
        impact.putDouble(point[0]);
        impact.putDouble(point[1]);
        impact.putDouble(point[2]);
        impact.putFloat(normal[0]);
        impact.putFloat(normal[1]);
        impact.putFloat(normal[2]);
        impact.putFloat(energy);
        impact.putFloat(contactArea);
        impact.putFloat(effectiveMass);
        impact.putShort((short) sourceId);
        impact.put((byte) origin);
        impact.put((byte) flags);
        impact.putInt(author);
        impacts.add(impact.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_KINEMATIC} (ADR-183 D4) : au prochain pas, le corps racine d'une assembly figée
     * arrive à la pose donnée, ses autres corps du même mouvement.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param position position monde {@code x, y, z} du corps racine
     * @param rotation orientation {@code x, y, z, w}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setKinematic(int handleIndex, int handleGeneration, double[] position, float[] rotation) {
        return setKinematic(handleIndex, handleGeneration, ROOT_BODY, position, rotation);
    }

    /**
     * Ajoute une commande {@code SET_KINEMATIC} pour le corps de rang {@code body} (ADR-204 D7) : le corps racine mène
     * l'assembly figée entière ; un autre corps y va seul, les autres restent où ils sont.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param body le rang du corps dans {@code bodies} de la definition, {@link #ROOT_BODY} pour le corps racine
     * @param position position monde {@code x, y, z} de ce corps
     * @param rotation orientation {@code x, y, z, w}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setKinematic(int handleIndex, int handleGeneration, int body, double[] position,
            float[] rotation) {
        ByteBuffer command = beginCommand(OP_SET_KINEMATIC, SET_KINEMATIC_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        for (int axis = 0; axis < 3; axis++) {
            command.putDouble(position[axis]);
        }
        for (int axis = 0; axis < 4; axis++) {
            command.putFloat(rotation[axis]);
        }
        command.putShort((short) body).putShort((short) 0).putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Le payload commun d'une impulsion, d'une force et d'un couple : handle, vecteur, point, drapeau du point, rang du
     * corps.
     */
    private SimCommandStream vectorAt(int opcode, int handleIndex, int handleGeneration, int body, float[] vector,
            float[] localPoint) {
        ByteBuffer command = beginCommand(opcode, APPLY_IMPULSE_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        for (int axis = 0; axis < 3; axis++) {
            command.putFloat(vector[axis]);
        }
        for (int axis = 0; axis < 3; axis++) {
            command.putFloat(localPoint == null ? 0f : localPoint[axis]);
        }
        command.putInt(localPoint == null ? 0 : 1);
        command.putShort((short) body).putShort((short) 0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code JAM_JOINT} (C-34, ADR-151 D6) : grippe un joint d'une assembly
     * au désalignement d'ancrage donné.
     *
     * <p>La courbe de grippage du joint en tire la fraction de plage restante. Un désalignement
     * nul rend exactement ses réglages d'origine (R-632). Le natif ignore un désalignement
     * négatif ou non fini, et un joint sans grippage.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param joint rang du joint dans la definition, de 0 à {@link #MAX_JOINT_INDEX}
     * @param misalignment désalignement d'ancrage, en blocs
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream jamJoint(int handleIndex, int handleGeneration, int joint, float misalignment) {
        checkJointIndex(joint);
        ByteBuffer command = beginCommand(OP_JAM_JOINT, JAM_JOINT_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putShort((short) joint);
        command.putShort((short) 0); // réservé
        command.putFloat(misalignment);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code BREAK_JOINT} (C-34, ADR-151 D5) : rompt un joint d'une
     * assembly, comme un seuil de rupture franchi. La recréation d'un joint rompu attend la
     * réparation (M7).
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param joint rang du joint dans la definition, de 0 à {@link #MAX_JOINT_INDEX}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream breakJoint(int handleIndex, int handleGeneration, int joint) {
        checkJointIndex(joint);
        ByteBuffer command = beginCommand(OP_BREAK_JOINT, BREAK_JOINT_BYTES);
        command.putInt(handleIndex);
        command.putInt(handleGeneration);
        command.putShort((short) joint);
        command.putShort((short) 0); // réservé
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code ANIMATE_ASSEMBLY} (ADR-155) : une {@code AnimCommand} pour une assembly, et
     * les nodes d'un masque. L'instant est un tick du serveur ; le fondu est en secondes.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param tick instant de la commande, en ticks du serveur
     * @param action {@code PLAY}, {@code STOP}, {@code SET_SPEED} ou {@code SET_MASK}, les valeurs de
     *     {@link dev.axion.render.AnimationCommands}
     * @param layer couche, de 0 à 3
     * @param clip rang du clip dans l'asset
     * @param weight poids, de 0 à 1
     * @param fadeSeconds durée du fondu, en secondes
     * @param speed vitesse
     * @param origin temps de clip à l'instant {@code tick}, en secondes ({@code PLAY}) ; 0 : le début
     * @param mask nodes du masque ({@code SET_MASK}) ; vide sinon
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream animateAssembly(
            int handleIndex,
            int handleGeneration,
            double tick,
            int action,
            int layer,
            int clip,
            float weight,
            float fadeSeconds,
            float speed,
            float origin,
            int[] mask) {
        ByteBuffer command = beginCommand(OP_ANIMATE_ASSEMBLY, ANIMATE_ASSEMBLY_BYTES + mask.length * 4);
        command.putInt(handleIndex).putInt(handleGeneration).putDouble(tick).putInt(action).putInt(layer)
                .putInt(clip).putFloat(weight).putFloat(fadeSeconds).putFloat(speed).putInt(mask.length)
                .putFloat(origin);
        for (int node : mask) {
            command.putInt(node);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_VEHICLE_INPUT} (ADR-159, tranche 3) : l'entrée du siège {@code driver} d'un
     * véhicule, qui vaut jusqu'à la suivante, et la présence de son conducteur. Sans conducteur, le natif serre
     * le frein de stationnement (Q3). Il borne de nouveau l'entrée (R-1110).
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param input l'entrée, déjà bornée par le siège
     * @param driver vrai si le siège {@code driver} est occupé
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setVehicleInput(int handleIndex, int handleGeneration, VehicleInput input, boolean driver) {
        return setVehicleInput(handleIndex, handleGeneration, input, driver, false);
    }

    /**
     * Ajoute une commande {@code SET_VEHICLE_INPUT}, en marquant le pas comme un rejeu de la prédiction ou non (ADR-207
     * D4) : un tick de rejeu ne rebase pas le monde prédit.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param input l'entrée, déjà bornée par le siège
     * @param driver vrai si le siège {@code driver} est occupé
     * @param replay vrai si le pas rejoue une entrée déjà jouée
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setVehicleInput(int handleIndex, int handleGeneration, VehicleInput input, boolean driver,
            boolean replay) {
        ByteBuffer command = beginCommand(OP_SET_VEHICLE_INPUT, SET_VEHICLE_INPUT_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration)
                .putFloat(input.throttle()).putFloat(input.brake()).putFloat(input.steer())
                .putFloat(input.clutch()).putFloat(input.handbrake())
                .putFloat(input.pitch()).putFloat(input.roll()).putFloat(input.yaw())
                .put(input.gear())
                // L'octet suivant est celui des drapeaux que le natif lit : le contact (ADR-176 D1) et les moteurs
                // électriques autorisés (ADR-182 D3) ; puis le mot des seize commandes, qu'il ignore (ADR-208 D3).
                .put((byte) ((input.ignition() ? VEHICLE_INPUT_IGNITION : 0)
                        | input.motors() << VEHICLE_INPUT_MOTORS_SHIFT))
                .putShort((short) (input.flags() & VehicleInput.COMMANDS))
                .putInt((driver ? VEHICLE_INPUT_DRIVER : 0) | (replay ? VEHICLE_INPUT_REPLAY : 0));
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_PARAMETERS} (ADR-167 D6) : la valeur effective de chaque paramètre natif d'une
     * assembly, qui vaut jusqu'à la suivante. Le natif garde la base de sa definition et en dérive l'effective.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param fields une valeur par paramètre de {@link #PARAMETER_FIELDS}, dans son unité, NaN pour garder la base
     * @param gears la table entière des rapports de la definition, point mort compris ; vide pour garder la sienne
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si {@code fields} n'a pas une valeur par paramètre, ou si la table des rapports
     *     ne tient pas sur un {@code u16}
     */
    public SimCommandStream setParameters(int handleIndex, int handleGeneration, float[] fields, float[] gears) {
        if (fields.length != PARAMETER_FIELDS.size()) {
            throw new IllegalArgumentException("une valeur par paramètre de l'en-tête : " + PARAMETER_FIELDS.size()
                    + " attendues, " + fields.length + " reçues");
        }
        if (gears.length > 0xFFFF) {
            throw new IllegalArgumentException("le nombre de rapports tient sur un u16 : " + gears.length);
        }
        ByteBuffer command = beginCommand(OP_SET_PARAMETERS, SET_PARAMETERS_BYTES + gears.length * 4);
        command.putInt(handleIndex).putInt(handleGeneration);
        for (float field : fields) {
            command.putFloat(field);
        }
        command.putShort((short) gears.length).putShort((short) 0);
        for (float gear : gears) {
            command.putFloat(gear);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_SIM_MODE} (ADR-168 D1) : le rôle de tous les mondes, présents et à venir.
     *
     * @param mode {@link #SIM_MODE_SERVER}, {@link #SIM_MODE_CLIENT} ou {@link #SIM_MODE_CLIENT_PREDICTED}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException pour un autre rôle
     */
    public SimCommandStream setSimMode(int mode) {
        if (mode < SIM_MODE_SERVER || mode > SIM_MODE_CLIENT_PREDICTED) {
            throw new IllegalArgumentException("rôle de simulation inconnu : " + mode);
        }
        ByteBuffer command = beginCommand(OP_SET_SIM_MODE, 4);
        command.putInt(mode);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_STATE_EXPORT} (ADR-168 D1) : tant qu'il est demandé, chaque collecte rend l'état
     * complet de l'assembly ({@link AssemblyStateReport}) ; son retrait l'arrête.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param enabled vrai pour exporter, faux pour cesser
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setStateExport(int handleIndex, int handleGeneration, boolean enabled) {
        ByteBuffer command = beginCommand(OP_SET_STATE_EXPORT, 12);
        command.putInt(handleIndex).putInt(handleGeneration).putInt(enabled ? 1 : 0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ASSEMBLY_STATE} (ADR-168 D1, R-1682) : rend à une assembly vivante l'état complet
     * qu'une collecte a exporté — celui du serveur, chez le client qui la prédit. Un bloc qui ne lui convient pas ne
     * change rien ; le statut de son export suivant le dit.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param state le bloc d'état, tel qu'exporté
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si le bloc dépasse {@link #MAX_ASSEMBLY_STATE_BYTES} ou n'est pas un multiple de
     *     8 octets
     */
    public SimCommandStream setAssemblyState(int handleIndex, int handleGeneration, byte[] state) {
        return setAssemblyStateChecked(handleIndex, handleGeneration, state);
    }

    /**
     * Ajoute une commande {@code CREATE_ASSEMBLY} pour un proxy du monde prédit (ADR-168, précision 6c-C2) : les corps de
     * la definition naissent cinématiques, sans joint, sans véhicule, sans animation, et ne bougent que par
     * {@link #setAssemblyPose}.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param dimension dimension d'accueil
     * @param position position monde de spawn
     * @param rotation quaternion de spawn
     * @param definition empreinte de la definition compilée
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream createKinematicAssembly(int handleIndex, int handleGeneration, long dimension,
            double[] position, float[] rotation, long definition) {
        kinematicNext = true;
        return createAssembly(handleIndex, handleGeneration, dimension, position, rotation, definition, null, false);
    }

    /**
     * Ajoute une commande {@code SET_ASSEMBLY_POSE} (ADR-168, précision 6c-C2) : la pose de chaque corps d'un proxy pour
     * le pas suivant. Le natif ne déplace que des corps cinématiques ; un node que l'assembly n'a pas, une pose non
     * finie sont ignorés.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param poses la pose de chaque corps, au plus {@link #MAX_ASSEMBLY_BODIES}
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setAssemblyPose(int handleIndex, int handleGeneration, List<KinematicPose> poses) {
        if (poses.size() > MAX_ASSEMBLY_BODIES) {
            throw new IllegalArgumentException("au plus " + MAX_ASSEMBLY_BODIES + " corps par assembly (R-190)");
        }
        ByteBuffer command = beginCommand(OP_SET_ASSEMBLY_POSE,
                SET_ASSEMBLY_POSE_BYTES + poses.size() * ASSEMBLY_BODY_POSE_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putInt(poses.size()).putInt(0);
        for (KinematicPose pose : poses) {
            command.putInt(pose.node()).putInt(0);
            for (double value : pose.position()) {
                command.putDouble(value);
            }
            for (float value : pose.rotation()) {
                command.putFloat(value);
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code ATTACH} (ADR-171 D6). Le natif crée le joint de l'attache et émet {@code ATTACH} ; s'il
     * la refuse — une extrémité inconnue, deux dimensions, un réglage invalide —, il émet {@code DETACH_ATTACHMENT} de
     * cause « refusée ».
     *
     * @param request l'attache
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream attach(AttachRequest request) {
        ByteBuffer command = beginCommand(OP_ATTACH, ATTACH_BYTES);
        command.putInt(request.id()).put((byte) request.kind()).put(new byte[3]);
        command.putInt(request.aIndex()).putInt(request.aGeneration());
        command.putInt(request.aNode()).putInt(request.bNode());
        command.putInt(request.bIndex()).putInt(request.bGeneration());
        for (float value : request.aFrame()) {
            command.putFloat(value);
        }
        command.putInt(0);
        for (float value : request.bFrame()) {
            command.putFloat(value);
        }
        command.putInt(0);
        for (double value : request.world()) {
            command.putDouble(value);
        }
        command.putFloat(request.maxForce()).putFloat(request.maxTorque()).putFloat(request.cone())
                .putFloat(request.length()).putFloat(request.minLength()).putFloat(request.maxLength())
                .putFloat(request.speed()).putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code DETACH} (ADR-171 D6) : défait une attache, sans événement. Un identifiant inconnu est
     * ignoré.
     *
     * @param id l'identifiant de l'attache
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream detach(int id) {
        ByteBuffer command = beginCommand(OP_DETACH, ATTACHMENT_ID_BYTES);
        command.putInt(id).putInt(0);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ATTACHMENT_LENGTH} (ADR-171 D5) : la longueur cible d'un treuil, que sa corde
     * rejoint à sa vitesse, dans ses bornes.
     *
     * @param id l'identifiant de l'attache
     * @param target la longueur cible, en blocs
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setAttachmentLength(int id, float target) {
        ByteBuffer command = beginCommand(OP_SET_ATTACHMENT_LENGTH, ATTACHMENT_ID_BYTES);
        command.putInt(id).putFloat(target);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ATTACHMENT_FEEDS} (ADR-229, CAP-102) : ce qui coule d'une extrémité d'une attache à
     * l'autre, à la place de ce qui coulait ; sans versement, plus rien ne coule.
     *
     * @param id l'identifiant de l'attache
     * @param feeds ce qui coule
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setAttachmentFeeds(int id, dev.axion.definition.EnergyFeeds.Wire feeds) {
        int count = feeds.flows().size();
        ByteBuffer command = beginCommand(OP_SET_ATTACHMENT_FEEDS,
                SET_ATTACHMENT_FEEDS_BYTES + count * ATTACHMENT_FEED_BYTES);
        command.putInt(id).putInt(count);
        for (java.util.List<Float> limits : java.util.List.of(feeds.limitsA(), feeds.limitsB())) {
            for (int slot = 0; slot < dev.axion.definition.EnergySpec.MAX_STORES; slot++) {
                command.putFloat(slot < limits.size() ? limits.get(slot) : 0f);
            }
        }
        for (dev.axion.definition.EnergyFeeds.Flow flow : feeds.flows()) {
            command.put((byte) flow.from()).put((byte) flow.store()).put((byte) flow.targets()).put((byte) 0)
                    .putFloat(flow.rate());
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_SENSOR} (ADR-174 D5) : le capteur déclaré de rang {@code index}, posé sur le corps
     * de node racine {@code bodyNode}, à un repère dans ce corps. Il émet {@code SENSOR_ENTER} et {@code SENSOR_EXIT}
     * quand une autre assembly ou le proxy d'une entité y entre ou en sort.
     *
     * @param handleIndex index du handle de l'assembly
     * @param handleGeneration génération du handle
     * @param index le rang du capteur dans la definition
     * @param bodyNode le node racine du corps qui le porte
     * @param frame son repère dans ce corps : position {@code x, y, z} puis rotation {@code x, y, z, w}
     * @param shape {@link #SENSOR_BOX} ou {@link #SENSOR_SPHERE}
     * @param size la taille entière de la boîte, ou le rayon de la sphère en premier, en blocs
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setSensor(int handleIndex, int handleGeneration, int index, int bodyNode, float[] frame,
            int shape, float[] size) {
        if (frame.length != 7 || size.length != 3) {
            throw new IllegalArgumentException("repère de 7 nombres et taille de 3 attendus");
        }
        ByteBuffer command = beginCommand(OP_SET_SENSOR, SET_SENSOR_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putInt(index).putInt(bodyNode);
        for (float value : frame) {
            command.putFloat(value);
        }
        command.putInt(shape);
        for (float value : size) {
            command.putFloat(value);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ENERGY} (ADR-176 D3, ADR-182) : le contenu des 4 réserves d'un véhicule, chacune
     * dans son unité. {@link Float#NaN} garde la valeur ; une valeur hors de {@code [0, capacité]} y est ramenée. Ne
     * réveille pas le véhicule.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param stores le contenu de chaque rang, quatre valeurs
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si {@code stores} n'a pas quatre valeurs
     */
    public SimCommandStream setEnergy(int handleIndex, int handleGeneration, float[] stores) {
        if (stores.length != 4) {
            throw new IllegalArgumentException(stores.length + " réserves au lieu de 4");
        }
        ByteBuffer command = beginCommand(OP_SET_ENERGY, SET_ENERGY_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration);
        for (float store : stores) {
            command.putFloat(store);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_WEAR} (ADR-176 D4) : l'usure d'une roue d'un véhicule, de 0 à 1. {@link Float#NaN}
     * garde la valeur ; une valeur hors de [0, 1] y est ramenée. Ne réveille pas le véhicule.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param wheel rang de la roue dans {@code wheels} de la definition
     * @param wear l'usure, ou {@code NaN} pour la garder
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setWear(int handleIndex, int handleGeneration, int wheel, float wear) {
        ByteBuffer command = beginCommand(OP_SET_WEAR, SET_WEAR_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putInt(wheel).putFloat(wear);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_WET} (ADR-176 D5) : le mouillé de la route sous un véhicule, de 0 (sec) à 1.
     * {@link Float#NaN} garde la valeur ; une valeur hors de [0, 1] y est ramenée. Ne réveille pas le véhicule.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param wet le mouillé, ou {@code NaN} pour le garder
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream setWet(int handleIndex, int handleGeneration, float wet) {
        ByteBuffer command = beginCommand(OP_SET_WET, SET_WET_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putFloat(wet).putInt(0);
        commands.add(command.array());
        return this;
    }

    private SimCommandStream setAssemblyStateChecked(int handleIndex, int handleGeneration, byte[] state) {
        if (state.length > MAX_ASSEMBLY_STATE_BYTES || state.length % 8 != 0) {
            throw new IllegalArgumentException("bloc d'état de " + state.length + " octets : un multiple de 8, au plus "
                    + MAX_ASSEMBLY_STATE_BYTES);
        }
        ByteBuffer command = beginCommand(OP_SET_ASSEMBLY_STATE, SET_ASSEMBLY_STATE_BYTES + state.length);
        command.putInt(handleIndex).putInt(handleGeneration).putInt(state.length).put(state);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_WHEEL_TORQUES} (R-1082, ADR-167 D9) : le couple que les contrôleurs d'un véhicule
     * posent sur chacune de ses roues, qui vaut jusqu'à la suivante. Il s'ajoute à celui du motopropulseur ; sans
     * {@code powertrain}, c'est tout le couple de la roue.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param torques un couple par roue, dans l'ordre de la definition, en N·m, positif vers l'avant ; vide pour n'en
     *     poser aucun
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_WHEEL_TORQUES} couples
     */
    public SimCommandStream setWheelTorques(int handleIndex, int handleGeneration, float[] torques) {
        if (torques.length > MAX_WHEEL_TORQUES) {
            throw new IllegalArgumentException(torques.length + " couples, au-delà de " + MAX_WHEEL_TORQUES + " roues");
        }
        ByteBuffer command = beginCommand(OP_SET_WHEEL_TORQUES, SET_WHEEL_TORQUES_BYTES + torques.length * 4);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) torques.length).putShort((short) 0);
        for (float torque : torques) {
            command.putFloat(torque);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_TRACK_TORQUES} (ADR-217 D3, CAP-61) : le couple que les contrôleurs d'un véhicule
     * posent sur le barbotin de chacune de ses chenilles, qui vaut jusqu'à la suivante. Il s'ajoute à celui du
     * motopropulseur et de la direction.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param torques un couple par chenille, dans l'ordre de la definition, en N·m, positif vers l'avant ; vide pour n'en
     *     poser aucun
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_TRACK_TORQUES} couples
     */
    public SimCommandStream setTrackTorques(int handleIndex, int handleGeneration, float[] torques) {
        if (torques.length > MAX_TRACK_TORQUES) {
            throw new IllegalArgumentException(torques.length + " couples, au-delà de " + MAX_TRACK_TORQUES
                    + " chenilles");
        }
        ByteBuffer command = beginCommand(OP_SET_TRACK_TORQUES, SET_TRACK_TORQUES_BYTES + torques.length * 4);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) torques.length).putShort((short) 0);
        for (float torque : torques) {
            command.putFloat(torque);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_MOVING_SURFACES} (ADR-216 D6) : la commande de chaque surface mobile d'une assembly, qui
     * vaut jusqu'à la suivante ; le natif réveille les corps qui touchent une surface dont la commande change.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param orders une commande par surface, dans l'ordre de la definition, dans [-1, 1]
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_MOVING_SURFACES} surfaces
     */
    public SimCommandStream setMovingSurfaces(int handleIndex, int handleGeneration, float[] orders) {
        if (orders.length > MAX_MOVING_SURFACES) {
            throw new IllegalArgumentException(orders.length + " commandes, au-delà de " + MAX_MOVING_SURFACES
                    + " surfaces mobiles");
        }
        ByteBuffer command = beginCommand(OP_SET_MOVING_SURFACES, SET_MOVING_SURFACES_BYTES + orders.length * 4);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) orders.length).putShort((short) 0);
        for (float value : orders) {
            command.putFloat(value);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_THRUSTERS} (ADR-204 D3, D8) : la commande de chaque propulseur d'un véhicule, qui
     * vaut jusqu'à la suivante. Seuls les propulseurs que la definition lie à une source la lisent.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param orders une commande par propulseur, dans l'ordre de la definition, dans [-1, 1]
     * @param levels un niveau signé par propulseur, que chaque propulseur direct prend avant le pas suivant ;
     *     {@code null} pour ne poser que les commandes
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_THRUSTERS} propulseurs, ou si {@code levels} n'a pas une
     *     valeur par propulseur
     */
    public SimCommandStream setThrusters(int handleIndex, int handleGeneration, float[] orders, float[] levels) {
        if (orders.length > MAX_THRUSTERS) {
            throw new IllegalArgumentException(orders.length + " commandes, au-delà de " + MAX_THRUSTERS
                    + " propulseurs");
        }
        if (levels != null && levels.length != orders.length) {
            throw new IllegalArgumentException("un niveau par propulseur : " + orders.length + " attendus, "
                    + levels.length + " reçus");
        }
        int values = levels == null ? orders.length : 2 * orders.length;
        ByteBuffer command = beginCommand(OP_SET_THRUSTERS, SET_THRUSTERS_BYTES + values * 4);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) orders.length)
                .putShort((short) (levels == null ? 0 : THRUSTERS_LEVELS));
        for (float value : orders) {
            command.putFloat(value);
        }
        if (levels != null) {
            for (float value : levels) {
                command.putFloat(value);
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute {@code SET_SURFACES} (ADR-214 D4) : pour chaque surface à incidence du véhicule, dans l'ordre de sa
     * definition, sa commande (dans [−1, 1], lue des seules surfaces liées à une source) et ses facteurs d'instance
     * {@code surface.<n>.lift} et {@code .drag} (dans [0, 4]). Le tout vaut jusqu'au suivant.
     *
     * @param handleIndex index du handle de l'assembly
     * @param handleGeneration génération du handle
     * @param entries trois nombres par surface, à la suite : commande, portance, traînée
     * @return ce flux
     * @throws IllegalArgumentException si {@code entries} n'a pas trois nombres par surface, ou au-delà de
     *     {@link #MAX_SURFACES} surfaces
     */
    public SimCommandStream setSurfaces(int handleIndex, int handleGeneration, float[] entries) {
        if (entries.length % 3 != 0 || entries.length / 3 > MAX_SURFACES) {
            throw new IllegalArgumentException(entries.length + " nombres : trois par surface, " + MAX_SURFACES
                    + " surfaces au plus");
        }
        int count = entries.length / 3;
        ByteBuffer command = beginCommand(OP_SET_SURFACES, SET_SURFACES_BYTES + count * SURFACE_ENTRY_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) count).putShort((short) 0);
        for (float value : entries) {
            command.putFloat(value);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute {@code SET_ENVELOPES} (ADR-214 D7) : pour chaque enveloppe plus légère que l'air du véhicule, dans l'ordre de
     * sa definition, la commande de son brûleur (dans [0, 1], que seul l'air chaud lit) et son volume effectif en m³, le
     * paramètre d'instance {@code envelope.<n>.volume}. Le tout vaut jusqu'au suivant.
     *
     * @param handleIndex index du handle de l'assembly
     * @param handleGeneration génération du handle
     * @param entries deux nombres par enveloppe, à la suite : commande, volume
     * @return ce flux
     * @throws IllegalArgumentException si {@code entries} n'a pas deux nombres par enveloppe, ou au-delà de
     *     {@link #MAX_ENVELOPES} enveloppes
     */
    public SimCommandStream setEnvelopes(int handleIndex, int handleGeneration, float[] entries) {
        if (entries.length % 2 != 0 || entries.length / 2 > MAX_ENVELOPES) {
            throw new IllegalArgumentException(entries.length + " nombres : deux par enveloppe, " + MAX_ENVELOPES
                    + " enveloppes au plus");
        }
        int count = entries.length / 2;
        ByteBuffer command = beginCommand(OP_SET_ENVELOPES, SET_ENVELOPES_BYTES + count * ENVELOPE_ENTRY_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) count).putShort((short) 0);
        for (float value : entries) {
            command.putFloat(value);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * La consigne d'un moteur de joint (ADR-216 D3).
     *
     * @param joint rang du joint dans la definition
     * @param target cible d'un servo, en radians ou en blocs
     * @param speed vitesse d'un moteur, ou de la rampe d'un servo
     * @param maxForce force ou couple maximal
     * @param position rampe ou position tenue reprise d'une sauvegarde ; {@code NaN} : aucune
     */
    public record JointMotor(int joint, float target, float speed, float maxForce, float position) {}

    /**
     * Ajoute une commande {@code SET_JOINT_MOTORS} (CAP-77, ADR-216 D3) : la consigne de chaque moteur, qui vaut jusqu'à
     * la suivante.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param motors les consignes, au plus {@link #MAX_JOINT_MOTORS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_JOINT_MOTORS} consignes, ou pour un rang hors d'un u16
     */
    public SimCommandStream setJointMotors(int handleIndex, int handleGeneration, List<JointMotor> motors) {
        if (motors.size() > MAX_JOINT_MOTORS) {
            throw new IllegalArgumentException("au plus " + MAX_JOINT_MOTORS + " consignes de moteurs, "
                    + motors.size() + " reçues");
        }
        ByteBuffer command = beginCommand(OP_SET_JOINT_MOTORS,
                SET_JOINT_MOTORS_BYTES + motors.size() * JOINT_MOTOR_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) motors.size()).putShort((short) 0);
        for (JointMotor motor : motors) {
            checkJointIndex(motor.joint());
            boolean restored = !Float.isNaN(motor.position());
            command.putShort((short) motor.joint()).putShort((short) (restored ? JOINT_MOTOR_POSITION : 0))
                    .putFloat(motor.target()).putFloat(motor.speed()).putFloat(motor.maxForce())
                    .putFloat(restored ? motor.position() : 0f);
        }
        commands.add(command.array());
        return this;
    }

    /** Opcode {@code SET_LEG_COMMAND} : la commande d'un marcheur, avance, virage, pas de côté, hauteur, allure, pieds (ADR-219 D3, D9). */
    public static final int OP_SET_LEG_COMMAND = 91;

    /** Taille de l'en-tête {@code SetLegCommand}, en octets : le handle, le pas de côté, la hauteur, l'avance, le virage, l'allure, le
     * nombre, les drapeaux. */
    public static final int SET_LEG_COMMAND_BYTES = 32;

    /** Drapeau de l'en-tête : l'avance remplace celle du conducteur. */
    public static final int LEG_COMMAND_FORWARD = 1;

    /** Drapeau de l'en-tête : le virage remplace celui du conducteur. */
    public static final int LEG_COMMAND_TURN = 2;

    /** Taille d'un pied imposé, en octets ({@code LegFootOrder}) : la patte, les drapeaux, 4 octets à 0, le point en f64. */
    public static final int LEG_FOOT_ORDER_BYTES = 32;

    /** Au plus ce nombre de pieds imposés par commande : les trente-deux pattes d'un marcheur. */
    public static final int MAX_LEG_FOOT_ORDERS = 32;

    /** Drapeau d'un pied imposé : son prochain appui est le point. */
    public static final int LEG_FOOT_TARGET = 1;

    /** Le rang d'allure qui laisse le moteur choisir. */
    public static final int LEG_GAIT_AUTO = -1;

    /**
     * Un pied imposé (ADR-219 D9).
     *
     * @param leg rang de la patte dans {@code legs.list}
     * @param x le point d'appui voulu, en coordonnées du monde, en blocs
     * @param y idem
     * @param z idem
     */
    public record LegFoot(int leg, double x, double y, double z) {}

    /**
     * Ajoute une commande {@code SET_LEG_COMMAND} (ADR-219 D3, D9) : ce que les sources {@code legs.command} et un
     * contrôleur disent d'un marcheur en plus de l'accélérateur et de la direction du conducteur. Elle <strong>remplace</strong>
     * celle d'avant et vaut jusqu'à la suivante : une patte qu'aucun pied ne nomme est libre.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param forward l'avance, dans [-1, 1], qui prend la place de l'accélérateur et du frein du conducteur, ou
     *     {@code null} : celle du conducteur
     * @param turn le virage, dans [-1, 1], positif à droite, qui prend la place de la direction du conducteur, ou
     *     {@code null} : celle du conducteur
     * @param strafe le pas de côté, dans [-1, 1], positif à droite
     * @param height la hauteur du corps, dans [-1, 1]
     * @param gait le rang de l'allure à tenir, ou {@link #LEG_GAIT_AUTO}
     * @param feet les pieds imposés, au plus {@link #MAX_LEG_FOOT_ORDERS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_LEG_FOOT_ORDERS} pieds, pour un rang de patte ou d'allure
     *     hors d'un u16 ou d'un i16
     */
    public SimCommandStream setLegCommand(int handleIndex, int handleGeneration, Float forward, Float turn, float strafe,
            float height, int gait, List<LegFoot> feet) {
        if (feet.size() > MAX_LEG_FOOT_ORDERS) {
            throw new IllegalArgumentException("au plus " + MAX_LEG_FOOT_ORDERS + " pieds imposés, " + feet.size()
                    + " reçus");
        }
        if (gait < LEG_GAIT_AUTO || gait > Short.MAX_VALUE) {
            throw new IllegalArgumentException("rang d'allure hors d'un i16 : " + gait);
        }
        ByteBuffer command = beginCommand(OP_SET_LEG_COMMAND,
                SET_LEG_COMMAND_BYTES + feet.size() * LEG_FOOT_ORDER_BYTES);
        int flags = (forward != null ? LEG_COMMAND_FORWARD : 0) | (turn != null ? LEG_COMMAND_TURN : 0);
        command.putInt(handleIndex).putInt(handleGeneration).putFloat(strafe).putFloat(height)
                .putFloat(forward != null ? forward : 0f).putFloat(turn != null ? turn : 0f)
                .putShort((short) gait).putShort((short) feet.size()).putInt(flags);
        for (LegFoot foot : feet) {
            if (foot.leg() < 0 || foot.leg() > 0xFFFF) {
                throw new IllegalArgumentException("rang de patte hors d'un u16 : " + foot.leg());
            }
            command.putShort((short) foot.leg()).putShort((short) LEG_FOOT_TARGET).putInt(0).putDouble(foot.x())
                    .putDouble(foot.y()).putDouble(foot.z());
        }
        commands.add(command.array());
        return this;
    }

    /** Opcode {@code SET_WHEEL_RETRACTS} : l'escamotage des roues d'un véhicule (CAP-100, ADR-228). */
    public static final int OP_SET_WHEEL_RETRACTS = 134;

    /** Taille de l'en-tête {@code SetWheelRetracts}, en octets : le handle, le nombre. */
    public static final int SET_WHEEL_RETRACTS_BYTES = 12;

    /** Taille de l'escamotage d'une roue ({@code WheelRetractEntry} du natif), en octets. */
    public static final int WHEEL_RETRACT_BYTES = 48;

    /** Roues d'un véhicule, au plus (R-1052) ; le miroir de {@code dm::vehicle::MAX_WHEELS}. */
    public static final int MAX_WHEELS = 32;

    /** Drapeau d'un escamotage : la roue se range même quand le véhicule porte sur ses roues. */
    static final int WHEEL_RETRACT_UNDER_LOAD = 1;

    /** Opcode {@code SET_RETRACTIONS} : la commande et la position de l'escamotage de chaque roue (CAP-100, ADR-228). */
    public static final int OP_SET_RETRACTIONS = 135;

    /** Taille de l'en-tête {@code SetRetractions}, en octets : le handle, le nombre. */
    public static final int SET_RETRACTIONS_BYTES = 12;

    /** Taille d'une roue dans {@code SET_RETRACTIONS}, en octets : sa commande puis sa position. */
    public static final int RETRACTION_ENTRY_BYTES = 8;

    /**
     * Ajoute une commande {@code SET_WHEEL_RETRACTS} (CAP-100, ADR-228) : l'escamotage des roues de l'assembly, qui remplace
     * le précédent ; une roue absente de la liste ne s'escamote pas.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param retracts l'escamotage de chaque roue qui en déclare un, au plus {@link #MAX_WHEELS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_WHEELS} entrées, ou pour un rang hors de son champ
     */
    public SimCommandStream setWheelRetracts(int handleIndex, int handleGeneration,
            List<dev.axion.definition.Retracts.Retract> retracts) {
        if (retracts.size() > MAX_WHEELS) {
            throw new IllegalArgumentException("au plus " + MAX_WHEELS + " roues, " + retracts.size() + " reçues");
        }
        ByteBuffer command = beginCommand(OP_SET_WHEEL_RETRACTS,
                SET_WHEEL_RETRACTS_BYTES + retracts.size() * WHEEL_RETRACT_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) retracts.size()).putShort((short) 0);
        for (dev.axion.definition.Retracts.Retract retract : retracts) {
            if (retract.wheel() < 0 || retract.wheel() > 0xFFFF) {
                throw new IllegalArgumentException("rang hors de son champ : " + retract);
            }
            command.putShort((short) retract.wheel())
                    .putShort((short) (retract.underLoad() ? WHEEL_RETRACT_UNDER_LOAD : 0))
                    .putFloat(retract.pivot()[0]).putFloat(retract.pivot()[1]).putFloat(retract.pivot()[2])
                    .putFloat(retract.axis()[0]).putFloat(retract.axis()[1]).putFloat(retract.axis()[2])
                    .putFloat(retract.angle())
                    .putFloat(retract.offset()[0]).putFloat(retract.offset()[1]).putFloat(retract.offset()[2])
                    .putFloat(retract.time());
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_RETRACTIONS} (CAP-100, ADR-228) : ce que la source de chaque roue demande, de 0 (sortie)
     * à 1 (rangée), et, au retour d'une sauvegarde ou d'un corps refait, où chacune en était.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param orders une commande par roue, dans l'ordre de la definition, au plus {@link #MAX_WHEELS}
     * @param positions la position de chaque roue, {@code null} pour garder celles du natif
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_WHEELS} roues, ou si les positions ne sont pas une par roue
     */
    public SimCommandStream setRetractions(int handleIndex, int handleGeneration, float[] orders, float[] positions) {
        if (orders.length > MAX_WHEELS || (positions != null && positions.length != orders.length)) {
            throw new IllegalArgumentException("au plus " + MAX_WHEELS + " roues, et une position par roue : "
                    + orders.length + " commandes, " + (positions == null ? "aucune" : positions.length) + " positions");
        }
        ByteBuffer command = beginCommand(OP_SET_RETRACTIONS,
                SET_RETRACTIONS_BYTES + orders.length * RETRACTION_ENTRY_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) orders.length).putShort((short) 0);
        for (int wheel = 0; wheel < orders.length; wheel++) {
            command.putFloat(orders[wheel]).putFloat(positions == null ? Float.NaN : positions[wheel]);
        }
        commands.add(command.array());
        return this;
    }

    /** Opcode {@code RESUME_LEGS} : un marcheur tout juste né reprend la marche que sa sauvegarde gardait (ADR-219 D8). */
    public static final int OP_RESUME_LEGS = 133;

    /** Taille de l'en-tête {@code ResumeLegs}, en octets : le handle et la longueur de l'état qui suit. */
    public static final int RESUME_LEGS_BYTES = 12;

    /**
     * Ajoute une commande {@code RESUME_LEGS} (ADR-219 D8) : un marcheur que ce flux crée reprend son allure, sa phase et le
     * pied de chaque patte. Un état qui ne lui convient pas ne change rien : il naît au repos.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param state l'état du marcheur, tel que {@code SIM_OUT} le rapporte, une patte par patte de la definition
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si l'état dépasse {@link #MAX_ASSEMBLY_STATE_BYTES} ou n'est pas un multiple de 8
     *     octets
     */
    public SimCommandStream resumeLegs(int handleIndex, int handleGeneration, byte[] state) {
        if (state.length > MAX_ASSEMBLY_STATE_BYTES || state.length % 8 != 0) {
            throw new IllegalArgumentException("état d'un marcheur de " + state.length + " octets");
        }
        ByteBuffer command = beginCommand(OP_RESUME_LEGS, RESUME_LEGS_BYTES + state.length);
        command.putInt(handleIndex).putInt(handleGeneration).putInt(state.length).put(state);
        commands.add(command.array());
        return this;
    }

    /**
     * Une charge portée (ADR-217 D7) : un pavé plein dans le repère du corps qui la porte.
     *
     * @param body rang du corps dans {@code bodies} de la definition, 0 pour le corps racine
     * @param mass sa masse, en kg
     * @param center son centre, {@code x, y, z}, en blocs
     * @param rotation sa rotation, {@code x, y, z, w}
     * @param size ses côtés, en blocs
     */
    public record Load(int body, float mass, float[] center, float[] rotation, float[] size) {

        /** Copie les tableaux : la commande s'écrit plus tard. */
        public Load {
            center = center.clone();
            rotation = rotation.clone();
            size = size.clone();
        }
    }

    /**
     * Ajoute une commande {@code SET_LOADS} (CAP-34, ADR-217 D7) : la liste des charges de l'assembly, qui remplace la
     * précédente ; une liste vide les retire toutes.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param loads les charges, au plus {@link #MAX_LOADS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_LOADS} charges, ou pour un rang de corps hors d'un u16
     */
    public SimCommandStream setLoads(int handleIndex, int handleGeneration, List<Load> loads) {
        if (loads.size() > MAX_LOADS) {
            throw new IllegalArgumentException("au plus " + MAX_LOADS + " charges, " + loads.size() + " reçues");
        }
        ByteBuffer command = beginCommand(OP_SET_LOADS, SET_LOADS_BYTES + loads.size() * LOAD_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) loads.size()).putShort((short) 0);
        for (Load load : loads) {
            if (load.body() < 0 || load.body() > 0xFFFF) {
                throw new IllegalArgumentException("le rang d'un corps tient sur un u16 : " + load.body());
            }
            command.putShort((short) load.body()).putShort((short) 0).putFloat(load.mass());
            for (float value : load.center()) {
                command.putFloat(value);
            }
            for (float value : load.rotation()) {
                command.putFloat(value);
            }
            for (float value : load.size()) {
                command.putFloat(value);
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Un flotteur (ADR-213 D2) : une boîte posée dans le repère du corps qui la porte.
     *
     * @param body le rang du corps dans {@code bodies} de la definition
     * @param volume son volume, en m³
     * @param center son centre, dans le repère du corps, en blocs
     * @param rotation sa rotation dans ce repère, {@code x, y, z, w}
     * @param size ses côtés, en blocs
     */
    public record FloatEntry(int body, float volume, float[] center, float[] rotation, float[] size) {

        /** Copie les tableaux : la commande s'écrit plus tard. */
        public FloatEntry {
            center = center.clone();
            rotation = rotation.clone();
            size = size.clone();
        }
    }

    /**
     * Ajoute une commande {@code SET_WATER} (CAP-18, ADR-213 D2) : les flotteurs, la traînée et l'amortissement dans
     * l'eau de l'assembly, qui remplacent les précédents ; sans flotteur ni drapeau, l'assembly revient aux octants et aux
     * valeurs par défaut.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param flags 1 : la traînée est déclarée ; 2 : l'amortissement est déclaré
     * @param drag la traînée, {@code Cd·A} en m² sur les axes x, y, z du corps
     * @param damping l'amortissement linéaire, en s⁻¹
     * @param floats les flotteurs, au plus {@link #MAX_FLOATS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_FLOATS} flotteurs, pour un rang de corps hors d'un u16 ou
     *     une traînée qui n'a pas trois composantes
     */
    public SimCommandStream setWater(int handleIndex, int handleGeneration, int flags, float[] drag, float damping,
            List<FloatEntry> floats) {
        if (floats.size() > MAX_FLOATS) {
            throw new IllegalArgumentException("au plus " + MAX_FLOATS + " flotteurs, " + floats.size() + " reçus");
        }
        if (drag.length != 3) {
            throw new IllegalArgumentException("la traînée a trois composantes : " + drag.length);
        }
        ByteBuffer command = beginCommand(OP_SET_WATER, SET_WATER_BYTES + floats.size() * FLOAT_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) floats.size()).putShort((short) flags);
        for (float value : drag) {
            command.putFloat(value);
        }
        command.putFloat(damping);
        for (FloatEntry entry : floats) {
            if (entry.body() < 0 || entry.body() > 0xFFFF) {
                throw new IllegalArgumentException("le rang d'un corps tient sur un u16 : " + entry.body());
            }
            command.putShort((short) entry.body()).putShort((short) 0).putFloat(entry.volume());
            for (float value : entry.center()) {
                command.putFloat(value);
            }
            for (float value : entry.rotation()) {
                command.putFloat(value);
            }
            for (float value : entry.size()) {
                command.putFloat(value);
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_PROPELLERS} (CAP-17, ADR-213 D4) : les hélices des propulseurs de l'assembly, qui
     * remplacent les précédentes ; un propulseur absent de la liste revient au comportement d'ADR-204.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param propellers les hélices, au plus {@link #MAX_PROPELLERS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_PROPELLERS} hélices, ou pour un rang ou un milieu hors de
     *     leur champ
     */
    public SimCommandStream setPropellers(int handleIndex, int handleGeneration,
            List<dev.axion.definition.Propellers.Propeller> propellers) {
        if (propellers.size() > MAX_PROPELLERS) {
            throw new IllegalArgumentException("au plus " + MAX_PROPELLERS + " hélices, " + propellers.size() + " reçues");
        }
        ByteBuffer command = beginCommand(OP_SET_PROPELLERS, SET_PROPELLERS_BYTES + propellers.size() * PROPELLER_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) propellers.size()).putShort((short) 0);
        for (dev.axion.definition.Propellers.Propeller propeller : propellers) {
            if (propeller.thruster() < 0 || propeller.thruster() > 0xFFFF || propeller.medium() < 0
                    || propeller.medium() > 0xFF) {
                throw new IllegalArgumentException("rang ou milieu hors de leur champ : " + propeller);
            }
            command.putShort((short) propeller.thruster()).put((byte) propeller.medium()).put((byte) 0)
                    .putFloat(propeller.diameter()).putFloat(propeller.advanceSpeed())
                    .putFloat(propeller.reactionTorque()).putFloat(propeller.inertia());
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_GIMBALS} (ADR-213 D5, A247) : la poussée vectorielle des propulseurs de l'assembly,
     * qui remplace la précédente ; un propulseur absent de la liste garde son axe.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param gimbals les poussées vectorielles, au plus {@link #MAX_PROPELLERS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_PROPELLERS} entrées, ou pour un rang ou une entrée hors de
     *     leur champ
     */
    public SimCommandStream setGimbals(int handleIndex, int handleGeneration,
            List<dev.axion.definition.Gimbals.Gimbal> gimbals) {
        if (gimbals.size() > MAX_PROPELLERS) {
            throw new IllegalArgumentException(
                    "au plus " + MAX_PROPELLERS + " propulseurs orientables, " + gimbals.size() + " reçus");
        }
        ByteBuffer command = beginCommand(OP_SET_GIMBALS, SET_GIMBALS_BYTES + gimbals.size() * GIMBAL_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) gimbals.size()).putShort((short) 0);
        for (dev.axion.definition.Gimbals.Gimbal gimbal : gimbals) {
            if (gimbal.thruster() < 0 || gimbal.thruster() > 0xFFFF || gimbal.input() < 0 || gimbal.input() > 0xFF) {
                throw new IllegalArgumentException("rang ou entrée hors de leur champ : " + gimbal);
            }
            command.putShort((short) gimbal.thruster()).put((byte) gimbal.input()).put((byte) 0)
                    .putFloat(gimbal.axis()[0]).putFloat(gimbal.axis()[1]).putFloat(gimbal.axis()[2])
                    .putFloat(gimbal.gain()).putFloat(gimbal.maxAngle());
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_ROTORS} (CAP-17, ADR-214 D5) : le rotor et la courbe d'entrée des propulseurs de
     * l'assembly, qui remplacent les précédents ; un propulseur absent de la liste n'a ni cyclique, ni effet de sol, ni
     * autorotation, ni courbe d'entrée.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param rotors les rotors, au plus {@link #MAX_PROPELLERS}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de {@link #MAX_PROPELLERS} rotors, ou pour un rang, un nombre de points
     *     ou des drapeaux hors de leur champ
     */
    public SimCommandStream setRotors(int handleIndex, int handleGeneration,
            List<dev.axion.definition.Rotors.Rotor> rotors) {
        if (rotors.size() > MAX_PROPELLERS) {
            throw new IllegalArgumentException("au plus " + MAX_PROPELLERS + " rotors, " + rotors.size() + " reçus");
        }
        ByteBuffer command = beginCommand(OP_SET_ROTORS, SET_ROTORS_BYTES + rotors.size() * ROTOR_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) rotors.size()).putShort((short) 0);
        for (dev.axion.definition.Rotors.Rotor rotor : rotors) {
            int points = dev.axion.definition.Rotors.CURVE_POINTS;
            if (rotor.thruster() < 0 || rotor.thruster() > 0xFFFF || rotor.ground().length > points
                    || rotor.inlet().length > points || rotor.flags() < 0) {
                throw new IllegalArgumentException("rang, points ou drapeaux hors de leur champ : " + rotor);
            }
            command.putShort((short) rotor.thruster()).put((byte) rotor.ground().length)
                    .put((byte) rotor.inlet().length).putInt(rotor.flags()).putFloat(rotor.tiltSlope())
                    .putFloat(rotor.autorotation()).putFloat(rotor.pitchGain()).putFloat(rotor.rollGain())
                    .putFloat(rotor.pitchCommand()).putFloat(rotor.rollCommand());
            for (float[][] curve : new float[][][] {rotor.ground(), rotor.inlet()}) {
                for (int i = 0; i < points; i++) {
                    command.putFloat(i < curve.length ? curve[i][0] : 0f).putFloat(i < curve.length ? curve[i][1] : 0f);
                }
            }
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_TEMPERATURES} (ADR-214 D6, D7) : la température gardée de chaque enveloppe plus légère
     * que l'air, puis celle du moteur et de chaque propulseur qui déclare {@code thermal}, dans l'ordre de la definition ;
     * un 0 ou une valeur non finie laisse l'air la remplacer. Un véhicule relu d'une sauvegarde repart chaud.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param envelopes la température de chaque enveloppe, en K ; au plus {@link #MAX_ENVELOPES}
     * @param thermals la température du moteur et des propulseurs déclarés, en K ; au plus
     *     {@link dev.axion.definition.Thermals#MAX}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException au-delà de ces nombres
     */
    public SimCommandStream setTemperatures(int handleIndex, int handleGeneration, float[] envelopes,
            float[] thermals) {
        if (envelopes.length > MAX_ENVELOPES || thermals.length > dev.axion.definition.Thermals.MAX) {
            throw new IllegalArgumentException(envelopes.length + " enveloppes et " + thermals.length
                    + " températures : au plus " + MAX_ENVELOPES + " et " + dev.axion.definition.Thermals.MAX);
        }
        ByteBuffer command = beginCommand(OP_SET_TEMPERATURES,
                SET_TEMPERATURES_BYTES + 4 * (envelopes.length + thermals.length));
        command.putInt(handleIndex).putInt(handleGeneration).putShort((short) envelopes.length)
                .putShort((short) thermals.length);
        for (float value : envelopes) {
            command.putFloat(value);
        }
        for (float value : thermals) {
            command.putFloat(value);
        }
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code SET_PAIR_EXCLUSION} (ADR-214 D10, CAP-98) : écarter la collision de deux assemblies, dans
     * la même dimension, jusqu'à ce que leurs boîtes englobantes — la première élargie de {@code margin} — soient
     * disjointes pendant {@code clearTicks} ticks consécutifs, ou au plus {@code maxTicks} ticks ; le natif la lève de
     * lui-même. Une paire déjà écartée est remplacée.
     *
     * @param aIndex rang du handle de la première assembly
     * @param aGeneration sa génération
     * @param bIndex rang du handle de la seconde
     * @param bGeneration sa génération
     * @param margin la marge de dégagement, en blocs, dans {@code [0 ; 64]}
     * @param clearTicks les ticks consécutifs dégagés, dans {@code [1 ; 65535]}
     * @param maxTicks le plus de ticks, dans {@code [1 ; 65535]}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si une valeur est hors de ses bornes
     */
    public SimCommandStream setPairExclusion(int aIndex, int aGeneration, int bIndex, int bGeneration, float margin,
            int clearTicks, int maxTicks) {
        if (!(margin >= 0f && margin <= 64f)) {
            throw new IllegalArgumentException("setPairExclusion : la marge tient dans [0 ; 64] : " + margin);
        }
        if (clearTicks < 1 || clearTicks > 0xFFFF || maxTicks < 1 || maxTicks > 0xFFFF) {
            throw new IllegalArgumentException("setPairExclusion : les ticks tiennent dans [1 ; 65535] : " + clearTicks
                    + ", " + maxTicks);
        }
        ByteBuffer command = beginCommand(OP_SET_PAIR_EXCLUSION, SET_PAIR_EXCLUSION_BYTES);
        command.putInt(aIndex).putInt(aGeneration).putInt(bIndex).putInt(bGeneration).putFloat(margin)
                .putShort((short) clearTicks).putShort((short) maxTicks);
        commands.add(command.array());
        return this;
    }

    private static void checkJointIndex(int joint) {
        if (joint < 0 || joint > MAX_JOINT_INDEX) {
            throw new IllegalArgumentException("le rang d'un joint tient sur un u16 : " + joint);
        }
    }

    /** {@return {@code value} arrondi au prochain multiple de 8} */
    private static int alignUp8(int value) {
        return (value + 7) & ~7;
    }

    /** {@return le nombre de commandes, à passer à {@code submit}} */
    public int count() {
        return commands.size();
    }

    /** {@return le nombre d'impacts de Minecraft, à passer à {@code submit} (ADR-236 D9)} */
    public int impactCount() {
        return impacts.size();
    }

    /** {@return les impacts de Minecraft, bout à bout, prêts à écrire dans {@code IMPACT_IN} après son en-tête} */
    public byte[] impactBytes() {
        ByteBuffer all = ByteBuffer.allocate(impacts.size() * EXTERNAL_IMPACT_BYTES);
        for (byte[] impact : impacts) {
            all.put(impact);
        }
        return all.array();
    }

    /** Opcode {@code SET_DEFORM_LEVEL} : le niveau de qualité du champ de déformation d'une assembly (ADR-237, C-42). */
    public static final int OP_SET_DEFORM_LEVEL = 154;

    /** Taille de {@code SET_DEFORM_LEVEL}, en octets : le handle, le niveau. */
    public static final int SET_DEFORM_LEVEL_BYTES = 12;

    /** Le niveau de la session, celui d'{@code axion_set_quality} : l'assembly n'en a plus de propre. */
    public static final int DEFORM_LEVEL_SESSION = -1;

    /** Opcode {@code OBSERVE_DEFORM} : l'assembly est vue, à cette distance (ADR-237, R-481). */
    public static final int OP_OBSERVE_DEFORM = 155;

    /** Taille de {@code OBSERVE_DEFORM}, en octets : le handle, la distance. */
    public static final int OBSERVE_DEFORM_BYTES = 12;

    /**
     * Ajoute une commande {@code SET_DEFORM_LEVEL} (ADR-246, C-68) : le niveau du champ d'une assembly, de 0 ({@code Q-0}) à 4
     * ({@code Q-4}), que le rendu a calculé par la distance (R-1250). Le natif n'écrit alors que les couches de ce niveau
     * (R-1230). Sans effet sur une assembly dont il ne tient pas de champ.
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param level de 0 à 4, ou {@link #DEFORM_LEVEL_SESSION}
     * @return {@code this}, pour chaîner
     * @throws IllegalArgumentException si le niveau n'est ni de 0 à 4 ni celui de la session
     */
    public SimCommandStream setDeformLevel(int handleIndex, int handleGeneration, int level) {
        if (level != DEFORM_LEVEL_SESSION && (level < 0 || level > 4)) {
            throw new IllegalArgumentException("niveau de déformation de 0 à 4 ou celui de la session : " + level);
        }
        ByteBuffer command = beginCommand(OP_SET_DEFORM_LEVEL, SET_DEFORM_LEVEL_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putInt(level);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute une commande {@code OBSERVE_DEFORM} (ADR-246, C-68) : l'assembly est vue à cette distance de l'observateur le plus
     * proche. Quand la mémoire des champs manque, le champ vu il y a le plus longtemps cède le premier, à égalité le plus
     * lointain (R-481).
     *
     * @param handleIndex rang du handle d'assembly
     * @param handleGeneration génération du handle
     * @param distance distance en mètres ; un nombre négatif ou non fini compte pour « infiniment loin »
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream observeDeform(int handleIndex, int handleGeneration, float distance) {
        ByteBuffer command = beginCommand(OP_OBSERVE_DEFORM, OBSERVE_DEFORM_BYTES);
        command.putInt(handleIndex).putInt(handleGeneration).putFloat(distance);
        commands.add(command.array());
        return this;
    }

    /**
     * Ajoute à ce flux toutes les commandes d'un autre, dans l'ordre (composition de
     * plusieurs fournisseurs pour un même tick — tuiles du monde, assemblies…).
     *
     * @param other flux dont les commandes sont ajoutées à la fin de celui-ci
     * @return {@code this}, pour chaîner
     */
    public SimCommandStream merge(SimCommandStream other) {
        commands.addAll(other.commands);
        impacts.addAll(other.impacts);
        return this;
    }

    /**
     * {@return le flux complet — en-tête puis commandes — prêt à écrire dans
     * {@code SIM_IN}}
     */
    public byte[] toBytes() {
        int total = STREAM_HEADER_BYTES;
        for (byte[] command : commands) {
            total += command.length;
        }
        ByteBuffer stream = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        stream.putInt(CURRENT_SCHEMA);
        stream.putInt(0); // _pad
        for (byte[] command : commands) {
            stream.put(command);
        }
        return stream.array();
    }
}
