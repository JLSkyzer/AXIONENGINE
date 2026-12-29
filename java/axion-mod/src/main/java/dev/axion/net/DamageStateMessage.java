package dev.axion.net;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code S2C_DamageState} (21.4, ADR-240 D9) : l'étape et la santé des parts qui ont changé, calculées par le serveur. Le
 * client ne les calcule jamais (T-827).
 *
 * <pre>
 * genre u8 = 19 | n varuint | n x (entité varuint, k varuint, k x (part varuint, étape u8, santé u8 au 1/255))
 * </pre>
 *
 * @param entries les engins, un par entrée
 */
public record DamageStateMessage(List<Entry> entries) {

    /** Parts d'un message, toutes entrées comprises, au plus. */
    static final int MAX_PARTS = 4096;

    /** L'étape la plus haute : détachée. */
    static final int MAX_STAGE = 5;

    /** La santé d'une part intacte. */
    public static final int FULL_HEALTH = 255;

    /**
     * Une part.
     *
     * @param rank son rang dans la definition
     * @param stage son étape, de 0 (intacte) à 5 (détachée)
     * @param health sa santé, de 0 à {@link #FULL_HEALTH}
     */
    public record Part(int rank, int stage, int health) {}

    /**
     * Les parts changées d'un engin.
     *
     * @param handle identifiant réseau de l'assembly
     * @param parts ses parts
     */
    public record Entry(int handle, List<Part> parts) {

        /** Copie la liste. */
        public Entry {
            parts = List.copyOf(parts);
        }
    }

    /** Copie la liste. */
    public DamageStateMessage {
        entries = List.copyOf(entries);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter(16 + 32 * entries.size()).u8(MessageKinds.DAMAGE_STATE).varUInt(entries.size());
        for (Entry entry : entries) {
            writer.varUInt(entry.handle()).varUInt(entry.parts().size());
            for (Part part : entry.parts()) {
                writer.varUInt(part.rank()).u8(part.stage()).u8(part.health());
            }
        }
        return writer.toByteArray();
    }

    /**
     * @param message message reçu, genre compris
     * @return les parts lues
     * @throws MalformedPacketException si le message est mal formé (R-1650)
     */
    public static DamageStateMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.DAMAGE_STATE);
        int count = reader.varUInt();
        if (count == 0 || count > MAX_PARTS) {
            throw new MalformedPacketException(count + " engins dans un état de dommage, de 1 à " + MAX_PARTS);
        }
        List<Entry> entries = new ArrayList<>(Math.min(count, 64));
        int total = 0;
        for (int i = 0; i < count; i++) {
            int handle = reader.varUInt();
            int parts = reader.varUInt();
            total += parts;
            if (parts == 0 || parts > MAX_PARTS || total > MAX_PARTS) {
                throw new MalformedPacketException("état de dommage de " + parts + " part(s)");
            }
            List<Part> read = new ArrayList<>(Math.min(parts, 64));
            for (int k = 0; k < parts; k++) {
                int rank = reader.varUInt();
                int stage = reader.u8();
                int health = reader.u8();
                if (stage > MAX_STAGE || rank >= MAX_PARTS) {
                    throw new MalformedPacketException("part " + rank + " à l'étape " + stage);
                }
                read.add(new Part(rank, stage, health));
            }
            entries.add(new Entry(handle, read));
        }
        reader.expectEnd();
        return new DamageStateMessage(entries);
    }
}
