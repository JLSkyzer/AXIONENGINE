package dev.axion.net;

/**
 * {@code S2C_DeformSnapshot} (21.6, ADR-240 D4) : le champ d'un engin, entier ou de quelques régions, tel que le natif du
 * serveur l'écrit (22.3). Le client l'applique sans rejeu (R-1721).
 *
 * <pre>
 * genre u8 = 16 | numéro d'envoi varuint | entité varuint | instantané jusqu'à la fin
 * </pre>
 *
 * @param sequence le numéro d'envoi des messages de déformation vers ce joueur (D6)
 * @param handle identifiant réseau de l'assembly
 * @param blob l'instantané, voir {@link DeformBlob}
 */
public record DeformSnapshotMessage(int sequence, int handle, byte[] blob) {

    /** {@return le message, genre compris} */
    public byte[] encode() {
        return new WireWriter(16 + blob.length).u8(MessageKinds.DEFORM_SNAPSHOT).varUInt(sequence).varUInt(handle)
                .raw(blob).toByteArray();
    }

    /** {@return vrai s'il couvre l'engin entier} */
    public boolean whole() {
        return DeformBlob.whole(blob);
    }

    /**
     * @param message message reçu, genre compris
     * @return l'instantané lu ; ses trames ne sont pas ouvertes
     * @throws MalformedPacketException si le message est mal formé (R-1650)
     */
    public static DeformSnapshotMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.DEFORM_SNAPSHOT);
        int sequence = reader.varUInt();
        int handle = reader.varUInt();
        byte[] blob = reader.rest();
        DeformBlob.regions(blob);
        return new DeformSnapshotMessage(sequence, handle, blob);
    }
}
