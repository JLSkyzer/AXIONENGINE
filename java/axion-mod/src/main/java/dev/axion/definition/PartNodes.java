package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.asset.Anatomy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * La pièce à laquelle appartient un node (ADR-191 D5) : celle dont le {@code root_node} est le plus proche au-dessus de
 * lui, lui compris — la règle qui donne à un collider le matériau de sa pièce (R-623). Logique pure, sans Forge.
 */
public final class PartNodes {

    private PartNodes() {}

    /**
     * {@return le nom de la pièce déclarée qui tient un node, vide hors de toute pièce}
     *
     * @param root le document de la definition
     * @param anatomy les nodes de l'asset
     * @param names le nom de chaque node de l'asset, dans son ordre
     * @param node index du node ; négatif ou inconnu : aucune pièce
     */
    public static Optional<String> partOf(JsonObject root, Anatomy anatomy, List<String> names, int node) {
        if (!(root.get("parts") instanceof JsonArray declared)) {
            return Optional.empty();
        }
        Map<String, String> parts = new HashMap<>();
        for (JsonElement element : declared) {
            if (element instanceof JsonObject part && part.get("root_node") instanceof JsonPrimitive top
                    && part.get("name") instanceof JsonPrimitive name) {
                parts.putIfAbsent(top.getAsString(), name.getAsString());
            }
        }
        for (int at = node; at >= 0 && at < names.size(); at = anatomy.parent(at)) {
            String part = parts.get(names.get(at));
            if (part != null) {
                return Optional.of(part);
            }
        }
        return Optional.empty();
    }
}
