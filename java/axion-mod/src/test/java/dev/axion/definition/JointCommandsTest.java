package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.api.assembly.JointCommand;
import dev.axion.api.assembly.JointResult;
import dev.axion.api.assembly.Parameters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-216 tranche 2 (CAP-77) : la priorité grandeur par grandeur, les bornes que les paramètres de l'instance donnent,
 * le refus nommé d'une commande de l'API, et les paramètres {@code joint.<nom>.*}.
 */
class JointCommandsTest {

    private static final JsonObject GRUE = JsonParser.parseString("""
            { "schema": 17, "asset": "t:grue", "joints": [
              { "name": "rotation", "type": "revolute",
                "motor": { "speed": 0.25, "max_force": 5000.0, "max_speed": 1.0,
                           "command": { "speed": { "source": "var.tourner" } } } },
              { "name": "libre", "type": "revolute", "motor": { "speed": 1.0, "max_force": 10.0 } },
              { "name": "fleche", "type": "revolute", "limits": [-0.5, 1.2],
                "motor": { "target": 0.0, "stiffness": 5.0, "max_force": 20000.0, "max_speed": 0.5,
                           "command": { "target": { "source": "var.lever" } } } },
              { "name": "tambour", "type": "revolute", "motor": { "speed": 0.0, "max_force": 50.0, "max_speed": 3.0 } },
              { "name": "plein", "type": "revolute", "motor": { "max_force": 50.0, "max_speed": 3.0 } },
              { "name": "verin", "type": "prismatic",
                "motor": { "target": 1.0, "stiffness": 5.0, "max_force": 100.0, "max_speed": 2.0 } },
              { "name": "suiveur", "type": "revolute", "motor": { "speed": 0.0, "max_force": 5.0, "max_speed": 1.0 } } ],
              "couplings": [ { "name": "engrenage", "type": "gear", "ratio": 1.0,
                               "joints": ["rotation", "suiveur"] } ] }
            """).getAsJsonObject();

    private static final int ROTATION = 0;
    private static final int FLECHE = 2;
    private static final int TAMBOUR = 3;
    private static final int PLEIN = 4;

    private static JointMotors.Motor moteur(String name) {
        return JointMotors.of(GRUE).stream().filter(motor -> motor.name().equals(name)).findFirst().orElseThrow();
    }

    private static ToDoubleFunction<String> sources(Map<String, Double> values) {
        return name -> {
            Double value = values.get(name);
            if (value == null) {
                throw new IllegalArgumentException("source inconnue : " + name);
            }
            return value;
        };
    }

    private static JointMotors.Order resoudre(JointMotors.Motor motor, double maxForce, double maxSpeed,
            JointCommand api, JointCommand controller, Map<String, Double> values) {
        return JointMotors.resolve(motor, JointMotors.initial(motor), maxForce, maxSpeed, api, controller,
                sources(values), source -> { });
    }

    @Test
    @DisplayName("T-967 : grandeur par grandeur, le contrôleur, puis l'API, puis la source, puis la valeur déclarée")
    void priorite() {
        JointMotors.Motor fleche = moteur("fleche");
        Map<String, Double> values = Map.of("var.lever", 0.3);
        // Rien au-dessus de la source : elle commande la cible, le reste est déclaré.
        assertEquals(new JointMotors.Order(FLECHE, 0.3f, 0.5f, 20000f),
                resoudre(fleche, 20000, 0.5, null, null, values));
        // L'API prend la cible à la source, la vitesse à la definition ; la force reste déclarée.
        assertEquals(new JointMotors.Order(FLECHE, 0.7f, 0.2f, 20000f),
                resoudre(fleche, 20000, 0.5, JointCommand.target(0.7).withSpeed(0.2), null, values));
        // Le contrôleur prend la cible à l'API ; sa vitesse, qu'il ne commande pas, reste celle de l'API.
        assertEquals(new JointMotors.Order(FLECHE, -0.4f, 0.2f, 300f),
                resoudre(fleche, 20000, 0.5, JointCommand.target(0.7).withSpeed(0.2),
                        JointCommand.target(-0.4).withMaxForce(300), values));
    }

    @Test
    @DisplayName("T-967 : une grandeur que l'API ou un contrôleur commande ne lit pas sa source")
    void sourceRecouverte() {
        List<String> lues = new ArrayList<>();
        JointMotors.resolve(moteur("fleche"), JointMotors.initial(moteur("fleche")), 20000, 0.5,
                JointCommand.target(0.1), null, name -> {
                    lues.add(name);
                    return 0.0;
                }, source -> { });
        assertTrue(lues.isEmpty(), lues::toString);
    }

