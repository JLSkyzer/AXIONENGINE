package dev.axion.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.axion.physics.SimCommandStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-207 D5, A178 : le relief des chunks chargés, envoyé au natif pour les dimensions à l'échelle. */
class TerrainColumnTableTest {

    private static final long DIM = 7L;
    private static final long AUTRE = 8L;

    /** Une commande {@code SET_TERRAIN_COLUMNS} lue : dimension, drapeau CLEAR, colonnes. */
    private record Commande(long dimension, boolean clear, List<int[]> colonnes) {}

    private static List<Commande> lire(SimCommandStream stream) {
        ByteBuffer b = ByteBuffer.wrap(stream.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        List<Commande> out = new ArrayList<>();
        int at = 8;
        while (at < b.limit()) {
            int opcode = b.getInt(at);
            int length = b.getInt(at + 4);
            assertEquals(SimCommandStream.OP_SET_TERRAIN_COLUMNS, opcode);
            int payload = at + 8;
            int count = Short.toUnsignedInt(b.getShort(payload + 8));
            assertEquals(SimCommandStream.SET_TERRAIN_COLUMNS_BYTES + count * SimCommandStream.TERRAIN_COLUMN_BYTES,
                    length);
            List<int[]> colonnes = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int c = payload + SimCommandStream.SET_TERRAIN_COLUMNS_BYTES + i * SimCommandStream.TERRAIN_COLUMN_BYTES;
                colonnes.add(new int[] {b.getInt(c), b.getInt(c + 4), b.getInt(c + 8), b.getInt(c + 12)});
            }
            out.add(new Commande(b.getLong(payload),
                    (b.getShort(payload + 10) & SimCommandStream.TERRAIN_COLUMNS_CLEAR) != 0, colonnes));
            at = payload + ((length + 7) & ~7);
        }
        return out;
    }

    /** Un monde de chunks dont on règle la colonne. */
    private static final class Monde implements TerrainColumnTable.Reader {
        final Map<String, int[]> colonnes = new HashMap<>();
        int lectures;

        @Override
        public int[] column(long dimension, int chunkX, int chunkZ) {
            lectures++;
            return colonnes.get(dimension + ":" + chunkX + ":" + chunkZ);
        }

        void poser(long dimension, int x, int z, int bas, int dessus) {
            colonnes.put(dimension + ":" + x + ":" + z, new int[] {bas, dessus});
        }
    }

    private static List<Commande> encoder(TerrainColumnTable table, Set<Long> echelles, Monde monde) {
        SimCommandStream stream = new SimCommandStream();
        table.encode(stream, echelles, monde);
        return lire(stream);
    }

    @Test
    @DisplayName("Rien ne part pour une dimension sans échelle ; à l'échelle, tout le relief chargé part, relief retiré d'abord")
    void activation() {
        TerrainColumnTable table = new TerrainColumnTable();
        Monde monde = new Monde();
        monde.poser(DIM, 0, 0, -64, 70);
        monde.poser(DIM, 1, -1, -64, 90);
        monde.poser(DIM, 2, 0, -64, -64); // un chunk vide : pas de colonne
        table.loaded(DIM, 0, 0);
        table.loaded(DIM, 1, -1);
        table.loaded(DIM, 2, 0);
        table.loaded(AUTRE, 5, 5);
        assertEquals(List.of(), encoder(table, Set.of(), monde));
        assertEquals(0, monde.lectures, "sans échelle, aucun chunk n'est lu");
        List<Commande> envoi = encoder(table, Set.of(DIM), monde);
        assertEquals(1, envoi.size());
        assertEquals(DIM, envoi.get(0).dimension());
        assertEquals(true, envoi.get(0).clear());
        assertEquals(2, envoi.get(0).colonnes().size());
        assertArrayEquals(new int[] {0, 0, -64, 70}, envoi.get(0).colonnes().get(0));
        assertArrayEquals(new int[] {1, -1, -64, 90}, envoi.get(0).colonnes().get(1));
        assertEquals(2, table.sentCount(DIM));
        assertEquals(List.of(), encoder(table, Set.of(DIM), monde), "rien n'a changé");
    }

