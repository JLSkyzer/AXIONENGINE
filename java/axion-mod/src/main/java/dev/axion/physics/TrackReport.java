package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * L'état d'une chenille à la fin d'un tick (ADR-217 D6), décodé de {@code SIM_OUT} (miroir de
 * {@code TrackReport::write_le}) : <strong>104 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang de la chenille dans {@code vehicle.tracks.list} ({@code u16}), ses
 * drapeaux ({@code u16}), la vitesse de la bande, ses glissements longitudinal et latéral, la charge que le sol porte
 * et la part des échantillons de sol qui portent ({@code f32}), le chemin parcouru par la bande ({@code f64}), puis la
 * compression de chacun des seize galets ({@code f32}).
 *
 * <p>Dans {@code SIM_OUT} (schéma 20), la section suit celle des enveloppes : le nombre de chenilles ({@code u32}),
 * 4 octets réservés, puis un enregistrement par chenille ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index son rang dans la definition
 * @param flags {@link #ON_GROUND}
 * @param speed la vitesse de la bande, en m/s, positive en marche avant
 * @param slipLong le glissement longitudinal de la bande contre le sol
 * @param slipLat le glissement latéral moyen des échantillons, pondéré par leur charge
 * @param load la charge que le sol porte sur la chenille, en newtons
 * @param grounded la part des échantillons de sol qui portent, de 0 à 1
 * @param travel le chemin que la bande a parcouru depuis la pose de la chenille, en mètres, positif en marche avant
 * @param compression la compression de chaque galet, relative à la pose du modèle, en fraction de son débattement ;
 *     toujours {@link #MAX_ROAD_WHEELS} valeurs, 0 au-delà des galets de la chenille
 */
public record TrackReport(int handleIndex, int handleGeneration, int index, int flags, float speed, float slipLong,
        float slipLat, float load, float grounded, double travel, float[] compression) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 104;

    /** Taille de l'en-tête de la section : le nombre de chenilles et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Les galets d'une chenille, au plus ({@code MAX_ROAD_WHEELS}). */
    public static final int MAX_ROAD_WHEELS = 16;

    /** Un échantillon de la chenille au moins porte sur le sol ({@code track_report_flags::ON_GROUND}). */
    public static final int ON_GROUND = 1;

    /** Garde sa propre copie des compressions : un rapport ne change pas après sa lecture. */
    public TrackReport {
        compression = compression.clone();
    }

    /** {@return une copie des compressions des galets} */
    @Override
    public float[] compression() {
        return compression.clone();
    }

    /** {@return la compression du galet de rang {@code wheel}, 0 hors des seize galets} */
    public float compression(int wheel) {
        return wheel < 0 || wheel >= MAX_ROAD_WHEELS ? 0f : compression[wheel];
    }

    /** {@return vrai si un échantillon de sol au moins porte} */
    public boolean onGround() {
        return (flags & ON_GROUND) != 0;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TrackReport report && handleIndex == report.handleIndex
                && handleGeneration == report.handleGeneration && index == report.index && flags == report.flags
                && Float.compare(speed, report.speed) == 0 && Float.compare(slipLong, report.slipLong) == 0
                && Float.compare(slipLat, report.slipLat) == 0 && Float.compare(load, report.load) == 0
                && Float.compare(grounded, report.grounded) == 0 && Double.compare(travel, report.travel) == 0
                && java.util.Arrays.equals(compression, report.compression);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(handleIndex, handleGeneration, index, flags, speed, slipLong, slipLat, load,
                grounded, travel, java.util.Arrays.hashCode(compression));
    }

    @Override
    public String toString() {
        return "TrackReport[" + handleIndex + ":" + handleGeneration + " #" + index + " flags=" + flags + " speed="
                + speed + " slipLong=" + slipLong + " slipLat=" + slipLat + " load=" + load + " grounded=" + grounded
                + " travel=" + travel + " compression=" + java.util.Arrays.toString(compression) + "]";
    }

    /**
     * Décode la section des chenilles qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les rapports, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<TrackReport> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<TrackReport> reports = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            float[] compression = new float[MAX_ROAD_WHEELS];
            for (int wheel = 0; wheel < MAX_ROAD_WHEELS; wheel++) {
                compression[wheel] = buffer.getFloat(at + 40 + 4 * wheel);
            }
            reports.add(new TrackReport(buffer.getInt(at), buffer.getInt(at + 4),
                    Short.toUnsignedInt(buffer.getShort(at + 8)), Short.toUnsignedInt(buffer.getShort(at + 10)),
                    buffer.getFloat(at + 12), buffer.getFloat(at + 16), buffer.getFloat(at + 20),
                    buffer.getFloat(at + 24), buffer.getFloat(at + 28), buffer.getDouble(at + 32), compression));
        }
        return reports;
    }
}
