package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.LegCommands;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-219 D9, tranche 7 : la commande des pattes ne part au natif que lorsqu'elle change. */
class LegSyncTest {

    @Test
    @DisplayName("ADR-219 D9 : un marcheur neuf ne reçoit pas de repos ; une commande ne repart que changée ; après une"
            + " restauration, chacune repart une fois")
    void nEnvoieQueCeQuiChange() {
        LegSync sync = new LegSync();
        SimCommandStream out = new SimCommandStream();
        LegCommands.Command repos = LegCommands.Command.rest(2);
        assertFalse(sync.send(out, 3, 1, repos), "le natif naît sans commande");
        LegCommands.Command avance = new LegCommands.Command(1f, Float.NaN, 0f, 0f, -1, new double[2][]);
        assertTrue(sync.send(out, 3, 1, avance));
        assertFalse(sync.send(out, 3, 1, new LegCommands.Command(1f, Float.NaN, 0f, 0f, -1, new double[2][])),
                "inchangée");
        assertTrue(sync.send(out, 3, 1, repos), "revenue au repos, elle part");
        LegCommands.Command pied = new LegCommands.Command(Float.NaN, Float.NaN, 0f, 0f, 1,
                new double[][] {null, {4.5, 65, -2}});
        assertTrue(sync.send(out, 3, 1, pied));
        assertEquals(3, out.count());
        assertEquals(pied, sync.last(3));
        sync.invalidate();
        assertTrue(sync.send(out, 3, 1, pied), "après une restauration, elle repart");
        assertFalse(sync.send(out, 3, 1, pied), "une seule fois");
        sync.forget(3);
        assertNull(sync.last(3));
        sync.clear();
        assertFalse(sync.send(new SimCommandStream(), 4, 1, repos));
    }

    @Test
    @DisplayName("ADR-219 D9 : les pieds imposés partent en doubles du monde, dans l'ordre des pattes")
    void piedsImposes() {
        SimCommandStream out = new SimCommandStream();
        new LegSync().send(out, 5, 2, new LegCommands.Command(Float.NaN, 0.25f, 0f, 0f, 0,
                new double[][] {{1, 2, 3}, null, {7, 8, 9}}));
        byte[] message = out.toBytes();
        // Un message, un opcode : le contenu se juge au test du flux ; ici, qu'il y a de quoi écrire deux pieds.
        assertTrue(message.length >= SimCommandStream.SET_LEG_COMMAND_BYTES + 2 * 24);
    }
}
