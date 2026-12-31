package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Les clés d'une definition que le schéma accepte et que rien n'exécute encore, avec le jalon qui les livrera. Une definition qui
 * en porte se charge, et son avertissement les nomme : un contenu peut s'écrire d'avance, jamais croire qu'elles agissent.
 *
 * <p>La table est vérifiée par un essai : toute clé du schéma est lue par le code, ou figure ici.
 *
 * <p>Logique pure.
 */
public final class DeferredKeys {

    /**
     * Une clé différée.
     *
     * @param path son chemin, {@code []} pour chaque élément d'une liste, {@code =valeur} pour une valeur d'une liste de mots
     * @param milestone le jalon qui l'exécutera
     */
    public record Key(String path, String milestone) {}

    /** Les clés différées. Tout ce que porte une section différée l'est avec elle. */
    public static final List<Key> KEYS = List.of(
            new Key("deformation.extras.morphs", "M6"),
            new Key("structural_links", "M7"),
            new Key("on_detach", "M7"),
            new Key("repair_rule", "M7"),
            new Key("parts[].structural_capacity", "M7"),
            new Key("parts[].detach_threshold", "M7"),
            new Key("parts[].repair_item", "M7"),
            new Key("parts[].flags[]=detachable", "M7"),
            new Key("parts[].flags[]=critical", "M7"),
            new Key("parts[].flags[]=structural", "M7"),
            new Key("parts[].flags[]=internal", "M7"),
            new Key("parts[].flags[]=repairable", "M7"),
            new Key("parts[].flags[]=spawns_debris", "M7"),
            new Key("particles", "M8"),
            new Key("wear", "M9"));

    private DeferredKeys() {}

    /**
     * {@return vrai si ce chemin, ou une section qui le contient, est différé}
     *
     * @param path un chemin, comme {@link Key#path}
     */
    public static boolean covers(String path) {
        for (Key key : KEYS) {
            if (path.equals(key.path()) || path.startsWith(key.path() + ".") || path.startsWith(key.path() + "[")) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return ce qu'une definition porte et que rien n'exécute encore, une ligne par jalon ; vide si rien}
     *
     * @param root la definition
     */
    static List<String> warnings(JsonObject root) {
        SortedMap<String, TreeSet<String>> found = new TreeMap<>();
        for (Key key : KEYS) {
            int equals = key.path().indexOf('=');
            String path = equals < 0 ? key.path() : key.path().substring(0, equals);
            String value = equals < 0 ? null : key.path().substring(equals + 1);
            if (carries(root, path, value)) {
                found.computeIfAbsent(key.milestone(), unused -> new TreeSet<>())
                        .add(value == null ? path : path.replace("[].flags[]", "[].flags") + " « " + value + " »");
            }
        }
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, TreeSet<String>> entry : found.entrySet()) {
            lines.add("accepté, pas encore exécuté (" + entry.getKey() + "), sans effet : "
                    + String.join(", ", entry.getValue()));
        }
        return lines;
    }

    /** {@return vrai si ce chemin mène à une valeur, non vide pour une liste ou une section, égale à {@code value} si elle est donnée} */
    private static boolean carries(JsonElement at, String path, String value) {
        if (path.isEmpty()) {
            if (value != null) {
                return at instanceof JsonPrimitive word && word.getAsString().equals(value);
            }
            return !(at instanceof JsonArray list && list.isEmpty() || at instanceof JsonObject block && block.size() == 0);
        }
        if (path.startsWith("[]")) {
            if (at instanceof JsonArray list) {
                String rest = path.substring(path.startsWith("[].") ? 3 : 2);
                for (JsonElement element : list) {
                    if (carries(element, rest, value)) {
                        return true;
                    }
                }
            }
            return false;
        }
        int end = 0;
        while (end < path.length() && path.charAt(end) != '.' && path.charAt(end) != '[') {
            end++;
        }
        JsonElement child = at instanceof JsonObject block ? block.get(path.substring(0, end)) : null;
        String rest = path.substring(end);
        return child != null && !child.isJsonNull() && carries(child, rest.startsWith(".") ? rest.substring(1) : rest, value);
    }
}
