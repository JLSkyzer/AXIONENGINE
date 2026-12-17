package dev.axion.net;

import dev.axion.api.physics.FluidDensitySetting;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * {@code S2C_FluidDensities} (ADR-213 D3, protocole 31) : les densités de fluide que le serveur règle, de ses trois
 * sources, le résultat seul. Le monde prédit du client porte les corps de ces densités ; un type de fluide absent garde
 * celle que son type déclare, la même des deux côtés. Il part à la connexion d'un joueur dès qu'une densité est réglée,
 * puis à chaque changement ; il remplace, il ne cumule pas.
 *
 * <p>Les densités partent en simple précision, celle du natif.
 *
 * @param densities par type de fluide {@code <ns>:<chemin>}, la densité en vigueur, en kg/m³
 */
public record FluidDensitiesMessage(Map<String, Float> densities) {

    /** Octets d'un identifiant de type de fluide, au plus. */
    public static final int MAX_ID_BYTES = 256;

    /** Types de fluide réglés dans un message, au plus. */
    public static final int MAX_ENTRIES = 1024;

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    /** Refuse un identifiant invalide, une densité hors bornes, ou trop d'entrées ; garde les entrées triées. */
    public FluidDensitiesMessage {
        if (densities.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("au plus " + MAX_ENTRIES + " densités de fluide, pas " + densities.size());
        }
        TreeMap<String, Float> sorted = new TreeMap<>();
        densities.forEach((id, density) -> {
            if (id.length() > MAX_ID_BYTES || !ID.matcher(id).matches()) {
                throw new IllegalArgumentException("type de fluide « " + id + " »");
            }
            sorted.put(id, (float) FluidDensitySetting.check(density));
        });
        densities = Collections.unmodifiableMap(sorted);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter().u8(MessageKinds.FLUID_DENSITIES).u16(densities.size());
        densities.forEach((id, density) -> writer.utf8(id).f32(density));
        return writer.toByteArray();
    }

    /**
     * Lit un message (R-1650) : le genre, au plus {@value #MAX_ENTRIES} entrées aux identifiants valides et sans doublon,
     * des densités finies dans les bornes de {@link FluidDensitySetting#check}, rien après.
     *
     * @param message le message, genre compris
     * @return les densités
     * @throws MalformedPacketException s'il est mal formé
     */
    public static FluidDensitiesMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.FLUID_DENSITIES);
        int count = reader.u16();
        if (count > MAX_ENTRIES) {
            throw new MalformedPacketException(count + " densités de fluide, au plus " + MAX_ENTRIES);
        }
        TreeMap<String, Float> densities = new TreeMap<>();
        for (int i = 0; i < count; i++) {
            String id = reader.utf8(MAX_ID_BYTES);
            float density = reader.f32();
            if (densities.put(id, density) != null) {
                throw new MalformedPacketException("type de fluide « " + id + " » en double");
            }
        }
        reader.expectEnd();
        try {
            return new FluidDensitiesMessage(densities);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException(refused.getMessage());
        }
    }
}
