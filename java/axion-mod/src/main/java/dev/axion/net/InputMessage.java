package dev.axion.net;

import dev.axion.seat.Gaze;
import dev.axion.seat.VehicleInput;

/**
 * {@code C2S_Input} (21.4, ADR-158 D4) : les entrées d'un joueur assis, une fois par tick client.
 *
 * <pre>
 * genre u8 = 7 | séquence u32 | entité varuint | siège u8
 *   | throttle, brake, steer, clutch, handbrake, pitch, roll, yaw f32 | gear i8 | commandes u16
 *   | lacet, tangage du regard i16 | souris à droite, en haut i16 | cadence u8
 * </pre>
 *
 * <p>Tangage, roulis, lacet et le mot des seize commandes génériques depuis {@code AXION-27} (ADR-208 D3) ; le contact
 * et les moteurs que {@code flags} porte au-dessus ne passent jamais le réseau.
 *
 * <p>Le regard de l'occupant et le mouvement de sa souris, quantifiés ({@link Gaze}), depuis {@code AXION-28}
 * (ADR-208 D4).
 *
 * <p>L'octet de cadence (ADR-168 D3, révisé le 2026-11-14) : {@link #PACED}, le client règle la profondeur de la file
 * de son siège au serveur ; aucun autre bit n'est défini.
 *
 * <p>La séquence croît par connexion : la prédiction des véhicules s'y appuiera (C-33). Rien de ce message
 * n'est cru : {@link PlayerSync} écarte une séquence qui ne croît pas, le serveur vérifie que le joueur occupe
 * ce siège, et borne les valeurs (R-1110, INV-02).
 *
 * @param sequence séquence, non signée
 * @param entity identifiant réseau de l'assembly
 * @param seat rang du siège dans la definition
 * @param input les entrées, telles que le client les a envoyées
 * @param paced vrai si le client règle la profondeur de la file de son siège (ADR-168 D3)
 */
public record InputMessage(int sequence, int entity, int seat, VehicleInput input, boolean paced) {

    /** Bit de l'octet de cadence : le client règle la file de son siège. */
    public static final int PACED = 1;

    /**
     * Une entrée d'un client qui ne règle pas la file.
     *
     * @param sequence séquence, non signée
     * @param entity identifiant réseau de l'assembly
     * @param seat rang du siège
     * @param input les entrées
     */
    public InputMessage(int sequence, int entity, int seat, VehicleInput input) {
        this(sequence, entity, seat, input, false);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        return new WireWriter(52)
                .u8(MessageKinds.INPUT)
                .i32(sequence)
                .varUInt(entity)
                .u8(seat)
                .f32(input.throttle())
                .f32(input.brake())
                .f32(input.steer())
                .f32(input.clutch())
                .f32(input.handbrake())
                .f32(input.pitch())
                .f32(input.roll())
                .f32(input.yaw())
                .u8(input.gear() & 0xFF)
                .u16(input.flags() & VehicleInput.COMMANDS)
                .i16(input.gaze().lookYaw())
                .i16(input.gaze().lookPitch())
                .i16(input.gaze().mouseX())
                .i16(input.gaze().mouseY())
                .u8(paced ? PACED : 0)
                .toByteArray();
    }

    /**
     * @param message message reçu, genre compris
     * @return le message lu ; ses valeurs restent à borner
     * @throws MalformedPacketException si le message est mal formé
     */
    public static InputMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.INPUT);
        int sequence = reader.i32();
        int entity = reader.varUInt();
        int seat = reader.u8();
        float throttle = reader.f32();
        float brake = reader.f32();
        float steer = reader.f32();
        float clutch = reader.f32();
        float handbrake = reader.f32();
        float pitch = reader.f32();
        float roll = reader.f32();
        float yaw = reader.f32();
        VehicleInput input = new VehicleInput(throttle, brake, steer, clutch, handbrake, (byte) reader.u8(),
                reader.u16(), pitch, roll, yaw, new Gaze(reader.i16(), reader.i16(), reader.i16(), reader.i16()));
        int cadence = reader.u8();
        if ((cadence & ~PACED) != 0) {
            throw new MalformedPacketException("entrées : octet de cadence inconnu " + cadence);
        }
        reader.expectEnd();
        return new InputMessage(sequence, entity, seat, input, (cadence & PACED) != 0);
    }
}
