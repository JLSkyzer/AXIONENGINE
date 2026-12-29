package dev.axion.camera;

/** Où une direction du monde tombe à l'écran (CAP-122, ADR-230 D4). Logique pure, sans Forge. */
public final class AimMarker {

    private AimMarker() {}

    /**
     * {@return le point de l'écran d'une direction, {@code null} si elle est derrière la caméra ou hors de l'écran}
     *
     * @param direction la direction dans le monde
     * @param yaw le lacet de la caméra, en degrés, celui de Minecraft
     * @param pitch son tangage, positif vers le bas
     * @param roll son roulis
     * @param fov son champ de vision vertical, en degrés
     * @param width la largeur de l'écran
     * @param height sa hauteur
     */
    public static float[] project(double[] direction, double yaw, double pitch, double roll, double fov, int width,
            int height) {
        // La matrice de vue de Minecraft : Rz(roulis) · Rx(tangage) · Ry(lacet + 180°).
        double y = Math.toRadians(yaw + 180);
        double p = Math.toRadians(pitch);
        double r = Math.toRadians(roll);
        double x1 = Math.cos(y) * direction[0] + Math.sin(y) * direction[2];
        double z1 = -Math.sin(y) * direction[0] + Math.cos(y) * direction[2];
        double y2 = Math.cos(p) * direction[1] - Math.sin(p) * z1;
        double z2 = Math.sin(p) * direction[1] + Math.cos(p) * z1;
        double x3 = Math.cos(r) * x1 - Math.sin(r) * y2;
        double y3 = Math.sin(r) * x1 + Math.cos(r) * y2;
        if (!(z2 < -1e-3)) {
            return null;
        }
        double scale = height / 2.0 / Math.tan(Math.toRadians(fov) / 2) / -z2;
        double left = width / 2.0 + x3 * scale;
        double top = height / 2.0 - y3 * scale;
        return left >= 0 && left <= width && top >= 0 && top <= height ? new float[] {(float) left, (float) top} : null;
    }
}
