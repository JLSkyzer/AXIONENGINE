package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * La pose d'une patte à la fin d'un tick (ADR-219 D5, D8), décodée de {@code SIM_OUT} (miroir de
 * {@code LegReport::write_le}) : <strong>144 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang de la patte dans {@code legs.list} ({@code u16}), les drapeaux
 * ({@code u8} : bit 0 en appui, bit 1 au sol, bit 2 le marcheur est tombé, bit 3 il se tient au repos, bit 4 un pas
 * imposé mène le pied), le nombre de points de la chaîne ({@code u8}, 2 à 9), la phase de la patte ({@code f32}), neuf
 * points {@code f32×3} (les absents à zéro), le rang de l'allure ({@code u8}, 255 aucune), un octet à zéro, l'index du
 * matériau du sol sous le pied ({@code u16}, 65535 aucun, {@code SIM_OUT} 23), la cible
 * du pied ({@code f32×3}), la force de soutien du pied en newtons ({@code f32}) ; 128 octets avant la tranche 6
 * d'ADR-219 ({@code SIM_OUT} 19).
 *
 * <p>Dans {@code SIM_OUT} (schéma 17), la section suit celle de l'environnement des corps : le nombre de pattes
 * ({@code u32}), 4 octets réservés, puis un enregistrement par patte d'un marcheur éveillé ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index le rang de la patte dans la definition
 * @param flags {@link #STANCE}, {@link #ON_GROUND}, {@link #FALLEN}, {@link #RESTING} et {@link #LED}
 * @param phase la phase de la patte dans son cycle, dans [0, 1)
 * @param gait le rang de l'allure en cours dans {@code legs.gaits}, ou {@link #NO_GAIT}
 * @param target le point où le pied se pose ou s'est posé, au repère du corps porteur, en blocs
 * @param load la force de soutien du pied, en newtons
 * @param material l'index, dans la table des matériaux de la session, du sol que touche le pied, ou {@link #NO_MATERIAL}
 * @param points les points posés de la chaîne, {@code x, y, z} à la suite, de la hanche au pied, au repère du corps qui
 *     porte la patte, en blocs ; le tableau n'est pas copié
 */
public record LegReport(int handleIndex, int handleGeneration, int index, int flags, float phase, int gait,
        float[] points, float[] target, float load, int material) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 144;

    /** Taille de l'en-tête de la section : le nombre de pattes et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Drapeau : la patte est en appui. */
    public static final int STANCE = 1;

    /** Drapeau : son pied est au sol. */
    public static final int ON_GROUND = 2;

    /** Drapeau : le marcheur est tombé. */
    public static final int FALLEN = 4;

    /** Drapeau : le marcheur se tient au repos, tous ses pieds chez eux. */
    public static final int RESTING = 8;

    /** Drapeau : un pas imposé (l'API, un contrôleur) mène le pied. */
    public static final int LED = 16;

    /** Le rang d'allure d'un marcheur sans allure déclarée. */
    public static final int NO_GAIT = 255;

    /** Aucun matériau : en l'air, ou sur un sol qui n'en déclare pas. */
    public static final int NO_MATERIAL = 0xFFFF;

    /** Points d'une chaîne, au moins. */
    public static final int MIN_POINTS = 2;

    /** Points d'une chaîne, au plus : huit segments. */
    public static final int MAX_POINTS = 9;

    private static final int PHASE_AT = 12;
    private static final int POINTS_AT = 16;
    private static final int GAIT_AT = 124;
    private static final int MATERIAL_AT = 126;
    private static final int TARGET_AT = 128;
    private static final int LOAD_AT = 140;

    /**
     * Décode la section des pattes qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge. Un enregistrement dont le nombre de points sort de
     * [{@value #MIN_POINTS}, {@value #MAX_POINTS}] ou qui porte un nombre non fini (point, phase, cible, charge) est ignoré.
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
        float[] target = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            target[axis] = buffer.getFloat(at + TARGET_AT + axis * 4);
        }
        float phase = buffer.getFloat(at + PHASE_AT);
        float load = buffer.getFloat(at + LOAD_AT);
        if (!Float.isFinite(phase) || !Float.isFinite(load) || !Float.isFinite(target[0]) || !Float.isFinite(target[1])
                || !Float.isFinite(target[2])) {
            return null;
        }
        return new LegReport(buffer.getInt(at), buffer.getInt(at + 4), Short.toUnsignedInt(buffer.getShort(at + 8)),
                Byte.toUnsignedInt(buffer.get(at + 10)), phase, Byte.toUnsignedInt(buffer.get(at + GAIT_AT)), points,
                target, load, Short.toUnsignedInt(buffer.getShort(at + MATERIAL_AT)));
    }
}
