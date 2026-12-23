package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.physics.SimCommandStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-214 D6, D9 : la température du moteur et des propulseurs, l'aspiration, leur forme et ce qui part au natif. */
class ThermalsTest {

    /** La luge d'exemple au schéma 18, sa tuyère chaude et qui aspire. */
    private static JsonObject luge() throws IOException {
        Path fichier = Path.of(System.getProperty("axion.repo.dir"), "content", "examples", "axion", "definitions",
                "example", "jet_sled.json");
        JsonObject racine = JsonParser.parseString(Files.readString(fichier, StandardCharsets.UTF_8)).getAsJsonObject();
        racine.addProperty("schema", 18);
        tuyere(racine).add("thermal", JsonParser.parseString("""
                {"cooling": 40, "airflow_cooling": 0.05,
                 "heat": [[0, 0], [1, 30]],
                 "power": [[300, 1.0], [900, 0.8], [1300, 0.4]]}"""));
        tuyere(racine).add("intake", JsonParser.parseString("""
                {"length": 6, "half_angle": 30, "pull": 40, "radius": 1.2, "exhaust_speed": 25}"""));
        return racine;
    }

    private static JsonObject tuyere(JsonObject racine) {
        return racine.getAsJsonObject("propulsion").getAsJsonArray("thrusters").get(0).getAsJsonObject();
    }

    private static List<String> fautes(JsonObject racine) {
        List<String> out = new ArrayList<>();
        DefinitionChecker.check(racine).forEach(f -> out.add(f.toString()));
        return out;
    }

    private static String rust(String... chemin) throws IOException {
        return Files.readString(Path.of(System.getProperty("axion.crates.dir"), chemin), StandardCharsets.UTF_8);
    }

    private static int constante(String rust, String type, String nom) {
        Matcher m = Pattern.compile("impl " + type + " \\{[^}]*?pub const " + nom + ": usize = (\\d+);").matcher(rust);
        assertTrue(m.find(), type + "::" + nom);
        return Integer.parseInt(m.group(1));
    }

    @Test
    @DisplayName("ADR-214 D6 : la température d'un propulseur se lit au schéma 18, sa clé nomme le propulseur")
    void seLit() throws IOException {
        JsonObject racine = luge();
        assertEquals(List.of(), fautes(racine));
        List<Thermals.Thermal> lues = Thermals.of(racine);
        assertEquals(1, lues.size());
        Thermals.Thermal thermal = lues.get(0);
        assertEquals("thruster.tuyere", thermal.key());
        assertEquals(1, thermal.slot(), "le moteur est le rang 0, le premier propulseur le rang 1");
        assertEquals(40.0, thermal.cooling());
        assertArrayEquals(new float[][] {{0f, 0f}, {1f, 30f}}, thermal.heat());
        assertEquals(3, thermal.power().length);
        assertEquals(0, thermal.crank().length);
        assertEquals(List.of("thruster.tuyere"), Thermals.keys(racine));
        // Avant le schéma 18, rien n'est lu.
        racine.addProperty("schema", 17);
        assertEquals(List.of(), Thermals.of(racine));
    }

    @Test
    @DisplayName("ADR-214 D6 : chaque faute de la température est refusée")
    void refus() throws IOException {
        JsonObject sansTemps = luge();
        tuyere(sansTemps).getAsJsonObject("thermal").remove("cooling");
        assertFalse(fautes(sansTemps).isEmpty(), "le temps de retour vers l'air est obligatoire");

        JsonObject nul = luge();
        tuyere(nul).getAsJsonObject("thermal").addProperty("cooling", 0);
        assertFalse(fautes(nul).isEmpty(), "il est positif");

        JsonObject decroit = luge();
        tuyere(decroit).getAsJsonObject("thermal").add("power", JsonParser.parseString("[[900, 0.8], [300, 1.0]]"));
        assertFalse(fautes(decroit).isEmpty(), "des abscisses croissantes");

        JsonObject fort = luge();
        tuyere(fort).getAsJsonObject("thermal").add("power", JsonParser.parseString("[[300, 9.0]]"));
        assertFalse(fautes(fort).isEmpty(), "un facteur de 4 au plus");

        JsonObject demarreur = luge();
        tuyere(demarreur).getAsJsonObject("thermal").add("crank", JsonParser.parseString("[[280, 2.0]]"));
        assertFalse(fautes(demarreur).isEmpty(), "le démarreur est celui du moteur");

        JsonObject ancien = luge();
        ancien.addProperty("schema", 17);
        assertFalse(fautes(ancien).isEmpty(), "au schéma 17, thermal et intake sont des clés inconnues");
    }

