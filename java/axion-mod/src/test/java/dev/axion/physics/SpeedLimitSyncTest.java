package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-211 D7 : la vitesse maximale de chaque assembly d'un monde prédit, véhicule et membres, renvoyée à bon escient. */
class SpeedLimitSyncTest {

    /** Les couples (rang, borne) des {@code SET_SPEED_LIMIT} d'un flux, dans l'ordre. */
    private static List<String> limits(SimCommandStream stream) {
        ByteBuffer b = ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        List<String> out = new ArrayList<>();
        int at = 8;
        while (at < b.limit()) {
            int op = b.getInt(at);
            int length = b.getInt(at + 4);
            if (op == SimCommandStream.OP_SET_SPEED_LIMIT) {
                out.add(b.getInt(at + 8) + "=" + b.getFloat(at + 16));
            }
            at += 8 + ((length + 7) & ~7);
        }
        return out;
    }

    @Test
    @DisplayName("ADR-211 D7 : chaque membre reçoit sa borne ; elle ne repart qu'au changement, ou quand le corps est refait")
    void chaqueMembre() {
        SpeedLimitSync sync = new SpeedLimitSync();
        SimCommandStream first = new SimCommandStream();
        sync.encode(Map.of(1, 900f, 42, 680f), 1, first);
        assertEquals(List.of("1=900.0", "42=680.0"), limits(first), "le véhicule et sa remorque");
        SimCommandStream same = new SimCommandStream();
        sync.encode(Map.of(1, 900f, 42, 680f), 1, same);
        assertEquals(List.of(), limits(same), "rien n'a changé");
        SimCommandStream changed = new SimCommandStream();
        sync.encode(Map.of(1, 900f, 42, 50f), 1, changed);
        assertEquals(List.of("42=50.0"), limits(changed));
        sync.forget(42);
        SimCommandStream rebuilt = new SimCommandStream();
        sync.encode(Map.of(1, 900f, 42, 50f), 1, rebuilt);
        assertEquals(List.of("42=50.0"), limits(rebuilt), "un membre refait naît à la borne de sa definition");
        sync.clear();
        SimCommandStream fresh = new SimCommandStream();
        sync.encode(Map.of(1, 900f), 1, fresh);
        assertEquals(List.of("1=900.0"), limits(fresh));
    }
}
