package dev.axion.physics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.physics.SpeedLimit;
import dev.axion.api.physics.SpeedLimit.Source;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.regex.Pattern;

/**
 * La vitesse maximale effective d'une assembly, composée de ses quatre sources (CAP-107, ADR-211 D1).
 *
 * <pre>
 * v_max = min( plafond de la dimension,
 *              la première présente de : API ; fichier, sous-type ; fichier, type ; definition ; 300 m/s )
 * </pre>
 *
 * <p>Les trois premières sources se remplacent : la plus forte présente donne la valeur, même plus grande que celle
 * d'en dessous. Le plafond borne, sans jamais relever. Le type et le sous-type sont des mots que la definition déclare ;
 * le moteur ne leur donne aucun sens, il n'y cherche que la ligne du fichier.
 */
public final class SpeedLimits {

    /** Un mot de catégorie : {@code [a-z0-9_]}, de 1 à 32 caractères, précédé au besoin de {@code <ns>:} (ADR-211 D2). */
    public static final Pattern WORD = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9_]{1,32}");

    /** Ce qui sépare le type du sous-type dans une clé de {@code [vehicle_speeds]}. */
    public static final char SEPARATOR = '/';

    private SpeedLimits() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * Le type et le sous-type d'une assembly, tels que sa definition les déclare (ADR-211 D2).
     *
     * @param type le type, un {@linkplain #WORD mot}
     * @param subtype le sous-type, un mot, ou {@code null}
     */
    public record Category(String type, String subtype) {

        /**
         * Valide les deux mots.
         *
         * @param type le type
         * @param subtype le sous-type, ou {@code null}
         * @throws IllegalArgumentException si un mot est mal formé
         */
        public Category {
            Objects.requireNonNull(type, "type");
            if (!isWord(type) || (subtype != null && !isWord(subtype))) {
                throw new IllegalArgumentException("catégorie mal formée : " + type + SEPARATOR + subtype);
            }
        }

        /** {@return la clé de la ligne du sous-type dans {@code [vehicle_speeds]}, ou {@code null} sans sous-type} */
        public String subtypeKey() {
            return subtype == null ? null : type + SEPARATOR + subtype;
        }

        @Override
        public String toString() {
            return subtype == null ? type : subtypeKey();
        }
    }

    /**
     * {@return vrai si le texte est un mot de catégorie}
     *
     * @param text le texte, nul ou non
     */
    public static boolean isWord(String text) {
        return text != null && WORD.matcher(text).matches();
    }

    /**
     * {@return vrai si une clé de {@code [vehicle_speeds]} est un type ou {@code type/sous-type}}
     *
     * @param key la clé
     */
    public static boolean isFileKey(String key) {
        int slash = key.indexOf(SEPARATOR);
        return slash < 0 ? isWord(key) : isWord(key.substring(0, slash)) && isWord(key.substring(slash + 1));
    }

    /**
     * {@return la catégorie que déclare une definition, ou {@code null}} Le schéma l'a déjà jugée ; une forme inattendue
     * se lit comme l'absence.
     *
     * @param root racine de la definition
     */
    public static Category category(JsonObject root) {
        if (!(root.get("category") instanceof JsonObject category)
                || !(category.get("type") instanceof JsonPrimitive type) || !type.isString()
                || !isWord(type.getAsString())) {
            return null;
        }
        String subtype = category.get("subtype") instanceof JsonPrimitive text && text.isString()
                && isWord(text.getAsString()) ? text.getAsString() : null;
        return new Category(type.getAsString(), subtype);
    }

    /**
     * {@return la vitesse maximale que déclare une definition, {@code physics.max_speed}, ou rien}
     *
     * @param root racine de la definition
     */
    public static OptionalDouble declared(JsonObject root) {
        if (root.get("physics") instanceof JsonObject physics
                && physics.get("max_speed") instanceof JsonPrimitive value && value.isNumber()
                && SpeedLimit.admits(value.getAsDouble())) {
            return OptionalDouble.of(value.getAsDouble());
        }
        return OptionalDouble.empty();
    }

    /**
     * {@return la vitesse maximale effective, sa source et les causes}
     *
     * @param declared {@code physics.max_speed} de la definition, ou rien
     * @param category la catégorie de la definition, ou {@code null}
     * @param file les lignes de {@code [vehicle_speeds]}, par type ou {@code type/sous-type}
     * @param forced les vitesses que les causes forcent par l'API
     * @param dimensionCap le plafond de la dimension
     */
    public static SpeedLimit resolve(OptionalDouble declared, Category category, Map<String, Double> file,
            Map<String, Double> forced, double dimensionCap) {
        Objects.requireNonNull(declared, "declared");
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(forced, "forced");
        double value = SpeedLimit.DEFAULT;
        Source source = Source.DEFAULT;
        if (declared.isPresent()) {
            value = declared.getAsDouble();
            source = Source.DEFINITION;
        }
        if (category != null) {
            Double subtype = category.subtypeKey() == null ? null : file.get(category.subtypeKey());
            Double type = file.get(category.type());
            if (subtype != null) {
                value = subtype;
                source = Source.CONFIG_SUBTYPE;
            } else if (type != null) {
                value = type;
                source = Source.CONFIG_TYPE;
            }
        }
        if (!forced.isEmpty()) {
            value = forced.values().stream().mapToDouble(Double::doubleValue).min().orElseThrow();
            source = Source.API;
        }
        if (dimensionCap < value) {
            value = dimensionCap;
            source = Source.DIMENSION;
        }
        return new SpeedLimit(value, source, forced);
    }
}
