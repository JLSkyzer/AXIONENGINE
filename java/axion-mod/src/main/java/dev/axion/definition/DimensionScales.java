package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.physics.DimensionEnvironment;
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
 * et 64 blocs) sont facultatifs. Depuis ADR-214 D1, il peut porter aussi {@code environment}, la gravité, le vent et
 * l'air de la dimension ({@link EnvironmentSpec}) ; {@code scale} n'est alors plus obligatoire, mais l'un des deux
 * l'est. Une faute refuse le fichier, nommé, sans toucher aux autres. C'est la plus faible des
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

    private static final Set<String> KEYS = Set.of("schema", "scale", "axes", "near", "far", "environment");

    private static final DimensionScales EMPTY = new DimensionScales(new TreeMap<>(), new TreeMap<>(), List.of());

    private final TreeMap<String, DistanceScale> scales;
    private final TreeMap<String, DimensionEnvironment> environments;
    private final List<String> refusals;

    private DimensionScales(TreeMap<String, DistanceScale> scales, TreeMap<String, DimensionEnvironment> environments,
            List<String> refusals) {
        this.scales = scales;
        this.environments = environments;
        this.refusals = List.copyOf(refusals);
    }

    /** Ce qu'un fichier règle : l'échelle et l'environnement, l'un ou l'autre {@code null} s'il ne le dit pas. */
    private record Entry(DistanceScale scale, DimensionEnvironment environment) {}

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
        TreeMap<String, DimensionEnvironment> environments = new TreeMap<>();
        List<String> refusals = new ArrayList<>();
        for (String location : source.list()) {
            try {
                String id = idOf(location);
                Entry entry = entry(source.read(location));
                if (entry.scale() != null) {
                    scales.put(id, entry.scale());
                }
                if (entry.environment() != null) {
                    environments.put(id, entry.environment());
                }
            } catch (DefinitionException refusal) {
                refusals.add(refusal.codeName() + " " + location + " — " + refusal.path() + " : "
                        + refusal.getMessage());
            } catch (IOException failure) {
                refusals.add("E-7001 " + location + " — illisible : " + failure.getMessage());
            }
        }
        return new DimensionScales(scales, environments, refusals);
    }

    /** {@return l'échelle de chaque dimension réglée, par {@code <ns>:<chemin>}, triées} */
    public Map<String, DistanceScale> scales() {
        return Collections.unmodifiableMap(scales);
    }

    /** {@return l'environnement de chaque dimension qui en déclare un, par {@code <ns>:<chemin>}, triées (ADR-214 D1)} */
    public Map<String, DimensionEnvironment> environments() {
        return Collections.unmodifiableMap(environments);
    }

    /** {@return les fichiers refusés, nommés} */
    public List<String> refusals() {
        return refusals;
    }

    private static Entry entry(byte[] content) throws DefinitionException {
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
        DimensionEnvironment environment = null;
        if (root.get("environment") != null) {
            try {
                environment = EnvironmentSpec.parse(plain(root.get("environment")), "$.environment");
            } catch (EnvironmentSpec.Refusal refusal) {
                throw DefinitionException.invalid(refusal.path(), refusal.getMessage());
            }
        }
        double scale = number(root, "scale", Double.NaN);
        if (Double.isNaN(scale)) {
            if (environment == null) {
                throw DefinitionException.invalid("$.scale", "champ obligatoire sans environment");
            }
            for (String key : List.of("axes", "near", "far")) {
                if (root.get(key) != null) {
                    throw DefinitionException.invalid("$." + key, "sans scale, rien à régler");
                }
            }
            return new Entry(null, environment);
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
            return new Entry(new DistanceScale(scale, axes, near, far), environment);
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

    /** {@return un élément JSON en arbre simple : objets en {@link Map}, tableaux en {@link List}, nombres en {@link Number}} */
    static Object plain(JsonElement element) {
        if (element instanceof JsonObject object) {
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> member : object.entrySet()) {
                out.put(member.getKey(), plain(member.getValue()));
            }
            return out;
        }
        if (element instanceof JsonArray array) {
            List<Object> out = new ArrayList<>();
            for (JsonElement item : array) {
                out.add(plain(item));
            }
            return out;
        }
        if (element instanceof JsonPrimitive primitive) {
            return primitive.isNumber() ? (Object) primitive.getAsDouble() : primitive.getAsString();
        }
        return null;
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
