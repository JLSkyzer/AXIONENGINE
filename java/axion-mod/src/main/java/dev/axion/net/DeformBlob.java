package dev.axion.net;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * L'instantané de déformation du natif (22.3, version {@value #VERSION}), découpé par région sans ouvrir une seule trame
 * (ADR-240 D4). Little-endian :
 *
 * <pre>
 * version u8 | portée u8 (0 : l'engin entier, 1 : ces régions seules) | nombre u16
 * par région : index u16 | résolution u8 x 3 | pas f32 | drapeaux u8 | last_seq u32 | longueur u32 | empreinte du nom u64 | trame
 * </pre>
 *
 * <p>Logique pure. Le natif juge le contenu ; ici, seules les longueurs se vérifient.
 */
public final class DeformBlob {

    /** La version du format ({@code ax_deform::snapshot::VERSION}). */
    public static final int VERSION = 2;

    /** Octets de l'en-tête. */
    static final int HEADER_BYTES = 4;

    /** Octets de l'en-tête d'une région : l'empreinte du nom de la région y est (ADR-241 D2), que le natif juge. */
    static final int REGION_HEADER_BYTES = 26;

    private static final int LENGTH_AT = 14;

    /** Portée : l'engin entier ; une région absente est au repos. */
    private static final byte WHOLE = 0;

    /** Portée : ces régions seules. */
    private static final byte PARTIAL = 1;

    private DeformBlob() {}

    /**
     * Une région d'un instantané.
     *
     * @param region son rang dans la definition
     * @param offset où son enregistrement commence
     * @param length ses octets, en-tête compris
     */
    record Slice(int region, int offset, int length) {}

    /**
     * {@return les régions d'un instantané, dans leur ordre}
     *
     * @param blob l'instantané
     * @throws MalformedPacketException s'il est tronqué, d'une autre version, ou suivi d'octets en trop
     */
    static List<Slice> regions(byte[] blob) throws MalformedPacketException {
        if (blob.length < HEADER_BYTES || blob[0] != VERSION || blob[1] < WHOLE || blob[1] > PARTIAL) {
            throw new MalformedPacketException("en-tête d'instantané de déformation illisible");
        }
        ByteBuffer in = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
        int count = in.getShort(2) & 0xFFFF;
        List<Slice> out = new ArrayList<>(Math.min(count, blob.length / REGION_HEADER_BYTES));
        int at = HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            if (blob.length - at < REGION_HEADER_BYTES) {
                throw new MalformedPacketException("instantané de déformation tronqué");
            }
            long length = REGION_HEADER_BYTES + Integer.toUnsignedLong(in.getInt(at + LENGTH_AT));
            if (length > blob.length - at) {
                throw new MalformedPacketException("instantané de déformation tronqué");
            }
            out.add(new Slice(in.getShort(at) & 0xFFFF, at, (int) length));
            at += (int) length;
        }
        if (at != blob.length) {
            throw new MalformedPacketException((blob.length - at) + " octet(s) après un instantané de déformation");
        }
        return out;
    }

    /** {@return vrai si l'instantané couvre l'engin entier} */
    static boolean whole(byte[] blob) {
        return blob.length > 1 && blob[1] == WHOLE;
    }

    /**
     * {@return un instantané fait de régions d'un autre}
     *
     * @param blob l'instantané d'origine
     * @param whole vrai si les régions absentes sont au repos
     * @param slices les régions gardées, dans leur ordre
     */
    static byte[] pick(byte[] blob, boolean whole, List<Slice> slices) {
        int size = HEADER_BYTES;
        for (Slice slice : slices) {
            size += slice.length();
        }
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) VERSION).put(whole ? WHOLE : PARTIAL).putShort((short) slices.size());
        for (Slice slice : slices) {
            out.put(blob, slice.offset(), slice.length());
        }
        return out.array();
    }
}
