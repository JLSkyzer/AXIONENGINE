package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-208 D1, tranche 1 : les axes d'un siège, au schéma 14 — refus nommés par leur chemin, puis table compilée. */
class SeatAxesTest {

    /** Un conducteur à trois axes sur des entrées, un grutier qui mène une variable, un radio sans axe. */
    private static final String JSON = """
            { "schema": 14, "asset": "mymod:models/grue.glb", "kind": "rigid_object",
              "variables": { "bras": { "type": "float", "min": -1, "max": 1, "write": "seat" },
                             "volet": { "type": "float", "min": 0, "max": 1, "write": "seat", "scope": "seat" } },
              "seats": [
                { "name": "conducteur", "node": "siege_g", "role": "driver", "controls": ["handbrake"],
                  "bindings": [ { "command": 5, "variable": "bras", "mode": "hold", "values": [0, 1] } ],
                  "axes": [
                    { "name": "gaz", "target": "throttle", "mode": "progressive", "rate": 0.5,
                      "detents": [0.25, 1], "up": 1, "down": 2 },
                    { "name": "barre", "target": "steer", "mode": "return", "rate": 2, "return_rate": 4,
                      "up": 3, "down": 4 },
                    { "name": "pedale", "target": "brake", "mode": "direct", "up": 6 } ] },
                { "name": "grutier", "node": "siege_d",
                  "axes": [
                    { "name": "fleche", "variable": "bras", "mode": "progressive", "rate": 0.25, "up": 1, "down": 2 },
                    { "name": "aile", "variable": "volet", "mode": "return", "min": 0, "max": 0.5,
                      "neutral": 0.1, "rate": 1, "return_rate": 1, "up": 3 } ] },
                { "name": "radio", "node": "siege_r" } ] }
            """;

    private static JsonObject document() {
        return JsonParser.parseString(JSON).getAsJsonObject();
    }

    private static JsonObject siege(JsonObject root, int rang) {
        return root.getAsJsonArray("seats").get(rang).getAsJsonObject();
    }

