package dev.axion.definition;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;

/**
 * Les propulseurs d'une definition (ADR-204 D2) : leurs noms, dans l'ordre où le natif les range, leur poussée de fiche
 * et la source qui commande chacun. Logique pure, sans Forge.
 */
public final class Thrusters {

    private Thrusters() {}

    /**
     * {@return le bloc de chaque propulseur, dans son ordre ; vide sans} Ce que l'overlay {@code forces} lit : node, axe
     * et nom (ADR-204 D10).
     *
     * @param root la definition
     */
    public static List<JsonObject> declared(JsonObject root) {
        return VehicleSpec.thrusters(root);
    }

    /**
     * {@return le nom de chaque propulseur, dans son ordre ; vide sans}
     *
     * @param root la definition
     */
    public static List<String> names(JsonObject root) {
        List<String> names = new ArrayList<>();
        for (JsonObject thruster : VehicleSpec.thrusters(root)) {
            names.add(thruster.get("name") instanceof JsonPrimitive name ? name.getAsString() : "");
        }
        return names;
    }

    /**
     * {@return la poussée de fiche de chaque propulseur, en newtons, dans son ordre}
     *
     * @param root la definition
     */
    public static double[] maxThrusts(JsonObject root) {
        List<JsonObject> thrusters = VehicleSpec.thrusters(root);
        double[] values = new double[thrusters.size()];
        for (int rank = 0; rank < values.length; rank++) {
            JsonObject thruster = thrusters.get(rank);
            values[rank] = thruster.get("max_thrust") != null ? thruster.get("max_thrust").getAsDouble() : 0.0;
        }
        return values;
    }

    /**
     * {@return pour chaque propulseur, vrai s'il est direct : son niveau est un état, que la sauvegarde garde (ADR-204
     * D8) ; celui d'un propulseur mené par l'arbre suit le moteur}
     *
     * @param root la definition
     */
    public static boolean[] direct(JsonObject root) {
        List<JsonObject> thrusters = VehicleSpec.thrusters(root);
        boolean[] direct = new boolean[thrusters.size()];
        for (int rank = 0; rank < direct.length; rank++) {
            direct[rank] = !"shaft".equals(thrusters.get(rank).get("drive") instanceof JsonPrimitive drive
                    ? drive.getAsString() : null);
        }
        return direct;
    }

    /**
     * {@return les rangs des propulseurs que l'arbre mène : les seuls dont le régime se lit (A412)}
     *
     * @param root la definition
     */
    public static java.util.Set<Integer> shafted(JsonObject root) {
        java.util.Set<Integer> ranks = new java.util.HashSet<>();
        boolean[] direct = direct(root);
        for (int rank = 0; rank < direct.length; rank++) {
            if (!direct[rank]) {
                ranks.add(rank);
            }
        }
        return ranks;
    }

    /**
     * {@return la part de poussée inverse de chaque propulseur, dans [0, 1], dans son ordre}
     *
     * @param root la definition
     */
    public static double[] reverses(JsonObject root) {
        List<JsonObject> thrusters = VehicleSpec.thrusters(root);
        double[] values = new double[thrusters.size()];
        for (int rank = 0; rank < values.length; rank++) {
            JsonObject thruster = thrusters.get(rank);
            values[rank] = thruster.get("reverse") != null ? thruster.get("reverse").getAsDouble() : 0.0;
        }
        return values;
    }

    /**
     * {@return pour chaque propulseur, la source qui le commande, {@code null} sans : le natif le mène alors par l'entrée
     * du conducteur (ADR-204 D2)}
     *
     * @param root la definition
     */
    public static List<String> commands(JsonObject root) {
        List<String> commands = new ArrayList<>();
        for (JsonObject thruster : VehicleSpec.thrusters(root)) {
            commands.add(thruster.get("command") instanceof JsonPrimitive source ? source.getAsString() : null);
        }
        return commands;
    }

    /**
     * {@return vrai si la definition est un véhicule : {@code kind} au schéma 12, au moins une roue avant (ADR-204 D1)}
     *
     * @param root la definition
     */
    public static boolean vehicle(JsonObject root) {
        return VehicleSpec.declared(root);
    }
}
