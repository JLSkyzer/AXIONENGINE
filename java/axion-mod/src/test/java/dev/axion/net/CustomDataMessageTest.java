package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190 D3 : {@code S2C_CustomData}, les données d'un mod envoyées aux clients qui suivent une assembly. */
class CustomDataMessageTest {

    @Test
    @DisplayName("D3 : un message rend ses entrées, une donnée vide et un retrait distingués")
    void allerRetour() throws MalformedPacketException {
        CustomDataMessage envoye = new CustomDataMessage(List.of(
                new CustomDataMessage.Entry(12, "garage", new byte[] {1, 2, 3}),
                new CustomDataMessage.Entry(12, "autre.mod", new byte[0]),
                new CustomDataMessage.Entry(700_000, "garage", null)));
        List<CustomDataMessage.Entry> recu = CustomDataMessage.decode(envoye.encode()).entries();
        assertEquals(3, recu.size());
        assertEquals(12, recu.get(0).entity());
        assertEquals("garage", recu.get(0).namespace());
        assertArrayEquals(new byte[] {1, 2, 3}, recu.get(0).data());
        assertArrayEquals(new byte[0], recu.get(1).data());
        assertEquals(700_000, recu.get(2).entity());
        assertNull(recu.get(2).data());
        assertEquals(MessageKinds.CUSTOM_DATA, envoye.encode()[0] & 0xFF);
    }

    @Test
    @DisplayName("R-1650 : un message vide, trop long, tronqué, suivi d'octets ou d'un espace de noms invalide est refusé")
    void malForme() {
        byte[] bon = new CustomDataMessage(List.of(new CustomDataMessage.Entry(1, "garage", new byte[] {9})))
                .encode();
        assertThrows(MalformedPacketException.class, () -> CustomDataMessage.decode(Arrays.copyOf(bon, bon.length - 1)));
        assertThrows(MalformedPacketException.class, () -> CustomDataMessage.decode(Arrays.copyOf(bon, bon.length + 1)));
        assertThrows(MalformedPacketException.class,
                () -> CustomDataMessage.decode(new byte[] {(byte) MessageKinds.CUSTOM_DATA, 0}));
        byte[] majuscule = bon.clone();
        int nom = indice(majuscule, (byte) 'g');
        majuscule[nom] = 'G';
        assertThrows(MalformedPacketException.class, () -> CustomDataMessage.decode(majuscule));
        byte[] autreGenre = bon.clone();
        autreGenre[0] = (byte) MessageKinds.EVENT;
        assertThrows(MalformedPacketException.class, () -> CustomDataMessage.decode(autreGenre));
    }

    @Test
    @DisplayName("D3 : les bornes d'un message se refusent à la construction")
    void bornes() {
        assertThrows(IllegalArgumentException.class, () -> new CustomDataMessage(List.of()));
        List<CustomDataMessage.Entry> trop = new ArrayList<>();
        for (int i = 0; i <= CustomDataMessage.MAX_ENTRIES; i++) {
            trop.add(new CustomDataMessage.Entry(i, "garage", null));
        }
        assertThrows(IllegalArgumentException.class, () -> new CustomDataMessage(trop));
        assertThrows(IllegalArgumentException.class, () -> new CustomDataMessage.Entry(-1, "garage", null));
        assertThrows(IllegalArgumentException.class, () -> new CustomDataMessage.Entry(1, "Garage", null));
        assertEquals(64, new CustomDataMessage.Entry(1, "a".repeat(64), null).namespace().length());
        assertThrows(IllegalArgumentException.class, () -> new CustomDataMessage.Entry(1, "a".repeat(65), null));
        assertThrows(IllegalArgumentException.class,
                () -> new CustomDataMessage.Entry(1, "garage", new byte[CustomDataMessage.MAX_VALUE_BYTES + 1]));
    }

    @Test
    @DisplayName("D3 : la liste d'un message est copiée : l'appelant ne la change plus")
    void listeCopiee() {
        List<CustomDataMessage.Entry> entrees = new ArrayList<>();
        entrees.add(new CustomDataMessage.Entry(1, "garage", null));
        CustomDataMessage message = new CustomDataMessage(entrees);
        entrees.clear();
        assertEquals(1, message.entries().size());
    }

    @Test
    @DisplayName("R-1650 : un compte au-delà de 256 entrées se refuse à la lecture, entrées présentes")
    void tropDEntreesALaLecture() throws MalformedPacketException {
        List<CustomDataMessage.Entry> pleines = new ArrayList<>();
        for (int i = 0; i < CustomDataMessage.MAX_ENTRIES; i++) {
            pleines.add(new CustomDataMessage.Entry(1, "g", null));
        }
        byte[] plein = new CustomDataMessage(pleines).encode();
        assertEquals(256, CustomDataMessage.decode(plein).entries().size());
        // 256 s'écrit 0x80 0x02 après le genre : 257, 0x81 0x02, avec une entrée de plus à la suite.
        assertEquals((byte) 0x80, plein[1]);
        assertEquals((byte) 0x02, plein[2]);
        int entree = (plein.length - 3) / CustomDataMessage.MAX_ENTRIES;
        byte[] trop = Arrays.copyOf(plein, plein.length + entree);
        trop[1] = (byte) 0x81;
        System.arraycopy(plein, 3, trop, plein.length, entree);
        assertThrows(MalformedPacketException.class, () -> CustomDataMessage.decode(trop));
    }

    private static int indice(byte[] octets, byte cherche) {
        for (int i = 0; i < octets.length; i++) {
            if (octets[i] == cherche) {
                return i;
            }
        }
        throw new AssertionError("octet absent");
    }
}
