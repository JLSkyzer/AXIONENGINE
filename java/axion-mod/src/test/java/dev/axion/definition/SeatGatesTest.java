package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-222 D2, schéma 18 : la condition de sortie d'un siège, lue, jugée et refusée par son chemin. */
class SeatGatesTest {

    /** Un voyageur qui ne descend que porte ouverte, un conducteur sans condition. */
    private static final String JSON = """
            { "schema": 18, "asset": "mymod:models/char.glb", "kind": "rigid_object",
              "variables": { "portes": { "type": "float", "min": 0, "max": 1 },
                             "pedale": { "type": "float", "min": 0, "max": 1, "scope": "seat" } },
              "seats": [
                { "name": "voyageur", "node": "siege_v", "exit_when": { "variable": "portes", "min": 0.5 } },
                { "name": "conducteur", "node": "siege_c", "role": "driver" } ] }
            """;

    private static JsonObject document() {
        return JsonParser.parseString(JSON).getAsJsonObject();
    }

    private static JsonObject condition(JsonObject root) {
        return root.getAsJsonArray("seats").get(0).getAsJsonObject().getAsJsonObject("exit_when");
    }

    private static Map<String, String> fautes(JsonObject root) {
        Map<String, String> found = new TreeMap<>();
        for (DefinitionChecker.Issue issue : DefinitionChecker.check(root)) {
            found.merge(issue.path(), issue.message(), (first, second) -> first + " | " + second);
        }
        return found;
    }

    @Test
    @DisplayName("T-985 : la condition se lit par siège, null sans condition, et laisse descendre dans ses bornes")
    void lecture() {
        assertEquals(Map.of(), fautes(document()));
        var gates = SeatGates.gates(document());
        assertEquals(2, gates.size());
        assertNull(gates.get(1));
        SeatGates.Gate porte = gates.get(0);
        assertEquals("portes", porte.variable());
        assertEquals(SeatGates.DEFAULT_MESSAGE, porte.message());
        assertFalse(porte.opens(0.0));
        assertFalse(porte.opens(0.49));
        assertTrue(porte.opens(0.5));
        assertTrue(porte.opens(1.0));

        JsonObject borne = document();
        condition(borne).addProperty("max", 0.2);
        condition(borne).remove("min");
        condition(borne).addProperty("message", "mymod.porte_fermee");
        SeatGates.Gate fermee = SeatGates.gates(borne).get(0);
        assertTrue(fermee.opens(0.0));
        assertFalse(fermee.opens(0.3));
        assertEquals("mymod.porte_fermee", fermee.message());
    }

    @Test
    @DisplayName("T-985 : une condition sans borne, aux bornes inversées, ou sur une variable par siège est refusée")
    void refus() {
        JsonObject sans = document();
        condition(sans).remove("min");
        assertTrue(fautes(sans).get("$.seats[0].exit_when").contains("borne"), fautes(sans)::toString);

        JsonObject inversee = document();
        condition(inversee).addProperty("min", 0.9);
        condition(inversee).addProperty("max", 0.1);
        assertTrue(fautes(inversee).get("$.seats[0].exit_when").contains("dépasse"), fautes(inversee)::toString);

        JsonObject parSiege = document();
        condition(parSiege).addProperty("variable", "pedale");
        assertTrue(fautes(parSiege).containsKey("$.seats[0].exit_when.variable"), fautes(parSiege)::toString);

        JsonObject inconnue = document();
        condition(inconnue).addProperty("variable", "absente");
        assertTrue(fautes(inconnue).containsKey("$.seats[0].exit_when.variable"), fautes(inconnue)::toString);
    }

    @Test
    @DisplayName("T-985 : avant le schéma 18, exit_when est inconnu")
    void schemaDixSept() {
        JsonObject dixSept = document();
        dixSept.addProperty("schema", 17);
        assertTrue(fautes(dixSept).getOrDefault("$.seats[0].exit_when", "").contains("inconnue"),
                fautes(dixSept)::toString);
    }
}
