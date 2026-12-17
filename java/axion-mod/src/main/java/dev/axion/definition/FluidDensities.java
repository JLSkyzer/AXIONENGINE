package dev.axion.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.physics.FluidDensitySetting;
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
 * Les masses volumiques que les mods enregistrent par type de fluide, {@code axion:fluid} (ADR-213 D3).
 *
 * <p>Un fichier {@code axion/fluids/<chemin>.json} qu'un mod enregistre règle le type de fluide {@code <ns>:<chemin>} —
 * {@code minecraft:water} pour l'eau calme comme pour celle qui s'écoule. Il porte {@code schema} 1 et {@code density},
 * en kg/m³, finie, de valeur absolue au plus {@link FluidDensitySetting#MAX_DENSITY} ; une densité nulle ou négative ne
 * porte pas. Une faute refuse le fichier, nommé, sans toucher aux autres. C'est la plus faible des trois sources : l'API
 * d'un mod et le fichier de surcharges du serveur l'emportent. Ces fichiers viennent du JAR d'un mod, jamais d'un
 * datapack (ADR-162 D10).
 */
public final class FluidDensities {

    /** Préfixe des fichiers, relatif à la racine du gestionnaire de données. */
    public static final String PREFIX = "axion/fluids/";

    /** Extension des fichiers. */
    public static final String EXTENSION = ".json";

    /** Seule version de format lue. */
    public static final int SCHEMA = 1;

    private static final Set<String> KEYS = Set.of("schema", "density");

    private static final FluidDensities EMPTY = new FluidDensities(new TreeMap<>(), List.of());

    private final TreeMap<String, Float> densities;
    private final List<String> refusals;

    private FluidDensities(TreeMap<String, Float> densities, List<String> refusals) {
        this.densities = densities;
        this.refusals = List.copyOf(refusals);
    }

    /** {@return un registre vide, avant tout rechargement} */
    public static FluidDensities empty() {
        return EMPTY;
    }

    /**
     * Charge les densités d'une source.
     *
     * @param source ressources sous {@link #PREFIX}
     * @return le registre
     */
    public static FluidDensities load(AssetSource source) {
        TreeMap<String, Float> densities = new TreeMap<>();
        List<String> refusals = new ArrayList<>();
        for (String location : source.list()) {
            try {
                densities.put(idOf(location), density(source.read(location)));
            } catch (DefinitionException refusal) {
                refusals.add(refusal.codeName() + " " + location + " — " + refusal.path() + " : "
                        + refusal.getMessage());
            } catch (IOException failure) {
                refusals.add("E-7001 " + location + " — illisible : " + failure.getMessage());
            }
        }
        return new FluidDensities(densities, refusals);
    }

    /** {@return la densité de chaque type de fluide réglé, par {@code <ns>:<chemin>}, triés} */
    public Map<String, Float> densities() {
        return Collections.unmodifiableMap(densities);
    }

    /** {@return les fichiers refusés, nommés} */
    public List<String> refusals() {
        return refusals;
    }

    private static float density(byte[] content) throws DefinitionException {
        JsonElement parsed = StrictJson.parse(content);
        if (!parsed.isJsonObject()) {
            throw DefinitionException.invalid("$", "une densité de fluide est un objet JSON");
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
        JsonElement value = root.get("density");
        if (value == null) {
            throw DefinitionException.invalid("$.density", "champ obligatoire");
        }
        if (!(value instanceof JsonPrimitive number) || !number.isNumber()) {
            throw DefinitionException.invalid("$.density", "nombre attendu, en kg/m³");
        }
        try {
            return (float) FluidDensitySetting.check(number.getAsDouble());
        } catch (IllegalArgumentException refusal) {
            String message = refusal.getMessage();
            throw DefinitionException.invalid("$.density", message.substring(message.indexOf(" : ") + 3));
        }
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
