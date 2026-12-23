package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-219 D9, tranche 7 : ce que commandent les sources et les contrôleurs d'un marcheur, sans Forge. */
class LegCommandsTest {

    private static final JointMotors.Link AVANCE = new JointMotors.Link("throttle", 1.0, 0.0);
    private static final JointMotors.Link VIRAGE = new JointMotors.Link("steer", -2.0, 0.0);
    private static final JointMotors.Link PAS = new JointMotors.Link("strafe", 1.0, 0.0);
    private static final JointMotors.Link HAUTEUR = new JointMotors.Link("height", 1.0, 0.0);
    private static final JointMotors.Link ALLURE = new JointMotors.Link("gait", 1.0, 0.0);

    private static LegCommands.Spec spec(JointMotors.Link... liens) {
        List<JointMotors.Link> links = new ArrayList<>(java.util.Arrays.asList(liens));
        while (links.size() < 5) {
            links.add(null);
        }
        return new LegCommands.Spec(List.of("av_g", "av_d"), List.of("marche", "trot"), links);
    }

    private static ToDoubleFunction<String> lit(Map<String, Double> valeurs) {
        return nom -> {
            Double valeur = valeurs.get(nom);
            if (valeur == null) {
                throw new IllegalArgumentException(nom);
            }
            return valeur;
        };
    }

    @Test
    @DisplayName("ADR-219 D9 : sans source ni demande, la commande est le repos — l'avance et le virage restent au conducteur")
    void repos() {
        LegCommands.Command repos = LegCommands.command(spec(), null, LegCommands.Orders.NONE, () -> nom -> 9.0, s -> { });
        assertEquals(LegCommands.Command.rest(2), repos);
        assertFalse(repos.forwardCommanded());
        assertFalse(repos.turnCommanded());
        assertEquals(-1, repos.gait());
        assertEquals(2, repos.feet().length);
        assertNull(repos.feet()[0]);
    }

    @Test
    @DisplayName("ADR-219 D9 : une source commande sa grandeur, à son échelle, bornée à [-1, 1] ; l'allure par son rang")
    void sources() {
        LegCommands.Command commande = LegCommands.command(spec(AVANCE, VIRAGE, PAS, HAUTEUR, ALLURE), null,
                LegCommands.Orders.NONE, () -> lit(Map.of("throttle", 0.5, "steer", 0.25, "strafe", 7.0, "height", -0.3,
                        "gait", 1.0)), s -> { });
        assertEquals(0.5f, commande.forward());
        assertEquals(-0.5f, commande.turn());
        assertEquals(1f, commande.strafe(), "bornée");
        assertEquals(-0.3f, commande.height());
        assertEquals(1, commande.gait());
        assertTrue(commande.forwardCommanded() && commande.turnCommanded());
        // Un rang hors des allures laisse le moteur choisir.
        assertEquals(-1, LegCommands.command(spec(ALLURE), null, LegCommands.Orders.NONE,
                () -> lit(Map.of("gait", 2.0)), s -> { }).gait());
        assertEquals(-1, LegCommands.command(spec(ALLURE), null, LegCommands.Orders.NONE,
                () -> lit(Map.of("gait", -3.0)), s -> { }).gait());
    }

    @Test
    @DisplayName("ADR-219 D9 : une source illisible ou non finie est rapportée, et la grandeur garde sa valeur précédente")
    void sourceIllisible() {
        LegCommands.Spec lie = spec(AVANCE, VIRAGE);
        LegCommands.Command avant = LegCommands.command(lie, null, LegCommands.Orders.NONE,
                () -> lit(Map.of("throttle", 0.5, "steer", 0.5)), s -> { });
        List<String> ignorees = new ArrayList<>();
        LegCommands.Command apres = LegCommands.command(lie, avant, LegCommands.Orders.NONE,
                () -> lit(Map.of("throttle", Double.NaN)), ignorees::add);
        assertEquals(0.5f, apres.forward(), "la précédente tient");
        assertEquals(avant.turn(), apres.turn(), "une source qui ne se lit pas non plus");
        assertEquals(List.of("throttle", "steer"), ignorees);
    }

    @Test
    @DisplayName("ADR-219 D9 : les demandes d'un contrôleur passent avant la source ; la dernière l'emporte, pied par pied")
    void controleurs() {
        LegCommands.Orders premier = new LegCommands.Orders(Map.of("av_g", new double[] {1, 2, 3}), "trot");
        LegCommands.Orders second = new LegCommands.Orders(Map.of("av_g", new double[] {4, 5, 6},
                "av_d", new double[] {7, 8, 9}), null);
        LegCommands.Orders fusion = premier.then(second);
        assertEquals("trot", fusion.gait(), "une allure non redemandée tient");
        assertArrayEquals(new double[] {4, 5, 6}, fusion.feet().get("av_g"));
        assertArrayEquals(new double[] {7, 8, 9}, fusion.feet().get("av_d"));
        assertTrue(LegCommands.Orders.NONE.isEmpty());
        assertEquals(premier, premier.then(LegCommands.Orders.NONE));

        LegCommands.Command commande = LegCommands.command(spec(ALLURE), null, fusion,
                () -> lit(Map.of("gait", 0.0)), s -> { });
        assertEquals(1, commande.gait(), "le contrôleur l'emporte sur la source");
        assertArrayEquals(new double[] {4, 5, 6}, commande.feet()[0]);
        assertArrayEquals(new double[] {7, 8, 9}, commande.feet()[1]);

        // Une demande qui ne vise rien de ce que le véhicule a est ignorée : le refus se dit au contrôleur.
        LegCommands.Command inconnue = LegCommands.command(spec(), null, new LegCommands.Orders(
                Map.of("fantome", new double[] {0, 0, 0}, "av_d", new double[] {Double.NaN, 0, 0}), "galop"),
                () -> nom -> 0.0, s -> { });
        assertEquals(LegCommands.Command.rest(2), inconnue);
    }

