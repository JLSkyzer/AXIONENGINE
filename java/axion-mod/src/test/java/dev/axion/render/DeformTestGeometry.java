package dev.axion.render;

import dev.axion.definition.DefinitionIds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Les sections {@code DEFM}, {@code STRC} et {@code NODE} d'un asset de deux parts, bâties à la main (ADR-119, DM-08). */
final class DeformTestGeometry {

    private DeformTestGeometry() {}

    /** Une région à bâtir. */
    record Region(String name, int part, int[] res, float[] center, float[] half, float[] rotation) {}

    /** Un node à bâtir : parent, translation, quaternion, échelle. */
    record Node(int parent, float[] translation, float[] rotation, float[] scale) {}

    static Node node(int parent, float tx, float ty, float tz) {
        return new Node(parent, new float[] {tx, ty, tz}, new float[] {0, 0, 0, 1}, new float[] {1, 1, 1});
    }

    static byte[] defm(List<Region> regions) {
        return defm(regions, new int[0][]);
    }

    /** {@code DEFM} avec ses meshes découpés : une paire {@code {source, découpé}} chacun. */
    static byte[] defm(List<Region> regions, int[][] refined) {
        int names = 0;
        for (Region region : regions) {
            names += 1 + region.name().getBytes(StandardCharsets.UTF_8).length;
        }
        ByteBuffer out = ByteBuffer.allocate(32 + regions.size() * 88 + refined.length * 8 + names)
                .order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0, 2);
        out.putInt(4, regions.size());
        out.putInt(20, names);
        out.putInt(24, refined.length);
        for (int rank = 0; rank < regions.size(); rank++) {
            Region region = regions.get(rank);
            int at = 32 + rank * 88;
            out.putLong(at, DefinitionIds.hash(region.name()));
            out.putShort(at + 12, (short) region.part());
            for (int axis = 0; axis < 3; axis++) {
                out.put(at + 14 + axis, (byte) region.res()[axis]);
                out.putFloat(at + 20 + axis * 4, region.center()[axis]);
                out.putFloat(at + 32 + axis * 4, region.half()[axis]);
            }
            for (int c = 0; c < 4; c++) {
                out.putFloat(at + 44 + c * 4, region.rotation()[c]);
            }
        }
        int cursor = 32 + regions.size() * 88;
        for (int[] entry : refined) {
            out.putInt(cursor, entry[0]);
            out.putInt(cursor + 4, entry[1]);
            cursor += 8;
        }
        for (Region region : regions) {
            byte[] name = region.name().getBytes(StandardCharsets.UTF_8);
            out.put(cursor++, (byte) name.length);
            for (byte b : name) {
                out.put(cursor++, b);
            }
        }
        return out.array();
    }

    /** {@code STRC} : une part par nom, de racine le node donné. */
    static byte[] strc(String[] parts, int[] roots) {
        ByteBuffer out = ByteBuffer.allocate(16 + parts.length * 24).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0, 1);
        out.putInt(4, parts.length);
        for (int part = 0; part < parts.length; part++) {
            out.putLong(16 + part * 24, DefinitionIds.hash(parts[part]));
            out.putInt(16 + part * 24 + 8, roots[part]);
        }
        return out.array();
    }

    static byte[] nodes(List<Node> nodes) {
        ByteBuffer out = ByteBuffer.allocate(8 + nodes.size() * 80).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0, nodes.size());
        for (int rank = 0; rank < nodes.size(); rank++) {
            Node node = nodes.get(rank);
            int at = 8 + rank * 80;
            out.putInt(at + 8, node.parent());
            for (int c = 0; c < 3; c++) {
                out.putFloat(at + 12 + c * 4, node.translation()[c]);
                out.putFloat(at + 40 + c * 4, node.scale()[c]);
            }
            for (int c = 0; c < 4; c++) {
                out.putFloat(at + 24 + c * 4, node.rotation()[c]);
            }
        }
        return out.array();
    }

    /** Deux parts, {@code door} (racine : node 1, à (10, 0, 0)) et {@code hood} (node 2, à (0, 5, 0) sous la racine). */
    static DeformGeometry twoParts(List<Region> regions) {
        return twoParts(regions, new int[0][]);
    }

    /** Les mêmes, avec des meshes découpés. */
    static DeformGeometry twoParts(List<Region> regions, int[][] refined) {
        return DeformGeometry.parse(defm(regions, refined), strc(new String[] {"door", "hood"}, new int[] {1, 2}),
                nodes(List.of(node(-1, 0, 0, 0), node(0, 10, 0, 0), node(0, 0, 5, 0))));
    }

    static Region region(String name, int part, int res, float cx, float cy, float cz, float half) {
        return new Region(name, part, new int[] {res, res, res}, new float[] {cx, cy, cz}, new float[] {half, half, half},
                new float[] {0, 0, 0, 1});
    }
}
