package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.content.DefinitionSection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Les sections d'extension d'une definition (ADR-190 D4) : les entrées de {@code custom}, à la racine puis dans les
 * pièces. Chacune appartient au mod que sa clé nomme. Logique pure.
 */
public final class DefinitionSections {

    private DefinitionSections() {}

    /**
     * Une section et sa place.
     *
     * @param path son chemin dans le document
     * @param owner le mod que sa clé nomme
     * @param section la section
     */
    record Located(String path, String owner, DefinitionSection section) {}

    /**
     * {@return les sections d'un mod sur une definition acceptée, dans l'ordre du document}
     *
     * @param definition la definition
     * @param modId le mod
     */
    public static List<DefinitionSection> of(Definition definition, String modId) {
        return located(definition.id(), definition.root()).stream()
                .filter(found -> found.owner().equals(modId))
                .map(Located::section)
                .toList();
    }

    /** {@return toutes les sections d'un document dont la structure a été jugée, racine puis pièces} */
    static List<Located> located(String id, JsonObject root) {
        List<Located> found = new ArrayList<>();
        add(found, id, Optional.empty(), "$", root);
        if (root.get("parts") instanceof JsonArray parts) {
            for (int index = 0; index < parts.size(); index++) {
                if (parts.get(index) instanceof JsonObject part && part.get("name") instanceof JsonPrimitive name) {
                    add(found, id, Optional.of(name.getAsString()), "$.parts[" + index + "]", part);
                }
            }
        }
        return found;
    }

    private static void add(List<Located> found, String id, Optional<String> part, String at, JsonObject holder) {
        if (!(holder.get("custom") instanceof JsonObject custom)) {
            return;
        }
        String path = StrictJson.member(at, "custom");
        for (Map.Entry<String, JsonElement> entry : custom.entrySet()) {
            String key = entry.getKey();
            int colon = key.indexOf(':');
            found.add(new Located(StrictJson.member(path, key), colon < 0 ? key : key.substring(0, colon),
                    new DefinitionSection(id, part, key, JsonTrees.value(entry.getValue()))));
        }
    }
}
