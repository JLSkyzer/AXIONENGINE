package dev.axion.render;

import dev.axion.definition.DefinitionIds;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Les statistiques du champ de déformation (14.8, R-1260, ADR-239 D6) : ce qui pilote les os de déformation et les
 * poids de morph. Elles se calculent <em>ici</em>, sur le champ que le rendu tient, au CPU — la seule charge que
 * R-1260 ajoute à un mesh déjà skinné — et alimentent les sources de la definition :
 *
 * <pre>
 *   region.&lt;nom&gt;.mean_disp   déplacement moyen des nœuds, en mètres
 *   region.&lt;nom&gt;.max_disp    déplacement maximal, en mètres
 *   region.&lt;nom&gt;.max_strain  plus grande déformation relative le long d'une arête du lattice : |Δd| / longueur de l'arête
 *   region.&lt;nom&gt;.version     version du champ
 *   deform.&lt;part&gt;.mean_disp, .max_disp, .max_strain   les mêmes, sur toutes les régions de la part
 * </pre>
 *
 * <p>Un nom de région désigne la région et les tuiles dans lesquelles le compilateur l'a pavée. {@code energy} n'est
 * pas une statistique du champ que le client tient : le natif la garde dans l'en-tête du champ, que {@code DEFORM_OUT}
 * ne porte pas ; la source reste non fournie, la piste qui la lit garde sa valeur de repos.
 *
 * <p>Logique pure ; le moyennage suit l'ordre des nœuds, sans FMA.
 */
public final class DeformStats {

    private DeformStats() {}

    /**
     * Les statistiques d'un ensemble de régions.
     *
     * @param nodes nœuds comptés
     * @param sum somme des déplacements
     * @param max déplacement maximal
     * @param strain déformation relative maximale
     * @param version version la plus récente
     */
    record Aggregate(long nodes, double sum, double max, double strain, int version) {

        Aggregate plus(Aggregate other) {
            return new Aggregate(nodes + other.nodes, sum + other.sum, Math.max(max, other.max),
                    Math.max(strain, other.strain), Math.max(version, other.version));
        }

        double mean() {
            return nodes == 0 ? 0.0 : sum / nodes;
        }
    }

    /**
     * Les lectures que des sources demandent.
     *
     * @param geometry les régions de l'asset
     * @param store le champ tenu
     * @param index index d'assembly
     * @param generation génération
     * @param sources les sources lues, par {@link ProceduralTracks#deformSources()}
     * @return la valeur de chaque source dont le champ est montré ; une source sans champ n'y est pas
     */
    public static Map<String, Float> readings(DeformGeometry geometry, DeformStore store, int index, int generation,
            List<String> sources) {
        Map<String, Float> out = new HashMap<>();
        Map<Integer, Aggregate> perRegion = new HashMap<>();
        for (String source : sources) {
            int[] regions = regions(geometry, source);
            String field = source.substring(source.lastIndexOf('.') + 1);
            Aggregate total = null;
            for (int region : regions) {
                Aggregate one = perRegion.computeIfAbsent(region, r -> of(geometry, store, index, generation, r));
                if (one != null) {
                    total = total == null ? one : total.plus(one);
                }
            }
            if (total == null) {
                continue;
            }
            switch (field) {
                case "mean_disp" -> out.put(source, (float) total.mean());
                case "max_disp" -> out.put(source, (float) total.max());
                case "max_strain" -> out.put(source, (float) total.strain());
                case "version" -> out.put(source, (float) total.version());
                default -> { }
            }
        }
        return out;
    }

    /** {@return les régions qu'une source {@code region.<nom>.<statistique>} ou {@code deform.<part>.<statistique>} désigne} */
    static int[] regions(DeformGeometry geometry, String source) {
        int dot = source.indexOf('.');
        int last = source.lastIndexOf('.');
        if (dot < 0 || last <= dot) {
            return new int[0];
        }
        String name = source.substring(dot + 1, last);
        return switch (source.substring(0, dot)) {
            case "region" -> geometry.regionsNamed(name);
            case "deform" -> geometry.regionsOfPart(DefinitionIds.hash(name));
            default -> new int[0];
        };
    }

    /** {@return les statistiques de champ d'une région ({@code null} : elle n'a pas de champ)} */
    static Aggregate of(DeformGeometry geometry, DeformStore store, int index, int generation, int region) {
        float[] plastic = store.plastic(index, generation, region);
        int[] res = store.resolution(index, generation, region);
        if (plastic == null || res == null) {
            return null;
        }
        float[] elastic = store.elastic(index, generation, region);
        int nodes = res[0] * res[1] * res[2];
        float[] d = new float[nodes * 3];
        double sum = 0.0;
        double max = 0.0;
        for (int node = 0; node < nodes; node++) {
            for (int c = 0; c < 3; c++) {
                d[node * 3 + c] = plastic[node * 3 + c] + (elastic == null ? 0.0f : elastic[node * 3 + c]);
            }
            double length = Math.sqrt((double) d[node * 3] * d[node * 3] + (double) d[node * 3 + 1] * d[node * 3 + 1]
                    + (double) d[node * 3 + 2] * d[node * 3 + 2]);
            sum += length;
            max = Math.max(max, length);
        }
        float[] half = geometry.regions().get(region).half();
        double strain = 0.0;
        int[] stride = {1, res[0], res[0] * res[1]};
        for (int z = 0; z < res[2]; z++) {
            for (int y = 0; y < res[1]; y++) {
                for (int x = 0; x < res[0]; x++) {
                    int node = x + res[0] * (y + res[1] * z);
                    int[] at = {x, y, z};
                    for (int axis = 0; axis < 3; axis++) {
                        if (at[axis] + 1 >= res[axis]) {
                            continue;
                        }
                        int next = node + stride[axis];
                        double edge = 2.0 * half[axis] / (res[axis] - 1);
                        double dx = d[next * 3] - d[node * 3];
                        double dy = d[next * 3 + 1] - d[node * 3 + 1];
                        double dz = d[next * 3 + 2] - d[node * 3 + 2];
                        strain = Math.max(strain, Math.sqrt(dx * dx + dy * dy + dz * dz) / edge);
                    }
                }
            }
        }
        DeformStore.Shown shown = store.shown(index, generation, region, 1);
        return new Aggregate(nodes, sum, max, strain, shown == null ? 0 : shown.version());
    }
}
