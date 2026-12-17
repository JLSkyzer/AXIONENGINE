package dev.axion.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;

/**
 * Les nodes de masque d'eau d'une definition, {@code render.water_mask_nodes} au schéma 18 (ADR-213 D8) : leurs
 * maillages, et ceux de leurs descendants, ne se dessinent pas ; ils écrivent seulement la profondeur, comme le masque
 * du bateau de Minecraft, pour que la surface de l'eau ne traverse pas l'intérieur d'une coque qui flotte. Logique pure,
 * sans GL ni Minecraft.
 */
public final class WaterMaskNodes {

    private WaterMaskNodes() {}

    /**
     * {@return les nodes de l'asset que la definition déclare en masque d'eau, un drapeau par node ; {@code null} si
     * aucun}
     *
     * @param definition la definition
     * @param names les noms des nodes de l'asset, dans leur ordre
     */
    public static boolean[] of(JsonObject definition, List<String> names) {
        if (!(definition.get("render") instanceof JsonObject render)
                || !(render.get("water_mask_nodes") instanceof JsonArray listed)) {
            return null;
        }
        boolean[] mask = null;
        for (int rank = 0; rank < listed.size(); rank++) {
            int node = names.indexOf(listed.get(rank).getAsString());
            if (node >= 0) {
                if (mask == null) {
                    mask = new boolean[names.size()];
                }
                mask[node] = true;
            }
        }
        return mask;
    }

    /**
     * {@return pour chaque dessin, vrai s'il est un masque d'eau : son node ou l'un de ses ancêtres est déclaré ;
     * {@code null} sans masque}
     *
     * @param mask les nodes déclarés, voir {@link #of}, ou {@code null}
     * @param parents le parent de chaque node ({@link NodeLooks#parents}), un parent avant ses enfants
     * @param drawNodes le node qui porte chaque dessin
     */
    public static boolean[] draws(boolean[] mask, int[] parents, List<Integer> drawNodes) {
        if (mask == null || parents == null) {
            return null;
        }
        boolean[] inherited = new boolean[parents.length];
        for (int node = 0; node < parents.length; node++) {
            inherited[node] = (node < mask.length && mask[node])
                    || (parents[node] >= 0 && parents[node] < node && inherited[parents[node]]);
        }
        boolean[] draws = new boolean[drawNodes.size()];
        boolean any = false;
        for (int draw = 0; draw < draws.length; draw++) {
            int node = drawNodes.get(draw);
            draws[draw] = node >= 0 && node < inherited.length && inherited[node];
            any |= draws[draw];
        }
        return any ? draws : null;
    }

    /**
     * {@return les nodes à masquer d'un dessin ordinaire : les nodes de détail que la qualité masque, s'il y en a, et
     * les nodes de masque d'eau ; {@code null} si aucun}
     *
     * @param details les nodes de détail masqués, ou {@code null}
     * @param mask les nodes de masque d'eau, ou {@code null}
     */
    public static boolean[] hidden(boolean[] details, boolean[] mask) {
        if (mask == null) {
            return details;
        }
        if (details == null) {
            return mask;
        }
        boolean[] both = new boolean[Math.max(details.length, mask.length)];
        for (int node = 0; node < both.length; node++) {
            both[node] = (node < details.length && details[node]) || (node < mask.length && mask[node]);
        }
        return both;
    }
}
