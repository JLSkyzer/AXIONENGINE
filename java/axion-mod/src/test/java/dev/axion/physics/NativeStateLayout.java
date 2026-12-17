package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Les tailles du bloc d'état, lues dans {@code world::state} : un bloc fabriqué pour un essai suit ce que le natif écrit,
 * et un lecteur Java resté sur une ancienne taille échoue (ADR-208 D3 avait allongé le véhicule, les roues se lisaient
 * seize octets trop tôt).
 */
public final class NativeStateLayout {

    private NativeStateLayout() {}

    /** {@return une taille en octets déclarée par {@code world::state}} */
    public static int bytes(String name) {
        try {
            String source = Files.readString(Path.of(System.getProperty("axion.crates.dir"))
                    .resolve("ax-physics/src/world/state.rs"), StandardCharsets.UTF_8);
            Matcher match = Pattern.compile("pub const " + name + ": usize = (\\d+);").matcher(source);
            assertTrue(match.find(), name);
            return Integer.parseInt(match.group(1));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
