package dev.axion.architecture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
 * T-007 — INV-19 : audit statique du registre de budgets.
 *
 * <p>R-1850 : « tout sous-système possède un budget déclaré, une métrique de
 * consommation, une métrique de dépassement, un comportement en surcharge et un
 * fallback. L'absence de l'un des cinq est un défaut bloquant. »
 *
 * <p>La table 25.2 du cahier des charges est <strong>la</strong> liste des
 * budgets, avec pour chacun sa surcharge et son repli ; le registre natif doit
 * la porter entièrement, et c'est de lui que dérivent les deux métriques. Les
 * tests de {@code ax-model} vérifient que chaque budget a une valeur
 * configurable et ses deux métriques ; ils comparent deux listes que nous
 * écrivons toutes les deux, et ne verraient donc pas un budget oublié des deux
 * côtés. Ce test-ci confronte la table à l'inventaire : les fiches de composants
 * qui annoncent un budget, et les budgets que Java mesure.
 */
class BudgetRegistryTest {

    /** Ligne de la table 25.2 : {@code | Libellé | `clé` | défaut | portée | surcharge | repli |}. */
    private static final Pattern TABLE_ROW = Pattern.compile(
            "^\\|[^|]+\\|\\s*`([a-z0-9_.]+)`\\s*\\|[^|]+\\|[^|]+\\|([^|]*)\\|([^|]*)\\|\\s*$");

    /** Un budget cité par la ligne {@code **Budget.**} d'une fiche de composant. */
    private static final Pattern CITED = Pattern.compile("`((?:budgets|net|persistence)\\.[a-z0-9_]+)`");

    /** Un budget que Java mesure : {@code JavaMetrics.budget("chemin", unité)}. */
    private static final Pattern MEASURED =
            Pattern.compile("\\.budget\\(\\s*\"((?:budgets|net|persistence)\\.[a-z0-9_]+)\"");

    /** Titre de la section qui porte la table. */
    private static final String SECTION = "## 25.2 Budgets par défaut";

    private static String spec() throws IOException {
        String path = System.getProperty("axion.spec.file");
        assertTrue(path != null && !path.isBlank(), "axion.spec.file non fourni par le build");
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    /** {@return les lignes de la table 25.2, la clé de chaque budget avec sa surcharge et son repli} */
    private static Map<String, String[]> table(String spec) {
        int start = spec.indexOf(SECTION);
        assertTrue(start >= 0, () -> "section absente du cahier des charges : " + SECTION);
        int end = spec.indexOf("\n## ", start + 1);
        String section = end < 0 ? spec.substring(start) : spec.substring(start, end);

        Map<String, String[]> rows = new LinkedHashMap<>();
        for (String line : section.lines().toList()) {
            Matcher matcher = TABLE_ROW.matcher(line);
            if (matcher.matches()) {
                rows.put(matcher.group(1), new String[] {matcher.group(2).strip(), matcher.group(3).strip()});
            }
        }
        assertFalse(rows.isEmpty(), "aucun budget lu dans la table 25.2");
        return rows;
    }

    /** {@return les clés de configuration que la table 25.2 déclare} */
    private static Set<String> declaredBudgets(String spec) {
        return table(spec).keySet();
    }

    @Test
    @DisplayName("T-007 : chaque budget de la table 25.2 dit sa surcharge et son repli")
    void chaqueBudgetDitSaSurchargeEtSonRepli() throws IOException {
        List<String> muets = new ArrayList<>();
        table(spec()).forEach((key, cells) -> {
            if (cells[0].isEmpty() || cells[0].equals("—") || cells[1].isEmpty() || cells[1].equals("—")) {
                muets.add(key);
            }
        });
        assertTrue(muets.isEmpty(), () -> "INV-19 violé — budgets sans surcharge ou sans repli :\n  "
                + String.join("\n  ", muets));
    }

    @Test
    @DisplayName("T-007 : tout budget qu'une fiche de composant annonce figure à la table 25.2")
    void toutBudgetDUneFicheFigureALaTable() throws IOException {
        String spec = spec();
        Set<String> cited = new LinkedHashSet<>();
        for (String line : spec.lines().filter(line -> line.startsWith("**Budget.**")).toList()) {
            Matcher matcher = CITED.matcher(line);
            while (matcher.find()) {
                cited.add(matcher.group(1));
            }
        }
        assertFalse(cited.isEmpty(), "aucune fiche de composant n'annonce de budget");
        cited.removeAll(declaredBudgets(spec));
        assertTrue(cited.isEmpty(), () -> "budgets de fiches absents de la table 25.2 : " + cited);
    }

    @Test
    @DisplayName("T-007 : tout budget que Java mesure figure à la table 25.2")
    void toutBudgetMesureEnJavaFigureALaTable() throws IOException {
        Path sources = Path.of(System.getProperty("axion.crates.dir"))
                .resolve("../java/axion-mod/src/main/java").normalize();
        Set<String> measured = new TreeSet<>();
        try (Stream<Path> files = Files.walk(sources)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = MEASURED.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    measured.add(matcher.group(1));
                }
            }
        }
        assertFalse(measured.isEmpty(), () -> "aucun budget mesuré lu sous " + sources);
        measured.removeAll(declaredBudgets(spec()));
        assertTrue(measured.isEmpty(), () -> "budgets mesurés en Java absents de la table 25.2 : " + measured);
    }

    private static Path registry() {
        return Path.of(System.getProperty("axion.crates.dir"))
                .resolve("ax-model/src/budgets.rs");
    }

    @Test
    @DisplayName("T-007 : tout budget de la table 25.2 figure au registre natif")
    void toutBudgetDeLaSpecFigureAuRegistre() throws IOException {
        Set<String> declared = declaredBudgets(spec());
        Path registry = registry();
        assertTrue(Files.isReadable(registry), () -> "registre introuvable : " + registry);
        String content = Files.readString(registry, StandardCharsets.UTF_8);

        List<String> missing = new ArrayList<>();
        for (String key : declared) {
            if (!content.contains("\"" + key + "\"")) {
                missing.add(key);
            }
        }

        assertTrue(
                missing.isEmpty(),
                () -> "INV-19 violé — budgets déclarés par la PARTIE 25.2 et absents du "
                        + "registre :\n  " + String.join("\n  ", missing));
    }

    @Test
    @DisplayName("T-007 : le registre natif n'invente aucun budget")
    void leRegistreNInventeAucunBudget() throws IOException {
        Set<String> declared = declaredBudgets(spec());
        String content = Files.readString(registry(), StandardCharsets.UTF_8);

        // Les chemins de configuration cités par le registre, tels qu'il les
        // écrit : `"budgets.quelque_chose"`.
        Matcher matcher = Pattern.compile("\"((?:budgets|net|persistence)\\.[a-z0-9_]+)\"").matcher(content);
        List<String> unexpected = new ArrayList<>();
        while (matcher.find()) {
            String key = matcher.group(1);
            if (!declared.contains(key)) {
                unexpected.add(key);
            }
        }

        assertTrue(
                unexpected.isEmpty(),
                () -> "budgets absents de la PARTIE 25.2 — un budget inventé n'a ni "
                        + "stratégie de dégradation ni fallback :\n  "
                        + String.join("\n  ", unexpected));
    }
}