    @Test
    @DisplayName("Seul ce qui change part : un bloc, un chunk chargé, un chunk déchargé ; un chunk inchangé ne repart pas")
    void changements() {
        TerrainColumnTable table = new TerrainColumnTable();
        Monde monde = new Monde();
        monde.poser(DIM, 0, 0, -64, 70);
        table.loaded(DIM, 0, 0);
        encoder(table, Set.of(DIM), monde);
        monde.poser(DIM, 0, 0, -64, 80);
        table.changed(DIM, 0, 0);
        table.changed(DIM, 9, 9); // pas chargé : rien
        List<Commande> envoi = encoder(table, Set.of(DIM), monde);
        assertEquals(1, envoi.size());
        assertEquals(false, envoi.get(0).clear());
        assertArrayEquals(new int[] {0, 0, -64, 80}, envoi.get(0).colonnes().get(0));
        table.changed(DIM, 0, 0);
        assertEquals(List.of(), encoder(table, Set.of(DIM), monde), "relu, inchangé : rien");
        monde.poser(DIM, 3, 3, -64, 64);
        table.loaded(DIM, 3, 3);
        table.unloaded(DIM, 0, 0);
        envoi = encoder(table, Set.of(DIM), monde);
        assertEquals(1, envoi.size());
        assertEquals(2, envoi.get(0).colonnes().size());
        assertArrayEquals(new int[] {3, 3, -64, 64}, envoi.get(0).colonnes().get(0));
        assertArrayEquals(new int[] {0, 0, 0, 0}, envoi.get(0).colonnes().get(1), "un chunk déchargé se retire");
        assertEquals(1, table.sentCount(DIM));
    }

    @Test
    @DisplayName("L'échelle retirée retire le relief ; une session neuve et une dimension oubliée se rattrapent")
    void retraitEtSession() {
        TerrainColumnTable table = new TerrainColumnTable();
        Monde monde = new Monde();
        monde.poser(DIM, 0, 0, -64, 70);
        table.loaded(DIM, 0, 0);
        encoder(table, Set.of(DIM), monde);
        List<Commande> retrait = encoder(table, Set.of(), monde);
        assertEquals(1, retrait.size());
        assertEquals(true, retrait.get(0).clear());
        assertEquals(0, retrait.get(0).colonnes().size());
        assertEquals(0, table.sentCount(DIM));
        // De nouveau à l'échelle : tout repart.
        assertEquals(1, encoder(table, Set.of(DIM), monde).get(0).colonnes().size());
        table.markChanged();
        List<Commande> neuve = encoder(table, Set.of(DIM), monde);
        assertEquals(true, neuve.get(0).clear());
        assertEquals(1, neuve.get(0).colonnes().size());
        // Le niveau déchargé : ce qui était envoyé se retire.
        table.forget(DIM);
        List<Commande> oubli = encoder(table, Set.of(DIM), monde);
        assertEquals(1, oubli.size());
        assertArrayEquals(new int[] {0, 0, 0, 0}, oubli.get(0).colonnes().get(0));
        assertEquals(0, table.loadedCount(DIM));
    }

    @Test
    @DisplayName("La relecture tournante finit par voir un changement dont rien n'avertit")
    void releture() {
        TerrainColumnTable table = new TerrainColumnTable();
        Monde monde = new Monde();
        for (int x = 0; x < 10; x++) {
            monde.poser(DIM, x, 0, -64, 64);
            table.loaded(DIM, x, 0);
        }
        encoder(table, Set.of(DIM), monde);
        monde.poser(DIM, 7, 0, -64, 100);
        int vus = 0;
        for (int tour = 0; tour < 4 && vus == 0; tour++) {
            table.refresh(DIM, 3);
            for (Commande c : encoder(table, Set.of(DIM), monde)) {
                vus += c.colonnes().size();
            }
        }
        assertEquals(1, vus, "le chunk 7 est relu au troisième tour de trois");
    }

    @Test
    @DisplayName("Au-delà de 4 096 colonnes, l'envoi se découpe ; seule la première commande retire le relief")
    void decoupe() {
        TerrainColumnTable table = new TerrainColumnTable();
        Monde monde = new Monde();
        for (int x = 0; x < 5000; x++) {
            monde.poser(DIM, x, 0, -64, 64);
            table.loaded(DIM, x, 0);
        }
        List<Commande> envoi = encoder(table, Set.of(DIM), monde);
        assertEquals(2, envoi.size());
        assertEquals(4096, envoi.get(0).colonnes().size());
        assertEquals(904, envoi.get(1).colonnes().size());
        assertEquals(true, envoi.get(0).clear());
        assertEquals(false, envoi.get(1).clear());
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setTerrainColumns(DIM, false, new int[] {1, 2, 3}));
    }
}
