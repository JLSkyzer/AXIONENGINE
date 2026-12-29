package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * L'état de départ qu'une definition déclare (schéma 20, ADR-241 D9, CAP-129) : la santé de certaines parts, et des impacts
 * qu'elle a déjà reçus. Une épave naît abîmée et montre son champ de déformation dès la première page, sans qu'un mod
 * rejoue ses dégâts à chaque apparition.
 *
 * <p>Il se donne <strong>une seule fois</strong>, à la naissance d'une assembly posée, jamais à sa relecture : une sauvegarde
 * porte déjà l'état qu'il a produit. Ses impacts sont ceux de l'API, bornés comme n'importe quel impact : le natif les
 * répartit aux parts, au champ de déformation et à l'usure (C-35).
 */
public final class InitialState {

    /** Impacts de départ qu'une definition déclare, au plus. */
    public static final int MAX_IMPACTS = 64;

    /** La plus grande énergie d'un impact de départ, en joules. */
    public static final double MAX_ENERGY = 1.0e9;

    private InitialState() {}

    /**
     * Un impact de départ.
     *
     * @param point le point d'impact, dans le repère de l'assembly, en mètres
     * @param normal la direction de la surface frappée, dans le même repère, non nulle
     * @param energy l'énergie encaissée, en joules
     */
    public record Impact(double[] point, float[] normal, float energy) {}

    /**
     * Ce qu'une definition déclare pour la naissance de ses assemblies.
     *
     * @param health la fraction de santé de départ de chaque part nommée, dans {@code [0, 1]}
     * @param impacts les impacts de départ, dans l'ordre où ils se donnent
     */
    public record Declared(Map<String, Float> health, List<Impact> impacts) {

        /** {@return vrai si la definition ne déclare rien} */
        public boolean empty() {
            return health.isEmpty() && impacts.isEmpty();
        }
    }

    /**
     * {@return ce que la definition déclare, vide sans {@code initial_state}}
     *
     * @param root la definition
     */
    public static Declared of(JsonObject root) {
        Map<String, Float> health = new LinkedHashMap<>();
        List<Impact> impacts = new ArrayList<>();
        if (root.get("initial_state") instanceof JsonObject declared) {
            if (declared.get("parts") instanceof JsonObject parts) {
                for (Map.Entry<String, JsonElement> part : parts.entrySet()) {
                    if (part.getValue() instanceof JsonPrimitive fraction && fraction.isNumber()) {
                        health.put(part.getKey(), fraction.getAsFloat());
                    }
                }
            }
            if (declared.get("impacts") instanceof JsonArray list) {
                for (JsonElement element : list) {
                    if (element instanceof JsonObject impact && vector(impact.get("point")) != null
                            && vector(impact.get("normal")) != null && impact.get("energy") instanceof JsonPrimitive energy
                            && energy.isNumber()) {
                        double[] point = vector(impact.get("point"));
                        double[] normal = vector(impact.get("normal"));
                        double length = Math.sqrt(normal[0] * normal[0] + normal[1] * normal[1] + normal[2] * normal[2]);
                        if (length > 0.0) {
                            impacts.add(new Impact(point, new float[] {(float) (normal[0] / length),
                                    (float) (normal[1] / length), (float) (normal[2] / length)}, energy.getAsFloat()));
                        }
                    }
                }
            }
        }
        return new Declared(Map.copyOf(health), List.copyOf(impacts));
    }

    private static double[] vector(JsonElement element) {
        if (!(element instanceof JsonArray array) || array.size() != 3) {
            return null;
        }
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            if (!(array.get(i) instanceof JsonPrimitive number) || !number.isNumber()
                    || !Double.isFinite(number.getAsDouble())) {
                return null;
            }
            out[i] = number.getAsDouble();
        }
        return out;
    }

    /**
     * Juge ce que la forme ne dit pas : une part qui n'a pas de santé n'a pas d'état de départ, une normale n'est pas nulle.
     *
     * @param root la definition
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("initial_state") instanceof JsonObject declared)) {
            return;
        }
        Map<String, Float> healths = new LinkedHashMap<>();
        if (root.get("parts") instanceof JsonArray parts) {
            for (JsonElement element : parts) {
                if (element instanceof JsonObject part && part.get("name") instanceof JsonPrimitive name) {
                    healths.put(name.getAsString(), Damage.health(part));
                }
            }
        }
        if (declared.get("parts") instanceof JsonObject started) {
            for (String name : started.keySet()) {
                if (healths.containsKey(name) && healths.get(name) <= 0f) {
                    fault.accept("$.initial_state.parts." + name,
                            "la part « " + name + " » n'a pas de santé (« health » de la part) : elle n'a pas d'état de départ");
                }
            }
        }
        if (declared.get("impacts") instanceof JsonArray list) {
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) instanceof JsonObject impact) {
                    double[] normal = vector(impact.get("normal"));
                    if (normal != null && normal[0] == 0.0 && normal[1] == 0.0 && normal[2] == 0.0) {
                        fault.accept("$.initial_state.impacts[" + i + "].normal", "la normale n'est pas nulle");
                    }
                }
            }
        }
    }
}
