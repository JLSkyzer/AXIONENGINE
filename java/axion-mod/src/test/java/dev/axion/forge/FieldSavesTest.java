package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.DefinitionIds;
import dev.axion.persist.FieldBlob;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-1591 (ADR-241 D4) : une assembly rechargée ne perd pas son état à la première sauvegarde. Les GameTests de la CI l'ont vu : une
 * assembly relue, sauvegardée le tick où son corps naît, écrivait l'état neuf du natif (santé pleine, étape 0, aucun champ) dans son
 * NBT avant que le natif ait reçu l'état gardé, puis rendait au natif ce qu'elle venait d'effacer.
 */
class FieldSavesTest {

    private static final List<String> NAMES = List.of("caisse", "porte");

    /** Ce que le natif rapporte d'une assembly abîmée : la caisse à 45 %, étape 2, un champ d'une région. */
    private static byte[] abimee() {
        ByteBuffer snapshot = ByteBuffer.allocate(4 + 26 + 3).order(ByteOrder.LITTLE_ENDIAN);
        snapshot.put((byte) FieldBlob.VERSION).put((byte) 0).putShort((short) 1);
        snapshot.putShort((short) 0).put(new byte[] {9, 9, 9}).putFloat(0.01f).put((byte) 0).putInt(7).putInt(3)
                .putLong(DefinitionIds.hash("caisse")).put(new byte[] {1, 2, 3});
        return FieldBlob.join(snapshot.array(), List.of(new FieldBlob.Part(0, 2, 0.45f, 71_428.578125, 21_428.572265625),
                new FieldBlob.Part(1, 0, 1f, 0.0, 0.0)));
    }

    /** Ce que le natif rapporte d'une assembly qui vient de naître : aucun champ, santé pleine, étape 0, aucune énergie. */
    private static byte[] neuve() {
        return FieldBlob.join(FieldBlob.empty(),
                List.of(new FieldBlob.Part(0, 0, 1f, 0.0, 0.0), new FieldBlob.Part(1, 0, 1f, 0.0, 0.0)));
    }

    @Test
    @DisplayName("T-1591 : sauvegarde, rechargement, sauvegarde avant que le natif ait rien reçu : le NBT garde l'état, puis le rend")
    void rechargeeEtSauvegardeeAvantLaRestauration() {
        CompoundTag stored = new CompoundTag();
        assertTrue(FieldSaves.save(FieldSavesTest::abimee, false, NAMES, stored), "le natif vivant écrit");
        byte[] champ = stored.getByteArray(AssemblyTags.DEFORM);
        assertTrue(champ.length > 0, "le champ est dans le NBT");
        CompoundTag caisse = stored.getCompound(AssemblyTags.PARTS).getCompound("caisse");
        assertEquals(2, caisse.getByte("stage"));
        assertEquals(0.45f, caisse.getFloat("health"));

        // Le rechargement : le NBT attend d'être rendu au natif, dont le corps vient de naître et rapporte un état neuf.
        AtomicInteger lectures = new AtomicInteger();
        assertFalse(FieldSaves.save(() -> {
            lectures.incrementAndGet();
            return neuve();
        }, true, NAMES, stored), "rien n'est réécrit tant que la restauration attend");
        assertEquals(0, lectures.get(), "le natif n'est même pas lu : sa file de dommage n'est pas vidée pour rien");
        assertArrayEquals(champ, stored.getByteArray(AssemblyTags.DEFORM), "le champ gardé reste");
        CompoundTag encore = stored.getCompound(AssemblyTags.PARTS).getCompound("caisse");
        assertEquals(2, encore.getByte("stage"), "l'étape gardée reste");
        assertEquals(0.45f, encore.getFloat("health"), "la santé gardée reste, au bit près");
        assertEquals(71_428.578125, encore.getDouble("structure"));

        // Ce que la restauration rend au natif : l'état d'avant, pas un état neuf.
        List<FieldBlob.Part> rendues = AssemblyTags.parts(stored, NAMES, note -> {
            throw new AssertionError(note);
        });
        assertEquals(new FieldBlob.Part(0, 2, 0.45f, 71_428.578125, 21_428.572265625), rendues.get(0));
    }

    @Test
    @DisplayName("T-1591 : une fois l'état rendu au natif, la sauvegarde le relit du natif ; sans corps, le NBT garde ce qu'il portait")
    void apresLaRestaurationEtSansCorps() {
        CompoundTag stored = new CompoundTag();
        FieldSaves.save(FieldSavesTest::abimee, false, NAMES, stored);
        // Le natif a reçu l'état : la sauvegarde suivante vient de lui, réparé ou non.
        byte[] reparee = FieldBlob.join(FieldBlob.empty(), List.of(new FieldBlob.Part(0, 0, 1f, 0.0, 0.0)));
        assertTrue(FieldSaves.save(() -> reparee, false, NAMES, stored));
        assertFalse(stored.contains(AssemblyTags.DEFORM), "un champ réparé s'efface du NBT");
        assertEquals(0, stored.getCompound(AssemblyTags.PARTS).getCompound("caisse").getByte("stage"));
        // Un natif sans corps ne dit rien : le NBT reste.
        CompoundTag gardee = new CompoundTag();
        FieldSaves.save(FieldSavesTest::abimee, false, NAMES, gardee);
        assertFalse(FieldSaves.save(() -> null, false, NAMES, gardee));
        assertEquals(2, gardee.getCompound(AssemblyTags.PARTS).getCompound("caisse").getByte("stage"));
    }

    @Test
    @DisplayName("T-1591 : sans la garde, la sauvegarde d'un corps neuf efface l'état gardé (le défaut que la CI a vu)")
    void lAncienDefaut() {
        CompoundTag stored = new CompoundTag();
        FieldSaves.save(FieldSavesTest::abimee, false, NAMES, stored);
        FieldSaves.save(FieldSavesTest::neuve, false, NAMES, stored);
        CompoundTag caisse = stored.getCompound(AssemblyTags.PARTS).getCompound("caisse");
        assertEquals(0, caisse.getByte("stage"), "l'état neuf a pris la place de l'état gardé : c'est ce que la garde empêche");
        assertFalse(stored.contains(AssemblyTags.DEFORM));
    }
}
