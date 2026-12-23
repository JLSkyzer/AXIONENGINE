package dev.axion.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;

/**
 * La poussée vectorielle des propulseurs d'une definition (ADR-213 D5, A247) : le bloc {@code gimbal} d'un propulseur dit
 * quelle entrée du véhicule braque sa poussée ({@code input}), autour de quel axe ({@code axis}, dans le repère de son
 * node, comme celui de la poussée), de quel gain ({@code gain}) et jusqu'à quel angle ({@code max_angle}, en radians).
 * C'est la tuyère d'une moto à eau ou le hors-bord d'un canot : une poussée qui tourne, sans second corps à articuler.
 * Un propulseur qui n'en déclare rien garde son axe. Logique pure, sans Forge.
 */
public final class Gimbals {

    /** Les entrées, dans l'ordre de leur code natif à partir de 1 : 0 est « aucune ». */
    public static final List<String> INPUTS = List.of("none", "steer", "yaw", "pitch", "roll");

    /** Le plus grand angle de braquage, en radians. */
    public static final double MAX_ANGLE = Math.PI / 2;

    private Gimbals() {}

    /**
     * La poussée vectorielle d'un propulseur, telle qu'elle part au natif ({@code GimbalEntry}).
     *
     * @param thruster le rang du propulseur dans {@code propulsion.thrusters}
     * @param input 1 la direction, 2 le lacet, 3 le tangage, 4 le roulis
     * @param axis l'axe de rotation de la poussée, dans le repère du corps qui porte le propulseur, non normé
     * @param gain le gain signé de l'entrée, dans [−1 ; 1]
     * @param maxAngle l'angle à pleine entrée, en radians
     */
    public record Gimbal(int thruster, int input, float[] axis, float gain, float maxAngle) {

        /** Copie l'axe. */
        public Gimbal {
            axis = axis.clone();
        }
    }

    /**
     * {@return la poussée vectorielle de chaque propulseur qui en déclare une, dans l'ordre de la definition} Vide sans
     * propulseur orientable. L'axe de chacune est tourné du repère de son node à celui de son corps ; sans corps pour
     * le node (nodes pas encore résolus), la liste est vide.
     *
     * @param root la definition, déjà jugée
     * @param mounts le node de chaque propulseur dans son corps ({@link Propellers#mounts}), vide si inconnu
     */
    public static List<Gimbal> of(JsonObject root, List<Loads.Mount> mounts) {
        List<JsonObject> thrusters = Thrusters.declared(root);
        List<Gimbal> out = new ArrayList<>();
        for (int rank = 0; rank < thrusters.size(); rank++) {
            if (!(thrusters.get(rank).get("gimbal") instanceof JsonObject declared)) {
                continue;
            }
            Loads.Mount mount = rank < mounts.size() ? mounts.get(rank) : null;
            if (mount == null) {
                continue;
            }
            int input = declared.get("input") instanceof JsonPrimitive name ? INPUTS.indexOf(name.getAsString()) : 0;
            float[] axis = vector(declared.get("axis"), new float[] {0f, 1f, 0f});
            float[] inBody = Loads.rotate(mount.rotation(), axis[0], axis[1], axis[2]);
            float gain = declared.get("gain") instanceof JsonPrimitive value ? value.getAsFloat() : 1f;
            float maxAngle = declared.get("max_angle") instanceof JsonPrimitive value ? value.getAsFloat() : 0f;
            out.add(new Gimbal(rank, Math.max(0, input), inBody, gain, maxAngle));
        }
        return List.copyOf(out);
    }

    /** {@return les poussées vectorielles à plat, sept nombres chacune, pour juger d'un changement} */
    public static float[] flatten(List<Gimbal> gimbals) {
        float[] flat = new float[gimbals.size() * 7];
        int at = 0;
        for (Gimbal gimbal : gimbals) {
            flat[at++] = gimbal.thruster();
            flat[at++] = gimbal.input();
            flat[at++] = gimbal.axis()[0];
            flat[at++] = gimbal.axis()[1];
            flat[at++] = gimbal.axis()[2];
            flat[at++] = gimbal.gain();
            flat[at++] = gimbal.maxAngle();
        }
        return flat;
    }

    private static float[] vector(JsonElement element, float[] fallback) {
        if (element == null || !element.isJsonArray() || element.getAsJsonArray().size() != 3) {
            return fallback;
        }
        var array = element.getAsJsonArray();
        return new float[] {array.get(0).getAsFloat(), array.get(1).getAsFloat(), array.get(2).getAsFloat()};
    }
}
