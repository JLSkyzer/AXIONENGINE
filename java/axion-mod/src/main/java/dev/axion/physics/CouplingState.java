package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Ce que le dernier sous-pas a vu d'un couplage (ADR-201 D2), décodé de {@code SIM_OUT} (miroir de
 * {@code CouplingState::write_le}) : <strong>24 octets</strong> little-endian (R-271) — le handle de l'assembly
 * ({@code u32} index, {@code u32} génération), le rang du couplage dans la definition et ses drapeaux ({@code u16}),
 * puis le rapport en vigueur, l'écart de vitesse et l'écart de position ({@code f32}).
 *
 * <p>Dans {@code SIM_OUT} (schéma 11), la section suit celle des attaches : leur nombre ({@code u32}), 4 octets
 * réservés, puis un enregistrement par couplage éveillé, dans l'ordre de leur création
 * ({@link #decodeSection}).
 *
 * @param handleIndex index du handle de l'assembly
 * @param handleGeneration génération du handle de l'assembly
 * @param index son rang dans la definition
 * @param flags drapeaux, {@link #BROKEN}
 * @param ratio le rapport en vigueur, signé : celui de la fiche ou celui qu'une instance a réglé (ADR-188 D5)
 * @param velocityError l'écart de vitesse des deux joints à leur rapport, en rad/s ou en blocs/s
 * @param positionError l'écart de position que la correction de dérive ramène, en radians ou en blocs
 */
public record CouplingState(
        int handleIndex, int handleGeneration, int index, int flags, float ratio, float velocityError, float positionError) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 24;

    /** Taille de l'en-tête de la section : le nombre de couplages et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Drapeau : le couplage est rompu, l'un de ses joints l'est ou a disparu ({@code coupling_state_flags::BROKEN}). */
    public static final int BROKEN = 1;

    /** {@return vrai si le couplage est rompu} */
    public boolean broken() {
        return (flags & BROKEN) != 0;
    }

    /**
     * Décode la section des couplages qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, en-tête compris,
     * donne une liste vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les états, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<CouplingState> decodeSection(ByteBuffer buffer, int base) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * BYTES > buffer.capacity()) {
            return List.of();
        }
        List<CouplingState> states = new ArrayList<>((int) count);
        for (int i = 0; i < count; i++) {
            int at = (int) records + i * BYTES;
            states.add(new CouplingState(buffer.getInt(at), buffer.getInt(at + 4),
                    Short.toUnsignedInt(buffer.getShort(at + 8)), Short.toUnsignedInt(buffer.getShort(at + 10)),
                    buffer.getFloat(at + 12), buffer.getFloat(at + 16), buffer.getFloat(at + 20)));
        }
        return states;
    }
}
