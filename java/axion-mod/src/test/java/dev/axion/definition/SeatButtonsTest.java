package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-218, schéma 18 : les boutons qu'un occupant actionne de son siège, lus, jugés et refusés par leur chemin. */
class SeatButtonsTest {

    /** Un voyageur qui ouvre la porte et change de place au clic, un conducteur sans liste. */
    private static final String JSON = """
            { "schema": 18, "asset": "mymod:models/char.glb", "kind": "rigid_object",
              "variables": { "porte": { "type": "float", "min": 0, "max": 1 } },
              "seats": [
                { "name": "voyageur", "node": "siege_v", "buttons": ["bouton_ouvrir", "siege_c"] },
                { "name": "conducteur", "node": "siege_c", "role": "driver" } ],
              "interaction": [
                { "node": "bouton_ouvrir", "action": "set_variable", "variable": "porte", "value": 1 } ] }
            """;

    private static JsonObject document() {
        return JsonParser.parseString(JSON).getAsJsonObject();
    }

    private static JsonArray boutons(JsonObject root) {
        return root.getAsJsonArray("seats").get(0).getAsJsonObject().getAsJsonArray("buttons");
    }

    private static Map<String, String> fautes(JsonObject root) {
        Map<String, String> found = new TreeMap<>();
        for (DefinitionChecker.Issue issue : DefinitionChecker.check(root)) {
            found.merge(issue.path(), issue.message(), (first, second) -> first + " | " + second);
        }
        return found;
    }

    @Test
    @DisplayName("T-1045 : la liste se lit par siège, dans l'ordre ; vide sans liste ou hors des sièges")
    void lecture() {
        assertEquals(Map.of(), fautes(document()));
        assertEquals(List.of("bouton_ouvrir", "siege_c"), List.copyOf(SeatButtons.of(document(), 0)));
        assertEquals(Set.of(), SeatButtons.of(document(), 1));
        assertEquals(Set.of(), SeatButtons.of(document(), -1));
        assertEquals(Set.of(), SeatButtons.of(document(), 2));
        assertEquals("siege_c", SeatButtons.seatNode(document(), 1));
        assertTrue(SeatButtons.declared(document(), 0));
        assertTrue(!SeatButtons.declared(document(), 1) && !SeatButtons.declared(document(), 2));
        JsonObject vide = document();
        vide.getAsJsonArray("seats").get(1).getAsJsonObject().add("buttons", new JsonArray());
        assertEquals(Map.of(), fautes(vide));
        assertTrue(SeatButtons.declared(vide, 1) && SeatButtons.of(vide, 1).isEmpty());
    }

    @Test
    @DisplayName("T-1045 : un bouton inconnu, ou nommé deux fois, est refusé par son chemin et son nom")
    void refus() {
        JsonObject inconnu = document();
        boutons(inconnu).add("bouton_absent");
        String faute = fautes(inconnu).getOrDefault("$.seats[0].buttons[2]", "");
        assertTrue(faute.contains("bouton_absent") && faute.contains("bouton_ouvrir"), fautes(inconnu)::toString);

        JsonObject double_ = document();
        boutons(double_).add("bouton_ouvrir");
        assertTrue(fautes(double_).getOrDefault("$.seats[0].buttons[2]", "").contains("déjà"), fautes(double_)::toString);
    }

    @Test
    @DisplayName("T-1045 : avant le schéma 18, buttons est inconnu")
    void schemaDixSept() {
        JsonObject dixSept = document();
        dixSept.addProperty("schema", 17);
        assertTrue(fautes(dixSept).getOrDefault("$.seats[0].buttons", "").contains("inconnue"), fautes(dixSept)::toString);
    }
}
