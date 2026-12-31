package dev.axion.debug;

import java.util.List;

/**
 * Les emprises et les couleurs des overlays {@code parts}, {@code damage_zones} et {@code subzones} (C-67, §31.4, ADR-249).
 * Logique pure : des boîtes alignées sur les axes, {@code min x, y, z, max x, y, z}, et des parcours de la hiérarchie des
 * nodes.
 */
public final class DebugBoxes {

    /** Les couleurs d'une part à chacune de ses étapes, dans l'ordre de {@code Damage.STAGES}. */
    private static final int[] STAGE_COLORS = {0x40FF40, 0xC0FF40, 0xFFD000, 0xFF7000, 0xFF2020, 0x808080};

    /** Les couleurs des zones, selon leur rang. */
    private static final int[] ZONE_COLORS = {
        0x4FC3F7, 0xFFB74D, 0xBA68C8, 0x81C784, 0xF06292, 0xFFF176, 0x4DB6AC, 0x9575CD,
    };

    private DebugBoxes() {}

    /** {@return la couleur d'une étape ; la dernière au-delà} */
    public static int stageColor(int stage) {
        return STAGE_COLORS[Math.min(Math.max(stage, 0), STAGE_COLORS.length - 1)];
    }

    /** {@return la couleur de la zone de ce rang} */
    public static int zoneColor(int rank) {
        return ZONE_COLORS[Math.floorMod(rank, ZONE_COLORS.length)];
    }

    /** {@return une boîte vide, que tout point élargit} */
    public static double[] empty() {
        return new double[] {
            Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY,
        };
    }

    /** {@return vrai si la boîte n'a reçu aucun point} */
    public static boolean isEmpty(double[] box) {
        return !(box[0] <= box[3]);
    }

    /**
     * Élargit une boîte à une emprise transformée.
     *
     * @param box la boîte à élargir
     * @param bounds l'emprise d'un mesh, minimum puis maximum
     * @param m sa transformation {@code mat4x3} colonne-major
     */
    public static void include(double[] box, float[] bounds, float[] m) {
        for (int corner = 0; corner < 8; corner++) {
            double x = (corner & 1) == 0 ? bounds[0] : bounds[3];
            double y = (corner & 2) == 0 ? bounds[1] : bounds[4];
            double z = (corner & 4) == 0 ? bounds[2] : bounds[5];
            double[] at = new double[3];
            for (int axis = 0; axis < 3; axis++) {
                at[axis] = m[axis] * x + m[3 + axis] * y + m[6 + axis] * z + m[9 + axis];
            }
            include(box, at[0], at[1], at[2]);
        }
    }

    /** Élargit une boîte à un point ; un point non fini est ignoré. */
    public static void include(double[] box, double x, double y, double z) {
        if (!(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z))) {
            return;
        }
        double[] at = {x, y, z};
        for (int axis = 0; axis < 3; axis++) {
            box[axis] = Math.min(box[axis], at[axis]);
            box[axis + 3] = Math.max(box[axis + 3], at[axis]);
        }
    }

    /** Élargit une boîte à une autre. */
    public static void merge(double[] box, double[] other) {
        if (!isEmpty(other)) {
            include(box, other[0], other[1], other[2]);
            include(box, other[3], other[4], other[5]);
        }
    }

    /**
     * {@return le rang de la part qui tient un node : celle dont la racine est la plus proche au-dessus de lui, lui compris
     * (R-623) ; -1 hors de toute part}
     *
     * @param node le node
     * @param parents le parent de chaque node, -1 pour une racine
     * @param roots le node racine de chaque part, -1 pour une part sans node connu
     */
    public static int owner(int node, int[] parents, int[] roots) {
        int at = node;
        for (int steps = 0; at >= 0 && at < parents.length && steps <= parents.length; steps++) {
            for (int part = 0; part < roots.length; part++) {
                if (roots[part] == at) {
                    return part;
                }
            }
            at = parents[at];
        }
        return -1;
    }

    /** {@return vrai si {@code node} est {@code ancestor} ou sous lui} */
    public static boolean under(int node, int ancestor, int[] parents) {
        int at = node;
        for (int steps = 0; ancestor >= 0 && at >= 0 && at < parents.length && steps <= parents.length; steps++) {
            if (at == ancestor) {
                return true;
            }
            at = parents[at];
        }
        return false;
    }

    /**
     * {@return les huit coins d'une boîte orientée, trois flottants chacun} Le coin {@code i} prend le demi-côté positif sur
     * les axes dont le bit de {@code i} est posé.
     *
     * @param center centre
     * @param half demi-côtés
     * @param axes les trois axes unitaires, un après l'autre
     */
    public static float[] corners(float[] center, float[] half, float[] axes) {
        float[] out = new float[24];
        for (int corner = 0; corner < 8; corner++) {
            for (int c = 0; c < 3; c++) {
                float value = center[c];
                for (int axis = 0; axis < 3; axis++) {
                    value += ((corner >> axis & 1) == 1 ? half[axis] : -half[axis]) * axes[axis * 3 + c];
                }
                out[corner * 3 + c] = value;
            }
        }
        return out;
    }

    /** {@return les douze arêtes de huit coins rangés comme {@link #corners}, six flottants chacune} */
    public static float[] edges(float[] corners) {
        float[] out = new float[12 * 6];
        int at = 0;
        for (int corner = 0; corner < 8; corner++) {
            for (int axis = 0; axis < 3; axis++) {
                if ((corner >> axis & 1) != 0) {
                    continue;
                }
                System.arraycopy(corners, corner * 3, out, at, 3);
                System.arraycopy(corners, (corner | 1 << axis) * 3, out, at + 3, 3);
                at += 6;
            }
        }
        return out;
    }

    /** {@return les huit coins d'une boîte alignée, rangés comme {@link #corners}} */
    public static float[] cornersOf(double[] box) {
        float[] out = new float[24];
        for (int corner = 0; corner < 8; corner++) {
            for (int c = 0; c < 3; c++) {
                out[corner * 3 + c] = (float) box[(corner >> c & 1) == 1 ? c + 3 : c];
            }
        }
        return out;
    }

    /**
     * Une zone, réduite à ce qu'elle couvre.
     *
     * @param name son nom
     * @param node le node qu'elle couvre, -1 sans
     * @param part le rang de la part qu'elle couvre, -1 sans
     * @param parent le rang de sa zone parente, -1 sans
     */
    public record Zone(String name, int node, int part, int parent) {

        /** {@return vrai si elle ne nomme ni node ni part} */
        public boolean bare() {
            return node < 0 && part < 0;
        }
    }

    /**
     * {@return les enfants d'une zone, ou d'une zone qui n'en a pas, rien} L'emprise d'une zone mère est l'union de celles de
     * ses enfants.
     */
    public static List<Integer> children(List<Zone> zones, int rank) {
        return java.util.stream.IntStream.range(0, zones.size()).filter(at -> zones.get(at).parent() == rank).boxed()
                .toList();
    }
}
