package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Ce que le dernier sous-pas a fait d'un propulseur (ADR-204 D3), décodé de {@code SIM_OUT} (miroir de
 * {@code ThrusterReport::write_le}) : <strong>20 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang du propulseur dans {@code propulsion.thrusters} ({@code u16}),
 * le régime de son arbre ({@code i16}, en pas de {@link #RPM_STEP} ; depuis le schéma 27, zéro avant), puis la poussée et
 * le niveau ({@code f32}).
 *
 * <p>Dans {@code SIM_OUT} (schéma 12), la section suit celle des couplages : leur nombre ({@code u32}), 4 octets
 * réservés, puis un enregistrement par propulseur d'un véhicule éveillé ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index son rang dans la definition
 * @param thrust la poussée moyenne du dernier sous-pas, en newtons, le long de son axe : négative en poussée inverse
 * @param level son niveau, {@code |poussée| / max_thrust}, dans [0, 1]
 * @param rpm le régime de l'arbre qui le mène, en tr/min, négatif à l'envers (A412) ; 0 pour un propulseur direct
 */
public record ThrusterReport(int handleIndex, int handleGeneration, int index, float thrust, float level, float rpm) {

    /** Le pas du régime rapporté, en tr/min : {@code ThrusterReport::RPM_STEP} au natif. */
    public static final float RPM_STEP = 2f;

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 20;

    /** Taille de l'en-tête de la section : le nombre de propulseurs et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /**
     * Décode la section des propulseurs qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les rapports, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<ThrusterReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<ThrusterReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            reports.add(new ThrusterReport(buffer.getInt(at), buffer.getInt(at + 4),
                    Short.toUnsignedInt(buffer.getShort(at + 8)), buffer.getFloat(at + 12), buffer.getFloat(at + 16),
                    buffer.getShort(at + 10) * RPM_STEP));
        }
        return reports;
    }

    /**
     * {@return le régime de l'arbre d'un véhicule, en tr/min : un véhicule n'en a qu'un, et tous les propulseurs qu'il mène
     * rapportent le même ; 0 si aucun ne tourne}
     *
     * @param rpms le régime que chaque propulseur rapporte
     */
    public static float shaftRpm(float[] rpms) {
        for (float rpm : rpms) {
            if (rpm != 0f) {
                return rpm;
            }
        }
        return 0f;
    }
}
