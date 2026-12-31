package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.diag.OverlayReport;
import dev.axion.diag.Texts;
import dev.axion.physics.SimulationJournal;
import dev.axion.render.BackendSelection;
import dev.axion.render.GpuDegradation;
import dev.axion.render.RenderCapabilities;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * ADR-192 D11 : en anglais, rien de l'overlay ni de {@code /axion render quality} ne reste en français. Chaque branche
 * de leur texte est jouée ; un texte français oublié y laisserait un accent, une clé sans traduction lèverait.
 */
class EnglishDiagnosticTest {

    private static final Texts ENGLISH = Texts.of("en_us");
    private static final Pattern FRENCH = Pattern.compile("[àâçéèêëîïôùûœÀÂÇÉÈÊ]|axion\\.diag|\\bde\\b|\\ble\\b");

    private final List<String> said = new ArrayList<>();

    private static QualityController controller(boolean isNative, Map<QualitySubsystem, QualityLevel> options) {
        QualityController controller = new QualityController();
        controller.configure(options, 64, 2_000_000);
        controller.backend(isNative);
        controller.renderLimits(128, 512);
        return controller;
    }

    private void commands(QualityController controller) {
        said.addAll(QualityCommands.report(controller, ENGLISH));
        for (QualitySubsystem subsystem : QualitySubsystem.values()) {
            said.add(QualityCommands.describe(controller, subsystem, ENGLISH));
        }
    }

    private void overlay(QualityController controller) {
        for (BackendSelection.Selection selection : List.of(
                BackendSelection.select("auto", true, false),
                BackendSelection.select("auto", false, false),
                BackendSelection.select("vanilla", true, false),
                BackendSelection.select("native", true, true),
                BackendSelection.select("auto", true, false, true))) {
            RenderCapabilities capabilities = RenderCapabilities.of(selection);
            var render = new OverlayReport.Render(capabilities.backendLine(ENGLISH), capabilities.summary(ENGLISH), 2,
                    1, 12_000, 3, 1L << 20, 1L << 20, new OverlayReport.Deformed(1, 1L << 20, 500, 20));
            var health = new OverlayReport.Health(Optional.of("context lost"), List.of("render"),
                    Optional.of(SimulationJournal.describe(2, 9_000_000, 5_000_000, ENGLISH)), Optional.empty());
            var client = new OverlayReport.Client(60, OptionalDouble.of(19.5), true, 4, 1);
            said.addAll(OverlayReport.lines(client, render, controller, health, EXPORT,
                    key -> key.endsWith("query_ns_per_tick") ? 0 : 1_000_000, ENGLISH));
            said.addAll(OverlayReport.lines(
                    new OverlayReport.Client(60, OptionalDouble.empty(), false, 0, 0),
                    new OverlayReport.Render(render.backend(), List.of(), 0, 0, 0, -1, 0, 0,
                            OverlayReport.Deformed.NONE), controller,
                    new OverlayReport.Health(Optional.empty(), List.of(), Optional.empty(), Optional.empty()), null,
                    key -> -1, ENGLISH));
        }
    }

    private static final String EXPORT = """
            {"metrics": [
              {"name": "axion.budget.sim_ns_per_tick.consumed", "unit": "ns", "value": 1200000},
              {"name": "axion.budget.sim_ns_per_tick.overruns", "unit": "count", "value": 3},
              {"name": "axion.budget.query_ns_per_tick.consumed", "unit": "ns", "value": 40000},
              {"name": "axion.budget.native_mem_bytes.consumed", "unit": "bytes", "value": 44040192},
              {"name": "axion.budget.max_active_bodies.consumed", "unit": "count", "value": 7},
              {"name": "axion.entity.bodies", "unit": "count", "value": 12},
              {"name": "axion.budget.damage_ns_per_tick.consumed", "unit": "ns", "value": 0}
            ]}""";

