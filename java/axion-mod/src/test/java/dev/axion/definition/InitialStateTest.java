package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-241 D9 (CAP-129) : l'état de départ d'une definition, et les renommages de parts et de régions du schéma 20. */
class InitialStateTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/epave.glb")::contains);

    private static JsonObject epave() {
        return JsonParser.parseString("""
                {
                  "schema": 20,
                  "asset": "mymod:models/epave.glb",
                  "kind": "rigid_object",
                  "physics": { "mass": 900.0, "collides_with": ["world"] },
                  "parts": [
                    { "name": "capot", "root_node": "capot", "material": "axion:steel", "health": 100.0 },
                    { "name": "toit", "root_node": "toit", "material": "axion:steel", "health": 50.0 },
                    { "name": "decor", "root_node": "decor", "material": "axion:steel" } ],
                  "initial_state": {
                    "parts": { "capot": 0.25, "toit": 0.8 },
                    "impacts": [
                      { "point": [0.0, 0.5, 1.2], "normal": [0.0, 0.0, 2.0], "energy": 150000.0 },
                      { "point": [0.4, 0.5, -1.0], "normal": [0.0, 1.0, 0.0], "energy": 40000.0 } ] }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/epave.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = epave();
        mutation.accept(root);
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        return refus.path() + " " + refus.getMessage();
    }

    @Test
    @DisplayName("T-1477 : une épave au schéma 20 déclare la santé de parts et des impacts déjà reçus, et se lit")
    void seLit() throws DefinitionException {
        InitialState.Declared declared = InitialState.of(read(epave()).root());
        assertEquals(Map.of("capot", 0.25f, "toit", 0.8f), declared.health());
        assertEquals(2, declared.impacts().size());
        InitialState.Impact first = declared.impacts().get(0);
        assertEquals(List.of(0.0, 0.5, 1.2), List.of(first.point()[0], first.point()[1], first.point()[2]));
        assertEquals(List.of(0f, 0f, 1f), List.of(first.normal()[0], first.normal()[1], first.normal()[2]),
                "la normale est ramenée à l'unité");
        assertEquals(150_000f, first.energy());
        assertFalse(declared.empty());
    }

    @Test
    @DisplayName("T-1477 : sans état de départ, il n'y a rien à donner")
    void sansEtat() throws DefinitionException {
        JsonObject root = epave();
        root.remove("initial_state");
        assertTrue(InitialState.of(read(root).root()).empty());
        assertTrue(InitialState.of(new JsonObject()).empty());
    }

    @Test
    @DisplayName("T-1477 : le schéma 19 ne connaît pas l'état de départ")
    void schemaDixNeuf() {
        assertEquals("$.initial_state", refus(r -> r.addProperty("schema", 19)).split(" ")[0]);
    }

    @Test
    @DisplayName("T-1477 : une part inconnue, une fraction hors de 0 à 1, une énergie négative ou trop grande sont refusées à leur chemin")
    void formes() {
        assertTrue(refus(r -> r.getAsJsonObject("initial_state").getAsJsonObject("parts").addProperty("ailleurs", 0.5))
                .startsWith("$.initial_state.parts"));
        assertTrue(refus(r -> r.getAsJsonObject("initial_state").getAsJsonObject("parts").addProperty("capot", 1.5))
                .startsWith("$.initial_state.parts.capot"));
        assertTrue(refus(r -> impact(r, 0).addProperty("energy", -1.0)).startsWith("$.initial_state.impacts[0].energy"));
        assertTrue(refus(r -> impact(r, 0).addProperty("energy", 1.0e12)).startsWith("$.initial_state.impacts[0].energy"));
        assertTrue(refus(r -> impact(r, 1).add("point", new JsonArray())).startsWith("$.initial_state.impacts[1].point"));
        assertTrue(refus(r -> r.getAsJsonObject("initial_state").getAsJsonArray("impacts").add(new JsonObject()))
                .startsWith("$.initial_state.impacts[2]"));
    }

    private static JsonObject impact(JsonObject root, int rank) {
        return root.getAsJsonObject("initial_state").getAsJsonArray("impacts").get(rank).getAsJsonObject();
    }

    @Test
    @DisplayName("T-1477 : au plus 64 impacts de départ")
    void plafond() throws DefinitionException {
        JsonObject root = epave();
        JsonArray impacts = root.getAsJsonObject("initial_state").getAsJsonArray("impacts");
        while (impacts.size() < InitialState.MAX_IMPACTS) {
            impacts.add(impacts.get(0).deepCopy());
        }
        read(root);
        impacts.add(impacts.get(0).deepCopy());
        assertThrows(DefinitionException.class, () -> read(root));
    }

    @Test
    @DisplayName("T-1477 : une part sans santé n'a pas d'état de départ ; une normale nulle ne dit aucune direction")
    void jugement() {
        assertTrue(refus(r -> r.getAsJsonObject("initial_state").getAsJsonObject("parts").addProperty("decor", 0.5))
                .startsWith("$.initial_state.parts.decor"));
        String zero = refus(r -> {
            JsonArray normal = new JsonArray();
            normal.add(0);
            normal.add(0);
            normal.add(0);
            impact(r, 0).add("normal", normal);
        });
        assertTrue(zero.startsWith("$.initial_state.impacts[0].normal"), zero);
    }

    @Test
    @DisplayName("T-1478 : le schéma 20 renomme les parts et les régions d'une migration ; le 19 ne les connaît pas")
    void renommages() throws DefinitionException {
        JsonObject root = epave();
        root.addProperty("revision", 2);
        root.add("migrations", JsonParser.parseString(
                "[{\"from\": 1, \"rename\": {\"parts\": {\"avant\": \"capot\"}, \"regions\": {\"aile\": \"wing\"}}}]"));
        Revisions revisions = Revisions.of(read(root).root());
        assertEquals(Map.of("avant", "capot"), revisions.migrations().get(0).of("parts"));
        assertEquals(Map.of("aile", "wing"), revisions.migrations().get(0).of("regions"));
        root.addProperty("schema", 19);
        root.remove("initial_state");
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        assertTrue(refus.path().startsWith("$.migrations[0].rename"), refus.path());
        assertEquals(15, Revisions.kinds(19).size());
        assertEquals(17, Revisions.kinds(20).size());
        assertEquals(Revisions.kinds(17).subList(0, 9), Revisions.kinds(19).subList(0, 9));
    }
}
