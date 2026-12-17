package dev.axion.physics;

import dev.axion.net.MotorStates;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * L'état du motopropulseur d'un véhicule à la fin d'un tick (ADR-163 D1), décodé de {@code SIM_OUT} (miroir de
 * {@code VehicleReport::write_le}) : <strong>72 octets</strong> little-endian (R-271) — le handle de l'assembly
 * (index puis génération, {@code u32}), le régime et la charge ({@code f32}), le rapport ({@code i8}), les drapeaux
 * ({@code u8}), l'inclinaison de consigne de l'équilibre ({@code i16} au dix-millième de radian, ADR-215 D7), la position
 * de la direction, le contenu des 4 réserves ({@code f32}, ADR-182), puis le
 * régime et la puissance des 4 moteurs électriques ({@code f32}, ADR-182 D5). Un enregistrement par véhicule éveillé.
 *
 * <p>Dans {@code SIM_OUT} (schéma 4), la section des véhicules suit celle des roues : leur nombre ({@code u32}),
 * 4 octets réservés, puis les enregistrements ({@link #decodeSection}).
 *
 * @param handleIndex index du handle d'assembly (DM-01)
 * @param handleGeneration génération du handle d'assembly
 * @param rpm régime du moteur, en tr/min
 * @param load charge du moteur dans [0, 1]
 * @param gear rang du rapport engagé, négatif en marche arrière, 0 au point mort
 * @param flags drapeaux {@link #SHIFTING}, {@link #RUNNING}, {@link #DRIVER}, {@link #FALLEN}
 * @param steer position de la direction dans [-1, 1], positive à droite : la consigne après la vitesse de braquage
 *     (ADR-159 D7), celle que les roues suivent
 * @param store0 le contenu de la réserve de rang 0, dans son unité ; 0 sans (ADR-176 D3, ADR-182)
 * @param store1 celui de la réserve de rang 1
 * @param store2 celui de la réserve de rang 2
 * @param store3 celui de la réserve de rang 3
 * @param motors le régime et la puissance de chaque moteur électrique ; {@link MotorStates#NONE} sans
 * @param leanTarget l'inclinaison de consigne de l'équilibre, en radians, positive à droite ; 0 sans équilibre déclaré
 *     ou quand il lâche (ADR-215 D7)
 */
public record VehicleReport(
        int handleIndex, int handleGeneration, float rpm, float load, int gear, int flags, float steer, float store0,
        float store1, float store2, float store3, MotorStates motors, float leanTarget) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 72;

    /** Taille de l'en-tête de la section : le nombre de véhicules et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Drapeau : un changement de rapport est en cours ({@code vehicle_report_flags::SHIFTING}). */
    public static final int SHIFTING = 1;

    /** Drapeau : le moteur tourne ({@code vehicle_report_flags::RUNNING}). */
    public static final int RUNNING = 2;

    /** Drapeau : le siège conducteur est occupé ({@code vehicle_report_flags::DRIVER}). */
    public static final int DRIVER = 4;

    /** Drapeau : l'équilibre a lâché, le véhicule est tombé ({@code vehicle_report_flags::FALLEN}, ADR-215 D5). */
    public static final int FALLEN = 8;

    /** Le pas de l'inclinaison de consigne, en radians ({@code VehicleReport::LEAN_STEP}). */
    public static final float LEAN_STEP = 1.0e-4f;

    /**
     * Décode un véhicule à la position {@code base} du tampon.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de l'enregistrement
     * @return l'état décodé
     */
    public static VehicleReport decode(ByteBuffer buffer, int base) {
        return new VehicleReport(
                buffer.getInt(base),
                buffer.getInt(base + 4),
                buffer.getFloat(base + 8),
                buffer.getFloat(base + 12),
                buffer.get(base + 16),
                Byte.toUnsignedInt(buffer.get(base + 17)),
                buffer.getFloat(base + 20),
                buffer.getFloat(base + 24),
                buffer.getFloat(base + 28),
                buffer.getFloat(base + 32),
                buffer.getFloat(base + 36),
                new MotorStates(
                        buffer.getFloat(base + 40), buffer.getFloat(base + 44), buffer.getFloat(base + 48),
                        buffer.getFloat(base + 52), buffer.getFloat(base + 56), buffer.getFloat(base + 60),
                        buffer.getFloat(base + 64), buffer.getFloat(base + 68)),
                buffer.getShort(base + 18) * LEAN_STEP);
    }

    /**
     * Un rapport sans équilibre.
     *
     * @param handleIndex index du handle
     * @param handleGeneration génération du handle
     * @param rpm régime
     * @param load charge
     * @param gear rapport
     * @param flags drapeaux
     * @param steer direction
     * @param store0 réserve 0
     * @param store1 réserve 1
     * @param store2 réserve 2
     * @param store3 réserve 3
     * @param motors moteurs électriques
     */
    public VehicleReport(int handleIndex, int handleGeneration, float rpm, float load, int gear, int flags,
            float steer, float store0, float store1, float store2, float store3, MotorStates motors) {
        this(handleIndex, handleGeneration, rpm, load, gear, flags, steer, store0, store1, store2, store3, motors, 0f);
    }

    /** Un rapport sans moteur électrique. */
    public VehicleReport(int handleIndex, int handleGeneration, float rpm, float load, int gear, int flags,
            float steer, float store0, float store1, float store2, float store3) {
        this(handleIndex, handleGeneration, rpm, load, gear, flags, steer, store0, store1, store2, store3, MotorStates.NONE);
    }

    /** {@return le contenu de la réserve au rang {@code slot} ; 0 hors des 4 rangs} */
    public float store(int slot) {
        return switch (slot) {
            case 0 -> store0;
            case 1 -> store1;
            case 2 -> store2;
            case 3 -> store3;
            default -> 0f;
        };
    }

    /**
     * Décode la section des véhicules qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les états, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<VehicleReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<VehicleReport> vehicles = new ArrayList<>((int) count);
        for (int rank = 0; rank < count; rank++) {
            vehicles.add(decode(buffer, (int) records + rank * BYTES));
        }
        return vehicles;
    }
}
