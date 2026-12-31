package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.List;

/**
 * Ce qu'une definition décide de sa propre déformation : si elle se déforme ({@code deformation.enabled}), quelles pièces restent
 * rigides ({@code no_deform}, R-595), lesquelles disparaissent détruites ({@code hide_when_destroyed}) et le niveau de rendu sous
 * lequel elle ne descend pas ({@code deformation.min_quality}, R-1250). Ces clés valent à tous les schémas.
 *
 * <p>Logique pure.
 */
public final class DeformRules {

    /** Drapeau d'une part que le champ ne touche jamais. */
    static final String NO_DEFORM = "no_deform";

    /** Drapeau d'une part dont le node ne se dessine plus une fois détruite. */
    static final String HIDE_WHEN_DESTROYED = "hide_when_destroyed";

    /** Les niveaux de {@code min_quality}, de {@code Q-0} à {@code Q-4}. */
    private static final List<String> LEVELS = List.of("off", "low", "medium", "high", "ultra");

    private DeformRules() {}

    /**
     * {@return vrai si la definition se déforme} Elle le fait sauf si {@code deformation.enabled} dit non.
     *
     * @param root la definition
     */
    public static boolean enabled(JsonObject root) {
        return !(root.get("deformation") instanceof JsonObject deformation
                && deformation.get("enabled") instanceof JsonPrimitive flag && !flag.getAsBoolean());
    }

    /**
     * {@return vrai si la part reste rigide : le champ ne la déforme pas, son dommage compte toujours}
     *
     * @param part la part déclarée
     */
    public static boolean rigid(JsonObject part) {
        return flagged(part, NO_DEFORM);
    }

    /**
     * {@return vrai si la part ne se dessine plus une fois détruite}
     *
     * @param part la part déclarée
     */
    public static boolean vanishes(JsonObject part) {
        return flagged(part, HIDE_WHEN_DESTROYED);
    }

    /**
     * {@return le niveau de déformation sous lequel ni la distance ni le budget ne font descendre la definition, de 0 à 4 ; 0 sans}
     *
     * @param root la definition
     */
    public static int floor(JsonObject root) {
        return root.get("deformation") instanceof JsonObject deformation
                && deformation.get("min_quality") instanceof JsonPrimitive level
                ? Math.max(0, LEVELS.indexOf(level.getAsString())) : 0;
    }

    private static boolean flagged(JsonObject part, String flag) {
        if (part.get("flags") instanceof JsonArray flags) {
            for (JsonElement declared : flags) {
                if (declared instanceof JsonPrimitive name && name.getAsString().equals(flag)) {
                    return true;
                }
            }
        }
        return false;
    }
}
