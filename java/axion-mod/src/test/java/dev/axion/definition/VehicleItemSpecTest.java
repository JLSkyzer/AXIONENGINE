package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-111, ADR-206 D2 : la section {@code item} d'une definition, au schéma 13. */
class VehicleItemSpecTest {

    private static final String ITEM = "\"item\": {\"name\": \"vehicle.mymod.pickup\", \"icon\": \"mymod:ui/pickup\"}";

    private static Map<String, String> fautes(int schema, String kind, String corps) {
        String json = "{\"schema\": " + schema + ", \"asset\": \"mymod:models/pickup.glb\", \"kind\": \"" + kind + "\""
                + (corps.isEmpty() ? "" : ", " + corps) + "}";
        Map<String, String> found = new TreeMap<>();
        for (DefinitionChecker.Issue issue : DefinitionChecker.check(JsonParser.parseString(json).getAsJsonObject())) {
            found.merge(issue.path(), issue.message(), (first, second) -> first + " | " + second);
        }
        return found;
    }

    private static void attendu(Map<String, String> fautes, String chemin, String extrait) {
        assertEquals(java.util.Set.of(chemin), fautes.keySet(), fautes::toString);
        assertTrue(fautes.get(chemin).contains(extrait),
                () -> chemin + " : « " + fautes.get(chemin) + " » ne dit pas « " + extrait + " »");
    }

    @Test
    @DisplayName("T-405 : un véhicule du schéma 13 déclare le nom et l'icône de son objet")
    void vehicule() {
        assertEquals(Map.of(), fautes(13, "vehicle", ITEM));
        assertEquals(Map.of(), fautes(13, "vehicle", "\"item\": {}"));
    }

    @Test
    @DisplayName("T-405 : avant le schéma 13, la section est inconnue")
    void schemaDouze() {
        attendu(fautes(12, "vehicle", ITEM), "$.item", "inconnu");
    }

    @Test
    @DisplayName("T-405 : seul un véhicule a un objet")
    void autreQuUnVehicule() {
        attendu(fautes(13, "rigid_object", ITEM), "$.item", "seul un véhicule");
        attendu(fautes(13, "static", "\"item\": {}"), "$.item", "seul un véhicule");
    }

    @Test
    @DisplayName("T-405 : le nom est une clé de traduction, pas un texte, et l'icône un identifiant")
    void formes() {
        attendu(fautes(13, "vehicle", "\"item\": {\"name\": \"Mon beau pickup\"}"), "$.item.name",
                "clé de traduction");
        attendu(fautes(13, "vehicle", "\"item\": {\"name\": \"" + "a".repeat(129) + "\"}"), "$.item.name",
                "clé de traduction");
        assertEquals(Map.of(), fautes(13, "vehicle", "\"item\": {\"name\": \"" + "a".repeat(128) + "\"}"));
        assertEquals(java.util.Set.of("$.item.icon"), fautes(13, "vehicle", "\"item\": {\"icon\": \"pas un id\"}")
                .keySet());
        assertEquals(java.util.Set.of("$.item.couleur"),
                fautes(13, "vehicle", "\"item\": {\"couleur\": \"rouge\"}").keySet());
    }
}
