package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.api.physics.DistanceScale;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A181 : ce qu'un monde natif a reçu de l'échelle propre de chacune de ses assemblies. */
class AssemblyDistanceScaleSyncTest {

    private static final DistanceScale DIX = DistanceScale.of(10);

    /** {@return chaque commande du flux : rang du handle, échelle, drapeaux} */
    private static List<float[]> commandes(SimCommandStream stream) {
        ByteBuffer b = ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        List<float[]> out = new ArrayList<>();
        int at = 8;
        while (at < b.limit()) {
            int op = b.getInt(at);
            int len = b.getInt(at + 4);
            if (op == SimCommandStream.OP_SET_ASSEMBLY_DISTANCE_SCALE) {
                out.add(new float[] {b.getInt(at + 8), b.getFloat(at + 16), b.getInt(at + 28)});
            }
            at += 8 + len;
        }
        return out;
    }

    private static Map<Integer, Optional<DistanceScale>> voulu(Object... paires) {
        Map<Integer, Optional<DistanceScale>> out = new TreeMap<>();
        for (int i = 0; i < paires.length; i += 2) {
            out.put((Integer) paires[i], Optional.ofNullable((DistanceScale) paires[i + 1]));
        }
        return out;
    }

    @Test
    @DisplayName("A181 : rien pour qui n'a jamais eu d'échelle ; un réglage part une fois ; son retrait part")
    void envoi() {
        AssemblyDistanceScaleSync sync = new AssemblyDistanceScaleSync();
        SimCommandStream rien = new SimCommandStream();
        sync.encode(voulu(1, null, 2, null), 1, rien);
        assertEquals(0, commandes(rien).size(), "jamais réglées : rien à dire");
        SimCommandStream pose = new SimCommandStream();
        sync.encode(voulu(1, DIX, 2, null), 1, pose);
        assertEquals(1, commandes(pose).size());
        assertEquals(1f, commandes(pose).get(0)[0]);
        assertEquals(10f, commandes(pose).get(0)[1]);
        SimCommandStream encore = new SimCommandStream();
        sync.encode(voulu(1, DIX, 2, null), 1, encore);
        assertEquals(0, commandes(encore).size(), "inchangé : rien");
        SimCommandStream retrait = new SimCommandStream();
        sync.encode(voulu(1, null, 2, null), 1, retrait);
        assertEquals(1, commandes(retrait).size());
        assertEquals((float) SimCommandStream.ASSEMBLY_DISTANCE_SCALE_CLEAR, commandes(retrait).get(0)[2]);
        SimCommandStream apres = new SimCommandStream();
        sync.encode(voulu(1, null), 1, apres);
        assertEquals(0, commandes(apres).size(), "retiré une fois");
    }

    @Test
    @DisplayName("A181 : un corps refait, ou un monde neuf, reçoit de nouveau son réglage ; l'exemption part aussi")
    void corpsRefait() {
        AssemblyDistanceScaleSync sync = new AssemblyDistanceScaleSync();
        sync.encode(voulu(1, DIX, 2, DistanceScale.NONE), 1, new SimCommandStream());
        sync.forget(1);
        SimCommandStream refait = new SimCommandStream();
        sync.encode(voulu(1, DIX, 2, DistanceScale.NONE), 1, refait);
        assertEquals(1, commandes(refait).size());
        assertEquals(1f, commandes(refait).get(0)[0]);
        sync.clear();
        SimCommandStream neuf = new SimCommandStream();
        sync.encode(voulu(1, DIX, 2, DistanceScale.NONE), 1, neuf);
        assertEquals(2, commandes(neuf).size(), "tout repart, l'exemption comprise");
        assertEquals(1f, commandes(neuf).get(1)[1]);
    }
}
