package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * La pose d'une patte à la fin d'un tick (ADR-219 D5, D8), décodée de {@code SIM_OUT} (miroir de
 * {@code LegReport::write_le}) : <strong>128 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang de la patte dans {@code legs.list} ({@code u16}), les drapeaux
 * ({@code u8} : bit 0 en appui, bit 1 au sol), le nombre de points de la chaîne ({@code u8}, 2 à 9), 4 octets réservés,
 * neuf points {@code f32×3} (les absents à zéro), 4 octets réservés.
 *
 * <p>Dans {@code SIM_OUT} (schéma 17), la section suit celle de l'environnement des corps : le nombre de pattes
 * ({@code u32}), 4 octets réservés, puis un enregistrement par patte d'un marcheur éveillé ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index le rang de la patte dans la definition
 * @param flags {@link #STANCE} et {@link #ON_GROUND}
 * @param points les points posés de la chaîne, {@code x, y, z} à la suite, de la hanche au pied, au repère du corps qui
 *     porte la patte, en blocs ; le tableau n'est pas copié
 */
public record LegReport(int handleIndex, int handleGeneration, int index, int flags, float[] points) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 128;

    /** Taille de l'en-tête de la section : le nombre de pattes et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Drapeau : la patte est en appui. */
    public static final int STANCE = 1;

    /** Drapeau : son pied est au sol. */
    public static final int ON_GROUND = 2;

    /** Points d'une chaîne, au moins. */
    public static final int MIN_POINTS = 2;

    /** Points d'une chaîne, au plus : huit segments. */
    public static final int MAX_POINTS = 9;

    private static final int POINTS_AT = 16;

    /**
     * Décode la section des pattes qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge. Un enregistrement dont le nombre de points sort de
     * [{@value #MIN_POINTS}, {@value #MAX_POINTS}] ou qui porte un point non fini est ignoré.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les pattes, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<LegReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<LegReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            LegReport report = decode(buffer, (int) records + i * BYTES);
            if (report != null) {
                reports.add(report);
            }
        }
        return reports;
    }

    /** {@return l'enregistrement qui commence à {@code at}, ou {@code null} s'il est incohérent} */
    private static LegReport decode(ByteBuffer buffer, int at) {
        int count = Byte.toUnsignedInt(buffer.get(at + 11));
        if (count < MIN_POINTS || count > MAX_POINTS) {
            return null;
        }
        float[] points = new float[count * 3];
        for (int value = 0; value < points.length; value++) {
            points[value] = buffer.getFloat(at + POINTS_AT + value * 4);
            if (!Float.isFinite(points[value])) {
                return null;
            }
        }
        return new LegReport(buffer.getInt(at), buffer.getInt(at + 4), Short.toUnsignedInt(buffer.getShort(at + 8)),
                Byte.toUnsignedInt(buffer.get(at + 10)), points);
    }
}
