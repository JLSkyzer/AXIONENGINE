package dev.axion.net;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code S2C_Impacts} (21.6, ADR-240 D3) : les impacts arrondis qu'un tick a appliqués, que le client rejoue. Un bloc par
 * engin et par région, écrit par le natif et jamais ouvert ici (R-1675).
 *
 * <pre>
 * genre u8 = 15 | numéro d'envoi varuint | n varuint | n x (entité varuint, impacts varuint, longueur varuint, bloc)
 * </pre>
 *
 * @param sequence le numéro d'envoi des messages de déformation vers ce joueur, à partir de 1 (D6)
 * @param blocks les blocs, dans l'ordre où ils se rejouent
 */
public record ImpactsMessage(int sequence, List<Block> blocks) {

    /** Blocs d'un message, au plus. */
    static final int MAX_BLOCKS = 4096;

    /** Impacts d'un bloc, au plus : ce que le natif en met et ce qu'il accepte. */
    static final int MAX_BLOCK_IMPACTS = 64;

    /** Octets d'un bloc, au plus : 64 impacts de 44 octets et leur nombre, avec de la marge. */
    static final int MAX_BLOCK_BYTES = 4096;

    /**
     * Les impacts d'une région d'un engin.
     *
     * @param handle identifiant réseau de l'assembly
     * @param impacts leur nombre
     * @param bytes le bloc du natif
     */
    public record Block(int handle, int impacts, byte[] bytes) {}

    /** Copie la liste. */
    public ImpactsMessage {
        blocks = List.copyOf(blocks);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        int size = 16;
        for (Block block : blocks) {
            size += 12 + block.bytes().length;
        }
        WireWriter writer = new WireWriter(size).u8(MessageKinds.IMPACTS).varUInt(sequence).varUInt(blocks.size());
        for (Block block : blocks) {
            writer.varUInt(block.handle()).varUInt(block.impacts()).bytes(block.bytes());
        }
        return writer.toByteArray();
    }

    /**
     * @param message message reçu, genre compris
     * @return les impacts lus
     * @throws MalformedPacketException si le message est mal formé (R-1650)
     */
    public static ImpactsMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.IMPACTS);
        int sequence = reader.varUInt();
        int count = reader.varUInt();
        if (count == 0 || count > MAX_BLOCKS) {
            throw new MalformedPacketException(count + " blocs d'impacts, de 1 à " + MAX_BLOCKS);
        }
        List<Block> blocks = new ArrayList<>(Math.min(count, 64));
        for (int i = 0; i < count; i++) {
            int handle = reader.varUInt();
            int impacts = reader.varUInt();
            byte[] bytes = reader.bytes(MAX_BLOCK_BYTES);
            if (impacts == 0 || impacts > MAX_BLOCK_IMPACTS || bytes.length == 0) {
                throw new MalformedPacketException("bloc de " + impacts + " impact(s) et " + bytes.length + " octet(s)");
            }
            blocks.add(new Block(handle, impacts, bytes));
        }
        reader.expectEnd();
        return new ImpactsMessage(sequence, blocks);
    }
}
