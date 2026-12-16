package dev.axion.debug;

import dev.axion.bridge.SimClusters;

/**
 * La géométrie de l'overlay {@code clusters} (§31.4, ADR-207 D6) : pour chaque grappe de simulation, la zone où son
 * origine flottante tient (R-462 : elle se rebase quand le centre de la zone s'en écarte de plus de 1 024 blocs), la
 * boîte de son étendue — la plus grande distance d'un corps d'assembly à l'origine — et les axes de son origine.
 *
 * <p>Des segments relatifs à la caméra, {@link DebugGeometry#FLOATS_PER_SEGMENT} flottants chacun, comme ceux des autres
 * overlays de Java.
 */
public final class ClusterZones {

    /** Le demi-côté de la zone d'une grappe, en blocs : la distance de rebasage de R-462. */
    public static final double ZONE_HALF = 1024.0;

    /** La longueur de chaque axe tracé à l'origine d'une grappe, en blocs. */
    public static final double AXIS_LENGTH = 8.0;

    /** Couleur RGB de la zone et des axes. */
    public static final int ZONE_COLOR = 0x33AAFF;

    /** Couleur RGB de la boîte de l'étendue. */
    public static final int REACH_COLOR = 0xFFCC33;

    private ClusterZones() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * {@return les douze arêtes de la zone de rebasage d'une grappe}
     *
     * @param cluster la grappe
     * @param cameraX l'abscisse de la caméra
     * @param cameraY l'ordonnée de la caméra
     * @param cameraZ la cote de la caméra
     */
    public static float[] zone(SimClusters.Cluster cluster, double cameraX, double cameraY, double cameraZ) {
        return box(cluster, ZONE_HALF, cameraX, cameraY, cameraZ);
    }

    /**
     * {@return les douze arêtes de la boîte de l'étendue d'une grappe, ou rien si son étendue est nulle : aucun corps d'assembly,
     * ou tous à l'origine}
     *
     * @param cluster la grappe
     * @param cameraX l'abscisse de la caméra
     * @param cameraY l'ordonnée de la caméra
     * @param cameraZ la cote de la caméra
     */
    public static float[] reach(SimClusters.Cluster cluster, double cameraX, double cameraY, double cameraZ) {
        if (!(cluster.reach() > 0.0)) {
            return new float[0];
        }
        return box(cluster, cluster.reach(), cameraX, cameraY, cameraZ);
    }

    /**
     * {@return les trois axes de l'origine d'une grappe, de x à z}
     *
     * @param cluster la grappe
     * @param cameraX l'abscisse de la caméra
     * @param cameraY l'ordonnée de la caméra
     * @param cameraZ la cote de la caméra
     */
    public static float[] axes(SimClusters.Cluster cluster, double cameraX, double cameraY, double cameraZ) {
        float x = (float) (cluster.originX() - cameraX);
        float y = (float) (cluster.originY() - cameraY);
        float z = (float) (cluster.originZ() - cameraZ);
        float length = (float) AXIS_LENGTH;
        return new float[] {
            x, y, z, x + length, y, z,
            x, y, z, x, y + length, z,
            x, y, z, x, y, z + length,
        };
    }

    private static float[] box(SimClusters.Cluster cluster, double half, double cameraX, double cameraY,
            double cameraZ) {
        double[] low = {cluster.originX() - half - cameraX, cluster.originY() - half - cameraY,
            cluster.originZ() - half - cameraZ};
        double[] high = {cluster.originX() + half - cameraX, cluster.originY() + half - cameraY,
            cluster.originZ() + half - cameraZ};
        float[] out = new float[12 * DebugGeometry.FLOATS_PER_SEGMENT];
        int at = 0;
        for (int axis = 0; axis < 3; axis++) {
            int u = (axis + 1) % 3;
            int v = (axis + 2) % 3;
            for (int corner = 0; corner < 4; corner++) {
                double[] a = new double[3];
                double[] b = new double[3];
                a[u] = b[u] = (corner & 1) == 0 ? low[u] : high[u];
                a[v] = b[v] = (corner & 2) == 0 ? low[v] : high[v];
                a[axis] = low[axis];
                b[axis] = high[axis];
                for (int index = 0; index < 3; index++) {
                    out[at++] = (float) a[index];
                }
                for (int index = 0; index < 3; index++) {
                    out[at++] = (float) b[index];
                }
            }
        }
        return out;
    }
}
