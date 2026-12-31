package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.DefinitionIds;
import dev.axion.definition.Revisions;
import dev.axion.entity.AssemblyBinding;
import dev.axion.persist.FieldBlob;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1473 à T-1476 (ADR-241 D4, D7) : l'état de dommage se garde par nom de part, le poseur seul, les sièges par nom. */
class AssemblyTagsFieldTest {

    private static final List<String> NAMES = List.of("capot", "toit", "coque");

    @Test
    @DisplayName("T-1473, T-431 : l'état d'une part se range par nom et se relit au rang qu'elle a aujourd'hui, en nombre complet")
    void parCommeNom() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putParts(stored, NAMES, List.of(new FieldBlob.Part(0, 2, 87.25f, 1.0e12, 70_000.5),
                new FieldBlob.Part(2, 5, 0f, 0.0, 3.0e5)));
        CompoundTag capot = stored.getCompound(AssemblyTags.PARTS).getCompound("capot");
        assertEquals(1.0e12, capot.getDouble("structure"), "bien au-delà de 65 504 J");
        // La definition réordonne ses parts : l'état suit le nom, pas le rang.
        List<FieldBlob.Part> read = AssemblyTags.parts(stored, List.of("coque", "capot", "toit"), note -> {
            throw new AssertionError(note);
        });
        assertEquals(List.of(new FieldBlob.Part(0, 5, 0f, 0.0, 3.0e5), new FieldBlob.Part(1, 2, 87.25f, 1.0e12, 70_000.5)),
                read);
    }

    @Test
    @DisplayName("T-1473 : une part que la definition n'a plus reste dans le NBT et se dit ; une part impossible est laissée de côté")
    void partsAbsentesEtImpossibles() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putParts(stored, NAMES, List.of(new FieldBlob.Part(1, 3, 10f, 5.0, 6.0)));
        List<String> notes = new ArrayList<>();
        assertTrue(AssemblyTags.parts(stored, List.of("capot"), notes::add).isEmpty());
        assertEquals(1, notes.size());
        assertTrue(notes.get(0).contains("toit"));
        assertTrue(stored.getCompound(AssemblyTags.PARTS).contains("toit"), "gardée pour une definition qui la retrouve");
        // Une nouvelle sauvegarde n'efface pas ce qu'elle ne sait pas relire.
        AssemblyTags.putParts(stored, List.of("capot"), List.of(new FieldBlob.Part(0, 1, 90f, 1.0, 1.0)));
        assertTrue(stored.getCompound(AssemblyTags.PARTS).contains("toit"));
        assertTrue(stored.getCompound(AssemblyTags.PARTS).contains("capot"));

        for (CompoundTag bad : List.of(entry(6, 1f, 1.0, 1.0), entry(-1, 1f, 1.0, 1.0), entry(1, -1f, 1.0, 1.0),
                entry(1, Float.NaN, 1.0, 1.0), entry(1, 1f, -1.0, 1.0), entry(1, 1f, 1.0, Double.POSITIVE_INFINITY))) {
            CompoundTag one = new CompoundTag();
            CompoundTag parts = new CompoundTag();
            parts.put("capot", bad);
            one.put(AssemblyTags.PARTS, parts);
            List<String> said = new ArrayList<>();
            assertTrue(AssemblyTags.parts(one, NAMES, said::add).isEmpty(), bad.toString());
            assertEquals(1, said.size(), bad.toString());
        }
    }

    private static CompoundTag entry(int stage, float health, double structure, double surface) {
        CompoundTag entry = new CompoundTag();
        entry.putByte("stage", (byte) stage);
        entry.putFloat("health", health);
        entry.putDouble("structure", structure);
        entry.putDouble("surface", surface);
        return entry;
    }

    @Test
    @DisplayName("T-1473 : sans part, rien ne s'écrit ; une clé réservée d'une ancienne version n'est pas prise pour un état")
    void sansPart() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putParts(stored, NAMES, List.of());
        assertFalse(stored.contains(AssemblyTags.PARTS));
        stored.putByteArray(AssemblyTags.PARTS, new byte[] {1, 2, 3});
        assertFalse(FieldSaves.pending(stored), "un tableau d'octets n'est pas un état de dommage");
        assertTrue(AssemblyTags.parts(stored, NAMES, note -> {}).isEmpty());
        stored.put(AssemblyTags.PARTS, entry(1, 1f, 1.0, 1.0));
        assertTrue(FieldSaves.pending(stored));
        stored.remove(AssemblyTags.PARTS);
        stored.putByteArray(AssemblyTags.DEFORM, FieldBlob.empty());
        assertTrue(FieldSaves.pending(stored));
    }

    @Test
    @DisplayName("T-1474 : une migration qui renomme une part, un siège ou une région garde leur état (CAP-38)")
    void renommages() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putParts(stored, NAMES, List.of(new FieldBlob.Part(0, 2, 50f, 1.0, 2.0)));
        AssemblyTags.putSeatsOff(stored, List.of("pilote"), List.of("pilote", "passager"));
        ByteBuffer region = ByteBuffer.allocate(4 + 28 + 2 + 1).order(ByteOrder.LITTLE_ENDIAN);
        region.put((byte) 2).put((byte) 2).putShort((short) 1);
        region.putShort((short) 0).put(new byte[] {5, 5, 5}).putFloat(0.01f).put((byte) 0).putInt(1).putInt(1)
                .putLong(DefinitionIds.hash("aile")).putShort((short) 2).put(new byte[] {7, 7}).put((byte) 9);
        stored.putByteArray(AssemblyTags.DEFORM, region.array());
        Revisions.Migration migration = new Revisions.Migration(1, Map.of("parts", Map.of("capot", "hood"),
                "seats", Map.of("pilote", "conducteur"), "regions", Map.of("aile", "wing")));

        assertEquals(3, AssemblyTags.rename(stored, migration));

        assertTrue(stored.getCompound(AssemblyTags.PARTS).contains("hood"));
        assertFalse(stored.getCompound(AssemblyTags.PARTS).contains("capot"));
        assertEquals(List.of("conducteur"), AssemblyTags.seatsOff(stored));
        ByteBuffer renamed = ByteBuffer.wrap(stored.getByteArray(AssemblyTags.DEFORM)).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(DefinitionIds.hash("wing"), renamed.getLong(4 + 18));
        assertArrayEquals(new byte[] {7, 7, 9}, java.util.Arrays.copyOfRange(renamed.array(), 4 + 28, 4 + 31));
    }

    @Test
    @DisplayName("T-1475 : les sièges condamnés se gardent par nom ; ceux que la definition ne nomme plus restent")
    void siegesCondamnes() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putSeatsOff(stored, List.of("pilote"), List.of("pilote", "passager"));
        assertEquals(List.of("pilote"), AssemblyTags.seatsOff(stored));
        // Le pilote est réparé, un siège d'une ancienne definition reste.
        stored.put(AssemblyTags.SEATS_OFF, strings("pilote", "soute"));
        AssemblyTags.putSeatsOff(stored, List.of(), List.of("pilote", "passager"));
        assertEquals(List.of("soute"), AssemblyTags.seatsOff(stored));
        AssemblyTags.putSeatsOff(new CompoundTag(), List.of(), List.of("pilote"));
        CompoundTag clean = new CompoundTag();
        AssemblyTags.putSeatsOff(clean, List.of(), List.of("pilote"));
        assertFalse(clean.contains(AssemblyTags.SEATS_OFF), "aucun siège condamné : aucune clé");
    }

    private static net.minecraft.nbt.ListTag strings(String... values) {
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        for (String value : values) {
            list.add(net.minecraft.nbt.StringTag.valueOf(value));
        }
        return list;
    }

    @Test
    @DisplayName("T-1475 (ADR-241 D7) : le poseur seul se garde, ni clé ni propriété")
    void poseur() {
        CompoundTag stored = new CompoundTag();
        assertTrue(AssemblyTags.placer(stored).isEmpty());
        UUID who = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        AssemblyTags.putPlacer(stored, who);
        assertEquals(who, AssemblyTags.placer(stored).orElseThrow());
        AssemblyTags.putPlacer(stored, null);
        assertTrue(AssemblyTags.placer(stored).isEmpty());
        stored.putString(AssemblyTags.PLACER, "pas un uuid");
        assertTrue(AssemblyTags.placer(stored).isEmpty(), "une clé illisible n'est pas un poseur");
    }

    @Test
    @DisplayName("T-1476 : un NBT au schéma 9 se migre au 10 sans rien inventer : ses parts, son champ et son état de départ")
    void migration9Vers10() {
        CompoundTag v9 = new CompoundTag();
        v9.putInt(AssemblyTags.VERSION, 9);
        v9.putLong(AssemblyTags.DEFINITION, 0x1234L);
        v9.putByteArray("axion:legs", new byte[] {1});
        CompoundTag v10 = AssemblyTags.migrate(v9);
        assertEquals(AssemblyBinding.NBT_SCHEMA, AssemblyTags.version(v10).orElseThrow());
        assertEquals(10, AssemblyTags.version(v10).orElseThrow());
        assertArrayEquals(new byte[] {1}, v10.getByteArray("axion:legs"));
        assertFalse(v10.contains(AssemblyTags.PARTS) || v10.contains(AssemblyTags.DEFORM) || v10.contains(AssemblyTags.INITIAL),
                "une assembly déjà née ne reçoit pas d'état de départ");
        assertEquals(9, v9.getInt(AssemblyTags.VERSION), "l'original n'est pas touché");
        assertNotNull(AssemblyTags.migrate(v10));
    }
}
