package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** CAP-122 (ADR-230 D1), T-1300 : la souris d'un siège, ses refus nommés par leur chemin, et sa table. */
class SeatMouseSchemaTest {

    private static final String JSON = """
            { "schema": 18, "asset": "mymod:models/avion.glb", "kind": "rigid_object",
              "seats": [
                { "name": "pilote", "node": "siege_g", "role": "driver", "controls": ["throttle", "yaw"],
                  "axes": [
                    { "name": "manche_y", "target": "pitch", "mode": "return", "rate": 3, "return_rate": 5, "up": 1,
                      "down": 2 },
                    { "name": "manche_x", "target": "roll", "mode": "direct", "up": 3, "down": 4 } ],
                  "mouse": {
                    "aim": { "pitch": { "gain": 0.06, "damping": 0.02, "max_rate": 40, "limit": 0.8 },
                             "yaw": { "gain": 0.04 },
                             "roll": { "gain": 0.04, "max_bank": 50 },
                             "min_speed": 10, "pointer": "nez" },
                    "stick": { "x": "roll", "y": "pitch", "sensitivity": 0.03, "return_rate": 0.5 },
                    "modes": ["stick", "aim", "keys"] } },
                { "name": "tireur", "node": "siege_r", "look": true, "mouse": { "aim": {} } } ] }
            """;

    private static JsonObject document() {
        return JsonParser.parseString(JSON).getAsJsonObject();
    }

    private static JsonObject siege(JsonObject root, int rang) {
        return root.getAsJsonArray("seats").get(rang).getAsJsonObject();
    }

    private static JsonObject visee(JsonObject root) {
        return souris(root).getAsJsonObject("aim");
    }

