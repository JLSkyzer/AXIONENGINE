package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-192 D11 : les textes du diagnostic existent en français et en anglais, avec les mêmes arguments. */
class TextsTest {

    private static final Pattern ARGUMENT = Pattern.compile("%(\\d+\\$)?s|%%");

    private static Map<String, String> diagnostics(String language) throws Exception {
        try (Reader reader = new InputStreamReader(
                TextsTest.class.getResourceAsStream("/assets/axion/lang/" + language + ".json"),
                StandardCharsets.UTF_8)) {
            JsonObject table = JsonParser.parseReader(reader).getAsJsonObject();
            Map<String, String> found = new TreeMap<>();
            table.entrySet().stream()
                    .filter(entry -> entry.getKey().startsWith("axion.diag."))
                    .forEach(entry -> found.put(entry.getKey(), entry.getValue().getAsString()));
            return found;
        }
    }

    private static List<String> arguments(String pattern) {
        List<String> found = new ArrayList<>();
        Matcher matcher = ARGUMENT.matcher(pattern);
        int rank = 0;
        while (matcher.find()) {
            if (!matcher.group().equals("%%")) {
                rank++;
                found.add(matcher.group(1) == null ? rank + "$" : matcher.group(1));
            }
        }
        found.sort(null);
        return found;
    }

    @Test
    @DisplayName("Chaque texte du diagnostic existe dans les deux langues, avec les mêmes arguments")
    void deuxLangues() throws Exception {
        Map<String, String> french = diagnostics("fr_fr");
        Map<String, String> english = diagnostics("en_us");
        assertTrue(french.size() > 40, french.keySet().toString());
        assertEquals(french.keySet(), english.keySet());
        french.forEach((key, pattern) -> {
            assertEquals(arguments(pattern), arguments(english.get(key)), key);
            // Minecraft ne lit que %s et %n$s : un autre signe % ferait écrire la clé à la place du texte.
            for (String text : List.of(pattern, english.get(key))) {
                assertTrue(!ARGUMENT.matcher(text).replaceAll("").contains("%"), key + " : " + text);
            }
        });
    }

    @Test
    @DisplayName("Une clé se lit, ses arguments posés ; une clé absente se refuse")
    void lecture() {
        assertEquals("TPS 20.0", Texts.FRENCH.get("axion.diag.overlay.tps", "20.0"));
        assertEquals("TPS ~14.3 (estimated)", Texts.of("en_us").get("axion.diag.overlay.tps_estimated", "14.3"));
        assertThrows(IllegalArgumentException.class, () -> Texts.FRENCH.get("axion.diag.absente"));
    }
}
