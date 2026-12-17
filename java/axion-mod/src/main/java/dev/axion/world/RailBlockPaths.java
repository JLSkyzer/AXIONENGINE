package dev.axion.world;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Les rails de Minecraft lus en voies (ADR-218 D2, Q3).
 *
 * <p>Opérations <b>pures</b>, sans Minecraft ni Forge : la forme que chaque bloc de rail déclare (ses dix valeurs,
 * {@code RailShape} du jeu, que Forge rend par {@code IForgeBaseRailBlock.getRailDirection} pour les rails de tout mod)
 * devient un segment entre deux milieux de bords du bloc ; les segments dont les bouts se touchent se raccordent en
 * voies, ouvertes ou fermées. Chaque bout porte sa position, sa tangente et son haut : de quoi construire la voie
 * native ({@code ax_vehicle::rail}), qui interpole entre eux.
 *
 * <ul>
 *   <li>Le rail plat est à {@link #RAIL_HEIGHT} au-dessus du bas de son bloc ; une pente monte d'un bloc d'un bord à
 *       l'autre.
 *   <li>Un virage est un quart de cercle d'un bord au bord voisin (Q3) : ses tangentes sont les axes de ces bords.
 *   <li>Une pente se raccorde en douceur : à un raccord, la tangente prend la moyenne des pentes des deux blocs (la
 *       moitié entre plat et montée) ; à un bout libre, la pente de son bloc.
 *   <li>Deux bouts au même point se raccordent ; trois ou plus, aucun : sans forme qui dise lequel passe.
 *   <li>Le résultat ne dépend pas de l'ordre de lecture : voies ouvertes d'abord, chacune partant de son bout libre le
 *       plus petit (x, puis y, puis z) ; puis les boucles, chacune depuis le premier de ses blocs dans le même ordre.
 * </ul>
 */
public final class RailBlockPaths {

    /** La hauteur du dessus d'un rail plat au-dessus du bas de son bloc, en blocs : un pixel. */
    public static final double RAIL_HEIGHT = 1.0 / 16.0;

    private RailBlockPaths() {}

    /** Les formes d'un bloc de rail, celles de {@code RailShape} de Minecraft 1.20.1, dans son ordre. */
    public enum Shape {
        NORTH_SOUTH(port(0, -1, 0), port(0, 1, 0)),
        EAST_WEST(port(1, 0, 0), port(-1, 0, 0)),
        ASCENDING_EAST(port(1, 0, 1), port(-1, 0, 0)),
        ASCENDING_WEST(port(-1, 0, 1), port(1, 0, 0)),
        ASCENDING_NORTH(port(0, -1, 1), port(0, 1, 0)),
        ASCENDING_SOUTH(port(0, 1, 1), port(0, -1, 0)),
        SOUTH_EAST(port(0, 1, 0), port(1, 0, 0)),
        SOUTH_WEST(port(0, 1, 0), port(-1, 0, 0)),
        NORTH_WEST(port(0, -1, 0), port(-1, 0, 0)),
        NORTH_EAST(port(0, -1, 0), port(1, 0, 0));

        private final int[][] ports;

        Shape(int[] a, int[] b) {
            this.ports = new int[][] {a, b};
        }
    }

    /** Un bord par où passe un rail : l'axe qui sort du bloc ({@code dx}, {@code dz}), et s'il est en haut d'une pente. */
    private static int[] port(int dx, int dz, int rise) {
        return new int[] {dx, dz, rise};
    }

    /** Un rail simple. */
    public static final int PLAIN = 0;

    /** Un rail motorisé alimenté (ADR-218 D6, Q2) : {@code rail_segment_kind::POWERED_ON}. */
    public static final int POWERED_ON = 1;

    /** Un rail motorisé éteint : {@code rail_segment_kind::POWERED_OFF}. */
    public static final int POWERED_OFF = 2;

    /**
     * Un bloc de rail lu dans le monde : sa position de bloc, sa forme, et son genre ({@link #PLAIN}, {@link #POWERED_ON},
     * {@link #POWERED_OFF}).
     */
    public record Placed(int x, int y, int z, Shape shape, int kind) {

        /** Un rail simple. */
        public Placed(int x, int y, int z, Shape shape) {
            this(x, y, z, shape, PLAIN);
        }
    }

    /**
     * Un bout de segment : sa position monde, en blocs ; sa tangente unitaire, dans le sens de parcours de la voie ; son
     * haut, +Y (la voie native en retire la part le long de la tangente) ; le genre du segment qui en part ({@link #PLAIN}
     * au dernier bout d'une voie ouverte).
     */
    public record End(double x, double y, double z, double tx, double ty, double tz, double ux, double uy, double uz,
            int kind) {}

    /**
     * Une voie : ses bouts dans l'ordre de parcours. Ouverte, {@code n} segments ont {@code n + 1} bouts ; fermée, le
     * dernier segment revient au premier bout, et {@code n} segments ont {@code n} bouts.
     */
    public record Path(List<End> ends, boolean closed) {
        public Path {
            ends = List.copyOf(ends);
        }
    }

    /** {@return le même bout, parcouru dans l'autre sens} */
    public static End reversed(End end) {
        return new End(end.x(), end.y(), end.z(), -end.tx(), -end.ty(), -end.tz(), end.ux(), end.uy(), end.uz(),
                end.kind());
    }

    /** Un point de raccord, en demi-blocs à l'horizontale : deux bouts qui se touchent ont la même clé. */
    private record Point(int x2, int y, int z2) implements Comparable<Point> {
        private static final Comparator<Point> ORDER =
                Comparator.comparingInt(Point::x2).thenComparingInt(Point::y).thenComparingInt(Point::z2);

        @Override
        public int compareTo(Point other) {
            return ORDER.compare(this, other);
        }
    }

    /** Un segment : son bloc, ses deux bords. */
    private record Segment(Placed block, Point[] points, int[][] ports) {
        Point point(int side) {
            return points[side];
        }
    }

    private static Point pointOf(Placed block, int[] port) {
        return new Point(2 * block.x() + 1 + port[0], block.y() + port[2], 2 * block.z() + 1 + port[1]);
    }

    /**
     * Les voies que forment ces blocs de rail. Deux blocs à la même position : le dernier lu l'emporte.
     *
     * @param placed les blocs de rail lus
     * @return les voies, dans un ordre qui ne dépend que des blocs
     */
    public static List<Path> paths(Collection<Placed> placed) {
        Map<List<Integer>, Placed> byBlock = new HashMap<>();
        for (Placed block : placed) {
            byBlock.put(List.of(block.x(), block.y(), block.z()), block);
        }
        List<Placed> blocks = new ArrayList<>(byBlock.values());
        blocks.sort(Comparator.comparingInt(Placed::x).thenComparingInt(Placed::y).thenComparingInt(Placed::z));

        List<Segment> segments = new ArrayList<>(blocks.size());
        Map<Point, List<int[]>> touching = new TreeMap<>();
        for (Placed block : blocks) {
            int[][] ports = block.shape().ports;
            Point[] points = {pointOf(block, ports[0]), pointOf(block, ports[1])};
            int index = segments.size();
            segments.add(new Segment(block, points, ports));
            for (int side = 0; side < 2; side++) {
                touching.computeIfAbsent(points[side], key -> new ArrayList<>()).add(new int[] {index, side});
            }
        }

        boolean[] visited = new boolean[segments.size()];
        List<Path> paths = new ArrayList<>();
        // Les voies ouvertes, depuis leurs bouts libres dans l'ordre des points.
        for (Map.Entry<Point, List<int[]>> entry : touching.entrySet()) {
            if (entry.getValue().size() == 2) {
                continue;
            }
            for (int[] ref : entry.getValue()) {
                if (!visited[ref[0]]) {
                    paths.add(walk(segments, touching, visited, ref[0], ref[1], false));
                }
            }
        }
        // Les boucles, depuis le premier bloc de chacune.
        for (int index = 0; index < segments.size(); index++) {
            if (!visited[index]) {
                Segment segment = segments.get(index);
                int side = segment.point(0).compareTo(segment.point(1)) <= 0 ? 0 : 1;
                paths.add(walk(segments, touching, visited, index, side, true));
            }
        }
        return paths;
    }

    /** Parcourt une voie depuis le bord {@code side} du segment {@code start}. */
    private static Path walk(
            List<Segment> segments,
            Map<Point, List<int[]>> touching,
            boolean[] visited,
            int start,
            int side,
            boolean closed) {
        List<Integer> order = new ArrayList<>();
        List<Integer> entries = new ArrayList<>();
        int index = start;
        int entry = side;
        while (true) {
            visited[index] = true;
            order.add(index);
            entries.add(entry);
            Point exit = segments.get(index).point(1 - entry);
            List<int[]> refs = touching.get(exit);
            if (refs.size() != 2) {
                break;
            }
            int[] next = refs.get(0)[0] == index && refs.get(0)[1] == 1 - entry ? refs.get(1) : refs.get(0);
            if (visited[next[0]]) {
                break;
            }
            index = next[0];
            entry = next[1];
        }
        List<End> ends = new ArrayList<>(order.size() + 1);
        int count = order.size();
        for (int k = 0; k < count; k++) {
            Segment segment = segments.get(order.get(k));
            int in = entries.get(k);
            double own = slope(segment, in);
            double before = k > 0 ? slope(segments.get(order.get(k - 1)), entries.get(k - 1)) : closed
                    ? slope(segments.get(order.get(count - 1)), entries.get(count - 1))
                    : own;
            ends.add(end(segment.block(), segment.ports()[in], -1, (before + own) * 0.5, segment.block().kind()));
        }
        if (!closed) {
            Segment last = segments.get(order.get(count - 1));
            int out = 1 - entries.get(count - 1);
            ends.add(end(last.block(), last.ports()[out], 1, slope(last, entries.get(count - 1)), PLAIN));
        }
        return new Path(ends, closed);
    }

    /** La pente d'un segment parcouru depuis son bord {@code in} : la montée par bloc d'avance, −1, 0 ou 1. */
    private static double slope(Segment segment, int in) {
        return segment.ports()[1 - in][2] - segment.ports()[in][2];
    }

    /**
     * Le bout au bord {@code port} du bloc : {@code sign} −1 pour un bord où l'on entre (la tangente rentre dans le
     * bloc), +1 pour un bord d'où l'on sort.
     */
    private static End end(Placed block, int[] port, int sign, double slope, int kind) {
        double x = block.x() + 0.5 + 0.5 * port[0];
        double y = block.y() + port[2] + RAIL_HEIGHT;
        double z = block.z() + 0.5 + 0.5 * port[1];
        double tx = sign * port[0];
        double tz = sign * port[1];
        double norm = Math.sqrt(tx * tx + slope * slope + tz * tz);
        return new End(x, y, z, tx / norm, slope / norm, tz / norm, 0.0, 1.0, 0.0, kind);
    }
}
