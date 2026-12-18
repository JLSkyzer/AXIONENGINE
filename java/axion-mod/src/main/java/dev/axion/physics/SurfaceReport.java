package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Une surface portante à incidence à la fin d'un tick (ADR-214 D4), décodée de {@code SIM_OUT} (miroir de
 * {@code SurfaceReport::write_le}) : <strong>24 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang de la surface dans {@code aero.surfaces} ({@code u16}), les
 * drapeaux ({@code u16}, bit 0 : elle décroche), le braquage, l'incidence (rad) et la portance (N) en {@code f32}.
 *
 * <p>Dans {@code SIM_OUT} (schéma 18), la section suit celle des pattes : le nombre de surfaces ({@code u32}), 4 octets
 * réservés, puis un enregistrement par surface d'un véhicule éveillé ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index le rang de la surface dans la definition
 * @param flags {@link #STALLED}
 * @param deflection son braquage, en rad
 * @param alpha son incidence effective, braquage compris, en rad
 * @param lift sa portance, en N, signée selon sa normale
 */
public record SurfaceReport(int handleIndex, int handleGeneration, int index, int flags, float deflection, float alpha,
        float lift) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 24;

    /** Taille de l'en-tête de la section : le nombre de surfaces et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Drapeau : l'incidence est hors de la plage d'avant le décrochage. */
    public static final int STALLED = 1;

    /** {@return vrai si la surface décroche} */
    public boolean stalled() {
        return (flags & STALLED) != 0;
    }

    /**
     * Décode la section des surfaces qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge. Un enregistrement qui porte une valeur non finie est
     * ignoré.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les surfaces, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<SurfaceReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<SurfaceReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            float deflection = buffer.getFloat(at + 12);
            float alpha = buffer.getFloat(at + 16);
            float lift = buffer.getFloat(at + 20);
            if (Float.isFinite(deflection) && Float.isFinite(alpha) && Float.isFinite(lift)) {
                reports.add(new SurfaceReport(buffer.getInt(at), buffer.getInt(at + 4),
                        Short.toUnsignedInt(buffer.getShort(at + 8)), Short.toUnsignedInt(buffer.getShort(at + 10)),
                        deflection, alpha, lift));
            }
        }
        return reports;
    }
}
