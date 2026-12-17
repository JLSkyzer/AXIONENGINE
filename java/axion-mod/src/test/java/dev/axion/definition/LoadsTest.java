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
import dev.axion.asset.Anatomy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-217 D7 : les charges portées d'une definition, leur forme, leur niveau et leur place. */
class LoadsTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/benne.glb")::contains);

    /** Une benne au schéma 15 : un godet que remplit une variable, une caisse que pose l'API. */
    private static JsonObject benne() {
        return JsonParser.parseString("""
                {
                  "schema": 17,
                  "asset": "mymod:models/benne.glb",
                  "kind": "rigid_object",
                  "physics": { "mass": 3000.0, "collides_with": ["world"] },
                  "parts": [ { "name": "caisse", "root_node": "caisse", "material": "axion:steel" } ],
                  "loads": [
                    { "name": "godet", "node": "godet", "max_mass": 800, "size": [0.8, 0.5, 0.6],
                      "shift": [0, 0.25, 0], "command": { "source": "var.remplissage" } },
                    { "name": "caisse", "node": "caisse", "max_mass": 2000, "size": [2, 1, 3] } ],
                  "variables": {
                    "remplissage": { "type": "float", "min": 0, "max": 1, "replicate": "all" },
                    "secret": { "type": "float", "replicate": "none" }
                  }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/benne.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = benne();
        mutation.accept(root);
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        return refus.path();
    }

    private static JsonObject load(JsonObject root, int rank) {
        return root.getAsJsonArray("loads").get(rank).getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-217 D7 : une benne à deux charges se lit, dans l'ordre de la definition")
    void seLit() throws DefinitionException {
        Definition definition = assertDoesNotThrow(() -> read(benne()));
        List<Loads.Load> loads = Loads.of(definition.root());
        assertEquals(2, loads.size());
        assertEquals("godet", loads.get(0).name());
        assertEquals("godet", loads.get(0).node());
        assertEquals(800.0, loads.get(0).maxMass());
        assertArrayEquals(new float[] {0.8f, 0.5f, 0.6f}, loads.get(0).size());
        assertArrayEquals(new float[] {0f, 0.25f, 0f}, loads.get(0).shift());
        assertEquals("var.remplissage", loads.get(0).command().source());
        assertArrayEquals(new float[] {0f, 0f, 0f}, loads.get(1).shift(), "sans shift, le centre reste au node");
        assertNull(loads.get(1).command(), "sans source, l'API seule la pose");
        assertEquals(List.of("godet", "caisse"), Loads.names(definition.root()));
    }

    @Test
    @DisplayName("ADR-217 D7 : refus nommés — côté nul, masse hors bornes, nom en double, node absent, champ inconnu")
    void refus() {
        assertEquals("$.loads[0].size", refus(root -> {
            JsonArray size = new JsonArray();
            size.add(0.8);
            size.add(0.0);
            size.add(0.6);
            load(root, 0).add("size", size);
        }));
        assertEquals("$.loads[0].max_mass", refus(root -> load(root, 0).addProperty("max_mass", 0)));
        assertEquals("$.loads[0].max_mass", refus(root -> load(root, 0).addProperty("max_mass", 2.0e6)));
        assertEquals("$.loads[1].name", refus(root -> load(root, 1).addProperty("name", "godet")));
        assertEquals("$.loads[0].node", refus(root -> load(root, 0).remove("node")));
        assertEquals("$.loads[0].densite", refus(root -> load(root, 0).addProperty("densite", 1)));
    }

    @Test
    @DisplayName("ADR-217 D7 : la masse pleine de chaque charge est un paramètre de l'instance, load.<nom>.max_mass")
    void parametre() throws DefinitionException {
        Tuning tuning = Tuning.of("mymod:benne", read(benne()).root(), VehicleExtensions.current());
        int godet = tuning.indexOf("load.godet.max_mass");
        assertTrue(godet >= 0, "le paramètre existe");
        assertEquals(800.0, tuning.parameters().get(godet).base());
        assertTrue(tuning.indexOf("load.caisse.max_mass") >= 0);
        assertEquals("axion.parameter.load.max_mass",
                dev.axion.api.assembly.Parameters.translationKey("load.godet.max_mass"));
        Revisions revisions = Revisions.of(JsonParser.parseString("{\"schema\": 17, \"revision\": 2, \"migrations\":"
                + " [{\"from\": 1, \"rename\": {\"loads\": {\"godet\": \"benne\"}}}]}").getAsJsonObject());
        assertEquals("load.benne.max_mass",
                revisions.migrations().get(0).of("parameters").get("load.godet.max_mass"),
                "le réglage suit la charge renommée");
    }

    @Test
    @DisplayName("ADR-217 D7 : seize charges au plus")
    void seizeAuPlus() {
        String path = refus(root -> {
            JsonArray loads = new JsonArray();
            for (int i = 0; i <= Loads.MAX; i++) {
                JsonObject load = load(benne(), 1);
                load.addProperty("name", "c" + i);
                loads.add(load);
            }
            root.add("loads", loads);
        });
        assertEquals("$.loads", path);
    }

    @Test
    @DisplayName("ADR-217 D7 : la variable qui donne un niveau est répliquée, sinon le client ne pèserait pas la même charge")
    void variableRepliquee() {
        assertEquals("$.loads[0].command.source", refus(root ->
                load(root, 0).getAsJsonObject("command").addProperty("source", "var.secret")));
    }

    @Test
    @DisplayName("ADR-217 D7 : le niveau se lit à la source, borné de 0 à 1 ; une lecture illisible garde le précédent")
    void niveau() {
        Loads.Load godet = Loads.of(benne()).get(0);
        List<String> ignored = new ArrayList<>();
        assertEquals(0.5, Loads.level(godet, 0.0, name -> 0.5, ignored::add));
        assertEquals(1.0, Loads.level(godet, 0.0, name -> 3.0, ignored::add));
        assertEquals(0.0, Loads.level(godet, 0.4, name -> -1.0, ignored::add));
        assertEquals(0.4, Loads.level(godet, 0.4, name -> Double.NaN, ignored::add));
        assertEquals(0.4, Loads.level(godet, 0.4, name -> {
            throw new IllegalArgumentException("inconnue");
        }, ignored::add));
        assertEquals(List.of("var.remplissage", "var.remplissage"), ignored);
        Loads.Load caisse = Loads.of(benne()).get(1);
        assertEquals(0.0, Loads.level(caisse, 0.7, name -> 1.0, ignored::add), "sans source, rien");
    }

    @Test
    @DisplayName("ADR-217 D7 : le centre est le node, déplacé de niveau × shift dans le repère du node")
    void centre() {
        float[] node = {1f, 2f, 3f};
        float[] identite = {0f, 0f, 0f, 1f};
        assertArrayEquals(new float[] {1f, 2.125f, 3f}, Loads.center(node, identite, new float[] {0f, 0.25f, 0f}, 0.5),
                1e-6f);
        // Un quart de tour autour de Z : le +Y du node est le -X du corps.
        float s = (float) Math.sqrt(0.5);
        float[] quart = {0f, 0f, s, s};
        assertArrayEquals(new float[] {0.75f, 2f, 3f}, Loads.center(node, quart, new float[] {0f, 0.25f, 0f}, 1.0),
                1e-6f);
    }

    @Test
    @DisplayName("ADR-217 D7 : chaque charge prend le corps et la pose de son node ; un node sans corps n'en a pas")
    void montures() {
        JsonObject root = benne();
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        int[] nodes = new int[references.size()];
        for (int rank = 0; rank < nodes.length; rank++) {
            nodes[rank] = switch (references.get(rank).path()) {
                case "$.loads[0].node" -> 1;
                case "$.loads[1].node" -> 2;
                default -> 0;
            };
        }
        // Trois nodes : la racine, le godet sur le corps 0 à (0, 1, 2), la caisse sans corps.
        Anatomy anatomy = Anatomy.of(new int[] {-1, 0, 0}, new int[] {0, 0, -1},
                new float[] {0, 0, 0, 0, 0, 0, 1, 0, 1, 2, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1}, new int[][] {{}});
        List<Loads.Mount> mounts = Loads.mounts(root, nodes, anatomy);
        assertEquals(0, mounts.get(0).body());
        assertArrayEquals(new float[] {0f, 1f, 2f}, mounts.get(0).translation());
        assertNull(mounts.get(1));
    }
}
