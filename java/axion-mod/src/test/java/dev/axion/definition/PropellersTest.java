package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-213 D4 : l'hélice d'un propulseur, sa forme, et ce qui part au natif. */
class PropellersTest {

    /** La luge d'exemple au schéma 18, sa tuyère mise à l'eau. */
    private static JsonObject luge(int schema) throws IOException {
        Path fichier = Path.of(System.getProperty("axion.repo.dir"), "content", "examples", "axion", "definitions",
                "example", "jet_sled.json");
        JsonObject racine = JsonParser.parseString(Files.readString(fichier, StandardCharsets.UTF_8)).getAsJsonObject();
        racine.addProperty("schema", schema);
        JsonObject tuyere = racine.getAsJsonObject("propulsion").getAsJsonArray("thrusters").get(0).getAsJsonObject();
        tuyere.addProperty("medium", "water");
        tuyere.addProperty("diameter", 0.35);
        tuyere.addProperty("advance_speed", 6.0);
        tuyere.addProperty("reaction_torque", -40.0);
        return racine;
    }

    private static JsonObject tuyere(JsonObject racine) {
        return racine.getAsJsonObject("propulsion").getAsJsonArray("thrusters").get(0).getAsJsonObject();
    }

    @Test
    @DisplayName("ADR-213 D4 : l'hélice se lit au schéma 18 ; un propulseur qui n'en déclare rien n'en a pas")
    void seLit() throws IOException {
        JsonObject racine = luge(18);
        assertTrue(DefinitionChecker.check(racine).isEmpty(), DefinitionChecker.check(racine).toString());
        List<Propellers.Propeller> helices = Propellers.of(racine);
        assertEquals(List.of(new Propellers.Propeller(0, 1, 0.35f, 6f, -40f, 0f)), helices,
                "le propulseur de lacet, sans hélice, reste à ADR-204");
    }

    @Test
    @DisplayName("ADR-213 D4 : un milieu inconnu, une avance négative, un couple hors bornes se refusent ; le 17 ne les connaît pas")
    void refus() throws IOException {
        JsonObject lave = luge(18);
        tuyere(lave).addProperty("medium", "lava");
        assertFalse(DefinitionChecker.check(lave).isEmpty());
        JsonObject recul = luge(18);
        tuyere(recul).addProperty("advance_speed", -1);
        assertFalse(DefinitionChecker.check(recul).isEmpty());
        JsonObject couple = luge(18);
        tuyere(couple).addProperty("reaction_torque", 2.0e6);
        assertFalse(DefinitionChecker.check(couple).isEmpty());
        assertFalse(DefinitionChecker.check(luge(17)).isEmpty(), "au schéma 17, l'hélice est une clé inconnue");
    }

    @Test
    @DisplayName("ADR-213 D4 : SET_PROPELLERS, opcode 56, 12 octets puis 20 par hélice ; ne repart qu'au changement")
    void octetsEtEnvoi() throws IOException {
        List<Propellers.Propeller> helices = Propellers.of(luge(18));
        SimCommandStream out = new SimCommandStream();
        out.setPropellers(3, 1, helices);
        ByteBuffer octets = ByteBuffer.wrap(out.toBytes()).order(ByteOrder.LITTLE_ENDIAN);
        int at = SimCommandStream.STREAM_HEADER_BYTES;
        assertEquals(56, octets.getInt(at));
        assertEquals(SimCommandStream.SET_PROPELLERS_BYTES + SimCommandStream.PROPELLER_BYTES, octets.getInt(at + 4));
        int entree = at + 8 + SimCommandStream.SET_PROPELLERS_BYTES;
        assertEquals(0, octets.getShort(entree));
        assertEquals(1, octets.get(entree + 2));
        assertEquals(0.35f, octets.getFloat(entree + 4));
        assertEquals(6f, octets.getFloat(entree + 8));
        assertEquals(-40f, octets.getFloat(entree + 12));

        PropellerSync sync = new PropellerSync();
        assertEquals(0, compte(sync, Map.of(3, List.of())), "un corps neuf sans hélice : rien");
        assertEquals(1, compte(sync, Map.of(3, helices)));
        assertEquals(0, compte(sync, Map.of(3, helices)));
        sync.forget(3);
        assertEquals(1, compte(sync, Map.of(3, helices)), "un corps refait les reçoit");
    }

    private static int compte(PropellerSync sync, Map<Integer, List<Propellers.Propeller>> helices) {
        SimCommandStream out = new SimCommandStream();
        sync.encode(helices, 1, out);
        return out.count();
    }
}
