package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.physics.PropellerSync;
import dev.axion.physics.SimCommandStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-214 D5 : le rotor et la courbe d'entrée d'un propulseur, leur forme, ce qui part au natif. */
class RotorsTest {

    /** La luge d'exemple au schéma 18, sa tuyère devenue un rotor mené par l'arbre d'un disque de 6 blocs. */
    private static JsonObject helico() throws IOException {
        Path fichier = Path.of(System.getProperty("axion.repo.dir"), "content", "examples", "axion", "definitions",
                "example", "jet_sled.json");
        JsonObject racine = JsonParser.parseString(Files.readString(fichier, StandardCharsets.UTF_8)).getAsJsonObject();
        racine.addProperty("schema", 18);
        JsonObject tuyere = tuyere(racine);
        tuyere.addProperty("medium", "air");
        tuyere.addProperty("diameter", 6.0);
        tuyere.add("inlet_curve", JsonParser.parseString("[[0, 0.2], [40, 1.0]]"));
        tuyere.add("rotor", JsonParser.parseString("""
                {"max_tilt": 8,
                 "cyclic": {"pitch": {"gain": -1.0}, "roll": {"source": "vehicle.steer"}},
                 "ground_effect": [[1.0, 1.3], [5.0, 1.0]]}"""));
        return racine;
    }

    private static JsonObject tuyere(JsonObject racine) {
        return racine.getAsJsonObject("propulsion").getAsJsonArray("thrusters").get(0).getAsJsonObject();
    }

    private static JsonObject rotor(JsonObject racine) {
        return tuyere(racine).getAsJsonObject("rotor");
    }

    @Test
    @DisplayName("ADR-214 D5 : le rotor se lit au schéma 18, l'inclinaison part en tangente, une source pose un drapeau")
    void seLit() throws IOException {
        JsonObject racine = helico();
        assertTrue(DefinitionChecker.check(racine).isEmpty(), DefinitionChecker.check(racine).toString());
        List<Rotors.Rotor> rotors = Rotors.of(racine);
        assertEquals(1, rotors.size());
        Rotors.Rotor rotor = rotors.get(0);
        assertEquals((float) StrictMath.tan(StrictMath.toRadians(8.0)), rotor.tiltSlope());
        assertEquals(-1f, rotor.pitchGain());
        assertEquals(Rotors.ROLL_SOURCE, rotor.flags());
        assertEquals("vehicle.steer", rotor.rollSource());
        assertArrayEquals(new float[][] {{1f, 1.3f}, {5f, 1f}}, rotor.ground());
        assertArrayEquals(new float[][] {{0f, 0.2f}, {40f, 1f}}, rotor.inlet());
        // Sans rien déclaré, rien n'est lu.
        JsonObject nu = helico();
        tuyere(nu).remove("rotor");
        tuyere(nu).remove("inlet_curve");
        assertEquals(List.of(), Rotors.of(nu));
        // Un cyclique sans bloc par axe suit l'entrée du conducteur, gain 1.
        JsonObject defaut = helico();
        rotor(defaut).remove("cyclic");
        Rotors.Rotor suit = Rotors.of(defaut).get(0);
        assertEquals(1f, suit.pitchGain());
        assertEquals(1f, suit.rollGain());
        assertEquals(0, suit.flags());
    }

    @Test
    @DisplayName("ADR-214 D5 : la commande d'un cyclique à source se lit, bornée ; une source illisible compte pour zéro")
    void litSesSources() throws IOException {
        List<Rotors.Rotor> rotors = Rotors.of(helico());
        List<Rotors.Rotor> lus = Rotors.commanded(rotors, source -> 3.0);
        assertEquals(1f, lus.get(0).rollCommand(), "bornée à 1");
        assertEquals(0f, lus.get(0).pitchCommand(), "le tangage suit l'entrée, pas une source");
        assertEquals(0f, Rotors.commanded(rotors, source -> Double.NaN).get(0).rollCommand());
        assertEquals(0f, Rotors.commanded(rotors, source -> {
            throw new IllegalArgumentException("inconnue");
        }).get(0).rollCommand());
    }

