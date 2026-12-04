package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonParser;
import dev.axion.api.content.CollisionGroup;
import dev.axion.api.content.DefinitionDescription;
import dev.axion.api.content.RegistryEntry;
import dev.axion.asset.AssetSource;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D3, D4 : ce que {@code ContentQuery} dit d'une definition et des registres résolus. */
class ContentDescriptionsTest {

    private static final class FakeSource implements AssetSource {
        private final Map<String, byte[]> files = new LinkedHashMap<>();

        FakeSource put(String location, String content) {
            files.put(location, content.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        FakeSource material(String id, String content) {
            int colon = id.indexOf(':');
            return put(id.substring(0, colon) + ":" + PhysicsMaterials.PREFIX + id.substring(colon + 1)
                    + PhysicsMaterials.EXTENSION, content);
        }

        @Override
        public List<String> list() {
            return List.copyOf(files.keySet());
        }

        @Override
        public byte[] read(String path) {
            return files.get(path);
        }
    }

    private static Definition definition(String json) {
        return new Definition("mymod:pickup", "mymod:axion/definitions/pickup.json", 11,
                "mymod:axion/models/pickup.glb", AssemblyKind.VEHICLE, JsonParser.parseString(json).getAsJsonObject(),
                "00");
    }

    @Test
    @DisplayName("Une definition se décrit : genre, asset, pièces, sièges, roues, sockets, variables, événements")
    void uneDefinitionSeDecrit() {
        Definition pickup = definition("""
                {"parts": [{"name": "porte"}, {"name": "benne"}],
                 "seats": [{"name": "conducteur", "role": "driver"}, {"name": "passager", "role": "passenger"},
                           {"name": "strapontin"}],
                 "wheels": [{"node": "roue_ag"}, {"node": "roue_ad"}],
                 "sockets": [{"name": "attelage"}, "crochet"],
                 "variables": {"phares": {"type": "bool"},
                               "treuil": {"type": "float", "min": 0, "max": 5},
                               "radio": {"type": "int", "scope": "seat"}},
                 "events": {"klaxon": {}}}""");

        DefinitionDescription d = ContentDescriptions.describe(pickup, DefinitionDescription.AssetPresence.LOADED);

        assertEquals("mymod:pickup", d.id());
        assertEquals("vehicle", d.kind());
        assertEquals("mymod:axion/models/pickup.glb", d.asset());
        assertEquals(DefinitionDescription.AssetPresence.LOADED, d.assetPresence());
        assertEquals(List.of("porte", "benne"), d.parts());
        assertEquals(List.of(new DefinitionDescription.Seat("conducteur", true),
                new DefinitionDescription.Seat("passager", false),
                new DefinitionDescription.Seat("strapontin", false)), d.seats());
        assertEquals(List.of("roue_ag", "roue_ad"), d.wheels());
        assertEquals(List.of("attelage", "crochet"), d.sockets());
        assertEquals(List.of(
                new DefinitionDescription.Variable("phares", "bool", 0.0, 1.0, false),
                new DefinitionDescription.Variable("treuil", "float", 0.0, 5.0, false),
                new DefinitionDescription.Variable("radio", "int", Double.NEGATIVE_INFINITY,
                        Double.POSITIVE_INFINITY, true)),
                d.variables());
        assertEquals(List.of("klaxon"), d.events());
    }

    @Test
    @DisplayName("Un document sans rien se décrit par des listes vides, qui ne se modifient pas")
    void uneDefinitionNue() {
        DefinitionDescription d =
                ContentDescriptions.describe(definition("{}"), DefinitionDescription.AssetPresence.ABSENT);

        assertEquals(List.of(), d.parts());
        assertEquals(List.of(), d.seats());
        assertEquals(List.of(), d.events());
        assertThrows(UnsupportedOperationException.class, () -> d.parts().add("x"));
    }

    @Test
    @DisplayName("Les matériaux résolus : valeurs héritées comprises, sous les clés du fichier")
    void lesMateriauxResolus() {
        PhysicsMaterials materials = PhysicsMaterials.load(new FakeSource()
                .material("mymod:acier", "{\"friction\": 0.4, \"flags\": [\"brittle\"]}")
                .material("mymod:tole", "{\"parent\": \"mymod:acier\", \"density\": 7000}"));

        List<RegistryEntry> entries = ContentDescriptions.materials(materials);

        assertEquals(List.of("mymod:acier", "mymod:tole"), entries.stream().map(RegistryEntry::id).toList());
        Map<String, Object> tole = entries.get(1).values();
        assertEquals(0.4, (Double) tole.get("friction"), 1e-9);
        assertEquals(7000.0, (Double) tole.get("density"), 1e-9);
        assertEquals(List.of("brittle"), tole.get("flags"));
        assertEquals("average", tole.get("friction_combine"));
        assertThrows(UnsupportedOperationException.class, () -> tole.put("friction", 1.0));
    }

    @Test
    @DisplayName("Les pneus : coefficients, courbes, usure et pluie, sous les clés du fichier")
    void lesPneus() {
        TireProfiles tires = TireProfiles.load(new FakeSource().put("mymod:axion/tires/route.json", """
                {"schema": 1, "mu_long": 1.2, "mu_lat": 1.1,
                 "long": {"peak_slip": 0.1, "peak_value": 1.0, "tail_slip": 0.5, "tail_value": 0.7},
                 "lat": {"peak_slip": 0.2, "peak_value": 1.0, "tail_slip": 0.6, "tail_value": 0.8},
                 "wet_grip": 0.5}"""));

        List<RegistryEntry> entries = ContentDescriptions.tires(tires);

        assertEquals(List.of("mymod:tire/route"), entries.stream().map(RegistryEntry::id).toList());
        Map<String, Object> route = entries.get(0).values();
        // Sans tolérance : un réel venu d'un float se dit tel qu'il s'écrit, 1,2 et non 1.2000000476837158.
        assertEquals(Double.valueOf(1.2), route.get("mu_long"));
        assertEquals(Double.valueOf(0.5), route.get("wet_grip"));
        Map<?, ?> curve = (Map<?, ?>) route.get("lat");
        assertEquals(Double.valueOf(0.6), curve.get("tail_slip"));
        Map<?, ?> wear = (Map<?, ?>) route.get("wear");
        assertEquals(Double.valueOf(0.0), wear.get("rate"));
    }

    @Test
    @DisplayName("Les groupes de collision : ce que chacun heurte par défaut, en noms ; rien de déclaré, vide")
    void lesGroupesDeCollision() {
        CollisionGroupRegistry groups = CollisionGroupRegistry.load(new FakeSource()
                .put("mymod:axion/collision_groups/fantome.json", "{\"collides_with\": [\"mymod:solide\", \"world\"]}")
                .put("mymod:axion/collision_groups/solide.json", "{}"));

        assertEquals(List.of(
                new CollisionGroup("mymod:fantome", Optional.of(List.of("world", "mymod:solide"))),
                new CollisionGroup("mymod:solide", Optional.empty())),
                ContentDescriptions.collisionGroups(groups));
    }
}
