package dev.axion.diag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.api.RuntimeState;
import dev.axion.api.StateCause;
import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.config.ConfigLoader;
import dev.axion.config.ConfigSchema.Scope;
import dev.axion.lifecycle.HookGuard;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ADR-191 D1 — l'état du moteur que l'API rend, et ses causes. */
class RuntimeStatesTest {

    @TempDir Path dir;

    private BootstrapOutcome outcome(BootstrapOutcome.Phase phase, BootstrapOutcome.Reason reason, String detail) {
        return new BootstrapOutcome(phase, phase == BootstrapOutcome.Phase.READY ? 7L : 0L,
                ConfigLoader.load(Scope.COMMON, dir, new Properties()), reason, detail, -1L, List.of());
    }

    private BootstrapOutcome ready() {
        return outcome(BootstrapOutcome.Phase.READY, null, "");
    }

    @Test
    @DisplayName("Avant le démarrage : DISABLED, sans code")
    void pasDemarre() {
        RuntimeStates.Report report = RuntimeStates.of(null, null, null, false, List.of());
        assertEquals(RuntimeState.DISABLED, report.state());
        assertEquals(1, report.causes().size());
        assertEquals(Optional.empty(), report.causes().get(0).code());
        assertTrue(report.causes().get(0).message().contains("pas encore"), report.causes().toString());
    }

    @Test
    @DisplayName("Un démarrage refusé : DISABLED, avec le code que son détail porte")
    void refuse() {
        RuntimeStates.Report report = RuntimeStates.of(outcome(BootstrapOutcome.Phase.DISABLED,
                BootstrapOutcome.Reason.ABI_MISMATCH, "E-1002 : ABI 45 côté natif"), null, null, false, List.of());
        assertEquals(RuntimeState.DISABLED, report.state());
        assertEquals(Optional.of("E-1002"), report.causes().get(0).code());

        RuntimeStates.Report voulu = RuntimeStates.of(outcome(BootstrapOutcome.Phase.DISABLED,
                BootstrapOutcome.Reason.CONFIGURATION, "general.enabled vaut faux"), null, null, false, List.of());
        assertEquals(Optional.empty(), voulu.causes().get(0).code(), "une désactivation voulue n'est pas une erreur");
    }

    @Test
    @DisplayName("Prêt et nominal : READY, sans cause")
    void nominal() {
        RuntimeStates.Report report = RuntimeStates.of(ready(), null, null, false, List.of());
        assertEquals(RuntimeState.READY, report.state());
        assertEquals(List.<StateCause>of(), report.causes());
    }

    @Test
    @DisplayName("Un palier de dégradation ou un hook désactivé : DEGRADED, chaque cause dite")
    void degrade() {
        HookGuard guard = new HookGuard("damage");
        for (int index = 0; index < HookGuard.MAX_CONSECUTIVE_FAILURES; index++) {
            guard.run(() -> {
                throw new IllegalStateException("échec simulé");
            });
        }
        RuntimeStates.Report report = RuntimeStates.of(ready(), null, "DEGRADED_2 (p95 9 ms)", false, List.of(guard));
        assertEquals(RuntimeState.DEGRADED, report.state());
        assertEquals(2, report.causes().size(), report.causes().toString());
        assertTrue(report.causes().get(0).message().contains("DEGRADED_2"), report.causes().toString());
        assertEquals(Optional.of("E-1010"), report.causes().get(1).code());
        assertTrue(report.causes().get(1).message().contains("damage"), report.causes().toString());
    }

    @Test
    @DisplayName("Le palier SAFE : SAFE, sa cause dite (ADR-192 D5)")
    void sur() {
        RuntimeStates.Report report = RuntimeStates.of(ready(), null, "simulation : palier SAFE", true, List.of());
        assertEquals(RuntimeState.SAFE, report.state());
        assertEquals(List.of(new StateCause(Optional.empty(), "simulation : palier SAFE")), report.causes());
    }

    @Test
    @DisplayName("Un contexte natif empoisonné : DISABLED (25.7), quel que soit le palier")
    void empoisonne() {
        RuntimeStates.Report report =
                RuntimeStates.of(ready(), "E-2000 : panic native : essai", "SAFE", true, List.of());
        assertEquals(RuntimeState.DISABLED, report.state());
        assertEquals(List.of(new StateCause(Optional.of("E-2000"), "E-2000 : panic native : essai")),
                report.causes());
    }
}
