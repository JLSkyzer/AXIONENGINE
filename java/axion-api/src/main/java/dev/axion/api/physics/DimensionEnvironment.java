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
 * @param gusts les rafales (ADR-214 D2) ; {@code null} : aucune
 */
@Experimental
public record DimensionEnvironment(Vector gravity, Vector wind, Air air, Gusts gusts) {

    /** La plus grande norme de gravité acceptée, en m/s² : la borne de {@code physics.gravity}. */
    public static final double MAX_GRAVITY = 50;

    /** La plus grande vitesse de vent acceptée, en m/s (ADR-214 D3, « Bornes »). */
    public static final double MAX_WIND = 1.0e4;

    /** Un environnement qui ne dit rien. */
    public static final DimensionEnvironment NONE = new DimensionEnvironment(null, null, null, null);

    /**
     * Valide les bornes.
     *
     * @param gravity la gravité, ou {@code null}
     * @param wind le vent, ou {@code null}
     * @param air l'air, ou {@code null}
     * @param gusts les rafales, ou {@code null}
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

    /**
     * Un environnement sans rafales.
     *
     * @param gravity la gravité, ou {@code null}
     * @param wind le vent, ou {@code null}
     * @param air l'air, ou {@code null}
     */
    public DimensionEnvironment(Vector gravity, Vector wind, Air air) {
        this(gravity, wind, air, null);
    }

    /** {@return vrai si aucun champ n'est dit} */
    public boolean isNone() {
        return gravity == null && wind == null && air == null && gusts == null;
    }

    /**
     * {@return cet environnement, sa gravité remplacée}
     *
     * @param value la gravité, ou {@code null}
     */
    public DimensionEnvironment withGravity(Vector value) {
        return new DimensionEnvironment(value, wind, air, gusts);
    }

    /**
     * {@return cet environnement, son vent remplacé}
     *
     * @param value le vent, ou {@code null}
     */
    public DimensionEnvironment withWind(Vector value) {
        return new DimensionEnvironment(gravity, value, air, gusts);
    }

    /**
     * {@return cet environnement, son air remplacé}
     *
     * @param value l'air, ou {@code null}
     */
    public DimensionEnvironment withAir(Air value) {
        return new DimensionEnvironment(gravity, wind, value, gusts);
    }

    /**
     * {@return cet environnement, ses rafales remplacées}
     *
     * @param value les rafales, ou {@code null}
     */
    public DimensionEnvironment withGusts(Gusts value) {
        return new DimensionEnvironment(gravity, wind, air, value);
    }

    /**
     * Les rafales d'une dimension (ADR-214 D2, CAP-89) : un bruit de valeurs sur un réseau entier de pas {@code length}
     * blocs dans l'espace et {@code period} secondes dans le temps, chaque sommet tirant un vecteur d'un hachage de la
     * graine et de ses coordonnées. Le vent d'un point est le vent de la dimension plus la rafale en ce point : une aile
     * qui traverse une rafale la sent d'un bout à l'autre. Le temps est celui du serveur, en ticks de 1/20 s : le monde
     * prédit d'un client retrouve la même rafale.
     *
     * @param amplitude la plus grande vitesse d'une rafale, en m/s, de 0 à {@value #MAX_VALUE}
     * @param length le pas du réseau dans l'espace, en blocs, dans ]0 ; {@value #MAX_VALUE}]
     * @param period le pas du réseau dans le temps, en secondes, dans ]0 ; {@value #MAX_VALUE}]
     * @param vertical la part verticale, de 0 (rafales horizontales) à 1
     * @param seed la graine, un entier de 32 bits
     */
    public record Gusts(double amplitude, double length, double period, double vertical, int seed) {

        /** Borne haute de l'amplitude et des deux pas. */
        public static final double MAX_VALUE = 1.0e4;

        /**
         * Valide les bornes.
         *
         * @param amplitude la plus grande vitesse
         * @param length le pas dans l'espace
         * @param period le pas dans le temps
         * @param vertical la part verticale
         * @param seed la graine
         * @throws IllegalArgumentException hors bornes ; le message nomme le champ
         */
        public Gusts {
            if (!(amplitude >= 0 && amplitude <= MAX_VALUE)) {
                throw new IllegalArgumentException("amplitude : " + amplitude + " m/s hors de [0 ; " + (long) MAX_VALUE
                        + "]");
            }
            if (!(length > 0 && length <= MAX_VALUE)) {
                throw new IllegalArgumentException("length : " + length + " blocs hors de ]0 ; " + (long) MAX_VALUE
                        + "]");
            }
            if (!(period > 0 && period <= MAX_VALUE)) {
                throw new IllegalArgumentException("period : " + period + " s hors de ]0 ; " + (long) MAX_VALUE + "]");
            }
            if (!(vertical >= 0 && vertical <= 1)) {
                throw new IllegalArgumentException("vertical : " + vertical + " hors de [0 ; 1]");
            }
        }

        /**
         * {@return la rafale en un point à un instant, en m/s} Le calcul du natif, en {@code double} : la valeur que lit
         * un tableau de bord ; la physique la calcule au natif, en {@code f32}, à l'arrondi près.
         *
         * @param x position x, en blocs du monde
         * @param y position y
         * @param z position z
         * @param time l'instant, en secondes du serveur ({@code tick / 20})
         */
        public Vector sample(double x, double y, double z, double time) {
            if (amplitude == 0) {
                return Vector.ZERO;
            }
            double[] fx = cell(x / length);
            double[] fy = cell(y / length);
            double[] fz = cell(z / length);
            double[] ft = cell(time / period);
            double[] weights = {smooth(fx[1]), smooth(fy[1]), smooth(fz[1]), smooth(ft[1])};
            double sx = 0;
            double sy = 0;
            double sz = 0;
            for (int corner = 0; corner < 16; corner++) {
                double weight = 1;
                for (int axis = 0; axis < 4; axis++) {
                    weight *= ((corner >> axis) & 1) == 0 ? 1 - weights[axis] : weights[axis];
                }
                long h = splitmix(Integer.toUnsignedLong(seed));
                h = splitmix(h ^ ((long) fx[0] + (corner & 1)));
                h = splitmix(h ^ ((long) fy[0] + ((corner >> 1) & 1)));
                h = splitmix(h ^ ((long) fz[0] + ((corner >> 2) & 1)));
                h = splitmix(h ^ ((long) ft[0] + ((corner >> 3) & 1)));
                sx += unit(h) * weight;
                sy += unit(h >>> 21) * weight;
                sz += unit(h >>> 42) * weight;
            }
            double vx = sx * amplitude;
            double vy = sy * amplitude * vertical;
            double vz = sz * amplitude;
            double norm = Math.sqrt(vx * vx + vy * vy + vz * vz);
            double factor = norm > amplitude ? amplitude / norm : 1;
            return new Vector(vx * factor, vy * factor, vz * factor);
        }

        private static double[] cell(double x) {
            double floor = Math.floor(x);
            return new double[] {floor, x - floor};
        }

        private static double smooth(double t) {
            return t * t * (3 - 2 * t);
        }

        private static long splitmix(long x) {
            x += 0x9E3779B97F4A7C15L;
            x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
            x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
            return x ^ (x >>> 31);
        }

        private static double unit(long bits) {
            long mask = (1L << 21) - 1;
            return (bits & mask) * (2.0 / mask) - 1.0;
        }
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
                wind != null ? wind : weaker.wind, air != null ? air : weaker.air,
                gusts != null ? gusts : weaker.gusts);
    }
}
