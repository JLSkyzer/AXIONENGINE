package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.content.CollisionGroup;
import dev.axion.api.content.RegistryEntry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-193 D1, R-1773 : {@code /axion registry} montre ce qui est résolu. */
class RegistriesReportTest {

    private static RegistryEntry entry(String id, Object... pairs) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            values.put((String) pairs[i], pairs[i + 1]);
        }
        return new RegistryEntry(id, values);
    }

    @Test
    @DisplayName("Une ligne par entrée, ses valeurs dans leur ordre")
    void uneLigneParEntree() {
        assertEquals(List.of(
                        "AXION ENGINE — matériaux : 2 résolu(s)",
                        "  axion:glass : friction=0.4, restitution=0.1",
                        "  mymod:rubber : friction=1.2, flags=[slippery]"),
                RegistriesReport.entries("matériaux", List.of(
                        entry("axion:glass", "friction", 0.4, "restitution", 0.1),
                        entry("mymod:rubber", "friction", 1.2, "flags", List.of("slippery"))), Optional.empty()));
    }

    @Test
    @DisplayName("Un identifiant demandé ne montre que son entrée ; inconnu, il se dit")
    void parIdentifiant() {
        List<RegistryEntry> tires = List.of(entry("axion:road", "mu_long", 1.0), entry("axion:ice", "mu_long", 0.2));
        assertEquals(List.of("AXION ENGINE — pneus : 2 résolu(s)", "  axion:ice : mu_long=0.2"),
                RegistriesReport.entries("pneus", tires, Optional.of("axion:ice")));
        assertEquals(List.of("AXION ENGINE — pneus : 2 résolu(s)", "  « mymod:rien » : inconnu"),
                RegistriesReport.entries("pneus", tires, Optional.of("mymod:rien")));
    }

    @Test
    @DisplayName("Au-delà du plafond, le reste se compte et se retrouve par son identifiant")
    void plafond() {
        List<RegistryEntry> many = new ArrayList<>();
        for (int i = 0; i < RegistriesReport.MAX_LINES + 3; i++) {
            many.add(entry("mymod:m" + (1000 + i), "friction", 0.5));
        }
        List<String> lines = RegistriesReport.entries("matériaux", many, Optional.empty());
        assertEquals(RegistriesReport.MAX_LINES + 2, lines.size());
        assertEquals("  … et 3 autre(s) : demander par identifiant", lines.get(lines.size() - 1));
        assertTrue(RegistriesReport.entries("matériaux", many, Optional.of("mymod:m1052")).get(1)
                .startsWith("  mymod:m1052 : "));
    }

    @Test
    @DisplayName("Un registre vide se dit")
    void vide() {
        assertEquals(List.of("AXION ENGINE — pneus : 0 résolu(s)"),
                RegistriesReport.entries("pneus", List.of(), Optional.empty()));
        assertEquals(List.of("AXION ENGINE — groupes de collision : 0 résolu(s)"),
                RegistriesReport.groups(List.of(), Optional.empty()));
    }

    @Test
    @DisplayName("Un groupe dit ce qu'il heurte par défaut")
    void groupes() {
        assertEquals(List.of(
                        "AXION ENGINE — groupes de collision : 2 résolu(s)",
                        "  mymod:ghost : heurte world, entities",
                        "  mymod:solid : aucun défaut, heurte tout"),
                RegistriesReport.groups(List.of(
                        new CollisionGroup("mymod:ghost", Optional.of(List.of("world", "entities"))),
                        new CollisionGroup("mymod:solid", Optional.empty())), Optional.empty()));
    }

    @Test
    @DisplayName("ADR-190, Diagnostic : une extension enregistrée se montre avec le mod qui l'a posée")
    void lesExtensionsNommentLeurMod() {
        List<RegistriesReport.Registered> sources = List.of(
                new RegistriesReport.Registered("mymod:turbo", "mymod"),
                new RegistriesReport.Registered("example_addon:exhaust", "example_addon"));
        assertEquals(List.of(
                        "AXION ENGINE — sources : 2 résolu(s)",
                        "  example_addon:exhaust : enregistrée par example_addon",
                        "  mymod:turbo : enregistrée par mymod"),
                RegistriesReport.registered("sources", sources, Optional.empty()), "rangées par identifiant");
        assertEquals(List.of("AXION ENGINE — sources : 2 résolu(s)", "  mymod:turbo : enregistrée par mymod"),
                RegistriesReport.registered("sources", sources, Optional.of("mymod:turbo")));
    }

    @Test
    @DisplayName("ADR-190, Diagnostic : les mods qui valident leurs sections ou envoient leurs données")
    void lesModsSeNomment() {
        assertEquals(List.of(
                        "AXION ENGINE — données envoyées : 2 mod(s)",
                        "  alpha : envoie ses données aux clients",
                        "  zeta : envoie ses données aux clients"),
                RegistriesReport.mods("données envoyées", List.of("zeta", "alpha"), "envoie ses données aux clients"));
        assertEquals(List.of("AXION ENGINE — sections : 0 mod(s)", "  aucun"),
                RegistriesReport.mods("sections", List.of(), "valide ses sections"));
    }
}
