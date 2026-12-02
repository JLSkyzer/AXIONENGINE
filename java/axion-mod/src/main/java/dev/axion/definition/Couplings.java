package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Les couplages entre joints (ADR-188 D1, D4, schéma 9) : ce que JSON Schema n'exprime pas, jugé avec le couplage entier.
 * Le schéma a déjà jugé les formes, les noms — chaque joint nommé est déclaré, les deux sont distincts — et le nombre de
 * couplages.
 *
 * <ul>
 *   <li>Un {@code gear} lie deux rotations : deux joints {@code revolute}.</li>
 *   <li>Un {@code rack} lie une rotation puis une translation : un {@code revolute}, puis un {@code prismatic}.</li>
 *   <li>Le rapport est fini, et de {@value #RATIO_MIN} à {@value #RATIO_MAX} en valeur absolue ; son signe dit le
 *       sens.</li>
 * </ul>
 *
 * <p>Logique pure, sans Forge.
 */
final class Couplings {

    /** ADR-188 D2 : les couplages d'une assembly, au plus. */
    static final int MAX = 16;

    /** Le plus petit rapport, en valeur absolue (celui du natif, {@code COUPLING_RATIO_MIN}). */
    static final double RATIO_MIN = 1.0e-3;

    /** Le plus grand rapport, en valeur absolue ({@code COUPLING_RATIO_MAX}). */
    static final double RATIO_MAX = 1.0e3;

    /** Le type d'un couplage dans {@code DEFN} ({@code coupling_kind}). */
    static final Map<String, Integer> KIND = Map.of("gear", 0, "rack", 1);

    private Couplings() {}

    /**
     * Ajoute à la table des paramètres le rapport de chaque couplage d'une definition (ADR-188 D5) : {@code
     * coupling.<nom>.ratio}, sa valeur absolue, dans les bornes du natif ; le signe est celui de la fiche et ne se règle
     * pas. L'ordre est celui de {@code couplings}, que le natif suit par rang.
     *
     * @param root la definition acceptée
     * @param found la table en cours
     */
    static void parameters(JsonObject root, List<Tuning.Parameter> found) {
        if (!(root.get("couplings") instanceof JsonArray couplings)) {
            return;
        }
        for (JsonElement element : couplings) {
            if (element instanceof JsonObject coupling && coupling.get("name") instanceof JsonPrimitive name
                    && coupling.get("ratio") instanceof JsonPrimitive ratio) {
                found.add(new Tuning.Parameter(dev.axion.api.assembly.Parameters.couplingRatio(name.getAsString()), "",
                        Math.abs(ratio.getAsDouble()),
                        new dev.axion.api.assembly.Parameters.Range(RATIO_MIN, true, RATIO_MAX, true),
                        Tuning.unbounded()));
            }
        }
    }

    /**
     * Juge les couplages d'une definition de schéma 9.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("couplings") instanceof JsonArray couplings)) {
            return;
        }
        Map<String, String> types = jointTypes(root);
        for (int i = 0; i < couplings.size(); i++) {
            if (!(couplings.get(i) instanceof JsonObject coupling)) {
                continue;
            }
            String path = "$.couplings[" + i + "]";
            String type = string(coupling, "type");
            if (coupling.get("joints") instanceof JsonArray joints && joints.size() == 2
                    && joints.get(0).getAsString().equals(joints.get(1).getAsString())) {
                fault.accept(path + ".joints[1]", "un couplage lie deux joints distincts : « "
                        + joints.get(0).getAsString() + " » deux fois");
                continue;
            }
            if (coupling.get("joints") instanceof JsonArray joints && joints.size() == 2 && type != null) {
                String first = types.get(joints.get(0).getAsString());
                String second = types.get(joints.get(1).getAsString());
                String expected = type.equals("gear") ? "revolute" : "prismatic";
                if (!"revolute".equals(first)) {
                    fault.accept(path + ".joints[0]", "un " + type + " lie d'abord une rotation : un joint revolute");
                } else if (!expected.equals(second)) {
                    fault.accept(path + ".joints[1]", type.equals("gear")
                            ? "un gear lie deux rotations : un joint revolute"
                            : "un rack lie une rotation puis une translation : un joint prismatic");
                }
            }
            if (coupling.get("ratio") instanceof JsonPrimitive ratio && ratio.isNumber()) {
                double value = ratio.getAsDouble();
                double magnitude = Math.abs(value);
                if (!Double.isFinite(value) || magnitude < RATIO_MIN || magnitude > RATIO_MAX) {
                    fault.accept(path + ".ratio", "de " + RATIO_MIN + " à " + RATIO_MAX + " en valeur absolue : "
                            + value);
                }
            }
        }
    }

    /**
     * {@return le rang, dans {@code joints}, de chaque joint par son nom ; vide sans joint}
     *
     * @param root la definition
     */
    static Map<String, Integer> jointRanks(JsonObject root) {
        Map<String, Integer> ranks = new HashMap<>();
        if (root.get("joints") instanceof JsonArray joints) {
            for (int i = 0; i < joints.size(); i++) {
                if (joints.get(i) instanceof JsonObject joint && string(joint, "name") != null) {
                    ranks.put(string(joint, "name"), i);
                }
            }
        }
        return ranks;
    }

    private static Map<String, String> jointTypes(JsonObject root) {
        Map<String, String> types = new HashMap<>();
        if (root.get("joints") instanceof JsonArray joints) {
            for (JsonElement element : joints) {
                if (element instanceof JsonObject joint && string(joint, "name") != null) {
                    types.put(string(joint, "name"), string(joint, "type"));
                }
            }
        }
        return types;
    }

    /**
     * {@return les couplages déclarés, dans l'ordre du document : type, rang des deux joints, rapport}
     *
     * @param root la definition acceptée
     */
    static List<double[]> of(JsonObject root) {
        java.util.ArrayList<double[]> found = new java.util.ArrayList<>();
        if (!(root.get("couplings") instanceof JsonArray couplings)) {
            return found;
        }
        Map<String, Integer> ranks = jointRanks(root);
        for (JsonElement element : couplings) {
            JsonObject coupling = element.getAsJsonObject();
            JsonArray joints = coupling.getAsJsonArray("joints");
            found.add(new double[] {
                KIND.get(string(coupling, "type")),
                ranks.get(joints.get(0).getAsString()),
                ranks.get(joints.get(1).getAsString()),
                coupling.get("ratio").getAsDouble()});
        }
        return found;
    }

    private static String string(JsonObject object, String key) {
        return object.get(key) instanceof JsonPrimitive primitive && primitive.isString()
                ? primitive.getAsString()
                : null;
    }
}
