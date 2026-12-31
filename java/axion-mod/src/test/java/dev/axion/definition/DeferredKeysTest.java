package dev.axion.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-1643 (A419) : toute clé que le schéma accepte est lue par le code, ou différée et dite. Neuf clés étaient acceptées, publiées et
 * documentées sans que rien ne les lise ; aucun essai ne pouvait le voir, puisqu'une definition qui les portait se chargeait.
 */
class DeferredKeysTest {

    private static final Pattern WORD = Pattern.compile("\"([A-Za-z0-9_]+)\"");
    /** Les constantes d'une énumération : ce qui va de son accolade au premier point-virgule, ou à sa fin. */
    private static final Pattern ENUM = Pattern.compile("\\benum\\s+\\w+[^{;]*\\{([^;]*)");
    private static final Pattern CONSTANT = Pattern.compile("\\b([A-Z][A-Z0-9_]*)\\s*(?=[,(}]|$)");
    /** Une lettre cherchée dans un mot : {@code "rgb".indexOf(axis)} les lit toutes les trois. */
    private static final Pattern LETTERS = Pattern.compile("\"([a-z]+)\"\\.indexOf\\(");
    private static final Pattern COMMENT = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\n]*");

    /** Ceux qui écrivent toutes les clés sans en lire aucune : le schéma, cette table, et le constructeur généré du schéma. */
    private static final Set<String> WRITERS = Set.of("SchemaOne.java", "DeferredKeys.java", "DefinitionBuilder.java");

    /** Les mots écrits dans le code du moteur et de l'API, et leurs constantes d'énumération en minuscules. */
    private static Set<String> read() throws IOException {
        Set<String> words = new HashSet<>();
        Path api = Path.of(System.getProperty("axion.repo.dir"), "java", "axion-api", "src", "main", "java");
        for (Path root : List.of(Path.of(System.getProperty("axion.source.dir")), api)) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                    if (!WRITERS.contains(file.getFileName().toString())) {
                        read(Files.readString(file), words);
                    }
                }
            }
        }
        return words;
    }

    private static void read(String source, Set<String> words) {
        String text = COMMENT.matcher(source).replaceAll(" ");
        for (Matcher word = WORD.matcher(text); word.find(); ) {
            words.add(word.group(1));
        }
        for (Matcher letters = LETTERS.matcher(text); letters.find(); ) {
            letters.group(1).chars().forEach(letter -> words.add(String.valueOf((char) letter)));
        }
        for (Matcher body = ENUM.matcher(text); body.find(); ) {
            for (Matcher constant = CONSTANT.matcher(body.group(1)); constant.find(); ) {
                words.add(constant.group(1).toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    @Test
    @DisplayName("T-1643 : ce que l'essai tient pour lu — un mot, une constante, une lettre cherchée — et un commentaire, non")
    void ceQuiEstLu() {
        Set<String> words = new HashSet<>();
        read("""
                /** Clé "commentee". */
                enum Place { TOP_LEFT, TOP("haut"), BOTTOM; int rang; }
                static final int LARGEUR = 3; // "aparte"
                int i = "rgb".indexOf(axis) + root.get("lue").size();
                """, words);
        assertEquals(Set.of("top_left", "top", "haut", "bottom", "r", "g", "b", "rgb", "lue"), words);
    }

    private static void walk(SchemaNode node, String path, Set<String> read, Set<String> unread, Set<String> seen) {
        if (DeferredKeys.covers(path)) {
            return;
        }
        if (node instanceof SchemaNode.Obj object) {
            for (Map.Entry<String, SchemaNode.Field> field : object.fields().entrySet()) {
                String child = path.isEmpty() ? field.getKey() : path + "." + field.getKey();
                seen.add(child);
                if (!read.contains(field.getKey()) && !DeferredKeys.covers(child)) {
                    unread.add(child);
                }
                walk(field.getValue().node(), child, read, unread, seen);
            }
        } else if (node instanceof SchemaNode.Arr array) {
            walk(array.item(), path + "[]", read, unread, seen);
        } else if (node instanceof SchemaNode.Dict dict) {
            walk(dict.value(), path + ".*", read, unread, seen);
        } else if (node instanceof SchemaNode.Nullable nullable) {
            walk(nullable.node(), path, read, unread, seen);
        } else if (node instanceof SchemaNode.Text text && text.rule() instanceof SchemaNode.TextRule.OneOf words) {
            List<String> missing = new ArrayList<>();
            for (String word : words.values()) {
                if (!read.contains(word) && !DeferredKeys.covers(path + "=" + word)) {
                    missing.add(path + "=" + word);
                }
            }
            // Un choix a un cas par défaut, que le code ne nomme pas toujours ; un drapeau, dans une liste, n'en a pas.
            if (missing.size() > (path.endsWith("[]") ? 0 : 1)) {
                unread.addAll(missing);
            }
        }
    }

    @Test
    @DisplayName("T-1643 : toute clé du dernier schéma est lue par le code, ou différée à un jalon")
    void touteCleEstLueOuDifferee() throws IOException {
        Set<String> unread = new TreeSet<>();
        Set<String> seen = new TreeSet<>();
        walk(SchemaOne.rootOf(DefinitionRegistry.SCHEMA_TWENTY_TWO), "", read(), unread, seen);
        assertTrue(seen.size() > 400, "le parcours du schéma ne trouve plus ses clés : " + seen.size());
        assertEquals(Set.of(), unread, "acceptées par le schéma, lues par rien : les exécuter, ou les différer dans DeferredKeys");
    }

    @Test
    @DisplayName("T-1643 : une clé différée existe au schéma ; un jalon l'exécute, elle quitte la table")
    void uneCleDiffereeExiste() {
        Set<String> seen = new TreeSet<>();
        collect(SchemaOne.rootOf(DefinitionRegistry.SCHEMA_TWENTY_TWO), "", seen);
        for (DeferredKeys.Key key : DeferredKeys.KEYS) {
            assertTrue(seen.contains(key.path()), key.path());
            assertTrue(key.milestone().matches("M[0-9]+b?"), key.milestone());
        }
    }

    private static void collect(SchemaNode node, String path, Set<String> seen) {
        seen.add(path);
        if (node instanceof SchemaNode.Obj object) {
            object.fields().forEach((key, field) -> collect(field.node(), path.isEmpty() ? key : path + "." + key, seen));
        } else if (node instanceof SchemaNode.Arr array) {
            collect(array.item(), path + "[]", seen);
        } else if (node instanceof SchemaNode.Text text && text.rule() instanceof SchemaNode.TextRule.OneOf words) {
            words.values().forEach(word -> seen.add(path + "=" + word));
        }
    }

    @Test
    @DisplayName("T-1643 : une definition qui porte des clés différées les voit nommées, une ligne par jalon ; vides, elles ne disent rien")
    void avertissements() {
        JsonObject root = JsonParser.parseString("""
                { "parts": [ { "name": "aile", "flags": ["detachable", "no_deform"], "detach_threshold": 0.5 } ],
                  "structural_links": [ { "name": "soudure" } ], "particles": [ { "name": "drapeau" } ], "wear": {},
                  "on_detach": {} }
                """).getAsJsonObject();
        assertEquals(List.of(
                "accepté, pas encore exécuté (M7), sans effet : parts[].detach_threshold, parts[].flags « detachable »,"
                        + " structural_links",
                "accepté, pas encore exécuté (M8), sans effet : particles"), DeferredKeys.warnings(root));
        assertEquals(List.of(), DeferredKeys.warnings(new JsonObject()));
        assertTrue(DeferredKeys.covers("particles[].mesh") && !DeferredKeys.covers("particles_visuelles"));
    }
}
