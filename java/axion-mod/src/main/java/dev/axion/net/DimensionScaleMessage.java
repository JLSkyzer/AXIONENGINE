package dev.axion.net;

import dev.axion.api.physics.DimensionEnvironment;
import dev.axion.api.physics.DistanceScale;
import dev.axion.physics.EnvironmentTable;
import java.util.regex.Pattern;

/**
 * {@code S2C_DimensionScale} (ADR-207 D5, protocole 26) : l'échelle des distances de la dimension où est le joueur, telle
 * qu'elle est maintenant. Le monde prédit du client l'applique comme le serveur, sans quoi un véhicule prédit ne
 * parcourrait pas les mêmes blocs que le sien au serveur. Il part à la première connexion qui a une échelle, à chaque
 * changement de dimension du joueur et à chaque changement de l'échelle ; il remplace, il ne cumule pas.
 *
 * <p>Depuis {@code AXION-29} (ADR-214 D1), il porte aussi l'environnement résolu de la dimension — gravité, vent, air
 * — que le monde prédit reçoit avant son premier pas, comme l'échelle. Sans message, le client applique la gravité du
 * handshake, sans vent, dans l'air standard : ce que le serveur fait d'une dimension que personne ne règle.
 *
 * <p>Depuis {@code AXION-34} (ADR-212 D7), il porte aussi le terrain de la dimension : une dimension déclarée sans terrain
 * a ses sections non chargées vides, au monde prédit comme au serveur (cas 2 de D6).
 *
 * <p>Les flottants partent en simple précision, celle du natif : le client règle son monde prédit de la valeur même que
 * le serveur a réglée.
 *
 * @param dimension la dimension, {@code <ns>:<chemin>}
 * @param scale son réglage ; {@link DistanceScale#NONE} : le client n'applique rien
 * @param environment son environnement résolu
 * @param terrain ce qu'elle a de terrain (ADR-212 D6)
 */
public record DimensionScaleMessage(String dimension, DistanceScale scale, EnvironmentTable.Resolved environment,
        dev.axion.api.physics.DimensionTerrain.Terrain terrain) {

    /** Octets d'un identifiant de dimension, au plus. */
    public static final int MAX_DIMENSION_BYTES = 256;

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    /** Refuse un identifiant de dimension invalide ou trop long. */
    public DimensionScaleMessage {
        if (dimension.length() > MAX_DIMENSION_BYTES || !ID.matcher(dimension).matches()) {
            throw new IllegalArgumentException("dimension « " + dimension + " »");
        }
        java.util.Objects.requireNonNull(scale, "scale");
        java.util.Objects.requireNonNull(environment, "environment");
        java.util.Objects.requireNonNull(terrain, "terrain");
    }

    /**
     * Un message d'une dimension qui a du terrain.
     *
     * @param dimension la dimension
     * @param scale son réglage
     * @param environment son environnement résolu
     */
    public DimensionScaleMessage(String dimension, DistanceScale scale, EnvironmentTable.Resolved environment) {
        this(dimension, scale, environment, dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL);
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter()
                .u8(MessageKinds.DIMENSION_SCALE)
                .utf8(dimension)
                .f32((float) scale.scale())
                .u8(scale.axes() == DistanceScale.Axes.ALL ? 1 : 0)
                .f32((float) scale.near())
                .f32((float) scale.far());
        vector(writer, environment.gravity());
        vector(writer, environment.wind());
        DimensionEnvironment.Air air = environment.air();
        writer.u8(air == null ? 0 : 1);
        if (air != null) {
            writer.f32((float) air.density()).f32((float) air.referenceY()).f32((float) air.scaleHeight())
                    .f32((float) air.temperature());
        }
        // ADR-214 D2 (AXION-32) : les rafales.
        DimensionEnvironment.Gusts gusts = environment.gusts();
        writer.u8(gusts == null ? 0 : 1);
        if (gusts != null) {
            writer.f32((float) gusts.amplitude()).f32((float) gusts.length()).f32((float) gusts.period())
                    .f32((float) gusts.vertical()).i32(gusts.seed());
        }
        // ADR-212 D7 (AXION-34) : le terrain.
        writer.u8(terrain == dev.axion.api.physics.DimensionTerrain.Terrain.NONE ? 1 : 0);
        return writer.toByteArray();
    }

    private static void vector(WireWriter writer, DimensionEnvironment.Vector vector) {
        writer.f32((float) vector.x()).f32((float) vector.y()).f32((float) vector.z());
    }

    private static DimensionEnvironment.Vector vector(WireReader reader) throws MalformedPacketException {
        return new DimensionEnvironment.Vector(reader.f32(), reader.f32(), reader.f32());
    }

    /**
     * Lit un message (R-1650) : le genre, une dimension valide, une échelle de 1 à {@value DistanceScale#MAX_SCALE} dont
     * la bande de fondu est {@code 0 ≤ near < far}, des axes connus, un environnement dans ses bornes (ADR-214 D1), un
     * terrain connu (ADR-212 D7), rien après.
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
        if (axes > 1) {
            throw new MalformedPacketException("axes d'échelle des distances " + axes + ", 0 ou 1 attendu");
        }
        try {
            DimensionEnvironment.Vector gravity = vector(reader);
            DimensionEnvironment.Vector wind = vector(reader);
            int hasAir = reader.u8();
            if (hasAir > 1) {
                throw new MalformedPacketException("drapeau d'air " + hasAir + ", 0 ou 1 attendu");
            }
            DimensionEnvironment.Air air = hasAir == 0 ? null
                    : new DimensionEnvironment.Air(reader.f32(), reader.f32(), reader.f32(), reader.f32());
            int hasGusts = reader.u8();
            if (hasGusts > 1) {
                throw new MalformedPacketException("drapeau de rafales " + hasGusts + ", 0 ou 1 attendu");
            }
            DimensionEnvironment.Gusts gusts = hasGusts == 0 ? null
                    : new DimensionEnvironment.Gusts(reader.f32(), reader.f32(), reader.f32(), reader.f32(), reader.i32());
            int terrain = reader.u8();
            if (terrain > 1) {
                throw new MalformedPacketException("terrain " + terrain + ", 0 ou 1 attendu");
            }
            reader.expectEnd();
            // Les bornes de l'API : une gravité ou un vent au-delà sont refusés comme au serveur.
            DimensionEnvironment bounded = new DimensionEnvironment(gravity, wind, air, gusts);
            return new DimensionScaleMessage(dimension,
                    new DistanceScale(scale, axes == 1 ? DistanceScale.Axes.ALL : DistanceScale.Axes.HORIZONTAL, near,
                            far), new EnvironmentTable.Resolved(bounded.gravity(), bounded.wind(), bounded.air(),
                            bounded.gusts()), terrain == 1 ? dev.axion.api.physics.DimensionTerrain.Terrain.NONE : dev.axion.api.physics.DimensionTerrain.Terrain.NORMAL);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException(refused.getMessage());
        }
    }
}