    @Test
    @DisplayName("ADR-214 D5 : chaque faute du rotor est refusée et nommée")
    void refus() throws IOException {
        JsonObject sansDisque = helico();
        tuyere(sansDisque).remove("diameter");
        assertFalse(DefinitionChecker.check(sansDisque).isEmpty(), "un rotor déclare son disque");

        JsonObject droit = helico();
        rotor(droit).addProperty("autorotation", 20.0);
        assertFalse(DefinitionChecker.check(droit).isEmpty(), "l'autorotation est celle d'un arbre");
        // Sur un propulseur d'arbre, le rotor ne refuse plus l'autorotation (les autres refus de l'arbre sont ailleurs).
        tuyere(droit).addProperty("drive", "shaft");
        List<String> fautes = new java.util.ArrayList<>();
        Rotors.check(droit, (chemin, motif) -> fautes.add(chemin + " : " + motif));
        assertTrue(fautes.isEmpty(), fautes.toString());

        JsonObject deux = helico();
        rotor(deux).getAsJsonObject("cyclic").getAsJsonObject("roll").addProperty("gain", 1.0);
        assertFalse(DefinitionChecker.check(deux).isEmpty(), "un gain ou une source, pas les deux");

        JsonObject boucle = helico();
        rotor(boucle).getAsJsonObject("cyclic").getAsJsonObject("roll")
                .addProperty("source", "thruster.tuyere.tilt_pitch");
        List<String> sansFin = new java.util.ArrayList<>();
        Rotors.check(boucle, (chemin, motif) -> sansFin.add(chemin));
        assertEquals(List.of("$.propulsion.thrusters[0].rotor.cyclic.roll.source"), sansFin,
                "T-1187 : une inclinaison ne commande pas une inclinaison");

        JsonObject sansTilt = helico();
        rotor(sansTilt).remove("max_tilt");
        assertFalse(DefinitionChecker.check(sansTilt).isEmpty(), "un cyclique déclare son inclinaison");

        JsonObject trop = helico();
        rotor(trop).addProperty("max_tilt", 60);
        assertFalse(DefinitionChecker.check(trop).isEmpty(), "45° au plus");

        JsonObject decroit = helico();
        rotor(decroit).add("ground_effect", JsonParser.parseString("[[3.0, 1.2], [1.0, 1.0]]"));
        assertFalse(DefinitionChecker.check(decroit).isEmpty(), "des hauteurs croissantes");

        JsonObject negatif = helico();
        rotor(negatif).add("ground_effect", JsonParser.parseString("[[-1.0, 1.2]]"));
        assertFalse(DefinitionChecker.check(negatif).isEmpty(), "une hauteur positive");

        JsonObject fort = helico();
        tuyere(fort).add("inlet_curve", JsonParser.parseString("[[0, 9.0]]"));
        assertFalse(DefinitionChecker.check(fort).isEmpty(), "un facteur de 4 au plus");

        JsonObject longue = helico();
        JsonArray points = new JsonArray();
        for (int i = 0; i <= Rotors.CURVE_POINTS; i++) {
            points.add(JsonParser.parseString("[" + i + ", 1.0]"));
        }
        tuyere(longue).add("inlet_curve", points);
        assertFalse(DefinitionChecker.check(longue).isEmpty(), "six points au plus");

        JsonObject ancien = helico();
        ancien.addProperty("schema", 17);
        assertFalse(DefinitionChecker.check(ancien).isEmpty(), "au schéma 17, le rotor est une clé inconnue");
    }

    private static String rust() throws IOException {
        return Files.readString(Path.of(System.getProperty("axion.crates.dir"), "ax-model", "src", "dm", "commands.rs"),
                StandardCharsets.UTF_8);
    }

    private static int constante(String rust, String type, String nom) {
        Matcher m = Pattern.compile("impl " + type + " \\{[^}]*?pub const " + nom + ": usize = (\\d+);").matcher(rust);
        assertTrue(m.find(), type + "::" + nom);
        return Integer.parseInt(m.group(1));
    }

