package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * La réduction de traînée qu'un véhicule subit dans le sillage d'autres (ADR-214 D8), décodée de {@code SIM_OUT} (miroir
 * de {@code WakeReport::write_le}) : <strong>16 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), la réduction de 0 à 1 en {@code f32}, 4 octets réservés. La source
 * {@code body.wake} la lit.
 *
 * <p>Dans {@code SIM_OUT} (schéma 22), la section suit celle des températures : le nombre de rapports ({@code u32}),
 * 4 octets réservés, puis un enregistrement par véhicule éveillé qui laisse un sillage ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param reduction la réduction de la traînée, de 0 (hors de tout sillage) à 1
 */
public record WakeReport(int handleIndex, int handleGeneration, float reduction) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 16;

    /** Taille de l'en-tête de la section : le nombre de rapports et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /**
     * Décode la section des sillages qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris, donne
     * une liste vide plutôt qu'une lecture hors de la charge. Un enregistrement qui porte une valeur non finie est ignoré.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les rapports, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<WakeReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<WakeReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            float reduction = buffer.getFloat(at + 8);
            if (Float.isFinite(reduction)) {
                reports.add(new WakeReport(buffer.getInt(at), buffer.getInt(at + 4), reduction));
            }
        }
        return reports;
    }
}