    @Test
    @DisplayName("ADR-219 D9 : la commande se compare — c'est elle qui décide d'un envoi — et ses points se copient")
    void egalite() {
        double[] point = {1, 2, 3};
        LegCommands.Command a = new LegCommands.Command(0.5f, Float.NaN, 0f, 0f, -1, new double[][] {point, null});
        point[0] = 99;
        assertEquals(1.0, a.feet()[0][0], "copiée");
        LegCommands.Command b = new LegCommands.Command(0.5f, Float.NaN, 0f, 0f, -1,
                new double[][] {{1, 2, 3}, null});
        assertEquals(a, b, "NaN contre NaN : une avance du conducteur reste une avance du conducteur");
        assertEquals(a.hashCode(), b.hashCode());
        assertFalse(a.equals(new LegCommands.Command(0.5f, Float.NaN, 0f, 0f, 1, new double[][] {{1, 2, 3}, null})));
        assertFalse(a.equals(new LegCommands.Command(0.5f, Float.NaN, 0f, 0f, -1, new double[][] {{1, 2, 4}, null})));
        assertNotNull(a.toString());
    }

    @Test
    @DisplayName("ADR-219 D9 : un pied ou une allure que le véhicule n'a pas est refusé en nommant ce qu'il a")
    void refus() {
        LegCommands.Spec lie = spec();
        assertNull(LegCommands.refusal(lie, "av_g", new double[] {0, 1, 2}, null));
        assertNull(LegCommands.refusal(lie, null, null, "trot"));
        assertTrue(LegCommands.refusal(lie, "fantome", new double[] {0, 0, 0}, null).contains("fantome"));
        assertTrue(LegCommands.refusal(lie, "av_g", new double[] {0, Double.POSITIVE_INFINITY, 0}, null)
                .contains("finis"));
        assertTrue(LegCommands.refusal(lie, "av_g", new double[] {0, 0}, null).contains("trois"));
        assertTrue(LegCommands.refusal(lie, null, null, "galop").contains("galop"));
        assertTrue(LegCommands.refusal(LegCommands.Spec.NONE, "av_g", new double[] {0, 0, 0}, null)
                .contains("pas de pattes"));
        assertFalse(LegCommands.Spec.NONE.declared());
    }
    private static com.google.gson.JsonObject marcheur(String balance, String extra) {
        return com.google.gson.JsonParser.parseString("""
                {"schema": 18, "asset": "t:m", "kind": "vehicle",
                 "vehicle": {"legs": {
                   "list": [
                     {"name": "g", "chain": ["h_g", "p_g"], "bend": [0, 0, 1], "stance": [-0.2, 0], "step_height": 0.4},
                     {"name": "d", "chain": ["h_d", "p_d"], "bend": [0, 0, 1], "stance": [0.2, 0], "step_height": 0.4}],
                   "support": {"stiffness": 30, "damping": 11}%s}}%s}
                """.formatted(balance, extra)).getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-219 D5, D4 : un bipède sans balance, une piste et une animation sur une chaîne de patte sont signalés")
    void avertissements() {
        String equilibre = ", \"balance\": {\"response\": 10, \"damping\": 1, \"max_torque\": 20000, \"fall_angle\": 0.9}";
        assertTrue(LegCommands.warnings(marcheur(equilibre, "")).isEmpty(), "un bipède qui s'équilibre n'a rien à dire");
        List<String> sans = LegCommands.warnings(marcheur("", ""));
        assertEquals(1, sans.size());
        assertTrue(sans.get(0).contains("balance") && sans.get(0).contains("deux pattes"), sans.get(0));
        String piste = ", \"procedural\": [{\"node\": \"p_g\", \"channel\": \"rotation\", \"axis\": \"x\", \"source\":"
                + " \"speed\"}, {\"node\": \"p_g\", \"channel\": \"visibility\", \"source\": \"speed\"}, {\"node\": \"autre\","
                + " \"channel\": \"rotation\", \"axis\": \"x\", \"source\": \"speed\"}]"
                + ", \"animations\": {\"salut\": {\"clip\": \"c\", \"mask\": [\"h_d\", \"queue\"]}}";
        List<String> posees = LegCommands.warnings(marcheur(equilibre, piste));
        assertEquals(2, posees.size(), posees::toString);
        assertTrue(posees.get(0).startsWith("$.procedural[0]") && posees.get(0).contains("« g »"), posees.get(0));
        assertTrue(posees.get(1).startsWith("$.animations.salut.mask") && posees.get(1).contains("« d »"), posees.get(1));
        assertTrue(LegCommands.warnings(com.google.gson.JsonParser.parseString(
                "{\"schema\": 18, \"asset\": \"t:m\", \"kind\": \"vehicle\"}").getAsJsonObject()).isEmpty());
    }
}
