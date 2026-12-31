package dev.axion.render;

import dev.axion.render.DeformPage.Layer;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Des tampons {@code DEFORM_OUT} (DM-12) bâtis à la main, et un {@code Uploader} qui note ce qu'on lui demande. */
final class DeformTestPages {

    private DeformTestPages() {}

    /** Une page, son en-tête de 32 octets compris. */
    static byte[] page(int assembly, int generation, int region, int page, int count, Layer layer, float step,
            int version, int[] res, byte[] data) {
        ByteBuffer out = ByteBuffer.allocate(DeformPage.HEADER_BYTES + layer.pageBytes()).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0, assembly);
        out.putInt(4, generation);
        out.putShort(8, (short) region);
        out.putShort(10, (short) page);
        out.putShort(12, (short) count);
        out.put(14, (byte) layer.ordinal());
        out.putFloat(16, step);
        out.putInt(20, version);
        out.put(24, (byte) res[0]);
        out.put(25, (byte) res[1]);
        out.put(26, (byte) res[2]);
        System.arraycopy(data, 0, out.array(), DeformPage.HEADER_BYTES, Math.min(data.length, layer.pageBytes()));
        return out.array();
    }

    /** Les pages plastiques d'une région dont chaque nœud porte {@code value(node)} pas entiers. */
    static byte[] plastic(int assembly, int generation, int region, int[] res, float step, int version,
            java.util.function.IntFunction<int[]> value) {
        int nodes = res[0] * res[1] * res[2];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int page = 0; page * DeformPage.PAGE_NODES < nodes; page++) {
            byte[] data = new byte[Layer.PLASTIC.pageBytes()];
            int count = Math.min(DeformPage.PAGE_NODES, nodes - page * DeformPage.PAGE_NODES);
            for (int at = 0; at < count; at++) {
                int[] v = value.apply(page * DeformPage.PAGE_NODES + at);
                for (int c = 0; c < 3; c++) {
                    data[at * 4 + c] = (byte) v[c];
                }
            }
            out.writeBytes(page(assembly, generation, region, page, count, Layer.PLASTIC, step, version, res, data));
        }
        return out.toByteArray();
    }

    /** Les pages élastiques : chaque nœud porte {@code value(node)} mètres, en {@code f16}. */
    static byte[] elastic(int assembly, int generation, int region, int[] res, float step, int version,
            java.util.function.IntFunction<float[]> value) {
        int nodes = res[0] * res[1] * res[2];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int page = 0; page * DeformPage.PAGE_NODES < nodes; page++) {
            byte[] data = new byte[Layer.ELASTIC.pageBytes()];
            int count = Math.min(DeformPage.PAGE_NODES, nodes - page * DeformPage.PAGE_NODES);
            for (int at = 0; at < count; at++) {
                float[] v = value.apply(page * DeformPage.PAGE_NODES + at);
                for (int c = 0; c < 3; c++) {
                    short bits = toHalf(v[c]);
                    data[at * 8 + c * 2] = (byte) bits;
                    data[at * 8 + c * 2 + 1] = (byte) (bits >> 8);
                }
            }
            out.writeBytes(page(assembly, generation, region, page, count, Layer.ELASTIC, step, version, res, data));
        }
        return out.toByteArray();
    }

    /**
     * Une page de résidus : {@code {sommet, qx, qy, qz}} par entrée, le reste à zéro ; un cinquième entier, s'il y en a un,
     * est l'octet de drapeaux de l'entrée (schéma 2).
     */
    static byte[] residuals(int assembly, int generation, int region, int page, int[] res, float step, int version,
            int[][] entries, int count) {
        byte[] data = new byte[Layer.RESIDUAL.pageBytes()];
        for (int at = 0; at < entries.length; at++) {
            int o = at * 8;
            for (int b = 0; b < 4; b++) {
                data[o + b] = (byte) (entries[at][0] >> (8 * b));
            }
            data[o + 4] = (byte) entries[at][1];
            data[o + 5] = (byte) entries[at][2];
            data[o + 6] = (byte) entries[at][3];
            if (entries[at].length > 4) {
                data[o + 7] = (byte) entries[at][4];
            }
        }
        return page(assembly, generation, region, page, count, Layer.RESIDUAL, step, version, res, data);
    }

    /** {@return les 16 bits d'un {@code f16} IEEE 754 pour une valeur normale ou nulle, arrondie au plus proche} */
    static short toHalf(float value) {
        int bits = Float.floatToIntBits(value);
        int sign = bits >>> 16 & 0x8000;
        int exponent = (bits >>> 23 & 0xFF) - 127 + 15;
        int mantissa = bits & 0x7FFFFF;
        if (value == 0.0f) {
            return (short) sign;
        }
        if (exponent <= 0) {
            // Sous-normal : décalé, arrondi au plus proche.
            int shifted = (mantissa | 0x800000) >> (13 - exponent);
            return (short) (sign | (shifted + 1 >> 1));
        }
        int rounded = (exponent << 10 | mantissa >> 13) + (mantissa >> 12 & 1);
        return (short) (sign | rounded);
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    /** Ce que le store a demandé au GPU. Comme un vrai : ce qui n'a jamais été écrit contient n'importe quoi. */
    static final class Recorder implements DeformStore.Uploader {
        private static final byte NEVER_WRITTEN = 0x5A;

        final int[] capacity = new int[3];
        final List<int[]> writes = new ArrayList<>();
        final byte[][][] contents = new byte[3][4096][];
        int grows;
        int clears;

        @Override
        public void grow(Layer layer, int pages) {
            for (int slot = capacity[layer.ordinal()]; slot < pages; slot++) {
                byte[] raw = new byte[layer.pageBytes()];
                java.util.Arrays.fill(raw, NEVER_WRITTEN);
                contents[layer.ordinal()][slot] = raw;
            }
            capacity[layer.ordinal()] = pages;
            grows++;
        }

        @Override
        public void write(Layer layer, int slot, byte[] page) {
            writes.add(new int[] {layer.ordinal(), slot});
            contents[layer.ordinal()][slot] = page.clone();
        }

        @Override
        public void clear(Layer layer, int slot, int pages) {
            clears++;
            for (int at = slot; at < slot + pages; at++) {
                contents[layer.ordinal()][at] = new byte[layer.pageBytes()];
            }
        }

        @Override
        public void shrink(Layer layer, int pages) {
            java.util.Arrays.fill(contents[layer.ordinal()], null);
            capacity[layer.ordinal()] = 0;
            grow(layer, pages);
        }
    }
}
