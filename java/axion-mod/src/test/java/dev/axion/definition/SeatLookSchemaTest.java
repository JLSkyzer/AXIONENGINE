package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208 D4, tranche 4 : le regard d'un siège et l'axe à la souris, au schéma 14 — refus nommés par leur chemin. */
class SeatLookSchemaTest {

    /** Un tireur qui demande le regard et mène sa tourelle à la souris ; un radio sans rien. */
    private static final String JSON = """
            { "schema": 14, "asset": "mymod:models/char.glb", "kind": "rigid_object",
              "variables": { "tourelle": { "type": "float", "min": -1, "max": 1, "write": "seat" },
                             "canon": { "type": "float", "min": 0, "max": 1, "write": "seat" } },
              "seats": [
                { "name": "tireur", "node": "siege_g", "role": "driver", "look": true,
                  "axes": [
                    { "name": "lacet", "variable": "tourelle", "mode": "progressive", "source": "mouse_x",
                      "sensitivity": 0.01 },
                    { "name": "site", "variable": "canon", "mode": "return", "source": "mouse_y",
                      "sensitivity": -0.02, "return_rate": 1 } ] },
                { "name": "radio", "node": "siege_r" } ],
              "procedural": [
                { "node": "tourelle", "channel": "rotation", "axis": "y", "source": "seat.tireur.look_yaw",
                  "scale": -1 },
                { "node": "canon", "channel": "rotation", "axis": "x", "source": "seat.tireur.look_pitch" } ] }
            """;

    private static JsonObject document() {
        return JsonParser.parseString(JSON).getAsJsonObject();
    }

    private static JsonObject siege(JsonObject root, int rang) {
        return root.getAsJsonArray("seats").get(rang).getAsJsonObject();
    }

    private static JsonObject axe(JsonObject root, int rang) {
        return siege(root, 0).getAsJsonArray("axes").get(rang).getAsJsonObject();
    }

    private static Map<String, String> fautes(JsonObject root) {
        Map<String, String> found = new TreeMap<>();
        for (DefinitionChecker.Issue issue : DefinitionChecker.check(root)) {
            found.merge(issue.path(), issue.message(), (first, second) -> first + " | " + second);
        }
        return found;
    }

    private static void attendu(JsonObject root, String chemin, String extrait) {
        Map<String, String> fautes = fautes(root);
        assertEquals(java.util.Set.of(chemin), fautes.keySet(), fautes::toString);
        assertTrue(fautes.get(chemin).contains(extrait),
                () -> chemin + " : « " + fautes.get(chemin) + " » ne dit pas « " + extrait + " »");
    }

    @Test
    @DisplayName("T-450 : au schéma 14, un siège demande le regard et un axe suit la souris ; pas au schéma 13")
    void schemaQuatorze() {
        assertEquals(Map.of(), fautes(document()));
        JsonObject treize = document();
        treize.addProperty("schema", 13);
        Map<String, String> fautes = fautes(treize);
        assertTrue(fautes.getOrDefault("$.seats[0].look", "").contains("inconnue"), fautes::toString);
        assertTrue(fautes.containsKey("$.procedural[0].source"), fautes::toString);
    }

    @Test
    @DisplayName("T-450 : un axe à la souris a une sensibilité non nulle, ni commandes, ni vitesse, ni mode direct")
    void refusDeLAxeALaSouris() {
        JsonObject commande = document();
        axe(commande, 0).addProperty("up", 1);
        attendu(commande, "$.seats[0].axes[0].up", "souris");

        JsonObject descente = document();
        axe(descente, 0).addProperty("down", 1);
        attendu(descente, "$.seats[0].axes[0].down", "souris");

        JsonObject sans = document();
        axe(sans, 0).remove("sensitivity");
        attendu(sans, "$.seats[0].axes[0].sensitivity", "sensitivity");

        JsonObject nulle = document();
        axe(nulle, 0).addProperty("sensitivity", 0);
        attendu(nulle, "$.seats[0].axes[0].sensitivity", "nulle");

        JsonObject vitesse = document();
        axe(vitesse, 0).addProperty("rate", 1);
        attendu(vitesse, "$.seats[0].axes[0].rate", "souris");

        JsonObject direct = document();
        axe(direct, 0).addProperty("mode", "direct");
        attendu(direct, "$.seats[0].axes[0].mode", "souris");

        JsonObject sansRetour = document();
        axe(sansRetour, 1).remove("return_rate");
        attendu(sansRetour, "$.seats[0].axes[1].return_rate", "return");

        JsonObject deux = document();
        axe(deux, 1).addProperty("source", "mouse_x");
        attendu(deux, "$.seats[0].axes[1].source", "$.seats[0].axes[0].source");

        JsonObject orpheline = document();
        axe(orpheline, 0).remove("source");
        axe(orpheline, 0).addProperty("rate", 1);
        axe(orpheline, 0).addProperty("up", 1);
        attendu(orpheline, "$.seats[0].axes[0].sensitivity", "source");

        JsonObject crans = document();
        axe(crans, 0).add("detents", JsonParser.parseString("[0.5]"));
        assertEquals(Map.of(), fautes(crans), "un axe progressif à la souris a des crans");
    }

