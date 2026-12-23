package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * La température du moteur ou d'un propulseur à la fin d'un tick (ADR-214 D6), décodée de {@code SIM_OUT} (miroir de
 * {@code ThermalReport::write_le}) : <strong>20 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang de la température ({@code u16} : 0 le moteur, {@code 1 + n} le
 * propulseur {@code n}), les drapeaux ({@code u16}, réservés), la température en K et le facteur de puissance que sa
 * table {@code power} lui donne, en {@code f32}.
 *
 * <p>Dans {@code SIM_OUT} (schéma 21), la section suit celle des chenilles : le nombre de températures ({@code u32}),
 * 4 octets réservés, puis un enregistrement par température déclarée d'un véhicule éveillé ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index le rang : 0 le moteur, {@code 1 + n} le propulseur {@code n}
 * @param flags réservés, à zéro
 * @param temperature la température, en K
 * @param power le facteur de puissance de sa table, 1 sans table
 */
public record ThermalReport(int handleIndex, int handleGeneration, int index, int flags, float temperature,
        float power) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 20;

    /** Taille de l'en-tête de la section : le nombre de températures et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Le rang du moteur ; celui du propulseur {@code n} est {@code 1 + n}. */
    public static final int ENGINE = 0;

    /**
     * Décode la section des températures qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge. Un enregistrement qui porte une valeur non finie est
     * ignoré.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les températures, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<ThermalReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<ThermalReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            float temperature = buffer.getFloat(at + 12);
            float power = buffer.getFloat(at + 16);
            if (Float.isFinite(temperature) && Float.isFinite(power)) {
                reports.add(new ThermalReport(buffer.getInt(at), buffer.getInt(at + 4),
                        Short.toUnsignedInt(buffer.getShort(at + 8)), Short.toUnsignedInt(buffer.getShort(at + 10)),
                        temperature, power));
            }
        }
        return reports;
    }
}
