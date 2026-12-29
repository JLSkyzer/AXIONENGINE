package dev.axion.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * AXION ne fournit aucune touche : celles de l'addon témoin sont son exemple de câblage, et gardent ce que le moteur
 * jugeait des siennes — seize commandes chacune sur sa touche, aucune prise par le jeu ni par une autre, tangage, roulis
 * et lacet au pavé numérique, un libellé en français et en anglais pour chacune. L'addon est un mod Forge à part, que
 * ce module ne charge pas : le test lit ses sources, comme {@code RenderPassConfigKeysTest} lit celles du rendu.
 */
class AddonTemoinKeysTest {

    /** Les touches de conduite du jeu : déplacement, saut, descente, course. */
    private static final Set<String> CONDUITE = Set.of("W", "A", "S", "D", "SPACE", "LEFT_SHIFT", "LEFT_CONTROL", "UP",
            "DOWN", "LEFT", "RIGHT");

    /**
     * Les touches que Minecraft 1.20.1 prend par défaut en jeu ({@code net.minecraft.client.Options}), hors celles de
     * conduite et les chiffres de la barre d'objets, puis celles qu'il lit sans les déclarer.
     */
    private static final Set<String> JEU = Set.of("E", "F", "Q", "T", "P", "L", "C", "X", "SLASH", "TAB", "ESCAPE",
            "ENTER", "F1", "F2", "F3", "F5", "F11");

    private static final List<String> COMMANDES = List.of("G", "H", "J", "K", "Y", "U", "B", "N", "PAGE_UP", "PAGE_DOWN",
            "HOME", "END", "INSERT", "DELETE", "O", "I");

    private static final Pattern CLE = Pattern.compile(
            "public static final KeyMapping ([A-Z0-9_]+) = key\\(\"([a-z0-9_]+)\", GLFW\\.GLFW_KEY_([A-Z0-9_]+)\\);");

    private static Path addon() {
        String repo = System.getProperty("axion.repo.dir");
        assertNotNull(repo, "axion.repo.dir non fourni par le build");
        return Path.of(repo, "java", "addon-temoin", "src", "main");
    }

    private static String source() throws IOException {
        return Files.readString(addon().resolve("java/com/example/addon/ExampleKeys.java"), StandardCharsets.UTF_8);
    }

    /** {@return nom de constante, puis (nom de la touche, touche par défaut) de chaque clé que {@code key(...)} déclare} */
    private static Map<String, String[]> cles() throws IOException {
        Map<String, String[]> keys = new LinkedHashMap<>();
        Matcher matcher = CLE.matcher(source());
        while (matcher.find()) {
            keys.put(matcher.group(1), new String[] {matcher.group(2), matcher.group(3)});
        }
        return keys;
    }

    @Test
    @DisplayName("T-1184 : seize commandes, chacune sur sa touche, aucune prise par le jeu ni par une autre de l'addon")
    void commandes() throws IOException {
        Map<String, String[]> keys = cles();
        Set<String> prises = new HashSet<>();
        keys.forEach((constante, cle) -> {
            if (!constante.startsWith("COMMAND_")) {
                assertTrue(prises.add(cle[1]), constante + " prend une touche déjà prise");
            }
        });
        for (int rank = 0; rank < 16; rank++) {
            String[] cle = keys.get("COMMAND_" + (rank + 1));
            assertNotNull(cle, "COMMAND_" + (rank + 1));
            assertEquals("command_" + (rank + 1), cle[0]);
            assertEquals(COMMANDES.get(rank), cle[1], cle[0]);
            assertFalse(CONDUITE.contains(cle[1]) || JEU.contains(cle[1]), cle[0] + " prend une touche du jeu");
            assertTrue(prises.add(cle[1]), cle[0] + " prend une touche déjà prise");
        }
        assertTrue(source().contains("COMMANDS = List.of(COMMAND_1, COMMAND_2, COMMAND_3, COMMAND_4, COMMAND_5,"),
                "COMMANDS liste les seize dans l'ordre");
        Matcher liste = Pattern.compile("COMMANDS = List\\.of\\(([^;]*)\\);").matcher(source());
        assertTrue(liste.find());
        List<String> attendu = new ArrayList<>();
        for (int n = 1; n <= 16; n++) {
            attendu.add("COMMAND_" + n);
        }
        assertEquals(attendu, List.of(liste.group(1).replaceAll("\\s+", "").split(",")));
    }

    @Test
    @DisplayName("tangage, roulis, lacet, regard libre et souris : au pavé numérique et sur des touches que le jeu laisse libres")
    void sansConflit() throws IOException {
        Map<String, String[]> keys = cles();
        Map<String, String> attendues = Map.of("PITCH_UP", "KP_2", "PITCH_DOWN", "KP_8", "ROLL_LEFT", "KP_4",
                "ROLL_RIGHT", "KP_6", "YAW_LEFT", "KP_7", "YAW_RIGHT", "KP_9", "FREE_LOOK", "LEFT_ALT", "MOUSE_MODE", "Z",
                "MOUSE_CENTER", "V");
        Set<String> prises = new HashSet<>(COMMANDES);
        prises.add(keys.get("GEAR_UP")[1]);
        prises.add(keys.get("GEAR_DOWN")[1]);
        assertEquals("R", keys.get("GEAR_UP")[1]);
        assertEquals("F", keys.get("GEAR_DOWN")[1]);
        attendues.forEach((constante, touche) -> {
            String[] cle = keys.get(constante);
            assertNotNull(cle, constante);
            assertEquals(touche, cle[1], constante);
            assertFalse(CONDUITE.contains(touche), constante + " prend une touche de conduite");
            assertFalse(JEU.contains(touche), constante + " prend une touche du jeu");
            assertTrue(prises.add(touche), constante + " prend une touche déjà prise");
        });
    }

    @Test
    @DisplayName("chaque touche de l'addon est déclarée au jeu, et a son libellé en français et en anglais")
    void libelles() throws IOException {
        String source = source();
        Map<String, String[]> keys = cles();
        List<String> noms = new ArrayList<>();
        keys.values().forEach(cle -> noms.add("key.example_addon." + cle[0]));
        // Les touches de la souris, que key(...) ne construit pas.
        Matcher souris = Pattern.compile("new KeyMapping\\(\"(key\\.example_addon\\.[a-z0-9_]+)\"").matcher(source);
        while (souris.find()) {
            noms.add(souris.group(1));
        }
        assertEquals(16 + 2 + 6 + 3 + 2, noms.size(), "toutes les touches de l'addon : " + noms);
        keys.keySet().stream().filter(constante -> !constante.startsWith("COMMAND_")).forEach(constante ->
                assertTrue(source.contains("event.register(" + constante + ");"), constante + " n'est pas déclarée"));
        assertTrue(source.contains("COMMANDS.forEach(event::register);"));
        assertTrue(source.contains("event.register(GEAR_UP_BUTTON);") && source.contains("event.register(GEAR_DOWN_BUTTON);"));
        for (String langue : new String[] {"fr_fr", "en_us"}) {
            JsonObject libelles = JsonParser.parseString(Files.readString(
                    addon().resolve("resources/assets/example_addon/lang/" + langue + ".json"), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            for (String nom : noms) {
                assertTrue(libelles.has(nom), langue + " : " + nom);
            }
            assertTrue(libelles.has("key.categories.example_addon"), langue + " : la catégorie");
        }
    }
}
