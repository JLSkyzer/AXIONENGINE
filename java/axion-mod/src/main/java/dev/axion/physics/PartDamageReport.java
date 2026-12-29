package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * La santé d'une part que C-35 a changée ce tick (ADR-236 D7), décodée de {@code SIM_OUT} (miroir de
 * {@code PartDamageReport::write_le}) : <strong>40 octets</strong> little-endian (R-271).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération de ce handle
 * @param part le rang de la part dans la definition (celui du {@code DEFN}, qui ignore les parts sans {@code root_node})
 * @param from l'étape avant le tick, voir {@link #STAGES}
 * @param to l'étape après
 * @param health la santé restante, en fraction de son maximum
 * @param structureEnergy l'énergie de structure cumulée, en joules (ce que C-43 lira)
 * @param surfaceEnergy l'énergie d'usure cumulée, en joules (ce que C-47 lira)
 * @param energy l'énergie reçue ce tick, multiplicateurs compris, en joules
 * @param seq le rang du dernier impact compté, 0 pour un changement qui n'en vient pas (réparation)
 * @param author l'entité qui a causé le dernier impact, 0 sans
 * @param source l'origine du dernier impact, dans l'ordre d'{@code ImpactOrigin}
 * @param flags la nature du dernier impact
 */
public record PartDamageReport(int handleIndex, int handleGeneration, int part, int from, int to, float health,
        float structureEnergy, float surfaceEnergy, float energy, int seq, int author, int source, int flags) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 40;

    /** Taille de l'en-tête de la section : le nombre de rapports et les compteurs du tick. */
    public static final int SECTION_HEADER_BYTES = 32;

    /** Les étapes d'une part, dans l'ordre de leur valeur (13.3, étape 7). */
    public static final List<String> STAGES =
            List.of("INTACT", "SCRATCHED", "DAMAGED", "HEAVY", "DESTROYED", "DETACHED");

    /**
     * Les rapports d'un tick et les compteurs de la chaîne de dommage ({@code axion.damage.*}).
     *
     * @param processed impacts répartis ce tick
     * @param deferred impacts qui attendent le tick suivant
     * @param forcedMerges impacts fondus parce que la file était pleine
     * @param propagated transmissions à une part parente
     * @param roundingRejected impacts que l'arrondi du réseau a refusés ({@code E-8020})
     * @param noRegion impacts sans région : rien à déformer
     * @param reports les parts changées
     */
    public record Section(long processed, long deferred, long forcedMerges, long propagated, long roundingRejected,
            long noRegion, List<PartDamageReport> reports) {

        /** Un tick sans rien. */
        public static final Section EMPTY = new Section(0, 0, 0, 0, 0, 0, List.of());
    }

    /**
     * {@return les octets que la section occupe, sans la lire}
     *
     * @param buffer tampon en little-endian
     * @param base offset de son premier octet
     */
    public static long sectionBytes(ByteBuffer buffer, int base) {
        if (base < 0 || (long) base + SECTION_HEADER_BYTES > buffer.capacity()) {
            return -1;
        }
        return SECTION_HEADER_BYTES + Integer.toUnsignedLong(buffer.getInt(base)) * BYTES;
    }

    /**
     * Décode la section qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas donne une section
     * vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return la section ; {@link Section#EMPTY} si elle est tronquée
     */
    public static Section decodeSection(ByteBuffer buffer, int base) {
        long size = sectionBytes(buffer, base);
        if (size < 0 || (long) base + size > buffer.capacity()) {
            return Section.EMPTY;
        }
        int count = (int) ((size - SECTION_HEADER_BYTES) / BYTES);
        List<PartDamageReport> reports = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            reports.add(decode(buffer, base + SECTION_HEADER_BYTES + i * BYTES));
        }
        return new Section(unsigned(buffer, base + 4), unsigned(buffer, base + 8), unsigned(buffer, base + 12),
                unsigned(buffer, base + 16), unsigned(buffer, base + 20), unsigned(buffer, base + 24),
                List.copyOf(reports));
    }

    private static long unsigned(ByteBuffer b, int at) {
        return Integer.toUnsignedLong(b.getInt(at));
    }

    private static PartDamageReport decode(ByteBuffer b, int at) {
        return new PartDamageReport(b.getInt(at), b.getInt(at + 4), Short.toUnsignedInt(b.getShort(at + 8)),
                Byte.toUnsignedInt(b.get(at + 10)), Byte.toUnsignedInt(b.get(at + 11)), b.getFloat(at + 12),
                b.getFloat(at + 16), b.getFloat(at + 20), b.getFloat(at + 24), b.getInt(at + 28), b.getInt(at + 32),
                Byte.toUnsignedInt(b.get(at + 36)), Byte.toUnsignedInt(b.get(at + 37)));
    }
}
