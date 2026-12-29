package dev.axion.content;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.input.InputFrame;
import dev.axion.api.input.InputProvider;
import dev.axion.definition.VehicleExtensions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** L'enregistrement des sources d'entrées : dans l'espace de noms du mod, doublons consignés, ordre fixe. */
class InputProviderRegistrationTest {

    @TempDir
    Path temp;

    private Function<String, Path> jar(String mod) throws IOException {
        Path root = temp.resolve(mod);
        Files.createDirectories(root);
        return relative -> null;
    }

    @Test
    @DisplayName("une source d'entrées s'enregistre sous <modId>:<nom> ; un doublon est consigné, un nom invalide lève")
    void enregistrement() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        InputProvider first = frame -> frame.hold(1);
        try (ContentRegistry.Session session = registry.open("pilotage", jar("pilotage"))) {
            session.registerInputProvider("clavier", first);
            session.registerInputProvider("clavier", frame -> frame.hold(2));
            session.registerInputProvider("manette", frame -> frame.hold(3));
            assertThrows(IllegalArgumentException.class, () -> session.registerInputProvider("Clavier", first));
            assertThrows(NullPointerException.class, () -> session.registerInputProvider("autre", null));
        }
        List<VehicleExtensions.InputProviderEntry> entries = registry.extensions().inputProviders();
        assertEquals(List.of("pilotage:clavier", "pilotage:manette"),
                entries.stream().map(VehicleExtensions.InputProviderEntry::id).toList(), "dans l'ordre de leur nom");
        assertTrue(entries.get(0).provider() == first, "le premier reste");
        assertEquals("pilotage", entries.get(0).owner());
        assertEquals(1, registry.errors().size(), "un doublon consigné : " + registry.errors());
        assertTrue(registry.errors().get(0).contains("pilotage:clavier"));
        InputFrame frame = new InputFrame();
        entries.get(1).provider().read(frame);
        assertEquals(1 << 2, frame.held());
    }

    @Test
    @DisplayName("deux mods enregistrent chacun leur source sans se heurter, et l'ordre est celui des identifiants")
    void deuxMods() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        try (ContentRegistry.Session session = registry.open("zeta", jar("zeta"))) {
            session.registerInputProvider("clavier", frame -> { });
        }
        try (ContentRegistry.Session session = registry.open("alpha", jar("alpha"))) {
            session.registerInputProvider("clavier", frame -> { });
        }
        assertEquals(List.of("alpha:clavier", "zeta:clavier"), registry.extensions().inputProviders().stream()
                .map(VehicleExtensions.InputProviderEntry::id).toList());
        assertTrue(registry.errors().isEmpty(), registry.errors().toString());
    }

    @Test
    @DisplayName("hors de la phase d'enregistrement, l'appel lève")
    void ferme() throws IOException {
        ContentRegistry registry = new ContentRegistry(Long.MAX_VALUE);
        ContentRegistry.Session session = registry.open("pilotage", jar("pilotage"));
        session.close();
        assertThrows(IllegalStateException.class, () -> session.registerInputProvider("clavier", frame -> { }));
    }
}