    @Test
    @DisplayName("T-967 : les bornes sont les paramètres de l'instance ; un signal continu s'y borne")
    void bornesDesParametres() {
        JointMotors.Motor fleche = moteur("fleche");
        // Un vérin amélioré : la rampe déclarée suit la vitesse maximale réglée, la force de même.
        assertEquals(new JointMotors.Order(FLECHE, 0.3f, 0.9f, 25000f),
                resoudre(fleche, 25000, 0.9, null, null, Map.of("var.lever", 0.3)));
        // Un vérin usé : ce qu'un contrôleur demande au-delà est borné.
        assertEquals(new JointMotors.Order(FLECHE, 1.2f, 0.1f, 40f),
                resoudre(fleche, 40, 0.1, null, JointCommand.target(3).withSpeed(5).withMaxForce(1e9),
                        Map.of("var.lever", 0.3)));
        // La vitesse déclarée d'un moteur en vitesse reste la sienne quand le plafond monte, et se borne s'il baisse.
        assertEquals(0.25f, resoudre(moteur("rotation"), 5000, 4, null, null, Map.of("var.tourner", 0.25)).speed());
        assertEquals(0f, resoudre(moteur("tambour"), 50, 9, null, null, Map.of()).speed());
        assertEquals(-0.5f,
                resoudre(moteur("rotation"), 5000, 0.5, null, null, Map.of("var.tourner", -3.0)).speed());
        // Sans vitesse déclarée, il tourne à son maximum : celui de l'instance.
        assertEquals(new JointMotors.Order(PLEIN, 0f, 4.5f, 50f),
                resoudre(moteur("plein"), 50, 4.5, null, null, Map.of()));
    }

    @Test
    @DisplayName("T-967 : la consigne précédente, quand sa source ne se lit pas, se borne aussi")
    void precedenteBornee() {
        JointMotors.Motor rotation = moteur("rotation");
        JointMotors.Order avant = new JointMotors.Order(ROTATION, 0f, 0.8f, 5000f);
        JointMotors.Order apres = JointMotors.resolve(rotation, avant, 5000, 0.5, null, null,
                sources(Map.of()), source -> { });
        assertEquals(0.5f, apres.speed());
    }

    @Test
    @DisplayName("T-967 : les consignes d'une assembly lisent ses paramètres et ses commandes, moteur par moteur")
    void consignesDUneAssembly() {
        Map<String, Double> parametres = new HashMap<>();
        parametres.put(Parameters.jointMaxSpeed("fleche"), 0.1);
        parametres.put(Parameters.jointMaxForce("tambour"), 7.0);
        JointMotors.Order[] ordres = JointMotors.orders(JointMotors.of(GRUE), null,
                name -> parametres.getOrDefault(name, Double.NaN),
                Map.of("tambour", JointCommand.speed(2.0)), Map.of("fleche", JointCommand.target(0.4)),
                () -> sources(Map.of("var.tourner", -1.0, "var.lever", 0.2)), source -> { });
        Map<Integer, JointMotors.Order> parRang = new HashMap<>();
        for (JointMotors.Order ordre : ordres) {
            parRang.put(ordre.joint(), ordre);
        }
        assertEquals(new JointMotors.Order(FLECHE, 0.4f, 0.1f, 20000f), parRang.get(FLECHE));
        assertEquals(new JointMotors.Order(TAMBOUR, 0f, 2.0f, 7f), parRang.get(TAMBOUR));
        assertEquals(new JointMotors.Order(ROTATION, 0f, -1f, 5000f), parRang.get(ROTATION));
    }

    @Test
    @DisplayName("T-967 : un maximum d'instance négatif vaut zéro : le moteur s'arrête, il ne s'inverse pas")
    void maximumNegatif() {
        JointMotors.Order[] ordres = JointMotors.orders(JointMotors.of(GRUE), null,
                name -> name.equals(Parameters.jointMaxSpeed("tambour"))
                        || name.equals(Parameters.jointMaxForce("tambour")) ? -2.0 : Double.NaN,
                Map.of("tambour", JointCommand.speed(2.0)), Map.of(),
                () -> sources(Map.of("var.tourner", 0.0, "var.lever", 0.0)), source -> { });
        JointMotors.Order tambour = java.util.Arrays.stream(ordres).filter(ordre -> ordre.joint() == TAMBOUR)
                .findFirst().orElseThrow();
        assertEquals(0.0, tambour.speed(), 0.0);
        assertEquals(0.0, tambour.maxForce(), 0.0);
    }

