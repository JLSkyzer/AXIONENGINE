package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-218 D6, tranche 8 : {@code SET_RAIL_REVERSE} (opcode 115, 16 octets : le handle, la marche, 4 octets à zéro), octet
 * pour octet comme le natif le lit ({@code SetRailReverse}), et le drapeau {@code REVERSE} du rapport d'un bogie.
 */
class RailReverseCommandTest {

    @Test
    @DisplayName("ADR-218 D6 : SET_RAIL_REVERSE, opcode 115, le handle puis la marche, 16 octets")
    void commande() {
        ByteBuffer in = ByteBuffer.wrap(new SimCommandStream().setRailReverse(12, 3, true).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        int at = 8;
        assertEquals(115, SimCommandStream.OP_SET_RAIL_REVERSE);
        assertEquals(SimCommandStream.OP_SET_RAIL_REVERSE, in.getInt(at));
        assertEquals(SimCommandStream.SET_RAIL_REVERSE_BYTES, in.getInt(at + 4));
        assertEquals(12, in.getInt(at + 8), "rang du handle");
        assertEquals(3, in.getInt(at + 12), "génération");
        assertEquals(1, in.getInt(at + 16), "marche arrière");
        assertEquals(0, in.getInt(at + 20), "réservé");
        in = ByteBuffer.wrap(new SimCommandStream().setRailReverse(1, 1, false).toBytes())
                .order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0, in.getInt(at + 16), "marche avant");
    }

    @Test
    @DisplayName("ADR-218 D6 : le drapeau REVERSE du rapport d'un bogie, le sixième bit")
    void rapport() {
        BogieReport arriere = new BogieReport(1, 1, 0, BogieReport.ON_TRACK | BogieReport.REVERSE, 0, 0, 0f, 0f, 0f, 0f,
                0f);
        BogieReport avant = new BogieReport(1, 1, 0, BogieReport.ON_TRACK, 0, 0, 0f, 0f, 0f, 0f, 0f);
        assertEquals(1 << 5, BogieReport.REVERSE);
        assertTrue(arriere.reverse());
        assertFalse(avant.reverse());
        assertTrue(arriere.onTrack() && arriere.section() == 0, "ni la tenue à la voie ni la section n'en dépendent");
    }
}
