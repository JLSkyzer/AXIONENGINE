package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Une enveloppe plus légère que l'air à la fin d'un tick (ADR-214 D7), décodée de {@code SIM_OUT} (miroir de
 * {@code EnvelopeReport::write_le}) : <strong>20 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang de l'enveloppe dans {@code envelopes} ({@code u16}), les drapeaux
 * ({@code u16}, bit 0 : son node est dans un fluide), la température de son gaz (K) et sa poussée (N) en {@code f32}.
 *
 * <p>Dans {@code SIM_OUT} (schéma 18), la section suit celle des surfaces à incidence : le nombre d'enveloppes
 * ({@code u32}), 4 octets réservés, puis un enregistrement par enveloppe d'un véhicule éveillé ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index le rang de l'enveloppe dans la definition
 * @param flags {@link #IN_FLUID}
 * @param temperature la température de son gaz, en K
 * @param lift sa poussée, en N, positive à l'opposé de la gravité
 */
public record EnvelopeReport(int handleIndex, int handleGeneration, int index, int flags, float temperature,
        float lift) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 20;

    /** Taille de l'en-tête de la section : le nombre d'enveloppes et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Drapeau : son node est dans un fluide, elle ne porte pas dans l'air. */
    public static final int IN_FLUID = 1;

    /**
     * Décode la section des enveloppes qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge. Un enregistrement qui porte une valeur non finie est
     * ignoré.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les enveloppes, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<EnvelopeReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<EnvelopeReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            float temperature = buffer.getFloat(at + 12);
            float lift = buffer.getFloat(at + 16);
            if (Float.isFinite(temperature) && Float.isFinite(lift)) {
                reports.add(new EnvelopeReport(buffer.getInt(at), buffer.getInt(at + 4),
                        Short.toUnsignedInt(buffer.getShort(at + 8)), Short.toUnsignedInt(buffer.getShort(at + 10)),
                        temperature, lift));
            }
        }
        return reports;
    }
}
