package dev.axion.persist;

import dev.axion.definition.DefinitionIds;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Ce que la sauvegarde sait lire de l'instantané du champ de déformation que le natif écrit (22.3, ADR-241) : séparer la
 * section de parts qui le suit, la refaire au rang que la definition donne aujourd'hui aux parts, et réécrire les empreintes
 * de nom des régions qu'une migration a renommées (CAP-38). Les régions elles-mêmes ne sont jamais lues ici : seul le natif
 * juge un champ.
 *
 * <p>Format du natif, en little-endian. L'instantané : {@code version u8 = 2 | portée u8 | nombre u16}, puis par région
 * {@code index u16 | res u8 x 3 | pas f32 | drapeaux u8 | last_seq u32 | longueur u32 | name_hash u64}, la trame (qui porte, sous le
 * drapeau {@code TORN}, le masque des cellules déchirées). La section de parts le suit : {@code nombre u16 | par part rang u16, étape u8, 0 u8, santé f32,
 * structure f64, surface f64}, puis {@code longueur u32} et « AXPD ».
 */
public final class FieldBlob {

    /** Version de l'instantané. */
    public static final int VERSION = 2;

    /** Portée « relu par nom » : celle d'une sauvegarde (ADR-241 D2). */
    public static final int SCOPE_BY_NAME = 2;

    private static final int HEADER = 4;
    private static final int REGION_HEADER = 26;
    private static final int PART_RECORD = 24;
    private static final byte[] MAGIC = {'A', 'X', 'P', 'D'};

    private FieldBlob() {}

    /**
     * L'état de dommage d'une part, exact.
     *
     * @param rank rang de la part dans l'ordre du {@code DEFN}
     * @param stage étape de dommage
     * @param health points de santé restants
     * @param structure énergie de structure reçue, en joules
     * @param surface énergie de surface reçue, en joules
     */
    public record Part(int rank, int stage, float health, double structure, double surface) {}

    /**
     * Ce que le natif a écrit, séparé.
     *
     * @param snapshot l'instantané des régions, sans la section de parts
     * @param parts l'état des parts, vide sans section
     */
    public record Split(byte[] snapshot, List<Part> parts) {}

    /**
     * Sépare l'instantané de la section de parts qui le suit. Des octets qui n'ont pas la forme d'une section ne sont pas
     * pris pour elle : ils restent à l'instantané, que le natif refusera s'il est abîmé.
     *
     * @param written ce que le natif a écrit
     * @return l'instantané et les parts
     */
    public static Split split(byte[] written) {
        int tail = written.length - 8;
        if (tail < HEADER || !matches(written, tail + 4, MAGIC)) {
            return new Split(written, List.of());
        }
        ByteBuffer end = ByteBuffer.wrap(written).order(ByteOrder.LITTLE_ENDIAN);
        long length = Integer.toUnsignedLong(end.getInt(tail));
        long start = tail - length;
        if (start < HEADER) {
            return new Split(written, List.of());
        }
        int count = Short.toUnsignedInt(end.getShort((int) start));
        if (length != 2L + (long) count * PART_RECORD) {
            return new Split(written, List.of());
        }
        List<Part> parts = new ArrayList<>(count);
        int at = (int) start + 2;
        for (int i = 0; i < count; i++, at += PART_RECORD) {
            parts.add(new Part(Short.toUnsignedInt(end.getShort(at)), Byte.toUnsignedInt(end.get(at + 2)),
                    end.getFloat(at + 4), end.getDouble(at + 8), end.getDouble(at + 16)));
        }
        return new Split(java.util.Arrays.copyOf(written, (int) start), List.copyOf(parts));
    }

