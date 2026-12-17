package dev.axion.world;

import dev.axion.world.WorldTilePlanner.SectionKey;

/**
 * Le véhicule qui devance le terrain (ADR-212 Q2, R-648) : la section non prête qu'une assembly atteindrait d'ici
 * {@link #LOOKAHEAD_SECONDS}, pour l'arrêter avant, sans impact.
 *
 * <p>Une section « non prête » est pleine faute de chunk (R-640) et n'est pas vide par le vol sans terrain (R-647) :
 * la heurter serait un choc contre un mur que personne ne voit. L'assembly s'arrête à la place : ses vitesses sont
 * mises à zéro avant le pas où elle y entrerait. Seule compte une section devant elle (dans le sens de sa vitesse),
 * qu'elle n'occupe pas déjà, et seulement au-delà de {@link #MIN_SPEED}. Logique pure, sans Forge.
 */
public final class TerrainGuard {

    /** L'avance regardée, en secondes : deux ticks, comme le planificateur des tuiles. */
    public static final double LOOKAHEAD_SECONDS = 0.1;

    /** La marge ajoutée devant, en blocs, dans le sens de la vitesse. */
    public static final double MARGIN_BLOCKS = 1.0;

    /** La vitesse sous laquelle rien n'est arrêté, en m/s : un véhicule à l'arrêt contre le bord n'a rien à heurter. */
    public static final double MIN_SPEED = 0.5;

    /** Les sections regardées au plus sur chaque axe : une vitesse démesurée ne parcourt pas le monde. */
    private static final int MAX_SPAN = 64;

    private static final double EPSILON = 1e-9;

    /** Une section qui n'est pas prête : pleine faute de chunk, et pas vide par R-647. */
    @FunctionalInterface
    public interface Probe {

        /**
         * {@return vrai si la section n'est pas prête}
         *
         * @param sectionX index de section sur x
         * @param sectionY index de section sur y
         * @param sectionZ index de section sur z
         */
        boolean unready(int sectionX, int sectionY, int sectionZ);
    }

    private TerrainGuard() {}

    /**
     * {@return la section non prête que l'assembly atteindrait d'ici {@link #LOOKAHEAD_SECONDS}, ou {@code null}}
     *
     * @param dimension sa dimension
     * @param box son emprise {@code [minX, minY, minZ, maxX, maxY, maxZ]}, en blocs
     * @param vx sa vitesse, en m/s
     * @param vy sa vitesse, en m/s
     * @param vz sa vitesse, en m/s
     * @param probe ce qui n'est pas prêt
     */
    public static SectionKey blocking(long dimension, double[] box, double vx, double vy, double vz, Probe probe) {
        double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (!Double.isFinite(speed) || speed < MIN_SPEED) {
            return null;
        }
        for (double value : box) {
            if (!Double.isFinite(value)) {
                return null;
            }
        }
        double reach = speed * LOOKAHEAD_SECONDS + MARGIN_BLOCKS;
        double dx = vx / speed * reach;
        double dy = vy / speed * reach;
        double dz = vz / speed * reach;
        int x0 = WorldTileGeometry.sectionOfWorld(Math.min(box[0], box[0] + dx));
        int y0 = WorldTileGeometry.sectionOfWorld(Math.min(box[1], box[1] + dy));
        int z0 = WorldTileGeometry.sectionOfWorld(Math.min(box[2], box[2] + dz));
        int x1 = WorldTileGeometry.sectionOfWorld(Math.max(box[3], box[3] + dx) - EPSILON);
        int y1 = WorldTileGeometry.sectionOfWorld(Math.max(box[4], box[4] + dy) - EPSILON);
        int z1 = WorldTileGeometry.sectionOfWorld(Math.max(box[5], box[5] + dz) - EPSILON);
        x1 = Math.min(x1, x0 + MAX_SPAN);
        y1 = Math.min(y1, y0 + MAX_SPAN);
        z1 = Math.min(z1, z0 + MAX_SPAN);
        double cx = (box[0] + box[3]) / 2;
        double cy = (box[1] + box[4]) / 2;
        double cz = (box[2] + box[5]) / 2;
        int size = WorldTileGeometry.SECTION_SIZE;
        for (int sx = x0; sx <= x1; sx++) {
            for (int sy = y0; sy <= y1; sy++) {
                for (int sz = z0; sz <= z1; sz++) {
                    if (occupied(box, sx, sy, sz)) {
                        continue;
                    }
                    double ahead = (sx * size + size / 2.0 - cx) * vx + (sy * size + size / 2.0 - cy) * vy
                            + (sz * size + size / 2.0 - cz) * vz;
                    if (ahead > 0 && probe.unready(sx, sy, sz)) {
                        return new SectionKey(dimension, sx, sy, sz);
                    }
                }
            }
        }
        return null;
    }

    /** {@return vrai si l'emprise entre déjà dans la section} */
    private static boolean occupied(double[] box, int sx, int sy, int sz) {
        int size = WorldTileGeometry.SECTION_SIZE;
        return box[0] < (sx + 1) * size && box[3] > sx * size && box[1] < (sy + 1) * size && box[4] > sy * size
                && box[2] < (sz + 1) * size && box[5] > sz * size;
    }
}
