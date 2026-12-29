package dev.axion.seat;

/**
 * La direction que montre la souris en visée (CAP-122, ADR-230 D3), fixe dans le monde : le véhicule qui tourne ne
 * l'emporte pas. En lacet et tangage de Minecraft, en degrés. Logique pure, sans Forge.
 */
public final class AimDirection {

    /** Le tangage le plus raide : à la verticale même, la caméra n'a plus de cap. */
    public static final float STEEPEST = 89.9f;

    private float yaw;
    private float pitch;

    /**
     * Vise cette direction.
     *
     * @param newYaw le lacet
     * @param newPitch le tangage, positif vers le bas
     */
    public void set(float newYaw, float newPitch) {
        yaw = Float.isFinite(newYaw) ? newYaw - 360f * (float) Math.floor((newYaw + 180f) / 360f) : 0f;
        pitch = Float.isFinite(newPitch) ? Math.max(-STEEPEST, Math.min(STEEPEST, newPitch)) : 0f;
    }

    /**
     * Tourne la visée de ce que la souris a tourné la vue.
     *
     * @param turn ce mouvement
     */
    public void turn(HeldMouse.Turn turn) {
        set(yaw + turn.yaw(), pitch + turn.pitch());
    }

    /** {@return le lacet, dans [−180°, 180°[} */
    public float yaw() {
        return yaw;
    }

    /** {@return le tangage, positif vers le bas} */
    public float pitch() {
        return pitch;
    }

    /** {@return la direction dans le monde, unitaire} */
    public double[] vector() {
        double y = Math.toRadians(yaw);
        double p = Math.toRadians(pitch);
        return new double[] {-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)};
    }
}
