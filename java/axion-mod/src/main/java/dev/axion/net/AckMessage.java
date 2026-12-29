package dev.axion.net;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code C2S_Ack} (21.4, ADR-150 D1) : le dernier snapshot que le client a reçu, et les entités dont il
 * redemande une entrée complète — un delta dont il ne tenait pas la base.
 *
 * <pre>
 * genre u8 = 6 | dernière séquence varuint | n varuint | n handles varuint
 *   | numéro du dernier message de déformation varuint | m varuint
 *   | m x (entité varuint, renvoi u8, longueur varuint, empreintes)
 * </pre>
 *
 * <p>Minecraft passe par TCP : recevoir un snapshot, c'est avoir reçu tous ceux qui l'ont précédé. Les empreintes du champ
 * de déformation (R-1677, ADR-240 D6) partent dans un acquittement à part, toutes les {@code net.digest_interval_ticks} ;
 * celui d'un snapshot n'en porte aucune.
 *
 * @param lastSequence séquence du dernier snapshot reçu, {@code 0} si aucun
 * @param needFull handles des entités à renvoyer en entier
 * @param digests ce que le client dit de ses champs de déformation
 */
public record AckMessage(int lastSequence, List<Integer> needFull, Digests digests) {

    /** Engins d'un acquittement, au plus. */
    static final int MAX_ENGINES = 64;

    /** Octets d'empreintes d'un engin, au plus : {@link DeformDigests#MAX_REGIONS} régions de 18 octets, et leur nombre. */
    static final int MAX_DIGEST_BYTES = 2 + 18 * DeformDigests.MAX_REGIONS;

    /**
     * Les empreintes d'un engin.
     *
     * @param handle identifiant réseau de l'assembly
     * @param resend le client demande son champ en entier : il n'a pas pu appliquer ce qu'il a reçu (R-1693)
     * @param digests ses empreintes ({@link DeformDigests}) ; vide sans région déformée
     */
    public record EngineDigests(int handle, boolean resend, byte[] digests) {}

    /**
     * Les empreintes d'un acquittement.
     *
     * @param sequence le numéro du dernier message de déformation que le client a appliqué
     * @param engines un par engin
     */
    public record Digests(int sequence, List<EngineDigests> engines) {

        /** Aucune empreinte. */
        public static final Digests NONE = new Digests(0, List.of());

        /** Copie la liste. */
        public Digests {
            engines = List.copyOf(engines);
        }
    }

    /**
     * L'acquittement d'un snapshot, sans empreinte.
     *
     * @param lastSequence séquence du dernier snapshot reçu
     * @param needFull handles des entités à renvoyer en entier
     */
    public AckMessage(int lastSequence, List<Integer> needFull) {
        this(lastSequence, needFull, Digests.NONE);
    }

    /** Nombre maximal d'entités redemandées par acquittement (R-1691). */
    static final int MAX_FULL_REQUESTS = 64;

    /** Copie la liste. */
    public AckMessage {
        needFull = List.copyOf(needFull);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter(8 + 5 * needFull.size())
                .u8(MessageKinds.ACK)
                .varUInt(lastSequence)
                .varUInt(needFull.size());
        needFull.forEach(writer::varUInt);
        writer.varUInt(digests.sequence()).varUInt(digests.engines().size());
        for (EngineDigests engine : digests.engines()) {
            writer.varUInt(engine.handle()).bool(engine.resend()).bytes(engine.digests());
        }
        return writer.toByteArray();
    }

    /**
     * @param message message reçu, genre compris
     * @return l'acquittement lu
     * @throws MalformedPacketException si le message est mal formé ou redemande trop d'entités
     */
    public static AckMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.ACK);
        int last = reader.varUInt();
        int count = reader.varUInt();
        if (count > MAX_FULL_REQUESTS) {
            throw new MalformedPacketException(count + " entités redemandées, au-delà de " + MAX_FULL_REQUESTS);
        }
        List<Integer> handles = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            handles.add(reader.varUInt());
        }
        int sequence = reader.varUInt();
        int engines = reader.varUInt();
        if (engines > MAX_ENGINES) {
            throw new MalformedPacketException("empreintes de " + engines + " engins, au-delà de " + MAX_ENGINES);
        }
        List<EngineDigests> read = new ArrayList<>(engines);
        for (int index = 0; index < engines; index++) {
            int handle = reader.varUInt();
            boolean resend = reader.bool();
            byte[] digests = reader.bytes(MAX_DIGEST_BYTES);
            DeformDigests.read(digests);
            read.add(new EngineDigests(handle, resend, digests));
        }
        reader.expectEnd();
        return new AckMessage(last, handles, new Digests(sequence, read));
    }
}