    /**
     * Refait la section de parts derrière un instantané.
     *
     * @param snapshot l'instantané des régions
     * @param parts les parts, au rang qu'elles ont aujourd'hui
     * @return les octets que le natif relit
     */
    public static byte[] join(byte[] snapshot, List<Part> parts) {
        if (parts.isEmpty()) {
            return snapshot;
        }
        int length = 2 + parts.size() * PART_RECORD;
        ByteBuffer out = ByteBuffer.allocate(snapshot.length + length + 8).order(ByteOrder.LITTLE_ENDIAN);
        out.put(snapshot);
        out.putShort((short) parts.size());
        for (Part part : parts) {
            out.putShort((short) part.rank());
            out.put((byte) part.stage());
            out.put((byte) 0);
            out.putFloat(part.health());
            out.putDouble(part.structure());
            out.putDouble(part.surface());
        }
        out.putInt(length);
        out.put(MAGIC);
        return out.array();
    }

    /**
     * {@return l'instantané sans région, portée « relu par nom » : ce qui porte la santé d'une assembly sans champ}
     */
    public static byte[] empty() {
        return new byte[] {VERSION, SCOPE_BY_NAME, 0, 0};
    }

    /**
     * {@return une copie de l'instantané à la portée « relu par nom »} Ce que la sauvegarde garde : ses régions se relisent
     * par nom (ADR-241 D2).
     *
     * @param snapshot l'instantané que le natif a écrit
     */
    public static byte[] byName(byte[] snapshot) {
        byte[] copy = snapshot.clone();
        if (copy.length >= HEADER) {
            copy[1] = SCOPE_BY_NAME;
        }
        return copy;
    }

    /**
     * {@return le nombre de régions que l'instantané annonce, {@code 0} s'il est trop court}
     *
     * @param snapshot l'instantané
     */
    public static int regionCount(byte[] snapshot) {
        return snapshot.length < HEADER ? 0 : Short.toUnsignedInt(
                ByteBuffer.wrap(snapshot).order(ByteOrder.LITTLE_ENDIAN).getShort(2));
    }

    /**
     * Renomme les régions d'un instantané : l'empreinte de nom de chaque région dont une migration a changé le nom devient
     * celle du nouveau nom (CAP-38). Une région que la table ne nomme pas reste telle. Un instantané dont l'enveloppe n'est
     * pas lisible est rendu tel quel : le natif le refusera.
     *
     * @param snapshot l'instantané
     * @param renames ancien nom → nouveau nom
     * @return les octets renommés, ou {@code snapshot} lui-même si rien ne change
     */
    public static byte[] renameRegions(byte[] snapshot, Map<String, String> renames) {
        if (renames.isEmpty() || snapshot.length < HEADER) {
            return snapshot;
        }
        Map<Long, Long> byHash = new java.util.HashMap<>();
        renames.forEach((from, to) -> byHash.put(DefinitionIds.hash(from), DefinitionIds.hash(to)));
        ByteBuffer in = ByteBuffer.wrap(snapshot).order(ByteOrder.LITTLE_ENDIAN);
        // Toutes les empreintes d'abord : un échange de deux noms ne se défait pas région après région.
        List<int[]> at = new ArrayList<>();
        int regions = Short.toUnsignedInt(in.getShort(2));
        int cursor = HEADER;
        for (int i = 0; i < regions; i++) {
            if (cursor + REGION_HEADER > snapshot.length) {
                return snapshot;
            }
            long next = (long) cursor + REGION_HEADER + Integer.toUnsignedLong(in.getInt(cursor + 14));
            if (next > snapshot.length) {
                return snapshot;
            }
            at.add(new int[] {cursor + 18});
            cursor = (int) next;
        }
        byte[] out = snapshot.clone();
        ByteBuffer write = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        boolean changed = false;
        for (int[] where : at) {
            Long to = byHash.get(in.getLong(where[0]));
            if (to != null) {
                write.putLong(where[0], to);
                changed = true;
            }
        }
        return changed ? out : snapshot;
    }

    private static boolean matches(byte[] bytes, int at, byte[] expected) {
        for (int i = 0; i < expected.length; i++) {
            if (bytes[at + i] != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
