package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-204 D10 : le rapport de {@code /axion sources}. */
class SourcesReportTest {

    @Test
    @DisplayName("ADR-204 D10 : chaque source et sa valeur, un préfixe qui resserre, une source sans état ou illisible dite")
    void leRapport() {
        List<String> noms = List.of("body.pitch", "body.on_ground", "joint.porte.position", "vehicle.speed");
        List<String> lignes = SourcesReport.lines("axion:grue", noms, "body.", name -> switch (name) {
            case "body.pitch" -> 0.25;
            default -> Double.NaN;
        });
        assertEquals(List.of("AXION : sources de axion:grue commençant par « body. » — 2", "  body.pitch = 0.2500",
                "  body.on_ground = sans état"), lignes);
        List<String> toutes = SourcesReport.lines("axion:grue", noms, null, name -> {
            throw new IllegalStateException("pas de definition");
        });
        assertEquals(5, toutes.size());
        assertEquals("  vehicle.speed = illisible : pas de definition", toutes.get(4));
    }
}
