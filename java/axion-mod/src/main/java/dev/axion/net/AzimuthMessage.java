package dev.axion.net;

import dev.axion.seat.StandingAzimuth;

/**
 * {@code C2S_Azimuth} (ADR-209, tranche 7, protocole 38) : l'azimut du corps d'un occupant debout dans le repère de son
 * siège, que lui seul connaît à l'image où il se voit. Envoyé à la fin d'un tick où il a changé d'un pas, et une fois par
 * seconde sinon ; le serveur vérifie que le joueur occupe ce siège, et le répète aux autres dans les snapshots
 * ({@link AssemblyState.Azimuths}). Il ne sert qu'au dessin.
 *
 * <pre>
 * genre u8 | identifiant réseau de l'assembly varuint | siège u8 | azimut u8 au 360/256 de degré
 * </pre>
 *
 * @param entity identifiant réseau de l'assembly
 * @param azimuth le siège et l'azimut
 */
public record AzimuthMessage(int entity, AssemblyState.SeatAzimuth azimuth) {

    /**
     * Quantifie l'azimut d'un occupant.
     *
     * @param entity identifiant réseau de l'assembly
     * @param seat rang du siège
     * @param degrees l'azimut, en degrés
     * @return le message
     */
    public static AzimuthMessage of(int entity, int seat, float degrees) {
        return new AzimuthMessage(entity, new AssemblyState.SeatAzimuth(seat, StandingAzimuth.steps(degrees)));
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        return new WireWriter(8).u8(MessageKinds.AZIMUTH).varUInt(entity).u8(azimuth.seat()).u8(azimuth.steps())
                .toByteArray();
    }

    /**
     * @param message message reçu, genre compris
     * @return l'azimut lu
     * @throws MalformedPacketException si le message est mal formé (R-1650)
     */
    public static AzimuthMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.AZIMUTH);
        AzimuthMessage read = new AzimuthMessage(reader.varUInt(),
                new AssemblyState.SeatAzimuth(reader.u8(), reader.u8()));
        reader.expectEnd();
        return read;
    }
}
