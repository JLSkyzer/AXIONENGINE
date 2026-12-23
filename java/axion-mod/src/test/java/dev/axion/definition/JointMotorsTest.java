package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class JointMotorsTest {

    private static final JsonObject PELLE = JsonParser.parseString("""
            { "joints": [
              { "name": "rotation", "type": "revolute",
                "motor": { "speed": 0.25, "max_force": 5000.0, "max_speed": 1.0,
                           "command": { "speed": { "source": "var.tourner" } } } },
              { "name": "libre", "type": "revolute", "motor": { "speed": 1.0, "max_force": 10.0 } },
              { "name": "fleche", "type": "revolute", "limits": [-0.5, 1.2],
                "motor": { "target": 0.0, "stiffness": 5.0, "max_force": 20000.0, "max_speed": 0.5,
                           "command": { "target": { "source": "var.lever", "scale": 2.0, "offset": 0.1 },
                                        "speed": { "source": "var.allure" },
                                        "max_force": { "source": "var.force" } } } },
              { "name": "roue", "type": "revolute",
                "motor": { "target": 0.0, "stiffness": 5.0, "max_force": 100.0, "max_speed": 2.0,
                           "command": { "target": { "source": "var.angle" } } } },
              { "name": "verin", "type": "prismatic",
                "motor": { "target": 3.0, "stiffness": 5.0, "max_force": 100.0, "max_speed": 2.0 } } ] }
            """).getAsJsonObject();

    private static ToDoubleFunction<String> sources(Map<String, Double> values) {
        return name -> {
            Double value = values.get(name);
            if (value == null) {
                throw new IllegalArgumentException("source inconnue : " + name);
            }
            return value;
        };
    }

    private static JointMotors.Order resolve(JointMotors.Motor motor, Map<String, Double> values,
            List<String> ignored) {
        return suite(motor, JointMotors.initial(motor), values, ignored);
    }

    /** La consigne suivante d'un moteur que seules ses sources commandent, aux maximums de sa definition. */
    private static JointMotors.Order suite(JointMotors.Motor motor, JointMotors.Order previous,
            Map<String, Double> values, List<String> ignored) {
        return JointMotors.resolve(motor, previous, motor.maxForce(), motor.maxSpeed(), null, null, sources(values),
                ignored::add);
    }

    @Test
    @DisplayName("T-965 : seuls les moteurs qui bornent leur vitesse et leur force se commandent, à leur rang")
    void moteursCommandes() {
        List<JointMotors.Motor> motors = JointMotors.of(PELLE);
        assertEquals(List.of(0, 2, 3, 4), motors.stream().map(JointMotors.Motor::joint).toList());
        assertEquals(List.of("rotation", "fleche", "roue", "verin"),
                motors.stream().map(JointMotors.Motor::name).toList());
    }

    @Test
    @DisplayName("T-965 : la consigne initiale est celle que la definition déclare ; la rampe d'un servo, à sa borne")
    void consigneInitiale() {
        List<JointMotors.Motor> motors = JointMotors.of(PELLE);
        assertEquals(new JointMotors.Order(0, 0f, 0.25f, 5000f), JointMotors.initial(motors.get(0)));
        assertEquals(new JointMotors.Order(2, 0f, 0.5f, 20000f), JointMotors.initial(motors.get(1)));
        assertEquals(new JointMotors.Order(4, 3f, 2f, 100f), JointMotors.initial(motors.get(3)));
    }

    @Test
    @DisplayName("T-965 : une source commande sa grandeur, à son échelle, bornée à ce que la definition déclare")
    void sourcesBornees() {
        List<JointMotors.Motor> motors = JointMotors.of(PELLE);
        List<String> ignored = new ArrayList<>();
        Map<String, Double> values = new HashMap<>();
        values.put("var.tourner", -3.0);
        values.put("var.lever", 0.25);
        values.put("var.allure", -1.0);
        values.put("var.force", 1.0e9);
        values.put("var.angle", 4.0);
        assertEquals(new JointMotors.Order(0, 0f, -1f, 5000f), resolve(motors.get(0), values, ignored));
        // 0,25 × 2 + 0,1 ; une vitesse de rampe négative ramenée à 0 ; une force au-delà, à son plafond.
        assertEquals(new JointMotors.Order(2, 0.6f, 0f, 20000f), resolve(motors.get(1), values, ignored));
        // Une rotation sans limites : 4 rad, c'est 4 − 2π.
        assertEquals((float) (4.0 - 2.0 * Math.PI), resolve(motors.get(2), values, ignored).target(), 1.0e-6f);
        // Un demi-tour a une seule cible, de quelque côté qu'on le demande : ]−π ; π].
        assertEquals((float) Math.PI, JointMotors.target(motors.get(2), -Math.PI));
        assertEquals((float) Math.PI, JointMotors.target(motors.get(2), Math.PI));
        values.put("var.lever", 10.0);
        values.put("var.force", -5.0);
        assertEquals(new JointMotors.Order(2, 1.2f, 0f, 0f), resolve(motors.get(1), values, ignored));
        values.put("var.lever", -10.0);
        assertEquals(-0.5f, resolve(motors.get(1), values, ignored).target());
        assertTrue(ignored.isEmpty(), ignored::toString);
    }

    @Test
    @DisplayName("T-965 : une valeur non finie ou illisible est ignorée et nommée, la consigne précédente reste")
    void valeursIgnorees() {
        JointMotors.Motor fleche = JointMotors.of(PELLE).get(1);
        List<String> ignored = new ArrayList<>();
        Map<String, Double> values = new HashMap<>();
        values.put("var.lever", Double.NaN);
        values.put("var.allure", 0.4);
        JointMotors.Order previous = new JointMotors.Order(2, 0.8f, 0.1f, 300f);
        JointMotors.Order order = suite(fleche, previous, values, ignored);
        // La cible n'est pas finie, la force n'a pas de source lisible : toutes deux gardées ; l'allure suit.
        assertEquals(new JointMotors.Order(2, 0.8f, 0.4f, 300f), order);
        assertEquals(List.of("var.lever", "var.force"), ignored);
    }

    @Test
    @DisplayName("T-965 : à l'échelle, la cible d'une coulisse et ce qui la mène suivent, les vitesses et les angles non")
    void echelle() {
        JsonObject root = PELLE.deepCopy();
        root.getAsJsonArray("joints").get(4).getAsJsonObject().getAsJsonObject("motor")
                .add("command", JsonParser.parseString("{ \"target\": { \"source\": \"var.sortie\" } }"));
        List<JointMotors.Motor> motors = JointMotors.of(DefinitionScale.apply(root, 2.0));
        JointMotors.Motor verin = motors.get(motors.size() - 1);
        assertEquals(6.0, verin.target(), 1e-9);
        assertEquals(2.0, verin.maxSpeed(), 1e-9);
        assertEquals(2.0, verin.targetLink().scale(), 1e-9);
        JointMotors.Motor fleche = motors.get(1);
        assertEquals(2.0, fleche.targetLink().scale(), 1e-9, "un angle ne change pas");
        assertEquals(0.5, fleche.maxSpeed(), 1e-9);
    }
}
