package dev.axion.definition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.api.content.CollisionGroup;
import dev.axion.api.content.DefinitionDescription;
import dev.axion.api.content.RegistryEntry;
import dev.axion.asset.AssetEntry;
import dev.axion.asset.AssetState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Ce que {@code ContentQuery} dit des definitions et des registres résolus (ADR-191 D3, D4) — logique pure. */
public final class ContentDescriptions {

    private ContentDescriptions() {}

    /** {@return ce que le processus a d'un modèle, d'après son entrée du registre d'assets ; {@code null} : aucune} */
    public static DefinitionDescription.AssetPresence presence(AssetEntry entry) {
        if (entry == null) {
            return DefinitionDescription.AssetPresence.ABSENT;
        }
        if (entry.state() == AssetState.FAILED) {
            return DefinitionDescription.AssetPresence.FALLBACK;
        }
        return entry.state().isUsable() ? DefinitionDescription.AssetPresence.LOADED
                : DefinitionDescription.AssetPresence.PENDING;
    }

    /** {@return ce qu'une definition acceptée déclare} */
    public static DefinitionDescription describe(Definition definition, DefinitionDescription.AssetPresence presence) {
        JsonObject root = definition.root();
        List<DefinitionDescription.Seat> seats = new ArrayList<>();
        for (JsonObject seat : objects(root, "seats")) {
            seats.add(new DefinitionDescription.Seat(seat.get("name").getAsString(),
                    seat.get("role") instanceof JsonPrimitive role && "driver".equals(role.getAsString())));
        }
        List<DefinitionDescription.Variable> variables = Variables.of(root).declared().stream()
                .map(variable -> new DefinitionDescription.Variable(variable.name(), variable.type().key(),
                        variable.min(), variable.max(), variable.perSeat()))
                .toList();
        return new DefinitionDescription(definition.id(), definition.kind().json(), definition.asset(), presence,
                names(root, "parts", "name"), seats, names(root, "wheels", "node"), names(root, "sockets", "name"),
                variables, ContentEvents.of(root).names());
    }

    /** {@return les matériaux résolus, dans l'ordre des identifiants} */
    public static List<RegistryEntry> materials(PhysicsMaterials materials) {
        return materials.ids().stream().sorted().map(id -> {
            PhysicsMaterials.Material material = materials.resolve(id);
            Map<String, Object> values = new LinkedHashMap<>();
            for (PhysicsMaterials.Field field : PhysicsMaterials.Field.values()) {
                switch (field.kind()) {
                    case NUMBER -> values.put(field.jsonName(), material.number(field));
                    case COMBINE -> values.put(field.jsonName(), material.combine(field).jsonName());
                    case GROUP -> material.group(field).ifPresent(group -> values.put(field.jsonName(), group));
                    case FLAGS -> values.put(field.jsonName(),
                            material.flags().stream().map(PhysicsMaterials.Flag::jsonName).sorted().toList());
                }
            }
            return entry(id, values);
        }).toList();
    }

    /** {@return les profils de pneu résolus, dans l'ordre des identifiants} */
    public static List<RegistryEntry> tires(TireProfiles tires) {
        return tires.ids().stream().sorted().map(id -> {
            TireProfiles.Tire tire = tires.resolve(id);
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("mu_long", exact(tire.muLong()));
            values.put("mu_lat", exact(tire.muLat()));
            values.put("long", curve(tire.longitudinal()));
            values.put("lat", curve(tire.lateral()));
            Map<String, Object> wear = new LinkedHashMap<>();
            wear.put("rate", exact(tire.wearRate()));
            wear.put("grip_loss", exact(tire.wearGripLoss()));
            values.put("wear", Collections.unmodifiableMap(wear));
            values.put("wet_grip", exact(tire.wetGrip()));
            return entry(id, values);
        }).toList();
    }

    /** {@return les groupes de collision tiers, dans l'ordre de leurs identifiants} */
    public static List<CollisionGroup> collisionGroups(CollisionGroupRegistry groups) {
        return groups.ids().stream().sorted()
                .map(id -> new CollisionGroup(id, groups.defaultCollidesWith(id)))
                .toList();
    }

    private static RegistryEntry entry(String id, Map<String, Object> values) {
        return new RegistryEntry(id, Collections.unmodifiableMap(values));
    }

    private static Map<String, Object> curve(TireProfiles.Curve curve) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("peak_slip", exact(curve.peakSlip()));
        values.put("peak_value", exact(curve.peakValue()));
        values.put("tail_slip", exact(curve.tailSlip()));
        values.put("tail_value", exact(curve.tailValue()));
        return Collections.unmodifiableMap(values);
    }

    /** Le réel d'un {@code float} tel qu'il s'écrit au plus court : 0,1f se dit 0.1, pas 0.10000000149. */
    private static Double exact(float value) {
        return Double.valueOf(Float.toString(value));
    }

    /** Les noms d'une liste d'objets sous {@code key}, ou d'une liste de textes. */
    private static List<String> names(JsonObject root, String list, String key) {
        List<String> found = new ArrayList<>();
        if (root.get(list) instanceof JsonArray entries) {
            for (JsonElement entry : entries) {
                if (entry instanceof JsonObject object && object.get(key) instanceof JsonPrimitive name) {
                    found.add(name.getAsString());
                } else if (entry instanceof JsonPrimitive name) {
                    found.add(name.getAsString());
                }
            }
        }
        return found;
    }

    private static List<JsonObject> objects(JsonObject root, String list) {
        List<JsonObject> found = new ArrayList<>();
        if (root.get(list) instanceof JsonArray entries) {
            for (JsonElement entry : entries) {
                if (entry instanceof JsonObject object) {
                    found.add(object);
                }
            }
        }
        return found;
    }
}
