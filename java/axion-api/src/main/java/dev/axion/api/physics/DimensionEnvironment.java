package dev.axion.api.physics;

import dev.axion.api.Experimental;
import java.util.Objects;

/**
 * L'environnement d'une dimension (ADR-214 D1, CAP-83) : sa gravité, son vent et son air. Chaque champ est
 * facultatif : {@code null} veut dire que celui qui le déclare n'en dit rien, et que la source suivante, ou la valeur
 * par défaut, parle (la gravité de {@code physics.gravity}, aucun vent, l'air standard partout).
 *
 * <p>Les assemblies de la dimension en subissent toute la physique : la gravité les tire, le vent les pousse par leur
 * traînée et leurs surfaces, et la densité de l'air, lue <b>au point</b> de chaque force, règle traînée, portance et
 * appui. Les joueurs n'en sont pas touchés (CAP-66, M14).
 *
 * @param gravity la gravité, en m/s², de norme au plus {@value #MAX_GRAVITY} ; {@code null} : celle de
 *     {@code physics.gravity}
 * @param wind le vent, en m/s, de norme au plus {@value #MAX_WIND} ; {@code null} : aucun
 * @param air l'air ; {@code null} : l'air standard, {@value Air#STANDARD_DENSITY} kg/m³ à toute altitude
 */
@Experimental
public record DimensionEnvironment(Vector gravity, Vector wind, Air air) {

    /** La plus grande norme de gravité acceptée, en m/s² : la borne de {@code physics.gravity}. */
    public static final double MAX_GRAVITY = 50;

    /** La plus grande vitesse de vent acceptée, en m/s (ADR-214 D3, « Bornes »). */
    public static final double MAX_WIND = 1.0e4;

    /** Un environnement qui ne dit rien. */
    public static final DimensionEnvironment NONE = new DimensionEnvironment(null, null, null);

    /**
     * Valide les bornes.
     *
     * @param gravity la gravité, ou {@code null}
     * @param wind le vent, ou {@code null}
     * @param air l'air, ou {@code null}
     * @throws IllegalArgumentException si la gravité ou le vent passe sa borne ; le message nomme le champ
     */
    public DimensionEnvironment {
        if (gravity != null && !(gravity.length() <= MAX_GRAVITY)) {
            throw new IllegalArgumentException("gravity : norme " + gravity.length() + " m/s² au-delà de "
                    + (long) MAX_GRAVITY);
        }
        if (wind != null && !(wind.length() <= MAX_WIND)) {
            throw new IllegalArgumentException("wind : " + wind.length() + " m/s au-delà de " + (long) MAX_WIND);
        }
    }

    /** {@return vrai si aucun champ n'est dit} */
    public boolean isNone() {
        return gravity == null && wind == null && air == null;
    }

    /**
     * {@return cet environnement, sa gravité remplacée}
     *
     * @param value la gravité, ou {@code null}
     */
    public DimensionEnvironment withGravity(Vector value) {
        return new DimensionEnvironment(value, wind, air);
    }

    /**
     * {@return cet environnement, son vent remplacé}
     *
     * @param value le vent, ou {@code null}
     */
    public DimensionEnvironment withWind(Vector value) {
        return new DimensionEnvironment(gravity, value, air);
    }

    /**
     * {@return cet environnement, son air remplacé}
     *
     * @param value l'air, ou {@code null}
     */
    public DimensionEnvironment withAir(Air value) {
        return new DimensionEnvironment(gravity, wind, value);
    }

    /**
     * Un vecteur du monde, en unités de son champ.
     *
     * @param x composante x
     * @param y composante y
     * @param z composante z
     */
    public record Vector(double x, double y, double z) {

        /** Le vecteur nul. */
        public static final Vector ZERO = new Vector(0, 0, 0);

        /**
         * Refuse une composante non finie.
         *
         * @param x composante x
         * @param y composante y
         * @param z composante z
         * @throws IllegalArgumentException si une composante n'est pas finie
         */
        public Vector {
            if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) {
                throw new IllegalArgumentException("composantes non finies (" + x + ", " + y + ", " + z + ")");
            }
        }

