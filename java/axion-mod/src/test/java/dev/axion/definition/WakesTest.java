package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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

/** ADR-214 D8 : le sillage d'un véhicule qui traîne, sa forme et ce qui part au natif. */
class WakesTest {

    /** La luge d'exemple au schéma 18, son sillage déclaré. */
    private static JsonObject luge() throws IOException {
        Path fichier = Path.of(System.getProperty("axion.repo.dir"), "content", "examples", "axion", "definitions",
                "example", "jet_sled.json");
        JsonObject racine = JsonParser.parseString(Files.readString(fichier, StandardCharsets.UTF_8)).getAsJsonObject();
        racine.addProperty("schema", 18);
        aero(racine).add("wake", JsonParser.parseString("""
                {"length": 20, "radius": 2.5, "reduction": 0.4, "downforce": 0.5}"""));
        return racine;
    }

    private static JsonObject aero(JsonObject racine) {
        if (!(racine.get("aero") instanceof JsonObject aero)) {
            JsonObject neuf = new JsonObject();
            racine.add("aero", neuf);
            return neuf;
        }
        return aero;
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
    @DisplayName("ADR-214 D8 : le sillage se lit au schéma 18 et se juge")
    void seLitEtSeJuge() throws IOException {
        JsonObject racine = luge();
        assertEquals(List.of(), fautes(racine));
        assertEquals(20.0, Wakes.of(racine).get("length").getAsDouble());
        // Avant le schéma 18, rien n'est lu.
        racine.addProperty("schema", 17);
        assertNull(Wakes.of(racine));
        assertFalse(fautes(racine).isEmpty(), "au schéma 17, wake est une clé inconnue");

        for (String champ : List.of("length", "radius")) {
            JsonObject trop = luge();
            aero(trop).getAsJsonObject("wake").addProperty(champ, 1.0e3);
            assertFalse(fautes(trop).isEmpty(), champ + " au-delà de sa borne");
            JsonObject negatif = luge();
            aero(negatif).getAsJsonObject("wake").addProperty(champ, -1);
            assertFalse(fautes(negatif).isEmpty(), champ + " négatif");
        }
        for (String champ : List.of("reduction", "downforce")) {
            JsonObject trop = luge();
            aero(trop).getAsJsonObject("wake").addProperty(champ, 1.5);
            assertFalse(fautes(trop).isEmpty(), champ + " au-delà de 1");
        }
    }

    @Test
    @DisplayName("ADR-214 D8 : la section part à la disposition du natif, 4 octets puis 16")
    void octets() throws IOException {
        JsonObject racine = luge();
        String vehicule = rust("ax-model", "src", "dm", "vehicle.rs");
        assertEquals(Wakes.WAKE_BYTES, constante(vehicule, "WakeDesc", "BYTES"));
        assertEquals(Wakes.HEADER_BYTES, constante(vehicule, "WakeDesc", "HEADER_BYTES"));
        assertTrue(vehicule.contains("pub const MAX_LENGTH: f32 = " + (int) Wakes.MAX_LENGTH + ".0;"));
        assertTrue(vehicule.contains("pub const MAX_RADIUS: f32 = " + (int) Wakes.MAX_RADIUS + ".0;"));
        assertTrue(vehicule.contains("pub const DEFAULT_REDUCTION: f32 = " + Wakes.DEFAULT_REDUCTION + ";"));
        assertEquals(Wakes.HEADER_BYTES + Wakes.WAKE_BYTES, Wakes.size(racine));
        ByteBuffer out = ByteBuffer.allocate(Wakes.size(racine)).order(ByteOrder.LITTLE_ENDIAN);
        Wakes.write(racine, out);
        assertEquals(out.capacity(), out.position());
        assertEquals(1, out.getShort(0));
        assertEquals(20f, out.getFloat(4));
        assertEquals(2.5f, out.getFloat(8));
        assertEquals(0.4f, out.getFloat(12));
        assertEquals(0.5f, out.getFloat(16));
        // Sans sillage : l'en-tête seul ; une réduction absente prend la valeur de départ.
        JsonObject nu = luge();
        aero(nu).remove("wake");
        assertEquals(Wakes.HEADER_BYTES, Wakes.size(nu));
        JsonObject partiel = luge();
        aero(partiel).add("wake", JsonParser.parseString("{\"length\": 10}"));
        ByteBuffer lu = ByteBuffer.allocate(Wakes.size(partiel)).order(ByteOrder.LITTLE_ENDIAN);
        Wakes.write(partiel, lu);
        assertEquals(10f, lu.getFloat(4));
        assertEquals(0f, lu.getFloat(8), "le rayon est tiré de l'emprise par le natif");
        assertEquals((float) Wakes.DEFAULT_REDUCTION, lu.getFloat(12));
    }
}
