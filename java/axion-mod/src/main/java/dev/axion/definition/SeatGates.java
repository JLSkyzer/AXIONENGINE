package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * La condition de sortie d'un siège (CAP-118, ADR-222 D2) : {@code seats[].exit_when}, une variable de l'assembly et
 * l'intervalle où elle laisse descendre. Un train dont les portes sont fermées ne laisse pas descendre le voyageur
 * assis ; il le dit. Logique pure, sans Forge.
 *
 * <p>Seule une descente voulue se juge, comme celle des mods (R-712) : une éjection, la mort, une téléportation ou un
 * siège détruit ne se refusent jamais, un passager n'est jamais enfermé.
 */
public final class SeatGates {

    /** Le texte dit au joueur quand la définition n'en donne pas : une clé de langue. */
    public static final String DEFAULT_MESSAGE = "axion.seat.exit_blocked";

    private SeatGates() {}

    /**
     * Une condition de sortie.
     *
     * @param variable la variable de l'assembly qu'elle lit
     * @param min la plus petite valeur qui laisse descendre, {@code -∞} sans borne
     * @param max la plus grande valeur qui laisse descendre, {@code +∞} sans borne
     * @param message la clé de langue du refus
     */
    public record Gate(String variable, double min, double max, String message) {

        /**
         * {@return vrai si la variable, à cette valeur, laisse descendre}
         *
         * @param value la valeur de la variable
         */
        public boolean opens(double value) {
            return value >= min && value <= max;
        }
    }

    /**
     * {@return la condition de chaque siège, dans l'ordre de {@code seats} ; {@code null} pour un siège sans condition}
     *
     * @param root la definition, déjà jugée
     */
    public static List<Gate> gates(JsonObject root) {
        List<Gate> gates = new ArrayList<>();
        if (!(root.get("seats") instanceof JsonArray seats)) {
            return gates;
        }
        for (JsonElement declared : seats) {
            Gate gate = null;
            if (declared instanceof JsonObject seat && seat.get("exit_when") instanceof JsonObject when
                    && when.get("variable") instanceof JsonPrimitive variable) {
                gate = new Gate(variable.getAsString(), bound(when, "min", Double.NEGATIVE_INFINITY),
                        bound(when, "max", Double.POSITIVE_INFINITY),
                        when.get("message") instanceof JsonPrimitive text ? text.getAsString() : DEFAULT_MESSAGE);
            }
            gates.add(gate);
        }
        return gates;
    }

    private static double bound(JsonObject when, String key, double absent) {
        return when.get(key) instanceof JsonPrimitive number && number.isNumber() ? number.getAsDouble() : absent;
    }

    /**
     * Juge les conditions de sortie d'une definition : une borne au moins, des bornes qui laissent une valeur, une
     * variable de l'assembly entière.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("seats") instanceof JsonArray seats)) {
            return;
        }
        Variables variables = Variables.of(root);
        for (int i = 0; i < seats.size(); i++) {
            if (!(seats.get(i) instanceof JsonObject seat) || !(seat.get("exit_when") instanceof JsonObject when)) {
                continue;
            }
            String path = "$.seats[" + i + "].exit_when";
            double min = bound(when, "min", Double.NEGATIVE_INFINITY);
            double max = bound(when, "max", Double.POSITIVE_INFINITY);
            if (min == Double.NEGATIVE_INFINITY && max == Double.POSITIVE_INFINITY) {
                fault.accept(path, "une condition de sortie borne la variable : « min », « max », ou les deux");
            } else if (min > max) {
                fault.accept(path, "« min » (" + min + ") dépasse « max » (" + max + ") : aucune valeur ne laisse descendre");
            }
            int rank = when.get("variable") instanceof JsonPrimitive name ? variables.indexOf(name.getAsString()) : -1;
            if (rank >= 0 && variables.get(rank).perSeat()) {
                fault.accept(path + ".variable",
                        "la condition de sortie lit une variable de l'assembly, pas une variable par siège");
            }
        }
    }
}
