package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.Parameters;
import dev.axion.physics.SimCommandStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D2 : le bloc {@code water} d'une definition, sa forme, ses paramètres et ce qu'il envoie au natif. */
class WaterTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/radeau.glb")::contains);

    /** Un radeau au schéma 18 : deux flotteurs, l'un de volume déclaré ; traînée et amortissement. */
    private static JsonObject radeau() {
        return JsonParser.parseString("""
                {
                  "schema": 18,
                  "asset": "mymod:models/radeau.glb",
                  "kind": "rigid_object",
                  "physics": { "mass": 400.0, "gravity_scale": 0.5, "collides_with": ["world"] },
                  "water": {
                    "floats": [
                      { "node": "babord", "size": [0.6, 0.5, 2.0] },
                      { "node": "tribord", "size": [0.6, 0.5, 2.0], "volume": 0.3 } ],
                    "drag": { "side": 2.4, "vertical": 3.0, "forward": 0.4 },
                    "damping": 0.3
                  }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/radeau.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = radeau();
        mutation.accept(root);
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        return refus.path();
    }

    private static JsonObject water(JsonObject root) {
        return root.getAsJsonObject("water");
    }

    @Test
    @DisplayName("ADR-213 D2 : un radeau se lit ; un flotteur sans volume prend celui de sa boîte")
    void seLit() {
        Definition definition = assertDoesNotThrow(() -> read(radeau()));
        List<Water.Floater> floats = Water.floats(definition.root());
        assertEquals(2, floats.size());
        assertEquals("babord", floats.get(0).node());
        assertArrayEquals(new float[] {0.6f, 0.5f, 2.0f}, floats.get(0).size());
        assertEquals(0.6f * 0.5f * 2.0f, floats.get(0).volume(), 1e-6);
        assertEquals(0.3f, floats.get(1).volume());
        assertArrayEquals(new double[] {2.4, 3.0, 0.4}, Water.drag(definition.root()));
        assertEquals(0.3, Water.damping(definition.root()));
    }

    @Test
    @DisplayName("ADR-213 D2 : les flotteurs, la traînée et l'amortissement hors de leurs bornes se refusent, avec leur chemin")
    void refuseLesValeursHorsBornes() {
        assertEquals("$.water.floats[0].size",
                refus(root -> water(root).getAsJsonArray("floats").get(0).getAsJsonObject()
                        .add("size", JsonParser.parseString("[0.6, 0, 2]"))));
        assertTrue(refus(root -> water(root).getAsJsonArray("floats").get(1).getAsJsonObject()
                .addProperty("volume", 0)).startsWith("$.water.floats[1].volume"));
        assertTrue(refus(root -> water(root).getAsJsonObject("drag").addProperty("side", -1))
                .startsWith("$.water.drag.side"));
        assertTrue(refus(root -> water(root).getAsJsonObject("drag").remove("forward"))
                .startsWith("$.water.drag"));
        assertTrue(refus(root -> water(root).addProperty("damping", 101)).startsWith("$.water.damping"));
        assertTrue(refus(root -> water(root).addProperty("flotte", true)).startsWith("$.water"));
        assertTrue(refus(root -> root.getAsJsonObject("physics").addProperty("gravity_scale", 11))
                .startsWith("$.physics.gravity_scale"));
        assertTrue(refus(root -> {
            JsonArray floats = new JsonArray();
            for (int i = 0; i <= Water.MAX_FLOATS; i++) {
                floats.add(JsonParser.parseString("{\"node\": \"babord\", \"size\": [1, 1, 1]}"));
            }
            water(root).add("floats", floats);
        }).startsWith("$.water.floats"), "au plus 64 flotteurs");
    }

    @Test
    @DisplayName("ADR-213 D2 : le schéma 17 ne connaît ni l'eau ni l'échelle de gravité")
    void auSchemaDixSeptInconnus() {
        assertTrue(refus(root -> root.addProperty("schema", 17)).startsWith("$."));
        JsonObject sansEau = radeau();
        sansEau.addProperty("schema", 17);
        sansEau.remove("water");
        sansEau.getAsJsonObject("physics").remove("gravity_scale");
        assertDoesNotThrow(() -> read(sansEau));
    }

    @Test
    @DisplayName("ADR-213 D2, R-1084 : traînée et amortissement sont des paramètres d'instance, seulement s'ils sont déclarés")
    void parametres() throws DefinitionException {
        Tuning tuning = Tuning.of("mymod:radeau", read(radeau()).root());
        for (String name : List.of(Parameters.WATER_DRAG_SIDE, Parameters.WATER_DRAG_VERTICAL,
                Parameters.WATER_DRAG_FORWARD, Parameters.WATER_DAMPING)) {
            assertTrue(tuning.indexOf(name) >= 0, name);
        }
        assertEquals(2.4, tuning.get(tuning.indexOf(Parameters.WATER_DRAG_SIDE)).base());
        assertEquals(0.3, tuning.get(tuning.indexOf(Parameters.WATER_DAMPING)).base());
        JsonObject sans = radeau();
        water(sans).remove("drag");
        water(sans).remove("damping");
        Tuning nu = Tuning.of("mymod:radeau", read(sans).root());
        assertEquals(-1, nu.indexOf(Parameters.WATER_DRAG_SIDE), "sans traînée déclarée, rien à régler");
        assertEquals(-1, nu.indexOf(Parameters.WATER_DAMPING));
        assertEquals("axion.parameter.water.drag.side", Parameters.translationKey(Parameters.WATER_DRAG_SIDE));
    }

    @Test
    @DisplayName("ADR-213 D2 : ce qui part au natif — flotteurs à leur node, valeurs réglées, un node sans corps omis")
    void cequiPart() throws DefinitionException {
        JsonObject root = read(radeau()).root();
        List<Loads.Mount> mounts = new ArrayList<>();
        mounts.add(new Loads.Mount(0, new float[] {-1.7f, 0f, 0f}, new float[] {0f, 0f, 0f, 1f}));
        mounts.add(null);
        Water.Wire wire = Water.wire(root, mounts,
                name -> name.equals(Parameters.WATER_DAMPING) ? 1.5 : Double.NaN);
        assertEquals(Water.FLAG_DRAG | Water.FLAG_DAMPING, wire.flags());
        assertArrayEquals(new float[] {2.4f, 3.0f, 0.4f}, wire.drag());
        assertEquals(1.5f, wire.damping(), "le réglage de l'instance l'emporte");
        assertEquals(1, wire.floats().size(), "le flotteur dont le node n'a pas de corps est omis");
        SimCommandStream.FloatEntry entry = wire.floats().get(0);
        assertEquals(0, entry.body());
        assertArrayEquals(new float[] {-1.7f, 0f, 0f}, entry.center());
        assertEquals(0.6f, entry.volume(), 1e-6);
        JsonObject nu = radeau();
        nu.remove("water");
        assertNull(Water.wire(read(nu).root(), List.of(), name -> Double.NaN), "sans bloc, rien ne part");
        JsonObject seulsFlotteurs = radeau();
        water(seulsFlotteurs).remove("drag");
        water(seulsFlotteurs).remove("damping");
        Water.Wire flotteurs = Water.wire(read(seulsFlotteurs).root(), mounts, name -> Double.NaN);
        assertEquals(0, flotteurs.flags(), "ni traînée ni amortissement déclarés : les valeurs par défaut");
        assertTrue(Arrays.equals(new float[3], flotteurs.drag()));
    }
}
