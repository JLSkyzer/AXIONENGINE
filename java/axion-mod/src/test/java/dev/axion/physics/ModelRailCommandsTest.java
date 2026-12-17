package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-218, tranche 3 : {@code SET_RAIL_TRACK} pour une voie de modèle — {@code EXTRA}, le corps porteur et les sections
 * — et pour les seules commandes d'une voie — {@code CONTROLS} —, octet pour octet comme le natif les lit
 * ({@code RailTrackExtra}, {@code RailSectionDesc}, {@code RailTrackControls}, 16 octets chacun ; T-499).
 */
class ModelRailCommandsTest {

    private static ByteBuffer premiere(SimCommandStream stream) {
        return ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    @DisplayName("ADR-218 D2 : une voie de modèle — en-tête, porteur, bouts au corps, sections")
    void voieDeModele() {
        SimCommandStream stream = new SimCommandStream().setModelRailTrack(9, 1 << 30, 12, 3, 2,
                List.of(new float[] {1, 2, 3, 0, 0, -1, 0, 1, 0}, new float[] {4, 5, 6, -1, 0, 0, 0, 1, 0}), true,
                List.of(new SimCommandStream.RailSection(1, 0, 2, 1.5f, 800f)));
        ByteBuffer in = premiere(stream);
        int at = 8;
        assertEquals(SimCommandStream.OP_SET_RAIL_TRACK, in.getInt(at));
        assertEquals(16 + 16 + 2 * 56 + 16, in.getInt(at + 4));
        int p = at + 8;
        assertEquals(9L, in.getLong(p));
        assertEquals(1 << 30, in.getInt(p + 8));
        assertEquals(2, in.getShort(p + 12));
        assertEquals(SimCommandStream.RAIL_TRACK_EXTRA | SimCommandStream.RAIL_TRACK_CLOSED, in.getShort(p + 14));
        assertEquals(12, in.getInt(p + 16), "rang du handle");
        assertEquals(3, in.getInt(p + 20), "génération");
        assertEquals(2, in.getShort(p + 24), "corps");
        assertEquals(1, in.getShort(p + 26), "sections");
        int bout = p + 32 + 56;
        assertEquals(4.0, in.getDouble(bout));
        assertEquals(6.0, in.getDouble(bout + 16));
        assertEquals(-1f, in.getFloat(bout + 24));
        assertEquals(1f, in.getFloat(bout + 40));
        int section = p + 32 + 2 * 56;
        assertEquals(1, in.getShort(section));
        assertEquals(0, in.getShort(section + 2));
        assertEquals(2, in.get(section + 4));
        assertEquals(1.5f, in.getFloat(section + 8));
        assertEquals(800f, in.getFloat(section + 12));
    }

    @Test
    @DisplayName("ADR-218 D6 : les commandes d'une voie — sections en marche et aiguillages")
    void commandes() {
        ByteBuffer in = premiere(new SimCommandStream().setRailControls(4, 77, 0b101, SimCommandStream.NO_RAIL_TRACK,
                78));
        int p = 16;
        assertEquals(32, in.getInt(12));
        assertEquals(4L, in.getLong(p));
        assertEquals(77, in.getInt(p + 8));
        assertEquals(0, in.getShort(p + 12));
        assertEquals(SimCommandStream.RAIL_TRACK_CONTROLS, in.getShort(p + 14));
        assertEquals(0b101, in.getInt(p + 16));
        assertEquals(-1, in.getInt(p + 20));
        assertEquals(78, in.getInt(p + 24));
    }

    @Test
    @DisplayName("ADR-218 : une voie de modèle refusée se nomme avant de partir")
    void refus() {
        List<float[]> un = List.of(new float[9]);
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setModelRailTrack(0, 1, 1, 1, 0,
                un, false, List.of()));
        List<float[]> deux = List.of(new float[9], new float[9]);
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setModelRailTrack(0, 1, 1, 1, 0,
                deux, false, Collections.nCopies(33, new SimCommandStream.RailSection(0, 1, 1, 1, 1))));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setModelRailTrack(0, -1, 1, 1, 0,
                deux, false, List.of()));
    }
}
