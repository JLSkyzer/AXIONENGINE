package dev.axion.diag;

import dev.axion.api.RuntimeState;
import dev.axion.api.StateCause;
import dev.axion.bootstrap.BootstrapOutcome;
import dev.axion.lifecycle.AxionRuntime;
import dev.axion.lifecycle.HookGuard;
import dev.axion.physics.SimulationJournal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** L'état du moteur que l'API rend et ses causes (ADR-191 D1) — logique pure, sans Forge. */
public final class RuntimeStates {

    private RuntimeStates() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * L'état et ses causes.
     *
     * @param state l'état
     * @param causes pourquoi, vide à l'état nominal
     */
    public record Report(RuntimeState state, List<StateCause> causes) {}

    /** {@return l'état d'un runtime, tel qu'il est à l'appel ; {@code null} : AXION n'a pas démarré} */
    public static Report of(AxionRuntime runtime) {
        if (runtime == null) {
            return of(null, null, null, false, List.of());
        }
        BootstrapOutcome outcome = runtime.outcome();
        String degradation = outcome != null && outcome.isReady() && runtime.degradationLevel() > 0
                ? "simulation : palier " + SimulationJournal.describe(runtime.degradationLevel(),
                        runtime.degradationP95Ns(), outcome.config().getInt("budgets.sim_ns_per_tick"))
                : null;
        return of(outcome, runtime.nativeFault().orElse(null), degradation,
                runtime.degradationLevel() >= SimulationJournal.SAFE_LEVEL,
                runtime.guards().values().stream()
                        .filter(HookGuard::isDisabled)
                        .sorted(Comparator.comparing(HookGuard::name))
                        .toList());
    }

    /**
     * {@return l'état tiré de ce que le runtime sait}
     *
     * @param outcome l'issue du démarrage, {@code null} s'il n'a pas eu lieu
     * @param nativeFault la panne du contexte natif, {@code null} s'il répond
     * @param degradation le palier de dégradation décrit, {@code null} au nominal
     * @param safe la simulation est au palier {@code SAFE} (ADR-192 D5)
     * @param disabledHooks les hooks désactivés
     */
    static Report of(BootstrapOutcome outcome, String nativeFault, String degradation, boolean safe,
            List<HookGuard> disabledHooks) {
        if (outcome == null) {
            return disabled("AXION n'a pas encore démarré", Optional.empty());
        }
        if (!outcome.isReady()) {
            return disabled("AXION inactif — " + outcome.reason() + " : " + outcome.detail(),
                    ErrorHistory.codeIn(outcome.detail()));
        }
        if (nativeFault != null) {
            return disabled(nativeFault, ErrorHistory.codeIn(nativeFault));
        }
        List<StateCause> causes = new ArrayList<>();
        if (degradation != null) {
            causes.add(new StateCause(Optional.empty(), degradation));
        }
        for (HookGuard guard : disabledHooks) {
            causes.add(new StateCause(Optional.of("E-1010"), "E-1010 : le hook " + guard.name()
                    + " est désactivé après " + guard.consecutiveFailures() + " échecs consécutifs"));
        }
        RuntimeState reduced = safe ? RuntimeState.SAFE : RuntimeState.DEGRADED;
        return new Report(causes.isEmpty() ? RuntimeState.READY : reduced, List.copyOf(causes));
    }

    private static Report disabled(String message, Optional<String> code) {
        return new Report(RuntimeState.DISABLED, List.of(new StateCause(code, message)));
    }
}
