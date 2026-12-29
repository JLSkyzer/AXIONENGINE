package dev.axion.persist;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.DefinitionIds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1472 (ADR-241 D2, D4) : ce que la sauvegarde lit de l'instantané du natif, sans jamais juger les régions. */
class FieldBlobTest {

    /** Un instantané à deux régions : des octets de trame quelconques, le natif seul les juge. */
    private static byte[] snapshot(String first, String second) {
        ByteBuffer out = ByteBuffer.allocate(4 + 2 * (26 + 3)).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) FieldBlob.VERSION).put((byte) FieldBlob.SCOPE_BY_NAME).putShort((short) 2);
        for (int rank = 0; rank < 2; rank++) {
            out.putShort((short) rank).put(new byte[] {9, 9, 9}).putFloat(0.01f).put((byte) 0).putInt(7 + rank)
                    .putInt(3).putLong(DefinitionIds.hash(rank == 0 ? first : second));
            out.put(new byte[] {1, 2, (byte) rank});
        }
        return out.array();
    }

    private static long hashAt(byte[] snapshot, int region) {
        int at = 4;
        for (int i = 0; i < region; i++) {
            at += 26 + ByteBuffer.wrap(snapshot).order(ByteOrder.LITTLE_ENDIAN).getInt(at + 14);
        }
        return ByteBuffer.wrap(snapshot).order(ByteOrder.LITTLE_ENDIAN).getLong(at + 18);
    }

    @Test
    @DisplayName("T-1472 : la section de parts se joint et se sépare sans rien changer à l'instantané")
    void sectionDeParts() {
        byte[] snapshot = snapshot("capot", "caisse");
        List<FieldBlob.Part> parts = List.of(new FieldBlob.Part(0, 2, 120.5f, 1.0e12, 3.0e5),
                new FieldBlob.Part(3, 5, 0f, 0.0, 70_000.0));
        byte[] joined = FieldBlob.join(snapshot, parts);
        FieldBlob.Split split = FieldBlob.split(joined);
        assertArrayEquals(snapshot, split.snapshot());
        assertEquals(parts, split.parts(), "énergie encaissée en nombre complet, bien au-delà de 65 504 J");
        assertSame(snapshot, FieldBlob.join(snapshot, List.of()), "sans part, rien n'est ajouté");
    }

    @Test
    @DisplayName("T-1472 : des octets qui n'ont pas la forme d'une section ne sont pas pris pour elle")
    void sectionAbimee() {
        byte[] snapshot = snapshot("capot", "caisse");
        assertSame(snapshot, FieldBlob.split(snapshot).snapshot());
        assertTrue(FieldBlob.split(snapshot).parts().isEmpty());
        byte[] joined = FieldBlob.join(snapshot, List.of(new FieldBlob.Part(0, 1, 1f, 1.0, 1.0)));
        byte[] shortened = joined.clone();
        shortened[joined.length - 8] = 1; // longueur fausse
        assertTrue(FieldBlob.split(shortened).parts().isEmpty(), "une longueur fausse ne coupe rien");
        assertSame(shortened, FieldBlob.split(shortened).snapshot());
        assertTrue(FieldBlob.split(new byte[3]).parts().isEmpty());
        assertTrue(FieldBlob.split(new byte[0]).parts().isEmpty());
    }

    @Test
    @DisplayName("T-1472 : la sauvegarde garde la portée « par nom » ; sans champ, l'instantané vide porte la santé")
    void portee() {
        byte[] network = snapshot("capot", "caisse");
        network[1] = 0;
        byte[] saved = FieldBlob.byName(network);
        assertEquals(FieldBlob.SCOPE_BY_NAME, saved[1]);
        assertEquals(0, network[1], "l'original n'est pas touché");
        assertEquals(2, FieldBlob.regionCount(saved));
        assertArrayEquals(new byte[] {2, 2, 0, 0}, FieldBlob.empty());
        assertEquals(0, FieldBlob.regionCount(FieldBlob.empty()));
        assertEquals(0, FieldBlob.regionCount(new byte[1]));
    }

    @Test
    @DisplayName("T-1472 : une région renommée garde son champ : seule son empreinte change")
    void renommage() {
        byte[] before = snapshot("capot", "caisse");
        byte[] after = FieldBlob.renameRegions(before, Map.of("capot", "hood"));
        assertNotSame(before, after);
        assertEquals(DefinitionIds.hash("hood"), hashAt(after, 0));
        assertEquals(DefinitionIds.hash("caisse"), hashAt(after, 1));
        // Tout le reste est au bit près : en-têtes, masques et trames.
        byte[] restored = FieldBlob.renameRegions(after, Map.of("hood", "capot"));
        assertArrayEquals(before, restored);
        assertSame(before, FieldBlob.renameRegions(before, Map.of("absente", "autre")), "rien à changer : rien de copié");
        assertSame(before, FieldBlob.renameRegions(before, Map.of()));
    }

    @Test
    @DisplayName("T-1472 : deux noms échangés s'échangent, sans que le second renommage défasse le premier")
    void echange() {
        byte[] before = snapshot("avant", "arriere");
        byte[] after = FieldBlob.renameRegions(before, Map.of("avant", "arriere", "arriere", "avant"));
        assertEquals(DefinitionIds.hash("arriere"), hashAt(after, 0));
        assertEquals(DefinitionIds.hash("avant"), hashAt(after, 1));
    }

    @Test
    @DisplayName("T-1472 : un instantané dont l'enveloppe ne se lit pas est rendu tel quel : le natif le refusera")
    void enveloppeIllisible() {
        byte[] truncated = java.util.Arrays.copyOf(snapshot("capot", "caisse"), 40);
        assertSame(truncated, FieldBlob.renameRegions(truncated, Map.of("capot", "hood")));
        byte[] tiny = {2, 2};
        assertSame(tiny, FieldBlob.renameRegions(tiny, Map.of("capot", "hood")));
    }
}
