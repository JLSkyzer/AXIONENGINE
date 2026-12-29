package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.render.DeformMorphs;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Les morph targets que pilote le champ de déformation (R-1261, ADR-239 D8, ADR-246) : le format de données qui les déclare,
 * ouvert au schéma 22.
 *
 * <pre>{@code
 * "deformation": { "extras": { "morphs": [
 *   { "target": "dent_hood", "driven_by": "region.hood.max_strain", "map": [[0, 0], [0.02, 1]] }
 * ] } }
 * }</pre>
 *
 * <p>{@code target} nomme la cible, une fois par definition ; {@code driven_by} est une statistique du champ que le rendu
 * calcule : {@code region.<nom>.<mean_disp|max_disp|max_strain|version>} ou {@code deform.<part>.<mean_disp|max_disp|
 * max_strain>} — la source {@code energy} n'existe pas côté client (A402) et se refuse nommée ; {@code map} est la courbe du
 * poids de la cible, de deux points au moins, aux abscisses strictement croissantes, que le rendu tient entre 0 et 1.
 *
 * <p>Le nombre de cibles que le rendu charge est plafonné, plus bas, par {@code render.max_morph_targets_per_asset} : les
 * premières déclarées sont gardées (R-1261). Ici, la limite est celle de ce que la definition peut déclarer. Les schémas
 * d'avant le 22 lisent {@code morphs} sans le juger, comme avant. Logique pure.
 */
public final class DeformMorphTargets {

    /** Cibles qu'une definition déclare, au plus. */
    public static final int MAX = 64;

    /** Points de la courbe d'une cible, au plus. */
    public static final int MAX_POINTS = 64;

    /** Octets du nom d'une cible, au plus : la limite des noms de la definition (ADR-109, point 7). */
    public static final int MAX_NAME_BYTES = 64;

    /** Statistiques de région que les cibles lisent : celles que le rendu calcule, sans {@code energy}. */
    private static final Set<String> REGION_FIELDS = Set.of("mean_disp", "max_disp", "max_strain", "version");

    /** Statistiques de part que les cibles lisent. */
    private static final Set<String> PART_FIELDS = Set.of("mean_disp", "max_disp", "max_strain");

    private DeformMorphTargets() {}

    private static JsonArray declared(JsonObject root) {
        if (root.get("deformation") instanceof JsonObject deformation
                && deformation.get("extras") instanceof JsonObject extras
                && extras.get("morphs") instanceof JsonArray morphs) {
            return morphs;
        }
        return new JsonArray();
    }

    /**
     * Juge les morph targets d'une definition du schéma 22 ou plus.
     *
     * @param root la definition, dont le schéma a jugé la forme
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        JsonArray morphs = declared(root);
        Set<String> seen = new HashSet<>();
        for (int rank = 0; rank < morphs.size(); rank++) {
            if (!(morphs.get(rank) instanceof JsonObject morph)) {
                continue;
            }
            String path = "$.deformation.extras.morphs[" + rank + "]";
            if (morph.get("target") instanceof JsonPrimitive target && target.isString()) {
                String name = target.getAsString();
                if (name.isEmpty() || name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_NAME_BYTES) {
                    fault.accept(path + ".target", "un nom de 1 à " + MAX_NAME_BYTES + " octets");
                } else if (!seen.add(name)) {
                    fault.accept(path + ".target", "« " + name + " » est déjà une cible : un nom une fois");
                }
            }
            if (morph.get("driven_by") instanceof JsonPrimitive source && source.isString()) {
                String problem = sourceProblem(source.getAsString());
                if (problem != null) {
                    fault.accept(path + ".driven_by", problem);
                }
            }
            if (morph.get("map") instanceof JsonArray map) {
                mapProblems(map, path + ".map", fault);
            } else if (!morph.has("map")) {
                fault.accept(path + ".map", "la courbe du poids est obligatoire : de 2 points au moins");
            }
        }
    }

    /** {@return ce qui ne va pas dans la source d'une cible, ou {@code null}} */
    static String sourceProblem(String source) {
        String[] parts = source.split("\\.", -1);
        if (parts.length == 3 && (parts[0].equals("region") || parts[0].equals("deform"))) {
            boolean region = parts[0].equals("region");
            if ((region ? REGION_FIELDS : PART_FIELDS).contains(parts[2])) {
                return null;
            }
            if (region && parts[2].equals("energy")) {
                return "la statistique « energy » n'existe pas côté client : une cible lit mean_disp, max_disp, max_strain"
                        + " ou version";
            }
            return "« " + parts[2] + " » n'est pas une statistique du champ : "
                    + (region ? "mean_disp, max_disp, max_strain ou version" : "mean_disp, max_disp ou max_strain");
        }
        return "une cible lit une statistique du champ : region.<nom>.<statistique> ou deform.<part>.<statistique>";
    }

    private static void mapProblems(JsonArray map, String path, BiConsumer<String, String> fault) {
        double previous = Double.NEGATIVE_INFINITY;
        for (int point = 0; point < map.size(); point++) {
            if (!(map.get(point) instanceof JsonArray pair) || pair.size() != 2) {
                continue;
            }
            double x = number(pair.get(0));
            double y = number(pair.get(1));
            if (!Double.isFinite(x) || !Double.isFinite(y)) {
                fault.accept(path + "[" + point + "]", "des nombres finis");
                return;
            }
            if (!(x > previous)) {
                fault.accept(path + "[" + point + "]", "les abscisses de la courbe croissent strictement : " + x
                        + " ne suit pas " + previous);
                return;
            }
            previous = x;
        }
    }

    private static double number(JsonElement element) {
        return element instanceof JsonPrimitive primitive && primitive.isNumber() ? primitive.getAsDouble() : Double.NaN;
    }

    /**
     * Les cibles qu'une definition déclare, dans l'ordre du document, prêtes pour {@link DeformMorphs#select}.
     *
     * @param root une definition acceptée
     * @return les cibles, ou rien si elle n'en déclare aucune ou n'est pas du schéma 22
     */
    public static List<DeformMorphs.Declared> of(JsonObject root) {
        if (!(root.get("schema") instanceof JsonPrimitive schema) || !schema.isNumber()
                || schema.getAsInt() < DefinitionRegistry.SCHEMA_TWENTY_TWO) {
            return List.of();
        }
        List<DeformMorphs.Declared> out = new ArrayList<>();
        for (JsonElement element : declared(root)) {
            if (!(element instanceof JsonObject morph)
                    || !(morph.get("target") instanceof JsonPrimitive target)
                    || !(morph.get("driven_by") instanceof JsonPrimitive source)
                    || !(morph.get("map") instanceof JsonArray map)) {
                continue;
            }
            double[] xs = new double[map.size()];
            double[] ys = new double[map.size()];
            for (int point = 0; point < xs.length; point++) {
                JsonArray pair = map.get(point).getAsJsonArray();
                xs[point] = pair.get(0).getAsDouble();
                ys[point] = pair.get(1).getAsDouble();
            }
            out.add(new DeformMorphs.Declared(target.getAsString(), source.getAsString(), xs, ys));
        }
        return List.copyOf(out);
    }
}
