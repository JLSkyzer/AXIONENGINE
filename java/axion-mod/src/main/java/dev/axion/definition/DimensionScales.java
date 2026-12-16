package dev.axion.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.physics.DistanceScale;
import dev.axion.asset.AssetSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Les échelles des distances que les mods enregistrent par dimension, {@code axion:dimension} (ADR-207 D5, CAP-113).
 *
 * <p>Un fichier {@code axion/dimensions/<chemin>.json} qu'un mod enregistre règle la dimension {@code <ns>:<chemin>} —
 * celle d'un mod ou d'un datapack, que le mod connaît. Il porte {@code schema} 1 et {@code scale} (de 1 à 10 000) ;
 * {@code axes} ({@code "horizontal"}, par défaut, ou {@code "all"}), {@code near} et {@code far} (la bande de fondu, 16
 * et 64 blocs) sont facultatifs. Une faute refuse le fichier, nommé, sans toucher aux autres. C'est la plus faible des
 * trois sources : l'API d'un mod et le fichier de surcharges du serveur l'emportent (ADR-207 Q3). AXION ne lit plus
 * aucun datapack (ADR-162 D10) : ces fichiers viennent du JAR d'un mod, jamais de {@code data/} d'un monde.
 */
public final class DimensionScales {

    /** Préfixe des fichiers, relatif à la racine du gestionnaire de données. */
    public static final String PREFIX = "axion/dimensions/";

    /** Extension des fichiers. */
    public static final String EXTENSION = ".json";

    /** Seule version de format lue. */
    public static final int SCHEMA = 1;

    private static final Set<String> KEYS = Set.of("schema", "scale", "axes", "near", "far");

    private static final DimensionScales EMPTY = new DimensionScales(new TreeMap<>(), List.of());

    private final TreeMap<String, DistanceScale> scales;
    private final List<String> refusals;

    private DimensionScales(TreeMap<String, DistanceScale> scales, List<String> refusals) {
        this.scales = scales;
        this.refusals = List.copyOf(refusals);
    }

    /** {@return un registre vide, avant tout rechargement} */
    public static DimensionScales empty() {
        return EMPTY;
    }

    /**
     * Charge les échelles d'une source.
     *
     * @param source ressources sous {@link #PREFIX}
     * @return le registre
     */
    public static DimensionScales load(AssetSource source) {
        TreeMap<String, DistanceScale> scales = new TreeMap<>();
        List<String> refusals = new ArrayList<>();
        for (String location : source.list()) {
            try {
                scales.put(idOf(location), scale(source.read(location)));
            } catch (DefinitionException refusal) {
                refusals.add(refusal.codeName() + " " + location + " — " + refusal.path() + " : "
                        + refusal.getMessage());
            } catch (IOException failure) {
                refusals.add("E-7001 " + location + " — illisible : " + failure.getMessage());
            }
        }
        return new DimensionScales(scales, refusals);
    }

    /** {@return l'échelle de chaque dimension réglée, par {@code <ns>:<chemin>}, triées} */
    public Map<String, DistanceScale> scales() {
        return Collections.unmodifiableMap(scales);
    }

    /** {@return les fichiers refusés, nommés} */
    public List<String> refusals() {
        return refusals;
    }

    private static DistanceScale scale(byte[] content) throws DefinitionException {
        JsonElement parsed = StrictJson.parse(content);
        if (!parsed.isJsonObject()) {
            throw DefinitionException.invalid("$", "un réglage de dimension est un objet JSON");
        }
        JsonObject root = parsed.getAsJsonObject();
        for (Map.Entry<String, JsonElement> member : root.entrySet()) {
            if (!KEYS.contains(member.getKey())) {
                throw DefinitionException.invalid(StrictJson.member("$", member.getKey()),
                        "champ inconnu ; admis : " + String.join(", ", new java.util.TreeSet<>(KEYS)));
            }
        }
        JsonElement schema = root.get("schema");
        if (schema == null) {
            throw DefinitionException.invalid("$.schema", "champ obligatoire");
        }
        if (!(schema instanceof JsonPrimitive primitive) || !primitive.isNumber()
                || primitive.getAsBigDecimal().compareTo(BigDecimal.valueOf(SCHEMA)) != 0) {
            throw DefinitionException.unknownSchema("$.schema", "version " + schema + " inconnue, seule " + SCHEMA
                    + " est lue");
        }
        double scale = number(root, "scale", Double.NaN);
        if (Double.isNaN(scale)) {
            throw DefinitionException.invalid("$.scale", "champ obligatoire");
        }
        DistanceScale.Axes axes = DistanceScale.Axes.HORIZONTAL;
        if (root.get("axes") != null) {
            String name = root.get("axes") instanceof JsonPrimitive text && text.isString() ? text.getAsString() : "";
            switch (name) {
                case "horizontal" -> axes = DistanceScale.Axes.HORIZONTAL;
                case "all" -> axes = DistanceScale.Axes.ALL;
                default -> throw DefinitionException.invalid("$.axes", "« horizontal » ou « all » attendu");
            }
        }
        double near = number(root, "near", DistanceScale.DEFAULT_NEAR);
        double far = number(root, "far", DistanceScale.DEFAULT_FAR);
        try {
            return new DistanceScale(scale, axes, near, far);
        } catch (IllegalArgumentException refusal) {
            String message = refusal.getMessage();
            int colon = message.indexOf(" : ");
            throw DefinitionException.invalid("$." + message.substring(0, colon).replace(", ", ", $."),
                    message.substring(colon + 3));
        }
    }

    private static double number(JsonObject object, String key, double fallback) throws DefinitionException {
        JsonElement value = object.get(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isNumber()) {
            throw DefinitionException.invalid(StrictJson.member("$", key), "nombre attendu");
        }
        return primitive.getAsDouble();
    }

    private static String idOf(String location) throws DefinitionException {
        int colon = location.indexOf(':');
        String path = colon < 0 ? "" : location.substring(colon + 1);
        if (!path.startsWith(PREFIX) || !path.endsWith(EXTENSION)
                || path.length() <= PREFIX.length() + EXTENSION.length()) {
            throw DefinitionException.invalid("$", "ressource hors de <ns>:" + PREFIX + "<nom>" + EXTENSION);
        }
        return location.substring(0, colon) + ":" + path.substring(PREFIX.length(), path.length() - EXTENSION.length());
    }
}
