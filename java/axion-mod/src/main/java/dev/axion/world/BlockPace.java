package dev.axion.world;

/**
 * L'allure d'un engin sur la grille du monde (amendement A420, ADR-207 D5) : sa vitesse réelle, en m/s, dite en blocs par
 * seconde. Sous une échelle des distances, un bloc vaut {@code s_eff} mètres au large : un engin à 3 000 m/s à l'échelle
 * 100 n'avance que de 30 blocs par seconde. Tout ce qui demande « où sera-t-il d'ici tant de secondes ? » en blocs
 * — la garde du terrain, la course du planificateur, la garde du monde prédit — part d'elle. Logique pure, sans Forge.
 *
 * <p>Un engin en mouvement le reste : son allure ne descend pas sous {@link TerrainGuard#MIN_SPEED} du seul fait de
 * l'échelle. À 40 m/s à l'échelle 100, il ne fait que 0,4 bloc par seconde, et heurterait quand même à 40 m/s la section
 * pleine que la garde ne lui aurait pas montrée.
 */
public final class BlockPace {

    /** Juste au-dessus du seuil : l'arrondi d'une division ne le fait pas repasser dessous. */
    private static final double SLOWEST = TerrainGuard.MIN_SPEED * (1 + 1e-6);

    private BlockPace() {}

    /**
     * {@return l'allure {@code [x, y, z]}, en blocs par seconde}
     *
     * @param vx vitesse vers l'est, en m/s
     * @param vy vitesse verticale, en m/s
     * @param vz vitesse vers le sud, en m/s
     * @param scale l'échelle effective des distances de son ensemble, au dernier tick ; 1 ou moins, ou non finie : aucune
     * @param vertical vrai si l'échelle divise aussi la verticale ({@code Axes.ALL}) ; dans le doute faux : l'engin est
     *     regardé plus loin qu'il n'ira, jamais moins
     */
    public static double[] of(double vx, double vy, double vz, double scale, boolean vertical) {
        if (!(scale > 1) || !Double.isFinite(scale)) {
            return new double[] {vx, vy, vz};
        }
        double plan = factor(Math.hypot(vx, vz), scale);
        return new double[] {vx * plan, vertical ? vy * factor(Math.abs(vy), scale) : vy, vz * plan};
    }

    /** {@return ce qui multiplie une vitesse de cette norme} Une vitesse non finie reste ce qu'elle est : l'appelant la refuse. */
    private static double factor(double speed, double scale) {
        return speed > 0 && Double.isFinite(speed) ? Math.max(1 / scale, Math.min(1, SLOWEST / speed)) : 1;
    }
}
