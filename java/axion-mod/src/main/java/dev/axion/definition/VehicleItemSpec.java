package dev.axion.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * La section {@code item} d'une definition (schéma 13, ADR-206) : la clé de traduction du nom de son objet et le modèle
 * de son icône. Le schéma juge les types ; ici, ce qu'il ne dit pas. Logique pure, sans Forge.
 */
public final class VehicleItemSpec {

    /** Longueur maximale d'une clé de traduction. */
    public static final int MAX_NAME_LENGTH = 128;

    /** Une clé de traduction : sans espace ni signe de section, pour qu'un texte écrit à la place se voie. */
    private static final Pattern TRANSLATION_KEY = Pattern.compile("[A-Za-z0-9_./:-]+");

    private VehicleItemSpec() {}

    /**
     * Juge la section {@code item} d'un document dont le schéma a déjà vérifié les types.
     *
     * @param root le document
     * @param fault reçoit le chemin et le message de chaque faute
     */
    static void check(JsonObject root, BiConsumer<String, String> fault) {
        if (!(root.get("item") instanceof JsonObject item)) {
            return;
        }
        if (!(root.get("kind") instanceof JsonPrimitive kind
                && AssemblyKind.VEHICLE.json().equals(kind.getAsString()))) {
            fault.accept("$.item", "seul un véhicule (kind « vehicle ») a un objet (ADR-206)");
            return;
        }
        string(item, "name").ifPresent(name -> {
            if (name.length() > MAX_NAME_LENGTH || !TRANSLATION_KEY.matcher(name).matches()) {
                fault.accept("$.item.name", "« " + name + " » n'est pas une clé de traduction : lettres, chiffres et"
                        + " _ . / : -, " + MAX_NAME_LENGTH + " au plus");
            }
        });
    }

    /**
     * {@return la clé de traduction que la definition donne au nom de son objet}
     *
     * @param root le document
     */
    public static Optional<String> name(JsonObject root) {
        return root.get("item") instanceof JsonObject item ? string(item, "name") : Optional.empty();
    }

    /**
     * {@return l'icône que la definition donne à son objet, {@code <ns>:<chemin>} sous {@code models/axion_icon/}}
     *
     * @param root le document
     */
    public static Optional<String> icon(JsonObject root) {
        return root.get("item") instanceof JsonObject item ? string(item, "icon") : Optional.empty();
    }

    private static Optional<String> string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value instanceof JsonPrimitive primitive && primitive.isString()
                ? Optional.of(primitive.getAsString()) : Optional.empty();
    }
}
