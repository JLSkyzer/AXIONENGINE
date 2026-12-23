package dev.axion.debug;

import dev.axion.world.RailBlockPaths.End;
import dev.axion.world.RailBlockPaths.Path;
import java.util.List;

/**
 * La géométrie de l'overlay {@code rails} (§31.4, ADR-218 D10) : chaque voie du monde — celles des blocs de rail et celles
 * des sources de mods — en ligne brisée de bout en bout, un repère à chaque bout (sa tangente en bleu, son haut en vert),
 * et, pour chaque bogie d'un véhicule, un trait vertical à son point de la voie, coloré par son état.
 *
 * <p>Des segments relatifs à la caméra, {@link DebugGeometry#FLOATS_PER_SEGMENT} flottants chacun, comme ceux des autres
 * overlays de Java.
 */
public final class RailLines {

    /** Couleur RGB d'une voie : la ligne brisée de ses bouts. */
    public static final int TRACK_COLOR = 0x66CCFF;

    /** Couleur RGB d'un rail motorisé alimenté. */
    public static final int POWERED_ON_COLOR = 0x55FF55;

    /** Couleur RGB d'un rail motorisé éteint. */
    public static final int POWERED_OFF_COLOR = 0xFF5555;

    /** Couleur RGB d'un bogie tenu à sa voie. */
    public static final int BOGIE_COLOR = 0xFFFFFF;

    /** Couleur RGB d'un bogie déraillé ou qui cherche sa voie. */
    public static final int LOST_COLOR = 0xFF8800;

    /** La longueur du repère de chaque bout, en blocs. */
    public static final double TICK = 0.5;

    /** La hauteur du trait d'un bogie, en blocs. */
    public static final double BOGIE_HEIGHT = 1.0;

    /** La distance à la caméra au-delà de laquelle une voie n'est plus tracée, en blocs. */
    public static final double RANGE = 128.0;

    private RailLines() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * {@return la ligne brisée d'une voie et ses repères, relatifs à la caméra ; vide si aucun bout n'est à moins de
     * {@link #RANGE}}
     *
     * @param path la voie
     * @param cameraX la caméra
     * @param cameraY la caméra
     * @param cameraZ la caméra
     */
    public static float[] track(Path path, double cameraX, double cameraY, double cameraZ) {
        List<End> ends = path.ends();
        boolean near = false;
        for (End end : ends) {
            if (Math.abs(end.x() - cameraX) <= RANGE && Math.abs(end.z() - cameraZ) <= RANGE) {
                near = true;
                break;
            }
        }
        if (!near) {
            return new float[0];
        }
        int segments = (path.closed() ? ends.size() : ends.size() - 1);
        float[] out = new float[(segments + 2 * ends.size()) * DebugGeometry.FLOATS_PER_SEGMENT];
        int at = 0;
        for (int i = 0; i < segments; i++) {
            End a = ends.get(i);
            End b = ends.get((i + 1) % ends.size());
            at = put(out, at, a.x() - cameraX, a.y() - cameraY, a.z() - cameraZ, b.x() - cameraX, b.y() - cameraY,
                    b.z() - cameraZ);
        }
        for (End end : ends) {
            double x = end.x() - cameraX;
            double y = end.y() - cameraY;
            double z = end.z() - cameraZ;
            at = put(out, at, x, y, z, x + end.tx() * TICK, y + end.ty() * TICK, z + end.tz() * TICK);
            at = put(out, at, x, y, z, x + end.ux() * TICK, y + end.uy() * TICK, z + end.uz() * TICK);
        }
        return out;
    }

    /**
     * {@return le trait vertical d'un bogie}
     *
     * @param x son point de la voie
     * @param y son point de la voie
     * @param z son point de la voie
     * @param cameraX la caméra
     * @param cameraY la caméra
     * @param cameraZ la caméra
     */
    public static float[] bogie(double x, double y, double z, double cameraX, double cameraY, double cameraZ) {
        float[] out = new float[DebugGeometry.FLOATS_PER_SEGMENT];
        put(out, 0, x - cameraX, y - cameraY, z - cameraZ, x - cameraX, y - cameraY + BOGIE_HEIGHT, z - cameraZ);
        return out;
    }

    private static int put(float[] out, int at, double ax, double ay, double az, double bx, double by, double bz) {
        out[at++] = (float) ax;
        out[at++] = (float) ay;
        out[at++] = (float) az;
        out[at++] = (float) bx;
        out[at++] = (float) by;
        out[at++] = (float) bz;
        return at;
    }
}
