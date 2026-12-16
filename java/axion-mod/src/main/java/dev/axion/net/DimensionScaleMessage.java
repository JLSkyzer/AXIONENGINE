package dev.axion.net;

import dev.axion.api.physics.DistanceScale;
import java.util.regex.Pattern;

/**
 * {@code S2C_DimensionScale} (ADR-207 D5, protocole 26) : l'échelle des distances de la dimension où est le joueur, telle
 * qu'elle est maintenant. Le monde prédit du client l'applique comme le serveur, sans quoi un véhicule prédit ne
 * parcourrait pas les mêmes blocs que le sien au serveur. Il part à la première connexion qui a une échelle, à chaque
 * changement de dimension du joueur et à chaque changement de l'échelle ; il remplace, il ne cumule pas.
 *
 * <p>Les flottants partent en simple précision, celle du natif : le client règle son monde prédit de la valeur même que
 * le serveur a réglée.
 *
 * @param dimension la dimension, {@code <ns>:<chemin>}
 * @param scale son réglage ; {@link DistanceScale#NONE} : le client n'applique rien
 */
public record DimensionScaleMessage(String dimension, DistanceScale scale) {

    /** Octets d'un identifiant de dimension, au plus. */
    public static final int MAX_DIMENSION_BYTES = 256;

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    /** Refuse un identifiant de dimension invalide ou trop long. */
    public DimensionScaleMessage {
        if (dimension.length() > MAX_DIMENSION_BYTES || !ID.matcher(dimension).matches()) {
            throw new IllegalArgumentException("dimension « " + dimension + " »");
        }
        java.util.Objects.requireNonNull(scale, "scale");
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        return new WireWriter()
                .u8(MessageKinds.DIMENSION_SCALE)
                .utf8(dimension)
                .f32((float) scale.scale())
                .u8(scale.axes() == DistanceScale.Axes.ALL ? 1 : 0)
                .f32((float) scale.near())
                .f32((float) scale.far())
                .toByteArray();
    }

    /**
     * Lit un message (R-1650) : le genre, une dimension valide, une échelle de 1 à {@value DistanceScale#MAX_SCALE} dont
     * la bande de fondu est {@code 0 ≤ near < far}, des axes connus, rien après.
     *
     * @param message le message, genre compris
     * @return la dimension et son réglage
     * @throws MalformedPacketException s'il est mal formé
     */
    public static DimensionScaleMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.DIMENSION_SCALE);
        String dimension = reader.utf8(MAX_DIMENSION_BYTES);
        float scale = reader.f32();
        int axes = reader.u8();
        float near = reader.f32();
        float far = reader.f32();
        reader.expectEnd();
        if (axes > 1) {
            throw new MalformedPacketException("axes d'échelle des distances " + axes + ", 0 ou 1 attendu");
        }
        try {
            return new DimensionScaleMessage(dimension,
                    new DistanceScale(scale, axes == 1 ? DistanceScale.Axes.ALL : DistanceScale.Axes.HORIZONTAL, near,
                            far));
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException(refused.getMessage());
        }
    }
}
