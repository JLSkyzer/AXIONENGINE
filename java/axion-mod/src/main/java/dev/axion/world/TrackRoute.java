package dev.axion.world;

import dev.axion.world.RailBlockPaths.End;
import dev.axion.world.RailBlockPaths.Path;
import java.util.List;

/**
 * Le chemin qu'un véhicule sur une voie va suivre (ADR-218 D8) : pour le planificateur de trajectoire d'ADR-212, une ligne
 * brisée qui suit les bouts de la voie à partir de la pose du véhicule, dans son sens de marche, sur la longueur que sa
 * vitesse parcourt à l'horizon. Logique <b>pure</b>, sans Forge.
 *
 * <p>La ligne brisée joint les bouts de la voie : elle coupe les courbes d'une corde, qui reste dans la marge du couloir
 * ({@link TrajectoryPlanner#MARGIN_BLOCKS}). Une voie fermée se reparcourt ; une voie ouverte se prolonge, au-delà de son
 * dernier bout, en droite selon la tangente de ce bout, comme la voie native elle-même : un bout que la voie ne dit pas
 * (aiguillage, rail d'un autre côté d'un chunk) se demande d'avance plutôt que de se découvrir.
 */
public final class TrackRoute {

    /** Le nombre de points d'un chemin, au plus. */
    public static final int MAX_POINTS = 4096;

    private TrackRoute() {}

    /**
     * Le chemin à suivre.
     *
     * @param path la voie
     * @param x la pose du véhicule, en blocs
     * @param y la pose du véhicule, en blocs
     * @param z la pose du véhicule, en blocs
     * @param direction le sens de marche le long de la voie : positif vers son dernier bout, négatif vers son premier
     * @param length la longueur à parcourir, en blocs
     * @return les points {@code x, y, z} à la queue leu leu, le premier à la pose ; {@code null} sans sens ou sans longueur
     */
    public static double[] ahead(Path path, double x, double y, double z, int direction, double length) {
        List<End> ends = path.ends();
        if (direction == 0 || !(length > 0) || ends.size() < 2 || !Double.isFinite(x + y + z + length)) {
            return null;
        }
        int segments = path.closed() ? ends.size() : ends.size() - 1;
        // Le segment le plus proche, et où le véhicule s'y trouve.
        int best = 0;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int i = 0; i < segments; i++) {
            End a = ends.get(i);
            End b = ends.get((i + 1) % ends.size());
            double dx = b.x() - a.x();
            double dy = b.y() - a.y();
            double dz = b.z() - a.z();
            double span = dx * dx + dy * dy + dz * dz;
            double t = span > 0 ? Math.max(0, Math.min(1, ((x - a.x()) * dx + (y - a.y()) * dy + (z - a.z()) * dz) / span)) : 0;
            double px = a.x() + dx * t - x;
            double py = a.y() + dy * t - y;
            double pz = a.z() + dz * t - z;
            double distance = px * px + py * py + pz * pz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        double[] out = new double[3 * MAX_POINTS];
        int count = 0;
        out[count++] = x;
        out[count++] = y;
        out[count++] = z;
        double remaining = length;
        double lastX = x;
        double lastY = y;
        double lastZ = z;
        int segment = best;
        int guard = 0;
        while (remaining > 0 && count / 3 < MAX_POINTS - 1 && guard++ < 4 * MAX_POINTS) {
            End a = ends.get(segment);
            End b = ends.get((segment + 1) % ends.size());
            // Le bout où l'on va : celui de l'avant ou celui de l'arrière du segment.
            End target = direction > 0 ? b : a;
            double dx = target.x() - lastX;
            double dy = target.y() - lastY;
            double dz = target.z() - lastZ;
            double step = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (step > remaining) {
                double f = remaining / step;
                out[count++] = lastX + dx * f;
                out[count++] = lastY + dy * f;
                out[count++] = lastZ + dz * f;
                remaining = 0;
                break;
            }
            if (step > 1e-9) {
                out[count++] = target.x();
                out[count++] = target.y();
                out[count++] = target.z();
                remaining -= step;
                lastX = target.x();
                lastY = target.y();
                lastZ = target.z();
            }
            int next = segment + (direction > 0 ? 1 : -1);
            if (path.closed()) {
                segment = Math.floorMod(next, segments);
            } else if (next < 0 || next >= segments) {
                // Le bout de la voie ouverte : elle se prolonge droit, selon la tangente du bout, dans le sens de marche.
                double sign = direction > 0 ? 1 : -1;
                out[count++] = lastX + sign * target.tx() * remaining;
                out[count++] = lastY + sign * target.ty() * remaining;
                out[count++] = lastZ + sign * target.tz() * remaining;
                break;
            } else {
                segment = next;
            }
        }
        return count < 6 ? null : java.util.Arrays.copyOf(out, count);
    }
}
