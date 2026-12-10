package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-190, Propriété : quel mod a appelé, d'après les modules des classes de la pile, de la plus proche à la plus lointaine. */
class CallerModsTest {

    private static final Set<String> CHARGES = Set.of("axion", "minecraft", "forge", "ascenseur", "degats");

    private static Optional<String> premier(String... modules) {
        return CallerMods.first(Arrays.stream(modules), CHARGES::contains);
    }

    @Test
    @DisplayName("Le premier mod de la pile, qui n'est ni le jeu, ni Forge, ni AXION")
    void lePremierMod() {
        assertEquals(Optional.of("ascenseur"),
                premier("axion", null, "ascenseur", "degats", "minecraft"));
        assertEquals(Optional.of("degats"),
                premier("axion", "minecraft", "forge", "org.slf4j", "degats"), "une bibliothèque n'est pas un mod");
        assertEquals(Optional.empty(), premier("axion", null, "minecraft", "forge"), "aucun mod dans la pile");
        assertEquals(Optional.empty(), CallerMods.first(Stream.empty(), CHARGES::contains));
    }
}
