package dev.axion.physics;

/**
 * Où est, et à quelle vitesse va, un point posé sur un corps (ADR-178 D6, R-717) : la place et la vitesse que prend le
 * proxy d'une entité portée, au serveur comme dans le monde prédit du client. Logique pure, sans Forge.
 *
 * <p>Deux poses du corps à un tick d'intervalle donnent les deux : la position sur la plus récente, la vitesse par la
 * différence. La réponse tient en six valeurs — position puis vitesse, en m et en m/s.
 */
public final class CarriedMotion {

    /** Les ticks par seconde : deux poses se suivent d'un tick. */
    private static final double TICKS_PER_SECOND = 20.0;

    private CarriedMotion() {}

    /**
     * {@return la position du point sur la pose d'aujourd'hui, et sa vitesse depuis la pose du tick d'avant}
     *
     * @param now les poses d'aujourd'hui, à la queue leu leu ({@link BodyFrame#POSE})
     * @param before les poses du tick d'avant
     * @param body le rang du corps
     * @param local le point dans le repère du corps, trois valeurs
     */
    public static double[] between(double[] now, double[] before, int body, double[] local) {
        double[] here = BodyFrame.toWorld(now, body, local);
        double[] was = BodyFrame.toWorld(before, body, local);
        return new double[] {here[0], here[1], here[2], (here[0] - was[0]) * TICKS_PER_SECOND,
            (here[1] - was[1]) * TICKS_PER_SECOND, (here[2] - was[2]) * TICKS_PER_SECOND};
    }
}
