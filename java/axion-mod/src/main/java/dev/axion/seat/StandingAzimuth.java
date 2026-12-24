package dev.axion.seat;

/**
 * L'azimut du corps d'un occupant debout dans le repère de son siège (ADR-209, tranche 7) : l'écart, en degrés, du corps à
 * l'avant du siège, positif à droite. Logique pure, sans Forge.
 *
 * <p>Il ne dépend pas du cap du siège : au passage d'un pôle d'une boucle, où ce cap fait un demi-tour d'un coup, il ne
 * change pas. C'est donc lui qui se réplique, et non le lacet monde du corps.
 */
public final class StandingAzimuth {

    /** Les pas d'un tour, sur le fil : un octet, comme les angles des entités de Minecraft. */
    public static final int STEPS = 256;

    /** Le corps suit la tête au-delà de cet écart, en degrés : la règle de {@code LivingEntity.tickHeadTurn}. */
    static final float NECK = 50f;

    /** La part de l'écart qu'un corps rattrape à chaque tick pendant un coup, de la même méthode. */
    static final float SWING = 0.3f;

    private StandingAzimuth() {}

    /** {@return cet azimut en pas de 360/256 de degré, de 0 à 255} @param degrees un azimut fini, en degrés */
    public static int steps(float degrees) {
        return Math.round(degrees * STEPS / 360f) & (STEPS - 1);
    }

    /** {@return l'azimut de ces pas, dans [−180°, 180°[} @param steps des pas, de 0 à 255 */
    public static float degrees(int steps) {
        return (byte) steps * (360f / STEPS);
    }

    /** {@return cet angle ramené dans [−180°, 180°[} @param degrees un angle, en degrés */
    public static float wrap(float degrees) {
        float turned = degrees % 360f;
        return turned >= 180f ? turned - 360f : turned < -180f ? turned + 360f : turned;
    }

    /**
     * {@return l'angle à {@code part} du chemin de l'un à l'autre, par le plus court, dans [−180°, 180°[}
     *
     * @param from l'angle de départ, en degrés
     * @param to l'angle d'arrivée
     * @param part la part du chemin, de 0 à 1
     */
    public static float between(float from, float to, float part) {
        return wrap(from + part * wrap(to - from));
    }

    /**
     * {@return l'azimut d'un corps un tick plus tard, sa tête tournée de {@code head} dans le même repère} Ce que Minecraft
     * fait du lacet du corps dans le monde ({@code LivingEntity.tickHeadTurn}), fait dans le repère du siège : le corps
     * reste où il est, suit la tête au-delà de {@value #NECK}°, et se tourne vers elle pendant un coup.
     *
     * @param body l'azimut du corps, en degrés
     * @param head celui de la tête
     * @param swinging vrai pendant un coup
     */
    public static float follow(float body, float head, boolean swinging) {
        float turned = swinging ? body + SWING * wrap(head - body) : body;
        float gap = wrap(head - turned);
        return wrap(Math.abs(gap) > NECK ? turned + gap - Math.signum(gap) * NECK : turned);
    }
}
