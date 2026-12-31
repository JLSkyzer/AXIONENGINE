package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Les os que pilote le champ de déformation (R-1260) : {@code deformation.extras.bones[]}, au schéma {@link #FIRST_SCHEMA}. Chacun
 * est une piste procédurale de rotation, écrite en moins de mots : l'angle vaut la statistique du champ fois {@code scale} (radians
 * par mètre, ou par unité de déformation), tenu entre {@code -max_angle} et {@code max_angle}. Une piste que la definition déclare
 * déjà sur le même os et le même axe prime.
 *
 * <p>Logique pure.
 */
public final class DeformBones {

    /** Le premier schéma qui les exécute ; un plus ancien les lit sans les juger. */
    public static final int FIRST_SCHEMA = DefinitionRegistry.SCHEMA_TWENTY_TWO;

    /** Os au plus. */
    public static final int MAX = 64;

    private DeformBones() {}

    /**
     * Juge la source et l'unicité de chaque os.
     *
     * @param root la definition, dont le schéma a jugé la forme
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        Set<String> seen = new HashSet<>();
        List<JsonObject> bones = declared(root);
        for (int rank = 0; rank < bones.size(); rank++) {
            JsonObject bone = bones.get(rank);
            String path = "$.deformation.extras.bones[" + rank + "]";
            String problem = DeformMorphTargets.sourceProblem(text(bone, "driven_by"));
            if (problem != null) {
                fault.accept(path + ".driven_by", problem);
            }
            if (!seen.add(text(bone, "bone") + "/" + text(bone, "axis"))) {
                fault.accept(path + ".bone", "l'os « " + text(bone, "bone") + " » est déjà piloté autour de cet axe");
            }
        }
    }

    /**
     * {@return les pistes procédurales que ces os font naître, dans leur ordre ; vide avant le schéma {@value #FIRST_SCHEMA}}
     *
     * @param root la definition
     * @param declared les pistes {@code procedural} de la definition
     */
    public static List<JsonObject> implicitPistes(JsonObject root, List<JsonObject> declared) {
        if (!PartVariants.executed(root)) {
            return List.of();
        }
        Set<String> taken = new HashSet<>();
        for (JsonObject piste : declared) {
            String node = text(piste, "bone") != null ? text(piste, "bone") : text(piste, "node");
            taken.add(node + "/" + text(piste, "channel") + "/" + text(piste, "axis"));
        }
        List<JsonObject> pistes = new ArrayList<>();
        for (JsonObject bone : declared(root)) {
            if (!taken.add(text(bone, "bone") + "/rotation/" + text(bone, "axis"))) {
                continue;
            }
            JsonObject piste = new JsonObject();
            piste.add("bone", bone.get("bone"));
            piste.addProperty("channel", "rotation");
            piste.add("axis", bone.get("axis"));
            piste.add("source", bone.get("driven_by"));
            if (bone.has("scale")) {
                piste.add("scale", bone.get("scale"));
            }
            if (bone.get("max_angle") instanceof JsonPrimitive angle) {
                JsonArray clamp = new JsonArray();
                clamp.add(-angle.getAsDouble());
                clamp.add(angle.getAsDouble());
                piste.add("clamp", clamp);
            }
            pistes.add(piste);
        }
        return pistes;
    }

    /** {@return vrai si la definition déclare au moins un os} */
    static boolean any(JsonObject root) {
        return !declared(root).isEmpty();
    }

    private static List<JsonObject> declared(JsonObject root) {
        List<JsonObject> bones = new ArrayList<>();
        if (root.get("deformation") instanceof JsonObject deformation
                && deformation.get("extras") instanceof JsonObject extras && extras.get("bones") instanceof JsonArray listed) {
            for (JsonElement element : listed) {
                if (element instanceof JsonObject bone) {
                    bones.add(bone);
                }
            }
        }
        return bones;
    }

    private static String text(JsonObject object, String key) {
        return object.get(key) instanceof JsonPrimitive value && value.isString() ? value.getAsString() : null;
    }
}
