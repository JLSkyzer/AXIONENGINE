package com.example.addon;

import dev.axion.api.assembly.Parameters;
import dev.axion.api.content.ContentRegistrar;
import dev.axion.api.vehicle.AddonSource;
import dev.axion.api.vehicle.VehicleView;

/**
 * This mod's own procedural source: the energy of motion of a vehicle, in kilojoules. A definition at schema 10 names
 * it wherever a source is named (the electric buggy's dashboard shows it), and {@code Assembly.source} reads it. The
 * addon guide quotes it.
 */
public final class ExampleSources {

    // --8<-- [start:id]
    /** The source, in this mod's namespace: a definition names it so. */
    public static final String KINETIC_ENERGY = ExampleAddon.MOD_ID + ":kinetic_energy";
    // --8<-- [end:id]

    private ExampleSources() {}

    // --8<-- [start:source]
    /**
     * Half the mass times the speed squared, in kJ. A pure function of what the view gives it: the server, every
     * client and a driver's prediction compute the same value.
     */
    public static final AddonSource ENERGY = ExampleSources::kineticEnergy;

    private static double kineticEnergy(VehicleView view) {
        if (!view.hasParameter(Parameters.MASS)) {
            return 0.0;
        }
        double speed = view.speed();
        return 0.5 * view.parameter(Parameters.MASS) * speed * speed / 1000.0;
    }
    // --8<-- [end:source]

    // --8<-- [start:register]
    /** Registers the source, during this mod's registration phase. */
    static void register(ContentRegistrar registrar) {
        registrar.registerSource("kinetic_energy", ENERGY);
    }
    // --8<-- [end:register]
}