    @Test
    @DisplayName("ADR-214 D6 : la section part à la disposition du natif, 4 octets puis 160 par température")
    void octets() throws IOException {
        JsonObject racine = luge();
        String vehicule = rust("ax-model", "src", "dm", "vehicle.rs");
        assertTrue(vehicule.contains("pub const BYTES: usize = 16 + 3 * ThermalTable::BYTES;"), "la taille d'une température");
        assertTrue(vehicule.contains("pub const THERMAL_POINTS: usize = " + Thermals.POINTS + ";"));
        assertTrue(vehicule.contains("pub const BYTES: usize = THERMAL_POINTS * 8;"));
        assertEquals(16 + 3 * Thermals.POINTS * 8, Thermals.THERMAL_BYTES);
        assertEquals(Thermals.HEADER_BYTES, constante(vehicule, "ThermalDesc", "HEADER_BYTES"));
        assertEquals(Thermals.HEADER_BYTES + Thermals.THERMAL_BYTES, Thermals.size(racine));
        ByteBuffer out = ByteBuffer.allocate(Thermals.size(racine)).order(ByteOrder.LITTLE_ENDIAN);
        Thermals.write(racine, out);
        assertEquals(out.capacity(), out.position());
        assertEquals(1, out.getShort(0));
        assertEquals(Thermals.TARGET_THRUSTER, out.get(4), "cible");
        assertEquals(0, out.get(5), "rang du propulseur");
        assertEquals(2, out.get(8), "points de heat");
        assertEquals(3, out.get(9), "points de power");
        assertEquals(0, out.get(10), "points de crank");
        assertEquals(40f, out.getFloat(12));
        assertEquals(0.05f, out.getFloat(16));
        assertEquals(1f, out.getFloat(20 + 8), "abscisse du second point de heat");
        assertEquals(30f, out.getFloat(20 + 12));
        JsonObject nu = luge();
        tuyere(nu).remove("thermal");
        assertEquals(Thermals.HEADER_BYTES, Thermals.size(nu), "sans température, l'en-tête seul");
    }

    @Test
    @DisplayName("ADR-214 D6, D7 : SET_TEMPERATURES, opcode 74, 12 octets puis les températures des enveloppes et des moteurs")
    void setTemperatures() throws IOException {
        SimCommandStream out = new SimCommandStream();
        out.setTemperatures(5, 2, new float[] {410f}, new float[] {300f, 650f});
        ByteBuffer octets = ByteBuffer.wrap(out.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        int at = SimCommandStream.STREAM_HEADER_BYTES;
        assertEquals(74, octets.getInt(at));
        assertEquals(SimCommandStream.SET_TEMPERATURES_BYTES + 12, octets.getInt(at + 4), "payload_len");
        assertEquals(5, octets.getInt(at + 8));
        assertEquals(2, octets.getInt(at + 12));
        assertEquals(1, octets.getShort(at + 16), "enveloppes");
        assertEquals(2, octets.getShort(at + 18), "températures");
        assertEquals(410f, octets.getFloat(at + 20));
        assertEquals(300f, octets.getFloat(at + 24));
        assertEquals(650f, octets.getFloat(at + 28));
        String commandes = rust("ax-model", "src", "dm", "commands.rs");
        assertTrue(commandes.contains("pub const SET_TEMPERATURES: u32 = " + SimCommandStream.OP_SET_TEMPERATURES + ";"));
        assertEquals(SimCommandStream.SET_TEMPERATURES_BYTES, constante(commandes, "SetTemperatures", "BYTES"));
        assertThrows(IllegalArgumentException.class,
                () -> new SimCommandStream().setTemperatures(5, 2, new float[0], new float[Thermals.MAX + 1]));
    }

    @Test
    @DisplayName("ADR-214 D9 : l'aspiration se lit, son axe est celui du propulseur, son rayon reste dans le cône")
    void aspiration() throws IOException {
        JsonObject racine = luge();
        List<Intakes.Intake> lues = Intakes.of(racine);
        assertEquals(1, lues.size());
        Intakes.Intake intake = lues.get(0);
        assertEquals("tuyere", intake.name());
        assertEquals("tuyere", intake.node(), "sans node, celui du propulseur");
        assertArrayEquals(new double[] {0, 0, -1}, intake.axis());
        assertEquals(6.0, intake.length());
        assertEquals(StrictMath.tan(StrictMath.toRadians(30.0)), intake.tanHalfAngle());
        assertEquals(25.0, intake.exhaustSpeed());
        assertEquals(List.of(), fautes(racine));

        JsonObject court = luge();
        tuyere(court).getAsJsonObject("intake").addProperty("radius", 7.0);
        assertFalse(fautes(court).isEmpty(), "le rayon passe la longueur du cône");

        JsonObject long_ = luge();
        tuyere(long_).getAsJsonObject("intake").addProperty("length", 40.0);
        assertFalse(fautes(long_).isEmpty(), "32 blocs au plus");

        JsonObject jet = luge();
        tuyere(jet).getAsJsonObject("intake").remove("exhaust_speed");
        assertEquals(Intakes.DEFAULT_EXHAUST_SPEED, Intakes.of(jet).get(0).exhaustSpeed());

        racine.addProperty("schema", 17);
        assertEquals(List.of(), Intakes.of(racine));
    }
}
