package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.axion.api.quality.QualityProfile;
import dev.axion.api.quality.RenderQuality;
import dev.axion.api.quality.SimulationQuality;
import dev.axion.api.quality.SubsystemQuality;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D7, R-1880 : un écouteur apprend chaque changement, une fois, avec sa cause. */
class QualityDiffTest {

    private static QualityProfile profile(int lighting, int skinning, boolean forced, int steps, String renderCause) {
        return new QualityProfile(
                List.of(new SubsystemQuality("lighting", lighting, false, Optional.empty(), Optional.empty()),
                        new SubsystemQuality("skinning", skinning, forced, Optional.empty(), Optional.empty())),
                Optional.of(new RenderQuality(steps, 8, Math.min(steps, 2), 128, false, 512,
                        Optional.ofNullable(renderCause))),
                new SimulationQuality(0, "NORMAL", Optional.empty()));
    }

    @Test
    @DisplayName("Rien ne change : rien à dire")
    void rien() {
        assertEquals(Optional.empty(),
                QualityDiff.client(profile(1, 2, false, 0, null), profile(1, 2, false, 0, null)));
    }

    @Test
    @DisplayName("Un niveau forcé, un changement de backend : chaque sous-système qui change")
    void niveaux() {
        assertEquals(Optional.of("qualité skinning Q-2 → Q-3, forcé"),
                QualityDiff.client(profile(1, 2, false, 0, null), profile(1, 3, true, 0, null)));
        assertEquals(Optional.of("qualité lighting Q-1 → Q-0 ; skinning Q-2 → Q-0"),
                QualityDiff.client(profile(1, 2, false, 0, null), profile(0, 0, false, 0, null)));
        assertEquals(Optional.of("qualité skinning Q-3 → Q-3, rendu au gouverneur"),
                QualityDiff.client(profile(1, 3, true, 0, null), profile(1, 3, false, 0, null)));
    }

    @Test
    @DisplayName("Un cran du gouverneur se dit avec sa ligne de cause")
    void cran() {
        assertEquals(Optional.of("qualité rendu, biais de LOD +0 → +1 : p95"),
                QualityDiff.client(profile(1, 2, false, 0, null),
                        profile(1, 2, false, 1, "qualité rendu, biais de LOD +0 → +1 : p95")));
        // Les crans rendus sans nouvelle ligne (le backend change et repart de zéro).
        assertEquals(Optional.of("rendu : 2 crans pris → 0"),
                QualityDiff.client(profile(1, 2, false, 2, "x"), profile(1, 2, false, 0, null)));
    }

    @Test
    @DisplayName("Un changement de niveau n'est jamais avalé par les crans qui bougent en même temps")
    void niveauEtCrans() {
        // Un niveau forcé retire les crans de skinning que le gouverneur avait pris.
        assertEquals(Optional.of("qualité skinning Q-1 → Q-3, forcé ; rendu : 2 crans pris → 1"),
                QualityDiff.client(profile(1, 1, false, 2, "x"), profile(1, 3, true, 1, "x")));
        // Le backend change : les niveaux changent et les crans repartent de zéro.
        assertEquals(Optional.of("qualité lighting Q-1 → Q-0 ; skinning Q-2 → Q-0 ; rendu : 2 crans pris → 0"),
                QualityDiff.client(profile(1, 2, false, 2, "x"), profile(0, 0, false, 0, "x")));
        // Un cran du gouverneur et un niveau forcé au même instant.
        assertEquals(Optional.of("qualité skinning Q-2 → Q-3, forcé ; qualité rendu, biais"),
                QualityDiff.client(profile(1, 2, false, 0, null), profile(1, 3, true, 1, "qualité rendu, biais")));
    }

    @Test
    @DisplayName("Le palier de la simulation se dit avec sa cause ; le client ne le répète pas")
    void simulation() {
        QualityProfile calm = new QualityProfile(List.of(), Optional.empty(),
                new SimulationQuality(0, "NORMAL", Optional.empty()));
        QualityProfile loaded = new QualityProfile(List.of(), Optional.empty(),
                new SimulationQuality(1, "DEGRADED_1", Optional.of("DEGRADED_1 — p95 du tick 30 ms")));
        assertEquals(Optional.of("simulation NORMAL → DEGRADED_1 — p95 du tick 30 ms"),
                QualityDiff.simulation(calm, loaded));
        assertEquals(Optional.of("simulation DEGRADED_1 → NORMAL"), QualityDiff.simulation(loaded, calm));
        assertEquals(Optional.empty(), QualityDiff.simulation(loaded, loaded));
        assertEquals(Optional.empty(), QualityDiff.client(calm, loaded));
    }
}
