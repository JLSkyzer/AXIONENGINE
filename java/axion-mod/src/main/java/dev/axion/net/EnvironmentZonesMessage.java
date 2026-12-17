package dev.axion.net;

import dev.axion.api.physics.DimensionEnvironment.Gusts;
import dev.axion.api.physics.DimensionEnvironment.Vector;
import dev.axion.api.physics.EnvironmentZone;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * {@code S2C_EnvironmentZones} (ADR-214 D3, protocole 32) : les zones d'environnement de la dimension où est le joueur,
 * telles qu'elles sont maintenant, dans l'ordre où elles s'appliquent. Le monde prédit du client les applique comme le
 * serveur, même sans le mod qui les déclare (CAP-40). Il part au changement de dimension du joueur et à chaque
 * changement des zones ; il remplace, il ne cumule pas.
 *
 * <p>Toutes les zones de la dimension partent, au plus {@code physics.environment_max_zones} : leur nombre est borné au
 * serveur. Les flottants partent comme le natif les reçoit.
 *
 * @param dimension la dimension, {@code <ns>:<chemin>}
 * @param zones ses zones, dans leur ordre
 */
public record EnvironmentZonesMessage(String dimension, List<EnvironmentZone> zones) {

    /** Le plus de zones qu'un message porte : la borne de la frontière native. */
    public static final int MAX_ZONES = 4096;

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    /** Valide la dimension et copie la liste. */
    public EnvironmentZonesMessage {
        if (dimension.length() > DimensionScaleMessage.MAX_DIMENSION_BYTES || !ID.matcher(dimension).matches()) {
            throw new IllegalArgumentException("dimension « " + dimension + " »");
        }
        zones = List.copyOf(zones);
        if (zones.size() > MAX_ZONES) {
            throw new IllegalArgumentException(zones.size() + " zones, au plus " + MAX_ZONES);
        }
    }

    /** {@return le message, genre compris} */
    public byte[] encode() {
        WireWriter writer = new WireWriter().u8(MessageKinds.ENVIRONMENT_ZONES).utf8(dimension).varUInt(zones.size());
        for (EnvironmentZone zone : zones) {
            writer.utf8(zone.id()).u8(zone.shape().ordinal());
            point(writer, zone.min());
            point(writer, zone.max());
            writer.f32((float) zone.fade()).i32(zone.priority());
            int mask = (zone.wind() != null ? 1 : 0) | (zone.gravity() != null ? 2 : 0)
                    | (zone.airDensity() != null ? 4 : 0) | (zone.airTemperature() != null ? 8 : 0)
                    | (zone.grip() != null ? 16 : 0) | (zone.gusts() != null ? 32 : 0) | (zone.rain() != null ? 64 : 0)
                    | (zone.wet() != null ? 128 : 0);
            writer.u8(mask);
            if (zone.wind() != null) {
                vector(writer, zone.wind().value()).u8(zone.wind().operation().ordinal());
            }
            if (zone.gravity() != null) {
                vector(writer, zone.gravity().value()).u8(zone.gravity().operation().ordinal());
            }
            for (EnvironmentZone.ScalarEffect effect : new EnvironmentZone.ScalarEffect[] {zone.airDensity(),
                zone.airTemperature(), zone.grip()}) {
                if (effect != null) {
                    writer.f32((float) effect.value()).u8(effect.operation().ordinal());
                }
            }
            if (zone.gusts() != null) {
                Gusts gusts = zone.gusts();
                writer.f32((float) gusts.amplitude()).f32((float) gusts.length()).f32((float) gusts.period())
                        .f32((float) gusts.vertical()).i32(gusts.seed());
            }
            if (zone.rain() != null) {
                writer.f32(zone.rain().floatValue());
            }
            if (zone.wet() != null) {
                writer.f32(zone.wet().floatValue());
            }
        }
        return writer.toByteArray();
    }

    private static void point(WireWriter writer, Vector point) {
        writer.f64(point.x()).f64(point.y()).f64(point.z());
    }

    private static WireWriter vector(WireWriter writer, Vector vector) {
        return writer.f32((float) vector.x()).f32((float) vector.y()).f32((float) vector.z());
    }

    /**
     * Lit un message (R-1650) : le genre, une dimension valide, des zones bornées comme l'API les borne, rien après.
     *
     * @param message le message, genre compris
     * @return la dimension et ses zones
     * @throws MalformedPacketException s'il est mal formé
     */
    public static EnvironmentZonesMessage decode(byte[] message) throws MalformedPacketException {
        WireReader reader = new WireReader(message);
        MessageKinds.expect(reader, MessageKinds.ENVIRONMENT_ZONES);
        String dimension = reader.utf8(DimensionScaleMessage.MAX_DIMENSION_BYTES);
        int count = reader.varUInt();
        if (count > MAX_ZONES) {
            throw new MalformedPacketException(count + " zones, au plus " + MAX_ZONES);
        }
        List<EnvironmentZone> zones = new ArrayList<>(count);
        try {
            for (int i = 0; i < count; i++) {
                String id = reader.utf8(DimensionScaleMessage.MAX_DIMENSION_BYTES);
                int shape = reader.u8();
                if (shape >= EnvironmentZone.Shape.values().length) {
                    throw new MalformedPacketException("forme de zone " + shape);
                }
                Vector min = new Vector(reader.f64(), reader.f64(), reader.f64());
                Vector max = new Vector(reader.f64(), reader.f64(), reader.f64());
                float fade = reader.f32();
                int priority = reader.i32();
                int mask = reader.u8();
                EnvironmentZone.VectorEffect wind = (mask & 1) == 0 ? null : vectorEffect(reader);
                EnvironmentZone.VectorEffect gravity = (mask & 2) == 0 ? null : vectorEffect(reader);
                EnvironmentZone.ScalarEffect density = (mask & 4) == 0 ? null : scalarEffect(reader);
                EnvironmentZone.ScalarEffect temperature = (mask & 8) == 0 ? null : scalarEffect(reader);
                EnvironmentZone.ScalarEffect grip = (mask & 16) == 0 ? null : scalarEffect(reader);
                Gusts gusts = (mask & 32) == 0 ? null
                        : new Gusts(reader.f32(), reader.f32(), reader.f32(), reader.f32(), reader.i32());
                Double rain = (mask & 64) == 0 ? null : (double) reader.f32();
                Double wet = (mask & 128) == 0 ? null : (double) reader.f32();
                zones.add(new EnvironmentZone(id, EnvironmentZone.Shape.values()[shape], min, max, fade, priority, wind,
                        gravity, density, temperature, grip, gusts, rain, wet));
            }
            reader.expectEnd();
            return new EnvironmentZonesMessage(dimension, zones);
        } catch (IllegalArgumentException refused) {
            throw new MalformedPacketException(refused.getMessage());
        }
    }

    private static EnvironmentZone.VectorEffect vectorEffect(WireReader reader) throws MalformedPacketException {
        Vector value = new Vector(reader.f32(), reader.f32(), reader.f32());
        return new EnvironmentZone.VectorEffect(value, operation(reader.u8()));
    }

    private static EnvironmentZone.ScalarEffect scalarEffect(WireReader reader) throws MalformedPacketException {
        float value = reader.f32();
        return new EnvironmentZone.ScalarEffect(value, operation(reader.u8()));
    }

    private static EnvironmentZone.Operation operation(int code) throws MalformedPacketException {
        if (code >= EnvironmentZone.Operation.values().length) {
            throw new MalformedPacketException("opération de zone " + code);
        }
        return EnvironmentZone.Operation.values()[code];
    }
}
