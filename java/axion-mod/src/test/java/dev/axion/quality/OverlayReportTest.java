package dev.axion.quality;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.diag.OverlayReport;
import dev.axion.diag.Texts;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.ToLongFunction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-570, fiche 5.60 et R-820 (ADR-192 D8) : ce que l'overlay de diagnostic écrit, et pourquoi chaque baisse. */
class OverlayReportTest {

    private static final OverlayReport.Client CLIENT = new OverlayReport.Client(144, OptionalDouble.of(20.0), false, 12,
            5);
    private static final OverlayReport.Render RENDER = new OverlayReport.Render(
            "backend NATIVE (OpenGL 4.6)", List.of("disponibles : éclairage"), 9, 8, 34_000, 14, 12L << 20,
            3L << 20, new OverlayReport.Deformed(2, 1L << 20, 0, 0));
    private static final OverlayReport.Health SAIN = new OverlayReport.Health(Optional.empty(), List.of(),
            Optional.empty(), Optional.empty());

    private static final String EXPORT = """
            {"metric_count": 10, "metrics": [
              {"name": "axion.budget.sim_ns_per_tick.consumed", "kind": "gauge", "unit": "ns", "value": 1200000},
              {"name": "axion.budget.sim_ns_per_tick.overruns", "kind": "counter", "unit": "count", "value": 3},
              {"name": "axion.budget.query_ns_per_tick.consumed", "kind": "gauge", "unit": "ns", "value": 40000},
              {"name": "axion.budget.persistence.journal_ns_per_tick.consumed", "kind": "gauge", "unit": "ns",
               "value": 2000},
              {"name": "axion.budget.native_mem_bytes.consumed", "kind": "gauge", "unit": "bytes", "value": 44040192},
              {"name": "axion.budget.max_active_bodies.consumed", "kind": "gauge", "unit": "count", "value": 7},
              {"name": "axion.entity.bodies", "kind": "gauge", "unit": "count", "value": 12},
              {"name": "axion.budget.damage_ns_per_tick.consumed", "kind": "gauge", "unit": "ns", "value": 0},
              {"name": "axion.budget.damage_ns_per_tick.overruns", "kind": "counter", "unit": "count", "value": 0},
              {"name": "axion.budget.deform_mem_bytes.consumed", "kind": "gauge", "unit": "bytes", "value": 0}
            ]}""";

    private static final ToLongFunction<String> LIMITS = key -> Map.of(
            "budgets.sim_ns_per_tick", 5_000_000L,
            "budgets.query_ns_per_tick", 0L,
            "persistence.journal_ns_per_tick", 500_000L,
            "budgets.native_mem_bytes", 536870912L,
            "budgets.max_active_bodies", 256L).getOrDefault(key, -1L);

    private static QualityController natif() {
        QualityController controller = new QualityController();
        controller.configure(Map.of(), 128, 2_000_000L);
        controller.backend(true);
        controller.renderLimits(128, 512);
        return controller;
    }

    private static String report(QualityController controller, OverlayReport.Health health) {
        return String.join("\n", OverlayReport.lines(CLIENT, RENDER, controller, health, EXPORT, LIMITS, Texts.FRENCH));
    }

    private static void has(String report, String... pieces) {
        for (String piece : pieces) {
            assertTrue(report.contains(piece), () -> "« " + piece + " » absent de :\n" + report);
        }
    }

    @Test
    @DisplayName("Le contenu de la fiche 5.60")
    void contenu() {
        String report = report(natif(), SAIN);
        has(report, "FPS 144 — TPS 20.0",
                "backend NATIVE (OpenGL 4.6)", "disponibles : éclairage",
                "lighting : Q-1 (low), le backend",
                "skinning : Q-2 (medium)",
                "rendu (19.12) : aucun cran pris",
                "dégradations actives : aucune",
                "assemblies : 12 connues du client, dont 5 endormies ; corps actifs : 7 sur 12",
                "dessin : 9 assemblies (8 avec leur asset), 34000 triangles, 14 appels de dessin",
                "mémoire : native 42.0 Mio ; GPU : textures 12.0 Mio, maillages 3.0 Mio",
                "deformation : Q-4 (ultra), automatique",
                "déformation : 2 assemblies déformées, 1.0 Mio sur le GPU\n",
                "sim_ns_per_tick : 1.20 ms / 5.00 ms, 3 dépassement(s)",
                "query_ns_per_tick : 0.04 ms, sans limite",
                "persistence.journal_ns_per_tick : 0.00 ms / 0.50 ms",
                "native_mem_bytes : 42.0 Mio / 512.0 Mio",
                "max_active_bodies : 7 / 256",
                "budgets sans consommation : damage_ns_per_tick, deform_mem_bytes");
        assertFalse(report.contains("damage_ns_per_tick : "), report);
    }

