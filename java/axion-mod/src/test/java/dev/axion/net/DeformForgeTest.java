package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-826 — un client qui envoie des messages de déformation falsifiés ne change pas le champ du serveur. Les trames entrent par
 * {@link PlayerSync#onClientFrame}, la seule porte d'un client ; le champ se lit comme {@code DeformFields} le sert, les octets
 * d'un engin gardés d'une lecture à l'autre pour tous les joueurs du tick. La même vérification par le vrai canal et le vrai
 * natif est le GameTest {@code t826_UnClientNeChangePasLeChampDuServeur}.
 */
class DeformForgeTest {

    /** Le champ du serveur : une lecture par engin, les mêmes tableaux pour tous les joueurs, comme {@code DeformFields}. */
    private static final class Champ implements DeformSync.Fields {

        private final DeformFixtures source = new DeformFixtures().region(7, 0, 3, 0xAA, 50).region(7, 2, 9, 0xBB, 70);
        private final Map<Integer, byte[]> instantanes = new HashMap<>();
        private final Map<Integer, byte[]> empreintes = new HashMap<>();

        @Override
        public byte[] snapshot(int handle) {
            return instantanes.computeIfAbsent(handle, source::snapshot);
        }

        @Override
        public byte[] digests(int handle) {
            return empreintes.computeIfAbsent(handle, source::digests);
        }
    }

    private static PlayerSync joueur() {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 1 << 20), 1000);
        joueur.replicateDeformation(new DeformSync(new DeformSync.Settings(64, 4, 16, 3, 40), ReplicationMode.RECONSTRUCT, ""));
        joueur.deformation().track(7);
        return joueur;
    }

    private static void trames(PlayerSync joueur, byte[] message) {
        for (byte[] trame : Fragments.split(message, 1)) {
            joueur.onClientFrame(trame);
        }
    }

    @Test
    @DisplayName("T-826 : des empreintes falsifiées et des messages de serveur renvoyés par un client laissent le champ tel quel")
    void trameFalsifiee() throws MalformedPacketException {
        Champ champ = new Champ();
        byte[] instantane = champ.snapshot(7).clone();
        byte[] empreintes = champ.digests(7).clone();
        PlayerSync menteur = joueur();
        assertEquals(1, menteur.deformFrames(0, h -> 5, champ, () -> 1).size());

        // Des régions qu'il n'y a pas, des empreintes inventées, au même impact et à un impact plus loin.
        byte[] faux = new DeformFixtures().region(7, 0, 3, 0x1111, 0).region(7, 2, 9, 0x2222, 0).region(7, 5, 99, 0x3333, 0)
                .digests(7);
        for (int fois = 1; fois <= 4; fois++) {
            trames(menteur, new AckMessage(0, List.of(), new AckMessage.Digests(menteur.deformation().sequence(),
                    List.of(new AckMessage.EngineDigests(7, false, faux)))).encode());
            menteur.deformFrames(fois * 40L, h -> 5, champ, () -> 1);
        }
        // Les messages que seul le serveur écrit, renvoyés vers lui : un instantané et des impacts.
        for (int genre : new int[] {MessageKinds.DEFORM_SNAPSHOT, MessageKinds.IMPACTS}) {
            byte[] message = new byte[64];
            message[0] = (byte) genre;
            trames(menteur, message);
        }

        assertArrayEquals(empreintes, champ.digests(7), "les empreintes du serveur sont les mêmes");
        assertArrayEquals(instantane, champ.snapshot(7), "son champ aussi");
        assertTrue(menteur.deformation().counters().divergences() > 0, "les falsifications ont bien été jugées");

        // Un joueur honnête, qui dit les empreintes du serveur, n'est renvoyé nulle part.
        PlayerSync honnete = joueur();
        assertEquals(1, honnete.deformFrames(200, h -> 5, champ, () -> 1).size());
        trames(honnete, new AckMessage(0, List.of(), new AckMessage.Digests(honnete.deformation().sequence(),
                List.of(new AckMessage.EngineDigests(7, false, empreintes)))).encode());
        assertEquals(List.of(), honnete.deformFrames(400, h -> 5, champ, () -> 1));
        assertEquals(1, honnete.deformation().counters().compared());
        assertEquals(0, honnete.deformation().counters().divergences());
    }
}
