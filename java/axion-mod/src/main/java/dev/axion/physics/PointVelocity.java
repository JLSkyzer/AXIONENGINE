package dev.axion.physics;

/**
 * La vitesse d'un point d'un corps rigide, {@code v + ω × r} (ADR-214 D10, CAP-98) : celle qu'une charge larguée ou un
 * engin lancé garde en quittant son porteur. Du calcul pur, sans entité : ce que les tests rejouent.
 *
 * <p>La vitesse du corps est celle que le natif rapporte, au repère du corps racine ; {@code r} part de ce repère. Entre
 * ce repère et le centre de masse, l'écart {@code ω × (centre − repère)} n'est pas compté : pour un porteur dont le
 * repère est près de son centre de masse, il est petit devant {@code ω × r}.
 */
public final class PointVelocity {

    private PointVelocity() {}

    /**
     * La vitesse du point {@code (px, py, pz)} d'un corps de vitesse {@code v} et de rotation {@code w}, pris à
     * {@code (ox, oy, oz)}.
     *
     * @param linear la vitesse linéaire du corps, en m/s, trois composantes
     * @param angular sa vitesse angulaire, en rad/s, trois composantes
     * @param origin la position monde de son repère, en blocs
     * @param point la position monde du point, en blocs
     * @return la vitesse du point, en m/s
     */
    public static double[] at(double[] linear, double[] angular, double[] origin, double[] point) {
        double rx = point[0] - origin[0];
        double ry = point[1] - origin[1];
        double rz = point[2] - origin[2];
        return new double[] {
            linear[0] + angular[1] * rz - angular[2] * ry,
            linear[1] + angular[2] * rx - angular[0] * rz,
            linear[2] + angular[0] * ry - angular[1] * rx
        };
    }
}
