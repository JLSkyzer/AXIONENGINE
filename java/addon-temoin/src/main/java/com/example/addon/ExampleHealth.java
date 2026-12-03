package com.example.addon;

import dev.axion.api.AxionApi;
import dev.axion.api.RuntimeState;
import dev.axion.api.StateCause;
import dev.axion.api.diag.ErrorReport;
import dev.axion.api.diag.MetricReading;
import java.util.List;
import java.util.OptionalDouble;
import java.util.stream.Collectors;

/**
 * What this mod can ask AXION about itself: whether the engine runs, which of its recent errors concern this mod, and
 * how long a physics step takes. The addon guide quotes it.
 */
public final class ExampleHealth {

    private ExampleHealth() {}

    // --8<-- [start:state]
    /** One line for a log or a command: whether AXION runs here, and if not nominally, why. */
    public static String summary() {
        AxionApi api = AxionApi.get();
        RuntimeState state = api.state();
        if (state == RuntimeState.READY) {
            return "AXION is ready";
        }
        return "AXION is " + state + ": " + api.stateCauses().stream()
                .map(StateCause::message)
                .collect(Collectors.joining("; "));
    }
    // --8<-- [end:state]

    // --8<-- [start:errors]
    /** AXION's recent errors that name this mod: a controller, a source or a listener of ours that was switched off. */
    public static List<ErrorReport> ourErrors() {
        return AxionApi.get().diagnostics().recentErrors().stream()
                .filter(error -> error.modId().filter(ExampleAddon.MOD_ID::equals).isPresent())
                .toList();
    }
    // --8<-- [end:errors]

    // --8<-- [start:metric]
    /** The mean duration of a physics step in nanoseconds, empty until a step has been measured. */
    public static OptionalDouble meanStepNanos() {
        return AxionApi.get().diagnostics().metric("axion.sim.step_ns")
                .map(MetricReading::mean)
                .orElse(OptionalDouble.empty());
    }
    // --8<-- [end:metric]
}
