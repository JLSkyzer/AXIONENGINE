package dev.axion.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Les cibles de forme d'un modèle (14.8, R-1261, ADR-247) : la section {@code MORF} de son conteneur, que le compilateur n'écrit
 * que pour un modèle qui en porte. Chaque cible liste les sommets qu'elle bouge, par rang croissant dans la table des sommets de
 * {@code GEOM}, et ce qu'elle leur fait à plein poids.
 *
 * <p>Logique pure ; la section est validée par le natif au chargement, ce lecteur n'en vérifie que les bornes.
 */
public final class MorphTargets {

    /** Disposition de la section que ce lecteur connaît. */
    static final int LAYOUT = 1;

    /** Flottants d'un déplacement : la position, puis la normale. */
    public static final int MOVE_FLOATS = 6;

    private static final int HEADER_BYTES = 16;
    private static final int TARGET_BYTES = 16;
    private static final int ENTRY_BYTES = 28;

    /**
     * Une cible.
     *
     * @param name son nom dans le modèle
     * @param vertices les sommets qu'elle bouge, par rang croissant
     * @param moves le déplacement de chacun, {@link #MOVE_FLOATS} flottants, à plein poids
     */
    public record Target(String name, int[] vertices, float[] moves) {}

    private MorphTargets() {}

    /**
     * Lit la section {@code MORF}.
     *
     * @param section ses octets, ou {@code null} : le modèle n'a pas de cible
     * @return les cibles, dans l'ordre du modèle ; aucune si la section manque ou ne se lit pas — l'asset se dessine alors sans elles
     */
    public static List<Target> parse(byte[] section) {
        if (section == null || section.length < HEADER_BYTES) {
            return List.of();
        }
        ByteBuffer bytes = ByteBuffer.wrap(section).order(ByteOrder.LITTLE_ENDIAN);
        long targets = Integer.toUnsignedLong(bytes.getInt(4));
        long entries = Integer.toUnsignedLong(bytes.getInt(8));
        long names = Integer.toUnsignedLong(bytes.getInt(12));
        long entriesAt = HEADER_BYTES + targets * TARGET_BYTES;
        long namesAt = entriesAt + entries * ENTRY_BYTES;
        if (bytes.getInt(0) != LAYOUT || namesAt + names != section.length) {
            return List.of();
        }
        List<Target> out = new ArrayList<>((int) targets);
        for (int rank = 0; rank < targets; rank++) {
            int at = HEADER_BYTES + rank * TARGET_BYTES;
            long first = Integer.toUnsignedLong(bytes.getInt(at));
            long count = Integer.toUnsignedLong(bytes.getInt(at + 4));
            long name = Integer.toUnsignedLong(bytes.getInt(at + 8));
            long nameBytes = Integer.toUnsignedLong(bytes.getInt(at + 12));
            if (first + count > entries || name + nameBytes > names) {
                return List.of();
            }
            int[] vertices = new int[(int) count];
            float[] moves = new float[vertices.length * MOVE_FLOATS];
            for (int entry = 0; entry < vertices.length; entry++) {
                int from = (int) (entriesAt + (first + entry) * ENTRY_BYTES);
                vertices[entry] = bytes.getInt(from);
                if (vertices[entry] < 0 || entry > 0 && vertices[entry] <= vertices[entry - 1]) {
                    return List.of();
                }
                for (int value = 0; value < MOVE_FLOATS; value++) {
                    moves[entry * MOVE_FLOATS + value] = bytes.getFloat(from + 4 + value * Float.BYTES);
                }
            }
            out.add(new Target(new String(section, (int) (namesAt + name), (int) nameBytes, StandardCharsets.UTF_8), vertices,
                    moves));
        }
        return List.copyOf(out);
    }
}
