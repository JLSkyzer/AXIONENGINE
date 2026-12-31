package dev.axion.damage;

import dev.axion.api.damage.RegionView;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Ce que le natif dit de la tôle d'une assembly (R-2283, ADR-243 D16) : le bloc d'{@code axion_deform_read}, lu une fois. Logique
 * pure.
 *
 * @param level le niveau de qualité, de 0 à 4
 * @param regions les régions, dans l'ordre de leur rang
 */
public record SheetReading(int level, List<RegionView> regions) {

    /** Une assembly sans région, ou dont ce côté ne tient pas le champ. */
    public static final SheetReading NONE = new SheetReading(0, List.of());

    /** Octets de l'en-tête du bloc. */
    static final int HEADER_BYTES = 8;
    /** Octets d'une région, son nom non compris. */
    static final int REGION_BYTES = 24;
    private static final int RUPTURED = 1;

    /**
     * Copie la liste des régions.
     *
     * @param level le niveau de qualité, de 0 à 4
     * @param regions les régions, dans l'ordre de leur rang
     */
    public SheetReading {
        regions = List.copyOf(regions);
    }

    /**
     * {@return ce que dit un bloc}
     *
     * @param bytes le bloc
     * @param length ses octets utiles
     * @param parts le nom de chaque part de la definition, par rang
     * @throws IllegalStateException si le bloc n'est pas de la forme convenue : le natif et ce code ne se parlent plus
     */
    public static SheetReading decode(byte[] bytes, int length, List<String> parts) {
        ByteBuffer in = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        try {
            int count = in.getInt();
            int level = in.getInt();
            if (count < 0 || (long) count * REGION_BYTES > in.remaining()) {
                throw new IllegalStateException("tôle illisible : " + count + " régions en " + length + " octets");
            }
            List<RegionView> regions = new ArrayList<>(count);
            for (int rank = 0; rank < count; rank++) {
                int part = Short.toUnsignedInt(in.getShort());
                int x = Byte.toUnsignedInt(in.get());
                int y = Byte.toUnsignedInt(in.get());
                int z = Byte.toUnsignedInt(in.get());
                boolean ruptured = (in.get() & RUPTURED) != 0;
                byte[] name = new byte[Short.toUnsignedInt(in.getShort())];
                int torn = in.getInt();
                float mean = in.getFloat();
                float max = in.getFloat();
                float strain = in.getFloat();
                in.get(name);
                regions.add(new RegionView(new String(name, StandardCharsets.UTF_8),
                        part < parts.size() ? parts.get(part) : "", x, y, z, max, mean, strain, torn, ruptured));
            }
            if (in.hasRemaining()) {
                throw new IllegalStateException("tôle illisible : " + in.remaining() + " octets de trop");
            }
            return new SheetReading(level, regions);
        } catch (BufferUnderflowException cut) {
            throw new IllegalStateException("tôle illisible : bloc coupé à " + length + " octets", cut);
        }
    }

    /** {@return le plus grand déplacement de la tôle d'une part, en mètres} */
    public float maxDisplacement(String part) {
        float max = 0f;
        for (RegionView region : regions) {
            max = region.part().equals(part) ? Math.max(max, region.maxDisplacement()) : max;
        }
        return max;
    }

    /** {@return la plus grande déformation relative de la tôle d'une part} */
    public float maxStrain(String part) {
        float max = 0f;
        for (RegionView region : regions) {
            max = region.part().equals(part) ? Math.max(max, region.maxStrain()) : max;
        }
        return max;
    }

    /** {@return le déplacement moyen des nœuds de la tôle d'une part, en mètres : chaque région y pèse ses nœuds} */
    public float meanDisplacement(String part) {
        double sum = 0.0;
        long nodes = 0;
        for (RegionView region : regions) {
            if (region.part().equals(part)) {
                sum += (double) region.meanDisplacement() * region.nodes();
                nodes += region.nodes();
            }
        }
        return nodes == 0 ? 0f : (float) (sum / nodes);
    }
}
