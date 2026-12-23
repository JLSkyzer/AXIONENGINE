package dev.axion.debug;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Les traits de l'overlay {@code legs} (ADR-219 D9, axe Diagnostic) : le pied de chaque patte d'un marcheur, en croix, vert
 * s'il porte, orange s'il est en l'air, et le polygone d'appui que forment les pieds qui portent — ce que l'équilibre
 * doit garder sous le centre de masse. Logique pure, sans Forge ni rendu : le dessin reçoit les traits tout faits, relatifs
 * à la caméra.
 */
public final class LegFeet {

    /** La couleur d'un pied qui porte (RGB) : vert. */
    public static final int PLANTED_COLOR = 0x40E060;

    /** La couleur d'un pied en l'air (RGB) : orange. */
    public static final int SWINGING_COLOR = 0xFF9020;

    /** La couleur du polygone d'appui (RGB) : cyan. */
    public static final int POLYGON_COLOR = 0x30D0FF;

    /** Le demi-côté de la croix d'un pied, en blocs. */
    public static final double MARK = 0.08;

    private LegFeet() {}

    /**
     * Un pied, dans le monde.
     *
     * @param leg le nom de la patte
     * @param point son point, {@code x, y, z}
     * @param planted il porte le marcheur
     */
    public record Foot(String leg, double[] point, boolean planted) {
        /** Copie le point. */
        public Foot {
            point = point.clone();
        }

        @Override
        public double[] point() {
            return point.clone();
        }
    }

    /**
     * {@return les traits des croix des pieds qui portent ({@code planted}) ou non, relatifs à la caméra : six valeurs par
     * trait, trois traits par croix}
     *
     * @param feet les pieds
     * @param planted vrai pour ceux qui portent, faux pour ceux qui sont en l'air
     * @param cameraX x de la caméra
     * @param cameraY y de la caméra
     * @param cameraZ z de la caméra
     */
    public static float[] crosses(List<Foot> feet, boolean planted, double cameraX, double cameraY, double cameraZ) {
        List<Foot> chosen = feet.stream().filter(foot -> foot.planted() == planted).toList();
        float[] out = new float[chosen.size() * 18];
        int at = 0;
        for (Foot foot : chosen) {
            float x = (float) (foot.point[0] - cameraX);
            float y = (float) (foot.point[1] - cameraY);
            float z = (float) (foot.point[2] - cameraZ);
            float m = (float) MARK;
            float[] cross = {x - m, y, z, x + m, y, z, x, y - m, z, x, y + m, z, x, y, z - m, x, y, z + m};
            System.arraycopy(cross, 0, out, at, 18);
            at += 18;
        }
        return out;
    }

    /**
     * {@return les pieds qui portent, dans l'ordre autour de leur centre, vu d'en haut} Le polygone d'appui est leur
     * enveloppe quand ils sont convexes, ce que des pieds de marcheur sont.
     *
     * @param feet les pieds
     */
    public static List<Foot> supportOrder(List<Foot> feet) {
        List<Foot> planted = new ArrayList<>(feet.stream().filter(Foot::planted).toList());
        if (planted.size() < 2) {
            return planted;
        }
        double cx = planted.stream().mapToDouble(foot -> foot.point[0]).average().orElse(0.0);
        double cz = planted.stream().mapToDouble(foot -> foot.point[2]).average().orElse(0.0);
        planted.sort(Comparator.comparingDouble(foot -> Math.atan2(foot.point[2] - cz, foot.point[0] - cx)));
        return planted;
    }

    /**
     * {@return les traits du polygone d'appui, relatifs à la caméra : un trait entre chaque pied qui porte et le suivant,
     * le dernier au premier ; deux pieds, un seul trait ; vide sous deux pieds}
     *
     * @param feet les pieds
     * @param cameraX x de la caméra
     * @param cameraY y de la caméra
     * @param cameraZ z de la caméra
     */
    public static float[] polygon(List<Foot> feet, double cameraX, double cameraY, double cameraZ) {
        List<Foot> ring = supportOrder(feet);
        int count = ring.size() < 2 ? 0 : ring.size() == 2 ? 1 : ring.size();
        float[] out = new float[count * 6];
        for (int edge = 0; edge < count; edge++) {
            double[] from = ring.get(edge).point;
            double[] to = ring.get((edge + 1) % ring.size()).point;
            for (int axis = 0; axis < 3; axis++) {
                out[edge * 6 + axis] = (float) (from[axis] - (axis == 0 ? cameraX : axis == 1 ? cameraY : cameraZ));
                out[edge * 6 + 3 + axis] = (float) (to[axis] - (axis == 0 ? cameraX : axis == 1 ? cameraY : cameraZ));
            }
        }
        return out;
    }
}
