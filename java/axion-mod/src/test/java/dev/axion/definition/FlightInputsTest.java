package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.seat.VehicleInput;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-208 D3, tranche 2 : tangage, roulis et lacet au schéma 14 — contrôles, cibles d'axe, sources {@code vehicle.*} — et
 * seize commandes génériques ; au schéma 13, rien de cela.
 */
class FlightInputsTest {

    /** Un pilote : tangage et roulis à deux axes sur les commandes 9 à 12, le lacet en contrôle, la commande 16 liée. */
    private static final String JSON = """
            { "schema": 14, "asset": "mymod:models/avion.glb", "kind": "rigid_object",
              "variables": { "phares": { "type": "bool", "write": "driver" } },
              "seats": [
                { "name": "pilote", "node": "siege", "role": "driver", "controls": ["throttle", "yaw"],
                  "bindings": [ { "command": 16, "variable": "phares", "mode": "toggle" } ],
                  "axes": [
                    { "name": "manche", "target": "pitch", "mode": "return", "rate": 2, "return_rate": 4,
                      "up": 9, "down": 10 },
                    { "name": "gauchissement", "target": "roll", "mode": "progressive", "rate": 1,
                      "up": 11, "down": 12 } ] } ],
              "procedural": [
                { "node": "siege", "channel": "rotation", "axis": "x", "source": "vehicle.pitch" },
                { "node": "siege", "channel": "rotation", "axis": "z", "source": "vehicle.roll" },
                { "node": "siege", "channel": "rotation", "axis": "y", "source": "vehicle.yaw" } ] }
            """;

    private static JsonObject document() {
        return JsonParser.parseString(JSON).getAsJsonObject();
    }

    private static JsonObject siege(JsonObject root) {
        return root.getAsJsonArray("seats").get(0).getAsJsonObject();
    }

    private static Map<String, String> fautes(JsonObject root) {
        Map<String, String> found = new TreeMap<>();
        for (DefinitionChecker.Issue issue : DefinitionChecker.check(root)) {
            found.merge(issue.path(), issue.message(), (first, second) -> first + " | " + second);
        }
        return found;
    }

    private static Seating compile(JsonObject root) {
        assertEquals(Map.of(), fautes(root));
        List<DefinitionChecker.AssetReference> references = DefinitionChecker.assetReferences(root);
        int[] nodes = new int[references.size()];
        for (int rank = 0; rank < nodes.length; rank++) {
            nodes[rank] = 10 + rank;
        }
        return Seating.of(root, references, nodes);
    }

    @Test
    @DisplayName("ADR-208 D3 : au schéma 14, pitch, roll et yaw sont des contrôles et des cibles d'axe, à [-1, 1] sans"
            + " bornes ; les commandes vont jusqu'à 16")
    void schemaQuatorze() {
        Seating.Seat pilote = compile(document()).seats().get(0);
        assertTrue(pilote.allows(Seating.Control.YAW));
        assertTrue(pilote.allows(Seating.Control.THROTTLE));
        assertTrue(!pilote.allows(Seating.Control.PITCH), "le tangage est mené par un axe, pas par une touche");
        Seating.Axis manche = pilote.axes().get(0);
        assertEquals(Seating.Control.PITCH, manche.target());
        assertEquals(-1.0, manche.min(), "sans bornes, celles du tangage");
        assertEquals(1.0, manche.max());
        assertEquals(0.0, manche.neutral());
        assertEquals(Seating.Control.ROLL, pilote.axes().get(1).target());
        assertEquals(0b1000_1111_0000_0000, pilote.commandMask(), "les commandes 9 à 12 et 16");
        for (Seating.Control control : List.of(Seating.Control.PITCH, Seating.Control.ROLL, Seating.Control.YAW)) {
            assertEquals(-1f, control.lowest(), control.key());
            assertTrue(control.sinceFourteen(), control.key());
        }
        assertEquals(0f, Seating.Control.THROTTLE.lowest());
        assertEquals(-1f, Seating.Control.STEER.lowest());
    }