        /** {@return sa norme} */
        public double length() {
            return Math.sqrt(x * x + y * y + z * z);
        }
    }

    /**
     * L'air d'une dimension (ADR-214 D1) : {@code ρ(y) = density · exp(−(y − referenceY) / scaleHeight)}, {@code y} en
     * blocs du monde (1 bloc = 1 m). {@link #temperature()} est la température au niveau de référence, sans gradient.
     *
     * @param density masse volumique au niveau de référence, en kg/m³, de 0 à {@value #MAX_VALUE}
     * @param referenceY altitude de référence, en blocs
     * @param scaleHeight hauteur d'échelle, en blocs, strictement positive
     * @param temperature température de l'air, en K, dans ]0 ; {@value #MAX_VALUE}]
     */
    public record Air(double density, double referenceY, double scaleHeight, double temperature) {

        /** Masse volumique de l'air standard au niveau de la mer, en kg/m³. */
        public static final double STANDARD_DENSITY = 1.225;

        /** Altitude de référence par défaut : le niveau de la mer de Minecraft, en blocs. */
        public static final double DEFAULT_REFERENCE_Y = 63;

        /** Hauteur d'échelle par défaut : celle de l'atmosphère terrestre, 8 500 m (ADR-214 Q3). */
        public static final double DEFAULT_SCALE_HEIGHT = 8500;

        /** Température par défaut, 15 °C, en K. */
        public static final double DEFAULT_TEMPERATURE = 288.15;

        /** Borne haute de la densité et de la température (ADR-214 D3, « Bornes »). */
        public static final double MAX_VALUE = 1.0e4;

        /** L'air standard, avec l'altitude : ce qu'un {@code "air": {}} déclare. */
        public static final Air STANDARD =
                new Air(STANDARD_DENSITY, DEFAULT_REFERENCE_Y, DEFAULT_SCALE_HEIGHT, DEFAULT_TEMPERATURE);

        /**
         * Valide les bornes.
         *
         * @param density masse volumique au niveau de référence
         * @param referenceY altitude de référence
         * @param scaleHeight hauteur d'échelle
         * @param temperature température
         * @throws IllegalArgumentException hors bornes ; le message nomme le champ
         */
        public Air {
            if (!(density >= 0 && density <= MAX_VALUE)) {
                throw new IllegalArgumentException("density : " + density + " kg/m³ hors de [0 ; "
                        + (long) MAX_VALUE + "]");
            }
            if (!Double.isFinite(referenceY)) {
                throw new IllegalArgumentException("reference_y : " + referenceY + " n'est pas fini");
            }
            if (!(scaleHeight > 0 && Double.isFinite(scaleHeight))) {
                throw new IllegalArgumentException("scale_height : " + scaleHeight + " n'est pas strictement positif");
            }
            if (!(temperature > 0 && temperature <= MAX_VALUE)) {
                throw new IllegalArgumentException("temperature : " + temperature + " K hors de ]0 ; "
                        + (long) MAX_VALUE + "]");
            }
        }

        /**
         * {@return la masse volumique à une altitude, en kg/m³} En {@code double} : la valeur que lit un tableau de
         * bord ; la physique la calcule au natif, en {@code f32}, à l'arrondi près.
         *
         * @param y l'altitude, en blocs du monde
         */
        public double densityAt(double y) {
            return density * StrictMath.exp(-(y - referenceY) / scaleHeight);
        }
    }

    /**
     * {@return l'environnement de la dimension, champ par champ : celui de {@code this} s'il le dit, sinon celui de
     * {@code weaker}}
     *
     * @param weaker la source plus faible
     */
    public DimensionEnvironment orElse(DimensionEnvironment weaker) {
        Objects.requireNonNull(weaker, "weaker");
        return new DimensionEnvironment(gravity != null ? gravity : weaker.gravity,
                wind != null ? wind : weaker.wind, air != null ? air : weaker.air);
    }
}
