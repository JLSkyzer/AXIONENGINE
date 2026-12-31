package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Ce que la tôle emporte (CAP-124, ADR-242) : les nodes d'une definition qui suivent la déformation de la pièce qui les
 * porte — sockets, sièges, vues, capteurs, roues, propulseurs, surfaces portantes, enveloppes, et ceux que
 * {@code deformation.follow.nodes} ajoute —, ce que ce déplacement change à la conduite (l'ancrage des roues, le point des
 * propulseurs et des surfaces, la traînée), et les joints qu'une animation mène (R-932, {@code animations.<nom>.drives_joint}).
 *
 * <p>Logique pure, sans Forge : la section {@code FOLLOW} et la section {@code JOINT_DRIVES} du {@code DEFN} 16 se
 * décident ici ; le natif en juge la forme, Java le sens. Le suivi est celui du schéma 21 : un schéma plus ancien lit
 * {@code drives_joint} sans l'exécuter et ne déplace rien, parce que le schéma est le contrat de ce qu'une definition fait.
 */
public final class Follow {

    /** Le premier schéma qui suit la tôle. */
    public static final int FIRST_SCHEMA = DefinitionRegistry.SCHEMA_TWENTY_ONE;

    /** Nodes que la tôle emporte, au plus ; le miroir de {@code ax_model::dm::follow::MAX_FOLLOW_NODES}. */
    public static final int MAX_NODES = 256;

    /** Joints qu'une animation mène, au plus ; le miroir de {@code MAX_JOINT_DRIVES}. */
    public static final int MAX_DRIVES = 128;

    /** Le plus grand gain de traînée ; le miroir de {@code MAX_DRAG_GAIN}. */
    public static final double MAX_DRAG_GAIN = 5.0;

    /** La plus grande hausse de traînée ; le miroir de {@code MAX_DRAG_RISE}. */
    public static final double MAX_DRAG_RISE = 4.0;

    /** La hausse de traînée au plus quand la definition donne un gain sans plafond. */
    public static final double DEFAULT_DRAG_RISE = 1.0;

    /** L'ancrage de chaque roue suit sa tôle. */
    static final int FLAG_WHEELS = 1;

    /** Le point de poussée de chaque propulseur suit sa tôle. */
    static final int FLAG_THRUSTERS = 2;

    /** Le point de chaque surface portante suit sa tôle. */
    static final int FLAG_SURFACES = 4;

    /** La déformation augmente la traînée. */
    static final int FLAG_DRAG = 8;

    /** Octets de l'en-tête de la section {@code FOLLOW}. */
    static final int HEADER_BYTES = 16;

    /** Octets d'un node de la section {@code FOLLOW}. */
    static final int NODE_BYTES = 4;

    /** Octets de l'en-tête de la section {@code JOINT_DRIVES}. */
    static final int DRIVES_HEADER_BYTES = 4;

    /** Octets d'un joint mené. */
    static final int DRIVE_BYTES = 4;

    /** Les nodes que la definition porte déjà, par le chemin de leur référence. */
    private static final Pattern CARRIED = Pattern.compile(
            "\\$\\.(?:(?:wheels|seats|cameras|sensors|envelopes|aero\\.surfaces|propulsion\\.thrusters)\\[\\d+]\\.node"
                    + "|sockets\\[\\d+]\\.(?:node|name)|deformation\\.follow\\.nodes\\[\\d+])");

    private Follow() {}

    private static int version(JsonObject root) {
        return root.get("schema") instanceof JsonPrimitive schema && schema.isNumber() ? schema.getAsInt() : 1;
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent != null && parent.get(key) instanceof JsonObject child ? child : null;
    }

    private static boolean enabled(JsonObject block) {
        return block == null || !(block.get("enabled") instanceof JsonPrimitive flag) || flag.getAsBoolean();
    }

    private static boolean flag(JsonObject block, String key) {
        return block == null || !(block.get(key) instanceof JsonPrimitive flag) || flag.getAsBoolean();
    }

    private static double number(JsonObject block, String key, double fallback) {
        return block != null && block.get(key) instanceof JsonPrimitive value && value.isNumber()
                ? value.getAsDouble() : fallback;
    }

    /**
     * {@return vrai si la definition suit sa tôle} Il faut le schéma 21, que ni {@code deformation.enabled} ni
     * {@code deformation.follow.enabled} ne l'éteignent, et une part qui porte une région de déformation : sans elle, rien
     * ne bouge.
     *
     * @param root la definition, déjà jugée
     * @param deformable vrai si l'une de ses parts porte une région de déformation
     */
    static boolean declared(JsonObject root, boolean deformable) {
        JsonObject deformation = object(root, "deformation");
        return version(root) >= FIRST_SCHEMA && deformable && enabled(deformation) && enabled(object(deformation, "follow"));
    }

