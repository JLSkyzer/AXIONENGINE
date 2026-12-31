package dev.axion.damage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.damage.RegionView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1747 (R-2283) : le bloc d'{@code axion_deform_read}, lu du côté Java. */
class SheetReadingTest {

    private static final List<String> PARTS = List.of("chassis", "capot");

    /** Une région du bloc : 24 octets puis son nom. */
    private static void region(ByteBuffer out, int part, int x, int y, int z, boolean ruptured, String name, int torn,
            float mean, float max, float strain) {
        byte[] text = name.getBytes(StandardCharsets.UTF_8);
        out.putShort((short) part).put((byte) x).put((byte) y).put((byte) z).put((byte) (ruptured ? 1 : 0));
        out.putShort((short) text.length).putInt(torn).putFloat(mean).putFloat(max).putFloat(strain).put(text);
    }

    private static byte[] bloc() {
        ByteBuffer out = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(3).putInt(2);
        region(out, 1, 4, 2, 2, false, "capot.t0", 0, 0.01f, 0.05f, 0.1f);
        region(out, 1, 4, 4, 3, true, "tôle", 7, 0.05f, 0.25f, 0.4f);
        region(out, 0, 255, 2, 2, false, "chassis", 0, 0f, 0f, 0f);
        return Arrays.copyOf(out.array(), out.position());
    }

    @Test
    @DisplayName("T-1747 : niveau, nom, part, grille, mesures et rupture de chaque région sont ceux du bloc")
    void lit() {
        byte[] bytes = bloc();
        SheetReading lu = SheetReading.decode(bytes, bytes.length, PARTS);
        assertEquals(2, lu.level());
        assertEquals(List.of("capot.t0", "tôle", "chassis"), lu.regions().stream().map(RegionView::name).toList());
        assertEquals(new RegionView("tôle", "capot", 4, 4, 3, 0.25f, 0.05f, 0.4f, 7, true), lu.regions().get(1));
        assertEquals(255, lu.regions().get(2).nodesX(), "un octet non signé");
        assertTrue(lu.regions().get(1).isDeformed());
        assertFalse(lu.regions().get(2).isDeformed());
    }

    @Test
    @DisplayName("T-1747 : une part à plusieurs régions prend leur pire, et leur moyenne pesée par les nœuds")
    void parPart() {
        byte[] bytes = bloc();
        SheetReading lu = SheetReading.decode(bytes, bytes.length, PARTS);
        assertEquals(0.25f, lu.maxDisplacement("capot"));
        assertEquals(0.4f, lu.maxStrain("capot"));
        // 16 nœuds à 1 cm, 48 nœuds à 5 cm.
        assertEquals((16 * 0.01f + 48 * 0.05f) / 64, lu.meanDisplacement("capot"), 1e-6f);
        assertEquals(0f, lu.meanDisplacement("sans région"));
    }

    @Test
    @DisplayName("T-1747 : un bloc coupé, trop long ou au compte absurde est refusé, jamais lu à moitié")
    void refuse() {
        byte[] bytes = bloc();
        for (int length : new int[] {0, 7, 8, 40, bytes.length - 1}) {
            assertThrows(IllegalStateException.class, () -> SheetReading.decode(bytes, length, PARTS), length + " octets");
        }
        byte[] long1 = Arrays.copyOf(bytes, bytes.length + 1);
        assertThrows(IllegalStateException.class, () -> SheetReading.decode(long1, long1.length, PARTS));
        byte[] absurde = bytes.clone();
        ByteBuffer.wrap(absurde).order(ByteOrder.LITTLE_ENDIAN).putInt(0, Integer.MAX_VALUE);
        assertThrows(IllegalStateException.class, () -> SheetReading.decode(absurde, absurde.length, PARTS));
    }
}
