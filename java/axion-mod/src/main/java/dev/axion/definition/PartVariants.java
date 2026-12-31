package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Ce qu'une part montre et heurte à chaque étape de dommage : les nodes de {@code parts[].meshes} (R-1232, que le rendu choisit
 * dans {@code dev.axion.render.StageMeshes}) et les colliders de {@code parts[].collider_variants} (R-1275, la section
 * {@code VARIANTS} du {@code DEFN} 17). Les deux nomment des <b>nodes</b> de l'asset, au schéma {@link #FIRST_SCHEMA} : un schéma
 * plus ancien, qui parlait de meshes et de colliders que l'asset compilé ne nomme pas, les lit sans les exécuter, et le dit.
 *
 * <p>Logique pure.
 */
public final class PartVariants {

    /** Le premier schéma qui exécute {@code meshes} et {@code collider_variants}. */
    public static final int FIRST_SCHEMA = DefinitionRegistry.SCHEMA_TWENTY_TWO;

    /** Les étapes auxquelles une part peut changer de collider : intacte, elle porte le sien ; détachée, elle n'est plus là. */
    static final Set<String> COLLIDER_STAGES = java.util.Collections.unmodifiableSet(
            new java.util.LinkedHashSet<>(List.of("SCRATCHED", "DAMAGED", "HEAVY", "DESTROYED")));

    /** Octets de l'en-tête de la section {@code VARIANTS}. */
    static final int HEADER_BYTES = 4;

    /** Octets d'un collider de rechange. */
    static final int ENTRY_BYTES = 8;

    private PartVariants() {}

    /**
     * Un collider de rechange, tel que la section {@code VARIANTS} l'écrit.
     *
     * @param reference le rang de la référence du node qui le porte
     * @param part le rang de la part dans le {@code DEFN}
     * @param stage l'étape à partir de laquelle il sert, au rang de {@link Damage#STAGES}
     */
    record Spare(int reference, int part, int stage) {}

    /**
     * {@return vrai si cette definition exécute {@code meshes} et {@code collider_variants}}
     *
     * @param root la definition
     */
    public static boolean executed(JsonObject root) {
        return root.get("schema") instanceof JsonPrimitive schema && schema.isNumber() && schema.getAsInt() >= FIRST_SCHEMA;
    }

    /**
     * {@return les colliders de rechange d'une part, par étape croissante}
     *
     * @param root la definition
     * @param index la place de la part dans {@code parts}
     * @param rank son rang dans le {@code DEFN}
     * @param byPath le rang de chaque référence, par son chemin
     */
    static List<Spare> of(JsonObject root, int index, int rank, Map<String, Integer> byPath) {
        if (!executed(root)) {
            return List.of();
        }
        List<Spare> spares = new ArrayList<>();
        String path = "$.parts[" + index + "].collider_variants";
        for (String stage : COLLIDER_STAGES) {
            Integer reference = byPath.get(StrictJson.member(path, stage));
            if (reference != null) {
                spares.add(new Spare(reference, rank, Damage.STAGES.indexOf(stage)));
            }
        }
        return spares;
    }

    /**
     * {@return les parts qui ont un collider de rechange, par leur rang dans le {@code DEFN}}
     *
     * @param root la definition, acceptée
     */
    public static int[] parts(JsonObject root) {
        List<Integer> ranks = new ArrayList<>();
        int[] rank = {0};
        each(root, (path, part) -> {
            if (part.get("root_node") != null) {
                if (executed(root) && declares(part, "collider_variants")) {
                    ranks.add(rank[0]);
                }
                rank[0]++;
            }
        });
        return ranks.stream().mapToInt(Integer::intValue).toArray();
    }

    /** {@return les octets de la section pour {@code spares} colliders} */
    static int size(int spares) {
        return HEADER_BYTES + spares * ENTRY_BYTES;
    }

    /** Écrit la section {@code VARIANTS}. */
    static void write(List<Spare> spares, ByteBuffer out) {
        out.putShort((short) spares.size());
        out.putShort((short) 0);
        for (Spare spare : spares) {
            out.putInt(spare.reference());
            out.putShort((short) spare.part());
            out.put((byte) spare.stage());
            out.put((byte) 0);
        }
    }

    /**
     * Juge ce que la forme ne dit pas : une part sans {@code root_node} n'a ni collider ni étape, rien ne peut la remplacer.
     *
     * @param root la definition, au schéma {@link #FIRST_SCHEMA} au moins
     * @param fault reçoit le chemin et la raison de chaque refus
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        each(root, (path, part) -> {
            for (String key : List.of("meshes", "collider_variants")) {
                if (declares(part, key) && part.get("root_node") == null) {
                    fault.accept(path + "." + key, "la part n'a pas de root_node : elle n'a ni étape ni collider, rien ne la"
                            + " remplacerait");
                }
            }
        });
    }

    /**
     * Dit ce qui se charge et ne fera rien : une clé qu'un schéma plus ancien lit sans l'exécuter, ou l'étape d'une part sans santé.
     *
     * @param root la definition, acceptée
     * @param warning reçoit le chemin et la raison de chaque avertissement
     */
    static void warn(JsonObject root, BiConsumer<String, String> warning) {
        each(root, (path, part) -> {
            boolean waits = false;
            for (String key : List.of("meshes", "collider_variants")) {
                if (declares(part, key)) {
                    if (!executed(root)) {
                        warning.accept(path + "." + key, "le schéma " + FIRST_SCHEMA + " l'exécute, et y nomme des nodes de"
                                + " l'asset (R-1232, R-1275) ; à ce schéma, sans effet");
                    } else {
                        waits = true;
                    }
                }
            }
            if ((waits || DeformRules.vanishes(part)) && Damage.health(part) <= 0f) {
                warning.accept(path, "la part n'a pas de santé (health) : son étape de dommage ne change jamais, ce qui en dépend"
                        + " reste sans effet");
            }
        });
    }

    /** {@return vrai si la part donne au moins une valeur sous cette clé} */
    private static boolean declares(JsonObject part, String key) {
        return part.get(key) instanceof JsonObject declared
                && declared.entrySet().stream().map(Map.Entry::getValue).anyMatch(value -> !value.isJsonNull());
    }

    private static void each(JsonObject root, BiConsumer<String, JsonObject> visit) {
        if (root.get("parts") instanceof JsonArray parts) {
            int index = 0;
            for (JsonElement element : parts) {
                if (element instanceof JsonObject part) {
                    visit.accept("$.parts[" + index + "]", part);
                }
                index++;
            }
        }
    }
}