    /**
     * {@return vrai si la definition demande que le natif suive sa tôle} Ce que {@link #declared} décide, avec la part
     * déformable que la definition elle-même déclare : une part qui nomme au moins une région.
     *
     * @param root la definition, déjà jugée
     */
    public static boolean requested(JsonObject root) {
        return declared(root, deformable(root));
    }

    /** {@return vrai si l'une des parts de la definition nomme une région de déformation} */
    static boolean deformable(JsonObject root) {
        if (!(root.get("parts") instanceof JsonArray parts)) {
            return false;
        }
        for (JsonElement part : parts) {
            if (part instanceof JsonObject declared && declared.get("root_node") != null
                    && declared.get("deform_regions") instanceof JsonArray regions && !regions.isEmpty()
                    && !DeformRules.rigid(declared)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return le node de l'asset qui est la racine de chaque part du {@code DEFN}, au rang des parts ; une part sans
     * {@code root_node} n'est pas dans le {@code DEFN}, et ne compte pas} Ce que R-940 lit pour dire quelle part porte un
     * socket.
     *
     * @param root la definition, déjà jugée
     * @param referenceNodes le node que désigne chaque référence du {@code DEFN}, dans leur ordre
     */
    public static int[] partNodes(JsonObject root, int[] referenceNodes) {
        if (!(root.get("parts") instanceof JsonArray parts)) {
            return new int[0];
        }
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        Map<String, Integer> byPath = new java.util.HashMap<>();
        for (int rank = 0; rank < references.size(); rank++) {
            byPath.put(references.get(rank).path(), rank);
        }
        List<Integer> nodes = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            Integer rank = byPath.get("$.parts[" + i + "].root_node");
            if (rank != null) {
                nodes.add(rank < referenceNodes.length ? referenceNodes[rank] : -1);
            }
        }
        return nodes.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * {@return le rang, dans la liste des références, de chaque node qui suit, dans l'ordre de cette liste}
     *
     * @param references les références de la definition, qui ne se répètent pas : une par chemin
     */
    static List<Integer> nodes(List<DefinitionChecker.AssetReference> references) {
        List<Integer> ranks = new ArrayList<>();
        for (int rank = 0; rank < references.size(); rank++) {
            DefinitionChecker.AssetReference reference = references.get(rank);
            boolean node = reference.category() == NameCategory.NODE || reference.category() == NameCategory.SOCKET_NODE;
            if (node && CARRIED.matcher(reference.path()).matches()) {
                ranks.add(rank);
            }
        }
        return List.copyOf(ranks);
    }

    /** {@return les drapeaux de la section, voir {@code ax_model::dm::follow::follow_flags}} */
    static int flags(JsonObject root) {
        JsonObject follow = object(object(root, "deformation"), "follow");
        int flags = (flag(follow, "wheels") ? FLAG_WHEELS : 0) | (flag(follow, "thrusters") ? FLAG_THRUSTERS : 0)
                | (flag(follow, "surfaces") ? FLAG_SURFACES : 0);
        return dragGain(root) > 0.0 ? flags | FLAG_DRAG : flags;
    }

    /** {@return le gain de traînée : la hausse de {@code Cd·A}, en fraction, par mètre de déplacement plastique moyen} */
    static float dragGain(JsonObject root) {
        return (float) number(object(object(object(root, "deformation"), "follow"), "drag"), "gain", 0.0);
    }

    /** {@return la hausse de traînée au plus, en fraction de {@code Cd·A}} */
    static float dragMax(JsonObject root) {
        return dragGain(root) > 0.0
                ? (float) number(object(object(object(root, "deformation"), "follow"), "drag"), "max", DEFAULT_DRAG_RISE)
                : 0f;
    }

    /** {@return les octets de la section {@code FOLLOW} pour {@code nodes} nodes} */
    static int size(int nodes) {
        return HEADER_BYTES + nodes * NODE_BYTES;
    }

    /** Écrit la section {@code FOLLOW}. */
    static void write(JsonObject root, List<Integer> nodes, ByteBuffer out) {
        out.putShort((short) nodes.size());
        out.putShort((short) flags(root));
        out.putFloat(dragGain(root));
        out.putFloat(dragMax(root));
        out.putInt(0);
        for (int rank : nodes) {
            out.putInt(rank);
        }
    }

    /**
     * {@return le rang, dans {@code joints}, de chaque joint qu'une animation mène, sans doublon, dans l'ordre des
     * animations ; vide avant le schéma 21, qui lit {@code drives_joint} sans l'exécuter}
     *
     * @param root la definition, déjà jugée
     */
    static List<Integer> drives(JsonObject root) {
        if (version(root) < FIRST_SCHEMA || !(root.get("animations") instanceof JsonObject animations)
                || !(root.get("joints") instanceof JsonArray joints)) {
            return List.of();
        }
        Set<Integer> ranks = new LinkedHashSet<>();
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (entry.getValue() instanceof JsonObject animation
                    && animation.get("drives_joint") instanceof JsonPrimitive name) {
                for (int rank = 0; rank < joints.size(); rank++) {
                    if (joints.get(rank) instanceof JsonObject joint && joint.get("name") instanceof JsonPrimitive own
                            && own.getAsString().equals(name.getAsString())) {
                        ranks.add(rank);
                        break;
                    }
                }
            }
        }
        return List.copyOf(ranks);
    }

    /** {@return les octets de la section {@code JOINT_DRIVES} pour {@code drives} joints} */
    static int drivesSize(int drives) {
        return DRIVES_HEADER_BYTES + drives * DRIVE_BYTES;
    }

    /** Écrit la section {@code JOINT_DRIVES}. */
    static void writeDrives(List<Integer> drives, ByteBuffer out) {
        out.putShort((short) drives.size());
        out.putShort((short) 0);
        for (int joint : drives) {
            out.putShort((short) joint);
            out.putShort((short) 0);
        }
    }

    /**
     * Juge ce que la forme du schéma ne dit pas : une traînée sans gain, un node nommé deux fois, trop de nodes, et un
     * joint mené qui n'a pas de servo en position pour recevoir la cible de l'animation (R-932).
     *
     * @param root la definition, au schéma 21 au moins
     * @param fault reçoit le chemin et la raison de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        JsonObject follow = object(object(root, "deformation"), "follow");
        if (follow != null) {
            JsonObject drag = object(follow, "drag");
            if (drag != null && drag.has("max") && number(drag, "gain", 0.0) <= 0.0) {
                fault.accept("$.deformation.follow.drag.max", "un plafond de traînée sans gain : la traînée n'augmente pas,"
                        + " donner drag.gain");
            }
            if (drag != null && drag.has("gain") && drag.has("max") && number(drag, "max", 0.0) <= 0.0) {
                fault.accept("$.deformation.follow.drag.max", "un plafond nul annule le gain : le retirer, ou le donner"
                        + " positif");
            }
            if (follow.get("nodes") instanceof JsonArray listed) {
                Set<String> seen = new HashSet<>();
                for (int i = 0; i < listed.size(); i++) {
                    if (listed.get(i) instanceof JsonPrimitive name && !seen.add(name.getAsString())) {
                        fault.accept("$.deformation.follow.nodes[" + i + "]", "le node « " + name.getAsString()
                                + " » est déjà dans la liste");
                    }
                }
            }
        }
        int count = nodes(DefinitionChecker.assetReferences(root)).size();
        if (count > MAX_NODES) {
            fault.accept("$.deformation.follow", count + " nodes suivent la tôle, au plus " + MAX_NODES);
        }
        checkDrives(root, fault);
    }

    private static void checkDrives(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("animations") instanceof JsonObject animations)) {
            return;
        }
        Map<String, JointMotors.Motor> motors = JointMotors.Table.of(root).motors();
        Set<Integer> driven = new HashSet<>();
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (!(entry.getValue() instanceof JsonObject animation)
                    || !(animation.get("drives_joint") instanceof JsonPrimitive name)) {
                continue;
            }
            String at = "$.animations." + entry.getKey() + ".drives_joint";
            JointMotors.Motor motor = motors.get(name.getAsString());
            if (motor == null || !motor.servo()) {
                fault.accept(at, "le joint « " + name.getAsString() + " » n'a pas de moteur servo en position : l'animation"
                        + " lui donne sa cible, il lui faut motor.target, max_speed et max_force (R-932)");
            } else if (!free(root, motor.joint())) {
                fault.accept(at, "le joint « " + name.getAsString() + " » n'est ni revolute ni prismatic : l'animation ne"
                        + " mène qu'une rotation ou une glissière (R-932)");
            } else if (!driven.add(motor.joint())) {
                fault.accept(at, "le joint « " + name.getAsString() + " » est déjà mené par une autre animation");
            }
        }
        if (driven.size() > MAX_DRIVES) {
            fault.accept("$.animations", driven.size() + " joints menés par une animation, au plus " + MAX_DRIVES);
        }
    }

    private static boolean free(JsonObject root, int rank) {
        return root.get("joints") instanceof JsonArray joints && joints.get(rank) instanceof JsonObject joint
                && joint.get("type") instanceof JsonPrimitive type
                && ("revolute".equals(type.getAsString()) || "prismatic".equals(type.getAsString()));
    }
}
