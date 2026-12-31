package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-1642 (A419, R-1260) : {@code deformation.extras.bones} fait naître des pistes de rotation. */
class DeformBonesTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/capot.glb")::contains);

    private static JsonObject capot(int schema, String bones, String procedural) {
        return JsonParser.parseString("""
                { "schema": %d, "asset": "mymod:models/capot.glb", "kind": "rigid_object",
                  "physics": { "mass": 100.0, "collides_with": ["world"] },
                  "parts": [ { "name": "capot", "root_node": "capot", "deform_regions": ["tole"] } ],
                  "procedural": [%s],
                  "deformation": { "extras": { "bones": [%s] } } }
                """.formatted(schema, procedural, bones)).getAsJsonObject();
    }

    private static String refus(String bones) {
        return assertThrows(DefinitionException.class, () -> read(capot(22, bones, ""))).path();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read("mymod:axion/definitions/capot.json",
                root.toString().getBytes(StandardCharsets.UTF_8), RULES);
    }

    private static final String VERIN = """
            {"bone": "verin", "driven_by": "region.tole.max_disp", "axis": "x", "scale": 2.0, "max_angle": 0.5}""";

    @Test
    @DisplayName("T-1642 : un os devient une piste de rotation, bornée des deux côtés ; une piste déclarée sur le même axe prime")
    void pistes() throws DefinitionException {
        JsonObject root = capot(22, VERIN + ", {\"bone\": \"verin\", \"driven_by\": \"deform.capot.mean_disp\", \"axis\": \"y\"}", "");
        read(root);
        List<JsonObject> pistes = DeformBones.implicitPistes(root, List.of());
        assertEquals(List.of(
                JsonParser.parseString("{\"bone\":\"verin\",\"channel\":\"rotation\",\"axis\":\"x\","
                        + "\"source\":\"region.tole.max_disp\",\"scale\":2.0,\"clamp\":[-0.5,0.5]}"),
                JsonParser.parseString("{\"bone\":\"verin\",\"channel\":\"rotation\",\"axis\":\"y\","
                        + "\"source\":\"deform.capot.mean_disp\"}")), pistes);
        JsonObject declared = JsonParser.parseString("{\"bone\":\"verin\",\"channel\":\"rotation\",\"axis\":\"x\","
                + "\"source\":\"vehicle.steer\"}").getAsJsonObject();
        assertEquals(List.of(pistes.get(1)), DeformBones.implicitPistes(root, List.of(declared)));
    }

    @Test
    @DisplayName("T-1642 : avant le schéma 22, les os se lisent sans être jugés ni exécutés")
    void avantLeSchemaVingtDeux() throws DefinitionException {
        JsonObject root = capot(21, "{\"bone\": \"verin\", \"driven_by\": \"n'importe quoi\", \"axis\": \"w\"}", "");
        read(root);
        assertEquals(List.of(), DeformBones.implicitPistes(root, List.of()));
        assertTrue(DeformBones.any(root));
    }

    @Test
    @DisplayName("T-1642 : une source qui n'est pas du champ, un axe inconnu, un os piloté deux fois, un champ manquant : refusés")
    void refus() {
        String at = "$.deformation.extras.bones[0]";
        assertEquals(at + ".driven_by", refus(VERIN.replace("region.tole.max_disp", "vehicle.steer")));
        assertEquals(at + ".driven_by", refus(VERIN.replace("max_disp", "energy")));
        assertEquals(at + ".axis", refus(VERIN.replace("\"x\"", "\"w\"")));
        assertEquals(at + ".max_angle", refus(VERIN.replace("0.5", "0")));
        assertEquals("$.deformation.extras.bones[1].bone", refus(VERIN + ", " + VERIN));
        assertEquals(at + ".axis", refus("{\"bone\": \"verin\", \"driven_by\": \"region.tole.max_disp\"}"));
    }
}
