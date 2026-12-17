package dev.axion.debug;

/**
 * La géométrie de l'overlay {@code trajectory} (§31.4, ADR-212 D8) : chaque colonne du couloir des véhicules, une boîte
 * de seize blocs de côté et de {@link #HEIGHT} blocs de haut centrée sur la hauteur de la caméra, colorée par son état.
 *
 * <p>Des segments relatifs à la caméra, {@link DebugGeometry#FLOATS_PER_SEGMENT} flottants chacun, comme ceux des autres
 * overlays de Java.
 */
public final class TrajectoryColumns {

    /** La hauteur de la boîte tracée d'une colonne, en blocs. */
    public static final double HEIGHT = 16.0;

    /** Couleur RGB d'une colonne tenue dont le chunk est là. */
    public static final int READY_COLOR = 0x55FF55;

    /** Couleur RGB d'une colonne demandée dont le chunk n'est pas encore là. */
    public static final int REQUESTED_COLOR = 0xFFAA33;

    /** Couleur RGB d'une colonne laissée, vide sans son chunk (ADR-212 D6). */
    public static final int VOID_COLOR = 0x3399FF;

    private TrajectoryColumns() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * {@return les douze arêtes de la boîte d'une colonne}
     *
     * @param chunkX la colonne
     * @param chunkZ la colonne
     * @param cameraX l'abscisse de la caméra
     * @param cameraZ la cote de la caméra ; la boîte est centrée sur sa hauteur
     */
    public static float[] column(int chunkX, int chunkZ, double cameraX, double cameraZ) {
        double[] low = {chunkX * 16.0 - cameraX, -HEIGHT / 2, chunkZ * 16.0 - cameraZ};
        double[] high = {chunkX * 16.0 + 16.0 - cameraX, HEIGHT / 2, chunkZ * 16.0 + 16.0 - cameraZ};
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