    @Test
    @DisplayName("T-967 : chaque refus d'une commande de l'API est nommé, et les bornes sont admises à leur valeur")
    void refusNommes() {
        JointMotors.Table table = JointMotors.Table.of(GRUE);
        ToDoubleFunction<String> base = name -> Double.NaN;
        assertEquals(JointResult.UNKNOWN_JOINT, table.judge("grappin", JointCommand.speed(0), false, base));
        assertEquals(JointResult.NOT_COMMANDABLE, table.judge("libre", JointCommand.speed(0), false, base));
        assertEquals(JointResult.COUPLED_FOLLOWER, table.judge("suiveur", JointCommand.speed(0), false, base));
        assertEquals(JointResult.BROKEN, table.judge("fleche", JointCommand.target(0), true, base));
        assertEquals(JointResult.NOT_A_SERVO, table.judge("rotation", JointCommand.target(0), false, base));
        assertEquals(JointResult.NOT_FINITE, table.judge("fleche", JointCommand.target(Double.NaN), false, base));
        assertEquals(JointResult.NOT_FINITE,
                table.judge("rotation", JointCommand.speed(Double.POSITIVE_INFINITY), false, base));
        assertEquals(JointResult.OUT_OF_BOUNDS, table.judge("fleche", JointCommand.target(1.3), false, base));
        assertEquals(JointResult.OUT_OF_BOUNDS, table.judge("fleche", JointCommand.speed(-0.1), false, base));
        assertEquals(JointResult.OUT_OF_BOUNDS, table.judge("rotation", JointCommand.speed(-1.1), false, base));
        assertEquals(JointResult.OUT_OF_BOUNDS, table.judge("rotation", JointCommand.maxForce(-1), false, base));
        assertEquals(JointResult.OUT_OF_BOUNDS, table.judge("rotation", JointCommand.maxForce(5001), false, base));
        assertEquals(JointResult.APPLIED, table.judge("fleche", JointCommand.target(1.2), false, base));
        assertEquals(JointResult.APPLIED, table.judge("rotation", JointCommand.speed(-1.0).withMaxForce(0), false,
                base));
        // Une rotation sans limites prend tout angle fini, ramené dans ]−π ; π] ; une coulisse sans limites, tout.
        assertEquals(JointResult.APPLIED, table.judge("verin", JointCommand.target(1e6), false, base));
        // Les bornes sont celles de l'instance.
        ToDoubleFunction<String> usee = name -> name.equals(Parameters.jointMaxSpeed("rotation")) ? 0.5 : Double.NaN;
        assertEquals(JointResult.OUT_OF_BOUNDS, table.judge("rotation", JointCommand.speed(0.8), false, usee));
        // Le contrôleur ne se juge ni sur la rupture ni sur les bornes.
        assertNull(table.refusal("fleche", JointCommand.target(9)));
        assertEquals(JointResult.NOT_A_SERVO, table.refusal("rotation", JointCommand.target(0)));
    }

    @Test
    @DisplayName("T-967 : joint.<nom>.max_force et max_speed sont des paramètres de l'instance, à leur unité, traduits")
    void parametres() {
        Tuning tuning = Tuning.of("t:grue", GRUE, VehicleExtensions.NONE);
        int force = tuning.indexOf("joint.fleche.max_force");
        int vitesse = tuning.indexOf("joint.verin.max_speed");
        assertTrue(force >= 0 && vitesse >= 0, tuning.names()::toString);
        assertEquals(20000.0, tuning.get(force).base());
        assertEquals("N·m", tuning.get(force).unit());
        assertEquals("m/s", tuning.get(vitesse).unit());
        assertTrue(tuning.indexOf("joint.libre.max_force") < 0, "un moteur sans max_speed n'a pas de paramètre");
        assertEquals("axion.parameter.joint.max_force", Parameters.translationKey("joint.fleche.max_force"));
        assertEquals("axion.parameter.joint.max_speed", Parameters.translationKey("joint.a:b.max_speed"));
    }

    @Test
    @DisplayName("T-967 : le réglage d'un joint le suit quand la definition le renomme (CAP-38)")
    void renommage() {
        JsonObject root = GRUE.deepCopy();
        root.addProperty("revision", 2);
        root.add("migrations", JsonParser.parseString(
                "[ { \"from\": 1, \"rename\": { \"joints\": { \"fleche\": \"mat\" } } } ]"));
        Revisions revisions = Revisions.of(root);
        Map<String, String> parametres = revisions.migrations().get(0).of("parameters");
        assertEquals("joint.mat.max_force", parametres.get("joint.fleche.max_force"));
        assertEquals("joint.mat.max_speed", parametres.get("joint.fleche.max_speed"));
    }
}
