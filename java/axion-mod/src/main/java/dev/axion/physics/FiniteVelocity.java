package dev.axion.physics;

/**
 * Une vitesse qu'un mod impose par l'API (ADR-211 D10, CAP-114), telle que le natif la recevra : trois {@code float}.
 */
public final class FiniteVelocity {

    private FiniteVelocity() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * {@return la vitesse en {@code float}, refusée si une composante n'est pas finie}
     *
     * @param x composante x
     * @param y composante y
     * @param z composante z
     * @param what ce qui l'impose, pour le message
     * @throws IllegalArgumentException si une composante n'est pas finie
     */
    public static float[] floats(double x, double y, double z, String what) {
        // Jugée après la conversion : 1e300, fini en double, devient l'infini en float.
        float[] out = {(float) x, (float) y, (float) z};
        if (!Float.isFinite(out[0]) || !Float.isFinite(out[1]) || !Float.isFinite(out[2])) {
            throw new IllegalArgumentException(what + " : composante non finie en float (" + x + ", " + y + ", " + z
                    + ")");
        }
        return out;
    }
}