    @Test
    @DisplayName("L'overlay et la commande, de bout en bout, en anglais")
    void anglais() {
        QualityController degraded = controller(true, Map.of());
        Frames frames = new Frames();
        for (int window = 0; window < 40; window++) {
            frames.window(3_000_000, (nanos, now) -> degraded.observe(nanos, 0, now));
        }
        commands(degraded);
        overlay(degraded);
        for (int window = 0; window < 300 && degraded.renderDepth() > 0; window++) {
            frames.window(100_000, (nanos, now) -> degraded.observe(nanos, 0, now));
        }
        commands(degraded);
        QualityController triangles = controller(true, Map.of());
        triangles.triangleBudget(10);
        for (int window = 0; window < 10; window++) {
            frames.window(100_000, (nanos, now) -> triangles.observe(nanos, 1_000, now));
        }
        commands(triangles);
        QualityController deformed = controller(true, Map.of());
        deformed.deformationShown(true);
        for (int window = 0; window < 40; window++) {
            frames.window(3_000_000, (nanos, now) -> deformed.observe(nanos, 0, now));
            commands(deformed);
        }
        for (QualityLevel level : QualityLevel.values()) {
            said.addAll(QualityCommands.set(deformed, QualitySubsystem.DEFORMATION, level.token(), ENGLISH).lines());
        }
        said.addAll(QualityCommands.set(deformed, QualitySubsystem.COLLIDER_REFIT, "low", ENGLISH).lines());

        QualityController held = controller(true, Map.of());
        ModQuality mods = new ModQuality(held, () -> {}, line -> {});
        mods.force("cinema", "skinning", 4);
        mods.force("cinema", "lighting", 0);
        commands(held);
        said.addAll(QualityCommands.set(held, QualitySubsystem.SKINNING, "low", ENGLISH).lines());
        commands(held);
        said.addAll(QualityCommands.set(held, QualitySubsystem.SKINNING, "auto", ENGLISH).lines());
        held.pinLighting(Optional.of("render.backend = native"));
        commands(held);
        said.addAll(QualityCommands.set(held, QualitySubsystem.LIGHTING, "auto", ENGLISH).lines());
        held.pinLighting(Optional.empty());
        said.addAll(QualityCommands.set(held, QualitySubsystem.LIGHTING, "auto", ENGLISH).lines());
        said.addAll(QualityCommands.set(held, QualitySubsystem.LIGHTING, "off", ENGLISH).lines());
        said.addAll(QualityCommands.set(controller(true, Map.of()), QualitySubsystem.LIGHTING, "auto", ENGLISH)
                .lines());
        said.addAll(QualityCommands.set(held, QualitySubsystem.SKINNING, "maximum", ENGLISH).lines());
        said.addAll(QualityCommands.set(held, QualitySubsystem.SHADOWS, "high", ENGLISH).lines());
        said.addAll(QualityCommands.set(held, QualitySubsystem.LIGHTING, "ultra", ENGLISH).lines());

        QualityController vanilla = controller(false, Map.of(QualitySubsystem.SKINNING, QualityLevel.HIGH,
                QualitySubsystem.LIGHTING, QualityLevel.LOW));
        commands(vanilla);
        overlay(vanilla);
        commands(controller(true, Map.of(QualitySubsystem.SKINNING, QualityLevel.ULTRA,
                QualitySubsystem.LIGHTING, QualityLevel.OFF)));

        for (Hardware.Source source : Hardware.Source.values()) {
            said.add(new Hardware(8, 8L << 20, source).describe(ENGLISH));
        }
        for (GpuDegradation.Level to : GpuDegradation.Level.values()) {
            for (GpuDegradation.Level from : GpuDegradation.Level.values()) {
                if (from != to) {
                    said.add(new GpuDegradation.Transition(from, to, 100, 50, 2).describe(ENGLISH));
                }
            }
        }

        for (String line : said) {
            assertFalse(FRENCH.matcher(line).find(), line);
        }
        assertTrue(said.size() > 200, "trop peu de lignes jouées : " + said.size());
    }
}
