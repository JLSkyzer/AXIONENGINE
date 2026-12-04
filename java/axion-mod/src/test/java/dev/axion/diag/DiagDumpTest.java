package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** R-442 : {@code /axion diag dump} écrit une archive locale, sans donnée de monde, de chat ou de joueur. */
class DiagDumpTest {

    private static final LocalDateTime WHEN = LocalDateTime.of(2026, 12, 4, 4, 30, 5);

    @Test
    @DisplayName("L'archive porte chaque section, sous <gameDir>/axion/diag, sans en écraser une autre")
    void uneArchiveParDemande(@TempDir Path game) throws IOException {
        List<DiagDump.Section> sections = List.of(
                new DiagDump.Section("versions.txt", List.of("AXION 1", "Forge 47")),
                new DiagDump.Section("erreurs.txt", List.of()));

        Path first = DiagDump.write(game, "diag-", sections, WHEN, new DiagDump.Redaction(List.of(), ""));
        Path second = DiagDump.write(game, "diag-", sections, WHEN, new DiagDump.Redaction(List.of(), ""));

        assertEquals(game.resolve("axion").resolve("diag").resolve("diag-20261204-043005.zip"), first);
        assertEquals("diag-20261204-043005-2.zip", second.getFileName().toString());
        try (ZipFile zip = new ZipFile(first.toFile(), StandardCharsets.UTF_8)) {
            List<String> names = new ArrayList<>();
            for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
                names.add(entries.nextElement().getName());
            }
            assertEquals(List.of("versions.txt", "erreurs.txt"), names);
            assertEquals("AXION 1\nForge 47\n", text(zip, "versions.txt"));
            assertEquals("", text(zip, "erreurs.txt"));
        }
    }

    @Test
    @DisplayName("Noms de joueurs, UUID et dossier personnel sont masqués")
    void rienDeLaPersonne(@TempDir Path game) throws IOException {
        DiagDump.Redaction redaction = new DiagDump.Redaction(
                List.of("Steve", "ab", "Alex_99"), "C:\\Users\\personne");

        Path written = DiagDump.write(game, "diag-", List.of(new DiagDump.Section("erreurs.txt", List.of(
                "E-7011 assembly 0f8fad5b-d9cb-469f-a165-70867728950e — chez Steve, puis Alex_99",
                "E-3001 C:\\Users\\personne\\mods\\x.jar et C:/Users/personne/axion",
                "E-4001 Stevenson garde son nom : ce n'est pas Steve."))), WHEN, redaction);

        try (ZipFile zip = new ZipFile(written.toFile(), StandardCharsets.UTF_8)) {
            String text = text(zip, "erreurs.txt");
            assertEquals("E-7011 assembly <uuid> — chez <joueur>, puis <joueur>\n"
                    + "E-3001 ~\\mods\\x.jar et ~/axion\n"
                    + "E-4001 Stevenson garde son nom : ce n'est pas <joueur>.\n", text);
        }
    }

    @Test
    @DisplayName("Un nom de section qui sortirait de l'archive, ou répété, est refusé")
    void nomsSurs(@TempDir Path game) {
        DiagDump.Redaction none = new DiagDump.Redaction(List.of(), "");
        for (String name : List.of("../x.txt", "a/b.txt", "a\\b.txt", "", "..")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new DiagDump.Section(name, List.of()), name);
        }
        assertThrows(IllegalArgumentException.class, () -> DiagDump.write(game, "diag-",
                List.of(new DiagDump.Section("a.txt", List.of()), new DiagDump.Section("a.txt", List.of())),
                WHEN, none));
        assertFalse(game.resolve("axion").resolve("diag").resolve("diag-20261204-043005.zip").toFile().exists());
        assertTrue(game.toFile().exists());
    }

    private static String text(ZipFile zip, String name) throws IOException {
        return new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
    }
}
