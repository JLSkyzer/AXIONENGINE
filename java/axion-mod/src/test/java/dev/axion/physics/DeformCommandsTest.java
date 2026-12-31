package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-246, C-68 : le niveau et la distance que le rendu dit au natif, leur encodage et leur cadence. */
class DeformCommandsTest {

    private static ByteBuffer wrap(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    @DisplayName("T-1563 : SET_DEFORM_LEVEL (154) est un en-tête de commande puis trois entiers ; le niveau de la session est -1")
    void encodesTheLevel() {
        SimCommandStream stream = new SimCommandStream().setDeformLevel(5, 9, 3).setDeformLevel(6, 9, SimCommandStream.DEFORM_LEVEL_SESSION);
        assertEquals(2, stream.count());
        ByteBuffer b = wrap(stream.toBytes());
        // Chaque commande est complétée à 8 octets : un payload de 12 en occupe 16.
        assertEquals(8 + 2 * (8 + 16), b.capacity());
        assertEquals(154, b.getInt(8), "opcode");
        assertEquals(12, b.getInt(12), "payload_len");
        assertEquals(5, b.getInt(16));
        assertEquals(9, b.getInt(20));
        assertEquals(3, b.getInt(24));
        assertEquals(154, b.getInt(32));
        assertEquals(12, b.getInt(36), "payload_len dit 12, le complément n'en fait pas partie");
        assertEquals(-1, b.getInt(48), "le niveau de la session");
        assertEquals(SimCommandStream.OP_SET_DEFORM_LEVEL, 154);
        assertEquals(SimCommandStream.SET_DEFORM_LEVEL_BYTES, 12);
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setDeformLevel(0, 0, 5));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setDeformLevel(0, 0, -2));
        new SimCommandStream().setDeformLevel(0, 0, 0).setDeformLevel(0, 0, 4);
    }

    @Test
    @DisplayName("T-1563 : OBSERVE_DEFORM (155) est un en-tête de commande, un handle et une distance flottante")
    void encodesTheObservation() {
        ByteBuffer b = wrap(new SimCommandStream().observeDeform(2, 4, 37.5f).toBytes());
        assertEquals(8 + 8 + 16, b.capacity());
        assertEquals(155, b.getInt(8));
        assertEquals(12, b.getInt(12));
        assertEquals(2, b.getInt(16));
        assertEquals(4, b.getInt(20));
        assertEquals(37.5f, b.getFloat(24));
        assertEquals(SimCommandStream.OP_OBSERVE_DEFORM, 155);
        assertEquals(SimCommandStream.OBSERVE_DEFORM_BYTES, 12);
    }

    private static int[] opcodes(SimCommandStream stream) {
        ByteBuffer b = wrap(stream.toBytes());
        int[] out = new int[stream.count()];
        int at = 8;
        for (int i = 0; i < out.length; i++) {
            out[i] = b.getInt(at);
            at += 8 + ((b.getInt(at + 4) + 7) & ~7);
        }
        return out;
    }

    @Test
    @DisplayName("T-1563 : le niveau part au premier tick et quand il change, se redit toutes les 20 ticks ; la distance toutes les 5")
    void cadence() {
        DeformCommands commands = new DeformCommands();
        commands.request(3, 2, 10.0f);
        SimCommandStream first = new SimCommandStream();
        assertEquals(3, commands.drain(100, first, 1), "le passage par 0, le niveau et la distance");
        assertEquals(154, opcodes(first)[0]);
        assertEquals(154, opcodes(first)[1]);
        assertEquals(155, opcodes(first)[2]);

        for (long tick = 101; tick < 105; tick++) {
            assertEquals(0, commands.drain(tick, new SimCommandStream(), 1), "tick " + tick);
        }
        SimCommandStream fifth = new SimCommandStream();
        assertEquals(1, commands.drain(105, fifth, 1), "la distance, cinq ticks après");
        assertEquals(155, opcodes(fifth)[0]);

        // Le niveau change : il part tout de suite.
        commands.request(3, 4, 10.0f);
        SimCommandStream changed = new SimCommandStream();
        assertEquals(1, commands.drain(106, changed, 1));
        assertEquals(154, opcodes(changed)[0]);
        assertEquals(4, wrap(changed.toBytes()).getInt(24));

        // Sans changement, il se redit au bout de 20 ticks : 126 pour un niveau dit en 106.
        int resent = 0;
        for (long tick = 107; tick <= 126; tick++) {
            SimCommandStream stream = new SimCommandStream();
            commands.drain(tick, stream, 1);
            for (int opcode : opcodes(stream)) {
                if (opcode == 154) {
                    assertEquals(126, tick, "le rappel du niveau tombe vingt ticks après son envoi");
                    resent++;
                }
            }
        }
        assertEquals(1, resent);
    }

    @Test
    @DisplayName("T-1563 : les assemblies partent par rang de handle croissant avec la génération du tick ; ce que le rendu ne retient plus est oublié")
    void orderAndRetention() {
        DeformCommands commands = new DeformCommands();
        commands.request(9, 1, 5.0f);
        commands.request(2, 0, 7.0f);
        assertEquals(2, commands.size());
        SimCommandStream stream = new SimCommandStream();
        assertEquals(5, commands.drain(0, stream, 6), "deux niveaux, deux distances, et le passage par 0 de celle qui se montre");
        ByteBuffer b = wrap(stream.toBytes());
        assertEquals(2, b.getInt(16), "le plus petit rang d'abord");
        assertEquals(6, b.getInt(20), "la génération du tick");
        commands.retainOnly(Set.of(9));
        assertEquals(1, commands.size());
        commands.clear();
        assertEquals(0, commands.size());
        assertEquals(0, commands.drain(500, new SimCommandStream(), 6));
        assertEquals(DeformCommands.LEVEL_RESEND_TICKS, 20);
        assertEquals(DeformCommands.OBSERVE_TICKS, 5);
    }

    /** Les niveaux envoyés dans un flux, dans leur ordre. */
    private static java.util.List<Integer> levels(SimCommandStream stream) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        ByteBuffer b = wrap(stream.toBytes());
        int at = 8;
        for (int opcode : opcodes(stream)) {
            if (opcode == 154) {
                out.add(b.getInt(at + 16));
            }
            at += 8 + ((b.getInt(at + 4) + 7) & ~7);
        }
        return out;
    }

    @Test
    @DisplayName("T-1617 : une assembly que le rendu découvre, ou retrouve, passe par le niveau 0 : le natif réécrit tout son champ")
    void uneAssemblyRetrouveeSeRefaitEnvoyerEnEntier() {
        DeformCommands commands = new DeformCommands();
        commands.request(3, 4, 10.0f);
        SimCommandStream first = new SimCommandStream();
        commands.drain(0, first, 1);
        assertEquals(java.util.List.of(0, 4), levels(first), "découverte");

        SimCommandStream later = new SimCommandStream();
        commands.request(3, 2, 30.0f);
        commands.drain(1, later, 1);
        assertEquals(java.util.List.of(2), levels(later), "connue : le niveau seul");

        // Elle quitte le monde du joueur, puis y revient.
        commands.retainOnly(Set.of());
        commands.request(3, 4, 10.0f);
        SimCommandStream back = new SimCommandStream();
        commands.drain(2, back, 1);
        assertEquals(java.util.List.of(0, 4), levels(back), "retrouvée");

        // Rien à montrer : aucun passage par 0 tant que le niveau est nul, puis un seul.
        commands.request(8, 0, 10.0f);
        SimCommandStream off = new SimCommandStream();
        commands.drain(3, off, 1);
        assertEquals(java.util.List.of(0), levels(off));
        commands.request(8, 3, 10.0f);
        SimCommandStream on = new SimCommandStream();
        commands.drain(4, on, 1);
        assertEquals(java.util.List.of(0, 3), levels(on));
    }
}
