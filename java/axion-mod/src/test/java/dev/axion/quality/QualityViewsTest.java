package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.quality.RenderQuality;
import dev.axion.api.quality.SimulationQuality;
import dev.axion.api.quality.SubsystemQuality;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-191 D7 : ce que l'API dit de la qualité vient du gouverneur, tel quel. */
class QualityViewsTest {

    private final Frames frames = new Frames();

    private static QualityController controller(Map<QualitySubsystem, QualityLevel> configured) {
        QualityController controller = new QualityController();
        controller.configure(configured, 128, 2_000_000);
        controller.backend(true);
        controller.renderLimits(128, 512);
        return controller;
    }

    @Test
    @DisplayName("Chaque sous-système livré dit son niveau, qui l'a choisi et son dernier changement")
    void sousSystemes() {
        List<SubsystemQuality> subsystems = QualityViews.subsystems(
                controller(Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH)));

        assertEquals(List.of("deformation", "lighting", "skinning"),
                subsystems.stream().map(SubsystemQuality::name).toList());
        assertEquals(new SubsystemQuality("deformation", 4, false, Optional.empty(), Optional.empty()),
                subsystems.get(0));
        assertEquals(new SubsystemQuality("lighting", 1, false, Optional.empty(), Optional.empty()),
                subsystems.get(1));
        assertEquals(new SubsystemQuality("skinning", 3, true, Optional.empty(), Optional.empty()),
                subsystems.get(2));
    }

    @Test
    @DisplayName("Un cran pris par le gouverneur se lit avec sa cause")
    void cranDuRendu() {
        QualityController controller = controller(Map.of());
        RenderQuality calm = QualityViews.render(controller);
        assertEquals(0, calm.stepsTaken());
        assertTrue(calm.cause().isEmpty());

        for (int window = 0; window < 3; window++) {
            frames.window(3_000_000, (sample, now) -> controller.observe(sample, 0, now));
        }

        RenderQuality degraded = QualityViews.render(controller);
        assertEquals(1, degraded.stepsTaken());
        assertEquals(1, degraded.lodBias());
        assertEquals(128.0, degraded.distance());
        assertFalse(degraded.detailsHidden());
        assertEquals(512, degraded.instanceCap());
        assertEquals(controller.lastRenderChange().map(QualityChange::describe), degraded.cause());
        assertTrue(degraded.cause().orElseThrow().contains("p95 3000000 ns"));
    }

    @Test
    @DisplayName("Le palier de la simulation porte son nom, et sa cause hors du nominal")
    void palierDeLaSimulation() {
        assertEquals(new SimulationQuality(0, "NORMAL", Optional.empty()), QualityViews.simulation(0, -1, 25_000_000));
        SimulationQuality safe = QualityViews.simulation(4, 60_000_000, 25_000_000);
        assertEquals("SAFE", safe.tier());
        assertTrue(safe.cause().orElseThrow().contains("p95"), safe.toString());
    }
}
