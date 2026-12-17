package dev.axion.net;

/**
 * La quantification de chaque champ d'un snapshot, déclarée ici et nulle part ailleurs (R-1660,
 * ADR-150 D6).
 *
 * <p>Les deltas se calculent sur les entiers qui en sortent, jamais sur des flottants : client et serveur
 * reconstituent la même valeur au bit près.
 */
public final class Quantization {

    /** Position : pas de 1/1024 de bloc (21.5). */
    public static final int POSITION_STEPS_PER_BLOCK = 1024;

    /**
     * Vitesse linéaire : la pleine échelle des pas, en m/s, portée par 32 767 pas (9,2 mm/s le pas). Ce n'est plus une borne
     * physique (ADR-211 D7) : une composante au-delà part en {@code float} dans la section des vitesses larges du snapshot,
     * et la vitesse maximale d'une assembly se lit par {@code Assembly.speedLimit()}.
     */
    public static final float MAX_LINEAR_VELOCITY = 300f;

    /** Vitesse angulaire : la borne de R-180, en rad/s, portée par 32 767 pas. */
    public static final float MAX_ANGULAR_VELOCITY = 100f;

    /** Emprise relative à la position : pas de 1/256 de bloc (ADR-150 D6). */
    public static final int BOUNDS_STEPS_PER_BLOCK = 256;

    private static final int I16_STEPS = Short.MAX_VALUE;

    private Quantization() {
        throw new AssertionError("non instanciable");
    }

    /**
     * @param blocks coordonnée, en blocs, finie
     * @return la coordonnée quantifiée
     */
    public static long position(double blocks) {
        return Math.round(blocks * POSITION_STEPS_PER_BLOCK);
    }

    /**
     * @param steps coordonnée quantifiée
     * @return la coordonnée, en blocs
     */
    public static double position(long steps) {
        return (double) steps / POSITION_STEPS_PER_BLOCK;
    }

    /**
     * @param metresPerSecond composante de vitesse linéaire ; au-delà de la pleine échelle, le pas est borné, la vitesse
     *     voyageant alors entière ({@link #beyondLinearScale})
     * @return la composante quantifiée
     */
    public static short linear(float metresPerSecond) {
        return clamp(metresPerSecond * (I16_STEPS / MAX_LINEAR_VELOCITY));
    }

    /**
     * {@return vrai si une composante de la vitesse linéaire sort de la pleine échelle des pas (ADR-211 D7)} Elle voyage
     * alors en {@code float}, sans perte.
     *
     * @param linear les trois composantes, en m/s, finies
     */
    public static boolean beyondLinearScale(float[] linear) {
        return Math.abs(linear[0]) > MAX_LINEAR_VELOCITY || Math.abs(linear[1]) > MAX_LINEAR_VELOCITY
                || Math.abs(linear[2]) > MAX_LINEAR_VELOCITY;
    }

    /**
     * @param steps composante quantifiée
     * @return la composante, en m/s
     */
    public static float linear(short steps) {
        return steps * (MAX_LINEAR_VELOCITY / I16_STEPS);
    }

    /**
     * @param radiansPerSecond composante de vitesse angulaire, bornée au-delà de la borne
     * @return la composante quantifiée
     */
    public static short angular(float radiansPerSecond) {
        return clamp(radiansPerSecond * (I16_STEPS / MAX_ANGULAR_VELOCITY));
    }

    /**
     * @param steps composante quantifiée
     * @return la composante, en rad/s
     */
    public static float angular(short steps) {
        return steps * (MAX_ANGULAR_VELOCITY / I16_STEPS);
    }

    /**
     * Le coin minimal d'une emprise, arrondi vers le bas : quantifiée, l'emprise ne rétrécit jamais.
     *
     * @param blocks coordonnée relative à la position, en blocs
     * @return la coordonnée quantifiée, bornée à ±127,99 blocs
     */
    public static short boundsMin(float blocks) {
        return clamp((float) Math.floor(blocks * BOUNDS_STEPS_PER_BLOCK));
    }

    /**
     * Le coin maximal d'une emprise, arrondi vers le haut.
     *
     * @param blocks coordonnée relative à la position, en blocs
     * @return la coordonnée quantifiée, bornée à ±127,99 blocs
     */
    public static short boundsMax(float blocks) {
        return clamp((float) Math.ceil(blocks * BOUNDS_STEPS_PER_BLOCK));
    }

    /**
     * @param steps coordonnée d'emprise quantifiée
     * @return la coordonnée, en blocs
     */
    public static float bounds(short steps) {
        return (float) steps / BOUNDS_STEPS_PER_BLOCK;
    }

    /** L'échelle effective des distances d'une assembly (ADR-207 D5) : la plus grande que la dimension permette. */
    public static final float MAX_DISTANCE_SCALE = 10_000f;

    /** Pas du code d'une échelle effective : 65 535 pas régulièrement répartis en logarithme, de 1 à 10 000. */
    private static final int SCALE_STEPS = 0xFFFF;

    /**
     * Le code d'une échelle effective des distances : son logarithme, de 1 (code 0) à {@link #MAX_DISTANCE_SCALE} (code
     * 65 535), au pas de 0,014 % ; un échelle de 1, ou que la précision ne distingue pas de 1, n'a pas de code.
     *
     * @param scale l'échelle, au moins 1 ; au-delà de la borne, la borne
     * @return le code, de 0 à 65 535 ; 0 si l'échelle est de 1
     */
    public static int distanceScaleCode(float scale) {
        if (!(scale > 1f)) {
            return 0;
        }
        double fraction = Math.log(Math.min(scale, MAX_DISTANCE_SCALE)) / Math.log(MAX_DISTANCE_SCALE);
        return (int) Math.round(fraction * SCALE_STEPS);
    }

    /**
     * @param code code d'une échelle effective, de 0 à 65 535
     * @return l'échelle, de 1 à {@link #MAX_DISTANCE_SCALE}
     */
    public static float distanceScale(int code) {
        if (code <= 0) {
            return 1f;
        }
        return (float) Math.exp((double) code / SCALE_STEPS * Math.log(MAX_DISTANCE_SCALE));
    }

    private static short clamp(float steps) {
        return (short) Math.max(-I16_STEPS, Math.min(I16_STEPS, Math.round(steps)));
    }
}
