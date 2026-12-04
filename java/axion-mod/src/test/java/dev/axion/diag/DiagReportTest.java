package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.config.ConfigLoader;
import dev.axion.config.ConfigSchema.Scope;
import dev.axion.lifecycle.AxionRuntime;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R-442 : ce que l'archive de diagnostic contient. */
class DiagReportTest {

    @TempDir
    Path dir;

    @Test
    @DisplayName("Avant tout démarrage, chaque section est là et dit ce qui manque")
    void avantDemarrage() {
        List<DiagDump.Section> sections = DiagReport.sections(new AxionRuntime((p, q) -> null),
                List.of("minecraft : 1.20.1"), List.of("axion 1.0", "forge 47.3.0"),
                List.of(new ErrorHistory.Entry(Instant.parse("2026-12-04T03:00:00Z"), "E-1012",
                        "E-1012 : écouteur en faute", Optional.of("exemple"))));

        assertEquals(List.of("versions.txt", "etat.txt", "materiel.txt", "configuration.txt", "metriques.json",
                "erreurs.txt", "assets.txt", "mods.txt"), sections.stream().map(DiagDump.Section::file).toList());
        assertTrue(text(sections, "versions.txt").contains("minecraft : 1.20.1"));
        assertTrue(text(sections, "versions.txt").contains("commit d'AXION : " + BuildInfo.commit()));
        assertTrue(text(sections, "etat.txt").contains("UNLOADED"));
        assertTrue(text(sections, "materiel.txt").contains("cœurs : " + Runtime.getRuntime().availableProcessors()));
        assertEquals("pas de configuration : AXION n'a pas démarré", text(sections, "configuration.txt"));
        assertEquals("{}", text(sections, "metriques.json"));
        assertEquals("2026-12-04T03:00:00Z E-1012 [exemple] E-1012 : écouteur en faute", text(sections, "erreurs.txt"));
        assertTrue(text(sections, "assets.txt").contains("aucun asset"));
        assertEquals("axion 1.0\nforge 47.3.0", text(sections, "mods.txt"));
    }

    @Test
    @DisplayName("La configuration effective se dit option par option, dans l'ordre de leurs noms")
    void configurationEffective() {
        AxionRuntime runtime = new AxionRuntime((p, q) -> new BootstrapOutcome(BootstrapOutcome.Phase.READY, 7L,
                ConfigLoader.load(Scope.COMMON, dir, new Properties()), null, "", 10L, List.of()));
        runtime.onConstructed(new StatusReportTest.FakePlatform(dir));
        runtime.onSetup(new Properties());

        List<String> lines = lines(DiagReport.sections(runtime, List.of(), List.of(), List.of()), "configuration.txt");

        assertTrue(lines.size() > 20, lines.toString());
        assertEquals(lines.stream().sorted().toList(), lines);
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("physics.") && line.contains(" = ")),
                lines.toString());
        assertEquals("aucune erreur journalisée", text(DiagReport.sections(runtime, List.of(), List.of(), List.of()),
                "erreurs.txt"));
    }

    private static List<String> lines(List<DiagDump.Section> sections, String file) {
        return sections.stream().filter(section -> section.file().equals(file)).findFirst().orElseThrow().lines();
    }

    private static String text(List<DiagDump.Section> sections, String file) {
        return String.join("\n", lines(sections, file));
    }
}