    @Test
    @DisplayName("ADR-214 D5 : SET_ROTORS, opcode 73, 12 octets puis 128 par rotor, à la disposition du natif")
    void octets() throws IOException {
        SimCommandStream out = new SimCommandStream();
        out.setRotors(3, 1, Rotors.of(helico()));
        ByteBuffer octets = ByteBuffer.wrap(out.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        int at = SimCommandStream.STREAM_HEADER_BYTES;
        assertEquals(73, octets.getInt(at));
        assertEquals(SimCommandStream.SET_ROTORS_BYTES + SimCommandStream.ROTOR_BYTES, octets.getInt(at + 4));
        int entree = at + 8 + SimCommandStream.SET_ROTORS_BYTES;
        assertEquals(0, octets.getShort(entree), "rang");
        assertEquals(2, octets.get(entree + 2), "points de l'effet de sol");
        assertEquals(2, octets.get(entree + 3), "points de la courbe d'entrée");
        assertEquals(Rotors.ROLL_SOURCE, octets.getInt(entree + 4));
        assertEquals((float) StrictMath.tan(StrictMath.toRadians(8.0)), octets.getFloat(entree + 8));
        assertEquals(-1f, octets.getFloat(entree + 16), "gain de tangage");
        assertEquals(1f, octets.getFloat(entree + 32), "premier point du sol : la hauteur");
        assertEquals(1.3f, octets.getFloat(entree + 36));
        assertEquals(0f, octets.getFloat(entree + 80), "première vitesse de l'entrée");
        assertEquals(0.2f, octets.getFloat(entree + 84));
        assertEquals(0f, octets.getFloat(entree + 32 + 2 * 8), "le reste de la courbe à zéro");
        String rust = rust();
        assertTrue(rust.contains("pub const SET_ROTORS: u32 = " + SimCommandStream.OP_SET_ROTORS + ";"));
        assertEquals(SimCommandStream.SET_ROTORS_BYTES, constante(rust, "SetRotors", "BYTES"));
        assertEquals(SimCommandStream.ROTOR_BYTES, constante(rust, "RotorEntry", "BYTES"));
        assertTrue(rust.contains("pub const ROTOR_CURVE_POINTS: usize = " + Rotors.CURVE_POINTS + ";"));
        assertThrows(IllegalArgumentException.class, () -> new SimCommandStream().setRotors(3, 1,
                java.util.Collections.nCopies(SimCommandStream.MAX_PROPELLERS + 1, Rotors.of(helico()).get(0))));
    }

    @Test
    @DisplayName("ADR-214 D5 : un rotor ne repart qu'au changement, et une commande de source qui change le renvoie")
    void neRepartQuAuChangement() throws IOException {
        PropellerSync sync = new PropellerSync();
        List<Rotors.Rotor> rotors = Rotors.of(helico());
        SimCommandStream premier = new SimCommandStream();
        sync.encodeRotors(Map.of(4, rotors), 1, premier);
        assertTrue(premier.toBytes().length > SimCommandStream.STREAM_HEADER_BYTES);
        SimCommandStream meme = new SimCommandStream();
        sync.encodeRotors(Map.of(4, rotors), 1, meme);
        assertEquals(SimCommandStream.STREAM_HEADER_BYTES, meme.toBytes().length, "rien de nouveau, rien d'envoyé");
        SimCommandStream commande = new SimCommandStream();
        sync.encodeRotors(Map.of(4, Rotors.commanded(rotors, source -> 0.5)), 1, commande);
        assertTrue(commande.toBytes().length > SimCommandStream.STREAM_HEADER_BYTES, "la commande a changé");
        sync.forget(4);
        SimCommandStream refait = new SimCommandStream();
        sync.encodeRotors(Map.of(4, rotors), 1, refait);
        assertTrue(refait.toBytes().length > SimCommandStream.STREAM_HEADER_BYTES, "un corps refait reçoit tout de nouveau");
    }
}
