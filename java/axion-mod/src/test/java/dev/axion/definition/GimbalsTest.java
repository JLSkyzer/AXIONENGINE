package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.physics.GimbalSync;
import dev.axion.physics.SimCommandStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D5, A247 : la poussée vectorielle d'un propulseur, sa forme, et ce qui part au natif. */
class GimbalsTest {

    /** Un nœud sans rotation : l'axe du braquage reste celui que la definition déclare. */
    private static final List<Loads.Mount> DROIT = List.of(
            new Loads.Mount(0, new float[] {0f, 0f, 0f}, new float[] {0f, 0f, 0f, 1f}));

    /** La luge d'exemple au schéma 18, sa tuyère orientable par la direction. */
    private static JsonObject luge(int schema) throws IOException {
        Path fichier = Path.of(System.getProperty("axion.repo.dir"), "content", "examples", "axion", "definitions",
                "example", "jet_sled.json");
        JsonObject racine = JsonParser.parseString(Files.readString(fichier, StandardCharsets.UTF_8)).getAsJsonObject();
        racine.addProperty("schema", schema);
        JsonObject orientable = new JsonObject();
        orientable.addProperty("input", "steer");
        orientable.add("axis", JsonParser.parseString("[0, 1, 0]"));
        orientable.addProperty("gain", -1.0);
        orientable.addProperty("max_angle", 0.4);
        tuyere(racine).add("gimbal", orientable);
        return racine;
    }

    private static JsonObject tuyere(JsonObject racine) {
        return racine.getAsJsonObject("propulsion").getAsJsonArray("thrusters").get(0).getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-213 D5 : la poussée vectorielle se lit au schéma 18 ; un propulseur qui n'en déclare pas n'en a pas")
    void seLit() throws IOException {
        JsonObject racine = luge(18);
        assertTrue(DefinitionChecker.check(racine).isEmpty(), DefinitionChecker.check(racine).toString());
        List<Gimbals.Gimbal> lues = Gimbals.of(racine, List.of(DROIT.get(0), DROIT.get(0)));
        assertEquals(1, lues.size(), "le propulseur de lacet n'en déclare pas");
        Gimbals.Gimbal gimbal = lues.get(0);
        assertEquals(0, gimbal.thruster());
        assertEquals(1, gimbal.input());
        assertArrayEquals(new float[] {0f, 1f, 0f}, gimbal.axis(), 1.0e-6f);
        assertEquals(-1f, gimbal.gain());
        assertEquals(0.4f, gimbal.maxAngle());
        assertTrue(Gimbals.of(racine, List.of()).isEmpty(), "sans node résolu, rien ne part");
    }

    @Test
    @DisplayName("ADR-213 D5 : l'axe du braquage suit la rotation du node qui porte le propulseur")
    void axeDansLeCorps() throws IOException {
        // Un node tourné d'un quart de tour autour de Z : son +Y devient −X dans le corps.
        float s = (float) Math.sqrt(0.5);
        Loads.Mount tourne = new Loads.Mount(0, new float[] {0f, 0f, 0f}, new float[] {0f, 0f, s, s});
        Gimbals.Gimbal gimbal = Gimbals.of(luge(18), List.of(tourne, tourne)).get(0);
        assertArrayEquals(new float[] {-1f, 0f, 0f}, gimbal.axis(), 1.0e-5f);
    }

    @Test
    @DisplayName("ADR-213 D5 : une entrée inconnue, un axe nul, un angle hors bornes, un gain hors bornes se refusent ; le 17 ne les connaît pas")
    void refus() throws IOException {
        JsonObject inconnue = luge(18);
        tuyere(inconnue).getAsJsonObject("gimbal").addProperty("input", "volant");
        assertFalse(DefinitionChecker.check(inconnue).isEmpty());
        JsonObject nul = luge(18);
        tuyere(nul).getAsJsonObject("gimbal").add("axis", JsonParser.parseString("[0, 0, 0]"));
        assertFalse(DefinitionChecker.check(nul).isEmpty());
        JsonObject grand = luge(18);
        tuyere(grand).getAsJsonObject("gimbal").addProperty("max_angle", 2.0);
        assertFalse(DefinitionChecker.check(grand).isEmpty());
        JsonObject fort = luge(18);
        tuyere(fort).getAsJsonObject("gimbal").addProperty("gain", 1.5);
        assertFalse(DefinitionChecker.check(fort).isEmpty());
        JsonObject sans = luge(18);
        tuyere(sans).getAsJsonObject("gimbal").remove("max_angle");
        assertFalse(DefinitionChecker.check(sans).isEmpty(), "l'angle maximal se déclare");
        assertFalse(DefinitionChecker.check(luge(17)).isEmpty(), "au schéma 17, gimbal est une clé inconnue");
    }

    @Test
    @DisplayName("ADR-213 D5 : SET_GIMBALS, opcode 97, 12 octets puis 24 par entrée ; ne repart qu'au changement")
    void octetsEtEnvoi() throws IOException {
        List<Gimbals.Gimbal> lues = Gimbals.of(luge(18), List.of(DROIT.get(0), DROIT.get(0)));
        SimCommandStream out = new SimCommandStream();
        out.setGimbals(3, 1, lues);
        ByteBuffer octets = ByteBuffer.wrap(out.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        int at = SimCommandStream.STREAM_HEADER_BYTES;
        assertEquals(97, octets.getInt(at));
        assertEquals(SimCommandStream.SET_GIMBALS_BYTES + SimCommandStream.GIMBAL_BYTES, octets.getInt(at + 4));
        int entree = at + 8 + SimCommandStream.SET_GIMBALS_BYTES;
        assertEquals(0, octets.getShort(entree));
        assertEquals(1, octets.get(entree + 2));
        assertEquals(0f, octets.getFloat(entree + 4));
        assertEquals(1f, octets.getFloat(entree + 8));
        assertEquals(0f, octets.getFloat(entree + 12));
        assertEquals(-1f, octets.getFloat(entree + 16));
        assertEquals(0.4f, octets.getFloat(entree + 20));

        GimbalSync sync = new GimbalSync();
        assertEquals(0, compte(sync, Map.of(3, List.of())), "un corps neuf sans braquage : rien");
        assertEquals(1, compte(sync, Map.of(3, lues)));
        assertEquals(0, compte(sync, Map.of(3, lues)));
        sync.forget(3);
        assertEquals(1, compte(sync, Map.of(3, lues)), "un corps refait la reçoit");
    }

    private static int compte(GimbalSync sync, Map<Integer, List<Gimbals.Gimbal>> gimbals) {
        SimCommandStream out = new SimCommandStream();
        sync.encode(gimbals, 1, out);
        return out.count();
    }
}
