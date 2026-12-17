package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DistanceScale;
import dev.axion.api.physics.SpeedLimit;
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
 * l'est. Au {@code schema} 2 (ADR-211 D5), {@code max_speed} donne le plafond de vitesse de la dimension, en m/s : c'est
 * ainsi qu'une dimension spatiale dit le sien ; il suffit à lui seul. Une faute refuse le fichier, nommé, sans toucher aux autres. C'est la plus faible des
 * trois sources : l'API d'un mod et le fichier de surcharges du serveur l'emportent (ADR-207 Q3). AXION ne lit plus
 * aucun datapack (ADR-162 D10) : ces fichiers viennent du JAR d'un mod, jamais de {@code data/} d'un monde.
 *
 * <p>Au {@code schema} 2 (ADR-211 D5), {@code max_speed} donne le plafond de vitesse de la dimension, en m/s : c'est ainsi
 * qu'une dimension spatiale dit le sien. {@code scale} y devient facultatif ; il faut l'un des deux.
 *
 * <p>Au {@code schema} 3 (ADR-212 D6), {@code terrain} dit ce que la dimension a de terrain : {@code "none"} pour une
 * dimension sans terrain (une dimension du vide, une dimension spatiale), dont les sections non chargées sont vides ;
 * {@code "normal"} pour celle qui en a. Il suffit à lui seul.
 */
public final class DimensionScales {

    /** Préfixe des fichiers, relatif à la racine du gestionnaire de données. */
    public static final String PREFIX = "axion/dimensions/";

    /** Extension des fichiers. */
    public static final String EXTENSION = ".json";

    /** La première version du format : l'échelle des distances (ADR-207 D5). */
    public static final int SCHEMA = 1;

    /** La version qui ajoute le plafond de vitesse, {@code max_speed} (ADR-211 D5). */
    public static final int SCHEMA_TWO = 2;

    /** La version qui ajoute le terrain de la dimension, {@code terrain} (ADR-212 D6). */
    public static final int SCHEMA_THREE = 3;

    private static final Set<String> KEYS = Set.of("schema", "scale", "axes", "near", "far", "environment");

    private static final Set<String> KEYS_TWO =
            Set.of("schema", "scale", "axes", "near", "far", "environment", "max_speed");

    private static final Set<String> KEYS_THREE =
            Set.of("schema", "scale", "axes", "near", "far", "environment", "max_speed", "terrain");

    private static final DimensionScales EMPTY =
            new DimensionScales(new TreeMap<>(), new TreeMap<>(), new TreeMap<>(), new TreeMap<>(), List.of());

    private final TreeMap<String, DistanceScale> scales;
    private final TreeMap<String, DimensionEnvironment> environments;
    private final TreeMap<String, Double> speedCaps;
    private final TreeMap<String, dev.axion.api.physics.DimensionTerrain.Terrain> terrains;
    private final List<String> refusals;

    private DimensionScales(TreeMap<String, DistanceScale> scales, TreeMap<String, DimensionEnvironment> environments,
            TreeMap<String, Double> speedCaps, TreeMap<String, dev.axion.api.physics.DimensionTerrain.Terrain> terrains,
            List<String> refusals) {
        this.scales = scales;
        this.environments = environments;
        this.speedCaps = speedCaps;
        this.terrains = terrains;
        this.refusals = List.copyOf(refusals);
    }