    @Test
    @DisplayName("ADR-208 D3 : la position d'un axe de tangage ou de roulis entre dans l'entrée, bornée à [-1, 1]")
    void lAxeMeneLeTangage() {
        Seating.Seat pilote = compile(document()).seats().get(0);
        VehicleInput menee = VehicleInput.NONE.withAxes(pilote.axes(), axis -> axis.name().equals("manche") ? -0.5 : 3);
        assertEquals(-0.5f, menee.pitch());
        assertEquals(1f, menee.roll(), "borné");
        assertEquals(0f, menee.yaw());
        assertEquals(0f, menee.throttle());
        // Bornée par le siège : le lacet, contrôle déclaré, passe ; la direction, que rien n'y mène, non. Le tangage,
        // qu'un axe mène, garde ce que le périphérique demande (ADR-223 D2), et l'entrée appliquée vaut l'axe seul.
        VehicleInput recue = new VehicleInput(0.5f, 0f, 0.6f, 0f, 0f, (byte) 0, 0x8300, 0.75f, 0f, -0.25f);
        VehicleInput bornee = recue.sanitized(pilote);
        assertEquals(0f, bornee.steer());
        assertEquals(0.75f, bornee.pitch());
        assertEquals(-0.5f, bornee.withAxes(pilote.axes(), axis -> axis.name().equals("manche") ? -0.5 : 0).pitch());
        assertEquals(-0.25f, bornee.yaw());
        assertEquals(0x8300, bornee.flags(), "les commandes 9, 10 et 16");
    }

    @Test
    @DisplayName("ADR-208 D3 : vehicle.pitch, roll et yaw lisent ce que le conducteur commande, pas l'attitude du corps")
    void lesSourcesDeVol() {
        dev.axion.net.Interpolation.VehiclePose pose = new dev.axion.net.Interpolation.VehiclePose(0f, 0f, 0, 0, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, dev.axion.net.MotorStates.NONE, new float[0], -0.5f, 0.25f, 1f);
        dev.axion.render.ProceduralTracks.Frame trame = new dev.axion.render.ProceduralTracks.Frame(List.of(),
                new double[1], pose, dev.axion.net.AssemblyState.VariableValues.NONE, new boolean[1], 0.0, 0f, 15f,
                0f, new double[0]);
        JsonObject root = document();
        assertEquals(-0.5, dev.axion.render.ProceduralTracks.probe(root, "vehicle.pitch").read(trame), 1e-6);
        assertEquals(0.25, dev.axion.render.ProceduralTracks.probe(root, "vehicle.roll").read(trame), 1e-6);
        assertEquals(1.0, dev.axion.render.ProceduralTracks.probe(root, "vehicle.yaw").read(trame), 1e-6);
        assertTrue(dev.axion.render.ProceduralTracks.available(root).containsAll(
                List.of("vehicle.pitch", "vehicle.roll", "vehicle.yaw")));
    }

    @Test
    @DisplayName("ADR-208 D3 : au schéma 13, ni pitch, roll, yaw, ni les commandes 9 à 16, ni les sources de vol")
    void schemaTreize() {
        JsonObject treize = document();
        treize.addProperty("schema", 13);
        siege(treize).remove("axes");
        Map<String, String> fautes = fautes(treize);
        assertTrue(fautes.containsKey("$.seats[0].controls[1]"), fautes::toString);
        assertTrue(fautes.get("$.seats[0].controls[1]").contains("schéma 14"), fautes::toString);
        assertTrue(fautes.containsKey("$.seats[0].bindings[0].command"), fautes::toString);
        for (int piste = 0; piste < 3; piste++) {
            String chemin = "$.procedural[" + piste + "]";
            assertTrue(fautes.keySet().stream().anyMatch(cle -> cle.startsWith(chemin)), () -> chemin + " : " + fautes);
        }
        // Au schéma 14, la commande 17 n'existe pas ; un axe ne monte pas par elle.
        JsonObject dixSept = document();
        siege(dixSept).getAsJsonArray("bindings").get(0).getAsJsonObject().addProperty("command", 17);
        siege(dixSept).getAsJsonArray("axes").get(0).getAsJsonObject().addProperty("up", 17);
        Map<String, String> trop = fautes(dixSept);
        assertTrue(trop.containsKey("$.seats[0].bindings[0].command"), trop::toString);
        assertTrue(trop.containsKey("$.seats[0].axes[0].up"), trop::toString);
    }

    @Test
    @DisplayName("ADR-208 D3 : un contrôle de vol mené par un axe ne se déclare pas aussi en touche")
    void pasLesDeux() {
        JsonObject double_ = document();
        siege(double_).getAsJsonArray("controls").add("pitch");
        Map<String, String> fautes = fautes(double_);
        assertEquals(java.util.Set.of("$.seats[0].axes[0].target"), fautes.keySet(), fautes::toString);
    }
}
