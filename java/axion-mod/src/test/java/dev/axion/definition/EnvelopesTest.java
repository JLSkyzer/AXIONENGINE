package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.Parameters;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-214 D7 (schéma 18) : les enveloppes plus légères que l'air — gaz porteur ou air chaud, leurs refus nommés, leur
 * volume d'instance, leur renommage, leurs sources et leur section de {@code DEFN} 11.
 */
class EnvelopesTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/ballon.glb")::contains);

    /** Un dirigeable : un ballonnet d'hélium et une enveloppe d'air chaud que l'accélérateur chauffe. */
    private static JsonObject dirigeable() {
        return JsonParser.parseString("""
                {
                  "schema": 18,
                  "asset": "mymod:models/ballon.glb",
                  "kind": "vehicle",
                  "physics": { "mass": 400.0, "collides_with": ["world"] },
                  "envelopes": [
                    { "name": "ballonnet", "node": "haut", "volume": 120, "gas_density": 0.164 },
                    { "name": "montgolfiere", "node": "haut", "volume": 2800,
                      "hot_air": { "command": "vehicle.throttle", "heat": 3.0, "cooling": 600,
                                   "max_temperature": 400 } }
                  ]
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/ballon.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = dirigeable();
        mutation.accept(root);
        return assertThrows(DefinitionException.class, () -> read(root)).path();
    }

    private static JsonObject envelope(JsonObject root, int rank) {
        return root.getAsJsonArray("envelopes").get(rank).getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-214 D7 : un dirigeable se lit ; ses enveloppes, leur gaz et leurs sources dans l'ordre")
    void seLit() throws DefinitionException {
        Definition definition = read(dirigeable());
        List<Envelopes.Envelope> envelopes = Envelopes.of(definition.root());
        assertEquals(List.of("ballonnet", "montgolfiere"), Envelopes.names(definition.root()));
        assertFalse(envelopes.get(0).hotAir());
        assertEquals(0.164, envelopes.get(0).gasDensity());
        assertTrue(envelopes.get(1).hotAir());
        assertEquals(3.0, envelopes.get(1).heat());
        assertEquals(600.0, envelopes.get(1).cooling());
        assertEquals(400.0, envelopes.get(1).maxTemperature());
        assertEquals(Arrays.asList(null, "vehicle.throttle"), Envelopes.commands(definition.root()));
        assertEquals(List.of(120.0, 2800.0), Arrays.stream(Envelopes.volumes(definition.root())).boxed().toList());
        List<String> sources = dev.axion.render.ProceduralTracks.available(definition.root());
        assertTrue(sources.contains("envelope.montgolfiere.temperature"));
        assertTrue(sources.contains("envelope.ballonnet.lift"));
        // L'échelle de la definition porte le volume au cube.
        JsonObject double_ = DefinitionScale.apply(definition.root(), 2.0);
        assertEquals(960.0, Envelopes.volumes(double_)[0], 1e-9);
    }

    @Test
    @DisplayName("ADR-214 D7 : refus nommés — gaz et air chaud ensemble ou aucun, air chaud incomplet, bornes, hors d'un"
            + " véhicule, au-delà de seize, au schéma 17")
    void refus() {
        assertEquals("$.envelopes[0]", refus(root -> envelope(root, 0).remove("gas_density")));
        assertEquals("$.envelopes[1]", refus(root -> envelope(root, 1).addProperty("gas_density", 0.1)));
        assertEquals("$.envelopes[1].hot_air", refus(root ->
                envelope(root, 1).getAsJsonObject("hot_air").remove("command")));
        assertEquals("$.envelopes[1].hot_air", refus(root ->
                envelope(root, 1).getAsJsonObject("hot_air").remove("cooling")));
        assertEquals("$.envelopes[0].volume", refus(root -> envelope(root, 0).addProperty("volume", 0)));
        assertEquals("$.envelopes[0].volume", refus(root -> envelope(root, 0).addProperty("volume", 1.0e7)));
        assertEquals("$.envelopes[0].gas_density", refus(root -> envelope(root, 0).addProperty("gas_density", -1)));
        assertEquals("$.envelopes[1].hot_air.heat", refus(root ->
                envelope(root, 1).getAsJsonObject("hot_air").addProperty("heat", 0)));
        assertEquals("$.envelopes[1].hot_air.max_temperature", refus(root ->
                envelope(root, 1).getAsJsonObject("hot_air").addProperty("max_temperature", 2.0e4)));
        assertEquals("$.envelopes[1].name", refus(root -> envelope(root, 1).addProperty("name", "ballonnet")));
        assertEquals("$.envelopes", refus(root -> root.addProperty("kind", "rigid_object")));
        assertEquals("$.envelopes", refus(root -> {
            for (int i = 0; i < Envelopes.MAX; i++) {
                JsonObject copie = envelope(root, 0).deepCopy();
                copie.addProperty("name", "e" + i);
                root.getAsJsonArray("envelopes").add(copie);
            }
        }));
        assertEquals("$.envelopes", refus(root -> root.addProperty("schema", 17)));
    }

    @Test
    @DisplayName("ADR-214 D7, CAP-03 : le volume de chaque enveloppe est un paramètre d'instance, qui suit son nom")
    void parametres() throws DefinitionException {
        Tuning tuning = Tuning.of("mymod:ballon", read(dirigeable()).root(), VehicleExtensions.current());
        int volume = tuning.indexOf(Parameters.envelopeVolume("montgolfiere"));
        assertTrue(volume >= 0, "envelope.montgolfiere.volume existe");
        assertEquals(2800.0, tuning.parameters().get(volume).base());
        assertEquals("axion.parameter.envelope.volume", Parameters.translationKey("envelope.ballonnet.volume"));
        Revisions revisions = Revisions.of(JsonParser.parseString("{\"schema\": 18, \"revision\": 2, \"migrations\":"
                + " [{\"from\": 1, \"rename\": {\"envelopes\": {\"ballonnet\": \"poche\"}}}]}").getAsJsonObject());
        assertEquals("envelope.poche.volume",
                revisions.migrations().get(0).of("parameters").get("envelope.ballonnet.volume"),
                "le volume suit l'enveloppe");
        assertTrue(Revisions.kinds(18).contains("envelopes"));
        assertFalse(Revisions.kinds(17).contains("envelopes"));
    }

    @Test
    @DisplayName("ADR-214 D7 : la section des enveloppes de DEFN 11 — nombre, puis 28 octets chacune, au natif")
    void section() throws DefinitionException {
        JsonObject root = read(dirigeable()).root();
        int size = Envelopes.size(root);
        assertEquals(Envelopes.HEADER_BYTES + 2 * Envelopes.ENVELOPE_BYTES, size);
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        Envelopes.write(root, Map.of("$.envelopes[0].node", 5, "$.envelopes[1].node", 6), out);
        assertEquals(size, out.position(), "la taille annoncée est celle écrite");
        out.flip();
        assertEquals(2, out.getShort());
        assertEquals(0, out.getShort());
        assertEquals(5, out.getInt());
        assertEquals(Envelopes.KIND_GAS, out.get());
        assertEquals(0, out.get());
        assertEquals(0, out.getShort());
        assertEquals(120f, out.getFloat());
        assertEquals(0.164f, out.getFloat());
        assertEquals(0f, out.getFloat());
        assertEquals(0f, out.getFloat());
        assertEquals(0f, out.getFloat());
        assertEquals(6, out.getInt());
        assertEquals(Envelopes.KIND_HOT_AIR, out.get());
        out.get();
        out.getShort();
        assertEquals(2800f, out.getFloat());
        assertEquals(0f, out.getFloat(), "l'air chaud n'a pas de densité de gaz");
        assertEquals(3f, out.getFloat());
        assertEquals(600f, out.getFloat());
        assertEquals(400f, out.getFloat());
        assertEquals(0, out.remaining());
        // Les constantes du natif.
        String vehicule = NativeConstants.read("ax-model/src/dm/vehicle.rs");
        assertTrue(vehicule.contains("pub const MAX_ENVELOPES: usize = " + Envelopes.MAX + ";"));
        assertTrue(vehicule.contains("pub const MAX_ENVELOPE_VOLUME: f32 = 1.0e6;"));
        assertTrue(vehicule.contains("pub const MAX_ENVELOPE_VALUE: f32 = 1.0e4;"));
        assertTrue(vehicule.contains("    pub const BYTES: usize = " + Envelopes.ENVELOPE_BYTES + ";"));
    }

    /** La source du natif, lue pour comparer ses constantes. */
    private static final class NativeConstants {
        static String read(String path) {
            try {
                return java.nio.file.Files.readString(
                        java.nio.file.Path.of(System.getProperty("axion.crates.dir")).resolve(path),
                        StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
    }
}
