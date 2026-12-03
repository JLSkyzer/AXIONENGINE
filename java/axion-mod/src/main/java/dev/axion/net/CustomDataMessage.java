package dev.axion.net;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * {@code S2C_CustomData} (ADR-190 D3, protocole 22) : les données qu'un mod fait envoyer aux clients qui suivent une
 * assembly, telles qu'elles sont maintenant. Chaque entrée nomme l'entité par son identifiant réseau, l'espace de noms
 * du mod, et porte ses octets, ou dit qu'il n'y en a plus. Un message remplace, il ne cumule pas. Il part après le
 * snapshot du même tick.
 *
 * @param entries les entrées, dans l'ordre ; copie
 */
public record CustomDataMessage(List<Entry> entries) {

    /** Entrées d'un message, au plus. */
    public static final int MAX_ENTRIES = 256;

    /** Octets d'une valeur, au plus : la borne haute de {@code net.max_synced_custom_bytes}. */
    public static final int MAX_VALUE_BYTES = 32768;

    /** Octets d'un espace de noms, au plus. */
    public static final int MAX_NAMESPACE_BYTES = 64;

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]+");

    /**
     * Les données d'un espace de noms d'une assembly.
     *
     * @param entity l'identifiant réseau de l'assembly
     * @param namespace l'espace de noms du mod
     * @param data les octets, vides compris, ou {@code null} : l'assembly n'en a plus ; le tableau n'est pas copié
     */
    public record Entry(int entity, String namespace, byte[] data) {

        /** Refuse un identifiant négatif, un espace de noms invalide ou trop long, une valeur trop grosse. */
        public Entry {
            if (entity < 0 || namespace.length() > MAX_NAMESPACE_BYTES || !NAMESPACE.matcher(namespace).matches()) {
                throw new IllegalArgumentException("données « " + namespace + " » de l'entité " + entity);
            }
            if (data != null && data.length > MAX_VALUE_BYTES) {
                throw new IllegalArgumentException(data.length + " octets de données, " + MAX_VALUE_BYTES + " au plus");
            }
        }
    }

    /** Copie la liste, et en refuse une vide ou trop longue. */
    public CustomDataMessage {
        if (entries.isEmpty() || entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException(entries.size() + " entrées dans un message de données");
        }
        entries = List.copyOf(entries);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter().u8(MessageKinds.CUSTOM_DATA).varUInt(entries.size());
        for (Entry entry : entries) {
            writer.varUInt(entry.entity()).utf8(entry.namespace()).bool(entry.data() != null);
            if (entry.data() != null) {
                writer.bytes(entry.data());
            }
        }
        return writer.toByteArray();
    }

    /**
     * Lit un message (R-1650) : le genre, de 1 à {@link #MAX_ENTRIES} entrées, des espaces de noms valides, des valeurs
     * bornées, rien après.
     *
     * @param message le message, genre compris
     * @return les entrées
     * @throws MalformedPacketException s'il est mal formé
     */
    public static CustomDataMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.CUSTOM_DATA);
        int count = reader.varUInt();
        if (count == 0 || count > MAX_ENTRIES) {
            throw new MalformedPacketException(count + " entrées dans un message de données, de 1 à " + MAX_ENTRIES);
        }
        List<Entry> entries = new ArrayList<>(count);
        try {
            for (int i = 0; i < count; i++) {
                int entity = reader.varUInt();
                String namespace = reader.utf8(MAX_NAMESPACE_BYTES);
                byte[] data = reader.bool() ? reader.bytes(MAX_VALUE_BYTES) : null;
                entries.add(new Entry(entity, namespace, data));
            }
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException(refused.getMessage());
        }
        reader.expectEnd();
        return new CustomDataMessage(entries);
    }
}
