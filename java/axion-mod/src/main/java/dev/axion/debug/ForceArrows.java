package dev.axion.debug;

import dev.axion.entity.ControllerRunner;
import java.util.ArrayList;
import java.util.List;

/**
 * Les flèches de l'overlay {@code forces} (ADR-204 D10) : la poussée de chaque propulseur et les forces et couples que
 * les contrôleurs ont posés au dernier tick, en coordonnées du monde. Logique pure, sans Forge ni rendu : le dessin
 * les reçoit toutes faites.
 *
 * <p>Une flèche part du point d'application ; sa longueur dit l'intensité sans la mesurer : {@link #length} sature à
 * {@value #MAX_LENGTH} blocs. La poussée d'un propulseur se dessine à son node, le long de son axe, longue de
 * {@value #THRUST_LENGTH} blocs à plein niveau.
 */
public final class ForceArrows {

    /** La longueur vers laquelle tend une flèche de force ou de couple, en blocs. */
    public static final double MAX_LENGTH = 3.0;

    /** L'intensité qui donne une flèche de la moitié de {@link #MAX_LENGTH}, en N ou N·m. */
    public static final double HALF_LENGTH_AT = 500.0;

    /** La longueur de la flèche d'un propulseur à plein niveau, en blocs. */
    public static final double THRUST_LENGTH = 2.0;

    /** La couleur de la poussée d'un propulseur (RGB) : orange. */
    public static final int THRUST_COLOR = 0xFF8020;

    /** Le nombre de flottants d'une pose de corps : position {@code x, y, z}, rotation {@code x, y, z, w}. */
    private static final int POSE = 7;

    /** La longueur d'une branche de la pointe, en part de la flèche. */
    private static final double HEAD = 0.2;

    private ForceArrows() {}

    /**
     * Une flèche, du point d'application à sa pointe.
     *
     * @param from le point d'application, monde
     * @param to la pointe, monde
     * @param rgb sa couleur
     * @param label ce qui la nomme : le mod qui l'a posée, ou le propulseur
     */
    public record Arrow(double[] from, double[] to, int rgb, String label) {
        /** Copie les points. */
        public Arrow {
            from = from.clone();
            to = to.clone();
        }

        @Override
        public double[] from() {
            return from.clone();
        }

        @Override
        public double[] to() {
            return to.clone();
        }
    }

    /**
     * {@return la longueur de la flèche d'une intensité, en blocs : nulle à zéro, la moitié de {@link #MAX_LENGTH} à
     * {@link #HALF_LENGTH_AT}, saturée au-delà}
     *
     * @param magnitude l'intensité, en N ou N·m
     */
    public static double length(double magnitude) {
        return magnitude > 0.0 && Double.isFinite(magnitude) ? MAX_LENGTH * magnitude / (magnitude + HALF_LENGTH_AT)
                : 0.0;
    }

    /**
     * {@return les flèches des forces et des couples des contrôleurs, aux poses dessinées des corps} Une force part de son
     * point d'application, ou de l'origine de son corps quand elle s'applique au centre de masse ; un couple part de
     * l'origine de son corps, le long de son axe (règle de la main droite). Un corps dont la pose n'est pas connue n'en a
     * pas.
     *
     * @param poses la pose monde de chaque corps, rang par rang, {@value #POSE} valeurs chacun
     * @param forces les sorties des contrôleurs du dernier tick
     */
    public static List<Arrow> ofControllers(double[] poses, List<ControllerRunner.Force> forces) {
        List<Arrow> arrows = new ArrayList<>();
        if (poses == null) {
            return arrows;
        }
        for (ControllerRunner.Force force : forces) {
            int body = force.body() == ControllerRunner.ROOT_BODY ? 0 : force.body();
            if ((body + 1) * POSE > poses.length) {
                continue;
            }
            int at = body * POSE;
            double[] origin = {poses[at], poses[at + 1], poses[at + 2]};
            double[] turn = {poses[at + 3], poses[at + 4], poses[at + 5], poses[at + 6]};
            float[] point = force.point();
            double[] from = point == null ? origin
                    : add(origin, rotate(turn, new double[] {point[0], point[1], point[2]}));
            int rgb = colorOf(force.owner());
            add(arrows, from, vector(force.force(), force.local(), turn), rgb, force.owner());
            add(arrows, origin, vector(force.torque(), force.local(), turn), rgb, force.owner() + " (couple)");
        }
        return arrows;
    }