    /**
     * Ce qu'un fichier règle : l'échelle, l'environnement, le plafond et le terrain, {@code null} pour ce qu'il ne dit
     * pas.
     */
    private record Setting(DistanceScale scale, DimensionEnvironment environment, Double maxSpeed,
            dev.axion.api.physics.DimensionTerrain.Terrain terrain) {}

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
        TreeMap<String, Double> speedCaps = new TreeMap<>();
        TreeMap<String, dev.axion.api.physics.DimensionTerrain.Terrain> terrains = new TreeMap<>();
        List<String> refusals = new ArrayList<>();
        for (String location : source.list()) {
            try {
                String id = idOf(location);
                Setting setting = setting(source.read(location));
                if (setting.scale() != null) {
                    scales.put(id, setting.scale());
                }
                if (setting.environment() != null) {
                    environments.put(id, setting.environment());
                }
                if (setting.maxSpeed() != null) {
                    speedCaps.put(id, setting.maxSpeed());
                }
                if (setting.terrain() != null) {
                    terrains.put(id, setting.terrain());
                }
            } catch (DefinitionException refusal) {
                refusals.add(refusal.codeName() + " " + location + " — " + refusal.path() + " : "
                        + refusal.getMessage());
            } catch (IOException failure) {
                refusals.add("E-7001 " + location + " — illisible : " + failure.getMessage());
            }
        }
        return new DimensionScales(scales, environments, speedCaps, terrains, refusals);
    }

    /** {@return l'échelle de chaque dimension réglée, par {@code <ns>:<chemin>}, triées} */
    public Map<String, DistanceScale> scales() {
        return Collections.unmodifiableMap(scales);
    }

    /** {@return l'environnement de chaque dimension qui en déclare un, par {@code <ns>:<chemin>}, triées (ADR-214 D1)} */
    public Map<String, DimensionEnvironment> environments() {
        return Collections.unmodifiableMap(environments);
    }

    /** {@return le plafond de vitesse de chaque dimension réglée, en m/s, par {@code <ns>:<chemin>} (ADR-211 D5)} */
    public Map<String, Double> speedCaps() {
        return Collections.unmodifiableMap(speedCaps);
    }

    /** {@return le terrain de chaque dimension qui en déclare un, par {@code <ns>:<chemin>} (ADR-212 D6)} */
    public Map<String, dev.axion.api.physics.DimensionTerrain.Terrain> terrains() {
        return Collections.unmodifiableMap(terrains);
    }

    /** {@return les fichiers refusés, nommés} */
    public List<String> refusals() {
        return refusals;
    }

    private static Setting setting(byte[] content) throws DefinitionException {
        JsonElement parsed = StrictJson.parse(content);
        if (!parsed.isJsonObject()) {
            throw DefinitionException.invalid("$", "un réglage de dimension est un objet JSON");
        }
        JsonObject root = parsed.getAsJsonObject();
        JsonElement schema = root.get("schema");
        if (schema == null) {
            throw DefinitionException.invalid("$.schema", "champ obligatoire");
        }
        int version;
        if (schema instanceof JsonPrimitive primitive && primitive.isNumber()
                && primitive.getAsBigDecimal().compareTo(BigDecimal.valueOf(SCHEMA)) == 0) {
            version = SCHEMA;
        } else if (schema instanceof JsonPrimitive primitive && primitive.isNumber()
                && primitive.getAsBigDecimal().compareTo(BigDecimal.valueOf(SCHEMA_TWO)) == 0) {
            version = SCHEMA_TWO;
        } else if (schema instanceof JsonPrimitive primitive && primitive.isNumber()
                && primitive.getAsBigDecimal().compareTo(BigDecimal.valueOf(SCHEMA_THREE)) == 0) {
            version = SCHEMA_THREE;
        } else {
            throw DefinitionException.unknownSchema("$.schema", "version " + schema + " inconnue, seules " + SCHEMA
                    + ", " + SCHEMA_TWO + " et " + SCHEMA_THREE + " sont lues");
        }
        Set<String> keys = version == SCHEMA ? KEYS : version == SCHEMA_TWO ? KEYS_TWO : KEYS_THREE;
        for (Map.Entry<String, JsonElement> member : root.entrySet()) {
            if (!keys.contains(member.getKey())) {
                throw DefinitionException.invalid(StrictJson.member("$", member.getKey()),
                        "champ inconnu du schéma " + version + " ; admis : "
                                + String.join(", ", new java.util.TreeSet<>(keys)));
            }
        }
        DimensionEnvironment environment = null;
        if (root.get("environment") != null) {
            try {
                environment = EnvironmentSpec.parse(plain(root.get("environment")), "$.environment");
            } catch (EnvironmentSpec.Refusal refusal) {
                throw DefinitionException.invalid(refusal.path(), refusal.getMessage());
            }
        }
        Double maxSpeed = null;
        if (root.get("max_speed") != null) {
            maxSpeed = number(root, "max_speed", Double.NaN);
            if (!SpeedLimit.admits(maxSpeed)) {
                throw DefinitionException.invalid("$.max_speed", SpeedLimit.describe(maxSpeed));
            }
        }
        dev.axion.api.physics.DimensionTerrain.Terrain terrain = null;
        if (root.get("terrain") != null) {
            String name = root.get("terrain") instanceof JsonPrimitive text && text.isString() ? text.getAsString() : "";
            switch (name) {
                case "none" -> terrain = dev.axion.api.physics.DimensionTerrain.Terrain.NONE;
                case "normal" -> terrain = dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL;
                default -> throw DefinitionException.invalid("$.terrain", "« none » ou « normal » attendu");
            }
        }
        boolean scaled = root.get("scale") != null || root.get("axes") != null || root.get("near") != null
                || root.get("far") != null;
        if (!scaled && (environment != null || maxSpeed != null || terrain != null)) {
            return new Setting(null, environment, maxSpeed, terrain);
        }
        if (root.get("scale") == null) {
            if (environment == null && maxSpeed == null && terrain == null) {
                throw DefinitionException.invalid("$.scale",
                        "champ obligatoire sans environment, max_speed ni terrain");
            }
            for (String key : List.of("axes", "near", "far")) {
                if (root.get(key) != null) {
                    throw DefinitionException.invalid("$." + key, "sans scale, rien à régler");
                }
            }
        }
        return new Setting(scale(root), environment, maxSpeed, terrain);
    }

    private static DistanceScale scale(JsonObject root) throws DefinitionException {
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
