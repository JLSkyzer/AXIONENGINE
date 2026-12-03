package dev.axion.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;

/**
 * Les nodes de détail et d'intérieur d'une definition, {@code render.detail_nodes} au schéma 11 (ADR-192 D3) : ceux
 * que l'étape 10 de la dégradation du rendu (§19.12) masque, avec leurs descendants ({@link NodeLooks}). Logique
 * pure, sans GL ni Minecraft.
 */
public final class DetailNodes {

    private DetailNodes() {}

    /**
     * {@return les nodes de l'asset que la definition annote, un drapeau par node ; {@code null} si aucun}
     *
     * @param definition la definition
     * @param names les noms des nodes de l'asset, dans leur ordre
     */
    public static boolean[] of(JsonObject definition, List<String> names) {
        if (!(definition.get("render") instanceof JsonObject render)
                || !(render.get("detail_nodes") instanceof JsonArray listed)) {
            return null;
        }
        boolean[] detail = null;
        for (int rank = 0; rank < listed.size(); rank++) {
            int node = names.indexOf(listed.get(rank).getAsString());
            if (node >= 0) {
                if (detail == null) {
                    detail = new boolean[names.size()];
                }
                detail[node] = true;
            }
        }
        return detail;
    }
}
