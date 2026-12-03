package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D3 : les données d'un mod en attente vers un joueur, dans son débit. */
class PlayerSyncCustomDataTest {

    private static PlayerSync joueur(long octetsParSeconde) {
        return new PlayerSync(new SnapshotSender(10, octetsParSeconde), 1000);
    }

    private static CustomDataMessage.Entry entree(int entite, String espace, int valeur) {
        return new CustomDataMessage.Entry(entite, espace, new byte[] {(byte) valeur});
    }

    private static List<CustomDataMessage.Entry> envoyer(PlayerSync joueur) throws MalformedPacketException {
        List<CustomDataMessage.Entry> recues = new ArrayList<>();
        Fragments.Reassembler fragments = new Fragments.Reassembler();
        for (byte[] trame : joueur.customDataFrames(1)) {
            byte[] message = fragments.accept(trame);
            if (message != null) {
                recues.addAll(CustomDataMessage.decode(message).entries());
            }
        }
        return recues;
    }

    @Test
    @DisplayName("D3 : au plus une fois par espace de noms et par assembly : la valeur la plus fraîche part, une fois")
    void laPlusFraiche() throws MalformedPacketException {
        PlayerSync joueur = joueur(32_768);
        joueur.track(5);
        joueur.customData(entree(5, "garage", 1));
        joueur.customData(entree(5, "peinture", 7));
        joueur.customData(entree(5, "garage", 2));
        List<CustomDataMessage.Entry> recues = envoyer(joueur);
        assertEquals(2, recues.size());
        assertEquals("garage", recues.get(0).namespace());
        assertArrayEquals(new byte[] {2}, recues.get(0).data());
        assertEquals("peinture", recues.get(1).namespace());
        assertTrue(envoyer(joueur).isEmpty(), "rien ne reste");
        joueur.customData(new CustomDataMessage.Entry(5, "garage", null));
        assertNull(envoyer(joueur).get(0).data(), "un retrait part comme tel");
    }

    @Test
    @DisplayName("D3 : sans débit, les données attendent, sans se perdre")
    void sansDebitElleAttend() throws MalformedPacketException {
        PlayerSync joueur = joueur(1);
        joueur.track(5);
        joueur.customData(entree(5, "garage", 1));
        assertEquals(1, envoyer(joueur).size(), "la première passe, quitte à creuser le débit");
        joueur.customData(entree(5, "garage", 2));
        assertTrue(envoyer(joueur).isEmpty(), "plus de débit");
        assertEquals(1, joueur.customDataHeld());
        joueur.customData(entree(5, "garage", 3));
        assertTrue(envoyer(joueur).isEmpty());
        assertEquals(1, joueur.customDataPending(), "une seule entrée attend, la dernière");
    }

    @Test
    @DisplayName("D3 : une assembly qui n'est pas suivie ne reçoit rien ; cesser de la suivre oublie ce qui attendait")
    void seulesLesSuivies() throws MalformedPacketException {
        PlayerSync joueur = joueur(32_768);
        joueur.customData(entree(5, "garage", 1));
        assertTrue(envoyer(joueur).isEmpty());
        joueur.track(5);
        joueur.track(6);
        joueur.customData(entree(5, "garage", 1));
        joueur.customData(entree(6, "garage", 1));
        joueur.untrack(5);
        List<CustomDataMessage.Entry> recues = envoyer(joueur);
        assertEquals(1, recues.size());
        assertEquals(6, recues.get(0).entity());
    }

    @Test
    @DisplayName("D3 : une écriture qui ne change rien à ce que le joueur a ne repart pas ; un nouveau suivi repart de rien")
    void identiqueNeRepartPas() throws MalformedPacketException {
        PlayerSync joueur = joueur(32_768);
        joueur.track(5);
        joueur.customData(new CustomDataMessage.Entry(5, "garage", null));
        assertTrue(envoyer(joueur).isEmpty(), "il n'a rien : rien à retirer");
        joueur.customData(entree(5, "garage", 1));
        assertEquals(1, envoyer(joueur).size());
        joueur.customData(entree(5, "garage", 1));
        assertTrue(envoyer(joueur).isEmpty());
        joueur.customData(entree(5, "garage", 2));
        joueur.customData(entree(5, "garage", 1));
        assertArrayEquals(new byte[] {1}, envoyer(joueur).get(0).data(), "A, B, A dans un tick : il finit sur A");
        joueur.untrack(5);
        joueur.track(5);
        joueur.customData(entree(5, "garage", 1));
        assertEquals(1, envoyer(joueur).size());
    }

    @Test
    @DisplayName("D3 : un message borné ; le reste part aux ticks suivants, dans l'ordre")
    void borneParMessage() throws MalformedPacketException {
        PlayerSync joueur = joueur(10_000_000);
        int total = CustomDataMessage.MAX_ENTRIES + 10;
        for (int i = 0; i < total; i++) {
            joueur.track(i);
            joueur.customData(entree(i, "garage", 1));
        }
        List<CustomDataMessage.Entry> premier = envoyer(joueur);
        assertEquals(CustomDataMessage.MAX_ENTRIES, premier.size());
        List<CustomDataMessage.Entry> second = envoyer(joueur);
        assertEquals(10, second.size());
        assertEquals(CustomDataMessage.MAX_ENTRIES, second.get(0).entity());
    }

    @Test
    @DisplayName("D3 : de grosses valeurs se répartissent en messages d'au plus 32 Kio, une au moins par message")
    void borneEnOctets() throws MalformedPacketException {
        PlayerSync joueur = joueur(10_000_000);
        joueur.track(1);
        for (int i = 0; i < 3; i++) {
            joueur.customData(new CustomDataMessage.Entry(1, "mod" + i, new byte[20_000]));
        }
        assertEquals(1, envoyer(joueur).size());
        assertEquals(1, envoyer(joueur).size());
        assertEquals(1, envoyer(joueur).size());
        joueur.customData(new CustomDataMessage.Entry(1, "gros", new byte[CustomDataMessage.MAX_VALUE_BYTES]));
        assertEquals(1, envoyer(joueur).size(), "la plus grosse valeur admise part seule");
    }
}
