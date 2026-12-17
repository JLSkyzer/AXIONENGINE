package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Épingle le décodage de la section des pattes de {@code SIM_OUT} (schéma 17, ADR-219 D5) sur la disposition figée de
 * {@code LegReport} : 128 octets, little-endian, posés aux offsets du natif.
 */
class LegReportTest {

    private static void record(ByteBuffer buffer, int at, int index, int flags, int count, float first) {
        buffer.putInt(at, 7);
        buffer.putInt(at + 4, 3);
        buffer.putShort(at + 8, (short) index);
        buffer.put(at + 10, (byte) flags);
        buffer.put(at + 11, (byte) count);
        for (int value = 0; value < count * 3 && value < 27; value++) {
            buffer.putFloat(at + 16 + value * 4, first + value);
        }
    }

    private static ByteBuffer section(int count) {
        ByteBuffer buffer = ByteBuffer.allocate(LegReport.SECTION_HEADER_BYTES + count * LegReport.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(0, count);
        return buffer;
    }

    @Test
    void decodeLitLesChampsAuxOffsetsFiges() {
        assertEquals(128, LegReport.BYTES);
        ByteBuffer buffer = section(2);
        record(buffer, 8, 0, LegReport.STANCE | LegReport.ON_GROUND, 3, 1f);
        record(buffer, 136, 5, LegReport.ON_GROUND, 9, 100f);

        List<LegReport> legs = LegReport.decodeSection(buffer, 0);

        assertEquals(2, legs.size());
        LegReport first = legs.get(0);
        assertEquals(7, first.handleIndex());
        assertEquals(3, first.handleGeneration());
        assertEquals(0, first.index());
        assertEquals(3, first.flags());
        assertArrayEquals(new float[] {1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f}, first.points(), 0f);
        assertEquals(5, legs.get(1).index());
        assertEquals(27, legs.get(1).points().length);
        assertEquals(126f, legs.get(1).points()[26], 0f);
    }

    @Test
    void uneSectionTronqueeOuUnCompteFauxNeLisentRien() {
        ByteBuffer buffer = section(1);
        buffer.putInt(0, 2);
        assertTrue(LegReport.decodeSection(buffer, 0).isEmpty(), "deux annoncées, une seule couverte");
        assertTrue(LegReport.decodeSection(buffer, buffer.capacity() - 4).isEmpty(), "en-tête hors du tampon");
    }

    @Test
    void unNombreDePointsHorsBornesOuUnPointNonFiniSontIgnores() {
        ByteBuffer buffer = section(3);
        record(buffer, 8, 0, 0, 1, 0f);
        record(buffer, 136, 1, 0, 10, 0f);
        record(buffer, 264, 2, 0, 2, Float.NaN);
        assertTrue(LegReport.decodeSection(buffer, 0).isEmpty());
    }
}
