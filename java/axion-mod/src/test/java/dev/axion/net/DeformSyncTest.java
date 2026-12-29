package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-240 : le champ de déformation vers un joueur — impacts, instantanés, empreintes. */
class DeformSyncTest {

    private static DeformSync sync(ReplicationMode mode) {
        return new DeformSync(new DeformSync.Settings(64, 4, 16, 3, 40), mode, "profils");
    }

    private static DeformSync.Block bloc(int region, int impacts, int octets) {
        return new DeformSync.Block(region, impacts, new byte[octets]);
    }

    private static boolean instantane(byte[] message) {
        return message[0] == MessageKinds.DEFORM_SNAPSHOT;
    }

    private static DeformSnapshotMessage lu(byte[] message) throws MalformedPacketException {
        return DeformSnapshotMessage.decode(message);
    }

    private static AckMessage.Digests empreintes(DeformSync sync, int engin, boolean renvoi, byte[] digests) {
        return new AckMessage.Digests(sync.sequence(), List.of(new AckMessage.EngineDigests(engin, renvoi, digests)));
    }

    /** Un joueur à jour d'un engin de deux régions. */
    private static DeformSync aJour(DeformFixtures champ, ReplicationMode mode) {
        DeformSync sync = sync(mode);
        sync.track(7);
        assertEquals(1, sync.messages(0, h -> 5, champ, DeformFixtures.large()).size());
        assertEquals(0, sync.pending());
        return sync;
    }

    private static DeformFixtures champ() {
        return new DeformFixtures().region(7, 0, 3, 0xAA, 50).region(7, 2, 9, 0xBB, 70);
    }

    @Test
    @DisplayName("T-1443, T-825 : quarante épaves à l'arrivée s'étalent, les plus proches d'abord, une par quart de seconde")
    void arriveeEtalee() throws MalformedPacketException {
        DeformFixtures champ = new DeformFixtures();
        DeformSync sync = sync(ReplicationMode.RECONSTRUCT);
        for (int engin = 1; engin <= 40; engin++) {
            champ.region(engin, 0, 1, engin, 100);
            sync.track(engin);
        }
        List<Integer> ordre = new ArrayList<>();
        List<Long> dates = new ArrayList<>();
        for (long tick = 0; tick < 400 && sync.pending() > 0; tick++) {
            List<byte[]> envoyes = sync.messages(tick, engin -> 100 - engin, champ, DeformFixtures.large());
            assertTrue(envoyes.size() <= 1, "un par tick au plus");
            for (byte[] message : envoyes) {
                assertTrue(lu(message).whole());
                ordre.add(lu(message).handle());
                dates.add(tick);
            }
        }
        assertEquals(40, ordre.size());
        for (int i = 0; i < 40; i++) {
            assertEquals(40 - i, ordre.get(i), "le plus proche d'abord");
        }
        assertEquals(39 * 5, dates.get(39), "quatre par seconde");
    }

    @Test
    @DisplayName("T-1443, R-1672 : un long calme ne donne pas droit à une rafale")
    void pasDeRafaleApresLeCalme() {
        DeformFixtures champ = champ().region(8, 0, 1, 1, 10).region(9, 0, 1, 1, 10);
        DeformSync sync = aJour(champ, ReplicationMode.RECONSTRUCT);
        sync.messages(20, h -> 5, champ, DeformFixtures.large());
        sync.track(8);
        sync.track(9);
        assertEquals(1, sync.messages(40, h -> 5, champ, DeformFixtures.large()).size());
        assertTrue(sync.messages(41, h -> 5, champ, DeformFixtures.large()).isEmpty());
    }

    @Test
    @DisplayName("T-1443 : hors du rayon rien ne part ; à distance égale le plus petit identifiant ; un engin intact ne coûte rien")
    void horsDuRayonEtIntact() throws MalformedPacketException {
        DeformFixtures champ = new DeformFixtures().region(8, 0, 1, 1, 10).region(9, 0, 1, 1, 10);
        champ.engines.put(4, new TreeMap<>());
        DeformSync sync = sync(ReplicationMode.RECONSTRUCT);
        sync.track(9);
        sync.track(8);
        sync.track(4);
        sync.track(3);
        assertTrue(sync.messages(0, engin -> Double.NaN, champ, DeformFixtures.large()).isEmpty());
        assertEquals(4, sync.pending());
        List<byte[]> envoyes = sync.messages(1, engin -> 1, champ, DeformFixtures.large());
        assertEquals(1, envoyes.size());
        assertEquals(8, lu(envoyes.get(0)).handle());
        assertEquals(1, sync.pending(), "3 ne se déforme pas, 4 est intact : seul 9 attend");
    }