    @Test
    @DisplayName("T-450 : le siège et l'axe se compilent ; la souris n'est pas une commande, le regard se réplique")
    void compile() {
        JsonObject root = document();
        assertEquals(Map.of(), fautes(root));
        java.util.List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        Seating seating = Seating.of(root, references, new int[references.size()]);
        Seating.Seat tireur = seating.seats().get(0);
        assertTrue(tireur.look());
        assertTrue(tireur.takesInput());
        assertEquals(0, tireur.commandMask(), "aucune commande : la souris mène les deux axes");
        assertTrue(tireur.follows(Seating.Mouse.X) && tireur.follows(Seating.Mouse.Y));
        Seating.Axis site = tireur.axes().get(1);
        assertEquals(Seating.Mouse.Y, site.source());
        assertEquals(-0.02, site.sensitivity());
        assertEquals(Seating.AxisMode.RETURN, site.mode());
        Seating.Seat radio = seating.seats().get(1);
        assertFalse(radio.look() || radio.takesInput() || radio.followsMouse());

        JsonObject regard = document();
        siege(regard, 1).addProperty("look", true);
        assertTrue(Seating.of(regard, references, new int[references.size()]).seats().get(1).takesInput(),
                "le regard seul fait envoyer des entrées");

        assertEquals(java.util.List.of("seat.tireur.look_yaw", "seat.tireur.look_pitch"),
                dev.axion.render.ProceduralTracks.replicated(root), "un autre client ne le calcule pas");
        java.util.List<String> connues = dev.axion.render.ProceduralTracks.available(root);
        assertTrue(connues.contains("seat.tireur.look_yaw") && connues.contains("seat.tireur.look_pitch"),
                connues::toString);
        assertFalse(connues.contains("seat.radio.look_yaw"), connues::toString);
    }

    @Test
    @DisplayName("tranche 4 : le véhicule de l'essai à la souris et la tourelle du GameTest sont acceptés")
    void definitionsDEssai() throws java.io.IOException {
        for (String nom : java.util.List.of("vehicule_souris", "siege_regard")) {
            JsonObject root = JsonParser.parseString(java.nio.file.Files.readString(
                    java.nio.file.Path.of(System.getProperty("axion.repo.dir"),
                            "content/test/axion/definitions/test/" + nom + ".json"))).getAsJsonObject();
            assertEquals(Map.of(), fautes(root), nom);
            java.util.List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
            Seating.Seat premier = Seating.of(root, references, new int[references.size()]).seats().get(0);
            assertTrue(premier.look() && premier.followsMouse(), nom);
        }
    }

    @Test
    @DisplayName("ADR-208, clôture : un regard que lit une commande de propulseur se réplique, la prédiction le lit")
    void regardLuParUnPropulseur() {
        JsonObject root = JsonParser.parseString("""
                { "schema": 14, "seats": [ { "name": "pilote" }, { "name": "tireur", "look": true } ],
                  "propulsion": { "thrusters": [
                    { "name": "braque", "command": "seat.tireur.look_yaw" },
                    { "name": "pousse", "command": "vehicle.throttle" },
                    { "name": "muet" } ] } }
                """).getAsJsonObject();
        assertEquals(java.util.List.of("seat.tireur.look_yaw"),
                dev.axion.render.ProceduralTracks.replicated(root));
    }

    @Test
    @DisplayName("T-451 : le regard d'un siège qui ne le demande pas est refusé, le siège nommé")
    void regardNonDemande() {
        JsonObject root = document();
        root.getAsJsonArray("procedural").get(0).getAsJsonObject().addProperty("source", "seat.radio.look_yaw");
        attendu(root, "$.procedural[0].source", "radio");

        JsonObject faux = document();
        siege(faux, 0).addProperty("look", false);
        Map<String, String> fautes = fautes(faux);
        assertEquals(java.util.Set.of("$.procedural[0].source", "$.procedural[1].source"), fautes.keySet(),
                fautes::toString);
        assertTrue(fautes.get("$.procedural[1].source").contains("look"), fautes::toString);

        JsonObject inconnu = document();
        inconnu.getAsJsonArray("procedural").get(0).getAsJsonObject().addProperty("source", "seat.pilote.look_yaw");
        attendu(inconnu, "$.procedural[0].source", "pilote");
    }
}
