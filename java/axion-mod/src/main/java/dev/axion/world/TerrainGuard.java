package dev.axion.world;

import dev.axion.world.WorldTilePlanner.SectionKey;
import java.util.OptionalDouble;

/**
 * Le véhicule qui devance le terrain (ADR-212 Q2, R-648) : la section non prête qu'une assembly atteindrait d'ici
 * {@link #LOOKAHEAD_SECONDS}, pour l'arrêter avant, sans impact.
 *
 * <p>Une section « non prête » est pleine faute de chunk (R-640) et n'est pas vide par le vol sans terrain (R-647) :
 * la heurter serait un choc contre un mur que personne ne voit. L'assembly s'arrête à la place : ses vitesses sont
 * mises à zéro avant le pas où elle y entrerait. Seule compte une section devant elle (dans le sens de sa vitesse),
 * qu'elle n'occupe pas déjà, et seulement au-delà de {@link #MIN_SPEED}. Les vitesses reçues sont des allures sur la
 * grille du monde, en blocs par seconde ({@link BlockPace}) : des mètres par seconde sans échelle des distances. Logique
 * pure, sans Forge.
 */
public final class TerrainGuard {

    /** L'avance regardée, en secondes : deux ticks, comme le planificateur des tuiles. */
    public static final double LOOKAHEAD_SECONDS = 0.1;

    /** La marge ajoutée devant, en blocs, dans le sens de la vitesse. */
    public static final double MARGIN_BLOCKS = 1.0;

    /** L'allure sous laquelle rien n'est arrêté, en blocs/s : un véhicule à l'arrêt contre le bord n'a rien à heurter. */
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

    /** Un chunk où le monde ne suivrait pas une entité : pas complet, ou ses entités pas encore chargées. */
    @FunctionalInterface
    public interface Followed {

        /**
         * {@return vrai si le monde suit une entité placée dans ce chunk}
         *
         * @param chunkX le chunk
         * @param chunkZ le chunk
         */
        boolean follows(int chunkX, int chunkZ);
    }

    /** Le pas, en blocs, auquel la course d'une entité est regardée. */
    private static final double FOLLOW_STEP = 1.0;

    /** Les points de course regardés au plus : une vitesse démesurée ne parcourt pas le monde. */
    private static final int MAX_FOLLOW_STEPS = 1024;

    /** L'horizon le plus lointain qu'on lit, en blocs : les points de course regardés, un par bloc (CAP-130). */
    public static final double MAX_HORIZON_BLOCKS = MAX_FOLLOW_STEPS * FOLLOW_STEP;

    private TerrainGuard() {}

    /**
     * {@return vrai si la place d'une entité entre, d'ici {@link #LOOKAHEAD_SECONDS} plus {@link #MARGIN_BLOCKS}, dans un
     * chunk où le monde ne la suivrait pas (R-649)} C'est la place de l'entité que Minecraft range, non son emprise. Le chunk
     * où elle est déjà ne compte pas : la tenir ne l'en sortirait pas.
     *
     * @param x sa place, en blocs
     * @param z sa place, en blocs
     * @param vx son allure, en blocs par seconde
     * @param vz son allure, en blocs par seconde
     * @param followed les chunks où le monde suit une entité
     */
    public static boolean leavesFollowed(double x, double z, double vx, double vz, Followed followed) {
        double speed = Math.hypot(vx, vz);
        if (!Double.isFinite(speed)) {
            return false;
        }
        return firstUnfollowed(x, z, vx, vz, speed * LOOKAHEAD_SECONDS + MARGIN_BLOCKS, followed).isPresent();
    }

