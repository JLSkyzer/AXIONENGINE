package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-240 : ce que le client a reçu du champ de déformation et n'a pas encore appliqué. */
class DeformInboxTest {

    private static ImpactsMessage impacts(int sequence, int engin, int nombre, int octets) {
        return new ImpactsMessage(sequence, List.of(new ImpactsMessage.Block(engin, nombre, new byte[octets])));
    }

    private static DeformSnapshotMessage instantane(int sequence, int engin, boolean entier, int octets) {
        java.util.TreeMap<Integer, DeformFixtures.Region> regions = new java.util.TreeMap<>();
        regions.put(0, new DeformFixtures.Region(1, 1, octets));
        return new DeformSnapshotMessage(sequence, engin, DeformFixtures.blob(entier, regions));
    }

    @Test
    @DisplayName("T-1450 : les blocs s'écrivent au format de DEFORM_IN : engin, génération, impacts, longueur, puis complément à huit")
    void format() {
        DeformInbox inbox = new DeformInbox(1);
        inbox.accept(new ImpactsMessage(4, List.of(new ImpactsMessage.Block(7, 2, new byte[] {1, 2, 3}),
                new ImpactsMessage.Block(9, 1, new byte[] {4, 5, 6, 7, 8, 9, 10, 11}))), 0);
        DeformInbox.Batch lot = inbox.take(engin -> true, 0);
        assertEquals(3, lot.impacts());
        assertEquals(List.of(7, 9), lot.engines());
        ByteBuffer attendu = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        attendu.putInt(7).putInt(1).putInt(2).putInt(3).put(new byte[] {1, 2, 3, 0, 0, 0, 0, 0});
        attendu.putInt(9).putInt(1).putInt(1).putInt(8).put(new byte[] {4, 5, 6, 7, 8, 9, 10, 11});
        assertArrayEquals(attendu.array(), lot.blocks());
        assertEquals(4, inbox.sequence());
        assertEquals(0, inbox.take(engin -> true, 1).impacts(), "une seule fois");
    }

    @Test
    @DisplayName("T-1450 : un engin pas prêt attend ; un instantané entier rend sans objet ce qui l'a précédé, un partiel non")
    void attente() {
        DeformInbox inbox = new DeformInbox(1);
        inbox.accept(impacts(1, 7, 1, 8), 0);
        assertTrue(inbox.take(engin -> false, 0).engines().isEmpty());
        assertTrue(inbox.waits(7));
        inbox.accept(instantane(2, 7, false, 10), 1);
        inbox.accept(impacts(3, 7, 2, 8), 1);
        DeformInbox.Batch lot = inbox.take(engin -> true, 2);
        assertEquals(1, lot.snapshots().size());
        assertEquals(7, lot.snapshots().get(0).handle());
        assertEquals(3, lot.impacts());
        assertFalse(inbox.waits(7));

        inbox.accept(impacts(4, 7, 1, 8), 3);
        inbox.accept(instantane(5, 7, true, 10), 3);
        lot = inbox.take(engin -> true, 3);
        assertEquals(0, lot.impacts());
        assertEquals(1, lot.snapshots().size());
        assertTrue(lot.engines().isEmpty());
    }

    @Test
    @DisplayName("T-1451 : une attente de plus de dix secondes, ou de plus de 256 Kio, se vide et redemande le champ")
    void bornes() {
        DeformInbox inbox = new DeformInbox(1);
        inbox.accept(impacts(1, 7, 1, 8), 10);
        inbox.accept(impacts(2, 7, 1, 8), 200);
        inbox.take(engin -> false, 210);
        assertEquals(2, inbox.take(engin -> true, 210).impacts());
        inbox.accept(impacts(3, 7, 1, 8), 300);
        inbox.accept(impacts(4, 7, 1, 8), 450); // l'attente se compte du premier
        inbox.take(engin -> false, 501);
        assertEquals(0, inbox.take(engin -> true, 501).impacts());
        assertTrue(inbox.digests(List.of(7), engin -> new byte[0], 501).engines().get(0).resend());

        DeformInbox plein = new DeformInbox(1);
        IntStream.range(0, 64).forEach(i -> plein.accept(impacts(1, 7, 1, 4096), 0));
        assertEquals(64, plein.take(engin -> true, 0).impacts());
        IntStream.range(0, 65).forEach(i -> plein.accept(impacts(1, 7, 1, 4096), 1));
        assertEquals(0, plein.take(engin -> true, 1).impacts());
        assertTrue(plein.waits(7));
        // L'instantané entier qui répond éteint la demande.
        plein.accept(instantane(2, 7, true, 10), 2);
        plein.take(engin -> true, 2);
        assertFalse(plein.waits(7));
    }

    @Test
    @DisplayName("T-1452, R-1677 : un engin qui vient de recevoir attend cinq ticks avant de dire son empreinte")
    void empreintesAuCalme() {
        DeformInbox inbox = new DeformInbox(1);
        byte[] bloc = {1, 2};
        inbox.accept(impacts(6, 7, 1, 8), 10);
        assertNull(inbox.digests(List.of(7), engin -> bloc, 10), "il a encore de quoi appliquer");
        inbox.take(engin -> true, 10);
        assertNull(inbox.digests(List.of(7), engin -> bloc, 14));
        AckMessage.Digests dit = inbox.digests(List.of(7), engin -> bloc, 15);
        assertEquals(6, dit.sequence());
        assertArrayEquals(bloc, dit.engines().get(0).digests());
        assertFalse(dit.engines().get(0).resend());
        assertNull(inbox.digests(List.of(8), engin -> null, 15), "le natif ne le tient pas");
        assertNull(inbox.digests(List.of(), engin -> bloc, 15));
        inbox.resend(8);
        assertTrue(inbox.digests(List.of(8), engin -> bloc, 15).engines().get(0).resend());
        inbox.forget(8);
        assertFalse(inbox.waits(8));
    }

    @Test
    @DisplayName("T-1452 : cent engins se partagent les acquittements, 64 au plus et 24 000 octets chacun, chacun à son tour")
    void empreintesATour() {
        DeformInbox inbox = new DeformInbox(1);
        List<Integer> cent = IntStream.rangeClosed(1, 100).boxed().toList();
        assertEquals(IntStream.rangeClosed(1, 64).boxed().toList(), engins(inbox.digests(cent, engin -> new byte[1], 0)));
        assertEquals(65, engins(inbox.digests(cent, engin -> new byte[1], 40)).get(0));
        DeformInbox lourd = new DeformInbox(1);
        assertEquals(List.of(1, 2), engins(lourd.digests(cent, engin -> new byte[12_000], 0)));
        assertEquals(List.of(3, 4), engins(lourd.digests(cent, engin -> new byte[12_000], 0)));
        assertEquals(List.of(5), engins(lourd.digests(cent, engin -> new byte[12_001], 0)));
    }

    private static List<Integer> engins(AckMessage.Digests digests) {
        return digests.engines().stream().map(AckMessage.EngineDigests::handle).toList();
    }
}
