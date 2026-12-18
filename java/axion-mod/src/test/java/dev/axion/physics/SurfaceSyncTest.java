package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-973, ADR-216 D6 : la commande des surfaces ne part au natif que lorsqu'elle change. */
class SurfaceSyncTest {

    private static int commandes(SimCommandStream out) {
        return out.count();
    }

    @Test
    @DisplayName("T-973 : un corps neuf ne reçoit pas de zéros ; une commande ne repart que changée ; après une"
            + " restauration, chacune repart une fois")
    void nEnvoieQueCeQuiChange() {
        SurfaceSync sync = new SurfaceSync();
        SimCommandStream out = new SimCommandStream();
        assertFalse(sync.send(out, 3, 1, new float[] {0f, 0f}), "le natif naît à zéro");
        assertFalse(sync.send(out, 3, 1, new float[0]), "sans surface, rien");
        assertTrue(sync.send(out, 3, 1, new float[] {1f, 0f}));
        assertFalse(sync.send(out, 3, 1, new float[] {1f, 0f}), "inchangée");
        assertTrue(sync.send(out, 3, 1, new float[] {0f, 0f}), "revenue à zéro, elle part");
        assertEquals(2, commandes(out));
        assertArrayEquals(new float[] {0f, 0f}, sync.last(3));
        sync.invalidate();
        assertTrue(sync.send(out, 3, 1, new float[] {0f, 0f}), "après une restauration, elle repart");
        assertFalse(sync.send(out, 3, 1, new float[] {0f, 0f}), "une seule fois");
        sync.forget(3);
        assertNull(sync.last(3));
        sync.clear();
        assertFalse(sync.send(new SimCommandStream(), 4, 1, new float[] {0f}));
    }
}