    /**
     * {@return la flèche de la poussée d'un propulseur, ou {@code null} à niveau nul} Elle part de son node, le long de
     * son axe tourné par la pose du node, du côté où le propulseur pousse.
     *
     * @param node la pose monde du node : position {@code x, y, z}
     * @param rotation l'orientation monde du node {@code x, y, z, w}
     * @param axis l'axe de poussée dans le repère du node, normé
     * @param level le niveau signé du propulseur, dans [-1, 1]
     * @param name le nom du propulseur
     */
    public static Arrow ofThruster(double[] node, double[] rotation, double[] axis, double level, String name) {
        if (!(Math.abs(level) > 0.0) || !Double.isFinite(level)) {
            return null;
        }
        double[] direction = rotate(rotation, axis);
        double size = THRUST_LENGTH * Math.max(-1.0, Math.min(1.0, level));
        return new Arrow(node, add(node, scale(direction, size)), THRUST_COLOR, "poussée " + name);
    }

    /**
     * {@return la couleur des flèches d'un mod (RGB) : une teinte tirée de son nom, vive, la même d'une image à l'autre}
     *
     * @param owner le mod
     */
    public static int colorOf(String owner) {
        double hue = ((owner == null ? 0 : owner.hashCode()) & 0xFFFF) / 65536.0 * 6.0;
        int sector = (int) Math.floor(hue);
        double f = hue - sector;
        double v = 1.0;
        double p = 0.25;
        double q = 1.0 - 0.75 * f;
        double t = 0.25 + 0.75 * f;
        double[] rgb = switch (sector) {
            case 0 -> new double[] {v, t, p};
            case 1 -> new double[] {q, v, p};
            case 2 -> new double[] {p, v, t};
            case 3 -> new double[] {p, q, v};
            case 4 -> new double[] {t, p, v};
            default -> new double[] {v, p, q};
        };
        return ((int) Math.round(rgb[0] * 255) << 16) | ((int) Math.round(rgb[1] * 255) << 8)
                | (int) Math.round(rgb[2] * 255);
    }

    /**
     * {@return les segments d'une flèche, relatifs à la caméra : la hampe, puis deux branches de pointe}
     *
     * @param arrow la flèche
     * @param cameraX x de la caméra
     * @param cameraY y de la caméra
     * @param cameraZ z de la caméra
     */
    public static float[] segments(Arrow arrow, double cameraX, double cameraY, double cameraZ) {
        double[] from = arrow.from();
        double[] to = arrow.to();
        double[] shaft = {to[0] - from[0], to[1] - from[1], to[2] - from[2]};
        double length = Math.sqrt(dot(shaft, shaft));
        double[] side = cross(shaft, Math.abs(shaft[1]) < 0.9 * length ? new double[] {0, 1, 0}
                : new double[] {1, 0, 0});
        double sideLength = Math.sqrt(dot(side, side));
        double[] back = scale(shaft, -HEAD);
        double[] wing = sideLength > 0.0 ? scale(side, HEAD * length / sideLength) : new double[3];
        double[] left = add(add(to, back), wing);
        double[] right = add(add(to, back), scale(wing, -1.0));
        double[] camera = {cameraX, cameraY, cameraZ};
        float[] out = new float[18];
        put(out, 0, from, camera);
        put(out, 3, to, camera);
        put(out, 6, to, camera);
        put(out, 9, left, camera);
        put(out, 12, to, camera);
        put(out, 15, right, camera);
        return out;
    }

    private static void put(float[] out, int at, double[] point, double[] camera) {
        for (int axis = 0; axis < 3; axis++) {
            out[at + axis] = (float) (point[axis] - camera[axis]);
        }
    }

    private static void add(List<Arrow> arrows, double[] from, double[] vector, int rgb, String label) {
        double magnitude = Math.sqrt(dot(vector, vector));
        double size = length(magnitude);
        if (size > 0.0) {
            arrows.add(new Arrow(from, add(from, scale(vector, size / magnitude)), rgb, label));
        }
    }

    /** Un vecteur d'une sortie, au monde : tourné par la pose du corps s'il est dans son repère. */
    private static double[] vector(float[] v, boolean local, double[] turn) {
        double[] vector = {v[0], v[1], v[2]};
        return local ? rotate(turn, vector) : vector;
    }

    /** {@code v} tourné par le quaternion {@code q = (x, y, z, w)}. */
    static double[] rotate(double[] q, double[] v) {
        double[] u = {q[0], q[1], q[2]};
        double w = q[3];
        double[] t = scale(cross(u, v), 2.0);
        return add(add(v, scale(t, w)), cross(u, t));
    }

    private static double[] add(double[] a, double[] b) {
        return new double[] {a[0] + b[0], a[1] + b[1], a[2] + b[2]};
    }

    private static double[] scale(double[] a, double k) {
        return new double[] {a[0] * k, a[1] * k, a[2] * k};
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }
}
