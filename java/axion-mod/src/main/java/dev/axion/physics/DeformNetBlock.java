package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Les impacts qu'une région d'une assembly vient de prendre (ADR-240 D3), lus de {@code DEFORM_NET} (miroir de
 * {@code DeformBlock}) : l'en-tête se lit, le bloc du réseau reste opaque. Seul le rang de sa région y est cherché, au
 * premier impact : un bloc n'en porte qu'une.
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération de ce handle
 * @param region rang de la région dans la definition
 * @param impacts nombre d'impacts
 * @param bytes le bloc, tel qu'il voyage
 */
public record DeformNetBlock(int handleIndex, int handleGeneration, int region, int impacts, byte[] bytes) {

    /** Octets de l'en-tête d'un bloc. */
    public static final int HEADER_BYTES = 16;

    /**
     * Lit les blocs d'une charge. Ce qui ne se lit pas arrête la lecture : ce qui précède sert.
     *
     * @param buffer la vue du tampon, petit-boutiste (R-271)
     * @param base où la charge commence
     * @param length ses octets
     * @return les blocs, dans leur ordre
     */
    public static List<DeformNetBlock> decode(ByteBuffer buffer, int base, int length) {
        List<DeformNetBlock> out = new ArrayList<>();
        if (base < 0 || length < 0 || (long) base + length > buffer.capacity()) {
            return out;
        }
        int at = base;
        int end = base + length;
        while (end - at >= HEADER_BYTES) {
            long bytes = Integer.toUnsignedLong(buffer.getInt(at + 12));
            long next = at + HEADER_BYTES + (bytes + 7 & ~7L);
            if (bytes == 0 || next > end) {
                return out;
            }
            byte[] block = new byte[(int) bytes];
            buffer.get(at + HEADER_BYTES, block);
            int region = regionOf(block);
            if (region < 0) {
                return out;
            }
            out.add(new DeformNetBlock(buffer.getInt(at), buffer.getInt(at + 4), region, buffer.getInt(at + 8), block));
            at = (int) next;
        }
        return out;
    }

    /** {@return la région du premier impact : le troisième varint, après le nombre et l'écart de rang ; -1 si illisible} */
    static int regionOf(byte[] block) {
        int at = 0;
        long value = 0;
        for (int field = 0; field < 3; field++) {
            value = 0;
            int shift = 0;
            boolean more = true;
            while (more) {
                if (at >= block.length || shift > 28) {
                    return -1;
                }
                int octet = block[at++] & 0xFF;
                value |= (long) (octet & 0x7F) << shift;
                shift += 7;
                more = (octet & 0x80) != 0;
            }
        }
        return value > 0xFFFF ? -1 : (int) value;
    }
}
