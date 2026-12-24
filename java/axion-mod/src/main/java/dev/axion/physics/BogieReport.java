package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * L'état d'un bogie à la fin d'un tick (ADR-218 D10), décodé de {@code SIM_OUT} (miroir de
 * {@code BogieReport::write_le}) : <strong>40 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang du bogie dans {@code vehicle.rail.bogies} ({@code u16}), ses
 * drapeaux ({@code u16}), sa voie et son segment ({@code u32}), puis son abscisse, sa vitesse, son parcours, la pente et
 * la courbure ({@code f32}).
 *
 * <p>Dans {@code SIM_OUT} (schéma 17), la section suit celle des environnements des corps : leur nombre ({@code u32}),
 * 4 octets réservés, puis un enregistrement par bogie ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index son rang dans la definition
 * @param flags {@link #ON_TRACK}, {@link #DERAILED}, {@link #LIFTED}, {@link #FORWARD}, {@link #SEEKING},
 *     {@link #REVERSE}
 * @param track l'identifiant de sa voie ; {@code -1} sans voie
 * @param segment le segment de la voie sous son nœud
 * @param abscissa l'abscisse de son nœud sur la voie, en blocs
 * @param speed sa vitesse le long de la voie, en m/s, positive vers son avant
 * @param travel le chemin parcouru le long de la voie, en blocs, positif vers son avant
 * @param grade la pente vers son avant, le sinus de l'angle avec l'horizontale
 * @param curvature la courbure de la voie sous lui, en 1/bloc
 */
public record BogieReport(int handleIndex, int handleGeneration, int index, int flags, int track, int segment,
        float abscissa, float speed, float travel, float grade, float curvature) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 40;

    /** Taille de l'en-tête de la section : le nombre de bogies et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Le bogie est tenu à sa voie ({@code bogie_report_flags::ON_TRACK}). */
    public static final int ON_TRACK = 1;

    /** Le bogie a déraillé : son corps est libre ({@code DERAILED}). */
    public static final int DERAILED = 2;

    /** Un essieu ne porte plus de charge ({@code LIFTED}). */
    public static final int LIFTED = 4;

    /** L'avant du bogie va dans le sens de la voie ({@code FORWARD}). */
    public static final int FORWARD = 8;

    /** Le bogie cherche sa voie ({@code SEEKING}). */
    public static final int SEEKING = 16;

    /** L'inverseur de la traction est en marche arrière ({@code REVERSE}, un bogie moteur seulement, ADR-218 D6). */
    public static final int REVERSE = 32;

    /** {@return vrai si l'inverseur de la traction de son assembly est en marche arrière} */
    public boolean reverse() {
        return (flags & REVERSE) != 0;
    }

    /** {@return vrai si le bogie est tenu à sa voie} */
    public boolean onTrack() {
        return (flags & ON_TRACK) != 0;
    }

    /** {@return vrai s'il a déraillé} */
    public boolean derailed() {
        return (flags & DERAILED) != 0;
    }

    /** Le premier bit du genre de la section sous son premier essieu ({@code SECTION_SHIFT}, ADR-218 tranche 3). */
    public static final int SECTION_SHIFT = 8;

    /**
     * {@return le genre de la section en marche sous son premier essieu} : 1 la chaîne, 2 le frein, 3 la gare, 4 le
     * lanceur ; 0 sans section.
     */
    public int section() {
        return (flags >> SECTION_SHIFT) & 0xF;
    }

    /**
     * Décode la section des bogies qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les rapports, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<BogieReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<BogieReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            reports.add(new BogieReport(buffer.getInt(at), buffer.getInt(at + 4),
                    Short.toUnsignedInt(buffer.getShort(at + 8)), Short.toUnsignedInt(buffer.getShort(at + 10)),
                    buffer.getInt(at + 12), buffer.getInt(at + 16), buffer.getFloat(at + 20), buffer.getFloat(at + 24),
                    buffer.getFloat(at + 28), buffer.getFloat(at + 32), buffer.getFloat(at + 36)));
        }
        return reports;
    }
}