    private static JsonObject souris(JsonObject root) {
        return siege(root, 0).getAsJsonObject("mouse");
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
    @DisplayName("T-1300 : la visée se compile, ses défauts écrits ; un siège sans elle n'en a pas")
    void compile() {
        JsonObject root = document();
        assertEquals(Map.of(), fautes(root));
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        int[] nodes = new int[references.size()];
        for (int rang = 0; rang < nodes.length; rang++) {
            nodes[rang] = references.get(rang).name().equals("nez") ? 7 : 1;
        }
        Seating seating = Seating.of(root, references, nodes);
        SeatMouse souris = seating.seats().get(0).mouse();
        SeatAiming pilote = souris.aim();
        assertEquals(new SeatAiming.Loop(0.06, 0.02, 40, 0.8), pilote.pitch());
        assertEquals(new SeatAiming.Loop(0.04, 0, Double.POSITIVE_INFINITY, 1), pilote.yaw());
        assertEquals(50, pilote.roll().maxBank());
        assertEquals(1, pilote.roll().bankGain());
        assertNull(pilote.steer());
        assertEquals(10, pilote.minSpeed());
        assertEquals(7, pilote.pointer());
        assertTrue(souris.reticle());
        assertEquals(new SeatMouse.Stick(Seating.Control.ROLL, Seating.Control.PITCH, 0.03, 0.5), souris.stick());
        assertEquals(List.of(SeatMouse.Mode.STICK, SeatMouse.Mode.AIM, SeatMouse.Mode.KEYS), souris.modes());
        assertTrue(souris.drives(SeatMouse.Mode.AIM, Seating.Control.YAW));
        assertFalse(souris.drives(SeatMouse.Mode.STICK, Seating.Control.YAW));
        assertFalse(souris.drives(SeatMouse.Mode.KEYS, Seating.Control.PITCH));
        SeatMouse tireur = seating.seats().get(1).mouse();
        assertEquals(List.of(SeatMouse.Mode.AIM), tireur.modes());
        assertFalse(tireur.drives(SeatMouse.Mode.AIM, Seating.Control.PITCH));

        JsonObject sans = document();
        siege(sans, 0).remove("mouse");
        assertNull(Seating.of(sans, DefinitionChecker.assetReferences(sans), new int[8]).seats().get(0).mouse());

        JsonObject volant = document();
        siege(volant, 0).getAsJsonArray("controls").add("steer");
        siege(volant, 0).add("mouse", JsonParser.parseString("""
                { "aim": { "steer": { "gain": 0.05, "reverse": "keep" } }, "stick": { "x": "steer" }, "reticle": false }"""));
        assertEquals(Map.of(), fautes(volant));
        SeatMouse tourne = Seating.of(volant, DefinitionChecker.assetReferences(volant), new int[8]).seats().get(0)
                .mouse();
        assertFalse(tourne.aim().steer().invert() || tourne.reticle());
        assertEquals(new SeatMouse.Stick(Seating.Control.STEER, null, SeatMouse.SENSITIVITY, 0), tourne.stick());
        assertEquals(List.of(SeatMouse.Mode.AIM, SeatMouse.Mode.STICK), tourne.modes(), "ceux qui sont réglés");
        visee(volant).getAsJsonObject("steer").remove("reverse");
        assertTrue(Seating.of(volant, DefinitionChecker.assetReferences(volant), new int[8]).seats().get(0).mouse().aim()
                .steer().invert(), "des roues braquent à l'envers en marche arrière");
    }

    @Test
    @DisplayName("T-1300 : un champ faux est refusé à son chemin, jamais deviné")
    void champs() {
        JsonObject dixSept = document();
        dixSept.addProperty("schema", 17);
        assertTrue(fautes(dixSept).getOrDefault("$.seats[0].mouse", "").contains("inconnue"), () -> fautes(dixSept).toString());

        JsonObject sansGain = document();
        visee(sansGain).getAsJsonObject("yaw").remove("gain");
        attendu(sansGain, "$.seats[0].mouse.aim.yaw.gain", "obligatoire");

        JsonObject nul = document();
        visee(nul).getAsJsonObject("yaw").addProperty("gain", 0);
        assertEquals(java.util.Set.of("$.seats[0].mouse.aim.yaw.gain"), fautes(nul).keySet());

        JsonObject trop = document();
        visee(trop).getAsJsonObject("pitch").addProperty("limit", 1.5);
        assertEquals(java.util.Set.of("$.seats[0].mouse.aim.pitch.limit"), fautes(trop).keySet());

        JsonObject sansInclinaison = document();
        visee(sansInclinaison).getAsJsonObject("roll").remove("max_bank");
        attendu(sansInclinaison, "$.seats[0].mouse.aim.roll.max_bank", "obligatoire");

        JsonObject dos = document();
        visee(dos).getAsJsonObject("roll").addProperty("max_bank", 120);
        assertEquals(java.util.Set.of("$.seats[0].mouse.aim.roll.max_bank"), fautes(dos).keySet());

        JsonObject inconnue = document();
        visee(inconnue).add("throttle", JsonParser.parseString("{ \"gain\": 1 }"));
        assertEquals(java.util.Set.of("$.seats[0].mouse.aim.throttle"), fautes(inconnue).keySet());

        JsonObject mode = document();
        souris(mode).add("modes", JsonParser.parseString("[\"aim\", \"stick\", \"arcade\"]"));
        assertEquals(java.util.Set.of("$.seats[0].mouse.modes[2]"), fautes(mode).keySet());
    }

    @Test
    @DisplayName("T-1300 : une visée que rien ne suit, ou qui se contredit, est refusée")
    void ensemble() {
        JsonObject plafond = document();
        visee(plafond).getAsJsonObject("pitch").remove("damping");
        attendu(plafond, "$.seats[0].mouse.aim.pitch.max_rate", "damping");

        JsonObject rien = document();
        visee(rien).add("steer", JsonParser.parseString("{ \"gain\": 1 }"));
        attendu(rien, "$.seats[0].mouse.aim.steer", "rien ne mène « steer »");

        JsonObject passager = document();
        siege(passager, 1).add("controls", JsonParser.parseString("[\"yaw\"]"));
        siege(passager, 1).add("mouse", JsonParser.parseString("{ \"aim\": { \"yaw\": { \"gain\": 1 } } }"));
        attendu(passager, "$.seats[1].mouse.aim.yaw", "conducteur");

        JsonObject aveugle = document();
        siege(aveugle, 1).remove("look");
        attendu(aveugle, "$.seats[1].mouse.aim", "look");

        JsonObject levier = document();
        siege(levier, 0).getAsJsonArray("axes").add(JsonParser.parseString("""
                { "name": "barre", "target": "steer", "mode": "progressive", "rate": 1, "up": 5, "down": 6 }"""));
        souris(levier).getAsJsonObject("stick").addProperty("x", "steer");
        attendu(levier, "$.seats[0].mouse.stick.x", "progressive");

        JsonObject vide = document();
        siege(vide, 0).add("mouse", new JsonObject());
        attendu(vide, "$.seats[0].mouse", "stick");

        JsonObject rienAuManche = document();
        souris(rienAuManche).add("stick", new JsonObject());
        attendu(rienAuManche, "$.seats[0].mouse.stick", "ne mène rien");

        JsonObject deuxFoisLeMeme = document();
        souris(deuxFoisLeMeme).getAsJsonObject("stick").addProperty("x", "pitch");
        attendu(deuxFoisLeMeme, "$.seats[0].mouse.stick.y", "déjà mené");

        JsonObject sansManche = document();
        souris(sansManche).remove("stick");
        attendu(sansManche, "$.seats[0].mouse.modes", "« stick » demande");

        JsonObject pasPropose = document();
        souris(pasPropose).add("modes", JsonParser.parseString("[\"stick\", \"keys\"]"));
        attendu(pasPropose, "$.seats[0].mouse.modes", "« aim » est réglé");

        JsonObject deux = document();
        souris(deux).add("modes", JsonParser.parseString("[\"aim\", \"stick\", \"aim\"]"));
        attendu(deux, "$.seats[0].mouse.modes", "deux fois");

        JsonObject disputee = document();
        siege(disputee, 0).getAsJsonArray("axes").add(JsonParser.parseString("""
                { "name": "molette", "target": "steer", "mode": "return", "source": "mouse_x", "sensitivity": 0.02,
                  "return_rate": 1 }"""));
        attendu(disputee, "$.seats[0].mouse", "prend déjà la souris");
    }
}
