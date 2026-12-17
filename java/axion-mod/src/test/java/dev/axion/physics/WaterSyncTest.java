package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.definition.Water;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D2 : l'eau d'une assembly ne repart vers un monde que lorsqu'elle change, et s'écrit au format du natif. */
class WaterSyncTest {

    private static Water.Wire coque(float amortissement) {
        return new Water.Wire(Water.FLAG_DAMPING, new float[3], amortissement, List.of(
                new SimCommandStream.FloatEntry(0, 0.6f, new float[] {-1.7f, 0f, 0f}, new float[] {0f, 0f, 0f, 1f},
                        new float[] {0.6f, 0.5f, 2f})));
    }

    private static int commandes(WaterSync sync, Map<Integer, Water.Wire> eau) {
        SimCommandStream out = new SimCommandStream();
        sync.encode(eau, 1, out);
        return out.count();
    }

    @Test
    @DisplayName("ADR-213 D2 : un corps neuf la reçoit ; la même, non ; un réglage, de nouveau ; un corps refait, de nouveau")
    void neRepartQueCeQuiChange() {
        WaterSync sync = new WaterSync();
        assertEquals(1, commandes(sync, Map.of(3, coque(0.3f))));
        assertEquals(0, commandes(sync, Map.of(3, coque(0.3f))));
        assertEquals(1, commandes(sync, Map.of(3, coque(1.0f))), "l'amortissement réglé repart");
        sync.forget(3);
        assertEquals(1, commandes(sync, Map.of(3, coque(1.0f))), "un corps refait la reçoit");
    }

    @Test
    @DisplayName("ADR-213 D2 : SET_WATER, opcode 55, en-tête de 28 octets puis 48 par flotteur")
    void octets() {
        SimCommandStream out = new SimCommandStream();
        out.setWater(3, 1, Water.FLAG_DRAG | Water.FLAG_DAMPING, new float[] {2.4f, 3f, 0.4f}, 0.3f,
                coque(0.3f).floats());
        byte[] bytes = out.toBytes();
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        // En-tête du flux, puis en-tête de commande : opcode, taille.
        int at = SimCommandStream.STREAM_HEADER_BYTES;
        assertEquals(SimCommandStream.OP_SET_WATER, buffer.getInt(at));
        assertEquals(55, SimCommandStream.OP_SET_WATER);
        assertEquals(SimCommandStream.SET_WATER_BYTES + SimCommandStream.FLOAT_BYTES, buffer.getInt(at + 4));
        int payload = at + 8;
        assertEquals(3, buffer.getInt(payload));
        assertEquals(1, buffer.getShort(payload + 8));
        assertEquals(3, buffer.getShort(payload + 10));
        assertEquals(2.4f, buffer.getFloat(payload + 12));
        assertEquals(0.4f, buffer.getFloat(payload + 20));
        assertEquals(0.3f, buffer.getFloat(payload + 24));
        int entry = payload + SimCommandStream.SET_WATER_BYTES;
        assertEquals(0.6f, buffer.getFloat(entry + 4));
        assertEquals(-1.7f, buffer.getFloat(entry + 8));
        assertEquals(1f, buffer.getFloat(entry + 32));
        assertEquals(2f, buffer.getFloat(entry + 44));
        assertEquals(entry + SimCommandStream.FLOAT_BYTES + 4, bytes.length, "76 octets, alignés sur 8");
    }
}
