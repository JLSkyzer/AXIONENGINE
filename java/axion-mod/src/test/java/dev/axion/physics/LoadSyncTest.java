package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-217 D7 : les charges ne repartent vers un monde que lorsqu'elles changent. */
class LoadSyncTest {

    private static SimCommandStream.Load charge(float masse) {
        return new SimCommandStream.Load(0, masse, new float[] {0f, 0.5f, 0f}, new float[] {0f, 0f, 0f, 1f},
                new float[] {1f, 1f, 1f});
    }

    private static int commandes(LoadSync sync, Map<Integer, List<SimCommandStream.Load>> charges) {
        SimCommandStream out = new SimCommandStream();
        sync.encode(charges, 1, out);
        return out.count();
    }

    @Test
    @DisplayName("ADR-217 D7 : vide vers un corps neuf, rien ; un changement part ; le même, non ; un corps refait, de nouveau")
    void neRepartQueCeQuiChange() {
        LoadSync sync = new LoadSync();
        assertEquals(0, commandes(sync, Map.of(3, List.of())), "un corps neuf ne porte rien");
        assertEquals(1, commandes(sync, Map.of(3, List.of(charge(400f)))));
        assertEquals(0, commandes(sync, Map.of(3, List.of(charge(400f)))));
        assertEquals(1, commandes(sync, Map.of(3, List.of(charge(500f)))));
        assertEquals(1, commandes(sync, Map.of(3, List.of())), "déchargé, la liste vide part");
        assertEquals(0, commandes(sync, Map.of(3, List.of())));
        commandes(sync, Map.of(3, List.of(charge(400f))));
        sync.forget(3);
        assertEquals(1, commandes(sync, Map.of(3, List.of(charge(400f)))), "un corps refait la reçoit");
    }

    @Test
    @DisplayName("ADR-217 D7 : la masse qu'un monde a reçue pour une assembly est la somme de ses charges ; 0 sans, ou déchargée")
    void ditLaMasseRecue() {
        LoadSync sync = new LoadSync();
        assertEquals(0.0, sync.mass(3));
        commandes(sync, Map.of(3, List.of(charge(400f), charge(150f)), 4, List.of(charge(70f))));
        assertEquals(550.0, sync.mass(3));
        assertEquals(70.0, sync.mass(4));
        commandes(sync, Map.of(3, List.of(), 4, List.of(charge(70f))));
        assertEquals(0.0, sync.mass(3));
    }
}
