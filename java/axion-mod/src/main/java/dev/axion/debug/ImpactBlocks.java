package dev.axion.debug;

import java.util.ArrayList;
import java.util.List;

/**
 * La lecture du bloc d'impacts du réseau (21.6, miroir de {@code ax_net::impact}) pour l'overlay {@code impacts} d'un client
 * d'un serveur distant (ADR-249) : point, normale et énergie de déformation, dans l'espace de la part de la région. Le rejeu,
 * lui, reste au natif (R-1675) : ceci ne sert qu'à dessiner. Logique pure ; un bloc illisible ne donne rien.
 */
public final class ImpactBlocks {

    /** Impacts lus d'un bloc, au plus. */
    private static final int MAX_IMPACTS = 64;

    private static final float POINT_STEPS_PER_METRE = 1024.0f;

    private static final float DIRECTION_MAX = Short.MAX_VALUE;

    /**
     * Un impact lu.
     *
     * @param region rang de la région
     * @param x le point, en mètres, espace de la part
     * @param y le point
     * @param z le point
     * @param nx la normale, unitaire, espace de la part
     * @param ny la normale
     * @param nz la normale
     * @param deformEnergy {@code E_def}, en joules
     */
    public record Hit(int region, float x, float y, float z, float nx, float ny, float nz, float deformEnergy) {}

    private ImpactBlocks() {}

    /** {@return les impacts d'un bloc, ou une liste vide s'il ne se lit pas} */
    public static List<Hit> read(byte[] block) {
        Cursor in = new Cursor(block);
        long count = in.varint();
        if (count <= 0 || count > MAX_IMPACTS) {
            return List.of();
        }
        List<Hit> hits = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            in.varint(); // écart de rang
            long region = in.varint();
            in.u8(); // nature
            in.varint(); // auteur
            float x = unzigzag(in.varint()) / POINT_STEPS_PER_METRE;
            float y = unzigzag(in.varint()) / POINT_STEPS_PER_METRE;
            float z = unzigzag(in.varint()) / POINT_STEPS_PER_METRE;
            short u = in.i16();
            short v = in.i16();
            if (in.u8() != 0) {
                in.i16();
                in.i16();
            }
            float energy = Float.intBitsToFloat(in.u24() << 8);
            in.u24(); // sigma
            in.u24(); // rayon
            in.u24(); // aire
            if (in.failed || region > 0xFFFF) {
                return List.of();
            }
            float[] n = direction(u, v);
            hits.add(new Hit((int) region, x, y, z, n[0], n[1], n[2], energy));
        }
        return in.at == block.length ? hits : List.of();
    }

    private static int unzigzag(long value) {
        int word = (int) value;
        return word >>> 1 ^ -(word & 1);
    }

    /** La direction d'un octaèdre, comme {@code decode_direction} du noyau. */
    private static float[] direction(short u, short v) {
        float x = u / DIRECTION_MAX;
        float y = v / DIRECTION_MAX;
        float z = 1.0f - Math.abs(x) - Math.abs(y);
        if (z < 0.0f) {
            float folded = (1.0f - Math.abs(y)) * (x < 0.0f ? -1.0f : 1.0f);
            y = (1.0f - Math.abs(x)) * (y < 0.0f ? -1.0f : 1.0f);
            x = folded;
        }
        float scale = (float) (1.0 / Math.sqrt(x * x + y * y + z * z));
        return new float[] {x * scale, y * scale, z * scale};
    }

    /** Les octets qui restent ; une lecture hors borne pose {@code failed} et rend zéro. */
    private static final class Cursor {
        private final byte[] bytes;
        private int at;
        private boolean failed;

        private Cursor(byte[] bytes) {
            this.bytes = bytes;
        }

        private int u8() {
            if (at >= bytes.length) {
                failed = true;
                return 0;
            }
            return bytes[at++] & 0xFF;
        }

        private short i16() {
            int low = u8();
            return (short) (low | u8() << 8);
        }

        private int u24() {
            int a = u8();
            int b = u8();
            return a | b << 8 | u8() << 16;
        }

        private long varint() {
            long value = 0;
            for (int shift = 0; shift <= 28; shift += 7) {
                int octet = u8();
                value |= (long) (octet & 0x7F) << shift;
                if ((octet & 0x80) == 0) {
                    return value;
                }
            }
            failed = true;
            return 0;
        }
    }
}