    @Test
    @DisplayName("Ce qui presse d'abord : le backend, les dégradations, puis les budgets, les capacités à la fin")
    void ordre() {
        String report = report(natif(), SAIN);
        int backend = report.indexOf("backend NATIVE");
        int degradations = report.indexOf("dégradations actives");
        int budgets = report.indexOf("budgets (consommé / limite)");
        int capacites = report.indexOf("disponibles : éclairage");
        assertTrue(backend >= 0 && backend < degradations && degradations < budgets && budgets < capacites, report);
    }

    @Test
    @DisplayName("Un signe § venu d'ailleurs ne colore pas l'overlay")
    void sansCodeDeCouleur() {
        var health = new OverlayReport.Health(Optional.of("voir §9 du rapport"), List.of(), Optional.empty(),
                Optional.empty());
        String report = report(natif(), health);
        assertFalse(report.contains("§"), report);
        has(report, "contexte natif en faute : voir 9 du rapport");
    }

    @Test
    @DisplayName("TPS estimé ou inconnu, appels de dessin hors du backend natif, export absent")
    void inconnus() {
        var client = new OverlayReport.Client(30, OptionalDouble.of(14.26), true, 0, 0);
        var render = new OverlayReport.Render("backend VANILLA (shaderpack)", List.of(), 0, 0, 0, -1, 0, 0,
                new OverlayReport.Deformed(3, 0, 90_000, 12_000));
        String report = String.join("\n", OverlayReport.lines(client, render, natif(), SAIN, null, LIMITS, Texts.FRENCH));
        has(report, "TPS ~14.3 (estimé)", "appels de dessin inconnus sous ce backend", "mémoire : native inconnue",
                "corps actifs : inconnus", "budgets : export natif absent",
                "déformation : 3 assemblies déformées, 0.0 Mio sur le GPU, 90000 sommets au CPU, 12000 laissés plats");
        var sans = new OverlayReport.Client(30, OptionalDouble.empty(), true, 0, 0);
        has(String.join("\n", OverlayReport.lines(sans, render, natif(), SAIN, null, LIMITS, Texts.FRENCH)), "TPS inconnu");
    }

    @Test
    @DisplayName("R-820 : chaque dégradation active a sa ligne, avec sa cause")
    void causes() {
        QualityController controller = natif();
        Frames frames = new Frames();
        for (int window = 0; window < 10; window++) {
            frames.window(3_000_000L, (nanos, now) -> controller.observe(nanos, 0, now));
        }
        var health = new OverlayReport.Health(Optional.of("contexte perdu"), List.of("rendu après 3 échecs"),
                Optional.of("2 (Q-1), p95 9 ms pour un budget de 5 ms"),
                Optional.of("budget GPU dépassé — palier NOMINAL → UNLOADING"));
        String report = report(controller, health);
        assertFalse(report.contains("dégradations actives : aucune"), report);
        has(report, "contexte natif en faute : contexte perdu",
                "simulation dégradée : 2 (Q-1), p95 9 ms pour un budget de 5 ms",
                "rendu dégradé, 2 crans : préparation de rendu au-dessus du budget, p95 3000000 ns, "
                        + "budgets.render_prep_ns = 2000000",
                "mémoire GPU : budget GPU dépassé — palier NOMINAL → UNLOADING",
                "hook désactivé (E-1010) : rendu après 3 échecs");
    }

    @Test
    @DisplayName("Un cran rendu, la ligne garde la cause du dernier cran pris")
    void remontee() {
        QualityController controller = natif();
        Frames frames = new Frames();
        for (int window = 0; window < 10; window++) {
            frames.window(3_000_000L, (nanos, now) -> controller.observe(nanos, 0, now));
        }
        for (int window = 0; window < 200 && controller.renderDepth() == 2; window++) {
            frames.window(100_000L, (nanos, now) -> controller.observe(nanos, 0, now));
        }
        assertTrue(controller.renderDepth() == 1, "un cran rendu : " + controller.renderDepth());
        has(report(controller, SAIN),
                "rendu dégradé, 1 cran : préparation de rendu au-dessus du budget, p95 3000000 ns");
    }

    @Test
    @DisplayName("Un niveau forcé que le rendu ne tient pas dit pourquoi")
    void contrainte() {
        QualityController controller = new QualityController();
        controller.configure(Map.of(), 128, 2_000_000L);
        controller.backend(false);
        controller.force(QualitySubsystem.SKINNING, QualityLevel.HIGH);
        has(report(controller, SAIN), "qualité skinning : Q-0 (off) — le backend vanilla ne skinne qu'au CPU (Q-0)");
    }
}