    private static JsonObject axe(JsonObject root, int siege, int rang) {
        return siege(root, siege).getAsJsonArray("axes").get(rang).getAsJsonObject();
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
    @DisplayName("T-445 : au schéma 14 un siège déclare des axes ; au schéma 13 la clé est inconnue")
    void schemaQuatorze() {
        assertEquals(Map.of(), fautes(document()));
        JsonObject treize = document();
        treize.addProperty("schema", 13);
        Map<String, String> fautes = fautes(treize);
        assertTrue(fautes.containsKey("$.seats[0].axes"), fautes::toString);
        assertTrue(fautes.get("$.seats[0].axes").contains("inconnue"), fautes::toString);
    }

    @Test
    @DisplayName("T-445 : un axe nommé se compile avec ses bornes, son neutre, ses vitesses, ses crans et ses commandes")
    void compile() {
        Seating seating = compile(document());
        Seating.Seat conducteur = seating.seats().get(0);
        assertEquals(List.of("gaz", "barre", "pedale"), conducteur.axes().stream().map(Seating.Axis::name).toList());
        Seating.Axis gaz = conducteur.axes().get(0);
        assertEquals(Seating.Control.THROTTLE, gaz.target());
        assertEquals(Seating.AxisMode.PROGRESSIVE, gaz.mode());
        assertEquals(0.0, gaz.min(), "sans bornes, celles de l'accélérateur");
        assertEquals(1.0, gaz.max());
        assertEquals(0.0, gaz.neutral());
        assertEquals(0.5, gaz.rate());
        assertArrayEquals(new double[] {0.25, 1.0}, gaz.detents());
        assertEquals(1, gaz.up());
        assertEquals(2, gaz.down());
        Seating.Axis barre = conducteur.axes().get(1);
        assertEquals(-1.0, barre.min(), "sans bornes, celles de la direction");
        assertEquals(1.0, barre.max());
        assertEquals(4.0, barre.returnRate());
        Seating.Axis pedale = conducteur.axes().get(2);
        assertEquals(Seating.AxisMode.DIRECT, pedale.mode());
        assertEquals(6, pedale.up());
        assertEquals(0, pedale.down(), "aucune commande qui descend");
        assertEquals(0b111111, conducteur.commandMask(), "les commandes des axes et la liaison");
        Seating.Seat grutier = seating.seats().get(1);
        assertNull(grutier.axes().get(0).target(), "l'axe mène une variable");
        assertEquals(seating.variables().indexOf("bras"), grutier.axes().get(0).variable());
        assertEquals(-1.0, grutier.axes().get(0).min(), "sans bornes, celles de la variable");
        assertEquals(0.5, grutier.axes().get(1).max());
        assertEquals(0.1, grutier.axes().get(1).neutral());
        assertEquals(0b111, grutier.commandMask());
        assertTrue(grutier.takesInput(), "sans contrôle ni liaison, il envoie les commandes de ses axes");
        assertFalse(seating.seats().get(2).takesInput());
        assertEquals(List.of(), seating.seats().get(2).axes());
    }

    @Test
    @DisplayName("ADR-208 D1 : la position d'un axe d'entrée est une variable, du nom de l'axe ; une variable menée reste la sienne")
    void positionEnVariable() {
        Seating seating = compile(document());
        assertEquals(List.of("bras", "volet", "gaz", "barre", "pedale"),
                seating.variables().declared().stream().map(Variables.Variable::name).toList(),
                "les variables déclarées gardent leur rang, les positions les suivent");
        Variables.Variable gaz = seating.variables().get(2);
        assertEquals(Variables.Type.FLOAT, gaz.type());
        assertEquals(0.0, gaz.initial());
        assertEquals(0.0, gaz.min());
        assertEquals(1.0, gaz.max());
        assertTrue(gaz.persist(), "un axe progressif est sauvegardé");
        assertTrue(seating.variables().get(3).persist(), "un axe à retour aussi");
        assertFalse(seating.variables().get(4).persist(), "un axe direct retombe : rien à sauvegarder");
        assertEquals(Variables.Replicate.ALL, gaz.replicate());
        assertEquals(Variables.Write.NONE, gaz.write(), "aucune liaison ne la pose");
        assertFalse(gaz.perSeat());
        assertEquals(2, seating.seats().get(0).axes().get(0).variable());
        assertEquals(4, seating.seats().get(0).axes().get(2).variable());
        assertEquals(1, seating.seats().get(1).axes().get(1).variable(), "volet, rang déclaré");
    }

    @Test
    @DisplayName("ADR-208 : une definition sans axes compile les mêmes variables et les mêmes sièges qu'avant")
    void sansAxes() {
        JsonObject root = document();
        siege(root, 0).remove("axes");
        siege(root, 1).remove("axes");
        root.addProperty("schema", 14);
        Seating seating = compile(root);
        assertEquals(List.of("bras", "volet"), seating.variables().declared().stream().map(Variables.Variable::name)
                .toList());
        assertEquals(0b10000, seating.seats().get(0).commandMask());
        assertFalse(seating.seats().get(1).takesInput());
    }

    @Test
    @DisplayName("ADR-208, clôture : un axe dit son libellé, une clé de langue ; sans lui il n'en a pas")
    void libelle() {
        JsonObject root = document();
        axe(root, 0, 0).addProperty("label", "mymod.axis.gaz");
        Seating seating = compile(root);
        assertEquals("mymod.axis.gaz", seating.seats().get(0).axes().get(0).label());
        assertNull(seating.seats().get(0).axes().get(1).label());
    }

    @Test
    @DisplayName("T-446 : la cible est une entrée ou une variable, l'une des deux")
    void cible() {
        JsonObject deux = document();
        axe(deux, 0, 0).addProperty("variable", "bras");
        attendu(deux, "$.seats[0].axes[0]", "l'un des deux");

        JsonObject aucune = document();
        axe(aucune, 0, 0).remove("target");
        attendu(aucune, "$.seats[0].axes[0]", "l'un des deux");

        JsonObject inconnue = document();
        // ADR-208 D3 : pitch, roll et yaw sont des cibles depuis la tranche 2 ; une entrée qui n'existe pas reste refusée.
        axe(inconnue, 0, 0).addProperty("target", "rudder");
        attendu(inconnue, "$.seats[0].axes[0].target", "rudder");

        JsonObject variable = document();
        axe(variable, 1, 0).addProperty("variable", "palan");
        attendu(variable, "$.seats[1].axes[0].variable", "palan");

        JsonObject controle = document();
        siege(controle, 0).getAsJsonArray("controls").add("throttle");
        attendu(controle, "$.seats[0].axes[0].target", "controls");

        JsonObject doublon = document();
        axe(doublon, 0, 1).addProperty("target", "throttle");
        attendu(doublon, "$.seats[0].axes[1].target", "déjà");
    }

    @Test
    @DisplayName("T-446 : les noms d'axes sont uniques et ne recouvrent pas une variable déclarée")
    void noms() {
        JsonObject double_ = document();
        axe(double_, 1, 0).addProperty("name", "gaz");
        attendu(double_, "$.seats[1].axes[0].name", "déjà déclaré");

        JsonObject variable = document();
        axe(variable, 0, 0).addProperty("name", "bras");
        attendu(variable, "$.seats[0].axes[0].name", "variable");

        JsonObject meme = document();
        axe(meme, 1, 0).addProperty("name", "bras");
        assertEquals(Map.of(), fautes(meme), "un axe peut porter le nom de la variable qu'il mène");
    }

    @Test
    @DisplayName("T-446 : la variable menée est un float que ce siège peut écrire et qui accepte les bornes de l'axe")
    void variableMenee() {
        JsonObject type = document();
        type.getAsJsonObject("variables").add("feux", JsonParser.parseString("{\"type\": \"bool\", \"write\": \"seat\"}"));
        axe(type, 1, 0).addProperty("variable", "feux");
        attendu(type, "$.seats[1].axes[0].variable", "float");

        JsonObject ecriture = document();
        ecriture.getAsJsonObject("variables").getAsJsonObject("bras").addProperty("write", "driver");
        attendu(ecriture, "$.seats[1].axes[0].variable", "ne peut pas écrire");

        JsonObject aucune = document();
        aucune.getAsJsonObject("variables").getAsJsonObject("volet").addProperty("write", "none");
        attendu(aucune, "$.seats[1].axes[1].variable", "ne peut pas écrire");

        JsonObject bornes = document();
        axe(bornes, 1, 1).addProperty("max", 1);
        bornes.getAsJsonObject("variables").getAsJsonObject("volet").addProperty("max", 0.75);
        attendu(bornes, "$.seats[1].axes[1].max", "hors de");

        JsonObject bas = document();
        axe(bas, 1, 1).addProperty("min", -0.5);
        attendu(bas, "$.seats[1].axes[1].min", "hors de");
    }

    @Test
    @DisplayName("T-446 : deux axes ne partagent une variable de l'assembly que s'ils sont tous deux progressifs")
    void variablePartagee() {
        JsonObject progressifs = document();
        siege(progressifs, 0).remove("bindings");
        siege(progressifs, 0).getAsJsonArray("axes").add(JsonParser.parseString(
                "{\"name\": \"fleche_cabine\", \"variable\": \"bras\", \"mode\": \"progressive\", \"rate\": 1,"
                        + " \"up\": 7, \"down\": 8}"));
        assertEquals(Map.of(), fautes(progressifs), "deux postes d'une même flèche");

        JsonObject retour = progressifs.deepCopy();
        JsonObject cabine = axe(retour, 0, 3);
        cabine.addProperty("mode", "return");
        cabine.addProperty("return_rate", 1);
        attendu(retour, "$.seats[1].axes[0].variable", "progressive");

        JsonObject parSiege = document();
        siege(parSiege, 0).getAsJsonArray("axes").add(JsonParser.parseString(
                "{\"name\": \"volet_cabine\", \"variable\": \"volet\", \"mode\": \"direct\", \"up\": 7}"));
        assertEquals(Map.of(), fautes(parSiege), "par siège, chacun a sa case");
    }

    @Test
    @DisplayName("T-446 : bornes, neutre, vitesses et crans se jugent avec le mode")
    void reglages() {
        JsonObject inversees = document();
        axe(inversees, 0, 1).addProperty("min", 0.5);
        axe(inversees, 0, 1).addProperty("max", 0.5);
        attendu(inversees, "$.seats[0].axes[1].min", "sous");

        JsonObject negatif = document();
        axe(negatif, 0, 0).addProperty("min", -1);
        attendu(negatif, "$.seats[0].axes[0].min", "[0, 1]");

        JsonObject hors = document();
        axe(hors, 0, 1).addProperty("max", 2);
        attendu(hors, "$.seats[0].axes[1].max", "hors de");

        JsonObject neutre = document();
        axe(neutre, 1, 1).addProperty("neutral", 0.75);
        attendu(neutre, "$.seats[1].axes[1].neutral", "bornes");

        JsonObject sansVitesse = document();
        axe(sansVitesse, 0, 0).remove("rate");
        attendu(sansVitesse, "$.seats[0].axes[0].rate", "progressive");

        JsonObject nulle = document();
        axe(nulle, 0, 0).addProperty("rate", 0);
        attendu(nulle, "$.seats[0].axes[0].rate", "hors de");

        JsonObject sansRetour = document();
        axe(sansRetour, 0, 1).remove("return_rate");
        attendu(sansRetour, "$.seats[0].axes[1].return_rate", "return");

        JsonObject retourInutile = document();
        axe(retourInutile, 0, 0).addProperty("return_rate", 1);
        attendu(retourInutile, "$.seats[0].axes[0].return_rate", "return");

        JsonObject direct = document();
        axe(direct, 0, 2).addProperty("rate", 1);
        attendu(direct, "$.seats[0].axes[2].rate", "direct");

        JsonObject crans = document();
        axe(crans, 0, 2).add("detents", JsonParser.parseString("[0.5]"));
        attendu(crans, "$.seats[0].axes[2].detents", "direct");

        // Un cran ne tient pas un levier à ressort : relâché, il revient sous le cran, et ne le passerait jamais.
        JsonObject ressort = document();
        axe(ressort, 0, 1).add("detents", JsonParser.parseString("[0.5]"));
        attendu(ressort, "$.seats[0].axes[1].detents", "progressive");

        JsonObject dehors = document();
        siege(dehors, 0).remove("bindings");
        axe(dehors, 1, 0).addProperty("max", 0.5);
        axe(dehors, 1, 0).add("detents", JsonParser.parseString("[0.25, 0.75]"));
        attendu(dehors, "$.seats[1].axes[0].detents[1]", "bornes");

        JsonObject redit = document();
        axe(redit, 0, 0).add("detents", JsonParser.parseString("[0.5, 0.5]"));
        attendu(redit, "$.seats[0].axes[0].detents[1]", "déjà");

        JsonObject mode = document();
        axe(mode, 0, 0).addProperty("mode", "toggle");
        assertTrue(fautes(mode).containsKey("$.seats[0].axes[0].mode"));
    }

    @Test
    @DisplayName("T-446 : une commande ne sert qu'une fois par siège, et un axe en a au moins une")
    void commandes() {
        JsonObject aucune = document();
        axe(aucune, 0, 2).remove("up");
        attendu(aucune, "$.seats[0].axes[2]", "« up » ou « down »");

        JsonObject meme = document();
        axe(meme, 0, 0).addProperty("down", 1);
        attendu(meme, "$.seats[0].axes[0].down", "$.seats[0].axes[0].up");

        JsonObject liaison = document();
        axe(liaison, 0, 2).addProperty("up", 5);
        attendu(liaison, "$.seats[0].axes[2].up", "$.seats[0].bindings[0]");

        JsonObject autre = document();
        axe(autre, 0, 1).addProperty("down", 2);
        attendu(autre, "$.seats[0].axes[1].down", "$.seats[0].axes[0].down");

        JsonObject hors = document();
        // ADR-208 D3 : seize commandes depuis la tranche 2.
        axe(hors, 0, 0).addProperty("up", 17);
        attendu(hors, "$.seats[0].axes[0].up", "hors de");
    }

    @Test
    @DisplayName("T-446 : les positions des axes comptent parmi les 64 variables")
    void plafondDesVariables() {
        JsonObject root = document();
        JsonObject variables = root.getAsJsonObject("variables");
        for (int i = 0; i < 60; i++) {
            variables.add("v" + i, JsonParser.parseString("{\"type\": \"bool\"}"));
        }
        // 62 déclarées et trois positions : la troisième dépasse.
        attendu(root, "$.seats[0].axes[2]", "64");
    }

    @Test
    @DisplayName("ADR-208 : input.<axe> est une source du schéma 14, comme var.<position> ; un axe inconnu est refusé")
    void sourceDEntree() {
        JsonObject root = document();
        root.add("procedural", JsonParser.parseString("""
                [ { "node": "levier", "channel": "rotation", "axis": "x", "source": "input.gaz" },
                  { "node": "levier", "channel": "rotation", "axis": "y", "source": "var.barre" },
                  { "node": "levier", "channel": "rotation", "axis": "z", "source": "input.fleche" } ]
                """));
        assertEquals(Map.of(), fautes(root));
        JsonObject inconnu = root.deepCopy();
        inconnu.getAsJsonArray("procedural").get(0).getAsJsonObject().addProperty("source", "input.frein");
        attendu(inconnu, "$.procedural[0].source", "frein");
        JsonObject treize = root.deepCopy();
        treize.addProperty("schema", 13);
        siege(treize, 0).remove("axes");
        siege(treize, 1).remove("axes");
        treize.getAsJsonArray("procedural").remove(1);
        List<String> chemins = new ArrayList<>(fautes(treize).keySet());
        assertEquals(List.of("$.procedural[0].source", "$.procedural[1].source"), chemins);
    }

    @Test
    @DisplayName("ADR-208 : une variable menée par siège se situe au siège de son axe")
    void variableParSiege() {
        // « volet » est par siège : la référence d'un axe la situe, comme une liaison.
        assertEquals(Map.of(), fautes(document()));
        assertNotNull(compile(document()).seats().get(1).axes().get(1));
    }

    @Test
    @DisplayName("tranche 3 : le véhicule de l'essai à levier mène l'accélérateur par son axe, commandes 1 et 2")
    void vehiculeALevier() throws java.io.IOException {
        JsonObject root = JsonParser.parseString(java.nio.file.Files.readString(
                java.nio.file.Path.of(System.getProperty("axion.repo.dir"),
                        "content/test/axion/definitions/test/vehicule_levier.json"))).getAsJsonObject();
        Seating.Seat conducteur = compile(root).seats().get(0);
        assertEquals("conducteur", conducteur.name());
        assertFalse(conducteur.allows(Seating.Control.THROTTLE), "l'accélérateur ne vient que de l'axe");
        Seating.Axis gaz = conducteur.axes().get(0);
        assertEquals(List.of("gaz", Seating.Control.THROTTLE, Seating.AxisMode.PROGRESSIVE, 1, 2),
                List.of(gaz.name(), gaz.target(), gaz.mode(), gaz.up(), gaz.down()));
    }

    /** Le document au schéma 18, son conducteur compensé en direction. */
    private static JsonObject compense() {
        JsonObject root = document();
        root.addProperty("schema", 18);
        siege(root, 0).getAsJsonArray("axes").add(JsonParser.parseString("""
                { "name": "compensation", "target": "steer", "mode": "trim", "rate": 0.1, "min": -0.3, "max": 0.3,
                  "up": 9, "down": 10, "reset": 11, "detents": [0] }"""));
        return root;
    }

    @Test
    @DisplayName("T-1185 : au schéma 18 une compensation s'ajoute à un axe ou à un contrôle du même siège")
    void compensation() {
        Seating.Axis axe = compile(compense()).seats().get(0).axes().get(3);
        assertEquals(Seating.AxisMode.TRIM, axe.mode());
        assertEquals(11, axe.reset());
        assertEquals(-0.3, axe.min());
        assertTrue(compile(compense()).variables().get(axe.variable()).persist(), "elle est sauvegardée");
        assertEquals(0b111 << 8, axe.commandMask());
        assertFalse(axe.analog());

        JsonObject touche = compense();
        siege(touche, 0).getAsJsonArray("controls").add("roll");
        axe(touche, 0, 3).addProperty("target", "roll");
        assertEquals(Map.of(), fautes(touche), "sur un contrôle à la touche");

        JsonObject dixSept = compense();
        dixSept.addProperty("schema", 17);
        assertEquals(java.util.Set.of("$.seats[0].axes[3].mode", "$.seats[0].axes[3].reset"), fautes(dixSept).keySet());
    }

    @Test
    @DisplayName("T-1185 : ses refus nommés")
    void compensationRefusee() {
        String at = "$.seats[0].axes[3]";
        JsonObject seule = compense();
        axe(seule, 0, 3).addProperty("target", "yaw");
        attendu(seule, at + ".target", "rien ne mène « yaw »");
        JsonObject gaz = compense();
        axe(gaz, 0, 3).addProperty("target", "throttle");
        axe(gaz, 0, 3).addProperty("min", 0);
        attendu(gaz, at + ".target", "deux sens");
        JsonObject retour = compense();
        axe(retour, 0, 3).addProperty("return_rate", 1);
        attendu(retour, at + ".return_rate", "ne vaut que");
        JsonObject lente = compense();
        axe(lente, 0, 3).remove("rate");
        attendu(lente, at + ".rate", "demande « rate »");
        JsonObject prise = compense();
        axe(prise, 0, 3).addProperty("reset", 3);
        attendu(prise, at + ".reset", "déjà employée");
        JsonObject deux = compense();
        JsonObject seconde = axe(deux, 0, 3).deepCopy();
        seconde.addProperty("name", "autre");
        seconde.addProperty("up", 12);
        seconde.addProperty("down", 13);
        seconde.addProperty("reset", 14);
        siege(deux, 0).getAsJsonArray("axes").add(seconde);
        attendu(deux, "$.seats[0].axes[4].target", "déjà compensé");
        JsonObject levier = compense();
        axe(levier, 0, 0).addProperty("reset", 12);
        attendu(levier, "$.seats[0].axes[0].reset", "ne vaut que pour un axe « trim »");
        JsonObject souris = compense();
        for (String cle : new String[] {"up", "down", "reset", "rate"}) {
            axe(souris, 0, 3).remove(cle);
        }
        axe(souris, 0, 3).addProperty("source", "mouse_x");
        axe(souris, 0, 3).addProperty("sensitivity", 0.1);
        attendu(souris, at + ".source", "par ses commandes");
        JsonObject variable = compense();
        axe(variable, 0, 3).remove("target");
        axe(variable, 0, 3).addProperty("variable", "bras");
        assertTrue(fautes(variable).get(at + ".variable").contains("progressive"));
    }
}
