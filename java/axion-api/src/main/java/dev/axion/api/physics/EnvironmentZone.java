package dev.axion.api.physics;

import dev.axion.api.Experimental;
import dev.axion.api.physics.DimensionEnvironment.Gusts;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Une zone d'environnement qu'un mod déclare dans une dimension (ADR-214 D3, CAP-95) : une boîte, une sphère ou toute la
 * dimension, avec un fondu en bord, qui change ce que la physique y lit — vent, rafales, densité et température de
 * l'air, gravité (ADR-220 D1), pluie, mouillé et adhérence du sol. Un mod de météo ou de saisons déclare des zones ; il
 * ne calcule pas les forces : le moteur les échantillonne au point de chaque force, au serveur comme au client qui prédit,
 * même si ce client n'a pas le mod.
 *
 * <p>Chaque valeur est une <b>cause</b> (CAP-39) : les zones qui couvrent un point s'appliquent par priorité croissante,
 * puis par identifiant, chacune selon son opération, pondérée par son poids au point — 0 hors de la zone, 1 au-delà du
 * fondu, linéaire entre les deux. Chaque zone se retire seule ({@link EnvironmentZones#remove}) ; {@code /axion env}
 * montre au point ce que chacune y fait. La pluie et le mouillé sont le plus fort que les zones donnent, pondéré.
 *
 * <p>Les joueurs ne sont pas touchés par la gravité d'une zone : la gravité centrée sur un astre et celle des joueurs
 * sont CAP-66 (M14).
 *
 * @param id l'identifiant, {@code <ns>:<chemin>} : le mod qui déclare la zone est son espace de noms
 * @param shape la forme
 * @param min le coin bas d'une boîte, le centre d'une sphère ; {@link Vector#ZERO} pour toute la dimension
 * @param max le coin haut d'une boîte ; {@code (rayon, 0, 0)} pour une sphère ; {@link Vector#ZERO} pour toute la
 *     dimension
 * @param fade la largeur du fondu en bord, en blocs, positive ou nulle
 * @param priority la priorité : une plus haute s'applique après, sur ce que les autres ont fait
 * @param wind le vent, ou {@code null}
 * @param gravity la gravité, ou {@code null}
 * @param airDensity la masse volumique de l'air, ou {@code null}
 * @param airTemperature la température de l'air, ou {@code null}
 * @param grip le facteur d'adhérence du sol, ou {@code null}
 * @param gusts des rafales qui remplacent celles de la dimension, ou {@code null}
 * @param rain la pluie, de 0 à 1, ou {@code null}
 * @param wet le mouillé du sol, de 0 à 1, ou {@code null}
 */
@Experimental
public record EnvironmentZone(String id, Shape shape, Vector min, Vector max, double fade, int priority,
        VectorEffect wind, VectorEffect gravity, ScalarEffect airDensity, ScalarEffect airTemperature, ScalarEffect grip,
        Gusts gusts, Double rain, Double wet) {

    /** Le plus grand vent qu'une zone porte, en m/s (ADR-214 D3). */
    public static final double MAX_WIND = 1.0e4;
    /** La plus grande gravité qu'une zone porte, en m/s² : la borne de {@code physics.gravity}. */
    public static final double MAX_GRAVITY = 50;
    /** La plus grande densité ou température qu'une zone porte. */
    public static final double MAX_VALUE = 1.0e4;
    /** Le plus grand facteur d'adhérence (ADR-214 D3). */
    public static final double MAX_GRIP = 4;

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    /** La forme d'une zone. */
    public enum Shape {
        /** Une boîte alignée sur les axes du monde. */
        BOX,
        /** Une sphère. */
        SPHERE,
        /** Toute la dimension. */
        DIMENSION
    }

    /** Comment une zone change une valeur. */
    public enum Operation {
        /** La valeur devient celle de la zone. */
        REPLACE,
        /** La valeur de la zone s'ajoute. */
        ADD,
        /** La valeur est multipliée par celle de la zone (composante par composante pour un vecteur). */
        MULTIPLY
    }

    /**
     * Un effet sur un vecteur.
     *
     * @param value la valeur de la zone
     * @param operation son opération
     */
    public record VectorEffect(Vector value, Operation operation) {

        /**
         * Valide.
         *
         * @param value la valeur
         * @param operation l'opération
         */
        public VectorEffect {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(operation, "operation");
        }
    }

    /**
     * Un effet sur un scalaire.
     *
     * @param value la valeur de la zone
     * @param operation son opération
     */
    public record ScalarEffect(double value, Operation operation) {

        /**
         * Valide.
         *
         * @param value la valeur
         * @param operation l'opération
         */
        public ScalarEffect {
            Objects.requireNonNull(operation, "operation");
        }
    }

    /**
     * Valide la zone (ADR-214 D3, « Bornes »).
     *
     * @param id l'identifiant
     * @param shape la forme
     * @param min le premier point
     * @param max le second point
     * @param fade le fondu
     * @param priority la priorité
     * @param wind le vent
     * @param gravity la gravité
     * @param airDensity la densité
     * @param airTemperature la température
     * @param grip l'adhérence
     * @param gusts les rafales
     * @param rain la pluie
     * @param wet le mouillé
     * @throws IllegalArgumentException hors bornes ; le message nomme la zone, son mod et le champ
     */
    public EnvironmentZone {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(shape, "shape");
        Objects.requireNonNull(min, "min");
        Objects.requireNonNull(max, "max");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("zone « " + id + " » : identifiant <ns>:<chemin> attendu");
        }
        String who = "zone « " + id + " » du mod " + id.substring(0, id.indexOf(':')) + " : ";
        if (shape == Shape.BOX && !(min.x() <= max.x() && min.y() <= max.y() && min.z() <= max.z())) {
            throw new IllegalArgumentException(who + "min doit être sous max sur chaque axe");
        }
        if (shape == Shape.SPHERE && !(max.x() > 0)) {
            throw new IllegalArgumentException(who + "le rayon doit être strictement positif");
        }
        if (!(fade >= 0 && Double.isFinite(fade))) {
            throw new IllegalArgumentException(who + "fade " + fade + " n'est pas une largeur positive");
        }
        if (wind != null && !(wind.value().length() <= MAX_WIND)) {
            throw new IllegalArgumentException(who + "wind au-delà de " + (long) MAX_WIND + " m/s");
        }
        if (gravity != null && !(gravity.value().length() <= MAX_GRAVITY)) {
            throw new IllegalArgumentException(who + "gravity au-delà de " + (long) MAX_GRAVITY + " m/s²");
        }
        if (airDensity != null && !(airDensity.value() >= 0 && airDensity.value() <= MAX_VALUE)) {
            throw new IllegalArgumentException(who + "air_density " + airDensity.value() + " hors de [0 ; "
                    + (long) MAX_VALUE + "]");
        }
        if (airTemperature != null && !(Math.abs(airTemperature.value()) <= MAX_VALUE
                && (airTemperature.operation() != Operation.REPLACE || airTemperature.value() > 0))) {
            throw new IllegalArgumentException(who + "air_temperature " + airTemperature.value() + " hors de ]0 ; "
                    + (long) MAX_VALUE + "]");
        }
        if (grip != null && !(grip.value() >= 0 && grip.value() <= MAX_GRIP)) {
            throw new IllegalArgumentException(who + "grip " + grip.value() + " hors de [0 ; " + (long) MAX_GRIP + "]");
        }
        if (rain != null && !(rain >= 0 && rain <= 1)) {
            throw new IllegalArgumentException(who + "rain " + rain + " hors de [0 ; 1]");
        }
        if (wet != null && !(wet >= 0 && wet <= 1)) {
            throw new IllegalArgumentException(who + "wet " + wet + " hors de [0 ; 1]");
        }
    }

    /**
     * {@return une boîte sans effet, que les méthodes {@code with…} garnissent}
     *
     * @param id l'identifiant, {@code <ns>:<chemin>}
     * @param min le coin bas, en blocs du monde
     * @param max le coin haut
     */
    public static EnvironmentZone box(String id, Vector min, Vector max) {
        return new EnvironmentZone(id, Shape.BOX, min, max, 0, 0, null, null, null, null, null, null, null, null);
    }

    /**
     * {@return une sphère sans effet}
     *
     * @param id l'identifiant, {@code <ns>:<chemin>}
     * @param center son centre, en blocs du monde
     * @param radius son rayon, en blocs
     */
    public static EnvironmentZone sphere(String id, Vector center, double radius) {
        return new EnvironmentZone(id, Shape.SPHERE, center, new Vector(radius, 0, 0), 0, 0, null, null, null, null,
                null, null, null, null);
    }

    /**
     * {@return une zone qui couvre toute la dimension, sans effet}
     *
     * @param id l'identifiant, {@code <ns>:<chemin>}
     */
    public static EnvironmentZone dimension(String id) {
        return new EnvironmentZone(id, Shape.DIMENSION, Vector.ZERO, Vector.ZERO, 0, 0, null, null, null, null, null,
                null, null, null);
    }

    /** {@return le mod qui déclare la zone : l'espace de noms de son identifiant} */
    public String mod() {
        return id.substring(0, id.indexOf(':'));
    }

    /**
     * {@return cette zone, ce fondu en plus}
     *
     * @param value le fondu, en blocs
     */
    public EnvironmentZone fade(double value) {
        return new EnvironmentZone(id, shape, min, max, value, priority, wind, gravity, airDensity, airTemperature, grip,
                gusts, rain, wet);
    }

    /**
     * {@return cette zone, cette priorité en plus}
     *
     * @param value la priorité
     */
    public EnvironmentZone priority(int value) {
        return new EnvironmentZone(id, shape, min, max, fade, value, wind, gravity, airDensity, airTemperature, grip,
                gusts, rain, wet);
    }

    /**
     * {@return cette zone, ce vent en plus}
     *
     * @param value le vent, en m/s
     * @param operation son opération
     */
    public EnvironmentZone wind(Vector value, Operation operation) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, new VectorEffect(value, operation), gravity,
                airDensity, airTemperature, grip, gusts, rain, wet);
    }

    /**
     * {@return cette zone, cette gravité en plus}
     *
     * @param value la gravité, en m/s²
     * @param operation son opération
     */
    public EnvironmentZone gravity(Vector value, Operation operation) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, wind, new VectorEffect(value, operation),
                airDensity, airTemperature, grip, gusts, rain, wet);
    }

    /**
     * {@return cette zone, cette densité en plus}
     *
     * @param value la densité, en kg/m³
     * @param operation son opération
     */
    public EnvironmentZone airDensity(double value, Operation operation) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, wind, gravity, new ScalarEffect(value, operation),
                airTemperature, grip, gusts, rain, wet);
    }

    /**
     * {@return cette zone, cette température en plus}
     *
     * @param value la température, en K
     * @param operation son opération
     */
    public EnvironmentZone airTemperature(double value, Operation operation) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, wind, gravity, airDensity,
                new ScalarEffect(value, operation), grip, gusts, rain, wet);
    }

    /**
     * {@return cette zone, cette adhérence en plus}
     *
     * @param value le facteur d'adhérence
     * @param operation son opération
     */
    public EnvironmentZone grip(double value, Operation operation) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, wind, gravity, airDensity, airTemperature,
                new ScalarEffect(value, operation), gusts, rain, wet);
    }

    /**
     * {@return cette zone, ces rafales en plus}
     *
     * @param value les rafales
     */
    public EnvironmentZone gusts(Gusts value) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, wind, gravity, airDensity, airTemperature, grip,
                value, rain, wet);
    }

    /**
     * {@return cette zone, cette pluie en plus}
     *
     * @param value la pluie, de 0 à 1
     */
    public EnvironmentZone rain(double value) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, wind, gravity, airDensity, airTemperature, grip,
                gusts, value, wet);
    }

    /**
     * {@return cette zone, ce mouillé en plus}
     *
     * @param value le mouillé du sol, de 0 à 1
     */
    public EnvironmentZone wet(double value) {
        return new EnvironmentZone(id, shape, min, max, fade, priority, wind, gravity, airDensity, airTemperature, grip,
                gusts, rain, value);
    }

    /**
     * {@return le poids de la zone en un point : 0 dehors, 1 au-delà du fondu, linéaire entre les deux}
     *
     * @param x position x, en blocs du monde
     * @param y position y
     * @param z position z
     */
    public double weight(double x, double y, double z) {
        double inside = switch (shape) {
            case DIMENSION -> Double.POSITIVE_INFINITY;
            case BOX -> Math.min(Math.min(Math.min(x - min.x(), max.x() - x), Math.min(y - min.y(), max.y() - y)),
                    Math.min(z - min.z(), max.z() - z));
            case SPHERE -> max.x() - Math.sqrt((x - min.x()) * (x - min.x()) + (y - min.y()) * (y - min.y())
                    + (z - min.z()) * (z - min.z()));
        };
        if (inside < 0) {
            return 0;
        }
        return fade <= 0 || inside >= fade ? 1 : inside / fade;
    }

    /**
     * {@return une opération appliquée à un scalaire, au poids de la zone}
     *
     * @param operation l'opération
     * @param value la valeur avant la zone
     * @param zone la valeur de la zone
     * @param weight le poids, de 0 à 1
     */
    public static double apply(Operation operation, double value, double zone, double weight) {
        return switch (operation) {
            case REPLACE -> weight >= 1 ? zone : value + (zone - value) * weight;
            case ADD -> value + zone * weight;
            case MULTIPLY -> value * (1 + (zone - 1) * weight);
        };
    }
}
