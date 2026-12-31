package dev.axion.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Le pont du champ de déformation, du natif au rendu (ADR-246, C-68) : une fois par tick du client, le natif rejoue ce qu'il a
 * reçu et dépose les pages à montrer dans {@code DEFORM_OUT} ; ce pont les lit, les copie, rend le tampon et les confie au
 * rendu. Rien d'autre ne lit {@code DEFORM_OUT} : la collecte de la simulation ne le remplit pas.
 *
 * <p>Logique pure : le natif et le rendu sont deux petites interfaces. Un client distant s'en sert
 * aussi, avec les impacts que le serveur lui envoie (ADR-240).
 */
public final class DeformFeed {

    /** Ce que le pont demande au natif. */
    public interface Native {

        /**
         * Rejoue, sans impact reçu, et dépose les pages dans {@code DEFORM_OUT}.
         *
         * @param pages reçoit le nombre de pages
         * @return {@code 0} ou un code d'erreur négatif
         */
        int replay(long[] pages);

        /** {@return la vue de {@code DEFORM_OUT}, petit-boutiste, ou {@code null} si l'acquisition échoue} */
        ByteBuffer acquire();

        /**
         * Rend le tampon.
         *
         * @param generation sa génération, telle que lue dans son en-tête
         */
        void release(int generation);
    }

    /** Ce que le pont confie au rendu : {@code DeformClient.feed}. */
    @FunctionalInterface
    public interface Sink {

        /**
         * @param bytes les pages, l'une derrière l'autre
         * @param offset la première
         * @param length leurs octets
         * @return vrai si elles se sont lues jusqu'au bout
         */
        boolean feed(byte[] bytes, int offset, int length);
    }

    /** Taille de l'en-tête d'un tampon de transfert, en octets. */
    private static final int HEADER_BYTES = 32;

    private static final int GENERATION_OFFSET = 8;
    private static final int SCHEMA_OFFSET = 12;
    private static final int PAYLOAD_LEN_OFFSET = 16;

    private final Native natives;
    private final Sink sink;
    private final int schema;
    private final long[] pages = new long[1];

    private long fed;
    private long refused;
    private long failed;
    private int lastCode;

    /**
     * @param natives le natif
     * @param sink le rendu
     * @param schema le schéma de {@code DEFORM_OUT} que ce rendu lit : un autre est refusé, sans être lu
     */
    public DeformFeed(Native natives, Sink sink, int schema) {
        this.natives = natives;
        this.sink = sink;
        this.schema = schema;
    }

    /**
     * Un tick : rejoue, lit les pages que le natif a déposées, les confie au rendu.
     *
     * @return le nombre de pages confiées ; zéro quand le natif n'en a pas, ou que ce qu'il a déposé est refusé
     */
    public int pump() {
        pages[0] = 0;
        int code = natives.replay(pages);
        lastCode = code;
        if (pages[0] <= 0) {
            if (code < 0) {
                failed++;
            }
            return 0;
        }
        // Un impact refusé (code négatif) laisse les autres servir : les pages sont là quand même.
        ByteBuffer out = natives.acquire();
        if (out == null) {
            failed++;
            return 0;
        }
        out = out.order(ByteOrder.LITTLE_ENDIAN);
        int generation = out.getInt(GENERATION_OFFSET);
        try {
            long length = out.getLong(PAYLOAD_LEN_OFFSET);
            if (out.getInt(SCHEMA_OFFSET) != schema) {
                refused++;
                return 0;
            }
            // Des pages annoncées et une charge vide se contredisent : comptées comme confiées, elles se perdaient sans bruit.
            if (length <= 0 || length > out.capacity() - HEADER_BYTES) {
                failed++;
                return 0;
            }
            byte[] payload = new byte[(int) length];
            out.get(HEADER_BYTES, payload);
            if (!sink.feed(payload, 0, payload.length)) {
                refused++;
                return 0;
            }
            int count = (int) pages[0];
            fed += count;
            return count;
        } finally {
            natives.release(generation);
        }
    }

    /** {@return les pages confiées au rendu depuis l'ouverture} */
    public long fed() {
        return fed;
    }

    /** {@return les dépôts que le pont n'a pas confiés : schéma inconnu, ou pages que le rendu a refusées} */
    public long refused() {
        return refused;
    }

    /** {@return le code du dernier appel au natif, négatif s'il l'a refusé} */
    public int lastCode() {
        return lastCode;
    }

    /** {@return les appels que le natif a refusés, et les tampons illisibles} */
    public long failed() {
        return failed;
    }
}
