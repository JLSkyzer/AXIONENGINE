package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code S2C_Legs} (ADR-219 D5, D8), et l'interpolation de ce que le client en reçoit. */
class LegsMessageTest {

    private static LegsMessage.Leg patte(int rang, float y) {
        return new LegsMessage.Leg(rang, 3, 0.25f, 1, new float[] {0.5f, 1f, -0.25f, 0.5f, y, -0.25f});
    }

    @Test
    void allerRetourAuPasDeQuantification() throws MalformedPacketException {
        float[] points = {0.1234f, -1.9999f, 40.5f, -300.001f, 0f, 2.5f, 1f, 1f, 1f};
        LegsMessage envoye = new LegsMessage(123456789L, List.of(
                new LegsMessage.Walker(42, List.of(new LegsMessage.Leg(31, 2, 0.75f, 255, points,
                        new float[] {1.5f, -0.75f, 2.0f}, 300), patte(0, 0.5f)))));

        LegsMessage recu = LegsMessage.decode(envoye.encode());

        assertEquals(123456789L, recu.serverTick());
        LegsMessage.Walker marcheur = recu.walkers().get(0);
        assertEquals(42, marcheur.entity());
        assertEquals(31, marcheur.legs().get(0).index());
        assertEquals(2, marcheur.legs().get(0).flags());
        assertEquals(0.75f, marcheur.legs().get(0).phase(), 0f, "la phase au 1/256 de cycle");
        assertEquals(255, marcheur.legs().get(0).gait());
        assertArrayEquals(points, marcheur.legs().get(0).points(), 1f / LegsMessage.UNITS_PER_BLOCK);
        assertArrayEquals(new float[] {1.5f, -0.75f, 2.0f}, marcheur.legs().get(0).target(), "la cible du pas");
        assertEquals(300, marcheur.legs().get(0).material(), "le rang du matériau");
        assertEquals(patte(0, 0.5f), marcheur.legs().get(1));
    }

    @Test
    void unMessageMalFormeEstRefuse() {
        byte[] bon = new LegsMessage(1L, List.of(new LegsMessage.Walker(1, List.of(patte(0, 0f))))).encode();
        assertThrows(MalformedPacketException.class, () -> LegsMessage.decode(Arrays.copyOf(bon, bon.length - 1)));
        assertThrows(MalformedPacketException.class, () -> LegsMessage.decode(Arrays.copyOf(bon, bon.length + 1)));
        byte[] genre = bon.clone();
        genre[0] = (byte) MessageKinds.EVENT;
        assertThrows(MalformedPacketException.class, () -> LegsMessage.decode(genre));
        // Genre (1), tick (8), marcheurs, entité, pattes, rang, drapeaux, phase, allure (1 chacun) : le nombre de points
        // est à l'octet 16.
        byte[] points = bon.clone();
        points[16] = 1;
        assertThrows(MalformedPacketException.class, () -> LegsMessage.decode(points));
    }

    @Test
    void laPoseSeLieAuTickDeRenduEtSeTientAuxBouts() {
        LegTrack track = new LegTrack();
        assertTrue(track.at(10.0).isEmpty());
        track.add(10, List.of(patte(0, 0f)));
        track.add(12, List.of(patte(0, 1f)));

        assertEquals(0f, track.at(9.0).get(0).points()[4], 1e-6f);
        assertEquals(0.25f, track.at(10.5).get(0).points()[4], 1e-6f);
        assertEquals(1f, track.at(20.0).get(0).points()[4], 1e-6f);
    }

    @Test
    void leSnapshotDitLesAssembliesQuIlPorte() {
        SnapshotSender emetteur = new SnapshotSender(20, 1_000_000);
        AssemblyState etat = new AssemblyState(0, 0, 0, 0x4000_0000, new AssemblyState.Velocity((short) 0, (short) 0,
                (short) 0, (short) 0, (short) 0, (short) 0), null, false);
        SnapshotSender.Candidate candidat = new SnapshotSender.Candidate(7, etat, SnapshotSender.Frequency.NORMAL, 1.0);

        emetteur.tick(1, List.of(candidat));
        assertEquals(List.of(7), emetteur.lastSent());
        emetteur.tick(2, List.of());
        assertTrue(emetteur.lastSent().isEmpty());
    }
}