    /**
     * {@return la distance, en blocs le long de sa vitesse horizontale, où la place d'une entité entre dans le premier chunk
     * que le monde ne suivrait pas, ou vide si elle n'en atteint aucun sur {@code reach} blocs (R-649, CAP-130)} C'est la
     * marche même de {@link #leavesFollowed}, qui n'en est que la question « y en a-t-il un ? » à la portée de la garde :
     * même pas d'un bloc, mêmes chunks regardés, même seuil {@link #MIN_SPEED}, même exclusion du chunk où l'entité est
     * déjà. Le chunk est pris à son bord d'entrée, non au point d'échantillon.
     *
     * @param x sa place, en blocs
     * @param z sa place, en blocs
     * @param vx son allure, en blocs par seconde ; seuls comptent sa direction et le seuil
     * @param vz son allure, en blocs par seconde
     * @param reach la portée regardée, en blocs ; au plus {@link #MAX_HORIZON_BLOCKS} sont parcourus
     * @param followed les chunks où le monde suit une entité
     */
    public static OptionalDouble firstUnfollowed(double x, double z, double vx, double vz, double reach, Followed followed) {
        double speed = Math.hypot(vx, vz);
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(speed) || speed < MIN_SPEED
                || !Double.isFinite(reach) || !(reach > 0)) {
            return OptionalDouble.empty();
        }
        int hereX = WorldTileGeometry.sectionOfWorld(x);
        int hereZ = WorldTileGeometry.sectionOfWorld(z);
        int lastX = hereX;
        int lastZ = hereZ;
        int steps = (int) Math.min(MAX_FOLLOW_STEPS, Math.ceil(reach / FOLLOW_STEP));
        double before = 0;
        for (int i = 1; i <= steps; i++) {
            double distance = Math.min(reach, i * FOLLOW_STEP);
            double along = distance / speed;
            int chunkX = WorldTileGeometry.sectionOfWorld(x + vx * along);
            int chunkZ = WorldTileGeometry.sectionOfWorld(z + vz * along);
            if (chunkX == lastX && chunkZ == lastZ) {
                before = distance;
                continue;
            }
            lastX = chunkX;
            lastZ = chunkZ;
            if ((chunkX != hereX || chunkZ != hereZ) && !followed.follows(chunkX, chunkZ)) {
                return OptionalDouble.of(Math.max(before, Math.min(distance, entry(x, z, vx / speed, vz / speed, chunkX, chunkZ))));
            }
            before = distance;
        }
        return OptionalDouble.empty();
    }

    /**
     * {@return la distance où un engin et son ensemble entrent dans le premier chunk que le monde ne suivrait pas, sur
     * {@code horizon} blocs, ou vide si aucun de leurs membres n'y entre (CAP-130)} Le plus petit {@link #firstUnfollowed}
     * des membres, chacun à sa place et à sa vitesse : un groupe est tenu dès que l'un de ses membres l'est (R-649).
     *
     * @param horizon la portée demandée, en blocs, dans ]0 ; {@link #MAX_HORIZON_BLOCKS}]
     * @param members la place et la vitesse de chaque membre, {@code [x, z, vx, vz]}
     * @param followed les chunks où le monde suit une entité
     * @throws IllegalArgumentException si l'horizon n'est pas dans le domaine
     */
    public static OptionalDouble unreadyDistance(double horizon, java.util.List<double[]> members, Followed followed) {
        if (!(horizon > 0) || horizon > MAX_HORIZON_BLOCKS) {
            throw new IllegalArgumentException("horizon : " + horizon + " blocs, dans ]0 ; " + MAX_HORIZON_BLOCKS + "] attendus");
        }
        double nearest = Double.POSITIVE_INFINITY;
        for (double[] member : members) {
            OptionalDouble blocked = firstUnfollowed(member[0], member[1], member[2], member[3], horizon, followed);
            if (blocked.isPresent()) {
                nearest = Math.min(nearest, blocked.getAsDouble());
            }
        }
        return nearest == Double.POSITIVE_INFINITY ? OptionalDouble.empty() : OptionalDouble.of(nearest);
    }

    /** {@return la distance, le long du rayon unitaire {@code (ux, uz)} depuis {@code (x, z)}, où il entre dans le chunk} */
    private static double entry(double x, double z, double ux, double uz, int chunkX, int chunkZ) {
        int size = WorldTileGeometry.SECTION_SIZE;
        double enter = 0;
        if (ux > 0) {
            enter = Math.max(enter, (chunkX * size - x) / ux);
        } else if (ux < 0) {
            enter = Math.max(enter, ((chunkX + 1) * size - x) / ux);
        }
        if (uz > 0) {
            enter = Math.max(enter, (chunkZ * size - z) / uz);
        } else if (uz < 0) {
            enter = Math.max(enter, ((chunkZ + 1) * size - z) / uz);
        }
        return enter;
    }

    /**
     * {@return la section non prête que l'assembly atteindrait d'ici {@link #LOOKAHEAD_SECONDS}, ou {@code null}}
     *
     * @param dimension sa dimension
     * @param box son emprise {@code [minX, minY, minZ, maxX, maxY, maxZ]}, en blocs
     * @param vx son allure, en blocs par seconde
     * @param vy son allure, en blocs par seconde
     * @param vz son allure, en blocs par seconde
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
