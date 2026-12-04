package com.example.addon;

import dev.axion.api.AxionApi;
import dev.axion.api.content.DefinitionDescription;
import dev.axion.api.content.RegistryEntry;
import java.util.Comparator;
import java.util.Optional;

/**
 * What this mod reads about content without opening a file: what a loaded definition declares, and the resolved
 * materials and tires. The addon guide quotes it.
 */
public final class ExampleCatalogue {

    private ExampleCatalogue() {}

    // --8<-- [start:describe]
    /** {@return the name of the driver seat a loaded definition declares, empty without one or if it is not loaded} */
    public static Optional<String> driverSeat(String definitionId) {
        return AxionApi.get().content().describe(definitionId)
                .flatMap(description -> description.seats().stream()
                        .filter(DefinitionDescription.Seat::driver)
                        .map(DefinitionDescription.Seat::name)
                        .findFirst());
    }
    // --8<-- [end:describe]

    // --8<-- [start:registries]
    /** {@return the tire with the most longitudinal grip, as AXION applies it: admin overrides included} */
    public static Optional<RegistryEntry> grippiestTire() {
        return AxionApi.get().content().tires().stream()
                .max(Comparator.comparingDouble(tire -> (Double) tire.values().get("mu_long")));
    }
    // --8<-- [end:registries]
}