    @Test
    @DisplayName("T-1444 : les impacts d'un engin à jour partent au tick même ; ceux d'un engin dû en entier jamais")
    void impactsAuTick() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = sync(ReplicationMode.RECONSTRUCT);
        sync.track(7);
        sync.impacts(0, 7, List.of(bloc(0, 2, 60)));
        sync.impacts(0, 99, List.of(bloc(0, 2, 60)));
        List<byte[]> premier = sync.messages(0, h -> 5, champ, DeformFixtures.large());
        assertEquals(1, premier.size());
        assertTrue(instantane(premier.get(0)));

        sync.impacts(1, 7, List.of(bloc(0, 2, 60), bloc(2, 1, 33)));
        List<byte[]> second = sync.messages(1, h -> 5, champ, DeformFixtures.large());
        assertEquals(1, second.size());
        ImpactsMessage impacts = ImpactsMessage.decode(second.get(0));
        assertEquals(2, impacts.sequence());
        assertEquals(List.of(2, 1), impacts.blocks().stream().map(ImpactsMessage.Block::impacts).toList());
        assertEquals(60, impacts.blocks().get(0).bytes().length);
        assertEquals(3, sync.counters().impacts());
        assertEquals(1, sync.counters().snapshots());
        assertEquals(premier.get(0).length + second.get(0).length, sync.counters().bytes());
        assertTrue(sync.messages(2, h -> 5, champ, DeformFixtures.large()).isEmpty());
    }

    @Test
    @DisplayName("T-1444, R-1674 : au-delà du plafond les impacts passent au tick suivant ; trop vieux ou trop nombreux, un instantané les remplace")
    void plafondDImpacts() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.RECONSTRUCT);
        sync.impacts(1, 7, List.of(bloc(0, 60, 9), bloc(2, 4, 9), bloc(0, 1, 9)));
        assertEquals(2, ImpactsMessage.decode(sync.messages(1, h -> 5, champ, DeformFixtures.large()).get(0)).blocks().size(),
                "64 tout juste");
        assertEquals(1, sync.pending());
        assertEquals(1, ImpactsMessage.decode(sync.messages(2, h -> 5, champ, DeformFixtures.large()).get(0)).blocks().size());
        assertEquals(0, sync.pending());

        // Hors du rayon, ils attendent dix ticks, puis leur région est due.
        sync.impacts(10, 7, List.of(bloc(2, 1, 9)));
        assertTrue(sync.messages(19, h -> Double.NaN, champ, DeformFixtures.large()).isEmpty());
        sync.impacts(19, 7, List.of(bloc(2, 1, 9)));
        assertTrue(sync.messages(20, h -> Double.NaN, champ, DeformFixtures.large()).isEmpty());
        // Un impact de plus dans une région due : l'instantané le porte déjà.
        sync.impacts(21, 7, List.of(bloc(2, 1, 9)));
        List<byte[]> remplace = sync.messages(21, h -> 5, champ, DeformFixtures.large());
        assertEquals(1, remplace.size());
        assertFalse(lu(remplace.get(0)).whole());
        assertEquals(List.of(2), DeformBlob.regions(lu(remplace.get(0)).blob()).stream().map(DeformBlob.Slice::region).toList());

        // Quatre paquets pleins en attente au plus : 256 passent, 257 non.
        sync.impacts(40, 7, List.of(bloc(0, 64, 9), bloc(0, 64, 9), bloc(0, 64, 9), bloc(0, 64, 9)));
        sync.messages(40, h -> Double.NaN, champ, DeformFixtures.large());
        sync.impacts(41, 7, List.of(bloc(0, 1, 9)));
        sync.messages(41, h -> Double.NaN, champ, DeformFixtures.large());
        assertTrue(instantane(sync.messages(42, h -> 5, champ, DeformFixtures.large()).get(0)));
    }

    @Test
    @DisplayName("T-1444 : un bloc plus gros que le paquet part quand même, seul : il ne se coupe pas")
    void blocPlusGrosQueLePaquet() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = new DeformSync(new DeformSync.Settings(2, 4, 16, 3, 40), ReplicationMode.RECONSTRUCT, "");
        sync.track(7);
        sync.messages(0, h -> 5, champ, DeformFixtures.large());
        sync.impacts(1, 7, List.of(bloc(0, 5, 9), bloc(2, 1, 9)));
        List<byte[]> envoye = sync.messages(1, h -> 5, champ, DeformFixtures.large());
        assertEquals(List.of(5), ImpactsMessage.decode(envoye.get(0)).blocks().stream().map(ImpactsMessage.Block::impacts).toList());
        assertEquals(1, sync.pending());
    }

    @Test
    @DisplayName("T-1444 : quatre paquets d'attente tout juste restent des impacts")
    void quatrePaquetsAttendent() {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.RECONSTRUCT);
        sync.impacts(40, 7, List.of(bloc(0, 64, 9), bloc(0, 64, 9), bloc(0, 64, 9), bloc(0, 64, 9)));
        sync.messages(40, h -> Double.NaN, champ, DeformFixtures.large());
        List<byte[]> apres = sync.messages(41, h -> 5, champ, DeformFixtures.large());
        assertEquals(1, apres.size());
        assertFalse(instantane(apres.get(0)));
    }

    @Test
    @DisplayName("T-1445, T-823 : en SNAPSHOT, ou à zéro impact par paquet, aucun impact ne part, seulement les régions touchées")
    void parInstantanes() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.SNAPSHOT);
        sync.impacts(1, 7, List.of(bloc(2, 5, 60)));
        sync.messages(1, h -> 5, champ, DeformFixtures.large());
        int instantanes = 0;
        for (long tick = 2; tick < 22; tick++) {
            sync.impacts(tick, 7, List.of(bloc(2, 5, 60)));
            for (byte[] message : sync.messages(tick, h -> 5, champ, DeformFixtures.large())) {
                assertFalse(lu(message).whole());
                instantanes++;
            }
        }
        assertEquals(16, instantanes, "le plafond de repli : seize par seconde");
        assertEquals(0, sync.counters().impacts());

        DeformSync sans = new DeformSync(new DeformSync.Settings(0, 4, 16, 3, 40), ReplicationMode.RECONSTRUCT, "");
        sans.track(7);
        sans.messages(0, h -> 5, champ, DeformFixtures.large());
        sans.impacts(1, 7, List.of(bloc(2, 5, 60)));
        sans.messages(1, h -> 5, champ, DeformFixtures.large());
        assertEquals(1, sans.pending());
        assertEquals(0, sans.counters().impacts());
    }

    @Test
    @DisplayName("T-1446, R-1677 : au même impact, une empreinte égale ne fait rien ; une empreinte manquée renvoie sa région sans compter de divergence")
    void empreintes() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.RECONSTRUCT);
        sync.onDigests(empreintes(sync, 99, false, champ.digests(7)));
        sync.onDigests(empreintes(sync, 7, false, champ.digests(7)));
        assertTrue(sync.messages(5, h -> 5, champ, DeformFixtures.large()).isEmpty());
        assertTrue(sync.messages(6, h -> 5, champ, DeformFixtures.large()).isEmpty());
        assertEquals(1, sync.counters().compared(), "une empreinte ne se juge qu'une fois");
        assertEquals(0, sync.counters().resends());

        DeformFixtures retard = new DeformFixtures().region(7, 0, 3, 0xAA, 0).region(7, 2, 8, 0xCC, 0);
        sync.onDigests(empreintes(sync, 7, false, retard.digests(7)));
        List<byte[]> renvoi = sync.messages(10, h -> 5, champ, DeformFixtures.large());
        assertEquals(List.of(2), DeformBlob.regions(lu(renvoi.get(0)).blob()).stream().map(DeformBlob.Slice::region).toList());
        assertEquals(1, sync.counters().resends());
        assertEquals(0, sync.counters().divergences());
        assertEquals(ReplicationMode.RECONSTRUCT, sync.modeOf(7));

        // Une région que le serveur n'a plus : seul un instantané entier l'efface.
        DeformFixtures trop = champ().region(7, 5, 1, 1, 0);
        sync.onDigests(empreintes(sync, 7, false, trop.digests(7)));
        assertTrue(lu(sync.messages(20, h -> 5, champ, DeformFixtures.large()).get(0)).whole());
    }

    @Test
    @DisplayName("T-1447, T-824 : au même impact, un champ différent se journalise, se renvoie, et bascule l'engin en SNAPSHOT à la troisième")
    void divergence() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.RECONSTRUCT);
        byte[] faux = new DeformFixtures().region(7, 0, 3, 0xAA, 0).region(7, 2, 9, 0xBC, 0).digests(7);
        for (int fois = 1; fois <= 3; fois++) {
            assertEquals(ReplicationMode.RECONSTRUCT, sync.modeOf(7));
            sync.onDigests(empreintes(sync, 7, false, faux));
            List<byte[]> renvoi = sync.messages(fois * 40L, h -> 5, champ, DeformFixtures.large());
            assertEquals(List.of(2), DeformBlob.regions(lu(renvoi.get(0)).blob()).stream().map(DeformBlob.Slice::region).toList());
            assertEquals(fois, sync.counters().divergences());
            List<String> journal = sync.drainJournal();
            assertTrue(journal.get(0).contains("région 2, impact 9 ; profils"), journal.get(0));
            assertEquals(fois == 3 ? 2 : 1, journal.size());
        }
        assertEquals(ReplicationMode.SNAPSHOT, sync.modeOf(7));
        assertEquals(0, sync.counters().resends());
    }

    @Test
    @DisplayName("T-1446 : une empreinte partie avant le dernier envoi, ou d'un engin encore dû, ne se juge pas ; d'un message futur, elle est refusée")
    void empreintesPerimees() {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.RECONSTRUCT);
        AckMessage.Digests avant = empreintes(sync, 7, false, new byte[0]);
        sync.impacts(1, 7, List.of(bloc(0, 1, 9)));
        sync.messages(1, h -> 5, champ, DeformFixtures.large());
        sync.onDigests(avant);
        assertTrue(sync.messages(2, h -> 5, champ, DeformFixtures.large()).isEmpty());
        assertEquals(0, sync.counters().compared());

        // Des impacts retenus ce tick : le client ne les a pas.
        sync.impacts(3, 7, List.of(bloc(0, 1, 9)));
        sync.onDigests(empreintes(sync, 7, false, new byte[0]));
        sync.messages(3, h -> Double.NaN, champ, DeformFixtures.large());
        assertEquals(0, sync.counters().compared());

        sync.onDigests(new AckMessage.Digests(sync.sequence() + 1, List.of(new AckMessage.EngineDigests(7, true, new byte[0]))));
        assertEquals(1, sync.drainJournal().size());
        sync.messages(4, h -> 5, champ, DeformFixtures.large());
        assertEquals(0, sync.counters().resends());
    }

    @Test
    @DisplayName("T-1448, R-1693 : un client qui n'a pas pu appliquer un impact reçoit le champ entier, une fois par intervalle")
    void renvoiDemande() throws MalformedPacketException {
        DeformFixtures champ = champ();
        champ.engines.get(7).clear();
        DeformSync sync = sync(ReplicationMode.RECONSTRUCT);
        sync.track(7);
        assertTrue(sync.messages(0, h -> 5, champ, DeformFixtures.large()).isEmpty(), "intact, rien à dire");
        sync.onDigests(empreintes(sync, 7, true, new byte[0]));
        List<byte[]> renvoi = sync.messages(10, h -> 5, champ, DeformFixtures.large());
        assertTrue(lu(renvoi.get(0)).whole(), "même à plat : le client l'a demandé");
        sync.onDigests(empreintes(sync, 7, true, new byte[0]));
        assertTrue(sync.messages(49, h -> 5, champ, DeformFixtures.large()).isEmpty());
        sync.onDigests(empreintes(sync, 7, true, new byte[0]));
        assertEquals(1, sync.messages(50, h -> 5, champ, DeformFixtures.large()).size());
        assertEquals(2, sync.counters().resends());
    }

    @Test
    @DisplayName("T-1448 : réparé, l'engin repart en entier, et une région redevenue nulle aussi")
    void repare() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.SNAPSHOT);
        sync.changed(7);
        sync.changed(1234);
        assertTrue(lu(sync.messages(10, h -> 5, champ, DeformFixtures.large()).get(0)).whole());
        sync.impacts(11, 7, List.of(bloc(2, 1, 9)));
        champ.engines.get(7).remove(2);
        byte[] message = sync.messages(20, h -> 5, champ, DeformFixtures.large()).get(0);
        assertTrue(lu(message).whole());
        assertEquals(1, DeformBlob.regions(lu(message).blob()).size());
    }

    @Test
    @DisplayName("T-1449 : sans débit rien ne se perd ; un instantané laisse un dixième de seconde aux autres, et se coupe par régions")
    void debit() throws MalformedPacketException {
        DeformFixtures champ = champ();
        DeformSync sync = sync(ReplicationMode.RECONSTRUCT);
        sync.track(7);
        assertTrue(sync.messages(0, h -> 5, champ, new DeformFixtures.Debit(200, 100)).isEmpty(), "la marge entière");
        // 201 octets, moins deux ticks de cent : il en reste un, la première région part quand même, seule.
        List<byte[]> envoye = sync.messages(5, h -> 5, champ, new DeformFixtures.Debit(201, 100));
        DeformSnapshotMessage premier = lu(envoye.get(0));
        assertTrue(premier.whole());
        assertEquals(1, DeformBlob.regions(premier.blob()).size());
        assertEquals(1, sync.pending());
        // Cette région coûte 16 + 88 : le débit suivant la donne.
        DeformSnapshotMessage reste = lu(sync.messages(30, h -> 5, champ, new DeformFixtures.Debit(400, 100)).get(0));
        assertFalse(reste.whole());
        assertEquals(2, DeformBlob.regions(reste.blob()).get(0).region());
        assertEquals(0, sync.pending());

        sync.impacts(31, 7, List.of(bloc(0, 1, 9)));
        assertTrue(sync.messages(31, h -> 5, champ, new DeformFixtures.Debit(0, 100)).isEmpty());
        assertEquals(1, sync.pending());
        assertEquals(1, sync.messages(32, h -> 5, champ, new DeformFixtures.Debit(1, 100)).size());
        assertEquals(0, sync.pending());
    }

    @Test
    @DisplayName("T-1449 : un engin martelé tout près ne prive pas les autres de leur instantané")
    void partageEntreEngins() throws MalformedPacketException {
        DeformFixtures champ = new DeformFixtures().region(1, 0, 1, 1, 10).region(2, 0, 1, 1, 10);
        DeformSync sync = sync(ReplicationMode.RECONSTRUCT);
        sync.track(1);
        sync.track(2);
        assertEquals(1, lu(sync.messages(0, h -> h, champ, DeformFixtures.large()).get(0)).handle());
        sync.changed(1);
        List<Integer> ordre = new ArrayList<>();
        for (long tick = 1; tick < 30; tick++) {
            for (byte[] message : sync.messages(tick, h -> h, champ, DeformFixtures.large())) {
                ordre.add(lu(message).handle());
            }
        }
        assertEquals(List.of(2, 1), ordre);
    }

    @Test
    @DisplayName("Un engin quitté s'oublie, un engin repris est dû en entier")
    void suivi() {
        DeformFixtures champ = champ();
        DeformSync sync = aJour(champ, ReplicationMode.RECONSTRUCT);
        sync.untrack(7);
        assertNull(sync.modeOf(7));
        sync.impacts(1, 7, List.of(bloc(0, 1, 9)));
        assertTrue(sync.messages(10, h -> 5, champ, DeformFixtures.large()).isEmpty());
        sync.track(7);
        assertEquals(1, sync.pending());
        assertArrayEquals(champ.snapshot(7), champ.snapshot(7));
    }
}
