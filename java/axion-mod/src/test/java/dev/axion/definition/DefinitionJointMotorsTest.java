package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DefinitionJointMotorsTest {

    private static final DefinitionRules RULES =
            new DefinitionRules(true, Set.of("mymod:axion/models/pelle.glb")::contains);

    /** Une pelle au schéma 15 (ADR-216) : une tourelle en vitesse, un bras en servo, une flèche couplée. */
    private static JsonObject pelle() {
        return JsonParser.parseString("""
                {
                  "schema": 15,
                  "asset": "mymod:models/pelle.glb",
                  "kind": "articulated",
                  "physics": { "mass": 3000.0, "collides_with": ["world"] },
                  "bodies": [ { "name": "base", "root_node": "base", "mass": 2000.0 } ],
                  "parts": [ { "name": "tourelle", "root_node": "tourelle", "material": "axion:steel", "mass": 600.0 },
                             { "name": "bras", "root_node": "bras", "material": "axion:steel", "mass": 200.0 },
                             { "name": "godet", "root_node": "godet", "material": "axion:steel", "mass": 100.0 },
                             { "name": "tige", "root_node": "tige", "material": "axion:steel", "mass": 100.0 } ],
                  "joints": [
                    { "name": "rotation", "type": "revolute", "a": "base", "b_node": "tourelle", "axis": [0, 1, 0],
                      "motor": { "speed": 0.0, "max_force": 5000.0, "max_speed": 1.0,
                                 "command": { "speed": { "source": "var.tourner" } } } },
                    { "name": "fleche", "type": "revolute", "a": "base", "b_node": "bras", "axis": [0, 0, 1],
                      "limits": [-0.5, 1.2],
                      "motor": { "target": 0.0, "stiffness": 50000.0, "damping": 5000.0, "max_force": 20000.0,
                                 "max_speed": 0.5,
                                 "command": { "target": { "source": "var.lever", "scale": 1.2 },
                                              "max_force": { "source": "var.force" } } } },
                    { "name": "verin", "type": "prismatic", "a": "base", "b_node": "tige", "axis": [0, 1, 0],
                      "motor": { "target": 3.0, "stiffness": 50000.0, "max_force": 20000.0, "max_speed": 0.5 } },
                    { "name": "suiveur", "type": "revolute", "a": "base", "b_node": "godet", "axis": [0, 0, 1],
                      "motor": { "speed": 0.0, "max_force": 100.0 } } ],
                  "couplings": [ { "name": "lien", "type": "gear", "joints": ["fleche", "suiveur"], "ratio": 1.0 } ],
                  "variables": {
                    "tourner": { "type": "float", "min": -1, "max": 1 },
                    "lever": { "type": "float", "min": -1, "max": 1 },
                    "force": { "type": "float", "default": 20000.0, "min": 0, "max": 20000, "replicate": "all" },
                    "secret": { "type": "float", "replicate": "none" }
                  }
                }
                """).getAsJsonObject();
    }

    private static Definition read(JsonObject root) throws DefinitionException {
        return DefinitionRegistry.read(
                "mymod:axion/definitions/pelle.json",
                root.toString().getBytes(StandardCharsets.UTF_8),
                RULES);
    }

    private static String refus(Consumer<JsonObject> mutation) {
        JsonObject root = pelle();
        mutation.accept(root);
        DefinitionException refus = assertThrows(DefinitionException.class, () -> read(root));
        return refus.path();
    }

    private static JsonObject motor(JsonObject root, int joint) {
        return root.getAsJsonArray("joints").get(joint).getAsJsonObject().getAsJsonObject("motor");
    }

    private static JsonElement json(String text) {
        return JsonParser.parseString(text);
    }

    @Test
    @DisplayName("T-965, ADR-216 D1, D2 : le schéma 15 lit les moteurs commandés ; le schéma 14 ne les connaît pas")
    void schemaQuinze() throws DefinitionException {
        assertEquals(15, read(pelle()).schema());
        assertEquals("$.joints[0].motor.max_speed", refus(r -> r.addProperty("schema", 14)));
    }

    @Test
    @DisplayName("T-965, ADR-216 D1 : un moteur commandé déclare sa force et sa vitesse maximales, et y tient")
    void bornesDUnMoteur() {
        // Avec une commande, c'est elle qui demande les deux bornes ; sans elle, max_speed demande max_force.
        assertEquals("$.joints[0].motor.command", refus(r -> motor(r, 0).remove("max_force")));
        assertEquals("$.joints[2].motor.max_speed", refus(r -> motor(r, 2).remove("max_force")));
        assertEquals("$.joints[0].motor.command", refus(r -> motor(r, 0).remove("max_speed")));
        assertEquals("$.joints[0].motor.max_speed", refus(r -> motor(r, 0).addProperty("max_speed", 0.0)));
        assertEquals("$.joints[0].motor.speed", refus(r -> motor(r, 0).addProperty("speed", -1.5)));
        assertEquals("$.joints[1].motor.target", refus(r -> motor(r, 1).addProperty("target", 1.3)));
        // Une rotation sans limites prend sa cible dans ]-π ; π] ; une glissière sans limites, n'importe où.
        assertEquals("$.joints[1].motor.target", refus(r -> {
            r.getAsJsonArray("joints").get(1).getAsJsonObject().remove("limits");
            motor(r, 1).addProperty("target", 3.2);
        }));
    }

    @Test
    @DisplayName("T-965, ADR-216 D2 : une commande vise ce que son moteur vise, depuis une source connue et répliquée")
    void commandes() {
        assertEquals("$.joints[0].motor.command.target",
                refus(r -> motor(r, 0).getAsJsonObject("command").add("target", json("{\"source\": \"var.lever\"}"))));
        assertEquals("$.joints[0].motor.command.speed.source",
                refus(r -> motor(r, 0).add("command", json("{\"speed\": {\"source\": \"var.secret\"}}"))));
        assertEquals("$.joints[0].motor.command.speed.source",
                refus(r -> motor(r, 0).add("command", json("{\"speed\": {\"source\": \"var.absente\"}}"))));
        assertEquals("$.joints[0].motor.command.speed.source",
                refus(r -> motor(r, 0).add("command", json("{\"speed\": {\"scale\": 2}}"))));
        assertEquals("$.joints[0].motor.command.vitesse",
                refus(r -> motor(r, 0).add("command", json("{\"vitesse\": {\"source\": \"var.lever\"}}"))));
        // Le second joint d'un couplage suit le premier : on commande celui qui mène.
        assertEquals("$.joints[3].motor.command", refus(r -> {
            JsonObject suiveur = motor(r, 3);
            suiveur.addProperty("max_speed", 1.0);
            suiveur.add("command", json("{\"speed\": {\"source\": \"var.tourner\"}}"));
        }));
        JsonObject root = pelle();
        motor(root, 1).getAsJsonObject("command").add("speed", json("{\"source\": \"joint.rotation.velocity\"}"));
        assertDoesNotThrow(() -> read(root));
    }
}
