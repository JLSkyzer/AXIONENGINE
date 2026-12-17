package dev.axion.definition;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DimensionEnvironment.Air;
import dev.axion.api.physics.DimensionEnvironment.Gusts;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Lit le bloc {@code environment} d'une dimension (ADR-214 D1), le même dans ses deux sources écrites : le fichier
 * {@code axion/dimensions/<chemin>.json} d'un mod et la table {@code [dimensions."<ns>:<chemin>".environment]} du
 * fichier de surcharges du serveur. L'arbre lu est fait de {@link Map}, de {@link List} et de {@link Number} ; chaque
 * source y ramène le sien.
 *
 * <pre>
 * "environment": {
 *   "gravity": [0, -9.81, 0],
 *   "wind": [3.0, 0, -1.5],
 *   "air": { "density": 1.225, "reference_y": 63, "scale_height": 8500, "temperature": 288.15 },
 *   "gusts": { "amplitude": 4.0, "length": 48, "period": 6, "vertical": 0.3, "seed": 7 }
 * }
 * </pre>
 *
 * <p>Chaque champ est facultatif ; un {@code air} vide est l'air standard avec l'altitude
 * ({@link Air#STANDARD}), chacun de ses champs remplaçant celui-là. Les rafales (ADR-214 D2) exigent {@code amplitude},
 * {@code length} et {@code period} ; {@code vertical} vaut 0 et {@code seed} 0 sans eux. Une faute refuse tout le bloc,
 * le champ nommé.
 */
public final class EnvironmentSpec {

    /** Les clés du bloc. */
    public static final Set<String> KEYS = Set.of("gravity", "wind", "air", "gusts");

    /** Les clés de {@code gusts}. */
    public static final Set<String> GUST_KEYS = Set.of("amplitude", "length", "period", "vertical", "seed");

    /** Les clés de {@code air}. */
    public static final Set<String> AIR_KEYS = Set.of("density", "reference_y", "scale_height", "temperature");

    private EnvironmentSpec() {}

    /** Une faute, au chemin de son champ. */
    public static final class Refusal extends Exception {
        private static final long serialVersionUID = 1L;
        private final String path;

        Refusal(String path, String message) {
            super(message);
            this.path = path;
        }

        /** {@return le chemin du champ fautif} */
        public String path() {
            return path;
        }
    }

    /**
     * {@return l'environnement que déclare un bloc}
     *
     * @param tree le bloc : une {@link Map} de clés en chaînes
     * @param path son chemin, pour nommer une faute ({@code $.environment}, {@code dimensions."x:y".environment})
     * @throws Refusal sur une clé inconnue, une valeur mal typée ou hors bornes
     */
    public static DimensionEnvironment parse(Object tree, String path) throws Refusal {
        Map<?, ?> block = table(tree, path);
        Vector gravity = null;
        Vector wind = null;
        Air air = null;
        Gusts gusts = null;
        for (Map.Entry<?, ?> entry : block.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String at = path + "." + key;
            switch (key) {
                case "gravity" -> gravity = vector(entry.getValue(), at);
                case "wind" -> wind = vector(entry.getValue(), at);
                case "air" -> air = air(entry.getValue(), at);
                case "gusts" -> gusts = gusts(entry.getValue(), at);
                default -> throw new Refusal(at, "champ inconnu ; admis : " + String.join(", ", new TreeSet<>(KEYS)));
            }
        }
        try {
            return new DimensionEnvironment(gravity, wind, air, gusts);
        } catch (IllegalArgumentException refused) {
            throw named(path, refused);
        }
    }

    private static Air air(Object value, String path) throws Refusal {
        Map<?, ?> block = table(value, path);
        double density = Air.STANDARD.density();
        double referenceY = Air.STANDARD.referenceY();
        double scaleHeight = Air.STANDARD.scaleHeight();
        double temperature = Air.STANDARD.temperature();
        for (Map.Entry<?, ?> entry : block.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String at = path + "." + key;
            double number = number(entry.getValue(), at);
            switch (key) {
                case "density" -> density = number;
                case "reference_y" -> referenceY = number;
                case "scale_height" -> scaleHeight = number;
                case "temperature" -> temperature = number;
                default -> throw new Refusal(at, "champ inconnu ; admis : "
                        + String.join(", ", new TreeSet<>(AIR_KEYS)));
            }
        }
        try {
            return new Air(density, referenceY, scaleHeight, temperature);
        } catch (IllegalArgumentException refused) {
            throw named(path, refused);
        }
    }

    private static Gusts gusts(Object value, String path) throws Refusal {
        Map<?, ?> block = table(value, path);
        double[] fields = {Double.NaN, Double.NaN, Double.NaN, 0};
        long seed = 0;
        for (Map.Entry<?, ?> entry : block.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String at = path + "." + key;
            switch (key) {
                case "amplitude" -> fields[0] = number(entry.getValue(), at);
                case "length" -> fields[1] = number(entry.getValue(), at);
                case "period" -> fields[2] = number(entry.getValue(), at);
                case "vertical" -> fields[3] = number(entry.getValue(), at);
                case "seed" -> {
                    double number = number(entry.getValue(), at);
                    if (number != Math.rint(number) || number < 0 || number > 0xFFFF_FFFFL) {
                        throw new Refusal(at, "un entier de 0 à 4294967295 attendu");
                    }
                    seed = (long) number;
                }
                default -> throw new Refusal(at, "champ inconnu ; admis : "
                        + String.join(", ", new TreeSet<>(GUST_KEYS)));
            }
        }
        String[] required = {"amplitude", "length", "period"};
        for (int i = 0; i < required.length; i++) {
            if (Double.isNaN(fields[i])) {
                throw new Refusal(path + "." + required[i], "champ obligatoire");
            }
        }
        try {
            return new Gusts(fields[0], fields[1], fields[2], fields[3], (int) seed);
        } catch (IllegalArgumentException refused) {
            throw named(path, refused);
        }
    }

    private static Vector vector(Object value, String path) throws Refusal {
        if (!(value instanceof List<?> list) || list.size() != 3) {
            throw new Refusal(path, "un vecteur de trois nombres attendu, [x, y, z]");
        }
        double x = number(list.get(0), path + "[0]");
        double y = number(list.get(1), path + "[1]");
        double z = number(list.get(2), path + "[2]");
        if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) {
            throw new Refusal(path, "composantes non finies");
        }
        return new Vector(x, y, z);
    }

    private static double number(Object value, String path) throws Refusal {
        if (!(value instanceof Number number)) {
            throw new Refusal(path, "nombre attendu");
        }
        return number.doubleValue();
    }

    private static Map<?, ?> table(Object value, String path) throws Refusal {
        if (!(value instanceof Map<?, ?> map)) {
            throw new Refusal(path, "un objet attendu");
        }
        return map;
    }

    /** Un refus d'un constructeur de l'API, « champ : message », porté au chemin de son champ. */
    private static Refusal named(String path, IllegalArgumentException refused) {
        String message = refused.getMessage();
        int colon = message.indexOf(" : ");
        return colon < 0 ? new Refusal(path, message)
                : new Refusal(path + "." + message.substring(0, colon), message.substring(colon + 3));
    }
}
